package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricEnvelope
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.RainIntensityTier
import io.github.brunoalumn.skysplit.core.model.RainNowcastSource
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.TimeZone
import kotlin.math.min

class ConsensusEngineTest {
    // 2026-06-21T10:00:00Z (summer daylight in Lisbon/UTC)
    private val summerMorningUtc = 1_782_036_000_000L
    private val hourMs = ForecastAligner.HOUR_MILLIS

    private val lisbon = City(
        id = "lisbon",
        name = "Lisbon",
        country = "Portugal",
        latitude = 38.72,
        longitude = -9.15,
        timeZoneId = "UTC",
    )

    private fun makeForecast(
        model: WeatherModel,
        hours: Int,
        startMillis: Long = summerMorningUtc,
        builder: (Int) -> ForecastPoint,
    ): ModelForecast = ModelForecast(
        model = model,
        fetchedAtMillis = startMillis,
        points = (0 until hours).map(builder),
    )

    @Test
    fun `median and envelope ignore outliers and handle even counts`() {
        assertEquals(2.0, ConsensusEngine.median(listOf(3.0, 1.0, 2.0))!!, 1e-9)
        assertEquals(2.5, ConsensusEngine.median(listOf(4.0, 1.0, 3.0, 2.0))!!, 1e-9)
        assertEquals(18.5, ConsensusEngine.median(listOf(17.0, 18.0, 18.5, 19.0, 40.0))!!, 1e-9)
        assertNull(ConsensusEngine.median(emptyList()))

        val env = ConsensusEngine.envelope(listOf(17.2, 18.8, 18.0))!!
        assertEquals(18.0, env.median, 1e-9)
        assertEquals(17.2, env.min, 1e-9)
        assertEquals(18.8, env.max, 1e-9)
        assertEquals(1.6, env.spread, 1e-9)
        assertEquals(3, env.count)
    }

    @Test
    fun `rain threshold tolerates floating point noise and agreement chooses weaker criterion`() {
        assertTrue(ConsensusEngine.isRain(0.1))
        assertTrue(ConsensusEngine.isRain(0.3 - 0.2))
        assertFalse(ConsensusEngine.isRain(0.09))

        // 13.1 - 10.1 = 3.0000000000000004 must still be HIGH
        val borderlineHigh = ConsensusEngine.envelope(listOf(10.1, 13.1))
        assertEquals(AgreementLevel.HIGH, ConsensusEngine.agreementLevel(borderlineHigh, 0, 0))
        assertEquals(AgreementLevel.MEDIUM, ConsensusEngine.agreementLevel(ConsensusEngine.envelope(listOf(10.0, 16.0)), 0, 0))
        assertEquals(AgreementLevel.LOW, ConsensusEngine.agreementLevel(ConsensusEngine.envelope(listOf(10.0, 16.1)), 0, 0))

        // Tight temperature + 50/50 rain split -> LOW (weaker decides)
        val tightTemp = ConsensusEngine.envelope(listOf(18.0, 18.5, 19.0, 19.2))
        assertEquals(AgreementLevel.LOW, ConsensusEngine.agreementLevel(tightTemp, rainyModels = 2, rainTotalModels = 4))
        assertEquals(AgreementLevel.HIGH, ConsensusEngine.agreementLevel(tightTemp, rainyModels = 1, rainTotalModels = 5))
        assertEquals(AgreementLevel.MEDIUM, ConsensusEngine.agreementLevel(tightTemp, rainyModels = 3, rainTotalModels = 5))

        // Fewer than 2 models -> null
        assertNull(ConsensusEngine.agreementLevel(ConsensusEngine.envelope(listOf(18.0)), 1, 1))
    }

    @Test
    fun `speed-weighted circular mean wind direction wraps north and handles calm or opposing winds`() {
        val north = ConsensusEngine.averageWindDirection(listOf(350.0 to 5.0, 10.0 to 5.0))!!
        assertEquals(0.0, min(north, 360.0 - north), 1e-6)

        val weighted = ConsensusEngine.averageWindDirection(listOf(0.0 to 9.0, 90.0 to 1.0))!!
        assertTrue(weighted > 0.0 && weighted < 10.0)

        assertNull(ConsensusEngine.averageWindDirection(listOf(0.0 to 5.0, 180.0 to 5.0)))
        assertEquals(270.0, ConsensusEngine.averageWindDirection(listOf(270.0 to 0.0, 270.0 to 0.0))!!, 1e-6)
    }

