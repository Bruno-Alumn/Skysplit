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
import io.github.brunoalumn.skysplit.data.network.TileDiskStore
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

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

        // Sync secrets round-trip
        store.writeSyncSecrets(SyncSecrets(passphrase = "abcde-fghij-klmno-pqrst-uvwxy"))
        assertEquals("abcde-fghij-klmno-pqrst-uvwxy", store.readSyncSecrets().passphrase)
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
}
