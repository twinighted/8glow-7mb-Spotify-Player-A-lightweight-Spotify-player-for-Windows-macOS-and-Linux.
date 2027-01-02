//! Cheap beat (BPM) and three-band energy estimate from decoded audio. It keeps
//! one energy value per 5 ms, autocorrelates the onset envelope from the first
//! 5 s on and keeps a rolling ~12 s window so tempo changes later in a song are
//! followed too. Light one-pole filters measure bass, mid and treble energy for
//! the bass thumbnail pulse, Home visualizer and Accurate pulses. No FFT, no
//! per-frame heap work and no timers: the decoder thread only feeds PCM.

const ENV_HZ: f32 = 200.0;
const MIN_BUCKETS: usize = 1000; // 5 s
const MAX_BUCKETS: usize = 3200; // 16 s
const REESTIMATE_EVERY: usize = 400; // 2 s
const MIN_BPM: usize = 40;
const MAX_BPM: usize = 600;

pub struct BeatEstimator {
    channels: usize,
    bucket_frames: usize,
    acc: f32,
    count: usize,
    env: Vec<f32>,
    next_check: usize,
    bpm: f32,
    /// Phase of the beat grid relative to the start of the track, 0..beat_ms.
    beat_phase_ms: f32,
    /// Source time of the first bucket still in `env`, in ms.
    origin_ms: f32,
    /// Real duration of one RMS bucket in ms (bucket_frames is rounded at 44.1 kHz).
    bucket_ms: f32,
    done: bool,
    alpha_low: f32,
    alpha_mid: f32,
    lp_low: f32,
    lp_mid: f32,
    low_sum: f32,
    mid_sum: f32,
    high_sum: f32,
    low_level: f32,
    mid_level: f32,
    high_level: f32,
    /// False once a saved whole-track map is available: levels keep updating,
    /// but the repeated tempo/phase estimation stops.
    estimate_enabled: bool,
    /// Scratch onset envelope for estimate(), reused to avoid heap churn.
    onset_buf: Vec<f32>,
    /// Indices of positive onset buckets, so autocorrelation skips zeros.
    active_buf: Vec<usize>,
}

impl BeatEstimator {
    pub fn new(sample_rate: u32, channels: usize) -> Self {
        let channels = channels.max(1);
        let bucket_frames = ((sample_rate as f32 / ENV_HZ).round() as usize).max(1);
        Self {
            channels,
            bucket_frames,
            acc: 0.,
            count: 0,
            env: Vec::with_capacity(MAX_BUCKETS + 2),
            next_check: MIN_BUCKETS,
            bpm: 0.,
            beat_phase_ms: 0.,
            origin_ms: 0.,
            bucket_ms: 1000. * bucket_frames as f32 / sample_rate.max(1) as f32,
            done: false,
            alpha_low: 1. - (-std::f32::consts::TAU * 160. / sample_rate.max(1) as f32).exp(),
            alpha_mid: 1. - (-std::f32::consts::TAU * 2000. / sample_rate.max(1) as f32).exp(),
            lp_low: 0.,
            lp_mid: 0.,
            low_sum: 0.,
            mid_sum: 0.,
            high_sum: 0.,
            low_level: 0.,
            mid_level: 0.,
            high_level: 0.,
            estimate_enabled: true,
            onset_buf: Vec::with_capacity(MAX_BUCKETS + 2),
            active_buf: Vec::with_capacity(MAX_BUCKETS + 2),
        }
    }

    /// Stops tempo and phase estimation while keeping bass/mid/treble levels live.
    pub fn set_estimate_enabled(&mut self, on: bool) {
        if self.estimate_enabled == on {
            return;
        }
        self.estimate_enabled = on;
        if !on {
            self.env.clear();
            self.next_check = usize::MAX;
        } else {
            self.next_check = MIN_BUCKETS;
        }
    }

