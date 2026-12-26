package io.github.brunoalumn.skysplit.data.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ThreadLocalRandom
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToLong

/**
 * Thrown when an initial URL or HTTP redirect violates HTTPS, host allowlist, credential-free URL,
 * or hop-count security policy. Never retried.
 */
class RedirectSecurityException(message: String) : IOException(message)

/**
 * Thrown when an expected JSON or binary tile endpoint returns an HTTP 200 HTML captive-portal
 * or proxy sign-in page. Never retried, never cached, and never poisons 429 cooldowns.
 */
class CaptivePortalException(message: String = "Network sign-in required") : IOException(message)

/**
 * Thrown when a radar/map tile endpoint returns non-raster bytes (e.g. JSON error, SVG, corrupt data).
 * Never retried and never cached to disk.
 */
class InvalidTilePayloadException(message: String = "Invalid tile image payload") : IOException(message)

/**
 * Pure, deterministic HTTP payload validators parity-aligned with `mac-companion/Sources/Core/NetworkSecurity.swift`.
 */
object ResponseValidation {
    private const val SNIFF_LIMIT_BYTES = 512

    /**
     * Detects HTTP 200 HTML captive-portal / proxy interception pages by inspecting `Content-Type`
     * (`text/html`, `application/xhtml+xml`) and sniffing the leading payload bytes (after optional
     * UTF-8 BOM and ASCII whitespace) for HTML document prefixes.
     */
    fun isCaptivePortalHtml(contentType: String?, bytes: ByteArray): Boolean {
        val mediaType = contentType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.ROOT)
        if (mediaType == "text/html" || mediaType == "application/xhtml+xml") {
            return true
        }
        if (bytes.isEmpty()) return false

        var offset = 0
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            offset = 3
        }
        val limit = minOf(bytes.size, offset + SNIFF_LIMIT_BYTES)
        while (offset < limit) {
            val b = bytes[offset].toInt() and 0xFF
            if (b == 0x20 || b == 0x09 || b == 0x0A || b == 0x0D || b == 0x0C) {
                offset++
            } else {
                break
            }
        }
        if (offset >= limit) return false

        // Fast reject: JSON objects/arrays and binary images never start with '<' (0x3C).
        if (bytes[offset] != '<'.code.toByte()) return false

        val snippet = String(bytes, offset, limit - offset, Charsets.ISO_8859_1)
            .lowercase(Locale.ROOT)
        if (snippet.startsWith("<!doctype html") ||
            snippet.startsWith("<html") ||
            snippet.startsWith("<head") ||
            snippet.startsWith("<body") ||
            snippet.startsWith("<script")
        ) {
            return true
        }
        if (snippet.startsWith("<!--") &&
            ("<!doctype html" in snippet || "<html" in snippet)
        ) {
            return true
        }
        return false
    }

    /**
     * Validates raster tile magic bytes for PNG (8 bytes), JPEG (3 bytes `FF D8 FF`),
     * or WebP (12 bytes `RIFF....WEBP`). Rejects HTML, JSON, SVG/XML, empty, or truncated bytes.
     */
    fun isValidRasterImage(bytes: ByteArray): Boolean {
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() &&
            bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() &&
            bytes[7] == 0x0A.toByte()
        ) {
            return true
        }
        // JPEG: FF D8 FF
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return true
        }
        // WebP: RIFF....WEBP
        if (bytes.size >= 12 &&
            bytes[0] == 0x52.toByte() && // R
            bytes[1] == 0x49.toByte() && // I
            bytes[2] == 0x46.toByte() && // F
            bytes[3] == 0x46.toByte() && // F
            bytes[8] == 0x57.toByte() && // W
            bytes[9] == 0x45.toByte() && // E
            bytes[10] == 0x42.toByte() && // B
            bytes[11] == 0x50.toByte() // P
        ) {
            return true
        }
        return false
    }
}

/**
 * Scrubs API keys, tokens, passphrases, JWTs, and URL query strings from any error message,
 * diagnostic entry, or log line before persistence or UI display.
 */
object SecretRedactor {
    private const val REDACTED = "[REDACTED]"

