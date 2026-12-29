package dev.spoticast.app.runtime

import android.content.Context
import android.os.Build
import android.system.Os
import android.util.Base64
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.security.cert.X509Certificate

enum class SoloistAbi(
    val androidAbi: String,
    val soloistLabel: String,
    val downloadUrl: String,
    val ldSoname: String,
    val elfClass: Int,
    val elfMachine: Int,
) {
    ARM64(
        androidAbi = "arm64-v8a",
        soloistLabel = "ARM64 (aarch64)",
        downloadUrl = "https://soloist-builds.spotifycdn.com/soloist_release_arm64.tar.gz",
        ldSoname = "ld-linux-aarch64.so.1",
        elfClass = 2,      // ELFCLASS64
        elfMachine = 183,  // EM_AARCH64
    ),
    ARM32(
        androidAbi = "armeabi-v7a",
        soloistLabel = "ARMv7 (arm32)",
        downloadUrl = "https://soloist-builds.spotifycdn.com/soloist_release_arm32.tar.gz",
        ldSoname = "ld-linux-armhf.so.3",
        elfClass = 1,      // ELFCLASS32
        elfMachine = 40,   // EM_ARM
    ),
}

data class RuntimeEnvironment(
    val linkerFile: File,
    val libraryPathDir: File,
    val compatShimFile: File,
    val caCertFile: File,
    val soloistBinary: File,
    val dataDir: File,
    val cacheDir: File,
)

class RuntimeManager(private val context: Context) {

    val nativeLibDir: File
        get() = File(context.applicationInfo.nativeLibraryDir)

    val runtimeDir: File
        get() = File(context.filesDir, "runtime")

    val soloistDir: File
        get() = File(context.filesDir, "soloist")

    val soloistBinary: File
        get() = File(soloistDir, "soloist")

    val dataDir: File
        get() = File(context.filesDir, "soloist-data")

    val cacheDir: File
        get() = File(context.cacheDir, "soloist-cache")

    val caCertFile: File
        get() = File(runtimeDir, "ca-certificates.crt")

    val wsAddrFile: File
        get() = File(dataDir, "ws.addr")

    val wsPortFile: File
        get() = File(dataDir, "ws.port")

    val detectedAbi: SoloistAbi by lazy { detectAbi() }

    private fun detectAbi(): SoloistAbi {
        // Prefer inspecting the actual ELF class of the extracted APK dynamic linker so
        // the downloaded Soloist binary ALWAYS matches the packaged nativeLibraryDir ABI.
        val linker = File(nativeLibDir, "libglibc_ld.so")
        if (linker.exists() && linker.length() >= 20) {
            runCatching {
                FileInputStream(linker).use { fis ->
                    val hdr = ByteArray(20)
                    if (fis.read(hdr) == 20 &&
                        hdr[0] == 0x7F.toByte() &&
                        hdr[1] == 'E'.code.toByte() &&
                        hdr[2] == 'L'.code.toByte() &&
                        hdr[3] == 'F'.code.toByte()
                    ) {
                        val eiClass = hdr[4].toInt() and 0xFF
                        return if (eiClass == 2) SoloistAbi.ARM64 else SoloistAbi.ARM32
                    }
                }
            }
        }
        val primary = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        return if (primary.contains("arm64")) SoloistAbi.ARM64 else SoloistAbi.ARM32
    }

    fun isSoloistInstalled(): Boolean =
        soloistBinary.exists() && soloistBinary.length() > 100_000L

    fun isRuntimePackaged(): Boolean =
        File(nativeLibDir, "libglibc_ld.so").exists() &&
            File(nativeLibDir, "libglibc_libc.so").exists() &&
            File(nativeLibDir, "libspoticast_pulse.so").exists()

