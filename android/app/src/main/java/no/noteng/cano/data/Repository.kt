package no.noteng.cano.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import no.noteng.cano.format.CanoDocument
import no.noteng.cano.format.FormatParser
import no.noteng.cano.format.ItemDto
import no.noteng.cano.format.TripDto
import java.util.UUID
import no.noteng.cano.sync.ShareRole
import no.noteng.cano.sync.SharingException
import no.noteng.cano.sync.SyncEngine

data class ImportSummary(val tripId: String, val added: Int, val updated: Int, val removed: Int = 0)

class Repository(private val db: CanoDatabase, val sync: SyncEngine, val photoStore: PhotoStore) {
    private val json = FormatParser.json
    private fun now() = System.currentTimeMillis()
    private fun uuid() = UUID.randomUUID().toString()

    fun trips(): Flow<List<TripEntity>> = db.trips().observeAll()
    fun trip(id: String): Flow<TripEntity?> = db.trips().observe(id)
    fun itemCounts(): Flow<List<ItemCount>> = db.items().observeCounts()
    fun items(tripId: String): Flow<List<ItemEntity>> = db.items().observeForTrip(tripId)
    fun item(id: String): Flow<ItemEntity?> = db.items().observe(id)
    fun dayPlans(tripId: String): Flow<List<DayPlanEntity>> = db.dayPlans().observeForTrip(tripId)
    fun dayPlanLinks(tripId: String): Flow<List<DayPlanItemEntity>> = db.dayPlans().observeLinks(tripId)

    suspend fun pinnedTripId(): String? = db.trips().pinnedId()

    suspend fun setPinned(id: String, pinned: Boolean) =
        if (pinned) db.trips().pin(id, now()) else db.trips().setPinned(id, false, now())

    suspend fun setTripStatus(id: String, status: TripStatus) = db.trips().setStatus(id, status, now())
    suspend fun deleteTrip(id: String) {
        sync.leave(id)
        db.photos().allForTrip(id).forEach { photoStore.delete(it.file) }
        db.trips().softDelete(id, now())
    }

    fun photos(itemId: String): Flow<List<PhotoEntity>> = db.photos().observeForItem(itemId)

    /** Adds a photo from the camera or gallery to an item; shared trips send it to the others. */
    suspend fun addPhoto(itemId: String, uri: android.net.Uri) {
        val item = db.items().get(itemId) ?: return
        val stored = photoStore.import(uri)
        val photo = PhotoEntity(
            id = uuid(), tripId = item.tripId, itemId = itemId, file = stored.file,
            width = stored.width, height = stored.height, createdAt = now(),
        )
        db.photos().upsert(photo)
        sync.recordPhoto(photo.id)
    }

    /** Only your own photos can be removed (on shared trips, the author is the member). */
    fun canDelete(photo: PhotoEntity, trip: TripEntity?): Boolean =
        photo.author == null || photo.author == trip?.memberId

    suspend fun deletePhoto(id: String) {
        val photo = db.photos().get(id) ?: return
        val trip = db.trips().get(photo.tripId)
        if (!canDelete(photo, trip)) return
        photoStore.delete(photo.file)
        db.photos().upsert(photo.copy(deleted = true, file = null))
        sync.recordPhoto(id)
    }
    fun members(tripId: String): Flow<List<MemberEntity>> = db.sharing().observeMembers(tripId)
    fun votes(tripId: String): Flow<List<VoteEntity>> = db.sharing().observeVotes(tripId)
    suspend fun getTrip(id: String): TripEntity? = db.trips().get(id)
    suspend fun lastName(): String? = db.trips().lastName()

    /** Role on a shared trip, or null when the trip is only on this phone. */
    fun role(trip: TripEntity): ShareRole? = sync.keys(trip)?.role

    suspend fun setItemStatus(id: String, status: ItemStatus) {
        db.items().setStatus(id, status, now())
        db.items().get(id)?.let { sync.recordVote(it.tripId, id, status) }
    }
    suspend fun setItemNote(id: String, note: String?) = db.items().setNote(id, note?.ifBlank { null }, now())

    fun tripMeta(trip: TripEntity): TripDto? =
        trip.metaJson?.let { runCatching { json.decodeFromString(TripDto.serializer(), it) }.getOrNull() }

    /** Trips with their transport, for scheduling reminders. */
    suspend fun tripsWithTransport(): List<Pair<TripEntity, no.noteng.cano.format.TransportDto>> =
        db.trips().observeAll().first().mapNotNull { t -> tripMeta(t)?.transport?.takeIf { it.legs.isNotEmpty() }?.let { t to it } }

    fun itemData(item: ItemEntity): ItemDto? =
        runCatching { json.decodeFromString(ItemDto.serializer(), item.dataJson) }.getOrNull()

