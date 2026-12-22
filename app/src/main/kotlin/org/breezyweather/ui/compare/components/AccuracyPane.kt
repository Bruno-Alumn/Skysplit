/*
 * This file is part of Skysplit, a fork of Breezy Weather.
 *
 * Skysplit is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Skysplit is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Skysplit. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.ui.compare.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.breezyweather.R
import org.breezyweather.domain.compare.AccuracyEngine
import org.breezyweather.domain.compare.AccuracyLeader
import org.breezyweather.domain.compare.AccuracyMetric
import org.breezyweather.domain.compare.AccuracyReport
import org.breezyweather.domain.compare.AccuracyTendency
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.ModelAccuracy
import org.breezyweather.domain.compare.ModelRanking
import org.breezyweather.domain.location.model.getPlace
import org.breezyweather.ui.compare.CompareCard
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.MaxContentWidth
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.isDarkTheme
import org.breezyweather.ui.compare.rememberCompareFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Not in string resources yet
 */
private object AccuracyText {
    const val OVERALL = "Overall"

    // Name of the city
    const val TOP_MODEL = "Top model for %s"

    // Name of the city, then what models are ranked by
    const val TOP_MODEL_FOR_METRIC = "Top model for %1\$s · %2\$s"

    // Score, number of points, name of the second model
    const val LEADER_OVERALL = "Score %1\$s, %2\$d points ahead of %3\$s"

    // Error such as ±0.8°, name of the second model
    const val LEADER_ERROR = "%1\$s average error, ahead of %2\$s"

    // Percentage, name of the second model
    const val LEADER_RAIN = "Right about rain %1\$s of the time, ahead of %2\$s"

    // Names of the two best models
    const val TOO_CLOSE = "Too close to call between %1\$s and %2\$s"

    // Name of the best model, progress such as 9/12
    const val TO_CONFIRM = "%1\$s is ahead · %2\$s checks to confirm"

    // What models are ranked by
    const val BEST_FOR = "Best for %s"

    // What models are ranked by, progress such as 2/6
    const val COLLECTING = "Collecting %1\$s checks · %2\$s"

    // Day and time
    const val RANKING_TIME = "First ranking expected around %s"

    // Number of hours between a forecast and the hour it is about
    const val LEAD = "%d h ahead"

    // Number of hours, score
    const val LEAD_SCORE = "%1\$d h ahead: %2\$s"

    // Difference of temperature with its sign, such as +1.2°
    const val WARM_BIAS = "%s warm bias"
    const val COOL_BIAS = "%s cool bias"

    // Speed
    const val WIND_OVERESTIMATED = "Wind overestimated by %s"
    const val WIND_UNDERESTIMATED = "Wind underestimated by %s"
    const val RAIN_FALSE_ALARMS = "Rain often forecast for nothing"
    const val RAIN_MISSED = "Rain often missed"

    // Number of checks
    const val EXPLANATION = "Temp, Rain and Wind rank models by that criterion alone. Bars compare each model to the " +
        "best one. “6 h ahead” and “24 h ahead” tell how much a model loses when it looks further ahead. A bias is " +
        "only shown when a model was wrong in the same way over at least %d checks: with a warm bias, expect a bit " +
        "less heat than what the model says."
}

private val AccuracyMetric.label: String
    @Composable
    @ReadOnlyComposable
    get() = when (this) {
        AccuracyMetric.OVERALL -> AccuracyText.OVERALL
        AccuracyMetric.TEMPERATURE -> stringResource(R.string.compare_metric_temperature)
        AccuracyMetric.RAIN -> stringResource(R.string.compare_metric_rain)
        AccuracyMetric.WIND -> stringResource(R.string.compare_metric_wind)
    }

/**
 * Score, average error or hit rate, as returned by [ModelAccuracy.valueOf]
 */
