//! On-device Spotify playback engine for Rustify Mobile.
//!
//! Ported from the user's Rustify fork (`crates/rustify-core`, `rustify-audio`,
//! `rustify-player`): device-code browser sign-in, the spclient audio
//! endpoints, PlayPlay license and decryption, Ogg/FLAC decode and the audio
//! sink. The Kotlin shell only sends commands and reads the player snapshot.

use crate::Settings;
use jni::objects::{JClass, JValue};
use jni::sys::jclass;
use serde::Serialize;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};
use std::time::{Instant, SystemTime, UNIX_EPOCH};

use rustify_core::auth::login_rejected;
use rustify_core::catalog::{AlbumRef, ArtistRef, ImageSet, ImageSource, Track};
use rustify_core::client::ApiClient;
use rustify_core::login::{self, DevicePoll};
use rustify_core::spclient::{self, AudioQuality};
use rustify_core::{downloads, AuthSession, AudioCache, SpClient};
use rustify_player::{Player, PlayerCommand, RepeatMode, UpcomingSource, VolumeLevel};

/// First-party desktop client id used by the Rustify fork for the device login
/// flow and the audio endpoints.
const CLIENT_ID: &str = "65b708073fc0480ea92a077233ca87bd";
/// Size cap for the local audio cache (streamed files; pinned downloads live
/// outside this limit in `pinned/`).
const CACHE_BYTES: u64 = 512 * 1024 * 1024;
const MAX_TRACKS: usize = 4000;
const MAX_UPCOMING: usize = 40;

pub enum TokenError {
    Invalid(String),
    Transient(String),
}

struct Inner {
    session: Option<AuthSession>,
    username: Option<String>,
    tokens: (String, String, u64),
    /// Bumped whenever the session is set, cleared or dropped. Late results
    /// from an older session clone check it before they touch the current one.
    generation: u64,
    /// Bumped whenever the token pair changes; lets Kotlin reject stale saves.
    token_seq: u64,
    player: Option<Player>,
    /// True while the player was spawned without a Spotify session for local files only.
    player_local_only: bool,
    originals: HashMap<String, Value>,
    /// Cached JSON for the current track and queue, keyed by playback generation,
    /// track fingerprint and upcoming content hash, so frequent state polls do not rebuild them.
    track_key: Option<(u64, usize, Option<(u32, u64)>)>,
    track_value: Option<Value>,
    upcoming_key: Option<(u64, u64, usize)>,
    upcoming_value: Value,
    foreground: bool,
}

struct Engine {
    rt: tokio::runtime::Runtime,
    inner: Mutex<Inner>,
    cache: AudioCache,
}

static ENGINE: OnceLock<Engine> = OnceLock::new();

struct LoginFlow {
    device_code: String,
    expires_at_ms: u64,
}
static LOGIN: Mutex<Option<LoginFlow>> = Mutex::new(None);

/// Cached JavaVM and TokenBridge class references for the token rotation hook.
static PERSIST_JNI: Mutex<Option<(usize, usize)>> = Mutex::new(None);
/// Cached JavaVM and PlaybackBridge class references for transport-change wakes.
static PLAYBACK_JNI: Mutex<Option<(usize, usize)>> = Mutex::new(None);

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn lock_inner(engine: &Engine) -> std::sync::MutexGuard<'_, Inner> {
    engine.inner.lock().unwrap_or_else(|e| e.into_inner())
}

/// Applies the fixed 160 kbps audio quality, cache limit and auto-advance
/// settings to the engine.
pub fn configure(settings: &Settings) {
    spclient::set_audio_quality(AudioQuality::High);
    if let Some(engine) = ENGINE.get() {
        let limit = u64::from(settings.cache_limit_mb) * 1024 * 1024;
        let cache = engine.cache.clone();
        let inner = lock_inner(engine);
        if let Some(player) = inner.player.as_ref() {
            player.set_auto_advance(settings.auto_advance);
            player.normalize(if settings.volume_normalise {
                Some(VolumeLevel::Normal)
            } else {
                None
            });
        }
        drop(inner);
        // Pruning walks the cache directory, so it runs outside the player lock.
        cache.set_max_bytes(limit);
    }
}

/// Creates the engine runtime and persistent audio cache. Must be called once
/// after `RUSTIFY_DATA_DIR` is set and before any other engine call.
pub fn init(files_dir: &std::path::Path, settings: &Settings) -> Result<(), String> {
    let rt = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .thread_name("rustify-engine")
        .enable_all()
        .build()
        .map_err(|_| "Could not start the playback engine".to_string())?;
    let cache = AudioCache::new(files_dir.join("audio"), CACHE_BYTES);
    let _ = std::fs::create_dir_all(files_dir.join("audio"));
    let engine = Engine {
        rt,
        inner: Mutex::new(Inner {
            session: None,
            username: None,
            tokens: (String::new(), String::new(), 0),
            generation: 0,
            token_seq: 0,
            player: None,
            player_local_only: false,
            originals: HashMap::new(),
            track_key: None,
            track_value: None,
            upcoming_key: None,
            upcoming_value: Value::Array(Vec::new()),
            foreground: true,
        }),
        cache,
    };
    if ENGINE.set(engine).is_err() {
        return Err("The playback engine is already initialized".into());
    }
    rustify_core::auth::set_token_listener(|previous, refresh, access, expires| {
        on_tokens_rotated(previous, refresh, access, expires);
    });
    configure(settings);
    Ok(())
}

/// Hands cpal's Android AAudio backend the JavaVM, the application Context and
/// the Kotlin `TokenBridge` / `PlaybackBridge` classes. Only called from JNI on Android.
#[cfg(target_os = "android")]
pub fn init_android(
    vm: *mut std::ffi::c_void,
    context: *mut std::ffi::c_void,
    token_class: *mut std::ffi::c_void,
    playback_class: *mut std::ffi::c_void,
) {
    if !vm.is_null() && !context.is_null() {
        unsafe { ndk_context::initialize_android_context(vm, context) };
    }
    if let Ok(mut slot) = PERSIST_JNI.lock() {
        *slot = if vm.is_null() || token_class.is_null() {
            None
        } else {
            Some((vm as usize, token_class as usize))
        };
    }
    if let Ok(mut slot) = PLAYBACK_JNI.lock() {
        *slot = if vm.is_null() || playback_class.is_null() {
            None
        } else {
            Some((vm as usize, playback_class as usize))
        };
    }
}

