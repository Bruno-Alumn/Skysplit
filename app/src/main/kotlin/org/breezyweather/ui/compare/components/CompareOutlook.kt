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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.ConsensusCalculator
import org.breezyweather.domain.compare.DailyOutlook
import org.breezyweather.domain.compare.DayOutlook
import org.breezyweather.domain.compare.RainTimeline
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.isDarkTheme
import org.breezyweather.ui.compare.nameId
import org.breezyweather.ui.compare.rainColor
import org.breezyweather.ui.compare.temperatureColor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One row by day: how warm it gets, whether it rains, and how much models agree about it
 *
 * @param selectedDay number of days after today of the day displayed in the chart
 */
@Composable
internal fun DaysAhead(
    data: CompareData,
    selectedDay: Int,
    formatter: CompareFormatter,
    onDaySelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val days = remember(data) { DailyOutlook.create(data.comparison, data.days) }
    if (days.isEmpty()) return
    // Common to all days, so that a warmer day is also further to the right
    val coldest = days.minOf { it.low.min }
    val warmest = days.maxOf { it.high.max }
    Column(modifier = modifier.fillMaxWidth()) {
        OutlookTitle(
            title = stringResource(R.string.compare_days_ahead),
            description = stringResource(R.string.compare_days_ahead_description)
        )
        days.forEach { day ->
            DayRow(
                outlook = day,
                name = formatter.day(data.comparison.grid.timeAt(day.day.firstIndex), day.day.offset),
                isSelected = day.day.offset == selectedDay,
                scale = coldest..warmest,
                formatter = formatter,
                onClick = { onDaySelect(day.day.offset) }
            )
        }
    }
}

@Composable
private fun DayRow(
    outlook: DayOutlook,
    name: String,
    isSelected: Boolean,
    scale: ClosedFloatingPointRange<Double>,
    formatter: CompareFormatter,
    onClick: () -> Unit,
) {
    val rawFontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val fontScale = rawFontScale.coerceAtMost(1.4f)
    val low = formatter.value(CompareMetric.TEMPERATURE, outlook.low.median)
    val high = formatter.value(CompareMetric.TEMPERATURE, outlook.high.median)
    val rain = outlook.rain
    val label = listOfNotNull(
        name,
        "$low – $high",
        rain?.let {
            stringResource(R.string.compare_rain_possible, it.rainyModels, it.totalModels)
        },
        outlook.precipitation?.takeIf { it >= ConsensusCalculator.RAIN_THRESHOLD }
            ?.let { formatter.measure(CompareMetric.PRECIPITATION, it) },
        outlook.confidence?.let { stringResource(it.nameId) }
    ).joinToString()
    val ink = MaterialTheme.colorScheme.onSurface
    val mark by animateFloatAsState(if (isSelected) 1f else 0f)
    BoxWithConstraints(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = label
                selected = isSelected
                role = Role.Button
                onClick {
                    onClick()
                    true
                }
            }
            .drawBehind {
                // Day displayed in the chart
                val height = 20.dp.toPx() * mark
                drawRect(
                    color = ink,
                    topLeft = Offset(mirrored(8.dp.toPx(), 2.dp.toPx()), (size.height - height) / 2),
                    size = Size(2.dp.toPx(), height)
                )
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 20.dp, vertical = 6.dp)
    ) {
        // Narrow screens with large fonts: put the range bar on its own line so temperatures never clip
        val hasOwnLine = maxWidth < RowWidthWithoutText + RowTextWidth * rawFontScale + MinRangeWidth
        val range = @Composable { rangeModifier: Modifier -> TemperatureRange(outlook, scale, rangeModifier) }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (hasOwnLine) Modifier.weight(1f) else Modifier.width(74.dp * fontScale)
                )
                ModelDot(color = outlook.confidence?.color ?: MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.width(12.dp))
                val isWet = rain != null && rain.rainyModels > 0
                val rainTint = if (isWet) rainColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                Icon(
                    painter = painterResource(R.drawable.ic_water),
                    contentDescription = null,
                    tint = rainTint,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = rain?.let { "${it.rainyModels}/${it.totalModels}" } ?: "–",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isWet) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .then(
                            if (hasOwnLine) {
                                Modifier.widthIn(min = 26.dp)
                            } else {
                                Modifier.width(26.dp * rawFontScale)
                            }
                        )
                )
                Text(
                    text = low,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = if (hasOwnLine) {
                        Modifier.padding(start = 8.dp).widthIn(min = 36.dp)
                    } else {
                        Modifier.width(36.dp * rawFontScale)
                    }
                )
                if (hasOwnLine) {
                    Spacer(modifier = Modifier.width(8.dp))
                } else {
                    range(Modifier.weight(1f).padding(horizontal = 10.dp))
                }
                Text(
                    text = high,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = if (hasOwnLine) {
                        Modifier.widthIn(min = 36.dp)
                    } else {
                        Modifier.width(36.dp * rawFontScale)
                    }
                )
            }
            if (hasOwnLine) range(Modifier.padding(bottom = 4.dp))
        }
    }
}

