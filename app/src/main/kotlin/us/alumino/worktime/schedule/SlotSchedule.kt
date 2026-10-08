package us.alumino.worktime.schedule

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Pure slot math (no Android). Slots start at hh:00 and hh:30 from 08:00
 * through 22:00 inclusive, Monday-Friday (29 per day). Each slot's alarm fires
 * one minute before the slot start; the service then scans at [OFFSETS]
 * minutes relative to the slot start.
 */
object SlotSchedule {

    /** Scan offsets in minutes relative to the slot start. */
    val OFFSETS: List<Int> = listOf(-1, 0, 1)

    private const val FIRST_SLOT_MIN = 8 * 60
    private const val LAST_SLOT_MIN = 22 * 60

    /** Slot start times of a workday, ascending. */
    val SLOT_TIMES: List<LocalTime> =
        (FIRST_SLOT_MIN..LAST_SLOT_MIN step 30).map { LocalTime.of(it / 60, it % 60) }

    /** Alarm times (slot start - 1 min) of a workday, ascending. */
    val ALARM_TIMES: List<LocalTime> = SLOT_TIMES.map { it.minusMinutes(1) }

    fun isWorkday(date: LocalDate): Boolean =
        date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY

    /** All alarm instants on [date] in [zone]; empty on weekends. DST-safe. */
    fun alarmTimesOn(date: LocalDate, zone: ZoneId): List<ZonedDateTime> =
        if (!isWorkday(date)) emptyList() else ALARM_TIMES.map { date.atTime(it).atZone(zone) }

    /** Smallest alarm time strictly after [now], in [now]'s zone. */
    fun nextAlarmTime(now: ZonedDateTime): ZonedDateTime {
        var date = now.toLocalDate()
        // A full week always contains a workday; 8 days covers any starting point.
        repeat(8) {
            for (candidate in alarmTimesOn(date, now.zone)) {
                if (candidate.isAfter(now)) return candidate
            }
            date = date.plusDays(1)
        }
        error("no alarm time found after $now")
    }

    fun slotStartFor(alarm: ZonedDateTime): ZonedDateTime = alarm.plusMinutes(1)

    /** True if [zdt] is exactly (to the second) a slot start on a workday. */
    fun isSlotStart(zdt: ZonedDateTime): Boolean =
        isWorkday(zdt.toLocalDate()) &&
            zdt.toLocalTime().withNano(0) == zdt.toLocalTime() &&
            zdt.toLocalTime() in SLOT_TIMES
}
