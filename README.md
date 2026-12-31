# Rustify Mobile 0.2.6

Rustify Mobile is a phone music app that plays Spotify tracks on the phone itself. It is a phone rebuild inspired by the Overglow desktop project: a Rust core does login, playback, audio downloads, settings, lyrics, the Spotify catalog and storage work (the Kotlin shell fetches album artwork and paints the Canvas video), and a small Kotlin shell draws the interface with native Android views and canvas code. There is no WebView, no Java and no embedded browser.

- Package: `io.github.twinighted.rustifymobile`
- Version: `0.2.6` (versionCode `20600`)
- Target: arm64-v8a, Android 13+ (minSdk 33), compiled and targeted against Android 16 (API 36)
- Release APK: `android-out/rustify-mobile-0.2.6-arm64-v8a.apk`

## What is in the app

- **Look**: the song colour fills every screen and glows behind liquid-glass controls. Buttons are round glass pills with a glow and bright rims. The bottom tab bar is connected glass with a sliding bubble, and it refracts (blur only while you touch it). The Fredoka One font is used everywhere. An "AMOLED True Black when idle" option turns the screen black while nothing plays.
- **Splash**: a GPU shader (AGSL) paints the song-colour light in real time. The exact Spotify logo (green circle `#1ED760`, three black waves, transparent background) pops in, holds until the UI is ready, then bursts out. The splash shows on fresh starts only, never when you return from the background. Its shader is compiled once and cached on the UI thread.
- **Icon**: adaptive icon with the same Spotify circle on a transparent background, so the launcher mask gives a round icon (not a rounded-square tile). A monochrome layer is included for themed icons. Render check: `preview/icon-splash-preview.png`.
- **Full song player** (tap a song or the mini player): big album art over the song-colour glow, title and artist, progress bar and time, round liquid-glass play/pause, next and previous buttons with glow and bright rims, shuffle, repeat, lyrics, canvas, favourite, download, DJ, queue, share and swipe-down to the mini player. The song-colour background fills the screen behind the glass.
- **On-device playback**: the phone plays the audio itself with the same Rust player crates as the user's Rustify fork (`rustify-core`, `rustify-audio`, `rustify-player`). The Rust core gets a session with the desktop client pairing login, fetches the audio key and encrypted audio segments, decrypts the OGG Vorbis audio, decodes it with Symphonia and plays it through the Android AAudio sink (cpal). The Rust core orders smart shuffle, and queue, shuffle, repeat, seek, volume, auto-advance and next/previous all run in the Rust player. No second device is needed.
- **Playback and power rules**: a quiet foreground service keeps audio alive while the app is in the background or the screen is off. While paused or hidden there are no playback polls or progress repaints, and the progress bar and time freeze while hidden and resume when shown. A 1 Hz watchdog heartbeat runs only while the app is in the foreground. Touch only: no keyboard keys, no media keys and no MediaSession.
- **Library and discovery**: Home, Search, Library (playlists, albums, artists, liked songs, downloads), detail screens for playlists, albums and artists, queue, smart shuffle (avoids two songs by the same artist in a row), auto-advance, sleep timer, DJ mix from recent, top and liked songs.
- **Login**: Spotify device pairing. Tap Sign in, the app shows a short code and opens `spotify.com/pair` in your browser, you type the code and approve access. The pairing request asks for the scopes the real screens use: `streaming`, `user-library-read`, `user-library-modify`, `user-follow-read`, `user-read-recently-played`, `user-top-read`, `playlist-read-private` and `playlist-read-collaborative` (plus harmless desktop-client extras). If Spotify's token grant line leaves out any needed scope, the engine stops before saving the session and the login screen shows: `Spotify did not grant access to: <scopes>. Open spotify.com/account/apps, remove Rustify Mobile, then sign in again.` The app polls the token endpoint only while the login screen is visible and the app is in front. Tokens are refreshed by the Rust core and stored encrypted on the phone with an Android Keystore key. They never leave the phone. After approval, Home, Search, Library, detail screens, the mini player and the full player switch to the real signed-in Spotify data, titles, artists and album art (art is decoded near its display size).
- **Downloads**: Download saves the real Spotify audio for a track (decrypted OGG Vorbis) in the app's files folder, together with track info, artwork and lyrics. Downloaded tracks play offline from the pinned cache. Removing a download deletes the pinned audio. The audio quality setting (Auto, 320, 160, 96) caps the bitrate the Spotify audio client asks for, for both streaming and downloads.
- **Canvas**: when the Spotify canvas lookup returns an MP4 URL for the current track, the Canvas panel plays it with the platform video player. When no canvas exists the panel shows a placeholder.
- **Network**: HTTPS only with certificate checks (rustls + webpki roots). The Rust core talks to Spotify accounts, the Spotify catalog (Pathfinder GraphQL and spclient), audio hosts (audio keys and audio files) and LRCLIB (lyrics); it follows the proxy setting. Album artwork is fetched over HTTPS with the platform TLS stack. The Canvas video streams over HTTPS with the platform media stack.
- **Settings**: AMOLED idle, pulse colour (song colour or custom), custom colour, glass bar opacity, outline opacity, smart shuffle, auto-advance, canvas in Now Playing (shows or hides the Canvas chip and panel), sleep timer, audio quality (streaming and downloads), custom CSS variables, proxy, sign out, demo preview (signed out only).
- **Stability**: crash guard writes `last-crash.txt` in the app files folder and mirrors it to `Android/data/io.github.twinighted.rustifymobile/files/last-crash.txt`; the next start shows an error screen. A watchdog writes `watchdog-report.txt` if the UI thread stalls. All JNI calls are wrapped and the app starts in a safe state if the Rust core cannot load.

