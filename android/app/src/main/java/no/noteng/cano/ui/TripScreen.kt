package no.noteng.cano.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import no.noteng.cano.R
import no.noteng.cano.data.Geo
import no.noteng.cano.data.ItemEntity
import no.noteng.cano.data.ItemStatus
import no.noteng.cano.format.PlaceDto

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripScreen(
    vm: TripViewModel,
    onBack: () -> Unit,
    onItem: (String) -> Unit,
    onImport: () -> Unit,
    onShare: () -> Unit,
    onAskAi: () -> Unit,
    onTransport: () -> Unit,
) {
    val trip by vm.trip.collectAsState()
    val meta by vm.meta.collectAsState()
    val role by vm.role.collectAsState()

    // Shared trips sync while they are on screen.
    LaunchedEffect(trip?.shareId) {
        if (trip?.shareId != null) while (true) {
            vm.sync()
            kotlinx.coroutines.delay(30_000)
        }
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }

    val base: PlaceDto? = meta?.bases?.let { bases ->
        bases.firstOrNull { it.id == trip?.activeBaseId } ?: bases.firstOrNull()
    }?.takeIf { it.lat != null && it.lon != null }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(trip?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, null) } },
                actions = {
                    if (role != no.noteng.cano.sync.ShareRole.READ) {
                        IconButton(onClick = onImport) { Icon(Icons.Outlined.FileDownload, stringResource(R.string.import_action)) }
                    }
                    val warn = meta?.transport?.let { t -> no.noteng.cano.data.Transport.plans(t).any { it.warnings.isNotEmpty() } } == true
                    IconButton(onClick = onTransport) {
                        Icon(
                            Icons.Outlined.Flight, stringResource(R.string.transport_title),
                            tint = if (warn) MaterialTheme.colorScheme.error else LocalContentColor.current,
                        )
                    }
                    IconButton(onClick = onAskAi) { Icon(Icons.Outlined.AutoAwesome, stringResource(R.string.ask_ai_title)) }
                    IconButton(onClick = onShare) {
                        Icon(
                            when {
                                trip?.shareId == null -> Icons.Outlined.PersonAdd
                                trip?.syncError != null -> Icons.Outlined.CloudOff
                                else -> Icons.Outlined.Group
                            },
                            stringResource(R.string.share_title),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            TabRow(selectedTabIndex = tab) {
                Tab(tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.tab_list)) })
                Tab(tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.tab_map)) })
                Tab(tab == 2, onClick = { tab = 2 }, text = { Text(stringResource(R.string.tab_days)) })
                Tab(tab == 3, onClick = { tab = 3 }, text = { Text(stringResource(R.string.tab_info)) })
            }
            when (tab) {
                0 -> ItemList(vm, base, onItem)
                1 -> MapTab(vm, base, onItem)
                2 -> DaysTab(vm, onItem)
                else -> InfoTab(vm)
            }
        }
    }
}

/** Items after the status and category filters, shared by the list and the map. */
@Composable
fun filteredItems(vm: TripViewModel): List<ItemEntity>? {
    val items by vm.items.collectAsState()
    val status by vm.statusFilter.collectAsState()
    val category by vm.categoryFilter.collectAsState()
    return items
        // Without a status filter, done and not-interested places are in the archive.
        ?.filter { if (status == null) !it.status.archived else it.status == status }
        ?.filter { category == null || it.category == category }
}

/** Archived places (done, not interested) under the category filter; empty while a status filter is on. */
@Composable
fun archivedItems(vm: TripViewModel): List<ItemEntity> {
    val items by vm.items.collectAsState()
    val status by vm.statusFilter.collectAsState()
    val category by vm.categoryFilter.collectAsState()
    if (status != null) return emptyList()
    return items.orEmpty().filter { it.status.archived && (category == null || it.category == category) }
}

/** Where distances are measured from: the user's position if "near me" is on, else the base. */
fun origin(sort: SortMode, me: LatLon?, base: PlaceDto?): LatLon? {
    val home = base?.let { LatLon(it.lat!!, it.lon!!) }
    return if (sort == SortMode.NEAR_ME) me ?: home else home
}

fun distanceFrom(from: LatLon?, i: ItemEntity): Double? =
    if (from == null || i.lat == null || i.lon == null) null else Geo.distanceMeters(from.lat, from.lon, i.lat, i.lon)

