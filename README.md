# Rustify Mobile 0.2.6

Rustify Mobile is a phone music app that plays Spotify tracks on the phone itself. It is a phone rebuild inspired by the Overglow desktop project: a Rust core does login, playback, audio downloads, settings, lyrics, the Spotify catalog and storage work, and a small Kotlin shell draws the interface with native Android views. There is no WebView, no Java and no embedded browser.

- Package: `io.github.twinighted.rustifymobile`
- Version: `0.2.6` (versionCode `20600`)
- Target: arm64-v8a, Android 13+ (minSdk 33), compiled and targeted against Android 16 (API 36)
- Release APK: `android-out/rustify-mobile-0.2.6-arm64-v8a.apk`

## What is in the app

- **Song colours and look**: the app reads the playing song's album art on the phone and pulls out three colours (main colour, second accent and a dark base). A soft wash moves between these colours on the full player and on every screen. Dark art gives a dark smoky wash, pink art gives a pink wash, and green is used only when nothing plays. Palettes are cached per song. Buttons are round glass pills with a glow and bright rims; the bottom bar is connected glass with a sliding bubble, and it refracts (blur only while it is touched). Fredoka One is used everywhere. "AMOLED True Black when idle" turns the screen black while nothing plays. "Transparent glass" gives clear panels with a faint white sheen and bright rim. All scroll rows on Home, Search, Library, Settings and detail pages clip above the tab bar, so chrome never covers content. A frosted glass mini player pill floats just above the tab bar on every tab whenever a song is loaded. It shows the cover thumb, bold title and artist, play/pause, next and a thin progress line. Closing the full player shrinks and slides the big cover into the pill (250 to 350 ms, following the finger on drag); opening grows the thumb back into the full player.
- **Animations**: buttons react on press (squish to about 0.84), overshoot (about 1.08) and settle, with a glow burst, a thin light ripple ring, a play/pause icon morph, a direction kick for next and previous, and a pop to pink for the like star. Main buttons, the active tab and pills also have slow idle motion: a light sheen sweep, gentle glow breathing and a soft rim shimmer. The full player opens and closes with art grow/shrink and wash motion. The Animations settings card has a master switch, separate switches for play motion, skip buttons, press and glow, ripple and idle sheen, screen transitions, song colour wash, BPM reactive outlines, and a speed slider from 0.5x to 2.0x. When the master switch is off, idle sheen/breathing, screen transitions and the song wash stop, and switch knobs snap. Press, tab, switch and player one-shot animations are cancelled when the app pauses, goes hidden or the screen turns off. The splash intro is a separate fresh-start animation with its own short run.
- **Splash**: the fresh-start splash runs on the GPU with an AGSL shader on a black screen: aurora rays, caustic light lines and stars. Nine light streaks spiral into the centre in the first 0.72 s. Then the Spotify mark snaps in over 0.72 s with overshoot and a glow bloom, four shock rings, about 170 glowing particles, five orbiting sparks (white, mint, pink and gold) on fixed orbit rings at about 152, 252 and 336 px and a gentle logo beat (1 to 1.08 to 0.985, settling toward 1 by 4.2 s). The screen fades to black by 4.2 s with the calm mark held until the UI is ready. The shader compiles once and has a gradient fallback. The intro draws at about 60 fps and stops all callbacks while held, hidden or with the screen off. It shows on fresh starts only and has no "rustify" text.
- **Translated lyrics**: songs in another language show an English translation under each original lyric line in smaller, dimmer text. Translation uses Google Translate over HTTPS with certificate checks, with no Premium account. Lines are matched one to one; if the service fails or returns a different line count, the original lines show alone and no text is invented. Tapping the 文A button toggles translations; the globe button shows the detected language. The setting "Translated lyrics" turns it on or off, downloads keep translated lyrics, and results are cached per song (failures are remembered briefly, and a tap on 文A retries).
- **Lyrics sources**: lyrics come from LRCLIB (exact match, then a closest-duration search) and, as a second free source, Lyrics.ovh for plain text. A network error and a song with no lyrics show different clear messages, and failed lyrics are not cached, so "Try again" makes a new request.
- **BPM reactive outlines**: the Rust player estimates the tempo locally from the decoded audio (100 Hz energy envelope with autocorrelation while the first 16 s decode, then it stops; no FFT or per-sample allocation). Glass pills, sliders, switches, the tab bar and the player pulse their rim and glow in the song colour on the beat, about 30 times a second. The pulse clock runs only while the app is in front, visible, playing, the master Animations switch and the BPM switch are on, and a tempo is known. It stops and clears the glow when paused, hidden or with the screen off.
- **Icon**: adaptive icon with the same Spotify circle on a transparent background, so the launcher mask gives a round icon (not a rounded-square tile). A monochrome layer is included for themed icons. Render check: `preview/icon-splash-preview.png`.
- **Full song player** (tap a song): BitChord-inspired layout in Rustify glass: a centred rounded cover with a margin on every side, a tidy title/artist row with the favourite star, one even row of round controls (shuffle, repeat, lyrics, queue, connect, more), a thick rounded progress bar with elapsed/remaining times, a balanced prev/play/next row with hold-Next seek, and a full volume slider. Everything fits on portrait screens without scrolling the cover away. Swipe left/right on the art to change song, hold Next to seek forward, and drag down to close: the cover shrinks and slides into the mini pill while the wash fades back to the page (250–350 ms, follows the finger). Tapping the song row that is already playing only opens the player and never restarts the song.
- **Queue**: the queue panel lists upcoming songs and lets you move a song up or down inside its own source group (your up-next queue, the playlist/context order or the autoplay tail). Moves across source groups and rows that the player locks (the current song and wrapped repeat rows) are disabled, and the player reports a short message if a move is refused.
- **Playlists**: Library has a "New playlist" button. A playlist page has an "Add songs" search panel to add tracks, and each song has Up, Down and Remove controls. Changes use the existing Spotify data path on the phone; if Spotify refuses an edit (for example a playlist the account does not own), the app shows the reason.
- **Lyrics sheet**: a rounded glass sheet rises with a drag handle and a header that repeats a small rounded art thumbnail, title, artist, star and three dots. Lyrics are large, left-aligned lines; the current line is bigger and bright while the rest are dimmer, and the list scrolls smoothly to the current line when opened or when the song moves on. A round globe button sits bottom-left and a round 文A translate button bottom-right. English translations appear directly under each original line when on; the footer caption shows `Translated to English`, `Lyrics saved with this download`, a missing-translation note or the detected language. Tapping a synced line seeks to it.
- **On-device playback**: the phone plays the audio itself with the Rust player crates from the user's Rustify fork (`rustify-core`, `rustify-audio`, `rustify-player`). The Rust core gets a session with the desktop client pairing login, fetches the audio key and encrypted audio segments, decrypts the OGG Vorbis audio, decodes it with Symphonia and plays it through the Android AAudio sink (cpal). Queue, shuffle, repeat, seek, volume, auto-advance and next/previous all run in the Rust player. No second device is needed. Audio quality is fixed at 160 kbps.
- **System media controls**: a foreground media service with the platform `MediaSession` and one `MediaStyle` notification drives the system media panel, lock screen and HyperOS island. They show title, artist, album, large art, duration and play/pause/next/previous/seek. Updates are sent only on real changes (song, play, pause, seek); there are no timers or polling while hidden. The notification sets the song colour with `setColor` and `setColorized`, and adds best-effort HyperOS tint extras. Notification permission is asked on first start. A partial wake lock is held only while playing. After a sleep-timer stop or the notification Stop action, the media card stays off and the song stays loaded until you press play again; the next play starts a fresh foreground service. There are no hardware media key listeners.
- **Home widget and Quick Settings tile**: a home screen widget shows the current song, artwork, play/pause and next; a Quick Settings tile toggles play/pause and shows the song title. Both read the last saved playback snapshot and refresh only on real playback changes, with no timers or polling. With no song loaded they open the app.
- **Fast Home**: Home is saved on disk (`home-cache.json`). A fresh start begins one Home request during the splash, whatever tab was open last. Home joins that request and takes its fresh result directly (or shows the saved Home at once and refreshes it in the background). A network error keeps the saved Home on screen with a small warning; empty accounts also show a proper cached Home.
- **Library and discovery**: Home, Search, Library (playlists, albums, artists, liked songs, downloads), detail screens for playlists, albums and artists, auto-advance and DJ mix from recent, top and liked songs. Detail pages keep all rows above the tab bar.
- **Downloads**: Download saves the real Spotify audio for a track (decrypted OGG Vorbis) in the app's files folder, together with track info, artwork and lyrics. Downloaded tracks play offline from the pinned cache. Removing a download deletes the pinned audio.
- **Cache and storage**: streamed songs use a disk cache with a size limit (256, 512, 1024 or 2048 MB in Settings; the default is 512 MB). When the limit is reached, old cached songs are pruned. Settings has a Clear cache button with a confirm step: it removes streamed audio, cached artwork and lyrics, and keeps saved downloads. Saved downloads are cleared only with the separate Clear downloads button.
- **Sleep timer**: stops playback after the chosen time. About 6 seconds before the end, the volume fades out smoothly, then playback pauses, the saved volume returns and the media card stops. It stays stopped until you press play again. One system alarm is used; no polling timer.
- **Settings**: every row and slider has a short explanation. Appearance (outline opacity, song/custom accent colour with RGB picker, glass, transparent glass, AMOLED idle), Animations (master, per-kind switches, speed, reset speed), all-text/lyrics/thumbnail outline/haptic beat pulse, bottom tab visibility and hide labels, weather/effects with the exact GPU/battery warning, volume normalise (off by default), offline mode, auto-advance, translated lyrics, Discord, setup guide, Wrapped, sleep timer, cache size limit, Clear cache, Clear downloads, account sign out, crash and watchdog logs. Discord is honest: you can save your own application id and a switch, but Rustify has no Discord sign-in or presence sender in this build and never fakes a status, user token or official Spotify card.
- **Accounts**: sign-in uses the desktop client pairing flow (open the Spotify approval link, then the app receives the session). Tokens are stored encrypted on the phone with the Android Keystore. The app asks you to sign in again if the session expires. No password is stored.

