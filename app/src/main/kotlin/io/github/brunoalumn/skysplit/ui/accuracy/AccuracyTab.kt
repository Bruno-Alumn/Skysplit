package io.github.brunoalumn.skysplit.ui.accuracy

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyExportFormat
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.AccuracyTrend
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.ModelAccuracyScore
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.ui.models.CloseGlyph
import io.github.brunoalumn.skysplit.ui.models.RefreshGlyph
import io.github.brunoalumn.skysplit.ui.models.ShareGlyph
import io.github.brunoalumn.skysplit.ui.models.bindNonBreakingWeatherUnits
import io.github.brunoalumn.skysplit.ui.models.formatWrappedMetadataLines
import io.github.brunoalumn.skysplit.ui.models.splitMiddotSeparatedLines
import io.github.brunoalumn.skysplit.ui.sheets.MinimalOutlineButton
import io.github.brunoalumn.skysplit.ui.sheets.MinimalSwitch
import io.github.brunoalumn.skysplit.ui.shell.FoldPostureState
import io.github.brunoalumn.skysplit.ui.shell.LayoutPosture
import io.github.brunoalumn.skysplit.ui.shell.resolveBottomChromeClearanceDp
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.sheetSurface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val MIN_CHECKS_FOR_RANKING = 6
private const val MIN_CHECKS_FOR_LEADER = 12
private const val MIN_LEAD_POINTS_FOR_HIGHLIGHT = 5.0

internal data class RankedAccuracyEntry(
    val score: ModelAccuracyScore,
    val displayRank: Int?,
    val metricChecks: Int,
    val isRankable: Boolean,
)

/**
 * Sorts accuracy rows for [selectedMetric], placing rankable models (`sampleCountFor(selectedMetric) >= 6`
 * with a finite score) first with sequential 1-based [RankedAccuracyEntry.displayRank]s, followed by
 * unrankable/preliminary models with `displayRank = null` (never fabricating ranks or leaking overall
 * ranks onto metric-specific tabs).
 */
internal fun rankAccuracyScores(
    scores: List<ModelAccuracyScore>,
    selectedMetric: AccuracyMetric,
): List<RankedAccuracyEntry> {
    if (scores.isEmpty()) return emptyList()
    val sorted = scores.sortedWith(
        compareByDescending<ModelAccuracyScore> {
            val s = it.scoreFor(selectedMetric)
            s != null && s.isFinite() && it.sampleCountFor(selectedMetric) >= MIN_CHECKS_FOR_RANKING
        }
            .thenByDescending { it.scoreFor(selectedMetric)?.isFinite() == true }
            .thenByDescending { AccuracyEngine.quantizedScoreKey(it.scoreFor(selectedMetric)) }
            .thenByDescending { it.sampleCountFor(selectedMetric) }
            .thenBy { it.model.wireId }, // like AccuracyEngine, which writes the headline
    )
    var nextRank = 1
    return sorted.map { item ->
        val checks = item.sampleCountFor(selectedMetric)
        val finiteScore = item.scoreFor(selectedMetric)?.isFinite() == true
        val rankable = finiteScore && checks >= MIN_CHECKS_FOR_RANKING
        val displayRank = if (rankable) nextRank++ else null
        RankedAccuracyEntry(
            score = item,
            displayRank = displayRank,
            metricChecks = checks,
            isRankable = rankable,
        )
    }
}

/** Only these models, in this order: the legend shows their 30-day scores, which the last day alone may not follow. */
internal fun AccuracyTrend.orderedBy(models: List<WeatherModel>): AccuracyTrend {
    val kept = models.distinct().mapNotNull { model -> series.firstOrNull { it.model == model } }
    val keptDays = kept.flatMap { s -> s.points.map { it.utcDay } }.distinct().sorted()
    return AccuracyTrend(days = keptDays, series = kept)
}

private fun Double.toScoreLabel(): String? = takeIf { it.isFinite() }?.roundToInt()?.toString()

/** Nothing can be verified before the first of the waiting forecasts is due. */
internal fun isVerificationDue(nextVerificationMillis: Long?, nowMillis: Long): Boolean =
    nextVerificationMillis != null && nextVerificationMillis <= nowMillis

/** Until the forecast is due, but a minute at most: the clock may be changed in the meantime. */
internal fun verificationWaitMillis(nextVerificationMillis: Long, nowMillis: Long): Long =
    (nextVerificationMillis - nowMillis).takeIf { it > 0L }?.coerceIn(1_000L, 60_000L) ?: 60_000L

@Composable
private fun rememberIsVerificationDue(nextVerificationMillis: Long?): Boolean {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Checked at every return, as delays stand still while the device sleeps. Nothing runs in the background.
    val nowMillis by produceState(System.currentTimeMillis(), nextVerificationMillis, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            value = System.currentTimeMillis()
            while (nextVerificationMillis != null) {
                delay(verificationWaitMillis(nextVerificationMillis, value))
                value = System.currentTimeMillis()
            }
        }
    }
    return isVerificationDue(nextVerificationMillis, nowMillis)
}

internal fun findAccuracyLeaderHighlight(
    ranked: List<RankedAccuracyEntry>,
    selectedMetric: AccuracyMetric,
): Pair<ModelAccuracyScore, Double>? {
    if (ranked.size < 2) return null
    val first = ranked[0]
    val second = ranked[1]
    if (!first.isRankable || !second.isRankable) return null
    if (first.metricChecks < MIN_CHECKS_FOR_LEADER) return null
    val firstScore = first.score.scoreFor(selectedMetric)?.takeIf { it.isFinite() } ?: return null
    val secondScore = second.score.scoreFor(selectedMetric)?.takeIf { it.isFinite() } ?: return null
    val lead = firstScore - secondScore
    return if (lead >= MIN_LEAD_POINTS_FOR_HIGHLIGHT - AccuracyEngine.SCORE_PRECISION) first.score to lead else null
}

internal data class AccuracySplitWeights(
    val leftWeight: Float,
    val rightWeight: Float,
)

@androidx.compose.runtime.Immutable
internal data class AccuracyGlyphMetrics(
    val meshDotDp: Float,
    val headerActionGlyphDp: Float,
    val leaderDotDp: Float,
    val leaderboardDotDp: Float,
    val scoreBarHeightDp: Float,
    val trendLegendDotDp: Float,
    val trendLegendGapDp: Float,
    val trendClearGlyphDp: Float,
    val tooltipDotDp: Float,
)

/**
 * Pure proportional micro-glyph & dot sizing for [AccuracyTab] across `1.0x–2.0x` font scales so
 * leaderboard/trend/leader/mesh dots and header action icons stay optically balanced beside scaled
 * text without crowding narrow phones or unfolded foldables.
 */
internal fun resolveAccuracyGlyphMetrics(fontScale: Float): AccuracyGlyphMetrics {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale.coerceIn(1f, 2.2f) else 1f
    val t = ((safeScale - 1f) / 1.0f).coerceIn(0f, 1f)
    return AccuracyGlyphMetrics(
        meshDotDp = 6f + 3.5f * t,
        headerActionGlyphDp = 14f + 6f * t,
        leaderDotDp = 8.5f + 4f * t,
        leaderboardDotDp = 8.5f + 4f * t,
        scoreBarHeightDp = 3.5f + 1.5f * t,
        trendLegendDotDp = 6.5f + 3.5f * t,
        trendLegendGapDp = 5f + 2f * t,
        trendClearGlyphDp = 11f + 5f * t,
        tooltipDotDp = 6f + 1.5f * t,
    )
}

/**
 * Unfolded foldables and tablets (`LayoutPosture.WIDE_SPLIT`, `>= 600dp` including `701dp`) render
 * Accuracy as a balanced two-pane layout whenever leaderboard rows exist so the chart & summary sit
 * cleanly beside the full Model Leaderboard.
 */
internal fun shouldUseTwoPaneAccuracyLayout(
    posture: FoldPostureState,
    hasLeaderboardRows: Boolean,
): Boolean = posture.posture == LayoutPosture.WIDE_SPLIT && hasLeaderboardRows

/**
 * Balanced `0.48f` / `0.52f` split weights for unfolded foldables & tablets, respecting physical
 * vertical hinges when in book posture.
 */
