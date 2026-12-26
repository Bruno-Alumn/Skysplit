package io.github.brunoalumn.skysplit.data.store

import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.AccuracySnapshot
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.SyncPeer
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.sync.SyncSectionState
import io.github.brunoalumn.skysplit.data.network.TileCache
import io.github.brunoalumn.skysplit.data.network.TileDiskStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AppStoreAndTileDiskTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `settings, forecast cache, accuracy history, and sync secrets round-trip atomically`() = runTest {
        val store = AppStore(File(tempDir, "skysplit"))
        val madrid = City(
            id = "om:3117735",
            name = "Madrid",
            region = "Madrid",
            country = "Spain",
            countryCode = "ES",
            latitude = 40.4168,
            longitude = -3.7038,
            timeZoneId = "Europe/Madrid",
        )

        val persisted = PersistedAppState(
            settings = AppSettings(
                tempUnit = TempUnit.FAHRENHEIT,
                outdoorPreset = OutdoorPreset.CYCLING,
                divergenceAlertsEnabled = true,
            ),
            savedCities = listOf(madrid),
            activeCityId = madrid.id,
            isUsingCurrentLocation = false,
            lastUpdateCheckMillis = 1_700_000_000_000L,
            syncEnabled = true,
            syncPeers = listOf(SyncPeer(host = "100.64.1.2", deviceName = "MacBook")),
            syncSections = mapOf("units" to SyncSectionState("F|km/h|mm|true", 1_700_000_000_000L)),
        )
        store.writeSettings(persisted)
        assertEquals(persisted, store.readSettings())

        // Forecast cache readable up to 6 hours offline, expired after 6h + 1ms
        val now = System.currentTimeMillis()
        val modelForecast = ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = now,
            points = listOf(
                ForecastPoint(epochMillis = now, temperatureC = 22.5, windSpeedMs = 3.2, precipitationMm = 0.0),
            ),
        )
        store.writeForecastCache(madrid.id, listOf(modelForecast), fetchedAtMillis = now)

        val offlineHit = store.readForecastCache(madrid.id, nowMillis = now + 5L * 3_600_000L)
        assertNotNull(offlineHit)
        assertEquals(1, offlineHit!!.forecasts.size)
        assertEquals(22.5, offlineHit.forecasts[0].points[0].temperatureC)

        val expiredMiss = store.readForecastCache(madrid.id, nowMillis = now + AppStore.MAX_OFFLINE_CACHE_AGE_MILLIS + 1L)
        assertNull(expiredMiss)

        // Accuracy history persistence + >30 day pruning
        val history = AccuracyHistoryFile(
            cityId = madrid.id,
            pending = listOf(
                AccuracySnapshot(modelWireId = "ecmwf_ifs", leadHours = 6, targetEpochMillis = now + 6L * 3_600_000L, temperatureC = 20.0),
            ),
        )
        store.writeAccuracyHistory(history)
        assertEquals(history, store.readAccuracyHistory(madrid.id))

        val staleHistoryFile = store.accuracyFile("stale_city")
        store.writeAccuracyHistory(AccuracyHistoryFile(cityId = "stale_city"))
        assertTrue(staleHistoryFile.setLastModified(now - 35L * 86_400_000L))
        val pruned = store.pruneOldAccuracyFiles(nowMillis = now)
        assertEquals(1, pruned)
        assertFalse(staleHistoryFile.exists())
        assertTrue(store.accuracyFile(madrid.id).exists())

        // Sync secrets round-trip (passphrase + AEMET API key)
        store.writeSyncSecrets(
            SyncSecrets(
                passphrase = "abcde-fghij-klmno-pqrst-uvwxy",
                aemetApiKey = "test-aemet-key-123",
                aemetKeyUpdatedAt = now,
                aemetKeySourcePeer = "MacBook",
            ),
        )
        val loadedSecrets = store.readSyncSecrets()
        assertEquals("abcde-fghij-klmno-pqrst-uvwxy", loadedSecrets.passphrase)
        assertEquals("test-aemet-key-123", loadedSecrets.aemetApiKey)
        assertEquals("MacBook", loadedSecrets.aemetKeySourcePeer)

        // AEMET municipality 30-day cache round-trip, validation, corruption recovery & expiry
        store.writeAemetMunicipalityId("40.4168,-3.7038", "28079", nowMillis = now)
        store.writeAemetMunicipalityId("40.4168,-3.7038", "abcde", nowMillis = now) // invalid non-digits ignored
        assertEquals("28079", store.readAemetMunicipalityId("40.4168,-3.7038", nowMillis = now + 10L * 86_400_000L))
        assertNull(store.readAemetMunicipalityId("40.4168,-3.7038", nowMillis = now + AppStore.AEMET_MUNICIPALITY_TTL_MILLIS + 1L))

        // Corrupted municipality & maestro cache files self-heal (deleted cleanly on read)
        store.aemetMunicipalityFileRef().writeText("{corrupt json", Charsets.UTF_8)
        assertNull(store.readAemetMunicipalityId("40.4168,-3.7038", nowMillis = now))
        assertFalse(store.aemetMunicipalityFileRef().exists())

        store.aemetMaestroFileRef().writeText("not-json-at-all", Charsets.UTF_8)
        assertNull(store.readAemetMaestroCache(nowMillis = now))
        assertFalse(store.aemetMaestroFileRef().exists())

        // SyncSecrets.toString() redacts secrets
        val secretStr = loadedSecrets.toString()
        assertFalse(secretStr.contains("abcde-fghij"))
        assertFalse(secretStr.contains("test-aemet-key-123"))
    }

    @Test
    fun `tile disk store honors per-type TTLs and enforces LRU byte cap`() {
        val dir = File(tempDir, "radar_tiles")
        val disk = TileDiskStore(directory = dir, maxBytes = 2_000L)
        val t0 = 1_000_000_000L

        val osmUrl = "https://tile.openstreetmap.org/7/63/48.png"
        val radarUrl = "https://tilecache.rainviewer.com/v2/radar/123/512/7/63/48/2/1_1.png"

        val osmBytes = ByteArray(600) { 1 }
        val radarBytes = ByteArray(600) { 2 }

        disk.write(osmUrl, osmBytes, ttlMillis = TileDiskStore.OSM_TTL_MILLIS, nowMillis = t0)
        disk.write(radarUrl, radarBytes, ttlMillis = TileDiskStore.RADAR_TTL_MILLIS, nowMillis = t0)

        assertArrayEquals(osmBytes, disk.read(osmUrl, nowMillis = t0 + 10_000L))
        assertArrayEquals(radarBytes, disk.read(radarUrl, nowMillis = t0 + 10_000L))

        // After 25 minutes: radar tile expired (20m TTL), OSM tile still valid (7d TTL)
        assertNull(disk.read(radarUrl, nowMillis = t0 + 25L * 60_000L))
        assertArrayEquals(osmBytes, disk.read(osmUrl, nowMillis = t0 + 25L * 60_000L))

        // Writing past the 2000-byte cap triggers LRU eviction down below the cap
        for (i in 0 until 5) {
            disk.write(
                url = "https://tile.openstreetmap.org/7/63/${10 + i}.png",
                bytes = ByteArray(600) { (i + 10).toByte() },
                ttlMillis = TileDiskStore.OSM_TTL_MILLIS,
                nowMillis = t0 + 30L * 60_000L + i * 1_000L,
            )
        }
        assertTrue(disk.totalBytes() <= 2_000L)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `tile cache strictly prioritizes visible tiles ahead of optional prefetch tiles`() {
        val visibleUrls = (0 until 8).map { "https://tile.openstreetmap.org/7/60/$it.png" }
        val optionalUrls = (0 until 6).map { "https://tile.openstreetmap.org/7/61/$it.png" }
        val startedOrder = CopyOnWriteArrayList<String>()
        val completedVisible = CopyOnWriteArrayList<String>()
        val allDone = CountDownLatch(visibleUrls.size + optionalUrls.size)

        val fakeHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                startedOrder.add(url)
                Thread.sleep(15L)
                if (url in visibleUrls) {
                    completedVisible.add(url)
                }
                allDone.countDown()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(ByteArray(4).toResponseBody("image/png".toMediaType()))
                    .build()
            }
            .build()

        val tileCache = TileCache(cacheDir = tempDir, httpClient = fakeHttp)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            tileCache.requestTiles(
                scope = scope,
                visibleUrls = visibleUrls,
                optionalUrls = optionalUrls,
                onTileLoaded = {},
            )
            assertTrue(allDone.await(10L, TimeUnit.SECONDS), "All tiles should finish downloading")
            assertEquals(visibleUrls.size + optionalUrls.size, startedOrder.size)

            val lastVisibleIdx = startedOrder.indexOfLast { it in visibleUrls }
            val firstOptionalIdx = startedOrder.indexOfFirst { it in optionalUrls }
            assertTrue(
                lastVisibleIdx < firstOptionalIdx,
                "All visible tiles must start before any optional prefetch tile (order=$startedOrder)",
            )
            assertEquals(visibleUrls.size, completedVisible.size)
            tileCache.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            tileCache.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `AppStore and TileDiskStore report accurate cache diagnostics and clear tiles cleanly`() = kotlinx.coroutines.runBlocking {
        val store = AppStore(File(tempDir, "store_diag"))
        store.writeForecastCache(
            cityId = "paris",
            forecasts = listOf(
                ModelForecast(
                    model = WeatherModel.ECMWF,
                    fetchedAtMillis = 1_700_000_000_000L,
                    points = listOf(ForecastPoint(epochMillis = 1_700_000_000_000L, temperatureC = 14.0)),
                ),
            ),
            fetchedAtMillis = 1_700_000_000_000L,
        )
        val diskStats = store.readDiskCacheStats()
        assertEquals(1, diskStats.forecastFiles)
        assertTrue(diskStats.forecastBytes > 0L)

        val tileDisk = TileDiskStore(File(tempDir, "tiles_diag"))
        val url = "https://tile.openstreetmap.org/7/64/44.png"
        tileDisk.write(url, ByteArray(128) { 7 }, TileDiskStore.OSM_TTL_MILLIS)
        val before = tileDisk.stats()
        assertEquals(1, before.tileCount)
        assertTrue(before.totalBytes >= 128L)

        tileDisk.clearAll()
        val after = tileDisk.stats()
        assertEquals(0, after.tileCount)
        assertEquals(0L, after.totalBytes)
    }

    @Test
    fun `AppStore prunes deleted and stale city caches, heals corrupt cache files, and preserves AEMET caches`() = runTest {
        val store = AppStore(File(tempDir, "store_prune"))
        val now = 1_700_000_000_000L
        val modelForecast = ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = now,
            points = listOf(ForecastPoint(epochMillis = now, temperatureC = 19.0)),
        )

        store.writeForecastCache("keep_city", listOf(modelForecast), fetchedAtMillis = now)
        store.writeForecastCache("deleted_city", listOf(modelForecast), fetchedAtMillis = now)
        store.writeAccuracyHistory(AccuracyHistoryFile(cityId = "keep_city"))
        store.writeAccuracyHistory(AccuracyHistoryFile(cityId = "deleted_city"))
        store.writeAemetMunicipalityId("40.4168,-3.7038", "28079", nowMillis = now)

        // Create an orphaned temp file older than 5 minutes
        val orphanTmp = File(store.forecastCacheFile("keep_city").parentFile, "forecast_orphan.json.tmp.99")
        orphanTmp.writeText("partial", Charsets.UTF_8)
        assertTrue(orphanTmp.setLastModified(now - 10L * 60_000L))

        val deletedCount = store.pruneCacheFiles(retainedCityIds = setOf("keep_city"), nowMillis = now)
        assertTrue(deletedCount >= 3, "Should delete deleted_city forecast + accuracy + orphan tmp")
        assertTrue(store.forecastCacheFile("keep_city").exists())
        assertTrue(store.accuracyFile("keep_city").exists())
        assertFalse(store.forecastCacheFile("deleted_city").exists())
        assertFalse(store.accuracyFile("deleted_city").exists())
        assertFalse(orphanTmp.exists())
        // Shared AEMET municipality cache is preserved
        assertTrue(store.aemetMunicipalityFileRef().exists())

        // Corrupt forecast cache self-heals on read (deleted cleanly)
        val corruptForecast = store.forecastCacheFile("keep_city")
        corruptForecast.writeText("{corrupt_json", Charsets.UTF_8)
        assertNull(store.readForecastCache("keep_city", nowMillis = now))
        assertFalse(corruptForecast.exists())

        // Corrupt accuracy file self-heals on read
        val corruptAccuracy = store.accuracyFile("keep_city")
        corruptAccuracy.writeText("not-json-at-all", Charsets.UTF_8)
        val recovered = store.readAccuracyHistory("keep_city")
        assertEquals("keep_city", recovered.cityId)
        assertTrue(recovered.pending.isEmpty())
        assertFalse(corruptAccuracy.exists())
    }

    @Test
    fun `TileCache cleans up inFlight map on cancellation, guards decode bounds, and backs off offline storms`() {
        // 1. Decode dimension & byte guard checks
        assertTrue(TileCache.isAllowedDecodedDimensions(256, 256, isOsm = true))
        assertTrue(TileCache.isAllowedDecodedDimensions(512, 512, isOsm = false))
        assertFalse(TileCache.isAllowedDecodedDimensions(0, 256, isOsm = true))
        assertFalse(TileCache.isAllowedDecodedDimensions(2048, 2048, isOsm = false))

        // 2. Cancelling in-flight tile loads never leaks entries in inFlight map
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slowHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(ByteArray(4).toResponseBody("image/png".toMediaType()))
                    .build()
            }
            .build()
        val cancelCache = TileCache(cacheDir = File(tempDir, "tile_cancel"), httpClient = slowHttp)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            cancelCache.requestTiles(
                scope = scope,
                visibleUrls = listOf("https://tile.openstreetmap.org/7/1/1.png"),
                onTileLoaded = {},
            )
            assertTrue(started.await(3L, TimeUnit.SECONDS))
            cancelCache.cancelPendingLoads()
            // Wait briefly for completion hook to remove the cancelled Deferred
            val deadline = System.currentTimeMillis() + 2_000L
            while (cancelCache.inFlightCount() > 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(15L)
            }
            assertEquals(0, cancelCache.inFlightCount(), "Cancelled tile download must never leak in inFlight map")
        } finally {
            release.countDown()
            scope.cancel()
        }

        // 3. Offline circuit-breaker prevents spinning retries across dozens of new tile URLs
        val offlineHits = AtomicInteger(0)
        val offlineHttp = OkHttpClient.Builder()
            .addInterceptor {
                offlineHits.incrementAndGet()
                throw UnknownHostException("offline")
            }
            .build()
        val offlineCache = TileCache(cacheDir = File(tempDir, "tile_offline"), httpClient = offlineHttp)
        val offlineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // First batch trips offline backoff after 2 consecutive UnknownHostExceptions
            val batch1 = (0 until 4).map { "https://tile.openstreetmap.org/7/20/$it.png" }
            offlineCache.requestTiles(offlineScope, visibleUrls = batch1, onTileLoaded = {})
            Thread.sleep(200L)
            val hitsAfterBatch1 = offlineHits.get()
            assertTrue(hitsAfterBatch1 >= 2)

            // Second pan batch of brand-new URLs skips network completely while offline backoff is active
            val batch2 = (0 until 10).map { "https://tile.openstreetmap.org/7/21/$it.png" }
            offlineCache.requestTiles(offlineScope, visibleUrls = batch2, onTileLoaded = {})
            Thread.sleep(200L)
            assertEquals(
                hitsAfterBatch1,
                offlineHits.get(),
                "Offline circuit-breaker must stop network storm on subsequent tile pans",
            )

            // Explicit resetBackoff allows retrying when connectivity returns
            offlineCache.resetBackoff()
            offlineCache.requestTiles(
                offlineScope,
                visibleUrls = listOf("https://tile.openstreetmap.org/7/22/0.png"),
                onTileLoaded = {},
            )
            Thread.sleep(150L)
            assertTrue(offlineHits.get() > hitsAfterBatch1)
        } finally {
            offlineScope.cancel()
        }
    }
}
