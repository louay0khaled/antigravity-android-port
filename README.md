# Antigravity Android Port (our own)

Runs the **official Google Antigravity CLI** natively on an ARM64 Android
phone — no Termux, no proot, no root, no VPS.

## How it works

Google ships an official `android_arm64` build of the Antigravity CLI
(`agy`). Its own installer detects Android (`uname -o`) and fetches a Bionic
binary from the official update server:

- Manifest: `https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/android_arm64.json`
- The binary is a 64-bit ARM ELF, dynamically linked against the Android
  linker (`/system/bin/linker64`), needing only `liblog`, `libc`, `libm`,
  `libdl` — all present on every ARM64 Android device.

This app:

1. Downloads the latest official engine from Google's CDN on first run and
   verifies its **SHA-512** against the official manifest.
2. Extracts it to the app's private files and runs it directly
   (`targetSdk 28` keeps `exec()` from app storage working).
3. Signs in with the headless Google OAuth flow (URL + code, no browser
   needed inside the app).
4. Runs `antigravity remote-control start` as a foreground service, so the
   phone can be driven from the Remote Control dashboard at
   `https://antigravity.google.com` in any browser.

## Status

v1.0.0 — first build. Install engine → sign in → start daemon → open the
dashboard. Watch the in-app log; the `remote-control` daemon behaviour on
Android (no systemd) is verified on-device and iterated from the log.

## Build

GitHub Actions builds a debug APK on every push to `main`
(`Build APK` workflow → artifact `agy-port-debug-apk`).

Local build: `gradle assembleDebug` (JDK 17, Gradle 8.7, AGP 8.5.2).

## Requirements

- ARM64 Android phone (Android 8.0+; tested target: Redmi 14C, Android 14)
- ~250 MB free storage for the engine
- Internet for the first-run engine download (~64 MB)
- A Google account for Antigravity sign-in

## Notes

- The engine is Google's official binary, downloaded from Google's own
  servers at runtime and hash-verified. This repo contains no Google code.
- The workspace lives in the app's external files dir
  (`Android/data/com.louay.agyport/files/workspace`), reachable from any
  file manager.
- `targetSdk 28` is deliberate (see `app/build.gradle.kts`). This app is
  sideloaded, not published on Google Play.