internal fun resolveAccuracySplitWeights(posture: FoldPostureState): AccuracySplitWeights {
    if (posture.isBookPosture) {
        val left = posture.splitRatio.coerceIn(0.42f, 0.54f)
        return AccuracySplitWeights(leftWeight = left, rightWeight = (1f - left).coerceAtLeast(0.42f))
    }
    return AccuracySplitWeights(leftWeight = 0.48f, rightWeight = 0.52f)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccuracyTab(
    state: SkysplitUiState,
    actions: SkysplitActions,
    modifier: Modifier = Modifier,
    posture: FoldPostureState = FoldPostureState(),
    demoScrubIndex: Int? = null,
) {
    val colors = LocalSkysplitColors.current
    val context = LocalContext.current
    val summary = state.accuracySummary
    val selectedMetric = state.selectedAccuracyMetric
    val settings = state.settings
    val cityTimeZone = state.activeCity?.timeZoneId ?: "UTC"

    val use24Hour = remember(settings.clockFormat, context) {
        when (settings.clockFormat) {
            ClockFormat.H24 -> true
            ClockFormat.H12 -> false
            ClockFormat.SYSTEM -> DateFormat.is24HourFormat(context)
        }
    }

    val rankedEntries = remember(summary, selectedMetric) {
        rankAccuracyScores(summary?.scores.orEmpty(), selectedMetric)
    }

    val maxChecks = remember(rankedEntries) {
        rankedEntries.maxOfOrNull { it.metricChecks } ?: 0
    }
    val isWarming = summary == null || rankedEntries.none { it.isRankable }

    val leaderHighlight = remember(rankedEntries, selectedMetric, isWarming) {
        if (isWarming) null else findAccuracyLeaderHighlight(rankedEntries, selectedMetric)
    }

    val overallRankedCount = remember(summary) {
        summary?.scores?.count { it.rank != null } ?: 0
    }
    val rawTrend = summary?.trend
    val rankedModels = remember(rankedEntries) {
        rankedEntries.mapNotNull { entry -> if (entry.displayRank != null) entry.score.model else null }
    }
    val headlineScores = remember(rankedEntries, selectedMetric) {
        buildMap<WeatherModel, String>(rankedEntries.size) {
            rankedEntries.forEach { entry ->
                if (entry.displayRank != null) {
                    entry.score.scoreFor(selectedMetric)?.takeIf { it.isFinite() }?.let { s ->
                        put(entry.score.model, s.roundToInt().toString())
                    }
                }
            }
        }
    }
    val filteredTrend = remember(rawTrend, rankedModels) { rawTrend?.orderedBy(rankedModels) }
    val canVerify = rememberIsVerificationDue(summary?.nextVerificationMillis)

    val useTwoPane = shouldUseTwoPaneAccuracyLayout(
        posture = posture,
        hasLeaderboardRows = rankedEntries.isNotEmpty(),
    )
    val canExport = summary != null && summary.scores.any { it.sampleCount > 0 }
    val cityLabel = summary?.cityName?.takeIf { it.isNotBlank() }
        ?: state.activeCity?.name
        ?: "Select a city"
    val windowDays = summary?.windowDays ?: 30
    val headline = summary?.headline?.trim().orEmpty()
    val nextDueLabel = summary?.nextVerificationMillis?.let {
        "Next check ${formatShortTime(it, cityTimeZone, use24Hour)}"
    }
    val fontScale = LocalDensity.current.fontScale
    val bottomChromeClearance = resolveBottomChromeClearanceDp(
        usesSideRail = posture.usesSideRail,
        fontScale = fontScale,
    ).dp

    if (useTwoPane) {
        val splitWeights = resolveAccuracySplitWeights(posture)
        val hingeGap = posture.hingeBoundsDp
            ?.let { (it.right - it.left).coerceIn(16.dp, 64.dp) }
            ?: 1.dp

        Column(
            modifier = modifier
                .fillMaxSize()
                .background(colors.paper),
        ) {
            // Full-width calm editorial header above the balanced two-pane deck
            AccuracyEditorialHeader(
                cityLabel = cityLabel,
                windowDays = windowDays,
                isAccuracyMeshActive = state.syncState.isAccuracyMeshActive,
                meshPeerCount = state.syncState.peers.size,
                isWarming = isWarming,
                canExport = canExport,
                onExport = actions::exportAccuracy,
                canVerify = canVerify,
                nextDueLabel = nextDueLabel,
                onVerifyNow = actions::verifyAccuracyNow,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            )
            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                // Left pane (0.48f): Metric tabs + Leader/Status + Weighting toggle + History trend chart + footnote
                Column(
                    modifier = Modifier
                        .weight(splitWeights.leftWeight)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = bottomChromeClearance),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    AccuracyMetricTabs(
                        selectedMetric = selectedMetric,
                        onSelectMetric = actions::selectAccuracyMetric,
                        compactHorizontalPadding = true,
                    )

                    if (headline.isNotBlank() && !isWarming && leaderHighlight == null) {
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.softInk,
                        )
                    }

                    if (isWarming) {
                        AccuracyWarmingCard(
                            checksCompleted = maxChecks.coerceAtMost(MIN_CHECKS_FOR_RANKING),
                            pendingCount = summary?.pendingCount ?: 0,
                            nextVerificationMillis = summary?.nextVerificationMillis,
                            rankingReadyMillis = summary?.rankingReadyMillis,
                            timeZoneId = cityTimeZone,
                            use24Hour = use24Hour,
                            hasActiveCity = state.activeCity != null,
                            canVerify = canVerify,
                            onVerifyNow = actions::verifyAccuracyNow,
                        )
                    }

                    if (leaderHighlight != null) {
                        val (leader, leadMargin) = leaderHighlight
                        AccuracyLeaderHighlight(
                            leader = leader,
                            leadMargin = leadMargin,
                            selectedMetric = selectedMetric,
                            settings = settings,
                        )
                    }

                    if (!isWarming || settings.weightConsensusByAccuracy) {
                        HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                        AccuracyWeightedConsensusRow(
                            enabled = settings.weightConsensusByAccuracy,
                            rankedCount = overallRankedCount,
                            comparison = state.comparisonData,
                            settings = settings,
                            onToggle = actions::setWeightConsensusByAccuracy,
                        )
                    }

                    if (filteredTrend != null && filteredTrend.days.size >= 2 && filteredTrend.series.any { it.points.size >= 2 }) {
                        HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                        AccuracyTrendSparklineCard(
                            trend = filteredTrend,
                            selectedMetric = selectedMetric,
                            headlineScores = headlineScores,
                            demoScrubIndex = demoScrubIndex,
                        )
                    }

                    if (!isWarming) {
                        HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                        val footerLines = remember(nextDueLabel, fontScale) {
                            formatWrappedMetadataLines(
                                parts = listOfNotNull(
                                    "Verified automatically at 6\u00A0h, 12\u00A0h, and 24\u00A0h lead times",
                                    nextDueLabel,
                                ),
                                fontScale = fontScale,
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            footerLines.forEach { line ->
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                    color = colors.softInk,
                                )
                            }
                        }
                    }
                }

                // Book-posture hinge clearance or crisp vertical hairline
                if (posture.isBookPosture) {
                    Spacer(modifier = Modifier.width(hingeGap))
                } else {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(colors.hairline),
                    )
                }

                // Right pane (0.52f): Full Model Leaderboard above the fold beside the chart
                Column(
                    modifier = Modifier
                        .weight(splitWeights.rightWeight)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(start = 16.dp, end = 20.dp, top = 14.dp, bottom = bottomChromeClearance),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (isWarming) "Preliminary readings" else "Model leaderboard",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.2.sp,
                            ),
                            color = colors.softInk,
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .semantics { heading() },
                        )
                        val rankedModelsCount = rankedEntries.count { it.isRankable }
                        if (!isWarming && rankedModelsCount > 0) {
                            val countLines = remember(selectedMetric, rankedModelsCount, fontScale) {
                                formatWrappedMetadataLines(
                                    parts = listOf(
                                        selectedMetric.label,
                                        Formatters.formatCount(rankedModelsCount, "model", "models"),
                                    ),
                                    fontScale = fontScale,
                                )
                            }
                            Column(
                                horizontalAlignment = if (countLines.size > 1) Alignment.Start else Alignment.End,
                            ) {
                                countLines.forEach { line ->
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = colors.softInk,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }

                    Column(modifier = Modifier.fillMaxWidth()) {
                        rankedEntries.forEachIndexed { index, entry ->
                            key(entry.score.model) {
                                if (index > 0) {
                                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                                }
                                AccuracyModelRow(
                                    rank = if (isWarming) null else entry.displayRank,
                                    score = entry.score,
                                    selectedMetric = selectedMetric,
                                    settings = settings,
                                    compactDensity = true,
                                )
                            }
                        }
                    }
                }
            }
        }
        return
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.paper),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = bottomChromeClearance),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            AccuracyEditorialHeader(
                cityLabel = cityLabel,
                windowDays = windowDays,
                isAccuracyMeshActive = state.syncState.isAccuracyMeshActive,
                meshPeerCount = state.syncState.peers.size,
                isWarming = isWarming,
                canExport = canExport,
                onExport = actions::exportAccuracy,
                canVerify = canVerify,
                nextDueLabel = nextDueLabel,
                onVerifyNow = actions::verifyAccuracyNow,
                modifier = Modifier.fillMaxWidth(),
            )

            AccuracyMetricTabs(
                selectedMetric = selectedMetric,
                onSelectMetric = actions::selectAccuracyMetric,
            )

            if (headline.isNotBlank() && !isWarming && leaderHighlight == null) {
                Text(
                    text = headline,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.softInk,
                )
            }

            if (isWarming) {
                AccuracyWarmingCard(
                    checksCompleted = maxChecks.coerceAtMost(MIN_CHECKS_FOR_RANKING),
                    pendingCount = summary?.pendingCount ?: 0,
                    nextVerificationMillis = summary?.nextVerificationMillis,
                    rankingReadyMillis = summary?.rankingReadyMillis,
                    timeZoneId = cityTimeZone,
                    use24Hour = use24Hour,
                    hasActiveCity = state.activeCity != null,
                    canVerify = canVerify,
                    onVerifyNow = actions::verifyAccuracyNow,
                )
            }

            if (leaderHighlight != null) {
                val (leader, leadMargin) = leaderHighlight
                AccuracyLeaderHighlight(
                    leader = leader,
                    leadMargin = leadMargin,
                    selectedMetric = selectedMetric,
                    settings = settings,
                )
            }

            if (!isWarming || settings.weightConsensusByAccuracy) {
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                AccuracyWeightedConsensusRow(
                    enabled = settings.weightConsensusByAccuracy,
                    rankedCount = overallRankedCount,
                    comparison = state.comparisonData,
                    settings = settings,
                    onToggle = actions::setWeightConsensusByAccuracy,
                )
            }

            if (filteredTrend != null && filteredTrend.days.size >= 2 && filteredTrend.series.any { it.points.size >= 2 }) {
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                AccuracyTrendSparklineCard(
                    trend = filteredTrend,
                    selectedMetric = selectedMetric,
                    headlineScores = headlineScores,
                    demoScrubIndex = demoScrubIndex,
                )
            }

            if (rankedEntries.isNotEmpty()) {
                if (isWarming) {
                    Text(
                        text = "Preliminary readings",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.softInk,
                        modifier = Modifier.semantics { heading() },
                    )
                } else {
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    rankedEntries.forEachIndexed { index, entry ->
                        key(entry.score.model) {
                            if (index > 0) {
                                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                            }
                            AccuracyModelRow(
                                rank = if (isWarming) null else entry.displayRank,
                                score = entry.score,
                                selectedMetric = selectedMetric,
                                settings = settings,
                            )
                        }
                    }
                }
            }

            if (!isWarming) {
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                val footerLines = remember(nextDueLabel, fontScale) {
                    formatWrappedMetadataLines(
                        parts = listOfNotNull(
                            "Verified automatically at 6\u00A0h, 12\u00A0h, and 24\u00A0h lead times",
                            nextDueLabel,
                        ),
                        fontScale = fontScale,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    footerLines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = colors.softInk,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccuracyEditorialHeader(
    cityLabel: String,
    windowDays: Int,
    isAccuracyMeshActive: Boolean,
    meshPeerCount: Int,
    isWarming: Boolean,
    canExport: Boolean,
    onExport: (AccuracyExportFormat) -> Unit,
    canVerify: Boolean,
    nextDueLabel: String? = null,
    onVerifyNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val fontScale = density.fontScale
    val glyphMetrics = remember(fontScale) { resolveAccuracyGlyphMetrics(fontScale) }
    val subtitleLines = remember(cityLabel, windowDays, fontScale) {
        formatWrappedMetadataLines(
            parts = listOf(cityLabel, "Last ${Formatters.formatCount(windowDays, "day", "days")}"),
            fontScale = fontScale,
        )
    }
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Accuracy",
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.ink,
                modifier = Modifier.semantics { heading() },
            )
            subtitleLines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.softInk,
                )
            }
            if (isAccuracyMeshActive) {
                val meshLines = remember(meshPeerCount, fontScale) {
                    if (meshPeerCount > 0) {
                        formatWrappedMetadataLines(
                            parts = listOf(
                                "Tailscale accuracy mesh",
                                "pooled with ${Formatters.formatCount(meshPeerCount, "peer", "peers")}",
                            ),
                            fontScale = fontScale,
                        )
                    } else {
                        listOf("Tailscale accuracy mesh active")
                    }
                }
                val meshDotSize = glyphMetrics.meshDotDp.dp
                val meshDotTopPad = ((with(density) { MaterialTheme.typography.labelSmall.lineHeight.toDp() } - meshDotSize) / 2f)
                    .coerceAtLeast(0.dp)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(if (fontScale >= 1.5f) 8.dp else 6.dp),
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = meshDotTopPad)
                            .size(meshDotSize)
                            .clip(CircleShape)
                            .background(colors.positive),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        meshLines.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.softInk,
                            )
                        }
                    }
                }
            }
        }

        if (!isWarming || canExport) {
            var exportMenuExpanded by remember { mutableStateOf(false) }
            // Calm, borderless editorial instrument actions (>= 48dp hit targets, zero pill capsules)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (canExport) {
                    Box {
                        Row(
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button) { exportMenuExpanded = true }
                                .semantics { contentDescription = "Export accuracy verification as CSV or JSON" }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ShareGlyph(color = colors.softInk, size = glyphMetrics.headerActionGlyphDp.dp)
                            Text(
                                text = "Export",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = colors.ink,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        DropdownMenu(
                            expanded = exportMenuExpanded,
                            onDismissRequest = { exportMenuExpanded = false },
                            containerColor = colors.sheetSurface,
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Export CSV",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.ink,
                                    )
                                },
                                onClick = {
                                    exportMenuExpanded = false
                                    onExport(AccuracyExportFormat.CSV)
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Export JSON",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.ink,
                                    )
                                },
                                onClick = {
                                    exportMenuExpanded = false
                                    onExport(AccuracyExportFormat.JSON)
                                },
                            )
                        }
                    }
                }

                // In warming state, AccuracyWarmingCard renders the single "Verify now" action.
                if (!isWarming) {
                    Row(
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .alpha(if (canVerify) 1f else 0.45f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = canVerify, role = Role.Button, onClick = onVerifyNow)
                            .semantics {
                                contentDescription = "Verify forecast accuracy now"
                                if (!canVerify) {
                                    stateDescription = nextDueLabel ?: "No forecasts waiting"
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RefreshGlyph(color = colors.softInk, size = glyphMetrics.headerActionGlyphDp.dp)
                        Text(
                            text = "Verify now",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Computes subtle leading/trailing edge-fade opacities for the single-row Accuracy metric tab strip.
 * Returns `(0f, 0f)` whenever all 4 tabs fit without horizontal scrolling or before initial layout.
 */
internal fun accuracyTabEdgeFadeAlphas(
    scrollValue: Int,
    maxScrollValue: Int,
    fadeRampPx: Float = 24f,
): Pair<Float, Float> {
    if (maxScrollValue <= 0 || maxScrollValue == Int.MAX_VALUE || fadeRampPx <= 0f) return 0f to 0f
    val clamped = scrollValue.coerceIn(0, maxScrollValue)
    val startAlpha = (clamped / fadeRampPx).coerceIn(0f, 1f)
    val endAlpha = ((maxScrollValue - clamped) / fadeRampPx).coerceIn(0f, 1f)
    return startAlpha to endAlpha
}

/**
 * Width (in dp) of the smooth overflow edge-fade scrim on the Accuracy metric tab strip.
 * Expands slightly at large font scales so overflowing labels (e.g. `Wind` at 360dp 2.0x)
 * dissolve completely into the paper surface before the clip edge.
 */
internal fun accuracyTabFadeWidthDp(
    fontScale: Float,
    compactHorizontalPadding: Boolean,
): Float {
    val safeFont = if (fontScale.isFinite()) fontScale.coerceIn(1f, 2.5f) else 1f
    val base = if (compactHorizontalPadding) 34f else 38f
    return (base + (safeFont - 1f) * 10f).coerceIn(34f, 48f)
}

internal fun shouldUseAccuracyMetricGrid(
    availableWidthDp: Float,
    fontScale: Float,
): Boolean {
    if (!availableWidthDp.isFinite() || !fontScale.isFinite()) return false
    return availableWidthDp < 420f && fontScale >= 1.8f
}

@Composable
private fun AccuracyMetricTabs(
    selectedMetric: AccuracyMetric,
    onSelectMetric: (AccuracyMetric) -> Unit,
    compactHorizontalPadding: Boolean = false,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (shouldUseAccuracyMetricGrid(maxWidth.value, density.fontScale)) {
            val trackShape = RoundedCornerShape(12.dp)
            val tileShape = RoundedCornerShape(9.dp)
            val activeTileBg = if (colors.isDark) colors.strongWash else colors.paper
            val activeTileBorder = if (colors.isDark) Color.Transparent else colors.strongLine.copy(alpha = 0.45f)
            val rows = remember { AccuracyMetric.entries.chunked(2) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(trackShape)
                    .background(colors.wash)
                    .padding(3.dp)
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                rows.forEach { rowMetrics ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        rowMetrics.forEach { metric ->
                            val isSelected = metric == selectedMetric
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(tileShape)
                                    .background(if (isSelected) activeTileBg else Color.Transparent)
                                    .then(
                                        if (isSelected && !colors.isDark) {
                                            Modifier.border(0.75.dp, activeTileBorder, tileShape)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .semantics { selected = isSelected }
                                    .clickable(role = Role.Tab) { onSelectMetric(metric) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = metric.label,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = if (isSelected) colors.ink else colors.softInk,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            val scrollState = rememberScrollState()
            val tabBoundsPx = remember { mutableStateMapOf<AccuracyMetric, Pair<Int, Int>>() }
            val viewportWidthPx = with(density) { maxWidth.roundToPx() }
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            val selectedBounds = tabBoundsPx[selectedMetric]
            LaunchedEffect(selectedMetric, selectedBounds, scrollState.maxValue, viewportWidthPx, isRtl) {
                if (scrollState.maxValue > 0 && selectedBounds != null) {
                    val (leftPx, widthPx) = selectedBounds
                    val target = io.github.brunoalumn.skysplit.ui.models.computeMetricTabScrollTargetPx(
                        leftPx = leftPx,
                        widthPx = widthPx,
                        viewportWidthPx = viewportWidthPx,
                        maxScrollPx = scrollState.maxValue,
                        isRtl = isRtl,
                    )
                    scrollState.animateScrollTo(target)
                }
            }
            val tabPadX = when {
                compactHorizontalPadding -> 8.dp
                density.fontScale >= 1.5f -> 8.dp
                else -> 12.dp
            }
            val fadeWidthDp = accuracyTabFadeWidthDp(
                fontScale = density.fontScale,
                compactHorizontalPadding = compactHorizontalPadding,
            ).dp
            Column {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawWithContent {
                            drawContent()
                            val (startAlpha, endAlpha) = accuracyTabEdgeFadeAlphas(
                                scrollValue = scrollState.value,
                                maxScrollValue = scrollState.maxValue,
                            )
                            val fadeW = fadeWidthDp.toPx().coerceAtMost(size.width * 0.28f)
                            val isRtl = layoutDirection == LayoutDirection.Rtl
                            if (startAlpha > 0.01f) {
                                val leftX = if (isRtl) size.width - fadeW else 0f
                                val startStops = if (isRtl) {
                                    arrayOf(
                                        0.00f to Color.Transparent,
                                        0.45f to colors.paper.copy(alpha = 0.58f * startAlpha),
                                        0.84f to colors.paper.copy(alpha = startAlpha),
                                        1.00f to colors.paper.copy(alpha = startAlpha),
                                    )
                                } else {
                                    arrayOf(
                                        0.00f to colors.paper.copy(alpha = startAlpha),
                                        0.16f to colors.paper.copy(alpha = startAlpha),
                                        0.55f to colors.paper.copy(alpha = 0.58f * startAlpha),
                                        1.00f to Color.Transparent,
                                    )
                                }
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colorStops = startStops,
                                        startX = leftX,
                                        endX = leftX + fadeW,
                                    ),
                                    topLeft = Offset(leftX, 0f),
                                    size = Size(fadeW, size.height),
                                )
                            }
                            if (endAlpha > 0.01f) {
                                val leftX = if (isRtl) 0f else size.width - fadeW
                                val endStops = if (isRtl) {
                                    arrayOf(
                                        0.00f to colors.paper.copy(alpha = endAlpha),
                                        0.16f to colors.paper.copy(alpha = endAlpha),
                                        0.55f to colors.paper.copy(alpha = 0.58f * endAlpha),
                                        1.00f to Color.Transparent,
                                    )
                                } else {
                                    arrayOf(
                                        0.00f to Color.Transparent,
                                        0.45f to colors.paper.copy(alpha = 0.58f * endAlpha),
                                        0.84f to colors.paper.copy(alpha = endAlpha),
                                        1.00f to colors.paper.copy(alpha = endAlpha),
                                    )
                                }
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colorStops = endStops,
                                        startX = leftX,
                                        endX = leftX + fadeW,
                                    ),
                                    topLeft = Offset(leftX, 0f),
                                    size = Size(fadeW, size.height),
                                )
                            }
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(scrollState)
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(if (compactHorizontalPadding) 2.dp else 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AccuracyMetric.entries.forEach { metric ->
                            val isSelected = metric == selectedMetric
                            Column(
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .onGloballyPositioned { coords ->
                                        tabBoundsPx[metric] = coords.positionInParent().x.roundToInt() to coords.size.width
                                    }
                                    .clip(RoundedCornerShape(10.dp))
                                    .semantics { selected = isSelected }
                                    .clickable(role = Role.Tab) { onSelectMetric(metric) }
                                    .padding(horizontal = tabPadX, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    text = metric.label,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = if (isSelected) colors.ink else colors.softInk,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Box(
                                    modifier = Modifier
                                        .size(width = 24.dp, height = 2.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) colors.ink else Color.Transparent),
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            }
        }
    }
}

@Composable
private fun AccuracyWarmingCard(
    checksCompleted: Int,
    pendingCount: Int,
    nextVerificationMillis: Long?,
    rankingReadyMillis: Long?,
    timeZoneId: String,
    use24Hour: Boolean,
    hasActiveCity: Boolean,
    canVerify: Boolean,
    onVerifyNow: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!hasActiveCity) {
            Text(
                text = "Choose a city to track accuracy",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.ink,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Skysplit verifies each model against observed weather at 6\u00A0h, 12\u00A0h, and 24\u00A0h lead times.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.softInk,
            )
            return@Column
        }

        val warmingHeadingLines = remember(checksCompleted, fontScale) {
            formatWrappedMetadataLines(
                parts = listOf("Learning accuracy", "$checksCompleted/$MIN_CHECKS_FOR_RANKING checks"),
                fontScale = fontScale,
            )
        }
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) {
                heading()
                contentDescription = "Learning accuracy, $checksCompleted of $MIN_CHECKS_FOR_RANKING checks completed"
            },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            warmingHeadingLines.forEachIndexed { idx, line ->
                Text(
                    text = line,
                    style = if (idx == 0) {
                        MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        )
                    } else {
                        MaterialTheme.typography.bodySmall.copy(
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        )
                    },
                    color = if (idx == 0) colors.ink else colors.softInk,
                )
            }
        }

        // Minimalist progress bar
        val progress = (checksCompleted.toFloat() / MIN_CHECKS_FOR_RANKING.toFloat()).coerceIn(0f, 1f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(CircleShape)
                .background(colors.wash),
        ) {
            if (progress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(colors.ink),
                )
            }
        }

        Text(
            text = "Skysplit snapshots each model's forecast and verifies it automatically against observed weather at 6\u00A0h, 12\u00A0h, and 24\u00A0h lead times.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.softInk,
        )

        val details = buildList {
            if (pendingCount > 0) {
                add("$pendingCount ${if (pendingCount == 1) "snapshot" else "snapshots"} pending")
            }
            if (nextVerificationMillis != null) {
                add("Next check ${formatShortTime(nextVerificationMillis, timeZoneId, use24Hour)}")
            }
            if (rankingReadyMillis != null) {
                add("Ranking ready ${formatShortDate(rankingReadyMillis, timeZoneId)}")
            }
        }
        if (details.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                details.forEach { detail ->
                    Text(
                        text = bindNonBreakingWeatherUnits(detail),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = colors.ink,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        val verifyWaitingReason = remember(nextVerificationMillis, timeZoneId, use24Hour) {
            nextVerificationMillis?.let { "Next check ${formatShortTime(it, timeZoneId, use24Hour)}" }
                ?: "No forecasts waiting"
        }
        MinimalOutlineButton(
            label = "Verify now",
            onClick = onVerifyNow,
            enabled = canVerify,
            modifier = Modifier.semantics {
                contentDescription = "Verify forecast accuracy now"
                if (!canVerify) {
                    stateDescription = verifyWaitingReason
                }
            },
        )
    }
}

@Composable
private fun AccuracyLeaderHighlight(
    leader: ModelAccuracyScore,
    leadMargin: Double,
    selectedMetric: AccuracyMetric,
    settings: AppSettings,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val fontScale = density.fontScale
    val glyphMetrics = remember(fontScale) { resolveAccuracyGlyphMetrics(fontScale) }
    val metricPhrase = when (selectedMetric) {
        AccuracyMetric.OVERALL -> "overall"
        AccuracyMetric.TEMPERATURE -> "on temperature"
        AccuracyMetric.RAIN -> "on rain"
        AccuracyMetric.WIND -> "on wind"
    }
    val biasNote = resolveBiasNote(leader, selectedMetric, settings)

    val leadPts = leadMargin.takeIf { it.isFinite() }?.roundToInt() ?: 0
    val leaderChecks = leader.sampleCountFor(selectedMetric)
    val sublineParts = remember(leadPts, leaderChecks, biasNote, fontScale) {
        formatWrappedMetadataLines(
            parts = buildList {
                add("${Formatters.formatCount(leadPts, "point", "points")} ahead")
                add(Formatters.formatCount(leaderChecks, "check", "checks"))
                if (biasNote != null) add(biasNote)
            },
            fontScale = fontScale,
        )
    }
    val spokenLeader = buildString {
        append("${leader.model.displayName} leads $metricPhrase, ")
        append("${Formatters.formatCount(leadPts, "point", "points")} ahead across ")
        append(Formatters.formatCount(leaderChecks, "check", "checks"))
        if (biasNote != null) append(". $biasNote")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                heading()
                contentDescription = spokenLeader
            },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val leaderDotSize = glyphMetrics.leaderDotDp.dp
        val titleLineHeightDp = with(density) { MaterialTheme.typography.titleSmall.lineHeight.toDp() }
        val leaderDotTopPad = ((titleLineHeightDp - leaderDotSize) / 2f).coerceAtLeast(0.dp)
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (fontScale >= 1.5f) 10.dp else 8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .padding(top = leaderDotTopPad)
                    .size(leaderDotSize)
                    .clip(CircleShape)
                    .background(colors.modelColor(leader.model)),
            )
            Text(
                text = "${leader.model.displayName} leads $metricPhrase",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            sublineParts.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.softInk,
                )
            }
        }
    }
}

internal fun buildAccuracyRowA11ySummary(
    rank: Int?,
    score: ModelAccuracyScore,
    selectedMetric: AccuracyMetric,
    settings: AppSettings,
): String {
    val metricScore = score.scoreFor(selectedMetric)?.takeIf { it.isFinite() }
    val biasNote = resolveBiasNote(score, selectedMetric, settings)
    return buildString {
        if (rank != null) append("Rank $rank, ") else append("Preliminary, ")
        append(score.model.displayName)
        if (metricScore != null) {
            append(", score ${metricScore.roundToInt()} out of 100")
        } else {
            append(", no score yet")
        }
        if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.TEMPERATURE) {
            score.temperatureMaeC?.takeIf { it.isFinite() }?.let { maeC ->
                append(". Temperature mean error plus or minus ${formatTempDelta(maeC, settings.tempUnit)}")
            }
        }
        if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.RAIN) {
            score.rainHitRatePct?.takeIf { it.isFinite() }?.let { hitPct ->
                append(". Rain ${hitPct.coerceIn(0.0, 100.0).roundToInt()} percent hits")
            }
        }
        if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.WIND) {
            score.windMaeMs?.takeIf { it.isFinite() }?.let { maeMs ->
                append(". Wind mean error plus or minus ${formatWindDelta(maeMs, settings.windUnit)}")
            }
        }
        append(". ${Formatters.formatCount(score.sampleCountFor(selectedMetric), "check", "checks")}")
        if (biasNote != null) append(". $biasNote")
        val validLeads = score.leadScores.filter { it.score?.isFinite() == true && it.sampleCount > 0 }
        if (validLeads.isNotEmpty()) {
            val leadPhrase = validLeads.joinToString(", ") {
                "${it.leadHours} hour ${it.score?.roundToInt()}"
            }
            append(". By lead time: $leadPhrase")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccuracyModelRow(
    rank: Int?,
    score: ModelAccuracyScore,
    selectedMetric: AccuracyMetric,
    settings: AppSettings,
    compactDensity: Boolean = false,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val glyphMetrics = remember(density.fontScale) { resolveAccuracyGlyphMetrics(density.fontScale) }
    val modelColor = colors.modelColor(score.model)
    val metricScore = score.scoreFor(selectedMetric)?.takeIf { it.isFinite() }
    val normalizedBar = ((metricScore ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
    val biasNote = remember(score, selectedMetric, settings) {
        resolveBiasNote(score, selectedMetric, settings)
    }
    val spokenRow = remember(rank, score, selectedMetric, settings) {
        buildAccuracyRowA11ySummary(rank, score, selectedMetric, settings)
    }
    val rankMinWidth = 24.dp * density.fontScale.coerceIn(1f, 1.35f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = spokenRow
            }
            .padding(vertical = if (compactDensity) 10.dp else 13.dp),
        verticalArrangement = Arrangement.spacedBy(if (compactDensity) 6.dp else 7.dp),
    ) {
        // Top line: strictly aligned #rank + model dot + name + right-aligned tabular score
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = rank?.let { "#$it" } ?: "—",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.softInk,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.widthIn(min = rankMinWidth),
                )
                Box(
                    modifier = Modifier
                        .size(glyphMetrics.leaderboardDotDp.dp)
                        .clip(CircleShape)
                        .background(modelColor),
                )
                Text(
                    text = score.model.displayName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Text(
                text = metricScore?.roundToInt()?.toString() ?: "—",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = if (metricScore != null) colors.ink else colors.softInk,
                maxLines = 1,
                softWrap = false,
            )
        }

        // Minimalist score bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(glyphMetrics.scoreBarHeightDp.dp)
                .clip(CircleShape)
                .background(colors.wash),
        ) {
            if (metricScore != null && normalizedBar > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(normalizedBar)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(modelColor),
                )
            }
        }

        // Key quantitative metrics & check count (wraps cleanly up to 2x font scale, zero pills)
        val metricStats = remember(score, selectedMetric, settings) {
            buildList {
                if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.TEMPERATURE) {
                    score.temperatureMaeC?.takeIf { it.isFinite() }?.let { maeC ->
                        add("Temp MAE ±${formatTempDelta(maeC, settings.tempUnit)}")
                    }
                }
                if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.RAIN) {
                    score.rainHitRatePct?.takeIf { it.isFinite() }?.let { hitPct ->
                        add("Rain ${hitPct.coerceIn(0.0, 100.0).roundToInt()}% hits")
                    }
                }
                if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.WIND) {
                    score.windMaeMs?.takeIf { it.isFinite() }?.let { maeMs ->
                        add("Wind ±${formatWindDelta(maeMs, settings.windUnit)}")
                    }
                }
                add(Formatters.formatCount(score.sampleCountFor(selectedMetric), "check", "checks"))
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            metricStats.forEach { stat ->
                Text(
                    text = bindNonBreakingWeatherUnits(stat),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.softInk,
                )
            }
        }

        // Human-readable bias note (reflows middot-joined notes cleanly at 2.0x)
        if (biasNote != null) {
            val biasLines = remember(biasNote, density.fontScale) {
                splitMiddotSeparatedLines(biasNote, density.fontScale)
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                biasLines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = colors.softInk,
                    )
                }
            }
        }

        // Optional lead-time breakdown (+6 h / +12 h / +24 h)
        val validLeads = remember(score.leadScores) {
            score.leadScores.filter { it.score?.isFinite() == true && it.sampleCount > 0 }
        }
        if (validLeads.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                validLeads.forEach { lead ->
                    Text(
                        text = "+${lead.leadHours}\u00A0h ${lead.score?.roundToInt()}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.softInk,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

private fun resolveBiasNote(
    score: ModelAccuracyScore,
    selectedMetric: AccuracyMetric,
    settings: AppSettings,
): String? {
    val explicit = score.tendencyLabel?.trim()
    if (!explicit.isNullOrBlank()) return explicit

    if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.TEMPERATURE) {
        val biasC = score.temperatureBiasC
        if (biasC != null && biasC.isFinite() && abs(biasC) >= 0.4) {
            val formatted = formatTempDelta(abs(biasC), settings.tempUnit)
            return if (biasC > 0) "Runs warm by $formatted" else "Runs cool by $formatted"
        }
    }

    if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.RAIN) {
        val hitPct = score.rainHitRatePct
        if (hitPct != null && hitPct.isFinite() && hitPct < 60.0) {
            return "Often misses rain"
        }
    }

    if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.WIND) {
        val windBias = score.windBiasMs
        if (windBias != null && windBias.isFinite() && abs(windBias) >= 0.8) {
            val formatted = formatWindDelta(abs(windBias), settings.windUnit)
            return if (windBias > 0) "Overestimates wind by $formatted" else "Underestimates wind by $formatted"
        }
    }

    return null
}

