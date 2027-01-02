package io.github.brunoalumn.skysplit.data.sync

import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.AirQualityMetrics
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.SevereWeatherEngine
import io.github.brunoalumn.skysplit.core.engine.SolarCalculator
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.AccuracySummary
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AirQualityForecast
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.sync.SyncAccuracyCity
import io.github.brunoalumn.skysplit.core.sync.TailscaleNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Calendar
import java.util.Collections
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.round

/**
 * Strict network access policy for [HomeAssistantApiServer].
 *
 * Permits ONLY:
 * - Loopback: `127.0.0.0/8`, `::1`
 * - Tailscale: `100.64.0.0/10`, `fd7a:115c:a1e0::/48`
 * - Private LAN: `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `fc00::/7`, `fe80::/10`
 *
 * Unwraps IPv4-mapped IPv6 addresses (`::ffff:a.b.c.d`) and rejects every public, unspecified,
 * or multicast client IP with HTTP `403 Forbidden`.
 */
object HomeAssistantIpPolicy {
    fun isAllowedInetAddress(address: InetAddress?): Boolean {
        val raw = address?.address ?: return false
        return when (raw.size) {
            4 -> isAllowedIpv4Bytes(
                raw[0].toInt() and 0xFF,
                raw[1].toInt() and 0xFF,
                raw[2].toInt() and 0xFF,
                raw[3].toInt() and 0xFF,
            )
            16 -> isAllowedIpv6Bytes(IntArray(16) { raw[it].toInt() and 0xFF })
            else -> false
        }
    }

    fun isAllowedAddress(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        TailscaleNetwork.ipv4Bytes(raw)?.let { b ->
            return isAllowedIpv4Bytes(b[0], b[1], b[2], b[3])
        }
        TailscaleNetwork.ipv6Bytes(raw)?.let { b ->
            return isAllowedIpv6Bytes(b)
        }
        return false
    }

    private fun isAllowedIpv4Bytes(b0: Int, b1: Int, @Suppress("UNUSED_PARAMETER") b2: Int, @Suppress("UNUSED_PARAMETER") b3: Int): Boolean {
        // Loopback: 127.0.0.0/8
        if (b0 == 127) return true
        // Tailscale CGNAT: 100.64.0.0/10 (100.64.0.0 – 100.127.255.255)
        if (b0 == 100 && (b1 and 0b1100_0000) == 0b0100_0000) return true
        // RFC1918: 10.0.0.0/8
        if (b0 == 10) return true
        // RFC1918: 172.16.0.0/12 (172.16.0.0 – 172.31.255.255)
        if (b0 == 172 && b1 in 16..31) return true
        // RFC1918: 192.168.0.0/16
        if (b0 == 192 && b1 == 168) return true
        return false
    }

    private fun isAllowedIpv6Bytes(b: IntArray): Boolean {
        if (b.size != 16) return false
        // Loopback: ::1
        val isLoopback = (0 until 15).all { b[it] == 0 } && b[15] == 1
        if (isLoopback) return true
        // IPv4-mapped IPv6: ::ffff:a.b.c.d
        val isV4Mapped = (0 until 10).all { b[it] == 0 } && b[10] == 0xFF && b[11] == 0xFF
        if (isV4Mapped) {
            return isAllowedIpv4Bytes(b[12], b[13], b[14], b[15])
        }
        // Tailscale ULA: fd7a:115c:a1e0::/48 (also covered by fc00::/7, checked explicitly)
        val isTailscaleV6 = b[0] == 0xFD && b[1] == 0x7A && b[2] == 0x11 && b[3] == 0x5C && b[4] == 0xA1 && b[5] == 0xE0
        if (isTailscaleV6) return true
        // IPv6 Unique Local (ULA): fc00::/7
        if ((b[0] and 0xFE) == 0xFC) return true
        // IPv6 Link-Local: fe80::/10
        if (b[0] == 0xFE && (b[1] and 0xC0) == 0x80) return true
        return false
    }
}

// MARK: - Wire DTOs (100% locked across Android, macOS, and Home Assistant api.py)

@Serializable
data class HaErrorResponse(
    val error: String,
)

@Serializable
data class HaHealthResponse(
    val schemaVersion: Int = 1,
    val status: String = "ok",
    val service: String = "skysplit",
    val platform: String = "android",
    val appVersion: String = "",
    val deviceName: String = "",
    val peerCount: Int = 0,
    val accuracyMeshActive: Boolean = false,
    val activeCity: String? = null,
    val timestamp: String,
)

@Serializable
data class HaCityDto(
    val id: String,
    val coordKey: String,
    val name: String,
    val region: String? = null,
    val country: String? = null,
    val latitude: Double,
    val longitude: Double,
    val timezone: String? = null,
    val isActive: Boolean = false,
)

@Serializable
data class HaCitiesResponse(
    val activeCityId: String? = null,
    val cities: List<HaCityDto> = emptyList(),
)

@Serializable
data class HaModelReadingDto(
    val id: String,
    val name: String,
    val shortName: String? = null,
    val temperatureC: Double? = null,
    val windSpeedMs: Double? = null,
    val precipitationMm: Double? = null,
    val cloudCoverPct: Double? = null,
    val wmoCode: Int? = null,
    val weight: Double? = null,
)

@Serializable
data class HaCurrentWeatherDto(
    val temperatureC: Double? = null,
    val apparentTemperatureC: Double? = null,
    val humidityPct: Double? = null,
    val windSpeedMs: Double? = null,
    val windDirectionDeg: Double? = null,
    val windGustMs: Double? = null,
    val pressureHpa: Double? = null,
    val pressureTrend3hHpa: Double? = null,
    val cloudCoverPct: Double? = null,
    val precipitationMm: Double? = null,
    val precipitationProbabilityPct: Double? = null,
    val uvIndex: Double? = null,
    val uvPeakToday: Double? = null,
    val wmoCode: Int? = null,
    val condition: String? = null,
    val isDay: Boolean? = null,
    val temperatureSpreadC: Double? = null,
    val agreement: String? = null,
    val activeModelCount: Int = 0,
    val models: List<HaModelReadingDto> = emptyList(),
)

@Serializable
data class HaRainApproachingDto(
    val approaching: Boolean = false,
    val minutesUntilRain: Int? = null,
    val rainyModels: Int? = null,
    val totalModels: Int? = null,
    val summary: String? = null,
)