@Composable
fun FilterBar(vm: TripViewModel, base: PlaceDto?, showSort: Boolean) {
    val items by vm.items.collectAsState()
    val status by vm.statusFilter.collectAsState()
    val category by vm.categoryFilter.collectAsState()
    val sort by vm.sortMode.collectAsState()
    val locating by vm.locating.collectAsState()
    val requestLocation = rememberLocationRequest { granted -> if (granted) vm.locate() }
    val categories = items.orEmpty().map { it.category }.distinct().sorted()

    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showSort) {
            FilterChip(
                sort == SortMode.NEAR_ME,
                {
                    if (sort == SortMode.NEAR_ME) vm.sortMode.value = SortMode.RANK
                    else { vm.sortMode.value = SortMode.NEAR_ME; requestLocation() }
                },
                label = { Text(stringResource(if (locating) R.string.locating else R.string.near_me)) },
                leadingIcon = { Icon(Icons.Outlined.MyLocation, null, Modifier.size(18.dp)) },
            )
            if (base != null) FilterChip(
                sort == SortMode.BASE,
                { vm.sortMode.value = if (sort == SortMode.BASE) SortMode.RANK else SortMode.BASE },
                label = { Text(stringResource(R.string.sort_distance)) },
                leadingIcon = { Icon(Icons.Outlined.Home, null, Modifier.size(18.dp)) },
            )
        }
        FilterChip(status == null, { vm.statusFilter.value = null }, label = { Text(stringResource(R.string.filter_all)) })
        listOf(ItemStatus.WANT, ItemStatus.MAYBE, ItemStatus.NONE, ItemStatus.AGAIN, ItemStatus.DONE, ItemStatus.NO).forEach { s ->
            FilterChip(
                status == s,
                { vm.statusFilter.value = if (status == s) null else s },
                label = { Text(statusLabel(s)) },
                leadingIcon = { Icon(statusIcon(s), null, Modifier.size(18.dp)) },
            )
        }
    }
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        categories.forEach { c ->
            FilterChip(
                category == c,
                { vm.categoryFilter.value = if (category == c) null else c },
                label = { Text(categoryLabel(c)) },
                leadingIcon = { Icon(categoryIcon(c), null, Modifier.size(18.dp)) },
            )
        }
    }
}

