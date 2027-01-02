//! Whole-track pulse timing map.
//!
//! On the first play of a track the whole decoded waveform is scanned once with
//! four cheap one-pole band views and a 5 ms RMS envelope. The scan finds the
//! track tempo, the beat grid phase, per-beat energy (beats, bass hits, strong
//! kicks), drops and quiet sections. The result is small (a few KB as text)
//! and is saved per track id, so later plays load it and never scan again.

const RATE: f32 = 200.0; // 5 ms envelope buckets
const MIN_BPM: f32 = 40.0;
const MAX_BPM: f32 = 600.0;
const MAX_KICKS: usize = 400;
const MAX_DROPS: usize = 64;

#[derive(Clone, Debug, PartialEq)]
pub struct TimingMap {
    /// Tempo in beats per minute, fractional when the track is not an integer tempo.
    pub bpm: f32,
    /// Beat grid origin relative to track start, 0..beat_ms.
    pub phase_ms: f32,
    /// Length of one beat in ms.
    pub slot_ms: f32,
    /// Track duration in ms.
    pub duration_ms: u64,
    /// Per-beat energy 0..9, starting at the first beat at `phase_ms`.
    pub energy: Vec<u8>,
    /// Per-beat quiet flag (1 = quiet rest, 0 = normal).
    pub quiet: Vec<u8>,
    /// Drop points: (time_ms, strength 1..9).
    pub drops: Vec<(u32, u8)>,
    /// Strong low-band hits: (time_ms, strength 1..9).
    pub kicks: Vec<(u32, u8)>,
}

impl TimingMap {
    pub fn is_valid(&self) -> bool {
        self.bpm.is_finite()
            && self.bpm >= MIN_BPM
            && self.bpm <= MAX_BPM
            && self.slot_ms.is_finite()
            && self.slot_ms > 0.0
            && self.phase_ms.is_finite()
            && self.duration_ms > 0
            && self.energy.len() == self.quiet.len()
    }

    pub fn beat_ms(&self) -> f64 {
        60_000.0 / self.bpm.max(1.0) as f64
    }

    /// Encodes the map as compact plain text (a few KB).
    pub fn encode(&self) -> String {
        let mut out = String::with_capacity(256 + self.energy.len() * 2 + self.kicks.len() * 7);
        out.push_str("RUSTIFY_TIMING_V1\n");
        out.push_str(&format!("bpm={:.4}\n", self.bpm));
        out.push_str(&format!("phase={:.4}\n", self.phase_ms));
        out.push_str(&format!("slot={:.4}\n", self.slot_ms));
        out.push_str(&format!("duration={}\n", self.duration_ms));
        out.push_str("energy=");
        for &v in &self.energy {
            out.push((b'0' + v.min(9)) as char);
        }
        out.push('\n');
        out.push_str("quiet=");
        for &v in &self.quiet {
            out.push(if v != 0 { '1' } else { '0' });
        }
        out.push('\n');
        out.push_str("drops=");
        for (i, &(t, s)) in self.drops.iter().enumerate() {
            if i > 0 {
                out.push(',');
            }
            out.push_str(&format!("{t}:{}", s.min(9)));
        }
        out.push('\n');
        out.push_str("kicks=");
        for (i, &(t, s)) in self.kicks.iter().enumerate() {
            if i > 0 {
                out.push(',');
            }
            out.push_str(&format!("{t}:{}", s.min(9)));
        }
        out.push('\n');
        out
    }