    private val URL_WITH_QUERY_REGEX = Regex(
        """(https?://[^\s?#"']+)\?([^\s#"']+)""",
        RegexOption.IGNORE_CASE,
    )
    private val SENSITIVE_KV_REGEX = Regex(
        """\b(api[_-]?key|apikey|access[_-]?token|refresh[_-]?token|id[_-]?token|token|passphrase|password|passwd|secret|sig|signature|x-amz-signature|x-amz-credential|x-amz-security-token|authorization|key)\s*([:=])\s*("[^"]*"|'[^']*'|[^\s,&;}\])"']+)""",
        RegexOption.IGNORE_CASE,
    )
    private val BEARER_REGEX = Regex(
        """\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=-]{6,}""",
        RegexOption.IGNORE_CASE,
    )
    private val JWT_REGEX = Regex(
        """\beyJ[A-Za-z0-9_-]{6,}\.[A-Za-z0-9_-]{6,}\.[A-Za-z0-9_-]{4,}\b""",
    )
    private val URL_USERINFO_REGEX = Regex(
        """(https?://)([^/\s@]+)@""",
        RegexOption.IGNORE_CASE,
    )
    private val WHITESPACE_RUN_REGEX = Regex("""\s+""")

    fun redact(
        text: String,
        knownSecrets: Collection<String> = emptyList(),
    ): String {
        if (text.isEmpty()) return ""
        var out = text

        // 1. Scrub exact caller-known secrets first (longest first to avoid partial match remnants).
        val cleanSecrets = knownSecrets
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 4 }
            .distinct()
            .sortedByDescending { it.length }
            .toList()
        for (secret in cleanSecrets) {
            if (secret in out) {
                out = out.replace(secret, REDACTED)
            }
        }

        // 2. Scrub userinfo in URLs (https://user:pass@host -> https://[REDACTED]@host).
        out = URL_USERINFO_REGEX.replace(out) { match ->
            "${match.groupValues[1]}$REDACTED@"
        }

        // 3. Scrub URL query strings (which may hold api_key, S3/Azure sig, SAS tokens, etc.).
        out = URL_WITH_QUERY_REGEX.replace(out) { match ->
            "${match.groupValues[1]}?$REDACTED"
        }

        // 4. Scrub Bearer/Basic auth headers and JWTs.
        out = BEARER_REGEX.replace(out) { match ->
            "${match.groupValues[1]} $REDACTED"
        }
        out = JWT_REGEX.replace(out, REDACTED)

        // 5. Scrub sensitive key=value / key: value pairs.
        out = SENSITIVE_KV_REGEX.replace(out) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}$REDACTED"
        }

        // 6. Strip ISO control characters (CR/LF/NUL/etc.) to prevent log/UI injection.
        val cleaned = buildString(out.length) {
            for (ch in out) {
                if (Character.isISOControl(ch)) {
                    append(' ')
                } else {
                    append(ch)
                }
            }
        }
        return WHITESPACE_RUN_REGEX.replace(cleaned, " ").trim()
    }

    fun sanitizeErrorMessage(
        raw: String?,
        fallback: String,
        knownSecrets: Collection<String> = emptyList(),
        maxLength: Int = 180,
    ): String {
        val candidate = raw?.trim().orEmpty()
        if (candidate.isEmpty()) return fallback
        val scrubbed = redact(candidate, knownSecrets)
        if (scrubbed.isEmpty()) return fallback
        return if (scrubbed.length <= maxLength) {
            scrubbed
        } else {
            scrubbed.take((maxLength - 1).coerceAtLeast(1)).trimEnd() + "…"
        }
    }
}

/**
 * Strict hostname allowlist for HTTPS endpoints and redirect hops.
 */