## Honest limits

- **No librespot.** The playback engine is the user's own Rustify engine, ported from the fork's `android-mobile` branch, not librespot.
- **429 and rate limits**: Spotify's public Web API (`api.spotify.com/v1`) rate-limits the desktop pairing client with HTTP 429, even on the first call after a fresh sign-in. Home, Search, Library, detail pages, likes and the profile therefore read the catalog through the same desktop endpoints as the Rustify fork: Pathfinder GraphQL (`api-partner.spotify.com/pathfinder/v2/query`) and spclient (`spclient.wg.spotify.com`). The account name is read from spclient, not `/v1/me`, and the public Web API is only a fallback for unmapped paths. The audio key endpoint (`/playplay/v1/key`) and playback endpoints can also rate-limit sessions from the desktop pairing flow. On an HTTP 429 the Rust core reads `Retry-After` (default 60 seconds, capped at 300 seconds) and backs off: further calls during that window return immediately with a friendly "Spotify is busy" message instead of hitting Spotify again. A failed track shows a "Playback problem" card with Retry (which replays the current queue and track) and Close; a failed Home, Search, Library or detail load shows a short message with a Retry button. The app never falls back to demo tracks.
- **Not tested on a physical device or emulator.** There were no Spotify account credentials and no Android device in the build environment. The build is verified by Rust compilation, host unit tests, Kotlin compilation, APK checks and unauthenticated endpoint checks only. Real login approval, audio output, AAudio on the phone, downloads, Canvas playback and background survival still need a check on the phone.
- **Demo preview** is offline and has no audio: it shows a small invented catalog with a preview clock to check the interface and battery rules without an account. It is offered only while signed out (the onboarding Home card and the core-missing error screen); it is never saved and a signed-in session always uses real Spotify data. Demo downloads keep metadata only.
- **Background playback** uses one quiet foreground service notification with no controls and a partial wake lock while it runs. The app does not ask for notification permission, so on Android 13+ the notification can be hidden in the drawer (Android still shows the service in its task manager). If Android kills the process while hidden, playback does not resume by itself. If the queue ends while the app is hidden, the notification can stay until the app is opened again because the UI stops polling in the background.
- **Old sessions**: a session from the older PKCE login is cleared once on upgrade; sign in again with the pairing code.
- **Proxy** settings apply to the Rust core's HTTPS clients; a client created before a proxy change may keep the old route until the app restarts. Image and Canvas loading use the direct connection.
- **Canvas availability**: the lookup uses Spotify's web GraphQL endpoint. If Spotify changes that endpoint or refuses the session, the panel shows its placeholder instead of video.
- A hard native abort (for example a segfault inside the Rust core) cannot be caught by the Java crash handler. Rust panics are caught and written to `last-crash.txt`.

## Project layout

```
android/                      Android app (Gradle, AGP 8.13.2, Kotlin 2.3.21, JDK 17)
  app/src/main/kotlin/...     Kotlin shell (no Java, no WebView, no AndroidX)
  app/src/main/res/           icons, font, colors, themes, network config
  app/src/main/jniLibs/       librustify_core.so (generated by scripts/build-rust.sh)
rust/                         rustify-android-core crate (JNI cdylib)
  src/lib.rs                  JNI exports, Web API fallback, lyrics, smart shuffle, crash logs
  src/data.rs                 Home/Search/Library/detail from Pathfinder GraphQL and spclient
  src/data_format.rs          query and JSON helpers with host tests
  src/engine.rs               login, player, downloads and canvas bridge
  vendor/                     ported fork crates: rustify-core, rustify-audio,
                              rustify-player, rustify-proto, symphonia-codec-vorbis
scripts/build-rust.sh         Builds the Rust core for arm64-v8a with the NDK
scripts/build-apk.sh          Rust core -> release APK -> verify
scripts/verify-apk.sh         Signature, package, version, SDK, ABI, guard checks
preview/                      Rendered icon and splash check (HTML + PNG)
.github/workflows/android.yml Android CI: Rust tests, Rust build, APK build, verify
```

## Build and test

Requirements: JDK 17, Android SDK with platform 36, build-tools 36.0.0, NDK 27.2.12479018, Rust with the `aarch64-linux-android` target.

```bash
# 1. Rust core tests (host, without the audio engine feature)
cd rust && cargo test --no-default-features && cd ..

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
- The app talks only to Spotify hosts (accounts, catalog GraphQL/spclient, audio key and audio file hosts, Canvas and image CDNs) and LRCLIB (`lrclib.net`) for lyrics, all over HTTPS with certificate verification.
- Downloaded audio is stored unencrypted in the app's private files folder (`files/audio/pinned`) so it plays offline. Signing out does not delete it; use the Downloads card in Settings to clear it.
