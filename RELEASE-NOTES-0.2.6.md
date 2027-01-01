# Rustify Mobile 0.2.6

Rustify Mobile plays Spotify tracks on the phone itself: a Rust core handles login, playback, downloads, lyrics, settings, the Spotify catalog and playback events, and a small Kotlin shell draws the UI with Android platform views only (no Java, no WebView, no AndroidX, no third-party libraries).

- APK: `android-out/rustify-mobile-0.2.6-arm64-v8a.apk`
- Size: 22,866,594 bytes
- SHA-256: `c5b1f7cbfd4baeab898195b385103b323f899b0cb91636988b36742b4364af28`
- Package: `io.github.twinighted.rustifymobile`, version `0.2.6` (20600)
- Android 13+ (minSdk 33), target SDK 36, arm64-v8a
- Signing certificate SHA-256: `5879b963ddd328482c7ee9d14d55cf2d72ba007df8fc6ccbd871f60960a5d5c5` (CN=Rustify Mobile, O=twinighted, C=IN)

## Bug fix, QoL and optimisation round (2026-01-01)

### Bug fixes
- **Haptic pulse (A1)**: the manifest now declares `VIBRATE`. `BeatHaptic` gets the vibrator through `VibratorManager` on Android 12+ (Android 16 included) with an older-release fallback, and plays one short `VibrationEffect` one-shot tick (16 ms, amplitude 110 when the motor supports amplitude control, otherwise the system default amplitude). The shared beat clock starts when Haptic pulse is on even with visual pulses off, the tick runs on the main thread from that clock, and it is cancelled and the clock stopped on pause, hide, screen off and when the toggle is off. Off by default. The Settings row says plainly when the phone reports no usable vibrator and the disabled switch ignores taps.
- **Text clipping (A2)**: pulse-able labels now reserve 6 dp on the left and right and scale around the label centre by at most 2.8%, so glyphs stay inside their own bounds with text pulse on or off. Glass buttons use the same 2.8% text scale, and the detail title and setup guide labels use the guarded text view. Lyrics keep their own text view untouched.
- **Bottom dock glass circle (A3)**: `GlassTabBar` now has one source of truth for the bubble position. It places the bubble under the active tab on first layout (including the width-0 pass), on size or configuration changes, when tabs are hidden or renamed, in RTL and with Hide tab labels on. Taps slide from the current position (the old code pre-mutated the selection, which made the host snap the bubble), the idle drift no longer resets it to x 0, and the accessibility click path slides too. The bubble is clamped to the bar and snaps to its target whenever no animation is running.
- **Weather & Effects chips (A4)**: the effect chips use a wrapping `ChipFlowLayout`, so Off, Sakura, Rain, Stars, Wind, Snow and Fireflies flow onto extra lines and the last chip is always fully visible.

### New setting
- **Tab glass circle (B)**: Bottom bar now has a Glass / Transparent choice row with a short explanation, saved as `tab_bubble_transparent`. Transparent hides the bubble (and its glow, sheen and rim) in every tab state; the active icon and label are drawn at full opacity in a lighter mix of the accent colour with a soft glow circle, so the selected tab stays readable with the same tap area.

### Discord connectivity (C)
- Verified that Discord's Social SDK binaries are **not** available for anonymous download: the Android SDK ships as `discord_partner_sdk.aar` (containing `libdiscord_partner_sdk.so` for arm64-v8a) from **Discord Developer Portal → your app → Discord Social SDK → Getting Started** (submit the form) **→ Downloads**. The Social SDK Terms forbid redistributing it and there is no public Maven artifact. No public REST or OAuth endpoint can set a user's Listening status (`activities.write` is "not currently available for apps"; `rpc.activities.write` is approved partners only). The default app id `1588358877445882008` returns `{"message": "Invalid client id", "code": 50023}` from Discord's device-authorize endpoint (tested live), so sign-in needs your own enabled app id.
- Both paste boxes (Application ID and Public Key) stay. Error text now names the exact Developer Portal clicks: OAuth2 → Public Client on, Discord Social SDK → Getting Started form submitted, General Information → copy the Application ID.
- Prepared behind the SDK: `DiscordConnection` already performs the real device flow with `openid sdk.social_layer_presence`, keeps tokens only in this phone's private storage, uses HTTPS only, never logs tokens, stops all polling hidden/screen off, and has an internal `transportAccessToken()` accessor for an in-app adapter. `DiscordRichPresence` is initialised at app start, detects `com.discord.socialsdk.DiscordSocialSdkInit` plus `libdiscord_partner_sdk.so` at runtime, registers the Activity with the SDK engine when present, and calls a `Transport` only on song change or play/pause change (never on a timer, never hidden). Settings has a "Share playing song (Rich Presence)" switch that stays disabled and honest until a transport is compiled in, plus a status row that never shows a fake status. `docs/DISCORD-RICH-PRESENCE.md` lists the exact portal steps, the C/JNI bridge calls and the two-line AAR drop-in.

