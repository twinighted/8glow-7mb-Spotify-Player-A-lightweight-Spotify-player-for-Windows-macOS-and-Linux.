//! Rustify Mobile core.
//!
//! Everything that touches Spotify, tokens, playback, lyrics, settings, crash
//! logs and the watchdog lives here. The Kotlin shell only renders the UI and
//! calls these functions through JNI. All network traffic uses HTTPS with
//! certificate checking (rustls + webpki roots). The on-device playback engine
//! (device login, PlayPlay audio, decode and audio sink) is ported from the
//! user's Rustify fork and lives in `engine.rs` and `vendor/`.
#![cfg_attr(not(feature = "engine"), allow(unused_variables))]

use jni::objects::{JClass, JObject, JString};
use jni::sys::{jboolean, jfloat, jint, jlong, jstring};
use jni::JNIEnv;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::fs;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::{Path, PathBuf};
use std::sync::{Condvar, Mutex, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

#[cfg(feature = "engine")]
mod engine;

#[cfg(feature = "engine")]
mod data;

mod data_format;

const VERSION: &str = "0.2.9.6";
const API_BASE: &str = "https://api.spotify.com/v1";
const LYRICS_URL: &str = "https://lrclib.net/api/get";
const LYRICS_SEARCH_URL: &str = "https://lrclib.net/api/search";
const LYRICS_OVH_BASE: &str = "https://api.lyrics.ovh/v1";
const TRANSLATE_URL: &str = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=en&dt=t";
const CRASH_LIMIT: usize = 64 * 1024;
const WATCHDOG_STALL_MS: u64 = 12_000;

/// Scopes requested in the browser pairing flow. They cover on-device playback
/// plus every Spotify Web API endpoint the signed-in screens read or write.
pub(crate) const LOGIN_SCOPES: &str = "streaming playlist-read-private playlist-modify-private playlist-modify-public ugc-image-upload user-read-private user-read-email user-library-read user-follow-read user-follow-modify user-read-playback-state user-modify-playback-state app-remote-control user-read-currently-playing user-read-recently-played user-top-read user-library-modify playlist-read-collaborative";

/// Scopes the real Home, Search, Library and player need to work.
/// Only scopes that an actual endpoint or the player uses are listed here, so a
/// grant line that drops an unused permission does not block sign in.
pub(crate) const REQUIRED_SCOPES: &[&str] = &[
    "streaming",
    "user-library-read",
    "user-library-modify",
    "user-follow-read",
    "user-read-recently-played",
    "user-top-read",
    "playlist-read-private",
    "playlist-read-collaborative",
];

/// Returns the required scopes Spotify did not grant. A token response without
/// a `scope` field is treated as granting everything that was requested.
#[cfg_attr(not(any(test, feature = "engine")), allow(dead_code))]
pub(crate) fn missing_scopes(granted: Option<&str>) -> Vec<String> {
    let Some(granted) = granted else { return Vec::new() };
    let granted: Vec<&str> = granted.split_whitespace().collect();
    REQUIRED_SCOPES
        .iter()
        .filter(|scope| !granted.contains(scope))
        .map(|scope| scope.to_string())
        .collect()
}

/// Default wait when Spotify gives no real wait time. It still expires by time.
pub(crate) const DEFAULT_RATE_WAIT_SECS: u64 = 30;

fn parse_wait_after(rest: &str) -> Option<u64> {
    let mut s = rest.trim_start_matches(|c: char| c == ' ' || c == '=' || c == ':' || c == '"' || c == '\'');
    s = s.trim_start();
    let digits: String = s.chars().take_while(|c| c.is_ascii_digit()).collect();
    let n = digits.parse::<u64>().ok()?;
    let after = s[digits.len()..].trim_start();
    let lower_after = after.to_ascii_lowercase();
    if lower_after.starts_with('m') && !lower_after.starts_with("ms") {
        // "1m", "1 min", "1 minute 30 seconds"
        let mut total = n.saturating_mul(60);
        let tail = lower_after[1..].trim_start_matches(|c: char| c.is_ascii_alphabetic() || c == ' ');
        let extra: String = tail.chars().take_while(|c| c.is_ascii_digit()).collect();
        if let Ok(secs) = extra.parse::<u64>() {
            total = total.saturating_add(secs);
        }
        Some(total)
    } else {
        Some(n)
    }
}

/// Reads the wait in seconds from a Spotify rate-limit message or HTTP header,
/// for example `PlayPlay license rate-limited; retry in 37s`, `Retry-After: 42`,
/// `"retry_after": 30` or `retry in 1m 30s`.
pub(crate) fn retry_after_secs(text: &str) -> Option<u64> {
    let lower = text.to_ascii_lowercase();
    for marker in [
        "retry-after:",
        "retry-after",
        "retry_after",
        "retry in ",
        "try again in ",
        "retry after ",
        "wait ",
        "wait:",
    ] {
        for (pos, _) in lower.match_indices(marker) {
            let rest = &lower[pos + marker.len()..];
            if let Some(secs) = parse_wait_after(rest) {
                if secs > 0 {
                    return Some(secs);
                }
            }
        }
    }
    // A bare numeric Retry-After body ("42" or "42\nretry-after: ...").
    let trimmed = lower.trim();
    let digits: String = trimmed.chars().take_while(|c| c.is_ascii_digit()).collect();
    if !digits.is_empty() && digits.len() == trimmed.chars().take_while(|c| c.is_ascii_digit()).count() {
        if let Ok(secs) = digits.parse::<u64>() {
            if secs > 0 {
                return Some(secs);
            }
        }
    }
    None
}

fn format_wait(secs: u64) -> String {
    let secs = secs.max(1);
    if secs >= 60 {
        let mins = secs / 60;
        let rem = secs % 60;
        if rem == 0 {
            format!("{mins} min")
        } else {
            format!("{mins} min {rem} s")
        }
    } else {
        format!("{secs} seconds")
    }
}

/// Short, clear message for a Spotify rate limit. Shows the real wait.
pub(crate) fn rate_limit_message(secs: Option<u64>) -> String {
    let wait = secs.filter(|s| *s > 0).unwrap_or(DEFAULT_RATE_WAIT_SECS);
    format!("Spotify is busy. Wait {} and try again.", format_wait(wait))
}

/// Wait in seconds for a playback error that is a rate limit, else None.
#[cfg_attr(not(feature = "engine"), allow(dead_code))]
pub(crate) fn playback_retry_secs(raw: &str) -> Option<u64> {
    let lower = raw.to_ascii_lowercase();
    if lower.contains("429") || lower.contains("rate-limit") || lower.contains("rate limit") {
        Some(retry_after_secs(raw).unwrap_or(DEFAULT_RATE_WAIT_SECS))
    } else {
        None
    }
}

/// Turns a raw native player error into a short message so the phone can show
/// a clear notice with a retry.
#[cfg_attr(not(any(test, feature = "engine")), allow(dead_code))]
pub(crate) fn playback_error_info(raw: &str) -> String {
    let lower = raw.to_ascii_lowercase();
    if lower.contains("429") || lower.contains("rate-limit") || lower.contains("rate limit") {
        let wait = retry_after_secs(raw).unwrap_or(DEFAULT_RATE_WAIT_SECS);
        return format!("Spotify is busy. Wait {}, then tap Retry.", format_wait(wait));
    }
    if lower.contains("403") || lower.contains("restriction") || lower.contains("cannot be played") {
        return "Spotify won't play this track on your account. Try another song.".into();
    }
    if lower.contains("http error")
        || lower.contains("network")
        || lower.contains("timed out")
        || lower.contains("timeout")
        || lower.contains("dns")
        || lower.contains("connect")
    {
        return "Couldn't reach Spotify. Check your connection and tap Retry.".into();
    }
    if lower.contains("audio output") {
        return "Audio output failed. Check the volume and tap Retry.".into();
    }
    if lower.contains("decode") {
        return "This song's audio could not be decoded. Tap Retry or pick another song.".into();
    }
    "Playback failed. Tap Retry.".into()
}

fn api_cooldown() -> &'static Mutex<Option<std::time::Instant>> {
    static UNTIL: OnceLock<Mutex<Option<std::time::Instant>>> = OnceLock::new();
    UNTIL.get_or_init(|| Mutex::new(None))
}

/// Seconds left in the Web API backoff after Spotify answered HTTP 429.
fn api_cooldown_remaining_secs() -> u64 {
    let Ok(guard) = api_cooldown().lock() else { return 0 };
    let Some(until) = *guard else { return 0 };
    let now = std::time::Instant::now();
    if until <= now {
        return 0;
    }
    let ms = (until - now).as_millis() as u64;
    ((ms + 999) / 1000).max(1)
}

fn set_api_cooldown(secs: u64) {
    if let Ok(mut guard) = api_cooldown().lock() {
        *guard = Some(std::time::Instant::now() + Duration::from_secs(secs.clamp(1, 300)));
    }
}

/// Drops any Web API backoff. A new or cleared session must not inherit an old wait.
#[cfg_attr(not(any(test, feature = "engine")), allow(dead_code))]
pub(crate) fn clear_api_cooldown() {
    if let Ok(mut guard) = api_cooldown().lock() {
        *guard = None;
    }
}

// ---------------------------------------------------------------------------
// Settings
// ---------------------------------------------------------------------------

