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
 * Errors of a model for all snapshots of a UTC day. Only sums are kept, so that 30 days take less than 20 kB.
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
) {
    /**
     * [modelId] and [day] are the ones of this bucket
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
        relativeScoreSum = relativeScoreSum + other.relativeScoreSum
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
        get() = models.maxOfOrNull { it.sampleCount } ?: 0

    val isLearning: Boolean
        get() = models.none { it.rank != null }

    /**
     * Being the best means nothing without anyone to compare to
     */
    val bestModelId: String?
        get() = models.firstOrNull { it.rank == 1 }?.modelId?.takeIf { models.count { it.rank != null } >= 2 }
}
