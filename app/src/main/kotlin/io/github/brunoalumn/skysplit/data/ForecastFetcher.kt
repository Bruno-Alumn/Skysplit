package io.github.brunoalumn.skysplit.data

import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.CityGlanceEngine
import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.AccuracySummary
import io.github.brunoalumn.skysplit.core.model.AemetCoverage
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.network.AemetClient
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.data.store.CachedCityForecast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Fetches the forecasts of the active city, either all enabled models ([refresh]) or only some of them
 * ([fetchMissing]), and merges both into memory, the disk cache and the screen. The two can overlap.
 */
internal class ForecastFetcher(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<SkysplitUiState>,
    private val memory: CityScopedMemoryCache,
    private val citySwitchGuard: CitySwitchGuard,
    private val recoveryGate: ConnectivityRecoveryGate,
    private val appStore: AppStore,
    private val aemetApiKey: () -> String,
    private val hooks: Hooks,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val fetchForecasts: suspend (City, Set<WeatherModel>, Long, String) -> Map<WeatherModel, ModelForecast>,
) {
    /** What the fetcher needs from the rest of the app. */
    interface Hooks {
        fun compare(
            city: City,
            forecasts: Map<WeatherModel, ModelForecast>,
            settings: AppSettings,
            nowMillis: Long,
            history: AccuracyHistoryFile,
            refreshedAtMillis: Long,
        ): ComparisonData

        fun summarize(
            history: AccuracyHistoryFile,
            cityName: String,
            metric: AccuracyMetric,
            settings: AppSettings,
        ): AccuracySummary

        fun recompute()
        fun knownSecrets(): List<String>
        fun deletedCityIds(): Set<String>
        fun onForecastsSaved()
        fun onRefreshWritten(cityId: String, nowMillis: Long)
        fun onAccuracyCaptured()
    }

    private var forecastRefreshJob: Job? = null
    /** The models [forecastRefreshJob] fetches, and the AEMET key it uses. */
    private var refreshingModels: Set<WeatherModel> = emptySet()
    private var refreshKey = ""
    private var missingModelsJob: Job? = null
    /** The models [missingModelsJob] fetches. */
    private var missingModels: Set<WeatherModel> = emptySet()
    /** The AEMET key changed, and AEMET has not answered to the new one yet. Its forecast may be from the old one. */
    @Volatile
    private var isAemetKeyNew = false

    fun onAemetKeyChanged() {
        isAemetKeyNew = aemetApiKey().isNotEmpty()
    }

    /** A forecast or a refusal is an answer to the key. A lost connection is not. */
    private fun noteAnswers(fetched: Map<WeatherModel, ModelForecast>, requestKey: String) {
        val aemet = fetched[WeatherModel.AEMET] ?: return
        val isAnswer = aemet.error == null || aemet.error == AemetClient.INVALID_KEY_ERROR
        if (isAnswer && requestKey == aemetApiKey()) isAemetKeyNew = false
    }

    fun cancel() {
        forecastRefreshJob?.cancel()
        missingModelsJob?.cancel()
    }

    private fun isCurrent(generation: Long, cityId: String): Boolean =
        citySwitchGuard.isCurrent(generation, cityId) &&
            uiState.value.activeCity?.id == cityId &&
            cityId !in hooks.deletedCityIds()

    /** The models to ask for: those without a forecast, and AEMET when its forecast may be from an old key. */
    fun eligibleMissingModels(city: City, enabled: Set<WeatherModel>): Set<WeatherModel> {
        val missing = memory.modelsWithoutForecast(city.id, enabled)
        return enabled.filterTo(LinkedHashSet()) {
            (it in missing || (it == WeatherModel.AEMET && isAemetKeyNew)) && canFetch(it, city, aemetApiKey())
        }
    }

    fun open(city: City, needs: Needs, expectedGeneration: Long) = when (needs) {
        // The forecast in a recent cache may be from the old key.
        Needs.NOTHING -> if (isAemetKeyNew) fetchMissing(city, emptySet(), expectedGeneration) else Unit
        Needs.MISSING -> fetchMissing(city, emptySet(), expectedGeneration)
        Needs.ALL -> refresh(city, expectedGeneration)
    }

    fun refresh(city: City, expectedGeneration: Long) {
        forecastRefreshJob?.cancel()
        missingModelsJob?.cancel()
        forecastRefreshJob = scope.launch {
            if (!isCurrent(expectedGeneration, city.id)) return@launch
            uiState.update { it.copy(isRefreshing = true) }
            try {
                val nowMillis = System.currentTimeMillis()
                val settings = uiState.value.settings
                val requestKey = aemetApiKey()
                refreshingModels = settings.enabledModels
                refreshKey = requestKey
                val response = fetchForecasts(city, settings.enabledModels, nowMillis, requestKey)

                // Discard immediately if user switched city while this fetch was in flight.
                if (!isCurrent(expectedGeneration, city.id)) {
                    return@launch
                }

                val fetched = withoutOutdatedAemet(response, requestKey, aemetApiKey(), isKeyAnswered = !isAemetKeyNew)
                noteAnswers(fetched, requestKey)
                memory.mergeLock.withLock {
                    // Merge against the latest city-scoped baseline so concurrent completions never clobber newer data.
                    val latestBaseline = memory.forecastsFor(city.id)
                    val mergeResult = ForecastSwrMerger.merge(
                        baseline = latestBaseline,
                        fetched = fetched,
                        nowMillis = nowMillis,
                        knownSecrets = hooks.knownSecrets(),
                    )
                    memory.updateFailureReasons(city.id, mergeResult.failedModels)

                    // When every fetched model failed (e.g. offline / airplane mode), keep existing valid
                    // cached forecasts untouched and surface an actionable offline banner.
                    if (mergeResult.allFetchedFailed || !mergeResult.hasAnyValidData) {
                        recoveryGate.markFailure()
                        if (mergeResult.droppedModels.isNotEmpty()) {
                            val refreshedAt = memory.refreshedAtFor(city.id) ?: mergeResult.cacheTimestampMillis
                            val remaining = mergeResult.mergedForecasts
                            memory.updateForecasts(city.id, remaining, mergeResult.failedModels, refreshedAt)
                            appStore.writeForecastCache(city.id, remaining.values, refreshedAt)
                            if (isCurrent(expectedGeneration, city.id)) {
                                hooks.onForecastsSaved()
                                hooks.recompute()
                            }
                        }
                        if (isCurrent(expectedGeneration, city.id)) {
                            uiState.update { state ->
                                state.copy(
                                    isRefreshing = missingModelsJob?.isActive == true,
                                    errorMessage = ForecastSwrMerger.buildOfflineOrPartialErrorMessage(
                                        result = mergeResult,
                                        hasVisibleComparison = state.comparisonData != null,
                                    ) ?: if (state.comparisonData == null) {
                                        "Could not reach weather providers. Check your connection."
                                    } else {
                                        "Couldn't refresh"
                                    },
                                )
                            }
                        }
                        return@launch
                    }

                    recoveryGate.clearFailure()
                    val merged = mergeResult.mergedForecasts
                    val cacheTimestamp = mergeResult.cacheTimestampMillis
                    appStore.writeForecastCache(city.id, merged.values, cacheTimestamp)
                    hooks.onRefreshWritten(city.id, nowMillis)
                    if (!isCurrent(expectedGeneration, city.id)) return@launch
                    hooks.onForecastsSaved()

                    val previousHistory = memory.accuracyFor(city.id)
                    val finalHistory = appStore.updateAccuracyHistory(city.id) { existing ->
                        AccuracyEngine.capture(existing, merged, nowMillis)
                    }
                    if (finalHistory != previousHistory) {
                        hooks.onAccuracyCaptured()
                    }
                    if (!isCurrent(expectedGeneration, city.id)) return@launch

                    val currentSettings = uiState.value.settings
                    val selectedAccuracyMetric = uiState.value.selectedAccuracyMetric
                    val (comparison, accuracySummary, updatedGlance) = withContext(computeDispatcher) {
                        // The hour may have changed since the request.
                        val shownAt = System.currentTimeMillis()
                        val comp = hooks.compare(city, merged, currentSettings, shownAt, finalHistory, cacheTimestamp)
                        val accSummary = hooks.summarize(finalHistory, city.name, selectedAccuracyMetric, currentSettings)
                        val glance = CityGlanceEngine.computeGlance(
                            city = city,
                            forecasts = merged.values,
                            enabledModels = currentSettings.enabledModels,
                            fetchedAtMillis = cacheTimestamp,
                            nowMillis = shownAt,
                        )
                        Triple(comp, accSummary, glance)
                    }
                    if (!isCurrent(expectedGeneration, city.id)) return@launch

                    memory.updateForecasts(city.id, merged, mergeResult.failedModels, cacheTimestamp)
                    memory.updateAccuracyHistory(city.id, finalHistory)

                    uiState.update { state ->
                        val nextGlances = if (updatedGlance != null) {
                            CityStateReducer.filterGlancesForRetainedCities(
                                glances = state.cityGlances + (city.id to updatedGlance),
                                savedCities = state.savedCities,
                                currentLocationCity = state.currentLocationCity,
                                activeCity = state.activeCity,
                                deletedCityIds = hooks.deletedCityIds(),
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
                    if (uiState.value.settings != currentSettings) hooks.recompute()
                }

                // If the user enabled additional models mid-refresh, fetch only the ones not on their way already.
                val onTheirWay = if (missingModelsJob?.isActive == true) missingModels else emptySet()
                // A dropped AEMET forecast is asked for again, unless the current key was answered.
                val answered = if (isAemetKeyNew) fetched.keys else response.keys
                val newlyMissing = eligibleMissingModels(city, uiState.value.settings.enabledModels) - answered - onTheirWay
                if (newlyMissing.isNotEmpty() && isCurrent(expectedGeneration, city.id)) {
                    fetchMissing(city, newlyMissing, expectedGeneration = expectedGeneration)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                recoveryGate.markFailure()
                if (isCurrent(expectedGeneration, city.id)) {
                    uiState.update { state ->
                        state.copy(
                            isRefreshing = missingModelsJob?.isActive == true,
                            errorMessage = if (state.comparisonData == null) {
                                "Could not load forecast data."
                            } else {
                                "Couldn't refresh"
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
                uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    /** What the refresh in progress brings, if any. A new AEMET key needs its own request. */
    private fun refreshing(): Set<WeatherModel> = when {
        forecastRefreshJob?.isActive != true -> emptySet()
        refreshKey == aemetApiKey() -> refreshingModels
        else -> refreshingModels - WeatherModel.AEMET
    }

    fun fetchMissing(city: City, models: Set<WeatherModel>, expectedGeneration: Long) {
        missingModelsJob?.cancel()
        missingModelsJob = scope.launch {
            if (!isCurrent(expectedGeneration, city.id)) return@launch
            // Include all currently enabled missing models so rapid multi-toggles never drop an earlier toggle.
            val targets = eligibleMissingModels(city, uiState.value.settings.enabledModels + models) - refreshing()
            missingModels = targets
            if (targets.isEmpty()) {
                // Nothing to add, but the job cancelled above may have left the indicator on.
                uiState.update { it.copy(isRefreshing = forecastRefreshJob?.isActive == true) }
                return@launch
            }
            uiState.update { it.copy(isRefreshing = true) }
            try {
                val nowMillis = System.currentTimeMillis()
                val requestKey = aemetApiKey()
                val response = fetchForecasts(city, targets, nowMillis, requestKey)
                val fetched = withoutOutdatedAemet(response, requestKey, aemetApiKey(), isKeyAnswered = !isAemetKeyNew)
                if (!isCurrent(expectedGeneration, city.id)) {
                    return@launch
                }
                noteAnswers(fetched, requestKey)
                if (fetched.isEmpty()) {
                    uiState.update { it.copy(isRefreshing = forecastRefreshJob?.isActive == true) }
                    return@launch
                }
                memory.mergeLock.withLock {
                    val latestBaseline = memory.forecastsFor(city.id)
                    val mergeResult = ForecastSwrMerger.merge(
                        baseline = latestBaseline,
                        fetched = fetched,
                        nowMillis = nowMillis,
                        knownSecrets = hooks.knownSecrets(),
                    )
                    val nextFailures = LinkedHashMap(memory.failuresFor(city.id))
                    for ((model, forecast) in fetched) {
                        if (forecast.error == null && forecast.points.isNotEmpty()) {
                            nextFailures.remove(model)
                        } else {
                            mergeResult.failedModels[model]?.let { nextFailures[model] = it }
                        }
                    }
                    memory.updateFailureReasons(city.id, nextFailures)
                    val enabledNow = uiState.value.settings.enabledModels
                    // After a refresh that failed, one more model does not make the others current.
                    val recovered = mergeResult.refreshedModelCount > 0 && enabledNow.none { it in nextFailures }
                    // The time of the last refresh of the whole city, which a few models do not change.
                    val cacheTimestamp = memory.refreshedAtFor(city.id) ?: mergeResult.cacheTimestampMillis

                    if (mergeResult.allFetchedFailed) {
                        recoveryGate.markFailure()
                    } else if (recovered) {
                        recoveryGate.clearFailure()
                    }

                    val combined = mergeResult.mergedForecasts
                    // Never overwrite valid cache timestamps when toggled models fail offline.
                    if (mergeResult.refreshedModelCount > 0 || mergeResult.droppedModels.isNotEmpty()) {
                        appStore.writeForecastCache(city.id, combined.values, cacheTimestamp)
                        if (!isCurrent(expectedGeneration, city.id)) return@launch
                        hooks.onForecastsSaved()
                    }
                    val finalHistory = if (mergeResult.refreshedModelCount > 0) {
                        appStore.updateAccuracyHistory(city.id) { existing ->
                            AccuracyEngine.capture(existing, combined, nowMillis)
                        }
                    } else {
                        memory.accuracyFor(city.id)
                    }
                    if (!isCurrent(expectedGeneration, city.id)) return@launch

                    val currentSettings = uiState.value.settings
                    val selectedAccuracyMetric = uiState.value.selectedAccuracyMetric
                    val (comparison, accuracySummary, updatedGlance) = withContext(computeDispatcher) {
                        // The hour may have changed since the request.
                        val shownAt = System.currentTimeMillis()
                        val comp = hooks.compare(city, combined, currentSettings, shownAt, finalHistory, cacheTimestamp)
                        val accSummary = hooks.summarize(finalHistory, city.name, selectedAccuracyMetric, currentSettings)
                        val glance = CityGlanceEngine.computeGlance(
                            city = city,
                            forecasts = combined.values,
                            enabledModels = currentSettings.enabledModels,
                            fetchedAtMillis = cacheTimestamp,
                            nowMillis = shownAt,
                        )
                        Triple(comp, accSummary, glance)
                    }
                    if (!isCurrent(expectedGeneration, city.id)) return@launch

                    if (mergeResult.refreshedModelCount > 0) {
                        memory.updateForecasts(city.id, combined, nextFailures, cacheTimestamp)
                    } else {
                        memory.updateForecasts(city.id, combined, nextFailures)
                    }
                    memory.updateAccuracyHistory(city.id, finalHistory)
                    uiState.update { state ->
                        val nextGlances = if (updatedGlance != null) {
                            CityStateReducer.filterGlancesForRetainedCities(
                                glances = state.cityGlances + (city.id to updatedGlance),
                                savedCities = state.savedCities,
                                currentLocationCity = state.currentLocationCity,
                                activeCity = state.activeCity,
                                deletedCityIds = hooks.deletedCityIds(),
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
                    if (uiState.value.settings != currentSettings) hooks.recompute()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                recoveryGate.markFailure()
                if (isCurrent(expectedGeneration, city.id)) {
                    uiState.update { it.copy(isRefreshing = forecastRefreshJob?.isActive == true) }
                }
            }
        }
        clearRefreshingWhenIdle(missingModelsJob, expectedGeneration)
    }

    /** Takes AEMET out of the forecasts in memory and on disk, after any merge in progress. */
    suspend fun removeAemet(city: City) {
        memory.mergeLock.withLock {
            val activeForecasts = memory.forecastsFor(city.id)
            if (WeatherModel.AEMET in activeForecasts) {
                val trimmed = activeForecasts - WeatherModel.AEMET
                val refreshedAt = memory.refreshedAtFor(city.id).takeIf { trimmed.isNotEmpty() }
                memory.updateForecasts(city.id, trimmed, memory.failuresFor(city.id) - WeatherModel.AEMET, refreshedAt)
                if (city.id !in hooks.deletedCityIds()) {
                    if (trimmed.isEmpty()) {
                        appStore.deleteForecastCache(city.id)
                    } else {
                        appStore.writeForecastCache(
                            city.id,
                            trimmed.values,
                            refreshedAt ?: System.currentTimeMillis(),
                        )
                    }
                }
                hooks.recompute()
            }
        }
    }

    companion object {
        /**
         * Drops an AEMET answer when its key was removed during the request, and when it was changed: if the answer is
         * a refusal, or if the current key was answered already ([isKeyAnswered]).
         */
        fun withoutOutdatedAemet(
            response: Map<WeatherModel, ModelForecast>,
            requestKey: String,
            currentKey: String,
            isKeyAnswered: Boolean = false,
        ): Map<WeatherModel, ModelForecast> {
            val refused = response[WeatherModel.AEMET]?.error == AemetClient.INVALID_KEY_ERROR
            val outdated = requestKey != currentKey && (currentKey.isEmpty() || refused || isKeyAnswered)
            return if (outdated) response - WeatherModel.AEMET else response
        }

        /** AEMET only covers Spain and needs a key. */
        private fun canFetch(model: WeatherModel, city: City, aemetApiKey: String): Boolean =
            model != WeatherModel.AEMET || (aemetApiKey.isNotEmpty() && AemetCoverage.isInSpain(city))

        /**
         * What a city needs when it is opened. A recent cache can still lack models, if the app closed after one of
         * two overlapping fetches; the others in it are current, so only those are fetched.
         */
        fun needs(
            city: City,
            enabled: Set<WeatherModel>,
            cached: CachedCityForecast?,
            nowMillis: Long,
            aemetApiKey: String,
        ): Needs {
            val usable = cached?.forecasts.orEmpty().any { it.model in enabled && it.error == null && it.points.isNotEmpty() }
            if (cached == null || !usable || nowMillis - cached.fetchedAtMillis > AppStore.FRESH_CACHE_AGE_MILLIS) return Needs.ALL
            // A model that failed is in the cache too, with its error. Counting it here would retry it at every launch.
            val lacking = enabled - cached.forecasts.map { it.model }.toSet()
            return if (lacking.any { canFetch(it, city, aemetApiKey) }) Needs.MISSING else Needs.NOTHING
        }
    }

    enum class Needs { NOTHING, MISSING, ALL }
}
