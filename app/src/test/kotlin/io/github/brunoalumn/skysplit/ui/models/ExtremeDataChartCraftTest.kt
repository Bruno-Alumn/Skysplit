package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricEnvelope
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.MoonPhaseInfo
import io.github.brunoalumn.skysplit.core.model.MoonPhaseKind
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureFrontMarker
import io.github.brunoalumn.skysplit.core.model.PressureHistory48h
import io.github.brunoalumn.skysplit.core.model.PressureHistoryPoint
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.RainTimelineRow
import io.github.brunoalumn.skysplit.core.model.SolarDay
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisoryKind
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.ui.theme.DarkSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.LightSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.metricAccentColor
import io.github.brunoalumn.skysplit.ui.theme.metricFillColor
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
            // 200 mm = 7.874 in -> "7.87 in" (matches Formatters.formatPrecipitation < 9.995 in -> 2 decimals)
            assertEquals("7.87 in", formatMetricValue(200.0, MetricKind.RAIN, imperial, compact = false))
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

    @Test
    fun `wind arrows point where the wind goes and stay centred in their cell`() {
        val center = androidx.compose.ui.geometry.Offset(50f, 20f)
        fun tip(fromDeg: Double) = windArrowOutline(fromDeg, center, size = 10f).first() - center
        fun assertTip(x: Float, y: Float, fromDeg: Double) {
            val tip = tip(fromDeg)
            assertEquals(x, tip.x, 1e-3f, "from $fromDeg")
            assertEquals(y, tip.y, 1e-3f, "from $fromDeg")
        }
        assertTip(0f, 5.5f, 0.0) // from the north: down
        assertTip(-5.5f, 0f, 90.0) // from the east: left
        assertTip(0f, -5.5f, 180.0) // from the south: up
        assertTip(5.5f, 0f, 270.0) // from the west: right
        assertTip(0f, 5.5f, 360.0)

        for (deg in 0..355 step 5) {
            val corners = windArrowOutline(deg.toDouble(), center, size = 10f)
            assertEquals(4, corners.size)
            assertTrue(corners.all { (it - center).getDistance() <= 6.1f }, "at $deg")
        }
    }

    @Test
    fun `ink stays legible on matrix fills, in a selected column too`() {
        val values = mapOf(
            MetricKind.TEMP to (-40..50 step 2).map { it.toDouble() },
            MetricKind.WIND to (0..60).map { it.toDouble() },
            MetricKind.RAIN to listOf(0.1, 1.0, 6.0, 40.0),
            MetricKind.CLOUDS to listOf(0.0, 50.0, 100.0),
            MetricKind.HUMIDITY to listOf(0.0, 50.0, 100.0),
        )
        for (palette in listOf(LightSkysplitColors, DarkSkysplitColors)) {
            for (background in listOf(palette.paper, palette.wash)) {
                for ((metric, samples) in values) {
                    for (value in samples) {
                        val fill = palette.metricFillColor(metric, value).compositeOver(background)
                        for (ink in listOf(palette.ink, palette.windArrowInk)) {
                            val (light, dark) = listOf(ink, fill).map { it.luminance() }.sortedDescending()
                            val ratio = (light + 0.05f) / (dark + 0.05f)
                            assertTrue(ratio >= 4.5f, "$metric $value: $ratio, dark ${palette.isDark}")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `chartPlotBounds scrub hit-test and label clamping stay consistent across LTR RTL and narrow 320px screens`() {
        for (isRtl in listOf(false, true)) {
            // Narrow screen (280px) with wide Y-axis (160px) stays positive & non-overlapping
            val bounds = chartPlotBounds(canvasWidthPx = 280f, yAxisWidthPx = 160f, trailingPadPx = 8f, isRtl = isRtl)
            assertTrue(bounds.plotWidth > 0f)
            assertTrue(bounds.plotLeft >= 0f && bounds.plotRight <= 280f)
            if (isRtl) {
                assertTrue(bounds.yAxisLeft >= bounds.plotRight)
                assertEquals(280f, bounds.yAxisRight, 1e-4f)
            } else {
                assertEquals(0f, bounds.yAxisLeft, 1e-4f)
                assertTrue(bounds.yAxisRight <= bounds.plotLeft)
            }

            // Every plotted index round-trips cleanly through chartScrubIndexForX without inverting direction
            val count = 24
            for (idx in 0 until count) {
                val x = chartXForIndex(idx, count, bounds.plotLeft, bounds.plotWidth, isRtl = isRtl)
                assertEquals(
                    idx,
                    chartScrubIndexForX(x, bounds.plotLeft, bounds.plotRight, count, isRtl = isRtl),
                    "Round-trip failed for idx=$idx isRtl=$isRtl",
                )
            }

            // Out-of-bounds drags clamp cleanly to endpoints without inverting
            val startX = if (isRtl) 9999f else -999f
            val endX = if (isRtl) -999f else 9999f
            assertEquals(0, chartScrubIndexForX(startX, bounds.plotLeft, bounds.plotRight, count, isRtl = isRtl))
            assertEquals(count - 1, chartScrubIndexForX(endX, bounds.plotLeft, bounds.plotRight, count, isRtl = isRtl))

            // 1-point chart always resolves to index 0 centered in plot
            val soloX = chartXForIndex(0, count = 1, plotLeft = bounds.plotLeft, plotWidth = bounds.plotWidth, isRtl = isRtl)
            assertEquals(bounds.plotLeft + bounds.plotWidth * 0.5f, soloX, 1e-4f)
            assertEquals(0, chartScrubIndexForX(soloX, bounds.plotLeft, bounds.plotRight, count = 1, isRtl = isRtl))
        }

        // Wide label on narrow screen never clips right edge even when wider than plot area
        val clampedWide = clampCanvasLabelLeftPx(
            desiredLeftPx = 250f,
            labelWidthPx = 90f,
            preferredMinX = 120f,
            preferredMaxX = 272f,
            canvasWidthPx = 280f,
        )
        assertTrue(clampedWide >= 0f)
        assertTrue(clampedWide + 90f <= 280f, "Label overflowed right edge: left=$clampedWide")

        // Rain strip & hourly matrix RTL/LTR tap round-trips
        for (isRtl in listOf(false, true)) {
            for (h in 0 until 24) {
                val cellLeft = rainStripCellLeftPx(h, 24, 240f, isRtl)
                val centerX = cellLeft + 5f
                assertEquals(h, rainStripHourForX(centerX, 240f, 24, isRtl))
            }
            assertNull(rainStripHourForX(Float.NaN, 240f, 24, isRtl))
            assertNull(rainStripHourForX(10f, 0f, 24, isRtl))

            for (c in 0 until 16) {
                val colLeft = matrixColumnLeftPx(c, 16, 48f, isRtl)
                assertEquals(c, matrixColumnIndexForX(colLeft + 24f, 16, 48f, isRtl))
            }
            assertNull(matrixColumnIndexForX(Float.NaN, 16, 48f, isRtl))
            assertNull(matrixColumnIndexForX(10f, 0, 48f, isRtl))
        }
    }

    @Test
    fun `TalkBack summaries describe chart trends peaks dry or wet rain advisories and pressure fronts concisely`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val settings = AppSettings(tempUnit = TempUnit.CELSIUS, windUnit = WindUnit.KMH, precipUnit = PrecipUnit.MM)

            // 1. MultiModelChart: empty, rising temp with spread, dry rain, deluge rain
            val emptyWindow = HourlyWindow(emptyList(), 0, isSingleDay = false)
            assertTrue(
                buildMultiModelChartA11ySummary(emptyWindow, 4, MetricKind.TEMP, settings, "UTC", true)
                    .contains("no data", ignoreCase = true),
            )

            val risingHours = (0 until 6).map { i ->
                val temp = 10.0 + i * 2.0
                HourlyConsensus(
                    epochMillis = baseEpoch + i * hourMs,
                    temperatureC = MetricEnvelope(temp, temp - 1.5, temp + 1.5, 3.0, count = 3),
                    precipitationMm = MetricEnvelope(0.0, 0.0, 0.0, 0.0, count = 3),
                    agreement = AgreementLevel.MEDIUM,
                    modelValues = emptyMap(),
                )
            }
            val risingWindow = HourlyWindow(risingHours, 0, isSingleDay = false)
            val tempSummary = buildMultiModelChartA11ySummary(risingWindow, 3, MetricKind.TEMP, settings, "UTC", true)
            assertTrue(tempSummary.contains("rising", ignoreCase = true), "Expected rising trend: $tempSummary")
            assertTrue(tempSummary.contains("peak", ignoreCase = true), "Expected peak timing: $tempSummary")
            assertTrue(tempSummary.contains("spread", ignoreCase = true), "Expected spread note: $tempSummary")

            val dryRainSummary = buildMultiModelChartA11ySummary(risingWindow, 3, MetricKind.RAIN, settings, "UTC", true)
            assertTrue(dryRainSummary.contains("dry", ignoreCase = true), "Expected dry summary: $dryRainSummary")

            val delugeHours = listOf(
                HourlyConsensus(
                    epochMillis = baseEpoch,
                    precipitationMm = MetricEnvelope(0.0, 0.0, 0.0, 0.0, count = 2),
                    agreement = AgreementLevel.HIGH,
                    modelValues = emptyMap(),
                ),
                HourlyConsensus(
                    epochMillis = baseEpoch + hourMs,
                    precipitationMm = MetricEnvelope(200.0, 180.0, 220.0, 40.0, count = 2),
                    agreement = AgreementLevel.LOW,
                    modelValues = emptyMap(),
                ),
            )
            val delugeSummary = buildMultiModelChartA11ySummary(HourlyWindow(delugeHours, 0, false), 2, MetricKind.RAIN, settings, "UTC", true)
            assertTrue(delugeSummary.contains("200 mm"), "Expected deluge peak: $delugeSummary")

            // 2. RainTimelineSection summaries
            val wetRow = RainTimelineRow(
                model = WeatherModel.ECMWF,
                hourlyAmountsMm = listOf(0.0, 1.5, 4.2, 0.0),
                isRainy = true,
            )
            val wetSummary = buildRainTimelineRowA11ySummary(wetRow, baseEpoch, 4, "UTC", true, PrecipUnit.MM)
            assertTrue(wetSummary.contains("ECMWF") && wetSummary.contains("peak 4.2 mm/h"), "Got: $wetSummary")
            val dryRowSummary = buildRainDryRowA11ySummary(4, "")
            assertTrue(dryRowSummary.contains("Rain timeline") && dryRowSummary.contains("4 models dry"), "Got: $dryRowSummary")

            // 3. SevereAdvisoryStrip summary includes severity + source + expiry + extra count
            val advisories = listOf(
                WeatherAdvisory(
                    id = "nws-1",
                    kind = WeatherAdvisoryKind.OFFICIAL,
                    severity = WeatherAdvisorySeverity.EXTREME,
                    title = "High Wind Warning",
                    summary = "Gusts up to 120 km/h",
                    source = "NWS",
                    isOfficial = true,
                    expiresMillis = baseEpoch + 6 * hourMs,
                ),
                WeatherAdvisory(
                    id = "c-2",
                    kind = WeatherAdvisoryKind.HEAVY_RAIN,
                    severity = WeatherAdvisorySeverity.MODERATE,
                    title = "Heavy Rain",
                    summary = "Up to 45 mm",
                    source = "Consensus",
                    isOfficial = false,
                ),
            )
            val advSummary = buildSevereAdvisoryA11ySummary(advisories, "UTC", true)
            assertTrue(advSummary.contains("Extreme official warning from NWS"), "Got: $advSummary")
            assertTrue(advSummary.contains("High Wind Warning"), "Got: $advSummary")
            assertTrue(advSummary.contains("Until"), "Expected expiry timing: $advSummary")
            assertTrue(advSummary.contains("1 more advisory"), "Expected extra count: $advSummary")

            // 4. AtmosphereSolarSection solar & pressure summaries
            val solar = SolarDay(
                referenceMillis = baseEpoch + 6 * hourMs,
                dayStartMillis = baseEpoch,
                dayEndMillis = baseEpoch + 24 * hourMs,
                sunriseMillis = baseEpoch + 7 * hourMs,
                sunsetMillis = baseEpoch + 17 * hourMs,
                solarNoonMillis = baseEpoch + 12 * hourMs,
                daylightDurationMinutes = 600,
                remainingDaylightMinutes = 300,
                minutesUntilSunrise = null,
                currentElevationDeg = 20.0,
                maxElevationDeg = 35.0,
                isPolarDay = false,
                isPolarNight = false,
            )
            val moon = MoonPhaseInfo(phaseFraction = 0.5, illumination = 1.0, illuminationPct = 100, ageDays = 14.8, kind = MoonPhaseKind.FULL_MOON)
            val solarSummary = buildSolarArcA11ySummary(solar, moon, "UTC", true)
            assertTrue(solarSummary.contains("Sunrise") && solarSummary.contains("Full moon") && solarSummary.contains("100%"), "Got: $solarSummary")

            val pressureHistory = PressureHistory48h(
                points = listOf(
                    PressureHistoryPoint(0, baseEpoch, 1020.0, 1019.0, 1021.0, modelCount = 3),
                    PressureHistoryPoint(6, baseEpoch + 6 * hourMs, 1008.0, 1006.0, 1010.0, modelCount = 3),
                ),
                minHpa = 1008.0,
                maxHpa = 1020.0,
                netChangeHpa = -12.0,
                frontMarkers = listOf(
                    PressureFrontMarker(
                        hourIndex = 6,
                        epochMillis = baseEpoch + 6 * hourMs,
                        pressureHpa = 1008.0,
                        dropHpa = -12.0,
                        windowHours = 6,
                        isSevere = true,
                        label = "Storm front",
                    ),
                ),
            )
            val pressureSummary = buildPressureChartA11ySummary(pressureHistory, PressureUnit.HPA, "UTC", true)
            assertTrue(pressureSummary.contains("falling"), "Expected falling trend: $pressureSummary")
            assertTrue(pressureSummary.contains("Storm front"), "Expected storm front detail: $pressureSummary")
            assertFalse(pressureSummary.endsWith(" "), "No trailing whitespace expected")

            // 5. ConsensusHero, InsightsSection, AccuracyTab spoken TalkBack clarity (zero raw symbols/abbreviations)
            val heroHighLow = buildHeroHighLowA11ySummary(
                highTempC = 22.0,
                lowTempC = 11.0,
                currentTempEnv = MetricEnvelope(18.0, 17.0, 19.0, 2.0, count = 4),
                gustsMs = 10.0,
                settings = settings,
            )
            assertTrue(heroHighLow.contains("High 22°") && heroHighLow.contains("low 11°"), "Got: $heroHighLow")
            assertTrue(heroHighLow.contains("ranging from") && heroHighLow.contains("Gusts"), "Got: $heroHighLow")
            assertFalse(heroHighLow.contains("·") || heroHighLow.contains("H 22"), "Raw punctuation leaked: $heroHighLow")

            val agreementSpoken = buildAgreementBadgeA11ySummary(AgreementLevel.HIGH, "±0.8°")
            assertTrue(agreementSpoken.contains("High agreement") && agreementSpoken.contains("±0.8°"), "Got: $agreementSpoken")
            assertFalse(agreementSpoken.contains("·"), "Got: $agreementSpoken")

            val dryRainBadge = buildRainOutlookBadgeA11ySummary(1, 6, null, false, "UTC", true)
            assertEquals("5 of 6 models dry for 12 hours", dryRainBadge)
            val wetRainBadge = buildRainOutlookBadgeA11ySummary(4, 6, baseEpoch + 3 * hourMs, false, "UTC", true)
            assertTrue(wetRainBadge.contains("4 of 6 models see rain around"), "Got: $wetRainBadge")
            assertFalse(wetRainBadge.contains("/") || wetRainBadge.contains("·"), "Got: $wetRainBadge")

            val splitSpoken = buildBiggestSplitA11ySummary(
                eyebrow = "Biggest split",
                split = io.github.brunoalumn.skysplit.core.model.BiggestSplit(
                    epochMillis = baseEpoch + 3 * hourMs,
                    metric = MetricKind.TEMP,
                    highestModel = WeatherModel.ECMWF,
                    highestValue = 22.0,
                    lowestModel = WeatherModel.GFS,
                    lowestValue = 17.5,
                    spread = 4.5,
                ),
                metric = MetricKind.TEMP,
                settings = settings,
                timeZoneId = "UTC",
                use24Hour = true,
            )
            assertTrue(splitSpoken.contains("versus") && splitSpoken.contains("spread"), "Got: $splitSpoken")
            assertFalse(splitSpoken.contains(" vs ") || splitSpoken.contains("·"), "Got: $splitSpoken")

            val windowSpoken = buildOutdoorWindowA11ySummary(
                eyebrow = "Best outdoor window",
                window = io.github.brunoalumn.skysplit.core.model.OutdoorWindow(
                    startMillis = baseEpoch + 10 * hourMs,
                    endMillis = baseEpoch + 14 * hourMs,
                    agreement = AgreementLevel.HIGH,
                    preset = io.github.brunoalumn.skysplit.core.model.OutdoorPreset.RUNNING,
                    summary = "",
                ),
                preset = io.github.brunoalumn.skysplit.core.model.OutdoorPreset.RUNNING,
                timeZoneId = "UTC",
                use24Hour = true,
            )
            assertTrue(windowSpoken.contains("4 hours") && windowSpoken.contains("High agreement"), "Got: $windowSpoken")
            assertFalse(windowSpoken.contains("·") || windowSpoken.contains("–"), "Got: $windowSpoken")

            assertEquals("northwest", compassDirectionSpoken(315.0))
            assertEquals("northeast", compassDirectionSpoken(45.0))
            assertEquals("", compassDirectionSpoken(Double.NaN))

            // 6. AccuracyTab spoken row clarity + RTL sparkline coordinate mirroring
            val accRowSpoken = io.github.brunoalumn.skysplit.ui.accuracy.buildAccuracyRowA11ySummary(
                rank = 1,
                score = io.github.brunoalumn.skysplit.core.model.ModelAccuracyScore(
                    model = WeatherModel.ECMWF,
                    overallScore = 91.0,
                    temperatureScore = 93.0,
                    temperatureMaeC = 1.1,
                    rainHitRatePct = 85.0,
                    windMaeMs = 1.5,
                    sampleCount = 14,
                    rank = 1,
                ),
                selectedMetric = io.github.brunoalumn.skysplit.core.model.AccuracyMetric.OVERALL,
                settings = settings,
            )
            assertTrue(accRowSpoken.contains("Rank 1, ${WeatherModel.ECMWF.displayName}, score 91 out of 100"), "Got: $accRowSpoken")
            assertTrue(accRowSpoken.contains("Temperature mean error"), "Got: $accRowSpoken")
            assertFalse(accRowSpoken.contains("MAE") || accRowSpoken.contains("·"), "Got: $accRowSpoken")

            val ltrStart = io.github.brunoalumn.skysplit.ui.accuracy.accuracySparklineXForDay(10, 10, 5, 4f, 100f, isRtl = false)
            val ltrEnd = io.github.brunoalumn.skysplit.ui.accuracy.accuracySparklineXForDay(15, 10, 5, 4f, 100f, isRtl = false)
            val rtlStart = io.github.brunoalumn.skysplit.ui.accuracy.accuracySparklineXForDay(10, 10, 5, 4f, 100f, isRtl = true)
            val rtlEnd = io.github.brunoalumn.skysplit.ui.accuracy.accuracySparklineXForDay(15, 10, 5, 4f, 100f, isRtl = true)
            assertEquals(4f, ltrStart, 1e-4f)
            assertEquals(104f, ltrEnd, 1e-4f)
            assertEquals(104f, rtlStart, 1e-4f)
            assertEquals(4f, rtlEnd, 1e-4f)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `computeChartScale handles extreme magnitudes above Int MAX_VALUE without integer-rounding overflow`() {
        val huge = computeChartScale(listOf(0.0, 1.0e12), MetricKind.TEMP)
        assertTrue(huge.lower.isFinite() && huge.upper.isFinite() && huge.upper >= 1.0e12)
        assertEquals(0, huge.decimals, "Integer step above Int.MAX_VALUE must not overflow roundToInt() into decimals=2")
        assertTrue(huge.ticks.size in 2..8)
    }

    @Test
    fun `tiny-height and ultra-narrow chart and rain capsule layouts never crash or return invalid bounds`() {
        // Zero and tiny heights return null instead of pushing plotBottom below canvasHeight
        assertNull(computeChartVerticalLayout(canvasHeightPx = 0f, topPadPx = 18f, bottomPadPx = 36f))
        assertNull(computeChartVerticalLayout(canvasHeightPx = 40f, topPadPx = 18f, bottomPadPx = 36f))
        assertNull(computeChartVerticalLayout(canvasHeightPx = Float.NaN, topPadPx = 18f, bottomPadPx = 36f))
        val validLayout = computeChartVerticalLayout(canvasHeightPx = 200f, topPadPx = 18f, bottomPadPx = 36f)
        assertEquals(18f to 164f, validLayout)

        // Ultra-narrow split-screen rain column (2.8px wide) & tiny height (6px) never throw coerceIn IAE
        val narrowCapsule = computeRainCapsuleMetrics(
            colWidthPx = 2.8f,
            canvasHeightPx = 6f,
            gapPx = 0.7f,
            verticalPadPx = 2.4f,
            minDropHPx = 12f,
            minDropWPx = 7.5f,
            mm = 3.0,
        )
        assertTrue(narrowCapsule != null)
        assertTrue(narrowCapsule!!.widthPx > 0f && narrowCapsule.widthPx <= 2.8f)
        assertTrue(narrowCapsule.heightPx > 0f && narrowCapsule.heightPx <= 6f)

        // Flat-zero precipitation and zero-size canvases return null cleanly
        assertNull(computeRainCapsuleMetrics(colWidthPx = 12f, canvasHeightPx = 22f, gapPx = 1f, verticalPadPx = 4f, minDropHPx = 4f, minDropWPx = 2.5f, mm = 0.0))
        assertNull(computeRainCapsuleMetrics(colWidthPx = 0f, canvasHeightPx = 22f, gapPx = 1f, verticalPadPx = 4f, minDropHPx = 4f, minDropWPx = 2.5f, mm = 5.0))
        assertNull(computeRainCapsuleMetrics(colWidthPx = 12f, canvasHeightPx = 0f, gapPx = 1f, verticalPadPx = 4f, minDropHPx = 4f, minDropWPx = 2.5f, mm = 5.0))
    }

    @Test
    fun `AccuracyTab ranking places rankable metric models first, never fabricates ranks under 6 checks, and uses metric check counts for leader`() {
        // Model A has overall rank=1 (20 temp checks) but ONLY 3 rain checks (not rankable on RAIN!)
        val ecmwf = io.github.brunoalumn.skysplit.core.model.ModelAccuracyScore(
            model = WeatherModel.ECMWF,
            rank = 1,
            overallScore = 92.0,
            temperatureScore = 94.0,
            rainScore = 99.0, // High preliminary score on only 3 rain checks
            sampleCount = 20,
            temperatureSampleCount = 20,
            rainSampleCount = 3,
        )
        // Model B has overall rank=2, 14 rain checks, score 86 -> should be #1 on RAIN
        val gfs = io.github.brunoalumn.skysplit.core.model.ModelAccuracyScore(
            model = WeatherModel.GFS,
            rank = 2,
            overallScore = 84.0,
            temperatureScore = 82.0,
            rainScore = 86.0,
            sampleCount = 20,
            temperatureSampleCount = 20,
            rainSampleCount = 14,
        )
        // Model C has overall rank=3, 10 rain checks, score 78 -> should be #2 on RAIN
        val icon = io.github.brunoalumn.skysplit.core.model.ModelAccuracyScore(
            model = WeatherModel.ICON,
            rank = 3,
            overallScore = 80.0,
            temperatureScore = 79.0,
            rainScore = 78.0,
            sampleCount = 16,
            temperatureSampleCount = 16,
            rainSampleCount = 10,
        )

        val rainRanked = io.github.brunoalumn.skysplit.ui.accuracy.rankAccuracyScores(
            scores = listOf(ecmwf, gfs, icon),
            selectedMetric = io.github.brunoalumn.skysplit.core.model.AccuracyMetric.RAIN,
        )
        assertEquals(WeatherModel.GFS, rainRanked[0].score.model)
        assertEquals(1, rainRanked[0].displayRank)
        assertTrue(rainRanked[0].isRankable)
        assertEquals(WeatherModel.ICON, rainRanked[1].score.model)
        assertEquals(2, rainRanked[1].displayRank)
        assertTrue(rainRanked[1].isRankable)
        // ECMWF (only 3 rain checks) must sort AFTER rankable models and have displayRank == null
        assertEquals(WeatherModel.ECMWF, rainRanked[2].score.model)
        assertNull(rainRanked[2].displayRank, "Unrankable model (< 6 rain checks) must not receive a fabricated rank")
        assertFalse(rainRanked[2].isRankable)

        // Leader highlight on RAIN must crown GFS (14 rain checks, +8 pts over ICON), NOT ECMWF!
        val rainLeader = io.github.brunoalumn.skysplit.ui.accuracy.findAccuracyLeaderHighlight(
            rainRanked,
            io.github.brunoalumn.skysplit.core.model.AccuracyMetric.RAIN,
        )
        assertEquals(WeatherModel.GFS, rainLeader?.first?.model)
        assertEquals(8.0, rainLeader!!.second, 1e-6)

        // If only 1 model is rankable on RAIN, no leader highlight should be shown
        val singleRankable = io.github.brunoalumn.skysplit.ui.accuracy.rankAccuracyScores(
            scores = listOf(ecmwf, gfs),
            selectedMetric = io.github.brunoalumn.skysplit.core.model.AccuracyMetric.RAIN,
        )
        assertNull(
            io.github.brunoalumn.skysplit.ui.accuracy.findAccuracyLeaderHighlight(
                singleRankable,
                io.github.brunoalumn.skysplit.core.model.AccuracyMetric.RAIN,
            ),
        )
    }

    @Test
    fun `AccuracyTab ranking breaks ties by check count and then by wire id`() {
        fun score(model: WeatherModel, overall: Double, checks: Int) =
            io.github.brunoalumn.skysplit.core.model.ModelAccuracyScore(
                model = model,
                rank = null,
                overallScore = overall,
                sampleCount = checks,
            )
        fun order(vararg scores: io.github.brunoalumn.skysplit.core.model.ModelAccuracyScore) =
            io.github.brunoalumn.skysplit.ui.accuracy.rankAccuracyScores(
                scores = scores.toList(),
                selectedMetric = io.github.brunoalumn.skysplit.core.model.AccuracyMetric.OVERALL,
            ).map { it.score.model }

        // GFS is declared before GEM, but "gem" sorts before "gfs".
        assertTrue(WeatherModel.GFS.ordinal < WeatherModel.GEM.ordinal)
        val gfs = score(WeatherModel.GFS, 80.0, 20)
        val gem = score(WeatherModel.GEM, 80.0, 20)
        assertEquals(listOf(WeatherModel.GEM, WeatherModel.GFS), order(gfs, gem))
        assertEquals(listOf(WeatherModel.GEM, WeatherModel.GFS), order(gem, gfs))

        // Rounding noise is not a lead, more checks are.
        val noisyGfs = score(WeatherModel.GFS, 80.0 + 1e-12, 20)
        assertEquals(listOf(WeatherModel.GEM, WeatherModel.GFS), order(noisyGfs, gem))
        val testedGfs = score(WeatherModel.GFS, 80.0, 21)
        assertEquals(listOf(WeatherModel.GFS, WeatherModel.GEM), order(gem, testedGfs))
    }

    @Test
    fun `ShareCardRenderer enforces OLED black dark canvas, canonical 7-model & Confidence tokens, inline legend, and monotone Hermite splines`() {
        // 1. Dark canvas must be true OLED #000000 and Light canvas pure #FFFFFF
        val lightSpec = ShareCardRenderer.paletteSpec(isDark = false)
        val darkSpec = ShareCardRenderer.paletteSpec(isDark = true)
        assertEquals(0xFFFFFFFF.toInt(), lightSpec.paperArgb)
        assertEquals(0xFF000000.toInt(), darkSpec.paperArgb)

        // 2. Canonical Confidence tokens match cross-platform spec exactly
        assertEquals(0xFF0B7A34.toInt(), lightSpec.highConfidenceArgb)
        assertEquals(0xFF9A6200.toInt(), lightSpec.mediumConfidenceArgb)
        assertEquals(0xFFC62828.toInt(), lightSpec.lowConfidenceArgb)
        assertEquals(0xFF3DBE6C.toInt(), darkSpec.highConfidenceArgb)
        assertEquals(0xFFF2B33D.toInt(), darkSpec.mediumConfidenceArgb)
        assertEquals(0xFFFF7B72.toInt(), darkSpec.lowConfidenceArgb)

        // 3. All 7 canonical models present with distinct non-transparent tokens
        assertEquals(7, lightSpec.modelArgbs.size)
        assertEquals(7, darkSpec.modelArgbs.size)
        assertEquals(0xFF2A78D6.toInt(), lightSpec.modelArgbs[WeatherModel.ECMWF])
        assertEquals(0xFF4DA3FF.toInt(), darkSpec.modelArgbs[WeatherModel.ECMWF])
        assertEquals(0xFF7C4DFF.toInt(), lightSpec.modelArgbs[WeatherModel.AEMET])
        assertEquals(0xFFA47CFF.toInt(), darkSpec.modelArgbs[WeatherModel.AEMET])

        // 4. Inline right-aligned `— Consensus  ■ Spread` legend geometry stays ordered & clears MODELS COMPARED
        assertEquals("MODELS COMPARED", ShareCardRenderer.MODELS_COMPARED_HEADER)
        assertEquals("Consensus", ShareCardRenderer.LEGEND_CONSENSUS_LABEL)
        assertEquals("Spread", ShareCardRenderer.LEGEND_SPREAD_LABEL)
        val layout = ShareCardRenderer.computeCompactLegendLayout(
            rightEdge = 1008f,
            consensusLabelWidth = 110f,
            spreadLabelWidth = 72f,
        )
        assertTrue(layout.consensusLineStartX > 400f, "Legend must sit cleanly right of MODELS COMPARED header")
        assertTrue(layout.consensusLineStartX < layout.consensusLineEndX)
        assertTrue(layout.consensusLineEndX < layout.consensusLabelRightX)
        assertTrue(layout.consensusLabelRightX < layout.spreadSwatchLeftX)
        assertTrue(layout.spreadSwatchLeftX < layout.spreadSwatchRightX)
        assertTrue(layout.spreadSwatchRightX < layout.spreadLabelRightX)
        assertEquals(1008f, layout.spreadLabelRightX, 1e-4f)

        // 5. Fritsch–Carlson monotone cubic Hermite spline solver preserves monotonicity with zero overshoot
        val xs = floatArrayOf(0f, 100f, 200f, 300f, 400f)
        val stepYs = floatArrayOf(100f, 100f, 20f, 20f, 20f)
        val segs = io.github.brunoalumn.skysplit.core.engine.MonotoneHermiteSpline.computeSegments(
            xs = xs,
            ys = stepYs,
            minY = 0f,
            maxY = 120f,
        )
        assertEquals(4, segs.size)
        for (seg in segs) {
            val segMin = minOf(seg.startY, seg.endY)
            val segMax = maxOf(seg.startY, seg.endY)
            assertTrue(seg.c1y in (segMin - 1e-3f)..(segMax + 1e-3f), "Control point c1y overshot: $seg")
            assertTrue(seg.c2y in (segMin - 1e-3f)..(segMax + 1e-3f), "Control point c2y overshot: $seg")
        }
    }

    @Test
    fun `ShareCardRenderer formats integer hero temperature, day-anchored axis ticks, and editorial rain plus biggest-split footer`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            // Mon Dec 21 2026 04:00:00 UTC -> exact deterministic day-anchored ticks in UTC
            val startEpoch = 1_797_825_600_000L
            val city = City(id = "es-madrid", name = "Madrid", country = "Spain", countryCode = "ES", latitude = 40.42, longitude = -3.70, timeZoneId = "UTC")
            val models = listOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON, WeatherModel.MET_NORWAY)

            // Build 48h dry series with hero median 7.5°C and biggest split of 10.3°C at hour 47
            val dryHours = (0 until 48).map { i ->
                val ep = startEpoch + i * hourMs
                val med = if (i == 0) 7.5 else 10.0
                val spread = if (i == 47) 10.3 else 1.4
                val lo = med - spread / 2.0
                val hi = med + spread / 2.0
                HourlyConsensus(
                    epochMillis = ep,
                    temperatureC = MetricEnvelope(med, lo, hi, spread, count = 4),
                    windSpeedMs = MetricEnvelope(5.0, 4.0, 6.0, 2.0, count = 4),
                    precipitationMm = MetricEnvelope(0.0, 0.0, 0.0, 0.0, count = 4),
                    agreement = AgreementLevel.MEDIUM,
                    modelValues = mapOf(
                        WeatherModel.ECMWF to ForecastPoint(ep, temperatureC = hi, windSpeedMs = 6.0, precipitationMm = 0.0),
                        WeatherModel.GFS to ForecastPoint(ep, temperatureC = lo, windSpeedMs = 4.0, precipitationMm = 0.0),
                        WeatherModel.ICON to ForecastPoint(ep, temperatureC = med, windSpeedMs = 5.0, precipitationMm = 0.0),
                        WeatherModel.MET_NORWAY to ForecastPoint(ep, temperatureC = med, windSpeedMs = 5.0, precipitationMm = 0.0),
                    ),
                )
            }
            val split47 = io.github.brunoalumn.skysplit.core.model.BiggestSplit(
                epochMillis = dryHours[47].epochMillis,
                metric = MetricKind.TEMP,
                highestModel = WeatherModel.ECMWF,
                highestValue = 15.15,
                lowestModel = WeatherModel.GFS,
                lowestValue = 4.85,
                spread = 10.3,
            )
            val dryComp = ComparisonData(
                city = city,
                models = models,
                forecasts = emptyMap(),
                hourly = dryHours,
                days = emptyList(),
                rainTimeline = null,
                biggestSplit = split47,
                outdoorWindow = null,
                summaryHeadline = "Moderate model spread",
                lastUpdatedMillis = startEpoch,
            )

            // 1. Rounded integer hero temperature (8° instead of 7.5° in °C; 46° in °F)
            assertEquals("8°", ShareCardRenderer.formatPosterHeroValue(dryComp, MetricKind.TEMP, AppSettings(tempUnit = TempUnit.CELSIUS)))
            assertEquals("46°", ShareCardRenderer.formatPosterHeroValue(dryComp, MetricKind.TEMP, AppSettings(tempUnit = TempUnit.FAHRENHEIT)))
            assertEquals("18 km/h", ShareCardRenderer.formatPosterHeroValue(dryComp, MetricKind.WIND, AppSettings(windUnit = WindUnit.KMH)))
            assertEquals("--°", ShareCardRenderer.formatPosterHeroValue(dryComp.copy(hourly = emptyList()), MetricKind.TEMP, AppSettings()))

            // A day ahead is about that day only: its noon and its rain, without the split of another day
            val midnight = startEpoch - 4 * hourMs
            val dayAhead = dryComp.copy(
                hourly = dryHours.mapIndexed { i, dry ->
                    val hour = dry.copy(epochMillis = midnight + i * hourMs)
                    if (i != 36) hour else hour.copy(temperatureC = MetricEnvelope(21.0, 20.0, 22.0, 2.0, count = 4))
                },
                days = listOf(0, 24).mapIndexed { index, first ->
                    io.github.brunoalumn.skysplit.core.model.DailyOutlookDay(
                        dayIndex = index,
                        startMillis = midnight + first * hourMs,
                        endMillis = midnight + (first + 24) * hourMs,
                        firstHourIndex = first,
                        lastHourIndex = first + 23,
                    )
                },
            )
            assertEquals("21°", ShareCardRenderer.formatPosterHeroValue(dayAhead, MetricKind.TEMP, AppSettings(), selectedDayIndex = 1))
            assertEquals("8°", ShareCardRenderer.formatPosterHeroValue(dayAhead, MetricKind.TEMP, AppSettings(), selectedDayIndex = 0))
            // Noon is the 12th hour of the day the clock goes forward
            val parisMidnight = 1_774_738_800_000L
            val springForward = dayAhead.copy(
                city = dayAhead.city.copy(timeZoneId = "Europe/Paris"),
                hourly = dayAhead.hourly.mapIndexed { i, hour ->
                    hour.copy(
                        epochMillis = parisMidnight + (i - 24) * hourMs,
                        temperatureC = MetricEnvelope(i.toDouble(), i - 1.0, i + 1.0, 2.0, count = 4),
                    )
                },
            )
            assertEquals("35°", ShareCardRenderer.formatPosterHeroValue(springForward, MetricKind.TEMP, AppSettings(), selectedDayIndex = 1))
            assertEquals(
                "Dry outlook (Tomorrow)",
                ShareCardRenderer.buildPosterFooter(dayAhead, MetricKind.TEMP, AppSettings(), use24Hour = true, selectedDayIndex = 1),
            )

            // 2. Day-anchored X-axis ticks on 48h window (`Now`, `Mon 16`, `Tue 04`, `Tue 15`, `Wed 03`)
            val epochs48 = LongArray(48) { dryHours[it].epochMillis }
            val ticks24h = ShareCardRenderer.buildPosterAxisTicks(epochs48, selectedDayIndex = 0, timeZoneId = "UTC", use24Hour = true)
            assertEquals(5, ticks24h.size)
            assertEquals("Now", ticks24h[0].label)
            assertEquals(0, ticks24h[0].index)
            assertEquals(47, ticks24h.last().index)
            assertEquals("Mon 16", ticks24h[1].label)
            assertEquals("Tue 04", ticks24h[2].label)
            assertEquals("Tue 15", ticks24h[3].label)
            assertEquals("Wed 03", ticks24h[4].label)

            val ticks12h = ShareCardRenderer.buildPosterAxisTicks(epochs48, selectedDayIndex = 0, timeZoneId = "UTC", use24Hour = false)
            assertEquals(5, ticks12h.size)
            assertEquals("Now", ticks12h[0].label)
            assertEquals("Mon 4p", ticks12h[1].label)
            assertEquals("Wed 3a", ticks12h[4].label)

            // Single-day selection uses clock times (no "Now")
            val epochs24 = LongArray(24) { startEpoch + it * hourMs }
            val singleDayTicks = ShareCardRenderer.buildPosterAxisTicks(epochs24, selectedDayIndex = 1, timeZoneId = "UTC", use24Hour = true)
            assertEquals(4, singleDayTicks.size)
            assertEquals("04:00", singleDayTicks[0].label)
            assertEquals("03:00", singleDayTicks.last().label)

            // 0-hour and 1-hour edge cases
            assertTrue(ShareCardRenderer.buildPosterAxisTicks(LongArray(0), 0, "UTC", true).isEmpty())
            val oneTick = ShareCardRenderer.buildPosterAxisTicks(longArrayOf(startEpoch), 0, "UTC", true)
            assertEquals(listOf(ShareCardRenderer.PosterAxisTick(0, "Now")), oneTick)

            // 3. Editorial rain + biggest-split footer (replaces generic "Moderate model spread")
            val dryFooter = ShareCardRenderer.buildPosterFooter(dryComp, MetricKind.TEMP, AppSettings(), use24Hour = true)
            assertEquals("Dry outlook (12 h) · Biggest split Wed 03:00 · 10.3°", dryFooter)

            // Majority rain outlook (3/4 models see rain within 12 h)
            val rainyHours = dryHours.mapIndexed { i, h ->
                if (i == 3) {
                    h.copy(
                        modelValues = mapOf(
                            WeatherModel.ECMWF to ForecastPoint(h.epochMillis, temperatureC = 10.0, precipitationMm = 1.6),
                            WeatherModel.GFS to ForecastPoint(h.epochMillis, temperatureC = 9.0, precipitationMm = 0.8),
                            WeatherModel.ICON to ForecastPoint(h.epochMillis, temperatureC = 10.0, precipitationMm = 2.1),
                            WeatherModel.MET_NORWAY to ForecastPoint(h.epochMillis, temperatureC = 10.0, precipitationMm = 0.0),
                        ),
                    )
                } else {
                    h
                }
            }
            val rainyComp = dryComp.copy(hourly = rainyHours)
            val rainyFooter = ShareCardRenderer.buildPosterFooter(rainyComp, MetricKind.TEMP, AppSettings(), use24Hour = true)
            assertEquals("3/4 models see rain (12 h) · Biggest split Wed 03:00 · 10.3°", rainyFooter)

            // Empty hourly fallback uses model count & provider list
            val emptyFooter = ShareCardRenderer.buildPosterFooter(
                dryComp.copy(hourly = emptyList(), biggestSplit = null, models = listOf(WeatherModel.ECMWF, WeatherModel.AEMET)),
                MetricKind.TEMP,
                AppSettings(),
                use24Hour = true,
            )
            assertEquals("2 weather models · Open-Meteo, MET Norway & AEMET", emptyFooter)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `deep-scroll 2x font-scale helpers prevent Hourly Matrix header collision and Rain Timeline label truncation`() {
        // 1. HourlyMatrixSection header grows beyond base height when 2x day + hour labels need more room
        val base1x = computeMatrixHeaderHeightPx(
            baseHeaderHeightPx = 94f,
            maxDayHeightPx = 30f,
            maxHourHeightPx = 30f,
            verticalPaddingPx = 26f,
        )
        assertEquals(94f, base1x, 1e-3f)

        val expanded2x = computeMatrixHeaderHeightPx(
            baseHeaderHeightPx = 156f,
            maxDayHeightPx = 76f,
            maxHourHeightPx = 76f,
            verticalPaddingPx = 26f,
        )
        assertEquals(178f, expanded2x, 1e-3f)
        assertTrue(expanded2x >= 76f + 76f + 26f)

        // Non-finite inputs stay safely clamped >= 0
        assertEquals(0f, computeMatrixHeaderHeightPx(Float.NaN, Float.NEGATIVE_INFINITY, Float.NaN, Float.NaN), 1e-3f)

        // 2. RainTimelineSection label column expands cleanly at 2x font for "M-France" without exceeding 132dp cap
        val col1x = computeRainLabelColumnWidthDp(maxMeasuredLabelWidthDp = 46f, fontScale = 1.0f)
        assertEquals(74f, col1x, 1e-3f)

        val col2x = computeRainLabelColumnWidthDp(maxMeasuredLabelWidthDp = 104f, fontScale = 2.0f)
        assertEquals(122f, col2x, 1e-3f)

        val colCapped = computeRainLabelColumnWidthDp(maxMeasuredLabelWidthDp = 180f, fontScale = 2.5f)
        assertEquals(132f, colCapped, 1e-3f)

        val rowH2x = computeRainStripRowHeightDp(measuredLabelHeightDp = 34f, fontScale = 2.0f)
        assertEquals(40f, rowH2x, 1e-3f)
    }

    @Test
    fun `ShareCardRenderer fitPosterText scales long multi-word city names cleanly and truncates at word boundaries`() {
        // Approximate proportional typeface width (~0.56 * fontSize per glyph)
        val approxMeasure: (String, Float) -> Float = { text, sizePx -> text.length * sizePx * 0.56f }
        val maxCityWidth = 730f // 1080 - 144 margins - ~160 SKYSPLIT - 44 gap

        // Short city keeps full 52px display size
        val madrid = ShareCardRenderer.fitPosterText(
            rawText = "Madrid",
            maxWidthPx = maxCityWidth,
            baseTextSizePx = 52f,
            minTextSizePx = 32f,
            stepPx = 2f,
            measureWidth = approxMeasure,
        )
        assertEquals("Madrid", madrid.text)
        assertEquals(52f, madrid.textSizePx, 1e-4f)
        assertFalse(madrid.wasTruncated)

        // Long multi-word city ("San Sebastián de los Reyes") auto-scales smoothly in full without clipping!
        val ssReyes = ShareCardRenderer.fitPosterText(
            rawText = "San Sebastián de los Reyes",
            maxWidthPx = maxCityWidth,
            baseTextSizePx = 52f,
            minTextSizePx = 32f,
            stepPx = 2f,
            measureWidth = approxMeasure,
        )
        assertEquals("San Sebastián de los Reyes", ssReyes.text)
        assertFalse(ssReyes.wasTruncated, "26-char city should fit completely by scaling down instead of clipping")
        assertTrue(ssReyes.textSizePx in 32f..50f, "Expected gentle scale-down, got ${ssReyes.textSizePx}")
        assertTrue(approxMeasure(ssReyes.text, ssReyes.textSizePx) <= maxCityWidth)

        // Extreme multi-word city exceeding minTextSizePx truncates ONLY at a whole-word boundary (never mid-word!)
        val ultraLong = ShareCardRenderer.fitPosterText(
            rawText = "San Francisco de Borja de la Sierra Nevada de los Andes",
            maxWidthPx = maxCityWidth,
            baseTextSizePx = 52f,
            minTextSizePx = 32f,
            stepPx = 2f,
            measureWidth = approxMeasure,
        )
        assertTrue(ultraLong.wasTruncated)
        assertEquals(32f, ultraLong.textSizePx, 1e-4f)
        assertTrue(ultraLong.text.endsWith("…"))
        assertTrue(approxMeasure(ultraLong.text, ultraLong.textSizePx) <= maxCityWidth)
        // Verify prefix before ellipsis consists exclusively of complete original words
        val originalWords = "San Francisco de Borja de la Sierra Nevada de los Andes".split(' ')
        val keptWords = ultraLong.text.removeSuffix("…").split(' ')
        assertEquals(originalWords.take(keptWords.size), keptWords, "Must not clip mid-word: ${ultraLong.text}")
    }

    @Test
    fun `ShareCardRenderer stress layout handles negative double-digit temperatures, symmetric model grid, and rain plus split footer`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val stressComp = io.github.brunoalumn.skysplit.data.DebugDemoSeeding.buildStressComparison(baseEpoch)
            assertEquals("San Sebastián de los Reyes", stressComp.city.name)
            assertEquals(6, stressComp.models.size)

            // Hero value is clean integer negative temperature using true minus sign (−12°)
            val hero = ShareCardRenderer.formatPosterHeroValue(stressComp, MetricKind.TEMP, AppSettings(tempUnit = TempUnit.CELSIUS))
            assertEquals("\u221212°", hero)

            // Model readings include −14.2° formatted cleanly with true minus
            val ecmwfNow = stressComp.current!!.modelValues[WeatherModel.ECMWF]!!.temperatureC!!
            assertEquals("\u221214.2°", formatMetricValue(ecmwfNow, MetricKind.TEMP, AppSettings(tempUnit = TempUnit.CELSIUS)))

            // Chart scale spans negative to positive temperatures cleanly including 0°C freezing tick
            val chartData = ShareCardRenderer.buildPosterChartData(stressComp, MetricKind.TEMP, 0, AppSettings())
            assertTrue(chartData.scale.lower <= -12.0, "Lower bound ${chartData.scale.lower} must cover -12°C")
            assertTrue(chartData.scale.upper >= 12.0, "Upper bound ${chartData.scale.upper} must cover +12°C")
            assertTrue(chartData.scale.ticks.any { kotlin.math.abs(it) < 1e-6 }, "Expected 0°C tick in ${chartData.scale.ticks}")
            assertTrue(chartData.maxRainMm >= 1.0, "Stress fixture must exercise rain capsules")

            // Dynamic Y-axis margin expands cleanly for wide negative ticks (−15 / −40) without collapsing plot
            val normalMargin = ShareCardRenderer.computePosterYAxisMarginPx(widestTickPx = 42f, chartWidthPx = 936f)
            val wideNegMargin = ShareCardRenderer.computePosterYAxisMarginPx(widestTickPx = 76f, chartWidthPx = 936f)
            assertEquals(74f, normalMargin, 1e-4f)
            assertEquals(98f, wideNegMargin, 1e-4f)
            assertTrue(wideNegMargin <= 936f * 0.28f)

            // Symmetric 2-column model grid centers the 56px gutter squarely on the 1080px poster
            val cols = ShareCardRenderer.computePosterModelGridColumns(width = 1080f, pad = 72f, gutter = 56f)
            assertEquals(72f, cols.col0Left, 1e-4f)
            assertEquals(512f, cols.col0Right, 1e-4f)
            assertEquals(568f, cols.col1Left, 1e-4f)
            assertEquals(1008f, cols.col1Right, 1e-4f)
            assertEquals(cols.col0Right - cols.col0Left, cols.col1Right - cols.col1Left, 1e-4f)
            assertEquals(56f, cols.col1Left - cols.col0Right, 1e-4f)

            // Editorial footer includes both 5/6 rain outlook AND large biggest-split callout
            val footer = ShareCardRenderer.buildPosterFooter(stressComp, MetricKind.TEMP, AppSettings(), use24Hour = true)
            assertTrue(footer.contains("5/6 models see rain (12 h)"), "Expected 5/6 rain outlook in: $footer")
            assertTrue(footer.contains("Biggest split"), "Expected Biggest split callout in: $footer")
            assertTrue(footer.contains("°"), "Expected split temperature delta in: $footer")

            // Footer auto-scales cleanly inside 936px poster width even with long 12h rain+split callout
            val approxMeasure: (String, Float) -> Float = { text, sizePx -> text.length * sizePx * 0.56f }
            val fittedFooter = ShareCardRenderer.fitPosterText(
                rawText = "5/6 models see rain (12 h) · Biggest split Wed 3:00 PM · 12.8°",
                maxWidthPx = 936f,
                baseTextSizePx = 25f,
                minTextSizePx = 19f,
                stepPx = 1f,
                measureWidth = approxMeasure,
            )
            assertFalse(fittedFooter.wasTruncated, "Long rain+split footer must fit without clipping split delta")
            assertTrue(fittedFooter.text.endsWith("12.8°"))
            assertTrue(approxMeasure(fittedFooter.text, fittedFooter.textSizePx) <= 936f)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `ShareCardRenderer computeFreezingReference enforces unit-aware 0C and 32F thresholds and clean bound omission`() {
        assertEquals(0.0, ShareCardRenderer.freezingReferenceValue(TempUnit.CELSIUS), 1e-9)
        assertEquals(32.0, ShareCardRenderer.freezingReferenceValue(TempUnit.FAHRENHEIT), 1e-9)
        assertEquals("0°", ShareCardRenderer.freezingReferenceLabel(TempUnit.CELSIUS))
        assertEquals("32°", ShareCardRenderer.freezingReferenceLabel(TempUnit.FAHRENHEIT))

        // Celsius spanning freezing (-12°C to +14°C) -> shown at 0.0, labeled "0°"
        val cSpanScale = computeChartScale(listOf(-12.0, 14.0), MetricKind.TEMP)
        val cSpanRef = ShareCardRenderer.computeFreezingReference(MetricKind.TEMP, TempUnit.CELSIUS, cSpanScale)
        assertTrue(cSpanRef != null)
        assertEquals(0.0, cSpanRef!!.value, 1e-9)
        assertEquals("0°", cSpanRef.label)
        assertTrue(cSpanRef.matchesAxisTick)

        // Fahrenheit spanning freezing (-18°F to 104°F) -> shown at 32.0, labeled "32°"
        val fSpanScale = computeChartScale(listOf(-18.0, 104.0), MetricKind.TEMP)
        val fSpanRef = ShareCardRenderer.computeFreezingReference(MetricKind.TEMP, TempUnit.FAHRENHEIT, fSpanScale)
        assertTrue(fSpanRef != null)
        assertEquals(32.0, fSpanRef!!.value, 1e-9)
        assertEquals("32°", fSpanRef.label)

        // Sub-freezing ranges -> omitted cleanly in both units
        val cSubFreezing = computeChartScale(listOf(-25.0, -4.0), MetricKind.TEMP)
        assertNull(ShareCardRenderer.computeFreezingReference(MetricKind.TEMP, TempUnit.CELSIUS, cSubFreezing))
        val fSubFreezing = computeChartScale(listOf(-15.0, 22.0), MetricKind.TEMP)
        assertNull(ShareCardRenderer.computeFreezingReference(MetricKind.TEMP, TempUnit.FAHRENHEIT, fSubFreezing))

        // Above-freezing ranges -> omitted cleanly in both units
        val cAbove = computeChartScale(listOf(6.0, 24.0), MetricKind.TEMP)
        assertNull(ShareCardRenderer.computeFreezingReference(MetricKind.TEMP, TempUnit.CELSIUS, cAbove))
        val fAbove = computeChartScale(listOf(42.0, 78.0), MetricKind.TEMP)
        assertNull(ShareCardRenderer.computeFreezingReference(MetricKind.TEMP, TempUnit.FAHRENHEIT, fAbove))

        // Boundary collision guard: freezing flush near bottom/top Y-axis edge (< 6% clearance) -> omitted
        val nearBottomEdgeF = ChartScale(lower = 31.0, upper = 100.0, ticks = listOf(31.0, 50.0, 75.0, 100.0), decimals = 0)
        assertNull(ShareCardRenderer.computeFreezingReference(MetricKind.TEMP, TempUnit.FAHRENHEIT, nearBottomEdgeF))
        val nearTopEdgeC = ChartScale(lower = -50.0, upper = 1.0, ticks = listOf(-50.0, -25.0, 0.0), decimals = 0)
        assertNull(ShareCardRenderer.computeFreezingReference(MetricKind.TEMP, TempUnit.CELSIUS, nearTopEdgeC))

        // Non-temperature metrics never draw a freezing reference line even if values span 0 or 32
        val windScale = computeChartScale(listOf(0.0, 60.0), MetricKind.WIND)
        assertNull(ShareCardRenderer.computeFreezingReference(MetricKind.WIND, TempUnit.FAHRENHEIT, windScale))
        assertNull(ShareCardRenderer.computeFreezingReference(MetricKind.CLOUDS, TempUnit.FAHRENHEIT, windScale))
        assertNull(ShareCardRenderer.computeFreezingReference(MetricKind.RAIN, TempUnit.CELSIUS, windScale))

        // Tag placement prefers above the dashed line when clear, flips below when trailing curves sit right above
        assertEquals(
            192f,
            ShareCardRenderer.resolveFreezingTagBaselineY(
                freezingY = 200f,
                plotTop = 50f,
                plotBottom = 400f,
                rightEdgeCurveYs = listOf(110f, 120f),
            ),
            1e-4f,
        )
        assertEquals(
            222f,
            ShareCardRenderer.resolveFreezingTagBaselineY(
                freezingY = 200f,
                plotTop = 50f,
                plotBottom = 400f,
                rightEdgeCurveYs = listOf(185f, 192f),
            ),
            1e-4f,
        )
    }
}
