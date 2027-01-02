# Rustify Mobile 0.2.9.9 — clean edition

Built from the clean 0.2.9.8 branch `apk/0.2.9.8` commit `ed79598c` on branch `apk/0.2.9.9`. The separate logging branches and their APKs are untouched.

- Version: `0.2.9.9`
- versionCode: `20909`
- APK: `android-out/rustify-mobile-0.2.9.9-arm64-v8a.apk`
- Package: `io.github.twinighted.rustifymobile`
- Label: `Spotify`
- Signing key: same as 0.2.9.8.

## Changes

### Cover and title morph
- The full player cover now glides and shrinks into the mini player cover on close and grows back out of it on open. Position, size, inset and corner radius share the same easing.
- The real cover bitmap is reused in one topmost overlay layer, with no bitmap re-decode.
- The full player static cover, the mini player static thumb and both static title/artist text layouts hide while the shared cover and text travel, so nothing snaps or shows twice.
- Title and artist text move between the two layouts on the same overlay canvas, crossfading the regular full-player and bold mini-player title styles.
- The finger-drag close, drag cancel, pause cleanup and BitChord path restore the static views when the motion ends.

### Like control removed
- Removed the round favourite star button beside the track title in the full player.
- Removed the like star and like state from the lyrics sheet header.
- Removed the like state, like update handling, cached like requests, the toggle like call and unused liked-song storage.
- Every other player button stays as it was. No double-tap-like handler existed; double-tap seek on the cover stays.

### Dock glow rework
- Dock glow now draws one continuous rim along the whole outer edge of the dock pill, including the rounded ends, lit all the way round at the same time.
- The colours rotate around the full rim from one full-circle sweep, so they drift and travel around the whole dock.
- Removed all glow from dock icons, tabs, the selected tab icon and the mini player. Only the dock pill draws this effect.
- The Dock glow switch, speed slider and opacity slider keep the same stored values and defaults. Their descriptions now describe the full dock rim in plain words; impact labels are unchanged.
- Existing hidden, background, screen-off and no-song pauses stay, and battery saver still halves the speed.

### Spacing and screenshot checks
- The mini player now reserves 80 dp of bottom chrome instead of 72 dp, so its shadow has 12 dp of room above the clipped Settings list.
- The title row no longer reserves the removed star's 6 dp margin; the optional More button keeps its 6 dp left margin when shown.
- The player progress and transport glass card now uses equal 6 dp top and bottom padding, so the transport row no longer sits tighter against the lower edge.

## Verification
- APK size: 23,463,921 bytes; SHA-256: `0d24c1702452ba0df81cbc45b693832fd2629001f941596a6529ee79019b4cac`.
- Rust tests: 24/24 pass (`cargo test --no-default-features`).
- Full release build and `scripts/verify-apk.sh` pass, including the clean-edition guard.
- Strict and ultra audit results are reported in the delivery report.

## Not checked without a phone
- Visual timing and smoothness of the cover and title morph at 120 Hz.
- The full-rim dock glow at different speeds and opacities, and its pauses.
- Mini player shadow clearance over the Settings list.
- The progress card, title row and dock spacing on a physical screen.
- Phone frame-cost and battery readings for 0.2.9.9.