/// Tells the Kotlin shell that the native player changed transport (song,
/// play, pause, seek). Runs on the player thread; Kotlin only posts a refresh.
fn notify_playback_changed() {
    let entry = PLAYBACK_JNI.lock().ok().and_then(|slot| *slot);
    let Some((vm, class)) = entry else { return };
    let vm = unsafe { jni::JavaVM::from_raw(vm as *mut jni::sys::JavaVM) };
    let Ok(vm) = vm else { return };
    let Ok(mut guard) = vm.attach_current_thread() else { return };
    let env = &mut *guard;
    let class = unsafe { JClass::from_raw(class as jclass) };
    if env.call_static_method(class, "onPlaybackChanged", "()V", &[]).is_err() {
        let _ = env.exception_clear();
    }
}

fn on_tokens_rotated(previous_refresh: &str, refresh: &str, access: &str, expires_at_ms: u64) {
    let Some(engine) = ENGINE.get() else { return };
    let mut inner = lock_inner(engine);
    // Only the session that owns this refresh token may update or persist it.
    // A late refresh from a signed-out or replaced session is dropped.
    if inner.session.is_none() || inner.tokens.1 != previous_refresh {
        return;
    }
    inner.token_seq = inner.token_seq.wrapping_add(1);
    let seq = inner.token_seq;
    inner.tokens = (access.to_string(), refresh.to_string(), expires_at_ms);
    // Persist while holding the lock so sign-out (clear_session) cannot return
    // before an in-flight save finishes; Kotlin then clears the store last.
    persist_tokens_to_kotlin(refresh, access, expires_at_ms, seq);
}

/// Writes a rotated refresh token to the Android Keystore store right away,
/// so the session survives the app being killed later.
fn persist_tokens_to_kotlin(refresh: &str, access: &str, expires_at_ms: u64, seq: u64) {
    let entry = PERSIST_JNI.lock().ok().and_then(|slot| *slot);
    let Some((vm, class)) = entry else { return };
    let vm = unsafe { jni::JavaVM::from_raw(vm as *mut jni::sys::JavaVM) };
    let Ok(vm) = vm else { return };
    let Ok(mut guard) = vm.attach_current_thread() else { return };
    let env = &mut *guard;
    let Ok(jaccess) = env.new_string(access) else { return };
    let Ok(jrefresh) = env.new_string(refresh) else { return };
    let class = unsafe { JClass::from_raw(class as jclass) };
    let result = env.call_static_method(
        class,
        "persist",
        "(Ljava/lang/String;Ljava/lang/String;JJ)V",
        &[
            JValue::Object(&jaccess),
            JValue::Object(&jrefresh),
            JValue::Long(expires_at_ms.min(i64::MAX as u64) as i64),
            JValue::Long(seq.min(i64::MAX as u64) as i64),
        ],
    );
    if result.is_err() {
        let _ = env.exception_clear();
    }
}

fn friendly_error(e: &rustify_core::SpotifyError) -> String {
    let text = e.to_string();
    if text.contains("http status 429") || text.contains("rate-limited") {
        crate::rate_limit_message(crate::retry_after_secs(&text))
    } else if text.contains("http status 403") {
        "Spotify refused this request for your account.".into()
    } else if text.contains("http status 401") {
        "Spotify session expired. Sign in again.".into()
    } else if text.contains("http error") {
        "Couldn't reach Spotify. Check your connection.".into()
    } else if text.contains("no access token") {
        "Not signed in.".into()
    } else {
        "Spotify could not play this track right now. Try again.".into()
    }
}

fn session_error(e: &rustify_core::SpotifyError) -> TokenError {
    if login_rejected(e) {
        TokenError::Invalid("Spotify session expired. Sign in again.".into())
    } else if e.to_string().contains("no access token") {
        TokenError::Invalid("Not signed in.".into())
    } else {
        TokenError::Transient(friendly_error(e))
    }
}

/// Forgets the session only if it is still the one that failed. A stale
/// refresh failure from a replaced or signed-out session is ignored.
fn drop_session_if(engine: &Engine, generation: u64) {
    let player = {
        let mut inner = lock_inner(engine);
        if inner.generation != generation {
            return;
        }
        inner.generation = inner.generation.wrapping_add(1);
        inner.token_seq = inner.token_seq.wrapping_add(1);
        inner.session = None;
        inner.username = None;
        inner.tokens = (String::new(), String::new(), 0);
        inner.originals.clear();
        inner.player.take()
    };
    if let Some(player) = player {
        player.stop();
    }
}

fn tokens_rotated_status(engine: &Engine) -> String {
    let inner = lock_inner(engine);
    let active = inner.session.is_some();
    let (access, refresh, expires_at_ms) = inner.tokens.clone();
    json!({
        "ok": true,
        "active": active,
        "hasAccess": active && !access.is_empty(),
        "hasRefresh": active && !refresh.is_empty(),
        "access": access,
        "refresh": refresh,
        "expiresAtMs": expires_at_ms,
        "tokenSeq": inner.token_seq,
        "clientId": CLIENT_ID,
        "username": inner.username.clone().unwrap_or_default(),
    })
    .to_string()
}

