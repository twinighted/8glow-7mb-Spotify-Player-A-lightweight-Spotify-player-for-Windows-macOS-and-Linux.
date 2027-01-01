//! Cheap beat (BPM) estimate from decoded audio. It keeps one energy value per
//! 10 ms, autocorrelates the onset envelope a few times while the first 16 s
//! decode, then stops. No FFT, no per-frame heap work and no timers: once the
//! estimate is done the decoder thread does not touch it again.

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
    done: bool,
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
            done: false,
        }
    }

    /// Feeds interleaved PCM. Cheap: one multiply-add per frame.
    pub fn push(&mut self, samples: &[f32]) {
        if self.done || samples.is_empty() {
            return;
        }
        let ch = self.channels;
        for frame in samples.chunks_exact(ch) {
            let mut mono = 0f32;
            for &x in frame {
                mono += x;
            }
            mono /= ch as f32;
            self.acc += mono * mono;
            self.count += 1;
            if self.count >= self.bucket_frames {
                let energy = (self.acc / self.count as f32).sqrt();
                self.env.push(energy);
                self.acc = 0.;
                self.count = 0;
                if self.env.len() >= self.next_check || self.env.len() >= MAX_BUCKETS {
                    self.estimate();
                    if self.env.len() >= MAX_BUCKETS {
                        self.done = true;
                        break;
                    }
                    self.next_check = self.env.len() + REESTIMATE_EVERY;
                }
            }
        }
    }

    pub fn bpm(&self) -> f32 {
        self.bpm
    }

    pub fn is_done(&self) -> bool {
        self.done
    }

    /// Start again after a seek, so the onset envelope stays continuous.
    pub fn reset(&mut self) {
        if self.done {
            return;
        }
        self.acc = 0.;
        self.count = 0;
        self.env.clear();
        self.next_check = MIN_BUCKETS;
        self.bpm = 0.;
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
        // Positive energy flux is the beat onset strength.
        let mut onset = Vec::with_capacity(n);
        onset.push(0f32);
        for i in 1..n {
            let d = (self.env[i] - self.env[i - 1]) * scale;
            onset.push(d.max(0.));
        }
        let onset_mean = onset.iter().sum::<f32>() / n as f32;
        for v in &mut onset {
            *v -= onset_mean;
        }
        // Two autocorrelation views of the same onset envelope:
        //  - max view takes the stronger of the two neighbouring buckets. It does
        //    not lose amplitude when sharp onsets fall between buckets, which
        //    settles octave (half/double tempo) ties reliably.
        //  - linear view keeps the peak position accurate to 1 BPM.
        let mut max_w = [0f32; MAX_BPM + 1];
        let mut lin_w = [0f32; MAX_BPM + 1];
        let mut prior_v = [0f32; MAX_BPM + 1];
        for bpm in MIN_BPM..=MAX_BPM {
            let bpm_f = bpm as f32;
            let lag = ENV_HZ * 60. / bpm_f;
            let start = lag.ceil() as usize;
            if start + 8 >= n {
                continue;
            }
            let mut max_score = 0f32;
            let mut lin_score = 0f32;
            let mut count = 0usize;
            for i in start..n {
                let at = i as f32 - lag;
                let j = at.floor() as usize;
                let frac = at - j as f32;
                let prev = onset[j];
                let next = onset.get(j + 1).copied().unwrap_or(prev);
                let here = onset[i];
                if here > 0. {
                    if prev > 0. || next > 0. {
                        max_score += here * prev.max(next);
                        lin_score += here * (prev + (next - prev) * frac);
                    }
                }
                count += 1;
            }
            if count == 0 {
                continue;
            }
            // A very mild preference keeps ordinary tempos stable while still letting
            // fast click tracks and breakcore up to 600 BPM win when their beats line up.
            let prior = (-0.5 * (bpm_f / 112.).ln().powi(2) / 0.42f32.powi(2)).exp();
            prior_v[bpm] = 0.90 + 0.10 * prior;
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
    }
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
    fn silence_has_no_tempo() {
        let mut est = BeatEstimator::new(8000, 2);
        let silence = vec![0f32; 8000 * 2 * 9];
        for chunk in silence.chunks(4096) {
            est.push(chunk);
        }
        assert_eq!(est.bpm(), 0.);
    }
}
