# Rustify Mobile 0.2.7.3

Branch: `apk/0.2.7.3` (source base `8ea6c320e1abed897dc280248b189e57d2422ae9`, versionCode `20703`).

## Discord card send-path fix

- **Activity type**: sends `ActivityTypes::Playing` (0) instead of Listening. The visible wording stays: the details line carries the user's line template (default `Listening to <song>`), and the state line carries the song/artist line with optional album. Discord shows `Playing Spotify` as the automatic top line.
- **Supported platforms**: sets `SupportedPlatforms` to Android (16) on every activity.
- **Callback result**: every `UpdateRichPresence` callback is read and stored in native memory: success, `ErrorType`, `ErrorCode`, HTTP status, time and error text. Client status transitions are logged and the recent state trail is kept for diagnostics.
- **Local RPC first, signed-in fallback**: after `IsDiscordAppInstalled`, if the Discord app is installed the bridge first tries the official unauthenticated local RPC path (`SetApplicationId` + `UpdateRichPresence`, no `Connect()`; the SDK WebSocket stays `Disconnected` by design on this path). If that fails, it falls back to the signed-in SDK client path: `UpdateToken(Bearer, saved token)`, `Connect()`, wait for `Client::Status::Ready`, then send. It never sends on the signed-in path before `Ready`. If the client reports a status error before `Ready`, or stays at `Connecting`/another non-Ready state for about 10 s of the existing pump ticks (no new timer), the pending update becomes a visible failure with the exact state, error code and detail. The phone-only token is read inside the `:discord` service from the app's private SharedPreferences, passed to native memory only for this fallback, cleared on shutdown, never logged or returned, and no client secret is used.
- **Timestamps and assets**: start/end timestamps are Unix seconds while playing. Raw Spotify CDN cover URLs are no longer sent as external assets, so the card uses Discord's app icon and cannot fail because of cover art.
- **Diagnostics**: Settings has a small read-only block under the Discord switch with plain-English lines: Discord app installed, SDK client state (with error code/detail and recent state trail), last update result with error code and time, and last error message. The same lines appear in the About / Crash log row with a **Copy Discord info** button. No new timers, polling or background refresh; lines update only when the service reports a real change.
- **Preserved from 0.2.7.2**: SDK only in `:discord`, bound service started only from the Settings switch, no SDK load at cold start, death handling keeps the app alive with the switch off and the honest line, one manual retry per switch tap, zero idle cost, no wake locks or alarms. All other features unchanged.
- **Known issue**: `Discord card still may not appear` on some phones; the new Diagnostics block shows whether the Discord app is installed, the SDK client state, the last update result/error code/time and the last error message so the cause is visible without adb. This build was made in the cloud with no phone or Discord runtime, so the actual card visibility is not yet verified.
- **Version**: `0.2.7.3` (versionCode `20703`) in the app, Settings header, About, patch notes row, Rust core version, scripts, workflow, preview and README. In-app patch notes list 0.2.7.3 first, then 0.2.7.2 and 0.2.7.1.

## APK

- File: `android-out/rustify-mobile-0.2.7.3-arm64-v8a.apk`
- Size: 32,219,023 bytes
- SHA-256: `b89c7446c3730123112d57bc03dff3cb2c13464b669606b2fce685d746c06fb5`
- Signed arm64-v8a release APK (same v2 development key as 0.2.7.2).

## Checks

- `cargo test --no-default-features`: 24 passed.
- `scripts/build-rust.sh`: built arm64-v8a `librustify_core.so`.
- `:app:compileReleaseKotlin` and `:app:assembleRelease`: passed.
- `scripts/verify-apk.sh android-out/rustify-mobile-0.2.7.3-arm64-v8a.apk`: passed (v2 signature, version 0.2.7.3/20703, target 36, minSdk 33, arm64-v8a, both native libs, 16 KB alignment, `:discord` service isolation and guard rails, banned permissions absent).
- No phone, emulator or Discord runtime was available in the cloud build. Native SDK behavior and actual Discord card visibility still need a phone check.

## Phone test list

1. Install over 0.2.7.2 and launch; confirm the app opens normally with Discord off and no `:discord` process in Developer options → Running services.
2. Open Settings → Discord connection, play a song, turn on Share playing song, and confirm the diagnostics block shows: Discord app installed: Yes; SDK client state (Local RPC mode, or Connecting → Ready on the signed-in fallback); Last update result: Success (error code 0) with a time; Last error message: None.
3. Check Discord: the account should show Playing Spotify with the details line `Listening to <song>` and the artist line under it. If no card appears, note the exact SDK client state, last result, error code/time and last error from the block (or tap Copy Discord info in the Crash log row).
4. If Local RPC mode reports a failure and you are signed in, confirm the fallback path shows Connecting → Ready before Last update result success. If it stays at Connecting or shows an error code, copy those exact lines.
5. Pause, resume, skip a song, hide the app and turn the switch off; confirm the card clears/updates as before and `:discord` disappears when the switch is off. Kill the `:discord` process once and confirm the app stays open, the switch turns off and "Discord status stopped on this device." appears.
