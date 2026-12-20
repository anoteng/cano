package no.noteng.cano.sync

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import no.noteng.cano.data.CanoDatabase
import no.noteng.cano.data.DayPlanEntity
import no.noteng.cano.data.DayPlanItemEntity
import no.noteng.cano.data.ItemEntity
import no.noteng.cano.data.ItemStatus
import no.noteng.cano.data.MemberEntity
import no.noteng.cano.data.OutboxEntity
import no.noteng.cano.data.PhotoEntity
import no.noteng.cano.data.PhotoStore
import no.noteng.cano.data.TripEntity
import no.noteng.cano.data.TripKind
import no.noteng.cano.data.TripStatus
import no.noteng.cano.data.VoteEntity
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class SharingException(message: String) : Exception(message)

/**
 * Sharing and sync of trips through the relay.
 * Local changes are recorded as signed operations in the outbox; [sync] sends them and
 * applies everything new from the relay with last-writer-wins per element.
 */
class SyncEngine(
    private val db: CanoDatabase,
    private val photos: PhotoStore,
    private val relay: RelayClient = RelayClient(),
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun now() = System.currentTimeMillis()

    fun keys(trip: TripEntity): ShareKeys? {
        val id = trip.shareId ?: return null
        return ShareKeys.fromFragment(id, trip.shareSecret ?: return null)
    }

    private fun nextClock(trip: TripEntity) = maxOf(now(), trip.clock + 1)

    // ---------------------------------------------------------------- record local changes

    fun requestSync(tripId: String) {
        scope.launch { sync(tripId) }
    }

    suspend fun recordVote(tripId: String, itemId: String, status: ItemStatus) {
        val trip = db.trips().get(tripId) ?: return
        val keys = keys(trip) ?: return
        val hlc = nextClock(trip)
        db.sharing().upsertVote(VoteEntity(tripId, itemId, trip.memberId!!, status, hlc))
        enqueue(trip, keys, Kind.MEMBER, hlc, OpBody(t = "vote", id = itemId, status = status.name))
        requestSync(tripId)
    }

    suspend fun recordName(tripId: String, name: String) {
        val trip = db.trips().get(tripId) ?: return
        val keys = keys(trip) ?: return
        val hlc = nextClock(trip)
        db.syncState().setName(tripId, name)
        db.sharing().upsertMember(MemberEntity(tripId, trip.memberId!!, name, hlc))
        enqueue(trip, keys, Kind.MEMBER, hlc, OpBody(t = "hello", name = name))
        requestSync(tripId)
    }

    /** Records a photo added or removed on this phone. Any member may do this for their own photos. */
    suspend fun recordPhoto(photoId: String) {
        val photo = db.photos().get(photoId) ?: return
        val trip = db.trips().get(photo.tripId) ?: return
        val keys = keys(trip) ?: return
        val hlc = nextClock(trip)
        val updated = photo.copy(
            author = photo.author ?: trip.memberId,
            blobId = photo.blobId ?: newBlobId(),
            hlc = hlc,
        )
        db.photos().upsert(updated)
        enqueue(trip, keys, Kind.MEMBER, hlc, OpBody(t = "photo", photo = sharedPhoto(updated)))
        requestSync(trip.id)
    }

    private fun newBlobId() = Crypto.b64url(Crypto.random(16))

    private fun blobAad(keys: ShareKeys, blobId: String) = "cano1|${keys.shareId}|blob|$blobId".toByteArray()

    /** Called after an import or edit of a shared trip. Only write members may do this. */
    suspend fun recordContent(tripId: String, itemIds: Collection<String>, planIds: Collection<String>, tripChanged: Boolean) {
        val trip = db.trips().get(tripId) ?: return
        val keys = keys(trip) ?: return
        if (keys.role != ShareRole.WRITE) throw SharingException("This trip is shared with you read-only.")
        val hlc = nextClock(trip)
        db.withTransaction {
            if (tripChanged) {
                db.syncState().setTripHlc(tripId, hlc)
                enqueue(trip, keys, Kind.CONTENT, hlc, OpBody(t = "trip", trip = sharedTrip(db.trips().get(tripId)!!)))
            }
            if (itemIds.isNotEmpty()) db.syncState().setItemHlc(itemIds.toList(), hlc)
            itemIds.forEach { id ->
                db.items().get(id)?.let { enqueue(trip, keys, Kind.CONTENT, hlc, OpBody(t = "item", item = sharedItem(it))) }
            }
            if (planIds.isNotEmpty()) db.syncState().setPlanHlc(planIds.toList(), hlc)
            planIds.forEach { id ->
                db.dayPlans().get(id)?.let { enqueue(trip, keys, Kind.CONTENT, hlc, OpBody(t = "plan", plan = sharedPlan(it))) }
            }
        }
        requestSync(tripId)
    }

    private suspend fun enqueue(trip: TripEntity, keys: ShareKeys, kind: String, hlc: Long, body: OpBody) {
        val op = sign(trip, keys, kind, hlc, body)
        db.sharing().enqueue(OutboxEntity(tripId = trip.id, kind = kind, op = json.encodeToString(SignedOp.serializer(), op)))
        db.syncState().bumpClock(trip.id, hlc)
    }

    private fun sign(trip: TripEntity, keys: ShareKeys, kind: String, hlc: Long, body: OpBody): SignedOp {
        val bodyStr = json.encodeToString(OpBody.serializer(), body)
        val author = trip.memberId!!
        val seed = if (kind == Kind.MEMBER) Crypto.unb64url(trip.memberSeed!!) else keys.writeSignSeed
            ?: throw SharingException("Only members with the edit link can change content.")
        val sig = Crypto.sign(seed, signedBytes(keys.shareId, kind, author, hlc, bodyStr))
        return SignedOp(author, hlc, bodyStr, Crypto.b64url(sig))
    }

    private fun aad(keys: ShareKeys, kind: String) = "cano1|${keys.shareId}|$kind".toByteArray()

    private fun seal(keys: ShareKeys, kind: String, op: String): WireOp =
        WireOp(kind, Crypto.b64(Crypto.encrypt(keys.encKey, gzip(op.toByteArray()), aad(keys, kind))))

    private fun open(keys: ShareKeys, kind: String, ciphertext: String): SignedOp? = runCatching {
        val plain = gunzip(Crypto.decrypt(keys.encKey, Crypto.unb64(ciphertext), aad(keys, kind)))
        json.decodeFromString(SignedOp.serializer(), String(plain))
    }.getOrNull()

    // ---------------------------------------------------------------- share / join / leave

    /** Starts sharing a local trip. Returns the keys (for the links). */
    suspend fun share(tripId: String, name: String): ShareKeys = mutex.withLock {
        val keys = ShareKeys.create()
        val seed = Crypto.random(32)
        val memberId = Crypto.b64url(Crypto.publicKey(seed))
        var trip = db.trips().get(tripId) ?: throw SharingException("Trip not found")
        val hlc = nextClock(trip)
        db.withTransaction {
            db.syncState().setShare(tripId, keys.shareId, keys.stored, Crypto.b64url(seed), memberId, name)
            db.syncState().stampTrip(tripId, hlc)
            db.syncState().stampItems(tripId, hlc)
            db.syncState().stampPlans(tripId, hlc)
            db.syncState().bumpClock(tripId, hlc)
            db.sharing().clearOutbox(tripId)
            db.sharing().clearMembers(tripId)
            db.sharing().clearVotes(tripId)
            db.sharing().upsertMember(MemberEntity(tripId, memberId, name, hlc))
            // Photos on this phone (mine, or kept from an earlier share) go along, encrypted.
            db.photos().allForTrip(tripId).filter { !it.deleted && it.file != null }.forEach {
                db.photos().upsert(it.copy(author = it.author ?: memberId, blobId = it.blobId ?: newBlobId(), uploaded = false, hlc = hlc))
            }
            // My existing ticks become my votes.
            db.items().allForTrip(tripId).filter { it.status != ItemStatus.NONE && !it.deleted }.forEach {
                db.sharing().upsertVote(VoteEntity(tripId, it.id, memberId, it.status, hlc))
            }
        }
        trip = db.trips().get(tripId)!!
        try {
            upload(trip, keys)
        } catch (e: Exception) {
            db.syncState().setShare(tripId, null, null, null, null, name)
            throw SharingException("Could not reach the sharing server: ${e.message}")
        }
        requestSync(tripId) // sends the photos
        keys
    }

    /** Puts the whole trip on the relay as a snapshot (create, revive or new links). */
    private suspend fun upload(trip: TripEntity, keys: ShareKeys) {
        val snapshot = buildSnapshot(trip)
        val hlc = nextClock(trip)
        val op = sign(trip, keys, Kind.SNAPSHOT, hlc, OpBody(t = "snapshot", snapshot = snapshot))
        val wire = seal(keys, Kind.SNAPSHOT, json.encodeToString(SignedOp.serializer(), op))
        val res = relay.putTrip(
            keys.shareId, keys.writeAuth!!,
            PutTripBody(Crypto.sha256Hex(keys.readAuth), Crypto.sha256Hex(keys.writeAuth), wire),
        )
        db.sharing().clearOutbox(trip.id) // the snapshot covers everything
        // A new or revived trip on the relay has no photos yet: send every one this phone has.
        db.photos().allForTrip(trip.id).filter { it.blobId != null && it.file != null && !it.deleted }
            .forEach { db.photos().upsert(it.copy(uploaded = false)) }
        val seq = res.seq ?: 0
        db.syncState().bumpClock(trip.id, hlc)
        db.syncState().synced(trip.id, seq, seq, res.expires_at, now())
    }

    /** Joins a trip from a share link. Returns the local trip id. */
    suspend fun join(link: String, name: String): String {
        val keys = ShareKeys.parseLink(link) ?: throw SharingException("This is not a Cano share link.")
        db.trips().byShareId(keys.shareId)?.let { existing ->
            if (existing.deleted.not()) {
                if (existing.myName != name) recordName(existing.id, name)
                return existing.id
            }
        }
        val seed = Crypto.random(32)
        val memberId = Crypto.b64url(Crypto.publicKey(seed))
        val id = UUID.randomUUID().toString()
        val t = now()
        db.trips().upsert(
            TripEntity(
                id = id, title = "Shared trip", status = TripStatus.ACTIVE, createdAt = t, updatedAt = t,
                shareId = keys.shareId, shareSecret = keys.stored, memberSeed = Crypto.b64url(seed),
                memberId = memberId, myName = name,
            )
        )
        val ok = sync(id)
        val trip = db.trips().get(id)!!
        if (!ok || trip.syncSeq == 0L) {
            db.trips().softDelete(id, now())
            throw SharingException(trip.syncError ?: "The trip could not be loaded.")
        }
        recordName(id, name)
        return id
    }

    /** Stops sharing on this phone. The trip stays as a local copy. */
    suspend fun leave(tripId: String) = mutex.withLock {
        val name = db.trips().get(tripId)?.myName
        db.withTransaction {
            db.syncState().setShare(tripId, null, null, null, null, name)
            db.sharing().clearOutbox(tripId)
            db.sharing().clearMembers(tripId)
            db.sharing().clearVotes(tripId)
        }
    }

    /** Revokes the old links: shares the trip again under a new id. Old members keep their copy. */
    suspend fun newLinks(tripId: String): ShareKeys {
        val trip = db.trips().get(tripId) ?: throw SharingException("Trip not found")
        if (keys(trip)?.role != ShareRole.WRITE) throw SharingException("Only members with the edit link can do this.")
        val name = trip.myName ?: "Me"
        leave(tripId)
        return share(tripId, name)
    }

    // ---------------------------------------------------------------- sync

    suspend fun syncAll() {
        db.trips().shared().forEach { sync(it.id) }
    }

    /** Sends the outbox and applies new operations. Returns false on failure (see syncError). */
    suspend fun sync(tripId: String): Boolean = mutex.withLock {
        var trip = db.trips().get(tripId) ?: return@withLock false
        val keys = keys(trip) ?: return@withLock false
        try {
            uploadPhotos(trip, keys)
            push(trip, keys)
            trip = db.trips().get(tripId)!!
            var seq = trip.syncSeq
            var snapshotSeq = trip.lastSnapshotSeq
            var latest: Long
            var expires: Long
            do {
                val res = relay.getOps(keys.shareId, keys.auth, seq)
                for (op in res.ops) {
                    apply(trip, keys, op)
                    if (op.kind == Kind.SNAPSHOT) snapshotSeq = op.seq
                    seq = op.seq
                }
                latest = res.latest
                expires = res.expires_at
            } while (res.more)
            db.syncState().synced(tripId, seq, snapshotSeq, expires, now())
            downloadPhotos(trip, keys)
            // Compact: a fresh snapshot lets the relay drop old operations.
            if (keys.role == ShareRole.WRITE && latest - snapshotSeq > 500) {
                trip = db.trips().get(tripId)!!
                val hlc = nextClock(trip)
                val op = sign(trip, keys, Kind.SNAPSHOT, hlc, OpBody(t = "snapshot", snapshot = buildSnapshot(trip)))
                val res = relay.postOps(keys.shareId, keys.auth, listOf(seal(keys, Kind.SNAPSHOT, json.encodeToString(SignedOp.serializer(), op))))
                db.syncState().synced(tripId, seq, res.seq, res.expires_at, now())
            }
            true
        } catch (e: RelayException) {
            if (e.code == 404 && keys.role == ShareRole.WRITE) {
                // Expired on the relay: revive it with the same links.
                runCatching { upload(db.trips().get(tripId)!!, keys) }
                    .onFailure { db.syncState().failed(tripId, it.message, now()) }
                    .isSuccess
            } else {
                db.syncState().failed(tripId, if (e.code == 404) EXPIRED else e.message, now())
                false
            }
        } catch (e: IOException) {
            db.syncState().failed(tripId, e.message ?: "Network error", now())
            false
        }
    }

    /** Sends photo files before the ops that refer to them. */
    private suspend fun uploadPhotos(trip: TripEntity, keys: ShareKeys) {
        for (p in db.photos().pendingUploads(trip.id)) {
            val bytes = runCatching { photos.readBytes(p.file!!) }.getOrNull() ?: continue
            relay.putBlob(keys.shareId, keys.auth, p.blobId!!, Crypto.encrypt(keys.encKey, bytes, blobAad(keys, p.blobId)))
            db.photos().setUploaded(p.id)
        }
    }

    /** Fetches photos from other members; a missing blob is tried again next time. */
    private suspend fun downloadPhotos(trip: TripEntity, keys: ShareKeys) {
        for (p in db.photos().pendingDownloads(trip.id, limit = 30)) {
            val blobId = p.blobId ?: continue
            val sealed = try {
                relay.getBlob(keys.shareId, keys.auth, blobId)
            } catch (e: RelayException) {
                if (e.code == 404) continue else throw e
            }
            val plain = runCatching { Crypto.decrypt(keys.encKey, sealed, blobAad(keys, blobId)) }.getOrNull() ?: continue
            val stored = runCatching { photos.saveBytes(plain) }.getOrNull() ?: continue
            val current = db.photos().get(p.id)
            if (current == null || current.deleted) photos.delete(stored.file)
            else db.photos().upsert(current.copy(file = stored.file, width = stored.width, height = stored.height, uploaded = true))
        }
    }

    private suspend fun push(trip: TripEntity, keys: ShareKeys) {
        while (true) {
            val pending = db.sharing().pending(trip.id)
            if (pending.isEmpty()) return
            relay.postOps(keys.shareId, keys.auth, pending.map { seal(keys, it.kind, it.op) })
            db.sharing().sent(pending.map { it.id })
        }
    }

    private suspend fun apply(trip: TripEntity, keys: ShareKeys, wire: WireOpOut) {
        val op = open(keys, wire.kind, wire.ciphertext) ?: return
        val bytes = signedBytes(keys.shareId, wire.kind, op.a, op.h, op.b)
        val signer = if (wire.kind == Kind.MEMBER) runCatching { Crypto.unb64url(op.a) }.getOrNull() else keys.writePublicKey
        if (signer == null || !Crypto.verify(signer, Crypto.unb64url(op.s), bytes)) return
        val body = runCatching { json.decodeFromString(OpBody.serializer(), op.b) }.getOrNull() ?: return
        db.syncState().bumpClock(trip.id, op.h)
        db.withTransaction {
            when (wire.kind) {
                Kind.CONTENT -> {
                    body.trip?.let { applyTrip(trip.id, it) }
                    body.item?.let { applyItem(trip.id, it) }
                    body.plan?.let { applyPlan(trip.id, it) }
                }
                Kind.SNAPSHOT -> body.snapshot?.let { s ->
                    applyTrip(trip.id, s.trip)
                    s.items.forEach { applyItem(trip.id, it) }
                    s.plans.forEach { applyPlan(trip.id, it) }
                    s.members.forEach { applyMember(trip.id, it) }
                    s.votes.forEach { applyVote(trip, it) }
                    s.photos.forEach { applyPhoto(trip, it, signer = null) }
                }
                Kind.MEMBER -> when (body.t) {
                    "hello" -> body.name?.let { applyMember(trip.id, SharedMember(op.a, it.take(40), op.h)) }
                    "vote" -> if (body.id != null && body.status != null) applyVote(trip, SharedVote(body.id, op.a, body.status, op.h))
                    "photo" -> body.photo?.let { applyPhoto(trip, it, signer = op.a) }
                }
            }
        }
    }

    private suspend fun applyTrip(tripId: String, s: SharedTrip) {
        val t = db.trips().get(tripId) ?: return
        if (s.hlc <= t.hlc) return
        db.trips().upsert(
            t.copy(
                title = s.title, destination = s.destination,
                kind = runCatching { TripKind.valueOf(s.kind) }.getOrDefault(TripKind.HOLIDAY),
                language = s.language, startDate = s.startDate, endDate = s.endDate, summary = s.summary,
                metaJson = s.metaJson, activeBaseId = s.activeBaseId, hlc = s.hlc, updatedAt = now(),
            )
        )
    }

    private suspend fun applyItem(tripId: String, s: SharedItem) {
        val existing = db.items().get(s.id)
        if (existing != null && (existing.tripId != tripId || s.hlc <= existing.hlc)) return
        val t = now()
        val row = (existing ?: ItemEntity(id = s.id, tripId = tripId, sourceId = s.sourceId, title = s.title,
            dataJson = s.dataJson, createdAt = t, updatedAt = t)).copy(
            sourceId = s.sourceId, title = s.title, subtitle = s.subtitle, category = s.category, region = s.region,
            rank = s.rank, summary = s.summary, lat = s.lat, lon = s.lon, dataJson = s.dataJson,
            deleted = s.deleted, hlc = s.hlc, updatedAt = t,
        )
        try {
            db.items().upsert(row)
        } catch (_: SQLiteConstraintException) {
            // Two members imported the same place independently: keep both, apart.
            db.items().upsert(row.copy(sourceId = "${s.sourceId}~${s.id.take(6)}"))
        }
    }

    private suspend fun applyPlan(tripId: String, s: SharedPlan) {
        val existing = db.dayPlans().get(s.id)
        if (existing != null && (existing.tripId != tripId || s.hlc <= existing.hlc)) return
        val t = now()
        db.dayPlans().upsert(
            DayPlanEntity(
                id = s.id, tripId = tripId, sourceId = s.sourceId, title = s.title, date = s.date,
                suggested = s.suggested, weekday = s.weekday, drive = s.drive, walking = s.walking, note = s.note,
                createdAt = existing?.createdAt ?: t, updatedAt = t, deleted = s.deleted, hlc = s.hlc,
            )
        )
        db.dayPlans().clearItems(s.id)
        val known = s.itemIds.filter { db.items().get(it)?.tripId == tripId }.distinct()
        db.dayPlans().insertItems(known.mapIndexed { pos, itemId -> DayPlanItemEntity(s.id, itemId, pos) })
    }

    private suspend fun applyMember(tripId: String, s: SharedMember) {
        val existing = db.sharing().member(tripId, s.memberId)
        if (existing != null && s.hlc <= existing.hlc) return
        db.sharing().upsertMember(MemberEntity(tripId, s.memberId, s.name, s.hlc))
    }

    private suspend fun applyVote(trip: TripEntity, s: SharedVote) {
        val status = runCatching { ItemStatus.valueOf(s.status) }.getOrNull() ?: return
        val existing = db.sharing().vote(trip.id, s.itemId, s.memberId)
        if (existing != null && s.hlc <= existing.hlc) return
        db.sharing().upsertVote(VoteEntity(trip.id, s.itemId, s.memberId, status, s.hlc))
        if (s.memberId == trip.memberId) db.items().setStatus(s.itemId, status, now())
    }

    /** [signer]: the member who signed a member op, who must be the photo's author;
     *  null for snapshots, which the write key signs. */
    private suspend fun applyPhoto(trip: TripEntity, s: SharedPhoto, signer: String?) {
        if (signer != null && s.author != signer) return
        val existing = db.photos().get(s.id)
        if (existing != null && (existing.tripId != trip.id || s.hlc <= existing.hlc)) return
        if (existing?.author != null && existing.author != s.author) return
        if (s.deleted) photos.delete(existing?.file)
        db.photos().upsert(
            PhotoEntity(
                id = s.id, tripId = trip.id, itemId = s.itemId, author = s.author,
                file = if (s.deleted) null else existing?.file, blobId = s.blobId,
                uploaded = existing?.uploaded ?: true, width = s.width, height = s.height,
                createdAt = s.createdAt, deleted = s.deleted, hlc = s.hlc,
            )
        )
    }

    // ---------------------------------------------------------------- snapshot

    private fun sharedTrip(t: TripEntity) = SharedTrip(
        hlc = t.hlc, title = t.title, destination = t.destination, kind = t.kind.name, language = t.language,
        startDate = t.startDate, endDate = t.endDate, summary = t.summary, metaJson = t.metaJson,
        activeBaseId = t.activeBaseId,
    )

    private fun sharedItem(i: ItemEntity) = SharedItem(
        hlc = i.hlc, id = i.id, sourceId = i.sourceId, title = i.title, subtitle = i.subtitle, category = i.category,
        region = i.region, rank = i.rank, summary = i.summary, lat = i.lat, lon = i.lon, dataJson = i.dataJson,
        deleted = i.deleted,
    )

    private suspend fun sharedPlan(p: DayPlanEntity) = SharedPlan(
        hlc = p.hlc, id = p.id, sourceId = p.sourceId, title = p.title, date = p.date, suggested = p.suggested,
        weekday = p.weekday, drive = p.drive, walking = p.walking, note = p.note,
        itemIds = db.dayPlans().itemIds(p.id), deleted = p.deleted,
    )

    private suspend fun buildSnapshot(trip: TripEntity) = Snapshot(
        trip = sharedTrip(trip),
        items = db.items().allForTrip(trip.id).map(::sharedItem),
        plans = db.dayPlans().allForTrip(trip.id).map { sharedPlan(it) },
        members = db.sharing().members(trip.id).map { SharedMember(it.memberId, it.name, it.hlc) },
        votes = db.sharing().votes(trip.id).map { SharedVote(it.itemId, it.memberId, it.status.name, it.hlc) },
        photos = db.photos().allForTrip(trip.id).filter { it.author != null && it.blobId != null }.map(::sharedPhoto),
    )

    private fun sharedPhoto(p: PhotoEntity) = SharedPhoto(
        id = p.id, itemId = p.itemId, author = p.author!!, blobId = p.blobId!!, width = p.width, height = p.height,
        createdAt = p.createdAt, deleted = p.deleted, hlc = p.hlc,
    )

    companion object {
        const val EXPIRED = "expired"

        fun gzip(b: ByteArray): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(b) } }.toByteArray()
        fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }
    }
}
