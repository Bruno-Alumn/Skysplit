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
) {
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

    companion object {
        fun create(comparison: ModelComparison, hours: Int): ConsensusSummary {
            val now = comparison.consensus.firstOrNull()
            return ConsensusSummary(
                temperature = now?.get(CompareMetric.TEMPERATURE),
                confidence = now?.confidence,
                rain = findRain(comparison, hours),
                modelTemperatures = comparison.samples.mapNotNull { (modelId, samples) ->
                    samples.firstOrNull()?.temperature?.let { modelId to it }
                }
            )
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