private fun formatTempDelta(deltaC: Double, unit: TempUnit): String {
    if (!deltaC.isFinite()) return "--°"
    val value = when (unit) {
        TempUnit.CELSIUS -> deltaC
        TempUnit.FAHRENHEIT -> deltaC * 1.8
    }
    if (!value.isFinite()) return "--°"
    return "${Formatters.formatNumber(value, 1)}°"
}

private fun formatWindDelta(deltaMs: Double, unit: WindUnit): String =
    Formatters.formatWindSpeed(deltaMs, unit, decimals = 1, includeUnit = true)

private val accuracyDateFormatCache = object : ThreadLocal<HashMap<String, SimpleDateFormat>>() {
    override fun initialValue(): HashMap<String, SimpleDateFormat> = HashMap(8)
}

private val accuracyDateScratch = object : ThreadLocal<Date>() {
    override fun initialValue(): Date = Date()
}

private fun cachedAccuracyDateFormat(pattern: String, timeZoneId: String): SimpleDateFormat {
    val tz = timeZoneId.ifBlank { "UTC" }
    val locale = Locale.getDefault()
    val key = "$pattern|$tz|${locale.toLanguageTag()}"
    val map = accuracyDateFormatCache.get()!!
    return map.getOrPut(key) {
        if (map.size >= 16) map.clear()
        SimpleDateFormat(pattern, locale).apply {
            timeZone = TimeZone.getTimeZone(tz)
        }
    }
}

