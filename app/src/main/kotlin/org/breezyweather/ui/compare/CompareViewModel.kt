/*
 * This file is part of Skysplit, a fork of Breezy Weather.
 *
 * Skysplit is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Skysplit is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Skysplit. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.ui.compare

import android.app.Application
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import breezyweather.data.location.LocationRepository
import breezyweather.data.weather.WeatherRepository
import breezyweather.domain.location.model.Location
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.breezyweather.domain.compare.AccuracyReport
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.CompareSelection
import org.breezyweather.domain.compare.ModelForecast
import org.breezyweather.domain.compare.OutdoorPreset
import org.breezyweather.domain.compare.OutdoorPresetStore
import org.breezyweather.domain.compare.toPrimaryForecast
import org.breezyweather.sources.SourceManager
import org.breezyweather.sources.compare.AccuracyRepository
import org.breezyweather.sources.compare.CompareRepository
import org.breezyweather.sources.compare.ModelStatus
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CompareViewModel @Inject constructor(
    application: Application,
    private val locationRepository: LocationRepository,
    private val weatherRepository: WeatherRepository,
    private val sourceManager: SourceManager,
    private val compareRepository: CompareRepository,
    private val compareSelection: CompareSelection,
    private val accuracyRepository: AccuracyRepository,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private class Target(
        val location: Location,
        val models: List<CompareModel>,
        val primaryForecast: ModelForecast?,
    ) {
        val modelIds = models.map { it.id }

        /**
         * The main source is updated with the rest of the app
         */
        val fetchableIds = models.filter { !it.isPrimary }.map { it.id }
    }

    private val _locations = MutableStateFlow<List<Location>>(emptyList())
    val locations: StateFlow<List<Location>> = _locations.asStateFlow()

    private val target = MutableStateFlow<Target?>(null)

    private val now = MutableStateFlow(getCompareNow())

    private val mutableOptions = MutableStateFlow(restoreOptions())
    internal val options: StateFlow<CompareOptions> = mutableOptions.asStateFlow()

    /**
     * Only matters here, so it has its own file rather than being one of the settings of the app
     */
    private val outdoorPresetStore = application
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        .let { preferences ->
            OutdoorPresetStore(
                read = { preferences.getString(KEY_OUTDOOR_PRESET, null) },
                write = { preferences.edit().putString(KEY_OUTDOOR_PRESET, it).apply() }
            )
        }

    /**
     * Activity the best outdoor window is for
     */
    val outdoorPreset: StateFlow<OutdoorPreset> = outdoorPresetStore.preset

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    internal val data: StateFlow<CompareData?> = target
        .filterNotNull()
        .flatMapLatest { target ->
            combine(
                compareRepository.getStatuses(target.location.compareCoordinates),
                compareSelection.modelIds,
                now
            ) { statuses, selectedIds, now ->
                CompareData.create(
                    location = target.location,
                    models = target.models,
                    selectedIds = selectedIds,
                    statuses = target.primaryForecast?.let {
                        statuses + (CompareModel.PRIMARY_ID to ModelStatus(forecast = it))
                    } ?: statuses,
                    now = now
                )
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val mutableTab = MutableStateFlow(
        CompareTab.available.firstOrNull { it.name == savedStateHandle.get<String>(KEY_TAB) } ?: CompareTab.MODELS
    )
    internal val tab: StateFlow<CompareTab> = mutableTab.asStateFlow()

    /**
     * Hour to show in the chart as soon as possible
     */
    val focusTime: StateFlow<Long?> = savedStateHandle.getStateFlow(CompareActivity.KEY_FOCUS_TIME, null)

    /**
     * Only with models that can be displayed for this location. Null as long as it’s loading.
     */
    internal val accuracy: StateFlow<AccuracyReport?> = target
        .filterNotNull()
        .flatMapLatest { target ->
            val idsByAccuracyId = target.modelIds.associateBy {
                AccuracyRepository.accuracyIdOf(it, target.location.forecastSource)
            }
            accuracyRepository.getReport(target.location.compareCoordinates).map { report ->
                report?.filter(idsByAccuracyId.keys)?.let {
                    it.copy(
                        models = it.models.map { model ->
                            model.copy(modelId = idsByAccuracyId.getValue(model.modelId))
                        }
                    )
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        viewModelScope.launch {
            _locations.value = locationRepository.getAllLocations(withParameters = false)
        }
        selectLocation(savedStateHandle[CompareActivity.KEY_FORMATTED_LOCATION_ID])
        viewModelScope.launch {
            // Only fetches what is missing or outdated
            combine(target.filterNotNull(), compareSelection.modelIds, ::Pair).collectLatest { (target, selectedIds) ->
                compareRepository.refresh(
                    target.location.compareCoordinates,
                    target.fetchableIds.filter { it in selectedIds }
                )
            }
        }
    }

    private var locationJob: Job? = null

    fun selectLocation(formattedId: String?) {
        locationJob?.cancel()
        locationJob = viewModelScope.launch {
            val location = formattedId?.let { locationRepository.getLocation(it, withParameters = true) }
                ?: locationRepository.getFirstLocation(withParameters = true)
                ?: return@launch
            savedStateHandle[CompareActivity.KEY_FORMATTED_LOCATION_ID] = location.formattedId
            val weather = weatherRepository.getWeatherByLocationId(
                location.formattedId,
                // Theme depends on sunrise and sunset
                withDaily = true,
                withHourly = true,
                withMinutely = false,
                withAlerts = false,
                withNormals = false
            )
            val primaryForecast = weather?.toPrimaryForecast(location.forecastSource)
            target.value = Target(
                location = location.copy(weather = weather),
                models = location.getCompareModels(
                    primaryName = primaryForecast?.let { sourceManager.getSource(location.forecastSource)?.name }
                ),
                primaryForecast = primaryForecast
            ).also { target ->
                // Independent of the screen, as there may be something to fetch
                viewModelScope.launch {
                    accuracyRepository.record(target.location)
                    accuracyRepository.verify(target.location.compareCoordinates)
                }
            }
        }
    }

    internal fun selectTab(tab: CompareTab) {
        mutableTab.value = tab
        savedStateHandle[KEY_TAB] = tab.name
    }

    fun onFocusHandled() {
        savedStateHandle[CompareActivity.KEY_FOCUS_TIME] = null
    }

    /**
     * @param force also fetch models that are up-to-date
     */
    fun refresh(force: Boolean) {
        now.value = getCompareNow()
        val target = target.value ?: return
        viewModelScope.launch {
            if (force) _isRefreshing.value = true
            try {
                compareRepository.refresh(
                    target.location.compareCoordinates,
                    target.fetchableIds.filter { it in compareSelection.modelIds.value },
                    force
                )
            } finally {
                if (force) _isRefreshing.value = false
            }
        }
    }

    /**
     * @return false if it’s the last model that is still selected
     */
    fun toggleModel(modelId: String): Boolean {
        val target = target.value ?: return false
        return compareSelection.toggle(modelId, target.modelIds)
    }

    fun setOutdoorPreset(preset: OutdoorPreset) = outdoorPresetStore.select(preset)

    internal fun setPreset(preset: ComparePreset) = updateOptions { CompareOptions(preset) }
    internal fun setMetric(metric: CompareMetric) = updateOptions { it.withMetric(metric) }
    internal fun setStepHours(stepHours: Int) = updateOptions { it.copy(stepHours = stepHours) }

    private fun updateOptions(transform: (CompareOptions) -> CompareOptions) {
        mutableOptions.update(transform)
        mutableOptions.value.let {
            savedStateHandle[KEY_METRIC] = it.metric.name
            savedStateHandle[KEY_STEP_HOURS] = it.stepHours
            savedStateHandle[KEY_SECONDARY_METRIC] = it.secondaryMetric?.name
        }
    }

    private fun restoreOptions(): CompareOptions {
        fun getMetric(key: String) = savedStateHandle.get<String>(key)?.let { name ->
            CompareMetric.entries.firstOrNull { it.name == name }
        }

        return CompareOptions(
            metric = getMetric(KEY_METRIC)
                // Hour by hour, as it’s about a given hour
                ?: return getMetric(CompareActivity.KEY_FOCUS_METRIC)
                    ?.let { CompareOptions().withMetric(it).copy(stepHours = 1) }
                    ?: CompareOptions(),
            stepHours = savedStateHandle[KEY_STEP_HOURS] ?: 1,
            secondaryMetric = getMetric(KEY_SECONDARY_METRIC)
        )
    }

    companion object {
        private const val KEY_TAB = "TAB"
        private const val KEY_METRIC = "METRIC"
        private const val KEY_STEP_HOURS = "STEP_HOURS"
        private const val KEY_SECONDARY_METRIC = "SECONDARY_METRIC"

        private const val PREFERENCES_NAME = "compare"
        private const val KEY_OUTDOOR_PRESET = "outdoor_preset"
    }
}
