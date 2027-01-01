# Rustify Mobile 0.2.7.1

Bug-fix release for the launch crash on Android 16 (Poco X8, HyperOS 3.0.308). No feature changes from 0.2.7.

- APK: `android-out/rustify-mobile-0.2.7.1-arm64-v8a.apk`
- Size: `32,168,391` bytes
- SHA-256: `18bfad0f0c5170dbe3fd84e3dfae765a9ba60921013400d05d4c484aec67413c`
- Package: `io.github.twinighted.rustifymobile`, version `0.2.7.1` (20701)
- Min SDK: 33 (Android 13), target SDK: 36 (Android 16), arm64-v8a only
- Signing certificate SHA-256: `5879b963ddd328482c7ee9d14d55cf2d72ba007df8fc6ccbd871f60960a5d5c5` (CN=Rustify Mobile, O=twinighted, C=IN)

## What crashed

`RustifyApp.onCreate` called `DiscordRichPresence.init(this)` on every launch. That called `System.loadLibrary("discord_partner_sdk")`, and the native library raised `SIGTRAP` inside `JNI_OnLoad+492`. The most likely cause was a missing runtime class from the official AAR's `libwebrtc.jar`, which was not bundled in 0.2.7.

## What changed

- Removed `DiscordRichPresence.init(this)` and the import from `RustifyApp.onCreate`. Cold-start execution paths do not call `DiscordRichPresence` or load the SDK; runtime calls in `MainActivity` and `PlayerController` are gated by `AppState.discordRuntimeOn`, which is false at process start.
- `DiscordRichPresence.activate(context)` now loads the SDK lazily, only from the Settings switch when the user turns on Share playing song. The load is wrapped in `try/catch Throwable`; a failure keeps Rich Presence off, leaves the app running and shows "Discord status isn't available on this device". Turning the switch off resets runtime state so turning it on again re-attaches the current Activity.
- The saved setting is not acted on during cold start; the user turns the switch on in the current process to load the SDK.
- Added the official AAR's `libwebrtc.jar` (485,327 bytes, SHA-256 `905b281decc90bb5bec56c769c753952212f17cacbeba525939a385a16a41b8d`) next to `discord_partner_sdk.jar`. The old no-op `ContextUtils` Kotlin stub is removed because the real class is in the jar.
- Added the SDK manifest's `<queries>` entries for the Discord app, its RPC service and Custom Tabs. Unused microphone, Bluetooth, `AuthenticationActivity` and SDK `ForegroundService` entries stay removed.
- Proguard rules now match the SDK's `proguard.txt` (`org.webrtc.**` and `com.discord.**` kept).
- Version bumped to 0.2.7.1 (versionCode 20701) in the app, settings, header, core version, scripts, workflow and preview page.

## Checks

- `cargo test --no-default-features`: 24 passed.
- `:app:compileReleaseKotlin` and `:app:assembleRelease`: passed.
- `scripts/verify-apk.sh`: passed, including checks that `com.discord.org.webrtc.ContextUtils` and `com.discord.DiscordDecoderStreamManager` are in the APK dex and that `RustifyApp.kt` has no Discord Rich Presence/partner SDK reference.
- No phone, emulator or Discord runtime was available in the cloud build. The launch crash path is removed at code level; phone confirmation is still needed.

## Phone test list

1. Install over 0.2.7 and open the app on the Poco X8; it must reach the Home screen without crashing and with Discord off.
2. Open Settings → Discord connection; confirm the honest status text and that the app does not crash before turning the switch on.
3. Turn on Share playing song with a real app id; confirm the Discord card works if the SDK loads, or that a failed load shows "Discord status isn't available on this device" and the app keeps running.
4. Play/pause, hide the app and reopen it; confirm Rich Presence and the rest of the app behave as in 0.2.7.
