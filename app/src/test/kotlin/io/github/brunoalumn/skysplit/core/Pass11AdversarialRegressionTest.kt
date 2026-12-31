package io.github.brunoalumn.skysplit.core

import io.github.brunoalumn.skysplit.core.engine.AirQualityMetrics
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.SevereWeatherEngine
import io.github.brunoalumn.skysplit.core.model.AirQualityPoint
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.PollenLevel
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisoryKind
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.ForecastSwrMerger
import io.github.brunoalumn.skysplit.data.SkysplitViewModel
import io.github.brunoalumn.skysplit.data.network.AemetClient
import io.github.brunoalumn.skysplit.data.network.AemetEndpoints
import io.github.brunoalumn.skysplit.data.network.CaptivePortalException
import io.github.brunoalumn.skysplit.data.network.ForecastClient
import io.github.brunoalumn.skysplit.data.network.HttpRetryPolicy
import io.github.brunoalumn.skysplit.data.network.InvalidTilePayloadException
import io.github.brunoalumn.skysplit.data.network.ResponseValidation
import io.github.brunoalumn.skysplit.data.network.TileCache
import io.github.brunoalumn.skysplit.data.network.TileDiskStore
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.data.work.SkysplitBackgroundPolicy
import io.github.brunoalumn.skysplit.ui.models.computeChartScale
import io.github.brunoalumn.skysplit.ui.theme.DarkSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.LightSkysplitColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
import java.io.File
import java.io.IOException
import java.net.UnknownHostException
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.pow

class Pass11AdversarialRegressionTest {

    @TempDir
    lateinit var tempDir: File

    private val noDelayRetry = HttpRetryPolicy(
        maxRetries = 2,
        baseDelayMillis = 1L,
        maxDelayMillis = 5L,
        jitterProvider = { 1.0 },
        delayFn = {},
    )

    private val captivePortalHtml = """
        <!DOCTYPE html>
        <html lang="en"><head><title>Wi-Fi Sign In</title></head>
        <body><h1>Please log in to Airport Wi-Fi</h1></body></html>
    """.trimIndent()

    @Test
    fun `ResponseValidation detects captive-portal HTML and validates PNG JPEG WebP magic bytes matching Swift Core`() {
        // 1. Captive-portal HTML detection by Content-Type and body sniff
        assertTrue(ResponseValidation.isCaptivePortalHtml("text/html", "{}".toByteArray()))
        assertTrue(ResponseValidation.isCaptivePortalHtml("text/html; charset=utf-8", ByteArray(0)))
        assertTrue(ResponseValidation.isCaptivePortalHtml("application/xhtml+xml", ByteArray(0)))
        assertTrue(ResponseValidation.isCaptivePortalHtml("application/json", captivePortalHtml.toByteArray()))
        assertTrue(ResponseValidation.isCaptivePortalHtml("text/plain", "  \r\n<HTML><body>Login</body></html>".toByteArray()))
        assertTrue(ResponseValidation.isCaptivePortalHtml(null, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "  <!doctype html>".toByteArray()))
        assertTrue(ResponseValidation.isCaptivePortalHtml(null, "<!-- proxy --><html lang='en'>".toByteArray()))
        assertTrue(ResponseValidation.isCaptivePortalHtml(null, "<head><meta http-equiv='refresh'></head>".toByteArray()))
        assertTrue(ResponseValidation.isCaptivePortalHtml(null, "<script>window.location='https://portal'</script>".toByteArray()))

        // Valid JSON, GeoJSON, BOM-JSON, and raster images must NEVER false-positive
        assertFalse(ResponseValidation.isCaptivePortalHtml("application/json", """{"hourly":{"time":[1]}}""".toByteArray()))
        assertFalse(ResponseValidation.isCaptivePortalHtml("application/geo+json", """{"features":[]}""".toByteArray()))
        assertFalse(ResponseValidation.isCaptivePortalHtml(null, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + """[{"ok":true}]""".toByteArray()))

        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00)
        val jpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val webpHeader = "RIFF\u0024\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)
        assertFalse(ResponseValidation.isCaptivePortalHtml("image/png", pngHeader))

        // 2. Raster magic-byte validation
        assertTrue(ResponseValidation.isValidRasterImage(pngHeader))
        assertTrue(ResponseValidation.isValidRasterImage(jpegHeader))
        assertTrue(ResponseValidation.isValidRasterImage(webpHeader))

