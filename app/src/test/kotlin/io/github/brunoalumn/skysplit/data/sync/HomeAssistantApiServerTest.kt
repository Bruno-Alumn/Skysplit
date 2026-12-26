package io.github.brunoalumn.skysplit.data.sync

import io.github.brunoalumn.skysplit.core.engine.AccuracyBucket
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.model.AirQualityForecast
import io.github.brunoalumn.skysplit.core.model.AirQualityPoint
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisoryKind
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.Socket

class HomeAssistantApiServerTest {
    private val nowMillis = 1_797_940_800_000L // 2026-12-22T12:00:00Z
    private val hourMs = ForecastAligner.HOUR_MILLIS
    private val json = Json { ignoreUnknownKeys = true }

    private fun sampleSnapshot(): HomeAssistantDataSnapshot {
        val madrid = City(
            id = "city-madrid",
            name = "Madrid",
            region = "Community of Madrid",
            country = "Spain",
            countryCode = "ES",
            latitude = 40.4168,
            longitude = -3.7038,
            timeZoneId = "Europe/Madrid",
        )
        val lisbon = City(
            id = "city-lisbon",
            name = "Lisbon",
            country = "Portugal",
            countryCode = "PT",
            latitude = 38.7223,
            longitude = -9.1393,
            timeZoneId = "Europe/Lisbon",
        )

        val ecmwf = ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = nowMillis,
            points = (0..167).map { h ->
                ForecastPoint(
                    epochMillis = nowMillis + h * hourMs,
                    temperatureC = 14.0 + (h % 6) * 0.5,
                    apparentTemperatureC = 13.0,
                    windSpeedMs = 4.2,
                    windGustsMs = 7.5,
                    windDirectionDeg = 210.0,
                    precipitationMm = if (h == 2) 1.4 else 0.0,
                    precipitationProbabilityPct = if (h == 2) 70.0 else 10.0,
                    cloudCoverPct = 40.0,
                    humidityPct = 62.0,
                    pressureHpa = 1018.0 - (h.coerceAtMost(3) * 0.4),
                    uvIndex = if (h in 0..4) 3.5 else 0.0,
                    weatherCode = if (h == 2) 61 else 2,
                )
            },
        )
        val gfs = ModelForecast(
            model = WeatherModel.GFS,
            fetchedAtMillis = nowMillis,
            points = (0..167).map { h ->
                ForecastPoint(
                    epochMillis = nowMillis + h * hourMs,
                    temperatureC = 16.0 + (h % 6) * 0.5,
                    apparentTemperatureC = 15.0,
                    windSpeedMs = 5.0,
                    windGustsMs = 8.0,
                    windDirectionDeg = 220.0,
                    precipitationMm = if (h == 2) 0.8 else 0.0,
                    precipitationProbabilityPct = if (h == 2) 60.0 else 15.0,
                    cloudCoverPct = 50.0,
                    humidityPct = 58.0,
                    pressureHpa = 1017.0 - (h.coerceAtMost(3) * 0.4),
                    uvIndex = if (h in 0..4) 4.0 else 0.0,
                    weatherCode = if (h == 2) 61 else 2,
                )
            },
        )

