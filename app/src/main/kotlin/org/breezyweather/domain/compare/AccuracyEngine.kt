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

import kotlin.math.abs

/**
 * Compares what models said to what happened. It has no state: it returns an updated history.
 */
object AccuracyEngine {
    val LEAD_HOURS = listOf(6, 12, 24)

    /**
     * Below this amount in an hour, in mm, nobody would say it rained
     */
    const val WET_THRESHOLD = 0.2

    /**
     * No ranking below that, it would only be luck
     */
    const val MIN_SAMPLES = 6

    const val WINDOW_IN_DAYS = 30

    /**
     * Older forecasts can no longer be verified
     */
    const val MAX_PENDING_AGE = 72 * HOUR_IN_MILLIS

    /**
     * If we still don’t know whether it rained after that time, only verify the rest
     */
    private const val RAIN_PATIENCE = 36 * HOUR_IN_MILLIS

    /**
     * A measurement can be used for the closest hour, if it was made shortly before or after
     */
    private const val MEASUREMENT_TOLERANCE = 20 * 60_000L

    /**
     * An older forecast would be at a disadvantage
     */
    private const val MAX_FORECAST_AGE = 3 * HOUR_IN_MILLIS

    private const val DAY_IN_MILLIS = 24 * HOUR_IN_MILLIS
    private const val EPSILON = 1e-6

    // An average error of 5 °C or 5 m/s is worthless
    private const val WORST_TEMPERATURE_ERROR = 5.0
    private const val WORST_WIND_ERROR = 5.0
    private const val TEMPERATURE_WEIGHT = 0.5
    private const val RAIN_WEIGHT = 0.3
    private const val WIND_WEIGHT = 0.2

    fun isWet(precipitation: Double): Boolean = precipitation >= WET_THRESHOLD - EPSILON

    /**
     * Remembers what models currently predict for later. The same forecast can safely be given many times.
     *
     * Hours are counted from [now] and not from the time each forecast was fetched, so that all models are asked the same
     * question.
     */
    fun capture(history: AccuracyHistory, forecasts: Collection<ModelForecast>, now: Long): AccuracyHistory {
        val snapshots = forecasts.filter { abs(now - it.fetchedAt) <= MAX_FORECAST_AGE }.flatMap { forecast ->
            LEAD_HOURS.mapNotNull { leadHours ->
                val targetTime = closestHour(now) + leadHours * HOUR_IN_MILLIS
                val sample = ForecastAligner.align(forecast, TimeGrid(targetTime, 1)).first()
                    ?: return@mapNotNull null
                ForecastSnapshot(
                    modelId = forecast.modelId,
                    leadHours = leadHours,
                    targetTime = targetTime,
                    temperature = sample.temperature,
                    windSpeed = sample.windSpeed,
                    precipitation = sample.rainAmount,
                    rainStart = sample.precipitationStep?.start ?: targetTime,
                    rainHours = sample.precipitationStep?.hours ?: 1
                ).takeIf { it.temperature != null || it.windSpeed != null || it.precipitation != null }
            }
        }
        // Fetching again within the same hour is not a new forecast
        val added = snapshots.filter { snapshot -> history.pending.none { it.isSameTarget(snapshot) } }
        return if (added.isEmpty()) history else history.copy(pending = history.pending + added)
    }

    /**
     * Current weather, as measured at [time]
     */
    fun addMeasurement(
        history: AccuracyHistory,
        time: Long,
        temperature: Double?,
        windSpeed: Double?,
    ): AccuracyHistory {
        val hour = closestHour(time)
        if (abs(time - hour) > MEASUREMENT_TOLERANCE || (temperature == null && windSpeed == null)) return history
        val measurement = HourlyObservation(hour, temperature, windSpeed)
        return if (measurement in history.measurements) {
            history
        } else {
            history.copy(measurements = history.measurements.filter { it.time != hour } + measurement)
        }
    }

    /**
     * Forecasts for which the hour is over
     */
    fun getMatured(history: AccuracyHistory, now: Long): List<ForecastSnapshot> {
        return history.pending.toGroups().filter { it.isMatured(now) }.flatten()
    }

