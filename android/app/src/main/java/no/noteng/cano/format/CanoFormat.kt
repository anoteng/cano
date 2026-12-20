package no.noteng.cano.format

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Model of the `cano/1` import format described in FORMAT.md. Every field is optional
 *  at parse time; [FormatParser] validates what is actually required. */

const val FORMAT_ID = "cano/1"

@Serializable
data class CanoDocument(
    val format: String? = null,
    val generated: Generated? = null,
    /** "update": only the changes to an existing trip (FORMAT.md, "Updating an existing trip"). */
    val mode: String? = null,
    val trip: TripDto = TripDto(),
    val items: List<ItemDto> = emptyList(),
    @SerialName("day_plans") val dayPlans: List<DayPlanDto> = emptyList(),
    /** Update mode: ids of items and day plans to remove. */
    val remove: List<String> = emptyList(),
    @SerialName("remove_day_plans") val removeDayPlans: List<String> = emptyList(),
) {
    val isUpdate: Boolean get() = mode.equals(MODE_UPDATE, ignoreCase = true)
}

const val MODE_UPDATE = "update"

@Serializable
data class Generated(val by: String? = null, val date: String? = null)

@Serializable
data class TripDto(
    val title: String? = null,
    val destination: String? = null,
    val kind: String? = null,
    val language: String? = null,
    val dates: DateRange? = null,
    val summary: String? = null,
    val bases: List<PlaceDto> = emptyList(),
    val criteria: List<CriterionDto> = emptyList(),
    val notes: List<NoteDto> = emptyList(),
    val sources: List<SourceDto> = emptyList(),
)

@Serializable
data class DateRange(val start: String? = null, val end: String? = null)

@Serializable
data class PlaceDto(
    val id: String? = null,
    val name: String? = null,
    val address: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val precision: String? = null,
    val role: String? = null,
)

@Serializable
data class CriterionDto(
    val id: String,
    val label: String? = null,
    val description: String? = null,
    val levels: List<LevelDto> = emptyList(),
)

@Serializable
data class LevelDto(val id: String, val label: String? = null)

@Serializable
data class NoteDto(val title: String? = null, val text: String? = null, val confidence: String? = null)

@Serializable
data class SourceDto(val title: String? = null, val url: String? = null, val accessed: String? = null)

@Serializable
data class ItemDto(
    val id: String? = null,
    val title: String? = null,
    val subtitle: String? = null,
    val rank: Int? = null,
    val category: String? = null,
    val tags: List<String> = emptyList(),
    val region: String? = null,
    val summary: String? = null,
    val description: String? = null,
    val location: PlaceDto? = null,
    @SerialName("extra_locations") val extraLocations: List<PlaceDto> = emptyList(),
    val access: AccessDto? = null,
    val duration: DurationDto? = null,
    val cost: CostDto? = null,
    val booking: BookingDto? = null,
    val `when`: WhenDto? = null,
    @SerialName("good_for") val goodFor: List<String> = emptyList(),
    val assessments: Map<String, AssessmentDto> = emptyMap(),
    val facts: List<FactDto> = emptyList(),
    val tips: List<FactDto> = emptyList(),
    val reviews: List<ReviewDto> = emptyList(),
    val links: List<LinkDto> = emptyList(),
    /** Wikimedia Commons files of this place (FORMAT.md, rule on images). */
    val images: List<ImageDto> = emptyList(),
    val related: List<String> = emptyList(),
    /** Only in exports for an AI: the travellers' own data. Never imported. */
    val user: UserDto? = null,
)

@Serializable
data class UserDto(
    val status: String? = null,
    /** Member name to status, on shared trips. */
    val votes: Map<String, String> = emptyMap(),
    val note: String? = null,
)

@Serializable
data class AccessDto(
    @SerialName("by_car") val byCar: String? = null,
    @SerialName("public_transport") val publicTransport: String? = null,
    val note: String? = null,
)

@Serializable
data class DurationDto(
    @SerialName("min_minutes") val minMinutes: Int? = null,
    @SerialName("max_minutes") val maxMinutes: Int? = null,
    val text: String? = null,
)

@Serializable
data class CostDto(val level: String? = null, val text: String? = null)

@Serializable
data class BookingDto(val required: Boolean? = null, val url: String? = null, val note: String? = null)

@Serializable
data class WhenDto(
    val days: List<String> = emptyList(),
    val hours: String? = null,
    val closed: List<String> = emptyList(),
    val months: List<Int> = emptyList(),
    @SerialName("best_time") val bestTime: String? = null,
    val note: String? = null,
)

@Serializable
data class AssessmentDto(val level: String? = null, val note: String? = null, val alternative: String? = null)

@Serializable
data class FactDto(val text: String? = null, val confidence: String? = null, val source: String? = null)

@Serializable
data class ReviewDto(
    val source: String? = null,
    val rating: Double? = null,
    val scale: Double? = null,
    val count: Int? = null,
    val url: String? = null,
)

@Serializable
data class ImageDto(val url: String? = null, val caption: String? = null)

@Serializable
data class LinkDto(val title: String? = null, val url: String? = null)

@Serializable
data class DayPlanDto(
    val id: String? = null,
    val title: String? = null,
    @SerialName("item_ids") val itemIds: List<String> = emptyList(),
    val weekday: String? = null,
    val drive: String? = null,
    val walking: String? = null,
    val note: String? = null,
)

val CATEGORIES = listOf(
    "nature", "hike", "beach", "swim", "water-activity", "viewpoint", "town", "culture",
    "museum", "food", "drink", "market", "shopping", "nightlife", "family", "tour",
    "day-trip", "event", "other",
)
