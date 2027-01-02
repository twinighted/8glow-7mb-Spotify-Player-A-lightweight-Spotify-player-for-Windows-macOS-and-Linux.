# Rustify Mobile 0.2.9.4 Spyware

Rustify Mobile 0.2.9.4 Spyware is a logging-only test edition of 0.2.9.3 for one tester. The tester build has every feature of 0.2.9.3 and adds telemetry capture across parts A, B, C and D where Android exposes them. Other readings are logged once at start as `unsupported: <name>` and listed in the tester report. No feature, look, timing, haptic or performance behavior changes. The normal 0.2.9.3 build stays clean and has no logging code. The app label is `Spotify`, the package stays `io.github.twinighted.rustifymobile`, versionCode is `20904`, and install-over-old keeps app data. The default launcher icon and the built-in vector glass icon are unchanged.

## What is logged

- **Every line**: wall clock in `yyyy-MM-dd HH:mm:ss.SSS` format plus milliseconds since app start. Events are written as they happen. Sampled numbers are written every 0.5 s or slower.
- **Files**: plain `.txt` files in the app files folder (`log-0001.txt`, `log-0002.txt` and so on). A file splits at 25 MB and a new file starts when full. Old log files are never deleted, trimmed or rotated. Writing rate is about 3 to 5 MB per hour on a normal day.
- **No off switch**: logging cannot be turned off or cleared inside the app. Clear cache removes streamed audio, cached art and lyrics and leaves the logs untouched. Only uninstalling the app removes the logs.
- **Settings card**: a Spyware logs card shows every log file, the file count and the total size, with Export and Share actions. Export writes one combined text file to the app's external files folder. Share opens the system share sheet with one combined text file and the subject `Rustify Mobile 0.2.9.4 Spyware logs`.
- **MARK bookmark**: a long press anywhere adds a timestamped `MARK` line to the logs, so the tester can find that moment later when the log is reviewed.
- **Privacy**: tokens, passwords, auth headers, cookies, the client secret, message text, lyrics, search text, profile names, song titles, artist names and other personal content are never logged. Stack traces carry frames only and no exception message text. A last-line filter redacts tokens, bearer values, JWTs, cookies, secrets and URL query strings. Network lines carry host, path without query, method, status, bytes up and down, timing, retries and reuse only.
- **Logger cost**: the logger records its own cost each minute: CPU milliseconds, bytes written, disk write time, dropped lines, and battery use with logging on compared to the 0.2.9.3 baseline.

## Telemetry coverage

- **Part A**: the existing readings from 0.2.9.1 Spyware stay: startup segments, memory, CPU, frames, battery, screen, network, storage, playback, downloads, lyrics, cache, Rust calls and feature use.
- **Part B**: the 50 additional readings are covered where Android exposes them: per-core CPU and frequency, big-core use, GPU load and memory where readable, RAM and PSS, Java and native heap, GC, frame percentiles, slow and jank frames, dropped frames, thread and file counts, sockets, battery temperature, current, charging, saver and doze, thermal status, screen state, network type and signal, cache and storage, minute and hourly summaries. Readings that are unavailable or not instrumented are logged once at start as `unsupported: <name>`.
- **Part C**: slowdowns and stalls, battery drain and cost, audio underruns and resampling, stability and crashes, and feature use.
- **Part D**: the 100 readings are covered where Android exposes them across startup, UI, pulse and timing, audio and playback, network and downloads, Discord, storage and system. Readings that Android does not allow without root or unsafe access, or that are not instrumented, are logged once at start as `unsupported: <name>` and listed in the tester report.

## Checks and limits

- Rust unit tests pass with `--no-default-features` (24 tests). Separate BPM and timing harness tests pass for click tracks up to 600 BPM, stream rates and long phase runs (8 and 4 tests).
- Rust core builds for arm64-v8a and `scripts/verify-apk.sh` checks version, label, signature, native library, OAuth/Discord values, 16 KB alignment and guard rails.
- No phone or emulator is available here. The friend tester runs a normal day of use, marks moments with a long press, and sends the exported or shared log from Settings → Spyware logs.
- Rust crate version is `0.2.9+20904` because Cargo requires three-part semver; the app and Rust `VERSION` string report `0.2.9.4`.
