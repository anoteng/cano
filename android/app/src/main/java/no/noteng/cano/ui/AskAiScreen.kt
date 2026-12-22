package no.noteng.cano.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import no.noteng.cano.R
import no.noteng.cano.data.Repository
import no.noteng.cano.data.TripEntity
import no.noteng.cano.format.aiDocument
import no.noteng.cano.sync.RelayClient
import no.noteng.cano.sync.ShareRole
import java.text.DateFormat
import java.util.Date

/** A published AI page: readable by anyone with the URL until [expiresAt] (epoch seconds). */
data class AiLink(val id: String, val token: String, val expiresAt: Long, val url: String)

class AskAiViewModel(
    private val repo: Repository,
    private val prefs: SharedPreferences,
    private val instructions: String,
    val tripId: String,
    initialRequest: String = "",
    private val relay: RelayClient = RelayClient(),
) : ViewModel() {
    val trip: StateFlow<TripEntity?> = repo.trip(tripId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val request = MutableStateFlow(initialRequest)
    val includeNotes = MutableStateFlow(false)
    val link = MutableStateFlow(loadLink())
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    fun canImport(t: TripEntity?) = t != null && repo.role(t) != ShareRole.READ

    private fun loadLink(): AiLink? {
        val parts = prefs.getString(key(), null)?.split('|') ?: return null
        if (parts.size != 3) return null
        val expires = parts[2].toLongOrNull() ?: return null
        if (expires * 1000 < System.currentTimeMillis()) {
            prefs.edit().remove(key()).apply()
            return null
        }
        return AiLink(parts[0], parts[1], expires, relay.aiPageUrl(parts[0]))
    }

    private fun key() = "ai_link_$tripId"

    private suspend fun document(): String =
        aiDocument(instructions, repo.exportForAi(tripId, includeNotes.value))

    /** What to paste into the AI chat along with the link (or the whole document). */
    fun message(context: Context, url: String?): String {
        val ask = request.value.trim()
        return if (url != null) {
            context.getString(R.string.ai_link_message, url) + if (ask.isNotEmpty()) "\n\n$ask" else ""
        } else {
            ask
        }
    }

    fun copyDocument(context: Context) = viewModelScope.launch {
        error.value = null
        val text = runCatching { document() }.getOrElse { error.value = it.message; return@launch }
        val ask = message(context, null)
        val full = if (ask.isNotEmpty()) "$ask\n\n$text" else text
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Cano trip for AI", full))
        Toast.makeText(context, R.string.ai_copied, Toast.LENGTH_LONG).show()
    }

    fun createLink() = viewModelScope.launch {
        busy.value = true
        error.value = null
        try {
            link.value?.let { old -> runCatching { relay.deleteAiPage(old.id, old.token) } }
            val page = relay.createAiPage(document())
            prefs.edit().putString(key(), "${page.id}|${page.token}|${page.expires_at}").apply()
            link.value = AiLink(page.id, page.token, page.expires_at, relay.aiPageUrl(page.id))
        } catch (e: Exception) {
            error.value = e.message
        } finally {
            busy.value = false
        }
    }

    fun withdraw() = viewModelScope.launch {
        val l = link.value ?: return@launch
        busy.value = true
        error.value = null
        try {
            relay.deleteAiPage(l.id, l.token)
        } catch (e: no.noteng.cano.sync.RelayException) {
            if (e.code != 404) { error.value = e.message; busy.value = false; return@launch }
        } catch (e: Exception) {
            error.value = e.message; busy.value = false; return@launch
        }
        prefs.edit().remove(key()).apply()
        link.value = null
        busy.value = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AskAiScreen(vm: AskAiViewModel, onBack: () -> Unit, onImport: () -> Unit) {
    val context = LocalContext.current
    val trip by vm.trip.collectAsState()
    val request by vm.request.collectAsState()
    val includeNotes by vm.includeNotes.collectAsState()
    val link by vm.link.collectAsState()
    val busy by vm.busy.collectAsState()
    val error by vm.error.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.ask_ai_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, null) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.ask_ai_explain), style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                value = request,
                onValueChange = { vm.request.value = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                label = { Text(stringResource(R.string.ask_ai_request)) },
                placeholder = { Text(stringResource(R.string.ask_ai_request_hint)) },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = includeNotes, onCheckedChange = { vm.includeNotes.value = it })
                Text(stringResource(R.string.ask_ai_include_notes))
            }

            Text(stringResource(R.string.ask_ai_copy_heading), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.ask_ai_copy_explain), style = MaterialTheme.typography.bodySmall)
            Button(onClick = { vm.copyDocument(context) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ask_ai_copy))
            }

            HorizontalDivider()
            Text(stringResource(R.string.ask_ai_link_heading), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.ask_ai_link_explain), style = MaterialTheme.typography.bodySmall)
            val l = link
            if (l == null) {
                OutlinedButton(onClick = vm::createLink, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.Link, null); Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.ask_ai_create_link))
                }
            } else {
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(l.url, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(
                                R.string.ask_ai_link_expires,
                                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(l.expiresAt * 1000)),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Cano AI link", vm.message(context, l.url)))
                                Toast.makeText(context, R.string.ai_message_copied, Toast.LENGTH_SHORT).show()
                            }) { Text(stringResource(R.string.ask_ai_copy_message)) }
                            OutlinedButton(onClick = { shareText(context, vm.message(context, l.url)) }) {
                                Text(stringResource(R.string.send_link))
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = vm::createLink, enabled = !busy) { Text(stringResource(R.string.ask_ai_refresh_link)) }
                            TextButton(onClick = vm::withdraw, enabled = !busy) { Text(stringResource(R.string.ask_ai_withdraw)) }
                        }
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            if (vm.canImport(trip)) {
                HorizontalDivider()
                Text(stringResource(R.string.ask_ai_answer_explain), style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(onClick = onImport, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.FileDownload, null); Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.ask_ai_import_answer))
                }
            }
        }
    }
}
