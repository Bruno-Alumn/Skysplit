package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisoryKind
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.network.ForecastEndpoints
import io.github.brunoalumn.skysplit.data.network.ForecastParsers
import io.github.brunoalumn.skysplit.data.network.OfficialWarningProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SevereWeatherTest {

    private val baseMillis = 499_445L * ForecastAligner.HOUR_MILLIS // exact UTC hour boundary
    private val testCity = City(
        id = "us:nyc",
        name = "New York",
        country = "United States",
        countryCode = "US",
        latitude = 40.7128,
        longitude = -74.0060,
        timeZoneId = "UTC",
    )

    private fun buildComparison(
        gustsMs: Double = 5.0,
        rainMm: Double = 0.0,
        tempC: Double = 18.0,
        apparentC: Double = 18.0,
        weatherCode: Int = 1,
    ) = ConsensusEngine.compute(
        city = testCity,
        modelForecasts = mapOf(
            WeatherModel.ECMWF to ModelForecast(
                model = WeatherModel.ECMWF,
                fetchedAtMillis = baseMillis,
                points = (0 until 12).map { h ->
                    ForecastPoint(
                        epochMillis = baseMillis + h * ForecastAligner.HOUR_MILLIS,
                        temperatureC = tempC,
                        apparentTemperatureC = apparentC,
                        windSpeedMs = 6.0,
                        windGustsMs = if (h == 3) gustsMs else 5.0,
                        precipitationMm = if (h == 4) rainMm else 0.0,
                        cloudCoverPct = 40.0,
                        weatherCode = if (h == 4) weatherCode else 1,
                    )
                },
            ),
            WeatherModel.GFS to ModelForecast(
                model = WeatherModel.GFS,
                fetchedAtMillis = baseMillis,
                points = (0 until 12).map { h ->
                    ForecastPoint(
                        epochMillis = baseMillis + h * ForecastAligner.HOUR_MILLIS,
                        temperatureC = tempC,
                        apparentTemperatureC = apparentC,
                        windSpeedMs = 6.5,
                        windGustsMs = if (h == 3) gustsMs + 1.0 else 5.0,
                        precipitationMm = if (h == 4) rainMm + 0.5 else 0.0,
                        cloudCoverPct = 45.0,
                        weatherCode = if (h == 4) weatherCode else 1,
                    )
                },
            ),
        ),
        enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
        nowMillis = baseMillis,
    )

    @Test
    fun `detects extreme gusts, heavy rain, thunderstorms, heat, and deduplicates overlapping official warnings`() {
        val calm = buildComparison()
        assertTrue(SevereWeatherEngine.evaluate(calm, nowMillis = baseMillis).isEmpty())

        val stormy = buildComparison(
            gustsMs = 26.5, // ~95 km/h -> EXTREME
            rainMm = 12.0,  // >= 8 mm/h -> SEVERE
            apparentC = 37.5, // >= 36 C -> SEVERE
            weatherCode = 95, // Thunderstorm -> SEVERE
        )
        val consensusOnly = SevereWeatherEngine.evaluate(stormy, nowMillis = baseMillis)
        assertEquals(4, consensusOnly.size)
        // Highest severity (Extreme wind gusts) sorts first
        assertEquals(WeatherAdvisoryKind.WIND_GUSTS, consensusOnly[0].kind)
        assertEquals(WeatherAdvisorySeverity.EXTREME, consensusOnly[0].severity)
        assertEquals(3, consensusOnly[0].peakHourIndex)

        // Official NWS Wind Warning suppresses the duplicate consensus wind gusts advisory
        val officialWind = WeatherAdvisory(
            id = "nws:wind-1",
            kind = WeatherAdvisoryKind.OFFICIAL,
            severity = WeatherAdvisorySeverity.EXTREME,
            title = "High Wind Warning",
            summary = "Damaging winds up to 60 mph",
            source = "NWS",
            onsetMillis = baseMillis,
            expiresMillis = baseMillis + 8L * ForecastAligner.HOUR_MILLIS,
            isOfficial = true,
        )
        val merged = SevereWeatherEngine.evaluate(stormy, officialWarnings = listOf(officialWind), nowMillis = baseMillis)
        assertEquals("nws:wind-1", merged.first().id)
        assertFalse(merged.any { it.kind == WeatherAdvisoryKind.WIND_GUSTS })
        assertTrue(merged.any { it.kind == WeatherAdvisoryKind.HEAVY_RAIN })

        val alertPayload = SevereWeatherEngine.detectSevereWeatherAlert("New York", testCity.id, merged)
        assertNotNull(alertPayload)
        assertTrue(alertPayload!!.first.contains("High Wind Warning"))
        assertTrue(alertPayload.second.contains("NWS"))
    }

    @Test
    fun `parses official NWS, MET Norway, and Bright Sky DWD feeds and filters expired or test alerts`() {
        val nowMillis = ForecastParsers.parseIso8601UtcMillis("2026-12-25T10:00:00Z")!!

        val nwsJson = """
            {
              "features": [
                {
                  "id": "alert-active",
                  "properties": {
                    "id": "urn:oid:nws:1",
                    "status": "Actual",
                    "event": "Winter Storm Warning",
                    "headline": "Winter Storm Warning until 6 PM",
                    "severity": "Severe",
                    "senderName": "NWS New York NY",
                    "onset": "2026-12-25T09:00:00Z",
                    "expires": "2026-12-25T18:00:00Z"
                  }
                },
                {
                  "id": "alert-test",
                  "properties": {
                    "status": "Test",
                    "event": "Test Alert",
                    "severity": "Extreme",
                    "expires": "2026-12-25T18:00:00Z"
                  }
                },
                {
                  "id": "alert-expired",
                  "properties": {
                    "status": "Actual",
                    "event": "Old Advisory",
                    "severity": "Moderate",
                    "expires": "2026-12-25T08:00:00Z"
                  }
                }
              ]
            }
        """.trimIndent()
        val nws = ForecastParsers.parseNwsWarnings(nwsJson, nowMillis)
        assertEquals(1, nws.size)
        assertEquals("Winter Storm Warning", nws[0].title)
        assertEquals("NWS", nws[0].source)
        assertEquals(WeatherAdvisorySeverity.SEVERE, nws[0].severity)

        val metNoJson = """
            {
              "features": [
                {
                  "id": "met-1",
                  "properties": {
                    "eventAwarenessName": "Strong gale",
                    "awarenessLevel": "3; orange; Severe",
                    "description": "Strong gusts along the coast.",
                    "eventEndingTime": "2026-12-25T22:00:00Z"
                  }
                }
              ]
            }
        """.trimIndent()
        val metNo = ForecastParsers.parseMetNorwayAlerts(metNoJson, nowMillis)
        assertEquals(1, metNo.size)
        assertEquals("Strong gale", metNo[0].title)
        assertEquals("MET Norway", metNo[0].source)
        assertEquals(WeatherAdvisorySeverity.SEVERE, metNo[0].severity)

        val dwdJson = """
            {
              "alerts": [
                {
                  "id": 42,
                  "status": "actual",
                  "event_en": "Heavy Rain",
                  "headline_en": "Official WARNING of HEAVY RAIN",
                  "severity": "extreme",
                  "onset": "2026-12-25T09:00:00+00:00",
                  "expires": "2026-12-25T20:00:00+00:00"
                }
              ]
            }
        """.trimIndent()
        val dwd = ForecastParsers.parseBrightSkyAlerts(dwdJson, nowMillis)
        assertEquals(1, dwd.size)
        assertEquals("Heavy Rain", dwd[0].title)
        assertEquals("DWD", dwd[0].source)
        assertEquals(WeatherAdvisorySeverity.EXTREME, dwd[0].severity)
    }

    @Test
    fun `country-gated official warning endpoints avoid wasted network requests outside covered regions`() {
        assertEquals(OfficialWarningProvider.NWS, ForecastEndpoints.officialWarningsEndpoint(testCity)?.provider)
        assertEquals(
            OfficialWarningProvider.MET_NORWAY,
            ForecastEndpoints.officialWarningsEndpoint(testCity.copy(countryCode = "NO"))?.provider,
        )
        assertEquals(
            OfficialWarningProvider.BRIGHT_SKY_DWD,
            ForecastEndpoints.officialWarningsEndpoint(testCity.copy(countryCode = "DE"))?.provider,
        )
        assertNull(ForecastEndpoints.officialWarningsEndpoint(testCity.copy(countryCode = "JP")))
        assertNull(ForecastEndpoints.officialWarningsEndpoint(testCity.copy(countryCode = "")))
    }

    @Test
    fun `officialCoversKind avoids substring false positives on advisory or service and still deduplicates true ice warnings`() {
        val iceComp = buildComparison(weatherCode = 66) // Freezing rain
        val unrelatedAdvisory = WeatherAdvisory(
            id = "nws:fog-1",
            kind = WeatherAdvisoryKind.OFFICIAL,
            severity = WeatherAdvisorySeverity.MODERATE,
            title = "Dense Fog Advisory",
            summary = "National Weather Service localized mist risk",
            source = "NWS",
            onsetMillis = baseMillis,
            expiresMillis = baseMillis + 6L * ForecastAligner.HOUR_MILLIS,
            isOfficial = true,
        )
        // Must NOT suppress consensus FREEZING_RAIN due to "is" in Advisory/mist/risk or "ice" in Service!
        assertFalse(SevereWeatherEngine.officialCoversKind(unrelatedAdvisory, WeatherAdvisoryKind.FREEZING_RAIN))
        val mergedWithFog = SevereWeatherEngine.evaluate(
            comparison = iceComp,
            officialWarnings = listOf(unrelatedAdvisory),
            nowMillis = baseMillis,
        )
        assertTrue(mergedWithFog.any { it.kind == WeatherAdvisoryKind.FREEZING_RAIN })

        // Genuine ice / Norwegian isdekke / German Glätte warnings DO suppress duplicate consensus freezing rain
        val realIce = unrelatedAdvisory.copy(id = "nws:ice-1", title = "Ice Storm Warning", summary = "Heavy freezing rain")
        val norwegianIce = unrelatedAdvisory.copy(id = "metno:ice-1", title = "Isdekke", summary = "Underkjølt regn")
        assertTrue(SevereWeatherEngine.officialCoversKind(realIce, WeatherAdvisoryKind.FREEZING_RAIN))
        assertTrue(SevereWeatherEngine.officialCoversKind(norwegianIce, WeatherAdvisoryKind.FREEZING_RAIN))
        val mergedWithIce = SevereWeatherEngine.evaluate(
            comparison = iceComp,
            officialWarnings = listOf(realIce),
            nowMillis = baseMillis,
        )
        assertFalse(mergedWithIce.any { it.kind == WeatherAdvisoryKind.FREEZING_RAIN })
    }

    @Test
    fun `evaluate filters malformed timestamps, deduplicates keeping highest severity, and ignores NaN metrics`() {
        val invertedWindow = WeatherAdvisory(
            id = "bad:inverted",
            kind = WeatherAdvisoryKind.OFFICIAL,
            severity = WeatherAdvisorySeverity.EXTREME,
            title = "Inverted Window",
            summary = "Invalid",
            source = "NWS",
            onsetMillis = baseMillis + 5L * ForecastAligner.HOUR_MILLIS,
            expiresMillis = baseMillis + 2L * ForecastAligner.HOUR_MILLIS,
            isOfficial = true,
        )
        val blankTitle = invertedWindow.copy(id = "bad:blank", title = "   ", onsetMillis = baseMillis, expiresMillis = baseMillis + 4L * ForecastAligner.HOUR_MILLIS)
        val dupLow = WeatherAdvisory(
            id = "nws:dup-1",
            kind = WeatherAdvisoryKind.OFFICIAL,
            severity = WeatherAdvisorySeverity.MODERATE,
            title = "Wind Advisory",
            summary = "Moderate",
            source = "NWS",
            onsetMillis = baseMillis,
            expiresMillis = baseMillis + 6L * ForecastAligner.HOUR_MILLIS,
            isOfficial = true,
        )
        val dupHigh = dupLow.copy(severity = WeatherAdvisorySeverity.EXTREME, title = "High Wind Warning")

        val evaluated = SevereWeatherEngine.evaluate(
            comparison = null,
            officialWarnings = listOf(invertedWindow, blankTitle, dupLow, dupHigh),
            nowMillis = baseMillis,
        )
        assertEquals(1, evaluated.size)
        assertEquals(WeatherAdvisorySeverity.EXTREME, evaluated[0].severity)
        assertEquals("High Wind Warning", evaluated[0].title)

        // NaN gusts/rain/apparentTemp do not trigger bogus extreme alerts; apparent NaN falls back to finite temp
        val nanComp = ConsensusEngine.compute(
            city = testCity,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to ModelForecast(
                    model = WeatherModel.ECMWF,
                    fetchedAtMillis = baseMillis,
                    points = (0 until 6).map { h ->
                        ForecastPoint(
                            epochMillis = baseMillis + h * ForecastAligner.HOUR_MILLIS,
                            temperatureC = if (h == 1) 41.0 else 20.0,
                            apparentTemperatureC = Double.NaN,
                            windGustsMs = Double.POSITIVE_INFINITY,
                            precipitationMm = Double.POSITIVE_INFINITY,
                        )
                    },
                ),
            ),
            enabledModels = setOf(WeatherModel.ECMWF),
            nowMillis = baseMillis,
        )
        val consensus = SevereWeatherEngine.evaluate(nanComp, nowMillis = baseMillis)
        assertEquals(1, consensus.size)
        assertEquals(WeatherAdvisoryKind.EXTREME_HEAT, consensus[0].kind)
        assertEquals(WeatherAdvisorySeverity.EXTREME, consensus[0].severity)
    }

    @Test
    fun `thunderstorms restrict to WMO 95-99 and 6h rolling heavy rain reports wet model count across the 6h window`() {
        // Invalid weather code 120 (> 99) must NOT trigger a thunderstorm advisory
        val invalidCodeComp = buildComparison(weatherCode = 120)
        assertTrue(SevereWeatherEngine.evaluate(invalidCodeComp, nowMillis = baseMillis).isEmpty())

        // 6h rolling heavy rain where hour 0 of the 6h window is dry (0 mm) while hours 1..5 pour 6 mm/h (= 30 mm total)
        // with null precipitationProbabilityPct -> must trigger SEVERE heavy rain and report "2/2 models" (never "0/2 models")
        val rollingRainComp = ConsensusEngine.compute(
            city = testCity,
            modelForecasts = listOf(WeatherModel.ECMWF, WeatherModel.GFS).associateWith { model ->
                ModelForecast(
                    model = model,
                    fetchedAtMillis = baseMillis,
                    points = (0 until 12).map { h ->
                        ForecastPoint(
                            epochMillis = baseMillis + h * ForecastAligner.HOUR_MILLIS,
                            temperatureC = 16.0,
                            precipitationMm = if (h in 1..5) 6.0 else 0.0,
                            precipitationProbabilityPct = null,
                        )
                    },
                )
            },
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = baseMillis,
        )
        val advisories = SevereWeatherEngine.evaluate(rollingRainComp, nowMillis = baseMillis)
        assertEquals(1, advisories.size)
        assertEquals(WeatherAdvisoryKind.HEAVY_RAIN, advisories[0].kind)
        assertEquals(WeatherAdvisorySeverity.SEVERE, advisories[0].severity)
        assertTrue(advisories[0].summary.contains("30 mm over 6 h"), "Unexpected summary: ${advisories[0].summary}")
        assertTrue(advisories[0].summary.contains("2/2 models"), "Expected 2/2 models in: ${advisories[0].summary}")
    }

    @Test
    fun `evaluate skips past-ended consensus hours, drops stale open-ended warnings, and builds stable condition dedupe keys`() {
        // Peak gusts at h=3 (baseMillis + 3h) and rain/thunder at h=4 (baseMillis + 4h)
        val stormy = buildComparison(
            gustsMs = 26.5,
            rainMm = 12.0,
            weatherCode = 95,
        )

        // At baseMillis + 5h, BOTH h=3 (ended at +4h) and h=4 (ended at +5h) have already ended,
        // even though naive peak+3h / peak+6h expiry would still be in the future!
        val afterPeaks = baseMillis + 5L * ForecastAligner.HOUR_MILLIS
        val evaluatedLater = SevereWeatherEngine.evaluate(stormy, nowMillis = afterPeaks)
        assertTrue(evaluatedLater.isEmpty(), "Past-ended consensus peaks must never fire: $evaluatedLater")

        // Open-ended official warning (expiresMillis == null) older than 24h past onset is dropped as stale
        val staleOpenEnded = WeatherAdvisory(
            id = "nws:open-stale",
            kind = WeatherAdvisoryKind.OFFICIAL,
            severity = WeatherAdvisorySeverity.EXTREME,
            title = "Old Flood Warning",
            summary = "No expiry provided",
            source = "NWS",
            onsetMillis = baseMillis - 25L * ForecastAligner.HOUR_MILLIS,
            expiresMillis = null,
            isOfficial = true,
        )
        val recentOpenEnded = staleOpenEnded.copy(
            id = "nws:open-fresh",
            title = "Active Flood Warning",
            onsetMillis = baseMillis - 2L * ForecastAligner.HOUR_MILLIS,
        )
        val filtered = SevereWeatherEngine.evaluate(
            comparison = null,
            officialWarnings = listOf(staleOpenEnded, recentOpenEnded),
            nowMillis = baseMillis,
        )
        assertEquals(1, filtered.size)
        assertEquals("nws:open-fresh", filtered[0].id)

        // Condition dedupe keys: official keys on ID, consensus keys on hazard kind (stable across peak hour shifts)
        assertEquals("severe|us:nyc|nws:open-fresh", SevereWeatherEngine.conditionDedupeKey(testCity.id, recentOpenEnded))
        val activeConsensus = SevereWeatherEngine.evaluate(stormy, nowMillis = baseMillis)
        val windAdvisory = activeConsensus.first { it.kind == WeatherAdvisoryKind.WIND_GUSTS }
        assertEquals("severe|us:nyc|consensus:WIND_GUSTS", SevereWeatherEngine.conditionDedupeKey(testCity.id, windAdvisory))
    }

    @Test
    fun `evaluate guards signed overflow on extreme open-ended onsetMillis, deduplicates blank IDs case-insensitively, and sanitizes control chars in dedupe keys`() {
        val overflowOpenEnded = WeatherAdvisory(
            id = "nws:overflow-onset",
            kind = WeatherAdvisoryKind.OFFICIAL,
            severity = WeatherAdvisorySeverity.EXTREME,
            title = "Corrupt Ancient Warning",
            summary = "Extreme onsetMillis",
            source = "NWS",
            onsetMillis = Long.MIN_VALUE,
            expiresMillis = null,
            isOfficial = true,
        )
        val blankIdA = WeatherAdvisory(
            id = "  ",
            kind = WeatherAdvisoryKind.OFFICIAL,
            severity = WeatherAdvisorySeverity.MODERATE,
            title = "Gale Warning ",
            summary = "Moderate",
            source = "NWS",
            onsetMillis = baseMillis,
            expiresMillis = baseMillis + 4L * ForecastAligner.HOUR_MILLIS,
            isOfficial = true,
        )
        val blankIdB = blankIdA.copy(
            id = "",
            severity = WeatherAdvisorySeverity.EXTREME,
            title = "gale warning",
            source = " nws ",
        )

        val evaluated = SevereWeatherEngine.evaluate(
            comparison = null,
            officialWarnings = listOf(overflowOpenEnded, blankIdA, blankIdB),
            nowMillis = baseMillis,
        )
        assertEquals(1, evaluated.size, "Overflow open-ended warning must be dropped and blank-ID duplicates collapsed")
        assertEquals(WeatherAdvisorySeverity.EXTREME, evaluated[0].severity)

        val dirtyIdAdvisory = blankIdB.copy(id = "nws:id\twith\nnewlines\r1")
        val key = SevereWeatherEngine.conditionDedupeKey("us:nyc\t1", dirtyIdAdvisory)
        assertFalse(key.contains('\n'))
        assertFalse(key.contains('\r'))
        assertFalse(key.contains('\t'))
    }

    @Test
    fun `official thunderstorm warning does not suppress consensus wind gusts`() {
        val thunderWarn = WeatherAdvisory(
            id = "nws:thunder",
            kind = WeatherAdvisoryKind.THUNDERSTORM,
            severity = WeatherAdvisorySeverity.SEVERE,
            title = "Severe Thunderstorm Warning",
            summary = "Frequent lightning and hail",
            source = "NWS",
            isOfficial = true,
        )
        assertFalse(SevereWeatherEngine.officialCoversKind(thunderWarn, WeatherAdvisoryKind.WIND_GUSTS))
        assertTrue(SevereWeatherEngine.officialCoversKind(thunderWarn, WeatherAdvisoryKind.THUNDERSTORM))

        val stormWarn = thunderWarn.copy(
            id = "nws:storm",
            kind = WeatherAdvisoryKind.OFFICIAL,
            title = "Coastal Storm Warning",
            summary = "Damaging gusts along the coast",
        )
        assertTrue(SevereWeatherEngine.officialCoversKind(stormWarn, WeatherAdvisoryKind.WIND_GUSTS))
    }
}