/// Starts the browser device login. Returns the code to type on
/// `https://spotify.com/pair` and the ready-made browser link.
pub fn login_start() -> String {
    let Some(engine) = ENGINE.get() else {
        return crate::err("Playback engine is not ready");
    };
    match engine.rt.block_on(login::start_device_login(crate::LOGIN_SCOPES)) {
        Ok(code) => {
            let expires_in = code.expires_in.clamp(60, 3600);
            let interval = code.interval.clamp(1, 60);
            if let Ok(mut slot) = LOGIN.lock() {
                *slot = Some(LoginFlow {
                    device_code: code.device_code.clone(),
                    expires_at_ms: now_ms().saturating_add(expires_in.saturating_mul(1000)),
                });
            }
            let url = if code.verification_uri_complete.is_empty() {
                code.verification_uri.clone()
            } else {
                code.verification_uri_complete.clone()
            };
            json!({
                "ok": true,
                "userCode": code.user_code,
                "verificationUri": code.verification_uri,
                "url": url,
                "expiresIn": expires_in,
                "interval": interval,
            })
            .to_string()
        }
        Err(e) => crate::err(&friendly_error(&e)),
    }
}

/// Polls the token endpoint once for the current device login.
pub fn login_poll() -> String {
    let Some(engine) = ENGINE.get() else {
        return crate::err("Playback engine is not ready");
    };
    let flow = match LOGIN.lock() {
        Ok(slot) => match slot.as_ref() {
            Some(flow) => (flow.device_code.clone(), flow.expires_at_ms),
            None => return crate::err("Start sign-in again."),
        },
        Err(_) => return crate::err("Start sign-in again."),
    };
    if now_ms() >= flow.1 {
        clear_login_flow();
        return json!({ "ok": true, "status": "expired" }).to_string();
    }
    match engine.rt.block_on(login::poll_device_token(&flow.0)) {
        Ok(DevicePoll::Pending) => json!({ "ok": true, "status": "pending" }).to_string(),
        Ok(DevicePoll::SlowDown) => json!({ "ok": true, "status": "slow_down" }).to_string(),
        Ok(DevicePoll::Expired) => {
            clear_login_flow();
            json!({ "ok": true, "status": "expired" }).to_string()
        }
        Ok(DevicePoll::Denied) => {
            clear_login_flow();
            json!({ "ok": true, "status": "denied" }).to_string()
        }
        Ok(DevicePoll::Approved(mut session)) => {
            clear_login_flow();
            // Spotify lists the scopes it really granted on the token response.
            // Without the data and playback scopes the signed-in screens cannot
            // load the library or play music, so stop here with a clear reason.
            let granted = session.scope.as_deref();
            let missing = crate::missing_scopes(granted);
            if !missing.is_empty() {
                return json!({
                    "ok": true,
                    "status": "scope_missing",
                    "missingScopes": missing,
                })
                .to_string();
            }
            if session.username.is_none() {
                session.username = engine
                    .rt
                    .block_on(fetch_username_for_token(&session.access_token));
            }
            let username = session.username.clone().unwrap_or_default();
            let configured = set_session(
                &session.access_token,
                &session.refresh_token,
                session.expires_at_ms.min(i64::MAX as u64) as i64,
                &username,
            );
            if !configured.starts_with("{\"ok\":true") {
                return configured;
            }
            let expires_at_ms = session.expires_at_ms.min(i64::MAX as u64);
            json!({
                "ok": true,
                "status": "approved",
                "accessToken": session.access_token,
                "refreshToken": session.refresh_token,
                "expiresAtMs": expires_at_ms,
                "username": username,
                "missingScopes": missing,
            })
            .to_string()
        }
        Err(e) if login::poll_retryable(&e) => json!({ "ok": true, "status": "pending" }).to_string(),
        Err(e) => crate::err(&friendly_error(&e)),
    }
}

fn clear_login_flow() {
    if let Ok(mut slot) = LOGIN.lock() {
        *slot = None;
    }
}

/// Creates the playback session from tokens kept in the Android Keystore.
pub fn set_session(access: &str, refresh: &str, expires_at_ms: i64, username: &str) -> String {
    let Some(engine) = ENGINE.get() else {
        return crate::err("Playback engine is not ready");
    };
    let access = access.trim();
    let refresh = refresh.trim();
    if access.is_empty() && refresh.is_empty() {
        return crate::err("No Spotify session tokens.");
    }
    if access.len() > 8192 || refresh.len() > 8192 {
        return crate::err("Invalid Spotify session tokens.");
    }
    let expires = expires_at_ms.max(0) as u64;
    let username = {
        let u = username.trim();
        if u.is_empty() { None } else { Some(u.chars().take(200).collect::<String>()) }
    };
    let session = AuthSession::from_stored(access, refresh, expires, username.clone());
    // Swap the session and take the old player under one lock, so no play
    // command can spawn a player from the old session in between.
    let old_player = {
        let mut inner = lock_inner(engine);
        inner.originals.clear();
        let old = inner.player.take();
        inner.generation = inner.generation.wrapping_add(1);
        inner.token_seq = inner.token_seq.wrapping_add(1);
        inner.session = Some(session);
        inner.username = username;
        inner.tokens = (access.to_string(), refresh.to_string(), expires);
        old
    };
    if let Some(player) = old_player {
        player.stop();
    }
    crate::clear_api_cooldown();
    json!({ "ok": true }).to_string()
}

/// Stops playback and forgets the in-memory session (sign out).
pub fn clear_session() -> String {
    if let Some(engine) = ENGINE.get() {
        let player = {
            let mut inner = lock_inner(engine);
            inner.generation = inner.generation.wrapping_add(1);
            inner.token_seq = inner.token_seq.wrapping_add(1);
            inner.session = None;
            inner.username = None;
            inner.tokens = (String::new(), String::new(), 0);
            inner.originals.clear();
            inner.player.take()
        };
        if let Some(player) = player {
            player.stop();
        }
    }
    clear_login_flow();
    crate::clear_api_cooldown();
    json!({ "ok": true }).to_string()
}

pub fn token_status() -> String {
    match ENGINE.get() {
        Some(engine) => tokens_rotated_status(engine),
        None => json!({
            "ok": true,
            "active": false,
            "hasAccess": false,
            "hasRefresh": false,
            "access": "",
            "refresh": "",
            "expiresAtMs": 0,
            "tokenSeq": 0,
            "clientId": CLIENT_ID,
            "username": "",
        })
        .to_string(),
    }
}

