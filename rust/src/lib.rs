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
use std::io::Read;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::{Path, PathBuf};
use std::sync::{Condvar, Mutex, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

#[cfg(feature = "engine")]
mod engine;

#[cfg(feature = "engine")]
mod data;

mod data_format;

const VERSION: &str = env!("CARGO_PKG_VERSION");
const API_BASE: &str = "https://api.spotify.com/v1";
const LYRICS_URL: &str = "https://lrclib.net/api/get";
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

/// Reads the wait in seconds from a Spotify rate-limit message, for example
/// `PlayPlay license rate-limited; retry in 37s`.
pub(crate) fn retry_after_secs(text: &str) -> Option<u64> {
    let lower = text.to_ascii_lowercase();
    let start = lower.find("retry in ")? + "retry in ".len();
    let digits: String = lower[start..].chars().take_while(|c| c.is_ascii_digit()).collect();
    let secs = digits.parse::<u64>().ok()?;
    (secs > 0).then_some(secs)
}

/// Short, clear message for a Spotify rate limit. Shows the wait when known.
pub(crate) fn rate_limit_message(secs: Option<u64>) -> String {
    match secs {
        Some(s) if s > 0 => format!("Spotify is busy. Wait {s} seconds and try again."),
        _ => "Spotify is busy. Try again in a minute.".into(),
    }
}

/// Turns a raw native player error into a short message so the phone can show
/// a clear notice with a retry.
#[cfg_attr(not(any(test, feature = "engine")), allow(dead_code))]
pub(crate) fn playback_error_info(raw: &str) -> String {
    let lower = raw.to_ascii_lowercase();
    if lower.contains("429") || lower.contains("rate-limit") || lower.contains("rate limit") {
        return match retry_after_secs(raw) {
            Some(s) => format!("Spotify is busy. Wait {s} seconds, then tap Retry."),
            None => "Spotify is busy. Wait a minute, then tap Retry.".into(),
        };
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

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(default)]
pub struct Settings {
    pub amoled_idle: bool,
    pub pulse_mode: String,
    pub custom_color: String,
    pub glass_opacity: f32,
    pub outline_opacity: f32,
    pub smart_shuffle: bool,
    pub auto_advance: bool,
    pub canvas: bool,
    pub custom_css: String,
    pub proxy_type: String,
    pub proxy_host: String,
    pub proxy_port: u16,
    pub download_quality: String,
    pub transparent_glass: bool,
    pub translate_lyrics: bool,
    pub bpm_pulse: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            amoled_idle: true,
            pulse_mode: "song".into(),
            custom_color: "#FF5FA2".into(),
            glass_opacity: 0.22,
            outline_opacity: 0.55,
            smart_shuffle: true,
            auto_advance: true,
            canvas: true,
            custom_css: String::new(),
            proxy_type: "none".into(),
            proxy_host: String::new(),
            proxy_port: 8080,
            download_quality: "auto".into(),
            transparent_glass: false,
            translate_lyrics: true,
            bpm_pulse: true,
        }
    }
}

impl Settings {
    fn sanitize(&mut self) {
        if self.pulse_mode != "song" && self.pulse_mode != "custom" {
            self.pulse_mode = "song".into();
        }
        if !is_hex_color(&self.custom_color) {
            self.custom_color = "#FF5FA2".into();
        }
        if !self.glass_opacity.is_finite() {
            self.glass_opacity = 0.22;
        }
        self.glass_opacity = self.glass_opacity.clamp(0.0, 0.8);
        if !self.outline_opacity.is_finite() {
            self.outline_opacity = 0.55;
        }
        self.outline_opacity = self.outline_opacity.clamp(0.0, 1.0);
        if self.proxy_type != "none" && self.proxy_type != "http" {
            self.proxy_type = "none".into();
        }
        self.proxy_host = self.proxy_host.trim().to_string();
        if self.proxy_host.len() > 255 || !self.proxy_host.bytes().all(|b| b.is_ascii_alphanumeric() || b".-:_[]".contains(&b)) {
            self.proxy_host.clear();
        }
        if self.proxy_host.is_empty() {
            self.proxy_type = "none".into();
        }
        if self.proxy_port == 0 {
            self.proxy_port = 8080;
        }
        if !["auto", "320", "160", "96"].contains(&self.download_quality.as_str()) {
            self.download_quality = "auto".into();
        }
        self.custom_css = self.custom_css.replace('\0', "");
        if self.custom_css.chars().count() > 4096 {
            self.custom_css = self.custom_css.chars().take(4096).collect();
        }
    }

    fn proxy_key(&self) -> String {
        if self.proxy_type == "http" && !self.proxy_host.is_empty() {
            format!("http://{}:{}", self.proxy_host, self.proxy_port)
        } else {
            String::new()
        }
    }
}

