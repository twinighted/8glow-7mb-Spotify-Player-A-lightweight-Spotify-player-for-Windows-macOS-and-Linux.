//! Rustify Mobile core.
//!
//! Everything that touches Spotify, tokens, lyrics, settings, crash logs and the
//! watchdog lives here. The Kotlin shell only renders the UI and calls these
//! functions through JNI. All network traffic uses HTTPS with certificate
//! checking (rustls + webpki roots).

use base64::Engine;
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jlong, jstring};
use jni::JNIEnv;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::fs;
use std::io::Read;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::{Path, PathBuf};
use std::sync::{Condvar, Mutex, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const VERSION: &str = env!("CARGO_PKG_VERSION");
const API_BASE: &str = "https://api.spotify.com/v1";
const TOKEN_URL: &str = "https://accounts.spotify.com/api/token";
const AUTHORIZE_URL: &str = "https://accounts.spotify.com/authorize";
const LYRICS_URL: &str = "https://lrclib.net/api/get";
const SCOPES: &str = "user-read-private user-read-email user-read-playback-state user-modify-playback-state user-read-currently-playing user-read-recently-played user-top-read user-library-read user-library-modify playlist-read-private playlist-read-collaborative playlist-modify-private playlist-modify-public user-follow-read";
const CRASH_LIMIT: usize = 64 * 1024;
const WATCHDOG_STALL_MS: u64 = 12_000;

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
    access: Option<String>,
    refresh: Option<String>,
    expires_at_ms: i64,
    client_id: String,
    redirect_uri: String,
    pkce_verifier: String,
    pkce_state: String,
    agent: ureq::Agent,
}