fn engine_session(engine: &Engine) -> Option<(AuthSession, u64)> {
    let inner = lock_inner(engine);
    inner.session.clone().map(|session| (session, inner.generation))
}

/// What the catalog data layer needs from the signed-in engine.
pub struct DataContext {
    pub handle: tokio::runtime::Handle,
    pub session: AuthSession,
    pub generation: u64,
    pub username: String,
}

pub fn data_context() -> Option<DataContext> {
    let engine = ENGINE.get()?;
    // One lock scope so session, generation and username always match.
    let (session, generation, username) = {
        let inner = lock_inner(engine);
        let session = inner.session.clone()?;
        (session, inner.generation, inner.username.clone().unwrap_or_default())
    };
    Some(DataContext {
        handle: engine.rt.handle().clone(),
        session,
        generation,
        username,
    })
}

/// Drops the session only if it is still the generation that failed auth.
pub fn drop_session_generation(generation: u64) {
    if let Some(engine) = ENGINE.get() {
        drop_session_if(engine, generation);
    }
}

/// Reads the account name without calling the public Web API: that host rate-limits
/// the desktop pairing client, while the spclient Liked Songs playlist carries the
/// owner name. The GraphQL profile is the fallback.
async fn fetch_username_for_token(token: &str) -> Option<String> {
    let api = ApiClient::new(token);
    let sp = SpClient::new(api.clone());
    if let Ok(v) = sp.playlist_v2_json("37i9dQZF1F5p3rmiWPIYgZ").await {
        if let Some(user) = v
            .get("ownerUsername")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty())
        {
            return Some(user.to_string());
        }
    }
    rustify_core::actions::load_profile(&api)
        .await
        .ok()
        .and_then(|p| {
            if !p.username.is_empty() {
                Some(p.username)
            } else if !p.display_name.is_empty() {
                Some(p.display_name)
            } else {
                None
            }
        })
}

fn store_access_token(engine: &Engine, generation: u64, token: &str) -> bool {
    let mut inner = lock_inner(engine);
    if inner.generation != generation || inner.session.is_none() {
        return false;
    }
    inner.tokens.0 = token.to_string();
    true
}

fn handle_token_error(engine: &Engine, generation: u64, e: rustify_core::SpotifyError) -> TokenError {
    match session_error(&e) {
        TokenError::Invalid(message) => {
            drop_session_if(engine, generation);
            TokenError::Invalid(message)
        }
        TokenError::Transient(message) => TokenError::Transient(message),
    }
}

/// Reports token refresh timing to the Kotlin logger without exposing any token value.
#[cfg(target_os = "android")]
fn notify_token_refresh(started_wall_ms: u64, duration_ms: u64, ok: bool) {
    let entry = PERSIST_JNI.lock().ok().and_then(|slot| *slot);
    let Some((vm, class)) = entry else { return };
    let vm = unsafe { jni::JavaVM::from_raw(vm as *mut jni::sys::JavaVM) };
    let Ok(vm) = vm else { return };
    let Ok(mut guard) = vm.attach_current_thread() else { return };
    let env = &mut *guard;
    let class = unsafe { JClass::from_raw(class as jclass) };
    let result = env.call_static_method(
        class,
        "refreshResult",
        "(JJZ)V",
        &[
            JValue::Long(started_wall_ms.min(i64::MAX as u64) as i64),
            JValue::Long(duration_ms.min(i64::MAX as u64) as i64),
            JValue::Bool(if ok { 1 } else { 0 }),
        ],
    );
    if result.is_err() {
        let _ = env.exception_clear();
    }
}

#[cfg(not(target_os = "android"))]
fn notify_token_refresh(_started_wall_ms: u64, _duration_ms: u64, _ok: bool) {}

/// Returns a valid access token for our Web API proxy. AuthSession refreshes
/// and rotates the token as needed; rotation is mirrored to the Keystore.
pub fn access_token() -> Result<String, TokenError> {
    let engine = ENGINE.get().ok_or_else(|| TokenError::Transient("Playback engine is not ready".into()))?;
    let (session, generation) = engine_session(engine).ok_or_else(|| TokenError::Invalid("Not signed in".into()))?;
    let started_wall_ms = now_ms();
    let started = Instant::now();
    let seq_before = lock_inner(engine).token_seq;
    let result = engine.rt.block_on(session.token());
    let duration_ms = started.elapsed().as_millis() as u64;
    let seq_after = lock_inner(engine).token_seq;
    if result.is_err() || seq_after != seq_before {
        notify_token_refresh(started_wall_ms, duration_ms, result.is_ok());
    }
    match result {
        Ok(token) if !token.is_empty() => {
            if store_access_token(engine, generation, &token) {
                Ok(token)
            } else {
                Err(TokenError::Invalid("Not signed in.".into()))
            }
        }
        Ok(_) => {
            drop_session_if(engine, generation);
            Err(TokenError::Invalid("Spotify session expired. Sign in again.".into()))
        }
        Err(e) => Err(handle_token_error(engine, generation, e)),
    }
}

/// Refreshes once after Spotify answered 401 with `failed_token`.
pub fn refresh_after_unauthorized(failed_token: &str) -> Result<String, TokenError> {
    let engine = ENGINE.get().ok_or_else(|| TokenError::Transient("Playback engine is not ready".into()))?;
    let (session, generation) = engine_session(engine).ok_or_else(|| TokenError::Invalid("Not signed in".into()))?;
    let started_wall_ms = now_ms();
    let started = Instant::now();
    let result = engine.rt.block_on(session.refresh_after_unauthorized(failed_token));
    let duration_ms = started.elapsed().as_millis() as u64;
    notify_token_refresh(started_wall_ms, duration_ms, result.is_ok());
    match result {
        Ok(token) if !token.is_empty() => {
            if store_access_token(engine, generation, &token) {
                Ok(token)
            } else {
                Err(TokenError::Invalid("Not signed in.".into()))
            }
        }
        Ok(_) => {
            drop_session_if(engine, generation);
            Err(TokenError::Invalid("Spotify session expired. Sign in again.".into()))
        }
        Err(e) => Err(handle_token_error(engine, generation, e)),
    }
}

