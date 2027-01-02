package io.github.brunoalumn.skysplit.ui.accuracy

import androidx.compose.ui.geometry.Offset
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.AccuracyTrend
import io.github.brunoalumn.skysplit.core.model.AccuracyTrendPoint
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ModelAccuracyScore
import io.github.brunoalumn.skysplit.core.model.ModelAccuracyTrend
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.DebugDemoSeeding
import io.github.brunoalumn.skysplit.ui.models.AemetInlineCtaState
import io.github.brunoalumn.skysplit.ui.models.isAemetInvalidKeyError
import io.github.brunoalumn.skysplit.ui.models.resolveAemetInlineCtaState
import io.github.brunoalumn.skysplit.ui.models.shouldStackAemetInlineCta
import io.github.brunoalumn.skysplit.ui.shell.FoldPostureState
import io.github.brunoalumn.skysplit.ui.shell.LayoutPosture
import io.github.brunoalumn.skysplit.ui.shell.resolveWindowPosture
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.roundToInt

class AccuracyScrubAndAemetCtaTest {

    @Test
    fun `computeMonotoneCubicSegments preserves monotonicity with zero vertical overshoot in LTR and RTL`() {
        // Step-like flat plateau followed by steep drop and flat floor (classic Runge overshoot trap)
        val ltrPoints = listOf(
            Offset(0f, 100f),
            Offset(40f, 100f),
            Offset(80f, 100f),
            Offset(120f, 20f),
            Offset(160f, 20f),
            Offset(200f, 20f),
        )
        val ltrSegments = computeMonotoneCubicSegments(ltrPoints)
        assertEquals(ltrPoints.size - 1, ltrSegments.size)

        for (i in ltrSegments.indices) {
            val p0 = ltrPoints[i]
            val p1 = ltrPoints[i + 1]
            val seg = ltrSegments[i]
            val minY = minOf(p0.y, p1.y) - 1e-3f
            val maxY = maxOf(p0.y, p1.y) + 1e-3f
            // Sample cubic Bezier at 20 points and assert zero vertical overshoot
            for (step in 0..20) {
                val t = step / 20f
                val u = 1f - t
                val y = u * u * u * p0.y +
                    3f * u * u * t * seg.cp1.y +
                    3f * u * t * t * seg.cp2.y +
                    t * t * t * seg.end.y
                assertTrue(y in minY..maxY, "LTR overshoot at segment $i t=$t: y=$y not in [$minY, $maxY]")
            }
        }

        // Mirror horizontally for RTL (decreasing X)
        val rtlPoints = ltrPoints.map { Offset(200f - it.x, it.y) }
        val rtlSegments = computeMonotoneCubicSegments(rtlPoints)
        assertEquals(rtlPoints.size - 1, rtlSegments.size)
        for (i in rtlSegments.indices) {
            val p0 = rtlPoints[i]
            val p1 = rtlPoints[i + 1]
            val seg = rtlSegments[i]
            val minY = minOf(p0.y, p1.y) - 1e-3f
            val maxY = maxOf(p0.y, p1.y) + 1e-3f
            for (step in 0..20) {
                val t = step / 20f
                val u = 1f - t
                val y = u * u * u * p0.y +
                    3f * u * u * t * seg.cp1.y +
                    3f * u * t * t * seg.cp2.y +
                    t * t * t * seg.end.y
                assertTrue(y in minY..maxY, "RTL overshoot at segment $i t=$t: y=$y not in [$minY, $maxY]")
            }
        }

        // Edge cases: empty, single point, two points
        assertTrue(computeMonotoneCubicSegments(emptyList()).isEmpty())
        assertTrue(computeMonotoneCubicSegments(listOf(Offset(5f, 10f))).isEmpty())
        val twoSeg = computeMonotoneCubicSegments(listOf(Offset(0f, 10f), Offset(50f, 40f)))
        assertEquals(1, twoSeg.size)
        assertEquals(Offset(50f, 40f), twoSeg[0].end)
    }

