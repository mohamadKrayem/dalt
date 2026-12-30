package io.github.mohamadkrayem.dalt

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import java.text.DateFormatSymbols
import java.util.Calendar

/** Puts schedules and pauses into words. */
object ScheduleText {
    /** The days of the week in the order of the user's country. */
    fun week(): List<Int> = Calendar.getInstance().firstDayOfWeek.let { first -> List(7) { (first - 1 + it) % 7 + 1 } }

    fun shortDay(day: Int): String = DateFormatSymbols.getInstance().shortWeekdays[day]
    fun longDay(day: Int): String = DateFormatSymbols.getInstance().weekdays[day]

    fun clock(context: Context, minutes: Int): String = DateFormat.getTimeFormat(context).format(
        Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, minutes / 60); set(Calendar.MINUTE, minutes % 60) }.time
    )

    fun time(context: Context, time: Long): String = DateFormat.getTimeFormat(context).format(time)

    /** For example "1 h 20 min". */
    fun duration(context: Context, ms: Long): String {
        val minutes = (ms / Limits.MINUTE).toInt()
        return when {
            minutes < 60 -> context.getString(R.string.minutes, minutes)
            minutes % 60 == 0 -> context.getString(R.string.hours, minutes / 60)
            else -> context.getString(R.string.hours_minutes, minutes / 60, minutes % 60)
        }
    }

    /** For example "Mon–Fri, 09:00–17:00". */
    fun summary(context: Context, schedule: Schedule): String {
        val hours = if (schedule.start == schedule.end) context.getString(R.string.for_24_hours, clock(context, schedule.start))
        else "${clock(context, schedule.start)}\u2013${clock(context, schedule.end)}"
        return "${days(context, schedule.days)}, $hours"
    }

    private fun days(context: Context, days: Set<Int>): String {
        if (days.size == 7) return context.getString(R.string.every_day)
        val order = week().filter { it in days }
        // Three or more days in a row, also across the end of the week.
        val first = order.singleOrNull { (it + 5) % 7 + 1 !in days }
        if (first == null || days.size < 3) return order.joinToString { shortDay(it) }
        return "${shortDay(first)}\u2013${shortDay((first - 2 + days.size) % 7 + 1)}"
    }

    /** What the rule does by itself next, for example "Starts at 23:00"; null if nothing. */
    fun next(context: Context, rule: Rule, now: Long): String? {
        val change = rule.nextChange(now) ?: return null
        val today = DateUtils.isToday(change)
        val time = DateFormat.getTimeFormat(context).format(change)
        val moment = when {
            today -> time
            DateUtils.isToday(change - DateUtils.DAY_IN_MILLIS) -> context.getString(R.string.tomorrow_at, time)
            else -> context.getString(R.string.day_at, longDay(Calendar.getInstance().apply { timeInMillis = change }.get(Calendar.DAY_OF_WEEK)), time)
        }
        return context.getString(
            when {
                rule.pause?.contains(now) == true -> R.string.paused_until
                rule.appliesAt(now) -> R.string.applies_until
                today -> R.string.starts_at
                else -> R.string.starts_on
            }, moment,
        )
    }

    /** For example "Night: Starts at 23:00". */
    fun nextRule(context: Context, rules: List<Rule>, now: Long): String? = rules.nextToStart(now)?.let { rule ->
        next(context, rule, now)?.let { context.getString(R.string.rule_and_state, rule.name.ifBlank { context.getString(R.string.unnamed) }, it) }
    }
}
