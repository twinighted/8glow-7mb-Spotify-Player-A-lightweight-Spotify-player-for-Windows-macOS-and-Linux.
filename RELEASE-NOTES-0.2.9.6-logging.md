# Rustify Mobile 0.2.9.6 Spyware (logging edition)

Rustify Mobile 0.2.9.6 Spyware is the logging edition built from the clean 0.2.9.6 commit `f25c23b` on branch `apk/0.2.9.6-logging`. The clean 0.2.9.6 build stays untouched on `apk/0.2.9.6`. The app label is `Spotify`, the package is `io.github.twinighted.rustifymobile`, versionCode stays `20906` so either edition installs over the other, and the version name is `0.2.9.6 Spyware`. The APK file is `android-out/rustify-mobile-0.2.9.6-logging-arm64-v8a.apk`.

Haptics and the beat engine keep the exact 0.2.9.6 behaviour. All 0.2.9.4 Spyware telemetry is ported: CPU, GPU and RAM samples every 0.1 seconds, taps, screens, settings and playback changes, errors, 25 MB `.txt` files that roll over and are never deleted, no in-app clear, Export and Share in Settings, MARK on long press, and wall-clock plus milliseconds-since-start on every line.

## New telemetry in this edition

1. A 50-entry ring buffer of user actions (tap, screen, setting, track, queue, skip) writes in full when a crash or a main-thread ANR stall is captured.
2. Per-song loudness in LUFS and peak in dB sit next to decode, track change and first-sound lines.
3. Per-screen screen-on and screen-off time, plus total screen-on and screen-off time per session.
4. Frame drops are attributed per active visual effect on separate `FRAME effect=...` lines (rain, moon, glow, pulse, blur, filler, animations and other weather effects) with an equal-split `dropsAttributed` value across active effects, plus scroll distance and scroll jank per screen. Isolated per-effect cost is not measured.
5. Audio focus gained, lost and ducked events include the reason and the delay before playback paused or ducked.
6. Logger self-cost logs average and maximum write time per line and the logger's CPU share of one core every minute.
7. The active settings profile is logged at startup and every profile change writes a `PROFILE changed` line.
8. Skips, repeats and queue edits log the tap-to-action delay; skips also log the tap-to-sound delay on the next track change.
9. Audio route changes to speaker, headset, Bluetooth or USB log the delay before sound resumes on the new route.
10. Free storage and cache size are written on the periodic system sample timer.
11. Per-song load splits cache load and network load in milliseconds and logs the source next to first sound.
12. Scroll jank frames and scroll distance are logged per screen while scrolling.
13. Charging state changes and phone temperature minimum and maximum are logged per session.
14. Recent process exits from the Android OS report (reason, status, importance, PSS, RSS, time, description) log as `KILL os_report`.
15. Network requests log the active transport (Wi-Fi, mobile or other) and load time per transport.
16. Token refresh timing logs start wall time, duration and success from the native engine; token values and auth headers are never passed to the logger.
17. App opens log the day, and session length and per-screen time log on exit and screen changes.
18. Cover art load failures log the song hash, art path and reason.

## Patch notes

The in-app patch notes of this logging build list both editions, every normal version and subversion from 0.2.3 up to 0.2.9.6, newest first, with 0.2.9.6 Spyware, 0.2.9.4 Spyware and 0.2.9.1 Spyware as their own entries.

## Checks

- Rust host tests pass, the release APK builds, and `scripts/verify-apk.sh` passes the logging guard and the clean-edition absence guard.
- The logging guard checks SpyLogger and SpyLogProvider are present, the 25 MB rollover constant is unchanged, no delete or rename call exists, no secret or auth header is referenced, and the APK dex carries the logging classes and `0.2.9.6 Spyware` strings.
- The clean check inspects the `apk/0.2.9.6` commit and the clean APK dex and confirms zero logging files, references or symbols.

## What could not be logged without a phone

- Exact frame draw cost per effect is not measured; frame drops are split equally across active visual effects and marked `attribution=equal_split`.
- Rollover bounds each log file at 25 MB, but files are never deleted by requirement, so total log storage grows by about 25 MB per rollover and is not capped in total.
- Repeat and queue edits log tap-to-action delay; the following track change logs tap-to-sound delay since the last tap.
- Android does not expose its own ANR last lines to the app; the app writes its own 50-action ring on a long main-thread stall.
- Typing text and chat text are never read or logged.
- Exact OS kill reasons for all background deaths are only available from Android's historical exit report on API 30 and newer, and only for recent exits.
- Phone runtime readings for focus ducking, route change delay, token refresh timing, per-effect drops and kill reports need a real phone check; host tests and build checks cannot exercise them.
