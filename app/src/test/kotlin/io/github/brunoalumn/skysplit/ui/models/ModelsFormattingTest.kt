package io.github.brunoalumn.skysplit.ui.models

import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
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
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale
import java.util.TimeZone

class ModelsFormattingTest {

    @Test
    fun `formatSignedDelta formats positive negative and near-zero deltas cleanly`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val metric = AppSettings(tempUnit = TempUnit.CELSIUS, windUnit = WindUnit.KMH, precipUnit = PrecipUnit.MM)
            assertEquals("+1.5°", formatSignedDelta(1.5, MetricKind.TEMP, metric))
            assertEquals("\u22120.8°", formatSignedDelta(-0.8, MetricKind.TEMP, metric))
            assertEquals("0.0°", formatSignedDelta(-0.01, MetricKind.TEMP, metric))
            assertEquals("+18 km/h", formatSignedDelta(5.0, MetricKind.WIND, metric))
            assertEquals("\u22121.2 mm", formatSignedDelta(-1.2, MetricKind.RAIN, metric))
            assertEquals("+15%", formatSignedDelta(15.0, MetricKind.CLOUDS, metric))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `formatHalfSpread and formatPressureDelta respect units and rounding`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val env = MetricEnvelope(median = 12.0, min = 10.0, max = 14.0, spread = 4.0, count = 4)
            assertEquals("±2.0°", formatHalfSpread(env, MetricKind.TEMP, AppSettings(tempUnit = TempUnit.CELSIUS)))
            assertEquals("±3.6°", formatHalfSpread(env, MetricKind.TEMP, AppSettings(tempUnit = TempUnit.FAHRENHEIT)))

            assertEquals("+2.4", formatPressureDelta(2.4))
            assertEquals("\u22123.1", formatPressureDelta(-3.1))
            assertEquals("0.0", formatPressureDelta(-0.02))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `comfort, UV, duration, and relative age labels stay bounded`() {
        assertEquals("Dry", dewPointComfortLabel(6.0))
        assertEquals("Comfortable", dewPointComfortLabel(13.0))
        assertEquals("Humid", dewPointComfortLabel(19.0))
        assertEquals("Muggy", dewPointComfortLabel(23.0))

        assertEquals("Low", uvCategoryLabel(2.0))
        assertEquals("Moderate", uvCategoryLabel(4.5))
        assertEquals("High", uvCategoryLabel(7.0))
        assertEquals("Very high", uvCategoryLabel(9.5))
        assertEquals("Extreme", uvCategoryLabel(11.5))

        assertEquals("0m", formatDurationMinutes(-5))
        assertEquals("45m", formatDurationMinutes(45))
        assertEquals("2h", formatDurationMinutes(120))
        assertEquals("2h 15m", formatDurationMinutes(135))

        val now = 1_782_000_000_000L
        assertEquals("just now", formatRelativeAge(now - 30_000L, now))
        assertEquals("12m ago", formatRelativeAge(now - 12L * 60_000L, now))
        assertEquals("4h ago", formatRelativeAge(now - 4L * 3_600_000L, now))
        assertEquals("2d ago", formatRelativeAge(now - 2L * 86_400_000L, now))
    }

    @Test
    fun `rain chart scale in inches uses fine ceiling and 2 decimals and filters non-finite values`() {
        val inchesScale = computeChartScale(
            values = listOf(0.0, 0.04, 0.08, Double.NaN, Double.POSITIVE_INFINITY),
            metric = MetricKind.RAIN,
            precipUnit = PrecipUnit.INCHES,
        )
        assertTrue(inchesScale.upper <= 0.2, "Expected fine ceiling for inches, got ${inchesScale.upper}")
        assertEquals(2, inchesScale.decimals)
        assertEquals("0.05", ShareCardRenderer.formatPosterTick(0.05, inchesScale.decimals, Locale.US))

        val mmScale = computeChartScale(
            values = listOf(0.0, 1.2, 2.4),
            metric = MetricKind.RAIN,
            precipUnit = PrecipUnit.MM,
        )
        assertTrue(mmScale.upper >= 2.5)
    }

    @Test
    fun `formatTimeRange handles exact midnight end and overnight spans in 12h and 24h`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            // 2026-12-23T00:00:00Z (Wednesday)
            val wedMidnight = 1_797_984_000_000L
            val hourMs = ForecastAligner.HOUR_MILLIS

