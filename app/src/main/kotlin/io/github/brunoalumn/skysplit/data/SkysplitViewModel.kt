package io.github.brunoalumn.skysplit.data

import android.app.Application
import android.content.ClipData
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.text.format.DateFormat
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import io.github.brunoalumn.skysplit.BuildConfig
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyExportFormat
import io.github.brunoalumn.skysplit.core.engine.AccuracyExporter
import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.CityGlanceEngine
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.ActiveSheet
import io.github.brunoalumn.skysplit.core.model.AemetCoverage
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AirQualityForecast
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.CacheDiagnosticsSnapshot
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.CityGlance
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.ModelFreshnessEntry
import io.github.brunoalumn.skysplit.core.model.ModelFreshnessStatus
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.SettingsScrollTarget
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.core.model.StormTrackInfo
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.data.location.LocationProvider
import io.github.brunoalumn.skysplit.data.network.AemetClient
import io.github.brunoalumn.skysplit.data.network.CaptivePortalException
import io.github.brunoalumn.skysplit.data.network.ForecastClient
import io.github.brunoalumn.skysplit.data.network.ForecastEndpoints
import io.github.brunoalumn.skysplit.data.network.HttpStatusException
import io.github.brunoalumn.skysplit.data.network.RadarPreloadPolicy
import io.github.brunoalumn.skysplit.data.network.SecretRedactor
import io.github.brunoalumn.skysplit.data.network.TileCache
import io.github.brunoalumn.skysplit.data.network.TileDiskStore
import io.github.brunoalumn.skysplit.ui.radar.GeoPoint
import io.github.brunoalumn.skysplit.ui.radar.RadarMath
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.data.store.PersistedAppState
import io.github.brunoalumn.skysplit.data.sync.HomeAssistantApiServer
import io.github.brunoalumn.skysplit.data.sync.HomeAssistantCityData
import io.github.brunoalumn.skysplit.data.sync.HomeAssistantDataSnapshot
import io.github.brunoalumn.skysplit.data.sync.TailscaleSyncManager
import io.github.brunoalumn.skysplit.data.updater.AppUpdater
import io.github.brunoalumn.skysplit.data.work.SkysplitWorkScheduler
import io.github.brunoalumn.skysplit.widget.ConsensusWidgetProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure deep-link request parsed from widget or notification launch intents.
 */
data class DeepLinkRequest(
    val cityId: String? = null,
    val targetTab: SkysplitTab? = null,
    val source: String? = null,
)

internal object DeepLinkParser {
    fun parse(
        cityId: String?,
        targetTab: String?,
        source: String? = null,
    ): DeepLinkRequest? {
        val cleanCityId = cityId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanTab = targetTab?.trim()?.uppercase(Locale.ROOT)?.let { name ->
            SkysplitTab.entries.firstOrNull { it.name == name }
        }
        val cleanSource = source?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanCityId == null && cleanTab == null) return null
        return DeepLinkRequest(
            cityId = cleanCityId,
            targetTab = cleanTab,
            source = cleanSource,
        )
    }
}

/**
 * Pure generation guard for monotonic city-search sequencing so slower earlier network responses
 * can NEVER overwrite a newer search query or a cleared/dismissed search state.
 */
internal class SearchGenerationGuard {
    private val generation = AtomicLong(0L)

    fun next(): Long = generation.incrementAndGet()

    fun invalidate(): Long = generation.incrementAndGet()

    fun isCurrent(token: Long): Boolean = generation.get() == token
}

/**
 * Pure helper persisting and restoring ephemeral UI navigation/selection state via [SavedStateHandle]
 * so process death and activity recreation keep the user's active tab, metric, day/hour scrub,
 * matrix step, accuracy metric, open sheet, and search query intact.
 */
internal object UiStateRestoration {
    const val KEY_ACTIVE_TAB = "ui_active_tab"
    const val KEY_SELECTED_METRIC = "ui_selected_metric"
    const val KEY_SELECTED_DAY_INDEX = "ui_selected_day_index"
    const val KEY_SELECTED_HOUR_INDEX = "ui_selected_hour_index"
    const val KEY_MATRIX_STEP_HOURS = "ui_matrix_step_hours"
    const val KEY_SELECTED_ACCURACY_METRIC = "ui_selected_accuracy_metric"
    const val KEY_ACTIVE_SHEET = "ui_active_sheet"
    const val KEY_CITY_SEARCH_QUERY = "ui_city_search_query"

    fun restore(handle: SavedStateHandle): SkysplitUiState {
        val tab = handle.get<String>(KEY_ACTIVE_TAB)?.let { name ->
            SkysplitTab.entries.firstOrNull { it.name == name }
        } ?: SkysplitTab.MODELS
        val metric = handle.get<String>(KEY_SELECTED_METRIC)?.let { name ->
            MetricKind.entries.firstOrNull { it.name == name }
        } ?: MetricKind.TEMP
        val dayIndex = (handle.get<Int>(KEY_SELECTED_DAY_INDEX) ?: 0).coerceAtLeast(0)
        val hourIndex = handle.get<Int>(KEY_SELECTED_HOUR_INDEX)?.takeIf { it >= 0 }
        val stepHours = (handle.get<Int>(KEY_MATRIX_STEP_HOURS) ?: 3).coerceIn(1, 6)
        val accMetric = handle.get<String>(KEY_SELECTED_ACCURACY_METRIC)?.let { name ->
            AccuracyMetric.entries.firstOrNull { it.name == name }
        } ?: AccuracyMetric.OVERALL
        val sheet = handle.get<String>(KEY_ACTIVE_SHEET)?.let { name ->
            ActiveSheet.entries.firstOrNull { it.name == name }
        } ?: ActiveSheet.NONE
        val searchQuery = if (sheet == ActiveSheet.CITY) {
            handle.get<String>(KEY_CITY_SEARCH_QUERY).orEmpty()
        } else {
            ""
        }
        return SkysplitUiState(
            activeTab = tab,
            selectedMetric = metric,
            selectedDayIndex = dayIndex,
            selectedHourIndex = hourIndex,
            matrixStepHours = stepHours,
            selectedAccuracyMetric = accMetric,
            activeSheet = sheet,
            citySearchQuery = searchQuery,
        )
    }

    fun save(handle: SavedStateHandle, state: SkysplitUiState) {
        handle[KEY_ACTIVE_TAB] = state.activeTab.name
        handle[KEY_SELECTED_METRIC] = state.selectedMetric.name
        handle[KEY_SELECTED_DAY_INDEX] = state.selectedDayIndex
        handle[KEY_SELECTED_HOUR_INDEX] = state.selectedHourIndex ?: -1
        handle[KEY_MATRIX_STEP_HOURS] = state.matrixStepHours
        handle[KEY_SELECTED_ACCURACY_METRIC] = state.selectedAccuracyMetric.name
        handle[KEY_ACTIVE_SHEET] = state.activeSheet.name
        handle[KEY_CITY_SEARCH_QUERY] = if (state.activeSheet == ActiveSheet.CITY) state.citySearchQuery else ""
    }
}

/**
 * Pure generation guard for city-scoped async operations.
 * Every city switch advances the generation so slow disk/network/compute responses for a
 * previous city can NEVER overwrite the newly selected city's state.
 */
internal class CitySwitchGuard {
    private val generation = AtomicLong(0L)
    @Volatile
    private var activeCityId: String? = null

    fun advance(cityId: String?): Long {
        activeCityId = cityId
        return generation.incrementAndGet()
    }

    fun currentGeneration(): Long = generation.get()

    fun isCurrent(token: Long, cityId: String): Boolean =
        generation.get() == token && activeCityId == cityId
}

/**
 * City-scoped in-memory cache holding raw model forecasts, failure reasons, accuracy history,
 * and warnings timestamp bound strictly to a single [cityId].
 *
 * Clearing on every city switch guarantees that concurrent `recomputeFromMemory`, `toggleModel`,
 * `refresh`, or `verifyAccuracyNow` calls while disk I/O is in flight can NEVER read City A's
 * forecasts and write them into City B's state or disk cache.
 */
internal class CityScopedMemoryCache {
    /**
     * Held from reading the forecasts to merge into until the result is stored and shown. A refresh and the fetch of
     * a model enabled meanwhile end in any order, and both save to disk in between: without it, the last one to
     * finish would drop what the other one fetched.
     */
    val mergeLock = Mutex()

    @Volatile
    private var boundCityId: String? = null
    @Volatile
    private var forecasts: Map<WeatherModel, ModelForecast> = emptyMap()
    @Volatile
    private var failures: Map<WeatherModel, String> = emptyMap()
    @Volatile
    private var accuracyHistory: AccuracyHistoryFile = AccuracyHistoryFile()
    @Volatile
    private var warningsFetchedAtMillis: Long? = null

    fun clearForCitySwitch(nextCityId: String?) {
        boundCityId = nextCityId
        forecasts = emptyMap()
        failures = emptyMap()
        accuracyHistory = AccuracyHistoryFile(cityId = nextCityId.orEmpty())
        warningsFetchedAtMillis = null
    }

    fun setCitySnapshot(
        cityId: String,
        forecastsByModel: Map<WeatherModel, ModelForecast>,
        failureReasons: Map<WeatherModel, String>,
        history: AccuracyHistoryFile,
        warningsFetchedAt: Long?,
    ) {
        boundCityId = cityId
        forecasts = forecastsByModel
        failures = failureReasons
        accuracyHistory = history
        warningsFetchedAtMillis = warningsFetchedAt
    }

    fun updateForecasts(
        cityId: String,
        forecastsByModel: Map<WeatherModel, ModelForecast>,
        failureReasons: Map<WeatherModel, String>,
    ) {
        if (boundCityId != null && boundCityId != cityId) return
        boundCityId = cityId
        forecasts = forecastsByModel
        failures = failureReasons
    }

    fun updateFailureReasons(cityId: String, failureReasons: Map<WeatherModel, String>) {
        if (boundCityId != null && boundCityId != cityId) return
        failures = failureReasons
    }

    fun updateAccuracyHistory(cityId: String, history: AccuracyHistoryFile) {
        if (boundCityId != null && boundCityId != cityId) return
        boundCityId = cityId
        accuracyHistory = history
    }

    fun updateWarningsFetchedAt(cityId: String, fetchedAtMillis: Long?) {
        if (boundCityId != null && boundCityId != cityId) return
        boundCityId = cityId
        warningsFetchedAtMillis = fetchedAtMillis
    }

    fun forecastsFor(cityId: String?): Map<WeatherModel, ModelForecast> =
        if (cityId != null && boundCityId == cityId) forecasts else emptyMap()

    /** Includes models that only have an error, such as AEMET after a rejected key: they still have to be fetched. */
    fun modelsWithoutForecast(cityId: String, models: Set<WeatherModel>): Set<WeatherModel> {
        val known = forecastsFor(cityId)
        return models.filterTo(LinkedHashSet()) { known[it]?.let { f -> f.error == null && f.points.isNotEmpty() } != true }
    }

    fun failuresFor(cityId: String?): Map<WeatherModel, String> =
        if (cityId != null && boundCityId == cityId) failures else emptyMap()

    fun accuracyFor(cityId: String?): AccuracyHistoryFile =
        if (cityId != null && boundCityId == cityId) accuracyHistory else AccuracyHistoryFile(cityId = cityId.orEmpty())

    fun warningsFetchedAtFor(cityId: String?): Long? =
        if (cityId != null && boundCityId == cityId) warningsFetchedAtMillis else null
}

/**
 * Pure state machine governing offline-to-online recovery:
 * - Ignores unvalidated `onAvailable` flaps until Android reports `INTERNET && VALIDATED`.
 * - Cancels any pending debounced recovery immediately on `onLost` (Wi-Fi/airplane/VPN flaps).
 * - Never consumes cooldown when a refresh is already in progress or no target needs recovery.
 */
internal enum class ConnectivityRecoveryAction {
    NONE,
    SCHEDULE_DEBOUNCED,
    CANCEL_PENDING,
}

internal data class ConnectivityRecoveryTargets(
    val refreshForecasts: Boolean,
    val refreshRadar: Boolean,
    val retryCitySearch: Boolean,
) {
    val any: Boolean get() = refreshForecasts || refreshRadar || retryCitySearch
}

internal class ConnectivityRecoveryGate(
    private val cooldownMillis: Long = DEFAULT_COOLDOWN_MILLIS,
) {
    private val lock = Any()
    private var sawOfflineOrLost: Boolean = false
    private var lastValidatedOnline: Boolean = false
    private var lastAttemptMillis: Long = Long.MIN_VALUE / 2
    private var hasPendingFailure: Boolean = false

    fun markFailure() {
        synchronized(lock) { hasPendingFailure = true }
    }

    fun clearFailure() {
        synchronized(lock) { hasPendingFailure = false }
    }

    fun hasPendingFailure(): Boolean = synchronized(lock) { hasPendingFailure }

    fun onNetworkLost(): ConnectivityRecoveryAction = synchronized(lock) {
        sawOfflineOrLost = true
        lastValidatedOnline = false
        ConnectivityRecoveryAction.CANCEL_PENDING
    }

    fun onCapabilitiesChanged(
        hasInternet: Boolean,
        isValidated: Boolean,
        hasTargetsNeedingRecovery: Boolean,
    ): ConnectivityRecoveryAction = synchronized(lock) {
        val onlineNow = hasInternet && isValidated
        if (!onlineNow) {
            sawOfflineOrLost = true
            lastValidatedOnline = false
            return ConnectivityRecoveryAction.CANCEL_PENDING
        }
        val transitionedOnline = !lastValidatedOnline || sawOfflineOrLost
        lastValidatedOnline = true
        if ((transitionedOnline || hasPendingFailure) && hasTargetsNeedingRecovery) {
            ConnectivityRecoveryAction.SCHEDULE_DEBOUNCED
        } else {
            ConnectivityRecoveryAction.NONE
        }
    }

    fun tryBeginRecovery(
        nowMillis: Long,
        isAlreadyRefreshing: Boolean,
        hasTargetsNeedingRecovery: Boolean,
    ): Boolean = synchronized(lock) {
        if (!lastValidatedOnline || !hasTargetsNeedingRecovery || isAlreadyRefreshing) {
            return false
        }
        if (nowMillis - lastAttemptMillis < cooldownMillis) {
            return false
        }
        lastAttemptMillis = nowMillis
        sawOfflineOrLost = false
        true
    }

    companion object {
        const val DEFAULT_COOLDOWN_MILLIS: Long = 3_000L

        fun evaluateTargets(
            state: SkysplitUiState,
            hasPendingFailure: Boolean,
            nowMillis: Long,
        ): ConnectivityRecoveryTargets {
            val isCacheStale = state.comparisonData != null &&
                state.comparisonData.lastUpdatedMillis > 0L &&
                (nowMillis - state.comparisonData.lastUpdatedMillis) > AppStore.FRESH_CACHE_AGE_MILLIS
            val refreshForecasts = state.activeCity != null &&
                !state.isRefreshing &&
                (
                    hasPendingFailure ||
                        state.errorMessage != null ||
                        (state.isHydrated && state.comparisonData == null) ||
                        isCacheStale
                    )
            val refreshRadar = state.activeTab == SkysplitTab.RADAR &&
                !state.radarState.isLoading &&
                (state.radarState.errorMessage != null || state.radarState.frames.isEmpty())
            val retryCitySearch = state.activeSheet == ActiveSheet.CITY &&
                !state.isSearchingCities &&
                state.citySearchError != null &&
                ForecastEndpoints.sanitizeGeocodingQuery(state.citySearchQuery).length >= 2
            return ConnectivityRecoveryTargets(
                refreshForecasts = refreshForecasts,
                refreshRadar = refreshRadar,
                retryCitySearch = retryCitySearch,
            )
        }
    }
}

/**
 * Bounded, age-compacting tombstone tracker for recently deleted cities.
 * Prevents concurrent in-flight disk/network/glance refreshes from resurrecting a deleted city
 * while guaranteeing bounded memory across long-lived sessions.
 */
internal class DeletedCityTombstones(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, Long>(16, 0.75f, false)

    fun markDeleted(cityId: String, nowMillis: Long = System.currentTimeMillis()) {
        if (cityId.isBlank()) return
        synchronized(lock) {
            pruneLocked(nowMillis)
            entries.remove(cityId)
            entries[cityId] = nowMillis
            enforceCapLocked()
        }
    }

    fun clear(cityId: String) {
        if (cityId.isBlank()) return
        synchronized(lock) {
            entries.remove(cityId)
        }
    }

    fun contains(cityId: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (cityId.isBlank()) return false
        synchronized(lock) {
            val recordedAt = entries[cityId] ?: return false
            if (isExpired(recordedAt, nowMillis)) {
                entries.remove(cityId)
                return false
            }
            return true
        }
    }

    fun activeIds(nowMillis: Long = System.currentTimeMillis()): Set<String> = synchronized(lock) {
        pruneLocked(nowMillis)
        if (entries.isEmpty()) emptySet() else LinkedHashSet(entries.keys)
    }

    fun compact(nowMillis: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            pruneLocked(nowMillis)
            enforceCapLocked()
        }
    }

    fun size(nowMillis: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        pruneLocked(nowMillis)
        entries.size
    }

    private fun isExpired(recordedAt: Long, nowMillis: Long): Boolean {
        if (ttlMillis <= 0L) return true
        return nowMillis - recordedAt >= ttlMillis
    }

    private fun pruneLocked(nowMillis: Long) {
        if (entries.isEmpty()) return
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (isExpired(entry.value, nowMillis)) {
                iter.remove()
            }
        }
    }

    private fun enforceCapLocked() {
        val cap = maxEntries.coerceAtLeast(1)
        while (entries.size > cap) {
            val eldestKey = entries.entries.firstOrNull()?.key ?: break
            entries.remove(eldestKey)
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 64
        const val DEFAULT_TTL_MILLIS: Long = 15L * 60_000L
    }
}

/**
 * Pure state-transition helpers for city deletion, glance pruning, and remote sync reconciliation
 * so deleted or superseded cities can never resurrect or desynchronize `isUsingCurrentLocation`.
 */
internal data class CityRemovalResult(
    val remainingSavedCities: List<City>,
    val nextActiveCity: City?,
    val nextIsUsingCurrentLocation: Boolean,
    val nextPersistedActiveCityId: String?,
    val didSwitchActive: Boolean,
)

internal data class RemoteSyncCityResolution(
    val activeCity: City,
    val isUsingCurrentLocation: Boolean,
    val didSwitchActive: Boolean,
)

internal object CityStateReducer {
    fun resolveAfterCityRemoval(
        savedCities: List<City>,
        removedCityId: String,
        currentActiveCity: City?,
        currentLocationCity: City?,
        isUsingCurrentLocation: Boolean,
        fallbackCityProvider: () -> City,
    ): CityRemovalResult {
        val remaining = savedCities.filterNot { it.id == removedCityId }
        val wasActive = currentActiveCity?.id == removedCityId && !isUsingCurrentLocation
        if (!wasActive) {
            val persistedActiveId = currentActiveCity?.id
                ?: remaining.firstOrNull()?.id
                ?: currentLocationCity?.id
            return CityRemovalResult(
                remainingSavedCities = remaining,
                nextActiveCity = currentActiveCity,
                nextIsUsingCurrentLocation = isUsingCurrentLocation,
                nextPersistedActiveCityId = persistedActiveId,
                didSwitchActive = false,
            )
        }
        val nextCity = remaining.firstOrNull()
            ?: currentLocationCity
            ?: fallbackCityProvider()
        val nextUsingCurrent = nextCity.isCurrentLocation
        val nextPersistedId = when {
            remaining.isNotEmpty() -> remaining.first().id
            currentLocationCity != null -> currentLocationCity.id
            else -> null
        }
        return CityRemovalResult(
            remainingSavedCities = remaining,
            nextActiveCity = nextCity,
            nextIsUsingCurrentLocation = nextUsingCurrent,
            nextPersistedActiveCityId = nextPersistedId,
            didSwitchActive = true,
        )
    }

    fun filterGlancesForRetainedCities(
        glances: Map<String, CityGlance>,
        savedCities: List<City>,
        currentLocationCity: City?,
        activeCity: City?,
        deletedCityIds: Set<String> = emptySet(),
    ): Map<String, CityGlance> {
        if (glances.isEmpty()) return emptyMap()
        val retainedIds = HashSet<String>(savedCities.size + 2)
        for (c in savedCities) retainedIds.add(c.id)
        currentLocationCity?.id?.let(retainedIds::add)
        activeCity?.id?.let(retainedIds::add)
        val filtered = LinkedHashMap<String, CityGlance>(glances.size)
        for ((cityId, glance) in glances) {
            if (cityId in retainedIds && cityId !in deletedCityIds) {
                filtered[cityId] = glance
            }
        }
        return filtered
    }

    fun resolveAfterRemoteSync(
        persisted: PersistedAppState,
        currentActive: City?,
        isUsingCurrentLocation: Boolean,
        fallbackCityProvider: () -> City,
    ): RemoteSyncCityResolution {
        if (isUsingCurrentLocation) {
            val next = persisted.currentLocationCity
                ?: currentActive?.takeIf { it.isCurrentLocation }
                ?: persisted.savedCities.firstOrNull()
                ?: fallbackCityProvider()
            return RemoteSyncCityResolution(
                activeCity = next,
                isUsingCurrentLocation = next.isCurrentLocation,
                didSwitchActive = currentActive == null || currentActive.id != next.id,
            )
        }
        if (currentActive != null) {
            val matchingSaved = persisted.savedCities.firstOrNull {
                it.id == currentActive.id || Formatters.isSameCity(it, currentActive)
            }
            if (matchingSaved != null) {
                return RemoteSyncCityResolution(
                    activeCity = matchingSaved,
                    isUsingCurrentLocation = false,
                    didSwitchActive = matchingSaved.id != currentActive.id,
                )
            }
            // If user was on a saved city that remote sync deleted, switch cleanly to a remaining city.
            val isFallbackOnly = currentActive.id.startsWith("tz:") && persisted.savedCities.isEmpty()
            if (isFallbackOnly) {
                return RemoteSyncCityResolution(
                    activeCity = currentActive,
                    isUsingCurrentLocation = false,
                    didSwitchActive = false,
                )
            }
        }
        val next = persisted.savedCities.firstOrNull { it.id == persisted.activeCityId }
            ?: persisted.savedCities.firstOrNull()
            ?: persisted.currentLocationCity
            ?: fallbackCityProvider()
        return RemoteSyncCityResolution(
            activeCity = next,
            isUsingCurrentLocation = next.isCurrentLocation,
            didSwitchActive = currentActive == null || currentActive.id != next.id,
        )
    }
}

