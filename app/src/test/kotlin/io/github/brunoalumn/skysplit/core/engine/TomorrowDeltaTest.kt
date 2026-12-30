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
    private val march = 1_774_695_600_000L // 2026-03-28 11:00 UTC

    private fun hours(startMillis: Long, count: Int, temps: (Int) -> List<Double?>): List<HourlyConsensus> =
        (0 until count).map { hour ->
            val time = startMillis + hour * 3_600_000L
            HourlyConsensus(
                epochMillis = time,
                temperatureC = ConsensusEngine.envelope(temps(hour).filterNotNull().filter { it.isFinite() }),
                modelValues = temps(hour).mapIndexedNotNull { i, t ->
                    t?.let { models[i] to ForecastPoint(epochMillis = time, temperatureC = it) }
                }.toMap(),
            )
        }

    @Test
    fun `is the difference between the temperatures on screen`() {
        // The median goes from 20 to 23, though most models change by a single degree.
        val hourly = hours(march, 48) { h -> if (h == 24) listOf(23.0, 21.0, 26.0) else listOf(18.0, 20.0, 25.0) }
        assertEquals(TomorrowDelta(3.0), TomorrowDelta.from(hourly, "UTC"))
        assertNull(TomorrowDelta.from(hourly.take(24), "UTC"))
        assertNull(TomorrowDelta.from(emptyList(), "UTC"))
    }

    @Test
    fun `needs the same models at both hours`() {
        for (missing in listOf(null, Double.NaN)) {
            val hourly = hours(march, 48) { h -> listOf(12.0, if (h < 24) 22.0 else missing) }
            assertNull(TomorrowDelta.from(hourly, "UTC"))
        }
    }

    @Test
    fun `follows the wall clock when the clock changes`() {
        // Hours to the same local hour of tomorrow. Lord Howe moves by 30 minutes: 24.5 hours rounds up to 25.
        val cases = listOf(
            Triple("Europe/Madrid", march, 23),
            Triple("Europe/Madrid", 1_792_839_600_000L, 25), // 2026-10-24 11:00 UTC
            Triple("Asia/Kolkata", march, 24),
            Triple("Australia/Lord_Howe", 1_775_260_800_000L, 25), // 2026-04-04 00:00 UTC
        )
        for ((zone, start, target) in cases) {
            val hourly = hours(start, 48) { h -> listOf(if (h == target) 15.0 else if (h == 0) 12.0 else 30.0) }
            assertEquals(3.0, TomorrowDelta.from(hourly, zone)?.deltaC, zone)
        }
    }

    @Test
    fun `rounds in the unit shown`() {
        assertEquals("4° warmer this time tomorrow", TomorrowDelta(3.6).text(TempUnit.CELSIUS))
        assertEquals("2° cooler this time tomorrow", TomorrowDelta(-2.2).text(TempUnit.CELSIUS))
        assertEquals("Same temperature this time tomorrow", TomorrowDelta(-0.4).text(TempUnit.CELSIUS))
        assertEquals("1° cooler this time tomorrow", TomorrowDelta(-0.4).text(TempUnit.FAHRENHEIT))
    }
}
