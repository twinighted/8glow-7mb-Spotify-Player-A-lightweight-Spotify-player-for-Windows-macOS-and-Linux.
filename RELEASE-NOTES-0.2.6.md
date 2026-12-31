# Rustify Mobile 0.2.6 (overglow build)

APK: `android-out/rustify-mobile-0.2.6-arm64-v8a.apk`
Size: 23 MB (23,106,122 bytes)
SHA-256: `6904ab46fd4de13e68411ce1553576e23eeb47c0d79af6c3a0c9d16b15e22c19`
Package: `io.github.twinighted.rustifymobile`, version 0.2.6 (20600), arm64-v8a, Android 13+ (minSdk 33, target 36).

## What changed

- After pairing sign-in the app loads real Spotify data and never shows demo playlists or demo songs. Demo preview is memory-only, signed-out only, and is not restored on the next start. The "Continue with demo preview" button on the login screen is removed.
- Home, Search, Library and detail screens use real Spotify tracks, artists and album art. Album art is decoded near its display size. Play sends the real track URI to the Rust engine so real audio plays, and the mini player shows the real song title, artist and art (its layout now measures its children instead of drawing an empty pill).
- "Local preview queue" and "Demo preview · no audio" labels only appear in the signed-out demo preview, never for real playback.
- Layout: bottom padding under the glass tab bar and mini player now never shrinks when a small IME inset is reported, so the last row of Home, Search, Library, detail and Settings clears the bar. The "End of queue" message is an inline pill inside the player column and no longer covers the lyrics.
- 429 and load failures: the Rust Web API applies a global backoff from `Retry-After` (default 60 s, cap 300 s), returns a friendly "Spotify is busy" message and clears the backoff on sign-in/sign-out. Failed Home, Search, Library, artist and DJ loads show a short message with Retry. A failed track shows a "Playback problem" card with Retry (replays the current queue/track) and Close. There is no silent fallback to demo tracks.
- Pairing requests `streaming`, `user-library-read`, `user-library-modify`, `user-follow-read`, `user-read-recently-played`, `user-top-read`, `playlist-read-private` and `playlist-read-collaborative` (plus harmless desktop-client extras). If Spotify's token grant line leaves out a needed scope, sign-in stops and shows: `Spotify did not grant access to: <scopes>. Open spotify.com/account/apps, remove Rustify Mobile, then sign in again.`
- On-device playback with the Rustify fork engine (`rustify-core`, `rustify-audio`, `rustify-player`). The phone plays full tracks itself through the Android AAudio sink. No second device is needed. No librespot.
- Real audio downloads are saved in the pinned offline store and play offline. Real Canvas video plays when Spotify returns a Canvas URL.
- Foreground service with a quiet notification and a partial wake lock for background and screen-off audio. No media keys, no MediaSession, no polling while paused or hidden.
- Tokens stay encrypted in the Android Keystore store. Old PKCE sessions are cleared once, so sign in again with the pairing code.
- Same look, splash, icon, crash log, watchdog and small Rust core. Same signing key as the previous 0.2.6 build.

## Known limits

- Not tested on a phone here: live sign-in approval, real audio output, the 429 card, background survival, downloads and Canvas still need a phone check.
- Spotify can rate-limit the audio key endpoint or Web API (HTTP 429) for pairing-flow sessions. The app shows "Spotify is busy" with the wait time and a Retry button; try again after that wait.
- The app does not ask for notification permission, so on Android 13+ the notification can be hidden in the drawer.
- If the queue ends while the app is hidden, the notification and wake lock can stay until the app is opened again.
- Demo preview has no audio and is only offered while signed out. Demo downloads keep metadata only.

This APK is signed with the test key in `android/rustify-mobile.keystore`.
