package us.alumino.worktime.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * One network seen by a service scan (every result, not just designated BSSIDs).
 * [bssid] is lowercase; [ssid] is "" for hidden networks; [ageMs] is the result's
 * age at scan time (cached results can be minutes old). Kept for [Sightings.WINDOW_DAYS].
 */
@Entity(
    tableName = "bssid_sighting",
    primaryKeys = ["eventId", "bssid"],
    foreignKeys = [
        ForeignKey(
            entity = ScanEvent::class,
            parentColumns = ["id"],
            childColumns = ["eventId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("bssid")],
)
data class Sighting(
    val eventId: Long,
    val bssid: String,
    val ssid: String,
    val rssi: Int,
    val ageMs: Long,
)
