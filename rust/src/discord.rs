#![allow(non_snake_case)]
//! Thin wrapper around the real Discord Social SDK C API
//! (`libdiscord_partner_sdk.so`, arm64) for Rich Presence.
//!
//! The SDK native library is loaded by the official wrapper jar
//! (`com.discord.socialsdk.DiscordSocialSdkInit`). This module opens the same
//! library with `dlopen` and uses the official two Rich Presence paths:
//!
//! 1. Signed-in SDK client (primary): `UpdateToken(Bearer, ...)`, then
//!    `Connect()`, then wait for `Client::Status::Ready` before sending
//!    `UpdateRichPresence`. This path never sends before `Ready`. A token,
//!    status or ready-timeout failure is recorded with the exact state and
//!    error code.
//! 2. Local RPC without authentication (fallback, Android SDK 1.10+): only
//!    after the signed-in path fails, or when no saved token exists, and only
//!    when `IsDiscordAppInstalled` says the Discord app is installed. It calls
//!    `UpdateRichPresence` without `Connect()`, so the SDK WebSocket stays
//!    `Disconnected` by design. Its `Successful()` result only means the RPC
//!    frame was accepted, not that Discord displayed the card.
//!
//! Both paths send `ActivityTypes::Playing` (0) with `SupportedPlatforms`
//! set to Android (16), valid details/state (2..128 chars), optional name from
//! the Discord app, Unix-second timestamps that are not in the future and an
//! optional large image: `ActivityAssets` accepts a registered asset key or an
//! external HTTPS image URL of 1..300 characters. Invalid fields are dropped
//! instead of failing the card. The optional Discord OAuth token is passed from the phone's private
//! preferences into this module only for the signed-in path; it is never
//! returned to Kotlin, logged or stored in diagnostics.
//!
//! Host (Linux) builds have no SDK library, so every function reports that the
//! transport is unavailable and stays side-effect free.

pub fn start_with_marker(app_id: u64, token: &str, marker_path: &str) -> String {
    #[cfg(target_os = "android")]
    {
        imp::start(app_id, token, marker_path)
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (app_id, token, marker_path);
        "{\"ok\":false,\"error\":\"Discord Social SDK is only available in the Android build.\"}".to_string()
    }
}

pub fn set_token(token: &str) -> String {
    #[cfg(target_os = "android")]
    {
        imp::set_token(token)
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = token;
        "{\"ok\":false,\"error\":\"Discord Social SDK is only available in the Android build.\"}".to_string()
    }
}

pub fn update(name: &str, details: &str, state: &str, start_sec: u64, end_sec: u64, large_image: &str, gen: u64) -> String {
    #[cfg(target_os = "android")]
    {
        imp::update(name, details, state, start_sec, end_sec, large_image, gen)
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (name, details, state, start_sec, end_sec, large_image, gen);
        "{\"ok\":false,\"error\":\"Discord Social SDK is only available in the Android build.\"}".to_string()
    }
}

pub fn clear() -> String {
    #[cfg(target_os = "android")]
    {
        imp::clear()
    }
    #[cfg(not(target_os = "android"))]
    {
        "{\"ok\":true}".to_string()
    }
}

pub fn pump() -> String {
    #[cfg(target_os = "android")]
    {
        imp::pump()
    }
    #[cfg(not(target_os = "android"))]
    {
        "{\"ok\":true,\"status\":0,\"statusName\":\"Disconnected\",\"statusError\":0,\"statusErrorName\":\"None\",\"statusDetail\":0,\"installed\":-1,\"path\":\"none\",\"eventGen\":0,\"eventOk\":false,\"eventError\":\"\",\"resultGen\":0,\"resultOk\":false,\"resultType\":0,\"resultTypeName\":\"None\",\"errorCode\":0,\"httpStatus\":0,\"resultTime\":0,\"lastError\":\"\",\"statusTrail\":\"\",\"sendPath\":\"\",\"sendStatus\":0,\"sendStatusName\":\"Disconnected\",\"sendStatusError\":0,\"sendStatusErrorName\":\"None\",\"sendStatusDetail\":0,\"sendTime\":0,\"activityFields\":\"\",\"sendTrail\":\"\",\"signedInFailure\":\"\",\"lastStep\":\"\"}".to_string()
    }
}

pub fn shutdown() -> String {
    #[cfg(target_os = "android")]
    {
        imp::shutdown()
    }
    #[cfg(not(target_os = "android"))]
    {
        "{\"ok\":true}".to_string()
    }
}

pub fn available() -> bool {
    #[cfg(target_os = "android")]
    {
        imp::available()
    }
    #[cfg(not(target_os = "android"))]
    {
        false
    }
}

#[cfg(target_os = "android")]
mod imp {
    use std::ffi::CString;
    use std::os::raw::{c_char, c_int, c_void};
    use std::ptr;
    use std::sync::Mutex;
    use std::time::{SystemTime, UNIX_EPOCH};

    #[repr(C)]
    #[derive(Clone, Copy)]
    struct Opaque {
        opaque: *mut c_void,
    }

    unsafe impl Send for Opaque {}

    #[repr(C)]
    struct DiscordString {
        ptr: *mut u8,
        size: usize,
    }

    type FreeFn = Option<extern "C" fn(*mut c_void)>;
    type StatusCb = extern "C" fn(i32, i32, i32, *mut c_void);
    type ResultCb = extern "C" fn(*mut Opaque, *mut c_void);
    type InstalledCb = extern "C" fn(bool, *mut c_void);

    #[link(name = "dl")]
    extern "C" {
        fn dlopen(filename: *const c_char, flag: c_int) -> *mut c_void;
        fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
    }

    const RTLD_NOW: c_int = 2;
    const ACTIVITY_TYPE_PLAYING: c_int = 0;
    const PLATFORM_ANDROID: c_int = 16;
    // Existing 80 ms pump ticks while waiting for the signed-in client's Ready state.
    // ~10 s bound with no new timer; the pending update becomes a visible failure.
    const AUTH_WAIT_MAX_TICKS: u32 = 125;
    const TOKEN_BEARER: c_int = 1;
    const STATUS_DISCONNECTED: i32 = 0;
    const STATUS_READY: i32 = 3;

