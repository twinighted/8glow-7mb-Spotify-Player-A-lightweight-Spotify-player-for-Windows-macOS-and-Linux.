# Rustify Mobile 0.2.6 (overglow build)

APK: `android-out/rustify-mobile-0.2.6-arm64-v8a.apk`
Size: 23 MB (23,076,618 bytes)
SHA-256: `f2b3dbf2a1ed5147451154b28d0f04c3d3d2338f55b9adb024fa26c51ced0f83`
Package: `io.github.twinighted.rustifymobile`, version 0.2.6 (20600), arm64-v8a, Android 13+ (minSdk 33, target 36).

## What changed

- On-device playback with the Rustify fork engine (`rustify-core`, `rustify-audio`, `rustify-player`). The phone plays full tracks itself through the Android AAudio sink. No second device is needed. No librespot.
- Sign in by browser pairing: the app shows a short code and opens `spotify.com/pair`.
- Real audio downloads are saved in the pinned offline store and play offline.
- Real Canvas video plays when Spotify returns a Canvas URL.
- Foreground service with a quiet notification and a partial wake lock for background and screen-off audio. No media keys, no MediaSession, no polling while paused or hidden.
- Tokens stay encrypted in the Android Keystore store. Old PKCE sessions are cleared once, so sign in again with the pairing code.
- Same look, splash, icon, crash log, watchdog and small Rust core.

## Known limits

- Not tested on a phone yet: live sign-in approval, audio output, background survival, downloads and Canvas still need a phone check.
- Spotify can rate-limit the audio key endpoint (HTTP 429) for pairing-flow sessions. Try again after a minute.
- The app does not ask for notification permission, so on Android 13+ the notification can be hidden in the drawer.
- If the queue ends while the app is hidden, the notification and wake lock can stay until the app is opened again.
- Demo preview has no audio. Demo downloads keep metadata only.

This APK is signed with the test key in `android/rustify-mobile.keystore`.