## Reliability rules

- **No polling when idle**: playback snapshots are polled only while the app is in front and music plays. When paused, hidden or with the screen off, there are no timers, no polling and no frame callbacks. The foreground service stays only while a song is loaded (also paused) with a wake lock only while playing, so system controls still work; it stops on sign out, reset or sleep timer end. Background changes in the native player wake the controller with one event instead of a timer.
- **Low memory**: artwork is decoded at screen size, blur strips and dominant-colour palettes are cached at low resolution, and the Home disk cache is capped. On low-memory warnings the artwork memory cache is dropped.
- **429 and rate limits**: Spotify's public Web API (`api.spotify.com/v1`) rate-limits the desktop pairing client with HTTP 429, even on the first call after a fresh sign-in. Home, Search, Library, detail pages, likes and the profile therefore read the catalog through the same desktop endpoints as the Rustify fork: Pathfinder GraphQL (`api-partner.spotify.com/pathfinder/v2/query`) and spclient (`spclient.wg.spotify.com`). The account name is read from spclient, not `/v1/me`, and the public Web API is only a fallback for unmapped paths. On an HTTP 429 the Rust core reads `Retry-After` (default 60 seconds, capped at 300 seconds) and backs off: further calls during that window return immediately with a friendly "Spotify is busy" message instead of hitting Spotify again. A failed track shows a "Playback problem" card with Retry (which replays the current queue and track) and Close; a failed Home, Search, Library or detail load shows a short message with a Retry button. The app never falls back to demo tracks.
- **Crash and watchdog logs**: a last-crash log is written to app storage and to the app's external files folder; Settings shows it and can clear it. A watchdog notes a busy main thread on the next start. A hard native abort (for example a segfault inside the Rust core) cannot be caught by the Java crash handler. Rust panics are caught and written to `last-crash.txt`.
- **Not tested on a physical device or emulator.** There were no Spotify account credentials and no Android device in the build environment. The build is verified by Rust compilation, host unit tests, Kotlin compilation, APK checks and unauthenticated endpoint checks only. Real login approval, audio output, AAudio on the phone, downloads, playlist edits, lyrics sources, gestures, animation feel, the GPU splash, the media panel and HyperOS island, the widget, the Quick Settings tile, the sleep fade and background survival still need a check on the phone.
- **Playlist editing depends on Spotify**: adding, removing and reordering songs and creating a playlist use the same Spotify endpoints as the desktop client. Spotify can refuse edits to playlists the account does not own or make read-only; the app shows the returned reason and keeps the old list.
- **HyperOS island tint is best effort**: the notification uses the standard Android colour calls plus extra fields for HyperOS/MIUI. If HyperOS changes those fields, the standard notification colour still applies.
- **Song palette timing**: the first frames of a new song use a neutral accent until the artwork is read on the phone; the wash then moves to the real colours (or a cached palette at once).
- **Discord Rich Presence is not implemented**: there is no verified way for a third-party Android app to set Spotify's Discord card without Discord approval and an app id, or a companion app. Settings stores an optional app id and switch on this phone only and says plainly that nothing is sent.

