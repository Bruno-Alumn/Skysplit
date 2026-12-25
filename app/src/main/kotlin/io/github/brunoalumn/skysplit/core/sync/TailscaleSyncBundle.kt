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
                    isEmpty = { it.keys.isEmpty() },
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
 * Tailscale CGNAT (`100.64.0.0/10`) IP detection helpers.
 */
object TailscaleNetwork {
    /**
     * Parses a dotted IPv4 address (optionally with `%iface` scope or `::ffff:` IPv4-mapped IPv6 prefix)
     * into 4 unsigned byte values (`0..255`), or returns null if invalid.
     */
    fun ipv4Bytes(address: String): IntArray? {
        var host = address.trim()
        val scopeIdx = host.indexOf('%')
        if (scopeIdx >= 0) host = host.substring(0, scopeIdx)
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
     * True iff [address] lies in Tailscale's CGNAT range `100.64.0.0/10` (`100.64.0.0` – `100.127.255.255`).
     */
    fun isTailscaleAddress(address: String): Boolean {
        val bytes = ipv4Bytes(address) ?: return false
        return bytes[0] == 100 && (bytes[1] and 0b1100_0000) == 0b0100_0000
    }

    /**
     * True iff [host] is a Tailscale CGNAT address (`100.64.0.0/10`) or a MagicDNS `.ts.net` hostname.
     */
    fun isTailscalePeerHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val normalized = host.trim().lowercase(Locale.ROOT).trimEnd('.')
        if (isTailscaleAddress(normalized)) return true
        return normalized.endsWith(".ts.net")
    }

    /**
     * Policy for sharing and accepting private weather API keys (such as AEMET).
     * On Tailscale peers (`100.64.0.0/10` or `.ts.net`), keys are freely shared even with a blank
     * passphrase because the WireGuard tailnet authenticates and encrypts device membership.
     * Outside Tailscale, an explicit non-blank passphrase is required.
     */
    fun allowsApiKeySharing(
        syncApiKeys: Boolean,
        peerHost: String?,
        hasPassphrase: Boolean = false,
    ): Boolean {
        if (!syncApiKeys) return false
        return isTailscalePeerHost(peerHost) || hasPassphrase
    }

    /** Returns the first Tailscale IPv4 address in [addresses], or null. */
    fun tailscaleAddress(addresses: Iterable<String>): String? {
        return addresses.firstOrNull { isTailscaleAddress(it) }
    }

    /** Inspects local network interfaces that are up and returns this device's Tailscale IPv4 address, or null. */
    fun localTailscaleAddress(): String? {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            val isUp = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
            if (!isUp) continue
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address) {
                    val host = addr.hostAddress ?: continue
                    if (isTailscaleAddress(host)) return host
                }
            }
        }
        return null
    }
}
