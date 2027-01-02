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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Native AEMET OpenData client for Spain (Mainland, Balearics, Ceuta/Melilla, Canary Islands).
 *
 * 1. Immediately returns without network traffic or cache writes outside Spain or without a key.
 * 2. Resolves the 5-digit INE municipality code (cached on disk for 30 days under `%.4f,%.4f`):
 *    - Primary: `www.aemet.es/.../geolocalizacion?munhome=no_mun&y=<lat>&x=<lon>` (`id(\d{5})`).
 *    - Fallback: `opendata.aemet.es/opendata/api/maestro/municipios` nearest Haversine match (<= 50 km),
 *      with negative-lookup throttling and maestro failure cooldown.
 * 3. Executes AEMET's 2-step hourly forecast endpoint (`/prediccion/especifica/municipio/horaria/{id}`
 *    -> `datos` URL on `opendata.aemet.es`), honoring HTTP 429 `Retry-After` cooldowns and decoding
 *    ISO-8859-1/15 or UTF-8 responses into canonical SI [ModelForecast] points with DST-safe timestamps.
 */
class AemetClient(
    private val httpClient: OkHttpClient = SkysplitHttp.client,
    private val appStore: AppStore? = null,
    private val retryPolicy: HttpRetryPolicy = HttpRetryPolicy.DEFAULT,
) {
    private val safeHttpClient: OkHttpClient = ValidatedHttp.noRedirectClient(httpClient)
    private val maestroMutex = Mutex()
    private val rateLimitedUntilMillis = AtomicLong(0L)
    private val maestroFailureUntilMillis = AtomicLong(0L)
    private val negativeLookupCache = ConcurrentHashMap<String, Long>()

    suspend fun fetchHourlyForecast(
        city: City,
        apiKey: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): ModelForecast = withContext(Dispatchers.IO) {
        if (!AemetCoverage.isInSpain(city)) {
            return@withContext ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "Location outside Spain",
            )
        }
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "Needs AEMET API key",
            )
        }
        if (isRateLimited(nowMillis)) {
            return@withContext ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "AEMET rate limited",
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
            val metaText = executeGetText(
                url = metaUrl,
                apiKey = cleanKey,
                allowlist = HostAllowlist.AEMET_OPENDATA,
            )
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
                if (envelope.estado == 429) {
                    recordRateLimit(retryAfterHeader = null, nowMillis = nowMillis)
                }
                return@withContext ModelForecast(
                    model = WeatherModel.AEMET,
                    fetchedAtMillis = nowMillis,
                    points = emptyList(),
                    error = mapEnvelopeError(envelope.estado, envelope.descripcion, cleanKey),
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

            // Never send api_key header to AEMET's temporary signed datos URL or any redirected host.
            val hourlyText = executeGetText(
                url = datosUrl,
                apiKey = null,
                allowlist = HostAllowlist.AEMET_OPENDATA,
            )
            if (hourlyText.removePrefix("\uFEFF").trimStart().startsWith("{")) {
                val dataEnvelope = AemetParsers.parseEnvelope(hourlyText)
                if (dataEnvelope != null && dataEnvelope.estado in KEY_REFUSED) throw AemetDataRefusedException(dataEnvelope.estado)
                if (dataEnvelope != null && dataEnvelope.estado != 0) {
                    throw AemetEnvelopeException(dataEnvelope.estado, dataEnvelope.descripcion)
                }
            }
            val timeZone = TimeZone.getTimeZone(AemetCoverage.timeZoneIdFor(city.latitude, city.longitude))
            AemetParsers.parseHourlyForecast(hourlyText, timeZone = timeZone, fetchedAtMillis = nowMillis)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: CaptivePortalException) {
            ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = ForecastClient.CAPTIVE_PORTAL_ERROR,
            )
        } catch (e: AemetEnvelopeException) {
            if (e.estado == 429) {
                recordRateLimit(retryAfterHeader = null, nowMillis = nowMillis)
            }
            ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = mapEnvelopeError(e.estado, e.description, cleanKey),
            )
        } catch (e: AemetDataRefusedException) {
            ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "AEMET server error (${e.status})",
            )
        } catch (_: RedirectSecurityException) {
            ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "Unexpected AEMET data host",
            )
        } catch (e: HttpStatusException) {
            if (e.code == 429 || (e.code == 503 && !e.retryAfterHeader.isNullOrBlank())) {
                recordRateLimit(retryAfterHeader = e.retryAfterHeader, nowMillis = nowMillis)
            }
            val message = when (e.code) {
                in KEY_REFUSED -> INVALID_KEY_ERROR
                429 -> "AEMET rate limited"
                400, 404, 422 -> "Not available for this location"
                else -> "AEMET server error (${e.code})"
            }
            ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = message,
            )
        } catch (_: SocketTimeoutException) {
            ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "AEMET request timed out",
            )
        } catch (_: IOException) {
            ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "Network error",
            )
        } catch (_: Exception) {
            ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = nowMillis,
                points = emptyList(),
                error = "AEMET forecast unavailable",
            )
        }
    }

    internal suspend fun resolveMunicipalityId(
        city: City,
        apiKey: String,
        nowMillis: Long,
    ): String? {
        if (!AemetCoverage.isInSpain(city)) return null
        val cacheKey = AemetEndpoints.municipalityCacheKey(city.latitude, city.longitude)
        appStore?.readAemetMunicipalityId(cacheKey, nowMillis)?.let { return it }

        // Throttle repeated lookups for coordinates that recently resolved to no municipality.
        if (isNegativelyCached(cacheKey, nowMillis)) {
            return null
        }

        // 1. Primary: lightweight AEMET geolocation HTML lookup (never sends api_key)
        val geoId = try {
            val geoUrl = AemetEndpoints.geolocationUrl(city.latitude, city.longitude)
            val html = executeGetText(
                url = geoUrl,
                apiKey = null,
                allowlist = HostAllowlist.AEMET_GEOLOCATION,
                expectJson = false,
            )
            AemetParsers.parseGeolocationMunicipalityId(html)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
        if (geoId != null) {
            negativeLookupCache.remove(cacheKey)
            appStore?.writeAemetMunicipalityId(cacheKey, geoId, nowMillis)
            return geoId
        }

        // 2. Fallback: AEMET OpenData master municipalities list (cached 30 days, mutex-deduplicated)
        val municipalities = loadMaestroMunicipalities(apiKey = apiKey, nowMillis = nowMillis)
        if (municipalities.isEmpty()) {
            return null
        }

        val nearest = AemetParsers.findNearestMunicipality(
            latitude = city.latitude,
            longitude = city.longitude,
            municipalities = municipalities,
        )
        if (nearest != null) {
            negativeLookupCache.remove(cacheKey)
            appStore?.writeAemetMunicipalityId(cacheKey, nearest, nowMillis)
        } else {
            recordNegativeLookup(cacheKey, nowMillis)
        }
        return nearest
    }

    private suspend fun loadMaestroMunicipalities(
        apiKey: String,
        nowMillis: Long,
    ): List<AemetMaestroMunicipality> {
        appStore?.readAemetMaestroCache(nowMillis)?.let { return it }
        return maestroMutex.withLock {
            appStore?.readAemetMaestroCache(nowMillis)?.let { return@withLock it }
            if (isMaestroCooldownActive(nowMillis)) {
                return@withLock emptyList()
            }
            if (isRateLimited(nowMillis)) {
                throw HttpStatusException(429, "HTTP 429")
            }
            try {
                val maestroText = executeGetText(
                    url = AemetEndpoints.MAESTRO_MUNICIPIOS_URL,
                    apiKey = apiKey,
                    allowlist = HostAllowlist.AEMET_OPENDATA,
                )
                val trimmed = maestroText.trimStart()
                val listText = if (trimmed.startsWith("{")) {
                    val envelope = AemetParsers.parseEnvelope(maestroText)
                        ?: throw IOException("Invalid maestro envelope")
                    if (envelope.estado != 200) {
                        throw AemetEnvelopeException(envelope.estado, envelope.descripcion)
                    }
                    val datosUrl = envelope.datos?.trim()
                    if (datosUrl != null && AemetEndpoints.isAllowedDatosUrl(datosUrl)) {
                        // Never send api_key header to temporary signed datos URL.
                        executeGetText(
                            url = datosUrl,
                            apiKey = null,
                            allowlist = HostAllowlist.AEMET_OPENDATA,
                        )
                    } else {
                        throw RedirectSecurityException("Invalid maestro datos URL")
                    }
                } else {
                    maestroText
                }
                val parsed = AemetParsers.parseMaestroMunicipios(listText)
                if (parsed.isNotEmpty()) {
                    appStore?.writeAemetMaestroCache(parsed, nowMillis)
                } else {
                    maestroFailureUntilMillis.set(nowMillis + MAESTRO_FAILURE_COOLDOWN_MILLIS)
                }
                parsed
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: CaptivePortalException) {
                // Never poison maestro cooldown when a captive portal intercepts OpenData traffic.
                throw e
            } catch (e: AemetEnvelopeException) {
                // Propagate auth & rate-limit errors immediately; cool down on other envelope failures.
                if (e.estado != 401 && e.estado != 403 && e.estado != 429) {
                    maestroFailureUntilMillis.set(nowMillis + MAESTRO_FAILURE_COOLDOWN_MILLIS)
                }
                throw e
            } catch (e: HttpStatusException) {
                if (e.code != 401 && e.code != 403 && e.code != 429) {
                    maestroFailureUntilMillis.set(nowMillis + MAESTRO_FAILURE_COOLDOWN_MILLIS)
                }
                throw e
            } catch (e: Exception) {
                maestroFailureUntilMillis.set(nowMillis + MAESTRO_FAILURE_COOLDOWN_MILLIS)
                throw e
            }
        }
    }

    private fun isRateLimited(nowMillis: Long): Boolean {
        val until = rateLimitedUntilMillis.get()
        val remaining = until - nowMillis
        if (remaining in 1L..MAX_RATE_LIMIT_COOLDOWN_MILLIS) return true
        if (until != 0L) {
            rateLimitedUntilMillis.compareAndSet(until, 0L)
        }
        return false
    }

    private fun isMaestroCooldownActive(nowMillis: Long): Boolean {
        val until = maestroFailureUntilMillis.get()
        val remaining = until - nowMillis
        if (remaining in 1L..MAESTRO_FAILURE_COOLDOWN_MILLIS) return true
        if (until != 0L) {
            maestroFailureUntilMillis.compareAndSet(until, 0L)
        }
        return false
    }

    private fun isNegativelyCached(cacheKey: String, nowMillis: Long): Boolean {
        val until = negativeLookupCache[cacheKey] ?: return false
        val remaining = until - nowMillis
        if (remaining in 1L..NEGATIVE_LOOKUP_COOLDOWN_MILLIS) return true
        negativeLookupCache.remove(cacheKey, until)
        return false
    }

    private fun recordRateLimit(retryAfterHeader: String?, nowMillis: Long) {
        val clamped = RetryAfterParser.resolveCooldownMillis(
            header = retryAfterHeader,
            nowMillis = nowMillis,
            defaultMillis = DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS,
            minMillis = MIN_RATE_LIMIT_COOLDOWN_MILLIS,
            maxMillis = MAX_RATE_LIMIT_COOLDOWN_MILLIS,
        )
        val until = nowMillis + clamped
        while (true) {
            val prev = rateLimitedUntilMillis.get()
            val prevRemaining = prev - nowMillis
            if (prevRemaining in 1L..MAX_RATE_LIMIT_COOLDOWN_MILLIS && until <= prev) break
            if (rateLimitedUntilMillis.compareAndSet(prev, until)) break
        }
    }

    private fun recordNegativeLookup(cacheKey: String, nowMillis: Long) {
        if (negativeLookupCache.size >= MAX_NEGATIVE_CACHE_ENTRIES) {
            val iter = negativeLookupCache.entries.iterator()
            while (iter.hasNext()) {
                val remaining = iter.next().value - nowMillis
                if (remaining <= 0L || remaining > NEGATIVE_LOOKUP_COOLDOWN_MILLIS) iter.remove()
            }
            if (negativeLookupCache.size >= MAX_NEGATIVE_CACHE_ENTRIES) {
                negativeLookupCache.clear()
            }
        }
        negativeLookupCache[cacheKey] = nowMillis + NEGATIVE_LOOKUP_COOLDOWN_MILLIS
    }

    private fun mapEnvelopeError(estado: Int, descripcion: String?, apiKey: String): String = when (estado) {
        in KEY_REFUSED -> INVALID_KEY_ERROR
        429 -> "AEMET rate limited"
        404 -> "AEMET forecast unavailable"
        else -> SecretRedactor.sanitizeErrorMessage(
            raw = descripcion,
            fallback = "AEMET error ($estado)",
            knownSecrets = if (apiKey.isNotBlank()) listOf(apiKey) else emptyList(),
        )
    }

    private suspend fun executeGetText(
        url: String,
        apiKey: String?,
        allowlist: HostAllowlist,
        expectJson: Boolean = true,
    ): String {
        val headers = LinkedHashMap<String, String>(2).apply {
            put(
                "Accept",
                if (expectJson) "application/json" else "text/html, application/xhtml+xml;q=0.9, */*;q=0.8",
            )
            if (!apiKey.isNullOrBlank()) {
                put("api_key", apiKey)
            }
        }
        val response = try {
            retryPolicy.execute {
                ValidatedHttp.getResponse(
                    client = safeHttpClient,
                    url = url,
                    allowlist = allowlist,
                    redirectAllowlist = allowlist,
                    headers = headers,
                    maxBytes = MAX_AEMET_RESPONSE_BYTES,
                    rejectCaptivePortalHtml = expectJson,
                )
            }
        } catch (e: HttpStatusException) {
            // Without a key in the request, a refusal says nothing about the key.
            if (apiKey == null && e.code in KEY_REFUSED) throw AemetDataRefusedException(e.code)
            throw e
        }
        return AemetParsers.decodeResponseBytes(response.bytes, response.charset)
    }

    companion object {
        const val INVALID_KEY_ERROR: String = "Invalid AEMET API key"
        private val KEY_REFUSED = setOf(401, 403)
        const val DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS: Long = 60_000L
        const val MIN_RATE_LIMIT_COOLDOWN_MILLIS: Long = 15_000L
        const val MAX_RATE_LIMIT_COOLDOWN_MILLIS: Long = 10L * 60_000L
        const val NEGATIVE_LOOKUP_COOLDOWN_MILLIS: Long = 30L * 60_000L
        const val MAESTRO_FAILURE_COOLDOWN_MILLIS: Long = 5L * 60_000L
        private const val MAX_NEGATIVE_CACHE_ENTRIES: Int = 256
    }
}

