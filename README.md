# Rustify Mobile 0.2.6

Rustify Mobile is a phone music app that plays Spotify tracks on the phone itself. It is a phone rebuild inspired by the Overglow desktop project: a Rust core does login, playback, audio downloads, settings, lyrics, the Spotify catalog and storage work (the Kotlin shell fetches album artwork and paints the Canvas video), and a small Kotlin shell draws the interface with native Android views and canvas code. There is no WebView, no Java and no embedded browser.

- Package: `io.github.twinighted.rustifymobile`
- Version: `0.2.6` (versionCode `20600`)
- Target: arm64-v8a, Android 13+ (minSdk 33), compiled and targeted against Android 16 (API 36)
- Release APK: `android-out/rustify-mobile-0.2.6-arm64-v8a.apk`

## What is in the app

- **Look**: the song colour fills every screen and glows behind liquid-glass controls. Buttons are round glass pills with a glow and bright rims. The bottom tab bar is connected glass with a sliding bubble, and it refracts (blur only while you touch it). The Fredoka One font is used everywhere. An "AMOLED True Black when idle" option turns the screen black while nothing plays. A "Transparent glass" option makes glass panels clear with a faint white sheen and bright rim instead of tinted frost; the glass bar opacity slider still sets the sheen strength. Scroll rows on Home, Search, Library, Settings and detail pages clip above the mini player and tab bar, so chrome never covers content. The mini player sits above the tab bar with a gap.
- **Splash**: the fresh-start sakura splash runs on the GPU with an AGSL shader on a black screen: a turning vortex of green, mint, pink and teal, soft rays from the centre, bright caustic light lines and two layers of twinkling round stars. Over it five green music notes and eight pink leaves orbit fast on different rings, spin and merge into the centre. The Spotify mark (green `#1ED760` circle, three black waves) snaps in with overshoot, ripple rings and a burst of about 140 green dots, then fades to pure black while the calm mark holds until the UI is ready. The shader compiles once and has a gradient fallback; the intro draws at about 60 fps and stops all callbacks while held, hidden or with the screen off. It shows on fresh starts only (not on return from the background or after a restored activity), plays at most once per process, and has no "rustify" text.
- **Translated lyrics**: songs in another language show an English translation under each original lyric line in smaller, dimmer text. Translation comes from Google Translate over HTTPS with certificate checks and the proxy setting, with no Premium account. Lines are matched one to one; if the service fails or returns a different line count, the original lines show alone and no text is invented. Tapping the 文A button toggles translations; the globe button shows the detected language. Captions read `Translated to English` or `Lyrics saved with this download`. The setting "Translated lyrics" turns it on or off, downloads keep translated lyrics, and results are cached per song (failures are remembered briefly, and a tap on 文A retries).
- **BPM reactive outlines**: the Rust player estimates the tempo locally from the decoded audio (100 Hz energy envelope with autocorrelation while the first 16 s decode, then it stops; no FFT or per-sample allocation). Glass pills, sliders, switches, the tab bar and the mini player pulse their rim and glow in the song colour on the beat, about 30 times a second. The pulse clock runs only while the app is in front, visible, playing, the setting is on and a tempo is known; it stops and clears the glow when paused, hidden or with the screen off. The setting "BPM reactive outlines" turns it on or off.
- **Icon**: adaptive icon with the same Spotify circle on a transparent background, so the launcher mask gives a round icon (not a rounded-square tile). A monochrome layer is included for themed icons. Render check: `preview/icon-splash-preview.png`.
- **Full song player** (tap a song or the mini player): huge edge-to-edge album art from the very top behind the status bar and cutout, fading into a soft misty wash made from the art colours (a cached blurred copy of the art melts into a quiet song-colour gradient). Under the art: title and artist on the left, favourite star and three-dot menu on the right. A small note icon row (shuffle, repeat, canvas, DJ) sits above a thin rounded progress bar with elapsed time on the left and remaining time on the right. Big centred white previous, play/pause and next controls sit wide apart on the wash. Below them is a volume slider with speaker icons at both ends, and at the bottom three glass icons open lyrics, connect and queue. A rounded sheet with a draggable handle opens the lyrics, queue, canvas, DJ, connect or more panels; the more panel holds download, copy song link and DJ, and canvas stays available when the setting is on. Favourite, download, share, canvas, queue, DJ, sleep timer, swipe-down to the mini player and back (closes a sheet first) all work as before.
- **Lyrics sheet**: a rounded glass sheet rises with a drag handle and a header that repeats a small rounded art thumbnail, title, artist, star and three dots. Lyrics are large, left-aligned lines; the current line is bigger and bright while the rest are dimmer, and the list scrolls smoothly to the current line when opened or when the song moves on. A round globe button sits bottom-left and a round 文A translate button bottom-right. English translations appear directly under each original line when on; the footer caption shows `Translated to English`, `Lyrics saved with this download`, a missing-translation note or the detected language. Tapping a synced line seeks to it.
- **On-device playback**: the phone plays the audio itself with the same Rust player crates as the user's Rustify fork (`rustify-core`, `rustify-audio`, `rustify-player`). The Rust core gets a session with the desktop client pairing login, fetches the audio key and encrypted audio segments, decrypts the OGG Vorbis audio, decodes it with Symphonia and plays it through the Android AAudio sink (cpal). The Rust core orders smart shuffle, and queue, shuffle, repeat, seek, volume, auto-advance and next/previous all run in the Rust player. No second device is needed.
- **Playback and power rules**: a quiet foreground service keeps audio alive while the app is in the background or the screen is off. While paused or hidden there are no playback polls or progress repaints, and the progress bar and time freeze while hidden and resume when shown. A 1 Hz watchdog heartbeat runs only while the app is in the foreground. Touch only: no keyboard keys, no media keys and no MediaSession.
- **Library and discovery**: Home, Search, Library (playlists, albums, artists, liked songs, downloads), detail screens for playlists, albums and artists, queue, smart shuffle (avoids two songs by the same artist in a row), auto-advance, sleep timer, DJ mix from recent, top and liked songs.
- **Login**: Spotify device pairing. Tap Sign in, the app shows a short code and opens `spotify.com/pair` in your browser, you type the code and approve access. The pairing request asks for the scopes the real screens use: `streaming`, `user-library-read`, `user-library-modify`, `user-follow-read`, `user-read-recently-played`, `user-top-read`, `playlist-read-private` and `playlist-read-collaborative` (plus harmless desktop-client extras). If Spotify's token grant line leaves out any needed scope, the engine stops before saving the session and the login screen shows: `Spotify did not grant access to: <scopes>. Open spotify.com/account/apps, remove Rustify Mobile, then sign in again.` The app polls the token endpoint only while the login screen is visible and the app is in front. Tokens are refreshed by the Rust core and stored encrypted on the phone with an Android Keystore key. They never leave the phone. After approval, Home, Search, Library, detail screens, the mini player and the full player switch to the real signed-in Spotify data, titles, artists and album art (art is decoded near its display size).
- **Downloads**: Download saves the real Spotify audio for a track (decrypted OGG Vorbis) in the app's files folder, together with track info, artwork and lyrics. Downloaded tracks play offline from the pinned cache. Removing a download deletes the pinned audio. The audio quality setting (Auto, 320, 160, 96) caps the bitrate the Spotify audio client asks for, for both streaming and downloads.
- **Canvas**: when the Spotify canvas lookup returns an MP4 URL for the current track, the Canvas panel plays it with the platform video player. When no canvas exists the panel shows a placeholder.
- **Network**: HTTPS only with certificate checks (rustls + webpki roots). The Rust core talks to Spotify accounts, the Spotify catalog (Pathfinder GraphQL and spclient), audio hosts (audio keys and audio files), LRCLIB (lyrics) and Google Translate (English lyric translation, short timeouts, run on its own thread so catalog screens never wait); it follows the proxy setting. Spotify catalog and song data stay on the phone. Album artwork is fetched over HTTPS with the platform TLS stack. The Canvas video streams over HTTPS with the platform media stack.
- **Settings**: AMOLED idle, transparent glass, pulse colour (song colour or custom), custom colour, glass bar opacity, outline opacity, custom CSS variables, smart shuffle, auto-advance, canvas in Now Playing (shows or hides the Canvas button and panel), translated lyrics, BPM reactive outlines, sleep timer, audio quality (streaming and downloads), proxy, sign out, demo preview (signed out only).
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
