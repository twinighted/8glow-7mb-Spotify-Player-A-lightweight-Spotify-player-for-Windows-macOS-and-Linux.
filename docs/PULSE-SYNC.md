# Pulse sync method (0.2.9.2)

## Goal

Keep glass outlines, thumbnail rim glow, Home visualizer and haptics on the
real beat from 40 to 600 BPM, through tempo changes, seeks, quiet parts, drops
and long songs, with no drift, no stutter and no cheap on/off flicker.

## Per-song timing map

On the first play of a track, `rust/vendor/rustify-audio/src/timing.rs` scans
the whole decoded waveform once:

1. **5 ms envelope**: mono RMS, low band (120 Hz one-pole), mid band and treble
   flux for the full track.
2. **Tempo**: autocorrelation over the whole track, an octave-safe pick, then a
   fractional search in 0.05 and 0.01 BPM steps. The fractional tempo is what
   keeps the grid on the beat for hours instead of sliding.
3. **Beat grid**: the onset envelope is correlated with the beat frequency to
   get the beat origin relative to track start (`phase_ms`).
4. **Per-beat map**: one slot per beat from the origin, with a 0..9 energy value
   from bass and onset strength, a quiet flag for low-energy rest sections,
   strong low-band hits (`kicks`), and drop points after quiet or low patches.
5. **Small file**: compact plain text of a few KB, saved next to the audio
   cache under `timing/<track key>.map`. Later plays load it and never rescan.
   The first-play scan runs in the background while the song plays, and the map
   joins the running song as soon as the save finishes.

## Pulse clock

- `BpmPulse` reads the audio playback position every display frame. With
  Accurate pulses on and a saved map, the pulse uses the map tempo, beat origin,
  per-beat energy, quiet rest and drop accents, with the live bass, mid and
  treble levels on top. Slow songs get a wider, calmer shape; fast songs get a
  tighter shape. A light frame filter keeps 120 Hz motion smooth without slowing
  the beat.
- With Accurate pulses off, the clock keeps the first stable tempo and uses the
  simpler live EQ path (beat wave plus live levels). No map is used.
- Without a map yet (before the first scan finishes), the live onset phase
  estimator refines the grid only when a new measured phase arrives, so the
  grid does not wobble on the same sample.
- Beats are a raised cosine with no jump at the beat. The pulse value is exactly
  zero while idle; GlassSwitch outlines stay solid clear white with no pulse and
  no fade.
- Haptics tick every other beat, 18 ms early to cover motor latency, and stop
  when the screen is off.

## Look

The thumbnail and cover pulse is one thin sharp rim with a fine soft glow just
outside the edge, about one stroke wide. There is no fat halo and no thick ring.
The button outline flash stays.

## Tests

`rust/vendor/rustify-audio/src/timing.rs` checks full-track maps for click tracks
from 60 to 600 BPM including a fractional 128.5 BPM track, phase lock, fast
breakcore, quiet sections, drops, strong kicks, text round-trip and map size.
`rust/vendor/rustify-audio/src/bpm.rs` keeps the existing live click-track,
tempo-change, level and phase tests.
