package no.noteng.cano.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import no.noteng.cano.data.DayPlanEntity
import no.noteng.cano.data.ImportSummary
import no.noteng.cano.data.ItemCount
import no.noteng.cano.data.ItemEntity
import no.noteng.cano.data.ItemStatus
import no.noteng.cano.data.Repository
import no.noteng.cano.data.TripEntity
import no.noteng.cano.data.TripStatus
import no.noteng.cano.format.FormatParser
import no.noteng.cano.format.ItemDto
import no.noteng.cano.format.ParseResult
import no.noteng.cano.format.TripDto

private fun <T> ViewModel.state(flow: kotlinx.coroutines.flow.Flow<T>, initial: T): StateFlow<T> =
    flow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

data class TripRow(val trip: TripEntity, val count: ItemCount?)

class TripsViewModel(private val repo: Repository) : ViewModel() {
    val trips: StateFlow<List<TripRow>?> = state(
        combine(repo.trips(), repo.itemCounts()) { trips, counts ->
            val byTrip = counts.associateBy { it.tripId }
            trips.map { TripRow(it, byTrip[it.id]) }
        },
        null,
    )

    fun setPinned(id: String, pinned: Boolean) = viewModelScope.launch { repo.setPinned(id, pinned) }
    fun setStatus(id: String, status: TripStatus) = viewModelScope.launch { repo.setTripStatus(id, status) }
    fun delete(id: String) = viewModelScope.launch { repo.deleteTrip(id) }
}

data class DayPlanView(val plan: DayPlanEntity, val items: List<ItemEntity>)

enum class SortMode { RANK, BASE, NEAR_ME }

data class LatLon(val lat: Double, val lon: Double)

class TripViewModel(
    private val repo: Repository,
    val tripId: String,
    private val locator: suspend () -> LatLon?,
) : ViewModel() {
    val trip: StateFlow<TripEntity?> = state(repo.trip(tripId), null)
    val meta: StateFlow<TripDto?> = state(repo.trip(tripId).map { t -> t?.let { repo.tripMeta(it) } }, null)
    val items: StateFlow<List<ItemEntity>?> = state(repo.items(tripId), null)
    val dayPlans: StateFlow<List<DayPlanView>> = state(
        combine(repo.dayPlans(tripId), repo.dayPlanLinks(tripId), repo.items(tripId)) { plans, links, items ->
            val byId = items.associateBy { it.id }
            plans.map { p ->
                DayPlanView(p, links.filter { it.planId == p.id }.sortedBy { it.position }.mapNotNull { byId[it.itemId] })
            }
        },
        emptyList(),
    )

    val role: StateFlow<no.noteng.cano.sync.ShareRole?> = state(repo.trip(tripId).map { t -> t?.let { repo.role(it) } }, null)

    /** For shared trips: item id -> who voted what (name, status), not counting "unmarked". */
    val votes: StateFlow<Map<String, List<Pair<String, ItemStatus>>>> = state(
        combine(repo.votes(tripId), repo.members(tripId)) { votes, members ->
            val names = members.associate { it.memberId to it.name }
            votes.filter { it.status != ItemStatus.NONE }
                .groupBy { it.itemId }
                .mapValues { (_, v) -> v.map { (names[it.memberId] ?: "?") to it.status }.sortedBy { it.first } }
        },
        emptyMap(),
    )

    fun sync() = viewModelScope.launch { repo.sync.sync(tripId) }

    val statusFilter = MutableStateFlow<ItemStatus?>(null)
    val categoryFilter = MutableStateFlow<String?>(null)
    val sortMode = MutableStateFlow(SortMode.RANK)
    val myLocation = MutableStateFlow<LatLon?>(null)
    val locating = MutableStateFlow(false)

    fun locate() {
        if (locating.value) return
        locating.value = true
        viewModelScope.launch {
            try { locator()?.let { myLocation.value = it } } finally { locating.value = false }
        }
    }

    fun setItemStatus(id: String, status: ItemStatus) = viewModelScope.launch { repo.setItemStatus(id, status) }
}

