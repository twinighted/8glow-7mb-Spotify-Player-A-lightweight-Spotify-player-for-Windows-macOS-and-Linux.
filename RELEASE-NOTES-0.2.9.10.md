# Rustify Mobile 0.2.9.10

Clean edition. Version name 0.2.9.10, version code 20910. Same package and signing key.

## Fixes

- **Main thread freezes:** paused Settings and player screens no longer run the idle glass redraw clock. Frosted glass capture has a recursion guard, reuses one bitmap and refreshes less often. Audio route device checks run on a worker thread, and notification and media metadata work runs on the service worker.
- **CPU and memory:** idle glass motion, beat pulse and weather already stop when paused, hidden, screen off or no song. Paused screens now draw no idle frames. Frosted backdrop memory is reused instead of allocated at each refresh.
- **Silent playback:** if the audible position does not move for about one second while playing, the engine reopens the output at the current position. If it is still silent after the second check, it pauses at the real position and logs the reason. The progress bar follows the audio clock and stops extrapolating when the clock is silent.
- **TikTok focus:** the media service requests AudioFocus for music and ignores transient loss and duck requests. It pauses only on a permanent loss or a call.
- **Startup settings error:** `settingsGet` now returns an `ok` reply with the settings object. Old settings files load tolerantly: unknown legacy keys and a wrong-typed field do not reset the other values. `playerSetNormalize` returns success before the first player exists; the saved value applies when the player starts.
- **Quick startup removed:** the switch, stored key, splash skip code and related labels are removed. Every fresh launch runs the full splash and warm-up.
- **Double tap to like:** double tap on the full player cover or the mini player cover likes or unlikes the song with a short heart confirmation. It never seeks. The star stays removed.
