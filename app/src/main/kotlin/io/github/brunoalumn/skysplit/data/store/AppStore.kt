package io.github.brunoalumn.skysplit.data.store

import android.content.Context
import android.system.Os
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.model.AirQualityForecast
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.OfficialWarningsCache
import io.github.brunoalumn.skysplit.core.model.SyncPeer
import io.github.brunoalumn.skysplit.core.sync.SyncSectionState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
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

    private val settingsMutex = Mutex()
    private val secretsMutex = Mutex()
    private val aemetCacheMutex = Mutex()
    private val accuracyMutex = Mutex()

    private val settingsFile: File get() = File(baseDir, "settings.json")
    private val secretsFile: File get() = File(baseDir, "sync-secrets.json")
    private val cacheDir: File get() = File(baseDir, "cache")
    private val accuracyDir: File get() = File(baseDir, "accuracy")
    private val aemetMunicipalityFile: File get() = File(cacheDir, "aemet_municipalities.json")
    private val aemetMaestroFile: File get() = File(cacheDir, "aemet_maestro_municipios.json")

    // MARK: - Settings

    suspend fun readSettings(): PersistedAppState = withContext(ioDispatcher) {
        settingsMutex.withLock {
            readJsonOrDefault(settingsFile, PersistedAppState.serializer()) { PersistedAppState() }
        }
    }

    suspend fun writeSettings(state: PersistedAppState) = withContext(ioDispatcher) {
        settingsMutex.withLock {
            val encoded = JSON.encodeToString(PersistedAppState.serializer(), state)
            atomicWriteText(settingsFile, encoded, ownerOnly = false)
        }
    }

    suspend fun updateSettings(transform: (PersistedAppState) -> PersistedAppState): PersistedAppState =
        withContext(ioDispatcher) {
            settingsMutex.withLock {
                val current = readJsonOrDefault(settingsFile, PersistedAppState.serializer()) { PersistedAppState() }
                val updated = transform(current)
                val encoded = JSON.encodeToString(PersistedAppState.serializer(), updated)
                atomicWriteText(settingsFile, encoded, ownerOnly = false)
                updated
            }
        }

    // MARK: - Forecast Cache (up to 6h offline readability for instant cold start)

    suspend fun readForecastCache(
        cityId: String,
        maxAgeMillis: Long = MAX_OFFLINE_CACHE_AGE_MILLIS,
        nowMillis: Long = System.currentTimeMillis(),
    ): CachedCityForecast? = withContext(ioDispatcher) {
        val file = forecastCacheFile(cityId)
        if (!file.isFile) return@withContext null
        val cached = runCatching {
            JSON.decodeFromString(CachedCityForecast.serializer(), file.readText(Charsets.UTF_8))
        }.getOrElse {
            file.delete()
            return@withContext null
        }
        val age = nowMillis - cached.fetchedAtMillis
        if (age > STALE_CACHE_FILE_MAX_AGE_MILLIS) {
            file.delete()
            return@withContext null
        }
        if (age < 0L || age > maxAgeMillis) return@withContext null
        cached
    }

    suspend fun writeForecastCache(
        cityId: String,
        forecasts: Collection<ModelForecast>,
        fetchedAtMillis: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        val payload = CachedCityForecast(
            cityId = cityId,
            fetchedAtMillis = fetchedAtMillis,
            forecasts = forecasts.toList(),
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
        if (!file.isFile) return@withContext null
        val cached = runCatching {
            JSON.decodeFromString(AirQualityForecast.serializer(), file.readText(Charsets.UTF_8))
        }.getOrElse {
            file.delete()
            return@withContext null
        }
        val age = nowMillis - cached.fetchedAtMillis
        if (age > STALE_CACHE_FILE_MAX_AGE_MILLIS) {
            file.delete()
            return@withContext null
        }
        if (age < 0L || age > maxAgeMillis) return@withContext null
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
        if (!file.isFile) return@withContext null
        val cached = runCatching {
            JSON.decodeFromString(OfficialWarningsCache.serializer(), file.readText(Charsets.UTF_8))
        }.getOrElse {
            file.delete()
            return@withContext null
        }
        val age = nowMillis - cached.fetchedAtMillis
        if (age > STALE_CACHE_FILE_MAX_AGE_MILLIS) {
            file.delete()
            return@withContext null
        }
        if (age < 0L || age > maxAgeMillis) return@withContext null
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

    private fun readAccuracyHistoryLocked(cityId: String): AccuracyHistoryFile {
        val file = accuracyFile(cityId)
        if (!file.isFile) return AccuracyHistoryFile(cityId = cityId)
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            ?: return AccuracyHistoryFile(cityId = cityId)
        val decoded = runCatching {
            AccuracyEngine.decodeHistory(text, fallbackCityId = cityId)
        }.getOrElse {
            file.delete()
            return AccuracyHistoryFile(cityId = cityId)
        }
        // Self-heal if file contained non-blank corrupt JSON that fell back to an empty history.
        if (text.isNotBlank() &&
            decoded.pending.isEmpty() &&
            decoded.buckets.isEmpty() &&
            !text.trimStart().startsWith("{")
        ) {
            file.delete()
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
     *    (not in [retainedCityIds]) or older than 30 days ([STALE_CACHE_FILE_MAX_AGE_MILLIS]).
     * 3. Preserves AEMET shared municipality/maestro caches (managed by their own 30-day TTL).
     * 4. Caps total retained city cache + accuracy bytes to [maxTotalCacheBytes] via LRU eviction.
     */
    suspend fun pruneCacheFiles(
        retainedCityIds: Set<String>,
        nowMillis: Long = System.currentTimeMillis(),
        maxTotalCacheBytes: Long = MAX_TOTAL_CACHE_BYTES,
    ): Int = withContext(ioDispatcher) {
        accuracyMutex.withLock {
            var deleted = 0
            val staleCutoff = nowMillis - STALE_CACHE_FILE_MAX_AGE_MILLIS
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

            val retainedFiles = ArrayList<File>()

            // 2. Prune per-city cache files (forecast, air quality, official warnings).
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
                val isStale = file.lastModified() in 1L until staleCutoff
                if (!isRetained || isStale) {
                    if (file.delete()) deleted++
                } else {
                    retainedFiles.add(file)
                }
            }

            // 3. Prune per-city accuracy files for deleted cities or >30 days old.
            accuracyDir.listFiles()?.forEach { file ->
                if (!file.isFile || !file.name.endsWith(".json")) return@forEach
                val name = file.name
                if (!name.startsWith("accuracy_")) return@forEach
                val isRetained = name in retainedAccuracyNames
                val isStale = file.lastModified() in 1L until staleCutoff
                if (!isRetained || isStale) {
                    if (file.delete()) deleted++
                } else {
                    retainedFiles.add(file)
                }
            }

            // 4. Enforce global disk byte budget (evicting oldest cache files first, preserving newest).
            var totalBytes = retainedFiles.sumOf { it.length() }
            if (totalBytes > maxTotalCacheBytes) {
                retainedFiles.sortBy { it.lastModified() }
                for (file in retainedFiles) {
                    if (totalBytes <= maxTotalCacheBytes) break
                    val len = file.length()
                    if (file.delete()) {
                        totalBytes -= len
                        deleted++
                    }
                }
            }

            deleted
        }
    }

    // MARK: - Sync Secrets (0600 owner-only permissions)

    suspend fun readSyncSecrets(): SyncSecrets = withContext(ioDispatcher) {
        secretsMutex.withLock {
            readJsonOrDefault(secretsFile, SyncSecrets.serializer()) { SyncSecrets() }
        }
    }

    suspend fun writeSyncSecrets(secrets: SyncSecrets) = withContext(ioDispatcher) {
        secretsMutex.withLock {
            val encoded = JSON.encodeToString(SyncSecrets.serializer(), secrets)
            atomicWriteText(secretsFile, encoded, ownerOnly = true)
        }
    }

    suspend fun updateSyncSecrets(transform: (SyncSecrets) -> SyncSecrets): SyncSecrets =
        withContext(ioDispatcher) {
            secretsMutex.withLock {
                val current = readJsonOrDefault(secretsFile, SyncSecrets.serializer()) { SyncSecrets() }
                val updated = transform(current)
                val encoded = JSON.encodeToString(SyncSecrets.serializer(), updated)
                atomicWriteText(secretsFile, encoded, ownerOnly = true)
                updated
            }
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
            val age = nowMillis - entry.cachedAtMillis
            if (age in 0L..AEMET_MUNICIPALITY_TTL_MILLIS && isValidAemetMunicipalityId(entry.municipioId)) {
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
        if (coordKey.isBlank() || !isValidAemetMunicipalityId(municipioId)) return@withContext
        aemetCacheMutex.withLock {
            val current = readJsonOrRecover(aemetMunicipalityFile, AemetMunicipalityCacheFile.serializer()) {
                AemetMunicipalityCacheFile()
            }
            val pruned = current.byCoord.filterValues { entry ->
                val age = nowMillis - entry.cachedAtMillis
                age in 0L..AEMET_MUNICIPALITY_TTL_MILLIS && isValidAemetMunicipalityId(entry.municipioId)
            }
            val next = AemetMunicipalityCacheFile(
                byCoord = pruned + (coordKey to CachedAemetMunicipality(municipioId, nowMillis)),
            )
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
            val age = nowMillis - cached.fetchedAtMillis
            if (age !in 0L..AEMET_MUNICIPALITY_TTL_MILLIS) return@withLock null
            val valid = cached.items.filter { item ->
                isValidAemetMunicipalityId(item.id) &&
                    item.latitude.isFinite() && item.latitude in -90.0..90.0 &&
                    item.longitude.isFinite() && item.longitude in -180.0..180.0
            }
            valid.takeIf { it.isNotEmpty() }
        }
    }

    suspend fun writeAemetMaestroCache(
        items: List<AemetMaestroMunicipality>,
        nowMillis: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        val valid = items.filter { item ->
            isValidAemetMunicipalityId(item.id) &&
                item.latitude.isFinite() && item.latitude in -90.0..90.0 &&
                item.longitude.isFinite() && item.longitude in -180.0..180.0
        }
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

    internal fun secretsFileRef(): File = secretsFile

    internal fun aemetMunicipalityFileRef(): File = aemetMunicipalityFile

    internal fun aemetMaestroFileRef(): File = aemetMaestroFile

    private fun <T> readJsonOrDefault(
        file: File,
        serializer: kotlinx.serialization.KSerializer<T>,
        defaultValue: () -> T,
    ): T {
        if (!file.isFile) return defaultValue()
        return runCatching {
            JSON.decodeFromString(serializer, file.readText(Charsets.UTF_8))
        }.getOrElse { defaultValue() }
    }

    private fun <T> readJsonOrRecover(
        file: File,
        serializer: kotlinx.serialization.KSerializer<T>,
        defaultValue: () -> T,
    ): T {
        if (!file.isFile) return defaultValue()
        return runCatching {
            JSON.decodeFromString(serializer, file.readText(Charsets.UTF_8))
        }.getOrElse {
            try {
                file.delete()
            } catch (_: Exception) {
            }
            defaultValue()
        }
    }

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
                    return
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

    companion object {
        const val MAX_OFFLINE_CACHE_AGE_MILLIS: Long = 6L * 3_600_000L
        const val FRESH_CACHE_AGE_MILLIS: Long = 15L * 60_000L
        const val AIR_QUALITY_FRESH_AGE_MILLIS: Long = 60L * 60_000L
        const val OFFICIAL_WARNINGS_FRESH_AGE_MILLIS: Long = 30L * 60_000L
        const val ACCURACY_FILE_MAX_AGE_MILLIS: Long = 30L * 86_400_000L
        const val STALE_CACHE_FILE_MAX_AGE_MILLIS: Long = 30L * 86_400_000L
        const val AEMET_MUNICIPALITY_TTL_MILLIS: Long = 30L * 86_400_000L
        const val MAX_TOTAL_CACHE_BYTES: Long = 24L * 1024L * 1024L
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