@Serializable
data class HaOutdoorWindowDto(
    val summary: String? = null,
    val startTime: String? = null,
    val endTime: String? = null,
    val score: Double? = null,
)

@Serializable
data class HaAirQualityDto(
    val eaqi: Int? = null,
    val usAqi: Int? = null,
    val category: String? = null,
    val pm25: Double? = null,
    val pm10: Double? = null,
    val o3: Double? = null,
    val no2: Double? = null,
)

@Serializable
data class HaSolarDto(
    val sunrise: String? = null,
    val sunset: String? = null,
    val daylightMinutes: Int? = null,
    val elevationDeg: Double? = null,
    val isDaylight: Boolean? = null,
)

@Serializable
data class HaAdvisoryDto(
    val id: String? = null,
    val title: String,
    val severity: String,
    val category: String? = null,
    val summary: String? = null,
)

@Serializable
data class HaAccuracyModelDto(
    val id: String,
    val name: String,
    val score: Double,
    val weight: Double? = null,
    val tempMaeC: Double? = null,
    val samples: Int? = null,
)

@Serializable
data class HaAccuracyInlineDto(
    val meshActive: Boolean = false,
    val leaderModelId: String? = null,
    val leaderModelName: String? = null,
    val leaderScore: Double? = null,
    val totalSamples: Int? = null,
    val models: List<HaAccuracyModelDto> = emptyList(),
)

@Serializable
data class HaHourlyDto(
    val datetime: String,
    val temperatureC: Double? = null,
    val apparentTemperatureC: Double? = null,
    val precipitationMm: Double? = null,
    val precipitationProbabilityPct: Double? = null,
    val windSpeedMs: Double? = null,
    val windDirectionDeg: Double? = null,
    val humidityPct: Double? = null,
    val cloudCoverPct: Double? = null,
    val pressureHpa: Double? = null,
    val uvIndex: Double? = null,
    val wmoCode: Int? = null,
    val condition: String? = null,
    val isDay: Boolean? = null,
    val temperatureSpreadC: Double? = null,
)

@Serializable
data class HaDailyDto(
    val datetime: String,
    val temperatureMaxC: Double? = null,
    val temperatureMinC: Double? = null,
    val precipitationMm: Double? = null,
    val precipitationProbabilityPct: Double? = null,
    val windSpeedMs: Double? = null,
    val windDirectionDeg: Double? = null,
    val uvIndexMax: Double? = null,
    val wmoCode: Int? = null,
    val condition: String? = null,
    val temperatureSpreadC: Double? = null,
)

@Serializable
data class HaWeatherResponse(
    val schemaVersion: Int = 1,
    val updatedAt: String,
    val sourceDevice: String,
    val sourcePlatform: String = "android",
    val peerCount: Int = 0,
    val accuracyWeighted: Boolean = false,
    val city: HaCityDto,
    val current: HaCurrentWeatherDto,
    val rainApproaching: HaRainApproachingDto? = null,
    val outdoorWindow: HaOutdoorWindowDto? = null,
    val airQuality: HaAirQualityDto? = null,
    val solar: HaSolarDto? = null,
    val advisories: List<HaAdvisoryDto> = emptyList(),
    val accuracy: HaAccuracyInlineDto? = null,
    val hourly: List<HaHourlyDto> = emptyList(),
    val daily: List<HaDailyDto> = emptyList(),
)

@Serializable
data class HaAccuracyCityDto(
    val coordKey: String,
    val cityName: String,
    val leaderModelId: String? = null,
    val leaderModelName: String? = null,
    val leaderScore: Double? = null,
    val totalSamples: Int? = null,
    val models: List<HaAccuracyModelDto> = emptyList(),
)

@Serializable
data class HaAccuracyResponse(
    val schemaVersion: Int = 1,
    val updatedAt: String,
    val meshActive: Boolean = false,
    val peerCount: Int = 0,
    val cities: List<HaAccuracyCityDto> = emptyList(),
)

// MARK: - Snapshot & Pure Payload Builder

/**
 * Pure, secret-free data snapshot consumed by [HomeAssistantApiServer] on incoming HTTP GETs.
 */
data class HomeAssistantCityData(
    val city: City,
    val comparison: ComparisonData? = null,
    val airQuality: AirQualityForecast? = null,
    val officialWarnings: List<WeatherAdvisory> = emptyList(),
    val accuracyHistory: AccuracyHistoryFile = AccuracyHistoryFile(cityId = city.id),
    val accuracySummary: AccuracySummary? = null,
)

data class HomeAssistantDataSnapshot(
    val appVersion: String,
    val deviceName: String,
    val peerCount: Int,
    val accuracyMeshActive: Boolean,
    val settings: AppSettings,
    val activeCityId: String?,
    val cities: List<HomeAssistantCityData>,
    val nowMillis: Long = System.currentTimeMillis(),
)

data class HaHttpResponse(
    val statusCode: Int,
    val reasonPhrase: String,
    val bodyJson: String,
    val extraHeaders: Map<String, String> = emptyMap(),
)

/**
 * Pure request router & JSON serializer for the Skysplit Home Assistant Local API.
 * Strictly zero access to API keys or sync passphrases.
 */
