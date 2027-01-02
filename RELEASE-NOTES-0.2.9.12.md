# Rustify Mobile 0.2.9.12 (clean edition)

Version name: 0.2.9.12. Version code: 20912. Package: io.github.twinighted.rustifymobile.

## Full refresh rate and hard culling

- Removed the 60 fps cap from weather effects and the beat pulse, and the 16 Hz idle glass clock. Effects, pulses, weather and glass motion run at the full display refresh rate (120 Hz on a 120 Hz screen) while the app is on screen.
- The window stays on the highest rate up to 120 Hz while the app is resumed, not only during scrolls.
- When the app pauses, stops, hides or the screen turns off, every render clock, Choreographer callback, ValueAnimator, weather layer, glass capture, splash frame callback and pulse clock stops. Off-screen pulse targets are skipped and draw only their small rim area.
- Background and minimized state draws no frames. Audio, the media session and the notification keep working.
- On return there is no splash and no shader warm-up. The beat pulse restarts from the song position and the saved beat map.

## Liquid glass on the mini player and dock

- Replaced the dark pill and dock fill with an AGSL liquid-glass lens. The cached backdrop behind each glass shape is bent and magnified, strongest at the rounded rim edges, with a thin bright rim and a soft top highlight.
- Removed the hard dark band above the mini player. Screen content now scrolls right up to and under the mini player and dock.
- Fog, rain, wet glass and other glass effects stay enabled together with the lens. White rim outlines and the dock glow rim are unchanged.

## CPU and memory work

- Cached half-size RGB_565 backdrop captures replace full ARGB captures.
- Removed RenderEffect RenderNode blur from frosted cards and the dock strip. The small half-size capture is stretched with bilinear filtering instead, with the same strength control.
- Removed the full-size saveLayer around mini player text.
- The liquid lens reuses one shader, paint, path and matrix per view.
- Pulse dirty-rect redraws and off-screen culling reduce redraw work.

## Kept from 0.2.9.11 and 0.2.9.10

- Output device changes pause playback at the real position, show paused on the player, island and lock screen, and never auto-resume on the new device.
- Silent-playback watchdog: retry after about one second, pause and log after another second.
- Music keeps playing over TikTok focus.
- Settings load fix, double tap like on full and mini cover, Quick startup removed, star removed.

## Verification

- Rust tests, full release build, `scripts/verify-apk.sh`, host checks and strict/ultra audits are run before release.
- Host CPU/RSS numbers are model benchmarks only. They do not run Android views, RenderThread or the GPU. Real phone frame times, CPU, PSS/RSS and lens look need a phone check.