    macro_rules! sdk_fns {
        ($( $name:ident : fn($($arg:ty),*) -> $ret:ty; )*) => {
            #[derive(Clone, Copy)]
            struct Lib {
                $( $name: unsafe extern "C" fn($($arg),*) -> $ret, )*
            }
            impl Lib {
                unsafe fn load(handle: *mut c_void) -> Option<Lib> {
                    $(
                        let sym = dlsym(handle, concat!(stringify!($name), "\0").as_ptr() as *const c_char);
                        if sym.is_null() {
                            return None;
                        }
                        let $name: unsafe extern "C" fn($($arg),*) -> $ret = std::mem::transmute(sym);
                    )*
                    Some(Lib { $( $name, )* })
                }
            }
        };
    }

    sdk_fns! {
        Discord_Free: fn(*mut c_void) -> ();
        Discord_RunCallbacks: fn() -> ();
        Discord_Client_Init: fn(*mut Opaque) -> ();
        Discord_Client_Drop: fn(*mut Opaque) -> ();
        Discord_Client_SetApplicationId: fn(*mut Opaque, u64) -> ();
        Discord_Client_SetStatusChangedCallback: fn(*mut Opaque, Option<StatusCb>, FreeFn, *mut c_void) -> ();
        Discord_Client_IsDiscordAppInstalled: fn(*mut Opaque, Option<InstalledCb>, FreeFn, *mut c_void) -> ();
        Discord_Client_UpdateRichPresence: fn(*mut Opaque, *mut Opaque, Option<ResultCb>, FreeFn, *mut c_void) -> ();
        Discord_Client_ClearRichPresence: fn(*mut Opaque) -> ();
        Discord_Client_UpdateToken: fn(*mut Opaque, c_int, DiscordString, Option<ResultCb>, FreeFn, *mut c_void) -> ();
        Discord_Client_Connect: fn(*mut Opaque) -> ();
        Discord_Client_Disconnect: fn(*mut Opaque) -> ();
        Discord_Client_GetStatus: fn(*mut Opaque) -> c_int;
        Discord_Activity_Init: fn(*mut Opaque) -> ();
        Discord_Activity_Drop: fn(*mut Opaque) -> ();
        Discord_Activity_SetType: fn(*mut Opaque, c_int) -> ();
        Discord_Activity_SetName: fn(*mut Opaque, DiscordString) -> ();
        Discord_Activity_SetDetails: fn(*mut Opaque, *mut DiscordString) -> ();
        Discord_Activity_SetState: fn(*mut Opaque, *mut DiscordString) -> ();
        Discord_Activity_SetSupportedPlatforms: fn(*mut Opaque, c_int) -> ();
        Discord_ActivityTimestamps_Init: fn(*mut Opaque) -> ();
        Discord_ActivityTimestamps_Drop: fn(*mut Opaque) -> ();
        Discord_ActivityTimestamps_SetStart: fn(*mut Opaque, u64) -> ();
        Discord_ActivityTimestamps_SetEnd: fn(*mut Opaque, u64) -> ();
        Discord_Activity_SetTimestamps: fn(*mut Opaque, *mut Opaque) -> ();
        Discord_ActivityAssets_Init: fn(*mut Opaque) -> ();
        Discord_ActivityAssets_Drop: fn(*mut Opaque) -> ();
        Discord_ActivityAssets_SetLargeImage: fn(*mut Opaque, *mut DiscordString) -> ();
        Discord_Activity_SetAssets: fn(*mut Opaque, *mut Opaque) -> ();
        Discord_ClientResult_Successful: fn(*mut Opaque) -> bool;
        Discord_ClientResult_Error: fn(*mut Opaque, *mut DiscordString) -> ();
        Discord_ClientResult_ToString: fn(*mut Opaque, *mut DiscordString) -> ();
        Discord_ClientResult_Type: fn(*mut Opaque) -> c_int;
        Discord_ClientResult_ErrorCode: fn(*mut Opaque) -> c_int;
        Discord_ClientResult_Status: fn(*mut Opaque) -> c_int;
    }

    #[derive(Clone)]
    struct Request {
        gen: u64,
        name: String,
        details: String,
        state: String,
        start_sec: u64,
        end_sec: u64,
        large_image: String,
    }

    struct PreparedActivity {
        gen: u64,
        name: Option<String>,
        details: Option<String>,
        state: Option<String>,
        start: Option<u64>,
        end: Option<u64>,
        large_image: Option<String>,
        summary: String,
    }

    #[derive(Clone, Copy, PartialEq, Eq)]
    enum Mode {
        None,
        LocalRpc,
        SignedIn,
    }

    #[derive(Clone, Copy, PartialEq, Eq)]
    enum AuthState {
        None,
        TokenPending,
        TokenOk,
        TokenFailed,
    }

    struct State {
        lib: Option<Lib>,
        client: Opaque,
        inited: bool,
        installed: i32,
        status: i32,
        status_error: i32,
        status_detail: i32,
        status_trail: Vec<String>,
        token: String,
        mode: Mode,
        auth_state: AuthState,
        connect_requested: bool,
        auth_wait_ticks: u32,
        token_attempt: u64,
        unauth_failed: bool,
        signed_in_failure: String,
        auth_error: String,
        pending: Option<Request>,
        gen: u64,
        sent_gen: u64,
        event_gen: u64,
        event_ok: bool,
        event_error: String,
        result_gen: u64,
        result_ok: bool,
        result_type: i32,
        error_code: i32,
        http_status: i32,
        result_time: u64,
        last_error: String,
        send_path: String,
        send_status: i32,
        send_status_error: i32,
        send_status_detail: i32,
        send_time: u64,
        last_activity: String,
        send_trail: Vec<String>,
        marker_path: String,
        last_step: String,
    }

