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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.round

/**
 * Shared HTTP/2-pooled OkHttpClient with 15s connect/read timeouts, transparent gzip,
 * and the identification User-Agent required by MET Norway and OpenStreetMap.
 */
object SkysplitHttp {
    val USER_AGENT: String = "Skysplit/${BuildConfig.VERSION_NAME} (https://github.com/Bruno-Alumn/Skysplit)"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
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
) {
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
        return try {
            val body = executeGet(url)
            when (model) {
                WeatherModel.MET_NORWAY -> ForecastParsers.parseMetNorwayForecast(body, nowMillis)
                else -> ForecastParsers.parseOpenMeteoForecast(body, model, nowMillis)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: HttpStatusException) {
            val message = when (e.code) {
                429 -> "Rate limited"
                in 400..499 -> "Not available for this location"
                else -> "Server error (${e.code})"
            }
            ModelForecast(model = model, fetchedAtMillis = nowMillis, points = emptyList(), error = message)
        } catch (e: Exception) {
            ModelForecast(
                model = model,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = e.message?.takeIf { it.isNotBlank() } ?: "Network error",
            )
        }
    }

    /**
     * Searches cities via Open-Meteo Geocoding API and disambiguates near-duplicates.
     */
    suspend fun searchCities(
        query: String,
        language: String = Locale.getDefault().language.ifBlank { "en" },
    ): List<City> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()
        val url = ForecastEndpoints.geocodingUrl(trimmed, language)
        val body = executeGet(url)
        ForecastParsers.parseOpenMeteoGeocoding(body)
    }

    /**
     * Fetches past observed hourly actuals (`past_days=2&forecast_days=1`) for [AccuracyEngine.verify].
     */
    suspend fun fetchObservations(
        latitude: Double,
        longitude: Double,
    ): List<HourlyObservation> = withContext(Dispatchers.IO) {
        val url = ForecastEndpoints.observationsUrl(latitude, longitude)
        val body = executeGet(url)
        ForecastParsers.parseOpenMeteoObservations(body)
    }

    /**
     * Fetches the RainViewer live radar manifest (`weather-maps.json`).
     */
    suspend fun fetchRadarManifest(): RadarManifest = withContext(Dispatchers.IO) {
        val body = executeGet(ForecastEndpoints.RAINVIEWER_MANIFEST_URL)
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
        val url = ForecastEndpoints.airQualityUrl(city.latitude, city.longitude)
        try {
            val body = executeGet(url)
            ForecastParsers.parseOpenMeteoAirQuality(body, cityId = city.id, fetchedAtMillis = nowMillis)
        } catch (ce: CancellationException) {
            throw ce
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
        val endpoint = ForecastEndpoints.officialWarningsEndpoint(city) ?: return@withContext null
        try {
            val body = executeGet(endpoint.url)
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
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun executeGet(url: String): String {
        val request = Request.Builder()
            .url(url)
            .get()
            .build()
        return httpClient.newCall(request).awaitString()
    }
}

internal class HttpStatusException(
    val code: Int,
    message: String,
    val retryAfterHeader: String? = null,
) : IOException(message)

internal suspend fun Call.awaitString(): String = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            response.use { res ->
                val text = try {
                    res.body.string()
                } catch (e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                    return
                }
                if (!res.isSuccessful) {
                    if (cont.isActive) {
                        cont.resumeWithException(
                            HttpStatusException(res.code, "HTTP ${res.code}", res.header("Retry-After")),
                        )
                    }
                } else if (cont.isActive) {
                    cont.resume(text)
                }
            }
        }
    })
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

    fun openMeteoUrl(modelId: String, latitude: Double, longitude: Double, forecastDays: Int = 7): String {
        return OPEN_METEO_FORECAST_URL.toHttpUrl().newBuilder()
            .addQueryParameter("latitude", formatCoord(latitude))
            .addQueryParameter("longitude", formatCoord(longitude))
            .addQueryParameter("hourly", OPEN_METEO_HOURLY_FIELDS)
            .addQueryParameter("models", modelId)
            .addQueryParameter("forecast_days", forecastDays.toString())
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

    fun observationsUrl(latitude: Double, longitude: Double): String {
        return OPEN_METEO_FORECAST_URL.toHttpUrl().newBuilder()
            .addQueryParameter("latitude", formatCoord(latitude))
            .addQueryParameter("longitude", formatCoord(longitude))
            .addQueryParameter("hourly", OBSERVATION_HOURLY_FIELDS)
            .addQueryParameter("past_days", "2")
            .addQueryParameter("forecast_days", "1")
            .addQueryParameter("wind_speed_unit", "ms")
            .addQueryParameter("timeformat", "unixtime")
            .addQueryParameter("timezone", "GMT")
            .build()
            .toString()
    }

    fun geocodingUrl(query: String, language: String = "en", count: Int = 12): String {
        return OPEN_METEO_GEOCODING_URL.toHttpUrl().newBuilder()
            .addQueryParameter("name", query)
            .addQueryParameter("count", count.toString())
            .addQueryParameter("language", language)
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
                error = dto.reason?.takeIf { it.isNotBlank() } ?: "Forecast unavailable",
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

        val rawPoints = ArrayList<ForecastPoint>(hourly.time.size)
        hourly.time.forEachIndexed { i, epochSeconds ->
            val epochMillis = epochSeconds * 1000L
            // Open-Meteo reports precipitation for the preceding hour; index + 1 is rain falling during [t, t + 1h).
            val precip = hourly.precipitation.at(i + 1)
            val prob = hourly.precipitationProbability.at(i + 1)
            val tempC = hourly.temperature2m.at(i)
            val humidityPct = hourly.relativeHumidity2m.at(i)
            val dewPointC = hourly.dewPoint2m.at(i)
                ?: if (tempC != null && humidityPct != null) {
                    io.github.brunoalumn.skysplit.core.engine.SolarCalculator.dewPointFromHumidity(tempC, humidityPct)
                } else {
                    null
                }
            rawPoints.add(
                ForecastPoint(
                    epochMillis = epochMillis,
                    temperatureC = tempC,
                    apparentTemperatureC = hourly.apparentTemperature.at(i),
                    dewPointC = dewPointC,
                    windSpeedMs = hourly.windSpeed10m.at(i),
                    windGustsMs = hourly.windGusts10m.at(i),
                    windDirectionDeg = hourly.windDirection10m.at(i),
                    precipitationMm = precip,
                    precipitationProbabilityPct = prob,
                    cloudCoverPct = hourly.cloudCover.at(i),
                    humidityPct = humidityPct,
                    pressureHpa = hourly.pressureMsl.at(i) ?: hourly.surfacePressure.at(i),
                    uvIndex = hourly.uvIndex.at(i),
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
        val dto = json.decodeFromString(OpenMeteoResponseDto.serializer(), jsonText)
        if (dto.error == true) return emptyList()
        val hourly = dto.hourly ?: return emptyList()
        val result = ArrayList<HourlyObservation>(hourly.time.size)
        hourly.time.forEachIndexed { i, epochSeconds ->
            val temp = hourly.temperature2m.at(i)
            val wind = hourly.windSpeed10m.at(i)
            val precip = hourly.precipitation.at(i + 1)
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
                } else if (amt != firstAmount) {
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
        @SerialName("air_pressure_at_sea_level") val airPressureAtSeaLevel: Double? = null,
        @SerialName("cloud_area_fraction") val cloudAreaFraction: Double? = null,
        @SerialName("relative_humidity") val relativeHumidity: Double? = null,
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
            val period = next1 ?: next6
            val stepHours = if (next1 != null) 1 else 6
            val precip = period?.details?.precipitationAmount
            val symbolCode = period?.summary?.symbolCode

            val tempC = instant?.airTemperature
            val humidityPct = instant?.relativeHumidity
            val dewPointC = if (tempC != null && humidityPct != null) {
                io.github.brunoalumn.skysplit.core.engine.SolarCalculator.dewPointFromHumidity(tempC, humidityPct)
            } else {
                null
            }

            points.add(
                ForecastPoint(
                    epochMillis = epochMillis,
                    temperatureC = tempC,
                    dewPointC = dewPointC,
                    windSpeedMs = instant?.windSpeed,
                    windGustsMs = instant?.windSpeedOfGust,
                    windDirectionDeg = instant?.windFromDirection,
                    precipitationMm = precip,
                    precipitationProbabilityPct = period?.details?.probabilityOfPrecipitation,
                    cloudCoverPct = instant?.cloudAreaFraction,
                    humidityPct = humidityPct,
                    pressureHpa = instant?.airPressureAtSeaLevel,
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
                'Z', 'z' -> offsetMillis = 0L
                '+', '-' -> {
                    val sign = if (tzChar == '+') 1L else -1L
                    val tzRest = text.substring(idx + 1).replace(":", "")
                    if (tzRest.length != 4) return null
                    val tzHour = tzRest.substring(0, 2).toIntOrNull() ?: return null
                    val tzMin = tzRest.substring(2, 4).toIntOrNull() ?: return null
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
        val raw = dto.results.orEmpty().map { place ->
            City(
                id = "om:${place.id}",
                name = place.name.trim(),
                region = place.admin1.orEmpty().trim(),
                country = place.country.orEmpty().trim(),
                countryCode = place.countryCode.orEmpty().trim().uppercase(Locale.ROOT),
                latitude = place.latitude,
                longitude = place.longitude,
                timeZoneId = place.timezone?.takeIf { it.isNotBlank() } ?: "UTC",
            )
        }
        return Formatters.disambiguateCities(raw).map { it.city }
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
            val eu = hourly.europeanAqi.at(i)?.let { kotlin.math.round(it).toInt() }
            val us = hourly.usAqi.at(i)?.let { kotlin.math.round(it).toInt() }
            val pm25 = hourly.pm25.at(i)
            val pm10 = hourly.pm10.at(i)
            val ozone = hourly.ozone.at(i)
            val alder = hourly.alderPollen.at(i)
            val birch = hourly.birchPollen.at(i)
            val grass = hourly.grassPollen.at(i)
            val mugwort = hourly.mugwortPollen.at(i)
            val olive = hourly.olivePollen.at(i)
            val ragweed = hourly.ragweedPollen.at(i)
            if (eu != null || us != null || pm25 != null || ozone != null) {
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
            if (p.status.equals("Test", ignoreCase = true) || p.status.equals("Draft", ignoreCase = true)) {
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
        }
    }

    fun parseMetNorwayAlerts(jsonText: String, nowMillis: Long = System.currentTimeMillis()): List<WeatherAdvisory> {
        val dto = runCatching {
            json.decodeFromString(GeoJsonAlertsResponseDto.serializer(), jsonText)
        }.getOrNull() ?: return emptyList()

        return dto.features.orEmpty().mapNotNull { feature ->
            val p = feature.properties ?: return@mapNotNull null
            if (p.status.equals("Test", ignoreCase = true)) return@mapNotNull null
            val severity = mapCapSeverity(p.severity)
                ?: mapAwarenessLevel(p.awarenessLevel)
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
        }
    }

    fun parseBrightSkyAlerts(jsonText: String, nowMillis: Long = System.currentTimeMillis()): List<WeatherAdvisory> {
        val dto = runCatching {
            json.decodeFromString(BrightSkyAlertsResponseDto.serializer(), jsonText)
        }.getOrNull() ?: return emptyList()

        return dto.alerts.orEmpty().mapNotNull { alert ->
            if (alert.status.equals("test", ignoreCase = true)) return@mapNotNull null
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
        }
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
        val dto = json.decodeFromString(RainViewerManifestDto.serializer(), jsonText)
        val host = dto.host?.trim().orEmpty()
        if (!host.startsWith("https://", ignoreCase = true)) {
            throw IOException("Invalid RainViewer host")
        }
        val past = dto.radar?.past.orEmpty()
            .filter { it.path.startsWith("/") }
            .sortedBy { it.time }
            .distinctBy { it.time }
            .map { RadarFrame(epochSeconds = it.time, path = it.path, isForecast = false) }
        val latestPastTime = past.lastOrNull()?.epochSeconds
        val nowcast = dto.radar?.nowcast.orEmpty()
            .filter { it.path.startsWith("/") && (latestPastTime == null || it.time > latestPastTime) }
            .sortedBy { it.time }
            .distinctBy { it.time }
            .map { RadarFrame(epochSeconds = it.time, path = it.path, isForecast = true) }
        val frames = past + nowcast
        if (frames.isEmpty()) {
            throw IOException("No radar frames available")
        }
        return RadarManifest(host = host.trimEnd('/'), frames = frames)
    }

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

    private fun List<Double?>?.at(index: Int): Double? {
        if (this == null || index < 0 || index >= size) return null
        return this[index]
    }

    private fun List<Int?>?.atInt(index: Int): Int? {
        if (this == null || index < 0 || index >= size) return null
        return this[index]
    }
}
