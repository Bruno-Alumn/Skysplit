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
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/**
 * From which point models disagree so much that it’s worth telling the user
 */
enum class DivergenceSensitivity(
    val id: String,
    /**
     * In mm within [DivergenceDetector.RAIN_WINDOW_HOURS] hours, for the wettest model
     */
    val rainAmount: Double,
    /**
     * Share of models for which nothing happens: no rain at all, or no gust worth mentioning
     */
    val quietShare: Double,
    /**
     * In °C, between the coldest and the hottest model
     */
    val temperatureSpread: Double,
    /**
     * In m/s, for the model with the strongest gusts
     */
    val gustSpeed: Double,
) {
    STANDARD("standard", rainAmount = 3.0, quietShare = 0.4, temperatureSpread = 5.0, gustSpeed = 55 / 3.6),

    /**
     * Only the most striking ones
     */
    STRICT("strict", rainAmount = 6.0, quietShare = 0.5, temperatureSpread = 7.0, gustSpeed = 75 / 3.6),
    ;

    companion object {
        fun getInstance(id: String?) = entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

sealed interface Divergence {
    /**
     * Start of the hour that matters the most
     */
    val time: Long

    /**
     * From the start of the first hour to the start of the last hour for which models disagree
     */
    val period: LongRange
    val highestModelId: String
    val highestValue: Double
    val metric: CompareMetric

    /**
     * What each model says, from the highest to the lowest. Empty if it’s not known.
     */
    val predictions: List<Prediction>

    /**
     * Models that are the furthest from [highestModelId], in the same order as [predictions]
     */
    val opposingModelIds: List<String>

    data class Prediction(
        val modelId: String,
        /**
         * Same unit and same period as [highestValue]
         */
        val value: Double,
    )

    data class Rain(
        override val time: Long,
        /**
         * Start of the hours for which [highestValue] is a total
         */
        val windowStart: Long,
        override val highestModelId: String,
        override val highestValue: Double,
        val dryModels: Int,
        val totalModels: Int,
        override val period: LongRange,
        override val predictions: List<Prediction> = emptyList(),
    ) : Divergence {
        override val metric = CompareMetric.PRECIPITATION
        override val opposingModelIds: List<String>
            get() = predictions.filter { DivergenceDetector.isDry(it.value) }.map { it.modelId }
    }

    data class Temperature(
        override val time: Long,
        override val highestModelId: String,
        override val highestValue: Double,
        val lowestModelId: String,
        val lowestValue: Double,
        override val period: LongRange,
        override val predictions: List<Prediction> = emptyList(),
    ) : Divergence {
        override val metric = CompareMetric.TEMPERATURE
        override val opposingModelIds: List<String>
            get() = listOf(lowestModelId)
        val spread: Double
            get() = highestValue - lowestValue
    }

    /**
     * A model sees a gale that enough others don’t see at all
     */
    data class Gust(
        override val time: Long,
        override val highestModelId: String,
        /**
         * In m/s
         */
        override val highestValue: Double,
        val calmModels: Int,
        val totalModels: Int,
        override val period: LongRange,
        /**
         * Gusts of [highestModelId] at [time], and the strongest ones of other models around that time: see
         * [DivergenceDetector.GUST_TOLERANCE_HOURS]
         */
        override val predictions: List<Prediction> = emptyList(),
    ) : Divergence {
        override val metric = CompareMetric.WIND
        override val opposingModelIds: List<String>
            get() = predictions.filter { DivergenceDetector.isCalm(it.value) }.map { it.modelId }
    }
}

object DivergenceDetector {
    const val HOURS = 36
    const val RAIN_WINDOW_HOURS = 3

    /**
     * Below this amount within [RAIN_WINDOW_HOURS] hours, in mm, the model sees no rain
     */
    const val DRY_THRESHOLD = 0.2

    /**
     * A squall line doesn’t reach a place at the same hour for all models: a model only disagrees about a gale if it
     * sees nothing up to that number of hours before and after
     */
    const val GUST_TOLERANCE_HOURS = 2

    /**
     * In m/s, which is 25 km/h. With gusts that are not stronger, the model sees no wind worth mentioning.
     */
    const val CALM_GUSTS = 25 / 3.6

    /**
     * Nobody cares about the temperature during the night
     */
    private val WAKING_HOURS = 7..22
    private const val EPSILON = 1e-6

    fun isDry(amount: Double): Boolean = amount < DRY_THRESHOLD - EPSILON

    fun isCalm(gusts: Double): Boolean = gusts <= CALM_GUSTS + EPSILON

    /**
     * Models may disagree many times in 36 hours, with one [Divergence] each time: the hour when it’s the strongest.
     * Rain comes first, as it’s what changes plans, then gusts, and the strongest ones first for each of them.
     *
     * @param comparison only the next [HOURS] hours are used
     */
    fun detect(
        comparison: ModelComparison,
        timeZone: TimeZone,
        sensitivity: DivergenceSensitivity,
    ): List<Divergence> {
        return findRainSplits(comparison, sensitivity) +
            findGustSplits(comparison, sensitivity) +
            findTemperatureSplits(comparison, timeZone, sensitivity)
    }

    /**
     * Hours that are close to each other are about the same event
     *
     * @param this from the first one to the last one
     */
    private fun <T : Divergence> List<T>.groupByEvent(
        strength: (T) -> Double,
        withPeriod: (T, LongRange) -> T,
    ): List<T> {
        val events = mutableListOf<MutableList<T>>()
        forEach {
            val current = events.lastOrNull()
            if (current != null && it.period.first - current.last().period.last <= DivergenceAlertLog.EVENT_WINDOW) {
                current.add(it)
            } else {
                events.add(mutableListOf(it))
            }
        }
        return events
            .map { withPeriod(it.maxBy(strength), it.first().period.first..it.last().period.last) }
            .sortedByDescending(strength)
    }

    private fun findRainSplits(comparison: ModelComparison, sensitivity: DivergenceSensitivity): List<Divergence.Rain> {
        val lastStart = minOf(HOURS, comparison.grid.size) - RAIN_WINDOW_HOURS
        return (0..lastStart).mapNotNull { start ->
            val window = start until start + RAIN_WINDOW_HOURS
            val totals = comparison.samples.mapNotNull { (modelId, hours) ->
                val amounts = window.mapNotNull { hours[it]?.precipitation }
                // We can’t tell that a model is dry if an hour is missing
                if (amounts.size < RAIN_WINDOW_HOURS) null else Divergence.Prediction(modelId, amounts.sum())
            }
            if (totals.size < 2) return@mapNotNull null
            val (wettestId, wettest) = totals.maxBy { it.value }
            val dryModels = totals.count { isDry(it.value) }
            if (
                wettest < sensitivity.rainAmount - EPSILON ||
                dryModels < totals.size * sensitivity.quietShare - EPSILON
            ) {
                return@mapNotNull null
            }
            Divergence.Rain(
                time = comparison.grid.timeAt(
                    window.maxBy { comparison.samples.getValue(wettestId)[it]?.precipitation ?: 0.0 }
                ),
                windowStart = comparison.grid.timeAt(start),
                highestModelId = wettestId,
                highestValue = wettest,
                dryModels = dryModels,
                totalModels = totals.size,
                period = comparison.grid.timeAt(window.first)..comparison.grid.timeAt(window.last),
                predictions = totals.sortedByDescending { it.value }
            )
        }.groupByEvent({ it.highestValue }) { rain, period -> rain.copy(period = period) }
    }

    /**
     * A model sees a gale, while enough others see nothing at all around that time. Models that only disagree about how
     * strong the wind will be, or about the hour, are not worth an alert. Unlike temperatures, it matters day and night.
     */
    private fun findGustSplits(comparison: ModelComparison, sensitivity: DivergenceSensitivity): List<Divergence.Gust> {
        return (0 until minOf(HOURS, comparison.grid.size)).mapNotNull { index ->
            val lastIndex = minOf(comparison.grid.size - 1, index + GUST_TOLERANCE_HOURS)
            val window = maxOf(0, index - GUST_TOLERANCE_HOURS)..lastIndex
            val peaks = comparison.samples.mapNotNull { (modelId, hours) ->
                val gusts = window.mapNotNull { hours[it]?.windGusts }
                // We can’t tell that a model is calm if an hour is missing, and some sources have no gusts at all
                if (gusts.size < window.count()) null else Divergence.Prediction(modelId, gusts.max())
            }
            if (peaks.size < 2) return@mapNotNull null
            val (strongestId, strongest) = peaks
                .mapNotNull { peak ->
                    comparison.samples.getValue(peak.modelId)[index]?.windGusts?.let { peak.copy(value = it) }
                }
                .maxBy { it.value }
            val calmModels = peaks.count { isCalm(it.value) }
            if (
                strongest < sensitivity.gustSpeed - EPSILON ||
                calmModels < peaks.size * sensitivity.quietShare - EPSILON
            ) {
                return@mapNotNull null
            }
            val time = comparison.grid.timeAt(index)
            Divergence.Gust(
                time = time,
                highestModelId = strongestId,
                highestValue = strongest,
                calmModels = calmModels,
                totalModels = peaks.size,
                period = time..time,
                predictions = peaks
                    .map { if (it.modelId == strongestId) it.copy(value = strongest) else it }
                    .sortedByDescending { it.value }
            )
        }.groupByEvent({ it.highestValue }) { gust, period -> gust.copy(period = period) }
    }

    private fun findTemperatureSplits(
        comparison: ModelComparison,
        timeZone: TimeZone,
        sensitivity: DivergenceSensitivity,
    ): List<Divergence.Temperature> {
        val calendar = Calendar.getInstance(timeZone)
        return (0 until minOf(HOURS, comparison.grid.size)).mapNotNull { index ->
            val time = comparison.grid.timeAt(index)
            calendar.timeInMillis = time
            val minuteOfDay = calendar[Calendar.HOUR_OF_DAY] * 60 + calendar[Calendar.MINUTE]
            if (minuteOfDay !in WAKING_HOURS.first * 60..WAKING_HOURS.last * 60) return@mapNotNull null

            val temperatures = comparison.samples.mapNotNull { (modelId, hours) ->
                hours[index]?.temperature?.let { Divergence.Prediction(modelId, it) }
            }
            if (temperatures.size < 2) return@mapNotNull null
            val (highestId, highest) = temperatures.maxBy { it.value }
            val (lowestId, lowest) = temperatures.minBy { it.value }
            Divergence.Temperature(
                time = time,
                highestModelId = highestId,
                highestValue = highest,
                lowestModelId = lowestId,
                lowestValue = lowest,
                period = time..time,
                predictions = temperatures.sortedByDescending { it.value }
            ).takeIf { it.spread >= sensitivity.temperatureSpread - EPSILON }
        }.groupByEvent({ it.spread }) { temperature, period -> temperature.copy(period = period) }
    }
}

/**
 * Alerts that were already sent, to avoid repeating them each time weather is updated
 */
@Serializable
data class DivergenceAlertLog(
    val alerts: List<Alert> = emptyList(),
) {
    @Serializable
    data class Alert(
        @SerialName("y") val latitude: Double,
        @SerialName("x") val longitude: Double,
        @SerialName("m") val metric: CompareMetric,
        @SerialName("t") val eventTime: Long,
        @SerialName("b") val eventStart: Long,
        @SerialName("e") val eventEnd: Long,
        @SerialName("s") val sentAt: Long,
    )

    /**
     * The one to tell the user about now, if any. There is at most one at a time, never during the night, and never
     * shortly after another one: a stormy day must not end up as a pile of notifications. What is held back is not
     * lost, as it’s found again the next time weather is updated.
     *
     * @param divergences the most important ones first
     * @param timeZone the one of the device: what matters is whether the user is sleeping
     */
    fun getNextAlert(
        latitude: Double,
        longitude: Double,
        divergences: List<Divergence>,
        now: Long,
        timeZone: TimeZone,
    ): Divergence? {
        if (isQuietTime(now, timeZone) || isThrottled(now)) return null
        return divergences.firstOrNull { !isAlreadySent(latitude, longitude, it, now) }
    }

    /**
     * Whether an alert was sent so recently that another one would be too much, whatever it is about
     */
    fun isThrottled(now: Long): Boolean = alerts.any { now - it.sentAt in 0 until MIN_INTERVAL }

    /**
     * It’s the same event if it’s around the same hour, whatever models disagree about, or if they were already known to
     * disagree about the same thing at that time. Hours change a bit each time models are updated.
     *
     * Coordinates are used instead of the ID of the location, which is always the same for the current position.
     */
    fun isAlreadySent(latitude: Double, longitude: Double, divergence: Divergence, now: Long): Boolean = alerts.any {
        it.isRecent(now) &&
            it.isNear(latitude, longitude) &&
            (abs(it.eventTime - divergence.time) <= EVENT_WINDOW || it.isOverlapping(divergence))
    }

    fun plus(latitude: Double, longitude: Double, divergence: Divergence, now: Long) = DivergenceAlertLog(
        alerts.filter { it.isRecent(now) } + Alert(
            latitude = latitude,
            longitude = longitude,
            metric = divergence.metric,
            eventTime = divergence.time,
            eventStart = divergence.period.first,
            eventEnd = divergence.period.last,
            sentAt = now
        )
    )

    private fun Alert.isOverlapping(divergence: Divergence) = metric == divergence.metric &&
        eventStart <= divergence.period.last &&
        divergence.period.first <= eventEnd

    /**
     * The approximation is good enough for a few kilometers
     */
    private fun Alert.isNear(otherLatitude: Double, otherLongitude: Double): Boolean {
        val north = otherLatitude - latitude
        val east = ((otherLongitude - longitude + 540) % 360 - 180) * cos(Math.toRadians(latitude))
        return hypot(north, east) * KILOMETERS_PER_DEGREE <= MAX_DISTANCE_IN_KM
    }

    // The device clock may have been changed
    private fun Alert.isRecent(now: Long) = now - sentAt in 0 until SILENCE_DURATION

    companion object {
        const val SILENCE_DURATION = 12 * HOUR_IN_MILLIS
        const val EVENT_WINDOW = 6 * HOUR_IN_MILLIS

        /**
         * Between two alerts, even about unrelated events
         */
        const val MIN_INTERVAL = 3 * HOUR_IN_MILLIS

        /**
         * No alert from 22:00 to 6:59, local time. Models will still disagree in the morning.
         */
        const val QUIET_START_HOUR = 22
        const val QUIET_END_HOUR = 7

        fun isQuietTime(time: Long, timeZone: TimeZone): Boolean {
            val hour = Calendar.getInstance(timeZone).apply { timeInMillis = time }[Calendar.HOUR_OF_DAY]
            return hour >= QUIET_START_HOUR || hour < QUIET_END_HOUR
        }

        /**
         * The user is still in the same city
         */
        private const val MAX_DISTANCE_IN_KM = 20
        private const val KILOMETERS_PER_DEGREE = 111.2
    }
}
