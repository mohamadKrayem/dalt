package io.github.mohamadkrayem.dalt

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.Calendar

/** When the notifications of an app may arrive. */
enum class Delivery { NOW, BATCH, NEVER }

/** The times of day, in minutes, at which held notifications arrive. */
object Batches {
    /** For a few minutes, everything gets through, so that a chat doesn't vanish again at once. */
    const val WINDOW_MS = 5 * 60_000L

    fun last(times: Collection<Int>, now: Long): Long = around(times, now).filter { it <= now }.max()
    fun next(times: Collection<Int>, now: Long): Long = around(times, now).filter { it > now }.min()

    /** How long to hold a notification that was [posted] then; 0 lets it through. */
    fun holdFor(times: Collection<Int>, posted: Long, now: Long): Long {
        val last = last(times, now)
        // Android gives a delivered notification a new time, just after the set time.
        return if (posted - last < WINDOW_MS) 0 else next(times, now) - now
    }

    private fun around(times: Collection<Int>, now: Long) = listOf(-1, 0, 1).flatMap { day ->
        times.map { minutes ->
            Calendar.getInstance().apply {
                timeInMillis = now
                add(Calendar.DAY_OF_YEAR, day)
                set(Calendar.HOUR_OF_DAY, minutes / 60)
                set(Calendar.MINUTE, minutes % 60)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }
    }
}

/**
 * Sorts notifications and keeps their history. Android starts it once the user allows
 * "notification access". Held notifications are snoozed: Android keeps the original and
 * shows it again by itself, even if Dalt is gone by then.
 */
class NoteService : NotificationListenerService() {
    private val prefs by lazy { Prefs(this) }

    override fun onListenerConnected() {
        instance = this
        if (!prefs.notesActive) return requestUnbind()
        // These may have arrived while Dalt wasn't running.
        runCatching { activeNotifications }.getOrNull()?.forEach(::handle)
    }

    override fun onListenerDisconnected() {
        instance = null
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) handle(sbn)
    }

    private fun handle(sbn: StatusBarNotification) {
        // Running tasks, music, calls and alarms are none of our business.
        if (!sbn.isClearable || sbn.notification.category in UNTOUCHED) return
        if (sbn.packageName == packageName || sbn.user != Process.myUserHandle()) return

        val delivery = prefs.deliveryNow(sbn.packageName)
        if (prefs.noteHistory && sbn.packageName !in prefs.noteUnsaved) save(sbn, delivery)
        when (delivery) {
            Delivery.NOW -> Unit
            Delivery.NEVER -> cancelNotification(sbn.key)
            Delivery.BATCH -> if (Build.VERSION.SDK_INT >= 26) {
                val now = System.currentTimeMillis()
                // It has waited until the time it was given, even if the set times have changed since.
                val due = NoteStore.get(this).held()[sbn.key]
                if (due != null && due <= now && sbn.postTime - due < Batches.WINDOW_MS) return
                val hold = Batches.holdFor(prefs.noteTimes, sbn.postTime, now)
                if (hold > 0) {
                    snoozeNotification(sbn.key, hold)
                    NoteStore.get(this).hold(sbn.key, now + hold)
                }
            }
        }
    }

    private fun save(sbn: StatusBarNotification, delivery: Delivery) {
        // The summary of a group only repeats its members.
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val note = noteOf(sbn, delivery)
        if (note.title.isNotEmpty() || note.text.isNotEmpty()) NoteStore.get(this).add(note, sbn.key)
    }

    companion object {
        private val UNTOUCHED = setOf(Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM, Notification.CATEGORY_TRANSPORT)
        private const val MAX_TEXT = 4000

        @Volatile private var instance: NoteService? = null

        fun component(context: Context) = ComponentName(context, NoteService::class.java)

        fun allowed(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= 27) context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(context))
            else Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
                .split(':').any { ComponentName.unflattenFromString(it) == component(context) }

        /** Runs only while there is something to do. */
        fun sync(context: Context) {
            val running = instance
            if (!Prefs(context).notesActive) running?.requestUnbind()
            else if (running == null && allowed(context)) requestRebind(component(context))
        }

        /** What Android is holding back because of Dalt, the next to arrive first. */
        fun held(context: Context): List<Note> {
            if (Build.VERSION.SDK_INT < 26) return emptyList()
            val service = instance ?: return emptyList()
            val due = NoteStore.get(context).held()
            return runCatching { service.snoozedNotifications }.getOrNull().orEmpty()
                .filter { (due[it.key] ?: 0) > System.currentTimeMillis() && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
                .map { noteOf(it, Delivery.BATCH, due.getValue(it.key)) }.sortedWith(compareBy<Note> { it.due }.thenByDescending { it.time })
        }

        private fun noteOf(sbn: StatusBarNotification, delivery: Delivery, due: Long = 0): Note {
            val extras = sbn.notification.extras
            fun text(vararg keys: String) = keys.firstNotNullOfOrNull { extras.getCharSequence(it)?.toString()?.trim()?.ifEmpty { null } }.orEmpty().take(MAX_TEXT)
            return Note(
                sbn.packageName, sbn.postTime, text(Notification.EXTRA_TITLE, Notification.EXTRA_TITLE_BIG),
                text(Notification.EXTRA_BIG_TEXT, Notification.EXTRA_TEXT), delivery, due = due,
            )
        }
    }
}