    impl State {
        fn new(lib: Option<Lib>) -> State {
            State {
                lib,
                client: Opaque { opaque: ptr::null_mut() },
                inited: false,
                installed: -1,
                status: 0,
                status_error: 0,
                status_detail: 0,
                status_trail: Vec::new(),
                token: String::new(),
                mode: Mode::None,
                auth_state: AuthState::None,
                connect_requested: false,
                auth_wait_ticks: 0,
                token_attempt: 0,
                unauth_failed: false,
                signed_in_failure: String::new(),
                auth_error: String::new(),
                pending: None,
                gen: 0,
                sent_gen: 0,
                event_gen: 0,
                event_ok: false,
                event_error: String::new(),
                result_gen: 0,
                result_ok: false,
                result_type: 0,
                error_code: 0,
                http_status: 0,
                result_time: 0,
                last_error: String::new(),
                send_path: String::new(),
                send_status: 0,
                send_status_error: 0,
                send_status_detail: 0,
                send_time: 0,
                last_activity: String::new(),
                send_trail: Vec::new(),
                marker_path: String::new(),
                last_step: String::new(),
            }
        }
    }

    enum Action {
        None,
        UpdateToken(String),
        Connect,
        Send(Request),
    }

    static STATE: Mutex<Option<State>> = Mutex::new(None);

    fn now_sec() -> u64 {
        SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
    }

    fn hhmmss(epoch: u64) -> String {
        format!("{:02}:{:02}:{:02}", (epoch / 3600) % 24, (epoch / 60) % 60, epoch % 60)
    }

    fn write_step(st: &mut State, step: &str) {
        if st.last_step == step {
            return;
        }
        st.last_step = step.to_string();
        if !st.marker_path.is_empty() {
            let _ = std::fs::write(&st.marker_path, step.as_bytes());
        }
    }

    fn mark_step(step: &str) {
        if let Ok(mut guard) = STATE.lock() {
            if let Some(st) = guard.as_mut() {
                write_step(st, step);
            }
        }
    }

