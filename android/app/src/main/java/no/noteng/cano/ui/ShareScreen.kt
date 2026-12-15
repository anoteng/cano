package no.noteng.cano.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import no.noteng.cano.R
import no.noteng.cano.data.MemberEntity
import no.noteng.cano.data.Repository
import no.noteng.cano.data.TripEntity
import no.noteng.cano.sync.ShareRole
import no.noteng.cano.sync.SyncEngine
import java.text.DateFormat
import java.util.Date

fun qrBitmap(text: String, size: Int = 720): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

fun copyText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, R.string.link_copied, Toast.LENGTH_SHORT).show()
}

fun shareText(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
    context.startActivity(Intent.createChooser(send, null))
}

class ShareViewModel(private val repo: Repository, private val engine: SyncEngine, val tripId: String) : ViewModel() {
    val trip: StateFlow<TripEntity?> = repo.trip(tripId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val members: StateFlow<List<MemberEntity>> = repo.members(tripId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val name = MutableStateFlow("")
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch { name.value = repo.getTrip(tripId)?.myName ?: repo.lastName() ?: "" }
    }

    private fun run(block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        error.value = null
        viewModelScope.launch {
            try { block() } catch (e: Exception) { error.value = e.message } finally { busy.value = false }
        }
    }

    fun start() = run { engine.share(tripId, name.value.trim()) }
    fun rename() = run { engine.recordName(tripId, name.value.trim()) }
    fun newLinks() = run { engine.newLinks(tripId) }
    fun stop() = run { engine.leave(tripId) }
    fun syncNow() = run { engine.sync(tripId) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareScreen(vm: ShareViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val trip by vm.trip.collectAsState()
    val members by vm.members.collectAsState()
    val name by vm.name.collectAsState()
    val busy by vm.busy.collectAsState()
    val error by vm.error.collectAsState()
    val t = trip ?: return
    val keys = remember(t.shareId, t.shareSecret) {
        t.shareId?.let { id -> t.shareSecret?.let { no.noteng.cano.sync.ShareKeys.fromFragment(id, it) } }
    }
    var confirm by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.share_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, null) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { vm.name.value = it.take(40) },
                label = { Text(stringResource(R.string.your_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    if (keys != null && name.isNotBlank() && name.trim() != t.myName) {
                        IconButton(onClick = vm::rename) { Icon(Icons.Outlined.Save, stringResource(R.string.save)) }
                    }
                },
            )

            if (keys == null) {
                Text(stringResource(R.string.share_explain), style = MaterialTheme.typography.bodyMedium)
                Button(onClick = vm::start, enabled = name.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.start_sharing))
                }
            } else {
                var showWrite by rememberSaveable { mutableStateOf(false) }
                val canWrite = keys.role == ShareRole.WRITE
                if (canWrite) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        SegmentedButton(!showWrite, { showWrite = false }, SegmentedButtonDefaults.itemShape(0, 2)) {
                            Text(stringResource(R.string.link_vote))
                        }
                        SegmentedButton(showWrite, { showWrite = true }, SegmentedButtonDefaults.itemShape(1, 2)) {
                            Text(stringResource(R.string.link_edit))
                        }
                    }
                }
                val link = if (showWrite && canWrite) keys.writeLink!! else keys.readLink
                Text(
                    stringResource(if (showWrite && canWrite) R.string.link_edit_explain else R.string.link_vote_explain),
                    style = MaterialTheme.typography.bodyMedium,
                )
                val qr = remember(link) { qrBitmap(link).asImageBitmap() }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(qr, null, Modifier.size(260.dp).background(androidx.compose.ui.graphics.Color.White).padding(8.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { copyText(context, "Cano link", link) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.copy_link))
                    }
                    Button(onClick = { shareText(context, context.getString(R.string.share_message, t.title, link)) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.Share, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.send_link))
                    }
                }

                SyncStatus(t, onSync = vm::syncNow, busy = busy)

                SectionTitle(stringResource(R.string.members, members.size))
                members.forEach { m ->
                    Text(m.name + if (m.memberId == t.memberId) " (${stringResource(R.string.you)})" else "")
                }

                HorizontalDivider()
                if (canWrite) TextButton(onClick = { confirm = "new" }) {
                    Icon(Icons.Outlined.Autorenew, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.new_links))
                }
                TextButton(onClick = { confirm = "stop" }) {
                    Icon(Icons.Outlined.LinkOff, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.stop_sharing))
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }

    confirm?.let { what ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(if (what == "new") R.string.new_links else R.string.stop_sharing)) },
            text = { Text(stringResource(if (what == "new") R.string.new_links_explain else R.string.stop_sharing_explain)) },
            confirmButton = {
                TextButton(onClick = { if (what == "new") vm.newLinks() else vm.stop(); confirm = null }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
fun SyncStatus(t: TripEntity, onSync: () -> Unit, busy: Boolean) {
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            when {
                t.syncError == SyncEngine.EXPIRED -> Text(stringResource(R.string.sync_expired), color = MaterialTheme.colorScheme.error)
                t.syncError != null -> Text(stringResource(R.string.sync_failed, t.syncError), color = MaterialTheme.colorScheme.error)
                t.lastSyncAt != null -> Text(stringResource(R.string.synced_at, fmt.format(Date(t.lastSyncAt))), style = MaterialTheme.typography.bodySmall)
            }
            t.shareExpiresAt?.let {
                Text(stringResource(R.string.kept_until, fmt.format(Date(it * 1000))), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconButton(onClick = onSync, enabled = !busy) { Icon(Icons.Outlined.Sync, stringResource(R.string.sync_now)) }
    }
}

class JoinViewModel(private val repo: Repository, private val engine: SyncEngine, val link: String) : ViewModel() {
    val name = MutableStateFlow("")
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val joined = MutableStateFlow<String?>(null)
    val valid = no.noteng.cano.sync.ShareKeys.parseLink(link)

    init {
        viewModelScope.launch { name.value = repo.lastName() ?: "" }
    }

    fun join() {
        if (busy.value) return
        busy.value = true
        error.value = null
        viewModelScope.launch {
            try { joined.value = engine.join(link, name.value.trim()) }
            catch (e: Exception) { error.value = e.message }
            finally { busy.value = false }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JoinScreen(vm: JoinViewModel, onBack: () -> Unit, onJoined: (String) -> Unit) {
    val name by vm.name.collectAsState()
    val busy by vm.busy.collectAsState()
    val error by vm.error.collectAsState()
    val joined by vm.joined.collectAsState()
    LaunchedEffect(joined) { joined?.let(onJoined) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.join_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, null) } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val keys = vm.valid
            if (keys == null) {
                Text(stringResource(R.string.not_a_link), color = MaterialTheme.colorScheme.error)
                return@Column
            }
            Text(
                stringResource(if (keys.role == ShareRole.WRITE) R.string.join_explain_edit else R.string.join_explain_vote),
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = name,
                onValueChange = { vm.name.value = it.take(40) },
                label = { Text(stringResource(R.string.your_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = vm::join, enabled = name.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.join_action))
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
