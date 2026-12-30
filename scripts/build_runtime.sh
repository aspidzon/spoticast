#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
JNI_DIR="${ROOT_DIR}/app/src/main/jniLibs"
PULSE_SRC="${ROOT_DIR}/native/pulse_shim/libpulse_shim.c"
COMPAT_SRC="${ROOT_DIR}/native/compat_shim/libspoticast_compat.c"
CACHE_DIR="/tmp/spoticast-termux-glibc"
GPKG_BASE="https://service.termux-pacman.dev/gpkg"

echo "==> Spoticast Runtime Builder (Android-patched glibc >= 2.39 + Pulse/DNS C shims)"

# Ensure cross-compilers, PulseAudio headers, curl, xz-utils, and python3 are available (Ubuntu 24.04+)
if ! command -v aarch64-linux-gnu-gcc >/dev/null 2>&1 || \
   ! command -v arm-linux-gnueabihf-gcc >/dev/null 2>&1 || \
   ! command -v xz >/dev/null 2>&1 || \
   [ ! -f /usr/include/pulse/pulseaudio.h ]; then
    echo "==> Installing cross-compilers, libpulse-dev, and xz-utils..."
    apt-get update -qq
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
        gcc-aarch64-linux-gnu \
        gcc-arm-linux-gnueabihf \
        libc6-dev-arm64-cross \
        libc6-dev-armhf-cross \
        libpulse-dev \
        binutils-aarch64-linux-gnu \
        binutils-arm-linux-gnueabihf \
        curl \
        xz-utils \
        python3
fi

# Resolve latest package filename from Termux-pacman gpkg.db (with pinned fallback)
fetch_termux_pkg() {
    local ARCH="$1"
    local PKG_PREFIX="$2"
    local PINNED="$3"
    local OUT_DIR="${CACHE_DIR}/${ARCH}"
    mkdir -p "${OUT_DIR}"

    local FILENAME
    FILENAME="$(python3 - "${GPKG_BASE}/${ARCH}/gpkg.db" "${PKG_PREFIX}" "${PINNED}" <<'PY'
import sys, urllib.request, tarfile, io, re
db_url, prefix, fallback = sys.argv[1], sys.argv[2], sys.argv[3]
pat = re.compile(rf'^{re.escape(prefix)}-[0-9]')
try:
    req = urllib.request.Request(db_url, headers={'User-Agent': 'Spoticast-Builder/1.0'})
    raw = urllib.request.urlopen(req, timeout=20).read()
    with tarfile.open(fileobj=io.BytesIO(raw), mode='r:*') as tf:
        for m in tf.getmembers():
            if m.name.endswith('/desc') and pat.match(m.name.split('/')[0]):
                txt = tf.extractfile(m).read().decode('utf-8', 'replace')
                lines = txt.splitlines()
                if '%FILENAME%' in lines:
                    print(lines[lines.index('%FILENAME%') + 1].strip())
                    sys.exit(0)
except Exception:
    pass
print(fallback)
PY
)"
    local DEST="${OUT_DIR}/${FILENAME}"
    if [ ! -s "${DEST}" ]; then
        echo "  -- Downloading ${GPKG_BASE}/${ARCH}/${FILENAME}"
        curl -fsSL --connect-timeout 15 --max-time 120 --retry 3 --retry-delay 5 \
            "${GPKG_BASE}/${ARCH}/${FILENAME}" -o "${DEST}.tmp"
        mv "${DEST}.tmp" "${DEST}"
    else
        echo "  -- Using cached ${DEST}"
    fi
    echo "${DEST}" >&3
}

