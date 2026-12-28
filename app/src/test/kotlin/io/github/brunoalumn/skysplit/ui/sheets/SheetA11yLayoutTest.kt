package io.github.brunoalumn.skysplit.ui.sheets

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
}
