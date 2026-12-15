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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        val repo = (application as CanoApp).repository

        setContent {
            CanoTheme {
                val nav = rememberNavController()
                val shared by incoming.collectAsState()

                LaunchedEffect(Unit) {
                    if (incoming.value == null) repo.pinnedTripId()?.let { nav.navigate("trip/$it") }
                }
                LaunchedEffect(shared) { if (shared != null) nav.navigate("import") }

                NavHost(nav, startDestination = "trips") {
                    composable("trips") {
                        TripsScreen(
                            vm = viewModel { TripsViewModel(repo) },
                            onOpen = { nav.navigate("trip/$it") },
                            onImport = { nav.navigate("import") },
                        )
                    }
                    composable("trip/{id}", listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                        val id = entry.arguments!!.getString("id")!!
                        TripScreen(
                            vm = viewModel { TripViewModel(repo, id) { currentLocation(applicationContext) } },
                            onBack = { if (!nav.popBackStack()) finish() },
                            onItem = { nav.navigate("item/$it") },
                            onImport = { nav.navigate("import") },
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
                    composable("import") {
                        val vm = viewModel { ImportViewModel(repo) }
                        LaunchedEffect(shared) {
                            shared?.let { vm.setText(it); vm.parse(); incoming.value = null }
                        }
                        ImportScreen(
                            vm = vm,
                            onBack = { nav.popBackStack() },
                            onDone = { tripId ->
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
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { incoming.value = it }
            Intent.ACTION_VIEW -> intent.data?.let { uri ->
                runCatching {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()?.let { incoming.value = it }
            }
        }
    }
}
