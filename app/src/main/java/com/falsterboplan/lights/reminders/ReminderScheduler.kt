package com.falsterboplan.lights.reminders

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.falsterboplan.lights.MainActivity
import com.falsterboplan.lights.R
import com.falsterboplan.lights.auth.Auth
import com.falsterboplan.lights.data.HubJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** "Remind me again in ten minutes", kept on this phone only. */
@Serializable
data class Snooze(val reminderId: Long, val occurrence: Long, val at: Long, val alarm: Boolean)

/**
 * Turns reminders into alerts on this phone. One alarm is always set for the next moment anything
 * is due; when it goes off, everything that has come due since the last check is shown and the
 * alarm is set again. Reminders that are only for someone else are ignored.
 */
object ReminderScheduler {
    const val ACTION_FIRE = "com.falsterboplan.lights.REMINDER_FIRE"
    const val ACTION_DONE = "com.falsterboplan.lights.REMINDER_DONE"
    const val ACTION_SNOOZE = "com.falsterboplan.lights.REMINDER_SNOOZE"
    const val EXTRA_ID = "reminder"
    const val EXTRA_OCCURRENCE = "occurrence"
    const val EXTRA_ALARM = "alarm"
    const val EXTRA_NOTIFICATION = "notification"

    private const val CHANNEL = "reminders"
    private const val CHANNEL_ALARM = "reminder_alarms"
    private const val SNOOZE_MS = 10 * 60_000L

    /** Alerts older than this when the phone gets round to them (it was off, say) are dropped. */
    private const val STALE_MS = 6 * 60 * 60_000L

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("reminderAlarm", Context.MODE_PRIVATE)

    private fun snoozes(context: Context): List<Snooze> =
        prefs(context).getString("snoozes", null)?.let { runCatching { HubJson.decodeFromString<List<Snooze>>(it) }.getOrNull() }.orEmpty()

    private fun saveSnoozes(context: Context, list: List<Snooze>) =
        prefs(context).edit().putString("snoozes", HubJson.encodeToString(list)).apply()

    private fun mine(context: Context): List<Reminder> {
        val me = Auth.email(context)
        return Reminders.cached(context).filter { it.isFor(me) }
    }

    /** Where checking has got to; starts at "now" so that nothing from the past fires on first use. */
    private fun checkedUntil(context: Context): Long {
        val prefs = prefs(context)
        val saved = prefs.getLong("checked", 0)
        if (saved > 0) return saved
        val now = System.currentTimeMillis()
        prefs.edit().putLong("checked", now).apply()
        return now
    }