        val day = AccuracyEngine.utcDay(nowMillis)
        val madridHistory = AccuracyHistoryFile(
            cityId = madrid.id,
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = day,
                    leadHours = 6,
                    sampleCount = 14,
                    temperatureCount = 14,
                    temperatureErrorSum = 4.2,
                    windCount = 14,
                    windErrorSum = 5.6,
                    rainCount = 14,
                    rainHits = 13,
                    verifiedHoursMask = 0x3FFF,
                ),
                AccuracyBucket(
                    modelWireId = WeatherModel.GFS.wireId,
                    utcDay = day,
                    leadHours = 6,
                    sampleCount = 14,
                    temperatureCount = 14,
                    temperatureErrorSum = 22.4,
                    windCount = 14,
                    windErrorSum = 19.6,
                    rainCount = 14,
                    rainHits = 9,
                    verifiedHoursMask = 0x3FFF,
                ),
            ),
        )
        val madridSummary = AccuracyEngine.summarize(madridHistory, cityName = madrid.name, nowMillis = nowMillis)
        val weights = AccuracyEngine.modelWeights(madridSummary)
        val comparison = ConsensusEngine.compute(
            city = madrid,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to ecmwf,
                WeatherModel.GFS to gfs,
            ),
            nowMillis = nowMillis,
            modelWeights = weights,
        )
        val aq = AirQualityForecast(
            cityId = madrid.id,
            fetchedAtMillis = nowMillis,
            points = listOf(
                AirQualityPoint(
                    epochMillis = nowMillis,
                    europeanAqi = 24,
                    usAqi = 36,
                    pm25 = 6.2,
                    pm10 = 12.4,
                    ozone = 58.0,
                ),
            ),
        )
        val advisory = WeatherAdvisory(
            id = "aemet-wind-1",
            kind = WeatherAdvisoryKind.WIND_GUSTS,
            severity = WeatherAdvisorySeverity.SEVERE,
            title = "Wind gust watch",
            summary = "Strong gusts expected across the sierra",
            source = "AEMET",
            onsetMillis = nowMillis,
            expiresMillis = nowMillis + 6 * hourMs,
            isOfficial = true,
        )

        return HomeAssistantDataSnapshot(
            appVersion = "2.1.0",
            deviceName = "Pixel 9 Pro",
            peerCount = 2,
            accuracyMeshActive = true,
            settings = AppSettings(weightConsensusByAccuracy = true),
            activeCityId = madrid.id,
            cities = listOf(
                HomeAssistantCityData(
                    city = madrid,
                    comparison = comparison,
                    airQuality = aq,
                    officialWarnings = listOf(advisory),
                    accuracyHistory = madridHistory,
                    accuracySummary = madridSummary,
                ),
                HomeAssistantCityData(
                    city = lisbon,
                    comparison = null,
                    accuracyHistory = AccuracyHistoryFile(cityId = lisbon.id),
                ),
            ),
            nowMillis = nowMillis,
        )
    }

    private data class RawHttpReply(
        val statusCode: Int,
        val headers: Map<String, String>,
        val body: String,
    )

    private fun sendRawHttp(port: Int, rawRequest: String): RawHttpReply {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().write(rawRequest.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val statusLine = reader.readLine().orEmpty()
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
            }
            val body = reader.readText()
            return RawHttpReply(statusCode = code, headers = headers, body = body)
        }
    }

    @Test
    fun `IP allowlist permits loopback, Tailscale, and private LAN while rejecting public IPs`() {
        val allowed = listOf(
            "127.0.0.1",
            "127.12.34.56",
            "::1",
            "100.64.0.1",
            "100.100.55.44",
            "100.127.255.254",
            "fd7a:115c:a1e0::1",
            "10.0.0.1",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.1.50",
            "::ffff:100.80.1.2",
            "::ffff:192.168.0.10",
            "fc00::1234",
            "fe80::1",
        )
        for (ip in allowed) {
            assertTrue(HomeAssistantIpPolicy.isAllowedAddress(ip), "Expected $ip to be allowed")
            assertTrue(
                HomeAssistantIpPolicy.isAllowedInetAddress(InetAddress.getByName(ip)),
                "Expected InetAddress($ip) to be allowed",
            )
        }

        val rejected = listOf(
            "8.8.8.8",
            "1.1.1.1",
            "100.63.255.255",
            "100.128.0.0",
            "172.15.255.255",
            "172.32.0.1",
            "192.167.1.1",
            "192.169.1.1",
            "0.0.0.0",
            "224.0.0.1",
            "::ffff:8.8.8.8",
            "2001:4860:4860::8888",
        )
        for (ip in rejected) {
            assertFalse(HomeAssistantIpPolicy.isAllowedAddress(ip), "Expected $ip to be rejected")
            assertFalse(
                HomeAssistantIpPolicy.isAllowedInetAddress(InetAddress.getByName(ip)),
                "Expected InetAddress($ip) to be rejected",
            )
        }
    }

    @Test
    fun `server serves health, cities, weather, and accuracy endpoints with locked schema and zero secrets`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val snapshot = sampleSnapshot()
        val server = HomeAssistantApiServer(
            port = 0,
            scope = scope,
            snapshotProvider = { snapshot },
        )
        try {
            val port = server.start().getOrThrow()
            assertTrue(port > 0)

            // 1. /api/v1/health
            val healthReply = sendRawHttp(port, "GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(200, healthReply.statusCode)
            val healthObj = json.parseToJsonElement(healthReply.body).jsonObject
            assertEquals(1, healthObj["schemaVersion"]?.jsonPrimitive?.intOrNull)
            assertEquals("ok", healthObj["status"]?.jsonPrimitive?.content)
            assertEquals("skysplit", healthObj["service"]?.jsonPrimitive?.content)
            assertEquals("android", healthObj["platform"]?.jsonPrimitive?.content)
            assertEquals("Pixel 9 Pro", healthObj["deviceName"]?.jsonPrimitive?.content)
            assertEquals(2, healthObj["peerCount"]?.jsonPrimitive?.intOrNull)
            assertEquals(true, healthObj["accuracyMeshActive"]?.jsonPrimitive?.booleanOrNull)
            assertEquals("Madrid", healthObj["activeCity"]?.jsonPrimitive?.content)
            assertEquals("2026-12-22T12:00:00Z", healthObj["timestamp"]?.jsonPrimitive?.content)

            // 2. /api/v1/cities
            val citiesReply = sendRawHttp(port, "GET /api/v1/cities HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(200, citiesReply.statusCode)
            val citiesObj = json.parseToJsonElement(citiesReply.body).jsonObject
            assertEquals("city-madrid", citiesObj["activeCityId"]?.jsonPrimitive?.content)
            assertEquals(2, citiesObj["cities"]?.jsonArray?.size)

            // 3. /api/v1/weather (default active city + by name + by coordKey + unknown 404)
            val weatherReply = sendRawHttp(port, "GET /api/v1/weather HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(200, weatherReply.statusCode)
            val weatherObj = json.parseToJsonElement(weatherReply.body).jsonObject
            assertEquals(1, weatherObj["schemaVersion"]?.jsonPrimitive?.intOrNull)
            assertEquals("android", weatherObj["sourcePlatform"]?.jsonPrimitive?.content)
            assertEquals(true, weatherObj["accuracyWeighted"]?.jsonPrimitive?.booleanOrNull)

            val current = weatherObj["current"]!!.jsonObject
            assertNotNull(current["temperatureC"]?.jsonPrimitive?.doubleOrNull)
            assertEquals("partlycloudy", current["condition"]?.jsonPrimitive?.content)
            assertEquals(2, current["activeModelCount"]?.jsonPrimitive?.intOrNull)
            val currentModels = current["models"]!!.jsonArray
            assertEquals("ecmwf_ifs", currentModels[0].jsonObject["id"]?.jsonPrimitive?.content)
            assertNotNull(currentModels[0].jsonObject["weight"]?.jsonPrimitive?.doubleOrNull)

            val rain = weatherObj["rainApproaching"]!!.jsonObject
            assertEquals(true, rain["approaching"]?.jsonPrimitive?.booleanOrNull)
            assertEquals(120, rain["minutesUntilRain"]?.jsonPrimitive?.intOrNull)

            val aq = weatherObj["airQuality"]!!.jsonObject
            assertEquals(24, aq["eaqi"]?.jsonPrimitive?.intOrNull)
            assertEquals(36, aq["usAqi"]?.jsonPrimitive?.intOrNull)
            assertEquals("Fair", aq["category"]?.jsonPrimitive?.content)

            val solar = weatherObj["solar"]!!.jsonObject
            assertNotNull(solar["sunrise"]?.jsonPrimitive?.content)
            assertNotNull(solar["sunset"]?.jsonPrimitive?.content)

            assertEquals(1, weatherObj["advisories"]!!.jsonArray.size)
            assertEquals("severe", weatherObj["advisories"]!!.jsonArray[0].jsonObject["severity"]?.jsonPrimitive?.content)

            val inlineAcc = weatherObj["accuracy"]!!.jsonObject
            assertEquals(true, inlineAcc["meshActive"]?.jsonPrimitive?.booleanOrNull)
            assertEquals("ecmwf_ifs", inlineAcc["leaderModelId"]?.jsonPrimitive?.content)

            assertEquals(48, weatherObj["hourly"]!!.jsonArray.size)
            assertEquals(7, weatherObj["daily"]!!.jsonArray.size)

            // Query by case-insensitive city name & coordKey
            val lisbonByName = sendRawHttp(port, "GET /api/v1/weather?city=lisbon HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(200, lisbonByName.statusCode)
            assertEquals(
                "Lisbon",
                json.parseToJsonElement(lisbonByName.body).jsonObject["city"]!!.jsonObject["name"]?.jsonPrimitive?.content,
            )

            val madridByCoord = sendRawHttp(port, "GET /api/v1/weather?city=40.42,-3.70 HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(200, madridByCoord.statusCode)

            val unknownCity = sendRawHttp(port, "GET /api/v1/weather?city=Atlantis HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(404, unknownCity.statusCode)
            assertEquals(
                "city_not_found",
                json.parseToJsonElement(unknownCity.body).jsonObject["error"]?.jsonPrimitive?.content,
            )

            // 4. /api/v1/accuracy
            val accReply = sendRawHttp(port, "GET /api/v1/accuracy HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(200, accReply.statusCode)
            val accObj = json.parseToJsonElement(accReply.body).jsonObject
            assertEquals(true, accObj["meshActive"]?.jsonPrimitive?.booleanOrNull)
            assertEquals(2, accObj["cities"]!!.jsonArray.size)
            val madridAcc = accObj["cities"]!!.jsonArray[0].jsonObject
            assertEquals("40.42,-3.70", madridAcc["coordKey"]?.jsonPrimitive?.content)
            assertEquals("ecmwf_ifs", madridAcc["leaderModelId"]?.jsonPrimitive?.content)

            // 5. Security: method not allowed (405), oversized headers (431), zero secret leakage
            val postReply = sendRawHttp(port, "POST /api/v1/weather HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(405, postReply.statusCode)
            assertEquals("GET", postReply.headers["allow"])

            val hugeHeader = "X-Pad: " + "A".repeat(HomeAssistantApiServer.MAX_REQUEST_BYTES + 256)
            val tooLargeReply = sendRawHttp(port, "GET /api/v1/health HTTP/1.1\r\n$hugeHeader\r\n\r\n")
            assertEquals(431, tooLargeReply.statusCode)

            val allBodies = listOf(healthReply.body, citiesReply.body, weatherReply.body, accReply.body).joinToString("\n")
            val lower = allBodies.lowercase()
            assertFalse("passphrase" in lower, "API must never expose sync passphrase")
            assertFalse("apikey" in lower, "API must never expose API keys")
            assertFalse("aemet_key" in lower, "API must never expose AEMET keys")
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun `server rejects disallowed client IPs with 403 Forbidden`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = HomeAssistantApiServer(
            port = 0,
            scope = scope,
            snapshotProvider = { sampleSnapshot() },
            ipAllowlist = { false }, // Simulate public client IP
        )
        try {
            val port = server.start().getOrThrow()
            val reply = sendRawHttp(port, "GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(403, reply.statusCode)
            val obj = json.parseToJsonElement(reply.body) as JsonObject
            assertEquals("forbidden", obj["error"]?.jsonPrimitive?.content)
        } finally {
            server.stop()
            scope.cancel()
        }
    }
}