/** The temporary address of the data, which takes no key, refused the request. */
private class AemetDataRefusedException(val status: Int) : IOException("AEMET data refused: $status")

private class AemetEnvelopeException(
    val estado: Int,
    val description: String?,
) : IOException("AEMET envelope error $estado")

private const val MAX_AEMET_RESPONSE_BYTES: Long = 8L * 1024L * 1024L

object AemetEndpoints {
    const val GEOLOCATION_URL: String =
        "https://www.aemet.es/es/eltiempo/prediccion/municipios/geolocalizacion"
    const val OPENDATA_BASE_URL: String = "https://opendata.aemet.es/opendata/"
    const val MAESTRO_MUNICIPIOS_URL: String =
        "https://opendata.aemet.es/opendata/api/maestro/municipios"

    /** ~11 m coordinate cache key matching macOS `AEMETMunicipalityCache.key` to prevent border/coastal collisions. */
    fun municipalityCacheKey(latitude: Double, longitude: Double): String =
        "${ForecastEndpoints.formatCoord(latitude)},${ForecastEndpoints.formatCoord(longitude)}"

    fun geolocationUrl(latitude: Double, longitude: Double): String =
        GEOLOCATION_URL.toHttpUrl().newBuilder()
            .addQueryParameter("munhome", "no_mun")
            .addQueryParameter("y", ForecastEndpoints.formatCoord(latitude))
            .addQueryParameter("x", ForecastEndpoints.formatCoord(longitude))
            .build()
            .toString()