data class HostAllowlist(
    private val exactHosts: Set<String> = emptySet(),
    private val subdomainSuffixes: Set<String> = emptySet(),
) {
    fun isAllowed(host: String): Boolean {
        val normalized = host.trim().lowercase(Locale.ROOT).trimEnd('.')
        if (normalized.isEmpty()) return false
        if (normalized in exactHosts) return true
        for (suffix in subdomainSuffixes) {
            if (normalized == suffix) return true
            if (normalized.length > suffix.length + 1 &&
                normalized.endsWith(".$suffix")
            ) {
                return true
            }
        }
        return false
    }

    companion object {
        fun exact(vararg hosts: String): HostAllowlist = HostAllowlist(
            exactHosts = hosts.mapTo(LinkedHashSet()) { it.trim().lowercase(Locale.ROOT) },
        )

        fun exactOrSubdomain(vararg suffixes: String): HostAllowlist = HostAllowlist(
            subdomainSuffixes = suffixes.mapTo(LinkedHashSet()) { it.trim().lowercase(Locale.ROOT).trimStart('.') },
        )

        val AEMET_OPENDATA: HostAllowlist = exact("opendata.aemet.es")
        val AEMET_GEOLOCATION: HostAllowlist = exact("www.aemet.es", "aemet.es")
        val OPEN_METEO_FORECAST: HostAllowlist = exact("api.open-meteo.com")
        val OPEN_METEO_AIR_QUALITY: HostAllowlist = exact("air-quality-api.open-meteo.com")
        val OPEN_METEO_GEOCODING: HostAllowlist = exact("geocoding-api.open-meteo.com")
        val MET_NORWAY: HostAllowlist = exact("api.met.no")
        val NWS_ALERTS: HostAllowlist = exact("api.weather.gov")
        val BRIGHT_SKY_ALERTS: HostAllowlist = exact("api.brightsky.dev")
        val RAINVIEWER: HostAllowlist = exactOrSubdomain("rainviewer.com")
        val OSM_TILES: HostAllowlist = exact(
            "tile.openstreetmap.org",
            "a.tile.openstreetmap.org",
            "b.tile.openstreetmap.org",
            "c.tile.openstreetmap.org",
        )
        val GITHUB_API: HostAllowlist = exact("api.github.com")
        val GITHUB_RELEASE_DOWNLOAD: HostAllowlist = exact(
            "github.com",
            "api.github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com",
            "uploads.github.com",
            "codeload.github.com",
        )
    }
}

/**
 * RFC 7231 §7.1.1.1 `Retry-After` parser supporting delta-seconds (integer or decimal, overflow-safe)
 * and all three HTTP-date formats (IMF-fixdate / RFC 1123, RFC 850, ANSI C `asctime()`).
 */
object RetryAfterParser {
    private const val MAX_PARSEABLE_SECONDS: Double = 86_400.0 * 7.0
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val GMT_TIME_ZONE: TimeZone = TimeZone.getTimeZone("GMT")

    private val HTTP_DATE_PATTERNS = arrayOf(
        "EEE, dd MMM yyyy HH:mm:ss zzz", // RFC 1123 / IMF-fixdate
        "EEE, d MMM yyyy HH:mm:ss zzz",  // Single-digit day variant
        "EEEE, dd-MMM-yy HH:mm:ss zzz",  // RFC 850
        "EEE MMM d HH:mm:ss yyyy",       // ANSI C asctime()
    )

    sealed class ParsedRetryAfter {
        data class Delay(val millis: Long) : ParsedRetryAfter()
        data object Immediate : ParsedRetryAfter()
        data object AbsentOrInvalid : ParsedRetryAfter()
    }

