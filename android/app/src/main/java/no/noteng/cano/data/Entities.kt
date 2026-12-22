package no.noteng.cano.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/* All rows carry a UUID, updatedAt and a soft-delete flag, so an optional sync server
 * can be added later without changing the model. Content from the AI ("shared") is kept
 * apart from the user's own fields (status, note, plans). */

enum class TripStatus { PLANNING, ACTIVE, ARCHIVED }
enum class TripKind { HOLIDAY, LOCAL }
/** AGAIN = done and worth doing again: stays in the list. DONE and NO go to the archive. */
enum class ItemStatus {
    NONE, WANT, MAYBE, AGAIN, DONE, NO;

    val archived: Boolean get() = this == DONE || this == NO
}

@Entity(tableName = "trips")
data class TripEntity(
    @PrimaryKey val id: String,
    val title: String,
    val destination: String? = null,
    val kind: TripKind = TripKind.HOLIDAY,
    val language: String? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val summary: String? = null,
    /** JSON of the trip block from the last import (bases, criteria, notes, sources). */
    val metaJson: String? = null,
    val activeBaseId: String? = null,
    val status: TripStatus = TripStatus.PLANNING,
    val pinned: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
    // Sharing (null when the trip is only on this phone).
    val shareId: String? = null,
    /** The link fragment: write secret, or read secret + write public key. */
    val shareSecret: String? = null,
    /** Ed25519 seed of this phone's member key for the trip (base64url). */
    val memberSeed: String? = null,
    val memberId: String? = null,
    val myName: String? = null,
    @ColumnInfo(defaultValue = "0") val syncSeq: Long = 0,
    @ColumnInfo(defaultValue = "0") val lastSnapshotSeq: Long = 0,
    val shareExpiresAt: Long? = null,
    val lastSyncAt: Long? = null,
    val syncError: String? = null,
    /** Highest clock seen on this trip (hybrid logical clock). */
    @ColumnInfo(defaultValue = "0") val clock: Long = 0,
    /** Clock of the last change to the shared trip fields. */
    @ColumnInfo(defaultValue = "0") val hlc: Long = 0,
)

@Entity(
    tableName = "items",
    foreignKeys = [ForeignKey(
        entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("tripId"), Index(value = ["tripId", "sourceId"], unique = true)],
)
data class ItemEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    /** The id from the import format (slug); used to merge re-imports. */
    val sourceId: String,
    val title: String,
    val subtitle: String? = null,
    val category: String = "other",
    val region: String? = null,
    val rank: Int? = null,
    val summary: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    /** Full ItemDto as JSON: description, facts, tips, links and so on. */
    val dataJson: String,
    // User fields: never overwritten by an import.
    val status: ItemStatus = ItemStatus.NONE,
    val userNote: String? = null,
    val userRating: Int? = null,
    /** Set when the user moved the pin; imports then keep the user's coordinates. */
    val locationEdited: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
    @ColumnInfo(defaultValue = "0") val hlc: Long = 0,
)

@Entity(
    tableName = "day_plans",
    foreignKeys = [ForeignKey(
        entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("tripId")],
)
data class DayPlanEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    /** Id from the import format, for suggested plans. */
    val sourceId: String? = null,
    val title: String,
    /** ISO date when the plan is placed on a day; null for suggestions not yet used. */
    val date: String? = null,
    val suggested: Boolean = false,
    val weekday: String? = null,
    val drive: String? = null,
    val walking: String? = null,
    val note: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
    @ColumnInfo(defaultValue = "0") val hlc: Long = 0,
)

@Entity(
    tableName = "day_plan_items",
    primaryKeys = ["planId", "itemId"],
    foreignKeys = [
        ForeignKey(entity = DayPlanEntity::class, parentColumns = ["id"], childColumns = ["planId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = ItemEntity::class, parentColumns = ["id"], childColumns = ["itemId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("itemId")],
)
data class DayPlanItemEntity(
    val planId: String,
    val itemId: String,
    val position: Int,
)

@Entity(tableName = "members", primaryKeys = ["tripId", "memberId"])
data class MemberEntity(
    val tripId: String,
    val memberId: String,
    val name: String,
    val hlc: Long,
)

@Entity(tableName = "votes", primaryKeys = ["tripId", "itemId", "memberId"], indices = [Index("tripId")])
data class VoteEntity(
    val tripId: String,
    val itemId: String,
    val memberId: String,
    val status: ItemStatus,
    val hlc: Long,
)

/** Signed operations waiting to be sent to the relay. */
@Entity(tableName = "outbox", indices = [Index("tripId")])
data class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: String,
    val kind: String,
    /** JSON of SignedOp; encrypted when sent. */
    val op: String,
)

/** A photo of an item: taken on this phone, or from another member of a shared trip.
 *  The file is a downscaled JPEG in filesDir/photos without EXIF (no location). */
@Entity(
    tableName = "photos",
    foreignKeys = [ForeignKey(
        entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("tripId"), Index("itemId")],
)
data class PhotoEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val itemId: String,
    /** Member id of who added it; null while the trip is only on this phone. */
    val author: String? = null,
    /** File name in filesDir/photos; null until a shared photo is downloaded. */
    val file: String? = null,
    /** Id of the encrypted copy on the relay, for shared trips. */
    val blobId: String? = null,
    val uploaded: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val createdAt: Long,
    val deleted: Boolean = false,
    val hlc: Long = 0,
)
