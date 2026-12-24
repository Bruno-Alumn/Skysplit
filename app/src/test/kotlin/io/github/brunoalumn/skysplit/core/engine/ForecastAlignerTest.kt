package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.TimeZone

class ForecastAlignerTest {
    // 2026-12-22T12:00:00Z
    private val noonUtc = 1_797_940_800_000L
    private val hourMs = ForecastAligner.HOUR_MILLIS

    @Test
    fun `aligns 3-hourly ECMWF points onto 1-hour grid with linear interpolation and spread rain`() {
        val ecmwf = ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = noonUtc,
            points = listOf(
                ForecastPoint(
                    epochMillis = noonUtc,
                    temperatureC = 10.0,
                    windSpeedMs = 3.0,
                    windDirectionDeg = 350.0,
                    precipitationMm = 0.6,
                    precipitationProbabilityPct = 60.0,
                    cloudCoverPct = 30.0,
                    humidityPct = 70.0,
                    precipitationStepHours = 3,
                ),
                ForecastPoint(
                    epochMillis = noonUtc + 3 * hourMs,
                    temperatureC = 16.0,
                    windSpeedMs = 6.0,
                    windDirectionDeg = 20.0,
                    precipitationMm = 0.0,
                    precipitationProbabilityPct = 10.0,
                    cloudCoverPct = 60.0,
                    humidityPct = 55.0,
                    precipitationStepHours = 3,
                ),
            ),
        )

        val grid = ForecastAligner.buildHourlyGrid(noonUtc, 4)
        val aligned = ForecastAligner.align(ecmwf, grid)

        assertEquals(10.0, aligned[0]?.temperatureC!!, 1e-6)
        assertEquals(12.0, aligned[1]?.temperatureC!!, 1e-6)
        assertEquals(14.0, aligned[2]?.temperatureC!!, 1e-6)
        assertEquals(16.0, aligned[3]?.temperatureC!!, 1e-6)

        // Shortest-arc circular wind interpolation: 350° -> 0° -> 10° -> 20°
        assertEquals(350.0, aligned[0]?.windDirectionDeg!!, 1e-6)
        assertEquals(0.0, aligned[1]?.windDirectionDeg!!, 1e-6)
        assertEquals(10.0, aligned[2]?.windDirectionDeg!!, 1e-6)
        assertEquals(20.0, aligned[3]?.windDirectionDeg!!, 1e-6)

        // Humidity interpolated cleanly
        assertEquals(65.0, aligned[1]?.humidityPct!!, 1e-6)

        // 0.6 mm over 3 hours -> 0.2 mm/h per hour, while preserving 3h step total 0.6 mm
        for (h in 0..2) {
            assertEquals(0.2, aligned[h]?.precipitationMm!!, 1e-6)
            assertEquals(3, aligned[h]?.precipitationStepHours)
            assertEquals(0.6, aligned[h]?.precipitationStepTotalMm!!, 1e-6)
            assertEquals(0.6, aligned[h]?.effectiveRainMm!!, 1e-6)
        }
        assertEquals(0.0, aligned[3]?.precipitationMm!!, 1e-6)
    }

    @Test
    fun `interpolates up to 6h gap and does not fabricate across gaps over 6h`() {
        val points = listOf(
            ForecastPoint(epochMillis = noonUtc, temperatureC = 10.0, precipitationMm = 1.8, precipitationStepHours = 6),
            ForecastPoint(epochMillis = noonUtc + 6 * hourMs, temperatureC = 22.0, precipitationMm = 0.0, precipitationStepHours = 1),
            // 7-hour gap after hour 6 -> must not interpolate hours 7..12
            ForecastPoint(epochMillis = noonUtc + 13 * hourMs, temperatureC = 8.0, precipitationMm = 0.0, precipitationStepHours = 1),
        )
        val grid = ForecastAligner.buildHourlyGrid(noonUtc, 14)
        val aligned = ForecastAligner.align(points, grid)

        // 6-hour gap IS interpolated: +2°C/hour and 0.3 mm/hour
        assertEquals(16.0, aligned[3]?.temperatureC!!, 1e-6)
        assertEquals(0.3, aligned[3]?.precipitationMm!!, 1e-6)
        assertEquals(6, aligned[3]?.precipitationStepHours)
        assertEquals(1.8, aligned[3]?.effectiveRainMm!!, 1e-6)

        // 7-hour gap is NOT interpolated
        for (h in 7..12) {
            assertNull(aligned[h], "Hour $h should not be fabricated across a 7-hour gap")
        }
        assertNotNull(aligned[13])
        assertEquals(8.0, aligned[13]?.temperatureC!!, 1e-6)
    }

    @Test
    fun `handles unsorted raw points identically to sorted points`() {
        val p1 = ForecastPoint(epochMillis = noonUtc, temperatureC = 12.0)
        val p2 = ForecastPoint(epochMillis = noonUtc + 2 * hourMs, temperatureC = 16.0)
        val grid = ForecastAligner.buildHourlyGrid(noonUtc, 3)

        val aligned = ForecastAligner.align(listOf(p2, p1), grid)
        assertEquals(12.0, aligned[0]?.temperatureC!!, 1e-6)
        assertEquals(14.0, aligned[1]?.temperatureC!!, 1e-6)
        assertEquals(16.0, aligned[2]?.temperatureC!!, 1e-6)
    }

    @Test
    fun `localBlocks handles DST spring forward cleanly`() {
        // 2026-03-08 00:00 EST (UTC-5) in America/New_York; clocks jump 02:00 -> 03:00 EDT (23-hour day)
        val dstDayStartUtc = 1_772_946_000_000L // 2026-03-08T05:00:00Z = 00:00 EST
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val grid = ForecastAligner.buildLocalDaysGrid(dstDayStartUtc, daysAfterToday = 1, timeZone = nyTz)
        val blocks = ForecastAligner.localBlocks(grid, stepHours = 24, timeZone = nyTz)

        assertEquals(2, blocks.size)
        assertEquals(23, blocks[0].count()) // Spring-forward day has 23 hours
        assertEquals(24, blocks[1].count()) // Next day has 24 hours
    }

    @Test
    fun `solar calculator distinguishes daytime and nighttime accurately`() {
        // Lisbon (38.72°N, -9.15°W) on 2026-12-22
        assertTrue(SolarCalculator.isDaylight(noonUtc, 38.72, -9.15))
        assertFalse(SolarCalculator.isDaylight(noonUtc + 12 * hourMs, 38.72, -9.15))
    }
}
