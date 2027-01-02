# Rustify Mobile 0.2.9.5

Rustify Mobile 0.2.9.5 is the clean edition built from clean 0.2.9.3 code (`235504b`). It keeps every 0.2.9.3 feature and the haptic system, with no Spyware logging code. The app label is `Spotify`, the package stays `io.github.twinighted.rustifymobile`, versionCode is `20905`, and install-over-old keeps app data.

## 1. Engine optimisations (measured)

No visible or audible behaviour change. Old and new outputs were compared before keeping each change.

| Area | Before | After | Result |
| --- | --- | --- | --- |
| `BeatEstimator::push`, 180 s 44.1 kHz mono | 1048.5 ms | 344.0 ms | about 3.0x faster |
| Timing map `analyze`, 180 s 44.1 kHz mono | 159.3 ms | 65.9 ms | about 2.4x faster |
| `TimingScanner::push`, 180 s 44.1 kHz mono | 73.1 ms | 38.7 ms | about 1.9x faster |
| `url_encode` microbenchmark | 0.72 us/call | 0.05 us/call | about 14x faster |
| `query_param` microbenchmark | 0.14 us/call | 0.04 us/call | about 3.5x faster |

What changed:

- **Beat estimator (`bpm.rs`)**: mono/stereo frame averaging is specialised; autocorrelation and phase lock iterate only over positive onset buckets while keeping the same denominator and addition order; scratch buffers and lag/prior tables are reused or precomputed. A new level-only mode stops tempo/phase re-estimation while keeping bass/mid/treble levels exact.
- **Playback (`playback.rs`)**: an atomic `timing_ready` flag replaces the timing mutex lock on every decoded packet. When a saved timing map exists, the producer disables unused tempo estimation. Plain steady playback uses a constant-step fast path with the same sample arithmetic.
- **Timing scanner (`timing.rs`)**: mono/stereo specialisation and active-bucket iteration in both autocorrelation passes, fractional refinement and phase lock, with identical map output.
- **Equaliser (`eq.rs`)**: bit-identical bypass fast path when no bands, preamp change, effect, limiter or tap capture are active; unusual samples fall back to the original path.
- **Rust core and data**: allocation-light URL encoding, single-pass lyric cleanup, single serialisation on settings save, cached player `track`/`upcoming` JSON keyed by generation and queue identity, borrowed strings in library mapping, fast path for query keys without escapes, and faster colour hex output.
- **Kotlin image pipeline**: palette extraction now runs only when a song starts playing (`warmPalette`), not for every thumbnail or avatar; SHA-256 hex keys are cached; palette parsing and bin selection allocate less; HTTP buffers are pre-sized.
- **Kotlin UI hot paths**: cached gradients, shaders, paths, matrices, rects and HSV buffers replace per-frame allocations in glass buttons, tab bar, cards, mini player, backdrop, weather, pill text and visualizer; pulse maps and the pulse clock precompute beat length, reciprocal beat length and shape exponent; time labels update only when the shown second changes.

Host comparison harnesses confirmed bit-identical BPM, beat phase, bass/mid/treble levels and full timing maps across 44.1/48 kHz, 60/128.5/180/600 BPM, mono and stereo. The equaliser bypass was bit-identical over 200 cases x 2000 frames. Regression tests were added to `bpm.rs` (level-only mode and stereo average match full output), `timing.rs` (stereo scan matches mono scan), `eq.rs` (bypass matches plain volume scaling and limiter clamp) and `mix.rs` (plain/steady tempo uses the same constant resample step as the original bend formula); all 10 bpm, 6 timing and 13 eq tests pass.

## 2. Dead code cleanup (checked removals)

Every removal had zero references in source, resources, manifest and native code, and the app still builds and passes the APK checks.

- Removed unused `ui/SeekBarView.kt` (no Kotlin, XML or manifest references).
- Removed unused `DiscordCard.artistLine`.
- Removed unused `Native.playerSetAutoAdvance`, its wrapper, the `nativePlayerSetAutoAdvance` JNI export and `engine::set_auto_advance`.
- Removed unused `BpmPulse.currentBpm()`, `GlassTabBar.setSelected()`, `PlayerPanels.scrollColumn()`, `PlayerBackdrop.bandPaint`, `MiniPlayerBar.pillScale` and `PlayerController.prevPosition`.
- Removed unused `PulseMap.slotMs` property (the `slot` value is still parsed and validated) and unused `WeatherEffectsView` particle `restTime` field and `surfaceColor()` helper.

## 3. Outline strength doubled (same slider)

- The setting is **not** relabelled or renamed. The slider stays 0 to 100 with the same labels and default 55, and stored values still stay 0..1 (old saved 100 still shows 100).
- `Ui.outlineStrength(stored)` maps the stored value to `clamp(stored * 2, 0, 2)`; `Ui.outlineExtra(stored)` gives the part above the old 100 maximum, 0..1.
- New slider 50 gives the old 100, new slider 100 gives the old 200. New 0 keeps the old baseline rim (no redesign).
- Every outline consumer (glass button, card, tab bar, switch, slider, mini player, art rim, avatar, input fields, pill text) uses the doubled strength. Alpha values are clamped to 1 and stroke widths are capped so nothing overflows.
- No other setting, label, default or haptic behaviour changed.

## 4. Unreached items

- No phone or emulator is available here. UI frame cost, battery, 120 Hz smoothness, haptics and visual outline rendering on a device were not directly checked. The Rust core and host tests were run, and the release APK build and verify checks were run.
- Full audio/player tests on the host need Linux ALSA headers; bpm, timing, eq, core and data tests plus the standalone comparison harnesses were run instead.
