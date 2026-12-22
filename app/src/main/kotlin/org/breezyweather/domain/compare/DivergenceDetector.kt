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
     * Share of models that must see no rain at all
     */
    val dryShare: Double,
    /**
     * In °C, between the coldest and the hottest model
     */
    val temperatureSpread: Double,
) {
    STANDARD("standard", rainAmount = 3.0, dryShare = 0.4, temperatureSpread = 5.0),

    /**
     * Only the most striking ones
     */
    STRICT("strict", rainAmount = 6.0, dryShare = 0.5, temperatureSpread = 7.0),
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
    ) : Divergence {
        override val metric = CompareMetric.PRECIPITATION
    }

    data class Temperature(
        override val time: Long,
        override val highestModelId: String,
        override val highestValue: Double,
        val lowestModelId: String,
        val lowestValue: Double,
        override val period: LongRange,
    ) : Divergence {
        override val metric = CompareMetric.TEMPERATURE
        val spread: Double
            get() = highestValue - lowestValue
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
     * Nobody cares about the temperature during the night
     */
    private val WAKING_HOURS = 7..22
    private const val EPSILON = 1e-6

    /**
     * Models may disagree many times in 36 hours, with one [Divergence] each time: the hour when it’s the strongest.
     * Rain comes first, as it’s what changes plans, and then the strongest ones.
     *
     * @param comparison only the next [HOURS] hours are used
     */
    fun detect(
        comparison: ModelComparison,
        timeZone: TimeZone,
        sensitivity: DivergenceSensitivity,
    ): List<Divergence> {
        return findRainSplits(comparison, sensitivity) + findTemperatureSplits(comparison, timeZone, sensitivity)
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
                val amounts = window.map { hours[it]?.precipitation }
                // We can’t tell that a model is dry if an hour is missing
                if (amounts.any { it == null }) null else modelId to amounts.filterNotNull().sum()
            }
            if (totals.size < 2) return@mapNotNull null
            val (wettestId, wettest) = totals.maxBy { it.second }
            val dryModels = totals.count { it.second < DRY_THRESHOLD - EPSILON }
            if (
                wettest < sensitivity.rainAmount - EPSILON ||
                dryModels < totals.size * sensitivity.dryShare - EPSILON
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
                period = comparison.grid.timeAt(window.first)..comparison.grid.timeAt(window.last)
            )
        }.groupByEvent({ it.highestValue }) { rain, period -> rain.copy(period = period) }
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
                hours[index]?.temperature?.let { modelId to it }
            }
            if (temperatures.size < 2) return@mapNotNull null
            val (highestId, highest) = temperatures.maxBy { it.second }
            val (lowestId, lowest) = temperatures.minBy { it.second }
            Divergence.Temperature(
                time = time,
                highestModelId = highestId,
                highestValue = highest,
                lowestModelId = lowestId,
                lowestValue = lowest,
                period = time..time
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
         * The user is still in the same city
         */
        private const val MAX_DISTANCE_IN_KM = 20
        private const val KILOMETERS_PER_DEGREE = 111.2
    }
}
