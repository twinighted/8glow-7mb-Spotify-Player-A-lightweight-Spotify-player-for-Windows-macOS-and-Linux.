# Discord Rich Presence in Rustify Mobile

Rustify Mobile bundles Discord's Social SDK for Android arm64 (`discord_partner_sdk.jar` + `libdiscord_partner_sdk.so`) and sends a real **Listening** activity to the Discord app on the same phone. No token or account sign-in is required for Rich Presence when the Discord app is installed and signed in: the native SDK connects over local RPC using only the Application ID.

## What is bundled

- `android/app/libs/discord_partner_sdk.jar` from `discord-social-sdk-android-arm64.zip` (sha256 `78313c23caf12156d3d162a3cf273e6273c1954f2406b64e47001e685bcd7c78`). It is added as a local dependency with `implementation(files("libs/discord_partner_sdk.jar"))`.
- `android/app/src/main/jniLibs/arm64-v8a/libdiscord_partner_sdk.so` (8.7 MB, built 2026-12-17, LOAD segment aligned to 16 KB / `0x4000`).
- The aar's `libwebrtc.jar` IS bundled as `app/libs/libwebrtc.jar` (485,327 bytes, `com.discord.org.webrtc` and `com.discord.DiscordDecoderStreamManager` classes) because `JNI_OnLoad` looks up those classes. Other ABI libraries, prefab metadata and C++ headers are not bundled.

## How it works

- **Process isolation (0.2.7.2)**: all Rich Presence SDK work runs in `DiscordPresenceService`, declared with `android:process=":discord"` and `android:exported="false"`. The service is bound only, started only from the Share playing song switch in Settings, never at cold start and never while Rich Presence is off. It stops itself on deactivate, unbind and destroy; `onUnbind` tears down, stops the service and exits the `:discord` process (`Process.killProcess(Process.myPid())`) so it cannot linger as an empty cached process while Rich Presence is off. `RustifyApp.onCreate` returns early in `:discord`, so that process does not build the app controller, player or core init.
- **Main-process client**: `DiscordRichPresence.kt` contains no Discord SDK classes, no native library load and no card building. It binds the service only from the Settings switch and talks over a small `Messenger` protocol in `DiscordPresenceProtocol.kt`: `activate` (app id and public key), `set state` (raw track state: title, artist, album, duration, art URL, position, playing/paused, visible), `set sign-in state` and `deactivate`. The service builds the Listening card itself from that raw track state and the saved Discord card settings in the app's `files/settings.json` (shared private storage of the same app UID). The service pushes status and activation results back through a reply `Messenger`.
- **Death handling**: the main client uses `IBinder.linkToDeath`, `onServiceDisconnected` and `onBindingDied`, with one `ServiceConnection` and death recipient per activation attempt. Each request and reply carries an attempt id, so stale replies or a delayed death callback from an old bind cannot affect a new manual retry. If `:discord` dies (native abort in `JNI_OnLoad`, OOM, anything), the main app stays alive, Rich Presence is off, the settings switch stays off, `discord_presence` is saved as false and Settings shows "Discord status stopped on this device.". There is no retry loop, no wake lock and no restart storm. A later tap on the switch makes one manual retry; if that retry starts before the old off-save finishes, the save callback restores the saved toggle to on.
- `rust/src/discord.rs` loads `libdiscord_partner_sdk.so` with `dlopen`/`dlsym` and talks to the exported C API directly. The official wrapper jar is used inside the service process for the one engine-context call it owns: `com.discord.socialsdk.DiscordSocialSdkInit.setEngineActivity` needs `com.discord.org.webrtc.ContextUtils.initialize(Context)`, which comes from the real bundled `libwebrtc.jar` (the old tiny stub was removed). Because `:discord` has no Activity, the service passes an `EngineHostActivity` shell attached to the service application context; it is never shown.
- The native SDK is **never loaded at app startup** and the main process never executes `System.loadLibrary("discord_partner_sdk")`. The saved setting is not acted on during cold start. The service process is created only when the user turns on Share playing song in Settings; inside the service the load and bridge setup (including a 64-hex public key check) are wrapped in `try/catch Throwable`, and a failure keeps Rich Presence off with "Discord status isn't available on this device". A hard native abort kills only `:discord`; the main app handles binder death as above.
- The real Rich Presence API is the C API in the `.so`, not the low-level wrapper `DiscordRpcClient` class in the jar (the jar only exposes connect/sendFrame/disconnect RPC transport methods). The bridge calls `Discord_Client_Init`, `Discord_Client_SetApplicationId`, `Discord_Client_SetStatusChangedCallback`, `Discord_Activity_Init`, `Discord_Activity_SetType` (2 = Listening), `Discord_Activity_SetDetails` / `SetState` / `SetAssets` / `SetTimestamps`, `Discord_Client_UpdateRichPresence`, `Discord_Client_ClearRichPresence`, `Discord_RunCallbacks` and `Discord_Client_Disconnect`. The no-auth path does not call Connect.
- No OAuth token is needed for this local Rich Presence path. The existing Discord OAuth2 device-flow sign-in stays optional in Settings as plain HTTPS in the main process (it uses no SDK classes); only its sign-in state is passed to the service. Tokens stay only on this phone and are never logged.
- Status changes only after the SDK result callback confirms the update. Nothing is faked.

