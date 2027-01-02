package io.github.brunoalumn.skysplit.data.network

import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
        assertTrue(omUrl.contains("forecast_days=8"))
        assertTrue(omUrl.contains("wind_speed_unit=ms"))
        assertTrue(omUrl.contains("timeformat=unixtime"))
        assertTrue(omUrl.contains("timezone=GMT"))

        val obsUrl = ForecastEndpoints.observationsUrl(40.4167754, -3.7037902)
        assertTrue(obsUrl.contains("past_days=3"))

        assertEquals("0.0000", ForecastEndpoints.formatCoord(Double.NaN))
        assertEquals("0.0000", ForecastEndpoints.formatCoord(Double.POSITIVE_INFINITY))

        val parsedOffset = ForecastParsers.parseIso8601UtcMillis("2026-06-15T14:00:00+02:00")
        val parsedShortOffset = ForecastParsers.parseIso8601UtcMillis("2026-06-15T14:00:00+02")
        val parsedUtc = ForecastParsers.parseIso8601UtcMillis("2026-06-15T12:00:00Z")
        assertNotNull(parsedOffset)
        assertEquals(parsedUtc, parsedOffset)
        assertEquals(parsedUtc, parsedShortOffset)

        // Reject invalid ISO-8601 timezone offsets and trailing garbage after Z
        assertNull(ForecastParsers.parseIso8601UtcMillis("2026-06-15T12:00:00Zfoo"))
        assertNull(ForecastParsers.parseIso8601UtcMillis("2026-06-15T12:00:00+25:00"))
        assertNull(ForecastParsers.parseIso8601UtcMillis("2026-06-15T12:00:00+02:75"))
    }

    @Test
    fun `parsers sanitize NaN, Infinity, malformed JSON, MET Norway trailing steps, and snake_case awareness_level`() {
        val t0 = 1_766_534_400L
        val openMeteoWithBadNumbers = """
            {
              "hourly": {
                "time": [$t0, ${t0 + 3600}],
                "temperature_2m": [NaN, 15.0],
                "precipitation": [0.0, -2.5],
                "wind_speed_10m": [Infinity, 4.0],
                "wind_direction_10m": [-90.0, 450.0],
                "relative_humidity_2m": [150.0, 60.0],
                "pressure_msl": [0.0, 1013.2]
              }
            }
        """.trimIndent()
        val om = ForecastParsers.parseOpenMeteoForecast(openMeteoWithBadNumbers, WeatherModel.GFS, 1L)
        assertNull(om.error)
        assertEquals(2, om.points.size)
        assertNull(om.points[0].temperatureC)
        assertNull(om.points[0].windSpeedMs)
        assertNull(om.points[0].precipitationMm)
        assertEquals(270.0, om.points[0].windDirectionDeg)
        assertEquals(100.0, om.points[0].humidityPct)
        assertNull(om.points[0].pressureHpa)
        assertEquals(90.0, om.points[1].windDirectionDeg)
        assertEquals(1013.2, om.points[1].pressureHpa)

        // Air quality with NaN/Infinity must not crash or silently produce AQI = 0
        val aqJson = """
            {
              "hourly": {
                "time": [$t0, ${t0 + 3600}],
                "european_aqi": [NaN, 42.4],
                "us_aqi": [Infinity, 55.0],
                "pm2_5": [-1.0, 8.5]
              }
            }
        """.trimIndent()
        val aq = ForecastParsers.parseOpenMeteoAirQuality(aqJson, cityId = "c1", fetchedAtMillis = 10L)
        assertNotNull(aq)
        assertEquals(1, aq!!.points.size)
        assertEquals(42, aq.points[0].europeanAqi)
        assertEquals(55, aq.points[0].usAqi)

        // Malformed observations returns emptyList() instead of throwing SerializationException
        assertTrue(ForecastParsers.parseOpenMeteoObservations("{not-json").isEmpty())

        // Malformed RainViewer manifest throws IOException cleanly and blocks path traversal
        assertThrows(IOException::class.java) {
            ForecastParsers.parseRainViewerManifest("{corrupt")
        }
        assertThrows(IOException::class.java) {
            ForecastParsers.parseRainViewerManifest(
                """{"host":"https://tilecache.rainviewer.com","radar":{"past":[{"time":1700000000,"path":"/v2/../etc/passwd"}]}}""",
            )
        }

        // MET Norway step with neither next_1_hours nor next_6_hours uses stepHours=1 and falls back to next_12_hours symbol
        val metNoTrailing = """
            {
              "properties": {
                "timeseries": [
                  {
                    "time": "2026-06-15T12:00:00Z",
                    "data": {
                      "instant": { "details": { "air_temperature": 19.0, "wind_speed": 2.0 } },
                      "next_12_hours": { "summary": { "symbol_code": "partlycloudy_day" } }
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        val met = ForecastParsers.parseMetNorwayForecast(metNoTrailing, 1L)
        assertNull(met.error)
        assertEquals(1, met.points.size)
        assertEquals(1, met.points[0].precipitationStepHours)
        assertNull(met.points[0].precipitationStepTotalMm)
        assertEquals(2, met.points[0].weatherCode)

        // MET Norway MetAlerts snake_case awareness_level, non-actual status filtering & deduplication
        val alertsJson = """
            {
              "features": [
                {
                  "id": "a1",
                  "properties": {
                    "status": "Actual",
                    "eventAwarenessName": "Strong wind",
                    "awareness_level": "3; orange; Severe",
                    "expires": "2099-01-01T00:00:00Z"
                  }
                },
                {
                  "id": "a1",
                  "properties": {
                    "status": "Actual",
                    "eventAwarenessName": "Strong wind",
                    "awareness_level": "3; orange; Severe",
                    "expires": "2099-01-01T00:00:00Z"
                  }
                },
                {
                  "id": "a2",
                  "properties": {
                    "status": "Exercise",
                    "eventAwarenessName": "Drill",
                    "severity": "Extreme",
                    "expires": "2099-01-01T00:00:00Z"
                  }
                }
              ]
            }
        """.trimIndent()
        val alerts = ForecastParsers.parseMetNorwayAlerts(alertsJson, nowMillis = 1_700_000_000_000L)
        assertEquals(1, alerts.size)
        assertEquals(WeatherAdvisorySeverity.SEVERE, alerts[0].severity)
    }

    @Test
    fun `ForecastClient enforces body size cap, honors 429 Retry-After cooldown, classifies timeouts, and propagates CancellationException`() = runBlocking {
        // 1. Oversized response body is rejected cleanly
        val hugeBody = "x".repeat(128).toResponseBody("application/json".toMediaType())
        assertThrows(IOException::class.java) {
            hugeBody.readBoundedBytes(maxBytes = 64L)
        }

        // 2. HTTP 429 with Retry-After records cooldown and skips redundant requests until window elapses
        val callCount = AtomicInteger(0)
        val rateLimitedHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                callCount.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .header("Retry-After", "120")
                    .body("".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val client = ForecastClient(httpClient = rateLimitedHttp)
        val paris = City(id = "paris", name = "Paris", latitude = 48.8566, longitude = 2.3522, countryCode = "FR")
        val t0 = 1_700_000_000_000L
        val first = client.fetchModelForecast(paris, WeatherModel.GFS, nowMillis = t0)
        assertEquals("Rate limited", first.error)
        assertEquals(1, callCount.get())

        val secondWithinCooldown = client.fetchModelForecast(paris, WeatherModel.GFS, nowMillis = t0 + 30_000L)
        assertEquals("Rate limited", secondWithinCooldown.error)
        assertEquals(1, callCount.get(), "Second call within Retry-After window must not hit network")

        // 3. SocketTimeoutException maps cleanly to Request timed out, and invalid coordinates fail fast without I/O
        val timeoutHttp = OkHttpClient.Builder()
            .addInterceptor { throw SocketTimeoutException("read timed out") }
            .build()
        val timeoutClient = ForecastClient(httpClient = timeoutHttp)
        val timedOut = timeoutClient.fetchModelForecast(paris, WeatherModel.ECMWF, nowMillis = t0)
        assertEquals("Request timed out", timedOut.error)

        val badCity = City(id = "bad", name = "Bad", latitude = Double.NaN, longitude = 0.0)
        val invalidResult = timeoutClient.fetchModelForecast(badCity, WeatherModel.ECMWF, nowMillis = t0)
        assertEquals("Invalid location coordinates", invalidResult.error)

        // 4. CancellationException is NEVER swallowed by fetchModelForecast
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
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val slowClient = ForecastClient(httpClient = slowHttp)
        val deferred = async(Dispatchers.IO) {
            slowClient.fetchModelForecast(paris, WeatherModel.ICON, nowMillis = t0)
        }
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS))
            deferred.cancel()
            delay(20L)
            assertTrue(deferred.isCancelled)
            assertFalse(deferred.isActive)
            var sawCancellation = false
            try {
                deferred.await()
            } catch (_: CancellationException) {
                sawCancellation = true
            }
            assertTrue(sawCancellation, "CancellationException must propagate instead of being swallowed")
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `parsers strip UTF-8 BOM, tolerate string-encoded and malformed array elements, deduplicate unsorted timestamps, and reject negative percentages`() {
        val t0 = 1_766_534_400L // 2025-12-24T00:00:00Z
        val bom = "\uFEFF"

        // 1. Open-Meteo: BOM + unsorted/duplicate timestamps + string-encoded numbers + float WMO code + null time + negative humidity/cloud/prob + mismatched array lengths
        val openMeteoMalformed = bom + """
            {
              "hourly": {
                "time": [${t0 + 7200}, $t0, null, ${t0 + 3600}, "$t0", ${t0 + 10800}],
                "temperature_2m": ["12.0", 9.0, 99.0, "11.0", "10.0"],
                "precipitation": ["0.3", 0.0, 5.0, "0.3", 0.0, "0.3"],
                "precipitation_probability": [-15.0, 10, 50, "60", 10, 60],
                "wind_speed_10m": ["6.0", -2.0, 1.0, "5.0", "4.0"],
                "wind_gusts_10m": [-1.0, 7.0, 1.0, "9.0", "8.0"],
                "cloud_cover": [-20.0, 30, 50, "70", "50"],
                "relative_humidity_2m": [-5.0, 40, 50, "80", "75"],
                "uv_index": [-0.5, 1.0, 1.0, "2.5", "0.0"],
                "weather_code": [61.0, 1, 2, "61", 3.0]
              }
            }
        """.trimIndent()
        val om = ForecastParsers.parseOpenMeteoForecast(openMeteoMalformed, WeatherModel.ECMWF, fetchedAtMillis = 100L)
        assertNull(om.error, "BOM + malformed Open-Meteo cells must not fail whole forecast: ${om.error}")
        assertEquals(3, om.points.size) // t0, t0+3600, t0+7200 (t0+10800 has no temp/wind so trimmed; duplicate t0 collapsed)
        assertEquals(listOf(t0 * 1000L, (t0 + 3600L) * 1000L, (t0 + 7200L) * 1000L), om.points.map { it.epochMillis })
        assertEquals(10.0, om.points[0].temperatureC) // latest duplicate t0 wins
        assertEquals(4.0, om.points[0].windSpeedMs)
        assertEquals(75.0, om.points[0].humidityPct)
        assertEquals(3, om.points[0].weatherCode) // float-encoded 3.0 parsed cleanly
        // Shifted precipitation/probability resolved by timestamp (t + 3600) even when input was unsorted & duplicated
        assertEquals(0.3, om.points[0].precipitationMm)
        assertEquals(60.0, om.points[0].precipitationProbabilityPct)
        // 3h ECMWF step total restored cleanly despite duplicate & unsorted input
        assertEquals(3, om.points[0].precipitationStepHours)
        assertEquals(0.9, om.points[0].precipitationStepTotalMm)
        // Negative humidity, cloud cover, precip prob, wind gusts, UV rejected as null
        assertNull(om.points[2].humidityPct)
        assertNull(om.points[2].cloudCoverPct)
        assertNull(om.points[2].windGustsMs)
        assertNull(om.points[2].uvIndex)
        assertNull(om.points[1].precipitationProbabilityPct) // slot t0+7200 had -15.0 prob shifted onto t0+3600

        // 2. Open-Meteo observations: BOM + unsorted & duplicate timestamps
        val obsMalformed = bom + """
            {
              "hourly": {
                "time": [${t0 + 3600}, $t0, "$t0"],
                "temperature_2m": ["15.0", 13.0, "14.2"],
                "wind_speed_10m": ["3.1", 1.0, "2.5"],
                "precipitation": ["1.2", 0.0, 0.0]
              }
            }
        """.trimIndent()
        val obs = ForecastParsers.parseOpenMeteoObservations(obsMalformed)
        assertEquals(2, obs.size)
        assertEquals(t0 * 1000L, obs[0].epochMillis)
        assertEquals(14.2, obs[0].temperatureC)
        assertEquals(1.2, obs[0].precipitationMm)
        assertEquals((t0 + 3600L) * 1000L, obs[1].epochMillis)

        // 3. MET Norway: BOM + null step + duplicate timestamp + string-encoded number + negative humidity/cloud/prob
        val metMalformed = bom + """
            {
              "properties": {
                "timeseries": [
                  null,
                  {
                    "time": "2026-06-15T12:00:00Z",
                    "data": {
                      "instant": {
                        "details": {
                          "air_temperature": "19.0",
                          "cloud_area_fraction": -10.0,
                          "relative_humidity": -5.0,
                          "wind_speed": 3.0
                        }
                      },
                      "next_1_hours": {
                        "details": { "precipitation_amount": 0.2, "probability_of_precipitation": -20.0 }
                      }
                    }
                  },
                  {
                    "time": "2026-06-15T12:00:00Z",
                    "data": {
                      "instant": {
                        "details": {
                          "air_temperature": "21.5",
                          "cloud_area_fraction": -10.0,
                          "relative_humidity": -5.0,
                          "wind_speed": "4.2"
                        }
                      },
                      "next_1_hours": {
                        "details": { "precipitation_amount": "0.5", "probability_of_precipitation": -20.0 }
                      }
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        val met = ForecastParsers.parseMetNorwayForecast(metMalformed, fetchedAtMillis = 100L)
        assertNull(met.error)
        assertEquals(1, met.points.size) // duplicate collapsed
        assertEquals(21.5, met.points[0].temperatureC)
        assertEquals(4.2, met.points[0].windSpeedMs)
        assertEquals(0.5, met.points[0].precipitationMm)
        assertNull(met.points[0].cloudCoverPct)
        assertNull(met.points[0].humidityPct)
        assertNull(met.points[0].precipitationProbabilityPct)

        // 4. Air Quality: BOM + unsorted/duplicate + null time + string numbers
        val aqMalformed = bom + """
            {
              "hourly": {
                "time": [${t0 + 3600}, null, $t0, "$t0"],
                "european_aqi": ["30", 10, 15, "22.4"],
                "pm2_5": ["9.5", 1.0, 2.0, "6.5"]
              }
            }
        """.trimIndent()
        val aq = ForecastParsers.parseOpenMeteoAirQuality(aqMalformed, cityId = "c1", fetchedAtMillis = 10L)
        assertNotNull(aq)
        assertEquals(2, aq!!.points.size)
        assertEquals(t0 * 1000L, aq.points[0].epochMillis)
        assertEquals(22, aq.points[0].europeanAqi)
        assertEquals((t0 + 3600L) * 1000L, aq.points[1].epochMillis)
        assertEquals(30, aq.points[1].europeanAqi)

        // 5. Geocoding: BOM + one null & one malformed entry do not drop valid city
        val geoMalformed = bom + """
            {
              "results": [
                null,
                { "id": 99 },
                { "id": 1, "name": "Oslo", "latitude": 59.9139, "longitude": 10.7522, "country": "Norway", "country_code": "NO", "timezone": "Europe/Oslo" }
              ]
            }
        """.trimIndent()
        val cities = ForecastParsers.parseOpenMeteoGeocoding(geoMalformed)
        assertEquals(1, cities.size)
        assertEquals("Oslo", cities[0].name)

        // 6. Official warnings: BOM + null entry + string BrightSky id + inverted window filtered
        val nowMillis = ForecastParsers.parseIso8601UtcMillis("2026-12-25T10:00:00Z")!!
        val nwsBom = bom + """
            {
              "features": [
                null,
                {
                  "id": "nws-ok",
                  "properties": {
                    "status": "Actual",
                    "event": "Gale Warning",
                    "severity": "Severe",
                    "onset": "2026-12-25T09:00:00Z",
                    "expires": "2026-12-25T18:00:00Z"
                  }
                },
                {
                  "id": "nws-inverted",
                  "properties": {
                    "status": "Actual",
                    "event": "Inverted Warning",
                    "severity": "Extreme",
                    "onset": "2026-12-25T19:00:00Z",
                    "expires": "2026-12-25T18:00:00Z"
                  }
                }
              ]
            }
        """.trimIndent()
        val nwsParsed = ForecastParsers.parseNwsWarnings(nwsBom, nowMillis)
        assertEquals(1, nwsParsed.size)
        assertEquals("Gale Warning", nwsParsed[0].title)

        val dwdBom = bom + """
            {
              "alerts": [
                null,
                {
                  "id": "string-id-42",
                  "status": "actual",
                  "event_en": "Storm",
                  "severity": "severe",
                  "onset": "2026-12-25T09:00:00Z",
                  "expires": "2026-12-25T18:00:00Z"
                }
              ]
            }
        """.trimIndent()
        val dwdParsed = ForecastParsers.parseBrightSkyAlerts(dwdBom, nowMillis)
        assertEquals(1, dwdParsed.size)
        assertEquals("dwd:string-id-42", dwdParsed[0].id)

        // 7. RainViewer: BOM + malformed/null frames skipped + protocol-relative/query/fragment/backslash paths rejected
        val rvMalformed = bom + """
            {
              "host": "https://tilecache.rainviewer.com",
              "radar": {
                "past": [
                  null,
                  { "path": "/v2/radar/missing_time" },
                  { "time": 1700000000, "path": "//evil.com/spoof" },
                  { "time": 1700000100, "path": "/v2/radar/1?api_key=x" },
                  { "time": 1700000200, "path": "/v2/radar/1#frag" },
                  { "time": 1700000300, "path": "/v2\\radar" },
                  { "time": 1700000400, "path": "/" },
                  { "time": "1700000600", "path": "/v2/radar/1700000600" }
                ],
                "nowcast": [
                  { "time": null, "path": "/v2/radar/bad" },
                  { "time": 1700001200, "path": "/v2/radar/nowcast_1" }
                ]
              }
            }
        """.trimIndent()
        val manifest = ForecastParsers.parseRainViewerManifest(rvMalformed)
        assertEquals(2, manifest.frames.size)
        assertEquals("/v2/radar/1700000600", manifest.frames[0].path)
        assertEquals("/v2/radar/nowcast_1", manifest.frames[1].path)
    }

    @Test
    fun `parsers reject physical sentinels before dew point and merge duplicate MET Norway timestamps`() {
        // 150°C sentinel temperature with RH=1% must NOT compute a bogus dew point; 9999 mm precip & WMO 999 rejected
        val omSentinel = """
            {"hourly":{"time":[1750000000,1750003600],"temperature_2m":[150.0,20.0],"relative_humidity_2m":[1.0,50.0],"precipitation":[0.0,9999.0],"weather_code":[999,2]}}
        """.trimIndent()
        val omParsed = ForecastParsers.parseOpenMeteoForecast(omSentinel, WeatherModel.GFS, 1750000000000L)
        assertNull(omParsed.points[0].temperatureC)
        assertNull(omParsed.points[0].dewPointC, "bogus dew point must not be derived from rejected sentinel temperature")
        assertNull(omParsed.points[0].precipitationMm)
        assertNull(omParsed.points[0].weatherCode)

        // Huge sentinel AQI (1e12) must not saturate to Int.MAX_VALUE
        val aqSentinel = """{"hourly":{"time":[1750000000],"european_aqi":[1e12],"pm2_5":[12.0]}}"""
        val aqParsed = ForecastParsers.parseOpenMeteoAirQuality(aqSentinel, "city", 1750000000000L)
        assertNotNull(aqParsed)
        assertNull(aqParsed!!.points[0].europeanAqi)
        assertEquals(12.0, aqParsed.points[0].pm25)

        // MET Norway duplicate timestamp merges complementary fields & summary-only next_1_hours falls back to next_6_hours details
        val metNoDup = """
            {
              "properties": {
                "timeseries": [
                  {
                    "time": "2026-06-01T12:00:00Z",
                    "data": {
                      "instant": { "details": { "air_temperature": 16.0 } },
                      "next_1_hours": { "summary": { "symbol_code": "rainshowers_day" } },
                      "next_6_hours": { "details": { "precipitation_amount": 3.6 } }
                    }
                  },
                  {
                    "time": "2026-06-01T12:00:00Z",
                    "data": {
                      "instant": { "details": { "wind_speed": 5.0 } }
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        val metParsed = ForecastParsers.parseMetNorwayForecast(metNoDup, 1780315200000L)
        assertEquals(1, metParsed.points.size)
        assertEquals(16.0, metParsed.points[0].temperatureC)
        assertEquals(5.0, metParsed.points[0].windSpeedMs)
        assertEquals(3.6, metParsed.points[0].precipitationMm)
        assertEquals(6, metParsed.points[0].precipitationStepHours)

        // Snake-case MetAlerts fields (event_awareness_name / event_ending_time)
        val metAlerts = """
            {
              "features": [
                {
                  "id": "met-1",
                  "properties": {
                    "status": "Actual",
                    "awareness_level": "3; orange; Severe",
                    "event_awareness_name": "Strong gale",
                    "event_ending_time": "2030-01-01T12:00:00Z"
                  }
                }
              ]
            }
        """.trimIndent()
        val alerts = ForecastParsers.parseMetNorwayAlerts(metAlerts, nowMillis = 1750000000000L)
        assertEquals(1, alerts.size)
        assertEquals("Strong gale", alerts[0].title)
        assertNotNull(alerts[0].expiresMillis)
    }
}
