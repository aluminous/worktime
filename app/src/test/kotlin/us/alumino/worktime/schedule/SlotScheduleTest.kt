package us.alumino.worktime.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class SlotScheduleTest {

    private val zone = ZoneId.of("America/Los_Angeles")

    // 2026-10-05 is a Monday.
    private fun at(date: String, h: Int, m: Int, s: Int = 0): ZonedDateTime =
        LocalDate.parse(date).atTime(h, m, s).atZone(zone)

    private fun assertNext(expected: ZonedDateTime, now: ZonedDateTime) =
        assertEquals(expected.toInstant(), SlotSchedule.nextAlarmTime(now).toInstant())

    @Test fun calendarSanity() {
        assertEquals(DayOfWeek.MONDAY, LocalDate.parse("2026-10-05").dayOfWeek)
        assertEquals(DayOfWeek.SUNDAY, LocalDate.parse("2026-03-08").dayOfWeek)
    }

    @Test fun beforeFirstAlarm() = assertNext(at("2026-10-05", 7, 59), at("2026-10-05", 7, 30))

    @Test fun exactlyAtAlarmIsStrictlyAfter() =
        assertNext(at("2026-10-05", 8, 29), at("2026-10-05", 7, 59, 0))

    @Test fun midday() = assertNext(at("2026-10-07", 12, 29), at("2026-10-07", 12, 14))

    @Test fun justBeforeLastAlarm() =
        assertNext(at("2026-10-05", 21, 59), at("2026-10-05", 21, 58, 59))

    @Test fun atLastAlarmGoesToNextDay() =
        assertNext(at("2026-10-06", 7, 59), at("2026-10-05", 21, 59))

    @Test fun fridayEveningGoesToMonday() =
        assertNext(at("2026-10-12", 7, 59), at("2026-10-09", 21, 59, 30))

    @Test fun saturdayGoesToMonday() =
        assertNext(at("2026-10-12", 7, 59), at("2026-10-10", 10, 0))

    @Test fun sundayLateGoesToMonday() =
        assertNext(at("2026-10-12", 7, 59), at("2026-10-11", 23, 0))

    @Test fun dstSpringForwardWeekend() {
        val next = SlotSchedule.nextAlarmTime(at("2026-03-08", 1, 30)) // Sunday, PST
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
        assertEquals(at("2026-10-05", 9, 30), SlotSchedule.slotStartFor(alarm))
        assertTrue(SlotSchedule.isSlotStart(SlotSchedule.slotStartFor(alarm)))
        assertFalse(SlotSchedule.isSlotStart(alarm))
    }

    @Test fun twentyNineAlarmsPerWeekday() {
        val times = SlotSchedule.alarmTimesOn(LocalDate.parse("2026-10-07"), zone)
        assertEquals(29, times.size)
        assertEquals(at("2026-10-07", 7, 59), times.first())
        assertEquals(at("2026-10-07", 21, 59), times.last())
        assertEquals(0, SlotSchedule.alarmTimesOn(LocalDate.parse("2026-10-10"), zone).size)
    }

    @Test fun walkingAWeekVisitsEveryAlarmOnce() {
        var t = at("2026-10-04", 12, 0) // Sunday
        var count = 0
        while (true) {
            t = SlotSchedule.nextAlarmTime(t)
            if (t.toLocalDate() >= LocalDate.parse("2026-10-10")) break
            count++
        }
        assertEquals(5 * 29, count)
    }
}