## Project layout

```
android/                      Android app (Gradle, AGP 8.13.2, Kotlin 2.3.21, JDK 17)
  app/src/main/kotlin/...     Kotlin shell (no Java, no WebView, no AndroidX)
  app/src/main/res/           icons, widget layout, font, colors, themes, network config
  app/src/main/jniLibs/       librustify_core.so (generated by scripts/build-rust.sh)
rust/                         rustify-android-core crate (JNI cdylib)
  src/lib.rs                  JNI exports, Web API fallback, lyrics, crash logs
  src/data.rs                 Home/Search/Library/detail from Pathfinder GraphQL and spclient
  src/data_format.rs          query and JSON helpers with host tests
  src/engine.rs               login, player, downloads and playback events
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
- The app talks only to Spotify hosts (accounts, catalog GraphQL/spclient, audio key and audio file hosts and image CDNs), LRCLIB (`lrclib.net`) and Lyrics.ovh (`lyrics.ovh`) for lyrics, and Google Translate for English lyric translation, all over HTTPS with certificate verification. There is no proxy setting.
- Album artwork and song data stay on the phone. Playlists, likes and playback changes go only to Spotify.
- Downloaded audio is stored unencrypted in the app's private files folder (`files/audio/pinned`) so it plays offline. Signing out does not delete it; use the Downloads card in Settings to clear it.
- The release build uses fat Link Time Optimization, code stripping and no duplicate native code in the APK package.
