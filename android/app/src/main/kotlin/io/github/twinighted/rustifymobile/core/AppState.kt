package io.github.twinighted.rustifymobile.core

import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** Small observable holder for settings and session flags shared by all screens. */
object AppState {
    @Volatile
    var settings: Settings = Settings()
        private set

    /** Full settings object last returned by the Rust core, used for profile copies. */
    @Volatile
    var rawSettings: JSONObject = JSONObject()
        private set

    @Volatile
    var signedIn: Boolean = false

    /** True only after the user turns Discord Rich Presence on in Settings in this process. */
    @Volatile
    var discordRuntimeOn: Boolean = false

    /** True only after a user switch-on or token attempt failed in this process (never persisted). */
    @Volatile
    var discordInitFailed: Boolean = false

    @Volatile
    var profileName: String = ""

    /** Profile picture URL from /me, kept small and cached on the phone. */
    @Volatile
    var avatarUrl: String = ""

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners.addIfAbsent(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun notifyChanged() {
        for (l in listeners) runCatching { l() }
    }

    fun parse(o: JSONObject): Settings {
        val discordOptions = DiscordCard.optionsFromJson(o)
        return Settings(
        amoledIdle = o.optBoolean("amoled_idle", true),
        glassOpacity = o.optDouble("glass_opacity", 0.22).toFloat().coerceIn(0f, 0.8f),
        autoAdvance = o.optBoolean("auto_advance", true),
        transparentGlass = o.optBoolean("transparent_glass", false),
        translateLyrics = o.optBoolean("translate_lyrics", true),
        bpmPulse = o.optBoolean("bpm_pulse", true),
        animations = o.optBoolean("animations", true),
        animPlay = o.optBoolean("anim_play", true),
        animSkip = o.optBoolean("anim_skip", true),
        animPress = o.optBoolean("anim_press", true),
        animRipple = o.optBoolean("anim_ripple", true),
        animTransitions = o.optBoolean("anim_transitions", true),
        animWash = o.optBoolean("anim_wash", true),
        animSpeed = o.optDouble("anim_speed", 1.0).toFloat().coerceIn(0.5f, 2.0f),
        cacheLimitMb = o.optInt("cache_limit_mb", 512).coerceIn(128, 4096),
        pulseMode = o.optString("pulse_mode", "song").let { if (it == "custom") "custom" else "song" },
        customColor = o.optString("custom_color", "#FF5FA2").takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) } ?: "#FF5FA2",
        outlineOpacity = o.optDouble("outline_opacity", 0.55).toFloat().coerceIn(0f, 1f),
        strongerOutlines = o.optBoolean("stronger_outlines", false),
        accuratePulses = o.optBoolean("accurate_pulses", true),
        beatFiller = o.optBoolean("beat_filler", false),
        backdropDim = o.optDouble("backdrop_dim", 0.5).toFloat().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.5f },
        tabBubbleTransparent = o.optBoolean("tab_bubble_transparent", false),
        resumeLast = o.optBoolean("resume_last", false),
        doubleTapSeek = o.optBoolean("double_tap_seek", false),
        doubleTapSeekSeconds = o.optInt("double_tap_seek_seconds", 10).let { if (it == 5 || it == 10 || it == 15 || it == 30) it else 10 },
        textSize = o.optString("text_size", "normal").trim().lowercase().let { if (it == "small" || it == "large") it else "normal" },
        discordPresence = o.optBoolean("discord_presence", false),
        discordLineTemplate = discordOptions.lineTemplate,
        discordOrder = discordOptions.order,
        discordJoinWords = discordOptions.joinWords,
        discordShowAlbum = discordOptions.showAlbum,
        discordShowProgress = discordOptions.showProgress,
        discordCoverArt = discordOptions.showCoverArt,
        doubleTapMiniSkip = o.optBoolean("double_tap_mini_skip", false),
        pauseOnUnplug = o.optBoolean("pause_on_unplug", true),
        pulseLyrics = o.optBoolean("pulse_lyrics", true),
        pulseAllText = o.optBoolean("pulse_all_text", false),
        pulseThumbnail = o.optBoolean("pulse_thumbnail", true),
        pulseLinear = o.optBoolean("pulse_linear", true),
        pulseHaptic = o.optBoolean("pulse_haptic", true),
        hapticStrength = o.optDouble("haptic_strength", 0.9).toFloat().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.9f },
        hapticEverywhere = o.optBoolean("haptic_everywhere", false),
        glassVfxMode = o.optString("glass_vfx_mode", "normal").trim().lowercase().let { if (it == "off" || it == "insane") it else "normal" },
        dockGlow = o.optBoolean("dock_glow", false),
        dockGlowSpeed = o.optDouble("dock_glow_speed", 0.25).toFloat().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.25f },
        dockGlowOpacity = o.optDouble("dock_glow_opacity", 0.5).toFloat().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.5f },
        vfxBassRim = o.optBoolean("vfx_bass_rim", true),
        vfxDockBounce = o.optBoolean("vfx_dock_bounce", true),
        vfxPlayFade = o.optBoolean("vfx_play_fade", true),
        vfxColorDrift = o.optBoolean("vfx_color_drift", true),
        bitchordPlayer = o.optBoolean("bitchord_player", false),
        bitchordGlassCircle = o.optBoolean("bitchord_glass_circle", false),
        bitchordBottomBlur = o.optBoolean("bitchord_bottom_blur", true),
        insaneBackground = o.optBoolean("insane_background", true),
        lyricsCentered = o.optBoolean("lyrics_centered", false),
        hideTabLabels = o.optBoolean("hide_tab_labels", false),
        weatherShader = o.optBoolean("weather_shader", false),
        weatherType = parseWeatherTypes(o.optString("weather_type", "off")),
        weatherSakuraTree = o.optBoolean("weather_sakura_tree", true),
        weatherDirection = o.optString("weather_direction", "top").let { if (it == "side") "side" else "top" },
        weatherSpeed = o.optDouble("weather_speed", 1.0).toFloat().coerceIn(0.25f, 2f),
        weatherOpacity = o.optDouble("weather_opacity", 0.85).toFloat().coerceIn(0.2f, 1f),
        weatherIntensity = o.optDouble("weather_intensity", 0.6).toFloat().coerceIn(0.2f, 1f),
        weatherWetGlass = o.optBoolean("weather_wet_glass", true),
        weatherPile = o.optBoolean("weather_pile", true),
        weatherLightning = o.optBoolean("weather_lightning", true),
        weatherSunMoon = o.optBoolean("weather_sun_moon", true),
        weatherFog = o.optBoolean("weather_fog", true),
        weatherSongPetals = o.optBoolean("weather_song_petals", true),
        rainStyle = o.optString("rain_style", "classic").let { if (it == "sticky") "sticky" else "classic" },
        fxRain = o.optBoolean("fx_rain", true),
        fxMoon = o.optBoolean("fx_moon", true),
        fxSun = o.optBoolean("fx_sun", true),
        fxBubbles = o.optBoolean("fx_bubbles", true),
        fxSnow = o.optBoolean("fx_snow", true),
        fxLightning = o.optBoolean("fx_lightning", true),
        fxFog = o.optBoolean("fx_fog", true),
        fxWetGlass = o.optBoolean("fx_wet_glass", true),
        homeVisualizer = o.optBoolean("home_visualizer", true),
        homeVisualizerMode = o.optString("home_visualizer_mode", "song").let { if (it == "custom") "custom" else "song" },
        homeVisualizerColor = o.optString("home_visualizer_color", "#1ED760").takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) } ?: "#1ED760",
        tabStripBlur = o.optBoolean("tab_strip_blur", false),
        tabBlurStrength = o.optDouble("tab_blur_strength", 0.30).toFloat().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.30f },
        startPage = o.optString("start_page", "home").let { if (it == "search" || it == "library" || it == "settings") it else "home" },
        quickStartup = o.optBoolean("quick_startup", false),
        launcherIcon = o.optString("launcher_icon", "default").let { if (it == "glass") "glass" else "default" },
        volumeNormalise = o.optBoolean("volume_normalise", false),
        offlineMode = o.optBoolean("offline_mode", false),
        discordAppId = o.optString("discord_app_id", "").trim().takeIf { it.matches(Regex("\\d{17,20}")) } ?: DISCORD_DEFAULT_APP_ID,
        tabHome = o.optBoolean("tab_home", true),
        tabSearch = o.optBoolean("tab_search", true),
        tabLibrary = o.optBoolean("tab_library", true)
        )
    }

    /** Weather effects can run together; "off" or a comma list of valid types. */
    fun parseWeatherTypes(raw: String): String {
        val lower = raw.lowercase()
        if (lower.isBlank()) return "off"
        val valid = listOf("sakura", "rain", "stars", "wind", "snow", "fireflies", "bubbles")
        val out = ArrayList<String>()
        for (part in lower.split(',')) {
            val t = part.trim()
            if (t == "off") return "off"
            if (t in valid && t !in out) out.add(t)
        }
        return if (out.isEmpty()) "off" else out.joinToString(",")
    }

    @Volatile private var rawSettingsJson: String = "{}"

    fun loadFromCore() {
        val res = Core.settingsGet()
        if (res.optBoolean("ok", false)) {
            val raw = res.optJSONObject("settings") ?: res
            rawSettingsJson = raw.toString()
            SpyLogger.event("SET", "loaded keys=${raw.length()}")
        } else {
            SpyLogger.error("SET", "FAIL load errorHash=${Integer.toHexString(res.optString("error", "unknown").hashCode())}")
        }
        if (res.optBoolean("ok", true) && res.has("amoled_idle")) {
            rawSettings = JSONObject(res.toString())
            settings = parse(res)
        }
        SpyLogger.event("SET", "values " + settingsSnapshot(settings))
    }

    /** Short key=value snapshot of feature settings for the logging edition (no secrets). */
    private fun settingsSnapshot(s: Settings): String {
        val sb = StringBuilder("beatFiller=${s.beatFiller} bpmPulse=${s.bpmPulse} haptic=${s.pulseHaptic} accuratePulses=${s.accuratePulses} ")
        sb.append("animations=${s.animations} weather=${s.weatherType} vfx=${s.glassVfxMode} bitchord=${s.bitchordPlayer} lyricsTranslate=${s.translateLyrics} ")
        sb.append("offline=${s.offlineMode} discord=${s.discordPresence} pulseLyrics=${s.pulseLyrics} pulseThumb=${s.pulseThumbnail} hapticStrength=${s.hapticStrength} ")
        sb.append("startPage=${s.startPage} cacheLimitMb=${s.cacheLimitMb} shuffle=see_play repeat=see_play")
        return sb.toString()
    }

    /** Loads profiles and applies the active profile snapshot on startup when it differs. */
    fun bootstrapProfiles(context: android.content.Context) {
        SettingsProfiles.init(context, rawSettings)
        val active = SettingsProfiles.activeName
        SpyLogger.noteProfile(active)
        val snap = SettingsProfiles.snapshot(active) ?: return
        if (snap.toString() == rawSettings.toString()) return
        val res = Core.settingsSet(snap)
        if (res.optBoolean("ok", false)) {
            val s = res.optJSONObject("settings") ?: snap
            rawSettings = JSONObject(s.toString())
            settings = parse(rawSettings)
            SettingsProfiles.recordActive(rawSettings)
        }
    }

    /** Creates a named profile from the active settings, applies it and then makes it active. */
    fun createProfile(name: String, onResult: (String?) -> Unit) {
        val err = SettingsProfiles.add(name, rawSettings)
        if (err != null) {
            onResult(err)
            return
        }
        val snap = SettingsProfiles.snapshot(name)
        if (snap == null) {
            SettingsProfiles.remove(name)
            onResult("Profile settings are missing.")
            return
        }
        applyProfileSnapshot(snap, { e ->
            if (e != null) {
                // Creation failed: leave no half-made profile behind.
                SettingsProfiles.remove(name)
                onResult(e)
            } else {
                onResult(null)
            }
        }) { SettingsProfiles.setActive(name) }
    }

    /** Switches to an existing profile and applies its settings at once. */
    fun switchProfile(name: String, onResult: (String?) -> Unit) {
        if (name !in SettingsProfiles.names()) {
            onResult("Profile not found.")
            return
        }
        val snap = SettingsProfiles.snapshot(name)
        if (snap == null) {
            onResult("Profile settings are missing.")
            return
        }
        applyProfileSnapshot(snap, onResult) { SettingsProfiles.setActive(name) }
    }

    fun renameProfile(oldName: String, newName: String): String? {
        val err = SettingsProfiles.rename(oldName, newName)
        if (err == null && SettingsProfiles.activeName == newName) {
            SpyLogger.noteAction("profile_rename", "new=${newName.take(32)}")
            SpyLogger.noteProfile(newName)
        }
        return err
    }

    /** Deletes a profile; when the active profile is deleted, Default is applied first, then it is removed. */
    fun deleteProfile(name: String, onResult: (String?) -> Unit) {
        if (name == SettingsProfiles.DEFAULT) {
            onResult("Default cannot be deleted.")
            return
        }
        if (name !in SettingsProfiles.names()) {
            onResult("Profile not found.")
            return
        }
        if (name != SettingsProfiles.activeName) {
            onResult(SettingsProfiles.remove(name))
            return
        }
        val snap = SettingsProfiles.snapshot(SettingsProfiles.DEFAULT)
        if (snap == null) {
            onResult("Default settings are missing.")
            return
        }
        applyProfileSnapshot(snap, onResult) { SettingsProfiles.remove(name) }
    }

    /**
     * Applies [snapshot] to the Rust core. Only on success runs [onSuccess] to update
     * the stored profile state, then saves the sanitized settings and notifies listeners.
     * On failure nothing changes, so the active profile always matches live settings.
     */
    private fun applyProfileSnapshot(snap: JSONObject, onResult: (String?) -> Unit, onSuccess: () -> Unit) {
        Repo.bg {
            val res = Core.settingsSet(snap)
            val ok = res.optBoolean("ok", false)
            if (!ok) {
                main.post { onResult(res.optString("error", "Could not apply the profile.")) }
                return@bg
            }
            val s = res.optJSONObject("settings") ?: snap
            val raw = JSONObject(s.toString())
            val next = parse(raw)
            main.post {
                rawSettings = raw
                settings = next
                onSuccess()
                SettingsProfiles.recordActive(raw)
                SpyLogger.noteProfile(SettingsProfiles.activeName)
                notifyChanged()
                onResult(null)
            }
        }
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Applies a settings patch in the Rust core and reports on the main thread whether it was saved. */
    fun update(patch: JSONObject, onResult: ((Boolean) -> Unit)? = null) {
        Repo.bg {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val old = runCatching { JSONObject(rawSettingsJson) }.getOrNull()
            val res = Core.settingsSet(patch)
            val ok = res.optBoolean("ok", false)
            val ms = android.os.SystemClock.elapsedRealtime() - t0
            if (ok) {
                val s = res.optJSONObject("settings")
                if (s != null) {
                    val it = patch.keys()
                    while (it.hasNext()) {
                        val key = it.next()
                        val before = old?.opt(key)?.toString() ?: "?"
                        val after = s.opt(key)?.toString() ?: "null"
                        if (before != after) {
                            SpyLogger.event("SET", "key=$key oldHash=${Integer.toHexString(before.hashCode())} newHash=${Integer.toHexString(after.hashCode())} ms=$ms")
                            // 0.2.9.7 visual feature values logged in plain numbers (no user text).
                            if (key == "pulse_linear" || key == "dock_glow" || key == "dock_glow_speed" || key == "dock_glow_opacity" || key == "tab_strip_blur" || key == "tab_blur_strength") {
                                SpyLogger.event("SET", "vfx key=$key old=$before new=$after ms=$ms")
                            }
                            SpyLogger.noteAction("setting", "key=$key oldHash=${Integer.toHexString(before.hashCode())} newHash=${Integer.toHexString(after.hashCode())}")
                        }
                    }
                    rawSettingsJson = s.toString()
                }
                if (ms >= 300L) SpyLogger.slow("setting", "save", ms, "keys=${patch.keys().asSequence().joinToString(",").take(120)}")
                val next = if (s != null) parse(s) else settings
                val raw = if (s != null) JSONObject(s.toString()) else rawSettings
                SettingsProfiles.recordActive(raw)
                SpyLogger.noteProfile(SettingsProfiles.activeName)
                main.post {
                    rawSettings = raw
                    settings = next
                    notifyChanged()
                    onResult?.invoke(true)
                }
            } else {
                SpyLogger.error("SET", "FAIL save keys=${patch.keys().asSequence().joinToString(",").take(120)} ms=$ms errorHash=${Integer.toHexString(res.optString("error", "unknown").hashCode())}")
                main.post { onResult?.invoke(false) }
            }
        }
    }
}
