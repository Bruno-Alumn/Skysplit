package io.github.brunoalumn.skysplit.ui.models

import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.data.DebugDemoSeeding
import io.github.brunoalumn.skysplit.ui.shell.resolveBottomChromeClearanceDp
import io.github.brunoalumn.skysplit.ui.shell.resolveBottomScrimHeightDp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale
import kotlin.math.abs

class ImperialStressAndChromeCraftTest {

    private val imperialSettings = AppSettings(
        tempUnit = TempUnit.FAHRENHEIT,
        windUnit = WindUnit.MPH,
        precipUnit = PrecipUnit.INCHES,
        pressureUnit = PressureUnit.INHG,
        clockFormat = ClockFormat.H12,
    )

    @Test
    fun `buildImperialStressComparison covers extreme Fahrenheit, mph, inches, inHg, and 12PM clock smoothly`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val comp = DebugDemoSeeding.buildImperialStressComparison(1_797_984_000_000L)
            assertEquals("Minneapolis", comp.city.name)
            assertEquals("America/Chicago", comp.city.timeZoneId)
            assertEquals(6, comp.models.size)
            assertTrue(comp.hourly.size >= 156, "Expected 7-day horizon from noon, got ${comp.hourly.size}")
            assertEquals(7, comp.days.size)

            val h0 = comp.current
            assertNotNull(h0)
            // Hour 0 anchored at 12:00 PM local time
            assertEquals(
                "12:00 PM",
                formatClockTime(h0!!.epochMillis, comp.city.timeZoneId, use24Hour = false),
            )
            // Hour 0 extreme cold (-18°F), 29.92 inHg sea-level pressure, and 42 mph wind
            assertEquals("\u221218°", formatTemperature(h0.temperatureC!!.median, TempUnit.FAHRENHEIT))
            assertEquals("29.92 inHg", formatPressure(h0.pressureHpa!!, PressureUnit.INHG))
            assertEquals("42 mph", formatMetricValue(h0.windSpeedMs!!.median, MetricKind.WIND, imperialSettings))

            // 7-day range spans -18°F up to 104°F with smooth continuity (no cliff across hour 48)
            val maxTempC = comp.hourly.mapNotNull { it.temperatureC?.median }.maxOrNull()!!
            assertEquals("104°", formatTemperature(maxTempC, TempUnit.FAHRENHEIT))
            for (i in 1 until comp.hourly.size) {
                val prev = comp.hourly[i - 1].temperatureC!!.median
                val curr = comp.hourly[i].temperatureC!!.median
                assertTrue(
                    abs(curr - prev) < 6.0,
                    "Expected smooth hourly curve at hour $i, jumped from $prev to $curr",
                )
            }

            // 24h rain accumulation = 0.85 in; single-hour burst at hour 24 = 0.85 in
            val totals24h = comp.rainTimeline?.totals24h
            assertNotNull(totals24h)
            assertEquals(
                "0.85 in",
                Formatters.formatPrecipitation(totals24h!!.medianTotalMm, PrecipUnit.INCHES),
            )
            val burstHour = comp.hourly[24].precipitationMm?.median!!
            assertEquals("0.85", formatMetricValue(burstHour, MetricKind.RAIN, imperialSettings, compact = true))

            // Share Card Imperial hero, 12h ticks, and footer format cleanly
            assertEquals(
                "\u221218°",
                ShareCardRenderer.formatPosterHeroValue(comp, MetricKind.TEMP, imperialSettings),
            )
            val footer = ShareCardRenderer.buildPosterFooter(comp, MetricKind.TEMP, imperialSettings, use24Hour = false)
            assertTrue(footer.contains("AM") || footer.contains("PM"), "Expected 12h clock in footer: $footer")
            assertTrue(footer.contains("5/6 models see rain"), "Expected rain ratio in footer: $footer")
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `computeDaysAheadTempColumnWidthDp prevents clipping and preserves thermal rail alignment for -18 to 104`() {
        // Normal metric labels keep compact 38dp baseline at 1.0x
        assertEquals(38f, computeDaysAheadTempColumnWidthDp(26f, fontScale = 1.0f, twoLine = false), 1e-4f)
        // Wide Imperial labels (-18° / 104°) expand cleanly with 4dp breathing room
        assertEquals(48f, computeDaysAheadTempColumnWidthDp(44f, fontScale = 1.0f, twoLine = false), 1e-4f)
        // Two-line 2.0x layout honors measured width above scaled minimum so wide rows never shift the rail
        val twoLineWide = computeDaysAheadTempColumnWidthDp(68f, fontScale = 2.0f, twoLine = true)
        assertEquals(72f, twoLineWide, 1e-4f)
        // Caps and invalid inputs clamp safely
        assertEquals(64f, computeDaysAheadTempColumnWidthDp(999f, fontScale = 1.0f, twoLine = false), 1e-4f)
        assertEquals(92f, computeDaysAheadTempColumnWidthDp(999f, fontScale = 2.0f, twoLine = true), 1e-4f)
        assertEquals(38f, computeDaysAheadTempColumnWidthDp(Float.NaN, fontScale = Float.NaN, twoLine = false), 1e-4f)
    }

