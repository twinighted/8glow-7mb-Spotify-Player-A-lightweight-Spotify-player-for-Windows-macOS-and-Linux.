# Rustify Mobile 0.2.6

Rustify Mobile plays Spotify tracks on the phone itself: a Rust core handles login, playback, downloads, lyrics, settings, the Spotify catalog and playback events, and a small Kotlin shell draws the UI with Android platform views only (no Java, no WebView, no AndroidX, no third-party libraries).

- APK: `android-out/rustify-mobile-0.2.6-arm64-v8a.apk`
- Size: 22,460,778 bytes
- SHA-256: `8bb76e90d0b61245c916ee64fc818728a9655cff44a3c291fd9dc76482392611`
- Package: `io.github.twinighted.rustifymobile`, version `0.2.6` (20600)
- Android 13+ (minSdk 33), target SDK 36, arm64-v8a
- Signing certificate SHA-256: `5879b963ddd328482c7ee9d14d55cf2d72ba007df8fc6ccbd871f60960a5d5c5` (CN=Rustify Mobile, O=twinighted, C=IN)

## Changes in this round

### Removed
- Demo preview (catalog, demo mode flags, demo buttons and demo store fields).
- Smart shuffle (settings, UI and native bridge).
- Mini player (all screens clip above the tab bar only).
- Proxy settings and proxy transport.
- Custom CSS and custom pulse colour.
- Old glass settings: pulse mode, custom colour and outline opacity rows; transparency is one control.
- Canvas panel, Canvas setting, Canvas backend lookup and Canvas bridge.
- Audio quality choices: audio is fixed at 160 kbps Ogg Vorbis.
- Dead resources and unused code (unused icon, unused music mark, unused colour helpers).

### Song colours and glass motion
- Song palette comes from the playing song's album artwork on the phone: dominant colour, second accent and a dark smoky base. Palettes are cached per song in memory and on disk.
- Soft animated colour wash between palettes on the full player and on every screen. Dark art gives a dark smoky wash, pink art gives a pink wash, and green is used only when nothing plays.
- One shared palette wash engine drives both the screen background and the player backdrop.
- Button animations: press squish to about 0.84, release overshoot to about 1.08 and settle, glow burst peaking near half opacity, thin light ripple ring, play/pause icon morph with glow burst, next/previous directional kick, like star pop and pink active colour.
- Idle glass motion even when nothing is touched: slow sheen sweep, gentle glow breathing and soft rim shimmer on main buttons, active tab and pills.
- Animations settings card: master switch, separate switches for play motion, skip buttons, press and glow, ripple and idle sheen, screen transitions, song colour wash, BPM reactive outlines, speed slider from 0.5x to 2.0x, and a reset speed button. With the master switch off, idle motion, transitions, wash and switch knobs stop or snap, and running one-shot UI motion is cancelled when the app pauses, hides or the screen turns off. The splash intro keeps its own short fresh-start animation.
- Glass and overlay transparency control (0 to 80%) explains that it sets glass fill, idle sheen, ripple, glow and animated wash overlay strength.

### Player and screens
- Full player opens from every song tap, Play all and Shuffle.
- BitChord-style open and close: art grows into place with overshoot, wash fades in, controls rise; closing reverses it.
- Swipe left or right on the player art to change song; swipe down to close the player (a sheet closes first).
- Queue panel has Up and Down controls that reorder upcoming songs inside the same source group (user queue, context or autoplay). Cross-source rows and player-locked rows (current song, wrapped repeat rows) are disabled, and a refused move shows a short message instead of failing silently.
- Playlists: create a playlist in Library, add songs from a playlist page, remove songs, and move songs up or down using the existing Spotify data path. Spotify refusals show a clear reason.
- Detail pages keep every row above the tab bar.
- Home uses a disk cache (`home-cache.json`): one shared request starts with the splash whatever tab was open last; Home joins it and takes the fresh result directly (or shows saved Home at once and refreshes it), and a network error keeps the saved Home with a small warning.
- Song palette applies to detail page controls too, with green only while idle.

### Lyrics
- LRCLIB exact match, then LRCLIB closest-duration search, then Lyrics.ovh as a second free source for plain lyrics.
- Clear separate messages for "no connection" and "no lyrics found"; failed lyrics are not cached, so Try again makes a new request.

### System media, widget and tile
- Platform `MediaSession` and one `MediaStyle` notification drive the system media panel, lock screen and HyperOS island: title, artist, album, large art, duration, play, pause, next, previous and seek.
- Updates go out only on real changes (song, play, pause, seek); no timers or polling while hidden.
- Notification uses standard colour calls and best-effort HyperOS tint extras.
- Foreground media service stays while a song is loaded (also paused), holds a partial wake lock only while playing, and stops on sign out, reset or sleep timer end. When it stops from the notification or media session, the controller clears its running state and the next play starts a fresh service.
- Notification permission is requested on first start.
- Home screen widget: song, artwork, play/pause and next.
- Quick Settings tile: play/pause with song title.
- Widget and tile use the saved playback snapshot and refresh only on real changes, with no timers or polling.

