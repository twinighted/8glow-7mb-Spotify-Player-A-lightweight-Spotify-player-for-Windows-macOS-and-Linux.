package io.github.twinighted.rustifymobile.core

/**
 * Receives native player transport events (song, play, pause, seek) on the
 * player thread and hands them to the controller. There is no timer or polling.
 */
object PlaybackBridge {
    @JvmStatic
    fun onPlaybackChanged() {
        runCatching {
            if (Repo.appReady()) Repo.app.controller.onNativePlaybackEvent()
        }
    }
}
