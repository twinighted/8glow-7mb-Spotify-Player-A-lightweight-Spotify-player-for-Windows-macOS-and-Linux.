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
        playback.addView(switchRow("Auto-advance in demo preview", "Advance the demo preview queue when a song ends. In Spotify Connect mode the Spotify device controls what plays next.", s.autoAdvance) { on ->
            AppState.update(JSONObject().put("auto_advance", on))
        })
        playback.addView(switchRow("Canvas in Now Playing", "Show the Canvas panel in the full player when a clip is available.", s.canvas) { on ->
            AppState.update(JSONObject().put("canvas", on))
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
        downloads.addView(labelRow("Artwork quality", "Largest edge of the artwork saved for offline view. Rustify saves track info, artwork and lyrics; audio stays on Spotify."))
        val qualityRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for ((value, label) in listOf("auto" to "Auto", "320" to "Large", "160" to "Medium", "96" to "Small")) {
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
                activity.app.store.clearDownloads()
                activity.toast("Downloads cleared")
                render()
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
        val demo = activity.app.store.demoMode
        val statusText = when {
            demo -> "Demo preview · no audio (browsing only)"
            signedIn -> "Signed in${if (AppState.profileName.isNotEmpty()) " as ${AppState.profileName}" else ""} · Spotify Connect"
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
        about.addView(labelRow("Rust core ${Core.version()}", "Spotify auth and Web API over HTTPS, lyrics, smart shuffle, crash logs and watchdog run in Rust."))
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
                val max = ((scroll.getChildAt(0)?.height ?: 0) - scroll.height).coerceAtLeast(0)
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
// Login (Connect Spotify with the user's own free developer app, PKCE)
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
    private val clientInput = Ui.glassInput(context, "Spotify Client ID (32 letters and numbers)")
    private val redirectInput = Ui.glassInput(context, "Redirect URI")
    private val statusView = Ui.label(context, "", 12.5f, Color.WHITE, 0.78f).apply {
        maxLines = 4
        ellipsize = null
        gravity = Gravity.CENTER
    }
    private var topInset = 0
    private var bottomInset = 0

    init {
        visibility = View.GONE
        addView(bg, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scroll.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        clientInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        clientInput.filters = arrayOf(android.text.InputFilter.LengthFilter(64))
        redirectInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        redirectInput.filters = arrayOf(android.text.InputFilter.LengthFilter(200))
        build()
    }

    private fun build() {
        content.removeAllViews()
        content.setPadding((22f * dm).toInt(), topInset + (16f * dm).toInt(), (22f * dm).toInt(), bottomInset + (20f * dm).toInt())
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
        col.addView(Ui.label(context, "Use your own free Spotify developer app", 15.5f, Color.WHITE))
        col.addView(Ui.label(context, "1. Open developer.spotify.com and create an app.\n2. Add this Redirect URI exactly: rustifymobile://callback\n3. Paste the Client ID below and continue in your browser.\n\nRustify uses PKCE and keeps your tokens encrypted on this phone. Spotify Premium is needed for playback control.", 12.5f, Color.WHITE, 0.72f).apply {
            maxLines = 10
            ellipsize = null
            setLineSpacing(2f * dm, 1f)
            setPadding(0, (6f * dm).toInt(), 0, (8f * dm).toInt())
        })
        col.addView(clientInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (46f * dm).toInt()))
        val lpRedir = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (46f * dm).toInt())
        lpRedir.topMargin = (8f * dm).toInt()
        col.addView(redirectInput, lpRedir)
        val open = GlassButton(context).apply {
            configure("spotify", "Continue in browser", 50f, true, Ui.GREEN, 21f)
            textSp = 15f
            contentDescription = "Open Spotify login in the browser"
            action = { startLogin() }
        }
        val lpOpen = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpOpen.topMargin = (10f * dm).toInt()
        col.addView(open, lpOpen)
        col.addView(statusView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(col)
        val lpCard = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpCard.topMargin = (14f * dm).toInt()
        content.addView(card, lpCard)

        val demoBtn = GlassButton(context).apply {
            configure(null, "Continue with demo preview", 46f, false, Ui.GREEN)
            textSp = 14f
            contentDescription = "Continue with the demo preview"
            action = {
                activity.enterDemo()
                activity.closeLogin()
            }
        }
        val lpDemo = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpDemo.topMargin = (10f * dm).toInt()
        content.addView(demoBtn, lpDemo)
    }

    fun setInsets(top: Int, bottom: Int) {
        topInset = top
        bottomInset = bottom
        content.setPadding((22f * dm).toInt(), topInset + (16f * dm).toInt(), (22f * dm).toInt(), bottomInset + (20f * dm).toInt())
    }

    fun prepare() {
        val store = activity.app.store
        if (clientInput.text.isNullOrEmpty()) clientInput.setText(store.clientId)
        redirectInput.setText(store.redirectUri.ifEmpty { "rustifymobile://callback" })
        statusView.text = ""
    }

    fun setStatus(message: String) {
        statusView.text = message
    }

    private fun startLogin() {
        val clientId = clientInput.text?.toString().orEmpty().trim()
        val redirect = redirectInput.text?.toString().orEmpty().trim()
        statusView.text = ""
        val res = Repo.createAuthUrl(clientId, redirect)
        if (!res.optBoolean("ok", false)) {
            statusView.text = res.optString("error", "Check the Client ID and Redirect URI.")
            return
        }
        val url = res.optString("url")
        statusView.text = "Waiting for your browser to finish sign in…"
        runCatching {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
        }.onFailure {
            statusView.text = "No browser is available to open the Spotify login page."
        }
    }
}
