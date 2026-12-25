package io.github.brunoalumn.skysplit.data.network

import io.github.brunoalumn.skysplit.core.model.WeatherModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class ForecastParsersTest {

    @Test
    fun `open-meteo forecast parses hourly points, shifts rain by +1, and restores 3h ECMWF steps`() {
        val baseSec = 1_766_534_400L // 2025-12-24T00:00:00Z
        val json = """
            {
              "hourly": {
                "time": [${baseSec}, ${baseSec + 3600}, ${baseSec + 7200}, ${baseSec + 10800}, ${baseSec + 14400}],
                "temperature_2m": [10.0, 11.0, 12.0, 13.0, null],
                "precipitation": [0.0, 0.3, 0.3, 0.3, 0.0],
                "precipitation_probability": [10, 60, 60, 60, 0],
                "wind_speed_10m": [4.0, 5.0, 6.0, 5.5, null],
                "wind_gusts_10m": [8.0, 9.0, 10.0, 9.5, null],
                "wind_direction_10m": [180, 190, 200, 210, null],
                "cloud_cover": [50, 70, 80, 40, null],
                "relative_humidity_2m": [75, 80, 82, 70, null],
                "weather_code": [3, 61, 61, 2, null]
              }
            }
        """.trimIndent()

        val forecast = ForecastParsers.parseOpenMeteoForecast(json, WeatherModel.ECMWF, fetchedAtMillis = 999L)

        assertNull(forecast.error)
        assertEquals(WeatherModel.ECMWF, forecast.model)
        assertEquals(4, forecast.points.size) // trailing null point trimmed

        val first = forecast.points[0]
        assertEquals(baseSec * 1000L, first.epochMillis)
        assertEquals(10.0, first.temperatureC)
        assertEquals(4.0, first.windSpeedMs)
        assertEquals(8.0, first.windGustsMs)
        assertEquals(180.0, first.windDirectionDeg)
        assertEquals(75.0, first.humidityPct)
        assertEquals(3, first.weatherCode)
        // Precipitation shifted from index + 1
        assertEquals(0.3, first.precipitationMm)
        assertEquals(60.0, first.precipitationProbabilityPct)
        // 3-hour ECMWF block total restored (0.3 * 3 = 0.9 mm)
        assertEquals(3, first.precipitationStepHours)
        assertEquals(0.9, first.precipitationStepTotalMm)
    }

    @Test
    fun `open-meteo error response returns ModelForecast with error message`() {
        val json = """{"error": true, "reason": "Model not available"}"""
        val forecast = ForecastParsers.parseOpenMeteoForecast(json, WeatherModel.METEO_FRANCE, fetchedAtMillis = 100L)

        assertTrue(forecast.points.isEmpty())
        assertEquals("Model not available", forecast.error)
    }

    @Test
    fun `met norway compact parses instant details, next_1_hours, next_6_hours, and ISO-8601 UTC`() {
        val json = """
            {
              "properties": {
                "timeseries": [
                  {
                    "time": "2026-06-15T12:00:00Z",
                    "data": {
                      "instant": {
                        "details": {
                          "air_temperature": 21.4,
                          "cloud_area_fraction": 35.0,
                          "relative_humidity": 52.0,
                          "wind_from_direction": 245.0,
                          "wind_speed": 3.8,
                          "wind_speed_of_gust": 6.2
                        }
                      },
                      "next_1_hours": {
                        "summary": { "symbol_code": "lightrainshowers_day" },
                        "details": { "precipitation_amount": 0.4, "probability_of_precipitation": 45.0 }
                      }
                    }
                  },
                  {
                    "time": "2026-06-15T18:00:00Z",
                    "data": {
                      "instant": {
                        "details": {
                          "air_temperature": 18.0,
                          "cloud_area_fraction": 90.0,
                          "relative_humidity": 78.0,
                          "wind_from_direction": 260.0,
                          "wind_speed": 5.1
                        }
                      },
                      "next_6_hours": {
                        "summary": { "symbol_code": "heavyrain" },
                        "details": { "precipitation_amount": 6.6 }
                      }
                    }
                  }
                ]
              }
            }
        """.trimIndent()

        val forecast = ForecastParsers.parseMetNorwayForecast(json, fetchedAtMillis = 555L)

        assertNull(forecast.error)
        assertEquals(WeatherModel.MET_NORWAY, forecast.model)
        assertEquals(2, forecast.points.size)

        val p0 = forecast.points[0]
        assertEquals(21.4, p0.temperatureC)
        assertEquals(3.8, p0.windSpeedMs)
        assertEquals(6.2, p0.windGustsMs)
        assertEquals(245.0, p0.windDirectionDeg)
        assertEquals(35.0, p0.cloudCoverPct)
        assertEquals(52.0, p0.humidityPct)
        assertEquals(0.4, p0.precipitationMm)
        assertEquals(45.0, p0.precipitationProbabilityPct)
        assertEquals(1, p0.precipitationStepHours)
        assertNull(p0.precipitationStepTotalMm)
        assertEquals(80, p0.weatherCode)

        val p1 = forecast.points[1]
        assertEquals(p0.epochMillis + 6L * 3_600_000L, p1.epochMillis)
        assertEquals(6.6, p1.precipitationMm)
        assertEquals(6, p1.precipitationStepHours)
        assertEquals(6.6, p1.precipitationStepTotalMm)
        assertEquals(65, p1.weatherCode)
    }

    @Test
    fun `open-meteo observations parser extracts HourlyObservation entries`() {
        val t0 = 1_766_534_400L
        val json = """
            {
              "hourly": {
                "time": [$t0, ${t0 + 3600}],
                "temperature_2m": [14.2, 15.0],
                "wind_speed_10m": [2.5, 3.1],
                "precipitation": [0.0, 1.2]
              }
            }
        """.trimIndent()

        val obs = ForecastParsers.parseOpenMeteoObservations(json)
        assertEquals(2, obs.size)
        assertEquals(t0 * 1000L, obs[0].epochMillis)
        assertEquals(14.2, obs[0].temperatureC)
        assertEquals(2.5, obs[0].windSpeedMs)
        assertEquals(1.2, obs[0].precipitationMm)
        assertNull(obs[1].precipitationMm)
    }

    @Test
    fun `open-meteo geocoding deduplicates nearby hits and preserves distinct cities`() {
        val json = """
            {
              "results": [
                { "id": 1, "name": "Madrid", "latitude": 40.4168, "longitude": -3.7038, "country": "Spain", "country_code": "ES", "admin1": "Madrid", "timezone": "Europe/Madrid" },
                { "id": 2, "name": "Madrid", "latitude": 40.4200, "longitude": -3.7000, "country": "Spain", "country_code": "ES", "admin1": "Madrid", "timezone": "Europe/Madrid" },
                { "id": 3, "name": "Madrid", "latitude": 35.4061, "longitude": -106.1544, "country": "United States", "country_code": "US", "admin1": "New Mexico", "timezone": "America/Denver" }
              ]
            }
        """.trimIndent()

        val cities = ForecastParsers.parseOpenMeteoGeocoding(json)
        assertEquals(2, cities.size)
        assertEquals("om:1", cities[0].id)
        assertEquals("om:3", cities[1].id)
        assertEquals("ES", cities[0].countryCode)
        assertEquals("US", cities[1].countryCode)
    }

    @Test
    fun `rainviewer manifest parser sorts past and nowcast frames and rejects non-https host`() {
        val valid = """
            {
              "host": "https://tilecache.rainviewer.com/",
              "radar": {
                "past": [
                  { "time": 1700000600, "path": "/v2/radar/1700000600" },
                  { "time": 1700000000, "path": "/v2/radar/1700000000" }
                ],
                "nowcast": [
                  { "time": 1700001200, "path": "/v2/radar/nowcast_1" }
                ]
              }
            }
        """.trimIndent()

        val manifest = ForecastParsers.parseRainViewerManifest(valid)
        assertEquals("https://tilecache.rainviewer.com", manifest.host)
        assertEquals(3, manifest.frames.size)
        assertEquals(1700000000L, manifest.frames[0].epochSeconds)
        assertEquals(false, manifest.frames[0].isForecast)
        assertEquals(1700001200L, manifest.frames[2].epochSeconds)
        assertEquals(true, manifest.frames[2].isForecast)

        // Duplicate or older nowcast timestamps are excluded cleanly
        val overlapping = """
            {
              "host": "https://tilecache.rainviewer.com",
              "radar": {
                "past": [
                  { "time": 1700000600, "path": "/v2/radar/p1" }
                ],
                "nowcast": [
                  { "time": 1700000600, "path": "/v2/radar/dup" },
                  { "time": 1700001200, "path": "/v2/radar/f1" },
                  { "time": 1700001200, "path": "/v2/radar/f1_dup" }
                ]
              }
            }
        """.trimIndent()
        val deduped = ForecastParsers.parseRainViewerManifest(overlapping)
        assertEquals(2, deduped.frames.size)
        assertEquals("/v2/radar/p1", deduped.frames[0].path)
        assertEquals("/v2/radar/f1", deduped.frames[1].path)
        assertEquals(true, deduped.frames[1].isForecast)

        val insecure = """{"host": "http://insecure.example.com", "radar": {"past": [{"time": 1, "path": "/a"}]}}"""
        assertThrows(IOException::class.java) {
            ForecastParsers.parseRainViewerManifest(insecure)
        }
    }

    @Test
    fun `endpoints round coordinates to 4 decimals per MET Norway TOS`() {
        val metUrl = ForecastEndpoints.metNorwayUrl(40.4167754, -3.7037902)
        assertTrue(metUrl.contains("lat=40.4168"))
        assertTrue(metUrl.contains("lon=-3.7038"))

        val omUrl = ForecastEndpoints.forecastUrl(WeatherModel.ECMWF, 40.4167754, -3.7037902)
        assertTrue(omUrl.contains("models=ecmwf_ifs025"))
        assertTrue(omUrl.contains("wind_speed_unit=ms"))
        assertTrue(omUrl.contains("timeformat=unixtime"))
        assertTrue(omUrl.contains("timezone=GMT"))

        val parsedOffset = ForecastParsers.parseIso8601UtcMillis("2026-06-15T14:00:00+02:00")
        val parsedUtc = ForecastParsers.parseIso8601UtcMillis("2026-06-15T12:00:00Z")
        assertNotNull(parsedOffset)
        assertEquals(parsedUtc, parsedOffset)
    }
}
