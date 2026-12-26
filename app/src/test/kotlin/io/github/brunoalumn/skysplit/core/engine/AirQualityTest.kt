package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.AirQualityForecast
import io.github.brunoalumn.skysplit.core.model.AirQualityPoint
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.PollenLevel
import io.github.brunoalumn.skysplit.core.sync.SyncBundle
import io.github.brunoalumn.skysplit.core.sync.SyncPreferences
import io.github.brunoalumn.skysplit.data.network.ForecastEndpoints
import io.github.brunoalumn.skysplit.data.network.ForecastParsers
import io.github.brunoalumn.skysplit.data.store.AppStore
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AirQualityTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `air quality URL builds 4dp Open-Meteo endpoint with hourly fields`() {
        val url = ForecastEndpoints.airQualityUrl(latitude = 38.72231, longitude = -9.13934, forecastDays = 3)
        assertTrue(url.startsWith("https://air-quality-api.open-meteo.com/v1/air-quality?"))
        assertTrue("latitude=38.7223" in url)
        assertTrue("longitude=-9.1393" in url)
        assertTrue("european_aqi" in url)
        assertTrue("us_aqi" in url)
        assertTrue("pm2_5" in url)
        assertTrue("ozone" in url)
        assertTrue("grass_pollen" in url)
        assertTrue("forecast_days=3" in url)
        assertTrue("timeformat=unixtime" in url)
    }

    @Test
    fun `air quality parser handles European pollen, non-European null pollen, and API errors`() {
        val t0 = 1_798_156_800L
        val euroJson = """
            {
              "hourly": {
                "time": [$t0, ${t0 + 3600}],
                "european_aqi": [24.2, 46.8],
                "us_aqi": [35.0, 62.0],
                "pm2_5": [8.4, 14.2],
                "pm10": [15.0, 22.1],
                "ozone": [62.4, 78.0],
                "alder_pollen": [0.0, 0.0],
                "birch_pollen": [4.0, 12.0],
                "grass_pollen": [32.0, 75.0],
                "mugwort_pollen": [0.0, 0.0],
                "olive_pollen": [2.0, 1.0],
                "ragweed_pollen": [0.0, 0.0]
              }
            }
        """.trimIndent()

        val parsed = ForecastParsers.parseOpenMeteoAirQuality(euroJson, cityId = "lisbon", fetchedAtMillis = 1234L)
        assertNotNull(parsed)
        assertEquals("lisbon", parsed!!.cityId)
        assertEquals(2, parsed.points.size)
        val p0 = parsed.points[0]
        assertEquals(t0 * 1000L, p0.epochMillis)
        assertEquals(24, p0.europeanAqi)
        assertEquals(35, p0.usAqi)
        assertEquals(8.4, p0.pm25!!, 1e-6)
        assertEquals(62.4, p0.ozone!!, 1e-6)

        val pollen0 = AirQualityMetrics.summarizePollen(p0)
        assertTrue(pollen0.isAvailable)
        assertEquals("Grass", pollen0.dominantType)
        assertEquals(PollenLevel.MODERATE, pollen0.level)

        val pollen1 = AirQualityMetrics.summarizePollen(parsed.points[1])
        assertEquals("Grass", pollen1.dominantType)
        assertEquals(PollenLevel.HIGH, pollen1.level)

        // Nearest-hour lookup honors 90-minute boundary
        assertEquals(p0, parsed.pointAt(t0 * 1000L + 15L * 60_000L))
        assertEquals(parsed.points[1], parsed.pointAt(t0 * 1000L + 50L * 60_000L))
        assertNull(parsed.pointAt(t0 * 1000L + 4L * 3_600_000L))

        // Non-European response where pollen arrays are null
        val usJson = """
            {
              "hourly": {
                "time": [$t0],
                "european_aqi": [18],
                "us_aqi": [42],
                "pm2_5": [6.1],
                "pm10": [11.3],
                "ozone": [51.0],
                "grass_pollen": [null]
              }
            }
        """.trimIndent()
        val usParsed = ForecastParsers.parseOpenMeteoAirQuality(usJson, cityId = "nyc", fetchedAtMillis = 1234L)
        assertNotNull(usParsed)
        val usPollen = AirQualityMetrics.summarizePollen(usParsed!!.points[0])
        assertFalse(usPollen.isAvailable)
        assertNull(usPollen.dominantType)

        // Error response returns null gracefully
        val errJson = """{"error":true,"reason":"Invalid coordinates"}"""
        assertNull(ForecastParsers.parseOpenMeteoAirQuality(errJson, cityId = "bad", fetchedAtMillis = 1L))
    }

    @Test
    fun `AQI categories, severity tiers, and scale fractions match official EAQI and US EPA scales`() {
        assertEquals("Good", AirQualityMetrics.categoryLabel(12, AqiScale.EUROPEAN))
        assertEquals(0, AirQualityMetrics.severityTier(12, AqiScale.EUROPEAN))
        assertEquals("Fair", AirQualityMetrics.categoryLabel(28, AqiScale.EUROPEAN))
        assertEquals(1, AirQualityMetrics.severityTier(28, AqiScale.EUROPEAN))
        assertEquals("Moderate", AirQualityMetrics.categoryLabel(50, AqiScale.EUROPEAN))
        assertEquals(2, AirQualityMetrics.severityTier(50, AqiScale.EUROPEAN))
        assertEquals("Poor", AirQualityMetrics.categoryLabel(72, AqiScale.EUROPEAN))
        assertEquals(3, AirQualityMetrics.severityTier(72, AqiScale.EUROPEAN))
        assertEquals("Very poor", AirQualityMetrics.categoryLabel(90, AqiScale.EUROPEAN))
        assertEquals(4, AirQualityMetrics.severityTier(90, AqiScale.EUROPEAN))
        assertEquals("Extremely poor", AirQualityMetrics.categoryLabel(115, AqiScale.EUROPEAN))
        assertEquals(1.0f, AirQualityMetrics.scaleFraction(120, AqiScale.EUROPEAN), 1e-4f)

        assertEquals("Good", AirQualityMetrics.categoryLabel(45, AqiScale.US))
        assertEquals(0, AirQualityMetrics.severityTier(45, AqiScale.US))
        assertEquals("Moderate", AirQualityMetrics.categoryLabel(88, AqiScale.US))
        assertEquals(1, AirQualityMetrics.severityTier(88, AqiScale.US))
        assertEquals("Sensitive", AirQualityMetrics.categoryLabel(130, AqiScale.US))
        assertEquals(2, AirQualityMetrics.severityTier(130, AqiScale.US))
        assertEquals("Unhealthy", AirQualityMetrics.categoryLabel(175, AqiScale.US))
        assertEquals(3, AirQualityMetrics.severityTier(175, AqiScale.US))
        assertEquals("Very unhealthy", AirQualityMetrics.categoryLabel(240, AqiScale.US))
        assertEquals(4, AirQualityMetrics.severityTier(240, AqiScale.US))
        assertEquals("Hazardous", AirQualityMetrics.categoryLabel(350, AqiScale.US))
        assertEquals(0.5f, AirQualityMetrics.scaleFraction(150, AqiScale.US), 1e-4f)
    }

    @Test
    fun `AppStore caches, expires, and deletes air quality forecasts atomically`() = runTest {
        val store = AppStore(File(tempDir, "skysplit"))
        val now = 1_798_156_800_000L
        val forecast = AirQualityForecast(
            cityId = "om:2267057",
            fetchedAtMillis = now,
            points = listOf(
                AirQualityPoint(epochMillis = now, europeanAqi = 22, usAqi = 30, pm25 = 7.5, ozone = 58.0),
            ),
        )
        store.writeAirQualityCache(forecast)

        val freshHit = store.readAirQualityCache(
            cityId = forecast.cityId,
            maxAgeMillis = AppStore.AIR_QUALITY_FRESH_AGE_MILLIS,
            nowMillis = now + 30L * 60_000L,
        )
        assertEquals(forecast, freshHit)

        val staleMiss = store.readAirQualityCache(
            cityId = forecast.cityId,
            maxAgeMillis = AppStore.AIR_QUALITY_FRESH_AGE_MILLIS,
            nowMillis = now + AppStore.AIR_QUALITY_FRESH_AGE_MILLIS + 1L,
        )
        assertNull(staleMiss)

        // Still readable offline within 6h
        val offlineHit = store.readAirQualityCache(
            cityId = forecast.cityId,
            maxAgeMillis = AppStore.MAX_OFFLINE_CACHE_AGE_MILLIS,
            nowMillis = now + 4L * 3_600_000L,
        )
        assertEquals(forecast, offlineHit)

        store.deleteAirQualityCache(forecast.cityId)
        assertNull(store.readAirQualityCache(forecast.cityId, nowMillis = now))
    }

    @Test
    fun `SyncPreferences v2_7_0 round-trips air quality settings and stays compatible with legacy JSON`() {
        val legacyJson = """
            {
              "schemaVersion": 1,
              "preferences": {
                "updatedAt": 1797940795000,
                "outdoorPreset": "GENERAL",
                "radarWindOverlay": true,
                "radarSpeed": 1,
                "divergenceAlerts": false,
                "divergenceStrict": false
              }
            }
        """.trimIndent()
        val decoded = SyncBundle.decodeFromJson(legacyJson)
        val decodedPrefs = decoded.preferences!!
        assertTrue(decodedPrefs.effectiveShowAirQuality)
        assertNull(decodedPrefs.toAqiScale())

        val settings = AppSettings(showAirQuality = false, aqiScale = AqiScale.US)
        val prefs = SyncPreferences.fromSettings(settings, updatedAt = 123456L)
        val encoded = SyncBundle(preferences = prefs).encodeToJson()
        val roundTripped = SyncBundle.decodeFromJson(encoded)
        val roundTrippedPrefs = roundTripped.preferences!!
        assertFalse(roundTrippedPrefs.effectiveShowAirQuality)
        assertEquals(AqiScale.US, roundTrippedPrefs.toAqiScale())
    }

    @Test
    fun `AirQualityMetrics and AirQualityPoint guard NaN, Infinity, and negative concentrations`() {
        assertEquals(PollenLevel.NONE, AirQualityMetrics.pollenLevel(Double.NaN))
        assertEquals(PollenLevel.NONE, AirQualityMetrics.pollenLevel(Double.POSITIVE_INFINITY))
        assertEquals(PollenLevel.NONE, AirQualityMetrics.pollenLevel(-10.0))

        // Corrupt Infinity / NaN / negative pollen values must not falsely mark pollen available
        val corruptOnly = AirQualityPoint(
            epochMillis = 1_000L,
            europeanAqi = -5,
            usAqi = 48,
            alderPollen = Double.NaN,
            birchPollen = Double.POSITIVE_INFINITY,
            grassPollen = -3.0,
        )
        val corruptSummary = AirQualityMetrics.summarizePollen(corruptOnly)
        assertFalse(corruptSummary.isAvailable)
        assertEquals(PollenLevel.NONE, corruptSummary.level)
        assertNull(corruptSummary.dominantType)

        // Negative European AQI sentinel falls back to valid US AQI
        assertEquals(48, corruptOnly.aqiValue(AqiScale.EUROPEAN))
        assertEquals(AqiScale.US, corruptOnly.resolvedScale(AqiScale.EUROPEAN))

        // Valid pollen survives alongside corrupt sibling species
        val mixed = corruptOnly.copy(olivePollen = 25.0)
        val mixedSummary = AirQualityMetrics.summarizePollen(mixed)
        assertTrue(mixedSummary.isAvailable)
        assertEquals("Olive", mixedSummary.dominantType)
        assertEquals(PollenLevel.MODERATE, mixedSummary.level)
        assertEquals(25.0, mixedSummary.peakGrains, 1e-9)

        // Negative maxDeltaMillis returns null cleanly
        val forecast = AirQualityForecast(cityId = "test", fetchedAtMillis = 1L, points = listOf(mixed))
        assertNull(forecast.pointAt(1_000L, maxDeltaMillis = -1L))
    }
}
