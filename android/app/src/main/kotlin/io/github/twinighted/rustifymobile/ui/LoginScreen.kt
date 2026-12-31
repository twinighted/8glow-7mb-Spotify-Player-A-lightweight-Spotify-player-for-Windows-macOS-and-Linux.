package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.core.Repo
import org.json.JSONObject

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