    /**
     * Verifies matured forecasts for which there is an observation, and keeps others for later
     */
    fun verify(
        history: AccuracyHistory,
        observations: Collection<HourlyObservation>,
        now: Long,
    ): AccuracyHistory {
        val observationsByTime = observations.associateBy { it.time }
        val measurementsByTime = history.measurements.associateBy { it.time }
        val buckets = history.buckets.associateByTo(LinkedHashMap()) { it.modelId to it.day }

        val verified = history.pending.toGroups().filter { it.isMatured(now) }.filter { group ->
            val targetTime = group.first().targetTime
            val observation = observationsByTime[targetTime]
            val measurement = measurementsByTime[targetTime]
            val errors = group.map { snapshot ->
                val rain = getRain(snapshot, observationsByTime)
                if (snapshot.precipitation != null && rain == null && now - targetTime < RAIN_PATIENCE) {
                    return@filter false
                }
                SnapshotError(
                    temperature = errorOf(snapshot.temperature, measurement?.temperature ?: observation?.temperature),
                    wind = errorOf(snapshot.windSpeed, measurement?.windSpeed ?: observation?.windSpeed),
                    isRainRight = snapshot.precipitation?.let { predicted ->
                        rain?.let { isWet(predicted) == isWet(it) }
                    }
                )
            }
            if (errors.all { it.isEmpty }) return@filter false

            group.zip(errors).filterNot { (_, error) -> error.isEmpty }.forEach { (snapshot, error) ->
                val bucket = error.toBucket(snapshot, relativeScore = getRelativeScore(error, errors))
                val key = bucket.modelId to bucket.day
                buckets[key] = buckets[key]?.plus(bucket) ?: bucket
            }
            true
        }.flatten().toSet()
        return prune(
            history.copy(pending = history.pending.filter { it !in verified }, buckets = buckets.values.toList()),
            now
        )
    }

    /**
     * Forecasts made at the same time for the same hour, by different models. They are verified together.
     *
     * The main source is recorded each time weather is updated, whereas others are only when they are compared. Hours
     * for which it would be the only one are ignored.
     */
    private fun List<ForecastSnapshot>.toGroups(): List<List<ForecastSnapshot>> {
        return groupBy { it.targetTime to it.leadHours }.values
            .filter { group -> group.any { !it.modelId.startsWith(CompareModel.PRIMARY_ID) } }
    }

    private fun List<ForecastSnapshot>.isMatured(now: Long) = all { it.maturityTime <= now }

    /**
     * What fell during the period of the forecast. When a model has a step of 3 hours, we don’t know which one of them is
     * wet, so being dry during one of them doesn’t mean it was wrong.
     *
     * @return null if it’s not known for the whole period
     */
    private fun getRain(snapshot: ForecastSnapshot, observations: Map<Long, HourlyObservation>): Double? {
        val firstHour = Math.floorDiv(snapshot.rainStart, HOUR_IN_MILLIS) * HOUR_IN_MILLIS
        return (0 until snapshot.rainHours).sumOf {
            observations[firstHour + it * HOUR_IN_MILLIS]?.precipitation ?: return null
        }
    }

    private class SnapshotError(
        val temperature: Double?,
        val wind: Double?,
        val isRainRight: Boolean?,
    ) {
        val isEmpty = temperature == null && wind == null && isRainRight == null

        /**
         * Weight to score of each criterion. Scores are not limited, so that their average is the score of the average.
         */
        val scores: List<Pair<Double, Double>?> = listOf(
            temperature?.let { TEMPERATURE_WEIGHT to 100 * (1 - it / WORST_TEMPERATURE_ERROR) },
            isRainRight?.let { RAIN_WEIGHT to if (it) 100.0 else 0.0 },
            wind?.let { WIND_WEIGHT to 100 * (1 - it / WORST_WIND_ERROR) }
        )

        fun toBucket(snapshot: ForecastSnapshot, relativeScore: Double?) = AccuracyBucket(
            modelId = snapshot.modelId,
            day = dayOf(snapshot.targetTime),
            sampleCount = 1,
            temperatureCount = if (temperature != null) 1 else 0,
            temperatureErrorSum = temperature ?: 0.0,
            windCount = if (wind != null) 1 else 0,
            windErrorSum = wind ?: 0.0,
            rainCount = if (isRainRight != null) 1 else 0,
            rainHits = if (isRainRight == true) 1 else 0,
            relativeCount = if (relativeScore != null) 1 else 0,
            relativeScoreSum = relativeScore ?: 0.0
        )
    }

    /**
     * How much better than the average of [all] models it is, for criteria they have in common
     */
    private fun getRelativeScore(error: SnapshotError, all: List<SnapshotError>): Double? {
        val differences = error.scores.mapIndexedNotNull { index, score ->
            val others = all.mapNotNull { it.scores[index]?.second }
            if (score == null || others.size < 2) null else score.first to score.second - others.average()
        }
        return averageOf(differences)
    }

