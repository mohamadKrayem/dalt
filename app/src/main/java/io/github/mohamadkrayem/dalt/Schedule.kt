package io.github.mohamadkrayem.dalt

import java.util.Calendar

/** Hours on certain days of the week. If [end] isn't after [start], it is on the next day. */
data class Schedule(
    /** The days on which it starts, as in [Calendar.MONDAY]. Never empty. */
    val days: Set<Int>,
    /** In minutes since midnight. */
    val start: Int,
    val end: Int,
) {
    val endsNextDay get() = end <= start

    fun contains(time: Long) = periods(time, -1..0).any { time in it }

    /** The start and end of each period that starts within [offsets] days of [time]. */
    fun periods(time: Long, offsets: IntRange): List<LongRange> = offsets.mapNotNull { offset ->
        val day = Calendar.getInstance().apply {
            timeInMillis = time
            set(Calendar.HOUR_OF_DAY, 12) // Never skipped by a change to summer time.
            add(Calendar.DAY_OF_YEAR, offset)
        }
        if (day.get(Calendar.DAY_OF_WEEK) !in days) null
        else at(day, start, 0) until at(day, end, if (endsNextDay) 1 else 0)
    }

    private fun at(day: Calendar, minutes: Int, daysLater: Int): Long = (day.clone() as Calendar).apply {
        add(Calendar.DAY_OF_YEAR, daysLater)
        set(Calendar.HOUR_OF_DAY, minutes / 60)
        set(Calendar.MINUTE, minutes % 60)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    companion object {
        val EVERY_DAY = (Calendar.SUNDAY..Calendar.SATURDAY).toSet()
        /** What a new schedule starts with. */
        val DEFAULT = Schedule((Calendar.MONDAY..Calendar.FRIDAY).toSet(), 9 * 60, 17 * 60)
    }
}

/** A break that a rule takes, or the time that a focus timer runs. If the clock is set back to before it, it is over. */
data class Pause(val from: Long, val until: Long) {
    fun contains(time: Long) = time in from until until

    companion object {
        /** From now on. Ends on a full minute, so that it ends exactly when the screen says so. */
        fun of(minutes: Int): Pause = System.currentTimeMillis().let { Pause(it, ((it + 30_000) / 60_000 + minutes) * 60_000) }
    }
}

/** Whether the rule blocks at [time]: it is on, within its hours, and not paused. */
fun Rule.appliesAt(time: Long) = isDueAt(time) && pause?.contains(time) != true

/** The same, but ignoring a pause. */
fun Rule.isDueAt(time: Long) = on && schedule?.contains(time) != false

/** When the rule starts or stops blocking next by itself; null if it never does. */
fun Rule.nextChange(now: Long): Long? {
    if (!on) return null
    val applies = appliesAt(now)
    val times = schedule?.periods(now, -1..8).orEmpty().flatMap { listOf(it.first, it.last + 1) } + listOfNotNull(pause?.until)
    return times.filter { it > now }.sorted().firstOrNull { appliesAt(it) != applies }
}

fun List<Rule>.appliedAt(time: Long) = filter { it.appliesAt(time) }

/** The waiting rule that starts first. */
fun List<Rule>.nextToStart(now: Long): Rule? = filter { it.on && !it.appliesAt(now) }.mapNotNull { rule -> rule.nextChange(now)?.let { rule to it } }.minByOrNull { it.second }?.first
