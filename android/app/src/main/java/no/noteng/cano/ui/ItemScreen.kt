package no.noteng.cano.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import no.noteng.cano.R
import no.noteng.cano.data.ItemStatus
import no.noteng.cano.format.FactDto

fun openUrl(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: ActivityNotFoundException) { }
}

fun navigateTo(context: Context, lat: Double, lon: Double, label: String) {
    val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$lat,$lon"))
    val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(label)})"))
    try {
        context.startActivity(nav)
    } catch (_: ActivityNotFoundException) {
        try { context.startActivity(geo) } catch (_: ActivityNotFoundException) { }
    }
}

fun showOnMap(context: Context, lat: Double, lon: Double, label: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(label)})")))
    } catch (_: ActivityNotFoundException) { }
}

@Composable
fun LinkText(text: String, url: String?) {
    val context = LocalContext.current
    Text(
        text,
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline,
        modifier = if (url != null) Modifier.clickable { openUrl(context, url) } else Modifier,
    )
}

/** Very small markdown cleanup until proper rendering: drop emphasis markers, keep link text. */
fun plain(md: String): String = md
    .replace(Regex("\\[([^\\]]+)]\\(([^)]+)\\)"), "$1")
    .replace("**", "")
    .replace(Regex("(?<![\\w*])\\*(?!\\s)([^*]+)\\*"), "$1")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ItemScreen(vm: ItemViewModel, onBack: () -> Unit, onItem: (String) -> Unit) {
    val item by vm.item.collectAsState()
    val data by vm.data.collectAsState()
    val meta by vm.tripMeta.collectAsState()
    val siblings by vm.siblings.collectAsState()
    val votes by vm.votes.collectAsState()
    val photos by vm.photos.collectAsState()
    val photoError by vm.photoError.collectAsState()
    val context = LocalContext.current
    val it = item ?: return
    val d = data

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(it.title, maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, null) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(categoryIcon(it.category), null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(listOfNotNull(categoryLabel(it.category), it.region).joinToString(" · "), style = MaterialTheme.typography.labelLarge)
            }
            d?.subtitle?.let { s -> Text(s, style = MaterialTheme.typography.titleMedium) }
            d?.images?.let { imgs -> CommonsImages(imgs) }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ItemStatus.entries.filter { s -> s != ItemStatus.NONE }.forEach { s ->
                    FilterChip(
                        selected = it.status == s,
                        onClick = { vm.setStatus(if (it.status == s) ItemStatus.NONE else s) },
                        label = { Text(statusLabel(s)) },
                        leadingIcon = { Icon(statusIcon(s), null, Modifier.size(18.dp)) },
                    )
                }
            }

            if (votes.isNotEmpty()) VoteLine(votes)

            if (it.lat != null && it.lon != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { navigateTo(context, it.lat, it.lon, it.title) }) {
                        Icon(Icons.Outlined.Directions, null); Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.navigate))
                    }
                    OutlinedButton(onClick = { showOnMap(context, it.lat, it.lon, it.title) }) {
                        Icon(Icons.Outlined.Map, null); Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.show_on_map))
                    }
                }
            }
            d?.location?.let { loc ->
                val text = listOfNotNull(loc.name, loc.address).joinToString(", ")
                if (text.isNotEmpty()) InfoRow(Icons.Outlined.Place, text)
                if (loc.precision == "area" || loc.precision == "approximate") {
                    Text(stringResource(R.string.location_approximate), style = MaterialTheme.typography.bodySmall)
                }
            }

            d?.summary?.let { s -> Text(plain(s), style = MaterialTheme.typography.bodyLarge) }
            d?.description?.let { s -> Text(plain(s)) }

            d?.duration?.let { du -> (du.text ?: listOfNotNull(du.minMinutes, du.maxMinutes).joinToString("–") { m -> "$m min" }).takeIf { t -> t.isNotEmpty() }?.let { t -> InfoRow(Icons.Outlined.Schedule, t) } }
            d?.cost?.text?.let { t -> InfoRow(Icons.Outlined.Payments, t) }
            d?.booking?.let { b ->
                if (b.required == true || b.note != null || b.url != null) {
                    InfoRow(Icons.Outlined.EventAvailable, listOfNotNull(
                        if (b.required == true) stringResource(R.string.booking_required) else null, b.note,
                    ).joinToString(": "))
                    b.url?.let { u -> LinkText(u, u) }
                }
            }
            d?.`when`?.let { w ->
                val parts = listOfNotNull(
                    w.days.takeIf { x -> x.isNotEmpty() }?.joinToString(", "),
                    w.hours, w.bestTime, w.note,
                    w.closed.takeIf { x -> x.isNotEmpty() }?.let { c -> stringResource(R.string.closed_on, c.joinToString(", ")) },
                )
                if (parts.isNotEmpty()) InfoRow(Icons.Outlined.CalendarMonth, parts.joinToString(" · "))
            }
            d?.access?.let { a ->
                val parts = listOfNotNull(
                    a.byCar?.let { c -> stringResource(R.string.by_car, c) },
                    a.publicTransport?.let { p -> stringResource(R.string.public_transport, p) },
                    a.note,
                )
                if (parts.isNotEmpty()) InfoRow(Icons.Outlined.DirectionsCar, parts.joinToString(" · "))
            }

            // Personal criteria, e.g. an easy-walking check.
            val criteria = meta?.criteria.orEmpty()
            d?.assessments?.takeIf { a -> a.isNotEmpty() }?.forEach { (cid, a) ->
                val c = criteria.firstOrNull { c -> c.id == cid }
                val level = c?.levels?.firstOrNull { l -> l.id == a.level }?.label ?: a.level
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(12.dp).fillMaxWidth()) {
                        Text("${c?.label ?: cid}: ${level ?: ""}", style = MaterialTheme.typography.titleSmall)
                        a.note?.let { n -> Text(plain(n), style = MaterialTheme.typography.bodyMedium) }
                        a.alternative?.let { alt ->
                            siblings.firstOrNull { s -> s.sourceId == alt }?.let { s ->
                                Text(
                                    stringResource(R.string.alternative, s.title),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clickable { onItem(s.id) },
                                )
                            }
                        }
                    }
                }
            }

            FactList(stringResource(R.string.facts), d?.facts.orEmpty())
            FactList(stringResource(R.string.tips), d?.tips.orEmpty())

            d?.reviews?.takeIf { r -> r.isNotEmpty() }?.let { reviews ->
                SectionTitle(stringResource(R.string.reviews))
                reviews.forEach { r ->
                    val text = listOfNotNull(
                        r.source,
                        r.rating?.let { v -> "$v" + (r.scale?.let { s -> "/${s.toInt()}" } ?: "") },
                        r.count?.let { n -> "($n)" },
                    ).joinToString(" ")
                    if (r.url != null) LinkText(text, r.url) else Text(text)
                }
            }
            d?.links?.takeIf { l -> l.isNotEmpty() }?.let { links ->
                SectionTitle(stringResource(R.string.links))
                links.forEach { l -> l.url?.let { u -> LinkText(l.title ?: u, u) } }
            }
            d?.related?.mapNotNull { r -> siblings.firstOrNull { s -> s.sourceId == r } }?.takeIf { r -> r.isNotEmpty() }?.let { rel ->
                SectionTitle(stringResource(R.string.related))
                rel.forEach { s ->
                    Text(
                        s.title,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { onItem(s.id) },
                    )
                }
            }

            PhotoSection(photos, photoError, onAdd = { u -> vm.addPhoto(u) }, onDelete = { id -> vm.deletePhoto(id) })
            NoteField(it.userNote ?: "", vm::setNote)
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun InfoRow(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Text(plain(text), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun FactList(title: String, facts: List<FactDto>) {
    if (facts.isEmpty()) return
    SectionTitle(title)
    facts.forEach { f ->
        Column {
            Text("• " + plain(f.text ?: ""))
            val conf = confidenceLabel(f.confidence)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                conf?.let { c -> Text(c, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                f.source?.let { s -> LinkText(stringResource(R.string.source), s) }
            }
        }
    }
}

@Composable
private fun NoteField(initial: String, onSave: (String) -> Unit) {
    var text by remember(initial) { mutableStateOf(initial) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text(stringResource(R.string.my_note)) },
        modifier = Modifier.fillMaxWidth(),
        minLines = 2,
        trailingIcon = {
            if (text != initial) IconButton(onClick = { onSave(text) }) { Icon(Icons.Outlined.Save, stringResource(R.string.save)) }
        },
    )
}
