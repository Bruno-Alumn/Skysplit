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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareInsights
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.domain.compare.Consensus
import org.breezyweather.domain.compare.OutdoorPreset
import org.breezyweather.domain.compare.OutdoorWindow
import org.breezyweather.domain.compare.RainAgreement
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.nameId
import org.breezyweather.ui.compare.rainColor

internal const val RAIN_OUTLOOK_HOURS = 12

/**
 * Best window for the given activity. It only takes a few comparisons per hour, so it can be computed again as soon as
 * the user chooses another activity.
 */
internal fun CompareData.findBestWindow(preset: OutdoorPreset): OutdoorWindow? {
    if (preset == OutdoorPreset.GENERAL) return bestWindow
    val grid = comparison.grid
    return CompareInsights.findBestOutdoorWindow(comparison, preset) { time ->
        daylight[((time - grid.start) / 3_600_000L).toInt()]
    }
}

/**
 * What matters the most, without having to read the chart
 *
 * @param outdoorPreset activity the best window is for
 * @param onTimeClick shows the given time in the chart
 */
@Composable
internal fun CompareSummary(
    data: CompareData,
    metric: CompareMetric,
    formatter: CompareFormatter,
    onTimeClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
    outdoorPreset: OutdoorPreset = OutdoorPreset.GENERAL,
    onOutdoorPresetSelect: ((OutdoorPreset) -> Unit)? = null,
) {
    val divergence = remember(data, metric) { CompareInsights.findPeakDivergence(data.comparison, metric) }
    val names = remember(data) { data.models.associate { it.id to it.shortName } }

    Column(modifier = modifier.fillMaxWidth()) {
        InsightRow(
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
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        val window = remember(data, outdoorPreset) { data.findBestWindow(outdoorPreset) }
        InsightRow(
            // Other activities are not translated yet
            title = if (outdoorPreset == OutdoorPreset.GENERAL) {
                stringResource(R.string.compare_best_window)
            } else {
                outdoorPreset.windowTitle
            },
            description = if (window != null) {
                stringResource(
                    R.string.compare_best_window_description,
                    formatter.day(window.start, data.dayOffsetAt(window.start)),
                    formatter.time(window.start),
                    formatter.time(window.end),
                    stringResource(window.confidence.nameId)
                )
            } else {
                when {
                    data.displayedModels.size < 2 -> stringResource(R.string.compare_needs_two_models)
                    outdoorPreset == OutdoorPreset.GENERAL -> stringResource(R.string.compare_best_window_none)
                    else -> outdoorPreset.noWindowText
                }
            },
            onClick = window?.let { { onTimeClick(it.start) } },
            trailing = onOutdoorPresetSelect?.let { onSelect ->
                {
                    OutdoorPresetPicker(
                        selected = outdoorPreset,
                        formatter = formatter,
                        onSelect = onSelect
                    )
                }
            }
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
    val fontScale = LocalDensity.current.fontScale
    val tempFontSize = with(LocalDensity.current) { 72.dp.toSp() }.let { cap -> if (56.sp > cap) cap else 56.sp }
    val tempText = @Composable {
        Text(
            text = temperature?.let { formatter.value(CompareMetric.TEMPERATURE, it.median) } ?: "–",
            style = MaterialTheme.typography.displayMedium.copy(
                fontSize = tempFontSize,
                lineHeight = tempFontSize * 1.07f
            ),
            fontWeight = FontWeight.Light,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
    val pills = @Composable { pillsModifier: Modifier ->
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = pillsModifier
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
    if (fontScale >= 1.3f) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = modifier.semantics(mergeDescendants = true) {}
        ) {
            tempText()
            pills(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = modifier.semantics(mergeDescendants = true) {}
        ) {
            tempText()
            pills(Modifier.weight(1f))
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

@Composable
@ReadOnlyComposable
internal fun rainOutlookText(outlook: RainAgreement): String = if (outlook.rainyModels == 0) {
    stringResource(R.string.compare_rain_none, RAIN_OUTLOOK_HOURS)
} else {
    stringResource(
        R.string.compare_rain_agreement,
        "${outlook.rainyModels}/${outlook.totalModels}",
        RAIN_OUTLOOK_HOURS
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
        text = rainOutlookText(outlook),
        color = rainColor,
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

/**
 * Chip which tells which activity the best window is for, and lets the user choose another one
 */
@Composable
private fun OutdoorPresetPicker(
    selected: OutdoorPreset,
    formatter: CompareFormatter,
    onSelect: (OutdoorPreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    var isExpanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(CircleShape)
                .clickable(
                    onClickLabel = stringResource(R.string.compare_choose_activity),
                    role = Role.DropdownList,
                    onClick = { isExpanded = true }
                )
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
        ) {
            Text(
                text = selected.shortName,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = Glyphs.Expand,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
        CompareMenu(isExpanded = isExpanded, onDismiss = { isExpanded = false }) {
            OutdoorPreset.entries.forEach { preset ->
                DropdownMenuItem(
                    text = {
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            Text(preset.shortName)
                            Text(
                                // Limits are in the unit of the rest of the screen
                                text = preset.describe { formatter.measure(CompareMetric.WIND, it) },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    trailingIcon = if (preset == selected) {
                        { Icon(Glyphs.Check, contentDescription = null, modifier = Modifier.size(20.dp)) }
                    } else {
                        null
                    },
                    onClick = {
                        isExpanded = false
                        onSelect(preset)
                    }
                )
            }
        }
    }
}

/**
 * @param trailing what is displayed at the end of the row, with its own action
 */
@Composable
private fun InsightRow(
    title: String,
    description: String,
    onClick: (() -> Unit)?,
    trailing: (@Composable () -> Unit)? = null,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    ) {
        val stackTrailing = trailing != null && (fontScale >= 1.5f || maxWidth < 300.dp)
        if (stackTrailing) {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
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
                Box(modifier = Modifier.align(Alignment.End)) {
                    trailing()
                }
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = if (trailing != null) 12.dp else 20.dp)
                    // The chip brings its own space above and below
                    .padding(vertical = if (trailing != null) 8.dp else 12.dp)
            ) {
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
                trailing?.invoke()
            }
        }
    }
}