@Composable
private fun ItemList(vm: TripViewModel, base: PlaceDto?, onItem: (String) -> Unit) {
    val shown = filteredItems(vm) ?: return
    val sort by vm.sortMode.collectAsState()
    val me by vm.myLocation.collectAsState()
    val from = origin(sort, me, base)
    fun order(list: List<ItemEntity>) =
        if (sort != SortMode.RANK && from != null) list.sortedBy { distanceFrom(from, it) ?: Double.MAX_VALUE } else list
    // Places done before (and worth again) go below the ones still to do.
    val sorted = order(shown).sortedBy { it.status == ItemStatus.AGAIN }
    val archived = order(archivedItems(vm))
    val votes by vm.votes.collectAsState()
    var showArchive by rememberSaveable { mutableStateOf(false) }

    Column {
        FilterBar(vm, base, showSort = true)
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            items(sorted, key = { it.id }) { item ->
                ItemRow(item, distanceFrom(from, item), votes[item.id].orEmpty(), onClick = { onItem(item.id) }, onStatus = { vm.setItemStatus(item.id, it) })
                HorizontalDivider()
            }
            if (archived.isNotEmpty()) {
                item(key = "archive") {
                    ListItem(
                        modifier = Modifier.clickable { showArchive = !showArchive },
                        leadingContent = { Icon(Icons.Outlined.Inventory2, null) },
                        headlineContent = { Text(stringResource(R.string.item_archive, archived.size)) },
                        supportingContent = { Text(stringResource(R.string.item_archive_explain)) },
                        trailingContent = { Icon(if (showArchive) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null) },
                    )
                    HorizontalDivider()
                }
                if (showArchive) items(archived, key = { it.id }) { item ->
                    ItemRow(item, distanceFrom(from, item), votes[item.id].orEmpty(), onClick = { onItem(item.id) }, onStatus = { vm.setItemStatus(item.id, it) })
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun ItemRow(
    item: ItemEntity,
    distance: Double?,
    votes: List<Pair<String, ItemStatus>>,
    onClick: () -> Unit,
    onStatus: (ItemStatus) -> Unit,
) {
    val done = item.status == ItemStatus.AGAIN || item.status.archived
    ListItem(
        // Done and dismissed places are dimmed, so what is left to do stands out.
        modifier = Modifier.clickable(onClick = onClick).alpha(if (done) 0.55f else 1f),
        leadingContent = { Icon(categoryIcon(item.category), null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = {
            Text(
                listOfNotNull(item.rank?.let { "$it." }, item.title).joinToString(" "),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            val line = listOfNotNull(
                item.region,
                distance?.let { Geo.formatDistance(it) },
                item.summary ?: item.subtitle,
            ).joinToString(" · ")
            Column {
                Text(line, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (votes.isNotEmpty()) VoteLine(votes)
            }
        },
        trailingContent = { StatusButton(item.status, onStatus) },
    )
}

@Composable
fun StatusButton(status: ItemStatus, onStatus: (ItemStatus) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(
                statusIcon(status), statusLabel(status),
                tint = when (status) {
                    ItemStatus.WANT -> MaterialTheme.colorScheme.secondary
                    ItemStatus.DONE, ItemStatus.AGAIN -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ItemStatus.entries.forEach { s ->
                DropdownMenuItem(
                    text = { Text(statusLabel(s)) },
                    leadingIcon = { Icon(statusIcon(s), null) },
                    onClick = { open = false; onStatus(s) },
                )
            }
        }
    }
}

@Composable
private fun DaysTab(vm: TripViewModel, onItem: (String) -> Unit) {
    val plans by vm.dayPlans.collectAsState()
    if (plans.isEmpty()) {
        Text(stringResource(R.string.no_day_plans), Modifier.padding(24.dp))
        return
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(plans, key = { it.plan.id }) { view ->
            val p = view.plan
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (p.suggested) AssistChip(onClick = {}, label = { Text(stringResource(R.string.suggested)) })
                    }
                    val info = listOfNotNull(p.weekday, p.drive, p.walking).joinToString(" · ")
                    if (info.isNotEmpty()) Text(info, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    view.items.forEachIndexed { i, item ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onItem(item.id) }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${i + 1}.", Modifier.width(28.dp))
                            Icon(categoryIcon(item.category), null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(item.title, Modifier.weight(1f))
                            Icon(statusIcon(item.status), null, Modifier.size(18.dp))
                        }
                    }
                    p.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun InfoTab(vm: TripViewModel) {
    val trip by vm.trip.collectAsState()
    val meta by vm.meta.collectAsState()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        trip?.summary?.let { item { Text(it, style = MaterialTheme.typography.bodyLarge) } }
        meta?.bases?.takeIf { it.isNotEmpty() }?.let { bases ->
            item { SectionTitle(stringResource(R.string.bases)) }
            items(bases) { b -> Text(listOfNotNull(b.name, b.address).joinToString(", ")) }
        }
        meta?.criteria?.takeIf { it.isNotEmpty() }?.let { list ->
            item { SectionTitle(stringResource(R.string.criteria)) }
            items(list) { c ->
                Column {
                    Text(c.label ?: c.id, style = MaterialTheme.typography.titleSmall)
                    c.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        meta?.notes?.takeIf { it.isNotEmpty() }?.let { notes ->
            item { SectionTitle(stringResource(R.string.notes)) }
            items(notes) { n ->
                Column {
                    n.title?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
                    n.text?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    confidenceLabel(n.confidence)?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                }
            }
        }
        meta?.sources?.takeIf { it.isNotEmpty() }?.let { sources ->
            item { SectionTitle(stringResource(R.string.sources)) }
            items(sources) { s -> LinkText(s.title ?: s.url ?: "", s.url) }
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

/** "Want: Anna, Ben · Maybe: Chris" */
@Composable
fun VoteLine(votes: List<Pair<String, ItemStatus>>) {
    val text = listOf(ItemStatus.WANT, ItemStatus.MAYBE, ItemStatus.AGAIN, ItemStatus.DONE, ItemStatus.NO).mapNotNull { s ->
        votes.filter { it.second == s }.takeIf { it.isNotEmpty() }?.let { v -> statusLabel(s) + ": " + v.joinToString(", ") { it.first } }
    }.joinToString(" · ")
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
}
