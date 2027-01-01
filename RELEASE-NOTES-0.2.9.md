# Rustify Mobile 0.2.9

Rustify Mobile 0.2.9 is built on top of 0.2.8.1. The app label is `Spotify`; the package stays `io.github.twinighted.rustifymobile`, versionCode is `20900`, and install-over-old keeps app data. The default launcher icon is unchanged. The glass icon picker keeps the existing built-in vector glass logo; no new picture is added.

## Pulse and haptics

- **No cheap flicker**: the shared beat clock now uses a smooth raised-cosine wave with no jump at the beat. It is driven by the real audio playback position on every display frame, so pulse, visualizer and haptics stay locked after seeks, pauses, tempo changes and long sessions.
- **Idle outlines stay solid white**: when nothing plays, `BpmPulse.value` is exactly zero and every glass row, button, switch and card keeps a solid clear white outline with no pulse and no fade.
- **Accurate pulses** (new switch, on by default): the Rust beat estimator keeps a rolling ~12 s window and re-reads tempo during the whole song instead of stopping after 16 s. It also measures the real beat phase relative to track start, using the real bucket duration at 44.1/48 kHz. With Accurate pulses on, the pulse and haptics follow the measured tempo and phase; with it off, the first stable estimate stays. The same estimator publishes smoothed bass, mid and treble levels. Method and tests: `docs/PULSE-SYNC.md`.
- **Tempos up to 600 BPM**: click tracks, fast breakcore and tempo changes are tested in `rust/vendor/rustify-audio/src/bpm.rs`. The clock supports 40 to 600 BPM.
- **Haptics**: stronger by default (strength 0.9), 18 ms tick, light-to-strong slider, tick on every other beat at every tempo, slightly early to cover motor latency, and blocked when the screen is off. The "Haptics everywhere" switch covers taps, toggles, chips, sliders, dock tabs, mini player, seek bar and player buttons.
- **Stronger light and outlines** (new switch): brighter thin rims and a fine clean glow on glass controls.
- **Bass-driven thumbnail pulse**: its own switch pumps the cover rim and glow from the low end (`BpmPulse.bass`), separate from the beat pulse.
- **Separate VFX switches**: beat-bouncing dock icons, soft play/pause fades and cover-colour drift each keep their own switch.
- **Normal player pulse rework**: the thick blocky cover outline and fat button/star/knob rings are replaced by a fine soft glow and a thin rim that breathes with the beat. Bass pumping uses one thin stroke, never a chunky ring.

## BitChord player

- Full-bleed cover art stretched edge to edge across the whole screen, behind the controls, with a soft dark scrim, blurred song-colour backdrop and a separate optional blurred band across the bottom.
- The glass circle behind the transport controls stays optional. Glass rim and glow are thin and clean.
- The art keeps the previous cover until the next one is decoded, so it no longer flashes blown-out white or black frames.
- The lyrics sheet now hides the transport and volume controls in both player styles and draws over a transparent background.
- Gentle idle art breathing follows the open BitChord player; all motion stops when the player closes or the app is hidden.
- Every effect drawn over the player has its own switch in Weather & effects: Rain, Moon, Sun, Bubbles, Snow, Lightning, Fog and Wet glass. Bubbles is also a new weather type. Sticky rain still sticks drops to glass buttons and moves with them; Classic stays the default.
- Uses the newest smooth pulse and haptic engine.

## Home, Insane mode and Settings

- **Home header**: Spotify logo on the left in the song colour, then the `Spotify` word, then a compact live visualizer on the right. The visualizer follows bass, mid, treble and beat; colour is the song colour or a custom colour, with a Settings switch, a plain line and an impact label.
- **Insane mode backgrounds**: Insane mode gets animated drifting layers that blend the thumbnail and song colours across the player background. The switch is grayed out while Insane mode is off.
- **Settings**: every setting has a short plain explanation and an impact label: Low green, Medium orange, High red, Massive red with a battery warning. Long lines and the odd Discord wording are fixed; no line is cut off.
- **Icon picker**: offers only what the app already has: the unchanged default icon and the existing built-in vector glass icon.

## Discord

- The Listening card keeps type 2, name Spotify, Bearer token auth and scope `openid sdk.social_layer_presence`.
- `status_display_type` is now `1` (STATE) so the member list shows `Listening to <artist>` using the state field.
- Pause or stop sends an empty activities payload and clears the card fully.

## Checks and limits

- Rust unit tests pass with `--no-default-features`, including the 600 BPM click and breakcore tests, tempo-change tracking and bass/mid/treble levels.
- Rust core builds for arm64-v8a and `scripts/verify-apk.sh` checks version, label, signature, native library, OAuth/Discord values, 16 KB alignment and guard rails.
- No phone or emulator is available here: live Discord member-list display, launcher icon switch, sticky rain, BitChord visuals, pulse feel and haptics still need a phone check.
- Rust crate version is `0.2.9+20900` because Cargo requires three-part semver; the app and Rust `VERSION` string report `0.2.9`.
