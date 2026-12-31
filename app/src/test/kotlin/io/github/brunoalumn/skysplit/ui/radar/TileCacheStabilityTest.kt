package io.github.brunoalumn.skysplit.ui.radar

import io.github.brunoalumn.skysplit.data.network.BoundedTileMemoryCache
import io.github.brunoalumn.skysplit.data.network.HttpRetryPolicy
import io.github.brunoalumn.skysplit.data.network.TileCache
import io.github.brunoalumn.skysplit.data.network.TileDiskStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun `BoundedTileMemoryCache enforces byte budget, entry-count cap for 4-byte sentinels, and single-entry half-budget cap`() {
        val cache = BoundedTileMemoryCache<Int>(
            maxBytes = 1_000,
            maxEntries = 10,
            sizeOf = { it },
        )

        // 1. Entry-count cap bounds 4-byte transparent sentinels even though bytes << maxBytes
        for (i in 0 until 25) {
            assertTrue(cache.put("empty_$i", 4))
        }
        assertEquals(10, cache.entryCount(), "Tiny 4-byte sentinels must stay capped at maxEntries")
        assertEquals(40L, cache.sizeBytes())
        assertNull(cache.get("empty_0"), "Oldest sentinel should be evicted by LRU count cap")
        assertEquals(4, cache.get("empty_24"))

        // 2. Single-entry cap rejects an oversized tile (> maxBytes / 2 = 500) without thrashing cache
        assertFalse(cache.put("giant_tile", 600))
        assertNull(cache.get("giant_tile"))
        assertEquals(10, cache.entryCount(), "Rejected oversized tile must not evict existing entries")

        // 3. Byte budget evicts LRU tiles when large valid tiles arrive
        cache.evictAll()
        assertTrue(cache.put("a", 400))
        assertTrue(cache.put("b", 400))
        // Touch "a" so "b" becomes LRU
        assertEquals(400, cache.get("a"))
        assertTrue(cache.put("c", 400))
        assertEquals(800L, cache.sizeBytes())
        assertNotNull(cache.get("a"))
        assertNull(cache.get("b"), "LRU entry b should be evicted to respect maxBytes")
        assertNotNull(cache.get("c"))

        // 4. trimToSize shrinks under memory pressure
        cache.trimToSize(400)
        assertTrue(cache.sizeBytes() <= 400L)
        assertEquals(1, cache.entryCount())
    }

    @Test
    fun `TileCache marks expired RainViewer frames on HTTP 410 and repeated 404s and stops dead-frame loops`(
        @TempDir tempDir: File,
    ) = runBlocking {
        // Verify canonical frame key extraction
        val frame410Tile1 = "https://tilecache.rainviewer.com/v2/radar/1700000100/512/7/64/42/2/1_1.png"
        val frame410Tile2 = "https://tilecache.rainviewer.com/v2/radar/1700000100/512/7/65/42/2/1_1.png"
        val frame404Prefix = "https://tilecache.rainviewer.com/v2/radar/1700000200"
        assertEquals("https://tilecache.rainviewer.com/v2/radar/1700000100", TileCache.extractRainViewerFrameKey(frame410Tile1))
        assertNull(TileCache.extractRainViewerFrameKey("https://tile.openstreetmap.org/7/64/42.png"))

        val hitCounter = AtomicInteger(0)
        val goneHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                hitCounter.incrementAndGet()
                val code = if (url.contains("1700000100")) 410 else 404
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 410) "Gone" else "Not Found")
                    .body(ByteArray(0).toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()

        val cache = TileCache(
            cacheDir = File(tempDir, "expired_rv"),
            httpClient = goneHttp,
            retryPolicy = HttpRetryPolicy(maxRetries = 0, baseDelayMillis = 1L),
            prefetchSettleDelayMillis = 0L,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // 1. HTTP 410 marks the entire RainViewer frame expired immediately
            cache.requestTiles(scope, visibleUrls = listOf(frame410Tile1), onTileLoaded = {})
            for (attempt in 0 until 40) {
                if (cache.inFlightCount() == 0 && cache.isFrameExpired(frame410Tile1)) break
                delay(20L)
            }
            assertTrue(cache.isFrameExpired(frame410Tile1))
            assertTrue(cache.isFrameExpired(frame410Tile2))

            // Requesting another tile of that expired frame hits the network 0 times
            val hitsBeforeSecondTile = hitCounter.get()
            cache.requestTiles(scope, visibleUrls = listOf(frame410Tile2), onTileLoaded = {})
            delay(80L)
            assertEquals(hitsBeforeSecondTile, hitCounter.get(), "Expired 410 frame must not trigger further tile fetches")

            // 2. Repeated 404s across 3 distinct tiles of a frame also mark that frame expired
            val t404 = (1..3).map { x -> "$frame404Prefix/512/7/${60 + x}/42/2/1_1.png" }
            cache.requestTiles(scope, visibleUrls = t404, onTileLoaded = {})
            for (attempt in 0 until 40) {
                if (cache.inFlightCount() == 0 && cache.isFrameExpired(t404[0])) break
                delay(20L)
            }
            assertTrue(cache.isFrameExpired("$frame404Prefix/512/7/99/42/2/1_1.png"))

            // 3. resetBackoff (called on refreshRadar) clears expired-frame tombstones
            cache.resetBackoff()
            assertFalse(cache.isFrameExpired(frame410Tile1))
            assertFalse(cache.isFrameExpired(t404[0]))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `TileDiskStore rejects corrupt far-future expiry timestamps on clock rollback`(@TempDir tempDir: File) {
        val store = TileDiskStore(File(tempDir, "disk_clock"))
        val url = "https://tile.openstreetmap.org/7/64/42.png"
        val tFuture = 2_000_000_000_000L
        val tRollback = 1_700_000_000_000L
        store.write(url, byteArrayOf(1, 2, 3, 4), ttlMillis = TileDiskStore.OSM_TTL_MILLIS, nowMillis = tFuture)
        assertNull(store.read(url, nowMillis = tRollback), "Corrupt/far-future expiry after clock rollback must be rejected")
    }

    @Test
    fun `rapid frame scrubbing cancels intermediate prefetch batches before touching the network`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val fetchedUrls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                fetchedUrls.add(chain.request().url.toString())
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
            cacheDir = File(tempDir, "scrub_prefetch"),
            httpClient = http,
            retryPolicy = HttpRetryPolicy(maxRetries = 0, baseDelayMillis = 1L),
            prefetchSettleDelayMillis = 120L,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // Scrub rapidly across 5 frames (10ms apart, faster than 120ms settle delay)
            for (frame in 1..5) {
                cache.requestTiles(
                    scope = scope,
                    visibleUrls = emptyList(),
                    optionalUrls = listOf("https://tilecache.rainviewer.com/v2/radar/170000${frame}000/512/7/64/42/2/1_1.png"),
                    onTileLoaded = {},
                )
                delay(10L)
            }
            // Wait past settle delay for only the final frame's prefetch to execute
            delay(260L)
            assertTrue(
                fetchedUrls.none { it.contains("1700001000") || it.contains("1700002000") || it.contains("1700003000") || it.contains("1700004000") },
                "Intermediate scrubbed prefetch frames must be cancelled before hitting network: $fetchedUrls",
            )
            assertTrue(
                fetchedUrls.any { it.contains("1700005000") },
                "Final settled frame prefetch should execute: $fetchedUrls",
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `tiles loaded ahead do not push out those on screen`() {
        val cache = BoundedTileMemoryCache<Int>(maxBytes = 1_000, maxEntries = 10, sizeOf = { it })
        val screen = (0 until 4).map { "map_$it" }
        cache.protect(screen.toSet())
        screen.forEach { cache.put(it, 100) }
        repeat(20) { cache.put("ahead_$it", 300) }
        assertTrue(screen.all { cache.get(it) != null })
        assertTrue(cache.sizeBytes() <= 1_000L)
        // A large screen may take more than the budget, up to a limit.
        val large = (0 until 40).map { "large_$it" }
        cache.protect(large.toSet())
        large.take(6).forEach { cache.put(it, 400) }
        assertTrue(large.take(6).all { cache.get(it) != null })
        assertNull(cache.get("map_0"))
        large.forEach { cache.put(it, 400) }
        assertTrue(cache.sizeBytes() <= 3_000L)
        // Closed: back to the budget.
        cache.protect(emptySet())
        cache.put("next", 100)
        assertTrue(cache.sizeBytes() <= 1_000L)
    }

    /** Answers with a server error, unless [onRequest] throws. */
    private fun answeringCache(dir: File, onRequest: (String) -> Unit) = TileCache(
        cacheDir = dir,
        httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            onRequest(chain.request().url.toString())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(500).message("Error")
                .body(ByteArray(0).toResponseBody("text/plain".toMediaType())).build()
        }.build(),
        retryPolicy = HttpRetryPolicy(maxRetries = 0, baseDelayMillis = 1L),
        failureBackoffMillis = 60_000L,
    )

    /** Counts the requests for each URL and answers all with a server error. */
    private fun failingCache(dir: File, hits: ConcurrentHashMap<String, AtomicInteger>, backoffMillis: Long, code: Int = 500) = TileCache(
        cacheDir = dir,
        httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            hits.computeIfAbsent(chain.request().url.toString()) { AtomicInteger() }.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("Error").header("Retry-After", "600")
                .body(ByteArray(0).toResponseBody("text/plain".toMediaType())).build()
        }.build(),
        retryPolicy = HttpRetryPolicy(maxRetries = 0, baseDelayMillis = 1L),
        failureBackoffMillis = backoffMillis,
    )

    private suspend fun waitUntil(condition: () -> Boolean): Boolean {
        repeat(200) {
            if (condition()) return true
            delay(25L)
        }
        return false
    }

    @Test
    fun `visible tiles that fail are asked for again while the map stays in place`(@TempDir tempDir: File) = runBlocking {
        val hits = ConcurrentHashMap<String, AtomicInteger>()
        val cache = failingCache(tempDir, hits, backoffMillis = 300L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val url = "https://tile.openstreetmap.org/7/62/48.png"
        try {
            cache.requestTiles(scope, listOf(url), onTileLoaded = {})
            assertTrue(waitUntil { (hits[url]?.get() ?: 0) >= 3 }, "asked ${hits[url]} times")
            // Also when the map comes back to it before its wait is over.
            cache.requestTiles(scope, listOf(url), onTileLoaded = {})
            val before = hits.getValue(url).get()
            assertTrue(waitUntil { hits.getValue(url).get() > before })
            cache.cancelPendingLoads()
            assertTrue(waitUntil { cache.inFlightCount() == 0 })
            val after = hits.getValue(url).get()
            delay(900L)
            assertEquals(after, hits.getValue(url).get(), "nothing is asked for once the map is closed")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `failed tiles are asked for at once when the connection is back`(@TempDir tempDir: File) = runBlocking {
        val hits = ConcurrentHashMap<String, AtomicInteger>()
        val cache = failingCache(tempDir, hits, backoffMillis = 60_000L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val url = "https://tile.openstreetmap.org/7/62/48.png"
        try {
            cache.requestTiles(scope, listOf(url), onTileLoaded = {})
            assertTrue(waitUntil { hits[url]?.get() == 1 && cache.inFlightCount() == 0 })
            delay(400L)
            assertEquals(1, hits.getValue(url).get())
            cache.resetBackoff()
            assertTrue(waitUntil { hits.getValue(url).get() == 2 })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `radar tiles waiting for their limit do not hold back the map`(@TempDir tempDir: File) = runBlocking {
        val hits = ConcurrentHashMap<String, AtomicInteger>()
        val cache = failingCache(tempDir, hits, backoffMillis = 60_000L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val radar = (0 until 110).map { "https://tilecache.rainviewer.com/v2/radar/1700000000/512/7/$it/40/2/1_1.png" }
        val map = "https://tile.openstreetmap.org/7/62/48.png"
        try {
            cache.requestTiles(scope, radar, onTileLoaded = {})
            assertTrue(waitUntil { hits.size >= 90 })
            cache.requestTiles(scope, radar + map, onTileLoaded = {})
            assertTrue(waitUntil { hits.containsKey(map) }, "the map waited for the radar")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a failed part of the map is asked for again while radar tiles wait for their limit`(@TempDir tempDir: File) = runBlocking {
        val hits = ConcurrentHashMap<String, AtomicInteger>()
        val cache = failingCache(tempDir, hits, backoffMillis = 300L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val radar = (0 until 110).map { "https://tilecache.rainviewer.com/v2/radar/1700000000/512/7/$it/40/2/1_1.png" }
        val map = "https://tile.openstreetmap.org/7/62/48.png"
        try {
            cache.requestTiles(scope, listOf(map) + radar, onTileLoaded = {})
            assertTrue(waitUntil { (hits[map]?.get() ?: 0) >= 3 }, "asked ${hits[map]} times")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a server that asks for time is left alone, also when the radar is refreshed`(@TempDir tempDir: File) = runBlocking {
        val hits = ConcurrentHashMap<String, AtomicInteger>()
        val cache = failingCache(tempDir, hits, backoffMillis = 200L, code = 429)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val url = "https://tile.openstreetmap.org/7/62/48.png"
        try {
            cache.requestTiles(scope, listOf(url), onTileLoaded = {})
            assertTrue(waitUntil { hits[url]?.get() == 1 && cache.inFlightCount() == 0 })
            assertFalse(cache.isSettled(url), "it may still come")
            cache.resetBackoff()
            delay(900L)
            assertEquals(1, hits.getValue(url).get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `playback waits for tiles on their way, and not for those that failed`(@TempDir tempDir: File) = runBlocking {
        val hits = ConcurrentHashMap<String, AtomicInteger>()
        val cache = failingCache(tempDir, hits, backoffMillis = 60_000L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val radar = (0 until 95).map { "https://tilecache.rainviewer.com/v2/radar/1700000000/512/7/$it/40/2/1_1.png" }
        try {
            assertFalse(cache.isSettled(radar.first()))
            cache.requestTiles(scope, radar, onTileLoaded = {})
            // The limit of RainViewer lets 90 through, and the others wait.
            assertTrue(waitUntil { radar.count { cache.isSettled(it) } == 90 })
            delay(200L)
            assertEquals(90, radar.count { cache.isSettled(it) })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `playback does not step onto an image that the network did not deliver`(@TempDir tempDir: File) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            for ((name, error) in listOf("timeout" to SocketTimeoutException(), "offline" to UnknownHostException())) {
                val hits = AtomicInteger()
                val cache = answeringCache(File(tempDir, name)) { hits.incrementAndGet(); throw error }
                val url = "https://tilecache.rainviewer.com/v2/radar/1700000000/512/7/62/48/2/1_1.png"
                cache.requestTiles(scope, listOf(url), onTileLoaded = {})
                assertTrue(waitUntil { hits.get() == 1 && cache.inFlightCount() == 0 }, name)
                delay(100L)
                assertFalse(cache.isSettled(url), name)
                cache.cancelPendingLoads()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `the image that playback waits for goes on loading while others repeat`(@TempDir tempDir: File) = runBlocking {
        val hits = ConcurrentHashMap<String, AtomicInteger>()
        val answer = CountDownLatch(1)
        val cache = answeringCache(tempDir) { url ->
            hits.computeIfAbsent(url) { AtomicInteger() }.incrementAndGet()
            answer.await(5L, TimeUnit.SECONDS)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        fun rain(frame: Int) = "https://tilecache.rainviewer.com/v2/radar/$frame/512/7/62/48/2/1_1.png"
        try {
            cache.requestTiles(scope, listOf(rain(3)), onTileLoaded = {})
            assertTrue(waitUntil { hits.containsKey(rain(3)) })
            cache.requestTiles(scope, listOf(rain(1)), awaitedUrls = listOf(rain(3)), onTileLoaded = {})
            cache.requestTiles(scope, listOf(rain(2)), awaitedUrls = listOf(rain(3)), onTileLoaded = {})
            assertTrue(waitUntil { cache.inFlightCount() == 2 }, "the awaited image and the one on screen")
            // Nobody waits for the others anymore.
            cache.requestTiles(scope, listOf(rain(2)), awaitedUrls = listOf(rain(3)), onTileLoaded = {})
            delay(100L)
            assertEquals(2, cache.inFlightCount())
            answer.countDown()
            assertTrue(waitUntil { cache.inFlightCount() == 0 })
            assertEquals(1, hits.getValue(rain(3)).get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `the previous rain stays until the next image is read, but not for long`() = runTest {
        val loaded = mutableSetOf("a")
        RadarMath.awaitTiles(listOf("a"), maxMillis = 500L) { it in loaded }
        assertEquals(0L, currentTime)
        launch {
            delay(100L)
            loaded += "b"
        }
        RadarMath.awaitTiles(listOf("a", "b"), maxMillis = 500L) { it in loaded }
        assertTrue(currentTime in 100L..150L)
        val start = currentTime
        RadarMath.awaitTiles(listOf("missing"), maxMillis = 500L) { it in loaded }
        assertEquals(500L, currentTime - start)
        // Paused, or the map moved.
        var isNeeded = true
        launch {
            delay(100L)
            isNeeded = false
        }
        val moved = currentTime
        RadarMath.awaitTiles(listOf("missing"), maxMillis = 1_500L, isNeeded = { isNeeded }) { it in loaded }
        assertTrue(currentTime - moved in 100L..150L)
    }

    @Test
    fun `a large screen keeps the image that is being replaced`() {
        // 1280 x 800 dp at the default zoom, off the edges of the tiles.
        val tiles = RadarMath.computeVisibleTiles(GeoPoint(40.42, -3.70), 7.0, 2560f, 1600f, 512f).visible.size
        val cache = DrawnTileCache<Int>()
        cache.fit(mapTiles = tiles, radarTiles = tiles)
        assertTrue(3 * tiles > DrawnTileCache.MIN_ENTRIES)
        // As it is drawn: the map, then both images of each tile.
        repeat(tiles) { cache["old_$it"] = it }
        repeat(2) {
            repeat(tiles) { cache["map_$it"] = it }
            repeat(tiles) {
                cache["new_$it"] = it
                assertEquals(it, cache["old_$it"])
            }
        }
        // A phone keeps no more than before, and nothing makes it grow without end.
        val lastDrawn = cache.keys.toList().takeLast(48)
        cache.fit(mapTiles = 8, radarTiles = 8)
        assertEquals(48, cache.limit)
        assertEquals(lastDrawn, cache.keys.toList())
        cache.fit(mapTiles = 500, radarTiles = 500)
        assertEquals(144, cache.limit)
    }

    @Test
    fun `playback waits for one image at a time, and for none once the map moved`() {
        assertEquals("/6", RadarMath.awaitedFramePath(null, "/6", isNextLoaded = false, hasMoved = false))
        assertEquals("/6", RadarMath.awaitedFramePath("/6", "/3", isNextLoaded = true, hasMoved = false)) // repeats others
        assertNull(RadarMath.awaitedFramePath("/6", "/6", isNextLoaded = true, hasMoved = false))
        assertNull(RadarMath.awaitedFramePath("/6", "/3", isNextLoaded = true, hasMoved = true))
        assertEquals("/3", RadarMath.awaitedFramePath("/6", "/3", isNextLoaded = false, hasMoved = true))
    }

    @Test
    fun `playback repeats what has loaded while the next image is on its way`() {
        assertEquals(6, RadarMath.nextPlaybackIndex(5, 13, isNextLoaded = true, loopStart = 2))
        assertEquals(0, RadarMath.nextPlaybackIndex(12, 13, isNextLoaded = true, loopStart = 2))
        assertEquals(2, RadarMath.nextPlaybackIndex(5, 13, isNextLoaded = false, loopStart = 2))
        assertEquals(5, RadarMath.nextPlaybackIndex(5, 13, isNextLoaded = false, loopStart = 5))
        assertEquals(1, RadarMath.nextPlaybackIndex(1, 3, isNextLoaded = false, loopStart = 9)) // a shorter list
    }

    @Test
    fun `the middle of the map loads first`() {
        val center = GeoPoint(40.42, -3.70)
        val tiles = RadarMath.computeVisibleTiles(center, 6.6, 1080f, 2200f, 512f).visible
        val (width, height) = 1080f to 2200f
        val first = tiles.first()
        assertTrue(width / 2 in first.leftPx..(first.leftPx + first.sizePx))
        assertTrue(height / 2 in first.topPx..(first.topPx + first.sizePx))
        assertEquals(tiles.size, tiles.map { it.coord }.toSet().size)
    }
}
