package io.github.brunoalumn.skysplit.ui.models

import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.PressureTrend
import io.github.brunoalumn.skysplit.core.model.PressureTrendDirection
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.ui.shell.resolveTopBarGlyphMetrics
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Pass29TopBarAndAtmosphereTriggerTest {

    @Test
    fun `resolveTopBarGlyphMetrics scales proportionally from 1_0x to 2_0x and clamps cleanly at 2_5x`() {
        val m1 = resolveTopBarGlyphMetrics(1.0f)
        val m15 = resolveTopBarGlyphMetrics(1.5f)
        val m2 = resolveTopBarGlyphMetrics(2.0f)
        val m25 = resolveTopBarGlyphMetrics(2.5f)

        // Exact crisp 1.0x baseline preserved
        assertEquals(15.0f, m1.locationPinDp, 1e-4f)
        assertEquals(6.0f, m1.titleRowSpacingDp, 1e-4f)
        assertEquals(13.0f, m1.chevronDownDp, 1e-4f)
        assertEquals(3.5f, m1.pagerDotHeightDp, 1e-4f)
        assertEquals(10.0f, m1.pagerActiveDotWidthDp, 1e-4f)
        assertEquals(4.0f, m1.pagerDotSpacingDp, 1e-4f)
        assertEquals(3.0f, m1.pagerTopSpacingDp, 1e-4f)
        assertEquals(21.0f, m1.pagerStartPaddingDp, 1e-4f)
        assertEquals(17.0f, m1.refreshGlyphDp, 1e-4f)
        assertEquals(16.0f, m1.refreshSpinnerDp, 1e-4f)
        assertEquals(20.0f, m1.settingsGlyphDp, 1e-4f)
        assertEquals(7.0f, m1.updateBadgeDotDp, 1e-4f)
        assertEquals(11.0f, m1.updateBadgeInsetDp, 1e-4f)

        // Smooth midpoint progression at 1.5x
        assertEquals(17.75f, m15.locationPinDp, 1e-4f)
        assertEquals(7.0f, m15.titleRowSpacingDp, 1e-4f)
        assertEquals(15.25f, m15.chevronDownDp, 1e-4f)
        assertEquals(4.5f, m15.pagerDotHeightDp, 1e-4f)
        assertEquals(12.5f, m15.pagerActiveDotWidthDp, 1e-4f)
        assertEquals(5.0f, m15.pagerDotSpacingDp, 1e-4f)
        assertEquals(24.75f, m15.pagerStartPaddingDp, 1e-4f)
        assertEquals(19.0f, m15.refreshGlyphDp, 1e-4f)
        assertEquals(22.0f, m15.settingsGlyphDp, 1e-4f)

        // Balanced optical ceiling at 2.0x without crowding 360dp titles or 48dp action targets
        assertEquals(20.5f, m2.locationPinDp, 1e-4f)
        assertEquals(8.0f, m2.titleRowSpacingDp, 1e-4f)
        assertEquals(17.5f, m2.chevronDownDp, 1e-4f)
        assertEquals(5.5f, m2.pagerDotHeightDp, 1e-4f)
        assertEquals(15.0f, m2.pagerActiveDotWidthDp, 1e-4f)
        assertEquals(6.0f, m2.pagerDotSpacingDp, 1e-4f)
        assertEquals(4.5f, m2.pagerTopSpacingDp, 1e-4f)
        assertEquals(28.5f, m2.pagerStartPaddingDp, 1e-4f)
        assertEquals(21.0f, m2.refreshGlyphDp, 1e-4f)
        assertEquals(20.0f, m2.refreshSpinnerDp, 1e-4f)
        assertEquals(24.0f, m2.settingsGlyphDp, 1e-4f)
        assertEquals(8.5f, m2.updateBadgeDotDp, 1e-4f)
        assertEquals(9.5f, m2.updateBadgeInsetDp, 1e-4f)

        // Clamped strictly above 2.0x (2.5x == 2.0x)
        assertEquals(m2, m25)

        // Strictly monotonic from 1.0x -> 1.5x -> 2.0x and safe inside 48dp touch targets
        assertTrue(m1.locationPinDp < m15.locationPinDp && m15.locationPinDp < m2.locationPinDp)
        assertTrue(m1.chevronDownDp < m15.chevronDownDp && m15.chevronDownDp < m2.chevronDownDp)
        assertTrue(m1.pagerDotHeightDp < m15.pagerDotHeightDp && m15.pagerDotHeightDp < m2.pagerDotHeightDp)
        assertTrue(m2.refreshGlyphDp <= 24f && m2.settingsGlyphDp <= 26f)
        assertTrue(m2.updateBadgeInsetDp >= 8f)

        // Pager dots always stay aligned with the first character of the city title
        listOf(m1, m15, m2, m25).forEach { m ->
            assertEquals(m.locationPinDp + m.titleRowSpacingDp, m.pagerStartPaddingDp, 1e-4f)
        }

        // Invalid / non-finite / sub-1x font scales fail safe to 1.0x baseline
        assertEquals(m1, resolveTopBarGlyphMetrics(0.85f))
        assertEquals(m1, resolveTopBarGlyphMetrics(0f))
        assertEquals(m1, resolveTopBarGlyphMetrics(-2f))
        assertEquals(m1, resolveTopBarGlyphMetrics(Float.NaN))
        assertEquals(m1, resolveTopBarGlyphMetrics(Float.POSITIVE_INFINITY))
    }

    @Test
    fun `resolveAtmosphereTriggerMetrics scales front-alert dot and chevron cleanly across 1_0x to 2_5x`() {
        val t1 = resolveAtmosphereTriggerMetrics(1.0f)
        val t15 = resolveAtmosphereTriggerMetrics(1.5f)
        val t2 = resolveAtmosphereTriggerMetrics(2.0f)
        val t25 = resolveAtmosphereTriggerMetrics(2.5f)

        assertEquals(5.5f, t1.alertDotDp, 1e-4f)
        assertEquals(11.0f, t1.chevronDp, 1e-4f)
        assertEquals(4.0f, t1.itemSpacingDp, 1e-4f)
        assertEquals(15.0f, t1.trendArrowDp, 1e-4f)
        assertEquals(48.0f, t1.minTouchTargetDp, 1e-4f)

        assertEquals(7.0f, t15.alertDotDp, 1e-4f)
        assertEquals(13.25f, t15.chevronDp, 1e-4f)
        assertEquals(5.0f, t15.itemSpacingDp, 1e-4f)
        assertEquals(17.5f, t15.trendArrowDp, 1e-4f)

        assertEquals(8.5f, t2.alertDotDp, 1e-4f)
        assertEquals(15.5f, t2.chevronDp, 1e-4f)
        assertEquals(6.0f, t2.itemSpacingDp, 1e-4f)
        assertEquals(20.0f, t2.trendArrowDp, 1e-4f)
        assertEquals(48.0f, t2.minTouchTargetDp, 1e-4f)

        assertEquals(t2, t25)
        assertEquals(t1, resolveAtmosphereTriggerMetrics(Float.NaN))
        assertEquals(t1, resolveAtmosphereTriggerMetrics(-1f))
    }

    @Test
    fun `Pressure borderless trigger formatting keeps 48 h non-breaking and exposes full accessibility state`() {
        assertEquals("48\u00A0h", formatPressureToggleLabel("48 h"))
        assertEquals("48\u00A0h", formatPressureToggleLabel("48\u00A0h"))

        val fallingTrend = PressureTrend(
            direction = PressureTrendDirection.FALLING,
            deltaHpa = -4.2,
        )

        val collapsedAlert = buildPressureTriggerA11yState(
            pressureHpa = 1013.25,
            trend = fallingTrend,
            pressureUnit = PressureUnit.INHG,
            canToggleChart = true,
            isChartExpanded = false,
            hasRapidDrop = true,
        )
        assertEquals("48\u00A0h", collapsedAlert.labelText)
        assertEquals("Show 48 hour pressure chart", collapsedAlert.clickLabel)
        assertEquals("48 hour chart collapsed", collapsedAlert.stateDescription)
        assertTrue(collapsedAlert.contentDescription.contains("29.92 inHg"))
        assertTrue(collapsedAlert.contentDescription.contains("Falling"))
        assertTrue(collapsedAlert.contentDescription.contains("Rapid pressure drop storm front detected."))

        val expandedCalm = buildPressureTriggerA11yState(
            pressureHpa = 1018.0,
            trend = PressureTrend(PressureTrendDirection.STEADY, 0.2),
            pressureUnit = PressureUnit.HPA,
            canToggleChart = true,
            isChartExpanded = true,
            hasRapidDrop = false,
        )
        assertEquals("48\u00A0h", expandedCalm.labelText)
        assertEquals("Hide 48 hour pressure chart", expandedCalm.clickLabel)
        assertEquals("48 hour chart expanded", expandedCalm.stateDescription)
        assertTrue(expandedCalm.contentDescription.contains("1018 hPa"))
        assertFalse(expandedCalm.contentDescription.contains("Rapid pressure drop"))

        val nonToggleable = buildPressureTriggerA11yState(
            pressureHpa = null,
            trend = null,
            pressureUnit = PressureUnit.HPA,
            canToggleChart = false,
            isChartExpanded = false,
            hasRapidDrop = true,
        )
        assertEquals("", nonToggleable.stateDescription)
        assertEquals("Pressure unavailable. Sea-level pressure.", nonToggleable.contentDescription)
    }

    @Test
    fun `AQI borderless trigger formatting keeps US AQI non-breaking and exposes switch accessibility state`() {
        assertEquals("EAQI", formatAqiTriggerLabel(AqiScale.EUROPEAN))
        assertEquals("US\u00A0AQI", formatAqiTriggerLabel(AqiScale.US))

        val eaqiState = buildAqiTriggerA11yState(AqiScale.EUROPEAN)
        assertEquals("EAQI", eaqiState.labelText)
        assertEquals("Switch to US AQI", eaqiState.clickLabel)
        assertEquals("European AQI", eaqiState.stateDescription)
        assertTrue(eaqiState.contentDescription.contains("European AQI"))

        val usState = buildAqiTriggerA11yState(AqiScale.US)
        assertEquals("US\u00A0AQI", usState.labelText)
        assertEquals("Switch to European AQI", usState.clickLabel)
        assertEquals("US AQI", usState.stateDescription)
        assertTrue(usState.contentDescription.contains("US AQI"))
    }
}