/// Public Discord app id shown as the default in the connection card.
pub const DISCORD_DEFAULT_APP_ID: &str = "1588358877445882008";

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(default)]
pub struct Settings {
    pub amoled_idle: bool,
    /// Glass and animated-overlay transparency (0 clear .. 0.8 solid).
    pub glass_opacity: f32,
    pub auto_advance: bool,
    pub transparent_glass: bool,
    pub translate_lyrics: bool,
    pub bpm_pulse: bool,
    /// Button and screen animation master switch.
    pub animations: bool,
    pub anim_play: bool,
    pub anim_skip: bool,
    pub anim_press: bool,
    pub anim_ripple: bool,
    pub anim_transitions: bool,
    pub anim_wash: bool,
    /// Animation speed, 0.5x to 2x.
    pub anim_speed: f32,
    /// Streaming cache limit in MB (downloads are kept separately).
    pub cache_limit_mb: u32,
    /// "song" follows the artwork palette; "custom" uses one fixed colour.
    pub pulse_mode: String,
    /// Custom accent colour in #RRGGBB form.
    pub custom_color: String,
    /// Brightness of button and card outlines (0..1).
    pub outline_opacity: f32,
    /// Stronger light and outlines behind every glass control.
    pub stronger_outlines: bool,
    /// Re-read the beat and equaliser during the song so the pulse fits slow and fast songs.
    pub accurate_pulses: bool,
    /// Beat filler: adds lighter filled beats to haptics and a continuous pulse. Off by default.
    pub beat_filler: bool,
    /// Dark veil over the full-player cover backdrop and page colour wash (0..1, 0.5 is the default look).
    pub backdrop_dim: f32,
    /// Hidden glass circle behind the selected bottom tab (off keeps the glass bubble).
    pub tab_bubble_transparent: bool,
    /// Restore the last song, queue and position when the app opens.
    pub resume_last: bool,
    /// Double tap the left or right side of the player cover to seek.
    pub double_tap_seek: bool,
    /// Seconds jumped by one double tap (5, 10, 15 or 30).
    pub double_tap_seek_seconds: u32,
    /// Text size for Settings and list text: small, normal or large.
    pub text_size: String,
    /// Ask the Discord Social SDK transport to share the playing song.
    pub discord_presence: bool,
    /// Top line text template for the Discord card; supports {song}, {artist}, {album}.
    pub discord_line_template: String,
    /// Order of song and artist on the Discord card: "song_first" or "artist_first".
    pub discord_order: String,
    /// Words placed between song and artist on the Discord card (default "by").
    pub discord_join_words: String,
    /// Add the album as the second line on the Discord card.
    pub discord_show_album: bool,
    /// Show elapsed/remaining progress timestamps while a song plays.
    pub discord_show_progress: bool,
    /// Use the real song cover as the large Rich Presence image.
    pub discord_cover_art: bool,
    /// Text shown on the Discord card while paused or stopped (empty clears it).
    pub discord_idle_text: String,
    /// Beat pulse on the current lyric line.
    pub pulse_lyrics: bool,
    /// Beat pulse on all text labels.
    pub pulse_all_text: bool,
    /// Beat pulse on the song thumbnail outline.
    pub pulse_thumbnail: bool,
    /// Soft linear pulse: straight-line rise and fall per beat (on by default).
    pub pulse_linear: bool,
    /// Soft haptic tick in time with the beat (on by default).
    pub pulse_haptic: bool,
    /// Haptic strength from light (0.0) to strong (1.0).
    pub haptic_strength: f32,
    /// Short haptic feedback on taps, toggles, chips, dock tabs and controls.
    pub haptic_everywhere: bool,
    /// Glass VFX level: off, normal or insane.
    pub glass_vfx_mode: String,
    /// Moving song-colour glow around the dock, mini player and dock icons (off by default).
    pub dock_glow: bool,
    /// Moving glow speed from slow (0.0) to fast (1.0), default 0.25.
    pub dock_glow_speed: f32,
    /// Moving glow opacity (0.0 to 1.0), default 0.5.
    pub dock_glow_opacity: f32,
    /// Bass-driven art rim and glow.
    pub vfx_bass_rim: bool,
    /// Beat-bouncing dock icons.
    pub vfx_dock_bounce: bool,
    /// Soft play/pause fade.
    pub vfx_play_fade: bool,
    /// Cover-colour drift across the player backdrop.
    pub vfx_color_drift: bool,
    /// BitChord-style full player layout (off by default).
    pub bitchord_player: bool,
    /// Optional glass circle behind the BitChord transport controls.
    pub bitchord_glass_circle: bool,
    /// Soft blur across the bottom of the BitChord player.
    pub bitchord_bottom_blur: bool,
    /// Animated background blending the thumbnail in Insane mode.
    pub insane_background: bool,
    /// Centre the current lyric line in the lyrics panel.
    pub lyrics_centered: bool,
    /// Double tap the mini pill to skip to the next song (off by default).
    pub double_tap_mini_skip: bool,
    /// Pause when headphones unplug and resume when they plug back in.
    pub pause_on_unplug: bool,
    /// Hide the words under the tab bar icons.
    pub hide_tab_labels: bool,
    /// Weather and falling effects master shader switch (off by default).
    pub weather_shader: bool,
    /// Weather effect: off, sakura, rain, stars, wind, snow or fireflies.
    pub weather_type: String,
    /// Draw the swaying sakura tree in the sakura effect.
    pub weather_sakura_tree: bool,
    /// Weather falls from the top or from the side.
    pub weather_direction: String,
    /// Weather speed multiplier.
    pub weather_speed: f32,
    /// Weather transparency / alpha.
    pub weather_opacity: f32,
    /// Weather density.
    pub weather_intensity: f32,
    /// Let rain, snow, petals and leaves rest on glass buttons and the tab bar.
    pub weather_pile: bool,
    /// Let sakura petals pick up the playing song's cover-art colour.
    pub weather_song_petals: bool,
    /// Rain design: classic (default) or sticky drops that ride glass buttons.
    pub rain_style: String,
    /// Per-effect switches for layers drawn over the player.
    pub fx_rain: bool,
    pub fx_moon: bool,
    pub fx_sun: bool,
    pub fx_bubbles: bool,
    pub fx_snow: bool,
    pub fx_lightning: bool,
    pub fx_fog: bool,
    pub fx_wet_glass: bool,
    /// Home header visualizer and its colour choice.
    pub home_visualizer: bool,
    pub home_visualizer_mode: String,
    pub home_visualizer_color: String,
    /// Blur only the strip behind the glass tab bar (off by default).
    pub tab_strip_blur: bool,
    /// Strip blur strength behind the tab bar (0..1, default 0.30).
    pub tab_blur_strength: f32,
    /// Start page: home, search, library or settings.
    pub start_page: String,
    /// Launcher icon: default or glass.
    pub launcher_icon: String,
    /// Match quiet songs to Spotify's track loudness.
    pub volume_normalise: bool,
    /// Show only downloaded songs.
    pub offline_mode: bool,
    /// Discord Application ID (17-20 digits). Public value, used as the OAuth
    /// client_id. The default is the public Rustify Discord app id.
    pub discord_app_id: String,
    /// Bottom bar tabs (Settings is always shown).
    pub tab_home: bool,
    pub tab_search: bool,
    pub tab_library: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            amoled_idle: true,
            glass_opacity: 0.22,
            auto_advance: true,
            transparent_glass: false,
            translate_lyrics: true,
            bpm_pulse: true,
            animations: true,
            anim_play: true,
            anim_skip: true,
            anim_press: true,
            anim_ripple: true,
            anim_transitions: true,
            anim_wash: true,
            anim_speed: 1.0,
            cache_limit_mb: 512,
            pulse_mode: "song".into(),
            custom_color: "#FF5FA2".into(),
            outline_opacity: 0.55,
            stronger_outlines: false,
            accurate_pulses: true,
            beat_filler: false,
            backdrop_dim: 0.5,
            tab_bubble_transparent: false,
            resume_last: false,
            double_tap_seek: false,
            double_tap_seek_seconds: 10,
            text_size: "normal".into(),
            discord_presence: false,
            discord_line_template: "Listening to {song}".into(),
            discord_order: "song_first".into(),
            discord_join_words: "by".into(),
            discord_show_album: false,
            discord_show_progress: true,
            discord_cover_art: true,
            discord_idle_text: "".into(),
            double_tap_mini_skip: false,
            pause_on_unplug: true,
            pulse_lyrics: true,
            pulse_all_text: false,
            pulse_thumbnail: true,
            pulse_linear: true,
            pulse_haptic: true,
            haptic_strength: 0.9,
            haptic_everywhere: false,
            glass_vfx_mode: "normal".into(),
            dock_glow: false,
            dock_glow_speed: 0.25,
            dock_glow_opacity: 0.5,
            vfx_bass_rim: true,
            vfx_dock_bounce: true,
            vfx_play_fade: true,
            vfx_color_drift: true,
            bitchord_player: false,
            bitchord_glass_circle: false,
            bitchord_bottom_blur: true,
            insane_background: true,
            lyrics_centered: false,
            hide_tab_labels: false,
            weather_shader: false,
            weather_type: "off".into(),
            weather_sakura_tree: true,
            weather_direction: "top".into(),
            weather_speed: 1.0,
            weather_opacity: 0.85,
            weather_intensity: 0.6,
            weather_pile: true,
            weather_song_petals: true,
            rain_style: "classic".into(),
            fx_rain: true,
            fx_moon: true,
            fx_sun: true,
            fx_bubbles: true,
            fx_snow: true,
            fx_lightning: true,
            fx_fog: true,
            fx_wet_glass: true,
            home_visualizer: true,
            home_visualizer_mode: "song".into(),
            home_visualizer_color: "#1ED760".into(),
            tab_strip_blur: false,
            tab_blur_strength: 0.30,
            start_page: "home".into(),
            launcher_icon: "default".into(),
            volume_normalise: false,
            offline_mode: false,
            discord_app_id: DISCORD_DEFAULT_APP_ID.into(),
            tab_home: true,
            tab_search: true,
            tab_library: true,
        }
    }
}

impl Settings {
    fn sanitize(&mut self) {
        if !self.glass_opacity.is_finite() {
            self.glass_opacity = 0.22;
        }
        self.glass_opacity = self.glass_opacity.clamp(0.0, 0.8);
        if !self.anim_speed.is_finite() {
            self.anim_speed = 1.0;
        }
        self.anim_speed = self.anim_speed.clamp(0.5, 2.0);
        if self.cache_limit_mb == 0 {
            self.cache_limit_mb = 512;
        }
        self.cache_limit_mb = self.cache_limit_mb.clamp(128, 4096);
        if !self.outline_opacity.is_finite() {
            self.outline_opacity = 0.55;
        }
        self.outline_opacity = self.outline_opacity.clamp(0.0, 1.0);
        if !self.backdrop_dim.is_finite() {
            self.backdrop_dim = 0.5;
        }
        self.backdrop_dim = self.backdrop_dim.clamp(0.0, 1.0);
        if !self.tab_blur_strength.is_finite() {
            self.tab_blur_strength = 0.30;
        }
        self.tab_blur_strength = self.tab_blur_strength.clamp(0.0, 1.0);
        if !self.dock_glow_speed.is_finite() {
            self.dock_glow_speed = 0.25;
        }
        self.dock_glow_speed = self.dock_glow_speed.clamp(0.0, 1.0);
        if !self.dock_glow_opacity.is_finite() {
            self.dock_glow_opacity = 0.5;
        }
        self.dock_glow_opacity = self.dock_glow_opacity.clamp(0.0, 1.0);
        if !matches!(self.double_tap_seek_seconds, 5 | 10 | 15 | 30) {
            self.double_tap_seek_seconds = 10;
        }
        self.text_size = match self.text_size.trim().to_ascii_lowercase().as_str() {
            "small" => "small".into(),
            "large" => "large".into(),
            _ => "normal".into(),
        };
        if self.pulse_mode != "song" && self.pulse_mode != "custom" {
            self.pulse_mode = "song".into();
        }
        if !valid_hex_color(&self.custom_color) {
            self.custom_color = "#FF5FA2".into();
        } else {
            self.custom_color = self.custom_color.to_ascii_uppercase();
        }
        self.weather_type = normalize_weather_type(&self.weather_type);
        if self.weather_direction != "top" && self.weather_direction != "side" {
            self.weather_direction = "top".into();
        }
        if !self.weather_speed.is_finite() {
            self.weather_speed = 1.0;
        }
        self.weather_speed = self.weather_speed.clamp(0.25, 2.0);
        if !self.weather_opacity.is_finite() {
            self.weather_opacity = 0.85;
        }
        self.weather_opacity = self.weather_opacity.clamp(0.2, 1.0);
        if !self.weather_intensity.is_finite() {
            self.weather_intensity = 0.6;
        }
        self.weather_intensity = self.weather_intensity.clamp(0.2, 1.0);
        if self.rain_style != "sticky" {
            self.rain_style = "classic".into();
        }
        if self.home_visualizer_mode != "custom" {
            self.home_visualizer_mode = "song".into();
        }
        if !valid_hex_color(&self.home_visualizer_color) {
            self.home_visualizer_color = "#1ED760".into();
        } else {
            self.home_visualizer_color = self.home_visualizer_color.to_ascii_uppercase();
        }
        self.start_page = match self.start_page.trim().to_ascii_lowercase().as_str() {
            "search" => "search".into(),
            "library" => "library".into(),
            "settings" => "settings".into(),
            _ => "home".into(),
        };
        if self.launcher_icon != "glass" {
            self.launcher_icon = "default".into();
        }
        if !self.haptic_strength.is_finite() {
            self.haptic_strength = 0.9;
        }
        self.haptic_strength = self.haptic_strength.clamp(0.0, 1.0);
        self.glass_vfx_mode = match self.glass_vfx_mode.trim().to_ascii_lowercase().as_str() {
            "off" => "off".into(),
            "insane" => "insane".into(),
            _ => "normal".into(),
        };
        // Discord connection values are public; keep valid defaults when a value is malformed.
        let id = self.discord_app_id.trim().to_string();
        self.discord_app_id = if (17..=20).contains(&id.len()) && id.bytes().all(|b| b.is_ascii_digit()) {
            id
        } else {
            DISCORD_DEFAULT_APP_ID.into()
        };
        self.discord_line_template = clean_setting_text(&self.discord_line_template, 120);
        if self.discord_line_template.is_empty() {
            self.discord_line_template = "Listening to {song}".into();
        }
        if self.discord_order != "artist_first" {
            self.discord_order = "song_first".into();
        }
        self.discord_join_words = clean_setting_text(&self.discord_join_words, 16);
        if self.discord_join_words.is_empty() {
            self.discord_join_words = "by".into();
        }
        self.discord_idle_text = clean_setting_text(&self.discord_idle_text, 120);
        // Settings is always shown; at least one of the other three tabs must stay.
        if !self.tab_home && !self.tab_search && !self.tab_library {
            self.tab_library = true;
        }
    }
}

