<p align="center">
  <img src="docs/spoticast-banner.png" alt="Spoticast logo" width="100%" />
</p>

# Spoticast

---

English translation **[below](#english)**

---

**Convertí cualquier celular o tablet Android viejo en un parlante inteligente de Spotify Connect, activo las 24 horas.**

Sin root, sin Termux, sin cables raros y sin complicarte con la terminal. Solo instalás la app, seguís 5 pasos guiados y ese teléfono olvidado en un cajón pasa a ser tu receptor dedicado de **Spotify Connect**, impulsado por el cliente oficial **[Spotify Soloist](https://github.com/spotify/soloist)**.

**[Descargar la última versión en GitHub Releases](https://github.com/aspidzon/spoticast/releases)**

> **Aviso legal:** Spoticast **no** incluye ni redistribuye el binario de Spotify Soloist ni claves API. La propia app te guía para crear tu clave gratuita en Spotify for Developers y descarga el archivo oficial directo desde los servidores de Spotify.

---

## ¿Qué podés hacer con Spoticast?

- **Música 24/7 incluso con la pantalla apagada:** dejalo enchufado a tus parlantes y manejá todo desde tu celular principal o tu PC.
- **Pantalla "Sonando ahora" inspirado en Rusty:** fondo ambiental animado con los colores de la carátula, fundidos suaves entre tapas y controles grandes pensados para verse bien desde lejos.
- **Modo reposo / reloj OLED:** cuando no suena nada se funde suavemente a un reloj minimalista negro puro (con leve movimiento para cuidar pantallas OLED).
- **Notificación persistente con botón Detener:** siempre sabés cuándo Spoticast está activo y podés apagar todo con un toque.
- **Actualizaciones desde la misma app:** revisa si hay una versión nueva en GitHub y te abre el instalador directo.
- **Bilingüe (Español e Inglés):** se adapta a tu sistema o podés elegir el idioma en Ajustes.
- **Integración con la cámara frontal (*punch-hole*):** deja libre la zona superior para no tapar el contenido en equipos como el Galaxy S10e y, al iniciar una conexión de Spotify Connect, lanza una onda de luz estilo AirDrop/NameDrop de iOS desde la ubicación exacta de la cámara.

---

## ¿Qué necesitás?

1. Un celular o tablet con **Android 8.0 o superior** (no necesita root ni Termux).
2. Una cuenta de **Spotify Premium** (requisito de Spotify Soloist / Connect).
3. **2 minutos** para generar tu clave gratuita (`spak_...`) en Spotify for Developers.

---

## Instalación paso a paso (en 3 minutos)

### 1. Descargá el archivo correcto
Entrá a **[GitHub Releases](https://github.com/aspidzon/spoticast/releases)** y bajá el APK que corresponda a tu equipo:

| Archivo | ¿Para qué equipo? |
| --- | --- |
| `Spoticast-arm64-v8a-release.apk` | La mayoría de los celulares y tablets (64-bit) — **recomendado** |
| `Spoticast-armeabi-v7a-release.apk` | Equipos muy viejos (32-bit) |
| `Spoticast-universal-release.apk` | Si no sabés cuál elegir (sirve en ambos) |

### 2. Instalalo
Abrí el APK descargado y permití *"Instalar apps desconocidas"* si Android te lo pide.
*(Si Google Play Protect muestra un aviso genérico porque la app no está en Play Store, tocá **Más detalles → Instalar de todos modos**.)*

### 3. Completá el asistente inicial (5 pasos)
1. **API key de Spotify Soloist:** abrí la web oficial desde el mismo teléfono —o tocá **Compartir / Copiar link** para abrirla en la compu—, pegá tu clave `spak_...` y aceptá los términos. Se guarda cifrada en tu dispositivo.
2. **Nombre del receptor:** elegí cómo querés que aparezca en Spotify Connect (ej. *Living*, *Cocina*, *Pieza*).
3. **Descarga automática de Soloist:** tocá descargar y Spoticast baja el binario oficial para tu equipo (o elegí un `.tar.gz` descargado a mano).
4. **Funcionamiento 24/7:** desactivá la optimización de batería y permití notificaciones para que Android no lo cierre al apagar la pantalla.
5. **Cómo conectarte:** mirá la guía animada rápida, abrí Spotify en tu celular o PC, tocá el ícono de **Connect** y elegí tu Spoticast.

---

## Gestos y atajos útiles

- **Tocar la carátula:** Play / Pausa.
- **Deslizar la carátula a la izquierda:** siguiente canción.
- **Deslizar la carátula a la derecha:** canción anterior.
- <img src="docs/pill-device.png" alt="Pastilla del dispositivo" width="150" align="absmiddle" /> **Mantener apretado el nombre (arriba a la izquierda):** renombrar el receptor *(un toque simple previsualiza la onda de conexión desde la cámara)*.
- <img src="docs/pill-quality.png" alt="Pastilla de calidad" width="75" align="absmiddle" /> **Mantener apretado el cartelito de calidad (arriba a la derecha):** elegir la calidad de audio (*Automática, Lossless, 320, 160, 96 o 24 kbps*). También muestra la calidad real que reporta Soloist en ese momento.
- <img src="docs/pill-moon.png" alt="Ícono de la lunita" width="43" align="absmiddle" /> **Ícono de la lunita:** fundirse al reloj de reposo OLED.
- **Botón atrás de Android:** vuelve atrás desde Ajustes, cierra el salvapantallas o retrocede en el asistente.

---

## Preguntas frecuentes

**¿Si apago la pantalla del celular sigue sonando?**
Sí. Si dejás *"Mantener pantalla encendida"* desactivado en Ajustes y desactivaste la optimización de batería, la música sigue sonando 24/7 con la pantalla apagada.

**¿Por qué tengo que bajar Soloist y pegar mi propia API key?**
Por términos legales de Spotify no está permitido empaquetar ni redistribuir el binario de Soloist ni claves personales dentro del repositorio o del APK. Por eso cada usuario usa su propia clave y la app descarga el archivo directo de Spotify.

**¿Qué pasa a los 90 días cuando vence el build de Soloist?**
Los builds oficiales de Soloist caducan cada 90 días. Cuando pasa eso (`exit code 10`), Spoticast te muestra un aviso para bajar la versión nueva con un solo toque, **sin perder tu nombre, tu API key ni tus ajustes**.

**¿Cómo actualizo Spoticast?**
Entrá a **Ajustes → Buscar actualizaciones**. Si hay una versión nueva, la descarga y abre el instalador de Android automáticamente.

**¿Qué pasa si cambio el nombre o la calidad mientras suena música?**
Spoticast guarda la canción y el segundo exacto, reinicia Soloist y vuelve a retomar la reproducción donde estaba.

---

<details>
<summary><strong>Para desarrolladores: arquitectura, compilación y CI</strong></summary>

### Arquitectura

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

- **Runtime Linux sin root:** `glibc 2.44` parcheado para `seccomp` de Android (de `termux-pacman/glibc-packages`, evitando `SIGSYS` / exit code 159) + `gcc-libs-glibc`, empaquetado por ABI (`arm64-v8a` y `armeabi-v7a`).
- **Puente de audio (`libpulse.so.0` → `AudioTrack`):** shim en C enlazado con `-Wl,-z,defs` exportando los 48 símbolos `pa_*` que `soloist` carga con `dlopen`, enviando PCM float 32-bit por loopback TCP a `AudioBridgeServer` (buffer ~600 ms, reutilización de `AudioTrack`, mute + fade-out de 25 ms antes de flush, preroll de silencio de 25 ms y fade-in de 30 ms, recuperación automática ante `ERROR_DEAD_OBJECT`).
- **Compatibilidad DNS/TLS/procesos (`libspoticast_compat.so`):** `LD_PRELOAD` interceptando `getaddrinfo`/`gethostbyname` hacia `DnsBridgeServer`, handler `SIGSYS` de diagnóstico, `PR_SET_PDEATHSIG` y exportación de `AndroidCAStore` a `ca-certificates.crt`.
- **¿Por qué `targetSdk = 28`?** Igual que Termux, Spoticast está pensada para distribución fuera de Play Store y mantiene el dominio SELinux `untrusted_app_27` para poder ejecutar el binario descargado en `filesDir` mediante el linker dinámico empaquetado.
- **R8 & tamaño de APK:** `isMinifyEnabled = true` + `isShrinkResources = true` reduce los APKs release a ~3.8 MB (`arm64-v8a`) / ~5.5 MB (`universal`).

### Compilar desde el código fuente

Requisitos: JDK 17+, Android SDK (`platforms;android-36`, `build-tools;35.0.0`) y **Ubuntu 24.04+** (nativo o WSL2) para compilar el runtime `glibc` + shims en C.

1. Compilar runtime y shims en C:
   ```powershell
   # Windows (PowerShell + WSL2 Ubuntu 24.04)
   .\scripts\build_runtime.ps1
   ```
   ```bash
   # Linux / WSL
   ./scripts/build_runtime.sh
   ```
2. Correr tests unitarios y generar APKs:
   ```bash
   ./gradlew testDebugUnitTest assembleRelease
   ```
   Los APKs quedan en `app/build/outputs/apk/release/Spoticast-*-release.apk`.

### CI / GitHub Actions

El workflow [`.github/workflows/build.yml`](.github/workflows/build.yml) compila y cachea los paquetes Termux `glibc`, ejecuta `testDebugUnitTest` + `assembleRelease` firmado con los secrets `SIGNING_*` y en tags `v*` publica automáticamente el GitHub Release con los 3 APKs adjuntos. Los `.so` en `app/src/main/jniLibs/` están en `.gitignore`.

</details>

---

## Licencia y créditos

- **Código fuente de Spoticast:** [MIT License](LICENSE).
- **Runtime `glibc`:** GNU LGPL v2.1+ (paquetes parcheados para Android obtenidos en tiempo de build desde [`termux-pacman/glibc-packages`](https://github.com/termux-pacman/glibc-packages)).
- **`libgcc_s` y `libatomic`:** GPL v3 con GCC Runtime Library Exception.
- Inspirado en **[SerafiniJose/rusty](https://github.com/SerafiniJose/rusty)**.
- Diseñado para ejecutarse junto con **[spotify/soloist](https://github.com/spotify/soloist)** (Spoticast no incluye binarios de Soloist ni claves API).
- Spoticast no está afiliado ni respaldado por Spotify AB.

---

# ENGLISH

---

<p align="center">
  <img src="docs/spoticast-banner.png" alt="Spoticast logo" width="100%" />
</p>

# Spoticast

**Turn any old Android phone or tablet into an always-on, 24/7 Spotify Connect smart speaker.**

No root, no Termux, no weird cables, and no messing around with the terminal. Just install the app, follow 5 guided steps, and that forgotten phone sitting in a drawer becomes your dedicated **Spotify Connect** receiver, powered by the official **[Spotify Soloist](https://github.com/spotify/soloist)** client.

**[Download the latest release on GitHub Releases](https://github.com/aspidzon/spoticast/releases)**

> **Legal notice:** Spoticast does **not** bundle or redistribute the Spotify Soloist binary or any API keys. The app guides you through creating your own free key on Spotify for Developers and downloads the official binary directly from Spotify's servers.

---

## What can you do with Spoticast?

- **24/7 music playback even with the screen off:** leave it plugged into your speakers and control everything from your main phone or PC.
- **Rusty-inspired "Now Playing" screen:** animated ambient background using the album cover's colors, smooth crossfades between covers, and large controls designed to be readable from across the room.
- **Standby mode / OLED clock:** when nothing is playing, it smoothly fades into a minimalist pure-black clock (with subtle pixel shifting to protect OLED displays).
- **Persistent notification with a Stop button:** always know when Spoticast is active and shut everything down with a single tap.
- **In-app updates:** checks for new releases on GitHub and opens the installer directly.
- **Bilingual (Spanish & English):** adapts to your system language, or lets you pick your preferred language in Settings.
- **Punch-hole camera integration:** keeps the top area clear so content isn't covered on devices like the Galaxy S10e, and emits an iOS AirDrop/NameDrop-style light wave right from the camera cutout whenever a Spotify Connect session starts.

---

## What do you need?

1. A phone or tablet running **Android 8.0 or higher** (no root or Termux required).
2. A **Spotify Premium** account (required by Spotify Soloist / Connect).
3. **2 minutes** to generate your free API key (`spak_...`) on Spotify for Developers.

---

## Step-by-step installation (in 3 minutes)

### 1. Download the right file
Head to **[GitHub Releases](https://github.com/aspidzon/spoticast/releases)** and download the APK for your device:

| File | Which device is it for? |
| --- | --- |
| `Spoticast-arm64-v8a-release.apk` | Most phones and tablets (64-bit) — **recommended** |
| `Spoticast-armeabi-v7a-release.apk` | Very old devices (32-bit) |
| `Spoticast-universal-release.apk` | If you're not sure which one to pick (works on both) |

### 2. Install it
Open the downloaded APK and allow *"Install unknown apps"* if Android prompts you.
*(If Google Play Protect shows a generic warning because the app isn't on the Play Store, tap **More details → Install anyway**.)*

### 3. Complete the setup wizard (5 steps)
1. **Spotify Soloist API key:** open the official page directly on your phone—or tap **Share / Copy link** to open it on your computer—paste your `spak_...` key, and accept the terms. It is stored encrypted on your device.
2. **Receiver name:** choose how you want it to show up in Spotify Connect (e.g., *Living Room*, *Kitchen*, *Bedroom*).
3. **Automatic Soloist download:** tap download and Spoticast fetches the official binary for your device (or pick a manually downloaded `.tar.gz` file).
4. **24/7 operation:** disable battery optimization and allow notifications so Android doesn't kill the app when the screen turns off.
5. **How to connect:** watch the quick animated guide, open Spotify on your phone or PC, tap the **Connect** icon, and select your Spoticast device.

---

## Useful gestures & shortcuts

- **Tap the album art:** Play / Pause.
- **Swipe the album art left:** next track.
- **Swipe the album art right:** previous track.
- <img src="docs/pill-device.png" alt="Device pill" width="150" align="absmiddle" /> **Long-press the name (top-left):** rename the receiver *(single-tap previews the camera connection wave)*.
- <img src="docs/pill-quality.png" alt="Quality badge" width="75" align="absmiddle" /> **Long-press the quality badge (top-right):** select audio quality (*Auto, Lossless, 320, 160, 96, or 24 kbps*). It also displays the actual quality currently reported by Soloist.
- <img src="docs/pill-moon.png" alt="Screensaver icon" width="43" align="absmiddle" /> **Moon icon:** fade into the OLED standby clock.
- **Android Back button:** returns from Settings, dismisses the screensaver, or goes back a step in the setup wizard.

---

## Frequently Asked Questions

**Does music keep playing if I turn off the phone's screen?**
Yes. If you leave *"Keep screen on"* disabled in Settings and have turned off battery optimization, music keeps playing 24/7 with the screen off.

**Why do I have to download Soloist and paste my own API key?**
Under Spotify's legal terms, bundling or redistributing the Soloist binary or personal API keys inside the repository or APK is not allowed. That's why each user uses their own key and the app downloads the binary directly from Spotify.

**What happens after 90 days when the Soloist build expires?**
Official Soloist builds expire every 90 days. When that happens (`exit code 10`), Spoticast displays a prompt to download the new version with a single tap, **without losing your device name, API key, or settings**.

**How do I update Spoticast?**
Go to **Settings → Check for updates**. If a new version is available, it downloads it and automatically launches the Android installer.

**What happens if I change the receiver name or audio quality while music is playing?**
Spoticast saves the current track and exact timestamp, restarts Soloist, and seamlessly resumes playback right where it left off.

---

<details>
<summary><strong>For developers: architecture, building, and CI</strong></summary>

### Architecture

```text
[Spotify App on your phone/PC]
        │  (Spotify Connect + mDNS multicast)
        ▼
[SoloistService (ForegroundService · WakeLock · WifiLock · MulticastLock)]
        │
        ├── glibc 2.44 (Android-patched) dynamic linker (libglibc_ld.so --inhibit-cache --library-path ...)
        │       └── filesDir/soloist/soloist (downloaded by the user)
        │               ├── LD_PRELOAD: libspoticast_compat.so ──► DnsBridgeServer (127.0.0.1) ──► InetAddress
        │               ├── dlopen: libpulse.so.0 (C shim) ──────► AudioBridgeServer (127.0.0.1) ─► AudioTrack
        │               └── TLS CA bundle ◄──────────────────────── AndroidCAStore PEM
        │
        └── Local WebSocket API (ws://127.0.0.1:<ws.port>)
                ▼
[Jetpack Compose UI: Now Playing · OLED Screensaver · Settings & Logs]
```

- **Rootless Linux runtime:** `glibc 2.44` patched for Android's `seccomp` (from `termux-pacman/glibc-packages`, avoiding `SIGSYS` / exit code 159) + `gcc-libs-glibc`, packaged per ABI (`arm64-v8a` and `armeabi-v7a`).
- **Audio bridge (`libpulse.so.0` → `AudioTrack`):** C shim linked with `-Wl,-z,defs` exporting the 48 `pa_*` symbols that `soloist` loads via `dlopen`, streaming 32-bit float PCM over TCP loopback to `AudioBridgeServer` (~600 ms buffer, `AudioTrack` reuse, mute + 25 ms fade-out before flush, 25 ms silence preroll and 30 ms fade-in, automatic recovery on `ERROR_DEAD_OBJECT`).
- **DNS/TLS/process compatibility (`libspoticast_compat.so`):** `LD_PRELOAD` intercepting `getaddrinfo`/`gethostbyname` to `DnsBridgeServer`, diagnostic `SIGSYS` handler, `PR_SET_PDEATHSIG`, and exporting `AndroidCAStore` to `ca-certificates.crt`.
- **Why `targetSdk = 28`?** Just like Termux, Spoticast is designed for distribution outside the Play Store and keeps the `untrusted_app_27` SELinux domain so it can execute the user-downloaded binary in `filesDir` via the bundled dynamic linker.
- **R8 & APK size:** `isMinifyEnabled = true` + `isShrinkResources = true` trims release APKs down to ~3.8 MB (`arm64-v8a`) / ~5.5 MB (`universal`).

### Building from source

Requirements: JDK 17+, Android SDK (`platforms;android-36`, `build-tools;35.0.0`), and **Ubuntu 24.04+** (native or WSL2) to build the `glibc` runtime and C shims.

1. Build the runtime and C shims:
   ```powershell
   # Windows (PowerShell + WSL2 Ubuntu 24.04)
   .\scripts\build_runtime.ps1
   ```
   ```bash
   # Linux / WSL
   ./scripts/build_runtime.sh
   ```
2. Run unit tests and build APKs:
   ```bash
   ./gradlew testDebugUnitTest assembleRelease
   ```
   The resulting APKs are output to `app/build/outputs/apk/release/Spoticast-*-release.apk`.

### CI / GitHub Actions

The [`.github/workflows/build.yml`](.github/workflows/build.yml) workflow builds and caches the Termux `glibc` packages, runs `testDebugUnitTest` + `assembleRelease` signed using the `SIGNING_*` secrets, and on `v*` tags automatically publishes a GitHub Release with all 3 APKs attached. The `.so` files in `app/src/main/jniLibs/` are listed in `.gitignore`.

</details>

---

## License & credits

- **Spoticast source code:** [MIT License](LICENSE).
- **`glibc` runtime:** GNU LGPL v2.1+ (Android-patched packages fetched at build time from [`termux-pacman/glibc-packages`](https://github.com/termux-pacman/glibc-packages)).
- **`libgcc_s` and `libatomic`:** GPL v3 with the GCC Runtime Library Exception.
- Inspired by **[SerafiniJose/rusty](https://github.com/SerafiniJose/rusty)**.
- Built to run alongside **[spotify/soloist](https://github.com/spotify/soloist)** (Spoticast does not include Soloist binaries or API keys).
- Spoticast is not affiliated with or endorsed by Spotify AB.