    /**
     * Parses [header] distinguishing positive delays, explicit immediate values (`0` or past HTTP-date),
     * and absent/unparseable headers.
     */
    fun parse(header: String?, nowMillis: Long): ParsedRetryAfter {
        val text = header?.trim().orEmpty()
        if (text.isEmpty()) return ParsedRetryAfter.AbsentOrInvalid

        // 1. Delta-seconds (integer or decimal, guarded against NaN/Inf/Long overflow).
        text.toDoubleOrNull()?.let { seconds ->
            if (!seconds.isFinite()) return ParsedRetryAfter.AbsentOrInvalid
            if (seconds <= 0.0) return ParsedRetryAfter.Immediate
            val cappedSeconds = seconds.coerceAtMost(MAX_PARSEABLE_SECONDS)
            return ParsedRetryAfter.Delay((cappedSeconds * 1_000.0).roundToLong().coerceAtLeast(1L))
        }

        // 2. RFC 7231 HTTP-date formats.
        val normalized = MULTI_SPACE_REGEX.replace(text, " ")
        for (pattern in HTTP_DATE_PATTERNS) {
            val parsedMillis = runCatching {
                val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = GMT_TIME_ZONE
                    isLenient = false
                }
                fmt.parse(normalized)?.time
            }.getOrNull()
            if (parsedMillis != null) {
                val delta = parsedMillis - nowMillis
                return if (delta > 0L) {
                    ParsedRetryAfter.Delay(delta)
                } else {
                    ParsedRetryAfter.Immediate
                }
            }
        }
        return ParsedRetryAfter.AbsentOrInvalid
    }

    /**
     * Returns strictly positive delay in milliseconds, or `null` if absent, invalid, zero, or past.
     */
    fun parsePositiveDelayMillis(header: String?, nowMillis: Long): Long? =
        when (val parsed = parse(header, nowMillis)) {
            is ParsedRetryAfter.Delay -> parsed.millis
            ParsedRetryAfter.Immediate, ParsedRetryAfter.AbsentOrInvalid -> null
        }

    /**
     * Resolves a clamped cooldown duration for HTTP 429 / 503 responses:
     * - Positive `Retry-After` -> clamped to `[minMillis, maxMillis]`
     * - Explicit `0` or past HTTP-date -> [minMillis] (avoids thundering herd while respecting short reset)
     * - Missing or malformed header -> [defaultMillis] clamped to `[minMillis, maxMillis]`
     */
    fun resolveCooldownMillis(
        header: String?,
        nowMillis: Long,
        defaultMillis: Long,
        minMillis: Long,
        maxMillis: Long,
    ): Long {
        val lo = minMillis.coerceAtLeast(0L)
        val hi = maxMillis.coerceAtLeast(lo)
        return when (val parsed = parse(header, nowMillis)) {
            is ParsedRetryAfter.Delay -> parsed.millis.coerceIn(lo, hi)
            ParsedRetryAfter.Immediate -> lo
            ParsedRetryAfter.AbsentOrInvalid -> defaultMillis.coerceIn(lo, hi)
        }
    }
}

/**
 * Bounded jittered retry/backoff policy for idempotent HTTP GET requests.
 *
 * Retries ONLY transient 5xx (`500`, `502`, `503`, `504`) and transient I/O errors
 * (`SocketTimeoutException`, `InterruptedIOException`, `EOFException`, `ProtocolException`,
 * `SocketException`), NEVER retrying `CancellationException`, HTTP 4xx/429, offline DNS/route
 * errors (`UnknownHostException`, `NoRouteToHostException`, `ConnectException`), TLS errors,
 * or [RedirectSecurityException].
 */