private fun formatAccuracyDate(pattern: String, timeZoneId: String, epochMillis: Long): String {
    val date = accuracyDateScratch.get()!!
    date.time = epochMillis
    return cachedAccuracyDateFormat(pattern, timeZoneId).format(date)
}

private fun formatShortTime(epochMillis: Long, timeZoneId: String, use24Hour: Boolean): String {
    val pattern = if (use24Hour) "HH:mm" else "h:mm a"
    return formatAccuracyDate(pattern, timeZoneId, epochMillis)
}

private fun formatShortDate(epochMillis: Long, timeZoneId: String): String {
    return formatAccuracyDate("MMM d", timeZoneId, epochMillis)
}

@Composable
private fun AccuracyWeightedConsensusRow(
    enabled: Boolean,
    rankedCount: Int,
    comparison: ComparisonData?,
    settings: AppSettings,
    onToggle: (Boolean) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    val currentTemp = comparison?.current?.temperatureC
    val isActive = enabled && comparison?.isAccuracyWeighted == true

    val subtitle = when {
        !enabled -> "Use each model's local track record instead of an equal-weight median"
        rankedCount < 2 -> "Enabled · activates automatically once 2+ models reach $MIN_CHECKS_FOR_RANKING checks"
        isActive && currentTemp != null && currentTemp.unweightedMedian != null -> {
            val weighted = formatTempValue(currentTemp.median, settings.tempUnit)
            val median = formatTempValue(currentTemp.unweightedMedian, settings.tempUnit)
            val delta = currentTemp.median - currentTemp.unweightedMedian
            if (abs(delta) >= 0.05) {
                val sign = if (delta > 0) "+" else "−"
                val deltaStr = formatTempDelta(abs(delta), settings.tempUnit)
                "Active · Now $weighted weighted vs $median median ($sign$deltaStr)"
            } else {
                "Active · Now $weighted (matches median)"
            }
        }
        else -> "Active · weighting consensus by verified 30-day accuracy"
    }
    val subtitleLines = remember(subtitle, fontScale) {
        splitMiddotSeparatedLines(subtitle, fontScale)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = enabled,
                role = Role.Switch,
                onValueChange = onToggle,
            )
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = "Weight consensus by accuracy",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = colors.ink,
            )
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                subtitleLines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.softInk,
                    )
                }
            }
        }
        MinimalSwitch(
            checked = enabled,
            onCheckedChange = null,
        )
    }
}

