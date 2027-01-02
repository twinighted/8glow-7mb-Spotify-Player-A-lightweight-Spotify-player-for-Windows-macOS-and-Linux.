# Rustify Mobile 0.2.9.11

Clean edition. Version name 0.2.9.11, version code 20911. Same package and signing key.

## Changes

- **Output change pauses:** every audio output change pauses the song: headset or Bluetooth connected or dropped, or a speaker switch. The app never resumes on the new output by itself. The player, lock screen, island and notification show paused at the real position. The old auto-resume path and the Pause when headphones unplug switch are removed.
- **Silent-output watchdog stays:** no audible sound for about one second reopens the audio path at the current position once, and another second pauses at the real position and logs the reason.
- **Playing frame rate:** weather effects and the beat pulse now update at about 60 fps on 120 Hz screens instead of every display frame. The motion looks the same with about half the frame work.
- **Host checks:** `scripts/host-run.sh` runs an automated main-thread test that fails if any step takes more than 100 ms, and a playing CPU and memory harness with the old and new frame schedules.