impl Core {
    fn new(files: PathBuf) -> Self {
        let settings = load_settings(&files);
        let agent = make_agent(&settings);
        Self {
            files_dir: files,
            settings,
            access: None,
            refresh: None,
            expires_at_ms: 0,
            client_id: String::new(),
            redirect_uri: String::new(),
            pkce_verifier: String::new(),
            pkce_state: String::new(),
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

fn base64_url(data: &[u8]) -> String {
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(data)
}

fn hex(data: &[u8]) -> String {
    let mut s = String::with_capacity(data.len() * 2);
    for b in data {
        s.push_str(&format!("{b:02x}"));
    }
    s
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
        "Rustify Mobile watchdog report\nversion: {VERSION}\ntime: {}\nui stalled for: {} ms\nthreshold: {} ms\ndevice: {}\n\nThe UI thread did not answer its heartbeat. The app may have been frozen. Playback continued on the Spotify device if it was active.\n",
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

fn spotify_error_message(status: u16, body: &str) -> String {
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
        401 => "Spotify session expired. Sign in again.".into(),
        403 => "Spotify denied this request. Premium is needed for playback control.".into(),
        404 => "Spotify could not find this item.".into(),
        429 => "Spotify is busy. Try again in a minute.".into(),
        502 | 503 | 504 => "Spotify is busy. Try again in a minute.".into(),
        _ => format!("Spotify error {status}"),
    }
}

fn apply_token_payload(c: &mut Core, v: &Value) -> Result<(), String> {
    let access = v.get("access_token").and_then(|x| x.as_str()).ok_or("Missing access token")?;
    let expires_in = v.get("expires_in").and_then(|x| x.as_i64()).unwrap_or(3600);
    c.access = Some(access.to_string());
    if let Some(rt) = v.get("refresh_token").and_then(|x| x.as_str()) {
        c.refresh = Some(rt.to_string());
    }
    c.expires_at_ms = now_ms() as i64 + expires_in * 1000;
    Ok(())
}

enum RefreshFailure {
    /// The refresh token is missing, rejected or revoked: sign in again.
    InvalidSession(String),
    /// Network or server trouble: keep the session and try again later.
    Transient(String),
}

fn needs_refresh(access: &Option<String>, expires_at_ms: i64) -> bool {
    if access.as_deref().map_or(true, |a| a.is_empty()) {
        return true;
    }
    let now = now_ms() as i64;
    !(expires_at_ms == 0 || expires_at_ms - now > 30_000)
}

struct CoreSnapshot {
    agent: ureq::Agent,
    proxy_key: String,
    access: Option<String>,
    refresh: Option<String>,
    expires_at_ms: i64,
    client_id: String,
}

fn core_snapshot() -> Result<CoreSnapshot, String> {
    let Some(lock) = core() else {
        return Err("Core is not initialized".into());
    };
    let c = lock.lock().unwrap_or_else(|e| e.into_inner());
    Ok(CoreSnapshot {
        agent: c.agent.clone(),
        proxy_key: c.settings.proxy_key(),
        access: c.access.clone(),
        refresh: c.refresh.clone(),
        expires_at_ms: c.expires_at_ms,
        client_id: c.client_id.clone(),
    })
}

/// Exchanges a refresh token over HTTPS. Must never be called while holding the core lock.
fn refresh_token_blocking(agent: &ureq::Agent, refresh: &str, client_id: &str) -> Result<Value, RefreshFailure> {
    if client_id.is_empty() {
        return Err(RefreshFailure::InvalidSession("Sign in again to refresh the session.".into()));
    }
    let body = format!(
        "grant_type=refresh_token&refresh_token={}&client_id={}",
        url_encode(refresh),
        url_encode(client_id)
    );
    let reply = https_request(
        agent,
        "POST",
        TOKEN_URL,
        &[("Content-Type", "application/x-www-form-urlencoded"), ("Accept", "application/json")],
        Some(&body),
    )
    .map_err(RefreshFailure::Transient)?;
    if reply.status != 200 {
        let message = spotify_error_message(reply.status, &reply.body);
        if matches!(reply.status, 400 | 401 | 403) {
            return Err(RefreshFailure::InvalidSession(message));
        }
        return Err(RefreshFailure::Transient(message));
    }
    serde_json::from_str::<Value>(&reply.body).map_err(|_| RefreshFailure::Transient("Bad token response".into()))
}

fn apply_token_payload_locked(v: &Value) -> Result<(), String> {
    let Some(lock) = core() else {
        return Err("Core is not initialized".into());
    };
    let mut c = lock.lock().unwrap_or_else(|e| e.into_inner());
    apply_token_payload(&mut c, v)
}

/// Clears the session only if it still holds the refresh token that failed, so a slower
/// request cannot wipe a fresh session that another thread just stored. Empty = no refresh token.
fn expire_session_locked(failed_refresh: &str) {
    if let Some(lock) = core() {
        let mut c = lock.lock().unwrap_or_else(|e| e.into_inner());
        let same = match (&c.refresh, failed_refresh.is_empty()) {
            (Some(current), false) => current == failed_refresh,
            _ => true,
        };
        if same {
            c.access = None;
            c.refresh = None;
            c.expires_at_ms = 0;
        }
    }
}

/// Returns a valid access token, refreshing over the network with the given agent and
/// without holding the core lock.
fn valid_access_token_with(agent: &ureq::Agent) -> Result<String, RefreshFailure> {
    let snap = core_snapshot().map_err(RefreshFailure::InvalidSession)?;
    if !needs_refresh(&snap.access, snap.expires_at_ms) {
        if let Some(access) = snap.access {
            if !access.is_empty() {
                return Ok(access);
            }
        }
    }
    let refresh = match snap.refresh {
        Some(r) if !r.is_empty() => r,
        _ => return Err(RefreshFailure::InvalidSession("Not signed in".into())),
    };
    let payload = refresh_token_blocking(agent, &refresh, &snap.client_id)?;
    apply_token_payload_locked(&payload).map_err(RefreshFailure::InvalidSession)?;
    match payload.get("access_token").and_then(|x| x.as_str()) {
        Some(t) if !t.is_empty() => Ok(t.to_string()),
        _ => Err(RefreshFailure::InvalidSession("Bad token response".into())),
    }
}

/// Returns a valid access token using the normal HTTPS agent.
fn valid_access_token() -> Result<String, RefreshFailure> {
    let snap = core_snapshot().map_err(RefreshFailure::InvalidSession)?;
    valid_access_token_with(&snap.agent)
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
            Err(e) => return json!({ "ok": false, "status": 0, "error": e }).to_string(),
        };
        if reply.status == 401 && attempt == 0 {
            // The access token was rejected: refresh once, outside the core lock.
            let fresh = match core_snapshot() {
                Ok(s) => s,
                Err(e) => return err(&e),
            };
            if let Some(current) = fresh.access.clone() {
                if current != token && !needs_refresh(&Some(current.clone()), fresh.expires_at_ms) {
                    // Another request already refreshed the token: retry with it.
                    token = current;
                    continue;
                }
            }
            let refresh = match fresh.refresh {
                Some(r) if !r.is_empty() => r,
                _ => {
                    expire_session_locked("");
                    return json!({ "ok": false, "status": 401, "error": "Spotify session expired. Sign in again." }).to_string();
                }
            };
            match refresh_token_blocking(&fresh.agent, &refresh, &fresh.client_id) {
                Ok(v) => {
                    if let Err(e) = apply_token_payload_locked(&v) {
                        return json!({ "ok": false, "status": 401, "error": e }).to_string();
                    }
                    match v.get("access_token").and_then(|x| x.as_str()) {
                        Some(t) if !t.is_empty() => {
                            token = t.to_string();
                            continue;
                        }
                        _ => return json!({ "ok": false, "status": 401, "error": "Spotify session expired. Sign in again." }).to_string(),
                    }
                }
                Err(RefreshFailure::InvalidSession(e)) => {
                    expire_session_locked(&refresh);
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
        let mut out = json!({
            "ok": false,
            "status": reply.status,
            "error": spotify_error_message(reply.status, &reply.body)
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

/// Quick pause for the sleep timer: short timeouts so the broadcast receiver never waits long.
fn pause_playback() -> String {
    // Short timeouts for both the possible token refresh and the pause call, so the sleep-timer
    // broadcast receiver finishes well inside its time budget even on a stalled network.
    // The user's HTTP proxy setting still applies, like every other request.
    let proxy_key = match core_snapshot() {
        Ok(s) => s.proxy_key,
        Err(e) => return err(&e),
    };
    let quick = make_agent_with(&proxy_key, Duration::from_secs(3), Duration::from_secs(4));
    let token = match valid_access_token_with(&quick) {
        Ok(t) => t,
        Err(e) => return token_error_json(e),
    };
    let auth = format!("Bearer {token}");
    let url = format!("{API_BASE}/me/player/pause");
    let headers = [("Authorization", auth.as_str()), ("Accept", "application/json"), ("App-Platform", "Android")];
    match https_request(&quick, "PUT", &url, &headers, None) {
        Ok(r) if (200..300).contains(&r.status) => json!({ "ok": true, "status": r.status }).to_string(),
        Ok(r) => json!({ "ok": false, "status": r.status, "error": spotify_error_message(r.status, &r.body) }).to_string(),
        Err(e) => json!({ "ok": false, "status": 0, "error": e }).to_string(),
    }
}

// ---------------------------------------------------------------------------
// PKCE login
// ---------------------------------------------------------------------------

fn valid_redirect_uri(uri: &str) -> bool {
    let ok_scheme = uri.starts_with("https://")
        || uri.starts_with("http://127.0.0.1")
        || uri.starts_with("rustifymobile://");
    ok_scheme && uri.len() <= 300 && uri.bytes().all(|b| b >= 0x21 && b < 0x7f)
}

fn create_auth_url(client_id: &str, redirect_uri: &str) -> String {
    let client_id = client_id.trim();
    let redirect_uri = redirect_uri.trim();
    if client_id.len() < 16 || client_id.len() > 64 || !client_id.bytes().all(|b| b.is_ascii_alphanumeric()) {
        return err("Enter a valid Spotify Client ID (32 letters and numbers).");
    }
    if !valid_redirect_uri(redirect_uri) {
        return err("Redirect URI must be https://, http://127.0.0.1 or rustifymobile://callback");
    }
    let verifier = base64_url(&random_bytes(64));
    let challenge = base64_url(&Sha256::digest(verifier.as_bytes()));
    let state = hex(&random_bytes(16));
    let Some(lock) = core() else {
        return err("Core is not initialized");
    };
    {
        let mut c = lock.lock().unwrap_or_else(|e| e.into_inner());
        c.client_id = client_id.to_string();
        c.redirect_uri = redirect_uri.to_string();
        c.pkce_verifier = verifier.clone();
        c.pkce_state = state.clone();
    }
    let url = format!(
        "{AUTHORIZE_URL}?client_id={}&response_type=code&redirect_uri={}&scope={}&state={}&code_challenge_method=S256&code_challenge={}&show_dialog=false",
        url_encode(client_id),
        url_encode(redirect_uri),
        url_encode(SCOPES),
        url_encode(&state),
        url_encode(&challenge)
    );
    json!({ "ok": true, "url": url, "state": state }).to_string()
}

fn complete_login(code: &str, returned_state: &str) -> String {
    let code = code.trim();
    if code.is_empty() || code.len() > 2048 || !code.bytes().all(|b| b >= 0x21 && b < 0x7f) {
        return err("Spotify did not return a login code.");
    }
    let snap = match core_snapshot() {
        Ok(s) => s,
        Err(e) => return err(&e),
    };
    let (redirect_uri, verifier, pkce_state) = {
        let Some(lock) = core() else {
            return err("Core is not initialized");
        };
        let c = lock.lock().unwrap_or_else(|e| e.into_inner());
        (c.redirect_uri.clone(), c.pkce_verifier.clone(), c.pkce_state.clone())
    };
    if snap.client_id.is_empty() || redirect_uri.is_empty() || verifier.is_empty() {
        return err("Start the login again.");
    }
    if returned_state.is_empty() || returned_state != pkce_state {
        return err("Login state did not match. Try again.");
    }
    let clear_pkce = || {
        if let Some(lock) = core() {
            let mut c = lock.lock().unwrap_or_else(|e| e.into_inner());
            c.pkce_verifier.clear();
            c.pkce_state.clear();
        }
    };
    let body = format!(
        "grant_type=authorization_code&code={}&redirect_uri={}&client_id={}&code_verifier={}",
        url_encode(code),
        url_encode(&redirect_uri),
        url_encode(&snap.client_id),
        url_encode(&verifier)
    );
    let reply = match https_request(
        &snap.agent,
        "POST",
        TOKEN_URL,
        &[("Content-Type", "application/x-www-form-urlencoded"), ("Accept", "application/json")],
        Some(&body),
    ) {
        Ok(r) => r,
        Err(e) => {
            clear_pkce();
            return err(&e);
        }
    };
    if reply.status != 200 {
        clear_pkce();
        return err(&spotify_error_message(reply.status, &reply.body));
    }
    let v: Value = match serde_json::from_str(&reply.body) {
        Ok(v) => v,
        Err(_) => {
            clear_pkce();
            return err("Bad token response");
        }
    };
    clear_pkce();
    if let Err(e) = apply_token_payload_locked(&v) {
        return err(&e);
    }
    let (access, refresh, expires_at_ms) = {
        let Some(lock) = core() else {
            return err("Core is not initialized");
        };
        let c = lock.lock().unwrap_or_else(|e| e.into_inner());
        (c.access.clone().unwrap_or_default(), c.refresh.clone().unwrap_or_default(), c.expires_at_ms)
    };
    json!({
        "ok": true,
        "accessToken": access,
        "refreshToken": refresh,
        "expiresAtMs": expires_at_ms,
        "expiresIn": v.get("expires_in").and_then(|x| x.as_i64()).unwrap_or(3600)
    })
    .to_string()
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
        if let Err(e) = write_atomic(&c.files_dir.join("settings.json"), &serde_json::to_string_pretty(&c.settings).unwrap_or_default()) {
            return json!({ "ok": false, "error": e, "settings": c.settings }).to_string();
        }
        json!({ "ok": true, "settings": c.settings }).to_string()
    })
}

fn set_tokens(client_id: &str, access: &str, refresh: &str, expires_at_ms: i64) -> String {
    let client_id = client_id.trim().to_string();
    let access = access.to_string();
    let refresh = refresh.to_string();
    with_core(|c| {
        if !client_id.is_empty() {
            c.client_id = client_id;
        }
        c.access = if access.is_empty() { None } else { Some(access) };
        c.refresh = if refresh.is_empty() { None } else { Some(refresh) };
        c.expires_at_ms = expires_at_ms;
        json!({ "ok": true }).to_string()
    })
}

fn clear_tokens() -> String {
    with_core(|c| {
        c.access = None;
        c.refresh = None;
        c.expires_at_ms = 0;
        c.client_id.clear();
        c.redirect_uri.clear();
        c.pkce_verifier.clear();
        c.pkce_state.clear();
        json!({ "ok": true }).to_string()
    })
}

fn token_status() -> String {
    with_core(|c| {
        json!({
            "hasAccess": c.access.is_some(),
            "hasRefresh": c.refresh.is_some(),
            "expiresAtMs": c.expires_at_ms,
            "clientId": c.client_id,
            "access": c.access.clone().unwrap_or_default(),
            "refresh": c.refresh.clone().unwrap_or_default()
        })
        .to_string()
    })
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
        if CORE.set(Mutex::new(Core::new(files.clone()))).is_err() {
            return err("Core is already initialized");
        }
        let _ = FILES_DIR.set(files.clone());
        let _ = MIRROR_DIR.set(external.clone());
        let _ = DEVICE_INFO.set(device);
        let _ = watch_state();
        start_watchdog();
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
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeSetTokens<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    client_id: JString<'l>,
    access: JString<'l>,
    refresh: JString<'l>,
    expires_at_ms: jlong,
) -> jstring {
    ffi(&mut env, |env| {
        let client_id = jstring_arg(env, &client_id);
        let access = jstring_arg(env, &access);
        let refresh = jstring_arg(env, &refresh);
        set_tokens(&client_id, &access, &refresh, expires_at_ms)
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
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativePausePlayback<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    ffi(&mut env, |_| pause_playback())
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeCreateAuthUrl<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    client_id: JString<'l>,
    redirect_uri: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let client_id = jstring_arg(env, &client_id);
        let redirect_uri = jstring_arg(env, &redirect_uri);
        create_auth_url(&client_id, &redirect_uri)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_twinighted_rustifymobile_core_Native_nativeCompleteLogin<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    code: JString<'l>,
    state: JString<'l>,
) -> jstring {
    ffi(&mut env, |env| {
        let code = jstring_arg(env, &code);
        let state = jstring_arg(env, &state);
        complete_login(&code, &state)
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
    fn token_payload_updates_state() {
        init_test_core();
        let lock = core().unwrap();
        let mut c = lock.lock().unwrap();
        let payload: Value = serde_json::from_str(r#"{"access_token":"abc","refresh_token":"r1","expires_in":3600}"#).unwrap();
        apply_token_payload(&mut c, &payload).unwrap();
        assert_eq!(c.access.as_deref(), Some("abc"));
        assert_eq!(c.refresh.as_deref(), Some("r1"));
        assert!(c.expires_at_ms > now_ms() as i64 + 3_000_000);
        c.access = None;
        c.refresh = None;
        c.expires_at_ms = 0;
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
    fn login_rejects_bad_inputs() {
        init_test_core();
        let bad_id: Value = serde_json::from_str(&create_auth_url("short", "rustifymobile://callback")).unwrap();
        assert_eq!(bad_id["ok"], false);
        let bad_redir: Value = serde_json::from_str(&create_auth_url("0123456789abcdef0123456789abcdef", "ftp://x")).unwrap();
        assert_eq!(bad_redir["ok"], false);
        let good: Value = serde_json::from_str(&create_auth_url("0123456789abcdef0123456789abcdef", "rustifymobile://callback")).unwrap();
        assert_eq!(good["ok"], true);
        let url = good["url"].as_str().unwrap();
        assert!(url.starts_with("https://accounts.spotify.com/authorize?"));
        assert!(url.contains("code_challenge_method=S256"));
        assert!(url.contains("redirect_uri=rustifymobile%3A%2F%2Fcallback"));
        let state_bad: Value = serde_json::from_str(&complete_login("abc", "wrong-state")).unwrap();
        assert_eq!(state_bad["ok"], false);
        let state_empty: Value = serde_json::from_str(&complete_login("abc", "")).unwrap();
        assert_eq!(state_empty["ok"], false);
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
    fn refresh_decision_and_session_restore() {
        init_test_core();
        assert!(needs_refresh(&None, 0));
        assert!(needs_refresh(&Some(String::new()), 0));
        let future = now_ms() as i64 + 3_600_000;
        assert!(!needs_refresh(&Some("a".into()), future));
        assert!(needs_refresh(&Some("a".into()), now_ms() as i64 + 10_000));
        let res: Value = serde_json::from_str(&set_tokens("0123456789abcdef0123456789abcdef", "acc", "ref", future)).unwrap();
        assert_eq!(res["ok"], true);
        let st: Value = serde_json::from_str(&token_status()).unwrap();
        assert_eq!(st["hasAccess"], true);
        assert_eq!(st["clientId"], "0123456789abcdef0123456789abcdef");
        assert_eq!(st["access"], "acc");
        assert_eq!(st["refresh"], "ref");
        // clear_tokens wipes everything, including the client id.
        let _: Value = serde_json::from_str(&clear_tokens()).unwrap();
        let st2: Value = serde_json::from_str(&token_status()).unwrap();
        assert_eq!(st2["hasAccess"], false);
        assert_eq!(st2["clientId"], "");
    }
}