            assertEquals(
                "Wed 21:00–00:00",
                formatTimeRange(wedMidnight + 21 * hourMs, wedMidnight + 24 * hourMs, "UTC", use24Hour = true),
            )
            assertEquals(
                "Wed 9:00 PM–12:00 AM",
                formatTimeRange(wedMidnight + 21 * hourMs, wedMidnight + 24 * hourMs, "UTC", use24Hour = false),
            )
            assertEquals(
                "Wed 22:00 – Thu 02:00",
                formatTimeRange(wedMidnight + 22 * hourMs, wedMidnight + 26 * hourMs, "UTC", use24Hour = true),
            )
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `formatting helpers survive NaN and Infinity safely and support pressure units`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val imperial = AppSettings(
                tempUnit = TempUnit.FAHRENHEIT,
                windUnit = WindUnit.MPH,
                precipUnit = PrecipUnit.INCHES,
                pressureUnit = PressureUnit.INHG,
            )
            assertEquals("--°", formatTemperature(Double.NaN, TempUnit.FAHRENHEIT))
            assertEquals("--°", formatMetricValue(Double.POSITIVE_INFINITY, MetricKind.TEMP, imperial))
            assertEquals("-- mph", formatMetricValue(Double.NaN, MetricKind.WIND, imperial))
            assertEquals("-- in", formatMetricValue(Double.NaN, MetricKind.RAIN, imperial))
            assertEquals("--", formatSpread(Double.NaN, MetricKind.TEMP, imperial))
            assertEquals("±--", formatHalfSpread(MetricEnvelope(0.0, 0.0, 0.0, Double.NaN, 2), MetricKind.TEMP, imperial))
            assertEquals("--", formatSignedDelta(Double.NaN, MetricKind.WIND, imperial))
            assertEquals("", compassDirection(Double.NaN))
            assertEquals("", dewPointComfortLabel(Double.NaN))
            assertEquals("", uvCategoryLabel(Double.POSITIVE_INFINITY))
            assertEquals("--", formatUvValue(Double.NaN))

            assertEquals("29.92 inHg", formatPressure(1013.25, PressureUnit.INHG))
            assertEquals("760 mmHg", formatPressure(1013.25, PressureUnit.MMHG))
            assertEquals("29.92", standardPressureReferenceLabel(PressureUnit.INHG))
            assertEquals("760", standardPressureReferenceLabel(PressureUnit.MMHG))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `comparison and rain timeline headlines respect 12h vs 24h clock preference`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            // 2026-12-23T12:00:00Z -> rain starts at +3h = 15:00 / 3:00 PM
            val start = 1_797_984_000_000L + 12L * ForecastAligner.HOUR_MILLIS
            val city = City(id = "lon", name = "London", latitude = 51.5, longitude = -0.12, timeZoneId = "UTC")
            val models = listOf(WeatherModel.ECMWF, WeatherModel.GFS)
            val hourly = (0 until 12).map { h ->
                val rain = if (h >= 3) 1.5 else 0.0
                val pt = ForecastPoint(epochMillis = start + h * ForecastAligner.HOUR_MILLIS, temperatureC = 10.0, precipitationMm = rain)
                HourlyConsensus(
                    epochMillis = pt.epochMillis,
                    temperatureC = MetricEnvelope(10.0, 10.0, 10.0, 0.0, 2),
                    precipitationMm = MetricEnvelope(rain, rain, rain, 0.0, 2),
                    rainyModelCount = if (h >= 3) 2 else 0,
                    rainReportingModelCount = 2,
                    agreement = AgreementLevel.HIGH,
                    modelValues = mapOf(WeatherModel.ECMWF to pt, WeatherModel.GFS to pt),
                )
            }
            val timeline24 = ConsensusEngine.buildRainTimeline(hourly, models, TimeZone.getTimeZone("UTC"))
            val comparison = ComparisonData(
                city = city,
                models = models,
                forecasts = emptyMap(),
                hourly = hourly,
                days = emptyList(),
                rainTimeline = timeline24,
                biggestSplit = null,
                outdoorWindow = null,
                summaryHeadline = "2/2 models see rain from 15:00",
                lastUpdatedMillis = start,
            )

            val headline12 = formatComparisonHeadline(comparison, use24Hour = false)
            assertTrue(headline12.contains("3:00 PM"), "Expected 12h time in summary headline: $headline12")
            assertFalse(headline12.contains("15:00"))

