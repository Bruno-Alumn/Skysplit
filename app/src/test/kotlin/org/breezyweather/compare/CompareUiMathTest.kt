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
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.breezyweather.domain.compare.Envelope
import org.breezyweather.ui.compare.ChartMath
import org.breezyweather.ui.compare.CompareLayout
import org.breezyweather.ui.compare.Hinge
import org.breezyweather.ui.compare.PaneLayout
import org.breezyweather.ui.compare.PaneLayout.Kind
import org.breezyweather.ui.compare.components.ChartPoints
import org.breezyweather.ui.compare.joinRange
import org.junit.jupiter.api.Test

class CompareUiMathTest {

    @Test
    fun `panes are side by side on wide windows only`() {
        listOf(320f, 360f, 412f, 480f, 639.9f).forEach {
            CompareLayout.panesOf(it, height = 800f, hinge = null).kind shouldBe Kind.SINGLE
        }
        listOf(640f, 673f, 720f, 902f, 1280f).forEach {
            CompareLayout.panesOf(it, height = 800f, hinge = null) shouldBe
                PaneLayout(Kind.SIDE_BY_SIDE, firstSize = it / 2)
        }
    }

    @Test
    fun `panes never cross a vertical hinge`() {
        // Narrower than what is needed without a hinge, whether it’s flat or not
        listOf(true, false).forEach { isHalfOpened ->
            CompareLayout.panesOf(600f, 800f, Hinge(true, 300f, 300f, isHalfOpened)) shouldBe
                PaneLayout(Kind.SIDE_BY_SIDE, firstSize = 300f)
        }
        // Two screens, with nothing in between
        CompareLayout.panesOf(1114f, 700f, Hinge(true, 540f, 574f, true)) shouldBe
            PaneLayout(Kind.SIDE_BY_SIDE, firstSize = 540f, gap = 34f)
        // Tabs on the side: the pane at the start is narrower, but still ends at the hinge
        CompareLayout.panesOf(764f, 400f, Hinge(true, 344f, 344f, false)).firstSize shouldBe 344f
        // The window is mostly, or entirely, on one side of the hinge
        CompareLayout.panesOf(500f, 800f, Hinge(true, 400f, 400f, true)).kind shouldBe Kind.SINGLE
        CompareLayout.panesOf(400f, 800f, Hinge(true, -20f, -20f, true)).kind shouldBe Kind.SINGLE
    }

    @Test
    fun `the chart is above the hinge when the device is on a table`() {
        CompareLayout.panesOf(412f, 780f, Hinge(false, 380f, 380f, true)) shouldBe
            PaneLayout(Kind.TABLETOP, firstSize = 380f)
        CompareLayout.panesOf(841f, 560f, Hinge(false, 270f, 290f, true)) shouldBe
            PaneLayout(Kind.TABLETOP, firstSize = 270f, gap = 20f)
        // Flat: there is no reason to split a tall screen
        CompareLayout.panesOf(412f, 780f, Hinge(false, 380f, 380f, false)).kind shouldBe Kind.SINGLE
        // Not enough room for the chart, or for what is below
        CompareLayout.panesOf(412f, 780f, Hinge(false, 100f, 100f, true)).kind shouldBe Kind.SINGLE
        CompareLayout.panesOf(412f, 480f, Hinge(false, 400f, 400f, true)).kind shouldBe Kind.SINGLE
    }

    @Test
    fun `chart fits the window with its values`() {
        // Small and large phones
        CompareLayout.chartHeight(Kind.SINGLE, availableHeight = 500f) shouldBeLessThan 180f
        CompareLayout.chartHeight(Kind.SINGLE, availableHeight = 760f) shouldBeGreaterThan 240f
        // Still usable in landscape, and not too high on tablets
        CompareLayout.chartHeight(Kind.SIDE_BY_SIDE, availableHeight = 300f) shouldBe 150f
        CompareLayout.chartHeight(Kind.SIDE_BY_SIDE, availableHeight = 1200f) shouldBe 340f
        CompareLayout.hasSideTabs(windowHeight = 411f) shouldBe true
        CompareLayout.hasSideTabs(windowHeight = 640f) shouldBe false
    }

    @Test
    fun `cursor stays on lines between two hours`() {
        val values = listOf(0.0, 0.0, 5.0, 0.0, null, 1.0, 10.0, 11.0)
        val slopes = ChartMath.slopes(values)
        slopes.size shouldBe values.size
        // Same slopes as the curves that are drawn, for each of them
        slopes.take(4) shouldContainExactly ChartMath.monotoneSlopes(listOf(0.0, 0.0, 5.0, 0.0)).toList()
        slopes.drop(5) shouldContainExactly ChartMath.monotoneSlopes(listOf(1.0, 10.0, 11.0)).toList()
        slopes[4] shouldBe 0.0

        values.forEachIndexed { index, value ->
            ChartMath.valueAt(values, slopes, index.toFloat()) shouldBe value
        }
        for (index in listOf(0, 1, 2, 5, 6)) {
            for (step in 1 until 20) {
                val value = ChartMath.valueAt(values, slopes, index + step / 20f)!!
                value shouldBeGreaterThanOrEqual minOf(values[index]!!, values[index + 1]!!) - 1e-6
                value shouldBeLessThanOrEqual maxOf(values[index]!!, values[index + 1]!!) + 1e-6
            }
        }
        // Halfway on a straight line
        ChartMath.valueAt(listOf(2.0, 4.0), ChartMath.slopes(listOf(2.0, 4.0)), 0.5f) shouldBe (3.0 plusOrMinus 1e-9)
    }

