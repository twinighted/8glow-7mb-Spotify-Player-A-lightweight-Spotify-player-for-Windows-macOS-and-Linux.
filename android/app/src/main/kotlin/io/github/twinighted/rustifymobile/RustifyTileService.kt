package io.github.twinighted.rustifymobile

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile: play/pause for the song loaded in Rustify.
 * The tile reads the last media snapshot and requests a refresh only when
 * playback changes. No timers, no polling.
 */
class RustifyTileService : TileService() {
    override fun onStartListening() {
        updateTile()
    }

    override fun onClick() {
        val app = applicationContext as? RustifyApp
        val c = app?.controller
        if (c != null && c.state.track != null) {
            c.togglePlay()
        } else {
            openAppFromTile()
        }
        updateTile()
    }

    @Suppress("DEPRECATION")
    private fun openAppFromTile() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // The Intent form exists on Android 13 (API 33); the PendingIntent form is API 34+ only.
        runCatching { startActivityAndCollapse(intent) }
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val snap = (applicationContext as? RustifyApp)?.store?.readMediaSnapshot()
        if (snap == null) {
            tile.label = "Rustify"
            tile.icon = Icon.createWithResource(this, R.drawable.ic_notif_play)
            runCatching { tile.subtitle = "" }
            tile.state = Tile.STATE_INACTIVE
            runCatching { tile.updateTile() }
            return
        }
        val hasTrack = snap.optBoolean("hasTrack", false)
        val playing = hasTrack && snap.optBoolean("playing", false)
        tile.label = when {
            !hasTrack -> "Rustify"
            playing -> "Pause"
            else -> "Play"
        }
        tile.icon = Icon.createWithResource(this, if (playing) R.drawable.ic_notif_pause else R.drawable.ic_notif_play)
        val title = if (hasTrack) snap.optString("title").take(28) else ""
        runCatching { tile.subtitle = title }
        tile.state = if (playing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        runCatching { tile.updateTile() }
    }

    companion object {
        fun requestStateUpdate(context: Context?) {
            val ctx = context ?: return
            runCatching {
                TileService.requestListeningState(ctx, ComponentName(ctx, RustifyTileService::class.java))
            }
        }
    }
}
