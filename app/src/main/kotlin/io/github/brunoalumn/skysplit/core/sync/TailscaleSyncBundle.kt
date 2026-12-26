package io.github.brunoalumn.skysplit.core.sync

import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds
import io.github.brunoalumn.skysplit.core.model.OutdoorDaylightMode
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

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

    /** Rejects unknown/future major schema versions instead of silently coercing them. */
    fun validateSchemaVersion() {
        if (schemaVersion !in 1..CURRENT_SCHEMA_VERSION) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.UNSUPPORTED_VERSION,
                "Unsupported sync bundle schema version: $schemaVersion",
            )
        }
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MAX_SYNC_CITIES = 50
        const val MAX_SYNC_MODEL_IDS = 32
        const val MAX_SYNC_API_KEYS = 32
        const val MAX_SYNC_PEERS = 32

        /**
         * Wire JSON codec shared by [SyncBundle] and [SyncEnvelope]:
         * - `encodeDefaults = true` ensures `v` and `schemaVersion` are always emitted for Swift Codable.
         * - `explicitNulls = false` omits null optional sections (`bundle`, `re`, `apiKeys`, `pressure`) on the wire.
         * - `ignoreUnknownKeys = true` keeps forward compatibility across app versions.
         */
        val JSON: Json = Json {
            encodeDefaults = true
            explicitNulls = false
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

        /**
         * Decodes a [SyncBundle] from JSON with strict schema-version checking (`1..CURRENT_SCHEMA_VERSION`)
         * and section-level resilience so a single future/corrupt field never crashes or wipes valid sections.
         */
        fun decodeFromJson(text: String): SyncBundle {
            val element = try {
                JSON.parseToJsonElement(text)
            } catch (e: Exception) {
                throw SyncCryptoException(
                    SyncCryptoException.Reason.MALFORMED_ENVELOPE,
                    "Invalid sync bundle JSON",
                    e,
                )
            }
            return decodeFromJsonElement(element)
        }

        internal fun decodeFromJsonElement(element: JsonElement): SyncBundle {
            val obj = element as? JsonObject
                ?: throw SyncCryptoException(
                    SyncCryptoException.Reason.MALFORMED_ENVELOPE,
                    "Sync bundle must be a JSON object",
                )

            val versionElem = obj["schemaVersion"]
            val version = when {
                versionElem == null || versionElem is JsonNull -> CURRENT_SCHEMA_VERSION
                else -> (versionElem as? JsonPrimitive)?.intOrNull
                    ?: throw SyncCryptoException(
                        SyncCryptoException.Reason.UNSUPPORTED_VERSION,
                        "Invalid sync bundle schema version",
                    )
            }
            if (version !in 1..CURRENT_SCHEMA_VERSION) {
                throw SyncCryptoException(
                    SyncCryptoException.Reason.UNSUPPORTED_VERSION,
                    "Unsupported sync bundle schema version: $version",
                )
            }

            val cities = obj["cities"]?.let(::decodeCitiesTolerant)
            val compareModels = obj["compareModels"]?.let(::decodeCompareModelsTolerant)
            val units = obj["units"]?.let(::decodeUnitsTolerant)
            val preferences = obj["preferences"]?.let(::decodePreferencesTolerant)
            val apiKeys = obj["apiKeys"]?.let(::decodeApiKeysTolerant)

            return SyncBundle(
                schemaVersion = version,
                cities = cities,
                compareModels = compareModels,
                units = units,
                preferences = preferences,
                apiKeys = apiKeys,
            )
        }

        private fun decodeCitiesTolerant(element: JsonElement): SyncCities? {
            if (element is JsonNull) return null
            runCatching { JSON.decodeFromJsonElement(SyncCities.serializer(), element) }.getOrNull()?.let { return it }
            val obj = element as? JsonObject ?: return null
            val updatedAt = (obj["updatedAt"] as? JsonPrimitive)?.longOrNull ?: return null
            val rawItems = obj["items"] as? JsonArray ?: return SyncCities(updatedAt = updatedAt, items = emptyList())
            val items = rawItems.mapNotNull { itemElem ->
                runCatching { JSON.decodeFromJsonElement(SyncCity.serializer(), itemElem) }.getOrNull()
                    ?: decodeCityTolerant(itemElem)
            }
            return SyncCities(updatedAt = updatedAt, items = items)
        }

        private fun decodeCityTolerant(element: JsonElement): SyncCity? {
            val obj = element as? JsonObject ?: return null
            val name = obj.stringOrNull("name") ?: return null
            val lat = obj.finiteDoubleOrNull("latitude") ?: return null
            val lon = obj.finiteDoubleOrNull("longitude") ?: return null
            return SyncCity(
                name = name,
                country = obj.stringOrNull("country").orEmpty(),
                latitude = lat,
                longitude = lon,
                timeZone = obj.stringOrNull("timeZone").orEmpty(),
                forecastSource = obj.stringOrNull("forecastSource") ?: "openmeteo",
            )
        }

        private fun decodeCompareModelsTolerant(element: JsonElement): SyncCompareModels? {
            if (element is JsonNull) return null
            runCatching { JSON.decodeFromJsonElement(SyncCompareModels.serializer(), element) }.getOrNull()?.let { return it }
            val obj = element as? JsonObject ?: return null
            val updatedAt = (obj["updatedAt"] as? JsonPrimitive)?.longOrNull ?: return null
            val ids = (obj["selectedIds"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                ?: emptyList()
            return SyncCompareModels(updatedAt = updatedAt, selectedIds = ids)
        }

        private fun decodeUnitsTolerant(element: JsonElement): SyncUnits? {
            if (element is JsonNull) return null
            runCatching { JSON.decodeFromJsonElement(SyncUnits.serializer(), element) }.getOrNull()?.let { return it }
            val obj = element as? JsonObject ?: return null
            val updatedAt = (obj["updatedAt"] as? JsonPrimitive)?.longOrNull ?: return null
            return SyncUnits(
                updatedAt = updatedAt,
                temperature = obj.stringOrNull("temperature").orEmpty(),
                speed = obj.stringOrNull("speed").orEmpty(),
                precipitation = obj.stringOrNull("precipitation"),
                clock24h = obj.booleanOrNull("clock24h"),
                pressure = obj.stringOrNull("pressure"),
            )
        }

        private fun decodePreferencesTolerant(element: JsonElement): SyncPreferences? {
            if (element is JsonNull) return null
            runCatching { JSON.decodeFromJsonElement(SyncPreferences.serializer(), element) }.getOrNull()?.let { return it }
            val obj = element as? JsonObject ?: return null
            val updatedAt = (obj["updatedAt"] as? JsonPrimitive)?.longOrNull ?: return null
            return SyncPreferences(
                updatedAt = updatedAt,
                outdoorPreset = obj.stringOrNull("outdoorPreset") ?: "GENERAL",
                radarWindOverlay = obj.booleanOrNull("radarWindOverlay") ?: false,
                radarSpeed = obj.intOrNull("radarSpeed") ?: 1,
                divergenceAlerts = obj.booleanOrNull("divergenceAlerts") ?: false,
                divergenceStrict = obj.booleanOrNull("divergenceStrict") ?: false,
                rainStartingAlerts = obj.booleanOrNull("rainStartingAlerts") ?: true,
                alertRainThresholdMm = obj.finiteDoubleOrNull("alertRainThresholdMm") ?: 3.0,
                alertTempSpreadC = obj.finiteDoubleOrNull("alertTempSpreadC") ?: 5.0,
                quietHoursEnabled = obj.booleanOrNull("quietHoursEnabled") ?: true,
                quietHoursStartHour = obj.intOrNull("quietHoursStartHour") ?: 22,
                quietHoursEndHour = obj.intOrNull("quietHoursEndHour") ?: 7,
                weightConsensusByAccuracy = obj.booleanOrNull("weightConsensusByAccuracy") ?: false,
                showAirQuality = obj.booleanOrNull("showAirQuality"),
                aqiScale = obj.stringOrNull("aqiScale"),
                severeWeatherAlerts = obj.booleanOrNull("severeWeatherAlerts"),
                customOutdoorMaxWindKmh = obj.finiteDoubleOrNull("customOutdoorMaxWindKmh"),
                customOutdoorMaxCloudPct = obj.finiteDoubleOrNull("customOutdoorMaxCloudPct"),
                customOutdoorMinTempC = obj.finiteDoubleOrNull("customOutdoorMinTempC"),
                customOutdoorMaxTempC = obj.finiteDoubleOrNull("customOutdoorMaxTempC"),
                customOutdoorDaylightMode = obj.stringOrNull("customOutdoorDaylightMode"),
                radarCityPins = obj.booleanOrNull("radarCityPins"),
            )
        }

        private fun decodeApiKeysTolerant(element: JsonElement): SyncApiKeys? {
            if (element is JsonNull) return null
            runCatching { JSON.decodeFromJsonElement(SyncApiKeys.serializer(), element) }.getOrNull()?.let { return it }
            val obj = element as? JsonObject ?: return null
            val updatedAt = (obj["updatedAt"] as? JsonPrimitive)?.longOrNull ?: return null
            val keysObj = obj["keys"] as? JsonObject ?: return SyncApiKeys(updatedAt = updatedAt, keys = emptyMap())
            val keys = LinkedHashMap<String, String>()
            for ((k, v) in keysObj) {
                val str = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                keys[k] = str
            }
            return SyncApiKeys(updatedAt = updatedAt, keys = keys)
        }

        private fun JsonObject.stringOrNull(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.booleanOrNull(key: String): Boolean? =
            (this[key] as? JsonPrimitive)?.booleanOrNull

        private fun JsonObject.intOrNull(key: String): Int? =
            (this[key] as? JsonPrimitive)?.intOrNull

        private fun JsonObject.finiteDoubleOrNull(key: String): Double? =
            (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

        /**
         * Section-by-section last-write-wins merge with non-empty protection for [cities] and [apiKeys],
         * clock-skew resilience, duplicate-city collapsing, and strict collection caps.
         *
         * Rules (matching `mac-companion/Sources/Core/SyncBundle.swift`):
         * - A section is adopted from [remote] when `remote.updatedAt > local.updatedAt`, except an empty
         *   [cities] or [apiKeys] section (after sanitizing invalid entries) never wipes a non-empty local section.
         * - When [nowMillis] is provided, remote timestamps `<= 0` or far in the future (`> nowMillis + 15 min`)
         *   cannot overwrite valid local sections (`local.updatedAt > 0`); if filling an empty/default local
         *   section, a far-future remote timestamp is clamped to [nowMillis] so LWW is never poisoned.
         * - On equal `updatedAt`, each device keeps its own unless local is empty and remote is non-empty.
         * - Merging the same bundle twice is idempotent.
         * - When [acceptApiKeys] is false, [apiKeys] is neither adopted nor emitted in the result.
         */
        fun merge(
            local: SyncBundle,
            remote: SyncBundle,
            acceptApiKeys: Boolean = true,
            nowMillis: Long? = null,
        ): SyncMergeResult {
            val adopted = LinkedHashSet<SyncSection>()

            val sanitizedLocalCities = local.cities?.sanitized()
            val sanitizedRemoteCities = remote.cities?.sanitized()
            val (mergedCities, adoptedCities) = mergeSection(
                local = sanitizedLocalCities,
                remote = sanitizedRemoteCities,
                updatedAt = { it.updatedAt },
                withUpdatedAt = { section, ts -> section.copy(updatedAt = ts) },
                isEmpty = { it.items.isEmpty() },
                nowMillis = nowMillis,
            )
            if (adoptedCities) adopted.add(SyncSection.CITIES)

            val sanitizedLocalModels = local.compareModels?.sanitized()
            val sanitizedRemoteModels = remote.compareModels?.sanitized()
            val (mergedModels, adoptedModels) = mergeSection(
                local = sanitizedLocalModels,
                remote = sanitizedRemoteModels,
                updatedAt = { it.updatedAt },
                withUpdatedAt = { section, ts -> section.copy(updatedAt = ts) },
                isEmpty = { it.selectedIds.none { id -> WeatherModel.fromWireId(id) != null } },
                nowMillis = nowMillis,
            )
            if (adoptedModels) adopted.add(SyncSection.COMPARE_MODELS)

            val (mergedUnits, adoptedUnits) = mergeSection(
                local = local.units,
                remote = remote.units,
                updatedAt = { it.updatedAt },
                withUpdatedAt = { section, ts -> section.copy(updatedAt = ts) },
                isEmpty = { !it.hasAnyRecognizedUnit() },
                nowMillis = nowMillis,
            )
            if (adoptedUnits) adopted.add(SyncSection.UNITS)

            val sanitizedLocalPrefs = local.preferences?.sanitized()
            val sanitizedRemotePrefs = remote.preferences?.sanitized()
            val (mergedPrefs, adoptedPrefs) = mergeSection(
                local = sanitizedLocalPrefs,
                remote = sanitizedRemotePrefs,
                updatedAt = { it.updatedAt },
                withUpdatedAt = { section, ts -> section.copy(updatedAt = ts) },
                isEmpty = { false },
                nowMillis = nowMillis,
            )
            if (adoptedPrefs) adopted.add(SyncSection.PREFERENCES)

            val mergedKeys: SyncApiKeys? = if (!acceptApiKeys) {
                null
            } else {
                val sanitizedLocalKeys = local.apiKeys?.sanitized()
                val sanitizedRemoteKeys = remote.apiKeys?.sanitized()
                val (keys, adoptedKeys) = mergeSection(
                    local = sanitizedLocalKeys,
                    remote = sanitizedRemoteKeys,
                    updatedAt = { it.updatedAt },
                    withUpdatedAt = { section, ts -> section.copy(updatedAt = ts) },
                    isEmpty = { it.keys.isEmpty() },
                    nowMillis = nowMillis,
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
            withUpdatedAt: (T, Long) -> T,
            isEmpty: (T) -> Boolean,
            nowMillis: Long?,
        ): Pair<T?, Boolean> {
            val maxAllowedTime = nowMillis?.let { now ->
                if (now > Long.MAX_VALUE - SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS) {
                    Long.MAX_VALUE
                } else {
                    now + SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS
                }
            }

            fun clampedTimestamp(raw: Long): Long {
                if (raw <= 0L) return 0L
                if (nowMillis != null && maxAllowedTime != null && raw > maxAllowedTime) {
                    return nowMillis.coerceAtLeast(0L)
                }
                return raw
            }

            fun effectiveRemoteTimestamp(raw: Long): Long {
                if (raw <= 0L) return 0L
                if (maxAllowedTime != null && raw > maxAllowedTime) {
                    // Far-future skewed peer clock cannot overwrite valid local state.
                    return 0L
                }
                return raw
            }

            if (local == null) {
                if (remote == null || isEmpty(remote)) return null to false
                val remoteRaw = updatedAt(remote)
                val safeRemote = withUpdatedAt(remote, clampedTimestamp(remoteRaw))
                return safeRemote to true
            }
            if (remote == null) {
                val localRaw = updatedAt(local)
                val safeLocal = withUpdatedAt(local, clampedTimestamp(localRaw))
                return safeLocal to false
            }

            val localTime = clampedTimestamp(updatedAt(local))
            val safeLocal = if (localTime != updatedAt(local)) withUpdatedAt(local, localTime) else local

            val remoteRaw = updatedAt(remote)
            val remoteIsFarFuture = maxAllowedTime != null && remoteRaw > maxAllowedTime
            val remoteEffectiveTime = effectiveRemoteTimestamp(remoteRaw)
            val remoteClampedTime = clampedTimestamp(remoteRaw)

            val takeRemote = when {
                remoteIsFarFuture -> (localTime <= 0L || isEmpty(safeLocal)) && !isEmpty(remote)
                remoteEffectiveTime > localTime -> !isEmpty(remote) || isEmpty(safeLocal)
                remoteEffectiveTime == localTime -> isEmpty(safeLocal) && !isEmpty(remote)
                else -> false
            }
            return if (takeRemote) {
                val adoptedRemote = if (remoteClampedTime != remoteRaw) {
                    withUpdatedAt(remote, remoteClampedTime)
                } else {
                    remote
                }
                adoptedRemote to true
            } else {
                safeLocal to false
            }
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
) {
    /**
     * Filters out invalid entries, collapses duplicates using antimeridian-safe coordinates and
     * diacritic-folded names (matching [Formatters.isSameCity]), and caps at [SyncBundle.MAX_SYNC_CITIES].
     */
    fun sanitized(): SyncCities {
        if (items.isEmpty()) return this
        val keptCities = ArrayList<City>(minOf(items.size, SyncBundle.MAX_SYNC_CITIES))
        val keptSync = ArrayList<SyncCity>(minOf(items.size, SyncBundle.MAX_SYNC_CITIES))
        for (item in items) {
            if (!item.isValid()) continue
            val normalizedItem = item.sanitized()
            val candidateCity = normalizedItem.toCity()
            val duplicate = keptCities.any { existing -> Formatters.isSameCity(existing, candidateCity) }
            if (!duplicate) {
                keptCities.add(candidateCity)
                keptSync.add(normalizedItem)
                if (keptSync.size >= SyncBundle.MAX_SYNC_CITIES) break
            }
        }
        return if (keptSync == items) this else copy(items = keptSync)
    }
}

@Serializable
data class SyncCity(
    val name: String,
    val country: String = "",
    val latitude: Double,
    val longitude: Double,
    val timeZone: String = "",
    val forecastSource: String = "openmeteo",
) {
    fun isValid(): Boolean =
        name.trim().isNotEmpty() &&
            latitude.isFinite() && latitude in -90.0..90.0 &&
            longitude.isFinite() && longitude in -180.0..180.0

    fun sanitized(): SyncCity = copy(
        name = name.trim().take(MAX_NAME_LENGTH),
        country = country.trim().take(MAX_COUNTRY_LENGTH),
        timeZone = validateTimeZoneId(timeZone),
        forecastSource = forecastSource.trim().take(32).ifEmpty { "openmeteo" },
    )

    /** Converts this wire city to Skysplit 2.0's [City] model. */
    fun toCity(): City {
        val safeLat = if (latitude.isFinite() && latitude in -90.0..90.0) {
            if (abs(latitude) < 1e-6) 0.0 else latitude
        } else {
            0.0
        }
        val safeLon = if (longitude.isFinite() && longitude in -180.0..180.0) {
            if (abs(longitude) < 1e-6) 0.0 else longitude
        } else {
            0.0
        }
        val coordId = String.format(Locale.US, "%.4f,%.4f", safeLat, safeLon)
        return City(
            id = "sync:$coordId",
            name = name.trim().take(MAX_NAME_LENGTH),
            country = country.trim().take(MAX_COUNTRY_LENGTH),
            latitude = safeLat,
            longitude = safeLon,
            timeZoneId = validateTimeZoneId(timeZone).ifBlank { "UTC" },
        )
    }

    companion object {
        private const val MAX_NAME_LENGTH = 120
        private const val MAX_COUNTRY_LENGTH = 100
        private val VALID_TIME_ZONE_IDS: Set<String> by lazy {
            TimeZone.getAvailableIDs().toHashSet()
        }

        internal fun validateTimeZoneId(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return if (trimmed in VALID_TIME_ZONE_IDS) trimmed else ""
        }

        fun fromCity(city: City, forecastSource: String = "openmeteo"): SyncCity = SyncCity(
            name = city.name.trim().take(MAX_NAME_LENGTH),
            country = city.country.trim().take(MAX_COUNTRY_LENGTH),
            latitude = city.latitude,
            longitude = city.longitude,
            timeZone = validateTimeZoneId(city.timeZoneId).ifBlank { "UTC" },
            forecastSource = forecastSource,
        )
    }
}

@Serializable
data class SyncCompareModels(
    val updatedAt: Long,
    val selectedIds: List<String> = emptyList(),
) {
    fun sanitized(): SyncCompareModels {
        val clean = selectedIds
            .mapNotNull { id -> id.trim().takeIf { it.isNotEmpty() && it.length <= 64 } }
            .distinct()
            .take(SyncBundle.MAX_SYNC_MODEL_IDS)
        return if (clean == selectedIds) this else copy(selectedIds = clean)
    }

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
    val temperature: String = "",
    val speed: String = "",
    val precipitation: String? = null,
    val clock24h: Boolean? = null,
    val pressure: String? = null,
) {
    fun hasAnyRecognizedUnit(): Boolean =
        toTempUnit() != null ||
            toWindUnit() != null ||
            toPrecipUnit() != null ||
            toPressureUnit() != null ||
            clock24h != null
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

    fun toPrecipUnit(): PrecipUnit? = when (precipitation?.trim()?.lowercase(Locale.ROOT)) {
        "mm", "millimeters", "millimetres" -> PrecipUnit.MM
        "in", "inch", "inches" -> PrecipUnit.INCHES
        else -> null
    }

    fun toPressureUnit(): PressureUnit? = when (pressure?.trim()?.lowercase(Locale.ROOT)) {
        "hpa", "mb", "mbar" -> PressureUnit.HPA
        "inhg", "in_hg", "in hg" -> PressureUnit.INHG
        "mmhg", "mm_hg", "mm hg", "torr" -> PressureUnit.MMHG
        else -> null
    }

    companion object {
        fun pressureWireCode(unit: PressureUnit): String = unit.wireCode.lowercase(Locale.ROOT)

        fun fromSettings(
            settings: AppSettings,
            updatedAt: Long,
            resolvedClock24h: Boolean = settings.clockFormat != ClockFormat.H12,
        ): SyncUnits {
            return SyncUnits(
                updatedAt = updatedAt,
                temperature = settings.tempUnit.wireCode,
                speed = settings.windUnit.wireCode,
                precipitation = settings.precipUnit.wireCode,
                clock24h = resolvedClock24h,
                pressure = pressureWireCode(settings.pressureUnit),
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
    fun sanitized(): SyncPreferences = copy(
        radarSpeed = if (radarSpeed >= 2) 2 else 1,
        alertRainThresholdMm = alertRainThresholdMm.takeIf { it.isFinite() }?.coerceIn(0.5, 25.0) ?: 3.0,
        alertTempSpreadC = alertTempSpreadC.takeIf { it.isFinite() }?.coerceIn(1.5, 15.0) ?: 5.0,
        quietHoursStartHour = ((quietHoursStartHour % 24) + 24) % 24,
        quietHoursEndHour = ((quietHoursEndHour % 24) + 24) % 24,
        customOutdoorMaxWindKmh = customOutdoorMaxWindKmh?.takeIf { it.isFinite() },
        customOutdoorMaxCloudPct = customOutdoorMaxCloudPct?.takeIf { it.isFinite() },
        customOutdoorMinTempC = customOutdoorMinTempC?.takeIf { it.isFinite() },
        customOutdoorMaxTempC = customOutdoorMaxTempC?.takeIf { it.isFinite() },
    )

    fun toOutdoorPreset(): OutdoorPreset = OutdoorPreset.fromWireId(outdoorPreset)

    /** Strict resolver returning null for unknown future preset wire IDs so local preset is preserved. */
    fun toOutdoorPresetStrict(): OutdoorPreset? {
        val normalized = outdoorPreset.trim().uppercase(Locale.ROOT)
        return OutdoorPreset.entries.firstOrNull { it.wireId == normalized }
    }

    val effectiveShowAirQuality: Boolean
        get() = showAirQuality ?: true

    val effectiveSevereWeatherAlerts: Boolean
        get() = severeWeatherAlerts ?: true

    val effectiveRadarCityPins: Boolean
        get() = radarCityPins ?: true

    fun toAqiScale(): AqiScale? = AqiScale.fromWireCode(aqiScale)

    fun toCustomOutdoorThresholds(fallback: CustomOutdoorThresholds = CustomOutdoorThresholds()): CustomOutdoorThresholds {
        val safeWind = customOutdoorMaxWindKmh?.takeIf { it.isFinite() }
        val safeCloud = customOutdoorMaxCloudPct?.takeIf { it.isFinite() }
        val safeMin = customOutdoorMinTempC?.takeIf { it.isFinite() }
        val safeMax = customOutdoorMaxTempC?.takeIf { it.isFinite() }
        val safeDaylight = customOutdoorDaylightMode?.trim()?.uppercase(Locale.ROOT)?.let { code ->
            OutdoorDaylightMode.entries.firstOrNull { it.wireCode == code }
        }
        if (safeWind == null &&
            safeCloud == null &&
            safeMin == null &&
            safeMax == null &&
            safeDaylight == null
        ) {
            return fallback
        }
        return CustomOutdoorThresholds(
            maxWindKmh = safeWind ?: fallback.maxWindKmh,
            maxCloudPct = safeCloud ?: fallback.maxCloudPct,
            minTempC = safeMin ?: fallback.minTempC,
            maxTempC = safeMax ?: fallback.maxTempC,
            daylightMode = safeDaylight ?: fallback.daylightMode,
        ).normalized()
    }

    companion object {
        fun fromSettings(settings: AppSettings, updatedAt: Long): SyncPreferences {
            val custom = settings.customOutdoorThresholds.normalized()
            val safeRain = settings.alertRainThresholdMm.takeIf { it.isFinite() }?.coerceIn(0.5, 25.0) ?: 3.0
            val safeTemp = settings.alertTempSpreadC.takeIf { it.isFinite() }?.coerceIn(1.5, 15.0) ?: 5.0
            return SyncPreferences(
                updatedAt = updatedAt,
                outdoorPreset = settings.outdoorPreset.wireId,
                radarWindOverlay = settings.radarWindOverlay,
                radarSpeed = if (settings.radarPlaybackSpeed >= 2) 2 else 1,
                divergenceAlerts = settings.divergenceAlertsEnabled,
                divergenceStrict = settings.divergenceStrictMode,
                rainStartingAlerts = settings.rainStartingAlertsEnabled,
                alertRainThresholdMm = safeRain,
                alertTempSpreadC = safeTemp,
                quietHoursEnabled = settings.quietHoursEnabled,
                quietHoursStartHour = ((settings.quietHoursStartHour % 24) + 24) % 24,
                quietHoursEndHour = ((settings.quietHoursEndHour % 24) + 24) % 24,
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
    fun sanitized(): SyncApiKeys {
        if (keys.isEmpty()) return this
        val clean = LinkedHashMap<String, String>(minOf(keys.size, SyncBundle.MAX_SYNC_API_KEYS))
        for ((rawName, rawValue) in keys) {
            val name = rawName.trim()
            if (name.isEmpty() || name.length > MAX_KEY_NAME_LENGTH) continue
            val value = sanitize(rawValue)?.takeIf { it.isNotEmpty() } ?: continue
            clean[name] = value
            if (clean.size >= SyncBundle.MAX_SYNC_API_KEYS) break
        }
        return if (clean == keys) this else copy(keys = clean)
    }

    override fun toString(): String =
        "SyncApiKeys(updatedAt=$updatedAt, keyNames=${keys.keys})"

    companion object {
        const val KEY_AEMET = "aemet"
        const val MAX_KEY_LENGTH = 1024
        const val MAX_KEY_NAME_LENGTH = 64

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
            val safeNow = nowMillis.coerceAtLeast(0L)
            val maxReasonable = if (safeNow > Long.MAX_VALUE - SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS) {
                Long.MAX_VALUE
            } else {
                safeNow + SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS
            }
            return when {
                previous == null -> SyncSectionState(fingerprint, if (isDefault) 0L else safeNow)
                previous.fingerprint == fingerprint -> {
                    // Self-heal negative or far-future poisoned local timestamps even when unchanged.
                    val healedTs = when {
                        previous.updatedAt < 0L -> 0L
                        safeNow > 0L && previous.updatedAt > maxReasonable -> safeNow
                        else -> previous.updatedAt
                    }
                    if (healedTs == previous.updatedAt) previous else previous.copy(updatedAt = healedTs)
                }
                else -> {
                    val nextTimestamp = when {
                        previous.updatedAt < 0L -> safeNow
                        safeNow > 0L && previous.updatedAt > maxReasonable -> safeNow
                        previous.updatedAt == Long.MAX_VALUE -> Long.MAX_VALUE
                        else -> maxOf(safeNow, previous.updatedAt + 1L)
                    }
                    SyncSectionState(fingerprint, nextTimestamp)
                }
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
