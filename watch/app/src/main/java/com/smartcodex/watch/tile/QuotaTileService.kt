package com.smartcodex.watch.tile

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.CircularProgressIndicator
import androidx.wear.protolayout.material.ProgressIndicatorColors
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.EdgeContentLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import com.smartcodex.watch.data.Api
import com.smartcodex.watch.data.Quota
import com.smartcodex.watch.data.Settings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val RESOURCES_VERSION = "1"

private const val GREEN = 0xFF4ADE80.toInt()
private const val TRACK = 0xFF26262E.toInt()
private const val WHITE = 0xFFE5E7EB.toInt()
private const val GRAY = 0xFF9CA3AF.toInt()

class QuotaTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> =
        CallbackToFutureAdapter.getFuture { completer ->
            thread {
                val quota = runCatching { fetchQuota() }
                    .onFailure { android.util.Log.e("QuotaTile", "fetch failed", it) }
                    .getOrNull()
                val device = requestParams.deviceConfiguration
                val tile = TileBuilders.Tile.Builder()
                    .setResourcesVersion(RESOURCES_VERSION)
                    .setFreshnessIntervalMillis(15 * 60 * 1000)
                    .setTileTimeline(
                        TimelineBuilders.Timeline.fromLayoutElement(layout(quota, device))
                    )
                    .build()
                completer.set(tile)
            }
            "QuotaTileRequest"
        }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> =
        CallbackToFutureAdapter.getFuture { completer ->
            completer.set(
                ResourceBuilders.Resources.Builder()
                    .setVersion(RESOURCES_VERSION)
                    .build()
            )
            "QuotaTileResources"
        }

    /**
     * Acquire the Wi-Fi network before fetching: the tile service's default
     * network is the phone's Bluetooth proxy, which cannot reach the LAN.
     */
    private fun fetchQuota(): Quota {
        val cm = getSystemService(ConnectivityManager::class.java)
        val latch = CountDownLatch(1)
        var wifi: Network? = null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                wifi = n
                latch.countDown()
            }
        }
        cm.requestNetwork(
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build(),
            callback,
        )
        try {
            latch.await(8, TimeUnit.SECONDS)
            return runBlocking {
                val baseUrl = Settings.baseUrl(this@QuotaTileService).first()
                Api(baseUrl, wifi).quota()
            }
        } finally {
            cm.unregisterNetworkCallback(callback)
        }
    }

    private fun layout(quota: Quota?, device: DeviceParameters): LayoutElementBuilders.LayoutElement {
        val fiveH = quota?.fiveHour?.remainingPercent
        val weekly = quota?.weekly?.remainingPercent

        val center = LayoutElementBuilders.Column.Builder()
            .addContent(
                Text.Builder(this, fiveH?.let { "$it%" } ?: "—")
                    .setTypography(Typography.TYPOGRAPHY_DISPLAY2)
                    .setColor(argb(GREEN))
                    .build()
            )
            .addContent(
                Text.Builder(this, weekly?.let { "Weekly $it%" } ?: "Weekly —")
                    .setTypography(Typography.TYPOGRAPHY_TITLE3)
                    .setColor(argb(WHITE))
                    .build()
            )
            .build()

        return EdgeContentLayout.Builder(device)
            .setResponsiveContentInsetEnabled(true)
            .setEdgeContent(
                CircularProgressIndicator.Builder()
                    .setProgress((fiveH ?: 0) / 100f)
                    .setCircularProgressIndicatorColors(
                        ProgressIndicatorColors(argb(GREEN), argb(TRACK))
                    )
                    .build()
            )
            .setPrimaryLabelTextContent(
                Text.Builder(this, "5h Quota")
                    .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                    .setColor(argb(GRAY))
                    .build()
            )
            .setContent(center)
            .build()
    }
}
