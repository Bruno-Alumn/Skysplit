package io.github.brunoalumn.skysplit.data.network

import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.store.AppStore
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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList

class AemetClientTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `geolocation HTML regex extracts 5-digit municipality id`() {
        val html = """
            <html><body>
              <a href='/es/eltiempo/prediccion/municipios/madrid-id28079'>Madrid</a>
            </body></html>
        """.trimIndent()
        assertEquals("28079", AemetParsers.parseGeolocationMunicipalityId(html))

        val tenerifeHtml = """<div data-link="/es/eltiempo/prediccion/municipios/santa-cruz-de-tenerife-id38038"></div>"""
        assertEquals("38038", AemetParsers.parseGeolocationMunicipalityId(tenerifeHtml))

        assertEquals("08019", AemetParsers.parseGeolocationMunicipalityId("municipio: id08019"))
        assertNull(AemetParsers.parseGeolocationMunicipalityId("<html>No municipality found</html>"))
    }

    @Test
    fun `maestro municipios parser and Haversine nearest lookup pick closest Spanish town`() {
        val maestroJson = """
            [
              {"id": "id28079", "nombre": "Madrid", "latitud_dec": "40.4167754", "longitud_dec": "-3.7037902"},
              {"id": "id08019", "nombre": "Barcelona", "latitud_dec": "41.3873974", "longitud_dec": "2.168568"},
              {"id": "id38038", "nombre": "Santa Cruz de Tenerife", "latitud_dec": 28.4636, "longitud_dec": -16.2518}
            ]
        """.trimIndent()
        val parsed = AemetParsers.parseMaestroMunicipios(maestroJson)
        assertEquals(3, parsed.size)
        assertEquals("28079", AemetParsers.findNearestMunicipality(40.42, -3.70, parsed))
        assertEquals("38038", AemetParsers.findNearestMunicipality(28.47, -16.25, parsed))
        // London is far > 100 km away -> rejected cleanly
        assertNull(AemetParsers.findNearestMunicipality(51.5074, -0.1278, parsed))
    }

    @Test
    fun `decodeResponseBytes safely handles both ISO-8859-1 and UTF-8 Spanish payloads`() {
        val sample = "Málaga · A Coruña · Peñíscola"
        val latin1Bytes = sample.toByteArray(Charsets.ISO_8859_1)
        val utf8Bytes = sample.toByteArray(Charsets.UTF_8)

        assertEquals(sample, AemetParsers.decodeResponseBytes(latin1Bytes, declaredCharset = null))
        assertEquals(sample, AemetParsers.decodeResponseBytes(utf8Bytes, declaredCharset = null))
        assertEquals(sample, AemetParsers.decodeResponseBytes(latin1Bytes, declaredCharset = Charsets.ISO_8859_1))
    }

    @Test
    fun `hourly JSON parser converts Ip rain, Spanish wind dirs, kmh to ms, estadoCielo, and Madrid vs Canary timezones`() {
        val hourlyJson = """
            [
              {
                "prediccion": {
                  "dia": [
                    {
                      "fecha": "2026-06-15T00:00:00",
                      "estadoCielo": [
                        {"value": "11", "periodo": "12"},
                        {"value": "25", "periodo": "13"},
                        {"value": "51n", "periodo": "14"}
                      ],
                      "temperatura": [
                        {"value": "27", "periodo": "12"},
                        {"value": "24", "periodo": "13"},
                        {"value": "21", "periodo": "14"}
                      ],
                      "sensTermica": [
                        {"value": "28", "periodo": "12"},
                        {"value": "24", "periodo": "13"},
                        {"value": "20", "periodo": "14"}
                      ],
                      "precipitacion": [
                        {"value": "Ip", "periodo": "12"},
                        {"value": "3.4", "periodo": "13"},
                        {"value": "0", "periodo": "14"}
                      ],
                      "probPrecipitacion": [
                        {"value": "65", "periodo": "1319"}
                      ],
                      "humedadRelativa": [
                        {"value": "40", "periodo": "12"},
                        {"value": "68", "periodo": "13"},
                        {"value": "72", "periodo": "14"}
                      ],
                      "vientoAndRachaMax": [
                        {"direccion": ["O"], "velocidad": ["18"], "periodo": "12"},
                        {"value": "36", "periodo": "12"},
                        {"direccion": ["SO"], "velocidad": ["27"], "periodo": "13"},
                        {"value": "45", "periodo": "13"},
                        {"direccion": ["NO"], "velocidad": ["9"], "periodo": "14"}
                      ]
                    }
                  ]
                }
              }
            ]
        """.trimIndent()

        val madridTz = TimeZone.getTimeZone("Europe/Madrid")
        val canaryTz = TimeZone.getTimeZone("Atlantic/Canary")

        val madridForecast = AemetParsers.parseHourlyForecast(hourlyJson, madridTz, fetchedAtMillis = 1234L)
        assertNull(madridForecast.error)
        assertEquals(WeatherModel.AEMET, madridForecast.model)
        assertEquals(3, madridForecast.points.size)

        val h12 = madridForecast.points[0]
        assertEquals(27.0, h12.temperatureC)
        assertEquals(28.0, h12.apparentTemperatureC)
        assertEquals(0.0, h12.precipitationMm) // "Ip" -> 0.0
        assertEquals(40.0, h12.humidityPct)
        assertNotNull(h12.dewPointC)
        assertEquals(5.0, h12.windSpeedMs!!, 1e-6) // 18 km/h -> 5.0 m/s
        assertEquals(10.0, h12.windGustsMs!!, 1e-6) // 36 km/h -> 10.0 m/s
        assertEquals(270.0, h12.windDirectionDeg) // O (Oeste) -> 270°
        assertEquals(0.0, h12.cloudCoverPct) // 11 -> clear
        assertEquals(0, h12.weatherCode)

        val h13 = madridForecast.points[1]
        assertEquals(24.0, h13.temperatureC)
        assertEquals(3.4, h13.precipitationMm)
        assertEquals(65.0, h13.precipitationProbabilityPct) // 1319 window covers 13:00
        assertEquals(7.5, h13.windSpeedMs!!, 1e-6) // 27 km/h -> 7.5 m/s
        assertEquals(12.5, h13.windGustsMs!!, 1e-6) // 45 km/h -> 12.5 m/s
        assertEquals(225.0, h13.windDirectionDeg) // SO -> 225°
        assertEquals(92.0, h13.cloudCoverPct) // 25 -> very cloudy with rain
        assertEquals(63, h13.weatherCode)

        val h14 = madridForecast.points[2]
        assertEquals(65.0, h14.precipitationProbabilityPct) // 1319 window also covers 14:00
        assertEquals(2.5, h14.windSpeedMs!!, 1e-6) // 9 km/h -> 2.5 m/s
        assertEquals(315.0, h14.windDirectionDeg) // NO -> 315°
        assertEquals(95, h14.weatherCode) // 51n -> thunderstorm

        // Canary Islands (WEST = UTC+1 in June) must be exactly 1 hour later in UTC epoch millis than Madrid (CEST = UTC+2)
        val canaryForecast = AemetParsers.parseHourlyForecast(hourlyJson, canaryTz, fetchedAtMillis = 1234L)
        assertEquals(3, canaryForecast.points.size)
        assertEquals(3_600_000L, canaryForecast.points[0].epochMillis - madridForecast.points[0].epochMillis)
        assertEquals(
            ForecastParsers.parseIso8601UtcMillis("2026-06-15T10:00:00Z"),
            madridForecast.points[0].epochMillis,
        )
        assertEquals(
            ForecastParsers.parseIso8601UtcMillis("2026-06-15T11:00:00Z"),
            canaryForecast.points[0].epochMillis,
        )
    }

    @Test
    fun `AemetClient caches municipality lookup on disk and ForecastClient skips AEMET outside Spain or without key`() = runTest {
        val requests = CopyOnWriteArrayList<String>()
        val datosUrl = "https://opendata.aemet.es/opendata/sh/abc123"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                requests.add(url)
                val body = when {
                    url.startsWith(AemetEndpoints.GEOLOCATION_URL) ->
                        "<a href='/es/eltiempo/prediccion/municipios/madrid-id28079'>Madrid</a>"
                    url.endsWith("/horaria/28079") -> {
                        assertEquals("secret-aemet-key", chain.request().header("api_key"))
                        """{"estado":200,"datos":"$datosUrl"}"""
                    }
                    url == datosUrl ->
                        """[{"prediccion":{"dia":[{"fecha":"2026-06-15T00:00:00","temperatura":[{"value":"25","periodo":"12"}],"estadoCielo":[{"value":"11","periodo":"12"}]}]}}]"""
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

        val store = AppStore(File(tempDir, "aemet_store"))
        val aemetClient = AemetClient(httpClient = mockHttp, appStore = store)
        val forecastClient = ForecastClient(httpClient = mockHttp, aemetClient = aemetClient)

        val madrid = City(
            id = "om:madrid",
            name = "Madrid",
            country = "Spain",
            countryCode = "ES",
            latitude = 40.4168,
            longitude = -3.7038,
            timeZoneId = "Europe/Madrid",
        )
        val london = City(
            id = "om:london",
            name = "London",
            country = "United Kingdom",
            countryCode = "GB",
            latitude = 51.5074,
            longitude = -0.1278,
            timeZoneId = "Europe/London",
        )

        // 1. Outside Spain: zero AEMET calls, cleanly omitted
        val londonMap = forecastClient.fetchForecasts(
            city = london,
            models = setOf(WeatherModel.AEMET),
            aemetApiKey = "secret-aemet-key",
        )
        assertTrue(londonMap.isEmpty())
        assertTrue(requests.isEmpty())

        // 2. Inside Spain with blank key: zero AEMET calls, cleanly omitted
        val noKeyMap = forecastClient.fetchForecasts(
            city = madrid,
            models = setOf(WeatherModel.AEMET),
            aemetApiKey = "",
        )
        assertTrue(noKeyMap.isEmpty())
        assertTrue(requests.isEmpty())

        // 3. Inside Spain with key: geolocation + metadata + datos
        val now = 1_781_517_600_000L
        val firstMap = forecastClient.fetchForecasts(
            city = madrid,
            models = setOf(WeatherModel.AEMET),
            nowMillis = now,
            aemetApiKey = "secret-aemet-key",
        )
        val aemet = firstMap[WeatherModel.AEMET]
        assertNotNull(aemet)
        assertNull(aemet!!.error)
        assertEquals(1, aemet.points.size)
        assertEquals(25.0, aemet.points[0].temperatureC)
        assertEquals(1, requests.count { it.startsWith(AemetEndpoints.GEOLOCATION_URL) })

        // 4. Second call reuses 30-day cached municipality ID without hitting geolocation again
        requests.clear()
        val secondMap = forecastClient.fetchForecasts(
            city = madrid,
            models = setOf(WeatherModel.AEMET),
            nowMillis = now + 3_600_000L,
            aemetApiKey = "secret-aemet-key",
        )
        assertFalse(secondMap[WeatherModel.AEMET]?.points.isNullOrEmpty())
        assertEquals(0, requests.count { it.startsWith(AemetEndpoints.GEOLOCATION_URL) })
    }

    @Test
    fun `DST spring-forward and fall-back transitions produce strictly monotonic UTC timestamps in Madrid and Canary`() {
        val madridTz = TimeZone.getTimeZone("Europe/Madrid")
        val canaryTz = TimeZone.getTimeZone("Atlantic/Canary")

        // 1. Spring-forward 2026-03-29:
        // Madrid jumps 01:59 CET (+1) -> 03:00 CEST (+2); bogus gap "02" must be skipped, never clobbering "03"!
        val springMadridJson = """
            [{
              "prediccion": {
                "dia": [{
                  "fecha": "2026-03-29T00:00:00",
                  "temperatura": [
                    {"value": "10", "periodo": "00"},
                    {"value": "9", "periodo": "01"},
                    {"value": "99", "periodo": "02"},
                    {"value": "8", "periodo": "03"},
                    {"value": "7", "periodo": "04"}
                  ],
                  "probPrecipitacion": [
                    {"value": "40", "periodo": "0107"}
                  ]
                }]
              }
            }]
        """.trimIndent()
        val springMadrid = AemetParsers.parseHourlyForecast(springMadridJson, madridTz, fetchedAtMillis = 1000L)
        assertNull(springMadrid.error)
        assertEquals(4, springMadrid.points.size) // 00, 01, 03, 04 (bogus gap 02 dropped!)
        assertEquals(listOf(10.0, 9.0, 8.0, 7.0), springMadrid.points.map { it.temperatureC })
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-03-28T23:00:00Z"), springMadrid.points[0].epochMillis)
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-03-29T00:00:00Z"), springMadrid.points[1].epochMillis)
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-03-29T01:00:00Z"), springMadrid.points[2].epochMillis)
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-03-29T02:00:00Z"), springMadrid.points[3].epochMillis)
        assertEquals(40.0, springMadrid.points[1].precipitationProbabilityPct)
        assertEquals(40.0, springMadrid.points[2].precipitationProbabilityPct)

        // Canary jumps 00:59 WET (+0) -> 02:00 WEST (+1); bogus gap "01" must be skipped!
        val springCanaryJson = """
            [{
              "prediccion": {
                "dia": [{
                  "fecha": "2026-03-29T00:00:00",
                  "temperatura": [
                    {"value": "19", "periodo": "00"},
                    {"value": "99", "periodo": "01"},
                    {"value": "18", "periodo": "02"},
                    {"value": "17", "periodo": "03"}
                  ]
                }]
              }
            }]
        """.trimIndent()
        val springCanary = AemetParsers.parseHourlyForecast(springCanaryJson, canaryTz, fetchedAtMillis = 1000L)
        assertNull(springCanary.error)
        assertEquals(3, springCanary.points.size)
        assertEquals(listOf(19.0, 18.0, 17.0), springCanary.points.map { it.temperatureC })
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-03-29T00:00:00Z"), springCanary.points[0].epochMillis)
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-03-29T01:00:00Z"), springCanary.points[1].epochMillis)
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-03-29T02:00:00Z"), springCanary.points[2].epochMillis)

        // 2. Fall-back 2026-10-25:
        // Madrid repeats 02:00 (first 00:00Z CEST +2, second 01:00Z CET +1) with paired wind + gust entries
        val fallMadridJson = """
            [{
              "prediccion": {
                "dia": [{
                  "fecha": "2026-10-25T00:00:00",
                  "temperatura": [
                    {"value": "14", "periodo": "01"},
                    {"value": "13", "periodo": "02"},
                    {"value": "12", "periodo": "02"},
                    {"value": "11", "periodo": "03"}
                  ],
                  "probPrecipitacion": [
                    {"value": "55", "periodo": "0107"}
                  ],
                  "vientoAndRachaMax": [
                    {"direccion": ["N"], "velocidad": ["18"], "periodo": "02"},
                    {"value": "36", "periodo": "02"},
                    {"direccion": ["S"], "velocidad": ["9"], "periodo": "02"},
                    {"value": "27", "periodo": "02"}
                  ]
                }]
              }
            }]
        """.trimIndent()
        val fallMadrid = AemetParsers.parseHourlyForecast(fallMadridJson, madridTz, fetchedAtMillis = 1000L)
        assertNull(fallMadrid.error)
        assertEquals(4, fallMadrid.points.size)
        assertEquals(listOf(14.0, 13.0, 12.0, 11.0), fallMadrid.points.map { it.temperatureC })
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-10-24T23:00:00Z"), fallMadrid.points[0].epochMillis)
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-10-25T00:00:00Z"), fallMadrid.points[1].epochMillis)
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-10-25T01:00:00Z"), fallMadrid.points[2].epochMillis)
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-10-25T02:00:00Z"), fallMadrid.points[3].epochMillis)
        // First 02:00 (CEST) got N 18 km/h (5 m/s) + gust 36 km/h (10 m/s)
        assertEquals(0.0, fallMadrid.points[1].windDirectionDeg)
        assertEquals(5.0, fallMadrid.points[1].windSpeedMs!!, 1e-6)
        assertEquals(10.0, fallMadrid.points[1].windGustsMs!!, 1e-6)
        assertEquals(55.0, fallMadrid.points[1].precipitationProbabilityPct)
        // Second 02:00 (CET) got S 9 km/h (2.5 m/s) + gust 27 km/h (7.5 m/s)
        assertEquals(180.0, fallMadrid.points[2].windDirectionDeg)
        assertEquals(2.5, fallMadrid.points[2].windSpeedMs!!, 1e-6)
        assertEquals(7.5, fallMadrid.points[2].windGustsMs!!, 1e-6)
        assertEquals(55.0, fallMadrid.points[2].precipitationProbabilityPct)

        // Canary repeats 01:00 (first 00:00Z WEST +1, second 01:00Z WET +0)
        val fallCanaryJson = """
            [{
              "prediccion": {
                "dia": [{
                  "fecha": "2026-10-25T00:00:00",
                  "temperatura": [
                    {"value": "22", "periodo": "00"},
                    {"value": "21", "periodo": "01"},
                    {"value": "20", "periodo": "01"},
                    {"value": "19", "periodo": "02"}
                  ]
                }]
              }
            }]
        """.trimIndent()
        val fallCanary = AemetParsers.parseHourlyForecast(fallCanaryJson, canaryTz, fetchedAtMillis = 1000L)
        assertNull(fallCanary.error)
        assertEquals(4, fallCanary.points.size)
        assertEquals(listOf(22.0, 21.0, 20.0, 19.0), fallCanary.points.map { it.temperatureC })
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-10-24T23:00:00Z"), fallCanary.points[0].epochMillis)
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-10-25T00:00:00Z"), fallCanary.points[1].epochMillis)
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-10-25T01:00:00Z"), fallCanary.points[2].epochMillis)
        assertEquals(ForecastParsers.parseIso8601UtcMillis("2026-10-25T02:00:00Z"), fallCanary.points[3].epochMillis)
    }

    @Test
    fun `AemetClient handles HTTP 429 Retry-After cooldown, 401 invalid key, maestro 401 envelope, and negative-lookup throttling`() = runTest {
        val requests = CopyOnWriteArrayList<String>()
        var mode = "429"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                requests.add(url)
                when (mode) {
                    "429" -> {
                        if (url.startsWith(AemetEndpoints.GEOLOCATION_URL)) {
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("<a href='/es/eltiempo/prediccion/municipios/madrid-id28079'>Madrid</a>".toResponseBody("text/html".toMediaType()))
                                .build()
                        } else {
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(429)
                                .message("Too Many Requests")
                                .header("Retry-After", "120")
                                .body("{}".toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                    }
                    "401_maestro" -> {
                        if (url.startsWith(AemetEndpoints.GEOLOCATION_URL)) {
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("<html>no id</html>".toResponseBody("text/html".toMediaType()))
                                .build()
                        } else {
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("""{"estado":401,"descripcion":"API key invalida"}""".toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                    }
                    "negative" -> {
                        if (url.startsWith(AemetEndpoints.GEOLOCATION_URL)) {
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("<html>no id</html>".toResponseBody("text/html".toMediaType()))
                                .build()
                        } else {
                            // Maestro only has Barcelona (far > 50 km from Vigo)
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("""[{"id":"id08019","latitud_dec":"41.3874","longitud_dec":"2.1686"}]""".toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                    }
                    else -> throw java.net.SocketTimeoutException("read timed out")
                }
            }
            .build()

        val store = AppStore(File(tempDir, "resilience_store"))
        val client = AemetClient(httpClient = mockHttp, appStore = store)
        val madrid = City("es:mad", "Madrid", country = "Spain", countryCode = "ES", latitude = 40.4168, longitude = -3.7038)
        val vigo = City("es:vgo", "Vigo", country = "Spain", countryCode = "ES", latitude = 42.2406, longitude = -8.7207)
        val andorra = City("ad:and", "Andorra la Vella", country = "Andorra", countryCode = "", latitude = 42.5063, longitude = 1.5218)

        // Direct call outside Spain makes ZERO HTTP requests and ZERO cache writes
        val outside = client.fetchHourlyForecast(andorra, apiKey = "k", nowMillis = 1_000_000L)
        assertTrue(outside.points.isEmpty())
        assertTrue(requests.isEmpty())
        assertFalse(store.aemetMunicipalityFileRef().exists())

        // 1. HTTP 429 with Retry-After: 120s puts client in cooldown
        val t0 = 10_000_000L
        val r429 = client.fetchHourlyForecast(madrid, apiKey = "valid-key", nowMillis = t0)
        assertEquals("AEMET rate limited", r429.error)
        val reqCountAfter429 = requests.size

        // Within 120s cooldown: ZERO new HTTP requests!
        val rCooldown = client.fetchHourlyForecast(madrid, apiKey = "valid-key", nowMillis = t0 + 60_000L)
        assertEquals("AEMET rate limited", rCooldown.error)
        assertEquals(reqCountAfter429, requests.size)

        // 2. After cooldown expires: maestro 401 envelope propagates "Invalid AEMET API key" (not "outside municipalities"!)
        mode = "401_maestro"
        requests.clear()
        val r401 = client.fetchHourlyForecast(vigo, apiKey = "bad-key", nowMillis = t0 + 130_000L)
        assertEquals("Invalid AEMET API key", r401.error)

        // 3. Negative municipality lookup (> 50 km away) throttles repeat calls for 30 min
        mode = "negative"
        requests.clear()
        val rNeg1 = client.fetchHourlyForecast(vigo, apiKey = "valid-key", nowMillis = t0 + 200_000L)
        assertEquals("Location outside AEMET municipalities", rNeg1.error)
        val negReqCount = requests.size
        assertTrue(negReqCount >= 1)

        val rNeg2 = client.fetchHourlyForecast(vigo, apiKey = "valid-key", nowMillis = t0 + 260_000L)
        assertEquals("Location outside AEMET municipalities", rNeg2.error)
        assertEquals(negReqCount, requests.size) // Throttled: zero extra HTTP calls!

        // 4. SocketTimeoutException maps to clean timeout message without leaking URL/key
        mode = "timeout"
        val rTimeout = client.fetchHourlyForecast(madrid, apiKey = "secret-key-xyz", nowMillis = t0 + 300_000L)
        assertEquals("AEMET request timed out", rTimeout.error)
        assertFalse(rTimeout.error!!.contains("secret-key-xyz"))
    }

    @Test
    fun `AemetParsers handles partial JSON, numeric values, comma decimals, snow fallback, calm wind, BOM, and Retry-After dates`() {
        val partialJson = "\uFEFF" + """
            [{
              "prediccion": {
                "dia": [{
                  "fecha": "2026-01-15T00:00:00",
                  "estadoCielo": [{"value": "84n", "periodo": "06"}],
                  "temperatura": [{"value": -1.5, "periodo": "06"}],
                  "precipitacion": [{"value": "0", "periodo": "06"}],
                  "nieve": [{"value": "2,5", "periodo": "06"}],
                  "vientoAndRachaMax": [
                    {"direccion": ["C"], "velocidad": [0], "periodo": "06"},
                    {"value": "18,0", "periodo": "06"}
                  ]
                }]
              }
            }]
        """.trimIndent()
        val decoded = AemetParsers.decodeResponseBytes(partialJson.toByteArray(Charsets.UTF_8), Charsets.UTF_8)
        val forecast = AemetParsers.parseHourlyForecast(decoded, TimeZone.getTimeZone("Europe/Madrid"), fetchedAtMillis = 500L)
        assertNull(forecast.error)
        assertEquals(1, forecast.points.size)
        val pt = forecast.points[0]
        assertEquals(-1.5, pt.temperatureC)
        assertEquals(2.5, pt.precipitationMm) // nieve 2,5 preserved when precipitacion is 0
        assertEquals(0.0, pt.windSpeedMs!!, 1e-6)
        assertEquals(5.0, pt.windGustsMs!!, 1e-6)
        assertNull(pt.windDirectionDeg) // "C" (Calma) -> null
        assertEquals(60.0, pt.cloudCoverPct) // "84n" -> 8* fallback (60.0, 45)
        assertEquals(45, pt.weatherCode)

        // Retry-After delta-seconds and HTTP-date
        assertEquals(45_000L, AemetParsers.parseRetryAfterMillis("45", nowMillis = 1_000L))
        assertNull(AemetParsers.parseRetryAfterMillis("0", nowMillis = 1_000L))
        val targetMillis = ForecastParsers.parseIso8601UtcMillis("2026-06-15T12:01:00Z")!!
        val nowMillis = ForecastParsers.parseIso8601UtcMillis("2026-06-15T12:00:00Z")!!
        assertEquals(60_000L, AemetParsers.parseRetryAfterMillis("Mon, 15 Jun 2026 12:01:00 GMT", nowMillis))
        assertEquals(targetMillis - nowMillis, 60_000L)

        // Border/coastal coordinate cache keys have 4-decimal (~11m) resolution so nearby border towns never collide
        val elvasKey = AemetEndpoints.municipalityCacheKey(38.8810, -7.1630)
        val badajozKey = AemetEndpoints.municipalityCacheKey(38.8794, -6.9707)
        assertEquals("38.8810,-7.1630", elvasKey)
        assertEquals("38.8794,-6.9707", badajozKey)
    }

    @Test
    fun `AemetParsers handles BOM directly, string estado, null sub-blocks, scalar wind fields, negative rejection, and datos error envelopes`() = runTest {
        val bom = "\uFEFF"

        // 1. Direct BOM + string-encoded estado in envelope
        val env = AemetParsers.parseEnvelope(bom + """{"estado": "200", "datos": "https://opendata.aemet.es/opendata/sh/ok"}""")
        assertNotNull(env)
        assertEquals(200, env!!.estado)
        assertEquals("https://opendata.aemet.es/opendata/sh/ok", env.datos)

        // 2. Direct BOM + null entry in maestro municipios
        val maestro = AemetParsers.parseMaestroMunicipios(
            bom + """[null, {"id": "id28079", "latitud_dec": "40.4168", "longitud_dec": "-3.7038"}]""",
        )
        assertEquals(1, maestro.size)
        assertEquals("28079", maestro[0].id)

        // 3. Direct BOM + null items in dia/series + [null] / scalar direccion & velocidad + negative precip/humidity/prob rejected as null
        val malformedHourly = bom + """
            [
              null,
              {
                "prediccion": {
                  "dia": [
                    null,
                    {
                      "fecha": "2026-06-15T00:00:00",
                      "estadoCielo": [null, {"value": "11", "periodo": "12"}],
                      "temperatura": [null, {"value": "22.5", "periodo": "12"}],
                      "precipitacion": [{"value": "-3.5", "periodo": "12"}],
                      "probPrecipitacion": [{"value": "-20", "periodo": "0713"}],
                      "humedadRelativa": [{"value": "-15", "periodo": "12"}],
                      "vientoAndRachaMax": [
                        null,
                        {"direccion": [null, "NO"], "velocidad": [null, "18"], "periodo": "12"},
                        {"direccion": "E", "velocidad": "9", "periodo": "13"},
                        {"value": "36", "periodo": "12"}
                      ]
                    }
                  ]
                }
              }
            ]
        """.trimIndent()
        val parsed = AemetParsers.parseHourlyForecast(malformedHourly, TimeZone.getTimeZone("Europe/Madrid"), fetchedAtMillis = 100L)
        assertNull(parsed.error, "Malformed AEMET nulls/scalars must not fail forecast: ${parsed.error}")
        assertEquals(2, parsed.points.size)
        val p12 = parsed.points[0]
        assertEquals(22.5, p12.temperatureC)
        assertNull(p12.precipitationMm, "Negative precipitation must be rejected as null")
        assertNull(p12.precipitationProbabilityPct, "Negative precip probability must be rejected as null")
        assertNull(p12.humidityPct, "Negative humidity must be rejected as null")
        assertEquals(315.0, p12.windDirectionDeg) // [null, "NO"] -> NO (315°)
        assertEquals(5.0, p12.windSpeedMs!!, 1e-6) // [null, "18"] -> 5.0 m/s
        assertEquals(10.0, p12.windGustsMs!!, 1e-6) // 36 km/h -> 10.0 m/s
        val p13 = parsed.points[1]
        assertEquals(90.0, p13.windDirectionDeg) // scalar "E" -> 90°
        assertEquals(2.5, p13.windSpeedMs!!, 1e-6) // scalar "9" -> 2.5 m/s

        // 4. Direct parsePrecipitationMm rejects clearly negative values as null
        assertNull(AemetParsers.parsePrecipitationMm("-3.5"))
        assertEquals(0.0, AemetParsers.parsePrecipitationMm("Ip"))

        // 5. Step-2 datos URL returning an AEMET JSON error envelope {"estado": 429} triggers rate-limit cooldown
        val requests = CopyOnWriteArrayList<String>()
        val datosUrl = "https://opendata.aemet.es/opendata/sh/rate_limited"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                requests.add(url)
                val body = when {
                    url.startsWith(AemetEndpoints.GEOLOCATION_URL) ->
                        "<a href='/es/eltiempo/prediccion/municipios/madrid-id28079'>Madrid</a>"
                    url.endsWith("/horaria/28079") ->
                        """{"estado":200,"datos":"$datosUrl"}"""
                    url == datosUrl ->
                        """{"estado":429,"descripcion":"Limite de peticiones excedido"}"""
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
        val client = AemetClient(httpClient = mockHttp, appStore = AppStore(File(tempDir, "datos_env_store")))
        val madrid = City("es:mad", "Madrid", country = "Spain", countryCode = "ES", latitude = 40.4168, longitude = -3.7038)
        val t0 = 20_000_000L
        val first = client.fetchHourlyForecast(madrid, apiKey = "valid-key", nowMillis = t0)
        assertEquals("AEMET rate limited", first.error)
        val countAfter429 = requests.size
        // Subsequent call within cooldown makes zero HTTP requests
        val second = client.fetchHourlyForecast(madrid, apiKey = "valid-key", nowMillis = t0 + 10_000L)
        assertEquals("AEMET rate limited", second.error)
        assertEquals(countAfter429, requests.size)
    }

    @Test
    fun `only a refusal of a request with the key blames the key`() = runTest {
        val madrid = City("es:mad", "Madrid", country = "Spain", countryCode = "ES", latitude = 40.4168, longitude = -3.7038)
        val datos = "https://opendata.aemet.es/opendata/sh/abc"
        suspend fun errorWhen(answer: (url: String, hasKey: Boolean) -> Pair<Int, String>): String? {
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val url = chain.request().url.toString()
                val (code, body) = if (url.startsWith(AemetEndpoints.GEOLOCATION_URL)) {
                    200 to "<html>no id</html>"
                } else if (url == AemetEndpoints.MAESTRO_MUNICIPIOS_URL) {
                    200 to """[{"id":"id28079","latitud_dec":"40.4165","longitud_dec":"-3.7026"}]"""
                } else {
                    answer(url, chain.request().header("api_key") != null)
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("-")
                    .body(body.toResponseBody("application/json".toMediaType())).build()
            }.build()
            return AemetClient(httpClient = http).fetchHourlyForecast(madrid, apiKey = "k", nowMillis = 1_000_000L).error
        }
        val envelope = """{"estado":200,"datos":"$datos"}"""
        assertEquals(AemetClient.INVALID_KEY_ERROR, errorWhen { _, _ -> 403 to "" })
        assertEquals("AEMET server error (403)", errorWhen { _, hasKey -> if (hasKey) 200 to envelope else 403 to "" })
        assertEquals(
            "AEMET server error (401)",
            errorWhen { _, hasKey -> 200 to if (hasKey) envelope else """{"estado":401,"descripcion":"no"}""" },
        )
    }

    @Test
    fun `backward clock jump clears poisoned AEMET rate limit cooldown`() = runTest {
        val madrid = City("es:mad", "Madrid", country = "Spain", countryCode = "ES", latitude = 40.4168, longitude = -3.7038)
        var metaHits = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            val (code, body) = when {
                url.startsWith(AemetEndpoints.GEOLOCATION_URL) ->
                    200 to """<a href="municipios/madrid-id28079">Madrid</a>"""
                else -> {
                    metaHits += 1
                    429 to ""
                }
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("-")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val client = AemetClient(httpClient = http)
        val futureClock = 2_000_000_000_000L
        val realClock = futureClock - 2L * 3_600_000L // set back 2 hours

        val first = client.fetchHourlyForecast(madrid, apiKey = "k", nowMillis = futureClock)
        assertEquals("AEMET rate limited", first.error)
        assertEquals(1, metaHits)

        // Still within cooldown at futureClock + 10s -> no network hit
        val during = client.fetchHourlyForecast(madrid, apiKey = "k", nowMillis = futureClock + 10_000L)
        assertEquals("AEMET rate limited", during.error)
        assertEquals(1, metaHits)

        // Clock rolled back 2h -> cooldown > MAX_RATE_LIMIT_COOLDOWN_MILLIS must clear and hit network again
        val afterRollback = client.fetchHourlyForecast(madrid, apiKey = "k", nowMillis = realClock)
        assertEquals("AEMET rate limited", afterRollback.error)
        assertEquals(2, metaHits)
    }

    @Test
    fun `AemetParsers fall-back DST vientoAndRachaMax aligns second 02h gust to CET when first 02h omits gust`() {
        // 2026-10-25 is Spain's autumn DST fall-back day: 02:00 occurs twice (CEST UTC+2, then CET UTC+1)
        val dstJson = """
            [{
              "prediccion": {
                "dia": [{
                  "fecha": "2026-10-25T00:00:00",
                  "vientoAndRachaMax": [
                    {"direccion": ["N"], "velocidad": ["18"], "periodo": "02"},
                    {"direccion": ["NO"], "velocidad": ["36"], "value": "72", "periodo": "02"}
                  ]
                }]
              }
            }]
        """.trimIndent()
        val tz = TimeZone.getTimeZone("Europe/Madrid")
        val forecast = AemetParsers.parseHourlyForecast(dstJson, tz, fetchedAtMillis = 1_000L)
        assertNull(forecast.error)
        assertEquals(2, forecast.points.size)
        val first02 = forecast.points[0] // 00:00 UTC (02:00 CEST)
        val second02 = forecast.points[1] // 01:00 UTC (02:00 CET)
        assertEquals(3_600_000L, second02.epochMillis - first02.epochMillis)
        assertNull(first02.windGustsMs, "First 02:00 (CEST) omitted gust and must remain null")
        assertEquals(20.0, second02.windGustsMs!!, 1e-6) // 72 km/h == 20 m/s on second 02:00 (CET)
    }
}
