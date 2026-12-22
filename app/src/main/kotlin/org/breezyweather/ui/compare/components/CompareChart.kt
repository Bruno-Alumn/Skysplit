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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.Envelope
import org.breezyweather.ui.compare.ChartMath
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.color
import kotlin.math.max
import kotlin.math.roundToInt

private val PaddingTop = 12.dp
private val PaddingBottom = 24.dp
private val PaddingEnd = 20.dp

/**
 * Points of the chart, in the unit chosen by the user
 */
internal class ChartPoints(
    val times: List<Long>,
    val series: List<Series>,
    val envelopes: List<Envelope?>,
    val medians: List<Double?>,
    val nights: List<Boolean>,
    /**
     * Round values. They define the vertical range.
     */
    val ticks: List<Double>,
) {
    class Series(
        val model: CompareModel,
        val values: List<Double?>,
    )

    val isEmpty: Boolean
        get() = series.all { series -> series.values.all { it == null } }

    companion object {
        fun create(
            data: CompareData,
            metric: CompareMetric,
            range: IntRange,
            formatter: CompareFormatter,
        ): ChartPoints {
            val series = data.displayedModels.map { model ->
                val samples = data.comparison.samples.getValue(model.id)
                Series(model, range.map { samples[it]?.get(metric)?.let { value -> formatter.convert(metric, value) } })
            }
            // Only meaningful if there is something to compare
            val envelopes = range.map { index ->
                data.comparison.consensus[index][metric]?.takeIf { it.count >= 2 }?.let {
                    Envelope(
                        median = formatter.convert(metric, it.median),
                        min = formatter.convert(metric, it.min),
                        max = formatter.convert(metric, it.max),
                        count = it.count
                    )
                }
            }
            val values = series.flatMap { it.values }.filterNotNull()
            return ChartPoints(
                times = range.map { data.comparison.grid.timeAt(it) },
                series = series,
                envelopes = envelopes,
                medians = envelopes.map { it?.median },
                nights = range.map { !data.daylight[it] },
                ticks = getTicks(values, metric, formatter)
            )
        }

        private fun getTicks(values: List<Double>, metric: CompareMetric, formatter: CompareFormatter): List<Double> {
            return when (metric) {
                CompareMetric.CLOUD_COVER, CompareMetric.HUMIDITY -> listOf(0.0, 25.0, 50.0, 75.0, 100.0)
                CompareMetric.TEMPERATURE -> {
                    // Don’t make small differences look like large ones
                    val minRange = formatter.convert(metric, 5.0) - formatter.convert(metric, 0.0)
                    val min = values.minOrNull() ?: 0.0
                    val max = values.maxOrNull() ?: minRange
                    val missing = max(0.0, minRange - (max - min)) / 2
                    ChartMath.niceTicks(min - missing, max + missing)
                }
                CompareMetric.WIND, CompareMetric.PRECIPITATION -> {
                    val minRange = formatter.convert(metric, if (metric == CompareMetric.WIND) 5.0 else 1.0)
                    ChartMath.niceTicks(0.0, max(values.maxOrNull() ?: 0.0, minRange))
                }
            }
        }
    }
}

/**
 * One line by model, with the range between them and their median
 *
 * @param range hours of the grid to display
 * @param cursor index of the selected hour in the grid. It’s only read when drawing the cursor and its tooltip, so that
 * the rest of the chart is not drawn again when it moves.
 */