    fun hourlyMetadataUrl(municipioId: String): String =
        "${OPENDATA_BASE_URL}api/prediccion/especifica/municipio/horaria/$municipioId"

    fun isAllowedDatosUrl(url: String): Boolean =
        runCatching { ValidatedHttp.validateUrl(url, HostAllowlist.AEMET_OPENDATA) }.isSuccess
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
 * OpenData envelope JSON, HTTP `Retry-After` headers, and DST-safe hourly forecast payloads.
 */
object AemetParsers {
    private const val KMH_TO_MS: Double = 1.0 / 3.6
    private const val MAX_FALLBACK_DISTANCE_KM: Double = 50.0
    private const val EARTH_RADIUS_KM: Double = 6371.0088
    private const val HOUR_MILLIS: Long = 3_600_000L

    private val UTC_TIME_ZONE: TimeZone = TimeZone.getTimeZone("UTC")
    private val LATIN_FALLBACK_CHARSET: Charset =
        runCatching { Charset.forName("ISO-8859-15") }.getOrElse { Charsets.ISO_8859_1 }

    private val GEO_ANCHOR_REGEX = Regex("""municipios/[^'"\s>]+-id(\d{5})\b""", RegexOption.IGNORE_CASE)
    private val GEO_ID_REGEX = Regex("""\bid(\d{5})\b""", RegexOption.IGNORE_CASE)
    private val ID_DIGITS_REGEX = Regex("""(\d{5})""")

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /**
     * Parses HTTP `Retry-After` header values (delta-seconds or RFC 7231 HTTP-date: RFC 1123,
     * RFC 850, or ANSI C asctime) into a positive delay in milliseconds relative to [nowMillis],
     * or `null` if absent, invalid, zero, or in the past.
     */
    fun parseRetryAfterMillis(header: String?, nowMillis: Long): Long? =
        RetryAfterParser.parsePositiveDelayMillis(header, nowMillis)

