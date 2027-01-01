# Rustify Mobile 0.2.7.8 (versionCode 20708)

Branch: `apk/0.2.7.8`, on top of `adbe1ae48949fe01502239c966e51b3249365f3d` (0.2.7.7).

## What was wrong in 0.2.7.7

The gateway reached Discord, but Discord closed the connection with **4004 Authentication failed** and the card never appeared. Discord's gateway accepts an OAuth2 user token only as a `Bearer ` token, and Rich Presence needs the gateway presence scope. Earlier builds sent the raw access token with no `Bearer ` prefix. The previous 0.2.7.8 build completed browser sign-in with `openid identify`, which lacks `gateway.connect`, and still sent the token raw. Working OAuth gateway clients use `openid sdk.social_layer_presence` (Discord's documented minimum for Rich Presence, includes `identify` and `gateway.connect`) and `token: "Bearer <token>"`. This build does the same with our own code; no Echo Music or SimpMusic code was copied or adapted.

## Sign-in and gateway changes

- Sign-in now uses Discord's **OAuth2 authorization code flow with PKCE** (public client, no secret, scopes `openid sdk.social_layer_presence`, Discord's minimum set for Rich Presence) with our own code written from Discord's OAuth2 documentation. No Echo Music code was copied or adapted.
- Gateway IDENTIFY now sends `token: "Bearer <access token>"`, Android properties (os, browser, device, browser_user_agent, browser_version, client_version, client_build_number, native_build_number, release_channel `unknown`) and sends explicit intents 0 and capabilities 0, matching working OAuth gateway clients. The gateway URL stays `wss://gateway.discord.gg/?v=10&encoding=json`.
- New redirect URI: `rustifymobile://authorize/callback`. A small no-UI `DiscordOAuthCallbackActivity` receives it through the `VIEW`/`DEFAULT`/`BROWSABLE` intent filter in `AndroidManifest.xml`, hands the URI to the sign-in code, returns to the main Activity and finishes.
- The code is exchanged on a background worker for an access token and refresh token. The app stores access token, refresh token, expiry, scope list and refresh time in private SharedPreferences. Tokens are never logged or shown in diagnostics.
- The token refreshes automatically near expiry (5 minute margin, 30 s cooldown) and after a gateway token rejection, using `client_id` + `grant_type=refresh_token` + `refresh_token` (no secret). A one-shot timer does this shortly before expiry while a gateway session is READY; an in-flight refresh cannot write tokens back after sign-out. Refresh runs off the UI thread. Pending PKCE state is saved for 10 minutes so a browser redirect still finishes if Android kills the app in the background. Changing the Application ID signs out the old token.
- On gateway close **4004, 4009 or 4014**, the app refreshes the token once and retries the gateway once. If it still fails, the gateway stops and Settings shows a plain message to sign out and sign in again. Other fatal closes stop with a plain message. Heartbeats, backoff, timers, no polling when stopped and never blocking the UI are unchanged.
- Cover art and custom app-name lookup run on a dedicated background daemon thread, never on the UI or presence sender thread. The HTTPS cover URL is registered as a Discord **external asset** (`POST /api/v10/applications/{appId}/external-assets` with `{"urls":[url]}`, bearer token), then sent as `mp:<external_asset_path>` in a follow-up presence update. The first update and any failed registration use the raw HTTPS cover URL as the fallback, without blocking the UI or presence sender.
- Diagnostics now show whether a token is stored, its scope list, the last refresh time, the last sign-in attempt stage (started, returned from browser, state mismatch, token exchange HTTP code, saved, and the error text), a `users/@me` REST token check result, and the last gateway IDENTIFY summary (op 2, token length only, Bearer prefix, capabilities/intents omitted, gateway URL), in addition to socket state, session state, token state, last send result and last error. The token text is never shown.
- A legacy token that lacks the gateway presence scope is removed at startup so the Sign in button is available again. Sign out clears the token and scopes and Diagnostics then shows token stored No.

## Old native SDK path removed

Removed `DiscordRichPresence.kt`, `DiscordPresenceProtocol.kt`, `DiscordPresenceService.kt`, `DiscordHostActivity.kt`, `rust/src/discord.rs`, `discord_partner_sdk.jar`, `libwebrtc.jar`, `libdiscord_partner_sdk.so`, the `:discord` process/service/host Activity manifest entries, SDK permissions/queries, native JNI bridge functions, the Public Key settings row and all SDK-only code and proguard rules. `scripts/verify-apk.sh` now fails if any of those return.

## What you need to do on the phone

1. In <https://discord.com/developers/applications>, open your Application, go to **OAuth2 → Redirects**, add exactly `rustifymobile://authorize/callback`, and turn on **Public Client**.
2. Install 0.2.7.8. A token without the gateway presence scope (old device-flow or identify-only token) is removed automatically at startup, so Diagnostics shows token stored No and the button says **Sign in**. Tap **Sign in** and approve in the browser. The browser returns to the app through the callback Activity. If an old token is still shown, tap **Sign out** first.
3. Turn on **Share playing song** and play a song.

## Phone test list

- Open Diagnostics after install: token stored No (old token without gateway scope removed). Sign in with Discord; the browser opens Discord authorization and returns to Rustify through the callback Activity. Diagnostics shows the last sign-in attempt stage ending in saved and scopes `openid sdk.social_layer_presence`.
- With no token or after sign out, the switch stays off and Settings says Discord sign-in is needed.
- Play a song with the switch on: the Discord profile shows the Playing card with song, artist and cover.
- Skip tracks, pause with Idle text set and empty, stop playback; the card follows and clears as expected.
- Turn the switch off and sign out; the card clears and the gateway closes.
- Background the app and turn the screen off while a song plays; the card stays on the Discord profile.
- Check Diagnostics: token stored yes, scopes `openid sdk.social_layer_presence`, `Discord token REST check: users/@me HTTP 200`, `Last gateway IDENTIFY: op 2, token length ..., Bearer prefix yes`, last refresh time shown, last sign-in attempt ends in saved, no token text; socket/session state and last error look sane.
- Optional: if the cover does not show, check Diagnostics for the external-asset fallback and report the cover URL.

## Checks run

- `cargo test --no-default-features`
- `scripts/build-rust.sh`
- `:app:compileReleaseKotlin`
- `:app:assembleRelease`
- `scripts/verify-apk.sh android-out/rustify-mobile-0.2.7.8-arm64-v8a.apk`
- Strict and ultra audits repeated with every concrete finding fixed until the final re-audit passed.

Live login, token exchange, gateway READY, card and cover display could not be tested in the cloud build environment (no phone, no Discord account token). They need the phone test above.
