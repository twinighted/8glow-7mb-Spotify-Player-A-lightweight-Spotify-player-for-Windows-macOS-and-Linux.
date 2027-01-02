# Rustify Mobile 0.2.9.3

Rustify Mobile 0.2.9.3 is built on top of 0.2.9.2. This round fixes the pulse look and the phone bugs found after 0.2.9.2. Every other feature and setting stays the same. The app label is `Spotify`, the package stays `io.github.twinighted.rustifymobile`, versionCode is `20903`, and install-over-old keeps app data. The default launcher icon and the built-in vector glass icon are unchanged. No Spyware logging code from 0.2.9.1 is in this build.

## Haptics stay the same

- The 0.2.9.2 haptic engine is unchanged: same timing, same 18 ms lead, same every-other-beat ticks, same strength slider and same screen-off block.
- The normal pulse now follows that same beat clock and those same real haptic beats.

## New pulse systems

- **From scratch**: the old live equaliser pulse, the old map pulse and the old pulse helpers are removed. Two clean pulse systems replace them and share the beat clock and per-song timing map with the haptic engine.
- **Normal pulse (Beat filler off)**: peaks only on the real beats the haptic engine ticks on. It lands with the haptic hit, stays locked through seeks, pauses, track changes and fast irregular breakcore up to 600 BPM, and stays calm and wide on slow songs. No flicker, no stutter, no drift.
- **Filler pulse (Beat filler on)**: keeps the normal haptic engine and adds lighter extra beats between the real ticks. Its own pulse system keeps moving between real beats, softer on the filled beats and lifted by real kicks and drops from the timing map. Slow songs stay wide, fast songs stay tight, quiet parts stay soft, and drops hit harder. Extra haptic ticks are lighter than real beat ticks and still stop when the screen is off.
- **Beat filler switch**: a new Settings switch, off by default, with a short plain line and a Low impact label. It controls both the extra haptic beats and the filler pulse. When it is off, nothing about haptics or pulses changes from the normal path.
- **Accurate pulses switch**: still works as the simple fallback path. On uses the saved timing map; off uses the live tempo and live equaliser levels with the same new pulse timing.

## Song-palette glow

- The main colour of the song artwork is softened and cached per track. A soft glow in that colour sits around the song thumbnail and breathes gently with the beat.
- The same soft palette colour drives the outline and pulse glow on glass controls, the player and the haptic visual pulse. When a song has no artwork, a neutral soft fallback colour is used.

## Dock, buttons, lyrics sheet and BitChord

- **Steady dock and buttons**: the dock icons and glass buttons no longer flash, jump or redraw at random. The old code switched rim shaders at a pulse threshold and changed dock icon size on the beat. Outlines now keep the same glass gradient and add the song-colour glow smoothly on top, with no switch between frames. Dock icons stay still; the optional dock effect is a soft beat glow on the active tab bubble only, with no icon movement or size change. The button outline flash stays.
- **Lyrics sheet**: the sheet now opens at its final height on the first frame with a dark translucent wash behind the lyrics. It hides the transport and volume controls at once and no longer needs a swipe to look right.
- **BitChord art**: the optional bottom blur layer was drawing a full-screen opaque backdrop on top of the full-bleed album art. It now draws only the bottom band, so the full-bleed art over the dimmed blurred glow shows every time.

## No regressions

- Idle Settings row outlines stay solid clear white and never pulse or fade.
- Pulsing lyrics stay clipped inside the lyrics card.
- Every setting keeps its short plain line and impact label.

## Spyware test edition

0.2.9.1 Spyware is a separate logging-only test edition of 0.2.9 for one tester. It adds continuous phone readings and plain-text logs. It is not part of this normal build and no logging code is included here.

## Checks and limits

- Rust unit tests pass with `--no-default-features`, including the timing map tests for click tracks, 600 BPM breakcore, quiet parts and drops, plus the existing BPM tests up to 600 BPM.
- Rust core builds for arm64-v8a and `scripts/verify-apk.sh` checks version, label, signature, native library, OAuth/Discord values, 16 KB alignment and guard rails.
- No phone or emulator is available here: pulse-to-haptic sync, the Beat filler switch, the song-palette glow, the lyrics sheet first frame and BitChord art still need a phone check on a 120 Hz AMOLED screen. Frame cost is not measured.
- Rust crate version is `0.2.9+20903` because Cargo requires three-part semver; the app and Rust `VERSION` string report `0.2.9.3`.