internal data class MonotoneCubicSegment(
    val cp1: Offset,
    val cp2: Offset,
    val end: Offset,
)

/**
 * Fritsch–Carlson monotone cubic Hermite spline segments for an ordered list of plot points.
 * Guarantees organic curvature passing through every verified daily point with zero vertical
 * overshoot (works identically in both LTR and RTL X directions).
 */
internal fun computeMonotoneCubicSegments(points: List<Offset>): List<MonotoneCubicSegment> {
    val n = points.size
    if (n < 2) return emptyList()
    if (n == 2) {
        val p0 = points[0]
        val p1 = points[1]
        val h = p1.x - p0.x
        val dy = p1.y - p0.y
        return listOf(
            MonotoneCubicSegment(
                cp1 = Offset(p0.x + h / 3f, p0.y + dy / 3f),
                cp2 = Offset(p1.x - h / 3f, p1.y - dy / 3f),
                end = p1,
            ),
        )
    }

    val d = FloatArray(n - 1)
    for (k in 0 until n - 1) {
        val dx = points[k + 1].x - points[k].x
        d[k] = if (abs(dx) > 1e-6f) (points[k + 1].y - points[k].y) / dx else 0f
    }

    val m = FloatArray(n)
    m[0] = d[0]
    m[n - 1] = d[n - 2]
    for (k in 1 until n - 1) {
        m[k] = if (d[k - 1] * d[k] <= 0f) 0f else (d[k - 1] + d[k]) * 0.5f
    }

    for (k in 0 until n - 1) {
        if (abs(d[k]) < 1e-6f) {
            m[k] = 0f
            m[k + 1] = 0f
        } else {
            val a = m[k] / d[k]
            val b = m[k + 1] / d[k]
            val r2 = a * a + b * b
            if (r2 > 9f) {
                val tau = 3f / sqrt(r2)
                m[k] = tau * a * d[k]
                m[k + 1] = tau * b * d[k]
            }
        }
    }

    val segments = ArrayList<MonotoneCubicSegment>(n - 1)
    for (k in 0 until n - 1) {
        val p0 = points[k]
        val p1 = points[k + 1]
        val h = p1.x - p0.x
        val cp1 = Offset(p0.x + h / 3f, p0.y + m[k] * h / 3f)
        val cp2 = Offset(p1.x - h / 3f, p1.y - m[k + 1] * h / 3f)
        segments.add(MonotoneCubicSegment(cp1 = cp1, cp2 = cp2, end = p1))
    }
    return segments
}

