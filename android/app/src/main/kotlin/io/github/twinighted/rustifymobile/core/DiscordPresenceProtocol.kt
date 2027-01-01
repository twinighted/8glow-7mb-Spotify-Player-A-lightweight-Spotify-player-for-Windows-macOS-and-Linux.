package io.github.twinighted.rustifymobile.core

/**
 * Tiny Messenger protocol between the main UI process and the isolated
 * :discord process. No SDK classes are referenced here.
 *
 * Calls: activate (app id, public key), set state (raw track state: title,
 * artist, album, duration, art URL, position, playing/paused, visible),
 * set sign-in state, deactivate. Replies: activation result and status.
 */
object DiscordPresenceProtocol {
    const val SERVICE_CLASS = "io.github.twinighted.rustifymobile.core.DiscordPresenceService"

    // Main -> :discord
    const val MSG_ACTIVATE = 1
    const val MSG_SET_STATE = 2
    const val MSG_SET_SIGN_IN = 3
    const val MSG_DEACTIVATE = 4

    // :discord -> main
    const val MSG_ACTIVATE_RESULT = 10
    const val MSG_STATUS = 11

    const val KEY_ATTEMPT_ID = "attemptId"
    const val KEY_APP_ID = "appId"
    const val KEY_PUBLIC_KEY = "publicKey"
    const val KEY_OK = "ok"
    const val KEY_STATUS = "status"
    const val KEY_TRANSPORT_READY = "transportReady"
    const val KEY_SIGNED_IN = "signedIn"

    const val KEY_VISIBLE = "visible"
    const val KEY_HAS_TRACK = "hasTrack"
    const val KEY_PLAYING = "playing"
    const val KEY_TITLE = "title"
    const val KEY_ARTIST = "artist"
    const val KEY_ALBUM = "album"
    const val KEY_DURATION_MS = "durationMs"
    const val KEY_ART_URL = "artUrl"
    const val KEY_POSITION_MS = "positionMs"

    const val STATUS_OFF = "Discord status is off. Turn on Share playing song to connect."
    const val STATUS_SHARING_OFF = "Sharing is off. Turn on Share playing song to show your music on Discord."
    const val STATUS_STARTING = "Starting Discord status in its own process…"
    const val STATUS_STOPPED = "Discord status stopped on this device."
    const val STATUS_FAILED = "Discord status isn't available on this device."
}