        assertFalse(ResponseValidation.isValidRasterImage(ByteArray(0)))
        assertFalse(ResponseValidation.isValidRasterImage(pngHeader.copyOf(7)))
        assertFalse(ResponseValidation.isValidRasterImage(jpegHeader.copyOf(2)))
        assertFalse(ResponseValidation.isValidRasterImage("RIFF1234WEB".toByteArray(Charsets.ISO_8859_1)))
        assertFalse(ResponseValidation.isValidRasterImage("RIFF1234WAVE".toByteArray(Charsets.ISO_8859_1)))
        assertFalse(ResponseValidation.isValidRasterImage(captivePortalHtml.toByteArray()))
        assertFalse(ResponseValidation.isValidRasterImage("""{"error":"not found"}""".toByteArray()))
        assertFalse(ResponseValidation.isValidRasterImage("<svg xmlns='http://www.w3.org/2000/svg'/>".toByteArray()))
    }

    @Test
    fun `HttpRetryPolicy never retries CaptivePortalException or InvalidTilePayloadException`() = runTest {
        for (ex in listOf(CaptivePortalException(), InvalidTilePayloadException())) {
            var attempts = 0
            try {
                noDelayRetry.execute {
                    attempts++
                    throw ex
                }
            } catch (_: IOException) {
            }
            assertEquals(1, attempts, "Must NOT retry ${ex::class.simpleName}")
        }
    }

    @Test
    fun `ForecastClient rejects captive-portal HTML 200 and malformed JSON across warnings, forecasts, search, radar, and observations without poisoning 429 cooldowns`() = runTest {
        val usCity = City("us:nyc", "New York", country = "United States", countryCode = "US", latitude = 40.71, longitude = -74.0)
        val noCity = City("no:osl", "Oslo", country = "Norway", countryCode = "NO", latitude = 59.91, longitude = 10.75)
        val deCity = City("de:ber", "Berlin", country = "Germany", countryCode = "DE", latitude = 52.52, longitude = 13.40)

        var responseMode = "portal_html"
        val hits = AtomicInteger(0)
        val t0 = 1_780_000_000_000L
        val baseSec = t0 / 1000L
        val validOmJson = """{"hourly":{"time":[$baseSec,${baseSec + 3600}],"temperature_2m":[18.0,19.0],"wind_speed_10m":[3.0,3.5],"precipitation":[0.0,0.0]}}"""

        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                hits.incrementAndGet()
                when (responseMode) {
                    "portal_html" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(captivePortalHtml.toResponseBody("text/html; charset=utf-8".toMediaType())).build()
                    "spoofed_json_html" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(captivePortalHtml.toResponseBody("application/json".toMediaType())).build()
                    "corrupt_json" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("{truncated_json".toResponseBody("application/json".toMediaType())).build()
                    "empty_valid_warnings" -> {
                        val body = if (req.url.host == "api.brightsky.dev") """{"alerts":[]}""" else """{"features":[]}"""
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body(body.toResponseBody("application/json".toMediaType())).build()
                    }
                    "ok_forecast" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(validOmJson.toResponseBody("application/json".toMediaType())).build()
                    else -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(429).message("Too Many Requests")
                        .header("Retry-After", "120")
                        .body("".toResponseBody("application/json".toMediaType())).build()
                }
            }
            .build()
        val client = ForecastClient(httpClient = http, retryPolicy = noDelayRetry)

        // 1. Captive-portal HTML-200 across all 3 warning providers returns null (NEVER wipes valid cached warnings!)
        assertNull(client.fetchOfficialWarnings(usCity, nowMillis = t0))
        assertNull(client.fetchOfficialWarnings(noCity, nowMillis = t0))
        assertNull(client.fetchOfficialWarnings(deCity, nowMillis = t0))
        assertNull(client.fetchAirQuality(usCity, nowMillis = t0))

        // 2. Spoofed Content-Type: application/json with HTML body is STILL caught
        responseMode = "spoofed_json_html"
        assertNull(client.fetchOfficialWarnings(usCity, nowMillis = t0))
        val forecast = client.fetchModelForecast(usCity, WeatherModel.ECMWF, nowMillis = t0)
        assertTrue(forecast.points.isEmpty())
        assertEquals(ForecastClient.CAPTIVE_PORTAL_ERROR, forecast.error)

        assertThrows(CaptivePortalException::class.java) {
            runBlocking { client.searchCities("Madrid", language = "en") }
        }
        assertThrows(CaptivePortalException::class.java) {
            runBlocking { client.fetchRadarManifest() }
        }
        assertThrows(CaptivePortalException::class.java) {
            runBlocking { client.fetchObservations(40.71, -74.0) }
        }

        // 3. Captive portal NEVER poisoned 429 cooldown -> immediate valid JSON succeeds on next call!
        responseMode = "ok_forecast"
        val recovered = client.fetchModelForecast(usCity, WeatherModel.ECMWF, nowMillis = t0 + 1_000L)
        assertNull(recovered.error)
        assertEquals(2, recovered.points.size)

        // 4. Malformed non-JSON on warnings returns null (preserves cached warnings); on search throws IOException
        responseMode = "corrupt_json"
        assertNull(client.fetchOfficialWarnings(usCity, nowMillis = t0))
        assertNull(client.fetchOfficialWarnings(noCity, nowMillis = t0))
        assertNull(client.fetchOfficialWarnings(deCity, nowMillis = t0))
        assertThrows(IOException::class.java) {
            runBlocking { client.searchCities("Madrid", language = "en") }
        }

        // 5. Genuine empty JSON warning response returns non-null OfficialWarningsCache(warnings = emptyList())
        responseMode = "empty_valid_warnings"
        val emptyNws = client.fetchOfficialWarnings(usCity, nowMillis = t0)
        val emptyMet = client.fetchOfficialWarnings(noCity, nowMillis = t0)
        val emptyDwd = client.fetchOfficialWarnings(deCity, nowMillis = t0)
        assertNotNull(emptyNws)
        assertTrue(emptyNws!!.warnings.isEmpty())
        assertNotNull(emptyMet)
        assertTrue(emptyMet!!.warnings.isEmpty())
        assertNotNull(emptyDwd)
        assertTrue(emptyDwd!!.warnings.isEmpty())
    }

    @Test
    fun `AemetClient rejects captive-portal HTML 200 on OpenData endpoints without poisoning maestro cooldown`() = runTest {
        var servePortal = true
        val seenAccepts = mutableListOf<Pair<String, String?>>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                seenAccepts.add(url to req.header("Accept"))
                if (servePortal) {
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(captivePortalHtml.toResponseBody("text/html".toMediaType()))
                        .build()
                }
                val (ct, body) = when {
                    url.startsWith(AemetEndpoints.GEOLOCATION_URL) ->
                        "text/html" to "<a href='/es/eltiempo/prediccion/municipios/madrid-id28079'>Madrid</a>"
                    url.endsWith("/horaria/28079") ->
                        "application/json" to """{"estado":200,"datos":"https://opendata.aemet.es/opendata/sh/ok1"}"""
                    else ->
                        "application/json" to """[{"prediccion":{"dia":[{"fecha":"2026-06-15T00:00:00","temperatura":[{"value":"22","periodo":"12"}]}]}}]"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody(ct.toMediaType()))
                    .build()
            }
            .build()

        val store = AppStore(File(tempDir, "aemet_portal"))
        val client = AemetClient(httpClient = http, appStore = store, retryPolicy = noDelayRetry)
        val madrid = City("es:mad", "Madrid", country = "Spain", countryCode = "ES", latitude = 40.4168, longitude = -3.7038)
        val t0 = 1_781_517_600_000L

        val blocked = client.fetchHourlyForecast(madrid, apiKey = "TEST_KEY_1234", nowMillis = t0)
        assertEquals(ForecastClient.CAPTIVE_PORTAL_ERROR, blocked.error)
        val openDataAccepts = seenAccepts.filter { it.first.contains("opendata.aemet.es") }
        assertTrue(openDataAccepts.isNotEmpty())
        assertTrue(openDataAccepts.all { it.second?.contains("text/html", ignoreCase = true) == false })

        // Once portal is cleared 1 second later, recovery succeeds immediately (no poisoned 5m/30m cooldown!)
        servePortal = false
        val recovered = client.fetchHourlyForecast(madrid, apiKey = "TEST_KEY_1234", nowMillis = t0 + 1_000L)
        assertNull(recovered.error, "Expected immediate recovery after captive portal cleared, got: ${recovered.error}")
        assertEquals(1, recovered.points.size)
        assertEquals(22.0, recovered.points[0].temperatureC)
    }

    @Test
    fun `TileCache and TileDiskStore block captive-portal HTML and non-image bytes without polluting disk or resetting offline counters`() = runBlocking {
        // 1. TileDiskStore directly refuses captive-portal HTML writes
        val diskDir = File(tempDir, "tile_disk_portal")
        val diskStore = TileDiskStore(diskDir)
        val osmUrl = "https://tile.openstreetmap.org/7/64/42.png"
        diskStore.write(osmUrl, captivePortalHtml.toByteArray(), TileDiskStore.OSM_TTL_MILLIS)
        assertEquals(0, diskStore.stats().tileCount)
        assertNull(diskStore.read(osmUrl))

        // 2. TileCache rejects HTML-200 and JSON-200 tiles without writing to disk or resetting offline backoff
        var mode = "portal"
        val hits = AtomicInteger(0)
        val tileHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                hits.incrementAndGet()
                when (mode) {
                    "portal" -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(captivePortalHtml.toResponseBody("image/png".toMediaType())) // spoofed image/png!
                        .build()
                    "json" -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("""{"error":"blocked"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    else -> throw UnknownHostException("offline")
                }
            }
            .build()

        val cache = TileCache(
            cacheDir = File(tempDir, "tile_cache_portal"),
            httpClient = tileHttp,
            retryPolicy = noDelayRetry,
            prefetchSettleDelayMillis = 0L,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // HTML 200 with spoofed image/png -> 0 disk tiles written, 0 cached bitmaps
            cache.requestTiles(scope, visibleUrls = listOf(osmUrl), onTileLoaded = {})
            for (i in 0 until 40) {
                if (cache.inFlightCount() == 0 && hits.get() >= 1) break
                delay(15L)
            }
            assertEquals(0, cache.diskStats().tileCount)
            assertNull(cache.getCached(osmUrl))

            // Non-image JSON 200 -> 0 disk tiles written
            mode = "json"
            val tile2 = "https://tile.openstreetmap.org/7/64/43.png"
            cache.requestTiles(scope, visibleUrls = listOf(tile2), onTileLoaded = {})
            for (i in 0 until 40) {
                if (cache.inFlightCount() == 0 && hits.get() >= 2) break
                delay(15L)
            }
            assertEquals(0, cache.diskStats().tileCount)
            assertNull(cache.getCached(tile2))

            // Offline error (count=1) followed by captive-portal HTML 200 MUST NOT reset offline failure counter!
            mode = "offline"
            val tile3 = "https://tile.openstreetmap.org/7/64/44.png"
            cache.requestTiles(scope, visibleUrls = listOf(tile3), onTileLoaded = {})
            delay(80L)
            mode = "portal"
            val tile4 = "https://tile.openstreetmap.org/7/64/45.png"
            cache.requestTiles(scope, visibleUrls = listOf(tile4), onTileLoaded = {})
            delay(80L)
            mode = "offline"
            val tile5 = "https://tile.openstreetmap.org/7/64/46.png"
            cache.requestTiles(scope, visibleUrls = listOf(tile5), onTileLoaded = {})
            delay(80L)
            val hitsAfterTrip = hits.get()
            // Offline circuit-breaker should now be active (2 offline failures despite intervening HTML 200)
            cache.requestTiles(
                scope,
                visibleUrls = (50..54).map { "https://tile.openstreetmap.org/7/64/$it.png" },
                onTileLoaded = {},
            )
            delay(100L)
            assertEquals(hitsAfterTrip, hits.get(), "Captive-portal HTML 200 must not reset offline failure counter")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `ForecastSwrMerger, city search error classifier, and background worker SWR handle captive portal and partial outages`() {
        val t0 = 1_780_000_000_000L
        val t1 = t0 + 30L * 60_000L
        val cachedEcmwf = ModelForecast(WeatherModel.ECMWF, t0, listOf(ForecastPoint(t0, temperatureC = 20.0)))
        val cachedGfs = ModelForecast(WeatherModel.GFS, t0, listOf(ForecastPoint(t0, temperatureC = 21.0)))

        // 1. All models intercepted by captive portal -> valid cache preserved + clear sign-in banner
        val portalFetched = mapOf(
            WeatherModel.ECMWF to ModelForecast(WeatherModel.ECMWF, t1, emptyList(), error = ForecastClient.CAPTIVE_PORTAL_ERROR),
            WeatherModel.GFS to ModelForecast(WeatherModel.GFS, t1, emptyList(), error = ForecastClient.CAPTIVE_PORTAL_ERROR),
        )
        val portalMerge = ForecastSwrMerger.merge(
            baseline = mapOf(WeatherModel.ECMWF to cachedEcmwf, WeatherModel.GFS to cachedGfs),
            fetched = portalFetched,
            nowMillis = t1,
        )
        assertTrue(portalMerge.allFetchedFailed)
        assertTrue(portalMerge.hasAnyValidData)
        assertEquals(t0, portalMerge.cacheTimestampMillis)
        assertEquals(
            "Wi-Fi needs you to sign in",
            ForecastSwrMerger.buildOfflineOrPartialErrorMessage(portalMerge, hasVisibleComparison = true),
        )
        assertEquals(
            "Network sign-in required. Sign in to Wi-Fi and retry.",
            ForecastSwrMerger.buildOfflineOrPartialErrorMessage(portalMerge, hasVisibleComparison = false),
        )
        assertEquals(
            "Network sign-in required. Sign in to Wi-Fi and retry.",
            SkysplitViewModel.classifyCitySearchError(CaptivePortalException()),
        )

        // 2. Background worker partial failure merges with baseline instead of wiping cached models
        val partialBg = SkysplitBackgroundPolicy.mergeBackgroundFetch(
            baseline = mapOf(WeatherModel.ECMWF to cachedEcmwf, WeatherModel.GFS to cachedGfs),
            fetched = mapOf(
                WeatherModel.ECMWF to ModelForecast(WeatherModel.ECMWF, t1, listOf(ForecastPoint(t1, temperatureC = 22.0))),
                WeatherModel.GFS to ModelForecast(WeatherModel.GFS, t1, emptyList(), error = "Failed key=BG_SECRET_999"),
            ),
            nowMillis = t1,
            aemetApiKey = "BG_SECRET_999",
        )
        assertEquals(1, partialBg.refreshedModelCount)
        assertEquals(22.0, partialBg.mergedForecasts[WeatherModel.ECMWF]?.points?.single()?.temperatureC)
        assertEquals(21.0, partialBg.mergedForecasts[WeatherModel.GFS]?.points?.single()?.temperatureC)
        assertFalse(partialBg.failedModels[WeatherModel.GFS].orEmpty().contains("BG_SECRET_999"))
    }

    @Test
    fun `accuracy-weighted consensus matches Swift Core contract fixtures W1-W4 and per-metric outlier floors`() {
        // Direct contract fixtures locked with @p11-macos-core (#332)
        // W1: [20(1), 20.5(1), 21(1), 20.2(1), 50(2.5)] -> weighted=20.425, unweighted=20.5, spread=30.0
        val w1 = ConsensusEngine.weightedEnvelope(
            listOf(20.0 to 1.0, 20.5 to 1.0, 21.0 to 1.0, 20.2 to 1.0, 50.0 to 2.5),
        )!!
        assertEquals(20.425, w1.median, 1e-9)
        assertEquals(20.5, w1.unweightedMedian!!, 1e-9)
        assertEquals(20.0, w1.min, 1e-9)
        assertEquals(50.0, w1.max, 1e-9)
        assertEquals(30.0, w1.spread, 1e-9)
        assertEquals(5, w1.count)

        // W2: MAD=0 identical peer cluster + rogue -30°C cold outlier
        val w2 = ConsensusEngine.weightedEnvelope(
            listOf(20.0 to 2.0, 20.0 to 1.5, 20.0 to 1.0, -10.0 to 2.5),
        )!!
        assertEquals(20.0, w2.median, 1e-9)
        assertEquals(20.0, w2.unweightedMedian!!, 1e-9)
        assertEquals(30.0, w2.spread, 1e-9)
        assertEquals(4, w2.count)

        // W3: normal spread, zero false clipping
        val w3 = ConsensusEngine.weightedEnvelope(
            listOf(20.0 to 2.5, 14.0 to 0.5, 15.0 to 0.5),
        )!!
        assertEquals(64.5 / 3.5, w3.median, 1e-9)
        assertEquals(15.0, w3.unweightedMedian!!, 1e-9)

        // W4: wide linear spread, zero false clipping
        val w4 = ConsensusEngine.weightedEnvelope(
            listOf(10.0 to 1.0, 20.0 to 1.0, 30.0 to 1.0, 40.0 to 2.0),
        )!!
        assertEquals(28.0, w4.median, 1e-9)
        assertEquals(25.0, w4.unweightedMedian!!, 1e-9)

        // Percentage-metric floor (25.0): [0, 0, 15] stays unclipped, [0, 0, 0, 95] suppresses rogue 95%
        val mildCloud = ConsensusEngine.weightedMean(
            listOf(0.0 to 1.0, 0.0 to 1.0, 15.0 to 1.0),
            minOutlierDelta = ConsensusEngine.PERCENT_WEIGHTED_OUTLIER_DELTA,
        )!!
        assertEquals(5.0, mildCloud, 1e-9)
        val rogueCloud = ConsensusEngine.weightedMean(
            listOf(0.0 to 1.0, 0.0 to 1.0, 0.0 to 1.0, 95.0 to 2.5),
            minOutlierDelta = ConsensusEngine.PERCENT_WEIGHTED_OUTLIER_DELTA,
        )!!
        assertEquals(0.0, rogueCloud, 1e-9)

        // End-to-end ConsensusEngine.compute on Fixture W1
        val start = 1_782_036_000_000L
        val lisbon = City("lisbon", "Lisbon", country = "Portugal", latitude = 38.72, longitude = -9.15, timeZoneId = "UTC")
        val w1Forecasts = mapOf(
            WeatherModel.ECMWF to ModelForecast(WeatherModel.ECMWF, start, listOf(ForecastPoint(start, temperatureC = 20.0))),
            WeatherModel.GFS to ModelForecast(WeatherModel.GFS, start, listOf(ForecastPoint(start, temperatureC = 20.5))),
            WeatherModel.ICON to ModelForecast(WeatherModel.ICON, start, listOf(ForecastPoint(start, temperatureC = 21.0))),
            WeatherModel.GEM to ModelForecast(WeatherModel.GEM, start, listOf(ForecastPoint(start, temperatureC = 20.2))),
            WeatherModel.METEO_FRANCE to ModelForecast(WeatherModel.METEO_FRANCE, start, listOf(ForecastPoint(start, temperatureC = 50.0))),
        )
        val comp = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = w1Forecasts,
            enabledModels = w1Forecasts.keys,
            nowMillis = start,
            modelWeights = mapOf(
                WeatherModel.ECMWF to 1.0,
                WeatherModel.GFS to 1.0,
                WeatherModel.ICON to 1.0,
                WeatherModel.GEM to 1.0,
                WeatherModel.METEO_FRANCE to 2.5,
            ),
        )
        assertEquals(20.425, comp.current!!.temperatureC!!.median, 1e-9)
        assertEquals(20.5, comp.current!!.temperatureC!!.unweightedMedian!!, 1e-9)
        assertEquals(30.0, comp.current!!.temperatureC!!.spread, 1e-9)
    }

    @Test
    fun `SevereWeatherEngine deduplicates official warnings by semantic key even with distinct IDs`() {
        val now = 1_780_000_000_000L
        val onset = now + 3_600_000L
        val expires = now + 6L * 3_600_000L
        val w1 = WeatherAdvisory(
            id = "nws:urn:oid:1",
            kind = WeatherAdvisoryKind.OFFICIAL,
            severity = WeatherAdvisorySeverity.MODERATE,
            title = "Gale Warning",
            summary = "Strong winds",
            description = "Short",
            source = "NWS",
            onsetMillis = onset,
            expiresMillis = expires,
            isOfficial = true,
        )
        val w2 = WeatherAdvisory(
            id = "nws:urn:oid:2",
            kind = WeatherAdvisoryKind.OFFICIAL,
            severity = WeatherAdvisorySeverity.SEVERE,
            title = "  gale   warning ",
            summary = "Strong winds updated",
            description = "Much richer updated description with full safety instructions.",
            source = "nws",
            onsetMillis = onset,
            expiresMillis = expires,
            isOfficial = true,
        )

        val evaluated = SevereWeatherEngine.evaluate(
            comparison = null,
            officialWarnings = listOf(w1, w2),
            nowMillis = now,
        )
        assertEquals(1, evaluated.size, "Semantically identical official alerts with distinct IDs must deduplicate")
        assertEquals(WeatherAdvisorySeverity.SEVERE, evaluated[0].severity)
        assertEquals("nws:urn:oid:2", evaluated[0].id)
    }

    @Test
    fun `LightSkysplitColors caution and softInk meet WCAG AA 4_5 contrast on paper and wash`() {
        fun linearize(c: Float): Double =
            if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        fun luminance(color: androidx.compose.ui.graphics.Color): Double =
            0.2126 * linearize(color.red) + 0.7152 * linearize(color.green) + 0.0722 * linearize(color.blue)
        fun contrast(fg: androidx.compose.ui.graphics.Color, bg: androidx.compose.ui.graphics.Color): Double {
            val l1 = luminance(fg)
            val l2 = luminance(bg)
            return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
        }

        assertTrue(contrast(LightSkysplitColors.caution, LightSkysplitColors.paper) >= 4.5)
        assertTrue(contrast(LightSkysplitColors.caution, LightSkysplitColors.wash) >= 4.5)
        assertTrue(contrast(LightSkysplitColors.softInk, LightSkysplitColors.paper) >= 4.5)
        assertTrue(contrast(LightSkysplitColors.softInk, LightSkysplitColors.wash) >= 4.5)
        assertTrue(contrast(DarkSkysplitColors.caution, DarkSkysplitColors.paper) >= 4.5)
    }

    @Test
    fun `AQI, pollen, and ChartScale boundary contract fixtures match Swift Core`() {
        assertEquals(0 to "Good", AirQualityMetrics.severityTier(19, AqiScale.EUROPEAN) to AirQualityMetrics.categoryLabel(19, AqiScale.EUROPEAN))
        assertEquals(1 to "Fair", AirQualityMetrics.severityTier(20, AqiScale.EUROPEAN) to AirQualityMetrics.categoryLabel(20, AqiScale.EUROPEAN))
        assertEquals(2 to "Moderate", AirQualityMetrics.severityTier(40, AqiScale.EUROPEAN) to AirQualityMetrics.categoryLabel(40, AqiScale.EUROPEAN))
        assertEquals(3 to "Poor", AirQualityMetrics.severityTier(60, AqiScale.EUROPEAN) to AirQualityMetrics.categoryLabel(60, AqiScale.EUROPEAN))
        assertEquals(4 to "Very poor", AirQualityMetrics.severityTier(80, AqiScale.EUROPEAN) to AirQualityMetrics.categoryLabel(80, AqiScale.EUROPEAN))
        assertEquals(4 to "Extremely poor", AirQualityMetrics.severityTier(100, AqiScale.EUROPEAN) to AirQualityMetrics.categoryLabel(100, AqiScale.EUROPEAN))

        assertEquals(0 to "Good", AirQualityMetrics.severityTier(50, AqiScale.US) to AirQualityMetrics.categoryLabel(50, AqiScale.US))
        assertEquals(1 to "Moderate", AirQualityMetrics.severityTier(51, AqiScale.US) to AirQualityMetrics.categoryLabel(51, AqiScale.US))
        assertEquals(2 to "Sensitive", AirQualityMetrics.severityTier(101, AqiScale.US) to AirQualityMetrics.categoryLabel(101, AqiScale.US))
        assertEquals(3 to "Unhealthy", AirQualityMetrics.severityTier(151, AqiScale.US) to AirQualityMetrics.categoryLabel(151, AqiScale.US))
        assertEquals(4 to "Very unhealthy", AirQualityMetrics.severityTier(201, AqiScale.US) to AirQualityMetrics.categoryLabel(201, AqiScale.US))
        assertEquals(4 to "Hazardous", AirQualityMetrics.severityTier(301, AqiScale.US) to AirQualityMetrics.categoryLabel(301, AqiScale.US))

        val badPollen = AirQualityPoint(
            epochMillis = 0L,
            alderPollen = -5.0,
            birchPollen = Double.NaN,
            grassPollen = Double.POSITIVE_INFINITY,
        )
        val summary = AirQualityMetrics.summarizePollen(badPollen)
        assertFalse(summary.isAvailable)
        assertEquals(PollenLevel.NONE, summary.level)
        assertNull(summary.dominantType)

        // ChartScale shared contract fixtures
        val scales = listOf(
            computeChartScale(listOf(0.0, 0.0), MetricKind.RAIN, PrecipUnit.MM),
            computeChartScale(listOf(-40.0, 50.0), MetricKind.TEMP),
            computeChartScale(listOf(-40.0, -40.0), MetricKind.TEMP),
            computeChartScale(listOf(0.0, 180.0), MetricKind.WIND),
            computeChartScale(listOf(Double.NaN, Double.POSITIVE_INFINITY), MetricKind.TEMP),
        )
        for (scale in scales) {
            assertTrue(scale.lower.isFinite() && scale.upper.isFinite() && scale.upper > scale.lower)
            assertTrue(scale.ticks.isNotEmpty())
            assertTrue(scale.ticks.none { it.toRawBits() == (-0.0).toRawBits() })
        }
    }

    @Test
    fun `ForecastAligner DST and mixed 1h 3h 6h contract fixtures match Swift Core across Madrid, NY, Santiago, Havana, and Kolkata`() {
        val hourMs = ForecastAligner.HOUR_MILLIS

        // 1. Europe/Madrid spring-forward (2026-03-29, 23h) & fall-back (2026-10-25, 25h) with mixed 1h/3h/6h steps
        val madrid = TimeZone.getTimeZone("Europe/Madrid")
        val madridSpringStart = ForecastAligner.startOfLocalDayMillis(2026, Calendar.MARCH, 29, madrid)
        val springGrid = ForecastAligner.buildLocalDaysGrid(madridSpringStart, daysAfterToday = 1, timeZone = madrid)
        val springBlocks = ForecastAligner.localBlocks(springGrid, stepHours = 24, timeZone = madrid)
        assertEquals(listOf(23, 24), springBlocks.map { it.count() })

        // Mixed 6h precip step + intermediate temp-only point at +3h -> hour +4h must STILL receive 6h precip!
        val mixed6hPoints = listOf(
            ForecastPoint(epochMillis = madridSpringStart, temperatureC = 10.0, precipitationMm = 6.0, precipitationStepHours = 6),
            ForecastPoint(epochMillis = madridSpringStart + 3 * hourMs, temperatureC = 13.0, precipitationMm = null),
            ForecastPoint(epochMillis = madridSpringStart + 6 * hourMs, temperatureC = 16.0, precipitationMm = 0.0, precipitationStepHours = 1),
        )
        val aligned6h = ForecastAligner.align(mixed6hPoints, springGrid)
        assertEquals(1.0, aligned6h[0]?.precipitationMm!!, 1e-6)
        assertEquals(1.0, aligned6h[3]?.precipitationMm!!, 1e-6)
        assertEquals(1.0, aligned6h[4]?.precipitationMm!!, 1e-6)
        assertEquals(14.0, aligned6h[4]?.temperatureC!!, 1e-6)
        assertEquals(0.0, aligned6h[6]?.precipitationMm!!, 1e-6)

        val madridFallStart = ForecastAligner.startOfLocalDayMillis(2026, Calendar.OCTOBER, 25, madrid)
        val fallBlocks = ForecastAligner.localBlocks(
            ForecastAligner.buildLocalDaysGrid(madridFallStart, daysAfterToday = 1, timeZone = madrid),
            stepHours = 24,
            timeZone = madrid,
        )
        assertEquals(listOf(25, 24), fallBlocks.map { it.count() })

        // 2. America/Santiago: 2026-09-06 midnight spring-forward (23h) & 2026-04-04 fall-back (25h)
        val santiago = TimeZone.getTimeZone("America/Santiago")
        val santiagoSpringStart = ForecastAligner.startOfLocalDayMillis(2026, Calendar.SEPTEMBER, 6, santiago)
        assertEquals(
            listOf(23, 24),
            ForecastAligner.localBlocks(
                ForecastAligner.buildLocalDaysGrid(santiagoSpringStart, daysAfterToday = 1, timeZone = santiago),
                stepHours = 24,
                timeZone = santiago,
            ).map { it.count() },
        )
        val santiagoFallStart = ForecastAligner.startOfLocalDayMillis(2026, Calendar.APRIL, 4, santiago)
        assertEquals(
            listOf(25, 24),
            ForecastAligner.localBlocks(
                ForecastAligner.buildLocalDaysGrid(santiagoFallStart, daysAfterToday = 1, timeZone = santiago),
                stepHours = 24,
                timeZone = santiago,
            ).map { it.count() },
        )

        // 3. America/New_York: 2026-03-08 spring-forward (23h) & 2026-11-01 fall-back (25h)
        val ny = TimeZone.getTimeZone("America/New_York")
        val nySpring = ForecastAligner.startOfLocalDayMillis(2026, Calendar.MARCH, 8, ny)
        assertEquals(
            listOf(23, 24),
            ForecastAligner.localBlocks(
                ForecastAligner.buildLocalDaysGrid(nySpring, daysAfterToday = 1, timeZone = ny),
                stepHours = 24,
                timeZone = ny,
            ).map { it.count() },
        )
        val nyFall = ForecastAligner.startOfLocalDayMillis(2026, Calendar.NOVEMBER, 1, ny)
        assertEquals(
            listOf(25, 24),
            ForecastAligner.localBlocks(
                ForecastAligner.buildLocalDaysGrid(nyFall, daysAfterToday = 1, timeZone = ny),
                stepHours = 24,
                timeZone = ny,
            ).map { it.count() },
        )

        // 4. America/Havana: 2026-03-08 midnight spring-forward (00:00->01:00, 23h) & 2025-11-02 midnight fall-back (25h)
        val havana = TimeZone.getTimeZone("America/Havana")
        val havanaSpring = ForecastAligner.startOfLocalDayMillis(2026, Calendar.MARCH, 8, havana)
        assertEquals(
            listOf(23, 24),
            ForecastAligner.localBlocks(
                ForecastAligner.buildLocalDaysGrid(havanaSpring, daysAfterToday = 1, timeZone = havana),
                stepHours = 24,
                timeZone = havana,
            ).map { it.count() },
        )
        val havanaNov1_2025 = ForecastAligner.startOfLocalDayMillis(2025, Calendar.NOVEMBER, 1, havana)
        assertEquals(
            24,
            ForecastAligner.buildLocalDaysGrid(havanaNov1_2025, daysAfterToday = 0, timeZone = havana).size,
            "Day ending on midnight fall-back must stop at earliest 00:00",
        )
        assertEquals(
            listOf(24, 25),
            ForecastAligner.localBlocks(
                ForecastAligner.buildLocalDaysGrid(havanaNov1_2025, daysAfterToday = 1, timeZone = havana),
                stepHours = 24,
                timeZone = havana,
            ).map { it.count() },
        )

        // 5. Asia/Kolkata (+05:30) rollover at 2026-06-20T18:45:00Z = 2026-06-21 00:15 IST
        val kolkata = TimeZone.getTimeZone("Asia/Kolkata")
        val kolkataRolloverUtc = 1_781_981_100_000L
        val kolkataGrid = ForecastAligner.buildLocalDaysGrid(kolkataRolloverUtc, daysAfterToday = 6, timeZone = kolkata)
        val kolkataBlocks = ForecastAligner.localBlocks(kolkataGrid, stepHours = 24, timeZone = kolkata)
        // First 1h stub (23:30 IST yesterday) + 7 full 24h local days = 8 blocks
        assertEquals(8, kolkataBlocks.size)
        assertEquals(1, kolkataBlocks[0].count())
        assertEquals(24, kolkataBlocks[1].count())
    }

    @Test
    fun `the list of radar images waits as long as its server asks`() {
        var code = 429
        var retryAfter: String? = "3600"
        val asked = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            asked.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("Busy")
                .apply { retryAfter?.let { header("Retry-After", it) } }
                .body("".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val t0 = 1_800_000_000_000L
        fun isAsked(client: ForecastClient, afterMillis: Long): Boolean {
            val before = asked.get()
            assertThrows(IOException::class.java) { runBlocking { client.fetchRadarManifest(nowMillis = t0 + afterMillis) } }
            return asked.get() > before
        }
        fun client() = ForecastClient(httpClient = http, retryPolicy = noDelayRetry)

        val patient = client()
        assertTrue(isAsked(patient, 0L))
        assertFalse(isAsked(patient, 59L * 60_000L))
        assertTrue(isAsked(patient, 60L * 60_000L))
        // The clock was set back by a day: the wait is not a day longer.
        assertTrue(isAsked(patient, -24L * 60L * 60_000L))
        assertFalse(isAsked(patient, -24L * 60L * 60_000L + 1_000L))

        code = 503
        retryAfter = null
        val busy = client()
        assertTrue(isAsked(busy, 0L))
        assertFalse(isAsked(busy, 29_000L))
        assertTrue(isAsked(busy, 30_000L))

        // A short break is as short as for the tiles.
        retryAfter = "10"
        val brief = client()
        assertTrue(isAsked(brief, 0L))
        assertFalse(isAsked(brief, 9_000L))
        assertTrue(isAsked(brief, 10_000L))
        retryAfter = null

        // Nothing changes for an answer that does not ask for time.
        code = 500
        val failing = client()
        assertTrue(isAsked(failing, 0L))
        assertTrue(isAsked(failing, 1L))
    }
}
