package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.TempUnit
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * How much warmer or cooler the same local hour of tomorrow is than the current hour.
 *
 * Comparing daily highs would mislead in the evening, when today's high is already behind the grid. The same
 * wall-clock hour stays comparable all day, and pairing each model with itself keeps a warm-biased model from
 * skewing the result.
 *
 * @property deltaC median of the change seen by each model, in °C.
 */
data class TomorrowDelta(val deltaC: Double, val modelCount: Int) {

    /** "4° warmer this time tomorrow" */
    fun text(unit: TempUnit): String {
        val degrees = abs(unit.convertDelta(deltaC)).roundToInt()
        if (degrees < 1) return "Same temperature this time tomorrow"
        return "$degrees° ${if (deltaC > 0) "warmer" else "cooler"} this time tomorrow"
    }

    companion object {
        private const val HALF_HOUR_MILLIS = 30L * 60_000L

        /** Null when no model covers both hours. */
        fun from(hourly: List<HourlyConsensus>, timeZoneId: String): TomorrowDelta? {
            val now = hourly.firstOrNull() ?: return null
            // 23 or 25 hours away on the days the clock changes.
            val target = Calendar.getInstance(TimeZone.getTimeZone(timeZoneId)).apply {
                timeInMillis = now.epochMillis
                add(Calendar.DAY_OF_MONTH, 1)
            }.timeInMillis
            val then = hourly.firstOrNull { abs(it.epochMillis - target) < HALF_HOUR_MILLIS } ?: return null
            val deltas = now.modelValues.mapNotNull { (model, point) ->
                val from = point.temperatureC?.takeIf { it.isFinite() }
                val to = then.modelValues[model]?.temperatureC?.takeIf { it.isFinite() }
                if (from != null && to != null) to - from else null
            }
            val median = ConsensusEngine.median(deltas) ?: return null
            return TomorrowDelta(median, deltas.size)
        }
    }
}
