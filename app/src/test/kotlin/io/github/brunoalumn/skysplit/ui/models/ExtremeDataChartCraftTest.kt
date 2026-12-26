package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.ui.graphics.Color
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricEnvelope
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.ui.theme.DarkSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.LightSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.metricAccentColor
import io.github.brunoalumn.skysplit.ui.theme.thermalColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class ExtremeDataChartCraftTest {

    private val baseEpoch = 1_797_984_000_000L
    private val hourMs = ForecastAligner.HOUR_MILLIS

    @Test
    fun `computeChartScale handles extreme temperature spans flat series negative zero and NaN`() {
        // -40°C to +50°C extreme range stays tightly bounded with 4..7 crisp ticks
        val extremeC = computeChartScale(listOf(-40.0, 50.0), MetricKind.TEMP)
        assertTrue(extremeC.lower <= -40.0)
        assertTrue(extremeC.upper >= 50.0)
        assertTrue(extremeC.lower >= -80.0, "Expected tight lower bound, got ${extremeC.lower}")
        assertTrue(extremeC.upper <= 80.0, "Expected tight upper bound, got ${extremeC.upper}")
        assertTrue(extremeC.ticks.size in 4..7, "Expected 4..7 ticks, got ${extremeC.ticks}")
        assertEquals(0, extremeC.decimals)
        assertTrue(extremeC.ticks.none { it.toRawBits() == (-0.0).toRawBits() })

        // -40°F to 122°F extreme Fahrenheit range
        val extremeF = computeChartScale(listOf(-40.0, 122.0), MetricKind.TEMP)
        assertTrue(extremeF.lower <= -40.0)
        assertTrue(extremeF.upper >= 122.0)
        assertTrue(extremeF.ticks.size in 4..7, "Expected 4..7 ticks, got ${extremeF.ticks}")
        assertEquals(0, extremeF.decimals)

        // Flat zero-span series at -40°C and at -0.0°C
        val flatCold = computeChartScale(listOf(-40.0, -40.0, -40.0), MetricKind.TEMP)
        assertTrue(flatCold.lower < -40.0 && flatCold.upper > -40.0)
        assertTrue(flatCold.ticks.size in 3..7)

        val negZero = computeChartScale(listOf(-0.0, -0.0), MetricKind.TEMP)
        assertTrue(negZero.ticks.none { it.toRawBits() == (-0.0).toRawBits() })
        assertEquals("0", formatChartTick(-0.0, 0, Locale.US))
        assertEquals("0.0", formatChartTick(-0.0, 1, Locale.US))
        assertEquals("0.00", formatChartTick(-0.0, 2, Locale.US))
        assertEquals("--", formatChartTick(Double.NaN, 1, Locale.US))

        // All non-finite values fall back cleanly without NaN bounds
        val allNan = computeChartScale(listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY), MetricKind.TEMP)
        assertTrue(allNan.lower.isFinite() && allNan.upper.isFinite() && allNan.upper > allNan.lower)
        assertTrue(allNan.ticks.isNotEmpty())
    }

    @Test
    fun `computeChartScale handles hurricane winds and extreme 200mm deluge in metric and imperial`() {
        // 180 km/h hurricane gusts
        val hurricaneKmh = computeChartScale(listOf(45.0, 120.0, 180.0), MetricKind.WIND)
        assertEquals(0.0, hurricaneKmh.lower, 1e-9)
        assertTrue(hurricaneKmh.upper >= 180.0)
        assertTrue(hurricaneKmh.ticks.size in 4..7, "Got ${hurricaneKmh.ticks}")
        assertEquals(0, hurricaneKmh.decimals)

        // 95 mph hurricane gusts
        val hurricaneMph = computeChartScale(listOf(30.0, 95.0), MetricKind.WIND)
        assertEquals(0.0, hurricaneMph.lower, 1e-9)
        assertTrue(hurricaneMph.upper >= 95.0)
        assertTrue(hurricaneMph.ticks.size in 4..7, "Got ${hurricaneMph.ticks}")

        // 42 m/s typhoon sustained wind
        val typhoonMs = computeChartScale(listOf(15.0, 42.0), MetricKind.WIND)
        assertEquals(0.0, typhoonMs.lower, 1e-9)
        assertTrue(typhoonMs.upper >= 42.0)
        assertTrue(typhoonMs.ticks.size in 4..7, "Got ${typhoonMs.ticks}")

        // 0 mm completely dry vs 200 mm extreme deluge
        val dryMm = computeChartScale(listOf(0.0, 0.0), MetricKind.RAIN, PrecipUnit.MM)
        assertEquals(0.0, dryMm.lower, 1e-9)
        assertTrue(dryMm.upper >= 1.0 && dryMm.upper <= 2.0)

        val delugeMm = computeChartScale(listOf(0.0, 85.0, 200.0), MetricKind.RAIN, PrecipUnit.MM)
        assertEquals(0.0, delugeMm.lower, 1e-9)
        assertTrue(delugeMm.upper >= 200.0)
        assertTrue(delugeMm.upper <= 300.0)
        assertTrue(delugeMm.ticks.size in 4..7, "Got ${delugeMm.ticks}")
        assertEquals(0, delugeMm.decimals)

        // 0.00 in dry vs 8.00 in deluge
        val dryIn = computeChartScale(listOf(0.0, 0.0), MetricKind.RAIN, PrecipUnit.INCHES)
        assertEquals(0.0, dryIn.lower, 1e-9)
        assertTrue(dryIn.upper <= 0.15)
        assertEquals(2, dryIn.decimals)

        val delugeIn = computeChartScale(listOf(0.0, 4.2, 8.0), MetricKind.RAIN, PrecipUnit.INCHES)
        assertEquals(0.0, delugeIn.lower, 1e-9)
        assertTrue(delugeIn.upper >= 8.0)
        assertTrue(delugeIn.ticks.size in 4..7, "Got ${delugeIn.ticks}")
    }

    @Test
    fun `formatMetricValue keeps inches dry threshold consistent with displayed 2-decimal precision`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val imperial = AppSettings(precipUnit = PrecipUnit.INCHES)
            // 0.06 mm = 0.00236 in -> rounds to 0.00 in, so must display "0 in" / "0" (not "0.00 in")
            assertEquals("0 in", formatMetricValue(0.06, MetricKind.RAIN, imperial, compact = false))
            assertEquals("0", formatMetricValue(0.06, MetricKind.RAIN, imperial, compact = true))
            // 0.20 mm = 0.00787 in -> rounds to 0.01 in
            assertEquals("0.01 in", formatMetricValue(0.20, MetricKind.RAIN, imperial, compact = false))
            assertEquals("0.01", formatMetricValue(0.20, MetricKind.RAIN, imperial, compact = true))
            // 200 mm = 7.874 in -> "7.9 in"
            assertEquals("7.9 in", formatMetricValue(200.0, MetricKind.RAIN, imperial, compact = false))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `segmentChartSeries breaks cleanly across NaN values multi-hour time gaps and isolates 1-point runs`() {
        // Contiguous with NaN interior gap and isolated single point
        val vals = doubleArrayOf(10.0, 11.0, Double.NaN, 14.0, Double.POSITIVE_INFINITY, 16.0, 17.0)
        val epochs = LongArray(vals.size) { baseEpoch + it * hourMs }
        assertEquals(listOf(0..1, 3..3, 5..6), segmentChartSeries(vals, epochs))

        // Multi-hour timestamp gap (3-hour jump between index 1 and 2)
        val gapVals = doubleArrayOf(10.0, 11.0, 14.0, 15.0)
        val gapEpochs = longArrayOf(baseEpoch, baseEpoch + hourMs, baseEpoch + 4 * hourMs, baseEpoch + 5 * hourMs)
        assertEquals(listOf(0..1, 2..3), segmentChartSeries(gapVals, gapEpochs))
        assertTrue(isChartTimeGap(baseEpoch, baseEpoch + 2 * hourMs))
        assertFalse(isChartTimeGap(baseEpoch, baseEpoch + hourMs))

        // 0-hour and 1-hour timelines
        assertEquals(emptyList<IntRange>(), segmentChartSeries(DoubleArray(0), LongArray(0)))
        assertEquals(listOf(0..0), segmentChartSeries(doubleArrayOf(22.0), longArrayOf(baseEpoch)))
    }

    @Test
    fun `chart geometry and scrubbing helpers clamp cleanly on 0-point 1-point and out-of-bounds x`() {
        assertNull(chartScrubIndexForX(100f, 40f, 300f, count = 0))
        assertNull(chartScrubIndexForX(Float.NaN, 40f, 300f, count = 10))
        assertEquals(0, chartScrubIndexForX(50f, 40f, 300f, count = 1))
        assertEquals(0, chartScrubIndexForX(-100f, 40f, 300f, count = 24))
        assertEquals(23, chartScrubIndexForX(9999f, 40f, 300f, count = 24))

        // Single-point chart centers horizontally inside plot
        assertEquals(170f, chartXForIndex(0, count = 1, plotLeft = 40f, plotWidth = 260f), 1e-4f)
        // Wide Y-axis is capped to 45% of canvas width
        assertEquals(135f, chartPlotLeftPx(yAxisWidthPx = 220f, canvasWidthPx = 300f), 1e-4f)
    }

    @Test
    fun `ShareCardRenderer buildPosterChartData handles 1-hour single-model deluge and NaN safely`() {
        val city = City(id = "t", name = "Test", latitude = 40.0, longitude = -3.0, timeZoneId = "UTC")
        val singleModel = listOf(WeatherModel.ECMWF)
        val pt = ForecastPoint(epochMillis = baseEpoch, temperatureC = -40.0, precipitationMm = 200.0)
        val hour = HourlyConsensus(
            epochMillis = baseEpoch,
            temperatureC = MetricEnvelope(-40.0, -40.0, -40.0, 0.0, count = 1),
            precipitationMm = MetricEnvelope(200.0, 200.0, 200.0, 0.0, count = 1),
            agreement = AgreementLevel.HIGH,
            modelValues = mapOf(WeatherModel.ECMWF to pt),
        )
        val comparison = ComparisonData(
            city = city,
            models = singleModel,
            forecasts = emptyMap(),
            hourly = listOf(hour),
            days = emptyList(),
            rainTimeline = null,
            biggestSplit = null,
            outdoorWindow = null,
            summaryHeadline = "",
            lastUpdatedMillis = baseEpoch,
        )

        val rainData = ShareCardRenderer.buildPosterChartData(
            comparison = comparison,
            metric = MetricKind.RAIN,
            selectedDayIndex = 0,
            settings = AppSettings(precipUnit = PrecipUnit.INCHES),
        )
        assertEquals(1, rainData.count)
        assertFalse(rainData.envValid[0], "Single-model fallback must not enable spread envelope band")
        assertEquals(200.0, rainData.maxRainMm, 1e-6)
        assertTrue(rainData.scale.upper >= 200.0 / 25.4)
        assertTrue(rainData.consensusMedian[0].isFinite())

        // NaN poisoning check
        val poisonedHour = HourlyConsensus(
            epochMillis = baseEpoch,
            temperatureC = MetricEnvelope(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NaN, count = 2),
            precipitationMm = MetricEnvelope(Double.NaN, Double.NaN, Double.NaN, Double.NaN, count = 2),
            agreement = AgreementLevel.LOW,
            modelValues = mapOf(
                WeatherModel.ECMWF to ForecastPoint(epochMillis = baseEpoch, temperatureC = Double.NaN),
            ),
        )
        val poisonedData = ShareCardRenderer.buildPosterChartData(
            comparison = comparison.copy(hourly = listOf(poisonedHour)),
            metric = MetricKind.TEMP,
            selectedDayIndex = 0,
            settings = AppSettings(),
        )
        assertFalse(poisonedData.envValid[0])
        assertTrue(poisonedData.consensusMedian[0].isNaN())
        assertEquals(0.0, poisonedData.maxRainMm, 1e-9)
        assertTrue(poisonedData.scale.lower.isFinite() && poisonedData.scale.upper.isFinite())
    }

    @Test
    fun `buildMatrixColumns filters NaN in 3h rain sums and wind directions cleanly`() {
        val models = listOf(WeatherModel.ECMWF, WeatherModel.GFS)
        val h0 = HourlyConsensus(
            epochMillis = baseEpoch,
            windSpeedMs = MetricEnvelope(45.0, 42.0, 48.0, 6.0, 2),
            windDirectionDeg = Double.NaN,
            precipitationMm = MetricEnvelope(10.0, 8.0, 12.0, 4.0, 2),
            agreement = AgreementLevel.MEDIUM,
            modelValues = mapOf(
                WeatherModel.ECMWF to ForecastPoint(baseEpoch, precipitationMm = 10.0, windSpeedMs = 45.0, windDirectionDeg = Double.NaN),
                WeatherModel.GFS to ForecastPoint(baseEpoch, precipitationMm = Double.NaN, windSpeedMs = 48.0, windDirectionDeg = 270.0),
            ),
        )
        val h1 = HourlyConsensus(
            epochMillis = baseEpoch + hourMs,
            precipitationMm = MetricEnvelope(Double.NaN, Double.NaN, Double.NaN, Double.NaN, 1),
            agreement = AgreementLevel.MEDIUM,
            modelValues = mapOf(
                WeatherModel.ECMWF to ForecastPoint(baseEpoch + hourMs, precipitationMm = Double.POSITIVE_INFINITY),
                WeatherModel.GFS to ForecastPoint(baseEpoch + hourMs, precipitationMm = 5.0),
            ),
        )
        val h2 = HourlyConsensus(
            epochMillis = baseEpoch + 2 * hourMs,
            precipitationMm = MetricEnvelope(15.0, 15.0, 15.0, 0.0, 2),
            agreement = AgreementLevel.HIGH,
            modelValues = mapOf(
                WeatherModel.ECMWF to ForecastPoint(baseEpoch + 2 * hourMs, precipitationMm = 15.0),
                WeatherModel.GFS to ForecastPoint(baseEpoch + 2 * hourMs, precipitationMm = 20.0),
            ),
        )
        val window = HourlyWindow(listOf(h0, h1, h2), startGlobalIndex = 0, isSingleDay = false)

        val rainCols = buildMatrixColumns(window, models, MetricKind.RAIN, stepHours = 3)
        assertEquals(1, rainCols.size)
        assertEquals(25.0, rainCols[0].consensusValue!!, 1e-6)
        assertEquals(25.0, rainCols[0].modelValues[WeatherModel.ECMWF]!!, 1e-6)
        assertEquals(25.0, rainCols[0].modelValues[WeatherModel.GFS]!!, 1e-6)

        val windCols = buildMatrixColumns(window, models, MetricKind.WIND, stepHours = 1)
        assertEquals(3, windCols.size)
        assertNull(windCols[0].consensusWindDir)
        assertNull(windCols[0].modelWindDirs[WeatherModel.ECMWF])
        assertEquals(270.0, windCols[0].modelWindDirs[WeatherModel.GFS]!!, 1e-6)

        // Empty window produces empty columns
        assertTrue(buildMatrixColumns(HourlyWindow(emptyList(), 0, false), models, MetricKind.TEMP, 1).isEmpty())
    }

    @Test
    fun `theme thermalColor and metricAccentColor survive NaN and distinguish extreme temperatures and hurricane winds`() {
        for (palette in listOf(LightSkysplitColors, DarkSkysplitColors)) {
            assertEquals(palette.softInk, palette.thermalColor(Double.NaN))
            assertEquals(palette.softInk, palette.thermalColor(Double.POSITIVE_INFINITY))
            assertEquals(Color.Transparent, palette.metricAccentColor(MetricKind.WIND, Double.NaN))
            assertEquals(Color.Transparent, palette.metricAccentColor(MetricKind.RAIN, Double.POSITIVE_INFINITY))
            assertEquals(Color.Transparent, palette.metricAccentColor(MetricKind.CLOUDS, Double.NaN))
            assertEquals(Color.Transparent, palette.metricAccentColor(MetricKind.HUMIDITY, Double.NEGATIVE_INFINITY))

            val arctic = palette.thermalColor(-40.0)
            val mild = palette.thermalColor(15.0)
            val desert = palette.thermalColor(50.0)
            assertNotEquals(arctic, mild)
            assertNotEquals(mild, desert)

            // Hurricane wind (45 m/s = 162 km/h) uses danger tint, calm wind uses windColor
            val hurricane = palette.metricAccentColor(MetricKind.WIND, 45.0)
            assertEquals(palette.danger.red, hurricane.red, 1e-4f)
            assertEquals(palette.danger.green, hurricane.green, 1e-4f)
            assertTrue(hurricane.alpha in 0.75f..1f)
        }
    }
}
