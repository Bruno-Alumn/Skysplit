package io.github.brunoalumn.skysplit.core.sync

import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds
import io.github.brunoalumn.skysplit.core.model.OutdoorDaylightMode
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Locale

/**
 * Sync sections carried inside [SyncBundle], each merged independently by last-write-wins.
 */
enum class SyncSection(val id: String) {
    CITIES("cities"),
    COMPARE_MODELS("compareModels"),
    UNITS("units"),
    PREFERENCES("preferences"),
    API_KEYS("apiKeys"),
    ;

    companion object {
        fun fromId(id: String?): SyncSection? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Cross-platform Tailscale sync payload, 100% wire-compatible with `mac-companion/Sources/Core/SyncBundle.swift`.
 */
@Serializable
data class SyncBundle(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val cities: SyncCities? = null,
    val compareModels: SyncCompareModels? = null,
    val units: SyncUnits? = null,
    val preferences: SyncPreferences? = null,
    val apiKeys: SyncApiKeys? = null,
) {
    /** Returns a copy stripped of private API keys. */
    fun withoutApiKeys(): SyncBundle = copy(apiKeys = null)

    fun encodeToJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1

        /**
         * Wire JSON codec shared by [SyncBundle] and [SyncEnvelope]:
         * - `encodeDefaults = true` ensures `v` and `schemaVersion` are always emitted for Swift Codable.
         * - `explicitNulls = false` omits null optional sections (`bundle`, `re`, `apiKeys`) on the wire.
         * - `ignoreUnknownKeys = true` keeps forward compatibility across app versions.
         */
        val JSON: Json = Json {
            encodeDefaults = true
            explicitNulls = false
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

        fun decodeFromJson(text: String): SyncBundle = JSON.decodeFromString(serializer(), text)

        /**
         * Section-by-section last-write-wins merge with non-empty protection for [cities] and [apiKeys].
         *
         * Rules (matching `mac-companion/Sources/Core/SyncBundle.swift`):
         * - A section is adopted from [remote] when `remote.updatedAt > local.updatedAt`, except an empty
         *   [cities] or [apiKeys] section never wipes a non-empty local section.
         * - On equal `updatedAt`, each device keeps its own unless local is empty and remote is non-empty.
         * - Merging the same bundle twice is idempotent.
         * - When [acceptApiKeys] is false, [apiKeys] is neither adopted nor emitted in the result.
         */
        fun merge(
            local: SyncBundle,
            remote: SyncBundle,
            acceptApiKeys: Boolean = true,
        ): SyncMergeResult {
            val adopted = LinkedHashSet<SyncSection>()

            val (mergedCities, adoptedCities) = mergeSection(
                local = local.cities,
                remote = remote.cities,
                updatedAt = { it.updatedAt },
                isEmpty = { it.items.isEmpty() },
            )
            if (adoptedCities) adopted.add(SyncSection.CITIES)

            val (mergedModels, adoptedModels) = mergeSection(
                local = local.compareModels,
                remote = remote.compareModels,
                updatedAt = { it.updatedAt },
                isEmpty = { false },
            )
            if (adoptedModels) adopted.add(SyncSection.COMPARE_MODELS)

            val (mergedUnits, adoptedUnits) = mergeSection(
                local = local.units,
                remote = remote.units,
                updatedAt = { it.updatedAt },
                isEmpty = { false },
            )
            if (adoptedUnits) adopted.add(SyncSection.UNITS)

            val (mergedPrefs, adoptedPrefs) = mergeSection(
                local = local.preferences,
                remote = remote.preferences,
                updatedAt = { it.updatedAt },
                isEmpty = { false },
            )
            if (adoptedPrefs) adopted.add(SyncSection.PREFERENCES)

            val mergedKeys: SyncApiKeys? = if (!acceptApiKeys) {
                null
            } else {
                val (keys, adoptedKeys) = mergeSection(
                    local = local.apiKeys,
                    remote = remote.apiKeys,
                    updatedAt = { it.updatedAt },
                    isEmpty = { it.keys.values.none { v -> v.isNotBlank() } },
                )
                if (adoptedKeys) adopted.add(SyncSection.API_KEYS)
                keys
            }

            val merged = SyncBundle(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                cities = mergedCities,
                compareModels = mergedModels,
                units = mergedUnits,
                preferences = mergedPrefs,
                apiKeys = mergedKeys,
            )
            return SyncMergeResult(bundle = merged, adopted = adopted)
        }

        private fun <T> mergeSection(
            local: T?,
            remote: T?,
            updatedAt: (T) -> Long,
            isEmpty: (T) -> Boolean,
        ): Pair<T?, Boolean> {
            if (local == null) return if (remote != null) (remote to true) else (null to false)
            if (remote == null) return local to false

            val localTime = updatedAt(local)
            val remoteTime = updatedAt(remote)
            val takeRemote = when {
                remoteTime > localTime -> !isEmpty(remote) || isEmpty(local)
                remoteTime == localTime -> isEmpty(local) && !isEmpty(remote)
                else -> false
            }
            return if (takeRemote) (remote to true) else (local to false)
        }
    }
}

/** Result of merging local and remote [SyncBundle]s. */
data class SyncMergeResult(
    val bundle: SyncBundle,
    val adopted: Set<SyncSection>,
)

@Serializable
data class SyncCities(
    val updatedAt: Long,
    val items: List<SyncCity> = emptyList(),
)

@Serializable
data class SyncCity(
    val name: String,
    val country: String = "",
    val latitude: Double,
    val longitude: Double,
    val timeZone: String = "",
    val forecastSource: String = "openmeteo",
) {
    /** Converts this wire city to Skysplit 2.0's [City] model. */
    fun toCity(): City {
        val coordId = String.format(Locale.US, "%.4f,%.4f", latitude, longitude)
        return City(
            id = "sync:$coordId",
            name = name,
            country = country,
            latitude = latitude,
            longitude = longitude,
            timeZoneId = timeZone.ifBlank { "UTC" },
        )
    }

    companion object {
        fun fromCity(city: City, forecastSource: String = "openmeteo"): SyncCity = SyncCity(
            name = city.name,
            country = city.country,
            latitude = city.latitude,
            longitude = city.longitude,
            timeZone = city.timeZoneId,
            forecastSource = forecastSource,
        )
    }
}

@Serializable
data class SyncCompareModels(
    val updatedAt: Long,
    val selectedIds: List<String> = emptyList(),
) {
    fun toWeatherModels(): Set<WeatherModel> {
        val resolved = selectedIds.mapNotNullTo(LinkedHashSet()) { WeatherModel.fromWireId(it) }
        return resolved.ifEmpty { WeatherModel.defaultEnabled }
    }

    companion object {
        fun fromWeatherModels(models: Set<WeatherModel>, updatedAt: Long): SyncCompareModels {
            val canonical = WeatherModel.entries.filter { it in models }.map { it.wireId }
            return SyncCompareModels(updatedAt = updatedAt, selectedIds = canonical)
        }
    }
}

@Serializable
data class SyncUnits(
    val updatedAt: Long,
    val temperature: String = "C",
    val speed: String = "km/h",
    val precipitation: String = "mm",
    val clock24h: Boolean = true,
) {
    fun toTempUnit(): TempUnit? = when (temperature.trim().uppercase(Locale.ROOT)) {
        "C", "°C", "CELSIUS" -> TempUnit.CELSIUS
        "F", "°F", "FAHRENHEIT" -> TempUnit.FAHRENHEIT
        else -> null
    }

    fun toWindUnit(): WindUnit? = when (speed.trim().lowercase(Locale.ROOT)) {
        "km/h", "kmh", "kph" -> WindUnit.KMH
        "mph" -> WindUnit.MPH
        "kt", "kn", "kts", "knots" -> WindUnit.KNOTS
        "m/s", "ms", "mps" -> WindUnit.MS
        else -> null
    }

    fun toPrecipUnit(): PrecipUnit? = when (precipitation.trim().lowercase(Locale.ROOT)) {
        "mm", "millimeters" -> PrecipUnit.MM
        "in", "inch", "inches" -> PrecipUnit.INCHES
        else -> null
    }

    companion object {
        fun fromSettings(settings: AppSettings, updatedAt: Long, resolvedClock24h: Boolean = settings.clockFormat != ClockFormat.H12): SyncUnits {
            return SyncUnits(
                updatedAt = updatedAt,
                temperature = settings.tempUnit.wireCode,
                speed = settings.windUnit.wireCode,
                precipitation = settings.precipUnit.wireCode,
                clock24h = resolvedClock24h,
            )
        }
    }
}

@Serializable
data class SyncPreferences(
    val updatedAt: Long,
    val outdoorPreset: String = "GENERAL",
    val radarWindOverlay: Boolean = false,
    val radarSpeed: Int = 1,
    val divergenceAlerts: Boolean = false,
    val divergenceStrict: Boolean = false,
    val rainStartingAlerts: Boolean = true,
    val alertRainThresholdMm: Double = 3.0,
    val alertTempSpreadC: Double = 5.0,
    val quietHoursEnabled: Boolean = true,
    val quietHoursStartHour: Int = 22,
    val quietHoursEndHour: Int = 7,
    val weightConsensusByAccuracy: Boolean = false,
    val showAirQuality: Boolean? = null,
    val aqiScale: String? = null,
    val severeWeatherAlerts: Boolean? = null,
    val customOutdoorMaxWindKmh: Double? = null,
    val customOutdoorMaxCloudPct: Double? = null,
    val customOutdoorMinTempC: Double? = null,
    val customOutdoorMaxTempC: Double? = null,
    val customOutdoorDaylightMode: String? = null,
    val radarCityPins: Boolean? = null,
) {
    fun toOutdoorPreset(): OutdoorPreset = OutdoorPreset.fromWireId(outdoorPreset)

    val effectiveShowAirQuality: Boolean
        get() = showAirQuality ?: true

    val effectiveSevereWeatherAlerts: Boolean
        get() = severeWeatherAlerts ?: true

    val effectiveRadarCityPins: Boolean
        get() = radarCityPins ?: true

    fun toAqiScale(): AqiScale? = AqiScale.fromWireCode(aqiScale)

    fun toCustomOutdoorThresholds(fallback: CustomOutdoorThresholds = CustomOutdoorThresholds()): CustomOutdoorThresholds {
        if (customOutdoorMaxWindKmh == null &&
            customOutdoorMaxCloudPct == null &&
            customOutdoorMinTempC == null &&
            customOutdoorMaxTempC == null &&
            customOutdoorDaylightMode == null
        ) {
            return fallback
        }
        return CustomOutdoorThresholds(
            maxWindKmh = customOutdoorMaxWindKmh ?: fallback.maxWindKmh,
            maxCloudPct = customOutdoorMaxCloudPct ?: fallback.maxCloudPct,
            minTempC = customOutdoorMinTempC ?: fallback.minTempC,
            maxTempC = customOutdoorMaxTempC ?: fallback.maxTempC,
            daylightMode = customOutdoorDaylightMode?.let { OutdoorDaylightMode.fromWireCode(it) } ?: fallback.daylightMode,
        ).normalized()
    }

    companion object {
        fun fromSettings(settings: AppSettings, updatedAt: Long): SyncPreferences {
            val custom = settings.customOutdoorThresholds.normalized()
            return SyncPreferences(
                updatedAt = updatedAt,
                outdoorPreset = settings.outdoorPreset.wireId,
                radarWindOverlay = settings.radarWindOverlay,
                radarSpeed = settings.radarPlaybackSpeed,
                divergenceAlerts = settings.divergenceAlertsEnabled,
                divergenceStrict = settings.divergenceStrictMode,
                rainStartingAlerts = settings.rainStartingAlertsEnabled,
                alertRainThresholdMm = settings.alertRainThresholdMm,
                alertTempSpreadC = settings.alertTempSpreadC,
                quietHoursEnabled = settings.quietHoursEnabled,
                quietHoursStartHour = settings.quietHoursStartHour,
                quietHoursEndHour = settings.quietHoursEndHour,
                weightConsensusByAccuracy = settings.weightConsensusByAccuracy,
                showAirQuality = settings.showAirQuality,
                aqiScale = settings.aqiScale.wireCode,
                severeWeatherAlerts = settings.severeWeatherAlertsEnabled,
                customOutdoorMaxWindKmh = custom.maxWindKmh,
                customOutdoorMaxCloudPct = custom.maxCloudPct,
                customOutdoorMinTempC = custom.minTempC,
                customOutdoorMaxTempC = custom.maxTempC,
                customOutdoorDaylightMode = custom.daylightMode.wireCode,
                radarCityPins = settings.radarCityPins,
            )
        }
    }
}

@Serializable
data class SyncApiKeys(
    val updatedAt: Long,
    val keys: Map<String, String> = emptyMap(),
) {
    override fun toString(): String =
        "SyncApiKeys(updatedAt=$updatedAt, keyNames=${keys.keys})"

    companion object {
        const val KEY_AEMET = "aemet"
        const val MAX_KEY_LENGTH = 1024

        /** Strips whitespace and control characters from a pasted API key, or null if over limit. */
        fun sanitize(raw: String): String? {
            val cleaned = buildString(raw.length) {
                for (ch in raw) {
                    if (!ch.isWhitespace() && !Character.isISOControl(ch)) {
                        append(ch)
                    }
                }
            }
            return cleaned.takeIf { it.length <= MAX_KEY_LENGTH }
        }
    }
}

/**
 * Tracks when a local sync section was last modified by comparing fingerprints.
 */
@Serializable
data class SyncSectionState(
    val fingerprint: String,
    val updatedAt: Long,
) {
    companion object {
        fun resolve(previous: SyncSectionState?, fingerprint: String, isDefault: Boolean, nowMillis: Long): SyncSectionState {
            return when {
                previous == null -> SyncSectionState(fingerprint, if (isDefault) 0L else nowMillis)
                previous.fingerprint == fingerprint -> previous
                else -> SyncSectionState(fingerprint, maxOf(nowMillis, previous.updatedAt + 1L))
            }
        }
    }
}

/**
 * Tailscale CGNAT IPv4 (`100.64.0.0/10`) and Tailscale ULA IPv6 (`fd7a:115c:a1e0::/48`)
 * detection and socket-IP API key policy helpers.
 */
object TailscaleNetwork {
    /**
     * Parses a dotted IPv4 address (optionally with `[brackets]`, `%iface` scope, or `::ffff:`
     * IPv4-mapped IPv6 prefix) into 4 unsigned byte values (`0..255`), or returns null if invalid.
     */
    fun ipv4Bytes(address: String): IntArray? {
        var host = stripHostDecorators(address)
        if (host.startsWith("::ffff:", ignoreCase = true)) {
            host = host.substring(7)
        }
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3) return null
            var value = 0
            for (ch in part) {
                if (ch !in '0'..'9') return null
                value = value * 10 + (ch - '0')
            }
            if (value > 255) return null
            bytes[i] = value
        }
        return bytes
    }

