package com.smartcodex.watch.ui

import android.app.Activity
import android.app.RemoteInput
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.input.RemoteInputIntentHelper
import com.smartcodex.watch.data.Api
import com.smartcodex.watch.data.LiveEvent
import com.smartcodex.watch.data.Message
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

private const val REPLY_KEY = "codex_reply"

@Composable
fun ConversationScreen(api: Api, threadId: String) {
    val scope = rememberCoroutineScope()
    val listState: ScalingLazyListState = rememberScalingLazyListState()

    var title by remember { mutableStateOf("Codex") }
    var loadState by remember { mutableStateOf<Load<Unit>>(Load.Loading) }
    val messages = remember { mutableStateListOf<Message>() }
    var streamingText by remember { mutableStateOf<String?>(null) }
    var activity by remember { mutableStateOf<String?>(null) }
    var turnRunning by remember { mutableStateOf(false) }
    var wsGeneration by remember { mutableIntStateOf(0) }

    suspend fun refresh() {
        val detail = api.thread(threadId)
        title = detail.title
        messages.clear()
        messages.addAll(detail.messages)
    }

    LaunchedEffect(threadId) {
        loadState = Load.Loading
        loadState = try {
            refresh()
            Load.Ok(Unit)
        } catch (e: Exception) {
            Load.Err(e.message ?: "network error")
        }
    }

    // Auto-scroll to the latest message on load and whenever content grows
    // (new messages, streamed deltas, or the "Codex is thinking…" row).
    LaunchedEffect(loadState, messages.size, streamingText, turnRunning) {
        if (loadState is Load.Ok) {
            runCatching { listState.scrollToItem(Int.MAX_VALUE) }
        }
    }

    // Poll for turns driven from elsewhere (Mac desktop/CLI). The WebSocket
    // only covers turns started from the watch, so refresh periodically when
    // no local turn is streaming; new messages appended by another process
    // then show up within a few seconds.
    LaunchedEffect(threadId) {
        while (true) {
            kotlinx.coroutines.delay(5_000)
            if (loadState is Load.Ok && !turnRunning) {
                runCatching {
                    val detail = api.thread(threadId)
                    if (detail.messages.size != messages.size) {
                        messages.clear()
                        messages.addAll(detail.messages)
                    }
                }
            }
        }
    }

    // Live events; wsGeneration lets us resubscribe after a failure.
    LaunchedEffect(threadId, wsGeneration) {
        api.events(threadId)
            .catch { /* connection lost; user can pull to reload */ }
            .collect { event ->
                when (event) {
                    is LiveEvent.TurnStarted -> {
                        turnRunning = true
                        activity = null
                        streamingText = null
                    }
                    is LiveEvent.AgentDelta -> {
                        streamingText = (streamingText ?: "") + event.delta
                        activity = null
                    }
                    is LiveEvent.AgentMessageDone -> {
                        streamingText = null
                        messages.add(Message(role = "assistant", kind = "message", text = event.text))
                    }
                    is LiveEvent.ToolActivity -> {
                        activity = when (event.kind) {
                            "command" -> "$ ${event.text}"
                            "webSearch" -> "searching: ${event.text}"
                            "fileChange" -> "editing files…"
                            else -> "thinking…"
                        }
                    }
                    is LiveEvent.TurnCompleted -> {
                        turnRunning = false
                        activity = null
                        streamingText = null
                        runCatching { refresh() }
                    }
                }
            }
    }

    val replyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val text = RemoteInput.getResultsFromIntent(result.data!!)
                ?.getCharSequence(REPLY_KEY)?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) {
                messages.add(Message(role = "user", kind = "message", text = text))
                turnRunning = true
                activity = "sending…"
                scope.launch {
                    try {
                        api.reply(threadId, text)
                        activity = "thinking…"
                        wsGeneration++
                    } catch (e: Exception) {
                        turnRunning = false
                        activity = null
                        messages.add(Message(role = "tool", kind = "error", text = "Send failed: ${e.message}"))
                    }
                }
            }
        }
    }

    fun launchReply() {
        val intent: Intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        val remoteInputs = listOf(
            RemoteInput.Builder(REPLY_KEY).setLabel("Reply to Codex").build()
        )
        RemoteInputIntentHelper.putRemoteInputsExtra(intent, remoteInputs)
        replyLauncher.launch(intent)
    }

    LoadedContent(loadState) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                ListHeader {
                    Text(
                        title,
                        style = MaterialTheme.typography.caption1,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            items(messages.size) { i -> MessageBubble(messages[i]) }

            if (streamingText != null) {
                item { MessageBubble(Message("assistant", "message", streamingText!!)) }
            }
            if (turnRunning) {
                item {
                    Text(
                        activity ?: "Codex is thinking…",
                        style = MaterialTheme.typography.caption2,
                        color = CodexGreen,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                Chip(
                    onClick = { launchReply() },
                    label = {
                        Text(
                            if (turnRunning) "Codex is working…" else "Reply",
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                    enabled = !turnRunning,
                    colors = ChipDefaults.primaryChipColors(),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun MessageBubble(message: Message) {
    val isUser = message.role == "user"
    val isTool = message.role == "tool"
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val bubbleMax = maxWidth * 0.8f
        when {
            isTool -> Text(
                text = when (message.kind) {
                    "command" -> "$ ${message.text}"
                    "fileChange" -> "✎ ${message.text}"
                    "webSearch" -> "⌕ ${message.text}"
                    else -> message.text
                },
                style = MaterialTheme.typography.caption3,
                color = TextSecondary,
                maxLines = 2,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 6.dp),
            )
            else -> Box(
                modifier = Modifier
                    .align(if (isUser) Alignment.CenterEnd else Alignment.CenterStart)
                    .widthIn(max = bubbleMax)
                    .background(
                        color = if (isUser) CodexGreen.copy(alpha = 0.18f) else SurfaceDark,
                        shape = RoundedCornerShape(
                            topStart = 14.dp, topEnd = 14.dp,
                            bottomStart = if (isUser) 14.dp else 4.dp,
                            bottomEnd = if (isUser) 4.dp else 14.dp,
                        ),
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    message.text,
                    style = MaterialTheme.typography.body2,
                    color = MaterialTheme.colors.onSurface,
                )
            }
        }
    }
}
