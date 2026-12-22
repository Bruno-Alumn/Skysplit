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

import breezyweather.data.location.LocationRepository
import breezyweather.data.weather.WeatherRepository
import breezyweather.domain.location.model.Location
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.CompareSelection
import org.breezyweather.domain.compare.toPrimaryForecast
import org.breezyweather.sources.SourceManager
import org.breezyweather.sources.compare.CompareRepository
import org.breezyweather.sources.compare.ModelStatus
import javax.inject.Inject

/**
 * Comparison for the first location, when no screen is displayed
 */
class CompareDataLoader @Inject constructor(
    private val locationRepository: LocationRepository,
    private val weatherRepository: WeatherRepository,
    private val sourceManager: SourceManager,
    private val compareRepository: CompareRepository,
    private val compareSelection: CompareSelection,
) {
    suspend fun getFirstLocation(): Location? = locationRepository.getFirstLocation(withParameters = true)?.let {
        it.copy(
            weather = weatherRepository.getWeatherByLocationId(
                it.formattedId,
                withDaily = false,
                withHourly = true,
                withMinutely = false,
                withAlerts = false,
                withNormals = false
            )
        )
    }

    /**
     * Fetches forecasts that are outdated
     */
    suspend fun refresh(location: Location, force: Boolean = false) {
        // If coordinates are not known yet
        if (!location.isUsable) return
        compareRepository.refresh(location.compareCoordinates, getModelIds(location), force)
    }

    /**
     * Whether there is something to display, without fetching anything
     */
    suspend fun isCached(location: Location): Boolean {
        return compareRepository.getCached(location.compareCoordinates, getModelIds(location)).isNotEmpty()
    }

    /**
     * Only from what is already on the device
     */
    internal suspend fun load(location: Location): CompareData {
        val primaryForecast = location.weather?.toPrimaryForecast(location.forecastSource)
        val statuses = compareRepository.getCached(location.compareCoordinates, getModelIds(location))
            .mapValues { ModelStatus(forecast = it.value) }
        return CompareData.create(
            location = location,
            models = location.getCompareModels(
                primaryName = primaryForecast?.let { sourceManager.getSource(location.forecastSource)?.name }
            ),
            selectedIds = compareSelection.modelIds.value,
            statuses = primaryForecast?.let {
                statuses + (CompareModel.PRIMARY_ID to ModelStatus(forecast = it))
            } ?: statuses,
            now = getCompareNow(),
            daysAfterToday = 2
        )
    }

    private fun getModelIds(location: Location) = location.getCompareModels(primaryName = null)
        .map { it.id }
        .filter { it in compareSelection.modelIds.value }
}