    /** Imports a parsed document as a new trip, or merges it into [intoTripId].
     *  Merging updates the AI's content but never the user's status, notes or plans. */
    suspend fun import(doc: CanoDocument, intoTripId: String?): ImportSummary {
        intoTripId?.let { db.trips().get(it) }?.let { t ->
            if (role(t) == ShareRole.READ) throw SharingException("This trip is shared with you read-only.")
        }
        if (doc.isUpdate && intoTripId == null) throw IllegalArgumentException("These are changes to an existing trip: choose which one.")
        val (summary, itemIds, planIds) = importLocal(doc, intoTripId)
        sync.recordContent(summary.tripId, itemIds, planIds, tripChanged = !doc.isUpdate || doc.trip != TripDto() || doc.transport != null)
        return summary
    }

    private suspend fun importLocal(doc: CanoDocument, intoTripId: String?): Triple<ImportSummary, List<String>, List<String>> = db.withTransaction {
        val t = now()
        val existing = intoTripId?.let { db.trips().get(it) }
        // An update without a trip block keeps the trip as it is.
        val old = existing?.let { tripMeta(it) }
        val base = if (doc.isUpdate && doc.trip == TripDto()) old ?: doc.trip else doc.trip
        // Transport is replaced only when the document has it.
        val dto = base.copy(transport = doc.transport ?: old?.transport)
        val metaJson = json.encodeToString(TripDto.serializer(), dto)
        val tripId = existing?.id ?: uuid()
        val kind = if (dto.kind == "local") TripKind.LOCAL else TripKind.HOLIDAY
        val trip = existing?.copy(
            destination = dto.destination ?: existing.destination,
            language = dto.language ?: existing.language,
            startDate = existing.startDate ?: dto.dates?.start,
            endDate = existing.endDate ?: dto.dates?.end,
            summary = dto.summary ?: existing.summary,
            metaJson = metaJson,
            updatedAt = t,
        ) ?: TripEntity(
            id = tripId,
            title = dto.title ?: "Imported trip",
            destination = dto.destination,
            kind = kind,
            language = dto.language,
            startDate = dto.dates?.start,
            endDate = dto.dates?.end,
            summary = dto.summary,
            metaJson = metaJson,
            activeBaseId = dto.bases.firstOrNull()?.id,
            createdAt = t,
            updatedAt = t,
        )
        db.trips().upsert(trip)

        val current = db.items().allForTrip(tripId)
        val bySource = current.associateBy { it.sourceId }
        val toInsert = mutableListOf<ItemEntity>()
        val toUpdate = mutableListOf<ItemEntity>()
        val sourceToId = current.associate { it.sourceId to it.id }.toMutableMap()

        for (dtoItem in doc.items) {
            val sourceId = dtoItem.id ?: continue
            val match = bySource[sourceId] ?: findByTitleNearby(current, dtoItem)
            val data = json.encodeToString(ItemDto.serializer(), dtoItem)
            if (match != null) {
                toUpdate += match.copy(
                    title = dtoItem.title ?: match.title,
                    subtitle = dtoItem.subtitle,
                    category = dtoItem.category ?: match.category,
                    region = dtoItem.region,
                    rank = dtoItem.rank,
                    summary = dtoItem.summary,
                    lat = if (match.locationEdited) match.lat else dtoItem.location?.lat ?: match.lat,
                    lon = if (match.locationEdited) match.lon else dtoItem.location?.lon ?: match.lon,
                    dataJson = data,
                    deleted = false,
                    updatedAt = t,
                )
                sourceToId[sourceId] = match.id
            } else {
                val id = uuid()
                toInsert += ItemEntity(
                    id = id,
                    tripId = tripId,
                    sourceId = sourceId,
                    title = dtoItem.title ?: sourceId,
                    subtitle = dtoItem.subtitle,
                    category = dtoItem.category ?: "other",
                    region = dtoItem.region,
                    rank = dtoItem.rank,
                    summary = dtoItem.summary,
                    lat = dtoItem.location?.lat,
                    lon = dtoItem.location?.lon,
                    dataJson = data,
                    createdAt = t,
                    updatedAt = t,
                )
                sourceToId[sourceId] = id
            }
        }
        // Update mode: items the AI removed (soft delete, so the removal syncs).
        val removeIds = doc.remove.toSet()
        val removed = current.filter { it.sourceId in removeIds && !it.deleted && toUpdate.none { u -> u.id == it.id } }
            .map { it.copy(deleted = true, updatedAt = t) }
        toUpdate += removed
        if (toUpdate.isNotEmpty()) db.items().updateAll(toUpdate)
        if (toInsert.isNotEmpty()) db.items().insertAll(toInsert)

        val touchedPlans = mutableListOf<String>()
        // Suggested day plans: replace the suggestions, never the user's own plans.
        val plans = db.dayPlans().allForTrip(tripId).filter { it.suggested }.associateBy { it.sourceId }
        val removePlans = doc.removeDayPlans.toSet()
        plans.values.filter { it.sourceId in removePlans && !it.deleted }.forEach {
            db.dayPlans().upsert(it.copy(deleted = true, updatedAt = t))
            touchedPlans += it.id
        }
        doc.dayPlans.forEachIndexed { index, p ->
            val sourceId = p.id ?: FormatParser.slugify(p.title ?: "day-${index + 1}")
            val planId = plans[sourceId]?.id ?: uuid()
            db.dayPlans().upsert(
                DayPlanEntity(
                    id = planId,
                    tripId = tripId,
                    sourceId = sourceId,
                    title = p.title ?: "Day ${index + 1}",
                    suggested = true,
                    weekday = p.weekday,
                    drive = p.drive,
                    walking = p.walking,
                    note = p.note,
                    createdAt = plans[sourceId]?.createdAt ?: t,
                    updatedAt = t,
                )
            )
            touchedPlans += planId
            db.dayPlans().clearItems(planId)
            db.dayPlans().insertItems(
                p.itemIds.mapNotNull { sourceToId[it] }.distinct()
                    .mapIndexed { pos, itemId -> DayPlanItemEntity(planId, itemId, pos) }
            )
        }
        Triple(
            ImportSummary(tripId, added = toInsert.size, updated = toUpdate.size - removed.size, removed = removed.size),
            (toInsert + toUpdate).map { it.id },
            touchedPlans,
        )
    }

