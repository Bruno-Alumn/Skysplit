package io.github.brunoalumn.skysplit.ui.models

import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.PressureHistory48h
import io.github.brunoalumn.skysplit.core.model.PressureHistoryPoint
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.ui.shell.resolveTopBarCityTitleStyle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LinkedAtmosphereScrubTest {

    private val hourMs = ForecastAligner.HOUR_MILLIS
    private val dayMs = 24L * hourMs
    // Midnight UTC anchor: 2026-12-28T00:00:00Z
    private val day0Start = 1_798_416_000_000L

    private fun buildHourly(startMillis: Long, count: Int): List<HourlyConsensus> =
        List(count) { idx ->
            HourlyConsensus(epochMillis = startMillis + idx * hourMs)
        }

    @Test
    fun `solarArcHourIndexForX maps LTR positions accurately across full 24h solar day`() {
        val hourly = buildHourly(day0Start, 72)
        val plotLeft = 10f
        val plotRight = 250f // 240px width -> 10px per hour

        assertEquals(0, solarArcHourIndexForX(10f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = false))
        assertEquals(6, solarArcHourIndexForX(70f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = false))
        assertEquals(12, solarArcHourIndexForX(130f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = false))
        assertEquals(18, solarArcHourIndexForX(190f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = false))
        assertEquals(23, solarArcHourIndexForX(240f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = false))
        // Far right edge (24:00) stays clamped to 23:00 of the same solar day (never jumps to day 2)
        assertEquals(23, solarArcHourIndexForX(250f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = false))
        // Overshoot past left and right bounds clamps cleanly
        assertEquals(0, solarArcHourIndexForX(-80f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = false))
        assertEquals(23, solarArcHourIndexForX(420f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = false))
    }

    @Test
    fun `solarArcHourIndexForX mirrors RTL positions cleanly`() {
        val hourly = buildHourly(day0Start, 72)
        val plotLeft = 10f
        val plotRight = 250f

        // In RTL, plotRight corresponds to 00:00 (frac = 0) and plotLeft corresponds to 24:00 (frac = 1)
        assertEquals(0, solarArcHourIndexForX(250f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = true))
        assertEquals(6, solarArcHourIndexForX(190f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = true))
        assertEquals(12, solarArcHourIndexForX(130f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = true))
        assertEquals(18, solarArcHourIndexForX(70f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = true))
        assertEquals(23, solarArcHourIndexForX(20f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = true))
        assertEquals(23, solarArcHourIndexForX(10f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = true))
        // Overshoot in RTL
        assertEquals(0, solarArcHourIndexForX(500f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = true))
        assertEquals(23, solarArcHourIndexForX(-100f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly, isRtl = true))
    }

    @Test
    fun `solarArcHourIndexForX clamps to available forecast hours on partial first day`() {
        // Forecast starts at 14:00 today (index 0 = 14:00 .. index 9 = 23:00, index 10..33 = Day 2)
        val startAt14 = day0Start + 14L * hourMs
        val hourly = buildHourly(startAt14, 60)
        val plotLeft = 0f
        val plotRight = 240f

        // Scrubbing morning hours before forecast start (00:00, 06:00, 12:00) clamps to index 0 (14:00)
        assertEquals(0, solarArcHourIndexForX(0f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly))
        assertEquals(0, solarArcHourIndexForX(60f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly))
        assertEquals(0, solarArcHourIndexForX(120f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly))
        // 14:00 -> index 0, 18:00 -> index 4, 23:00 -> index 9
        assertEquals(0, solarArcHourIndexForX(140f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly))
        assertEquals(4, solarArcHourIndexForX(180f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly))
        assertEquals(9, solarArcHourIndexForX(230f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly))
        // Far right edge (24:00) stays on today's last available hour (index 9), NOT day 2's 00:00 (index 10)
        assertEquals(9, solarArcHourIndexForX(240f, plotLeft, plotRight, day0Start, day0Start + dayMs, hourly))
    }

    @Test
    fun `solarArcHourIndexForX maps day 2 and day 3 solar days accurately`() {
        // Forecast starts at 14:00 on Day 0 -> Day 1 starts at index 10, Day 2 starts at index 34
        val startAt14 = day0Start + 14L * hourMs
        val hourly = buildHourly(startAt14, 72)
        val plotLeft = 0f
        val plotRight = 240f

        val day2Start = day0Start + dayMs
        val day2End = day2Start + dayMs
        assertEquals(10, solarArcHourIndexForX(0f, plotLeft, plotRight, day2Start, day2End, hourly, isRtl = false))
        assertEquals(22, solarArcHourIndexForX(120f, plotLeft, plotRight, day2Start, day2End, hourly, isRtl = false))
        assertEquals(33, solarArcHourIndexForX(240f, plotLeft, plotRight, day2Start, day2End, hourly, isRtl = false))
        // RTL on Day 2
        assertEquals(10, solarArcHourIndexForX(240f, plotLeft, plotRight, day2Start, day2End, hourly, isRtl = true))
        assertEquals(33, solarArcHourIndexForX(0f, plotLeft, plotRight, day2Start, day2End, hourly, isRtl = true))

        val day3Start = day0Start + 2L * dayMs
        val day3End = day3Start + dayMs
        assertEquals(34, solarArcHourIndexForX(0f, plotLeft, plotRight, day3Start, day3End, hourly, isRtl = false))
        assertEquals(40, solarArcHourIndexForX(60f, plotLeft, plotRight, day3Start, day3End, hourly, isRtl = false))
        assertEquals(46, solarArcHourIndexForX(120f, plotLeft, plotRight, day3Start, day3End, hourly, isRtl = false))
        assertEquals(57, solarArcHourIndexForX(240f, plotLeft, plotRight, day3Start, day3End, hourly, isRtl = false))
    }

    @Test
    fun `solarArcHourIndexForX handles empty single-hour non-finite and fallback edge cases`() {
        val empty = emptyList<HourlyConsensus>()
        assertNull(solarArcHourIndexForX(50f, 0f, 100f, day0Start, day0Start + dayMs, empty))

        val single = buildHourly(day0Start + 10L * hourMs, 1)
        assertEquals(0, solarArcHourIndexForX(0f, 0f, 100f, day0Start, day0Start + dayMs, single))
        assertEquals(0, solarArcHourIndexForX(100f, 0f, 100f, day0Start, day0Start + dayMs, single, isRtl = true))
        assertNull(solarArcHourIndexForX(Float.NaN, 0f, 100f, day0Start, day0Start + dayMs, single))
        assertNull(solarArcHourIndexForX(Float.POSITIVE_INFINITY, 0f, 100f, day0Start, day0Start + dayMs, single))
        assertNull(solarArcHourIndexForX(50f, Float.NaN, 100f, day0Start, day0Start + dayMs, single))
        assertNull(solarArcHourIndexForX(50f, 0f, Float.NaN, day0Start, day0Start + dayMs, single))

        // No forecast hours inside requested solar day falls back to nearest overall hour
        val futureHours = buildHourly(day0Start + 2L * dayMs, 10)
        assertEquals(0, solarArcHourIndexForX(50f, 0f, 100f, day0Start, day0Start + dayMs, futureHours))
    }

    @Test
    fun `drag scrub is strictly non-toggling and idempotent across repeated same-hour events`() {
        val hourly = buildHourly(day0Start, 48)
        val defaultWindow = HourlyWindow(points = hourly, startGlobalIndex = 0, isSingleDay = false)

        var selectedDay = 0
        var selectedHour: Int? = null

        fun simulateDragOnHour(target: Int) {
            val dragHour = resolveDragScrubHour(target)
            val decision = resolveLinkedScrubDecision(
                targetGlobalHourIndex = dragHour,
                currentSelectedDayIndex = selectedDay,
                activeWindow = defaultWindow,
            )
            if (decision.switchToDefaultHorizon) {
                selectedDay = 0
                selectedHour = null
            }
            selectedHour = decision.nextHourIndex
        }

        // 60 repeated pointer drag events on the exact same hour (e.g. hour 15) must NEVER toggle off
        repeat(60) {
            simulateDragOnHour(15)
            assertEquals(15, selectedHour, "Drag event $it unexpectedly cleared or changed selectedHour")
            assertEquals(0, selectedDay)
        }

        // Dragging smoothly across hours updates continuously without flickering to null
        for (h in 15..28) {
            repeat(5) {
                simulateDragOnHour(h)
                assertEquals(h, selectedHour)
            }
        }
    }

    @Test
    fun `tap scrub toggles off only on explicit tap of already-selected hour`() {
        assertEquals(12, resolveTapScrubHour(currentSelectedHourIndex = null, targetHourIndex = 12))
        assertEquals(18, resolveTapScrubHour(currentSelectedHourIndex = 12, targetHourIndex = 18))
        assertNull(resolveTapScrubHour(currentSelectedHourIndex = 18, targetHourIndex = 18))
        assertEquals(5, resolveTapScrubHour(currentSelectedHourIndex = 5, targetHourIndex = null))
        assertEquals(5, resolveTapScrubHour(currentSelectedHourIndex = 5, targetHourIndex = -1))
    }

    @Test
    fun `resolveLinkedScrubDecision preserves active day window when inside and resets only when outside`() {
        val day2Points = buildHourly(day0Start + dayMs, 24)
        val day2Window = HourlyWindow(points = day2Points, startGlobalIndex = 24, isSingleDay = true)

        // Scrubbing inside Day 2 window (e.g. Solar Arc on Day 2) keeps selectedDayIndex == 1
        val inside = resolveLinkedScrubDecision(
            targetGlobalHourIndex = 36,
            currentSelectedDayIndex = 1,
            activeWindow = day2Window,
        )
        assertFalse(inside.switchToDefaultHorizon)
        assertEquals(36, inside.nextHourIndex)

        // Scrubbing outside Day 2 window (e.g. 48h Pressure chart hour 8) switches back to default 48h horizon
        val outside = resolveLinkedScrubDecision(
            targetGlobalHourIndex = 8,
            currentSelectedDayIndex = 1,
            activeWindow = day2Window,
        )
        assertTrue(outside.switchToDefaultHorizon)
        assertEquals(8, outside.nextHourIndex)

        // Clearing selection (null) never forces a day switch
        val cleared = resolveLinkedScrubDecision(
            targetGlobalHourIndex = null,
            currentSelectedDayIndex = 1,
            activeWindow = day2Window,
        )
        assertFalse(cleared.switchToDefaultHorizon)
        assertNull(cleared.nextHourIndex)

        // On default 48h horizon (dayIndex == 0), switchToDefaultHorizon is always false
        val onDefault = resolveLinkedScrubDecision(
            targetGlobalHourIndex = 10,
            currentSelectedDayIndex = 0,
            activeWindow = day2Window,
        )
        assertFalse(onDefault.switchToDefaultHorizon)
        assertEquals(10, onDefault.nextHourIndex)
    }

    @Test
    fun `resolveScrubbedPressurePointIndex and header readout reflect active linked scrub state`() {
        val pts = listOf(
            PressureHistoryPoint(hourIndex = 0, epochMillis = day0Start, medianHpa = 1018.0, minHpa = 1017.0, maxHpa = 1019.0, modelCount = 6),
            PressureHistoryPoint(hourIndex = 6, epochMillis = day0Start + 6L * hourMs, medianHpa = 1014.0, minHpa = 1012.5, maxHpa = 1015.5, modelCount = 6),
            PressureHistoryPoint(hourIndex = 12, epochMillis = day0Start + 12L * hourMs, medianHpa = 1007.0, minHpa = 1005.5, maxHpa = 1008.5, modelCount = 6),
        )
        val history = PressureHistory48h(
            points = pts,
            minHpa = 1007.0,
            maxHpa = 1018.0,
            netChangeHpa = -11.0,
            frontMarkers = emptyList(),
        )

        assertNull(resolveScrubbedPressurePointIndex(pts, null))
        assertNull(resolveScrubbedPressurePointIndex(pts, 72))
        assertEquals(2, resolveScrubbedPressurePointIndex(pts, 12))

        val idleReadout = formatPressureChartHeaderReadout(
            history = history,
            scrubbedPoint = null,
            pressureUnit = PressureUnit.HPA,
            timeZoneId = "UTC",
            use24Hour = true,
        )
        assertTrue(idleReadout.contains("1007–1018 hPa"), "Unexpected idle pressure readout: $idleReadout")
        assertTrue(idleReadout.contains("/ 48\u00A0h"), "Missing non-breaking 48 h net suffix: $idleReadout")

        val scrubbedReadout = formatPressureChartHeaderReadout(
            history = history,
            scrubbedPoint = pts[2],
            pressureUnit = PressureUnit.HPA,
            timeZoneId = "UTC",
            use24Hour = true,
        )
        assertTrue(scrubbedReadout.contains("12:00"), "Missing scrubbed timestamp: $scrubbedReadout")
        assertTrue(scrubbedReadout.contains("1007 hPa"), "Missing scrubbed pressure value: $scrubbedReadout")
        assertFalse(scrubbedReadout.contains("/ 48\u00A0h"), "Scrubbed readout should show point value, not 48h net: $scrubbedReadout")
    }

    @Test
    fun `top bar city title, advisory layout, and scrub readout helpers prevent 2x clipping and bloat`() {
        // Top-bar city title allows 2-line word-boundary wrapping and gently caps visual sp at 2.0x
        val normalTitle = resolveTopBarCityTitleStyle(fontScale = 1.0f)
        assertEquals(16f, normalTitle.fontSizeSp, 0.01f)
        assertEquals(2, normalTitle.maxLines)

        val largeTitle = resolveTopBarCityTitleStyle(fontScale = 2.0f)
        assertEquals(2, largeTitle.maxLines)
        val effectiveLargeDp = largeTitle.fontSizeSp * 2.0f
        assertTrue(effectiveLargeDp in 21f..23.5f, "2x visual size should stay accessible yet fit multi-word cities: $effectiveLargeDp")

        val nanTitle = resolveTopBarCityTitleStyle(fontScale = Float.NaN)
        assertEquals(16f, nanTitle.fontSizeSp, 0.01f)

        // Advisory inline source label & summary max lines at 1.0x vs 2.0x
        assertEquals("CONSENSUS", formatAdvisorySourceLabel(isOfficial = false, source = "Anything"))
        assertEquals("NWS", formatAdvisorySourceLabel(isOfficial = true, source = "  nws "))
        assertEquals("CONSENSUS", formatAdvisorySourceLabel(isOfficial = true, source = "   "))
        assertEquals(2, resolveAdvisorySummaryMaxLines(expanded = false, fontScale = 1.0f))
        assertEquals(3, resolveAdvisorySummaryMaxLines(expanded = false, fontScale = 2.0f))
        assertEquals(4, resolveAdvisorySummaryMaxLines(expanded = true, fontScale = 1.0f))
        assertEquals(5, resolveAdvisorySummaryMaxLines(expanded = true, fontScale = 2.0f))

        // Scrub readout font size clamps cleanly at 2.0x so it never overwhelms 360dp screens
        assertEquals(36f, resolveScrubReadoutFontSp(compact = false, fontScale = 1.0f), 0.01f)
        assertEquals(30f, resolveScrubReadoutFontSp(compact = true, fontScale = 1.0f), 0.01f)
        val scrub2xVisual = resolveScrubReadoutFontSp(compact = false, fontScale = 2.0f) * 2.0f
        assertTrue(scrub2xVisual in 50f..54f, "Expected calm 2x scrub headline visual size: $scrub2xVisual")
    }
}