/**
 * Icons and spaces, then all texts with the default font size
 */
private val RowWidthWithoutText = 64.dp
private val RowTextWidth = 172.dp
private val MinRangeWidth = 40.dp

/**
 * What most models say, extended on both sides up to the coldest and the warmest of them
 */
@Composable
private fun TemperatureRange(
    outlook: DayOutlook,
    scale: ClosedFloatingPointRange<Double>,
    modifier: Modifier = Modifier,
) {
    val ends = MaterialTheme.colorScheme.outline
    val isDark = isDarkTheme
    Canvas(modifier = modifier.fillMaxWidth().height(8.dp)) {
        val length = (scale.endInclusive - scale.start).coerceAtLeast(1.0)

        fun x(value: Double) = ((value - scale.start) / length).toFloat() * size.width

        // From the coldest model to the warmest one
        val thin = 1.5.dp.toPx()
        val left = x(outlook.low.min)
        val extent = max(x(outlook.high.max) - left, thin)
        drawRoundRect(
            color = ends,
            topLeft = Offset(mirrored(left, extent), (size.height - thin) / 2),
            size = Size(extent, thin),
            cornerRadius = CornerRadius(thin / 2)
        )
        // Consensus. Still visible when the temperature doesn’t change.
        val start = x(outlook.low.median)
        val width = (x(outlook.high.median) - start).coerceAtLeast(size.height)
        val visibleStart = mirrored(start.coerceIn(0f, max(0f, size.width - width)), width)
        val colors = listOf(outlook.low.median, outlook.high.median).map { temperatureColor(it, isDark) }
        drawRoundRect(
            brush = Brush.horizontalGradient(
                colors = if (layoutDirection == LayoutDirection.Rtl) colors.reversed() else colors,
                startX = visibleStart,
                endX = visibleStart + width
            ),
            topLeft = Offset(visibleStart, 0f),
            size = Size(width, size.height),
            cornerRadius = CornerRadius(size.height / 2)
        )
    }
}

/**
 * One row by model, with the hours for which it sees rain
 *
 * @param cursor index of the hour selected in the chart. It’s only read when drawing.
 */
