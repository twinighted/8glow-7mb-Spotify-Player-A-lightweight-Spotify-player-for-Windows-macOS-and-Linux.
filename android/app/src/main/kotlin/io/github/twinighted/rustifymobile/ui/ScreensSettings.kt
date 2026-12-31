package io.github.twinighted.rustifymobile.ui
import io.github.twinighted.rustifymobile.core.Ui_Color

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.RustifyApp
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.Core
import io.github.twinighted.rustifymobile.core.Repo
import org.json.JSONObject

/** Settings-rich screen inspired by On Repeat. Every control is wired to the Rust settings file. */
class SettingsScreen(context: Context, activity: MainActivity) : Screen(context, activity) {
    private val listener: () -> Unit = { onSettingsChanged() }
    private var cssInput: EditText? = null
    private var proxyHostInput: EditText? = null
    private var proxyPortInput: EditText? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var crashText = ""
    private var watchdogText = ""
    private var logsRequested = false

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
        // Do not rebuild the screen (it holds text fields) on a track or accent change.
        invalidate()
    }

    private fun render() {
        applyInsets()
        val s = AppState.settings
        // Keep any unsaved text and the scroll position across a settings refresh.
        val draftCss = cssInput?.text?.toString()
        val draftHost = proxyHostInput?.text?.toString()
        val draftPort = proxyPortInput?.text?.toString()
        val prevScroll = scroll.scrollY
        content.removeAllViews()
        content.addView(header("Settings", "Rustify Mobile ${RustifyApp.VERSION_NAME} · looks, sound and account", null, null, null))
        content.addView(spacer(4))

        // ---- Appearance ----
        val appearance = card("APPEARANCE")
        appearance.addView(switchRow("AMOLED black when idle", "While nothing plays, the song colour fades to True Black.", s.amoledIdle) { on ->
            AppState.update(JSONObject().put("amoled_idle", on))
        })
        appearance.addView(switchRow("Transparent glass", "Clear glass with a faint white sheen instead of tinted frost. Opacity still sets sheen strength.", s.transparentGlass) { on ->
            AppState.update(JSONObject().put("transparent_glass", on))
        })
        appearance.addView(labelRow("Pulse colour", "Song colour follows the album art. Custom uses one colour everywhere."))
        val pulseRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val songChip = chipButton("Song colour", s.pulseMode != "custom") { AppState.update(JSONObject().put("pulse_mode", "song")) }
        val customChip = chipButton("Custom", s.pulseMode == "custom") { AppState.update(JSONObject().put("pulse_mode", "custom")) }
        pulseRow.addView(songChip)
        val lpCustom = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpCustom.leftMargin = (6f * dm).toInt()
        pulseRow.addView(customChip, lpCustom)
        appearance.addView(pulseRow)
        if (s.pulseMode == "custom") {
            appearance.addView(colorSwatches(s.customColor))
        }
        appearance.addView(sliderRow("Glass bar opacity", s.glassOpacity, { v ->
            AppState.update(JSONObject().put("glass_opacity", v))
        }))
        appearance.addView(sliderRow("Outline opacity", s.outlineOpacity, { v ->
            AppState.update(JSONObject().put("outline_opacity", v))
        }))
        appearance.addView(labelRow("Custom CSS", "--accent, --glass-opacity, --outline-opacity, --amoled-idle. Separate with ; or a new line."))
        val css = Ui.glassInput(context, "--accent: #1ED760; --glass-opacity: 0.24")
        css.isSingleLine = false
        css.minLines = 3
        css.maxLines = 5
        css.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val cssValue = draftCss ?: s.customCss
        if (cssValue.isNotEmpty()) css.setText(cssValue)
        cssInput = css
        appearance.addView(css, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val cssBtns = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val applyCss = GlassButton(context).apply {
            configure(null, "Apply CSS", 42f, true, accent)
            textSp = 13f
            contentDescription = "Apply custom CSS"
            action = { applyCustomCss(css.text?.toString().orEmpty()) }
        }
        cssBtns.addView(applyCss)
        val resetCss = GlassButton(context).apply {
            configure(null, "Reset", 42f, false, accent)
            textSp = 13f
            contentDescription = "Reset custom CSS"
            action = {
                css.setText("")
                AppState.update(JSONObject().put("custom_css", ""))
                activity.toast("Custom CSS cleared")
            }
        }
        val lpReset = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpReset.leftMargin = (6f * dm).toInt()
        cssBtns.addView(resetCss, lpReset)
        val lpBtns = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpBtns.topMargin = (4f * dm).toInt()
        appearance.addView(cssBtns, lpBtns)
        addCard(appearance)

        // ---- Playback ----
        val playback = card("PLAYBACK")
        playback.addView(switchRow("Smart shuffle", "App-started queues are shuffled in Rust and avoid back-to-back songs by one artist.", s.smartShuffle) { on ->
            AppState.update(JSONObject().put("smart_shuffle", on))
        })
        playback.addView(switchRow("Auto-advance", "Play the next song in the queue when one ends (also in the demo preview). When off, playback stops after the current song.", s.autoAdvance) { on ->
            AppState.update(JSONObject().put("auto_advance", on))
        })
        playback.addView(switchRow("Canvas in Now Playing", "Show the Canvas panel in the full player when a clip is available.", s.canvas) { on ->
            AppState.update(JSONObject().put("canvas", on))
        })
        playback.addView(switchRow("Translated lyrics", "Show English under each original lyric line. No Premium needed; original only when none exists.", s.translateLyrics) { on ->
            AppState.update(JSONObject().put("translate_lyrics", on))
            activity.app.controller.reloadLyrics(on, force = on)
        })
        playback.addView(switchRow("BPM reactive outlines", "Pulse glass outlines and glow in the song colour on the beat. Off when paused, hidden or screen off.", s.bpmPulse) { on ->
            AppState.update(JSONObject().put("bpm_pulse", on))
        })
        addCard(playback)

        // ---- Sleep timer ----
        val sleep = card("SLEEP TIMER")
        val remain = activity.app.controller.sleepTimerRemainingMinutes()
        sleep.addView(labelRow("Stop playback after", if (remain > 0) "Sleep timer set for $remain more minutes." else "No timer running. Uses one system alarm, no polling."))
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

        // ---- Downloads ----
        val downloads = card("DOWNLOADS")
        downloads.addView(labelRow("Audio quality", "Quality Rustify asks Spotify for when streaming and downloading. Auto takes the best format your account allows; 320, 160 and 96 cap the bitrate. Downloads save track info, artwork and lyrics too."))
        val qualityRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for ((value, label) in listOf("auto" to "Auto", "320" to "320 kbps", "160" to "160 kbps", "96" to "96 kbps")) {
            val b = chipButton(label, s.downloadQuality == value) { AppState.update(JSONObject().put("download_quality", value)) }
            b.textSp = 12.5f
            b.sizeDp = 38f
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.rightMargin = (4f * dm).toInt()
            qualityRow.addView(b, lp)
        }
        val qScroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(qualityRow)
        }
        downloads.addView(qScroll)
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

        // ---- Network ----
        val network = card("NETWORK")
        network.addView(labelRow("Proxy", "All requests use HTTPS with certificate checks. The proxy, if set, is used by the Rust core for Spotify and lyrics."))
        val proxyRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for ((value, label) in listOf("none" to "No proxy", "http" to "HTTP proxy")) {
            val b = chipButton(label, s.proxyType == value) {
                val patch = JSONObject().put("proxy_type", value)
                if (value == "http" && s.proxyHost.isEmpty()) {
                    patch.put("proxy_host", "127.0.0.1").put("proxy_port", s.proxyPort)
                }
                AppState.update(patch)
            }
            b.textSp = 12.5f
            b.sizeDp = 38f
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.rightMargin = (4f * dm).toInt()
            proxyRow.addView(b, lp)
        }
        network.addView(proxyRow)
        val host = Ui.glassInput(context, "Proxy host")
        host.inputType = InputType.TYPE_CLASS_TEXT
        val hostValue = draftHost ?: s.proxyHost
        if (hostValue.isNotEmpty()) host.setText(hostValue)
        proxyHostInput = host
        val lpHost = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (46f * dm).toInt())
        lpHost.topMargin = (6f * dm).toInt()
        network.addView(host, lpHost)
        val port = Ui.glassInput(context, "Port (1-65535)")
        port.inputType = InputType.TYPE_CLASS_NUMBER
        port.filters = arrayOf(android.text.InputFilter.LengthFilter(5))
        port.setText(draftPort ?: if (s.proxyPort > 0) s.proxyPort.toString() else "8080")
        proxyPortInput = port
        val lpPort = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (46f * dm).toInt())
        lpPort.topMargin = (6f * dm).toInt()
        network.addView(port, lpPort)
        val applyProxy = GlassButton(context).apply {
            configure(null, "Apply proxy", 42f, true, accent)
            textSp = 13f
            contentDescription = "Apply proxy settings"
            action = { applyProxy(host.text?.toString().orEmpty(), port.text?.toString().orEmpty()) }
        }
        val lpProxyBtn = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpProxyBtn.topMargin = (6f * dm).toInt()
        network.addView(applyProxy, lpProxyBtn)
        network.addView(labelRow("", if (s.proxyType == "http") "Proxy: ${s.proxyHost}:${s.proxyPort}" else "Direct connection (no proxy)"))
        addCard(network)

        // ---- Account ----
        val account = card("ACCOUNT")
        val signedIn = AppState.signedIn
        val demo = Repo.isDemo
        val statusText = when {
            demo -> "Demo preview · no audio (browsing only)"
            signedIn -> "Signed in${if (AppState.profileName.isNotEmpty()) " as ${AppState.profileName}" else ""} · plays on this phone"
            else -> "Signed out"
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
        if (signedIn || demo) {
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
        about.addView(labelRow("Rust core ${Core.version()}", "Spotify pairing login, on-device audio playback and downloads, Spotify catalog, lyrics, smart shuffle, crash logs and watchdog run in Rust."))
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
            maxLines = 4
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

    private fun sliderRow(title: String, value: Float, onCommit: (Float) -> Unit): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val v = (4f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(Ui.label(context, title, 15.5f, Color.WHITE), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val pct = Ui.label(context, "${(value * 100f).toInt()}%", 13.5f, Color.WHITE, 0.78f)
        row.addView(pct)
        col.addView(row)
        val slider = GlassSlider(context).apply {
            this.accent = this@SettingsScreen.accent
            setValueSilently(value)
            contentDescription = title
            this.onChange = { pct.text = "${(it * 100f).toInt()}%" }
            this.onCommit = onCommit
        }
        col.addView(slider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return col
    }

    private fun colorSwatches(current: String): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val v = (6f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        val colors = listOf("#FF5FA2", "#3DA5FF", "#FFB23D", "#A66BFF", "#1ED760", "#FF3B5C")
        for (hex in colors) {
            val color = Ui_Color.parse(hex) ?: Ui.GREEN
            val selected = current.equals(hex, ignoreCase = true)
            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    setStroke(((if (selected) 3f else 1.5f) * dm).toInt().coerceAtLeast(1), if (selected) Color.WHITE else Ui.withAlpha(Color.WHITE, 0.5f))
                }
                contentDescription = "Custom colour $hex"
                isClickable = true
                isFocusable = true
                setOnClickListener { AppState.update(JSONObject().put("custom_color", hex).put("pulse_mode", "custom")) }
            }
            val lp = LinearLayout.LayoutParams((36f * dm).toInt(), (36f * dm).toInt())
            lp.rightMargin = (8f * dm).toInt()
            row.addView(dot, lp)
        }
        return row
    }

    private fun applyCustomCss(text: String) {
        val patch = JSONObject()
        var found = 0
        for (raw in text.split(";", "\n")) {
            val line = raw.trim()
            if (line.isEmpty() || !line.contains(":")) continue
            val name = line.substringBefore(":").trim()
            val value = line.substringAfter(":").trim().trimEnd(';').trim()
            when (name) {
                "--accent" -> {
                    val c = Ui_Color.parse(value)
                    if (c != null) {
                        patch.put("custom_color", String.format("#%06X", 0xFFFFFF and c))
                        patch.put("pulse_mode", "custom")
                        found++
                    }
                }
                "--glass-opacity" -> value.toFloatOrNull()?.let {
                    patch.put("glass_opacity", it.coerceIn(0f, 0.8f))
                    found++
                }
                "--outline-opacity" -> value.toFloatOrNull()?.let {
                    patch.put("outline_opacity", it.coerceIn(0f, 1f))
                    found++
                }
                "--amoled-idle" -> when (value.lowercase()) {
                    "1", "true", "on" -> { patch.put("amoled_idle", true); found++ }
                    "0", "false", "off" -> { patch.put("amoled_idle", false); found++ }
                }
            }
        }
        patch.put("custom_css", text.take(4096))
        AppState.update(patch) { ok ->
            activity.toast(
                when {
                    !ok -> "Couldn't save custom CSS"
                    found > 0 -> "Custom CSS applied ($found variables)"
                    else -> "Saved. No known CSS variables found."
                }
            )
        }
    }

    private fun applyProxy(host: String, portText: String) {
        val cleanHost = host.trim()
        val port = portText.trim().toIntOrNull()
        if (cleanHost.isEmpty() || !cleanHost.matches(Regex("[A-Za-z0-9.\\-_:\\[\\]]{1,255}"))) {
            activity.toast("Enter a proxy host, for example 127.0.0.1")
            return
        }
        if (port == null || port !in 1..65535) {
            activity.toast("Enter a port from 1 to 65535")
            return
        }
        val patch = JSONObject().put("proxy_type", "http").put("proxy_host", cleanHost).put("proxy_port", port)
        AppState.update(patch) { ok -> activity.toast(if (ok) "Proxy applied" else "Couldn't save proxy settings") }
    }
}

// ---------------------------------------------------------------------------
// Login (Spotify device pairing: short code shown here, approved in the browser)
// ---------------------------------------------------------------------------

class LoginScreen(context: Context, private val activity: MainActivity) : FrameLayout(context) {
    private val dm = resources.displayMetrics.density
    private val bg = SongBackgroundView(context).apply { dim = 0.55f }
    private val scroll = ScrollView(context).apply {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
    }
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val codeView = Ui.label(context, "", 34f, Color.WHITE, 0.96f).apply {
        gravity = Gravity.CENTER
        letterSpacing = 0.16f
        typeface = android.graphics.Typeface.MONOSPACE
        setPadding(0, (8f * dm).toInt(), 0, (8f * dm).toInt())
    }
    private val codeBox = GlassCard(context).apply {
        cornerDp = 20f
        accent = Ui.GREEN
        visibility = View.GONE
        addView(codeView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    }
    private val statusView = Ui.label(context, "", 12.5f, Color.WHITE, 0.78f).apply {
        maxLines = 8
        ellipsize = null
        gravity = Gravity.CENTER
    }
    private var primaryBtn: GlassButton? = null
    private var openBtn: GlassButton? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var waiting = false
    private var hostResumed = false
    private var pollIntervalMs = 5000L
    private var generation = 0
    private var verificationUrl = ""
    private val pollRunnable = Runnable { pollOnce() }
    private var topInset = 0
    private var bottomInset = 0

    init {
        visibility = View.GONE
        addView(bg, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scroll.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        build()
    }

    private fun build() {
        content.removeAllViews()
        scroll.clipToPadding = true
        scroll.setPadding(0, topInset, 0, 0)
        content.setPadding((22f * dm).toInt(), (16f * dm).toInt(), (22f * dm).toInt(), bottomInset + (20f * dm).toInt())
        val topRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val close = GlassButton(context).apply {
            configure("close", null, 46f, false, Ui.GREEN, 20f)
            contentDescription = "Close sign in"
            action = { activity.closeLogin() }
        }
        topRow.addView(close)
        topRow.addView(Ui.label(context, "Connect Spotify", 22f, Color.WHITE), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(topRow)

        val card = GlassCard(context).apply { cornerDp = 26f; accent = Ui.GREEN }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16f * dm).toInt()
            setPadding(p, p, p, p)
        }
        col.addView(Ui.label(context, "Sign in with your Spotify account", 15.5f, Color.WHITE))
        col.addView(Ui.label(context, "1. Tap Sign in. Rustify shows a short code and opens the Spotify pairing page in your browser.\n2. Type the code there and approve access.\n3. Come back to this app; music then plays on this phone itself.\n\nSpotify Premium is not needed for playback. Tokens stay encrypted on this phone.", 12.5f, Color.WHITE, 0.72f).apply {
            maxLines = 10
            ellipsize = null
            setLineSpacing(2f * dm, 1f)
            setPadding(0, (6f * dm).toInt(), 0, (8f * dm).toInt())
        })
        val lpCode = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpCode.topMargin = (4f * dm).toInt()
        col.addView(codeBox, lpCode)
        col.addView(Ui.label(context, "Type this code on spotify.com/pair", 12f, Color.WHITE, 0.66f).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            tag = "code_hint"
        })
        val signIn = GlassButton(context).apply {
            configure("spotify", "Sign in with Spotify", 50f, true, Ui.GREEN, 21f)
            textSp = 15f
            contentDescription = "Sign in with Spotify"
            action = { startLogin() }
        }
        primaryBtn = signIn
        val lpOpen = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpOpen.topMargin = (10f * dm).toInt()
        col.addView(signIn, lpOpen)
        val openAgain = GlassButton(context).apply {
            configure(null, "Open pairing page in browser", 44f, false, Ui.GREEN)
            textSp = 13.5f
            contentDescription = "Open the Spotify pairing page in the browser"
            visibility = View.GONE
            action = { openBrowser() }
        }
        openBtn = openAgain
        col.addView(openAgain, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        col.addView(statusView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(col)
        val lpCard = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpCard.topMargin = (14f * dm).toInt()
        content.addView(card, lpCard)
    }

    fun setInsets(top: Int, bottom: Int) {
        if (top == topInset && bottom == bottomInset) return
        topInset = top
        bottomInset = bottom
        scroll.clipToPadding = true
        scroll.setPadding(0, topInset, 0, 0)
        content.setPadding((22f * dm).toInt(), (16f * dm).toInt(), (22f * dm).toInt(), bottomInset + (20f * dm).toInt())
    }

    fun prepare() {
        cancelLogin()
        hostResumed = false
        statusView.text = ""
        codeView.text = ""
        codeBox.visibility = View.GONE
        setCodeHint(false)
        openBtn?.visibility = View.GONE
        primaryBtn?.isEnabled = true
        verificationUrl = ""
    }

    /** Stops polling when the login screen closes or the app goes to the background. */
    fun cancelLogin() {
        generation++
        waiting = false
        handler.removeCallbacks(pollRunnable)
    }

    /** Polling resumes only while the app is in front and this screen is visible. */
    fun onHostResume() {
        hostResumed = true
        if (waiting && visibility == View.VISIBLE) schedulePoll(400L)
    }

    fun onHostPause() {
        hostResumed = false
        handler.removeCallbacks(pollRunnable)
    }

    private fun setCodeHint(shown: Boolean) {
        (content.findViewWithTag<View>("code_hint"))?.visibility = if (shown) View.VISIBLE else View.GONE
    }

    private fun startLogin() {
        if (waiting) return
        statusView.text = "Requesting a sign-in code…"
        primaryBtn?.isEnabled = false
        codeBox.visibility = View.GONE
        setCodeHint(false)
        openBtn?.visibility = View.GONE
        val gen = ++generation
        Repo.loginStart { result ->
            if (gen != generation) return@loginStart
            result.onSuccess { res ->
                codeView.text = res.optString("userCode")
                verificationUrl = res.optString("url").ifEmpty { res.optString("verificationUri", "https://spotify.com/pair") }
                pollIntervalMs = res.optLong("interval", 5L).coerceIn(1L, 60L) * 1000L
                codeBox.visibility = View.VISIBLE
                setCodeHint(true)
                openBtn?.visibility = View.VISIBLE
                primaryBtn?.isEnabled = true
                statusView.text = "Type this code on spotify.com/pair, then approve access. This screen checks automatically."
                waiting = true
                if (hostResumed) {
                    openBrowser()
                    schedulePoll(pollIntervalMs)
                }
            }.onFailure { err ->
                primaryBtn?.isEnabled = true
                statusView.text = err.message ?: "Couldn't request a sign-in code. Try again."
            }
        }
    }

    private fun openBrowser() {
        if (verificationUrl.isEmpty()) return
        runCatching {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(verificationUrl))
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
        }.onFailure {
            statusView.text = "No browser is available. Open spotify.com/pair yourself and type the code shown here."
        }
    }

    private fun schedulePoll(delayMs: Long) {
        handler.removeCallbacks(pollRunnable)
        if (waiting && hostResumed && visibility == View.VISIBLE) handler.postDelayed(pollRunnable, delayMs)
    }

    private fun pollOnce() {
        if (!waiting || !hostResumed || visibility != View.VISIBLE) return
        val gen = generation
        Repo.loginPoll { result ->
            val res = result.getOrNull()
            if (res != null) {
                val missing = missingScopesText(res)
                if (missing != null) {
                    // Spotify granted fewer permissions than the real screens need.
                    // The engine keeps any previous session untouched; show what is missing.
                    // Ignore results from an older closed login attempt.
                    if (gen != generation) return@loginPoll
                    waiting = false
                    handler.removeCallbacks(pollRunnable)
                    statusView.text = missing
                    resetButtons()
                    return@loginPoll
                }
            }
            if (res != null && res.optString("status") == "approved") {
                // Approval already created the native session, so save it even if this
                // screen was closed while the poll was in flight.
                waiting = false
                handler.removeCallbacks(pollRunnable)
                val access = res.optString("accessToken")
                val refresh = res.optString("refreshToken")
                val expires = res.optLong("expiresAtMs", 0L)
                val username = res.optString("username")
                if (Repo.saveDeviceSession(access, refresh, expires, username)) {
                    activity.onSignedIn(username)
                } else if (gen == generation) {
                    statusView.text = "Couldn't save the session. Try again."
                    resetButtons()
                }
                return@loginPoll
            }
            if (gen != generation || !waiting) return@loginPoll
            result.onSuccess { res ->
                when (res.optString("status")) {
                    "pending" -> schedulePoll(pollIntervalMs)
                    "slow_down" -> {
                        pollIntervalMs = (pollIntervalMs + 5000L).coerceAtMost(60000L)
                        schedulePoll(pollIntervalMs)
                    }
                    "expired" -> {
                        waiting = false
                        statusView.text = "The code expired. Tap Sign in with Spotify to get a new code."
                        resetButtons()
                    }
                    "denied" -> {
                        waiting = false
                        statusView.text = "Request declined. You can try again."
                        resetButtons()
                    }
                    else -> {
                        waiting = false
                        statusView.text = "Sign in did not finish. Try again."
                        resetButtons()
                    }
                }
            }.onFailure { err ->
                statusView.text = err.message ?: "Couldn't check sign in. Check your connection."
                if (waiting) schedulePoll(pollIntervalMs)
            }
        }
    }

    private fun resetButtons() {
        primaryBtn?.isEnabled = true
        codeBox.visibility = View.GONE
        setCodeHint(false)
        openBtn?.visibility = View.GONE
    }

    /** Text to show when the token grant line did not include a needed scope. */
    private fun missingScopesText(res: JSONObject): String? {
        val arr = res.optJSONArray("missingScopes") ?: return null
        if (arr.length() == 0) return null
        val names = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val name = arr.optString(i).trim()
            if (name.isNotEmpty()) names.add(name)
        }
        if (names.isEmpty()) return null
        return "Spotify did not grant access to: ${names.joinToString(", ")}. Open spotify.com/account/apps, remove Rustify Mobile, then sign in again."
    }
}