/// Creates the on-device player during the splash so the first tap has no
/// engine start-up delay. Does nothing when already warm or signed out.
pub fn warm() -> String {
    let Some(engine) = ENGINE.get() else {
        return crate::err("Playback engine is not ready");
    };
    match ensure_player(engine) {
        Ok(()) => json!({ "ok": true }).to_string(),
        Err(e) => crate::err(&e),
    }
}

pub fn set_foreground(foreground: bool) {
    if let Some(engine) = ENGINE.get() {
        let mut inner = lock_inner(engine);
        inner.foreground = foreground;
        if let Some(player) = inner.player.as_ref() {
            player.set_foreground(foreground);
        }
    }
}

fn ensure_player(engine: &Engine) -> Result<(), String> {
    let mut inner = lock_inner(engine);
    let has_session = inner.session.is_some();
    if inner.player.is_some() {
        // A local-only player is replaced as soon as a real Spotify session is available.
        if !has_session || !inner.player_local_only {
            return Ok(());
        }
        if let Some(old) = inner.player.take() {
            old.stop();
        }
    }
    let (session, local_only) = match inner.session.clone() {
        Some(session) => (session, false),
        // Local files need no Spotify login. The loader is only used for streamed tracks.
        None => (AuthSession::from_stored("", "", u64::MAX, None), true),
    };
    let settings = crate::settings_snapshot().unwrap_or_default();
    let player = Player::spawn_with(session, engine.cache.clone());
    player.on_playback_change(notify_playback_changed);
    player.set_autoplay(false);
    player.set_shuffle(false);
    player.set_auto_advance(settings.auto_advance);
    player.normalize(if settings.volume_normalise {
        Some(VolumeLevel::Normal)
    } else {
        None
    });
    player.set_foreground(inner.foreground);
    inner.player = Some(player);
    inner.player_local_only = local_only;
    Ok(())
}

fn valid_track_uri(uri: &str) -> bool {
    if rustify_core::local_files::is_local_uri(uri) {
        return uri.len() <= 2048;
    }
    let Some(rest) = uri.strip_prefix("spotify:track:") else { return false };
    !rest.is_empty()
        && uri.len() <= 96
        && rest.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

fn parse_track_meta(v: &Value) -> Option<Track> {
    let uri = v.get("uri").and_then(Value::as_str)?.trim();
    if !valid_track_uri(uri) {
        return None;
    }
    let title = v.get("title").and_then(Value::as_str).unwrap_or("").trim();
    if title.is_empty() {
        return None;
    }
    let artist_names = v.get("artist").and_then(Value::as_str).unwrap_or("").trim().to_string();
    let artists = artist_names
        .split(',')
        .map(str::trim)
        .filter(|name| !name.is_empty())
        .map(|name| ArtistRef { uri: String::new(), name: name.to_string() })
        .collect();
    let album_name = v.get("album").and_then(Value::as_str).unwrap_or("").trim().to_string();
    let album = if album_name.is_empty() {
        None
    } else {
        Some(AlbumRef { uri: String::new(), name: album_name })
    };
    let art_url = v.get("artUrl").and_then(Value::as_str).unwrap_or("").trim().to_string();
    let art = if art_url.is_empty() {
        ImageSet::default()
    } else {
        ImageSet {
            sources: vec![ImageSource { url: art_url, width: None, height: None }],
        }
    };
    let duration_ms = v.get("durationMs").and_then(Value::as_u64).unwrap_or(0).min(24 * 60 * 60 * 1000);
    Some(Track {
        uri: uri.to_string(),
        title: title.chars().take(300).collect(),
        artists,
        artist_names: artist_names.chars().take(300).collect(),
        album,
        duration_ms,
        art,
        color: None,
        playable: true,
        explicit: v.get("explicit").and_then(Value::as_bool).unwrap_or(false),
        track_number: 0,
        disc_number: 0,
        playcount: None,
        added_at: String::new(),
        narration: None,
    })
}

fn parse_play_tracks(tracks_json: &str) -> Result<(Vec<Track>, Vec<(String, Value)>), String> {
    let value: Value = serde_json::from_str(tracks_json).map_err(|_| "Bad track list.".to_string())?;
    let array = value.as_array().ok_or_else(|| "Bad track list.".to_string())?;
    if array.len() > MAX_TRACKS {
        return Err("Too many tracks in the queue.".into());
    }
    let mut tracks = Vec::with_capacity(array.len());
    let mut originals = Vec::new();
    for item in array {
        if let Some(track) = parse_track_meta(item) {
            originals.push((track.uri.clone(), item.clone()));
            tracks.push(track);
        }
    }
    if tracks.is_empty() {
        return Err("No playable tracks here.".into());
    }
    Ok((tracks, originals))
}

fn track_json(track: &Track, originals: &HashMap<String, Value>) -> Value {
    if let Some(original) = originals.get(&track.uri) {
        return original.clone();
    }
    let id = track.uri.strip_prefix("spotify:track:").unwrap_or(&track.uri);
    let artist = if track.artist_names.trim().is_empty() {
        track.artists.iter().map(|a| a.name.as_str()).collect::<Vec<_>>().join(", ")
    } else {
        track.artist_names.clone()
    };
    json!({
        "id": id,
        "uri": track.uri,
        "title": track.title,
        "artist": artist,
        "artistId": "",
        "album": track.album.as_ref().map(|a| a.name.clone()).unwrap_or_default(),
        "albumId": "",
        "artUrl": track.art.pick(640).unwrap_or_default(),
        "durationMs": track.duration_ms,
        "explicit": track.explicit,
        "colorHex": Value::Null,
    })
}

fn repeat_name(repeat: RepeatMode) -> &'static str {
    match repeat {
        RepeatMode::Off => "off",
        RepeatMode::Context => "context",
        RepeatMode::Track => "track",
    }
}

