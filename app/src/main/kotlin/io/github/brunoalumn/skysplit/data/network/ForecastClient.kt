package io.github.brunoalumn.skysplit.data.network

import io.github.brunoalumn.skysplit.BuildConfig
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.engine.HourlyObservation
import io.github.brunoalumn.skysplit.core.model.AemetCoverage
import io.github.brunoalumn.skysplit.core.model.AirQualityForecast
import io.github.brunoalumn.skysplit.core.model.AirQualityPoint
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.OfficialWarningsCache
import io.github.brunoalumn.skysplit.core.model.RadarFrame
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisoryKind
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.text.Normalizer
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.round

/**
 * Shared HTTP/2-pooled OkHttpClient with 15s connect/read timeouts, transparent gzip,
 * blind redirects disabled (enforced per-hop via [ValidatedHttp]), and the identification
 * User-Agent required by MET Norway and OpenStreetMap.
 */
object SkysplitHttp {
    val USER_AGENT: String = "Skysplit/${BuildConfig.VERSION_NAME} (https://github.com/Bruno-Alumn/Skysplit)"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .addInterceptor { chain ->
                val original = chain.request()
                val request = if (original.header("User-Agent") == null) {
                    original.newBuilder()
                        .header("User-Agent", USER_AGENT)
                        .build()
                } else {
                    original
                }
                chain.proceed(request)
            }
            .build()
    }
}

/**
 * Parsed RainViewer radar manifest (`host` + sorted frames).
 */
data class RadarManifest(
    val host: String,
    val frames: List<RadarFrame>,
)

/**
 * Fast, parallel multi-model forecast, geocoding, observation, and radar manifest client.
 */
