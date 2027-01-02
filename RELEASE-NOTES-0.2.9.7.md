# Rustify Mobile 0.2.9.7 — clean edition

Built from the clean 0.2.9.6 branch `apk/0.2.9.6` commit `f25c23b` on branch `apk/0.2.9.7`. The separate logging branch and its APK are untouched.

- Version: `0.2.9.7`
- versionCode: `20907`
- APK: `android-out/rustify-mobile-0.2.9.7-arm64-v8a.apk`

## Changes

### Soft linear pulse (default on)
- New Animations switch **Soft linear pulse**, on by default.
- The pulse rises and falls once per beat in a straight line: linear ramp up, linear ramp down, no overshoot, no bounce, no spring, no sine easing.
- Off brings back the older curved every-other-beat pulse style.
- Same beat map, BPM data, timing, beat engine and haptics as 0.2.9.6. The change is in how the pulse is drawn.
- The linear ramp uses no cosine or power step, so its tick cost is lower than the old wave.

### Moving dock glow (default off)
- New Glass VFX switch **Dock glow**, off by default.
- One soft light travels slowly along the outline of the bottom dock, the mini player and each dock icon outline.
- Colours come from the song's cover art palette and crossfade when the track changes.
- **Dock glow speed** slider 0 to 100, default low (25). Impact label is Low green at the default, Medium orange at mid speed and High red at high speed. The explanation notes the frame cost on low-end phones.
- **Dock glow opacity** slider 0 to 100, default 50. Same slider style as the outline controls. Both the Dock glow switch and the Dock glow speed label follow the speed impact colour.
- Pauses when the app is hidden, in the background or the screen is off, and does not run when no song plays.
- Battery saver halves the speed automatically; the explanation says so.
- Gradients are cached per outline and phase/palette/battery state advance once per frame. Off adds no draw work.

### Glass on Settings and the player control panel
- Every Settings group now sits on a quiet frosted glass card with the existing glass shader, rim highlight and capped RenderNode blur.
- The normal player control panel (progress area + playback transport row) uses the same glass treatment. BitChord keeps its plain progress bar, times and notice.
- All frosted cards share one throttled half-size window snapshot every 350 ms, so scrolling Settings does not capture a bitmap per card per frame.
- Blur follows the tab blur strength slider and the same 14 dp cap, clips to each card only, and stops when the app is hidden. Card blur does not depend on the tab strip blur switch, so cards still frost by default. No full-screen blur.
- Settings layout, order and wording are unchanged. Text stays white on the dark glass fill.
- 0.2.9.6 work stays: blur strength slider, settings profiles, performance work and patch notes.

### Patch notes and identity
- In-app patch notes have a clean-only 0.2.9.7 entry at the top, newest first; no logging entries.
- New settings save through the Rust settings JSON and follow named profiles.

## Cost checks (host, not phone frame readings)
- Pulse tick math host microbenchmark (Java mirror of old wave vs linear ramp, 20,000,000 ticks per run, JDK 17):
  - 600 BPM: old wave about 52.1–54.5 ns/tick; linear about 7.4–7.6 ns/tick; about 6.8–7.4x lower.
  - 120 BPM: old wave about 51.9–52.9 ns/tick; linear about 7.5–7.7 ns/tick; about 6.7–7.0x lower.
  - This measures the pulse math only, not a full phone frame or Canvas draw. Pulse target redraws stay on the existing Choreographer clock and the same TARGET_STEP filter; linear mode can request redraws on more beats at high BPM, bounded by one redraw per display frame.
- Glow draw cost: off returns before any draw call (0 extra strokes, 0 gradients); only one boolean check runs per beat-clock frame and the clock does not start for glow alone. On adds two sweep strokes per outline (dock bar, one per dock tab, mini player) with cached gradients and no per-frame array or gradient rebuilds after warmup.
- Glass blur cost: one shared half-size window capture per 350 ms while frosted cards draw; RenderNode blur is clipped to each card and capped at 14 dp. No full-screen blur.

## Verification
- Rust tests: 24/24 pass (`cargo test --no-default-features`).
- Full release build and `scripts/verify-apk.sh` pass, including clean-edition guard (no Spyware/SpyLogger/SpyLogProvider code or symbols).
- Strict and ultra audit rounds run until no remaining code-correctness blocker.

## Not checked without a phone
- Real on-device frame time and battery use for pulses, moving glow and glass blur.
- 120 Hz smoothness, 600 BPM breakcore feel and per-beat pulse look.
- Glow motion, cover-palette crossfade, pause on hidden/screen off and battery saver half speed.
- Frosted card contrast, blur look, control-panel fit on small screens and the glow on low-end phones.
- APK install and playback on a physical arm64 Android 13+ phone.