build_abi() {
    local ANDROID_ABI="$1"
    local TERMUX_ARCH="$2"
    local PINNED_GLIBC="$3"
    local PINNED_GCCLIBS="$4"
    local CC="$5"
    local READELF="$6"
    local NM="$7"
    local LD_NAME="$8"
    local EXTRA_CFLAGS="$9"
    local OUT_DIR="${JNI_DIR}/${ANDROID_ABI}"
    local EXTRACT_DIR="${CACHE_DIR}/extract-${ANDROID_ABI}"
    local TERMUX_LIB="${EXTRACT_DIR}/data/data/com.termux/files/usr/glibc/lib"

    echo ""
    echo "==> Building runtime for ${ANDROID_ABI} (termux-arch=${TERMUX_ARCH}, cc=${CC})"
    rm -rf "${OUT_DIR}" "${EXTRACT_DIR}"
    mkdir -p "${OUT_DIR}" "${EXTRACT_DIR}"

    # 1. Fetch & extract Termux Android-seccomp-patched glibc + gcc-libs-glibc
    local GLIBC_PKG GCCLIBS_PKG
    GLIBC_PKG="$(fetch_termux_pkg "${TERMUX_ARCH}" "glibc" "${PINNED_GLIBC}" 3>&1 1>&2)"
    GCCLIBS_PKG="$(fetch_termux_pkg "${TERMUX_ARCH}" "gcc-libs-glibc" "${PINNED_GCCLIBS}" 3>&1 1>&2)"

    tar -xJf "${GLIBC_PKG}" -C "${EXTRACT_DIR}" data/data/com.termux/files/usr/glibc/lib
    tar -xJf "${GCCLIBS_PKG}" -C "${EXTRACT_DIR}" data/data/com.termux/files/usr/glibc/lib

    # 2. Cross-compile PulseAudio shim (loaded as libpulse.so.0 via symlink)
    ${CC} -shared -fPIC -O2 -Wall -Wextra ${EXTRA_CFLAGS} \
        -Wl,-soname,libpulse.so.0 -Wl,-z,defs \
        -I/usr/include \
        "${PULSE_SRC}" \
        -o "${OUT_DIR}/libspoticast_pulse.so" \
        -lpthread

    # 3. Cross-compile DNS + SIGSYS diagnostics LD_PRELOAD compatibility shim
    ${CC} -shared -fPIC -O2 -Wall -Wextra ${EXTRA_CFLAGS} \
        -Wl,-soname,libspoticast_compat.so -Wl,-z,defs \
        "${COMPAT_SRC}" \
        -o "${OUT_DIR}/libspoticast_compat.so"

    # 4. Copy Android-patched glibc runtime + gcc-libs with Android-safe lib*.so names
    copy_lib() {
        local src="$1"
        local dst="$2"
        if [ ! -e "${src}" ]; then
            echo "ERROR: Missing runtime library ${src}" >&2
            exit 1
        fi
        cp -L "${src}" "${OUT_DIR}/${dst}"
        chmod 0644 "${OUT_DIR}/${dst}"
    }

    copy_lib "${TERMUX_LIB}/${LD_NAME}"      "libglibc_ld.so"
    copy_lib "${TERMUX_LIB}/libc.so.6"       "libglibc_libc.so"
    copy_lib "${TERMUX_LIB}/libm.so.6"       "libglibc_libm.so"
    copy_lib "${TERMUX_LIB}/libpthread.so.0" "libglibc_libpthread.so"
    copy_lib "${TERMUX_LIB}/libdl.so.2"      "libglibc_libdl.so"
    copy_lib "${TERMUX_LIB}/librt.so.1"      "libglibc_librt.so"
    copy_lib "${TERMUX_LIB}/libatomic.so.1"  "libglibc_libatomic.so"
    copy_lib "${TERMUX_LIB}/libgcc_s.so.1"   "libglibc_libgcc_s.so"

    # 5. Verify DT_NEEDED of EVERY packaged .so stays inside our bundled set
    local ALLOWED_SONAMES="(${LD_NAME}|libc\.so\.6|libm\.so\.6|libpthread\.so\.0|libdl\.so\.2|librt\.so\.1|libatomic\.so\.1|libgcc_s\.so\.1)"
    echo "  -- DT_NEEDED check (${ANDROID_ABI}):"
    local BAD_NEEDED=0
    for so in "${OUT_DIR}"/*.so; do
        local base
        base="$(basename "${so}")"
        local needed
        needed="$(${READELF} -d "${so}" | awk '/\(NEEDED\)/{gsub(/[\[\]]/,"",$NF); print $NF}')"
        for dep in ${needed}; do
            if ! [[ "${dep}" =~ ^${ALLOWED_SONAMES}$ ]]; then
                echo "ERROR: ${base} has unbundled DT_NEEDED dependency: ${dep}" >&2
                BAD_NEEDED=$((BAD_NEEDED + 1))
            fi
        done
        if [ -n "${needed}" ]; then
            echo "     ${base}: $(echo "${needed}" | tr '\n' ' ')"
        fi
    done
    if [ "${BAD_NEEDED}" -ne 0 ]; then
        exit 1
    fi

    # 6. For arm32, verify 64-bit time_t symbols required by Soloist arm32 exist
    if [ "${ANDROID_ABI}" = "armeabi-v7a" ]; then
        local LIBC_SYMS
        LIBC_SYMS="$(${NM} -D --defined-only "${OUT_DIR}/libglibc_libc.so" | awk '{print $3}')"
        for tsym in __gettimeofday64 __clock_gettime64 __pthread_cond_timedwait64; do
            if ! grep -qE "^${tsym}(@|$)" <<< "${LIBC_SYMS}"; then
                echo "ERROR: Missing 64-bit time_t symbol ${tsym} in armeabi-v7a/libglibc_libc.so" >&2
                exit 1
            fi
        done
        echo "  -- Verified arm32 64-bit time_t symbols (__gettimeofday64, __clock_gettime64, __pthread_cond_timedwait64)!"
    fi

    # 7. Assert all 48 pa_* symbols are exported as dynamic text
    local REQUIRED_SYMS=(
        pa_context_connect pa_context_disconnect pa_context_errno
        pa_context_get_sink_input_info pa_context_get_state pa_context_new
        pa_context_set_sink_input_volume pa_context_set_state_callback
        pa_context_set_subscribe_callback pa_context_subscribe pa_context_unref
        pa_cvolume_avg pa_cvolume_set pa_gettimeofday
        pa_operation_get_state pa_operation_unref
        pa_proplist_free pa_proplist_new pa_proplist_sets
        pa_stream_connect_playback pa_stream_cork pa_stream_disconnect
        pa_stream_flush pa_stream_get_index pa_stream_get_state
        pa_stream_get_timing_info pa_stream_is_corked pa_stream_new
        pa_stream_new_with_proplist pa_stream_set_started_callback
        pa_stream_set_state_callback pa_stream_set_underflow_callback
        pa_stream_unref pa_stream_update_timing_info pa_stream_writable_size
        pa_stream_write pa_strerror
        pa_threaded_mainloop_free pa_threaded_mainloop_get_api
        pa_threaded_mainloop_lock pa_threaded_mainloop_new
        pa_threaded_mainloop_signal pa_threaded_mainloop_start
        pa_threaded_mainloop_stop pa_threaded_mainloop_unlock
        pa_threaded_mainloop_wait pa_timeval_diff pa_usec_to_bytes
    )

    local EXPORTED
    EXPORTED="$(${NM} -D --defined-only "${OUT_DIR}/libspoticast_pulse.so" | awk '{print $3}')"
    local MISSING=0
    for sym in "${REQUIRED_SYMS[@]}"; do
        if ! grep -qx "${sym}" <<< "${EXPORTED}"; then
            echo "ERROR: Missing exported symbol ${sym} in ${ANDROID_ABI}/libspoticast_pulse.so" >&2
            MISSING=$((MISSING + 1))
        fi
    done
    if [ "${MISSING}" -ne 0 ]; then
        exit 1
    fi
    echo "  -- Verified all ${#REQUIRED_SYMS[@]} required pa_* symbols exported!"
    local UNDEF_PA
    UNDEF_PA="$(${NM} -D -u "${OUT_DIR}/libspoticast_pulse.so" | grep -E '\bpa_' || true)"
    if [ -n "${UNDEF_PA}" ]; then
        echo "ERROR: Undefined pa_* symbols remain in ${ANDROID_ABI}/libspoticast_pulse.so:" >&2
        echo "${UNDEF_PA}" >&2
        exit 1
    fi
    echo "  -- Verified ZERO undefined pa_* symbols!"

    local COMPAT_SYMS
    COMPAT_SYMS="$(${NM} -D --defined-only "${OUT_DIR}/libspoticast_compat.so" | awk '{print $3}')"
    for csym in getaddrinfo freeaddrinfo gethostbyname getifaddrs freeifaddrs; do
        if ! grep -qx "${csym}" <<< "${COMPAT_SYMS}"; then
            echo "ERROR: Missing exported symbol ${csym} in ${ANDROID_ABI}/libspoticast_compat.so" >&2
            exit 1
        fi
    done
    echo "  -- Verified compat shim exports (getaddrinfo, freeaddrinfo, gethostbyname, getifaddrs, freeifaddrs)!"
    ls -lh "${OUT_DIR}"
}

build_abi "arm64-v8a" \
    "aarch64" \
    "glibc-2.44-0-aarch64.pkg.tar.xz" \
    "gcc-libs-glibc-14.2.1-1-aarch64.pkg.tar.xz" \
    "aarch64-linux-gnu-gcc" \
    "aarch64-linux-gnu-readelf" \
    "aarch64-linux-gnu-nm" \
    "ld-linux-aarch64.so.1" \
    ""

build_abi "armeabi-v7a" \
    "arm" \
    "glibc-2.44-0-arm.pkg.tar.xz" \
    "gcc-libs-glibc-14.2.1-1-arm.pkg.tar.xz" \
    "arm-linux-gnueabihf-gcc" \
    "arm-linux-gnueabihf-readelf" \
    "arm-linux-gnueabihf-nm" \
    "ld-linux-armhf.so.3" \
    "-D_FILE_OFFSET_BITS=64 -D_TIME_BITS=64"

echo ""
echo "==> Done! Android-patched glibc runtime packaged under app/src/main/jniLibs/"
echo "==> Reminder: Spotify Soloist binary is NEVER bundled in this project."
