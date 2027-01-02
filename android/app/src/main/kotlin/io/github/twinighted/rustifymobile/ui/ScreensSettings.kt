package io.github.twinighted.rustifymobile.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.RustifyApp
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic
import io.github.twinighted.rustifymobile.core.Core
import io.github.twinighted.rustifymobile.core.DISCORD_DEFAULT_APP_ID
import io.github.twinighted.rustifymobile.core.DiscordCard
import io.github.twinighted.rustifymobile.core.DiscordConnection
import io.github.twinighted.rustifymobile.core.DiscordGatewayDiagnostics
import io.github.twinighted.rustifymobile.core.DiscordGatewayPresence
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.SettingsProfiles
import io.github.twinighted.rustifymobile.core.SpyLogger
import io.github.twinighted.rustifymobile.core.DiscordConnection.REDIRECT_URI
import org.json.JSONObject
import kotlin.math.roundToInt

class SettingsScreen(context: Context, activity: MainActivity) : Screen(context, activity) {
    private val listener: () -> Unit = { onSettingsChanged() }
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var crashText = ""
    private var watchdogText = ""
    private var logsRequested = false
    private var confirmClearHistory = false
    private var searchQuery = ""
    private var searchEmpty: TextView? = null
    private var draftDiscordTemplate: String? = null
    private var draftDiscordJoin: String? = null
    private var discordPreviewView: TextView? = null
    private var discordStatusView: TextView? = null
    private var discordDiagView: TextView? = null
    private var aboutDiagView: TextView? = null
    private var aboutCrashSummary = ""
    private var discordListenerBound = false
    private var spyExporting = false
    private var spyListHost: LinearLayout? = null
    private var spyTotalView: TextView? = null
    private val spyRefreshTick = object : Runnable {
        override fun run() {
            if (!isVisible || !isAttachedToWindow) return
            refreshSpyCard()
            mainHandler.postDelayed(this, 2500L)
        }
    }

    init {
        AppState.addListener(listener)
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(spyRefreshTick)
        AppState.removeListener(listener)
        if (discordListenerBound) {
            DiscordGatewayPresence.setStatusListener(null)
            DiscordGatewayPresence.setDiagnosticsListener(null)
            discordListenerBound = false
        }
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
        draftDiscordTemplate = null
        draftDiscordJoin = null
        // Cold start with Settings as the last tab must not start the Discord gateway.
        if (AppState.discordRuntimeOn && !discordListenerBound) {
            DiscordGatewayPresence.setStatusListener { text -> discordStatusView?.text = text }
            DiscordGatewayPresence.setDiagnosticsListener { d -> updateDiagnosticsViews(d) }
            discordListenerBound = true
        }
        render()
        mainHandler.removeCallbacks(spyRefreshTick)
        mainHandler.postDelayed(spyRefreshTick, 2500L)
    }

    override fun onHidden() {
        isVisible = false
        mainHandler.removeCallbacks(spyRefreshTick)
    }

    override fun refresh() = render()

    private fun updateDiagnosticsViews(d: DiscordGatewayDiagnostics.Diagnostics) {
        val text = d.text()
        discordDiagView?.text = text
        aboutDiagView?.text = if (aboutCrashSummary.isEmpty()) text else aboutCrashSummary + "\n\n" + text
    }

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
        discordPreviewView = null
        discordStatusView = null
        discordDiagView = null
        aboutDiagView = null
        content.addView(header("Settings", "Rustify Mobile ${RustifyApp.VERSION_NAME} · looks, motion, sound and storage", null, null, null))
        content.addView(spacer(4))
        content.addView(searchField())
        val emptyLabel = Ui.label(context, "No settings match your search.", 13f, Color.WHITE, 0.66f).apply {
            visibility = View.GONE
            val p = (8f * dm).toInt()
            setPadding(p, p, p, p)
        }
        searchEmpty = emptyLabel
        content.addView(emptyLabel)

