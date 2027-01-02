# Rustify Mobile 0.2.9.6

Rustify Mobile 0.2.9.6 is the clean edition built on 0.2.9.5 (`f29c995`). It keeps the 0.2.9.5 haptic system and beat/pulse engine behaviour, with no logging code. The app label is `Spotify`, the package stays `io.github.twinighted.rustifymobile`, versionCode is `20906`, and the install-over-old path keeps app data.

## 1. Performance

- **Baseline profile**: `android/app/src/main/baseline-prof.txt` ships in the release APK as `assets/dexopt/baseline.prof`. The targeted profile has 2,148 explicit rules (151 class rules and 1,997 method rules, 207,562 bytes of source) for startup paths (Application, MainActivity, splash, Home, settings and player state) and scroll, touch, layout and draw paths (screens, glass controls, visualizer, player panels and player engine). Discord, patch notes, widgets, receivers, R classes and lambda classes/methods are excluded. Android can pre-compile these methods ahead of time.
- **Rust release profile**: already on before this round: `opt-level = 3`, `lto = "fat"`, `codegen-units = 1`, `strip = true` in `rust/Cargo.toml`. No further change was needed.
- **Art and bitmap budget**: cover decoding already used display-size sampling with RGB_565. This round adds a hard 1024 px dimension cap (`MAX_ART_DIMEN_PX`), named 6 MB memory LRU (`MAX_MEM_BYTES`) and 48 MB disk (`MAX_DISK_BYTES`) limits, and `ImageLoader.evictUrls()` called by `PlayerController` when a song leaves the queue or session. Eviction also blocks an in-flight decode from putting an evicted bitmap back into the LRU. Example: a 3000 x 3000 cover is 18 MB as full RGB_565, 2 MB at the 1024 px cap, and about 51 KB for a 160 px thumb.
- **Blur and glow limits**: one `RenderGate` stops blur and glow layers while the app is in the background, the screen is off or the view is hidden. It gates `PlayerBackdrop` bottom blur/glow/insane drift, `GlassTabBar` strip blur/glow and snapshot capture, `MiniPlayerBar` pill blur/glow/snapshot, `GlassButton` glow, `ArtView` halo, `WeatherEffectsView` frames, `SongBackgroundView`, `FullPlayer` thumb/rim/play glows, `GlassSlider`, `GlassSwitch`, `GlassCard`, `AvatarView`, pill text and header glows, `MiniPlayerBar` thumbnail halo, `SplashView` streaks, rings, particles, halo and sparks, and `MainActivity` snapshots. The tab strip blur uses a capped `RenderEffect` (14 dp maximum) and is skipped at 0 percent strength.
- **Fewer redraws**: `BpmPulse` still updates its value every frame for haptics and timing, but sends redraws to targets only when the visible value moves by more than 0.012 (previously 0.0004), and to level targets only when bass/mid/treble move by more than 0.012 (previously 0.001). `GlassTabBar` skips its 30 Hz idle redraw when pressing and ripple are both off, and its pulse gate matches the dock draw switches. Hidden or off-screen views are never invalidated, and animations stop when hidden.

Measured and checked:

| Item | Before | After |
| --- | --- | --- |
| Release APK (`rustify-mobile-0.2.9.6-arm64-v8a.apk`) | 23,391,762 bytes (0.2.9.5) | 23,430,701 bytes (+38,939 bytes, +0.17%, under 26 MB) |
| Baseline profile in APK | absent | present (`assets/dexopt/baseline.prof`): 2,148 rules, 219 bytes in APK, 5,182 bytes decompressed |
| Rust release profile | LTO fat, 1 codegen unit, strip | unchanged (verified) |
| Art memory cap | 6 MB LRU (inline), 2048 px decode ceiling, no queue eviction | 6 MB LRU, 1024 px ceiling, queue eviction with in-flight guard |
| Pulse target redraw step | 0.0004 | 0.012 |
| Level target redraw step | 0.001 | 0.012 |

Not reachable without a phone: actual startup frame time, scroll jank, 120 Hz frame cost, battery drain and baseline-profile compilation timing on Android hardware. Host Rust tests (24/24) and the APK build/verify checks pass; phone measurements are not claimed.

## 2. Blur strength

- New Rust setting `tab_blur_strength` (0 to 1, default 0.30, clamped, non-finite falls back to 0.30).
- Settings > Bottom bar now has a **Tab bar blur strength** slider (0 to 100 percent, default 30 percent) next to **Blur strip behind tab bar**. The switch stays the master on/off. The slider has a short plain explanation and the usual High (red) impact label.
- 0 percent turns the strip blur visually sharp; higher values raise the capped blur radius up to 14 dp. Blur still runs only when the master switch is on and the app is visible.

## 3. Settings profiles

- New **Settings profiles** card at the top of Settings. A profile keeps a full copy of every Rust setting.
- Create copies the active settings under a new name and activates it at once. Use applies a stored profile at once. Rename works for non-default profiles. Delete asks for a short confirm and returns to Default when the active profile is deleted.
- Default always exists and cannot be renamed or deleted. There is always one active profile. Any setting edit updates only the active profile.
- Profiles store settings only. They never touch downloads, logs or the Spotify login.

## 4. Patch notes

- Clean build shows every normal shipped version from 0.2.9.6 down to 0.2.3, newest first. No logging-test entries appear.
- Entries now carry an `Edition` field (`CLEAN` or `LOGGING`) in one list, filtered by `SHOW_LOGGING_EDITION` so a future logging edition build can list both editions.
- Wording is third person, with additions and fixes taken from real release history. Unverified items are listed as not measured or not working yet.

## What could not be checked without a phone

- Blur strength look and GPU cost on the glass strip, and the RenderNode blur fallback path.
- Profiles UI flow, dialogs and live switching on Android, including keyboard behaviour in the name dialog.
- Baseline profile AOT compilation and startup/scroll improvement on Android hardware.
- Pulse, haptic timing, 120 Hz smoothness and battery after the redraw thresholds.