    /** Sets the one alarm for the next thing due. Call whenever reminders change. */
    fun reschedule(context: Context) {
        val app = context.applicationContext
        val zone = ZoneId.systemDefault()
        val from = checkedUntil(app)
        val next = (mine(app).mapNotNull { it.nextAlertAfter(from, zone) } + snoozes(app).map { it.at }).minOrNull()
        val alarms = app.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(
            app, 0, Intent(app, ReminderReceiver::class.java).setAction(ACTION_FIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (next == null) {
            alarms.cancel(intent)
            return
        }
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
    }

    /** Shows everything that has come due since the last check, then sets the next alarm. */
    fun fire(context: Context) {
        val app = context.applicationContext
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val from = checkedUntil(app)
        val reminders = mine(app)

        reminders.flatMap { it.dueBetween(from, now, zone) }
            // Not for alerts that were already in the past when the reminder was made.
            .filter { it.at > it.reminder.id && now - it.at < STALE_MS }
            .groupBy { it.reminder.id to it.occurrence }
            .forEach { (_, due) -> notify(app, due.first().reminder, due.first().occurrence, alarm = due.any { it.alert.method == AlertMethod.ALARM }) }

        val (ripe, waiting) = snoozes(app).partition { it.at <= now }
        ripe.forEach { snooze ->
            reminders.firstOrNull { it.id == snooze.reminderId && it.doneThrough < snooze.occurrence }
                ?.let { notify(app, it, snooze.occurrence, snooze.alarm) }
        }
        saveSnoozes(app, waiting)

        prefs(app).edit().putLong("checked", now).apply()
        reschedule(app)
    }

    /** After a reminder is added or edited here: alerts already in the past should not go off now. */
    fun skipPast(context: Context) {
        prefs(context).edit().putLong("checked", System.currentTimeMillis()).apply()
    }

    /**
     * Registers the two kinds of reminder notification with Android. Done when the app starts, not
     * first when a reminder fires, so that the app and its categories show up in the phone's
     * notification settings from the beginning.
     */
    fun ensureChannels(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Påminnelser", NotificationManager.IMPORTANCE_HIGH))
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALARM, "Påminnelser med larm", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
                )
                enableVibration(true)
            },
        )
    }

    /** Whether a reminder could actually be shown right now. */
    fun canNotify(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    private fun notificationId(reminderId: Long, occurrence: Long) = (reminderId xor occurrence).hashCode()

    private fun notify(context: Context, reminder: Reminder, occurrence: Long, alarm: Boolean) {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!granted) return
        ensureChannels(context)
        val manager = NotificationManagerCompat.from(context)
        val id = notificationId(reminder.id, occurrence)
        fun action(name: String): PendingIntent = PendingIntent.getBroadcast(
            context,
            id + name.hashCode(),
            Intent(context, ReminderReceiver::class.java).setAction(name)
                .putExtra(EXTRA_ID, reminder.id).putExtra(EXTRA_OCCURRENCE, occurrence)
                .putExtra(EXTRA_ALARM, alarm).putExtra(EXTRA_NOTIFICATION, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            context, 3,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_REMINDERS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val now = System.currentTimeMillis()
        val text = listOf(whenText(occurrence, now, ZoneId.systemDefault()), reminder.note).filter { it.isNotBlank() }.joinToString(" · ")
        val notification = NotificationCompat.Builder(context, if (alarm) CHANNEL_ALARM else CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(reminder.title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(if (alarm) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(0, "Klar", action(ACTION_DONE))
            .addAction(0, "Påminn om 10 min", action(ACTION_SNOOZE))
            .build()
        // An alarm keeps sounding until it is answered.
        if (alarm) notification.flags = notification.flags or android.app.Notification.FLAG_INSISTENT
        manager.notify(id, notification)
    }

    internal fun done(context: Context, reminderId: Long, occurrence: Long) {
        Reminders.change(context) { list -> list.map { if (it.id == reminderId && it.doneThrough < occurrence) it.copy(doneThrough = occurrence) else it } }
    }

    internal fun snooze(context: Context, reminderId: Long, occurrence: Long, alarm: Boolean) {
        saveSnoozes(context, snoozes(context) + Snooze(reminderId, occurrence, System.currentTimeMillis() + SNOOZE_MS, alarm))
        reschedule(context)
    }

    /** Fetches the shared list every half hour, so reminders added by someone else get their alarms here. */
    fun keepInSync(context: Context) {
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            "reminder-sync",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ReminderSyncWorker>(30, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build(),
        )
    }
}

class ReminderSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        withContext(Dispatchers.IO) { runCatching { Reminders.refreshNow(applicationContext) } }
        ReminderScheduler.reschedule(applicationContext)
        return Result.success()
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val id = intent.getLongExtra(ReminderScheduler.EXTRA_ID, 0)
        val occurrence = intent.getLongExtra(ReminderScheduler.EXTRA_OCCURRENCE, 0)
        fun dismiss() = NotificationManagerCompat.from(app).cancel(intent.getIntExtra(ReminderScheduler.EXTRA_NOTIFICATION, 0))
        when (intent.action) {
            ReminderScheduler.ACTION_FIRE -> ReminderScheduler.fire(app)
            // Alarms don't survive a reboot.
            // ... or an update of the app.
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> ReminderScheduler.fire(app)
            ReminderScheduler.ACTION_DONE -> {
                dismiss()
                ReminderScheduler.done(app, id, occurrence)
            }
            ReminderScheduler.ACTION_SNOOZE -> {
                dismiss()
                ReminderScheduler.snooze(app, id, occurrence, intent.getBooleanExtra(ReminderScheduler.EXTRA_ALARM, false))
            }
        }
    }
}
