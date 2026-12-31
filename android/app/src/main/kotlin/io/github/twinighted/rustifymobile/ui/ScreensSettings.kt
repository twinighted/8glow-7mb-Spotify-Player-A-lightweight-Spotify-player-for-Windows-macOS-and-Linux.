package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.RustifyApp
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.Core
import io.github.twinighted.rustifymobile.core.Repo
import org.json.JSONObject

class SettingsScreen(context: Context, activity: MainActivity) : Screen(context, activity) {
    private val listener: () -> Unit = { onSettingsChanged() }
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var crashText = ""
    private var watchdogText = ""
    private var logsRequested = false
    private var confirmClearCache = false

    init {
        AppState.addListener(listener)
    }

    override fun onDetachedFromWindow() {
        AppState.removeListener(listener)
        logsRequested = false
        super.onDetachedFromWindow()
    }

    /** Reads crash and watchdog logs off the main thread, then updates the About card. */
    private fun requestLogs() {
        if (logsRequested) return
        logsRequested = true
        Repo.bg {
            val c = Core.readCrash()
            val w = Core.readWatchdog()
            mainHandler.post {
                if (!isAttachedToWindow) {
                    logsRequested = false
                    return@post
                }
                crashText = c
                watchdogText = w
                if (isVisible) render()
            }
        }
    }

    private fun onSettingsChanged() {
        dirty = true
        if (isVisible) {
            dirty = false
            render()
        }
    }

    override fun onShown() {
        isVisible = true
        dirty = false
        render()
    }

    override fun refresh() = render()

    protected override fun onAccentChanged() {
        // Cards, chips and buttons keep the accent they were built with, so rebuild to follow
        // the new song palette. render() restores the scroll position.
        if (isVisible) render() else dirty = true
    }

