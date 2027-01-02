# Rustify Mobile 0.2.9.14 (versionCode 20914)

Rustify Mobile 0.2.9.14 is built on top of 0.2.9.13. This is a clean edition only. The app label is `Spotify`; the package stays `io.github.twinighted.rustifymobile`; versionCode is `20914`; versionName is `0.2.9.14`; install-over-old keeps app data. Cached backgrounds are expected to look the same but still need a phone check.

## Rendering, CPU and memory pass
- The Home song background now draws at rest as one cached half-size bitmap instead of up to five full-screen shader fills. The cache is rebuilt only when the palette, glass setting, size, backdrop dim or idle state changes. During the short palette wash and idle fade the direct path is used, so the animation looks the same.
- The full-player backdrop uses the same cached approach for its artwork, veil, mist, glows and bottom fade. Insane mode drift and the AMOLED idle dim still draw over it. The cache is released when the player is hidden or detached and on memory pressure.
- The hidden song background is no longer drawn under the open opaque player, and the frosted-card snapshot no longer rasterizes it while the player covers the screen. The 650 ms frosted snapshot refresh and glass timing stay as in 0.2.9.13.
- Unused weather effect layers are set to `GONE` instead of staying mounted and invisible. Frozen and detached effects still draw nothing.
- Vector icon paths and helper paints are cached, so buttons, tab icons, labels and the mini player do not allocate paths on every draw.
- Mini player title and artist ellipsized labels are cached instead of being rebuilt on every pulse frame.
- Art views reuse their rounded clip path and image matrix between pulse redraws.
- The pulse target clock uses plain maps instead of weak maps for lighter lookups. The pulse clock, 120 Hz timing, event envelope, redraw thresholds, haptics, attack, release, merge, floor and follower stay the same as in 0.2.9.13.
- The artwork memory cache is capped at 3 MB instead of 4 MB. The glass backdrop cache is released on memory trim.
- Every 0.2.9.13 feature, toggle, effect, colour, True Black, Fredoka One, English-only text and glass, fog and pulse behaviour stays in place.

## Checks
- Host pulse engine test, host playing model, main-thread step test, Rust tests, release build and `scripts/verify-apk.sh`.
- Phone checks still needed for real CPU, frame times, GPU p99, memory and the look of the cached backgrounds.
