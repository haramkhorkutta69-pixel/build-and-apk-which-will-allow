# StreamKiosk

A local-first Android kiosk WebView application designed to run any configured URL in fullscreen while blocking ads, preventing users from leaving the app, and keeping video/audio streams playing smoothly.

## Features

- **Local PIN-Protected Admin Panel** (`AdminActivity`):
  - Add/edit the target URL (`https://`, `http://`, `http://localhost:...`, LAN IPs like `192.168.x.x`).
  - Save and switch between multiple local URL presets.
  - Default Admin PIN is `1234` (stored locally with salted SHA-256 once updated).
  - Secret gesture to open Admin from fullscreen: **Tap top-left corner 5 times** (within 2.5 seconds) or press **Volume Up + Volume Down** (or Menu/Settings key on TV remotes).
- **Never Leave App (Kiosk Mode)** (`MainActivity`):
  - Immersive chromeless fullscreen WebView (no address bar, hides system navigation/status bars).
  - Blocks external app intents (`intent://`, `market://`, `tel:`, `mailto:`) and keeps `target="_blank"` / `window.open` navigation inside the app.
  - Back button navigates WebView history and never exits the app at root.
  - Optional Android Screen Pinning (`startLockTask()`), Keep Screen Always On, and Auto-Start on Boot (`BootReceiver`).
- **Local Ad & Popup Blocker** (`AdBlocker`, `adblock_hosts.txt`):
  - Intercepts requests locally against a bundled host blocklist, custom admin-blocked domains, and VAST/VPAID/ad-script URL patterns while preserving `.m3u8`/`.mpd`/`.ts`/`.mp4` streams.
  - Blocks popunders and injects cosmetic CSS/JS to hide ad containers without breaking `<video>` players.
- **Smooth Streaming & Keep-Alive** (`KeepAliveService`):
  - Hardware-accelerated WebView layer, HTML5 fullscreen video handler (`onShowCustomView`), autoplay support, mixed-content support, DRM/Protected Media permission grant, automatic renderer recovery, and auto-reconnect on network drops.
  - Foreground Keep-Alive service holding a partial `WakeLock` and high-performance/low-latency `WifiLock`.

## Building the APK

### Option 1: GitHub Actions (Automatic APK Build)
1. Connect this project to a GitHub repository (tap the GitHub icon at the top of the chat).
2. GitHub Actions automatically runs [build-apk.yml](.github/workflows/build-apk.yml) on push and produces downloadable `StreamKiosk-debug-apk` and `StreamKiosk-release-apk` artifacts.

### Option 2: Local Android Studio / Gradle
1. Open this folder in **Android Studio** (or run `gradle assembleDebug` with JDK 17 + Android SDK 34 installed).
2. Install `app/build/outputs/apk/debug/app-debug.apk` or `app/build/outputs/apk/release/app-release.apk` onto your Android device.