    fn status_name(status: i32) -> &'static str {
        match status {
            0 => "Disconnected",
            1 => "Connecting",
            2 => "Connected",
            3 => "Ready",
            4 => "Reconnecting",
            5 => "Disconnecting",
            6 => "HttpWait",
            _ => "Unknown",
        }
    }

    fn client_error_name(error: i32) -> &'static str {
        match error {
            0 => "None",
            1 => "ConnectionFailed",
            2 => "UnexpectedClose",
            3 => "ConnectionCanceled",
            _ => "Unknown",
        }
    }

    fn result_type_name(t: i32) -> &'static str {
        match t {
            0 => "None",
            1 => "NetworkError",
            2 => "HTTPError",
            3 => "ClientNotReady",
            4 => "Disabled",
            5 => "ClientDestroyed",
            6 => "ValidationError",
            7 => "Aborted",
            8 => "AuthorizationFailed",
            9 => "RPCError",
            _ => "UnknownError",
        }
    }

    fn path_name(mode: Mode) -> &'static str {
        match mode {
            Mode::LocalRpc => "local_rpc",
            Mode::SignedIn => "signed_in",
            Mode::None => "none",
        }
    }

    fn auth_state_num(state: AuthState) -> i32 {
        match state {
            AuthState::None => 0,
            AuthState::TokenPending => 1,
            AuthState::TokenOk => 2,
            AuthState::TokenFailed => 3,
        }
    }

    fn json_escape(s: &str) -> String {
        let mut out = String::with_capacity(s.len() + 8);
        for c in s.chars().take(400) {
            match c {
                '"' => out.push_str("\\\""),
                '\\' => out.push_str("\\\\"),
                '\n' | '\r' | '\t' => out.push(' '),
                c if (c as u32) < 0x20 => out.push(' '),
                c => out.push(c),
            }
        }
        out
    }

    fn dstring(s: &str) -> DiscordString {
        DiscordString { ptr: s.as_ptr() as *mut u8, size: s.len() }
    }

    /// Reads a string returned by the SDK and frees it with Discord_Free.
    unsafe fn take_sdk_string(lib: &Lib, s: DiscordString) -> String {
        if s.ptr.is_null() || s.size == 0 {
            return String::new();
        }
        let bytes = std::slice::from_raw_parts(s.ptr, s.size.min(4096));
        let text = String::from_utf8_lossy(bytes).into_owned();
        (lib.Discord_Free)(s.ptr as *mut c_void);
        text
    }

    fn log_transition(_st: &mut State, text: String) {
        eprintln!("[discord] {text}");
    }

    fn set_result(st: &mut State, gen: u64, ok: bool, rtype: i32, code: i32, http: i32, msg: String) {
        st.result_gen = gen;
        st.result_ok = ok;
        st.result_type = rtype;
        st.error_code = code;
        st.http_status = http;
        st.result_time = now_sec();
        if ok {
            st.last_error.clear();
        } else {
            st.last_error = if msg.trim().is_empty() {
                "Discord rejected the update.".to_string()
            } else {
                msg.trim().to_string()
            };
        }
        if st.gen == gen && gen > 0 {
            st.event_gen = gen;
            st.event_ok = ok;
            st.event_error = if ok { String::new() } else { st.last_error.clone() };
        }
    }

    fn fail_without_update(st: &mut State, rtype: i32, msg: &str) {
        let gen = st.gen;
        set_result(st, gen, false, rtype, 0, 0, msg.to_string());
    }

    unsafe fn read_result(lib: &Lib, result: *mut Opaque) -> (bool, i32, i32, i32, String) {
        if result.is_null() {
            return (false, 6, 0, 0, "Discord returned no result.".to_string());
        }
        let ok = (lib.Discord_ClientResult_Successful)(result);
        let rtype = (lib.Discord_ClientResult_Type)(result) as i32;
        let code = (lib.Discord_ClientResult_ErrorCode)(result) as i32;
        let http = (lib.Discord_ClientResult_Status)(result) as i32;
        if ok {
            return (true, rtype, code, http, String::new());
        }
        let mut msg = String::new();
        let mut s = DiscordString { ptr: ptr::null_mut(), size: 0 };
        (lib.Discord_ClientResult_Error)(result, &mut s);
        msg.push_str(&take_sdk_string(lib, s));
        if msg.trim().is_empty() {
            let mut s2 = DiscordString { ptr: ptr::null_mut(), size: 0 };
            (lib.Discord_ClientResult_ToString)(result, &mut s2);
            msg = take_sdk_string(lib, s2);
        }
        (false, rtype, code, http, msg)
    }

    extern "C" fn on_status(status: i32, error: i32, detail: i32, _user_data: *mut c_void) {
        if let Ok(mut guard) = STATE.lock() {
            if let Some(st) = guard.as_mut() {
                let changed = st.status != status || st.status_error != error || st.status_detail != detail;
                st.status = status;
                st.status_error = error;
                st.status_detail = detail;
                if changed {
                    log_transition(
                        st,
                        format!(
                            "{}: {} (error {} code {}, detail {})",
                            now_sec(),
                            status_name(status),
                            client_error_name(error),
                            error,
                            detail
                        ),
                    );
                    st.status_trail.push(status_name(status).to_string());
                    if st.status_trail.len() > 6 {
                        let cut = st.status_trail.len() - 6;
                        st.status_trail.drain(0..cut);
                    }
                }
                if error != 0 {
                    st.last_error = format!(
                        "Discord SDK client {}: {} (code {}), detail {}",
                        status_name(status),
                        client_error_name(error),
                        error,
                        detail
                    );
                }
            }
        }
    }

    extern "C" fn on_installed(installed: bool, _user_data: *mut c_void) {
        if let Ok(mut guard) = STATE.lock() {
            if let Some(st) = guard.as_mut() {
                st.installed = if installed { 1 } else { 0 };
                log_transition(st, format!("{}: Discord app installed = {}", now_sec(), if installed { "yes" } else { "no" }));
            }
        }
    }

    extern "C" fn on_presence(result: *mut Opaque, user_data: *mut c_void) {
        let gen = user_data as usize as u64;
        let lib_opt = STATE.lock().ok().and_then(|g| g.as_ref().and_then(|s| s.lib));
        let Some(lib) = lib_opt else { return };
        let (ok, rtype, code, http, msg) = unsafe { read_result(&lib, result) };
        if let Ok(mut guard) = STATE.lock() {
            if let Some(st) = guard.as_mut() {
                if gen == 0 || gen != st.gen {
                    return;
                }
                if !ok {
                    log_transition(
                        st,
                        format!(
                            "{}: UpdateRichPresence failed: {} error code {} (HTTP {}) {}",
                            now_sec(),
                            result_type_name(rtype),
                            code,
                            http,
                            msg.trim()
                        ),
                    );
                }
                set_result(st, gen, ok, rtype, code, http, msg);
            }
        }
    }

    extern "C" fn on_token(result: *mut Opaque, user_data: *mut c_void) {
        let attempt = user_data as usize as u64;
        let lib_opt = STATE.lock().ok().and_then(|g| g.as_ref().and_then(|s| s.lib));
        let Some(lib) = lib_opt else { return };
        let (ok, rtype, code, _http, msg) = unsafe { read_result(&lib, result) };
        if let Ok(mut guard) = STATE.lock() {
            if let Some(st) = guard.as_mut() {
                if attempt == 0 || attempt != st.token_attempt {
                    return;
                }
                if st.mode == Mode::SignedIn && st.auth_state == AuthState::TokenPending {
                    if ok {
                        st.auth_state = AuthState::TokenOk;
                        log_transition(st, format!("{}: Discord token accepted; Connecting", now_sec()));
                    } else {
                        st.auth_state = AuthState::TokenFailed;
                        let detail = format!("{} error code {}", result_type_name(rtype), code);
                        st.auth_error = if msg.trim().is_empty() {
                            format!("Discord rejected the saved sign-in token ({detail}).")
                        } else {
                            format!("Discord rejected the saved sign-in token: {} ({detail})", msg.trim())
                        };
                        log_transition(st, format!("{}: token update failed: {}", now_sec(), st.auth_error));
                    }
                }
            }
        }
    }

    unsafe fn open_lib() -> Option<Lib> {
        let name = CString::new("libdiscord_partner_sdk.so").ok()?;
        let handle = dlopen(name.as_ptr(), RTLD_NOW);
        if handle.is_null() {
            return None;
        }
        Lib::load(handle)
    }

    pub fn available() -> bool {
        let mut guard = match STATE.lock() {
            Ok(g) => g,
            Err(_) => return false,
        };
        if let Some(st) = guard.as_ref() {
            if st.lib.is_some() {
                return true;
            }
        }
        match unsafe { open_lib() } {
            Some(l) => {
                *guard = Some(State::new(Some(l)));
                true
            }
            None => false,
        }
    }

    pub fn start(app_id: u64, token: &str, marker_path: &str) -> String {
        if app_id == 0 {
            return "{\"ok\":false,\"error\":\"Enter a Discord Application ID first.\"}".to_string();
        }
        let mut guard = match STATE.lock() {
            Ok(g) => g,
            Err(_) => return "{\"ok\":false,\"error\":\"Discord state is busy.\"}".to_string(),
        };
        if guard.is_none() {
            match unsafe { open_lib() } {
                Some(l) => *guard = Some(State::new(Some(l))),
                None => {
                    return "{\"ok\":false,\"error\":\"libdiscord_partner_sdk.so did not load on this phone.\"}".to_string();
                }
            }
        }
        let (lib, mut client, old_client) = {
            let st = guard.as_mut().unwrap();
            let Some(lib) = st.lib else {
                return "{\"ok\":false,\"error\":\"Discord Social SDK is not loaded.\"}".to_string();
            };
            let old_client = if st.inited && !st.client.opaque.is_null() {
                Some(st.client)
            } else {
                None
            };
            *st = State::new(Some(lib));
            st.marker_path = marker_path.to_string();
            if !token.trim().is_empty() {
                st.token = token.trim().to_string();
            }
            let mut client = Opaque { opaque: ptr::null_mut() };
            unsafe { (lib.Discord_Client_Init)(&mut client); }
            if client.opaque.is_null() {
                return "{\"ok\":false,\"error\":\"Discord SDK client could not start.\"}".to_string();
            }
            st.client = client;
            st.inited = true;
            write_step(st, "SDK constructed");
            (lib, client, old_client)
        };
        // Release the state lock before SDK calls so a synchronous callback cannot deadlock.
        drop(guard);
        unsafe {
            if let Some(mut old) = old_client {
                (lib.Discord_Client_Disconnect)(&mut old);
                (lib.Discord_Client_Drop)(&mut old);
            }
            (lib.Discord_Client_SetApplicationId)(&mut client, app_id);
            (lib.Discord_Client_SetStatusChangedCallback)(&mut client, Some(on_status), None, ptr::null_mut());
            (lib.Discord_Client_IsDiscordAppInstalled)(&mut client, Some(on_installed), None, ptr::null_mut());
        }
        "{\"ok\":true}".to_string()
    }

    pub fn set_token(token: &str) -> String {
        let mut guard = match STATE.lock() {
            Ok(g) => g,
            Err(_) => return "{\"ok\":false,\"error\":\"Discord state is busy.\"}".to_string(),
        };
        let Some(st) = guard.as_mut() else {
            return "{\"ok\":true}".to_string();
        };
        let next = token.trim().to_string();
        if st.token != next {
            st.token = next;
            // A fresh token always gets a fresh signed-in primary attempt, even if
            // the old token failed, the client was ready, or local RPC was used.
            if !st.token.is_empty() && (st.mode == Mode::LocalRpc || st.mode == Mode::SignedIn) {
                st.mode = Mode::SignedIn;
                st.auth_state = AuthState::None;
                st.connect_requested = false;
                st.auth_wait_ticks = 0;
                st.token_attempt = 0;
                st.unauth_failed = false;
                st.signed_in_failure.clear();
                st.sent_gen = 0;
                st.event_gen = 0;
                st.event_ok = false;
                st.event_error.clear();
                st.result_gen = 0;
                st.result_ok = false;
                st.result_type = 0;
                st.error_code = 0;
                st.http_status = 0;
                st.result_time = 0;
                st.last_error.clear();
            }
        }
        "{\"ok\":true}".to_string()
    }

    pub fn update(name: &str, details: &str, state: &str, start_sec: u64, end_sec: u64, large_image: &str, gen: u64) -> String {
        let mut guard = match STATE.lock() {
            Ok(g) => g,
            Err(_) => return "{\"ok\":false,\"error\":\"Discord state is busy.\"}".to_string(),
        };
        let Some(st) = guard.as_mut() else {
            return "{\"ok\":false,\"error\":\"Discord Social SDK is not started.\"}".to_string();
        };
        if !st.inited || st.client.opaque.is_null() {
            return "{\"ok\":false,\"error\":\"Discord Social SDK is not started.\"}".to_string();
        }
        st.gen = gen;
        st.sent_gen = 0;
        st.event_gen = 0;
        st.event_ok = false;
        st.event_error.clear();
        st.pending = Some(Request {
            gen,
            name: name.chars().take(128).collect(),
            details: details.chars().take(256).collect(),
            state: state.chars().take(256).collect(),
            start_sec,
            end_sec,
            large_image: large_image.chars().take(400).collect(),
        });
        "{\"ok\":true}".to_string()
    }

    fn prepare_action() -> Action {
        let mut guard = match STATE.lock() {
            Ok(g) => g,
            Err(_) => return Action::None,
        };
        let Some(st) = guard.as_mut() else { return Action::None };
        if !st.inited || st.client.opaque.is_null() {
            return Action::None;
        }
        let Some(req) = st.pending.clone() else { return Action::None };
        // This generation already has a final result or failure; never resend until a real change.
        if st.gen > 0 && st.event_gen == st.gen {
            return Action::None;
        }
        if st.installed < 0 && st.mode == Mode::None && st.token.is_empty() {
            // Only local RPC needs the installed check. The signed-in primary path
            // must start at once even if IsDiscordAppInstalled never answers.
            st.auth_wait_ticks = st.auth_wait_ticks.saturating_add(1);
            if st.auth_wait_ticks >= AUTH_WAIT_MAX_TICKS {
                fail_without_update(st, 3, "Discord app installed check timed out (state Unknown).");
            }
            return Action::None;
        }
        if st.mode == Mode::None {
            if !st.token.is_empty() {
                st.mode = Mode::SignedIn;
                st.auth_state = AuthState::TokenPending;
                st.connect_requested = false;
                st.auth_wait_ticks = 0;
                st.auth_error.clear();
                st.token_attempt = st.token_attempt.saturating_add(1);
                log_transition(st, format!("{}: trying signed-in SDK client primary path", now_sec()));
                return Action::UpdateToken(st.token.clone());
            }
            if !st.unauth_failed && st.installed == 1 {
                st.mode = Mode::LocalRpc;
                st.sent_gen = req.gen;
                if st.signed_in_failure.is_empty() {
                    st.signed_in_failure = "Not tried: no saved Discord sign-in token.".to_string();
                }
                log_transition(st, format!("{}: no saved token; trying local RPC fallback", now_sec()));
                return Action::Send(req);
            }
            let msg = if st.installed == 1 && !st.signed_in_failure.is_empty() {
                "Discord did not accept the card on the local RPC fallback."
            } else {
                "Discord app is not installed on this phone. Install and sign in to Discord, or sign in to Discord in Rustify."
            };
            fail_without_update(st, 3, msg);
            return Action::None;
        }
        if st.mode == Mode::LocalRpc {
            if st.sent_gen != req.gen {
                st.sent_gen = req.gen;
                return Action::Send(req);
            }
            return Action::None;
        }
        // Signed-in client path: never send before Client::Status::Ready.
        match st.auth_state {
            AuthState::None => {
                if st.token.is_empty() {
                    fail_without_update(st, 8, "No saved Discord sign-in token for the signed-in client path.");
                    Action::None
                } else {
                    st.auth_state = AuthState::TokenPending;
                    st.connect_requested = false;
                    st.token_attempt = st.token_attempt.saturating_add(1);
                    Action::UpdateToken(st.token.clone())
                }
            }
            AuthState::TokenPending => Action::None,
            AuthState::TokenOk => {
                if !st.connect_requested {
                    st.connect_requested = true;
                    st.auth_wait_ticks = 0;
                    st.status_error = 0;
                    st.status_detail = 0;
                    Action::Connect
                } else if st.status_error != 0 {
                    let msg = format!(
                        "Discord SDK client {}: {} (code {}), detail {}",
                        status_name(st.status),
                        client_error_name(st.status_error),
                        st.status_error,
                        st.status_detail
                    );
                    set_result(st, st.gen, false, 1, st.status_error, 0, msg);
                    Action::None
                } else if st.status == STATUS_READY && st.sent_gen != req.gen {
                    st.sent_gen = req.gen;
                    log_transition(st, format!("{}: client Ready; sending update", now_sec()));
                    Action::Send(req)
                } else {
                    st.auth_wait_ticks = st.auth_wait_ticks.saturating_add(1);
                    if st.auth_wait_ticks >= AUTH_WAIT_MAX_TICKS {
                        let msg = format!(
                            "Discord SDK client stayed at {} for 10 s (error {} code {}, detail {}).",
                            status_name(st.status),
                            client_error_name(st.status_error),
                            st.status_error,
                            st.status_detail
                        );
                        log_transition(st, format!("{}: {}", now_sec(), msg));
                        set_result(st, st.gen, false, 1, st.status_error, 0, msg);
                    }
                    Action::None
                }
            }
            AuthState::TokenFailed => Action::None,
        }
    }

    fn post_process() {
        if let Ok(mut guard) = STATE.lock() {
            if let Some(st) = guard.as_mut() {
                if st.mode == Mode::SignedIn && st.auth_state == AuthState::TokenFailed && st.event_gen != st.gen {
                    let msg = if st.auth_error.trim().is_empty() {
                        "Discord rejected the saved sign-in token.".to_string()
                    } else {
                        st.auth_error.clone()
                    };
                    set_result(st, st.gen, false, 8, 0, 0, msg);
                }
                // The signed-in client is primary. Only after it reaches a final
                // failure (token rejected, status error, stuck non-Ready, or update
                // rejected) fall back to local RPC when the Discord app is installed.
                if st.mode == Mode::SignedIn
                    && st.gen > 0
                    && st.result_gen == st.gen
                    && !st.result_ok
                    && st.event_gen == st.gen
                    && !st.unauth_failed
                    && st.installed == 1
                {
                    st.signed_in_failure = if st.last_error.trim().is_empty() {
                        format!(
                            "Signed-in client {} (error {} code {}, detail {}).",
                            status_name(st.status),
                            client_error_name(st.status_error),
                            st.status_error,
                            st.status_detail
                        )
                    } else {
                        st.last_error.clone()
                    };
                    st.unauth_failed = true;
                    st.mode = Mode::LocalRpc;
                    st.sent_gen = 0;
                    st.event_gen = 0;
                    st.event_ok = false;
                    st.event_error.clear();
                    log_transition(
                        st,
                        format!("{}: signed-in path failed ({}); falling back to local RPC", now_sec(), st.signed_in_failure),
                    );
                }
            }
        }
    }

    fn clean_text(raw: &str, min: usize, max: usize) -> Option<String> {
        let cleaned: String = raw
            .chars()
            .filter(|c| !c.is_control())
            .collect::<String>()
            .trim()
            .to_string();
        let len = cleaned.chars().count();
        if len < min || len > max {
            None
        } else {
            Some(cleaned)
        }
    }

    fn prepare_activity(req: &Request, now: u64) -> PreparedActivity {
        let name = clean_text(&req.name, 1, 128);
        let details = clean_text(&req.details, 2, 128);
        let state = clean_text(&req.state, 2, 128);
        let start = if req.start_sec > 0 && req.start_sec <= now {
            Some(req.start_sec)
        } else {
            None
        };
        let end = if req.end_sec > now && start.map_or(true, |s| req.end_sec > s) {
            Some(req.end_sec)
        } else {
            None
        };
        // ActivityAssets large image: registered asset key or external URL, 1..300 chars.
        // Only HTTPS URLs are sent so a plain link is never rejected by Discord.
        let raw_image = req.large_image.trim();
        let large_image = if raw_image.is_empty() {
            None
        } else if raw_image.chars().count() <= 300
            && raw_image.starts_with("https://")
            && !raw_image.chars().any(|c| c.is_control() || c.is_whitespace() || c == '"' || c == '\\')
        {
            Some(raw_image.to_string())
        } else {
            None
        };
        let mut dropped: Vec<&str> = Vec::new();
        if name.is_none() && !req.name.trim().is_empty() {
            dropped.push("name");
        }
        if details.is_none() && !req.details.trim().is_empty() {
            dropped.push("details");
        }
        if state.is_none() && !req.state.trim().is_empty() {
            dropped.push("state");
        }
        if start.is_none() && req.start_sec > 0 {
            dropped.push("start(future or zero)");
        }
        if end.is_none() && req.end_sec > 0 {
            dropped.push("end(not in future)");
        }
        if large_image.is_none() && !raw_image.is_empty() {
            dropped.push("largeImage(not HTTPS or over 300 chars)");
        }
        let summary = format!(
            "type=Playing(0); supportedPlatforms=Android(16); name={}; details={}; state={}; start={}; end={}; assets={}; dropped={}",
            name.as_deref().map(|v| format!("\"{v}\"")).unwrap_or_else(|| "SDK default (Discord app name)".to_string()),
            details.as_deref().map(|v| format!("\"{v}\"")).unwrap_or_else(|| "omitted".to_string()),
            state.as_deref().map(|v| format!("\"{v}\"")).unwrap_or_else(|| "omitted".to_string()),
            start.map(|v| v.to_string()).unwrap_or_else(|| "omitted".to_string()),
            end.map(|v| v.to_string()).unwrap_or_else(|| "omitted".to_string()),
            large_image.as_deref().map(|v| format!("largeImage(\"{v}\")")).unwrap_or_else(|| "omitted".to_string()),
            if dropped.is_empty() { "none".to_string() } else { dropped.join(",") }
        );
        PreparedActivity { gen: req.gen, name, details, state, start, end, large_image, summary }
    }

    unsafe fn send_activity(lib: &Lib, client: &mut Opaque, prepared: &PreparedActivity) -> bool {
        let mut activity = Opaque { opaque: ptr::null_mut() };
        (lib.Discord_Activity_Init)(&mut activity);
        if activity.opaque.is_null() {
            return false;
        }
        // Only ActivityTypes::Playing is supported by the SDK.
        (lib.Discord_Activity_SetType)(&mut activity, ACTIVITY_TYPE_PLAYING);
        (lib.Discord_Activity_SetSupportedPlatforms)(&mut activity, PLATFORM_ANDROID);
        if let Some(name) = prepared.name.as_deref() {
            let s = dstring(name);
            // The C wrapper for SetName takes Discord_String by value (data pointer + length),
            // unlike SetDetails/SetState which take a pointer to the struct.
            (lib.Discord_Activity_SetName)(&mut activity, s);
        }
        if let Some(details) = prepared.details.as_deref() {
            let mut s = dstring(details);
            (lib.Discord_Activity_SetDetails)(&mut activity, &mut s);
        }
        if let Some(state) = prepared.state.as_deref() {
            let mut s = dstring(state);
            (lib.Discord_Activity_SetState)(&mut activity, &mut s);
        }
        if prepared.start.is_some() || prepared.end.is_some() {
            let mut ts = Opaque { opaque: ptr::null_mut() };
            (lib.Discord_ActivityTimestamps_Init)(&mut ts);
            if !ts.opaque.is_null() {
                if let Some(start) = prepared.start {
                    (lib.Discord_ActivityTimestamps_SetStart)(&mut ts, start);
                }
                if let Some(end) = prepared.end {
                    (lib.Discord_ActivityTimestamps_SetEnd)(&mut ts, end);
                }
                (lib.Discord_Activity_SetTimestamps)(&mut activity, &mut ts);
                (lib.Discord_ActivityTimestamps_Drop)(&mut ts);
            }
        }
        // Optional large image: Discord Social SDK ActivityAssets accepts a registered
        // asset key or an external HTTPS image URL (1..300 chars, checked in prepare_activity).
        // SetLargeImage takes a pointer to Discord_String, like SetDetails/SetState.
        if let Some(url) = prepared.large_image.as_deref() {
            let mut assets = Opaque { opaque: ptr::null_mut() };
            (lib.Discord_ActivityAssets_Init)(&mut assets);
            if !assets.opaque.is_null() {
                let mut s = dstring(url);
                (lib.Discord_ActivityAssets_SetLargeImage)(&mut assets, &mut s);
                (lib.Discord_Activity_SetAssets)(&mut activity, &mut assets);
                (lib.Discord_ActivityAssets_Drop)(&mut assets);
            }
        }
        (lib.Discord_Client_UpdateRichPresence)(
            client,
            &mut activity,
            Some(on_presence),
            None,
            prepared.gen as usize as *mut c_void,
        );
        (lib.Discord_Activity_Drop)(&mut activity);
        true
    }

    fn diagnostics_json(st: &State, live_status: i32) -> String {
        format!(
            "{{\"ok\":true,\"status\":{},\"statusName\":\"{}\",\"statusError\":{},\"statusErrorName\":\"{}\",\"statusDetail\":{},\"installed\":{},\"path\":\"{}\",\"authState\":{},\"eventGen\":{},\"eventOk\":{},\"eventError\":\"{}\",\"resultGen\":{},\"resultOk\":{},\"resultType\":{},\"resultTypeName\":\"{}\",\"errorCode\":{},\"httpStatus\":{},\"resultTime\":{},\"lastError\":\"{}\",\"statusTrail\":\"{}\",\"sendPath\":\"{}\",\"sendStatus\":{},\"sendStatusName\":\"{}\",\"sendStatusError\":{},\"sendStatusErrorName\":\"{}\",\"sendStatusDetail\":{},\"sendTime\":{},\"activityFields\":\"{}\",\"sendTrail\":\"{}\",\"signedInFailure\":\"{}\",\"lastStep\":\"{}\"}}",
            live_status,
            status_name(live_status),
            st.status_error,
            client_error_name(st.status_error),
            st.status_detail,
            st.installed,
            path_name(st.mode),
            auth_state_num(st.auth_state),
            st.event_gen,
            if st.event_ok { "true" } else { "false" },
            json_escape(&st.event_error),
            st.result_gen,
            if st.result_ok { "true" } else { "false" },
            st.result_type,
            result_type_name(st.result_type),
            st.error_code,
            st.http_status,
            st.result_time,
            json_escape(&st.last_error),
            json_escape(&st.status_trail.join(" → ")),
            json_escape(&st.send_path),
            st.send_status,
            status_name(st.send_status),
            st.send_status_error,
            client_error_name(st.send_status_error),
            st.send_status_detail,
            st.send_time,
            json_escape(&st.last_activity),
            json_escape(&st.send_trail.join(" | ")),
            json_escape(&st.signed_in_failure),
            json_escape(&st.last_step)
        )
    }

    pub fn pump() -> String {
        let action = prepare_action();
        let (lib, mut client) = match STATE.lock() {
            Ok(g) => match g.as_ref() {
                Some(st) if st.inited && !st.client.opaque.is_null() => (st.lib, st.client),
                _ => (None, Opaque { opaque: ptr::null_mut() }),
            },
            Err(_) => return "{\"ok\":false}".to_string(),
        };
        let Some(lib) = lib else {
            return diagnostics_json(&State::new(None), 0);
        };
        unsafe {
            match action {
                Action::None => {}
                Action::UpdateToken(token) => {
                    mark_step("UpdateToken");
                    let attempt = STATE.lock().ok().and_then(|g| g.as_ref().map(|s| s.token_attempt)).unwrap_or(0);
                    (lib.Discord_Client_UpdateToken)(
                        &mut client,
                        TOKEN_BEARER,
                        dstring(&token),
                        Some(on_token),
                        None,
                        attempt as usize as *mut c_void,
                    );
                }
                Action::Connect => {
                    mark_step("Connect");
                    (lib.Discord_Client_Connect)(&mut client);
                }
                Action::Send(req) => {
                    let is_ready = STATE.lock().ok().and_then(|g| g.as_ref().map(|s| s.status == STATUS_READY)).unwrap_or(false);
                    if is_ready {
                        mark_step("Ready");
                    }
                    mark_step("send");
                    let prepared = prepare_activity(&req, now_sec());
                    if let Ok(mut guard) = STATE.lock() {
                        if let Some(st) = guard.as_mut() {
                            let now = now_sec();
                            st.send_path = path_name(st.mode).to_string();
                            st.send_status = st.status;
                            st.send_status_error = st.status_error;
                            st.send_status_detail = st.status_detail;
                            st.send_time = now;
                            st.last_activity = prepared.summary.clone();
                            st.send_trail.push(format!(
                                "{} UTC path={} status={}({}) error={}({}) detail={}",
                                hhmmss(now),
                                st.send_path,
                                status_name(st.status),
                                st.status,
                                client_error_name(st.status_error),
                                st.status_error,
                                st.status_detail
                            ));
                            if st.send_trail.len() > 4 {
                                let cut = st.send_trail.len() - 4;
                                st.send_trail.drain(0..cut);
                            }
                        }
                    }
                    if !send_activity(&lib, &mut client, &prepared) {
                        if let Ok(mut guard) = STATE.lock() {
                            if let Some(st) = guard.as_mut() {
                                st.sent_gen = 0;
                                set_result(st, req.gen, false, 6, 0, 0, "Discord activity could not be created.".to_string());
                            }
                        }
                    }
                }
            }
        }
        unsafe { (lib.Discord_RunCallbacks)(); }
        if let Ok(mut guard) = STATE.lock() {
            if let Some(st) = guard.as_mut() {
                if st.status == STATUS_READY && st.last_step != "send" && st.last_step != "Ready" {
                    write_step(st, "Ready");
                }
            }
        }
        post_process();
        let guard = match STATE.lock() {
            Ok(g) => g,
            Err(_) => return "{\"ok\":false}".to_string(),
        };
        let Some(st) = guard.as_ref() else {
            return diagnostics_json(&State::new(None), 0);
        };
        let live_status = if st.inited && !st.client.opaque.is_null() {
            let mut c = st.client;
            unsafe { (lib.Discord_Client_GetStatus)(&mut c) as i32 }
        } else {
            STATUS_DISCONNECTED
        };
        diagnostics_json(st, live_status)
    }

    pub fn clear() -> String {
        let (lib, client) = match STATE.lock() {
            Ok(mut g) => match g.as_mut() {
                Some(st) => {
                    st.pending = None;
                    st.gen = 0;
                    st.sent_gen = 0;
                    st.event_gen = 0;
                    st.event_ok = false;
                    st.event_error.clear();
                    if st.inited && !st.client.opaque.is_null() {
                        (st.lib, Some(st.client))
                    } else {
                        (None, None)
                    }
                }
                None => (None, None),
            },
            Err(_) => return "{\"ok\":false,\"error\":\"Discord state is busy.\"}".to_string(),
        };
        if let (Some(l), Some(c)) = (lib, client) {
            let mut c = c;
            unsafe { (l.Discord_Client_ClearRichPresence)(&mut c); }
        }
        "{\"ok\":true}".to_string()
    }

    pub fn shutdown() -> String {
        let (lib, client) = match STATE.lock() {
            Ok(mut g) => {
                let Some(st) = g.as_mut() else {
                    return "{\"ok\":true}".to_string();
                };
                let lib = st.lib;
                let client = st.client;
                let active = st.inited && !client.opaque.is_null();
                st.inited = false;
                st.client = Opaque { opaque: ptr::null_mut() };
                st.pending = None;
                st.gen = 0;
                st.sent_gen = 0;
                st.event_gen = 0;
                st.event_ok = false;
                st.event_error.clear();
                st.mode = Mode::None;
                st.auth_state = AuthState::None;
                st.connect_requested = false;
                st.auth_wait_ticks = 0;
                st.unauth_failed = false;
                st.signed_in_failure.clear();
                st.auth_error.clear();
                st.send_path.clear();
                st.last_activity.clear();
                st.send_trail.clear();
                st.send_status = 0;
                st.send_status_error = 0;
                st.send_status_detail = 0;
                st.send_time = 0;
                st.token.clear();
                st.installed = -1;
                st.status = STATUS_DISCONNECTED;
                st.status_error = 0;
                st.status_detail = 0;
                st.status_trail.clear();
                if active { (lib, Some(client)) } else { (None, None) }
            }
            Err(_) => return "{\"ok\":false,\"error\":\"Discord state is busy.\"}".to_string(),
        };
        if let (Some(l), Some(c)) = (lib, client) {
            let mut c = c;
            unsafe {
                (l.Discord_Client_ClearRichPresence)(&mut c);
                (l.Discord_Client_Disconnect)(&mut c);
                (l.Discord_Client_Drop)(&mut c);
            }
        }
        "{\"ok\":true}".to_string()
    }
}
