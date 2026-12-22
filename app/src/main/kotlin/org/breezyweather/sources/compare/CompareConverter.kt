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

package org.breezyweather.sources.compare

import org.breezyweather.domain.compare.ForecastPoint
import org.breezyweather.domain.compare.withPrecipitationSteps
import org.breezyweather.sources.compare.json.CompareMetNorwayResult
import org.breezyweather.sources.compare.json.CompareOpenMeteoResult

/**
 * Open-Meteo gives precipitation of the preceding hour, whereas we want it for the hour that starts
 *
 * @param stepHours of the model. It’s always converted to an hourly forecast by Open-Meteo.
 */
internal fun CompareOpenMeteoResult.toForecastPoints(stepHours: Int = 1): List<ForecastPoint> {
    val hourly = hourly ?: return emptyList()
    return hourly.time.mapIndexed { i, time ->
        ForecastPoint(
            time = time * 1000,
            temperature = hourly.temperature?.getOrNull(i),
            windSpeed = hourly.windSpeed?.getOrNull(i),
            windGusts = hourly.windGusts?.getOrNull(i),
            windDirection = hourly.windDirection?.getOrNull(i),
            precipitation = hourly.precipitation?.getOrNull(i + 1),
            precipitationProbability = hourly.precipitationProbability?.getOrNull(i + 1),
            cloudCover = hourly.cloudCover?.getOrNull(i),
            humidity = hourly.humidity?.getOrNull(i)
        )
    }.withPrecipitationSteps(stepHours).withoutEmptyEnd()
}

/**
 * MET Norway has a step of 1 hour for the first days, and then of 6 hours
 */
internal fun CompareMetNorwayResult.toForecastPoints(): List<ForecastPoint> {
    return properties?.timeseries.orEmpty()
        .sortedBy { it.time }
        .map { step ->
            val instant = step.data?.instant?.details
            val nextHour = step.data?.next1Hours?.details
            val nextHours = nextHour ?: step.data?.next6Hours?.details
            ForecastPoint(
                time = step.time.time,
                temperature = instant?.temperature,
                windSpeed = instant?.windSpeed,
                windGusts = instant?.windGusts,
                windDirection = instant?.windDirection,
                precipitation = nextHours?.precipitation,
                precipitationHours = if (nextHour != null) 1 else 6,
                precipitationProbability = nextHours?.precipitationProbability,
                cloudCover = instant?.cloudCover,
                humidity = instant?.humidity
            )
        }
        .withoutEmptyEnd()
}

/**
 * Some models only cover a few days, the remaining ones are filled with nulls
 */
private fun List<ForecastPoint>.withoutEmptyEnd() = dropLastWhile { it.temperature == null && it.windSpeed == null }
