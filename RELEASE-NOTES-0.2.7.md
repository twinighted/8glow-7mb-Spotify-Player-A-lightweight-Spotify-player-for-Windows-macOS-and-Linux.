# Rustify Mobile 0.2.7

Rustify Mobile plays Spotify tracks on the phone itself: a Rust core handles login, playback, downloads, lyrics, settings, the Spotify catalog and playback events, and a small Kotlin shell draws the UI with Android platform views only (no Java, no WebView, no AndroidX).

- APK: `android-out/rustify-mobile-0.2.7-arm64-v8a.apk`
- Size: 31,775,011 bytes
- SHA-256: `0e74c5533e82d86e25c1118223b863d956854ea965139208fc3073edf5a23a4a`
- Package: `io.github.twinighted.rustifymobile`, version `0.2.7` (20700)
- Android 13+ (minSdk 33), target SDK 36, arm64-v8a
- Signing certificate SHA-256: `5879b963ddd328482c7ee9d14d55cf2d72ba007df8fc6ccbd871f60960a5d5c5` (CN=Rustify Mobile, O=twinighted, C=IN)

## 1. Discord Social SDK — real Rich Presence

- Bundled `android/app/libs/discord_partner_sdk.jar` and `jniLibs/arm64-v8a/libdiscord_partner_sdk.so` (8.7 MB, 2026-12-17, LOAD alignment 0x4000 / 16 KB) from the arm64 SDK zip verified at sha256 `78313c23caf12156d3d162a3cf273e6273c1954f2406b64e47001e685bcd7c78`.
- `rust/src/discord.rs` uses the real exported C API (`Discord_Client_Init`, `Discord_Client_SetApplicationId`, `Discord_Client_SetStatusChangedCallback`, `Discord_Activity_SetType(2 Listening)`, `Discord_Client_UpdateRichPresence`, `Discord_Client_ClearRichPresence`, `Discord_RunCallbacks`, `Discord_Client_Disconnect`) via `dlopen`/`dlsym`; the no-auth path does not call Connect. No token is needed for local Rich Presence. The wrapper jar is kept only for `DiscordSocialSdkInit.setEngineActivity`, backed by a no-op `com.discord.org.webrtc.ContextUtils` stub so it does not need `libwebrtc.jar` or the SDK ForegroundService.
- Manifest removals with `tools:node="remove"`: `RECORD_AUDIO`, `FOREGROUND_SERVICE_MICROPHONE`, `MODIFY_AUDIO_SETTINGS`, `BLUETOOTH`, `BLUETOOTH_CONNECT`, `AuthenticationActivity`, and the SDK microphone `ForegroundService`. Verified merged manifest permissions: INTERNET, FOREGROUND_SERVICE, FOREGROUND_SERVICE_MEDIA_PLAYBACK, WAKE_LOCK, VIBRATE, POST_NOTIFICATIONS only. The app never asks for the microphone.
- Sends real Listening activity with the real song/artist and play/pause state; sends only on real song, play/pause or card changes; clears and disconnects on pause/stop unless Idle text is set (with Idle text it pushes the idle card once, stops the pump, and keeps the client connected only so that idle card stays visible); pumps callbacks only while playing in front or awaiting one result callback (80 ms ticker); disconnects on hide, screen off and in `onDestroy`; no retry, poll or wake lock when paused, hidden or screen off. Status says "Sent to Discord" only after the SDK result callback succeeds.
- Both Settings paste boxes and defaults stay: Application ID `1588358877445882008`, Public Key `de6ed3a02f6edf8a36aa546147b58433a899923adcdf366b1462544835f05799`. The Developer Portal steps and Public Client note stay in the error text. On 2027-01-01 the default app id still returned `{"error":"invalid_client"}` (HTTP 401) from the device-authorize endpoint; the optional OAuth sign-in still needs an app id with Public Client on, while local Rich Presence uses the app id directly.

## 2. Discord card customisation

New Settings → Discord connection → **Discord card** section with a short explanation under every row and a live preview in the same tab, all saved in Rust settings and feeding the same real activity payload:

- **Line text**: template with `{song}`, `{artist}`, `{album}`, default `"Listening to {song}"`; the leading "Listening to " is stripped because Discord adds the Listening label.
- **Order**: Song first / Artist first.
- **Join words**: connector between song and artist, default `"by"`.
- **Show album**: adds the album as a second line when available.
- **Show progress**: adds start/end timestamps while playing (the SDK supports timestamps).
- **Card large image**: real current cover art when it is HTTPS and at most 300 characters, otherwise the app icon.
- **Idle text**: shown when paused/stopped; empty by default means clear the card.

## 3. Bug fixes

