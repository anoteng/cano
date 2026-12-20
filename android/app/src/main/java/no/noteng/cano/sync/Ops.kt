package no.noteng.cano.sync

import kotlinx.serialization.Serializable

/** Operation kinds, as the relay sees them in the clear. */
object Kind {
    const val CONTENT = "content"
    const val MEMBER = "member"
    const val SNAPSHOT = "snapshot"
}

/** The signed operation that is encrypted and sent to the relay.
 *  [body] is a JSON string so the signature covers the exact bytes. */
@Serializable
data class SignedOp(
    /** Author: the member's Ed25519 public key (base64url). */
    val a: String,
    /** Hybrid logical clock of the author when the op was made. */
    val h: Long,
    val b: String,
    /** Signature over [signedBytes]: the write key for content/snapshot, the member key for member ops. */
    val s: String,
)

fun signedBytes(shareId: String, kind: String, author: String, hlc: Long, body: String): ByteArray =
    "cano1|$shareId|$kind|$author|$hlc|$body".toByteArray()

@Serializable
data class OpBody(
    val t: String,
    val trip: SharedTrip? = null,
    val item: SharedItem? = null,
    val plan: SharedPlan? = null,
    /** vote: item id */
    val id: String? = null,
    val status: String? = null,
    /** hello: display name */
    val name: String? = null,
    val snapshot: Snapshot? = null,
    /** photo: a member's photo (or its removal), signed by that member. */
    val photo: SharedPhoto? = null,
)

@Serializable
data class SharedTrip(
    val hlc: Long,
    val title: String,
    val destination: String? = null,
    val kind: String = "HOLIDAY",
    val language: String? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val summary: String? = null,
    val metaJson: String? = null,
    val activeBaseId: String? = null,
)

@Serializable
data class SharedItem(
    val hlc: Long,
    val id: String,
    val sourceId: String,
    val title: String,
    val subtitle: String? = null,
    val category: String = "other",
    val region: String? = null,
    val rank: Int? = null,
    val summary: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val dataJson: String,
    val deleted: Boolean = false,
)

@Serializable
data class SharedPlan(
    val hlc: Long,
    val id: String,
    val sourceId: String? = null,
    val title: String,
    val date: String? = null,
    val suggested: Boolean = false,
    val weekday: String? = null,
    val drive: String? = null,
    val walking: String? = null,
    val note: String? = null,
    val itemIds: List<String> = emptyList(),
    val deleted: Boolean = false,
)

@Serializable
data class SharedMember(val memberId: String, val name: String, val hlc: Long)

@Serializable
data class SharedPhoto(
    val id: String,
    val itemId: String,
    /** Member id of the author; must match the op's signer for member ops. */
    val author: String,
    val blobId: String,
    val width: Int = 0,
    val height: Int = 0,
    val createdAt: Long,
    val deleted: Boolean = false,
    val hlc: Long,
)

@Serializable
data class SharedVote(val itemId: String, val memberId: String, val status: String, val hlc: Long)

@Serializable
data class Snapshot(
    val trip: SharedTrip,
    val items: List<SharedItem>,
    val plans: List<SharedPlan>,
    val members: List<SharedMember>,
    val votes: List<SharedVote>,
    val photos: List<SharedPhoto> = emptyList(),
)
