package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TomorrowDeltaTest {
    private val models = WeatherModel.entries

    private fun hours(startMillis: Long, count: Int, temps: (Int) -> List<Double?>): List<HourlyConsensus> =
        (0 until count).map { hour ->
            val time = startMillis + hour * 3_600_000L
            HourlyConsensus(
                epochMillis = time,
                modelValues = temps(hour).mapIndexedNotNull { i, t ->
                    t?.let { models[i] to ForecastPoint(epochMillis = time, temperatureC = it) }
                }.toMap(),
            )
        }

    @Test
    fun `pairs each model with itself at the same local hour`() {
        // The third model is 10 degrees warmer than the others, and only covers today: it must not count.
        val hourly = hours(1_774_695_600_000L, 48) { h ->
            listOf(if (h == 24) 16.0 else 12.0, if (h == 24) 15.0 else 11.0, if (h < 24) 22.0 else null)
        }
        assertEquals(TomorrowDelta(4.0, 2), TomorrowDelta.from(hourly, "UTC"))
        assertNull(TomorrowDelta.from(hourly.take(24), "UTC"))
        assertNull(TomorrowDelta.from(emptyList(), "UTC"))
    }

    @Test
    fun `follows the wall clock when the clock changes`() {
        // Madrid springs forward on 2026-03-29: the same hour of tomorrow is 23 hours away.
        val hourly = hours(1_774_695_600_000L, 48) { h -> listOf(if (h == 23) 15.0 else if (h == 24) 30.0 else 12.0) }
        assertEquals(3.0, TomorrowDelta.from(hourly, "Europe/Madrid")?.deltaC)
    }

    @Test
    fun `rounds in the unit shown`() {
        assertEquals("4° warmer this time tomorrow", TomorrowDelta(3.6, 3).text(TempUnit.CELSIUS))
        assertEquals("2° cooler this time tomorrow", TomorrowDelta(-2.2, 3).text(TempUnit.CELSIUS))
        assertEquals("Same temperature this time tomorrow", TomorrowDelta(-0.4, 3).text(TempUnit.CELSIUS))
        assertEquals("1° cooler this time tomorrow", TomorrowDelta(-0.4, 3).text(TempUnit.FAHRENHEIT))
    }
}
