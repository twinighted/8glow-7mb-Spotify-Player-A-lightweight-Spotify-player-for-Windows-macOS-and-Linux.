# Rustify Mobile 0.2.9.1 Spyware

**Version name:** `0.2.9.1 Spyware`  
**Version code:** `20901`  
**App label:** Spotify  
**Type:** logging edition for one test phone. Not the official release.

## Same features as 0.2.9

Every feature of 0.2.9 stays exactly the same: pulse and haptics, Accurate pulses, BitChord player, normal player, Weather and effects, Home visualizer, Insane backgrounds, Discord member-list line and card clearing. The launcher icon stays unchanged: the default icon and the existing built-in vector glass icon.

## Logging layer (this build only)

- Samples every 0.1 seconds while the app process is open: app CPU %, total CPU %, GPU load, GPU memory, GPU temperature and GPU clock where the phone exposes them; app PSS, native heap, Java heap, total RAM used, free RAM, peak RAM and the RAM jump; battery %, temperature, charging state and plug; screen on/off; network type; FPS, average and peak frame time, slow frames, jank frames and dropped frames. Each line also records the peak/worst values for that 0.1 s window. Sampling never runs faster than 0.1 seconds.
- Event logs are written and flushed the moment they happen: taps, long presses, swipes and scrolls with screen and button name; screen open/close and load time; every setting change with old and new value; toggles; slider moves and tab circle drags; playback events with track, artist, position, quality and source; time to first sound, buffering and audio dropouts; BPM estimates, beat clock drift, pulse beats and haptic ticks with exact timing; saved beat map details per song; volume changes, headphone plug/unplug and audio route changes.
- Slowdowns: slow actions, frame drops over the limit with the screen shown, memory jumps, GC pauses, main thread stalls, slow startup, slow screen loads and slow network calls.
- Errors and crashes: Kotlin and Rust errors and failed calls, network and Discord failures, Discord gateway events (connect, reconnect, close code, card updates, member list), crash stack traces saved before the app closes, app start and exit lines, and a header line with the app version and device info.

## Log storage and export

- Logs are plain `.txt` files in the app files folder: `log-0001.txt`, `log-0002.txt` and so on.
- One file holds up to 25 MB; the next file starts at 25 MB. Old files are never deleted. There is no rotation cap and no automatic cleanup.
- Logs cannot be cleared inside this build. Clear cache and every in-app clear option leave the log files untouched. Only uninstalling the app removes them.
- Settings has a **Spyware logs** card with the list of log files and their sizes, the total size, and an **Export / Share logs** button that builds one combined `.txt` file and opens the Android share sheet.

## Build and checks

- Rust tests and BPM tests pass, including 44.1/48 kHz phase lock and 600 BPM runs.
- Release build and `scripts/verify-apk.sh` pass: version name `0.2.9.1 Spyware`, version code `20901`, label `Spotify`, signature, native library, 16 KB alignment and guard rails.
- No phone or emulator is available in the build environment. Phone readings, log files, export/share and logging CPU load still need a phone check.