fn is_hex_color(s: &str) -> bool {
    let hex = s.strip_prefix('#').unwrap_or("");
    (hex.len() == 6 || hex.len() == 8) && hex.bytes().all(|b| b.is_ascii_hexdigit())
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
        let agent = make_agent(&settings);
        Self {
            files_dir: files,
            settings,
            agent,
        }
    }

    fn rebuild_agent(&mut self) {
        self.agent = make_agent(&self.settings);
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

fn make_agent_with(proxy_key: &str, connect: Duration, total: Duration) -> ureq::Agent {
    let mut builder = ureq::AgentBuilder::new()
        .timeout_connect(connect)
        .timeout(total)
        .user_agent(&format!("RustifyMobile/{VERSION} (Android)"));
    if !proxy_key.is_empty() {
        if let Ok(proxy) = ureq::Proxy::new(proxy_key) {
            builder = builder.proxy(proxy);
        }
    }
    builder.build()
}

fn make_agent(settings: &Settings) -> ureq::Agent {
    make_agent_with(&settings.proxy_key(), Duration::from_secs(10), Duration::from_secs(25))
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

fn random_bytes(len: usize) -> Vec<u8> {
    let mut buf = vec![0u8; len];
    if let Ok(mut f) = fs::File::open("/dev/urandom") {
        if f.read_exact(&mut buf).is_ok() {
            return buf;
        }
    }
    // Fallback: time-seeded SplitMix64 (only used when /dev/urandom is unavailable).
    let mut state = now_ms() ^ (len as u64).rotate_left(17) ^ 0x9E37_79B9_7F4A_7C15;
    for b in buf.iter_mut() {
        state = state.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = state;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        *b = (z ^ (z >> 31)) as u8;
    }
    buf
}

fn random_u64() -> u64 {
    let b = random_bytes(8);
    let mut a = [0u8; 8];
    a.copy_from_slice(&b);
    u64::from_le_bytes(a)
}

struct Rng(u64);

impl Rng {
    fn new() -> Self {
        Self(random_u64() | 1)
    }
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }
    fn below(&mut self, n: usize) -> usize {
        if n == 0 {
            0
        } else {
            (self.next() % n as u64) as usize
        }
    }
}

fn url_encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len() * 2);
    for b in s.as_bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => out.push(*b as char),
            _ => out.push_str(&format!("%{:02X}", b)),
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