    @Test
    fun `computeAccuracyTrendDomain always yields clean even-20 span ticks like 60 80 100`() {
        val (lo1, hi1) = computeAccuracyTrendDomain(listOf(66.0, 74.0, 88.0, 92.0))
        assertEquals(60.0, lo1, 1e-9)
        assertEquals(100.0, hi1, 1e-9)
        assertEquals(80, ((lo1 + hi1) / 2.0).roundToInt())

        val (lo2, hi2) = computeAccuracyTrendDomain(listOf(48.0, 62.0, 85.0))
        assertEquals(0, (hi2 - lo2).roundToInt() % 20)
        assertEquals(0, ((lo2 + hi2) / 2.0).roundToInt() % 10)
        assertTrue(lo2 <= 48.0 && hi2 >= 85.0)

        // Flat single-value or non-finite inputs remain valid
        val (loFlat, hiFlat) = computeAccuracyTrendDomain(listOf(96.0, 96.0))
        assertEquals(80.0, loFlat, 1e-9)
        assertEquals(100.0, hiFlat, 1e-9)

        val (loNan, hiNan) = computeAccuracyTrendDomain(listOf(Double.NaN, Double.POSITIVE_INFINITY))
        assertTrue(loNan.isFinite() && hiNan.isFinite() && hiNan - loNan >= 20.0)
        assertEquals(0, (hiNan - loNan).roundToInt() % 20)
    }

    @Test
    fun `scrub index clamping nearest day lookup and tooltip X clamping stay inside bounds`() {
        assertNull(clampedAccuracyScrubIndex(null, 14))
        assertNull(clampedAccuracyScrubIndex(3, 0))
        assertEquals(0, clampedAccuracyScrubIndex(-5, 14))
        assertEquals(13, clampedAccuracyScrubIndex(99, 14))
        assertEquals(7, clampedAccuracyScrubIndex(7, 14))

        val days = (20_000..20_013).toList()
        val padX = 5f
        val plotW = 300f
        assertEquals(0, nearestAccuracyDayIndex(0f, days, days.first(), 13, padX, plotW, isRtl = false))
        assertEquals(13, nearestAccuracyDayIndex(320f, days, days.first(), 13, padX, plotW, isRtl = false))
        assertEquals(13, nearestAccuracyDayIndex(0f, days, days.first(), 13, padX, plotW, isRtl = true))
        assertEquals(0, nearestAccuracyDayIndex(320f, days, days.first(), 13, padX, plotW, isRtl = true))
        assertNull(nearestAccuracyDayIndex(Float.NaN, days, days.first(), 13, padX, plotW))

        // Tooltip X clamping across narrow phone (280px) and wide 701dp foldable (560px)
        for (width in listOf(240f, 320f, 560f)) {
            val tipW = 136f
            val gap = 10f
            val inset = 2f
            for (anchor in listOf(0f, 8f, width * 0.25f, width * 0.5f, width * 0.75f, width - 4f, width)) {
                val tipX = computeAccuracyTooltipX(anchor, width, tipW, gap, inset)
                assertTrue(tipX >= inset - 1e-3f, "Left clip on width=$width anchor=$anchor -> tipX=$tipX")
                assertTrue(
                    tipX + tipW <= width - inset + 1e-3f,
                    "Right clip on width=$width anchor=$anchor -> tipX=$tipX tipW=$tipW",
                )
            }
            // Left anchor flips to right of rule; right anchor flips to left of rule
            val leftAnchorTip = computeAccuracyTooltipX(20f, width, tipW, gap, inset)
            assertTrue(leftAnchorTip >= 20f + gap - 1e-3f)
            val rightAnchorTip = computeAccuracyTooltipX(width - 20f, width, tipW, gap, inset)
            assertTrue(rightAnchorTip + tipW <= width - 20f - gap + 1e-3f)
        }
    }

    @Test
    fun `resolveAemetInlineCtaState matches Spain coverage, enabled model, and key status rules`() {
        val madrid = DebugDemoSeeding.MADRID
        val canaries = City(
            id = "es-las-palmas",
            name = "Las Palmas",
            country = "Spain",
            countryCode = "ES",
            latitude = 28.1235,
            longitude = -15.4363,
            timeZoneId = "Atlantic/Canary",
        )
        val london = DebugDemoSeeding.LONDON
        val andorra = City(
            id = "ad-andorra",
            name = "Andorra la Vella",
            country = "Andorra",
            countryCode = "AD",
            latitude = 42.5063,
            longitude = 1.5218,
            timeZoneId = "Europe/Andorra",
        )
        val withAemet = WeatherModel.defaultEnabled
        val withoutAemet = WeatherModel.defaultEnabled - WeatherModel.AEMET

        // Spanish city + AEMET enabled + no key -> MISSING_KEY
        assertEquals(
            AemetInlineCtaState.MISSING_KEY,
            resolveAemetInlineCtaState(madrid, withAemet, hasAemetKey = false, aemetForecastError = null),
        )
        assertEquals(
            AemetInlineCtaState.MISSING_KEY,
            resolveAemetInlineCtaState(canaries, withAemet, hasAemetKey = false, aemetForecastError = null),
        )

        // Spanish city + AEMET enabled + rejected key -> INVALID_KEY
        assertEquals(
            AemetInlineCtaState.INVALID_KEY,
            resolveAemetInlineCtaState(madrid, withAemet, hasAemetKey = true, aemetForecastError = "Invalid AEMET API key"),
        )
        assertTrue(isAemetInvalidKeyError("HTTP 401 unauthorized"))
        assertTrue(isAemetInvalidKeyError("HTTP 403 forbidden"))
        assertFalse(isAemetInvalidKeyError("AEMET rate limited"))
        assertFalse(isAemetInvalidKeyError("Network error"))

        // Spanish city + valid key (no error or transient error) -> hidden
        assertNull(resolveAemetInlineCtaState(madrid, withAemet, hasAemetKey = true, aemetForecastError = null))
        assertNull(resolveAemetInlineCtaState(madrid, withAemet, hasAemetKey = true, aemetForecastError = "AEMET rate limited"))

        // Spanish city + AEMET disabled -> hidden
        assertNull(resolveAemetInlineCtaState(madrid, withoutAemet, hasAemetKey = false, aemetForecastError = null))

        // Outside Spain -> hidden
        assertNull(resolveAemetInlineCtaState(london, withAemet, hasAemetKey = false, aemetForecastError = null))
        assertNull(resolveAemetInlineCtaState(andorra, withAemet, hasAemetKey = false, aemetForecastError = null))
        assertNull(resolveAemetInlineCtaState(null, withAemet, hasAemetKey = false, aemetForecastError = null))
    }

