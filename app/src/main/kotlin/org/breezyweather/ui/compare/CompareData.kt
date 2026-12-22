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

import breezyweather.domain.location.model.Location
import org.breezyweather.BuildConfig
import org.breezyweather.domain.compare.CompareInsights
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.ModelComparison
import org.breezyweather.domain.compare.ModelForecast
import org.breezyweather.domain.compare.OutdoorWindow
import org.breezyweather.domain.compare.TimeGrid
import org.breezyweather.domain.compare.hasDistinctPrimarySource
import org.breezyweather.sources.compare.CompareCoordinates
import org.breezyweather.sources.compare.CompareRepository
import org.breezyweather.sources.compare.ModelStatus
import org.shredzone.commons.suncalc.SunPosition
import java.util.Date

/**
 * Data only depends on the current hour and day, so don’t compute it again more often. Some time zones have an offset of
 * 15 minutes.
 */
private const val NOW_PRECISION = 900_000L

internal fun getCompareNow(): Long = System.currentTimeMillis() / NOW_PRECISION * NOW_PRECISION

internal val Location.compareCoordinates: CompareCoordinates
    get() = CompareCoordinates(latitude, longitude)

/**
 * Models that can be compared for this location
 *
 * @param primaryName name of the main source
 */
internal fun Location.getCompareModels(primaryName: String?): List<CompareModel> {
    return buildList {
        CompareModel.catalog.forEach { model ->
            // The server-side code of MET Norway is not libre, so the source is not in this flavor
            if (model != CompareModel.MET_NORWAY || BuildConfig.FLAVOR != "freenet") add(model)
        }
        if (primaryName != null && hasDistinctPrimarySource) add(CompareModel.primary(primaryName))
    }
}

/**
 * Everything needed to display the comparison, so that switching between metrics, days and steps is instantaneous
 */
internal class CompareData(
    val location: Location,
    /**
     * All models that can be selected
     */
    val models: List<CompareModel>,
    val selectedIds: Set<String>,
    val statuses: Map<String, ModelStatus>,
    val comparison: ModelComparison,
    val days: List<TimeGrid.DayRange>,
    /**
     * Whether it’s the day, for each hour of the grid
     */
    val daylight: List<Boolean>,
    val bestWindow: OutdoorWindow?,
) {
    /**
     * Only models that are selected, and for which we have something to display
     */
    val displayedModels: List<CompareModel> = models.filter { it.id in comparison.samples }

    val isEmpty: Boolean
        get() = displayedModels.isEmpty()

    private val selectedStatuses = models.filter { it.id in selectedIds }.mapNotNull { statuses[it.id] }

    val isLoading: Boolean = selectedStatuses.any { it.isLoading }

    /**
     * Whether there are selected models that nobody requested yet. The selection is common to all locations, so there may
     * also be no model to request for this one.
     */
    val isWaitingForRequest: Boolean = models.any { it.id in selectedIds && !it.isPrimary && statuses[it.id] == null }

    /**
     * Oldest forecast being displayed. The main source has its own schedule.
     */
    val lastUpdate: Long? = displayedModels.filter { !it.isPrimary }.mapNotNull { statuses[it.id]?.forecast?.fetchedAt }
        .minOrNull()

    val hourlyColumns: List<ModelComparison.Column> by lazy { comparison.toColumns(1, location.timeZone) }
    val threeHourColumns: List<ModelComparison.Column> by lazy { comparison.toColumns(3, location.timeZone) }

    fun getColumns(stepHours: Int) = if (stepHours == 1) hourlyColumns else threeHourColumns

    fun dayOffsetAt(index: Int): Int = days.lastOrNull { it.firstIndex <= index }?.offset ?: 0
    fun dayOffsetAt(time: Long): Int = dayOffsetAt(((time - comparison.grid.start) / 3_600_000L).toInt())

    companion object {
        const val DAYS_AFTER_TODAY = 5

        /**
         * @param statuses must include the main source of the location, if it’s one of the [models]
         */
        fun create(
            location: Location,
            models: List<CompareModel>,
            selectedIds: Set<String>,
            statuses: Map<String, ModelStatus>,
            now: Long,
            daysAfterToday: Int = DAYS_AFTER_TODAY,
        ): CompareData {
            val grid = TimeGrid.create(now, location.timeZone, daysAfterToday)
            val forecasts = models
                .filter { it.id in selectedIds }
                .mapNotNull { statuses[it.id]?.forecast?.takeIf { forecast -> forecast.isUsable(now) } }
            val comparison = ModelComparison.create(forecasts, grid).let { comparison ->
                // Don’t display models that have nothing for this period
                val samples = comparison.samples.filterValues { hours -> hours.any { it != null } }
                if (samples.size == comparison.samples.size) comparison else comparison.copy(samples = samples)
            }
            val daylight = getDaylight(location, grid)
            return CompareData(
                location = location,
                models = models,
                selectedIds = selectedIds,
                statuses = statuses,
                comparison = comparison,
                days = grid.toDays(location.timeZone),
                daylight = daylight,
                bestWindow = CompareInsights.findBestOutdoorWindow(comparison) { time ->
                    daylight[((time - grid.start) / 3_600_000L).toInt()]
                }
            )
        }

        private fun ModelForecast.isUsable(now: Long): Boolean {
            return modelId == CompareModel.PRIMARY_ID || now - fetchedAt < CompareRepository.MAX_AGE
        }

        /**
         * Data is updated each time a model is available, but daylight doesn’t change
         */
        @Volatile
        private var lastDaylight: Triple<CompareCoordinates, TimeGrid, List<Boolean>>? = null

        private fun getDaylight(location: Location, grid: TimeGrid): List<Boolean> {
            val coordinates = location.compareCoordinates
            lastDaylight?.let { if (it.first == coordinates && it.second == grid) return it.third }
            // Middle of the hour
            return grid.indices.map { isDaylight(location, grid.timeAt(it) + 1_800_000L) }.also {
                lastDaylight = Triple(coordinates, grid, it)
            }
        }

        private fun isDaylight(location: Location, time: Long): Boolean {
            return SunPosition.compute()
                .on(Date(time))
                .at(location.latitude, location.longitude)
                .execute()
                .altitude > 0
        }
    }
}

