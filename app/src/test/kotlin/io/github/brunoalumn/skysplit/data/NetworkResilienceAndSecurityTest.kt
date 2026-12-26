package io.github.brunoalumn.skysplit.data

import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.network.AemetClient
import io.github.brunoalumn.skysplit.data.network.AemetEndpoints
import io.github.brunoalumn.skysplit.data.network.AemetParsers
import io.github.brunoalumn.skysplit.data.network.ForecastClient
import io.github.brunoalumn.skysplit.data.network.ForecastParsers
import io.github.brunoalumn.skysplit.data.network.HostAllowlist
import io.github.brunoalumn.skysplit.data.network.HttpRetryPolicy
import io.github.brunoalumn.skysplit.data.network.HttpStatusException
import io.github.brunoalumn.skysplit.data.network.RedirectSecurityException
import io.github.brunoalumn.skysplit.data.network.RetryAfterParser
import io.github.brunoalumn.skysplit.data.network.SecretRedactor
import io.github.brunoalumn.skysplit.data.network.SkysplitHttp
import io.github.brunoalumn.skysplit.data.network.TileCache
import io.github.brunoalumn.skysplit.data.network.ValidatedHttp
import io.github.brunoalumn.skysplit.data.network.readBoundedBytes
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.data.updater.AppUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.junit.jupiter.api.io.TempDir
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException

class NetworkResilienceAndSecurityTest {

    @TempDir
    lateinit var tempDir: File

    private val fastNoDelayRetry = HttpRetryPolicy(
        maxRetries = 2,
        baseDelayMillis = 10L,
        maxDelayMillis = 50L,
        maxRetryAfterWaitMillis = 5_000L,
        jitterProvider = { 1.0 },
        delayFn = {},
    )

    @Test
    fun `SecretRedactor scrubs api_key, passphrases, JWTs, URL query params, userinfo, and control chars`() {
        val raw = "Failed GET https://user:pw@opendata.aemet.es/opendata/api/horaria/28079?api_key=MY_SUPER_SECRET_123&foo=bar\r\n" +
            "Authorization: Bearer abcdef1234567890 token=xyz987654 passphrase=horse-battery-staple " +
            "jwt=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ0ZXN0In0.sig123456 " +
            "explicit=CUSTOM-PASS-999"

        val scrubbed = SecretRedactor.redact(raw, knownSecrets = listOf("MY_SUPER_SECRET_123", "CUSTOM-PASS-999"))
        assertFalse(scrubbed.contains("MY_SUPER_SECRET_123"), "Raw api_key must be scrubbed: $scrubbed")
        assertFalse(scrubbed.contains("CUSTOM-PASS-999"), "Known secret must be scrubbed: $scrubbed")
        assertFalse(scrubbed.contains("user:pw"), "URL userinfo must be scrubbed: $scrubbed")
        assertFalse(scrubbed.contains("foo=bar"), "URL query params must be scrubbed: $scrubbed")
        assertFalse(scrubbed.contains("abcdef1234567890"), "Bearer token must be scrubbed: $scrubbed")
        assertFalse(scrubbed.contains("xyz987654"), "token= must be scrubbed: $scrubbed")
        assertFalse(scrubbed.contains("horse-battery-staple"), "passphrase= must be scrubbed: $scrubbed")
        assertFalse(scrubbed.contains("eyJhbGciOiJIUzI1NiJ9"), "JWT must be scrubbed: $scrubbed")
        assertFalse(scrubbed.contains('\r') || scrubbed.contains('\n'), "Control chars must be stripped: $scrubbed")
        assertTrue(scrubbed.contains("[REDACTED]"))

        assertEquals("Fallback error", SecretRedactor.sanitizeErrorMessage("   ", fallback = "Fallback error"))
        val longScrubbed = SecretRedactor.sanitizeErrorMessage("x".repeat(300), fallback = "fb", maxLength = 40)
        assertEquals(40, longScrubbed.length)
        assertTrue(longScrubbed.endsWith("…"))
    }