    @Test
    fun `shouldStackAtmosphereGrid protects 29_92 inHg readout on narrow and scaled displays`() {
        // 360dp phone (324dp content width) stacks for both hPa and inHg
        assertTrue(shouldStackAtmosphereGrid(324f, 1.0f, PressureUnit.INHG))
        assertTrue(shouldStackAtmosphereGrid(324f, 1.0f, PressureUnit.HPA))
        // 412dp phone (376dp content width) stays 2x2 at 1.0x, but stacks at 1.3x for wide inHg
        assertFalse(shouldStackAtmosphereGrid(376f, 1.0f, PressureUnit.INHG))
        assertTrue(shouldStackAtmosphereGrid(376f, 1.3f, PressureUnit.INHG))
        assertFalse(shouldStackAtmosphereGrid(376f, 1.3f, PressureUnit.HPA))
        // Any unit stacks at >= 1.5x font scale
        assertTrue(shouldStackAtmosphereGrid(500f, 1.5f, PressureUnit.HPA))
        assertTrue(shouldStackAtmosphereGrid(500f, 2.0f, PressureUnit.INHG))
    }

    @Test
    fun `modelsMetricTabEdgeFadeAlphas and width show zero fade when all tabs fit and smooth 4-stop fade on overflow`() {
        // Zero fade when all 5 tabs fit (wide screens & 360dp 1.0x) or before layout
        assertEquals(0f to 0f, modelsMetricTabEdgeFadeAlphas(scrollValue = 0, maxScrollValue = 0))
        assertEquals(0f to 0f, modelsMetricTabEdgeFadeAlphas(scrollValue = 0, maxScrollValue = Int.MAX_VALUE))
        assertEquals(0f to 0f, modelsMetricTabEdgeFadeAlphas(scrollValue = 12, maxScrollValue = -1))

        // Overflowing 360dp 2.0x strip: trailing fade only at start, both mid-scroll, leading only at end
        assertEquals(0f to 1f, modelsMetricTabEdgeFadeAlphas(scrollValue = 0, maxScrollValue = 140))
        assertEquals(1f to 1f, modelsMetricTabEdgeFadeAlphas(scrollValue = 70, maxScrollValue = 140))
        assertEquals(1f to 0f, modelsMetricTabEdgeFadeAlphas(scrollValue = 140, maxScrollValue = 140))
        val (partialStart, partialEnd) = modelsMetricTabEdgeFadeAlphas(scrollValue = 12, maxScrollValue = 140, fadeRampPx = 24f)
        assertEquals(0.5f, partialStart, 1e-4f)
        assertEquals(1f, partialEnd, 1e-4f)

        // Width scales smoothly from 38dp at 1.0x to 52dp at 2.0x
        assertEquals(38f, modelsMetricTabFadeWidthDp(1.0f), 1e-4f)
        assertEquals(52f, modelsMetricTabFadeWidthDp(2.0f), 1e-4f)
        assertEquals(38f, modelsMetricTabFadeWidthDp(Float.NaN), 1e-4f)
    }