    /**
     * Safely decodes AEMET payloads that may arrive as ISO-8859-1 / ISO-8859-15 or UTF-8
     * (sometimes without a charset header or misdeclared as UTF-8), stripping any leading UTF-8 BOM.
     */
    fun decodeResponseBytes(bytes: ByteArray, declaredCharset: Charset? = null): String {
        if (bytes.isEmpty()) return ""
        val decoded = if (declaredCharset != null && declaredCharset != Charsets.UTF_8) {
            String(bytes, declaredCharset)
        } else {
            try {
                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                decoder.decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                String(bytes, LATIN_FALLBACK_CHARSET)
            }
        }
        return decoded.removePrefix("\uFEFF")
    }

    /**
     * Extracts the 5-digit AEMET municipality code from the geolocation HTML response.
     */
    fun parseGeolocationMunicipalityId(html: String): String? {
        if (html.isBlank()) return null
        GEO_ANCHOR_REGEX.find(html)?.groupValues?.getOrNull(1)?.let { return it }
        return GEO_ID_REGEX.find(html)?.groupValues?.getOrNull(1)
    }

    @Serializable
    private data class AemetApiEnvelopeDto(
        val estado: JsonElement? = null,
        val descripcion: String? = null,
        val datos: String? = null,
        val metadatos: String? = null,
    )

