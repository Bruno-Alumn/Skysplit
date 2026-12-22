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

import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.breezyweather.domain.compare.CompareInsights
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.domain.compare.ConsensusSummary
import org.breezyweather.domain.compare.ForecastPoint
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.ModelForecast
import org.breezyweather.domain.compare.OutdoorWindow
import org.breezyweather.domain.compare.PeakDivergence
import org.junit.jupiter.api.Test
import java.util.TimeZone

class ConsensusSummaryTest {

    private fun model(id: String, temperature: Double = 20.0, rainAt: Int? = null) = hourly(id, 24) {
        fairPoint(temperature = temperature, precipitation = if (it == rainAt) 1.0 else 0.0)
    }

    private fun summaryOf(vararg forecasts: ModelForecast) = ConsensusSummary.create(compare(*forecasts), 12)

    /**
     * Same amount every 3 hours, as a model without hourly forecast
     */
    private fun coarse(id: String, amount: Double) = ModelForecast(
        modelId = id,
        fetchedAt = START,
        points = List(8) {
            ForecastPoint(
                time = START + it * 3 * HOUR_IN_MILLIS,
                temperature = 20.0,
                precipitation = if (it == 1) amount else 0.0,
                precipitationHours = 3
            )
        }
    )

    private fun divergence(highest: Double, lowest: Double) = PeakDivergence(
        time = START + 14 * HOUR_IN_MILLIS,
        metric = CompareMetric.TEMPERATURE,
        highestModelId = "a",
        highestValue = highest,
        lowestModelId = "b",
        lowestValue = lowest
    )

    private val window = OutdoorWindow(
        start = START + 8 * HOUR_IN_MILLIS,
        end = START + 12 * HOUR_IN_MILLIS,
        confidence = Confidence.HIGH
    )

    @Test
    fun `dry with everybody`() {
        val summary = summaryOf(model("a", 18.0), model("b", 20.0), model("c", 19.0))
        summary.temperature!!.median shouldBe 19.0
        summary.temperature.spread shouldBe 2.0
        summary.confidence shouldBe Confidence.HIGH
        summary.rain shouldBe ConsensusSummary.Rain.Dry(3, 3)
        summary.modelTemperatures shouldBe listOf("a" to 18.0, "b" to 20.0, "c" to 19.0)
        summary.modelCount shouldBe 3
    }

    @Test
    fun `split temperature`() {
        summaryOf(model("a", 12.0), model("b", 20.0), model("c", 19.0)).confidence shouldBe Confidence.LOW
    }

    @Test
    fun `the majority wins, and umbrellas win ties`() {
        summaryOf(model("a", rainAt = 5), model("b"), model("c")).rain shouldBe ConsensusSummary.Rain.Dry(2, 3)
        summaryOf(model("a", rainAt = 5), model("b")).rain shouldBe
            ConsensusSummary.Rain.Wet(1, 2, START + 5 * HOUR_IN_MILLIS)
    }

    @Test
    fun `rain begins when most of the rainy models say so`() {
        summaryOf(model("a", rainAt = 2), model("b", rainAt = 6), model("c", rainAt = 7), model("d")).rain shouldBe
            ConsensusSummary.Rain.Wet(3, 4, START + 6 * HOUR_IN_MILLIS)
    }

    @Test
    fun `rain after the period doesn’t count`() {
        summaryOf(model("a", rainAt = 12), model("b", rainAt = 13)).rain shouldBe ConsensusSummary.Rain.Dry(2, 2)
    }

    @Test
    fun `nothing available`() {
        val summary = ConsensusSummary.create(compare(), 12)
        summary.temperature.shouldBeNull()
        summary.rain.shouldBeNull()
        summary.modelTemperatures shouldBe emptyList()
        summary.modelCount shouldBe 0
        summary.insight.shouldBeNull()
    }

    @Test
    fun `a notable split comes before the best window`() {
        val split = ConsensusSummary.Insight.BiggestSplit(divergence(21.0, 17.0))
        split.spread shouldBe 4.0
        split.time shouldBe START + 14 * HOUR_IN_MILLIS
        ConsensusSummary.selectInsight(divergence(21.0, 17.0), window) shouldBe split
        ConsensusSummary.selectInsight(divergence(21.0, 17.0), null) shouldBe split
    }

    @Test
    fun `the best window comes first when models agree`() {
        val bestWindow = ConsensusSummary.Insight.BestWindow(window)
        bestWindow.time shouldBe START + 8 * HOUR_IN_MILLIS
        ConsensusSummary.selectInsight(null, window) shouldBe bestWindow
        ConsensusSummary.selectInsight(divergence(19.0, 17.0), window) shouldBe bestWindow
        // 3° is still a high agreement, even when it’s 3.0000000000000018°
        ConsensusSummary.selectInsight(divergence(20.0, 17.0), window) shouldBe bestWindow
        ConsensusSummary.selectInsight(divergence(20.1, 17.1), window) shouldBe bestWindow
    }

    @Test
    fun `a small split is better than nothing`() {
        ConsensusSummary.selectInsight(divergence(19.0, 17.0), null) shouldBe
            ConsensusSummary.Insight.BiggestSplit(divergence(19.0, 17.0))
        ConsensusSummary.selectInsight(null, null).shouldBeNull()
    }

    @Test
    fun `the insight comes from the next 48 hours of the comparison`() {
        val warm = hourly("a", 72) { fairPoint(temperature = if (it == 14 || it == 60) 23.0 + it / 10 else 18.0) }
        val summary = ConsensusSummary.create(compare(warm, model("b", 17.0)), 12, window)
        summary.insight shouldBe ConsensusSummary.Insight.BiggestSplit(
            PeakDivergence(
                time = START + 14 * HOUR_IN_MILLIS,
                metric = CompareMetric.TEMPERATURE,
                highestModelId = "a",
                highestValue = 24.0,
                lowestModelId = "b",
                lowestValue = 17.0
            )
        )

        val agreement = compare(model("a"), model("b"))
        ConsensusSummary.create(agreement, 12, window).insight shouldBe ConsensusSummary.Insight.BestWindow(window)
        ConsensusSummary.create(agreement, 12).insight.shouldBeNull()
        // There is nothing to compare a single model with
        ConsensusSummary.create(compare(warm), 12).insight.shouldBeNull()
    }

    @Test
    fun `light rain within 3 hours counts as much as within an hour`() {
        val hourly = hourly("a", 24) { fairPoint(precipitation = if (it == 4) 0.2 else 0.0) }
        summaryOf(hourly, coarse("b", 0.2)).rain shouldBe
            ConsensusSummary.Rain.Wet(2, 2, START + 3 * HOUR_IN_MILLIS)
        CompareInsights.findRainOutlook(compare(coarse("a", 0.1)), 12)!!.rainyModels shouldBe 1
        CompareInsights.findRainOutlook(compare(coarse("a", 0.09)), 12)!!.rainyModels shouldBe 0
    }

    @Test
    fun `amounts of coarse models are still spread`() {
        val comparison = compare(coarse("a", 0.3))
        val hours = comparison.samples.getValue("a").subList(3, 6)
        hours.sumOf { it!!.precipitation!! } shouldBe (0.3 plusOrMinus 1e-9)
        hours.map { it!!.rainAmount } shouldBe listOf(0.3, 0.3, 0.3)
        comparison.consensus[4].rainAgreement!!.rainyModels shouldBe 1
        comparison.toColumns(3, TimeZone.getTimeZone("UTC"))[1].samples.getValue("a")!!
            .rainAmount!! shouldBe (0.3 plusOrMinus 1e-9)
    }
}
