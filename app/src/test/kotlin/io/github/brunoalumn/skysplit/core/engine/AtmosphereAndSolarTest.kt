package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.PressureTrendDirection
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.network.ForecastParsers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Calendar
import java.util.TimeZone

class AtmosphereAndSolarTest {

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long {
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month - 1, day, hour, minute, 0)
        }.timeInMillis
    }

    @Test
    fun `solar day computes accurate sunrise, solar noon, sunset, and remaining daylight in mid-latitudes`() {
        val tz = TimeZone.getTimeZone("Europe/Paris")
        // Spring equinox in Paris (48.8566 N, 2.3522 E) at 10:00 UTC (11:00 CET)
        val ref = utcMillis(2026, 3, 21, 10, 0)
        val day = SolarCalculator.computeSolarDay(ref, latitude = 48.8566, longitude = 2.3522, timeZone = tz)

        assertFalse(day.isPolarDay)
        assertFalse(day.isPolarNight)
        assertNotNull(day.sunriseMillis)
        assertNotNull(day.solarNoonMillis)
        assertNotNull(day.sunsetMillis)
        assertTrue(day.sunriseMillis!! < day.solarNoonMillis!!)
        assertTrue(day.solarNoonMillis < day.sunsetMillis!!)
        // Around equinox, daylight is ~12 hours (715..745 minutes)
        assertTrue(day.daylightDurationMinutes in 715..745, "Expected ~12h daylight, got ${day.daylightDurationMinutes}m")
        // Golden & Blue Hour bounds order cleanly around sunrise and sunset
        assertNotNull(day.morningBlueRange)
        assertNotNull(day.morningGoldenRange)
        assertNotNull(day.eveningGoldenRange)
        assertNotNull(day.eveningBlueRange)
        assertTrue(day.morningBlueStartMillis!! < day.sunriseMillis)
        assertTrue(day.sunriseMillis < day.morningGoldenEndMillis!!)
        assertTrue(day.eveningGoldenStartMillis!! < day.sunsetMillis)
        assertTrue(day.sunsetMillis < day.eveningBlueEndMillis!!)
        // At 10:00 UTC (~11:00 local), sun is up with ~6.5..8.5 hours remaining
        assertTrue(day.isDaylight)
        assertTrue(day.remainingDaylightMinutes in 390..510, "Expected ~7h left, got ${day.remainingDaylightMinutes}m")
        assertNull(day.minutesUntilSunrise)

        val curve = SolarCalculator.elevationCurve(day.dayStartMillis, day.dayEndMillis, 48.8566, 2.3522, sampleCount = 49)
        assertEquals(49, curve.size)
        assertTrue(curve.max() > 35.0)
        assertTrue(curve.min() < -30.0)
    }

    @Test
    fun `moon phase calculation accurately tracks new moon, quarters, and full moon offline`() {
        // Known New Moon: 2000-01-06 18:14 UTC
        val newMoon = SolarCalculator.computeMoonPhase(utcMillis(2000, 1, 6, 18, 14))
        assertEquals(io.github.brunoalumn.skysplit.core.model.MoonPhaseKind.NEW_MOON, newMoon.kind)
        assertTrue(newMoon.illuminationPct <= 2, "Expected <=2% lit at New Moon, got ${newMoon.illuminationPct}%")

        // Known Full Moon: 2026-12-24 01:28 UTC
        val fullMoon = SolarCalculator.computeMoonPhase(utcMillis(2026, 12, 24, 1, 28))
        assertEquals(io.github.brunoalumn.skysplit.core.model.MoonPhaseKind.FULL_MOON, fullMoon.kind)
        assertTrue(fullMoon.illuminationPct >= 98, "Expected >=98% lit at Full Moon, got ${fullMoon.illuminationPct}%")

        // Half a synodic cycle (~7.4 days) after New Moon is First Quarter (~50% lit, waxing)
        val firstQuarter = SolarCalculator.computeMoonPhase(utcMillis(2000, 1, 14, 13, 34))
        assertTrue(firstQuarter.isWaxing)
        assertTrue(firstQuarter.illuminationPct in 42..58, "Expected ~50% lit at First Quarter, got ${firstQuarter.illuminationPct}%")
    }

    @Test
    fun `solar day handles polar day and polar night cleanly`() {
        val tz = TimeZone.getTimeZone("Europe/Oslo")
        // Tromso (69.65 N, 18.96 E)
        val summer = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 12, 0), 69.65, 18.96, tz)
        assertTrue(summer.isPolarDay)
        assertFalse(summer.isPolarNight)
        assertNull(summer.sunriseMillis)
        assertNull(summer.sunsetMillis)
        assertEquals(1440, summer.daylightDurationMinutes)

        val winter = SolarCalculator.computeSolarDay(utcMillis(2026, 12, 21, 12, 0), 69.65, 18.96, tz)
        assertTrue(winter.isPolarNight)
        assertFalse(winter.isPolarDay)
        assertNull(winter.sunriseMillis)
        assertNull(winter.sunsetMillis)
        assertEquals(0, winter.daylightDurationMinutes)
        assertEquals(0, winter.remainingDaylightMinutes)
    }

    @Test
    fun `magnus dew point and UV fallback produce physically valid values`() {
        // At 20°C and 50% RH, dew point is ~9.3°C
        val dp = SolarCalculator.dewPointFromHumidity(20.0, 50.0)
        assertNotNull(dp)
        assertEquals(9.3, dp!!, 0.3)

        // At 100% RH, dew point equals temperature
        val saturated = SolarCalculator.dewPointFromHumidity(15.0, 100.0)
        assertEquals(15.0, saturated!!, 0.05)

        // UV is 0 at night, positive under clear noon sun, attenuated by overcast
        assertEquals(0.0, SolarCalculator.estimateUvIndex(-5.0, 0.0), 1e-6)
        val clearHigh = SolarCalculator.estimateUvIndex(60.0, 0.0)
        val overcastHigh = SolarCalculator.estimateUvIndex(60.0, 100.0)
        assertTrue(clearHigh > 8.0)
        assertTrue(overcastHigh < clearHigh * 0.4)
    }

    @Test
    fun `open-meteo and met norway parsers extract feels-like, dew point, MSL pressure, and UV`() {
        val t0 = 1_766_534_400L
        val openMeteoJson = """
            {
              "hourly": {
                "time": [$t0, ${t0 + 3600}],
                "temperature_2m": [12.0, 13.0],
                "apparent_temperature": [9.5, 10.8],
                "dew_point_2m": [7.2, 7.6],
                "precipitation": [0.0, 0.0],
                "wind_speed_10m": [4.0, 4.5],
                "cloud_cover": [30, 40],
                "relative_humidity_2m": [72, 70],
                "pressure_msl": [1018.4, 1019.2],
                "uv_index": [2.4, 3.1]
              }
            }
        """.trimIndent()

        val gfs = ForecastParsers.parseOpenMeteoForecast(openMeteoJson, WeatherModel.GFS, fetchedAtMillis = 1L)
        assertNull(gfs.error)
        val p0 = gfs.points[0]
        assertEquals(9.5, p0.apparentTemperatureC)
        assertEquals(7.2, p0.dewPointC)
        assertEquals(1018.4, p0.pressureHpa)
        assertEquals(2.4, p0.uvIndex)

        val metNoJson = """
            {
              "properties": {
                "timeseries": [
                  {
                    "time": "2026-06-15T12:00:00Z",
                    "data": {
                      "instant": {
                        "details": {
                          "air_temperature": 20.0,
                          "air_pressure_at_sea_level": 1021.5,
                          "cloud_area_fraction": 20.0,
                          "relative_humidity": 50.0,
                          "wind_speed": 3.0
                        }
                      }
                    }
                  }
                ]
              }
            }
        """.trimIndent()

        val met = ForecastParsers.parseMetNorwayForecast(metNoJson, fetchedAtMillis = 2L)
        assertNull(met.error)
        val m0 = met.points[0]
        assertEquals(1021.5, m0.pressureHpa)
        assertNotNull(m0.dewPointC)
        assertEquals(9.3, m0.dewPointC!!, 0.3)
    }

    @Test
    fun `consensus engine aggregates atmosphere medians, 3h pressure trends, and model deltas`() {
        val base = utcMillis(2026, 6, 15, 10, 0)
        val city = City(
            id = "paris",
            name = "Paris",
            latitude = 48.8566,
            longitude = 2.3522,
            timeZoneId = "UTC",
        )

        fun buildForecast(model: WeatherModel, tempOffset: Double, pressures: List<Double>, uv: Double?): ModelForecast {
            val pts = pressures.mapIndexed { idx, p ->
                ForecastPoint(
                    epochMillis = base + idx * ForecastAligner.HOUR_MILLIS,
                    temperatureC = 20.0 + tempOffset,
                    apparentTemperatureC = 19.0 + tempOffset,
                    dewPointC = 10.0 + tempOffset * 0.5,
                    windSpeedMs = 3.0,
                    precipitationMm = 0.0,
                    cloudCoverPct = 25.0,
                    humidityPct = 55.0,
                    pressureHpa = p,
                    uvIndex = uv,
                )
            }
            return ModelForecast(model = model, fetchedAtMillis = base, points = pts)
        }

        // Hours 0..3 rising (+1.8 hPa), 3..6 steady (+0.3 hPa), 6..9 falling (-2.1 hPa)
        val pressureSeries = listOf(1010.0, 1010.6, 1011.2, 1011.8, 1011.9, 1012.0, 1012.1, 1011.4, 1010.7, 1010.0)
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(WeatherModel.ECMWF, -1.0, pressureSeries, uv = null),
            WeatherModel.GFS to buildForecast(WeatherModel.GFS, +2.0, pressureSeries.map { it + 0.4 }, uv = 5.4),
            WeatherModel.ICON to buildForecast(WeatherModel.ICON, 0.0, pressureSeries.map { it - 0.2 }, uv = null),
        )

        val comparison = ConsensusEngine.compute(
            city = city,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON),
            nowMillis = base,
        )

        val h0 = comparison.hourly[0]
        assertEquals(20.0, h0.temperatureC?.median!!, 1e-6)
        assertEquals(19.0, h0.apparentTemperatureC!!, 1e-6)
        assertEquals(10.0, h0.dewPointC!!, 1e-6)
        assertEquals(1010.0, h0.pressureHpa!!, 1e-6)
        assertEquals(5.4, h0.uvIndex!!, 1e-6)

        // 3h pressure trend: rising at hour 0, steady at hour 3, falling at hour 6, fallback trailing at hour 9
        val rising = ConsensusEngine.pressureTrend(comparison.hourly, 0)
        assertNotNull(rising)
        assertEquals(PressureTrendDirection.RISING, rising!!.direction)
        assertEquals(1.8, rising.deltaHpa, 0.05)

        val steady = ConsensusEngine.pressureTrend(comparison.hourly, 3)
        assertNotNull(steady)
        assertEquals(PressureTrendDirection.STEADY, steady!!.direction)

        val falling = ConsensusEngine.pressureTrend(comparison.hourly, 6)
        assertNotNull(falling)
        assertEquals(PressureTrendDirection.FALLING, falling!!.direction)
        assertEquals(-2.1, falling.deltaHpa, 0.05)

        val trailingFallback = ConsensusEngine.pressureTrend(comparison.hourly, 9)
        assertNotNull(trailingFallback)
        assertEquals(PressureTrendDirection.FALLING, trailingFallback!!.direction)

        // Single-model delta vs consensus
        assertEquals(+2.0, ConsensusEngine.modelDeltaAgainstConsensus(h0, WeatherModel.GFS, MetricKind.TEMP)!!, 1e-6)
        assertEquals(-1.0, ConsensusEngine.modelDeltaAgainstConsensus(h0, WeatherModel.ECMWF, MetricKind.TEMP)!!, 1e-6)
        assertEquals(0.0, ConsensusEngine.modelDeltaAgainstConsensus(h0, WeatherModel.ICON, MetricKind.TEMP)!!, 1e-6)
        assertNull(ConsensusEngine.modelDeltaAgainstConsensus(h0, WeatherModel.GEM, MetricKind.TEMP))
    }

    @Test
    fun `solar calculator guards NaN, Infinity, -243C singularity, polar twilight, and Southern Hemisphere seasons`() {
        // Non-finite coordinates and dew-point singularity at -243.04°C
        assertEquals(0.0, SolarCalculator.elevationDegrees(utcMillis(2026, 6, 21, 12, 0), Double.NaN, 0.0), 1e-9)
        assertEquals(0.0, SolarCalculator.elevationDegrees(utcMillis(2026, 6, 21, 12, 0), 40.0, Double.POSITIVE_INFINITY), 1e-9)
        assertNull(SolarCalculator.dewPointFromHumidity(-243.04, 50.0))
        assertNull(SolarCalculator.dewPointFromHumidity(Double.NaN, 50.0))
        assertNull(SolarCalculator.dewPointFromHumidity(20.0, Double.POSITIVE_INFINITY))
        assertTrue(SolarCalculator.estimateUvIndex(60.0, Double.NaN) > 8.0)
        assertEquals(0.0, SolarCalculator.estimateUvIndex(Double.NaN, 0.0), 1e-9)

        // Polar night in Tromso on Nov 30: sun never rises above -0.833°, but civil twilight (-6°) DOES occur!
        val osloTz = TimeZone.getTimeZone("Europe/Oslo")
        val tromsoNov30 = SolarCalculator.computeSolarDay(utcMillis(2026, 11, 30, 11, 0), 69.65, 18.96, osloTz)
        assertTrue(tromsoNov30.isPolarNight)
        assertNull(tromsoNov30.sunriseMillis)
        assertNull(tromsoNov30.sunsetMillis)
        assertNotNull(tromsoNov30.morningBlueStartMillis)
        assertNotNull(tromsoNov30.eveningBlueEndMillis)

        // Polar day in Tromso on June 21: sun stays above -0.833° all day, but dips below +6° (golden hour) around midnight!
        val tromsoJun21 = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 12, 0), 69.65, 18.96, osloTz)
        assertTrue(tromsoJun21.isPolarDay)
        assertNull(tromsoJun21.sunriseMillis)
        assertNull(tromsoJun21.sunsetMillis)
        assertNotNull(tromsoJun21.morningGoldenEndMillis)
        assertNotNull(tromsoJun21.eveningGoldenStartMillis)

        // Southern Hemisphere Antarctica (McMurdo -77.85, 166.67): polar day in December, polar night in June
        val aucklandTz = TimeZone.getTimeZone("Pacific/Auckland")
        val mcMurdoDec = SolarCalculator.computeSolarDay(utcMillis(2026, 12, 21, 0, 0), -77.85, 166.67, aucklandTz)
        assertTrue(mcMurdoDec.isPolarDay)
        assertEquals(1440, mcMurdoDec.daylightDurationMinutes)
        val mcMurdoJun = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 0, 0), -77.85, 166.67, aucklandTz)
        assertTrue(mcMurdoJun.isPolarNight)
        assertEquals(0, mcMurdoJun.daylightDurationMinutes)

        // DST 23h spring-forward day in America/New_York (2026-03-08)
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val dstDay = SolarCalculator.computeSolarDay(utcMillis(2026, 3, 8, 16, 0), 40.71, -74.01, nyTz)
        assertEquals(23L * ForecastAligner.HOUR_MILLIS, dstDay.dayEndMillis - dstDay.dayStartMillis)
        assertNotNull(dstDay.sunriseMillis)
        assertNotNull(dstDay.sunsetMillis)
    }

    @Test
    fun `solar calculator handles Southern Hemisphere cities, extreme poles, polar twilight clearing, midnight crossings, and nighttime UV clamping`() {
        // 1. Sydney (-33.87, 151.21): Dec summer solstice has longer daylight & higher peak elevation/UV than Jun winter
        val sydneyTz = TimeZone.getTimeZone("Australia/Sydney")
        val sydneyDec = SolarCalculator.computeSolarDay(utcMillis(2026, 12, 21, 2, 0), -33.87, 151.21, sydneyTz)
        val sydneyJun = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 2, 0), -33.87, 151.21, sydneyTz)
        assertFalse(sydneyDec.isPolarDay)
        assertFalse(sydneyJun.isPolarNight)
        assertTrue(sydneyDec.sunriseMillis!! < sydneyDec.solarNoonMillis!! && sydneyDec.solarNoonMillis < sydneyDec.sunsetMillis!!)
        assertTrue(sydneyDec.daylightDurationMinutes in 850..880, "Sydney Dec daylight: ${sydneyDec.daylightDurationMinutes}m")
        assertTrue(sydneyJun.daylightDurationMinutes in 580..610, "Sydney Jun daylight: ${sydneyJun.daylightDurationMinutes}m")
        assertTrue(sydneyDec.maxElevationDeg in 77.0..81.5)
        assertTrue(sydneyJun.maxElevationDeg in 31.0..34.5)
        assertTrue(SolarCalculator.estimateUvIndex(sydneyDec.maxElevationDeg, 0.0) > 11.0)
        assertTrue(SolarCalculator.estimateUvIndex(120.0, 0.0) == SolarCalculator.estimateUvIndex(90.0, 0.0))

        // 2. Ushuaia (-54.80, -68.30): Austral summer ~17h20m daylight, winter ~7h10m, ordered golden/blue ranges
        val ushuaiaTz = TimeZone.getTimeZone("America/Argentina/Ushuaia")
        val ushuaiaDec = SolarCalculator.computeSolarDay(utcMillis(2026, 12, 21, 16, 0), -54.80, -68.30, ushuaiaTz)
        val ushuaiaJun = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 16, 0), -54.80, -68.30, ushuaiaTz)
        assertTrue(ushuaiaDec.daylightDurationMinutes in 1020..1060, "Ushuaia Dec daylight: ${ushuaiaDec.daylightDurationMinutes}m")
        assertTrue(ushuaiaJun.daylightDurationMinutes in 420..450, "Ushuaia Jun daylight: ${ushuaiaJun.daylightDurationMinutes}m")
        assertNotNull(ushuaiaDec.morningGoldenRange)
        assertNotNull(ushuaiaDec.eveningGoldenRange)
        assertNotNull(ushuaiaJun.morningBlueRange)
        assertNotNull(ushuaiaJun.eveningBlueRange)

        // 3. Polar twilight clearing rules:
        //    - Polar day clears morningBlueStart/eveningBlueEnd (never < -0.833°), keeps real +6° golden crossings
        //    - Polar night clears morningGoldenEnd/eveningGoldenStart (never > -0.833°), keeps real -6° blue crossings
        val osloTz = TimeZone.getTimeZone("Europe/Oslo")
        val tromsoJun = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 12, 0), 69.65, 18.96, osloTz)
        assertTrue(tromsoJun.isPolarDay)
        assertNull(tromsoJun.morningBlueStartMillis)
        assertNull(tromsoJun.eveningBlueEndMillis)
        assertNotNull(tromsoJun.morningGoldenEndMillis)
        assertNotNull(tromsoJun.eveningGoldenStartMillis)
        assertNull(tromsoJun.morningGoldenRange)
        assertNull(tromsoJun.eveningGoldenRange)

        val tromsoNov = SolarCalculator.computeSolarDay(utcMillis(2026, 11, 30, 11, 0), 69.65, 18.96, osloTz)
        assertTrue(tromsoNov.isPolarNight)
        assertNull(tromsoNov.morningGoldenEndMillis)
        assertNull(tromsoNov.eveningGoldenStartMillis)
        assertNotNull(tromsoNov.morningBlueStartMillis)
        assertNotNull(tromsoNov.eveningBlueEndMillis)
        assertNull(tromsoNov.morningBlueRange)
        assertNull(tromsoNov.eveningBlueRange)

        // 4. Extreme poles (±89°): McMurdo (-77.85°) & ±89° polar day / polar night with all twilight null in deep summer/winter
        val utc = TimeZone.getTimeZone("UTC")
        val northPoleSummer = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 12, 0), 89.0, 0.0, utc)
        assertTrue(northPoleSummer.isPolarDay)
        assertEquals(1440, northPoleSummer.daylightDurationMinutes)
        assertNull(northPoleSummer.sunriseMillis)
        assertNull(northPoleSummer.sunsetMillis)
        assertNull(northPoleSummer.morningBlueStartMillis)
        assertNull(northPoleSummer.eveningBlueEndMillis)
        assertTrue(SolarCalculator.estimateUvIndex(northPoleSummer.maxElevationDeg, 0.0) > 2.0)

        val southPoleWinter = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 12, 0), -89.0, 0.0, utc)
        assertTrue(southPoleWinter.isPolarNight)
        assertEquals(0, southPoleWinter.daylightDurationMinutes)
        assertNull(southPoleWinter.morningBlueStartMillis)
        assertNull(southPoleWinter.eveningBlueEndMillis)
        assertNull(southPoleWinter.morningGoldenEndMillis)
        assertNull(southPoleWinter.eveningGoldenStartMillis)
        assertEquals(0.0, SolarCalculator.estimateUvIndex(southPoleWinter.maxElevationDeg, 0.0), 1e-9)

        val southPoleSummer = SolarCalculator.computeSolarDay(utcMillis(2026, 12, 21, 12, 0), -89.0, 0.0, utc)
        assertTrue(southPoleSummer.isPolarDay)
        assertEquals(1440, southPoleSummer.daylightDurationMinutes)

        // 5. High-latitude midnight-crossing (sunset < sunrise): Reykjavik (64.15°N, -21.94°W) on Jun 21
        val reykjavikTz = TimeZone.getTimeZone("Atlantic/Reykjavik")
        val reykjavikJun = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 1, 30), 64.15, -21.94, reykjavikTz)
        assertFalse(reykjavikJun.isPolarDay)
        assertFalse(reykjavikJun.isPolarNight)
        assertNotNull(reykjavikJun.sunriseMillis)
        assertNotNull(reykjavikJun.sunsetMillis)
        assertTrue(reykjavikJun.sunsetMillis!! < reykjavikJun.sunriseMillis!!)
        assertTrue(reykjavikJun.daylightDurationMinutes in 1245..1295, "Reykjavik Jun daylight: ${reykjavikJun.daylightDurationMinutes}m")
        assertNotNull(reykjavikJun.minutesUntilSunrise)
        assertTrue(reykjavikJun.minutesUntilSunrise!! in 60..120)

        // 6. Midnight-DST spring-forward (America/Santiago 2026-09-06): dayEnd - dayStart == 23h (not shifted to 24h)
        val santiagoTz = TimeZone.getTimeZone("America/Santiago")
        val santiagoSpring = SolarCalculator.computeSolarDay(utcMillis(2026, 9, 6, 15, 0), -33.45, -70.67, santiagoTz)
        assertEquals(23L * ForecastAligner.HOUR_MILLIS, santiagoSpring.dayEndMillis - santiagoSpring.dayStartMillis)

        // 7. Nighttime UV consistency: ConsensusEngine clamps non-zero interpolated UV to 0.0 during !isDaylight hours
        val nightStart = utcMillis(2026, 12, 21, 23, 0)
        val paris = City(id = "paris", name = "Paris", latitude = 48.8566, longitude = 2.3522, timeZoneId = "UTC")
        val comp = ConsensusEngine.compute(
            city = paris,
            modelForecasts = mapOf(
                WeatherModel.GFS to ModelForecast(
                    model = WeatherModel.GFS,
                    fetchedAtMillis = nightStart,
                    points = listOf(
                        ForecastPoint(epochMillis = nightStart, temperatureC = 5.0, uvIndex = 1.8),
                        ForecastPoint(epochMillis = nightStart + 13 * ForecastAligner.HOUR_MILLIS, temperatureC = 10.0, uvIndex = 2.5),
                    ),
                ),
            ),
            enabledModels = setOf(WeatherModel.GFS),
            nowMillis = nightStart,
        )
        assertFalse(comp.hourly[0].isDaylight)
        assertEquals(0.0, comp.hourly[0].uvIndex!!, 1e-9)
        assertTrue(comp.hourly[13].isDaylight)
        assertEquals(2.5, comp.hourly[13].uvIndex!!, 1e-9)
    }

    @Test
    fun `solar calculator handles extreme polar latitudes +-66_5 to +-89_9 across equinoxes, solstices, and high-latitude DST`() {
        val utc = TimeZone.getTimeZone("UTC")

        // Arctic/Antarctic Circle (±66.5°) at solstices and equinoxes
        val arcticSummer = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 12, 0), 66.5, 0.0, utc)
        assertTrue(arcticSummer.isPolarDay)
        assertEquals(1440, arcticSummer.daylightDurationMinutes)

        val arcticEquinox = SolarCalculator.computeSolarDay(utcMillis(2026, 3, 21, 12, 0), 66.5, 0.0, utc)
        assertFalse(arcticEquinox.isPolarDay)
        assertFalse(arcticEquinox.isPolarNight)
        assertTrue(arcticEquinox.daylightDurationMinutes in 720..760)

        val antarcticSummer = SolarCalculator.computeSolarDay(utcMillis(2026, 12, 21, 12, 0), -66.5, 0.0, utc)
        assertTrue(antarcticSummer.isPolarDay)
        assertEquals(1440, antarcticSummer.daylightDurationMinutes)

        // ±89.9° near exact poles: summer polar day, winter polar night, and equinox single-crossing days
        val north899Summer = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 12, 0), 89.9, 0.0, utc)
        assertTrue(north899Summer.isPolarDay)
        assertEquals(1440, north899Summer.daylightDurationMinutes)
        assertNull(north899Summer.sunriseMillis)
        assertNull(north899Summer.sunsetMillis)

        val south899Winter = SolarCalculator.computeSolarDay(utcMillis(2026, 6, 21, 12, 0), -89.9, 0.0, utc)
        assertTrue(south899Winter.isPolarNight)
        assertEquals(0, south899Winter.daylightDurationMinutes)

        // Around vernal equinox (Mar 18..22) at +89.9°N: finite, monotonic daylight minutes across the polar sunrise transition
        var prevDaylight = -1
        for (day in 16..24) {
            val d = SolarCalculator.computeSolarDay(utcMillis(2026, 3, day, 12, 0), 89.9, 0.0, utc)
            assertTrue(d.daylightDurationMinutes in 0..1440)
            assertTrue(d.currentElevationDeg.isFinite() && d.maxElevationDeg.isFinite())
            assertTrue(d.daylightDurationMinutes >= prevDaylight, "Daylight should not decrease across vernal equinox at 89.9N (day $day)")
            prevDaylight = d.daylightDurationMinutes
        }
        assertEquals(1440, prevDaylight)

        // High-latitude DST: Tromso (69.65°N, Europe/Oslo) spring-forward 2026-03-29 (23h) & fall-back 2026-10-25 (25h)
        val osloTz = TimeZone.getTimeZone("Europe/Oslo")
        val tromsoSpring = SolarCalculator.computeSolarDay(utcMillis(2026, 3, 29, 12, 0), 69.65, 18.96, osloTz)
        assertEquals(23L * ForecastAligner.HOUR_MILLIS, tromsoSpring.dayEndMillis - tromsoSpring.dayStartMillis)
        assertNotNull(tromsoSpring.sunriseMillis)
        assertNotNull(tromsoSpring.sunsetMillis)
        assertTrue(tromsoSpring.sunriseMillis!! < tromsoSpring.sunsetMillis!!)

        val tromsoFall = SolarCalculator.computeSolarDay(utcMillis(2026, 10, 25, 12, 0), 69.65, 18.96, osloTz)
        assertEquals(25L * ForecastAligner.HOUR_MILLIS, tromsoFall.dayEndMillis - tromsoFall.dayStartMillis)
        assertNotNull(tromsoFall.sunriseMillis)
        assertNotNull(tromsoFall.sunsetMillis)
        assertTrue(tromsoFall.sunriseMillis!! < tromsoFall.sunsetMillis!!)

        // Midnight-DST fall-back: America/Santiago 2026-04-04 (25h) & America/Havana 2025-11-02 (00:00 repeated -> 25h)
        val santiagoTz = TimeZone.getTimeZone("America/Santiago")
        val santiagoFall = SolarCalculator.computeSolarDay(utcMillis(2026, 4, 4, 16, 0), -33.45, -70.66, santiagoTz)
        assertEquals(25L * ForecastAligner.HOUR_MILLIS, santiagoFall.dayEndMillis - santiagoFall.dayStartMillis)
        assertNotNull(santiagoFall.sunriseMillis)
        assertNotNull(santiagoFall.sunsetMillis)

        val havanaTz = TimeZone.getTimeZone("America/Havana")
        val havanaFall = SolarCalculator.computeSolarDay(utcMillis(2025, 11, 2, 16, 0), 23.11, -82.37, havanaTz)
        assertEquals(25L * ForecastAligner.HOUR_MILLIS, havanaFall.dayEndMillis - havanaFall.dayStartMillis)
        assertNotNull(havanaFall.sunriseMillis)
        assertNotNull(havanaFall.sunsetMillis)
    }
}