    @Test
    fun `organic demo accuracy fixture summarizes cleanly across 14 days with ranked models and trend`() {
        val nowMillis = 1_798_329_600_000L
        val history = DebugDemoSeeding.buildOrganicAccuracyHistory(
            cityId = DebugDemoSeeding.MADRID.id,
            nowMillis = nowMillis,
            includeAemet = false,
        )
        val summary = AccuracyEngine.summarize(
            history = history,
            cityName = "Madrid",
            metric = AccuracyMetric.OVERALL,
            nowMillis = nowMillis,
        )
        assertEquals(14, summary.trend.days.size)
        assertTrue(summary.trend.series.size >= 5)
        assertTrue(summary.scores.count { it.rank != null } >= 5)
        assertTrue(summary.trend.series.all { s -> s.points.all { it.score.isFinite() } })
    }

    @Test
    fun `foldable 701dp WIDE_SPLIT enters balanced 0_48 and 0_52 two-pane Accuracy layout when rows exist`() {
        val unfolded701 = resolveWindowPosture(windowWidthDp = 701.dp, windowHeightDp = 841.dp)
        assertEquals(LayoutPosture.WIDE_SPLIT, unfolded701.posture)
        assertTrue(shouldUseTwoPaneAccuracyLayout(unfolded701, hasLeaderboardRows = true))
        assertFalse(shouldUseTwoPaneAccuracyLayout(unfolded701, hasLeaderboardRows = false))

        val weights = resolveAccuracySplitWeights(unfolded701)
        assertEquals(0.48f, weights.leftWeight, 1e-4f)
        assertEquals(0.52f, weights.rightWeight, 1e-4f)

        // Phone portrait, landscape side-rail, and tabletop remain single-column
        val phone = resolveWindowPosture(windowWidthDp = 412.dp, windowHeightDp = 915.dp)
        val landscape = resolveWindowPosture(windowWidthDp = 840.dp, windowHeightDp = 412.dp)
        val tabletop = FoldPostureState(posture = LayoutPosture.TABLETOP, splitRatio = 0.48f)
        assertFalse(shouldUseTwoPaneAccuracyLayout(phone, hasLeaderboardRows = true))
        assertFalse(shouldUseTwoPaneAccuracyLayout(landscape, hasLeaderboardRows = true))
        assertFalse(shouldUseTwoPaneAccuracyLayout(tabletop, hasLeaderboardRows = true))

        // Vertical-hinge book posture respects clamped hinge ratio
        val book = resolveWindowPosture(
            windowWidthDp = 701.dp,
            windowHeightDp = 841.dp,
            hingeBoundsDp = DpRect(left = 350.dp, top = 0.dp, right = 366.dp, bottom = 841.dp),
            isSeparatingOrHalfOpen = true,
            isVerticalHinge = true,
        )
        assertTrue(shouldUseTwoPaneAccuracyLayout(book, hasLeaderboardRows = true))
        val bookWeights = resolveAccuracySplitWeights(book)
        assertTrue(bookWeights.leftWeight in 0.42f..0.54f)
        assertEquals(1f, bookWeights.leftWeight + bookWeights.rightWeight, 1e-4f)
    }