class HttpRetryPolicy(
    val maxRetries: Int = 2,
    val baseDelayMillis: Long = 200L,
    val maxDelayMillis: Long = 2_000L,
    val maxRetryAfterWaitMillis: Long = 5_000L,
    private val nowMillisProvider: () -> Long = { System.currentTimeMillis() },
    private val jitterProvider: () -> Double = {
        ThreadLocalRandom.current().nextDouble(0.75, 1.25)
    },
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun <T> execute(block: suspend () -> T): T {
        val safeMaxRetries = maxRetries.coerceAtLeast(0)
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: HttpStatusException) {
                if (attempt >= safeMaxRetries || !isRetryableStatus(e.code)) {
                    throw e
                }
                val waitMillis = computeHttpRetryDelayMillis(e, attempt) ?: throw e
                delayFn(waitMillis)
                attempt++
            } catch (e: IOException) {
                if (attempt >= safeMaxRetries || !isRetryableIoException(e)) {
                    throw e
                }
                delayFn(computeBackoffMillis(attempt))
                attempt++
            }
        }
    }

    internal fun computeHttpRetryDelayMillis(e: HttpStatusException, attempt: Int): Long? {
        if (e.code == 503 && !e.retryAfterHeader.isNullOrBlank()) {
            when (val parsed = RetryAfterParser.parse(e.retryAfterHeader, nowMillisProvider())) {
                is RetryAfterParser.ParsedRetryAfter.Delay -> {
                    // Long Retry-After on 503 should trigger host cooldown instead of blocking the coroutine.
                    if (parsed.millis > maxRetryAfterWaitMillis) return null
                    return parsed.millis.coerceAtLeast(50L)
                }
                RetryAfterParser.ParsedRetryAfter.Immediate -> return computeBackoffMillis(attempt)
                RetryAfterParser.ParsedRetryAfter.AbsentOrInvalid -> Unit
            }
        }
        return computeBackoffMillis(attempt)
    }

    internal fun computeBackoffMillis(attempt: Int): Long {
        val safeMax = maxDelayMillis.coerceAtLeast(1L)
        val safeBase = baseDelayMillis.coerceAtLeast(0L)
        val shift = attempt.coerceIn(0, 10)
        val raw = (safeBase * (1L shl shift)).coerceAtMost(safeMax)
        val jitter = jitterProvider().takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val safeMin = minOf(25L, safeMax)
        return (raw.toDouble() * jitter).roundToLong().coerceIn(safeMin, safeMax)
    }

    companion object {
        val DEFAULT: HttpRetryPolicy = HttpRetryPolicy()
        val SINGLE_RETRY: HttpRetryPolicy = HttpRetryPolicy(maxRetries = 1, baseDelayMillis = 200L, maxDelayMillis = 1_000L)

        internal fun isRetryableStatus(code: Int): Boolean =
            code == 500 || code == 502 || code == 503 || code == 504

        internal fun isRetryableIoException(e: IOException): Boolean {
            if (e is RedirectSecurityException) return false
            if (e is CaptivePortalException) return false
            if (e is InvalidTilePayloadException) return false
            if (e is SSLException) return false
            if (e is UnknownHostException || e is NoRouteToHostException || e is ConnectException) return false
            return e is SocketTimeoutException ||
                e is InterruptedIOException ||
                e is EOFException ||
                e is ProtocolException ||
                e is SocketException
        }
    }
}

/**
 * Validated HTTPS GET executor with blind redirects disabled (`followRedirects = false`,
 * `followSslRedirects = false`), strict per-hop host allowlist enforcement, bounded hop count,
 * and automatic scrubbing of sensitive headers/query params across redirect hops.
 */
object ValidatedHttp {
    const val MAX_REDIRECT_HOPS: Int = 5

    private val REDIRECT_CODES = intArrayOf(301, 302, 303, 307, 308)
    private val SENSITIVE_HEADERS = arrayOf("api_key", "Authorization", "Cookie")
    private val SENSITIVE_QUERY_NAMES = setOf("api_key", "apikey")

    fun noRedirectClient(base: OkHttpClient): OkHttpClient {
        if (!base.followRedirects && !base.followSslRedirects) return base
        return base.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    /**
     * Validates that [rawUrl] is a well-formed HTTPS URL without userinfo, whose host matches
     * [allowlist], and (unless [allowCredentialsInQuery] is true) contains no `api_key` query param.
     */
    fun validateUrl(
        rawUrl: String,
        allowlist: HostAllowlist,
        allowCredentialsInQuery: Boolean = false,
    ): HttpUrl {
        val parsed = rawUrl.trim().toHttpUrlOrNull()
            ?: throw RedirectSecurityException("Malformed URL")
        if (!parsed.isHttps) {
            throw RedirectSecurityException("Insecure non-HTTPS URL blocked")
        }
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            throw RedirectSecurityException("URL userinfo blocked")
        }
        if (!allowlist.isAllowed(parsed.host)) {
            throw RedirectSecurityException("Untrusted host blocked")
        }
        if (!allowCredentialsInQuery && hasSensitiveQueryParam(parsed)) {
            throw RedirectSecurityException("Credential query parameter blocked")
        }
        return parsed
    }