    fun prepareEnvironment(): RuntimeEnvironment {
        runtimeDir.mkdirs()
        soloistDir.mkdirs()
        dataDir.mkdirs()
        cacheDir.mkdirs()

        val abi = detectedAbi
        val linkMap = linkedMapOf(
            abi.ldSoname to "libglibc_ld.so",
            "libc.so.6" to "libglibc_libc.so",
            "libm.so.6" to "libglibc_libm.so",
            "libpthread.so.0" to "libglibc_libpthread.so",
            "libdl.so.2" to "libglibc_libdl.so",
            "librt.so.1" to "libglibc_librt.so",
            "libatomic.so.1" to "libglibc_libatomic.so",
            "libgcc_s.so.1" to "libglibc_libgcc_s.so",
            "libpulse.so.0" to "libspoticast_pulse.so",
            "libspoticast_compat.so" to "libspoticast_compat.so",
        )

        for ((soname, apkLibName) in linkMap) {
            val target = File(nativeLibDir, apkLibName)
            if (!target.exists()) {
                LogStore.error("Runtime", "Falta librería empaquetada: ${target.absolutePath}")
                continue
            }
            val link = File(runtimeDir, soname)
            ensureSymlink(link, target)
        }

        // Export Android system CA certificates into PEM bundle for Soloist TLS
        if (!caCertFile.exists() || caCertFile.length() < 1024L) {
            exportSystemCaBundle(caCertFile)
        }

        if (soloistBinary.exists()) {
            runCatching { Os.chmod(soloistBinary.absolutePath, 493 /* 0755 */) }
        }

        val linkerFile = File(nativeLibDir, "libglibc_ld.so")
        return RuntimeEnvironment(
            linkerFile = linkerFile,
            libraryPathDir = runtimeDir,
            compatShimFile = File(runtimeDir, "libspoticast_compat.so"),
            caCertFile = caCertFile,
            soloistBinary = soloistBinary,
            dataDir = dataDir,
            cacheDir = cacheDir,
        )
    }

    private fun ensureSymlink(link: File, target: File) {
        val desired = target.absolutePath
        val current = runCatching { Os.readlink(link.absolutePath) }.getOrNull()
        if (current == desired) return
        if (link.exists() || current != null) {
            link.delete()
        }
        Os.symlink(desired, link.absolutePath)
    }

    private fun exportSystemCaBundle(dest: File) {
        runCatching {
            val ks = KeyStore.getInstance("AndroidCAStore")
            ks.load(null)
            val sb = StringBuilder(256 * 1024)
            var count = 0
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val alias = aliases.nextElement()
                val cert = ks.getCertificate(alias) as? X509Certificate ?: continue
                val b64 = Base64.encodeToString(cert.encoded, Base64.DEFAULT)
                sb.append("-----BEGIN CERTIFICATE-----\n")
                sb.append(b64)
                if (!b64.endsWith("\n")) sb.append("\n")
                sb.append("-----END CERTIFICATE-----\n")
                count++
            }
            val tmp = File(dest.parentFile, "${dest.name}.tmp")
            tmp.writeText(sb.toString(), Charsets.US_ASCII)
            tmp.renameTo(dest)
            LogStore.info("Runtime", "Exportados $count certificados CA del sistema")
        }.onFailure { err ->
            LogStore.warn("Runtime", "No se pudieron exportar los CA del sistema: ${err.message}")
        }
    }

    fun readSoloistVersion(): String? {
        if (!isSoloistInstalled() || !isRuntimePackaged()) return null
        return runCatching {
            val env = prepareEnvironment()
            val pb = ProcessBuilder(
                env.linkerFile.absolutePath,
                "--inhibit-cache",
                "--library-path",
                env.libraryPathDir.absolutePath,
                env.soloistBinary.absolutePath,
                "--version",
            )
            pb.environment()["GLIBC_TUNABLES"] = "glibc.pthread.rseq=0"
            pb.redirectErrorStream(true)
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            proc.waitFor()
            out.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() }
        }.onFailure {
            LogStore.warn("Runtime", "No se pudo leer --version de soloist: ${it.message}")
        }.getOrNull()
    }
}