            val rainHeadline12 = formatRainTimelineHeadline(comparison, use24Hour = false)
            assertTrue(rainHeadline12.contains("3 PM"), "Expected 12h time in rain headline: $rainHeadline12")
            assertFalse(rainHeadline12.contains("15:00"))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `ModelsFormatting uses true minus sign, RTL BiDi isolation, compact non-English 12h tokens, and singular rain phrasing`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("\u22125°", formatTemperature(-5.0, TempUnit.CELSIUS))
            assertEquals("0°", formatTemperature(-0.3, TempUnit.CELSIUS))
            assertEquals("\u22125.0°", formatMetricValue(-5.0, MetricKind.TEMP, AppSettings(), compact = false))
            assertEquals("\u221240", formatChartTick(-40.0, 0, Locale.US))

            // Spanish locale: formatHourShort stays compact ("3p", not "3 p. m.")
            Locale.setDefault(Locale.forLanguageTag("es-ES"))
            val threePmUtc = 1_797_951_600_000L // 15:00 UTC
            assertEquals("3p", formatHourShort(threePmUtc, "UTC", use24Hour = false))
            assertEquals("15", formatHourShort(threePmUtc, "UTC", use24Hour = true))

            // Arabic RTL locale: negative temperature is BiDi-isolated with LRI..PDI and has no negative zero
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            val arNegTemp = formatTemperature(-5.0, TempUnit.CELSIUS)
            assertTrue(arNegTemp.startsWith("\u2066") && arNegTemp.contains('\u2212'), "Expected BiDi-isolated minus: $arNegTemp")
            val arNegZero = formatTemperature(-0.2, TempUnit.CELSIUS)
            assertFalse(arNegZero.contains('-') || arNegZero.contains('\u2212'), "Negative zero leaked: $arNegZero")

            // Singular rain phrasing when only 1 of 2 enabled models reports precipitation
            Locale.setDefault(Locale.US)
            val start = 1_797_984_000_000L + 12L * ForecastAligner.HOUR_MILLIS
            val city = City(id = "lon", name = "London", latitude = 51.5, longitude = -0.12, timeZoneId = "UTC")
            val ptWet = ForecastPoint(epochMillis = start, temperatureC = 10.0, precipitationMm = 1.5)
            val ptNoRainField = ForecastPoint(epochMillis = start, temperatureC = 10.0, precipitationMm = null)
            val hour = HourlyConsensus(
                epochMillis = start,
                temperatureC = MetricEnvelope(10.0, 10.0, 10.0, 0.0, 2),
                precipitationMm = MetricEnvelope(1.5, 1.5, 1.5, 0.0, 1),
                rainyModelCount = 1,
                rainReportingModelCount = 1,
                agreement = AgreementLevel.HIGH,
                modelValues = mapOf(WeatherModel.ECMWF to ptWet, WeatherModel.GFS to ptNoRainField),
            )
            val comp = ComparisonData(
                city = city,
                models = listOf(WeatherModel.ECMWF, WeatherModel.GFS),
                forecasts = emptyMap(),
                hourly = listOf(hour),
                days = emptyList(),
                rainTimeline = null,
                biggestSplit = null,
                outdoorWindow = null,
                summaryHeadline = "",
                lastUpdatedMillis = start,
            )
            assertEquals("1/1 model sees rain now", formatComparisonHeadline(comp, use24Hour = true))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `ModelsFormatting matches Formatters rain rounding, RTL BiDi isolation for all signed metrics, and UTC+offset timezones`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val mmSettings = AppSettings(precipUnit = PrecipUnit.MM)
            val inSettings = AppSettings(precipUnit = PrecipUnit.INCHES)

            // Rain rounding parity with Formatters.formatPrecipitation:
            // 9.96 mm rounds to "10 mm" (not "10.0 mm"); 0.15 in stays 2 decimals ("0.15 in", not "0.2 in")
            assertEquals("10 mm", formatMetricValue(9.96, MetricKind.RAIN, mmSettings, compact = false))
            assertEquals("10", formatMetricValue(9.96, MetricKind.RAIN, mmSettings, compact = true))
            assertEquals("0.15 in", formatMetricValue(0.15 * 25.4, MetricKind.RAIN, inSettings, compact = false))
            assertEquals("7.87 in", formatMetricValue(200.0, MetricKind.RAIN, inSettings, compact = false))
            assertEquals("10.0 in", formatMetricValue(10.0 * 25.4, MetricKind.RAIN, inSettings, compact = false))

