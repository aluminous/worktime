package us.alumino.worktime.ui

import us.alumino.worktime.schedule.WorkHours
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Display formatting helpers (system zone, default locale). */
object Format {
    private val dayFmt = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault())
    private val hmFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
    private val nextFmt = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.getDefault())
    private val logFmt = DateTimeFormatter.ofPattern("MMM d HH:mm:ss", Locale.getDefault())
    private val hmsFmt = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.getDefault())

    private fun zoned(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())

    /** "2026-10-08" -> "Thu, Oct 8" (falls back to the raw string if unparsable). */
    fun day(localDate: String): String =
        runCatching { LocalDate.parse(localDate).format(dayFmt) }.getOrDefault(localDate)

    /** Epoch ms -> "Thu, Oct 8". */
    fun day(ms: Long): String = zoned(ms).format(dayFmt)

    /** "08:00" */
    fun hm(ms: Long): String = zoned(ms).format(hmFmt)

    /** "12:29:03" */
    fun hms(ms: Long): String = zoned(ms).format(hmsFmt)

    /** "08:00 – 17:30" (en dash). */
    fun range(firstMs: Long, lastMs: Long): String = "${hm(firstMs)} – ${hm(lastMs)}"

    /** "1 slot" / "19 slots". */
    fun slots(n: Int): String = if (n == 1) "1 slot" else "$n slots"

    /** "Seen in 41 of 120 slots", or "Seen in 1 slot" when [total] is 0 (unknown). */
    fun seen(slots: Int, total: Int): String =
        if (total > 0) "Seen in $slots of $total slots" else "Seen in ${slots(slots)}"

    /** "last Tue 18:30" */
    fun lastSeen(ms: Long): String = "last ${zoned(ms).format(nextFmt)}"

    /** "1 BSSID" / "2 BSSIDs". */
    fun bssids(n: Int): String = if (n == 1) "1 BSSID" else "$n BSSIDs"

    /** "Work −50 dBm" for one location match. */
    fun match(name: String, rssi: Int): String = "$name ${dbm(rssi)}"

    /** "Mon 12:29", or "none" when null. */
    fun next(ms: Long?): String = ms?.let { zoned(it).format(nextFmt) } ?: "none"

    /** "Oct 8 12:29:03" */
    fun logTime(ms: Long): String = zoned(ms).format(logFmt)

    /** "9h 30m", "8h", "45m", or "—" when the span is zero/negative. */
    fun duration(ms: Long): String {
        if (ms <= 0) return "—"
        val totalMin = ms / 60_000
        val h = totalMin / 60
        val m = totalMin % 60
        return when {
            h == 0L -> "${m}m"
            m == 0L -> "${h}h"
            else -> "${h}h ${m}m"
        }
    }

    /** "8h 10m", or "9h 30m (+ 1h break)" once a break is deducted (see [WorkHours.breakMs]). */
    fun worked(spanMs: Long): String {
        val brk = WorkHours.breakMs(spanMs)
        val net = duration(spanMs - brk)
        return if (brk > 0) "$net (+ ${duration(brk)} break)" else net
    }

    /** "−62 dBm" (typographic minus). */
    fun dbm(rssi: Int): String = "${signed(rssi, plus = false)} dBm"

    /** "−62 dBm · nearby" (shown next to [SignalBars]). */
    fun dbmProximity(rssi: Int): String = "${dbm(rssi)} · ${Proximity.of(rssi).label}"

    /** "Work −50 dBm (same room)": text-only form for inline lists of matches. */
    fun matchProximity(name: String, rssi: Int): String = "${match(name, rssi)} (${Proximity.of(rssi).label})"

    /** "1013.2 hPa" (one decimal). */
    fun hpa(pressure: Float): String = String.format(Locale.getDefault(), "%.1f hPa", pressure)

    /** "2.4 GHz" / "5 GHz" / "6 GHz" by centre frequency, "?" otherwise (incl. 0 = unknown). */
    fun band(frequencyMhz: Int): String = when (frequencyMhz) {
        in 2400..2500 -> "2.4 GHz"
        in 5150..5900 -> "5 GHz"
        in 5925..7125 -> "6 GHz"
        else -> "?"
    }

    /** "5 GHz · 80 MHz", "5 GHz" without a width, or null when nothing is known. */
    fun bandWidth(frequencyMhz: Int, channelWidthMhz: Int): String? = when {
        frequencyMhz == 0 && channelWidthMhz == 0 -> null
        channelWidthMhz == 0 -> band(frequencyMhz)
        else -> "${band(frequencyMhz)} · $channelWidthMhz MHz"
    }

    /** "512 B", "3.4 KB", "1.4 MB" (1024-based, one decimal from KB up). */
    fun bytes(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f KB", n / 1024.0)
        else -> String.format(Locale.getDefault(), "%.1f MB", n / (1024.0 * 1024.0))
    }

    /** Signed integer with typographic minus: "−1", "0", "+1" (plus optional). */
    fun signed(n: Int, plus: Boolean = true): String = when {
        n < 0 -> "−${-n}"
        n > 0 && plus -> "+$n"
        else -> "$n"
    }
}
