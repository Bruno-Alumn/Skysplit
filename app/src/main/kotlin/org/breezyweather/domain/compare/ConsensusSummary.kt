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
 * The comparison in a few words, for the widget
 */
data class ConsensusSummary(
    /**
     * Median of all models for the current hour. Null if no model has it.
     */
    val temperature: Envelope?,
    val confidence: Confidence?,
    val rain: Rain?,
    /**
     * Current temperature by model id, in the same order as in the comparison
     */
    val modelTemperatures: List<Pair<String, Double>>,
    /**
     * What is worth knowing about the next two days. Null if there is nothing to say, see [modelCount].
     */
    val insight: Insight? = null,
) {
    /**
     * Number of models with a temperature for the current hour
     */
    val modelCount: Int
        get() = modelTemperatures.size

    /**
     * What most models say about the next hours
     */
    sealed interface Rain {
        val models: Int
        val totalModels: Int

        data class Dry(override val models: Int, override val totalModels: Int) : Rain

        /**
         * @param time when most of the rainy models have seen rain begin
         */
        data class Wet(override val models: Int, override val totalModels: Int, val time: Long) : Rain
    }

    /**
     * A single line to make the user want to know more
     */
    sealed interface Insight {
        /**
         * When to look at in the comparison
         */
        val time: Long

        /**
         * Models disagree on the temperature
         */
        data class BiggestSplit(val divergence: PeakDivergence) : Insight {
            override val time: Long
                get() = divergence.time

            val spread: Double
                get() = divergence.highestValue - divergence.lowestValue
        }

        /**
         * Models agree, so the best time to go out can be trusted
         */
        data class BestWindow(val window: OutdoorWindow) : Insight {
            override val time: Long
                get() = window.start
        }
    }

    companion object {
        /**
         * Above that, models are no longer in high agreement, which matters more than the best time to go out
         */
        const val NOTABLE_SPLIT = ConsensusCalculator.HIGH_CONFIDENCE_MAX_SPREAD

        private const val EPSILON = 1e-6

        /**
         * @param hours how far to look for rain
         * @param bestWindow see [CompareInsights.findBestOutdoorWindow], which needs to know when the sun is up
         */
        fun create(comparison: ModelComparison, hours: Int, bestWindow: OutdoorWindow? = null): ConsensusSummary {
            val now = comparison.consensus.firstOrNull()
            return ConsensusSummary(
                temperature = now?.get(CompareMetric.TEMPERATURE),
                confidence = now?.confidence,
                rain = findRain(comparison, hours),
                modelTemperatures = comparison.samples.mapNotNull { (modelId, samples) ->
                    samples.firstOrNull()?.temperature?.let { modelId to it }
                },
                insight = selectInsight(CompareInsights.findPeakDivergence(comparison), bestWindow)
            )
        }

        /**
         * A notable split comes first, then the best window. A small split is still better than nothing.
         */
        fun selectInsight(divergence: PeakDivergence?, bestWindow: OutdoorWindow?): Insight? {
            val split = divergence?.let { Insight.BiggestSplit(it) }
            return when {
                split != null && split.spread > NOTABLE_SPLIT + EPSILON -> split
                bestWindow != null -> Insight.BestWindow(bestWindow)
                else -> split
            }
        }

        private fun findRain(comparison: ModelComparison, hours: Int): Rain? {
            val outlook = CompareInsights.findRainOutlook(comparison, hours) ?: return null
            val dryModels = outlook.totalModels - outlook.rainyModels
            // In case of doubt, it’s better to take an umbrella
            if (dryModels > outlook.rainyModels) return Rain.Dry(dryModels, outlook.totalModels)

            val firstRain = comparison.samples.values.mapNotNull { samples ->
                samples.take(hours)
                    .indexOfFirst { sample -> sample?.rainAmount?.let { ConsensusCalculator.isRain(it) } == true }
                    .takeIf { it >= 0 }
            }.sorted()
            return Rain.Wet(
                models = outlook.rainyModels,
                totalModels = outlook.totalModels,
                time = comparison.grid.timeAt(firstRain[(firstRain.size - 1) / 2])
            )
        }
    }
}