### QoL settings and features (D)
1. **Settings search**: a field at the top filters Settings rows by row name and explanation (card titles match whole cards); a short "No settings match" line appears when nothing matches.
2. **Resume where you left off** (off): saves the song, up to 100 queue songs and position on real playback changes, seek, pause and app hide (only while the toggle is on). On app open it restores the queue and position, paused, once per process, with a verified toast.
3. **Double tap to seek** (off): double tap the left or right half of the full-player cover to jump back/forward 5, 10, 15 or 30 s; a small pill shows "−N s" or "+N s" on the tapped side.
4. **Queue info**: the queue panel header shows the song count and total time left, and a small X clears "up next" without stopping the current song. Native `ClearUpcoming` clears the user queue, later context songs and autoplay tail, cancels pending autoplay/Mix and turns repeat-all off so up next really stays empty; Previous history is kept.
5. **Download all**: playlist and album pages have a "Download all" button that queues every song not on disk yet, shows progress and total estimated size (160 kbps ≈ 20 bytes/ms), skips songs already downloaded and states when all are saved. One job runs at a time, owned by `Repo`, so moving pages cannot start a second job or corrupt progress.
6. **Backdrop dim**: Appearance slider (50% = the original look) applied to the full-player cover backdrop veil and bitmap plus the song colour wash.
7. **Clear listening history**: Settings row with a short confirm clears local recently played (hidden until a new song plays) and recent searches; downloads and Wrapped are untouched; the row says Spotify's own account history is not deleted.
8. **Text size**: Small / Normal / Large choice (0.90 / 1.00 / 1.12) applied to Settings, list rows, detail pages, setup guide, player labels and inputs; lyrics and tab-bar drawing sizes stay unchanged; screens rebuild on change and at cold start.

### Optimisations (E)
- Beat pulse clock only invalidates registered visible views (pulse text targets only while All-text pulse is on), does no visual work when the pulse switches are off, and stops completely when paused, hidden, screen off or no tempo.
- Weather/effects update and draw at about 30 fps while Android battery saver is on (checked at most once a second) and still stop fully when paused/hidden.
- Wrapped stats accrue playing time in memory on ticks; disk writes happen only on a new play (song change), pause/stop and app hide.
- Cover art is decoded only at the size the view shows (RGB_565 with `inSampleSize`), the blurred backdrop keeps its cached 96 px bitmap, and the in-memory LRU halves on `TRIM_MEMORY_RUNNING_LOW` and clears on `TRIM_MEMORY_COMPLETE` without recycling bitmaps that visible views may still draw.
- Removed an unused colour resource, a duplicate low-memory trim path and a dead Wrapped write-timer field; nothing starts periodic jobs, alarms or network calls while idle (all existing idle rules unchanged).

### Build and limits
- Rust host tests: 24 passed (`cargo test --no-default-features`). Kotlin release compile: BUILD SUCCESSFUL.
- Not runtime-tested here: no phone/emulator, Spotify account or Discord app is available in this cloud build. Haptic, tab slide, text clipping, Settings search, resume, double-tap seek, queue clear, download all, backdrop dim, history clear, text size, battery saver weather, Wrapped batching and all 0% CPU states need a real phone check.

## Follow-up round

### Full player cover backdrop
- The playing song's own cover art now stretches edge to edge behind the whole full player screen, blurred by drawing a cached 96 px downscaled bitmap scaled up with bilinear filtering (no RenderEffect or live blur pass per frame), then dimmed with a dark veil gradient built from the art's own palette and soft song-colour glows so text, controls and glass stay readable.
- The normal centred cover art on top is unchanged in size, margin and corner radius. The small backdrop bitmap comes from the shared art cache (one small bitmap per song); the player drops its reference in `release()` when minimised or closed, and stops palette transitions while paused, hidden or screen off.

