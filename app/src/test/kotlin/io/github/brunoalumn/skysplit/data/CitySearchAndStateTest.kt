package io.github.brunoalumn.skysplit.data

import androidx.lifecycle.SavedStateHandle
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.ActiveSheet
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricEnvelope
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.data.network.ForecastClient
import io.github.brunoalumn.skysplit.data.network.ForecastEndpoints
import io.github.brunoalumn.skysplit.data.network.ForecastParsers
import io.github.brunoalumn.skysplit.data.network.HttpStatusException
import io.github.brunoalumn.skysplit.ui.sheets.deduplicateSearchResults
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
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale

class CitySearchAndStateTest {

    @Test
    fun `SavedStateHandle round-trip restores navigation, metric, scrub, sheet, and search query`() {
        val handle = SavedStateHandle()
        val original = SkysplitUiState(
            activeTab = SkysplitTab.ACCURACY,
            selectedMetric = MetricKind.WIND,
            selectedDayIndex = 3,
            selectedHourIndex = 19,
            matrixStepHours = 1,
            selectedAccuracyMetric = AccuracyMetric.RAIN,
            activeSheet = ActiveSheet.CITY,
            citySearchQuery = "Zürich",
        )
        UiStateRestoration.save(handle, original)

        val restored = UiStateRestoration.restore(handle)
        assertEquals(SkysplitTab.ACCURACY, restored.activeTab)
        assertEquals(MetricKind.WIND, restored.selectedMetric)
        assertEquals(3, restored.selectedDayIndex)
        assertEquals(19, restored.selectedHourIndex)
        assertEquals(1, restored.matrixStepHours)
        assertEquals(AccuracyMetric.RAIN, restored.selectedAccuracyMetric)
        assertEquals(ActiveSheet.CITY, restored.activeSheet)
        assertEquals("Zürich", restored.citySearchQuery)

        // When sheet is closed, stale search query is cleared on save/restore
        UiStateRestoration.save(handle, original.copy(activeSheet = ActiveSheet.NONE, selectedHourIndex = null))
        val closedRestored = UiStateRestoration.restore(handle)
        assertEquals(ActiveSheet.NONE, closedRestored.activeSheet)
        assertEquals("", closedRestored.citySearchQuery)
        assertNull(closedRestored.selectedHourIndex)
    }

    @Test
    fun `SavedStateHandle restore handles corrupt or out-of-range values gracefully`() {
        val corrupt = SavedStateHandle(
            mapOf(
                UiStateRestoration.KEY_ACTIVE_TAB to "UNKNOWN_TAB",
                UiStateRestoration.KEY_SELECTED_METRIC to "BOGUS",
                UiStateRestoration.KEY_SELECTED_DAY_INDEX to -4,
                UiStateRestoration.KEY_SELECTED_HOUR_INDEX to -1,
                UiStateRestoration.KEY_MATRIX_STEP_HOURS to 99,
                UiStateRestoration.KEY_ACTIVE_SHEET to "INVALID",
            ),
        )
        val restored = UiStateRestoration.restore(corrupt)
        assertEquals(SkysplitTab.MODELS, restored.activeTab)
        assertEquals(MetricKind.TEMP, restored.selectedMetric)
        assertEquals(0, restored.selectedDayIndex)
        assertNull(restored.selectedHourIndex)
        assertEquals(6, restored.matrixStepHours)
        assertEquals(ActiveSheet.NONE, restored.activeSheet)
    }