private fun CompareFormatter.accuracyValue(metric: AccuracyMetric, value: Double): String = when (metric) {
    AccuracyMetric.OVERALL -> value.roundToInt().toString()
    AccuracyMetric.TEMPERATURE -> "±" + meanError(CompareMetric.TEMPERATURE, value)
    AccuracyMetric.RAIN -> percent(value)
    AccuracyMetric.WIND -> "±" + meanError(CompareMetric.WIND, value)
}

/**
 * Such as “+1.2° warm bias”
 */
private fun CompareFormatter.tendency(tendency: AccuracyTendency): String = when (tendency.metric) {
    AccuracyMetric.TEMPERATURE -> {
        val bias = meanError(CompareMetric.TEMPERATURE, abs(tendency.value))
        if (tendency.isOver) AccuracyText.WARM_BIAS.format("+$bias") else AccuracyText.COOL_BIAS.format("−$bias")
    }
    AccuracyMetric.WIND -> {
        val bias = meanError(CompareMetric.WIND, abs(tendency.value))
        (if (tendency.isOver) AccuracyText.WIND_OVERESTIMATED else AccuracyText.WIND_UNDERESTIMATED).format(bias)
    }
    else -> if (tendency.isOver) AccuracyText.RAIN_FALSE_ALARMS else AccuracyText.RAIN_MISSED
}

/**
 * The shortest and the longest one, in hours: what is in between says nothing more
 */
private val comparedLeads = listOf(AccuracyEngine.LEAD_HOURS.first(), AccuracyEngine.LEAD_HOURS.last())

private val rankColor: Color
    @Composable
    @ReadOnlyComposable
    get() = if (isDarkTheme) Color(0xFFF2B33D) else Color(0xFF9A6200)

/**
 * Which models were right during the last weeks
 *
 * @param report null as long as it’s loading
 */
