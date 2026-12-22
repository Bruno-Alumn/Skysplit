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

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.Envelope
import org.breezyweather.ui.compare.ChartMath
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.rainColor
import org.breezyweather.ui.theme.compose.TABULAR_NUMBERS
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val PaddingTop = 12.dp
private val PaddingEnd = 20.dp
private val HourLabelsHeight = 24.dp

/**
 * Arrows between the chart and hours, when the direction of the wind is known
 */
private val WindStripHeight = 18.dp
private val RainBarsMaxHeight = 44.dp
private val CalloutWidth = 168.dp
private val CalloutGap = 10.dp

/**
 * Fast enough to stay under the finger, without jumping from an hour to another
 */
private val ScrubSpring = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 2500f)
private val SideSpring = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow
)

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
    /**
     * Median of the gusts of all models. Only with wind.
     */
    val gusts: List<Double?> = emptyList(),
    /**
     * Where the wind comes from according to models, in degrees. Only with wind.
     */
    val windDirections: List<Double?> = emptyList(),
    /**
     * Rain during the hour which starts at each point, to see when it falls without leaving temperatures
     */
    val rain: List<RainBar?> = emptyList(),
) {
    class Series(
        val model: CompareModel,
        val values: List<Double?>,
        val windDirections: List<Double?>? = null,
    ) {
        val slopes: DoubleArray by lazy(LazyThreadSafetyMode.NONE) { ChartMath.slopes(values) }
    }

    /**
     * Heights from 0 to 1, see [ChartMath.rainBarFraction]
     *
     * @param consensus median of models
     * @param highest model which forecasts the most
     */
    class RainBar(
        val consensus: Float,
        val highest: Float,
    )

    val isEmpty: Boolean
        get() = series.all { series -> series.values.all { it == null } }

    val hasGusts: Boolean = gusts.any { it != null }
    val hasWindDirections: Boolean = windDirections.any { it != null }
    val hasRain: Boolean = rain.any { it != null }

    companion object {
        /**
         * @param showRain whether rain is displayed below temperatures
         */
        fun create(
            data: CompareData,
            metric: CompareMetric,
            range: IntRange,
            formatter: CompareFormatter,
            showRain: Boolean = false,
        ): ChartPoints {
            val isWind = metric == CompareMetric.WIND
            val consensus = data.comparison.consensus
            val series = data.displayedModels.map { model ->
                val samples = data.comparison.samples.getValue(model.id)
                Series(
                    model = model,
                    values = range.map { samples[it]?.get(metric)?.let { value -> formatter.convert(metric, value) } },
                    windDirections = if (isWind) range.map { samples[it]?.windDirection } else null
                )
            }
            // Only meaningful if there is something to compare
            val envelopes = range.map { index ->
                consensus[index][metric]?.takeIf { it.count >= 2 }?.let {
                    Envelope(
                        median = formatter.convert(metric, it.median),
                        min = formatter.convert(metric, it.min),
                        max = formatter.convert(metric, it.max),
                        count = it.count
                    )
                }
            }
            val gusts = if (isWind) {
                range.map { index -> consensus[index].windGusts?.let { formatter.convert(metric, it.median) } }
            } else {
                emptyList()
            }
            val values = series.flatMap { it.values }.filterNotNull() + gusts.filterNotNull()
            return ChartPoints(
                times = range.map { data.comparison.grid.timeAt(it) },
                series = series,
                envelopes = envelopes,
                medians = envelopes.map { it?.median },
                nights = range.map { !data.daylight[it] },
                ticks = getTicks(values, metric, formatter),
                gusts = gusts,
                windDirections = if (isWind) range.map { consensus[it].windDirection } else emptyList(),
                rain = if (showRain && metric == CompareMetric.TEMPERATURE) {
                    getRain(range.map { consensus[it][CompareMetric.PRECIPITATION] })
                } else {
                    emptyList()
                }
            )
        }

        /**
         * @param envelopes in mm, for each hour
         */
        fun getRain(envelopes: List<Envelope?>): List<RainBar?> {
            val peak = envelopes.maxOfOrNull { it?.max ?: 0.0 } ?: 0.0
            return envelopes.map { envelope ->
                envelope?.takeIf { it.max >= ChartMath.MIN_RAIN_AMOUNT }?.let {
                    RainBar(
                        consensus = ChartMath.rainBarFraction(it.median, peak),
                        highest = ChartMath.rainBarFraction(it.max, peak)
                    )
                }
            }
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
 * Where the cursor and its callout are drawn. They follow the selected hour instead of jumping to it, and they are only
 * read when drawing and placing, so that nothing is composed again while they move.
 */
@Stable
private class ScrubState {
    /**
     * In hours from the beginning of the chart
     */
    val position = Animatable(0f)

    /**
     * 0 when the callout is after the cursor, 1 when it’s before
     */
    val side = Animatable(0f)
    val alpha = Animatable(0f)

    /**
     * Hour being displayed, which is still the last one while the cursor fades out
     */
    var index by mutableStateOf<Int?>(null)
        private set

    /**
     * Width of the chart, in pixels
     */
    var width by mutableIntStateOf(0)
    private var currentSide: ChartMath.Side? = null

    /**
     * @param getSide side of the callout, given the one it’s currently on
     */
    suspend fun moveTo(index: Int, getSide: (current: ChartMath.Side?) -> ChartMath.Side) {
        val isAppearing = this.index == null || alpha.value == 0f
        val newSide = getSide(currentSide.takeUnless { isAppearing })
        val sideTarget = if (newSide == ChartMath.Side.START) 1f else 0f
        currentSide = newSide
        this.index = index
        if (isAppearing) {
            position.snapTo(index.toFloat())
            side.snapTo(sideTarget)
        }
        coroutineScope {
            launch { alpha.animateTo(1f, tween(durationMillis = 90)) }
            launch { position.animateTo(index.toFloat(), ScrubSpring) }
            launch { side.animateTo(sideTarget, SideSpring) }
        }
    }

    suspend fun hide() {
        alpha.animateTo(0f, tween(durationMillis = 140))
        index = null
        currentSide = null
    }
}

/**
 * One line by model, with the range between them and their median
 *
 * @param range hours of the grid to display
 * @param cursor index of the selected hour in the grid. It’s only read when drawing the cursor and its callout, so that
 * the rest of the chart is not drawn again when it moves.
 * @param showRain displays what models agree on about rain below temperatures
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
    showRain: Boolean = true,
) {
    val points = remember(data, metric, range, formatter, showRain) {
        ChartPoints.create(data, metric, range, formatter, showRain)
    }
    val textMeasurer = rememberTextMeasurer()
    // Digits have the same width, so that values don’t move while the cursor does
    val axisStyle = MaterialTheme.typography.labelSmall.copy(
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontFeatureSettings = TABULAR_NUMBERS
    )
    val seriesColors = points.series.map { it.model.color }
    val unitName = formatter.unitName(metric)
    val gustsName = stringResource(R.string.wind_gusts_short)
    val rainName = stringResource(R.string.compare_metric_rain)

    // Labels of the vertical axis determine where the chart starts
    val density = LocalDensity.current
    val tickLabels = remember(points, formatter, axisStyle, density) {
        val step = points.ticks[1] - points.ticks[0]
        points.ticks.map { textMeasurer.measure(formatter.tick(metric, it, step), axisStyle) }
    }
    val paddingStart = with(density) { tickLabels.maxOf { it.size.width }.toDp() } + 12.dp
    val paddingBottom = if (points.hasWindDirections) HourLabelsHeight + WindStripHeight else HourLabelsHeight

    val haptic = LocalHapticFeedback.current
    val currentCursor by rememberUpdatedState(cursor)
    val currentOnCursorChange by rememberUpdatedState(onCursorChange)
    val chartDescription = stringResource(R.string.compare_chart_description)

    // Another day has other hours: there is nothing to follow
    val scrub = remember(range) { ScrubState() }
    LaunchedEffect(scrub, paddingStart, density) {
        snapshotFlow { currentCursor()?.minus(range.first)?.takeIf { it in 0 until range.count() } to scrub.width }
            .collectLatest { (index, width) ->
                when {
                    index == null -> scrub.hide()
                    // Waits for the chart to be measured
                    width > 0 -> with(density) {
                        val start = paddingStart.toPx()
                        val anchor = start + index * hourStep(width.toFloat(), start, range.count())
                        scrub.moveTo(index) { currentSide ->
                            ChartMath.calloutSide(
                                anchor = anchor,
                                width = calloutWidth(width),
                                gap = CalloutGap.toPx(),
                                start = 0f,
                                end = width.toFloat(),
                                current = currentSide
                            )
                        }
                    }
                }
            }
    }

    // Time always goes from left to right
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(height)
                .semantics { contentDescription = chartDescription }
                .onSizeChanged { scrub.width = it.width }
                .pointerInput(range, paddingStart) {
                    val start = paddingStart.toPx()
                    val step = hourStep(size.width.toFloat(), start, range.count())

                    fun moveTo(x: Float) {
                        val index = range.first + ((x - start) / step).roundToInt().coerceIn(0, range.count() - 1)
                        if (index != currentCursor()) {
                            // One tick each time the cursor goes through an hour
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
            val secondaryColor = MaterialTheme.colorScheme.onSurfaceVariant
            val bandColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
            val nightColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
            val rain = rainColor
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val area = ChartArea(size, points, paddingStart.toPx(), paddingBottom.toPx(), density = this)
                        val lines = points.series.map { area.linePath(it.values) }
                        val median = area.linePath(points.medians)
                        val band = area.bandPath(points.envelopes)
                        val gusts = area.linePath(points.gusts)
                        val rainHeight = min(RainBarsMaxHeight.toPx(), area.height * 0.3f)
                        val consensusRain = area.barsPath(points.rain.map { it?.consensus }, rainHeight)
                        val highestRain = area.barsPath(points.rain.map { it?.highest }, rainHeight)
                        val hours = area.hourLabels(points.times) {
                            textMeasurer.measure(formatter.hour(it), axisStyle)
                        }
                        val unit = unitName?.let { textMeasurer.measure(it, axisStyle) }
                        // What is displayed along with models, when there is something to display
                        val gustsLegend = if (points.hasGusts) textMeasurer.measure(gustsName, axisStyle) else null
                        val rainLegend = if (points.hasRain) textMeasurer.measure(rainName, axisStyle) else null
                        val arrow = arrowPath(9.dp.toPx())
                        val arrowInterval = ChartMath.labelInterval(area.step, 9.dp.toPx(), 7.dp.toPx())
                        val lineStroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        val medianStroke = Stroke(
                            width = 2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                        )
                        // Dots, to tell it apart from the median
                        val gustsStroke = Stroke(
                            width = 1.5.dp.toPx(),
                            cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.5.dp.toPx(), 4.dp.toPx()))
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
                            // What the wettest model forecasts is lighter than what models agree on
                            drawPath(highestRain, rain.copy(alpha = 0.16f))
                            drawPath(consensusRain, rain.copy(alpha = 0.42f))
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
                                        area.hourLabelLeft(index, label),
                                        area.labelsTop
                                    )
                                )
                            }
                            for (index in points.windDirections.indices step arrowInterval) {
                                val direction = points.windDirections[index] ?: continue
                                drawArrow(
                                    path = arrow,
                                    center = Offset(area.x(index), area.windStripCenter),
                                    direction = direction,
                                    color = secondaryColor.copy(alpha = 0.7f)
                                )
                            }
                            drawPath(band, bandColor)
                            lines.forEachIndexed { index, path ->
                                drawPath(path, seriesColors[index], style = lineStroke)
                            }
                            drawPath(median, medianColor, style = medianStroke)
                            gustsLegend?.let {
                                // Lines of all models would hide those of wind: only their median is displayed
                                drawPath(gusts, secondaryColor, style = gustsStroke)
                                val legendY = area.top + 2.dp.toPx() + it.size.height / 2
                                drawLine(
                                    color = secondaryColor,
                                    start = Offset(area.left + 8.dp.toPx(), legendY),
                                    end = Offset(area.left + 22.dp.toPx(), legendY),
                                    strokeWidth = gustsStroke.width,
                                    cap = StrokeCap.Round,
                                    pathEffect = gustsStroke.pathEffect
                                )
                                drawText(it, topLeft = Offset(area.left + 27.dp.toPx(), area.top + 2.dp.toPx()))
                            }
                            rainLegend?.let {
                                val swatch = 8.dp.toPx()
                                val legendTop = area.top + 2.dp.toPx()
                                drawRoundRect(
                                    color = rain.copy(alpha = 0.58f),
                                    topLeft = Offset(
                                        area.left + 8.dp.toPx(),
                                        legendTop + (it.size.height - swatch) / 2
                                    ),
                                    size = Size(swatch, swatch),
                                    cornerRadius = CornerRadius(2.dp.toPx())
                                )
                                drawText(it, topLeft = Offset(area.left + 21.dp.toPx(), legendTop))
                            }
                        }
                    }
            )

            val surfaceColor = MaterialTheme.colorScheme.surfaceContainer
            val pillColor = MaterialTheme.colorScheme.inverseSurface
            val pillStyle = MaterialTheme.typography.labelSmall.copy(
                color = MaterialTheme.colorScheme.inverseOnSurface,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = TABULAR_NUMBERS
            )
            // Measured when they are displayed for the first time
            val pillLabels = remember(points, formatter, pillStyle, density) {
                arrayOfNulls<TextLayoutResult>(points.times.size)
            }
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = scrub.alpha.value }
                    .drawWithCache {
                        val area = ChartArea(size, points, paddingStart.toPx(), paddingBottom.toPx(), density = this)
                        val hours = area.hourLabels(points.times) {
                            textMeasurer.measure(formatter.hour(it), pillStyle)
                        }
                        val arrow = arrowPath(12.dp.toPx())
                        val arrowOutline = Stroke(3.dp.toPx(), join = StrokeJoin.Round)
                        onDrawBehind {
                            val index = scrub.index?.takeIf { it in points.times.indices } ?: return@onDrawBehind
                            val position = scrub.position.value
                            val x = area.x(position)
                            drawLine(
                                color = medianColor.copy(alpha = 0.7f),
                                start = Offset(x, area.top),
                                end = Offset(x, area.bottom),
                                strokeWidth = 1.dp.toPx()
                            )
                            points.series.forEachIndexed { seriesIndex, series ->
                                // Stays on the line between two hours
                                val value = ChartMath.valueAt(series.values, series.slopes, position)
                                    ?: return@forEachIndexed
                                val center = Offset(x, area.y(value))
                                val direction = series.windDirections?.get(index)
                                if (direction != null) {
                                    drawArrow(arrow, center, direction, surfaceColor, arrowOutline)
                                    drawArrow(arrow, center, direction, seriesColors[seriesIndex])
                                } else {
                                    // Keeps dots apart when they overlap
                                    drawCircle(surfaceColor, radius = 6.dp.toPx(), center = center)
                                    drawCircle(seriesColors[seriesIndex], radius = 4.dp.toPx(), center = center)
                                }
                            }
                            points.windDirections.getOrNull(index)?.let { direction ->
                                val center = Offset(x, area.windStripCenter)
                                // Hides arrows of other hours
                                drawCircle(surfaceColor, radius = 8.5.dp.toPx(), center = center)
                                drawArrow(arrow, center, direction, medianColor)
                            }

                            val label = pillLabels[index]
                                ?: textMeasurer.measure(formatter.hour(points.times[index]), pillStyle)
                                    .also { pillLabels[index] = it }
                            val pillSize = Size(label.size.width + 14.dp.toPx(), label.size.height + 4.dp.toPx())
                            val pillLeft = (x - pillSize.width / 2).coerceIn(0f, max(0f, size.width - pillSize.width))
                            val pillTop = area.labelsTop - 2.dp.toPx()
                            // Hides hours that would only be partly covered
                            hours.forEach { (hourIndex, hour) ->
                                val left = area.hourLabelLeft(hourIndex, hour)
                                val right = left + hour.size.width
                                if (right > pillLeft - 2.dp.toPx() && left < pillLeft + pillSize.width + 2.dp.toPx()) {
                                    drawRect(
                                        color = surfaceColor,
                                        topLeft = Offset(left - 1.dp.toPx(), pillTop),
                                        size = Size(hour.size.width + 2.dp.toPx(), pillSize.height)
                                    )
                                }
                            }
                            drawRoundRect(
                                color = pillColor,
                                topLeft = Offset(pillLeft, pillTop),
                                size = pillSize,
                                cornerRadius = CornerRadius(pillSize.height / 2)
                            )
                            drawText(label, topLeft = Offset(pillLeft + 7.dp.toPx(), pillTop + 2.dp.toPx()))
                        }
                    }
            )

            ChartCallout(
                data = data,
                metric = metric,
                range = range,
                formatter = formatter,
                points = points,
                scrub = scrub,
                paddingStart = paddingStart
            )
        }
    }
}

/**
 * Distance between two hours
 *
 * @param start where the first hour is
 */
private fun Density.hourStep(width: Float, start: Float, count: Int): Float {
    return (width - start - PaddingEnd.toPx()) / (count - 1).coerceAtLeast(1)
}

/**
 * Names can be truncated: larger fonts only need a bit more room for values
 */
private fun Density.calloutWidth(chartWidth: Int): Float {
    return ChartMath.calloutWidth(
        preferred = CalloutWidth.toPx() * fontScale.coerceIn(1f, 1.3f),
        available = chartWidth.toFloat(),
        gap = CalloutGap.toPx()
    )
}

/**
 * @param size of the arrow, which points up and is centered on the origin
 */
private fun arrowPath(size: Float): Path = Path().apply {
    moveTo(0f, -size * 0.52f)
    lineTo(size * 0.4f, size * 0.48f)
    lineTo(0f, size * 0.22f)
    lineTo(-size * 0.4f, size * 0.48f)
    close()
}

/**
 * @param path see [arrowPath]
 * @param direction where the wind comes from, in degrees
 * @param outline separates the arrow from what is behind it. Filled if null.
 */
private fun DrawScope.drawArrow(path: Path, center: Offset, direction: Double, color: Color, outline: Stroke? = null) {
    withTransform({
        translate(center.x, center.y)
        rotate(ChartMath.windArrowRotation(direction), pivot = Offset.Zero)
    }) {
        if (outline != null) drawPath(path, color, style = outline) else drawPath(path, color)
    }
}

/**
 * Values of all models for the selected hour, highest first. It’s beside the cursor, on the side where there is room.
 */
@Composable
private fun ChartCallout(
    data: CompareData,
    metric: CompareMetric,
    range: IntRange,
    formatter: CompareFormatter,
    points: ChartPoints,
    scrub: ScrubState,
    paddingStart: Dp,
) {
    val hour = scrub.index?.takeIf { it in points.times.indices } ?: return
    Layout(
        content = { CalloutContent(data, metric, range.first + hour, formatter, points) },
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = scrub.alpha.value }
    ) { measurables, constraints ->
        val width = calloutWidth(constraints.maxWidth).roundToInt()
        val callout = measurables.first().measure(
            Constraints(minWidth = width, maxWidth = width, maxHeight = constraints.maxHeight)
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            // Only placed again while it moves
            val start = paddingStart.toPx()
            val step = hourStep(constraints.maxWidth.toFloat(), start, points.times.size)
            val anchor = start + scrub.position.value * step
            val end = constraints.maxWidth.toFloat()
            val gap = CalloutGap.toPx()
            val atEnd = ChartMath.calloutOffset(anchor, width.toFloat(), gap, 0f, end, ChartMath.Side.END)
            val atStart = ChartMath.calloutOffset(anchor, width.toFloat(), gap, 0f, end, ChartMath.Side.START)
            // Goes from one side to the other instead of jumping
            callout.place(
                x = (atEnd + (atStart - atEnd) * scrub.side.value).roundToInt(),
                y = PaddingTop.roundToPx()
            )
        }
    }
}

/**
 * @param index of the hour in the grid
 */
@Composable
private fun CalloutContent(
    data: CompareData,
    metric: CompareMetric,
    index: Int,
    formatter: CompareFormatter,
    points: ChartPoints,
) {
    val time = data.comparison.grid.timeAt(index)
    val values = data.displayedModels
        .mapNotNull { model -> data.comparison.samples[model.id]?.get(index)?.let { model to it } }
        .mapNotNull { (model, sample) -> sample[metric]?.let { Triple(model, it, sample.windDirection) } }
        .sortedByDescending { it.second }
    val consensus = data.comparison.consensus[index]
    val envelope = consensus[metric]
    val arrow = painterResource(R.drawable.ic_arrow_upward_alt)
    val shape = RoundedCornerShape(14.dp)

    Column(
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .clip(shape)
            // Black with a hairline in dark theme, like cards
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f))
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), shape)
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
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
        values.forEach { (model, value, windDirection) ->
            CalloutRow(
                label = model.shortName,
                value = formatter.value(metric, value),
                marker = { ModelDot(color = model.color) },
                icon = if (metric == CompareMetric.WIND && windDirection != null) {
                    {
                        Icon(
                            painter = arrow,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .size(13.dp)
                                .graphicsLayer { rotationZ = ChartMath.windArrowRotation(windDirection) }
                        )
                    }
                } else {
                    null
                }
            )
        }
        if (values.isEmpty()) {
            CalloutRow(label = stringResource(R.string.compare_no_data), value = "")
        }

        val hasSpread = envelope != null && envelope.count >= 2
        if (points.hasGusts || points.hasRain || hasSpread) {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(vertical = 1.dp)
            )
        }
        // Always there when the chart displays them, so that the callout keeps its height when it moves
        if (points.hasGusts) {
            val color = MaterialTheme.colorScheme.onSurfaceVariant
            CalloutRow(
                label = stringResource(R.string.wind_gusts_short),
                value = consensus.windGusts?.let { formatter.measure(CompareMetric.WIND, it.median) } ?: NO_VALUE,
                marker = {
                    Canvas(modifier = Modifier.size(8.dp)) {
                        listOf(0.15f, 0.5f, 0.85f).forEach {
                            drawCircle(color, radius = 0.9.dp.toPx(), center = Offset(size.width * it, center.y))
                        }
                    }
                }
            )
        }
        if (points.hasRain) {
            val color = rainColor
            CalloutRow(
                label = stringResource(R.string.compare_metric_rain),
                value = consensus[CompareMetric.PRECIPITATION]
                    ?.let { formatter.range(CompareMetric.PRECIPITATION, it.min, it.max) }
                    ?: NO_VALUE,
                marker = {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(color.copy(alpha = 0.58f))
                    )
                }
            )
        }
        if (envelope != null && hasSpread) {
            CalloutRow(
                label = stringResource(R.string.compare_spread),
                value = formatter.spread(metric, envelope.min, envelope.max),
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}

private const val NO_VALUE = "–"

/**
 * @param marker what the value is about. Its place is kept when there is none, so that labels are aligned.
 * @param icon displayed before the value
 */
@Composable
private fun CalloutRow(
    label: String,
    value: String,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    marker: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(end = 6.dp).size(8.dp)) {
            marker?.invoke()
        }
        Text(
            text = label,
            style = style,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(start = 8.dp)
        ) {
            icon?.invoke()
            Text(
                text = value,
                style = style.copy(fontFeatureSettings = TABULAR_NUMBERS),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
    }
}

/**
 * Adds a smooth curve which goes through all values, see [ChartMath.monotoneSlopes]
 *
 * @param x position of each value, which are evenly spaced
 * @param isReversed goes from the last point to the first one, continuing the current path
 */
internal fun Path.addCurve(
    values: List<Double>,
    x: (Int) -> Float,
    y: (Double) -> Float,
    isReversed: Boolean = false,
) {
    if (values.isEmpty()) return
    if (values.size == 1) {
        // With round caps, it’s displayed as a dot
        moveTo(x(0), y(values.first()))
        lineTo(x(0) + 0.1f, y(values.first()))
        return
    }
    val slopes = ChartMath.monotoneSlopes(values)
    val third = (x(1) - x(0)) / 3
    val first = if (isReversed) values.lastIndex else 0
    if (isReversed) {
        lineTo(x(first), y(values[first]))
    } else {
        moveTo(x(first), y(values[first]))
    }
    for (i in 0 until values.size - 1) {
        val from = if (isReversed) first - i else i
        val direction = if (isReversed) -1 else 1
        val to = from + direction
        cubicTo(
            x(from) + direction * third,
            y(values[from] + direction * slopes[from] / 3),
            x(to) - direction * third,
            y(values[to] - direction * slopes[to] / 3),
            x(to),
            y(values[to])
        )
    }
}

/**
 * One curve for each run of consecutive values
 */
internal fun linePath(values: List<Double?>, x: (Int) -> Float, y: (Double) -> Float): Path = Path().apply {
    ChartMath.segments(values).forEach { segment ->
        addCurve(
            values = values.subList(segment.first, segment.last + 1).filterNotNull(),
            x = { x(segment.first + it) },
            y = y
        )
    }
}

/**
 * Area between the lowest and the highest values
 */
internal fun bandPath(envelopes: List<Envelope?>, x: (Int) -> Float, y: (Double) -> Float): Path = Path().apply {
    ChartMath.segments(envelopes).filter { it.first != it.last }.forEach { segment ->
        val segmentEnvelopes = envelopes.subList(segment.first, segment.last + 1).filterNotNull()
        val segmentX = { index: Int -> x(segment.first + index) }
        addCurve(segmentEnvelopes.map { it.max }, segmentX, y)
        addCurve(segmentEnvelopes.map { it.min }, segmentX, y, isReversed = true)
        close()
    }
}

/**
 * Bars from the bottom, for what happens during the hour which starts at each point
 *
 * @param fractions heights from 0 to 1
 * @param x position of each hour
 * @param maxHeight height of the highest bar
 */
internal fun barsPath(
    fractions: List<Float?>,
    x: (Int) -> Float,
    bottom: Float,
    maxHeight: Float,
    density: Density,
): Path = Path().apply {
    if (fractions.size < 2) return@apply
    val step = x(1) - x(0)
    val spacing = with(density) { (step * 0.12f).coerceAtMost(1.5.dp.toPx()) }
    val radius = with(density) { CornerRadius(min(1.5.dp.toPx(), step / 4)) }
    // The last point is where the chart ends
    for (index in 0 until fractions.size - 1) {
        val height = (fractions[index] ?: continue) * maxHeight
        if (height <= 0f) continue
        addRoundRect(
            RoundRect(
                rect = Rect(x(index) + spacing, bottom - height, x(index + 1) - spacing, bottom),
                topLeft = radius,
                topRight = radius
            )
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
    paddingBottom: Float,
    private val density: Density,
) {
    val top = with(density) { PaddingTop.toPx() }
    val right = size.width - with(density) { PaddingEnd.toPx() }
    val bottom = size.height - paddingBottom
    val height = bottom - top
    val step = (right - left) / (points.times.size - 1).coerceAtLeast(1)

    /**
     * Arrows are between the chart and hours
     */
    val windStripCenter = bottom + with(density) { WindStripHeight.toPx() / 2 + 2.dp.toPx() }
    val labelsTop = size.height - with(density) { HourLabelsHeight.toPx() - 6.dp.toPx() }
    private val labelsRight = size.width - with(density) { 8.dp.toPx() }
    private val labelSpacing = with(density) { 14.dp.toPx() }
    private val min = points.ticks.first()
    private val max = points.ticks.last()

    fun x(index: Int): Float = left + index * step
    fun x(position: Float): Float = left + position * step
    fun y(value: Double): Float = bottom - ((value - min) / (max - min) * height).toFloat()

    fun linePath(values: List<Double?>): Path = linePath(values, { x(it) }, { y(it) })

    fun bandPath(envelopes: List<Envelope?>): Path = bandPath(envelopes, { x(it) }, { y(it) })

    fun barsPath(fractions: List<Float?>, maxHeight: Float): Path {
        return barsPath(fractions, { x(it) }, bottom, maxHeight, density)
    }

    /**
     * As many labels as possible, without overlaps
     */
    fun hourLabels(times: List<Long>, measure: (Long) -> TextLayoutResult): List<Pair<Int, TextLayoutResult>> {
        val widest = times.maxOf { measure(it).size.width }
        val interval = ChartMath.labelInterval(step, widest.toFloat(), labelSpacing)
        return times.indices.step(interval).map { it to measure(times[it]) }
    }

    /**
     * Centered on its hour, unless it would touch the border of the card
     */
    fun hourLabelLeft(index: Int, label: TextLayoutResult): Float {
        return (x(index) - label.size.width / 2).coerceIn(0f, max(0f, labelsRight - label.size.width))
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
