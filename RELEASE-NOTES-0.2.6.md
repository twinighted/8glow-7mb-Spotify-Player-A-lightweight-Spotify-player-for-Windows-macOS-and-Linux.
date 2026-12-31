# Rustify Mobile 0.2.6 (overglow build)

APK: `android-out/rustify-mobile-0.2.6-arm64-v8a.apk`
Size: 23 MB (23,487,818 bytes)
SHA-256: `3b5ffbd8dab37850750abe15d4338e19c73dad8cd914d2dc5c96ac6d11c0071d`
Package: `io.github.twinighted.rustifymobile`, version 0.2.6 (20600), arm64-v8a, Android 13+ (minSdk 33, target 36).
Signed with the same test key as the previous 0.2.6 builds.

## What changed in this build

- **Fresh-start sakura splash (idea 18)**: black screen with a full-screen AGSL shader: turning vortex of green, mint, pink and teal, soft rays from the centre, bright caustic light lines and two layers of twinkling round stars. Five green music notes and eight pink leaves orbit fast on different rings, spin and merge into the centre. The Spotify mark (green `#1ED760` circle, three black waves) snaps in with overshoot, ripple rings and about 140 green dots, then fades to pure black while the calm mark holds until the UI is ready. No "rustify" text. The shader compiles once and has a gradient fallback; drawing is capped near 60 fps and stops all callbacks while held, hidden or with the screen off. The splash plays only on a fresh start, not on return from the background or after a restored activity, and at most once per process.
- **No chrome/content overlap**: Home, Search, Library, Settings and detail scroll views start below the status bar/cutout and clip their rows above the bottom chrome. The bottom padding equals the real chrome height (tab bar only, or tab bar plus gap plus mini player when a song is playing), so no row draws under either bar. The mini player sits above the tab bar with an 8 dp gap. Soft-input padding is kept.
- **Full song player restyled after the Spotify reference**: huge edge-to-edge album art from the very top behind the status bar and cutout, fading into a soft misty wash made from the art colours (a cached, blurred small copy of the art melts into a quiet song-colour gradient). Under the art: title and artist on the left, favourite star and three-dot menu on the right. A small note icon row (shuffle, repeat, canvas, DJ) sits above a thin rounded progress bar with elapsed time on the left and remaining time on the right. Big centred white previous, play/pause and next controls sit wide apart, then a volume slider with speaker icons at both ends, and a bottom row of three glass icons for lyrics, connect and queue. The song-colour wash fills the screen behind them.
- **Lyrics sheet**: rounded glass sheet rising with a draggable handle and a header that repeats a small rounded art thumbnail, title, artist, star and three dots. Lyrics are large, left-aligned lines; the current line is bigger and bright, the rest dimmer, with smooth scroll to the current line on open and on song movement. Round globe button bottom-left and round 文A translate button bottom-right. Tapping a synced line seeks to it.
- **Translated lyrics**: songs in another language show an English translation directly under each original line in smaller, dimmer text (`目覚めてそっと 君に笑って` / `Wake up and smile softly at you`). Translation runs in the Rust core through Google Translate over HTTPS with certificate checks and the proxy setting; it works without Spotify Premium, uses short timeouts on its own thread, batches lines one to one and never invents text. If the service fails or the line count differs, the original lines show alone. Captions read `Translated to English` or `Lyrics saved with this download`; the footer also shows the detected language or a missing-translation note. Tapping 文A toggles translations and retries after a failure; the "Translated lyrics" setting turns the feature on or off. Results are cached per song, failures are remembered briefly, and downloads keep translated lyrics.
- **Transparent glass setting**: "Transparent glass" makes glass panels clear with a faint white sheen and bright rim instead of tinted frost. The existing glass bar opacity slider still sets the sheen strength. Off keeps the tinted/frosted look.
- **BPM reactive outlines**: the Rust player estimates tempo locally from decoded audio (100 Hz RMS envelope with autocorrelation while the first 16 s decode, then it stops; no FFT or per-sample allocation, shared BPM survives later seeks). Glass pills, sliders, switches, the tab bar and the mini player pulse their rim and glow in the song colour on the beat, about 30 times a second. The pulse clock runs only while the app is in front, visible, playing, the setting is on and a tempo is known; it stops and clears the glow on pause, stop, hide, destroy or setting off. The "BPM reactive outlines" setting turns it on or off. Pulse phase is anchored to track position, so a beat that starts after a long intro may pulse slightly off the beat.
- **Other song-player features kept**: shuffle, repeat, download (now also saves translated lyrics), canvas, queue, DJ, sleep timer, share/copy link, swipe-down to the mini player, back closes an open sheet first, and tabs/panels scroll on short screens. Notices route above an open sheet. The player loads art and runs its idle animation only while it is open, and releases its bitmaps on minimize.
- **Rest of app unchanged**: Home, Search, Library, Settings layout and the working Pathfinder/spclient data path stay as in the previous build; only inset fixes and additive Settings toggles (Transparent glass, Translated lyrics, BPM reactive outlines) were added.

## Known limits

- Not tested on a phone here: the AGSL splash (and its gradient fallback), the art blur wash, live Google Translate lyrics from JNI, BPM detection feel and the overlap fix still need a check on the Poco X8. If the splash shader fails to compile, the fallback gradient and logo intro show.
- BPM detection outputs tempo only; the pulse follows track position. Songs with a long silent or free intro may pulse off the beat.
- Translation needs the Google Translate endpoint to be reachable; offline songs and failed requests show the original lyrics only, with a retry through 文A. Google Translate responses for unusual lyrics (very short lines, signs, instrumental tags) may be left untranslated or original only.
- The app does not ask for notification permission, so on Android 13+ the notification can be hidden in the drawer.
- If the queue ends while the app is hidden, the notification and wake lock can stay until the app is opened again.
- Demo preview has no audio and is only offered while signed out. Demo downloads keep metadata only.
- Spotify can still rate-limit the audio key endpoint (`/playplay/v1/key`) or playback endpoints for pairing-flow sessions. The app shows "Spotify is busy" with the wait time and a Retry button.

## Previous build changes still included (fd6a44af)

- Real data after sign-in without the public Web API: Home, Search, Library, detail screens, like checks and likes use the fork's Pathfinder GraphQL and spclient catalog layer; the public Web API remains only as a fallback for unmapped paths.
- No `/v1/me` at sign-in; gentle request use (15 s catalog timeout, one-at-a-time recently played resolution, limited library pages, no detached background requests); only 401 or a rejected refresh signs the user out.
- Playback controls run on their own thread (`rustify-player-io`), so catalog work does not delay player snapshots or controls.
- Settings scroll overlap fixed at the top (clip under the status bar/cutout); Home/Artist labels corrected; scope validation, friendly 429/load messages with Retry, real on-device playback and downloads.

This APK is signed with the test key in `android/rustify-mobile.keystore`.