    /**
     * Parses an IPv6 literal (with optional `[brackets]` and `%scope`, supporting `::` compression)
     * into 16 unsigned byte values (`0..255`), or returns null if invalid.
     */
    fun ipv6Bytes(address: String): IntArray? {
        val host = stripHostDecorators(address)
        if (!host.contains(':')) return null
        // Reject IPv4-embedded dotted forms here (IPv4-mapped ::ffff:a.b.c.d is handled by ipv4Bytes).
        if (host.contains('.')) return null

        val doubleColonIdx = host.indexOf("::")
        if (doubleColonIdx >= 0 && host.indexOf("::", doubleColonIdx + 2) >= 0) {
            return null // Multiple "::" compressions are invalid in RFC 4291.
        }

        val groups = IntArray(8)
        if (doubleColonIdx >= 0) {
            val leftStr = host.substring(0, doubleColonIdx)
            val rightStr = host.substring(doubleColonIdx + 2)
            val leftParts = if (leftStr.isEmpty()) emptyList() else leftStr.split(':')
            val rightParts = if (rightStr.isEmpty()) emptyList() else rightStr.split(':')
            if (leftParts.size + rightParts.size > 7) return null
            for (i in leftParts.indices) {
                groups[i] = parseHexGroup(leftParts[i]) ?: return null
            }
            val rightStart = 8 - rightParts.size
            for (i in rightParts.indices) {
                groups[rightStart + i] = parseHexGroup(rightParts[i]) ?: return null
            }
        } else {
            val parts = host.split(':')
            if (parts.size != 8) return null
            for (i in 0 until 8) {
                groups[i] = parseHexGroup(parts[i]) ?: return null
            }
        }

        val bytes = IntArray(16)
        for (i in 0 until 8) {
            bytes[i * 2] = (groups[i] ushr 8) and 0xFF
            bytes[i * 2 + 1] = groups[i] and 0xFF
        }
        return bytes
    }

