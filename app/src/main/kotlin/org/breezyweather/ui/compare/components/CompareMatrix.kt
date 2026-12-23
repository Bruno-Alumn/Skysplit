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
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.Consensus
import org.breezyweather.domain.compare.HourlySample
import org.breezyweather.domain.compare.ModelComparison
import org.breezyweather.ui.compare.ChartMath
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.CompareOptions
import org.breezyweather.ui.compare.cellColor
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.isDarkTheme
import org.breezyweather.ui.compare.isNonZeroDigit
import kotlin.math.max
import kotlin.math.min

/**
 * Names of models and hours are in different columns, so sizes must be the same. They follow the font size of the system.
 */
private class MatrixSizes(fontScale: Float) {
    val header = 42.dp * fontScale
    val row = 50.dp * fontScale
    val consensus = 50.dp * fontScale

    // Names can be truncated: keep some space for values
    val modelWidth = 96.dp * fontScale.coerceAtMost(1.4f)
    // At least 48dp for touch targets, 12-hour labels (“12 AM”), and wind arrow + speed
    val hourWidth = 52.dp * fontScale
    val threeHourWidth = 58.dp * fontScale
}

private const val NO_DATA = "–"

/**
 * One row by model, one column by hour, with their consensus at the bottom. Names of models stay visible when scrolling.
 *
 * @param cursor index in the grid of the hour selected in the chart, whose column is highlighted. It’s only read by
 * columns, so that moving it doesn’t compose the whole table again.
 * @param onHourSelect index of the hour in the grid, or null when the selected column is tapped again
 */
@Composable
internal fun CompareMatrix(
    data: CompareData,
    options: CompareOptions,
    formatter: CompareFormatter,
    listState: LazyListState,
    cursor: () -> Int?,
    onHourSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val columns = remember(data, options.stepHours) { data.getColumns(options.stepHours) }
    val dayStarts = remember(data) { data.days.associateBy { it.firstIndex } }
    val arrow = painterResource(R.drawable.ic_arrow_upward_alt)
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val sizes = remember(fontScale) { MatrixSizes(fontScale) }
    val haptic = LocalHapticFeedback.current
    val currentCursor by rememberUpdatedState(cursor)

    Row(modifier = modifier.fillMaxWidth()) {
        ModelColumn(data, options, formatter, sizes)
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(end = 12.dp),
            modifier = Modifier.weight(1f)
        ) {
            itemsIndexed(columns, key = { _, column -> column.time }) { index, column ->
                // Only changes for the column which is selected, and the one which no longer is
                val isSelected by remember(column) {
                    derivedStateOf { currentCursor()?.let { it in column.firstIndex..column.lastIndex } == true }
                }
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
                    isSelected = isSelected,
                    onClick = {
                        // Same as when the cursor of the chart goes through an hour
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onHourSelect(if (isSelected) null else column.firstIndex)
                    }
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
                .padding(start = 20.dp, bottom = 6.dp)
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
                    .padding(start = 20.dp, end = 4.dp)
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
                .padding(start = 20.dp, end = 4.dp)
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
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val resources = LocalResources.current
    val isDark = isDarkTheme
    val separatorColor = MaterialTheme.colorScheme.outlineVariant
    // Neutral, as colors of cells are values. Only read when drawing.
    val highlight = animateFloatAsState(
        targetValue = if (isSelected) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "highlight"
    )
    val highlightColor = MaterialTheme.colorScheme.onSurface
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(if (options.stepHours == 1) sizes.hourWidth else sizes.threeHourWidth)
            .clickable(onClick = onClick)
            .drawWithContent {
                if (hasSeparator) {
                    val separatorX = if (layoutDirection == LayoutDirection.Rtl) size.width else 0f
                    drawLine(
                        separatorColor,
                        Offset(separatorX, 0f),
                        Offset(separatorX, size.height),
                        strokeWidth = 1.dp.toPx()
                    )
                }
                drawContent()
                val fraction = highlight.value
                if (fraction > 0f) {
                    val inset = 1.dp.toPx()
                    val topLeft = Offset(inset, inset)
                    val outlineSize = Size(size.width - 2 * inset, size.height - 2 * inset)
                    val radius = CornerRadius(10.dp.toPx())
                    drawRoundRect(highlightColor.copy(alpha = 0.06f * fraction), topLeft, outlineSize, radius)
                }
            }
            .clearAndSetSemantics {
                selected = isSelected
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
                        append(", ").append(resources.getString(R.string.compare_consensus)).append(' ')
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
                .padding(bottom = 5.dp)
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
            HourPill(text = formatter.hour(column.time), highlight = highlight)
        }
        data.displayedModels.forEach { model ->
            val sample = column.samples[model.id]
            val value = sample?.get(options.metric)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(sizes.row)
                    .drawBehind {
                        // The stronger the color, the more there is of it
                        val color = value?.let { options.metric.cellColor(it, isDark) } ?: return@drawBehind
                        val mark = Size(min(size.width * 0.3f, 14.dp.toPx()), 2.dp.toPx())
                        drawRoundRect(
                            color = color,
                            topLeft = Offset((size.width - mark.width) / 2, size.height - 3.dp.toPx()),
                            size = mark,
                            cornerRadius = CornerRadius(mark.height / 2)
                        )
                    }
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
 * Hour of a column, in a pill when it’s the one selected in the chart
 *
 * @param highlight from 0 to 1. Only read when drawing, so that the transition doesn’t compose anything.
 */
@Composable
private fun HourPill(text: String, highlight: State<Float>) {
    val pillColor = MaterialTheme.colorScheme.inverseSurface
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val selectedColor = MaterialTheme.colorScheme.inverseOnSurface
    BasicText(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = { lerp(color, selectedColor, highlight.value) },
        softWrap = false,
        maxLines = 1,
        modifier = Modifier
            .drawBehind {
                val fraction = highlight.value
                if (fraction > 0f) {
                    drawRoundRect(pillColor.copy(alpha = fraction), cornerRadius = CornerRadius(size.height / 2))
                }
            }
            // Hours such as “12 AM” take most of the column
            .padding(horizontal = 5.dp, vertical = 1.dp)
    )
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
                metric != CompareMetric.PRECIPITATION || text.any { it.isNonZeroDigit() }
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
                            rotationZ = ChartMath.windArrowRotation(windDirection)
                        }
                )
            }
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (isBold) FontWeight.Bold else FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        // Keeps the same place when it’s missing, so that values stay aligned
        Text(
            text = secondary.orEmpty(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