    @Test
    fun `shouldUseModelsMetricGrid activates 2-column grid only on narrow widths at 1_8x+ and preserves single row on 1x and 701dp`() {
        // 360dp narrow phone: single row at 1.0x and 1.5x (preserving 4-stop fade), 2-col grid at 1.8x and 2.0x
        assertFalse(shouldUseModelsMetricGrid(availableWidthDp = 360f, fontScale = 1.0f))
        assertFalse(shouldUseModelsMetricGrid(availableWidthDp = 360f, fontScale = 1.5f))
        assertTrue(shouldUseModelsMetricGrid(availableWidthDp = 360f, fontScale = 1.8f))
        assertTrue(shouldUseModelsMetricGrid(availableWidthDp = 360f, fontScale = 2.0f))

        // 411dp standard phone: single row at 1.0x and 1.5x, 2-col grid at 1.8x and 2.0x
        assertFalse(shouldUseModelsMetricGrid(availableWidthDp = 411f, fontScale = 1.0f))
        assertFalse(shouldUseModelsMetricGrid(availableWidthDp = 411f, fontScale = 1.5f))
        assertTrue(shouldUseModelsMetricGrid(availableWidthDp = 411f, fontScale = 1.8f))
        assertTrue(shouldUseModelsMetricGrid(availableWidthDp = 411f, fontScale = 2.0f))

        // 500dp breakpoint and 701dp unfolded foldable: always single-row horizontal bar
        assertFalse(shouldUseModelsMetricGrid(availableWidthDp = 500f, fontScale = 2.0f))
        assertFalse(shouldUseModelsMetricGrid(availableWidthDp = 701f, fontScale = 1.0f))
        assertFalse(shouldUseModelsMetricGrid(availableWidthDp = 701f, fontScale = 1.5f))
        assertFalse(shouldUseModelsMetricGrid(availableWidthDp = 701f, fontScale = 1.8f))
        assertFalse(shouldUseModelsMetricGrid(availableWidthDp = 701f, fontScale = 2.0f))

        // Non-finite inputs fail safe to single row
        assertFalse(shouldUseModelsMetricGrid(availableWidthDp = Float.NaN, fontScale = 2.0f))
        assertFalse(shouldUseModelsMetricGrid(availableWidthDp = 360f, fontScale = Float.NaN))
    }

    @Test
    fun `bottom chrome clearance exceeds paper scrim at both 1x and 2x and collapses for side rail`() {
        val scrim1x = resolveBottomScrimHeightDp(1.0f)
        val clear1x = resolveBottomChromeClearanceDp(usesSideRail = false, fontScale = 1.0f)
        assertTrue(clear1x >= scrim1x + 16f, "1x clearance ($clear1x) must clear scrim ($scrim1x) with breathing room")

        val scrim2x = resolveBottomScrimHeightDp(2.0f)
        val clear2x = resolveBottomChromeClearanceDp(usesSideRail = false, fontScale = 2.0f)
        assertTrue(clear2x >= scrim2x + 16f, "2x clearance ($clear2x) must clear scrim ($scrim2x) with breathing room")
        assertTrue(clear2x > clear1x)

        assertEquals(24f, resolveBottomChromeClearanceDp(usesSideRail = true, fontScale = 1.0f), 1e-4f)
        assertEquals(24f, resolveBottomChromeClearanceDp(usesSideRail = true, fontScale = 2.0f), 1e-4f)
    }

    @Test
    fun `SevereAdvisoryStrip container style stays light and typographic at 1x and 2x`() {
        val light1x = resolveAdvisoryContainerStyle(isDark = false, fontScale = 1.0f)
        val light2x = resolveAdvisoryContainerStyle(isDark = false, fontScale = 2.0f)
        val dark1x = resolveAdvisoryContainerStyle(isDark = true, fontScale = 1.0f)
        val dark2x = resolveAdvisoryContainerStyle(isDark = true, fontScale = 2.0f)

        assertTrue(light2x.fillAlpha <= light1x.fillAlpha && light2x.fillAlpha <= 0.05f)
        assertTrue(dark2x.fillAlpha <= dark1x.fillAlpha && dark2x.fillAlpha <= 0.085f)
        assertTrue(light2x.verticalPaddingDp < light1x.verticalPaddingDp)
        assertTrue(dark2x.headerRowGapDp < dark1x.headerRowGapDp)
        assertTrue(light1x.accentRailWidthDp in 2f..3f)
        assertEquals(14f, light1x.warningGlyphDp, 1e-4f)
        assertEquals(21f, light2x.warningGlyphDp, 1e-4f)
        assertEquals(12f, dark1x.chevronGlyphDp, 1e-4f)
        assertEquals(18f, dark2x.chevronGlyphDp, 1e-4f)
        assertEquals(light2x.warningGlyphDp, resolveAdvisoryContainerStyle(isDark = false, fontScale = 3.0f).warningGlyphDp, 1e-4f)
    }