internal enum class CompareTab {
    MODELS,
    RADAR,
    ACCURACY,
    ;

    companion object {
        /**
         * RainViewer is not libre, so the radar is not in this flavor
         */
        val available: List<CompareTab> = entries.filter { it != RADAR || BuildConfig.FLAVOR != "freenet" }
    }
}

/**
 * Combinations of settings for common uses
 */
internal enum class ComparePreset(
    val metric: CompareMetric,
    val stepHours: Int,
    /**
     * Additional metric to display in the table
     */
    val secondaryMetric: CompareMetric? = null,
) {
    ALL_ROUND(CompareMetric.TEMPERATURE, stepHours = 3, CompareMetric.PRECIPITATION),
    WIND(CompareMetric.WIND, stepHours = 1),
    RAIN(CompareMetric.PRECIPITATION, stepHours = 1),
    SKY(CompareMetric.TEMPERATURE, stepHours = 1, CompareMetric.CLOUD_COVER),
}

/**
 * What the user chose to display
 */
internal data class CompareOptions(
    val metric: CompareMetric = ComparePreset.ALL_ROUND.metric,
    val stepHours: Int = ComparePreset.ALL_ROUND.stepHours,
    val secondaryMetric: CompareMetric? = ComparePreset.ALL_ROUND.secondaryMetric,
) {
    constructor(preset: ComparePreset) : this(preset.metric, preset.stepHours, preset.secondaryMetric)

    /**
     * Null if the user changed something after choosing a preset
     */
    val preset: ComparePreset?
        get() = ComparePreset.entries.firstOrNull { CompareOptions(it) == this }

    fun withMetric(metric: CompareMetric) = copy(
        metric = metric,
        // Only makes sense with temperatures
        secondaryMetric = if (metric == CompareMetric.TEMPERATURE) {
            secondaryMetric ?: CompareMetric.PRECIPITATION
        } else {
            null
        }
    )
}