    @Test
    fun `RetryAfterParser supports integer, decimal, overflow-safe seconds and RFC 1123, RFC 850, and asctime HTTP-dates`() {
        val now = ForecastParsers.parseIso8601UtcMillis("2026-06-15T12:00:00Z")!!

        // Delta-seconds (integer, decimal, huge overflow-safe, zero)
        assertEquals(45_000L, RetryAfterParser.parsePositiveDelayMillis("45", now))
        assertEquals(1_500L, RetryAfterParser.parsePositiveDelayMillis("1.5", now))
        val huge = RetryAfterParser.parsePositiveDelayMillis("999999999999999999999", now)
        assertNotNull(huge)
        assertTrue(huge!! > 0L && huge <= 7L * 86_400_000L)
        assertNull(AemetParsers.parseRetryAfterMillis("0", now))
        assertEquals(
            15_000L,
            RetryAfterParser.resolveCooldownMillis("0", now, defaultMillis = 60_000L, minMillis = 15_000L, maxMillis = 600_000L),
        )

        // RFC 1123 (2-digit and 1-digit day)
        assertEquals(90_000L, RetryAfterParser.parsePositiveDelayMillis("Mon, 15 Jun 2026 12:01:30 GMT", now))
        val june5Now = ForecastParsers.parseIso8601UtcMillis("2026-06-05T12:00:00Z")!!
        assertEquals(60_000L, RetryAfterParser.parsePositiveDelayMillis("Fri, 5 Jun 2026 12:01:00 GMT", june5Now))

        // RFC 850
        assertEquals(120_000L, RetryAfterParser.parsePositiveDelayMillis("Monday, 15-Jun-26 12:02:00 GMT", now))

        // ANSI C asctime() with double-space single-digit day
        assertEquals(60_000L, RetryAfterParser.parsePositiveDelayMillis("Fri Jun  5 12:01:00 2026", june5Now))

        // Past HTTP-date -> Immediate -> resolves to minMillis (not 60s default)
        assertNull(RetryAfterParser.parsePositiveDelayMillis("Mon, 15 Jun 2026 11:55:00 GMT", now))
        assertEquals(
            15_000L,
            RetryAfterParser.resolveCooldownMillis(
                header = "Mon, 15 Jun 2026 11:55:00 GMT",
                nowMillis = now,
                defaultMillis = 60_000L,
                minMillis = 15_000L,
                maxMillis = 600_000L,
            ),
        )

        // Missing or garbage header -> defaultMillis
        assertEquals(
            60_000L,
            RetryAfterParser.resolveCooldownMillis(
                header = "not-a-date",
                nowMillis = now,
                defaultMillis = 60_000L,
                minMillis = 15_000L,
                maxMillis = 600_000L,
            ),
        )
    }

    @Test
    fun `HttpRetryPolicy retries transient 5xx and IO with jittered backoff, honors 503 Retry-After, and never retries 429, offline, security, or cancel`() = runTest {
        val observedDelays = mutableListOf<Long>()
        val policy = HttpRetryPolicy(
            maxRetries = 2,
            baseDelayMillis = 200L,
            maxDelayMillis = 2_000L,
            maxRetryAfterWaitMillis = 5_000L,
            nowMillisProvider = { 1_000_000L },
            jitterProvider = { 1.1 },
            delayFn = { observedDelays.add(it) },
        )

        // 1. Recovers after two transient 502/503 responses with exponential jittered delays
        var attempts = 0
        val ok = policy.execute {
            attempts++
            if (attempts == 1) throw HttpStatusException(502, "HTTP 502")
            if (attempts == 2) throw HttpStatusException(503, "HTTP 503", retryAfterHeader = "2")
            "recovered"
        }
        assertEquals("recovered", ok)
        assertEquals(3, attempts)
        assertEquals(listOf(220L, 2_000L), observedDelays)

        // 2. Long Retry-After on 503 (> 5s) fails fast without sleeping so caller can record cooldown
        observedDelays.clear()
        var long503Attempts = 0
        assertThrows(HttpStatusException::class.java) {
            kotlinx.coroutines.runBlocking {
                policy.execute {
                    long503Attempts++
                    throw HttpStatusException(503, "HTTP 503", retryAfterHeader = "120")
                }
            }
        }
        assertEquals(1, long503Attempts)
        assertTrue(observedDelays.isEmpty())

        // 3. Recovers after transient SocketTimeoutException / EOFException
        var ioAttempts = 0
        val recoveredIo = policy.execute {
            ioAttempts++
            if (ioAttempts == 1) throw SocketTimeoutException("read timeout")
            if (ioAttempts == 2) throw EOFException("unexpected eof")
            "io-ok"
        }
        assertEquals("io-ok", recoveredIo)
        assertEquals(3, ioAttempts)

        // 4. Never retries 429, UnknownHostException, SSLHandshakeException, RedirectSecurityException, or CancellationException
        val nonRetryables = listOf<Throwable>(
            HttpStatusException(429, "HTTP 429", "60"),
            HttpStatusException(401, "HTTP 401"),
            UnknownHostException("offline"),
            SSLHandshakeException("cert fail"),
            RedirectSecurityException("untrusted host"),
            CancellationException("cancelled"),
        )
        for (err in nonRetryables) {
            var count = 0
            try {
                policy.execute {
                    count++
                    throw err
                }
            } catch (_: Throwable) {
            }
            assertEquals(1, count, "Must NOT retry ${err::class.simpleName}")
        }
    }

