package no.noteng.cano.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TripEntity::class, ItemEntity::class, DayPlanEntity::class, DayPlanItemEntity::class,
        MemberEntity::class, VoteEntity::class, OutboxEntity::class, PhotoEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class CanoDatabase : RoomDatabase() {
    abstract fun trips(): TripDao
    abstract fun items(): ItemDao
    abstract fun dayPlans(): DayPlanDao
    abstract fun sharing(): SharingDao
    abstract fun syncState(): SyncStateDao
    abstract fun photos(): PhotoDao

    companion object {
        /** v2: sharing columns and the members, votes and outbox tables. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                listOf(
                    "ALTER TABLE trips ADD COLUMN shareId TEXT",
                    "ALTER TABLE trips ADD COLUMN shareSecret TEXT",
                    "ALTER TABLE trips ADD COLUMN memberSeed TEXT",
                    "ALTER TABLE trips ADD COLUMN memberId TEXT",
                    "ALTER TABLE trips ADD COLUMN myName TEXT",
                    "ALTER TABLE trips ADD COLUMN syncSeq INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE trips ADD COLUMN lastSnapshotSeq INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE trips ADD COLUMN shareExpiresAt INTEGER",
                    "ALTER TABLE trips ADD COLUMN lastSyncAt INTEGER",
                    "ALTER TABLE trips ADD COLUMN syncError TEXT",
                    "ALTER TABLE trips ADD COLUMN clock INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE trips ADD COLUMN hlc INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE items ADD COLUMN hlc INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE day_plans ADD COLUMN hlc INTEGER NOT NULL DEFAULT 0",
                    "CREATE TABLE IF NOT EXISTS members (tripId TEXT NOT NULL, memberId TEXT NOT NULL, " +
                        "name TEXT NOT NULL, hlc INTEGER NOT NULL, PRIMARY KEY(tripId, memberId))",
                    "CREATE TABLE IF NOT EXISTS votes (tripId TEXT NOT NULL, itemId TEXT NOT NULL, memberId TEXT NOT NULL, " +
                        "status TEXT NOT NULL, hlc INTEGER NOT NULL, PRIMARY KEY(tripId, itemId, memberId))",
                    "CREATE INDEX IF NOT EXISTS index_votes_tripId ON votes (tripId)",
                    "CREATE TABLE IF NOT EXISTS outbox (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "tripId TEXT NOT NULL, kind TEXT NOT NULL, op TEXT NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS index_outbox_tripId ON outbox (tripId)",
                ).forEach(db::execSQL)
            }
        }

        /** v3: photos. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `photos` (`id` TEXT NOT NULL, `tripId` TEXT NOT NULL, " +
                        "`itemId` TEXT NOT NULL, `author` TEXT, `file` TEXT, `blobId` TEXT, `uploaded` INTEGER NOT NULL, " +
                        "`width` INTEGER NOT NULL, `height` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, " +
                        "`deleted` INTEGER NOT NULL, `hlc` INTEGER NOT NULL, PRIMARY KEY(`id`), " +
                        "FOREIGN KEY(`tripId`) REFERENCES `trips`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_photos_tripId` ON `photos` (`tripId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_photos_itemId` ON `photos` (`itemId`)")
            }
        }

        fun create(context: Context): CanoDatabase =
            Room.databaseBuilder(context, CanoDatabase::class.java, "cano.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
    }
}
