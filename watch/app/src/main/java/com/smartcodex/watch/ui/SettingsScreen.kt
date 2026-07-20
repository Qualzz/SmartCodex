package com.smartcodex.watch.ui

import android.app.Activity
import android.app.RemoteInput
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.input.RemoteInputIntentHelper
import com.smartcodex.watch.data.Settings
import kotlinx.coroutines.launch

private const val URL_KEY = "base_url"

@Composable
fun SettingsScreen(currentBaseUrl: String, onSaved: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val value = RemoteInput.getResultsFromIntent(result.data!!)
                ?.getCharSequence(URL_KEY)?.toString()?.trim().orEmpty()
            if (value.isNotEmpty()) {
                scope.launch {
                    val normalized = if (value.startsWith("http")) value else "http://$value"
                    Settings.setBaseUrl(context, normalized)
                    onSaved()
                }
            }
        }
    }

    fun editUrl() {
        val intent: Intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        val remoteInputs = listOf(
            RemoteInput.Builder(URL_KEY).setLabel("Bridge IP:port").build()
        )
        RemoteInputIntentHelper.putRemoteInputsExtra(intent, remoteInputs)
        launcher.launch(intent)
    }

    ScalingLazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item { ListHeader { Text("Settings", style = MaterialTheme.typography.title3) } }
        item {
            Chip(
                onClick = { editUrl() },
                label = { Text("Bridge address") },
                secondaryLabel = {
                    Text(currentBaseUrl, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                colors = ChipDefaults.secondaryChipColors(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            Text(
                "The bridge must be running on the Mac:\nnpm start in smartcodex/bridge",
                style = MaterialTheme.typography.caption2,
                color = TextSecondary,
            )
        }
    }
}