@Composable
internal fun AccuracyPane(
    data: CompareData,
    report: AccuracyReport?,
    contentPadding: PaddingValues,
) {
    val formatter = rememberCompareFormatter(data.location)
    val place = data.location.getPlace(LocalContext.current)
    var metric by rememberSaveable { mutableStateOf(AccuracyMetric.OVERALL) }
    LazyColumn(
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize()
    ) {
        if (report != null) {
            item(key = "scores") {
                CompareCard {
                    if (report.isLearning) {
                        LearningContent(data, report, place, formatter)
                    } else {
                        RankingContent(data, report, metric, onSelectMetric = { metric = it }, place, formatter)
                    }
                }
            }
        }
        item(key = "explanation") {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .widthIn(max = MaxContentWidth)
                    .padding(horizontal = 28.dp, vertical = 4.dp)
            ) {
                listOf(
                    stringResource(R.string.accuracy_explanation),
                    AccuracyText.EXPLANATION.format(AccuracyEngine.MIN_BIAS_SAMPLES)
                ).forEach {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * There is not enough to say which model is the best yet
 */
@Composable
private fun ColumnScope.LearningContent(
    data: CompareData,
    report: AccuracyReport,
    place: String,
    formatter: CompareFormatter,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.padding(20.dp)
    ) {
        Text(
            text = stringResource(
                R.string.accuracy_learning,
                place,
                "${report.checkCount}/${AccuracyEngine.MIN_SAMPLES}"
            ),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() }
        )
        CheckProgress(done = report.checkCount)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = getPendingText(report, formatter) ?: stringResource(R.string.accuracy_no_pending),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            report.rankingTime?.takeIf { it > System.currentTimeMillis() }?.let { time ->
                Text(
                    text = AccuracyText.RANKING_TIME.format(
                        stringResource(
                            R.string.compare_day_and_time,
                            formatter.day(time, data.dayOffsetAt(time)),
                            formatter.time(time)
                        )
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * One step for each forecast that has to be verified before models can be ranked
 */
@Composable
private fun CheckProgress(done: Int, modifier: Modifier = Modifier) {
    val total = AccuracyEngine.MIN_SAMPLES
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = done.coerceAtMost(total).toFloat(),
                    range = 0f..total.toFloat(),
                    steps = total - 1
                )
            }
    ) {
        repeat(total) { index ->
            val color by animateColorAsState(
                if (index < done) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                }
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .background(color, CircleShape)
            )
        }
    }
}

/**
 * Such as “24 forecasts to verify, from 16:00”
 */
@Composable
private fun getPendingText(report: AccuracyReport, formatter: CompareFormatter): String? {
    if (report.pendingCount == 0) return null
    val count = pluralStringResource(R.plurals.accuracy_pending, report.pendingCount, report.pendingCount)
    val nextCheckTime = report.nextCheckTime?.takeIf { it > System.currentTimeMillis() } ?: return count
    return stringResource(R.string.accuracy_pending_from, count, formatter.time(nextCheckTime))
}

@Composable
private fun ColumnScope.RankingContent(
    data: CompareData,
    report: AccuracyReport,
    metric: AccuracyMetric,
    onSelectMetric: (AccuracyMetric) -> Unit,
    place: String,
    formatter: CompareFormatter,
) {
    // Ranks are those of the report: models that can’t be displayed here are not in it
    val ranking = report.rankingOf(metric).mapNotNull { ranking ->
        data.models.firstOrNull { it.id == ranking.modelId }?.let { it to ranking }
    }
    val bestModelId = report.bestModelIdOf(metric)
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 14.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 4.dp)) {
            Text(
                text = stringResource(R.string.accuracy_title, place),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = listOfNotNull(
                    stringResource(R.string.accuracy_period, AccuracyEngine.WINDOW_IN_DAYS),
                    getPendingText(report, formatter)
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        MetricFilter(selected = metric, onSelect = onSelectMetric)
        if (report.isLearning(metric)) {
            MetricLearning(report, metric)
        } else {
            Standing(ranking, leader = report.leaderOf(metric), metric, place, formatter)
        }
        if (metric == AccuracyMetric.OVERALL) CriterionWinners(data, report, formatter, onSelectMetric)
    }
    ranking.forEach { (model, modelRanking) ->
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ModelScore(model, modelRanking, metric, isBest = model.id == bestModelId, formatter)
    }
}

/**
 * Overall | Temp | Rain | Wind
 */
@Composable
private fun MetricFilter(
    selected: AccuracyMetric,
    onSelect: (AccuracyMetric) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(4.dp)
            .selectableGroup()
    ) {
        AccuracyMetric.entries.forEach { metric ->
            val isSelected = metric == selected
            val background by animateColorAsState(
                if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
            )
            Text(
                text = metric.label,
                style = MaterialTheme.typography.labelLarge,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(background)
                    .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(metric) })
                    .padding(vertical = 8.dp, horizontal = 4.dp)
            )
        }
    }
}

/**
 * Models are ranked, but none of them was verified enough for this criterion: rain is only known a few hours later
 */
@Composable
private fun MetricLearning(report: AccuracyReport, metric: AccuracyMetric) {
    val done = report.checkCountOf(metric)
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
    ) {
        Text(
            text = AccuracyText.COLLECTING.format(metric.label, "$done/${AccuracyEngine.MIN_SAMPLES}"),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        CheckProgress(done = done)
    }
}

/**
 * Who is ahead, if it can be told
 *
 * @param ranking from the best model
 * @param leader null if no model is clearly ahead
 */
