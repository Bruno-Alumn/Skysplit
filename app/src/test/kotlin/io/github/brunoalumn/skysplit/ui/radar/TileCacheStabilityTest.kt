package io.github.brunoalumn.skysplit.ui.radar

import io.github.brunoalumn.skysplit.data.network.HttpRetryPolicy
import io.github.brunoalumn.skysplit.data.network.TileCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TileCacheStabilityTest {

    @Test
    fun `rapid pan zoom replacement and empty-batch pause cancellation leak zero in-flight entries`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val gate = CountDownLatch(1)
        val slowHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                // Block briefly so rapid batch replacements and pause cancellation happen while requests are in flight.
                gate.await(1_500L, TimeUnit.MILLISECONDS)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(byteArrayOf(0x00, 0x01).toResponseBody("image/png".toMediaType()))
                    .build()
            }
            .build()

        val cache = TileCache(
            cacheDir = File(tempDir, "rapid_tiles"),
            httpClient = slowHttp,
            retryPolicy = HttpRetryPolicy(maxRetries = 0, baseDelayMillis = 1L),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // Simulate 8 rapid pan/zoom/frame batches arriving back-to-back before IO completes.
            for (batch in 0 until 8) {
                val visible = (0 until 4).map { idx ->
                    "https://tile.openstreetmap.org/7/${60 + batch}/${40 + idx}.png"
                }
                val prefetch = (0 until 6).map { idx ->
                    "https://tilecache.rainviewer.com/v2/radar/1700000${batch}00/512/7/${60 + batch}/${40 + idx}/2/1_1.png"
                }
                cache.requestTiles(
                    scope = scope,
                    visibleUrls = visible,
                    optionalUrls = prefetch,
                    onTileLoaded = {},
                )
            }

            // Simulate ON_PAUSE / ON_STOP empty-batch cancellation
            cache.requestTiles(scope = scope, visibleUrls = emptyList(), optionalUrls = emptyList(), onTileLoaded = {})
            cache.cancelPendingLoads()
            gate.countDown()

            // Wait briefly for cancelled IO coroutines to invoke their completion hooks.
            var settled = false
            for (attempt in 0 until 40) {
                if (cache.inFlightCount() == 0) {
                    settled = true
                    break
                }
                delay(25L)
            }
            assertTrue(settled, "Expected 0 leaked in-flight entries, found ${cache.inFlightCount()}")
            assertEquals(0, cache.inFlightCount())
        } finally {
            gate.countDown()
            scope.cancel()
        }
    }
}