        // ---- Settings profiles ----
        val profiles = card("SETTINGS PROFILES")
        val activeName = SettingsProfiles.activeName
        val activeCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val v = (6f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        val activeTitle = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        activeTitle.addView(Ui.label(context, "Active profile", 15.5f, Color.WHITE), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val activeLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        activeLp.leftMargin = (6f * dm).toInt()
        activeTitle.addView(impactBadge("Settings profile"), activeLp)
        activeCol.addView(activeTitle)
        activeCol.addView(Ui.label(context, "Current profile: $activeName. Every setting change goes into the active profile only.", 12.5f, Color.WHITE, 0.64f).apply {
            maxLines = 12
            ellipsize = null
            setLineSpacing(1f * dm, 1f)
        })
        profiles.addView(activeCol)
        for (name in SettingsProfiles.names()) {
            val isActive = name == activeName
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val v = (7f * dm).toInt()
                setPadding(0, v, 0, v)
            }
            val titleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(Ui.label(context, name, 14.5f, Color.WHITE).apply { maxLines = 2 }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (isActive) {
                val badge = TextView(context).apply {
                    text = "Active"
                    textSize = 9.5f * Ui.textScale
                    setTextColor(Color.WHITE)
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    maxLines = 1
                    setPadding((6f * dm).toInt(), (2f * dm).toInt(), (7f * dm).toInt(), (2f * dm).toInt())
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 20f * dm
                        setColor(accent)
                    }
                }
                val badgeLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                badgeLp.leftMargin = (6f * dm).toInt()
                titleRow.addView(badge, badgeLp)
            }
            val impactLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            impactLp.leftMargin = (6f * dm).toInt()
            titleRow.addView(impactBadge("Settings profile"), impactLp)
            row.addView(titleRow)
            row.addView(Ui.label(
                context,
                if (isActive) "Active profile. Changes go into this profile only." else "Keeps its own copy of every setting. Use applies this profile at once.",
                12f, Color.WHITE, 0.62f
            ).apply {
                maxLines = 10
                ellipsize = null
                setLineSpacing(1f * dm, 1f)
                setPadding(0, (1f * dm).toInt(), 0, (4f * dm).toInt())
            })
            val actions = ArrayList<GlassButton>()
            if (!isActive) {
                actions.add(chipButton("Use", false) {
                    AppState.switchProfile(name) { err -> if (err != null) activity.toast(err) }
                })
            }
            if (name != SettingsProfiles.DEFAULT) {
                actions.add(chipButton("Rename", false) {
                    showProfileNameDialog("Rename profile", name, "Rename") { next ->
                        val err = AppState.renameProfile(name, next)
                        if (err != null) {
                            activity.toast(err)
                            false
                        } else {
                            if (isVisible) render()
                            true
                        }
                    }
                })
                actions.add(chipButton("Delete", false) {
                    showProfileDeleteConfirm(name, isActive)
                })
            }
            if (actions.isNotEmpty()) row.addView(chipRow(actions))
            profiles.addView(row)
        }
        profiles.addView(labelRow(
            "Profile manager",
            "New profile copies the active settings under a new name and makes it active. Default cannot be renamed or deleted. Deleting the active profile switches back to Default. Profiles keep settings only and never touch downloads, logs or the Spotify login."
        ))
        profiles.addView(chipRow(arrayListOf(chipButton("New profile", false) {
            showProfileNameDialog("New profile", "Profile ${SettingsProfiles.names().size + 1}", "Create") { next ->
                AppState.createProfile(next) { err ->
                    if (err != null) activity.toast(err)
                    else activity.toast("Profile \"$next\" created")
                }
                true
            }
        })))
        addCard(profiles)

        // ---- Appearance ----
        val appearance = card("APPEARANCE")
        appearance.addView(switchRow(
            "AMOLED black when idle",
            "While nothing plays, the song colour fades to True Black to save battery on AMOLED screens.",
            s.amoledIdle
        ) { on -> AppState.update(JSONObject().put("amoled_idle", on)) })
        appearance.addView(switchRow(
            "Transparent glass",
            "Clear glass with a faint white sheen instead of tinted frost. Transparency still sets the sheen strength.",
            s.transparentGlass
        ) { on -> AppState.update(JSONObject().put("transparent_glass", on)) })
        appearance.addView(explainedSlider(
            title = "Glass & overlay transparency",
            subtitle = "Higher values add more glass pill and card fill, and stronger idle sheen, ripple, glow and song-colour wash overlay. Lower values are clearer.",
            fraction = (s.glassOpacity / 0.8f).coerceIn(0f, 1f),
            valueText = "${(s.glassOpacity * 100f).roundToInt()}%",
            contentDescription = "Glass and overlay transparency",
            valueFor = { "${((it * 0.8f) * 100f).roundToInt()}%" }
        ) { fraction ->
            AppState.update(JSONObject().put("glass_opacity", (fraction * 0.8f).coerceIn(0f, 0.8f).toDouble()))
        })
        appearance.addView(explainedSlider(
            title = "Outline opacity",
            subtitle = "Brightness of the thin glass rim on buttons, cards, chips, switches and sliders. Lower is subtler, higher is crisper.",
            fraction = s.outlineOpacity.coerceIn(0f, 1f),
            valueText = "${(s.outlineOpacity * 100f).roundToInt()}%",
            contentDescription = "Outline opacity",
            valueFor = { "${(it * 100f).roundToInt()}%" }
        ) { fraction ->
            AppState.update(JSONObject().put("outline_opacity", fraction.coerceIn(0f, 1f).toDouble()))
        })
        appearance.addView(switchRow(
            "Stronger light and outlines",
            "Makes the thin glass rims and soft glow around buttons, cards, chips, switches and sliders a little brighter and clearer. Off keeps the default clean glass look.",
            s.strongerOutlines
        ) { on -> AppState.update(JSONObject().put("stronger_outlines", on)) })
        appearance.addView(explainedSlider(
            title = "Backdrop dim",
            subtitle = "How dark the edge to edge cover backdrop and song colour wash sit behind text. 50% is the original look; lower is brighter, higher is darker.",
            fraction = s.backdropDim.coerceIn(0f, 1f),
            valueText = "${(s.backdropDim * 100f).roundToInt()}%",
            contentDescription = "Backdrop dim",
            valueFor = { "${(it * 100f).roundToInt()}%" }
        ) { fraction ->
            AppState.update(JSONObject().put("backdrop_dim", fraction.coerceIn(0f, 1f).toDouble()))
        })
        appearance.addView(labelRow(
            "Text size",
            "Size of Settings and list text. Small is compact, Large is easier to read; the glass layout stays the same."
        ))
        val sizeRow = ArrayList<GlassButton>()
        for ((key, label) in listOf("small" to "Small", "normal" to "Normal", "large" to "Large")) {
            sizeRow.add(chipButton(label, s.textSize == key) {
                AppState.update(JSONObject().put("text_size", key))
            })
        }
        appearance.addView(chipRow(sizeRow))
        appearance.addView(labelRow(
            "Song colours",
            "Song colour follows the playing song's artwork (dominant colour, second accent and a dark smoky base). Custom colour uses one fixed colour for every song."
        ))
        val modeRow = ArrayList<GlassButton>()
        modeRow.add(chipButton("Song colour", s.pulseMode == "song") {
            AppState.update(JSONObject().put("pulse_mode", "song"))
        })
        modeRow.add(chipButton("Custom colour", s.pulseMode == "custom") {
            AppState.update(JSONObject().put("pulse_mode", "custom"))
        })
        appearance.addView(chipRow(modeRow))
        if (s.pulseMode == "custom") {
            appearance.addView(labelRow(
                "Custom colour",
                "Pick a preset colour or choose any colour. The chosen colour is used for accents, glass glow and the beat pulse."
            ))
            val presets = listOf("#FF5FA2", "#7C5CFF", "#38BDF8", "#F97316", "#FACC15", "#34D399", "#FFFFFF")
            val colours = ArrayList<GlassButton>()
            for (hex in presets) {
                val parsed = runCatching { Color.parseColor(hex) }.getOrDefault(Ui.WHITE)
                val selected = s.customColor.equals(hex, ignoreCase = true)
                val b = GlassButton(context).apply {
                    configure(null, hex, 38f, selected, parsed)
                    textSp = 11.5f
                    active = selected
                    contentDescription = "Custom colour $hex"
                    action = { AppState.update(JSONObject().put("pulse_mode", "custom").put("custom_color", hex)) }
                }
                colours.add(b)
            }
            val pickerBtn = GlassButton(context).apply {
                configure(null, "Custom…", 38f, false, accent, 15f)
                textSp = 12.5f
                contentDescription = "Open custom colour picker"
                action = { openColorPicker() }
            }
            colours.add(pickerBtn)
            appearance.addView(chipRow(colours))
        }
        appearance.addView(switchRow(
            "Home visualizer",
            "Shows a small animated equalizer on the right of the Home header. It follows the playing song's bass, mids and treble and rests flat when nothing plays.",
            s.homeVisualizer
        ) { on -> AppState.update(JSONObject().put("home_visualizer", on)) })
        if (s.homeVisualizer) {
            appearance.addView(labelRow(
                "Home visualizer colour",
                "Song colour follows the playing cover art. Custom colour uses one fixed colour for the Home visualizer bars."
            ))
            val vizRow = ArrayList<GlassButton>()
            vizRow.add(chipButton("Song colour", s.homeVisualizerMode != "custom") {
                AppState.update(JSONObject().put("home_visualizer_mode", "song"))
            })
            vizRow.add(chipButton("Custom colour", s.homeVisualizerMode == "custom") {
                AppState.update(JSONObject().put("home_visualizer_mode", "custom"))
            })
            appearance.addView(chipRow(vizRow))
            if (s.homeVisualizerMode == "custom") {
                val vizPresets = listOf("#1ED760", "#38BDF8", "#FF5FA2", "#7C5CFF", "#F97316", "#FACC15", "#FFFFFF")
                val vizColors = ArrayList<GlassButton>()
                for (hex in vizPresets) {
                    val parsed = runCatching { Color.parseColor(hex) }.getOrDefault(Ui.WHITE)
                    val selected = s.homeVisualizerColor.equals(hex, ignoreCase = true)
                    vizColors.add(GlassButton(context).apply {
                        configure(null, hex, 38f, selected, parsed)
                        textSp = 11.5f
                        active = selected
                        contentDescription = "Home visualizer colour $hex"
                        action = { AppState.update(JSONObject().put("home_visualizer_mode", "custom").put("home_visualizer_color", hex)) }
                    })
                }
                vizColors.add(GlassButton(context).apply {
                    configure(null, "Custom…", 38f, false, accent, 15f)
                    textSp = 12.5f
                    contentDescription = "Open Home visualizer colour picker"
                    action = { openColorPicker("home") }
                })
                appearance.addView(chipRow(vizColors))
            }
        }
        addCard(appearance)

        // ---- App & startup ----
        val startup = card("APP & STARTUP")
        startup.addView(labelRow(
            "App icon",
            "Default keeps the current Spotify circle icon. Glass uses the existing built-in vector glass Spotify logo. Both use the same package and keep all app data; the launcher may take a moment to show the new icon."
        ))
        val iconRow = ArrayList<GlassButton>()
        iconRow.add(chipButton("Default", s.launcherIcon != "glass") {
            AppState.update(JSONObject().put("launcher_icon", "default"))
        })
        iconRow.add(chipButton("Glass", s.launcherIcon == "glass") {
            AppState.update(JSONObject().put("launcher_icon", "glass"))
        })
        startup.addView(chipRow(iconRow))
        startup.addView(labelRow(
            "Start page",
            "Choose which screen opens first when the app starts."
        ))
        val startRow = ArrayList<GlassButton>()
        for ((key, label) in listOf("home" to "Home", "search" to "Search", "library" to "Library", "settings" to "Settings")) {
            startRow.add(chipButton(label, s.startPage == key) {
                AppState.update(JSONObject().put("start_page", key))
            })
        }
        startup.addView(wrapChipRow(startRow))
        startup.addView(switchRow(
            "Quick startup",
            "Off by default. Skips the splash screen and the engine warm-up so the app opens faster. Warning: the intro is skipped and the first song may take a moment longer to start.",
            s.quickStartup
        ) { on -> AppState.update(JSONObject().put("quick_startup", on)) })
        addCard(startup)

        // ---- Animations ----
        val anim = card("ANIMATIONS")
        anim.addView(switchRow(
            "Animations",
            "Master switch for button motion, screen transitions, pulses and idle glass motion. Off stops all frame animations, sheen, ripple and glow breathing.",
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
            "Pulse glass outlines and glow in the song colour on the beat, following the real playback position up to 600 BPM. When nothing plays, outlines stay solid white and still. It stops when paused, hidden or screen off.",
            s.bpmPulse
        ) { on -> AppState.update(JSONObject().put("bpm_pulse", on)) })
        anim.addView(switchRow(
            "Soft linear pulse",
            "On by default. The pulse rises and falls in a straight line with no bounce, spring or extra overshoot. Off brings back the older curved pulse style with the same beat timing and haptics.",
            s.pulseLinear
        ) { on -> AppState.update(JSONObject().put("pulse_linear", on)) })
        anim.addView(switchRow(
            "Accurate pulses",
            "On by default. The app scans each song once on first play and saves a small timing map with its beats, strong kicks, bass hits, drops and quiet parts. The pulse follows that map and the beat clock, with the live bass, mid and treble levels on top. Off uses the simpler live equaliser path with the first stable tempo.",
            s.accuratePulses
        ) { on -> AppState.update(JSONObject().put("accurate_pulses", on)) })
        anim.addView(switchRow(
            "Beat filler",
            "Off by default. Adds lighter extra beats to haptics and fills the gaps between real beats with softer pulses and map kicks. Normal haptic ticks stay the same.",
            s.beatFiller
        ) { on -> AppState.update(JSONObject().put("beat_filler", on)) })
        anim.addView(switchRow(
            "Lyrics pulse",
            "The current lyric line pulses gently on the beat in the playing song's colour. Stops when lyrics are hidden or animation is off.",
            s.pulseLyrics
        ) { on -> AppState.update(JSONObject().put("pulse_lyrics", on)) })
        anim.addView(switchRow(
            "All-text pulse",
            "Song titles, artist names and labels pulse softly on the beat. Off by default to keep text steady and save redraws.",
            s.pulseAllText
        ) { on -> AppState.update(JSONObject().put("pulse_all_text", on)) })
        anim.addView(switchRow(
            "Thumbnail outline pulse",
            "The rim and glow around song thumbnails pulse on the beat along with the glass controls.",
            s.pulseThumbnail
        ) { on -> AppState.update(JSONObject().put("pulse_thumbnail", on)) })
        val hapticOk = BeatHaptic.available()
        anim.addView(switchRow(
            "Haptic pulse",
            if (hapticOk) "On by default and strong. One synced tick every other beat through the phone's vibrator, following the real song tempo up to 600 BPM. Skipping every other beat keeps the tick clear and never a buzz. Runs even when visual pulses are off, and stops when paused, hidden, screen off or the toggle is off."
            else "This phone reports no usable vibrator, so the beat tick cannot run here.",
            s.pulseHaptic && hapticOk,
            enabled = hapticOk
        ) { on -> AppState.update(JSONObject().put("pulse_haptic", on)) })
        anim.addView(explainedSlider(
            title = "Haptic strength",
            subtitle = "Sets how strong each beat tick feels, from a light tap to a firm pulse. Strong is the default; the phone's vibrator motor decides the real maximum.",
            fraction = s.hapticStrength.coerceIn(0f, 1f),
            valueText = when {
                s.hapticStrength < 0.25f -> "Light"
                s.hapticStrength < 0.55f -> "Medium"
                s.hapticStrength < 0.85f -> "Strong"
                else -> "Strongest"
            },
            contentDescription = "Haptic pulse strength",
            valueFor = { f ->
                when {
                    f < 0.25f -> "Light"
                    f < 0.55f -> "Medium"
                    f < 0.85f -> "Strong"
                    else -> "Strongest"
                }
            }
        ) { fraction ->
            AppState.update(JSONObject().put("haptic_strength", fraction.coerceIn(0f, 1f).toDouble()))
        })
        anim.addView(switchRow(
            "Haptics everywhere",
            "Adds a short haptic tap to buttons, switches, chips, dock tabs and player controls in addition to the beat pulse. It is off when the screen is off. Off by default to save battery.",
            s.hapticEverywhere
        ) { on -> AppState.update(JSONObject().put("haptic_everywhere", on)) })
        anim.addView(speedSliderRow(s.animSpeed))
        anim.addView(labelRow(
            "Reset animation speed",
            "Sets the animation speed back to 1x. It does not change the beat pulse, which always follows the real song tempo."
        ))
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
            "Resume where you left off",
            "Restores the last playing song, its queue and the playback position, paused, when the app opens again. Off by default.",
            s.resumeLast
        ) { on -> AppState.update(JSONObject().put("resume_last", on)) })
        playback.addView(switchRow(
            "Double tap to seek",
            "Off by default. Double tap the left or right side of the full player cover to jump back or forward the chosen number of seconds. A small label shows how far you jumped.",
            s.doubleTapSeek
        ) { on -> AppState.update(JSONObject().put("double_tap_seek", on)) })
        if (s.doubleTapSeek) {
            playback.addView(labelRow(
                "Double tap seconds",
                "How far a double tap on the cover jumps back or forward."
            ))
            val secRow = ArrayList<GlassButton>()
            for (sec in listOf(5, 10, 15, 30)) {
                secRow.add(chipButton("$sec s", s.doubleTapSeekSeconds == sec) {
                    AppState.update(JSONObject().put("double_tap_seek_seconds", sec))
                })
            }
            playback.addView(chipRow(secRow))
        }
        playback.addView(switchRow(
            "Pause when headphones unplug",
            "Stops the music when headphones or earbuds disconnect, and resumes when wired headphones plug back in. Bluetooth reconnection does not auto-resume because it would need Bluetooth permission. On by default.",
            s.pauseOnUnplug
        ) { on -> AppState.update(JSONObject().put("pause_on_unplug", on)) })
        playback.addView(switchRow(
            "Double tap mini pill to skip",
            "Off by default so it never clashes with swipe gestures. When on, double tap the mini player pill to skip to the next song. A single tap still opens the full player and never restarts the song.",
            s.doubleTapMiniSkip
        ) { on -> AppState.update(JSONObject().put("double_tap_mini_skip", on)) })
        playback.addView(switchRow(
            "Centre lyrics",
            "Places the current lyric line in the middle of the lyrics panel. All other lyrics behaviour and styling stay the same.",
            s.lyricsCentered
        ) { on -> AppState.update(JSONObject().put("lyrics_centered", on)) })
        playback.addView(switchRow(
            "Translated lyrics",
            "Show English under each original lyric line. No Premium needed; original only when none exists.",
            s.translateLyrics
        ) { on ->
            AppState.update(JSONObject().put("translate_lyrics", on))
            activity.app.controller.reloadLyrics(on, force = on)
        })
        playback.addView(switchRow(
            "Volume normalise",
            "Matches quiet songs to Spotify track loudness so volume stays even. Off by default; uses each track's stored loudness, no extra network calls.",
            s.volumeNormalise
        ) { on ->
            AppState.update(JSONObject().put("volume_normalise", on)) { ok ->
                if (ok) Repo.playerSetNormalize(on)
            }
        })
        playback.addView(switchRow(
            "Offline mode",
            "Show only songs downloaded on this phone. Other songs and playlists are hidden until you turn it off.",
            s.offlineMode
        ) { on ->
            AppState.update(JSONObject().put("offline_mode", on)) { ok ->
                if (ok) activity.onOfflineModeChanged()
            }
        })
        addCard(playback)

        // ---- Glass VFX ----
        val vfx = card("GLASS VFX")
        vfx.addView(labelRow(
            "Glass VFX mode",
            "Off keeps only the basic glass look. Normal adds vivid glow, soft bloom, richer colour and deeper particles. Insane pushes glow and bloom to the maximum; it looks the strongest and uses the most GPU and battery."
        ))
        val vfxRow = ArrayList<GlassButton>()
        vfxRow.add(chipButton("Off", s.glassVfxMode == "off") { AppState.update(JSONObject().put("glass_vfx_mode", "off")) })
        vfxRow.add(chipButton("Normal", s.glassVfxMode == "normal") { AppState.update(JSONObject().put("glass_vfx_mode", "normal")) })
        vfxRow.add(chipButton("Insane", s.glassVfxMode == "insane") { AppState.update(JSONObject().put("glass_vfx_mode", "insane")) })
        vfx.addView(chipRow(vfxRow))
        vfx.addView(switchRow(
            "Animated Insane background",
            if (s.glassVfxMode == "insane") "Blends the playing song's thumbnail into an animated background that drifts across the screen. Only runs in Insane mode."
            else "Grayed out until Glass VFX mode is set to Insane. Insane mode adds animated backgrounds that blend the thumbnail and drift across it.",
            s.insaneBackground,
            enabled = s.glassVfxMode == "insane"
        ) { on -> AppState.update(JSONObject().put("insane_background", on)) })
        vfx.addView(switchRow(
            "Bass-driven art rim and glow",
            "The playing cover gets a bright song-colour rim and glow that swells on the bass and beat. Stronger in Insane mode.",
            s.vfxBassRim
        ) { on -> AppState.update(JSONObject().put("vfx_bass_rim", on)) })
        vfx.addView(switchRow(
            "Beat glow on the dock tab",
            "The selected bottom tab gets a soft song-colour glow in time with the beat. Icons stay still. Off keeps the dock glow steady.",
            s.vfxDockBounce
        ) { on -> AppState.update(JSONObject().put("vfx_dock_bounce", on)) })
        vfx.addView(switchRow(
            "Dock glow",
            "Off by default. A soft band of light moves slowly around the bottom dock, the mini player and the dock icon outlines, using colours from the song's cover art. Colours blend when the track changes. It pauses when the app is hidden, in the background or the screen is off, and does not run when no song plays. It costs some frames on low-end phones. Battery saver halves the speed automatically.",
            s.dockGlow
        ) { on -> AppState.update(JSONObject().put("dock_glow", on)) })
        vfx.addView(explainedSlider(
            title = "Dock glow speed",
            subtitle = "Sets how fast the light travels around the dock, mini player and dock icon outlines. Low is slow and calm; high moves faster and costs more frames on low-end phones. Battery saver halves the speed automatically.",
            fraction = s.dockGlowSpeed.coerceIn(0f, 1f),
            valueText = "${(s.dockGlowSpeed.coerceIn(0f, 1f) * 100f).roundToInt()}",
            contentDescription = "Dock glow speed",
            valueFor = { f -> (f.coerceIn(0f, 1f) * 100f).roundToInt().toString() }
        ) { fraction ->
            AppState.update(JSONObject().put("dock_glow_speed", fraction.coerceIn(0f, 1f).toDouble()))
        })
        vfx.addView(explainedSlider(
            title = "Dock glow opacity",
            subtitle = "Sets how bright the moving glow looks. Low stays faint; high makes the light stronger on the dock, mini player and dock icon outlines.",
            fraction = s.dockGlowOpacity.coerceIn(0f, 1f),
            valueText = "${(s.dockGlowOpacity.coerceIn(0f, 1f) * 100f).roundToInt()}",
            contentDescription = "Dock glow opacity",
            valueFor = { f -> (f.coerceIn(0f, 1f) * 100f).roundToInt().toString() }
        ) { fraction ->
            AppState.update(JSONObject().put("dock_glow_opacity", fraction.coerceIn(0f, 1f).toDouble()))
        })
        vfx.addView(switchRow(
            "Soft play/pause fade",
            "The play and pause symbol fades and scales softly when playback changes, instead of switching hard.",
            s.vfxPlayFade
        ) { on -> AppState.update(JSONObject().put("vfx_play_fade", on)) })
        vfx.addView(switchRow(
            "Cover-colour drift",
            "Song colours slowly drift and blend across the player backdrop, like a slow moving light behind the cover.",
            s.vfxColorDrift
        ) { on -> AppState.update(JSONObject().put("vfx_color_drift", on)) })
        addCard(vfx)

        // ---- Player style ----
        val playerStyle = card("PLAYER")
        playerStyle.addView(switchRow(
            "BitChord player style",
            "Off by default. Full-bleed cover art fills the whole screen edge to edge, with a blurred song-colour backdrop and an optional blur band across the bottom. Song and artist sit over the art with a star and more dots, a thin progress bar, transport and volume controls, and a bottom row with lyrics, device and queue. An optional glass circle sits behind transport. Rustify keeps its own icons, tab bar and glass styling.",
            s.bitchordPlayer
        ) { on -> AppState.update(JSONObject().put("bitchord_player", on)) })
        playerStyle.addView(switchRow(
            "Blur across the bottom",
            "Adds a soft blurred strip across the lower part of the BitChord player so the controls stay easy to read over the art. Uses a little extra GPU time while the player is open.",
            s.bitchordBottomBlur
        ) { on -> AppState.update(JSONObject().put("bitchord_bottom_blur", on)) })
        playerStyle.addView(switchRow(
            "Glass circle behind transport controls",
            "Adds an optional soft glass circle behind the BitChord-style previous, play and next buttons. Off keeps the plain white icons only.",
            s.bitchordGlassCircle
        ) { on -> AppState.update(JSONObject().put("bitchord_glass_circle", on)) })
        addCard(playerStyle)

        // ---- Listening history ----
        val history = card("LISTENING HISTORY")
        history.addView(labelRow(
            "Clear listening history",
            "Clears recently played and recent searches on this phone. Spotify's own account history is not deleted. Downloads and Wrapped stats stay untouched."
        ))
        if (!confirmClearHistory) {
            val clearBtn = GlassButton(context).apply {
                configure("trash", "Clear listening history", 40f, false, accent, 16f)
                textSp = 13f
                contentDescription = "Clear listening history"
                action = {
                    confirmClearHistory = true
                    render()
                }
            }
            val clearRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            clearRow.addView(clearBtn)
            history.addView(clearRow)
        } else {
            history.addView(labelRow(
                "Clear listening history now?",
                "Recently played and recent searches will be hidden or removed on this phone. Spotify's account history, downloads and Wrapped stay untouched. This cannot be undone."
            ))
            val confirmRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val cancel = GlassButton(context).apply {
                configure(null, "Cancel", 38f, false, accent, 15f)
                textSp = 12.5f
                contentDescription = "Cancel clearing listening history"
                action = {
                    confirmClearHistory = false
                    render()
                }
            }
            confirmRow.addView(cancel)
            val confirm = GlassButton(context).apply {
                configure("trash", "Clear history", 38f, true, accent, 15f)
                textSp = 12.5f
                contentDescription = "Confirm clearing listening history"
                action = {
                    confirmClearHistory = false
                    activity.clearListeningHistory()
                    render()
                }
            }
            val lpConfirm = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpConfirm.leftMargin = (6f * dm).toInt()
            confirmRow.addView(confirm, lpConfirm)
            val lpRow = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpRow.topMargin = (4f * dm).toInt()
            history.addView(confirmRow, lpRow)
        }
        addCard(history)

        // ---- Bottom bar ----
        val bar = card("BOTTOM BAR")
        bar.addView(switchRow(
            "Show Home tab",
            "Keep Home in the bottom bar. Settings always stays; at least one of Home, Search or Library must stay too.",
            s.tabHome
        ) { on -> setTabVisible("tab_home", on, s) })
        bar.addView(switchRow(
            "Show Search tab",
            "Keep Search in the bottom bar. Turn it off to make room for fewer, wider tabs.",
            s.tabSearch
        ) { on -> setTabVisible("tab_search", on, s) })
        bar.addView(switchRow(
            "Show Library tab",
            "Keep Library in the bottom bar. If the open tab becomes hidden, Rustify moves you to Library or Settings.",
            s.tabLibrary
        ) { on -> setTabVisible("tab_library", on, s) })
        bar.addView(switchRow(
            "Hide tab labels",
            "Show only the tab icons and hide the words under them for a cleaner bar. The bubble and selected tab still work.",
            s.hideTabLabels
        ) { on -> AppState.update(JSONObject().put("hide_tab_labels", on)) })
        bar.addView(labelRow(
            "Tab glass circle",
            "The glass circle behind the selected tab in the bottom bar. Transparent keeps the circle see-through instead of hiding it, and it glides smoothly when dragged."
        ))
        val bubbleRow = ArrayList<GlassButton>()
        bubbleRow.add(chipButton("Glass", !s.tabBubbleTransparent) {
            AppState.update(JSONObject().put("tab_bubble_transparent", false))
        })
        bubbleRow.add(chipButton("Transparent", s.tabBubbleTransparent) {
            AppState.update(JSONObject().put("tab_bubble_transparent", true))
        })
        bar.addView(chipRow(bubbleRow))
        bar.addView(switchRow(
            "Blur strip behind tab bar",
            "Off by default. Master on/off switch for the blur on only the bottom strip behind the glass tab bar. It adds GPU work while the page behind it changes, so it uses more battery.",
            s.tabStripBlur
        ) { on -> AppState.update(JSONObject().put("tab_strip_blur", on)) })
        bar.addView(explainedSlider(
            title = "Tab bar blur strength",
            subtitle = "How strong the strip blur is behind the glass tab bar, from 0 to 100 percent. Low keeps the strip soft and light; high spreads the blur wider and adds a little GPU work. The switch above turns strip blur on or off. The blur radius has a hard cap so it stays light on high strength.",
            fraction = s.tabBlurStrength.coerceIn(0f, 1f),
            valueText = "${(s.tabBlurStrength * 100f).roundToInt()}%",
            contentDescription = "Tab bar blur strength",
            valueFor = { "${(it * 100f).roundToInt()}%" }
        ) { fraction ->
            AppState.update(JSONObject().put("tab_blur_strength", fraction.coerceIn(0f, 1f).toDouble()))
        })
        addCard(bar)

        // ---- Weather & effects ----
        val weather = card("WEATHER & EFFECTS")
        weather.addView(switchRow(
            "Shader effects",
            "Master switch for falling weather effects. Warning: this will increase GPU load and decrease battery life.",
            s.weatherShader
        ) { on -> AppState.update(JSONObject().put("weather_shader", on)) })
        weather.addView(labelRow(
            "Weather effects",
            "Pick one or more effects to run together (for example Sakura and Rain). Several can be on at once and the extra layers below can also be on together; each extra effect adds GPU load. Off by default; effects pause when a sheet is open or the keyboard is up and stop completely when the app is paused, hidden or the screen is off."
        ))
        val typeRow = ArrayList<GlassButton>()
        val selectedTypes = AppState.parseWeatherTypes(s.weatherType).split(',').filter { it.isNotBlank() && it != "off" }.toMutableList()
        for ((key, label) in listOf(
            "off" to "Off",
            "sakura" to "Sakura",
            "rain" to "Rain",
            "stars" to "Stars",
            "wind" to "Wind",
            "snow" to "Snow",
            "fireflies" to "Fireflies",
            "bubbles" to "Bubbles"
        )) {
            val active = if (key == "off") selectedTypes.isEmpty() else key in selectedTypes
            typeRow.add(chipButton(label, active) {
                val next = if (key == "off") {
                    "off"
                } else {
                    if (key in selectedTypes) selectedTypes.remove(key) else selectedTypes.add(key)
                    if (selectedTypes.isEmpty()) "off" else selectedTypes.joinToString(",")
                }
                // Update the shared local selection right away so a second fast tap
                // builds on this tap instead of overwriting it with stale state.
                selectedTypes.clear()
                if (next != "off") selectedTypes.addAll(next.split(','))
                AppState.update(JSONObject().put("weather_type", next))
            })
        }
        weather.addView(wrapChipRow(typeRow))
        weather.addView(labelRow(
            "Rain design",
            "Classic is the first rain design. Sticky drops is the second design: rain drops stick to glass buttons and move with them during animations."
        ))
        val rainRow = ArrayList<GlassButton>()
        rainRow.add(chipButton("Classic", s.rainStyle != "sticky") {
            AppState.update(JSONObject().put("rain_style", "classic"))
        })
        rainRow.add(chipButton("Sticky drops", s.rainStyle == "sticky") {
            AppState.update(JSONObject().put("rain_style", "sticky"))
        })
        weather.addView(chipRow(rainRow))
        weather.addView(labelRow(
            "Effect switches over the player",
            "Each effect drawn over the player has its own switch. Turn one off to keep that layer hidden while the others stay on."
        ))
        weather.addView(switchRow(
            "Rain overlay",
            "Falling rain streaks and resting drops over the player and screens.",
            s.fxRain
        ) { on -> AppState.update(JSONObject().put("fx_rain", on)) })
        weather.addView(switchRow(
            "Moon overlay",
            "The soft crescent moon in the corner at night.",
            s.fxMoon
        ) { on -> AppState.update(JSONObject().put("fx_moon", on)) })
        weather.addView(switchRow(
            "Sun overlay",
            "The soft sun glow in the corner during the day.",
            s.fxSun
        ) { on -> AppState.update(JSONObject().put("fx_sun", on)) })
        weather.addView(switchRow(
            "Bubbles overlay",
            "Floating glass bubbles that drift upward and catch the song colour.",
            s.fxBubbles
        ) { on -> AppState.update(JSONObject().put("fx_bubbles", on)) })
        weather.addView(switchRow(
            "Snow overlay",
            "Falling snowflakes with soft depth and gentle sway.",
            s.fxSnow
        ) { on -> AppState.update(JSONObject().put("fx_snow", on)) })
        weather.addView(switchRow(
            "Lightning overlay",
            "Rare soft lightning flash over the player, independent of the other effects.",
            s.fxLightning
        ) { on -> AppState.update(JSONObject().put("fx_lightning", on)) })
        weather.addView(switchRow(
            "Fog overlay",
            "Light drifting fog along the bottom of the screen.",
            s.fxFog
        ) { on -> AppState.update(JSONObject().put("fx_fog", on)) })
        weather.addView(switchRow(
            "Wet glass overlay",
            "Wet reflections and drop glints on the glass, independent of the other effects.",
            s.fxWetGlass
        ) { on -> AppState.update(JSONObject().put("fx_wet_glass", on)) })
        weather.addView(switchRow(
            "Sakura tree",
            "Draw a hand-drawn swaying sakura tree that drops extra petals in the sakura effect. Adds a little GPU load.",
            s.weatherSakuraTree
        ) { on -> AppState.update(JSONObject().put("weather_sakura_tree", on)) })
        weather.addView(switchRow(
            "Rest on glass buttons",
            "Petals, snow, leaves and drops settle briefly on glass buttons and the tab bar, then fade or slide away. It is visual only and never blocks taps.",
            s.weatherPile
        ) { on -> AppState.update(JSONObject().put("weather_pile", on)) })
        weather.addView(switchRow(
            "Petals use song colour",
            "Sakura petals pick up the playing song's cover-art colour. Off keeps them natural pink.",
            s.weatherSongPetals
        ) { on -> AppState.update(JSONObject().put("weather_song_petals", on)) })
        weather.addView(labelRow(
            "Fall direction",
            "Top falls down from the top edge; Side blows in from the side."
        ))
        val dirRow = ArrayList<GlassButton>()
        for ((key, label) in listOf("top" to "Top", "side" to "Side")) {
            dirRow.add(chipButton(label, s.weatherDirection == key) {
                AppState.update(JSONObject().put("weather_direction", key))
            })
        }
        weather.addView(chipRow(dirRow))
        weather.addView(explainedSlider(
            title = "Weather speed",
            subtitle = "How fast particles fall or drift. 0.25× is very slow, 2× is fast.",
            fraction = ((s.weatherSpeed - 0.25f) / 1.75f).coerceIn(0f, 1f),
            valueText = String.format("%.2f×", s.weatherSpeed),
            contentDescription = "Weather speed",
            valueFor = { String.format("%.2f×", 0.25f + it * 1.75f) }
        ) { fraction ->
            val v = (0.25f + fraction * 1.75f).coerceIn(0.25f, 2f)
            val rounded = (Math.round(v * 20f) / 20f).coerceIn(0.25f, 2f)
            AppState.update(JSONObject().put("weather_speed", rounded.toDouble()))
        })
        weather.addView(explainedSlider(
            title = "Weather transparency",
            subtitle = "Lower values make particles fainter; higher values make them more visible. Costs the same GPU time at any opacity.",
            fraction = ((s.weatherOpacity - 0.2f) / 0.8f).coerceIn(0f, 1f),
            valueText = "${(s.weatherOpacity * 100f).roundToInt()}%",
            contentDescription = "Weather transparency",
            valueFor = { "${((0.2f + it * 0.8f) * 100f).roundToInt()}%" }
        ) { fraction ->
            val v = (0.2f + fraction * 0.8f).coerceIn(0.2f, 1f)
            AppState.update(JSONObject().put("weather_opacity", (Math.round(v * 100f) / 100f).toDouble()))
        })
        weather.addView(explainedSlider(
            title = "Weather intensity",
            subtitle = "How many particles are drawn. Higher density looks fuller but uses more GPU; 20% is light, 100% is dense.",
            fraction = ((s.weatherIntensity - 0.2f) / 0.8f).coerceIn(0f, 1f),
            valueText = "${(s.weatherIntensity * 100f).roundToInt()}%",
            contentDescription = "Weather intensity",
            valueFor = { "${((0.2f + it * 0.8f) * 100f).roundToInt()}%" }
        ) { fraction ->
            val v = (0.2f + fraction * 0.8f).coerceIn(0.2f, 1f)
            AppState.update(JSONObject().put("weather_intensity", (Math.round(v * 100f) / 100f).toDouble()))
        })
        addCard(weather)

        // ---- Discord connection ----
        val discord = card("DISCORD CONNECTION")
        val firstSnap = DiscordConnection.snapshot()
        if (firstSnap.expired && !firstSnap.busy && !firstSnap.refreshing) DiscordConnection.refreshIfNeeded()
        val discordSnap = DiscordConnection.snapshot()
        // Only read the Rich Presence state after the user has activated it; cold start
        // (including when Settings is the restored tab) keeps the gateway object untouched.
        DiscordGatewayPresence.refreshTokenDiagnostics()
        val prRuntime: Boolean
        val prReady: Boolean
        val prFailed: Boolean
        val prStatus: String
        if (AppState.discordRuntimeOn) {
            val snap = DiscordGatewayPresence.snapshot()
            prRuntime = snap.runtimeOn
            prReady = snap.transportReady
            prFailed = snap.initFailed
            prStatus = snap.status
            DiscordGatewayPresence.setSignInState(discordSnap.signedIn)
            if (!discordListenerBound) {
                DiscordGatewayPresence.setStatusListener { text -> discordStatusView?.text = text }
                DiscordGatewayPresence.setDiagnosticsListener { d -> updateDiagnosticsViews(d) }
                discordListenerBound = true
            }
        } else {
            prRuntime = false
            prReady = false
            prFailed = AppState.discordInitFailed
            val lastError = DiscordGatewayDiagnostics.snapshot().lastError
            prStatus = when {
                prFailed -> lastError.takeIf { it.isNotBlank() && it != "None." } ?: DiscordGatewayPresence.STATUS_FAILED
                else -> DiscordGatewayPresence.STATUS_OFF
            }
        }
        discord.addView(labelRow(
            "Discord connection",
            "Rich Presence uses Discord's gateway WebSocket from the main process with the Discord OAuth token saved on this phone. It connects to Discord's gateway, identifies with the saved token, sends heartbeats and Presence updates, and reconnects with backoff if the socket drops. Sign in with Discord uses the OAuth2 authorization code flow with PKCE (public client, no client secret) and scopes openid sdk.social_layer_presence, Discord's minimum set for Rich Presence. The gateway sends the token as a Bearer token. Register the redirect URI $REDIRECT_URI exactly under OAuth2 → Redirects in the Discord Developer Portal for your Application ID, turn on Public Client, then tap Sign in. A small no-UI callback Activity receives the browser redirect and returns to the app. The token refreshes automatically and stays in this app's private storage on this phone. It goes only to discord.com and Discord's gateway and is never logged."
        ))
        discord.addView(titleWithBadge("Discord Application ID", 14.5f).apply {
            setPadding(0, (4f * dm).toInt(), 0, (6f * dm).toInt())
        })
        val appIdInput = Ui.glassInput(context, "17–20 digits").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(20))
            setText(s.discordAppId)
            contentDescription = "Discord Application ID"
        }
        discord.addView(appIdInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (48f * dm).toInt()))
        discord.addView(fieldNote("Paste your Discord app's Application ID (17 to 20 digits) from the Discord Developer Portal. The default $DISCORD_DEFAULT_APP_ID is the public Rustify app id; it is not a secret. In the portal open OAuth2: turn on Public Client and add Redirect URI $REDIRECT_URI exactly. Then paste that app id and sign in. If Diagnostics shows an old token, tap Sign out first."))

        val discordBtns = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val saveDiscord = GlassButton(context).apply {
            configure("check", "Save", 42f, true, accent, 16f)
            textSp = 13f
            contentDescription = "Save Discord connection values"
            action = {
                val appId = readDiscordAppId(appIdInput)
                if (appId != null) {
                    val oldAppId = AppState.settings.discordAppId
                    AppState.update(JSONObject().put("discord_app_id", appId)) { ok ->
                        if (ok) {
                            if (appId != oldAppId && DiscordConnection.snapshot().hasToken) {
                                if (AppState.discordRuntimeOn) {
                                    DiscordGatewayPresence.clear()
                                    AppState.discordRuntimeOn = false
                                    AppState.discordInitFailed = false
                                    AppState.update(JSONObject().put("discord_presence", false))
                                }
                                DiscordConnection.signOut()
                                activity.toast("Discord Application ID saved; sign in with Discord again")
                            } else {
                                activity.toast("Discord Application ID saved on this phone")
                            }
                        }
                    }
                }
            }
        }
        discordBtns.addView(saveDiscord, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val signBtn = GlassButton(context).apply {
            val label = when {
                discordSnap.busy -> "Cancel"
                discordSnap.hasToken -> "Sign out"
                else -> "Sign in"
            }
            configure(null, label, 42f, false, accent, 16f)
            textSp = 13f
            contentDescription = if (discordSnap.hasToken) "Sign out of Discord and remove token" else "Sign in with Discord"
            action = {
                val snapNow = DiscordConnection.snapshot()
                when {
                    snapNow.busy -> {
                        DiscordConnection.cancelSignIn()
                        activity.toast("Discord sign in cancelled")
                    }
                    snapNow.hasToken -> {
                        if (AppState.discordRuntimeOn) {
                            DiscordGatewayPresence.clear()
                            AppState.discordRuntimeOn = false
                            AppState.discordInitFailed = false
                            AppState.update(JSONObject().put("discord_presence", false))
                        }
                        val removed = DiscordConnection.signOut()
                        activity.toast(if (removed) "Signed out of Discord; token removed from this phone" else "Could not remove the Discord token from this phone")
                    }
                    else -> {
                        val appId = readDiscordAppId(appIdInput)
                        if (appId != null) {
                            AppState.update(JSONObject().put("discord_app_id", appId)) { ok ->
                                if (ok) DiscordConnection.signIn(appId)
                                else activity.toast("Could not save the Discord Application ID")
                            }
                        }
                    }
                }
            }
        }
        val lpSign = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpSign.leftMargin = (8f * dm).toInt()
        discordBtns.addView(signBtn, lpSign)
        discord.addView(discordBtns)

        if (discordSnap.busy && discordSnap.waiting) {
            discord.addView(labelRow(
                "Finish sign in in Discord",
                "Complete sign in in the browser page, then return to Rustify. If the browser did not open, tap Open Discord. Discord must redirect to $REDIRECT_URI, and that exact URI must be registered under OAuth2 → Redirects for this Application ID. Tap Cancel above to stop."
            ))
            val openBtn = GlassButton(context).apply {
                configure(null, "Open Discord", 40f, false, accent)
                textSp = 13f
                contentDescription = "Open Discord sign-in page"
                action = { DiscordConnection.openVerification() }
            }
            discord.addView(openBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        val dnStatusTitle: String
        val dnStatusText: String
        when {
            discordSnap.refreshing -> {
                dnStatusTitle = "Refreshing Discord sign in"
                dnStatusText = "Renewing the saved token with discord.com. If it fails, tap Sign out to remove the token and Sign in again."
            }
            discordSnap.busy && discordSnap.waiting -> {
                dnStatusTitle = "Waiting for Discord sign in"
                dnStatusText = "Complete sign in in the browser page. Discord then redirects back to Rustify, which exchanges the one-time code for a token on this phone. No password or client secret is entered in Rustify." + (discordSnap.error?.let { " $it" } ?: "")
            }
            discordSnap.busy -> {
                dnStatusTitle = "Finishing Discord sign in"
                dnStatusText = "Exchanging the Discord sign-in code for a token on this phone. In the Discord Developer Portal, Public Client must be on and $REDIRECT_URI must be listed under OAuth2 → Redirects."
            }
            discordSnap.signedIn -> {
                dnStatusTitle = "Signed in to Discord"
                dnStatusText = "The token is saved only on this phone and has scopes ${discordSnap.scopes.ifBlank { "openid sdk.social_layer_presence" }}. It refreshes automatically. Sign out removes it from this phone and revokes it at Discord. Turn on Share playing song below."
            }
            discordSnap.expired -> {
                dnStatusTitle = "Sign in expired"
                dnStatusText = discordSnap.error ?: "The saved token has expired. Rustify tries to renew it with the refresh token; if that fails, tap Sign out to remove it and Sign in again."
            }
            discordSnap.error != null -> {
                dnStatusTitle = "Discord sign in problem"
                dnStatusText = discordSnap.error
            }
            else -> {
                dnStatusTitle = "Not signed in (optional)"
                dnStatusText = "Signing in is optional for the rest of the app, but Rich Presence uses Discord's gateway and needs a saved Discord token. To sign in, the Discord app must have Public Client on and $REDIRECT_URI listed under OAuth2 → Redirects. Tap Sign in to open Discord in the browser."
            }
        }
        discord.addView(labelRow(dnStatusTitle, dnStatusText))
        discord.addView(switchRow(
            "Share playing song (Rich Presence)",
            when {
                !discordSnap.signedIn -> "Connect Discord sign in above first. The gateway needs a saved Discord OAuth token; without one the switch stays off and explains what is needed. The rest of the app works without Discord sign in."
                prReady -> "Sends the official Spotify-style Listening card over Discord's gateway WebSocket: heading Listening to Spotify, song title on the first line, artists below it, song cover as the large image, and a time bar with start and end times. Updates on song change, resume and seek, and clears fully on pause or stop. The card stays on Discord while Rustify is in the background or the screen is off during playback. It clears on switch off, pause, stop, sign out, or teardown. The gateway runs in the main process with no native SDK and no :discord process."
                prRuntime -> DiscordGatewayPresence.STATUS_STARTING + " The gateway connects in the background and starts when a song plays."
                prFailed -> DiscordGatewayPresence.STATUS_FAILED + " The rest of the app keeps working normally."
                else -> "Connects to Discord's gateway WebSocket from the main process only after you turn this on and a song starts; never during app startup. It sends Presence updates with your saved Discord token and reconnects with backoff if the socket drops. No wake locks, no extra alarms and no polling while music is stopped. Rustify never fakes a status."
            },
            prRuntime,
            enabled = true
        ) { on ->
            if (on) {
                // User action only: start the main-process gateway client, off the cold-start path.
                val loaded = DiscordGatewayPresence.activate(context)
                if (loaded.runtimeOn && !loaded.initFailed) {
                    AppState.discordRuntimeOn = true
                    AppState.discordInitFailed = false
                    AppState.update(JSONObject().put("discord_presence", true))
                    val controller = (context.applicationContext as RustifyApp).controller
                    DiscordGatewayPresence.onPlaybackChanged(controller.state, AppState.signedIn)
                } else {
                    AppState.discordRuntimeOn = false
                    AppState.discordInitFailed = loaded.initFailed
                    discordStatusView?.text = loaded.status
                    activity.toast(loaded.status)
                    AppState.update(JSONObject().put("discord_presence", false))
                }
            } else {
                DiscordGatewayPresence.clear()
                AppState.discordRuntimeOn = false
                AppState.discordInitFailed = false
                AppState.update(JSONObject().put("discord_presence", false))
            }
        })
        val diagCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val v = (6f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        diagCol.addView(titleWithBadge("Discord diagnostics", 15.5f))
        val diagBody = Ui.label(
            context,
            DiscordGatewayDiagnostics.snapshot().text(),
            12.5f, Color.WHITE, 0.78f
        ).apply {
            maxLines = 24
            ellipsize = null
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f * Ui.textScale)
            setLineSpacing(1f * dm, 1f)
            contentDescription = "Discord diagnostics"
        }
        discordDiagView = diagBody
        diagCol.addView(diagBody)
        diagCol.addView(Ui.label(
            context,
            "Read-only. Shows the gateway socket state, last sign-in attempt stage, last presence send result, last error and last step. Updates when gateway or sign-in state changes. Copy the same lines from the Crash log row below without adb.",
            12f, Color.WHITE, 0.62f
        ).apply {
            maxLines = 24
            ellipsize = null
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f * Ui.textScale)
            setLineSpacing(1f * dm, 1f)
        })
        discord.addView(diagCol)
        val prStatusCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val v = (6f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        prStatusCol.addView(titleWithBadge("Rich Presence status", 15.5f))
        val prStatusBody = Ui.label(context, prStatus, 12.5f, Color.WHITE, 0.72f).apply {
            maxLines = 40
            ellipsize = null
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f * Ui.textScale)
            setLineSpacing(1f * dm, 1f)
        }
        discordStatusView = prStatusBody
        prStatusCol.addView(prStatusBody)
        prStatusCol.addView(Ui.label(
            context,
            "This status updates from the main-process gateway client. The gateway runs only while this switch is on and a card is active; it stops and closes the socket on switch off, real stop, sign out or teardown. While a song plays it keeps the card in sync even when Rustify is in the background or the screen is off. On track change, resume or seek it sends the updated card. On pause or stop it clears the card completely so nothing old stays on Discord; resuming sends a fresh card with new timestamps. A dropped socket reconnects with backoff, one clean path and no tight loop. No polling when music is stopped, no wake locks and no extra alarms.",
            12f, Color.WHITE, 0.62f
        ).apply {
            maxLines = 40
            ellipsize = null
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f * Ui.textScale)
            setLineSpacing(1f * dm, 1f)
        })
        discord.addView(prStatusCol)
        addCard(discord)

        // ---- Discord card ----
        val dc = card("DISCORD CARD")
        dc.addView(labelRow(
            "Discord card",
            "The card uses the Listening activity type (2) with the app name Spotify, so Discord writes Listening to Spotify above the card. The song title sits on the first line and the artists joined with commas sit below it. The song cover is the large image. A time bar shows while playing and updates on resume, seek and song change. The member list uses the artist line, so it shows Listening to <artist>. The card clears fully when playback pauses or stops."
        ))
        fun refreshDiscordPreview() {
            val cur = AppState.settings
            val controller = (context.applicationContext as RustifyApp).controller
            val st = controller.state
            val options = DiscordCard.Options(
                lineTemplate = draftDiscordTemplate ?: cur.discordLineTemplate,
                order = cur.discordOrder,
                joinWords = draftDiscordJoin ?: cur.discordJoinWords,
                showAlbum = cur.discordShowAlbum,
                showProgress = cur.discordShowProgress,
                showCoverArt = cur.discordCoverArt
            )
            val payload = DiscordCard.build(options, st.track, st.isPlaying, controller.positionMs(), appId = cur.discordAppId)
            val text = if (payload == null) {
                "Card preview\nNothing is shown while paused or stopped: the card clears fully. Start or resume a song to show it again."
            } else {
                val lines = ArrayList<String>()
                lines.add("Card preview (what Discord shows)")
                lines.add(payload.previewTop)
                if (payload.details.isNotEmpty()) lines.add(payload.details)
                if (payload.state.isNotEmpty()) lines.add(payload.state)
                val extra = ArrayList<String>()
                if (payload.startSec > 0L) extra.add("time bar while playing")
                extra.add(if (payload.largeImage.isNotEmpty()) "large image: song cover" else "large image: Discord app icon")
                if (extra.isNotEmpty()) lines.add("(" + extra.joinToString(" · ") + ")")
                lines.joinToString("\n")
            }
            discordPreviewView?.text = text
        }

        val previewLabel = Ui.label(context, "Card preview", 13f, Color.WHITE, 0.82f).apply {
            maxLines = 40
            ellipsize = null
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f * Ui.textScale)
            setLineSpacing(1f * dm, 1f)
            setPadding(0, (8f * dm).toInt(), 0, (4f * dm).toInt())
        }
        discordPreviewView = previewLabel
        dc.addView(previewLabel)
        refreshDiscordPreview()
        addCard(dc)

        // ---- Wrapped ----
        val wrappedCard = card("WRAPPED")
        wrappedCard.addView(labelRow(
            "Inbuilt Wrapped stats",
            "Local-only listening stats kept on this phone: real playing time, play count, top songs and artists, average phone media volume (Android system volume, not the in-app slider), and a week, month, year or all-time graph. Data stays compact (about 1 to 2 MB per year), uses no timers while paused or stopped, and can be cleared with a confirm step."
        ))
        val wrappedBtn = GlassButton(context).apply {
            configure("star", "Open Wrapped", 46f, true, accent, 18f)
            textSp = 14f
            contentDescription = "Open Wrapped listening stats"
            action = { activity.showWrapped() }
        }
        wrappedCard.addView(wrappedBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addCard(wrappedCard)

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
            contentDescription = "Clear cache. Hold to choose what to clear"
            action = {
                Repo.clearCache { result ->
                    result.onSuccess { freed ->
                        activity.toast("Cache cleared · ${formatBytes(freed)} freed")
                    }.onFailure { err ->
                        activity.toast(err.message ?: "Could not clear the cache. Try again.")
                    }
                }
            }
            onLongAction = { showCacheChooser() }
        }
        cache.addView(clearCache, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        cache.addView(Ui.label(
            context,
            "Hold the button to choose songs, artwork or the whole cache. Saved downloads always stay.",
            12.5f, Color.WHITE, 0.62f
        ).apply {
            maxLines = 4
            ellipsize = null
            setLineSpacing(1f * dm, 1f)
            setPadding(0, (4f * dm).toInt(), 0, 0)
        })
        addCard(cache)

        // ---- Spyware logs (0.2.9.7 Spyware logging edition only) ----
        val spy = card("SPYWARE LOGS")
        spy.addView(labelRow(
            "Log files",
            "Logging-only tester build. Plain .txt files in the app files folder (log-0001.txt and so on), split every 25 MB. Old files are never deleted or trimmed. Logging cannot be turned off or cleared inside the app and Clear cache leaves the logs untouched. Only uninstalling removes them."
        ))
        val logFiles = SpyLogger.files()
        val logTotal = SpyLogger.totalBytes()
        val logList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        spyListHost = logList
        fillSpyLogList(logList, logFiles)
        spy.addView(logList)
        val totalView = Ui.label(context, "Total ${logFiles.size} files · ${formatBytes(logTotal)}", 12.5f, Color.WHITE, 0.64f).apply {
            setPadding(0, (4f * dm).toInt(), 0, (6f * dm).toInt())
        }
        spyTotalView = totalView
        spy.addView(totalView)
        spy.addView(labelRow(
            "Crash test",
            "Writes a marked crash test entry, stack trace and the last 50 actions to the log files without closing the app or changing the crash report. Use it to check that crash lines are captured and appear in the export. Tokens, passwords, auth headers and typed text are never written."
        ))
        val crashTest = GlassButton(context).apply {
            configure(null, "Run crash test", 42f, false, accent, 16f)
            textSp = 13.5f
            contentDescription = "Run crash test and write a test crash to the logs"
            action = {
                SpyLogger.event("SETTINGS", "crash_test_request screen=${SpyLogger.currentScreen ?: "?"}")
                SpyLogger.event("CRASH", "TEST marker=SPYWARE_CRASH_TEST")
                val test = IllegalStateException("Spyware crash test")
                SpyLogger.crash(Thread.currentThread(), test)
                SpyLogger.event("SETTINGS", "crash_test_done marker=SPYWARE_CRASH_TEST")
                activity.toast("Crash test written to logs")
            }
        }
        spy.addView(crashTest, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        spy.addView(labelRow(
            "Log export",
            "Builds one plain .txt file from all log files and saves a copy to the app external files folder for Export. Share opens the Android share sheet with the same combined file. The log files themselves are not changed or deleted."
        ))
        val exportLogs = GlassButton(context).apply {
            configure("share", "Export logs", 44f, false, accent, 17f)
            textSp = 13.5f
            contentDescription = "Export all Spyware log files as one text file"
            action = export@ {
                if (spyExporting) return@export
                spyExporting = true
                isEnabled = false
                alpha = 0.6f
                val count = logFiles.size
                val bytes = logTotal
                SpyLogger.event("SETTINGS", "export_request files=$count bytes=$bytes")
                Repo.bg {
                    val file = SpyLogger.buildExportFile()
                    val extDir = activity.getExternalFilesDir(null)?.let { java.io.File(it, "spy-export") }
                    val copied = if (file != null && extDir != null) runCatching {
                        if (!extDir.exists()) extDir.mkdirs()
                        val dest = java.io.File(extDir, "rustify-spyware-logs.txt")
                        file.copyTo(dest, overwrite = true)
                        dest
                    }.getOrNull() else null
                    mainHandler.post {
                        spyExporting = false
                        isEnabled = true
                        alpha = 1f
                        if (file == null) {
                            SpyLogger.error("SETTINGS", "export_failed reason=buildExportFile returned null files=$count bytes=$bytes")
                            activity.toast("Could not export the log files.")
                            return@post
                        }
                        SpyLogger.event("SETTINGS", "export_ready file=${file.name} bytes=${file.length()} sourceFiles=$count external=${if (copied != null) "yes" else "no"}")
                        val msg = if (copied != null) "Exported to ${copied.absolutePath} (${formatBytes(copied.length())})" else "Exported ${file.name} (${formatBytes(file.length())})"
                        activity.toast(msg)
                    }
                }
            }
        }
        val shareLogs = GlassButton(context).apply {
            configure("share", "Share logs", 44f, false, accent, 17f)
            textSp = 13.5f
            contentDescription = "Share Spyware log files as one text file"
            action = share@ {
                if (spyExporting) return@share
                spyExporting = true
                isEnabled = false
                alpha = 0.6f
                val count = logFiles.size
                val bytes = logTotal
                SpyLogger.event("SETTINGS", "share_request files=$count bytes=$bytes")
                Repo.bg {
                    val file = SpyLogger.buildExportFile()
                    mainHandler.post {
                        spyExporting = false
                        isEnabled = true
                        alpha = 1f
                        if (file == null) {
                            SpyLogger.error("SETTINGS", "share_failed reason=buildExportFile returned null files=$count bytes=$bytes")
                            activity.toast("Could not prepare the log files.")
                            return@post
                        }
                        SpyLogger.event("SETTINGS", "share_ready file=${file.name} bytes=${file.length()} sourceFiles=$count")
                        runCatching {
                            val uri = Uri.parse("content://io.github.twinighted.rustifymobile.spylogs/rustify-spyware-logs.txt")
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                putExtra(Intent.EXTRA_SUBJECT, "Rustify Mobile 0.2.9.7 Spyware logs")
                                clipData = ClipData.newUri(context.contentResolver, "Rustify Spyware logs", uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            val chooser = Intent.createChooser(send, "Share Spyware logs")
                            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            activity.startActivity(chooser)
                        }.onFailure { err ->
                            SpyLogger.error("SETTINGS", "share_failed", err)
                            activity.toast("No app is available to share the log files.")
                        }
                    }
                }
            }
        }
        val spyButtons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(exportLogs, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(shareLogs, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = (8f * dm).toInt()
            })
        }
        spy.addView(spyButtons)
        addCard(spy)

        // ---- Downloads ----
        val downloads = card("DOWNLOADS")
        downloads.addView(labelRow(
            "Audio quality — 160 kbps (fixed)",
            "Streaming and downloads always use 160 kbps Ogg. Saved downloads keep audio, artwork and lyrics on this phone."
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
        downloads.addView(labelRow(
            "",
            "Clear removes every saved download: pinned audio, artwork and lyrics. It cannot be undone."
        ))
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
            "Patch notes",
            "Every shipped version from 0.2.3 to ${RustifyApp.VERSION_NAME}, newest first. Each version shows UI, Stability, Interconnectivity and Performance scores with short notes. Tap an icon in the page to read its line."
        ))
        val patchBtn = GlassButton(context).apply {
            configure("globe", "Open patch notes", 44f, false, accent, 17f)
            textSp = 13.5f
            contentDescription = "Open patch notes page"
            action = { PatchNotesScreen.show(context, accent) }
        }
        about.addView(patchBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        about.addView(labelRow(
            "Rust core ${Core.version()}",
            "Spotify pairing login, on-device audio playback and downloads, Spotify catalog, lyrics, crash logs and watchdog run in Rust."
        ))
        about.addView(labelRow(
            "Discord status",
            "Shows Listening to Spotify with the song and artist, and the member list shows Listening to <artist>. Pause, stop, switch off, sign out or teardown clears the card fully. Sends real song data only."
        ))
        val crash = crashText
        val watchdog = watchdogText
        requestLogs()
        val crashSummary = when {
            crash.isNotEmpty() -> "last-crash.txt is saved in files/ and mirrored to Android/data/io.github.twinighted.rustifymobile/files/."
            else -> "No crash recorded."
        }
        val crashDiagCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val v = (6f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        crashDiagCol.addView(Ui.label(context, "Crash log and Discord diagnostics", 15.5f, Color.WHITE))
        val crashDiagBody = Ui.label(
            context,
            crashSummary + "\n\n" + DiscordGatewayDiagnostics.snapshot().text(),
            12.5f, Color.WHITE, 0.78f
        ).apply {
            maxLines = 28
            ellipsize = null
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f * Ui.textScale)
            setLineSpacing(1f * dm, 1f)
            contentDescription = "Crash log and Discord diagnostics"
        }
        aboutDiagView = crashDiagBody
        aboutCrashSummary = crashSummary
        crashDiagCol.addView(crashDiagBody)
        about.addView(crashDiagCol)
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
        val copyDiag = GlassButton(context).apply {
            configure(null, "Copy Discord info", 42f, false, accent)
            textSp = 13f
            contentDescription = "Copy Discord diagnostics to clipboard"
            action = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Discord diagnostics", DiscordGatewayDiagnostics.snapshot().text()))
                    activity.toast("Discord diagnostics copied")
                } else {
                    activity.toast("Clipboard is not available")
                }
            }
        }
        val lpCopyDiag = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpCopyDiag.leftMargin = (6f * dm).toInt()
        logRow.addView(copyDiag, lpCopyDiag)
        about.addView(logRow)
        addCard(about)
        content.addView(spacer(14))
        applySearchFilter()
        if (prevScroll > 0) {
            scroll.post {
                val viewport = scroll.height - scroll.paddingTop - scroll.paddingBottom
                val max = ((scroll.getChildAt(0)?.height ?: 0) - viewport).coerceAtLeast(0)
                scroll.scrollTo(0, prevScroll.coerceIn(0, max))
            }
        }
    }

    private fun searchField(): View {
        val input = Ui.glassInput(context, "Search settings").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(searchQuery)
            setSelection(text.length)
            contentDescription = "Search settings"
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString().orEmpty()
                applySearchFilter()
            }
        })
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (46f * dm).toInt())
        lp.bottomMargin = (2f * dm).toInt()
        input.layoutParams = lp
        return input
    }

    /**
     * Filters Settings cards by row title and explanation. A matching card title
     * shows the whole card; otherwise only matching rows stay visible.
     */
    private fun applySearchFilter() {
        val q = searchQuery.trim().lowercase()
        var anyCard = false
        for (i in 0 until content.childCount) {
            val wrapper = content.getChildAt(i) as? GlassCard ?: continue
            val col = wrapper.getChildAt(0) as? ViewGroup ?: continue
            if (col.childCount == 0) continue
            val cardTitle = collectText(col.getChildAt(0)).lowercase()
            val cardMatch = q.isNotEmpty() && cardTitle.contains(q)
            var anyVisible = false
            for (j in 1 until col.childCount) {
                val row = col.getChildAt(j)
                val show = q.isEmpty() || cardMatch || collectText(row).lowercase().contains(q)
                row.visibility = if (show) View.VISIBLE else View.GONE
                if (show) anyVisible = true
            }
            wrapper.visibility = if (anyVisible || q.isEmpty()) View.VISIBLE else View.GONE
            if (anyVisible) anyCard = true
        }
        searchEmpty?.visibility = if (q.isNotEmpty() && !anyCard) View.VISIBLE else View.GONE
    }

    private fun collectText(view: View): String {
        val sb = StringBuilder()
        fun walk(v: View) {
            if (v is TextView) sb.append(v.text?.toString().orEmpty()).append(' ')
            val desc = v.contentDescription?.toString()
            if (!desc.isNullOrEmpty()) sb.append(desc).append(' ')
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(view)
        return sb.toString()
    }

    /** Bottom bar tabs: Settings always stays, so at least one of Home/Search/Library must remain on. */
    private fun setTabVisible(key: String, on: Boolean, s: io.github.twinighted.rustifymobile.core.Settings) {
        if (!on) {
            val remaining = when (key) {
                "tab_home" -> s.tabSearch || s.tabLibrary
                "tab_search" -> s.tabHome || s.tabLibrary
                else -> s.tabHome || s.tabSearch
            }
            if (!remaining) {
                activity.toast("At least one tab must stay")
                post { render() }
                return
            }
        }
        AppState.update(JSONObject().put(key, on))
    }

    /** Opens a simple in-app RGB colour picker and saves the result as #RRGGBB. */
    private fun openColorPicker(target: String = "custom") {
        val home = target == "home"
        val savedHex = if (home) AppState.settings.homeVisualizerColor else AppState.settings.customColor
        val start = runCatching { Color.parseColor(savedHex) }.getOrDefault(if (home) Color.parseColor("#1ED760") else Color.parseColor("#FF5FA2"))
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (18f * dm).toInt()
            setPadding(p, (8f * dm).toInt(), p, 0)
        }
        val preview = View(context)
        preview.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (44f * dm).toInt()).apply {
            bottomMargin = (8f * dm).toInt()
        }
        val bars = ArrayList<SeekBar>()
        fun updatePreview() {
            if (bars.size != 3) return
            val c = Color.rgb(bars[0].progress, bars[1].progress, bars[2].progress)
            preview.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * dm
                setColor(c)
                setStroke((1.3f * dm).toInt().coerceAtLeast(1), Ui.withAlpha(Color.WHITE, 0.35f))
            }
        }
        fun addBar(name: String, initial: Int): SeekBar {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(Ui.label(context, name, 14f, Color.WHITE), LinearLayout.LayoutParams((24f * dm).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
            val sb = SeekBar(context).apply {
                max = 255
                progress = initial
                contentDescription = "$name colour channel"
            }
            val valueLbl = Ui.label(context, "$initial", 12.5f, Color.WHITE, 0.72f).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    valueLbl.text = "$progress"
                    updatePreview()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
            row.addView(sb, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(valueLbl, LinearLayout.LayoutParams((40f * dm).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
            col.addView(row)
            return sb
        }
        col.addView(preview)
        bars.add(addBar("R", Color.red(start)))
        bars.add(addBar("G", Color.green(start)))
        bars.add(addBar("B", Color.blue(start)))
        updatePreview()
        val dialog = AlertDialog.Builder(context)
            .setTitle(if (home) "Home visualizer colour" else "Custom colour")
            .setView(col)
            .setPositiveButton("Apply", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val hex = String.format("#%02X%02X%02X", bars[0].progress, bars[1].progress, bars[2].progress)
                dialog.dismiss()
                if (home) {
                    AppState.update(JSONObject().put("home_visualizer_mode", "custom").put("home_visualizer_color", hex))
                } else {
                    AppState.update(JSONObject().put("pulse_mode", "custom").put("custom_color", hex))
                }
            }
        }
        dialog.show()
    }

    /** A titled slider with a plain-English explanation and live value text. */
    private fun explainedSlider(
        title: String,
        subtitle: String,
        fraction: Float,
        valueText: String,
        contentDescription: String,
        valueFor: (Float) -> String,
        onCommit: (Float) -> Unit
    ): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val v = (4f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(titleWithBadge(title), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val valueLabel = Ui.label(context, valueText, 13.5f, Color.WHITE, 0.82f)
        val lpValue = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpValue.leftMargin = (6f * dm).toInt()
        row.addView(valueLabel, lpValue)
        col.addView(row)
        col.addView(Ui.label(context, subtitle, 12f, Color.WHITE, 0.62f).apply {
            maxLines = 40
            ellipsize = null
            setLineSpacing(1f * dm, 1f)
            setPadding(0, (1f * dm).toInt(), 0, (2f * dm).toInt())
        })
        val commit = onCommit
        val slider = GlassSlider(context).apply {
            accent = this@SettingsScreen.accent
            setValueSilently(fraction.coerceIn(0f, 1f))
            this.contentDescription = contentDescription
            onChange = { f -> valueLabel.text = valueFor(f) }
            this.onCommit = { f -> commit(f.coerceIn(0f, 1f)) }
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
        row.addView(titleWithBadge("Animation speed"), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val valueLabel = Ui.label(context, String.format("%.2f×", speed), 13.5f, Color.WHITE, 0.82f)
        val lpValue = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpValue.leftMargin = (6f * dm).toInt()
        row.addView(valueLabel, lpValue)
        col.addView(row)
        col.addView(Ui.label(
            context,
            "Scales every button, player, sheet and tab animation. 0.5× is slower, 2× is twice as fast; idle motion also speeds up.",
            12f, Color.WHITE, 0.62f
        ).apply {
            maxLines = 24
            ellipsize = null
            setLineSpacing(1f * dm, 1f)
        })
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

    private fun fillSpyLogList(host: LinearLayout, files: List<java.io.File>) {
        host.removeAllViews()
        if (files.isEmpty()) {
            host.addView(Ui.label(context, "No log files yet.", 12.5f, Color.WHITE, 0.64f).apply {
                setPadding(0, (4f * dm).toInt(), 0, (4f * dm).toInt())
            })
            return
        }
        for (f in files) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (2f * dm).toInt(), 0, (2f * dm).toInt())
            }
            row.addView(Ui.label(context, f.name, 12.5f, Color.WHITE, 0.82f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Ui.label(context, formatBytes(f.length()), 12.5f, Color.WHITE, 0.64f))
            host.addView(row)
        }
    }

    private fun refreshSpyCard() {
        val files = SpyLogger.files()
        spyTotalView?.text = "Total ${files.size} files · ${formatBytes(files.sumOf { it.length() })}"
        val host = spyListHost ?: return
        val expectedNames = files.joinToString(",") { "${it.name}:${it.length()}" }
        if (host.tag != expectedNames) {
            host.tag = expectedNames
            fillSpyLogList(host, files)
        }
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
            frosted = true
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

    /** Validates the public Discord Application ID and returns it, or shows a clear toast. */
    private fun readDiscordAppId(appIdInput: android.widget.EditText): String? {
        val idValue = appIdInput.text?.toString().orEmpty().trim()
        if (!idValue.matches(Regex("\\d{17,20}"))) {
            activity.toast("Enter a 17 to 20 digit Discord Application ID")
            return null
        }
        return idValue
    }

    /** Small explanation under an input box, in the app's usual dim label style. */
    private fun fieldNote(text: String): View = Ui.label(context, text, 12.5f, Color.WHITE, 0.64f).apply {
        maxLines = 24
        ellipsize = null
        setLineSpacing(1f * dm, 1f)
        setPadding(0, (2f * dm).toInt(), 0, (8f * dm).toInt())
    }

    private data class Impact(val label: String, val color: Int, val massive: Boolean = false)

    /** Plain impact label shown next to every setting title: Low, Medium, High or Massive. */
    private fun impactFor(title: String): Impact {
        val t = title.lowercase()
        if (t.contains("soft linear pulse") || t.contains("dock glow opacity")) {
            return Impact("Low", Color.parseColor("#34D399"))
        }
        if (t.contains("crash test") || t.contains("log files")) {
            return Impact("Low", Color.parseColor("#34D399"))
        }
        if (t.contains("log export")) {
            return Impact("Medium", Color.parseColor("#FB923C"))
        }
        if (t.contains("dock glow")) {
            val sp = AppState.settings.dockGlowSpeed.coerceIn(0f, 1f)
            return when {
                sp >= 0.75f -> Impact("High", Color.parseColor("#EF4444"))
                sp >= 0.5f -> Impact("Medium", Color.parseColor("#FB923C"))
                else -> Impact("Low", Color.parseColor("#34D399"))
            }
        }
        return when {
            // Massive: heavy frame work, battery warning shown in red.
            t.contains("shader effects") || t.contains("weather effects") ||
                t.contains("weather intensity") || t.contains("glass vfx") ||
                t.contains("insane") || t.contains("haptics everywhere") ||
                t.contains("bpm reactive") || t.contains("accurate pulses") ||
                t.contains("all-text pulse") || t.contains("haptic pulse") ||
                t.contains("effect switches") || t.contains("weather speed") ||
                t.contains("weather transparency") -> Impact("Massive · battery", Color.parseColor("#EF4444"), massive = true)
            // High: continuous animation, vibration or GPU layers.
            t.contains("animation") || t.contains("play button") || t.contains("skip") ||
                t.contains("glass press") || t.contains("ripple") || t.contains("transitions") ||
                t.contains("colour wash") || t.contains("bitchord") || t.contains("blur") ||
                t.contains("haptic") || t.contains("strength") || t.contains("outline") ||
                t.contains("home visualizer") || t.contains("rain design") ||
                t.contains("weather") || t.contains("sakura") || t.contains("bubbles") ||
                t.contains("wet glass") || t.contains("rest on glass") || t.contains("lightning") ||
                t.contains("moon") || t.contains("sun") || t.contains("fog") ||
                t.contains("petals") || t.contains("bass-driven") ||
                t.contains("beat-bouncing") || t.contains("play/pause fade") ||
                t.contains("cover-colour drift") || t.contains("thumbnail outline") ||
                t.contains("lyrics pulse") || t.contains("quick startup") ||
                t.contains("volume normalise") -> Impact("High", Color.parseColor("#EF4444"))
            // Medium: network, storage, playback behaviour and account features.
            t.contains("discord") || t.contains("rich presence") || t.contains("share playing") ||
                t.contains("playback") || t.contains("auto-advance") || t.contains("resume") ||
                t.contains("double tap") || t.contains("pause when") || t.contains("translated") ||
                t.contains("volume") || t.contains("offline") || t.contains("centre lyrics") ||
                t.contains("clear") || t.contains("cache") || t.contains("download") ||
                t.contains("tab glass") || t.contains("show home") || t.contains("show search") ||
                t.contains("show library") || t.contains("fall direction") || t.contains("start page") ||
                t.contains("audio quality") || t.contains("song colours") || t.contains("custom colour") ||
                t.contains("sleep timer") || t.contains("stop playback") || t.contains("wrapped") ||
                t.contains("account") || t.contains("sign") || t.contains("diagnostics") ||
                t.contains("status") -> Impact("Medium", Color.parseColor("#FB923C"))
            // Low: static look, text and small conveniences.
            else -> Impact("Low", Color.parseColor("#34D399"))
        }
    }

    private fun impactBadge(title: String): View {
        val impact = impactFor(title)
        return TextView(context).apply {
            text = impact.label
            textSize = 9.5f * Ui.textScale
            setTextColor(if (impact.massive) Color.WHITE else impact.color)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            letterSpacing = 0.03f
            maxLines = 1
            setPadding((6f * dm).toInt(), (2f * dm).toInt(), (6f * dm).toInt(), (2f * dm).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20f * dm
                setColor(if (impact.massive) impact.color else Ui.withAlpha(impact.color, 0.14f))
                setStroke((1f * dm).toInt().coerceAtLeast(1), Ui.withAlpha(impact.color, 0.55f))
            }
            contentDescription = "${impact.label} impact"
        }
    }

    private fun titleWithBadge(title: String, sizeSp: Float = 15.5f): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(Ui.label(context, title, sizeSp, Color.WHITE).apply { maxLines = 6 }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.leftMargin = (6f * dm).toInt()
        row.addView(impactBadge(title), lp)
        return row
    }

    /** Hold Clear cache: choose songs, artwork or the whole cache. Saved downloads stay. */
    private fun showCacheChooser() {
        val items = arrayOf(
            "Songs (streamed audio only)",
            "Artwork (covers only)",
            "Everything in cache (songs, artwork and lyrics)"
        )
        AlertDialog.Builder(context)
            .setTitle("Clear cache — saved downloads stay")
            .setItems(items) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> Repo.bg {
                        val res = Core.clearCache()
                        val ok = res.optBoolean("ok", true)
                        val freed = res.optLong("freedBytes", 0L)
                        mainHandler.post {
                            if (isAttachedToWindow) {
                                activity.toast(if (ok) "Cached songs cleared · ${formatBytes(freed)} freed" else res.optString("error", "Could not clear cached songs."))
                                render()
                            }
                        }
                    }
                    1 -> Repo.bg {
                        val freed = ImageLoader.clearArtworkCache()
                        mainHandler.post {
                            if (isAttachedToWindow) {
                                activity.toast("Artwork cache cleared · ${formatBytes(freed)} freed")
                                render()
                            }
                        }
                    }
                    else -> Repo.clearCache { result ->
                        result.onSuccess { freed ->
                            activity.toast("Cache cleared · ${formatBytes(freed)} freed")
                        }.onFailure { err ->
                            activity.toast(err.message ?: "Could not clear the cache. Try again.")
                        }
                        if (isAttachedToWindow) render()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Short name dialog used to create or rename a settings profile. */
    private fun showProfileNameDialog(title: String, initial: String, confirmLabel: String, onConfirm: (String) -> Boolean) {
        val input = Ui.glassInput(context, "Profile name").apply {
            filters = arrayOf(InputFilter.LengthFilter(32))
            setText(initial)
            setSelection(text.length)
        }
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (18f * dm).toInt()
            setPadding(p, (8f * dm).toInt(), p, 0)
            addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton(confirmLabel, null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val next = input.text?.toString().orEmpty().trim()
                if (onConfirm(next)) dialog.dismiss()
            }
        }
        dialog.show()
    }

    /** Short confirm before a profile is deleted. */
    private fun showProfileDeleteConfirm(name: String, isActive: Boolean) {
        val message = if (isActive) {
            "Delete \"$name\"? The active profile changes to Default at once. This cannot be undone."
        } else {
            "Delete \"$name\"? This cannot be undone."
        }
        AlertDialog.Builder(context)
            .setTitle("Delete profile?")
            .setMessage(message)
            .setPositiveButton("Delete") { _, _ ->
                AppState.deleteProfile(name) { err ->
                    if (err != null) {
                        activity.toast(err)
                    } else {
                        activity.toast("Profile \"$name\" deleted")
                        if (!isActive && isAttachedToWindow) render()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun labelRow(title: String, subtitle: String): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val v = (6f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        if (title.isNotEmpty()) col.addView(titleWithBadge(title))
        if (subtitle.isNotEmpty()) col.addView(Ui.label(context, subtitle, 12.5f, Color.WHITE, 0.64f).apply {
            maxLines = 40
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f * Ui.textScale)
            ellipsize = null
            setLineSpacing(1f * dm, 1f)
        })
        return col
    }

    private fun switchRow(title: String, subtitle: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val v = (6f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(titleWithBadge(title))
        col.addView(Ui.label(context, subtitle, 12f, Color.WHITE, 0.62f).apply {
            maxLines = 24
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f * Ui.textScale)
            ellipsize = null
            setLineSpacing(1f * dm, 1f)
        })
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.rightMargin = (10f * dm).toInt()
        row.addView(col, lp)
        val sw = GlassSwitch(context).apply {
            this.accent = this@SettingsScreen.accent
            setCheckedSilently(checked)
            contentDescription = title
            this.onChange = onChange
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.45f
        }
        row.addView(sw)
        return row
    }
}