/// Removes control characters and limits a user-written settings string.
fn clean_setting_text(value: &str, max_chars: usize) -> String {
    value.chars().filter(|c| !c.is_control()).take(max_chars).collect::<String>().trim().to_string()
}

/// Several weather effects can run together: accepts "off" or a comma list of
/// sakura, rain, stars, wind, snow, fireflies and bubbles (for example "sakura,rain").
fn normalize_weather_type(value: &str) -> String {
    const WEATHER: [&str; 7] = ["sakura", "rain", "stars", "wind", "snow", "fireflies", "bubbles"];
    let lower = value.to_ascii_lowercase();
    if lower.trim().is_empty() {
        return "off".into();
    }
    let mut out: Vec<&str> = Vec::new();
    for part in lower.split(',') {
        let token = part.trim();
        if token == "off" {
            return "off".into();
        }
        if let Some(known) = WEATHER.iter().find(|w| **w == token) {
            if !out.contains(known) {
                out.push(known);
            }
        }
    }
    if out.is_empty() { "off".into() } else { out.join(",") }
}

fn valid_hex_color(value: &str) -> bool {
    let bytes = value.as_bytes();
    bytes.len() == 7 && bytes[0] == b'#' && bytes[1..].iter().all(|b| b.is_ascii_hexdigit())
}

// ---------------------------------------------------------------------------
// Core state
// ---------------------------------------------------------------------------

struct Core {
    files_dir: PathBuf,
    settings: Settings,
    agent: ureq::Agent,
}

impl Core {
    fn new(files: PathBuf) -> Self {
        let settings = load_settings(&files);
        let agent = make_agent_with(Duration::from_secs(10), Duration::from_secs(25));
        Self {
            files_dir: files,
            settings,
            agent,
        }
    }
}

static CORE: OnceLock<Mutex<Core>> = OnceLock::new();
// Crash logs, watchdog reports and settings paths live outside the Core lock so crash
// handling never waits for a network request on another thread.
static FILES_DIR: OnceLock<PathBuf> = OnceLock::new();
static MIRROR_DIR: OnceLock<PathBuf> = OnceLock::new();
static DEVICE_INFO: OnceLock<String> = OnceLock::new();

fn core() -> Option<&'static Mutex<Core>> {
    CORE.get()
}

fn with_core<F: FnOnce(&mut Core) -> String>(f: F) -> String {
    match core() {
        Some(lock) => {
            let mut guard = lock.lock().unwrap_or_else(|e| e.into_inner());
            f(&mut guard)
        }
        None => err("Core is not initialized"),
    }
}

fn err(msg: &str) -> String {
    json!({ "ok": false, "error": msg }).to_string()
}

fn make_agent_with(connect: Duration, total: Duration) -> ureq::Agent {
    ureq::AgentBuilder::new()
        .timeout_connect(connect)
        .timeout(total)
        .user_agent(&format!("RustifyMobile/{VERSION} (Android)"))
        .build()
}

// ---------------------------------------------------------------------------
// Platform helpers
// ---------------------------------------------------------------------------

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn timestamp_utc() -> String {
    let secs = now_ms() / 1000;
    format!("unix:{secs}Z")
}

fn url_encode(s: &str) -> String {
    const HEX: &[u8; 16] = b"0123456789ABCDEF";
    let mut out = String::with_capacity(s.len() * 2);
    for &b in s.as_bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => out.push(b as char),
            _ => {
                out.push('%');
                out.push(HEX[(b >> 4) as usize] as char);
                out.push(HEX[(b & 0x0f) as usize] as char);
            }
        }
    }
    out
}

fn write_atomic(path: &Path, content: &str) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("mkdir failed: {e}"))?;
    }
    let tmp = path.with_extension("tmp");
    fs::write(&tmp, content.as_bytes()).map_err(|e| format!("write failed: {e}"))?;
    fs::rename(&tmp, path).map_err(|e| format!("rename failed: {e}"))
}

fn read_capped(path: &Path, limit: usize) -> String {
    match fs::read(path) {
        Ok(bytes) => {
            let slice = if bytes.len() > limit { &bytes[..limit] } else { &bytes[..] };
            String::from_utf8_lossy(slice).to_string()
        }
        Err(_) => String::new(),
    }
}

/// Loads settings from disk. Missing fields use defaults. Unknown keys from
/// older builds are ignored. A field with a wrong type is skipped on its own
/// instead of throwing away every other saved setting.
fn load_settings(files: &Path) -> Settings {
    let path = files.join("settings.json");
    let loaded = fs::read_to_string(&path).ok().and_then(|text| {
        let source = serde_json::from_str::<Value>(&text).ok()?;
        let source = source.as_object()?;
        let mut merged = serde_json::to_value(Settings::default()).ok()?;
        let dst = merged.as_object_mut()?;
        for (key, value) in source {
            let mut trial = dst.clone();
            trial.insert(key.clone(), value.clone());
            if serde_json::from_value::<Settings>(Value::Object(trial)).is_ok() {
                dst.insert(key.clone(), value.clone());
            }
        }
        serde_json::from_value::<Settings>(merged).ok()
    });
    let mut settings = loaded.unwrap_or_default();
    settings.sanitize();
    settings
}

// ---------------------------------------------------------------------------
// Watchdog
// ---------------------------------------------------------------------------

struct WatchState {
    foreground: bool,
    last_hb_ms: u64,
    alerted: bool,
}

static WATCH: OnceLock<(Mutex<WatchState>, Condvar)> = OnceLock::new();

fn watch_state() -> &'static (Mutex<WatchState>, Condvar) {
    WATCH.get_or_init(|| {
        (
            Mutex::new(WatchState { foreground: false, last_hb_ms: now_ms(), alerted: false }),
            Condvar::new(),
        )
    })
}

fn start_watchdog() {
    static STARTED: OnceLock<()> = OnceLock::new();
    if STARTED.set(()).is_err() {
        return;
    }
    let _ = std::thread::Builder::new().name("rustify-watchdog".into()).spawn(|| {
        let (lock, cv) = watch_state();
        loop {
            let mut state = lock.lock().unwrap_or_else(|e| e.into_inner());
            while !state.foreground {
                state = cv.wait(state).unwrap_or_else(|e| e.into_inner());
            }
            let elapsed = now_ms().saturating_sub(state.last_hb_ms);
            if elapsed > WATCHDOG_STALL_MS && !state.alerted {
                state.alerted = true;
                drop(state);
                write_watchdog_report(elapsed);
                continue;
            }
            drop(state);
            std::thread::sleep(Duration::from_millis(2000));
        }
    });
}

fn write_watchdog_report(elapsed_ms: u64) {
    let Some(dir) = FILES_DIR.get() else {
        return;
    };
    let device = DEVICE_INFO.get().map(|s| s.as_str()).unwrap_or("");
    let report = format!(
        "Rustify Mobile watchdog report\nversion: {VERSION}\ntime: {}\nui stalled for: {} ms\nthreshold: {} ms\ndevice: {}\n\nThe UI thread did not answer its heartbeat. The app may have been frozen. Playback continued on this phone if it was active.\n",
        timestamp_utc(),
        elapsed_ms,
        WATCHDOG_STALL_MS,
        if device.is_empty() { "unknown" } else { &device }
    );
    let _ = write_atomic(&dir.join("watchdog-report.txt"), &report);
}

// ---------------------------------------------------------------------------
// Crash logs
// ---------------------------------------------------------------------------

fn write_crash(text: String) -> String {
    let Some(dir) = FILES_DIR.get() else {
        return err("Core is not initialized");
    };
    let capped: String = text.chars().take(CRASH_LIMIT).collect();
    let files_path = dir.join("last-crash.txt");
    let mirror_path = MIRROR_DIR.get().map(|d| d.join("last-crash.txt"));
    let files_ok = write_atomic(&files_path, &capped).is_ok();
    let mirror_ok = match &mirror_path {
        Some(path) => write_atomic(path, &capped).is_ok(),
        None => false,
    };
    json!({
        "ok": files_ok || mirror_ok,
        "files": files_path.to_string_lossy(),
        "mirror": mirror_path.as_ref().map(|p| p.to_string_lossy().to_string()).unwrap_or_default(),
        "filesOk": files_ok,
        "mirrorOk": mirror_ok
    })
    .to_string()
}

fn read_crash() -> String {
    match FILES_DIR.get() {
        Some(dir) => read_capped(&dir.join("last-crash.txt"), CRASH_LIMIT),
        None => String::new(),
    }
}

fn clear_crash() -> String {
    if let Some(dir) = FILES_DIR.get() {
        let _ = fs::remove_file(dir.join("last-crash.txt"));
    }
    if let Some(dir) = MIRROR_DIR.get() {
        let _ = fs::remove_file(dir.join("last-crash.txt"));
    }
    json!({ "ok": true }).to_string()
}

fn read_watchdog() -> String {
    match FILES_DIR.get() {
        Some(dir) => read_capped(&dir.join("watchdog-report.txt"), CRASH_LIMIT),
        None => String::new(),
    }
}

fn clear_watchdog() -> String {
    if let Some(dir) = FILES_DIR.get() {
        let _ = fs::remove_file(dir.join("watchdog-report.txt"));
    }
    json!({ "ok": true }).to_string()
}

// ---------------------------------------------------------------------------
// HTTP
// ---------------------------------------------------------------------------

struct HttpReply {
    status: u16,
    body: String,
    retry_after: Option<String>,
}

