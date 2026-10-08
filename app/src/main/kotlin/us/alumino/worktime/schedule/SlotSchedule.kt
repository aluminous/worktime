package us.alumino.worktime.schedule

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Pure slot math (no Android). For each selected hour H (0-23) there are slots
 * at H:00 and H:30, Monday-Friday (the weekday rule applies to the slot's date).
 * The service scans at each of a [ScanPattern]'s offsets (minutes relative to
 * the slot start); the slot's alarm fires at the first scan, slot start +
 * min(offsets), which can fall on the previous day (00:00 slot, -5 min).
 * Defaults: hours 8-22 (30 slots per day), offsets -1, 0, +1.
 */
object SlotSchedule {

    /** Default scan hours: slots 08:00 through 22:30. */
    val DEFAULT_HOURS: Set<Int> = (8..22).toSet()

    fun isWorkday(date: LocalDate): Boolean =
        date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY

    /** Slot start times of a workday for [hours], ascending. Out-of-range hours are ignored. */
    fun slotTimes(hours: Set<Int>): List<LocalTime> =
        hours.filter { it in 0..23 }.sorted()
            .flatMap { listOf(LocalTime.of(it, 0), LocalTime.of(it, 30)) }

    /**
     * Slot start instants on [date] in [zone]; empty on weekends. DST-safe: a
     * slot in a spring-forward gap shifts forward and is dropped if it then
     * coincides with another slot.
     */
    fun slotStartsOn(date: LocalDate, zone: ZoneId, hours: Set<Int>): List<ZonedDateTime> =
        if (!isWorkday(date)) emptyList()
        else slotTimes(hours).map { date.atTime(it).atZone(zone) }.distinctBy { it.toInstant() }

    /** Alarm (= first scan) for [slotStart]: slot start + min([offsets]) minutes. */
    fun alarmTimeFor(slotStart: ZonedDateTime, offsets: List<Int>): ZonedDateTime =
        slotStart.plusMinutes(offsets.min().toLong())

    /** Inverse of [alarmTimeFor] for the same [offsets]. */
    fun slotStartFor(alarm: ZonedDateTime, offsets: List<Int>): ZonedDateTime =
        alarm.minusMinutes(offsets.min().toLong())

    /**
     * Start of the slot whose alarm is the smallest one strictly after [now],
     * in [now]'s zone; null if [hours] selects no slots.
     */
    fun nextSlotStart(now: ZonedDateTime, hours: Set<Int>, offsets: List<Int>): ZonedDateTime? {
        if (slotTimes(hours).isEmpty()) return null
        // A slot's alarm may fall on the day before the slot (or after, for positive
        // offsets), so look from yesterday; 9 more days always include a workday.
        val today = now.toLocalDate()
        return (-1L..8L)
            .flatMap { slotStartsOn(today.plusDays(it), now.zone, hours) }
            .filter { alarmTimeFor(it, offsets).isAfter(now) }
            .minByOrNull { alarmTimeFor(it, offsets).toInstant() }
    }

    /** Smallest alarm time strictly after [now], or null if [hours] selects no slots. */
    fun nextAlarmTime(now: ZonedDateTime, hours: Set<Int>, offsets: List<Int>): ZonedDateTime? =
        nextSlotStart(now, hours, offsets)?.let { alarmTimeFor(it, offsets) }

    /** True if [zdt] is exactly (to the second) a slot start on a workday for [hours]. */
    fun isSlotStart(zdt: ZonedDateTime, hours: Set<Int>): Boolean =
        isWorkday(zdt.toLocalDate()) &&
            zdt.toLocalTime().withNano(0) == zdt.toLocalTime() &&
            zdt.toLocalTime() in slotTimes(hours)
}
