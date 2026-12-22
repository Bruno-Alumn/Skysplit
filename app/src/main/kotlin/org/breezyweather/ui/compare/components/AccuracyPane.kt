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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.breezyweather.R
import org.breezyweather.domain.compare.AccuracyEngine
import org.breezyweather.domain.compare.AccuracyReport
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.ModelAccuracy
import org.breezyweather.domain.location.model.getPlace
import org.breezyweather.ui.compare.CompareCard
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.MaxContentWidth
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.isDarkTheme
import org.breezyweather.ui.compare.rememberCompareFormatter
import kotlin.math.roundToInt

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
                        LearningContent(report, place, formatter)
                    } else {
                        RankingContent(data, report, place, formatter)
                    }
                }
            }
        }
        item(key = "explanation") {
            Text(
                text = stringResource(R.string.accuracy_explanation),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .widthIn(max = MaxContentWidth)
                    .padding(horizontal = 28.dp, vertical = 4.dp)
            )
        }
    }
}

/**
 * There is not enough to say which model is the best yet
 */
@Composable
private fun ColumnScope.LearningContent(report: AccuracyReport, place: String, formatter: CompareFormatter) {
    val progress by animateFloatAsState(report.checkCount.toFloat() / AccuracyEngine.MIN_SAMPLES)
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
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        Text(
            text = getPendingText(report, formatter) ?: stringResource(R.string.accuracy_no_pending),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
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
    place: String,
    formatter: CompareFormatter,
) {
    Column(modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp)) {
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
    report.models.forEach { accuracy ->
        val model = data.models.firstOrNull { it.id == accuracy.modelId } ?: return@forEach
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ModelScore(model, accuracy, isBest = accuracy.modelId == report.bestModelId, formatter)
    }
}

@Composable
private fun ModelScore(
    model: CompareModel,
    accuracy: ModelAccuracy,
    isBest: Boolean,
    formatter: CompareFormatter,
) {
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
                accuracy.rank?.let { rank ->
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
                text = if (accuracy.rank != null) {
                    accuracy.score.roundToInt().toString()
                } else {
                    stringResource(
                        R.string.accuracy_checks,
                        "${accuracy.sampleCount}/${AccuracyEngine.MIN_SAMPLES}"
                    )
                },
                style = if (accuracy.rank != null) {
                    MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum")
                } else {
                    MaterialTheme.typography.labelMedium
                },
                color = if (accuracy.rank != null) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        if (accuracy.rank != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth((accuracy.score / 100).toFloat().coerceIn(0f, 1f))
                        .height(4.dp)
                        .background(model.color, CircleShape)
                )
            }
            Row(modifier = Modifier.fillMaxWidth()) {
                Statistic(
                    label = stringResource(R.string.compare_metric_temperature),
                    value = accuracy.temperatureError?.let {
                        "±" + formatter.meanError(CompareMetric.TEMPERATURE, it)
                    }
                )
                Statistic(
                    label = stringResource(R.string.compare_metric_wind),
                    value = accuracy.windError?.let { "±" + formatter.meanError(CompareMetric.WIND, it) }
                )
                Statistic(
                    label = stringResource(R.string.compare_metric_rain),
                    value = accuracy.rainHitRate?.let { formatter.percent(it) }
                )
                Statistic(
                    label = stringResource(R.string.accuracy_samples),
                    value = accuracy.sampleCount.toString()
                )
            }
        }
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
    val color = if (isDarkTheme) Color(0xFFF2B33D) else Color(0xFF9A6200)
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
