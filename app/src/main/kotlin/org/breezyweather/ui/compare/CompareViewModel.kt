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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.CompareSelection
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.ModelForecast
import org.breezyweather.domain.compare.toPrimaryForecast
import org.breezyweather.sources.SourceManager
import org.breezyweather.sources.compare.CompareRepository
import org.breezyweather.sources.compare.ModelStatus
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CompareViewModel @Inject constructor(
    private val locationRepository: LocationRepository,
    private val weatherRepository: WeatherRepository,
    private val sourceManager: SourceManager,
    private val compareRepository: CompareRepository,
    private val compareSelection: CompareSelection,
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

    /**
     * Data only depends on the current hour, so don’t compute it again more often
     */
    private val currentHour = MutableStateFlow(System.currentTimeMillis() / HOUR_IN_MILLIS)

    private val mutableOptions = MutableStateFlow(restoreOptions())
    internal val options: StateFlow<CompareOptions> = mutableOptions.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    internal val data: StateFlow<CompareData?> = target
        .filterNotNull()
        .flatMapLatest { target ->
            combine(
                compareRepository.getStatuses(target.location.compareCoordinates),
                compareSelection.modelIds,
                currentHour
            ) { statuses, selectedIds, hour ->
                CompareData.create(
                    location = target.location,
                    models = target.models,
                    selectedIds = selectedIds,
                    statuses = target.primaryForecast?.let {
                        statuses + (CompareModel.PRIMARY_ID to ModelStatus(forecast = it))
                    } ?: statuses,
                    now = hour * HOUR_IN_MILLIS
                )
            }
        }
        .flowOn(Dispatchers.Default)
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
            val primaryForecast = weather?.toPrimaryForecast()
            target.value = Target(
                location = location.copy(weather = weather),
                models = location.getCompareModels(
                    primaryName = primaryForecast?.let { sourceManager.getSource(location.forecastSource)?.name }
                ),
                primaryForecast = primaryForecast
            )
        }
    }

    /**
     * @param force also fetch models that are up-to-date
     */
    fun refresh(force: Boolean) {
        currentHour.value = System.currentTimeMillis() / HOUR_IN_MILLIS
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
            metric = getMetric(KEY_METRIC) ?: return CompareOptions(),
            stepHours = savedStateHandle[KEY_STEP_HOURS] ?: 1,
            secondaryMetric = getMetric(KEY_SECONDARY_METRIC)
        )
    }

    companion object {
        private const val KEY_METRIC = "METRIC"
        private const val KEY_STEP_HOURS = "STEP_HOURS"
        private const val KEY_SECONDARY_METRIC = "SECONDARY_METRIC"
    }
}
