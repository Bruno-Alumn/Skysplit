package io.github.brunoalumn.skysplit.ui.sheets

import io.github.brunoalumn.skysplit.ui.theme.sheetSurface
import androidx.compose.ui.graphics.luminance
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SheetA11yLayoutTest {

    @Test
    fun `resolveSegmentedStripLayout preserves single row at 1x on phone and foldable`() {
        val appearance = listOf("System", "Light", "True Black")
        val wind = listOf("km/h", "mph", "kt", "m/s")
        val pressure = listOf("hPa", "inHg", "mmHg")
        val clock = listOf("System", "12 h", "24 h")
        val temp = listOf("°C", "°F")
        val aqi = listOf("EAQI", "US AQI")

        // Standard phone sheet inner width (~363dp at 411dp window)
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(appearance, 363f, 1.0f))
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(wind, 363f, 1.0f))
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(pressure, 363f, 1.0f))
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(clock, 363f, 1.0f))
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(temp, 363f, 1.0f))
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(aqi, 363f, 1.0f))
    }

    @Test
    fun `resolveSegmentedStripLayout wraps multi-option strips on phones at 2x and keeps single row on 701dp foldable`() {
        val appearance = listOf("System", "Light", "True Black")
        val wind = listOf("km/h", "mph", "kt", "m/s")
        val pressure = listOf("hPa", "inHg", "mmHg")
        val temp = listOf("°C", "°F")
        val aqi = listOf("EAQI", "US AQI")

        // 411dp phone -> 363dp inner width at 2.0x
        assertEquals(SegmentedStripLayoutMode.TWO_COLUMN_GRID, resolveSegmentedStripLayout(appearance, 363f, 2.0f))
        assertEquals(SegmentedStripLayoutMode.TWO_COLUMN_GRID, resolveSegmentedStripLayout(wind, 363f, 2.0f))
        assertEquals(SegmentedStripLayoutMode.TWO_COLUMN_GRID, resolveSegmentedStripLayout(pressure, 363f, 2.0f))
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(temp, 363f, 2.0f))
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(aqi, 363f, 2.0f))

        // 360dp narrow phone -> 312dp inner width at 2.0x
        assertEquals(SegmentedStripLayoutMode.TWO_COLUMN_GRID, resolveSegmentedStripLayout(appearance, 312f, 2.0f))
        assertEquals(SegmentedStripLayoutMode.TWO_COLUMN_GRID, resolveSegmentedStripLayout(wind, 312f, 2.0f))
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(aqi, 312f, 2.0f))

        // 701dp unfolded foldable -> 600dp sheet maxWidth - 48dp padding = 552dp inner width at 2.0x
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(appearance, 552f, 2.0f))
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(wind, 552f, 2.0f))
        assertEquals(SegmentedStripLayoutMode.SINGLE_ROW, resolveSegmentedStripLayout(pressure, 552f, 2.0f))
    }

    @Test
    fun `resolveSegmentedStripLayout falls back to single column stack when even two columns would wrap mid-word`() {
        val longOptions = listOf("Very Long Label One", "Very Long Label Two", "Third")
        assertEquals(
            SegmentedStripLayoutMode.SINGLE_COLUMN_STACK,
            resolveSegmentedStripLayout(longOptions, 280f, 2.0f),
        )
        val longPair = listOf("European AQI Scale", "United States AQI")
        assertEquals(
            SegmentedStripLayoutMode.SINGLE_COLUMN_STACK,
            resolveSegmentedStripLayout(longPair, 280f, 2.0f),
        )
    }

    @Test
    fun `shouldStackSheetAccessory triggers at 1_5x font scale or narrow cover widths`() {
        assertFalse(shouldStackSheetAccessory(fontScale = 1.0f, availableWidthDp = 411f))
        assertFalse(shouldStackSheetAccessory(fontScale = 1.3f, availableWidthDp = 360f))
        assertTrue(shouldStackSheetAccessory(fontScale = 1.5f, availableWidthDp = 411f))
        assertTrue(shouldStackSheetAccessory(fontScale = 2.0f, availableWidthDp = 701f))
        assertTrue(shouldStackSheetAccessory(fontScale = 1.0f, availableWidthDp = 320f))
    }

    @Test
    fun `formatModelMetadataLines keeps inline middot below 1_5x and splits cleanly at 1_5x and above`() {
        assertEquals(
            listOf("Deutscher Wetterdienst · 2–11 km"),
            formatModelMetadataLines("Deutscher Wetterdienst", "2–11 km", fontScale = 1.0f),
        )
        assertEquals(
            listOf("Deutscher Wetterdienst · 2–11 km"),
            formatModelMetadataLines("Deutscher Wetterdienst", "2–11 km", fontScale = 1.35f),
        )
        assertEquals(
            listOf("Deutscher Wetterdienst", "2–11 km"),
            formatModelMetadataLines("Deutscher Wetterdienst", "2–11 km", fontScale = 1.5f),
        )
        assertEquals(
            listOf("Norwegian Meteorological Institute", "1–9 km"),
            formatModelMetadataLines("Norwegian Meteorological Institute", "1–9 km", fontScale = 2.0f),
        )
        assertEquals(
            listOf("ECMWF"),
            formatModelMetadataLines("ECMWF", "  ", fontScale = 2.0f),
        )
        assertEquals(
            listOf("25 km"),
            formatModelMetadataLines(" ", "25 km", fontScale = 1.0f),
        )
    }

    @Test
    fun `resolveCitySheetRowMetrics unifies leading gutter with location icon and scales micro-glyphs cleanly at 2x`() {
        val m1x = resolveCitySheetRowMetrics(1.0f)
        val m15x = resolveCitySheetRowMetrics(1.5f)
        val m2x = resolveCitySheetRowMetrics(2.0f)
        val mExtreme = resolveCitySheetRowMetrics(3.0f)
        val mNaN = resolveCitySheetRowMetrics(Float.NaN)

        // Leading gutter always matches Current location glyph width so every row shares one vertical spine
        assertEquals(m1x.locationGlyphDp, m1x.leadingGutterWidthDp, 1e-4f)
        assertEquals(m15x.locationGlyphDp, m15x.leadingGutterWidthDp, 1e-4f)
        assertEquals(m2x.locationGlyphDp, m2x.leadingGutterWidthDp, 1e-4f)

        // 1.0x stays refined
        assertEquals(18f, m1x.leadingGutterWidthDp, 1e-4f)
        assertEquals(8f, m1x.activeDotDp, 1e-4f)
        assertEquals(6f, m1x.agreementDotDp, 1e-4f)
        assertEquals(16f, m1x.removeGlyphDp, 1e-4f)
        assertEquals(18f, m1x.searchGlyphDp, 1e-4f)
        assertEquals(16f, m1x.searchClearGlyphDp, 1e-4f)
        assertEquals(16f, m1x.searchSpinnerDp, 1e-4f)
        assertEquals(6.5f, m1x.errorDotDp, 1e-4f)

        // 2.0x scales search magnifier, clear X, agreement dot, active dot, and remove X proportionally while fitting comfortably in 48dp targets
        assertEquals(24f, m2x.searchGlyphDp, 1e-4f)
        assertEquals(22f, m2x.searchClearGlyphDp, 1e-4f)
        assertEquals(20f, m2x.searchSpinnerDp, 1e-4f)
        assertEquals(10f, m2x.errorDotDp, 1e-4f)
        assertTrue(m2x.searchGlyphDp > m15x.searchGlyphDp && m15x.searchGlyphDp > m1x.searchGlyphDp)
        assertTrue(m2x.searchClearGlyphDp > m15x.searchClearGlyphDp && m15x.searchClearGlyphDp > m1x.searchClearGlyphDp)
        assertTrue(m2x.agreementDotDp >= 10f && m2x.agreementDotDp <= 12f)
        assertTrue(m2x.removeGlyphDp >= 20f && m2x.removeGlyphDp <= 24f)
        assertTrue(m2x.activeDotDp >= 10f && m2x.activeDotDp <= 12f)
        assertTrue(m2x.agreementDotDp > m15x.agreementDotDp && m15x.agreementDotDp > m1x.agreementDotDp)
        assertTrue(m2x.removeGlyphDp > m15x.removeGlyphDp && m15x.removeGlyphDp > m1x.removeGlyphDp)

        // Extreme font scales clamp cleanly at 2.0x ceiling; NaN falls back to 1.0x
        assertEquals(m2x, mExtreme)
        assertEquals(m1x, mNaN)
    }

    @Test
    fun `dark segmented control stays visible on a sheet and its words legible`() {
        fun ratio(a: androidx.compose.ui.graphics.Color, b: androidx.compose.ui.graphics.Color): Float {
            val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
            return (hi + 0.05f) / (lo + 0.05f)
        }
        val dark = io.github.brunoalumn.skysplit.ui.theme.DarkSkysplitColors
        val track = dark.segmentTrack
        assertTrue(ratio(dark.softInk, track) >= 4.5f)
        assertTrue(ratio(dark.ink, DarkSegmentThumb) >= 7f)
        assertTrue(ratio(DarkSegmentThumb, track) >= 1.35f, "selected segment: ${ratio(DarkSegmentThumb, track)}")
        assertTrue(ratio(track, dark.sheetSurface) >= 1.12f, "track: ${ratio(track, dark.sheetSurface)}")
    }
}
