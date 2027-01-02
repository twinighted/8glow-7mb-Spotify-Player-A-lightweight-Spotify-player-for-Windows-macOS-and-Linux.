package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Named settings profiles. Each profile keeps its own full settings snapshot.
 * Only settings are stored here: downloads, logs and the Spotify login are never
 * part of a profile.
 */
object SettingsProfiles {
    const val DEFAULT = "Default"
    private const val PREFS = "rustify_settings_profiles"
    private const val KEY_NAMES = "names"
    private const val KEY_ACTIVE = "active"
    private const val KEY_SNAPSHOT = "snapshot:"

    private lateinit var prefs: SharedPreferences
    private val names = ArrayList<String>()
    private val lock = Any()

    @Volatile
    var activeName: String = DEFAULT
        private set

    fun init(context: Context, current: JSONObject) {
        synchronized(lock) {
            if (!::prefs.isInitialized) {
                prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            }
            names.clear()
            runCatching {
                val arr = JSONArray(prefs.getString(KEY_NAMES, "[]"))
                for (i in 0 until arr.length()) {
                    val n = arr.optString(i).trim()
                    if (n.isNotEmpty() && n !in names) names.add(n)
                }
            }
            if (DEFAULT !in names) names.add(0, DEFAULT)
            val storedActive = prefs.getString(KEY_ACTIVE, DEFAULT).orEmpty()
            activeName = if (storedActive in names) storedActive else DEFAULT
            if (prefs.getString(KEY_SNAPSHOT + DEFAULT, null) == null) {
                prefs.edit().putString(KEY_SNAPSHOT + DEFAULT, JSONObject(current.toString()).toString()).apply()
            }
            if (snapshot(activeName) == null) activeName = DEFAULT
            persistNamesLocked()
            persistActiveLocked()
        }
    }

    fun names(): List<String> = synchronized(lock) { names.toList() }

    fun snapshot(name: String): JSONObject? = synchronized(lock) {
        if (!::prefs.isInitialized) return@synchronized null
        val raw = prefs.getString(KEY_SNAPSHOT + name, null) ?: return@synchronized null
        runCatching { JSONObject(raw) }.getOrNull()
    }

    /** Records the full settings returned by the Rust core into the active profile. */
    fun recordActive(raw: JSONObject) = synchronized(lock) {
        if (!::prefs.isInitialized) return@synchronized
        prefs.edit().putString(KEY_SNAPSHOT + activeName, JSONObject(raw.toString()).toString()).apply()
    }

    /** Adds a profile with a full copy of [current]; the caller activates it after it applies. Returns an error or null. */
    fun add(name: String, current: JSONObject): String? = synchronized(lock) {
        val clean = validateLocked(name, ignore = null) ?: return@synchronized "Enter a unique name from 1 to 32 characters. Default is reserved."
        names.add(clean)
        prefs.edit()
            .putString(KEY_SNAPSHOT + clean, JSONObject(current.toString()).toString())
            .putString(KEY_NAMES, JSONArray(names).toString())
            .apply()
        null
    }

    /** Renames a non-default profile. Returns an error or null. */
    fun rename(oldName: String, newName: String): String? = synchronized(lock) {
        if (oldName == DEFAULT) return@synchronized "Default cannot be renamed."
        if (oldName !in names) return@synchronized "Profile not found."
        val clean = validateLocked(newName, ignore = oldName) ?: return@synchronized "Enter a valid profile name."
        if (clean == oldName) return@synchronized null
        val idx = names.indexOf(oldName)
        val snap = prefs.getString(KEY_SNAPSHOT + oldName, null)
        names[idx] = clean
        val edit = prefs.edit().remove(KEY_SNAPSHOT + oldName)
        if (snap != null) edit.putString(KEY_SNAPSHOT + clean, snap)
        edit.putString(KEY_NAMES, JSONArray(names).toString())
        if (activeName == oldName) {
            activeName = clean
            edit.putString(KEY_ACTIVE, clean)
        }
        edit.apply()
        null
    }

    /** Deletes a non-default profile. If it was active, Default becomes active. */
    fun remove(name: String): String? = synchronized(lock) {
        if (name == DEFAULT) return@synchronized "Default cannot be deleted."
        if (name !in names) return@synchronized "Profile not found."
        names.remove(name)
        val edit = prefs.edit().remove(KEY_SNAPSHOT + name).putString(KEY_NAMES, JSONArray(names).toString())
        if (activeName == name) {
            activeName = DEFAULT
            edit.putString(KEY_ACTIVE, DEFAULT)
        }
        edit.apply()
        null
    }

    fun setActive(name: String): Boolean = synchronized(lock) {
        if (name !in names) return@synchronized false
        activeName = name
        persistActiveLocked()
        true
    }

    private fun validateLocked(raw: String, ignore: String?): String? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        if (clean.length > 32) return null
        if (clean.any { it.isISOControl() }) return null
        if (clean.equals(DEFAULT, ignoreCase = true)) return null
        if (names.any { it != ignore && it.equals(clean, ignoreCase = true) }) return null
        return clean
    }

    private fun persistNamesLocked() {
        prefs.edit().putString(KEY_NAMES, JSONArray(names).toString()).apply()
    }

    private fun persistActiveLocked() {
        prefs.edit().putString(KEY_ACTIVE, activeName).apply()
    }
}
