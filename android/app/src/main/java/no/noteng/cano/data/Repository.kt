package no.noteng.cano.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import no.noteng.cano.format.CanoDocument
import no.noteng.cano.format.FormatParser
import no.noteng.cano.format.ItemDto
import no.noteng.cano.format.TripDto
import java.util.UUID
import no.noteng.cano.sync.ShareRole
import no.noteng.cano.sync.SharingException
import no.noteng.cano.sync.SyncEngine

data class ImportSummary(val tripId: String, val added: Int, val updated: Int)

class Repository(private val db: CanoDatabase, val sync: SyncEngine) {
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
        db.trips().softDelete(id, now())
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

    fun itemData(item: ItemEntity): ItemDto? =
        runCatching { json.decodeFromString(ItemDto.serializer(), item.dataJson) }.getOrNull()

    /** Imports a parsed document as a new trip, or merges it into [intoTripId].
     *  Merging updates the AI's content but never the user's status, notes or plans. */
    suspend fun import(doc: CanoDocument, intoTripId: String?): ImportSummary {
        intoTripId?.let { db.trips().get(it) }?.let { t ->
            if (role(t) == ShareRole.READ) throw SharingException("This trip is shared with you read-only.")
        }
        val (summary, itemIds, planIds) = importLocal(doc, intoTripId)
        sync.recordContent(summary.tripId, itemIds, planIds, tripChanged = true)
        return summary
    }

    private suspend fun importLocal(doc: CanoDocument, intoTripId: String?): Triple<ImportSummary, List<String>, List<String>> = db.withTransaction {
        val t = now()
        val dto = doc.trip
        val metaJson = json.encodeToString(TripDto.serializer(), dto)
        val existing = intoTripId?.let { db.trips().get(it) }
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
        if (toUpdate.isNotEmpty()) db.items().updateAll(toUpdate)
        if (toInsert.isNotEmpty()) db.items().insertAll(toInsert)

        val touchedPlans = mutableListOf<String>()
        // Suggested day plans: replace the suggestions, never the user's own plans.
        val plans = db.dayPlans().allForTrip(tripId).filter { it.suggested }.associateBy { it.sourceId }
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
            ImportSummary(tripId, added = toInsert.size, updated = toUpdate.size),
            (toInsert + toUpdate).map { it.id },
            touchedPlans,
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