    /// Feeds interleaved PCM. Cheap: one multiply-add per frame.
    pub fn push(&mut self, samples: &[f32]) {
        if self.done || samples.is_empty() {
            return;
        }
        let ch = self.channels;
        macro_rules! frame_sample {
            ($mono:expr) => {{
                let mono: f32 = $mono;
                self.acc += mono * mono;
                // Three cheap one-pole views of the same mono sample:
                // low (bass), low->mid band and the rest (treble).
                self.lp_low += (mono - self.lp_low) * self.alpha_low;
                self.lp_mid += (mono - self.lp_mid) * self.alpha_mid;
                let low = self.lp_low;
                let mid = self.lp_mid - self.lp_low;
                let high = mono - self.lp_mid;
                self.low_sum += low * low;
                self.mid_sum += mid * mid;
                self.high_sum += high * high;
                self.count += 1;
                if self.count >= self.bucket_frames {
                    let n = self.count as f32;
                    let energy = (self.acc / n).sqrt();
                    let low = (self.low_sum / n).sqrt();
                    let mid = (self.mid_sum / n).sqrt();
                    let high = (self.high_sum / n).sqrt();
                    // Map RMS to a soft 0..1 display level. Music sits around
                    // 0.1-0.35 RMS, so these gains keep normal songs lively without
                    // clipping quiet details to zero.
                    let lt = (low * 4.2).clamp(0., 1.);
                    let mt = (mid * 6.0).clamp(0., 1.);
                    let ht = (high * 8.0).clamp(0., 1.);
                    self.low_level += (lt - self.low_level) * 0.45;
                    self.mid_level += (mt - self.mid_level) * 0.45;
                    self.high_level += (ht - self.high_level) * 0.45;
                    self.acc = 0.;
                    self.count = 0;
                    self.low_sum = 0.;
                    self.mid_sum = 0.;
                    self.high_sum = 0.;
                    if self.estimate_enabled {
                        self.env.push(energy);
                        if self.env.len() >= self.next_check || self.env.len() >= MAX_BUCKETS {
                            self.estimate();
                            if self.env.len() >= MAX_BUCKETS {
                                // Keep a rolling ~12 s window so a slow start, a beat
                                // change or a fast outro is re-read during the song.
                                let dropped = REESTIMATE_EVERY * 2;
                                self.env.drain(..dropped);
                                self.origin_ms += dropped as f32 * self.bucket_ms;
                            }
                            self.next_check = self.env.len() + REESTIMATE_EVERY;
                        }
                    }
                }
            }};
        }
        if ch == 1 {
            for &x in samples {
                frame_sample!(x);
            }
        } else if ch == 2 {
            for frame in samples.chunks_exact(2) {
                frame_sample!((frame[0] + frame[1]) * 0.5);
            }
        } else {
            for frame in samples.chunks_exact(ch) {
                let mut mono = 0f32;
                for &x in frame {
                    mono += x;
                }
                frame_sample!(mono / ch as f32);
            }
        }
    }

    pub fn bpm(&self) -> f32 {
        self.bpm
    }

    pub fn is_done(&self) -> bool {
        self.done
    }

    /// Phase of the beat grid relative to track start, in ms (0..beat length).
    pub fn beat_phase_ms(&self) -> f32 {
        self.beat_phase_ms
    }

    /// Smoothed bass (low band) energy, 0..1.
    pub fn bass(&self) -> f32 {
        self.low_level
    }

    /// Smoothed mid band energy, 0..1.
    pub fn mid(&self) -> f32 {
        self.mid_level
    }

    /// Smoothed treble (high band) energy, 0..1.
    pub fn treble(&self) -> f32 {
        self.high_level
    }

    /// Start again after a seek, so the onset envelope stays continuous.
    pub fn reset(&mut self) {
        self.reset_at(0.);
    }

    /// Start again at a known source position (ms) after a seek or track change.
    pub fn reset_at(&mut self, origin_ms: f32) {
        if self.done {
            return;
        }
        self.origin_ms = origin_ms.max(0.);
        self.beat_phase_ms = 0.;
        self.acc = 0.;
        self.count = 0;
        self.env.clear();
        self.next_check = if self.estimate_enabled { MIN_BUCKETS } else { usize::MAX };
        self.bpm = 0.;
        self.lp_low = 0.;
        self.lp_mid = 0.;
        self.low_sum = 0.;
        self.mid_sum = 0.;
        self.high_sum = 0.;
        self.low_level = 0.;
        self.mid_level = 0.;
        self.high_level = 0.;
    }

