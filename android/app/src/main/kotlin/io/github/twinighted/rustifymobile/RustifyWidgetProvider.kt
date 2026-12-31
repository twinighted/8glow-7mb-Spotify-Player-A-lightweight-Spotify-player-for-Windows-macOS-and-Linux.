package io.github.twinighted.rustifymobile

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.ui.Ui

/**
 * Home screen widget: current song, artwork, play/pause and next.
 * It draws only from the snapshot written on real playback changes and on
 * widget button presses; there are no timers and no polling.
 */
class RustifyWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        refreshAll(context)
    }

    // Button taps go to the non-exported RustifyWidgetActionsReceiver, so this exported
    // provider only handles the system APPWIDGET_UPDATE broadcast and widget refreshes.
    companion object {
        fun refreshAll(context: Context) {
            val app = context.applicationContext as? RustifyApp ?: return
            val snap = app.store.readMediaSnapshot() ?: return
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, RustifyWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val hasTrack = snap.optBoolean("hasTrack", false)
            val playing = snap.optBoolean("playing", false)
            val title = snap.optString("title").takeIf { it.isNotBlank() } ?: if (hasTrack) "Rustify" else "Nothing playing"
            val artist = snap.optString("artist").takeIf { it.isNotBlank() } ?: if (hasTrack) "" else "Tap to open Rustify"
            val accent = snap.optInt("accent", Ui.GREEN)
            val artUrl = snap.optString("artUrl")
            update(context, ids, title, artist, playing, accent, hasTrack, null)
            if (artUrl.startsWith("https://") || artUrl.startsWith("file://")) {
                ImageLoader.get(artUrl, 160) { bmp ->
                    if (bmp == null) return@get
                    // Re-read the newest snapshot: a late callback for an old song must never
                    // overwrite a newer song that already refreshed the widget.
                    val latest = app.store.readMediaSnapshot() ?: return@get
                    if (latest.optString("artUrl") != artUrl) return@get
                    val latestHas = latest.optBoolean("hasTrack", false)
                    val latestPlaying = latest.optBoolean("playing", false)
                    val latestTitle = latest.optString("title").takeIf { it.isNotBlank() } ?: if (latestHas) "Rustify" else "Nothing playing"
                    val latestArtist = latest.optString("artist").takeIf { it.isNotBlank() } ?: if (latestHas) "" else "Tap to open Rustify"
                    val latestAccent = latest.optInt("accent", Ui.GREEN)
                    update(context, ids, latestTitle, latestArtist, latestPlaying, latestAccent, latestHas, bmp)
                }
            }
        }

        private fun update(
            context: Context,
            ids: IntArray,
            title: String,
            artist: String,
            playing: Boolean,
            accent: Int,
            hasTrack: Boolean,
            art: Bitmap?
        ) {
            val manager = AppWidgetManager.getInstance(context)
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val toggle = PendingIntent.getBroadcast(
                context, 1,
                Intent(context, RustifyWidgetActionsReceiver::class.java).setAction(RustifyWidgetActionsReceiver.ACTION_TOGGLE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val next = PendingIntent.getBroadcast(
                context, 2,
                Intent(context, RustifyWidgetActionsReceiver::class.java).setAction(RustifyWidgetActionsReceiver.ACTION_NEXT),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            for (id in ids) {
                val rv = RemoteViews(context.packageName, R.layout.widget_rustify)
                rv.setTextViewText(R.id.widget_title, title)
                rv.setTextViewText(R.id.widget_artist, artist)
                rv.setViewVisibility(R.id.widget_artist, if (artist.isBlank()) View.GONE else View.VISIBLE)
                rv.setImageViewResource(R.id.widget_play, if (playing) R.drawable.ic_notif_pause else R.drawable.ic_notif_play)
                rv.setContentDescription(R.id.widget_play, if (playing) "Pause" else "Play")
                rv.setContentDescription(R.id.widget_root, if (hasTrack) "$title by $artist" else "Rustify Mobile")
                rv.setInt(R.id.widget_play, "setColorFilter", accent)
                rv.setInt(R.id.widget_next, "setColorFilter", Color.WHITE)
                if (art != null) {
                    rv.setImageViewBitmap(R.id.widget_art, art)
                } else {
                    rv.setImageViewResource(R.id.widget_art, R.drawable.ic_notification)
                }
                rv.setOnClickPendingIntent(R.id.widget_root, open)
                rv.setOnClickPendingIntent(R.id.widget_art, open)
                rv.setOnClickPendingIntent(R.id.widget_play, toggle)
                rv.setOnClickPendingIntent(R.id.widget_next, next)
                manager.updateAppWidget(id, rv)
            }
        }
    }
}
