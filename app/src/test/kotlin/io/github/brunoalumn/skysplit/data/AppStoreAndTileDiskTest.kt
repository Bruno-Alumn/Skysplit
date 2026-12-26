package io.github.brunoalumn.skysplit.data.store

import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.AccuracySnapshot
import io.github.brunoalumn.skysplit.core.model.AirQualityForecast
import io.github.brunoalumn.skysplit.core.model.AirQualityPoint
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.OfficialWarningsCache
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.SyncPeer
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.sync.SyncSectionState
import io.github.brunoalumn.skysplit.data.network.TileCache
import io.github.brunoalumn.skysplit.data.network.TileDiskStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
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

    @Test
    fun `AppStore recovers valid settings and cities from partial corruption, unknown enums, out-of-range values, and duplicate legacy backups`() = runTest {
        val baseDir = File(tempDir, "store_corrupt_recovery")
        val store = AppStore(baseDir)
        baseDir.mkdirs()

        // settings.json with: unknown future enums (pressureUnit, themeMode, clockFormat, enabledModels entry),
        // wrong field types, out-of-range numeric settings, corrupt/NaN/out-of-range cities,
        // and legacy diacritic + antimeridian duplicates — valid fields & cities MUST survive!
        val messySettingsJson = """
            {
              "settings": {
                "enabledModels": ["ECMWF", "FUTURE_AI_MODEL", "GFS"],
                "tempUnit": "FAHRENHEIT",
                "windUnit": "MPH",
                "pressureUnit": "BAR_FUTURE",
                "clockFormat": "MILITARY_24",
                "themeMode": "OLED_ULTRA",
                "radarPlaybackSpeed": 99,
                "alertRainThresholdMm": "bad-string",
                "alertTempSpreadC": 999.0,
                "quietHoursStartHour": -3,
                "quietHoursEndHour": 29,
                "divergenceAlertsEnabled": true,
                "unknownFutureSetting": {"nested": [1, 2, 3]}
              },
              "savedCities": [
                {"id": "es:mad", "name": "Madrid", "country": "Spain", "countryCode": "ES", "latitude": 40.4168, "longitude": -3.7038, "timeZoneId": "Europe/Madrid"},
                {"id": "es:mal1", "name": "Málaga", "country": "Spain", "countryCode": "ES", "latitude": 36.7213, "longitude": -4.4214, "timeZoneId": "Europe/Madrid"},
                {"id": "es:mal2", "name": "Malaga", "country": "Spain", "countryCode": "ES", "latitude": 36.7220, "longitude": -4.4210, "timeZoneId": "Invalid/Zone"},
                {"id": "fj:1", "name": "Taveuni", "country": "Fiji", "latitude": -16.85, "longitude": 179.995, "timeZoneId": "Pacific/Fiji"},
                {"id": "fj:2", "name": "Taveuni", "country": "Fiji", "latitude": -16.85, "longitude": -179.995, "timeZoneId": "Pacific/Fiji"},
                {"id": "bad:1", "name": "", "latitude": 10.0, "longitude": 10.0},
                {"id": "bad:2", "name": "Mars", "latitude": 120.0, "longitude": 0.0},
                {"id": "bad:3", "name": "WrongType", "latitude": "NaN", "longitude": 0.0}
              ],
              "activeCityId": "es:mad",
              "isUsingCurrentLocation": false,
              "syncPeers": [
                {"host": "https://100.88.14.2:47835/", "deviceName": "MacBook"},
                {"host": "bad host\r\ninjection", "deviceName": "Evil"},
                {"host": 12345}
              ]
            }
        """.trimIndent()
        store.settingsFileRef().writeText(messySettingsJson, Charsets.UTF_8)

        val recovered = store.readSettings()
        assertEquals(setOf(WeatherModel.ECMWF, WeatherModel.GFS), recovered.settings.enabledModels)
        assertEquals(TempUnit.FAHRENHEIT, recovered.settings.tempUnit)
        assertEquals(PressureUnit.HPA, recovered.settings.pressureUnit) // unknown enum fell back safely
        assertEquals(ClockFormat.SYSTEM, recovered.settings.clockFormat)
        assertEquals(ThemeMode.SYSTEM, recovered.settings.themeMode)
        assertEquals(2, recovered.settings.radarPlaybackSpeed)
        assertEquals(3.0, recovered.settings.alertRainThresholdMm, 1e-9)
        assertEquals(15.0, recovered.settings.alertTempSpreadC, 1e-9)
        assertEquals(21, recovered.settings.quietHoursStartHour)
        assertEquals(5, recovered.settings.quietHoursEndHour)
        assertTrue(recovered.settings.divergenceAlertsEnabled)
        assertEquals(3, recovered.savedCities.size) // Madrid, Málaga, Taveuni (duplicates + invalids removed)
        assertEquals("es:mad", recovered.activeCityId)
        assertFalse(recovered.isUsingCurrentLocation)
        assertEquals(1, recovered.syncPeers.size)
        assertEquals("100.88.14.2", recovered.syncPeers[0].host)

        // Truncated settings.json self-heals to defaults and deletes corrupt file without leaking .tmp files
        store.settingsFileRef().writeText("""{"settings":{"tempUnit":""", Charsets.UTF_8)
        val fromTruncated = store.readSettings()
        assertEquals(PersistedAppState(), fromTruncated)
        assertFalse(store.settingsFileRef().exists())
        assertTrue(baseDir.listFiles()?.none { it.name.contains(".tmp.") } == true)

        // Partial sync-secrets.json recovers valid passphrase/key and strips control chars
        store.secretsFileRef().writeText(
            """{"passphrase":"  my-pass  ","aemetApiKey":"abc\ndef\t123","aemetKeyUpdatedAt":"oops"}""",
            Charsets.UTF_8,
        )
        val recoveredSecrets = store.readSyncSecrets()
        assertEquals("my-pass", recoveredSecrets.passphrase)
        assertEquals("abcdef123", recoveredSecrets.aemetApiKey)
        assertEquals(0L, recoveredSecrets.aemetKeyUpdatedAt)

        // Truncated sync-secrets.json self-heals and deletes corrupt file
        store.secretsFileRef().writeText("""{"passphrase":""", Charsets.UTF_8)
        assertEquals(SyncSecrets(), store.readSyncSecrets())
        assertFalse(store.secretsFileRef().exists())
    }

    @Test
    fun `AppStore self-heals truncated brace-prefixed accuracy files, future-poisoned caches, and oversized files`() = runTest {
        val baseDir = File(tempDir, "store_self_heal")
        val store = AppStore(baseDir)
        val now = 1_797_940_800_000L

        // 1. Truncated accuracy JSON starting with '{' MUST be detected and deleted!
        val accFile = store.accuracyFile("madrid")
        accFile.parentFile?.mkdirs()
        accFile.writeText("""{"version":1,"cityId":"madrid","pending":[{""", Charsets.UTF_8)
        val accRecovered = store.readAccuracyHistory("madrid")
        assertEquals("madrid", accRecovered.cityId)
        assertTrue(accRecovered.pending.isEmpty())
        assertFalse(accFile.exists(), "Truncated brace-prefixed accuracy file must be deleted on read")

        // 2. Extreme-future fetchedAtMillis caches self-heal by deleting poisoned cache files
        val futureTime = now + 86_400_000L
        store.writeForecastCache(
            cityId = "madrid",
            forecasts = listOf(ModelForecast(WeatherModel.ECMWF, futureTime, listOf(ForecastPoint(futureTime, temperatureC = 20.0)))),
            fetchedAtMillis = futureTime,
        )
        assertNull(store.readForecastCache("madrid", nowMillis = now))
        assertFalse(store.forecastCacheFile("madrid").exists())

        store.writeAirQualityCache(
            AirQualityForecast("madrid", futureTime, listOf(AirQualityPoint(futureTime, europeanAqi = 20))),
        )
        assertNull(store.readAirQualityCache("madrid", nowMillis = now))
        assertFalse(store.airQualityCacheFile("madrid").exists())

        store.writeOfficialWarningsCache(OfficialWarningsCache("madrid", futureTime, emptyList()))
        assertNull(store.readOfficialWarningsCache("madrid", nowMillis = now))
        assertFalse(store.officialWarningsCacheFile("madrid").exists())

        // 3. Oversized sync-secrets.json (> 256 KB) is rejected & deleted cleanly without OOM
        store.secretsFileRef().parentFile?.mkdirs()
        store.secretsFileRef().writeBytes(ByteArray((AppStore.MAX_SECRETS_FILE_BYTES + 1024).toInt()) { 'x'.code.toByte() })
        assertEquals(SyncSecrets(), store.readSyncSecrets())
        assertFalse(store.secretsFileRef().exists())
    }

    @Test
    fun `AppStore prunes over-24h dead snapshot caches and empty shells while preserving 30-day accuracy history`() = runTest {
        val store = AppStore(File(tempDir, "store_stale_snapshots"))
        val now = 1_797_940_800_000L
        val forecast = ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = now,
            points = listOf(ForecastPoint(now, temperatureC = 17.5)),
        )

        // 1. Empty forecasts list or zero fetchedAtMillis self-heals on read
        store.writeForecastCache("empty_city", emptyList(), fetchedAtMillis = now)
        assertNull(store.readForecastCache("empty_city", nowMillis = now))
        assertFalse(store.forecastCacheFile("empty_city").exists())

        store.writeForecastCache("zero_ts", listOf(forecast), fetchedAtMillis = 0L)
        assertNull(store.readForecastCache("zero_ts", nowMillis = now))
        assertFalse(store.forecastCacheFile("zero_ts").exists())

        // 2. 10-hour-old cache misses 6h default read WITHOUT deleting file, so 24h extended read still hits;
        //    once >24h old, reading prunes the unusable snapshot automatically.
        store.writeForecastCache("lisbon", listOf(forecast), fetchedAtMillis = now)
        val tenHoursLater = now + 10L * 3_600_000L
        assertNull(store.readForecastCache("lisbon", nowMillis = tenHoursLater))
        assertTrue(store.forecastCacheFile("lisbon").exists())
        assertNotNull(
            store.readForecastCache(
                "lisbon",
                maxAgeMillis = AppStore.EXTENDED_OFFLINE_CACHE_AGE_MILLIS,
                nowMillis = tenHoursLater,
            ),
        )
        val twentyFiveHoursLater = now + 25L * 3_600_000L
        assertNull(store.readForecastCache("lisbon", maxAgeMillis = AppStore.EXTENDED_OFFLINE_CACHE_AGE_MILLIS, nowMillis = twentyFiveHoursLater))
        assertFalse(store.forecastCacheFile("lisbon").exists())

        // 3. pruneCacheFiles prunes >24h stale forecast/AQ/warnings snapshots for retained cities
        //    while keeping 10-day-old accuracy history intact (30-day retention).
        store.writeForecastCache("madrid", listOf(forecast), fetchedAtMillis = now - 3L * 86_400_000L)
        store.writeAirQualityCache(AirQualityForecast("madrid", now - 3L * 86_400_000L, listOf(AirQualityPoint(now, europeanAqi = 15))))
        store.writeOfficialWarningsCache(OfficialWarningsCache("madrid", now - 3L * 86_400_000L, emptyList()))
        store.writeAccuracyHistory(AccuracyHistoryFile(cityId = "madrid"))

        val threeDaysAgo = now - 3L * 86_400_000L
        val tenDaysAgo = now - 10L * 86_400_000L
        assertTrue(store.forecastCacheFile("madrid").setLastModified(threeDaysAgo))
        assertTrue(store.airQualityCacheFile("madrid").setLastModified(threeDaysAgo))
        assertTrue(store.officialWarningsCacheFile("madrid").setLastModified(threeDaysAgo))
        assertTrue(store.accuracyFile("madrid").setLastModified(tenDaysAgo))

        val deleted = store.pruneCacheFiles(retainedCityIds = setOf("madrid"), nowMillis = now)
        assertEquals(3, deleted)
        assertFalse(store.forecastCacheFile("madrid").exists())
        assertFalse(store.airQualityCacheFile("madrid").exists())
        assertFalse(store.officialWarningsCacheFile("madrid").exists())
        assertTrue(store.accuracyFile("madrid").exists())
    }

    @Test
    fun `AppStore bounds syncSections to valid keys, caps AEMET municipality cache, sanitizes error and alert strings, and recovers from non-object JSON`() = runTest {
        val baseDir = File(tempDir, "store_compaction")
        val store = AppStore(baseDir)
        val now = 1_797_940_800_000L

        // 1. syncSections strips unknown/bogus keys, caps fingerprint length, and sanitizes peer lastError + lastAlertFingerprint
        val bloatedSections = buildMap {
            put("units", SyncSectionState("F|mph|in|false|inhg", now))
            put("cities", SyncSectionState("x".repeat(AppStore.MAX_SYNC_FINGERPRINT_LENGTH + 500), now))
            for (i in 0 until 50) {
                put("bogus_section_$i", SyncSectionState("junk", now))
            }
        }
        store.writeSettings(
            PersistedAppState(
                syncPeers = listOf(SyncPeer(host = "100.88.14.2", deviceName = "Mac", lastError = "e".repeat(500))),
                syncSections = bloatedSections,
                lastAlertFingerprint = "severe|es:mad|w1\r\n" + "z".repeat(400),
                lastAlertMillis = now,
            ),
        )
        val loaded = store.readSettings()
        assertEquals(setOf("units", "cities"), loaded.syncSections.keys)
        assertEquals(AppStore.MAX_SYNC_FINGERPRINT_LENGTH, loaded.syncSections["cities"]!!.fingerprint.length)
        assertEquals(200, loaded.syncPeers.single().lastError?.length)
        assertTrue(loaded.lastAlertFingerprint!!.length <= AppStore.MAX_ALERT_FINGERPRINT_LENGTH)
        assertFalse(loaded.lastAlertFingerprint.contains('\n'))

        // 2. Non-object JSON ("[]" / "null") in settings.json self-heals cleanly
        store.settingsFileRef().writeText("[]", Charsets.UTF_8)
        assertEquals(PersistedAppState(), store.readSettings())
        assertFalse(store.settingsFileRef().exists())

        // 3. AEMET municipality cache enforces MAX_AEMET_MUNICIPALITY_ENTRIES (256) evicting oldest first
        //    and tolerates minor backward clock skew (-2 min).
        val totalToWrite = AppStore.MAX_AEMET_MUNICIPALITY_ENTRIES + 20
        for (i in 0 until totalToWrite) {
            val coord = String.format(java.util.Locale.US, "40.%02d,-3.%02d", i / 100, i % 100)
            val muni = String.format(java.util.Locale.US, "%05d", 28000 + i)
            store.writeAemetMunicipalityId(coord, muni, nowMillis = now + i * 1_000L)
        }
        val rawMuniJson = store.aemetMunicipalityFileRef().readText(Charsets.UTF_8)
        val decodedMuni = AppStore.JSON.decodeFromString(AemetMunicipalityCacheFile.serializer(), rawMuniJson)
        assertEquals(AppStore.MAX_AEMET_MUNICIPALITY_ENTRIES, decodedMuni.byCoord.size)
        // Oldest entry (i=0) evicted; newest entry retained and readable even with -2 min backward clock skew
        assertNull(store.readAemetMunicipalityId("40.00,-3.00", nowMillis = now + totalToWrite * 1_000L))
        val newestIdx = totalToWrite - 1
        val newestCoord = String.format(java.util.Locale.US, "40.%02d,-3.%02d", newestIdx / 100, newestIdx % 100)
        val newestMuni = String.format(java.util.Locale.US, "%05d", 28000 + newestIdx)
        assertEquals(newestMuni, store.readAemetMunicipalityId(newestCoord, nowMillis = now + newestIdx * 1_000L - 120_000L))
    }

    @Test
    fun `AppStore pruneCacheFiles evicts ephemeral snapshots before 30-day accuracy history and skips empty writes`() = runTest {
        val store = AppStore(File(tempDir, "store_evict_priority"))
        val now = 1_797_940_800_000L

        // Empty or blank forecast cache writes must not create dead shell files on disk
        store.writeForecastCache("   ", emptyList(), fetchedAtMillis = now)
        store.writeForecastCache("empty_skip", emptyList(), fetchedAtMillis = now)
        assertFalse(store.forecastCacheFile("empty_skip").exists())

        // Write 30-day accuracy history (older mtime: 5 days ago) + 3 newer snapshot forecast files
        val accuracy = AccuracyHistoryFile(
            cityId = "madrid",
            pending = listOf(AccuracySnapshot("ecmwf_ifs", 6, now + 6L * 3_600_000L, temperatureC = 20.0)),
        )
        store.writeAccuracyHistory(accuracy)
        val accFile = store.accuracyFile("madrid")
        assertTrue(accFile.setLastModified(now - 5L * 86_400_000L))

        val points = (0 until 24).map { h ->
            ForecastPoint(epochMillis = now + h * 3_600_000L, temperatureC = 15.0 + h * 0.2, windSpeedMs = 3.0)
        }
        val modelForecast = ModelForecast(WeatherModel.ECMWF, now, points)
        store.writeForecastCache("madrid", listOf(modelForecast), fetchedAtMillis = now)
        store.writeForecastCache("paris", listOf(modelForecast), fetchedAtMillis = now)
        store.writeForecastCache("london", listOf(modelForecast), fetchedAtMillis = now)
        assertTrue(store.forecastCacheFile("paris").setLastModified(now - 30_000L))
        assertTrue(store.forecastCacheFile("london").setLastModified(now - 20_000L))
        assertTrue(store.forecastCacheFile("madrid").setLastModified(now - 10_000L))

        // Set byte cap just big enough for accuracy file + 1 forecast file, forcing eviction of 2 snapshots
        val budget = accFile.length() + store.forecastCacheFile("madrid").length() + 64L
        val deleted = store.pruneCacheFiles(
            retainedCityIds = setOf("madrid", "paris", "london"),
            nowMillis = now,
            maxTotalCacheBytes = budget,
        )
        assertTrue(deleted >= 2, "Expected at least 2 evicted snapshot files, deleted=$deleted")
        assertTrue(accFile.exists(), "30-day accuracy history must NOT be evicted before ephemeral forecast snapshots")
        assertTrue(store.forecastCacheFile("madrid").exists(), "Newest forecast snapshot should survive")
        assertFalse(store.forecastCacheFile("paris").exists(), "Oldest forecast snapshot should be evicted first")
        assertFalse(store.forecastCacheFile("london").exists(), "Second-oldest forecast snapshot should be evicted next")

        // Snapshot file-count cap preserves protected active city even when its mtime is oldest
        store.writeForecastCache("active_city", listOf(modelForecast), fetchedAtMillis = now)
        store.writeForecastCache("browse_1", listOf(modelForecast), fetchedAtMillis = now)
        store.writeForecastCache("browse_2", listOf(modelForecast), fetchedAtMillis = now)
        assertTrue(store.forecastCacheFile("active_city").setLastModified(now - 90_000L))
        assertTrue(store.forecastCacheFile("browse_1").setLastModified(now - 30_000L))
        assertTrue(store.forecastCacheFile("browse_2").setLastModified(now - 10_000L))

        val trimmed = store.pruneCacheFiles(
            retainedCityIds = setOf("active_city", "browse_1", "browse_2"),
            nowMillis = now,
            maxTotalCacheBytes = AppStore.MAX_TOTAL_CACHE_BYTES,
            maxSnapshotFiles = 2,
            protectedCityId = "active_city",
        )
        assertTrue(trimmed >= 1)
        assertTrue(store.forecastCacheFile("active_city").exists(), "Protected active city must survive file-count eviction")
        assertFalse(store.forecastCacheFile("browse_1").exists(), "Oldest non-protected snapshot must be evicted")
        assertTrue(store.forecastCacheFile("browse_2").exists(), "Newest snapshot should survive")
    }

    @Test
    fun `AppStore strips UTF-8 BOM, salvages partially corrupt or truncated accuracy, settings, and secrets, and synchronizes across instances`() = runTest {
        val baseDir = File(tempDir, "store_salvage_and_lock")
        val storeA = AppStore(baseDir)
        val storeB = AppStore(baseDir)
        val now = 1_797_940_800_000L
        val today = io.github.brunoalumn.skysplit.core.engine.AccuracyEngine.utcDay(now)

        // 1. UTF-8 BOM prefixed settings.json, sync-secrets.json, and accuracy.json MUST load cleanly without deletion!
        storeA.writeSettings(PersistedAppState(settings = AppSettings(tempUnit = TempUnit.FAHRENHEIT), activeCityId = "bom_city"))
        storeA.settingsFileRef().writeText("\uFEFF" + storeA.settingsFileRef().readText(Charsets.UTF_8), Charsets.UTF_8)
        val bomSettings = storeA.readSettings()
        assertEquals(TempUnit.FAHRENHEIT, bomSettings.settings.tempUnit)
        assertEquals("bom_city", bomSettings.activeCityId)
        assertTrue(storeA.settingsFileRef().exists())

        storeA.writeSyncSecrets(SyncSecrets(passphrase = "bom-pass", aemetApiKey = "bom-key", aemetKeyUpdatedAt = now))
        storeA.secretsFileRef().writeText("\uFEFF" + storeA.secretsFileRef().readText(Charsets.UTF_8), Charsets.UTF_8)
        val bomSecrets = storeA.readSyncSecrets()
        assertEquals("bom-pass", bomSecrets.passphrase)
        assertEquals("bom-key", bomSecrets.aemetApiKey)
        assertTrue(storeA.secretsFileRef().exists())

        storeA.writeAccuracyHistory(
            AccuracyHistoryFile(
                cityId = "madrid",
                buckets = listOf(
                    io.github.brunoalumn.skysplit.core.engine.AccuracyBucket("ecmwf_ifs", today, 6, sampleCount = 8, temperatureCount = 8, temperatureErrorSum = 4.0),
                ),
            ),
        )
        storeA.accuracyFile("madrid").writeText("\uFEFF" + storeA.accuracyFile("madrid").readText(Charsets.UTF_8), Charsets.UTF_8)
        val bomAccuracy = storeA.readAccuracyHistory("madrid")
        assertEquals(1, bomAccuracy.buckets.size)
        assertEquals(8, bomAccuracy.buckets[0].sampleCount)
        assertTrue(storeA.accuracyFile("madrid").exists())

        // 2. Single corrupt entry in accuracy.json MUST NOT wipe valid buckets or valid pending snapshots!
        val partialCorruptAcc = """
            {
              "version": 1,
              "cityId": "madrid",
              "pending": [
                {"m": "ecmwf_ifs", "l": 6, "t": ${now + 6L * 3_600_000L}, "c": 18.5},
                {"m": 12345, "l": "bad", "t": "oops"}
              ],
              "buckets": [
                {"m": "ecmwf_ifs", "d": $today, "l": 6, "n": 10, "cn": 10, "ce": 5.0},
                {"m": "gfs", "d": "corrupt_day", "l": 6, "n": "bad"},
                {"m": "icon", "d": $today, "l": 12, "n": 7, "cn": 7, "ce": 7.0}
              ]
            }
        """.trimIndent()
        storeA.accuracyFile("madrid").writeText(partialCorruptAcc, Charsets.UTF_8)
        val salvagedAcc = storeA.readAccuracyHistory("madrid")
        assertEquals(1, salvagedAcc.pending.size)
        assertEquals("ecmwf_ifs", salvagedAcc.pending[0].modelWireId)
        assertEquals(2, salvagedAcc.buckets.size)
        assertEquals(setOf("ecmwf_ifs", "icon"), salvagedAcc.buckets.map { it.modelWireId }.toSet())

        // 3. Truncated accuracy.json with valid completed buckets before truncation cut salvages them!
        val truncatedAcc = """{"version":1,"cityId":"madrid","buckets":[{"m":"ecmwf_ifs","d":$today,"l":6,"n":9,"cn":9,"ce":4.5},{"m":"gfs","d":$today,"l":"""
        storeA.accuracyFile("madrid").writeText(truncatedAcc, Charsets.UTF_8)
        val salvagedTruncAcc = storeA.readAccuracyHistory("madrid")
        assertEquals(1, salvagedTruncAcc.buckets.size)
        assertEquals("ecmwf_ifs", salvagedTruncAcc.buckets[0].modelWireId)
        assertEquals(9, salvagedTruncAcc.buckets[0].sampleCount)

        // 4. Truncated settings.json & sync-secrets.json salvage complete preceding sections instead of wiping all!
        val truncatedSettings = """{"settings":{"tempUnit":"FAHRENHEIT","divergenceAlertsEnabled":true},"savedCities":[{"id":"es:mad","name":"Madrid","latitude":40.4168,"longitude":-3.7038,"timeZoneId":"Europe/Madrid"},{"id":"es:bcn","name":"Barc"""
        storeA.settingsFileRef().writeText(truncatedSettings, Charsets.UTF_8)
        val salvagedSettings = storeA.readSettings()
        assertEquals(TempUnit.FAHRENHEIT, salvagedSettings.settings.tempUnit)
        assertTrue(salvagedSettings.settings.divergenceAlertsEnabled)
        assertEquals(1, salvagedSettings.savedCities.size)
        assertEquals("Madrid", salvagedSettings.savedCities[0].name)

        val truncatedSecrets = """{"passphrase":"keep-this-pass","aemetApiKey":"keep-this-key","aemetKeyUpdatedAt":"""
        storeA.secretsFileRef().writeText(truncatedSecrets, Charsets.UTF_8)
        val salvagedSecrets = storeA.readSyncSecrets()
        assertEquals("keep-this-pass", salvagedSecrets.passphrase)
        assertEquals("keep-this-key", salvagedSecrets.aemetApiKey)

        // 5. Cross-instance locking: storeA and storeB pointing to the same baseDir never lose concurrent updates
        storeA.writeAccuracyHistory(AccuracyHistoryFile(cityId = "concurrent"))
        coroutineScope {
            val jobs = (0 until 20).map { idx ->
                async(Dispatchers.IO) {
                    val targetStore = if (idx % 2 == 0) storeA else storeB
                    targetStore.updateAccuracyHistory("concurrent") { current ->
                        val inc = io.github.brunoalumn.skysplit.core.engine.AccuracyBucket(
                            modelWireId = "ecmwf_ifs",
                            utcDay = today,
                            leadHours = 6,
                            sampleCount = 1,
                            temperatureCount = 1,
                            temperatureErrorSum = 1.0,
                        )
                        val existing = current.buckets.firstOrNull()
                        current.copy(buckets = listOf(if (existing == null) inc else existing + inc))
                    }
                }
            }
            jobs.forEach { it.await() }
        }
        val finalConcurrent = storeA.readAccuracyHistory("concurrent")
        assertEquals(20, finalConcurrent.buckets.single().sampleCount)
    }
}
