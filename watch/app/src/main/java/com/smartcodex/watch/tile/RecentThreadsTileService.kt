package com.smartcodex.watch.tile

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import com.smartcodex.watch.data.Api
import com.smartcodex.watch.data.Settings
import com.smartcodex.watch.data.ThreadMeta
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val RESOURCES_VERSION = "1"
private const val MAX_ROWS = 6

private const val GREEN = 0xFF4ADE80.toInt()
private const val WHITE = 0xFFE5E7EB.toInt()
private const val GRAY = 0xFF9CA3AF.toInt()

class RecentThreadsTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> =
        CallbackToFutureAdapter.getFuture { completer ->
            thread {
                val threads = runCatching { fetchThreads() }
                    .onFailure { android.util.Log.e("ThreadsTile", "fetch failed", it) }
                    .getOrNull()
                val tile = TileBuilders.Tile.Builder()
                    .setResourcesVersion(RESOURCES_VERSION)
                    .setFreshnessIntervalMillis(5 * 60 * 1000)
                    .setTileTimeline(
                        TimelineBuilders.Timeline.fromLayoutElement(
                            layout(threads, requestParams.deviceConfiguration)
                        )
                    )
                    .build()
                completer.set(tile)
            }
            "RecentThreadsTileRequest"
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
            "RecentThreadsTileResources"
        }

    /** Bind to Wi-Fi: the tile's default network is the BT phone proxy. */
    private fun fetchThreads(): List<ThreadMeta> {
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
                val baseUrl = Settings.baseUrl(this@RecentThreadsTileService).first()
                Api(baseUrl, wifi).recentThreads(MAX_ROWS)
            }
        } finally {
            cm.unregisterNetworkCallback(callback)
        }
    }

    private fun openConversation(threadId: String): ModifiersBuilders.Clickable =
        ModifiersBuilders.Clickable.Builder()
            .setId(threadId)
            .setOnClick(
                ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(
                        ActionBuilders.AndroidActivity.Builder()
                            .setPackageName(packageName)
                            .setClassName("com.smartcodex.watch.MainActivity")
                            .addKeyToExtraMapping(
                                "threadId",
                                ActionBuilders.stringExtra(threadId),
                            )
                            .build()
                    )
                    .build()
            )
            .build()

    private fun row(t: ThreadMeta): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.expand())
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(openConversation(t.id))
                    .setPadding(
                        ModifiersBuilders.Padding.Builder()
                            .setTop(DimensionBuilders.dp(3f))
                            .setBottom(DimensionBuilders.dp(3f))
                            .build()
                    )
                    .build()
            )
            .addContent(
                Text.Builder(this, t.title)
                    .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                    .setColor(argb(if (t.running) GREEN else WHITE))
                    .setMaxLines(1)
                    .build()
            )
            .build()

    private fun layout(
        threads: List<ThreadMeta>?,
        device: DeviceParameters,
    ): LayoutElementBuilders.LayoutElement {
        val column = LayoutElementBuilders.Column.Builder()
            .setWidth(DimensionBuilders.expand())
            .addContent(
                Text.Builder(this, "Threads")
                    .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                    .setColor(argb(GRAY))
                    .build()
            )

        if (threads.isNullOrEmpty()) {
            column.addContent(
                Text.Builder(this, if (threads == null) "offline" else "no threads")
                    .setTypography(Typography.TYPOGRAPHY_BODY1)
                    .setColor(argb(GRAY))
                    .build()
            )
        } else {
            for (t in threads.take(MAX_ROWS)) column.addContent(row(t))
        }

        return LayoutElementBuilders.Box.Builder()
            .setWidth(DimensionBuilders.expand())
            .setHeight(DimensionBuilders.expand())
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setPadding(
                        ModifiersBuilders.Padding.Builder()
                            .setAll(DimensionBuilders.dp(14f))
                            .build()
                    )
                    .build()
            )
            .addContent(column.build())
            .build()
    }
}