fn https_request(
    agent: &ureq::Agent,
    method: &str,
    url: &str,
    headers: &[(&str, &str)],
    body: Option<&str>,
) -> Result<HttpReply, String> {
    if !url.starts_with("https://") {
        return Err("Blocked: only HTTPS is allowed".into());
    }
    let mut req = agent.request(method, url);
    for (k, v) in headers {
        req = req.set(k, v);
    }
    let result = match body {
        Some(b) => req.send_string(b),
        None => req.call(),
    };
    match result {
        Ok(resp) => Ok(HttpReply {
            status: resp.status(),
            retry_after: resp.header("Retry-After").map(|s| s.to_string()),
            body: resp.into_string().unwrap_or_default(),
        }),
        Err(ureq::Error::Status(code, resp)) => Ok(HttpReply {
            status: code,
            retry_after: resp.header("Retry-After").map(|s| s.to_string()),
            body: resp.into_string().unwrap_or_default(),
        }),
        Err(ureq::Error::Transport(t)) => Err(format!("Network error: {t}")),
    }
}

fn spotify_error_message(status: u16, body: &str, retry_after: Option<&str>) -> String {
    if status == 429 {
        let secs = retry_after
            .and_then(retry_after_secs)
            .or_else(|| retry_after_secs(body));
        return rate_limit_message(secs);
    }
    if matches!(status, 502 | 503 | 504) {
        return rate_limit_message(retry_after.and_then(retry_after_secs));
    }
    match status {
        401 => return "Spotify session expired. Sign in again.".into(),
        403 => return "Spotify refused this request for your account.".into(),
        404 => return "Spotify could not find this item.".into(),
        _ => {}
    }
    if let Ok(v) = serde_json::from_str::<Value>(body) {
        if let Some(msg) = v.pointer("/error/message").and_then(|m| m.as_str()) {
            return format!("Spotify error {status}: {msg}");
        }
        if let Some(msg) = v.get("error_description").and_then(|m| m.as_str()) {
            return format!("Spotify error {status}: {msg}");
        }
        if let Some(msg) = v.get("error").and_then(|m| m.as_str()) {
            return format!("Spotify error {status}: {msg}");
        }
    }
    match status {
        400 => "Spotify could not understand this request.".into(),
        _ => format!("Spotify error {status}"),
    }
}

#[cfg_attr(not(feature = "engine"), allow(dead_code))]
enum RefreshFailure {
    /// The refresh token is missing, rejected or revoked: sign in again.
    InvalidSession(String),
    /// Network or server trouble: keep the session and try again later.
    Transient(String),
}

struct CoreSnapshot {
    agent: ureq::Agent,
}

fn core_snapshot() -> Result<CoreSnapshot, String> {
    let Some(lock) = core() else {
        return Err("Core is not initialized".into());
    };
    let c = lock.lock().unwrap_or_else(|e| e.into_inner());
    Ok(CoreSnapshot {
        agent: c.agent.clone(),
    })
}

fn settings_snapshot() -> Option<Settings> {
    let lock = core()?;
    let c = lock.lock().unwrap_or_else(|e| e.into_inner());
    Some(c.settings.clone())
}

fn engine_json(call: impl FnOnce() -> String) -> String {
    #[cfg(feature = "engine")]
    {
        call()
    }
    #[cfg(not(feature = "engine"))]
    {
        let _ = call;
        err("Playback engine is not built in this build")
    }
}

/// Returns a valid access token from the on-device session. The playback
/// engine owns the token, refreshes it and writes rotations to the Keystore.
fn valid_access_token() -> Result<String, RefreshFailure> {
    #[cfg(feature = "engine")]
    {
        match engine::access_token() {
            Ok(token) => Ok(token),
            Err(engine::TokenError::Invalid(message)) => Err(RefreshFailure::InvalidSession(message)),
            Err(engine::TokenError::Transient(message)) => Err(RefreshFailure::Transient(message)),
        }
    }
    #[cfg(not(feature = "engine"))]
    {
        Err(RefreshFailure::InvalidSession("Not signed in".into()))
    }
}

/// Refreshes once after Spotify rejected `failed_token` with 401.
fn refresh_after_unauthorized(failed_token: &str) -> Result<String, RefreshFailure> {
    #[cfg(feature = "engine")]
    {
        match engine::refresh_after_unauthorized(failed_token) {
            Ok(token) => Ok(token),
            Err(engine::TokenError::Invalid(message)) => Err(RefreshFailure::InvalidSession(message)),
            Err(engine::TokenError::Transient(message)) => Err(RefreshFailure::Transient(message)),
        }
    }
    #[cfg(not(feature = "engine"))]
    {
        let _ = failed_token;
        Err(RefreshFailure::InvalidSession("Not signed in".into()))
    }
}

fn validate_api_path(path: &str) -> Result<(), String> {
    if !path.starts_with('/') || path.len() < 2 || path.len() > 2048 {
        return Err("Invalid API path".into());
    }
    if path.contains("://") || path.contains("..") || path.contains('\\') {
        return Err("Invalid API path".into());
    }
    if !path.bytes().all(|b| b >= 0x21 && b < 0x7f) {
        return Err("Invalid API path".into());
    }
    Ok(())
}

fn token_error_json(failure: RefreshFailure) -> String {
    match failure {
        RefreshFailure::InvalidSession(message) => json!({ "ok": false, "status": 401, "error": message }).to_string(),
        RefreshFailure::Transient(message) => json!({ "ok": false, "status": 0, "error": message }).to_string(),
    }
}

fn api_request(method: &str, path: &str, body: &str) -> String {
    let method = method.trim().to_ascii_uppercase();
    if !["GET", "PUT", "POST", "DELETE"].contains(&method.as_str()) {
        return err("Unsupported method");
    }
    if let Err(e) = validate_api_path(path) {
        return err(&e);
    }
    // Home, Search, Library, detail and Likes go through the desktop catalog
    // layer (api-partner GraphQL and spclient). The public Web API rate-limits
    // the desktop pairing client with HTTP 429, even on a fresh sign-in.
    #[cfg(feature = "engine")]
    if let Some(out) = crate::data::request(&method, path, body) {
        return out;
    }
    // Back off after a 429: keep answering with the remaining wait instead of
    // sending more requests Spotify will reject.
    let wait = api_cooldown_remaining_secs();
    if wait > 0 {
        return json!({
            "ok": false,
            "status": 429,
            "error": rate_limit_message(Some(wait)),
            "retryAfter": wait.to_string()
        })
        .to_string();
    }
    let mut token = match valid_access_token() {
        Ok(t) => t,
        Err(e) => return token_error_json(e),
    };
    let snap = match core_snapshot() {
        Ok(s) => s,
        Err(e) => return err(&e),
    };
    let url = format!("{API_BASE}{path}");
    let payload = if body.trim().is_empty() { None } else { Some(body) };
    for attempt in 0..2 {
        let auth = format!("Bearer {token}");
        let mut headers = vec![("Authorization", auth.as_str()), ("Accept", "application/json"), ("App-Platform", "Android")];
        if payload.is_some() {
            headers.push(("Content-Type", "application/json"));
        }
        let reply = match https_request(&snap.agent, &method, &url, &headers, payload) {
            Ok(r) => r,
            Err(_) => {
                return json!({
                    "ok": false,
                    "status": 0,
                    "error": "Couldn't reach Spotify. Check your connection and tap Retry."
                })
                .to_string()
            }
        };
        if reply.status == 401 && attempt == 0 {
            // The access token was rejected: refresh once, outside the core lock.
            match refresh_after_unauthorized(&token) {
                Ok(fresh) => {
                    token = fresh;
                    continue;
                }
                Err(RefreshFailure::InvalidSession(e)) => {
                    return json!({ "ok": false, "status": 401, "error": e }).to_string();
                }
                Err(RefreshFailure::Transient(e)) => {
                    return json!({ "ok": false, "status": 0, "error": e }).to_string();
                }
            }
        }
        if (200..300).contains(&reply.status) {
            let data = if reply.body.trim().is_empty() {
                Value::Null
            } else {
                serde_json::from_str::<Value>(&reply.body).unwrap_or(Value::String(reply.body.clone()))
            };
            let mut out = json!({ "ok": true, "status": reply.status, "data": data });
            if let Some(retry) = reply.retry_after {
                if let Some(obj) = out.as_object_mut() {
                    obj.insert("retryAfter".into(), Value::String(retry));
                }
            }
            return out.to_string();
        }
        let header_wait = reply.retry_after.as_deref().and_then(|s| s.trim().parse::<u64>().ok()).filter(|s| *s > 0);
        if reply.status == 429 {
            let wait = header_wait.unwrap_or(60).clamp(1, 300);
            set_api_cooldown(wait);
            return json!({
                "ok": false,
                "status": 429,
                "error": rate_limit_message(Some(wait)),
                "retryAfter": wait.to_string()
            })
            .to_string();
        }
        let mut out = json!({
            "ok": false,
            "status": reply.status,
            "error": spotify_error_message(reply.status, &reply.body, reply.retry_after.as_deref())
        });
        if let Some(retry) = reply.retry_after {
            if let Some(obj) = out.as_object_mut() {
                obj.insert("retryAfter".into(), Value::String(retry));
            }
        }
        return out.to_string();
    }
    json!({ "ok": false, "status": 401, "error": "Spotify session expired. Sign in again." }).to_string()
}

// ---------------------------------------------------------------------------
// Lyrics
// ---------------------------------------------------------------------------

const LYRICS_NETWORK_ERROR: &str = "Couldn't load lyrics. Check your connection and try again.";
const LYRICS_NONE_ERROR: &str = "No lyrics found for this song.";

fn lyrics_reply(synced: &str, plain: &str, instrumental: bool, source: &str) -> String {
    json!({
        "ok": true,
        "synced": synced,
        "plain": plain,
        "instrumental": instrumental,
        "source": source,
    })
    .to_string()
}

/// Pulls a usable result out of one LRCLIB record. Returns the synced text,
/// the plain text and whether the track is instrumental.
fn lrclib_record(v: &Value) -> Option<(String, String, bool)> {
    let synced = v.get("syncedLyrics").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
    let plain = v.get("plainLyrics").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
    let instrumental = v.get("instrumental").and_then(|x| x.as_bool()).unwrap_or(false);
    if synced.is_empty() && plain.is_empty() && !instrumental {
        return None;
    }
    Some((synced, plain, instrumental))
}

/// Turns plain lyrics text from a second source into clean lines: drops
/// bracketed credit tags and empty lines, and trims extra spaces.
fn clean_plain_lyrics(raw: &str) -> String {
    // Normalise CRLF and lone CR to LF without touching the input when it is already clean.
    let normalized: std::borrow::Cow<'_, str> = if raw.as_bytes().contains(&b'\r') {
        let bytes = raw.as_bytes();
        let mut text = String::with_capacity(raw.len());
        let mut start = 0usize;
        let mut i = 0usize;
        while i < bytes.len() {
            if bytes[i] == b'\r' {
                text.push_str(&raw[start..i]);
                if i + 1 < bytes.len() && bytes[i + 1] == b'\n' {
                    i += 1;
                }
                text.push('\n');
                i += 1;
                start = i;
            } else {
                i += 1;
            }
        }
        text.push_str(&raw[start..]);
        std::borrow::Cow::Owned(text)
    } else {
        std::borrow::Cow::Borrowed(raw)
    };
    let mut out: Vec<String> = Vec::new();
    for line in normalized.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            if !out.is_empty() && out.last().is_some_and(|l| !l.is_empty()) {
                out.push(String::new());
            }
            continue;
        }
        let tag = trimmed.starts_with('[') && trimmed.ends_with(']');
        if tag {
            continue;
        }
        let mut cleaned = String::with_capacity(trimmed.len());
        let mut first = true;
        for word in trimmed.split_whitespace() {
            if !first {
                cleaned.push(' ');
            }
            cleaned.push_str(word);
            first = false;
        }
        if cleaned == "..." || cleaned.eq_ignore_ascii_case("paroles de la chanson") {
            continue;
        }
        out.push(cleaned);
    }
    while out.last().is_some_and(|l| l.is_empty()) {
        out.pop();
    }
    out.join("\n")
}

