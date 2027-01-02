# Rustify Mobile 0.2.9.13 (versionCode 20913)

Rustify Mobile 0.2.9.13 is built on top of 0.2.9.12. This is a clean edition only. The app label is `Spotify`; the package stays `io.github.twinighted.rustifymobile`; versionCode is `20913`; versionName is `0.2.9.13`; install-over-old keeps app data.

## Performance and glass
- The bending AGSL lens is removed from the dock and the mini player. The mini player and dock backdrop captures and the dock strip blur capture are removed too.
- The mini player keeps the same clean rounded glass pill with a thin white rim, cover art, song title, artist, progress, play and next.
- The dock and mini player use simple clear light glass: a cached tinted gradient, a soft top highlight and a thin rim. No black band and no hard rectangle sit behind either bar. Rows scroll under the glass.
- The full-screen fog patch is removed. Fog draws only inside the dock pill with the same slow drift. The fog toggle still works.
- The dock strip blur toggle now adds a light frost tint instead of a captured blur, because the capture was removed for frame cost.
- The dock glow rim, white outlines, rain, shaders and all other effects stay on.
- Slow idle glass sheen redraws at 30 Hz and weather redraws at up to 60 Hz. Pulses and the display refresh rate stay at 120 Hz. Avatars and switches skip idle glass frames, and glass pills reuse one cached sweep shader.
- Going from the player back to Home hides the player at once. Only Home, the shared cover/title overlay and the mini pill show, so the two screens never mix.

## Pulse engine
- Beat-map hits at the song position become fixed pulse events. Hits closer than 100 ms merge into one event with the stronger peak.
- Each pulse has a 40 ms soft attack that peaks on the beat, a 180 ms eased release and a continuous resting floor. A critically damped follower smooths the 120 Hz samples.
- The old style, Soft linear style, lyric and outline pulses, all-text pulses and thumbnail pulses use the same eased envelope. Fast songs up to 600 BPM do not strobe or snap to zero.
- Host pulse test covers 120, 180, 240, 300 and 600 BPM plus irregular break patterns. It checks one-frame drops, minimum pulse length, 100 ms hit merging and sync error.

## Kept from 0.2.9.12
- 120 Hz app refresh, culling, zero drawing when the app is minimized or in the background, quick resume, output-change pause, the silent watchdog, TikTok focus, double tap like, True Black, Fredoka One, English only and all settings toggles.

## Checks
- Host pulse test, host playing model, main-thread step test, Rust tests, release build and `scripts/verify-apk.sh`.
- Phone checks still needed for real CPU, frame times, GPU p99, memory and the look of the simplified glass.
