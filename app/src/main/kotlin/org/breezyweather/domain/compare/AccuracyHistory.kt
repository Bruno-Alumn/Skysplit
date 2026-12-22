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

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What a model predicted for a given hour, a few hours before. Kept until we know what the weather was.
 */
@Serializable
data class ForecastSnapshot(
    @SerialName("m") val modelId: String,
    /**
     * How many hours in advance the forecast was made
     */
    @SerialName("l") val leadHours: Int,
    /**
     * Start of the UTC hour, in milliseconds
     */
    @SerialName("t") val targetTime: Long,
    @SerialName("c") val temperature: Double? = null,
    @SerialName("w") val windSpeed: Double? = null,
    /**
     * See [HourlySample.rainAmount]
     */
    @SerialName("p") val precipitation: Double? = null,
    /**
     * [precipitation] is a total from that time, during [rainHours]
     */
    @SerialName("s") val rainStart: Long = targetTime,
    @SerialName("h") val rainHours: Int = 1,
) {
    /**
     * From which time it can be verified
     */
    val maturityTime: Long
        get() = maxOf(targetTime + HOUR_IN_MILLIS, rainStart + rainHours * HOUR_IN_MILLIS)

    fun isSameTarget(other: ForecastSnapshot): Boolean {
        return modelId == other.modelId && leadHours == other.leadHours && targetTime == other.targetTime
    }
}

/**
 * What the weather was during a given hour
 */
@Serializable
data class HourlyObservation(
    /**
     * Start of the UTC hour, in milliseconds
     */
    @SerialName("t") val time: Long,
    @SerialName("c") val temperature: Double? = null,
    @SerialName("w") val windSpeed: Double? = null,
    /**
     * From [time] to the next hour. Null as long as the hour is not over.
     */
    @SerialName("p") val precipitation: Double? = null,
)

/**
 * What models can be ranked by
 */
enum class AccuracyMetric {
    /**
     * All criteria below, see [AccuracyEngine.scoreOf]
     */
    OVERALL,
    TEMPERATURE,
    RAIN,
    WIND,
    ;

    companion object {
        /**
         * What is measured. [OVERALL] is made from them.
         */
        val criteria: List<AccuracyMetric> = listOf(TEMPERATURE, RAIN, WIND)
    }
}

/**
 * Errors of a model for all snapshots of a UTC day made the same number of hours in advance. Only sums are kept, so
 * that 30 days of 6 models take about 150 kB.
 */
