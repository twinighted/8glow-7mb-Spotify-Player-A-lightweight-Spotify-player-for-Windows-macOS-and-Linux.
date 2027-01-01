# Discord Rich Presence in Rustify Mobile

Rustify Mobile bundles Discord's Social SDK for Android arm64 (`discord_partner_sdk.jar` + `libdiscord_partner_sdk.so`) and sends a real **Listening** activity to the Discord app on the same phone. No token or account sign-in is required for Rich Presence when the Discord app is installed and signed in: the native SDK connects over local RPC using only the Application ID.

## What is bundled

- `android/app/libs/discord_partner_sdk.jar` from `discord-social-sdk-android-arm64.zip` (sha256 `78313c23caf12156d3d162a3cf273e6273c1954f2406b64e47001e685bcd7c78`). It is added as a local dependency with `implementation(files("libs/discord_partner_sdk.jar"))`.
- `android/app/src/main/jniLibs/arm64-v8a/libdiscord_partner_sdk.so` (8.7 MB, built 2026-12-17, LOAD segment aligned to 16 KB / `0x4000`).
- The aar's `libwebrtc.jar` IS bundled as `app/libs/libwebrtc.jar` (485,327 bytes, `com.discord.org.webrtc` and `com.discord.DiscordDecoderStreamManager` classes) because `JNI_OnLoad` looks up those classes. Other ABI libraries, prefab metadata and C++ headers are not bundled.

## How it works

- `rust/src/discord.rs` loads `libdiscord_partner_sdk.so` with `dlopen`/`dlsym` and talks to the exported C API directly. The official wrapper jar is only used for the one engine-context call it owns: `com.discord.socialsdk.DiscordSocialSdkInit.setEngineActivity` needs `com.discord.org.webrtc.ContextUtils.initialize(Context)`, which comes from the real bundled `libwebrtc.jar` (the old tiny stub was removed).
- The native SDK is **never loaded at app startup**. `RustifyApp.onCreate` does not reference `DiscordRichPresence`; the saved setting is not acted on during cold start. The library is loaded lazily only when the user turns on Share playing song in Settings, inside `try/catch Throwable`. If loading or bridge setup fails, Rich Presence stays off and Settings shows "Discord status isn't available on this device". After lazy activation, the Activity is passed to `DiscordSocialSdkInit.setEngineActivity`.
- The real Rich Presence API is the C API in the `.so`, not the low-level wrapper `DiscordRpcClient` class in the jar (the jar only exposes connect/sendFrame/disconnect RPC transport methods). The bridge calls `Discord_Client_Init`, `Discord_Client_SetApplicationId`, `Discord_Client_SetStatusChangedCallback`, `Discord_Activity_Init`, `Discord_Activity_SetType` (2 = Listening), `Discord_Activity_SetDetails` / `SetState` / `SetAssets` / `SetTimestamps`, `Discord_Client_UpdateRichPresence`, `Discord_Client_ClearRichPresence`, `Discord_RunCallbacks` and `Discord_Client_Disconnect`. The no-auth path does not call Connect.
- No OAuth token is needed for this local Rich Presence path. The existing Discord OAuth2 device-flow sign-in stays optional in Settings and stores tokens only on this phone; tokens are never logged.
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
- The library is loaded lazily through `System.loadLibrary` on the user's Settings toggle (native libs stay compressed-free inside the APK, `extractNativeLibs=false`) and then resolved by the Rust bridge.
- While playing and in front, the bridge pumps `Discord_RunCallbacks` on an 80 ms foreground ticker; when only waiting for one update result it pumps just until the callback arrives. When paused with Idle text it sends the idle card once and stops pumping; when paused without idle text, hidden or with the screen off it clears/disconnects and no pump, retry timer or wake lock runs. `onDestroy` disconnects.
- The Rich Presence toggle is enabled before first load; turning it on loads the SDK lazily at that moment. After a failed load it stays disabled and the card shows "Discord status isn't available on this device".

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
