# Rustify Mobile 0.2.6

Rustify Mobile is a phone music app that replaces Spotify on Android. It is a phone rebuild inspired by the Overglow desktop project: a Rust core does the Spotify API, login, settings, lyrics and storage work (the Kotlin shell fetches album artwork), and a small Kotlin shell draws the interface with native Android views and canvas code. There is no WebView and no embedded browser.

- Package: `io.github.twinighted.rustifymobile`
- Version: `0.2.6` (versionCode `20600`)
- Target: arm64-v8a, Android 13+ (minSdk 33), compiled and targeted against Android 16 (API 36)
- Release APK: `android-out/rustify-mobile-0.2.6-arm64-v8a.apk`

## What is in the app

- **Look**: the song colour fills every screen and glows behind liquid-glass controls. Buttons are round glass pills with a glow and bright rims. The bottom tab bar is connected glass with a sliding bubble, and it refracts (blur only while you touch it). The Fredoka One font is used everywhere. An "AMOLED True Black when idle" option turns the screen black while nothing plays.
- **Splash**: a GPU shader (AGSL) paints the song-colour light in real time. The exact Spotify logo (green circle `#1ED760`, three black waves, transparent background) pops in, holds until the UI is ready, then bursts out. The splash shows on fresh starts only, never when you return from the background. Its shader is compiled once and cached on the UI thread.
- **Icon**: adaptive icon with the same Spotify circle on a transparent background, so the launcher mask gives a round icon (not a rounded-square tile). A monochrome layer is included for themed icons. Render check: `preview/icon-splash-preview.png`.
- **Full song player** (tap a song or the mini player): big album art over the song-colour glow, title and artist, progress bar and time, round liquid-glass play/pause, next and previous buttons with glow and bright rims, shuffle, repeat, lyrics, canvas, favourite, download, DJ, queue, share and swipe-down to the mini player. The song-colour background fills the screen behind the glass.
- **Playback and power rules**: music keeps playing in the background and with the screen off (Spotify Connect playback continues on the Spotify device). While paused or hidden there are no playback polls or progress repaints, and the progress bar and time freeze while hidden and resume when shown. A 1 Hz watchdog heartbeat runs only while the app is in the foreground. Touch only: no keyboard keys and no media keys.
- **Library and discovery**: Home, Search, Library (playlists, albums, artists, liked songs, downloads), detail screens for playlists, albums and artists, queue, smart shuffle (avoids two songs by the same artist in a row), auto-advance, sleep timer, DJ mix from recent, top and liked songs.
- **Login**: Spotify Authorization Code with PKCE in the browser with your own Spotify developer app Client ID. Redirect URI: `rustifymobile://callback`. Tokens are refreshed by the Rust core and stored encrypted on the phone with an Android Keystore key. They never leave the phone.
- **Network**: HTTPS only with certificate checks (rustls + webpki roots). The Rust core talks to the Spotify Web API, Spotify accounts and LRCLIB. Album artwork is fetched directly from Spotify image CDN hosts over HTTPS with the platform TLS stack.
- **Settings**: AMOLED idle, pulse colour (song colour or custom), custom colour, glass bar opacity, outline opacity, smart shuffle, auto-advance in demo preview, canvas in Now Playing (shows or hides the Canvas chip and panel), sleep timer, artwork quality for offline downloads, custom CSS variables, proxy (HTTP proxy used by the Rust core), sign out, demo preview.
- **Stability**: crash guard writes `last-crash.txt` in the app files folder and mirrors it to `Android/data/io.github.twinighted.rustifymobile/files/last-crash.txt`; the next start shows an error screen. A watchdog writes `watchdog-report.txt` if the UI thread stalls. All JNI calls are wrapped and the app starts in a safe state if the Rust core cannot load.

## Honest limits

- **Spotify audio streaming (DRM) is not implemented.** Real mode uses the Spotify Web API and Spotify Connect to control playback on an active Spotify device (phone, desktop or speaker). The app itself does not decode Spotify audio.
- **Demo preview** is offline and has no audio: it shows a small invented catalog with a preview clock to check the interface and battery rules without an account.
- **Downloads** save track info, artwork and lyrics for offline viewing only. Audio is not downloaded.
- **Canvas** shows a canvas panel when a track has a canvas URL; there is no canvas provider, so it shows a placeholder.
- **Proxy** settings apply to the Rust core's HTTPS client (HTTP proxy for Spotify and lyrics). Image loading uses the direct connection.
- If Android closes the app while the Spotify login page is open, the login attempt cannot continue; start the sign in again.
- A hard native abort (for example a segfault inside the Rust core) cannot be caught by the Java crash handler. Rust panics are caught and written to `last-crash.txt`.
- **Not tested on a physical device or emulator.** The build is verified by compilation, unit tests and APK checks. On-device CPU, memory and battery numbers are targets, not measurements.

## Project layout

```
android/                      Android app (Gradle, AGP 8.13.2, Kotlin 2.3.21, JDK 17)
  app/src/main/kotlin/...     Kotlin shell (no Java, no WebView, no AndroidX)
  app/src/main/res/           icons, font, colors, themes, network config
  app/src/main/jniLibs/       librustify_core.so (generated by scripts/build-rust.sh)
rust/                         rustify-core crate (JNI cdylib)
scripts/build-rust.sh         Builds the Rust core for arm64-v8a with the NDK
scripts/build-apk.sh          Rust core -> release APK -> verify
scripts/verify-apk.sh         Signature, package, version, SDK, ABI, guard checks
preview/                      Rendered icon and splash check (HTML + PNG)
.github/workflows/android.yml Android CI: Rust tests, Rust build, APK build, verify
```

## Build and test

Requirements: JDK 17, Android SDK with platform 36, build-tools 36.0.0, NDK 27.2.12479018, Rust with the `aarch64-linux-android` target.

```bash
# 1. Rust core tests (host)
cd rust && cargo test && cd ..

# 2. Build the Rust core for the phone
scripts/build-rust.sh

# 3. Build the signed release APK and collect it in android-out/
cd android && ./gradlew :app:assembleRelease && cd ..
mkdir -p android-out
cp android/app/build/outputs/apk/release/app-release.apk android-out/rustify-mobile-0.2.6-arm64-v8a.apk

# 4. Verify signature, package, version, ABI, alignment and guard rails
scripts/verify-apk.sh android-out/rustify-mobile-0.2.6-arm64-v8a.apk
```

`scripts/build-apk.sh` runs steps 2 to 4 in one go. Set `ANDROID_HOME` and `JAVA_HOME` (the scripts fall back to the `/tmp` tool folders when they exist).

The release APK is signed with `android/rustify-mobile.keystore` (alias `rustify-mobile`, store and key password `rustify-mobile`). This is a development key kept in the repository so the APK installs and updates on the test phone.

## Network and privacy

- No analytics, no ads, no third-party SDKs.
- Spotify tokens stay on the phone, encrypted with a key that never leaves the Android Keystore.
- The app talks only to Spotify Web API and accounts hosts (`api.spotify.com`, `accounts.spotify.com`), LRCLIB (`lrclib.net`) and Spotify image CDN hosts for album art, all over HTTPS with certificate verification.
