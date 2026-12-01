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

    /** Removes the calendar event this phone made for the reminder, if any. */
    fun remove(context: Context, reminderId: Long) {
        val key = reminderId.toString()
        val eventId = prefs(context).getLong(key, -1)
        if (eventId < 0) return
        if (allowed(context)) {
            runCatching { context.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId), null, null) }
        }
        prefs(context).edit().remove(key).apply()
    }

    /**
     * Makes the calendar event match [reminder]: replaces any earlier one, and creates a new one if
     * the reminder has e-mail alerts. Returns a message to show if that could not be done.
     */
    fun sync(context: Context, reminder: Reminder, zone: ZoneId = ZoneId.systemDefault()): String? {
        remove(context, reminder.id)
        val emails = reminder.alerts.filter { it.method == AlertMethod.EMAIL }
        if (emails.isEmpty()) return null
        if (!allowed(context)) return "E-post kräver att appen får lägga in händelser i din kalender."
        val calendar = primaryCalendar(context) ?: return "Hittar ingen Google-kalender på mobilen att skicka e-post från."
        return runCatching {
            val rule = reminder.repeat.toRRule()
            val event = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendar)
                put(CalendarContract.Events.TITLE, reminder.title)
                put(CalendarContract.Events.DESCRIPTION, listOf(reminder.note, "Påminnelse från Falsterboplan").filter { it.isNotBlank() }.joinToString("\n\n"))
                put(CalendarContract.Events.DTSTART, reminder.at)
                put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
                put(CalendarContract.Events.HAS_ALARM, 1)
                if (rule != null) {
                    // A repeating event is given a length, not an end.
                    put(CalendarContract.Events.RRULE, rule)
                    put(CalendarContract.Events.DURATION, "PT15M")
                } else {
                    put(CalendarContract.Events.DTEND, reminder.at + 15 * 60_000)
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
            prefs(context).edit().putLong(reminder.id.toString(), eventId).apply()
            null
        }.getOrElse { "Kunde inte lägga in e-postpåminnelsen i kalendern: ${it.message}" }
    }
}
