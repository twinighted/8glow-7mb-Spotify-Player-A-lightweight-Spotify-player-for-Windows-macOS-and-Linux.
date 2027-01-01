#![allow(non_snake_case)]
//! Thin, safe wrapper around the real Discord Social SDK C API
//! (`libdiscord_partner_sdk.so`, arm64) for Rich Presence.
//!
//! On Android the SDK native library is loaded by the official wrapper jar
//! (`com.discord.socialsdk.DiscordSocialSdkInit`). This module opens the same
//! library with `dlopen`, looks up the exported `Discord_*` C functions, and
//! uses the official "Rich Presence without authentication" path:
//! `Discord_Client_SetApplicationId` + `Discord_Client_UpdateRichPresence`
//! (Listening activity), with `Discord_RunCallbacks` pumped only while the app
//! is in front and the feature is active. No token, socket, timer or wake lock
//! exists here; the caller stops and drops the client when hidden or paused.
//!
//! Host (Linux) builds have no SDK library, so every function reports that the
//! transport is unavailable and stays side-effect free.

/// JSON status for the Kotlin layer. `ok` is true only when the library and
/// the C symbols loaded. No secret value is ever returned.
pub fn start(app_id: u64) -> String {
    #[cfg(target_os = "android")]
    {
        imp::start(app_id)
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app_id;
        "{\"ok\":false,\"error\":\"Discord Social SDK is only available in the Android build.\"}".to_string()
    }
}

