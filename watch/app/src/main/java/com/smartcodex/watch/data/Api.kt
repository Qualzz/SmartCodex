package com.smartcodex.watch.data

import android.net.Network
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Simplified live events coming from the bridge WebSocket. */
sealed class LiveEvent {
    data class AgentDelta(val delta: String) : LiveEvent()
    data class AgentMessageDone(val text: String) : LiveEvent()
    data class ToolActivity(val kind: String, val text: String) : LiveEvent()
    data class TurnCompleted(val status: String) : LiveEvent()
    data object TurnStarted : LiveEvent()
}

/**
 * @param network Wi-Fi network to bind sockets to. On Wear OS the default
 * network is the phone's Bluetooth proxy, which cannot reach LAN addresses.
 */
class Api(private val baseUrl: String, network: Network? = null) {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .apply {
            if (network != null) {
                socketFactory(network.socketFactory)
                dns(object : okhttp3.Dns {
                    override fun lookup(hostname: String) =
                        network.getAllByName(hostname).toList()
                })
            }
        }
        .build()

    private suspend fun get(path: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$baseUrl$path").build()
        execute(req)
    }

    private suspend fun post(path: String, body: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$baseUrl$path")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        execute(req)
    }

    private suspend fun execute(req: Request): String =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {
                    cont.resumeWithException(e)
                }

                override fun onResponse(call: okhttp3.Call, response: Response) {
                    response.use {
                        val text = it.body?.string() ?: ""
                        if (it.isSuccessful) cont.resume(text)
                        else cont.resumeWithException(IOException("HTTP ${it.code}: ${text.take(120)}"))
                    }
                }
            })
        }

    suspend fun projects(): List<Project> =
        json.decodeFromString<ProjectsResponse>(get("/projects")).projects

    suspend fun threads(cwd: String?): List<ThreadMeta> {
        val q = if (cwd != null) "?cwd=${URLEncoder.encode(cwd, "UTF-8")}" else ""
        return json.decodeFromString<ThreadsResponse>(get("/threads$q")).threads
    }

    suspend fun thread(id: String): ThreadDetail =
        json.decodeFromString(get("/threads/$id"))

    suspend fun recentThreads(limit: Int): List<ThreadMeta> =
        json.decodeFromString<ThreadsResponse>(get("/threads?limit=$limit")).threads

    suspend fun quota(): Quota = json.decodeFromString(get("/quota"))

    suspend fun running(): RunningStatus = json.decodeFromString(get("/running"))

    suspend fun reply(id: String, text: String): ReplyResponse {
        val body = JsonObject(mapOf("text" to kotlinx.serialization.json.JsonPrimitive(text)))
        return json.decodeFromString(post("/threads/$id/reply", body.toString()))
    }

    /** Subscribe to live events for a thread. Closes with the flow collector. */
    fun events(threadId: String): Flow<LiveEvent> = callbackFlow {
        val wsUrl = baseUrl.replaceFirst("http", "ws") + "/ws?threadId=$threadId"
        val req = Request.Builder().url(wsUrl).build()
        val ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                val method = msg["method"]?.jsonPrimitive?.content ?: return
                val params = msg["params"]?.jsonObject ?: JsonObject(emptyMap())
                val event = when (method) {
                    "turn/started" -> LiveEvent.TurnStarted
                    "turn/completed" -> {
                        val status = params["turn"]?.jsonObject?.get("status")
                            ?.jsonPrimitive?.content ?: "completed"
                        LiveEvent.TurnCompleted(status)
                    }
                    "item/agentMessage/delta" ->
                        LiveEvent.AgentDelta(params["delta"]?.jsonPrimitive?.content ?: "")
                    "item/completed" -> {
                        val item = params["item"]?.jsonObject
                        when (item?.get("type")?.jsonPrimitive?.content) {
                            "agentMessage" -> LiveEvent.AgentMessageDone(
                                item["text"]?.jsonPrimitive?.content ?: ""
                            )
                            else -> null
                        }
                    }
                    "item/started" -> {
                        val item = params["item"]?.jsonObject
                        when (item?.get("type")?.jsonPrimitive?.content) {
                            "commandExecution" -> LiveEvent.ToolActivity(
                                "command",
                                item["command"]?.jsonPrimitive?.content?.take(80) ?: "command"
                            )
                            "fileChange" -> LiveEvent.ToolActivity("fileChange", "editing files…")
                            "webSearch" -> LiveEvent.ToolActivity(
                                "webSearch",
                                item["query"]?.jsonPrimitive?.content ?: "web search…"
                            )
                            "reasoning" -> LiveEvent.ToolActivity("reasoning", "thinking…")
                            else -> null
                        }
                    }
                    else -> null
                }
                if (event != null) trySend(event)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                close(t)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                close()
            }
        })
        awaitClose { ws.cancel() }
    }
}
