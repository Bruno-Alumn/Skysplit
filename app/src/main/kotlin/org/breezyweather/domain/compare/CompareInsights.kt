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
 * Hour at which models disagree the most
 */
data class PeakDivergence(
    val time: Long,
    val metric: CompareMetric,
    val highestModelId: String,
    val highestValue: Double,
    val lowestModelId: String,
    val lowestValue: Double,
)

/**
 * Longest period with good weather for outdoor activities
 */
data class OutdoorWindow(
    val start: Long,
    val end: Long,
    val confidence: Confidence,
)

object CompareInsights {

    private const val LOOK_AHEAD_HOURS = 48

    /**
     * At most one model out of five can forecast rain
     */
    private const val MAX_RAINY_MODELS_RATIO = 0.2
    private const val MIN_WINDOW_HOURS = 2

    /**
     * Below that, disagreements are just noise
     */
    private val CompareMetric.minDivergence: Double
        get() = when (this) {
            CompareMetric.TEMPERATURE -> 1.5
            CompareMetric.WIND -> 2.0
            CompareMetric.PRECIPITATION -> 0.5
            CompareMetric.CLOUD_COVER -> 25.0
            CompareMetric.HUMIDITY -> 15.0
        }

    /**
     * @return null if models agree on the next 48 hours, or if there are less than two of them
     */
    fun findPeakDivergence(
        comparison: ModelComparison,
        metric: CompareMetric = CompareMetric.TEMPERATURE,
    ): PeakDivergence? {
        val index = comparison.nextHours
            .filter { (comparison.consensus[it][metric]?.count ?: 0) >= 2 }
            // Returns the first one if there are many
            .maxByOrNull { comparison.consensus[it][metric]!!.spread }
            ?: return null
        if (comparison.consensus[index][metric]!!.spread < metric.minDivergence) return null

        val values = comparison.samples.mapNotNull { (modelId, samples) ->
            samples[index]?.get(metric)?.let { modelId to it }
        }
        val highest = values.maxBy { it.second }
        val lowest = values.minBy { it.second }
        return PeakDivergence(
            time = comparison.grid.timeAt(index),
            metric = metric,
            highestModelId = highest.first,
            highestValue = highest.second,
            lowestModelId = lowest.first,
            lowestValue = lowest.second
        )
    }

    /**
     * Window for any activity: see [OutdoorPreset.GENERAL]
     */
    fun findBestOutdoorWindow(
        comparison: ModelComparison,
        isDaylight: (time: Long) -> Boolean,
    ): OutdoorWindow? = findBestOutdoorWindow(comparison, OutdoorPreset.GENERAL, isDaylight)

    /**
     * Windows are periods during which each hour is suitable for the activity. The best one is the longest, with hours
     * that are not ideal counting half as much, so that a sunny afternoon beats a slightly longer overcast day. It’s
     * the earliest one if there are many.
     *
     * @param preset what the user plans to do
     * @param isDaylight whether the hour starting at the given time is during the day
     * @return null if there are no two consecutive hours of good weather in the next 48 hours
     */
    fun findBestOutdoorWindow(
        comparison: ModelComparison,
        preset: OutdoorPreset,
        isDaylight: (time: Long) -> Boolean,
    ): OutdoorWindow? {
        var best: IntRange? = null
        var bestScore = 0.0
        var windowStart: Int? = null
        var score = 0.0
        val hours = comparison.nextHours
        for (index in hours.first..hours.last + 1) {
            val weight = if (index <= hours.last && isDaylight(comparison.grid.timeAt(index))) {
                comparison.consensus[index].outdoorWeight(preset)
            } else {
                0.0
            }
            if (weight > 0.0) {
                if (windowStart == null) windowStart = index
                score += weight
            } else if (windowStart != null) {
                val window = windowStart until index
                if (window.count() >= MIN_WINDOW_HOURS && score > bestScore) {
                    best = window
                    bestScore = score
                }
                windowStart = null
                score = 0.0
            }
        }

        return best?.let { window ->
            OutdoorWindow(
                start = comparison.grid.timeAt(window.first),
                end = comparison.grid.timeAt(window.last + 1),
                confidence = if (
                    window.count { comparison.consensus[it].confidence == Confidence.HIGH } * 2 > window.count()
                ) {
                    Confidence.HIGH
                } else {
                    Confidence.MEDIUM
                }
            )
        }
    }

    /**
     * Number of models forecasting rain at any time during the next [hours]. Models can agree that it will rain without
     * agreeing on when.
     */
    fun findRainOutlook(comparison: ModelComparison, hours: Int): RainAgreement? {
        val totals = comparison.samples.values.mapNotNull { samples ->
            samples.take(hours).mapNotNull { it?.rainAmount }.takeIf { it.isNotEmpty() }?.max()
        }
        return ConsensusCalculator.rainAgreementOf(totals)
    }

    private val ModelComparison.nextHours: IntRange
        get() = 0 until minOf(grid.size, LOOK_AHEAD_HOURS)

    /**
     * Whatever the activity is, it must be dry, and models must agree about it
     */
    private val Consensus.isDryAndCertain: Boolean
        get() {
            val rain = rainAgreement ?: return false
            val precipitation = this[CompareMetric.PRECIPITATION] ?: return false
            return confidence != null &&
                confidence >= Confidence.MEDIUM &&
                rain.ratio <= MAX_RAINY_MODELS_RATIO + 1e-6 &&
                precipitation.median < ConsensusCalculator.RAIN_THRESHOLD
        }

    /**
     * @return 0 if this hour is not suitable, see [OutdoorPreset.weightOf] otherwise
     */
    private fun Consensus.outdoorWeight(preset: OutdoorPreset): Double {
        if (!isDryAndCertain) return 0.0
        val wind = this[CompareMetric.WIND] ?: return 0.0
        return preset.weightOf(
            windSpeed = wind.median,
            windGusts = windGusts?.median,
            cloudCover = this[CompareMetric.CLOUD_COVER]?.median
        )
    }
}