    private fun stripHostDecorators(raw: String): String {
        var host = raw.trim()
        val trailingScope = if (host.startsWith('[') && host.contains("]%")) {
            host.indexOf("]%")
        } else {
            -1
        }
        if (trailingScope >= 0) {
            host = host.substring(0, trailingScope + 1)
        }
        if (host.startsWith('[') && host.endsWith(']') && host.length > 2) {
            host = host.substring(1, host.length - 1)
        }
        val scopeIdx = host.indexOf('%')
        if (scopeIdx >= 0) host = host.substring(0, scopeIdx)
        return host.trim()
    }

    private fun parseHexGroup(group: String): Int? {
        if (group.isEmpty() || group.length > 4) return null
        var value = 0
        for (ch in group) {
            val digit = when (ch) {
                in '0'..'9' -> ch - '0'
                in 'a'..'f' -> ch - 'a' + 10
                in 'A'..'F' -> ch - 'A' + 10
                else -> return null
            }
            value = (value shl 4) or digit
        }
        return value
    }

    /**
     * True iff [address] lies in Tailscale's CGNAT IPv4 range `100.64.0.0/10`
     * (`100.64.0.0` – `100.127.255.255`).
     */
    fun isTailscaleIpv4(address: String): Boolean {
        val bytes = ipv4Bytes(address) ?: return false
        return bytes[0] == 100 && (bytes[1] and 0b1100_0000) == 0b0100_0000
    }

