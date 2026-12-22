package no.noteng.cano.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import no.noteng.cano.R
import no.noteng.cano.Reminders
import no.noteng.cano.data.LegPlan
import no.noteng.cano.data.OnwardPlan
import no.noteng.cano.data.Repository
import no.noteng.cano.data.Transport
import no.noteng.cano.data.TransportWarning
import no.noteng.cano.sync.ShareRole
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

class TransportViewModel(private val repo: Repository, private val reminders: Reminders, val tripId: String) : ViewModel() {
    val plans: StateFlow<List<LegPlan>?> = repo.trip(tripId)
        .map { t -> t?.let { repo.tripMeta(it)?.transport }?.let { Transport.plans(it) } ?: emptyList() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val canEdit: StateFlow<Boolean> = repo.trip(tripId).map { t -> t != null && repo.role(t) != ShareRole.READ }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val remind = MutableStateFlow(reminders.enabled(tripId))

    fun setRemind(on: Boolean) {
        remind.value = on
        reminders.setEnabled(tripId, on)
    }
}

private val clock = DateTimeFormatter.ofPattern("HH:mm")
private val day = DateTimeFormatter.ofPattern("EEE d MMM")

private fun hm(t: OffsetDateTime?) = t?.format(clock) ?: "–"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransportScreen(vm: TransportViewModel, onBack: () -> Unit, onAskAi: () -> Unit) {
    val plans by vm.plans.collectAsState()
    val remind by vm.remind.collectAsState()
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.setRemind(granted)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.transport_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, null) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val list = plans ?: return@Column
            if (list.isEmpty()) {
                Text(stringResource(R.string.transport_empty))
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.transport_remind))
                        Text(
                            stringResource(R.string.transport_remind_explain),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(remind, onCheckedChange = { on ->
                        if (on && Build.VERSION.SDK_INT >= 33 && !Reminders.canNotify(context)) {
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else vm.setRemind(on)
                    })
                }
                list.forEach { LegCard(it) }
                Text(
                    stringResource(R.string.transport_times_local),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (vm.canEdit.collectAsState().value) {
                OutlinedButton(onClick = onAskAi) {
                    Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (list.isEmpty()) R.string.transport_add else R.string.transport_update))
                }
            }
        }
    }
}

@Composable
private fun LegCard(p: LegPlan) {
    val leg = p.leg
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val direction = when (leg.direction) {
                "outbound" -> stringResource(R.string.transport_outbound)
                "return" -> stringResource(R.string.transport_return)
                else -> null
            }
            Text(
                listOfNotNull(direction, p.departs?.format(day)).joinToString(" · "),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                "${leg.from?.code ?: leg.from?.name ?: "?"} → ${leg.to?.code ?: leg.to?.name ?: "?"}",
                style = MaterialTheme.typography.titleLarge,
            )
            listOfNotNull(leg.carrier, leg.number).joinToString(" ").takeIf { it.isNotEmpty() }?.let {
                Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // Getting there
            leg.getThere?.let { g ->
                Line(Icons.Outlined.DirectionsCar, buildString {
                    append(stringResource(R.string.transport_leave_by, hm(p.leaveBy)))
                    if (p.leaveLatest != null && p.leaveLatest != p.leaveBy) append(" " + stringResource(R.string.transport_at_latest, hm(p.leaveLatest)))
                }, bold = true)
                Detail(listOfNotNull(g.description, g.minutes?.let { stringResource(R.string.transport_minutes, it) }).joinToString(", "))
            }
            if (p.beThereBy != null && p.beThereBy != p.departs) {
                Line(Icons.Outlined.Place, buildString {
                    append(stringResource(R.string.transport_be_there, leg.from?.code ?: leg.from?.name ?: "", hm(p.beThereBy)))
                    if (p.beThereLatest != null && p.beThereLatest != p.beThereBy) append(" " + stringResource(R.string.transport_at_latest, hm(p.beThereLatest)))
                }, bold = leg.getThere == null)
            }
            Line(Icons.Outlined.Schedule, listOfNotNull(
                p.boarding?.let { stringResource(R.string.transport_boarding, hm(it)) },
                stringResource(R.string.transport_departs, hm(p.departs)),
                stringResource(R.string.transport_arrives, hm(p.arrives)),
            ).joinToString(" · "))

            // Going on
            if (p.onward.isNotEmpty()) {
                Text(stringResource(R.string.transport_onward), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                p.onward.forEach { OnwardRow(it) }
            }
            p.endsAt?.let { Line(Icons.Outlined.Home, stringResource(R.string.transport_ends_at, hm(it)), bold = true) }
            p.warnings.forEach { w ->
                Line(
                    Icons.Outlined.Warning,
                    stringResource(
                        when (w) {
                            TransportWarning.MISSED_LAST_CONNECTION -> R.string.transport_warn_missed
                            TransportWarning.TIGHT_CONNECTION -> R.string.transport_warn_tight
                            TransportWarning.LATE_HOME -> R.string.transport_warn_late
                        }
                    ),
                    error = true,
                )
            }
            leg.note?.let { Detail(it) }
        }
    }
}

@Composable
private fun OnwardRow(o: OnwardPlan) {
    val c = o.connection
    val uri = LocalUriHandler.current
    val title = listOfNotNull(c.description ?: c.by, c.minutes?.let { stringResource(R.string.transport_minutes, it) }).joinToString(", ")
    val status = when (o.reachable) {
        true -> stringResource(R.string.transport_last_ok, hm(o.lastDeparture), o.marginMinutes ?: 0)
        false -> stringResource(R.string.transport_last_missed, hm(o.lastDeparture))
        null -> null
    }
    Line(
        when (c.by) {
            "train" -> Icons.Outlined.Train
            "bus", "shuttle" -> Icons.Outlined.DirectionsBus
            "walk" -> Icons.Outlined.DirectionsWalk
            "taxi" -> Icons.Outlined.LocalTaxi
            else -> Icons.Outlined.DirectionsCar
        },
        title,
        error = o.reachable == false,
    )
    listOfNotNull(status, c.cost).joinToString(" · ").takeIf { it.isNotEmpty() }?.let { Detail(it, error = o.reachable == false) }
    c.url?.let { url -> TextButton(onClick = { runCatching { uri.openUri(url) } }) { Text(stringResource(R.string.transport_timetable)) } }
}

@Composable
private fun Line(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, bold: Boolean = false, error: Boolean = false) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, null, Modifier.size(20.dp).padding(top = 2.dp), tint = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Text(
            text,
            fontWeight = if (bold) FontWeight.SemiBold else null,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun Detail(text: String, error: Boolean = false) {
    if (text.isBlank()) return
    Text(
        text,
        Modifier.padding(start = 30.dp),
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