/**
 * Pure stale-while-revalidate merger for multi-model forecast refreshes.
 *
 * Guarantees:
 * - Valid cached models are NEVER overwritten by failed or empty responses (even on manual refresh).
 * - All provider errors are scrubbed via [SecretRedactor] before surfacing or persisting.
 * - Cache timestamp reflects genuine refresh time (never faked to `nowMillis` when 0 models refreshed).
 */
internal data class SwrMergeResult(
    val mergedForecasts: Map<WeatherModel, ModelForecast>,
    val refreshedModelCount: Int,
    val failedModels: Map<WeatherModel, String>,
    val preservedStaleModels: Set<WeatherModel>,
    val cacheTimestampMillis: Long,
    val hasAnyValidData: Boolean,
    val allFetchedFailed: Boolean,
)

internal object ForecastSwrMerger {
    fun merge(
        baseline: Map<WeatherModel, ModelForecast>,
        fetched: Map<WeatherModel, ModelForecast>,
        nowMillis: Long,
        knownSecrets: Collection<String> = emptyList(),
    ): SwrMergeResult {
        val merged = LinkedHashMap<WeatherModel, ModelForecast>(baseline.size + fetched.size)
        for ((model, existing) in baseline) {
            merged[model] = sanitizeForecast(existing, knownSecrets)
        }

        var refreshedCount = 0
        val failedModels = LinkedHashMap<WeatherModel, String>()
        val preservedStale = LinkedHashSet<WeatherModel>()

        for ((model, rawForecast) in fetched) {
            val forecast = sanitizeForecast(rawForecast, knownSecrets)
            val existing = merged[model]
            val hasValidExisting = existing != null && existing.error == null && existing.points.isNotEmpty()
            val isFreshValid = forecast.error == null && forecast.points.isNotEmpty()
            if (isFreshValid) {
                val isOlderThanExisting = hasValidExisting &&
                    forecast.fetchedAtMillis > 0L &&
                    existing.fetchedAtMillis > forecast.fetchedAtMillis
                if (!isOlderThanExisting) {
                    merged[model] = forecast
                    refreshedCount++
                }
            } else {
                val safeError = forecast.error ?: "No forecast data"
                failedModels[model] = safeError
                if (hasValidExisting) {
                    // Never clobber richer valid cached data with degraded empty/failed responses.
                    preservedStale.add(model)
                } else {
                    merged[model] = forecast.copy(error = safeError)
                }
            }
        }

        val hasAnyValid = merged.values.any { it.error == null && it.points.isNotEmpty() }
        val allFetchedFailed = fetched.isNotEmpty() && refreshedCount == 0
        val cacheTimestampMillis = if (refreshedCount > 0) {
            nowMillis
        } else {
            merged.values
                .asSequence()
                .filter { it.error == null && it.points.isNotEmpty() && it.fetchedAtMillis > 0L }
                .maxOfOrNull { it.fetchedAtMillis }
                ?: nowMillis
        }

        return SwrMergeResult(
            mergedForecasts = merged,
            refreshedModelCount = refreshedCount,
            failedModels = failedModels,
            preservedStaleModels = preservedStale,
            cacheTimestampMillis = cacheTimestampMillis,
            hasAnyValidData = hasAnyValid,
            allFetchedFailed = allFetchedFailed,
        )
    }

    /**
     * Cache time after fetching only some models: that of the oldest enabled forecast, so the ones that were not
     * fetched are still refreshed when due. Limited to an hour ago: that is enough for a refresh, and a provider that
     * has been failing for a day must not make the whole cache expire.
     */
    fun partialCacheTimestamp(
        merged: Map<WeatherModel, ModelForecast>,
        enabledModels: Set<WeatherModel>,
        nowMillis: Long,
    ): Long = merged
        .filter { (model, forecast) ->
            model in enabledModels && forecast.error == null && forecast.points.isNotEmpty() &&
                forecast.fetchedAtMillis > 0L
        }
        .minOfOrNull { it.value.fetchedAtMillis }
        ?.coerceIn(nowMillis - PARTIAL_CACHE_MAX_AGE_MILLIS, nowMillis) ?: nowMillis

    private const val PARTIAL_CACHE_MAX_AGE_MILLIS = 60 * 60_000L

    fun buildOfflineOrPartialErrorMessage(
        result: SwrMergeResult,
        hasVisibleComparison: Boolean,
    ): String? {
        if (result.allFetchedFailed) {
            val allCaptivePortal = result.failedModels.isNotEmpty() &&
                result.failedModels.values.all { it == ForecastClient.CAPTIVE_PORTAL_ERROR }
            if (allCaptivePortal) {
                return if (hasVisibleComparison) {
                    "Network sign-in required — showing cached forecast"
                } else {
                    "Network sign-in required. Sign in to Wi-Fi and retry."
                }
            }
            return if (hasVisibleComparison) {
                "Offline — couldn't refresh"
            } else {
                "Could not reach weather providers. Check your connection."
            }
        }
        return null
    }

    private fun sanitizeForecast(
        forecast: ModelForecast,
        knownSecrets: Collection<String>,
    ): ModelForecast {
        val err = forecast.error ?: return forecast
        val safeErr = SecretRedactor.sanitizeErrorMessage(
            raw = err,
            fallback = "Forecast unavailable",
            knownSecrets = knownSecrets,
        )
        return if (safeErr == err) forecast else forecast.copy(error = safeErr)
    }
}

/**
 * Primary Skysplit 2.0 ViewModel:
 * - Instant cold start: loads settings and cached forecasts from disk immediately (0 ms network wait)
 *   and only fetches from network when cache is missing or older than 15 minutes.
 * - On-demand Radar: fetches RainViewer manifest only when Radar tab is opened or explicitly refreshed.
 * - Battery-efficient location, Tailscale Sync, WorkManager, and GitHub OTA updater wiring.
 */
class SkysplitViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application), SkysplitActions {

    private val appContext = application.applicationContext
    private val appStore = AppStore(appContext)
    private val forecastClient = ForecastClient(aemetClient = AemetClient(appStore = appStore))
    private val locationProvider = LocationProvider(appContext)
    private val tileCache = TileCache(appContext)
    private val appUpdater = AppUpdater(appContext, appStore)
    private val syncManager = TailscaleSyncManager(
        context = appContext,
        scope = viewModelScope,
        appStore = appStore,
        onRemoteStateApplied = ::onRemoteSyncApplied,
        onAemetKeyChanged = ::onAemetKeyChanged,
        onAccuracySynced = ::onAccuracyMeshSynced,
        activeCityProvider = { _uiState.value.activeCity },
    )
    private val homeAssistantServer = HomeAssistantApiServer(
        port = HomeAssistantApiServer.DEFAULT_HA_PORT,
        scope = viewModelScope,
        snapshotProvider = ::buildHomeAssistantSnapshot,
    )
    private val haApiRunningFlow = MutableStateFlow(false)

    private val _uiState = MutableStateFlow(UiStateRestoration.restore(savedStateHandle))
    val uiState: StateFlow<SkysplitUiState> = _uiState.asStateFlow()

    /** Exposed for [io.github.brunoalumn.skysplit.MainActivity]. */
    val actions: SkysplitActions get() = this

    private val cityMemory = CityScopedMemoryCache()
    private var radarManifestFetchedAtMillis: Long = 0L
    private var lastStormTrackKey: String? = null
    private var pendingDeepLink: DeepLinkRequest? = null
    private var pendingDebugDemoConfig: DebugDemoLaunchConfig? = null
    private var debugDemoAccuracyOverride: AccuracyHistoryFile? = null
    @Volatile
    private var cachedAemetApiKey: String = ""
    private val connectivityRecoveryGate = ConnectivityRecoveryGate(CONNECTIVITY_RECOVERY_DEBOUNCE_MILLIS)
    private val forecastWritesSincePrune = AtomicInteger(0)
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val citySwitchGuard = CitySwitchGuard()
    private val searchGenerationGuard = SearchGenerationGuard()
    private val locationRequestGuard = SearchGenerationGuard()
    private val deletedCityTombstones = DeletedCityTombstones()
    private var citySwitchJob: Job? = null
    private var forecastRefreshJob: Job? = null
    private var missingModelsJob: Job? = null
    private var recomputeJob: Job? = null
    private var airQualityJob: Job? = null
    private var officialWarningsJob: Job? = null
    private var citySearchJob: Job? = null
    private var radarRefreshJob: Job? = null
    private var accuracyVerifyJob: Job? = null
    private var tileVersionBumpJob: Job? = null
    private var locationJob: Job? = null
    private var cityGlancesJob: Job? = null
    private var diagnosticsJob: Job? = null
    private var connectivityRecoveryJob: Job? = null
    private var cachePruneJob: Job? = null

