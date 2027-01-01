# Rustify Mobile 0.2.7.5

Branch: `apk/0.2.7.5` (source base `62da73ea5f13bd31871d05f1a1292d47fe87ef4f`, versionCode `20705`).

## Native death fix
- Root cause found in the 0.2.7.4 bridge: the new `Discord_Activity_SetName` call used the wrong C ABI. The SDK wrapper reads the name as a `Discord_String` value pair (data pointer in x1, length in x2); 0.2.7.4 passed a pointer to the struct and no length register. The wrapper then saw a garbage length and called libc++ abort. The Rust declaration and call now pass `DiscordString` by value.
- Saved step markers: service created, SDK class loaded, engine host activity attached, native library loaded, SDK constructed, UpdateToken, Connect, Ready, send. Written to `files/discord-last-step.txt` only on step change; read by the main app on next start and after death; shown in diagnostics and `Copy Discord info`.
- Real transparent `DiscordHostActivity` declared in the `:discord` process (not exported). Started only from the Settings switch; loads the SDK class, lets `DiscordSocialSdkInit` load the native library once, calls `setEngineActivity` on its main thread and finishes at once. The service no longer calls `System.loadLibrary`, so there is only one native load. SDK calls stay on the main Looper thread; callbacks do not call Client methods.
- One automatic retry after the first `:discord` death, with a different strategy (host Activity stays alive but is not touchable). After a second death the switch stays off with the honest line. Never a loop. A one-shot 5 s host-start guard runs only during activation and is removed on ready, failure or teardown; it does not run while idle.
- Local RPC remains the last-resort fallback after signed-in failure or with no token; its success is labelled unconfirmed.
- Preserved 0.2.7.2/0.2.7.3/0.2.7.4 isolation: SDK only in `:discord`, no SDK load at cold start, no idle cost, token phone-only, no client secret.

## Versions and notes
- App, Settings header, About, patch notes (0.2.7.5, 0.2.7.4, 0.2.7.3, 0.2.7.2, 0.2.7.1), Rust core, scripts, workflow, preview and README: `0.2.7.5` / `20705`.

## Checks
- `cargo test --no-default-features`: 24 passed
- `scripts/build-rust.sh`: passed
- `:app:compileReleaseKotlin`, `:app:assembleRelease`: passed
- `scripts/verify-apk.sh android-out/rustify-mobile-0.2.7.5-arm64-v8a.apk`: passed (v2 signature, version 0.2.7.5 / 20705, arm64 libs, 16 KB alignment, isolated :discord service and host Activity, one SDK load, guard rails)
- Strict and ultra audits: pending.

## APK
- File: `android-out/rustify-mobile-0.2.7.5-arm64-v8a.apk`
- Size: 32,250,339 bytes
- SHA-256: `a7c69dc0689058fa12e61c43280b111a0b127834f3742bae73804fadd62ef186`
- Signing: v2, CN=Rustify Mobile, O=twinighted, C=IN