fn fetch_lyrics(artist: &str, title: &str, album: &str, duration_ms: i64) -> String {
    let artist = artist.trim();
    let title = title.trim();
    if title.is_empty() {
        return json!({ "ok": false, "status": 400, "error": LYRICS_NONE_ERROR }).to_string();
    }
    let Some(lock) = core() else {
        return err("Core is not initialized");
    };
    let agent = lock.lock().unwrap_or_else(|e| e.into_inner()).agent.clone();
    let mut network_error = false;
    let headers = [("Accept", "application/json")];

    // 1. LRCLIB exact lookup.
    let mut url = format!("{LYRICS_URL}?track_name={}", url_encode(title));
    if !artist.is_empty() {
        url.push_str(&format!("&artist_name={}", url_encode(artist)));
    }
    if !album.trim().is_empty() {
        url.push_str(&format!("&album_name={}", url_encode(album.trim())));
    }
    if duration_ms > 0 {
        url.push_str(&format!("&duration={}", duration_ms / 1000));
    }
    match https_request(&agent, "GET", &url, &headers, None) {
        Ok(reply) if reply.status == 200 => {
            if let Ok(v) = serde_json::from_str::<Value>(&reply.body) {
                if let Some((synced, plain, instrumental)) = lrclib_record(&v) {
                    return lyrics_reply(&synced, &plain, instrumental, "LRCLIB");
                }
            }
        }
        Ok(reply) if reply.status == 404 => {}
        Ok(reply) if reply.status == 429 || reply.status >= 500 => {
            network_error = true;
        }
        Ok(_) => {}
        Err(_) => {
            network_error = true;
        }
    }

    // 2. LRCLIB search: the exact lookup requires a duration within 2 s, so a
    // different master, an intro or a live version misses it. Search picks
    // the closest of the returned records instead.
    if !artist.is_empty() {
        let search_url = format!(
            "{LYRICS_SEARCH_URL}?track_name={}&artist_name={}",
            url_encode(title),
            url_encode(artist)
        );
        match https_request(&agent, "GET", &search_url, &headers, None) {
            Ok(reply) if reply.status == 200 => {
                if let Ok(Value::Array(items)) = serde_json::from_str::<Value>(&reply.body) {
                    let mut best: Option<(u64, String, String, bool)> = None;
                    for item in &items {
                        let Some((synced, plain, instrumental)) = lrclib_record(item) else {
                            continue;
                        };
                        let diff = if duration_ms > 0 {
                            let d = item.get("duration").and_then(|x| x.as_f64()).unwrap_or(0.0);
                            let want = duration_ms as f64 / 1000.0;
                            if d > 0.0 { (d - want).abs().round() as u64 } else { u64::MAX / 2 }
                        } else {
                            0
                        };
                        // Prefer a synced result when durations are equally close.
                        let rank = diff.saturating_mul(2) + if synced.is_empty() && !instrumental { 1 } else { 0 };
                        if best.as_ref().map_or(true, |(r, ..)| rank < *r) {
                            best = Some((rank, synced, plain, instrumental));
                        }
                    }
                    if let Some((_, synced, plain, instrumental)) = best {
                        return lyrics_reply(&synced, &plain, instrumental, "LRCLIB");
                    }
                }
            }
            Ok(reply) if reply.status == 429 || reply.status >= 500 => {
                network_error = true;
            }
            Ok(_) => {}
            Err(_) => {
                network_error = true;
            }
        }
    }

    // 3. Second free source: Lyrics.ovh (plain text only).
    if !artist.is_empty() {
        let ovh_url = format!("{LYRICS_OVH_BASE}/{}/{}", url_encode(artist), url_encode(title));
        match https_request(&agent, "GET", &ovh_url, &headers, None) {
            Ok(reply) if reply.status == 200 => {
                if let Ok(v) = serde_json::from_str::<Value>(&reply.body) {
                    let raw = v.get("lyrics").and_then(|x| x.as_str()).unwrap_or("");
                    let plain = clean_plain_lyrics(raw);
                    if !plain.is_empty() {
                        return lyrics_reply("", &plain, false, "Lyrics.ovh");
                    }
                }
            }
            Ok(reply) if reply.status == 429 || reply.status >= 500 => {
                network_error = true;
            }
            Ok(_) => {}
            Err(_) => {
                network_error = true;
            }
        }
    }

    if network_error {
        json!({ "ok": false, "status": 0, "error": LYRICS_NETWORK_ERROR }).to_string()
    } else {
        json!({ "ok": false, "status": 404, "error": LYRICS_NONE_ERROR }).to_string()
    }
}

/// Parses a Google Translate gtx JSON reply: returns the detected source
/// language and one translated line per requested line. A reply whose line
/// count does not match is rejected so translations can never move to the
/// wrong lyric line.
fn parse_translate_reply(body: &str, expected: usize) -> Option<(String, Vec<String>)> {
    let v: Value = serde_json::from_str(body).ok()?;
    let language = v.get(2).and_then(|x| x.as_str()).unwrap_or("").to_string();
    let chunks = v.get(0)?.as_array()?;
    let mut joined = String::new();
    for chunk in chunks {
        if let Some(s) = chunk.get(0).and_then(|x| x.as_str()) {
            joined.push_str(s);
        }
    }
    let joined = joined.trim_end_matches('\n');
    let parts: Vec<&str> = if joined.is_empty() { Vec::new() } else { joined.split('\n').collect() };
    if parts.len() != expected {
        return None;
    }
    Some((language, parts.into_iter().map(|s| s.trim().to_string()).collect()))
}

/// Translates lyric lines to English with Google Translate over HTTPS. It only
/// translates the text it is given and returns an empty slot when the service
/// fails or returns a different line count; it never makes up lyrics.
fn translate_lines(lines_json: &str) -> String {
    let mut lines: Vec<String> = match serde_json::from_str(lines_json) {
        Ok(v) => v,
        Err(_) => return err("Bad translation input"),
    };
    if lines.len() > 400 {
        lines.truncate(400);
    }
    for line in &mut lines {
        if line.chars().count() > 800 {
            *line = line.chars().take(800).collect();
        }
    }
    if lines.is_empty() || lines.iter().all(|l| l.trim().is_empty()) {
        return json!({ "ok": true, "translated": false, "language": "", "translations": [] }).to_string();
    }
    if core().is_none() {
        return err("Core is not initialized");
    }
    // A short-timeout agent keeps a dead translation endpoint from holding the request long.
    let agent = make_agent_with(Duration::from_secs(4), Duration::from_secs(12));
    let mut out: Vec<String> = vec![String::new(); lines.len()];
    let mut language = String::new();
    let mut any = false;
    let mut failed = false;
    let mut start = 0usize;
    while start < lines.len() {
        let mut end = start;
        let mut chars = 0usize;
        while end < lines.len() && end - start < 24 {
            let len = lines[end].chars().count();
            if end > start && chars + len > 1200 {
                break;
            }
            chars += len;
            end += 1;
        }
        let batch = &lines[start..end];
        let query = batch.join("\n");
        let body = format!("q={}", url_encode(&query));
        let reply = match https_request(
            &agent,
            "POST",
            TRANSLATE_URL,
            &[("Content-Type", "application/x-www-form-urlencoded"), ("Accept", "application/json")],
            Some(&body),
        ) {
            Ok(r) if r.status == 200 => r,
            _ => {
                failed = true;
                break;
            }
        };
        let Some((lang, parts)) = parse_translate_reply(&reply.body, batch.len()) else {
            failed = true;
            break;
        };
        if language.is_empty() {
            language = lang;
        }
        for (i, part) in parts.iter().enumerate() {
            let original = batch[i].trim();
            let translated = part.trim();
            if !translated.is_empty() && !translated.eq_ignore_ascii_case(original) {
                out[start + i] = translated.to_string();
                any = true;
            }
        }
        start = end;
    }
    let english = language == "en" || language.starts_with("en-");
    if english {
        return json!({ "ok": true, "translated": false, "language": language, "translations": [] }).to_string();
    }
    // A failed batch before any answer means the service could not be checked at all.
    if failed && language.is_empty() && !any {
        return json!({ "ok": false, "error": "Translation unavailable" }).to_string();
    }
    json!({
        "ok": true,
        "translated": any,
        "language": language,
        "translations": if any { out } else { Vec::new() }
    })
    .to_string()
}

// ---------------------------------------------------------------------------
// Settings entry points
// ---------------------------------------------------------------------------

#[cfg(feature = "engine")]
fn local_file_json(f: &rustify_core::local_files::LocalFile) -> Value {
    json!({
        "id": f.uri,
        "uri": f.uri,
        "title": f.title,
        "artist": if f.artist.is_empty() { "Unknown artist" } else { f.artist.as_str() },
        "artistId": "",
        "album": f.album,
        "albumId": "",
        "artUrl": "",
        "durationMs": f.duration_ms,
        "explicit": false,
        "playable": f.playable,
    })
}

/// Scans one app-owned music folder into the local-file registry and returns all local tracks.
#[cfg(feature = "engine")]
fn local_scan_folder(folder: &str) -> String {
    let path = PathBuf::from(folder);
    if folder.trim().is_empty() || !path.is_dir() {
        return json!({ "ok": false, "error": "The local music folder is not ready." }).to_string();
    }
    match rustify_core::local_files::scan_and_register(&[path]) {
        Ok((files, warning)) => {
            let tracks: Vec<Value> = files.iter().filter(|f| f.playable).map(local_file_json).collect();
            json!({
                "ok": true,
                "tracks": tracks,
                "warning": warning.map(|e| e.to_string()).unwrap_or_default(),
            })
            .to_string()
        }
        Err(e) => json!({ "ok": false, "error": format!("Could not read local music: {e}") }).to_string(),
    }
}

/// Returns the saved local-file registry as tracks without scanning the disk.
#[cfg(feature = "engine")]
fn local_tracks() -> String {
    let files = rustify_core::local_files::load_registry();
    let tracks: Vec<Value> = files.iter().filter(|f| f.playable).map(local_file_json).collect();
    json!({ "ok": true, "tracks": tracks }).to_string()
}

#[cfg(not(feature = "engine"))]
fn local_scan_folder(_folder: &str) -> String {
    json!({ "ok": false, "error": "Local music needs the playback engine." }).to_string()
}

#[cfg(not(feature = "engine"))]
fn local_tracks() -> String {
    json!({ "ok": false, "error": "Local music needs the playback engine." }).to_string()
}

