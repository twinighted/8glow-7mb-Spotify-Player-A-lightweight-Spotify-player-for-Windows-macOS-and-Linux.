# Rustify Mobile 0.2.7.7

Branch: `apk/0.2.7.7` (source base `e9ba44d130a3f9760faa39fb621cefbd7ed4067b`, versionCode `20707`).

## Discord gateway Rich Presence
- **New path**: `DiscordGatewayClient.kt` is a main-process Kotlin RFC 6455 WebSocket client over TLS, written from Discord's public gateway protocol documentation. It connects to `wss://gateway.discord.gg/?v=10&encoding=json`, waits for HELLO, sends IDENTIFY with the saved Discord OAuth token, capabilities `69680`, intents `952897536` and Android properties, waits for READY, heartbeats (op 1) with the last sequence and checks ACK, and sends PRESENCE_UPDATE (op 3). It drops and reconnects with backoff (1 s doubling to 60 s) on socket loss; fatal close codes 4004 and 4010-4014 stop with an honest error instead of looping.
- **Card content**: Playing activity type 0; name `Spotify` for the built-in app id, and for a custom app id the app's registered name fetched from Discord's public `applications/{id}/rpc` endpoint on the background sender thread (fallback `Spotify`); details `Listening to <song>` or the user's template; state `<song> by <artist>` or the user's order with optional album; start/end timestamps in milliseconds; cover as `assets.large_image` URL only when Show song cover is on and the URL is HTTPS of 300 characters or fewer; `platform: android`; top-level `status: online`, `afk: false`, `since: null`. Idle text, the switch, sign out and reset are kept.
- **Lifecycle**: track change sends a new presence directly (no clear first); pause/resume follows the Idle text rule; switch off, real stop, pause with empty Idle text, sign out and teardown clear and close the socket. The gateway runs only while the switch is on and a card is active, with no polling when music is stopped, no wake lock and no extra alarm. The socket stays up in the background and with the screen off while music plays.
- **Non-blocking UI**: all DNS, TLS, WebSocket, heartbeat and reconnect work runs on daemon gateway threads. The switch and diagnostics never wait on a service, native library or handshake. Without a valid Discord token the switch stays off and Settings and diagnostics explain plainly that Discord sign-in is needed; sign-in stays optional for the rest of the app.
- **Old SDK path kept**: `DiscordRichPresence.kt`, `DiscordPresenceProtocol.kt`, `DiscordPresenceService.kt`, `DiscordHostActivity.kt`, `rust/src/discord.rs`, the jars and `libdiscord_partner_sdk.so` remain in the build as they were for phone comparison. The new path never calls or starts them. `scripts/verify-apk.sh` checks they are present and unused by app code.
- **Freeze fixed**: 0.2.7.6 froze when the old path bound the `:discord` service and kept a transparent host Activity alive over the app. The new path has no service bind, no host Activity and no native SDK load, so that freeze cannot happen on it.
- **Diagnostics**: gateway socket state, gateway session state, token state (never the token), last presence send result, activity fields sent, last error and last saved step, shown in Settings, Copy Discord info and the Crash log row. The last step is also saved to `files/discord-last-step.txt`.
- **Versions and docs**: app, Rust core, scripts, workflow, preview, README and docs are `0.2.7.7` / `20707`. In-app patch notes list 0.2.7.7 then 0.2.7.6.
- **Licence note**: Echo Music was read only as a reference for the method. Its GPL-3.0 code was not copied or adapted; the gateway and RFC 6455 implementation is our own from Discord's protocol documentation and RFC 6455.

## Checks
- `cargo test --no-default-features`: 24 passed, 0 failed
- `scripts/build-rust.sh`: passed (arm64-v8a)
- `:app:compileReleaseKotlin`, `:app:assembleRelease`: passed
- `scripts/verify-apk.sh android-out/rustify-mobile-0.2.7.7-arm64-v8a.apk`: passed (v2 signature, version 0.2.7.7 / 20707, arm64 libs, 16 KB alignment, old SDK process kept present and dormant, new gateway classes and gateway host present, guard rails)
- Strict audit: no blocking source defect after fixes. Ultra audit: initial pass found blocking cross-session callback and heartbeat-lock issues; both fixed (session-aware client callbacks and heartbeat socket close outside the client lock), and the final ultra re-audit passed clean at source/build level.
- Residual phone-only checks: live gateway handshake/IDENTIFY/READY/heartbeat, switch responsiveness, background/screen-off staying power, track change, and whether Discord displays the raw `large_image` cover URL. If Discord ignores the raw URL on the phone test, the next round adds external-asset registration.
- Phone runtime checks remain: turn on the switch and confirm the app responds at once; open Discord and confirm the card stays, changes track and shows cover art.

## APK
- File: `android-out/rustify-mobile-0.2.7.7-arm64-v8a.apk`
- Size: 32,317,271 bytes
- SHA-256: `8e7fb6c3acd93f2c9aece13b5ff67e39ebe5d73f82815923d275def92a9a2d55`
- Signing: v2, CN=Rustify Mobile, O=twinighted, C=IN
