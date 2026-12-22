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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.Consensus
import org.breezyweather.domain.compare.HourlySample
import org.breezyweather.domain.compare.ModelComparison
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.CompareOptions
import org.breezyweather.ui.compare.cellColor
import org.breezyweather.ui.compare.color
import kotlin.math.max

/**
 * Names of models and hours are in different columns, so sizes must be the same. They follow the font size of the system.
 */
private class MatrixSizes(fontScale: Float) {
    val header = 40.dp * fontScale
    val row = 42.dp * fontScale
    val consensus = 50.dp * fontScale

    // Names can be truncated: keep some space for values
    val modelWidth = 92.dp * fontScale.coerceAtMost(1.4f)
    val hourWidth = 46.dp * fontScale
    val threeHourWidth = 54.dp * fontScale
}

private const val NO_DATA = "–"

/**
 * One row by model, one column by hour, with their consensus at the bottom. Names of models stay visible when scrolling.
 *
 * @param onHourClick index of the hour in the grid
 */
@Composable
internal fun CompareMatrix(
    data: CompareData,
    options: CompareOptions,
    formatter: CompareFormatter,
    listState: LazyListState,
    onHourClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val columns = remember(data, options.stepHours) { data.getColumns(options.stepHours) }
    val dayStarts = remember(data) { data.days.associateBy { it.firstIndex } }
    val arrow = painterResource(R.drawable.ic_arrow_upward_alt)
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val sizes = remember(fontScale) { MatrixSizes(fontScale) }

    Row(modifier = modifier.fillMaxWidth()) {
        ModelColumn(data, options, formatter, sizes)
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(end = 12.dp),
            modifier = Modifier.weight(1f)
        ) {
            itemsIndexed(columns, key = { _, column -> column.time }) { index, column ->
                MatrixColumn(
                    data = data,
                    column = column,
                    options = options,
                    formatter = formatter,
                    arrow = arrow,
                    sizes = sizes,
                    // The first block of 3 hours may have started before the current hour
                    dayOffset = dayStarts[column.firstIndex]?.offset,
                    hasSeparator = index != 0 && column.firstIndex in dayStarts,
                    onClick = { onHourClick(column.firstIndex) }
                )
            }
        }
    }
}

@Composable
private fun ModelColumn(
    data: CompareData,
    options: CompareOptions,
    formatter: CompareFormatter,
    sizes: MatrixSizes,
) {
    Column(modifier = Modifier.width(sizes.modelWidth)) {
        Box(
            contentAlignment = Alignment.BottomStart,
            modifier = Modifier
                .height(sizes.header)
                .padding(start = 16.dp, bottom = 6.dp)
        ) {
            formatter.unitName(options.metric)?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        data.displayedModels.forEach { model ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .height(sizes.row)
                    .padding(start = 16.dp, end = 4.dp)
            ) {
                ModelDot(color = model.color)
                Text(
                    text = model.shortName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .fillMaxWidth()
                .height(sizes.consensus)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(start = 16.dp, end = 4.dp)
        ) {
            Text(
                text = stringResource(R.string.compare_consensus),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MatrixColumn(
    data: CompareData,
    column: ModelComparison.Column,
    options: CompareOptions,
    formatter: CompareFormatter,
    arrow: Painter,
    sizes: MatrixSizes,
    dayOffset: Int?,
    hasSeparator: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val separatorColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(if (options.stepHours == 1) sizes.hourWidth else sizes.threeHourWidth)
            .clickable(onClick = onClick)
            .drawBehind {
                if (hasSeparator) {
                    drawLine(separatorColor, Offset.Zero, Offset(0f, size.height), strokeWidth = 1.dp.toPx())
                }
            }
            .clearAndSetSemantics {
                // Otherwise, we would hear a list of numbers
                contentDescription = buildString {
                    append(formatter.weekday(max(column.time, data.comparison.grid.now), full = true)).append(' ')
                    append(formatter.time(column.time))
                    data.displayedModels.forEach { model ->
                        val value = column.samples[model.id]?.get(options.metric)
                        append(", ").append(model.shortName).append(' ')
                        append(value?.let { formatter.measure(options.metric, it) } ?: NO_DATA)
                    }
                    column.consensus[options.metric]?.let {
                        append(", ").append(context.getString(R.string.compare_consensus)).append(' ')
                        append(formatter.measure(options.metric, it.median))
                    }
                }
                onClick {
                    onClick()
                    true
                }
            }
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Bottom,
            modifier = Modifier
                .height(sizes.header)
                .padding(bottom = 6.dp)
        ) {
            if (dayOffset != null) {
                Text(
                    text = formatter.weekday(max(column.time, data.comparison.grid.now)),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1
                )
            }
            Text(
                text = formatter.hour(column.time),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
        data.displayedModels.forEach { model ->
            val sample = column.samples[model.id]
            val value = sample?.get(options.metric)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(sizes.row)
                    .padding(1.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(value?.let { options.metric.cellColor(it) } ?: Color.Transparent)
            ) {
                CellContent(
                    value = value?.let { formatter.value(options.metric, it) },
                    secondary = sample?.let { getSecondaryValue(it, options, formatter) },
                    windDirection = sample?.windDirection?.takeIf { options.metric == CompareMetric.WIND },
                    arrow = arrow
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(sizes.consensus)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        ) {
            val envelope = column.consensus[options.metric]
            CellContent(
                value = envelope?.let { formatter.value(options.metric, it.median) },
                secondary = getSecondaryValue(column.consensus, options, formatter),
                windDirection = column.consensus.windDirection?.takeIf { options.metric == CompareMetric.WIND },
                arrow = arrow,
                isBold = true
            )
        }
    }
}

/**
 * Gusts with wind, probability with rain, or the additional metric chosen by the user
 */
private fun getSecondaryValue(sample: HourlySample, options: CompareOptions, formatter: CompareFormatter): String? {
    return when (options.metric) {
        CompareMetric.WIND -> sample.windGusts?.let { formatter.value(CompareMetric.WIND, it) }
        CompareMetric.PRECIPITATION -> sample.precipitationProbability?.let { formatter.percent(it) }
        else -> options.secondaryMetric?.let { metric ->
            // A table full of zeros would be hard to read
            sample[metric]?.let { formatter.value(metric, it) }?.takeIf { text ->
                metric != CompareMetric.PRECIPITATION || text.any { it.isDigit() && it.digitToInt() != 0 }
            }
        }
    }
}

private fun getSecondaryValue(consensus: Consensus, options: CompareOptions, formatter: CompareFormatter): String? {
    return when (options.metric) {
        CompareMetric.WIND -> consensus.windGusts?.let { formatter.value(CompareMetric.WIND, it.median) }
        // 4/5 models
        CompareMetric.PRECIPITATION -> consensus.rainAgreement?.let { "${it.rainyModels}/${it.totalModels}" }
        else -> consensus[options.metric]?.takeIf { it.count >= 2 }?.let { formatter.uncertainty(options.metric, it) }
    }
}

@Composable
private fun CellContent(
    value: String?,
    secondary: String?,
    windDirection: Double?,
    arrow: Painter,
    isBold: Boolean = false,
) {
    if (value == null) {
        Text(
            text = NO_DATA,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
        )
        return
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize()
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (windDirection != null) {
                Icon(
                    painter = arrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .size(14.dp)
                        .graphicsLayer {
                            // The direction is where the wind comes from, whereas the arrow shows where it goes
                            rotationZ = (windDirection + 180).toFloat()
                        }
                )
            }
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (isBold) FontWeight.Bold else FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
        if (secondary != null) {
            Text(
                text = secondary,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}
