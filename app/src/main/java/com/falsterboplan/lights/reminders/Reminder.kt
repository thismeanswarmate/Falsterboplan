package com.falsterboplan.lights.reminders

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

enum class RepeatUnit { NONE, DAY, WEEK, MONTH, YEAR }

/** How a reminder repeats, modelled on Google Calendar's "repeat" choices. */
@Serializable
data class Repeat(
    val unit: RepeatUnit = RepeatUnit.NONE,
    /** Every this many days/weeks/months/years. */
    val every: Int = 1,
    /** For weekly repeats: ISO weekdays, 1 = Monday .. 7 = Sunday. Empty means the start's own weekday. */
    val weekdays: List<Int> = emptyList(),
    /** Last moment (epoch ms) on which it may still occur, or null for no end date. */
    val until: Long? = null,
    /** Total number of occurrences, or null for no limit. */
    val count: Int? = null,
)

enum class AlertMethod { NOTIFICATION, ALARM, EMAIL }

/** One way of being told, as in Google Calendar's notification list: how, and how long before. */
@Serializable
data class Alert(val method: AlertMethod = AlertMethod.NOTIFICATION, val minutesBefore: Int = 0)

@Serializable
data class Reminder(
    val id: Long,
    val title: String,
    val note: String = "",
    /** The first (or only) time it is due, epoch ms. */
    val at: Long,
    val repeat: Repeat = Repeat(),
    val alerts: List<Alert> = listOf(Alert()),
    /** E-mail of the one person it is for, or null for everyone in the household. */
    val onlyFor: String? = null,
    val createdBy: String = "",
    /** Occurrences up to and including this moment have been ticked off. */
    val doneThrough: Long = 0,
) {
    fun isFor(email: String?) = onlyFor == null || onlyFor.equals(email, ignoreCase = true)
}

/**
 * Every time the reminder is due, in order. Endless for an open-ended repeat, so always take a
 * bounded part. Times follow the wall clock in [zone]: "every day at 08:00" stays 08:00 across
 * daylight-saving changes.
 */
fun Reminder.occurrences(zone: ZoneId): Sequence<Long> {
    val start = Instant.ofEpochMilli(at).atZone(zone)
    val every = repeat.every.coerceAtLeast(1).toLong()
    val all: Sequence<ZonedDateTime> = when (repeat.unit) {
        RepeatUnit.NONE -> sequenceOf(start)
        RepeatUnit.DAY -> generateSequence(0L) { it + 1 }.map { start.plusDays(it * every) }
        RepeatUnit.WEEK -> {
            val days = repeat.weekdays.filter { it in 1..7 }.distinct().sorted().ifEmpty { listOf(start.dayOfWeek.value) }
            val monday = start.with(DayOfWeek.MONDAY)
            generateSequence(0L) { it + 1 }
                .flatMap { week -> days.asSequence().map { monday.plusWeeks(week * every).with(DayOfWeek.of(it)) } }
                .filter { !it.isBefore(start) }
        }
        // Counting from the start each time keeps "the 31st" on the 31st where a month has one,
        // and on its last day where it doesn't.
        RepeatUnit.MONTH -> generateSequence(0L) { it + 1 }.map { start.plusMonths(it * every) }
        RepeatUnit.YEAR -> generateSequence(0L) { it + 1 }.map { start.plusYears(it * every) }
    }
    var times = all.map { it.toInstant().toEpochMilli() }
    repeat.until?.let { end -> times = times.takeWhile { it <= end } }
    repeat.count?.let { n -> times = times.take(n.coerceAtLeast(1)) }
    return times
}

/** The occurrence that is waiting to be done: the first one not ticked off. Null when all are done. */
fun Reminder.pending(zone: ZoneId): Long? = occurrences(zone).firstOrNull { it > doneThrough }

/** The reminder with its waiting occurrence ticked off. */
fun Reminder.done(zone: ZoneId): Reminder = pending(zone)?.let { copy(doneThrough = it) } ?: this

/** A one-off that has been done, or a repeat that has run out. */
fun Reminder.finished(zone: ZoneId): Boolean = pending(zone) == null

/** A moment at which this phone should alert about [reminder]'s occurrence at [occurrence]. */
data class Due(val reminder: Reminder, val occurrence: Long, val alert: Alert) {
    val at: Long get() = occurrence - alert.minutesBefore * 60_000L
}

/**
 * The on-phone alerts (notification or alarm; e-mail is sent by Google Calendar) that fall in
 * ([after], [until]], for occurrences that have not been ticked off.
 */
fun Reminder.dueBetween(after: Long, until: Long, zone: ZoneId): List<Due> {
    val local = alerts.filter { it.method != AlertMethod.EMAIL }
    if (local.isEmpty()) return emptyList()
    val longest = local.maxOf { it.minutesBefore } * 60_000L
    return occurrences(zone)
        .dropWhile { it <= doneThrough || it <= after }
        .takeWhile { it - longest <= until }
        .flatMap { occurrence -> local.asSequence().map { Due(this, occurrence, it) } }
        .filter { it.at > after && it.at <= until }
        .toList()
}

/** The next moment after [after] at which this phone should alert, looking at most [horizonDays] ahead. */
fun Reminder.nextAlertAfter(after: Long, zone: ZoneId, horizonDays: Int = 800): Long? =
    dueBetween(after, after + horizonDays * 86_400_000L, zone).minOfOrNull { it.at }

/** The repeat as an iCalendar RRULE, which is how a calendar event repeats; null if it doesn't repeat. */
fun Repeat.toRRule(): String? {
    val freq = when (unit) {
        RepeatUnit.NONE -> return null
        RepeatUnit.DAY -> "DAILY"
        RepeatUnit.WEEK -> "WEEKLY"
        RepeatUnit.MONTH -> "MONTHLY"
        RepeatUnit.YEAR -> "YEARLY"
    }
    val codes = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")
    return buildList {
        add("FREQ=$freq")
        if (every > 1) add("INTERVAL=$every")
        if (unit == RepeatUnit.WEEK && weekdays.isNotEmpty()) add("BYDAY=" + weekdays.filter { it in 1..7 }.distinct().sorted().joinToString(",") { codes[it - 1] })
        if (count != null) {
            add("COUNT=$count")
        } else if (until != null) {
            add("UNTIL=" + DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").format(Instant.ofEpochMilli(until).atZone(ZoneOffset.UTC)))
        }
    }.joinToString(";")
}
