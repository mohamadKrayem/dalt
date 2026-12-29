package io.github.mohamadkrayem.dalt

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** The app's whole persistent state. */
class Prefs(private val context: Context) {
    private val prefs = context.getSharedPreferences("dalt", Context.MODE_PRIVATE)

    /** The main switch. While it is off, no rule applies. */
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) = prefs.edit { putBoolean("enabled", value) }

    var rules: List<Rule>
        get() = prefs.getString("rules", null)?.let(Rule::fromJson) ?: listFromVersion1()
        set(value) = prefs.edit {
            putString("rules", Rule.toJson(value))
            VERSION_1_KEYS.forEach(::remove)
        }

    /** The setup pop-up was shown once. */
    var welcomed: Boolean
        get() = prefs.getBoolean("welcomed", false)
        set(value) = prefs.edit { putBoolean("welcomed", value) }

    /** Android's own notification question was shown once. */
    var askedNotifications: Boolean
        get() = prefs.getBoolean("askedNotifications", false)
        set(value) = prefs.edit { putBoolean("askedNotifications", value) }

    /** The tile is among the user's Quick Settings. */
    var tileAdded: Boolean
        get() = prefs.getBoolean("tileAdded", false)
        set(value) = prefs.edit { putBoolean("tileAdded", value) }

    fun addListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.registerOnSharedPreferenceChangeListener(l)
    fun removeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.unregisterOnSharedPreferenceChangeListener(l)

    /** Version 1.0 had a single list, which becomes the first rule. */
    private fun listFromVersion1(): List<Rule> {
        val (wifi, mobile, sites) = VERSION_1_KEYS.map { prefs.getStringSet(it, null).orEmpty().toSet() }
        val rule = Rule(1, context.getString(R.string.default_name, 1), true, wifi, mobile, sites)
        return if (rule.isEmpty) emptyList() else listOf(rule)
    }

    private companion object {
        val VERSION_1_KEYS = listOf("wifi", "mobile", "domains")
    }
}
