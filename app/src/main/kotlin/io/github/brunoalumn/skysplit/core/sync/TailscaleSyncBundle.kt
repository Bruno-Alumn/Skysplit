package io.github.brunoalumn.skysplit.core.sync

import io.github.brunoalumn.skysplit.core.engine.AccuracyBucket
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.AccuracySnapshot
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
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
    ACCURACY("accuracy"),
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
    val accuracy: SyncAccuracy? = null,
) {
    /** Returns a copy stripped of private API keys. */
    fun withoutApiKeys(): SyncBundle = copy(apiKeys = null)

    /**
     * Deterministically trims [accuracy] (oldest UTC days first, then oldest pending, then cities)
     * until the **actual sealed `SKS1:` encrypted wire frame** for the full [SyncEnvelope] fits
     * within [maxFrameBytes] (`<= 512 KB`). All non-accuracy sections remain untouched.
     */
    fun fittedForSealedFrame(
        envelopeId: String = "",
        fromDevice: String = "",
        envelopeType: String = SyncEnvelope.TYPE_SYNC_EXCHANGE,
        nowMillis: Long = 0L,
        maxFrameBytes: Int = TailscaleSyncCrypto.MAX_FRAME_BYTES,
    ): SyncBundle {
        val currentAcc = accuracy ?: return this
        val probeId = envelopeId.ifEmpty { SyncEnvelope.REPLY_PREFIX + "0".repeat(32) }
        fun fits(candidate: SyncBundle): Boolean {
            val env = SyncEnvelope(
                v = SyncEnvelope.VERSION,
                id = probeId,
                ts = nowMillis,
                from = fromDevice,
                type = envelopeType,
                bundle = candidate,
            )
            val utf8Bytes = JSON.encodeToString(SyncEnvelope.serializer(), env).toByteArray(Charsets.UTF_8).size
            return TailscaleSyncCrypto.sealedFrameByteLength(utf8Bytes) <= maxFrameBytes
        }
        if (fits(this)) return this

        var acc: SyncAccuracy? = currentAcc
        while (acc != null) {
            val candidate = copy(accuracy = acc.takeUnless { it.isEmpty() })
            if (fits(candidate)) return candidate
            if (acc.isEmpty()) break
            val trimmed = SyncAccuracy.trimOneStep(acc)
            acc = if (trimmed == acc || trimmed.isEmpty()) null else trimmed
        }
        return copy(accuracy = null)
    }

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
            val accuracy = obj["accuracy"]?.let(::decodeAccuracyTolerant)

            return SyncBundle(
                schemaVersion = version,
                cities = cities,
                compareModels = compareModels,
                units = units,
                preferences = preferences,
                apiKeys = apiKeys,
                accuracy = accuracy,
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

        private fun decodeAccuracyTolerant(element: JsonElement): SyncAccuracy? {
            if (element is JsonNull) return null
            val obj = element as? JsonObject ?: return null
            val updatedAt = (obj["updatedAt"] as? JsonPrimitive)?.longOrNull ?: 0L
            val rawCities = obj["cities"] as? JsonArray ?: return SyncAccuracy(updatedAt = updatedAt.coerceAtLeast(0L))
            val cities = rawCities.mapNotNull(::decodeAccuracyCityTolerant)
            return SyncAccuracy(
                updatedAt = updatedAt.coerceAtLeast(0L),
                cities = cities,
            )
        }

        private fun decodeAccuracyCityTolerant(element: JsonElement): SyncAccuracyCity? {
            val obj = element as? JsonObject ?: return null
            val rawCoordKey = obj.stringOrNull("coordKey") ?: return null
            val coordKey = SyncAccuracyCity.normalizeCoordKey(rawCoordKey) ?: return null
            val cityName = obj.stringOrNull("cityName")?.trim()?.take(120).orEmpty()
            val buckets = (obj["buckets"] as? JsonArray)?.mapNotNull(::decodeAccuracyBucketTolerant).orEmpty()
            val pending = (obj["pending"] as? JsonArray)?.mapNotNull(::decodeAccuracySnapshotTolerant).orEmpty()
            return SyncAccuracyCity(
                coordKey = coordKey,
                cityName = cityName,
                buckets = buckets,
                pending = pending,
            )
        }

        private fun decodeAccuracyBucketTolerant(element: JsonElement): AccuracyBucket? {
            val obj = element as? JsonObject ?: return null
            val rawModel = obj.stringOrNull("m") ?: return null
            val model = WeatherModel.fromWireId(rawModel) ?: return null
            val day = obj.intOrNull("d") ?: return null
            val lead = obj.intOrNull("l") ?: return null
            val sampleCount = obj.intOrNull("n") ?: return null
            val bucket = AccuracyBucket(
                modelWireId = model.wireId,
                utcDay = day,
                leadHours = lead,
                sampleCount = sampleCount,
                temperatureCount = obj.intOrNull("cn") ?: 0,
                temperatureErrorSum = obj.finiteDoubleOrNull("ce") ?: 0.0,
                windCount = obj.intOrNull("wn") ?: 0,
                windErrorSum = obj.finiteDoubleOrNull("we") ?: 0.0,
                rainCount = obj.intOrNull("rn") ?: 0,
                rainHits = obj.intOrNull("rh") ?: 0,
                relativeCount = obj.intOrNull("vn") ?: 0,
                relativeScoreSum = obj.finiteDoubleOrNull("vs") ?: 0.0,
                temperatureBiasSum = obj.finiteDoubleOrNull("cb") ?: 0.0,
                windBiasSum = obj.finiteDoubleOrNull("wb") ?: 0.0,
                rainFalseAlarms = obj.intOrNull("rf") ?: 0,
                temperatureRelativeCount = obj.intOrNull("cv") ?: 0,
                temperatureRelativeSum = obj.finiteDoubleOrNull("cs") ?: 0.0,
                rainRelativeCount = obj.intOrNull("rv") ?: 0,
                rainRelativeSum = obj.finiteDoubleOrNull("rs") ?: 0.0,
                windRelativeCount = obj.intOrNull("wv") ?: 0,
                windRelativeSum = obj.finiteDoubleOrNull("ws") ?: 0.0,
                verifiedHoursMask = obj.intOrNull("hm") ?: 0,
            )
            return AccuracyEngine.sanitizeBucketForSync(bucket)
        }

        private fun decodeAccuracySnapshotTolerant(element: JsonElement): AccuracySnapshot? {
            val obj = element as? JsonObject ?: return null
            val rawModel = obj.stringOrNull("m") ?: return null
            val model = WeatherModel.fromWireId(rawModel) ?: return null
            val lead = obj.intOrNull("l") ?: return null
            val rawTarget = (obj["t"] as? JsonPrimitive)?.longOrNull
                ?: (obj["t"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
                ?: return null
            val targetMs = SyncAccuracyCity.normalizeWireEpochMillis(rawTarget)
            val rawRainStart = (obj["s"] as? JsonPrimitive)?.longOrNull
                ?: (obj["s"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
            val rainStartMs = rawRainStart?.let(SyncAccuracyCity::normalizeWireEpochMillis)
                ?.takeIf { it != targetMs }
            val snap = AccuracySnapshot(
                modelWireId = model.wireId,
                leadHours = lead,
                targetEpochMillis = targetMs,
                temperatureC = obj.finiteDoubleOrNull("c"),
                windSpeedMs = obj.finiteDoubleOrNull("w"),
                precipitationMm = obj.finiteDoubleOrNull("p"),
                rainStartEpochMillis = rainStartMs,
                rainHours = obj.intOrNull("h") ?: 1,
            )
            return AccuracyEngine.sanitizeSnapshotForSync(snap)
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

            val (mergedAccuracy, adoptedAccuracy) = SyncAccuracy.merge(
                local = local.accuracy,
                remote = remote.accuracy,
                nowMillis = nowMillis,
            )
            if (adoptedAccuracy) adopted.add(SyncSection.ACCURACY)

            val merged = SyncBundle(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                cities = mergedCities,
                compareModels = mergedModels,
                units = mergedUnits,
                preferences = mergedPrefs,
                apiKeys = mergedKeys,
                accuracy = mergedAccuracy,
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
    fun sanitized(): SyncPreferences {
        val safeMin = customOutdoorMinTempC?.takeIf { it.isFinite() }?.coerceIn(-20.0, 35.0)
        val rawMax = customOutdoorMaxTempC?.takeIf { it.isFinite() }?.coerceIn(-18.0, 45.0)
        val safeMax = if (safeMin != null && rawMax != null) maxOf(rawMax, safeMin + 2.0).coerceAtMost(45.0) else rawMax
        return copy(
            radarSpeed = if (radarSpeed >= 2) 2 else 1,
            alertRainThresholdMm = alertRainThresholdMm.takeIf { it.isFinite() }?.coerceIn(0.5, 25.0) ?: 3.0,
            alertTempSpreadC = alertTempSpreadC.takeIf { it.isFinite() }?.coerceIn(1.5, 15.0) ?: 5.0,
            quietHoursStartHour = ((quietHoursStartHour % 24) + 24) % 24,
            quietHoursEndHour = ((quietHoursEndHour % 24) + 24) % 24,
            customOutdoorMaxWindKmh = customOutdoorMaxWindKmh?.takeIf { it.isFinite() }?.coerceIn(10.0, 60.0),
            customOutdoorMaxCloudPct = customOutdoorMaxCloudPct?.takeIf { it.isFinite() }?.coerceIn(10.0, 100.0),
            customOutdoorMinTempC = safeMin,
            customOutdoorMaxTempC = safeMax,
        )
    }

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
 * Cross-platform accuracy verification payload for one city inside [SyncAccuracy], keyed by
 * canonical rounded coordinates ([coordKey]) so Android, macOS, and iOS pool observations
 * seamlessly even when local city UUIDs differ.
 */
@Serializable
data class SyncAccuracyCity(
    val coordKey: String,
    val cityName: String = "",
    val buckets: List<AccuracyBucket> = emptyList(),
    val pending: List<AccuracySnapshot> = emptyList(),
) {
    fun toHistoryFile(cityId: String = coordKey): AccuracyHistoryFile = AccuracyHistoryFile(
        version = AccuracyHistoryFile.CURRENT_VERSION,
        cityId = cityId,
        pending = pending,
        buckets = buckets,
    )

    companion object {
        private const val MAX_CITY_NAME_LENGTH = 120
        const val COORD_MATCH_TOLERANCE_DEG: Double = 0.05
        private const val EPOCH_SECONDS_UPPER_BOUND: Long = 99_999_999_999L

        /**
         * Canonical `%.2f,%.2f` coordinate key matching Android [City.coordKey], macOS, and iOS:
         * US locale, `|lat| < 0.005 -> 0.00`, `|lat| >= 89.995 -> lon 0.00`,
         * `|lon| < 0.005 -> 0.00`, `|lon| >= 179.995 -> 180.00`.
         */
        fun canonicalCoordKey(latitude: Double, longitude: Double): String =
            City.canonicalCoordKey(latitude, longitude)

        /**
         * Parses a wire `coordKey` (`"lat,lon"`, tolerating `"lat_lon"` fallback) into validated
         * `(latitude, longitude)` degrees, or null if malformed/out-of-range.
         */
        fun parseCoordKey(raw: String): Pair<Double, Double>? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.length > 64) return null
            val sep = when {
                ',' in trimmed -> ','
                '_' in trimmed -> '_'
                else -> return null
            }
            val parts = trimmed.split(sep)
            if (parts.size != 2) return null
            val lat = parts[0].trim().toDoubleOrNull() ?: return null
            val lon = parts[1].trim().toDoubleOrNull() ?: return null
            if (!lat.isFinite() || !lon.isFinite()) return null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            return lat to lon
        }

        fun normalizeCoordKey(raw: String): String? {
            val (lat, lon) = parseCoordKey(raw) ?: return null
            return canonicalCoordKey(lat, lon)
        }

        fun matchesCity(
            coordKey: String,
            city: City,
            toleranceDeg: Double = COORD_MATCH_TOLERANCE_DEG,
        ): Boolean {
            val normKey = normalizeCoordKey(coordKey) ?: return false
            if (normKey == city.coordKey) return true
            val (lat, lon) = parseCoordKey(normKey) ?: return false
            return coordinatesWithinTolerance(lat, lon, city.latitude, city.longitude, toleranceDeg)
        }

        fun matchesCoordKey(
            a: String,
            b: String,
            toleranceDeg: Double = COORD_MATCH_TOLERANCE_DEG,
        ): Boolean {
            val normA = normalizeCoordKey(a) ?: return false
            val normB = normalizeCoordKey(b) ?: return false
            if (normA == normB) return true
            val (latA, lonA) = parseCoordKey(normA) ?: return false
            val (latB, lonB) = parseCoordKey(normB) ?: return false
            return coordinatesWithinTolerance(latA, lonA, latB, lonB, toleranceDeg)
        }

        private fun coordinatesWithinTolerance(
            latA: Double,
            lonA: Double,
            latB: Double,
            lonB: Double,
            toleranceDeg: Double,
        ): Boolean {
            if (!latA.isFinite() || !lonA.isFinite() || !latB.isFinite() || !lonB.isFinite()) return false
            val dLat = abs(latA - latB)
            if (dLat > toleranceDeg) return false
            if (abs(latA) >= 89.95 && abs(latB) >= 89.95 && (latA >= 0.0) == (latB >= 0.0)) return true
            val rawDLon = abs(lonA - lonB)
            val dLon = minOf(rawDLon, 360.0 - rawDLon)
            return dLon <= toleranceDeg
        }

        /**
         * Normalizes wire pending snapshot timestamps to epoch milliseconds, defensively
         * converting legacy/peer epoch-second values (`1..99_999_999_999`) by `* 1000`.
         */
        fun normalizeWireEpochMillis(raw: Long): Long =
            if (raw in 1L..EPOCH_SECONDS_UPPER_BOUND) raw * 1_000L else raw

        fun fromHistory(city: City, history: AccuracyHistoryFile): SyncAccuracyCity = SyncAccuracyCity(
            coordKey = canonicalCoordKey(city.latitude, city.longitude),
            cityName = city.name.trim().take(MAX_CITY_NAME_LENGTH),
            buckets = history.buckets,
            pending = history.pending,
        )
    }
}

/**
 * Pooled multi-city accuracy history section inside [SyncBundle] (`schemaVersion = 1`).
 *
 * Unlike LWW settings sections, [SyncAccuracy] merges via strictly idempotent CRDT union across
 * all peers on the tailnet and enforces hard wire caps (`<= 16` cities, 30-day rolling window,
 * `<= 600` buckets total, `<= 180` pending total, `<= 320 KB` plaintext JSON) so the encrypted
 * `SKS1:` frame stays safely below `512 KB`.
 */
@Serializable
data class SyncAccuracy(
    val updatedAt: Long = 0L,
    val cities: List<SyncAccuracyCity> = emptyList(),
) {
    fun isEmpty(): Boolean = cities.none { it.buckets.isNotEmpty() || it.pending.isNotEmpty() }

    /**
     * Sanitizes, CRDT-deduplicates cities/buckets/pending, enforces 30-day / 72-hour retention
     * when [nowMillis] is supplied, applies strict global caps (`16` cities, `600` buckets,
     * `180` pending), and trims oldest UTC days/pending if needed to fit within [MAX_ACCURACY_JSON_BYTES].
     */
    fun sanitized(nowMillis: Long? = null): SyncAccuracy {
        val safeTs = clampTimestamp(updatedAt, nowMillis)
        if (cities.isEmpty()) return SyncAccuracy(updatedAt = safeTs, cities = emptyList())

        val effectiveNow = nowMillis ?: inferReferenceNowMillis(cities)
        val mergedByCity = ArrayList<SyncAccuracyCity>()

        // Pre-sort by normalized coordKey so proximity-collapsing is strictly order-independent.
        val normalizedIncoming = cities
            .mapNotNull { rawCity ->
                val normKey = SyncAccuracyCity.normalizeCoordKey(rawCity.coordKey) ?: return@mapNotNull null
                normKey to rawCity
            }
            .sortedBy { it.first }

        for ((normKey, rawCity) in normalizedIncoming) {
            val cleanName = rawCity.cityName.trim().take(120)
            val normalizedPending = rawCity.pending.mapNotNull { snap ->
                val targetMs = SyncAccuracyCity.normalizeWireEpochMillis(snap.targetEpochMillis)
                if (targetMs <= 0L) return@mapNotNull null
                val rainStartMs = snap.rainStartEpochMillis
                    ?.let(SyncAccuracyCity::normalizeWireEpochMillis)
                    ?.takeIf { it > 0L && it != targetMs }
                AccuracyEngine.sanitizeSnapshotForSync(
                    snap.copy(
                        targetEpochMillis = targetMs,
                        rainStartEpochMillis = rainStartMs,
                    ),
                )
            }
            val normalizedBuckets = rawCity.buckets.mapNotNull(AccuracyEngine::sanitizeBucketForSync)
            val history = AccuracyEngine.mergeHistories(
                local = AccuracyHistoryFile(cityId = normKey),
                remote = AccuracyHistoryFile(
                    cityId = normKey,
                    pending = normalizedPending,
                    buckets = normalizedBuckets,
                ),
                nowMillis = effectiveNow,
            )
            if (history.buckets.isEmpty() && history.pending.isEmpty()) continue

            val existingIdx = mergedByCity.indexOfFirst {
                SyncAccuracyCity.matchesCoordKey(it.coordKey, normKey)
            }
            if (existingIdx >= 0) {
                val existing = mergedByCity[existingIdx]
                val combined = AccuracyEngine.mergeHistories(
                    local = existing.toHistoryFile(existing.coordKey),
                    remote = history,
                    nowMillis = effectiveNow,
                )
                val canonicalKey = minOf(existing.coordKey, normKey)
                val canonicalName = pickDeterministicCityName(existing.cityName, cleanName)
                mergedByCity[existingIdx] = existing.copy(
                    coordKey = canonicalKey,
                    cityName = canonicalName,
                    buckets = combined.buckets,
                    pending = combined.pending,
                )
            } else {
                mergedByCity.add(
                    SyncAccuracyCity(
                        coordKey = normKey,
                        cityName = cleanName,
                        buckets = history.buckets,
                        pending = history.pending,
                    ),
                )
            }
        }

        if (mergedByCity.isEmpty()) {
            return SyncAccuracy(updatedAt = safeTs, cities = emptyList())
        }

        // 1. Canonical sort + cap at MAX_ACCURACY_CITIES (16), prioritizing most recently active cities.
        var cappedCities = mergedByCity
            .sortedWith(
                compareByDescending<SyncAccuracyCity> { cityActivityTimestamp(it) }
                    .thenByDescending { it.buckets.size + it.pending.size }
                    .thenBy { it.coordKey },
            )
            .take(MAX_ACCURACY_CITIES)
            .sortedBy { it.coordKey }

        // 2. Enforce global bucket cap (<= 600) and global pending cap (<= 180).
        cappedCities = enforceGlobalBucketCap(cappedCities, MAX_ACCURACY_BUCKETS)
        cappedCities = enforceGlobalPendingCap(cappedCities, MAX_ACCURACY_PENDING)
        cappedCities = canonicalizeCities(cappedCities)

        // 3. Enforce plaintext JSON byte cap (<= 320 KB) so sealed SKS1: frame stays < 512 KB.
        var candidate = SyncAccuracy(updatedAt = safeTs, cities = cappedCities)
        while (candidate.cities.isNotEmpty() && encodedUtf8Bytes(candidate) > MAX_ACCURACY_JSON_BYTES) {
            val trimmed = trimOldestDataStep(candidate.cities)
            if (trimmed == candidate.cities) break
            candidate = candidate.copy(cities = canonicalizeCities(trimmed))
        }
        return candidate
    }

    companion object {
        const val MAX_ACCURACY_CITIES: Int = 16
        const val MAX_ACCURACY_BUCKETS: Int = 600
        const val MAX_ACCURACY_PENDING: Int = 180
        /** 320 KB plaintext JSON cap -> Base64 + AES-GCM frame stays safely under 512 KB. */
        const val MAX_ACCURACY_JSON_BYTES: Int = 320 * 1024

        /**
         * CRDT union merge of [local] and [remote] accuracy sections.
         * Returns `(merged, adopted)` where `adopted` is true iff the merged accuracy content
         * differs from sanitized [local] (guaranteeing idempotency on repeated syncs).
         */
        fun merge(
            local: SyncAccuracy?,
            remote: SyncAccuracy?,
            nowMillis: Long? = null,
        ): Pair<SyncAccuracy?, Boolean> {
            val cleanLocal = local?.sanitized(nowMillis)?.takeUnless { it.isEmpty() }
            val cleanRemote = remote?.sanitized(nowMillis)?.takeUnless { it.isEmpty() }

            if (cleanLocal == null && cleanRemote == null) return null to false
            if (cleanLocal == null && cleanRemote != null) {
                return cleanRemote to true
            }
            if (cleanLocal != null && cleanRemote == null) {
                return cleanLocal to false
            }

            val loc = cleanLocal!!
            val rem = cleanRemote!!
            val effectiveNow = nowMillis ?: maxOf(
                inferReferenceNowMillis(loc.cities),
                inferReferenceNowMillis(rem.cities),
            )
            val allIncoming = (loc.cities + rem.cities).sortedBy { it.coordKey }
            val combinedCities = ArrayList<SyncAccuracyCity>(allIncoming.size)

            for (incomingCity in allIncoming) {
                val matchIdx = combinedCities.indexOfFirst {
                    SyncAccuracyCity.matchesCoordKey(it.coordKey, incomingCity.coordKey)
                }
                if (matchIdx >= 0) {
                    val existing = combinedCities[matchIdx]
                    val canonicalKey = minOf(existing.coordKey, incomingCity.coordKey)
                    val canonicalName = pickDeterministicCityName(existing.cityName, incomingCity.cityName)
                    val mergedHistory = AccuracyEngine.mergeHistories(
                        local = existing.toHistoryFile(canonicalKey),
                        remote = incomingCity.toHistoryFile(canonicalKey),
                        nowMillis = effectiveNow,
                    )
                    combinedCities[matchIdx] = existing.copy(
                        coordKey = canonicalKey,
                        cityName = canonicalName,
                        buckets = mergedHistory.buckets,
                        pending = mergedHistory.pending,
                    )
                } else {
                    combinedCities.add(incomingCity)
                }
            }

            val mergedTs = clampTimestamp(maxOf(loc.updatedAt, rem.updatedAt), nowMillis)
            val merged = SyncAccuracy(
                updatedAt = mergedTs,
                cities = combinedCities,
            ).sanitized(nowMillis)

            val contentChanged = !hasSameAccuracyContent(loc, merged)
            val finalMerged = if (contentChanged) {
                merged
            } else {
                // Keep local untouched when remote added zero new observations/pending snapshots.
                loc
            }
            return finalMerged to contentChanged
        }

        private fun hasSameAccuracyContent(a: SyncAccuracy, b: SyncAccuracy): Boolean {
            if (a.cities.size != b.cities.size) return false
            for (i in a.cities.indices) {
                val ca = a.cities[i]
                val cb = b.cities[i]
                if (ca.coordKey != cb.coordKey) return false
                if (ca.buckets != cb.buckets) return false
                if (ca.pending != cb.pending) return false
            }
            return true
        }

        private fun clampTimestamp(raw: Long, nowMillis: Long?): Long {
            if (raw <= 0L) return 0L
            if (nowMillis == null) return raw
            val maxAllowed = if (nowMillis > Long.MAX_VALUE - SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS) {
                Long.MAX_VALUE
            } else {
                nowMillis + SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS
            }
            return if (raw > maxAllowed) nowMillis.coerceAtLeast(0L) else raw
        }

        private fun pickDeterministicCityName(a: String, b: String): String {
            val cleanA = a.trim().take(120)
            val cleanB = b.trim().take(120)
            return when {
                cleanA.isEmpty() -> cleanB
                cleanB.isEmpty() -> cleanA
                else -> minOf(cleanA, cleanB)
            }
        }

        private const val MAX_REASONABLE_UTC_DAY: Int = 100_000 // ~year 2243
        private const val MAX_REASONABLE_EPOCH_MILLIS: Long = 8_640_000_000_000_000L

        private fun inferReferenceNowMillis(cities: List<SyncAccuracyCity>): Long {
            var maxDayMillis = 0L
            var maxPendingMillis = 0L
            for (city in cities) {
                for (b in city.buckets) {
                    if (b.utcDay !in 1..MAX_REASONABLE_UTC_DAY) continue
                    val dayEnd = b.utcDay.toLong() * ForecastAligner.DAY_MILLIS + (ForecastAligner.DAY_MILLIS - 1L)
                    if (dayEnd > maxDayMillis) maxDayMillis = dayEnd
                }
                for (p in city.pending) {
                    val targetMs = SyncAccuracyCity.normalizeWireEpochMillis(p.targetEpochMillis)
                    if (targetMs in 1L..MAX_REASONABLE_EPOCH_MILLIS && targetMs > maxPendingMillis) {
                        maxPendingMillis = targetMs
                    }
                }
            }
            val inferred = maxOf(maxDayMillis, maxPendingMillis)
            return if (inferred > 0L) inferred else System.currentTimeMillis()
        }

        private fun cityActivityTimestamp(city: SyncAccuracyCity): Long {
            val maxBucketMs = city.buckets.maxOfOrNull { it.utcDay.toLong() * ForecastAligner.DAY_MILLIS } ?: 0L
            val maxPendingMs = city.pending.maxOfOrNull { it.targetEpochMillis } ?: 0L
            return maxOf(maxBucketMs, maxPendingMs)
        }

        private fun enforceGlobalBucketCap(
            cities: List<SyncAccuracyCity>,
            maxBuckets: Int,
        ): List<SyncAccuracyCity> {
            val total = cities.sumOf { it.buckets.size }
            if (total <= maxBuckets) return cities
            data class IndexedBucket(val cityIdx: Int, val coordKey: String, val bucket: AccuracyBucket)
            val all = ArrayList<IndexedBucket>(total)
            cities.forEachIndexed { idx, city ->
                for (b in city.buckets) {
                    all.add(IndexedBucket(idx, city.coordKey, b))
                }
            }
            val kept = all.sortedWith(
                compareByDescending<IndexedBucket> { it.bucket.utcDay }
                    .thenByDescending { it.bucket.sampleCount }
                    .thenBy { it.coordKey }
                    .thenBy { it.bucket.modelWireId }
                    .thenBy { it.bucket.leadHours },
            ).take(maxBuckets)
            val byCity = Array<MutableList<AccuracyBucket>>(cities.size) { ArrayList() }
            for (item in kept) {
                byCity[item.cityIdx].add(item.bucket)
            }
            return cities.mapIndexed { idx, city -> city.copy(buckets = byCity[idx]) }
        }

        private fun enforceGlobalPendingCap(
            cities: List<SyncAccuracyCity>,
            maxPending: Int,
        ): List<SyncAccuracyCity> {
            val total = cities.sumOf { it.pending.size }
            if (total <= maxPending) return cities
            data class IndexedSnap(val cityIdx: Int, val coordKey: String, val snap: AccuracySnapshot)
            val all = ArrayList<IndexedSnap>(total)
            cities.forEachIndexed { idx, city ->
                for (p in city.pending) {
                    all.add(IndexedSnap(idx, city.coordKey, p))
                }
            }
            val kept = all.sortedWith(
                compareByDescending<IndexedSnap> { it.snap.targetEpochMillis }
                    .thenBy { it.snap.leadHours }
                    .thenBy { it.coordKey }
                    .thenBy { it.snap.modelWireId },
            ).take(maxPending)
            val byCity = Array<MutableList<AccuracySnapshot>>(cities.size) { ArrayList() }
            for (item in kept) {
                byCity[item.cityIdx].add(item.snap)
            }
            return cities.mapIndexed { idx, city -> city.copy(pending = byCity[idx]) }
        }

        private fun canonicalizeCities(cities: List<SyncAccuracyCity>): List<SyncAccuracyCity> =
            cities.mapNotNull { city ->
                if (city.buckets.isEmpty() && city.pending.isEmpty()) return@mapNotNull null
                city.copy(
                    buckets = city.buckets.sortedWith(
                        compareBy<AccuracyBucket> { it.utcDay }
                            .thenBy { it.modelWireId }
                            .thenBy { it.leadHours },
                    ),
                    pending = city.pending.sortedWith(
                        compareBy<AccuracySnapshot> { it.targetEpochMillis }
                            .thenBy { it.leadHours }
                            .thenBy { it.modelWireId },
                    ),
                )
            }.sortedBy { it.coordKey }

        private fun encodedUtf8Bytes(accuracy: SyncAccuracy): Int =
            SyncBundle.JSON.encodeToString(serializer(), accuracy).toByteArray(Charsets.UTF_8).size

        internal fun trimOneStep(accuracy: SyncAccuracy): SyncAccuracy {
            val trimmedCities = canonicalizeCities(trimOldestDataStep(accuracy.cities))
            return accuracy.copy(cities = trimmedCities)
        }

        private fun trimOldestDataStep(cities: List<SyncAccuracyCity>): List<SyncAccuracyCity> {
            val minDay = cities.flatMap { it.buckets }.minOfOrNull { it.utcDay }
            if (minDay != null) {
                return cities.map { city ->
                    city.copy(buckets = city.buckets.filterNot { it.utcDay == minDay })
                }
            }
            val totalPending = cities.sumOf { it.pending.size }
            if (totalPending <= 1) {
                return emptyList()
            }
            val targetPending = (totalPending * 3) / 4
            return enforceGlobalPendingCap(cities, targetPending.coerceAtLeast(0))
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
     * Rejects octal-ambiguous leading zeros (`010.0.0.1`), empty zone IDs, and control characters.
     */
    fun ipv4Bytes(address: String): IntArray? {
        val host = stripHostDecorators(address) ?: return null
        if (host.contains(':')) {
            val v6 = ipv6Bytes(address) ?: return null
            val isV4Mapped = (0 until 10).all { v6[it] == 0 } && v6[10] == 0xFF && v6[11] == 0xFF
            return if (isV4Mapped) intArrayOf(v6[12], v6[13], v6[14], v6[15]) else null
        }
        return parseStrictIpv4Octets(host)
    }

    private fun parseStrictIpv4Octets(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3) return null
            if (part.length > 1 && part[0] == '0') return null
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
     * Parses an IPv6 literal (with optional `[brackets]` and `%scope`, supporting `::` compression
     * and RFC 4291 trailing dotted IPv4 like `::ffff:100.64.0.1` or `0:0:0:0:0:ffff:100.64.0.1`)
     * into 16 unsigned byte values (`0..255`), or returns null if invalid.
     */
    fun ipv6Bytes(address: String): IntArray? {
        val host = stripHostDecorators(address) ?: return null
        if (!host.contains(':')) return null

        val doubleColonIdx = host.indexOf("::")
        if (doubleColonIdx >= 0 && host.indexOf("::", doubleColonIdx + 2) >= 0) {
            return null // Multiple "::" compressions are invalid in RFC 4291.
        }

        // Handle RFC 4291 IPv4-embedded IPv6 suffix (e.g., "::ffff:100.64.0.1", "0:0:0:0:0:ffff:8.8.8.8").
        val trailingIpv4: IntArray?
        val hexPart: String
        val targetHexGroups: Int
        if (host.contains('.')) {
            val lastColon = host.lastIndexOf(':')
            if (lastColon < 0) return null
            val v4Part = host.substring(lastColon + 1)
            trailingIpv4 = parseStrictIpv4Octets(v4Part) ?: return null
            hexPart = if (lastColon > 0 && host[lastColon - 1] == ':') {
                // Keep the "::" marker intact when the IPv4 immediately follows "::" (e.g. "::100.64.0.1").
                host.substring(0, lastColon + 1)
            } else {
                host.substring(0, lastColon)
            }
            targetHexGroups = 6
        } else {
            trailingIpv4 = null
            hexPart = host
            targetHexGroups = 8
        }

        val groups = IntArray(8)
        val hexDoubleColon = hexPart.indexOf("::")
        if (hexDoubleColon >= 0) {
            val leftStr = hexPart.substring(0, hexDoubleColon)
            val rightStr = hexPart.substring(hexDoubleColon + 2)
            val leftParts = if (leftStr.isEmpty()) emptyList() else leftStr.split(':')
            val rightParts = if (rightStr.isEmpty()) emptyList() else rightStr.split(':')
            if (leftParts.size + rightParts.size > targetHexGroups - 1) return null
            for (i in leftParts.indices) {
                groups[i] = parseHexGroup(leftParts[i]) ?: return null
            }
            val rightStart = targetHexGroups - rightParts.size
            for (i in rightParts.indices) {
                groups[rightStart + i] = parseHexGroup(rightParts[i]) ?: return null
            }
        } else {
            val parts = hexPart.split(':')
            if (parts.size != targetHexGroups) return null
            for (i in 0 until targetHexGroups) {
                groups[i] = parseHexGroup(parts[i]) ?: return null
            }
        }

        if (trailingIpv4 != null) {
            groups[6] = (trailingIpv4[0] shl 8) or trailingIpv4[1]
            groups[7] = (trailingIpv4[2] shl 8) or trailingIpv4[3]
        }

        val bytes = IntArray(16)
        for (i in 0 until 8) {
            bytes[i * 2] = (groups[i] ushr 8) and 0xFF
            bytes[i * 2 + 1] = groups[i] and 0xFF
        }
        return bytes
    }

    private fun stripHostDecorators(raw: String): String? {
        if (raw.any { Character.isISOControl(it) }) return null
        var host = raw.trim()
        if (host.isEmpty() || host.any { it.isWhitespace() }) return null
        val trailingScope = if (host.startsWith('[') && host.contains("]%")) {
            host.indexOf("]%")
        } else {
            -1
        }
        if (trailingScope >= 0) {
            val zone = host.substring(trailingScope + 2)
            if (zone.isEmpty() || !isValidZoneId(zone)) return null
            host = host.substring(0, trailingScope + 1)
        }
        if (host.startsWith('[') || host.endsWith(']')) {
            if (!host.startsWith('[') || !host.endsWith(']') || host.length <= 2) return null
            host = host.substring(1, host.length - 1)
        }
        val scopeIdx = host.indexOf('%')
        if (scopeIdx >= 0) {
            val zone = host.substring(scopeIdx + 1)
            if (zone.isEmpty() || !isValidZoneId(zone)) return null
            host = host.substring(0, scopeIdx)
        }
        return host.takeIf { it.isNotEmpty() }
    }

    private fun isValidZoneId(zone: String): Boolean =
        zone.length <= 64 && zone.all { ch ->
            ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_' || ch == '-' || ch == '.'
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
                val cleanHost = stripHostDecorators(rawHost) ?: continue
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