/// Plays a list of tracks inside the native player. `tracks_json` is the
/// Kotlin track model (one JSON object per track).
pub fn play_context(tracks_json: &str, start: i64, label: &str, context_uri: &str) -> String {
    let Some(engine) = ENGINE.get() else {
        return crate::err("Playback engine is not ready");
    };
    let (tracks, originals) = match parse_play_tracks(tracks_json) {
        Ok(parsed) => parsed,
        Err(e) => return crate::err(&e),
    };
    let needs_stream = tracks.iter().any(|t| !rustify_core::local_files::is_local_uri(&t.uri));
    if needs_stream && lock_inner(engine).session.is_none() {
        return crate::err("Sign in with Spotify first.");
    }
    if ensure_player(engine).is_err() {
        return crate::err("Sign in with Spotify first.");
    }
    let start = if start < 0 { 0 } else { (start as usize).min(tracks.len() - 1) };
    let label: String = label.trim().chars().take(200).collect();
    let context_uri = context_uri.trim();
    let context_uri = if context_uri.starts_with("spotify:") && context_uri.len() <= 300 {
        context_uri.to_string()
    } else {
        "spotify:collection:local".to_string()
    };
    let settings = crate::settings_snapshot().unwrap_or_default();
    {
        let mut inner = lock_inner(engine);
        if inner.originals.len() + originals.len() > 2000 {
            inner.originals.clear();
        }
        for (uri, original) in originals {
            inner.originals.insert(uri, original);
        }
        if let Some(player) = inner.player.as_ref() {
            player.set_auto_advance(settings.auto_advance);
            player.set_autoplay(false);
            player.play_context(label, context_uri, tracks, start);
        }
    }
    json!({ "ok": true }).to_string()
}

fn with_player(f: impl FnOnce(&Player) -> Result<(), String>) -> String {
    let Some(engine) = ENGINE.get() else {
        return crate::err("Playback engine is not ready");
    };
    let inner = lock_inner(engine);
    match inner.player.as_ref() {
        Some(player) => match f(player) {
            Ok(()) => json!({ "ok": true }).to_string(),
            Err(e) => crate::err(&e),
        },
        None => crate::err("Nothing is playing yet."),
    }
}

pub fn set_paused(paused: bool) -> String {
    with_player(|p| {
        p.send(PlayerCommand::SetPaused(paused));
        Ok(())
    })
}

pub fn next() -> String {
    with_player(|p| {
        p.send(PlayerCommand::Next);
        Ok(())
    })
}

pub fn previous() -> String {
    with_player(|p| {
        p.send(PlayerCommand::Previous);
        Ok(())
    })
}

pub fn seek(position_ms: i64) -> String {
    let position_ms = position_ms.max(0) as u64;
    with_player(|p| {
        p.send(PlayerCommand::SeekMs(position_ms));
        Ok(())
    })
}

pub fn set_volume(volume: f32) -> String {
    let volume = if volume.is_finite() { volume.clamp(0.0, 1.0) } else { 0.8 };
    with_player(|p| {
        p.send(PlayerCommand::SetVolume(volume));
        Ok(())
    })
}

pub fn set_shuffle(on: bool) -> String {
    with_player(|p| {
        p.set_shuffle(on);
        Ok(())
    })
}

pub fn set_repeat(mode: &str) -> String {
    let repeat = match mode.trim() {
        "context" => RepeatMode::Context,
        "track" => RepeatMode::Track,
        "off" => RepeatMode::Off,
        _ => return crate::err("Unknown repeat mode."),
    };
    with_player(|p| {
        p.set_repeat(repeat);
        Ok(())
    })
}

/// Turns Spotify track loudness matching on or off for the running player.
pub fn set_normalize(on: bool) -> String {
    with_player(|p| {
        p.normalize(if on { Some(VolumeLevel::Normal) } else { None });
        Ok(())
    })
}

/// Lightweight playback levels for fast visual ticks: tempo, beat phase and
/// three-band energy only. Uses the same lock as `state()` but builds no queue JSON.
pub fn levels() -> String {
    let Some(engine) = ENGINE.get() else {
        return json!({ "ok": true, "active": false }).to_string();
    };
    let inner = lock_inner(engine);
    let Some(player) = inner.player.as_ref() else {
        return json!({ "ok": true, "active": false }).to_string();
    };
    let snap = player.snapshot();
    json!({
        "ok": true,
        "active": true,
        "bpm": snap.bpm,
        "bass": snap.bass,
        "mid": snap.mid,
        "treble": snap.treble,
        "beatPhaseMs": snap.beat_phase_ms,
    })
    .to_string()
}

/// Whole-track pulse timing map for the current song. A few KB of plain text,
/// empty until the first-play scan finishes.
pub fn timing_map() -> String {
    let Some(engine) = ENGINE.get() else {
        return json!({ "ok": true, "ready": false, "map": "" }).to_string();
    };
    let inner = lock_inner(engine);
    let Some(player) = inner.player.as_ref() else {
        return json!({ "ok": true, "ready": false, "map": "" }).to_string();
    };
    match player.timing_map_text() {
        Some(map) => json!({ "ok": true, "ready": true, "map": map }).to_string(),
        None => json!({ "ok": true, "ready": false, "map": "" }).to_string(),
    }
}

