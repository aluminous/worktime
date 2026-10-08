package us.alumino.worktime.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One scan attempt (or a skipped slot). [source] is e.g. "scan", "cached",
 * "connected", or "skipped:<reason>"; [ageMs] is the age of the freshest
 * matching scan result, when known.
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
)

/** Per-day first/last matched scan. Duration = lastMs - firstMs. */
data class DaySummary(
    val localDate: String,
    val firstMs: Long,
    val lastMs: Long,
    val matchedCount: Int,
)
