package io.github.brunoalumn.skysplit.ui.models

import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.MetricEnvelope
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WindUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Locale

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
}
