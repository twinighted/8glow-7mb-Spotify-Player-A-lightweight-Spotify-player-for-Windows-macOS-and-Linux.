# Rustify Mobile 0.2.8

Rustify Mobile 0.2.8 is built on top of 0.2.7.8. The app label is `Spotify`; the package stays `io.github.twinighted.rustifymobile` and the launcher icon is unchanged.

## Discord card (official Spotify look)

- Rich Presence activity type is Listening (2) and the activity name is `Spotify`. Discord writes the heading "Listening to Spotify".
- `details` is the song title and `state` is the artists joined with `, `.
- `timestamps` start and end while playing, so Discord draws the progress bar with times. Timestamps update on pause, resume, seek and song change.
- `status_display_type` is NAME (0), so the member list reads "Listening to Spotify".
- Cover art still uses Discord external asset registration. OAuth scope `openid sdk.social_layer_presence`, Bearer token on gateway v10, intents 0 and capabilities 0 stay the same.
- Pausing keeps the song and artist card without the moving time bar; resuming sends new timestamps.

## Glass VFX

- Off, Normal and Insane Glass VFX modes. Insane adds stronger glow, bloom, saturation, deeper particles and a stronger bass-driven art rim.
- Four VFX options: Bass-driven art rim and glow, Beat-bouncing dock icons, Soft play/pause fade, Cover-colour drift.
- Text keeps its bounds; pills no longer scale their text during the beat pulse.

## Settings

- Every setting has a short plain explanation and an impact label: Low green, Medium orange, High red, Massive red with a battery warning.
- New settings: Glass VFX mode, four VFX switches, haptic strength, Haptics everywhere, Centre lyrics, BitChord player style and the optional transport glass circle.

## Haptics and beat pulse

- Haptic pulse is on by default and stronger than before (default strength 0.75, amplitude about 208 on phones with amplitude control).
- Light-to-strong Haptic strength slider and Haptics everywhere switch for buttons, switches, chips, slider touches, the mini player, dock tabs and other controls.
- Beat clock supports 40 to 600 BPM. Above 200 BPM it skips every other beat, so a 600 BPM click track ticks once every 200 ms.
- The pulse stops and cancels the vibrator when the app is paused or hidden or the screen is off.

## BitChord player style (off by default)

- Cover art fills the top edge to edge, with blurred and dimmed art behind.
- Title and artist sit over the art bottom-left; the star and more dots sit on the right.
- Tiny note row, thin progress bar with times, plain white previous, play/pause and next with an optional glass circle behind them, volume slider with speaker ends, and a bottom row with lyrics, device and queue.
- No cast icon. No BitChord tab bar, icons or logo are used.

## CPU and RAM work

- Cover art decodes at display size with a 6 MB memory LRU.
- The dock drag no longer captures and blur-draws a snapshot bitmap; the bubble is one clean shape that glides.
- Palette drift and weather effects stop when disabled, hidden or paused.
- Weather particle caps are lower and per-frame allocations are reduced.
- Blur stays on the bottom strip; hidden animations stop.

## Patch notes page

- New in-app page lists shipped versions from 0.2.8 down to 0.2.3, newest first.
- Each version has four icons and 0 to 100% bars for UI, Stability, Interconnectivity and Performance. Tapping an icon shows one line about the change.
- 0.2.8 has a "Not working yet / known issues" block.

## Other changes

- Removed the update checker path and all cast references. Neither exists in the active source.
- Removed the starter guide screen, Settings row and code.
- App display name is `Spotify`.
- Lyrics can be centred from Settings. The rest of the lyrics panel is unchanged.
- Hold Clear cache to choose songs, artwork or the whole cache. Saved downloads stay.
- Tab glass circle no longer splits or shows a pale blob while dragging; Transparent mode is see-through instead of hidden.
- Audio output changes pause cleanly and resume when the new output is ready.
- Mini player has a clear progress bar.
- Items moved to 0.2.8.1 are not started: local music Library, glass logo icon picker, start page picker, Quick startup, second rain design and strip blur behind the tab bar.

## Verification limits

- Rust host tests pass (24 tests) and the Kotlin release compile and APK build pass.
- Real phone CPU and RAM numbers, live Discord card appearance, haptic feel at high BPM, BitChord layout and audio-route changes still need a phone test. No phone is present in the build environment.