@Composable
internal fun CompareChart(
    data: CompareData,
    metric: CompareMetric,
    range: IntRange,
    formatter: CompareFormatter,
    cursor: () -> Int?,
    onCursorChange: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 232.dp,
) {
    val points = remember(data, metric, range, formatter) { ChartPoints.create(data, metric, range, formatter) }
    val textMeasurer = rememberTextMeasurer()
    val axisStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val seriesColors = points.series.map { it.model.color }
    val unitName = formatter.unitName(metric)

    // Labels of the vertical axis determine where the chart starts
    val density = LocalDensity.current
    val tickLabels = remember(points, formatter, axisStyle, density) {
        val step = points.ticks[1] - points.ticks[0]
        points.ticks.map { textMeasurer.measure(formatter.tick(metric, it, step), axisStyle) }
    }
    val paddingStart = with(density) { tickLabels.maxOf { it.size.width }.toDp() } + 12.dp

    val haptic = LocalHapticFeedback.current
    val currentCursor by rememberUpdatedState(cursor)
    val currentOnCursorChange by rememberUpdatedState(onCursorChange)
    val chartDescription = stringResource(R.string.compare_chart_description)

    // Time always goes from left to right
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(height)
                .semantics { contentDescription = chartDescription }
                .pointerInput(range, paddingStart) {
                    val start = paddingStart.toPx()
                    val step = (size.width - start - PaddingEnd.toPx()) / (range.count() - 1).coerceAtLeast(1)

                    fun moveTo(x: Float) {
                        val index = range.first + ((x - start) / step).roundToInt().coerceIn(0, range.count() - 1)
                        if (index != currentCursor()) {
                            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            currentOnCursorChange(index)
                        }
                    }

                    awaitEachGesture {
                        val down = awaitFirstDown()
                        // Lets the page scroll vertically
                        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                        if (drag != null) {
                            moveTo(drag.position.x)
                            horizontalDrag(drag.id) {
                                if (it.positionChange() != Offset.Zero) it.consume()
                                moveTo(it.position.x)
                            }
                        } else if (currentEvent.changes.none { it.isConsumed || it.pressed }) {
                            // Tap: selects an hour, or dismisses the cursor
                            if (currentCursor() != null) currentOnCursorChange(null) else moveTo(down.position.x)
                        }
                    }
                }
        ) {
            val gridColor = MaterialTheme.colorScheme.outlineVariant
            val medianColor = MaterialTheme.colorScheme.onSurface
            val bandColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
            val nightColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val area = ChartArea(size, points, paddingStart.toPx(), density = this)
                        val lines = points.series.map { area.linePath(it.values) }
                        val median = area.linePath(points.medians)
                        val band = area.bandPath(points.envelopes)
                        val hours = area.hourLabels(points.times) {
                            textMeasurer.measure(formatter.hour(it), axisStyle)
                        }
                        val unit = unitName?.let { textMeasurer.measure(it, axisStyle) }
                        val lineStroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        val medianStroke = Stroke(
                            width = 2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                        )
                        onDrawBehind {
                            ChartMath.segments(points.nights.map { isNight -> isNight.takeIf { it } }).forEach {
                                val left = area.x(it.first)
                                drawRect(
                                    color = nightColor,
                                    topLeft = Offset(left, area.top),
                                    size = Size(area.x(minOf(it.last + 1, points.times.size - 1)) - left, area.height)
                                )
                            }
                            points.ticks.forEachIndexed { index, tick ->
                                val y = area.y(tick)
                                drawLine(gridColor, Offset(area.left, y), Offset(area.right, y), 1.dp.toPx())
                                val label = tickLabels[index]
                                drawText(
                                    textLayoutResult = label,
                                    topLeft = Offset(
                                        area.left - 6.dp.toPx() - label.size.width,
                                        y - label.size.height / 2
                                    )
                                )
                            }
                            unit?.let {
                                drawText(it, topLeft = Offset(area.right - it.size.width, area.top + 2.dp.toPx()))
                            }
                            hours.forEach { (index, label) ->
                                drawText(
                                    textLayoutResult = label,
                                    topLeft = Offset(
                                        (area.x(index) - label.size.width / 2)
                                            .coerceIn(0f, size.width - label.size.width),
                                        area.bottom + 6.dp.toPx()
                                    )
                                )
                            }
                            drawPath(band, bandColor)
                            lines.forEachIndexed { index, path ->
                                drawPath(path, seriesColors[index], style = lineStroke)
                            }
                            drawPath(median, medianColor, style = medianStroke)
                        }
                    }
            )

            val surfaceColor = MaterialTheme.colorScheme.surfaceContainer
            Canvas(modifier = Modifier.fillMaxSize()) {
                val index = cursor()?.minus(range.first)?.takeIf { it in points.times.indices } ?: return@Canvas
                val area = ChartArea(size, points, paddingStart.toPx(), density = this)
                val x = area.x(index)
                drawLine(
                    color = medianColor.copy(alpha = 0.6f),
                    start = Offset(x, area.top),
                    end = Offset(x, area.bottom),
                    strokeWidth = 1.dp.toPx()
                )
                points.series.forEachIndexed { seriesIndex, series ->
                    series.values[index]?.let {
                        val center = Offset(x, area.y(it))
                        // Keeps dots apart when they overlap
                        drawCircle(surfaceColor, radius = 6.dp.toPx(), center = center)
                        drawCircle(seriesColors[seriesIndex], radius = 4.dp.toPx(), center = center)
                    }
                }
            }

            ChartTooltip(
                data = data,
                metric = metric,
                range = range,
                formatter = formatter,
                cursor = cursor,
                modifier = Modifier.padding(start = paddingStart, end = PaddingEnd, top = PaddingTop)
            )
        }
    }
}

/**
 * Values of all models for the selected hour, highest first. It’s on the opposite side of the finger.
 */