    @Test
    fun `accuracyTabEdgeFadeAlphas and shouldStackAemetInlineCta handle 2x font-scale edge cases cleanly`() {
        // No overflow or unmeasured initial ScrollState -> zero fade on both ends
        assertEquals(0f to 0f, accuracyTabEdgeFadeAlphas(scrollValue = 0, maxScrollValue = 0))
        assertEquals(0f to 0f, accuracyTabEdgeFadeAlphas(scrollValue = 0, maxScrollValue = Int.MAX_VALUE))
        assertEquals(0f to 0f, accuracyTabEdgeFadeAlphas(scrollValue = 10, maxScrollValue = -4))

        // Overflow fade width expands cleanly at 2.0x font scale so trailing labels dissolve before clip edge
        assertEquals(38f, accuracyTabFadeWidthDp(fontScale = 1.0f, compactHorizontalPadding = false), 1e-4f)
        assertEquals(48f, accuracyTabFadeWidthDp(fontScale = 2.0f, compactHorizontalPadding = false), 1e-4f)
        assertEquals(44f, accuracyTabFadeWidthDp(fontScale = 2.0f, compactHorizontalPadding = true), 1e-4f)
        assertEquals(38f, accuracyTabFadeWidthDp(fontScale = Float.NaN, compactHorizontalPadding = false), 1e-4f)

        // At start of overflow -> end fade only
        assertEquals(0f to 1f, accuracyTabEdgeFadeAlphas(scrollValue = 0, maxScrollValue = 120))
        // In middle of overflow -> both edge fades active
        assertEquals(1f to 1f, accuracyTabEdgeFadeAlphas(scrollValue = 60, maxScrollValue = 120))
        // At end of overflow -> start fade only
        assertEquals(1f to 0f, accuracyTabEdgeFadeAlphas(scrollValue = 120, maxScrollValue = 120))
        // Partial ramp near leading edge
        val (partialStart, partialEnd) = accuracyTabEdgeFadeAlphas(scrollValue = 12, maxScrollValue = 120, fadeRampPx = 24f)
        assertEquals(0.5f, partialStart, 1e-4f)
        assertEquals(1f, partialEnd, 1e-4f)

        // Spain AEMET CTA stacks onto 2 crisp lines strictly at >= 1.5x font scale
        assertFalse(shouldStackAemetInlineCta(1.0f))
        assertFalse(shouldStackAemetInlineCta(1.35f))
        assertFalse(shouldStackAemetInlineCta(1.49f))
        assertFalse(shouldStackAemetInlineCta(Float.NaN))
        assertTrue(shouldStackAemetInlineCta(1.5f))
        assertTrue(shouldStackAemetInlineCta(1.75f))
        assertTrue(shouldStackAemetInlineCta(2.0f))
    }

    @Test
    fun `resolveAccuracyGlyphMetrics scales leaderboard, leader, mesh, trend dots and action icons cleanly at 2x`() {
        val m1x = resolveAccuracyGlyphMetrics(1.0f)
        val m15x = resolveAccuracyGlyphMetrics(1.5f)
        val m2x = resolveAccuracyGlyphMetrics(2.0f)
        val mExtreme = resolveAccuracyGlyphMetrics(3.0f)
        val mNaN = resolveAccuracyGlyphMetrics(Float.NaN)

        // 1.0x preserves refined baseline geometry
        assertEquals(6f, m1x.meshDotDp, 1e-4f)
        assertEquals(14f, m1x.headerActionGlyphDp, 1e-4f)
        assertEquals(8.5f, m1x.leaderDotDp, 1e-4f)
        assertEquals(8.5f, m1x.leaderboardDotDp, 1e-4f)
        assertEquals(6.5f, m1x.trendLegendDotDp, 1e-4f)
        assertEquals(11f, m1x.trendClearGlyphDp, 1e-4f)

        // 2.0x scales proportionally without oversized clutter
        assertEquals(9.5f, m2x.meshDotDp, 1e-4f)
        assertEquals(20f, m2x.headerActionGlyphDp, 1e-4f)
        assertEquals(12.5f, m2x.leaderDotDp, 1e-4f)
        assertEquals(12.5f, m2x.leaderboardDotDp, 1e-4f)
        assertEquals(10f, m2x.trendLegendDotDp, 1e-4f)
        assertEquals(16f, m2x.trendClearGlyphDp, 1e-4f)
        assertTrue(m2x.leaderboardDotDp > m15x.leaderboardDotDp && m15x.leaderboardDotDp > m1x.leaderboardDotDp)
        assertTrue(m2x.trendLegendDotDp > m15x.trendLegendDotDp && m15x.trendLegendDotDp > m1x.trendLegendDotDp)

        // Clamps safely at 2.0x ceiling and falls back to 1.0x on invalid scale
        assertEquals(m2x, mExtreme)
        assertEquals(m1x, mNaN)
    }