@Composable
internal fun RainTimelineSection(
    data: CompareData,
    timeline: RainTimeline,
    formatter: CompareFormatter,
    cursor: () -> Int?,
    onHourSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale.coerceAtMost(1.4f)
    val nameWidth = 84.dp * fontScale
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val currentOnHourSelect by rememberUpdatedState(onHourSelect)
    val models = data.displayedModels.filter { it.id in timeline.amounts }

    fun time(index: Int) = formatter.time(data.comparison.grid.timeAt(index))

    val isDry = timeline.headline is RainTimeline.Headline.Dry
    Column(modifier = modifier.fillMaxWidth()) {
        OutlookTitle(
            title = stringResource(R.string.compare_rain_timeline),
            description = when (val headline = timeline.headline) {
                is RainTimeline.Headline.Dry -> stringResource(R.string.compare_rain_timeline_dry, timeline.size)
                is RainTimeline.Headline.Likely -> if (headline.index == 0) {
                    stringResource(R.string.compare_rain_timeline_now)
                } else {
                    stringResource(R.string.compare_rain_timeline_from, time(headline.index))
                }
                is RainTimeline.Headline.TimingUnclear -> stringResource(
                    R.string.compare_rain_timeline_unclear,
                    headline.rain.rainyModels,
                    headline.rain.totalModels
                )
                is RainTimeline.Headline.Possible -> stringResource(
                    R.string.compare_rain_possible,
                    headline.rain.rainyModels,
                    headline.rain.totalModels
                )
            }
        )
        // Rows without any rain would not tell more than the title
        if (isDry) return@Column
        val wet = rainColor
        val dry = MaterialTheme.colorScheme.outline
        val noData = MaterialTheme.colorScheme.outline
        val cursorColor = MaterialTheme.colorScheme.onSurface
        val rawFontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val rowHeight = if (models.size <= 1) 48.dp else 36.dp
        models.forEach { model ->
            val amounts = timeline.amounts.getValue(model.id)
            val firstRain = amounts.indexOfFirst { it != null && ConsensusCalculator.isRain(it) }
            val label = model.shortName + ", " + if (firstRain >= 0) {
                stringResource(R.string.compare_rain_timeline_model, time(firstRain))
            } else {
                stringResource(R.string.compare_rain_timeline_model_dry)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clearAndSetSemantics {
                        contentDescription = label
                        if (firstRain >= 0) {
                            onClick {
                                currentOnHourSelect(firstRain)
                                true
                            }
                        }
                    }
                    .padding(horizontal = 20.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.width(nameWidth).padding(end = 8.dp)
                ) {
                    ModelDot(color = model.color)
                    Text(
                        text = model.shortName,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .height(rowHeight)
                        .pointerInput(timeline.size, isRtl) {
                            detectTapGestures { offset ->
                                if (size.width <= 0 || timeline.size <= 0) return@detectTapGestures
                                val x = if (isRtl) size.width - offset.x else offset.x
                                currentOnHourSelect(
                                    (x / size.width * timeline.size).toInt().coerceIn(0, timeline.size - 1)
                                )
                            }
                        }
                ) {
                    if (timeline.size <= 0) return@Canvas
                    val cell = size.width / timeline.size
                    val centerY = size.height / 2
                    amounts.forEachIndexed { index, amount ->
                        val center = Offset(mirrored((index + 0.5f) * cell, 0f), centerY)
                        when {
                            // A dash when we don’t know
                            amount == null -> drawLine(
                                color = noData,
                                start = center.copy(x = center.x - cell * 0.22f),
                                end = center.copy(x = center.x + cell * 0.22f),
                                strokeWidth = 1.dp.toPx()
                            )
                            // The more it rains, the larger the drop
                            ConsensusCalculator.isRain(amount) -> drawCircle(
                                color = wet,
                                radius = min(cell / 2 - 0.5.dp.toPx(), 7.dp.toPx()).coerceAtLeast(1.dp.toPx()) *
                                    (0.42 + sqrt(amount / 6) * 0.58).coerceAtMost(1.0).toFloat(),
                                center = center
                            )
                            else -> drawCircle(dry, radius = 1.dp.toPx(), center = center)
                        }
                    }
                    cursor()?.takeIf { it in 0 until timeline.size }?.let { hour ->
                        val width = 1.dp.toPx()
                        drawRect(
                            color = cursorColor,
                            topLeft = Offset(mirrored((hour + 0.5f) * cell - width / 2, width), 0f),
                            size = Size(width, size.height)
                        )
                    }
                }
            }
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics {}
                .padding(start = 20.dp + nameWidth, end = 20.dp, top = 2.dp)
        ) {
            val step = if (maxWidth < 192.dp * rawFontScale) HOURS_BETWEEN_LABELS * 2 else HOURS_BETWEEN_LABELS
            Row(modifier = Modifier.fillMaxWidth()) {
                // Same width for all labels, each one starting with its hour
                for (index in 0 until timeline.size step step) {
                    Text(
                        text = formatter.hour(data.comparison.grid.timeAt(index)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(minOf(step, timeline.size - index).toFloat())
                    )
                }
            }
        }
    }
}

private const val HOURS_BETWEEN_LABELS = 6

@Composable
private fun OutlookTitle(
    title: String,
    description: String,
) {
    Column(modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Canvas always start from the left
 */
internal fun DrawScope.mirrored(left: Float, width: Float): Float {
    return if (layoutDirection == LayoutDirection.Rtl) size.width - left - width else left
}
