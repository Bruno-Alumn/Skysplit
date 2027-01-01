package io.github.brunoalumn.skysplit.data

import androidx.lifecycle.SavedStateHandle
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.ActiveSheet
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.CityGlance
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricEnvelope
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.data.location.LocationProvider
import io.github.brunoalumn.skysplit.data.network.ForecastClient
import io.github.brunoalumn.skysplit.data.network.ForecastEndpoints
import io.github.brunoalumn.skysplit.data.network.ForecastParsers
import io.github.brunoalumn.skysplit.data.network.HttpStatusException
import io.github.brunoalumn.skysplit.data.store.PersistedAppState
import io.github.brunoalumn.skysplit.ui.sheets.MoveTaps
import io.github.brunoalumn.skysplit.ui.sheets.ReorderMode
import io.github.brunoalumn.skysplit.ui.sheets.deduplicateSearchResults
import io.github.brunoalumn.skysplit.ui.sheets.precomputeSavedCityDetails
import io.github.brunoalumn.skysplit.ui.sheets.prepareSearchResultRows
import io.github.brunoalumn.skysplit.ui.sheets.savedCityDetailLabel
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

            // Single-model comparison omits ±0.0° spread and uses singular rain phrasing
            val singleModelHour = hourly[0].copy(
                temperatureC = MetricEnvelope(20.0, 20.0, 20.0, 0.0, count = 1),
                precipitationMm = MetricEnvelope(2.0, 2.0, 2.0, 0.0, count = 1),
                rainyModelCount = 1,
                rainReportingModelCount = 1,
                modelValues = mapOf(
                    WeatherModel.ECMWF to ForecastPoint(start, temperatureC = 20.0, windSpeedMs = 10.0, precipitationMm = 2.0),
                    WeatherModel.GFS to ForecastPoint(start, temperatureC = 20.0, windSpeedMs = 10.0, precipitationMm = null),
                ),
            )
            val singleTempComp = comparison.copy(
                models = listOf(WeatherModel.ECMWF),
                hourly = listOf(singleModelHour),
                summaryHeadline = "Single model (ECMWF)",
            )
            val singleSummary = SkysplitViewModel.buildShareSummaryText(singleTempComp, usSettings)
            assertFalse(singleSummary.contains("±"), "Single model must not display ± spread: $singleSummary")

            val oneRainReporterComp = comparison.copy(hourly = listOf(singleModelHour))
            val singularHeadline = SkysplitViewModel.buildClockAwareSummaryHeadline(oneRainReporterComp, ClockFormat.H24, Locale.US)
            assertEquals("1/1 model sees rain now", singularHeadline)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `a saved city moves one place, and the saved order follows the one that is shown`() {
        val (a, b, c, d) = listOf("a", "b", "c", "d").map { City(it, it, latitude = 1.0, longitude = 1.0) }
        val cities = listOf(a, b, c)
        assertEquals(listOf(b, a, c), CityStateReducer.moved(cities, "b", up = true))
        assertEquals(listOf(a, c, b), CityStateReducer.moved(cities, "b", up = false))
        assertEquals(cities, CityStateReducer.moved(cities, "a", up = true))
        assertEquals(cities, CityStateReducer.moved(cities, "c", up = false))
        assertEquals(cities, CityStateReducer.moved(cities, "gone", up = false))
        assertEquals(cities, CityStateReducer.moved(cities, "gone", up = true))

        // A city that was added in the meantime stays, and one that was removed doesn't come back.
        assertEquals(listOf(c, a, d), CityStateReducer.inOrderOf(listOf(a, d, c), listOf(c, b, a)))
    }

    @Test
    fun `quick taps on the same spot go on moving the same city`() {
        var cities = listOf("a", "b", "c", "d").map { City(it, it, latitude = 1.0, longitude = 1.0) }
        val taps = MoveTaps()
        fun tap(index: Int, up: Boolean, at: Long): String {
            cities = CityStateReducer.moved(cities, taps.cityToMove(cities, index, up, at).id, up)
            return cities.joinToString("") { it.id }
        }
        assertEquals("bacd", tap(0, up = false, at = 1_000L))
        assertEquals("bcad", tap(0, up = false, at = 1_300L))
        assertEquals("bcda", tap(0, up = false, at = 1_600L))
        assertEquals("bcda", tap(0, up = false, at = 1_900L)) // it is the last one, and nothing is undone

        // Another spot, another direction or a later tap is for the city that is there.
        assertEquals("bdca", tap(1, up = false, at = 2_000L))
        assertEquals("dbca", tap(1, up = true, at = 2_100L))
        assertEquals("bdca", tap(1, up = true, at = 2_100L + MoveTaps.QUICK_TAP_MILLIS + 1L))

        // A sync removes the city that is moved. The next taps go on with the one that is there.
        cities = listOf("a", "b", "c", "d").map { City(it, it, latitude = 1.0, longitude = 1.0) }
        assertEquals("bacd", tap(0, up = false, at = 9_000L))
        cities = cities.filterNot { it.id == "a" }
        assertEquals("cbd", tap(0, up = false, at = 9_200L))
        assertEquals("cdb", tap(0, up = false, at = 9_400L))
    }

    @Test
    fun `reordering ends when fewer than two cities are left`() {
        val mode = ReorderMode()
        mode.toggle()
        mode.onCityCount(2)
        assertTrue(mode.isOn)
        mode.onCityCount(1)
        mode.onCityCount(2) // another one is added later
        assertFalse(mode.isOn)
        mode.toggle()
        mode.toggle()
        assertFalse(mode.isOn)
    }

    @Test
    fun `CityStateReducer handles active deletion, last-city GPS fallback, glance pruning, and remote sync deletion`() {
        val madrid = City("es:mad", "Madrid", "Madrid", "Spain", "ES", 40.4168, -3.7038, "Europe/Madrid")
        val oslo = City("no:osl", "Oslo", "Oslo", "Norway", "NO", 59.9139, 10.7522, "Europe/Oslo")
        val gps = City(LocationProvider.CURRENT_LOCATION_ID, "Paris", "Île-de-France", "France", "FR", 48.8566, 2.3522, "Europe/Paris", isCurrentLocation = true)
        val fallback = LocationProvider.defaultCityForTimeZone("Europe/London")

        // 1. Deleting active saved city switches to next saved city with isUsingCurrentLocation = false
        val delActive = CityStateReducer.resolveAfterCityRemoval(
            savedCities = listOf(madrid, oslo),
            removedCityId = madrid.id,
            currentActiveCity = madrid,
            currentLocationCity = gps,
            isUsingCurrentLocation = false,
            fallbackCityProvider = { fallback },
        )
        assertTrue(delActive.didSwitchActive)
        assertEquals(listOf(oslo), delActive.remainingSavedCities)
        assertEquals(oslo, delActive.nextActiveCity)
        assertFalse(delActive.nextIsUsingCurrentLocation)
        assertEquals(oslo.id, delActive.nextPersistedActiveCityId)

        // 2. Deleting last saved city falls back to currentLocationCity AND sets isUsingCurrentLocation = true
        val delLastToGps = CityStateReducer.resolveAfterCityRemoval(
            savedCities = listOf(oslo),
            removedCityId = oslo.id,
            currentActiveCity = oslo,
            currentLocationCity = gps,
            isUsingCurrentLocation = false,
            fallbackCityProvider = { fallback },
        )
        assertTrue(delLastToGps.didSwitchActive)
        assertTrue(delLastToGps.remainingSavedCities.isEmpty())
        assertEquals(gps, delLastToGps.nextActiveCity)
        assertTrue(delLastToGps.nextIsUsingCurrentLocation)
        assertEquals(gps.id, delLastToGps.nextPersistedActiveCityId)

        // 3. Deleting last saved city without GPS falls back to timezone default cleanly
        val delLastNoGps = CityStateReducer.resolveAfterCityRemoval(
            savedCities = listOf(oslo),
            removedCityId = oslo.id,
            currentActiveCity = oslo,
            currentLocationCity = null,
            isUsingCurrentLocation = false,
            fallbackCityProvider = { fallback },
        )
        assertTrue(delLastNoGps.didSwitchActive)
        assertEquals(fallback, delLastNoGps.nextActiveCity)
        assertFalse(delLastNoGps.nextIsUsingCurrentLocation)
        assertNull(delLastNoGps.nextPersistedActiveCityId)

        // 4. Deleting a non-active saved city does not switch active city
        val delInactive = CityStateReducer.resolveAfterCityRemoval(
            savedCities = listOf(madrid, oslo),
            removedCityId = oslo.id,
            currentActiveCity = madrid,
            currentLocationCity = gps,
            isUsingCurrentLocation = false,
            fallbackCityProvider = { fallback },
        )
        assertFalse(delInactive.didSwitchActive)
        assertEquals(madrid, delInactive.nextActiveCity)

        // 5. Glance pruning prevents in-flight disk reads from resurrecting deleted cities
        val glances = mapOf(
            madrid.id to CityGlance(madrid.id, temperatureC = 20.0),
            oslo.id to CityGlance(oslo.id, temperatureC = 5.0),
            gps.id to CityGlance(gps.id, temperatureC = 14.0),
        )
        val filtered = CityStateReducer.filterGlancesForRetainedCities(
            glances = glances,
            savedCities = listOf(madrid),
            currentLocationCity = gps,
            activeCity = madrid,
            deletedCityIds = setOf(oslo.id),
        )
        assertEquals(setOf(madrid.id, gps.id), filtered.keys)
        assertFalse(oslo.id in filtered)

        // 6. Remote sync removing the currently active saved city switches cleanly to a remaining city
        val remoteDeletedActive = CityStateReducer.resolveAfterRemoteSync(
            persisted = PersistedAppState(savedCities = listOf(oslo), activeCityId = oslo.id),
            currentActive = madrid,
            isUsingCurrentLocation = false,
            fallbackCityProvider = { fallback },
        )
        assertTrue(remoteDeletedActive.didSwitchActive)
        assertEquals(oslo, remoteDeletedActive.activeCity)
        assertFalse(remoteDeletedActive.isUsingCurrentLocation)

        // Remote sync keeping the active saved city preserves it without switching
        val remoteKeptActive = CityStateReducer.resolveAfterRemoteSync(
            persisted = PersistedAppState(savedCities = listOf(madrid, oslo), activeCityId = oslo.id),
            currentActive = madrid,
            isUsingCurrentLocation = false,
            fallbackCityProvider = { fallback },
        )
        assertFalse(remoteKeptActive.didSwitchActive)
        assertEquals(madrid, remoteKeptActive.activeCity)
    }

    @Test
    fun `LocationProvider rejects NaN negative accuracy, allows minor forward clock skew, and normalizes fallback coords`() {
        val now = 1_700_000_000_000L
        assertFalse(LocationProvider.isValidCoordinateFix(40.4, -3.7, now, Float.NaN))
        assertFalse(LocationProvider.isValidCoordinateFix(40.4, -3.7, now, Float.POSITIVE_INFINITY))
        assertFalse(LocationProvider.isValidCoordinateFix(40.4, -3.7, now, -5f))
        assertTrue(LocationProvider.isValidCoordinateFix(40.4, -3.7, now, 12f))
        assertTrue(LocationProvider.isValidCoordinateFix(-90.0, 180.0, now, 50f))
        assertTrue(LocationProvider.isValidCoordinateFix(90.0, -180.0, now, 50f))

        // Minor forward GPS clock skew tolerated up to 5 min; excessive future clock rejected
        assertTrue(LocationProvider.isFreshFixAge(-120_000L))
        assertTrue(LocationProvider.isFreshFixAge(-LocationProvider.FORWARD_CLOCK_SKEW_TOLERANCE_MILLIS))
        assertFalse(LocationProvider.isFreshFixAge(-LocationProvider.FORWARD_CLOCK_SKEW_TOLERANCE_MILLIS - 1L))
        assertTrue(LocationProvider.isFallbackFixAge(-60_000L))
        assertFalse(LocationProvider.isFallbackFixAge(LocationProvider.FALLBACK_MAX_AGE_MILLIS + 1L))

        // Near-zero negative coordinates normalize to 0.00°N, 0.00°E (never 0.00°S / 0.00°W)
        assertEquals("0.00°N, 0.00°E", LocationProvider.formatFallbackCoords(-0.001, -0.001))
        assertEquals("0.00°N, 0.00°E", LocationProvider.formatFallbackCoords(Double.NaN, Double.POSITIVE_INFINITY))
        assertEquals("90.00°S, 180.00°W", LocationProvider.formatFallbackCoords(-90.0, -180.0))
    }

    @Test
    fun `searchCities handles multi-comma and CJK Arabic comma qualifiers and CitySheet disambiguates saved duplicates`() = runTest {
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val name = chain.request().url.queryParameter("name").orEmpty()
                val body = when (name) {
                    "Portland" -> """
                        {
                          "results": [
                            {"id": 1, "name": "Portland", "latitude": 43.66, "longitude": -70.25, "admin1": "Maine", "country": "United States", "country_code": "US", "timezone": "America/New_York"},
                            {"id": 2, "name": "Portland", "latitude": 45.52, "longitude": -122.67, "admin1": "Oregon", "country": "United States", "country_code": "US", "timezone": "America/Los_Angeles"}
                          ]
                        }
                    """.trimIndent()
                    "القاهرة" -> """
                        {
                          "results": [
                            {"id": 3, "name": "القاهرة", "latitude": 30.04, "longitude": 31.23, "admin1": "القاهرة", "country": "مصر", "country_code": "EG", "timezone": "Africa/Cairo"}
                          ]
                        }
                    """.trimIndent()
                    "東京" -> """
                        {
                          "results": [
                            {"id": 4, "name": "東京", "latitude": 35.68, "longitude": 139.69, "admin1": "東京都", "country": "日本", "country_code": "JP", "timezone": "Asia/Tokyo"}
                          ]
                        }
                    """.trimIndent()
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

        val portlandOr = client.searchCities("Portland, Oregon, US", language = "en")
        assertEquals(1, portlandOr.size)
        assertEquals("Oregon", portlandOr[0].region)

        val cairoAr = client.searchCities("القاهرة، مصر", language = "ar")
        assertEquals(1, cairoAr.size)
        assertEquals("EG", cairoAr[0].countryCode)

        val tokyoJp = client.searchCities("東京、日本", language = "ja")
        assertEquals(1, tokyoJp.size)
        assertEquals("JP", tokyoJp[0].countryCode)

        // Saved cities sharing identical name+subtitle append rounded coordinates
        val sp1 = City("1", "Springfield", "Central", "US", "US", 39.78, -89.65)
        val sp2 = City("2", "Springfield", "Central", "US", "US", 37.21, -93.29)
        val unique = City("3", "Madrid", "Madrid", "Spain", "ES", 40.42, -3.70)
        val savedList = listOf(sp1, sp2, unique)
        assertTrue(savedCityDetailLabel(sp1, savedList).contains("39.78°N"))
        assertTrue(savedCityDetailLabel(sp2, savedList).contains("37.21°N"))
        assertEquals("Spain", savedCityDetailLabel(unique, savedList))
    }

    @Test
    fun `DeletedCityTombstones enforces TTL age compaction and maxEntries bound while preserving race protection`() {
        val t0 = 1_700_000_000_000L
        val tombstones = DeletedCityTombstones(maxEntries = 3, ttlMillis = 10_000L)

        // Race protection holds immediately after delete
        tombstones.markDeleted("city-1", nowMillis = t0)
        assertTrue(tombstones.contains("city-1", nowMillis = t0 + 1_000L))
        assertEquals(setOf("city-1"), tombstones.activeIds(nowMillis = t0 + 1_000L))

        // Re-adding/re-selecting clears tombstone immediately
        tombstones.clear("city-1")
        assertFalse(tombstones.contains("city-1", nowMillis = t0 + 1_000L))

        // Bounded capacity evicts eldest tombstones so long-lived sessions never leak memory
        for (i in 1..10) {
            tombstones.markDeleted("city-$i", nowMillis = t0 + i * 100L)
        }
        assertEquals(3, tombstones.size(nowMillis = t0 + 1_500L))
        assertEquals(setOf("city-8", "city-9", "city-10"), tombstones.activeIds(nowMillis = t0 + 1_500L))
        assertFalse(tombstones.contains("city-1", nowMillis = t0 + 1_500L))

        // Age-based TTL compaction expires all stale tombstones automatically
        assertFalse(tombstones.contains("city-10", nowMillis = t0 + 12_000L))
        assertTrue(tombstones.activeIds(nowMillis = t0 + 12_000L).isEmpty())
        assertEquals(0, tombstones.size(nowMillis = t0 + 12_000L))
    }

    @Test
    fun `CitySheet precomputed row helpers disambiguate duplicates and classify active vs saved rows accurately`() {
        val sp1 = City("1", "Springfield", "Central", "US", "US", 39.78, -89.65)
        val sp2 = City("2", "Springfield", "Central", "US", "US", 37.21, -93.29)
        val paris = City("3", "Paris", "Île-de-France", "France", "FR", 48.8566, 2.3522)

        val details = precomputeSavedCityDetails(listOf(sp1, sp2, paris))
        assertTrue(details["1"]!!.contains("39.78°N"))
        assertTrue(details["2"]!!.contains("37.21°N"))
        assertEquals("Île-de-France, France", details["3"])

        val rows = prepareSearchResultRows(
            results = listOf(sp1, sp2, paris),
            savedCities = listOf(sp1, sp2),
            activeCityId = "1",
            isUsingCurrentLocation = false,
        )
        assertEquals(3, rows.size)
        assertEquals("Active", rows[0].actionLabel)
        assertTrue(rows[0].isAlreadyActive && rows[0].isAlreadySaved)
        assertEquals("Saved", rows[1].actionLabel)
        assertFalse(rows[1].isAlreadyActive)
        assertTrue(rows[1].isAlreadySaved)
        assertEquals("Add", rows[2].actionLabel)
        assertFalse(rows[2].isAlreadySaved)
        assertTrue(rows[0].contentDescription.contains("Already active"))
        assertTrue(rows[2].contentDescription.contains("Tap to add city"))
    }

    @Test
    fun `ForecastSwrMerger never overwrites a newer valid model forecast with an older response`() {
        val tOlder = 1_797_984_000_000L
        val tNewer = tOlder + 60_000L
        val newerEcmwf = io.github.brunoalumn.skysplit.core.model.ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = tNewer,
            points = listOf(ForecastPoint(epochMillis = tNewer, temperatureC = 24.0)),
        )
        val olderEcmwf = io.github.brunoalumn.skysplit.core.model.ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = tOlder,
            points = listOf(ForecastPoint(epochMillis = tOlder, temperatureC = 18.0)),
        )
        val freshGfs = io.github.brunoalumn.skysplit.core.model.ModelForecast(
            model = WeatherModel.GFS,
            fetchedAtMillis = tNewer,
            points = listOf(ForecastPoint(epochMillis = tNewer, temperatureC = 23.0)),
        )

        val result = ForecastSwrMerger.merge(
            baseline = mapOf(WeatherModel.ECMWF to newerEcmwf),
            fetched = mapOf(WeatherModel.ECMWF to olderEcmwf, WeatherModel.GFS to freshGfs),
            nowMillis = tNewer,
        )
        assertEquals(24.0, result.mergedForecasts[WeatherModel.ECMWF]!!.points.single().temperatureC)
        assertEquals(tNewer, result.mergedForecasts[WeatherModel.ECMWF]!!.fetchedAtMillis)
        assertEquals(23.0, result.mergedForecasts[WeatherModel.GFS]!!.points.single().temperatureC)
    }

    @Test
    fun `a model that only has an error is fetched again and one with a forecast is not`() {
        val cache = CityScopedMemoryCache()
        val failed = ModelForecast(WeatherModel.AEMET, 1L, emptyList(), error = "Invalid key")
        val good = ModelForecast(WeatherModel.ECMWF, 1L, listOf(ForecastPoint(1L, temperatureC = 20.0)))
        cache.updateForecasts("madrid", listOf(failed, good).associateBy { it.model }, emptyMap())
        assertEquals(
            setOf(WeatherModel.AEMET, WeatherModel.GFS),
            cache.modelsWithoutForecast("madrid", setOf(WeatherModel.ECMWF, WeatherModel.AEMET, WeatherModel.GFS)),
        )
    }

    @Test
    fun `CityScopedMemoryCache isolates cities immediately on switch and ignores late writes for previous city`() {
        val cache = CityScopedMemoryCache()
        val now = 1_797_984_000_000L
        val cityAForecast = io.github.brunoalumn.skysplit.core.model.ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = now,
            points = listOf(ForecastPoint(epochMillis = now, temperatureC = 30.0)),
        )
        cache.setCitySnapshot(
            cityId = "city-a",
            forecastsByModel = mapOf(WeatherModel.ECMWF to cityAForecast),
            failureReasons = mapOf(WeatherModel.GFS to "timeout"),
            history = io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile(cityId = "city-a"),
            warningsFetchedAt = now,
        )
        assertEquals(1, cache.forecastsFor("city-a").size)
        assertTrue(cache.forecastsFor("city-b").isEmpty())

        // Rapid switch to city-b immediately clears city-a memory so concurrent reads never leak city-a into city-b
        cache.clearForCitySwitch("city-b")
        assertTrue(cache.forecastsFor("city-a").isEmpty())
        assertTrue(cache.forecastsFor("city-b").isEmpty())
        assertNull(cache.warningsFetchedAtFor("city-b"))
        assertEquals("city-b", cache.accuracyFor("city-b").cityId)

        // Late completion for city-a after switch is silently rejected
        cache.updateForecasts("city-a", mapOf(WeatherModel.ECMWF to cityAForecast), emptyMap())
        assertTrue(cache.forecastsFor("city-b").isEmpty())
        assertTrue(cache.forecastsFor("city-a").isEmpty())
    }

    @Test
    fun `ConnectivityRecoveryGate ignores unvalidated flaps, cancels on loss, preserves cooldown when busy, and recovers search`() {
        val gate = ConnectivityRecoveryGate(cooldownMillis = 3_000L)
        val t0 = 1_797_984_000_000L

        // 1. Offline failure recorded
        gate.markFailure()
        assertTrue(gate.hasPendingFailure())

        // 2. Unvalidated onAvailable / capabilities MUST NOT schedule recovery or consume cooldown
        assertEquals(
            ConnectivityRecoveryAction.CANCEL_PENDING,
            gate.onCapabilitiesChanged(hasInternet = true, isValidated = false, hasTargetsNeedingRecovery = true),
        )
        assertFalse(gate.tryBeginRecovery(t0, isAlreadyRefreshing = false, hasTargetsNeedingRecovery = true))

        // 3. Validated network schedules debounced recovery; rapid onLost cancels pending recovery
        assertEquals(
            ConnectivityRecoveryAction.SCHEDULE_DEBOUNCED,
            gate.onCapabilitiesChanged(hasInternet = true, isValidated = true, hasTargetsNeedingRecovery = true),
        )
        assertEquals(ConnectivityRecoveryAction.CANCEL_PENDING, gate.onNetworkLost())
        assertFalse(gate.tryBeginRecovery(t0 + 500L, isAlreadyRefreshing = false, hasTargetsNeedingRecovery = true))

        // 4. Validated regain while a manual refresh is already running MUST NOT consume cooldown
        assertEquals(
            ConnectivityRecoveryAction.SCHEDULE_DEBOUNCED,
            gate.onCapabilitiesChanged(hasInternet = true, isValidated = true, hasTargetsNeedingRecovery = true),
        )
        assertFalse(gate.tryBeginRecovery(t0 + 1_000L, isAlreadyRefreshing = true, hasTargetsNeedingRecovery = true))

        // 5. Once idle, recovery fires cleanly and blocks double-fetch during cooldown window
        assertTrue(gate.tryBeginRecovery(t0 + 1_100L, isAlreadyRefreshing = false, hasTargetsNeedingRecovery = true))
        assertFalse(gate.tryBeginRecovery(t0 + 2_000L, isAlreadyRefreshing = false, hasTargetsNeedingRecovery = true))
        assertTrue(gate.tryBeginRecovery(t0 + 4_200L, isAlreadyRefreshing = false, hasTargetsNeedingRecovery = true))

        // The clock is set back by an hour: the cooldown doesn't last that long
        assertTrue(gate.tryBeginRecovery(t0 - 3_600_000L, isAlreadyRefreshing = false, hasTargetsNeedingRecovery = true))
        assertFalse(gate.tryBeginRecovery(t0 - 3_598_000L, isAlreadyRefreshing = false, hasTargetsNeedingRecovery = true))

        // 6. Clearing failure and staying online prevents redundant scheduling on RSSI capability updates
        gate.clearFailure()
        assertEquals(
            ConnectivityRecoveryAction.NONE,
            gate.onCapabilitiesChanged(hasInternet = true, isValidated = true, hasTargetsNeedingRecovery = false),
        )

        // 7. evaluateTargets flags forecast error, radar error, and open CitySheet offline search error
        val city = City(id = "es:mad", name = "Madrid", latitude = 40.42, longitude = -3.70, timeZoneId = "Europe/Madrid")
        val stateWithSearchErr = SkysplitUiState(
            isHydrated = true,
            activeCity = city,
            activeTab = SkysplitTab.RADAR,
            activeSheet = ActiveSheet.CITY,
            citySearchQuery = "Valencia",
            citySearchError = "Offline or unable to reach city search.",
            errorMessage = "Couldn't refresh",
            radarState = io.github.brunoalumn.skysplit.core.model.RadarState(errorMessage = "Offline"),
        )
        val targets = ConnectivityRecoveryGate.evaluateTargets(stateWithSearchErr, hasPendingFailure = true, nowMillis = t0)
        assertTrue(targets.refreshForecasts)
        assertTrue(targets.refreshRadar)
        assertTrue(targets.retryCitySearch)
        assertTrue(targets.any)
    }

    @Test
    fun `manual refresh bypasses auxiliary disk cache and applyClockAwareComparisonFields formats outdoorWindow in 12h`() {
        assertFalse(SkysplitViewModel.shouldReadAuxiliaryDiskCache(force = true))
        assertTrue(SkysplitViewModel.shouldReadAuxiliaryDiskCache(force = false))

        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            // 2026-12-23T14:00:00Z..17:00:00Z -> 2 PM–5 PM in 12h clock
            val start = 1_797_984_000_000L + 14L * ForecastAligner.HOUR_MILLIS
            val city = City(id = "es:mad", name = "Madrid", latitude = 40.42, longitude = -3.70, timeZoneId = "UTC")
            val models = listOf(WeatherModel.ECMWF, WeatherModel.GFS)
            val hourly = (0 until 4).map { h ->
                val epoch = start + h * ForecastAligner.HOUR_MILLIS
                val pt = ForecastPoint(
                    epochMillis = epoch,
                    temperatureC = 18.0,
                    windSpeedMs = 2.0,
                    windGustsMs = 3.5,
                    precipitationMm = 0.0,
                    cloudCoverPct = 10.0,
                )
                HourlyConsensus(
                    epochMillis = epoch,
                    isDaylight = true,
                    temperatureC = MetricEnvelope(18.0, 17.8, 18.2, 0.4, 2),
                    windSpeedMs = MetricEnvelope(2.0, 2.0, 2.0, 0.0, 2),
                    windGustsMs = MetricEnvelope(3.5, 3.5, 3.5, 0.0, 2),
                    precipitationMm = MetricEnvelope(0.0, 0.0, 0.0, 0.0, 2),
                    cloudCoverPct = MetricEnvelope(10.0, 10.0, 10.0, 0.0, 2),
                    rainyModelCount = 0,
                    rainReportingModelCount = 2,
                    agreement = AgreementLevel.HIGH,
                    modelValues = mapOf(WeatherModel.ECMWF to pt, WeatherModel.GFS to pt),
                )
            }
            val base = ComparisonData(
                city = city,
                models = models,
                forecasts = emptyMap(),
                hourly = hourly,
                days = emptyList(),
                rainTimeline = null,
                biggestSplit = null,
                outdoorWindow = null,
                summaryHeadline = "Models agree",
                lastUpdatedMillis = start,
            )
            val updated12 = SkysplitViewModel.applyClockAwareComparisonFields(
                base = base,
                settings = AppSettings(clockFormat = ClockFormat.H12),
                resolvedClock = ClockFormat.H12,
                selectedMetric = MetricKind.TEMP,
                locale = Locale.US,
            )
            val window = updated12.outdoorWindow
            assertNotNull(window)
            val summary12 = requireNotNull(window).summary
            assertTrue(
                summary12.contains("2 PM") || summary12.contains("2:00 PM"),
                "Expected 12-hour clock in outdoorWindow summary: $summary12",
            )
            assertFalse(summary12.contains("14:00"))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}