    @Test
    fun `trend follows the order of the ranking, without the models it lacks, and recomputes days`() {
        fun series(model: WeatherModel, days: List<Int>, score: Double) =
            ModelAccuracyTrend(model, days.map { AccuracyTrendPoint(utcDay = it, score = score) }, latestScore = score)
        val trend = AccuracyTrend(
            days = listOf(1, 2, 5),
            series = listOf(
                series(WeatherModel.GEM, listOf(5), 90.0),
                series(WeatherModel.GFS, listOf(1, 2), 80.0),
                series(WeatherModel.ICON, listOf(5), 70.0),
            ),
        )
        val ordered = trend.orderedBy(listOf(WeatherModel.ICON, WeatherModel.ECMWF, WeatherModel.GEM, WeatherModel.ICON))
        assertEquals(listOf(WeatherModel.ICON, WeatherModel.GEM), ordered.series.map { it.model })
        assertEquals(listOf(5), ordered.days)
    }

    @Test
    fun `findAccuracyLeaderHighlight honors SCORE_PRECISION and row a11y uses selected metric check count`() {
        val leader = ModelAccuracyScore(
            model = WeatherModel.ECMWF,
            rank = 1,
            overallScore = 85.0,
            rainScore = 85.0,
            sampleCount = 20,
            rainSampleCount = 12,
        )
        val runnerUp = ModelAccuracyScore(
            model = WeatherModel.GFS,
            rank = 2,
            overallScore = 80.0 + 1e-12,
            rainScore = 80.0 + 1e-12,
            sampleCount = 20,
            rainSampleCount = 12,
        )
        val ranked = rankAccuracyScores(listOf(leader, runnerUp), AccuracyMetric.RAIN)
        assertTrue(findAccuracyLeaderHighlight(ranked, AccuracyMetric.RAIN) != null)
        val summary = buildAccuracyRowA11ySummary(
            rank = 1,
            score = leader,
            selectedMetric = AccuracyMetric.RAIN,
            settings = AppSettings(),
        )
        assertTrue(summary.contains("12 checks"), "Expected metric-specific rain check count in: $summary")
        assertFalse(summary.contains("20 checks"), "Must not speak overall check count on Rain tab: $summary")
        assertTrue(shouldUseAccuracyMetricGrid(availableWidthDp = 360f, fontScale = 2.0f))
        assertFalse(shouldUseAccuracyMetricGrid(availableWidthDp = 360f, fontScale = 1.5f))
        assertFalse(shouldUseAccuracyMetricGrid(availableWidthDp = 500f, fontScale = 2.0f))

        // RTL vs LTR metric tab auto-scroll mirroring (content=500px, viewport=300px, maxScroll=200px).
        // LTR: first tab at x=0..80 -> target=0; last tab at x=420..500 -> target=200.
        assertEquals(0, io.github.brunoalumn.skysplit.ui.models.computeMetricTabScrollTargetPx(0, 80, 300, 200, isRtl = false))
        assertEquals(200, io.github.brunoalumn.skysplit.ui.models.computeMetricTabScrollTargetPx(420, 80, 300, 200, isRtl = false))
        // RTL: first tab lies on physical right (x=420..500) -> scroll=0; last tab lies on physical left (x=0..80) -> scroll=200.
        assertEquals(0, io.github.brunoalumn.skysplit.ui.models.computeMetricTabScrollTargetPx(420, 80, 300, 200, isRtl = true))
        assertEquals(200, io.github.brunoalumn.skysplit.ui.models.computeMetricTabScrollTargetPx(0, 80, 300, 200, isRtl = true))
    }

    @Test
    fun `nothing can be verified before the first forecast is due`() {
        assertFalse(isVerificationDue(null, nowMillis = 1_000L))
        assertFalse(isVerificationDue(1_001L, nowMillis = 1_000L))
        assertTrue(isVerificationDue(1_000L, nowMillis = 1_000L))
        assertTrue(isVerificationDue(1L, nowMillis = 1_000L))

        assertEquals(60_000L, verificationWaitMillis(3_600_000L, nowMillis = 0L))
        assertEquals(30_000L, verificationWaitMillis(30_000L, nowMillis = 0L))
        assertEquals(1_000L, verificationWaitMillis(1L, nowMillis = 0L))
        // Already due: only looks whether the clock was set back.
        assertEquals(60_000L, verificationWaitMillis(0L, nowMillis = 5_000L))
    }
}
