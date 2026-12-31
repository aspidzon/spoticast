# Project Memory — Spoticast

> Durable, verified facts discovered across sessions. Keep entries short, factual, and current. Remove obsolete entries; never store secrets or temporary debug logs.

## Codebase Quirks & Verified Gotchas
- **No local builds**: User explicitly forbids running Gradle APK builds on their local machine; CI (`.github/workflows/build.yml`) handles runtime compilation, unit tests, and signed release APKs on push/tag.
- **`AudioTrack` pause-retention**: Keeping `sharedTrack` alive (muted, paused, flushed) across track boundaries avoids audible DAC pop into external speakers.
- **API 26–32 connect wave**: Galaxy S10e runs Android 12 (API 31), which uses the `drawBitmapMesh` foreground snapshot path in `CameraConnectWaveOverlay.kt` (AGSL shader is API 33+ only).
- **`LogStore` lazy emission**: `LogStore` only allocates a snapshot list for `StateFlow` when `subscriptionCount > 0` (Settings open); `SettingsScreen` calls `LogStore.syncSnapshot()` on entry.
- **Shared HTTP stack**: `SpoticastApp.sharedHttpClient` is shared across Coil (`ImageLoaderFactory`), `SoloistWebSocketClient`, `SoloistDownloader`, and `AppUpdater` via `.newBuilder()` so only one OkHttp `Dispatcher`/`ConnectionPool` exists.

## Domain & Business Rules
- **24/7 availability beats aggressive sleep**: Receiver must remain reachable over Spotify Cloud Connect even from abroad (WAN), so `PARTIAL_WAKE_LOCK` + `WIFI_MODE_FULL_HIGH_PERF` + `MulticastLock` stay held while Soloist runs (avoiding `WIFI_MODE_FULL_LOW_LATENCY`).
- **Screen-off SFX**: Connect/disconnect cast sounds must play even when the screen is off (`SoloistService` owns audio feedback; vibration is skipped with screen off).

## Environment & Tooling Notes
- GitHub Releases trigger on `refs/tags/v*` in `.github/workflows/build.yml` and automatically build & attach signed `arm64-v8a`, `armeabi-v7a`, and `universal` APKs.
- In-app `AppUpdater` reads `https://api.github.com/repos/aspidzon/spoticast/releases?per_page=10`.