    fun parseEnvelope(jsonText: String): AemetApiEnvelope? = runCatching {
        val clean = jsonText.removePrefix("\uFEFF")
        val dto = json.decodeFromString(AemetApiEnvelopeDto.serializer(), clean)
        val parsedEstado = parseLocalizedDouble(dto.estado)?.let { value ->
            val intVal = value.toInt()
            if (kotlin.math.abs(value - intVal.toDouble()) < 1e-6) intVal else 0
        } ?: 0
        AemetApiEnvelope(
            estado = parsedEstado,
            descripcion = dto.descripcion,
            datos = dto.datos,
            metadatos = dto.metadatos,
        )
    }.getOrNull()

    @Serializable
    private data class MaestroEntryDto(
        val id: JsonElement? = null,
        val latitud_dec: JsonElement? = null,
        val longitud_dec: JsonElement? = null,
    )

    fun parseMaestroMunicipios(jsonText: String): List<AemetMaestroMunicipality> {
        val clean = jsonText.removePrefix("\uFEFF")
        if (clean.isBlank()) return emptyList()
        val entries = runCatching {
            json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(MaestroEntryDto.serializer().nullable),
                clean,
            )
        }.getOrNull() ?: return emptyList()

        val result = ArrayList<AemetMaestroMunicipality>(entries.size)
        for (entry in entries) {
            if (entry == null) continue
            val rawId = jsonElementText(entry.id) ?: continue
            val id = ID_DIGITS_REGEX.find(rawId)?.groupValues?.getOrNull(1) ?: continue
            val lat = parseLocalizedDouble(entry.latitud_dec) ?: continue
            val lon = parseLocalizedDouble(entry.longitud_dec) ?: continue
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
        val dia: List<HourlyDayDto?>? = null,
    )

