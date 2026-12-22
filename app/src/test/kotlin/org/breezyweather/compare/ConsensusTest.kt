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
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.domain.compare.Consensus
import org.breezyweather.domain.compare.ConsensusCalculator
import org.breezyweather.domain.compare.Envelope
import org.breezyweather.domain.compare.HourlySample
import org.breezyweather.domain.compare.RainAgreement
import org.junit.jupiter.api.Test

class ConsensusTest {

    private fun consensusOf(vararg temperaturesAndRain: Pair<Double?, Double?>) = ConsensusCalculator.compute(
        temperaturesAndRain.map { (temperature, rain) ->
            HourlySample(temperature = temperature, precipitation = rain)
        }
    )

    @Test
    fun `median, envelope and spread`() {
        val odd = consensusOf(12.0 to 0.0, 30.0 to 0.0, 10.0 to 0.0)[CompareMetric.TEMPERATURE]
        odd shouldBe Envelope(median = 12.0, min = 10.0, max = 30.0, count = 3)
        odd.shouldNotBeNull().spread shouldBe 20.0

        consensusOf(12.0 to 0.0, 14.0 to 0.0, 10.0 to 0.0, 30.0 to 0.0)[CompareMetric.TEMPERATURE]
            .shouldNotBeNull().median shouldBe 13.0
    }

    @Test
    fun `models without data are ignored`() {
        val consensus = ConsensusCalculator.compute(
            listOf(
                null,
                HourlySample(temperature = 10.0),
                HourlySample(windSpeed = 3.0),
                HourlySample(temperature = 12.0)
            )
        )
        consensus[CompareMetric.TEMPERATURE].shouldNotBeNull().count shouldBe 2
        consensus[CompareMetric.WIND].shouldNotBeNull().count shouldBe 1
        consensus[CompareMetric.HUMIDITY].shouldBeNull()
        consensus.rainAgreement.shouldBeNull()
        consensus.confidence shouldBe Confidence.HIGH

        ConsensusCalculator.compute(listOf(null, null)) shouldBe Consensus()
        ConsensusCalculator.compute(emptyList()) shouldBe Consensus()
    }

    @Test
    fun `there is no confidence with a single model`() {
        consensusOf(12.0 to 3.0).confidence.shouldBeNull()
        consensusOf(12.0 to 3.0, null to null).confidence.shouldBeNull()
    }

    @Test
    fun `confidence depends on temperature spread`() {
        consensusOf(10.0 to 0.0, 13.0 to 0.0).confidence shouldBe Confidence.HIGH
        consensusOf(10.0 to 0.0, 13.1 to 0.0).confidence shouldBe Confidence.MEDIUM
        consensusOf(10.0 to 0.0, 16.0 to 0.0).confidence shouldBe Confidence.MEDIUM
        consensusOf(10.0 to 0.0, 16.1 to 0.0).confidence shouldBe Confidence.LOW
        // 0.3 - 0.1 > 0.2 with floating-point numbers
        consensusOf(0.1 to 0.0, 3.1 to 0.0).confidence shouldBe Confidence.HIGH
    }

    @Test
    fun `confidence depends on rain agreement`() {
        fun confidence(rainy: Int, dry: Int) = consensusOf(
            *Array(rainy) { 10.0 to 1.0 },
            *Array(dry) { 10.0 to 0.0 }
        ).confidence

        confidence(rainy = 0, dry = 5) shouldBe Confidence.HIGH
        // All models agree on bad weather
        confidence(rainy = 5, dry = 0) shouldBe Confidence.HIGH
        confidence(rainy = 4, dry = 1) shouldBe Confidence.HIGH
        confidence(rainy = 3, dry = 2) shouldBe Confidence.MEDIUM
        confidence(rainy = 2, dry = 3) shouldBe Confidence.MEDIUM
        confidence(rainy = 2, dry = 2) shouldBe Confidence.LOW
    }

    @Test
    fun `the weakest agreement wins`() {
        consensusOf(10.0 to 1.0, 10.0 to 0.0).confidence shouldBe Confidence.LOW
        consensusOf(10.0 to 1.0, 20.0 to 1.0).confidence shouldBe Confidence.LOW
    }

    @Test
    fun `rain agreement ratio ignores drizzle below the threshold`() {
        val agreement = consensusOf(10.0 to 0.1, 10.0 to 0.09, 10.0 to 2.0, 10.0 to 0.0, 10.0 to null).rainAgreement
        agreement shouldBe RainAgreement(rainyModels = 2, totalModels = 4)
        agreement.shouldNotBeNull().ratio shouldBe 0.5

        RainAgreement(4, 5).ratio shouldBe 0.8
        RainAgreement(1, 5).agreement shouldBe 0.8
    }
}
