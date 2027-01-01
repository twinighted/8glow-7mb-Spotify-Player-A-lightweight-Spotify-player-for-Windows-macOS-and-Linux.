# Discord Rich Presence in Rustify Mobile

Rustify Mobile already signs in to Discord with the real OAuth2 device flow and
keeps the token only on the phone. Sending the playing song to Discord (`Listening to…`)
is **not active** in this build because Discord does not publish the Social SDK
binaries for anonymous download.

## What Discord requires (checked on 2026-01-01)

1. Sign in at <https://discord.com/developers/applications> and open your app.
2. In the left sidebar open **Discord Social SDK → Getting Started** and submit
   the short form. This enables the Social SDK for that app.
3. Open **Discord Social SDK → Downloads** and download `discord_partner_sdk.aar`
   (it contains `jni/arm64-v8a/libdiscord_partner_sdk.so` and headers).
4. Open **OAuth2** and turn on **Public Client** (the device flow used by
   Rustify needs it).
5. Copy the **Application ID** into Rustify → Settings → Discord connection.
   The **Public Key** box is for the SDK; it is not used for sign-in.

There is no public Maven coordinate and no anonymous download URL. The
[Discord Social SDK Terms](https://support-dev.discord.com/hc/en-us/articles/30225844245271-Discord-Social-SDK-Terms)
forbid redistributing the SDK, so Rustify cannot bundle it.

The Rustify default app id `1588358877445882008` currently returns
`{"message": "Invalid client id", "code": 50023}` from
`POST https://discord.com/api/v10/oauth2/device/authorize`, so sign-in needs
your own enabled app id until that app is enabled.

No public REST or OAuth bearer endpoint exists for third-party Rich Presence.
Discord documents `activities.write` as "not currently available for apps" and
`rpc.activities.write` as "only available to approved partners". The gateway
"Update Presence" event updates an application/bot presence, not a user profile.

## What is already prepared in this build

- `DiscordConnection` performs the real device flow with the Social SDK presence
  scopes (`openid sdk.social_layer_presence`), stores the token only in this
  app's private storage, never logs it, and stops polling when hidden.
- `DiscordRichPresence` detects the SDK files at runtime, registers the engine
  activity through `com.discord.socialsdk.DiscordSocialSdkInit.setEngineActivity`,
  and calls a transport only on song change or play/pause change. It never runs
  a timer, and it clears presence on pause/hide/sign-out.
- `Settings → Discord connection` has both paste boxes and says plainly that
  Rich Presence is blocked until the SDK is added.

## To switch it on once you have the AAR

1. Put `discord_partner_sdk.aar` in `android/app/libs/` and add
   `implementation files("libs/discord_partner_sdk.aar")` to
   `android/app/build.gradle.kts`.
2. Build a small JNI bridge (`libdiscord_bridge.so`) against the SDK headers that
   exposes `init(applicationId)`, `updateActivity(title, subtitle, playing,
   positionMs, durationMs)`, `clear()`, `runCallbacks()` and `shutdown()`, using
   the official C API (`Discord_Client_Init`, `Discord_Client_SetApplicationId`,
   `Discord_Client_UpdateToken`, `Discord_Client_Connect`,
   `Discord_Activity_Init`, `Discord_Activity_SetType`,
   `Discord_Activity_SetDetails`, `Discord_Activity_SetState`,
   `Discord_Client_UpdateRichPresence`, `Discord_ClearRichPresence`,
   `Discord_RunCallbacks`). `Discord_Activity_SetType` uses
   `Discord_ActivityTypes_Listening`; `Details` is the song title and `State` is
   the artist. Pump `RunCallbacks` only while connected and the app is in front.
3. Implement `DiscordRichPresence.Transport` in that adapter (load
   `discord_bridge` with `System.loadLibrary`, read the device-flow access token
   through the internal `DiscordConnection.transportAccessToken()` accessor, pass it to `UpdateToken`, then `Connect`), and call
   `DiscordRichPresence.installTransport(adapter)` once from `RustifyApp`.
4. Turn on **Settings → Discord connection → Share playing song**.

The transport receives only the song title, artist, play/pause flag and
timestamps. No token is ever written to logs or sent anywhere except
`discord.com`.