    /**
     * True iff [address] lies in Tailscale's ULA IPv6 prefix `fd7a:115c:a1e0::/48`.
     */
    fun isTailscaleIpv6(address: String): Boolean {
        val bytes = ipv6Bytes(address) ?: return false
        return bytes[0] == 0xFD &&
            bytes[1] == 0x7A &&
            bytes[2] == 0x11 &&
            bytes[3] == 0x5C &&
            bytes[4] == 0xA1 &&
            bytes[5] == 0xE0
    }

    /**
     * True iff [address] is a literal Tailscale IP in `100.64.0.0/10` or `fd7a:115c:a1e0::/48`.
     */
    fun isTailscaleAddress(address: String): Boolean =
        isTailscaleIpv4(address) || isTailscaleIpv6(address)

    /**
     * True iff the resolved socket [InetAddress] is in Tailscale's `100.64.0.0/10` or
     * `fd7a:115c:a1e0::/48` range (inspecting raw address bytes directly).
     */
    fun isTailscaleInetAddress(address: InetAddress?): Boolean {
        val raw = address?.address ?: return false
        return when (raw.size) {
            4 -> (raw[0].toInt() and 0xFF) == 100 &&
                ((raw[1].toInt() and 0xFF) and 0b1100_0000) == 0b0100_0000
            16 -> {
                val isV6Tailnet = (raw[0].toInt() and 0xFF) == 0xFD &&
                    (raw[1].toInt() and 0xFF) == 0x7A &&
                    (raw[2].toInt() and 0xFF) == 0x11 &&
                    (raw[3].toInt() and 0xFF) == 0x5C &&
                    (raw[4].toInt() and 0xFF) == 0xA1 &&
                    (raw[5].toInt() and 0xFF) == 0xE0
                if (isV6Tailnet) return true
                // IPv4-mapped IPv6 ::ffff:100.64.0.0/10
                val isV4Mapped = (0 until 10).all { raw[it].toInt() == 0 } &&
                    (raw[10].toInt() and 0xFF) == 0xFF &&
                    (raw[11].toInt() and 0xFF) == 0xFF
                isV4Mapped &&
                    (raw[12].toInt() and 0xFF) == 100 &&
                    ((raw[13].toInt() and 0xFF) and 0b1100_0000) == 0b0100_0000
            }
            else -> false
        }
    }

