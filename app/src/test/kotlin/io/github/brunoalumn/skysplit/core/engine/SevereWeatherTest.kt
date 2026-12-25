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
}