fn settings_get() -> String {
    with_core(|c| {
        let body = serde_json::to_string(&c.settings).unwrap_or_else(|_| "{}".into());
        format!("{{\"ok\":true,\"settings\":{body}}}")
    })
}

fn settings_set(patch_json: &str) -> String {
    with_core(|c| {
        let patch: Value = match serde_json::from_str(patch_json) {
            Ok(v @ Value::Object(_)) => v,
            _ => return err("Settings patch must be a JSON object"),
        };
        let mut merged = serde_json::to_value(&c.settings).unwrap_or(json!({}));
        if let (Some(dst), Some(src)) = (merged.as_object_mut(), patch.as_object()) {
            for (k, v) in src {
                dst.insert(k.clone(), v.clone());
            }
        }
        let mut next: Settings = match serde_json::from_value(merged) {
            Ok(s) => s,
            Err(_) => return err("Invalid settings value"),
        };
        next.sanitize();
        c.settings = next;
        #[cfg(feature = "engine")]
        engine::configure(&c.settings);
        if let Err(e) = write_atomic(&c.files_dir.join("settings.json"), &serde_json::to_string_pretty(&c.settings).unwrap_or_default()) {
            return json!({ "ok": false, "error": e, "settings": c.settings }).to_string();
        }
        let body = serde_json::to_string(&c.settings).unwrap_or_else(|_| "{}".into());
        format!("{{\"ok\":true,\"settings\":{body}}}")
    })
}

fn set_tokens(access: &str, refresh: &str, expires_at_ms: i64, username: &str) -> String {
    #[cfg(feature = "engine")]
    {
        engine::set_session(access, refresh, expires_at_ms, username)
    }
    #[cfg(not(feature = "engine"))]
    {
        let _ = (access, refresh, expires_at_ms, username);
        err("Playback engine is not built in this build")
    }
}

fn clear_tokens() -> String {
    #[cfg(feature = "engine")]
    {
        engine::clear_session()
    }
    #[cfg(not(feature = "engine"))]
    {
        json!({ "ok": true }).to_string()
    }
}

fn token_status() -> String {
    #[cfg(feature = "engine")]
    {
        engine::token_status()
    }
    #[cfg(not(feature = "engine"))]
    {
        json!({
            "ok": true,
            "active": false,
            "hasAccess": false,
            "hasRefresh": false,
            "access": "",
            "refresh": "",
            "expiresAtMs": 0,
            "tokenSeq": 0,
            "clientId": "",
            "username": ""
        })
        .to_string()
    }
}

// ---------------------------------------------------------------------------
// JNI glue
// ---------------------------------------------------------------------------