## Activity payload

- Heading: the `Line text` template (default `"Listening to {song}"`). Discord adds the "Listening to" activity type label; the bridge strips a leading `"Listening to "` from the template result so it is not doubled.
- Song/artist line: `{song}`, `{artist}`, `{album}` expand with real song data. Order is Song first or Artist first, joined by the custom Join words (default `"by"`). The song and artist sent are always real.
- Show album: adds the album name as the State line when available.
- Show progress: sets start/end timestamps while a song plays (the SDK supports timestamps).
- Card large image: the real current cover art URL when it is HTTPS and at most 300 characters; otherwise the app icon asset.
- Idle text: shown when paused or stopped if set; when empty, the card is cleared instead.
- All card settings are saved in Rust settings (`discord_line_template`, `discord_order`, `discord_join`, `discord_show_album`, `discord_show_progress`, `discord_card_cover`, `discord_idle_text`) and previewed live in Settings → Discord connection.

## Lifecycle and battery

- Updates are sent only when the song, play/pause state or card text changes.
- The library is loaded lazily inside `DiscordPresenceService` through `System.loadLibrary` on the user's Settings toggle (native libs stay compressed-free inside the APK, `extractNativeLibs=false`) and then resolved by the Rust bridge in the same `:discord` process.
- While playing and in front, the service pumps `Discord_RunCallbacks` on an 80 ms foreground ticker; when only waiting for one update result it pumps just until the callback arrives. When paused with Idle text it sends the idle card once and stops pumping; when paused without idle text, hidden or with the screen off it clears/disconnects and no pump, retry timer or wake lock runs. `onUnbind` and `onDestroy` clear, disconnect and stop the service; the process does not exist while the feature is off.
- The Rich Presence toggle is enabled before first load; turning it on binds the service and activates the SDK at that moment. After an activation failure it stays disabled and the card shows "Discord status isn't available on this device". After a `:discord` process death it turns off and stays enabled so the user can tap once to retry.

## What was removed from the SDK manifest

The merged manifest uses `tools:node="remove"` for `RECORD_AUDIO`, `FOREGROUND_SERVICE_MICROPHONE`, `MODIFY_AUDIO_SETTINGS`, `BLUETOOTH`, `BLUETOOTH_CONNECT`, `AuthenticationActivity` and the SDK's microphone `ForegroundService`. The app never asks for microphone permission, and only Rustify's own media playback service remains.

## Developer Portal

1. Open <https://discord.com/developers/applications> and pick your app.
2. Under **Discord Social SDK → Getting Started**, submit the short form so the Social SDK is enabled for that app.
3. Under **OAuth2**, turn on **Public Client** (needed for the optional browser device-flow sign-in).
4. Copy the **Application ID** into Settings → Discord connection. The **Public Key** box is kept for the SDK credentials; it is not used for Rich Presence.

Defaults stay in the app: Application ID `1588358877445882008`, Public Key `de6ed3a02f6edf8a36aa546147b58433a899923adcdf366b1462544835f05799`. On 2027-01-01 the default app id still returned `{"message": "Invalid client id", "code": 50023}` from `POST https://discord.com/api/v10/oauth2/device/authorize` (HTTP 401), so the optional sign-in still needs an app id with Public Client on. The no-auth Rich Presence path above uses the app id directly and still requires the Discord app on the phone to be installed and signed in.

## Security

- Tokens only live in the app's private storage on this phone and are never logged.
- The app talks only to Discord's local SDK transport for Rich Presence and to `discord.com` for the optional device-flow sign-in.
