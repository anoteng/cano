package no.noteng.cano.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [TripEntity::class, ItemEntity::class, DayPlanEntity::class, DayPlanItemEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class CanoDatabase : RoomDatabase() {
    abstract fun trips(): TripDao
    abstract fun items(): ItemDao
    abstract fun dayPlans(): DayPlanDao

    companion object {
        fun create(context: Context): CanoDatabase =
            Room.databaseBuilder(context, CanoDatabase::class.java, "cano.db").build()
    }
}