fn ffi<F: FnOnce(&mut JNIEnv) -> String>(env: &mut JNIEnv, f: F) -> jstring {
    let out = catch_unwind(AssertUnwindSafe(|| f(env)))
        .unwrap_or_else(|_| err("Native core panic was caught"));
    match env.new_string(out) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn jstring_arg(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(|v| v.into()).unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeVersion<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| VERSION.to_string())
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeInit<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    files: JString<'l>,
    cache: JString<'l>,
    external: JString<'l>,
    device: JString<'l>,
    app_context: JObject<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let files = PathBuf::from(jstring_arg(env, &files));
        let cache = PathBuf::from(jstring_arg(env, &cache));
        let external = PathBuf::from(jstring_arg(env, &external));
        let device = jstring_arg(env, &device);
        if files.as_os_str().is_empty() {
            return err("filesDir is empty");
        }
        let _ = fs::create_dir_all(&files);
        let _ = fs::create_dir_all(&cache);
        let _ = fs::create_dir_all(&external);
        // The playback engine stores its cache under the app's private files folder.
        std::env::set_var("RUSTIFY_DATA_DIR", &files);
        let core = Core::new(files.clone());
        let engine_settings = core.settings.clone();
        if CORE.set(Mutex::new(core)).is_err() {
            return err("Core is already initialized");
        }
        let _ = FILES_DIR.set(files.clone());
        let _ = MIRROR_DIR.set(external.clone());
        let _ = DEVICE_INFO.set(device);
        let _ = watch_state();
        start_watchdog();
        #[cfg(feature = "engine")]
        {
            if let Err(e) = engine::init(&files, &engine_settings) {
                return err(&e);
            }
            #[cfg(target_os = "android")]
            {
                use std::ffi::c_void;
                let vm_ptr = env
                    .get_java_vm()
                    .ok()
                    .map(|vm| vm.get_java_vm_pointer() as *mut c_void);
                let context_ptr = env.new_global_ref(&app_context).ok().map(|global| {
                    let raw = global.as_obj().as_raw() as *mut c_void;
                    std::mem::forget(global);
                    raw
                });
                let token_class_ptr = env
                    .find_class("io/github/twinighted/rustifymobile/core/TokenBridge")
                    .ok()
                    .and_then(|class| env.new_global_ref(&class).ok())
                    .map(|global| {
                        let raw = global.as_obj().as_raw() as *mut c_void;
                        std::mem::forget(global);
                        raw
                    });
                let playback_class_ptr = env
                    .find_class("io/github/twinighted/rustifymobile/core/PlaybackBridge")
                    .ok()
                    .and_then(|class| env.new_global_ref(&class).ok())
                    .map(|global| {
                        let raw = global.as_obj().as_raw() as *mut c_void;
                        std::mem::forget(global);
                        raw
                    });
                if let (Some(vm_ptr), Some(context_ptr)) = (vm_ptr, context_ptr) {
                    engine::init_android(
                        vm_ptr,
                        context_ptr,
                        token_class_ptr.unwrap_or(std::ptr::null_mut()),
                        playback_class_ptr.unwrap_or(std::ptr::null_mut()),
                    );
                }
            }
        }
        json!({
            "ok": true,
            "version": VERSION,
            "filesDir": files.to_string_lossy(),
            "mirrorDir": external.to_string_lossy()
        })
        .to_string()
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeHeartbeat<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let (lock, _) = watch_state();
        let mut state = lock.lock().unwrap_or_else(|e| e.into_inner());
        let now = now_ms();
        if now.saturating_sub(state.last_hb_ms) < WATCHDOG_STALL_MS {
            state.alerted = false;
        }
        state.last_hb_ms = now;
        let _ = &mut env;
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeSetForeground<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    foreground: jboolean,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let (lock, cv) = watch_state();
        let mut state = lock.lock().unwrap_or_else(|e| e.into_inner());
        state.foreground = foreground != 0;
        if state.foreground {
            state.last_hb_ms = now_ms();
            state.alerted = false;
            cv.notify_all();
        }
        drop(state);
        #[cfg(feature = "engine")]
        engine::set_foreground(foreground != 0);
        let _ = &mut env;
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeWriteCrash<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    text: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| write_crash(jstring_arg(env, &text)))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeReadCrash<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| read_crash())
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeClearCrash<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| clear_crash())
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeReadWatchdog<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| read_watchdog())
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeClearWatchdog<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| clear_watchdog())
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeSettingsGet<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| settings_get())
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeSettingsSet<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    patch: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| settings_set(&jstring_arg(env, &patch)))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeLocalScan<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    folder: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| local_scan_folder(&jstring_arg(env, &folder)))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeLocalTracks<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| local_tracks())
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeSetSession<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    access: JString<'l>,
    refresh: JString<'l>,
    expires_at_ms: jlong,
    username: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let access = jstring_arg(env, &access);
        let refresh = jstring_arg(env, &refresh);
        let username = jstring_arg(env, &username);
        set_tokens(&access, &refresh, expires_at_ms, &username)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeClearTokens<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| clear_tokens())
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeTokenStatus<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| token_status())
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeLoginStart<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::login_start()
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeLoginPoll<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::login_poll()
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerPlayContext<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    tracks_json: JString<'l>,
    start: jint,
    label: JString<'l>,
    context_uri: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let tracks_json = jstring_arg(env, &tracks_json);
        let label = jstring_arg(env, &label);
        let context_uri = jstring_arg(env, &context_uri);
        engine_json(|| {
            #[cfg(feature = "engine")]
            {
                engine::play_context(&tracks_json, start as i64, &label, &context_uri)
            }
            #[cfg(not(feature = "engine"))]
            {
                err("Playback engine is not built in this build")
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerSetPaused<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    paused: jboolean,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::set_paused(paused != 0)
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerNext<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::next()
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerPrevious<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::previous()
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerSeek<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    position_ms: jlong,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::seek(position_ms)
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerSetVolume<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    volume: jfloat,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::set_volume(volume)
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerSetShuffle<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    on: jboolean,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::set_shuffle(on != 0)
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerSetRepeat<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    mode: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let mode = jstring_arg(env, &mode);
        engine_json(|| {
            #[cfg(feature = "engine")]
            {
                engine::set_repeat(&mode)
            }
            #[cfg(not(feature = "engine"))]
            {
                err("Playback engine is not built in this build")
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerWarm<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::warm()
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerSetNormalize<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    on: jboolean,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::set_normalize(on != 0)
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerLevels<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::levels()
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerTiming<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::timing_map()
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerState<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::state()
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeDownloadTrack<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    uri: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let uri = jstring_arg(env, &uri);
        engine_json(|| {
            #[cfg(feature = "engine")]
            {
                engine::download_track(&uri)
            }
            #[cfg(not(feature = "engine"))]
            {
                err("Playback engine is not built in this build")
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeRemoveDownload<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    uri: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let uri = jstring_arg(env, &uri);
        engine_json(|| {
            #[cfg(feature = "engine")]
            {
                engine::remove_download(&uri)
            }
            #[cfg(not(feature = "engine"))]
            {
                err("Playback engine is not built in this build")
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeDownloadSize<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    uri: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let uri = jstring_arg(env, &uri);
        engine_json(|| {
            #[cfg(feature = "engine")]
            {
                engine::download_size(&uri)
            }
            #[cfg(not(feature = "engine"))]
            {
                let _ = uri;
                err("Playback engine is not built in this build")
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerMoveUpcoming<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    from: jint,
    to: jint,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::move_upcoming(i64::from(from), i64::from(to))
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerRemoveUpcoming<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    index: jint,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::remove_upcoming(i64::from(index))
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerUndoUpcoming<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::undo_upcoming()
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerClearUpcoming<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::clear_upcoming()
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeClearCache<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::clear_cache()
        }
        #[cfg(not(feature = "engine"))]
        {
            err("Playback engine is not built in this build")
        }
    }))
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeApi<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    method: JString<'l>,
    path: JString<'l>,
    body: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let method = jstring_arg(env, &method);
        let path = jstring_arg(env, &path);
        let body = jstring_arg(env, &body);
        api_request(&method, &path, &body)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeLyrics<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    artist: JString<'l>,
    title: JString<'l>,
    album: JString<'l>,
    duration_ms: jlong,
) -> jstring {
    ffi(&mut env, |env| {
        let artist = jstring_arg(env, &artist);
        let title = jstring_arg(env, &title);
        let album = jstring_arg(env, &album);
        fetch_lyrics(&artist, &title, &album, duration_ms)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeTranslateLyrics<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    lines_json: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| translate_lines(&jstring_arg(env, &lines_json)))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn init_test_core() {
        if core().is_some() {
            return;
        }
        let base = std::env::temp_dir().join(format!("rustify-core-test-{}", std::process::id()));
        let files = base.join("files");
        let cache = base.join("cache");
        let mirror = base.join("mirror");
        let _ = fs::create_dir_all(&files);
        let _ = fs::create_dir_all(&cache);
        let _ = fs::create_dir_all(&mirror);
        let mut c = Core::new(files.clone());
        c.settings = Settings::default();
        let _ = CORE.set(Mutex::new(c));
        let _ = FILES_DIR.set(files);
        let _ = MIRROR_DIR.set(mirror);
        let _ = DEVICE_INFO.set("test-device".into());
        let _ = watch_state();
    }

    #[test]
    fn weather_type_accepts_several_effects_and_sanitizes() {
        let mut s = Settings::default();
        s.weather_type = " Rain, sakura,rain,bogus ".into();
        s.sanitize();
        assert_eq!(s.weather_type, "rain,sakura");
        s.weather_type = "rain,off,snow".into();
        s.sanitize();
        assert_eq!(s.weather_type, "off");
        s.weather_type = "".into();
        s.sanitize();
        assert_eq!(s.weather_type, "off");
    }

    #[test]
    fn settings_defaults_are_safe() {
        let mut s = Settings::default();
        s.pulse_linear = false;
        s.sanitize();
        assert!(!s.pulse_linear);
        s.pulse_linear = true;
        s.glass_opacity = 9.0;
        s.anim_speed = 99.0;
        s.cache_limit_mb = 0;
        s.sanitize();
        assert!(s.glass_opacity <= 0.8);
        assert_eq!(s.anim_speed, 2.0);
        assert_eq!(s.cache_limit_mb, 512);
        s.anim_speed = 0.01;
        s.cache_limit_mb = 999_999;
        s.sanitize();
        assert_eq!(s.anim_speed, 0.5);
        assert_eq!(s.cache_limit_mb, 4096);
        // New settings clamp and default safely.
        let mut n = Settings::default();
        n.backdrop_dim = 9.0;
        n.double_tap_seek_seconds = 7;
        n.text_size = "huge".into();
        n.sanitize();
        assert_eq!(n.backdrop_dim, 1.0);
        assert_eq!(n.double_tap_seek_seconds, 10);
        assert_eq!(n.text_size, "normal");
        n.backdrop_dim = f32::NAN;
        n.text_size = " Large ".into();
        n.sanitize();
        assert_eq!(n.backdrop_dim, 0.5);
        assert_eq!(n.text_size, "large");
        let d = Settings::default();
        assert_eq!(d.backdrop_dim, 0.5);
        assert_eq!(d.double_tap_seek_seconds, 10);
        assert_eq!(d.text_size, "normal");
        assert!(!d.tab_bubble_transparent && !d.resume_last && !d.double_tap_seek && !d.discord_presence);
        assert!(d.animations && d.anim_play && d.anim_skip && d.anim_press && d.anim_ripple && d.anim_transitions && d.anim_wash);
        assert_eq!(d.cache_limit_mb, 512);
        assert_eq!(d.rain_style, "classic");
        assert_eq!(d.start_page, "home");
        assert_eq!(d.launcher_icon, "default");
        assert!(!d.tab_strip_blur);
        assert!((d.tab_blur_strength - 0.30).abs() < 0.0001);
        assert!(d.pulse_linear);
        assert!(!d.dock_glow);
        assert!((d.dock_glow_speed - 0.25).abs() < 0.0001);
        assert!((d.dock_glow_opacity - 0.5).abs() < 0.0001);
        let mut dg = Settings::default();
        dg.dock_glow_speed = 9.0;
        dg.dock_glow_opacity = -2.0;
        dg.sanitize();
        assert_eq!(dg.dock_glow_speed, 1.0);
        assert_eq!(dg.dock_glow_opacity, 0.0);
        dg.dock_glow_speed = f32::NAN;
        dg.dock_glow_opacity = f32::NAN;
        dg.sanitize();
        assert!((dg.dock_glow_speed - 0.25).abs() < 0.0001);
        assert!((dg.dock_glow_opacity - 0.5).abs() < 0.0001);
        let mut bl = Settings::default();
        bl.tab_blur_strength = 9.0;
        bl.sanitize();
        assert_eq!(bl.tab_blur_strength, 1.0);
        bl.tab_blur_strength = -2.0;
        bl.sanitize();
        assert_eq!(bl.tab_blur_strength, 0.0);
        bl.tab_blur_strength = f32::NAN;
        bl.sanitize();
        assert!((bl.tab_blur_strength - 0.30).abs() < 0.0001);
        let mut v = Settings::default();
        v.rain_style = "sticky".into();
        v.start_page = "library".into();
        v.launcher_icon = "glass".into();
        v.tab_strip_blur = true;
        v.sanitize();
        assert_eq!(v.rain_style, "sticky");
        assert_eq!(v.start_page, "library");
        assert_eq!(v.launcher_icon, "glass");
        v.rain_style = "other".into();
        v.start_page = "unknown".into();
        v.launcher_icon = "other".into();
        v.sanitize();
        assert_eq!(v.rain_style, "classic");
        assert_eq!(v.start_page, "home");
        assert_eq!(v.launcher_icon, "default");
        // Removed settings from older builds load without failing.
        let old: Settings = serde_json::from_str(r##"{"pulse_mode":"custom","proxy_type":"http","smart_shuffle":true,"download_quality":"320","canvas":true}"##).unwrap();
        assert!(old.auto_advance);
    }

    #[test]
    fn old_settings_are_ignored_when_loading() {
        let dir = std::env::temp_dir().join(format!("rustify-settings-{}", std::process::id()));
        let _ = fs::create_dir_all(&dir);
        // Legacy keys, a removed Quick startup key and one wrong-typed field must
        // not throw away the other saved settings.
        fs::write(dir.join("settings.json"), r##"{"amoled_idle":false,"custom_css":"body{}","quick_startup":true,"glass_opacity":"bad","outline_opacity":0.2}"##).unwrap();
        let s = load_settings(&dir);
        assert!(!s.amoled_idle);
        assert!((s.outline_opacity - 0.2).abs() < 0.001);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn lyrics_plain_text_is_cleaned() {
        let raw = "[Verse 1]\r\nHello   there\r\n\r\n[Chorus]\r\nSing  it\r\n\r\n";
        assert_eq!(clean_plain_lyrics(raw), "Hello there\n\nSing it");
        let rec = json!({"syncedLyrics": null, "plainLyrics": "  ", "instrumental": false});
        assert!(lrclib_record(&rec).is_none());
        let inst = json!({"instrumental": true});
        assert_eq!(lrclib_record(&inst), Some((String::new(), String::new(), true)));
        let synced = json!({"syncedLyrics": "[00:01.00] Hi\n", "plainLyrics": "Hi"});
        assert_eq!(lrclib_record(&synced).unwrap().0, "[00:01.00] Hi");
    }

    #[test]
    fn url_encoding_is_strict() {
        assert_eq!(url_encode("a b&c=d/e"), "a%20b%26c%3Dd%2Fe");
        assert_eq!(url_encode("safe-._~"), "safe-._~");
        assert_eq!(url_encode("ü"), "%C3%BC");
    }

    #[test]
    fn api_paths_are_validated() {
        assert!(validate_api_path("/me/player").is_ok());
        assert!(validate_api_path("/search?q=a%20b&type=track").is_ok());
        assert!(validate_api_path("https://evil.example/me").is_err());
        assert!(validate_api_path("/me/../token").is_err());
        assert!(validate_api_path("/me/player\nHeader: x").is_err());
        assert!(validate_api_path("").is_err());
    }

    #[test]
    fn only_https_is_allowed() {
        let agent = ureq::AgentBuilder::new().build();
        let res = https_request(&agent, "GET", "http://api.spotify.com/v1/me", &[], None);
        assert!(res.is_err());
        assert!(res.err().unwrap().contains("HTTPS"));
    }

    #[test]
    fn api_without_session_returns_error_json() {
        init_test_core();
        let res: Value = serde_json::from_str(&api_request("GET", "/me", "")).unwrap();
        assert_eq!(res["ok"], false);
        assert_eq!(res["status"], 401);
    }

    #[test]
    fn bad_methods_and_paths_are_rejected() {
        let bad_method: Value = serde_json::from_str(&api_request("PATCH", "/me", "")).unwrap();
        assert_eq!(bad_method["ok"], false);
        let bad_path: Value = serde_json::from_str(&api_request("GET", "https://evil.example/me", "")).unwrap();
        assert_eq!(bad_path["ok"], false);
    }

    #[test]
    fn crash_log_is_written_and_mirrored() {
        init_test_core();
        let res: Value = serde_json::from_str(&write_crash("boom\nline 2".into())).unwrap();
        assert_eq!(res["ok"], true);
        assert_eq!(res["filesOk"], true);
        assert_eq!(res["mirrorOk"], true);
        let read = read_crash();
        assert!(read.contains("boom"));
        let mirror = fs::read_to_string(MIRROR_DIR.get().unwrap().join("last-crash.txt")).unwrap();
        assert!(mirror.contains("line 2"));
        clear_crash();
        assert!(read_crash().is_empty());
    }

    #[test]
    fn settings_round_trip_clamps_values() {
        init_test_core();
        let res: Value = serde_json::from_str(&settings_set(r##"{"glass_opacity":5.0,"amoled_idle":false,"animations":false,"anim_speed":0.75,"cache_limit_mb":1024,"tab_blur_strength":0.62}"##)).unwrap();
        assert_eq!(res["ok"], true);
        let s = &res["settings"];
        assert_eq!(s["animations"], false);
        assert_eq!(s["cache_limit_mb"], 1024);
        assert!((s["tab_blur_strength"].as_f64().unwrap() - 0.62).abs() < 0.001);
        assert!((s["anim_speed"].as_f64().unwrap() - 0.75).abs() < 0.001);
        assert_eq!(s["amoled_idle"], false);
        assert!(s["glass_opacity"].as_f64().unwrap() <= 0.81);
        let bad: Value = serde_json::from_str(&settings_set("not json")).unwrap();
        assert_eq!(bad["ok"], false);
    }

    #[test]
    fn new_appearance_and_lyrics_switches_persist() {
        init_test_core();
        let res: Value = serde_json::from_str(&settings_set(
            r##"{"transparent_glass":true,"translate_lyrics":false,"bpm_pulse":false}"##,
        ))
        .unwrap();
        assert_eq!(res["ok"], true);
        assert_eq!(res["settings"]["transparent_glass"], true);
        assert_eq!(res["settings"]["translate_lyrics"], false);
        assert_eq!(res["settings"]["bpm_pulse"], false);
        let got: Value = serde_json::from_str(&settings_get()).unwrap();
        assert_eq!(got["ok"], true);
        assert_eq!(got["settings"]["transparent_glass"], true);
        assert_eq!(got["settings"]["translate_lyrics"], false);
        assert_eq!(got["settings"]["bpm_pulse"], false);
        let defaults = Settings::default();
        assert!(!defaults.transparent_glass);
        assert!(defaults.translate_lyrics);
        assert!(defaults.bpm_pulse);
    }

    #[test]
    fn translate_reply_aligns_lines_and_rejects_mismatch() {
        let body = r#"[[["Wake up and smile softly at you\n","目覚めてそっと 君に笑って\n",null,null,3],["I dream of you\n","夢を見る\n",null,null,3]],null,"ja",null,null,null,1]"#;
        let (lang, lines) = parse_translate_reply(body, 2).unwrap();
        assert_eq!(lang, "ja");
        assert_eq!(lines, vec!["Wake up and smile softly at you", "I dream of you"]);
        assert!(parse_translate_reply(body, 3).is_none());
        let empty = translate_lines("[]");
        let v: Value = serde_json::from_str(&empty).unwrap();
        assert_eq!(v["ok"], true);
        assert_eq!(v["translated"], false);
        let bad: Value = serde_json::from_str(&translate_lines("not json")).unwrap();
        assert_eq!(bad["ok"], false);
    }

    #[test]
    fn signed_out_session_has_no_tokens() {
        init_test_core();
        let _: Value = serde_json::from_str(&clear_tokens()).unwrap();
        let st: Value = serde_json::from_str(&token_status()).unwrap();
        assert_eq!(st["ok"], true);
        assert_eq!(st["hasAccess"], false);
        assert_eq!(st["hasRefresh"], false);
        assert_eq!(st["access"], "");
        assert_eq!(st["refresh"], "");
    }

    #[test]
    fn legacy_pkce_fields_are_gone_from_settings() {
        init_test_core();
        let snap = settings_snapshot().expect("settings");
        assert!(snap.auto_advance);
        assert!((128..=4096).contains(&snap.cache_limit_mb));
    }

    #[test]
    fn rate_limit_errors_are_friendly() {
        assert_eq!(rate_limit_message(Some(42)), "Spotify is busy. Wait 42 seconds and try again.");
        assert_eq!(rate_limit_message(None), "Spotify is busy. Wait 30 seconds and try again.");
        assert_eq!(rate_limit_message(Some(90)), "Spotify is busy. Wait 1 min 30 s and try again.");
        let body = r#"{"error":{"status":429,"message":"API rate limit exceeded"}}"#;
        assert_eq!(
            spotify_error_message(429, body, Some("120")),
            "Spotify is busy. Wait 2 min and try again."
        );
        assert_eq!(
            spotify_error_message(429, body, None),
            "Spotify is busy. Wait 30 seconds and try again."
        );
        assert_eq!(spotify_error_message(503, "", None), "Spotify is busy. Wait 30 seconds and try again.");
        assert_eq!(spotify_error_message(403, "", None), "Spotify refused this request for your account.");
        assert_eq!(retry_after_secs("PlayPlay license rate-limited; retry in 37s"), Some(37));
        assert_eq!(retry_after_secs("retry-after: 45"), Some(45));
        assert_eq!(retry_after_secs(r#"{"retry_after": 55}"#), Some(55));
        assert_eq!(retry_after_secs("try again in 1m 30s"), Some(90));
        assert_eq!(retry_after_secs("no wait info"), None);
        assert_eq!(playback_retry_secs("PlayPlay license rate-limited; retry in 37s"), Some(37));
        assert_eq!(playback_retry_secs("Playback error: decode"), None);
    }

    #[test]
    fn restored_and_new_settings_survive_a_round_trip() {
        init_test_core();
        let res: Value = serde_json::from_str(&settings_set(
            r##"{"pulse_mode":"custom","custom_color":"#112233","outline_opacity":0.8,"pulse_haptic":true,"weather_shader":true,"weather_type":"rain","weather_direction":"side","weather_speed":9.0,"weather_opacity":0.8,"weather_intensity":0.4,"weather_pile":false,"fx_lightning":false,"fx_sun":false,"fx_moon":false,"fx_fog":false,"weather_song_petals":false,"volume_normalise":true,"offline_mode":true,"discord_app_id":"123456789012345678","tab_home":false,"tab_search":false,"tab_library":false,"backdrop_dim":0.8,"tab_bubble_transparent":true,"resume_last":true,"double_tap_seek":true,"double_tap_seek_seconds":30,"text_size":"large","discord_presence":true,"discord_line_template":"Now playing {song} on Spotify","discord_order":"artist_first","discord_join_words":"-","discord_show_album":true,"discord_show_progress":false,"discord_cover_art":false,"discord_idle_text":"Paused {artist}","double_tap_mini_skip":true,"pause_on_unplug":false}"##,
        ))
        .unwrap();
        assert_eq!(res["ok"], true);
        let s = &res["settings"];
        assert_eq!(s["pulse_mode"], "custom");
        assert_eq!(s["custom_color"], "#112233");
        assert!((s["outline_opacity"].as_f64().unwrap() - 0.8).abs() < 0.001);
        assert_eq!(s["pulse_haptic"], true);
        assert_eq!(s["weather_shader"], true);
        assert_eq!(s["weather_type"], "rain");
        assert_eq!(s["weather_direction"], "side");
        assert_eq!(s["weather_speed"], 2.0);
        assert_eq!(s["weather_pile"], false);
        assert_eq!(s["fx_lightning"], false);
        assert_eq!(s["fx_sun"], false);
        assert_eq!(s["fx_moon"], false);
        assert_eq!(s["fx_fog"], false);
        assert_eq!(s["weather_song_petals"], false);
        assert_eq!(s["volume_normalise"], true);
        assert_eq!(s["offline_mode"], true);
        assert_eq!(s["discord_app_id"], "123456789012345678");
        assert!(s.get("discord_status").is_none());
        // Settings always stays, so one of Home/Search/Library must join it.
        assert_eq!(s["tab_library"], true);
        assert!((s["backdrop_dim"].as_f64().unwrap() - 0.8).abs() < 0.001);
        assert_eq!(s["tab_bubble_transparent"], true);
        assert_eq!(s["resume_last"], true);
        assert_eq!(s["double_tap_seek"], true);
        assert_eq!(s["double_tap_seek_seconds"], 30);
        assert_eq!(s["text_size"], "large");
        assert_eq!(s["discord_presence"], true);
        assert_eq!(s["discord_line_template"], "Now playing {song} on Spotify");
        assert_eq!(s["discord_order"], "artist_first");
        assert_eq!(s["discord_join_words"], "-");
        assert_eq!(s["discord_show_album"], true);
        assert_eq!(s["discord_show_progress"], false);
        assert_eq!(s["discord_cover_art"], false);
        assert_eq!(s["discord_idle_text"], "Paused {artist}");
        assert_eq!(s["double_tap_mini_skip"], true);
        assert_eq!(s["pause_on_unplug"], false);
        let defaults = Settings::default();
        assert_eq!(defaults.pulse_mode, "song");
        assert!(defaults.pulse_haptic);
        assert!(defaults.haptic_strength > 0.85 && defaults.haptic_strength <= 1.0);
        assert!(!defaults.haptic_everywhere);
        assert_eq!(defaults.glass_vfx_mode, "normal");
        assert!(defaults.vfx_bass_rim && defaults.vfx_dock_bounce && defaults.vfx_play_fade && defaults.vfx_color_drift);
        assert!(defaults.accurate_pulses && !defaults.stronger_outlines && defaults.bitchord_bottom_blur && defaults.insane_background);
        assert!(defaults.fx_rain && defaults.fx_moon && defaults.fx_sun && defaults.fx_bubbles && defaults.fx_snow && defaults.fx_lightning && defaults.fx_fog && defaults.fx_wet_glass);
        assert!(defaults.home_visualizer && defaults.home_visualizer_mode == "song" && defaults.home_visualizer_color == "#1ED760");
        assert!(!defaults.bitchord_player && !defaults.bitchord_glass_circle && !defaults.lyrics_centered);
        assert!(!defaults.weather_shader);
        assert_eq!(defaults.weather_type, "off");
        assert!(defaults.weather_pile);
        assert!(!defaults.volume_normalise);
        assert!(defaults.backdrop_dim == 0.5 && !defaults.tab_bubble_transparent && !defaults.resume_last && !defaults.double_tap_seek && defaults.double_tap_seek_seconds == 10 && defaults.text_size == "normal" && !defaults.discord_presence);
        assert!(defaults.discord_line_template == "Listening to {song}" && defaults.discord_order == "song_first" && defaults.discord_join_words == "by" && !defaults.discord_show_album && defaults.discord_show_progress && defaults.discord_cover_art && defaults.discord_idle_text.is_empty() && !defaults.double_tap_mini_skip && defaults.pause_on_unplug);
        assert_eq!(defaults.discord_app_id, DISCORD_DEFAULT_APP_ID);
        // Malformed Discord app id falls back to the public default.
        let mut bad = Settings::default();
        bad.discord_app_id = "abc".into();
        bad.discord_line_template = "  \n\t ".into();
        bad.discord_order = "random".into();
        bad.discord_join_words = "   ".into();
        bad.sanitize();
        assert_eq!(bad.discord_line_template, "Listening to {song}");
        assert_eq!(bad.discord_order, "song_first");
        assert_eq!(bad.discord_join_words, "by");
        assert_eq!(bad.discord_app_id, DISCORD_DEFAULT_APP_ID);
    }

    #[test]
    fn playback_errors_are_friendly_with_a_retry_hint() {
        let msg = playback_error_info("Playback error: http status 429: PlayPlay license rate-limited; retry in 37s");
        assert!(msg.contains("37 seconds"));
        assert!(msg.contains("Retry"));
        let long = playback_error_info("Playback error: http status 429: retry-after: 90");
        assert!(long.contains("1 min 30 s"));
        let first = playback_error_info("PlayPlay license endpoint rate-limited this session; try again in a minute");
        assert!(first.contains("Spotify is busy"));
        assert!(first.contains("30 seconds"));
        assert!(first.contains("Retry"));
        assert!(playback_error_info("Playback error: http status 403: restricted").contains("won't play this track"));
        assert!(playback_error_info("Playback error: http error: dns error").contains("Couldn't reach Spotify"));
        assert!(playback_error_info("Audio output error: boom").contains("Audio output failed"));
        assert!(playback_error_info("Decode error: bad stream").contains("could not be decoded"));
        assert_eq!(playback_error_info("something odd"), "Playback failed. Tap Retry.");
    }

    #[test]
    fn api_cooldown_clears_when_session_changes() {
        set_api_cooldown(120);
        let left = api_cooldown_remaining_secs();
        assert!(left > 0 && left <= 120, "cooldown should be active after a 429, got {left}");
        clear_api_cooldown();
        assert_eq!(api_cooldown_remaining_secs(), 0, "a new or cleared session starts with no wait");
    }

    #[test]
    fn pairing_request_covers_every_required_scope() {
        let requested: Vec<&str> = LOGIN_SCOPES.split_whitespace().collect();
        for scope in REQUIRED_SCOPES {
            assert!(requested.contains(scope), "pairing request is missing scope {scope}");
        }
        assert!(missing_scopes(None).is_empty(), "absent scope line means all requested scopes");
        assert!(missing_scopes(Some(LOGIN_SCOPES)).is_empty());
        assert_eq!(missing_scopes(Some("")).len(), REQUIRED_SCOPES.len(), "an empty grant line grants nothing");
        let missing = missing_scopes(Some("streaming user-top-read"));
        assert!(missing.contains(&"user-read-recently-played".to_string()));
        assert!(missing.contains(&"user-library-read".to_string()));
        assert!(!missing.contains(&"streaming".to_string()));
    }
}