    @Serializable
    private data class HourlyDayDto(
        val fecha: String? = null,
        val estadoCielo: List<ForecastDataDto?>? = null,
        val precipitacion: List<ForecastDataDto?>? = null,
        val probPrecipitacion: List<ForecastDataDto?>? = null,
        val nieve: List<ForecastDataDto?>? = null,
        val temperatura: List<ForecastDataDto?>? = null,
        val sensTermica: List<ForecastDataDto?>? = null,
        val humedadRelativa: List<ForecastDataDto?>? = null,
        val vientoAndRachaMax: List<ForecastDataDto?>? = null,
    )

    @Serializable
    private data class ForecastDataDto(
        val periodo: String? = null,
        val value: JsonElement? = null,
        val direccion: JsonElement? = null,
        val velocidad: JsonElement? = null,
    )

    fun parseHourlyForecast(
        jsonText: String,
        timeZone: TimeZone,
        fetchedAtMillis: Long,
    ): ModelForecast {
        val clean = jsonText.removePrefix("\uFEFF")
        val list = try {
            json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(HourlyResultDto.serializer().nullable),
                clean,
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
            if (result == null) continue
            for (day in result.prediccion?.dia.orEmpty()) {
                if (day == null) continue
                val dateYmd = day.fecha?.substringBefore('T')?.trim().orEmpty()
                if (dateYmd.length != 10) continue

                val skySeen = HashMap<Int, Int>()
                day.estadoCielo?.forEach { entry ->
                    if (entry == null) return@forEach
                    val ts = resolveSeriesTimestamp(dateYmd, entry.periodo, timeZone, skySeen) ?: return@forEach
                    val code = jsonElementText(entry.value)?.trim().orEmpty()
                    if (code.isNotEmpty()) {
                        skyMap[ts] = code
                        allTimes.add(ts)
                    }
                }

                val tempSeen = HashMap<Int, Int>()
                day.temperatura?.forEach { entry ->
                    if (entry == null) return@forEach
                    val ts = resolveSeriesTimestamp(dateYmd, entry.periodo, timeZone, tempSeen) ?: return@forEach
                    val value = parseLocalizedDouble(entry.value)?.takeIf { it in -100.0..70.0 } ?: return@forEach
                    tempMap[ts] = value
                    allTimes.add(ts)
                }

                val feelsSeen = HashMap<Int, Int>()
                day.sensTermica?.forEach { entry ->
                    if (entry == null) return@forEach
                    val ts = resolveSeriesTimestamp(dateYmd, entry.periodo, timeZone, feelsSeen) ?: return@forEach
                    val value = parseLocalizedDouble(entry.value)?.takeIf { it in -120.0..80.0 } ?: return@forEach
                    feelsMap[ts] = value
                    allTimes.add(ts)
                }

                val precipSeen = HashMap<Int, Int>()
                day.precipitacion?.forEach { entry ->
                    if (entry == null) return@forEach
                    val ts = resolveSeriesTimestamp(dateYmd, entry.periodo, timeZone, precipSeen) ?: return@forEach
                    val value = parsePrecipitationMm(jsonElementText(entry.value))?.takeIf { it <= 1000.0 } ?: return@forEach
                    precipMap[ts] = value
                    allTimes.add(ts)
                }

                val snowSeen = HashMap<Int, Int>()
                day.nieve?.forEach { entry ->
                    if (entry == null) return@forEach
                    val ts = resolveSeriesTimestamp(dateYmd, entry.periodo, timeZone, snowSeen) ?: return@forEach
                    val value = parsePrecipitationMm(jsonElementText(entry.value))?.takeIf { it <= 1000.0 } ?: return@forEach
                    val existing = precipMap[ts]
                    if (existing == null || value > existing) {
                        precipMap[ts] = value
                        allTimes.add(ts)
                    }
                }

                day.probPrecipitacion?.forEach { entry ->
                    if (entry == null) return@forEach
                    val value = parseLocalizedDouble(entry.value)?.takeIf { it >= -1e-6 } ?: return@forEach
                    val clamped = value.coerceIn(0.0, 100.0)
                    val periodHours = expandPeriodHours(entry.periodo)
                    for (hour in periodHours) {
                        for (ts in resolveLocalHourUtcMillisList(dateYmd, hour, timeZone)) {
                            probPrecipMap[ts] = clamped
                        }
                    }
                }

                val humiditySeen = HashMap<Int, Int>()
                day.humedadRelativa?.forEach { entry ->
                    if (entry == null) return@forEach
                    val ts = resolveSeriesTimestamp(dateYmd, entry.periodo, timeZone, humiditySeen) ?: return@forEach
                    val value = parseLocalizedDouble(entry.value)?.takeIf { it >= -1e-6 } ?: return@forEach
                    humidityMap[ts] = value.coerceIn(0.0, 100.0)
                    allTimes.add(ts)
                }

                // Track wind and gust occurrence counters separately because AEMET emits two objects
                // with the same `periodo` per hour: one for wind (`direccion`/`velocidad`) and one for gust (`value`).
                // Keep `gustSeen` aligned with `windSeen` on fall-back DST repeated hours so an omitted gust on
                // occurrence 1 never shifts occurrence 2's gust backwards by 1 hour.
                val windSeen = HashMap<Int, Int>()
                val gustSeen = HashMap<Int, Int>()
                day.vientoAndRachaMax?.forEach { entry ->
                    if (entry == null) return@forEach
                    val periodoHour = entry.periodo?.trim()?.toIntOrNull()
                    val dirText = firstNonBlankText(entry.direccion)
                    val speedText = firstNonBlankText(entry.velocidad)
                    val hasWindFields = dirText != null || speedText != null
                    val gustKmh = parseLocalizedDouble(entry.value)?.takeIf { it >= -1e-6 }?.coerceAtLeast(0.0)
                    if (hasWindFields) {
                        val ts = resolveSeriesTimestamp(dateYmd, entry.periodo, timeZone, windSeen)
                        val windOcc = periodoHour?.let { windSeen[it] } ?: 0
                        if (ts != null) {
                            var touched = false
                            if (dirText != null) {
                                parseSpanishWindDirectionDeg(dirText)?.let { deg ->
                                    windDirMap[ts] = deg
                                    touched = true
                                }
                            }
                            if (speedText != null) {
                                parseLocalizedDouble(speedText)?.takeIf { it >= -1e-6 }?.coerceAtLeast(0.0)?.let { speedKmh ->
                                    val speedMs = speedKmh * KMH_TO_MS
                                    if (speedMs <= 150.0) {
                                        windSpeedMap[ts] = speedMs
                                        touched = true
                                    }
                                }
                            }
                            if (gustKmh != null) {
                                val gustMs = gustKmh * KMH_TO_MS
                                if (gustMs <= 150.0) {
                                    windGustMap[ts] = gustMs
                                    touched = true
                                }
                                if (periodoHour != null) {
                                    gustSeen[periodoHour] = maxOf(gustSeen[periodoHour] ?: 0, windOcc)
                                }
                            } else if (periodoHour != null && windOcc > 1) {
                                // A new occurrence started without a gust on the previous occurrence; keep any
                                // following standalone gust entry aligned to this occurrence.
                                gustSeen[periodoHour] = maxOf(gustSeen[periodoHour] ?: 0, windOcc - 1)
                            }
                            if (touched) allTimes.add(ts)
                        }
                    } else if (gustKmh != null) {
                        val ts = resolveSeriesTimestamp(dateYmd, entry.periodo, timeZone, gustSeen)
                        val gustMs = gustKmh * KMH_TO_MS
                        if (ts != null && gustMs <= 150.0) {
                            windGustMap[ts] = gustMs
                            allTimes.add(ts)
                        }
                    }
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

        while (points.isNotEmpty()) {
            val last = points.last()
            val hasData = last.temperatureC != null ||
                last.windSpeedMs != null ||
                last.windGustsMs != null ||
                last.precipitationMm != null ||
                last.cloudCoverPct != null ||
                last.humidityPct != null
            if (!hasData) points.removeAt(points.lastIndex) else break
        }

        if (points.isEmpty()) {
            return ModelForecast(
                model = WeatherModel.AEMET,
                fetchedAtMillis = fetchedAtMillis,
                points = emptyList(),
                error = "No AEMET forecast data",
            )
        }

        return ModelForecast(
            model = WeatherModel.AEMET,
            fetchedAtMillis = fetchedAtMillis,
            points = points,
            error = null,
        )
    }

    private fun jsonElementText(element: JsonElement?): String? =
        (element as? JsonPrimitive)?.contentOrNull

    private fun firstNonBlankText(element: JsonElement?): String? = when (element) {
        is JsonPrimitive -> element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        is JsonArray -> element.firstNotNullOfOrNull { item ->
            (item as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }
        else -> null
    }

    private fun parseLocalizedDouble(element: JsonElement?): Double? =
        parseLocalizedDouble(jsonElementText(element))

    internal fun parseLocalizedDouble(raw: String?): Double? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val parsed = text.replace(',', '.').toDoubleOrNull() ?: return null
        return if (parsed.isFinite()) parsed else null
    }

    /**
     * Parses AEMET precipitation strings: `"Ip"` (inapreciable / trace) -> `0.0`, non-negative numbers -> mm,
     * and clearly negative corrupt values (`< -1e-6`) -> `null`.
     */
    fun parsePrecipitationMm(raw: String?): Double? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text.equals("Ip", ignoreCase = true)) return 0.0
        val parsed = parseLocalizedDouble(text) ?: return null
        return if (parsed >= -1e-6) parsed.coerceAtLeast(0.0) else null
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
     * Matches `mac-companion/Sources/Core/AEMET.swift` identically.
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
                code.startsWith("8") -> SkyMapping(cloudCoverPct = 60.0, wmoCode = 45)
                else -> null
            }
        }
    }

