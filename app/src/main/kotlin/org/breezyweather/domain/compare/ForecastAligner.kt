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

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Aligns forecasts having different steps on the same hours, so that they can be compared
 */
object ForecastAligner {

    /**
     * Beyond that, we would be making up data
     */
    private const val MAX_INTERPOLATION_GAP = 6 * HOUR_IN_MILLIS

    /**
     * @return a list of the size of [grid]. Hours for which the model has no data are null.
     */
    fun align(forecast: ModelForecast, grid: TimeGrid): List<HourlySample?> {
        val points = forecast.points
        if (points.isEmpty()) return List(grid.size) { null }

        // Index of the last point starting at or before the current hour
        var cursor = -1
        return grid.indices.map { index ->
            val time = grid.timeAt(index)
            while (cursor + 1 < points.size && points[cursor + 1].time <= time) cursor++

            val previous = points.getOrNull(cursor)
            val next = points.getOrNull(cursor + 1)
            HourlySample(
                temperature = interpolate(time, previous, next, ForecastPoint::temperature),
                windSpeed = interpolate(time, previous, next, ForecastPoint::windSpeed),
                windGusts = interpolate(time, previous, next, ForecastPoint::windGusts),
                windDirection = interpolateDirection(time, previous, next),
                precipitation = accumulate(points, cursor, time),
                precipitationProbability = points.overlapping(cursor, time)
                    .mapNotNull { it.precipitationProbability }
                    .maxOrNull(),
                cloudCover = interpolate(time, previous, next, ForecastPoint::cloudCover),
                humidity = interpolate(time, previous, next, ForecastPoint::humidity),
                precipitationStep = points.overlapping(cursor, time)
                    .mapNotNull { it.longStep }
                    .maxByOrNull { it.total }
            ).takeUnless { it.isEmpty }
        }
    }

    private inline fun interpolate(
        time: Long,
        previous: ForecastPoint?,
        next: ForecastPoint?,
        value: (ForecastPoint) -> Double?,
    ): Double? {
        if (previous == null) return null
        val from = value(previous) ?: return null
        if (previous.time == time) return from
        val to = next?.let(value) ?: return null
        if (next.time - previous.time > MAX_INTERPOLATION_GAP) return null
        return from + (to - from) * (time - previous.time) / (next.time - previous.time)
    }

    /**
     * Takes the shortest way: halfway between 350° and 10° is 0°, not 180°
     */
    private fun interpolateDirection(time: Long, previous: ForecastPoint?, next: ForecastPoint?): Double? {
        if (previous == null) return null
        val from = previous.windDirection ?: return null
        if (previous.time == time) return from
        val to = next?.windDirection ?: return null
        if (next.time - previous.time > MAX_INTERPOLATION_GAP) return null
        val difference = ((to - from) % 360 + 540) % 360 - 180
        return (from + difference * (time - previous.time) / (next.time - previous.time) + 360) % 360
    }

    /**
     * Precipitation is a total over a period, so it is spread evenly over the hours of that period instead of being
     * interpolated
     */
    private fun accumulate(points: List<ForecastPoint>, cursor: Int, time: Long): Double? {
        var total = 0.0
        var covered = 0L
        points.overlapping(cursor, time).forEach { point ->
            val amount = point.precipitation ?: return@forEach
            val overlap = min(point.precipitationEnd, time + HOUR_IN_MILLIS) - max(point.time, time)
            total += amount * overlap / (point.precipitationEnd - point.time)
            covered += overlap
        }
        return total.takeIf { covered * 2 >= HOUR_IN_MILLIS }
    }

    private val ForecastPoint.longStep: PrecipitationStep?
        get() = precipitationStep
            ?: precipitation?.takeIf { precipitationHours > 1 }?.let { PrecipitationStep(time, precipitationHours, it) }

    private val ForecastPoint.precipitationEnd: Long
        get() = time + max(1, precipitationHours) * HOUR_IN_MILLIS

    /**
     * Points for which the precipitation period includes a part of the hour starting at [time]
     * Periods don’t overlap each other, so there are at most two of them
     */
    private fun List<ForecastPoint>.overlapping(cursor: Int, time: Long): List<ForecastPoint> {
        return listOfNotNull(
            getOrNull(cursor)?.takeIf { it.precipitationEnd > time },
            getOrNull(cursor + 1)?.takeIf { it.time < time + HOUR_IN_MILLIS }
        )
    }

    /**
     * Average of directions, weighted by speed
     *
     * @param winds direction (in degrees) to speed
     * @return null if there is no dominant direction
     */
    fun averageDirection(winds: List<Pair<Double, Double>>): Double? {
        if (winds.isEmpty()) return null
        // Direction still matters when all models forecast calm wind
        val weighted = if (winds.any { it.second > 0 }) winds else winds.map { it.first to 1.0 }
        val x = weighted.sumOf { (direction, speed) -> cos(direction * PI / 180) * speed }
        val y = weighted.sumOf { (direction, speed) -> sin(direction * PI / 180) * speed }
        if (x * x + y * y < 1e-9) return null
        return (atan2(y, x) * 180 / PI + 360) % 360
    }
}