    private fun averageOf(scores: List<Pair<Double, Double>>): Double? {
        if (scores.isEmpty()) return null
        return scores.sumOf { (weight, score) -> weight * score } / scores.sumOf { (weight, _) -> weight }
    }

    private fun errorOf(predicted: Double?, actual: Double?): Double? {
        return if (predicted != null && actual != null) abs(predicted - actual) else null
    }

    fun prune(history: AccuracyHistory, now: Long): AccuracyHistory {
        val firstDay = dayOf(now) - WINDOW_IN_DAYS + 1
        return history.copy(
            // The device clock may have been changed, so there may also be things in the future
            pending = history.pending.filter {
                it.targetTime in now - MAX_PENDING_AGE..now + (LEAD_HOURS.max() + 1) * HOUR_IN_MILLIS
            },
            measurements = history.measurements.filter { it.time in now - MAX_PENDING_AGE..now + HOUR_IN_MILLIS },
            buckets = history.buckets.filter { it.day in firstDay..dayOf(now) }
        )
    }

    fun getReport(history: AccuracyHistory): AccuracyReport {
        val average = history.buckets.reduceOrNull(AccuracyBucket::plus)?.let {
            averageOf(
                listOfNotNull(
                    it.temperatureError?.let { error ->
                        TEMPERATURE_WEIGHT to 100 * (1 - error / WORST_TEMPERATURE_ERROR)
                    },
                    it.rainHitRate?.let { rate -> RAIN_WEIGHT to rate },
                    it.windError?.let { error -> WIND_WEIGHT to 100 * (1 - error / WORST_WIND_ERROR) }
                )
            )
        }
        val models = history.buckets
            .groupBy { it.modelId }
            .mapNotNull { (_, buckets) -> buckets.reduce(AccuracyBucket::plus).toAccuracy(average) }
            .sortedWith(
                compareByDescending<ModelAccuracy> { it.sampleCount >= MIN_SAMPLES }
                    .thenByDescending { it.score }
                    .thenByDescending { it.sampleCount }
                    .thenBy { it.modelId }
            )
            .mapIndexed { index, model ->
                if (model.sampleCount >= MIN_SAMPLES) model.copy(rank = index + 1) else model
            }
        val pending = history.pending.toGroups()
        return AccuracyReport(
            models = models,
            pendingCount = pending.sumOf { it.size },
            nextCheckTime = pending.minOfOrNull { group -> group.maxOf { it.maturityTime } }
        )
    }

    private val AccuracyBucket.temperatureError: Double?
        get() = if (temperatureCount > 0) temperatureErrorSum / temperatureCount else null
    private val AccuracyBucket.windError: Double?
        get() = if (windCount > 0) windErrorSum / windCount else null
    private val AccuracyBucket.rainHitRate: Double?
        get() = if (rainCount > 0) rainHits * 100.0 / rainCount else null

    /**
     * Models are not always verified for the same hours: one could seem to be the best only because it was verified on calm
     * days. So its score is the average of all models, plus how much better it was than others for the same forecasts.
     * That’s the same as [scoreOf] when they were all verified for the same hours.
     */
    private fun AccuracyBucket.toAccuracy(average: Double?): ModelAccuracy? {
        val score = if (relativeCount > 0 && average != null) {
            (average + relativeScoreSum / relativeCount).coerceIn(0.0, 100.0)
        } else {
            scoreOf(temperatureError, windError, rainHitRate)
        }
        return ModelAccuracy(
            modelId = modelId,
            sampleCount = sampleCount,
            temperatureError = temperatureError,
            windError = windError,
            rainHitRate = rainHitRate,
            score = score ?: return null,
            rank = null
        )
    }

    /**
     * Average of the three criteria. If one is missing, others keep their relative weights.
     */
    fun scoreOf(temperatureError: Double?, windError: Double?, rainHitRate: Double?): Double? = averageOf(
        listOfNotNull(
            temperatureError?.let { TEMPERATURE_WEIGHT to 100 * (1 - it / WORST_TEMPERATURE_ERROR).coerceAtLeast(0.0) },
            rainHitRate?.let { RAIN_WEIGHT to it },
            windError?.let { WIND_WEIGHT to 100 * (1 - it / WORST_WIND_ERROR).coerceAtLeast(0.0) }
        )
    )

    private fun closestHour(time: Long) = Math.floorDiv(time + HOUR_IN_MILLIS / 2, HOUR_IN_MILLIS) * HOUR_IN_MILLIS

    private fun dayOf(time: Long) = Math.floorDiv(time, DAY_IN_MILLIS)
}
