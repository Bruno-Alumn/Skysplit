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
}
