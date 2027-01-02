# Pulse sync method (0.2.9.6)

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

## Haptics (unchanged from 0.2.9.2)

- Haptics tick every other beat, 18 ms early to cover motor latency, skip the
  first beat after a lock, keep a 90 ms minimum gap and stop when the screen is
  off. The strength slider and all timing stay exactly as in 0.2.9.2.

## Pulse clock (rewritten in 0.2.9.3, tuned in 0.2.9.5)

- `BpmPulse` reads the audio playback position every display frame and uses the
  same beat grid as the haptic engine. The old live EQ pulse, old map pulse and
  old pulse helpers are removed.
- **Normal pulse (Beat filler off)**: peaks only on the real beats the haptic
  engine ticks on (every other beat). It uses one wide raised-cosine swell per
  two beats, with the saved map tempo, beat origin, energy, quiet rest and drop
  accents, plus live levels. Slow songs stay wide and calm, fast songs stay
  tight, and the peak lands with the haptic hit. A light frame filter keeps
  120 Hz motion smooth.
- **Filler pulse (Beat filler on)**: keeps the normal haptic engine and adds a
  lighter extra tick on the skipped beats (the sub-beat grid at half the haptic
  rate) and on rising strong kicks/bass hits from the map. Filler ticks stay off
  in quiet map sections and still stop with the screen off. The visual pulse
  peaks on every beat, softer on filled beats, and lifts on real kicks from the
  map. A gentle floor keeps motion going between beats, quiet parts rest, and
  drops hit harder.
- With Accurate pulses off, both pulses use the simpler live tempo grid and live
  equaliser levels. Without a map yet, the live onset phase estimator refines
  the grid only when a new measured phase arrives.
- The pulse value is exactly zero while idle; GlassSwitch outlines stay solid
  clear white with no pulse and no fade.
- The soft song-palette colour is cached per track (`ImageLoader.pulseColorFor`).
  It drives the thumbnail glow, the pulse outlines and the haptic visual pulse,
  with a neutral soft fallback when there is no artwork.

## Look

The thumbnail has a soft song-palette glow around it that breathes with the
beat. Outlines glow clearly in the same colour while staying thin and clean:
the white glass gradient always stays underneath and the colour layer is added
with alpha tied to the pulse, so no shader switches at a threshold and nothing
blinks. Dock icons stay still; the optional dock effect is a soft beat glow on
the active tab only. There is no fat halo and no thick ring. The button outline
flash stays.

## Tests

`rust/vendor/rustify-audio/src/timing.rs` checks full-track maps for click tracks
from 60 to 600 BPM including a fractional 128.5 BPM track, phase lock, fast
breakcore, quiet sections, drops, strong kicks, text round-trip and map size.
`rust/vendor/rustify-audio/src/bpm.rs` keeps the existing live click-track,
tempo-change, level and phase tests.
