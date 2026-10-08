package us.alumino.worktime.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ScanEvent::class, Location::class, LocationBssid::class, ScanMatch::class],
    version = 2,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun scanEventDao(): ScanEventDao
    abstract fun locationDao(): LocationDao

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

        fun build(ctx: Context): AppDatabase =
            Room.databaseBuilder(ctx.applicationContext, AppDatabase::class.java, "worktime.db")
                .addMigrations(MIGRATION_1_2)
                .build()

        private const val SQL_CREATE_LOCATION =
            "CREATE TABLE IF NOT EXISTS `location` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `minRssi` INTEGER, `sortOrder` INTEGER NOT NULL)"
        private const val SQL_CREATE_LOCATION_BSSID =
            "CREATE TABLE IF NOT EXISTS `location_bssid` (`locationId` INTEGER NOT NULL, `bssid` TEXT NOT NULL, PRIMARY KEY(`locationId`, `bssid`), FOREIGN KEY(`locationId`) REFERENCES `location`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        private const val SQL_CREATE_SCAN_MATCH =
            "CREATE TABLE IF NOT EXISTS `scan_match` (`eventId` INTEGER NOT NULL, `locationId` INTEGER NOT NULL, `bssid` TEXT NOT NULL, `rssi` INTEGER NOT NULL, `via` TEXT NOT NULL, `ageMs` INTEGER, PRIMARY KEY(`eventId`, `locationId`), FOREIGN KEY(`eventId`) REFERENCES `scan_event`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`locationId`) REFERENCES `location`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        private const val SQL_INDEX_SCAN_MATCH_LOCATION =
            "CREATE INDEX IF NOT EXISTS `index_scan_match_locationId` ON `scan_match` (`locationId`)"
    }
}