    /**
     * True iff [host] is a Tailscale IP (`100.64.0.0/10` or `fd7a:115c:a1e0::/48`) or a MagicDNS `.ts.net` hostname.
     * Note: for blank-passphrase API key security decisions, always use [allowsApiKeySharing] with
     * the actual connected TCP socket peer IP — never trust an unresolved hostname alone.
     */
    fun isTailscalePeerHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val normalized = host.trim().lowercase(Locale.ROOT).trimEnd('.')
        if (isTailscaleAddress(normalized)) return true
        return normalized.endsWith(".ts.net")
    }

    /**
     * Strict security policy for sharing and accepting private weather API keys (such as AEMET).
     * - When [syncApiKeys] is false: always denied.
     * - When [hasPassphrase] is true: allowed (application-layer AES-256-GCM passphrase protects the key).
     * - When [hasPassphrase] is false (blank/default passphrase): ONLY allowed when BOTH this device's
     *   local Tailscale interface is UP ([isLocalTailscaleUp]) AND the actual connected TCP peer socket IP
     *   ([peerHost]) is a literal Tailscale address in `100.64.0.0/10` or `fd7a:115c:a1e0::/48`.
     *   Unresolved hostnames (even `*.ts.net`) and spoofable envelope `from` fields are NEVER trusted.
     */
    fun allowsApiKeySharing(
        syncApiKeys: Boolean,
        peerHost: String?,
        hasPassphrase: Boolean = false,
        isLocalTailscaleUp: Boolean = true,
    ): Boolean {
        if (!syncApiKeys) return false
        if (hasPassphrase) return true
        if (!isLocalTailscaleUp) return false
        val ip = peerHost?.trim().orEmpty()
        return ip.isNotEmpty() && isTailscaleAddress(ip)
    }

    /** Returns the first Tailscale IPv4 or IPv6 address in [addresses] (preferring IPv4), or null. */
    fun tailscaleAddress(addresses: Iterable<String>): String? {
        return addresses.firstOrNull { isTailscaleIpv4(it) }
            ?: addresses.firstOrNull { isTailscaleIpv6(it) }
    }

    /**
     * Inspects local network interfaces that are up and returns this device's Tailscale address
     * (preferring IPv4 `100.64.0.0/10`, falling back to IPv6 `fd7a:115c:a1e0::/48`), or null.
     */
    fun localTailscaleAddress(): String? {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
        var ipv6Fallback: String? = null
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            val isUp = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
            if (!isUp) continue
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                val rawHost = addr.hostAddress ?: continue
                val cleanHost = stripHostDecorators(rawHost)
                when {
                    addr is Inet4Address && isTailscaleIpv4(cleanHost) -> return cleanHost
                    addr is Inet6Address && ipv6Fallback == null && isTailscaleIpv6(cleanHost) -> {
                        ipv6Fallback = cleanHost
                    }
                }
            }
        }
        return ipv6Fallback
    }
}
