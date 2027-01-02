# Rustify Mobile 0.2.9.12.1 AB (experiment build)

Version name: 0.2.9.12.1 AB. Version code: 20913. Package: io.github.twinighted.rustifymobile.
Base: 0.2.9.12 (commit 7d070f4). Branch: `apk/ab`. Not a normal release.

This is a separate AB comparison build for the phone. It uses the same package and
signing key as the normal build and the same version name base 0.2.9.12 with an AB
label. The version code is one step above 20912 (20913), so a phone with the normal
0.2.9.12 build accepts it as an update. Every feature, setting, the True Black look,
Fredoka One text and the English-only resource filter stay the same.

## What differs from the normal 0.2.9.12 build

- The bending liquid-glass lens is removed from the dock and the mini player. Both
  now draw simple light see-through glass: one cached translucent gradient, one
  cached soft top edge and one thin white rim. By default there is no RuntimeShader
  lens, no backdrop capture, no blur bitmap and no RenderEffect.
- The mini player keeps its rounded glass pill, thin white rim, cover art, title,
  artist, progress line and play and next buttons.
- Fog and wet-glass sheen draw only inside the rounded dock pill. The full-width
  rectangular fog band and the lower-screen wet-glass rectangle are removed. Rain,
  the fog shader, white rims and the dock glow stay.
- Pulses are calmer. Kick and drop hits closer than 100 ms to another hit or to the
  next beat merge into one pulse. Each pulse eases up in about 33 ms (90% rise, 30 to
  50 ms target), holds briefly and eases down in about 166 ms (90% fall, 140 to
  220 ms target). A continuous baseline keeps the outline alive between beats, so
  fast songs never hard-blink. Timing is locked to the saved beat map and the real
  song position when Accurate pulses is on, and to the live tempo and equaliser path
  when it is off. Beat-grid beats are always accepted, so 600 BPM keeps every beat
  at 60, 90, 120, 144 and 165 Hz even when frame steps make the detected gap 97 ms.
- Cheaper drawing: the dock caches its visible label and icon arrays instead of
  mapping a new list on every frame, the mini player caches ellipsized title and
  artist strings, both cache their glass shaders, and the mini and dock backdrop
  captures are off unless the user turns on "Blur strip behind tab bar". That
  existing setting (off by default) still works: when on, it draws one small cached
  frosted backdrop clipped inside the dock pill, with no bending lens.

## Host-only numbers

These are host JVM model numbers from `scripts/host/AbHostBench.java` and
`scripts/host-run.sh`. They do not run Android views, RenderThread, SurfaceFlinger
or the GPU. Phone frame pacing, glass look and memory still need a phone check.

- Pulse rules host check: attack 90% = 33 ms, release 90% = 166 ms, baseline 0.080,
  normal peak 0.857. 600 BPM kept all 50 beats at 60, 90, 120, 144 and 165 Hz
  (144 Hz gaps 97 to 105 ms, beat slip at most 6 ms; 165 Hz gaps 97 to 103 ms,
  slip at most 3 ms). Dense extras: 51 hits at 20 ms spacing became 11 pulses,
  smallest gap 100 ms; an extra 40 ms before a beat merged, an extra 120 ms after
  a beat was accepted. Quiet part: value 0.020 to 0.149.
- 20 s at 120 Hz (2400 frames), host model over 10 runs across two host sessions
  (host timing is noisy): liquid wall 33.5 ms median (28 to 56 ms), CPU 50 ms
  median (40 to 90 ms), about 1520 KB allocated, 24000 modelled allocations; AB
  wall 26.5 ms median (22 to 40 ms), CPU 35 ms median (20 to 50 ms), about 1 KB
  allocated, 0 modelled allocations. The model uses the 0.2.9.12 default linear
  pulse and the AB envelope with tau 18 ms attack and 70 ms release.
- Existing host checks stay green: main-thread 100 ms test passes, playing harness
  shows 2400 frames for foreground and 0 frames for background/minimized.

## Checks run

- Release Gradle build `:app:assembleRelease` passed.
- `scripts/verify-apk.sh` passed (signature, identity, label, ABI, guard rails,
  16 KB page alignment) with the AB guard rails, including checks for no lens, no
  rectangular fog, beat-grid acceptance, and the optional strip blur setting.
- `scripts/host-run.sh` passed, including the new pulse rule checks and AB host
  benchmark.
- APK signer certificate SHA-256 matches the normal 0.2.9.12 APK:
  `5879b963ddd328482c7ee9d14d55cf2d72ba007df8fc6ccbd871f60960a5d5c5`.
- Rust core is unchanged from 0.2.9.12 and the committed arm64-v8a library is reused.

## Phone check list

1. Install over the normal 0.2.9.12 build; confirm the update installs and the
   Settings page shows 0.2.9.12.1 AB.
2. Compare dock and mini player glass with the normal build: light see-through
   glass, thin rim, no bending lens, no box or band behind them.
3. With a weather type on, confirm rain, fog inside the dock pill, white rims and the
   dock glow work; confirm no fog or haze rectangle outside the pill.
4. On slow, fast and 600 BPM tracks, check that pulses are one calm breath, never a
   hard on/off flicker, and stay on the beat after seeks, pauses and track changes.
5. Check 120 Hz smoothness, battery and memory on the Poco X8.
