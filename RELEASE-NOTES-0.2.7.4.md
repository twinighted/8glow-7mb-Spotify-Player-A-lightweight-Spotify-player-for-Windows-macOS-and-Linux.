# Rustify Mobile 0.2.7.4

Branch: `apk/0.2.7.4` (source base `19fc4b034ba8643ca1c279413ea7dcc3a7ef1bce`, versionCode `20704`).

## Why

On the phone running 0.2.7.3, diagnostics showed:

```
Discord app installed: Yes
SDK client state: Local RPC mode — SDK WebSocket Disconnected (no Connect needed)
Last update result: Success (error code 0) at 11:33:07
Last error message: None.
```

Discord showed no card. The local RPC `Successful()` callback only means the RPC frame was accepted. The bundled SDK contains the string `Activity set successfully over RPC`, and Discord issue https://github.com/discord/discord-api-docs/issues/8576 confirms that the Android no-auth RPC path uses a headless session. That callback is not proof that Discord displayed the card.

## What changed

- **Signed-in client is primary**: `UpdateToken(Bearer, saved token)` -> `Connect()` -> wait for `Client::Status::Ready` -> `UpdateRichPresence`. No update is sent before Ready.
- **Exact failure reporting**: token rejection, client status error, or about 10 s stuck before Ready (existing 80 ms pump ticks only, no new timer) is stored with the exact client state, error name/code and detail. Local RPC is tried only after that final failure (or when no token exists) and only when the Discord app is installed.
- **Payload validation**: `ActivityTypes::Playing` (0), `SupportedPlatforms` Android (16), details/state only when 2 to 128 characters (invalid, empty or too long fields are dropped), start timestamp only when not in the future, end only when in the future, no external cover URL. Built-in app id sends the portal app name `Spotify`; custom app ids use the SDK default. Details still say `Listening to ...`.
- **App name check**: Discord docs say registered names use a restricted character set and `Activity::SetName` can override the displayed name; the SDK error enum has no protected-name error code. The app was not renamed.
- **Diagnostics**: now include send path, client status at each send, exact activity fields sent (including dropped fields), last update result with error code and time, signed-in attempt result, client state, installed state and last error. Same lines remain in the Crash log row with `Copy Discord info`.
- **Preserved**: SDK only in `:discord`, bound service only from Settings switch, no SDK load at cold start, zero idle cost, no wake locks/alarms, token phone-only, no client secret.

## Version

- App, Settings header, About, patch notes row (0.2.7.4, 0.2.7.3, 0.2.7.2, 0.2.7.1), Rust core, scripts, workflow, preview and README: `0.2.7.4` / `20704`.
- Known issue stays honestly because card visibility is not yet phone-tested after this change.

## Build and checks

- `cargo test --no-default-features`: 24 passed
- `scripts/build-rust.sh`: passed
- Gradle `:app:compileReleaseKotlin`, `:app:assembleRelease`: passed
- `scripts/verify-apk.sh android-out/rustify-mobile-0.2.7.4-arm64-v8a.apk`: passed

## APK

- File: `android-out/rustify-mobile-0.2.7.4-arm64-v8a.apk`
- Size: `32,231,723 bytes`
- SHA-256: `395086f6080b06fc38e5028e66326fdce6292b32330794a2b68b920aee8548ac`
