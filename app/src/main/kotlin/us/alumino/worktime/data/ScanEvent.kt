package us.alumino.worktime.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Relation

/**
 * One scan attempt (or a skipped slot). [source] is e.g. "scan", "cached",
 * "connected", or "skipped:<reason>" (a "+connected" suffix means at least one
 * location matched via the connected AP). [matched] is true if any location
 * matched; [rssi] / [ageMs] are those of the strongest match. [pressureHpa] is
 * the barometer reading taken alongside the scan (null if none).
 */
@Entity(tableName = "scan_event")
data class ScanEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val slotStartMs: Long,
    val offsetMin: Int,
    val scannedAtMs: Long,
    /** ISO yyyy-MM-dd in the device's zone at scan time. */
    val localDate: String,
    val matched: Boolean,
    val rssi: Int?,
    val source: String,
    val resultCount: Int,
    val ageMs: Long?,
    val pressureHpa: Float? = null,
)

/** A scan event with the per-location matches it produced (empty if none). */
data class EventWithMatches(
    @Embedded val event: ScanEvent,
    @Relation(parentColumn = "id", entityColumn = "eventId")
    val matches: List<ScanMatch>,
)

/**
 * Per-day, per-location first/last matched scan. [firstMs] / [lastMs] are when
 * the scans ran; [firstNominalMs] / [lastNominalMs] are the minutes they were
 * scheduled for (input to [us.alumino.worktime.schedule.WorkHours]);
 * [slotCount] = number of distinct slots with a match for that location.
 * [color] / [icon] are the location's chip style.
 */
data class DayLocationSummary(
    val localDate: String,
    val locationId: Long,
    val name: String,
    val color: Int,
    val icon: String,
    val firstMs: Long,
    val lastMs: Long,
    val firstNominalMs: Long,
    val lastNominalMs: Long,
    val slotCount: Int,
)
