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

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.breezyweather.domain.compare.CompareInsights
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.OutdoorWindow
import org.breezyweather.domain.compare.PeakDivergence
import org.breezyweather.domain.compare.RainAgreement
import org.junit.jupiter.api.Test

class CompareInsightsTest {

    private fun hour(hour: Int) = START + hour * HOUR_IN_MILLIS

    /**
     * From 6:00 to 21:00
     */
    private val isDaylight = { time: Long -> ((time - START) / HOUR_IN_MILLIS) % 24 in 6..20 }

    @Test
    fun `peak divergence is the hour with the largest spread`() {
        val comparison = compare(
            hourly("ecmwf", 72) { fairPoint(temperature = if (it == 15) 19.0 else 15.0) },
            hourly("gfs", 72) { fairPoint(temperature = if (it == 15) 13.0 else 13.5) },
            hourly("icon", 72) { fairPoint(temperature = 14.0) }
        )
        CompareInsights.findPeakDivergence(comparison) shouldBe PeakDivergence(
            time = hour(15),
            metric = CompareMetric.TEMPERATURE,
            highestModelId = "ecmwf",
            highestValue = 19.0,
            lowestModelId = "gfs",
            lowestValue = 13.0
        )
        // Same wind everywhere
        CompareInsights.findPeakDivergence(comparison, CompareMetric.WIND).shouldBeNull()
    }

    @Test
    fun `peak divergence only looks at the next 48 hours`() {
        val comparison = compare(
            hourly("a", 72) {
                fairPoint(
                    temperature = if (it == 50) {
                        30.0
                    } else if (it == 47) {
                        15.0
                    } else {
                        10.0
                    }
                )
            },
            hourly("b", 72) { fairPoint(temperature = 10.0) }
        )
        CompareInsights.findPeakDivergence(comparison).shouldNotBeNull().time shouldBe hour(47)
    }

    @Test
    fun `peak divergence needs two models that disagree`() {
        CompareInsights.findPeakDivergence(compare(hourly("a", 72) { fairPoint(temperature = it.toDouble()) }))
            .shouldBeNull()
        CompareInsights.findPeakDivergence(compare()).shouldBeNull()
        CompareInsights.findPeakDivergence(
            compare(
                hourly("a", 72) { fairPoint(temperature = 10.0) },
                hourly("b", 72) { fairPoint(temperature = 10.5) }
            )
        ).shouldBeNull()
    }

    @Test
    fun `best window is the longest dry, calm and sunny period`() {
        val comparison = compare(
            // Rains until 14:00 on the first day, and all day on the second one
            hourly("a", 72) { fairPoint(precipitation = if (it < 14 || it > 23) 1.0 else 0.0) },
            hourly("b", 72) { fairPoint(precipitation = if (it < 14 || it > 23) 1.0 else 0.0) }
        )
        CompareInsights.findBestOutdoorWindow(comparison, isDaylight) shouldBe
            OutdoorWindow(start = hour(14), end = hour(21), confidence = Confidence.HIGH)
    }

    @Test
    fun `best window is the earliest one if there are many`() {
        val comparison = compare(hourly("a", 72) { fairPoint() }, hourly("b", 72) { fairPoint() })
        CompareInsights.findBestOutdoorWindow(comparison, isDaylight) shouldBe
            OutdoorWindow(start = hour(6), end = hour(21), confidence = Confidence.HIGH)
    }

    @Test
    fun `best window avoids wind and disagreements`() {
        val comparison = compare(
            hourly("a", 72) {
                fairPoint(
                    temperature = if (it in 10..12) 30.0 else 20.0,
                    windGusts = if (it in 13..47) 20.0 else 4.0
                )
            },
            hourly("b", 72) { fairPoint(windGusts = if (it in 13..47) 20.0 else 4.0) }
        )
        CompareInsights.findBestOutdoorWindow(comparison, isDaylight) shouldBe
            OutdoorWindow(start = hour(6), end = hour(10), confidence = Confidence.HIGH)
    }

    @Test
    fun `there is no best window when it always rains, at night, or with a single model`() {
        val rainy = compare(
            hourly("a", 72) { fairPoint(precipitation = 1.0) },
            hourly("b", 72) { fairPoint(precipitation = 1.0) }
        )
        val fair = compare(hourly("a", 72) { fairPoint() }, hourly("b", 72) { fairPoint() })
        CompareInsights.findBestOutdoorWindow(rainy, isDaylight).shouldBeNull()
        CompareInsights.findBestOutdoorWindow(fair) { false }.shouldBeNull()
        CompareInsights.findBestOutdoorWindow(compare(hourly("a", 72) { fairPoint() }), isDaylight).shouldBeNull()
        // A single hour is too short
        CompareInsights.findBestOutdoorWindow(fair) { it == hour(12) }.shouldBeNull()
    }

    @Test
    fun `rain outlook counts models that forecast rain at different times`() {
        val comparison = compare(
            hourly("a", 72) { fairPoint(precipitation = if (it == 2) 1.0 else 0.0) },
            hourly("b", 72) { fairPoint(precipitation = if (it == 9) 1.0 else 0.0) },
            hourly("c", 72) { fairPoint(precipitation = if (it == 12) 1.0 else 0.0) }
        )
        CompareInsights.findRainOutlook(comparison, hours = 12) shouldBe RainAgreement(rainyModels = 2, totalModels = 3)
        CompareInsights.findRainOutlook(comparison, hours = 13) shouldBe RainAgreement(rainyModels = 3, totalModels = 3)
        CompareInsights.findRainOutlook(compare(), hours = 12).shouldBeNull()
    }
}
