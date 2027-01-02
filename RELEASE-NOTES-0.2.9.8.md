# Rustify Mobile 0.2.9.8 — clean edition

Built from the clean 0.2.9.7 branch `apk/0.2.9.7` commit `2348832` on branch `apk/0.2.9.8`. The separate logging branches and their APKs are untouched.

- Version: `0.2.9.8`
- versionCode: `20908`
- APK: `android-out/rustify-mobile-0.2.9.8-arm64-v8a.apk`

## Changes

### Search shader fix
- The search keyboard inset no longer pauses the weather and shader layers. Effects keep running while the search bar is active, while typing and while results load.
- The hidden, background, screen-off, splash, sheet, Wrapped, login and no-song pauses stay the same.

### Performance and culling
- The full player and Wrapped screen build on first open instead of at cold start; layer order above the page and below the weather layers is unchanged.
- The full-screen song background skips its offscreen layer at full opacity and keeps the exact same pixels.
- Insane-mode palette colour conversion is cached once per raw colour and mode instead of running twice every draw.
- Palette wash now checks foreground and screen state before starting its animator.
- Weather fog gradient caching now includes opacity, so cached shaders stay exact when the opacity slider moves.
- Repeated searches reuse a short 60-second result cache, cleared on sign out and on cache clear.
- No layout, wording, animation, effect look or haptic changed.

### Unused code removed
- Legacy unused weather settings `weather_wet_glass`, `weather_lightning`, `weather_sun_moon` and `weather_fog` from Kotlin models/parsing and the Rust settings JSON. The UI already derived every effect from the `fx_*` switches; old settings files still load because missing keys fall back to defaults.
- `Store.Companion.DEFAULT_REDIRECT`, which had no callers.
- The unreferenced vendored `rustify_core::readings` module and its data files.
- Five uncalled public methods in the vendored player: `reload_audio`, `set_paces`, `set_smart_shuffle`, `set_blocked_artists` and `play_upcoming`.

## Cost checks (host, not phone frame readings)
- APK size: 23,466,801 bytes (0.2.9.7) to 23,463,921 bytes (0.2.9.8), 2,880 bytes smaller.
- Host JVM math proxy (not Android ART or Canvas): linear pulse math about 4.7 ns/tick; glow sweep coordinate math about 16.2 ns/frame; two palette HSV conversions per frame about 28.6 ns/frame before versus about 2.2 ns/frame with the cache. Pulse and glow formulas are unchanged from 0.2.9.7; the glass number is only the removed colour conversion, not full blur render cost.
- Cold start, heavy screen open, idle CPU, playing CPU, RAM and redraws per second need a phone and were not measured on a device.

## Verification
- Rust tests: 24/24 pass (`cargo test --no-default-features`).
- Full release build and `scripts/verify-apk.sh` pass, including the clean-edition guard.
- Strict and ultra audit rounds run until clean.

## Not checked without a phone
- Real on-device cold start, heavy screen open, CPU, RAM and redraws per second.
- The search shader fix with the keyboard open, typing and results on screen.
- First-open full player and Wrapped flows, layer order, Back handling and cover-art morphing.
- Visual comparison of the full-opacity background, palette cache, search cache and weather gradients on a physical screen.
