package us.alumino.worktime.schedule

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ScanPatternTest {

    @Test fun labels() {
        assertEquals("−1m, 0m, +1m", ScanPattern.AROUND.label)
        assertEquals("−2m, 0m, +2m", ScanPattern.WIDE.label)
        assertEquals("−5m, −1m, 0m", ScanPattern.LEADING.label)
    }

    @Test fun keysAreUnique() =
        assertEquals(ScanPattern.entries.size, ScanPattern.entries.map { it.key }.toSet().size)

    @Test fun fromKey() {
        for (p in ScanPattern.entries) assertEquals(p, ScanPattern.fromKey(p.key))
        assertEquals(ScanPattern.DEFAULT, ScanPattern.fromKey(null))
        assertEquals(ScanPattern.DEFAULT, ScanPattern.fromKey("bogus"))
        assertEquals(ScanPattern.AROUND, ScanPattern.DEFAULT)
    }

    @Test fun wideAlarmIsTwoMinutesBefore() {
        val start = ZonedDateTime.of(2026, 10, 5, 9, 30, 0, 0, ZoneId.of("Europe/Berlin"))
        assertEquals(start.minusMinutes(2), SlotSchedule.alarmTimeFor(start, ScanPattern.WIDE.offsets))
    }
}
