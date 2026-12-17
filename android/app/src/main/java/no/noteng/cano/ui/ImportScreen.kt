package no.noteng.cano.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import no.noteng.cano.R
import no.noteng.cano.format.ParseResult

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(vm: ImportViewModel, onBack: () -> Unit, onDone: (String) -> Unit) {
    val context = LocalContext.current
    val text by vm.text.collectAsState()
    val result by vm.result.collectAsState()
    val target by vm.target.collectAsState()
    val trips by vm.trips.collectAsState()
    val done by vm.done.collectAsState()
    val importError by vm.error.collectAsState()

    LaunchedEffect(done) { done?.let { onDone(it.tripId) } }

    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { vm.setText(it.readText()) }
        vm.parse()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.import_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, null) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.import_help), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.let { vm.setText(it); vm.parse() }
                }) {
                    Icon(Icons.Outlined.ContentPaste, null); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.paste))
                }
                OutlinedButton(onClick = { openFile.launch(arrayOf("application/json", "text/*")) }) {
                    Icon(Icons.Outlined.FolderOpen, null); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.open_file))
                }
            }
            OutlinedTextField(
                value = text,
                onValueChange = vm::setText,
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 240.dp),
                label = { Text(stringResource(R.string.import_text_label)) },
            )
            if (result == null) {
                Button(onClick = vm::parse, enabled = text.isNotBlank()) { Text(stringResource(R.string.check)) }
            }

            when (val r = result) {
                is ParseResult.Error -> Text(r.message, color = MaterialTheme.colorScheme.error)
                is ParseResult.Ok -> {
                    val doc = r.document
                    ElevatedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            if (doc.isUpdate) {
                                Text(
                                    stringResource(R.string.import_update_counts, doc.items.size, doc.remove.size, doc.dayPlans.size + doc.removeDayPlans.size),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(stringResource(R.string.import_update_note), style = MaterialTheme.typography.bodySmall)
                            } else {
                                Text(doc.trip.title ?: "", style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(R.string.import_counts, doc.items.size, doc.dayPlans.size))
                            }
                        }
                    }
                    if (r.warnings.isNotEmpty()) {
                        Text(stringResource(R.string.warnings), style = MaterialTheme.typography.titleSmall)
                        r.warnings.take(20).forEach { w -> Text("• $w", style = MaterialTheme.typography.bodySmall) }
                        if (r.warnings.size > 20) Text("…", style = MaterialTheme.typography.bodySmall)
                    }
                    Text(stringResource(R.string.import_into), style = MaterialTheme.typography.titleSmall)
                    if (!doc.isUpdate) {
                        TargetOption(stringResource(R.string.new_trip), target == null) { vm.target.value = null }
                    }
                    trips.forEach { t -> TargetOption(t.title, target == t.id) { vm.target.value = t.id } }
                    if (doc.isUpdate && target == null) {
                        Text(stringResource(R.string.import_update_needs_trip), color = MaterialTheme.colorScheme.error)
                    } else if (target != null && !doc.isUpdate) {
                        Text(stringResource(R.string.merge_note), style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = vm::import, enabled = !(doc.isUpdate && target == null), modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.import_action))
                    }
                    importError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                null -> {}
            }
        }
    }
}

@Composable
private fun TargetOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label)
    }
}
