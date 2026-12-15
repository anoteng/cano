package no.noteng.cano.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.noteng.cano.R
import no.noteng.cano.data.TripStatus

fun formatInstructions(context: Context): String =
    context.assets.open("FORMAT.md").bufferedReader().use { it.readText() }

fun copyInstructions(context: Context) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Cano format", formatInstructions(context)))
    Toast.makeText(context, R.string.instructions_copied, Toast.LENGTH_SHORT).show()
}

fun shareInstructions(context: Context) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, formatInstructions(context))
    }
    context.startActivity(Intent.createChooser(send, context.getString(R.string.share_instructions)))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripsScreen(vm: TripsViewModel, onOpen: (String) -> Unit, onImport: () -> Unit, onJoin: (String) -> Unit) {
    val rows by vm.trips.collectAsState()
    val context = LocalContext.current
    var showArchive by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.trips_title)) },
                actions = {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, null) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.join_from_clipboard)) },
                            leadingIcon = { Icon(Icons.Outlined.GroupAdd, null) },
                            onClick = {
                                menu = false
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                onJoin(cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: "")
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.copy_instructions)) },
                            leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                            onClick = { menu = false; copyInstructions(context) },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.share_instructions)) },
                            leadingIcon = { Icon(Icons.Outlined.Share, null) },
                            onClick = { menu = false; shareInstructions(context) },
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onImport,
                icon = { Icon(Icons.Outlined.FileDownload, null) },
                text = { Text(stringResource(R.string.import_action)) },
            )
        },
    ) { padding ->
        val all = rows ?: return@Scaffold
        val active = all.filter { it.trip.status != TripStatus.ARCHIVED }
        val archived = all.filter { it.trip.status == TripStatus.ARCHIVED }
        if (all.isEmpty()) {
            EmptyTrips(Modifier.padding(padding), onCopy = { copyInstructions(context) }, onShare = { shareInstructions(context) })
            return@Scaffold
        }
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(active, key = { it.trip.id }) { row ->
                TripCard(row, vm, onOpen, onDelete = { confirmDelete = it })
            }
            if (archived.isNotEmpty()) {
                item {
                    TextButton(onClick = { showArchive = !showArchive }) {
                        Icon(Icons.Outlined.Inventory2, null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.archive_count, archived.size))
                    }
                }
                if (showArchive) items(archived, key = { it.trip.id }) { row ->
                    TripCard(row, vm, onOpen, onDelete = { confirmDelete = it })
                }
            }
        }
    }

    confirmDelete?.let { id ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.delete_trip_title)) },
            text = { Text(stringResource(R.string.delete_trip_text)) },
            confirmButton = {
                TextButton(onClick = { vm.delete(id); confirmDelete = null }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun TripCard(row: TripRow, vm: TripsViewModel, onOpen: (String) -> Unit, onDelete: (String) -> Unit) {
    val trip = row.trip
    var menu by remember { mutableStateOf(false) }
    ElevatedCard(Modifier.fillMaxWidth().clickable { onOpen(trip.id) }) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (trip.pinned) {
                        Icon(Icons.Filled.PushPin, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(trip.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                val sub = listOfNotNull(
                    trip.destination?.takeIf { it != trip.title },
                    listOfNotNull(trip.startDate, trip.endDate).joinToString(" – ").ifEmpty { null },
                ).joinToString(" · ")
                if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium)
                row.count?.let {
                    Text(
                        stringResource(R.string.trip_counts, it.total, it.want, it.done),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, null) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (trip.status != TripStatus.ARCHIVED) DropdownMenuItem(
                        text = { Text(stringResource(if (trip.pinned) R.string.unpin else R.string.pin)) },
                        onClick = { menu = false; vm.setPinned(trip.id, !trip.pinned) },
                    )
                    if (trip.status == TripStatus.ARCHIVED) DropdownMenuItem(
                        text = { Text(stringResource(R.string.restore)) },
                        onClick = { menu = false; vm.setStatus(trip.id, TripStatus.PLANNING) },
                    ) else DropdownMenuItem(
                        text = { Text(stringResource(R.string.archive)) },
                        onClick = { menu = false; vm.setStatus(trip.id, TripStatus.ARCHIVED) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete)) },
                        onClick = { menu = false; onDelete(trip.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyTrips(modifier: Modifier, onCopy: () -> Unit, onShare: () -> Unit) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.Luggage, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.empty_title), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.empty_text), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onCopy) { Text(stringResource(R.string.copy_instructions)) }
            OutlinedButton(onClick = onShare) { Text(stringResource(R.string.share_instructions)) }
        }
    }
}
