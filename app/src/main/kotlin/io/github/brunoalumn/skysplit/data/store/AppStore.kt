package io.github.brunoalumn.skysplit.data.store

import android.content.Context
import android.system.Os
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AirQualityForecast
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.OfficialWarningsCache
import io.github.brunoalumn.skysplit.core.model.OutdoorDaylightMode
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.SyncPeer
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.core.sync.SyncApiKeys
import io.github.brunoalumn.skysplit.core.sync.SyncBundle
import io.github.brunoalumn.skysplit.core.sync.SyncCity
import io.github.brunoalumn.skysplit.core.sync.SyncReplayGuard
import io.github.brunoalumn.skysplit.core.sync.SyncSection
import io.github.brunoalumn.skysplit.core.sync.SyncSectionState
import io.github.brunoalumn.skysplit.data.network.SecretRedactor
import io.github.brunoalumn.skysplit.data.sync.SyncBundleBridge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Persisted application state stored in `filesDir/skysplit/settings.json`.
 */
@Serializable
data class PersistedAppState(
    val settings: AppSettings = AppSettings(),
    val savedCities: List<City> = emptyList(),
    val activeCityId: String? = null,
    val currentLocationCity: City? = null,
    val isUsingCurrentLocation: Boolean = true,
    val lastUpdateCheckMillis: Long? = null,
    val syncEnabled: Boolean = true,
    val syncEnabledUserOverride: Boolean = false,
    val syncApiKeys: Boolean = true,
    val syncPeers: List<SyncPeer> = emptyList(),
    val syncSections: Map<String, SyncSectionState> = emptyMap(),
    val lastAlertFingerprint: String? = null,
    val lastAlertMillis: Long = 0L,
) {
    /**
     * Tailscale Sync defaults to ON for fresh installs and upgrades where the user never
     * explicitly turned sync off.
     */
    val effectiveSyncEnabled: Boolean
        get() = if (syncEnabledUserOverride) syncEnabled else true
}

/**
 * Cached multi-model forecast for one city (`filesDir/skysplit/cache/forecast_<cityId>.json`).
 */
@Serializable
data class CachedCityForecast(
    val cityId: String,
    val fetchedAtMillis: Long,
    val forecasts: List<ModelForecast>,
)

/**
 * Private sync credentials stored with 0600 owner-only permissions (`filesDir/skysplit/sync-secrets.json`).
 */
@Serializable
data class SyncSecrets(
    val passphrase: String = "",
    val aemetApiKey: String = "",
    val aemetKeyUpdatedAt: Long = 0L,
    val aemetKeySourcePeer: String? = null,
) {
    override fun toString(): String =
        "SyncSecrets(hasPassphrase=${passphrase.isNotBlank()}, hasAemetApiKey=${aemetApiKey.isNotBlank()}, " +
            "aemetKeyUpdatedAt=$aemetKeyUpdatedAt, aemetKeySourcePeer=$aemetKeySourcePeer)"
}

/**
 * Cached AEMET 5-digit municipality code for a rounded coordinate key (`%.2f,%.2f`), 30-day TTL.
 */
@Serializable
data class CachedAemetMunicipality(
    val municipioId: String,
    val cachedAtMillis: Long,
)

@Serializable
data class AemetMunicipalityCacheFile(
    val byCoord: Map<String, CachedAemetMunicipality> = emptyMap(),
)

/**
 * Minimal cached entry from AEMET's `/api/maestro/municipios` fallback index (30-day TTL).
 */
@Serializable
data class AemetMaestroMunicipality(
    val id: String,
    val latitude: Double,
    val longitude: Double,
)

@Serializable
data class AemetMaestroCacheFile(
    val fetchedAtMillis: Long = 0L,
    val items: List<AemetMaestroMunicipality> = emptyList(),
)

/**
 * Lightweight on-disk cache footprint summary computed without network traffic.
 */
data class DiskCacheStats(
    val forecastFiles: Int = 0,
    val forecastBytes: Long = 0L,
    val accuracyFiles: Int = 0,
    val accuracyBytes: Long = 0L,
)

/**
 * Atomic JSON persistence layer under `filesDir/skysplit/`.
 *
 * Uses temp-file + fsync + rename writes on [ioDispatcher] so abrupt process kills never corrupt JSON.
 */