class ForecastClient(
    private val httpClient: OkHttpClient = SkysplitHttp.client,
    private val aemetClient: AemetClient = AemetClient(httpClient = httpClient),
    private val retryPolicy: HttpRetryPolicy = HttpRetryPolicy.DEFAULT,
) {
    private val safeHttpClient: OkHttpClient = ValidatedHttp.noRedirectClient(httpClient)
    private val rateLimitedUntilByHost = ConcurrentHashMap<String, Long>()

    /**
     * Fetches all [models] for [city] in parallel with isolated error handling so one
     * failing or rate-limited provider never breaks the remaining models.
     *
     * [WeatherModel.AEMET] is only fetched when [city] is in Spain AND [aemetApiKey] is non-blank;
     * outside Spain or without a key it is cleanly omitted with zero network traffic or error chips.
     */
    suspend fun fetchForecasts(
        city: City,
        models: Set<WeatherModel>,
        nowMillis: Long = System.currentTimeMillis(),
        aemetApiKey: String = "",
    ): Map<WeatherModel, ModelForecast> = coroutineScope {
        val cleanAemetKey = aemetApiKey.trim()
        val ordered = WeatherModel.entries.filter { model ->
            if (model !in models) return@filter false
            if (model == WeatherModel.AEMET) {
                AemetCoverage.isInSpain(city) && cleanAemetKey.isNotEmpty()
            } else {
                true
            }
        }
        val results = ordered.map { model ->
            async(Dispatchers.IO) {
                model to fetchModelForecast(city, model, nowMillis, cleanAemetKey)
            }
        }.awaitAll()
        LinkedHashMap<WeatherModel, ModelForecast>(results.size).apply {
            for ((model, forecast) in results) {
                put(model, forecast)
            }
        }
    }

    /**
     * Fetches a single [model] forecast for [city], returning a [ModelForecast] with
     * [ModelForecast.error] populated on network/HTTP/parse failure instead of throwing.
     */
    suspend fun fetchModelForecast(
        city: City,
        model: WeatherModel,
        nowMillis: Long = System.currentTimeMillis(),
        aemetApiKey: String = "",
    ): ModelForecast {
        if (!isValidCoordinate(city.latitude, city.longitude)) {
            return ModelForecast(
                model = model,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "Invalid location coordinates",
            )
        }
        if (model == WeatherModel.AEMET) {
            if (!AemetCoverage.isInSpain(city)) {
                return ModelForecast(
                    model = WeatherModel.AEMET,
                    fetchedAtMillis = nowMillis,
                    points = emptyList(),
                    error = "Location outside Spain",
                )
            }
            return aemetClient.fetchHourlyForecast(city, apiKey = aemetApiKey, nowMillis = nowMillis)
        }
        val url = ForecastEndpoints.forecastUrl(model, city.latitude, city.longitude)
        val allowlist = allowlistForModel(model)
        val host = hostKey(url)
        val cooldownUntil = rateLimitedUntilByHost[host]
        if (cooldownUntil != null && nowMillis < cooldownUntil) {
            return ModelForecast(
                model = model,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "Rate limited",
            )
        }
        return try {
            val body = executeGet(
                url = url,
                allowlist = allowlist,
                acceptHeader = "application/json",
            )
            rateLimitedUntilByHost.remove(host)
            when (model) {
                WeatherModel.MET_NORWAY -> ForecastParsers.parseMetNorwayForecast(body, nowMillis)
                else -> ForecastParsers.parseOpenMeteoForecast(body, model, nowMillis)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: RedirectSecurityException) {
            ModelForecast(
                model = model,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "Unexpected provider redirect",
            )
        } catch (e: HttpStatusException) {
            if (e.code == 429 || (e.code == 503 && !e.retryAfterHeader.isNullOrBlank())) {
                recordRateLimit(host, e.retryAfterHeader, nowMillis)
            }
            val message = when (e.code) {
                429 -> "Rate limited"
                in 400..499 -> "Not available for this location"
                else -> "Server error (${e.code})"
            }
            ModelForecast(model = model, fetchedAtMillis = nowMillis, points = emptyList(), error = message)
        } catch (_: SocketTimeoutException) {
            ModelForecast(
                model = model,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "Request timed out",
            )
        } catch (_: IOException) {
            ModelForecast(
                model = model,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "Network error",
            )
        } catch (e: Exception) {
            ModelForecast(
                model = model,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = SecretRedactor.sanitizeErrorMessage(e.message, fallback = "Forecast unavailable"),
            )
        }
    }

    /**
     * Searches cities via Open-Meteo Geocoding API and disambiguates near-duplicates.
     * Normalizes Unicode (NFC), strips control/zero-width characters, handles `"City, Region/Country"`
     * queries gracefully, and falls back to diacritic-folded ASCII if an accented query returns empty.
     */
    suspend fun searchCities(
        query: String,
        language: String = Locale.getDefault().language.ifBlank { "en" },
    ): List<City> = withContext(Dispatchers.IO) {
        val sanitized = ForecastEndpoints.sanitizeGeocodingQuery(query)
        if (sanitized.length < 2) return@withContext emptyList()

        val direct = fetchGeocodingResults(sanitized, language)
        if (direct.isNotEmpty()) return@withContext direct

        // Handle "City, Region/Country" queries including multi-comma ("Portland, Oregon, US")
        // and Arabic/CJK commas ("القاهرة، مصر", "東京、日本").
        val parts = sanitized.split(',', '،', '、', '，')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parts.size >= 2) {
            val primary = parts[0]
            val qualifiers = parts.drop(1)
                .map { Formatters.foldForComparison(it) }
                .filter { it.isNotEmpty() }
            if (primary.length >= 2) {
                var primaryResults = fetchGeocodingResults(primary, language)
                if (primaryResults.isEmpty()) {
                    val foldedPrimary = Formatters.foldForComparison(primary)
                    if (foldedPrimary.length >= 2 && foldedPrimary != primary.lowercase(Locale.ROOT)) {
                        primaryResults = fetchGeocodingResults(foldedPrimary, language)
                    }
                }
                if (primaryResults.isNotEmpty()) {
                    if (qualifiers.isNotEmpty()) {
                        val allMatched = primaryResults.filter { city ->
                            val hay = Formatters.foldForComparison(
                                "${city.region} ${city.country} ${city.countryCode}",
                            )
                            qualifiers.all { it in hay }
                        }
                        if (allMatched.isNotEmpty()) return@withContext allMatched
                        val anyMatched = primaryResults.filter { city ->
                            val hay = Formatters.foldForComparison(
                                "${city.region} ${city.country} ${city.countryCode}",
                            )
                            qualifiers.any { it in hay }
                        }
                        if (anyMatched.isNotEmpty()) return@withContext anyMatched
                    }
                    return@withContext primaryResults
                }
            }
        }

        // Diacritic-folded fallback when accented input returned zero hits.
        val folded = Formatters.foldForComparison(sanitized)
        if (folded.length >= 2 && folded != sanitized.lowercase(Locale.ROOT)) {
            return@withContext fetchGeocodingResults(folded, language)
        }
        emptyList()
    }

    private suspend fun fetchGeocodingResults(query: String, language: String): List<City> {
        val url = ForecastEndpoints.geocodingUrl(query, language)
        val host = hostKey(url)
        val nowMillis = System.currentTimeMillis()
        val cooldownUntil = rateLimitedUntilByHost[host]
        if (cooldownUntil != null && nowMillis < cooldownUntil) {
            throw HttpStatusException(429, "HTTP 429")
        }
        val body = try {
            executeGet(
                url = url,
                allowlist = HostAllowlist.OPEN_METEO_GEOCODING,
                acceptHeader = "application/json",
            )
        } catch (e: HttpStatusException) {
            if (e.code == 429 || (e.code == 503 && !e.retryAfterHeader.isNullOrBlank())) {
                recordRateLimit(host, e.retryAfterHeader, nowMillis)
            }
            throw e
        }
        rateLimitedUntilByHost.remove(host)
        return ForecastParsers.parseOpenMeteoGeocoding(body)
    }

    /**
     * Fetches past observed hourly actuals (`past_days=3&forecast_days=1`) for [AccuracyEngine.verify].
     */
    suspend fun fetchObservations(
        latitude: Double,
        longitude: Double,
    ): List<HourlyObservation> = withContext(Dispatchers.IO) {
        if (!isValidCoordinate(latitude, longitude)) return@withContext emptyList()
        val url = ForecastEndpoints.observationsUrl(latitude, longitude)
        val host = hostKey(url)
        val nowMillis = System.currentTimeMillis()
        val cooldownUntil = rateLimitedUntilByHost[host]
        if (cooldownUntil != null && nowMillis < cooldownUntil) {
            return@withContext emptyList()
        }
        val body = try {
            executeGet(
                url = url,
                allowlist = HostAllowlist.OPEN_METEO_FORECAST,
                acceptHeader = "application/json",
            )
        } catch (e: HttpStatusException) {
            if (e.code == 429 || (e.code == 503 && !e.retryAfterHeader.isNullOrBlank())) {
                recordRateLimit(host, e.retryAfterHeader, nowMillis)
            }
            throw e
        }
        rateLimitedUntilByHost.remove(host)
        ForecastParsers.parseOpenMeteoObservations(body)
    }

    /**
     * Fetches the RainViewer live radar manifest (`weather-maps.json`).
     */
    suspend fun fetchRadarManifest(): RadarManifest = withContext(Dispatchers.IO) {
        val url = ForecastEndpoints.RAINVIEWER_MANIFEST_URL
        val host = hostKey(url)
        val nowMillis = System.currentTimeMillis()
        val cooldownUntil = rateLimitedUntilByHost[host]
        if (cooldownUntil != null && nowMillis < cooldownUntil) {
            throw HttpStatusException(429, "HTTP 429")
        }
        val body = try {
            executeGet(
                url = url,
                allowlist = HostAllowlist.RAINVIEWER,
                acceptHeader = "application/json",
                maxBytes = MAX_MANIFEST_RESPONSE_BYTES,
            )
        } catch (e: HttpStatusException) {
            if (e.code == 429 || (e.code == 503 && !e.retryAfterHeader.isNullOrBlank())) {
                recordRateLimit(host, e.retryAfterHeader, nowMillis)
            }
            throw e
        }
        rateLimitedUntilByHost.remove(host)
        ForecastParsers.parseRainViewerManifest(body)
    }

    /**
     * Fetches optional lightweight Open-Meteo Air Quality & Pollen hourly data (3 days).
     * Returns `null` on transient failure so air quality never blocks core forecasts.
     */
    suspend fun fetchAirQuality(
        city: City,
        nowMillis: Long = System.currentTimeMillis(),
    ): AirQualityForecast? = withContext(Dispatchers.IO) {
        if (!isValidCoordinate(city.latitude, city.longitude)) return@withContext null
        val url = ForecastEndpoints.airQualityUrl(city.latitude, city.longitude)
        val host = hostKey(url)
        val cooldownUntil = rateLimitedUntilByHost[host]
        if (cooldownUntil != null && nowMillis < cooldownUntil) return@withContext null
        try {
            val body = executeGet(
                url = url,
                allowlist = HostAllowlist.OPEN_METEO_AIR_QUALITY,
                acceptHeader = "application/json",
            )
            rateLimitedUntilByHost.remove(host)
            ForecastParsers.parseOpenMeteoAirQuality(body, cityId = city.id, fetchedAtMillis = nowMillis)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: HttpStatusException) {
            if (e.code == 429 || (e.code == 503 && !e.retryAfterHeader.isNullOrBlank())) {
                recordRateLimit(host, e.retryAfterHeader, nowMillis)
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fetches official meteorological warnings for supported regions (NOAA NWS in US, MET Norway
     * MetAlerts in NO, Bright Sky DWD in DE). Returns `null` immediately with zero network I/O
     * outside covered regions or on transient failures.
     */
    suspend fun fetchOfficialWarnings(
        city: City,
        nowMillis: Long = System.currentTimeMillis(),
    ): OfficialWarningsCache? = withContext(Dispatchers.IO) {
        if (!isValidCoordinate(city.latitude, city.longitude)) return@withContext null
        val endpoint = ForecastEndpoints.officialWarningsEndpoint(city) ?: return@withContext null
        val host = hostKey(endpoint.url)
        val cooldownUntil = rateLimitedUntilByHost[host]
        if (cooldownUntil != null && nowMillis < cooldownUntil) return@withContext null
        val accept = when (endpoint.provider) {
            OfficialWarningProvider.NWS -> "application/geo+json, application/json;q=0.9"
            else -> "application/json"
        }
        val allowlist = when (endpoint.provider) {
            OfficialWarningProvider.NWS -> HostAllowlist.NWS_ALERTS
            OfficialWarningProvider.MET_NORWAY -> HostAllowlist.MET_NORWAY
            OfficialWarningProvider.BRIGHT_SKY_DWD -> HostAllowlist.BRIGHT_SKY_ALERTS
        }
        try {
            val body = executeGet(
                url = endpoint.url,
                allowlist = allowlist,
                acceptHeader = accept,
            )
            rateLimitedUntilByHost.remove(host)
            val warnings = when (endpoint.provider) {
                OfficialWarningProvider.NWS -> ForecastParsers.parseNwsWarnings(body, nowMillis)
                OfficialWarningProvider.MET_NORWAY -> ForecastParsers.parseMetNorwayAlerts(body, nowMillis)
                OfficialWarningProvider.BRIGHT_SKY_DWD -> ForecastParsers.parseBrightSkyAlerts(body, nowMillis)
            }
            OfficialWarningsCache(
                cityId = city.id,
                fetchedAtMillis = nowMillis,
                warnings = warnings,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: HttpStatusException) {
            if (e.code == 429 || (e.code == 503 && !e.retryAfterHeader.isNullOrBlank())) {
                recordRateLimit(host, e.retryAfterHeader, nowMillis)
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun executeGet(
        url: String,
        allowlist: HostAllowlist,
        acceptHeader: String? = null,
        maxBytes: Long = DEFAULT_MAX_RESPONSE_BYTES,
    ): String {
        val headers = if (!acceptHeader.isNullOrBlank()) {
            mapOf("Accept" to acceptHeader)
        } else {
            emptyMap()
        }
        return retryPolicy.execute {
            ValidatedHttp.getString(
                client = safeHttpClient,
                url = url,
                allowlist = allowlist,
                redirectAllowlist = allowlist,
                headers = headers,
                maxBytes = maxBytes,
            )
        }
    }

    private fun allowlistForModel(model: WeatherModel): HostAllowlist = when (model) {
        WeatherModel.MET_NORWAY -> HostAllowlist.MET_NORWAY
        WeatherModel.AEMET -> HostAllowlist.AEMET_OPENDATA
        else -> HostAllowlist.OPEN_METEO_FORECAST
    }

    private fun hostKey(url: String): String =
        runCatching { url.toHttpUrl().host.lowercase(Locale.ROOT) }.getOrDefault(url)

    private fun recordRateLimit(host: String, retryAfterHeader: String?, nowMillis: Long) {
        val clamped = RetryAfterParser.resolveCooldownMillis(
            header = retryAfterHeader,
            nowMillis = nowMillis,
            defaultMillis = DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS,
            minMillis = MIN_RATE_LIMIT_COOLDOWN_MILLIS,
            maxMillis = MAX_RATE_LIMIT_COOLDOWN_MILLIS,
        )
        val until = nowMillis + clamped
        rateLimitedUntilByHost.compute(host) { _, prev ->
            if (prev != null && prev > until) prev else until
        }
    }

    companion object {
        internal const val DEFAULT_MAX_RESPONSE_BYTES: Long = 4L * 1024L * 1024L
        internal const val MAX_MANIFEST_RESPONSE_BYTES: Long = 1L * 1024L * 1024L
        internal const val DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS: Long = 60_000L
        internal const val MIN_RATE_LIMIT_COOLDOWN_MILLIS: Long = 15_000L
        internal const val MAX_RATE_LIMIT_COOLDOWN_MILLIS: Long = 10L * 60_000L

        internal fun isValidCoordinate(latitude: Double, longitude: Double): Boolean =
            latitude.isFinite() && longitude.isFinite() &&
                latitude in -90.0..90.0 && longitude in -180.0..180.0
    }
}

internal class HttpStatusException(
    val code: Int,
    message: String,
    val retryAfterHeader: String? = null,
) : IOException(message)

internal fun ResponseBody.readBoundedBytes(maxBytes: Long): ByteArray {
    val declaredLength = contentLength()
    if (declaredLength > maxBytes) {
        throw IOException("Response exceeded $maxBytes bytes ($declaredLength)")
    }
    val initialCapacity = declaredLength.takeIf { it in 1L..65_536L }?.toInt() ?: 4096
    val out = ByteArrayOutputStream(initialCapacity)
    val buffer = ByteArray(8192)
    var total = 0L
    byteStream().use { input ->
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("Response exceeded $maxBytes bytes")
            }
            out.write(buffer, 0, read)
        }
    }
    return out.toByteArray()
}

enum class OfficialWarningProvider {
    NWS,
    MET_NORWAY,
    BRIGHT_SKY_DWD,
}

data class OfficialWarningEndpoint(
    val provider: OfficialWarningProvider,
    val url: String,
)

/**
 * Canonical URL builders for Open-Meteo, MET Norway, Open-Meteo Geocoding, RainViewer,
 * and regional official meteorological warning feeds.
 */
object ForecastEndpoints {
    const val OPEN_METEO_FORECAST_URL: String = "https://api.open-meteo.com/v1/forecast"
    const val OPEN_METEO_AIR_QUALITY_URL: String = "https://air-quality-api.open-meteo.com/v1/air-quality"
    const val OPEN_METEO_GEOCODING_URL: String = "https://geocoding-api.open-meteo.com/v1/search"
    const val MET_NORWAY_COMPACT_URL: String = "https://api.met.no/weatherapi/locationforecast/2.0/compact"
    const val MET_NORWAY_ALERTS_URL: String = "https://api.met.no/weatherapi/metalerts/2.0/current.json"
    const val NWS_ALERTS_URL: String = "https://api.weather.gov/alerts/active"
    const val BRIGHT_SKY_ALERTS_URL: String = "https://api.brightsky.dev/alerts"
    const val RAINVIEWER_MANIFEST_URL: String = "https://api.rainviewer.com/public/weather-maps.json"

    private const val OPEN_METEO_HOURLY_FIELDS =
        "temperature_2m,apparent_temperature,dew_point_2m,precipitation,precipitation_probability," +
            "wind_speed_10m,wind_gusts_10m,wind_direction_10m,cloud_cover," +
            "relative_humidity_2m,pressure_msl,uv_index,weather_code"

    private const val OPEN_METEO_AIR_QUALITY_FIELDS =
        "european_aqi,us_aqi,pm2_5,pm10,ozone," +
            "alder_pollen,birch_pollen,grass_pollen,mugwort_pollen,olive_pollen,ragweed_pollen"

    private const val OBSERVATION_HOURLY_FIELDS =
        "temperature_2m,precipitation,wind_speed_10m"

    /** Rounds coordinates to 4 decimal places (~11 m) as required by MET Norway TOS and for cache stability. */
    fun formatCoord(value: Double): String {
        if (!value.isFinite()) return "0.0000"
        val rounded = round(value * 10_000.0) / 10_000.0
        val normalized = if (rounded == 0.0) 0.0 else rounded
        return String.format(Locale.US, "%.4f", normalized)
    }

    fun forecastUrl(model: WeatherModel, latitude: Double, longitude: Double): String {
        val openMeteoId = model.openMeteoId
        return if (openMeteoId != null) {
            openMeteoUrl(openMeteoId, latitude, longitude)
        } else {
            metNorwayUrl(latitude, longitude)
        }
    }

    /** Requests 8 UTC days (matching macOS `DailyOutlook.daysAfterToday + 2`) so eastern timezones never lose Day 7. */
    fun openMeteoUrl(modelId: String, latitude: Double, longitude: Double, forecastDays: Int = 8): String {
        return OPEN_METEO_FORECAST_URL.toHttpUrl().newBuilder()
            .addQueryParameter("latitude", formatCoord(latitude))
            .addQueryParameter("longitude", formatCoord(longitude))
            .addQueryParameter("hourly", OPEN_METEO_HOURLY_FIELDS)
            .addQueryParameter("models", modelId)
            .addQueryParameter("forecast_days", forecastDays.coerceIn(1, 16).toString())
            .addQueryParameter("wind_speed_unit", "ms")
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "GMT")
            .build()
            .toString()
    }

    fun metNorwayUrl(latitude: Double, longitude: Double): String {
        return MET_NORWAY_COMPACT_URL.toHttpUrl().newBuilder()
            .addQueryParameter("lat", formatCoord(latitude))
            .addQueryParameter("lon", formatCoord(longitude))
            .build()
            .toString()
    }

    /** Fetches 3 past days (72h+) to match `AccuracyEngine.MAX_PENDING_AGE_MILLIS` (72h). */
    fun observationsUrl(latitude: Double, longitude: Double): String {
        return OPEN_METEO_FORECAST_URL.toHttpUrl().newBuilder()
            .addQueryParameter("latitude", formatCoord(latitude))
            .addQueryParameter("longitude", formatCoord(longitude))
            .addQueryParameter("hourly", OBSERVATION_HOURLY_FIELDS)
            .addQueryParameter("past_days", "3")
            .addQueryParameter("forecast_days", "1")
            .addQueryParameter("wind_speed_unit", "ms")
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "GMT")
            .build()
            .toString()
    }

    private const val MAX_GEOCODING_QUERY_LENGTH = 100

    /**
     * Normalizes a user-typed city search query: strips ISO control and zero-width characters,
     * collapses internal whitespace, normalizes to Unicode NFC, and enforces a safe max length.
     */
    fun sanitizeGeocodingQuery(raw: String): String {
        val cleaned = buildString(raw.length.coerceAtMost(MAX_GEOCODING_QUERY_LENGTH * 2)) {
            var lastWasSpace = true
            for (ch in raw) {
                if (Character.isISOControl(ch) || ch == '\u200B' || ch == '\u200C' || ch == '\u200D' || ch == '\uFEFF') {
                    if (!lastWasSpace && (ch == '\n' || ch == '\r' || ch == '\t')) {
                        append(' ')
                        lastWasSpace = true
                    }
                    continue
                }
                if (ch.isWhitespace() || Character.isSpaceChar(ch)) {
                    if (!lastWasSpace) {
                        append(' ')
                        lastWasSpace = true
                    }
                } else {
                    append(ch)
                    lastWasSpace = false
                }
            }
        }.trim()
        if (cleaned.isEmpty()) return ""
        val nfc = Normalizer.normalize(cleaned, Normalizer.Form.NFC)
        return if (nfc.length <= MAX_GEOCODING_QUERY_LENGTH) nfc else nfc.take(MAX_GEOCODING_QUERY_LENGTH).trim()
    }

    fun geocodingUrl(query: String, language: String = "en", count: Int = 12): String {
        val cleanQuery = sanitizeGeocodingQuery(query)
        val cleanLang = language.trim().lowercase(Locale.ROOT).takeIf { it.length in 2..8 } ?: "en"
        return OPEN_METEO_GEOCODING_URL.toHttpUrl().newBuilder()
            .addQueryParameter("name", cleanQuery)
            .addQueryParameter("count", count.coerceIn(1, 20).toString())
            .addQueryParameter("language", cleanLang)
            .addQueryParameter("format", "json")
            .build()
            .toString()
    }

    fun airQualityUrl(latitude: Double, longitude: Double, forecastDays: Int = 3): String {
        return OPEN_METEO_AIR_QUALITY_URL.toHttpUrl().newBuilder()
            .addQueryParameter("latitude", formatCoord(latitude))
            .addQueryParameter("longitude", formatCoord(longitude))
            .addQueryParameter("hourly", OPEN_METEO_AIR_QUALITY_FIELDS)
            .addQueryParameter("forecast_days", forecastDays.coerceIn(1, 5).toString())
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "GMT")
            .build()
            .toString()
    }

    /**
     * Resolves an official regional warning endpoint for [city] based on its ISO country code,
     * returning `null` outside covered countries so zero unneeded requests are made.
     */
    fun officialWarningsEndpoint(city: City): OfficialWarningEndpoint? {
        val code = city.countryCode.trim().uppercase(Locale.ROOT)
        return when (code) {
            "US", "PR", "VI", "GU", "AS", "MP" -> OfficialWarningEndpoint(
                provider = OfficialWarningProvider.NWS,
                url = NWS_ALERTS_URL.toHttpUrl().newBuilder()
                    .addQueryParameter("point", "${formatCoord(city.latitude)},${formatCoord(city.longitude)}")
                    .build()
                    .toString(),
            )
            "NO", "SJ" -> OfficialWarningEndpoint(
                provider = OfficialWarningProvider.MET_NORWAY,
                url = MET_NORWAY_ALERTS_URL.toHttpUrl().newBuilder()
                    .addQueryParameter("lat", formatCoord(city.latitude))
                    .addQueryParameter("lon", formatCoord(city.longitude))
                    .build()
                    .toString(),
            )
            "DE" -> OfficialWarningEndpoint(
                provider = OfficialWarningProvider.BRIGHT_SKY_DWD,
                url = BRIGHT_SKY_ALERTS_URL.toHttpUrl().newBuilder()
                    .addQueryParameter("lat", formatCoord(city.latitude))
                    .addQueryParameter("lon", formatCoord(city.longitude))
                    .build()
                    .toString(),
            )
            else -> null
        }
    }
}

/**
 * Pure, reflection-free JSON parsers for Open-Meteo, MET Norway, Open-Meteo Geocoding,
 * and RainViewer. Safe on Android API 24+ (no `java.time` usage).
 */
object ForecastParsers {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        allowSpecialFloatingPointValues = true
    }

    // MARK: - Open-Meteo Forecast & Observations

    @Serializable
    private data class OpenMeteoResponseDto(
        val hourly: OpenMeteoHourlyDto? = null,
        val error: Boolean? = null,
        val reason: String? = null,
    )

    @Serializable
    private data class OpenMeteoHourlyDto(
        val time: List<Long> = emptyList(),
        @SerialName("temperature_2m") val temperature2m: List<Double?>? = null,
        @SerialName("apparent_temperature") val apparentTemperature: List<Double?>? = null,
        @SerialName("dew_point_2m") val dewPoint2m: List<Double?>? = null,
        @SerialName("precipitation") val precipitation: List<Double?>? = null,
        @SerialName("precipitation_probability") val precipitationProbability: List<Double?>? = null,
        @SerialName("wind_speed_10m") val windSpeed10m: List<Double?>? = null,
        @SerialName("wind_gusts_10m") val windGusts10m: List<Double?>? = null,
        @SerialName("wind_direction_10m") val windDirection10m: List<Double?>? = null,
        @SerialName("cloud_cover") val cloudCover: List<Double?>? = null,
        @SerialName("relative_humidity_2m") val relativeHumidity2m: List<Double?>? = null,
        @SerialName("pressure_msl") val pressureMsl: List<Double?>? = null,
        @SerialName("surface_pressure") val surfacePressure: List<Double?>? = null,
        @SerialName("uv_index") val uvIndex: List<Double?>? = null,
        @SerialName("weather_code") val weatherCode: List<Int?>? = null,
    )

    fun parseOpenMeteoForecast(
        jsonText: String,
        model: WeatherModel,
        fetchedAtMillis: Long,
    ): ModelForecast {
        val dto = try {
            json.decodeFromString(OpenMeteoResponseDto.serializer(), jsonText)
        } catch (e: Exception) {
            return ModelForecast(
                model = model,
                fetchedAtMillis = fetchedAtMillis,
                points = emptyList(),
                error = "Invalid forecast response",
            )
        }
        if (dto.error == true) {
            return ModelForecast(
                model = model,
                fetchedAtMillis = fetchedAtMillis,
                points = emptyList(),
                error = SecretRedactor.sanitizeErrorMessage(dto.reason, fallback = "Forecast unavailable"),
            )
        }
        val hourly = dto.hourly
        if (hourly == null || hourly.time.isEmpty()) {
            return ModelForecast(
                model = model,
                fetchedAtMillis = fetchedAtMillis,
                points = emptyList(),
                error = "No forecast data",
            )
        }

        val times = hourly.time
        val rawPoints = ArrayList<ForecastPoint>(times.size)
        times.forEachIndexed { i, epochSeconds ->
            val epochMillis = epochSeconds * 1000L
            // Open-Meteo reports precipitation for the preceding hour; index + 1 is rain falling during [t, t + 1h)
            // when the next timestamp is strictly 1 hour ahead.
            val nextEpochSeconds = times.getOrNull(i + 1)
            val hasNextHourSlot = nextEpochSeconds != null && (nextEpochSeconds - epochSeconds) == 3_600L
            val precip = if (hasNextHourSlot) hourly.precipitation.atNonNegative(i + 1) else null
            val prob = if (hasNextHourSlot) hourly.precipitationProbability.atPct(i + 1) else null
            val tempC = hourly.temperature2m.atFinite(i)
            val humidityPct = hourly.relativeHumidity2m.atPct(i)
            val dewPointC = hourly.dewPoint2m.atFinite(i)
                ?: if (tempC != null && humidityPct != null) {
                    io.github.brunoalumn.skysplit.core.engine.SolarCalculator.dewPointFromHumidity(tempC, humidityPct)
                        ?.takeIf { it.isFinite() }
                } else {
                    null
                }
            rawPoints.add(
                ForecastPoint(
                    epochMillis = epochMillis,
                    temperatureC = tempC,
                    apparentTemperatureC = hourly.apparentTemperature.atFinite(i),
                    dewPointC = dewPointC,
                    windSpeedMs = hourly.windSpeed10m.atNonNegative(i),
                    windGustsMs = hourly.windGusts10m.atNonNegative(i),
                    windDirectionDeg = hourly.windDirection10m.atBearing(i),
                    precipitationMm = precip,
                    precipitationProbabilityPct = prob,
                    cloudCoverPct = hourly.cloudCover.atPct(i),
                    humidityPct = humidityPct,
                    pressureHpa = (hourly.pressureMsl.atFinite(i) ?: hourly.surfacePressure.atFinite(i))
                        ?.takeIf { it in 800.0..1100.0 },
                    uvIndex = hourly.uvIndex.atNonNegative(i),
                    weatherCode = hourly.weatherCode.atInt(i),
                ),
            )
        }

        val withSteps = restoreSpreadPrecipitationSteps(rawPoints, model.stepHours)
        val trimmed = trimTrailingEmptyPoints(withSteps)
        if (trimmed.isEmpty()) {
            return ModelForecast(
                model = model,
                fetchedAtMillis = fetchedAtMillis,
                points = emptyList(),
                error = "No forecast data",
            )
        }
        return ModelForecast(
            model = model,
            fetchedAtMillis = fetchedAtMillis,
            points = trimmed,
            error = null,
        )
    }

    fun parseOpenMeteoObservations(jsonText: String): List<HourlyObservation> {
        val dto = try {
            json.decodeFromString(OpenMeteoResponseDto.serializer(), jsonText)
        } catch (_: Exception) {
            return emptyList()
        }
        if (dto.error == true) return emptyList()
        val hourly = dto.hourly ?: return emptyList()
        val times = hourly.time
        val result = ArrayList<HourlyObservation>(times.size)
        times.forEachIndexed { i, epochSeconds ->
            val temp = hourly.temperature2m.atFinite(i)
            val wind = hourly.windSpeed10m.atNonNegative(i)
            val nextEpochSeconds = times.getOrNull(i + 1)
            val hasNextHourSlot = nextEpochSeconds != null && (nextEpochSeconds - epochSeconds) == 3_600L
            val precip = if (hasNextHourSlot) hourly.precipitation.atNonNegative(i + 1) else null
            if (temp != null || wind != null || precip != null) {
                result.add(
                    HourlyObservation(
                        epochMillis = epochSeconds * 1000L,
                        temperatureC = temp,
                        windSpeedMs = wind,
                        precipitationMm = precip,
                    ),
                )
            }
        }
        return result
    }

    /**
     * Restores 3-hour precipitation step totals for models whose Open-Meteo output spreads a
     * 3-hour accumulation evenly across 3 hourly slots (such as ECMWF IFS).
     */
    private fun restoreSpreadPrecipitationSteps(
        points: List<ForecastPoint>,
        modelStepHours: Int,
    ): List<ForecastPoint> {
        val spread = 3
        val blockMillis = spread * ForecastAligner.HOUR_MILLIS
        val byBlock = HashMap<Long, MutableList<Int>>()
        for (i in points.indices) {
            val block = points[i].epochMillis.floorDiv(blockMillis)
            byBlock.getOrPut(block) { ArrayList(spread) }.add(i)
        }

        val blockTotals = HashMap<Long, Double>()
        for ((block, indices) in byBlock) {
            if (indices.size != spread) continue
            var allHourly = true
            var allPresent = true
            var firstAmount = 0.0
            var uniformNonZero = true
            var sum = 0.0
            for (k in indices.indices) {
                val pt = points[indices[k]]
                if (pt.precipitationStepHours != 1) {
                    allHourly = false
                    break
                }
                val amt = pt.precipitationMm
                if (amt == null) {
                    allPresent = false
                    break
                }
                if (k == 0) {
                    firstAmount = amt
                    if (amt <= 0.0) uniformNonZero = false
                } else if (abs(amt - firstAmount) > 1e-6) {
                    uniformNonZero = false
                }
                sum += amt
            }
            if (!allHourly || !allPresent) continue
            if (modelStepHours == spread || uniformNonZero) {
                blockTotals[block] = round(sum * 20.0) / 20.0
            }
        }

        if (blockTotals.isEmpty()) return points
        return points.map { pt ->
            val block = pt.epochMillis.floorDiv(blockMillis)
            val total = blockTotals[block]
            if (total != null) {
                pt.copy(precipitationStepHours = spread, precipitationStepTotalMm = total)
            } else {
                pt
            }
        }
    }

    // MARK: - MET Norway Locationforecast 2.0 Compact

    @Serializable
    private data class MetNorwayResponseDto(
        val properties: MetNorwayPropertiesDto? = null,
    )

    @Serializable
    private data class MetNorwayPropertiesDto(
        val timeseries: List<MetNorwayStepDto> = emptyList(),
    )

    @Serializable
    private data class MetNorwayStepDto(
        val time: String = "",
        val data: MetNorwayDataDto? = null,
    )

    @Serializable
    private data class MetNorwayDataDto(
        val instant: MetNorwayInstantDto? = null,
        @SerialName("next_1_hours") val next1Hours: MetNorwayPeriodDto? = null,
        @SerialName("next_6_hours") val next6Hours: MetNorwayPeriodDto? = null,
        @SerialName("next_12_hours") val next12Hours: MetNorwayPeriodDto? = null,
    )

    @Serializable
    private data class MetNorwayInstantDto(
        val details: MetNorwayDetailsDto? = null,
    )

    @Serializable
    private data class MetNorwayPeriodDto(
        val summary: MetNorwaySummaryDto? = null,
        val details: MetNorwayDetailsDto? = null,
    )

    @Serializable
    private data class MetNorwaySummaryDto(
        @SerialName("symbol_code") val symbolCode: String? = null,
    )

    @Serializable
    private data class MetNorwayDetailsDto(
        @SerialName("air_temperature") val airTemperature: Double? = null,
        @SerialName("dew_point_temperature") val dewPointTemperature: Double? = null,
        @SerialName("air_pressure_at_sea_level") val airPressureAtSeaLevel: Double? = null,
        @SerialName("cloud_area_fraction") val cloudAreaFraction: Double? = null,
        @SerialName("relative_humidity") val relativeHumidity: Double? = null,
        @SerialName("ultraviolet_index_clear_sky") val uvIndexClearSky: Double? = null,
        @SerialName("wind_speed") val windSpeed: Double? = null,
        @SerialName("wind_speed_of_gust") val windSpeedOfGust: Double? = null,
        @SerialName("wind_from_direction") val windFromDirection: Double? = null,
        @SerialName("precipitation_amount") val precipitationAmount: Double? = null,
        @SerialName("probability_of_precipitation") val probabilityOfPrecipitation: Double? = null,
    )

    fun parseMetNorwayForecast(
        jsonText: String,
        fetchedAtMillis: Long,
    ): ModelForecast {
        val dto = try {
            json.decodeFromString(MetNorwayResponseDto.serializer(), jsonText)
        } catch (e: Exception) {
            return ModelForecast(
                model = WeatherModel.MET_NORWAY,
                fetchedAtMillis = fetchedAtMillis,
                points = emptyList(),
                error = "Invalid MET Norway response",
            )
        }
        val series = dto.properties?.timeseries.orEmpty()
        if (series.isEmpty()) {
            return ModelForecast(
                model = WeatherModel.MET_NORWAY,
                fetchedAtMillis = fetchedAtMillis,
                points = emptyList(),
                error = "No forecast data",
            )
        }

        val points = ArrayList<ForecastPoint>(series.size)
        for (step in series) {
            val epochMillis = parseIso8601UtcMillis(step.time) ?: continue
            val instant = step.data?.instant?.details
            val next1 = step.data?.next1Hours
            val next6 = step.data?.next6Hours
            val next12 = step.data?.next12Hours
            val period = next1 ?: next6
            val stepHours = when {
                next1 != null -> 1
                next6 != null -> 6
                else -> 1
            }
            val precip = period?.details?.precipitationAmount?.finiteNonNegative()
            val symbolCode = period?.summary?.symbolCode ?: next12?.summary?.symbolCode

            val tempC = instant?.airTemperature?.takeIf { it.isFinite() }
            val humidityPct = instant?.relativeHumidity?.finitePct()
            val dewPointC = instant?.dewPointTemperature?.takeIf { it.isFinite() }
                ?: if (tempC != null && humidityPct != null) {
                    io.github.brunoalumn.skysplit.core.engine.SolarCalculator.dewPointFromHumidity(tempC, humidityPct)
                        ?.takeIf { it.isFinite() }
                } else {
                    null
                }

            points.add(
                ForecastPoint(
                    epochMillis = epochMillis,
                    temperatureC = tempC,
                    dewPointC = dewPointC,
                    windSpeedMs = instant?.windSpeed?.finiteNonNegative(),
                    windGustsMs = instant?.windSpeedOfGust?.finiteNonNegative(),
                    windDirectionDeg = instant?.windFromDirection?.finiteBearing(),
                    precipitationMm = precip,
                    precipitationProbabilityPct = period?.details?.probabilityOfPrecipitation?.finitePct(),
                    cloudCoverPct = instant?.cloudAreaFraction?.finitePct(),
                    humidityPct = humidityPct,
                    pressureHpa = instant?.airPressureAtSeaLevel?.takeIf { it.isFinite() && it in 800.0..1100.0 },
                    uvIndex = instant?.uvIndexClearSky?.finiteNonNegative(),
                    weatherCode = mapMetNorwaySymbolToWmo(symbolCode),
                    precipitationStepHours = stepHours,
                    precipitationStepTotalMm = if (stepHours > 1) precip else null,
                ),
            )
        }

        points.sortBy { it.epochMillis }
        val trimmed = trimTrailingEmptyPoints(points)
        if (trimmed.isEmpty()) {
            return ModelForecast(
                model = WeatherModel.MET_NORWAY,
                fetchedAtMillis = fetchedAtMillis,
                points = emptyList(),
                error = "No forecast data",
            )
        }
        return ModelForecast(
            model = WeatherModel.MET_NORWAY,
            fetchedAtMillis = fetchedAtMillis,
            points = trimmed,
            error = null,
        )
    }

    /**
     * Parses ISO-8601 timestamps like `2026-12-24T12:00:00Z` or `2026-12-24T12:00:00+02:00`
     * without `java.time` (100% API 24 compatible).
     */
    internal fun parseIso8601UtcMillis(value: String): Long? {
        val text = value.trim()
        if (text.length < 19) return null
        val year = text.substring(0, 4).toIntOrNull() ?: return null
        if (text[4] != '-' || text[7] != '-' || (text[10] != 'T' && text[10] != 't') || text[13] != ':' || text[16] != ':') {
            return null
        }
        val month = text.substring(5, 7).toIntOrNull() ?: return null
        val day = text.substring(8, 10).toIntOrNull() ?: return null
        val hour = text.substring(11, 13).toIntOrNull() ?: return null
        val minute = text.substring(14, 16).toIntOrNull() ?: return null
        val second = text.substring(17, 19).toIntOrNull() ?: return null
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) {
            return null
        }

        var idx = 19
        var millis = 0
        if (idx < text.length && text[idx] == '.') {
            idx++
            val fracStart = idx
            while (idx < text.length && text[idx] in '0'..'9') idx++
            val frac = text.substring(fracStart, idx)
            if (frac.isNotEmpty()) {
                val padded = (frac + "000").substring(0, 3)
                millis = padded.toIntOrNull() ?: 0
            }
        }

        var offsetMillis = 0L
        if (idx < text.length) {
            val tzChar = text[idx]
            when (tzChar) {
                'Z', 'z' -> {
                    if (idx != text.lastIndex) return null
                    offsetMillis = 0L
                }
                '+', '-' -> {
                    val sign = if (tzChar == '+') 1L else -1L
                    val tzRest = text.substring(idx + 1)
                    val tzHour: Int
                    val tzMin: Int
                    when {
                        tzRest.length == 2 && tzRest.all(Char::isDigit) -> {
                            tzHour = tzRest.toIntOrNull() ?: return null
                            tzMin = 0
                        }
                        tzRest.length == 4 && tzRest.all(Char::isDigit) -> {
                            tzHour = tzRest.substring(0, 2).toIntOrNull() ?: return null
                            tzMin = tzRest.substring(2, 4).toIntOrNull() ?: return null
                        }
                        tzRest.length == 5 && tzRest[2] == ':' -> {
                            tzHour = tzRest.substring(0, 2).toIntOrNull() ?: return null
                            tzMin = tzRest.substring(3, 5).toIntOrNull() ?: return null
                        }
                        else -> return null
                    }
                    if (tzHour !in 0..23 || tzMin !in 0..59) return null
                    offsetMillis = sign * (tzHour * 60L + tzMin) * 60_000L
                }
                else -> return null
            }
        }

        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            isLenient = false
            clear()
            set(year, month - 1, day, hour, minute, second)
            set(Calendar.MILLISECOND, millis)
        }
        return runCatching { cal.timeInMillis - offsetMillis }.getOrNull()
    }

    internal fun mapMetNorwaySymbolToWmo(symbolCode: String?): Int? {
        val code = symbolCode?.trim()?.lowercase(Locale.ROOT)?.substringBefore('_') ?: return null
        return when {
            "thunder" in code -> 95
            "snow" in code -> if ("heavy" in code) 75 else if ("light" in code) 71 else 73
            "sleet" in code -> 68
            "rainshowers" in code -> if ("heavy" in code) 82 else if ("light" in code) 80 else 81
            "rain" in code -> if ("heavy" in code) 65 else if ("light" in code) 61 else 63
            code == "fog" -> 45
            code == "cloudy" -> 3
            code == "partlycloudy" -> 2
            code == "fair" -> 1
            code == "clearsky" -> 0
            else -> null
        }
    }

    // MARK: - Open-Meteo Geocoding

    @Serializable
    private data class GeocodingResponseDto(
        val results: List<GeocodingPlaceDto>? = null,
        val error: Boolean? = null,
        val reason: String? = null,
    )

    @Serializable
    private data class GeocodingPlaceDto(
        val id: Long,
        val name: String,
        val latitude: Double,
        val longitude: Double,
        val country: String? = null,
        @SerialName("country_code") val countryCode: String? = null,
        val admin1: String? = null,
        val timezone: String? = null,
    )

    fun parseOpenMeteoGeocoding(jsonText: String): List<City> {
        val dto = runCatching {
            json.decodeFromString(GeocodingResponseDto.serializer(), jsonText)
        }.getOrNull() ?: return emptyList()
        if (dto.error == true) return emptyList()
        val raw = dto.results.orEmpty().mapNotNull { place ->
            val name = Normalizer.normalize(place.name.trim(), Normalizer.Form.NFC)
            if (name.isEmpty() || !ForecastClient.isValidCoordinate(place.latitude, place.longitude)) {
                return@mapNotNull null
            }
            val safeLat = if (place.latitude == 0.0) 0.0 else place.latitude
            val safeLon = if (place.longitude == 0.0) 0.0 else place.longitude
            val cleanTz = place.timezone?.trim()?.takeIf { tz ->
                tz.isNotEmpty() && isKnownTimeZoneId(tz)
            } ?: "UTC"
            val canonicalId = if (place.id > 0L) {
                "om:${place.id}"
            } else {
                String.format(Locale.US, "om:%.4f,%.4f", safeLat, safeLon)
            }
            City(
                id = canonicalId,
                name = name,
                region = Normalizer.normalize(place.admin1.orEmpty().trim(), Normalizer.Form.NFC),
                country = Normalizer.normalize(place.country.orEmpty().trim(), Normalizer.Form.NFC),
                countryCode = place.countryCode.orEmpty().trim().uppercase(Locale.ROOT),
                latitude = safeLat,
                longitude = safeLon,
                timeZoneId = cleanTz,
            )
        }
        return Formatters.disambiguateCities(raw).map { it.city }
    }

    private fun isKnownTimeZoneId(id: String): Boolean {
        if (id.equals("UTC", ignoreCase = true) || id.equals("GMT", ignoreCase = true)) return true
        val resolved = TimeZone.getTimeZone(id)
        return resolved.id.equals(id, ignoreCase = true) || id.startsWith("GMT+", ignoreCase = true) || id.startsWith("GMT-", ignoreCase = true)
    }

    // MARK: - Open-Meteo Air Quality & Pollen

    @Serializable
    private data class OpenMeteoAirQualityResponseDto(
        val hourly: OpenMeteoAirQualityHourlyDto? = null,
        val error: Boolean? = null,
        val reason: String? = null,
    )

    @Serializable
    private data class OpenMeteoAirQualityHourlyDto(
        val time: List<Long> = emptyList(),
        @SerialName("european_aqi") val europeanAqi: List<Double?>? = null,
        @SerialName("us_aqi") val usAqi: List<Double?>? = null,
        @SerialName("pm2_5") val pm25: List<Double?>? = null,
        @SerialName("pm10") val pm10: List<Double?>? = null,
        val ozone: List<Double?>? = null,
        @SerialName("alder_pollen") val alderPollen: List<Double?>? = null,
        @SerialName("birch_pollen") val birchPollen: List<Double?>? = null,
        @SerialName("grass_pollen") val grassPollen: List<Double?>? = null,
        @SerialName("mugwort_pollen") val mugwortPollen: List<Double?>? = null,
        @SerialName("olive_pollen") val olivePollen: List<Double?>? = null,
        @SerialName("ragweed_pollen") val ragweedPollen: List<Double?>? = null,
    )

    fun parseOpenMeteoAirQuality(
        jsonText: String,
        cityId: String,
        fetchedAtMillis: Long,
    ): AirQualityForecast? {
        val dto = runCatching {
            json.decodeFromString(OpenMeteoAirQualityResponseDto.serializer(), jsonText)
        }.getOrNull() ?: return null
        if (dto.error == true) return null
        val hourly = dto.hourly ?: return null
        if (hourly.time.isEmpty()) return null

        val points = ArrayList<AirQualityPoint>(hourly.time.size)
        hourly.time.forEachIndexed { i, epochSeconds ->
            val eu = hourly.europeanAqi.atNonNegative(i)?.let { round(it).toInt() }
            val us = hourly.usAqi.atNonNegative(i)?.let { round(it).toInt() }
            val pm25 = hourly.pm25.atNonNegative(i)
            val pm10 = hourly.pm10.atNonNegative(i)
            val ozone = hourly.ozone.atNonNegative(i)
            val alder = hourly.alderPollen.atNonNegative(i)
            val birch = hourly.birchPollen.atNonNegative(i)
            val grass = hourly.grassPollen.atNonNegative(i)
            val mugwort = hourly.mugwortPollen.atNonNegative(i)
            val olive = hourly.olivePollen.atNonNegative(i)
            val ragweed = hourly.ragweedPollen.atNonNegative(i)
            if (eu != null || us != null || pm25 != null || pm10 != null || ozone != null ||
                alder != null || birch != null || grass != null || mugwort != null || olive != null || ragweed != null
            ) {
                points.add(
                    AirQualityPoint(
                        epochMillis = epochSeconds * 1000L,
                        europeanAqi = eu,
                        usAqi = us,
                        pm25 = pm25,
                        pm10 = pm10,
                        ozone = ozone,
                        alderPollen = alder,
                        birchPollen = birch,
                        grassPollen = grass,
                        mugwortPollen = mugwort,
                        olivePollen = olive,
                        ragweedPollen = ragweed,
                    ),
                )
            }
        }
        if (points.isEmpty()) return null
        return AirQualityForecast(
            cityId = cityId,
            fetchedAtMillis = fetchedAtMillis,
            points = points,
        )
    }

    // MARK: - Official Meteorological Warnings (NWS, MET Norway MetAlerts, Bright Sky DWD)

    @Serializable
    private data class GeoJsonAlertsResponseDto(
        val features: List<GeoJsonAlertFeatureDto>? = null,
    )

    @Serializable
    private data class GeoJsonAlertFeatureDto(
        val id: String? = null,
        val properties: GeoJsonAlertPropsDto? = null,
    )

    @Serializable
    private data class GeoJsonAlertPropsDto(
        val id: String? = null,
        val status: String? = null,
        val event: String? = null,
        val eventAwarenessName: String? = null,
        val headline: String? = null,
        val description: String? = null,
        val instruction: String? = null,
        val severity: String? = null,
        val awarenessLevel: String? = null,
        @SerialName("awareness_level") val awarenessLevelSnake: String? = null,
        val senderName: String? = null,
        val onset: String? = null,
        val effective: String? = null,
        val expires: String? = null,
        val ends: String? = null,
        @SerialName("eventEndingTime") val eventEndingTime: String? = null,
    )

    @Serializable
    private data class BrightSkyAlertsResponseDto(
        val alerts: List<BrightSkyAlertDto>? = null,
    )

    @Serializable
    private data class BrightSkyAlertDto(
        val id: Long? = null,
        @SerialName("alert_id") val alertId: String? = null,
        val status: String? = null,
        val event: String? = null,
        @SerialName("event_en") val eventEn: String? = null,
        @SerialName("event_de") val eventDe: String? = null,
        @SerialName("headline_en") val headlineEn: String? = null,
        @SerialName("headline_de") val headlineDe: String? = null,
        @SerialName("description_en") val descriptionEn: String? = null,
        @SerialName("description_de") val descriptionDe: String? = null,
        val severity: String? = null,
        val onset: String? = null,
        val expires: String? = null,
    )

    fun parseNwsWarnings(jsonText: String, nowMillis: Long = System.currentTimeMillis()): List<WeatherAdvisory> {
        val dto = runCatching {
            json.decodeFromString(GeoJsonAlertsResponseDto.serializer(), jsonText)
        }.getOrNull() ?: return emptyList()

        return dto.features.orEmpty().mapNotNull { feature ->
            val p = feature.properties ?: return@mapNotNull null
            if (isNonActualAlertStatus(p.status)) {
                return@mapNotNull null
            }
            val severity = mapCapSeverity(p.severity) ?: return@mapNotNull null
            val title = p.event?.trim()?.takeIf { it.isNotEmpty() }
                ?: p.headline?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val onset = (p.onset ?: p.effective)?.let(::parseIso8601UtcMillis)
            val expires = (p.ends ?: p.expires)?.let(::parseIso8601UtcMillis)
            if (expires != null && expires <= nowMillis) return@mapNotNull null
            val summary = p.headline?.trim()?.takeIf { it.isNotEmpty() && !it.equals(title, ignoreCase = true) }
                ?: p.senderName?.trim()?.takeIf { it.isNotEmpty() }
                ?: "Official NWS advisory"
            val id = p.id?.takeIf { it.isNotBlank() } ?: feature.id?.takeIf { it.isNotBlank() } ?: "nws:$title:$onset"
            WeatherAdvisory(
                id = "nws:$id",
                kind = WeatherAdvisoryKind.OFFICIAL,
                severity = severity,
                title = title,
                summary = summary,
                description = listOfNotNull(p.description?.trim()?.takeIf { it.isNotEmpty() }, p.instruction?.trim()?.takeIf { it.isNotEmpty() })
                    .joinToString("\n\n")
                    .takeIf { it.isNotEmpty() },
                source = "NWS",
                onsetMillis = onset,
                expiresMillis = expires,
                isOfficial = true,
            )
        }.distinctBy { it.id }
    }

    fun parseMetNorwayAlerts(jsonText: String, nowMillis: Long = System.currentTimeMillis()): List<WeatherAdvisory> {
        val dto = runCatching {
            json.decodeFromString(GeoJsonAlertsResponseDto.serializer(), jsonText)
        }.getOrNull() ?: return emptyList()

        return dto.features.orEmpty().mapNotNull { feature ->
            val p = feature.properties ?: return@mapNotNull null
            if (isNonActualAlertStatus(p.status)) return@mapNotNull null
            val severity = mapCapSeverity(p.severity)
                ?: mapAwarenessLevel(p.awarenessLevel ?: p.awarenessLevelSnake)
                ?: return@mapNotNull null
            val title = p.eventAwarenessName?.trim()?.takeIf { it.isNotEmpty() }
                ?: p.event?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val expires = (p.eventEndingTime ?: p.expires)?.let(::parseIso8601UtcMillis)
            if (expires != null && expires <= nowMillis) return@mapNotNull null
            val onset = p.onset?.let(::parseIso8601UtcMillis)
            val summary = p.headline?.trim()?.takeIf { it.isNotEmpty() }
                ?: p.description?.trim()?.lineSequence()?.firstOrNull()?.take(140)
                ?: "Official MET Norway warning"
            val id = p.id?.takeIf { it.isNotBlank() } ?: feature.id?.takeIf { it.isNotBlank() } ?: "metno:$title:$onset"
            WeatherAdvisory(
                id = "metno:$id",
                kind = WeatherAdvisoryKind.OFFICIAL,
                severity = severity,
                title = title,
                summary = summary,
                description = p.description?.trim()?.takeIf { it.isNotEmpty() },
                source = "MET Norway",
                onsetMillis = onset,
                expiresMillis = expires,
                isOfficial = true,
            )
        }.distinctBy { it.id }
    }

    fun parseBrightSkyAlerts(jsonText: String, nowMillis: Long = System.currentTimeMillis()): List<WeatherAdvisory> {
        val dto = runCatching {
            json.decodeFromString(BrightSkyAlertsResponseDto.serializer(), jsonText)
        }.getOrNull() ?: return emptyList()

        return dto.alerts.orEmpty().mapNotNull { alert ->
            if (isNonActualAlertStatus(alert.status)) return@mapNotNull null
            val severity = mapCapSeverity(alert.severity) ?: return@mapNotNull null
            val title = alert.eventEn?.trim()?.takeIf { it.isNotEmpty() }
                ?: alert.eventDe?.trim()?.takeIf { it.isNotEmpty() }
                ?: alert.event?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val onset = alert.onset?.let(::parseIso8601UtcMillis)
            val expires = alert.expires?.let(::parseIso8601UtcMillis)
            if (expires != null && expires <= nowMillis) return@mapNotNull null
            val summary = alert.headlineEn?.trim()?.takeIf { it.isNotEmpty() }
                ?: alert.headlineDe?.trim()?.takeIf { it.isNotEmpty() }
                ?: "Official DWD warning"
            val desc = alert.descriptionEn?.trim()?.takeIf { it.isNotEmpty() }
                ?: alert.descriptionDe?.trim()?.takeIf { it.isNotEmpty() }
            val id = alert.alertId?.takeIf { it.isNotBlank() } ?: alert.id?.toString() ?: "$title:$onset"
            WeatherAdvisory(
                id = "dwd:$id",
                kind = WeatherAdvisoryKind.OFFICIAL,
                severity = severity,
                title = title,
                summary = summary,
                description = desc,
                source = "DWD",
                onsetMillis = onset,
                expiresMillis = expires,
                isOfficial = true,
            )
        }.distinctBy { it.id }
    }

    private fun isNonActualAlertStatus(status: String?): Boolean {
        val normalized = status?.trim()?.lowercase(Locale.ROOT) ?: return false
        return normalized == "test" || normalized == "draft" || normalized == "exercise" || normalized == "system"
    }

    private fun mapCapSeverity(raw: String?): WeatherAdvisorySeverity? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "extreme" -> WeatherAdvisorySeverity.EXTREME
        "severe" -> WeatherAdvisorySeverity.SEVERE
        "moderate" -> WeatherAdvisorySeverity.MODERATE
        else -> null
    }

    private fun mapAwarenessLevel(raw: String?): WeatherAdvisorySeverity? {
        val text = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
        return when {
            "red" in text || text.startsWith("4") -> WeatherAdvisorySeverity.EXTREME
            "orange" in text || text.startsWith("3") -> WeatherAdvisorySeverity.SEVERE
            "yellow" in text || text.startsWith("2") -> WeatherAdvisorySeverity.MODERATE
            else -> null
        }
    }

    // MARK: - RainViewer Manifest

    @Serializable
    private data class RainViewerManifestDto(
        val host: String? = null,
        val radar: RainViewerRadarDto? = null,
    )

    @Serializable
    private data class RainViewerRadarDto(
        val past: List<RainViewerFrameDto>? = null,
        val nowcast: List<RainViewerFrameDto>? = null,
    )

    @Serializable
    private data class RainViewerFrameDto(
        val time: Long,
        val path: String = "",
    )

    fun parseRainViewerManifest(jsonText: String): RadarManifest {
        val dto = try {
            json.decodeFromString(RainViewerManifestDto.serializer(), jsonText)
        } catch (e: Exception) {
            throw IOException("Invalid RainViewer manifest", e)
        }
        val host = dto.host?.trim().orEmpty()
        val parsedHost = try {
            ValidatedHttp.validateUrl(host, HostAllowlist.RAINVIEWER)
        } catch (e: RedirectSecurityException) {
            throw IOException("Invalid RainViewer host", e)
        }
        if (parsedHost.encodedQuery != null || parsedHost.fragment != null) {
            throw IOException("Invalid RainViewer host")
        }
        val past = dto.radar?.past.orEmpty()
            .filter { it.time > 0L && isSafeRainViewerPath(it.path) }
            .sortedBy { it.time }
            .distinctBy { it.time }
            .map { RadarFrame(epochSeconds = it.time, path = it.path, isForecast = false) }
        val latestPastTime = past.lastOrNull()?.epochSeconds
        val nowcast = dto.radar?.nowcast.orEmpty()
            .filter {
                it.time > 0L && isSafeRainViewerPath(it.path) &&
                    (latestPastTime == null || it.time > latestPastTime)
            }
            .sortedBy { it.time }
            .distinctBy { it.time }
            .map { RadarFrame(epochSeconds = it.time, path = it.path, isForecast = true) }
        val frames = past + nowcast
        if (frames.isEmpty()) {
            throw IOException("No radar frames available")
        }
        return RadarManifest(host = host.trimEnd('/'), frames = frames)
    }

    private fun isSafeRainViewerPath(path: String): Boolean =
        path.startsWith("/") && !path.contains("..") && !path.any { it.isWhitespace() }

    // MARK: - Helpers

    private fun trimTrailingEmptyPoints(points: List<ForecastPoint>): List<ForecastPoint> {
        var end = points.size
        while (end > 0) {
            val pt = points[end - 1]
            if (pt.temperatureC != null || pt.windSpeedMs != null) break
            end--
        }
        return if (end == points.size) points else points.subList(0, end)
    }

    private fun Double.finiteNonNegative(): Double? =
        if (isFinite() && this >= -1e-6) coerceAtLeast(0.0) else null

    private fun Double.finitePct(): Double? =
        if (isFinite()) coerceIn(0.0, 100.0) else null

    private fun Double.finiteBearing(): Double? =
        if (isFinite()) ((this % 360.0) + 360.0) % 360.0 else null

    private fun List<Double?>?.atFinite(index: Int): Double? {
        if (this == null || index < 0 || index >= size) return null
        val value = this[index] ?: return null
        return if (value.isFinite()) value else null
    }

    private fun List<Double?>?.atNonNegative(index: Int): Double? =
        atFinite(index)?.finiteNonNegative()

    private fun List<Double?>?.atPct(index: Int): Double? =
        atFinite(index)?.finitePct()

    private fun List<Double?>?.atBearing(index: Int): Double? =
        atFinite(index)?.finiteBearing()

    private fun List<Int?>?.atInt(index: Int): Int? {
        if (this == null || index < 0 || index >= size) return null
        return this[index]
    }
}
