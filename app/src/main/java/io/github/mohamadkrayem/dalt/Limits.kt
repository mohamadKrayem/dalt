package io.github.mohamadkrayem.dalt

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import java.util.Calendar

/** What blocks apps besides the rules: a focus timer, and time limits that are used up. */
data class Temporary(
    val focus: Pause? = null,
    val focusApps: Set<String> = emptySet(),
    /** The ids of rules that apply during the focus, whatever their switch, schedule and pause say. */
    val focusRules: Set<Int> = emptySet(),
    /** Apps and rules (see [Limits.key]) that have used up their time, and the day on which they did. */
    val usedUp: Set<String> = emptySet(),
    val usedUpOn: String = "",
) {
    /** When the running focus timer ends; null if none is running. */
    fun focusEnd(now: Long) = focus?.takeIf { it.contains(now) }?.until

    /** The same in the form of rules. [all] are the user's own. */
    fun rules(context: Context, now: Long, all: List<Rule>) = rules(now, all, context.getString(R.string.focus), context.getString(R.string.limits))

    fun rules(now: Long, all: List<Rule>, focusName: String, limitName: String): List<Rule> {
        val focusing = focusEnd(now) != null
        val over = if (usedUpOn == Limits.day(now)) usedUp else emptySet()
        val apps = over.filterNot(Limits::isRule).toSet()
        return listOfNotNull(
            focusApps.takeIf { it.isNotEmpty() && focusing }?.let { Rule(-1, focusName, wifi = it, mobile = it) },
            apps.takeIf { it.isNotEmpty() }?.let { Rule(-2, limitName, wifi = it, mobile = it) },
        ) + all.filter { focusing && it.id in focusRules }.map { it.copy(on = true, schedule = null, pause = null) } +
            // Once the time is up, it is up on every connection.
            all.filter { Limits.key(it) in over }.map { it.copy(on = true, schedule = null, pause = null, wifi = it.apps, mobile = it.apps) }
    }
}

object Limits {
    const val MINUTE = 60_000L
    const val EXTRA_MINUTES = 5
    /** Dalt says so when this much is left. */
    const val WARNING = 5 * MINUTE

    /** Stands for a whole rule where a limit usually has an app's package name. */
    fun key(rule: Rule) = "rule:${rule.id}"
    fun isRule(key: String) = key.startsWith("rule:")

    /** The apps whose time counts for the limit [key]. */
    fun apps(key: String, rules: List<Rule>): Set<String> = if (isRule(key)) rules.find { key(it) == key }?.apps.orEmpty() else setOf(key)

    /** A name for the day of [now], in the phone's time zone. */
    fun day(now: Long): String = Calendar.getInstance().run { timeInMillis = now; "${get(Calendar.YEAR)}-${get(Calendar.DAY_OF_YEAR)}" }

    /** The midnight that began the day of [now], or another one [days] later. */
    fun midnight(now: Long, days: Int = 0): Long = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, days)
    }.timeInMillis

    /**
     * How long to wait before looking again at an app with [left] milliseconds. It can't
     * run out, or reach the warning, any sooner. Null if it has run out.
     */
    fun nextLook(left: Long, inFront: Boolean): Long? = when {
        left <= 0 -> null
        else -> (if (left > WARNING) left - WARNING else left).coerceAtLeast(if (inFront) 1_000 else 30_000)
    }
}

/** An app's screen [name] came to the front ([opened]) or left it. Null for the whole phone, as at shutdown. */
class UseEvent(val time: Long, val app: String?, val name: String?, val opened: Boolean)

/** How long apps were in front. */
class Use(val times: Map<String, Long>, val inFront: Set<String>) {
    companion object {
        /**
         * Adds up the time between [from] and [to]. [events] may begin earlier. Before Android 10,
         * [several] apps can't be in front at the same time.
         */
        fun of(events: List<UseEvent>, from: Long, to: Long, several: Boolean): Use {
            val times = HashMap<String, Long>()
            val open = HashMap<String, MutableSet<String>>()
            val since = HashMap<String, Long>()
            val seen = HashSet<String>()
            fun count(app: String, start: Long, end: Long) {
                val time = end.coerceAtMost(to) - start.coerceAtLeast(from)
                if (time > 0) times[app] = (times[app] ?: 0) + time
            }
            fun close(app: String, time: Long) {
                open.remove(app)
                since.remove(app)?.let { count(app, it, time) }
            }
            for (event in events) {
                val app = event.app
                if (app == null) {
                    open.keys.toList().forEach { close(it, event.time) }
                    continue
                }
                val name = event.name.orEmpty()
                val known = !seen.add("$app/$name")
                if (event.opened) {
                    if (!several) open.keys.filter { it != app }.forEach { close(it, event.time) }
                    open.getOrPut(app) { HashSet() }.add(name)
                    since.putIfAbsent(app, event.time)
                } else if (open[app]?.remove(name) == true) {
                    if (open[app]!!.isEmpty()) close(app, event.time)
                } else if (!known && app !in open) count(app, events.first().time, event.time) // It was open before the first event.
            }
            for ((app, start) in since) count(app, start, to)
            return Use(times, open.keys.toSet())
        }

        fun allowed(context: Context): Boolean {
            @Suppress("DEPRECATION")
            val mode = context.getSystemService(AppOpsManager::class.java).checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            return if (mode != AppOpsManager.MODE_DEFAULT) mode == AppOpsManager.MODE_ALLOWED
            else context.checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        }

        /** Android's own record. It goes back about a week. */
        fun read(context: Context, from: Long, to: Long): Use {
            // Starts earlier, for apps that were already open.
            val source = context.getSystemService(UsageStatsManager::class.java).queryEvents(from - 3 * 60 * Limits.MINUTE, to)
            val events = ArrayList<UseEvent>()
            val event = UsageEvents.Event()
            while (source != null && source.getNextEvent(event)) when (event.eventType) {
                RESUMED -> events += UseEvent(event.timeStamp, event.packageName, event.className, true)
                PAUSED, STOPPED, DESTROYED -> events += UseEvent(event.timeStamp, event.packageName, event.className, false)
                SCREEN_OFF, SHUTDOWN -> events += UseEvent(event.timeStamp, null, null, false)
            }
            return of(events, from, to, several = Build.VERSION.SDK_INT >= 29)
        }

        // Some of these have names only since later versions of Android.
        private const val RESUMED = 1
        private const val PAUSED = 2
        private const val SCREEN_OFF = 16
        private const val STOPPED = 23
        private const val DESTROYED = 24
        private const val SHUTDOWN = 26
    }
}
