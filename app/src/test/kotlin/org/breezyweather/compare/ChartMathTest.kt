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

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeInRange
import org.breezyweather.ui.compare.ChartMath
import org.junit.jupiter.api.Test

class ChartMathTest {

    @Test
    fun `ticks are round and include all values`() {
        ChartMath.niceTicks(0.0, 100.0) shouldContainExactly listOf(0.0, 25.0, 50.0, 75.0, 100.0)
        ChartMath.niceTicks(-3.2, 4.1) shouldContainExactly listOf(-5.0, -2.5, 0.0, 2.5, 5.0)
        listOf(0.0 to 0.03, -41.7 to -38.2, 12.0 to 12.0, 0.0 to 987.0, 3.9 to 4.1).forEach { (min, max) ->
            val ticks = ChartMath.niceTicks(min, max)
            ticks.first() shouldBeLessThanOrEqual min + 1e-9
            ticks.last() shouldBeGreaterThanOrEqual max - 1e-9
            ticks.size shouldBeInRange 2..5
        }
    }

    @Test
    fun `curves do not go beyond values`() {
        val values = listOf(0.0, 0.0, 5.0, 0.0, 0.0, 1.0, 10.0, 11.0)
        val slopes = ChartMath.monotoneSlopes(values)
        for (i in 0 until values.size - 1) {
            for (step in 0..20) {
                val t = step / 20.0
                // Cubic Hermite interpolation
                val y = values[i] * (2 * t * t * t - 3 * t * t + 1) +
                    slopes[i] * (t * t * t - 2 * t * t + t) +
                    values[i + 1] * (-2 * t * t * t + 3 * t * t) +
                    slopes[i + 1] * (t * t * t - t * t)
                y shouldBeGreaterThanOrEqual minOf(values[i], values[i + 1]) - 1e-9
                y shouldBeLessThanOrEqual maxOf(values[i], values[i + 1]) + 1e-9
            }
        }
    }

    @Test
    fun `lines are interrupted when data is missing`() {
        ChartMath.segments(listOf(null, 1.0, 2.0, null, null, 3.0)) shouldContainExactly listOf(1..2, 5..5)
        ChartMath.segments(listOf<Double?>(null)) shouldContainExactly emptyList()
        ChartMath.segments(listOf(1.0, 2.0)) shouldContainExactly listOf(0..1)
    }
}
