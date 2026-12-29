# Spoticast

**Spoticast** es una aplicación Android open-source (Kotlin + Jetpack Compose) que convierte cualquier celular o tablet Android viejo (**Android 8.0+**, **ARM64** y **ARMv7**, **sin root** y **sin Termux**) en un receptor dedicado y siempre activo de **Spotify Connect**, impulsado por el binario oficial de **[Spotify Soloist](https://github.com/spotify/soloist)**.

> **Aviso legal importante:** este repositorio y sus APKs **NO** redistribuyen ni empaquetan el binario oficial de Spotify Soloist ni ninguna API key. Durante el primer inicio (onboarding), el usuario acepta los términos de Spotify Soloist, introduce su propia API key (`spak_...`) obtenida en Spotify for Developers y descarga el binario oficial directamente desde el CDN de Spotify (o importa un `.tar.gz` descargado manualmente).

---

## Características principales

- **Sin root y sin Termux:** ejecuta el binario Linux oficial de `soloist` directamente en Android 8.0+ usando un runtime mínimo de `glibc 2.44` parcheado para `seccomp` de Android (de `termux-pacman`, evitando `SIGSYS` / exit code 159) + `gcc-libs-glibc`, empaquetado por ABI (`arm64-v8a` y `armeabi-v7a`).
- **Audio nativo directo a Android (`AudioTrack`):** incluye un shim ultraliviano en C (`libpulse.so.0`, ~25–74 KB, enlazado con `-Wl,-z,defs`) que exporta los 48 símbolos `pa_*` que `soloist` carga por `dlopen` y envía PCM float 32-bit por loopback TCP (`127.0.0.1`) hacia `AudioBridgeServer` (con buffer profundo de ~600 ms y fallback automático a `PCM_16BIT`).
- **DNS, TLS y diagnóstico compatibles con Android:**
  - `libspoticast_compat.so` (`LD_PRELOAD`) intercepta `getaddrinfo`/`gethostbyname` y delega las consultas al servidor loopback en Kotlin (`InetAddress.getAllByName`), ya que Android no tiene `/etc/resolv.conf`. También incluye un manejador `SIGSYS` de diagnóstico que registra el número de syscall si algún kernel/ROM bloqueara una llamada.
  - Al iniciar, la app exporta los certificados raíz del almacén de Android (`AndroidCAStore`) a `ca-certificates.crt` y configura `SPOTIFY_SSL_CERT_FILE` / `SSL_CERT_FILE`.
- **Servicio 24/7 siempre activo (incluso con pantalla apagada):**
  - `ForegroundService` (`mediaPlayback`) con notificación persistente y controles multimedia.
  - `PARTIAL_WAKE_LOCK`, `WifiManager.WIFI_MODE_FULL_HIGH_PERF` (o `LOW_LATENCY` en Android 10+) y `MulticastLock` para mDNS (`_spotify-connect._tcp.local`).
  - Supervisor con reinicio automático (backoff exponencial), arranque tras reinicio del equipo (`BOOT_COMPLETED`) y solicitud de exención de optimización de batería (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`).
- **Manejo automático de la expiración de 90 días:** detecta `exit code 10`, detiene los reintentos y ofrece actualizar el binario de Soloist con 1 toque desde un banner o Ajustes sin perder configuración ni sesión.
- **UI inspirada en [Rusty](https://github.com/SerafiniJose/rusty):**
  - *Now Playing* ambiental con colores extraídos de la carátula (`Palette`), barra de progreso interactiva (*seek*) interpolada desde `position_sync`, badge de calidad (`audio_quality`), controles grandes y volumen.
  - *Screensaver* automático (reloj minimalista con opción de negro puro OLED y desplazamiento sutil anti-quemado).
  - Ajustes simples con toggles (*Arrancar al iniciar*, *Mantener pantalla encendida*, *Pantalla completa*, *OLED*), gestión de API key cifrada (`EncryptedSharedPreferences`) y consola de logs en vivo con redacción automática de `spak_...`.

---

## Arquitectura

```text
[Spotify App en tu teléfono/PC]
        │  (Spotify Connect + mDNS multicast)
        ▼
[SoloistService (ForegroundService · WakeLock · WifiLock · MulticastLock)]
        │
        ├── glibc 2.44 (Android-patched) dynamic linker (libglibc_ld.so --inhibit-cache --library-path ...)
        │       └── filesDir/soloist/soloist (descargado por el usuario)
        │               ├── LD_PRELOAD: libspoticast_compat.so ──► DnsBridgeServer (127.0.0.1) ──► InetAddress
        │               ├── dlopen: libpulse.so.0 (shim C) ──────► AudioBridgeServer (127.0.0.1) ─► AudioTrack
        │               └── TLS CA bundle ◄──────────────────────── AndroidCAStore PEM
        │
        └── WebSocket API local (ws://127.0.0.1:<ws.port>)
                ▼
[Jetpack Compose UI: Now Playing · Screensaver OLED · Ajustes & Logs]
```

### ¿Por qué `targetSdk = 28`?
Igual que Termux, Spoticast está pensada para distribución por APK fuera de Google Play y usa `targetSdk = 28` para conservar el dominio SELinux `untrusted_app_27`, evitando las restricciones `W^X` de Android 10+ al ejecutar binarios descargados en `filesDir` mediante el linker dinámico empaquetado.

---

## Cómo compilar desde el código fuente

### Requisitos
- JDK 17+ (probado con JDK 21)
- Android SDK (`platforms;android-36`, `build-tools;36.0.0`)
- Para recompilar el runtime `glibc` + shims en C: **Ubuntu 24.04+** (nativo o WSL2 en Windows)

### 1. Compilar el runtime `glibc 2.44` parcheado para Android y shims en C

En Windows (PowerShell + WSL2 Ubuntu 24.04):
```powershell
.\scripts\build_runtime.ps1
```

En Linux / WSL:
```bash
./scripts/build_runtime.sh
```

Esto genera los archivos en `app/src/main/jniLibs/arm64-v8a/` y `app/src/main/jniLibs/armeabi-v7a/`, y verifica automáticamente los 48 símbolos `pa_*` exportados y las dependencias `DT_NEEDED`.

### 2. Compilar los APKs y correr tests unitarios

```powershell
# Windows
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat testDebugUnitTest assembleRelease
```

```bash
# Linux / macOS
./gradlew testDebugUnitTest assembleRelease
```

Los APKs firmados generados quedan en `app/build/outputs/apk/release/`:
- `Spoticast-arm64-v8a-release.apk` (celulares/tablets modernos 64-bit)
- `Spoticast-armeabi-v7a-release.apk` (celulares/tablets viejos 32-bit)
- `Spoticast-universal-release.apk` (incluye ambas arquitecturas)

---

## Instalación rápida

```bash
adb install -r app/build/outputs/apk/release/Spoticast-arm64-v8a-release.apk
```
*(O descarga el APK desde [GitHub Releases](https://github.com/aspidzon/spoticast/releases) y ábrelo habilitando "Instalar apps desconocidas". Desde `v0.2.1-alpha`, Spoticast incluye el botón **Buscar actualizaciones** en Ajustes.)*

---

## CI / GitHub Actions

El workflow [`.github/workflows/build.yml`](.github/workflows/build.yml) corre en `ubuntu-24.04` y en cada `push` a `main`, *pull request* o tag `v*`:
1. Compila y verifica el runtime `glibc 2.44` (Android-patched) y ambos shims en C (`scripts/build_runtime.sh`).
2. Firma con el keystore persistente (`SIGNING_*` secrets) y ejecuta `testDebugUnitTest` + `assembleRelease`.
3. Sube los 3 APKs (`Spoticast-*-release.apk`) como artifacts — y en tags `v*` publica automáticamente el GitHub Release con esos APKs adjuntos.

Los `.so` compilados bajo `app/src/main/jniLibs/` están en `.gitignore` para mantener el repositorio liviano y reproducible.

---

## Licencia y créditos

- **Código fuente de Spoticast:** [MIT License](LICENSE).
- **Runtime `glibc`:** GNU LGPL v2.1+ (binarios parcheados para seccomp de Android obtenidos en tiempo de build desde [`termux-pacman/glibc-packages`](https://github.com/termux-pacman/glibc-packages)).
- **`libgcc_s` y `libatomic`:** GPL v3 con GCC Runtime Library Exception.
- Inspirado en **[SerafiniJose/rusty](https://github.com/SerafiniJose/rusty)**.
- Diseñado para ejecutarse junto con **[spotify/soloist](https://github.com/spotify/soloist)** (NO redistribuimos ni empaquetamos binarios de Spotify Soloist ni claves API).
- Spoticast no está afiliado ni respaldado por Spotify AB.
