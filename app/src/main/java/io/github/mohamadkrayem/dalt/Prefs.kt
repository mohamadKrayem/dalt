package io.github.mohamadkrayem.dalt

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONObject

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

    /** The switch for logging; works without the main switch. */
    var logging: Boolean
        get() = prefs.getBoolean("logging", false)
        set(value) = prefs.edit { putBoolean("logging", value) }

    /** Package names of the apps to log. */
    var logApps: Set<String>
        get() = prefs.getStringSet("logApps", null).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("logApps", value) }

    /** How long entries are kept. */
    var logDays: Int
        get() = prefs.getInt("logDays", 7)
        set(value) = prefs.edit { putInt("logDays", value) }

    /** Old entries had to go early to make room. */
    var logWasFull: Boolean
        get() = prefs.getBoolean("logWasFull", false)
        set(value) = prefs.edit { putBoolean("logWasFull", value) }

    /** The apps being logged right now. */
    val loggedNow get() = if (logging) logApps else emptySet()

    /** Whether the service has anything to do. */
    val active get() = enabled || loggedNow.isNotEmpty()

    /** The apps that the focus timer blocks, and when it runs. */
    var focusApps: Set<String>
        get() = prefs.getStringSet("focusApps", null).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("focusApps", value) }
    var focusRules: Set<Int>
        get() = prefs.getStringSet("focusRules", null).orEmpty().map(String::toInt).toSet()
        set(value) = prefs.edit { putStringSet("focusRules", value.map(Int::toString).toSet()) }
    var focus: Pause?
        get() = prefs.getLong("focusUntil", 0).takeIf { it > 0 }?.let { Pause(prefs.getLong("focusFrom", 0), it) }
        set(value) = prefs.edit { putLong("focusFrom", value?.from ?: 0); putLong("focusUntil", value?.until ?: 0) }

    /** Minutes per day for each app or rule with a time limit; see [Limits.key]. */
    var limits: Map<String, Int>
        get() = readMinutes("limits")
        set(value) = prefs.edit { putString("limits", JSONObject(value).toString()) }

    /** Minutes that the user added to a limit on [day]. */
    fun extraMinutes(day: String): Map<String, Int> = if (prefs.getString("extraOn", null) == day) readMinutes("extra") else emptyMap()
    fun setExtraMinutes(day: String, extra: Map<String, Int>) = prefs.edit { putString("extraOn", day); putString("extra", JSONObject(extra).toString()) }

    /** Which apps have used up their time on [day]. Written by [BlockVpnService]. */
    fun setUsedUp(day: String, apps: Set<String>) {
        if (prefs.getString("usedUpOn", "") != day || prefs.getStringSet("usedUp", null).orEmpty() != apps) prefs.edit { putString("usedUpOn", day); putStringSet("usedUp", apps) }
    }

    /** What the user was already told about limits today. */
    var limitNotes: Set<String>
        get() = prefs.getStringSet("limitNotes", null).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("limitNotes", value) }

    val temporary get() = Temporary(focus, focusApps, focusRules, prefs.getStringSet("usedUp", null).orEmpty().toSet(), prefs.getString("usedUpOn", null).orEmpty())

    private fun readMinutes(key: String): Map<String, Int> =
        prefs.getString(key, null)?.let { text -> JSONObject(text).let { o -> o.keys().asSequence().associateWith(o::getInt) } }.orEmpty()

    /** This phone's debugging service has accepted Dalt's key; see [PhoneLink]. */
    var paired: Boolean
        get() = prefs.getBoolean("paired", false)
        set(value) = prefs.edit { putBoolean("paired", value) }

    /** When Dalt froze each app. */
    var frozenSince: Map<String, Long>
        get() = prefs.getString("frozen", null)?.let { text -> JSONObject(text).let { o -> o.keys().asSequence().associateWith(o::getLong) } }.orEmpty()
        set(value) = prefs.edit { putString("frozen", JSONObject(value).toString()) }

    /** Versions 1.4 and 1.5 could sort notifications and save their history. Nothing of that stays behind. */
    fun forgetNotifications() {
        if (prefs.all.keys.any { it.startsWith("note") }) prefs.edit { prefs.all.keys.filter { it.startsWith("note") }.forEach(::remove) }
        if (context.getDatabasePath("notes.db").exists()) context.deleteDatabase("notes.db")
    }

    /** Permissions of apps that the user called fine; see [Checkup.key]. */
    var accepted: Set<String>
        get() = prefs.getStringSet("accepted", null).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("accepted", value) }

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
