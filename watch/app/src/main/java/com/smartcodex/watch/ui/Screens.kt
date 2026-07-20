package com.smartcodex.watch.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import com.smartcodex.watch.data.Api
import com.smartcodex.watch.data.Project
import com.smartcodex.watch.data.ThreadMeta

sealed class Load<out T> {
    data object Loading : Load<Nothing>()
    data class Ok<T>(val value: T) : Load<T>()
    data class Err(val message: String) : Load<Nothing>()
}

@Composable
fun <T> LoadedContent(state: Load<T>, retryHint: String = "", content: @Composable (T) -> Unit) {
    when (state) {
        is Load.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(indicatorColor = CodexGreen)
        }
        is Load.Err -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Connection failed", color = MaterialTheme.colors.error, textAlign = TextAlign.Center)
                Text(
                    state.message.take(90) + if (retryHint.isNotEmpty()) "\n$retryHint" else "",
                    style = MaterialTheme.typography.caption2,
                    color = TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        is Load.Ok -> content(state.value)
    }
}

@Composable
fun ProjectsScreen(api: Api, onOpenProject: (Project) -> Unit, onOpenSettings: () -> Unit) {
    var state by remember { mutableStateOf<Load<List<Project>>>(Load.Loading) }
    LaunchedEffect(api) {
        while (true) {
            state = try {
                Load.Ok(api.projects())
            } catch (e: Exception) {
                if (state is Load.Ok) state else Load.Err(e.message ?: "network error")
            }
            kotlinx.coroutines.delay(5_000)
        }
    }
    LoadedContent(state, retryHint = "Check the IP in Settings") { projects ->
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item { ListHeader { Text("Projects", style = MaterialTheme.typography.title3) } }
            items(projects, key = { it.cwd ?: "autre" }) { p ->
                Chip(
                    onClick = { onOpenProject(p) },
                    label = { TitleWithSpinner(p.name, p.running, maxLines = 1) },
                    secondaryLabel = {
                        Text(
                            "${p.threadCount} thread${if (p.threadCount > 1) "s" else ""} · ${relativeTime(p.lastActivity)}",
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Chip(
                    onClick = onOpenSettings,
                    label = { Text("Settings") },
                    colors = ChipDefaults.childChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    if (state is Load.Err) {
        // Allow reaching settings even when offline.
        Box(Modifier.fillMaxSize().padding(bottom = 8.dp), contentAlignment = Alignment.BottomCenter) {
            Chip(
                onClick = onOpenSettings,
                label = { Text("Settings") },
                colors = ChipDefaults.childChipColors(),
            )
        }
    }
}

@Composable
fun ThreadsScreen(api: Api, cwd: String?, projectName: String, onOpenThread: (ThreadMeta) -> Unit) {
    var state by remember { mutableStateOf<Load<List<ThreadMeta>>>(Load.Loading) }
    LaunchedEffect(api, cwd) {
        while (true) {
            state = try {
                Load.Ok(api.threads(cwd))
            } catch (e: Exception) {
                if (state is Load.Ok) state else Load.Err(e.message ?: "network error")
            }
            kotlinx.coroutines.delay(5_000)
        }
    }
    LoadedContent(state) { threads ->
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                ListHeader {
                    Text(projectName, style = MaterialTheme.typography.title3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            items(threads, key = { it.id }) { t ->
                Chip(
                    onClick = { onOpenThread(t) },
                    label = { TitleWithSpinner(t.title, t.running, maxLines = 2) },
                    secondaryLabel = { Text(relativeTime(t.updatedAt), maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** Title row with a small spinner at the end while Codex works on the thread. */
@Composable
fun TitleWithSpinner(title: String, running: Boolean, maxLines: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (running) {
            CircularProgressIndicator(
                indicatorColor = CodexGreen,
                strokeWidth = 2.dp,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .size(14.dp),
            )
        }
    }
}
