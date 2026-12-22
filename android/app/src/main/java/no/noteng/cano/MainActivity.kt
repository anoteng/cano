package no.noteng.cano

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.flow.MutableStateFlow
import no.noteng.cano.ui.*

class MainActivity : ComponentActivity() {
    /** Text shared into the app (from an AI chat or a .json file), waiting for the import screen. */
    private val incoming = MutableStateFlow<String?>(null)
    /** A share link opened from a message, QR scan or the landing page. */
    private val joinLink = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        val app = application as CanoApp
        val repo = app.repository

        setContent {
            CanoTheme {
                val nav = rememberNavController()
                val shared by incoming.collectAsState()
                val link by joinLink.collectAsState()
                LaunchedEffect(link) { if (link != null) nav.navigate("join") }

                LaunchedEffect(Unit) {
                    if (incoming.value == null && joinLink.value == null) repo.pinnedTripId()?.let { nav.navigate("trip/$it") }
                }
                LaunchedEffect(shared) { if (shared != null) nav.navigate("import") }

                NavHost(nav, startDestination = "trips") {
                    composable("trips") {
                        TripsScreen(
                            vm = viewModel { TripsViewModel(repo) },
                            onOpen = { nav.navigate("trip/$it") },
                            onImport = { nav.navigate("import") },
                            onJoin = { joinLink.value = it },
                        )
                    }
                    composable("trip/{id}", listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                        val id = entry.arguments!!.getString("id")!!
                        TripScreen(
                            vm = viewModel { TripViewModel(repo, id) { currentLocation(applicationContext) } },
                            onBack = { if (!nav.popBackStack()) finish() },
                            onItem = { nav.navigate("item/$it") },
                            onImport = { nav.navigate("import?trip=$id") },
                            onShare = { nav.navigate("share/$id") },
                            onAskAi = { nav.navigate("ai/$id") },
                            onTransport = { nav.navigate("transport/$id") },
                        )
                    }
                    composable("transport/{id}", listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                        val id = entry.arguments!!.getString("id")!!
                        val ask = getString(R.string.transport_ai_request)
                        TransportScreen(
                            vm = viewModel { TransportViewModel(repo, app.reminders, id) },
                            onBack = { nav.popBackStack() },
                            onAskAi = { nav.navigate("ai/$id?ask=${android.net.Uri.encode(ask)}") },
                        )
                    }
                    composable(
                        "ai/{id}?ask={ask}",
                        listOf(
                            navArgument("id") { type = NavType.StringType },
                            navArgument("ask") { type = NavType.StringType; nullable = true; defaultValue = null },
                        ),
                    ) { entry ->
                        val id = entry.arguments!!.getString("id")!!
                        val ask = entry.arguments?.getString("ask").orEmpty()
                        AskAiScreen(
                            vm = viewModel {
                                AskAiViewModel(
                                    repo,
                                    getSharedPreferences("cano", MODE_PRIVATE),
                                    formatInstructions(applicationContext),
                                    id,
                                    ask,
                                )
                            },
                            onBack = { nav.popBackStack() },
                            onImport = { nav.navigate("import?trip=$id") },
                        )
                    }
                    composable("item/{id}", listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                        val id = entry.arguments!!.getString("id")!!
                        ItemScreen(
                            vm = viewModel { ItemViewModel(repo, id) },
                            onBack = { nav.popBackStack() },
                            onItem = { nav.navigate("item/$it") },
                        )
                    }
                    composable("share/{id}", listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                        val id = entry.arguments!!.getString("id")!!
                        ShareScreen(vm = viewModel { ShareViewModel(repo, app.sync, id) }, onBack = { nav.popBackStack() })
                    }
                    composable("join") {
                        val current = link ?: ""
                        JoinScreen(
                            vm = viewModel { JoinViewModel(repo, app.sync, current) },
                            onBack = { joinLink.value = null; if (!nav.popBackStack()) finish() },
                            onJoined = { tripId ->
                                joinLink.value = null
                                nav.navigate("trip/$tripId") { popUpTo("trips") }
                            },
                        )
                    }
                    composable(
                        "import?trip={trip}",
                        listOf(navArgument("trip") { type = NavType.StringType; nullable = true; defaultValue = null }),
                    ) { entry ->
                        val preferred = entry.arguments?.getString("trip")
                        val vm = viewModel { ImportViewModel(repo, preferred) }
                        LaunchedEffect(shared) {
                            shared?.let { vm.setText(it); vm.parse(); incoming.value = null }
                        }
                        ImportScreen(
                            vm = vm,
                            onBack = { nav.popBackStack() },
                            onDone = { tripId ->
                                app.reminders.rescheduleAsync()
                                nav.navigate("trip/$tripId") { popUpTo("trips") }
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
                // A share link sent as text joins; anything else is an AI answer to import.
                if (no.noteng.cano.sync.ShareKeys.parseLink(text) != null && !text.trimStart().startsWith("{")) joinLink.value = text
                else incoming.value = text
            }
            Intent.ACTION_VIEW -> intent.data?.let { uri ->
                if (uri.scheme == "cano" || uri.host == "cano.noteng.no") {
                    joinLink.value = uri.toString()
                    return
                }
                runCatching {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()?.let { incoming.value = it }
            }
        }
    }
}
