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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

internal object ChartMath {

    /**
     * @return round values, evenly spaced, the first and the last of which include [min] and [max]
     */
    fun niceTicks(min: Double, max: Double, maxIntervals: Int = 4): List<Double> {
        if (!min.isFinite() || !max.isFinite()) return listOf(0.0, 1.0)
        if (max <= min) return listOf(min, min + 1)
        val roughStep = (max - min) / maxIntervals.coerceAtLeast(1)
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

    /**
     * Slopes of [monotoneSlopes] for each run of consecutive values, at the same indices as [values]
     */
    fun slopes(values: List<Double?>): DoubleArray {
        val slopes = DoubleArray(values.size)
        segments(values).forEach { segment ->
            monotoneSlopes(values.subList(segment.first, segment.last + 1).filterNotNull())
                .copyInto(slopes, destinationOffset = segment.first)
        }
        return slopes
    }

    /**
     * Value of a curve between two points, so that what follows the cursor stays on its line while it moves
     *
     * @param slopes see [slopes]
     * @param position index in [values], with decimals
     * @return null where the line is interrupted
     */
    fun valueAt(values: List<Double?>, slopes: DoubleArray, position: Float): Double? {
        if (values.isEmpty()) return null
        val clamped = position.coerceIn(0f, values.lastIndex.toFloat())
        val from = floor(clamped).toInt()
        val t = (clamped - from).toDouble()
        val start = values[from]
        if (t < EPSILON) return start
        val end = values.getOrNull(from + 1)
        // Nothing to follow: sticks to the closest point
        if (start == null || end == null) return if (t < 0.5) start else end
        // Cubic Hermite interpolation, which is what the curve is made of
        val t2 = t * t
        val t3 = t2 * t
        return start * (2 * t3 - 3 * t2 + 1) +
            slopes[from] * (t3 - 2 * t2 + t) +
            end * (-2 * t3 + 3 * t2) +
            slopes[from + 1] * (t3 - t2)
    }

    /**
     * @param step distance between two hours
     * @param widest width of the widest label
     * @return number of hours between two labels, for as many of them as possible without overlaps
     */
    fun labelInterval(step: Float, widest: Float, spacing: Float): Int {
        if (!step.isFinite() || step <= 0f) return LABEL_INTERVALS.last()
        return LABEL_INTERVALS.firstOrNull { it * step >= widest + spacing } ?: LABEL_INTERVALS.last()
    }

    /**
     * Height of a rain bar, from 0 to 1. Light rain is far more common than heavy rain, so the scale is not linear. A
     * drizzle doesn’t look like a downpour when it’s the only rain to display.
     *
     * @param amount in mm
     * @param peak highest amount to display, in mm
     */
    fun rainBarFraction(amount: Double, peak: Double): Float {
        if (!amount.isFinite() || !peak.isFinite() || amount < MIN_RAIN_AMOUNT) return 0f
        return sqrt(amount / max(peak, FULL_RAIN_AMOUNT)).coerceAtMost(1.0).toFloat()
    }

    /**
     * Rotation of an arrow pointing up, for it to show where the wind goes
     *
     * @param direction where the wind comes from, in degrees
     * @return between 0 and 360
     */
    fun windArrowRotation(direction: Double): Float = (((direction + 180) % 360 + 360) % 360).toFloat()

    /**
     * How much a list has to scroll for an item to be entirely visible, with a [margin] around it to see what comes
     * next
     *
     * @return 0 if there is nothing to do, a negative value to go backward
     */
    fun revealDelta(
        itemStart: Float,
        itemSize: Float,
        viewportStart: Float,
        viewportEnd: Float,
        margin: Float = 0f,
    ): Float {
        val before = itemStart - margin - viewportStart
        val after = itemStart + itemSize + margin - viewportEnd
        return when {
            before < 0 -> before
            // Not further than its start, when it’s larger than the list
            after > 0 -> min(after, before)
            else -> 0f
        }
    }

    private val STEP_FACTORS = listOf(1.0, 2.0, 2.5, 5.0, 10.0, 20.0, 25.0, 50.0)
    private val LABEL_INTERVALS = listOf(1, 2, 3, 4, 6, 8, 12, 24)
    private const val EPSILON = 1e-9

    /**
     * Below that, it’s displayed as no rain at all
     */
    const val MIN_RAIN_AMOUNT = 0.05

    /**
     * Rain of moderate intensity, in mm per hour
     */
    private const val FULL_RAIN_AMOUNT = 2.0
}