fn load_settings(files: &Path) -> Settings {
    let mut settings = Settings::default();
    let path = files.join("settings.json");
    if let Ok(text) = fs::read_to_string(&path) {
        match serde_json::from_str::<Settings>(&text) {
            Ok(mut loaded) => {
                loaded.sanitize();
                return loaded;
            }
            Err(_) => {
                let _ = fs::rename(&path, files.join("settings.corrupt.json"));
            }
        }
    }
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
        let secs = retry_after.and_then(|s| s.trim().parse::<u64>().ok()).filter(|s| *s > 0);
        return rate_limit_message(secs);
    }
    if matches!(status, 502 | 503 | 504) {
        return "Spotify is busy. Try again in a minute.".into();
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

fn fetch_lyrics(artist: &str, title: &str, album: &str, duration_ms: i64) -> String {
    let artist = artist.trim();
    let title = title.trim();
    if title.is_empty() {
        return err("Lyrics unavailable");
    }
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
    let Some(lock) = core() else {
        return err("Core is not initialized");
    };
    let agent = lock.lock().unwrap_or_else(|e| e.into_inner()).agent.clone();
    let reply = match https_request(&agent, "GET", &url, &[("Accept", "application/json")], None) {
        Ok(r) => r,
        Err(e) => return err(&e),
    };
    if reply.status == 404 {
        return json!({ "ok": false, "status": 404, "error": "Lyrics unavailable" }).to_string();
    }
    if reply.status != 200 {
        return json!({ "ok": false, "status": reply.status, "error": "Lyrics unavailable" }).to_string();
    }
    let v: Value = match serde_json::from_str(&reply.body) {
        Ok(v) => v,
        Err(_) => return err("Lyrics unavailable"),
    };
    let synced = v.get("syncedLyrics").and_then(|x| x.as_str()).unwrap_or("").to_string();
    let plain = v.get("plainLyrics").and_then(|x| x.as_str()).unwrap_or("").to_string();
    let instrumental = v.get("instrumental").and_then(|x| x.as_bool()).unwrap_or(false);
    json!({ "ok": true, "synced": synced, "plain": plain, "instrumental": instrumental }).to_string()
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
    let proxy = settings_snapshot().map(|s| s.proxy_key()).unwrap_or_default();
    let agent = make_agent_with(&proxy, Duration::from_secs(4), Duration::from_secs(12));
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
// Smart shuffle
// ---------------------------------------------------------------------------

#[derive(Deserialize)]
struct ShuffleItem {
    #[serde(rename = "u")]
    uri: String,
    #[serde(rename = "a", default)]
    artist: String,
}

fn smart_shuffle(items_json: &str) -> String {
    let mut items: Vec<ShuffleItem> = match serde_json::from_str(items_json) {
        Ok(v) => v,
        Err(_) => return err("Bad shuffle input"),
    };
    if items.len() > 2000 {
        items.truncate(2000);
    }
    let mut rng = Rng::new();
    let n = items.len();
    for i in (1..n).rev() {
        let j = rng.below(i + 1);
        items.swap(i, j);
    }
    // Bucket by artist (case-insensitive). Songs without an artist never clash.
    let mut buckets: Vec<(String, Vec<ShuffleItem>)> = Vec::new();
    for (idx, item) in items.into_iter().enumerate() {
        let key = if item.artist.trim().is_empty() {
            format!("\u{0}solo{idx}")
        } else {
            item.artist.trim().to_lowercase()
        };
        match buckets.iter_mut().find(|(k, _)| *k == key) {
            Some((_, list)) => list.push(item),
            None => buckets.push((key, vec![item])),
        }
    }
    // Greedy pick from the largest bucket that is not the previous artist, so the same
    // artist repeats only when no other song is left.
    let mut ordered: Vec<ShuffleItem> = Vec::with_capacity(n);
    let mut last = String::new();
    for _ in 0..n {
        let mut best: Option<usize> = None;
        for (bi, (key, list)) in buckets.iter().enumerate() {
            if list.is_empty() || *key == last {
                continue;
            }
            if best.map_or(true, |b| list.len() > buckets[b].1.len()) {
                best = Some(bi);
            }
        }
        let bi = match best {
            Some(b) => b,
            None => match buckets.iter().position(|(_, list)| !list.is_empty()) {
                Some(b) => b,
                None => break,
            },
        };
        last = buckets[bi].0.clone();
        if let Some(item) = buckets[bi].1.pop() {
            ordered.push(item);
        }
    }
    let uris: Vec<&str> = ordered.iter().map(|i| i.uri.as_str()).collect();
    json!({ "ok": true, "uris": uris }).to_string()
}

// ---------------------------------------------------------------------------
// Settings entry points
// ---------------------------------------------------------------------------

fn settings_get() -> String {
    with_core(|c| serde_json::to_string(&c.settings).unwrap_or_else(|_| "{}".to_string()))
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
        let changed = next.proxy_key() != c.settings.proxy_key();
        c.settings = next;
        if changed {
            c.rebuild_agent();
        }
        #[cfg(feature = "engine")]
        engine::configure(&c.settings);
        if let Err(e) = write_atomic(&c.files_dir.join("settings.json"), &serde_json::to_string_pretty(&c.settings).unwrap_or_default()) {
            return json!({ "ok": false, "error": e, "settings": c.settings }).to_string();
        }
        json!({ "ok": true, "settings": c.settings }).to_string()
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
                if let (Some(vm_ptr), Some(context_ptr)) = (vm_ptr, context_ptr) {
                    engine::init_android(vm_ptr, context_ptr, token_class_ptr.unwrap_or(std::ptr::null_mut()));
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
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePlayerSetAutoAdvance<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    on: jboolean,
) -> jstring {
    ffi(&mut env, |_| engine_json(|| {
        #[cfg(feature = "engine")]
        {
            engine::set_auto_advance(on != 0)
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
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeCanvasUrl<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    uri: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let uri = jstring_arg(env, &uri);
        engine_json(|| {
            #[cfg(feature = "engine")]
            {
                engine::canvas_url(&uri)
            }
            #[cfg(not(feature = "engine"))]
            {
                err("Playback engine is not built in this build")
            }
        })
    })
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

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeSmartShuffle<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    items: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let items = jstring_arg(env, &items);
        smart_shuffle(&items)
    })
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
    fn settings_defaults_are_safe() {
        let mut s = Settings::default();
        s.pulse_mode = "neon".into();
        s.custom_color = "not-a-colour".into();
        s.glass_opacity = 9.0;
        s.outline_opacity = -3.0;
        s.proxy_type = "socks".into();
        s.proxy_host = "bad host!!".into();
        s.download_quality = "999".into();
        s.custom_css = "x".repeat(10_000);
        s.sanitize();
        assert_eq!(s.pulse_mode, "song");
        assert_eq!(s.custom_color, "#FF5FA2");
        assert!(s.glass_opacity <= 0.8);
        assert!(s.outline_opacity >= 0.0);
        assert_eq!(s.proxy_type, "none");
        assert!(s.proxy_host.is_empty());
        assert_eq!(s.download_quality, "auto");
        assert!(s.custom_css.len() <= 4096);
    }

    #[test]
    fn hex_colour_check() {
        assert!(is_hex_color("#1ED760"));
        assert!(is_hex_color("#80FF1ED7"));
        assert!(!is_hex_color("1ED760"));
        assert!(!is_hex_color("#12345"));
        assert!(!is_hex_color("#GGGGGG"));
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
        let res: Value = serde_json::from_str(&settings_set(r##"{"glass_opacity":5.0,"pulse_mode":"custom","custom_color":"#3DA5FF","amoled_idle":false}"##)).unwrap();
        assert_eq!(res["ok"], true);
        let s = &res["settings"];
        assert_eq!(s["pulse_mode"], "custom");
        assert_eq!(s["custom_color"], "#3DA5FF");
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
        assert_eq!(got["transparent_glass"], true);
        assert_eq!(got["translate_lyrics"], false);
        assert_eq!(got["bpm_pulse"], false);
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
    fn smart_shuffle_keeps_every_song_and_spreads_artists() {
        let input = r#"[
            {"u":"u1","a":"A"},{"u":"u2","a":"A"},{"u":"u3","a":"A"},
            {"u":"u4","a":"B"},{"u":"u5","a":"B"},
            {"u":"u6","a":"C"},{"u":"u7","a":"C"},
            {"u":"u8","a":"D"}
        ]"#;
        for _ in 0..40 {
            let res: Value = serde_json::from_str(&smart_shuffle(input)).unwrap();
            assert_eq!(res["ok"], true);
            let uris: Vec<String> = res["uris"].as_array().unwrap().iter().map(|v| v.as_str().unwrap().to_string()).collect();
            assert_eq!(uris.len(), 8);
            let mut sorted = uris.clone();
            sorted.sort();
            assert_eq!(sorted, vec!["u1", "u2", "u3", "u4", "u5", "u6", "u7", "u8"]);
            // Count same-artist neighbours. With 3 A's among 8 items, at most one AA pair is unavoidable.
            let artist = |u: &str| match u {
                "u1" | "u2" | "u3" => 'A',
                "u4" | "u5" => 'B',
                "u6" | "u7" => 'C',
                _ => 'D',
            };
            let mut adjacent_same = 0;
            for w in uris.windows(2) {
                if artist(&w[0]) == artist(&w[1]) {
                    adjacent_same += 1;
                }
            }
            assert!(adjacent_same <= 1, "too many same-artist neighbours: {:?}", uris);
        }
        let bad: Value = serde_json::from_str(&smart_shuffle("nope")).unwrap();
        assert_eq!(bad["ok"], false);
    }

    #[test]
    fn custom_css_truncates_on_char_boundaries() {
        let mut s = Settings::default();
        s.custom_css = "é".repeat(5000);
        s.sanitize();
        assert_eq!(s.custom_css.chars().count(), 4096);
        let mut s2 = Settings::default();
        let mut css = "a".repeat(4095);
        css.push('é');
        css.push_str("tail");
        s2.custom_css = css;
        s2.sanitize();
        assert_eq!(s2.custom_css.chars().count(), 4096);
        assert!(s2.custom_css.ends_with('é'));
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
        assert_eq!(snap.download_quality, "auto");
    }

    #[test]
    fn rate_limit_errors_are_friendly() {
        assert_eq!(rate_limit_message(Some(42)), "Spotify is busy. Wait 42 seconds and try again.");
        assert_eq!(rate_limit_message(None), "Spotify is busy. Try again in a minute.");
        let body = r#"{"error":{"status":429,"message":"API rate limit exceeded"}}"#;
        assert_eq!(
            spotify_error_message(429, body, Some("120")),
            "Spotify is busy. Wait 120 seconds and try again."
        );
        assert_eq!(
            spotify_error_message(429, body, None),
            "Spotify is busy. Try again in a minute."
        );
        assert_eq!(spotify_error_message(503, "", None), "Spotify is busy. Try again in a minute.");
        assert_eq!(spotify_error_message(403, "", None), "Spotify refused this request for your account.");
        assert_eq!(retry_after_secs("PlayPlay license rate-limited; retry in 37s"), Some(37));
        assert_eq!(retry_after_secs("no wait info"), None);
    }

    #[test]
    fn playback_errors_are_friendly_with_a_retry_hint() {
        let msg = playback_error_info("Playback error: http status 429: PlayPlay license rate-limited; retry in 37s");
        assert!(msg.contains("37 seconds"));
        assert!(msg.contains("Retry"));
        let first = playback_error_info("PlayPlay license endpoint rate-limited this session; try again in a minute");
        assert!(first.contains("Spotify is busy"));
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
