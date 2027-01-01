# Rustify Mobile 0.2.7.6

Branch: `apk/0.2.7.6` (source base `6401a4165292e727ab9513f5e007ca9e96e85f19`, versionCode `20706`).

## Background-persistence fix
- **What cleared the card**: `MainActivity.onPause()` and `onStop()` called `DiscordRichPresence.setForeground(false)`. That sent `visible=false` to the `:discord` service. `DiscordPresenceService.onSetState` copied it to `foreground`, `evaluateState()` saw `!foreground` and called `shutdownClient("Not sent: app is in the background.")`, which ran `Core.discordShutdown()` (`ClearRichPresence` + `Disconnect` + `Drop`). `MainActivity.onDestroy()` also called `DiscordRichPresence.shutdown()`, which sent deactivate and unbound the service; `onUnbind` killed `:discord`. That is why the card flashed for a split second and vanished when the user switched to Discord.
- **What keeps it alive now**: removed the foreground/visible flag from the protocol, client and service. The client binds with `applicationContext` (never an Activity), and Activity pause, stop and destroy never clear, deactivate or unbind. `MainActivity.onDestroy()` only calls `detachUi()` to drop Settings listeners. The service pumps callbacks and keeps/updates presence whenever a card is active or a send is pending, including in the background and with the screen off. The transparent `DiscordHostActivity` stays alive, touch-through (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`), with `finishOnTaskLaunch=false`; only service teardown finishes it.
- **Clearing and updates**: presence clears only on switch off, real playback stop, sign-out/app-session exit or service teardown; a new track replaces the old card directly (never clear first). Track change comes from background native playback events; pause, resume and sleep-timer stop also push the real playback state immediately. Saved death handling, one automatic retry, honest second-stop line, saved step markers, no loop and zero idle cost (no pump while idle, no wake locks or alarms) are kept.
- **Cover art**: Discord Social SDK 1.11 `ActivityAssets` large image accepts a registered asset key or external image URL of 1..300 characters. Added `Discord_ActivityAssets_Init` / `SetLargeImage` / `Drop` and `Discord_Activity_SetAssets`; when "Show song cover" is on (default) and the track has an HTTPS cover URL of at most 300 characters, it is sent as the large image; otherwise Discord shows the app icon. Diagnostics now report `assets=largeImage("...")` or `assets=omitted`.
- **Versions and notes**: app, Settings, About, Rust core, scripts, workflow, preview and README are `0.2.7.6` / `20706`. In-app patch notes order: 0.2.7.6, 0.2.7.5, 0.2.7.4, 0.2.7.3, 0.2.7.2, 0.2.7.1. The "card does not appear" known issue is removed from 0.2.7.5 and later; the 0.2.7.4 cause is recorded as fixed: the wrong `Discord_Activity_SetName` call.
- **Scope**: no 0.2.8 work and no changes outside the Discord path (plus version strings).
- **Behavior notes**: pressing Back on the main Activity closes only the UI; the card stays while background music keeps playing (the playback service owns audio). Pause without Idle text is a real stop for the card and clears. A one-time automatic retry after a background `:discord` death still needs to start the transparent host Activity; Android background Activity-launch restrictions on some ROMs can affect that rare retry, while normal background operation uses the already-alive host.

## Checks
- `cargo test --no-default-features`: 24 passed
- `scripts/build-rust.sh`: passed
- `:app:compileReleaseKotlin`, `:app:assembleRelease`: passed
- `scripts/verify-apk.sh android-out/rustify-mobile-0.2.7.6-arm64-v8a.apk`: passed (v2 signature, version 0.2.7.6 / 20706, arm64 libs, 16 KB alignment, isolated :discord service and host Activity, one SDK load, background-persistence guard rails)
- Strict audit: clean after fixes. Ultra audit: no blocking findings; phone runtime checks remain for the real device.

## APK
- File: `android-out/rustify-mobile-0.2.7.6-arm64-v8a.apk`
- Size: 32,251,735 bytes
- SHA-256: `ea5e6f9a812be95ca70d56b8a75be154e10f66d61f473b98fec489865eaebdc1`
- Signing: v2, CN=Rustify Mobile, O=twinighted, C=IN
