# Rustify Mobile 0.2.7.2

Process-isolation fix for Discord Rich Presence on top of 0.2.7.1. No feature changes from 0.2.7.1.

- APK: `android-out/rustify-mobile-0.2.7.2-arm64-v8a.apk`
- Size: `32,184,827` bytes
- SHA-256: `4169e8259002cef1078a6094df709ea5d1fbd0e5514aa4dec89d7431ce8e8a97`
- Package: `io.github.twinighted.rustifymobile`, version `0.2.7.2` (20702)
- Min SDK: 33 (Android 13), target SDK: 36 (Android 16), arm64-v8a only
- Signing certificate SHA-256: `5879b963ddd328482c7ee9d14d55cf2d72ba007df8fc6ccbd871f60960a5d5c5` (CN=Rustify Mobile, O=twinighted, C=IN)

## Why

A native abort inside `JNI_OnLoad` (SIGTRAP) or any other native crash in `libdiscord_partner_sdk.so` cannot be caught by Kotlin/Java `try/catch Throwable`. It kills the process. Moving the SDK into its own process makes a failed SDK load unable to kill the main app.

## What changed

- **Isolated process**: added `DiscordPresenceService` (`android:exported="false"`, `android:process=":discord"`) in `AndroidManifest.xml`. It is bound only, started only from the Settings switch, never at cold start and never while Rich Presence is off. It tears down and stops itself on deactivate/unbind and exits the `:discord` process (`Process.killProcess(Process.myPid())` in `onUnbind`) so the process cannot stay cached while Rich Presence is off. `RustifyApp.onCreate` returns early in `:discord`, so that process does not build the app controller, player or Rust core init.
- **All SDK work and Rich Presence card building in the service**: `System.loadLibrary("discord_partner_sdk")`, `DiscordSocialSdkInit.setEngineActivity`, all `Core.discordAvailable/Start/Update/Clear/Pump/Shutdown` calls, the 80 ms callback pump while a card is active in front, Rich Presence card payload building from raw track state and saved card settings (through the shared `DiscordCard` helper, which Settings also uses for its local preview), and teardown run in `DiscordPresenceService.kt` / the `:discord` process. The main process never loads the SDK and does not build or send a Rich Presence card. `libwebrtc.jar` stays bundled, and the service passes an `EngineHostActivity` shell attached to the service application context instead of the main Activity.
- **Small Messenger interface**: `DiscordPresenceProtocol.kt` defines activate (app id and public key, with a 64-hex public key check in the service), set state (raw track state: title, artist, album, duration, art URL, position, playing/paused, visible), set sign-in state and deactivate, plus activation result and status replies. Replies echo an attempt id so stale messages cannot affect a retry. The service reads the saved Discord card settings from the app's `files/settings.json`. The optional Discord OAuth device flow stays plain HTTPS in the main process (it uses no SDK classes and must not start `:discord` while Rich Presence is off); only its sign-in state is sent to the service.
- **Death handling**: `DiscordRichPresence.kt` is a Messenger client using a fresh `ServiceConnection` and `IBinder.linkToDeath` recipient per attempt, plus `onServiceDisconnected` and `onBindingDied`. If `:discord` dies, the main app stays alive, Rich Presence is off, the settings switch stays off, `discord_presence` is saved as false and Settings shows "Discord status stopped on this device.". There is no crash, retry loop, wake lock or restart storm. Only a later tap on the switch makes one manual retry; if the retry starts before the old off-save finishes, its save callback restores the saved toggle to on.
- **Kept from 0.2.7.1**: cold start never touches the SDK or starts `:discord`; the saved toggle is ignored on cold start; `libwebrtc.jar`; SDK manifest `<queries>`; microphone, Bluetooth, `AuthenticationActivity` and SDK `ForegroundService` stay removed; honest "Discord status isn't available on this device." for an activation failure inside the service.
- **Zero idle cost**: no timers, polling, alarms or wake locks exist when the feature is off or idle. The `:discord` process does not exist while Rich Presence is off.
- **Version**: `0.2.7.2` (versionCode `20702`) in the app, Settings header, About, Patch notes row, Rust core version, scripts, workflow, preview and README.

## Checks

- `cargo test --no-default-features`: 24 passed.
- `:app:compileReleaseKotlin` and `:app:assembleRelease`: passed.
- `scripts/verify-apk.sh`: passed. It parses the APK manifest service element as a unit to check `DiscordPresenceService` is `exported=false` with `android:process=":discord"`; checks `System.loadLibrary("discord_partner_sdk")` exists only in `DiscordPresenceService.kt`; checks the service dex class references `DiscordSocialSdkInit` and `loadLibrary`; and checks the `DiscordRichPresence` dex class has no SDK, loadLibrary or service-class references. It also checks no `com.discord.socialsdk` / `DiscordSocialSdkInit` / `Core.discord*` references exist in Kotlin source outside that file.
- `aapt2 dump xmltree --file AndroidManifest.xml` shows:
  `A: android:name="io.github.twinighted.rustifymobile.core.DiscordPresenceService"`
  `A: android:exported=false`
  `A: android:process=":discord"`
- `dexdump` lists `DiscordPresenceService`, `DiscordPresenceProtocol` and the main-process `DiscordRichPresence` client in the APK dex; the main client references `android.os.Messenger` and contains no SDK load or SDK class references.
- No phone, emulator or Discord runtime was available in the cloud build. Native SIGTRAP isolation on the Poco X8 still needs a phone check.

## Phone test list

1. Install over 0.2.7.1 and launch; confirm the app reaches Home normally with Discord off and no `:discord` process in Developer options → Running services / `adb shell ps -A | grep ':discord'`.
2. Open Settings → Discord connection; confirm the switch is off and the status is the normal off line. Do not turn it on yet.
3. Turn on Share playing song; if a real Discord app id is set, confirm Presence works and `adb shell ps -A | grep ':discord'` now shows the separate `:discord` process.
4. Kill only the `:discord` process. `adb shell am kill <package>` cannot target one process and `adb shell kill` needs root/`adb root` or a debuggable build, so use whichever is available on the test setup: a rooted adb/emulator (`adb shell pidof io.github.twinighted.rustifymobile:discord`, then `adb shell su -c 'kill -9 <pid>'`), Android Studio's process list / Device Explorer "Stop process" for `:discord`, or Developer options → Running services → Rustify Mobile → `:discord` → Stop. Then confirm the main app stays open, Rich Presence is off, the switch is off and "Discord status stopped on this device." appears under it. Tap the switch again to make one manual retry. If the phone has no way to stop one process, this kill step cannot be run from stock adb; at minimum verify steps 1, 2, 3 and 5 and the banner/status text.
5. Turn the switch off; confirm `:discord` disappears. Hide the app and reopen it; confirm the background/paused behavior is the same as 0.2.7.1.
