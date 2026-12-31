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
        pulseMode = o.optString("pulse_mode", "song").let { if (it == "custom") "custom" else "song" },
        customColor = o.optString("custom_color", "#FF5FA2").let { if (it.startsWith("#")) it else "#FF5FA2" },
        glassOpacity = o.optDouble("glass_opacity", 0.22).toFloat().coerceIn(0f, 0.8f),
        outlineOpacity = o.optDouble("outline_opacity", 0.55).toFloat().coerceIn(0f, 1f),
        smartShuffle = o.optBoolean("smart_shuffle", true),
        autoAdvance = o.optBoolean("auto_advance", true),
        canvas = o.optBoolean("canvas", true),
        customCss = o.optString("custom_css", ""),
        proxyType = o.optString("proxy_type", "none").let { if (it == "http") "http" else "none" },
        proxyHost = o.optString("proxy_host", ""),
        proxyPort = o.optInt("proxy_port", 8080),
        downloadQuality = o.optString("download_quality", "auto"),
        transparentGlass = o.optBoolean("transparent_glass", false),
        translateLyrics = o.optBoolean("translate_lyrics", true),
        bpmPulse = o.optBoolean("bpm_pulse", true)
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
