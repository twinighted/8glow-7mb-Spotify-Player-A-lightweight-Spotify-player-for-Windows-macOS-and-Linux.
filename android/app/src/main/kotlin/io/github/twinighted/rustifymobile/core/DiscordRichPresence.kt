package io.github.twinighted.rustifymobile.core

import android.app.Activity
import android.content.Context
import java.io.File

/**
 * Optional Rich Presence hook for the Discord Social SDK.
 *
 * The SDK binaries are proprietary and can only be downloaded from the Discord
 * Developer Portal after signing in and enabling the Social SDK for an app, and
 * their licence forbids redistributing them. So the AAR is NOT bundled here.
 * This object does two real things without it:
 *
 * 1. It detects whether the SDK (`com.discord.socialsdk.DiscordSocialSdkInit`
 *    and `libdiscord_partner_sdk.so`) is present in the installed APK, and
 *    reports that exact state to Settings.
 * 2. It calls the registered transport only on a real song change or play/pause
 *    change (never on a timer, never while paused, hidden or screen off).
 *
 * When the AAR is added (see docs/DISCORD-RICH-PRESENCE.md) a small transport
 * adapter can call [installTransport] and the existing device-flow token. The
 * username scope already matches the Social SDK presence scopes
 * (`openid sdk.social_layer_presence`). Tokens stay on this phone and are never
 * logged by this object. Nothing here fakes a status.
 */
object DiscordRichPresence {
    /** Adapter that talks to the real Discord Social SDK (added only with the AAR). */
    interface Transport {
        val ready: Boolean
        /** Called only on song change or play/pause change. */
        fun update(title: String, artist: String, playing: Boolean, positionMs: Long, durationMs: Long)
        fun clear()
        fun setForeground(on: Boolean) {}
    }

    data class Snapshot(
        val transportReady: Boolean,
        val status: String
    )

    @Volatile private var sdkPresent: Boolean = false
    @Volatile private var transport: Transport? = null
    @Volatile private var transportReady: Boolean = false
    @Volatile private var foreground: Boolean = false
    @Volatile private var lastKey: String = ""
    @Volatile private var status: String = "Discord Social SDK is not included in this build."

    fun init(context: Context) {
        sdkPresent = detectSdk(context.applicationContext)
        status = if (sdkPresent) {
            "Discord Social SDK native files are present, but no transport adapter is compiled into this build."
        } else {
            "Not sent: the Discord Social SDK (discord_partner_sdk.aar with libdiscord_partner_sdk.so) is not included in this build."
        }
    }

    private fun detectSdk(ctx: Context): Boolean {
        val hasClasses = runCatching { Class.forName("com.discord.socialsdk.DiscordSocialSdkInit") }.isSuccess
        val soName = runCatching { System.mapLibraryName("discord_partner_sdk") }.getOrDefault("libdiscord_partner_sdk.so")
        val dir = ctx.applicationInfo.nativeLibraryDir
        val hasSo = !dir.isNullOrEmpty() && File(dir, soName).exists()
        return hasClasses && hasSo
    }

    /** Registers the current Activity with the SDK engine class when it is present. */
    fun attachActivity(current: Activity) {
        if (!sdkPresent) return
        runCatching {
            val initClass = Class.forName("com.discord.socialsdk.DiscordSocialSdkInit")
            initClass.getMethod("setEngineActivity", Activity::class.java).invoke(null, current)
        }.onFailure {
            status = "Discord Social SDK engine registration failed: ${it.javaClass.simpleName}."
        }
    }

    /**
     * Installs a real transport adapter. Kept public so a future adapter compiled
     * together with the AAR can plug in without touching player code.
     */
    fun installTransport(adapter: Transport?) {
        transport = adapter
        transportReady = adapter?.ready == true
        if (adapter != null) {
            adapter.setForeground(foreground)
            status = if (transportReady) "Discord Social SDK transport is ready." else "Transport adapter is installed but not ready."
        }
        lastKey = ""
    }

    /** MainActivity calls this so no presence work runs hidden or with the screen off. */
    fun setForeground(on: Boolean) {
        if (foreground == on) return
        foreground = on
        runCatching { transport?.setForeground(on) }
        if (!on && lastKey.isNotEmpty()) {
            runCatching { transport?.clear() }
            lastKey = ""
        }
    }

    /**
     * Called by PlayerController only when the song or play/pause state really
     * changed. No timer and no network request lives here.
     */
    fun onPlaybackChanged(state: PlaybackState, spotifySignedIn: Boolean) {
        val settings = AppState.settings
        val discord = DiscordConnection.snapshot()
        val track = state.track
        if (!settings.discordPresence || !discord.signedIn || !spotifySignedIn || track == null) {
            if (lastKey.isNotEmpty()) {
                runCatching { transport?.clear() }
                lastKey = ""
            }
            if (settings.discordPresence && !discord.signedIn) status = "Not sent: sign in to Discord first."
            return
        }
        val key = "${track.id}|${state.isPlaying}"
        if (!foreground) {
            // Do not latch the key while hidden: returning to the front re-pushes the
            // current song through onPlaybackChanged without any timer.
            lastKey = ""
            status = "Not sent: app is in the background."
            return
        }
        if (key == lastKey) return
        lastKey = key
        val adapter = transport
        if (adapter == null || !adapter.ready) {
            status = when {
                sdkPresent && !transportReady -> "Not sent: Discord Social SDK files exist, but no transport adapter is compiled in."
                else -> "Not sent: the Discord Social SDK transport (discord_partner_sdk.aar) is not included in this build."
            }
            return
        }
        runCatching {
            adapter.update(track.title, track.artist, state.isPlaying, state.progressMs, track.durationMs)
            status = if (state.isPlaying) "Sent to Discord: Listening to ${track.title} · ${track.artist}" else "Sent to Discord: Paused on ${track.title} · ${track.artist}"
        }.onFailure {
            status = "Discord presence update failed: ${it.javaClass.simpleName}."
        }
    }

    /** Clears any presence when playback stops or the session ends. */
    fun clear() {
        lastKey = ""
        runCatching { transport?.clear() }
    }

    fun snapshot(): Snapshot = Snapshot(
        transportReady = transportReady && transport?.ready == true,
        status = status
    )
}