### Discord connection
- Settings now has a Discord connection card with two plain paste boxes: Application ID (default public id `1588358877445882008`) and Public Key (default public key `de6ed3a02f6edf8a36aa546147b58433a899923adcdf366b1462544835f05799`). Both are saved in settings, shown again next time, and have a short explanation under each box.
- Real Discord OAuth2 device-flow sign-in (`discord.com/api/v10/oauth2/device/authorize`, then token polling at the server's interval with the documented SDK scopes `openid sdk.social_layer_presence`): no client secret, no redirect URI, opened in the phone browser, cancel button, and expiry. While waiting, approval polling runs only while the app is in the foreground and stops when Rustify is hidden or the screen is off; an in-flight poll that finishes after backgrounding is discarded without saving or repainting. Access and refresh tokens are stored only in the app's private SharedPreferences on this phone using synchronous commit, sent only to discord.com API endpoints and never logged. No profile read is made; Settings shows "Signed in to Discord". Expired tokens are renewed with the saved refresh token when the app resumes or Settings is visible; if renewal fails, Sign out removes the token and a new Sign in can start.
- Sign out clears the local token with `commit()` first, then revokes it at Discord on a separate worker. An in-flight token exchange or refresh re-checks the sign-out generation inside the same lock before writing, so it cannot put a token back after sign out. The sign-in code holds only the application context, never an Activity. A device-code reply or error that arrives while hidden waits until the app resumes to repaint Settings; a refresh reply discarded on backgrounding resets its retry cooldown so returning to the app can renew immediately. Pausing playback cancels any running backdrop palette transition.
- Rich Presence is blocked for this Kotlin-only app: Android Rich Presence needs Discord's Social SDK native C++ transport (RPC to the installed, signed-in Discord app); Discord has no REST or OAuth bearer endpoint for third-party Rich Presence. Settings states this exactly and no status is faked, no gateway opens, and no presence polling or timer runs. The device-flow sign-in itself also needs a valid Discord Application ID with the Social SDK enabled and Public Client turned on; the default public id returned "Invalid client id" from Discord in a live unauthenticated endpoint test, and the card says so before sign-in and in the error message.
- Rust host tests: 24 passed; Kotlin release compile passed; APK rebuilt and verified.

## Final round (22:53 sections 1–20)

### Playback and Android 16
- Playback busy/rate-limit fixes: real Spotify waits parsed from headers and bodies, cooldown deadline never extended by local rejections, a fresh stream plan and last audio reused on Retry, early session renewal, backoff, and Retry really retries after the real wait (readable dismissible dialog with live countdown).
- Fast skips queue up to 8 taps and replay them one by one; the Rust engine cancels superseded downloads instead of stacking requests.
- `PlaybackService.onStartCommand` calls `startForeground()` with a valid media notification on every start before any slow work, so Android 16 never throws `ForegroundServiceDidNotStartInTimeException`; safe repeat starts and stops.
- Queue end keeps playing more songs from the same artist (Spotify top tracks), including natural last-song completion, gated by Auto-advance.
- Volume normalise is off by default and uses Spotify track loudness when enabled; offline mode lists only downloaded tracks; the Rust engine warms during the splash; album art loads at real screen resolution; high refresh runs only while scrolling and settles to 60 Hz idle.

### Header, glass and full player
- Header shows the Spotify logo and the word Spotify (no "Rustify"), with a round account button showing a cached small profile picture (persisted URL + disk cache) or a person fallback; it pulses in the song-art colour and is white when idle.
- Glass and tab bar are neutral, never painted green while playing; one clean rim, soft fill and glow only (ghost inner ring removed); the tab bubble starts under the selected tab and never sits half off.
- Full player rebuilt in BitChord-inspired Rustify glass: centred rounded cover with margins on every side, tidy title/artist + star, even action row, thick progress bar + times, balanced prev/play/next + visible volume slider; fits portrait screens without scrolling the cover away; 1:1 swipe/drag, hold Next seeks forward.

### Mini player and full-to-mini motion (section 20)
- Frosted glass pill floating above the tab bar with a small side margin, full width, rounded cover thumb, bold title + artist, play/pause, next, thin progress line, soft blurred backdrop of the page behind, one rim and song-colour glow from the art. Appears whenever a song is loaded on every tab and sits above the bar without covering rows.
- Full cover shrinks and slides into the mini thumb while the wash fades back to the page and the pill forms around it (250–350 ms, no crossfade pop); opening grows the thumb back into the big cover while the wash and controls come in. Follows the finger on downward drag, resets cleanly on reversal, and settles with one short ease. Art inset/corner interpolate to the exact 44 dp / 12 dp mini thumb.
- Tapping the pill opens the full player without restarting the song; tapping the already-playing song row only opens the player.

### Animations and tabs
- Beat clock locked to the real playback position, up to 280 BPM; master switch plus speed; gentle idle glow; lyrics pulse, all-text pulse (labels, titles, artists, lyrics, buttons, tab labels, pills, snackbars, Wrapped graph, guide), thumbnail outline pulse, and optional haptic pulse (off by default, soft tick, skips every other beat above ~200 BPM, stops paused/hidden/screen off).
- Bottom tabs: Home, Search and Library can each be toggled, Settings always stays, at least one stays, labels can be hidden; hidden open tab falls back to Library or Settings only.

### Weather and effects
- Master shader switch with the exact warning "this will increase GPU load and decrease battery life". Several effects can run together (comma-separated multi-select chips in Settings): sakura curling petals with optional swaying tree, rain with wet-glass reflections, stars with shooting stars, wind, snow, fireflies. Extras: sun/moon day-night, rare soft lightning, bottom fog, top/side direction, speed/opacity/intensity (live particle count), petals in song colour, brief rest on glass. Cheap Canvas particles, never blocks taps, pauses when a sheet, guide, Wrapped, login or keyboard is up and stops completely when paused, hidden or screen off.

### Starter guide, Wrapped and Settings
- Starter guide opens once after first sign-in, can be reopened in Settings, only explains and never enables shaders or haptics; no idle timers.
- Local-only Wrapped stats: top songs/artists with art, real playing minutes, plays (pause/resume does not double count; repeat-one counts each repeat; natural end/replay counts), average system media volume, week/month/year/all graph, compact capped/archived file (~1–2 MB/year), clear with confirm, no background timers.
- Every Settings row and slider has a short explanation: appearance (outline opacity, song/custom accent colour + RGB picker, glass, transparent glass, AMOLED idle), animation toggles/speed/reset, bottom bar toggles, weather, volume normalise, offline mode, auto-advance, translated lyrics, guide, Wrapped, sleep timer, cache, downloads, account, logs (Discord is covered in the Follow-up round section above).
- Discord was honest at that point (superseded by the Follow-up round above): own 17–20 digit app id and a switch stored only on this phone; no fake status, no official Spotify card, no polling or background CPU. The Follow-up round adds real device-flow sign-in, Public Key storage and an exact Rich Presence limitation note.

### Build and checks
- Rust host tests: 24 passed; Android target check previously passed; Kotlin release compile passes; APK signature, package, version, SDK, ABI, native lib, 16 KB alignment and guard rails verified by `scripts/verify-apk.sh`.
- No phone, emulator, Spotify account or Discord app was available. Section 20 motion, mini pill blur/glow, weather canvas, full player fit, guide, Wrapped and Android 16 service still need a real phone check.

## Earlier 0.2.6 round

### Removed
- Demo preview (catalog, demo mode flags, demo buttons and demo store fields).
- Smart shuffle (settings, UI and native bridge).
- Mini player (brought back in the Final round above).
- Proxy settings and proxy transport.
- Custom CSS and the old pulse-colour switch (the Final round adds a song/custom accent colour picker).
- Old glass settings: pulse mode, custom colour and outline opacity rows (the Final round restores outline opacity and a custom accent colour picker).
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
- Final round APK size is 22,772,222 bytes (earlier 0.2.6 round was 22,460,778 bytes).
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
- Researched and documented honestly at that point: Discord does not let third-party Android apps set the Spotify card or Rich Presence without an approved Discord app, extra sign-in or a companion app. Rustify sends no Discord status and does not fake it. Superseded by the Follow-up round above, which adds the Discord connection card and real device-flow sign-in.

## Checks

- `cargo test --no-default-features`: 24 passed, 0 failed.
- `cargo check --tests --target aarch64-linux-android`: passed.
- `gradle :app:compileReleaseKotlin`: passed.
- `./scripts/build-apk.sh`: passed; signature, package, version, SDK, ABI, native library, 16 KB alignment and guard rails verified.

## Not verified on a phone

No Android device or emulator and no Spotify account were available in the build environment. These need a phone check: real login, audio output, AAudio, downloads, playlist edits against Spotify, LRCLIB and Lyrics.ovh live lyrics, palette extraction from real artwork, animation feel and idle motion, GPU splash, swipe gestures, system media panel, lock screen tint, HyperOS island, home widget, Quick Settings tile, sleep timer fade and background playback.