/**
 * Clean 3-tick Y-axis domain matching macOS `AccuracyView.domain`:
 * keeps span an even multiple of 20 so the midpoint tick is always a clean multiple of 10
 * (e.g. `60 / 80 / 100`, `40 / 70 / 100`, `20 / 60 / 100`).
 */
internal fun computeAccuracyTrendDomain(scores: List<Double>): Pair<Double, Double> {
    val finite = scores.filter { it.isFinite() }
    val rawMin = (finite.minOrNull() ?: 50.0).coerceIn(0.0, 100.0)
    val rawMax = (finite.maxOrNull() ?: 100.0).coerceIn(0.0, 100.0)
    var low = (floor((rawMin - 4.0) / 10.0) * 10.0).coerceAtLeast(0.0)
    var high = (ceil((rawMax + 3.0) / 10.0) * 10.0).coerceAtMost(100.0)
    if (high - low < 20.0) {
        high = (low + 20.0).coerceAtMost(100.0)
        if (high - low < 20.0) {
            low = (high - 20.0).coerceAtLeast(0.0)
        }
    }
    if ((high - low).roundToInt() % 20 != 0) {
        if (high <= 90.0) {
            high += 10.0
        } else if (low >= 10.0) {
            low -= 10.0
        }
    }
    return low to maxOf(low + 20.0, high)
}

internal fun clampedAccuracyScrubIndex(rawIndex: Int?, dayCount: Int): Int? {
    if (rawIndex == null || dayCount <= 0) return null
    return rawIndex.coerceIn(0, dayCount - 1)
}

internal fun nearestAccuracyDayIndex(
    xPx: Float,
    days: List<Int>,
    firstDay: Int,
    spanDays: Int,
    padX: Float,
    plotWidth: Float,
    isRtl: Boolean = false,
): Int? {
    if (days.isEmpty() || !xPx.isFinite()) return null
    val usable = plotWidth.coerceAtLeast(1f)
    val rawFrac = ((xPx - padX) / usable).coerceIn(0f, 1f)
    val frac = if (isRtl) 1f - rawFrac else rawFrac
    val targetDay = firstDay.toDouble() + frac.toDouble() * spanDays.coerceAtLeast(1).toDouble()
    var bestIdx = 0
    var bestDist = Double.POSITIVE_INFINITY
    for (i in days.indices) {
        val dist = abs(days[i].toDouble() - targetDay)
        if (dist < bestDist) {
            bestDist = dist
            bestIdx = i
        }
    }
    return bestIdx
}

/**
 * Computes the horizontal offset of the floating accuracy tooltip card inside the plot bounds,
 * placing it away from the scrub rule and strictly clamping inside `[edgeInsetPx, plotWidthPx - tooltipWidthPx - edgeInsetPx]`
 * so it is never clipped at left/right edges on narrow phones or `701dp` foldables.
 */
internal fun computeAccuracyTooltipX(
    anchorXPx: Float,
    plotWidthPx: Float,
    tooltipWidthPx: Float,
    gapPx: Float,
    edgeInsetPx: Float = 2f,
): Float {
    val safePlotW = if (plotWidthPx.isFinite()) plotWidthPx.coerceAtLeast(0f) else 0f
    val safeTipW = if (tooltipWidthPx.isFinite()) tooltipWidthPx.coerceAtLeast(0f) else 0f
    val safeInset = if (edgeInsetPx.isFinite()) edgeInsetPx.coerceAtLeast(0f) else 0f
    val maxLeft = (safePlotW - safeTipW - safeInset).coerceAtLeast(safeInset)
    if (!anchorXPx.isFinite()) return safeInset
    val safeGap = if (gapPx.isFinite()) gapPx.coerceAtLeast(0f) else 0f
    val rightCandidate = anchorXPx + safeGap
    val leftCandidate = anchorXPx - safeGap - safeTipW
    val preferred = if (anchorXPx <= safePlotW * 0.5f) {
        if (rightCandidate + safeTipW <= safePlotW - safeInset) rightCandidate else leftCandidate
    } else {
        if (leftCandidate >= safeInset) leftCandidate else rightCandidate
    }
    return preferred.coerceIn(safeInset, maxLeft)
}