    private fun resolveSeriesTimestamp(
        dateYmd: String,
        periodo: String?,
        timeZone: TimeZone,
        seenCounts: MutableMap<Int, Int>,
    ): Long? {
        val text = periodo?.trim().orEmpty()
        if (text.length < 2) return null
        val hour = text.substring(0, 2).toIntOrNull() ?: return null
        val candidates = resolveLocalHourUtcMillisList(dateYmd, hour, timeZone)
        if (candidates.isEmpty()) return null
        val occurrence = seenCounts[hour] ?: 0
        seenCounts[hour] = occurrence + 1
        return candidates[occurrence.coerceAtMost(candidates.lastIndex)]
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

    /**
     * Resolves a local wall-clock `(dateYmd, hourOffset)` in [timeZone] to all valid UTC epoch
     * millisecond instants in strictly increasing order:
     * - Normal hour: 1 instant.
     * - Spring-forward nonexistent gap hour (e.g., `02:00` in `Europe/Madrid` or `01:00` in
     *   `Atlantic/Canary`): empty list (skipped so it never overwrites the following hour).
     * - Fall-back repeated hour (e.g., `02:00` in `Europe/Madrid` or `01:00` in `Atlantic/Canary`):
     *   2 instants `[dstInstant, standardInstant]` separated by 1 hour.
     */
    internal fun resolveLocalHourUtcMillisList(
        dateYmd: String,
        hourOffset: Int,
        timeZone: TimeZone,
    ): List<Long> {
        val parts = dateYmd.split('-')
        if (parts.size != 3) return emptyList()
        val year = parts[0].toIntOrNull() ?: return emptyList()
        val month = parts[1].toIntOrNull() ?: return emptyList()
        val day = parts[2].toIntOrNull() ?: return emptyList()
        if (month !in 1..12 || day !in 1..31 || hourOffset < 0 || hourOffset > 30) return emptyList()

        val utcCal = Calendar.getInstance(UTC_TIME_ZONE, Locale.ROOT).apply {
            isLenient = false
            clear()
            set(year, month - 1, day, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val baseDayUtc = try {
            utcCal.timeInMillis
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        val wallAsUtcMillis = baseDayUtc + hourOffset.toLong() * HOUR_MILLIS

        val offBefore = timeZone.getOffset(wallAsUtcMillis - 12L * HOUR_MILLIS)
        val offAfter = timeZone.getOffset(wallAsUtcMillis + 12L * HOUR_MILLIS)
        val candidateOffsets = when {
            offBefore == offAfter -> intArrayOf(offBefore)
            offBefore > offAfter -> intArrayOf(offBefore, offAfter)
            else -> intArrayOf(offAfter, offBefore)
        }

        val results = ArrayList<Long>(2)
        for (offset in candidateOffsets) {
            val candidateUtc = wallAsUtcMillis - offset.toLong()
            if (timeZone.getOffset(candidateUtc) == offset) {
                results.add(candidateUtc)
            }
        }
        return results
    }

    internal fun localHourToUtcMillis(dateYmd: String, hourOffset: Int, timeZone: TimeZone): Long? =
        resolveLocalHourUtcMillisList(dateYmd, hourOffset, timeZone).firstOrNull()
}
