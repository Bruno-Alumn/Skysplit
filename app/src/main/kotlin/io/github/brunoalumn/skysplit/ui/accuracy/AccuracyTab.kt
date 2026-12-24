package io.github.brunoalumn.skysplit.ui.accuracy

import android.text.format.DateFormat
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ModelAccuracyScore
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_CHECKS_FOR_RANKING = 6
private const val MIN_CHECKS_FOR_LEADER = 12
private const val MIN_LEAD_POINTS_FOR_HIGHLIGHT = 5.0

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

    val rankedScores = remember(summary, selectedMetric) {
        summary?.scores
            .orEmpty()
            .sortedWith(
                compareByDescending<ModelAccuracyScore> { it.scoreFor(selectedMetric) != null }
                    .thenByDescending { it.scoreFor(selectedMetric) ?: Double.NEGATIVE_INFINITY }
                    .thenByDescending { it.sampleCount },
            )
    }

    val maxChecks = remember(rankedScores) {
        rankedScores.maxOfOrNull { it.sampleCount } ?: 0
    }
    val isWarming = summary == null || rankedScores.isEmpty() || maxChecks < MIN_CHECKS_FOR_RANKING

    val leaderHighlight = remember(rankedScores, selectedMetric, isWarming) {
        if (isWarming || rankedScores.size < 2) {
            null
        } else {
            val first = rankedScores[0]
            val second = rankedScores[1]
            val firstScore = first.scoreFor(selectedMetric)
            val secondScore = second.scoreFor(selectedMetric)
            if (
                firstScore != null &&
                secondScore != null &&
                first.sampleCount >= MIN_CHECKS_FOR_LEADER &&
                (firstScore - secondScore) >= MIN_LEAD_POINTS_FOR_HIGHLIGHT
            ) {
                first to (firstScore - secondScore)
            } else {
                null
            }
        }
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
                    )
                    val cityLabel = summary?.cityName?.takeIf { it.isNotBlank() }
                        ?: state.activeCity?.name
                        ?: "Select a city"
                    val windowDays = summary?.windowDays ?: 30
                    Text(
                        text = "$cityLabel · Last $windowDays days",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.softInk,
                    )
                }

                // In warming state, AccuracyWarmingCard already renders the single primary "Verify now" CTA.
                if (!isWarming) {
                    Box(
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(CircleShape)
                            .border(1.dp, colors.strongLine, CircleShape)
                            .clickable(role = Role.Button, onClick = actions::verifyAccuracyNow)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Verify now",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                        )
                    }
                }
            }

            // Word-tab switcher: Overall / Temp / Rain / Wind (all >= 48dp touch targets)
            Column {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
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

            // Ranked rows (full ranking when ready, or preliminary preview if 1..5 checks exist)
            if (rankedScores.isNotEmpty()) {
                if (isWarming) {
                    Text(
                        text = "Preliminary readings",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.softInk,
                    )
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    rankedScores.forEachIndexed { index, score ->
                        if (index > 0) {
                            HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                        }
                        AccuracyModelRow(
                            rank = if (isWarming) null else (score.rank ?: (index + 1)),
                            score = score,
                            selectedMetric = selectedMetric,
                            settings = settings,
                        )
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
    onVerifyNow: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.wash)
            .border(1.dp, colors.hairline, RoundedCornerShape(16.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Learning accuracy · $checksCompleted/$MIN_CHECKS_FOR_RANKING checks",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
            color = colors.ink,
        )

        // Minimalist progress bar
        val progress = (checksCompleted.toFloat() / MIN_CHECKS_FOR_RANKING.toFloat()).coerceIn(0f, 1f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape)
                .background(colors.strongWash),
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
            Text(
                text = details.joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = colors.ink,
            )
        }

        Box(
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .background(colors.ink)
                .clickable(role = Role.Button, onClick = onVerifyNow)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Verify now",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = colors.paper,
            )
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.positive.copy(alpha = if (colors.isDark) 0.12f else 0.07f))
            .border(1.dp, colors.positive.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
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
        val leadPts = leadMargin.roundToInt()
        val subline = buildList {
            add("+$leadPts pts ahead")
            add("${leader.sampleCount} checks")
            if (biasNote != null) add(biasNote)
        }.joinToString(" · ")
        Text(
            text = subline,
            style = MaterialTheme.typography.bodySmall,
            color = colors.softInk,
        )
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
    val metricScore = score.scoreFor(selectedMetric)
    val normalizedBar = ((metricScore ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
    val biasNote = resolveBiasNote(score, selectedMetric, settings)

    Column(
        modifier = Modifier
            .fillMaxWidth()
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
        val metricPills = buildList {
            if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.TEMPERATURE) {
                score.temperatureMaeC?.let { maeC ->
                    add("Temp MAE ±${formatTempDelta(maeC, settings.tempUnit)}")
                }
            }
            if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.RAIN) {
                score.rainHitRatePct?.let { hitPct ->
                    add("Rain ${hitPct.roundToInt()}% hits")
                }
            }
            if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.WIND) {
                score.windMaeMs?.let { maeMs ->
                    add("Wind ±${formatWindDelta(maeMs, settings.windUnit)}")
                }
            }
            add("${score.sampleCount} ${if (score.sampleCount == 1) "check" else "checks"}")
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
        val validLeads = score.leadScores.filter { it.score != null && it.sampleCount > 0 }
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
        if (biasC != null && abs(biasC) >= 0.4) {
            val formatted = formatTempDelta(abs(biasC), settings.tempUnit)
            return if (biasC > 0) "Runs warm by $formatted" else "Runs cool by $formatted"
        }
    }

    if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.RAIN) {
        val hitPct = score.rainHitRatePct
        if (hitPct != null && hitPct < 60.0) {
            return "Often misses rain"
        }
    }

    if (selectedMetric == AccuracyMetric.OVERALL || selectedMetric == AccuracyMetric.WIND) {
        val windBias = score.windBiasMs
        if (windBias != null && abs(windBias) >= 0.8) {
            val formatted = formatWindDelta(abs(windBias), settings.windUnit)
            return if (windBias > 0) "Overestimates wind by $formatted" else "Underestimates wind by $formatted"
        }
    }

    return null
}

private fun formatTempDelta(deltaC: Double, unit: TempUnit): String {
    val value = when (unit) {
        TempUnit.CELSIUS -> deltaC
        TempUnit.FAHRENHEIT -> deltaC * 1.8
    }
    return String.format(Locale.getDefault(), "%.1f°", value)
}

private fun formatWindDelta(deltaMs: Double, unit: WindUnit): String {
    val value = when (unit) {
        WindUnit.KMH -> deltaMs * 3.6
        WindUnit.MPH -> deltaMs * 2.23693629
        WindUnit.KNOTS -> deltaMs * 1.94384449
        WindUnit.MS -> deltaMs
    }
    return String.format(Locale.getDefault(), "%.1f %s", value, unit.symbol)
}

private fun formatShortTime(epochMillis: Long, timeZoneId: String, use24Hour: Boolean): String {
    val pattern = if (use24Hour) "HH:mm" else "h:mm a"
    val formatter = SimpleDateFormat(pattern, Locale.getDefault()).apply {
        timeZone = TimeZone.getTimeZone(timeZoneId.ifBlank { "UTC" })
    }
    return formatter.format(Date(epochMillis))
}

private fun formatShortDate(epochMillis: Long, timeZoneId: String): String {
    val formatter = SimpleDateFormat("MMM d", Locale.getDefault()).apply {
        timeZone = TimeZone.getTimeZone(timeZoneId.ifBlank { "UTC" })
    }
    return formatter.format(Date(epochMillis))
}
