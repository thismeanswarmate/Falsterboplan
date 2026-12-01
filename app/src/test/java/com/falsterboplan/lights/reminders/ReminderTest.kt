package com.falsterboplan.lights.reminders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class ReminderTest {
    private val zone = ZoneId.of("Europe/Stockholm")
    private fun at(y: Int, m: Int, d: Int, h: Int = 8, min: Int = 0) = LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant().toEpochMilli()
    private fun show(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime().toString()
    private fun Reminder.first(n: Int) = occurrences(zone).take(n).map(::show).toList()
    private fun reminder(start: Long, repeat: Repeat = Repeat(), alerts: List<Alert> = listOf(Alert())) = Reminder(1, "Test", at = start, repeat = repeat, alerts = alerts)

    @Test
    fun oneOffHappensOnceAndIsFinishedWhenDone() {
        val r = reminder(at(2026, 12, 1))
        assertEquals(listOf("2026-12-01T08:00"), r.first(5))
        assertFalse(r.finished(zone))
        assertTrue(r.done(zone).finished(zone))
    }

    @Test
    fun dailyKeepsItsClockTimeAcrossDaylightSaving() {
        // Sweden goes to summer time on 28 March 2027.
        val r = reminder(at(2027, 3, 27), Repeat(RepeatUnit.DAY))
        assertEquals(listOf("2027-03-27T08:00", "2027-03-28T08:00", "2027-03-29T08:00"), r.first(3))
    }

    @Test
    fun weeklyOnChosenWeekdaysStartsFromTheStartDate() {
        // Tuesday 1 Dec 2026, repeating Mondays and Thursdays every second week.
        val r = reminder(at(2026, 12, 1), Repeat(RepeatUnit.WEEK, every = 2, weekdays = listOf(4, 1)))
        assertEquals(listOf("2026-12-03T08:00", "2026-12-14T08:00", "2026-12-17T08:00", "2026-12-28T08:00"), r.first(4))
        // With no weekdays chosen it is the start's own weekday.
        assertEquals(listOf("2026-12-01T08:00", "2026-12-08T08:00"), reminder(at(2026, 12, 1), Repeat(RepeatUnit.WEEK)).first(2))
    }

    @Test
    fun monthlyOnThe31stUsesTheLastDayOfShorterMonths() {
        val r = reminder(at(2027, 1, 31), Repeat(RepeatUnit.MONTH))
        assertEquals(listOf("2027-01-31T08:00", "2027-02-28T08:00", "2027-03-31T08:00", "2027-04-30T08:00"), r.first(4))
        assertEquals(listOf("2024-02-29T08:00", "2025-02-28T08:00"), reminder(at(2024, 2, 29), Repeat(RepeatUnit.YEAR)).first(2))
    }

    @Test
    fun repeatsEndAfterACountOrOnADate() {
        assertEquals(3, reminder(at(2026, 12, 1), Repeat(RepeatUnit.DAY, count = 3)).occurrences(zone).count())
        val until = reminder(at(2026, 12, 1), Repeat(RepeatUnit.DAY, until = at(2026, 12, 4, 23, 59)))
        assertEquals("2026-12-04T08:00", show(until.occurrences(zone).last()))
    }

    @Test
    fun tickingOffARepeatMovesToTheNextTime() {
        var r = reminder(at(2026, 12, 1), Repeat(RepeatUnit.WEEK, count = 2))
        assertEquals("2026-12-01T08:00", show(r.pending(zone)!!))
        r = r.done(zone)
        assertEquals("2026-12-08T08:00", show(r.pending(zone)!!))
        r = r.done(zone)
        assertNull(r.pending(zone))
        assertTrue(r.finished(zone))
    }

    @Test
    fun alertsFireBeforeTheTimeAndNotForDoneOccurrences() {
        val r = reminder(
            at(2026, 12, 1, 18),
            Repeat(RepeatUnit.DAY),
            listOf(Alert(AlertMethod.NOTIFICATION, 0), Alert(AlertMethod.ALARM, 60), Alert(AlertMethod.EMAIL, 1440)),
        )
        val due = r.dueBetween(at(2026, 12, 1, 12), at(2026, 12, 2, 17, 30), zone).map { show(it.at) + " " + it.alert.method }
        // E-mail is Google Calendar's job, so it never shows up here.
        assertEquals(listOf("2026-12-01T18:00 NOTIFICATION", "2026-12-01T17:00 ALARM", "2026-12-02T17:00 ALARM"), due)
        assertEquals("2026-12-01T17:00", show(r.nextAlertAfter(at(2026, 12, 1, 12), zone)!!))

        // Today's occurrence ticked off early: nothing more today, tomorrow's hour-before is next.
        val done = r.done(zone)
        assertEquals("2026-12-02T17:00", show(done.nextAlertAfter(at(2026, 12, 1, 12), zone)!!))
        assertNull(reminder(at(2026, 12, 1)).done(zone).nextAlertAfter(0, zone))
    }

    @Test
    fun repeatsBecomeCalendarRules() {
        assertNull(Repeat().toRRule())
        assertEquals("FREQ=DAILY", Repeat(RepeatUnit.DAY).toRRule())
        assertEquals("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,TH", Repeat(RepeatUnit.WEEK, 2, listOf(4, 1)).toRRule())
        assertEquals("FREQ=MONTHLY;COUNT=6", Repeat(RepeatUnit.MONTH, count = 6).toRRule())
        assertEquals("FREQ=YEARLY;UNTIL=20271231T225900Z", Repeat(RepeatUnit.YEAR, until = at(2027, 12, 31, 23, 59)).toRRule())
    }

    @Test
    fun householdRemindersAreForEveryoneAndPersonalOnesForOne() {
        val r = reminder(at(2026, 12, 1))
        assertTrue(r.isFor("a@example.com"))
        assertTrue(r.copy(onlyFor = "A@example.com").isFor("a@example.com"))
        assertFalse(r.copy(onlyFor = "a@example.com").isFor("b@example.com"))
    }

    @Test
    fun repeatsAndTimesReadNaturallyInSwedish() {
        val tuesday = at(2026, 12, 1)
        assertEquals("Upprepas inte", repeatText(Repeat(), tuesday, zone))
        assertEquals("Varje dag", repeatText(Repeat(RepeatUnit.DAY), tuesday, zone))
        assertEquals("Var 3:e dag", repeatText(Repeat(RepeatUnit.DAY, 3), tuesday, zone))
        assertEquals("Varje vecka på tisdag", repeatText(Repeat(RepeatUnit.WEEK), tuesday, zone))
        assertEquals("Varje vardag", repeatText(Repeat(RepeatUnit.WEEK, weekdays = listOf(1, 2, 3, 4, 5)), tuesday, zone))
        assertEquals("Varannan vecka på måndag, torsdag", repeatText(Repeat(RepeatUnit.WEEK, 2, listOf(4, 1)), tuesday, zone))
        assertEquals("Varje månad den 1, 6 gånger", repeatText(Repeat(RepeatUnit.MONTH, count = 6), tuesday, zone))
        assertEquals("Vartannat år den 1 december", repeatText(Repeat(RepeatUnit.YEAR, 2), tuesday, zone))

        val now = at(2026, 12, 1, 12)
        assertEquals("Idag 18:00", whenText(at(2026, 12, 1, 18), now, zone))
        assertEquals("I morgon 08:00", whenText(at(2026, 12, 2), now, zone))
        assertEquals("Notis vid tidpunkten", alertText(Alert()))
        assertEquals("Larm 1 h före", alertText(Alert(AlertMethod.ALARM, 60)))
        assertEquals("E-post 1 dag före", alertText(Alert(AlertMethod.EMAIL, 1440)))
        assertEquals("1 vecka före", offsetText(10080))
    }

    @Test
    fun severalTimesADay() {
        // Starts at noon, also due at 08:00 and 18:00, every day.
        val r = reminder(at(2026, 12, 1, 12), Repeat(RepeatUnit.DAY, extraTimes = listOf(18 * 60, 8 * 60)))
        assertEquals(
            // 08:00 on the first day is before the start, so it begins the day after.
            listOf("2026-12-01T12:00", "2026-12-01T18:00", "2026-12-02T08:00", "2026-12-02T12:00", "2026-12-02T18:00"),
            r.first(5),
        )
        assertEquals(listOf(480, 720, 1080), r.timesOfDay(zone))
        assertEquals("Varje dag, kl. 08:00, 12:00 och 18:00", repeatText(r.repeat, r.at, zone))

        // Ticking one off moves to the next time the same day, not the next day.
        assertEquals("2026-12-01T18:00", show(r.done(zone).pending(zone)!!))

        // "3 times" means three days, each with all its times.
        val three = reminder(at(2026, 12, 1, 8), Repeat(RepeatUnit.DAY, count = 3, extraTimes = listOf(20 * 60)))
        assertEquals(6, three.occurrences(zone).count())
        assertEquals("2026-12-03T20:00", show(three.occurrences(zone).last()))

        // Only on Mondays and Thursdays, twice each of those days.
        val weekly = reminder(at(2026, 12, 3, 9), Repeat(RepeatUnit.WEEK, weekdays = listOf(1, 4), extraTimes = listOf(21 * 60)))
        assertEquals(listOf("2026-12-03T09:00", "2026-12-03T21:00", "2026-12-07T09:00", "2026-12-07T21:00"), weekly.first(4))

        // Without a repeat it is several times on the one day.
        val once = reminder(at(2026, 12, 1, 8), Repeat(extraTimes = listOf(14 * 60)))
        assertEquals(listOf("2026-12-01T08:00", "2026-12-01T14:00"), once.first(5))
        assertEquals("Upprepas inte, kl. 08:00 och 14:00", repeatText(once.repeat, once.at, zone))

        // Each time gets its own alert.
        val due = r.dueBetween(at(2026, 12, 2, 0), at(2026, 12, 2, 23), zone).map { show(it.at) }
        assertEquals(listOf("2026-12-02T08:00", "2026-12-02T12:00", "2026-12-02T18:00"), due)
    }
}
