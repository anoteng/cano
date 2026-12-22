package no.noteng.cano.format

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

sealed interface ParseResult {
    data class Ok(val document: CanoDocument, val warnings: List<String>) : ParseResult
    data class Error(val message: String) : ParseResult
}

object FormatParser {

    @OptIn(ExperimentalSerializationApi::class)
    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
        allowTrailingComma = true
        allowComments = true
    }

    /** Pulls the JSON document out of an AI answer: a ```json fence if there is one,
     *  otherwise the outermost {...}. */
    fun extractJson(text: String): String? {
        val fence = Regex("```(?:json)?\\s*\\n(.*?)\\n\\s*```", RegexOption.DOT_MATCHES_ALL)
        fence.findAll(text).map { it.groupValues[1].trim() }
            .firstOrNull { it.startsWith("{") }
            ?.let { return it }
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        return if (start >= 0 && end > start) text.substring(start, end + 1) else null
    }

    fun parse(text: String): ParseResult {
        val raw = extractJson(text) ?: return ParseResult.Error("No JSON found in the text.")
        val doc = try {
            json.decodeFromString(CanoDocument.serializer(), raw)
        } catch (e: Exception) {
            return ParseResult.Error("Could not read the JSON: ${e.message?.lineSequence()?.firstOrNull()}")
        }
        val warnings = mutableListOf<String>()
        if (doc.format != null && doc.format != FORMAT_ID) {
            warnings += "Unknown format \"${doc.format}\", reading it as $FORMAT_ID."
        }
        // Transport may also come inside the trip block; it is kept at the top level.
        val parsed = if (doc.transport == null && doc.trip.transport != null)
            doc.copy(transport = doc.trip.transport, trip = doc.trip.copy(transport = null))
        else doc.copy(trip = doc.trip.copy(transport = null))
        return check(parsed, warnings)
    }

    private fun check(doc: CanoDocument, warnings: MutableList<String>): ParseResult {
        val update = doc.isUpdate
        if (doc.items.isEmpty() && !(update && (doc.remove.isNotEmpty() || doc.removeDayPlans.isNotEmpty() ||
                doc.dayPlans.isNotEmpty() || doc.trip != TripDto() || doc.transport != null))
        ) return ParseResult.Error("The document contains no items.")

        val seen = mutableSetOf<String>()
        val items = doc.items.mapIndexedNotNull { i, item ->
            val title = item.title?.takeIf { it.isNotBlank() }
            if (title == null) {
                warnings += "Item ${i + 1} has no title and was skipped."
                return@mapIndexedNotNull null
            }
            var id = item.id?.takeIf { it.isNotBlank() } ?: slugify(title)
            if (!seen.add(id)) {
                var n = 2
                while (!seen.add("$id-$n")) n++
                warnings += "Duplicate id \"$id\" renamed to \"$id-$n\"."
                id = "$id-$n"
            }
            val category = item.category?.lowercase()?.takeIf { it in CATEGORIES } ?: run {
                if (item.category != null) warnings += "\"$title\": unknown category \"${item.category}\", using other."
                "other"
            }
            val loc = item.location
            if (loc?.lat == null || loc.lon == null) {
                warnings += "\"$title\" has no coordinates."
            }
            item.copy(id = id, title = title, category = category, user = null)
        }

        if (update) {
            // References may point to items that are already in the trip; the import checks them.
            return ParseResult.Ok(doc.copy(items = items), warnings)
        }
        val ids = items.mapNotNull { it.id }.toSet()
        items.forEach { item ->
            item.related.filterNot { it in ids }.forEach {
                warnings += "\"${item.title}\" refers to unknown item \"$it\"."
            }
        }
        doc.dayPlans.forEach { plan ->
            plan.itemIds.filterNot { it in ids }.forEach {
                warnings += "Day plan \"${plan.title}\" refers to unknown item \"$it\"."
            }
        }
        doc.trip.criteria.forEach { c ->
            val missing = items.count { c.id !in it.assessments }
            if (missing > 0) warnings += "Criterion \"${c.label ?: c.id}\" is missing on $missing items."
        }

        val trip = doc.trip.copy(
            title = doc.trip.title?.takeIf { it.isNotBlank() } ?: doc.trip.destination ?: "Imported trip",
        )
        return ParseResult.Ok(doc.copy(trip = trip, items = items), warnings)
    }

    fun slugify(s: String): String {
        val normalized = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        return normalized.replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "item" }
    }
}
