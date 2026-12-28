package io.github.brunoalumn.skysplit.ui.accuracy

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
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
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.ui.models.ShareGlyph
import io.github.brunoalumn.skysplit.ui.sheets.MinimalSwitch
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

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
            .thenByDescending { it.scoreFor(selectedMetric)?.takeIf { v -> v.isFinite() } ?: Double.NEGATIVE_INFINITY }
            .thenByDescending { it.sampleCountFor(selectedMetric) }
            .thenBy { it.model.ordinal },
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
    return if (lead >= MIN_LEAD_POINTS_FOR_HIGHLIGHT) first.score to lead else null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccuracyTab(
    state: SkysplitUiState,
    actions: SkysplitActions,
    modifier: Modifier = Modifier,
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
    val isWarming = summary == null || rankedEntries.isEmpty() || maxChecks < MIN_CHECKS_FOR_RANKING

    val leaderHighlight = remember(rankedEntries, selectedMetric, isWarming) {
        if (isWarming) null else findAccuracyLeaderHighlight(rankedEntries, selectedMetric)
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
                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Editorial header
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Accuracy",
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.ink,
                        modifier = Modifier.semantics { heading() },
                    )
                    val cityLabel = summary?.cityName?.takeIf { it.isNotBlank() }
                        ?: state.activeCity?.name
                        ?: "Select a city"
                    val windowDays = summary?.windowDays ?: 30
                    Text(
                        text = "$cityLabel · Last ${Formatters.formatCount(windowDays, "day", "days")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.softInk,
                    )
                    if (state.syncState.isAccuracyMeshActive) {
                        val peerCount = state.syncState.peers.size
                        val meshText = if (peerCount > 0) {
                            "Tailscale accuracy mesh · pooled with ${Formatters.formatCount(peerCount, "peer", "peers")}"
                        } else {
                            "Tailscale accuracy mesh active"
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.semantics(mergeDescendants = true) {},
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(colors.positive),
                            )
                            Text(
                                text = meshText,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.softInk,
                            )
                        }
                    }
                }

                val canExport = summary != null && summary.scores.any { it.sampleCount > 0 }
                if (!isWarming || canExport) {
                    var exportMenuExpanded by remember { mutableStateOf(false) }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (canExport) {
                            Box {
                                Box(
                                    modifier = Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .clickable(role = Role.Button) { exportMenuExpanded = true }
                                        .semantics { contentDescription = "Export accuracy verification as CSV or JSON" },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .border(0.75.dp, colors.strongLine, CircleShape)
                                            .padding(horizontal = 11.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ShareGlyph(color = colors.ink, size = 13.dp)
                                        Text(
                                            text = "Export",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                            color = colors.ink,
                                        )
                                    }
                                }
                                DropdownMenu(
                                    expanded = exportMenuExpanded,
                                    onDismissRequest = { exportMenuExpanded = false },
                                    containerColor = colors.paper,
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
                                            actions.exportAccuracy(AccuracyExportFormat.CSV)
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
                                            actions.exportAccuracy(AccuracyExportFormat.JSON)
                                        },
                                    )
                                }
                            }
                        }

                        // In warming state, AccuracyWarmingSection already renders the single "Verify now" action.
                        if (!isWarming) {
                            Box(
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .clickable(role = Role.Button, onClick = actions::verifyAccuracyNow),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .border(0.75.dp, colors.strongLine, CircleShape)
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "Verify now",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                        color = colors.ink,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Word-tab switcher: Overall / Temp / Rain / Wind (all >= 48dp touch targets)
            Column {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AccuracyMetric.entries.forEach { metric ->
                        val isSelected = metric == selectedMetric
                        Column(
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .semantics { selected = isSelected }
                                .clickable(role = Role.Tab) { actions.selectAccuracyMetric(metric) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = metric.label,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (isSelected) colors.ink else colors.softInk,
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
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            }

            // Summary headline if provided
            val headline = summary?.headline?.trim().orEmpty()
            if (headline.isNotBlank() && !isWarming) {
                Text(
                    text = headline,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.softInk,
                )
            }

            // Warming / empty state when < 6 checks
            if (isWarming) {
                AccuracyWarmingCard(
                    checksCompleted = maxChecks.coerceAtMost(MIN_CHECKS_FOR_RANKING),
                    pendingCount = summary?.pendingCount ?: 0,
                    nextVerificationMillis = summary?.nextVerificationMillis,
                    rankingReadyMillis = summary?.rankingReadyMillis,
                    timeZoneId = cityTimeZone,
                    use24Hour = use24Hour,
                    hasActiveCity = state.activeCity != null,
                    onVerifyNow = actions::verifyAccuracyNow,
                )
            }

            // Leader highlight (>= 5 pts ahead with >= 12 checks)
            if (leaderHighlight != null) {
                val (leader, leadMargin) = leaderHighlight
                AccuracyLeaderHighlight(
                    leader = leader,
                    leadMargin = leadMargin,
                    selectedMetric = selectedMetric,
                    settings = settings,
                )
            }

            // Accuracy-weighted consensus hairline row (hidden at 0/6 warming unless already enabled)
            val overallRankedCount = remember(summary) {
                summary?.scores?.count { it.rank != null } ?: 0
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

            // Per-city accuracy history trend sparkline (shown once 2+ verified days exist)
            val trend = summary?.trend
            if (trend != null && trend.days.size >= 2 && trend.series.isNotEmpty()) {
                AccuracyTrendSparklineCard(
                    trend = trend,
                    selectedMetric = selectedMetric,
                )
            }

            // Ranked rows (full ranking when ready, or preliminary preview if 1..5 checks exist)
            if (rankedEntries.isNotEmpty()) {
                if (isWarming) {
                    Text(
                        text = "Preliminary readings",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.softInk,
                        modifier = Modifier.semantics { heading() },
                    )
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

            // Subtle methodology footer
            if (!isWarming) {
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                val nextDueText = summary.nextVerificationMillis?.let {
                    " · Next check ${formatShortTime(it, cityTimeZone, use24Hour)}"
                }.orEmpty()
                Text(
                    text = "Verified automatically at 6h, 12h, and 24h lead times$nextDueText",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                )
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
    onVerifyNow: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Learning accuracy · $checksCompleted/$MIN_CHECKS_FOR_RANKING checks",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
            color = colors.ink,
            modifier = Modifier.semantics {
                heading()
                contentDescription = "Learning accuracy, $checksCompleted of $MIN_CHECKS_FOR_RANKING checks completed"
            },
        )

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
            text = "Skysplit snapshots each model's forecast and verifies it automatically against observed weather at 6 h, 12 h, and 24 h lead times.",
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
                        text = detail,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.ink,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(enabled = hasActiveCity, role = Role.Button, onClick = onVerifyNow),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (hasActiveCity) colors.wash else Color.Transparent)
                    .border(
                        width = 1.dp,
                        color = if (hasActiveCity) colors.strongLine else colors.hairline,
                        shape = CircleShape,
                    )
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (hasActiveCity) "Verify now" else "Select a city first",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (hasActiveCity) colors.ink else colors.softInk,
                )
            }
        }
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
    val metricPhrase = when (selectedMetric) {
        AccuracyMetric.OVERALL -> "overall"
        AccuracyMetric.TEMPERATURE -> "on temperature"
        AccuracyMetric.RAIN -> "on rain"
        AccuracyMetric.WIND -> "on wind"
    }
    val biasNote = resolveBiasNote(leader, selectedMetric, settings)

    val leadPts = leadMargin.takeIf { it.isFinite() }?.roundToInt() ?: 0
    val subline = buildList {
        add("+${Formatters.formatCount(leadPts, "pt", "pts")} ahead")
        add(Formatters.formatCount(leader.sampleCount, "check", "checks"))
        if (biasNote != null) add(biasNote)
    }.joinToString(" · ")
    val spokenLeader = buildString {
        append("${leader.model.displayName} leads $metricPhrase, ")
        append("${Formatters.formatCount(leadPts, "point", "points")} ahead across ")
        append(Formatters.formatCount(leader.sampleCount, "check", "checks"))
        if (biasNote != null) append(". $biasNote")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.positive.copy(alpha = if (colors.isDark) 0.12f else 0.07f))
            .border(0.75.dp, colors.positive.copy(alpha = 0.30f), RoundedCornerShape(14.dp))
            .semantics(mergeDescendants = true) {
                heading()
                contentDescription = spokenLeader
            }
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(colors.modelColor(leader.model)),
            )
            Text(
                text = "${leader.model.displayName} leads $metricPhrase",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
            )
        }
        Text(
            text = subline,
            style = MaterialTheme.typography.bodySmall,
            color = colors.softInk,
        )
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
        append(". ${Formatters.formatCount(score.sampleCount, "check", "checks")}")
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
) {
    val colors = LocalSkysplitColors.current
    val modelColor = colors.modelColor(score.model)
    val metricScore = score.scoreFor(selectedMetric)?.takeIf { it.isFinite() }
    val normalizedBar = ((metricScore ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
    val biasNote = remember(score, selectedMetric, settings) {
        resolveBiasNote(score, selectedMetric, settings)
    }
    val spokenRow = remember(rank, score, selectedMetric, settings) {
        buildAccuracyRowA11ySummary(rank, score, selectedMetric, settings)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = spokenRow
            }
            .padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Top line: rank + model dot + name + numeric score
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = rank?.toString() ?: "—",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.softInk,
                    modifier = Modifier.widthIn(min = 18.dp),
                )
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(modelColor),
                )
                Text(
                    text = score.model.displayName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.ink,
                )
            }

            Text(
                text = metricScore?.roundToInt()?.toString() ?: "—",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (metricScore != null) colors.ink else colors.softInk,
            )
        }

        // Minimalist score bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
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

        // Key quantitative metrics & check count (wraps cleanly up to 2x font scale)
        val metricPills = remember(score, selectedMetric, settings) {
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
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            metricPills.forEach { stat ->
                Text(
                    text = stat,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                )
            }
        }

        // Human-readable bias note
        if (biasNote != null) {
            Text(
                text = biasNote,
                style = MaterialTheme.typography.bodySmall,
                color = colors.ink,
            )
        }

        // Optional lead-time breakdown (6h / 12h / 24h)
        val validLeads = remember(score.leadScores) {
            score.leadScores.filter { it.score?.isFinite() == true && it.sampleCount > 0 }
        }
        if (validLeads.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                validLeads.forEach { lead ->
                    Text(
                        text = "${lead.leadHours}h ${lead.score?.roundToInt()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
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
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.softInk,
            )
        }
        MinimalSwitch(
            checked = enabled,
            onCheckedChange = null,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccuracyTrendSparklineCard(
    trend: AccuracyTrend,
    selectedMetric: AccuracyMetric,
) {
    val colors = LocalSkysplitColors.current
    val firstDay = remember(trend.days) { trend.days.minOrNull() ?: 0 }
    val lastDay = remember(trend.days) { trend.days.maxOrNull() ?: firstDay }
    val spanDays = (lastDay - firstDay).coerceAtLeast(1)

    val allScores = remember(trend) {
        trend.series.flatMap { s -> s.points.mapNotNull { pt -> pt.score.takeIf { it.isFinite() } } }
    }
    val domainMin = remember(allScores) {
        val raw = (allScores.minOrNull() ?: 50.0) - 5.0
        (floor(raw / 5.0) * 5.0).coerceIn(0.0, 90.0)
    }
    val domainMax = remember(allScores, domainMin) {
        val raw = (allScores.maxOrNull() ?: 100.0) + 3.0
        (ceil(raw / 5.0) * 5.0).coerceIn(domainMin + 10.0, 100.0)
    }

    val startLabel = remember(firstDay) { formatUtcDay(firstDay) }
    val endLabel = remember(lastDay) { formatUtcDay(lastDay) }
    val summaryDescription = remember(trend, startLabel, endLabel, selectedMetric) {
        val leader = trend.series.firstOrNull()
        buildString {
            append("${selectedMetric.label} accuracy trend from $startLabel to $endLabel across ${Formatters.formatCount(trend.days.size, "verified day", "verified days")}.")
            if (leader != null && leader.latestScore.isFinite()) {
                append(" ${leader.model.displayName} is latest at ${leader.latestScore.roundToInt()} points.")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.paper)
            .border(0.75.dp, colors.hairline, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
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
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "$startLabel – $endLabel",
                style = MaterialTheme.typography.labelSmall,
                color = colors.softInk,
            )
        }

        // Custom geometric multi-model Canvas sparkline
        val sparklineHeight = 92.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(sparklineHeight)
                .semantics { contentDescription = summaryDescription },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                Text(
                    text = domainMax.roundToInt().toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                )
                Text(
                    text = ((domainMin + domainMax) / 2.0).roundToInt().toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                )
                Text(
                    text = domainMin.roundToInt().toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                )
            }

            val gridColor = colors.hairline
            val density = LocalDensity.current
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            val modelColors = remember(trend.series, colors) { trend.series.map { colors.modelColor(it.model) } }
            val sparkPath = remember { Path() }
            val pathStroke = remember(density) {
                with(density) { Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round) }
            }
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val padY = 6.dp.toPx().coerceAtMost(size.height * 0.25f)
                val padX = 4.dp.toPx().coerceAtMost(size.width * 0.25f)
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
                        strokeWidth = 1.dp.toPx(),
                    )
                }

                val dotRadius = 2.6.dp.toPx()
                for (idx in trend.series.indices) {
                    val modelTrend = trend.series[idx]
                    val lineColor = modelColors[idx]
                    sparkPath.rewind()
                    var lastOffset: Offset? = null
                    var segRunLen = 0
                    var segStartOffset: Offset? = null
                    var hasPathSegment = false
                    for (ptIdx in modelTrend.points.indices) {
                        val pt = modelTrend.points[ptIdx]
                        if (!pt.score.isFinite()) {
                            if (segRunLen == 1 && segStartOffset != null) {
                                drawCircle(color = lineColor, radius = dotRadius, center = segStartOffset)
                            }
                            segRunLen = 0
                            segStartOffset = null
                            continue
                        }
                        val x = accuracySparklineXForDay(pt.utcDay, firstDay, spanDays, padX, w, isRtl)
                        val normY = ((pt.score - domainMin) / scoreSpan).toFloat().coerceIn(0f, 1f)
                        val y = padY + (1f - normY) * h
                        val offset = Offset(x, y)
                        if (segRunLen == 0) {
                            sparkPath.moveTo(x, y)
                            segStartOffset = offset
                            segRunLen = 1
                        } else {
                            sparkPath.lineTo(x, y)
                            segRunLen++
                            hasPathSegment = true
                        }
                        lastOffset = offset
                    }
                    if (segRunLen == 1 && segStartOffset != null) {
                        drawCircle(color = lineColor, radius = dotRadius, center = segStartOffset)
                    }
                    if (hasPathSegment) {
                        drawPath(
                            path = sparkPath,
                            color = lineColor,
                            style = pathStroke,
                        )
                        lastOffset?.let { end ->
                            drawCircle(color = lineColor, radius = dotRadius, center = end)
                        }
                    }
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
                    val latestLabel = series.latestScore.takeIf { it.isFinite() }?.roundToInt()?.toString() ?: "—"
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = "${series.model.shortName} $latestLabel",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                        )
                        if (deltaText != null) {
                            Text(
                                text = deltaText,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = deltaColor,
                            )
                        }
                    }
                }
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
