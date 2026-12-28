package io.github.brunoalumn.skysplit.ui.models

import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.SevereWeatherEngine
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisoryKind
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.ui.radar.formatRadarAttributionLines
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class Pass25CraftParityTest {

    private val baseMillis = 499_445L * ForecastAligner.HOUR_MILLIS

    @Test
    fun `truncateAtWordBoundary never cuts mid-word, strips trailing connectors, and keeps NBSP units atomic`() {
        // Long advisory description truncates cleanly at whole word before ellipsis
        val longDesc = "Dangerous blowing snow and near-zero visibility expected along exposed corridors"
        val truncated = truncateAtWordBoundary(longDesc, maxChars = 42)
        assertTrue(truncated.endsWith("…"), "Expected ellipsis: $truncated")
        assertTrue(truncated.length <= 42, "Exceeded budget: $truncated (${truncated.length})")
        assertEquals("Dangerous blowing snow and near-zero…", truncated)

        // Trailing punctuation / middot before truncation cut is stripped cleanly
        assertEquals(
            "Gusts up to 58\u00A0mph…",
            truncateAtWordBoundary("Gusts up to 58\u00A0mph · around 12:00\u00A0PM", maxChars = 21),
        )
        assertEquals(
            "Arctic air −28°…",
            truncateAtWordBoundary("Arctic air −28°, gusts 58\u00A0mph", maxChars = 17),
        )

        // Non-breaking unit pair `58\u00A0mph` is never split between 58 and mph
        val unitText = bindNonBreakingWeatherUnits("Gusts up to 58 mph expected")
        val unitTruncated = truncateAtWordBoundary(unitText, maxChars = 16)
        assertFalse(unitTruncated.contains("58…"), "Unit pair split mid-token: $unitTruncated")
        assertEquals("Gusts up to…", unitTruncated)

        // Exact fit or shorter returns untouched without ellipsis
        assertEquals("Short alert", truncateAtWordBoundary("Short alert", maxChars = 20))
        assertEquals("Exact", truncateAtWordBoundary("Exact", maxChars = 5))
        assertEquals("", truncateAtWordBoundary("   ", maxChars = 10))
    }

    @Test
    fun `formatCollapsedAdvisoryDisplay preserves Until clock inline at 1x and stacks without dangling middots at 2x`() {
        val official = WeatherAdvisory(
            id = "nws:blizzard",
            kind = WeatherAdvisoryKind.OFFICIAL,
            severity = WeatherAdvisorySeverity.EXTREME,
            title = "Blizzard Warning",
            summary = "Dangerous blowing snow and near-zero visibility expected along exposed corridors · Until 9:00 PM",
            source = "NWS",
            onsetMillis = baseMillis,
            expiresMillis = baseMillis + 9L * ForecastAligner.HOUR_MILLIS,
            isOfficial = true,
        )

        val (splitBody, splitExpiry) = splitAdvisorySummaryAndExpiry(
            advisory = official,
            timeZoneId = "UTC",
            use24Hour = false,
        )
        assertEquals(
            "Dangerous blowing snow and near-zero visibility expected along exposed corridors",
            splitBody,
        )
        assertEquals("Until 9:00 PM", splitExpiry)

        // Narrow 360dp 1.0x: truncates body cleanly at word boundary while keeping `Until 9:00\u00A0PM` intact
        val compact1x = formatCollapsedAdvisoryDisplay(
            advisory = official,
            timeZoneId = "UTC",
            use24Hour = false,
            fontScale = 1.0f,
            availableWidthDp = 250f,
        )
        assertEquals(1, compact1x.bodyLines.size)
        assertTrue(compact1x.bodyLines[0].endsWith("…"))
        assertFalse(compact1x.bodyLines[0].endsWith("·…"))
        assertFalse(compact1x.bodyLines[0].contains("visib…"))
        assertEquals("Until 9:00\u00A0PM", compact1x.inlineExpiry)
        assertNull(compact1x.stackedExpiry)

        // 360dp 2.0x: moves expiry onto its own stacked line with zero dangling middots
        val scaled2x = formatCollapsedAdvisoryDisplay(
            advisory = official,
            timeZoneId = "UTC",
            use24Hour = false,
            fontScale = 2.0f,
            availableWidthDp = 250f,
        )
        assertNull(scaled2x.inlineExpiry)
        assertEquals("Until 9:00\u00A0PM", scaled2x.stackedExpiry)
        assertTrue(scaled2x.bodyLines.none { it.contains(" · ") || it.endsWith("·") || it.startsWith("·") })

        // Consensus advisory with internal `· 5/6 models` splits cleanly at 2.0x
        val consensus = WeatherAdvisory(
            id = "consensus:wind:1",
            kind = WeatherAdvisoryKind.WIND_GUSTS,
            severity = WeatherAdvisorySeverity.EXTREME,
            title = "Extreme wind gusts",
            summary = "Gusts up to 58 mph around 12:00 PM · 6/6 models",
            source = "Consensus",
            onsetMillis = baseMillis,
            expiresMillis = baseMillis + 3L * ForecastAligner.HOUR_MILLIS,
            isOfficial = false,
        )
        val consensus2x = formatCollapsedAdvisoryDisplay(
            advisory = consensus,
            timeZoneId = "UTC",
            use24Hour = false,
            fontScale = 2.0f,
            availableWidthDp = 250f,
        )
        assertEquals(2, consensus2x.bodyLines.size)
        assertEquals("Gusts up to 58\u00A0mph around 12:00\u00A0PM", consensus2x.bodyLines[0])
        assertEquals("6/6 models", consensus2x.bodyLines[1])
    }

    @Test
    fun `formatWrappedMetadataLines and formatRadarAttributionLines prevent dangling middots at 2x`() {
        // Below 1.5x preserves single-line `A · B` with non-breaking units
        assertEquals(
            listOf("Madrid · Last 30 days"),
            formatWrappedMetadataLines(listOf("Madrid", "Last 30 days"), fontScale = 1.0f),
        )
        assertEquals(
            listOf("Cells → NE · 25\u00A0mph"),
            formatWrappedMetadataLines(listOf("Cells → NE", "25 mph"), fontScale = 1.0f),
        )

        // At >= 1.5x splits into vertical separator-free lines (zero dangling middots)
        assertEquals(
            listOf("San Sebastián de los Reyes", "Last 30 days"),
            formatWrappedMetadataLines(listOf("San Sebastián de los Reyes", "Last 30 days"), fontScale = 2.0f),
        )
        assertEquals(
            listOf("Verified automatically at 6\u00A0h, 12\u00A0h, and 24\u00A0h lead times", "Next check 3:00\u00A0PM"),
            formatWrappedMetadataLines(
                listOf("Verified automatically at 6 h, 12 h, and 24 h lead times", "Next check 3:00 PM"),
                fontScale = 2.0f,
            ),
        )
        assertEquals(
            listOf("Online", "14\u00A0ms"),
            splitMiddotSeparatedLines("Online · 14 ms", fontScale = 2.0f),
        )

        // Radar attribution lines keep 1-line compact format at 1.0x and split cleanly at 2.0x
        assertEquals(
            listOf("Past 2\u00A0h · +30 min forecast · RainViewer · OSM"),
            formatRadarAttributionLines("Past 2 h · +30 min forecast", fontScale = 1.0f),
        )
        assertEquals(
            listOf("Past 2\u00A0h (+30 min forecast)", "RainViewer · OSM"),
            formatRadarAttributionLines("Past 2 h · +30 min forecast", fontScale = 2.0f),
        )
    }

    @Test
    fun `hour unit spacing parity and rainfall advisory sentence casing match across surfaces`() {
        // Non-breaking space binds every canonical hour horizon (48 h, 24 h, 12 h, 6 h, 3 h, 2 h, 1 h)
        assertEquals(
            "48\u00A0h · 24\u00A0h · 12\u00A0h · 6\u00A0h · 3\u00A0h · 2\u00A0h · 1\u00A0h",
            bindNonBreakingWeatherUnits("48 h · 24 h · 12 h · 6 h · 3 h · 2 h · 1 h"),
        )

        // Pressure front markers use non-breaking `hPa` and `3\u00A0h` / `6\u00A0h`
        val city = City(
            id = "us:msp",
            name = "Minneapolis",
            country = "United States",
            countryCode = "US",
            latitude = 44.9778,
            longitude = -93.2650,
            timeZoneId = "UTC",
        )
        val comp = ConsensusEngine.compute(
            city = city,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to ModelForecast(
                    model = WeatherModel.ECMWF,
                    fetchedAtMillis = baseMillis,
                    points = (0 until 24).map { h ->
                        ForecastPoint(
                            epochMillis = baseMillis + h * ForecastAligner.HOUR_MILLIS,
                            temperatureC = 14.0,
                            precipitationMm = if (h == 4) 11.0 else 0.0,
                            pressureHpa = if (h in 8..14) 1020.0 - (h - 7) * 2.5 else 1020.0,
                        )
                    },
                ),
            ),
            enabledModels = setOf(WeatherModel.ECMWF),
            nowMillis = baseMillis,
        )

        val history = ConsensusEngine.pressureHistory48h(comp.hourly)!!
        assertTrue(history.frontMarkers.isNotEmpty())
        assertTrue(
            history.frontMarkers.all { it.label.contains("\u00A0h") && !it.label.contains("/ 3h") && !it.label.contains("/ 6h") },
            "Expected non-breaking hour spacing in front markers: ${history.frontMarkers.map { it.label }}",
        )

        // Heavy rainfall advisory description uses clean mid-sentence lowercase `(up to ...)`
        val advisories = SevereWeatherEngine.evaluate(
            comparison = comp,
            nowMillis = baseMillis,
            precipUnit = PrecipUnit.INCHES,
            clockFormat = ClockFormat.H12,
            locale = Locale.US,
        )
        val rainAdvisory = advisories.first { it.kind == WeatherAdvisoryKind.HEAVY_RAIN }
        assertTrue(rainAdvisory.summary.startsWith("Up to "), "Summary should remain sentence-initial: ${rainAdvisory.summary}")
        val rainDesc = rainAdvisory.description!!
        assertTrue(
            rainDesc.contains("(up to "),
            "Mid-sentence parenthetical must be lowercase `(up to ...)`: $rainDesc",
        )
        assertFalse(rainDesc.contains("(Up to "))
    }
}
