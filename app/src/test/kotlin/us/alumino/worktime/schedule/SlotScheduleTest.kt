package us.alumino.worktime.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class SlotScheduleTest {

    private val zone = ZoneId.of("America/Los_Angeles")

    private val defaultHours = SlotSchedule.DEFAULT_HOURS
    private val around = ScanPattern.AROUND.offsets // -1, 0, +1
    private val leading = ScanPattern.LEADING.offsets // -5, -1, 0

    // 2026-10-05 is a Monday.
    private fun at(date: String, h: Int, m: Int, s: Int = 0, z: ZoneId = zone): ZonedDateTime =
        LocalDate.parse(date).atTime(h, m, s).atZone(z)

    private fun assertNext(
        expected: ZonedDateTime,
        now: ZonedDateTime,
        hours: Set<Int> = defaultHours,
        offsets: List<Int> = around,
    ) = assertEquals(expected.toInstant(), SlotSchedule.nextAlarmTime(now, hours, offsets)?.toInstant())

    private fun assertNextSlot(
        expected: ZonedDateTime,
        now: ZonedDateTime,
        hours: Set<Int>,
        offsets: List<Int>,
    ) = assertEquals(expected.toInstant(), SlotSchedule.nextSlotStart(now, hours, offsets)?.toInstant())

    /** Counts alarms from [start] until the first alarm on or after [end]. */
    private fun countAlarms(start: ZonedDateTime, end: LocalDate, hours: Set<Int>, offsets: List<Int>): Int {
        var t = start
        var count = 0
        while (true) {
            t = SlotSchedule.nextAlarmTime(t, hours, offsets)!!
            if (t.toLocalDate() >= end) return count
            count++
        }
    }

    @Test fun calendarSanity() {
        assertEquals(DayOfWeek.MONDAY, LocalDate.parse("2026-10-05").dayOfWeek)
        assertEquals(DayOfWeek.SUNDAY, LocalDate.parse("2026-03-08").dayOfWeek)
        assertEquals(DayOfWeek.FRIDAY, LocalDate.parse("2026-03-27").dayOfWeek)
    }

    @Test fun patternsAreSortedAscending() {
        for (p in ScanPattern.entries) assertEquals(p.offsets.sorted(), p.offsets)
        assertEquals(ScanPattern.AROUND, ScanPattern.fromKey(null))
        assertEquals(ScanPattern.AROUND, ScanPattern.fromKey("bogus"))
        assertEquals(ScanPattern.LEADING, ScanPattern.fromKey("leading"))
    }

    // --- Default hours (8-22) and pattern (-1, 0, +1) ---

    @Test fun beforeFirstAlarm() = assertNext(at("2026-10-05", 7, 59), at("2026-10-05", 7, 30))

    @Test fun exactlyAtAlarmIsStrictlyAfter() =
        assertNext(at("2026-10-05", 8, 29), at("2026-10-05", 7, 59, 0))

    @Test fun midday() = assertNext(at("2026-10-07", 12, 29), at("2026-10-07", 12, 14))

    @Test fun lastSlotIsTwentyTwoThirty() =
        assertNext(at("2026-10-05", 22, 29), at("2026-10-05", 21, 59))

    @Test fun atLastAlarmGoesToNextDay() =
        assertNext(at("2026-10-06", 7, 59), at("2026-10-05", 22, 29))

    @Test fun fridayEveningGoesToMonday() =
        assertNext(at("2026-10-12", 7, 59), at("2026-10-09", 22, 29, 30))

    @Test fun saturdayGoesToMonday() =
        assertNext(at("2026-10-12", 7, 59), at("2026-10-10", 10, 0))

    @Test fun sundayLateGoesToMonday() =
        assertNext(at("2026-10-12", 7, 59), at("2026-10-11", 23, 0))

    @Test fun dstSpringForwardWeekend() {
        val next = SlotSchedule.nextAlarmTime(at("2026-03-08", 1, 30), defaultHours, around)!! // Sunday, PST
        assertEquals(LocalDate.parse("2026-03-09"), next.toLocalDate())
        assertEquals(7, next.hour)
        assertEquals(59, next.minute)
        assertEquals(ZoneOffset.ofHours(-7), next.offset) // PDT
        assertEquals(
            ZonedDateTime.of(2026, 3, 9, 14, 59, 0, 0, ZoneOffset.UTC).toInstant(),
            next.toInstant(),
        )
    }

    @Test fun slotStartIsAlarmPlusOneMinute() {
        val alarm = at("2026-10-05", 9, 29)
        val start = SlotSchedule.slotStartFor(alarm, around)
        assertEquals(at("2026-10-05", 9, 30), start)
        assertEquals(alarm, SlotSchedule.alarmTimeFor(start, around))
        assertTrue(SlotSchedule.isSlotStart(start, defaultHours))
        assertFalse(SlotSchedule.isSlotStart(alarm, defaultHours))
        assertTrue(SlotSchedule.isSlotStart(at("2026-10-05", 22, 30), defaultHours))
        assertFalse(SlotSchedule.isSlotStart(at("2026-10-05", 23, 0), defaultHours))
        assertFalse(SlotSchedule.isSlotStart(at("2026-10-10", 9, 30), defaultHours)) // Saturday
    }

    @Test fun thirtySlotsPerWeekday() {
        val starts = SlotSchedule.slotStartsOn(LocalDate.parse("2026-10-07"), zone, defaultHours)
        assertEquals(30, starts.size)
        assertEquals(at("2026-10-07", 8, 0), starts.first())
        assertEquals(at("2026-10-07", 22, 30), starts.last())
        assertEquals(0, SlotSchedule.slotStartsOn(LocalDate.parse("2026-10-10"), zone, defaultHours).size)
    }

    @Test fun walkingAWeekVisitsEveryAlarmOnce() =
        assertEquals(5 * 30, countAlarms(at("2026-10-04", 12, 0), LocalDate.parse("2026-10-10"), defaultHours, around))

    // --- Custom / empty hours ---

    @Test fun customHours() {
        val hours = setOf(13, 9)
        assertNext(at("2026-10-05", 8, 59), at("2026-10-05", 8, 0), hours)
        assertNext(at("2026-10-05", 9, 29), at("2026-10-05", 8, 59), hours)
        assertNext(at("2026-10-05", 12, 59), at("2026-10-05", 9, 29), hours)
        assertNext(at("2026-10-06", 8, 59), at("2026-10-05", 13, 29), hours)
        assertEquals(
            listOf(at("2026-10-05", 9, 0), at("2026-10-05", 9, 30), at("2026-10-05", 13, 0), at("2026-10-05", 13, 30)),
            SlotSchedule.slotStartsOn(LocalDate.parse("2026-10-05"), zone, hours),
        )
        assertEquals(5 * 4, countAlarms(at("2026-10-04", 12, 0), LocalDate.parse("2026-10-10"), hours, around))
    }

    @Test fun outOfRangeHoursAreIgnored() =
        assertEquals(2, SlotSchedule.slotTimes(setOf(-1, 5, 24)).size)

    @Test fun emptyHoursScheduleNothing() {
        assertNull(SlotSchedule.nextAlarmTime(at("2026-10-05", 8, 0), emptySet(), around))
        assertNull(SlotSchedule.nextSlotStart(at("2026-10-05", 8, 0), emptySet(), leading))
        assertTrue(SlotSchedule.slotStartsOn(LocalDate.parse("2026-10-05"), zone, emptySet()).isEmpty())
        assertFalse(SlotSchedule.isSlotStart(at("2026-10-05", 9, 0), emptySet()))
    }

    // --- -5, -1, 0 pattern ---

    @Test fun leadingPatternAlarmIsFiveMinutesBefore() {
        val alarm = SlotSchedule.alarmTimeFor(at("2026-10-05", 9, 30), leading)
        assertEquals(at("2026-10-05", 9, 25), alarm)
        assertEquals(at("2026-10-05", 9, 30), SlotSchedule.slotStartFor(alarm, leading))
        assertNext(at("2026-10-05", 7, 55), at("2026-10-05", 7, 0), offsets = leading)
        assertNext(at("2026-10-05", 8, 25), at("2026-10-05", 7, 55), offsets = leading)
        assertNext(at("2026-10-06", 7, 55), at("2026-10-05", 22, 25), offsets = leading)
        assertEquals(5 * 30, countAlarms(at("2026-10-04", 12, 0), LocalDate.parse("2026-10-10"), defaultHours, leading))
    }

    @Test fun midnightSlotAlarmFallsOnPreviousDay() {
        val hours = setOf(0)
        // Monday 00:00 slot -> alarm Sunday 23:55.
        assertNext(at("2026-10-11", 23, 55), at("2026-10-11", 23, 0), hours, leading)
        assertNextSlot(at("2026-10-12", 0, 0), at("2026-10-11", 23, 0), hours, leading)
        // Then Monday 00:30 (alarm 00:25).
        assertNext(at("2026-10-12", 0, 25), at("2026-10-11", 23, 55), hours, leading)
        // Friday 00:00 slot -> alarm Thursday 23:55.
        assertNextSlot(at("2026-10-09", 0, 0), at("2026-10-08", 23, 0), hours, leading)
        // Friday 23:55 would be Saturday 00:00's alarm: no such slot; next is Sunday 23:55.
        assertNext(at("2026-10-11", 23, 55), at("2026-10-09", 1, 0), hours, leading)
        // Walking Sunday noon -> Saturday sees exactly 5 x 2 alarms, the first on Sunday.
        assertEquals(
            5 * 2,
            countAlarms(at("2026-10-11", 12, 0), LocalDate.parse("2026-10-17"), hours, leading),
        )
    }

    // --- DST on a workday (Israel springs forward Friday 2026-03-27, 02:00 -> 03:00) ---

    private val jerusalem = ZoneId.of("Asia/Jerusalem")

    @Test fun dstGapSlotsCollapse() {
        // 02:00 and 02:30 don't exist; they shift to 03:00/03:30 and merge with those slots.
        val starts = SlotSchedule.slotStartsOn(LocalDate.parse("2026-03-27"), jerusalem, setOf(2, 3))
        assertEquals(listOf(at("2026-03-27", 3, 0, z = jerusalem), at("2026-03-27", 3, 30, z = jerusalem)), starts)
        assertEquals(ZoneOffset.ofHours(3), starts.first().offset)
    }

    @Test fun dstAlarmIsElapsedMinutesBeforeSlot() {
        // Slot 03:00 IDT (= 00:00 UTC); alarm 5 real minutes earlier = 23:55 UTC = 01:55 IST.
        val now = at("2026-03-27", 1, 0, z = jerusalem)
        val alarm = SlotSchedule.nextAlarmTime(now, setOf(3), leading)!!
        assertEquals(ZonedDateTime.of(2026, 3, 26, 23, 55, 0, 0, ZoneOffset.UTC).toInstant(), alarm.toInstant())
        assertEquals(1, alarm.hour)
        assertEquals(55, alarm.minute)
        assertNextSlot(at("2026-03-27", 3, 0, z = jerusalem), now, setOf(3), leading)
    }
}
