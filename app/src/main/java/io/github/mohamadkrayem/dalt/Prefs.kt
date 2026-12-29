package io.github.mohamadkrayem.dalt

import android.content.Context
import android.content.SharedPreferences

/** The app's whole persistent state: the master switch and the block lists. */
class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("dalt", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()

    var domains: Set<String>
        get() = read("domains")
        set(value) = prefs.edit().putStringSet("domains", value).apply()

    fun blocked(type: NetworkType): Set<String> = read(key(type))

    fun setBlocked(wifi: Set<String>, mobile: Set<String>) = prefs.edit()
        .putStringSet(key(NetworkType.WIFI), wifi)
        .putStringSet(key(NetworkType.MOBILE), mobile)
        .apply()

    fun addListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.registerOnSharedPreferenceChangeListener(l)
    fun removeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.unregisterOnSharedPreferenceChangeListener(l)

    private fun read(key: String): Set<String> = prefs.getStringSet(key, emptySet())!!.toSet()
    private fun key(type: NetworkType) = if (type == NetworkType.WIFI) "wifi" else "mobile"
}