    private fun render() {
        applyInsets()
        val s = AppState.settings
        val prevScroll = scroll.scrollY
        content.removeAllViews()
        content.addView(header("Settings", "Rustify Mobile ${RustifyApp.VERSION_NAME} · looks, motion, sound and storage", null, null, null))
        content.addView(spacer(4))

        // ---- Appearance ----
        val appearance = card("APPEARANCE")
        appearance.addView(switchRow("AMOLED black when idle", "While nothing plays, the song colour fades to True Black.", s.amoledIdle) { on ->
            AppState.update(JSONObject().put("amoled_idle", on))
        })
        appearance.addView(switchRow("Transparent glass", "Clear glass with a faint white sheen instead of tinted frost. Transparency still sets the sheen strength.", s.transparentGlass) { on ->
            AppState.update(JSONObject().put("transparent_glass", on))
        })
        appearance.addView(labelRow(
            "Glass & overlay transparency",
            "Higher values add more glass pill and card fill, and stronger idle sheen, ripple, glow and song-colour wash overlay. Lower values are clearer."
        ))
        appearance.addView(percentSlider(s.glassOpacity, 0.8f) { v ->
            AppState.update(JSONObject().put("glass_opacity", v.coerceIn(0f, 0.8f)))
        })
        appearance.addView(labelRow(
            "Song colours",
            "Colours come from the playing song's artwork (dominant colour, second accent and a dark smoky base). Green shows only when nothing is playing."
        ))
        addCard(appearance)

        // ---- Animations ----
        val anim = card("ANIMATIONS")
        anim.addView(switchRow(
            "Animations",
            "Master switch for button motion, screen transitions and idle glass motion. Off stops all frame animations, sheen and glow breathing.",
            s.animations
        ) { on -> AppState.update(JSONObject().put("animations", on)) })
        anim.addView(switchRow(
            "Play button motion",
            "Play and pause squish, glow burst and icon morph.",
            s.animPlay
        ) { on -> AppState.update(JSONObject().put("anim_play", on)) })
        anim.addView(switchRow(
            "Skip & previous buttons",
            "Next and previous buttons kick in the direction they skip.",
            s.animSkip
        ) { on -> AppState.update(JSONObject().put("anim_skip", on)) })
        anim.addView(switchRow(
            "Glass press & glow",
            "Buttons squish on press, overshoot on release, glow burst and breathe gently while idle.",
            s.animPress
        ) { on -> AppState.update(JSONObject().put("anim_press", on)) })
        anim.addView(switchRow(
            "Glass ripple & idle sheen",
            "Thin light ripple ring on tap, plus a slow moving sheen and rim shimmer across glass while idle.",
            s.animRipple
        ) { on -> AppState.update(JSONObject().put("anim_ripple", on)) })
        anim.addView(switchRow(
            "Screen transitions",
            "Player enter and exit motion, sheets and tab changes.",
            s.animTransitions
        ) { on -> AppState.update(JSONObject().put("anim_transitions", on)) })
        anim.addView(switchRow(
            "Song colour wash",
            "Soft animated colour wash between song palettes on the player and every screen.",
            s.animWash
        ) { on -> AppState.update(JSONObject().put("anim_wash", on)) })
        anim.addView(switchRow(
            "BPM reactive outlines",
            "Pulse glass outlines and glow in the song colour on the beat. Off when paused, hidden or screen off.",
            s.bpmPulse
        ) { on -> AppState.update(JSONObject().put("bpm_pulse", on)) })
        anim.addView(speedSliderRow(s.animSpeed))
        val resetRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val resetSpeed = GlassButton(context).apply {
            configure(null, "Reset speed", 38f, false, accent)
            textSp = 12.5f
            contentDescription = "Reset animation speed to 1x"
            // The AppState settings listener re-renders this screen once after the update.
            action = { AppState.update(JSONObject().put("anim_speed", 1.0)) }
        }
        resetRow.addView(resetSpeed)
        anim.addView(resetRow)
        addCard(anim)

        // ---- Playback ----
        val playback = card("PLAYBACK")
        playback.addView(switchRow(
            "Auto-advance",
            "Play the next song in the queue when one ends. When off, playback stops after the current song.",
            s.autoAdvance
        ) { on -> AppState.update(JSONObject().put("auto_advance", on)) })
        playback.addView(switchRow(
            "Translated lyrics",
            "Show English under each original lyric line. No Premium needed; original only when none exists.",
            s.translateLyrics
        ) { on ->
            AppState.update(JSONObject().put("translate_lyrics", on))
            activity.app.controller.reloadLyrics(on, force = on)
        })
        addCard(playback)

        // ---- Sleep timer ----
        val sleep = card("SLEEP TIMER")
        val remain = activity.app.controller.sleepTimerRemainingMinutes()
        sleep.addView(labelRow(
            "Stop playback after",
            if (remain > 0) "Sleep timer set for $remain more minutes. Playback fades the volume out over about 6 seconds before it stops."
            else "No timer running. Playback fades the volume out over about 6 seconds before it stops. Uses one system alarm, no polling."
        ))
        val sleepRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val sleepOptions = listOf(0 to "Off", 5 to "5", 10 to "10", 15 to "15", 30 to "30", 45 to "45", 60 to "60")
        val currentMinutes = activity.app.store.sleepMinutes
        for ((mins, label) in sleepOptions) {
            val b = chipButton(label, remain > 0 && mins == currentMinutes) {
                activity.app.controller.setSleepTimer(mins)
                activity.toast(if (mins == 0) "Sleep timer off" else "Sleep timer set for $mins minutes")
                render()
            }
            b.textSp = 12.5f
            b.sizeDp = 38f
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.rightMargin = (4f * dm).toInt()
            sleepRow.addView(b, lp)
        }
        val sleepScroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(sleepRow)
        }
        sleep.addView(sleepScroll)
        addCard(sleep)

