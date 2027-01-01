# Rustify Mobile 0.2.8.1

Rustify Mobile 0.2.8.1 is built on top of 0.2.8. The app label is `Spotify`; the package stays `io.github.twinighted.rustifymobile`, versionCode is `20801`, and install-over-old keeps app data. The default launcher icon is unchanged.

## Phone video fixes

- **Lyrics text**: plain crisp lyric lines with no shadow or layer copy, safe side padding so the left edge is not clipped, and the current line is scrolled fully inside the sheet below the header.
- **Lyrics footer**: the translate pill and both round icons no longer overlap the volume slider or speakers; the volume row is hidden while the lyrics sheet is open. The pill label matches the real state ("Translated to English" only when the English translation is showing).
- **Mini player**: the cover art and play/next buttons stay drawn at all times around the lyrics sheet open and close, including while the pill morphs.
- **Status bar fade**: Home, Search, Library, Settings and detail list screens draw a top fade so scrolled text never shows behind the clock.
- The lyrics sheet still draws over the player, as requested.

## New in 0.2.8.1

- **Local music Library**: a Local chip in Library imports audio files from the phone, copies them into the app private music folder, lists them with title, album and duration, and plays them without a Spotify session. Refresh rescans the folder.
- **App icon picker**: Settings > App & start has Default and Glass choices. Android switches between two activity-aliases (`.MainActivityDefault` and `.MainActivityGlass`); the package, install-over-old and app data stay the same. The glass choice is blue-green glossy orb artwork drawn as a vector because the source image `files/IMG-20270101-WA0011.jpg` was not present in the workspace.
- **Start page**: choose Home, Search, Library or Settings as the first page on launch. Default is Home.
- **Quick startup**: off by default. Skips the splash and engine warm-up, with a warning under the switch.
- **Sticky drops rain design**: a second rain choice in Weather & effects. Drops land and stay on glass buttons and the tab bar, follow the button while it moves, and slide off after a longer rest. Classic stays the default.
- **Tab strip blur**: off by default. Blurs only the bottom strip behind the glass tab bar, with a short warning line under the switch.
- **Discord card lifecycle**: the Listening card (type 2, app name Spotify, OAuth2 PKCE Bearer token, scope `openid sdk.social_layer_presence`) shows only while a song is actually playing. Pause, stop or an empty player clears the card.
- Everything else stays as it was in 0.2.8.

## Checks and limits

- Rust unit tests pass with `--no-default-features`, the Rust core builds for arm64-v8a, and `scripts/verify-apk.sh` passes (version, label, signature, native library, OAuth/Discord checks, 16 KB alignment).
- No phone or emulator is available here: live Discord presence, launcher icon switch, local file playback, sticky rain, tab blur, lyrics rendering and real CPU/RAM use still need a phone check.
- Rust crate version is `0.2.8+20801` because Cargo requires three-part semver; the app and Rust `VERSION` string report `0.2.8.1`.
