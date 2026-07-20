package com.smartcodex.watch

import android.Manifest
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.smartcodex.watch.data.Api
import com.smartcodex.watch.data.Settings
import com.smartcodex.watch.notify.ListenerService
import com.smartcodex.watch.ui.CodexTheme
import com.smartcodex.watch.ui.ConversationScreen
import com.smartcodex.watch.ui.ProjectsScreen
import com.smartcodex.watch.ui.SettingsScreen
import com.smartcodex.watch.ui.ThreadsScreen

private fun enc(s: String): String =
    Base64.encodeToString(s.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

private fun dec(s: String): String =
    String(Base64.decode(s, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))

class MainActivity : ComponentActivity() {
    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) ListenerService.start(this)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        ) {
            ListenerService.start(this)
        } else {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val deepLinkThreadId = intent.getStringExtra("threadId")
        setContent {
            CodexTheme {
                WatchApp(deepLinkThreadId)
            }
        }
    }
}

/**
 * Request and hold the Wi-Fi network. On Wear OS the default network is the
 * phone's Bluetooth proxy which cannot reach LAN hosts; holding this request
 * also keeps Wi-Fi awake while the app is in the foreground.
 */
@Composable
private fun rememberWifiNetwork(): Network? {
    val context = LocalContext.current
    var network by remember { mutableStateOf<Network?>(null) }
    DisposableEffect(Unit) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                network = n
            }

            override fun onLost(n: Network) {
                if (network == n) network = null
            }
        }
        cm.requestNetwork(request, callback)
        onDispose { cm.unregisterNetworkCallback(callback) }
    }
    return network
}

@Composable
fun WatchApp(deepLinkThreadId: String? = null) {
    val context = LocalContext.current
    val baseUrl by Settings.baseUrl(context).collectAsStateWithLifecycle(Settings.DEFAULT_BASE_URL)
    val wifi = rememberWifiNetwork()
    val api = remember(baseUrl, wifi) { Api(baseUrl, wifi) }
    val nav: NavHostController = rememberSwipeDismissableNavController()

    LaunchedEffect(deepLinkThreadId) {
        if (deepLinkThreadId != null) nav.navigate("conversation/$deepLinkThreadId")
    }

    Scaffold(timeText = { TimeText() }) {
        SwipeDismissableNavHost(navController = nav, startDestination = "projects") {
            composable("projects") {
                ProjectsScreen(
                    api = api,
                    onOpenProject = { p ->
                        val cwdArg = enc(p.cwd ?: "")
                        val nameArg = enc(p.name)
                        nav.navigate("threads/$cwdArg/$nameArg")
                    },
                    onOpenSettings = { nav.navigate("settings") },
                )
            }
            composable("threads/{cwd}/{name}") { backStack ->
                val cwd = dec(backStack.arguments?.getString("cwd") ?: "")
                val name = dec(backStack.arguments?.getString("name") ?: "")
                ThreadsScreen(
                    api = api,
                    cwd = cwd,
                    projectName = name.ifEmpty { "Threads" },
                    onOpenThread = { t -> nav.navigate("conversation/${t.id}") },
                )
            }
            composable("conversation/{threadId}") { backStack ->
                val threadId = backStack.arguments?.getString("threadId") ?: return@composable
                ConversationScreen(api = api, threadId = threadId)
            }
            composable("settings") {
                SettingsScreen(currentBaseUrl = baseUrl, onSaved = { nav.popBackStack() })
            }
        }
    }
}