### Sleep timer
- Playback fades the volume out over about 6 seconds before it pauses and stops the media card, then restores the saved volume. Cancelling or changing the timer during the fade restores the volume and keeps playing. One system alarm is used.

### Cache and storage
- Cache size limit setting (256, 512, 1024 or 2048 MB; default 512 MB). Old streamed songs are pruned when the limit is reached.
- Clear cache button with an inline confirm step: removes streamed audio, cached artwork and cached lyrics; saved downloads are kept. The freed size is shown.
- Downloads keep audio, artwork and lyrics; audio quality is shown as fixed 160 kbps.

### Splash
- Fresh-start GPU splash with an AGSL shader on a black screen: aurora rays, caustic light lines and stars.
- Nine light streaks spiral into the centre in the first 0.72 s.
- Spotify mark snaps in over 0.72 s with overshoot and glow bloom starting at 0.72 s, four shock rings, about 170 glowing particles, five orbiting sparks (white, mint, pink and gold) on fixed rings at about 152, 252 and 336 px and a gentle logo beat (1 to 1.08 to 0.985, settling to 1 by 4.2 s).
- Fades to black by 4.2 s and holds the calm mark until the UI is ready.
- Splash swallows all touches and keeps idle glass motion off while it is visible.
- No timers while held, hidden or with the screen off; no "rustify" text.

### APK
- Release profile uses fat Link Time Optimization, code generation units 1, stripping and unwind panics.
- One native library only (`lib/arm64-v8a/librustify_core.so`), 16 KB page aligned.
- APK size is 22,460,778 bytes (about 1.0 MB smaller than the previous 0.2.6 build).
- Verify script now allows the platform MediaSession for the system media panel, and still forbids Java sources, WebView, GLSurfaceView and hardware key handling.
- Widget play/pause and next buttons use a non-exported broadcast receiver, so other apps cannot control playback through the widget provider.
- The AGSL splash shader uses ascending `smoothstep` edges so caustics, stars and edge fade compile and draw on the GPU.
- An offline fresh start keeps the saved Home and shows a small refresh warning; Home prefetch results are reused without a second request.
- Master Animations off and app pause cancel running one-shot button, tab, switch and player motion, and switch knobs snap.
- A song palette is extracted once per artwork URL instead of twice; deprecated compiler and media flags were removed.
- Settings controls follow the new song palette while open; the widget ignores late artwork callbacks from an old song; empty Home accounts show a saved Home without a second request; Home prefetch and refresh share one request owner; failed first playback clears the pending player open.
- Queue rows carry their source group and move-lock state from the player, including wrapped repeat-context rows, so Up/Down buttons disable moves that the player would refuse; the player returns a real error for refused moves.
- Home starts its single prefetch with the splash whatever tab is open last; Home consumes the fresh result directly without a disk re-read, cached Home refreshes once per session instead of being skipped, and an empty account shows its cached Home without a second request.
- Playback service stop actions and system destruction notify the controller, so a later resume always starts a foreground service with fresh MediaSession and notification.
- Large mixed screens and glass views were split into one file per screen or view (HomeScreen, SearchScreen, LibraryScreen, DetailScreen, LoginScreen, GlassCard, GlassSwitch, GlassSlider, SeekBarView, ArtView, SongBackgroundView).
- A sleep-timer stop or notification Stop action now stays stopped: the service is suppressed until an explicit play, so the paused media card does not return on the next app refresh.
- In-flight Home requests are tied to a session epoch: sign-out or cache clear drops old waiters, stale results are not delivered or written to the cache after sign-out, and HomeScreen reload clears its prefetch listener.
- Player sheet open/close animations and the drag spring are cancelled on pause, hidden window or screen off; Settings reset-speed and cache-limit controls repaint once through the settings listener after the new value is stored; unused imports and an unread controller field were removed.
- Next and Previous start the foreground media service before they ask the Rust player to skip, so skipping after a sleep-timer stop or notification Stop never plays silently without media controls.
- An old service instance being destroyed never removes the notification of a replacement service, and Home cache deletion runs under the same lock as cache writes.

### Discord
- Researched and documented honestly: Discord does not let third-party Android apps set the Spotify card or Rich Presence without an approved Discord app, extra sign-in or a companion app. Rustify sends no Discord status and does not fake it. Settings shows this note.

## Checks

- `cargo test --no-default-features`: 22 passed, 0 failed.
- `cargo check --tests --target aarch64-linux-android`: passed.
- `gradle :app:compileReleaseKotlin`: passed.
- `./scripts/build-apk.sh`: passed; signature, package, version, SDK, ABI, native library, 16 KB alignment and guard rails verified.

## Not verified on a phone

No Android device or emulator and no Spotify account were available in the build environment. These need a phone check: real login, audio output, AAudio, downloads, playlist edits against Spotify, LRCLIB and Lyrics.ovh live lyrics, palette extraction from real artwork, animation feel and idle motion, GPU splash, swipe gestures, system media panel, lock screen tint, HyperOS island, home widget, Quick Settings tile, sleep timer fade and background playback.