    @Test
    fun `biggestSplit respects per-metric noise thresholds and 48h window`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 52) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = if (h == 50) 0.0 else if (h == 10) 15.0 else 18.0,
                    windSpeedMs = if (h == 5) 2.0 else 3.0,
                    precipitationMm = if (h == 6) 0.0 else 0.0,
                    cloudCoverPct = if (h == 7) 10.0 else 20.0,
                    humidityPct = if (h == 8) 40.0 else 50.0,
                )
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 52) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = if (h == 50) 30.0 else if (h == 10) 20.0 else 18.5,
                    windSpeedMs = if (h == 5) 6.5 else 3.5,
                    precipitationMm = if (h == 6) 0.4 else 0.0, // below 0.5 mm noise threshold
                    cloudCoverPct = if (h == 7) 80.0 else 25.0,
                    humidityPct = if (h == 8) 70.0 else 55.0,
                )
            },
        )

        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = summerMorningUtc,
        )

        // Hour 50 (30° split) is outside 48h window -> hour 10 (5° split) wins
        val tempSplit = comparison.biggestSplit
        assertNotNull(tempSplit)
        assertEquals(summerMorningUtc + 10 * hourMs, tempSplit!!.epochMillis)
        assertEquals(WeatherModel.GFS, tempSplit.highestModel)
        assertEquals(WeatherModel.ECMWF, tempSplit.lowestModel)
        assertEquals(5.0, tempSplit.spread, 1e-6)

        assertEquals(4.5, ConsensusEngine.biggestSplit(comparison, MetricKind.WIND)?.spread!!, 1e-6)
        assertNull(ConsensusEngine.biggestSplit(comparison, MetricKind.RAIN))
        assertEquals(70.0, ConsensusEngine.biggestSplit(comparison, MetricKind.CLOUDS)?.spread!!, 1e-6)
        assertEquals(30.0, ConsensusEngine.biggestSplit(comparison, MetricKind.HUMIDITY)?.spread!!, 1e-6)
    }

    @Test
    fun `outdoorWindow honors daylight, presets, and agreement rules`() {
        // Hours 0..5 are daylight (10:00..15:00 UTC in summer Lisbon).
        // Hours 0..2: calm 3 m/s (10.8 km/h), overcast 90%
        // Hours 3..5: breezy 6 m/s (21.6 km/h), gusts 7.5 m/s (ratio 1.25), clear 10%
        val forecasts = listOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON).associateWith { model ->
            makeForecast(model, 10) { h ->
                val isBreezyClear = h in 3..5
                val isRainy = h >= 6
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 20.0,
                    windSpeedMs = if (isBreezyClear) 6.0 else 3.0,
                    windGustsMs = if (isBreezyClear) 7.5 else 4.0,
                    precipitationMm = if (isRainy) 2.0 else 0.0,
                    cloudCoverPct = if (isBreezyClear) 10.0 else 90.0,
                )
            }
        }

        val cycling = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = forecasts.keys,
            outdoorPreset = OutdoorPreset.CYCLING,
            nowMillis = summerMorningUtc,
        )
        // Cycling rejects 6 m/s (>18 km/h), so only hours 0..2 (3 hours) qualify
        val cyclingWindow = cycling.outdoorWindow
        assertNotNull(cyclingWindow)
        assertEquals(summerMorningUtc, cyclingWindow!!.startMillis)
        assertEquals(summerMorningUtc + 3 * hourMs, cyclingWindow.endMillis)
        assertEquals(OutdoorPreset.CYCLING, cyclingWindow.preset)

        val waterWind = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = forecasts.keys,
            outdoorPreset = OutdoorPreset.WATER_WIND,
            nowMillis = summerMorningUtc,
        )
        // Water/Wind requires >= 18 km/h (5 m/s), so hours 3..5 qualify
        val waterWindow = waterWind.outdoorWindow
        assertNotNull(waterWindow)
        assertEquals(summerMorningUtc + 3 * hourMs, waterWindow!!.startMillis)
        assertEquals(summerMorningUtc + 6 * hourMs, waterWindow.endMillis)

        // Hiking prefers clear skies (<60% clouds): split into two 2h blocks around a rainy hour
        val hourlySplit = listOf(
            // Hours 0..1: overcast (weight 0.5 + 0.5 = 1.0)
            makeDayHour(0, clouds = 85.0),
            makeDayHour(1, clouds = 85.0),
            // Hour 2: rainy break
            makeDayHour(2, rainMm = 1.5, rainyCount = 3),
            // Hours 3..4: clear (weight 1.0 + 1.0 = 2.0) -> Hiking picks hours 3..4
            makeDayHour(3, clouds = 15.0),
            makeDayHour(4, clouds = 15.0),
        )
        val hikingWindow = ConsensusEngine.findOutdoorWindow(hourlySplit, OutdoorPreset.HIKING, TimeZone.getTimeZone("UTC"))
        assertNotNull(hikingWindow)
        assertEquals(summerMorningUtc + 3 * hourMs, hikingWindow!!.startMillis)
        assertEquals(summerMorningUtc + 5 * hourMs, hikingWindow.endMillis)
    }

    @Test
    fun `dailyOutlook builds 7 local days and dayHourRange expands late-evening today`() {
        // Start at 21:00 UTC (only 3 hours left in day 0) with 7 full days of data
        val lateEveningUtc = 1_782_075_600_000L // 2026-06-21T21:00:00Z
        val forecasts = listOf(WeatherModel.ECMWF, WeatherModel.GFS).associateWith { model ->
            makeForecast(model, 170, startMillis = lateEveningUtc) { h ->
                ForecastPoint(
                    epochMillis = lateEveningUtc + h * hourMs,
                    temperatureC = 15.0 + (h % 24) * 0.4,
                    windSpeedMs = 3.0,
                    precipitationMm = if (h in 30..32) 1.0 else 0.0,
                    weatherCode = if (h in 30..32) 61 else 1,
                )
            }
        }

        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = forecasts.keys,
            nowMillis = lateEveningUtc,
        )

        assertEquals(7, comparison.days.size)
        assertEquals(0..2, comparison.days[0].firstHourIndex..comparison.days[0].lastHourIndex)
        // Late-evening Today (<6 hours left) expands chart range to 24 hours (0..23)
        assertEquals(0..23, ConsensusEngine.dayHourRange(comparison, 0))
        // Day 1 (indices 3..26) includes next midnight (index 27) and is dry
        assertEquals(3..27, ConsensusEngine.dayHourRange(comparison, 1))
        assertEquals(0, comparison.days[1].rainyModelCount)
        // Hours 30..32 fall in Day 2 (indices 27..50)
        assertEquals(2, comparison.days[2].rainyModelCount)
        assertEquals(3.0, comparison.days[2].precipitationMedianMm!!, 1e-6)
    }

    @Test
    fun `rainTimeline groups consecutive rainy periods and builds majority headline`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 12) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 18.0,
                    precipitationMm = if (h in 2..3 || h in 7..8) 1.0 else 0.0,
                )
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 12) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 18.0,
                    precipitationMm = if (h in 3..4) 0.5 else 0.0,
                )
            },
            WeatherModel.ICON to makeForecast(WeatherModel.ICON, 12) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 18.0,
                    precipitationMm = 0.0,
                )
            },
        )

        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = forecasts.keys,
            nowMillis = summerMorningUtc,
        )

        val timeline = comparison.rainTimeline
        assertNotNull(timeline)
        assertFalse(timeline!!.isDry)
        assertEquals(3, timeline.rows.size)
        assertEquals(listOf(2..3, 7..8), ConsensusEngine.rainyPeriods(timeline.rows[0]))
        // First hour where >=50% (2 of 3) see rain is hour 3 (13:00 UTC)
        assertEquals("At least half of models see rain from 13:00", timeline.headline)
    }

    @Test
    fun `detectDivergenceAlert respects standard vs strict thresholds and failed models`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 12) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 20.0,
                    precipitationMm = if (h in 2..4) 1.5 else 0.0, // 4.5 mm in 3h (>3.0 standard, <6.0 strict)
                )
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 12) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 20.0,
                    precipitationMm = 0.0,
                )
            },
            WeatherModel.ICON to ModelForecast(
                model = WeatherModel.ICON,
                fetchedAtMillis = summerMorningUtc,
                points = emptyList(),
                error = "HTTP 503",
            ),
        )

        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON),
            nowMillis = summerMorningUtc,
        )

        assertEquals(setOf(WeatherModel.ICON), comparison.failedModels)
        assertEquals(listOf(WeatherModel.ECMWF, WeatherModel.GFS), comparison.models)

        val standardAlert = ConsensusEngine.detectDivergenceAlert(comparison, strict = false)
        assertNotNull(standardAlert)
        assertTrue(standardAlert!!.contains("ECMWF"))
        assertTrue(standardAlert.contains("rain"))

        // 4.5 mm does not cross strict 6.0 mm threshold
        assertNull(ConsensusEngine.detectDivergenceAlert(comparison, strict = true))
    }

    @Test
    fun `rainApproachingNowcast detects rain starting within 2 hours from models and radar`() {
        val now = summerMorningUtc + 15 * 60_000L // 15 min past hour 0
        val approachingHourly = listOf(
            makeDayHour(offset = 0, rainMm = 0.0, rainyCount = 0),
            makeDayHour(offset = 1, rainMm = 1.8, rainyCount = 2),
            makeDayHour(offset = 2, rainMm = 0.4, rainyCount = 2),
        )
        val modelNowcast = ConsensusEngine.rainApproachingNowcast(approachingHourly, nowMillis = now)
        assertEquals(RainNowcastSource.MODELS, modelNowcast?.source)
        assertEquals(45, modelNowcast?.minutesUntilStart)
        assertEquals(RainIntensityTier.MODERATE, modelNowcast?.intensityTier)
        assertEquals(2, modelNowcast?.rainyModelCount)
        assertEquals(3, modelNowcast?.totalModelCount)

        // Already raining right now -> null (handled by "rain now" badge, not "approaching")
        val rainingNowHourly = listOf(
            makeDayHour(offset = 0, rainMm = 1.2, rainyCount = 2),
            makeDayHour(offset = 1, rainMm = 1.5, rainyCount = 3),
        )
        assertNull(ConsensusEngine.rainApproachingNowcast(rainingNowHourly, nowMillis = now))

        // Rain more than 2 hours away -> null
        val lateRainHourly = listOf(
            makeDayHour(offset = 0, rainMm = 0.0, rainyCount = 0),
            makeDayHour(offset = 1, rainMm = 0.0, rainyCount = 0),
            makeDayHour(offset = 2, rainMm = 0.0, rainyCount = 0),
            makeDayHour(offset = 3, rainMm = 2.0, rainyCount = 3),
        )
        assertNull(ConsensusEngine.rainApproachingNowcast(lateRainHourly, nowMillis = now))

        // Radar nowcast detects rain in 20 min even when models stay dry
        val radarOnly = ConsensusEngine.rainApproachingNowcast(
            hourly = lateRainHourly,
            nowMillis = now,
            radarStartMillis = now + 20 * 60_000L,
            radarPeakRateMmH = 6.0,
        )
        assertEquals(RainNowcastSource.RADAR, radarOnly?.source)
        assertEquals(20, radarOnly?.minutesUntilStart)
        assertEquals(RainIntensityTier.HEAVY, radarOnly?.intensityTier)

        // Both radar (+20 min) and models (+45 min) -> combines and uses earlier radar start
        val combined = ConsensusEngine.rainApproachingNowcast(
            hourly = approachingHourly,
            nowMillis = now,
            radarStartMillis = now + 20 * 60_000L,
            radarPeakRateMmH = 2.5,
        )
        assertEquals(RainNowcastSource.RADAR_AND_MODELS, combined?.source)
        assertEquals(20, combined?.minutesUntilStart)
        assertEquals(2, combined?.rainyModelCount)

        assertEquals("in ~45 min", ConsensusEngine.formatNowcastCountdown(45, approximate = true))
        assertEquals("in 20 min", ConsensusEngine.formatNowcastCountdown(20, approximate = false))
        assertEquals("in ~1h", ConsensusEngine.formatNowcastCountdown(60, approximate = true))
        assertEquals("in ~1h 30m", ConsensusEngine.formatNowcastCountdown(90, approximate = true))
    }

    @Test
    fun `accuracy-weighted consensus shifts toward higher-accuracy models while preserving unweighted median`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 24) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 20.0, windSpeedMs = 4.0, precipitationMm = 0.0)
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 24) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 14.0, windSpeedMs = 8.0, precipitationMm = 0.0)
            },
            WeatherModel.ICON to makeForecast(WeatherModel.ICON, 24) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 15.0, windSpeedMs = 6.0, precipitationMm = 0.0)
            },
        )

        val unweighted = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = forecasts.keys,
            nowMillis = summerMorningUtc,
        )
        assertFalse(unweighted.isAccuracyWeighted)
        assertEquals(15.0, unweighted.current?.temperatureC?.median!!, 1e-9)
        assertNull(unweighted.current?.temperatureC?.unweightedMedian)

        // Heavily favor ECMWF (20°C) over GFS (14°C) and ICON (15°C)
        val weights = mapOf(
            WeatherModel.ECMWF to 2.5,
            WeatherModel.GFS to 0.5,
            WeatherModel.ICON to 0.5,
        )
        val weighted = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = forecasts.keys,
            nowMillis = summerMorningUtc,
            modelWeights = weights,
        )
        assertTrue(weighted.isAccuracyWeighted)
        val tempEnv = weighted.current?.temperatureC!!
        // Expected weighted mean: (20*2.5 + 14*0.5 + 15*0.5) / 3.5 = 64.5 / 3.5 = 18.428571...
        assertEquals(64.5 / 3.5, tempEnv.median, 1e-6)
        assertEquals(15.0, tempEnv.unweightedMedian!!, 1e-9)
        assertEquals(14.0, tempEnv.min, 1e-9)
        assertEquals(20.0, tempEnv.max, 1e-9)
        assertEquals(6.0, tempEnv.spread, 1e-9)
    }

    @Test
    fun `quietHours, custom divergence thresholds, and rainStartingAlert work as specified`() {
        val utc = TimeZone.getTimeZone("UTC")
        // 2026-06-21T23:00:00Z -> inside 22:00..07:00 quiet hours
        val hour23 = 1_782_082_800_000L
        val hour06 = hour23 + 7 * hourMs // 06:00Z -> inside
        val hour07 = hour23 + 8 * hourMs // 07:00Z -> end exclusive, outside
        val hour14 = hour23 + 15 * hourMs // 14:00Z -> outside

        assertTrue(ConsensusEngine.isInQuietHours(hour23, 22, 7, utc))
        assertTrue(ConsensusEngine.isInQuietHours(hour06, 22, 7, utc))
        assertFalse(ConsensusEngine.isInQuietHours(hour07, 22, 7, utc))
        assertFalse(ConsensusEngine.isInQuietHours(hour14, 22, 7, utc))

        // Same-day window 13..15
        assertTrue(ConsensusEngine.isInQuietHours(hour14, 13, 15, utc))
        assertFalse(ConsensusEngine.isInQuietHours(hour07, 13, 15, utc))
        // Equal start/end -> disabled
        assertFalse(ConsensusEngine.isInQuietHours(hour14, 22, 22, utc))

        // Custom temp spread threshold (4°C spread triggers at 3°C threshold, not at 5°C)
        val tempForecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 12) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 22.0, precipitationMm = 0.0)
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 12) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 18.0, precipitationMm = 0.0)
            },
        )
        val tempComp = ConsensusEngine.compute(lisbon, tempForecasts, tempForecasts.keys, nowMillis = summerMorningUtc)
        assertNull(ConsensusEngine.detectDivergenceAlert(tempComp, tempSpreadThresholdC = 5.0))
        val customTempAlert = ConsensusEngine.detectDivergenceAlert(tempComp, tempSpreadThresholdC = 3.0)
        assertNotNull(customTempAlert)
        assertTrue(customTempAlert!!.contains("ECMWF"))

        // Rain starting within 2 hours alert
        val rainForecasts = listOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON).associateWith { model ->
            makeForecast(model, 6) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 18.0,
                    precipitationMm = if (h == 1) 2.2 else 0.0,
                )
            }
        }
        val rainComp = ConsensusEngine.compute(lisbon, rainForecasts, rainForecasts.keys, nowMillis = summerMorningUtc)
        val rainMsg = ConsensusEngine.detectRainStartingAlert(
            comparison = rainComp,
            nowMillis = summerMorningUtc + 20 * 60_000L,
        )
        assertNotNull(rainMsg)
        assertTrue(rainMsg!!.contains("Rain starting"))
        assertTrue(rainMsg.contains("3/3 models"))
    }

    @Test
    fun `snowFraction and 24h precipitation totals split liquid rain and snow accurately`() {
        // Explicit WMO codes
        assertEquals(1.0, ConsensusEngine.snowFraction(73, 1.5), 1e-9)
        assertEquals(1.0, ConsensusEngine.snowFraction(85, 0.5), 1e-9)
        assertEquals(0.5, ConsensusEngine.snowFraction(66, -0.5), 1e-9)
        assertEquals(0.0, ConsensusEngine.snowFraction(61, 4.0), 1e-9)
        assertEquals(0.5, ConsensusEngine.snowFraction(61, -0.5), 1e-9)
        // Temperature ramp fallback when weather code is null or non-precip
        assertEquals(1.0, ConsensusEngine.snowFraction(null, -1.0), 1e-9)
        assertEquals(0.5, ConsensusEngine.snowFraction(3, 1.0), 1e-9)
        assertEquals(0.0, ConsensusEngine.snowFraction(null, 3.0), 1e-9)

        // Mixed rain + snow 24h totals across 3 models (2mm snow + 6mm rain = 8mm median)
        val forecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 24) { h ->
                when (h) {
                    2 -> ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = -1.0, precipitationMm = 2.0, weatherCode = 73)
                    6 -> ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 5.0, precipitationMm = 4.0, weatherCode = 61)
                    else -> ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 4.0, precipitationMm = 0.0, weatherCode = 3)
                }
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 24) { h ->
                when (h) {
                    2 -> ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = -1.0, precipitationMm = 2.0, weatherCode = 73)
                    6 -> ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 5.0, precipitationMm = 6.0, weatherCode = 63)
                    else -> ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 4.0, precipitationMm = 0.0, weatherCode = 3)
                }
            },
            WeatherModel.ICON to makeForecast(WeatherModel.ICON, 24) { h ->
                when (h) {
                    2 -> ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = -1.0, precipitationMm = 2.0, weatherCode = 73)
                    6 -> ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 5.0, precipitationMm = 8.0, weatherCode = 63)
                    else -> ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 4.0, precipitationMm = 0.0, weatherCode = 3)
                }
            },
        )
        val comp = ConsensusEngine.compute(lisbon, forecasts, forecasts.keys, nowMillis = summerMorningUtc)
        val totals = comp.rainTimeline?.totals24h
        assertNotNull(totals)
        assertEquals(8.0, totals!!.medianTotalMm, 1e-6)
        assertEquals(6.0, totals.minTotalMm, 1e-6)
        assertEquals(10.0, totals.maxTotalMm, 1e-6)
        assertEquals(2.0, totals.snowWaterEqMm, 1e-6)
        assertEquals(6.0, totals.rainMm, 1e-6)
        assertEquals(2.0, totals.estimatedSnowCm, 1e-6)
        assertTrue(totals.hasRain)
        assertTrue(totals.hasSnow)
        assertEquals(1f, totals.rainShare + totals.snowShare, 1e-5f)

        // Dry forecast produces null totals24h
        val dryForecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 24) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 18.0, precipitationMm = 0.0)
            },
        )
        val dryComp = ConsensusEngine.compute(lisbon, dryForecasts, dryForecasts.keys, nowMillis = summerMorningUtc)
        val dryTimeline = dryComp.rainTimeline!!
        assertTrue(dryTimeline.isDry)
        assertNull(dryTimeline.totals24h)
    }

    @Test
    fun `outdoor presets support Run, Stargaze nighttime clear skies, and Custom thresholds`() {
        val hours = (0 until 12).map { h ->
            val isNight = h in 6..10
            val clouds = when {
                h in 7..9 -> 10.0 // clear dark sky for stargazing
                h == 6 || h == 10 -> 70.0 // cloudy night
                else -> 35.0
            }
            val temp = when {
                h in 0..2 -> 14.0 // ideal running temp
                h in 3..5 -> 29.0 // too hot for running
                else -> 11.0
            }
            HourlyConsensus(
                epochMillis = summerMorningUtc + h * hourMs,
                isDaylight = !isNight,
                temperatureC = MetricEnvelope(temp, temp - 0.5, temp + 0.5, 1.0, 3),
                windSpeedMs = MetricEnvelope(3.5, 3.0, 4.0, 1.0, 3),
                windGustsMs = MetricEnvelope(6.0, 5.5, 6.5, 1.0, 3),
                precipitationMm = MetricEnvelope(0.0, 0.0, 0.0, 0.0, 3),
                cloudCoverPct = MetricEnvelope(clouds, clouds, clouds, 0.0, 3),
                rainyModelCount = 0,
                rainReportingModelCount = 3,
                agreement = AgreementLevel.HIGH,
            )
        }

        // Run picks 0..2 (14°C) and rejects 3..5 (29°C)
        val runWindow = ConsensusEngine.findOutdoorWindow(hours, OutdoorPreset.RUNNING)
        assertNotNull(runWindow)
        assertEquals(OutdoorPreset.RUNNING, runWindow!!.preset)
        assertEquals(summerMorningUtc, runWindow.startMillis)
        assertEquals(summerMorningUtc + 3 * hourMs, runWindow.endMillis)

        // Stargaze picks nighttime clear hours 7..9 only
        val starWindow = ConsensusEngine.findOutdoorWindow(hours, OutdoorPreset.STARGAZING)
        assertNotNull(starWindow)
        assertEquals(OutdoorPreset.STARGAZING, starWindow!!.preset)
        assertEquals(summerMorningUtc + 7 * hourMs, starWindow.startMillis)
        assertEquals(summerMorningUtc + 10 * hourMs, starWindow.endMillis)

        // Custom with ANY daylight, max clouds 40%, temp 25..32 picks hot afternoon 3..5
        val customHot = io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds(
            maxWindKmh = 25.0,
            maxCloudPct = 40.0,
            minTempC = 25.0,
            maxTempC = 32.0,
            daylightMode = io.github.brunoalumn.skysplit.core.model.OutdoorDaylightMode.ANY,
        )
        val customWindow = ConsensusEngine.findOutdoorWindow(hours, OutdoorPreset.CUSTOM, customThresholds = customHot)
        assertNotNull(customWindow)
        assertEquals(OutdoorPreset.CUSTOM, customWindow!!.preset)
        assertEquals(summerMorningUtc + 3 * hourMs, customWindow.startMillis)
        assertEquals(summerMorningUtc + 6 * hourMs, customWindow.endMillis)

        // Custom with strict wind limit below 3.5 m/s (12.6 km/h) -> no match
        val strictWind = customHot.copy(maxWindKmh = 10.0)
        assertNull(ConsensusEngine.findOutdoorWindow(hours, OutdoorPreset.CUSTOM, customThresholds = strictWind))
    }

    @Test
    fun `daily outlook populates 7-day envelope sparklines, rain-snow split, and per-model summaries`() {
        val start = utcMidnight(2026, 1, 15)
        val hours = 7 * 24
        val forecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, hours, start) { h ->
                val day = h / 24
                val hod = h % 24
                ForecastPoint(
                    epochMillis = start + h * hourMs,
                    temperatureC = if (day == 1) -2.0 + (hod % 6) * 0.2 else 8.0 + (hod % 12) * 0.5,
                    precipitationMm = if (day == 1 && hod in 6..11) 1.0 else if (day == 2 && hod in 0..3) 0.5 else 0.0,
                    weatherCode = if (day == 1 && hod in 6..11) 73 else if (day == 2 && hod in 0..3) 61 else 1,
                )
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, hours, start) { h ->
                val day = h / 24
                val hod = h % 24
                ForecastPoint(
                    epochMillis = start + h * hourMs,
                    temperatureC = if (day == 1) -1.0 + (hod % 6) * 0.2 else 11.0 + (hod % 12) * 0.5,
                    precipitationMm = if (day == 1 && hod in 6..11) 2.0 else if (day == 2 && hod in 0..3) 1.5 else 0.0,
                    weatherCode = if (day == 1 && hod in 6..11) 75 else if (day == 2 && hod in 0..3) 63 else 2,
                )
            },
        )
        val comp = ConsensusEngine.compute(lisbon, forecasts, forecasts.keys, nowMillis = start)
        assertEquals(7, comp.days.size)

        // Day 1: cold snow day -> 100% snow share, precipitation envelope 6..12 mm (median 9 mm)
        val snowDay = comp.days[1]
        assertEquals(24, snowDay.sparkline.size)
        assertNotNull(snowDay.precipitationEnvelopeMm)
        assertEquals(6.0, snowDay.precipitationEnvelopeMm!!.min, 1e-6)
        assertEquals(12.0, snowDay.precipitationEnvelopeMm.max, 1e-6)
        assertEquals(9.0, snowDay.precipitationEnvelopeMm.median, 1e-6)
        assertTrue(snowDay.hasSnow)
        assertFalse(snowDay.hasRain)
        assertEquals(1.0f, snowDay.snowShare, 1e-4f)
        assertEquals(2, snowDay.modelSummaries.size)
        assertTrue(snowDay.modelSummaries.all { it.isRainy && it.lowTempC != null && it.highTempC != null })

        // Day 2: mild rain day -> 100% rain share, sparkline envelope reflects 3°C model spread
        val rainDay = comp.days[2]
        assertTrue(rainDay.hasRain)
        assertFalse(rainDay.hasSnow)
        assertEquals(1.0f, rainDay.rainShare, 1e-4f)
        val firstSpark = rainDay.sparkline.first()
        assertEquals(8.0, firstSpark.tempMinC!!, 1e-6)
        assertEquals(11.0, firstSpark.tempMaxC!!, 1e-6)
        assertEquals(9.5, firstSpark.tempMedianC!!, 1e-6)

        // Day 3: completely dry
        val dryDay = comp.days[3]
        assertFalse(dryDay.hasAccumulation)
        assertEquals(0, dryDay.rainyModelCount)
    }

    @Test
    fun `pressureHistory48h builds multi-model envelope and detects deduplicated rapid-drop storm fronts`() {
        val hours = (0 until 48).map { h ->
            val p: Double = when {
                h < 10 -> 1020.0
                h in 10..15 -> 1020.0 - (h - 9) * 2.2 // steepest drop -6.6 hPa / 3h -> severe storm front
                h in 16..28 -> 1006.8 + (h - 15) * 0.5
                h in 29..34 -> 1013.3 - (h - 28) * 1.4 // moderate rapid drop -4.2 hPa / 3h
                else -> 1005.0
            }
            HourlyConsensus(
                epochMillis = summerMorningUtc + h * hourMs,
                pressureHpa = p,
                modelValues = mapOf(
                    WeatherModel.ECMWF to ForecastPoint(summerMorningUtc + h * hourMs, pressureHpa = p - 1.0),
                    WeatherModel.GFS to ForecastPoint(summerMorningUtc + h * hourMs, pressureHpa = p + 1.0),
                ),
            )
        }

        val history = ConsensusEngine.pressureHistory48h(hours)
        assertNotNull(history)
        assertEquals(48, history!!.points.size)
        assertTrue(history.hasEnvelopeSpread)
        assertTrue(history.hasRapidDrop)
        // Two distinct frontal drops separated by > 6h -> exactly 2 deduplicated markers
        assertEquals(2, history.frontMarkers.size)
        assertTrue(history.frontMarkers[0].isSevere)
        assertFalse(history.frontMarkers[1].isSevere)
        assertTrue(history.frontMarkers[1].hourIndex - history.frontMarkers[0].hourIndex >= ConsensusEngine.PRESSURE_FRONT_MIN_SEPARATION_HOURS)
        assertEquals(-15.0, history.netChangeHpa, 1e-6)

        // Calm steady pressure produces zero front markers
        val calmHours = (0 until 24).map { h ->
            HourlyConsensus(epochMillis = summerMorningUtc + h * hourMs, pressureHpa = 1015.0 + h * 0.05)
        }
        val calmHistory = ConsensusEngine.pressureHistory48h(calmHours)
        assertNotNull(calmHistory)
        assertFalse(calmHistory!!.hasRapidDrop)
        assertTrue(calmHistory.frontMarkers.isEmpty())
    }

    @Test
    fun `NaN, Infinity, and invalid weights never poison consensus, envelopes, wind, snow, pressure, or alerts`() {
        assertEquals(18.0, ConsensusEngine.median(listOf(Double.NaN, 18.0, Double.POSITIVE_INFINITY))!!, 1e-9)
        assertNull(ConsensusEngine.median(listOf(Double.NaN, Double.NEGATIVE_INFINITY)))
        val env = ConsensusEngine.envelope(listOf(Double.NaN, 10.0, 20.0, Double.POSITIVE_INFINITY))!!
        assertEquals(15.0, env.median, 1e-9)
        assertEquals(10.0, env.spread, 1e-9)
        assertEquals(2, env.count)

        assertFalse(ConsensusEngine.isRain(Double.NaN))
        assertFalse(ConsensusEngine.isRain(Double.POSITIVE_INFINITY))
        assertEquals(RainIntensityTier.LIGHT, ConsensusEngine.rainIntensityTier(Double.NaN))
        assertEquals(RainIntensityTier.LIGHT, ConsensusEngine.rainIntensityTier(Double.POSITIVE_INFINITY))

        // Circular wind ignores NaN/Inf and clamps negative speeds
        assertNull(ConsensusEngine.averageWindDirection(listOf(Double.NaN to 5.0)))
        val safeWindDir = ConsensusEngine.averageWindDirection(
            listOf(Double.NaN to 5.0, 90.0 to 4.0, 90.0 to Double.POSITIVE_INFINITY, 270.0 to -10.0),
        )
        assertEquals(90.0, safeWindDir!!, 1e-6)

        // snowFraction handles WMO 68/69 sleet and non-finite temperatures cleanly
        assertEquals(0.5, ConsensusEngine.snowFraction(68, 2.5), 1e-9)
        assertEquals(0.5, ConsensusEngine.snowFraction(69, 3.0), 1e-9)
        assertEquals(0.0, ConsensusEngine.snowFraction(null, Double.NaN), 1e-9)
        assertEquals(0.0, ConsensusEngine.snowFraction(61, Double.NaN), 1e-9)

        // NaN CustomOutdoorThresholds normalize safely to finite defaults without throwing
        val nanCustom = io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds(
            maxWindKmh = Double.NaN,
            maxCloudPct = Double.POSITIVE_INFINITY,
            minTempC = Double.NaN,
            maxTempC = Double.NEGATIVE_INFINITY,
        ).normalized()
        assertTrue(nanCustom.maxWindKmh.isFinite())
        assertTrue(nanCustom.maxCloudPct.isFinite())
        assertTrue(nanCustom.minTempC.isFinite())
        assertTrue(nanCustom.maxTempC.isFinite())
        assertTrue(nanCustom.maxTempC >= nanCustom.minTempC + 2.0)

        // Accuracy-weighted compute ignores NaN/Infinity/negative weights and corrupt points
        val forecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 12) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 20.0,
                    windSpeedMs = 4.0,
                    windDirectionDeg = 180.0,
                    precipitationMm = 0.0,
                    pressureHpa = 1015.0,
                )
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 12) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = if (h == 0) Double.NaN else 18.0,
                    windSpeedMs = if (h == 0) Double.POSITIVE_INFINITY else 5.0,
                    windDirectionDeg = if (h == 0) Double.NaN else 180.0,
                    precipitationMm = 0.0,
                    pressureHpa = if (h == 0) Double.NaN else 1014.0,
                )
            },
            WeatherModel.ICON to makeForecast(WeatherModel.ICON, 12) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 16.0,
                    windSpeedMs = 3.0,
                    windDirectionDeg = 180.0,
                    precipitationMm = 0.0,
                    pressureHpa = 1016.0,
                )
            },
        )
        val comp = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = forecasts.keys,
            nowMillis = summerMorningUtc,
            modelWeights = mapOf(
                WeatherModel.ECMWF to 2.0,
                WeatherModel.GFS to Double.POSITIVE_INFINITY,
                WeatherModel.ICON to 1.0,
            ),
        )
        assertTrue(comp.isAccuracyWeighted)
        assertTrue(comp.current?.temperatureC?.median?.isFinite() == true)
        assertEquals((20.0 * 2.0 + 16.0 * 1.0) / 3.0, comp.current?.temperatureC?.median!!, 1e-6)
        assertTrue(comp.current?.windDirectionDeg?.isFinite() == true)
        assertNotNull(ConsensusEngine.pressureHistory48h(comp.hourly))
        assertNull(ConsensusEngine.detectDivergenceAlert(comp, rainThresholdMm = Double.NaN, tempSpreadThresholdC = Double.NaN))
    }

    @Test
    fun `dailyOutlook handles half-hour and 45-min timezones across local midnight without yesterday stub or day-8 overflow`() {
        // 2026-06-20T18:45:00Z = 2026-06-21 00:15 IST in Asia/Kolkata (+05:30).
        // floorToHour(now) = 18:00Z = 2026-06-20 23:30 IST (yesterday!).
        val kolkataMidnightRolloverUtc = 1_781_981_100_000L
        val mumbai = City(
            id = "mumbai",
            name = "Mumbai",
            country = "India",
            latitude = 19.076,
            longitude = 72.8777,
            timeZoneId = "Asia/Kolkata",
        )
        val gridStart = ForecastAligner.floorToHour(kolkataMidnightRolloverUtc)
        val forecasts = listOf(WeatherModel.ECMWF, WeatherModel.GFS).associateWith { model ->
            makeForecast(model, 175, startMillis = gridStart) { h ->
                ForecastPoint(
                    epochMillis = gridStart + h * hourMs,
                    temperatureC = 28.0 + (h % 24) * 0.2,
                    precipitationMm = 0.0,
                )
            }
        }
        val comp = ConsensusEngine.compute(
            city = mumbai,
            modelForecasts = forecasts,
            enabledModels = forecasts.keys,
            nowMillis = kolkataMidnightRolloverUtc,
        )
        assertEquals(7, comp.days.size)
        // Day 0 must be 2026-06-21 (24 hours, starting at index 1 = 00:30 IST), NOT yesterday's 1-hour 23:30 IST stub!
        assertEquals(1, comp.days[0].firstHourIndex)
        assertEquals(24, comp.days[0].lastHourIndex)
        assertEquals(24, comp.days[0].sparkline.size)

        // Pacific/Chatham (+12:45) at 00:20 local time (2026-06-20T11:35:00Z)
        val chathamRolloverUtc = 1_781_955_300_000L
        val chatham = City(
            id = "chatham",
            name = "Waitangi",
            country = "New Zealand",
            latitude = -43.95,
            longitude = -176.55,
            timeZoneId = "Pacific/Chatham",
        )
        val chathamStart = ForecastAligner.floorToHour(chathamRolloverUtc)
        val chathamForecasts = listOf(WeatherModel.ECMWF, WeatherModel.GFS).associateWith { model ->
            makeForecast(model, 175, startMillis = chathamStart) { h ->
                ForecastPoint(
                    epochMillis = chathamStart + h * hourMs,
                    temperatureC = 11.0,
                    precipitationMm = 0.0,
                )
            }
        }
        val chathamComp = ConsensusEngine.compute(
            city = chatham,
            modelForecasts = chathamForecasts,
            enabledModels = chathamForecasts.keys,
            nowMillis = chathamRolloverUtc,
        )
        assertEquals(7, chathamComp.days.size)
        assertEquals(1, chathamComp.days[0].firstHourIndex)
    }

    @Test
    fun `single-model compute handles empty split, no outdoor window, and single-model headlines cleanly`() {
        val singleForecast = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 24) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 19.0,
                    windSpeedMs = 3.0,
                    precipitationMm = if (h == 4) 1.2 else 0.0,
                )
            },
        )
        val comp = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = singleForecast,
            enabledModels = setOf(WeatherModel.ECMWF),
            nowMillis = summerMorningUtc,
        )
        assertEquals(1, comp.models.size)
        assertEquals("Single model (ECMWF)", comp.summaryHeadline)
        assertNull(comp.biggestSplit)
        assertNull(comp.outdoorWindow)
        assertNotNull(comp.rainTimeline)
        assertEquals("Rain expected from 14:00", comp.rainTimeline!!.headline)
    }

    @Test
    fun `short-horizon AEMET and MET Norway drop-off falls back cleanly from weighted mean to unweighted median mid-week`() {
        val start = utcMidnight(2026, 6, 15)
        val madrid = City(
            id = "madrid",
            name = "Madrid",
            country = "Spain",
            countryCode = "ES",
            latitude = 40.4168,
            longitude = -3.7038,
            timeZoneId = "Europe/Madrid",
        )
        // AEMET (48h) & MET Norway (60h) are ranked; ECMWF, GFS, ICON (7d = 168h) are unranked, with ICON as a 45°C outlier!
        val forecasts = mapOf(
            WeatherModel.AEMET to makeForecast(WeatherModel.AEMET, 48, start) { h ->
                ForecastPoint(epochMillis = start + h * hourMs, temperatureC = 24.0, precipitationMm = 0.0)
            },
            WeatherModel.MET_NORWAY to makeForecast(WeatherModel.MET_NORWAY, 60, start) { h ->
                ForecastPoint(epochMillis = start + h * hourMs, temperatureC = 22.0, precipitationMm = 0.0)
            },
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 168, start) { h ->
                ForecastPoint(epochMillis = start + h * hourMs, temperatureC = 20.0, precipitationMm = 0.0)
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 168, start) { h ->
                ForecastPoint(epochMillis = start + h * hourMs, temperatureC = 21.0, precipitationMm = 0.0)
            },
            WeatherModel.ICON to makeForecast(WeatherModel.ICON, 168, start) { h ->
                ForecastPoint(epochMillis = start + h * hourMs, temperatureC = 45.0, precipitationMm = 0.0)
            },
        )
        val weights = mapOf(
            WeatherModel.AEMET to 2.5,
            WeatherModel.MET_NORWAY to 1.5,
        )
        val comp = ConsensusEngine.compute(
            city = madrid,
            modelForecasts = forecasts,
            enabledModels = forecasts.keys,
            nowMillis = start,
            modelWeights = weights,
        )
        assertTrue(comp.isAccuracyWeighted)

        // Hour 0 (2 ranked models present): accuracy-weighted mean applies, unweightedMedian preserved
        val h0Temp = comp.hourly[0].temperatureC!!
        assertNotNull(h0Temp.unweightedMedian)
        assertEquals(22.0, h0Temp.unweightedMedian!!, 1e-6)
        assertEquals(5, h0Temp.count)

        // Hour 50 (only 1 ranked model MET_NORWAY left -> <2 ranked): falls back to outlier-resistant unweighted median!
        val h50Temp = comp.hourly[50].temperatureC!!
        assertNull(h50Temp.unweightedMedian)
        assertEquals(21.5, h50Temp.median, 1e-6) // median of [20, 21, 22, 45] = 21.5, NOT mean 27.0!

        // Hour 80 (0 ranked models left -> only ECMWF=20, GFS=21, ICON=45): falls back to unweighted median 21.0, NOT mean 28.67!
        val h80Temp = comp.hourly[80].temperatureC!!
        assertNull(h80Temp.unweightedMedian)
        assertEquals(21.0, h80Temp.median, 1e-6)
        assertEquals(3, h80Temp.count)

        // Daily outlook Day 4 (after AEMET & MET Norway dropped off) also uses unweighted median 21.0 (unweightedMedian == null)
        val day4 = comp.days[4]
        assertNull(day4.highTempC?.unweightedMedian)
        assertEquals(21.0, day4.highTempC?.median!!, 1e-6)
    }

    @Test
    fun `precipitation probability vs accumulation consensus, outlier-proof rain-snow split, and truncated 24h model guard`() {
        // 1. 0.0 mm trace + 80% precip prob MUST be rejected from outdoor window
        val highProbTraceHours = (0 until 6).map { h ->
            makeDayHour(offset = h, rainMm = 0.0, rainyCount = 0).copy(
                precipitationProbabilityPct = 80.0,
            )
        }
        assertNull(ConsensusEngine.findOutdoorWindow(highProbTraceHours, OutdoorPreset.GENERAL))

        // 2. 45% precip prob downgrades ideal (1.0) -> suitable (0.5), losing to a 10% PoP dry block of same length
        val splitProbHours = listOf(
            makeDayHour(0, rainMm = 0.0).copy(precipitationProbabilityPct = 45.0),
            makeDayHour(1, rainMm = 0.0).copy(precipitationProbabilityPct = 45.0),
            makeDayHour(2, rainMm = 2.0, rainyCount = 3).copy(precipitationProbabilityPct = 90.0),
            makeDayHour(3, rainMm = 0.0).copy(precipitationProbabilityPct = 10.0),
            makeDayHour(4, rainMm = 0.0).copy(precipitationProbabilityPct = 10.0),
        )
        val chosenWindow = ConsensusEngine.findOutdoorWindow(splitProbHours, OutdoorPreset.GENERAL)
        assertNotNull(chosenWindow)
        assertEquals(summerMorningUtc + 3 * hourMs, chosenWindow!!.startMillis)
        assertEquals(summerMorningUtc + 5 * hourMs, chosenWindow.endMillis)

        // 3. Partial models: AEMET reports 80% PoP (null mm), others report 0.0 mm (null PoP) -> outdoor window rejected
        val partialProbForecasts = mapOf(
            WeatherModel.AEMET to makeForecast(WeatherModel.AEMET, 6) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 20.0, precipitationProbabilityPct = 80.0)
            },
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 6) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 20.0, windSpeedMs = 3.0, precipitationMm = 0.0)
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 6) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 20.0, windSpeedMs = 3.0, precipitationMm = 0.0)
            },
        )
        val partialComp = ConsensusEngine.compute(lisbon, partialProbForecasts, partialProbForecasts.keys, nowMillis = summerMorningUtc)
        assertEquals(80.0, partialComp.hourly[0].precipitationProbabilityPct!!, 1e-6)
        assertNull(partialComp.outdoorWindow)

        // 4. Heavy accumulation with missing/null probability still counts as rainy and blocks outdoor window
        val heavyNullProb = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 6) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 18.0, windSpeedMs = 3.0, precipitationMm = 5.0, precipitationProbabilityPct = null)
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 6) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 18.0, windSpeedMs = 3.0, precipitationMm = 4.0, precipitationProbabilityPct = null)
            },
        )
        val heavyComp = ConsensusEngine.compute(lisbon, heavyNullProb, heavyNullProb.keys, nowMillis = summerMorningUtc)
        assertNull(heavyComp.hourly[0].precipitationProbabilityPct)
        assertEquals(2, heavyComp.hourly[0].rainyModelCount)
        assertNull(heavyComp.outdoorWindow)
        assertFalse(heavyComp.rainTimeline!!.isDry)

        // 5. Outlier-proof rain/snow split: 4 models say 1mm liquid rain, 1 outlier says 50mm snow -> consensus stays 100% rain!
        val start = utcMidnight(2026, 1, 20)
        val rainModels = listOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON, WeatherModel.METEO_FRANCE)
        val outlierSnowForecasts = rainModels.associateWith { model ->
            makeForecast(model, 24, start) { h ->
                ForecastPoint(
                    epochMillis = start + h * hourMs,
                    temperatureC = 4.0,
                    precipitationMm = if (h == 6) 1.0 else 0.0,
                    weatherCode = if (h == 6) 61 else 3,
                )
            }
        } + (WeatherModel.GEM to makeForecast(WeatherModel.GEM, 24, start) { h ->
            ForecastPoint(
                epochMillis = start + h * hourMs,
                temperatureC = -2.0,
                precipitationMm = if (h == 6) 50.0 else 0.0,
                weatherCode = if (h == 6) 75 else 3,
            )
        })
        val phaseComp = ConsensusEngine.compute(lisbon, outlierSnowForecasts, outlierSnowForecasts.keys, nowMillis = start)
        val day0 = phaseComp.days[0]
        assertTrue(day0.hasRain)
        assertFalse(day0.hasSnow, "One snow outlier must not flip 4/5 liquid-rain consensus to snow")
        assertEquals(1.0f, day0.rainShare, 1e-4f)
        assertEquals(0.0f, day0.snowShare, 1e-4f)
        val totals24 = phaseComp.rainTimeline?.totals24h!!
        assertEquals(1.0, totals24.rainMm, 1e-6)
        assertEquals(0.0, totals24.snowWaterEqMm, 1e-6)

        // 6. Truncated 4-hour dry short-horizon cache must not drag 24h minTotalMm down to 0.0 when full models see 12mm
        val truncatedForecasts = mapOf(
            WeatherModel.AEMET to makeForecast(WeatherModel.AEMET, 4, start) { h ->
                ForecastPoint(epochMillis = start + h * hourMs, temperatureC = 14.0, precipitationMm = 0.0)
            },
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 24, start) { h ->
                ForecastPoint(epochMillis = start + h * hourMs, temperatureC = 14.0, precipitationMm = if (h in 12..17) 2.0 else 0.0)
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 24, start) { h ->
                ForecastPoint(epochMillis = start + h * hourMs, temperatureC = 14.0, precipitationMm = if (h in 12..17) 3.0 else 0.0)
            },
        )
        val truncComp = ConsensusEngine.compute(lisbon, truncatedForecasts, truncatedForecasts.keys, nowMillis = start)
        val truncTotals = truncComp.rainTimeline?.totals24h!!
        assertEquals(12.0, truncTotals.minTotalMm, 1e-6)
        assertEquals(18.0, truncTotals.maxTotalMm, 1e-6)
        assertEquals(2, truncTotals.modelCount)
    }

    @Test
    fun `hourly isDaylight evaluates at hour midpoint and dailyOutlook spans 23h spring-forward and 25h fall-back cleanly`() {
        // Sunrise in Lisbon on 2026-06-21 is ~05:12 UTC -> hour 05:00..06:00 has midpoint 05:30 UTC (daylight!),
        // whereas 05:00 UTC start was still before sunrise!
        val dawnUtc = utcMidnight(2026, 6, 21) + 4 * hourMs // 04:00 UTC
        val dawnForecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 4, dawnUtc) { h ->
                ForecastPoint(epochMillis = dawnUtc + h * hourMs, temperatureC = 18.0, precipitationMm = 0.0)
            },
        )
        val dawnComp = ConsensusEngine.compute(lisbon, dawnForecasts, dawnForecasts.keys, nowMillis = dawnUtc)
        assertFalse(dawnComp.hourly[0].isDaylight) // 04:30 UTC -> before 05:12 sunrise
        assertTrue(dawnComp.hourly[1].isDaylight)  // 05:30 UTC midpoint -> after 05:12 sunrise

        // Europe/Madrid 2026-10-25 fall-back (25h day) in ConsensusEngine.compute
        val madridTz = TimeZone.getTimeZone("Europe/Madrid")
        val madrid = City(id = "madrid", name = "Madrid", country = "Spain", latitude = 40.42, longitude = -3.70, timeZoneId = "Europe/Madrid")
        val madridFallStart = java.util.Calendar.getInstance(madridTz).apply {
            clear()
            set(2026, 9, 25, 0, 0, 0)
        }.timeInMillis
        val madridForecasts = listOf(WeatherModel.ECMWF, WeatherModel.GFS).associateWith { model ->
            makeForecast(model, 55, madridFallStart) { h ->
                ForecastPoint(epochMillis = madridFallStart + h * hourMs, temperatureC = 16.0, precipitationMm = 0.0)
            }
        }
        val madridComp = ConsensusEngine.compute(madrid, madridForecasts, madridForecasts.keys, nowMillis = madridFallStart)
        assertEquals(25, madridComp.days[0].sparkline.size)
        assertEquals(25L * hourMs, madridComp.days[0].endMillis - madridComp.days[0].startMillis)
        assertEquals(24, madridComp.days[1].sparkline.size)
    }

    @Test
    fun `compute rejects negative humidity, cloud cover, precip probability, and out-of-range pressure instead of clamping to zero`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to ModelForecast(
                model = WeatherModel.ECMWF,
                fetchedAtMillis = summerMorningUtc,
                points = listOf(
                    ForecastPoint(
                        epochMillis = summerMorningUtc,
                        temperatureC = 20.0,
                        windSpeedMs = -5.0,
                        windGustsMs = -8.0,
                        precipitationMm = -2.0,
                        precipitationProbabilityPct = -15.0,
                        cloudCoverPct = -25.0,
                        humidityPct = -10.0,
                        pressureHpa = 50.0,
                        uvIndex = -3.0,
                    ),
                ),
            ),
        )
        val comp = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF),
            nowMillis = summerMorningUtc,
        )
        assertEquals(1, comp.hourly.size)
        val h0 = comp.hourly[0]
        assertEquals(20.0, h0.temperatureC?.median)
        assertNull(h0.windSpeedMs)
        assertNull(h0.windGustsMs)
        assertNull(h0.precipitationMm)
        assertNull(h0.precipitationProbabilityPct, "Corrupt negative precip prob must be rejected, not coerced to 0%")
        assertNull(h0.cloudCoverPct, "Corrupt negative cloud cover must be rejected, not coerced to 0%")
        assertNull(h0.humidityPct, "Corrupt negative humidity must be rejected, not coerced to 0%")
        assertNull(h0.pressureHpa, "Out-of-range pressure 50 hPa must be rejected")
        assertNull(h0.uvIndex)
    }

    @Test
    fun `Android-macOS consensus parity enforces pressure bounds, nighttime UV clamp, mid-week weighted fallback, and confidence tiers`() {
        // 1. Pressure sanity bounds (800..1100 hPa) drop corrupt pressure outliers; nighttime UV clamps to 0.0
        val midnightUtc = 1_782_000_000_000L // 2026-06-21T00:00:00Z (night in Lisbon)
        val nightForecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 12, startMillis = midnightUtc) { h ->
                ForecastPoint(
                    epochMillis = midnightUtc + h * hourMs,
                    temperatureC = 16.0,
                    pressureHpa = 1014.0,
                    uvIndex = 3.5, // bogus nighttime UV must clamp to 0.0
                )
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 12, startMillis = midnightUtc) { h ->
                ForecastPoint(
                    epochMillis = midnightUtc + h * hourMs,
                    temperatureC = 18.0,
                    pressureHpa = if (h == 0) 450.0 else 1016.0, // corrupt <800 hPa ignored
                    uvIndex = 2.0,
                )
            },
        )
        val nightComp = ConsensusEngine.compute(lisbon, nightForecasts, nightForecasts.keys, nowMillis = midnightUtc)
        assertEquals(1014.0, nightComp.hourly[0].pressureHpa!!, 1e-6)
        assertEquals(0.0, nightComp.hourly[0].uvIndex!!, 1e-6)

        // 2. Mid-week dropoff: 2 ranked models (ECMWF, MET_NORWAY) contribute at h=0, but MET_NORWAY drops off at h=5
        //    leaving 1 ranked (ECMWF) + 2 unranked (GFS, ICON) -> h=0 uses weighted mean, h=5 falls back cleanly to unweighted median!
        val mixedHorizonForecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 8) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 24.0, precipitationMm = 0.0)
            },
            WeatherModel.MET_NORWAY to makeForecast(WeatherModel.MET_NORWAY, 3) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 20.0, precipitationMm = 0.0)
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 8) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 14.0, precipitationMm = 0.0)
            },
            WeatherModel.ICON to makeForecast(WeatherModel.ICON, 8) { h ->
                ForecastPoint(epochMillis = summerMorningUtc + h * hourMs, temperatureC = 15.0, precipitationMm = 0.0)
            },
        )
        val weights = mapOf(
            WeatherModel.ECMWF to 2.5,
            WeatherModel.MET_NORWAY to 1.5,
        )
        val weightedComp = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = mixedHorizonForecasts,
            enabledModels = mixedHorizonForecasts.keys,
            nowMillis = summerMorningUtc,
            modelWeights = weights,
        )
        assertTrue(weightedComp.isAccuracyWeighted)
        // Hour 0 has 2 ranked models -> weighted mean with unranked weight 0.5: (24*2.5 + 20*1.5 + 14*0.5 + 15*0.5) / 5.0 = 20.9
        assertEquals(20.9, weightedComp.hourly[0].temperatureC?.median!!, 1e-6)
        assertEquals(17.5, weightedComp.hourly[0].temperatureC?.unweightedMedian!!, 1e-6)
        // Hour 5 has only 1 ranked model -> falls back to outlier-resistant unweighted median of (14, 15, 24) = 15.0
        assertEquals(15.0, weightedComp.hourly[5].temperatureC?.median!!, 1e-6)
        assertNull(weightedComp.hourly[5].temperatureC?.unweightedMedian)
    }

    @Test
    fun `biggestSplit, modelDelta, pressureHistory48h, and effectiveRainMm ignore out-of-range values identically to compute`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to makeForecast(WeatherModel.ECMWF, 2) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = -999.0,
                    windSpeedMs = -5.0,
                    precipitationMm = -2.0,
                    cloudCoverPct = -20.0,
                    humidityPct = -10.0,
                    pressureHpa = 50.0,
                )
            },
            WeatherModel.GFS to makeForecast(WeatherModel.GFS, 2) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 15.0,
                    windSpeedMs = 10.0,
                    precipitationMm = 1.0,
                    cloudCoverPct = 40.0,
                    humidityPct = 40.0,
                    pressureHpa = 1010.0 + h * 2.0,
                )
            },
            WeatherModel.ICON to makeForecast(WeatherModel.ICON, 2) { h ->
                ForecastPoint(
                    epochMillis = summerMorningUtc + h * hourMs,
                    temperatureC = 20.0,
                    windSpeedMs = 14.0,
                    precipitationMm = 3.0,
                    cloudCoverPct = 140.0,
                    humidityPct = 135.0,
                    pressureHpa = 1014.0 + h * 2.0,
                )
            },
        )
        val comp = ConsensusEngine.compute(lisbon, forecasts, forecasts.keys, nowMillis = summerMorningUtc)
        val h0 = comp.hourly[0]

        // Corrupt negative precipitation must NOT count as a dry reporting model.
        assertEquals(2, h0.rainReportingModelCount)
        assertNull(ForecastPoint(epochMillis = summerMorningUtc, precipitationMm = -5.0).effectiveRainMm)

        for (metric in MetricKind.entries) {
            val env = h0.envelopeFor(metric)
            val split = ConsensusEngine.biggestSplit(comp, metric)
            assertNotNull(env)
            assertNotNull(split)
            assertEquals(WeatherModel.GFS, split!!.lowestModel)
            assertEquals(WeatherModel.ICON, split.highestModel)
            assertEquals(env!!.min, split.lowestValue, 1e-6)
            assertEquals(env.max, split.highestValue, 1e-6)
            assertEquals(env.spread, split.spread, 1e-6)
            assertNull(ConsensusEngine.modelDeltaAgainstConsensus(h0, WeatherModel.ECMWF, metric))
        }
        assertEquals(100.0, ConsensusEngine.biggestSplit(comp, MetricKind.HUMIDITY)!!.highestValue, 1e-6)
        assertEquals(100.0, ConsensusEngine.biggestSplit(comp, MetricKind.CLOUDS)!!.highestValue, 1e-6)

        val pressureHist = ConsensusEngine.pressureHistory48h(comp.hourly)
        assertNotNull(pressureHist)
        assertEquals(1010.0, pressureHist!!.minHpa, 1e-6)
        assertEquals(1016.0, pressureHist.maxHpa, 1e-6)
        assertEquals(2, pressureHist.points[0].modelCount)

        // Pre-interpolation sanitization: sentinel 100°C at t=0 with 20°C at t=3h must NOT synthesize 46.7°C at t=2h.
        val rawPts = listOf(
            ForecastPoint(epochMillis = summerMorningUtc, temperatureC = 100.0, windSpeedMs = 5.0),
            ForecastPoint(epochMillis = summerMorningUtc + 3 * hourMs, temperatureC = 20.0, windSpeedMs = 5.0),
        )
        val grid = LongArray(4) { h -> summerMorningUtc + h * hourMs }
        val aligned = ForecastAligner.align(rawPts, grid)
        assertNull(aligned[0]?.temperatureC)
        assertNull(aligned[2]?.temperatureC)
        assertEquals(20.0, aligned[3]?.temperatureC!!, 1e-6)
    }

    private fun utcMidnight(year: Int, month: Int, day: Int): Long {
        return java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month - 1, day, 0, 0, 0)
        }.timeInMillis
    }

    private fun makeDayHour(
        offset: Int,
        rainMm: Double = 0.0,
        rainyCount: Int = 0,
        clouds: Double = 20.0,
    ): HourlyConsensus = HourlyConsensus(
        epochMillis = summerMorningUtc + offset * hourMs,
        isDaylight = true,
        temperatureC = MetricEnvelope(20.0, 19.5, 20.5, 1.0, 3),
        windSpeedMs = MetricEnvelope(3.0, 2.5, 3.5, 1.0, 3),
        windGustsMs = MetricEnvelope(5.0, 4.5, 5.5, 1.0, 3),
        precipitationMm = MetricEnvelope(rainMm, rainMm, rainMm, 0.0, 3),
        cloudCoverPct = MetricEnvelope(clouds, clouds, clouds, 0.0, 3),
        rainyModelCount = rainyCount,
        rainReportingModelCount = 3,
        agreement = AgreementLevel.HIGH,
    )

    @Test
    fun `rainApproachingNowcast handles stale cache with live radar and future grid start`() {
        val rainyHourly = listOf(
            makeDayHour(offset = 0, rainMm = 4.0, rainyCount = 3),
            makeDayHour(offset = 1, rainMm = 0.0, rainyCount = 0),
        )
        // Stale cache (now is 6h after grid start) + live radar arriving in 20 min
        val staleNow = summerMorningUtc + 6 * hourMs
        val radarOnly = ConsensusEngine.rainApproachingNowcast(
            hourly = rainyHourly,
            nowMillis = staleNow,
            radarStartMillis = staleNow + 20 * 60_000L,
            radarPeakRateMmH = 3.0,
        )
        assertNotNull(radarOnly, "stale rainy hour[0] must not suppress live radar nowcast")

        // Future grid start (now is 30 min before rainy hour[0])
        val futureNow = summerMorningUtc - 30 * 60_000L
        val futureModel = ConsensusEngine.rainApproachingNowcast(
            hourly = rainyHourly,
            nowMillis = futureNow,
        )
        assertNotNull(futureModel, "future rainy hour[0] 30m ahead must emit model nowcast")
    }

    @Test
    fun `detectDivergenceAlert formats requested units and 12h clock and skips already-ended hours`() {
        val base = summerMorningUtc // 2026-06-21 10:00 UTC (daytime in Lisbon)
        val fEcmwf = makeForecast(WeatherModel.ECMWF, 4, startMillis = base) { h ->
            ForecastPoint(
                epochMillis = base + h * hourMs,
                temperatureC = if (h == 0) 30.0 else 20.0,
                precipitationMm = 0.0,
                windGustsMs = 4.0,
            )
        }
        val fGfs = makeForecast(WeatherModel.GFS, 4, startMillis = base) { h ->
            ForecastPoint(
                epochMillis = base + h * hourMs,
                temperatureC = if (h == 0) 20.0 else 20.0,
                precipitationMm = 0.0,
                windGustsMs = 4.0,
            )
        }
        val comp = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = mapOf(WeatherModel.ECMWF to fEcmwf, WeatherModel.GFS to fGfs),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = base,
        )
        // Imperial + 12h clock at base -> formats °F and AM/PM
        val imperialMsg = ConsensusEngine.detectDivergenceAlert(
            comparison = comp,
            tempUnit = io.github.brunoalumn.skysplit.core.model.TempUnit.FAHRENHEIT,
            windUnit = io.github.brunoalumn.skysplit.core.model.WindUnit.MPH,
            precipUnit = io.github.brunoalumn.skysplit.core.model.PrecipUnit.INCHES,
            clockFormat = io.github.brunoalumn.skysplit.core.model.ClockFormat.H12,
            nowMillis = base,
            locale = java.util.Locale.US,
        )
        assertNotNull(imperialMsg)
        assertTrue(imperialMsg!!.contains("86°"), "Expected Fahrenheit 86° in: $imperialMsg")
        assertTrue(imperialMsg.contains("68°"), "Expected Fahrenheit 68° in: $imperialMsg")
        assertTrue(imperialMsg.contains("AM") || imperialMsg.contains("PM"), "Expected 12h clock in: $imperialMsg")

        // Advancing nowMillis past hour 0's end skips the ended splitting hour -> returns null
        val afterEnded = ConsensusEngine.detectDivergenceAlert(
            comparison = comp,
            nowMillis = base + hourMs,
        )
        assertNull(afterEnded, "Already-ended splitting hour must be skipped when nowMillis is provided")
    }
}
