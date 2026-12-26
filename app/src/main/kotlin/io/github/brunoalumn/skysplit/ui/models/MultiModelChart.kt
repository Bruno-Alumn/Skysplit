package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

internal const val CHART_TIME_GAP_MILLIS = 90L * 60L * 1000L

internal fun isChartTimeGap(prevEpochMillis: Long, currEpochMillis: Long): Boolean =
    currEpochMillis <= prevEpochMillis || (currEpochMillis - prevEpochMillis) > CHART_TIME_GAP_MILLIS

internal fun chartPlotLeftPx(yAxisWidthPx: Float, canvasWidthPx: Float): Float =
    yAxisWidthPx.coerceAtMost(canvasWidthPx * 0.45f)

internal fun chartXForIndex(index: Int, count: Int, plotLeft: Float, plotWidth: Float): Float {
    if (count <= 1) return plotLeft + plotWidth * 0.5f
    val clamped = index.coerceIn(0, count - 1)
    return plotLeft + plotWidth * (clamped / (count - 1).toFloat())
}

internal fun chartScrubIndexForX(xPx: Float, plotLeft: Float, plotRight: Float, count: Int): Int? {
    if (count <= 0 || !xPx.isFinite()) return null
    if (count == 1) return 0
    val plotWidth = (plotRight - plotLeft).coerceAtLeast(1f)
    val fraction = ((xPx - plotLeft) / plotWidth).coerceIn(0f, 1f)
    return (fraction * (count - 1)).roundToInt().coerceIn(0, count - 1)
}

internal fun formatChartTick(value: Double, decimals: Int, locale: Locale = Locale.getDefault()): String {
    if (!value.isFinite()) return "--"
    val safe = if (abs(value) < 1e-6) 0.0 else value
    return Formatters.formatNumber(safe, decimals.coerceIn(0, 2), locale)
}

/**
 * Splits a chart value series into contiguous finite runs, breaking cleanly across both missing
 * (`NaN`/`Infinity`) samples and multi-hour timestamp gaps (`> 90 min`).
 */
internal fun segmentChartSeries(values: DoubleArray, epochMillis: LongArray): List<IntRange> {
    val n = minOf(values.size, epochMillis.size)
    if (n == 0) return emptyList()
    val runs = ArrayList<IntRange>(4)
    var runStart = -1
    for (i in 0 until n) {
        val valid = values[i].isFinite()
        val gap = runStart >= 0 && i > 0 && isChartTimeGap(epochMillis[i - 1], epochMillis[i])
        if (!valid) {
            if (runStart >= 0) {
                runs.add(runStart until i)
                runStart = -1
            }
        } else if (gap) {
            runs.add(runStart until i)
            runStart = i
        } else if (runStart < 0) {
            runStart = i
        }
    }
    if (runStart >= 0) {
        runs.add(runStart until n)
    }
    return runs
}

internal class ChartScale(
    val lower: Double,
    val upper: Double,
    val ticks: List<Double>,
    val decimals: Int,
)

private val NICE_LADDER = doubleArrayOf(1.0, 2.0, 2.5, 5.0, 10.0)

private fun nextNiceStep(step: Double): Double {
    val mag = 10.0.pow(floor(log10(step.coerceAtLeast(1e-6))))
    val norm = step / mag
    for (candidate in NICE_LADDER) {
        if (candidate > norm + 1e-6) return candidate * mag
    }
    return 10.0 * mag
}

internal fun computeChartScale(
    values: List<Double>,
    metric: MetricKind,
    precipUnit: PrecipUnit = PrecipUnit.MM,
): ChartScale {
    val finite = values.filter { it.isFinite() }
    if (finite.isEmpty()) {
        return when (metric) {
            MetricKind.CLOUDS, MetricKind.HUMIDITY -> ChartScale(0.0, 100.0, listOf(0.0, 25.0, 50.0, 75.0, 100.0), 0)
            MetricKind.RAIN -> if (precipUnit == PrecipUnit.INCHES) {
                ChartScale(0.0, 0.1, listOf(0.0, 0.05, 0.1), 2)
            } else {
                ChartScale(0.0, 2.0, listOf(0.0, 1.0, 2.0), 0)
            }
            else -> ChartScale(0.0, 10.0, listOf(0.0, 5.0, 10.0), 0)
        }
    }
    var lo = finite.min()
    var hi = finite.max()
    when (metric) {
        MetricKind.CLOUDS, MetricKind.HUMIDITY -> {
            return ChartScale(0.0, 100.0, listOf(0.0, 25.0, 50.0, 75.0, 100.0), 0)
        }
        MetricKind.RAIN -> {
            lo = 0.0
            val minCeiling = if (precipUnit == PrecipUnit.INCHES) 0.1 else 1.0
            hi = maxOf(hi.coerceAtLeast(0.0) * 1.15, minCeiling)
        }
        MetricKind.WIND -> {
            lo = 0.0
            hi = maxOf(hi.coerceAtLeast(0.0) * 1.12, 5.0)
        }
        MetricKind.TEMP -> {
            val pad = maxOf((hi - lo) * 0.14, 1.5)
            lo -= pad
            hi += pad
        }
    }
    val rawSpan = (hi - lo).coerceAtLeast(1e-3)
    val roughStep = rawSpan / 5.0
    val mag = 10.0.pow(floor(log10(roughStep)))
    val norm = roughStep / mag
    val niceNorm = NICE_LADDER.firstOrNull { norm <= it + 1e-9 } ?: 10.0
    var step = niceNorm * mag
    var niceLo = if (metric == MetricKind.RAIN || metric == MetricKind.WIND) 0.0 else floor(lo / step) * step
    var niceHi = ceil(hi / step) * step

    // Advance along the nice ladder if intervals exceed 6 so every tick up to niceHi fits cleanly.
    var bumpGuard = 0
    while (((niceHi - niceLo) / step).roundToInt() > 6 && bumpGuard < 8) {
        step = nextNiceStep(step)
        niceLo = if (metric == MetricKind.RAIN || metric == MetricKind.WIND) 0.0 else floor(lo / step) * step
        niceHi = ceil(hi / step) * step
        bumpGuard++
    }

    val cleanLo = if (abs(niceLo) < 1e-6) 0.0 else niceLo
    val cleanHi = (if (abs(niceHi) < 1e-6) 0.0 else niceHi).coerceAtLeast(cleanLo + 0.01)
    val intervals = ((cleanHi - cleanLo) / step).roundToInt().coerceIn(1, 7)
    val ticks = ArrayList<Double>(intervals + 1)
    for (i in 0..intervals) {
        val t = cleanLo + i * step
        ticks.add(if (abs(t) < 1e-6) 0.0 else t)
    }
    val decimals = when {
        abs(step - step.roundToInt()) < 1e-6 -> 0
        abs(step * 10.0 - (step * 10.0).roundToInt()) < 1e-6 -> 1
        else -> 2
    }
    return ChartScale(cleanLo, cleanHi, ticks, decimals)
}