    @Test
    fun `SkysplitHttp disables blind redirects and AemetClient blocks cross-host redirects, downgrades, and api_key leakage`() = runTest {
        assertFalse(SkysplitHttp.client.followRedirects)
        assertFalse(SkysplitHttp.client.followSslRedirects)

        val seenHeadersByUrl = CopyOnWriteArrayList<Pair<String, String?>>()
        var mode = "normal_no_key_on_datos"
        val mockHttp = OkHttpClient.Builder()
            .followRedirects(true) // Verify AemetClient overrides via ValidatedHttp.noRedirectClient!
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                seenHeadersByUrl.add(url to req.header("api_key"))

                if (url.startsWith(AemetEndpoints.GEOLOCATION_URL)) {
                    return@addInterceptor Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("<a href='/es/eltiempo/prediccion/municipios/madrid-id28079'>Madrid</a>".toResponseBody("text/html".toMediaType()))
                        .build()
                }

                when (mode) {
                    "normal_no_key_on_datos" -> {
                        val body = if (url.endsWith("/horaria/28079")) {
                            """{"estado":200,"datos":"https://opendata.aemet.es/opendata/sh/temp1"}"""
                        } else {
                            """[{"prediccion":{"dia":[{"fecha":"2026-06-15T00:00:00","temperatura":[{"value":"23","periodo":"12"}]}]}}]"""
                        }
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body(body.toResponseBody("application/json".toMediaType())).build()
                    }
                    "cross_host_redirect" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", "https://evil.example.com/steal")
                        .body("".toResponseBody("text/plain".toMediaType())).build()
                    "http_downgrade" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(301).message("Moved")
                        .header("Location", "http://opendata.aemet.es/opendata/api/horaria/28079")
                        .body("".toResponseBody("text/plain".toMediaType())).build()
                    "same_host_redirect_strips_key" -> {
                        if (url.endsWith("/horaria/28079")) {
                            Response.Builder()
                                .request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                                .header("Location", "https://opendata.aemet.es/opendata/api/redirected?api_key=LEAKED_QUERY")
                                .body("".toResponseBody("text/plain".toMediaType())).build()
                        } else {
                            Response.Builder()
                                .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                                .body("""{"estado":500,"descripcion":"Error for https://opendata.aemet.es/x?api_key=SECRET-AEMET-KEY-999"}""".toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                    }
                    else -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(302).message("Loop")
                        .header("Location", "https://opendata.aemet.es/opendata/api/loop")
                        .body("".toResponseBody("text/plain".toMediaType())).build()
                }
            }
            .build()

        val store = AppStore(File(tempDir, "aemet_sec"))
        val client = AemetClient(httpClient = mockHttp, appStore = store, retryPolicy = fastNoDelayRetry)
        val madrid = City("es:mad", "Madrid", country = "Spain", countryCode = "ES", latitude = 40.4168, longitude = -3.7038)
        val secretKey = "SECRET-AEMET-KEY-999"

        // 1. Normal fetch: api_key sent ONLY to metadata endpoint, NEVER to geolocation or datos URL
        val res = client.fetchHourlyForecast(madrid, apiKey = secretKey, nowMillis = 1_781_517_600_000L)
        assertNull(res.error)
        assertEquals(1, res.points.size)
        val geoEntry = seenHeadersByUrl.first { it.first.startsWith(AemetEndpoints.GEOLOCATION_URL) }
        val metaEntry = seenHeadersByUrl.first { it.first.endsWith("/horaria/28079") }
        val datosEntry = seenHeadersByUrl.first { it.first.contains("/opendata/sh/temp1") }
        assertNull(geoEntry.second, "Geolocation must NEVER receive api_key")
        assertEquals(secretKey, metaEntry.second)
        assertNull(datosEntry.second, "AEMET datos URL must NEVER receive api_key header")

        // 2. Cross-host redirect is blocked and evil host is NEVER contacted
        seenHeadersByUrl.clear()
        mode = "cross_host_redirect"
        val crossRes = client.fetchHourlyForecast(madrid, apiKey = secretKey, nowMillis = 1_781_517_600_000L)
        assertEquals("Unexpected AEMET data host", crossRes.error)
        assertTrue(seenHeadersByUrl.none { it.first.contains("evil.example.com") })

        // 3. HTTPS -> HTTP downgrade redirect is blocked
        seenHeadersByUrl.clear()
        mode = "http_downgrade"
        val downRes = client.fetchHourlyForecast(madrid, apiKey = secretKey, nowMillis = 1_781_517_600_000L)
        assertEquals("Unexpected AEMET data host", downRes.error)
        assertTrue(seenHeadersByUrl.none { it.first.startsWith("http://") })

        // 4. Same-host redirect strips api_key header & query param, and envelope descripcion is redacted
        seenHeadersByUrl.clear()
        mode = "same_host_redirect_strips_key"
        val stripRes = client.fetchHourlyForecast(madrid, apiKey = secretKey, nowMillis = 1_781_517_600_000L)
        val redirectedCall = seenHeadersByUrl.first { it.first.contains("/opendata/api/redirected") }
        assertNull(redirectedCall.second, "Redirect hop must strip api_key header")
        assertFalse(redirectedCall.first.contains("LEAKED_QUERY"), "Redirect hop must strip api_key query param")
        assertNotNull(stripRes.error)
        assertFalse(stripRes.error!!.contains(secretKey), "Envelope error must redact api_key: ${stripRes.error}")

        // 5. Redirect loop (> 5 hops) is bounded and blocked
        seenHeadersByUrl.clear()
        mode = "loop"
        val loopRes = client.fetchHourlyForecast(madrid, apiKey = secretKey, nowMillis = 1_781_517_600_000L)
        assertEquals("Unexpected AEMET data host", loopRes.error)
        assertTrue(seenHeadersByUrl.size <= ValidatedHttp.MAX_REDIRECT_HOPS + 1)

        // 6. isAllowedDatosUrl rejects http, untrusted host, userinfo, and api_key query param
        assertTrue(AemetEndpoints.isAllowedDatosUrl("https://opendata.aemet.es/opendata/sh/abc123"))
        assertFalse(AemetEndpoints.isAllowedDatosUrl("http://opendata.aemet.es/opendata/sh/abc123"))
        assertFalse(AemetEndpoints.isAllowedDatosUrl("https://evil.com/opendata/sh/abc123"))
        assertFalse(AemetEndpoints.isAllowedDatosUrl("https://user:pass@opendata.aemet.es/opendata/sh/abc123"))
        assertFalse(AemetEndpoints.isAllowedDatosUrl("https://opendata.aemet.es/opendata/sh/abc123?api_key=leak"))
    }

    @Test
    fun `ForecastClient enforces per-host 429 cooldowns, retries transient 503, isolates partial failures, and blocks untrusted redirects`() = runTest {
        val openMeteoHits = AtomicInteger(0)
        val metNoHits = AtomicInteger(0)
        val t0 = 1_766_534_400_000L
        val baseSec = t0 / 1000L
        val validOmJson = """{"hourly":{"time":[$baseSec,${baseSec + 3600}],"temperature_2m":[16.0,17.0],"wind_speed_10m":[3.0,3.5],"precipitation":[0.0,0.0]}}"""
        val validMetJson = """{"properties":{"timeseries":[{"time":"2025-12-24T00:00:00Z","data":{"instant":{"details":{"air_temperature":15.5,"wind_speed":4.0}}}}]}}"""

        // 1. Per-host 429 cooldown: GFS 429 cools down api.open-meteo.com for ECMWF too, while MET_NORWAY still succeeds!
        val hostCooldownHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val host = req.url.host
                if (host == "api.open-meteo.com") {
                    openMeteoHits.incrementAndGet()
                    Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(429).message("Too Many Requests")
                        .header("Retry-After", "Mon, 15 Jun 2026 12:05:00 GMT")
                        .body("".toResponseBody("application/json".toMediaType())).build()
                } else {
                    metNoHits.incrementAndGet()
                    Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(validMetJson.toResponseBody("application/json".toMediaType())).build()
                }
            }
            .build()

        val client = ForecastClient(httpClient = hostCooldownHttp, retryPolicy = fastNoDelayRetry)
        val paris = City("paris", "Paris", latitude = 48.8566, longitude = 2.3522, countryCode = "FR")
        val now = ForecastParsers.parseIso8601UtcMillis("2026-06-15T12:00:00Z")!!

        val gfs429 = client.fetchModelForecast(paris, WeatherModel.GFS, nowMillis = now)
        assertEquals("Rate limited", gfs429.error)
        assertEquals(1, openMeteoHits.get())

        // Second Open-Meteo model (ECMWF) hits the same host cooldown -> ZERO extra Open-Meteo network calls!
        val ecmwfCooldown = client.fetchModelForecast(paris, WeatherModel.ECMWF, nowMillis = now + 30_000L)
        assertEquals("Rate limited", ecmwfCooldown.error)
        assertEquals(1, openMeteoHits.get())

        // MET Norway is on a different host -> succeeds cleanly!
        val metOk = client.fetchModelForecast(paris, WeatherModel.MET_NORWAY, nowMillis = now + 30_000L)
        assertNull(metOk.error)
        assertEquals(1, metOk.points.size)
        assertEquals(1, metNoHits.get())

        // 2. Partial provider failures + transient 503 recovery + blocked redirect in a parallel batch
        val gfsAttempts = AtomicInteger(0)
        val partialHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val modelParam = req.url.queryParameter("models").orEmpty()
                when {
                    req.url.host == "api.met.no" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(validMetJson.toResponseBody("application/json".toMediaType())).build()
                    modelParam == WeatherModel.GFS.openMeteoId -> {
                        // First attempt 503 -> retried -> succeeds!
                        if (gfsAttempts.incrementAndGet() == 1) {
                            Response.Builder()
                                .request(req).protocol(Protocol.HTTP_1_1).code(503).message("Unavailable")
                                .header("Retry-After", "1")
                                .body("".toResponseBody("application/json".toMediaType())).build()
                        } else {
                            Response.Builder()
                                .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                                .body(validOmJson.toResponseBody("application/json".toMediaType())).build()
                        }
                    }
                    modelParam == WeatherModel.ICON.openMeteoId -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", "https://evil.example.com/spoof")
                        .body("".toResponseBody("text/plain".toMediaType())).build()
                    else -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("""{"error":true,"reason":"Invalid token=SECRET_TOKEN_XYZ at https://api.open-meteo.com/v1/forecast?api_key=abc"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val partialClient = ForecastClient(httpClient = partialHttp, retryPolicy = fastNoDelayRetry)
        val batch = partialClient.fetchForecasts(
            city = paris,
            models = setOf(WeatherModel.MET_NORWAY, WeatherModel.GFS, WeatherModel.ICON, WeatherModel.ECMWF),
            nowMillis = now,
        )
        assertNull(batch[WeatherModel.MET_NORWAY]?.error)
        assertNull(batch[WeatherModel.GFS]?.error)
        assertEquals(2, gfsAttempts.get())
        assertEquals("Unexpected provider redirect", batch[WeatherModel.ICON]?.error)
        val ecmwfErr = batch[WeatherModel.ECMWF]?.error.orEmpty()
        assertFalse(ecmwfErr.contains("SECRET_TOKEN_XYZ"), "Open-Meteo reason must be redacted: $ecmwfErr")
        assertFalse(ecmwfErr.contains("api_key=abc"), "Open-Meteo URL query must be redacted: $ecmwfErr")

        // 3. RainViewer manifest rejects untrusted HTTPS hosts
        assertThrows(IOException::class.java) {
            ForecastParsers.parseRainViewerManifest(
                """{"host":"https://evil.example.com","radar":{"past":[{"time":1700000000,"path":"/v2/a"}]}}""",
            )
        }
    }

    @Test
    fun `AppUpdater validates GitHub release-CDN redirect allowlists and strips credentials across hops`() = runTest {
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1/skysplit.apk"))
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://release-assets.githubusercontent.com/asset.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("http://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1/skysplit.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("https://raw.githubusercontent.com/attacker/repo/main/evil.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("https://github.com.evil.com/skysplit.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("https://user:pass@github.com/skysplit.apk"))

        // ValidatedHttp follows allowed github.com -> objects.githubusercontent.com and strips Authorization
        val seenHops = CopyOnWriteArrayList<Pair<String, String?>>()
        val allowedHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                seenHops.add(req.url.host to req.header("Authorization"))
                if (req.url.host == "github.com") {
                    Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", "https://objects.githubusercontent.com/releases/app.apk?sig=signed")
                        .body("".toResponseBody("text/plain".toMediaType())).build()
                } else {
                    Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("APK-BYTES".toResponseBody("application/octet-stream".toMediaType())).build()
                }
            }
            .build()

        val downloaded = ValidatedHttp.executeValidatedStream(
            client = allowedHttp,
            url = "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1/app.apk",
            allowlist = HostAllowlist.GITHUB_RELEASE_DOWNLOAD,
            headers = mapOf("Authorization" to "Bearer secret-token"),
        ) { res -> res.body.string() }
        assertEquals("APK-BYTES", downloaded)
        assertEquals(2, seenHops.size)
        assertEquals("Bearer secret-token", seenHops[0].second)
        assertNull(seenHops[1].second, "Redirect to CDN must strip Authorization header")

        // Redirect from github.com -> untrusted CDN host is blocked
        val blockedHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                    .header("Location", "https://attacker.cdn.example.com/trojan.apk")
                    .body("".toResponseBody("text/plain".toMediaType())).build()
            }
            .build()
        assertThrows(RedirectSecurityException::class.java) {
            kotlinx.coroutines.runBlocking {
                ValidatedHttp.executeValidatedStream(
                    client = blockedHttp,
                    url = "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1/app.apk",
                    allowlist = HostAllowlist.GITHUB_RELEASE_DOWNLOAD,
                ) { it.body.string() }
            }
        }
    }

    @Test
    fun `TileCache blocks untrusted tile redirects and honors OSM 429 host backoff`() {
        val evilHits = AtomicInteger(0)
        val osm429Hits = AtomicInteger(0)
        val tileHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    req.url.host == "evil.example.com" -> {
                        evilHits.incrementAndGet()
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body(ByteArray(4).toResponseBody("image/png".toMediaType())).build()
                    }
                    url.contains("/redirect/") -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", "https://evil.example.com/malicious.png")
                        .body("".toResponseBody("text/plain".toMediaType())).build()
                    else -> {
                        osm429Hits.incrementAndGet()
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(429).message("Too Many Requests")
                            .header("Retry-After", "60")
                            .body("".toResponseBody("text/plain".toMediaType())).build()
                    }
                }
            }
            .build()

        val cache = TileCache(cacheDir = File(tempDir, "tile_sec"), httpClient = tileHttp, retryPolicy = fastNoDelayRetry)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // 1. Untrusted redirect on tile URL never contacts evil.example.com
            cache.requestTiles(
                scope = scope,
                visibleUrls = listOf("https://tile.openstreetmap.org/redirect/1.png"),
                onTileLoaded = {},
            )
            Thread.sleep(150L)
            assertEquals(0, evilHits.get())

            // 2. OSM 429 triggers host-level backoff so subsequent distinct OSM tiles skip network
            cache.requestTiles(
                scope = scope,
                visibleUrls = listOf("https://tile.openstreetmap.org/7/10/10.png"),
                onTileLoaded = {},
            )
            Thread.sleep(150L)
            val hitsAfter429 = osm429Hits.get()
            assertTrue(hitsAfter429 >= 1)

            cache.requestTiles(
                scope = scope,
                visibleUrls = (1..5).map { "https://tile.openstreetmap.org/7/11/$it.png" },
                onTileLoaded = {},
            )
            Thread.sleep(150L)
            assertEquals(hitsAfter429, osm429Hits.get(), "OSM 429 backoff must prevent hammering tile.openstreetmap.org")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `ForecastSwrMerger preserves valid cached models on offline and partial failures and recovers cleanly`() = runTest {
        val t0 = 1_780_000_000_000L
        val t1 = t0 + 30L * 60_000L
        val t2 = t1 + 10L * 60_000L
        val cachedEcmwf = ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = t0,
            points = listOf(ForecastPoint(epochMillis = t0, temperatureC = 19.0)),
        )
        val cachedGfs = ModelForecast(
            model = WeatherModel.GFS,
            fetchedAtMillis = t0,
            points = listOf(ForecastPoint(epochMillis = t0, temperatureC = 20.0)),
        )
        val baseline = mapOf(WeatherModel.ECMWF to cachedEcmwf, WeatherModel.GFS to cachedGfs)

        // 1. Offline / airplane mode: all models fail -> valid cache preserved intact, timestamp NOT faked, offline banner surfaced!
        val offlineFetched = mapOf(
            WeatherModel.ECMWF to ModelForecast(WeatherModel.ECMWF, t1, emptyList(), error = "Network error"),
            WeatherModel.GFS to ModelForecast(WeatherModel.GFS, t1, emptyList(), error = "Network error"),
        )
        val offlineMerge = ForecastSwrMerger.merge(baseline, offlineFetched, nowMillis = t1)
        assertTrue(offlineMerge.allFetchedFailed)
        assertTrue(offlineMerge.hasAnyValidData)
        assertEquals(0, offlineMerge.refreshedModelCount)
        assertEquals(t0, offlineMerge.cacheTimestampMillis, "Offline failure must NOT falsify cache timestamp to nowMillis")
        assertEquals(setOf(WeatherModel.ECMWF, WeatherModel.GFS), offlineMerge.preservedStaleModels)
        assertEquals(19.0, offlineMerge.mergedForecasts[WeatherModel.ECMWF]?.points?.first()?.temperatureC)
        assertEquals(
            "Offline — couldn't refresh",
            ForecastSwrMerger.buildOfflineOrPartialErrorMessage(offlineMerge, hasVisibleComparison = true),
        )
        assertEquals(
            "Could not reach weather providers. Check your connection.",
            ForecastSwrMerger.buildOfflineOrPartialErrorMessage(offlineMerge, hasVisibleComparison = false),
        )

        // 2. Partial failure: ECMWF succeeds, GFS fails with raw secret -> ECMWF updated, GFS valid cache preserved, secret scrubbed!
        val partialFetched = mapOf(
            WeatherModel.ECMWF to ModelForecast(WeatherModel.ECMWF, t1, listOf(ForecastPoint(t1, temperatureC = 21.5))),
            WeatherModel.GFS to ModelForecast(
                WeatherModel.GFS,
                t1,
                emptyList(),
                error = "Failed https://api.open-meteo.com/v1/forecast?api_key=TOP_SECRET_777",
            ),
        )
        val partialMerge = ForecastSwrMerger.merge(
            baseline = baseline,
            fetched = partialFetched,
            nowMillis = t1,
            knownSecrets = listOf("TOP_SECRET_777"),
        )
        assertFalse(partialMerge.allFetchedFailed)
        assertEquals(1, partialMerge.refreshedModelCount)
        assertEquals(21.5, partialMerge.mergedForecasts[WeatherModel.ECMWF]?.points?.first()?.temperatureC)
        assertEquals(20.0, partialMerge.mergedForecasts[WeatherModel.GFS]?.points?.first()?.temperatureC)
        assertEquals(t0, partialMerge.mergedForecasts[WeatherModel.GFS]?.fetchedAtMillis)
        assertTrue(WeatherModel.GFS in partialMerge.preservedStaleModels)
        val sanitizedGfsErr = partialMerge.failedModels[WeatherModel.GFS].orEmpty()
        assertFalse(sanitizedGfsErr.contains("TOP_SECRET_777"))

        // 3. Full recovery when connectivity returns
        val recoveryFetched = mapOf(
            WeatherModel.ECMWF to ModelForecast(WeatherModel.ECMWF, t2, listOf(ForecastPoint(t2, temperatureC = 22.0))),
            WeatherModel.GFS to ModelForecast(WeatherModel.GFS, t2, listOf(ForecastPoint(t2, temperatureC = 22.5))),
        )
        val recovered = ForecastSwrMerger.merge(partialMerge.mergedForecasts, recoveryFetched, nowMillis = t2)
        assertEquals(2, recovered.refreshedModelCount)
        assertTrue(recovered.failedModels.isEmpty())
        assertEquals(t2, recovered.cacheTimestampMillis)
        assertNull(ForecastSwrMerger.buildOfflineOrPartialErrorMessage(recovered, hasVisibleComparison = true))

        // 4. AppStore sanitizes persisted forecast errors, tolerates small backward clock skew, and supports 24h extended offline read
        val store = AppStore(File(tempDir, "swr_store"))
        val leakedErrForecast = ModelForecast(
            model = WeatherModel.AEMET,
            fetchedAtMillis = t0,
            points = emptyList(),
            error = "Error at https://opendata.aemet.es/x?api_key=LEAKED_DISK_KEY",
        )
        store.writeForecastCache("madrid", listOf(cachedEcmwf, leakedErrForecast), fetchedAtMillis = t0)
        // Small backward clock drift (-2 min) still returns valid cache instead of spurious miss
        val driftedHit = store.readForecastCache("madrid", nowMillis = t0 - 120_000L)
        assertNotNull(driftedHit)
        val diskErr = driftedHit!!.forecasts.first { it.model == WeatherModel.AEMET }.error.orEmpty()
        assertFalse(diskErr.contains("LEAKED_DISK_KEY"), "Disk forecast cache must never store raw api_key")
        // 10h-old cache returns null for default 6h window, but readable via 24h extended offline fallback
        val tenHoursLater = t0 + 10L * 3_600_000L
        assertNull(store.readForecastCache("madrid", nowMillis = tenHoursLater))
        assertNotNull(
            store.readForecastCache(
                "madrid",
                maxAgeMillis = AppStore.EXTENDED_OFFLINE_CACHE_AGE_MILLIS,
                nowMillis = tenHoursLater,
            ),
        )
    }

    @Test
    fun `ValidatedHttp strips UTF-8 BOM, readBoundedBytes closes oversized bodies, HttpRetryPolicy handles small maxDelay, and TileDiskStore preserves just-written tile on mtime tie`() = runTest {
        // 1. ValidatedHttp.getString strips UTF-8 BOM (EF BB BF)
        val bomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + """{"ok":true}""".toByteArray(Charsets.UTF_8)
        val bomHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bomBytes.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val decoded = ValidatedHttp.getString(
            client = bomHttp,
            url = "https://api.open-meteo.com/v1/forecast",
            allowlist = HostAllowlist.OPEN_METEO_FORECAST,
        )
        assertEquals("""{"ok":true}""", decoded)

        // 2. ResponseBody.readBoundedBytes closes the underlying source even when declared contentLength exceeds maxBytes
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        val trackingBody = object : okhttp3.ResponseBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun contentLength(): Long = 1024L
            override fun source(): okio.BufferedSource = okio.Buffer()
            override fun close() {
                closed.set(true)
                super.close()
            }
        }
        assertThrows(IOException::class.java) {
            trackingBody.readBoundedBytes(maxBytes = 64L)
        }
        assertTrue(closed.get(), "readBoundedBytes must close ResponseBody even on early declaredLength rejection")

        // 3. HttpRetryPolicy with maxDelayMillis < 25ms must not throw IllegalArgumentException
        val tinyPolicy = HttpRetryPolicy(maxRetries = 1, baseDelayMillis = 5L, maxDelayMillis = 10L, jitterProvider = { 1.0 }, delayFn = {})
        val backoff = tinyPolicy.computeBackoffMillis(0)
        assertTrue(backoff in 1L..10L)

        // 4. TileDiskStore.write must NOT evict the just-written tile when filesystem mtimes tie within the same second
        val storeDir = File(tempDir, "tile_lru_tie")
        val disk = io.github.brunoalumn.skysplit.data.network.TileDiskStore(directory = storeDir, maxBytes = 1024L)
        val now = 1_780_000_000_000L
        val payload = ByteArray(400) { 7 }
        disk.write("https://tile.openstreetmap.org/1/0/0.png", payload, ttlMillis = 60_000L, nowMillis = now)
        disk.write("https://tile.openstreetmap.org/1/0/1.png", payload, ttlMillis = 60_000L, nowMillis = now)
        // Third write exceeds 1024 bytes with identical mtime -> must evict older entries, NEVER the newly written tile!
        val newestUrl = "https://tile.openstreetmap.org/1/0/2.png"
        disk.write(newestUrl, payload, ttlMillis = 60_000L, nowMillis = now)
        assertNotNull(disk.read(newestUrl, nowMillis = now), "Just-written tile must never be evicted during its own write")
        assertTrue(disk.totalBytes() <= 1024L)

        // 5. TileCache RainViewer sliding-window rate limiter staggers queued slots beyond limit (no simultaneous wakeup burst)
        val cache = TileCache(cacheDir = File(tempDir, "rv_rate_limit"), retryPolicy = fastNoDelayRetry)
        // Fill window of 3 slots at t=1000, t=1100, t=1200 (window=10_000ms)
        assertEquals(0L, cache.reserveRainViewerSlot(1_000L, maxPerWindow = 3, windowMillis = 10_000L).first)
        assertEquals(0L, cache.reserveRainViewerSlot(1_100L, maxPerWindow = 3, windowMillis = 10_000L).first)
        assertEquals(0L, cache.reserveRainViewerSlot(1_200L, maxPerWindow = 3, windowMillis = 10_000L).first)
        // 4th, 5th, 6th callers at t=1300 must stagger onto 11_000, 11_100, 11_200 (NOT all 11_000!)
        val slot4 = cache.reserveRainViewerSlot(1_300L, maxPerWindow = 3, windowMillis = 10_000L)
        val slot5 = cache.reserveRainViewerSlot(1_300L, maxPerWindow = 3, windowMillis = 10_000L)
        val slot6 = cache.reserveRainViewerSlot(1_300L, maxPerWindow = 3, windowMillis = 10_000L)
        assertEquals(9_700L, slot4.first)
        assertEquals(11_000L, slot4.second)
        assertEquals(9_800L, slot5.first)
        assertEquals(11_100L, slot5.second)
        assertEquals(9_900L, slot6.first)
        assertEquals(11_200L, slot6.second)

        // 6. ValidatedHttp.executeValidatedStream closes redirect and error responses cleanly
        val redirectBodyClosed = java.util.concurrent.atomic.AtomicBoolean(false)
        val redirectCloseHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = object : okhttp3.ResponseBody() {
                    override fun contentType() = "text/plain".toMediaType()
                    override fun contentLength(): Long = 0L
                    override fun source(): okio.BufferedSource = okio.Buffer()
                    override fun close() {
                        redirectBodyClosed.set(true)
                        super.close()
                    }
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .body(body)
                    .build()
            }
            .build()
        assertThrows(RedirectSecurityException::class.java) {
            kotlinx.coroutines.runBlocking {
                ValidatedHttp.executeValidatedStream(
                    client = redirectCloseHttp,
                    url = "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1/app.apk",
                    allowlist = HostAllowlist.GITHUB_RELEASE_DOWNLOAD,
                ) { it.body.string() }
            }
        }
        assertTrue(redirectBodyClosed.get(), "Redirect response body must be closed even when Location header is missing")
    }
}