@Composable
private fun ChartTooltip(
    data: CompareData,
    metric: CompareMetric,
    range: IntRange,
    formatter: CompareFormatter,
    cursor: () -> Int?,
    modifier: Modifier = Modifier,
) {
    val index = cursor()?.takeIf { it in range } ?: return
    val time = data.comparison.grid.timeAt(index)
    val values = data.displayedModels
        .mapNotNull { model -> data.comparison.samples[model.id]?.get(index)?.get(metric)?.let { model to it } }
        .sortedByDescending { it.second }
    val envelope = data.comparison.consensus[index][metric]

    Box(modifier = modifier.fillMaxSize()) {
        val shape = RoundedCornerShape(12.dp)
        Column(
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier
                .align(if (index - range.first >= range.count() / 2) Alignment.TopStart else Alignment.TopEnd)
                .padding(horizontal = 6.dp)
                .width(168.dp)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Text(
                text = stringResource(
                    R.string.compare_day_and_time,
                    formatter.weekday(time),
                    formatter.time(time)
                ),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            values.forEach { (model, value) ->
                TooltipRow(
                    label = model.shortName,
                    value = formatter.value(metric, value),
                    dotColor = model.color
                )
            }
            if (values.isEmpty()) {
                TooltipRow(label = stringResource(R.string.compare_no_data), value = "", dotColor = null)
            }
            if (envelope != null && envelope.count >= 2) {
                TooltipRow(
                    label = stringResource(R.string.compare_spread),
                    value = formatter.spread(metric, envelope.min, envelope.max),
                    dotColor = null,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun TooltipRow(
    label: String,
    value: String,
    dotColor: Color?,
    style: TextStyle = MaterialTheme.typography.bodySmall,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (dotColor != null) {
            ModelDot(color = dotColor, modifier = Modifier.padding(end = 6.dp))
        }
        Text(
            text = label,
            style = style,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = style,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}

/**
 * Converts points to pixels
 */
private class ChartArea(
    size: Size,
    private val points: ChartPoints,
    val left: Float,
    density: Density,
) {
    val top = with(density) { PaddingTop.toPx() }
    val right = size.width - with(density) { PaddingEnd.toPx() }
    val bottom = size.height - with(density) { PaddingBottom.toPx() }
    val height = bottom - top
    private val labelSpacing = with(density) { 14.dp.toPx() }
    private val step = (right - left) / (points.times.size - 1).coerceAtLeast(1)
    private val min = points.ticks.first()
    private val max = points.ticks.last()

    fun x(index: Int): Float = left + index * step
    fun y(value: Double): Float = bottom - ((value - min) / (max - min) * height).toFloat()

    fun linePath(values: List<Double?>): Path = Path().apply {
        ChartMath.segments(values).forEach { segment ->
            addCurve(segment, values.subList(segment.first, segment.last + 1).filterNotNull())
        }
    }

    fun bandPath(envelopes: List<Envelope?>): Path = Path().apply {
        ChartMath.segments(envelopes).filter { it.first != it.last }.forEach { segment ->
            val segmentEnvelopes = envelopes.subList(segment.first, segment.last + 1).filterNotNull()
            addCurve(segment, segmentEnvelopes.map { it.max })
            addCurve(segment, segmentEnvelopes.map { it.min }, isReversed = true)
            close()
        }
    }

    /**
     * @param isReversed goes from the last point to the first one, continuing the current path
     */
    private fun Path.addCurve(segment: IntRange, values: List<Double>, isReversed: Boolean = false) {
        if (values.size == 1) {
            // With round caps, it’s displayed as a dot
            moveTo(x(segment.first), y(values.first()))
            lineTo(x(segment.first) + 0.1f, y(values.first()))
            return
        }
        val slopes = ChartMath.monotoneSlopes(values)
        val third = step / 3
        val indices = values.indices
        val first = if (isReversed) indices.last else indices.first
        if (isReversed) {
            lineTo(x(segment.first + first), y(values[first]))
        } else {
            moveTo(x(segment.first + first), y(values[first]))
        }
        for (i in 0 until values.size - 1) {
            val from = if (isReversed) first - i else i
            val direction = if (isReversed) -1 else 1
            val to = from + direction
            cubicTo(
                x(segment.first + from) + direction * third,
                y(values[from] + direction * slopes[from] / 3),
                x(segment.first + to) - direction * third,
                y(values[to] - direction * slopes[to] / 3),
                x(segment.first + to),
                y(values[to])
            )
        }
    }

    /**
     * As many labels as possible, without overlaps
     */
    fun hourLabels(times: List<Long>, measure: (Long) -> TextLayoutResult): List<Pair<Int, TextLayoutResult>> {
        val widest = times.maxOf { measure(it).size.width }
        val interval = listOf(1, 2, 3, 4, 6, 8, 12, 24).firstOrNull { it * step >= widest + labelSpacing } ?: 24
        return times.indices.step(interval).map { it to measure(times[it]) }
    }
}

@Composable
internal fun ModelDot(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 8.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        drawCircle(color)
    }
}
