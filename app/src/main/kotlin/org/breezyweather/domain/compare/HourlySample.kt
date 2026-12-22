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

package org.breezyweather.domain.compare

/**
 * Values of a model for a given hour, or a longer period when hours are grouped
 * See [ForecastPoint] for units
 */
data class HourlySample(
    val temperature: Double? = null,
    val windSpeed: Double? = null,
    val windGusts: Double? = null,
    val windDirection: Double? = null,
    val precipitation: Double? = null,
    val precipitationProbability: Double? = null,
    val cloudCover: Double? = null,
    val humidity: Double? = null,
    /**
     * Forecast step this hour belongs to, when it’s longer than an hour. The amount is known, but not when it falls:
     * 0.2 mm in 3 hours are spread as 0.07 mm per hour in [precipitation], whereas an hourly model gives 0.2 mm for one
     * of these hours.
     */
    val precipitationStep: PrecipitationStep? = null,
) {
    /**
     * Amount telling whether rain is forecast, whatever the step of the model is. Don’t add these values up: use
     * [precipitation] instead.
     */
    val rainAmount: Double?
        get() = precipitation?.let { maxOf(it, precipitationStep?.total ?: it) }

    operator fun get(metric: CompareMetric): Double? = when (metric) {
        CompareMetric.TEMPERATURE -> temperature
        CompareMetric.WIND -> windSpeed
        CompareMetric.PRECIPITATION -> precipitation
        CompareMetric.CLOUD_COVER -> cloudCover
        CompareMetric.HUMIDITY -> humidity
    }

    val isEmpty: Boolean
        get() = CompareMetric.entries.all { this[it] == null }

    companion object {
        /**
         * Precipitation is added up, and we keep the strongest gusts and the highest probability of the period.
         * Other values are those at the beginning of the period.
         */
        fun merge(samples: List<HourlySample?>): HourlySample? {
            val first = samples.firstOrNull() ?: return null
            if (samples.size == 1) return first
            val others = samples.filterNotNull()
            return first.copy(
                windGusts = others.mapNotNull { it.windGusts }.maxOrNull(),
                // Don’t pretend it’s going to be dry when we don’t know about the whole period
                precipitation = others.mapNotNull { it.precipitation }
                    .takeIf { it.size == samples.size }
                    ?.sum(),
                precipitationStep = others.mapNotNull { it.precipitationStep }.maxByOrNull { it.total },
                precipitationProbability = others.mapNotNull { it.precipitationProbability }.maxOrNull()
            )
        }
    }
}

enum class CompareMetric {
    TEMPERATURE,
    WIND,
    PRECIPITATION,
    CLOUD_COVER,
    HUMIDITY,
}
