# Rustify Mobile 0.2.9.7 Spyware (logging edition)

Rustify Mobile 0.2.9.7 Spyware is the logging edition built from the clean 0.2.9.7 commit `2348832` on branch `apk/0.2.9.7-logging`. The clean 0.2.9.7 build stays untouched on `apk/0.2.9.7`. The package is `io.github.twinighted.rustifymobile`, versionCode stays `20907` so either edition installs over the other, and the version name is `0.2.9.7 Spyware`. The APK file is `android-out/rustify-mobile-0.2.9.7-logging-arm64-v8a.apk`.

All 0.2.9.7 pulse, glow, glass, playback, haptics and beat behaviour stay the same as the clean build. The full 0.2.9.6 Spyware telemetry list (parts A, B, C and D) is carried forward: CPU, GPU and RAM samples every 0.1 seconds, taps, screens, settings and playback changes, errors, 25 MB `.txt` files that roll over and are never deleted, no in-app clear, Clear cache leaves logs untouched, wall clock and milliseconds since start on every line, and secrets redacted.

## New in this edition

1. Pulse style logged as `old_wave` or `linear` in `PULSE stats` and `VFX` lines and in every frame comparison bucket.
2. Pulse draw time per frame logged as average and maximum milliseconds in `PULSE stats`, measured from the pulse frame callback start to Android frame commit (draw plus commit), next to the pulse math time and frame interval.
3. Glow on/off, speed and opacity values logged as plain numbers on setting changes (`SET vfx`), in `GLOW state`, in every `GLOW draw` line and in the 5-second `VFX` summary.
4. Glow draw cost per frame logged in `GLOW draw` as average and maximum milliseconds across all dock outlines drawn in that frame, with the outline count.
5. Glass blur cost per card logged in `GLASS blur` as average and maximum milliseconds per frosted card draw, with card draw count, last card size and blur strength. Tab-strip blur cost logs separately on `GLASS blur tabStripDraws=...`, and the glass frame bucket counts both card and tab-strip blur as on.
6. Skip reasons logged in `VFX skip` (throttled to one line per minute per reason) when pulse, glow or glass blur is off, has no song, is hidden, in the background or has the screen off, and when no backdrop is ready. Lifecycle pause, stop, destroy and screen-off broadcasts write explicit skip lines for pulse, glow, glass blur and tab-strip blur. Battery saver state is logged on glow state changes.
7. Frame time comparison buckets: every display frame is added to `FRAME cmp` buckets by actual pulse activity and style (old vs linear vs off), glow active (on vs off) and frosted glass (on when card blur draws, off when a frosted card draws with blur skipped/off, none otherwise). Each 1-second window logs frames, average and maximum frame time per bucket; session totals appear in `FEATURE frameCmp=...`. The 0.1-second `SAMPLE` line stays at 10 Hz while glow, glass and comparison lines aggregate per second to limit log growth.
8. Plain-number settings changes for `pulse_linear`, `dock_glow`, `dock_glow_speed`, `dock_glow_opacity`, `tab_strip_blur` and `tab_blur_strength` log as `SET vfx key=... old=... new=...`.
9. Settings Spyware logs card keeps the crash-test row and the log export row, each with a short plain explanation and an impact label. Crash test is Low green and writes a marked `SPYWARE_CRASH_TEST` crash entry, stack trace and the last 50 actions to the log files without closing the app or changing the crash report. Log export is Medium orange and copies the combined log file to the app external files folder and share sheet. Log files is Low green.

## Patch notes

The in-app patch notes of this logging build list both editions, every normal version and subversion from 0.2.3 up to 0.2.9.7, newest first, with 0.2.9.7 Spyware as the top entry.

## Checks

- Rust host tests pass, the release APK builds, and `scripts/verify-apk.sh` passes the logging guard and the clean-edition absence guard.
- The logging guard checks SpyLogger and SpyLogProvider are present, the 25 MB rollover constant and runaway guards are unchanged, no delete or rename call exists, no secret or auth header is referenced, the new pulse, glow, glass, frame comparison and crash-test logging strings exist in source and APK dex, and the dex carries `0.2.9.7 Spyware`.
- The clean check inspects the `apk/0.2.9.7` commit and the clean APK dex and confirms zero logging files, references or symbols, and rejects the new logging markers.

## What a phone still must check

- Exact on-device pulse draw time, glow draw cost, glass blur cost and frame comparison numbers; host tests and build checks cannot exercise real rendering, GPU work or thermal throttling. Pulse draw uses Android frame commit timing; glow cost groups all outlines drawn in one display frame; glass on/off compares frosted cards with blur active vs blur skipped/off.
- Pulse feel at 600 BPM and on a 120 Hz screen, glow motion, battery saver half speed, and frosted glass contrast.
- Hidden, background, screen-off and no-song skip lines at runtime, and that the crash test writes its entry and appears in the exported log. The crash test is log-only and does not exercise the uncaught-exception handler or process death.
- Log rollover at 25 MB and export/share behavior on HyperOS and Android 16.
- Log storage grows by about 25 MB per rollover and is not capped in total because old files are never deleted.
- Typing text and chat text are never read or logged.