#[derive(Serialize)]
struct StateReply<'a> {
    ok: bool,
    active: bool,
    playing: bool,
    paused: bool,
    #[serde(rename = "isPlaying")]
    is_playing: bool,
    #[serde(rename = "audioLoading")]
    audio_loading: bool,
    #[serde(rename = "positionMs")]
    position_ms: u64,
    #[serde(rename = "durationMs")]
    duration_ms: u64,
    volume: f32,
    shuffle: bool,
    repeat: &'static str,
    #[serde(rename = "contextUri")]
    context_uri: &'a str,
    #[serde(rename = "contextLabel")]
    context_label: &'a str,
    error: Option<&'a str>,
    #[serde(rename = "retryAfterSecs")]
    retry_after_secs: Option<u64>,
    #[serde(rename = "errorSerial")]
    error_serial: u64,
    #[serde(rename = "finishedSerial")]
    finished_serial: u64,
    #[serde(rename = "queueEndSerial")]
    queue_end_serial: u64,
    #[serde(rename = "emptyNextSerial")]
    empty_next_serial: u64,
    #[serde(rename = "autoAdvance")]
    auto_advance: bool,
    #[serde(rename = "audioBackend")]
    audio_backend: &'a str,
    #[serde(rename = "formatLabel")]
    format_label: &'a str,
    bpm: f32,
    bass: f32,
    mid: f32,
    treble: f32,
    #[serde(rename = "beatPhaseMs")]
    beat_phase_ms: f32,
    #[serde(rename = "loudnessLufs")]
    loudness_lufs: Option<f32>,
    #[serde(rename = "peakDb")]
    peak_db: Option<f32>,
    #[serde(rename = "audioLoadSource")]
    audio_load_source: &'static str,
    #[serde(rename = "audioLoadCacheMs")]
    audio_load_cache_ms: u64,
    #[serde(rename = "audioLoadNetworkMs")]
    audio_load_network_ms: u64,
    #[serde(rename = "playbackGeneration")]
    playback_generation: u64,
    track: Option<&'a Value>,
    upcoming: &'a Value,
}

/// Content hash of the visible upcoming rows, so queue moves and undo always
/// invalidate the cached JSON even when the Arc address is reused.
fn upcoming_signature(items: &[rustify_player::UpcomingItem]) -> u64 {
    let mut hash: u64 = 1469598103934665603;
    for item in items.iter().take(MAX_UPCOMING) {
        for b in item.track.uri.bytes() {
            hash ^= b as u64;
            hash = hash.wrapping_mul(1099511628211);
        }
        for v in [
            item.track.duration_ms,
            match &item.source {
                UpcomingSource::UserQueue(_) => 1,
                UpcomingSource::Context(_) => 2,
                UpcomingSource::Autoplay(_) => 3,
            },
            item.move_locked as u64,
        ] {
            hash ^= v;
            hash = hash.wrapping_mul(1099511628211);
        }
    }
    hash ^= items.len() as u64;
    hash.wrapping_mul(1099511628211)
}

/// Snapshot of the native player for the Kotlin UI. Cheap and lock-bounded:
/// the engine never holds its lock during network or audio work.
pub fn state() -> String {
    let Some(engine) = ENGINE.get() else {
        return json!({ "ok": true, "active": false }).to_string();
    };
    let mut inner = lock_inner(engine);
    // Acknowledge before reading the newest snapshot so changes racing with
    // this read wake the listener again.
    let snap = {
        let Some(player) = inner.player.as_ref() else {
            return json!({ "ok": true, "active": false }).to_string();
        };
        player.acknowledge_playback_change();
        player.snapshot()
    };
    let duration_ms = if snap.duration_ms > 0 {
        snap.duration_ms
    } else {
        snap.now_playing.as_ref().map(|t| t.duration_ms).unwrap_or(0)
    };
    let originals_len = inner.originals.len();
    let track_sig = snap.now_playing.as_ref().map(|t| {
        let mut hash: u32 = 2166136261;
        for b in t.uri.bytes() {
            hash ^= b as u32;
            hash = hash.wrapping_mul(16777619);
        }
        (hash, t.duration_ms)
    });
    let track_key = (snap.playback_generation, originals_len, track_sig);
    if inner.track_key != Some(track_key) {
        let value = snap.now_playing.as_ref().map(|t| track_json(t, &inner.originals));
        inner.track_key = Some(track_key);
        inner.track_value = value;
    }
    let upcoming_key = (
        snap.playback_generation,
        upcoming_signature(&snap.upcoming),
        originals_len,
    );
    if inner.upcoming_key != Some(upcoming_key) {
        let upcoming: Vec<Value> = snap
            .upcoming
            .iter()
            .take(MAX_UPCOMING)
            .map(|item| {
                let mut v = track_json(&item.track, &inner.originals);
                if let Some(obj) = v.as_object_mut() {
                    // Queue rows can move only inside one source (user queue, context or autoplay).
                    let group = match &item.source {
                        UpcomingSource::UserQueue(_) => "user",
                        UpcomingSource::Context(_) => "context",
                        UpcomingSource::Autoplay(_) => "autoplay",
                    };
                    obj.insert("queueGroup".into(), Value::String(group.into()));
                    // Locked rows (repeat-context current song, wrapped repeat rows) never move.
                    obj.insert("queueFixed".into(), Value::Bool(item.move_locked));
                }
                v
            })
            .collect();
        inner.upcoming_key = Some(upcoming_key);
        inner.upcoming_value = Value::Array(upcoming);
    }
    let error = snap.error.as_deref().map(crate::playback_error_info);
    let retry_after = snap.error.as_deref().and_then(crate::playback_retry_secs);
    let reply = StateReply {
        ok: true,
        active: true,
        playing: snap.playing,
        paused: snap.paused,
        is_playing: snap.is_on(),
        audio_loading: snap.audio_loading,
        position_ms: snap.position_ms,
        duration_ms,
        volume: snap.volume,
        shuffle: snap.shuffle,
        repeat: repeat_name(snap.repeat),
        context_uri: &snap.context_uri,
        context_label: &snap.context_label,
        error: error.as_deref(),
        retry_after_secs: retry_after,
        error_serial: snap.error_serial,
        finished_serial: snap.finished_serial,
        queue_end_serial: snap.queue_end_serial,
        empty_next_serial: snap.empty_next_serial,
        auto_advance: snap.auto_advance,
        audio_backend: snap.audio_backend,
        format_label: &snap.format_label,
        bpm: snap.bpm,
        bass: snap.bass,
        mid: snap.mid,
        treble: snap.treble,
        beat_phase_ms: snap.beat_phase_ms,
        loudness_lufs: snap.loudness_lufs,
        peak_db: snap.peak_db,
        audio_load_source: snap.audio_load_source,
        audio_load_cache_ms: snap.audio_load_cache_ms,
        audio_load_network_ms: snap.audio_load_network_ms,
        playback_generation: snap.playback_generation,
        track: inner.track_value.as_ref(),
        upcoming: &inner.upcoming_value,
    };
    serde_json::to_string(&reply).unwrap_or_else(|_| "{}".into())
}