class AppStore(
    private val baseDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(context: Context) : this(File(context.filesDir, "skysplit"))

    private val locks: StoreLocks = locksFor(baseDir)
    private val settingsMutex: Mutex get() = locks.settingsMutex
    private val secretsMutex: Mutex get() = locks.secretsMutex
    private val aemetCacheMutex: Mutex get() = locks.aemetCacheMutex
    private val accuracyMutex: Mutex get() = locks.accuracyMutex

    private val settingsFile: File get() = File(baseDir, "settings.json")
    private val secretsFile: File get() = File(baseDir, "sync-secrets.json")
    private val cacheDir: File get() = File(baseDir, "cache")
    private val accuracyDir: File get() = File(baseDir, "accuracy")
    private val aemetMunicipalityFile: File get() = File(cacheDir, "aemet_municipalities.json")
    private val aemetMaestroFile: File get() = File(cacheDir, "aemet_maestro_municipios.json")

    // MARK: - Settings

    suspend fun readSettings(): PersistedAppState = withContext(ioDispatcher) {
        settingsMutex.withLock {
            readSettingsLocked()
        }
    }

    suspend fun writeSettings(state: PersistedAppState) = withContext(ioDispatcher) {
        settingsMutex.withLock {
            val safe = sanitizePersistedState(state)
            val encoded = JSON.encodeToString(PersistedAppState.serializer(), safe)
            atomicWriteText(settingsFile, encoded, ownerOnly = false)
        }
    }

    suspend fun updateSettings(transform: (PersistedAppState) -> PersistedAppState): PersistedAppState =
        withContext(ioDispatcher) {
            settingsMutex.withLock {
                val current = readSettingsLocked()
                val updated = sanitizePersistedState(transform(current))
                val encoded = JSON.encodeToString(PersistedAppState.serializer(), updated)
                atomicWriteText(settingsFile, encoded, ownerOnly = false)
                updated
            }
        }

    private fun readSettingsLocked(): PersistedAppState {
        val text = readBoundedTextOrDelete(settingsFile, MAX_SETTINGS_FILE_BYTES) ?: return PersistedAppState()
        val strict = runCatching {
            JSON.decodeFromString(PersistedAppState.serializer(), text)
        }.getOrNull()
        if (strict != null) {
            return sanitizePersistedState(strict)
        }
        val root = runCatching { JSON.parseToJsonElement(text) as? JsonObject }.getOrNull()
        if (root != null) {
            return sanitizePersistedState(decodePersistedStateTolerant(root))
        }
        val salvaged = salvageTruncatedSettings(text)
        if (salvaged != null) {
            return sanitizePersistedState(salvaged)
        }
        deleteQuietly(settingsFile)
        return PersistedAppState()
    }

    // MARK: - Forecast Cache (up to 6h offline readability for instant cold start)

    suspend fun readForecastCache(
        cityId: String,
        maxAgeMillis: Long = MAX_OFFLINE_CACHE_AGE_MILLIS,
        nowMillis: Long = System.currentTimeMillis(),
    ): CachedCityForecast? = withContext(ioDispatcher) {
        val file = forecastCacheFile(cityId)
        val text = readBoundedTextOrDelete(file, MAX_CACHE_FILE_BYTES) ?: return@withContext null
        val cached = runCatching {
            JSON.decodeFromString(CachedCityForecast.serializer(), text)
        }.getOrElse {
            deleteQuietly(file)
            return@withContext null
        }
        val age = safeCacheAge(nowMillis = nowMillis, fetchedAtMillis = cached.fetchedAtMillis)
        val pruneAgeLimit = maxOf(maxAgeMillis, EXTENDED_OFFLINE_CACHE_AGE_MILLIS)
        if (cached.forecasts.isEmpty() || age == null || age > pruneAgeLimit || age < -FUTURE_CACHE_TOLERANCE_MILLIS) {
            deleteQuietly(file)
            return@withContext null
        }
        if (age > maxAgeMillis) return@withContext null
        val sanitizedForecasts = cached.forecasts.map { forecast ->
            val err = forecast.error
            if (err == null) {
                forecast
            } else {
                val safeErr = SecretRedactor.sanitizeErrorMessage(err, fallback = "Forecast unavailable")
                if (safeErr == err) forecast else forecast.copy(error = safeErr)
            }
        }
        if (sanitizedForecasts == cached.forecasts) cached else cached.copy(forecasts = sanitizedForecasts)
    }

    suspend fun writeForecastCache(
        cityId: String,
        forecasts: Collection<ModelForecast>,
        fetchedAtMillis: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        if (cityId.isBlank() || forecasts.isEmpty()) return@withContext
        val sanitized = forecasts.map { forecast ->
            val err = forecast.error
            if (err == null) {
                forecast
            } else {
                forecast.copy(error = SecretRedactor.sanitizeErrorMessage(err, fallback = "Forecast unavailable"))
            }
        }
        val payload = CachedCityForecast(
            cityId = cityId,
            fetchedAtMillis = fetchedAtMillis,
            forecasts = sanitized,
        )
        val encoded = JSON.encodeToString(CachedCityForecast.serializer(), payload)
        atomicWriteText(forecastCacheFile(cityId), encoded, ownerOnly = false)
    }

    suspend fun deleteForecastCache(cityId: String) = withContext(ioDispatcher) {
        forecastCacheFile(cityId).delete()
    }

    // MARK: - Air Quality Cache (1h fresh, up to 6h offline readable)

    suspend fun readAirQualityCache(
        cityId: String,
        maxAgeMillis: Long = MAX_OFFLINE_CACHE_AGE_MILLIS,
        nowMillis: Long = System.currentTimeMillis(),
    ): AirQualityForecast? = withContext(ioDispatcher) {
        val file = airQualityCacheFile(cityId)
        val text = readBoundedTextOrDelete(file, MAX_CACHE_FILE_BYTES) ?: return@withContext null
        val cached = runCatching {
            JSON.decodeFromString(AirQualityForecast.serializer(), text)
        }.getOrElse {
            deleteQuietly(file)
            return@withContext null
        }
        val age = safeCacheAge(nowMillis = nowMillis, fetchedAtMillis = cached.fetchedAtMillis)
        val pruneAgeLimit = maxOf(maxAgeMillis, EXTENDED_OFFLINE_CACHE_AGE_MILLIS)
        if (age == null || age > pruneAgeLimit || age < -FUTURE_CACHE_TOLERANCE_MILLIS) {
            deleteQuietly(file)
            return@withContext null
        }
        if (age > maxAgeMillis) return@withContext null
        cached
    }

    suspend fun writeAirQualityCache(forecast: AirQualityForecast) = withContext(ioDispatcher) {
        val encoded = JSON.encodeToString(AirQualityForecast.serializer(), forecast)
        atomicWriteText(airQualityCacheFile(forecast.cityId), encoded, ownerOnly = false)
    }

    suspend fun deleteAirQualityCache(cityId: String) = withContext(ioDispatcher) {
        airQualityCacheFile(cityId).delete()
    }

    // MARK: - Official Warnings Cache (30 min fresh, up to 6h offline readable)

    suspend fun readOfficialWarningsCache(
        cityId: String,
        maxAgeMillis: Long = MAX_OFFLINE_CACHE_AGE_MILLIS,
        nowMillis: Long = System.currentTimeMillis(),
    ): OfficialWarningsCache? = withContext(ioDispatcher) {
        val file = officialWarningsCacheFile(cityId)
        val text = readBoundedTextOrDelete(file, MAX_CACHE_FILE_BYTES) ?: return@withContext null
        val cached = runCatching {
            JSON.decodeFromString(OfficialWarningsCache.serializer(), text)
        }.getOrElse {
            deleteQuietly(file)
            return@withContext null
        }
        val age = safeCacheAge(nowMillis = nowMillis, fetchedAtMillis = cached.fetchedAtMillis)
        val pruneAgeLimit = maxOf(maxAgeMillis, EXTENDED_OFFLINE_CACHE_AGE_MILLIS)
        if (age == null || age > pruneAgeLimit || age < -FUTURE_CACHE_TOLERANCE_MILLIS) {
            deleteQuietly(file)
            return@withContext null
        }
        if (age > maxAgeMillis) return@withContext null
        cached
    }

    suspend fun writeOfficialWarningsCache(cache: OfficialWarningsCache) = withContext(ioDispatcher) {
        val encoded = JSON.encodeToString(OfficialWarningsCache.serializer(), cache)
        atomicWriteText(officialWarningsCacheFile(cache.cityId), encoded, ownerOnly = false)
    }

    suspend fun deleteOfficialWarningsCache(cityId: String) = withContext(ioDispatcher) {
        officialWarningsCacheFile(cityId).delete()
    }

    // MARK: - Accuracy History

    suspend fun readAccuracyHistory(cityId: String): AccuracyHistoryFile = withContext(ioDispatcher) {
        accuracyMutex.withLock {
            readAccuracyHistoryLocked(cityId)
        }
    }

    suspend fun writeAccuracyHistory(history: AccuracyHistoryFile) = withContext(ioDispatcher) {
        if (history.cityId.isBlank()) return@withContext
        accuracyMutex.withLock {
            val encoded = AccuracyEngine.encodeHistory(history)
            atomicWriteText(accuracyFile(history.cityId), encoded, ownerOnly = false)
        }
    }

    /**
     * Atomically reads, transforms, and persists [cityId]'s accuracy history under [accuracyMutex]
     * so concurrent capture and verification jobs never lose updates.
     */
    suspend fun updateAccuracyHistory(
        cityId: String,
        transform: (AccuracyHistoryFile) -> AccuracyHistoryFile,
    ): AccuracyHistoryFile = withContext(ioDispatcher) {
        if (cityId.isBlank()) return@withContext AccuracyHistoryFile(cityId = cityId)
        accuracyMutex.withLock {
            val current = readAccuracyHistoryLocked(cityId)
            val updated = transform(current)
            if (updated != current) {
                val encoded = AccuracyEngine.encodeHistory(updated)
                atomicWriteText(accuracyFile(cityId), encoded, ownerOnly = false)
            }
            updated
        }
    }

    suspend fun deleteAccuracyHistory(cityId: String) = withContext(ioDispatcher) {
        accuracyMutex.withLock {
            accuracyFile(cityId).delete()
        }
    }

    /**
     * Reads accuracy histories for all unique [cities], returning a map keyed by [City.id].
     */
    suspend fun readAccuracyHistories(cities: List<City>): Map<String, AccuracyHistoryFile> =
        withContext(ioDispatcher) {
            if (cities.isEmpty()) return@withContext emptyMap()
            accuracyMutex.withLock {
                val result = LinkedHashMap<String, AccuracyHistoryFile>(cities.size)
                for (city in cities) {
                    if (city.id.isBlank() || city.id in result) continue
                    result[city.id] = readAccuracyHistoryLocked(city.id)
                }
                result
            }
        }

    private fun readAccuracyHistoryLocked(cityId: String): AccuracyHistoryFile {
        val file = accuracyFile(cityId)
        val text = readBoundedTextOrDelete(file, MAX_ACCURACY_FILE_BYTES)
            ?: return AccuracyHistoryFile(cityId = cityId)
        val (decoded, recovered) = AccuracyEngine.decodeHistoryWithSalvage(text, fallbackCityId = cityId)
        if (!recovered) {
            deleteQuietly(file)
            return AccuracyHistoryFile(cityId = cityId)
        }
        return if (decoded.cityId.isBlank()) decoded.copy(cityId = cityId) else decoded
    }

    suspend fun pruneOldAccuracyFiles(nowMillis: Long = System.currentTimeMillis()): Int = withContext(ioDispatcher) {
        accuracyMutex.withLock {
            val dir = accuracyDir
            if (!dir.isDirectory) return@withLock 0
            val cutoff = nowMillis - ACCURACY_FILE_MAX_AGE_MILLIS
            var deleted = 0
            val files = dir.listFiles() ?: return@withLock 0
            for (file in files) {
                if (!file.isFile || !file.name.endsWith(".json")) continue
                if (file.lastModified() in 1L until cutoff) {
                    if (file.delete()) deleted++
                }
            }
            deleted
        }
    }

    /**
     * Enforces bounded disk storage across `cache/` and `accuracy/`:
     * 1. Removes orphaned `.tmp.*` files left behind by interrupted atomic writes.
     * 2. Removes city forecast, air quality, warnings, and accuracy files for deleted cities
     *    (not in [retainedCityIds]) or older than TTL (24h snapshots, 30d accuracy).
     * 3. Preserves AEMET shared municipality/maestro caches (managed by their own 30-day TTL).
     * 4. Caps retained snapshot count ([maxSnapshotFiles]) and total bytes ([maxTotalCacheBytes])
     *    via LRU eviction, always evicting ephemeral snapshots before 30-day accuracy histories
     *    and preserving [protectedCityId] last.
     */
    suspend fun pruneCacheFiles(
        retainedCityIds: Set<String>,
        nowMillis: Long = System.currentTimeMillis(),
        maxTotalCacheBytes: Long = MAX_TOTAL_CACHE_BYTES,
        maxSnapshotFiles: Int = MAX_RETAINED_SNAPSHOT_FILES,
        protectedCityId: String? = null,
    ): Int = withContext(ioDispatcher) {
        accuracyMutex.withLock {
            var deleted = 0
            val snapshotStaleCutoff = nowMillis - STALE_SNAPSHOT_CACHE_MAX_AGE_MILLIS
            val accuracyStaleCutoff = nowMillis - STALE_CACHE_FILE_MAX_AGE_MILLIS
            val tmpCutoff = nowMillis - ORPHAN_TMP_MAX_AGE_MILLIS

            // 1. Clean orphaned atomic-write temp files across all persistence directories.
            for (dir in listOf(baseDir, cacheDir, accuracyDir)) {
                dir.listFiles()?.forEach { file ->
                    if (file.isFile && file.name.contains(".tmp.") && file.lastModified() in 1L until tmpCutoff) {
                        if (file.delete()) deleted++
                    }
                }
            }

            val retainedForecastNames = HashSet<String>(retainedCityIds.size)
            val retainedAqNames = HashSet<String>(retainedCityIds.size)
            val retainedWarnNames = HashSet<String>(retainedCityIds.size)
            val retainedAccuracyNames = HashSet<String>(retainedCityIds.size)
            for (cityId in retainedCityIds) {
                if (cityId.isBlank()) continue
                val key = safeKey(cityId)
                retainedForecastNames.add("forecast_$key.json")
                retainedAqNames.add("air_quality_$key.json")
                retainedWarnNames.add("warnings_$key.json")
                retainedAccuracyNames.add("accuracy_$key.json")
            }

            val protectedNames = protectedCityId?.takeIf { it.isNotBlank() }?.let { id ->
                val key = safeKey(id)
                setOf(
                    "forecast_$key.json",
                    "air_quality_$key.json",
                    "warnings_$key.json",
                    "accuracy_$key.json",
                )
            }.orEmpty()

            val retainedSnapshots = ArrayList<File>()
            val retainedAccuracy = ArrayList<File>()

            // 2. Prune per-city snapshot cache files (forecast, air quality, official warnings)
            //    for deleted cities or snapshots > 24h old (unusable offline after Doze/reboot).
            cacheDir.listFiles()?.forEach { file ->
                if (!file.isFile || !file.name.endsWith(".json")) return@forEach
                val name = file.name
                val isCityCache = name.startsWith("forecast_") ||
                    name.startsWith("air_quality_") ||
                    name.startsWith("warnings_")
                if (!isCityCache) return@forEach

                val isRetained = name in retainedForecastNames ||
                    name in retainedAqNames ||
                    name in retainedWarnNames
                val isStale = file.lastModified() in 1L until snapshotStaleCutoff
                if (!isRetained || isStale) {
                    if (file.delete()) deleted++
                } else {
                    retainedSnapshots.add(file)
                }
            }

            // 3. Prune per-city accuracy files for deleted cities or >30 days old.
            accuracyDir.listFiles()?.forEach { file ->
                if (!file.isFile || !file.name.endsWith(".json")) return@forEach
                val name = file.name
                if (!name.startsWith("accuracy_")) return@forEach
                val isRetained = name in retainedAccuracyNames
                val isStale = file.lastModified() in 1L until accuracyStaleCutoff
                if (!isRetained || isStale) {
                    if (file.delete()) deleted++
                } else {
                    retainedAccuracy.add(file)
                }
            }

            // 4a. Enforce bounded snapshot file count (evicting non-protected oldest first).
            val safeFileCap = maxSnapshotFiles.coerceAtLeast(1)
            val snapshotEvictionOrder = retainedSnapshots.sortedWith(
                compareBy<File> { it.name in protectedNames }.thenBy { it.lastModified() },
            )
            val survivingSnapshots = ArrayList<File>(snapshotEvictionOrder.size)
            var excessFiles = (snapshotEvictionOrder.size - safeFileCap).coerceAtLeast(0)
            for (file in snapshotEvictionOrder) {
                if (excessFiles > 0 && file.delete()) {
                    deleted++
                    excessFiles--
                } else {
                    survivingSnapshots.add(file)
                }
            }

            // 4b. Enforce global disk byte budget: evict ephemeral snapshots BEFORE 30-day accuracy
            //     histories, preserving protected active city files last within each tier.
            var totalBytes = survivingSnapshots.sumOf { it.length() } + retainedAccuracy.sumOf { it.length() }
            if (totalBytes > maxTotalCacheBytes) {
                val accuracyEvictionOrder = retainedAccuracy.sortedWith(
                    compareBy<File> { it.name in protectedNames }.thenBy { it.lastModified() },
                )
                for (file in survivingSnapshots) {
                    if (totalBytes <= maxTotalCacheBytes) break
                    val len = file.length()
                    if (file.delete()) {
                        totalBytes -= len
                        deleted++
                    }
                }
                if (totalBytes > maxTotalCacheBytes) {
                    for (file in accuracyEvictionOrder) {
                        if (totalBytes <= maxTotalCacheBytes) break
                        val len = file.length()
                        if (file.delete()) {
                            totalBytes -= len
                            deleted++
                        }
                    }
                }
            }

            deleted
        }
    }

    // MARK: - Sync Secrets (0600 owner-only permissions)

    suspend fun readSyncSecrets(): SyncSecrets = withContext(ioDispatcher) {
        secretsMutex.withLock {
            readSyncSecretsLocked()
        }
    }

    suspend fun writeSyncSecrets(secrets: SyncSecrets) = withContext(ioDispatcher) {
        secretsMutex.withLock {
            val safe = sanitizeSyncSecrets(secrets)
            val encoded = JSON.encodeToString(SyncSecrets.serializer(), safe)
            atomicWriteText(secretsFile, encoded, ownerOnly = true)
        }
    }

    suspend fun updateSyncSecrets(transform: (SyncSecrets) -> SyncSecrets): SyncSecrets =
        withContext(ioDispatcher) {
            secretsMutex.withLock {
                val current = readSyncSecretsLocked()
                val updated = sanitizeSyncSecrets(transform(current))
                val encoded = JSON.encodeToString(SyncSecrets.serializer(), updated)
                atomicWriteText(secretsFile, encoded, ownerOnly = true)
                updated
            }
        }

    private fun readSyncSecretsLocked(): SyncSecrets {
        val text = readBoundedTextOrDelete(secretsFile, MAX_SECRETS_FILE_BYTES) ?: return SyncSecrets()
        val strict = runCatching {
            JSON.decodeFromString(SyncSecrets.serializer(), text)
        }.getOrNull()
        if (strict != null) {
            return sanitizeSyncSecrets(strict)
        }
        val root = runCatching { JSON.parseToJsonElement(text) as? JsonObject }.getOrNull()
        if (root != null) {
            return sanitizeSyncSecrets(
                SyncSecrets(
                    passphrase = root.stringOrNull("passphrase").orEmpty(),
                    aemetApiKey = root.stringOrNull("aemetApiKey").orEmpty(),
                    aemetKeyUpdatedAt = root.longOrNull("aemetKeyUpdatedAt") ?: 0L,
                    aemetKeySourcePeer = root.stringOrNull("aemetKeySourcePeer"),
                ),
            )
        }
        val salvaged = salvageTruncatedSecrets(text)
        if (salvaged != null) {
            return sanitizeSyncSecrets(salvaged)
        }
        deleteQuietly(secretsFile)
        return SyncSecrets()
    }

    // MARK: - AEMET Municipality Cache (30-day TTL)

    suspend fun readAemetMunicipalityId(
        coordKey: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): String? = withContext(ioDispatcher) {
        aemetCacheMutex.withLock {
            val file = readJsonOrRecover(aemetMunicipalityFile, AemetMunicipalityCacheFile.serializer()) {
                AemetMunicipalityCacheFile()
            }
            val entry = file.byCoord[coordKey] ?: return@withLock null
            val age = safeCacheAge(nowMillis = nowMillis, fetchedAtMillis = entry.cachedAtMillis)
            if (age != null && age in -FUTURE_CACHE_TOLERANCE_MILLIS..AEMET_MUNICIPALITY_TTL_MILLIS &&
                isValidAemetMunicipalityId(entry.municipioId)
            ) {
                entry.municipioId
            } else {
                null
            }
        }
    }

    suspend fun writeAemetMunicipalityId(
        coordKey: String,
        municipioId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        val cleanCoord = coordKey.trim()
        if (cleanCoord.isEmpty() || cleanCoord.length > 64 || !isValidAemetMunicipalityId(municipioId)) return@withContext
        aemetCacheMutex.withLock {
            val current = readJsonOrRecover(aemetMunicipalityFile, AemetMunicipalityCacheFile.serializer()) {
                AemetMunicipalityCacheFile()
            }
            val pruned = LinkedHashMap<String, CachedAemetMunicipality>()
            for ((k, entry) in current.byCoord) {
                if (k.isBlank() || k.length > 64) continue
                val age = safeCacheAge(nowMillis = nowMillis, fetchedAtMillis = entry.cachedAtMillis) ?: continue
                if (age in -FUTURE_CACHE_TOLERANCE_MILLIS..AEMET_MUNICIPALITY_TTL_MILLIS &&
                    isValidAemetMunicipalityId(entry.municipioId)
                ) {
                    pruned[k] = entry
                }
            }
            pruned[cleanCoord] = CachedAemetMunicipality(municipioId, nowMillis)
            val bounded = if (pruned.size <= MAX_AEMET_MUNICIPALITY_ENTRIES) {
                pruned
            } else {
                pruned.entries
                    .sortedByDescending { it.value.cachedAtMillis }
                    .take(MAX_AEMET_MUNICIPALITY_ENTRIES)
                    .associate { it.key to it.value }
            }
            val next = AemetMunicipalityCacheFile(byCoord = bounded)
            val encoded = JSON.encodeToString(AemetMunicipalityCacheFile.serializer(), next)
            atomicWriteText(aemetMunicipalityFile, encoded, ownerOnly = false)
        }
    }

    suspend fun readAemetMaestroCache(
        nowMillis: Long = System.currentTimeMillis(),
    ): List<AemetMaestroMunicipality>? = withContext(ioDispatcher) {
        aemetCacheMutex.withLock {
            val cached = readJsonOrRecover(aemetMaestroFile, AemetMaestroCacheFile.serializer()) {
                AemetMaestroCacheFile()
            }
            val age = safeCacheAge(nowMillis = nowMillis, fetchedAtMillis = cached.fetchedAtMillis)
            if (age == null || age !in -FUTURE_CACHE_TOLERANCE_MILLIS..AEMET_MUNICIPALITY_TTL_MILLIS) return@withLock null
            val valid = cached.items
                .asSequence()
                .filter { item ->
                    isValidAemetMunicipalityId(item.id) &&
                        item.latitude.isFinite() && item.latitude in -90.0..90.0 &&
                        item.longitude.isFinite() && item.longitude in -180.0..180.0
                }
                .take(MAX_AEMET_MAESTRO_ITEMS)
                .toList()
            valid.takeIf { it.isNotEmpty() }
        }
    }

    suspend fun writeAemetMaestroCache(
        items: List<AemetMaestroMunicipality>,
        nowMillis: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        val valid = items
            .asSequence()
            .filter { item ->
                isValidAemetMunicipalityId(item.id) &&
                    item.latitude.isFinite() && item.latitude in -90.0..90.0 &&
                    item.longitude.isFinite() && item.longitude in -180.0..180.0
            }
            .take(MAX_AEMET_MAESTRO_ITEMS)
            .toList()
        if (valid.isEmpty()) return@withContext
        aemetCacheMutex.withLock {
            val payload = AemetMaestroCacheFile(fetchedAtMillis = nowMillis, items = valid)
            val encoded = JSON.encodeToString(AemetMaestroCacheFile.serializer(), payload)
            atomicWriteText(aemetMaestroFile, encoded, ownerOnly = false)
        }
    }

    // MARK: - Diagnostics

    suspend fun readDiskCacheStats(): DiskCacheStats = withContext(ioDispatcher) {
        var forecastFiles = 0
        var forecastBytes = 0L
        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".json")) {
                if (file.name.startsWith("forecast_")) {
                    forecastFiles++
                }
                forecastBytes += file.length()
            }
        }
        var accuracyFiles = 0
        var accuracyBytes = 0L
        accuracyDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".json")) {
                accuracyFiles++
                accuracyBytes += file.length()
            }
        }
        DiskCacheStats(
            forecastFiles = forecastFiles,
            forecastBytes = forecastBytes,
            accuracyFiles = accuracyFiles,
            accuracyBytes = accuracyBytes,
        )
    }

    // MARK: - Helpers

    internal fun forecastCacheFile(cityId: String): File = File(cacheDir, "forecast_${safeKey(cityId)}.json")

    internal fun airQualityCacheFile(cityId: String): File = File(cacheDir, "air_quality_${safeKey(cityId)}.json")

    internal fun officialWarningsCacheFile(cityId: String): File = File(cacheDir, "warnings_${safeKey(cityId)}.json")

    internal fun accuracyFile(cityId: String): File = File(accuracyDir, "accuracy_${safeKey(cityId)}.json")

    internal fun settingsFileRef(): File = settingsFile

    internal fun secretsFileRef(): File = secretsFile

    internal fun aemetMunicipalityFileRef(): File = aemetMunicipalityFile

    internal fun aemetMaestroFileRef(): File = aemetMaestroFile

    private fun readBoundedTextOrDelete(file: File, maxBytes: Long): String? {
        if (!file.isFile) return null
        val len = file.length()
        if (len > maxBytes) {
            deleteQuietly(file)
            return null
        }
        return runCatching { file.readText(Charsets.UTF_8).removePrefix("\uFEFF") }.getOrNull()
    }

    private fun deleteQuietly(file: File) {
        try {
            file.delete()
        } catch (_: Exception) {
        }
    }

    private fun safeCacheAge(nowMillis: Long, fetchedAtMillis: Long): Long? {
        if (fetchedAtMillis <= 0L) return null
        // Guard signed Long subtraction overflow.
        if (nowMillis >= 0L && fetchedAtMillis > Long.MAX_VALUE - FUTURE_CACHE_TOLERANCE_MILLIS && fetchedAtMillis > nowMillis) {
            return null
        }
        val diff = nowMillis - fetchedAtMillis
        // Detect wrap-around when subtracting across opposite signs.
        if (nowMillis < 0L && fetchedAtMillis > 0L && diff > 0L) return null
        return diff
    }

    private fun <T> readJsonOrRecover(
        file: File,
        serializer: kotlinx.serialization.KSerializer<T>,
        maxBytes: Long = MAX_CACHE_FILE_BYTES,
        defaultValue: () -> T,
    ): T {
        val text = readBoundedTextOrDelete(file, maxBytes) ?: return defaultValue()
        return runCatching {
            JSON.decodeFromString(serializer, text)
        }.getOrElse {
            deleteQuietly(file)
            defaultValue()
        }
    }

    private fun decodePersistedStateTolerant(root: JsonObject): PersistedAppState {
        val defaults = PersistedAppState()
        val settings = root["settings"]?.let { elem ->
            runCatching { JSON.decodeFromJsonElement(AppSettings.serializer(), elem) }.getOrNull()
                ?: (elem as? JsonObject)?.let(::decodeAppSettingsTolerant)
        } ?: defaults.settings

        val savedCities = (root["savedCities"] as? JsonArray)?.mapNotNull { elem ->
            runCatching { JSON.decodeFromJsonElement(City.serializer(), elem) }.getOrNull()
                ?: (elem as? JsonObject)?.let(::decodeCityTolerant)
        } ?: defaults.savedCities

        val currentLocationCity = root["currentLocationCity"]?.takeIf { it !is JsonNull }?.let { elem ->
            runCatching { JSON.decodeFromJsonElement(City.serializer(), elem) }.getOrNull()
                ?: (elem as? JsonObject)?.let(::decodeCityTolerant)
        }

        val syncPeers = (root["syncPeers"] as? JsonArray)?.mapNotNull { elem ->
            runCatching { JSON.decodeFromJsonElement(SyncPeer.serializer(), elem) }.getOrNull()
                ?: (elem as? JsonObject)?.let(::decodeSyncPeerTolerant)
        } ?: defaults.syncPeers

        val syncSections = (root["syncSections"] as? JsonObject)?.let { secObj ->
            val recovered = LinkedHashMap<String, SyncSectionState>()
            for ((k, v) in secObj) {
                val state = runCatching { JSON.decodeFromJsonElement(SyncSectionState.serializer(), v) }.getOrNull()
                    ?: (v as? JsonObject)?.let { sObj ->
                        val fp = sObj.stringOrNull("fingerprint") ?: return@let null
                        val ts = sObj.longOrNull("updatedAt") ?: return@let null
                        SyncSectionState(fp, ts)
                    }
                if (state != null) recovered[k] = state
            }
            recovered
        } ?: defaults.syncSections

        return PersistedAppState(
            settings = settings,
            savedCities = savedCities,
            activeCityId = root.stringOrNull("activeCityId"),
            currentLocationCity = currentLocationCity,
            isUsingCurrentLocation = root.booleanOrNull("isUsingCurrentLocation") ?: defaults.isUsingCurrentLocation,
            lastUpdateCheckMillis = root.longOrNull("lastUpdateCheckMillis"),
            syncEnabled = root.booleanOrNull("syncEnabled") ?: defaults.syncEnabled,
            syncEnabledUserOverride = root.booleanOrNull("syncEnabledUserOverride") ?: defaults.syncEnabledUserOverride,
            syncApiKeys = root.booleanOrNull("syncApiKeys") ?: defaults.syncApiKeys,
            syncPeers = syncPeers,
            syncSections = syncSections,
            lastAlertFingerprint = root.stringOrNull("lastAlertFingerprint"),
            lastAlertMillis = root.longOrNull("lastAlertMillis") ?: defaults.lastAlertMillis,
        )
    }

    private fun decodeAppSettingsTolerant(obj: JsonObject): AppSettings {
        val d = AppSettings()
        val enabledModels = (obj["enabledModels"] as? JsonArray)?.mapNotNullTo(LinkedHashSet()) { elem ->
            val raw = (elem as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNullTo null
            WeatherModel.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                ?: WeatherModel.fromWireId(raw)
        }?.takeIf { it.isNotEmpty() } ?: d.enabledModels

        val customThresholds = obj["customOutdoorThresholds"]?.let { elem ->
            runCatching { JSON.decodeFromJsonElement(CustomOutdoorThresholds.serializer(), elem) }.getOrNull()
                ?: (elem as? JsonObject)?.let { cObj ->
                    CustomOutdoorThresholds(
                        maxWindKmh = cObj.finiteDoubleOrNull("maxWindKmh") ?: CustomOutdoorThresholds.DEFAULT_MAX_WIND_KMH,
                        maxCloudPct = cObj.finiteDoubleOrNull("maxCloudPct") ?: CustomOutdoorThresholds.DEFAULT_MAX_CLOUD_PCT,
                        minTempC = cObj.finiteDoubleOrNull("minTempC") ?: CustomOutdoorThresholds.DEFAULT_MIN_TEMP_C,
                        maxTempC = cObj.finiteDoubleOrNull("maxTempC") ?: CustomOutdoorThresholds.DEFAULT_MAX_TEMP_C,
                        daylightMode = cObj.stringOrNull("daylightMode")?.let { raw ->
                            OutdoorDaylightMode.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                                ?: OutdoorDaylightMode.fromWireCode(raw)
                        } ?: OutdoorDaylightMode.DAYLIGHT,
                    )
                }
        } ?: d.customOutdoorThresholds

        return AppSettings(
            enabledModels = enabledModels,
            tempUnit = obj.enumOrDefault("tempUnit", TempUnit.entries, d.tempUnit),
            windUnit = obj.enumOrDefault("windUnit", WindUnit.entries, d.windUnit),
            precipUnit = obj.enumOrDefault("precipUnit", PrecipUnit.entries, d.precipUnit),
            pressureUnit = obj.enumOrDefault("pressureUnit", PressureUnit.entries, d.pressureUnit),
            clockFormat = obj.enumOrDefault("clockFormat", ClockFormat.entries, d.clockFormat),
            themeMode = obj.enumOrDefault("themeMode", ThemeMode.entries, d.themeMode),
            outdoorPreset = obj.stringOrNull("outdoorPreset")?.let { raw ->
                OutdoorPreset.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                    ?: OutdoorPreset.fromWireId(raw)
            } ?: d.outdoorPreset,
            customOutdoorThresholds = customThresholds,
            radarWindOverlay = obj.booleanOrNull("radarWindOverlay") ?: d.radarWindOverlay,
            radarRangeRings = obj.booleanOrNull("radarRangeRings") ?: d.radarRangeRings,
            radarCityPins = obj.booleanOrNull("radarCityPins") ?: d.radarCityPins,
            radarPlaybackSpeed = obj.intOrNull("radarPlaybackSpeed") ?: d.radarPlaybackSpeed,
            divergenceAlertsEnabled = obj.booleanOrNull("divergenceAlertsEnabled") ?: d.divergenceAlertsEnabled,
            divergenceStrictMode = obj.booleanOrNull("divergenceStrictMode") ?: d.divergenceStrictMode,
            rainStartingAlertsEnabled = obj.booleanOrNull("rainStartingAlertsEnabled") ?: d.rainStartingAlertsEnabled,
            severeWeatherAlertsEnabled = obj.booleanOrNull("severeWeatherAlertsEnabled") ?: d.severeWeatherAlertsEnabled,
            alertRainThresholdMm = obj.finiteDoubleOrNull("alertRainThresholdMm") ?: d.alertRainThresholdMm,
            alertTempSpreadC = obj.finiteDoubleOrNull("alertTempSpreadC") ?: d.alertTempSpreadC,
            quietHoursEnabled = obj.booleanOrNull("quietHoursEnabled") ?: d.quietHoursEnabled,
            quietHoursStartHour = obj.intOrNull("quietHoursStartHour") ?: d.quietHoursStartHour,
            quietHoursEndHour = obj.intOrNull("quietHoursEndHour") ?: d.quietHoursEndHour,
            weightConsensusByAccuracy = obj.booleanOrNull("weightConsensusByAccuracy") ?: d.weightConsensusByAccuracy,
            showAirQuality = obj.booleanOrNull("showAirQuality") ?: d.showAirQuality,
            aqiScale = obj.stringOrNull("aqiScale")?.let { raw ->
                AqiScale.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                    ?: AqiScale.fromWireCode(raw)
            } ?: d.aqiScale,
            autoCheckUpdates = obj.booleanOrNull("autoCheckUpdates") ?: d.autoCheckUpdates,
            syncEnabled = obj.booleanOrNull("syncEnabled") ?: d.syncEnabled,
            syncApiKeys = obj.booleanOrNull("syncApiKeys") ?: d.syncApiKeys,
            homeAssistantApiEnabled = obj.booleanOrNull("homeAssistantApiEnabled") ?: d.homeAssistantApiEnabled,
        )
    }

    private fun decodeCityTolerant(obj: JsonObject): City? {
        val name = obj.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lat = obj.finiteDoubleOrNull("latitude")?.takeIf { it in -90.0..90.0 } ?: return null
        val lon = obj.finiteDoubleOrNull("longitude")?.takeIf { it in -180.0..180.0 } ?: return null
        val id = obj.stringOrNull("id")?.trim()?.takeIf { it.isNotEmpty() }
            ?: String.format(Locale.US, "recovered:%.4f,%.4f", lat, lon)
        return City(
            id = id,
            name = name,
            region = obj.stringOrNull("region").orEmpty(),
            country = obj.stringOrNull("country").orEmpty(),
            countryCode = obj.stringOrNull("countryCode").orEmpty(),
            latitude = lat,
            longitude = lon,
            timeZoneId = obj.stringOrNull("timeZoneId").orEmpty().ifBlank { "UTC" },
            isCurrentLocation = obj.booleanOrNull("isCurrentLocation") ?: false,
        )
    }

    private fun decodeSyncPeerTolerant(obj: JsonObject): SyncPeer? {
        val host = obj.stringOrNull("host") ?: return null
        return SyncPeer(
            host = host,
            deviceName = obj.stringOrNull("deviceName").orEmpty(),
            lastSyncMillis = obj.longOrNull("lastSyncMillis"),
            lastError = obj.stringOrNull("lastError"),
            latencyMillis = obj.longOrNull("latencyMillis"),
        )
    }

    private fun salvageTruncatedSettings(raw: String): PersistedAppState? {
        val trimmed = raw.trimStart()
        if (!trimmed.startsWith('{')) return null
        val defaults = PersistedAppState()
        var recoveredAny = false

        val settingsObj = extractBalancedJsonObject(trimmed, "settings")
            ?.let { runCatching { JSON.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        val settings = if (settingsObj != null) {
            recoveredAny = true
            runCatching { JSON.decodeFromJsonElement(AppSettings.serializer(), settingsObj) }.getOrNull()
                ?: decodeAppSettingsTolerant(settingsObj)
        } else {
            defaults.settings
        }

        val savedCities = extractCompleteArrayObjects(trimmed, "savedCities").mapNotNull { objStr ->
            val obj = runCatching { JSON.parseToJsonElement(objStr) as? JsonObject }.getOrNull() ?: return@mapNotNull null
            runCatching { JSON.decodeFromJsonElement(City.serializer(), obj) }.getOrNull()
                ?: decodeCityTolerant(obj)
        }
        if (savedCities.isNotEmpty()) recoveredAny = true

        val currentLocObj = extractBalancedJsonObject(trimmed, "currentLocationCity")
            ?.let { runCatching { JSON.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        val currentLocationCity = currentLocObj?.let {
            runCatching { JSON.decodeFromJsonElement(City.serializer(), it) }.getOrNull()
                ?: decodeCityTolerant(it)
        }
        if (currentLocationCity != null) recoveredAny = true

        val syncPeers = extractCompleteArrayObjects(trimmed, "syncPeers").mapNotNull { objStr ->
            val obj = runCatching { JSON.parseToJsonElement(objStr) as? JsonObject }.getOrNull() ?: return@mapNotNull null
            runCatching { JSON.decodeFromJsonElement(SyncPeer.serializer(), obj) }.getOrNull()
                ?: decodeSyncPeerTolerant(obj)
        }
        if (syncPeers.isNotEmpty()) recoveredAny = true

        val syncSectionsObj = extractBalancedJsonObject(trimmed, "syncSections")
            ?.let { runCatching { JSON.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        val syncSections = if (syncSectionsObj != null) {
            val recovered = LinkedHashMap<String, SyncSectionState>()
            for ((k, v) in syncSectionsObj) {
                val state = runCatching { JSON.decodeFromJsonElement(SyncSectionState.serializer(), v) }.getOrNull()
                    ?: (v as? JsonObject)?.let { sObj ->
                        val fp = sObj.stringOrNull("fingerprint") ?: return@let null
                        val ts = sObj.longOrNull("updatedAt") ?: return@let null
                        SyncSectionState(fp, ts)
                    }
                if (state != null) recovered[k] = state
            }
            if (recovered.isNotEmpty()) recoveredAny = true
            recovered
        } else {
            defaults.syncSections
        }

        val activeCityId = extractJsonStringValue(trimmed, "activeCityId")
        if (activeCityId != null) recoveredAny = true

        if (!recoveredAny) return null
        return PersistedAppState(
            settings = settings,
            savedCities = savedCities,
            activeCityId = activeCityId,
            currentLocationCity = currentLocationCity,
            isUsingCurrentLocation = extractJsonBooleanValue(trimmed, "isUsingCurrentLocation") ?: defaults.isUsingCurrentLocation,
            lastUpdateCheckMillis = extractJsonLongValue(trimmed, "lastUpdateCheckMillis"),
            syncEnabled = extractJsonBooleanValue(trimmed, "syncEnabled") ?: defaults.syncEnabled,
            syncEnabledUserOverride = extractJsonBooleanValue(trimmed, "syncEnabledUserOverride") ?: defaults.syncEnabledUserOverride,
            syncApiKeys = extractJsonBooleanValue(trimmed, "syncApiKeys") ?: defaults.syncApiKeys,
            syncPeers = syncPeers,
            syncSections = syncSections,
            lastAlertFingerprint = extractJsonStringValue(trimmed, "lastAlertFingerprint"),
            lastAlertMillis = extractJsonLongValue(trimmed, "lastAlertMillis") ?: defaults.lastAlertMillis,
        )
    }

    private fun salvageTruncatedSecrets(raw: String): SyncSecrets? {
        val trimmed = raw.trimStart()
        if (!trimmed.startsWith('{')) return null
        val passphrase = extractJsonStringValue(trimmed, "passphrase").orEmpty()
        val aemetApiKey = extractJsonStringValue(trimmed, "aemetApiKey").orEmpty()
        val updatedAt = extractJsonLongValue(trimmed, "aemetKeyUpdatedAt") ?: 0L
        val sourcePeer = extractJsonStringValue(trimmed, "aemetKeySourcePeer")
        if (passphrase.isBlank() && aemetApiKey.isBlank()) return null
        return SyncSecrets(
            passphrase = passphrase,
            aemetApiKey = aemetApiKey,
            aemetKeyUpdatedAt = updatedAt,
            aemetKeySourcePeer = sourcePeer,
        )
    }

    private fun findTopLevelFieldValueStart(raw: String, fieldName: String): Int {
        var i = 0
        while (i < raw.length && raw[i].isWhitespace()) i++
        if (i >= raw.length || raw[i] != '{') return -1
        i++
        var depth = 1
        var inString = false
        var escaped = false
        while (i < raw.length && depth >= 1) {
            val ch = raw[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                i++
                continue
            }
            when (ch) {
                '"' -> {
                    if (depth == 1) {
                        val keyStart = i
                        var j = i + 1
                        var keyEsc = false
                        while (j < raw.length) {
                            val c = raw[j]
                            if (keyEsc) {
                                keyEsc = false
                            } else if (c == '\\') {
                                keyEsc = true
                            } else if (c == '"') {
                                break
                            }
                            j++
                        }
                        if (j >= raw.length) return -1
                        val key = raw.substring(keyStart + 1, j)
                        var k = j + 1
                        while (k < raw.length && raw[k].isWhitespace()) k++
                        if (k < raw.length && raw[k] == ':') {
                            k++
                            while (k < raw.length && raw[k].isWhitespace()) k++
                            if (key == fieldName) {
                                return if (k < raw.length) k else -1
                            }
                        }
                        i = j + 1
                        continue
                    } else {
                        inString = true
                    }
                }
                '{', '[' -> depth++
                '}', ']' -> depth--
            }
            i++
        }
        return -1
    }

    private fun extractBalancedJsonObject(raw: String, fieldName: String): String? {
        val start = findTopLevelFieldValueStart(raw, fieldName)
        if (start < 0 || start >= raw.length || raw[start] != '{') return null
        var i = start
        var depth = 0
        var inString = false
        var escaped = false
        while (i < raw.length) {
            val ch = raw[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return raw.substring(start, i + 1)
                    }
                }
            }
            i++
        }
        return null
    }

    private fun extractCompleteArrayObjects(raw: String, fieldName: String): List<String> {
        val start = findTopLevelFieldValueStart(raw, fieldName)
        if (start < 0 || start >= raw.length || raw[start] != '[') return emptyList()
        var i = start + 1
        val out = ArrayList<String>()
        var inString = false
        var escaped = false
        var objDepth = 0
        var objStart = -1
        while (i < raw.length) {
            val ch = raw[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> {
                        if (objDepth == 0) objStart = i
                        objDepth++
                    }
                    '}' -> {
                        if (objDepth > 0) {
                            objDepth--
                            if (objDepth == 0 && objStart >= 0) {
                                out.add(raw.substring(objStart, i + 1))
                                objStart = -1
                            }
                        }
                    }
                    ']' -> if (objDepth == 0) break
                }
            }
            i++
        }
        return out
    }

    private fun extractJsonStringValue(raw: String, fieldName: String): String? {
        val start = findTopLevelFieldValueStart(raw, fieldName)
        if (start < 0 || start >= raw.length || raw[start] != '"') return null
        var i = start + 1
        var escaped = false
        while (i < raw.length) {
            val ch = raw[i]
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                val literal = raw.substring(start, i + 1)
                return runCatching { (JSON.parseToJsonElement(literal) as? JsonPrimitive)?.takeIf { it.isString }?.content }.getOrNull()
            }
            i++
        }
        return null
    }

    private fun extractJsonBooleanValue(raw: String, fieldName: String): Boolean? {
        val start = findTopLevelFieldValueStart(raw, fieldName)
        if (start < 0 || start >= raw.length) return null
        return when {
            raw.startsWith("true", start) && isJsonTokenEnd(raw, start + 4) -> true
            raw.startsWith("false", start) && isJsonTokenEnd(raw, start + 5) -> false
            else -> null
        }
    }

    private fun extractJsonLongValue(raw: String, fieldName: String): Long? {
        val start = findTopLevelFieldValueStart(raw, fieldName)
        if (start < 0 || start >= raw.length) return null
        var end = start
        if (raw[end] == '-') end++
        val digitsStart = end
        while (end < raw.length && raw[end] in '0'..'9') end++
        if (end == digitsStart || !isJsonTokenEnd(raw, end)) return null
        return raw.substring(start, end).toLongOrNull()
    }

    private fun isJsonTokenEnd(raw: String, index: Int): Boolean {
        if (index >= raw.length) return false // truncated mid-token; do not trust partial number/bool
        val ch = raw[index]
        return ch == ',' || ch == '}' || ch == ']' || ch.isWhitespace()
    }

    private fun sanitizePersistedState(state: PersistedAppState): PersistedAppState {
        val s = state.settings
        val safeSettings = s.copy(
            enabledModels = s.enabledModels.ifEmpty { WeatherModel.defaultEnabled },
            customOutdoorThresholds = s.customOutdoorThresholds.normalized(),
            radarPlaybackSpeed = if (s.radarPlaybackSpeed >= 2) 2 else 1,
            alertRainThresholdMm = s.alertRainThresholdMm.takeIf { it.isFinite() }?.coerceIn(0.5, 25.0) ?: 3.0,
            alertTempSpreadC = s.alertTempSpreadC.takeIf { it.isFinite() }?.coerceIn(1.5, 15.0) ?: 5.0,
            quietHoursStartHour = ((s.quietHoursStartHour % 24) + 24) % 24,
            quietHoursEndHour = ((s.quietHoursEndHour % 24) + 24) % 24,
        )

        val safeCities = ArrayList<City>(minOf(state.savedCities.size, SyncBundle.MAX_SYNC_CITIES))
        for (city in state.savedCities) {
            val clean = sanitizeCity(city) ?: continue
            if (safeCities.none { Formatters.isSameCity(it, clean) }) {
                safeCities.add(clean)
                if (safeCities.size >= SyncBundle.MAX_SYNC_CITIES) break
            }
        }

        val safeCurrentLoc = state.currentLocationCity?.let(::sanitizeCity)

        val safePeers = ArrayList<SyncPeer>(minOf(state.syncPeers.size, SyncBundle.MAX_SYNC_PEERS))
        for (peer in state.syncPeers) {
            val normalizedHost = SyncBundleBridge.normalizePeerHost(peer.host)
            if (normalizedHost.isEmpty()) continue
            if (safePeers.none { it.host.equals(normalizedHost, ignoreCase = true) }) {
                safePeers.add(
                    peer.copy(
                        host = normalizedHost,
                        deviceName = peer.deviceName.trim().take(64),
                        lastSyncMillis = peer.lastSyncMillis?.takeIf { it >= 0L },
                        lastError = peer.lastError?.trim()?.take(200)?.takeIf { it.isNotEmpty() },
                        latencyMillis = peer.latencyMillis?.takeIf { it >= 0L },
                    ),
                )
                if (safePeers.size >= SyncBundle.MAX_SYNC_PEERS) break
            }
        }

        val safeSections = LinkedHashMap<String, SyncSectionState>(SyncSection.entries.size)
        for ((k, v) in state.syncSections) {
            val section = SyncSection.fromId(k.trim()) ?: continue
            safeSections[section.id] = v.copy(
                fingerprint = v.fingerprint.take(MAX_SYNC_FINGERPRINT_LENGTH),
                updatedAt = v.updatedAt.coerceAtLeast(0L),
            )
        }

        return state.copy(
            settings = safeSettings,
            savedCities = safeCities,
            activeCityId = state.activeCityId?.trim()?.take(128)?.takeIf { it.isNotEmpty() },
            currentLocationCity = safeCurrentLoc,
            lastUpdateCheckMillis = state.lastUpdateCheckMillis?.takeIf { it >= 0L },
            syncPeers = safePeers,
            syncSections = safeSections,
            lastAlertFingerprint = state.lastAlertFingerprint
                ?.filterNot(Character::isISOControl)
                ?.trim()
                ?.take(MAX_ALERT_FINGERPRINT_LENGTH)
                ?.takeIf { it.isNotEmpty() },
            lastAlertMillis = state.lastAlertMillis.coerceAtLeast(0L),
        )
    }

    private fun sanitizeCity(city: City): City? {
        val cleanName = city.name.trim()
        if (cleanName.isEmpty()) return null
        if (!city.latitude.isFinite() || city.latitude !in -90.0..90.0) return null
        if (!city.longitude.isFinite() || city.longitude !in -180.0..180.0) return null
        val validTz = SyncCity.validateTimeZoneId(city.timeZoneId).ifBlank { "UTC" }
        return if (cleanName == city.name && validTz == city.timeZoneId) {
            city
        } else {
            city.copy(name = cleanName, timeZoneId = validTz)
        }
    }

    private fun sanitizeSyncSecrets(secrets: SyncSecrets): SyncSecrets = secrets.copy(
        passphrase = secrets.passphrase.trim(),
        aemetApiKey = SyncApiKeys.sanitize(secrets.aemetApiKey).orEmpty(),
        aemetKeyUpdatedAt = secrets.aemetKeyUpdatedAt.coerceAtLeast(0L),
        aemetKeySourcePeer = secrets.aemetKeySourcePeer?.trim()?.take(64)?.takeIf { it.isNotEmpty() },
    )

    private fun <E : Enum<E>> JsonObject.enumOrDefault(
        key: String,
        entries: List<E>,
        defaultValue: E,
    ): E {
        val raw = stringOrNull(key) ?: return defaultValue
        return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: defaultValue
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.intOrNull(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.finiteDoubleOrNull(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

    private fun atomicWriteText(target: File, text: String, ownerOnly: Boolean) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val temp = File(parent, "${target.name}.tmp.${tempFileCounter.incrementAndGet()}")
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(text.toByteArray(Charsets.UTF_8))
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {
                }
            }
            if (ownerOnly) {
                applyOwnerOnlyPermissions(temp)
            }
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) {
                    temp.delete()
                    throw IOException("Failed to atomically replace ${target.name}")
                }
            }
            if (ownerOnly) {
                applyOwnerOnlyPermissions(target)
            }
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    private fun applyOwnerOnlyPermissions(file: File) {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
        try {
            Os.chmod(file.absolutePath, 0b110_000_000) // 0600
        } catch (_: Throwable) {
        }
    }

    private fun safeKey(raw: String): String {
        val trimmed = raw.trim()
        val clean = buildString(trimmed.length) {
            for (ch in trimmed) {
                if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_' || ch == '-') {
                    append(ch)
                } else {
                    append('_')
                }
            }
        }.take(48)
        val digest = MessageDigest.getInstance("SHA-256").digest(trimmed.toByteArray(Charsets.UTF_8))
        val suffix = buildString(12) {
            for (i in 0 until 6) {
                append(String.format(Locale.US, "%02x", digest[i].toInt() and 0xFF))
            }
        }
        return if (clean.isEmpty()) suffix else "${clean}_$suffix"
    }

    private class StoreLocks {
        val settingsMutex = Mutex()
        val secretsMutex = Mutex()
        val aemetCacheMutex = Mutex()
        val accuracyMutex = Mutex()
    }

    companion object {
        private val locksByDir = ConcurrentHashMap<String, StoreLocks>()

        private fun locksFor(dir: File): StoreLocks {
            val key = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
            return locksByDir.computeIfAbsent(key) { StoreLocks() }
        }

        const val MAX_OFFLINE_CACHE_AGE_MILLIS: Long = 6L * 3_600_000L
        const val EXTENDED_OFFLINE_CACHE_AGE_MILLIS: Long = 24L * 3_600_000L
        const val STALE_SNAPSHOT_CACHE_MAX_AGE_MILLIS: Long = EXTENDED_OFFLINE_CACHE_AGE_MILLIS
        const val FRESH_CACHE_AGE_MILLIS: Long = 15L * 60_000L
        const val AIR_QUALITY_FRESH_AGE_MILLIS: Long = 60L * 60_000L
        const val OFFICIAL_WARNINGS_FRESH_AGE_MILLIS: Long = 30L * 60_000L
        const val ACCURACY_FILE_MAX_AGE_MILLIS: Long = 30L * 86_400_000L
        const val STALE_CACHE_FILE_MAX_AGE_MILLIS: Long = 30L * 86_400_000L
        const val AEMET_MUNICIPALITY_TTL_MILLIS: Long = 30L * 86_400_000L
        const val MAX_TOTAL_CACHE_BYTES: Long = 24L * 1024L * 1024L
        const val MAX_RETAINED_SNAPSHOT_FILES: Int = 96
        const val MAX_SETTINGS_FILE_BYTES: Long = 2L * 1024L * 1024L
        const val MAX_SECRETS_FILE_BYTES: Long = 256L * 1024L
        const val MAX_CACHE_FILE_BYTES: Long = 8L * 1024L * 1024L
        const val MAX_ACCURACY_FILE_BYTES: Long = 4L * 1024L * 1024L
        const val MAX_AEMET_MUNICIPALITY_ENTRIES: Int = 256
        const val MAX_AEMET_MAESTRO_ITEMS: Int = 12_000
        const val MAX_SYNC_FINGERPRINT_LENGTH: Int = 8_192
        const val MAX_ALERT_FINGERPRINT_LENGTH: Int = 256
        const val FUTURE_CACHE_TOLERANCE_MILLIS: Long = SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS
        private const val ORPHAN_TMP_MAX_AGE_MILLIS: Long = 5L * 60_000L
        private val tempFileCounter = AtomicLong(0L)

        internal fun isValidAemetMunicipalityId(id: String): Boolean =
            id.length == 5 && id.all { it in '0'..'9' }

        internal val JSON: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
            coerceInputValues = true
        }
    }
}
