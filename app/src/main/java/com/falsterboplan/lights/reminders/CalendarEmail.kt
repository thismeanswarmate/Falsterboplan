package com.falsterboplan.lights.reminders

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.time.ZoneId

/**
 * E-mail reminders without a mail server of our own: the reminder is also put in the phone's
 * primary Google calendar as an event with an e-mail notification, and Google Calendar sends the
 * mail to that account at the right time, repeats included. Each phone looks after the events it
 * made itself.
 */
object CalendarEmail {
    val PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

    fun allowed(context: Context) = PERMISSIONS.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("reminderEvents", Context.MODE_PRIVATE)

    /** The Google account's own calendar on this phone, where the mail will be sent from. */
    private fun primaryCalendar(context: Context): Long? {
        val columns = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.OWNER_ACCOUNT,
            CalendarContract.Calendars.IS_PRIMARY,
        )
        var fallback: Long? = null
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI, columns, "${CalendarContract.Calendars.ACCOUNT_TYPE} = ?", arrayOf("com.google"), null,
        )?.use { c ->
            while (c.moveToNext()) {
                val own = c.getString(1).equals(c.getString(2), ignoreCase = true)
                if (c.getInt(3) == 1 && own) return c.getLong(0)
                if (own && fallback == null) fallback = c.getLong(0)
            }
        }
        return fallback
    }

    /** The calendar events this phone made for a reminder: one for each time of day. */
    private fun eventIds(context: Context, reminderId: Long): List<Long> {
        val prefs = prefs(context)
        val listed = prefs.getString("ids:$reminderId", null)?.split(",")?.mapNotNull { it.toLongOrNull() }.orEmpty()
        // Earlier versions kept a single event id under the bare reminder id.
        val single = runCatching { prefs.getLong(reminderId.toString(), -1) }.getOrDefault(-1)
        return if (single >= 0) listed + single else listed
    }

    /** Removes the calendar events this phone made for the reminder, if any. */
    fun remove(context: Context, reminderId: Long) {
        val ids = eventIds(context, reminderId)
        if (ids.isEmpty()) return
        if (allowed(context)) {
            ids.forEach { id ->
                runCatching { context.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null) }
            }
        }
        prefs(context).edit().remove("ids:$reminderId").remove(reminderId.toString()).apply()
    }

    /**
     * Makes the calendar match [reminder]: replaces any earlier events, and creates new ones if the
     * reminder has e-mail alerts. A reminder due several times a day becomes one event per time.
     * Returns a message to show if that could not be done.
     */
    fun sync(context: Context, reminder: Reminder, zone: ZoneId = ZoneId.systemDefault()): String? {
        remove(context, reminder.id)
        val emails = reminder.alerts.filter { it.method == AlertMethod.EMAIL }
        if (emails.isEmpty()) return null
        if (!allowed(context)) return "E-post kräver att appen får lägga in händelser i din kalender."
        val calendar = primaryCalendar(context) ?: return "Hittar ingen Google-kalender på mobilen att skicka e-post från."
        return runCatching {
            // The calendar repeats each event by day; the times of day are separate events.
            val rule = reminder.repeat.copy(extraTimes = emptyList()).toRRule()
            val created = reminder.timesOfDay(zone).mapNotNull { minute ->
                // The first time the reminder is due at this time of day.
                val start = reminder.occurrences(zone).take(400).firstOrNull {
                    val t = java.time.Instant.ofEpochMilli(it).atZone(zone)
                    t.hour * 60 + t.minute == minute
                } ?: return@mapNotNull null
                val event = ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, calendar)
                    put(CalendarContract.Events.TITLE, reminder.title)
                    put(CalendarContract.Events.DESCRIPTION, listOf(reminder.note, "Påminnelse från Falsterboplan").filter { it.isNotBlank() }.joinToString("\n\n"))
                    put(CalendarContract.Events.DTSTART, start)
                    put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
                    put(CalendarContract.Events.HAS_ALARM, 1)
                    if (rule != null) {
                        // A repeating event is given a length, not an end.
                        put(CalendarContract.Events.RRULE, rule)
                        put(CalendarContract.Events.DURATION, "PT15M")
                    } else {
                        put(CalendarContract.Events.DTEND, start + 15 * 60_000)
                    }
                }
                val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, event) ?: error("Kalendern tog inte emot händelsen.")
                val eventId = ContentUris.parseId(uri)
                emails.forEach { alert ->
                    context.contentResolver.insert(
                        CalendarContract.Reminders.CONTENT_URI,
                        ContentValues().apply {
                            put(CalendarContract.Reminders.EVENT_ID, eventId)
                            put(CalendarContract.Reminders.MINUTES, alert.minutesBefore)
                            put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_EMAIL)
                        },
                    )
                }
                eventId
            }
            prefs(context).edit().putString("ids:${reminder.id}", created.joinToString(",")).apply()
            null
        }.getOrElse { "Kunde inte lägga in e-postpåminnelsen i kalendern: ${it.message}" }
    }
}