@Serializable
data class AccuracyBucket(
    @SerialName("m") val modelId: String,
    /**
     * Number of days since epoch
     */
    @SerialName("d") val day: Long,
    @SerialName("n") val sampleCount: Int = 0,
    @SerialName("cn") val temperatureCount: Int = 0,
    @SerialName("ce") val temperatureErrorSum: Double = 0.0,
    @SerialName("wn") val windCount: Int = 0,
    @SerialName("we") val windErrorSum: Double = 0.0,
    @SerialName("rn") val rainCount: Int = 0,
    @SerialName("rh") val rainHits: Int = 0,
    /**
     * Number of samples for which there was at least another model to compare to
     */
    @SerialName("vn") val relativeCount: Int = 0,
    /**
     * Sum of differences between the score of this model, and the average score of all models for the same forecast
     */
    @SerialName("vs") val relativeScoreSum: Double = 0.0,
    /**
     * See [ForecastSnapshot.leadHours]. 0 for what was verified before leads were kept apart: it has none of the values
     * below.
     */
    @SerialName("l") val leadHours: Int = 0,
    /**
     * Sum of forecast − measurement, which is positive when the model is too warm
     */
    @SerialName("cb") val temperatureBiasSum: Double = 0.0,
    /**
     * Positive when the model sees more wind than there is
     */
    @SerialName("wb") val windBiasSum: Double = 0.0,
    /**
     * Number of times rain was forecast and didn’t come. Other errors are rain that was not forecast.
     */
    @SerialName("rf") val rainFalseAlarms: Int = 0,
    /**
     * Same as [relativeCount] and [relativeScoreSum], for each criterion
     */
    @SerialName("cv") val temperatureRelativeCount: Int = 0,
    @SerialName("cs") val temperatureRelativeSum: Double = 0.0,
    @SerialName("rv") val rainRelativeCount: Int = 0,
    @SerialName("rs") val rainRelativeSum: Double = 0.0,
    @SerialName("wv") val windRelativeCount: Int = 0,
    @SerialName("ws") val windRelativeSum: Double = 0.0,
) {
    /**
     * [modelId], [day] and [leadHours] are the ones of this bucket
     */
    operator fun plus(other: AccuracyBucket) = copy(
        sampleCount = sampleCount + other.sampleCount,
        temperatureCount = temperatureCount + other.temperatureCount,
        temperatureErrorSum = temperatureErrorSum + other.temperatureErrorSum,
        windCount = windCount + other.windCount,
        windErrorSum = windErrorSum + other.windErrorSum,
        rainCount = rainCount + other.rainCount,
        rainHits = rainHits + other.rainHits,
        relativeCount = relativeCount + other.relativeCount,
        relativeScoreSum = relativeScoreSum + other.relativeScoreSum,
        temperatureBiasSum = temperatureBiasSum + other.temperatureBiasSum,
        windBiasSum = windBiasSum + other.windBiasSum,
        rainFalseAlarms = rainFalseAlarms + other.rainFalseAlarms,
        temperatureRelativeCount = temperatureRelativeCount + other.temperatureRelativeCount,
        temperatureRelativeSum = temperatureRelativeSum + other.temperatureRelativeSum,
        rainRelativeCount = rainRelativeCount + other.rainRelativeCount,
        rainRelativeSum = rainRelativeSum + other.rainRelativeSum,
        windRelativeCount = windRelativeCount + other.windRelativeCount,
        windRelativeSum = windRelativeSum + other.windRelativeSum
    )
}

/**
 * Everything we know about the accuracy of models at a given place
 */
@Serializable
data class AccuracyHistory(
    val pending: List<ForecastSnapshot> = emptyList(),
    /**
     * Measured by the source of current weather. More reliable than [HourlyObservation]s deduced from models, but we only
     * have those of hours when weather was updated.
     */
    val measurements: List<HourlyObservation> = emptyList(),
    val buckets: List<AccuracyBucket> = emptyList(),
)

/**
 * Way a model is wrong most of the time
 */
data class AccuracyTendency(
    /**
     * One of [AccuracyMetric.criteria]
     */
    val metric: AccuracyMetric,
    /**
     * Whether the model forecasts more than what happens: too warm, too windy, or rain that doesn’t come
     */
    val isOver: Boolean,
    /**
     * Average of forecast − measurement, in °C or in m/s. For rain, it’s the share of errors that were rain forecast
     * for nothing, in %: 100 if the model never missed rain, 0 if it never forecast it for nothing.
     */
    val value: Double,
)

/**
 * Accuracy of a model for forecasts made a given number of hours in advance
 */
data class LeadAccuracy(
    val leadHours: Int,
    val sampleCount: Int,
    val temperatureCount: Int,
    /**
     * Same units as [ModelAccuracy]
     */
    val temperatureError: Double?,
    val windCount: Int,
    val windError: Double?,
    val rainCount: Int,
    val rainHitRate: Double?,
    /**
     * Same as [ModelAccuracy.score], compared to other models for the same lead
     */
    val score: Double?,
) {
    fun countOf(metric: AccuracyMetric): Int = when (metric) {
        AccuracyMetric.OVERALL -> sampleCount
        AccuracyMetric.TEMPERATURE -> temperatureCount
        AccuracyMetric.RAIN -> rainCount
        AccuracyMetric.WIND -> windCount
    }

    /**
     * Score, average error or hit rate
     */
    fun valueOf(metric: AccuracyMetric): Double? = when (metric) {
        AccuracyMetric.OVERALL -> score
        AccuracyMetric.TEMPERATURE -> temperatureError
        AccuracyMetric.RAIN -> rainHitRate
        AccuracyMetric.WIND -> windError
    }
}