    private val memoryTrimCallbacks = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = tileCache.clearMemory()
        override fun onTrimMemory(level: Int) = tileCache.trimMemory(level)
    }

    init {
        appContext.registerComponentCallbacks(memoryTrimCallbacks)
        registerConnectivityRecoveryCallback()
        // Bridge SyncState + Home Assistant API running status and UpdateState flows into SkysplitUiState.
        viewModelScope.launch {
            combine(syncManager.syncState, haApiRunningFlow) { syncState, haRunning ->
                syncState.copy(
                    isHomeAssistantApiRunning = haRunning,
                    homeAssistantApiPort = if (haRunning && homeAssistantServer.boundPort > 0) {
                        homeAssistantServer.boundPort
                    } else {
                        HomeAssistantApiServer.DEFAULT_HA_PORT
                    },
                )
            }.collect { syncState ->
                _uiState.update { if (it.syncState == syncState) it else it.copy(syncState = syncState) }
            }
        }
        viewModelScope.launch {
            appUpdater.updateState.collect { updateState ->
                _uiState.update { if (it.updateState == updateState) it else it.copy(updateState = updateState) }
            }
        }

        // Cold-start hydration: render immediately from disk cache before touching the network.
        viewModelScope.launch {
            hydrateOnColdStart()
        }
    }

    private suspend fun hydrateOnColdStart() {
        try {
            var persisted = appStore.readSettings()
            if (!persisted.syncEnabled && !persisted.syncEnabledUserOverride &&
                persisted.settings.enabledModels == WeatherModel.legacyDefaultEnabled
            ) {
                persisted = appStore.updateSettings { state ->
                    state.copy(
                        settings = state.settings.copy(enabledModels = WeatherModel.defaultEnabled),
                    )
                }
            }
            val syncSecrets = appStore.readSyncSecrets()
            cachedAemetApiKey = syncSecrets.aemetApiKey.trim()
            val nowMillis = System.currentTimeMillis()
            val deepLink = pendingDeepLink
            val initialCity = resolveInitialCity(persisted, deepLinkCityId = deepLink?.cityId)
            val initialGen = citySwitchGuard.advance(initialCity.id)

            // Parallel disk reads cut cold-start hydration latency in half when cache + accuracy both exist.
            // Use EXTENDED_OFFLINE_CACHE_AGE_MILLIS (24h) so cold starts in airplane mode show stale cached data
            // with an offline banner instead of a blank error screen, while stale (>15m) caches still revalidate.
            val (cachedForecast, accuracyHistory, cachedAirQuality, cachedWarnings) = coroutineScope {
                val forecastDeferred = async {
                    appStore.readForecastCache(
                        cityId = initialCity.id,
                        maxAgeMillis = AppStore.EXTENDED_OFFLINE_CACHE_AGE_MILLIS,
                        nowMillis = nowMillis,
                    )
                }
                val accuracyDeferred = async { appStore.readAccuracyHistory(initialCity.id) }
                val aqDeferred = async {
                    if (persisted.settings.showAirQuality) {
                        appStore.readAirQualityCache(initialCity.id, nowMillis = nowMillis)
                    } else {
                        null
                    }
                }
                val warningsDeferred = async {
                    appStore.readOfficialWarningsCache(initialCity.id, nowMillis = nowMillis)
                }
                HydrationBundle(
                    forecast = forecastDeferred.await(),
                    accuracy = accuracyDeferred.await(),
                    airQuality = aqDeferred.await(),
                    warnings = warningsDeferred.await(),
                )
            }
            val cachedMap = cachedForecast?.forecasts?.associateBy { it.model }.orEmpty()
            cityMemory.setCitySnapshot(
                cityId = initialCity.id,
                forecastsByModel = cachedMap,
                failureReasons = emptyMap(),
                history = accuracyHistory,
                warningsFetchedAt = cachedWarnings?.fetchedAtMillis,
            )

            val selectedAccuracyMetric = _uiState.value.selectedAccuracyMetric
            val (initialAccuracySummary, initialComparison, initialGlance) = withContext(Dispatchers.Default) {
                val summary = summarizeAccuracy(
                    history = accuracyHistory,
                    cityName = initialCity.name,
                    metric = selectedAccuracyMetric,
                    settings = persisted.settings,
                )
                val comparison = if (cachedMap.isNotEmpty()) {
                    computeComparison(initialCity, cachedMap, persisted.settings, nowMillis, accuracyHistory = accuracyHistory)
                } else {
                    null
                }
                val glance = if (cachedMap.isNotEmpty()) {
                    CityGlanceEngine.computeGlance(
                        city = initialCity,
                        forecasts = cachedMap.values,
                        enabledModels = persisted.settings.enabledModels,
                        fetchedAtMillis = cachedForecast?.fetchedAtMillis ?: 0L,
                        nowMillis = nowMillis,
                    )
                } else {
                    null
                }
                Triple(summary, comparison, glance)
            }

            val cacheAge = cachedForecast?.let { nowMillis - it.fetchedAtMillis } ?: Long.MAX_VALUE
            val needsAemetHydration = AemetCoverage.isInSpain(initialCity) &&
                cachedAemetApiKey.isNotEmpty() &&
                WeatherModel.AEMET in persisted.settings.enabledModels &&
                WeatherModel.AEMET !in cachedMap
            val willRefreshImmediately = cachedForecast == null ||
                cacheAge > AppStore.FRESH_CACHE_AGE_MILLIS ||
                needsAemetHydration

            val currentWind = initialComparison?.current?.windSpeedMs?.median
            val currentWindDir = initialComparison?.current?.windDirectionDeg

            _uiState.update { state ->
                state.copy(
                    isHydrated = true,
                    activeCity = initialCity,
                    currentLocationCity = persisted.currentLocationCity,
                    savedCities = persisted.savedCities,
                    cityGlances = if (initialGlance != null) mapOf(initialCity.id to initialGlance) else emptyMap(),
                    isUsingCurrentLocation = persisted.isUsingCurrentLocation && initialCity.isCurrentLocation,
                    settings = persisted.settings,
                    comparisonData = initialComparison,
                    isRefreshing = initialComparison == null && willRefreshImmediately,
                    airQuality = cachedAirQuality,
                    officialWarnings = cachedWarnings?.warnings.orEmpty(),
                    accuracySummary = initialAccuracySummary,
                    radarState = state.radarState.copy(
                        playbackSpeed = persisted.settings.radarPlaybackSpeed,
                        showWindOverlay = persisted.settings.radarWindOverlay,
                        showRangeRings = persisted.settings.radarRangeRings,
                        showCityPins = persisted.settings.radarCityPins,
                        windSpeedMs = currentWind,
                        windDirectionDeg = currentWindDir,
                    ),
                )
            }

            // Load cached multi-city previews asynchronously from disk (zero network requests).
            refreshCityGlancesFromCache()

            // Only refresh over the network if disk cache is missing or stale (> 15 min old),
            // or if AEMET key is configured for a Spanish city without cached AEMET points yet.
            if (willRefreshImmediately) {
                refreshForecasts(city = initialCity, force = false, expectedGeneration = initialGen)
            }
            if (persisted.settings.showAirQuality) {
                val aqAge = cachedAirQuality?.let { nowMillis - it.fetchedAtMillis } ?: Long.MAX_VALUE
                if (cachedAirQuality == null || aqAge > AppStore.AIR_QUALITY_FRESH_AGE_MILLIS) {
                    refreshAirQuality(city = initialCity, force = false, expectedGeneration = initialGen)
                }
            }
            val warnAge = cachedWarnings?.let { nowMillis - it.fetchedAtMillis } ?: Long.MAX_VALUE
            if (cachedWarnings == null || warnAge > AppStore.OFFICIAL_WARNINGS_FRESH_AGE_MILLIS) {
                refreshOfficialWarnings(city = initialCity, force = false, expectedGeneration = initialGen)
            }

            // Prune stale/orphaned city cache and accuracy files asynchronously without delaying cold start.
            scheduleBoundedCachePrune(protectedCityId = initialCity.id, nowMillis = nowMillis)

            // If a deep link launched the app on cold start, apply its target tab & dismiss sheets once hydrated.
            val pending = pendingDeepLink
            if (pending != null) {
                pendingDeepLink = null
                if (pending.cityId != null && _uiState.value.activeCity?.id != pending.cityId) {
                    applyDeepLink(pending)
                } else {
                    if (_uiState.value.activeSheet != ActiveSheet.NONE) {
                        dismissSheet()
                    }
                    pending.targetTab?.let(::selectTab)
                }
            } else {
                // Restore side effects for state preserved across process death (Radar manifest, City search, Diagnostics).
                val restoredState = _uiState.value
                if (restoredState.activeTab == SkysplitTab.RADAR &&
                    restoredState.radarState.frames.isEmpty() &&
                    !restoredState.radarState.isLoading
                ) {
                    refreshRadar()
                }
                if (restoredState.activeSheet == ActiveSheet.CITY &&
                    ForecastEndpoints.sanitizeGeocodingQuery(restoredState.citySearchQuery).length >= 2
                ) {
                    launchCitySearch(restoredState.citySearchQuery, immediate = true)
                } else if (restoredState.activeSheet == ActiveSheet.SETTINGS) {
                    refreshCacheDiagnostics()
                }
            }

            // If user uses current location and already granted permission, check fast-path location.
            if (persisted.isUsingCurrentLocation && _uiState.value.isUsingCurrentLocation && locationProvider.hasLocationPermission()) {
                resolveAndApplyCurrentLocation(dismissSheet = false)
            }

            // Start Tailscale Sync ONLY if previously enabled by the user.
            syncManager.initialize()

            // Debug-only demo launch hook (100% no-op in release builds).
            if (BuildConfig.DEBUG) {
                val demo = pendingDebugDemoConfig
                if (demo != null) {
                    pendingDebugDemoConfig = null
                    applyDebugDemoConfigNow(demo)
                }
            }

            // Start Home Assistant Local HTTP API ONLY if enabled in settings.
            if (persisted.settings.homeAssistantApiEnabled) {
                startHomeAssistantServer()
            }

            // Respect 24h auto-check interval for GitHub OTA updates.
            if (persisted.settings.autoCheckUpdates) {
                viewModelScope.launch {
                    appUpdater.checkForUpdates(manual = false)
                }
            }

            // Schedule or cancel battery-respectful background worker.
            updateBackgroundSchedule(persisted.savedCities, initialCity, persisted.settings)
        } finally {
            if (!_uiState.value.isHydrated) {
                _uiState.update { it.copy(isHydrated = true) }
            }
        }
    }

    private fun resolveInitialCity(persisted: PersistedAppState, deepLinkCityId: String? = null): City {
        if (!deepLinkCityId.isNullOrBlank()) {
            if (persisted.currentLocationCity?.id == deepLinkCityId) {
                return persisted.currentLocationCity
            }
            persisted.savedCities.firstOrNull { it.id == deepLinkCityId }?.let { return it }
        }
        if (persisted.isUsingCurrentLocation && persisted.currentLocationCity != null) {
            return persisted.currentLocationCity
        }
        val activeId = persisted.activeCityId
        if (!activeId.isNullOrBlank()) {
            persisted.savedCities.firstOrNull { it.id == activeId }?.let { return it }
        }
        return persisted.savedCities.firstOrNull()
            ?: persisted.currentLocationCity
            ?: LocationProvider.defaultCityForTimeZone()
    }

    /**
     * Handles a deep-link launch or `onNewIntent` from a home-screen widget or weather notification.
     * Queues until cold-start hydration completes, and never re-fires across configuration changes.
     */
    fun handleDeepLink(request: DeepLinkRequest) {
        if (!_uiState.value.isHydrated) {
            pendingDeepLink = request
            return
        }
        applyDeepLink(request)
    }

    private fun applyDeepLink(request: DeepLinkRequest) {
        if (_uiState.value.activeSheet != ActiveSheet.NONE) {
            dismissSheet()
        }
        val targetCityId = request.cityId
        if (!targetCityId.isNullOrBlank()) {
            val state = _uiState.value
            if (state.activeCity?.id != targetCityId) {
                val matched = when {
                    state.currentLocationCity?.id == targetCityId -> state.currentLocationCity
                    else -> state.savedCities.firstOrNull { it.id == targetCityId }
                }
                if (matched != null) {
                    selectCity(matched)
                }
            }
        }
        request.targetTab?.let(::selectTab)
    }

    private fun persistNavState() {
        UiStateRestoration.save(savedStateHandle, _uiState.value)
    }

    // MARK: - Navigation & Sheets

    override fun selectTab(tab: SkysplitTab) {
        if (_uiState.value.activeTab == tab) return
        val leavingRadar = _uiState.value.activeTab == SkysplitTab.RADAR && tab != SkysplitTab.RADAR
        if (leavingRadar) {
            tileCache.cancelPendingLoads()
            tileVersionBumpJob?.cancel()
            if (_uiState.value.radarState.isLoading) {
                radarRefreshJob?.cancel()
            }
        }
        val wifiPreload = if (tab == SkysplitTab.RADAR) {
            RadarPreloadPolicy.isUnmeteredWifi(appContext)
        } else {
            _uiState.value.radarState.isWifiPreloadEnabled
        }
        _uiState.update { state ->
            state.copy(
                activeTab = tab,
                radarState = state.radarState.copy(
                    isPlaying = if (leavingRadar) false else state.radarState.isPlaying,
                    isLoading = if (leavingRadar) false else state.radarState.isLoading,
                    isWifiPreloadEnabled = wifiPreload,
                ),
            )
        }
        persistNavState()
        if (tab == SkysplitTab.RADAR) {
            refreshCityGlancesFromCache()
            val radar = _uiState.value.radarState
            val stale = System.currentTimeMillis() - radarManifestFetchedAtMillis > RADAR_MANIFEST_TTL_MILLIS
            if ((radar.frames.isEmpty() || stale) && !radar.isLoading) {
                refreshRadar()
            }
        }
    }

    override fun openSheet(sheet: ActiveSheet) {
        _uiState.update { it.copy(activeSheet = sheet, settingsScrollTarget = null) }
        persistNavState()
        if (sheet == ActiveSheet.CITY) {
            refreshCityGlancesFromCache()
        } else if (sheet == ActiveSheet.SETTINGS) {
            refreshCacheDiagnostics()
        }
    }

    override fun openAemetSettings() {
        _uiState.update {
            it.copy(
                activeSheet = ActiveSheet.SETTINGS,
                settingsScrollTarget = SettingsScrollTarget.AEMET_KEY,
            )
        }
        persistNavState()
        refreshCacheDiagnostics()
    }

    override fun dismissSheet() {
        searchGenerationGuard.invalidate()
        citySearchJob?.cancel()
        _uiState.update {
            it.copy(
                activeSheet = ActiveSheet.NONE,
                settingsScrollTarget = null,
                citySearchQuery = "",
                citySearchResults = emptyList(),
                isSearchingCities = false,
                citySearchError = null,
            )
        }
        persistNavState()
    }

    /**
     * Debug-only synthetic Universal-Blue precipitation cell tiles seeded into [tileCache]
     * for Minneapolis demo frames so Imperial Radar screenshots render crisp echoes deterministically.
     */
    private fun seedDemoRadarEchoTiles(radar: io.github.brunoalumn.skysplit.core.model.RadarState) {
        if (!BuildConfig.DEBUG || radar.host.isBlank() || radar.frames.isEmpty()) return
        val activeFrame = radar.activeFrame ?: return
        val center = GeoPoint(DebugDemoSeeding.MINNEAPOLIS.latitude, DebugDemoSeeding.MINNEAPOLIS.longitude)
        val (centerTile, px, py) = RadarMath.geoToTilePixel(
            point = center,
            tileZoom = RadarMath.RAINVIEWER_MAX_ZOOM,
            tileSizePx = 256,
        )
        val tileBmp = createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val c = Canvas(tileBmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        // Organic feathered southwest-to-northeast frontal rainband kept cleanly inside tile bounds
        val bandCx = (px - 34f).coerceIn(72f, 172f)
        val bandCy = (py + 18f).coerceIn(68f, 184f)
        p.shader = android.graphics.RadialGradient(
            bandCx,
            bandCy,
            68f,
            intArrayOf(0xD6FFAA00.toInt(), 0xC4005588.toInt(), 0xA000A3E0.toInt(), 0x5888DDEE.toInt(), 0x0088DDEE),
            floatArrayOf(0.0f, 0.28f, 0.56f, 0.80f, 1.0f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        c.drawCircle(bandCx, bandCy, 68f, p)
        // Secondary trailing light-moderate cell to the southwest
        val cell2X = (bandCx - 34f).coerceIn(48f, 200f)
        val cell2Y = (bandCy + 24f).coerceIn(48f, 204f)
        p.shader = android.graphics.RadialGradient(
            cell2X,
            cell2Y,
            46f,
            intArrayOf(0xB4005588.toInt(), 0x8E00A3E0.toInt(), 0x4488DDEE.toInt(), 0x0088DDEE),
            floatArrayOf(0.0f, 0.45f, 0.78f, 1.0f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        c.drawCircle(cell2X, cell2Y, 46f, p)

        val url = RadarMath.rainViewerTileUrl(radar.host, activeFrame.path, centerTile)
        tileCache.putDemoTile(url, tileBmp)
    }

    /**
     * Debug-only launch extra hook for deterministic visual verification of populated Accuracy
     * trends, scrubbed tooltips, Spain AEMET CTA states, secondary sheets, and Share Cards.
     * Strictly gated by [BuildConfig.DEBUG] so release APKs are 100% untouched.
     */
    internal fun applyDebugDemoConfig(config: DebugDemoLaunchConfig) {
        if (!BuildConfig.DEBUG) return
        if (!_uiState.value.isHydrated) {
            pendingDebugDemoConfig = config
            return
        }
        applyDebugDemoConfigNow(config)
    }

    private fun applyDebugDemoConfigNow(config: DebugDemoLaunchConfig) {
        if (!BuildConfig.DEBUG) return
        config.themeMode?.let(::setThemeMode)

        if (config.imperialDemo) {
            citySwitchJob?.cancel()
            forecastRefreshJob?.cancel()
            missingModelsJob?.cancel()
            recomputeJob?.cancel()
            val nowMillis = System.currentTimeMillis()
            val imperialComp = DebugDemoSeeding.buildImperialStressComparison(nowMillis)
            val imperialCity = imperialComp.city
            val clampedScrub = config.scrubHourIndex?.coerceIn(0, (imperialComp.hourly.size - 1).coerceAtLeast(0))
            val seedImperialRadar = config.targetTab == SkysplitTab.RADAR
            val seededRadarState = if (seedImperialRadar) {
                radarRefreshJob?.cancel()
                radarManifestFetchedAtMillis = nowMillis
                val radar = DebugDemoSeeding.buildImperialRadarState(
                    nowMillis = nowMillis,
                    stormBearingDeg = config.stormBearingDeg ?: 55.0,
                )
                seedDemoRadarEchoTiles(radar)
                radar
            } else {
                null
            }
            val demoCities = if (seedImperialRadar) {
                listOf(imperialCity, DebugDemoSeeding.ROCHESTER_MN, DebugDemoSeeding.DULUTH_MN)
            } else {
                listOf(imperialCity)
            }
            val demoGlances = if (seedImperialRadar) {
                DebugDemoSeeding.buildImperialRadarGlances(nowMillis)
            } else {
                emptyMap()
            }
            _uiState.update { state ->
                state.copy(
                    settings = state.settings.copy(
                        tempUnit = TempUnit.FAHRENHEIT,
                        windUnit = WindUnit.MPH,
                        precipUnit = PrecipUnit.INCHES,
                        pressureUnit = PressureUnit.INHG,
                        clockFormat = ClockFormat.H12,
                    ),
                    activeCity = imperialCity,
                    savedCities = (demoCities + state.savedCities).distinctBy { it.id },
                    cityGlances = state.cityGlances + demoGlances,
                    isUsingCurrentLocation = false,
                    comparisonData = imperialComp,
                    isRefreshing = false,
                    errorMessage = null,
                    selectedDayIndex = 0,
                    selectedHourIndex = clampedScrub,
                    radarState = seededRadarState ?: state.radarState,
                    officialWarnings = if (config.seedOfficialAdvisory) {
                        DebugDemoSeeding.buildDemoOfficialAdvisory(nowMillis)
                    } else {
                        state.officialWarnings
                    },
                )
            }
        } else if (config.stressHero || config.cityPreset.equals("stress", ignoreCase = true)) {
            citySwitchJob?.cancel()
            forecastRefreshJob?.cancel()
            missingModelsJob?.cancel()
            recomputeJob?.cancel()
            val stressComp = DebugDemoSeeding.buildStressComparison(System.currentTimeMillis())
            val stressCity = stressComp.city
            val clampedScrub = config.scrubHourIndex?.coerceIn(0, (stressComp.hourly.size - 1).coerceAtLeast(0))
            _uiState.update { state ->
                state.copy(
                    activeCity = stressCity,
                    savedCities = (listOf(stressCity) + state.savedCities).distinctBy { it.id },
                    isUsingCurrentLocation = false,
                    comparisonData = stressComp,
                    isRefreshing = false,
                    errorMessage = null,
                    selectedDayIndex = 0,
                    selectedHourIndex = clampedScrub,
                )
            }
        } else if (config.cityPreset.equals("madrid", ignoreCase = true)) {
            val madrid = DebugDemoSeeding.MADRID
            val demoSaved = listOf(madrid, DebugDemoSeeding.LONDON, DebugDemoSeeding.TOKYO)
            val mergedSaved = (demoSaved + _uiState.value.savedCities).distinctBy { it.id }
            _uiState.update { state ->
                state.copy(savedCities = mergedSaved)
            }
            viewModelScope.launch(Dispatchers.IO) {
                appStore.updateSettings { persisted ->
                    persisted.copy(
                        savedCities = (demoSaved + persisted.savedCities).distinctBy { it.id },
                        activeCityId = madrid.id,
                        isUsingCurrentLocation = false,
                    )
                }
            }
            if (_uiState.value.activeCity?.id != madrid.id) {
                selectCity(madrid)
            }
        }

        if (config.seedAccuracy) {
            val targetCity = if (config.cityPreset.equals("madrid", ignoreCase = true)) {
                DebugDemoSeeding.MADRID
            } else {
                _uiState.value.activeCity ?: DebugDemoSeeding.MADRID
            }
            val nowMillis = System.currentTimeMillis()
            val history = DebugDemoSeeding.buildOrganicAccuracyHistory(
                cityId = targetCity.id,
                nowMillis = nowMillis,
                includeAemet = AemetCoverage.isInSpain(targetCity) && _uiState.value.syncState.hasAemetKey,
            )
            debugDemoAccuracyOverride = history
            cityMemory.updateAccuracyHistory(targetCity.id, history)
            val summary = summarizeAccuracy(
                history = history,
                cityName = targetCity.name,
                metric = _uiState.value.selectedAccuracyMetric,
                settings = _uiState.value.settings,
            )
            _uiState.update { it.copy(accuracySummary = summary) }
        } else {
            debugDemoAccuracyOverride = null
        }

        if (config.scrubHourIndex != null && !config.imperialDemo && !config.stressHero && !config.cityPreset.equals("stress", ignoreCase = true)) {
            viewModelScope.launch {
                repeat(20) {
                    if (_uiState.value.comparisonData != null) return@repeat
                    delay(250L)
                }
                val comp = _uiState.value.comparisonData ?: return@launch
                if (comp.hourly.isNotEmpty()) {
                    val idx = config.scrubHourIndex.coerceIn(0, comp.hourly.lastIndex)
                    _uiState.update { it.copy(selectedDayIndex = 0, selectedHourIndex = idx) }
                }
            }
        }

        if (config.seedTailscale) {
            val nowMillis = System.currentTimeMillis()
            val demoPeers = listOf(
                io.github.brunoalumn.skysplit.core.model.SyncPeer(
                    host = "100.64.10.2",
                    deviceName = "MacBook Pro",
                    lastSyncMillis = nowMillis - 4L * 60_000L,
                    latencyMillis = 14L,
                    lastError = null,
                ),
                io.github.brunoalumn.skysplit.core.model.SyncPeer(
                    host = "100.64.10.9",
                    deviceName = "iPad Air",
                    lastSyncMillis = nowMillis - 2L * 3_600_000L,
                    latencyMillis = null,
                    lastError = "Connection refused",
                ),
            )
            _uiState.update { state ->
                state.copy(
                    syncState = state.syncState.copy(
                        isEnabled = true,
                        isListening = true,
                        localAddress = "100.64.10.1",
                        syncApiKeys = true,
                        peers = demoPeers,
                    ),
                )
            }
        }

        if (config.aemetInvalidKey) {
            viewModelScope.launch {
                repeat(20) {
                    if (_uiState.value.comparisonData != null) return@repeat
                    delay(250L)
                }
                _uiState.update { state ->
                    val comp = state.comparisonData ?: return@update state
                    val rejectedForecast = ModelForecast(
                        model = WeatherModel.AEMET,
                        fetchedAtMillis = System.currentTimeMillis(),
                        points = emptyList(),
                        error = "Invalid AEMET API key",
                    )
                    state.copy(
                        syncState = state.syncState.copy(
                            hasAemetKey = true,
                            aemetApiKeyPreview = "eyJhbG••••rejected",
                        ),
                        comparisonData = comp.copy(
                            forecasts = comp.forecasts + (WeatherModel.AEMET to rejectedForecast),
                            failedModels = comp.failedModels + WeatherModel.AEMET,
                        ),
                    )
                }
            }
        }

        config.targetTab?.let(::selectTab)
        config.targetMetric?.let(::selectMetric)

        when (config.targetSheet?.trim()?.uppercase(Locale.ROOT)) {
            "CITY" -> openSheet(ActiveSheet.CITY)
            "MODELS" -> openSheet(ActiveSheet.MODELS)
            "SETTINGS" -> openSheet(ActiveSheet.SETTINGS)
            "SETTINGS_AEMET" -> openAemetSettings()
            "NONE" -> dismissSheet()
        }

        if (config.offlineError) {
            citySwitchJob?.cancel()
            forecastRefreshJob?.cancel()
            missingModelsJob?.cancel()
            recomputeJob?.cancel()
            radarRefreshJob?.cancel()
            citySearchJob?.cancel()
            _uiState.update { state ->
                val demoQuery = config.cityQuery?.trim().orEmpty()
                state.copy(
                    isRefreshing = false,
                    comparisonData = null,
                    errorMessage = "No internet connection. Check your network and try again.",
                    radarState = state.radarState.copy(
                        isLoading = false,
                        errorMessage = "Offline — radar tiles unavailable",
                    ),
                    citySearchQuery = if (demoQuery.isNotEmpty()) demoQuery else state.citySearchQuery,
                    citySearchResults = if (demoQuery.isNotEmpty()) emptyList() else state.citySearchResults,
                    isSearchingCities = false,
                    citySearchError = if (demoQuery.isNotEmpty()) "Offline — unable to search cities" else state.citySearchError,
                )
            }
        } else if (config.offlineCached) {
            viewModelScope.launch {
                repeat(20) {
                    if (_uiState.value.comparisonData != null) return@repeat
                    delay(250L)
                }
                _uiState.update { state ->
                    state.copy(
                        isRefreshing = false,
                        errorMessage = "Offline — showing cached forecast",
                    )
                }
            }
        } else if (config.emptyState) {
            citySwitchJob?.cancel()
            forecastRefreshJob?.cancel()
            missingModelsJob?.cancel()
            recomputeJob?.cancel()
            _uiState.update { state ->
                state.copy(
                    activeCity = null,
                    isRefreshing = false,
                    comparisonData = null,
                    errorMessage = null,
                    accuracySummary = null,
                )
            }
        } else if (!config.cityQuery.isNullOrBlank()) {
            updateCitySearchQuery(config.cityQuery)
        }

        if (config.renderShareCards) {
            viewModelScope.launch(Dispatchers.IO) {
                repeat(30) {
                    if (_uiState.value.comparisonData != null) return@repeat
                    delay(250L)
                }
                val state = _uiState.value
                val comp = state.comparisonData ?: return@launch
                val use24Hour = Formatters.uses24HourClock(state.settings.clockFormat, systemIs24Hour = true)
                val outDir = java.io.File(appContext.cacheDir, "shares").apply { mkdirs() }
                for ((name, dark) in listOf("demo-share-light.png" to false, "demo-share-dark.png" to true)) {
                    val bmp = io.github.brunoalumn.skysplit.ui.models.ShareCardRenderer.renderBitmap(
                        context = appContext,
                        comparison = comp,
                        metric = state.selectedMetric,
                        selectedDayIndex = state.selectedDayIndex,
                        settings = state.settings,
                        isDark = dark,
                        use24Hour = use24Hour,
                    )
                    java.io.FileOutputStream(java.io.File(outDir, name)).use { out ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
                    }
                    bmp.recycle()
                }
                if (config.imperialDemo) {
                    for ((name, dark) in listOf(
                        "demo-share-imperial-light.png" to false,
                        "demo-share-imperial-dark.png" to true,
                    )) {
                        val bmp = io.github.brunoalumn.skysplit.ui.models.ShareCardRenderer.renderBitmap(
                            context = appContext,
                            comparison = comp,
                            metric = state.selectedMetric,
                            selectedDayIndex = state.selectedDayIndex,
                            settings = state.settings,
                            isDark = dark,
                            use24Hour = false,
                        )
                        java.io.FileOutputStream(java.io.File(outDir, name)).use { out ->
                            bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
                        }
                        bmp.recycle()
                    }
                }
                val stressComp = DebugDemoSeeding.buildStressComparison(System.currentTimeMillis())
                val celsiusSettings = AppSettings(
                    tempUnit = TempUnit.CELSIUS,
                    windUnit = WindUnit.KMH,
                    precipUnit = PrecipUnit.MM,
                    pressureUnit = PressureUnit.HPA,
                    clockFormat = ClockFormat.H24,
                )
                for ((name, dark) in listOf(
                    "demo-share-stress-light.png" to false,
                    "demo-share-stress-dark.png" to true,
                )) {
                    val bmp = io.github.brunoalumn.skysplit.ui.models.ShareCardRenderer.renderBitmap(
                        context = appContext,
                        comparison = stressComp,
                        metric = MetricKind.TEMP,
                        selectedDayIndex = 0,
                        settings = celsiusSettings,
                        isDark = dark,
                        use24Hour = true,
                    )
                    java.io.FileOutputStream(java.io.File(outDir, name)).use { out ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
                    }
                    bmp.recycle()
                }
            }
        }

        if (config.renderWidgets) {
            viewModelScope.launch(Dispatchers.IO) {
                repeat(40) {
                    if (_uiState.value.comparisonData != null) return@repeat
                    delay(250L)
                }
                val state = _uiState.value
                val comp = state.comparisonData ?: return@launch
                val city = state.activeCity ?: comp.city
                val now = System.currentTimeMillis()
                val outDir = java.io.File(appContext.cacheDir, "shares").apply { mkdirs() }
                val consensusModel = io.github.brunoalumn.skysplit.widget.ConsensusWidgetFormatter.format(
                    city = city,
                    comparison = comp,
                    settings = state.settings,
                    nowMillis = now,
                )
                val sparklineModel = io.github.brunoalumn.skysplit.widget.SparklineWidgetFormatter.format(
                    city = city,
                    comparison = comp,
                    settings = state.settings,
                    horizon = io.github.brunoalumn.skysplit.widget.WidgetHorizon.H12,
                    nowMillis = now,
                    systemIs24Hour = true,
                )
                val consensusProvider = io.github.brunoalumn.skysplit.widget.ConsensusWidgetProvider()
                val sparklineProvider = io.github.brunoalumn.skysplit.widget.SparklineWidgetProvider()

                val density = appContext.resources.displayMetrics.density
                fun optsFor(wDp: Int, hDp: Int): android.os.Bundle = android.os.Bundle().apply {
                    putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, wDp)
                    putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, wDp)
                    putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, hDp)
                    putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, hDp)
                }
                val compactW = 264
                val compactH = 118
                val wideW = 332
                val wideH = 166
                val tight2x2W = 140
                val tight2x2H = 120
                val tight4x2W = 280
                val tight4x2H = 120
                val compactOpts = optsFor(compactW, compactH)
                val wideOpts = optsFor(wideW, wideH)
                val tight2x2Opts = optsFor(tight2x2W, tight2x2H)
                val tight4x2Opts = optsFor(tight4x2W, tight4x2H)

                for ((suffix, mode) in listOf("light" to ThemeMode.LIGHT, "dark" to ThemeMode.DARK)) {
                    val isDarkMode = mode == ThemeMode.DARK
                    fun makeThemedContext(scale: Float): android.content.Context {
                        val themedConfig = android.content.res.Configuration(appContext.resources.configuration).apply {
                            fontScale = scale
                            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                                if (isDarkMode) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
                        }
                        return appContext.createConfigurationContext(themedConfig)
                    }
                    val themedContext = makeThemedContext(1.0f)
                    val themedContext2x = makeThemedContext(2.0f)

                    val consensusRv = consensusProvider.buildRemoteViews(
                        context = themedContext,
                        appWidgetId = 9001,
                        model = consensusModel,
                        themeMode = mode,
                        options = compactOpts,
                    )
                    val sparklineRv = sparklineProvider.buildRemoteViews(
                        context = themedContext,
                        appWidgetId = 9002,
                        model = sparklineModel,
                        themeMode = mode,
                        options = wideOpts,
                    )
                    val tightConsensus2x2Rv = consensusProvider.buildRemoteViews(
                        context = themedContext2x,
                        appWidgetId = 9003,
                        model = consensusModel,
                        themeMode = mode,
                        options = tight2x2Opts,
                    )
                    val tightConsensus4x2Rv = consensusProvider.buildRemoteViews(
                        context = themedContext2x,
                        appWidgetId = 9004,
                        model = consensusModel,
                        themeMode = mode,
                        options = tight4x2Opts,
                    )
                    val tightSparkline2x2Rv = sparklineProvider.buildRemoteViews(
                        context = themedContext2x,
                        appWidgetId = 9005,
                        model = sparklineModel,
                        themeMode = mode,
                        options = tight2x2Opts,
                    )
                    val tightSparkline4x2Rv = sparklineProvider.buildRemoteViews(
                        context = themedContext2x,
                        appWidgetId = 9006,
                        model = sparklineModel,
                        themeMode = mode,
                        options = tight4x2Opts,
                    )

                    val rendered = withContext(Dispatchers.Main) {
                        fun renderRv(
                            ctx: android.content.Context,
                            rv: android.widget.RemoteViews,
                            wDp: Int,
                            hDp: Int,
                        ): Bitmap {
                            val wPx = (wDp * density).toInt().coerceAtLeast(1)
                            val hPx = (hDp * density).toInt().coerceAtLeast(1)
                            val container = android.widget.FrameLayout(ctx)
                            val view = rv.apply(ctx, container)
                            view.measure(
                                android.view.View.MeasureSpec.makeMeasureSpec(wPx, android.view.View.MeasureSpec.EXACTLY),
                                android.view.View.MeasureSpec.makeMeasureSpec(hPx, android.view.View.MeasureSpec.EXACTLY),
                            )
                            view.layout(0, 0, wPx, hPx)
                            val bmp = androidx.core.graphics.createBitmap(wPx, hPx)
                            val canvas = android.graphics.Canvas(bmp)
                            view.draw(canvas)
                            return bmp
                        }
                        listOf(
                            renderRv(themedContext, consensusRv, compactW, compactH),
                            renderRv(themedContext, sparklineRv, wideW, wideH),
                            renderRv(themedContext2x, tightConsensus2x2Rv, tight2x2W, tight2x2H),
                            renderRv(themedContext2x, tightConsensus4x2Rv, tight4x2W, tight4x2H),
                            renderRv(themedContext2x, tightSparkline2x2Rv, tight2x2W, tight2x2H),
                            renderRv(themedContext2x, tightSparkline4x2Rv, tight4x2W, tight4x2H),
                        )
                    }
                    val compactBmp = rendered[0]
                    val wideBmp = rendered[1]
                    val tightC2x2Bmp = rendered[2]
                    val tightC4x2Bmp = rendered[3]
                    val tightS2x2Bmp = rendered[4]
                    val tightS4x2Bmp = rendered[5]

                    val padPx = (24 * density).toInt()
                    val gapPx = (20 * density).toInt()
                    val sheetW = wideBmp.width + padPx * 2
                    val sheetH = compactBmp.height + wideBmp.height + padPx * 2 + gapPx
                    val sheetBmp = androidx.core.graphics.createBitmap(sheetW, sheetH)
                    val sheetCanvas = android.graphics.Canvas(sheetBmp)
                    sheetCanvas.drawColor(if (isDarkMode) 0xFF14171C.toInt() else 0xFFE9ECF0.toInt())
                    sheetCanvas.drawBitmap(compactBmp, padPx.toFloat(), padPx.toFloat(), null)
                    sheetCanvas.drawBitmap(wideBmp, padPx.toFloat(), (padPx + compactBmp.height + gapPx).toFloat(), null)

                    // Tight-cell 2x font-scale verification sheet: top row = 2x2 Consensus + 2x2 Sparkline;
                    // middle row = 4x2 Consensus; bottom row = 4x2 Sparkline.
                    val tightRow1W = tightC2x2Bmp.width + gapPx + tightS2x2Bmp.width
                    val tightContentW = maxOf(tightRow1W, tightC4x2Bmp.width, tightS4x2Bmp.width)
                    val tightSheetW = tightContentW + padPx * 2
                    val tightSheetH = padPx * 2 +
                        maxOf(tightC2x2Bmp.height, tightS2x2Bmp.height) +
                        gapPx + tightC4x2Bmp.height +
                        gapPx + tightS4x2Bmp.height
                    val tightSheetBmp = androidx.core.graphics.createBitmap(tightSheetW, tightSheetH)
                    val tightCanvas = android.graphics.Canvas(tightSheetBmp)
                    tightCanvas.drawColor(if (isDarkMode) 0xFF14171C.toInt() else 0xFFE9ECF0.toInt())
                    var curY = padPx.toFloat()
                    tightCanvas.drawBitmap(tightC2x2Bmp, padPx.toFloat(), curY, null)
                    tightCanvas.drawBitmap(tightS2x2Bmp, (padPx + tightC2x2Bmp.width + gapPx).toFloat(), curY, null)
                    curY += maxOf(tightC2x2Bmp.height, tightS2x2Bmp.height) + gapPx
                    tightCanvas.drawBitmap(tightC4x2Bmp, padPx.toFloat(), curY, null)
                    curY += tightC4x2Bmp.height + gapPx
                    tightCanvas.drawBitmap(tightS4x2Bmp, padPx.toFloat(), curY, null)

                    for ((fileName, bmp) in listOf(
                        "demo-widget-consensus-$suffix.png" to compactBmp,
                        "demo-widget-sparkline-$suffix.png" to wideBmp,
                        "demo-widgets-$suffix.png" to sheetBmp,
                        "demo-widget-2x2-consensus-2x-$suffix.png" to tightC2x2Bmp,
                        "demo-widget-4x2-consensus-2x-$suffix.png" to tightC4x2Bmp,
                        "demo-widget-2x2-sparkline-2x-$suffix.png" to tightS2x2Bmp,
                        "demo-widget-4x2-sparkline-2x-$suffix.png" to tightS4x2Bmp,
                        "demo-widgets-tight-2x-$suffix.png" to tightSheetBmp,
                    )) {
                        java.io.FileOutputStream(java.io.File(outDir, fileName)).use { out ->
                            bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
                        }
                        bmp.recycle()
                    }
                }
            }
        }
    }

    // MARK: - Forecast & Comparison

    override fun refresh() = refreshAll(force = true)

    private fun refreshAll(force: Boolean) {
        val city = _uiState.value.activeCity ?: LocationProvider.defaultCityForTimeZone()
        val gen = citySwitchGuard.currentGeneration()
        refreshForecasts(city = city, force = force, expectedGeneration = gen)
        if (_uiState.value.settings.showAirQuality) {
            refreshAirQuality(city = city, force = force, expectedGeneration = gen)
        }
        refreshOfficialWarnings(city = city, force = force, expectedGeneration = gen)
    }

    /**
     * Called when the app comes to the screen, and at each new hour while it stays there. Without it, a process kept
     * alive in the background would show an hour that is over as "now".
     */
    internal fun onForegroundTick(nowMillis: Long = System.currentTimeMillis()) {
        if (!_uiState.value.isHydrated) return
        val freshness = ForegroundFreshness.evaluate(_uiState.value, nowMillis)
        if (freshness.hourChanged) {
            _uiState.update {
                it.copy(
                    selectedHourIndex = null,
                    selectedDayIndex = if (freshness.dayChanged) 0 else it.selectedDayIndex,
                )
            }
            persistNavState()
            // Right away and without network. Fetching, below, replaces it when it succeeds.
            recomputeFromMemory()
        }
        if (freshness.needsFetch) refreshAll(force = false)
    }

    override fun selectDay(dayIndex: Int) {
        val clamped = dayIndex.coerceAtLeast(0)
        val current = _uiState.value
        if (current.selectedDayIndex == clamped && current.selectedHourIndex == null) return
        _uiState.update { it.copy(selectedDayIndex = clamped, selectedHourIndex = null) }
        persistNavState()
    }

    override fun selectHour(hourIndex: Int?) {
        val sanitized = hourIndex?.takeIf { it >= 0 }
        if (_uiState.value.selectedHourIndex == sanitized) return
        _uiState.update { it.copy(selectedHourIndex = sanitized) }
        persistNavState()
    }

    override fun selectMetric(metric: MetricKind) {
        if (_uiState.value.selectedMetric == metric) return
        _uiState.update { state ->
            val updatedComparison = state.comparisonData?.let { comparison ->
                comparison.copy(biggestSplit = ConsensusEngine.biggestSplit(comparison, metric))
            }
            state.copy(
                selectedMetric = metric,
                comparisonData = updatedComparison,
            )
        }
        persistNavState()
    }

    override fun setMatrixStepHours(stepHours: Int) {
        val clamped = stepHours.coerceIn(1, 6)
        if (_uiState.value.matrixStepHours == clamped) return
        _uiState.update { it.copy(matrixStepHours = clamped) }
        persistNavState()
    }

    override fun selectOutdoorPreset(preset: OutdoorPreset) {
        updateSettingsState { it.copy(outdoorPreset = preset) }
        recomputeFromMemory()
    }

    override fun updateCustomOutdoorThresholds(thresholds: CustomOutdoorThresholds) {
        val normalized = thresholds.normalized()
        updateSettingsState {
            it.copy(
                outdoorPreset = OutdoorPreset.CUSTOM,
                customOutdoorThresholds = normalized,
            )
        }
        recomputeFromMemory()
    }

    override fun shareComparison() {
        val state = _uiState.value
        val comparison = state.comparisonData ?: return
        viewModelScope.launch {
            val shareText = buildShareSummaryText(comparison, state.settings)
            val shareFile = withContext(Dispatchers.IO) {
                renderShareCardPng(comparison, state.settings)
            }
            val sendIntent = if (shareFile != null && shareFile.isFile) {
                val uri = runCatching {
                    FileProvider.getUriForFile(
                        appContext,
                        "${appContext.packageName}.fileprovider",
                        shareFile,
                    )
                }.getOrNull()
                if (uri != null) {
                    Intent(Intent.ACTION_SEND).apply {
                        type = "image/png"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_TEXT, shareText)
                        clipData = ClipData.newRawUri("Skysplit forecast", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                } else {
                    plainTextShareIntent(shareText)
                }
            } else {
                plainTextShareIntent(shareText)
            }

            val chooser = Intent.createChooser(sendIntent, "Share Skysplit forecast").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (sendIntent.clipData != null) {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            try {
                appContext.startActivity(chooser)
            } catch (_: Exception) {
            }
        }
    }

    // MARK: - Cities & Location

    override fun selectCity(city: City) {
        if (!ForecastClient.isValidCoordinate(city.latitude, city.longitude)) return
        deletedCityTombstones.clear(city.id)
        val current = _uiState.value
        if (current.activeCity?.id == city.id &&
            current.isUsingCurrentLocation == city.isCurrentLocation &&
            current.comparisonData != null
        ) {
            if (current.activeSheet != ActiveSheet.NONE) {
                dismissSheet()
            }
            return
        }
        val gen = beginCitySwitch(cityId = city.id, cancelLocation = !city.isCurrentLocation)
        searchGenerationGuard.invalidate()
        citySearchJob?.cancel()
        _uiState.update {
            it.copy(
                activeCity = city,
                isUsingCurrentLocation = city.isCurrentLocation,
                activeSheet = ActiveSheet.NONE,
                citySearchQuery = "",
                citySearchResults = emptyList(),
                isSearchingCities = false,
                citySearchError = null,
                selectedDayIndex = 0,
                selectedHourIndex = null,
                comparisonData = null,
                airQuality = null,
                officialWarnings = emptyList(),
                accuracySummary = null,
                isRefreshing = true,
                errorMessage = null,
            )
        }
        persistNavState()
        citySwitchJob = viewModelScope.launch {
            appStore.updateSettings { persisted ->
                if (!isCurrentCityGeneration(gen, city.id)) {
                    persisted
                } else {
                    persisted.copy(
                        activeCityId = city.id,
                        isUsingCurrentLocation = city.isCurrentLocation,
                    )
                }
            }
            if (!isCurrentCityGeneration(gen, city.id)) return@launch
            ConsensusWidgetProvider.requestUpdate(appContext)
            switchCityAndLoad(city, gen)
        }
    }

    override fun stepCity(delta: Int) {
        val state = _uiState.value
        val switchable = CityGlanceEngine.switchableCities(
            currentLocationCity = state.currentLocationCity,
            savedCities = state.savedCities,
            activeCity = state.activeCity,
        )
        val target = CityGlanceEngine.stepCity(switchable, state.activeCity, delta) ?: return
        selectCity(target)
    }

    override fun useCurrentLocation() {
        val current = _uiState.value
        val cachedLocation = current.currentLocationCity
        if (cachedLocation != null && current.activeCity?.id != cachedLocation.id) {
            deletedCityTombstones.clear(cachedLocation.id)
            val gen = beginCitySwitch(cityId = cachedLocation.id, cancelLocation = false)
            searchGenerationGuard.invalidate()
            citySearchJob?.cancel()
            _uiState.update {
                it.copy(
                    activeCity = cachedLocation,
                    isUsingCurrentLocation = true,
                    locationPermissionDenied = false,
                    activeSheet = ActiveSheet.NONE,
                    citySearchQuery = "",
                    citySearchResults = emptyList(),
                    isSearchingCities = false,
                    citySearchError = null,
                    selectedDayIndex = 0,
                    selectedHourIndex = null,
                    comparisonData = null,
                    airQuality = null,
                    officialWarnings = emptyList(),
                    accuracySummary = null,
                    isRefreshing = true,
                    errorMessage = null,
                )
            }
            persistNavState()
            citySwitchJob = viewModelScope.launch {
                appStore.updateSettings { persisted ->
                    if (!isCurrentCityGeneration(gen, cachedLocation.id)) {
                        persisted
                    } else {
                        persisted.copy(
                            activeCityId = cachedLocation.id,
                            isUsingCurrentLocation = true,
                        )
                    }
                }
                if (!isCurrentCityGeneration(gen, cachedLocation.id)) return@launch
                ConsensusWidgetProvider.requestUpdate(appContext)
                switchCityAndLoad(cachedLocation, gen)
            }
            resolveAndApplyCurrentLocation(dismissSheet = false)
            return
        }
        _uiState.update { it.copy(locationPermissionDenied = false) }
        resolveAndApplyCurrentLocation(dismissSheet = true)
    }

    override fun addCity(city: City) {
        if (!ForecastClient.isValidCoordinate(city.latitude, city.longitude)) return
        val cleanCity = city.copy(isCurrentLocation = false)
        val (mergedSaved, resolvedCity) = mergeCityIntoSavedList(_uiState.value.savedCities, cleanCity)
        deletedCityTombstones.clear(city.id)
        deletedCityTombstones.clear(resolvedCity.id)
        val gen = beginCitySwitch(cityId = resolvedCity.id, cancelLocation = true)
        searchGenerationGuard.invalidate()
        citySearchJob?.cancel()
        _uiState.update { state ->
            state.copy(
                savedCities = mergedSaved,
                activeCity = resolvedCity,
                isUsingCurrentLocation = false,
                activeSheet = ActiveSheet.NONE,
                citySearchQuery = "",
                citySearchResults = emptyList(),
                isSearchingCities = false,
                citySearchError = null,
                selectedDayIndex = 0,
                selectedHourIndex = null,
                comparisonData = null,
                airQuality = null,
                officialWarnings = emptyList(),
                accuracySummary = null,
                isRefreshing = true,
                errorMessage = null,
            )
        }
        persistNavState()
        citySwitchJob = viewModelScope.launch {
            val persisted = appStore.updateSettings { state ->
                val (updatedList, persistedTarget) = mergeCityIntoSavedList(state.savedCities, cleanCity)
                if (!isCurrentCityGeneration(gen, resolvedCity.id)) {
                    state.copy(savedCities = updatedList)
                } else {
                    state.copy(
                        savedCities = updatedList,
                        activeCityId = persistedTarget.id,
                        isUsingCurrentLocation = false,
                    )
                }
            }
            if (!isCurrentCityGeneration(gen, resolvedCity.id)) return@launch
            updateBackgroundSchedule(persisted.savedCities, resolvedCity, persisted.settings)
            ConsensusWidgetProvider.requestUpdate(appContext)
            syncManager.scheduleAutoSync()
            scheduleBoundedCachePrune(protectedCityId = resolvedCity.id)
            switchCityAndLoad(resolvedCity, gen)
        }
    }

    override fun removeCity(city: City) {
        val before = _uiState.value
        deletedCityTombstones.markDeleted(city.id)
        cityGlancesJob?.cancel()

        val removal = CityStateReducer.resolveAfterCityRemoval(
            savedCities = before.savedCities,
            removedCityId = city.id,
            currentActiveCity = before.activeCity,
            currentLocationCity = before.currentLocationCity,
            isUsingCurrentLocation = before.isUsingCurrentLocation,
            fallbackCityProvider = { LocationProvider.defaultCityForTimeZone() },
        )

        val nextCity = removal.nextActiveCity
        val switchGen = if (removal.didSwitchActive && nextCity != null) {
            beginCitySwitch(cityId = nextCity.id, cancelLocation = !nextCity.isCurrentLocation)
        } else {
            null
        }

        _uiState.update { state ->
            val updatedSaved = state.savedCities.filterNot { it.id == city.id }
            state.copy(
                savedCities = updatedSaved,
                activeCity = if (removal.didSwitchActive) nextCity else state.activeCity,
                isUsingCurrentLocation = if (removal.didSwitchActive) removal.nextIsUsingCurrentLocation else state.isUsingCurrentLocation,
                cityGlances = state.cityGlances - city.id,
                selectedDayIndex = if (removal.didSwitchActive) 0 else state.selectedDayIndex,
                selectedHourIndex = if (removal.didSwitchActive) null else state.selectedHourIndex,
                isRefreshing = if (removal.didSwitchActive) true else state.isRefreshing,
                errorMessage = if (removal.didSwitchActive) null else state.errorMessage,
                comparisonData = if (removal.didSwitchActive) null else state.comparisonData,
                airQuality = if (removal.didSwitchActive) null else state.airQuality,
                officialWarnings = if (removal.didSwitchActive) emptyList() else state.officialWarnings,
                accuracySummary = if (removal.didSwitchActive) null else state.accuracySummary,
            )
        }
        if (removal.didSwitchActive) {
            persistNavState()
        }

        viewModelScope.launch {
            val persisted = appStore.updateSettings { state ->
                if (!deletedCityTombstones.contains(city.id)) {
                    return@updateSettings state
                }
                val remaining = state.savedCities.filterNot { it.id == city.id }
                val removingPersistedActive = state.activeCityId == city.id && !state.isUsingCurrentLocation
                if (removingPersistedActive) {
                    val nextPersistedCity = remaining.firstOrNull() ?: state.currentLocationCity
                    state.copy(
                        savedCities = remaining,
                        activeCityId = nextPersistedCity?.id,
                        isUsingCurrentLocation = nextPersistedCity?.isCurrentLocation == true,
                    )
                } else {
                    state.copy(savedCities = remaining)
                }
            }
            if (deletedCityTombstones.contains(city.id)) {
                appStore.deleteForecastCache(city.id)
                appStore.deleteAirQualityCache(city.id)
                appStore.deleteOfficialWarningsCache(city.id)
                appStore.deleteAccuracyHistory(city.id)
            }

            val currentActive = _uiState.value.activeCity
            updateBackgroundSchedule(persisted.savedCities, currentActive, persisted.settings)
            syncManager.scheduleAutoSync()
            scheduleBoundedCachePrune(protectedCityId = currentActive?.id)
            if (removal.didSwitchActive && nextCity != null && switchGen != null && isCurrentCityGeneration(switchGen, nextCity.id)) {
                ConsensusWidgetProvider.requestUpdate(appContext)
                citySwitchJob = viewModelScope.launch {
                    switchCityAndLoad(nextCity, switchGen)
                }
            }
        }
    }

    override fun updateCitySearchQuery(query: String) {
        launchCitySearch(query = query, immediate = false)
    }

    override fun retryCitySearch() {
        val currentQuery = _uiState.value.citySearchQuery
        if (ForecastEndpoints.sanitizeGeocodingQuery(currentQuery).length < 2) return
        launchCitySearch(query = currentQuery, immediate = true)
    }

    private fun launchCitySearch(query: String, immediate: Boolean) {
        val token = searchGenerationGuard.next()
        citySearchJob?.cancel()
        val sanitized = ForecastEndpoints.sanitizeGeocodingQuery(query)
        if (sanitized.length < 2) {
            _uiState.update {
                it.copy(
                    citySearchQuery = query,
                    citySearchResults = emptyList(),
                    isSearchingCities = false,
                    citySearchError = null,
                )
            }
            persistNavState()
            return
        }
        _uiState.update {
            it.copy(
                citySearchQuery = query,
                isSearchingCities = true,
                citySearchError = null,
            )
        }
        persistNavState()
        citySearchJob = viewModelScope.launch {
            if (!immediate) {
                delay(CITY_SEARCH_DEBOUNCE_MILLIS)
            }
            if (!searchGenerationGuard.isCurrent(token)) return@launch
            try {
                val results = forecastClient.searchCities(sanitized)
                if (!searchGenerationGuard.isCurrent(token)) return@launch
                _uiState.update {
                    it.copy(
                        citySearchResults = results,
                        isSearchingCities = false,
                        citySearchError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (!searchGenerationGuard.isCurrent(token)) return@launch
                if (e is IOException) {
                    connectivityRecoveryGate.markFailure()
                }
                _uiState.update {
                    it.copy(
                        citySearchResults = emptyList(),
                        isSearchingCities = false,
                        citySearchError = classifyCitySearchError(e),
                    )
                }
            }
        }
    }

    override fun onLocationPermissionResult(granted: Boolean) {
        if (!granted) {
            locationRequestGuard.invalidate()
            locationJob?.cancel()
        }
        _uiState.update { state ->
            state.copy(
                locationPermissionDenied = !granted,
                isUsingCurrentLocation = if (!granted && state.activeCity?.isCurrentLocation != true) {
                    false
                } else {
                    state.isUsingCurrentLocation
                },
            )
        }
        if (!granted && _uiState.value.activeCity == null) {
            val fallback = LocationProvider.defaultCityForTimeZone()
            val gen = beginCitySwitch(cityId = fallback.id, cancelLocation = true)
            _uiState.update { it.copy(activeCity = fallback, isUsingCurrentLocation = false) }
            citySwitchJob = viewModelScope.launch { switchCityAndLoad(fallback, gen) }
        }
    }

    // MARK: - Weather Models

    override fun toggleModel(model: WeatherModel) {
        val current = _uiState.value.settings.enabledModels
        val next = if (model in current && current.size > 1) current - model else current + model
        if (next == current) return
        updateSettingsState { it.copy(enabledModels = next) }
        recomputeFromMemory()
        refreshCityGlancesFromCache()
        syncManager.scheduleAutoSync()

        // If a newly enabled model isn't in memory yet, fetch only eligible missing model(s).
        val city = _uiState.value.activeCity ?: return
        if (model !in next) return
        val missing = eligibleMissingModels(city, next)
        if (missing.isNotEmpty()) {
            fetchMissingModels(city, missing, expectedGeneration = citySwitchGuard.currentGeneration())
        }
    }

    override fun resetModelsToDefault() {
        val defaults = WeatherModel.defaultEnabled
        updateSettingsState { it.copy(enabledModels = defaults) }
        recomputeFromMemory()
        refreshCityGlancesFromCache()
        syncManager.scheduleAutoSync()
        val city = _uiState.value.activeCity ?: return
        val missing = eligibleMissingModels(city, defaults)
        if (missing.isNotEmpty()) {
            fetchMissingModels(city, missing, expectedGeneration = citySwitchGuard.currentGeneration())
        }
    }

    /** Drops an AEMET answer when its key was removed during the request. */
    private fun withoutRemovedAemet(
        response: Map<WeatherModel, ModelForecast>,
        requestKey: String,
    ): Map<WeatherModel, ModelForecast> =
        if (requestKey.isNotEmpty() && cachedAemetApiKey.isEmpty()) response - WeatherModel.AEMET else response

    private fun eligibleMissingModels(city: City, enabled: Set<WeatherModel>): Set<WeatherModel> {
        return cityMemory.modelsWithoutForecast(city.id, enabled).filterTo(LinkedHashSet()) { model ->
            if (model == WeatherModel.AEMET) {
                AemetCoverage.isInSpain(city) && cachedAemetApiKey.isNotEmpty()
            } else {
                true
            }
        }
    }

    // MARK: - Radar (strictly on-demand)

    override fun refreshRadar() {
        radarRefreshJob?.cancel()
        tileCache.resetBackoff()
        radarRefreshJob = viewModelScope.launch {
            val wifiPreload = RadarPreloadPolicy.isUnmeteredWifi(appContext)
            _uiState.update {
                it.copy(
                    radarState = it.radarState.copy(
                        isLoading = true,
                        errorMessage = null,
                        isWifiPreloadEnabled = wifiPreload,
                    ),
                )
            }
            try {
                val manifest = forecastClient.fetchRadarManifest()
                val normalizedFrames = RadarMath.normalizeFrames(manifest.frames)
                radarManifestFetchedAtMillis = System.currentTimeMillis()
                lastStormTrackKey = null
                _uiState.update { state ->
                    val prevRadar = state.radarState
                    if (normalizedFrames.isEmpty()) {
                        state.copy(
                            radarState = prevRadar.copy(
                                isPlaying = if (prevRadar.frames.size < 2) false else prevRadar.isPlaying,
                                isLoading = false,
                                errorMessage = if (prevRadar.frames.isEmpty()) {
                                    "No radar frames available right now"
                                } else {
                                    "Offline · showing last loaded radar"
                                },
                                isWifiPreloadEnabled = RadarPreloadPolicy.isUnmeteredWifi(appContext),
                            ),
                        )
                    } else {
                        val nextActiveIndex = RadarMath.resolveFrameIndexAfterRefresh(
                            previousFrames = prevRadar.frames,
                            previousIndex = prevRadar.activeFrameIndex,
                            newFrames = normalizedFrames,
                            wasPlaying = prevRadar.isPlaying,
                        )
                        val keepPlaying = normalizedFrames.size >= 2 && prevRadar.isPlaying
                        state.copy(
                            radarState = prevRadar.copy(
                                host = manifest.host,
                                frames = normalizedFrames,
                                activeFrameIndex = nextActiveIndex,
                                isPlaying = keepPlaying,
                                isLoading = false,
                                errorMessage = null,
                                windSpeedMs = state.comparisonData?.current?.windSpeedMs?.median,
                                windDirectionDeg = state.comparisonData?.current?.windDirectionDeg,
                                isWifiPreloadEnabled = RadarPreloadPolicy.isUnmeteredWifi(appContext),
                                stormTrack = null,
                                radarNowcastStartMillis = null,
                                radarNowcastPeakMmH = null,
                            ),
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: CaptivePortalException) {
                connectivityRecoveryGate.markFailure()
                _uiState.update { state ->
                    state.copy(
                        radarState = state.radarState.copy(
                            isLoading = false,
                            isPlaying = if (state.radarState.frames.size < 2) false else state.radarState.isPlaying,
                            errorMessage = if (state.radarState.frames.isEmpty()) {
                                "Network sign-in required for radar"
                            } else {
                                "Network sign-in required · showing last loaded radar"
                            },
                        ),
                    )
                }
            } catch (_: Exception) {
                connectivityRecoveryGate.markFailure()
                _uiState.update { state ->
                    state.copy(
                        radarState = state.radarState.copy(
                            isLoading = false,
                            isPlaying = if (state.radarState.frames.size < 2) false else state.radarState.isPlaying,
                            errorMessage = if (state.radarState.frames.isEmpty()) {
                                "Offline or unable to load radar frames"
                            } else {
                                "Offline · showing last loaded radar"
                            },
                        ),
                    )
                }
            }
        }
    }

    override fun setRadarPlaying(playing: Boolean) {
        val radar = _uiState.value.radarState
        val effectivePlaying = playing && radar.frames.size >= 2
        if (radar.isPlaying == effectivePlaying) return
        _uiState.update { state ->
            state.copy(radarState = state.radarState.copy(isPlaying = effectivePlaying))
        }
    }

    override fun seekRadarFrame(index: Int) {
        val radar = _uiState.value.radarState
        val maxIndex = (radar.frames.size - 1).coerceAtLeast(0)
        val clamped = index.coerceIn(0, maxIndex)
        if (radar.activeFrameIndex == clamped) return
        _uiState.update { state ->
            state.copy(radarState = state.radarState.copy(activeFrameIndex = clamped))
        }
    }

    override fun cycleRadarSpeed() {
        val nextSpeed = if (_uiState.value.radarState.playbackSpeed >= 2) 1 else 2
        _uiState.update { state ->
            state.copy(radarState = state.radarState.copy(playbackSpeed = nextSpeed))
        }
        updateSettingsState { it.copy(radarPlaybackSpeed = nextSpeed) }
    }

    override fun toggleRadarWindOverlay() {
        val nextOverlay = !_uiState.value.radarState.showWindOverlay
        _uiState.update { state ->
            state.copy(radarState = state.radarState.copy(showWindOverlay = nextOverlay))
        }
        updateSettingsState { it.copy(radarWindOverlay = nextOverlay) }
    }

    override fun toggleRadarRangeRings() {
        val nextRings = !_uiState.value.radarState.showRangeRings
        _uiState.update { state ->
            state.copy(radarState = state.radarState.copy(showRangeRings = nextRings))
        }
        updateSettingsState { it.copy(radarRangeRings = nextRings) }
    }

    override fun toggleRadarCityPins() {
        val nextPins = !_uiState.value.radarState.showCityPins
        _uiState.update { state ->
            state.copy(radarState = state.radarState.copy(showCityPins = nextPins))
        }
        updateSettingsState { it.copy(radarCityPins = nextPins) }
        if (nextPins) {
            refreshCityGlancesFromCache()
        }
    }

    override fun getCachedRadarTile(url: String): Bitmap? = tileCache.getCached(url)

    override fun requestRadarTiles(urls: List<String>, optionalUrls: List<String>) {
        if (urls.isEmpty() && optionalUrls.isEmpty()) {
            tileVersionBumpJob?.cancel()
            tileCache.cancelPendingLoads()
            return
        }
        val allowWifiPreload = RadarPreloadPolicy.isUnmeteredWifi(appContext)
        if (_uiState.value.radarState.isWifiPreloadEnabled != allowWifiPreload) {
            _uiState.update { state ->
                state.copy(radarState = state.radarState.copy(isWifiPreloadEnabled = allowWifiPreload))
            }
        }
        val gatedOptional = if (allowWifiPreload) {
            optionalUrls
        } else {
            // Never preload adjacent radar animation frames on cellular/metered connections.
            optionalUrls.filter { TileDiskStore.isOsmTile(it) }
        }
        tileCache.requestTiles(
            scope = viewModelScope,
            visibleUrls = urls,
            optionalUrls = gatedOptional,
            onTileLoaded = ::scheduleTileVersionBump,
        )
    }

    // MARK: - Accuracy

    override fun selectAccuracyMetric(metric: AccuracyMetric) {
        val state = _uiState.value
        if (state.selectedAccuracyMetric == metric) return
        val city = state.activeCity
        val cityName = city?.name.orEmpty()
        val summary = summarizeAccuracy(cityMemory.accuracyFor(city?.id), cityName, metric, state.settings)
        _uiState.update {
            it.copy(
                selectedAccuracyMetric = metric,
                accuracySummary = summary,
            )
        }
        persistNavState()
    }

    override fun verifyAccuracyNow() {
        val city = _uiState.value.activeCity ?: return
        val gen = citySwitchGuard.currentGeneration()
        val baselineForecasts = cityMemory.forecastsFor(city.id)
        accuracyVerifyJob?.cancel()
        accuracyVerifyJob = viewModelScope.launch {
            try {
                val nowMillis = System.currentTimeMillis()
                val observations = forecastClient.fetchObservations(city.latitude, city.longitude)
                if (!isCurrentCityGeneration(gen, city.id)) return@launch
                val verified = appStore.updateAccuracyHistory(city.id) { current ->
                    var history = current
                    val latestForecasts = cityMemory.forecastsFor(city.id).ifEmpty { baselineForecasts }
                    if (latestForecasts.isNotEmpty() && isCurrentCityGeneration(gen, city.id)) {
                        history = AccuracyEngine.capture(history, latestForecasts, nowMillis)
                    }
                    AccuracyEngine.verify(history, observations, nowMillis)
                }
                if (!isCurrentCityGeneration(gen, city.id)) return@launch

                cityMemory.updateAccuracyHistory(city.id, verified)
                val currentState = _uiState.value
                val summary = withContext(Dispatchers.Default) {
                    summarizeAccuracy(
                        history = verified,
                        cityName = city.name,
                        metric = currentState.selectedAccuracyMetric,
                        settings = currentState.settings,
                    )
                }
                if (!isCurrentCityGeneration(gen, city.id)) return@launch
                _uiState.update { it.copy(accuracySummary = summary) }
                if (_uiState.value.settings.weightConsensusByAccuracy) {
                    recomputeFromMemory()
                }
                syncManager.scheduleAccuracySync()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Keep existing summary visible on transient network failure.
            }
        }
    }

    override fun exportAccuracy(format: AccuracyExportFormat) {
        val state = _uiState.value
        val summary = state.accuracySummary ?: return
        val city = state.activeCity
        val history = cityMemory.accuracyFor(city?.id)
        val selectedMetric = state.selectedAccuracyMetric
        val nowMillis = System.currentTimeMillis()

        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val content = when (format) {
                        AccuracyExportFormat.CSV -> AccuracyExporter.exportCsv(
                            city = city,
                            summary = summary,
                            history = history,
                        )
                        AccuracyExportFormat.JSON -> AccuracyExporter.exportJson(
                            city = city,
                            summary = summary,
                            history = history,
                            selectedMetric = selectedMetric,
                            exportedAtMillis = nowMillis,
                        )
                    }
                    val shareDir = File(appContext.cacheDir, "shares").apply { mkdirs() }
                    pruneShareDirectory(shareDir, nowMillis)
                    val filename = AccuracyExporter.suggestedFilename(
                        cityName = city?.name?.ifBlank { summary.cityName } ?: summary.cityName,
                        format = format,
                        exportedAtMillis = nowMillis,
                    )
                    val outFile = File(shareDir, filename)
                    outFile.writeText(content, Charsets.UTF_8)
                    val uri = FileProvider.getUriForFile(
                        appContext,
                        "${appContext.packageName}.fileprovider",
                        outFile,
                    )
                    Triple(uri, filename, content)
                }.getOrNull()
            } ?: return@launch

            val (uri, filename, _) = result
            val clip = ClipData.newRawUri(filename, uri)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = format.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, filename)
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(
                sendIntent,
                "Export accuracy (${format.label})",
            ).apply {
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                appContext.startActivity(chooser)
            } catch (_: Exception) {
                // Ignore if no share target is available.
            }
        }
    }

    // MARK: - Settings

    override fun setTempUnit(unit: TempUnit) {
        updateSettingsState { it.copy(tempUnit = unit) }
        refreshAccuracySummaryFormatting()
        syncManager.scheduleAutoSync()
    }

    override fun setWindUnit(unit: WindUnit) {
        updateSettingsState { it.copy(windUnit = unit) }
        refreshAccuracySummaryFormatting()
        syncManager.scheduleAutoSync()
    }

    override fun setPrecipUnit(unit: PrecipUnit) {
        updateSettingsState { it.copy(precipUnit = unit) }
        syncManager.scheduleAutoSync()
    }

    override fun setPressureUnit(unit: PressureUnit) {
        updateSettingsState { it.copy(pressureUnit = unit) }
    }

    override fun setClockFormat(format: ClockFormat) {
        updateSettingsState { it.copy(clockFormat = format) }
        recomputeFromMemory()
        syncManager.scheduleAutoSync()
    }

    override fun setThemeMode(mode: ThemeMode) {
        updateSettingsState { it.copy(themeMode = mode) }
    }

    override fun setDivergenceAlerts(enabled: Boolean) {
        updateSettingsState { it.copy(divergenceAlertsEnabled = enabled) }
        val state = _uiState.value
        updateBackgroundSchedule(state.savedCities, state.activeCity, state.settings.copy(divergenceAlertsEnabled = enabled))
    }

    override fun setDivergenceStrict(strict: Boolean) {
        updateSettingsState {
            it.copy(
                divergenceStrictMode = strict,
                alertRainThresholdMm = if (strict) 6.0 else 3.0,
                alertTempSpreadC = if (strict) 7.0 else 5.0,
            )
        }
    }

    override fun setRainStartingAlerts(enabled: Boolean) {
        updateSettingsState { it.copy(rainStartingAlertsEnabled = enabled) }
    }

    override fun setSevereWeatherAlerts(enabled: Boolean) {
        updateSettingsState { it.copy(severeWeatherAlertsEnabled = enabled) }
    }

    override fun setAlertRainThresholdMm(thresholdMm: Double) {
        val clamped = thresholdMm.coerceIn(0.5, 25.0)
        updateSettingsState {
            it.copy(
                alertRainThresholdMm = clamped,
                divergenceStrictMode = clamped >= 6.0 && it.alertTempSpreadC >= 7.0,
            )
        }
    }

    override fun setAlertTempSpreadC(thresholdC: Double) {
        val clamped = thresholdC.coerceIn(1.5, 15.0)
        updateSettingsState {
            it.copy(
                alertTempSpreadC = clamped,
                divergenceStrictMode = it.alertRainThresholdMm >= 6.0 && clamped >= 7.0,
            )
        }
    }

    override fun setQuietHoursEnabled(enabled: Boolean) {
        updateSettingsState { it.copy(quietHoursEnabled = enabled) }
    }

    override fun setQuietHoursWindow(startHour: Int, endHour: Int) {
        val normStart = ((startHour % 24) + 24) % 24
        val normEnd = ((endHour % 24) + 24) % 24
        updateSettingsState {
            it.copy(
                quietHoursStartHour = normStart,
                quietHoursEndHour = normEnd,
            )
        }
    }

    override fun setWeightConsensusByAccuracy(enabled: Boolean) {
        updateSettingsState { it.copy(weightConsensusByAccuracy = enabled) }
        recomputeFromMemory()
    }

    override fun setShowAirQuality(enabled: Boolean) {
        updateSettingsState { it.copy(showAirQuality = enabled) }
        if (!enabled) {
            airQualityJob?.cancel()
            _uiState.update { it.copy(airQuality = null) }
        } else {
            val city = _uiState.value.activeCity ?: return
            refreshAirQuality(city = city, force = false, expectedGeneration = citySwitchGuard.currentGeneration())
        }
    }

    override fun setAqiScale(scale: AqiScale) {
        updateSettingsState { it.copy(aqiScale = scale) }
    }

    override fun setAutoCheckUpdates(enabled: Boolean) {
        updateSettingsState { it.copy(autoCheckUpdates = enabled) }
    }

    override fun refreshCacheDiagnostics() {
        diagnosticsJob?.cancel()
        val expectedGen = citySwitchGuard.currentGeneration()
        diagnosticsJob = viewModelScope.launch {
            val state = _uiState.value
            val nowMillis = System.currentTimeMillis()
            val activeCity = state.activeCity
            val enabledModels = WeatherModel.entries.filter { model ->
                if (model !in state.settings.enabledModels) return@filter false
                if (model == WeatherModel.AEMET) {
                    activeCity != null && AemetCoverage.isInSpain(activeCity) && cachedAemetApiKey.isNotEmpty()
                } else {
                    true
                }
            }
            val forecastsSnapshot = cityMemory.forecastsFor(activeCity?.id)
            val failureSnapshot = cityMemory.failuresFor(activeCity?.id)
            val knownSecrets = knownSecretsForRedaction()
            val warningsFetchedAt = cityMemory.warningsFetchedAtFor(activeCity?.id)
            val aqFetchedAt = state.airQuality?.fetchedAtMillis
            val aqEnabled = state.settings.showAirQuality
            val cityName = activeCity?.name.orEmpty()

            val (diskStats, tileStats) = withContext(Dispatchers.IO) {
                appStore.readDiskCacheStats() to tileCache.diskStats()
            }
            if (activeCity != null && !isCurrentCityGeneration(expectedGen, activeCity.id)) {
                return@launch
            }
            val modelEntries = enabledModels.map { model ->
                val f = forecastsSnapshot[model]
                val sanitizedFailure = (failureSnapshot[model] ?: f?.error)?.let {
                    SecretRedactor.sanitizeErrorMessage(it, fallback = "Unavailable", knownSecrets = knownSecrets)
                }
                when {
                    f == null -> ModelFreshnessEntry(
                        model = model,
                        status = ModelFreshnessStatus.MISSING,
                        error = sanitizedFailure,
                    )
                    f.error != null -> ModelFreshnessEntry(
                        model = model,
                        status = ModelFreshnessStatus.FAILED,
                        fetchedAtMillis = f.fetchedAtMillis.takeIf { it > 0L },
                        pointCount = f.points.size,
                        error = sanitizedFailure,
                    )
                    f.points.isEmpty() -> ModelFreshnessEntry(
                        model = model,
                        status = ModelFreshnessStatus.MISSING,
                        fetchedAtMillis = f.fetchedAtMillis.takeIf { it > 0L },
                        error = sanitizedFailure,
                    )
                    else -> {
                        val age = nowMillis - f.fetchedAtMillis
                        val fresh = age in 0L..AppStore.FRESH_CACHE_AGE_MILLIS && sanitizedFailure == null
                        ModelFreshnessEntry(
                            model = model,
                            status = if (fresh) ModelFreshnessStatus.FRESH else ModelFreshnessStatus.STALE,
                            fetchedAtMillis = f.fetchedAtMillis,
                            pointCount = f.points.size,
                            error = sanitizedFailure,
                        )
                    }
                }
            }
            _uiState.update { current ->
                current.copy(
                    cacheDiagnostics = CacheDiagnosticsSnapshot(
                        capturedAtMillis = nowMillis,
                        activeCityName = cityName,
                        modelEntries = modelEntries,
                        airQualityFetchedAtMillis = aqFetchedAt,
                        airQualityEnabled = aqEnabled,
                        warningsFetchedAtMillis = warningsFetchedAt,
                        forecastCacheFiles = diskStats.forecastFiles,
                        forecastCacheBytes = diskStats.forecastBytes,
                        radarTileCount = tileStats.tileCount,
                        radarTileBytes = tileStats.totalBytes,
                        accuracyCacheFiles = diskStats.accuracyFiles,
                        accuracyCacheBytes = diskStats.accuracyBytes,
                    ),
                )
            }
        }
    }

    override fun clearRadarTileCache() {
        viewModelScope.launch {
            lastStormTrackKey = null
            withContext(Dispatchers.IO) {
                tileCache.clearAll()
            }
            _uiState.update { state ->
                state.copy(
                    radarState = state.radarState.copy(
                        tileVersion = state.radarState.tileVersion + 1,
                        stormTrack = null,
                        radarNowcastStartMillis = null,
                        radarNowcastPeakMmH = null,
                    ),
                )
            }
            refreshCacheDiagnostics()
        }
    }

    // MARK: - Tailscale Peer Sync

    override fun setSyncEnabled(enabled: Boolean) = syncManager.setEnabled(enabled)
    override fun setSyncPassphrase(passphrase: String) = syncManager.setPassphrase(passphrase)
    override fun generateSyncPassphrase() = syncManager.generatePassphrase()
    override fun setSyncApiKeys(enabled: Boolean) = syncManager.setSyncApiKeys(enabled)
    override fun setAemetApiKey(apiKey: String) = syncManager.setAemetApiKey(apiKey)
    override fun addSyncPeer(host: String) = syncManager.addPeer(host)
    override fun removeSyncPeer(host: String) = syncManager.removePeer(host)
    override fun pingSyncPeer(host: String) = syncManager.pingPeer(host)
    override fun syncNow() = syncManager.syncNow()
    override fun startPeerDiscovery() = syncManager.startPeerDiscovery()
    override fun stopPeerDiscovery() = syncManager.stopPeerDiscovery()

    override fun setHomeAssistantApiEnabled(enabled: Boolean) {
        updateSettingsState { it.copy(homeAssistantApiEnabled = enabled) }
        if (enabled) {
            startHomeAssistantServer()
        } else {
            stopHomeAssistantServer()
        }
    }

    // MARK: - GitHub OTA Updates

    override fun checkForUpdates() {
        viewModelScope.launch { appUpdater.checkForUpdates(manual = true) }
    }

    override fun downloadUpdate() {
        viewModelScope.launch { appUpdater.downloadUpdate() }
    }

    override fun installReadyUpdate() {
        appUpdater.installReadyUpdate()
    }

    override fun onCleared() {
        connectivityRecoveryJob?.cancel()
        cachePruneJob?.cancel()
        unregisterConnectivityRecoveryCallback()
        appContext.unregisterComponentCallbacks(memoryTrimCallbacks)
        stopHomeAssistantServer()
        syncManager.close()
        tileCache.cancelPendingLoads()
        tileCache.clearMemory()
    }

    // MARK: - Internal orchestration

    private fun registerConnectivityRecoveryCallback() {
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val caps = try {
                        cm.getNetworkCapabilities(network)
                    } catch (_: Exception) {
                        null
                    }
                    if (caps != null) {
                        handleNetworkCapabilities(caps)
                    }
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    handleNetworkCapabilities(networkCapabilities)
                }

                override fun onLost(network: Network) {
                    if (connectivityRecoveryGate.onNetworkLost() == ConnectivityRecoveryAction.CANCEL_PENDING) {
                        connectivityRecoveryJob?.cancel()
                    }
                }
            }
            cm.registerDefaultNetworkCallback(callback)
            connectivityManager = cm
            networkCallback = callback
        } catch (_: Exception) {
        }
    }

    private fun handleNetworkCapabilities(caps: NetworkCapabilities) {
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val targets = ConnectivityRecoveryGate.evaluateTargets(
            state = _uiState.value,
            hasPendingFailure = connectivityRecoveryGate.hasPendingFailure(),
            nowMillis = System.currentTimeMillis(),
        )
        when (connectivityRecoveryGate.onCapabilitiesChanged(hasInternet, isValidated, targets.any)) {
            ConnectivityRecoveryAction.CANCEL_PENDING -> connectivityRecoveryJob?.cancel()
            ConnectivityRecoveryAction.SCHEDULE_DEBOUNCED -> scheduleDebouncedConnectivityRecovery()
            ConnectivityRecoveryAction.NONE -> Unit
        }
    }

    private fun unregisterConnectivityRecoveryCallback() {
        val cm = connectivityManager
        val cb = networkCallback
        connectivityManager = null
        networkCallback = null
        if (cm != null && cb != null) {
            try {
                cm.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
    }

    private fun scheduleDebouncedConnectivityRecovery() {
        connectivityRecoveryJob?.cancel()
        connectivityRecoveryJob = viewModelScope.launch {
            delay(CONNECTIVITY_SETTLE_DEBOUNCE_MILLIS)
            val nowMillis = System.currentTimeMillis()
            val current = _uiState.value
            val targets = ConnectivityRecoveryGate.evaluateTargets(
                state = current,
                hasPendingFailure = connectivityRecoveryGate.hasPendingFailure(),
                nowMillis = nowMillis,
            )
            val isAlreadyBusy = current.isRefreshing && !targets.refreshRadar && !targets.retryCitySearch
            if (!connectivityRecoveryGate.tryBeginRecovery(nowMillis, isAlreadyBusy, targets.any)) {
                return@launch
            }

            tileCache.resetBackoff()
            val city = current.activeCity
            if (targets.refreshForecasts && city != null) {
                val gen = citySwitchGuard.currentGeneration()
                refreshForecasts(city = city, force = false, expectedGeneration = gen)
                if (current.settings.showAirQuality) {
                    refreshAirQuality(city = city, force = false, expectedGeneration = gen)
                }
                refreshOfficialWarnings(city = city, force = false, expectedGeneration = gen)
            }
            if (targets.refreshRadar) {
                refreshRadar()
            }
            if (targets.retryCitySearch) {
                retryCitySearch()
            }
        }
    }

    private fun knownSecretsForRedaction(): List<String> {
        val secrets = ArrayList<String>(2)
        cachedAemetApiKey.takeIf { it.isNotBlank() }?.let(secrets::add)
        _uiState.value.syncState.passphrase.takeIf { it.isNotBlank() }?.let(secrets::add)
        return secrets
    }

    private fun beginCitySwitch(cityId: String, cancelLocation: Boolean): Long {
        val nextGen = citySwitchGuard.advance(cityId)
        citySwitchJob?.cancel()
        forecastRefreshJob?.cancel()
        missingModelsJob?.cancel()
        recomputeJob?.cancel()
        airQualityJob?.cancel()
        officialWarningsJob?.cancel()
        accuracyVerifyJob?.cancel()
        tileVersionBumpJob?.cancel()
        diagnosticsJob?.cancel()
        connectivityRecoveryJob?.cancel()
        if (cancelLocation) {
            locationRequestGuard.invalidate()
            locationJob?.cancel()
        }
        tileCache.cancelPendingLoads()
        lastStormTrackKey = null
        cityMemory.clearForCitySwitch(cityId)
        return nextGen
    }

    private fun isCurrentCityGeneration(generation: Long, cityId: String): Boolean =
        citySwitchGuard.isCurrent(generation, cityId) &&
            _uiState.value.activeCity?.id == cityId &&
            !deletedCityTombstones.contains(cityId)

    private suspend fun switchCityAndLoad(city: City, expectedGeneration: Long) {
        if (!isCurrentCityGeneration(expectedGeneration, city.id)) return
        val nowMillis = System.currentTimeMillis()
        val settings = _uiState.value.settings
        // Use EXTENDED_OFFLINE_CACHE_AGE_MILLIS (24h) so switching cities while offline still renders
        // stale cached data with an offline banner instead of flashing a blank error screen.
        val (cached, history, cachedAirQuality, cachedWarnings) = coroutineScope {
            val cachedDeferred = async {
                appStore.readForecastCache(
                    cityId = city.id,
                    maxAgeMillis = AppStore.EXTENDED_OFFLINE_CACHE_AGE_MILLIS,
                    nowMillis = nowMillis,
                )
            }
            val historyDeferred = async { appStore.readAccuracyHistory(city.id) }
            val aqDeferred = async {
                if (settings.showAirQuality) {
                    appStore.readAirQualityCache(city.id, nowMillis = nowMillis)
                } else {
                    null
                }
            }
            val warnDeferred = async {
                appStore.readOfficialWarningsCache(city.id, nowMillis = nowMillis)
            }
            HydrationBundle(
                forecast = cachedDeferred.await(),
                accuracy = historyDeferred.await(),
                airQuality = aqDeferred.await(),
                warnings = warnDeferred.await(),
            )
        }
        if (!isCurrentCityGeneration(expectedGeneration, city.id)) return

        val cachedMap = cached?.forecasts?.associateBy { it.model }.orEmpty()
        val selectedAccuracyMetric = _uiState.value.selectedAccuracyMetric
        val (summary, comparison, activeGlance) = withContext(Dispatchers.Default) {
            val accSummary = summarizeAccuracy(history, city.name, selectedAccuracyMetric, settings)
            val comp = if (cachedMap.isNotEmpty()) {
                computeComparison(city, cachedMap, settings, nowMillis, accuracyHistory = history)
            } else {
                null
            }
            val glance = if (cachedMap.isNotEmpty()) {
                CityGlanceEngine.computeGlance(
                    city = city,
                    forecasts = cachedMap.values,
                    enabledModels = settings.enabledModels,
                    fetchedAtMillis = cached?.fetchedAtMillis ?: 0L,
                    nowMillis = nowMillis,
                )
            } else {
                null
            }
            Triple(accSummary, comp, glance)
        }
        if (!isCurrentCityGeneration(expectedGeneration, city.id)) return

        val age = cached?.let { nowMillis - it.fetchedAtMillis } ?: Long.MAX_VALUE
        val needsAemetFetch = AemetCoverage.isInSpain(city) &&
            cachedAemetApiKey.isNotEmpty() &&
            WeatherModel.AEMET in settings.enabledModels &&
            WeatherModel.AEMET !in cachedMap
        val willRefresh = cached == null || age > AppStore.FRESH_CACHE_AGE_MILLIS || needsAemetFetch

        cityMemory.setCitySnapshot(
            cityId = city.id,
            forecastsByModel = cachedMap,
            failureReasons = emptyMap(),
            history = history,
            warningsFetchedAt = cachedWarnings?.fetchedAtMillis,
        )

        _uiState.update { state ->
            val updatedGlances = if (activeGlance != null) {
                CityStateReducer.filterGlancesForRetainedCities(
                    glances = state.cityGlances + (city.id to activeGlance),
                    savedCities = state.savedCities,
                    currentLocationCity = state.currentLocationCity,
                    activeCity = state.activeCity,
                    deletedCityIds = deletedCityTombstones.activeIds(),
                )
            } else {
                state.cityGlances
            }
            state.copy(
                comparisonData = comparison,
                // Prevent 1-frame flash of ModelsEmptyState when switching to an uncached city.
                isRefreshing = comparison == null && willRefresh,
                airQuality = cachedAirQuality,
                officialWarnings = cachedWarnings?.warnings.orEmpty(),
                accuracySummary = summary,
                cityGlances = updatedGlances,
                errorMessage = null,
                radarState = state.radarState.copy(
                    windSpeedMs = comparison?.current?.windSpeedMs?.median,
                    windDirectionDeg = comparison?.current?.windDirectionDeg,
                    stormTrack = null,
                    radarNowcastStartMillis = null,
                    radarNowcastPeakMmH = null,
                ),
            )
        }

        if (willRefresh) {
            refreshForecasts(city = city, force = false, expectedGeneration = expectedGeneration)
        }
        if (settings.showAirQuality) {
            val aqAge = cachedAirQuality?.let { nowMillis - it.fetchedAtMillis } ?: Long.MAX_VALUE
            if (cachedAirQuality == null || aqAge > AppStore.AIR_QUALITY_FRESH_AGE_MILLIS) {
                refreshAirQuality(city = city, force = false, expectedGeneration = expectedGeneration)
            }
        }
        val warnAge = cachedWarnings?.let { nowMillis - it.fetchedAtMillis } ?: Long.MAX_VALUE
        if (cachedWarnings == null || warnAge > AppStore.OFFICIAL_WARNINGS_FRESH_AGE_MILLIS) {
            refreshOfficialWarnings(city = city, force = false, expectedGeneration = expectedGeneration)
        }
    }

    private fun refreshOfficialWarnings(city: City, force: Boolean, expectedGeneration: Long) {
        officialWarningsJob?.cancel()
        officialWarningsJob = viewModelScope.launch {
            val nowMillis = System.currentTimeMillis()
            if (shouldReadAuxiliaryDiskCache(force)) {
                val cached = appStore.readOfficialWarningsCache(
                    cityId = city.id,
                    maxAgeMillis = AppStore.OFFICIAL_WARNINGS_FRESH_AGE_MILLIS,
                    nowMillis = nowMillis,
                )
                if (cached != null) {
                    if (isCurrentCityGeneration(expectedGeneration, city.id)) {
                        cityMemory.updateWarningsFetchedAt(city.id, cached.fetchedAtMillis)
                        _uiState.update { it.copy(officialWarnings = cached.warnings) }
                    }
                    return@launch
                }
            }
            val fetched = forecastClient.fetchOfficialWarnings(city, nowMillis)
            if (fetched != null && isCurrentCityGeneration(expectedGeneration, city.id)) {
                appStore.writeOfficialWarningsCache(fetched)
                if (isCurrentCityGeneration(expectedGeneration, city.id)) {
                    cityMemory.updateWarningsFetchedAt(city.id, fetched.fetchedAtMillis)
                    _uiState.update { it.copy(officialWarnings = fetched.warnings) }
                }
            }
        }
    }

    private fun refreshAirQuality(city: City, force: Boolean, expectedGeneration: Long) {
        airQualityJob?.cancel()
        airQualityJob = viewModelScope.launch {
            if (!_uiState.value.settings.showAirQuality) return@launch
            val nowMillis = System.currentTimeMillis()
            if (shouldReadAuxiliaryDiskCache(force)) {
                val cached = appStore.readAirQualityCache(
                    cityId = city.id,
                    maxAgeMillis = AppStore.AIR_QUALITY_FRESH_AGE_MILLIS,
                    nowMillis = nowMillis,
                )
                if (cached != null) {
                    if (isCurrentCityGeneration(expectedGeneration, city.id)) {
                        _uiState.update { it.copy(airQuality = cached) }
                    }
                    return@launch
                }
            }
            val fetched: AirQualityForecast? = forecastClient.fetchAirQuality(city, nowMillis)
            if (fetched != null && isCurrentCityGeneration(expectedGeneration, city.id) && _uiState.value.settings.showAirQuality) {
                appStore.writeAirQualityCache(fetched)
                if (isCurrentCityGeneration(expectedGeneration, city.id) && _uiState.value.settings.showAirQuality) {
                    _uiState.update { it.copy(airQuality = fetched) }
                }
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun refreshForecasts(city: City, force: Boolean, expectedGeneration: Long) {
        forecastRefreshJob?.cancel()
        missingModelsJob?.cancel()
        forecastRefreshJob = viewModelScope.launch {
            if (!isCurrentCityGeneration(expectedGeneration, city.id)) return@launch
            _uiState.update { it.copy(isRefreshing = true) }
            try {
                val nowMillis = System.currentTimeMillis()
                val settings = _uiState.value.settings
                val aemetApiKey = cachedAemetApiKey
                val response = forecastClient.fetchForecasts(
                    city = city,
                    models = settings.enabledModels,
                    nowMillis = nowMillis,
                    aemetApiKey = aemetApiKey,
                )

                // Discard immediately if user switched city while this fetch was in flight.
                if (!isCurrentCityGeneration(expectedGeneration, city.id)) {
                    return@launch
                }

                val fetched = withoutRemovedAemet(response, aemetApiKey)
                cityMemory.mergeLock.withLock {
                    // Merge against the latest city-scoped baseline so concurrent completions never clobber newer data.
                    val latestBaseline = cityMemory.forecastsFor(city.id)
                    val mergeResult = ForecastSwrMerger.merge(
                        baseline = latestBaseline,
                        fetched = fetched,
                        nowMillis = nowMillis,
                        knownSecrets = knownSecretsForRedaction(),
                    )
                    cityMemory.updateFailureReasons(city.id, mergeResult.failedModels)

                    // When every fetched model failed (e.g. offline / airplane mode), keep existing valid
                    // cached forecasts untouched and surface an actionable offline banner.
                    if (mergeResult.allFetchedFailed || !mergeResult.hasAnyValidData) {
                        connectivityRecoveryGate.markFailure()
                        if (isCurrentCityGeneration(expectedGeneration, city.id)) {
                            _uiState.update { state ->
                                state.copy(
                                    isRefreshing = missingModelsJob?.isActive == true,
                                    errorMessage = ForecastSwrMerger.buildOfflineOrPartialErrorMessage(
                                        result = mergeResult,
                                        hasVisibleComparison = state.comparisonData != null,
                                    ) ?: if (state.comparisonData == null) {
                                        "Could not reach weather providers. Check your connection."
                                    } else {
                                        "Offline — couldn't refresh"
                                    },
                                )
                            }
                        }
                        return@launch
                    }

                    connectivityRecoveryGate.clearFailure()
                    val merged = mergeResult.mergedForecasts
                    appStore.writeForecastCache(city.id, merged.values, mergeResult.cacheTimestampMillis)
                    if (forecastWritesSincePrune.incrementAndGet() >= CACHE_PRUNE_WRITE_INTERVAL) {
                        forecastWritesSincePrune.set(0)
                        scheduleBoundedCachePrune(protectedCityId = city.id, nowMillis = nowMillis)
                    }
                    if (!isCurrentCityGeneration(expectedGeneration, city.id)) return@launch
                    ConsensusWidgetProvider.requestUpdate(appContext)

                    val previousHistory = cityMemory.accuracyFor(city.id)
                    val finalHistory = appStore.updateAccuracyHistory(city.id) { existing ->
                        AccuracyEngine.capture(existing, merged, nowMillis)
                    }
                    if (finalHistory != previousHistory) {
                        syncManager.scheduleAccuracySync()
                    }
                    if (!isCurrentCityGeneration(expectedGeneration, city.id)) return@launch

                    val currentSettings = _uiState.value.settings
                    val selectedAccuracyMetric = _uiState.value.selectedAccuracyMetric
                    val (comparison, accuracySummary, updatedGlance) = withContext(Dispatchers.Default) {
                        // The hour may have changed since the request.
                        val shownAt = System.currentTimeMillis()
                        val comp = computeComparison(city, merged, currentSettings, shownAt, accuracyHistory = finalHistory)
                        val accSummary = summarizeAccuracy(
                            history = finalHistory,
                            cityName = city.name,
                            metric = selectedAccuracyMetric,
                            settings = currentSettings,
                        )
                        val glance = CityGlanceEngine.computeGlance(
                            city = city,
                            forecasts = merged.values,
                            enabledModels = currentSettings.enabledModels,
                            fetchedAtMillis = mergeResult.cacheTimestampMillis,
                            nowMillis = shownAt,
                        )
                        Triple(comp, accSummary, glance)
                    }
                    if (!isCurrentCityGeneration(expectedGeneration, city.id)) return@launch

                    cityMemory.updateForecasts(city.id, merged, mergeResult.failedModels)
                    cityMemory.updateAccuracyHistory(city.id, finalHistory)

                    _uiState.update { state ->
                        val nextGlances = if (updatedGlance != null) {
                            CityStateReducer.filterGlancesForRetainedCities(
                                glances = state.cityGlances + (city.id to updatedGlance),
                                savedCities = state.savedCities,
                                currentLocationCity = state.currentLocationCity,
                                activeCity = state.activeCity,
                                deletedCityIds = deletedCityTombstones.activeIds(),
                            )
                        } else {
                            state.cityGlances
                        }
                        state.copy(
                            isRefreshing = missingModelsJob?.isActive == true,
                            errorMessage = null,
                            comparisonData = comparison,
                            accuracySummary = accuracySummary,
                            cityGlances = nextGlances,
                            radarState = state.radarState.copy(
                                windSpeedMs = comparison.current?.windSpeedMs?.median,
                                windDirectionDeg = comparison.current?.windDirectionDeg,
                            ),
                        )
                    }
                    // A model was turned on or off while this was computed.
                    if (_uiState.value.settings != currentSettings) recomputeFromMemory()
                }

                // If the user enabled additional models mid-refresh, fetch only the newly missing ones.
                val newlyMissing = eligibleMissingModels(city, _uiState.value.settings.enabledModels) - fetched.keys
                if (newlyMissing.isNotEmpty() && isCurrentCityGeneration(expectedGeneration, city.id)) {
                    fetchMissingModels(city, newlyMissing, expectedGeneration = expectedGeneration)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                connectivityRecoveryGate.markFailure()
                if (isCurrentCityGeneration(expectedGeneration, city.id)) {
                    _uiState.update { state ->
                        state.copy(
                            isRefreshing = missingModelsJob?.isActive == true,
                            errorMessage = if (state.comparisonData == null) {
                                "Could not load forecast data."
                            } else {
                                "Offline — couldn't refresh"
                            },
                        )
                    }
                }
            }
        }
        clearRefreshingWhenIdle(forecastRefreshJob, expectedGeneration)
    }

    /**
     * Each job leaves the refresh indicator on while the other one runs, but the last to end can still look active
     * to the other. Completion settles it. A city switch sets the indicator itself, so older jobs leave it alone.
     */
    private fun clearRefreshingWhenIdle(job: Job?, expectedGeneration: Long) {
        job?.invokeOnCompletion {
            if (forecastRefreshJob?.isActive != true &&
                missingModelsJob?.isActive != true &&
                expectedGeneration == citySwitchGuard.currentGeneration()
            ) {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    private fun fetchMissingModels(city: City, missingModels: Set<WeatherModel>, expectedGeneration: Long) {
        missingModelsJob?.cancel()
        missingModelsJob = viewModelScope.launch {
            if (!isCurrentCityGeneration(expectedGeneration, city.id)) return@launch
            // Include all currently enabled missing models so rapid multi-toggles never drop an earlier toggle.
            val targets = eligibleMissingModels(city, _uiState.value.settings.enabledModels + missingModels)
            if (targets.isEmpty()) {
                // The job cancelled above may have left the indicator on.
                _uiState.update { it.copy(isRefreshing = forecastRefreshJob?.isActive == true) }
                return@launch
            }
            _uiState.update { it.copy(isRefreshing = true) }
            try {
                val nowMillis = System.currentTimeMillis()
                val aemetApiKey = cachedAemetApiKey
                val response = forecastClient.fetchForecasts(
                    city = city,
                    models = targets,
                    nowMillis = nowMillis,
                    aemetApiKey = aemetApiKey,
                )
                val fetched = withoutRemovedAemet(response, aemetApiKey)
                if (!isCurrentCityGeneration(expectedGeneration, city.id)) {
                    return@launch
                }
                if (fetched.isEmpty()) {
                    _uiState.update { it.copy(isRefreshing = forecastRefreshJob?.isActive == true) }
                    return@launch
                }
                cityMemory.mergeLock.withLock {
                    val latestBaseline = cityMemory.forecastsFor(city.id)
                    val mergeResult = ForecastSwrMerger.merge(
                        baseline = latestBaseline,
                        fetched = fetched,
                        nowMillis = nowMillis,
                        knownSecrets = knownSecretsForRedaction(),
                    )
                    val nextFailures = LinkedHashMap(cityMemory.failuresFor(city.id))
                    for ((model, forecast) in fetched) {
                        if (forecast.error == null && forecast.points.isNotEmpty()) {
                            nextFailures.remove(model)
                        } else {
                            mergeResult.failedModels[model]?.let { nextFailures[model] = it }
                        }
                    }
                    cityMemory.updateFailureReasons(city.id, nextFailures)
                    val enabledNow = _uiState.value.settings.enabledModels
                    // After a refresh that failed, one more model does not make the others current.
                    val recovered = mergeResult.refreshedModelCount > 0 && enabledNow.none { it in nextFailures }
                    val cacheTimestamp = if (mergeResult.refreshedModelCount > 0) {
                        ForecastSwrMerger.partialCacheTimestamp(mergeResult.mergedForecasts, enabledNow, nowMillis)
                    } else {
                        mergeResult.cacheTimestampMillis
                    }

                    if (mergeResult.allFetchedFailed) {
                        connectivityRecoveryGate.markFailure()
                    } else if (recovered) {
                        connectivityRecoveryGate.clearFailure()
                    }

                    val combined = mergeResult.mergedForecasts
                    // Never overwrite valid cache timestamps when toggled models fail offline.
                    if (mergeResult.refreshedModelCount > 0) {
                        appStore.writeForecastCache(city.id, combined.values, cacheTimestamp)
                        if (!isCurrentCityGeneration(expectedGeneration, city.id)) return@launch
                        ConsensusWidgetProvider.requestUpdate(appContext)
                    }
                    val finalHistory = if (mergeResult.refreshedModelCount > 0) {
                        appStore.updateAccuracyHistory(city.id) { existing ->
                            AccuracyEngine.capture(existing, combined, nowMillis)
                        }
                    } else {
                        cityMemory.accuracyFor(city.id)
                    }
                    if (!isCurrentCityGeneration(expectedGeneration, city.id)) return@launch

                    val currentSettings = _uiState.value.settings
                    val selectedAccuracyMetric = _uiState.value.selectedAccuracyMetric
                    val (comparison, accuracySummary, updatedGlance) = withContext(Dispatchers.Default) {
                        // The hour may have changed since the request.
                        val shownAt = System.currentTimeMillis()
                        val comp = computeComparison(city, combined, currentSettings, shownAt, accuracyHistory = finalHistory)
                        val accSummary = summarizeAccuracy(
                            history = finalHistory,
                            cityName = city.name,
                            metric = selectedAccuracyMetric,
                            settings = currentSettings,
                        )
                        val glance = CityGlanceEngine.computeGlance(
                            city = city,
                            forecasts = combined.values,
                            enabledModels = currentSettings.enabledModels,
                            fetchedAtMillis = cacheTimestamp,
                            nowMillis = shownAt,
                        )
                        Triple(comp, accSummary, glance)
                    }
                    if (!isCurrentCityGeneration(expectedGeneration, city.id)) return@launch

                    cityMemory.updateForecasts(city.id, combined, nextFailures)
                    cityMemory.updateAccuracyHistory(city.id, finalHistory)
                    _uiState.update { state ->
                        val nextGlances = if (updatedGlance != null) {
                            CityStateReducer.filterGlancesForRetainedCities(
                                glances = state.cityGlances + (city.id to updatedGlance),
                                savedCities = state.savedCities,
                                currentLocationCity = state.currentLocationCity,
                                activeCity = state.activeCity,
                                deletedCityIds = deletedCityTombstones.activeIds(),
                            )
                        } else {
                            state.cityGlances
                        }
                        val nextError = when {
                            recovered || (mergeResult.refreshedModelCount > 0 && state.comparisonData == null) -> null
                            mergeResult.allFetchedFailed && state.comparisonData == null &&
                                forecastRefreshJob?.isActive != true ->
                                "Could not reach weather providers. Check your connection."
                            else -> state.errorMessage
                        }
                        state.copy(
                            isRefreshing = forecastRefreshJob?.isActive == true,
                            errorMessage = nextError,
                            comparisonData = if (mergeResult.hasAnyValidData) comparison else state.comparisonData,
                            accuracySummary = accuracySummary,
                            cityGlances = nextGlances,
                        )
                    }
                    if (_uiState.value.settings != currentSettings) recomputeFromMemory()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                connectivityRecoveryGate.markFailure()
                if (isCurrentCityGeneration(expectedGeneration, city.id)) {
                    _uiState.update { it.copy(isRefreshing = forecastRefreshJob?.isActive == true) }
                }
            }
        }
        clearRefreshingWhenIdle(missingModelsJob, expectedGeneration)
    }

    private fun resolveAndApplyCurrentLocation(dismissSheet: Boolean) {
        val locationToken = locationRequestGuard.next()
        locationJob?.cancel()
        locationJob = viewModelScope.launch {
            val resolved = locationProvider.resolveCurrentCity()
            if (!locationRequestGuard.isCurrent(locationToken)) {
                return@launch
            }
            if (resolved == null) {
                _uiState.update { state ->
                    state.copy(
                        isUsingCurrentLocation = state.activeCity?.isCurrentLocation == true,
                        activeSheet = if (dismissSheet) ActiveSheet.NONE else state.activeSheet,
                    )
                }
                return@launch
            }
            deletedCityTombstones.clear(resolved.id)

            val previous = _uiState.value.activeCity
            val movedSignificantly = previous == null ||
                !previous.isCurrentLocation ||
                Formatters.distanceMeters(
                    previous.latitude,
                    previous.longitude,
                    resolved.latitude,
                    resolved.longitude,
                ) > LOCATION_SIGNIFICANT_MOVE_METERS

            val needsSwitch = movedSignificantly || _uiState.value.comparisonData == null
            val gen = if (needsSwitch) {
                beginCitySwitch(cityId = resolved.id, cancelLocation = false)
            } else {
                citySwitchGuard.currentGeneration()
            }

            var appliedAsActive = false
            appStore.updateSettings { persisted ->
                if (locationRequestGuard.isCurrent(locationToken)) {
                    appliedAsActive = true
                    persisted.copy(
                        currentLocationCity = resolved,
                        activeCityId = resolved.id,
                        isUsingCurrentLocation = true,
                    )
                } else {
                    persisted.copy(currentLocationCity = resolved)
                }
            }
            if (!appliedAsActive || !locationRequestGuard.isCurrent(locationToken)) {
                _uiState.update { it.copy(currentLocationCity = resolved) }
                return@launch
            }

            ConsensusWidgetProvider.requestUpdate(appContext)
            _uiState.update { state ->
                state.copy(
                    activeCity = resolved,
                    currentLocationCity = resolved,
                    isUsingCurrentLocation = true,
                    locationPermissionDenied = false,
                    activeSheet = if (dismissSheet) ActiveSheet.NONE else state.activeSheet,
                    selectedDayIndex = if (needsSwitch) 0 else state.selectedDayIndex,
                    selectedHourIndex = if (needsSwitch) null else state.selectedHourIndex,
                    errorMessage = if (needsSwitch) null else state.errorMessage,
                )
            }
            if (needsSwitch && isCurrentCityGeneration(gen, resolved.id)) {
                citySwitchJob = viewModelScope.launch {
                    switchCityAndLoad(resolved, gen)
                }
            }
        }
    }

    private fun onAemetKeyChanged(newKey: String) {
        val clean = newKey.trim()
        val previous = cachedAemetApiKey
        cachedAemetApiKey = clean
        viewModelScope.launch {
            val activeCity = _uiState.value.activeCity
            if (clean.isNotEmpty() && clean != previous) {
                if (activeCity != null &&
                    AemetCoverage.isInSpain(activeCity) &&
                    WeatherModel.AEMET in _uiState.value.settings.enabledModels
                ) {
                    fetchMissingModels(activeCity, setOf(WeatherModel.AEMET), expectedGeneration = citySwitchGuard.currentGeneration())
                }
            } else if (clean.isEmpty() && previous.isNotEmpty()) {
                cityMemory.mergeLock.withLock {
                    val activeForecasts = cityMemory.forecastsFor(activeCity?.id)
                    if (activeCity != null && WeatherModel.AEMET in activeForecasts) {
                        val trimmed = activeForecasts - WeatherModel.AEMET
                        cityMemory.updateForecasts(activeCity.id, trimmed, cityMemory.failuresFor(activeCity.id) - WeatherModel.AEMET)
                        if (!deletedCityTombstones.contains(activeCity.id)) {
                            if (trimmed.isEmpty()) {
                                appStore.deleteForecastCache(activeCity.id)
                            } else {
                                appStore.writeForecastCache(
                                    activeCity.id,
                                    trimmed.values,
                                    _uiState.value.comparisonData?.lastUpdatedMillis ?: System.currentTimeMillis(),
                                )
                            }
                        }
                        recomputeFromMemory()
                    }
                }
            }
        }
    }

    private fun onAccuracyMeshSynced(updatedCityIds: Set<String>, @Suppress("UNUSED_PARAMETER") peerLabel: String) {
        if (updatedCityIds.isEmpty()) return
        viewModelScope.launch {
            val activeCity = _uiState.value.activeCity ?: return@launch
            if (activeCity.id !in updatedCityIds) return@launch
            val gen = citySwitchGuard.currentGeneration()
            val reloaded = appStore.readAccuracyHistory(activeCity.id)
            if (!isCurrentCityGeneration(gen, activeCity.id)) return@launch
            cityMemory.updateAccuracyHistory(activeCity.id, reloaded)
            val currentState = _uiState.value
            val summary = withContext(Dispatchers.Default) {
                summarizeAccuracy(
                    history = reloaded,
                    cityName = activeCity.name,
                    metric = currentState.selectedAccuracyMetric,
                    settings = currentState.settings,
                )
            }
            if (!isCurrentCityGeneration(gen, activeCity.id)) return@launch
            _uiState.update { it.copy(accuracySummary = summary) }
            if (_uiState.value.settings.weightConsensusByAccuracy) {
                recomputeFromMemory()
            }
        }
    }

    private fun startHomeAssistantServer() {
        viewModelScope.launch(Dispatchers.IO) {
            val result = homeAssistantServer.start()
            haApiRunningFlow.value = result.isSuccess && homeAssistantServer.isRunning
        }
    }

    private fun stopHomeAssistantServer() {
        homeAssistantServer.stop()
        haApiRunningFlow.value = false
    }

    private suspend fun buildHomeAssistantSnapshot(): HomeAssistantDataSnapshot {
        val state = _uiState.value
        val nowMillis = System.currentTimeMillis()
        val allCities = buildList {
            state.activeCity?.let { add(it) }
            state.currentLocationCity?.let { add(it) }
            addAll(state.savedCities)
        }.distinctBy { it.id }

        val activeCityId = state.activeCity?.id
        val cityDataList = withContext(Dispatchers.IO) {
            allCities.map { city ->
                if (city.id == activeCityId) {
                    val history = cityMemory.accuracyFor(city.id)
                    HomeAssistantCityData(
                        city = city,
                        comparison = state.comparisonData,
                        airQuality = state.airQuality,
                        officialWarnings = state.officialWarnings,
                        accuracyHistory = history,
                        accuracySummary = state.accuracySummary,
                    )
                } else {
                    val cachedForecast = appStore.readForecastCache(
                        cityId = city.id,
                        maxAgeMillis = AppStore.EXTENDED_OFFLINE_CACHE_AGE_MILLIS,
                        nowMillis = nowMillis,
                    )
                    val history = appStore.readAccuracyHistory(city.id)
                    val aq = if (state.settings.showAirQuality) {
                        appStore.readAirQualityCache(city.id, nowMillis = nowMillis)
                    } else {
                        null
                    }
                    val warnings = appStore.readOfficialWarningsCache(city.id, nowMillis = nowMillis)?.warnings.orEmpty()
                    val forecastMap = cachedForecast?.forecasts?.associateBy { it.model }.orEmpty()
                    val comparison = if (forecastMap.isNotEmpty()) {
                        computeComparison(
                            city = city,
                            forecasts = forecastMap,
                            settings = state.settings,
                            nowMillis = nowMillis,
                            accuracyHistory = history,
                        )
                    } else {
                        null
                    }
                    HomeAssistantCityData(
                        city = city,
                        comparison = comparison,
                        airQuality = aq,
                        officialWarnings = warnings,
                        accuracyHistory = history,
                        accuracySummary = null,
                    )
                }
            }
        }

        return HomeAssistantDataSnapshot(
            appVersion = BuildConfig.VERSION_NAME,
            deviceName = syncManager.deviceNameLabel,
            peerCount = state.syncState.peers.size,
            accuracyMeshActive = state.syncState.isAccuracyMeshActive,
            settings = state.settings,
            activeCityId = activeCityId,
            cities = cityDataList,
            nowMillis = nowMillis,
        )
    }

    private fun onRemoteSyncApplied(persisted: PersistedAppState) {
        viewModelScope.launch {
            val current = _uiState.value
            val resolution = CityStateReducer.resolveAfterRemoteSync(
                persisted = persisted,
                currentActive = current.activeCity,
                isUsingCurrentLocation = current.isUsingCurrentLocation,
                fallbackCityProvider = { LocationProvider.defaultCityForTimeZone() },
            )
            val nextActive = resolution.activeCity
            deletedCityTombstones.clear(nextActive.id)
            persisted.savedCities.forEach { deletedCityTombstones.clear(it.id) }

            val switchGen = if (resolution.didSwitchActive) {
                beginCitySwitch(cityId = nextActive.id, cancelLocation = !nextActive.isCurrentLocation)
            } else {
                citySwitchGuard.currentGeneration()
            }

            _uiState.update { state ->
                val resolvedCurrentLoc = persisted.currentLocationCity ?: state.currentLocationCity
                state.copy(
                    savedCities = persisted.savedCities,
                    currentLocationCity = resolvedCurrentLoc,
                    activeCity = nextActive,
                    isUsingCurrentLocation = resolution.isUsingCurrentLocation,
                    cityGlances = CityStateReducer.filterGlancesForRetainedCities(
                        glances = state.cityGlances,
                        savedCities = persisted.savedCities,
                        currentLocationCity = resolvedCurrentLoc,
                        activeCity = nextActive,
                        deletedCityIds = deletedCityTombstones.activeIds(),
                    ),
                    settings = persisted.settings,
                    airQuality = if (persisted.settings.showAirQuality && !resolution.didSwitchActive) state.airQuality else null,
                    officialWarnings = if (resolution.didSwitchActive) emptyList() else state.officialWarnings,
                    comparisonData = if (resolution.didSwitchActive) null else state.comparisonData,
                    accuracySummary = if (resolution.didSwitchActive) null else state.accuracySummary,
                    isRefreshing = if (resolution.didSwitchActive) true else state.isRefreshing,
                    selectedDayIndex = if (resolution.didSwitchActive) 0 else state.selectedDayIndex,
                    selectedHourIndex = if (resolution.didSwitchActive) null else state.selectedHourIndex,
                    errorMessage = if (resolution.didSwitchActive) null else state.errorMessage,
                    radarState = state.radarState.copy(
                        playbackSpeed = persisted.settings.radarPlaybackSpeed,
                        showWindOverlay = persisted.settings.radarWindOverlay,
                        showRangeRings = persisted.settings.radarRangeRings,
                        showCityPins = persisted.settings.radarCityPins,
                    ),
                )
            }
            if (resolution.didSwitchActive) {
                persistNavState()
                citySwitchJob = viewModelScope.launch {
                    switchCityAndLoad(nextActive, switchGen)
                }
            } else {
                if (persisted.settings.showAirQuality && _uiState.value.airQuality == null) {
                    refreshAirQuality(nextActive, force = false, expectedGeneration = switchGen)
                }
                recomputeFromMemory()
                refreshAccuracySummaryFormatting()
            }
            refreshCityGlancesFromCache()
            scheduleBoundedCachePrune(protectedCityId = nextActive.id)
            updateBackgroundSchedule(persisted.savedCities, nextActive, persisted.settings)
            ConsensusWidgetProvider.requestUpdate(appContext)
        }
    }

    private fun updateSettingsState(transform: (AppSettings) -> AppSettings) {
        var previousSettings: AppSettings? = null
        var nextSettings: AppSettings? = null
        var changed = false
        _uiState.update { state ->
            previousSettings = state.settings
            val updated = transform(state.settings)
            if (updated == state.settings) {
                state
            } else {
                changed = true
                nextSettings = updated
                state.copy(settings = updated)
            }
        }
        if (!changed) return
        val persistedSettings = nextSettings ?: return
        val prev = previousSettings
        val shouldRefreshWidget = prev == null ||
            prev.tempUnit != persistedSettings.tempUnit ||
            prev.themeMode != persistedSettings.themeMode ||
            prev.enabledModels != persistedSettings.enabledModels
        viewModelScope.launch {
            // Always persist the latest authoritative settings snapshot so concurrent toggles never regress.
            appStore.updateSettings { it.copy(settings = _uiState.value.settings) }
            if (shouldRefreshWidget) {
                ConsensusWidgetProvider.requestUpdate(appContext)
            }
        }
    }

    private fun recomputeFromMemory() {
        val state = _uiState.value
        val city = state.activeCity ?: return
        val snapshotForecasts = cityMemory.forecastsFor(city.id)
        if (snapshotForecasts.isEmpty()) return
        val snapshotHistory = cityMemory.accuracyFor(city.id)
        val settings = state.settings
        val expectedGen = citySwitchGuard.currentGeneration()
        recomputeJob?.cancel()
        recomputeJob = viewModelScope.launch {
            val nowMillis = System.currentTimeMillis()
            val (comparison, glance) = withContext(Dispatchers.Default) {
                val comp = computeComparison(
                    city = city,
                    forecasts = snapshotForecasts,
                    settings = settings,
                    nowMillis = nowMillis,
                    accuracyHistory = snapshotHistory,
                )
                val computedGlance = CityGlanceEngine.computeGlance(
                    city = city,
                    forecasts = snapshotForecasts.values,
                    enabledModels = settings.enabledModels,
                    fetchedAtMillis = comp.lastUpdatedMillis,
                    nowMillis = nowMillis,
                )
                comp to computedGlance
            }
            if (!isCurrentCityGeneration(expectedGen, city.id)) return@launch
            _uiState.update { current ->
                val nextGlances = if (glance != null) {
                    CityStateReducer.filterGlancesForRetainedCities(
                        glances = current.cityGlances + (city.id to glance),
                        savedCities = current.savedCities,
                        currentLocationCity = current.currentLocationCity,
                        activeCity = current.activeCity,
                        deletedCityIds = deletedCityTombstones.activeIds(),
                    )
                } else {
                    current.cityGlances
                }
                current.copy(
                    comparisonData = comparison,
                    cityGlances = nextGlances,
                )
            }
        }
    }

    private fun scheduleBoundedCachePrune(
        protectedCityId: String? = _uiState.value.activeCity?.id,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        cachePruneJob?.cancel()
        cachePruneJob = viewModelScope.launch {
            val state = _uiState.value
            val retainedIds = buildSet {
                state.activeCity?.id?.let(::add)
                state.currentLocationCity?.id?.let(::add)
                state.savedCities.forEach { add(it.id) }
            }
            appStore.pruneCacheFiles(
                retainedCityIds = retainedIds,
                nowMillis = nowMillis,
                protectedCityId = protectedCityId,
            )
        }
    }

    /**
     * Loads compact multi-city previews strictly from on-disk forecast caches (zero network calls).
     */
    private fun refreshCityGlancesFromCache() {
        cityGlancesJob?.cancel()
        cityGlancesJob = viewModelScope.launch {
            val state = _uiState.value
            val candidates = CityGlanceEngine.switchableCities(
                currentLocationCity = state.currentLocationCity,
                savedCities = state.savedCities,
                activeCity = state.activeCity,
            )
            if (candidates.isEmpty()) return@launch
            val enabledModels = state.settings.enabledModels
            val nowMillis = System.currentTimeMillis()
            val computed = withContext(Dispatchers.IO) {
                val map = LinkedHashMap<String, CityGlance>(candidates.size)
                for (city in candidates) {
                    val cached = appStore.readForecastCache(city.id, nowMillis = nowMillis) ?: continue
                    val glance = CityGlanceEngine.computeGlance(
                        city = city,
                        forecasts = cached.forecasts,
                        enabledModels = enabledModels,
                        fetchedAtMillis = cached.fetchedAtMillis,
                        nowMillis = nowMillis,
                    )
                    if (glance != null) {
                        map[city.id] = glance
                    }
                }
                map
            }
            _uiState.update { current ->
                // Preserve any fresher in-memory glance for the active city if a refresh finished concurrently,
                // and strip any city that was removed while disk reads were in flight.
                val merged = LinkedHashMap(computed)
                val activeId = current.activeCity?.id
                if (activeId != null) {
                    val existing = current.cityGlances[activeId]
                    val fromDisk = merged[activeId]
                    if (existing != null && (fromDisk == null || existing.fetchedAtMillis > fromDisk.fetchedAtMillis)) {
                        merged[activeId] = existing
                    }
                }
                current.copy(
                    cityGlances = CityStateReducer.filterGlancesForRetainedCities(
                        glances = merged,
                        savedCities = current.savedCities,
                        currentLocationCity = current.currentLocationCity,
                        activeCity = current.activeCity,
                        deletedCityIds = deletedCityTombstones.activeIds(),
                    ),
                )
            }
        }
    }

    private fun refreshAccuracySummaryFormatting() {
        val state = _uiState.value
        val city = state.activeCity
        val cityName = city?.name.orEmpty()
        val summary = summarizeAccuracy(cityMemory.accuracyFor(city?.id), cityName, state.selectedAccuracyMetric, state.settings)
        _uiState.update { it.copy(accuracySummary = summary) }
    }

    private fun computeComparison(
        city: City,
        forecasts: Map<WeatherModel, ModelForecast>,
        settings: AppSettings,
        nowMillis: Long,
        accuracyHistory: AccuracyHistoryFile = cityMemory.accuracyFor(city.id),
    ): ComparisonData {
        val weights = if (settings.weightConsensusByAccuracy && accuracyHistory.cityId == city.id) {
            val overallSummary = AccuracyEngine.summarize(
                history = accuracyHistory,
                cityName = city.name,
                metric = AccuracyMetric.OVERALL,
                tempUnit = settings.tempUnit,
                windUnit = settings.windUnit,
            )
            AccuracyEngine.modelWeights(overallSummary, AccuracyMetric.OVERALL)
        } else {
            emptyMap()
        }
        val base = ConsensusEngine.compute(
            city = city,
            modelForecasts = forecasts,
            enabledModels = settings.enabledModels,
            outdoorPreset = settings.outdoorPreset,
            nowMillis = nowMillis,
            modelWeights = weights,
            customOutdoorThresholds = settings.customOutdoorThresholds,
        )
        val use24h = Formatters.uses24HourClock(
            clockFormat = settings.clockFormat,
            locale = Locale.getDefault(),
            systemIs24Hour = DateFormat.is24HourFormat(appContext),
        )
        val resolvedClock = if (use24h) ClockFormat.H24 else ClockFormat.H12
        return applyClockAwareComparisonFields(
            base = base,
            settings = settings,
            resolvedClock = resolvedClock,
            selectedMetric = _uiState.value.selectedMetric,
        )
    }

    private fun summarizeAccuracy(
        history: AccuracyHistoryFile,
        cityName: String,
        metric: AccuracyMetric,
        settings: AppSettings,
    ): io.github.brunoalumn.skysplit.core.model.AccuracySummary {
        val effectiveHistory = if (BuildConfig.DEBUG) {
            debugDemoAccuracyOverride ?: history
        } else {
            history
        }
        return AccuracyEngine.summarize(
            history = effectiveHistory,
            cityName = cityName,
            metric = metric,
            tempUnit = settings.tempUnit,
            windUnit = settings.windUnit,
        )
    }

    private fun scheduleTileVersionBump() {
        if (tileVersionBumpJob?.isActive == true) return
        tileVersionBumpJob = viewModelScope.launch {
            delay(TILE_REDRAW_COALESCE_MILLIS)
            val currentState = _uiState.value
            if (currentState.activeTab != SkysplitTab.RADAR) return@launch
            val city = currentState.activeCity
            val radar = currentState.radarState
            val gen = citySwitchGuard.currentGeneration()

            val candidateToCompute = resolveStormTrackCandidate(city, radar)
                ?.takeIf { it.cacheKey != lastStormTrackKey }
            val (sampledNowcast, sampledTrack) = withContext(Dispatchers.Default) {
                val nowcast = sampleRadarNowcastAtCity(city, radar)
                val track = candidateToCompute?.let { computeStormTrack(it) }
                nowcast to track
            }
            if (city != null && !isCurrentCityGeneration(gen, city.id)) return@launch
            if (candidateToCompute != null) {
                lastStormTrackKey = candidateToCompute.cacheKey
            }
            _uiState.update { state ->
                state.copy(
                    radarState = state.radarState.copy(
                        tileVersion = state.radarState.tileVersion + 1,
                        stormTrack = if (candidateToCompute != null) (sampledTrack ?: state.radarState.stormTrack) else state.radarState.stormTrack,
                        radarNowcastStartMillis = sampledNowcast?.first ?: state.radarState.radarNowcastStartMillis,
                        radarNowcastPeakMmH = sampledNowcast?.second ?: state.radarState.radarNowcastPeakMmH,
                    ),
                )
            }
        }
    }

    private data class StormTrackCandidate(
        val cacheKey: String,
        val cityLatitude: Double,
        val tileZoom: Int,
        val prevBitmap: Bitmap,
        val currBitmap: Bitmap,
        val dtSeconds: Double,
    )

    private fun resolveStormTrackCandidate(
        city: City?,
        radar: io.github.brunoalumn.skysplit.core.model.RadarState,
    ): StormTrackCandidate? {
        if (city == null || radar.host.isBlank()) return null
        val latestIdx = radar.latestPastIndex
        if (latestIdx < 1 || latestIdx >= radar.frames.size) return null
        val currFrame = radar.frames[latestIdx]
        val (coord, _, _) = RadarMath.geoToTilePixel(GeoPoint(city.latitude, city.longitude))
        val currBmp = tileCache.getCached(RadarMath.rainViewerTileUrl(radar.host, currFrame.path, coord))
            ?: return null
        if (currBmp.isRecycled || currBmp.width <= 1 || currBmp.height <= 1) return null

        // Prefer 20-minute separation (2 frames back) when cached for cleaner signal-to-noise; fall back to 1 frame.
        val prevCandidates = intArrayOf(latestIdx - 2, latestIdx - 1)
        var prevFrame: io.github.brunoalumn.skysplit.core.model.RadarFrame? = null
        var prevBmp: Bitmap? = null
        for (idx in prevCandidates) {
            if (idx < 0) continue
            val candidate = radar.frames[idx]
            if (candidate.isForecast) continue
            val bmp = tileCache.getCached(RadarMath.rainViewerTileUrl(radar.host, candidate.path, coord))
            if (bmp != null && !bmp.isRecycled && bmp.width > 1 && bmp.height > 1) {
                prevFrame = candidate
                prevBmp = bmp
                break
            }
        }
        val validPrevFrame = prevFrame ?: return null
        val validPrevBmp = prevBmp ?: return null

        val dtSeconds = (currFrame.epochSeconds - validPrevFrame.epochSeconds).toDouble()
        if (dtSeconds < 120.0) return null

        return StormTrackCandidate(
            cacheKey = "${city.id}|${coord.z}/${coord.x}/${coord.y}|${validPrevFrame.path}|${currFrame.path}",
            cityLatitude = city.latitude,
            tileZoom = coord.z,
            prevBitmap = validPrevBmp,
            currBitmap = currBmp,
            dtSeconds = dtSeconds,
        )
    }

    /**
     * Estimates live storm-cell motion vector from two already-cached past RainViewer frames on
     * the city's tile at `RAINVIEWER_MAX_ZOOM` using a lightweight 24×24 reflectivity grid.
     */
    private fun computeStormTrack(candidate: StormTrackCandidate): StormTrackInfo? {
        if (candidate.prevBitmap.isRecycled || candidate.currBitmap.isRecycled) return null
        val gridSize = 24
        val prevGrid = downsampleIntensityGrid(candidate.prevBitmap, gridSize)
        val currGrid = downsampleIntensityGrid(candidate.currBitmap, gridSize)
        val tileWidthMeters = RadarMath.metersPerPixel(
            latitude = candidate.cityLatitude,
            zoom = candidate.tileZoom.toDouble(),
            tileDrawSizePx = RadarMath.RAINVIEWER_TILE_SIZE.toFloat(),
        ) * RadarMath.RAINVIEWER_TILE_SIZE.toDouble()
        val metersPerCell = tileWidthMeters / gridSize.toDouble()

        val estimate = RadarMath.estimateStormTrack(
            prevGrid = prevGrid,
            currGrid = currGrid,
            gridSize = gridSize,
            metersPerCell = metersPerCell,
            deltaSeconds = candidate.dtSeconds,
        ) ?: return null

        return StormTrackInfo(
            bearingToDegrees = estimate.bearingToDegrees,
            speedMs = estimate.speedMs,
        )
    }

    private fun downsampleIntensityGrid(bitmap: Bitmap, gridSize: Int): DoubleArray {
        val grid = DoubleArray(gridSize * gridSize)
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return grid
        val rowBuffer = IntArray(w)
        for (gy in 0 until gridSize) {
            val py = ((gy + 0.5) * h / gridSize).toInt().coerceIn(0, h - 1)
            bitmap.getPixels(rowBuffer, 0, w, 0, py, w, 1)
            for (gx in 0 until gridSize) {
                val px = ((gx + 0.5) * w / gridSize).toInt().coerceIn(0, w - 1)
                val rate = RadarMath.estimateRateMmHFromPixel(rowBuffer[px])
                grid[gy * gridSize + gx] = if (rate != null) kotlin.math.ln(1.0 + rate) else 0.0
            }
        }
        return grid
    }

    /**
     * Inspects already-cached RainViewer tiles at the active city's pixel to detect approaching
     * precipitation in forecast/nowcast frames with zero extra network requests.
     */
    private fun sampleRadarNowcastAtCity(
        city: City?,
        radar: io.github.brunoalumn.skysplit.core.model.RadarState,
    ): Pair<Long, Double>? {
        if (city == null || radar.host.isBlank() || !radar.hasForecast) return null
        val latestPast = radar.frames.getOrNull(radar.latestPastIndex) ?: return null
        val (coord, px, py) = RadarMath.geoToTilePixel(GeoPoint(city.latitude, city.longitude))

        // If the live/latest past frame already shows rain overhead, it's not "approaching".
        val nowUrl = RadarMath.rainViewerTileUrl(radar.host, latestPast.path, coord)
        val nowBmp = tileCache.getCached(nowUrl)
        if (nowBmp != null && sampleMaxRainRate(nowBmp, px, py) != null) return null

        for (frame in radar.frames) {
            if (!frame.isForecast) continue
            val url = RadarMath.rainViewerTileUrl(radar.host, frame.path, coord)
            val bmp = tileCache.getCached(url) ?: continue
            val rate = sampleMaxRainRate(bmp, px, py)
            if (rate != null) {
                return (frame.epochSeconds * 1000L) to rate
            }
        }
        return null
    }

    private fun sampleMaxRainRate(bitmap: Bitmap, cx: Int, cy: Int): Double? {
        if (bitmap.isRecycled || (bitmap.width <= 1 && bitmap.height <= 1)) return null
        val x0 = (cx - 2).coerceIn(0, bitmap.width - 1)
        val x1 = (cx + 2).coerceIn(0, bitmap.width - 1)
        val y0 = (cy - 2).coerceIn(0, bitmap.height - 1)
        val y1 = (cy + 2).coerceIn(0, bitmap.height - 1)
        var peak: Double? = null
        for (y in y0..y1) {
            for (x in x0..x1) {
                val rate = RadarMath.estimateRateMmHFromPixel(bitmap[x, y])
                if (rate != null && (peak == null || rate > peak)) {
                    peak = rate
                }
            }
        }
        return peak
    }

    private fun updateBackgroundSchedule(
        savedCities: List<City>,
        activeCity: City?,
        settings: AppSettings,
    ) {
        val shouldRun = savedCities.isNotEmpty() || activeCity != null || settings.divergenceAlertsEnabled
        SkysplitWorkScheduler.scheduleOrCancel(appContext, shouldRun)
    }

    // MARK: - Share Card Renderer & Summary

    private fun plainTextShareIntent(summary: String): Intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, summary)
    }

    private fun renderShareCardPng(comparison: ComparisonData, settings: AppSettings): File? {
        return runCatching {
            val width = 1080
            val height = 1350
            val bitmap = createBitmap(width, height)
            val canvas = Canvas(bitmap)

            val isDark = when (settings.themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> {
                    (appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                        Configuration.UI_MODE_NIGHT_YES
                }
            }
            val bgColor = if (isDark) 0xFF000000.toInt() else 0xFFFAFAF8.toInt()
            val cardColor = if (isDark) 0xFF111317.toInt() else 0xFFFFFFFF.toInt()
            val inkColor = if (isDark) 0xFFF5F6F8.toInt() else 0xFF111317.toInt()
            val softInkColor = if (isDark) 0xFF9BA1AB.toInt() else 0xFF5B616A.toInt()
            val lineColor = if (isDark) 0xFF23272F.toInt() else 0xFFE6E6E2.toInt()

            canvas.drawColor(bgColor)

            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cardColor }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = lineColor
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = inkColor
                textSize = 68f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = softInkColor
                textSize = 32f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val heroTempPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = inkColor
                textSize = 156f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = inkColor
                textSize = 36f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = softInkColor
                textSize = 28f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }

            // Outer editorial frame
            val outer = RectF(56f, 56f, width - 56f, height - 56f)
            canvas.drawRoundRect(outer, 44f, 44f, cardPaint)
            canvas.drawRoundRect(outer, 44f, 44f, borderPaint)

            val padX = 112f
            var y = 160f

            val maxTextWidth = width - padX * 2f
            canvas.drawText("SKYSPLIT", padX, y, labelPaint)
            y += 80f
            canvas.drawText(ellipsizeCanvasText(comparison.city.name, titlePaint, maxTextWidth), padX, y, titlePaint)
            y += 48f
            val timeZone = ForecastAligner.resolveTimeZone(comparison.city.timeZoneId)
            val use24h = Formatters.uses24HourClock(
                settings.clockFormat,
                Locale.getDefault(),
                DateFormat.is24HourFormat(appContext),
            )
            val updatedClock = Formatters.formatClockTime(
                comparison.lastUpdatedMillis,
                timeZone,
                if (use24h) ClockFormat.H24 else ClockFormat.H12,
            )
            val subtitle = listOf(comparison.city.subtitle, "Updated $updatedClock")
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            canvas.drawText(ellipsizeCanvasText(subtitle, subtitlePaint, maxTextWidth), padX, y, subtitlePaint)

            // Current consensus temperature + spread
            val current = comparison.current
            y += 180f
            val tempText = current?.temperatureC?.median?.let {
                Formatters.formatTemperature(it, settings.tempUnit, decimals = 0, includeUnitSymbol = true)
            } ?: "--"
            canvas.drawText(tempText, padX, y, heroTempPaint)

            y += 58f
            val agreementText = when (current?.agreement) {
                AgreementLevel.HIGH -> "High model agreement"
                AgreementLevel.MEDIUM -> "Moderate model spread"
                AgreementLevel.LOW -> "Models disagree"
                null -> "Consensus"
            }
            val spreadText = current?.temperatureC
                ?.takeIf { it.count >= 2 && it.spread.isFinite() }
                ?.let { Formatters.formatHalfSpread(it.spread, settings.tempUnit) }
                .orEmpty()
            val agreementLine = listOf(agreementText, spreadText).filter { it.isNotBlank() }.joinToString(" · ")
            canvas.drawText(ellipsizeCanvasText(agreementLine, bodyPaint, maxTextWidth), padX, y, bodyPaint)

            y += 54f
            canvas.drawText(ellipsizeCanvasText(comparison.summaryHeadline, subtitlePaint, maxTextWidth), padX, y, subtitlePaint)

            // Hairline divider
            y += 56f
            canvas.drawLine(padX, y, width - padX, y, borderPaint)
            y += 64f

            canvas.drawText("MODEL BREAKDOWN (NOW)", padX, y, labelPaint)
            y += 56f

            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            val rowStep = if (comparison.models.size > 6) 58f else 68f
            for (model in comparison.models) {
                val pt = current?.modelValues?.get(model)
                dotPaint.color = (if (isDark) model.darkColorArgb else model.lightColorArgb).toInt()
                canvas.drawCircle(padX + 12f, y - 12f, 11f, dotPaint)
                canvas.drawText(model.displayName, padX + 44f, y, bodyPaint)

                val mTemp = pt?.temperatureC?.let { Formatters.formatTemperature(it, settings.tempUnit) } ?: "—"
                val mWind = pt?.windSpeedMs?.let { Formatters.formatWindSpeed(it, settings.windUnit) } ?: "—"
                val mRain = pt?.precipitationMm?.let {
                    Formatters.formatPrecipitation(it, settings.precipUnit, includeUnit = true, compactZero = true)
                } ?: "—"
                val metricsText = "$mTemp   $mWind   $mRain"
                val metricsWidth = bodyPaint.measureText(metricsText)
                canvas.drawText(metricsText, width - padX - metricsWidth, y, bodyPaint)
                y += rowStep
                if (y > height - 160f) break
            }

            // Footer
            canvas.drawLine(padX, height - 140f, width - padX, height - 140f, borderPaint)
            val providersNote = if (WeatherModel.AEMET in comparison.models) {
                "Open-Meteo, MET Norway & AEMET"
            } else {
                "Open-Meteo & MET Norway"
            }
            val footerText = "${Formatters.formatCount(comparison.models.size, "weather model", "weather models")} · $providersNote"
            canvas.drawText(
                ellipsizeCanvasText(footerText, labelPaint, maxTextWidth),
                padX,
                height - 92f,
                labelPaint,
            )

            val sharesDir = File(appContext.cacheDir, "shares")
            if (!sharesDir.exists()) sharesDir.mkdirs()
            pruneShareDirectory(sharesDir, System.currentTimeMillis())
            val outFile = File(sharesDir, "skysplit_forecast.png")
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos)
                fos.flush()
            }
            bitmap.recycle()
            outFile
        }.getOrNull()
    }

    private fun ellipsizeCanvasText(text: String, paint: Paint, maxWidthPx: Float): String {
        if (text.isEmpty() || paint.measureText(text) <= maxWidthPx) return text
        val ellipsis = "…"
        var end = text.length - 1
        while (end > 1 && paint.measureText(text.substring(0, end) + ellipsis) > maxWidthPx) {
            end--
        }
        return text.substring(0, end.coerceAtLeast(1)).trimEnd() + ellipsis
    }

    private fun pruneShareDirectory(shareDir: File, nowMillis: Long) {
        val files = shareDir.listFiles()?.filter { it.isFile } ?: return
        val cutoff = nowMillis - SHARE_FILE_MAX_AGE_MILLIS
        val remaining = ArrayList<File>(files.size)
        for (file in files) {
            if (file.lastModified() in 1L until cutoff) {
                file.delete()
            } else {
                remaining.add(file)
            }
        }
        if (remaining.size > MAX_RETAINED_SHARE_FILES) {
            remaining.sortBy { it.lastModified() }
            for (i in 0 until (remaining.size - MAX_RETAINED_SHARE_FILES)) {
                remaining[i].delete()
            }
        }
    }

    private data class HydrationBundle(
        val forecast: io.github.brunoalumn.skysplit.data.store.CachedCityForecast?,
        val accuracy: AccuracyHistoryFile,
        val airQuality: AirQualityForecast?,
        val warnings: io.github.brunoalumn.skysplit.core.model.OfficialWarningsCache?,
    )

    companion object {
        private const val CITY_SEARCH_DEBOUNCE_MILLIS: Long = 300L
        private const val RADAR_MANIFEST_TTL_MILLIS: Long = 5L * 60_000L
        private const val TILE_REDRAW_COALESCE_MILLIS: Long = 32L
        private const val LOCATION_SIGNIFICANT_MOVE_METERS: Double = 2_000.0
        private const val SHARE_FILE_MAX_AGE_MILLIS: Long = 24L * 3_600_000L
        private const val MAX_RETAINED_SHARE_FILES: Int = 5
        private const val CONNECTIVITY_RECOVERY_DEBOUNCE_MILLIS: Long = 3_000L
        private const val CONNECTIVITY_SETTLE_DEBOUNCE_MILLIS: Long = 650L
        private const val CACHE_PRUNE_WRITE_INTERVAL: Int = 6

        internal fun shouldReadAuxiliaryDiskCache(force: Boolean): Boolean = !force

        internal fun applyClockAwareComparisonFields(
            base: ComparisonData,
            settings: AppSettings,
            resolvedClock: ClockFormat,
            selectedMetric: MetricKind,
            locale: Locale = Locale.getDefault(),
        ): ComparisonData {
            val timeZone = ForecastAligner.resolveTimeZone(base.city.timeZoneId)
            val clockAwareRainTimeline = ConsensusEngine.buildRainTimeline(
                hourly = base.hourly,
                models = base.models,
                timeZone = timeZone,
                clockFormat = resolvedClock,
            )
            val clockAwareOutdoorWindow = ConsensusEngine.findOutdoorWindow(
                hourly = base.hourly,
                preset = settings.outdoorPreset,
                timeZone = timeZone,
                clockFormat = resolvedClock,
                customThresholds = settings.customOutdoorThresholds,
            )
            val clockAwareHeadline = buildClockAwareSummaryHeadline(base, resolvedClock, locale)
            return base.copy(
                rainTimeline = clockAwareRainTimeline,
                outdoorWindow = clockAwareOutdoorWindow,
                summaryHeadline = clockAwareHeadline,
                biggestSplit = if (selectedMetric == MetricKind.TEMP) {
                    base.biggestSplit
                } else {
                    ConsensusEngine.biggestSplit(base, selectedMetric)
                },
            )
        }

        internal fun mergeCityIntoSavedList(
            savedCities: List<City>,
            candidate: City,
        ): Pair<List<City>, City> {
            val existingIndex = savedCities.indexOfFirst { Formatters.isSameCity(it, candidate) }
            if (existingIndex < 0) {
                return (savedCities + candidate) to candidate
            }
            val existing = savedCities[existingIndex]
            val enriched = existing.copy(
                region = existing.region.ifBlank { candidate.region },
                country = existing.country.ifBlank { candidate.country },
                countryCode = existing.countryCode.ifBlank { candidate.countryCode },
                timeZoneId = if (existing.timeZoneId == "UTC" && candidate.timeZoneId != "UTC") {
                    candidate.timeZoneId
                } else {
                    existing.timeZoneId
                },
            )
            if (enriched == existing) return savedCities to existing
            val updated = savedCities.toMutableList()
            updated[existingIndex] = enriched
            return updated to enriched
        }

        internal fun classifyCitySearchError(error: Throwable): String = when (error) {
            is CaptivePortalException -> "Network sign-in required. Sign in to Wi-Fi and retry."
            is HttpStatusException -> when (error.code) {
                429 -> "Too many city searches. Wait a moment and retry."
                in 500..599 -> "City search service is temporarily unavailable."
                else -> "Could not search cities (HTTP ${error.code})."
            }
            is SocketTimeoutException -> "City search timed out. Check your connection and retry."
            is IOException -> "Offline or unable to reach city search. Check your connection."
            else -> "Unable to search cities right now. Please retry."
        }

        internal fun buildClockAwareSummaryHeadline(
            comparison: ComparisonData,
            clockFormat: ClockFormat,
            locale: Locale = Locale.getDefault(),
        ): String {
            val hourly = comparison.hourly
            val models = comparison.models
            val current = hourly.firstOrNull() ?: return "No forecast data"
            if (models.size < 2) {
                return if (models.size == 1) "Single model (${models[0].shortName})" else "No forecast data"
            }
            val lookahead = minOf(hourly.size, ConsensusEngine.SUMMARY_RAIN_OUTLOOK_HOURS)
            var rainModels = 0
            var totalRainReporting = 0
            val firstRainHours = ArrayList<Int>(models.size)

            for (model in models) {
                var hasRainData = false
                var firstRain = -1
                for (h in 0 until lookahead) {
                    val amt = hourly[h].modelValues[model]?.effectiveRainMm ?: continue
                    hasRainData = true
                    if (firstRain < 0 && ConsensusEngine.isRain(amt)) {
                        firstRain = h
                    }
                }
                if (hasRainData) {
                    totalRainReporting++
                    if (firstRain >= 0) {
                        rainModels++
                        firstRainHours.add(firstRain)
                    }
                }
            }

            if (totalRainReporting > 0 && rainModels > 0 && rainModels * 2 >= totalRainReporting) {
                firstRainHours.sort()
                val medianStartHour = firstRainHours[(firstRainHours.size - 1) / 2]
                return if (medianStartHour == 0) {
                    Formatters.formatModelRainRatio(rainModels, totalRainReporting, "rain now")
                } else {
                    val timeZone = ForecastAligner.resolveTimeZone(comparison.city.timeZoneId)
                    val timeText = Formatters.formatClockTime(
                        epochMillis = hourly[medianStartHour].epochMillis,
                        timeZone = timeZone,
                        clockFormat = clockFormat,
                        locale = locale,
                    )
                    Formatters.formatModelRainRatio(rainModels, totalRainReporting, "rain from $timeText")
                }
            }

            return when (current.agreement) {
                AgreementLevel.HIGH -> "Models agree"
                AgreementLevel.MEDIUM -> "Moderate model spread"
                AgreementLevel.LOW -> "Models disagree"
            }
        }

        internal fun buildShareSummaryText(
            comparison: ComparisonData,
            settings: AppSettings,
            systemIs24Hour: Boolean? = null,
        ): String {
            val current = comparison.current
            val temp = current?.temperatureC?.median?.let {
                Formatters.formatTemperature(it, settings.tempUnit, includeUnitSymbol = true)
            } ?: "--"
            val spread = current?.temperatureC
                ?.takeIf { it.count >= 2 && it.spread.isFinite() }
                ?.let { Formatters.formatHalfSpread(it.spread, settings.tempUnit) }
                .orEmpty()
            val wind = current?.windSpeedMs?.median?.let {
                Formatters.formatWind(it, current.windDirectionDeg, settings.windUnit)
            }
            val resolvedClock = if (Formatters.uses24HourClock(settings.clockFormat, Locale.getDefault(), systemIs24Hour)) {
                ClockFormat.H24
            } else {
                ClockFormat.H12
            }
            val headline = if (comparison.hourly.isNotEmpty() && comparison.models.size >= 2) {
                buildClockAwareSummaryHeadline(comparison, resolvedClock)
            } else {
                comparison.summaryHeadline
            }
            return buildString {
                append("Skysplit · ${comparison.city.name}\n")
                append("$temp")
                if (spread.isNotBlank()) append(" ($spread)")
                if (!wind.isNullOrBlank()) append(" · Wind $wind")
                append("\n")
                append(headline)
            }
        }
    }
}