    @Test
    fun `cursor sticks to the closest hour where a line stops`() {
        val values = listOf(1.0, null, 3.0)
        val slopes = ChartMath.slopes(values)
        ChartMath.valueAt(values, slopes, 0.25f) shouldBe 1.0
        ChartMath.valueAt(values, slopes, 0.75f).shouldBeNull()
        ChartMath.valueAt(values, slopes, 1.75f) shouldBe 3.0
        // Out of the chart
        ChartMath.valueAt(values, slopes, -2f) shouldBe 1.0
        ChartMath.valueAt(values, slopes, 9f) shouldBe 3.0
        ChartMath.valueAt(emptyList(), DoubleArray(0), 0f).shouldBeNull()
    }

    @Test
    fun `labels never overlap`() {
        // 24 hours on a phone, with labels such as 12 AM
        ChartMath.labelInterval(step = 11.5f, widest = 34f, spacing = 14f) shouldBe 6
        ChartMath.labelInterval(step = 30f, widest = 14f, spacing = 14f) shouldBe 1
        ChartMath.labelInterval(step = 30f, widest = 34f, spacing = 14f) shouldBe 2
        // Not enough room for more than the first one
        ChartMath.labelInterval(step = 1f, widest = 34f, spacing = 14f) shouldBe 24
    }

    @Test
    fun `rain bars make light rain visible without exaggerating it`() {
        ChartMath.rainBarFraction(0.0, peak = 0.0) shouldBe 0f
        ChartMath.rainBarFraction(0.04, peak = 5.0) shouldBe 0f
        // A drizzle which is the only rain of the day doesn’t fill the bar
        ChartMath.rainBarFraction(0.2, peak = 0.2) shouldBeLessThan 0.35f
        ChartMath.rainBarFraction(0.2, peak = 0.2) shouldBeGreaterThan 0.15f
        ChartMath.rainBarFraction(2.0, peak = 2.0) shouldBe 1f
        ChartMath.rainBarFraction(12.0, peak = 12.0) shouldBe 1f
        ChartMath.rainBarFraction(30.0, peak = 12.0) shouldBe 1f
        // Heavier rain is always higher
        listOf(0.05, 0.1, 0.5, 1.0, 3.0, 8.0).map { ChartMath.rainBarFraction(it, peak = 8.0) }
            .zipWithNext().forEach { (lighter, heavier) -> heavier shouldBeGreaterThan lighter }
    }

    @Test
    fun `rain bars are relative to the wettest hour of the wettest model`() {
        val bars = ChartPoints.getRain(
            listOf(
                null,
                Envelope(median = 0.0, min = 0.0, max = 0.0, count = 3),
                Envelope(median = 0.0, min = 0.0, max = 2.0, count = 3),
                Envelope(median = 2.0, min = 1.0, max = 8.0, count = 3)
            )
        )
        bars[0].shouldBeNull()
        // Dry for all models
        bars[1].shouldBeNull()
        // Only one model forecasts rain
        bars[2]!!.consensus shouldBe 0f
        bars[2]!!.highest shouldBe (0.5f plusOrMinus 1e-6f)
        bars[3]!!.consensus shouldBe (0.5f plusOrMinus 1e-6f)
        bars[3]!!.highest shouldBe 1f
    }

    @Test
    fun `arrows show where the wind goes`() {
        // Wind from the north goes south
        ChartMath.windArrowRotation(0.0) shouldBe 180f
        ChartMath.windArrowRotation(180.0) shouldBe 0f
        // From the west to the east
        ChartMath.windArrowRotation(270.0) shouldBe 90f
        ChartMath.windArrowRotation(360.0) shouldBe 180f
        ChartMath.windArrowRotation(-90.0) shouldBe 90f
        ChartMath.windArrowRotation(725.0) shouldBe 185f
    }

    @Test
    fun `table follows the hour selected in the chart`() {
        fun delta(itemStart: Float, margin: Float = 0f) = ChartMath.revealDelta(
            itemStart = itemStart,
            itemSize = 46f,
            viewportStart = 0f,
            viewportEnd = 300f,
            margin = margin
        )

        // Already visible
        delta(0f) shouldBe 0f
        delta(120f) shouldBe 0f
        delta(254f) shouldBe 0f
        // Partly or entirely hidden
        delta(-20f) shouldBe -20f
        delta(-400f) shouldBe -400f
        delta(280f) shouldBe 26f
        delta(900f) shouldBe 646f
        // The next column is displayed as well, in the direction the cursor goes
        delta(120f, margin = 46f) shouldBe 0f
        delta(230f, margin = 46f) shouldBe 22f
        delta(30f, margin = 46f) shouldBe -16f

        // Larger than the list: its start is what matters
        ChartMath.revealDelta(itemStart = 20f, itemSize = 500f, viewportStart = 0f, viewportEnd = 300f) shouldBe 20f
        ChartMath.revealDelta(itemStart = -20f, itemSize = 500f, viewportStart = 0f, viewportEnd = 300f) shouldBe -20f
    }

    @Test
    fun `ranges are a single value when models agree`() {
        joinRange("0.2", "1.5") shouldBe "0.2–1.5"
        joinRange("0", "0") shouldBe "0"
    }
}