class ItemViewModel(private val repo: Repository, itemId: String) : ViewModel() {
    val item: StateFlow<ItemEntity?> = state(repo.item(itemId), null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val votes: StateFlow<List<Pair<String, ItemStatus>>> = state(
        repo.item(itemId).flatMapLatest { item ->
            val tripId = item?.tripId ?: ""
            combine(repo.votes(tripId), repo.members(tripId)) { votes, members ->
                val names = members.associate { it.memberId to it.name }
                votes.filter { it.itemId == itemId && it.status != ItemStatus.NONE }
                    .map { (names[it.memberId] ?: "?") to it.status }
            }
        },
        emptyList(),
    )
    val data: StateFlow<ItemDto?> = state(repo.item(itemId).map { it?.let(repo::itemData) }, null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val tripMeta: StateFlow<TripDto?> = state(
        repo.item(itemId).flatMapLatest { item ->
            repo.trip(item?.tripId ?: "").map { t -> t?.let { repo.tripMeta(it) } }
        },
        null,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    val siblings: StateFlow<List<ItemEntity>> = state(
        repo.item(itemId).flatMapLatest { repo.items(it?.tripId ?: "") }, emptyList(),
    )

    fun setStatus(status: ItemStatus) = item.value?.let { viewModelScope.launch { repo.setItemStatus(it.id, status) } }
    fun setNote(note: String) = item.value?.let { viewModelScope.launch { repo.setItemNote(it.id, note) } }

    /** Photos with a file on this phone; shared ones still downloading are counted in [photosPending]. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val photos: StateFlow<List<PhotoUi>> = state(
        repo.item(itemId).flatMapLatest { item ->
            val tripId = item?.tripId ?: ""
            combine(repo.photos(itemId), repo.members(tripId), repo.trip(tripId)) { photos, members, trip ->
                val names = members.associate { it.memberId to it.name }
                photos.map { p ->
                    PhotoUi(
                        photo = p,
                        file = p.file?.let(repo.photoStore::file),
                        author = p.author?.let { a -> if (a == trip?.memberId) null else names[a] ?: "?" },
                        canDelete = repo.canDelete(p, trip),
                    )
                }
            }
        },
        emptyList(),
    )
    val photoError = MutableStateFlow<String?>(null)

    fun addPhoto(uri: android.net.Uri) = item.value?.let {
        viewModelScope.launch {
            photoError.value = null
            runCatching { repo.addPhoto(it.id, uri) }.onFailure { e -> photoError.value = e.message }
        }
    }

    fun deletePhoto(id: String) = viewModelScope.launch { repo.deletePhoto(id) }
}

/** [author]: display name of another member, null for your own photos. */
data class PhotoUi(
    val photo: no.noteng.cano.data.PhotoEntity,
    val file: java.io.File?,
    val author: String?,
    val canDelete: Boolean,
)

/** [preferredTrip]: the trip that was open when import was started, chosen as target by default. */
class ImportViewModel(private val repo: Repository, private val preferredTrip: String? = null) : ViewModel() {
    val text = MutableStateFlow("")
    val result = MutableStateFlow<ParseResult?>(null)
    val target = MutableStateFlow<String?>(null) // null = new trip
    val done = MutableStateFlow<ImportSummary?>(null)
    /** Trips this phone may import into: local ones and those shared with the edit link. */
    val trips: StateFlow<List<TripEntity>> = state(
        repo.trips().map { list -> list.filter { repo.role(it) != no.noteng.cano.sync.ShareRole.READ } },
        emptyList(),
    )
    val error = MutableStateFlow<String?>(null)

    fun setText(value: String) {
        text.value = value
        result.value = null
    }

    fun parse() {
        val r = FormatParser.parse(text.value)
        result.value = r
        if (r is ParseResult.Ok) {
            // Import into the trip that was open; otherwise suggest one with the same title.
            target.value = trips.value.firstOrNull { it.id == preferredTrip && !it.deleted }?.id
                ?: trips.value.firstOrNull {
                    it.title.equals(r.document.trip.title, ignoreCase = true) && !it.deleted
                }?.id
        }
    }

    fun import() {
        val r = result.value as? ParseResult.Ok ?: return
        viewModelScope.launch {
            try { done.value = repo.import(r.document, target.value) } catch (e: Exception) { error.value = e.message }
        }
    }
}
