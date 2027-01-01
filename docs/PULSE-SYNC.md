# Pulse sync method (0.2.9)

## Goal

Keep glass outlines, thumbnail pulse, Home visualizer and haptics on the real
beat from 40 to 600 BPM, through tempo changes, seeks and long songs, with no
drift and no cheap on/off flicker.

## What we compared

- **Wall-clock timers**: simple, but they drift from the audio clock and break on
  pause, seek and output latency.
- **Fixed BPM from the first 15 s**: locks to an intro, misses tempo changes and
  has no idea where the beats sit.
- **Audio-clock phase lock (chosen)**: read the playback position from the audio
  engine each frame and lock the pulse grid to the onset phase measured in Rust.

## How it works

1. **Onset envelope** (`rust/vendor/rustify-audio/src/bpm.rs`): mono RMS in
   ~5 ms buckets, positive energy flux gives the onset strength. A rolling ~12 s
   window is re-estimated every ~2 s, so tempo changes are followed through the
   song.
2. **Tempo**: autocorrelation over the onset envelope, refined around the peak,
   clamped to 40-600 BPM. The bucket time is `1000 * bucket_frames / sample_rate`
   (221 frames at 44.1 kHz is 5.0113 ms, not 5 ms), so the timeline does not drift.
3. **Beat phase**: the onset envelope is correlated with the beat frequency; the
   angle gives the beat-grid origin relative to track start (`beat_phase_ms`).
   The value is published before the BPM so a reader never pairs a new tempo with
   an old phase.
4. **Clock**: `BpmPulse` computes phase from the audio position and the measured
   grid origin. Beats are a raised-cosine wave (1 at the beat, 0 at half beat) so
   the pulse flows instead of flickering. When Accurate pulses is on, the grid
   glides toward each refined phase (at most 1.5 ms per frame, snapping above
   80 ms after a seek); when off, the first stable estimate stays.
5. **Haptics**: one short tick every other beat, 18 ms early to cover motor
   latency, amplitude from the strength slider, stopped when the screen is off.
6. **Levels**: smoothed bass, mid and treble are polled at ~90 ms and drive the
   separate thumbnail pulse, bass rim and Home visualizer without needing a BPM.

## Tests

`rust/vendor/rustify-audio/src/bpm.rs` checks click tracks at 60-600 BPM, a
breakcore pattern, a tempo change mid-song, bass/mid/silence levels, and phase
lock at 8 kHz, 44.1 kHz and 48 kHz including 60 s at 120 BPM and 30 s at 600 BPM.