    @Test
    fun `bindNonBreakingWeatherUnits keeps 12h AM PM, weather labels, and Imperial units glued across foldable and 2x wraps`() {
        assertEquals(
            "Gusts\u00A058\u00A0mph",
            bindNonBreakingWeatherUnits("Gusts 58 mph"),
        )
        assertEquals(
            "From WSW (245°) · gusts\u00A058\u00A0mph",
            bindNonBreakingWeatherUnits("From WSW (245°) · gusts 58 mph"),
        )
        assertEquals(
            "Wind chill\u00A0\u221228° around 1\u00A0PM",
            bindNonBreakingWeatherUnits("Wind chill \u221228° around 1 PM"),
        )
        assertEquals(
            "Feels like\u00A0104° around 3\u00A0PM",
            bindNonBreakingWeatherUnits("Feels like 104° around 3 PM"),
        )
        assertEquals(
            "Until Mon 12:00\u00A0PM",
            bindNonBreakingWeatherUnits("Until Mon 12:00 PM"),
        )
        assertEquals(
            "Gusts up to 58\u00A0mph around 12:00\u00A0AM · 5/6 models",
            bindNonBreakingWeatherUnits("Gusts up to 58 mph around 12:00 AM · 5/6 models"),
        )
        assertEquals(
            "29.92\u00A0inHg · Up to 0.85\u00A0in/h · 6\u00A0h",
            bindNonBreakingWeatherUnits("29.92 inHg · Up to 0.85 in/h · 6 h"),
        )
        assertEquals(
            "Peak\u00A08.4 12:00\u00A0PM · PM2.5\u00A018.4\u00A0µg/m³",
            bindNonBreakingWeatherUnits("Peak 8.4 12:00 PM · PM2.5 18.4 µg/m³"),
        )
        assertEquals(
            "H\u00A014° · L\u00A0\u221218° · Rain\u00A00.85\u00A0in · Snow\u00A0~4.2\u00A0in",
            bindNonBreakingWeatherUnits("H 14° · L \u221218° · Rain 0.85 in · Snow ~4.2 in"),
        )
        // Prose words not followed by a numeric value stay standard ASCII spaces
        assertEquals(
            "Rain in Minneapolis",
            bindNonBreakingWeatherUnits("Rain in Minneapolis"),
        )
    }

    @Test
    fun `formatWidthAwareMetadataLines keeps Gusts 58 mph atomic with zero dangling middots in 701dp foldable pane`() {
        val heroParts = listOf(
            "H 14° · L \u221218°",
            "6 models: \u221220.2°–\u221215.7°",
            "Gusts 58 mph",
        )

        // Narrow 701dp unfolded foldable left pane (~300dp content width) at 1.0x:
        // wraps Gusts\u00A058\u00A0mph cleanly onto line 2 without orphaning `58 mph` or leaving a trailing middot
        val foldableLines = formatWidthAwareMetadataLines(
            parts = heroParts,
            availableWidthDp = 300f,
            fontScale = 1.0f,
        )
        assertEquals(2, foldableLines.size, "Expected clean 2-line wrap on 701dp foldable: $foldableLines")
        assertEquals("H\u00A014° · L\u00A0\u221218°  ·  6 models: \u221220.2°–\u221215.7°", foldableLines[0])
        assertEquals("Gusts\u00A058\u00A0mph", foldableLines[1])
        assertTrue(foldableLines.none { it.endsWith("·") || it.startsWith("·") })

        // Wide pane (~420dp at 1.0x) keeps all 3 segments on a single line with non-breaking gusts
        val wideLines = formatWidthAwareMetadataLines(
            parts = heroParts,
            availableWidthDp = 420f,
            fontScale = 1.0f,
        )
        assertEquals(1, wideLines.size)
        assertTrue(wideLines[0].contains("Gusts\u00A058\u00A0mph"))

        // 2.0x accessibility font scale stacks every segment cleanly with zero dangling middots
        val scaled2x = formatWidthAwareMetadataLines(
            parts = heroParts,
            availableWidthDp = 324f,
            fontScale = 2.0f,
        )
        assertEquals(
            listOf(
                "H\u00A014° · L\u00A0\u221218°",
                "6 models: \u221220.2°–\u221215.7°",
                "Gusts\u00A058\u00A0mph",
            ),
            scaled2x,
        )
    }

    @Test
    fun `SevereAdvisoryStrip keeps multi-advisory source tag and count atomic and expands detail lines at 2x`() {
        assertEquals("CONSENSUS", formatAdvisorySourceWithCount("CONSENSUS", extraCount = 0))
        assertEquals("CONSENSUS\u00A0·\u00A0+2", formatAdvisorySourceWithCount("CONSENSUS", extraCount = 2))
        assertEquals("NWS\u00A0·\u00A0+1", formatAdvisorySourceWithCount("NWS", extraCount = 1))

        assertEquals(5, resolveAdvisoryDetailMaxLines(1.0f))
        assertEquals(8, resolveAdvisoryDetailMaxLines(1.5f))
        assertEquals(8, resolveAdvisoryDetailMaxLines(2.0f))
        assertEquals(5, resolveAdvisoryDetailMaxLines(Float.NaN))
    }
}
