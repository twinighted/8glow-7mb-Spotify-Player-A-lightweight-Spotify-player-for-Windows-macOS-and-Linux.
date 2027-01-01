# Rustify Mobile 0.2.7.8 (versionCode 20708)

Branch: `apk/0.2.7.8`, on top of `adbe1ae48949fe01502239c966e51b3249365f3d` (0.2.7.7).

## What was wrong in 0.2.7.7

The 0.2.7.7 phone test showed that the gateway reached Discord, but Discord closed the connection with **4004 Authentication failed** and the card never appeared. The old `DiscordConnection` used Discord's device flow with scope `openid sdk.social_layer_presence`. The saved token therefore had no `identify` scope, and the gateway IDENTIFY was rejected because the token itself was not valid for gateway presence. IDENTIFY already sent the token raw (no `Bearer` prefix) with capabilities `69680` and intents `952897536`, so the payload shape was not the cause.

## Sign-in and gateway changes

- Sign-in now uses Discord's **OAuth2 authorization code flow with PKCE** (public client, no secret, scopes `openid identify`) with our own code written from Discord's OAuth2 documentation. No Echo Music code was copied or adapted.
- New redirect URI: `rustifymobile://authorize/callback`. A small no-UI `DiscordOAuthCallbackActivity` receives it through the `VIEW`/`DEFAULT`/`BROWSABLE` intent filter in `AndroidManifest.xml`, hands the URI to the sign-in code, returns to the main Activity and finishes.
- The code is exchanged on a background worker for an access token and refresh token. The app stores access token, refresh token, expiry, scope list and refresh time in private SharedPreferences. Tokens are never logged or shown in diagnostics.
- The token refreshes automatically near expiry (5 minute margin, 30 s cooldown) and after a gateway token rejection, using `client_id` + `grant_type=refresh_token` + `refresh_token` (no secret). A one-shot timer does this shortly before expiry while a gateway session is READY; an in-flight refresh cannot write tokens back after sign-out. Refresh runs off the UI thread. Pending PKCE state is saved for 10 minutes so a browser redirect still finishes if Android kills the app in the background. Changing the Application ID signs out the old token.
- On gateway close **4004, 4009 or 4014**, the app refreshes the token once and retries the gateway once. If it still fails, the gateway stops and Settings shows a plain message to sign out and sign in again. Other fatal closes stop with a plain message. Heartbeats, backoff, timers, no polling when stopped and never blocking the UI are unchanged.
- Cover art and custom app-name lookup run on a dedicated background daemon thread, never on the UI or presence sender thread. The HTTPS cover URL is registered as a Discord **external asset** (`POST /api/v10/applications/{appId}/external-assets` with `{"urls":[url]}`, bearer token), then sent as `mp:<external_asset_path>` in a follow-up presence update. The first update and any failed registration use the raw HTTPS cover URL as the fallback, without blocking the UI or presence sender.
- Diagnostics now show whether a token is stored, its scope list, the last refresh time and the last sign-in attempt stage (started, returned from browser, state mismatch, token exchange HTTP code, saved, and the error text), in addition to socket state, session state, token state, last send result and last error. The token text is never shown.
- A legacy token that lacks the `identify` scope is removed at startup so the Sign in button is available again. Sign out clears the token and scopes and Diagnostics then shows token stored No.

## Old native SDK path removed

Removed `DiscordRichPresence.kt`, `DiscordPresenceProtocol.kt`, `DiscordPresenceService.kt`, `DiscordHostActivity.kt`, `rust/src/discord.rs`, `discord_partner_sdk.jar`, `libwebrtc.jar`, `libdiscord_partner_sdk.so`, the `:discord` process/service/host Activity manifest entries, SDK permissions/queries, native JNI bridge functions, the Public Key settings row and all SDK-only code and proguard rules. `scripts/verify-apk.sh` now fails if any of those return.

## What you need to do on the phone

1. In <https://discord.com/developers/applications>, open your Application, go to **OAuth2 → Redirects**, add exactly `rustifymobile://authorize/callback`, and turn on **Public Client**.
2. Install 0.2.7.8. The old device-flow token (no `identify` scope) is removed automatically at startup, so Diagnostics shows token stored No and the button says **Sign in**. Tap **Sign in** and approve in the browser. The browser returns to the app through the callback Activity. If an old token is still shown, tap **Sign out** first.
3. Turn on **Share playing song** and play a song.

## Phone test list

- Open Diagnostics after install: token stored No (old 0.2.7.7 token removed). Sign in with Discord; the browser opens Discord authorization and returns to Rustify through the callback Activity. Diagnostics shows the last sign-in attempt stage ending in saved.
- With no token or after sign out, the switch stays off and Settings says Discord sign-in is needed.
- Play a song with the switch on: the Discord profile shows the Playing card with song, artist and cover.
- Skip tracks, pause with Idle text set and empty, stop playback; the card follows and clears as expected.
- Turn the switch off and sign out; the card clears and the gateway closes.
- Background the app and turn the screen off while a song plays; the card stays on the Discord profile.
- Check Diagnostics: token stored yes, scopes `openid identify`, last refresh time shown, last sign-in attempt ends in saved, no token text; socket/session state and last error look sane.
- Optional: if the cover does not show, check Diagnostics for the external-asset fallback and report the cover URL.

## Checks run

- `cargo test --no-default-features`
- `scripts/build-rust.sh`
- `:app:compileReleaseKotlin`
- `:app:assembleRelease`
- `scripts/verify-apk.sh android-out/rustify-mobile-0.2.7.8-arm64-v8a.apk`
- Strict and ultra audits repeated with every concrete finding fixed until the final re-audit passed.

Live login, token exchange, gateway READY, card and cover display could not be tested in the cloud build environment (no phone, no Discord account token). They need the phone test above.
