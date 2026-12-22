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
import org.breezyweather.ui.compare.ChartMath.Side
import org.breezyweather.ui.compare.CompareLayout
import org.breezyweather.ui.compare.components.ChartPoints
import org.breezyweather.ui.compare.joinRange
import org.junit.jupiter.api.Test

class CompareUiMathTest {

    @Test
    fun `panes are side by side on unfolded foldables and tablets only`() {
        // Cover screens and phones, including the largest ones
        listOf(320f, 360f, 412f, 480f, 679.9f).forEach { CompareLayout.isTwoPane(it) shouldBe false }
        // Unfolded foldables, whatever the display size is, then tablets
        listOf(680f, 720f, 827f, 902f, 1280f).forEach { CompareLayout.isTwoPane(it) shouldBe true }

        // Each pane is at least as wide as the content of a small phone
        (CompareLayout.TWO_PANE_MIN_WIDTH - 3 * 12) / 2 shouldBeGreaterThanOrEqual 320f
        CompareLayout.maxContentWidth(isTwoPane = false) shouldBe CompareLayout.MAX_CONTENT_WIDTH
        CompareLayout.maxContentWidth(isTwoPane = true) shouldBeGreaterThan CompareLayout.MAX_CONTENT_WIDTH

        // More details on large screens, but phones in landscape are too short for a taller chart
        val phoneChart = CompareLayout.chartHeight(isTwoPane = false, availableHeight = 700f)
        CompareLayout.chartHeight(isTwoPane = true, availableHeight = 600f) shouldBeGreaterThan phoneChart
        CompareLayout.chartHeight(isTwoPane = true, availableHeight = 250f) shouldBe phoneChart
        CompareLayout.chartHeight(isTwoPane = false, availableHeight = 250f) shouldBe phoneChart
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
    fun `callout always fits on one side of the cursor`() {
        // Large screens: the size it prefers
        ChartMath.calloutWidth(preferred = 168f, available = 600f, gap = 10f) shouldBe 168f
        // Small phones: narrower, rather than hiding the cursor in the middle of the chart
        ChartMath.calloutWidth(preferred = 168f, available = 296f, gap = 10f) shouldBe 138f
        ChartMath.calloutWidth(preferred = 168f, available = 10f, gap = 10f) shouldBe 0f

        for (available in listOf(296f, 336f, 600f)) {
            val width = ChartMath.calloutWidth(preferred = 168f, available = available, gap = 10f)
            var side: Side? = null
            var anchor = 0f
            while (anchor <= available) {
                side = ChartMath.calloutSide(anchor, width, gap = 10f, start = 0f, end = available, current = side)
                val offset = ChartMath.calloutOffset(anchor, width, gap = 10f, start = 0f, end = available, side = side)
                // Never truncated, and never over the cursor
                offset shouldBeGreaterThanOrEqual 0f
                offset + width shouldBeLessThanOrEqual available + 0.02f
                if (side == Side.END) {
                    offset shouldBeGreaterThanOrEqual anchor + 10f - 0.02f
                } else {
                    offset + width shouldBeLessThanOrEqual anchor - 10f + 0.02f
                }
                anchor += 4f
            }
        }
    }

    @Test
    fun `callout only changes side when there is no room left`() {
        fun side(anchor: Float, current: Side?) = ChartMath.calloutSide(
            anchor = anchor,
            width = 100f,
            gap = 10f,
            start = 0f,
            end = 400f,
            current = current
        )

        // Appears on the side with the most room
        side(50f, current = null) shouldBe Side.END
        side(350f, current = null) shouldBe Side.START
        side(200f, current = null) shouldBe Side.END
        // Stays there when going through the middle of the chart, in both directions
        side(250f, current = Side.END) shouldBe Side.END
        side(290f, current = Side.END) shouldBe Side.END
        side(150f, current = Side.START) shouldBe Side.START
        side(110f, current = Side.START) shouldBe Side.START
        // Until it reaches an edge
        side(291f, current = Side.END) shouldBe Side.START
        side(109f, current = Side.START) shouldBe Side.END

        // Too wide for both sides: not truncated anyway
        ChartMath.calloutSide(200f, width = 300f, gap = 10f, start = 0f, end = 400f, current = null) shouldBe Side.END
        ChartMath.calloutOffset(200f, width = 300f, gap = 10f, start = 0f, end = 400f, side = Side.END) shouldBe 100f
        ChartMath.calloutOffset(200f, width = 300f, gap = 10f, start = 0f, end = 400f, side = Side.START) shouldBe 0f
        ChartMath.calloutOffset(200f, width = 500f, gap = 10f, start = 0f, end = 400f, side = Side.END) shouldBe 0f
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
    fun `range bar does not make small differences look like large ones`() {
        // 1 °C between models, in a range of 4 °C
        ChartMath.rangeFraction(20.0, low = 20.0, high = 21.0, minRange = 4.0) shouldBe (0.375f plusOrMinus 1e-6f)
        ChartMath.rangeFraction(21.0, low = 20.0, high = 21.0, minRange = 4.0) shouldBe (0.625f plusOrMinus 1e-6f)
        ChartMath.rangeFraction(20.5, low = 20.0, high = 21.0, minRange = 4.0) shouldBe (0.5f plusOrMinus 1e-6f)
        // Larger differences take the whole bar
        ChartMath.rangeFraction(12.0, low = 12.0, high = 22.0, minRange = 4.0) shouldBe 0f
        ChartMath.rangeFraction(22.0, low = 12.0, high = 22.0, minRange = 4.0) shouldBe 1f
        ChartMath.rangeFraction(14.5, low = 12.0, high = 22.0, minRange = 4.0) shouldBe (0.25f plusOrMinus 1e-6f)
        // Never out of the bar
        ChartMath.rangeFraction(40.0, low = 12.0, high = 22.0, minRange = 4.0) shouldBe 1f
        ChartMath.rangeFraction(-40.0, low = 12.0, high = 22.0, minRange = 4.0) shouldBe 0f
        ChartMath.rangeFraction(5.0, low = 5.0, high = 5.0, minRange = 0.0) shouldBe 0.5f
    }

    @Test
    fun `models that agree are stacked instead of hiding each other`() {
        // Far enough from each other
        ChartMath.stackLevels(listOf(0f, 10f, 20f), minGap = 8f, maxLevel = 2) shouldContainExactly listOf(0, 0, 0)
        // Same forecast for three models, and another one
        ChartMath.stackLevels(listOf(50f, 10f, 50f, 50f), minGap = 8f, maxLevel = 2) shouldContainExactly
            listOf(0, 0, 1, 2)
        // A level is used again as soon as there is room
        ChartMath.stackLevels(listOf(0f, 5f, 10f, 15f), minGap = 8f, maxLevel = 2) shouldContainExactly
            listOf(0, 1, 0, 1)
        // Too many of them
        ChartMath.stackLevels(List(5) { 30f }, minGap = 8f, maxLevel = 2) shouldContainExactly listOf(0, 1, 2, 2, 2)
        ChartMath.stackLevels(emptyList(), minGap = 8f, maxLevel = 2) shouldContainExactly emptyList()
    }

    @Test
    fun `ranges are a single value when models agree`() {
        joinRange("0.2", "1.5") shouldBe "0.2–1.5"
        joinRange("0", "0") shouldBe "0"
    }
}