        // ---- Storage & cache ----
        val storage = card("STORAGE & CACHE")
        storage.addView(labelRow(
            "Cache size limit",
            "How much space streamed songs may use. Oldest cached songs are removed first; saved downloads are kept separately."
        ))
        val limitRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        for (mb in listOf(256, 512, 1024, 2048)) {
            val selected = s.cacheLimitMb == mb
            val b = chipButton(if (mb >= 1024) "${mb / 1024} GB" else "$mb MB", selected) {
                // The AppState settings listener re-renders the selected chip once after the update.
                AppState.update(JSONObject().put("cache_limit_mb", mb)) { ok ->
                    if (ok) activity.toast("Cache limit set to ${if (mb >= 1024) "${mb / 1024} GB" else "$mb MB"}")
                }
            }
            b.textSp = 12.5f
            b.sizeDp = 38f
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.rightMargin = (4f * dm).toInt()
            limitRow.addView(b, lp)
        }
        storage.addView(android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(limitRow)
        })
        addCard(storage)

        // ---- Clear cache (visible, with confirm step) ----
        val cache = card("CACHE")
        cache.addView(labelRow(
            "Clear cache",
            "Removes cached songs, cached lyrics and artwork. Keeps saved downloads."
        ))
        val clearCache = GlassButton(context).apply {
            configure("trash", "Clear cache", 46f, true, accent, 19f)
            textSp = 14f
            contentDescription = "Clear cached songs, lyrics and artwork"
            action = {
                confirmClearCache = true
                render()
            }
        }
        cache.addView(clearCache, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        if (confirmClearCache) {
            val confirmCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = (10f * dm).toInt()
                setPadding(p, p, p, p)
            }
            confirmCol.addView(Ui.label(
                context,
                "Clear cached songs, lyrics and artwork? Saved downloads are kept.",
                13.5f, Color.WHITE, 0.86f
            ).apply { maxLines = 3; ellipsize = null })
            val confirmRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val cancel = GlassButton(context).apply {
                configure(null, "Cancel", 38f, false, accent)
                textSp = 12.5f
                contentDescription = "Cancel clearing the cache"
                action = {
                    confirmClearCache = false
                    render()
                }
            }
            confirmRow.addView(cancel)
            val confirm = GlassButton(context).apply {
                configure("trash", "Clear cache", 38f, true, accent, 15f)
                textSp = 12.5f
                contentDescription = "Confirm clearing the cache"
                action = {
                    confirmClearCache = false
                    Repo.clearCache { result ->
                        result.onSuccess { freed ->
                            activity.toast("Cache cleared · ${formatBytes(freed)} freed")
                        }.onFailure { err ->
                            activity.toast(err.message ?: "Could not clear the cache. Try again.")
                        }
                        render()
                    }
                }
            }
            val lpConfirm = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpConfirm.leftMargin = (6f * dm).toInt()
            confirmRow.addView(confirm, lpConfirm)
            val lpRow = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpRow.topMargin = (4f * dm).toInt()
            confirmCol.addView(confirmRow, lpRow)
            cache.addView(confirmCol, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        addCard(cache)

        // ---- Downloads ----
        val downloads = card("DOWNLOADS")
        downloads.addView(labelRow(
            "Audio quality — 160 kbps (fixed)",
            "Streaming and downloads always use 160 kbps Ogg. Saved downloads keep audio, artwork and lyrics."
        ))
        val savedCount = activity.app.store.downloadIds.size
        val dlRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dlRow.addView(Ui.label(context, "$savedCount songs saved", 13.5f, Color.WHITE, 0.72f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val clearDl = GlassButton(context).apply {
            configure("trash", "Clear", 40f, false, accent, 16f)
            textSp = 13f
            contentDescription = "Clear downloads"
            action = {
                Repo.clearDownloads {
                    activity.toast("Downloads cleared")
                    render()
                }
            }
        }
        dlRow.addView(clearDl)
        downloads.addView(dlRow)
        addCard(downloads)

        // ---- Account ----
        val account = card("ACCOUNT")
        val signedIn = AppState.signedIn
        val statusText = if (signedIn) {
            "Signed in${if (AppState.profileName.isNotEmpty()) " as ${AppState.profileName}" else ""} · plays on this phone"
        } else {
            "Signed out"
        }
        account.addView(labelRow(statusText, "Spotify tokens stay on this phone, encrypted with the Android Keystore."))
        val accRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val signInBtn = GlassButton(context).apply {
            configure("spotify", if (signedIn) "Switch account" else "Sign in", 46f, true, accent, 19f)
            textSp = 14f
            contentDescription = "Sign in with Spotify"
            action = { activity.openLogin() }
        }
        accRow.addView(signInBtn)
        if (signedIn) {
            val outBtn = GlassButton(context).apply {
                configure(null, "Sign out", 42f, false, accent)
                textSp = 13f
                contentDescription = "Sign out"
                action = { activity.signOut() }
            }
            val lpOut = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpOut.leftMargin = (6f * dm).toInt()
            accRow.addView(outBtn, lpOut)
        }
        account.addView(accRow)
        addCard(account)

        // ---- About ----
        val about = card("ABOUT")
        about.addView(labelRow("Rustify Mobile ${RustifyApp.VERSION_NAME}", "Version code ${RustifyApp.VERSION_CODE} · Package io.github.twinighted.rustifymobile"))
        about.addView(labelRow(
            "Rust core ${Core.version()}",
            "Spotify pairing login, on-device audio playback and downloads, Spotify catalog, lyrics, crash logs and watchdog run in Rust."
        ))
        about.addView(labelRow(
            "Discord status",
            "Not sent. Discord does not let third-party Android apps set its Spotify card or Rich Presence without an approved Discord app, extra sign-in or a companion app, so Rustify does not fake it."
        ))
        val crash = crashText
        val watchdog = watchdogText
        requestLogs()
        about.addView(labelRow(
            "Crash log",
            when {
                crash.isNotEmpty() -> "last-crash.txt is saved in files/ and mirrored to Android/data/io.github.twinighted.rustifymobile/files/."
                else -> "No crash recorded."
            }
        ))
        if (watchdog.isNotEmpty()) {
            about.addView(labelRow("Watchdog report", "The UI thread stopped answering a heartbeat on a previous run."))
        }
        val logRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (crash.isNotEmpty()) {
            val viewCrash = GlassButton(context).apply {
                configure(null, "View crash", 42f, false, accent)
                textSp = 13f
                contentDescription = "View last crash"
                action = { activity.showTextOverlay("Last crash", crash) }
            }
            logRow.addView(viewCrash)
        }
        if (watchdog.isNotEmpty()) {
            val viewWd = GlassButton(context).apply {
                configure(null, "Watchdog", 42f, false, accent)
                textSp = 13f
                contentDescription = "View watchdog report"
                action = { activity.showTextOverlay("Watchdog report", watchdog) }
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.leftMargin = (6f * dm).toInt()
            logRow.addView(viewWd, lp)
        }
        if (crash.isNotEmpty() || watchdog.isNotEmpty()) {
            val clear = GlassButton(context).apply {
                configure("trash", "Clear logs", 42f, false, accent, 16f)
                textSp = 13f
                contentDescription = "Clear crash and watchdog logs"
                action = {
                    Core.clearCrash()
                    Core.clearWatchdog()
                    crashText = ""
                    watchdogText = ""
                    activity.toast("Logs cleared")
                    render()
                }
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.leftMargin = (6f * dm).toInt()
            logRow.addView(clear, lp)
        }
        about.addView(logRow)
        addCard(about)
        content.addView(spacer(14))
        if (prevScroll > 0) {
            scroll.post {
                val viewport = scroll.height - scroll.paddingTop - scroll.paddingBottom
                val max = ((scroll.getChildAt(0)?.height ?: 0) - viewport).coerceAtLeast(0)
                scroll.scrollTo(0, prevScroll.coerceIn(0, max))
            }
        }
    }

    /** A 0..1 fraction slider that shows a percentage; `scale` maps the persisted value range. */
    private fun percentSlider(value: Float, maxValue: Float, onCommit: (Float) -> Unit): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val v = (4f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val title = Ui.label(context, "Transparency", 13f, Color.WHITE, 0.72f)
        row.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val pct = Ui.label(context, "${(value * 100f).toInt()}%", 13.5f, Color.WHITE, 0.82f)
        row.addView(pct)
        col.addView(row)
        val commit = onCommit
        val slider = GlassSlider(context).apply {
            accent = this@SettingsScreen.accent
            setValueSilently((value / maxValue).coerceIn(0f, 1f))
            contentDescription = "Glass and overlay transparency"
            onChange = { pct.text = "${(it * maxValue * 100f).toInt()}%" }
            this.onCommit = { fraction -> commit(fraction * maxValue) }
        }
        col.addView(slider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return col
    }

    /** Speed slider shown as 0.5x..2.0x. */
    private fun speedSliderRow(speed: Float): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val v = (4f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(Ui.label(context, "Animation speed", 15.5f, Color.WHITE), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val valueLabel = Ui.label(context, String.format("%.2f×", speed), 13.5f, Color.WHITE, 0.82f)
        row.addView(valueLabel)
        col.addView(row)
        val slider = GlassSlider(context).apply {
            accent = this@SettingsScreen.accent
            setValueSilently(((speed.coerceIn(0.5f, 2f) - 0.5f) / 1.5f).coerceIn(0f, 1f))
            contentDescription = "Animation speed"
            onChange = { fraction ->
                val next = 0.5f + fraction * 1.5f
                valueLabel.text = String.format("%.2f×", next)
            }
            onCommit = { fraction ->
                val next = (0.5f + fraction * 1.5f).coerceIn(0.5f, 2f)
                val rounded = (Math.round(next * 20f) / 20f).coerceIn(0.5f, 2f)
                AppState.update(JSONObject().put("anim_speed", rounded.toDouble()))
            }
        }
        col.addView(slider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val hints = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        hints.addView(Ui.label(context, "0.5× slow", 11.5f, Color.WHITE, 0.5f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        hints.addView(Ui.label(context, "2× fast", 11.5f, Color.WHITE, 0.5f))
        col.addView(hints)
        return col
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format("%.1f KB", kb)
        return String.format("%.1f MB", kb / 1024.0)
    }

    private fun cardLp(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = (12f * dm).toInt()
    }

    private fun card(title: String): LinearLayout {
        val c = GlassCard(context).apply {
            cornerDp = 26f
            accent = accent
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16f * dm).toInt()
            setPadding(p, (14f * dm).toInt(), p, (14f * dm).toInt())
        }
        col.addView(Ui.label(context, title, 11.5f, Color.WHITE, 0.62f).apply { letterSpacing = 0.14f })
        c.addView(col)
        return col
    }

    private fun addCard(card: LinearLayout) {
        val parent = card.parent as? View ?: return
        (parent.parent as? android.view.ViewGroup)?.removeView(parent)
        content.addView(parent, cardLp())
    }

    private fun labelRow(title: String, subtitle: String): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val v = (6f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        if (title.isNotEmpty()) col.addView(Ui.label(context, title, 15.5f, Color.WHITE).apply { maxLines = 2 })
        if (subtitle.isNotEmpty()) col.addView(Ui.label(context, subtitle, 12.5f, Color.WHITE, 0.64f).apply {
            maxLines = 5
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f)
            ellipsize = null
        })
        return col
    }

    private fun switchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val v = (6f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(Ui.label(context, title, 15.5f, Color.WHITE))
        col.addView(Ui.label(context, subtitle, 12f, Color.WHITE, 0.62f).apply {
            maxLines = 3
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
            ellipsize = null
        })
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.rightMargin = (10f * dm).toInt()
        row.addView(col, lp)
        val sw = GlassSwitch(context).apply {
            this.accent = this@SettingsScreen.accent
            setCheckedSilently(checked)
            contentDescription = title
            this.onChange = onChange
        }
        row.addView(sw)
        return row
    }
}