- **Beat pulse shapes**: round icon buttons (shuffle, repeat, lyrics, queue, sleep timer moon, more, top-left chevron, star, play) now scale as one whole piece around their centre — fill, rim, glow and icon share one uniform scale. The old tilted clip-path sheen was replaced by a soft gradient inside the pill rect, and glow/ripple growth is clamped inside view bounds so it never clips into grey trapezoid shards at fast tempos. Volume and seek knob glows clamp to the view edges. The mini pill uses a whole-pill scale and a cached downsampled frosted backdrop instead of RenderNode/RenderEffect, so beating redraws cannot stretch or shear it.
- **Lyrics pulse**: the current line scales 2.8% around its own centre (no longer anchored to the left edge), with the reserved side padding, and the lyrics list is clipped to its own sheet viewport in `drawChild`, so pulsing text never crosses the card edge or overlaps the title/footer rows. Lyrics layout, backdrop and look are otherwise unchanged.
- **Wrapped backdrop**: Wrapped now has its own opaque AMOLED black page backing (`#FF000000`) plus a soft song-colour radial glow; nothing from Settings shows through.
- **Wrapped counters (v1 reset once)**: the stats file is bumped from v1 to v2. A v1 file is reset once on load to an empty v2 file (the old counters were inflated and lumped into one day, so they cannot be recomputed). v2 counts whole played seconds only while the foreground ticker sees real playback: one second is added per counted second, gaps while paused/hidden/Doze longer than 1.5 tick intervals are ignored, no time is accrued in flush/snapshot/start/stop, each second goes to `LocalDate.now()` at that moment, day totals are capped at 24 h, a play is counted once per song start (not seek/resume; process death stops audio so the next start is a real play), and totals/bar graph both come from the same per-day song sums so total minutes equals the sum of song minutes and the day bars. Trimmed tail songs fold into one "Other songs" row so period totals and song sums stay equal. Week/month draw one bar per day scaled to the max.
- **Rain on glass (from 08:28/08:30)**: resting/sliding raindrops follow each visible button/switch/tab surface rect every frame, sit on the glass face (`r.top - size*0.18 - stack*0.22*size`), keep their droplets while lists scroll, and still fade/slide away; lower-band wet glass only, no per-surface glints/beads/streaks.
- **Chips**: text-only chips always draw one stable rounded pill (`stablePill`) with stronger fixed fill alpha and no rotated/clipped sheen or transparent-mode fade; chips still wrap.
- **Dock (from 08:04)**: Transparent tab glass shows no circle/pill/smear — only brighter accent icon/label plus soft glow; Glass mode draws one clean bubble under the active tab; blur, ripple and streak are gated while the bubble is hidden; chip backgrounds sit centred behind their labels.

## 4. New features and changes

- **Sleep timer moon replaces Connect to a device**: the full player action row now has a moon button. Tap toggles the sleep timer on (30 min default) or off; hold (450 ms) opens the Sleep timer length picker sheet (Off, 5, 10, 15, 30, 45, 60 min). It shares `controller.setSleepTimer`/store state with Settings → Sleep timer and shows active glow while set. All casting code, `ConnectPanel`, the connect icon and its sheet entry were removed.
- **Queue gestures**: hold a queue row for 260 ms then drag vertically to reorder within its own source group (same rules as Up/Down); swipe horizontally past 30% of the width to remove a song. Native `remove_upcoming`/`undo_upcoming` commands, JNI and controller wrappers added; Up/Down and clear buttons stay, with a short explanation row.
- **Undo toast**: clearing up next or removing a queue song shows a clickable 4.8 s "message · Undo" pill that restores the queue snapshot.
- **Now playing indicator**: small accent dot plus tinted title on Home, Search, playlist, album, artist, Liked Songs and Library rows (no equaliser bars); downloads rows included via the same row helper.
- **Downloads size and sort**: download metadata saves audio bytes (`audioBytes`), rows show `artist · 1.2 MB`, Library Downloads has Newest / Largest sort chips and a total size line; missing sizes are backfilled via `nativeDownloadSize`.
- **Headphones**: when "Pause when headphones unplug" is on (default on), becoming noisy pauses playback; plugging headphones back in resumes only if that pause is why it paused. Bluetooth auto-resume is not done because Bluetooth permissions stay removed.
- **Double tap mini pill to skip**: off by default; when on, a single tap waits 270 ms and still opens the full player (never restarts the song), a second tap within 320 ms and 48 dp skips to next.
- Settings → Playback now has explained switches for both headphone pause and double-tap mini skip.

## 5. Optimisation and checks

- Beat pulse only redraws registered visible views, visual work is skipped when pulse switches are off, and the shared clock stops when paused/hidden/screen off. Weather stays ~30 fps in battery saver. Wrapped writes are batched (song change, pause/stop, hide, and every 30 counted seconds while playing) with no disk write on ordinary ticks. Mini pill reuses a cached downsampled backdrop bitmap. No new wake locks, timers or polling were added.
- Removed the stopped connect/casting panel and connect icon branch; dead fields from earlier attempts were trimmed.
- `cargo test --no-default-features`: 24 passed, 0 failed.
- `:app:compileReleaseKotlin` and `:app:assembleRelease`: BUILD SUCCESSFUL.
- `scripts/verify-apk.sh`: passed; v2 signature, package `io.github.twinighted.rustifymobile`, versionCode 20700 / versionName 0.2.7, minSdk 33, targetSdk 36, arm64-v8a only, `librustify_core.so` + `libdiscord_partner_sdk.so` present, 16 KB alignment, no Java/WebView/GLSurfaceView/hardware key handling, and banned SDK permissions absent.

## Not verified on a phone

No Android device, Spotify account, Spotify app or Discord app is available in this cloud build. Still need a real phone check: Discord needs your app enabled, Discord app installed and signed in; verify "Sent to Discord" status and the actual Listening card (title/artist/album/progress/cover/idle/clear), pause/hide/screen-off with 0% CPU, OAuth sign-in with Public Client on; full player pulse shapes at fast tempos, chevron/star/knobs/mini pill; lyric pulse inside card; Wrapped opaque backdrop and new counts over a day/graph; rain drops on chips/toggles/dock at 0.25x and 2x with scrolling; chip pills and dock Glass/Transparent modes; sleep timer tap/hold and Settings sync; queue drag/swipe/undo; now-playing dots; downloads sizes/sort; headphone unplug/replug; double-tap mini pill.