    fn estimate(&mut self) {
        let n = self.env.len();
        if n < MIN_BUCKETS {
            return;
        }
        let mean_energy = self.env.iter().sum::<f32>() / n as f32;
        if mean_energy < 1e-5 {
            return;
        }
        let scale = 1. / mean_energy.max(1e-6);
        // Positive energy flux is the beat onset strength. Reuse the scratch
        // buffer so repeated estimates do not allocate.
        let mut onset = std::mem::take(&mut self.onset_buf);
        onset.clear();
        onset.push(0f32);
        for i in 1..n {
            let d = (self.env[i] - self.env[i - 1]) * scale;
            onset.push(d.max(0.));
        }
        let onset_mean = onset.iter().sum::<f32>() / n as f32;
        for v in &mut onset {
            *v -= onset_mean;
        }
        let mut active = std::mem::take(&mut self.active_buf);
        active.clear();
        for (i, &o) in onset.iter().enumerate() {
            if o > 0. {
                active.push(i);
            }
        }
        // Two autocorrelation views of the same onset envelope:
        //  - max view takes the stronger of the two neighbouring buckets. It does
        //    not lose amplitude when sharp onsets fall between buckets, which
        //    settles octave (half/double tempo) ties reliably.
        //  - linear view keeps the peak position accurate to 1 BPM.
        let (lags, priors) = bpm_tables();
        let mut max_w = [0f32; MAX_BPM + 1];
        let mut lin_w = [0f32; MAX_BPM + 1];
        let mut prior_v = [0f32; MAX_BPM + 1];
        for bpm in MIN_BPM..=MAX_BPM {
            let lag = lags[bpm];
            let start = lag.ceil() as usize;
            if start + 8 >= n {
                continue;
            }
            let first = active.partition_point(|&i| i < start);
            let count = n - start;
            let mut max_score = 0f32;
            let mut lin_score = 0f32;
            for &i in &active[first..] {
                let at = i as f32 - lag;
                let j = at.floor() as usize;
                let frac = at - j as f32;
                let prev = onset[j];
                let next = onset.get(j + 1).copied().unwrap_or(prev);
                if prev > 0. || next > 0. {
                    let here = onset[i];
                    max_score += here * prev.max(next);
                    lin_score += here * (prev + (next - prev) * frac);
                }
            }
            if count == 0 {
                continue;
            }
            prior_v[bpm] = priors[bpm];
            max_w[bpm] = max_score / count as f32 * prior_v[bpm];
            lin_w[bpm] = lin_score / count as f32 * prior_v[bpm];
        }
        // The max view keeps full strength when a sharp onset lands between two
        // buckets, so it detects fast harmonics. It treats a whole one-bucket lag
        // window as equal, though, which would bias toward the slow edge. Use the
        // sharp linear view to find the true peak inside each strong max window.
        let mut best_score = 0f32;
        let mut best_bpm = 0usize;
        for bpm in MIN_BPM..=MAX_BPM {
            if max_w[bpm] > best_score {
                best_score = max_w[bpm];
                best_bpm = bpm;
            }
        }
        if best_bpm == 0 || best_score <= 1e-5 {
            self.onset_buf = onset;
            self.active_buf = active;
            return;
        }
        // A fast click track also correlates at its slower subharmonics (600 BPM
        // matches at 300, 200, 150, 120 and so on). Pick the highest strong local
        // peak instead of the old low-tempo prior so 200-600 BPM stays true tempo.
        let threshold = best_score * 0.68;
        let mut chosen = best_bpm;
        for bpm in (MIN_BPM..=MAX_BPM).rev() {
            if max_w[bpm] >= threshold {
                chosen = bpm;
                break;
            }
        }
        // Refine to the sharp linear peak near the octave-safe pick. The window grows
        // a little with tempo because one 5 ms envelope bucket is a wider BPM span
        // at fast tempos.
        let span = (chosen / 20).max(3);
        let lo = chosen.saturating_sub(span).max(MIN_BPM);
        let hi = (chosen + span).min(MAX_BPM);
        let mut refined = best_bpm;
        let mut refined_score = 0f32;
        for bpm in lo..=hi {
            if lin_w[bpm] > refined_score {
                refined_score = lin_w[bpm];
                refined = bpm;
            }
        }
        self.bpm = if refined_score > 1e-5 { refined as f32 } else { chosen as f32 };
        // Beat-phase lock: correlate the onset envelope with the beat frequency
        // to find where the beats really sit relative to track start. The pulse,
        // haptics and visualizer use this phase instead of guessing from zero.
        let beat_ms = 60_000. / self.bpm.max(1.);
        let mut re = 0f32;
        let mut im = 0f32;
        for &i in &active {
            let o = onset[i];
            let t = self.origin_ms + i as f32 * self.bucket_ms;
            let ang = std::f32::consts::TAU * t / beat_ms;
            re += o * ang.cos();
            im += o * ang.sin();
        }
        self.onset_buf = onset;
        self.active_buf = active;
        if re * re + im * im > 1e-10 {
            let phase = im.atan2(re) / std::f32::consts::TAU * beat_ms;
            self.beat_phase_ms = ((phase % beat_ms) + beat_ms) % beat_ms;
        }
    }
}

