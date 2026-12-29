<p align="center">
  <img src="docs/logo.png" alt="Spoticast logo" width="128" />
</p>

# Spoticast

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
- **Respeto por las cámaras en la esquina:** deja libre la zona superior para no tapar el contenido en equipos como el Galaxy S10e.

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
- **Mantener apretado el nombre (arriba a la izquierda):** renombrar el receptor.
- **Mantener apretado el cartelito de calidad (arriba a la derecha):** elegir la calidad de audio (*Automática, Lossless, 320, 160, 96 o 24 kbps*). También muestra la calidad real que reporta Soloist en ese momento.
- **Ícono de la lunita:** fundirse al reloj de reposo OLED.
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
