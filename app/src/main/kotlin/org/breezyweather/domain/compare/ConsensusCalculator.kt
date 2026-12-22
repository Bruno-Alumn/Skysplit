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

object ConsensusCalculator {

    /**
     * Minimum precipitation for a model to be considered as forecasting rain, in mm
     */
    const val RAIN_THRESHOLD = 0.1

    /**
     * Maximum spreads between the coldest and the warmest model, in °C
     */
    const val HIGH_CONFIDENCE_MAX_SPREAD = 3.0
    const val MEDIUM_CONFIDENCE_MAX_SPREAD = 6.0

    /**
     * Minimum shares of models agreeing on whether it will rain
     */
    const val HIGH_CONFIDENCE_MIN_RAIN_AGREEMENT = 0.8
    const val MEDIUM_CONFIDENCE_MIN_RAIN_AGREEMENT = 0.6

    /**
     * Floating-point tolerance, as a spread of 3.0000000000000004 is still a spread of 3
     */
    private const val EPSILON = 1e-6

    fun compute(samples: Collection<HourlySample?>): Consensus {
        val available = samples.filterNotNull()
        if (available.isEmpty()) return Consensus()

        val envelopes = CompareMetric.entries
            .mapNotNull { metric -> envelopeOf(available.mapNotNull { it[metric] })?.let { metric to it } }
            .toMap()
        val rainAgreement = rainAgreementOf(available.mapNotNull { it.rainAmount })
        return Consensus(
            envelopes = envelopes,
            windGusts = envelopeOf(available.mapNotNull { it.windGusts }),
            windDirection = ForecastAligner.averageDirection(
                available.mapNotNull { sample ->
                    sample.windDirection?.let { it to (sample.windSpeed ?: 0.0) }
                }
            ),
            precipitationProbability = envelopeOf(available.mapNotNull { it.precipitationProbability })?.median,
            rainAgreement = rainAgreement,
            confidence = confidenceOf(envelopes[CompareMetric.TEMPERATURE], rainAgreement)
        )
    }

    fun envelopeOf(values: List<Double>): Envelope? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return Envelope(
            median = if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2,
            min = sorted.first(),
            max = sorted.last(),
            count = sorted.size
        )
    }

    /**
     * @param amounts see [HourlySample.rainAmount]
     */
    fun rainAgreementOf(amounts: List<Double>): RainAgreement? {
        if (amounts.isEmpty()) return null
        return RainAgreement(
            rainyModels = amounts.count { isRain(it) },
            totalModels = amounts.size
        )
    }

    fun isRain(amount: Double): Boolean = amount >= RAIN_THRESHOLD - EPSILON

    /**
     * Confidence is the weakest of temperature and rain confidences: models agreeing on the temperature don’t help much
     * if half of them forecast rain
     */
    fun confidenceOf(temperature: Envelope?, rainAgreement: RainAgreement?): Confidence? {
        val temperatureConfidence = temperature?.takeIf { it.count >= 2 }?.let {
            when {
                it.spread <= HIGH_CONFIDENCE_MAX_SPREAD + EPSILON -> Confidence.HIGH
                it.spread <= MEDIUM_CONFIDENCE_MAX_SPREAD + EPSILON -> Confidence.MEDIUM
                else -> Confidence.LOW
            }
        }
        val rainConfidence = rainAgreement?.takeIf { it.totalModels >= 2 }?.let {
            when {
                it.agreement >= HIGH_CONFIDENCE_MIN_RAIN_AGREEMENT - EPSILON -> Confidence.HIGH
                it.agreement >= MEDIUM_CONFIDENCE_MIN_RAIN_AGREEMENT - EPSILON -> Confidence.MEDIUM
                else -> Confidence.LOW
            }
        }
        return listOfNotNull(temperatureConfidence, rainConfidence).minOrNull()
    }
}