/// Lag in buckets and the mild tempo prior for every BPM, computed once.
fn bpm_tables() -> &'static ([f32; MAX_BPM + 1], [f32; MAX_BPM + 1]) {
    use std::sync::OnceLock;
    static TABLES: OnceLock<([f32; MAX_BPM + 1], [f32; MAX_BPM + 1])> = OnceLock::new();
    TABLES.get_or_init(|| {
        let mut lags = [0f32; MAX_BPM + 1];
        let mut priors = [0f32; MAX_BPM + 1];
        for bpm in MIN_BPM..=MAX_BPM {
            let bpm_f = bpm as f32;
            lags[bpm] = ENV_HZ * 60. / bpm_f;
            let prior = (-0.5 * (bpm_f / 112.).ln().powi(2) / 0.42f32.powi(2)).exp();
            priors[bpm] = 0.90 + 0.10 * prior;
        }
        (lags, priors)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn clicks(bpm: f32, seconds: f32, rate: u32) -> Vec<f32> {
        let total = (rate as f32 * seconds) as usize;
        let mut out = vec![0f32; total];
        let beat = rate as f32 * 60. / bpm;
        let mut start = rate as f32 * 0.25;
        while (start as usize) < total {
            let len = (rate as f32 * 0.035) as usize;
            for i in 0..len {
                let idx = start as usize + i;
                if idx >= total {
                    break;
                }
                let fade = 1. - i as f32 / len as f32;
                out[idx] += 0.55 * fade * (std::f32::consts::TAU * 880. * i as f32 / rate as f32).sin();
            }
            start += beat;
        }
        out
    }

    #[test]
    fn finds_click_track_tempos() {
        for bpm in [60f32, 84., 100., 120., 140., 152., 180.] {
            let mut est = BeatEstimator::new(8000, 1);
            let samples = clicks(bpm, 10., 8000);
            for chunk in samples.chunks(1024) {
                est.push(chunk);
            }
            let got = est.bpm();
            assert!((got - bpm).abs() <= 3., "expected {bpm}, got {got}");
        }
    }

    #[test]
    fn finds_fast_click_track_tempos_up_to_600() {
        for bpm in [200f32, 240., 300., 360., 400., 480., 500., 600.] {
            let mut est = BeatEstimator::new(8000, 1);
            let samples = clicks(bpm, 10., 8000);
            for chunk in samples.chunks(1024) {
                est.push(chunk);
            }
            let got = est.bpm();
            assert!((got - bpm).abs() <= 4., "expected {bpm}, got {got}");
        }
    }

    #[test]
    fn fast_breakcore_pattern_stays_true_tempo() {
        // 600 BPM kicks with alternating accents: the beat clock must still land on
        // the fast pulse, not fold down to a 120 or 150 BPM half-time feel.
        let rate = 8000u32;
        let seconds = 10f32;
        let total = (rate as f32 * seconds) as usize;
        let mut out = vec![0f32; total];
        let beat = rate as f32 * 60. / 600.;
        let mut index = 0usize;
        let mut start = rate as f32 * 0.2;
        while (start as usize) < total {
            let accent = if index % 4 == 0 { 0.9 } else { 0.42 };
            let len = (rate as f32 * 0.03) as usize;
            for i in 0..len {
                let at = start as usize + i;
                if at >= total {
                    break;
                }
                let fade = 1. - i as f32 / len as f32;
                out[at] += accent * fade * (std::f32::consts::TAU * 880. * i as f32 / rate as f32).sin();
            }
            start += beat;
            index += 1;
        }
        let mut est = BeatEstimator::new(rate, 1);
        for chunk in out.chunks(1024) {
            est.push(chunk);
        }
        let got = est.bpm();
        assert!((got - 600.).abs() <= 4., "expected 600, got {got}");
    }

    #[test]
    fn follows_a_tempo_change_later_in_the_song() {
        let rate = 8000u32;
        let mut samples = clicks(120., 12., rate);
        samples.extend(clicks(180., 14., rate));
        let mut est = BeatEstimator::new(rate, 1);
        for chunk in samples.chunks(1024) {
            est.push(chunk);
        }
        let got = est.bpm();
        assert!((got - 180.).abs() <= 4., "expected the new 180 BPM, got {got}");
    }

    #[test]
    fn locks_beat_phase_to_real_onset_positions() {
        let rate = 8000u32;
        let samples = clicks(120., 12., rate);
        let mut est = BeatEstimator::new(rate, 1);
        for chunk in samples.chunks(1024) {
            est.push(chunk);
        }
        assert!((est.bpm() - 120.).abs() <= 3., "bpm={}", est.bpm());
        // clicks() starts at 250 ms and the beat is 500 ms: phase should be ~250 ms.
        assert!((est.beat_phase_ms() - 250.).abs() <= 25., "phase={}", est.beat_phase_ms());
    }

    #[test]
    fn locks_phase_at_normal_stream_rates_and_after_long_runs() {
        // 44.1 kHz buckets are 221 frames (5.0113 ms), not exactly 5 ms: the phase
        // and rolling origin must use the real bucket time or they drift.
        for (rate, bpm, secs) in [(44_100u32, 120f32, 60f32), (48_000, 120., 60.), (44_100, 600., 30.), (48_000, 600., 30.)] {
            let samples = clicks(bpm, secs, rate);
            let mut est = BeatEstimator::new(rate, 1);
            for chunk in samples.chunks(2048) {
                est.push(chunk);
            }
            assert!((est.bpm() - bpm).abs() <= 3., "rate={rate} bpm={} est={}", bpm, est.bpm());
            let beat_ms = 60_000. / bpm;
            let expected = 250. % beat_ms;
            let got = est.beat_phase_ms();
            let raw = (got - expected).abs();
            let diff = raw.min(beat_ms - raw);
            assert!(diff <= 25., "rate={rate} bpm={bpm} secs={secs} phase={got} expected~{expected}");
        }
    }

    #[test]
    fn measures_bass_mid_and_silence_levels() {
        let rate = 8000u32;
        let mut bass = BeatEstimator::new(rate, 1);
        let tone: Vec<f32> = (0..rate as usize * 2)
            .map(|i| (std::f32::consts::TAU * 80. * i as f32 / rate as f32).sin() * 0.4)
            .collect();
        for chunk in tone.chunks(1024) {
            bass.push(chunk);
        }
        assert!(bass.bass() > 0.35, "bass={}", bass.bass());
        assert!(bass.bass() > bass.treble(), "bass={} treble={}", bass.bass(), bass.treble());

        let mut quiet = BeatEstimator::new(rate, 1);
        for chunk in vec![0f32; rate as usize * 2].chunks(1024) {
            quiet.push(chunk);
        }
        assert!(quiet.bass() < 0.01 && quiet.mid() < 0.01 && quiet.treble() < 0.01);
    }

    #[test]
    fn silence_has_no_tempo() {
        let mut est = BeatEstimator::new(8000, 2);
        let silence = vec![0f32; 8000 * 2 * 9];
        for chunk in silence.chunks(4096) {
            est.push(chunk);
        }
        assert_eq!(est.bpm(), 0.);
    }

    #[test]
    fn level_only_mode_matches_full_estimator_levels() {
        let rate = 8000u32;
        let samples = clicks(180., 14., rate);
        let mut full = BeatEstimator::new(rate, 1);
        let mut levels = BeatEstimator::new(rate, 1);
        levels.set_estimate_enabled(false);
        for chunk in samples.chunks(1024) {
            full.push(chunk);
            levels.push(chunk);
        }
        assert!(full.bpm() > 0.);
        assert_eq!(levels.bass().to_bits(), full.bass().to_bits());
        assert_eq!(levels.mid().to_bits(), full.mid().to_bits());
        assert_eq!(levels.treble().to_bits(), full.treble().to_bits());
    }

    #[test]
    fn stereo_average_matches_mono_frames() {
        let rate = 8000u32;
        let mono = clicks(150., 10., rate);
        let stereo: Vec<f32> = mono.iter().flat_map(|&s| [s, s]).collect();
        let mut a = BeatEstimator::new(rate, 1);
        let mut b = BeatEstimator::new(rate, 2);
        for chunk in mono.chunks(512) { a.push(chunk); }
        for chunk in stereo.chunks(1024) { b.push(chunk); }
        assert_eq!(a.bpm().to_bits(), b.bpm().to_bits());
        assert_eq!(a.beat_phase_ms().to_bits(), b.beat_phase_ms().to_bits());
        assert_eq!(a.bass().to_bits(), b.bass().to_bits());
        assert_eq!(a.mid().to_bits(), b.mid().to_bits());
        assert_eq!(a.treble().to_bits(), b.treble().to_bits());
    }
}