    internal fun stripSensitiveQueryParams(url: HttpUrl): HttpUrl {
        if (!hasSensitiveQueryParam(url)) return url
        val builder = url.newBuilder()
        for (name in url.queryParameterNames) {
            if (name.lowercase(Locale.ROOT) in SENSITIVE_QUERY_NAMES) {
                builder.removeAllQueryParameters(name)
            }
        }
        return builder.build()
    }

    private fun hasSensitiveQueryParam(url: HttpUrl): Boolean =
        url.queryParameterNames.any { it.lowercase(Locale.ROOT) in SENSITIVE_QUERY_NAMES }

    data class HttpBytesResponse(
        val bytes: ByteArray,
        val charset: Charset?,
        val contentType: String?,
    )

    /**
     * Executes a validated HTTPS GET with bounded, host-allowlisted redirects and returns
     * bounded response bytes alongside any declared charset and content type.
     *
     * Sensitive headers (`api_key`, `Authorization`, `Cookie`) are NEVER forwarded across redirects.
     * When [rejectCaptivePortalHtml] is true, HTTP 200 HTML portal interceptions throw [CaptivePortalException].
     */
    suspend fun getResponse(
        client: OkHttpClient,
        url: String,
        allowlist: HostAllowlist,
        redirectAllowlist: HostAllowlist = allowlist,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long,
        maxHops: Int = MAX_REDIRECT_HOPS,
        rejectCaptivePortalHtml: Boolean = false,
    ): HttpBytesResponse {
        val safeClient = noRedirectClient(client)
        var currentUrl = validateUrl(url, allowlist)
        var currentHeaders = headers
        var hops = 0

        while (true) {
            val reqBuilder = Request.Builder().url(currentUrl).get()
            for ((k, v) in currentHeaders) {
                if (v.isNotBlank()) {
                    reqBuilder.header(k, v)
                }
            }
            val result = safeClient.newCall(reqBuilder.build()).awaitOutcome(maxBytes)
            when (result) {
                is HopOutcome.Success -> {
                    if (rejectCaptivePortalHtml &&
                        ResponseValidation.isCaptivePortalHtml(result.contentType, result.bytes)
                    ) {
                        throw CaptivePortalException()
                    }
                    return HttpBytesResponse(
                        bytes = result.bytes,
                        charset = result.charset,
                        contentType = result.contentType,
                    )
                }
                is HopOutcome.Redirect -> {
                    hops++
                    if (hops > maxHops) {
                        throw RedirectSecurityException("Too many redirects")
                    }
                    val resolved = currentUrl.resolve(result.location)
                        ?: throw RedirectSecurityException("Invalid redirect target")
                    val sanitizedTarget = stripSensitiveQueryParams(resolved)
                    currentUrl = validateUrl(sanitizedTarget.toString(), redirectAllowlist)
                    // Never forward sensitive credentials onto any redirect hop.
                    currentHeaders = stripSensitiveHeaders(currentHeaders)
                }
            }
        }
    }

    suspend fun getBytesAndCharset(
        client: OkHttpClient,
        url: String,
        allowlist: HostAllowlist,
        redirectAllowlist: HostAllowlist = allowlist,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long,
        maxHops: Int = MAX_REDIRECT_HOPS,
        rejectCaptivePortalHtml: Boolean = false,
    ): Pair<ByteArray, Charset?> {
        val response = getResponse(
            client = client,
            url = url,
            allowlist = allowlist,
            redirectAllowlist = redirectAllowlist,
            headers = headers,
            maxBytes = maxBytes,
            maxHops = maxHops,
            rejectCaptivePortalHtml = rejectCaptivePortalHtml,
        )
        return response.bytes to response.charset
    }

    suspend fun getString(
        client: OkHttpClient,
        url: String,
        allowlist: HostAllowlist,
        redirectAllowlist: HostAllowlist = allowlist,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long = ForecastClient.DEFAULT_MAX_RESPONSE_BYTES,
        maxHops: Int = MAX_REDIRECT_HOPS,
        rejectCaptivePortalHtml: Boolean = true,
    ): String {
        val response = getResponse(
            client = client,
            url = url,
            allowlist = allowlist,
            redirectAllowlist = redirectAllowlist,
            headers = headers,
            maxBytes = maxBytes,
            maxHops = maxHops,
            rejectCaptivePortalHtml = rejectCaptivePortalHtml,
        )
        return String(response.bytes, response.charset ?: Charsets.UTF_8).removePrefix("\uFEFF")
    }

