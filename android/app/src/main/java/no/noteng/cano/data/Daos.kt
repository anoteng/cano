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

    @Query("SELECT * FROM trips WHERE shareId IS NOT NULL AND deleted = 0")
    suspend fun shared(): List<TripEntity>

    @Query("SELECT * FROM trips WHERE shareId = :shareId LIMIT 1")
    suspend fun byShareId(shareId: String): TripEntity?

    @Query("SELECT myName FROM trips WHERE myName IS NOT NULL ORDER BY updatedAt DESC LIMIT 1")
    suspend fun lastName(): String?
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

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun get(id: String): ItemEntity?

    @Upsert
    suspend fun upsert(item: ItemEntity)

    @Query(
        "SELECT tripId, COUNT(*) AS total, " +
            "SUM(CASE WHEN status IN ('DONE', 'AGAIN') THEN 1 ELSE 0 END) AS done, " +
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

    @Query("SELECT * FROM day_plans WHERE id = :id")
    suspend fun get(id: String): DayPlanEntity?

    @Query("SELECT itemId FROM day_plan_items WHERE planId = :planId ORDER BY position")
    suspend fun itemIds(planId: String): List<String>

    @Upsert
    suspend fun upsert(plan: DayPlanEntity)

    @Query("DELETE FROM day_plan_items WHERE planId = :planId")
    suspend fun clearItems(planId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItems(items: List<DayPlanItemEntity>)

    @Query("SELECT * FROM day_plan_items WHERE planId IN (SELECT id FROM day_plans WHERE tripId = :tripId) ORDER BY planId, position")
    fun observeLinks(tripId: String): Flow<List<DayPlanItemEntity>>
}

@Dao
interface SharingDao {
    @Query("SELECT * FROM members WHERE tripId = :tripId ORDER BY name")
    fun observeMembers(tripId: String): Flow<List<MemberEntity>>

    @Query("SELECT * FROM members WHERE tripId = :tripId")
    suspend fun members(tripId: String): List<MemberEntity>

    @Query("SELECT * FROM members WHERE tripId = :tripId AND memberId = :memberId")
    suspend fun member(tripId: String, memberId: String): MemberEntity?

    @Upsert
    suspend fun upsertMember(member: MemberEntity)

    @Query("SELECT * FROM votes WHERE tripId = :tripId")
    fun observeVotes(tripId: String): Flow<List<VoteEntity>>

    @Query("SELECT * FROM votes WHERE tripId = :tripId")
    suspend fun votes(tripId: String): List<VoteEntity>

    @Query("SELECT * FROM votes WHERE tripId = :tripId AND itemId = :itemId AND memberId = :memberId")
    suspend fun vote(tripId: String, itemId: String, memberId: String): VoteEntity?

    @Upsert
    suspend fun upsertVote(vote: VoteEntity)

    @Insert
    suspend fun enqueue(op: OutboxEntity)

    @Query("SELECT * FROM outbox WHERE tripId = :tripId ORDER BY id LIMIT 200")
    suspend fun pending(tripId: String): List<OutboxEntity>

    @Query("DELETE FROM outbox WHERE id IN (:ids)")
    suspend fun sent(ids: List<Long>)

    @Query("DELETE FROM outbox WHERE tripId = :tripId")
    suspend fun clearOutbox(tripId: String)

    @Query("DELETE FROM members WHERE tripId = :tripId")
    suspend fun clearMembers(tripId: String)

    @Query("DELETE FROM votes WHERE tripId = :tripId")
    suspend fun clearVotes(tripId: String)
}

/** Narrow updates of the sync columns, so syncing never overwrites user changes to a trip. */
@Dao
interface SyncStateDao {
    @Query("UPDATE trips SET clock = MAX(clock, :clock) WHERE id = :id")
    suspend fun bumpClock(id: String, clock: Long)

    @Query("UPDATE trips SET syncSeq = :seq, lastSnapshotSeq = MAX(lastSnapshotSeq, :snapshotSeq), shareExpiresAt = :expiresAt, lastSyncAt = :now, syncError = NULL WHERE id = :id")
    suspend fun synced(id: String, seq: Long, snapshotSeq: Long, expiresAt: Long, now: Long)

    @Query("UPDATE trips SET syncError = :error, lastSyncAt = :now WHERE id = :id")
    suspend fun failed(id: String, error: String?, now: Long)

    @Query("UPDATE trips SET shareId = :shareId, shareSecret = :secret, memberSeed = :seed, memberId = :memberId, myName = :name, syncSeq = 0, lastSnapshotSeq = 0, syncError = NULL, shareExpiresAt = NULL WHERE id = :id")
    suspend fun setShare(id: String, shareId: String?, secret: String?, seed: String?, memberId: String?, name: String?)

    @Query("UPDATE trips SET myName = :name WHERE id = :id")
    suspend fun setName(id: String, name: String)

    @Query("UPDATE trips SET hlc = :hlc WHERE id = :id AND hlc = 0")
    suspend fun stampTrip(id: String, hlc: Long)

    @Query("UPDATE items SET hlc = :hlc WHERE tripId = :tripId AND hlc = 0")
    suspend fun stampItems(tripId: String, hlc: Long)

    @Query("UPDATE day_plans SET hlc = :hlc WHERE tripId = :tripId AND hlc = 0")
    suspend fun stampPlans(tripId: String, hlc: Long)

    @Query("UPDATE items SET hlc = :hlc WHERE id IN (:ids)")
    suspend fun setItemHlc(ids: List<String>, hlc: Long)

    @Query("UPDATE day_plans SET hlc = :hlc WHERE id IN (:ids)")
    suspend fun setPlanHlc(ids: List<String>, hlc: Long)

    @Query("UPDATE trips SET hlc = :hlc WHERE id = :id")
    suspend fun setTripHlc(id: String, hlc: Long)
}

@Dao
interface PhotoDao {
    @Query("SELECT * FROM photos WHERE itemId = :itemId AND deleted = 0 ORDER BY createdAt")
    fun observeForItem(itemId: String): Flow<List<PhotoEntity>>

    @Query("SELECT * FROM photos WHERE tripId = :tripId AND deleted = 0 AND file IS NOT NULL ORDER BY createdAt")
    fun observeForTrip(tripId: String): Flow<List<PhotoEntity>>

    @Query("SELECT * FROM photos WHERE tripId = :tripId")
    suspend fun allForTrip(tripId: String): List<PhotoEntity>

    @Query("SELECT * FROM photos WHERE id = :id")
    suspend fun get(id: String): PhotoEntity?

    @Upsert
    suspend fun upsert(photo: PhotoEntity)

    @Query("SELECT * FROM photos WHERE tripId = :tripId AND blobId IS NOT NULL AND uploaded = 0 AND file IS NOT NULL AND deleted = 0")
    suspend fun pendingUploads(tripId: String): List<PhotoEntity>

    @Query("SELECT * FROM photos WHERE tripId = :tripId AND blobId IS NOT NULL AND file IS NULL AND deleted = 0 LIMIT :limit")
    suspend fun pendingDownloads(tripId: String, limit: Int): List<PhotoEntity>

    @Query("UPDATE photos SET uploaded = 1 WHERE id = :id")
    suspend fun setUploaded(id: String)

    @Query("UPDATE photos SET file = :file WHERE id = :id")
    suspend fun setFile(id: String, file: String)
}