@Composable
private fun Standing(
    ranking: List<Pair<CompareModel, ModelRanking>>,
    leader: AccuracyLeader?,
    metric: AccuracyMetric,
    place: String,
    formatter: CompareFormatter,
) {
    val ranked = ranking.filter { it.second.rank != null }
    val best = ranked.getOrNull(0) ?: return
    val runnerUp = ranked.getOrNull(1) ?: return
    if (leader != null) {
        // Not when one of them is a model that can no longer be selected
        if (leader.modelId == best.first.id && leader.runnerUpId == runnerUp.first.id) {
            LeaderBanner(best.first, best.second, runnerUp.first, leader, metric, place, formatter)
        }
        return
    }
    val margin = (best.second.score ?: return) - (runnerUp.second.score ?: return)
    Text(
        text = if (margin >= AccuracyEngine.CLEAR_LEAD_MARGIN - AccuracyEngine.SCORE_PRECISION) {
            AccuracyText.TO_CONFIRM.format(
                best.first.shortName,
                "${best.second.sampleCount}/${AccuracyEngine.CLEAR_LEAD_SAMPLES}"
            )
        } else {
            AccuracyText.TOO_CLOSE.format(best.first.shortName, runnerUp.first.shortName)
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun LeaderBanner(
    model: CompareModel,
    ranking: ModelRanking,
    runnerUp: CompareModel,
    leader: AccuracyLeader,
    metric: AccuracyMetric,
    place: String,
    formatter: CompareFormatter,
) {
    val value = ranking.accuracy.valueOf(metric)?.let { formatter.accuracyValue(metric, it) }.orEmpty()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(rankColor.copy(alpha = 0.12f))
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Icon(
            imageVector = Icons.Default.EmojiEvents,
            contentDescription = null,
            tint = rankColor,
            modifier = Modifier.size(24.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
            Text(
                text = if (metric == AccuracyMetric.OVERALL) {
                    AccuracyText.TOP_MODEL.format(place)
                } else {
                    AccuracyText.TOP_MODEL_FOR_METRIC.format(place, metric.label)
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = rankColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ModelDot(color = model.color, size = 10.dp)
                Text(
                    text = model.shortName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = when (metric) {
                    AccuracyMetric.OVERALL ->
                        AccuracyText.LEADER_OVERALL.format(value, leader.margin.roundToInt(), runnerUp.shortName)
                    AccuracyMetric.RAIN -> AccuracyText.LEADER_RAIN.format(value, runnerUp.shortName)
                    else -> AccuracyText.LEADER_ERROR.format(value, runnerUp.shortName)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * The best model is not always the best one for everything. Each of them leads to the ranking for that criterion.
 */
@Composable
private fun CriterionWinners(
    data: CompareData,
    report: AccuracyReport,
    formatter: CompareFormatter,
    onSelectMetric: (AccuracyMetric) -> Unit,
) {
    val winners = AccuracyMetric.criteria.mapNotNull { metric ->
        val accuracy = report.bestModelIdOf(metric)?.let { id -> report.models.firstOrNull { it.modelId == id } }
        val model = data.models.firstOrNull { it.id == accuracy?.modelId }
        if (accuracy == null || model == null) null else Triple(metric, model, accuracy)
    }
    if (winners.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        winners.forEach { (metric, model, accuracy) ->
            val label = AccuracyText.BEST_FOR.format(metric.label)
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(role = Role.Button) { onSelectMetric(metric) }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ModelDot(color = model.color)
                    Text(
                        text = model.shortName,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = accuracy.valueOf(metric)?.let { formatter.accuracyValue(metric, it) } ?: "–",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun ModelScore(
    model: CompareModel,
    ranking: ModelRanking,
    metric: AccuracyMetric,
    isBest: Boolean,
    formatter: CompareFormatter,
) {
    val accuracy = ranking.accuracy
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                ModelDot(color = model.color, size = 10.dp)
                Text(
                    text = model.shortName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                ranking.rank?.let { rank ->
                    if (isBest) {
                        RankBadge(rank)
                    } else {
                        Text(
                            text = stringResource(R.string.accuracy_rank, rank),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Text(
                text = if (ranking.rank != null) {
                    accuracy.valueOf(metric)?.let { formatter.accuracyValue(metric, it) } ?: "–"
                } else {
                    stringResource(
                        R.string.accuracy_checks,
                        "${ranking.sampleCount}/${AccuracyEngine.MIN_SAMPLES}"
                    )
                },
                style = if (ranking.rank != null) {
                    MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum")
                } else {
                    MaterialTheme.typography.labelMedium
                },
                color = if (ranking.rank != null) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1
            )
        }
        if (ranking.rank != null) {
            ScoreBar(fraction = ranking.relativeScore ?: 0.0, color = model.color)
            Row(modifier = Modifier.fillMaxWidth()) {
                if (metric == AccuracyMetric.OVERALL) {
                    AccuracyMetric.criteria.forEach { criterion ->
                        Statistic(
                            label = criterion.label,
                            value = accuracy.valueOf(criterion)?.let { formatter.accuracyValue(criterion, it) }
                        )
                    }
                } else {
                    comparedLeads.forEach { leadHours ->
                        Statistic(
                            label = AccuracyText.LEAD.format(leadHours),
                            value = getLeadValue(accuracy, leadHours, metric, formatter)
                        )
                    }
                }
                Statistic(
                    label = stringResource(R.string.accuracy_samples),
                    value = ranking.sampleCount.toString()
                )
            }
            ModelInsights(accuracy, metric, formatter)
        }
    }
}

/**
 * @return null if this lead was not verified enough to be compared to another one
 */
private fun getLeadValue(
    accuracy: ModelAccuracy,
    leadHours: Int,
    metric: AccuracyMetric,
    formatter: CompareFormatter,
): String? {
    val lead = accuracy.leadOf(leadHours)?.takeIf { it.countOf(metric) >= AccuracyEngine.MIN_LEAD_SAMPLES }
    return lead?.valueOf(metric)?.let { formatter.accuracyValue(metric, it) }
}

/**
 * Compared to the best model, which has a full bar
 *
 * @param fraction from 0 to 1
 */
@Composable
private fun ScoreBar(fraction: Double, color: Color) {
    val width by animateFloatAsState(fraction.toFloat().coerceIn(0f, 1f))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(width)
                .fillMaxHeight()
                .background(color, CircleShape)
        )
    }
}

/**
 * How the model is wrong, more than how much: what it loses when looking further ahead, and errors that always go the
 * same way
 */
@Composable
private fun ModelInsights(accuracy: ModelAccuracy, metric: AccuracyMetric, formatter: CompareFormatter) {
    // Leads have their own columns when models are ranked by a single criterion
    val leads = if (metric == AccuracyMetric.OVERALL) {
        comparedLeads.mapNotNull { leadHours ->
            getLeadValue(accuracy, leadHours, metric, formatter)?.let { AccuracyText.LEAD_SCORE.format(leadHours, it) }
        }.takeIf { it.size == comparedLeads.size }
    } else {
        null
    }
    val tendencies = accuracy.tendenciesOf(metric)
    if (leads == null && tendencies.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        if (leads != null) InsightPill(text = leads.joinToString(" · "), icon = Icons.Default.Schedule)
        tendencies.forEach {
            InsightPill(
                text = formatter.tendency(it),
                icon = if (it.isOver) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward
            )
        }
    }
}

@Composable
private fun InsightPill(text: String, icon: ImageVector) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(12.dp)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun RowScope.Statistic(label: String, value: String?) {
    Column(modifier = Modifier.weight(1f)) {
        Text(
            text = value ?: "–",
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            maxLines = 1
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * For the most accurate model
 */
@Composable
internal fun RankBadge(rank: Int, modifier: Modifier = Modifier) {
    val color = rankColor
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Icon(
            imageVector = Icons.Default.EmojiEvents,
            contentDescription = stringResource(R.string.accuracy_most_accurate),
            tint = color,
            modifier = Modifier.size(12.dp)
        )
        Box(modifier = Modifier.width(3.dp))
        Text(
            text = stringResource(R.string.accuracy_rank, rank),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = color,
            maxLines = 1
        )
    }
}
