package us.alumino.worktime.data

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

/**
 * A named place (Work, Home, ...). [minRssi] (dBm) is an optional match threshold.
 * [color] (ARGB) and [icon] (one Unicode symbol) style its chip; 0 / "" until
 * [LocationRepository] assigns them (see us.alumino.worktime.ui.LocationStyle).
 * An untracked location ([tracked] false) still matches scans and shows in the day's
 * slots, the log and the map, but its hours are left out of Today, History and the
 * day's hours cards.
 */
@Entity(tableName = "location")
data class Location(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val minRssi: Int?,
    val sortOrder: Int,
    @ColumnInfo(defaultValue = "0") val color: Int = 0,
    @ColumnInfo(defaultValue = "") val icon: String = "",
    @ColumnInfo(defaultValue = "1") val tracked: Boolean = true,
)

/** One designated BSSID (lowercase) of a location. */
@Entity(
    tableName = "location_bssid",
    primaryKeys = ["locationId", "bssid"],
    foreignKeys = [
        ForeignKey(
            entity = Location::class,
            parentColumns = ["id"],
            childColumns = ["locationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class LocationBssid(
    val locationId: Long,
    val bssid: String,
)

/**
 * A location matched by a scan event. [via] is "connected", "scan", or "legacy"
 * (backfilled from v1 data: [bssid] "" and [rssi] from the event).
 */
@Entity(
    tableName = "scan_match",
    primaryKeys = ["eventId", "locationId"],
    foreignKeys = [
        ForeignKey(
            entity = ScanEvent::class,
            parentColumns = ["id"],
            childColumns = ["eventId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = Location::class,
            parentColumns = ["id"],
            childColumns = ["locationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("locationId")],
)
data class ScanMatch(
    val eventId: Long,
    val locationId: Long,
    val bssid: String,
    val rssi: Int,
    val via: String,
    val ageMs: Long?,
)

data class LocationWithBssids(
    @Embedded val location: Location,
    @Relation(parentColumn = "id", entityColumn = "locationId")
    val bssids: List<LocationBssid>,
)
