# Rustify Mobile 0.2.6 (overglow build)

APK: `android-out/rustify-mobile-0.2.6-arm64-v8a.apk`
Size: 23 MB (23,398,154 bytes)
SHA-256: `9c7f19554e1ce4c38965d4e3be3b638f92621e1fa40b479c36aa48f29747a029`
Package: `io.github.twinighted.rustifymobile`, version 0.2.6 (20600), arm64-v8a, Android 13+ (minSdk 33, target 36).
Signed with the same test key as the previous 0.2.6 builds.

## Why fresh sign-in got HTTP 429 right away

Home, Search, Library, Likes and the profile called the public Spotify Web API (`https://api.spotify.com/v1/...`) with the desktop pairing client id and the desktop token, plus `App-Platform: Android`. Spotify rate-limits that client on the public Web API, even on the first call after a new sign-in. The username lookup also tried `/v1/me` first. The fork's own `rustify-core` already notes this limit and reads its catalog through Pathfinder GraphQL and spclient instead.

The app did not fire a burst or retry loop: requests run one at a time, a 429 is never retried, and only a 401 refreshes the token once. The wait time rose (12 s, then 57 s, then 50/48 s) because each new call after the short wait hit Spotify again and got a larger `Retry-After`.

## What changed in this build

- **Real data after sign-in without the public Web API**: Home (recently played, top tracks, playlists), Search, Library (playlists, albums, artists, liked songs), playlist/album/artist detail, like checks and likes now use the fork's Pathfinder GraphQL (`api-partner.spotify.com/pathfinder/v2/query`) and spclient (`spclient.wg.spotify.com`) catalog layer. Results are returned in the same JSON shape, so the screens parse them unchanged. The public Web API remains only as a fallback for unmapped paths.
- **No `/v1/me` at sign-in**: the account name comes from the spclient Liked Songs playlist owner (GraphQL profile fallback); `/me` is answered from the profile/engine username.
- **Gentle request use**: 15 s timeout per catalog call; recently played tracks resolve album/duration one at a time (2 s per track, 8 s total) and fall back to the recent entry; `libraryV3` stops after at most 3 pages (300 entries) per list; no detached background requests.
- **Session expiry**: only HTTP 401, a missing token, or a rejected token refresh (`invalid_grant`) signs the user out. A 400/403 on one restricted item is a normal retryable error and no longer logs the user out.
- **Playback controls** run on their own thread (`rustify-player-io`), so a slow catalog load does not delay player snapshots, play, pause, seek, next/previous, shuffle or repeat.
- **Settings scroll overlap fixed**: every full-screen scroll container (Home/Search/Library/Settings, detail, login, full player) now starts below the status bar/cutout and clips its content there (`clipToPadding = true`, top padding on the ScrollView). Rows no longer draw under the clock, battery or top row. The Settings "About" text now says "Spotify catalog" instead of "Web API".
- **Home/Artist labels**: Home playlist rows beyond the first four show "Playlist · owner" when no song count is available; artist album rows hide an empty year or a 0 song count; artist album lists show albums and singles only.
- The previous build's fixes remain: no demo content after sign-in, scope validation with a clear message, friendly 429 and load messages with Retry, real on-device playback and downloads, mini player measurement and bottom clearance.

## Known limits

- Not tested on a phone here: fresh sign-in and real Home/Search/Library loading, tapping a recent track (duration/seek), and the Settings scroll clipping still need a check on the Poco X8. The top-tracks section uses the inferred `userTopContent` shape; if Spotify's response differs, Home still loads recently played and playlists and shows a warning for the missing section.
- The server name `userTopContent` and all Pathfinder payloads were not exercised against a live account in this build environment.
- Spotify can still rate-limit the audio key endpoint (`/playplay/v1/key`) or playback endpoints for pairing-flow sessions. The app shows "Spotify is busy" with the wait time and a Retry button.
- The app does not ask for notification permission, so on Android 13+ the notification can be hidden in the drawer.
- If the queue ends while the app is hidden, the notification and wake lock can stay until the app is opened again.
- Demo preview has no audio and is only offered while signed out. Demo downloads keep metadata only.

This APK is signed with the test key in `android/rustify-mobile.keystore`.
