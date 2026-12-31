# Spoticast

> Project-specific instructions for agents. Global rules (language, autonomy, safety gates, security, design, architecture, SEO) already live in `~/.gemini/GEMINI.md` and `~/.gemini/config/rules/`—do not duplicate them here.

## Hard Rules (Carved in Stone)
- **NEVER run local Gradle APK builds on the user's computer** (`assembleDebug`, `assembleRelease`, `bundle*`, `build`, `scripts/build_runtime.*`). All APK builds, native runtime packaging, and release verification run in GitHub Actions (`.github/workflows/build.yml`) on push to `main` and on `v*` tag releases.
- **24/7 Always-Reachable Spotify Connect Receiver**: Spoticast must stay permanently online and discoverable from anywhere in the world (Spotify Cloud Connect dealer WebSocket + LAN mDNS) as long as the service is running.
  - **NEVER** release `PARTIAL_WAKE_LOCK` while Soloist is running (suspending the process drops Spotify's cloud dealer WebSocket, OAuth refresh, and NAT keepalive).
  - **NEVER** drop Wi-Fi association while the screen is off: hold `WifiManager.WIFI_MODE_FULL_HIGH_PERF` + `MulticastLock` while Soloist runs (avoid `WIFI_MODE_FULL_LOW_LATENCY`, which disables 802.11 power-save continuously for gaming/VoIP latency).
  - Optimize battery strictly by eliminating unnecessary CPU/GPU/UI/network wakeups, background UI work, allocations, polling, and dead code—never by letting Soloist or Wi-Fi disconnect.
- **Screen-Off Connect/Disconnect SFX**: Connect and disconnect cast sounds (`ConnectFeedbackEngine`) must play whether the screen is ON or OFF (driven by `SoloistService`; skip vibration motor when screen is off).

## Stack & Key Paths
- **App**: Android (Kotlin 2.1, Jetpack Compose, Material 3, Coroutines, OkHttp, Coil, Kotlinx Serialization), `minSdk 26`, `targetSdk 28` (intentional, see Gotchas), `compileSdk 36`.
- **Native shims**: C (`native/pulse_shim/libpulse_shim.c`, `native/compat_shim/libspoticast_compat.c`) built in CI via `scripts/build_runtime.sh` into `app/src/main/jniLibs/`.
- **Key directories**:
  - `app/src/main/java/dev/spoticast/app/service/` — `SoloistService` (foreground supervisor, locks, notification, screen-off SFX), `BootReceiver`
  - `app/src/main/java/dev/spoticast/app/bridge/` — `AudioBridgeServer` (loopback PCM -> `AudioTrack`), `DnsBridgeServer` (DNS + `getifaddrs` bridge)
  - `app/src/main/java/dev/spoticast/app/ws/` — `SoloistWebSocketClient`, `SoloistModels`
  - `app/src/main/java/dev/spoticast/app/runtime/` — `RuntimeManager`, `SoloistDownloader`, `LogStore`
  - `app/src/main/java/dev/spoticast/app/ui/` — `nowplaying/`, `screensaver/`, `onboarding/`, `settings/`, `components/`, `theme/`
  - `.github/workflows/build.yml` — CI test + native runtime + signed release APK + GitHub Release pipeline

## Release & CI Workflow
- **Do not build APKs locally.** Verify changes by careful code review / `git diff`, then commit and push to GitHub (always confirm before pushing unless explicitly instructed).
- **Versioning & Release**:
  - Bump `versionName` in `app/build.gradle.kts` (`versionCode` is derived automatically from `git rev-list --count HEAD`).
  - Push `main` and push a matching `v<versionName>` tag (`git tag vX.Y.Z; git push origin main vX.Y.Z`).
  - GitHub Actions runs `./gradlew testDebugUnitTest assembleRelease --no-daemon` and publishes signed `Spoticast-arm64-v8a-release.apk`, `Spoticast-armeabi-v7a-release.apk`, and `Spoticast-universal-release.apk` directly to the GitHub Release (and the in-app `AppUpdater` picks it up automatically).

## Sensitive Areas & Gotchas
- **`targetSdk = 28` is intentional**: keeps sideloaded APK in `untrusted_app_27` SELinux domain so downloaded Soloist ELF binaries in `filesDir` can execute via bundled `libglibc_ld.so` without Android 10+ W^X blocks.
- **`SoloistProcessSpawner`**: must remain a single permanent OS thread because Linux `PR_SET_PDEATHSIG` fires when the forking thread exits.
- **Persistent `AudioTrack` in `AudioBridgeServer`**: kept paused & flushed between tracks on purpose to prevent loud DAC power-cycle pops into external amplifiers/speakers.
- **Primary target hardware**: Unplugged Samsung Galaxy S10e (Android 12 / API 31, 60Hz AMOLED with punch-hole cutout, heavily degraded battery) wired into a sound system—cannot stay plugged into a charger due to ground-loop audio noise.

## Related Project Docs
- Durable project memory: `MEMORY.md`