/**
 * Rolling accuracy of a model
 */
data class ModelAccuracy(
    val modelId: String,
    val sampleCount: Int,
    /**
     * Mean absolute error in °C
     */
    val temperatureError: Double?,
    /**
     * Mean absolute error in m/s
     */
    val windError: Double?,
    /**
     * How often the model was right about whether it would rain, in %
     */
    val rainHitRate: Double?,
    /**
     * From 0 to 100. Doesn’t depend on whether the weather was easy to predict when this model was verified.
     */
    val score: Double,
    /**
     * Starts at 1. Null if there are not enough samples yet.
     */
    val rank: Int?,
    /**
     * Number of forecasts that were verified for each criterion
     */
    val temperatureCount: Int = 0,
    val windCount: Int = 0,
    val rainCount: Int = 0,
    /**
     * From 0 to 100 for each of [AccuracyMetric.criteria] that was verified, adjusted in the same way as [score]
     */
    val criterionScores: Map<AccuracyMetric, Double> = emptyMap(),
    /**
     * Average of forecast − measurement in °C, which is positive when the model is too warm. It’s about 0 when the
     * model is as often too warm as too cold, whatever [temperatureError] is.
     */
    val temperatureBias: Double? = null,
    /**
     * Average of forecast − measurement in m/s
     */
    val windBias: Double? = null,
    /**
     * Only what is systematic enough to be worth telling, with at most one for each criterion
     */
    val tendencies: List<AccuracyTendency> = emptyList(),
    /**
     * From the shortest lead to the longest one, for those that were verified
     */
    val leads: List<LeadAccuracy> = emptyList(),
) {
    fun countOf(metric: AccuracyMetric): Int = when (metric) {
        AccuracyMetric.OVERALL -> sampleCount
        AccuracyMetric.TEMPERATURE -> temperatureCount
        AccuracyMetric.RAIN -> rainCount
        AccuracyMetric.WIND -> windCount
    }

    /**
     * What the model is ranked by, from 0 to 100
     */
    fun scoreOf(metric: AccuracyMetric): Double? {
        return if (metric == AccuracyMetric.OVERALL) score else criterionScores[metric]
    }

    /**
     * What it means for the user: score, average error or hit rate
     */
    fun valueOf(metric: AccuracyMetric): Double? = when (metric) {
        AccuracyMetric.OVERALL -> score
        AccuracyMetric.TEMPERATURE -> temperatureError
        AccuracyMetric.RAIN -> rainHitRate
        AccuracyMetric.WIND -> windError
    }

    /**
     * @return for [AccuracyMetric.OVERALL], everything the model tends to get wrong
     */
    fun tendenciesOf(metric: AccuracyMetric): List<AccuracyTendency> {
        return if (metric == AccuracyMetric.OVERALL) tendencies else tendencies.filter { it.metric == metric }
    }

    fun leadOf(leadHours: Int): LeadAccuracy? = leads.firstOrNull { it.leadHours == leadHours }
}

/**
 * Place of a model for a given [AccuracyMetric]
 */
data class ModelRanking(
    val accuracy: ModelAccuracy,
    /**
     * From 0 to 100. Null if the model was never verified for this metric.
     */
    val score: Double?,
    val sampleCount: Int,
    /**
     * Starts at 1. Null if there are not enough samples yet.
     */
    val rank: Int?,
    /**
     * [score] compared to the one of the best model, from 0 to 1. Null if there is no [rank].
     */
    val relativeScore: Double? = null,
) {
    val modelId: String
        get() = accuracy.modelId
}

/**
 * Model that is ahead of others by more than what luck explains
 */
