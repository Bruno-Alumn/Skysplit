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

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.roundToLong

/**
 * Forecast of a single weather model, as provided by its source: steps may be irregular (every hour during the first
 * days, then every 3 or 6 hours).
 *
 * All values are stored in a fixed unit (°C, m/s, mm, %). They are only converted when displayed.
 */
@Serializable
data class ModelForecast(
    @SerialName("m") val modelId: String,
    /**
     * Epoch in milliseconds
     */
    @SerialName("f") val fetchedAt: Long,
    /**
     * Sorted by time
     */
    @SerialName("p") val points: List<ForecastPoint>,
)

/**
 * Period for which a model only gives a total: we know the amount, but not when it falls
 */
@Serializable
data class PrecipitationStep(
    /**
     * Epoch in milliseconds
     */
    @SerialName("t") val start: Long,
    @SerialName("h") val hours: Int,
    /**
     * In mm
     */
    @SerialName("p") val total: Double,
)

@Serializable
data class ForecastPoint(
    /**
     * Epoch in milliseconds
     */
    @SerialName("t") val time: Long,
    /**
     * In °C
     */
    @SerialName("tt") val temperature: Double? = null,
    /**
     * In m/s
     */
    @SerialName("ws") val windSpeed: Double? = null,
    /**
     * In m/s
     */
    @SerialName("wg") val windGusts: Double? = null,
    /**
     * Direction the wind is coming from, in degrees
     */
    @SerialName("wd") val windDirection: Double? = null,
    /**
     * Total falling from [time], and during [precipitationHours], in mm
     */
    @SerialName("pp") val precipitation: Double? = null,
    @SerialName("ph") val precipitationHours: Int = 1,
    /**
     * In %. Covers the same period as [precipitation].
     */
    @SerialName("po") val precipitationProbability: Double? = null,
    /**
     * In %
     */
    @SerialName("cc") val cloudCover: Double? = null,
    /**
     * In %
     */
    @SerialName("rh") val humidity: Double? = null,
    /**
     * When the model has a longer step than this point, because its total was spread over several hours by the server
     */
    @SerialName("ps") val precipitationStep: PrecipitationStep? = null,
)

/**
 * Some models only have a total every 3 hours. Open-Meteo spreads it evenly, as if it was a model with an hourly step:
 * 0.2 mm become 0.07 mm for each hour, which looks like a dry weather. Restores the initial total.
 *
 * @param stepHours step of the model, if it’s known to be longer than an hour. Others switch to 3 hours after a few days,
 * which is guessed: they would hardly ever give the same non-zero amount 3 times in a row otherwise.
 */
fun List<ForecastPoint>.withPrecipitationSteps(stepHours: Int = 1): List<ForecastPoint> {
    val stepDuration = SPREAD_STEP_HOURS * HOUR_IN_MILLIS
    val steps = groupBy { Math.floorDiv(it.time, stepDuration) }.mapNotNull { (index, points) ->
        val amounts = points.mapNotNull { it.precipitation }
        val isSpread = amounts.size == SPREAD_STEP_HOURS &&
            points.all { it.precipitationHours == 1 } &&
            (stepHours == SPREAD_STEP_HOURS || (amounts.first() > 0 && amounts.all { it == amounts.first() }))
        if (!isSpread) return@mapNotNull null
        index to PrecipitationStep(
            start = index * stepDuration,
            hours = SPREAD_STEP_HOURS,
            // Each hour was rounded to 0.01 mm
            total = (amounts.sum() * 20).roundToLong() / 20.0
        )
    }.toMap()
    if (steps.isEmpty()) return this
    return map { it.copy(precipitationStep = steps[Math.floorDiv(it.time, stepDuration)]) }
}

private const val SPREAD_STEP_HOURS = 3