            // UTC+05:30 custom offset timezone resolves properly instead of falling back to UTC
            val kolkataOffsetTz = cityTimeZone("UTC+05:30")
            assertEquals(19_800_000, kolkataOffsetTz.rawOffset)
            // 2026-12-23T00:00:00Z -> 05:30 in UTC+05:30
            assertEquals("05:30", formatClockTime(1_797_984_000_000L, "UTC+05:30", use24Hour = true))
            assertEquals(5, localHourOfDay(1_797_984_000_000L, "UTC+05:30"))
            assertEquals(
                "05:30",
                io.github.brunoalumn.skysplit.ui.accuracy.formatShortTime(1_797_984_000_000L, "UTC+05:30", use24Hour = true),
            )

            // RTL BiDi LRI..PDI isolation for signed deltas and non-temp half-spreads
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            val signedTempPos = formatSignedDelta(1.5, MetricKind.TEMP, mmSettings)
            val signedTempNeg = formatSignedDelta(-1.5, MetricKind.TEMP, mmSettings)
            val signedRainNeg = formatSignedDelta(-1.2, MetricKind.RAIN, mmSettings)
            assertTrue(signedTempPos.startsWith("\u2066") && signedTempPos.endsWith("\u2069"), "Expected BiDi isolate: $signedTempPos")
            assertTrue(signedTempNeg.startsWith("\u2066") && signedTempNeg.endsWith("\u2069"), "Expected BiDi isolate: $signedTempNeg")
            assertTrue(signedRainNeg.startsWith("\u2066") && signedRainNeg.endsWith("\u2069"), "Expected BiDi isolate: $signedRainNeg")

            val windEnv = MetricEnvelope(10.0, 8.0, 12.0, 4.0, 3)
            val rainEnv = MetricEnvelope(2.0, 1.0, 3.0, 2.0, 3)
            val cloudEnv = MetricEnvelope(50.0, 30.0, 70.0, 40.0, 3)
            val halfWind = formatHalfSpread(windEnv, MetricKind.WIND, mmSettings)
            val halfRain = formatHalfSpread(rainEnv, MetricKind.RAIN, mmSettings)
            val halfCloud = formatHalfSpread(cloudEnv, MetricKind.CLOUDS, mmSettings)
            assertTrue(halfWind.startsWith("\u2066") && halfWind.endsWith("\u2069"), "Expected BiDi isolate: $halfWind")
            assertTrue(halfRain.startsWith("\u2066") && halfRain.endsWith("\u2069"), "Expected BiDi isolate: $halfRain")
            assertTrue(halfCloud.startsWith("\u2066") && halfCloud.endsWith("\u2069"), "Expected BiDi isolate: $halfCloud")
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `unified editorial clock grammar matches across chart axis and Insights`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            // 2026-12-23T00:00:00Z (Wednesday)
            val wedMidnight = 1_797_984_000_000L
            val hourMs = ForecastAligner.HOUR_MILLIS

            assertEquals("6 AM", formatChartAxisHour(wedMidnight + 6 * hourMs, "UTC", use24Hour = false))
            assertEquals("12 PM", formatChartAxisHour(wedMidnight + 12 * hourMs, "UTC", use24Hour = false))
            assertEquals("06:00", formatChartAxisHour(wedMidnight + 6 * hourMs, "UTC", use24Hour = true))

            assertEquals("Wed 5 AM", formatEditorialDayAndTime(wedMidnight + 5 * hourMs, "UTC", use24Hour = false))
            assertEquals("Wed 05:00", formatEditorialDayAndTime(wedMidnight + 5 * hourMs, "UTC", use24Hour = true))

            assertEquals(
                "Wed 9 AM–6 PM",
                formatEditorialTimeRange(wedMidnight + 9 * hourMs, wedMidnight + 18 * hourMs, "UTC", use24Hour = false),
            )
            assertEquals(
                "Wed 09:00–18:00",
                formatEditorialTimeRange(wedMidnight + 9 * hourMs, wedMidnight + 18 * hourMs, "UTC", use24Hour = true),
            )
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `model palette uses distinct cohesive hues across all seven models`() {
        val lightColors = WeatherModel.entries.map { it.lightColorArgb }.toSet()
        val darkColors = WeatherModel.entries.map { it.darkColorArgb }.toSet()
        assertEquals(WeatherModel.entries.size, lightColors.size)
        assertEquals(WeatherModel.entries.size, darkColors.size)
        assertEquals(0xFF16A394, WeatherModel.ICON.lightColorArgb)
        assertEquals(0xFF5C8A3C, WeatherModel.GEM.lightColorArgb)
        assertEquals(0xFFE05A2B, WeatherModel.GFS.lightColorArgb)
        assertEquals(0xFFD49B00, WeatherModel.METEO_FRANCE.lightColorArgb)
    }
}