data class AccuracyLeader(
    val modelId: String,
    val runnerUpId: String,
    /**
     * How many points out of 100 it is ahead of [runnerUpId]
     */
    val margin: Double,
)

data class AccuracyReport(
    /**
     * Ranked models first, from the best to the worst
     */
    val models: List<ModelAccuracy> = emptyList(),
    /**
     * Number of forecasts that will be verified later
     */
    val pendingCount: Int = 0,
    /**
     * When the next forecast can be verified, which may already be in the past
     */
    val nextCheckTime: Long? = null,
    /**
     * When there will be enough verified forecasts to rank a first model, if those that are waiting are enough for
     * that. Null once a model is ranked.
     */
    val rankingTime: Long? = null,
) {
    /**
     * Ranks only depend on models that are kept
     */
    fun filter(modelIds: Collection<String>): AccuracyReport {
        val models = models.filter { it.modelId in modelIds }
        return copy(models = models.mapIndexed { index, model -> model.copy(rank = model.rank?.let { index + 1 }) })
    }

    /**
     * Number of verified forecasts of the model that has the most of them
     */
    val checkCount: Int
        get() = checkCountOf(AccuracyMetric.OVERALL)

    val isLearning: Boolean
        get() = isLearning(AccuracyMetric.OVERALL)

    /**
     * Being the best means nothing without anyone to compare to
     */
    val bestModelId: String?
        get() = bestModelIdOf(AccuracyMetric.OVERALL)

    /**
     * All models from the best to the worst for this metric, then those that can’t be ranked yet
     */
    fun rankingOf(metric: AccuracyMetric): List<ModelRanking> {
        val ranking = if (metric == AccuracyMetric.OVERALL) {
            models.map { ModelRanking(it, it.score, it.sampleCount, it.rank) }
        } else {
            models
                .map { ModelRanking(it, it.scoreOf(metric), it.countOf(metric), rank = null) }
                .sortedWith(
                    compareByDescending<ModelRanking> { it.isRankable }
                        .thenByDescending { it.score ?: Double.NEGATIVE_INFINITY }
                        .thenByDescending { it.sampleCount }
                        .thenBy { it.modelId }
                )
                .mapIndexed { index, model -> if (model.isRankable) model.copy(rank = index + 1) else model }
        }
        val bestScore = ranking.firstOrNull { it.rank != null }?.score ?: return ranking
        return ranking.map { model ->
            if (model.rank == null || model.score == null) {
                model
            } else {
                // All of them are equally bad if the best one has no point at all
                model.copy(relativeScore = if (bestScore > 0) (model.score / bestScore).coerceIn(0.0, 1.0) else 1.0)
            }
        }
    }

    private val ModelRanking.isRankable: Boolean
        get() = score != null && sampleCount >= AccuracyEngine.MIN_SAMPLES

    fun checkCountOf(metric: AccuracyMetric): Int = models.maxOfOrNull { it.countOf(metric) } ?: 0

    fun isLearning(metric: AccuracyMetric): Boolean = rankingOf(metric).none { it.rank != null }

    fun bestModelIdOf(metric: AccuracyMetric): String? {
        val ranking = rankingOf(metric)
        return ranking.firstOrNull { it.rank == 1 }?.modelId?.takeIf { ranking.count { it.rank != null } >= 2 }
    }

    /**
     * @return null as long as the best model could be another one with a few more forecasts
     */
    fun leaderOf(metric: AccuracyMetric): AccuracyLeader? {
        val (best, runnerUp) = rankingOf(metric).filter { it.rank != null }.takeIf { it.size >= 2 } ?: return null
        val margin = best.score!! - runnerUp.score!!
        return AccuracyLeader(best.modelId, runnerUp.modelId, margin).takeIf {
            best.sampleCount >= AccuracyEngine.CLEAR_LEAD_SAMPLES &&
                margin >= AccuracyEngine.CLEAR_LEAD_MARGIN - AccuracyEngine.SCORE_PRECISION
        }
    }
}