private class PrecomputedChartData(
    val count: Int,
    val models: List<WeatherModel>,
    val modelSeries: List<DoubleArray>,
    val consensusMedian: DoubleArray,
    val envMin: DoubleArray,
    val envMax: DoubleArray,
    val envValid: BooleanArray,
    val gustMedian: DoubleArray,
    val gustMax: DoubleArray,
    val gustMedianMs: DoubleArray,
    val hasGusts: Boolean,
    val rainOverlayMm: DoubleArray,
    val maxRainMm: Double,
    val daylight: BooleanArray,
    val epochMillis: LongArray,
    val scale: ChartScale,
)

private fun buildPrecomputedChart(
    window: HourlyWindow,
    models: List<WeatherModel>,
    metric: MetricKind,
    settings: AppSettings,
): PrecomputedChartData {
    val pts = window.points
    val n = pts.size
    val median = DoubleArray(n) { Double.NaN }
    val eMin = DoubleArray(n) { Double.NaN }
    val eMax = DoubleArray(n) { Double.NaN }
    val eValid = BooleanArray(n)
    val gustMed = DoubleArray(n) { Double.NaN }
    val gustHi = DoubleArray(n) { Double.NaN }
    val gustMedMs = DoubleArray(n) { Double.NaN }
    val rainMm = DoubleArray(n)
    val daylight = BooleanArray(n)
    val epochs = LongArray(n)
    val allValues = ArrayList<Double>(n * (models.size + 3))
    var maxRain = 0.0
    var hasGusts = false

    val modelSeries = List(models.size) { DoubleArray(n) { Double.NaN } }

    for (i in 0 until n) {
        val h = pts[i]
        epochs[i] = h.epochMillis
        daylight[i] = h.isDaylight
        val r = h.precipitationMm?.median?.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        rainMm[i] = r
        if (r > maxRain) maxRain = r

        h.envelopeFor(metric)?.let { env ->
            val mVal = convertMetric(env.median, metric, settings)
            val loVal = convertMetric(env.min, metric, settings)
            val hiVal = convertMetric(env.max, metric, settings)
            if (mVal.isFinite()) {
                median[i] = mVal
                allValues.add(mVal)
            }
            if (loVal.isFinite() && hiVal.isFinite()) {
                val safeLo = minOf(loVal, hiVal)
                val safeHi = maxOf(loVal, hiVal)
                eMin[i] = safeLo
                eMax[i] = safeHi
                eValid[i] = env.count >= 2
                allValues.add(safeLo)
                allValues.add(safeHi)
            }
        }

        if (metric == MetricKind.WIND) {
            h.windGustsMs?.let { gEnv ->
                val gMedVal = convertWind(gEnv.median, settings.windUnit)
                val gMaxVal = convertWind(gEnv.max, settings.windUnit)
                if (gEnv.median.isFinite() && gMedVal.isFinite()) {
                    gustMed[i] = gMedVal.coerceAtLeast(0.0)
                    gustMedMs[i] = gEnv.median.coerceAtLeast(0.0)
                    allValues.add(gustMed[i])
                    if (gMaxVal.isFinite()) {
                        gustHi[i] = gMaxVal.coerceAtLeast(0.0)
                        if (gustHi[i] <= gustMed[i] * 1.35) {
                            allValues.add(gustHi[i])
                        }
                    }
                    val sustainedMs = h.windSpeedMs?.median?.takeIf { it.isFinite() } ?: 0.0
                    if (gustMedMs[i] > sustainedMs + 0.5) {
                        hasGusts = true
                    }
                }
            }
        }

        models.forEachIndexed { mIdx, model ->
            val raw = h.modelValues[model]?.valueFor(metric)
            if (raw != null && raw.isFinite()) {
                val c = convertMetric(raw, metric, settings)
                if (c.isFinite()) {
                    modelSeries[mIdx][i] = c
                    allValues.add(c)
                }
            }
        }
    }

    return PrecomputedChartData(
        count = n,
        models = models,
        modelSeries = modelSeries,
        consensusMedian = median,
        envMin = eMin,
        envMax = eMax,
        envValid = eValid,
        gustMedian = gustMed,
        gustMax = gustHi,
        gustMedianMs = gustMedMs,
        hasGusts = hasGusts,
        rainOverlayMm = rainMm,
        maxRainMm = maxRain,
        daylight = daylight,
        epochMillis = epochs,
        scale = computeChartScale(allValues, metric, settings.precipUnit),
    )
}