    /**
     * Executes a validated HTTPS GET with bounded redirects and streams the final 2xx [Response]
     * to [consumer], guaranteeing response closure and immediate OkHttp cancellation on coroutine cancel.
     */
    suspend fun <T> executeValidatedStream(
        client: OkHttpClient,
        url: String,
        allowlist: HostAllowlist,
        redirectAllowlist: HostAllowlist = allowlist,
        headers: Map<String, String> = emptyMap(),
        maxHops: Int = MAX_REDIRECT_HOPS,
        consumer: suspend (Response) -> T,
    ): T {
        val safeClient = noRedirectClient(client)
        var currentUrl = validateUrl(url, allowlist)
        var currentHeaders = headers
        var hops = 0

        while (true) {
            val reqBuilder = Request.Builder().url(currentUrl).get()
            for ((k, v) in currentHeaders) {
                if (v.isNotBlank()) {
                    reqBuilder.header(k, v)
                }
            }
            val response = safeClient.newCall(reqBuilder.build()).awaitResponse()
            val code = response.code
            if (isRedirectCode(code)) {
                val location = response.use { it.header("Location") }
                if (location.isNullOrBlank()) {
                    throw RedirectSecurityException("Redirect missing Location header")
                }
                hops++
                if (hops > maxHops) {
                    throw RedirectSecurityException("Too many redirects")
                }
                val resolved = currentUrl.resolve(location)
                    ?: throw RedirectSecurityException("Invalid redirect target")
                val sanitizedTarget = stripSensitiveQueryParams(resolved)
                currentUrl = validateUrl(sanitizedTarget.toString(), redirectAllowlist)
                currentHeaders = stripSensitiveHeaders(currentHeaders)
                continue
            }
            return response.use { res ->
                if (!res.isSuccessful) {
                    throw HttpStatusException(
                        code = res.code,
                        message = "HTTP ${res.code}",
                        retryAfterHeader = res.header("Retry-After"),
                    )
                }
                consumer(res)
            }
        }
    }

    private fun stripSensitiveHeaders(headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty()) return headers
        return headers.filterKeys { key ->
            SENSITIVE_HEADERS.none { sensitive -> key.equals(sensitive, ignoreCase = true) }
        }
    }

    private fun isRedirectCode(code: Int): Boolean = code in REDIRECT_CODES

    private sealed class HopOutcome {
        data class Success(val bytes: ByteArray, val charset: Charset?, val contentType: String?) : HopOutcome()
        data class Redirect(val location: String) : HopOutcome()
    }

    private suspend fun Call.awaitOutcome(maxBytes: Long): HopOutcome = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (isRedirectCode(res.code)) {
                        val location = res.header("Location")
                        if (cont.isActive) {
                            if (location.isNullOrBlank()) {
                                cont.resumeWithException(RedirectSecurityException("Redirect missing Location header"))
                            } else {
                                cont.resume(HopOutcome.Redirect(location))
                            }
                        }
                        return
                    }
                    if (!res.isSuccessful) {
                        if (cont.isActive) {
                            cont.resumeWithException(
                                HttpStatusException(
                                    code = res.code,
                                    message = "HTTP ${res.code}",
                                    retryAfterHeader = res.header("Retry-After"),
                                ),
                            )
                        }
                        return
                    }
                    val raw = try {
                        res.body.readBoundedBytes(maxBytes)
                    } catch (e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                        return
                    }
                    if (cont.isActive) {
                        val contentType = res.header("Content-Type") ?: res.body.contentType()?.toString()
                        cont.resume(HopOutcome.Success(raw, res.body.contentType()?.charset(), contentType))
                    }
                }
            }
        })
    }

    private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(response) { _, res, _ -> res.close() }
                } else {
                    response.close()
                }
            }
        })
    }
}
