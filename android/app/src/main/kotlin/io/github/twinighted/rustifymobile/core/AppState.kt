package io.github.twinighted.rustifymobile.core

import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** Small observable holder for settings and session flags shared by all screens. */
object AppState {
    @Volatile
    var settings: Settings = Settings()
        private set

    @Volatile
    var signedIn: Boolean = false

    @Volatile
    var profileName: String = ""

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners.addIfAbsent(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun notifyChanged() {
        for (l in listeners) runCatching { l() }
    }

    fun parse(o: JSONObject): Settings = Settings(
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
        cacheLimitMb = o.optInt("cache_limit_mb", 512).coerceIn(128, 4096)
    )

    fun loadFromCore() {
        val res = Core.settingsGet()
        if (res.optBoolean("ok", true) && res.has("amoled_idle")) {
            settings = parse(res)
        }
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Applies a settings patch in the Rust core and reports on the main thread whether it was saved. */
    fun update(patch: JSONObject, onResult: ((Boolean) -> Unit)? = null) {
        Repo.bg {
            val res = Core.settingsSet(patch)
            val ok = res.optBoolean("ok", false)
            if (ok) {
                val s = res.optJSONObject("settings")
                val next = if (s != null) parse(s) else settings
                main.post {
                    settings = next
                    notifyChanged()
                    onResult?.invoke(true)
                }
            } else {
                main.post { onResult?.invoke(false) }
            }
        }
    }
}
