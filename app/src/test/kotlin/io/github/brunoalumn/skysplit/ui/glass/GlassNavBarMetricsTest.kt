package io.github.brunoalumn.skysplit.ui.glass

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GlassNavBarMetricsTest {

    @Test
    fun `container metrics preserve exact 1x proportions and expand cleanly at 1_5x and 2x`() {
        val phone1x = resolveGlassNavBarContainerMetrics(windowWidthDp = 411f, fontScale = 1.0f)
        assertEquals(24f, phone1x.horizontalPaddingDp)
        assertEquals(360f, phone1x.maxWidthDp)

        val narrowCover1x = resolveGlassNavBarContainerMetrics(windowWidthDp = 320f, fontScale = 1.0f)
        assertEquals(12f, narrowCover1x.horizontalPaddingDp)
        assertEquals(360f, narrowCover1x.maxWidthDp)

        val narrowPhone2x = resolveGlassNavBarContainerMetrics(windowWidthDp = 360f, fontScale = 2.0f)
        assertEquals(8f, narrowPhone2x.horizontalPaddingDp)
        assertEquals(420f, narrowPhone2x.maxWidthDp)

        val standardPhone2x = resolveGlassNavBarContainerMetrics(windowWidthDp = 411f, fontScale = 2.0f)
        assertEquals(12f, standardPhone2x.horizontalPaddingDp)
        assertEquals(420f, standardPhone2x.maxWidthDp)

        val foldable2x = resolveGlassNavBarContainerMetrics(windowWidthDp = 701f, fontScale = 2.0f)
        assertEquals(12f, foldable2x.horizontalPaddingDp)
        assertEquals(420f, foldable2x.maxWidthDp)
    }

    @Test
    fun `nav bar metrics preserve 1x layout untouched`() {
        val phone1x = resolveGlassNavBarMetrics(barWidthDp = 360f, fontScale = 1.0f, tabCount = 3)
        assertEquals(58f, phone1x.barHeightDp)
        assertEquals(5f, phone1x.barPaddingDp)
        assertEquals(6f, phone1x.tabHorizontalPaddingDp)
        assertFalse(phone1x.useBoundedFontSize)
        assertFalse(phone1x.useCompactFallbackStyle)
    }

    @Test
    fun `nav bar metrics keep bounded breathing room and 48dp touch targets at 2x across narrow phone, phone, and foldable`() {
        val cases = listOf(
            320f to 304f, // narrow cover screen
            360f to 344f, // narrow phone
            411f to 387f, // medium phone
            701f to 420f, // unfolded foldable capped at 420dp
        )

        for ((windowDp, barWidthDp) in cases) {
            val metrics = resolveGlassNavBarMetrics(barWidthDp = barWidthDp, fontScale = 2.0f, tabCount = 3)
            assertTrue(metrics.useBoundedFontSize, "Expected bounded font size at 2.0x for window $windowDp")
            assertEquals(8f, metrics.tabHorizontalPaddingDp)

            // Inner interactive touch height must always be >= 48dp
            val innerHeightDp = metrics.barHeightDp - metrics.barPaddingDp * 2f
            assertTrue(
                innerHeightDp >= 48f,
                "Inner touch height $innerHeightDp dp must be >= 48dp for window $windowDp",
            )

            // Rendered effective label size in dp = sp * fontScale must be >= 13.5dp and <= 18.5dp
            val effectiveLabelDp = metrics.boundedFontSizeSp * 2.0f
            assertTrue(
                effectiveLabelDp in 13.5f..18.5f,
                "Effective label size $effectiveLabelDp dp out of bounds for window $windowDp",
            )

            // Longest tab label ("Accuracy" ~ 4.45x fontSize) must fit inside tab width with horizontal padding to spare
            val tabWidthDp = (barWidthDp - metrics.barPaddingDp * 2f) / 3f
            val availableTextWidthDp = tabWidthDp - metrics.tabHorizontalPaddingDp * 2f
            val estimatedAccuracyWidthDp = effectiveLabelDp * 4.45f
            assertTrue(
                estimatedAccuracyWidthDp <= availableTextWidthDp,
                "Accuracy ($estimatedAccuracyWidthDp dp) exceeds available tab text width ($availableTextWidthDp dp) at window $windowDp",
            )
        }
    }

    @Test
    fun `nav bar metrics handle extreme font scales and edge inputs safely`() {
        val extreme = resolveGlassNavBarMetrics(barWidthDp = 344f, fontScale = 2.5f, tabCount = 3)
        assertTrue(extreme.useBoundedFontSize)
        assertTrue(extreme.barHeightDp in 58f..74f)
        assertTrue(extreme.boundedFontSizeSp * 2.5f <= 18.51f)

        val degenerate = resolveGlassNavBarMetrics(barWidthDp = 0f, fontScale = 0.5f, tabCount = 0)
        assertTrue(degenerate.barHeightDp >= 58f)
    }
}
