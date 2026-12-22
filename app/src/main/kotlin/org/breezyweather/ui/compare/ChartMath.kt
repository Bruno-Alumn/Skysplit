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

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

internal object ChartMath {

    /**
     * @return round values, evenly spaced, the first and the last of which include [min] and [max]
     */
    fun niceTicks(min: Double, max: Double, maxIntervals: Int = 4): List<Double> {
        if (max <= min) return listOf(min, min + 1)
        val roughStep = (max - min) / maxIntervals
        val magnitude = 10.0.pow(floor(log10(roughStep)))
        for (factor in STEP_FACTORS) {
            val step = factor * magnitude
            val first = floor(min / step + EPSILON).toLong()
            val last = ceil(max / step - EPSILON).toLong()
            if (last - first <= maxIntervals) return (first..last).map { it * step }
        }
        return listOf(min, max)
    }

    /**
     * Slopes for a smooth curve which goes through all points without going beyond them: rain never gets negative, and
     * there are no peaks that no model forecasts.
     *
     * Fritsch–Carlson method, for points that are evenly spaced by 1
     */
    fun monotoneSlopes(values: List<Double>): DoubleArray {
        val slopes = DoubleArray(values.size)
        if (values.size < 2) return slopes
        val deltas = DoubleArray(values.size - 1) { values[it + 1] - values[it] }
        slopes[0] = deltas.first()
        slopes[values.size - 1] = deltas.last()
        for (i in 1 until values.size - 1) {
            slopes[i] = if (deltas[i - 1] * deltas[i] <= 0) 0.0 else (deltas[i - 1] + deltas[i]) / 2
        }
        for (i in deltas.indices) {
            // Each end can’t be steeper than 3 times the segment
            val limit = 3 * abs(deltas[i])
            slopes[i] = slopes[i].coerceIn(-limit, limit)
            slopes[i + 1] = slopes[i + 1].coerceIn(-limit, limit)
        }
        return slopes
    }

    /**
     * @return ranges of consecutive indices for which there is a value
     */
    fun <T> segments(values: List<T?>): List<IntRange> {
        val segments = mutableListOf<IntRange>()
        var start = -1
        for (i in 0..values.size) {
            val hasValue = i < values.size && values[i] != null
            if (hasValue && start == -1) {
                start = i
            } else if (!hasValue && start != -1) {
                segments.add(start until i)
                start = -1
            }
        }
        return segments
    }

    private val STEP_FACTORS = listOf(1.0, 2.0, 2.5, 5.0, 10.0, 20.0, 25.0, 50.0)
    private const val EPSILON = 1e-9
}
