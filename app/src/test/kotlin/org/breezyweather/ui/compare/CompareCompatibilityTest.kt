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

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CompareCompatibilityTest {

    @Test
    fun `isNonZeroDigit handles ASCII and non-ASCII Unicode decimal digits without throwing`() {
        '0'.isNonZeroDigit() shouldBe false
        '1'.isNonZeroDigit() shouldBe true
        '9'.isNonZeroDigit() shouldBe true
        // Arabic-Indic digits (U+0660..U+0669)
        '\u0660'.isNonZeroDigit() shouldBe false
        '\u0661'.isNonZeroDigit() shouldBe true
        '\u0669'.isNonZeroDigit() shouldBe true
        // Extended Arabic-Indic / Persian digits (U+06F0..U+06F9)
        '\u06F0'.isNonZeroDigit() shouldBe false
        '\u06F5'.isNonZeroDigit() shouldBe true
        // Bengali digits (U+09E6..U+09EF)
        '\u09E6'.isNonZeroDigit() shouldBe false
        '\u09E7'.isNonZeroDigit() shouldBe true
        // Non-digits
        '-'.isNonZeroDigit() shouldBe false
        '.'.isNonZeroDigit() shouldBe false
        '°'.isNonZeroDigit() shouldBe false
    }

    @Test
    fun `stripNumericParts strips Unicode spaces, non-ASCII digits, and BiDi marks`() {
        stripNumericParts("0 km/h") shouldBe "km/h"
        stripNumericParts("0.0\u00A0mm") shouldBe "mm"
        stripNumericParts("0,0\u202Fkm/h") shouldBe "km/h"
        stripNumericParts("\u200E\u0660\u066B\u0660\u00A0ملم\u200F") shouldBe "ملم"
        stripNumericParts("0 mph") shouldBe "mph"
    }

    @Test
    fun `chart math guards non-finite and zero-step inputs`() {
        ChartMath.niceTicks(Double.NaN, 10.0) shouldContainExactly listOf(0.0, 1.0)
        ChartMath.niceTicks(0.0, Double.POSITIVE_INFINITY) shouldContainExactly listOf(0.0, 1.0)
        ChartMath.labelInterval(0f, 30f, 12f) shouldBe 24
        ChartMath.labelInterval(-5f, 30f, 12f) shouldBe 24
        ChartMath.labelInterval(Float.NaN, 30f, 12f) shouldBe 24
        ChartMath.rainBarFraction(Double.NaN, 2.0) shouldBe 0f
        ChartMath.rainBarFraction(1.0, Double.POSITIVE_INFINITY) shouldBe 0f
    }

    @Test
    fun `panesOf never produces negative gap for inverted hinge bounds`() {
        val vertical = CompareLayout.panesOf(
            width = 800f,
            height = 700f,
            hinge = Hinge(isVertical = true, start = 410f, end = 390f, isHalfOpened = true)
        )
        vertical.kind shouldBe PaneLayout.Kind.SIDE_BY_SIDE
        vertical.gap shouldBeGreaterThanOrEqual 0f

        val tabletop = CompareLayout.panesOf(
            width = 412f,
            height = 780f,
            hinge = Hinge(isVertical = false, start = 400f, end = 380f, isHalfOpened = true)
        )
        tabletop.kind shouldBe PaneLayout.Kind.TABLETOP
        tabletop.gap shouldBeGreaterThanOrEqual 0f
    }
}
