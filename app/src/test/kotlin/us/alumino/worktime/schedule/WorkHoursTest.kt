package us.alumino.worktime.schedule

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class WorkHoursTest {

    private val zone = ZoneId.of("Europe/Berlin")

    private fun at(h: Int, m: Int, s: Int = 0, date: String = "2026-10-05"): Long =
        LocalDate.parse(date).atTime(h, m, s).atZone(zone).toInstant().toEpochMilli()

    private fun start(ms: Long) = WorkHours.startOf(ms, zone)
    private fun end(ms: Long) = WorkHours.endOf(ms, zone)

    @Test fun nominalIsSlotPlusOffset() {
        assertEquals(at(8, 59), WorkHours.nominalMs(at(9, 0), -1))
        assertEquals(at(9, 0), WorkHours.nominalMs(at(9, 0), 0))
        assertEquals(at(9, 32), WorkHours.nominalMs(at(9, 30), 2))
    }

    @Test fun startRoundsUp() {
        assertEquals(at(9, 0), start(at(9, 0)))
        assertEquals(at(9, 30), start(at(9, 1)))
        assertEquals(at(9, 0), start(at(8, 59)))
        assertEquals(at(10, 0), start(at(9, 31)))
    }

    @Test fun endRoundsDown() {
        assertEquals(at(19, 0), end(at(19, 0)))
        assertEquals(at(19, 0), end(at(19, 29)))
        assertEquals(at(19, 30), end(at(19, 31)))
    }

    @Test fun exactBoundaryIsKept() {
        assertEquals(at(9, 30), start(at(9, 30)))
        assertEquals(at(9, 30), end(at(9, 30)))
        // One millisecond past the boundary already rounds up.
        assertEquals(at(10, 0), start(at(9, 30) + 1))
        assertEquals(at(9, 30), end(at(9, 59, 59) + 999))
    }

    @Test fun roundedSpan() {
        assertEquals(10 * 3_600_000L, WorkHours.spanMs(at(8, 59), at(19, 1), zone)) // 09:00 – 19:00
        assertEquals(9 * 3_600_000L + 1_800_000L, WorkHours.spanMs(at(9, 1), at(19, 0), zone)) // 09:30 – 19:00
    }

    @Test fun breakPerFourHoursOfWork() {
        val h = 3_600_000L
        val m = 60_000L
        assertEquals(0L, WorkHours.breakMs(3 * h))
        assertEquals(0L, WorkHours.breakMs(4 * h))
        assertEquals(15 * m, WorkHours.breakMs(4 * h + 15 * m)) // 4h work, break under way
        assertEquals(30 * m, WorkHours.breakMs(4 * h + 30 * m)) // 4h work + 30m
        assertEquals(30 * m, WorkHours.breakMs(8 * h + 30 * m)) // 8h work + 30m
        assertEquals(45 * m, WorkHours.breakMs(8 * h + 45 * m))
        assertEquals(h, WorkHours.breakMs(9 * h)) // 8h work + 1h
        assertEquals(h, WorkHours.breakMs(10 * h + 30 * m)) // 9h 30m work + 1h
        assertEquals(90 * m, WorkHours.breakMs(13 * h + 30 * m)) // 12h work + 1h 30m
        // 08:30 – 19:00 = 10h 30m span -> 9h 30m worked.
        assertEquals(9 * h + 30 * m, WorkHours.workedMs(at(8, 30), at(19, 0), zone))
        // 09:00 – 17:30 = 8h 30m span -> 8h worked.
        assertEquals(8 * h, WorkHours.workedMs(at(9, 0), at(17, 30), zone))
    }

    @Test fun singleMatchIsZero() {
        assertEquals(0L, WorkHours.workedMs(at(9, 1), at(9, 1), zone)) // 09:30 > 09:00 -> 0
        assertEquals(0L, WorkHours.workedMs(at(9, 0), at(9, 0), zone))
    }

    @Test fun explicitInstantsInFixedZone() {
        // 2026-10-05 is CEST (UTC+2): 07:01Z = 09:01 local -> 09:30 local = 07:30Z.
        val first = ZonedDateTime.of(2026, 10, 5, 7, 1, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val last = ZonedDateTime.of(2026, 10, 5, 16, 59, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(ZonedDateTime.of(2026, 10, 5, 7, 30, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli(), start(first))
        assertEquals(ZonedDateTime.of(2026, 10, 5, 16, 30, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli(), end(last))
        assertEquals(9 * 3_600_000L, WorkHours.spanMs(first, last, zone))
    }

    @Test fun halfHourOffsetZoneRoundsOnLocalTime() {
        // India is UTC+5:30: local 09:10 = 03:40Z rounds up to local 09:30 = 04:00Z.
        val kolkata = ZoneId.of("Asia/Kolkata")
        val ms = ZonedDateTime.of(2026, 10, 5, 3, 40, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2026, 10, 5, 4, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli(),
            WorkHours.startOf(ms, kolkata),
        )
    }

    @Test fun dstFallBackDayCountsRealHours() {
        // Berlin falls back 2026-10-25 03:00 CEST -> 02:00 CET: 01:00 – 05:00 local is 5 real hours.
        val first = at(0, 59, date = "2026-10-25")
        val last = at(5, 1, date = "2026-10-25")
        assertEquals(5 * 3_600_000L, WorkHours.spanMs(first, last, zone))
    }
}
