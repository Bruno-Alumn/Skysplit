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
     * About 25 km/h, which is a moderate breeze
     */
    private const val MAX_WIND_SPEED = 7.0

    /**
     * About 45 km/h
     */
    private const val MAX_WIND_GUSTS = 12.5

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
     * @param isDaylight whether the hour starting at the given time is during the day
     * @return null if there are no two consecutive hours of good weather in the next 48 hours
     */
    fun findBestOutdoorWindow(
        comparison: ModelComparison,
        isDaylight: (time: Long) -> Boolean,
    ): OutdoorWindow? {
        var best: IntRange? = null
        var windowStart: Int? = null
        val hours = comparison.nextHours
        for (index in hours.first..hours.last + 1) {
            val isSuitable = index <= hours.last &&
                comparison.consensus[index].isSuitableForOutdoor &&
                isDaylight(comparison.grid.timeAt(index))
            if (isSuitable) {
                if (windowStart == null) windowStart = index
            } else if (windowStart != null) {
                val window = windowStart until index
                if (window.count() > (best?.count() ?: 0)) best = window
                windowStart = null
            }
        }

        return best?.takeIf { it.count() >= MIN_WINDOW_HOURS }?.let { window ->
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
            samples.take(hours).mapNotNull { it?.precipitation }.takeIf { it.isNotEmpty() }?.max()
        }
        return ConsensusCalculator.rainAgreementOf(totals)
    }

    private val ModelComparison.nextHours: IntRange
        get() = 0 until minOf(grid.size, LOOK_AHEAD_HOURS)

    private val Consensus.isSuitableForOutdoor: Boolean
        get() {
            val rain = rainAgreement ?: return false
            val wind = this[CompareMetric.WIND] ?: return false
            return confidence != null &&
                confidence >= Confidence.MEDIUM &&
                rain.ratio <= MAX_RAINY_MODELS_RATIO + 1e-6 &&
                this[CompareMetric.PRECIPITATION]!!.median < ConsensusCalculator.RAIN_THRESHOLD &&
                wind.median <= MAX_WIND_SPEED &&
                (windGusts?.median ?: 0.0) <= MAX_WIND_GUSTS
        }
}
