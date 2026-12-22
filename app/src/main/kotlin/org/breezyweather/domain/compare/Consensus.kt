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

/**
 * What models agree on for a given period
 */
data class Consensus(
    private val envelopes: Map<CompareMetric, Envelope> = emptyMap(),
    val windGusts: Envelope? = null,
    /**
     * In degrees
     */
    val windDirection: Double? = null,
    /**
     * Median of models providing it, in %
     */
    val precipitationProbability: Double? = null,
    val rainAgreement: RainAgreement? = null,
    /**
     * Null if there are less than two models to compare
     */
    val confidence: Confidence? = null,
) {
    operator fun get(metric: CompareMetric): Envelope? = envelopes[metric]
}

data class Envelope(
    val median: Double,
    val min: Double,
    val max: Double,
    /**
     * Number of models
     */
    val count: Int,
) {
    val spread: Double
        get() = max - min
}

data class RainAgreement(
    val rainyModels: Int,
    val totalModels: Int,
) {
    val ratio: Double
        get() = rainyModels.toDouble() / totalModels

    /**
     * Share of models agreeing with the majority, whether it is about rain or dry weather. Between 0.5 and 1.
     */
    val agreement: Double
        get() = maxOf(rainyModels, totalModels - rainyModels).toDouble() / totalModels
}

enum class Confidence {
    LOW,
    MEDIUM,
    HIGH,
}