private data class AccuracyScrubRow(
    val model: WeatherModel,
    val score: Double,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccuracyTrendSparklineCard(
    trend: AccuracyTrend,
    selectedMetric: AccuracyMetric,
    headlineScores: Map<WeatherModel, String> = emptyMap(),
    demoScrubIndex: Int? = null,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val glyphMetrics = remember(density.fontScale) { resolveAccuracyGlyphMetrics(density.fontScale) }
    val haptic = LocalHapticFeedback.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    val sortedDays = remember(trend.days) { trend.days.sorted() }
    val firstDay = remember(sortedDays) { sortedDays.firstOrNull() ?: 0 }
    val lastDay = remember(sortedDays) { sortedDays.lastOrNull() ?: firstDay }
    val spanDays = (lastDay - firstDay).coerceAtLeast(1)

    val allScores = remember(trend) {
        trend.series.flatMap { s -> s.points.mapNotNull { pt -> pt.score.takeIf { it.isFinite() } } }
    }
    val (domainMin, domainMax) = remember(allScores) {
        computeAccuracyTrendDomain(allScores)
    }

    var dragDayIndex by remember { mutableStateOf<Int?>(null) }
    var pinnedDayIndex by remember { mutableStateOf<Int?>(null) }
    var demoDismissed by remember(demoScrubIndex) { mutableStateOf(false) }

    LaunchedEffect(selectedMetric) {
        dragDayIndex = null
        pinnedDayIndex = null
    }

    val resolvedDemoIndex = remember(demoScrubIndex, demoDismissed, sortedDays.size) {
        if (demoDismissed) null else clampedAccuracyScrubIndex(demoScrubIndex, sortedDays.size)
    }
    val activeDayIndex = clampedAccuracyScrubIndex(
        rawIndex = dragDayIndex ?: pinnedDayIndex ?: resolvedDemoIndex,
        dayCount = sortedDays.size,
    )
    val activeDay = activeDayIndex?.let { sortedDays.getOrNull(it) }
    val isUserPinned = pinnedDayIndex != null && dragDayIndex == null

    val scrubRows = remember(trend.series, activeDay) {
        if (activeDay == null) {
            emptyList()
        } else {
            trend.series.mapNotNull { series ->
                val pt = series.points.firstOrNull { it.utcDay == activeDay } ?: return@mapNotNull null
                if (!pt.score.isFinite()) return@mapNotNull null
                AccuracyScrubRow(model = series.model, score = pt.score)
            }.sortedWith(
                compareByDescending<AccuracyScrubRow> { AccuracyEngine.quantizedScoreKey(it.score) }
                    .thenBy { it.model.wireId },
            )
        }
    }

    val startLabel = remember(firstDay) { formatUtcDay(firstDay) }
    val endLabel = remember(lastDay) { formatUtcDay(lastDay) }
    val activeDayLabel = remember(activeDay) { activeDay?.let(::formatUtcDay) }
    val summaryDescription = remember(
        trend, startLabel, endLabel, selectedMetric, activeDayLabel, scrubRows, headlineScores,
    ) {
        if (activeDayLabel != null && scrubRows.isNotEmpty()) {
            val detail = scrubRows.joinToString(", ") { "${it.model.displayName} ${it.score.roundToInt()}" }
            "${selectedMetric.label} accuracy on $activeDayLabel: $detail."
        } else {
            val leader = trend.series.firstOrNull()
            buildString {
                append("${selectedMetric.label} accuracy trend from $startLabel to $endLabel across ${Formatters.formatCount(trend.days.size, "verified day", "verified days")}.")
                val score = leader?.let { headlineScores[it.model] ?: it.latestScore.toScoreLabel() }
                if (score != null) append(" ${leader.model.displayName} leads with a score of $score.")
            }
        }
    }

    // Flattened directly onto paper surface (zero box-inside-box border card)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "History trend",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = colors.ink,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .semantics { heading() },
            )
            if (activeDayLabel != null) {
                if (isUserPinned) {
                    Row(
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button) {
                                pinnedDayIndex = null
                                dragDayIndex = null
                                demoDismissed = true
                            }
                            .semantics { contentDescription = "Clear selected day $activeDayLabel" }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = activeDayLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = colors.ink,
                        )
                        CloseGlyph(color = colors.softInk, size = glyphMetrics.trendClearGlyphDp.dp)
                    }
                } else {
                    Text(
                        text = activeDayLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = colors.ink,
                    )
                }
            } else {
                Text(
                    text = "$startLabel – $endLabel",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.softInk,
                )
            }
        }

        // Interactive multi-model monotone cubic Canvas + clamped floating tabular tooltip
        val sparklineHeight = 136.dp * density.fontScale.coerceIn(1f, 1.65f)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(sparklineHeight)
                .semantics {
                    contentDescription = summaryDescription
                    val a11yActions = ArrayList<CustomAccessibilityAction>(3)
                    if (sortedDays.isNotEmpty()) {
                        a11yActions.add(
                            CustomAccessibilityAction("Previous verified day") {
                                val current = activeDayIndex ?: sortedDays.size
                                pinnedDayIndex = (current - 1).coerceIn(0, sortedDays.lastIndex)
                                true
                            },
                        )
                        a11yActions.add(
                            CustomAccessibilityAction("Next verified day") {
                                val current = activeDayIndex ?: -1
                                pinnedDayIndex = (current + 1).coerceIn(0, sortedDays.lastIndex)
                                true
                            },
                        )
                        if (activeDayIndex != null) {
                            a11yActions.add(
                                CustomAccessibilityAction("Clear selected day") {
                                    pinnedDayIndex = null
                                    dragDayIndex = null
                                    demoDismissed = true
                                    true
                                },
                            )
                        }
                    }
                    customActions = a11yActions
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(min = 26.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                Text(
                    text = domainMax.roundToInt().toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.softInk,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = ((domainMin + domainMax) / 2.0).roundToInt().toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.softInk,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = domainMin.roundToInt().toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.softInk,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            val gridColor = colors.hairline
            val ruleColor = colors.ink.copy(alpha = if (colors.isDark) 0.50f else 0.42f)
            val haloColor = colors.paper
            val modelColors = remember(trend.series, colors) { trend.series.map { colors.modelColor(it.model) } }
            val sparkPath = remember { Path() }
            val pathStroke = remember(density) {
                with(density) { Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round) }
            }
            val haloStroke = remember(density) {
                with(density) { Stroke(width = 1.4.dp.toPx()) }
            }

            val latestSortedDays by rememberUpdatedState(sortedDays)
            val latestFirstDay by rememberUpdatedState(firstDay)
            val latestSpanDays by rememberUpdatedState(spanDays)
            val latestIsRtl by rememberUpdatedState(isRtl)
            val latestPinnedIdx by rememberUpdatedState(pinnedDayIndex)

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(sortedDays, isRtl) {
                        val padXPx = 5.dp.toPx().coerceAtMost(size.width * 0.25f)
                        val plotW = (size.width - padXPx * 2f).coerceAtLeast(1f)
                        detectTapGestures { offset ->
                            val tapped = nearestAccuracyDayIndex(
                                xPx = offset.x,
                                days = latestSortedDays,
                                firstDay = latestFirstDay,
                                spanDays = latestSpanDays,
                                padX = padXPx,
                                plotWidth = plotW,
                                isRtl = latestIsRtl,
                            ) ?: return@detectTapGestures
                            dragDayIndex = null
                            if (latestPinnedIdx == tapped) {
                                pinnedDayIndex = null
                                demoDismissed = true
                            } else {
                                pinnedDayIndex = tapped
                                demoDismissed = true
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    }
                    .pointerInput(sortedDays, isRtl) {
                        val padXPx = 5.dp.toPx().coerceAtMost(size.width * 0.25f)
                        val plotW = (size.width - padXPx * 2f).coerceAtLeast(1f)
                        detectHorizontalDragGestures(
                            onDragStart = { startOffset ->
                                val idx = nearestAccuracyDayIndex(
                                    xPx = startOffset.x,
                                    days = latestSortedDays,
                                    firstDay = latestFirstDay,
                                    spanDays = latestSpanDays,
                                    padX = padXPx,
                                    plotWidth = plotW,
                                    isRtl = latestIsRtl,
                                )
                                if (idx != null) {
                                    demoDismissed = true
                                    if (dragDayIndex != idx) {
                                        dragDayIndex = idx
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                val idx = nearestAccuracyDayIndex(
                                    xPx = change.position.x,
                                    days = latestSortedDays,
                                    firstDay = latestFirstDay,
                                    spanDays = latestSpanDays,
                                    padX = padXPx,
                                    plotWidth = plotW,
                                    isRtl = latestIsRtl,
                                )
                                if (idx != null && dragDayIndex != idx) {
                                    dragDayIndex = idx
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            },
                            onDragEnd = {
                                dragDayIndex?.let { pinnedDayIndex = it }
                                dragDayIndex = null
                            },
                            onDragCancel = {
                                dragDayIndex = null
                            },
                        )
                    },
            ) {
                val plotWidthPx = with(density) { maxWidth.toPx() }
                val padXPx = with(density) { 5.dp.toPx().coerceAtMost(plotWidthPx * 0.25f) }
                val usablePlotW = (plotWidthPx - padXPx * 2f).coerceAtLeast(1f)

                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (size.width <= 1f || size.height <= 1f) return@Canvas
                    val padY = (8.dp * fontScale.coerceIn(1f, 1.85f)).toPx().coerceAtMost(size.height * 0.22f)
                    val padX = 5.dp.toPx().coerceAtMost(size.width * 0.25f)
                    val w = (size.width - padX * 2f).coerceAtLeast(1f)
                    val h = (size.height - padY * 2f).coerceAtLeast(1f)
                    val scoreSpan = (domainMax - domainMin).coerceAtLeast(1.0)

                    // Three horizontal hairline reference guides
                    for (step in 0..2) {
                        val y = padY + h * (step / 2f)
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = 0.75.dp.toPx(),
                        )
                    }

                    val endDotRadius = 2.5.dp.toPx()
                    val runPoints = ArrayList<Offset>(sortedDays.size)
                    fun flushRun(lineColor: Color) {
                        if (runPoints.isEmpty()) return
                        if (runPoints.size == 1) {
                            drawCircle(color = lineColor, radius = endDotRadius, center = runPoints[0])
                        } else {
                            sparkPath.rewind()
                            sparkPath.moveTo(runPoints[0].x, runPoints[0].y)
                            val segments = computeMonotoneCubicSegments(runPoints)
                            for (seg in segments) {
                                sparkPath.cubicTo(
                                    seg.cp1.x,
                                    seg.cp1.y,
                                    seg.cp2.x,
                                    seg.cp2.y,
                                    seg.end.x,
                                    seg.end.y,
                                )
                            }
                            drawPath(
                                path = sparkPath,
                                color = lineColor,
                                style = pathStroke,
                            )
                        }
                        runPoints.clear()
                    }

                    for (idx in trend.series.indices) {
                        val modelTrend = trend.series[idx]
                        val lineColor = modelColors[idx]
                        runPoints.clear()
                        var lastOffset: Offset? = null
                        for (ptIdx in modelTrend.points.indices) {
                            val pt = modelTrend.points[ptIdx]
                            if (!pt.score.isFinite()) {
                                flushRun(lineColor)
                                continue
                            }
                            val x = accuracySparklineXForDay(pt.utcDay, firstDay, spanDays, padX, w, isRtl)
                            val normY = ((pt.score - domainMin) / scoreSpan).toFloat().coerceIn(0f, 1f)
                            val y = padY + (1f - normY) * h
                            val offset = Offset(x, y)
                            runPoints.add(offset)
                            lastOffset = offset
                        }
                        flushRun(lineColor)
                        if (activeDay == null && lastOffset != null) {
                            drawCircle(color = lineColor, radius = endDotRadius, center = lastOffset)
                        }
                    }

                    // Active scrub vertical hairline rule + haloed dots on every ranked model curve
                    if (activeDay != null) {
                        val ruleX = accuracySparklineXForDay(activeDay, firstDay, spanDays, padX, w, isRtl)
                        drawLine(
                            color = ruleColor,
                            start = Offset(ruleX, padY),
                            end = Offset(ruleX, size.height - padY),
                            strokeWidth = 1.dp.toPx(),
                        )

                        val scrubDotR = 3.6.dp.toPx()
                        for (idx in trend.series.indices) {
                            val modelTrend = trend.series[idx]
                            val pt = modelTrend.points.firstOrNull { it.utcDay == activeDay } ?: continue
                            if (!pt.score.isFinite()) continue
                            val normY = ((pt.score - domainMin) / scoreSpan).toFloat().coerceIn(0f, 1f)
                            val y = padY + (1f - normY) * h
                            val center = Offset(ruleX, y)
                            drawCircle(color = modelColors[idx], radius = scrubDotR, center = center)
                            drawCircle(color = haloColor, radius = scrubDotR, center = center, style = haloStroke)
                        }
                    }
                }

                // Clamped floating tabular tooltip card
                if (activeDay != null && activeDayLabel != null && scrubRows.isNotEmpty() && plotWidthPx > 1f) {
                    val preferredTipDp = 136.dp * density.fontScale.coerceIn(1f, 1.25f)
                    val tipWidthDp = preferredTipDp.coerceAtMost((maxWidth - 4.dp).coerceAtLeast(96.dp))
                    val tipWidthPx = with(density) { tipWidthDp.toPx() }
                    val gapPx = with(density) { 10.dp.toPx() }
                    val insetPx = with(density) { 2.dp.toPx() }
                    val ruleXPx = accuracySparklineXForDay(activeDay, firstDay, spanDays, padXPx, usablePlotW, isRtl)
                    val tipXPx = computeAccuracyTooltipX(
                        anchorXPx = ruleXPx,
                        plotWidthPx = plotWidthPx,
                        tooltipWidthPx = tipWidthPx,
                        gapPx = gapPx,
                        edgeInsetPx = insetPx,
                    )
                    val tipYPx = with(density) { 2.dp.roundToPx() }

                    AccuracyTrendTooltipCard(
                        dateLabel = activeDayLabel,
                        rows = scrubRows,
                        modifier = Modifier
                            .align(AbsoluteAlignment.TopLeft)
                            .absoluteOffset { IntOffset(tipXPx.roundToInt(), tipYPx) }
                            .width(tipWidthDp),
                    )
                }
            }
        }

        // Compact per-model latest score + trend delta legend
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            trend.series.forEach { series ->
                key(series.model) {
                    val dotColor = colors.modelColor(series.model)
                    val delta = series.deltaPoints?.takeIf { it.isFinite() }
                    val deltaText = when {
                        delta == null || abs(delta) < 0.5 -> null
                        delta > 0 -> "+${delta.roundToInt()}"
                        else -> "−${abs(delta).roundToInt()}"
                    }
                    val deltaColor = when {
                        delta == null || abs(delta) < 0.5 -> colors.softInk
                        delta > 0 -> colors.positive
                        else -> colors.caution
                    }
                    val latestLabel = headlineScores[series.model]
                        ?: series.latestScore.takeIf { it.isFinite() }?.roundToInt()?.toString()
                        ?: "—"
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(glyphMetrics.trendLegendGapDp.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(glyphMetrics.trendLegendDotDp.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = series.model.shortName,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.softInk,
                        )
                        Text(
                            text = latestLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = colors.ink,
                        )
                        if (deltaText != null) {
                            Text(
                                text = deltaText,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = deltaColor,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccuracyTrendTooltipCard(
    dateLabel: String,
    rows: List<AccuracyScrubRow>,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val cappedFactor = fontScale.coerceAtMost(1.30f) / fontScale
    val rowFontSp = (10f * cappedFactor).sp
    val rowLineHeightSp = (12.5f * cappedFactor).sp
    val unitFontSp = (9.5f * cappedFactor).sp
    val unitLineHeightSp = (11.5f * cappedFactor).sp
    val shape = RoundedCornerShape(9.dp)
    val bgColor = if (colors.isDark) colors.sheetSurface.copy(alpha = 0.96f) else colors.paper.copy(alpha = 0.97f)
    val borderColor = if (colors.isDark) colors.strongLine.copy(alpha = 0.72f) else colors.hairline
    val rowSpacing = if (rows.size > 5) 1.5.dp else 2.5.dp

    Column(
        modifier = modifier
            .clearAndSetSemantics {}
            .shadow(
                elevation = if (colors.isDark) 6.dp else 4.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.55f else 0.16f),
                spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.55f else 0.16f),
            )
            .clip(shape)
            .background(bgColor)
            .border(0.75.dp, borderColor, shape)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(rowSpacing),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 1.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = dateLabel,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = rowFontSp,
                    lineHeight = rowLineHeightSp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "pts",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = unitFontSp,
                    lineHeight = unitLineHeightSp,
                    fontWeight = FontWeight.Medium,
                ),
                color = colors.softInk,
                maxLines = 1,
            )
        }

        val tooltipGlyphMetrics = remember(fontScale) { resolveAccuracyGlyphMetrics(fontScale) }
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(tooltipGlyphMetrics.tooltipDotDp.dp)
                        .clip(CircleShape)
                        .background(colors.modelColor(row.model)),
                )
                Text(
                    text = row.model.shortName,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = rowFontSp,
                        lineHeight = rowLineHeightSp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = colors.softInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = row.score.roundToInt().toString(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = rowFontSp,
                        lineHeight = rowLineHeightSp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.ink,
                    maxLines = 1,
                )
            }
        }
    }
}

internal fun accuracySparklineXForDay(
    utcDay: Int,
    firstDay: Int,
    spanDays: Int,
    padX: Float,
    plotWidth: Float,
    isRtl: Boolean = false,
): Float {
    val safeSpan = spanDays.coerceAtLeast(1).toFloat()
    val frac = ((utcDay - firstDay).toFloat() / safeSpan).coerceIn(0f, 1f)
    val safeW = plotWidth.coerceAtLeast(0f)
    return if (isRtl) padX + (1f - frac) * safeW else padX + frac * safeW
}

private fun formatTempValue(tempC: Double, unit: TempUnit): String =
    Formatters.formatTemperature(tempC, unit, decimals = 1, includeUnitSymbol = false)

private fun formatUtcDay(utcDay: Int): String {
    val millis = utcDay.toLong() * ForecastAligner.DAY_MILLIS
    return formatAccuracyDate("MMM d", "UTC", millis)
}
