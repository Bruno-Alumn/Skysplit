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

    @Test
    fun `align rejects NaN, Infinity, and negative precipitation while clamping probability and step hours`() {
        val points = listOf(
            ForecastPoint(
                epochMillis = noonUtc,
                temperatureC = Double.NaN,
                windSpeedMs = Double.POSITIVE_INFINITY,
                windDirectionDeg = Double.NaN,
                precipitationMm = -0.5,
                precipitationProbabilityPct = 135.0,
                cloudCoverPct = Double.NEGATIVE_INFINITY,
                precipitationStepHours = 999,
            ),
            ForecastPoint(
                epochMillis = noonUtc + hourMs,
                temperatureC = 14.0,
                windSpeedMs = 5.0,
                windDirectionDeg = 180.0,
                precipitationMm = Double.NaN,
                precipitationProbabilityPct = Double.NaN,
                cloudCoverPct = 40.0,
            ),
            ForecastPoint(
                epochMillis = noonUtc + 2 * hourMs,
                temperatureC = 16.0,
                windSpeedMs = 6.0,
                windDirectionDeg = 200.0,
                precipitationMm = 1.2,
                precipitationProbabilityPct = -10.0,
                cloudCoverPct = 50.0,
            ),
        )
        val grid = ForecastAligner.buildHourlyGrid(noonUtc, 3)
        val aligned = ForecastAligner.align(points, grid)

        // Hour 0: only clamped probability (100%) survives; NaN/Inf/negative precip are dropped
        assertNull(aligned[0]?.temperatureC)
        assertNull(aligned[0]?.windSpeedMs)
        assertNull(aligned[0]?.windDirectionDeg)
        assertNull(aligned[0]?.precipitationMm)
        assertEquals(100.0, aligned[0]?.precipitationProbabilityPct!!, 1e-6)

        // Hour 1 & 2: finite values intact; corrupt negative probability rejected as null
        assertEquals(14.0, aligned[1]?.temperatureC!!, 1e-6)
        assertNull(aligned[1]?.precipitationMm)
        assertEquals(1.2, aligned[2]?.precipitationMm!!, 1e-6)
        assertNull(aligned[2]?.precipitationProbabilityPct)
    }

    @Test
    fun `positiveMod stays strictly within half-open interval even for tiny negatives and non-finite inputs`() {
        assertEquals(0.0, ForecastAligner.positiveMod(-1e-17, 360.0), 0.0)
        assertEquals(0.0, ForecastAligner.positiveMod(-0.0, 360.0), 0.0)
        assertEquals(0.0, ForecastAligner.positiveMod(Double.NaN, 360.0), 0.0)
        assertEquals(0.0, ForecastAligner.positiveMod(Double.POSITIVE_INFINITY, 360.0), 0.0)
        assertEquals(0.0, ForecastAligner.positiveMod(45.0, 0.0), 0.0)
        assertEquals(0.0, ForecastAligner.positiveMod(45.0, -360.0), 0.0)
        assertEquals(350.0, ForecastAligner.positiveMod(-10.0, 360.0), 1e-9)
        assertTrue(ForecastAligner.positiveMod(-1e-17, 360.0) < 360.0)
    }

    @Test
    fun `localBlocks and buildLocalDaysGrid handle DST fall-back 25h day, half-hour, 45-min, and Southern Hemisphere TZs`() {
        // 2026-11-01 00:00 EDT (UTC-4) in America/New_York: fall-back 02:00->01:00 EST (25-hour day)
        val fallBackStartUtc = 1_793_505_600_000L // 2026-11-01T04:00:00Z
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val nyGrid = ForecastAligner.buildLocalDaysGrid(fallBackStartUtc, daysAfterToday = 1, timeZone = nyTz)
        val nyDays = ForecastAligner.localBlocks(nyGrid, stepHours = 24, timeZone = nyTz)
        assertEquals(2, nyDays.size)
        assertEquals(25, nyDays[0].count())
        assertEquals(24, nyDays[1].count())
        val ny3h = ForecastAligner.localBlocks(nyGrid, stepHours = 3, timeZone = nyTz)
        // First 3h bucket 00:00..02:59 contains the repeated 01:00 hour (4 hours total)
        assertEquals(4, ny3h[0].count())

        // Southern Hemisphere DST spring-forward: Australia/Sydney 2026-10-04 (23-hour day)
        val sydneyTz = TimeZone.getTimeZone("Australia/Sydney")
        val sydneySpringStart = 1_791_036_000_000L // 2026-10-03T14:00:00Z = 2026-10-04 00:00 AEST
        val sydneyGrid = ForecastAligner.buildLocalDaysGrid(sydneySpringStart, daysAfterToday = 1, timeZone = sydneyTz)
        val sydneyDays = ForecastAligner.localBlocks(sydneyGrid, stepHours = 24, timeZone = sydneyTz)
        assertEquals(2, sydneyDays.size)
        assertEquals(23, sydneyDays[0].count())
        assertEquals(24, sydneyDays[1].count())

        // Half-hour timezone: Asia/Kolkata (+05:30) and 45-min timezone: Pacific/Chatham (+12:45)
        val kolkataTz = TimeZone.getTimeZone("Asia/Kolkata")
        val kolkataGrid = ForecastAligner.buildLocalDaysGrid(noonUtc, daysAfterToday = 6, timeZone = kolkataTz)
        val kolkataDays = ForecastAligner.localBlocks(kolkataGrid, stepHours = 24, timeZone = kolkataTz)
        assertEquals(7, kolkataDays.size)

        val chathamTz = TimeZone.getTimeZone("Pacific/Chatham")
        val chathamGrid = ForecastAligner.buildLocalDaysGrid(noonUtc, daysAfterToday = 6, timeZone = chathamTz)
        val chathamDays = ForecastAligner.localBlocks(chathamGrid, stepHours = 24, timeZone = chathamTz)
        assertEquals(7, chathamDays.size)

        // resolveTimeZone accepts UTC+05:30 / UTC-03:30 offsets and falls back to UTC on garbage
        assertEquals(5 * 3_600_000 + 30 * 60_000, ForecastAligner.resolveTimeZone("UTC+05:30").rawOffset)
        assertEquals(-(3 * 3_600_000 + 30 * 60_000), ForecastAligner.resolveTimeZone("UTC-03:30").rawOffset)
        assertEquals("UTC", ForecastAligner.resolveTimeZone("Mars/Olympus_Mons").id)
    }

    @Test
    fun `align preserves active multi-hour precipitation step across intermediate non-precip points`() {
        val points = listOf(
            ForecastPoint(epochMillis = noonUtc, temperatureC = 10.0, precipitationMm = 3.0, precipitationStepHours = 3),
            // Intermediate point carries temperature only (no precipitation)
            ForecastPoint(epochMillis = noonUtc + hourMs, temperatureC = 11.0, precipitationMm = null),
            ForecastPoint(epochMillis = noonUtc + 3 * hourMs, temperatureC = 13.0, precipitationMm = 0.0, precipitationStepHours = 1),
        )
        val grid = ForecastAligner.buildHourlyGrid(noonUtc, 4)
        val aligned = ForecastAligner.align(points, grid)

        assertEquals(1.0, aligned[0]?.precipitationMm!!, 1e-6)
        assertEquals(1.0, aligned[1]?.precipitationMm!!, 1e-6)
        assertEquals(1.0, aligned[2]?.precipitationMm!!, 1e-6)
        assertEquals(0.0, aligned[3]?.precipitationMm!!, 1e-6)
    }

    @Test
    fun `DST spring-forward and fall-back transitions across Europe, Canary, Americas, Sydney, Auckland, and midnight-DST Santiago`() {
        fun localMidnight(tz: TimeZone, year: Int, month: Int, day: Int): Long =
            java.util.Calendar.getInstance(tz).apply {
                clear()
                set(year, month - 1, day, 0, 0, 0)
            }.timeInMillis

        // Europe/Madrid: spring-forward 2026-03-29 (23h), fall-back 2026-10-25 (25h)
        val madrid = TimeZone.getTimeZone("Europe/Madrid")
        val madridSpring = ForecastAligner.localBlocks(
            ForecastAligner.buildLocalDaysGrid(localMidnight(madrid, 2026, 3, 29), daysAfterToday = 1, timeZone = madrid),
            stepHours = 24,
            timeZone = madrid,
        )
        assertEquals(listOf(23, 24), madridSpring.map { it.count() })
        val madridFall = ForecastAligner.localBlocks(
            ForecastAligner.buildLocalDaysGrid(localMidnight(madrid, 2026, 10, 25), daysAfterToday = 1, timeZone = madrid),
            stepHours = 24,
            timeZone = madrid,
        )
        assertEquals(listOf(25, 24), madridFall.map { it.count() })

        // Atlantic/Canary: spring-forward 2026-03-29 (23h), fall-back 2026-10-25 (25h)
        val canary = TimeZone.getTimeZone("Atlantic/Canary")
        val canarySpring = ForecastAligner.localBlocks(
            ForecastAligner.buildLocalDaysGrid(localMidnight(canary, 2026, 3, 29), daysAfterToday = 1, timeZone = canary),
            stepHours = 24,
            timeZone = canary,
        )
        assertEquals(listOf(23, 24), canarySpring.map { it.count() })
        val canaryFall = ForecastAligner.localBlocks(
            ForecastAligner.buildLocalDaysGrid(localMidnight(canary, 2026, 10, 25), daysAfterToday = 1, timeZone = canary),
            stepHours = 24,
            timeZone = canary,
        )
        assertEquals(listOf(25, 24), canaryFall.map { it.count() })

        // Australia/Sydney fall-back 2026-04-05 (25h) & Pacific/Auckland spring 2026-09-27 (23h) / fall 2026-04-05 (25h)
        val sydney = TimeZone.getTimeZone("Australia/Sydney")
        val sydneyFall = ForecastAligner.localBlocks(
            ForecastAligner.buildLocalDaysGrid(localMidnight(sydney, 2026, 4, 5), daysAfterToday = 1, timeZone = sydney),
            stepHours = 24,
            timeZone = sydney,
        )
        assertEquals(listOf(25, 24), sydneyFall.map { it.count() })

        val auckland = TimeZone.getTimeZone("Pacific/Auckland")
        val aucklandSpring = ForecastAligner.localBlocks(
            ForecastAligner.buildLocalDaysGrid(localMidnight(auckland, 2026, 9, 27), daysAfterToday = 1, timeZone = auckland),
            stepHours = 24,
            timeZone = auckland,
        )
        assertEquals(listOf(23, 24), aucklandSpring.map { it.count() })
        val aucklandFall = ForecastAligner.localBlocks(
            ForecastAligner.buildLocalDaysGrid(localMidnight(auckland, 2026, 4, 5), daysAfterToday = 1, timeZone = auckland),
            stepHours = 24,
            timeZone = auckland,
        )
        assertEquals(listOf(25, 24), aucklandFall.map { it.count() })

        // Midnight-DST spring-forward (America/Santiago 2026-09-06 00:00->01:00): endMillis must NOT carry 01:00 into day+2
        val santiago = TimeZone.getTimeZone("America/Santiago")
        val santiagoDayStart = localMidnight(santiago, 2026, 9, 6)
        val santiagoGrid = ForecastAligner.buildLocalDaysGrid(santiagoDayStart, daysAfterToday = 2, timeZone = santiago)
        val santiagoBlocks = ForecastAligner.localBlocks(santiagoGrid, stepHours = 24, timeZone = santiago)
        assertEquals(listOf(23, 24, 24), santiagoBlocks.map { it.count() })
    }

    @Test
    fun `align merges duplicate timestamps cleanly and aligns Open-Meteo, MET Norway, and AEMET identically across DST transitions`() {
        // Duplicate timestamp where first carries temp and second carries precip (or overrides temp)
        val duplicatePoints = listOf(
            ForecastPoint(epochMillis = noonUtc, temperatureC = 10.0, precipitationMm = null),
            ForecastPoint(epochMillis = noonUtc, temperatureC = null, precipitationMm = 1.5),
            ForecastPoint(epochMillis = noonUtc + 2 * hourMs, temperatureC = 14.0, precipitationMm = 0.0),
        )
        val grid = ForecastAligner.buildHourlyGrid(noonUtc, 3)
        val aligned = ForecastAligner.align(duplicatePoints, grid)
        assertEquals(10.0, aligned[0]?.temperatureC!!, 1e-6)
        assertEquals(1.5, aligned[0]?.precipitationMm!!, 1e-6)
        assertEquals(12.0, aligned[1]?.temperatureC!!, 1e-6) // interpolated cleanly across merged point!
        assertEquals(14.0, aligned[2]?.temperatureC!!, 1e-6)

        // Cross-provider DST fall-back alignment in Europe/Madrid (2026-10-25: 02:00 CEST -> 02:00 CET)
        val madridTz = TimeZone.getTimeZone("Europe/Madrid")
        val t00CestSec = 1_792_879_200L // 2026-10-24T22:00:00Z = 2026-10-25 00:00 CEST
        val omJson = """
            {
              "hourly": {
                "time": [$t00CestSec, ${t00CestSec + 3600}, ${t00CestSec + 7200}, ${t00CestSec + 10800}, ${t00CestSec + 14400}],
                "temperature_2m": [15.0, 14.0, 13.0, 12.0, 11.0]
              }
            }
        """.trimIndent()
        val metJson = """
            {
              "properties": {
                "timeseries": [
                  {"time":"2026-10-24T22:00:00Z","data":{"instant":{"details":{"air_temperature":15.0}}}},
                  {"time":"2026-10-24T23:00:00Z","data":{"instant":{"details":{"air_temperature":14.0}}}},
                  {"time":"2026-10-25T00:00:00Z","data":{"instant":{"details":{"air_temperature":13.0}}}},
                  {"time":"2026-10-25T01:00:00Z","data":{"instant":{"details":{"air_temperature":12.0}}}},
                  {"time":"2026-10-25T02:00:00Z","data":{"instant":{"details":{"air_temperature":11.0}}}}
                ]
              }
            }
        """.trimIndent()
        val aemetJson = """
            [{
              "prediccion": {
                "dia": [{
                  "fecha": "2026-10-25T00:00:00",
                  "temperatura": [
                    {"value":"15","periodo":"00"},
                    {"value":"14","periodo":"01"},
                    {"value":"13","periodo":"02"},
                    {"value":"12","periodo":"02"},
                    {"value":"11","periodo":"03"}
                  ]
                }]
              }
            }]
        """.trimIndent()
        val om = io.github.brunoalumn.skysplit.data.network.ForecastParsers.parseOpenMeteoForecast(omJson, WeatherModel.GFS, 1L)
        val met = io.github.brunoalumn.skysplit.data.network.ForecastParsers.parseMetNorwayForecast(metJson, 1L)
        val aemet = io.github.brunoalumn.skysplit.data.network.AemetParsers.parseHourlyForecast(aemetJson, madridTz, 1L)
        val dstGrid = ForecastAligner.buildHourlyGrid(t00CestSec * 1000L, 5)
        assertEquals(
            ForecastAligner.align(om, dstGrid).map { it?.temperatureC },
            ForecastAligner.align(met, dstGrid).map { it?.temperatureC },
        )
        assertEquals(
            ForecastAligner.align(om, dstGrid).map { it?.temperatureC },
            ForecastAligner.align(aemet, dstGrid).map { it?.temperatureC },
        )
    }
}
