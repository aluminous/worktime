package us.alumino.worktime.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ScanEvent::class, Location::class, LocationBssid::class, ScanMatch::class, Sighting::class,
        NodeAgg::class, PairAgg::class],
    version = 7,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun scanEventDao(): ScanEventDao
    abstract fun locationDao(): LocationDao
    abstract fun sightingDao(): SightingDao
    abstract fun dataStatsDao(): DataStatsDao
    abstract fun aggregateDao(): AggregateDao

    companion object {
        /**
         * v1 -> v2: adds named locations. Only creates the tables; the "Work"
         * location and its backfilled matches come from LocationRepository.ensureSeeded
         * (it needs the legacy SharedPreferences). SQL mirrors Room's generated schema.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(SQL_CREATE_LOCATION)
                db.execSQL(SQL_CREATE_LOCATION_BSSID)
                db.execSQL(SQL_CREATE_SCAN_MATCH)
                db.execSQL(SQL_INDEX_SCAN_MATCH_LOCATION)
            }
        }

        /** v2 -> v3: adds the rolling bssid_sighting table. SQL mirrors Room's generated schema. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(SQL_CREATE_BSSID_SIGHTING)
                db.execSQL(SQL_INDEX_BSSID_SIGHTING_BSSID)
            }
        }

        /**
         * v3 -> v4: location colour and icon. Existing rows get 0 / "" here and a
         * random palette colour and the default icon from LocationRepository.ensureSeeded.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `location` ADD COLUMN `color` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `location` ADD COLUMN `icon` TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v4 -> v5: per-location "Track time" switch; existing locations stay tracked. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `location` ADD COLUMN `tracked` INTEGER NOT NULL DEFAULT 1")
            }
        }

        /**
         * v5 -> v6: barometric pressure per scan (null = no barometer / no reading)
         * and band info per sighting (0 = unknown, i.e. recorded before v6).
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `scan_event` ADD COLUMN `pressureHpa` REAL")
                db.execSQL("ALTER TABLE `bssid_sighting` ADD COLUMN `frequencyMhz` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `bssid_sighting` ADD COLUMN `channelWidthMhz` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v6 -> v7: the map's long-term aggregates. Created empty; App.onCreate backfills
         * them from bssid_sighting once (Prefs.aggregatesSeeded).
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(SQL_CREATE_BSSID_NODE)
                db.execSQL(SQL_CREATE_BSSID_PAIR)
            }
        }

        fun build(ctx: Context): AppDatabase =
            Room.databaseBuilder(ctx.applicationContext, AppDatabase::class.java, "worktime.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
                    MIGRATION_6_7)
                .build()

        private const val SQL_CREATE_LOCATION =
            "CREATE TABLE IF NOT EXISTS `location` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `minRssi` INTEGER, `sortOrder` INTEGER NOT NULL)"
        private const val SQL_CREATE_LOCATION_BSSID =
            "CREATE TABLE IF NOT EXISTS `location_bssid` (`locationId` INTEGER NOT NULL, `bssid` TEXT NOT NULL, PRIMARY KEY(`locationId`, `bssid`), FOREIGN KEY(`locationId`) REFERENCES `location`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        private const val SQL_CREATE_SCAN_MATCH =
            "CREATE TABLE IF NOT EXISTS `scan_match` (`eventId` INTEGER NOT NULL, `locationId` INTEGER NOT NULL, `bssid` TEXT NOT NULL, `rssi` INTEGER NOT NULL, `via` TEXT NOT NULL, `ageMs` INTEGER, PRIMARY KEY(`eventId`, `locationId`), FOREIGN KEY(`eventId`) REFERENCES `scan_event`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`locationId`) REFERENCES `location`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        private const val SQL_INDEX_SCAN_MATCH_LOCATION =
            "CREATE INDEX IF NOT EXISTS `index_scan_match_locationId` ON `scan_match` (`locationId`)"
        private const val SQL_CREATE_BSSID_SIGHTING =
            "CREATE TABLE IF NOT EXISTS `bssid_sighting` (`eventId` INTEGER NOT NULL, `bssid` TEXT NOT NULL, `ssid` TEXT NOT NULL, `rssi` INTEGER NOT NULL, `ageMs` INTEGER NOT NULL, PRIMARY KEY(`eventId`, `bssid`), FOREIGN KEY(`eventId`) REFERENCES `scan_event`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        private const val SQL_CREATE_BSSID_NODE =
            "CREATE TABLE IF NOT EXISTS `bssid_node` (`bssid` TEXT NOT NULL, `ssid` TEXT NOT NULL, `scans` INTEGER NOT NULL, `firstSeenMs` INTEGER NOT NULL, `lastSeenMs` INTEGER NOT NULL, `bestRssi` INTEGER NOT NULL, `frequencyMhz` INTEGER NOT NULL, `channelWidthMhz` INTEGER NOT NULL, PRIMARY KEY(`bssid`))"
        private const val SQL_CREATE_BSSID_PAIR =
            "CREATE TABLE IF NOT EXISTS `bssid_pair` (`a` TEXT NOT NULL, `b` TEXT NOT NULL, `count` INTEGER NOT NULL, `bound1` REAL NOT NULL, `bound2` REAL NOT NULL, `sameBandCount` INTEGER NOT NULL, `deltaSumDb` REAL NOT NULL, `lastSeenMs` INTEGER NOT NULL, PRIMARY KEY(`a`, `b`))"
        private const val SQL_INDEX_BSSID_SIGHTING_BSSID =
            "CREATE INDEX IF NOT EXISTS `index_bssid_sighting_bssid` ON `bssid_sighting` (`bssid`)"
    }
}