/**
 * Selected day banner shown above the chart when inspecting a single day from "Days ahead".
 */
@Composable
fun SelectedDayBanner(
    dayLabel: String,
    onBackTo48h: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(colors.ink),
            )
            Text(
                text = stringResource(R.string.inspecting_day, dayLabel),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .background(colors.wash)
                .clickable(role = Role.Button, onClick = onBackTo48h)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(R.string.back_to_48h),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.ink,
                maxLines = 1,
            )
            CloseGlyph(color = colors.softInk, size = 11.dp)
        }
    }
}

/**
 * Custom zero-churn multi-model forecast Canvas with:
 * - Bold consensus curve, thin per-model lines, subtle min–max envelope band
 * - Slim rain capsules when metric is RAIN or subtle bottom rain overlay
 * - Daylight/night shading, text-measured vertical paddings (safe up to 2x font)
 * - Gentle fade-out of hours after the scrubbed finger
 * - Tactile haptic tick on hour change
 */
@Composable
fun MultiModelChart(
    comparison: ComparisonData,
    window: HourlyWindow,
    metric: MetricKind,
    activeLocalIndex: Int?,
    onScrubIndexChange: (Int?) -> Unit,
    onScrubActiveChange: (Boolean) -> Unit,
    settings: AppSettings,
    use24Hour: Boolean,
    modifier: Modifier = Modifier,
    chartHeight: Dp = 204.dp,
    focusedModel: WeatherModel? = null,
) {
    val colors = LocalSkysplitColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val chartData = remember(window, comparison.models, metric, settings) {
        buildPrecomputedChart(window, comparison.models, metric, settings)
    }

    // Haptic tick strictly when integer scrubbed hour index changes
    LaunchedEffect(activeLocalIndex) {
        if (activeLocalIndex != null) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    // Reused Paths & Strokes — zero per-frame allocations inside Canvas draw loop
    val bandPath = remember { Path() }
    val linePath = remember { Path() }
    val diamondPath = remember { Path() }

    val gustDashStroke = remember(density) {
        with(density) {
            Stroke(
                width = 1.25.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.5.dp.toPx(), 3.5.dp.toPx())),
            )
        }
    }
    val markerStroke = remember(density) { with(density) { Stroke(width = 1.25.dp.toPx()) } }
    val modelStroke = remember(density) {
        with(density) {
            Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        }
    }
    val focusedModelStroke = remember(density) {
        with(density) {
            Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        }
    }
    val consensusStroke = focusedModelStroke
    val ringStroke = markerStroke
    val consensusDotStroke = remember(density) { with(density) { Stroke(width = 2.dp.toPx()) } }
    val scrubGustStroke = remember(density) { with(density) { Stroke(width = 1.75.dp.toPx()) } }
    val legendDashEffect = remember(density) {
        with(density) { PathEffect.dashPathEffect(floatArrayOf(2.5.dp.toPx(), 2.dp.toPx())) }
    }
    val legendStroke = remember(density) { with(density) { Stroke(width = 1.2.dp.toPx()) } }

    val axisStyle = MaterialTheme.typography.labelSmall.copy(color = colors.softInk)
    val dayAxisStyle = MaterialTheme.typography.labelSmall.copy(
        fontWeight = FontWeight.SemiBold,
        color = colors.ink,
    )

    val locale = LocalLocale.current.platformLocale

    // Pre-measure Y-tick TextLayoutResults outside Canvas draw loop (zero per-frame text measurement).
    val measuredYTicks = remember(axisStyle, density, chartData.scale, locale) {
        chartData.scale.ticks.map { tick ->
            val formatted = formatChartTick(tick, chartData.scale.decimals, locale)
            tick to textMeasurer.measure(formatted, axisStyle)
        }
    }
    val axisHeightPx = remember(axisStyle, density) {
        textMeasurer.measure("00", axisStyle).size.height.toFloat()
    }
    val yAxisWidthPx = remember(measuredYTicks, density) {
        val widest = measuredYTicks.maxOfOrNull { it.second.size.width } ?: 28
        widest.toFloat() + with(density) { 10.dp.toPx() }
    }
    val topPadPx = (axisHeightPx * 0.55f).coerceAtLeast(with(density) { 8.dp.toPx() })
    val bottomPadPx = axisHeightPx + with(density) { 10.dp.toPx() }
    val rightPadPx = with(density) { 8.dp.toPx() }

    val currentCount by rememberUpdatedState(chartData.count)
    val currentYAxisWidth by rememberUpdatedState(yAxisWidthPx)
    val currentRightPad by rememberUpdatedState(rightPadPx)
    val currentActiveIndex by rememberUpdatedState(activeLocalIndex)
    val currentOnIndexChange by rememberUpdatedState(onScrubIndexChange)
    val currentOnActiveChange by rememberUpdatedState(onScrubActiveChange)

    val tzId = comparison.city.timeZoneId

    // Precompute and pre-measure bottom X-axis labels outside the draw loop.
    val measuredXLabels = remember(window, tzId, use24Hour, axisStyle, dayAxisStyle, density) {
        val pts = window.points
        val step = if (pts.size <= 26) 3 else 6
        pts.indices.map { i ->
            val epoch = pts[i].epochMillis
            val hourOfDay = localHourOfDay(epoch, tzId)
            val isMidnight = i > 0 && hourOfDay == 0
            val label = when {
                isMidnight -> formatWeekday(epoch, tzId, short = true)
                i == 0 -> if (!window.isSingleDay) "Now" else formatHourShort(epoch, tzId, use24Hour)
                hourOfDay % step == 0 -> formatHourShort(epoch, tzId, use24Hour)
                else -> null
            }
            val measured = label?.let { textMeasurer.measure(it, if (isMidnight) dayAxisStyle else axisStyle) }
            Pair(measured, isMidnight)
        }
    }

    val chartA11ySummary = remember(window, metric, settings, tzId, use24Hour) {
        val pts = window.points
        val values = pts.mapNotNull { it.envelopeFor(metric)?.median?.takeIf { v -> v.isFinite() } }
        if (values.isEmpty()) {
            "${metric.label} multi-model forecast chart"
        } else {
            val lo = formatMetricValue(values.min(), metric, settings)
            val hi = formatMetricValue(values.max(), metric, settings)
            val horizon = if (window.isSingleDay) "selected day" else Formatters.formatCount(pts.size, "hour", "hours")
            val gustPeak = if (metric == MetricKind.WIND) {
                pts.mapNotNull { it.windGustsMs?.median?.takeIf { g -> g.isFinite() } }.maxOrNull()?.let { peak ->
                    ", gusts peaking at ${formatMetricValue(peak, MetricKind.WIND, settings)}"
                }.orEmpty()
            } else {
                ""
            }
            "${metric.label} forecast chart for $horizon, consensus ranging from $lo to $hi$gustPeak across ${Formatters.formatCount(comparison.models.size, "model", "models")}"
        }
    }
    val chartA11yState = remember(window, activeLocalIndex, metric, settings, tzId, use24Hour) {
        val idx = activeLocalIndex ?: return@remember ""
        val pt = window.points.getOrNull(idx) ?: return@remember ""
        val env = pt.envelopeFor(metric)
        val timeStr = formatDayAndTime(pt.epochMillis, tzId, use24Hour)
        val valStr = env?.median?.let { formatMetricValue(it, metric, settings) } ?: "no data"
        val spreadStr = env?.takeIf { it.count >= 2 }?.let { ", spread ${formatSpread(it.spread, metric, settings)}" }.orEmpty()
        val gustStr = if (metric == MetricKind.WIND) {
            pt.windGustsMs?.median?.let { ", gusts ${formatMetricValue(it, MetricKind.WIND, settings)}" }.orEmpty()
        } else {
            ""
        }
        "$timeStr: $valStr$gustStr$spreadStr"
    }

    val scaledHeight = chartHeight * density.fontScale.coerceIn(1f, 1.25f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(scaledHeight)
            .semantics {
                contentDescription = chartA11ySummary
                if (chartA11yState.isNotEmpty()) {
                    stateDescription = chartA11yState
                }
                val count = chartData.count
                if (count > 0) {
                    val actions = ArrayList<CustomAccessibilityAction>(3)
                    val cur = activeLocalIndex
                    if (cur == null || cur < count - 1) {
                        actions.add(
                            CustomAccessibilityAction("Next hour") {
                                val next = if (cur == null) 0 else (cur + 1).coerceAtMost(count - 1)
                                currentOnIndexChange(next)
                                true
                            },
                        )
                    }
                    if (cur != null && cur > 0) {
                        actions.add(
                            CustomAccessibilityAction("Previous hour") {
                                currentOnIndexChange((cur - 1).coerceAtLeast(0))
                                true
                            },
                        )
                    }
                    if (cur != null) {
                        actions.add(
                            CustomAccessibilityAction("Clear selected hour") {
                                currentOnIndexChange(null)
                                true
                            },
                        )
                    }
                    customActions = actions
                }
            }
            .pointerInput(Unit) {
                fun hourAt(xPx: Float): Int? {
                    val plotLeft = chartPlotLeftPx(currentYAxisWidth, size.width.toFloat())
                    val plotRight = (size.width - currentRightPad).coerceAtLeast(plotLeft + 1f)
                    return chartScrubIndexForX(xPx, plotLeft, plotRight, currentCount)
                }

                detectTapGestures { offset ->
                    val tapped = hourAt(offset.x)
                    if (tapped != null) {
                        currentOnIndexChange(if (currentActiveIndex == tapped) null else tapped)
                    }
                }
            }
            .pointerInput(Unit) {
                fun hourAt(xPx: Float): Int? {
                    val plotLeft = chartPlotLeftPx(currentYAxisWidth, size.width.toFloat())
                    val plotRight = (size.width - currentRightPad).coerceAtLeast(plotLeft + 1f)
                    return chartScrubIndexForX(xPx, plotLeft, plotRight, currentCount)
                }

                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (currentCount <= 0) return@detectHorizontalDragGestures
                        currentOnActiveChange(true)
                        currentOnIndexChange(hourAt(offset.x))
                    },
                    onHorizontalDrag = { change, _ ->
                        if (currentCount <= 0) return@detectHorizontalDragGestures
                        change.consume()
                        currentOnIndexChange(hourAt(change.position.x))
                    },
                    onDragEnd = {
                        currentOnActiveChange(false)
                    },
                    onDragCancel = {
                        currentOnActiveChange(false)
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val n = chartData.count
            if (n == 0 || size.width <= 1f || size.height <= 1f) return@Canvas

            val plotLeft = chartPlotLeftPx(yAxisWidthPx, size.width)
            val plotTop = topPadPx
            val plotRight = (size.width - rightPadPx).coerceAtLeast(plotLeft + 1f)
            val plotBottom = (size.height - bottomPadPx).coerceAtLeast(plotTop + 1f)
            val plotWidth = plotRight - plotLeft
            val plotHeight = plotBottom - plotTop

            val scale = chartData.scale
            val span = (scale.upper - scale.lower).coerceAtLeast(0.001)

            fun xFor(index: Int): Float = chartXForIndex(index, n, plotLeft, plotWidth)
            fun yFor(value: Double): Float {
                val frac = ((value - scale.lower) / span).toFloat()
                return (plotBottom - plotHeight * frac).coerceIn(plotTop, plotBottom)
            }
            fun hasTimeGapBefore(index: Int): Boolean =
                index > 0 && isChartTimeGap(chartData.epochMillis[index - 1], chartData.epochMillis[index])

            // 1. Night shading bands
            val nightColor = colors.ink.copy(alpha = if (colors.isDark) 0.055f else 0.032f)
            var nightStart = -1
            for (i in 0 until n) {
                val isNight = i < n - 1 && !chartData.daylight[i]
                if (isNight && nightStart < 0) {
                    nightStart = i
                } else if (!isNight && nightStart >= 0) {
                    val x0 = xFor(nightStart)
                    val x1 = xFor(i)
                    drawRect(
                        color = nightColor,
                        topLeft = Offset(x0, plotTop),
                        size = Size((x1 - x0).coerceAtLeast(1f), plotHeight),
                    )
                    nightStart = -1
                }
            }
            if (nightStart >= 0 && nightStart < n - 1) {
                val x0 = xFor(nightStart)
                drawRect(
                    color = nightColor,
                    topLeft = Offset(x0, plotTop),
                    size = Size((plotRight - x0).coerceAtLeast(1f), plotHeight),
                )
            }

            // 2. Horizontal hairline grid + pre-measured Y-axis labels (collision-free at 2x font / compact height)
            val hairlinePx = 1.dp.toPx()
            val yLabelGapPx = 2.dp.toPx()
            val topTickIdx = measuredYTicks.lastIndex
            var lastDrawnBottom = Float.NEGATIVE_INFINITY
            val minBottomTickTop = if (measuredYTicks.size >= 2) {
                val (bottomTick, bottomMeasured) = measuredYTicks[0]
                val by = plotBottom - plotHeight * ((bottomTick - scale.lower) / span).toFloat()
                (by - bottomMeasured.size.height / 2f).coerceIn(0f, (size.height - bottomMeasured.size.height).coerceAtLeast(0f))
            } else {
                Float.POSITIVE_INFINITY
            }
            for (tIdx in topTickIdx downTo 0) {
                val (tick, measured) = measuredYTicks[tIdx]
                val rawY = plotBottom - plotHeight * ((tick - scale.lower) / span).toFloat()
                if (rawY < plotTop - 2f || rawY > plotBottom + 2f) continue
                drawLine(
                    color = colors.hairline,
                    start = Offset(plotLeft, rawY),
                    end = Offset(plotRight, rawY),
                    strokeWidth = hairlinePx,
                )
                val tx = (plotLeft - measured.size.width - 8.dp.toPx()).coerceAtLeast(0f)
                val ty = (rawY - measured.size.height / 2f).coerceIn(0f, (size.height - measured.size.height).coerceAtLeast(0f))
                val isEndpoint = tIdx == 0 || tIdx == topTickIdx
                val fitsBelowPrev = ty >= lastDrawnBottom + yLabelGapPx
                val fitsAboveBottom = tIdx == 0 || (ty + measured.size.height + yLabelGapPx <= minBottomTickTop)
                if (isEndpoint || (fitsBelowPrev && fitsAboveBottom)) {
                    if (tIdx == 0 && !fitsBelowPrev && measuredYTicks.size > 1) continue
                    drawText(measured, topLeft = Offset(tx, ty))
                    lastDrawnBottom = ty + measured.size.height
                }
            }

            // 3. Midnight vertical dividers + pre-measured non-overlapping X-axis labels
            var lastRightEdge = -1000f
            val labelTopY = plotBottom + 5.dp.toPx()
            for (i in 0 until n) {
                val (measured, isMidnight) = measuredXLabels[i]
                val x = xFor(i)
                if (isMidnight) {
                    drawLine(
                        color = colors.strongLine.copy(alpha = 0.65f),
                        start = Offset(x, plotTop),
                        end = Offset(x, plotBottom + 3.dp.toPx()),
                        strokeWidth = hairlinePx,
                    )
                }
                if (measured != null) {
                    val desiredLeft = (x - measured.size.width / 2f)
                        .coerceIn(plotLeft, (size.width - measured.size.width).coerceAtLeast(plotLeft))
                    if (desiredLeft >= lastRightEdge + 6.dp.toPx()) {
                        drawText(measured, topLeft = Offset(desiredLeft, labelTopY))
                        lastRightEdge = desiredLeft + measured.size.width
                    }
                }
            }

            // 4. Slim rain capsules (full-height for RAIN metric, subtle bottom strip otherwise)
            if (chartData.maxRainMm >= 0.05) {
                val slotWidth = (plotWidth / n.coerceAtLeast(1)).coerceAtMost(10.dp.toPx())
                val barWidth = (slotWidth * 0.56f).coerceIn(2.dp.toPx(), 6.dp.toPx())
                val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
                val capsuleAlpha = if (metric == MetricKind.RAIN) {
                    if (colors.isDark) 0.34f else 0.24f
                } else {
                    if (colors.isDark) 0.24f else 0.16f
                }
                val capsuleColor = colors.rainColor.copy(alpha = capsuleAlpha)
                val maxOverlayHeight = plotHeight * 0.18f
                val maxRainNorm = chartData.maxRainMm.coerceAtLeast(2.0)

                for (i in 0 until n) {
                    val mm = chartData.rainOverlayMm[i]
                    if (!mm.isFinite() || mm < 0.05) continue
                    val x = (xFor(i) - barWidth / 2f).coerceIn(plotLeft, (plotRight - barWidth).coerceAtLeast(plotLeft))
                    val topY = if (metric == MetricKind.RAIN) {
                        yFor(convertMetric(mm, MetricKind.RAIN, settings))
                    } else {
                        val hFrac = (mm / maxRainNorm).coerceIn(0.15, 1.0).toFloat()
                        (plotBottom - maxOverlayHeight * hFrac).coerceIn(plotTop, plotBottom)
                    }
                    val h = (plotBottom - topY).coerceIn(2.dp.toPx(), plotHeight)
                    drawRoundRect(
                        color = capsuleColor,
                        topLeft = Offset(x, plotBottom - h),
                        size = Size(barWidth, h),
                        cornerRadius = radius,
                    )
                }
            }

            // 5. Subtle min–max model spread envelope band (segmented cleanly across missing hours & time gaps)
            val bandColor = colors.ink.copy(alpha = if (colors.isDark) 0.10f else 0.065f)
            var runStart = -1
            fun flushBand(endExclusive: Int) {
                if (runStart < 0 || endExclusive - runStart < 2) {
                    runStart = -1
                    return
                }
                bandPath.rewind()
                bandPath.moveTo(xFor(runStart), yFor(chartData.envMax[runStart]))
                for (k in (runStart + 1) until endExclusive) {
                    bandPath.lineTo(xFor(k), yFor(chartData.envMax[k]))
                }
                for (k in (endExclusive - 1) downTo runStart) {
                    bandPath.lineTo(xFor(k), yFor(chartData.envMin[k]))
                }
                bandPath.close()
                drawPath(bandPath, color = bandColor)
                runStart = -1
            }
            for (i in 0 until n) {
                if (chartData.envValid[i] && chartData.envMin[i].isFinite() && chartData.envMax[i].isFinite()) {
                    if (runStart >= 0 && hasTimeGapBefore(i)) {
                        flushBand(i)
                    }
                    if (runStart < 0) runStart = i
                } else {
                    flushBand(i)
                }
            }
            flushBand(n)

            val focusedModelIdx = focusedModel?.let { chartData.models.indexOf(it) }?.takeIf { it >= 0 }

            // 5b. Focused-model vs consensus delta shaded ribbon
            if (focusedModelIdx != null) {
                val focusSeries = chartData.modelSeries[focusedModelIdx]
                val focusColor = colors.modelColor(chartData.models[focusedModelIdx])
                val ribbonColor = focusColor.copy(alpha = if (colors.isDark) 0.18f else 0.13f)
                var deltaStart = -1
                fun flushDeltaRibbon(endExclusive: Int) {
                    if (deltaStart < 0 || endExclusive - deltaStart < 2) {
                        deltaStart = -1
                        return
                    }
                    bandPath.rewind()
                    bandPath.moveTo(xFor(deltaStart), yFor(focusSeries[deltaStart]))
                    for (k in (deltaStart + 1) until endExclusive) {
                        bandPath.lineTo(xFor(k), yFor(focusSeries[k]))
                    }
                    for (k in (endExclusive - 1) downTo deltaStart) {
                        bandPath.lineTo(xFor(k), yFor(chartData.consensusMedian[k]))
                    }
                    bandPath.close()
                    drawPath(bandPath, color = ribbonColor)
                    deltaStart = -1
                }
                for (i in 0 until n) {
                    if (focusSeries[i].isFinite() && chartData.consensusMedian[i].isFinite()) {
                        if (deltaStart >= 0 && hasTimeGapBefore(i)) {
                            flushDeltaRibbon(i)
                        }
                        if (deltaStart < 0) deltaStart = i
                    } else {
                        flushDeltaRibbon(i)
                    }
                }
                flushDeltaRibbon(n)
            }

            // 5c. Interactive Wind Gust Envelope Ceiling & Markers (only on WIND metric)
            if (metric == MetricKind.WIND && chartData.hasGusts) {
                val gustLineColor = colors.softInk.copy(alpha = if (colors.isDark) 0.56f else 0.48f)
                linePath.rewind()
                var drawingGusts = false
                for (i in 0 until n) {
                    val g = chartData.gustMedian[i]
                    if (!g.isFinite()) {
                        drawingGusts = false
                        continue
                    }
                    if (drawingGusts && hasTimeGapBefore(i)) {
                        drawingGusts = false
                    }
                    val px = xFor(i)
                    val py = yFor(g)
                    if (!drawingGusts) {
                        linePath.moveTo(px, py)
                        drawingGusts = true
                    } else {
                        linePath.lineTo(px, py)
                    }
                }
                drawPath(linePath, color = gustLineColor, style = gustDashStroke)

                // Whiskers + geometric diamond markers at local gust peaks and every 3rd hour
                val markerStep = if (n <= 26) 2 else 3
                val markerR = 2.6.dp.toPx()
                val whiskerWidth = 1.dp.toPx()
                for (i in 0 until n) {
                    val g = chartData.gustMedian[i]
                    val s = chartData.consensusMedian[i]
                    val gMs = chartData.gustMedianMs[i]
                    if (!g.isFinite() || !s.isFinite() || !gMs.isFinite() || g <= s + 0.4) continue
                    val prevG = if (i > 0) chartData.gustMedian[i - 1] else Double.NaN
                    val nextG = if (i + 1 < n) chartData.gustMedian[i + 1] else Double.NaN
                    val isPeak = (prevG.isFinite() && nextG.isFinite() && g >= prevG && g > nextG)
                    if (!isPeak && i % markerStep != 0) continue

                    val gx = xFor(i)
                    val gy = yFor(g)
                    val sy = yFor(s)
                    val markerTint = when {
                        gMs >= 20.8 -> colors.danger
                        gMs >= 13.9 -> colors.caution
                        else -> colors.softInk
                    }
                    drawLine(
                        color = markerTint.copy(alpha = if (colors.isDark) 0.30f else 0.24f),
                        start = Offset(gx, sy),
                        end = Offset(gx, gy),
                        strokeWidth = whiskerWidth,
                    )
                    diamondPath.rewind()
                    diamondPath.moveTo(gx, gy - markerR)
                    diamondPath.lineTo(gx + markerR, gy)
                    diamondPath.lineTo(gx, gy + markerR)
                    diamondPath.lineTo(gx - markerR, gy)
                    diamondPath.close()
                    drawPath(diamondPath, color = colors.paper)
                    drawPath(diamondPath, color = markerTint.copy(alpha = 0.85f), style = markerStroke)
                }
            }

            // Helper that strokes contiguous runs and marks isolated single-point runs with a dot
            fun drawSegmentedSeries(series: DoubleArray, color: Color, stroke: Stroke, isolatedDotRadius: Float) {
                linePath.rewind()
                var runStartIdx = -1
                var runLength = 0
                fun finishRun() {
                    if (runLength == 1 && runStartIdx >= 0) {
                        drawCircle(
                            color = color,
                            radius = isolatedDotRadius,
                            center = Offset(xFor(runStartIdx), yFor(series[runStartIdx])),
                        )
                    }
                    runStartIdx = -1
                    runLength = 0
                }
                for (i in 0 until n) {
                    val v = series[i]
                    if (!v.isFinite()) {
                        finishRun()
                        continue
                    }
                    if (runLength > 0 && hasTimeGapBefore(i)) {
                        finishRun()
                    }
                    val px = xFor(i)
                    val py = yFor(v)
                    if (runLength == 0) {
                        linePath.moveTo(px, py)
                        runStartIdx = i
                        runLength = 1
                    } else {
                        linePath.lineTo(px, py)
                        runLength++
                    }
                }
                finishRun()
                drawPath(linePath, color = color, style = stroke)
            }

            // 6. Thin per-model lines (emphasize focused model & dim peers when comparing against consensus)
            val modelIsolatedR = 2.2.dp.toPx()
            for (mIdx in chartData.models.indices) {
                if (mIdx == focusedModelIdx) continue
                val model = chartData.models[mIdx]
                val mColor = colors.modelColor(model).copy(
                    alpha = if (focusedModelIdx != null) 0.24f else 1f,
                )
                drawSegmentedSeries(chartData.modelSeries[mIdx], mColor, modelStroke, modelIsolatedR)
            }

            // 7. Bold consensus curve
            drawSegmentedSeries(chartData.consensusMedian, colors.ink, consensusStroke, 3.2.dp.toPx())

            // 7b. Draw focused model on top of consensus so the delta comparison stays razor-sharp
            if (focusedModelIdx != null) {
                val focusColor = colors.modelColor(chartData.models[focusedModelIdx])
                drawSegmentedSeries(chartData.modelSeries[focusedModelIdx], focusColor, focusedModelStroke, 3.2.dp.toPx())
            }

            // 8. Gentle fade-out scrim for hours AFTER the scrubbed finger + scrub hairline & dots
            val scrubIdx = activeLocalIndex?.takeIf { it in 0 until n }
            if (scrubIdx != null) {
                val sx = xFor(scrubIdx)
                if (sx < plotRight) {
                    drawRect(
                        color = colors.paper.copy(alpha = 0.56f),
                        topLeft = Offset(sx, plotTop),
                        size = Size((plotRight - sx).coerceAtLeast(0f), plotHeight),
                    )
                }

                // Vertical scrub hairline
                drawLine(
                    color = colors.ink.copy(alpha = 0.55f),
                    start = Offset(sx, plotTop),
                    end = Offset(sx, plotBottom),
                    strokeWidth = 1.25.dp.toPx(),
                )

                // Focused model vs consensus vertical delta connector at the scrubbed hour
                val cVal = chartData.consensusMedian[scrubIdx]
                if (focusedModelIdx != null && cVal.isFinite()) {
                    val fVal = chartData.modelSeries[focusedModelIdx][scrubIdx]
                    if (fVal.isFinite()) {
                        val focusColor = colors.modelColor(chartData.models[focusedModelIdx])
                        drawLine(
                            color = focusColor,
                            start = Offset(sx, yFor(cVal)),
                            end = Offset(sx, yFor(fVal)),
                            strokeWidth = 2.5.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }

                // Model dots
                val dotR = 3.5.dp.toPx()
                for (mIdx in chartData.models.indices) {
                    val model = chartData.models[mIdx]
                    val v = chartData.modelSeries[mIdx][scrubIdx]
                    if (v.isFinite()) {
                        val isFocused = mIdx == focusedModelIdx
                        val alpha = if (focusedModelIdx != null && !isFocused) 0.30f else 1f
                        val r = if (isFocused) 4.5.dp.toPx() else dotR
                        val center = Offset(sx, yFor(v))
                        drawCircle(color = colors.modelColor(model).copy(alpha = alpha), radius = r, center = center)
                        drawCircle(color = colors.paper, radius = r, center = center, style = ringStroke)
                    }
                }

                // Consensus marker
                if (cVal.isFinite()) {
                    val center = Offset(sx, yFor(cVal))
                    drawCircle(color = colors.paper, radius = 4.75.dp.toPx(), center = center)
                    drawCircle(
                        color = colors.ink,
                        radius = 4.75.dp.toPx(),
                        center = center,
                        style = consensusDotStroke,
                    )
                }

                // Active scrubbed wind gust marker & stem
                if (metric == MetricKind.WIND && chartData.hasGusts) {
                    val gVal = chartData.gustMedian[scrubIdx]
                    val gMs = chartData.gustMedianMs[scrubIdx]
                    if (gVal.isFinite() && gMs.isFinite() && cVal.isFinite() && gVal > cVal + 0.2) {
                        val gy = yFor(gVal)
                        val sy = yFor(cVal)
                        val gustTint = when {
                            gMs >= 20.8 -> colors.danger
                            gMs >= 13.9 -> colors.caution
                            else -> colors.ink
                        }
                        drawLine(
                            color = gustTint.copy(alpha = 0.65f),
                            start = Offset(sx, sy),
                            end = Offset(sx, gy),
                            strokeWidth = 1.6.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        val r = 4.dp.toPx()
                        diamondPath.rewind()
                        diamondPath.moveTo(sx, gy - r)
                        diamondPath.lineTo(sx + r, gy)
                        diamondPath.lineTo(sx, gy + r)
                        diamondPath.lineTo(sx - r, gy)
                        diamondPath.close()
                        drawPath(diamondPath, color = colors.paper)
                        drawPath(diamondPath, color = gustTint, style = scrubGustStroke)
                    }
                }
            }
        }

        // Minimal inline gust legend badge (top-right inside plot when viewing Wind with gusts)
        if (metric == MetricKind.WIND && chartData.hasGusts) {
            val legendDiamond = remember { Path() }
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 10.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Canvas(modifier = Modifier.size(width = 14.dp, height = 8.dp)) {
                    val cy = size.height / 2f
                    drawLine(
                        color = colors.softInk.copy(alpha = 0.7f),
                        start = Offset(0f, cy),
                        end = Offset(size.width, cy),
                        strokeWidth = 1.25.dp.toPx(),
                        pathEffect = legendDashEffect,
                    )
                    val r = 2.6.dp.toPx()
                    val cx = size.width / 2f
                    legendDiamond.rewind()
                    legendDiamond.moveTo(cx, cy - r)
                    legendDiamond.lineTo(cx + r, cy)
                    legendDiamond.lineTo(cx, cy + r)
                    legendDiamond.lineTo(cx - r, cy)
                    legendDiamond.close()
                    drawPath(legendDiamond, color = colors.paper)
                    drawPath(legendDiamond, color = colors.softInk, style = legendStroke)
                }
                Text(
                    text = stringResource(R.string.wind_gusts_legend),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Thumb-zone controls positioned directly beneath the chart:
 * - Minimalist underline word switcher (`Temp / Wind / Rain / Clouds / Humidity`)
 * - Quick `Models` filter button + `Share` button
 */
@Composable
fun ChartThumbControls(
    selectedMetric: MetricKind,
    enabledModelCount: Int,
    onSelectMetric: (MetricKind) -> Unit,
    onOpenModels: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Underline word switcher
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MetricKind.entries.forEach { metric ->
                val isSelected = metric == selectedMetric
                Column(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { selected = isSelected }
                        .clickable(
                            role = Role.Tab,
                            onClick = {
                                if (!isSelected) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectMetric(metric)
                                }
                            },
                        )
                        .padding(horizontal = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = metric.label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (isSelected) colors.ink else colors.softInk,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .width(24.dp)
                            .height(2.dp)
                            .background(if (isSelected) colors.ink else Color.Transparent),
                    )
                }
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.hairline)

        // Quick Models filter + Share actions (48dp touch targets; wraps cleanly at 2x font)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onOpenModels)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                SlidersGlyph(color = colors.ink, size = 15.dp)
                Text(
                    text = "${stringResource(R.string.action_models)} ($enabledModelCount)",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = colors.ink,
                    maxLines = 1,
                )
            }

            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onShare)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                ShareGlyph(color = colors.softInk, size = 15.dp)
                Text(
                    text = stringResource(R.string.action_share),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = colors.softInk,
                    maxLines = 1,
                )
            }
        }
    }
}