fn valid_uri_arg(uri: &str) -> Result<&str, String> {
    let uri = uri.trim();
    if !valid_track_uri(uri) {
        return Err("Unsupported track address.".into());
    }
    Ok(uri)
}

/// Downloads the real decrypted audio for a track into the pinned offline
/// store, where the player finds it before it asks the network.
pub fn download_track(uri: &str) -> String {
    let Some(engine) = ENGINE.get() else {
        return crate::err("Playback engine is not ready");
    };
    let uri = match valid_uri_arg(uri) {
        Ok(u) => u,
        Err(e) => return crate::err(&e),
    };
    let Some((session, _)) = engine_session(engine) else {
        return crate::err("Sign in with Spotify first.");
    };
    let cache = engine.cache.clone();
    let result: Result<(u32, usize), rustify_core::SpotifyError> = engine.rt.block_on(async {
        let sp = SpClient::new(ApiClient::from_session(&session));
        let resolved = sp.resolved_track_uri(uri).await.unwrap_or_else(|| uri.to_string());
        if let Some((format, data)) = cache.get(uri) {
            cache.put_pinned(uri, format, downloads::playable_ogg(&data))?;
            return Ok((format, data.len()));
        }
        if resolved != uri {
            if let Some((format, data)) = cache.get(&resolved) {
                cache.put_pinned(uri, format, downloads::playable_ogg(&data))?;
                return Ok((format, data.len()));
            }
        }
        let (format, data) = sp.fetch_decrypted_ogg(&resolved).await?;
        let playable = downloads::playable_ogg(&data);
        cache.put_pinned(uri, format, playable)?;
        Ok((format, playable.len()))
    });
    match result {
        Ok((format, bytes)) => json!({ "ok": true, "format": format, "bytes": bytes }).to_string(),
        Err(e) => crate::err(&friendly_error(&e)),
    }
}

/// Real byte size of one pinned offline audio file.
pub fn download_size(uri: &str) -> String {
    let Some(engine) = ENGINE.get() else {
        return crate::err("Playback engine is not ready");
    };
    let uri = match valid_uri_arg(uri) {
        Ok(u) => u,
        Err(e) => return crate::err(&e),
    };
    let bytes = engine.cache.pinned_len(uri);
    json!({ "ok": true, "bytes": bytes }).to_string()
}

/// Removes a pinned download from the offline audio store.
pub fn remove_download(uri: &str) -> String {
    let Some(engine) = ENGINE.get() else {
        return crate::err("Playback engine is not ready");
    };
    let uri = match valid_uri_arg(uri) {
        Ok(u) => u,
        Err(e) => return crate::err(&e),
    };
    engine.cache.remove_pin(uri);
    json!({ "ok": true }).to_string()
}

/// Moves one row of the published upcoming queue (context, user queue or
/// autoplay tail) to a new position.
pub fn move_upcoming(from: i64, to: i64) -> String {
    if from < 0 || to < 0 || from > 2000 || to > 2000 {
        return crate::err("Queue position is out of range.");
    }
    with_player(|p| {
        if from == to {
            return Err("This song can't move there in the current queue.".to_string());
        }
        // Player commands are queued asynchronously, so check the same rules against the
        // published snapshot before sending: only rows in the same source group can swap,
        // and the current song pinned by repeat-context never moves.
        let snap = p.snapshot();
        let (Some(a), Some(b)) = (snap.upcoming.get(from as usize), snap.upcoming.get(to as usize)) else {
            return Err("Queue position is out of range.".to_string());
        };
        if a.move_locked || b.move_locked {
            return Err("This song can't move there in the current queue.".to_string());
        }
        let same_source = matches!(
            (&a.source, &b.source),
            (UpcomingSource::UserQueue(_), UpcomingSource::UserQueue(_))
                | (UpcomingSource::Context(_), UpcomingSource::Context(_))
                | (UpcomingSource::Autoplay(_), UpcomingSource::Autoplay(_))
        );
        if !same_source {
            return Err("This song can't move there in the current queue.".to_string());
        }
        p.move_upcoming(from as usize, to as usize);
        Ok(())
    })
}

/// Removes one row from the published upcoming list and keeps an undo copy.
pub fn remove_upcoming(index: i64) -> String {
    if index < 0 || index > 2000 {
        return crate::err("Queue position is out of range.");
    }
    with_player(|p| {
        let snap = p.snapshot();
        let Some(item) = snap.upcoming.get(index as usize) else {
            return Err("Queue position is out of range.".to_string());
        };
        if item.move_locked {
            return Err("This song can't be removed from the current queue.".to_string());
        }
        p.remove_upcoming(index as usize);
        Ok(())
    })
}

/// Restores the queue to the state before the last remove or clear.
pub fn undo_upcoming() -> String {
    with_player(|p| {
        p.undo_upcoming();
        Ok(())
    })
}

/// Clears the "up next" list (user queue, later context songs and autoplay
/// tail) without stopping the current song. Previous history stays.
pub fn clear_upcoming() -> String {
    with_player(|p| {
        p.clear_upcoming();
        Ok(())
    })
}

/// Clears the streamed audio cache (and its format notes) while keeping
/// pinned offline downloads. Returns how many bytes were freed.
pub fn clear_cache() -> String {
    let Some(engine) = ENGINE.get() else {
        return json!({ "ok": true, "freedBytes": 0 }).to_string();
    };
    let cache = engine.cache.clone();
    match cache.clear_streaming() {
        Ok(freed) => json!({ "ok": true, "freedBytes": freed }).to_string(),
        Err(_) => crate::err("Could not clear the cache. Try again."),
    }
}