object HomeAssistantApiRouter {
    val JSON: Json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
    }

    fun route(
        method: String,
        rawTarget: String,
        snapshot: HomeAssistantDataSnapshot,
    ): HaHttpResponse {
        if (method != "GET") {
            return HaHttpResponse(
                statusCode = 405,
                reasonPhrase = "Method Not Allowed",
                bodyJson = JSON.encodeToString(HaErrorResponse.serializer(), HaErrorResponse("method_not_allowed")),
                extraHeaders = mapOf("Allow" to "GET"),
            )
        }
        if (rawTarget.isEmpty() || !rawTarget.startsWith("/") || '#' in rawTarget || rawTarget.any { isControlChar(it) || it.isWhitespace() }) {
            return badRequest()
        }

        val queryIdx = rawTarget.indexOf('?')
        val rawPath = if (queryIdx >= 0) rawTarget.substring(0, queryIdx) else rawTarget
        if (".." in rawPath || '\\' in rawPath || '%' in rawPath) {
            return badRequest()
        }
        val path = rawPath.trimEnd('/').ifEmpty { "/" }
        val queryParams = if (queryIdx >= 0) {
            parseQueryStrict(rawTarget.substring(queryIdx + 1)) ?: return badRequest()
        } else {
            emptyMap()
        }
        val cityQuery = queryParams["city"]?.trim()?.takeIf { it.isNotEmpty() }

        return when (path) {
            "/api/v1/health" -> okJson(
                JSON.encodeToString(HaHealthResponse.serializer(), buildHealth(snapshot)),
            )
            "/api/v1/cities" -> okJson(
                JSON.encodeToString(HaCitiesResponse.serializer(), buildCities(snapshot)),
            )
            "/api/v1/weather" -> {
                val target = resolveCity(snapshot, cityQuery)
                    ?: return notFound("city_not_found")
                okJson(
                    JSON.encodeToString(HaWeatherResponse.serializer(), buildWeather(snapshot, target)),
                )
            }
            "/api/v1/accuracy" -> {
                val response = buildAccuracy(snapshot, cityQuery)
                    ?: return notFound("city_not_found")
                okJson(
                    JSON.encodeToString(HaAccuracyResponse.serializer(), response),
                )
            }
            else -> notFound("not_found")
        }
    }

    fun buildHealth(snapshot: HomeAssistantDataSnapshot): HaHealthResponse {
        val activeCity = resolveActiveCity(snapshot)
        return HaHealthResponse(
            schemaVersion = 1,
            status = "ok",
            service = "skysplit",
            platform = "android",
            appVersion = snapshot.appVersion,
            deviceName = snapshot.deviceName,
            peerCount = snapshot.peerCount.coerceAtLeast(0),
            accuracyMeshActive = snapshot.accuracyMeshActive,
            activeCity = activeCity?.city?.name,
            timestamp = formatIsoUtc(snapshot.nowMillis),
        )
    }

    fun buildCities(snapshot: HomeAssistantDataSnapshot): HaCitiesResponse {
        val activeId = resolveActiveCity(snapshot)?.city?.id
        return HaCitiesResponse(
            activeCityId = activeId,
            cities = snapshot.cities.map { toCityDto(it.city, isActive = it.city.id == activeId) },
        )
    }

    fun buildWeather(
        snapshot: HomeAssistantDataSnapshot,
        cityData: HomeAssistantCityData,
    ): HaWeatherResponse {
        val city = cityData.city
        val activeId = resolveActiveCity(snapshot)?.city?.id
        val comparison = cityData.comparison
        val nowMillis = snapshot.nowMillis
        val summary = cityData.accuracySummary ?: AccuracyEngine.summarize(
            history = cityData.accuracyHistory,
            cityName = city.name,
            metric = AccuracyMetric.OVERALL,
            tempUnit = snapshot.settings.tempUnit,
            windUnit = snapshot.settings.windUnit,
            locale = Locale.US,
            nowMillis = nowMillis,
        )
        val modelWeights = AccuracyEngine.modelWeights(summary)
        val currentHour = comparison?.current
        val isDay = currentHour?.isDaylight ?: SolarCalculator.isDaylight(nowMillis, city.latitude, city.longitude)
        val dominantWmo = currentHour?.let(::dominantWeatherCode)
        val uvPeakToday = comparison?.days?.firstOrNull()?.let { today ->
            val start = today.firstHourIndex.coerceIn(0, comparison.hourly.size)
            val end = (today.lastHourIndex + 1).coerceIn(start, comparison.hourly.size)
            comparison.hourly.subList(start, end)
                .mapNotNull { it.uvIndex?.takeIf { v -> v.isFinite() } }
                .maxOrNull()
                ?.let(::roundOneDecimal)
        }
        val pressureTrend3h = comparison?.hourly?.let { hourly ->
            ConsensusEngine.pressureTrend(hourly, 0)?.deltaHpa?.let(::roundOneDecimal)
        }

        val perModelReadings = if (currentHour != null) {
            val orderedModels = comparison.models.ifEmpty { currentHour.modelValues.keys.toList() }
            orderedModels.mapNotNull { model ->
                val pt = currentHour.modelValues[model] ?: return@mapNotNull null
                HaModelReadingDto(
                    id = model.wireId,
                    name = model.displayName,
                    shortName = model.shortName,
                    temperatureC = ConsensusEngine.sanitizedMetricValue(pt, MetricKind.TEMP)?.let(::roundOneDecimal),
                    windSpeedMs = ConsensusEngine.sanitizedMetricValue(pt, MetricKind.WIND)?.let(::roundOneDecimal),
                    precipitationMm = pt.effectiveRainMm?.let(::roundTwoDecimals),
                    cloudCoverPct = ConsensusEngine.sanitizedMetricValue(pt, MetricKind.CLOUDS)?.let(::roundOneDecimal),
                    wmoCode = pt.weatherCode,
                    weight = modelWeights[model]?.let(::roundTwoDecimals),
                )
            }
        } else {
            emptyList()
        }

        val currentDto = HaCurrentWeatherDto(
            temperatureC = currentHour?.temperatureC?.median?.let(::roundOneDecimal),
            apparentTemperatureC = currentHour?.apparentTemperatureC?.let(::roundOneDecimal),
            humidityPct = currentHour?.humidityPct?.median?.let(::roundOneDecimal),
            windSpeedMs = currentHour?.windSpeedMs?.median?.let(::roundOneDecimal),
            windDirectionDeg = currentHour?.windDirectionDeg?.let(::roundOneDecimal),
            windGustMs = currentHour?.windGustsMs?.median?.let(::roundOneDecimal),
            pressureHpa = currentHour?.pressureHpa?.let(::roundOneDecimal),
            pressureTrend3hHpa = pressureTrend3h,
            cloudCoverPct = currentHour?.cloudCoverPct?.median?.let(::roundOneDecimal),
            precipitationMm = currentHour?.precipitationMm?.median?.let(::roundTwoDecimals),
            precipitationProbabilityPct = currentHour?.precipitationProbabilityPct?.let(::roundOneDecimal),
            uvIndex = currentHour?.uvIndex?.let(::roundOneDecimal),
            uvPeakToday = uvPeakToday,
            wmoCode = dominantWmo,
            condition = mapWmoToCondition(dominantWmo, isDay),
            isDay = isDay,
            temperatureSpreadC = currentHour?.temperatureC?.takeIf { it.count >= 2 }?.spread?.let(::roundOneDecimal),
            agreement = if (currentHour != null && (currentHour.temperatureC?.count ?: 0) >= 2) {
                currentHour.agreement.name.lowercase(Locale.US)
            } else {
                null
            },
            activeModelCount = perModelReadings.size,
            models = perModelReadings,
        )

        val rainApproaching = comparison?.let { buildRainApproaching(it, nowMillis) }
        val outdoorWindow = comparison?.outdoorWindow?.let { ow ->
            HaOutdoorWindowDto(
                summary = ow.summary.takeIf { it.isNotBlank() } ?: "${ow.preset.label} window",
                startTime = formatIsoUtc(ow.startMillis),
                endTime = formatIsoUtc(ow.endMillis),
                score = when (ow.agreement) {
                    AgreementLevel.HIGH -> 90.0
                    AgreementLevel.MEDIUM -> 70.0
                    AgreementLevel.LOW -> 50.0
                },
            )
        }
        val airQualityDto = cityData.airQuality?.pointAt(nowMillis)?.let { pt ->
            val eaqi = pt.europeanAqi?.takeIf { it >= 0 }
            val usAqi = pt.usAqi?.takeIf { it >= 0 }
            val category = when {
                eaqi != null -> AirQualityMetrics.categoryLabel(eaqi, AqiScale.EUROPEAN)
                usAqi != null -> AirQualityMetrics.categoryLabel(usAqi, AqiScale.US)
                else -> null
            }
            if (eaqi != null || usAqi != null || pt.pm25 != null || pt.pm10 != null || pt.ozone != null) {
                HaAirQualityDto(
                    eaqi = eaqi,
                    usAqi = usAqi,
                    category = category,
                    pm25 = pt.pm25?.let(::roundOneDecimal),
                    pm10 = pt.pm10?.let(::roundOneDecimal),
                    o3 = pt.ozone?.let(::roundOneDecimal),
                )
            } else {
                null
            }
        }

        val tz = ForecastAligner.resolveTimeZone(city.timeZoneId)
        val solarDay = SolarCalculator.computeSolarDay(nowMillis, city.latitude, city.longitude, tz)
        val solarDto = HaSolarDto(
            sunrise = solarDay.sunriseMillis?.let(::formatIsoUtc),
            sunset = solarDay.sunsetMillis?.let(::formatIsoUtc),
            daylightMinutes = solarDay.daylightDurationMinutes,
            elevationDeg = solarDay.currentElevationDeg.takeIf { it.isFinite() }?.let(::roundOneDecimal),
            isDaylight = solarDay.isDaylight,
        )

        val advisories = SevereWeatherEngine.evaluate(
            comparison = comparison,
            officialWarnings = cityData.officialWarnings,
            nowMillis = nowMillis,
            locale = Locale.US,
        ).map { adv ->
            HaAdvisoryDto(
                id = adv.id.takeIf { it.isNotBlank() },
                title = adv.title,
                severity = when (adv.severity) {
                    WeatherAdvisorySeverity.EXTREME -> "extreme"
                    WeatherAdvisorySeverity.SEVERE -> "severe"
                    WeatherAdvisorySeverity.MODERATE -> "moderate"
                },
                category = adv.kind.name.lowercase(Locale.US),
                summary = adv.summary.takeIf { it.isNotBlank() },
            )
        }

        val accuracyDto = buildAccuracyInline(summary, modelWeights, snapshot.accuracyMeshActive)

        val hourlyDtos = comparison?.hourly?.take(48)?.map { h ->
            val wmo = dominantWeatherCode(h)
            HaHourlyDto(
                datetime = formatIsoUtc(h.epochMillis),
                temperatureC = h.temperatureC?.median?.let(::roundOneDecimal),
                apparentTemperatureC = h.apparentTemperatureC?.let(::roundOneDecimal),
                precipitationMm = h.precipitationMm?.median?.let(::roundTwoDecimals),
                precipitationProbabilityPct = h.precipitationProbabilityPct?.let(::roundOneDecimal),
                windSpeedMs = h.windSpeedMs?.median?.let(::roundOneDecimal),
                windDirectionDeg = h.windDirectionDeg?.let(::roundOneDecimal),
                humidityPct = h.humidityPct?.median?.let(::roundOneDecimal),
                cloudCoverPct = h.cloudCoverPct?.median?.let(::roundOneDecimal),
                pressureHpa = h.pressureHpa?.let(::roundOneDecimal),
                uvIndex = h.uvIndex?.let(::roundOneDecimal),
                wmoCode = wmo,
                condition = mapWmoToCondition(wmo, h.isDaylight),
                isDay = h.isDaylight,
                temperatureSpreadC = h.temperatureC?.spread?.let(::roundOneDecimal),
            )
        }.orEmpty()

        val dailyDtos = comparison?.days?.take(7)?.map { day ->
            val start = day.firstHourIndex.coerceIn(0, comparison.hourly.size)
            val end = (day.lastHourIndex + 1).coerceIn(start, comparison.hourly.size)
            val slice = if (end > start) comparison.hourly.subList(start, end) else emptyList()
            val maxProb = slice.mapNotNull { it.precipitationProbabilityPct?.takeIf { v -> v.isFinite() } }.maxOrNull()
            val maxWind = slice.mapNotNull { it.windSpeedMs?.median?.takeIf { v -> v.isFinite() } }.maxOrNull()
            val windDir = slice.firstOrNull { it.windDirectionDeg?.isFinite() == true }?.windDirectionDeg
            val uvMax = slice.mapNotNull { it.uvIndex?.takeIf { v -> v.isFinite() } }.maxOrNull()
            val wmo = day.dominantWeatherCode
            HaDailyDto(
                datetime = formatIsoUtc(day.startMillis),
                temperatureMaxC = day.highTempC?.median?.let(::roundOneDecimal),
                temperatureMinC = day.lowTempC?.median?.let(::roundOneDecimal),
                precipitationMm = (day.precipitationEnvelopeMm?.median ?: day.precipitationMedianMm)?.let(::roundTwoDecimals),
                precipitationProbabilityPct = maxProb?.let(::roundOneDecimal),
                windSpeedMs = maxWind?.let(::roundOneDecimal),
                windDirectionDeg = windDir?.let(::roundOneDecimal),
                uvIndexMax = uvMax?.let(::roundOneDecimal),
                wmoCode = wmo,
                condition = mapWmoToCondition(wmo, isDay = true),
                temperatureSpreadC = day.highTempC?.spread?.let(::roundOneDecimal),
            )
        }.orEmpty()

        val updatedAtMillis = comparison?.lastUpdatedMillis?.takeIf { it > 0L } ?: nowMillis
        return HaWeatherResponse(
            schemaVersion = 1,
            updatedAt = formatIsoUtc(updatedAtMillis),
            sourceDevice = snapshot.deviceName,
            sourcePlatform = "android",
            peerCount = snapshot.peerCount.coerceAtLeast(0),
            accuracyWeighted = comparison?.isAccuracyWeighted == true,
            city = toCityDto(city, isActive = city.id == activeId),
            current = currentDto,
            rainApproaching = rainApproaching,
            outdoorWindow = outdoorWindow,
            airQuality = airQualityDto,
            solar = solarDto,
            advisories = advisories,
            accuracy = accuracyDto,
            hourly = hourlyDtos,
            daily = dailyDtos,
        )
    }

    fun buildAccuracy(
        snapshot: HomeAssistantDataSnapshot,
        cityQuery: String?,
    ): HaAccuracyResponse? {
        val targetCities = if (cityQuery != null) {
            val matched = resolveCity(snapshot, cityQuery) ?: return null
            listOf(matched)
        } else {
            snapshot.cities
        }
        val cityDtos = targetCities.map { cityData ->
            val summary = cityData.accuracySummary ?: AccuracyEngine.summarize(
                history = cityData.accuracyHistory,
                cityName = cityData.city.name,
                metric = AccuracyMetric.OVERALL,
                tempUnit = snapshot.settings.tempUnit,
                windUnit = snapshot.settings.windUnit,
                locale = Locale.US,
                nowMillis = snapshot.nowMillis,
            )
            val weights = AccuracyEngine.modelWeights(summary)
            val inline = buildAccuracyInline(summary, weights, snapshot.accuracyMeshActive)
            HaAccuracyCityDto(
                coordKey = cityData.city.coordKey,
                cityName = cityData.city.name,
                leaderModelId = inline.leaderModelId,
                leaderModelName = inline.leaderModelName,
                leaderScore = inline.leaderScore,
                totalSamples = inline.totalSamples,
                models = inline.models,
            )
        }
        return HaAccuracyResponse(
            schemaVersion = 1,
            updatedAt = formatIsoUtc(snapshot.nowMillis),
            meshActive = snapshot.accuracyMeshActive,
            peerCount = snapshot.peerCount.coerceAtLeast(0),
            cities = cityDtos,
        )
    }

    internal fun mapWmoToCondition(wmoCode: Int?, isDay: Boolean): String? = when (wmoCode) {
        null -> null
        0, 1 -> if (isDay) "sunny" else "clear-night"
        2 -> "partlycloudy"
        3 -> "cloudy"
        45, 48 -> "fog"
        51, 53, 55, 61, 63, 80, 81 -> "rainy"
        56, 57, 66, 67, 68, 69 -> "snowy-rainy"
        65, 82 -> "pouring"
        71, 73, 75, 77, 85, 86 -> "snowy"
        95 -> "lightning-rainy"
        96, 99 -> "hail"
        else -> if (isDay) "partlycloudy" else "clear-night"
    }

    private fun buildAccuracyInline(
        summary: AccuracySummary,
        weights: Map<WeatherModel, Double>,
        meshActive: Boolean,
    ): HaAccuracyInlineDto {
        val leader = AccuracyEngine.findLeader(summary, AccuracyMetric.OVERALL)
        val topRanked = summary.scores.firstOrNull { it.rank != null }
        val models = summary.scores.map { s ->
            HaAccuracyModelDto(
                id = s.model.wireId,
                name = s.model.displayName,
                score = roundOneDecimal(s.overallScore) ?: 0.0,
                weight = weights[s.model]?.let(::roundTwoDecimals),
                tempMaeC = s.temperatureMaeC?.let(::roundTwoDecimals),
                samples = s.sampleCount,
            )
        }
        val totalSamples = summary.scores.sumOf { it.sampleCount }
        val leaderModel = leader?.leader ?: topRanked?.model
        val leaderScore = leaderModel?.let { lm ->
            summary.scores.firstOrNull { it.model == lm }?.overallScore?.let(::roundOneDecimal)
        }
        return HaAccuracyInlineDto(
            meshActive = meshActive,
            leaderModelId = leaderModel?.wireId,
            leaderModelName = leaderModel?.displayName,
            leaderScore = leaderScore,
            totalSamples = totalSamples,
            models = models,
        )
    }

    private fun buildRainApproaching(
        comparison: ComparisonData,
        nowMillis: Long,
    ): HaRainApproachingDto {
        val nowcast = ConsensusEngine.rainApproachingNowcast(
            hourly = comparison.hourly,
            nowMillis = nowMillis,
        )
        if (nowcast != null) {
            val minutes = nowcast.minutesUntilStart.coerceAtLeast(0)
            val summary = if (minutes <= 5) {
                "${nowcast.intensityTier.label} rain starting now"
            } else {
                "${nowcast.intensityTier.label} rain in ~$minutes min"
            }
            return HaRainApproachingDto(
                approaching = true,
                minutesUntilRain = minutes,
                rainyModels = nowcast.rainyModelCount,
                totalModels = nowcast.totalModelCount,
                summary = summary,
            )
        }
        val lookahead = comparison.hourly.filter { h ->
            h.epochMillis + io.github.brunoalumn.skysplit.core.engine.ForecastAligner.HOUR_MILLIS > nowMillis &&
                h.epochMillis - nowMillis <= ConsensusEngine.RAIN_NOWCAST_LOOKAHEAD_HOURS *
                io.github.brunoalumn.skysplit.core.engine.ForecastAligner.HOUR_MILLIS
        }
        var outlookRainy = 0
        var outlookTotal = 0
        for (model in comparison.models) {
            var sawField = false
            var sawWet = false
            for (h in lookahead) {
                val pt = h.modelValues[model] ?: continue
                val p = pt.precipitationMm?.takeIf { it.isFinite() && it >= 0.0 } ?: continue
                sawField = true
                if (ConsensusEngine.isRain(p)) {
                    sawWet = true
                }
            }
            if (sawField) {
                outlookTotal++
                if (sawWet) outlookRainy++
            }
        }
        return HaRainApproachingDto(
            approaching = false,
            rainyModels = outlookRainy,
            totalModels = if (outlookTotal > 0) outlookTotal else comparison.models.size,
            summary = null,
        )
    }

    private fun dominantWeatherCode(hour: HourlyConsensus): Int? {
        val codes = hour.modelValues.values.mapNotNull { it.weatherCode }
        if (codes.isEmpty()) return null
        val freq = LinkedHashMap<Int, Int>()
        for (c in codes) freq[c] = (freq[c] ?: 0) + 1
        return freq.entries
            .sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenByDescending { it.key })
            .firstOrNull()?.key
    }

    private fun resolveActiveCity(snapshot: HomeAssistantDataSnapshot): HomeAssistantCityData? {
        val activeId = snapshot.activeCityId
        if (!activeId.isNullOrBlank()) {
            snapshot.cities.firstOrNull { it.city.id == activeId }?.let { return it }
        }
        return snapshot.cities.firstOrNull()
    }

    private fun resolveCity(
        snapshot: HomeAssistantDataSnapshot,
        cityQuery: String?,
    ): HomeAssistantCityData? {
        if (cityQuery.isNullOrBlank()) return resolveActiveCity(snapshot)
        // 1. Exact ID match
        snapshot.cities.firstOrNull { it.city.id.equals(cityQuery, ignoreCase = true) }?.let { return it }
        // 2. Exact or proximity coordKey match
        SyncAccuracyCity.normalizeCoordKey(cityQuery)?.let { norm ->
            snapshot.cities.firstOrNull { SyncAccuracyCity.matchesCity(norm, it.city) }?.let { return it }
        }
        // 3. Case-insensitive exact city name match
        snapshot.cities.firstOrNull { it.city.name.equals(cityQuery, ignoreCase = true) }?.let { return it }
        // 4. Diacritic-folded city name match (e.g. `?city=Zurich` matches `Zürich`)
        val foldedQuery = Formatters.foldForComparison(cityQuery)
        if (foldedQuery.isNotEmpty()) {
            snapshot.cities.firstOrNull { Formatters.foldForComparison(it.city.name) == foldedQuery }?.let { return it }
        }
        return null
    }

    private fun toCityDto(city: City, isActive: Boolean): HaCityDto = HaCityDto(
        id = city.id,
        coordKey = city.coordKey,
        name = city.name,
        region = city.region.takeIf { it.isNotBlank() },
        country = city.country.takeIf { it.isNotBlank() },
        latitude = city.latitude,
        longitude = city.longitude,
        timezone = city.timeZoneId.takeIf { it.isNotBlank() },
        isActive = isActive,
    )

    private fun parseQueryStrict(query: String): Map<String, String>? {
        if (query.isEmpty()) return emptyMap()
        if (query.length > MAX_QUERY_LENGTH) return null
        val out = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
            val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
            val key = decodeQueryComponentStrict(rawKey) ?: return null
            val value = decodeQueryComponentStrict(rawVal) ?: return null
            if (key.isNotEmpty()) out[key] = value
        }
        return out
    }

    private fun decodeQueryComponentStrict(raw: String): String? {
        if (raw.length > MAX_QUERY_COMPONENT_LENGTH) return null
        val bytes = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            when {
                ch == '%' -> {
                    if (i + 2 >= raw.length) return null
                    val hi = hexDigit(raw[i + 1]) ?: return null
                    val lo = hexDigit(raw[i + 2]) ?: return null
                    bytes.write((hi shl 4) or lo)
                    i += 3
                }
                ch == '+' -> {
                    bytes.write(' '.code)
                    i++
                }
                ch.code < 0x80 -> {
                    bytes.write(ch.code)
                    i++
                }
                else -> {
                    val utf8 = ch.toString().toByteArray(Charsets.UTF_8)
                    bytes.write(utf8)
                    i++
                }
            }
        }
        val decoded = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray()))
                .toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        if (decoded.any(::isControlChar)) return null
        if (".." in decoded || '\\' in decoded) return null
        return decoded
    }

    private fun hexDigit(ch: Char): Int? = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> null
    }

    private fun isControlChar(ch: Char): Boolean = ch.code < 0x20 || ch.code == 0x7F

    private fun okJson(body: String): HaHttpResponse = HaHttpResponse(
        statusCode = 200,
        reasonPhrase = "OK",
        bodyJson = body,
    )

    private fun badRequest(): HaHttpResponse = HaHttpResponse(
        statusCode = 400,
        reasonPhrase = "Bad Request",
        bodyJson = JSON.encodeToString(HaErrorResponse.serializer(), HaErrorResponse("bad_request")),
    )

    private fun notFound(code: String): HaHttpResponse = HaHttpResponse(
        statusCode = 404,
        reasonPhrase = "Not Found",
        bodyJson = JSON.encodeToString(HaErrorResponse.serializer(), HaErrorResponse(code)),
    )

    private fun roundOneDecimal(value: Double): Double? {
        if (!value.isFinite()) return null
        val r = round(value * 10.0) / 10.0
        if (!r.isFinite()) return null
        return if (r == 0.0) 0.0 else r
    }

    private fun roundTwoDecimals(value: Double): Double? {
        if (!value.isFinite()) return null
        val r = round(value * 100.0) / 100.0
        if (!r.isFinite()) return null
        return if (r == 0.0) 0.0 else r
    }

    private const val MAX_QUERY_LENGTH: Int = 1_024
    private const val MAX_QUERY_COMPONENT_LENGTH: Int = 256

    internal fun formatIsoUtc(epochMillis: Long): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = epochMillis
        return String.format(
            Locale.US,
            "%04d-%02d-%02dT%02d:%02d:%02dZ",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
            cal.get(Calendar.HOUR_OF_DAY),
            cal.get(Calendar.MINUTE),
            cal.get(Calendar.SECOND),
        )
    }
}