    pub fn decode(text: &str) -> Option<Self> {
        let mut lines = text.lines();
        if lines.next()? != "RUSTIFY_TIMING_V1" {
            return None;
        }
        let mut bpm = 0f32;
        let mut phase_ms = 0f32;
        let mut slot_ms = 0f32;
        let mut duration_ms = 0u64;
        let mut energy = Vec::new();
        let mut quiet = Vec::new();
        let mut drops = Vec::new();
        let mut kicks = Vec::new();
        for line in lines {
            let (key, value) = line.split_once('=')?;
            match key {
                "bpm" => bpm = value.trim().parse().ok()?,
                "phase" => phase_ms = value.trim().parse().ok()?,
                "slot" => slot_ms = value.trim().parse().ok()?,
                "duration" => duration_ms = value.trim().parse().ok()?,
                "energy" => {
                    energy = value.bytes().map(|b| b.saturating_sub(b'0').min(9)).collect();
                }
                "quiet" => {
                    quiet = value.bytes().map(|b| if b == b'1' { 1 } else { 0 }).collect();
                }
                "drops" => drops = parse_events(value),
                "kicks" => kicks = parse_events(value),
                _ => {}
            }
        }
        if energy.len() != quiet.len() || energy.is_empty() {
            return None;
        }
        let map = Self {
            bpm,
            phase_ms,
            slot_ms,
            duration_ms,
            energy,
            quiet,
            drops,
            kicks,
        };
        map.is_valid().then_some(map)
    }
}

/// Stable file stem for a track id (Spotify URI or local path).
pub fn track_key(uri: &str) -> String {
    let raw = uri.strip_prefix("spotify:track:").unwrap_or(uri);
    let clean: String = raw
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '-' || c == '_' { c } else { '_' })
        .collect();
    let mut hash: u32 = 2166136261;
    for b in raw.bytes() {
        hash ^= b as u32;
        hash = hash.wrapping_mul(16777619);
    }
    let head: String = clean.chars().take(64).collect();
    format!("{head}_{hash:08x}")
}

/// Map file path next to the audio cache folder: `<data>/timing/<key>.map`.
pub fn timing_path(cache_dir: &std::path::Path, uri: &str) -> std::path::PathBuf {
    let base = cache_dir.parent().unwrap_or(cache_dir);
    base.join("timing").join(format!("{}.map", track_key(uri)))
}

/// Loads a saved map. A damaged file is ignored and replaced on the next scan.
pub fn load_map(cache_dir: &std::path::Path, uri: &str) -> Option<TimingMap> {
    let text = std::fs::read_to_string(timing_path(cache_dir, uri)).ok()?;
    TimingMap::decode(&text)
}

/// Saves a map atomically so a crash can never leave half a file.
pub fn save_map(cache_dir: &std::path::Path, uri: &str, map: &TimingMap) -> bool {
    let path = timing_path(cache_dir, uri);
    let Some(parent) = path.parent() else {
        return false;
    };
    if std::fs::create_dir_all(parent).is_err() {
        return false;
    }
    let tmp = path.with_extension(format!("map-{}.tmp", std::process::id()));
    if std::fs::write(&tmp, map.encode()).is_err() {
        let _ = std::fs::remove_file(&tmp);
        return false;
    }
    if std::fs::rename(&tmp, &path).is_err() {
        let _ = std::fs::remove_file(&tmp);
        return false;
    }
    true
}

fn parse_events(text: &str) -> Vec<(u32, u8)> {
    text.split(',')
        .filter(|s| !s.is_empty())
        .filter_map(|item| {
            let (t, s) = item.split_once(':')?;
            Some((t.parse().ok()?, s.parse().ok()?))
        })
        .collect()
}

fn percentile(sorted: &[f32], p: f32) -> f32 {
    if sorted.is_empty() {
        return 0.0;
    }
    let idx = ((sorted.len() - 1) as f32 * p.clamp(0.0, 1.0)).round() as usize;
    sorted[idx.min(sorted.len() - 1)]
}

/// Streaming whole-track scanner. Feeds decoded PCM packets and keeps only the
/// 5 ms envelope arrays (a few hundred KB), never the full PCM track.
pub struct TimingScanner {
    sample_rate: u32,
    channels: usize,
    bucket_frames: usize,
    bucket_ms: f32,
    alpha_low: f32,
    alpha_mid: f32,
    lp_low: f32,
    lp_mid: f32,
    acc: f32,
    low_acc: f32,
    count: usize,
    frames: u64,
    env: Vec<f32>,
    low_env: Vec<f32>,
}

