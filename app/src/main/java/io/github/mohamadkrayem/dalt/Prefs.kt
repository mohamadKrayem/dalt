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

    /** The switch for sorting notifications. While it is off, all of them arrive as usual. */
    var noteSorting: Boolean
        get() = prefs.getBoolean("noteSorting", false)
        set(value) = prefs.edit { putBoolean("noteSorting", value) }

    /** Apps whose notifications arrive in batches, and apps whose notifications never do. */
    var noteBatched: Set<String>
        get() = prefs.getStringSet("noteBatched", null).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("noteBatched", value) }
    var noteNever: Set<String>
        get() = prefs.getStringSet("noteNever", null).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("noteNever", value) }

    /** When batches arrive, in minutes since midnight. Never empty. */
    var noteTimes: Set<Int>
        get() = prefs.getStringSet("noteTimes", null)?.map { it.toInt() }?.toSortedSet()?.ifEmpty { null } ?: setOf(13 * 60, 19 * 60)
        set(value) = prefs.edit { putStringSet("noteTimes", value.map { it.toString() }.toSet()) }

    /** Keeps the history of notifications, except of the apps in [noteUnsaved], for [noteDays]. */
    var noteHistory: Boolean
        get() = prefs.getBoolean("noteHistory", false)
        set(value) = prefs.edit { putBoolean("noteHistory", value) }
    var noteUnsaved: Set<String>
        get() = prefs.getStringSet("noteUnsaved", null).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("noteUnsaved", value) }
    var noteDays: Int
        get() = prefs.getInt("noteDays", 7)
        set(value) = prefs.edit { putInt("noteDays", value) }

    /** How to treat a notification of [app] right now. */
    fun deliveryNow(app: String) = when {
        !noteSorting -> Delivery.NOW
        app in noteNever -> Delivery.NEVER
        app in noteBatched -> Delivery.BATCH
        else -> Delivery.NOW
    }

    /** Whether [NoteService] has anything to do. */
    val notesActive get() = noteHistory || noteSorting && (noteBatched.isNotEmpty() || noteNever.isNotEmpty())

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
