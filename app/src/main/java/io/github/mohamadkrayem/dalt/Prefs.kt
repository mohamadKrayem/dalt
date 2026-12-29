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

    /** Hash of the app lock's password; null while the lock is off. */
    var lockPassword: String?
        get() = prefs.getString("lockPassword", null)
        set(value) = prefs.edit { putString("lockPassword", value) }

    /** The fingerprint may replace the password. */
    var lockFingerprint: Boolean
        get() = prefs.getBoolean("lockFingerprint", false)
        set(value) = prefs.edit { putBoolean("lockFingerprint", value) }

    /** Dalt stays unlocked for a minute after the user leaves it. */
    var lockDelayed: Boolean
        get() = prefs.getBoolean("lockDelayed", false)
        set(value) = prefs.edit { putBoolean("lockDelayed", value) }

    /** Wrong passwords in a row, and when the last one was entered, in time since the phone started. */
    var lockFailures: Int
        get() = prefs.getInt("lockFailures", 0)
        set(value) = prefs.edit(commit = true) { putInt("lockFailures", value) }
    var lockFailedAt: Long
        get() = prefs.getLong("lockFailedAt", 0)
        set(value) = prefs.edit(commit = true) { putLong("lockFailedAt", value) }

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
