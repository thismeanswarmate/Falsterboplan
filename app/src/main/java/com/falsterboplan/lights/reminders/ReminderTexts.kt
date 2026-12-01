package com.falsterboplan.lights.reminders

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val SV = Locale("sv", "SE")
private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", SV)
private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", SV)
private val DAY_YEAR = DateTimeFormatter.ofPattern("EEE d MMM yyyy", SV)
private val DATE = DateTimeFormatter.ofPattern("d MMMM", SV)
private val DATE_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", SV)

val WEEKDAY_SV = listOf("måndag", "tisdag", "onsdag", "torsdag", "fredag", "lördag", "söndag")
val WEEKDAY_SHORT_SV = listOf("Mån", "Tis", "Ons", "Tors", "Fre", "Lör", "Sön")

/** "Idag 18:00", "I morgon 08:00", "tis 8 dec. 08:00". */
fun whenText(time: Long, now: Long, zone: ZoneId): String {
    val moment = Instant.ofEpochMilli(time).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val day = when (moment.toLocalDate()) {
        today -> "Idag"
        today.plusDays(1) -> "I morgon"
        today.minusDays(1) -> "I går"
        else -> moment.format(if (moment.year == today.year) DAY else DAY_YEAR)
    }
    return "$day ${moment.format(CLOCK)}"
}

fun dateText(date: LocalDate): String = date.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", SV)).replaceFirstChar { it.titlecase(SV) }

private fun everyText(every: Int, unit: RepeatUnit): String {
    val (one, plural, neuter) = when (unit) {
        RepeatUnit.DAY -> Triple("dag", "dag", false)
        RepeatUnit.WEEK -> Triple("vecka", "vecka", false)
        RepeatUnit.MONTH -> Triple("månad", "månad", false)
        else -> Triple("år", "år", true)
    }
    return when (every) {
        1 -> (if (neuter) "Varje " else "Varje ") + one
        2 -> (if (neuter) "Vartannat " else "Varannan ") + one
        else -> (if (neuter) "Vart " else "Var ") + "$every:e " + plural
    }
}

/** The repeat in words, as Google Calendar shows it: "Varje vecka på tisdag", "Varannan månad den 31". */
fun repeatText(repeat: Repeat, start: Long, zone: ZoneId): String {
    val first = Instant.ofEpochMilli(start).atZone(zone)
    val base = when (repeat.unit) {
        RepeatUnit.NONE -> return "Upprepas inte" + timesText(repeat, first.hour * 60 + first.minute)
        RepeatUnit.DAY -> everyText(repeat.every, RepeatUnit.DAY)
        RepeatUnit.WEEK -> {
            val days = repeat.weekdays.filter { it in 1..7 }.distinct().sorted().ifEmpty { listOf(first.dayOfWeek.value) }
            when {
                repeat.every == 1 && days == listOf(1, 2, 3, 4, 5) -> "Varje vardag"
                repeat.every == 1 && days.size == 7 -> "Varje dag"
                else -> everyText(repeat.every, RepeatUnit.WEEK) + " på " + days.joinToString(", ") { WEEKDAY_SV[it - 1] }
            }
        }
        RepeatUnit.MONTH -> everyText(repeat.every, RepeatUnit.MONTH) + " den ${first.dayOfMonth}"
        RepeatUnit.YEAR -> everyText(repeat.every, RepeatUnit.YEAR) + " den ${first.format(DATE)}"
    }
    val end = when {
        repeat.count != null -> ", ${repeat.count} gånger"
        repeat.until != null -> ", till ${Instant.ofEpochMilli(repeat.until).atZone(zone).format(DATE_YEAR)}"
        else -> ""
    }
    return base + end + timesText(repeat, first.hour * 60 + first.minute)
}

fun clockText(minuteOfDay: Int): String = "%02d:%02d".format(minuteOfDay / 60, minuteOfDay % 60)

/** ", kl. 08:00, 12:00 och 18:00" when the reminder is due more than once a day; otherwise nothing. */
private fun timesText(repeat: Repeat, startMinute: Int): String {
    if (repeat.extraTimes.isEmpty()) return ""
    val times = (repeat.extraTimes + startMinute).distinct().sorted().map(::clockText)
    if (times.size < 2) return ""
    return ", kl. " + times.dropLast(1).joinToString(", ") + " och " + times.last()
}

fun offsetText(minutes: Int): String = when {
    minutes == 0 -> "vid tidpunkten"
    minutes % 10080 == 0 -> if (minutes == 10080) "1 vecka före" else "${minutes / 10080} veckor före"
    minutes % 1440 == 0 -> if (minutes == 1440) "1 dag före" else "${minutes / 1440} dagar före"
    minutes % 60 == 0 -> "${minutes / 60} h före"
    else -> "$minutes min före"
}

fun methodText(method: AlertMethod): String = when (method) {
    AlertMethod.NOTIFICATION -> "Notis"
    AlertMethod.ALARM -> "Larm"
    AlertMethod.EMAIL -> "E-post"
}

fun alertText(alert: Alert): String = "${methodText(alert.method)} ${offsetText(alert.minutesBefore)}"