    @Test
    fun `DeepLinkParser parses widget and notification extras and ignores empty payloads`() {
        val widgetReq = DeepLinkParser.parse(
            cityId = "om:3117735",
            targetTab = "MODELS",
            source = "widget_consensus",
        )
        assertNotNull(widgetReq)
        assertEquals("om:3117735", widgetReq!!.cityId)
        assertEquals(SkysplitTab.MODELS, widgetReq.targetTab)
        assertEquals("widget_consensus", widgetReq.source)

        val rainNotif = DeepLinkParser.parse(
            cityId = " om:2643743 ",
            targetTab = "radar",
            source = "notif_rain",
        )
        assertNotNull(rainNotif)
        assertEquals("om:2643743", rainNotif!!.cityId)
        assertEquals(SkysplitTab.RADAR, rainNotif.targetTab)

        // Unknown tab with valid city still preserves city
        val unknownTab = DeepLinkParser.parse(cityId = "om:1", targetTab = "NONEXISTENT")
        assertNotNull(unknownTab)
        assertEquals("om:1", unknownTab!!.cityId)
        assertNull(unknownTab.targetTab)

        // Empty/blank returns null
        assertNull(DeepLinkParser.parse(cityId = "  ", targetTab = null, source = "widget_consensus"))
    }

    @Test
    fun `SearchGenerationGuard invalidates superseded rapid-typing requests and dismissed searches`() {
        val guard = SearchGenerationGuard()
        val first = guard.next()
        assertTrue(guard.isCurrent(first))

        val second = guard.next()
        assertFalse(guard.isCurrent(first))
        assertTrue(guard.isCurrent(second))

        guard.invalidate()
        assertFalse(guard.isCurrent(second))
    }

    @Test
    fun `sanitizeGeocodingQuery strips control and zero-width chars, normalizes NFC, and caps length`() {
        // NFD decomposed "Sa\u0303o\t  Paulo\u200B\n" -> NFC "São Paulo"
        val cleaned = ForecastEndpoints.sanitizeGeocodingQuery("  Sa\u0303o\t  Paulo\u200B\n ")
        assertEquals("São Paulo", cleaned)

        // Preserves CJK and RTL scripts
        assertEquals("東京", ForecastEndpoints.sanitizeGeocodingQuery(" 東京 "))
        assertEquals("القاهرة", ForecastEndpoints.sanitizeGeocodingQuery("القاهرة\uFEFF"))

        // Enforces max length of 100
        val longQuery = "a".repeat(160)
        assertEquals(100, ForecastEndpoints.sanitizeGeocodingQuery(longQuery).length)

        // URL properly encodes Unicode diacritics
        val encodedUrl = ForecastEndpoints.geocodingUrl("São Paulo", language = "pt")
        assertTrue(encodedUrl.contains("geocoding-api.open-meteo.com/v1/search"))
        assertTrue(encodedUrl.contains("language=pt"))
    }

    @Test
    fun `parseOpenMeteoGeocoding validates polar and antimeridian bounds, timezones, and diacritic dedupe`() {
        val payload = """
            {
              "results": [
                {"id": 1, "name": "South Pole", "latitude": -90.0, "longitude": 0.0, "country": "Antarctica", "timezone": "UTC"},
                {"id": 2, "name": "Taveuni", "latitude": -16.8, "longitude": 180.0, "country": "Fiji", "timezone": "Pacific/Fiji"},
                {"id": 3, "name": "Invalid Lat", "latitude": 91.5, "longitude": 10.0, "country": "X", "timezone": "UTC"},
                {"id": 4, "name": "Invalid Lon", "latitude": 10.0, "longitude": -181.0, "country": "X", "timezone": "UTC"},
                {"id": 5, "name": "Málaga", "latitude": 36.721, "longitude": -4.421, "admin1": "Andalusia", "country": "Spain", "country_code": "es", "timezone": "Europe/Madrid"},
                {"id": 6, "name": "Malaga", "latitude": 36.720, "longitude": -4.420, "admin1": "Andalusia", "country": "Spain", "country_code": "ES", "timezone": "Not/A_Real_Zone"},
                {"id": 0, "name": "Null Island", "latitude": -0.0, "longitude": -0.0, "country": "", "timezone": "Invalid/TZ"}
              ]
            }
        """.trimIndent()

        val parsed = ForecastParsers.parseOpenMeteoGeocoding(payload)
        // Invalid Lat & Invalid Lon dropped; Malaga near-duplicate of Málaga dropped -> 4 remain
        assertEquals(4, parsed.size)
        assertEquals("South Pole", parsed[0].name)
        assertEquals("Taveuni", parsed[1].name)
        assertEquals("Málaga", parsed[2].name)
        assertEquals("ES", parsed[2].countryCode)
        assertEquals("Europe/Madrid", parsed[2].timeZoneId)
        assertEquals("Null Island", parsed[3].name)
        assertEquals("UTC", parsed[3].timeZoneId)
        assertTrue(parsed[3].id.startsWith("om:"))
        assertEquals(0.0, parsed[3].latitude)
        assertEquals(0.0, parsed[3].longitude)
    }

