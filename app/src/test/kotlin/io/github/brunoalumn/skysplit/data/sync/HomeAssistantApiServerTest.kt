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

    @Test
    fun `IP allowlist strictly enforces IPv4-mapped IPv6, CGNAT, Tailscale IPv6, zone IDs, broadcast, multicast, and leading zeros`() {
        val allowed = listOf(
            "100.64.0.0",
            "100.64.0.1",
            "100.127.255.255",
            "::ffff:100.64.0.1",
            "::ffff:6440:0001",
            "0:0:0:0:0:ffff:100.64.0.1",
            "0000:0000:0000:0000:0000:ffff:127.0.0.1",
            "::FFFF:100.64.0.1%utun0",
            "[::ffff:100.64.0.1%utun0]",
            "fd7a:115c:a1e0::",
            "fd7a:115c:a1e0::1%utun0",
            "fd7a:115c:a1e0:ffff:ffff:ffff:ffff:ffff",
            "fe80::1%utun0",
            "[fe80::1]%utun0",
            "febf:ffff::1",
        )
        for (ip in allowed) {
            assertTrue(HomeAssistantIpPolicy.isAllowedAddress(ip), "Expected $ip to be allowed")
        }

        val rejected = listOf(
            "100.63.255.255",
            "100.128.0.0",
            "0.0.0.0",
            "0.1.2.3",
            "255.255.255.255",
            "224.0.0.1",
            "239.255.255.250",
            "169.254.1.1",
            "010.0.0.1", // leading zero octal ambiguity
            "100.064.0.1",
            "0127.0.0.1",
            "::",
            "ff02::1",
            "fec0::1",
            "fbff:ffff::1",
            "fe7f:ffff::1",
            "::ffff:8.8.8.8",
            "::ffff:0808:0808",
            "0:0:0:0:0:ffff:8.8.8.8",
            "::ffff:0.0.0.0",
            "::ffff:0:0",
            "::ffff:100.63.255.255",
            "::ffff:100.128.0.0",
            "::ffff:224.0.0.1",
            "::ffff:255.255.255.255",
            "fe80::1%", // empty zone ID
            "fe80::1%utun0\r\n", // control char in zone ID
        )
        for (ip in rejected) {
            assertFalse(HomeAssistantIpPolicy.isAllowedAddress(ip), "Expected $ip to be rejected")
        }

        // Tailscale IPv6 /48 exact boundaries
        assertFalse(io.github.brunoalumn.skysplit.core.sync.TailscaleNetwork.isTailscaleIpv6("fd7a:115c:a1df:ffff:ffff:ffff:ffff:ffff"))
        assertTrue(io.github.brunoalumn.skysplit.core.sync.TailscaleNetwork.isTailscaleIpv6("fd7a:115c:a1e0::"))
        assertTrue(io.github.brunoalumn.skysplit.core.sync.TailscaleNetwork.isTailscaleIpv6("fd7a:115c:a1e0::1%utun0"))
        assertTrue(io.github.brunoalumn.skysplit.core.sync.TailscaleNetwork.isTailscaleIpv6("fd7a:115c:a1e0:ffff:ffff:ffff:ffff:ffff"))
        assertFalse(io.github.brunoalumn.skysplit.core.sync.TailscaleNetwork.isTailscaleIpv6("fd7a:115c:a1e1::"))
    }

    @Test
    fun `server enforces overall slowloris header deadline, concurrency cap, bad verbs, malformed queries, and zero secret leaks`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val snapshot = sampleSnapshot()
        val server = HomeAssistantApiServer(
            port = 0,
            scope = scope,
            snapshotProvider = { snapshot },
            headerReadDeadlineMillis = 300L,
            maxConcurrentConnections = 4,
        )
        try {
            val port = server.start().getOrThrow()

            // 1. Slowloris attack: drip 1 byte every 50 ms -> must abort well under 1.5s with 408 or closed socket
            val slowStart = System.nanoTime()
            val slowStatus = Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 2_000
                val out = sock.getOutputStream()
                val drip = "GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\nX-Slow: " + "a".repeat(200)
                try {
                    for (ch in drip) {
                        out.write(ch.code)
                        out.flush()
                        Thread.sleep(50L)
                    }
                } catch (_: Exception) {
                }
                runCatching {
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                    reader.readLine()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: 0
                }.getOrDefault(0)
            }
            val slowElapsedMs = (System.nanoTime() - slowStart) / 1_000_000L
            assertTrue(slowElapsedMs < 1_500L, "Slowloris must be cut off by overall header deadline (took ${slowElapsedMs}ms)")
            assertTrue(slowStatus == 408 || slowStatus == 0, "Expected 408 or disconnect on slowloris, got $slowStatus")

            // 2. Truncated header EOF without \r\n\r\n -> 400 Bad Request
            val eofStatus = Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 2_000
                sock.getOutputStream().write("GET /api/v1/health HTTP/1.1\r\nHost: x".toByteArray(Charsets.UTF_8))
                sock.getOutputStream().flush()
                sock.shutdownOutput()
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                reader.readLine()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: 0
            }
            assertEquals(400, eofStatus)

            // 3. Bad HTTP verbs (HEAD, PUT, DELETE, lowercase get) -> 405 Method Not Allowed with Allow: GET
            for (verb in listOf("HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "get")) {
                val reply = sendRawHttp(port, "$verb /api/v1/health HTTP/1.1\r\nHost: localhost\r\n\r\n")
                assertEquals(405, reply.statusCode, "Expected 405 for verb $verb")
                assertEquals("GET", reply.headers["allow"])
            }

            // 4. Malformed request lines, bad HTTP versions, non-root targets, fragments, Content-Length on GET -> 400
            val badRequests = listOf(
                "GET /api/v1/health\r\nHost: localhost\r\n\r\n",
                "GET /api/v1/health HTTP/9.9\r\nHost: localhost\r\n\r\n",
                "GET http://evil.example/api/v1/health HTTP/1.1\r\nHost: localhost\r\n\r\n",
                "GET /api/v1/health#frag HTTP/1.1\r\nHost: localhost\r\n\r\n",
                "GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\nContent-Length: 10\r\n\r\n",
                "GET /api/v1/../v1/health HTTP/1.1\r\nHost: localhost\r\n\r\n",
                "GET /api/v1/weather?city=%ZZ HTTP/1.1\r\nHost: localhost\r\n\r\n",
                "GET /api/v1/weather?city=Madrid%2 HTTP/1.1\r\nHost: localhost\r\n\r\n",
                "GET /api/v1/weather?city=%C0%AF HTTP/1.1\r\nHost: localhost\r\n\r\n",
                "GET /api/v1/weather?city=Madrid%00 HTTP/1.1\r\nHost: localhost\r\n\r\n",
                "GET /api/v1/weather?city=../../etc/passwd HTTP/1.1\r\nHost: localhost\r\n\r\n",
                "GET /api/v1/weather?city=..%2F..%2Fetc%2Fpasswd HTTP/1.1\r\nHost: localhost\r\n\r\n",
                "GET /api/v1/weather?city=foo\\bar HTTP/1.1\r\nHost: localhost\r\n\r\n",
            )
            for (req in badRequests) {
                val reply = sendRawHttp(port, req)
                assertEquals(400, reply.statusCode, "Expected 400 for malformed request: ${req.replace("\r\n", "\\r\\n")}")
            }

            // 5. Oversized request line (> 2048 bytes) -> 431
            val hugeTarget = "/api/v1/weather?city=" + "x".repeat(2_200)
            val oversizedLineReply = sendRawHttp(port, "GET $hugeTarget HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(431, oversizedLineReply.statusCode)

            // 6. Valid URL-encoded query with UTF-8 / slash / plus sign works cleanly
            val validSlashReply = sendRawHttp(port, "GET /api/v1/weather?city=city-madrid HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(200, validSlashReply.statusCode)
            val validUtf8NotFound = sendRawHttp(port, "GET /api/v1/weather?city=Z%C3%BCrich+City HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(404, validUtf8NotFound.statusCode)

            // 7. Concurrent connection cap: hold 4 stalled sockets, burst 6 more -> excess rejected immediately,
            //    and after slow sockets expire, normal requests succeed again (zero permit leak!)
            val heldSockets = (0 until 4).map {
                Socket("127.0.0.1", port).apply {
                    getOutputStream().write("GET /api/v1/health ".toByteArray(Charsets.UTF_8))
                    getOutputStream().flush()
                }
            }
            try {
                Thread.sleep(60L)
                var rejectedBurst = 0
                repeat(6) {
                    val code = runCatching {
                        sendRawHttp(port, "GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\n\r\n").statusCode
                    }.getOrDefault(0)
                    if (code != 200) rejectedBurst++
                }
                assertTrue(rejectedBurst > 0, "Burst beyond maxConcurrentConnections must be rejected immediately")
            } finally {
                heldSockets.forEach { sock ->
                    try {
                        sock.close()
                    } catch (_: Exception) {
                    }
                }
            }
            // Wait past 300ms header deadline for slots to clear and verify recovery
            Thread.sleep(450L)
            val recovered = sendRawHttp(port, "GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(200, recovered.statusCode)
            assertEquals("nosniff", recovered.headers["x-content-type-options"])
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun `server never leaks secrets on internal errors, handles NaN or Inf cleanly, and aligns WMO snowy-rainy`() {
        val canaryAemet = "SECRET-AEMET-TOKEN-XYZ-987654"
        val canaryPass = "secret-sync-passphrase-abc-123456"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val throwingServer = HomeAssistantApiServer(
            port = 0,
            scope = scope,
            snapshotProvider = {
                throw IllegalStateException("Upstream boom with aemet=$canaryAemet passphrase=$canaryPass")
            },
        )
        try {
            val port = throwingServer.start().getOrThrow()
            val reply = sendRawHttp(port, "GET /api/v1/weather HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(500, reply.statusCode)
            assertEquals("{\"error\":\"internal_error\"}", reply.body)
            assertFalse(canaryAemet in reply.body)
            assertFalse(canaryPass in reply.body)
        } finally {
            throwingServer.stop()
            scope.cancel()
        }

        // WMO freezing rain/drizzle parity with macOS & HA
        assertEquals("snowy-rainy", HomeAssistantApiRouter.mapWmoToCondition(56, isDay = true))
        assertEquals("snowy-rainy", HomeAssistantApiRouter.mapWmoToCondition(57, isDay = false))
        assertEquals("snowy-rainy", HomeAssistantApiRouter.mapWmoToCondition(66, isDay = true))
        assertEquals("snowy-rainy", HomeAssistantApiRouter.mapWmoToCondition(67, isDay = false))

        // NaN / Infinity / -0.0 in weather values must become null / 0.0 (never emit 0.0 for NaN!)
        val madrid = City(id = "nan-city", name = "Madrid", latitude = 40.42, longitude = -3.70, timeZoneId = "Europe/Madrid")
        val nanSnapshot = HomeAssistantDataSnapshot(
            appVersion = "2.1.0",
            deviceName = "Pixel",
            peerCount = 0,
            accuracyMeshActive = false,
            settings = AppSettings(),
            activeCityId = madrid.id,
            cities = listOf(
                HomeAssistantCityData(
                    city = madrid,
                    airQuality = AirQualityForecast(
                        cityId = madrid.id,
                        fetchedAtMillis = nowMillis,
                        points = listOf(
                            AirQualityPoint(
                                epochMillis = nowMillis,
                                europeanAqi = 20,
                                pm25 = Double.NaN,
                                pm10 = Double.POSITIVE_INFINITY,
                                ozone = -0.0,
                            ),
                        ),
                    ),
                ),
            ),
            nowMillis = nowMillis,
        )
        val resp = HomeAssistantApiRouter.route("GET", "/api/v1/weather", nanSnapshot)
        assertEquals(200, resp.statusCode)
        val aqObj = json.parseToJsonElement(resp.bodyJson).jsonObject["airQuality"]!!.jsonObject
        assertEquals(null, aqObj["pm25"])
        assertEquals(null, aqObj["pm10"])
        assertFalse("-0.0" in resp.bodyJson)
    }

    @Test
    fun `WMO 68 and 69 sleet codes map to snowy-rainy`() {
        assertEquals("snowy-rainy", HomeAssistantApiRouter.mapWmoToCondition(68, isDay = true))
        assertEquals("snowy-rainy", HomeAssistantApiRouter.mapWmoToCondition(69, isDay = false))
    }

    @Test
    fun `server stop-start stress loop leaks zero connectionLimit permits`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = HomeAssistantApiServer(
            port = 0,
            scope = scope,
            snapshotProvider = {
                HomeAssistantDataSnapshot(
                    appVersion = "2.16.16",
                    deviceName = "Pixel",
                    peerCount = 0,
                    accuracyMeshActive = false,
                    settings = AppSettings(),
                    activeCityId = null,
                    cities = emptyList(),
                    nowMillis = System.currentTimeMillis(),
                )
            },
            maxConcurrentConnections = 2,
            headerReadDeadlineMillis = 500,
        )
        try {
            repeat(15) {
                val port = server.start().getOrThrow()
                val burst = (0 until 2).map {
                    runCatching {
                        Socket("127.0.0.1", port).apply {
                            getOutputStream().write("GET /api/v1/health ".toByteArray(Charsets.UTF_8))
                            getOutputStream().flush()
                        }
                    }.getOrNull()
                }
                Thread.sleep(10L)
                server.stop()
                burst.forEach { sock ->
                    try {
                        sock?.close()
                    } catch (_: Exception) {
                    }
                }
            }
            // After 15 rapid stop/start cycles with maxConcurrentConnections=2, both slots must remain usable
            val finalPort = server.start().getOrThrow()
            val r1 = sendRawHttp(finalPort, "GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\n\r\n")
            val r2 = sendRawHttp(finalPort, "GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\n\r\n")
            assertEquals(200, r1.statusCode)
            assertEquals(200, r2.statusCode)
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun `rainApproaching matches 2h majority contract and fixed-offset timezone resolves cleanly`() {
        val baseMillis = 1_750_000_000_000L - (1_750_000_000_000L % 3_600_000L)
        val mumbai = City(
            id = "in:mumbai",
            name = "Mumbai",
            latitude = 19.076,
            longitude = 72.8777,
            timeZoneId = "UTC+05:30",
        )
        val models = listOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON, WeatherModel.MET_NORWAY)
        val hourly = (0 until 6).map { h ->
            // Only 1 of 4 models sees rain at +4h (outside 2h majority contract)
            io.github.brunoalumn.skysplit.core.model.HourlyConsensus(
                epochMillis = baseMillis + h * 3_600_000L,
                isDaylight = true,
                temperatureC = io.github.brunoalumn.skysplit.core.model.MetricEnvelope(28.0, 27.5, 28.5, 1.0, 4),
                precipitationMm = io.github.brunoalumn.skysplit.core.model.MetricEnvelope(
                    median = 0.0,
                    min = 0.0,
                    max = if (h == 4) 1.5 else 0.0,
                    spread = if (h == 4) 1.5 else 0.0,
                    count = 4,
                ),
                rainyModelCount = if (h == 4) 1 else 0,
                rainReportingModelCount = 4,
                agreement = io.github.brunoalumn.skysplit.core.model.AgreementLevel.HIGH,
            )
        }
        val comp = io.github.brunoalumn.skysplit.core.model.ComparisonData(
            city = mumbai,
            models = models,
            forecasts = emptyMap(),
            hourly = hourly,
            days = emptyList(),
            rainTimeline = null,
            biggestSplit = null,
            outdoorWindow = null,
            summaryHeadline = "Mostly dry",
            lastUpdatedMillis = baseMillis,
        )
        val snapshot = HomeAssistantDataSnapshot(
            appVersion = "2.16.16",
            deviceName = "Pixel",
            peerCount = 0,
            accuracyMeshActive = false,
            settings = AppSettings(),
            activeCityId = mumbai.id,
            cities = listOf(HomeAssistantCityData(city = mumbai, comparison = comp)),
            nowMillis = baseMillis,
        )
        val resp = HomeAssistantApiRouter.route("GET", "/api/v1/weather", snapshot)
        assertEquals(200, resp.statusCode)
        val root = json.parseToJsonElement(resp.bodyJson).jsonObject
        val rain = root["rainApproaching"]!!.jsonObject
        assertEquals(false, rain["approaching"]?.jsonPrimitive?.booleanOrNull)
        assertNotNull(root["solar"]?.jsonObject?.get("sunrise"))
    }
}
