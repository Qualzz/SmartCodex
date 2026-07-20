package com.smartcodex.watch.complications

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.smartcodex.watch.data.Api
import com.smartcodex.watch.data.Settings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private fun text(value: String) = PlainComplicationText.Builder(value).build()

/**
 * Bind to Wi-Fi: the default network is the BT phone proxy, no LAN access.
 * The network request must stay registered while the API call runs, otherwise
 * sockets bound to it fail with EPERM.
 */
private suspend fun <T> withApi(context: Context, block: suspend (Api) -> T): T? {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    var callback: ConnectivityManager.NetworkCallback? = null
    return try {
        val network = withTimeoutOrNull(8_000) {
            suspendCancellableCoroutine { cont ->
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(n: Network) {
                        if (cont.isActive) cont.resume(n)
                    }
                }
                callback = cb
                cm.requestNetwork(
                    NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build(),
                    cb,
                )
            }
        }
        runCatching {
            val baseUrl = Settings.baseUrl(context).first()
            block(Api(baseUrl, network))
        }.getOrNull()
    } finally {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
    }
}

/** Build data matching the type requested by the watch face slot. */
private fun quotaComplication(type: ComplicationType, percent: Int?, label: String): ComplicationData {
    val value = text(percent?.let { "$it%" } ?: "—")
    return when (type) {
        ComplicationType.SHORT_TEXT ->
            ShortTextComplicationData.Builder(
                text = value,
                contentDescription = text("Codex quota $label"),
            )
                .setTitle(text(label))
                .build()
        else ->
            RangedValueComplicationData.Builder(
                value = (percent ?: 0).toFloat(),
                min = 0f,
                max = 100f,
                contentDescription = text("Codex quota $label"),
            )
                .setText(value)
                .setTitle(text(label))
                .build()
    }
}

class QuotaFiveHourComplicationService : SuspendingComplicationDataSourceService() {
    override fun getPreviewData(type: ComplicationType): ComplicationData =
        quotaComplication(type, 98, "5h")

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData {
        val quota = withApi(this) { it.quota() }
        return quotaComplication(request.complicationType, quota?.fiveHour?.remainingPercent, "5h")
    }
}

class QuotaWeeklyComplicationService : SuspendingComplicationDataSourceService() {
    override fun getPreviewData(type: ComplicationType): ComplicationData =
        quotaComplication(type, 97, "week")

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData {
        val quota = withApi(this) { it.quota() }
        return quotaComplication(request.complicationType, quota?.weekly?.remainingPercent, "week")
    }
}

class ActiveThreadComplicationService : SuspendingComplicationDataSourceService() {
    private fun complication(count: Int?): ComplicationData =
        ShortTextComplicationData.Builder(
            text = text(
                when {
                    count == null -> "—"
                    count == 0 -> "idle"
                    else -> "▶ $count"
                }
            ),
            contentDescription = text("Active Codex threads"),
        )
            .setTitle(text("Codex"))
            .build()

    override fun getPreviewData(type: ComplicationType): ComplicationData = complication(1)

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData {
        val status = withApi(this) { it.running() }
        return complication(status?.count)
    }
}