    @Test
    fun `searchCities handles comma-qualified queries, diacritic fallback, and surfaces network errors`() = runTest {
        val seenQueries = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url
                val name = url.queryParameter("name").orEmpty()
                seenQueries.add(name)
                val body = when (name) {
                    "Paris, France" -> """{}"""
                    "Paris" -> """
                        {
                          "results": [
                            {"id": 101, "name": "Paris", "latitude": 33.66, "longitude": -95.55, "admin1": "Texas", "country": "United States", "country_code": "US", "timezone": "America/Chicago"},
                            {"id": 102, "name": "Paris", "latitude": 48.85, "longitude": 2.35, "admin1": "Île-de-France", "country": "France", "country_code": "FR", "timezone": "Europe/Paris"}
                          ]
                        }
                    """.trimIndent()
                    "Málaga" -> """{}"""
                    "malaga" -> """
                        {
                          "results": [
                            {"id": 201, "name": "Málaga", "latitude": 36.72, "longitude": -4.42, "admin1": "Andalusia", "country": "Spain", "country_code": "ES", "timezone": "Europe/Madrid"}
                          ]
                        }
                    """.trimIndent()
                    "OfflineCity" -> throw IOException("No network")
                    else -> """{}"""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = ForecastClient(httpClient = mockHttp)

        // 1-char query performs zero HTTP calls
        assertEquals(emptyList<City>(), client.searchCities("a"))
        assertTrue(seenQueries.isEmpty())

        // "Paris, France" falls back to "Paris" and filters to France
        val parisResults = client.searchCities("Paris, France", language = "en")
        assertEquals(1, parisResults.size)
        assertEquals("FR", parisResults[0].countryCode)

        // Accented query returning empty retries with diacritic-folded form
        val malagaResults = client.searchCities("Málaga", language = "en")
        assertEquals(1, malagaResults.size)
        assertEquals("Málaga", malagaResults[0].name)

        // Offline error propagates so ViewModel can show retry UI instead of "No matching cities"
        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking {
                client.searchCities("OfflineCity", language = "en")
            }
        }
    }

