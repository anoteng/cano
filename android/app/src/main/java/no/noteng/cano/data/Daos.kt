package no.noteng.cano.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface TripDao {
    @Query("SELECT * FROM trips WHERE deleted = 0 ORDER BY pinned DESC, status, COALESCE(startDate, '9999'), title")
    fun observeAll(): Flow<List<TripEntity>>

    @Query("SELECT * FROM trips WHERE id = :id")
    fun observe(id: String): Flow<TripEntity?>

    @Query("SELECT * FROM trips WHERE id = :id")
    suspend fun get(id: String): TripEntity?

    @Upsert
    suspend fun upsert(trip: TripEntity)

    @Query("UPDATE trips SET pinned = 0, updatedAt = :now WHERE pinned = 1")
    suspend fun clearPinned(now: Long)

    @Transaction
    suspend fun pin(id: String, now: Long) {
        clearPinned(now)
        setPinned(id, true, now)
    }

    @Query("UPDATE trips SET pinned = :pinned, updatedAt = :now WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean, now: Long)

    @Query("UPDATE trips SET status = :status, pinned = CASE WHEN :status = 'ARCHIVED' THEN 0 ELSE pinned END, updatedAt = :now WHERE id = :id")
    suspend fun setStatus(id: String, status: TripStatus, now: Long)

    @Query("UPDATE trips SET deleted = 1, pinned = 0, updatedAt = :now WHERE id = :id")
    suspend fun softDelete(id: String, now: Long)

    @Query("SELECT id FROM trips WHERE pinned = 1 AND deleted = 0 LIMIT 1")
    suspend fun pinnedId(): String?
}

data class ItemCount(val tripId: String, val total: Int, val done: Int, val want: Int)

@Dao
interface ItemDao {
    @Query("SELECT * FROM items WHERE tripId = :tripId AND deleted = 0 ORDER BY COALESCE(rank, 9999), title")
    fun observeForTrip(tripId: String): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE tripId = :tripId")
    suspend fun allForTrip(tripId: String): List<ItemEntity>

    @Query("SELECT * FROM items WHERE id = :id")
    fun observe(id: String): Flow<ItemEntity?>

    @Query(
        "SELECT tripId, COUNT(*) AS total, " +
            "SUM(CASE WHEN status = 'DONE' THEN 1 ELSE 0 END) AS done, " +
            "SUM(CASE WHEN status = 'WANT' THEN 1 ELSE 0 END) AS want " +
            "FROM items WHERE deleted = 0 GROUP BY tripId"
    )
    fun observeCounts(): Flow<List<ItemCount>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(items: List<ItemEntity>)

    @Update
    suspend fun updateAll(items: List<ItemEntity>)

    @Query("UPDATE items SET status = :status, updatedAt = :now WHERE id = :id")
    suspend fun setStatus(id: String, status: ItemStatus, now: Long)

    @Query("UPDATE items SET userNote = :note, updatedAt = :now WHERE id = :id")
    suspend fun setNote(id: String, note: String?, now: Long)
}

@Dao
interface DayPlanDao {
    @Query("SELECT * FROM day_plans WHERE tripId = :tripId AND deleted = 0 ORDER BY suggested, COALESCE(date, '9999'), title")
    fun observeForTrip(tripId: String): Flow<List<DayPlanEntity>>

    @Query("SELECT * FROM day_plans WHERE tripId = :tripId")
    suspend fun allForTrip(tripId: String): List<DayPlanEntity>

    @Upsert
    suspend fun upsert(plan: DayPlanEntity)

    @Query("DELETE FROM day_plan_items WHERE planId = :planId")
    suspend fun clearItems(planId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItems(items: List<DayPlanItemEntity>)

    @Query("SELECT * FROM day_plan_items WHERE planId IN (SELECT id FROM day_plans WHERE tripId = :tripId) ORDER BY planId, position")
    fun observeLinks(tripId: String): Flow<List<DayPlanItemEntity>>
}
