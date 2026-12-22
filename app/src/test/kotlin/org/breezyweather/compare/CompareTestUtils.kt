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

package org.breezyweather.compare

import org.breezyweather.domain.compare.ForecastPoint
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.ModelComparison
import org.breezyweather.domain.compare.ModelForecast
import org.breezyweather.domain.compare.TimeGrid
import java.time.OffsetDateTime

internal fun String.toMillis(): Long = OffsetDateTime.parse(this).toInstant().toEpochMilli()

/**
 * A Thursday
 */
internal val START = "2026-06-18T00:00:00Z".toMillis()

internal fun hourly(
    modelId: String,
    hours: Int,
    start: Long = START,
    point: (hour: Int) -> ForecastPoint,
) = ModelForecast(
    modelId = modelId,
    fetchedAt = start,
    points = List(hours) { point(it).copy(time = start + it * HOUR_IN_MILLIS) }
)

/**
 * Nice weather, unless specified otherwise
 */
internal fun fairPoint(
    temperature: Double = 20.0,
    precipitation: Double = 0.0,
    windSpeed: Double = 2.0,
    windGusts: Double = 4.0,
) = ForecastPoint(
    time = 0L,
    temperature = temperature,
    precipitation = precipitation,
    windSpeed = windSpeed,
    windGusts = windGusts
)

internal fun compare(vararg forecasts: ModelForecast, hours: Int = 72): ModelComparison {
    return ModelComparison.create(forecasts.toList(), TimeGrid(START, hours))
}
