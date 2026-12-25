package io.github.brunoalumn.skysplit.data.network

import io.github.brunoalumn.skysplit.core.engine.SolarCalculator
import io.github.brunoalumn.skysplit.core.model.AemetCoverage
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.store.AemetMaestroMunicipality
import io.github.brunoalumn.skysplit.data.store.AppStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Native AEMET OpenData client for Spain (Mainland, Balearics, Ceuta/Melilla, Canary Islands).
 *
 * 1. Resolves the 5-digit municipality code (cached on disk for 30 days):
 *    - Primary: `www.aemet.es/.../geolocalizacion?munhome=no_mun&y=<lat>&x=<lon>` (`id(\d{5})`).
 *    - Fallback: `opendata.aemet.es/opendata/api/maestro/municipios` nearest Haversine match.
 * 2. Executes AEMET's 2-step hourly forecast endpoint (`/prediccion/especifica/municipio/horaria/{id}`
 *    -> `datos` URL), decoding ISO-8859-1 / UTF-8 responses safely into canonical SI [ModelForecast] points.
 */
class AemetClient(
    private val httpClient: OkHttpClient = SkysplitHttp.client,
    private val appStore: AppStore? = null,
) {
    suspend fun fetchHourlyForecast(
        city: City,
        apiKey: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): ModelForecast = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "Needs AEMET API key",
            )
        }
        try {
            val municipioId = resolveMunicipalityId(city, cleanKey, nowMillis)
                ?: return@withContext ModelForecast(
                    model = WeatherModel.AEMET,
                    fetchedAtMillis = nowMillis,
                    points = emptyList(),
                    error = "Location outside AEMET municipalities",
                )

            val metaUrl = AemetEndpoints.hourlyMetadataUrl(municipioId)
            val metaText = executeGetText(metaUrl, apiKey = cleanKey)
            val envelope = AemetParsers.parseEnvelope(metaText)
            if (envelope == null) {
                return@withContext ModelForecast(
                    model = WeatherModel.AEMET,
                    fetchedAtMillis = nowMillis,
                    points = emptyList(),
                    error = "Invalid AEMET response",
                )
            }
            if (envelope.estado != 200 || envelope.datos.isNullOrBlank()) {
                val message = when (envelope.estado) {
                    401, 403 -> "Invalid AEMET API key"
                    429 -> "AEMET rate limited"
                    404 -> "AEMET forecast unavailable"
                    else -> envelope.descripcion?.takeIf { it.isNotBlank() } ?: "AEMET error (${envelope.estado})"
                }
                return@withContext ModelForecast(
                    model = WeatherModel.AEMET,
                    fetchedAtMillis = nowMillis,
                    points = emptyList(),
                    error = message,
                )
            }
            val datosUrl = envelope.datos.trim()
            if (!AemetEndpoints.isAllowedDatosUrl(datosUrl)) {
                return@withContext ModelForecast(
                    model = WeatherModel.AEMET,
                    fetchedAtMillis = nowMillis,
                    points = emptyList(),
                    error = "Unexpected AEMET data host",
                )
            }

            val hourlyText = executeGetText(datosUrl, apiKey = cleanKey)
            val timeZone = TimeZone.getTimeZone(AemetCoverage.timeZoneIdFor(city.latitude, city.longitude))
            AemetParsers.parseHourlyForecast(hourlyText, timeZone = timeZone, fetchedAtMillis = nowMillis)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: HttpStatusException) {
            val message = when (e.code) {
                401, 403 -> "Invalid AEMET API key"
                429 -> "AEMET rate limited"
                in 400..499 -> "Not available for this location"
                else -> "AEMET server error (${e.code})"
            }
            ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = message,
            )
        } catch (e: Exception) {
            ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = e.message?.takeIf { it.isNotBlank() } ?: "Network error",
            )
        }
    }

    internal suspend fun resolveMunicipalityId(
        city: City,
        apiKey: String,
        nowMillis: Long,
    ): String? {
        val coordKey = city.coordKey
        appStore?.readAemetMunicipalityId(coordKey, nowMillis)?.let { return it }

        // 1. Primary: lightweight AEMET geolocation HTML lookup
        val geoId = runCatching {
            val geoUrl = AemetEndpoints.geolocationUrl(city.latitude, city.longitude)
            val html = executeGetText(geoUrl, apiKey = null)
            AemetParsers.parseGeolocationMunicipalityId(html)
        }.getOrNull()
        if (geoId != null) {
            appStore?.writeAemetMunicipalityId(coordKey, geoId, nowMillis)
            return geoId
        }

        // 2. Fallback: AEMET OpenData master municipalities list (cached 30 days)
        val cachedList = appStore?.readAemetMaestroCache(nowMillis)
        val municipalities = if (cachedList != null) {
            cachedList
        } else {
            val maestroText = executeGetText(AemetEndpoints.MAESTRO_MUNICIPIOS_URL, apiKey = apiKey)
            val trimmed = maestroText.trimStart()
            val listText = if (trimmed.startsWith("{")) {
                val envelope = AemetParsers.parseEnvelope(maestroText)
                val datosUrl = envelope?.datos?.trim()
                if (envelope?.estado == 200 && datosUrl != null && AemetEndpoints.isAllowedDatosUrl(datosUrl)) {
                    executeGetText(datosUrl, apiKey = apiKey)
                } else {
                    ""
                }
            } else {
                maestroText
            }
            val parsed = AemetParsers.parseMaestroMunicipios(listText)
            if (parsed.isNotEmpty()) {
                appStore?.writeAemetMaestroCache(parsed, nowMillis)
            }
            parsed
        }

        val nearest = AemetParsers.findNearestMunicipality(
            latitude = city.latitude,
            longitude = city.longitude,
            municipalities = municipalities,
        )
        if (nearest != null) {
            appStore?.writeAemetMunicipalityId(coordKey, nearest, nowMillis)
        }
        return nearest
    }

    private suspend fun executeGetText(url: String, apiKey: String?): String {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/html;q=0.9, */*;q=0.8")
            .get()
        if (!apiKey.isNullOrBlank()) {
            builder.header("api_key", apiKey)
        }
        val (bytes, charset) = httpClient.newCall(builder.build()).awaitBytesAndCharset()
        return AemetParsers.decodeResponseBytes(bytes, charset)
    }
}

internal suspend fun Call.awaitBytesAndCharset(): Pair<ByteArray, Charset?> = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            response.use { res ->
                val raw = try {
                    res.body.bytes()
                } catch (e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                    return
                }
                if (!res.isSuccessful) {
                    if (cont.isActive) {
                        cont.resumeWithException(HttpStatusException(res.code, "HTTP ${res.code}"))
                    }
                } else if (cont.isActive) {
                    val declaredCharset = res.body.contentType()?.charset()
                    cont.resume(raw to declaredCharset)
                }
            }
        }
    })
}

object AemetEndpoints {
    const val GEOLOCATION_URL: String =
        "https://www.aemet.es/es/eltiempo/prediccion/municipios/geolocalizacion"
    const val OPENDATA_BASE_URL: String = "https://opendata.aemet.es/opendata/"
    const val MAESTRO_MUNICIPIOS_URL: String =
        "https://opendata.aemet.es/opendata/api/maestro/municipios"

    fun geolocationUrl(latitude: Double, longitude: Double): String =
        GEOLOCATION_URL.toHttpUrl().newBuilder()
            .addQueryParameter("munhome", "no_mun")
            .addQueryParameter("y", ForecastEndpoints.formatCoord(latitude))
            .addQueryParameter("x", ForecastEndpoints.formatCoord(longitude))
            .build()
            .toString()

    fun hourlyMetadataUrl(municipioId: String): String =
        "${OPENDATA_BASE_URL}api/prediccion/especifica/municipio/horaria/$municipioId"

    fun isAllowedDatosUrl(url: String): Boolean {
        val parsed = runCatching { url.toHttpUrl() }.getOrNull() ?: return false
        return parsed.isHttps && parsed.host.equals("opendata.aemet.es", ignoreCase = true)
    }
}

@Serializable
data class AemetApiEnvelope(
    val estado: Int = 0,
    val descripcion: String? = null,
    val datos: String? = null,
    val metadatos: String? = null,
)

/**
 * Pure, API-24-safe parsers for AEMET geolocation HTML, OpenData maestro municipalities,
 * OpenData envelope JSON, and hourly forecast payloads.
 */
object AemetParsers {
    private const val KMH_TO_MS: Double = 1.0 / 3.6
    private const val MAX_FALLBACK_DISTANCE_KM: Double = 100.0
    private const val EARTH_RADIUS_KM: Double = 6371.0088

    private val GEO_ANCHOR_REGEX = Regex("""municipios/[^'"\s>]+-id(\d{5})\b""", RegexOption.IGNORE_CASE)
    private val GEO_ID_REGEX = Regex("""\bid(\d{5})\b""", RegexOption.IGNORE_CASE)
    private val ID_DIGITS_REGEX = Regex("""(\d{5})""")

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /**
     * Safely decodes AEMET payloads that may arrive as ISO-8859-1 / ISO-8859-15 or UTF-8
     * (sometimes without a charset header).
     */
    fun decodeResponseBytes(bytes: ByteArray, declaredCharset: Charset? = null): String {
        if (bytes.isEmpty()) return ""
        if (declaredCharset != null) {
            return String(bytes, declaredCharset)
        }
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charsets.ISO_8859_1)
        }
    }

    /**
     * Extracts the 5-digit AEMET municipality code from the geolocation HTML response.
     */
    fun parseGeolocationMunicipalityId(html: String): String? {
        if (html.isBlank()) return null
        GEO_ANCHOR_REGEX.find(html)?.groupValues?.getOrNull(1)?.let { return it }
        return GEO_ID_REGEX.find(html)?.groupValues?.getOrNull(1)
    }

    fun parseEnvelope(jsonText: String): AemetApiEnvelope? = runCatching {
        json.decodeFromString(AemetApiEnvelope.serializer(), jsonText)
    }.getOrNull()

    @Serializable
    private data class MaestroEntryDto(
        val id: String? = null,
        val latitud_dec: JsonElement? = null,
        val longitud_dec: JsonElement? = null,
    )

    fun parseMaestroMunicipios(jsonText: String): List<AemetMaestroMunicipality> {
        if (jsonText.isBlank()) return emptyList()
        val entries = runCatching {
            json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(MaestroEntryDto.serializer()), jsonText)
        }.getOrNull() ?: return emptyList()

        val result = ArrayList<AemetMaestroMunicipality>(entries.size)
        for (entry in entries) {
            val rawId = entry.id ?: continue
            val id = ID_DIGITS_REGEX.find(rawId)?.groupValues?.getOrNull(1) ?: continue
            val lat = (entry.latitud_dec as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull() ?: continue
            val lon = (entry.longitud_dec as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull() ?: continue
            if (lat in -90.0..90.0 && lon in -180.0..180.0) {
                result.add(AemetMaestroMunicipality(id = id, latitude = lat, longitude = lon))
            }
        }
        return result
    }

    fun findNearestMunicipality(
        latitude: Double,
        longitude: Double,
        municipalities: List<AemetMaestroMunicipality>,
        maxDistanceKm: Double = MAX_FALLBACK_DISTANCE_KM,
    ): String? {
        var bestId: String? = null
        var bestDistanceKm = Double.POSITIVE_INFINITY
        for (item in municipalities) {
            val dist = haversineKm(latitude, longitude, item.latitude, item.longitude)
            if (dist < bestDistanceKm) {
                bestDistanceKm = dist
                bestId = item.id
            }
        }
        return if (bestDistanceKm <= maxDistanceKm) bestId else null
    }

    internal fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2.0) * sin(dLat / 2.0) +
            cos(rLat1) * cos(rLat2) * sin(dLon / 2.0) * sin(dLon / 2.0)
        return 2.0 * EARTH_RADIUS_KM * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    // MARK: - Hourly Forecast JSON

    @Serializable
    private data class HourlyResultDto(
        val prediccion: HourlyPredictionDto? = null,
    )

    @Serializable
    private data class HourlyPredictionDto(
        val dia: List<HourlyDayDto>? = null,
    )

    @Serializable
    private data class HourlyDayDto(
        val fecha: String? = null,
        val estadoCielo: List<ForecastDataDto>? = null,
        val precipitacion: List<ForecastDataDto>? = null,
        val probPrecipitacion: List<ForecastDataDto>? = null,
        val nieve: List<ForecastDataDto>? = null,
        val temperatura: List<ForecastDataDto>? = null,
        val sensTermica: List<ForecastDataDto>? = null,
        val humedadRelativa: List<ForecastDataDto>? = null,
        val vientoAndRachaMax: List<ForecastDataDto>? = null,
    )

    @Serializable
    private data class ForecastDataDto(
        val periodo: String? = null,
        val value: String? = null,
        val direccion: List<String>? = null,
        val velocidad: List<String>? = null,
    )

    fun parseHourlyForecast(
        jsonText: String,
        timeZone: TimeZone,
        fetchedAtMillis: Long,
    ): ModelForecast {
        val list = try {
            json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(HourlyResultDto.serializer()),
                jsonText,
            )
        } catch (_: Exception) {
            return ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = fetchedAtMillis,
                points = emptyList(),
                error = "Invalid AEMET hourly response",
            )
        }

        val skyMap = HashMap<Long, String>()
        val tempMap = HashMap<Long, Double>()
        val feelsMap = HashMap<Long, Double>()
        val precipMap = HashMap<Long, Double>()
        val probPrecipMap = HashMap<Long, Double>()
        val humidityMap = HashMap<Long, Double>()
        val windSpeedMap = HashMap<Long, Double>()
        val windGustMap = HashMap<Long, Double>()
        val windDirMap = HashMap<Long, Double>()
        val allTimes = LinkedHashSet<Long>()

        for (result in list) {
            for (day in result.prediccion?.dia.orEmpty()) {
                val dateYmd = day.fecha?.substringBefore('T')?.trim().orEmpty()
                if (dateYmd.length != 10) continue

                day.estadoCielo?.forEach { entry ->
                    val ts = parseHourPeriodoMillis(dateYmd, entry.periodo, timeZone) ?: return@forEach
                    val code = entry.value?.trim().orEmpty()
                    if (code.isNotEmpty()) {
                        skyMap[ts] = code
                        allTimes.add(ts)
                    }
                }
                day.temperatura?.forEach { entry ->
                    val ts = parseHourPeriodoMillis(dateYmd, entry.periodo, timeZone) ?: return@forEach
                    val value = entry.value?.trim()?.toDoubleOrNull() ?: return@forEach
                    tempMap[ts] = value
                    allTimes.add(ts)
                }
                day.sensTermica?.forEach { entry ->
                    val ts = parseHourPeriodoMillis(dateYmd, entry.periodo, timeZone) ?: return@forEach
                    val value = entry.value?.trim()?.toDoubleOrNull() ?: return@forEach
                    feelsMap[ts] = value
                    allTimes.add(ts)
                }
                day.precipitacion?.forEach { entry ->
                    val ts = parseHourPeriodoMillis(dateYmd, entry.periodo, timeZone) ?: return@forEach
                    val value = parsePrecipitationMm(entry.value) ?: return@forEach
                    precipMap[ts] = value
                    allTimes.add(ts)
                }
                day.nieve?.forEach { entry ->
                    val ts = parseHourPeriodoMillis(dateYmd, entry.periodo, timeZone) ?: return@forEach
                    val value = parsePrecipitationMm(entry.value) ?: return@forEach
                    if (!precipMap.containsKey(ts)) {
                        precipMap[ts] = value
                        allTimes.add(ts)
                    }
                }
                day.probPrecipitacion?.forEach { entry ->
                    val value = entry.value?.trim()?.toDoubleOrNull() ?: return@forEach
                    val periodHours = expandPeriodHours(entry.periodo)
                    for (hour in periodHours) {
                        val ts = localHourToUtcMillis(dateYmd, hour, timeZone) ?: continue
                        probPrecipMap[ts] = value.coerceIn(0.0, 100.0)
                    }
                }
                day.humedadRelativa?.forEach { entry ->
                    val ts = parseHourPeriodoMillis(dateYmd, entry.periodo, timeZone) ?: return@forEach
                    val value = entry.value?.trim()?.toDoubleOrNull() ?: return@forEach
                    humidityMap[ts] = value.coerceIn(0.0, 100.0)
                    allTimes.add(ts)
                }
                day.vientoAndRachaMax?.forEach { entry ->
                    val ts = parseHourPeriodoMillis(dateYmd, entry.periodo, timeZone) ?: return@forEach
                    var touched = false
                    entry.direccion?.firstOrNull()?.let { dir ->
                        parseSpanishWindDirectionDeg(dir)?.let { deg ->
                            windDirMap[ts] = deg
                            touched = true
                        }
                    }
                    entry.velocidad?.firstOrNull()?.trim()?.toDoubleOrNull()?.let { speedKmh ->
                        windSpeedMap[ts] = speedKmh * KMH_TO_MS
                        touched = true
                    }
                    entry.value?.trim()?.toDoubleOrNull()?.let { gustKmh ->
                        windGustMap[ts] = gustKmh * KMH_TO_MS
                        touched = true
                    }
                    if (touched) allTimes.add(ts)
                }
            }
        }

        if (allTimes.isEmpty()) {
            return ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = fetchedAtMillis,
                points = emptyList(),
                error = "No AEMET forecast data",
            )
        }

        val sortedTimes = allTimes.sorted()
        val points = ArrayList<ForecastPoint>(sortedTimes.size)
        for (ts in sortedTimes) {
            val tempC = tempMap[ts]
            val humidityPct = humidityMap[ts]
            val dewPointC = if (tempC != null && humidityPct != null) {
                SolarCalculator.dewPointFromHumidity(tempC, humidityPct)
            } else {
                null
            }
            val sky = mapEstadoCielo(skyMap[ts])

            points.add(
                ForecastPoint(
                    epochMillis = ts,
                    temperatureC = tempC,
                    apparentTemperatureC = feelsMap[ts],
                    dewPointC = dewPointC,
                    windSpeedMs = windSpeedMap[ts],
                    windGustsMs = windGustMap[ts],
                    windDirectionDeg = windDirMap[ts],
                    precipitationMm = precipMap[ts],
                    precipitationProbabilityPct = probPrecipMap[ts],
                    cloudCoverPct = sky?.cloudCoverPct,
                    humidityPct = humidityPct,
                    weatherCode = sky?.wmoCode,
                    precipitationStepHours = 1,
                ),
            )
        }

        return ModelForecast(
            model = WeatherModel.AEMET,
            fetchedAtMillis = fetchedAtMillis,
            points = points,
            error = null,
        )
    }

    /**
     * Parses AEMET precipitation strings: `"Ip"` (inapreciable / trace) -> `0.0`, numeric strings -> mm.
     */
    fun parsePrecipitationMm(raw: String?): Double? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text.equals("Ip", ignoreCase = true)) return 0.0
        return text.replace(',', '.').toDoubleOrNull()?.coerceAtLeast(0.0)
    }

    /**
     * Maps Spanish AEMET wind compass abbreviations (`N`, `NE`, `E`, `SE`, `S`, `SO`, `O`, `NO`,
     * 16-point variants, and English `W`/`SW`/`NW` aliases) to meteorological degrees (`0..360`).
     * `"C"` (Calma) returns `null`.
     */
    fun parseSpanishWindDirectionDeg(raw: String?): Double? {
        return when (raw?.trim()?.uppercase(Locale.ROOT)) {
            "N" -> 0.0
            "NNE" -> 22.5
            "NE" -> 45.0
            "ENE" -> 67.5
            "E" -> 90.0
            "ESE" -> 112.5
            "SE" -> 135.0
            "SSE" -> 157.5
            "S" -> 180.0
            "SSO", "SSW" -> 202.5
            "SO", "SW" -> 225.0
            "OSO", "WSW" -> 247.5
            "O", "W" -> 270.0
            "ONO", "WNW" -> 292.5
            "NO", "NW" -> 315.0
            "NNO", "NNW" -> 337.5
            "C", "", null -> null
            else -> null
        }
    }

    data class SkyMapping(
        val cloudCoverPct: Double,
        val wmoCode: Int,
    )

    /**
     * Maps AEMET `estadoCielo` codes (e.g. `"11"`, `"11n"`, `"14"`, `"25"`, `"43"`, `"51"`, `"81"`)
     * to estimated cloud cover percentage (`0..100`) and WMO weather interpretation code.
     */
    fun mapEstadoCielo(rawCode: String?): SkyMapping? {
        val code = rawCode?.trim()?.lowercase(Locale.ROOT)?.removeSuffix("n").orEmpty()
        if (code.isEmpty()) return null
        return when (code) {
            "11" -> SkyMapping(cloudCoverPct = 0.0, wmoCode = 0)
            "12" -> SkyMapping(cloudCoverPct = 25.0, wmoCode = 1)
            "13" -> SkyMapping(cloudCoverPct = 50.0, wmoCode = 2)
            "14" -> SkyMapping(cloudCoverPct = 75.0, wmoCode = 3)
            "15" -> SkyMapping(cloudCoverPct = 90.0, wmoCode = 3)
            "16" -> SkyMapping(cloudCoverPct = 100.0, wmoCode = 3)
            "17" -> SkyMapping(cloudCoverPct = 35.0, wmoCode = 2)
            "43" -> SkyMapping(cloudCoverPct = 55.0, wmoCode = 51)
            "44" -> SkyMapping(cloudCoverPct = 75.0, wmoCode = 51)
            "45" -> SkyMapping(cloudCoverPct = 90.0, wmoCode = 53)
            "46" -> SkyMapping(cloudCoverPct = 100.0, wmoCode = 53)
            "23" -> SkyMapping(cloudCoverPct = 60.0, wmoCode = 61)
            "24" -> SkyMapping(cloudCoverPct = 80.0, wmoCode = 61)
            "25" -> SkyMapping(cloudCoverPct = 92.0, wmoCode = 63)
            "26" -> SkyMapping(cloudCoverPct = 100.0, wmoCode = 63)
            "27" -> SkyMapping(cloudCoverPct = 80.0, wmoCode = 80)
            "71" -> SkyMapping(cloudCoverPct = 60.0, wmoCode = 71)
            "72" -> SkyMapping(cloudCoverPct = 80.0, wmoCode = 71)
            "73" -> SkyMapping(cloudCoverPct = 92.0, wmoCode = 71)
            "74" -> SkyMapping(cloudCoverPct = 100.0, wmoCode = 71)
            "33" -> SkyMapping(cloudCoverPct = 60.0, wmoCode = 73)
            "34" -> SkyMapping(cloudCoverPct = 80.0, wmoCode = 73)
            "35" -> SkyMapping(cloudCoverPct = 92.0, wmoCode = 75)
            "36" -> SkyMapping(cloudCoverPct = 100.0, wmoCode = 75)
            "51", "61" -> SkyMapping(cloudCoverPct = 70.0, wmoCode = 95)
            "52", "62" -> SkyMapping(cloudCoverPct = 85.0, wmoCode = 95)
            "53", "63" -> SkyMapping(cloudCoverPct = 95.0, wmoCode = 95)
            "54", "64" -> SkyMapping(cloudCoverPct = 100.0, wmoCode = 95)
            "81" -> SkyMapping(cloudCoverPct = 90.0, wmoCode = 45)
            "82" -> SkyMapping(cloudCoverPct = 60.0, wmoCode = 45)
            "83" -> SkyMapping(cloudCoverPct = 30.0, wmoCode = 45)
            else -> when {
                code.startsWith("2") -> SkyMapping(cloudCoverPct = 80.0, wmoCode = 61)
                code.startsWith("3") -> SkyMapping(cloudCoverPct = 85.0, wmoCode = 73)
                code.startsWith("4") -> SkyMapping(cloudCoverPct = 75.0, wmoCode = 51)
                code.startsWith("5") || code.startsWith("6") -> SkyMapping(cloudCoverPct = 85.0, wmoCode = 95)
                code.startsWith("7") -> SkyMapping(cloudCoverPct = 80.0, wmoCode = 71)
                else -> null
            }
        }
    }

    private fun parseHourPeriodoMillis(dateYmd: String, periodo: String?, timeZone: TimeZone): Long? {
        val text = periodo?.trim().orEmpty()
        if (text.length < 2) return null
        val hour = text.substring(0, 2).toIntOrNull() ?: return null
        return localHourToUtcMillis(dateYmd, hour, timeZone)
    }

    /**
     * Expands AEMET 6-hour probability windows (`"0107"`, `"0713"`, `"1319"`, `"1901"`, or `"01-07"`)
     * into individual local hour indices relative to [dateYmd] (allowing `24` for next-day hour 0).
     */
    private fun expandPeriodHours(periodo: String?): List<Int> {
        val clean = periodo?.trim()?.replace("-", "").orEmpty()
        if (clean.length == 2) {
            val h = clean.toIntOrNull() ?: return emptyList()
            return if (h in 0..24) listOf(h) else emptyList()
        }
        if (clean.length == 4) {
            val start = clean.substring(0, 2).toIntOrNull() ?: return emptyList()
            val rawEnd = clean.substring(2, 4).toIntOrNull() ?: return emptyList()
            if (start !in 0..23 || rawEnd !in 0..24) return emptyList()
            val end = if (rawEnd <= start) rawEnd + 24 else rawEnd
            val hours = ArrayList<Int>((end - start).coerceAtLeast(1))
            for (h in start until end) {
                hours.add(h)
            }
            return hours
        }
        return emptyList()
    }

    internal fun localHourToUtcMillis(dateYmd: String, hourOffset: Int, timeZone: TimeZone): Long? {
        val parts = dateYmd.split('-')
        if (parts.size != 3) return null
        val year = parts[0].toIntOrNull() ?: return null
        val month = parts[1].toIntOrNull() ?: return null
        val day = parts[2].toIntOrNull() ?: return null
        if (month !in 1..12 || day !in 1..31 || hourOffset < 0 || hourOffset > 30) return null

        val extraDays = hourOffset / 24
        val localHour = hourOffset % 24
        val cal = Calendar.getInstance(timeZone, Locale.ROOT).apply {
            clear()
            set(year, month - 1, day, localHour, 0, 0)
            set(Calendar.MILLISECOND, 0)
            if (extraDays > 0) {
                add(Calendar.DAY_OF_MONTH, extraDays)
            }
        }
        return cal.timeInMillis
    }
}