pub fn update(
    name: &str,
    details: &str,
    state: &str,
    large_image: &str,
    large_text: &str,
    start_sec: u64,
    end_sec: u64,
    gen: u64,
) -> String {
    #[cfg(target_os = "android")]
    {
        imp::update(name, details, state, large_image, large_text, start_sec, end_sec, gen)
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (name, details, state, large_image, large_text, start_sec, end_sec, gen);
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
        "{\"ok\":true,\"status\":0,\"eventGen\":0,\"eventOk\":false,\"eventError\":\"\"}".to_string()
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
    type PresenceCb = extern "C" fn(*mut Opaque, *mut c_void);

    #[link(name = "dl")]
    extern "C" {
        fn dlopen(filename: *const c_char, flag: c_int) -> *mut c_void;
        fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
    }

    const RTLD_NOW: c_int = 2;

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
        Discord_Client_UpdateRichPresence: fn(*mut Opaque, *mut Opaque, Option<PresenceCb>, FreeFn, *mut c_void) -> ();
        Discord_Client_ClearRichPresence: fn(*mut Opaque) -> ();
        Discord_Client_Disconnect: fn(*mut Opaque) -> ();
        Discord_Client_GetStatus: fn(*mut Opaque) -> c_int;
        Discord_Activity_Init: fn(*mut Opaque) -> ();
        Discord_Activity_Drop: fn(*mut Opaque) -> ();
        Discord_Activity_SetType: fn(*mut Opaque, c_int) -> ();
        Discord_Activity_SetName: fn(*mut Opaque, DiscordString) -> ();
        Discord_Activity_SetDetails: fn(*mut Opaque, *mut DiscordString) -> ();
        Discord_Activity_SetState: fn(*mut Opaque, *mut DiscordString) -> ();
        Discord_Activity_SetAssets: fn(*mut Opaque, *mut Opaque) -> ();
        Discord_Activity_SetTimestamps: fn(*mut Opaque, *mut Opaque) -> ();
        Discord_ActivityAssets_Init: fn(*mut Opaque) -> ();
        Discord_ActivityAssets_Drop: fn(*mut Opaque) -> ();
        Discord_ActivityAssets_SetLargeImage: fn(*mut Opaque, *mut DiscordString) -> ();
        Discord_ActivityAssets_SetLargeText: fn(*mut Opaque, *mut DiscordString) -> ();
        Discord_ActivityTimestamps_Init: fn(*mut Opaque) -> ();
        Discord_ActivityTimestamps_Drop: fn(*mut Opaque) -> ();
        Discord_ActivityTimestamps_SetStart: fn(*mut Opaque, u64) -> ();
        Discord_ActivityTimestamps_SetEnd: fn(*mut Opaque, u64) -> ();
        Discord_ClientResult_Successful: fn(*mut Opaque) -> bool;
        Discord_ClientResult_Error: fn(*mut Opaque, *mut DiscordString) -> ();
        Discord_ClientResult_ToString: fn(*mut Opaque, *mut DiscordString) -> ();
    }

    struct State {
        lib: Option<Lib>,
        client: Opaque,
        app_id: u64,
        gen: u64,
        status: i32,
        event_gen: u64,
        event_ok: bool,
        event_error: String,
        last_error: String,
        inited: bool,
    }

    static STATE: Mutex<Option<State>> = Mutex::new(None);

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

    extern "C" fn on_status(status: i32, _error: i32, _detail: i32, _user_data: *mut c_void) {
        if let Ok(mut guard) = STATE.lock() {
            if let Some(st) = guard.as_mut() {
                st.status = status;
            }
        }
    }

    extern "C" fn on_presence(result: *mut Opaque, user_data: *mut c_void) {
        let gen = user_data as usize as u64;
        let lib_opt = STATE.lock().ok().and_then(|g| g.as_ref().and_then(|s| s.lib));
        let Some(lib) = lib_opt else { return };
        let (ok, err) = unsafe {
            if result.is_null() {
                (false, "Discord returned no result.".to_string())
            } else if (lib.Discord_ClientResult_Successful)(result) {
                (true, String::new())
            } else {
                let mut s = DiscordString { ptr: ptr::null_mut(), size: 0 };
                (lib.Discord_ClientResult_Error)(result, &mut s);
                let mut msg = take_sdk_string(&lib, s);
                if msg.trim().is_empty() {
                    let mut s2 = DiscordString { ptr: ptr::null_mut(), size: 0 };
                    (lib.Discord_ClientResult_ToString)(result, &mut s2);
                    msg = take_sdk_string(&lib, s2);
                }
                (false, if msg.trim().is_empty() { "Discord rejected the presence update.".to_string() } else { msg.trim().to_string() })
            }
        };
        if let Ok(mut guard) = STATE.lock() {
            if let Some(st) = guard.as_mut() {
                if st.gen == gen {
                    st.event_gen = gen;
                    st.event_ok = ok;
                    st.event_error = err;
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
        let lib = unsafe { open_lib() };
        match lib {
            Some(l) => {
                *guard = Some(State {
                    lib: Some(l),
                    client: Opaque { opaque: ptr::null_mut() },
                    app_id: 0,
                    gen: 0,
                    status: 0,
                    event_gen: 0,
                    event_ok: false,
                    event_error: String::new(),
                    last_error: String::new(),
                    inited: false,
                });
                true
            }
            None => false,
        }
    }

    pub fn start(app_id: u64) -> String {
        if app_id == 0 {
            return "{\"ok\":false,\"error\":\"Enter a Discord Application ID first.\"}".to_string();
        }
        let mut guard = match STATE.lock() {
            Ok(g) => g,
            Err(_) => return "{\"ok\":false,\"error\":\"Discord state is busy.\"}".to_string(),
        };
        if guard.is_none() {
            match unsafe { open_lib() } {
                Some(l) => {
                    *guard = Some(State {
                        lib: Some(l),
                        client: Opaque { opaque: ptr::null_mut() },
                        app_id: 0,
                        gen: 0,
                        status: 0,
                        event_gen: 0,
                        event_ok: false,
                        event_error: String::new(),
                        last_error: String::new(),
                        inited: false,
                    });
                }
                None => {
                    return "{\"ok\":false,\"error\":\"libdiscord_partner_sdk.so did not load on this phone.\"}".to_string();
                }
            }
        }
        let st = guard.as_mut().unwrap();
        let Some(lib) = st.lib else {
            return "{\"ok\":false,\"error\":\"Discord Social SDK is not loaded.\"}".to_string();
        };
        unsafe {
            if st.inited {
                if !st.client.opaque.is_null() {
                    (lib.Discord_Client_Disconnect)(&mut st.client);
                    (lib.Discord_Client_Drop)(&mut st.client);
                }
                st.inited = false;
                st.client = Opaque { opaque: ptr::null_mut() };
            }
            (lib.Discord_Client_Init)(&mut st.client);
            if st.client.opaque.is_null() {
                return "{\"ok\":false,\"error\":\"Discord SDK client could not start.\"}".to_string();
            }
            st.inited = true;
            st.app_id = app_id;
            st.status = 0;
            st.gen = 0;
            st.event_gen = 0;
            st.event_ok = false;
            st.event_error.clear();
            st.last_error.clear();
            (lib.Discord_Client_SetApplicationId)(&mut st.client, app_id);
            (lib.Discord_Client_SetStatusChangedCallback)(&mut st.client, Some(on_status), None, ptr::null_mut());
        }
        "{\"ok\":true}".to_string()
    }

    #[allow(clippy::too_many_arguments)]
    pub fn update(
        name: &str,
        details: &str,
        state: &str,
        large_image: &str,
        large_text: &str,
        start_sec: u64,
        end_sec: u64,
        gen: u64,
    ) -> String {
        let mut guard = match STATE.lock() {
            Ok(g) => g,
            Err(_) => return "{\"ok\":false,\"error\":\"Discord state is busy.\"}".to_string(),
        };
        let Some(st) = guard.as_mut() else {
            return "{\"ok\":false,\"error\":\"Discord Social SDK is not started.\"}".to_string();
        };
        let Some(lib) = st.lib else {
            return "{\"ok\":false,\"error\":\"Discord Social SDK is not loaded.\"}".to_string();
        };
        if !st.inited || st.client.opaque.is_null() {
            return "{\"ok\":false,\"error\":\"Discord Social SDK is not started.\"}".to_string();
        }
        st.gen = gen;
        // event_gen stays 0 until the SDK result callback confirms success or failure.
        st.event_gen = 0;
        st.event_ok = false;
        st.event_error.clear();
        let mut client = st.client;
        let mut activity = Opaque { opaque: ptr::null_mut() };
        unsafe {
            (lib.Discord_Activity_Init)(&mut activity);
            if activity.opaque.is_null() {
                return "{\"ok\":false,\"error\":\"Discord activity could not be created.\"}".to_string();
            }
            // 2 = Discord_ActivityTypes_Listening
            (lib.Discord_Activity_SetType)(&mut activity, 2);
            if !name.is_empty() {
                (lib.Discord_Activity_SetName)(&mut activity, dstring(name));
            }
            if !details.is_empty() {
                let mut s = dstring(details);
                (lib.Discord_Activity_SetDetails)(&mut activity, &mut s);
            }
            if !state.is_empty() {
                let mut s = dstring(state);
                (lib.Discord_Activity_SetState)(&mut activity, &mut s);
            }
            if !large_image.is_empty() || !large_text.is_empty() {
                let mut assets = Opaque { opaque: ptr::null_mut() };
                (lib.Discord_ActivityAssets_Init)(&mut assets);
                if !assets.opaque.is_null() {
                    if !large_image.is_empty() {
                        let mut s = dstring(large_image);
                        (lib.Discord_ActivityAssets_SetLargeImage)(&mut assets, &mut s);
                    }
                    if !large_text.is_empty() {
                        let mut s = dstring(large_text);
                        (lib.Discord_ActivityAssets_SetLargeText)(&mut assets, &mut s);
                    }
                    (lib.Discord_Activity_SetAssets)(&mut activity, &mut assets);
                    (lib.Discord_ActivityAssets_Drop)(&mut assets);
                }
            }
            if start_sec > 0 || end_sec > 0 {
                let mut ts = Opaque { opaque: ptr::null_mut() };
                (lib.Discord_ActivityTimestamps_Init)(&mut ts);
                if !ts.opaque.is_null() {
                    if start_sec > 0 {
                        (lib.Discord_ActivityTimestamps_SetStart)(&mut ts, start_sec);
                    }
                    if end_sec > 0 {
                        (lib.Discord_ActivityTimestamps_SetEnd)(&mut ts, end_sec);
                    }
                    (lib.Discord_Activity_SetTimestamps)(&mut activity, &mut ts);
                    (lib.Discord_ActivityTimestamps_Drop)(&mut ts);
                }
            }
        }
        // Release the lock before the SDK call so a synchronous callback cannot deadlock.
        drop(guard);
        unsafe {
            (lib.Discord_Client_UpdateRichPresence)(
                &mut client,
                &mut activity,
                Some(on_presence),
                None,
                gen as usize as *mut c_void,
            );
            (lib.Discord_Activity_Drop)(&mut activity);
        }
        "{\"ok\":true}".to_string()
    }

    pub fn clear() -> String {
        let (lib, client) = match STATE.lock() {
            Ok(g) => match g.as_ref() {
                Some(st) if st.inited && !st.client.opaque.is_null() => (st.lib, st.client),
                _ => (None, Opaque { opaque: ptr::null_mut() }),
            },
            Err(_) => return "{\"ok\":false,\"error\":\"Discord state is busy.\"}".to_string(),
        };
        if let Some(l) = lib {
            if !client.opaque.is_null() {
                let mut c = client;
                unsafe { (l.Discord_Client_ClearRichPresence)(&mut c); }
            }
        }
        "{\"ok\":true}".to_string()
    }

    pub fn pump() -> String {
        // Copy the raw pointer/function table, release the lock, then run callbacks so a
        // callback on this same thread can take the lock without deadlocking.
        let (lib, do_pump) = match STATE.lock() {
            Ok(g) => match g.as_ref() {
                Some(st) => (st.lib, st.inited && !st.client.opaque.is_null()),
                None => (None, false),
            },
            Err(_) => (None, false),
        };
        if do_pump {
            if let Some(l) = lib {
                unsafe { (l.Discord_RunCallbacks)(); }
            }
        }
        let guard = match STATE.lock() {
            Ok(g) => g,
            Err(_) => return "{\"ok\":false}".to_string(),
        };
        let Some(st) = guard.as_ref() else {
            return "{\"ok\":true,\"status\":0,\"eventGen\":0,\"eventOk\":false,\"eventError\":\"\"}".to_string();
        };
        let status = if st.inited && !st.client.opaque.is_null() {
            if let Some(lib) = st.lib {
                unsafe { (lib.Discord_Client_GetStatus)(&mut Opaque { opaque: st.client.opaque }) }
            } else {
                0
            }
        } else {
            0
        };
        format!(
            "{{\"ok\":true,\"status\":{},\"eventGen\":{},\"eventOk\":{},\"eventError\":\"{}\"}}",
            status,
            st.event_gen,
            if st.event_ok { "true" } else { "false" },
            json_escape(&st.event_error)
        )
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
                st.gen = 0;
                st.event_gen = 0;
                st.event_ok = false;
                st.event_error.clear();
                st.status = 0;
                if active { (lib, client) } else { (None, client) }
            }
            Err(_) => return "{\"ok\":false,\"error\":\"Discord state is busy.\"}".to_string(),
        };
        if let Some(l) = lib {
            if !client.opaque.is_null() {
                let mut c = client;
                unsafe {
                    (l.Discord_Client_ClearRichPresence)(&mut c);
                    (l.Discord_Client_Disconnect)(&mut c);
                    (l.Discord_Client_Drop)(&mut c);
                }
            }
        }
        "{\"ok\":true}".to_string()
    }

    // Keep the Mutex symbol referenced on all targets (the module uses it only on Android).
    #[allow(dead_code)]
    fn _uses_mutex(_m: &Mutex<()>) {}
}
