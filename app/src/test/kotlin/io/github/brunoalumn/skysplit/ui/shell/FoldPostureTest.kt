package io.github.brunoalumn.skysplit.ui.shell

import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FoldPostureTest {

    @Test
    fun `unfolded foldable 701dp inner display enters balanced WIDE_SPLIT`() {
        // Real unfolded foldable: 1840x2208 @ 420dpi = 700.95dp x 841.14dp
        val unfolded = resolveWindowPosture(
            windowWidthDp = 701.dp,
            windowHeightDp = 841.dp,
        )
        assertEquals(LayoutPosture.WIDE_SPLIT, unfolded.posture)
        assertTrue(unfolded.isWideSplit)
        assertEquals(0.46f, unfolded.splitRatio, 1e-4f)
        assertFalse(unfolded.isBookPosture)
    }

    @Test
    fun `600dp width breakpoint enters WIDE_SPLIT while 599dp stays COMPACT`() {
        val atBreakpoint = resolveWindowPosture(windowWidthDp = 600.dp, windowHeightDp = 480.dp)
        assertEquals(LayoutPosture.WIDE_SPLIT, atBreakpoint.posture)
        assertEquals(0.46f, atBreakpoint.splitRatio, 1e-4f)

        val justBelowWidth = resolveWindowPosture(windowWidthDp = 599.dp, windowHeightDp = 800.dp)
        assertEquals(LayoutPosture.COMPACT, justBelowWidth.posture)

        val phonePortrait = resolveWindowPosture(windowWidthDp = 412.dp, windowHeightDp = 915.dp)
        assertEquals(LayoutPosture.COMPACT, phonePortrait.posture)
    }

    @Test
    fun `landscape short screens use COMPACT_LANDSCAPE side rail`() {
        val landscapePhone = resolveWindowPosture(windowWidthDp = 840.dp, windowHeightDp = 412.dp)
        assertEquals(LayoutPosture.COMPACT_LANDSCAPE, landscapePhone.posture)
        assertTrue(landscapePhone.usesSideRail)
    }

    @Test
    fun `separating horizontal and vertical hinges resolve TABLETOP and book WIDE_SPLIT`() {
        val tabletop = resolveWindowPosture(
            windowWidthDp = 701.dp,
            windowHeightDp = 841.dp,
            hingeBoundsDp = DpRect(left = 0.dp, top = 410.dp, right = 701.dp, bottom = 430.dp),
            isSeparatingOrHalfOpen = true,
            isHorizontalHinge = true,
        )
        assertEquals(LayoutPosture.TABLETOP, tabletop.posture)
        assertTrue(tabletop.isTabletop)

        val book = resolveWindowPosture(
            windowWidthDp = 701.dp,
            windowHeightDp = 841.dp,
            hingeBoundsDp = DpRect(left = 340.dp, top = 0.dp, right = 360.dp, bottom = 841.dp),
            isSeparatingOrHalfOpen = true,
            isVerticalHinge = true,
        )
        assertEquals(LayoutPosture.WIDE_SPLIT, book.posture)
        assertTrue(book.isBookPosture)
    }
}
