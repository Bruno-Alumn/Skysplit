package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * How much warmer or cooler the same local hour of tomorrow is than the current hour.
 *
 * Comparing daily highs would mislead in the evening, when today's high is already behind the grid. The same
 * wall-clock hour stays comparable all day.
 *
 * @property deltaC change of the consensus, in °C.
 */
data class TomorrowDelta(val deltaC: Double) {

    /** "4° warmer this time tomorrow" */
    fun text(unit: TempUnit): String {
        val degrees = abs(unit.convertDelta(deltaC)).roundToInt()
        if (degrees < 1) return "Same temperature this time tomorrow"
        return "$degrees° ${if (deltaC > 0) "warmer" else "cooler"} this time tomorrow"
    }

    companion object {
        /**
         * The difference between the consensus at both hours, accuracy weights included, rounded once: 20.4 to 20.6
         * is the same temperature, though shown as 20 and 21. Null unless the same models cover both hours: one that
         * comes or goes would look like a change of weather.
         */
        fun from(hourly: List<HourlyConsensus>, timeZoneId: String): TomorrowDelta? {
            val now = hourly.firstOrNull() ?: return null
            // 23 or 25 hours away on the days the clock changes.
            val target = Calendar.getInstance(ForecastAligner.resolveTimeZone(timeZoneId)).apply {
                timeInMillis = now.epochMillis
                add(Calendar.DAY_OF_MONTH, 1)
            }.timeInMillis
            val index = ((target - now.epochMillis) / ForecastAligner.HOUR_MILLIS.toDouble()).roundToInt()
            val then = hourly.getOrNull(index) ?: return null
            if (now.modelsWithTemperature() != then.modelsWithTemperature()) return null
            val from = now.temperatureC?.median?.takeIf { it.isFinite() } ?: return null
            val to = then.temperatureC?.median?.takeIf { it.isFinite() } ?: return null
            return TomorrowDelta(to - from)
        }

        private fun HourlyConsensus.modelsWithTemperature(): Set<WeatherModel> =
            modelValues.filterValues { it.temperatureC?.isFinite() == true }.keys
    }
}
