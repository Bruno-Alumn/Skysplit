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
     * A model that is wrong in the same way a few times may only be unlucky
     */
    const val MIN_BIAS_SAMPLES = 8

    /**
     * In °C. Below that, the model is about as often too warm as too cold.
     */
    const val MIN_TEMPERATURE_BIAS = 0.5

    /**
     * In m/s
     */
    const val MIN_WIND_BIAS = 1.0

    /**
     * Number of times a model must have been wrong about rain to tell how it is wrong
     */
    const val MIN_RAIN_ERRORS = 4

    /**
     * Share of errors about rain that must be of the same kind
     */
    const val MIN_RAIN_ERROR_SHARE = 0.75

    /**
     * Leads are only compared to each other from that number of forecasts for each of them
     */
    const val MIN_LEAD_SAMPLES = 4

    /**
     * From how many verified forecasts, and how many points out of 100 ahead of the next one, a model is really the
     * best: with fewer forecasts, a difference of 5 points is common between models that are equally good.
     */
    const val CLEAR_LEAD_SAMPLES = 12
    const val CLEAR_LEAD_MARGIN = 5.0

    /**
     * Scores are made from sums of floating-point numbers
     */
    const val SCORE_PRECISION = 1e-9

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

    /**
     * Share of the overall score
     */
    private val AccuracyMetric.weight: Double
        get() = when (this) {
            AccuracyMetric.TEMPERATURE -> TEMPERATURE_WEIGHT
            AccuracyMetric.RAIN -> RAIN_WEIGHT
            AccuracyMetric.WIND -> WIND_WEIGHT
            AccuracyMetric.OVERALL -> 1.0
        }

    /**
     * Not limited to 0, so that the average of scores is the score of the average error
     */
    private fun temperatureScoreOf(error: Double) = 100 * (1 - error / WORST_TEMPERATURE_ERROR)
    private fun windScoreOf(error: Double) = 100 * (1 - error / WORST_WIND_ERROR)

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
        val buckets = history.buckets.associateByTo(LinkedHashMap()) { it.key }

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
                    temperatureBias = biasOf(
                        snapshot.temperature,
                        measurement?.temperature ?: observation?.temperature
                    ),
                    windBias = biasOf(snapshot.windSpeed, measurement?.windSpeed ?: observation?.windSpeed),
                    isRainForecast = snapshot.precipitation?.let(::isWet),
                    isRainObserved = rain?.let(::isWet)
                )
            }
            if (errors.all { it.isEmpty }) return@filter false

            group.zip(errors).filterNot { (_, error) -> error.isEmpty }.forEach { (snapshot, error) ->
                val bucket = error.toBucket(snapshot, relativeScores = getRelativeScores(error, errors))
                buckets[bucket.key] = buckets[bucket.key]?.plus(bucket) ?: bucket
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

    private val AccuracyBucket.key: Triple<String, Long, Int>
        get() = Triple(modelId, day, leadHours)

    private class SnapshotError(
        /**
         * Forecast − measurement
         */
        val temperatureBias: Double?,
        val windBias: Double?,
        isRainForecast: Boolean?,
        isRainObserved: Boolean?,
    ) {
        val temperature = temperatureBias?.let(::abs)
        val wind = windBias?.let(::abs)
        val isRainRight = if (isRainForecast != null && isRainObserved != null) {
            isRainForecast == isRainObserved
        } else {
            null
        }

        /**
         * Rain was forecast, and didn’t come
         */
        val isFalseAlarm = isRainRight == false && isRainForecast == true

        val isEmpty = temperature == null && wind == null && isRainRight == null

        /**
         * Score of each criterion that could be verified. Scores are not limited, so that their average is the score of
         * the average.
         */
        val scores: Map<AccuracyMetric, Double> = listOfNotNull(
            temperature?.let { AccuracyMetric.TEMPERATURE to temperatureScoreOf(it) },
            isRainRight?.let { AccuracyMetric.RAIN to if (it) 100.0 else 0.0 },
            wind?.let { AccuracyMetric.WIND to windScoreOf(it) }
        ).toMap()

        fun toBucket(snapshot: ForecastSnapshot, relativeScores: Map<AccuracyMetric, Double>) = AccuracyBucket(
            modelId = snapshot.modelId,
            day = dayOf(snapshot.targetTime),
            sampleCount = 1,
            temperatureCount = if (temperature != null) 1 else 0,
            temperatureErrorSum = temperature ?: 0.0,
            windCount = if (wind != null) 1 else 0,
            windErrorSum = wind ?: 0.0,
            rainCount = if (isRainRight != null) 1 else 0,
            rainHits = if (isRainRight == true) 1 else 0,
            relativeCount = if (relativeScores.isNotEmpty()) 1 else 0,
            relativeScoreSum = averageOf(relativeScores.map { (metric, score) -> metric.weight to score }) ?: 0.0,
            leadHours = snapshot.leadHours,
            temperatureBiasSum = temperatureBias ?: 0.0,
            windBiasSum = windBias ?: 0.0,
            rainFalseAlarms = if (isFalseAlarm) 1 else 0,
            temperatureRelativeCount = if (AccuracyMetric.TEMPERATURE in relativeScores) 1 else 0,
            temperatureRelativeSum = relativeScores[AccuracyMetric.TEMPERATURE] ?: 0.0,
            rainRelativeCount = if (AccuracyMetric.RAIN in relativeScores) 1 else 0,
            rainRelativeSum = relativeScores[AccuracyMetric.RAIN] ?: 0.0,
            windRelativeCount = if (AccuracyMetric.WIND in relativeScores) 1 else 0,
            windRelativeSum = relativeScores[AccuracyMetric.WIND] ?: 0.0
        )
    }

    /**
     * How much better than the average of [all] models it is, for each criterion they have in common
     */
    private fun getRelativeScores(error: SnapshotError, all: List<SnapshotError>): Map<AccuracyMetric, Double> {
        return error.scores.mapNotNull { (metric, score) ->
            val others = all.mapNotNull { it.scores[metric] }
            if (others.size < 2) null else metric to score - others.average()
        }.toMap()
    }

    private fun averageOf(scores: List<Pair<Double, Double>>): Double? {
        if (scores.isEmpty()) return null
        return scores.sumOf { (weight, score) -> weight * score } / scores.sumOf { (weight, _) -> weight }
    }

    private fun biasOf(predicted: Double?, actual: Double?): Double? {
        return if (predicted != null && actual != null) predicted - actual else null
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
        val all = history.buckets.reduceOrNull(AccuracyBucket::plus)
        val allByLead = history.buckets.groupBy { it.leadHours }.mapValues { it.value.reduce(AccuracyBucket::plus) }
        val models = history.buckets
            .groupBy { it.modelId }
            .mapNotNull { (_, buckets) -> toAccuracy(buckets, all, allByLead) }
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
            nextCheckTime = pending.minOfOrNull { group -> group.maxOf { it.maturityTime } },
            rankingTime = if (models.any { it.rank != null }) null else getRankingTime(models, pending)
        )
    }

    /**
     * When the first model will have been verified [MIN_SAMPLES] times, if observations are available by then
     */
    private fun getRankingTime(models: List<ModelAccuracy>, pending: List<List<ForecastSnapshot>>): Long? {
        val verified = models.associate { it.modelId to it.sampleCount }
        return pending
            .flatMap { group -> group.map { it.modelId to group.maxOf { snapshot -> snapshot.maturityTime } } }
            .groupBy({ it.first }, { it.second })
            .mapNotNull { (modelId, times) ->
                times.sorted().getOrNull(MIN_SAMPLES - (verified[modelId] ?: 0) - 1)
            }
            .minOrNull()
    }

    private val AccuracyBucket.temperatureError: Double?
        get() = if (temperatureCount > 0) temperatureErrorSum / temperatureCount else null
    private val AccuracyBucket.windError: Double?
        get() = if (windCount > 0) windErrorSum / windCount else null
    private val AccuracyBucket.rainHitRate: Double?
        get() = if (rainCount > 0) rainHits * 100.0 / rainCount else null

    /**
     * Score of average errors, which is not limited to 0
     */
    private fun AccuracyBucket.rawScoreOf(metric: AccuracyMetric): Double? = when (metric) {
        AccuracyMetric.TEMPERATURE -> temperatureError?.let(::temperatureScoreOf)
        AccuracyMetric.RAIN -> rainHitRate
        AccuracyMetric.WIND -> windError?.let(::windScoreOf)
        AccuracyMetric.OVERALL -> averageOf(
            AccuracyMetric.criteria.mapNotNull { criterion -> rawScoreOf(criterion)?.let { criterion.weight to it } }
        )
    }

    /**
     * Number of forecasts that could be compared to those of other models, and sum of differences with their average
     */
    private fun AccuracyBucket.relativeOf(metric: AccuracyMetric): Pair<Int, Double> = when (metric) {
        AccuracyMetric.TEMPERATURE -> temperatureRelativeCount to temperatureRelativeSum
        AccuracyMetric.RAIN -> rainRelativeCount to rainRelativeSum
        AccuracyMetric.WIND -> windRelativeCount to windRelativeSum
        AccuracyMetric.OVERALL -> relativeCount to relativeScoreSum
    }

    /**
     * Models are not always verified for the same hours: one could seem to be the best only because it was verified on calm
     * days. So its score is the average of all models, plus how much better it was than others for the same forecasts.
     * That’s the same as [scoreOf] when they were all verified for the same hours.
     *
     * @param all sum of all models, for the same forecasts as this bucket
     */
    private fun AccuracyBucket.adjustedScoreOf(metric: AccuracyMetric, all: AccuracyBucket?): Double? {
        val (relativeCount, relativeSum) = relativeOf(metric)
        val average = all?.rawScoreOf(metric)
        return if (relativeCount > 0 && average != null) {
            (average + relativeSum / relativeCount).coerceIn(0.0, 100.0)
        } else if (metric == AccuracyMetric.OVERALL) {
            scoreOf(temperatureError, windError, rainHitRate)
        } else {
            rawScoreOf(metric)?.coerceIn(0.0, 100.0)
        }
    }

    /**
     * @param buckets of the same model
     * @param all sum of all models
     * @param allByLead sum of all models for each [AccuracyBucket.leadHours]
     */
    private fun toAccuracy(
        buckets: List<AccuracyBucket>,
        all: AccuracyBucket?,
        allByLead: Map<Int, AccuracyBucket>,
    ): ModelAccuracy? {
        val total = buckets.reduce(AccuracyBucket::plus)
        // Only these ones know in which way the model was wrong
        val byLead = buckets.filter { it.leadHours != 0 }.groupBy { it.leadHours }
            .mapValues { it.value.reduce(AccuracyBucket::plus) }
        val detailed = byLead.values.reduceOrNull(AccuracyBucket::plus)
        return ModelAccuracy(
            modelId = total.modelId,
            sampleCount = total.sampleCount,
            temperatureError = total.temperatureError,
            windError = total.windError,
            rainHitRate = total.rainHitRate,
            score = total.adjustedScoreOf(AccuracyMetric.OVERALL, all) ?: return null,
            rank = null,
            temperatureCount = total.temperatureCount,
            windCount = total.windCount,
            rainCount = total.rainCount,
            criterionScores = AccuracyMetric.criteria.mapNotNull { metric ->
                total.adjustedScoreOf(metric, all)?.let { metric to it }
            }.toMap(),
            temperatureBias = detailed?.temperatureBias,
            windBias = detailed?.windBias,
            tendencies = detailed?.tendencies.orEmpty(),
            leads = byLead.toSortedMap().map { (leadHours, lead) ->
                LeadAccuracy(
                    leadHours = leadHours,
                    sampleCount = lead.sampleCount,
                    temperatureCount = lead.temperatureCount,
                    temperatureError = lead.temperatureError,
                    windCount = lead.windCount,
                    windError = lead.windError,
                    rainCount = lead.rainCount,
                    rainHitRate = lead.rainHitRate,
                    score = lead.adjustedScoreOf(AccuracyMetric.OVERALL, allByLead[leadHours])
                )
            }
        )
    }

    private val AccuracyBucket.temperatureBias: Double?
        get() = if (temperatureCount > 0) temperatureBiasSum / temperatureCount else null
    private val AccuracyBucket.windBias: Double?
        get() = if (windCount > 0) windBiasSum / windCount else null

    /**
     * Errors that mostly go the same way, when there are enough of them to be sure
     */
    private val AccuracyBucket.tendencies: List<AccuracyTendency>
        get() = listOfNotNull(
            temperatureBias?.toTendency(AccuracyMetric.TEMPERATURE, temperatureCount, MIN_TEMPERATURE_BIAS),
            rainTendency,
            windBias?.toTendency(AccuracyMetric.WIND, windCount, MIN_WIND_BIAS)
        )

    private fun Double.toTendency(metric: AccuracyMetric, sampleCount: Int, minimum: Double): AccuracyTendency? {
        if (sampleCount < MIN_BIAS_SAMPLES || abs(this) < minimum - EPSILON) return null
        return AccuracyTendency(metric, isOver = this > 0, value = this)
    }

    /**
     * A model forecasting rain more often than it rains is wrong with rain that doesn’t come, more than with rain it
     * didn’t see
     */
    private val AccuracyBucket.rainTendency: AccuracyTendency?
        get() {
            val errors = rainCount - rainHits
            if (rainCount < MIN_BIAS_SAMPLES || errors < MIN_RAIN_ERRORS) return null
            val falseAlarmShare = rainFalseAlarms.toDouble() / errors
            return AccuracyTendency(
                metric = AccuracyMetric.RAIN,
                isOver = falseAlarmShare >= 0.5,
                value = falseAlarmShare * 100
            ).takeIf { maxOf(falseAlarmShare, 1 - falseAlarmShare) >= MIN_RAIN_ERROR_SHARE - EPSILON }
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