impl TimingScanner {
    pub fn new(sample_rate: u32, channels: usize) -> Self {
        let sample_rate = sample_rate.max(1);
        let channels = channels.max(1);
        let bucket_frames = ((sample_rate as f32 / RATE).round() as usize).max(1);
        Self {
            sample_rate,
            channels,
            bucket_frames,
            bucket_ms: 1000.0 * bucket_frames as f32 / sample_rate as f32,
            alpha_low: 1.0 - (-std::f32::consts::TAU * 120.0 / sample_rate as f32).exp(),
            alpha_mid: 1.0 - (-std::f32::consts::TAU * 2000.0 / sample_rate as f32).exp(),
            lp_low: 0.0,
            lp_mid: 0.0,
            acc: 0.0,
            low_acc: 0.0,
            count: 0,
            frames: 0,
            env: Vec::with_capacity(12_000),
            low_env: Vec::with_capacity(12_000),
        }
    }

    /// Feeds one decoded packet (interleaved f32 PCM).
    pub fn push(&mut self, samples: &[f32]) {
        if samples.is_empty() {
            return;
        }
        let ch = self.channels;
        macro_rules! frame_sample {
            ($mono:expr) => {{
                let mono: f32 = $mono;
                self.acc += mono * mono;
                self.lp_low += (mono - self.lp_low) * self.alpha_low;
                self.lp_mid += (mono - self.lp_mid) * self.alpha_mid;
                let low = self.lp_low;
                self.low_acc += low * low;
                self.count += 1;
                self.frames += 1;
                if self.count >= self.bucket_frames {
                    let inv = 1.0 / self.count as f32;
                    self.env.push((self.acc * inv).sqrt());
                    self.low_env.push((self.low_acc * inv).sqrt());
                    self.acc = 0.0;
                    self.low_acc = 0.0;
                    self.count = 0;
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

    pub fn finish(self) -> Option<TimingMap> {
        build_map(&self.env, &self.low_env, self.frames, self.sample_rate, self.bucket_ms)
    }
}

fn build_map(env: &[f32], low_env: &[f32], frames: u64, sample_rate: u32, bucket_ms: f32) -> Option<TimingMap> {
    let n = env.len();
    if n < 100 || sample_rate == 0 || frames < 64 {
        return None;
    }
    let mean_energy = env.iter().sum::<f32>() / n as f32;
    if mean_energy < 1e-5 {
        return None;
    }
    let duration_ms = (frames as f64 * 1000.0 / sample_rate as f64).round() as u64;

    // Positive energy flux: beat onsets.
    let inv_mean = 1.0 / mean_energy.max(1e-6);
    let mut onset = vec![0f32; n];
    for i in 1..n {
        let d = (env[i] - env[i - 1]) * inv_mean;
        onset[i] = d.max(0.0);
    }
    let onset_mean = onset.iter().sum::<f32>() / n as f32;
    let mut onset_zero = vec![0f32; n];
    let mut active_zero: Vec<usize> = Vec::with_capacity(n);
    for i in 0..n {
        let v = onset[i] - onset_mean;
        onset_zero[i] = v;
        if v > 0.0 {
            active_zero.push(i);
        }
    }

    // Autocorrelation over the whole track, then a fractional refinement.
    let mut best_score = 0f32;
    let mut best_bpm = 0usize;
    let mut scores = vec![0f32; 601];
    let max_bpm = MAX_BPM as usize;
    let mut prior_cache = [0f32; 601];
    for bpm in MIN_BPM as usize..=max_bpm {
        let lag = 60_000.0 / (bpm as f32 * bucket_ms);
        let start = lag.ceil() as usize;
        if start + 8 >= n {
            continue;
        }
        let first = active_zero.partition_point(|&i| i < start);
        let count = active_zero.len() - first;
        if count == 0 {
            continue;
        }
        let mut max_score = 0f32;
        for &i in &active_zero[first..] {
            let at = i as f32 - lag;
            let j = at.floor() as usize;
            let here = onset_zero[i];
            let prev = onset_zero[j];
            let next = onset_zero.get(j + 1).copied().unwrap_or(prev);
            if prev > 0.0 || next > 0.0 {
                max_score += here * prev.max(next);
            }
        }
        let prior = (-0.5 * (bpm as f32 / 112.0).ln().powi(2) / 0.42f32.powi(2)).exp();
        prior_cache[bpm] = 0.90 + 0.10 * prior;
        let score = max_score / count as f32 * prior_cache[bpm];
        scores[bpm] = score;
        if score > best_score {
            best_score = score;
            best_bpm = bpm;
        }
    }
    if best_bpm == 0 || best_score <= 1e-8 {
        return None;
    }
    let threshold = best_score * 0.68;
    let mut chosen = best_bpm;
    for bpm in (MIN_BPM as usize..=max_bpm).rev() {
        if scores[bpm] >= threshold {
            chosen = bpm;
            break;
        }
    }

    let linear_score = |bpm: f32| -> f32 {
        let lag = 60_000.0 / (bpm * bucket_ms);
        let start = lag.ceil() as usize;
        if start + 8 >= n {
            return 0.0;
        }
        let first = active_zero.partition_point(|&i| i < start);
        let count = active_zero.len() - first;
        if count == 0 {
            return 0.0;
        }
        let mut score = 0f32;
        for &i in &active_zero[first..] {
            let at = i as f32 - lag;
            let j = at.floor() as usize;
            let frac = at - j as f32;
            let here = onset_zero[i];
            let prev = onset_zero[j];
            let next = onset_zero.get(j + 1).copied().unwrap_or(prev);
            if prev > 0.0 || next > 0.0 {
                score += here * (prev + (next - prev) * frac);
            }
        }
        score / count as f32
    };

    // Fractional tempo around the integer pick. 0.05 BPM steps keep the grid
    // locked for hours without a slow phase wobble.
    let mut bpm = chosen as f32;
    let mut refined_score = f32::NEG_INFINITY;
    for step in -20i32..=20i32 {
        let candidate = chosen as f32 + step as f32 * 0.05;
        if candidate < MIN_BPM || candidate > MAX_BPM {
            continue;
        }
        let s = linear_score(candidate);
        if s > refined_score {
            refined_score = s;
            bpm = candidate;
        }
    }
    // Second pass in 0.01 BPM steps around the best 0.05 point.
    let center = bpm;
    for step in -5i32..=5i32 {
        let candidate = center + step as f32 * 0.01;
        if candidate < MIN_BPM || candidate > MAX_BPM {
            continue;
        }
        let s = linear_score(candidate);
        if s > refined_score {
            refined_score = s;
            bpm = candidate;
        }
    }
    if !bpm.is_finite() || bpm < MIN_BPM || bpm > MAX_BPM {
        return None;
    }
    let beat_ms = 60_000.0 / bpm as f64;

    // Beat phase: correlate the onset envelope with the beat frequency.
    let mut re = 0f32;
    let mut im = 0f32;
    for (i, &o) in onset.iter().enumerate() {
        if o <= 0.0 {
            continue;
        }
        let t = i as f32 * bucket_ms;
        let ang = std::f32::consts::TAU * t / beat_ms as f32;
        re += o * ang.cos();
        im += o * ang.sin();
    }
    let phase_raw = if re * re + im * im > 1e-12 {
        im.atan2(re) / std::f32::consts::TAU * beat_ms as f32
    } else {
        0.0
    };
    let phase_ms = ((phase_raw % beat_ms as f32) + beat_ms as f32) % beat_ms as f32;

    // Per-beat grid starting at the phase.
    let slots = (((duration_ms as f64 - phase_ms as f64).max(0.0)) / beat_ms).ceil() as usize;
    let slots = slots.clamp(1, 24000);
    let mut raw_energy = vec![0f32; slots];
    let mut raw_level = vec![0f32; slots];
    let mut slot_onset = vec![0f32; slots];
    for k in 0..slots {
        let start_ms = phase_ms as f64 + k as f64 * beat_ms;
        let end_ms = start_ms + beat_ms;
        let start_b = ((start_ms / bucket_ms as f64).floor() as usize).min(n.saturating_sub(1));
        let end_b = ((end_ms / bucket_ms as f64).ceil() as usize).clamp(start_b + 1, n);
        let mut sum_low = 0f32;
        let mut sum_env = 0f32;
        let mut max_onset = 0f32;
        let mut cnt = 0usize;
        for b in start_b..end_b {
            sum_low += low_env[b];
            sum_env += env[b];
            max_onset = max_onset.max(onset[b]);
            cnt += 1;
        }
        let cnt_f = cnt.max(1) as f32;
        raw_energy[k] = sum_low / cnt_f;
        raw_level[k] = sum_env / cnt_f;
        slot_onset[k] = max_onset;
    }
    let mut sorted_low = raw_energy.clone();
    sorted_low.sort_by(|a, b| a.total_cmp(b));
    let p90_low = percentile(&sorted_low, 0.90).max(1e-6);
    let mut sorted_onset = slot_onset.clone();
    sorted_onset.sort_by(|a, b| a.total_cmp(b));
    let p90_onset = percentile(&sorted_onset, 0.90).max(1e-6);
    let mut energy = vec![0u8; slots];
    for k in 0..slots {
        let bass = (raw_energy[k] / p90_low).clamp(0.0, 1.0);
        let onset_n = (slot_onset[k] / p90_onset).clamp(0.0, 1.0);
        let v = (0.68 * bass + 0.32 * onset_n).clamp(0.0, 1.0);
        energy[k] = (v * 9.0).round().clamp(0.0, 9.0) as u8;
    }
    let mut sorted_level = raw_level.clone();
    sorted_level.sort_by(|a, b| a.total_cmp(b));
    let median_level = percentile(&sorted_level, 0.50).max(1e-6);
    let mut quiet = vec![0u8; slots];
    for k in 0..slots {
        if raw_level[k] < median_level * 0.30 && energy[k] <= 2 {
            quiet[k] = 1;
        }
    }
    // Quiet runs shorter than two beats are noise, not rest.
    for k in 0..slots {
        if quiet[k] == 1 {
            let prev = k > 0 && quiet[k - 1] == 1;
            let next = k + 1 < slots && quiet[k + 1] == 1;
            if !prev && !next {
                quiet[k] = 0;
            }
        }
    }

    // Strong kicks: local peaks of low-band positive flux.
    let low_mean = low_env.iter().sum::<f32>() / n as f32;
    let mut low_var = 0f32;
    for &v in low_env {
        low_var += (v - low_mean) * (v - low_mean);
    }
    let low_std = (low_var / n as f32).sqrt().max(1e-6);
    let kick_floor = low_mean + 0.65 * low_std;
    let mut kicks: Vec<(u32, f32)> = Vec::new();
    for i in 2..n.saturating_sub(1) {
        let flux = (low_env[i] - low_env[i - 1]).max(0.0);
        let peak = low_env[i] >= low_env[i - 1]
            && low_env[i] >= low_env[i + 1]
            && low_env[i] > kick_floor
            && flux > low_std * 0.30;
        if peak {
            let t = ((i as f32 * bucket_ms).round() as u32).min(duration_ms as u32);
            let strength = ((low_env[i] / (low_mean * 3.0)).clamp(0.0, 1.0) * 9.0).round().clamp(1.0, 9.0) as u8;
            kicks.push((t, strength as f32));
        }
    }
    kicks.sort_by(|a, b| b.1.total_cmp(&a.1));
    kicks.truncate(MAX_KICKS);
    kicks.sort_by_key(|e| e.0);
    let kick_events: Vec<(u32, u8)> = kicks.into_iter().map(|(t, s)| (t, s as u8)).collect();

    // Drops: burst after a low patch, or a sharp sustained rise.
    let mut drops: Vec<(u32, u8)> = Vec::new();
    let peak_energy = energy.iter().copied().max().unwrap_or(0).max(1) as f32;
    for k in 0..slots {
        let cur = energy[k] as f32 / peak_energy;
        if cur < 0.72 {
            continue;
        }
        let prev_start = k.saturating_sub(4);
        let prev_avg = if k > 0 {
            let sum: u32 = energy[prev_start..k].iter().map(|&v| v as u32).sum();
            sum as f32 / (k - prev_start) as f32 / peak_energy
        } else {
            0.0
        };
        let prev_quiet = k >= 2 && (0..=2.min(k)).any(|d| quiet[k - d] == 1);
        let is_drop = (prev_avg < 0.35 && cur > 0.78) || (prev_quiet && cur > 0.70);
        if is_drop {
            let t = (phase_ms as f64 + k as f64 * beat_ms).round().clamp(0.0, duration_ms as f64) as u32;
            if drops.last().is_none_or(|&(last, _)| t.saturating_sub(last) > 1200) {
                let strength = (cur * 9.0).round().clamp(4.0, 9.0) as u8;
                drops.push((t, strength));
            }
        }
    }
    drops.truncate(MAX_DROPS);

    let map = TimingMap {
        bpm: (bpm * 100.0).round() / 100.0,
        phase_ms,
        slot_ms: beat_ms as f32,
        duration_ms,
        energy,
        quiet,
        drops,
        kicks: kick_events,
    };
    map.is_valid().then_some(map)
}

/// Scans interleaved PCM from the start to the end of the track. Returns `None`
/// for silence or audio without a usable beat.
pub fn analyze(samples: &[f32], sample_rate: u32, channels: usize) -> Option<TimingMap> {
    if sample_rate == 0 || samples.len() < channels.max(1) * 64 {
        return None;
    }
    let mut scanner = TimingScanner::new(sample_rate, channels);
    scanner.push(samples);
    scanner.finish()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn clicks(bpm: f32, seconds: f32, rate: u32) -> Vec<f32> {
        let total = (rate as f32 * seconds) as usize;
        let mut out = vec![0f32; total];
        let beat = rate as f32 * 60.0 / bpm;
        let mut start = rate as f32 * 0.25;
        while (start as usize) < total {
            let len = (rate as f32 * 0.035) as usize;
            for i in 0..len {
                let idx = start as usize + i;
                if idx >= total {
                    break;
                }
                let fade = 1.0 - i as f32 / len as f32;
                out[idx] += 0.55 * fade * (std::f32::consts::TAU * 880.0 * i as f32 / rate as f32).sin();
            }
            start += beat;
        }
        out
    }

    fn bass_kicks(bpm: f32, seconds: f32, rate: u32, start_ms: f32, amp: f32) -> Vec<f32> {
        let total = (rate as f32 * seconds) as usize;
        let mut out = vec![0f32; total];
        let beat = rate as f32 * 60.0 / bpm;
        let mut start = rate as f32 * start_ms / 1000.0;
        while (start as usize) < total {
            let len = (rate as f32 * 0.08) as usize;
            for i in 0..len {
                let idx = start as usize + i;
                if idx >= total {
                    break;
                }
                let fade = (1.0 - i as f32 / len as f32).powf(2.0);
                out[idx] += amp * fade * (std::f32::consts::TAU * 60.0 * i as f32 / rate as f32).sin();
            }
            start += beat;
        }
        out
    }

    #[test]
    fn maps_click_track_tempo_phase_and_slots() {
        for bpm in [60f32, 128.5, 180.0, 600.0] {
            let rate = 8000u32;
            let samples = clicks(bpm, 12.0, rate);
            let map = analyze(&samples, rate, 1).expect("map");
            assert!((map.bpm - bpm).abs() <= 1.0, "bpm={} got={}", bpm, map.bpm);
            let beat = 60_000.0 / bpm;
            let expected = 250.0 % beat;
            let raw = (map.phase_ms - expected).abs();
            let diff = raw.min(beat - raw);
            assert!(diff <= 25.0, "bpm={bpm} phase={} expected={expected}", map.phase_ms);
            assert!(map.energy.len() == map.quiet.len() && !map.energy.is_empty());
        }
    }

    #[test]
    fn fast_breakcore_map_stays_true_tempo() {
        let rate = 8000u32;
        let mut samples = Vec::new();
        samples.extend(bass_kicks(600.0, 10.0, rate, 200.0, 0.7));
        let map = analyze(&samples, rate, 1).expect("map");
        assert!((map.bpm - 600.0).abs() <= 3.0, "bpm={}", map.bpm);
        assert!(!map.kicks.is_empty(), "strong kicks should be found");
    }

    #[test]
    fn finds_quiet_parts_and_drops() {
        let rate = 8000u32;
        let mut samples = vec![0f32; rate as usize * 3];
        samples.extend(bass_kicks(120.0, 8.0, rate, 0.0, 0.9));
        let map = analyze(&samples, rate, 1).expect("map");
        assert!((map.bpm - 120.0).abs() <= 2.0, "bpm={}", map.bpm);
        assert!(map.quiet.iter().any(|&q| q == 1), "quiet section missing");
        assert!(!map.drops.is_empty(), "drop missing");
        assert!(!map.kicks.is_empty(), "kicks missing");
    }

    #[test]
    fn map_text_round_trips_and_stays_small() {
        let rate = 8000u32;
        let samples = clicks(120.0, 20.0, rate);
        let map = analyze(&samples, rate, 1).expect("map");
        let text = map.encode();
        let back = TimingMap::decode(&text).expect("decode");
        assert!((map.bpm - back.bpm).abs() < 0.001, "bpm {} vs {}", map.bpm, back.bpm);
        assert!((map.phase_ms - back.phase_ms).abs() < 0.001, "phase {} vs {}", map.phase_ms, back.phase_ms);
        assert_eq!(map.energy, back.energy);
        assert_eq!(map.quiet, back.quiet);
        assert_eq!(map.drops, back.drops);
        assert_eq!(map.kicks, back.kicks);
        assert!(text.len() < 8_000, "map text is {} bytes", text.len());
    }

    #[test]
    fn silence_has_no_map() {
        let samples = vec![0f32; 8000 * 10];
        assert!(analyze(&samples, 8000, 1).is_none());
    }

    #[test]
    fn stereo_scan_matches_mono_scan() {
        let rate = 8000u32;
        let mono = analyze(&clicks(180.0, 12.0, rate), rate, 1).expect("mono map");
        let mono_samples = clicks(180.0, 12.0, rate);
        let stereo: Vec<f32> = mono_samples.iter().flat_map(|&s| [s, s]).collect();
        let mut scanner = TimingScanner::new(rate, 2);
        scanner.push(&stereo);
        let stereo = scanner.finish().expect("stereo map");
        assert_eq!(stereo.bpm.to_bits(), mono.bpm.to_bits());
        assert_eq!(stereo.phase_ms.to_bits(), mono.phase_ms.to_bits());
        assert_eq!(stereo.energy, mono.energy);
        assert_eq!(stereo.quiet, mono.quiet);
        assert_eq!(stereo.drops, mono.drops);
        assert_eq!(stereo.kicks, mono.kicks);
    }
}