    @Test
    fun `mergeCityIntoSavedList prevents sync and diacritic duplicates while enriching metadata`() {
        val syncedMadrid = City(
            id = "sync:40.4168,-3.7038",
            name = "Madrid",
            country = "Spain",
            latitude = 40.4168,
            longitude = -3.7038,
            timeZoneId = "UTC",
        )
        val openMeteoMadrid = City(
            id = "om:3117735",
            name = "Madrid",
            region = "Community of Madrid",
            country = "Spain",
            countryCode = "ES",
            latitude = 40.4165,
            longitude = -3.7026,
            timeZoneId = "Europe/Madrid",
        )
        val (merged, resolved) = SkysplitViewModel.mergeCityIntoSavedList(listOf(syncedMadrid), openMeteoMadrid)
        assertEquals(1, merged.size)
        assertEquals("sync:40.4168,-3.7038", resolved.id)
        assertEquals("Community of Madrid", resolved.region)
        assertEquals("ES", resolved.countryCode)
        assertEquals("Europe/Madrid", resolved.timeZoneId)

        // Distinct city far away with same name is NOT treated as duplicate
        val madridColombia = City(
            id = "om:3675707",
            name = "Madrid",
            region = "Cundinamarca",
            country = "Colombia",
            countryCode = "CO",
            latitude = 4.7324,
            longitude = -74.2642,
            timeZoneId = "America/Bogota",
        )
        val (mergedTwo, _) = SkysplitViewModel.mergeCityIntoSavedList(merged, madridColombia)
        assertEquals(2, mergedTwo.size)

        // CitySheet deduplicateSearchResults also collapses diacritic variants
        val malagaA = City(id = "om:1", name = "Malaga", region = "Andalusia", country = "Spain", latitude = 36.72, longitude = -4.42)
        val malagaB = City(id = "om:2", name = "Málaga", region = "Andalusia", country = "Spain", latitude = 36.721, longitude = -4.421)
        assertEquals(1, deduplicateSearchResults(listOf(malagaA, malagaB)).size)
    }

    @Test
    fun `classifyCitySearchError and clock-aware share summary text handle errors and units`() {
        assertTrue(SkysplitViewModel.classifyCitySearchError(HttpStatusException(429, "HTTP 429")).contains("Too many", ignoreCase = true))
        assertTrue(SkysplitViewModel.classifyCitySearchError(SocketTimeoutException("timeout")).contains("timed out", ignoreCase = true))
        assertTrue(SkysplitViewModel.classifyCitySearchError(IOException("offline")).contains("Offline", ignoreCase = true))

        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val start = 1_797_984_000_000L + 12L * ForecastAligner.HOUR_MILLIS // 12:00 UTC
            val city = City(id = "nyc", name = "New York", latitude = 40.71, longitude = -74.0, timeZoneId = "UTC")
            val models = listOf(WeatherModel.ECMWF, WeatherModel.GFS)
            val hourly = (0 until 8).map { h ->
                val rain = if (h >= 3) 2.0 else 0.0
                val pt = ForecastPoint(epochMillis = start + h * ForecastAligner.HOUR_MILLIS, temperatureC = 20.0, windSpeedMs = 10.0, precipitationMm = rain)
                HourlyConsensus(
                    epochMillis = pt.epochMillis,
                    temperatureC = MetricEnvelope(20.0, 19.0, 21.0, 2.0, 2),
                    windSpeedMs = MetricEnvelope(10.0, 10.0, 10.0, 0.0, 2),
                    windDirectionDeg = 270.0,
                    precipitationMm = MetricEnvelope(rain, rain, rain, 0.0, 2),
                    rainyModelCount = if (h >= 3) 2 else 0,
                    rainReportingModelCount = 2,
                    agreement = AgreementLevel.HIGH,
                    modelValues = mapOf(WeatherModel.ECMWF to pt, WeatherModel.GFS to pt),
                )
            }
            val comparison = ComparisonData(
                city = city,
                models = models,
                forecasts = emptyMap(),
                hourly = hourly,
                days = emptyList(),
                rainTimeline = null,
                biggestSplit = null,
                outdoorWindow = null,
                summaryHeadline = "2/2 models see rain from 15:00",
                lastUpdatedMillis = start,
            )
            val usSettings = AppSettings(
                tempUnit = TempUnit.FAHRENHEIT,
                windUnit = WindUnit.MPH,
                clockFormat = ClockFormat.H12,
            )
            val summary = SkysplitViewModel.buildShareSummaryText(comparison, usSettings)
            assertTrue(summary.contains("68°F"), "Expected Fahrenheit in share text: $summary")
            assertTrue(summary.contains("mph"), "Expected mph in share text: $summary")
            assertTrue(summary.contains("3 PM"), "Expected 12h clock in share text: $summary")
            assertFalse(summary.contains("15:00"))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}