/**
 * Pure-Java [ServerSocket] read-only HTTP/1.1 JSON API server for Home Assistant on port `47836`.
 *
 * Security guarantees:
 * - Strictly rejects non-loopback / non-Tailscale (`100.64.0.0/10`, `fd7a:115c:a1e0::/48`) /
 *   non-RFC1918-LAN clients with HTTP `403`.
 * - Enforces bounded request line + header size (`<= 8 KB`), bounded concurrent sockets (`16`),
 *   and bounded socket read timeouts (`5 s`).
 * - Read-only (`GET` only; non-`GET` returns `405`).
 * - Never reads or emits AEMET API keys or Tailscale Sync passphrases.
 */
class HomeAssistantApiServer(
    private val port: Int = DEFAULT_HA_PORT,
    private val scope: CoroutineScope,
    private val snapshotProvider: suspend () -> HomeAssistantDataSnapshot,
    private val ipAllowlist: (InetAddress?) -> Boolean = HomeAssistantIpPolicy::isAllowedInetAddress,
    private val headerReadDeadlineMillis: Long = DEFAULT_HEADER_READ_DEADLINE_MILLIS,
    maxConcurrentConnections: Int = DEFAULT_MAX_CONCURRENT_CONNECTIONS,
) {
    private val connectionLimit = Semaphore(maxConcurrentConnections.coerceAtLeast(1))
    private val activeSockets: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    val boundPort: Int
        get() = serverSocket?.localPort ?: -1

    val isRunning: Boolean
        get() = serverSocket?.let { !it.isClosed && it.isBound } == true

    @Synchronized
    fun start(): Result<Int> {
        if (isRunning) return Result.success(boundPort)
        return runCatching {
            val socket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port), ACCEPT_BACKLOG)
            }
            serverSocket = socket
            acceptJob = scope.launch(Dispatchers.IO) {
                try {
                    while (isActive && !socket.isClosed) {
                        val client = try {
                            socket.accept()
                        } catch (_: IOException) {
                            break
                        }
                        // Strict concurrency cap: reject excess burst immediately without unbounded queuing.
                        if (!connectionLimit.tryAcquire()) {
                            closeQuietly(client)
                            continue
                        }
                        activeSockets.add(client)
                        val released = AtomicBoolean(false)
                        val releaseOnce = {
                            if (released.compareAndSet(false, true)) {
                                activeSockets.remove(client)
                                closeQuietly(client)
                                connectionLimit.release()
                            }
                        }
                        // Also runs when stop() cancels acceptJob before the child starts on Dispatchers.IO.
                        try {
                            launch(Dispatchers.IO) {
                                handleClient(client)
                            }.invokeOnCompletion { releaseOnce() }
                        } catch (t: Throwable) {
                            releaseOnce()
                            if (t is CancellationException) throw t
                        }
                    }
                } finally {
                    synchronized(this@HomeAssistantApiServer) {
                        if (serverSocket === socket) {
                            serverSocket = null
                        }
                    }
                    closeQuietly(socket)
                }
            }
            socket.localPort
        }
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        val socket = serverSocket
        serverSocket = null
        closeQuietly(socket)
        for (client in activeSockets.toList()) {
            closeQuietly(client)
        }
        activeSockets.clear()
    }

    private sealed class HeadReadResult {
        data class Complete(val rawHead: String) : HeadReadResult()
        data object TooLarge : HeadReadResult()
        data object TimedOut : HeadReadResult()
        data object IncompleteEof : HeadReadResult()
        data object Empty : HeadReadResult()
    }

    private suspend fun handleClient(client: Socket) {
        try {
            client.tcpNoDelay = true
            val safeDeadlineMs = headerReadDeadlineMillis.coerceAtLeast(50L)
            client.soTimeout = safeDeadlineMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

            if (!ipAllowlist(client.inetAddress)) {
                writeResponse(
                    client,
                    HaHttpResponse(
                        statusCode = 403,
                        reasonPhrase = "Forbidden",
                        bodyJson = HomeAssistantApiRouter.JSON.encodeToString(
                            HaErrorResponse.serializer(),
                            HaErrorResponse("forbidden"),
                        ),
                    ),
                )
                return
            }

            val deadlineNanos = System.nanoTime() + safeDeadlineMs * 1_000_000L
            val headResult = readBoundedHttpHead(
                client = client,
                input = BufferedInputStream(client.getInputStream()),
                deadlineNanos = deadlineNanos,
            )
            val rawHeaders = when (headResult) {
                is HeadReadResult.Complete -> headResult.rawHead
                HeadReadResult.TooLarge -> {
                    writeResponse(
                        client,
                        HaHttpResponse(
                            statusCode = 431,
                            reasonPhrase = "Request Header Fields Too Large",
                            bodyJson = HomeAssistantApiRouter.JSON.encodeToString(
                                HaErrorResponse.serializer(),
                                HaErrorResponse("request_too_large"),
                            ),
                        ),
                    )
                    return
                }
                HeadReadResult.TimedOut -> {
                    writeResponse(
                        client,
                        HaHttpResponse(
                            statusCode = 408,
                            reasonPhrase = "Request Timeout",
                            bodyJson = HomeAssistantApiRouter.JSON.encodeToString(
                                HaErrorResponse.serializer(),
                                HaErrorResponse("request_timeout"),
                            ),
                        ),
                    )
                    return
                }
                HeadReadResult.IncompleteEof -> {
                    writeResponse(client, badRequestResponse())
                    return
                }
                HeadReadResult.Empty -> return
            }

            if (rawHeaders.any { ch -> ch.code < 0x20 && ch != '\r' && ch != '\n' && ch != '\t' || ch.code == 0x7F }) {
                writeResponse(client, badRequestResponse())
                return
            }

            val lines = rawHeaders.split("\r\n", "\n")
            val requestLine = lines.firstOrNull().orEmpty()
            if (requestLine.toByteArray(Charsets.UTF_8).size > MAX_REQUEST_LINE_BYTES) {
                writeResponse(
                    client,
                    HaHttpResponse(
                        statusCode = 431,
                        reasonPhrase = "Request Header Fields Too Large",
                        bodyJson = HomeAssistantApiRouter.JSON.encodeToString(
                            HaErrorResponse.serializer(),
                            HaErrorResponse("request_too_large"),
                        ),
                    ),
                )
                return
            }

            val parts = requestLine.split(' ')
            if (parts.size != 3 || parts.any { it.isEmpty() }) {
                writeResponse(client, badRequestResponse())
                return
            }
            val method = parts[0]
            val target = parts[1]
            val httpVersion = parts[2]
            if (httpVersion != "HTTP/1.1" && httpVersion != "HTTP/1.0") {
                writeResponse(client, badRequestResponse())
                return
            }
            if (!method.all { it in '!'..'~' }) {
                writeResponse(client, badRequestResponse())
                return
            }
            if (!target.startsWith("/")) {
                writeResponse(client, badRequestResponse())
                return
            }

            // Reject non-empty body framing headers on read-only GET requests (request-smuggling defense).
            if (hasDisallowedBodyHeaders(lines.drop(1))) {
                writeResponse(client, badRequestResponse())
                return
            }

            val response = if (method != "GET") {
                HaHttpResponse(
                    statusCode = 405,
                    reasonPhrase = "Method Not Allowed",
                    bodyJson = HomeAssistantApiRouter.JSON.encodeToString(
                        HaErrorResponse.serializer(),
                        HaErrorResponse("method_not_allowed"),
                    ),
                    extraHeaders = mapOf("Allow" to "GET"),
                )
            } else {
                val snapshot = try {
                    snapshotProvider()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Never echo exception messages or stack traces (guarantees zero secret leakage).
                    writeResponse(
                        client,
                        HaHttpResponse(
                            statusCode = 500,
                            reasonPhrase = "Internal Server Error",
                            bodyJson = HomeAssistantApiRouter.JSON.encodeToString(
                                HaErrorResponse.serializer(),
                                HaErrorResponse("internal_error"),
                            ),
                        ),
                    )
                    return
                }
                HomeAssistantApiRouter.route(method = method, rawTarget = target, snapshot = snapshot)
            }
            writeResponse(client, response)
        } catch (_: IOException) {
            // Client closed or timed out; exit cleanly.
        }
    }

    private fun hasDisallowedBodyHeaders(headerLines: List<String>): Boolean {
        for (line in headerLines) {
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim()
            if (name.equals("Transfer-Encoding", ignoreCase = true)) {
                return true
            }
            if (name.equals("Content-Length", ignoreCase = true)) {
                val len = value.toLongOrNull() ?: return true
                if (len != 0L) return true
            }
        }
        return false
    }

    private fun badRequestResponse(): HaHttpResponse = HaHttpResponse(
        statusCode = 400,
        reasonPhrase = "Bad Request",
        bodyJson = HomeAssistantApiRouter.JSON.encodeToString(
            HaErrorResponse.serializer(),
            HaErrorResponse("bad_request"),
        ),
    )

    /**
     * Reads HTTP request line and headers up to `\r\n\r\n` (or `\n\n`), enforcing both the
     * [MAX_REQUEST_BYTES] (8 KB) size cap AND a monotonic overall [deadlineNanos] slowloris budget.
     */
    private fun readBoundedHttpHead(
        client: Socket,
        input: BufferedInputStream,
        deadlineNanos: Long,
    ): HeadReadResult {
        val out = ByteArrayOutputStream(512)
        var prev3 = -1
        var prev2 = -1
        var prev1 = -1
        while (true) {
            val remainingMs = ((deadlineNanos - System.nanoTime()) / 1_000_000L).toInt()
            if (remainingMs <= 0) {
                return HeadReadResult.TimedOut
            }
            client.soTimeout = remainingMs.coerceAtLeast(1)
            val b = try {
                input.read()
            } catch (_: SocketTimeoutException) {
                return HeadReadResult.TimedOut
            }
            if (b == -1) {
                return if (out.size() == 0) HeadReadResult.Empty else HeadReadResult.IncompleteEof
            }
            if (out.size() >= MAX_REQUEST_BYTES) {
                return HeadReadResult.TooLarge
            }
            out.write(b)
            if ((prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) ||
                (prev1 == '\n'.code && b == '\n'.code)
            ) {
                return HeadReadResult.Complete(out.toString(Charsets.UTF_8.name()))
            }
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
    }

    private fun closeQuietly(socket: Socket?) {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
    }

    private fun closeQuietly(socket: ServerSocket?) {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
    }

    private fun writeResponse(client: Socket, response: HaHttpResponse) {
        val bodyBytes = response.bodyJson.toByteArray(Charsets.UTF_8)
        val headerBuilder = StringBuilder(256)
        headerBuilder.append("HTTP/1.1 ")
            .append(response.statusCode)
            .append(' ')
            .append(response.reasonPhrase)
            .append("\r\n")
        headerBuilder.append("Content-Type: application/json; charset=utf-8\r\n")
        headerBuilder.append("Content-Length: ").append(bodyBytes.size).append("\r\n")
        headerBuilder.append("Cache-Control: no-store\r\n")
        headerBuilder.append("X-Content-Type-Options: nosniff\r\n")
        headerBuilder.append("Connection: close\r\n")
        for ((k, v) in response.extraHeaders) {
            headerBuilder.append(k).append(": ").append(v).append("\r\n")
        }
        headerBuilder.append("\r\n")

        val output = client.getOutputStream()
        output.write(headerBuilder.toString().toByteArray(Charsets.UTF_8))
        output.write(bodyBytes)
        output.flush()
        try {
            client.shutdownOutput()
        } catch (_: Exception) {
        }
        // RFC 7230 §6.6 graceful half-close drain: absorb a small bounded amount of in-flight
        // client request bytes after FIN so early 403/431/408 replies don't trigger TCP RST on
        // BSD/macOS/Android loopback stacks before the client reads the JSON error body.
        try {
            client.soTimeout = 50
            val input = client.getInputStream()
            val scratch = ByteArray(1024)
            var drained = 0
            while (drained < 4096) {
                val n = input.read(scratch)
                if (n <= 0) break
                drained += n
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        const val DEFAULT_HA_PORT: Int = 47836
        const val MAX_REQUEST_BYTES: Int = 8 * 1024
        const val MAX_REQUEST_LINE_BYTES: Int = 2 * 1024
        const val DEFAULT_MAX_CONCURRENT_CONNECTIONS: Int = 16
        const val DEFAULT_HEADER_READ_DEADLINE_MILLIS: Long = 5_000L
        private const val ACCEPT_BACKLOG: Int = 32
    }
}
