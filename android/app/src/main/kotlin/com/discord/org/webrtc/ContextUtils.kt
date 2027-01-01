package com.discord.org.webrtc

import android.content.Context

/**
 * Minimal stand-in for the WebRTC helper class that the Discord Social SDK
 * wrapper calls from DiscordSocialSdkInit.setEngineActivity.
 *
 * Rustify Mobile uses Rich Presence only, not Discord voice or video calls, so
 * libwebrtc.jar is not bundled. The real helper only stores the application
 * context for voice calls; a no-op keeps the official wrapper class working
 * without pulling in the WebRTC library.
 */
object ContextUtils {
    @JvmStatic
    fun initialize(context: Context) {
        // No WebRTC audio/video is used; nothing to initialise.
    }
}
