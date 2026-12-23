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
 * When each model sees rain
 */
data class RainTimeline(
    /**
     * Number of hours, from the start of the grid
     */
    val size: Int,
    /**
     * Amounts by model id, see [HourlySample.rainAmount]. Each list has [size] hours, null when there is no data.
     */
    val amounts: Map<String, List<Double?>>,
    val headline: Headline,
) {
    sealed interface Headline {
        data object Dry : Headline

        /**
         * At least half of the models see rain at the same time
         *
         * @param index first hour for which it’s the case
         */
        data class Likely(val index: Int) : Headline

        /**
         * At least half of the models see rain, but not at the same time
         */
        data class TimingUnclear(val rain: RainAgreement) : Headline

        data class Possible(val rain: RainAgreement) : Headline
    }

    companion object {
        const val HOURS = 24

        /**
         * @return null if there are less than two models to compare
         */
        fun create(comparison: ModelComparison): RainTimeline? {
            val size = minOf(comparison.grid.size, HOURS)
            val amounts = comparison.samples
                .mapValues { (_, samples) -> samples.take(size).map { it?.rainAmount } }
                .filterValues { hours -> hours.any { it != null } }
            if (amounts.size < 2) return null
            return RainTimeline(size, amounts, getHeadline(size, amounts.values))
        }

        private fun getHeadline(size: Int, amounts: Collection<List<Double?>>): Headline {
            val rain = ConsensusCalculator.rainAgreementOf(amounts.map { hours -> hours.filterNotNull().max() })!!
            if (rain.rainyModels == 0) return Headline.Dry
            val likelyIndex = (0 until size).firstOrNull { index ->
                val agreement = ConsensusCalculator.rainAgreementOf(amounts.mapNotNull { it[index] })
                agreement != null && agreement.rainyModels * 2 >= agreement.totalModels
            }
            return when {
                likelyIndex != null -> Headline.Likely(likelyIndex)
                rain.rainyModels * 2 >= rain.totalModels -> Headline.TimingUnclear(rain)
                else -> Headline.Possible(rain)
            }
        }
    }
}