    /** The trip as a cano/1 document for an AI to read: content plus, per item, the
     *  travellers' ticks and votes, and notes if [includeNotes]. */
    suspend fun exportForAi(tripId: String, includeNotes: Boolean): CanoDocument {
        val trip = db.trips().get(tripId) ?: throw IllegalArgumentException("Unknown trip")
        val meta = tripMeta(trip) ?: TripDto()
        val items = db.items().allForTrip(tripId).filter { !it.deleted }
            .sortedWith(compareBy({ it.rank ?: 9999 }, { it.title }))
        val names = db.sharing().members(tripId).associate { it.memberId to it.name }
        val votes = db.sharing().votes(tripId).groupBy { it.itemId }
        val bySourceId = items.associate { it.id to it.sourceId }
        val plans = db.dayPlans().allForTrip(tripId).filter { !it.deleted }
        return CanoDocument(
            format = no.noteng.cano.format.FORMAT_ID,
            generated = no.noteng.cano.format.Generated(by = "Cano Travel (export)", date = java.time.LocalDate.now().toString()),
            transport = meta.transport,
            trip = meta.copy(
                transport = null,
                title = trip.title, destination = trip.destination ?: meta.destination,
                summary = trip.summary ?: meta.summary,
                dates = if (trip.startDate != null || trip.endDate != null)
                    no.noteng.cano.format.DateRange(trip.startDate, trip.endDate) else meta.dates,
            ),
            items = items.map { e ->
                val d = itemData(e) ?: ItemDto()
                val v = votes[e.id].orEmpty().filter { it.status != ItemStatus.NONE }
                    .associate { (names[it.memberId] ?: it.memberId.take(6)) to it.status.name.lowercase() }
                val user = no.noteng.cano.format.UserDto(
                    status = e.status.takeIf { it != ItemStatus.NONE }?.name?.lowercase(),
                    votes = v,
                    note = if (includeNotes) e.userNote else null,
                ).takeIf { it.status != null || it.votes.isNotEmpty() || it.note != null }
                d.copy(
                    id = e.sourceId, title = e.title,
                    location = if (e.locationEdited) (d.location ?: no.noteng.cano.format.PlaceDto())
                        .copy(lat = e.lat, lon = e.lon, precision = "exact") else d.location,
                    user = user,
                )
            },
            dayPlans = plans.map { p ->
                no.noteng.cano.format.DayPlanDto(
                    id = p.sourceId ?: p.id, title = p.title,
                    itemIds = db.dayPlans().itemIds(p.id).mapNotNull { bySourceId[it] },
                    weekday = p.weekday, drive = p.drive, walking = p.walking, note = p.note,
                )
            },
        )
    }

    /** Fallback match when the AI changed an id: same title (case-insensitive) within ~500 m. */
    private fun findByTitleNearby(current: List<ItemEntity>, dto: ItemDto): ItemEntity? {
        val title = dto.title?.trim()?.lowercase() ?: return null
        return current.firstOrNull { e ->
            e.title.trim().lowercase() == title && run {
                val lat = dto.location?.lat; val lon = dto.location?.lon
                if (lat == null || lon == null || e.lat == null || e.lon == null) true
                else Geo.distanceMeters(lat, lon, e.lat, e.lon) < 500
            }
        }
    }
}
