package com.smartcodex.watch.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.IBinder
import com.smartcodex.watch.MainActivity
import com.smartcodex.watch.R
import com.smartcodex.watch.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

private const val ONGOING_CHANNEL = "codex_listener"
private const val REPLY_CHANNEL = "codex_replies"
private const val ONGOING_ID = 1

/**
 * Foreground service holding a WebSocket to the bridge; posts a notification
 * whenever a Codex turn completes (from the watch, the Mac app, or the CLI).
 * Delivery needs Wi-Fi, so events are received while the watch is awake or
 * charging; the bridge keeps state so nothing crashes when we reconnect.
 */
class ListenerService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    // The network request must stay registered while sockets are in use,
    // otherwise connections fail with EPERM. Held for the service lifetime.
    private val wifi = MutableStateFlow<Network?>(null)
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        startForeground(ONGOING_ID, ongoingNotification())

        val cm = getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                wifi.value = n
            }

            override fun onLost(n: Network) {
                if (wifi.value == n) wifi.value = null
            }
        }
        netCallback = cb
        cm.requestNetwork(
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build(),
            cb,
        )

        scope.launch { runLoop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        netCallback?.let {
            runCatching {
                getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it)
            }
        }
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runLoop() {
        while (true) {
            try {
                val network = wifi.filterNotNull().first()
                val baseUrl = Settings.baseUrl(this).first()
                listen(baseUrl, network)
            } catch (_: Exception) {
                // fall through to retry
            }
            delay(10_000)
        }
    }

    /** Connect to the bridge's global WS and emit notifications until it drops. */
    private suspend fun listen(baseUrl: String, network: Network) {
        val client = OkHttpClient.Builder()
            .socketFactory(network.socketFactory)
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String) =
                    network.getAllByName(hostname).toList()
            })
            .pingInterval(30, TimeUnit.SECONDS)
            .build()
        val wsUrl = baseUrl.replaceFirst("http", "ws") + "/ws"

        callbackFlow {
            val ws = client.newWebSocket(
                Request.Builder().url(wsUrl).build(),
                object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        trySend(text)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        close(t)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        close()
                    }
                },
            )
            awaitClose { ws.cancel() }
        }.collect { text ->
            val msg = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: return@collect
            if (msg["method"]?.jsonPrimitive?.content != "thread/idle") return@collect
            val params = msg["params"]?.jsonObject ?: return@collect
            val threadId = params["threadId"]?.jsonPrimitive?.content ?: return@collect
            val title = params["title"]?.jsonPrimitive?.content ?: "Codex"
            val body = params["text"]?.jsonPrimitive?.content.orEmpty()
                .ifEmpty { "Codex finished working" }
            notifyReply(threadId, title, body)
        }
    }

    private fun notifyReply(threadId: String, title: String, text: String) {
        val open = PendingIntent.getActivity(
            this,
            threadId.hashCode(),
            Intent(this, MainActivity::class.java)
                .putExtra("threadId", threadId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, REPLY_CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java)
            .notify(threadId.hashCode(), notification)
    }

    private fun ongoingNotification(): Notification =
        Notification.Builder(this, ONGOING_CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Codex")
            .setContentText("Watching for replies")
            .setOngoing(true)
            .build()

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(ONGOING_CHANNEL, "Codex listener", NotificationManager.IMPORTANCE_MIN)
        )
        nm.createNotificationChannel(
            NotificationChannel(REPLY_CHANNEL, "Codex replies", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    companion object {
        fun start(context: Context) {
            context.startForegroundService(Intent(context, ListenerService::class.java))
        }
    }
}
