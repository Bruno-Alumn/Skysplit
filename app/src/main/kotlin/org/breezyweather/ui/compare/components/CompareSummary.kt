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

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareInsights
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.domain.compare.Consensus
import org.breezyweather.domain.compare.RainAgreement
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.nameId

internal const val RAIN_OUTLOOK_HOURS = 12

/**
 * What matters the most, without having to read the chart
 *
 * @param onTimeClick shows the given time in the chart
 */
@Composable
internal fun CompareSummary(
    data: CompareData,
    metric: CompareMetric,
    formatter: CompareFormatter,
    onTimeClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val now = data.comparison.consensus.first()
    val divergence = remember(data, metric) { CompareInsights.findPeakDivergence(data.comparison, metric) }
    val rainOutlook = remember(data) { CompareInsights.findRainOutlook(data.comparison, RAIN_OUTLOOK_HOURS) }
    val names = remember(data) { data.models.associate { it.id to it.shortName } }

    Column(modifier = modifier.fillMaxWidth()) {
        ConsensusHeadline(
            now = now,
            rainOutlook = rainOutlook,
            formatter = formatter,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp)
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        InsightRow(
            icon = R.drawable.ic_compare,
            title = stringResource(R.string.compare_biggest_split),
            description = if (divergence != null) {
                stringResource(
                    R.string.compare_biggest_split_description,
                    stringResource(
                        R.string.compare_day_and_time,
                        formatter.weekday(divergence.time),
                        formatter.time(divergence.time)
                    ),
                    names[divergence.highestModelId].orEmpty(),
                    formatter.measure(metric, divergence.highestValue),
                    names[divergence.lowestModelId].orEmpty(),
                    formatter.measure(metric, divergence.lowestValue)
                )
            } else {
                stringResource(
                    if (data.displayedModels.size >= 2) {
                        R.string.compare_biggest_split_none
                    } else {
                        R.string.compare_needs_two_models
                    }
                )
            },
            onClick = divergence?.let { { onTimeClick(it.time) } }
        )
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier.padding(start = 56.dp)
        )
        val window = data.bestWindow
        InsightRow(
            icon = R.drawable.ic_sunshine_duration,
            title = stringResource(R.string.compare_best_window),
            description = if (window != null) {
                stringResource(
                    R.string.compare_best_window_description,
                    formatter.day(window.start, data.dayOffsetAt(window.start)),
                    formatter.time(window.start),
                    formatter.time(window.end),
                    stringResource(window.confidence.nameId)
                )
            } else {
                stringResource(
                    if (data.displayedModels.size >= 2) {
                        R.string.compare_best_window_none
                    } else {
                        R.string.compare_needs_two_models
                    }
                )
            },
            onClick = window?.let { { onTimeClick(it.start) } }
        )
    }
}

/**
 * Consensus for the current hour
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConsensusHeadline(
    now: Consensus,
    rainOutlook: RainAgreement?,
    formatter: CompareFormatter,
    modifier: Modifier = Modifier,
) {
    val temperature = now[CompareMetric.TEMPERATURE]
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier.semantics(mergeDescendants = true) {}
    ) {
        Text(
            text = temperature?.let { formatter.value(CompareMetric.TEMPERATURE, it.median) } ?: "–",
            style = MaterialTheme.typography.displayMedium.copy(fontSize = 48.sp, lineHeight = 52.sp),
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f)
        ) {
            now.confidence?.let { confidence ->
                ConfidencePill(
                    confidence = confidence,
                    uncertainty = temperature?.takeIf { it.count >= 2 }
                        ?.let { formatter.uncertainty(CompareMetric.TEMPERATURE, it) }
                )
            }
            rainOutlook?.let { RainPill(it) }
        }
    }
}

/**
 * Such as “±1.2° · High agreement”
 */
@Composable
internal fun ConfidencePill(
    confidence: Confidence,
    uncertainty: String?,
    modifier: Modifier = Modifier,
) {
    val name = stringResource(confidence.nameId)
    Pill(
        text = if (uncertainty != null) "$uncertainty · $name" else name,
        color = confidence.color,
        modifier = modifier
    )
}

/**
 * Such as “4/5 models see rain within 12 h”
 */
@Composable
internal fun RainPill(
    outlook: RainAgreement,
    modifier: Modifier = Modifier,
) {
    Pill(
        text = if (outlook.rainyModels == 0) {
            stringResource(R.string.compare_rain_none, RAIN_OUTLOOK_HOURS)
        } else {
            stringResource(
                R.string.compare_rain_agreement,
                "${outlook.rainyModels}/${outlook.totalModels}",
                RAIN_OUTLOOK_HOURS
            )
        },
        color = MaterialTheme.colorScheme.primary,
        icon = R.drawable.ic_umbrella,
        modifier = modifier
    )
}

@Composable
private fun Pill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.16f))
            // Tints are hard to see on a black background: the edge stays sharp
            .border(1.dp, color.copy(alpha = 0.32f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
        } else {
            ModelDot(color = color)
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun InsightRow(
    @DrawableRes icon: Int,
    title: String,
    description: String,
    onClick: (() -> Unit)?,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
