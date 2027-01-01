# Rustify Mobile 0.2.9.2

Rustify Mobile 0.2.9.2 is built on top of 0.2.9. This is a pulse-only polish round. Every other feature and setting stays the same. The app label is `Spotify`; the package stays `io.github.twinighted.rustifymobile`, versionCode is `20902`, and install-over-old keeps app data. The default launcher icon and the built-in vector glass icon are unchanged. No Spyware logging code from 0.2.9.1 is in this build.

## Pulse look and timing

- **No flicker**: pulses use a smooth raised-cosine breath with a soft rise and fall. There is no hard on/off step and no random blinking parts. A light frame filter keeps motion smooth on 120 Hz screens. When nothing plays, the pulse value is zero and Settings row outlines stay solid clear white with no pulse and no fade.
- **Clean thumbnail pulse**: the cover and thumbnail rim is one thin, sharp line with a fine soft glow just outside the edge. The old fat halo and thick chunky ring are gone. The glow breathes with the beat and the low end.
- **Per-song timing map**: on first play the Rust scanner reads the whole track waveform and its bass, mid and treble bands. It finds the tempo, beat grid, strong kicks, bass hits, drops and quiet parts, and saves a small text map of a few KB keyed by track id. Later plays load the map and do not scan again.
- **Map-driven pulse**: the pulse follows the saved map and the audio beat clock, with the live bass, mid and treble levels on top. Slow songs get calm wide pulses, fast songs tight ones, quiet parts rest, and drops hit harder.
- **Steady on the beat**: the map stores a fractional tempo and beat origin, so the pulse stays on the beat for hours, after seeks, after pause, on track changes and on fast irregular breakcore up to 600 BPM.
- **Accurate pulses switch**: on uses the saved timing map and map timing. Off uses the simpler live equaliser path with the first stable tempo.
- **No regressions**: idle outlines stay solid white, the button outline flash stays, and the pulsing lyric line stays clipped inside the lyrics card.

## Spyware test edition

0.2.9.1 Spyware is a separate logging-only test edition of 0.2.9 for one tester. It adds continuous phone readings and plain-text logs. It is not part of this normal build and no logging code is included here.

## Checks and limits

- Rust unit tests pass with `--no-default-features`, including the timing map tests for click tracks, 600 BPM breakcore, quiet parts and drops, plus the existing BPM tests up to 600 BPM.
- Rust core builds for arm64-v8a and `scripts/verify-apk.sh` checks version, label, signature, native library, OAuth/Discord values, 16 KB alignment and guard rails.
- No phone or emulator is available here: pulse feel, frame cost, the thin rim glow and the saved maps still need a phone check on a 120 Hz AMOLED screen.
- Rust crate version is `0.2.9+20902` because Cargo requires three-part semver; the app and Rust `VERSION` string report `0.2.9.2`.
