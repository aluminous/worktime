package us.alumino.worktime.schedule

import java.time.Instant
import java.time.ZoneId

/**
 * Hours worked at a location on one day, rounded to half hours: the first
 * matched scan rounds up to the next :00/:30, the last rounds down. Times are
 * *nominal* (the minute a scan was scheduled for), not when it finished, so a
 * 0-offset scan done at 09:00:12 still counts as 09:00. Rounding happens on
 * local time in [ZoneId] (half-hour and DST-safe).
 */
object WorkHours {
    private const val MINUTE_MS = 60_000L

    /** Nominal scan time: the minute the scan was scheduled for. */
    fun nominalMs(slotStartMs: Long, offsetMin: Int): Long = slotStartMs + offsetMin * MINUTE_MS

    /** [nominalMs] rounded up to a :00/:30 boundary (epoch ms). */
    fun startOf(nominalMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val floor = endOf(nominalMs, zone)
        if (floor == nominalMs) return nominalMs
        return Instant.ofEpochMilli(floor).atZone(zone).plusMinutes(30).toInstant().toEpochMilli()
    }

    /** [nominalMs] rounded down to a :00/:30 boundary. */
    fun endOf(nominalMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val t = Instant.ofEpochMilli(nominalMs).atZone(zone)
        return t.withMinute(t.minute / 30 * 30).withSecond(0).withNano(0).toInstant().toEpochMilli()
    }

    /** Rounded end − rounded start (break included), or 0 when negative. */
    fun spanMs(firstNominalMs: Long, lastNominalMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        (endOf(lastNominalMs, zone) - startOf(firstNominalMs, zone)).coerceAtLeast(0)

    /** Unpaid break assumed inside a [spanMs]: one hour once the span reaches nine hours. */
    fun breakMs(spanMs: Long): Long = if (spanMs >= BREAK_THRESHOLD_MS) BREAK_MS else 0L

    /** Hours worked: [spanMs] minus [breakMs]. */
    fun workedMs(firstNominalMs: Long, lastNominalMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        spanMs(firstNominalMs, lastNominalMs, zone).let { it - breakMs(it) }

    const val BREAK_THRESHOLD_MS = 9 * 3_600_000L
    const val BREAK_MS = 3_600_000L
}
