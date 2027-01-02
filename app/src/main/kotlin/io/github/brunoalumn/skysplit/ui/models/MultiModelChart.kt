package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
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
import kotlin.math.round
import kotlin.math.roundToInt

internal const val CHART_TIME_GAP_MILLIS = 90L * 60L * 1000L

internal fun isChartTimeGap(prevEpochMillis: Long, currEpochMillis: Long): Boolean =
    currEpochMillis <= prevEpochMillis || (currEpochMillis - prevEpochMillis) > CHART_TIME_GAP_MILLIS

internal data class ChartPlotBounds(
    val plotLeft: Float,
    val plotRight: Float,
    val plotWidth: Float,
    val yAxisLeft: Float,
    val yAxisRight: Float,
)

internal fun chartPlotLeftPx(yAxisWidthPx: Float, canvasWidthPx: Float): Float =
    yAxisWidthPx.coerceAtMost((canvasWidthPx * 0.45f).coerceAtLeast(0f)).coerceAtLeast(0f)

/**
 * Computes safe vertical plot bounds `(plotTop, plotBottom)` within `[0, canvasHeightPx]`,
 * returning `null` when the canvas height is too small to fit padding + a drawable plot area.
 */
internal fun computeChartVerticalLayout(
    canvasHeightPx: Float,
    topPadPx: Float,
    bottomPadPx: Float,
): Pair<Float, Float>? {
    if (!canvasHeightPx.isFinite() || !topPadPx.isFinite() || !bottomPadPx.isFinite()) return null
    val safeTop = topPadPx.coerceAtLeast(0f)
    val safeBottom = canvasHeightPx - bottomPadPx.coerceAtLeast(0f)
    if (safeBottom - safeTop < 2f) return null
    return safeTop to safeBottom
}

internal fun chartPlotBounds(
    canvasWidthPx: Float,
    yAxisWidthPx: Float,
    trailingPadPx: Float,
    isRtl: Boolean = false,
): ChartPlotBounds {
    val safeW = if (canvasWidthPx.isFinite()) canvasWidthPx.coerceAtLeast(0f) else 0f
    val clampedAxis = chartPlotLeftPx(yAxisWidthPx, safeW)
    val safeTrailing = if (trailingPadPx.isFinite()) trailingPadPx.coerceIn(0f, safeW * 0.25f) else 0f
    return if (isRtl) {
        val plotLeft = safeTrailing
        val plotRight = (safeW - clampedAxis).coerceAtLeast(plotLeft + 1f)
        ChartPlotBounds(
            plotLeft = plotLeft,
            plotRight = plotRight,
            plotWidth = (plotRight - plotLeft).coerceAtLeast(1f),
            yAxisLeft = plotRight,
            yAxisRight = safeW,
        )
    } else {
        val plotLeft = clampedAxis
        val plotRight = (safeW - safeTrailing).coerceAtLeast(plotLeft + 1f)
        ChartPlotBounds(
            plotLeft = plotLeft,
            plotRight = plotRight,
            plotWidth = (plotRight - plotLeft).coerceAtLeast(1f),
            yAxisLeft = 0f,
            yAxisRight = plotLeft,
        )
    }
}

internal fun chartXForIndex(
    index: Int,
    count: Int,
    plotLeft: Float,
    plotWidth: Float,
    isRtl: Boolean = false,
): Float {
    if (count <= 1) return plotLeft + plotWidth * 0.5f
    val clamped = index.coerceIn(0, count - 1)
    val frac = clamped / (count - 1).toFloat()
    return if (isRtl) {
        plotLeft + plotWidth * (1f - frac)
    } else {
        plotLeft + plotWidth * frac
    }
}

internal fun chartScrubIndexForX(
    xPx: Float,
    plotLeft: Float,
    plotRight: Float,
    count: Int,
    isRtl: Boolean = false,
): Int? {
    if (count <= 0 || !xPx.isFinite()) return null
    if (count == 1) return 0
    val plotWidth = (plotRight - plotLeft).coerceAtLeast(1f)
    val rawFraction = if (isRtl) {
        (plotRight - xPx) / plotWidth
    } else {
        (xPx - plotLeft) / plotWidth
    }
    val fraction = rawFraction.coerceIn(0f, 1f)
    return (fraction * (count - 1)).roundToInt().coerceIn(0, count - 1)
}

/**
 * Clamps a Canvas text label's left X strictly inside `[0, canvasWidth - labelWidth]` while
 * preferring `[preferredMinX, preferredMaxX - labelWidth]`, preventing right-edge clipping on
 * narrow (`<= 320dp`) screens even when a label is wider than the plot area.
 */
internal fun clampCanvasLabelLeftPx(
    desiredLeftPx: Float,
    labelWidthPx: Float,
    preferredMinX: Float,
    preferredMaxX: Float,
    canvasWidthPx: Float,
): Float {
    val safeCanvas = canvasWidthPx.coerceAtLeast(0f)
    val safeLabel = labelWidthPx.coerceAtLeast(0f)
    val hardMax = (safeCanvas - safeLabel).coerceAtLeast(0f)
    val minBound = preferredMinX.coerceIn(0f, hardMax)
    val maxBound = (preferredMaxX - safeLabel).coerceIn(minBound, hardMax)
    return desiredLeftPx.coerceIn(minBound, maxBound)
}

internal fun buildMultiModelChartA11ySummary(
    window: HourlyWindow,
    modelCount: Int,
    metric: MetricKind,
    settings: AppSettings,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    val pts = window.points
    val horizon = if (window.isSingleDay) "selected day" else Formatters.formatCount(pts.size, "hour", "hours")
    val modelCountText = Formatters.formatCount(modelCount, "model", "models")

    var minVal = Double.POSITIVE_INFINITY
    var maxVal = Double.NEGATIVE_INFINITY
    var firstVal = Double.NaN
    var lastVal = Double.NaN
    var maxIdx = -1
    var validCount = 0
    var maxSpread = 0.0
    var maxGust = Double.NEGATIVE_INFINITY

    for (i in pts.indices) {
        val h = pts[i]
        val env = h.envelopeFor(metric)
        val med = env?.median?.takeIf { it.isFinite() }
        if (med != null) {
            if (validCount == 0) firstVal = med
            lastVal = med
            validCount++
            if (med < minVal) minVal = med
            if (med > maxVal) {
                maxVal = med
                maxIdx = i
            }
            if (env.count >= 2 && env.spread.isFinite() && env.spread > maxSpread) {
                maxSpread = env.spread
            }
        }
        if (metric == MetricKind.WIND) {
            val g = h.windGustsMs?.median?.takeIf { it.isFinite() }
            if (g != null && g > maxGust) maxGust = g
        }
    }

    if (validCount == 0) {
        return "${metric.spokenName} forecast chart, no data available"
    }

    if (metric == MetricKind.RAIN && maxVal < 0.05) {
        return "Rain forecast for $horizon, dry across $modelCountText"
    }

    if (validCount == 1) {
        val onlyIdx = maxIdx.coerceAtLeast(0)
        val timeText = formatDayAndTime(pts[onlyIdx].epochMillis, timeZoneId, use24Hour)
        val valText = formatMetricValue(maxVal, metric, settings)
        return "${metric.spokenName} forecast for $timeText: $valText across $modelCountText"
    }

    val loText = formatMetricValue(minVal, metric, settings)
    val hiText = formatMetricValue(maxVal, metric, settings)
    val peakTime = if (maxIdx in pts.indices) formatDayAndTime(pts[maxIdx].epochMillis, timeZoneId, use24Hour) else null

    val trendPhrase = if (metric == MetricKind.RAIN) {
        if (peakTime != null) "peaking at $hiText around $peakTime" else "up to $hiText"
    } else {
        val delta = lastVal - firstVal
        val trendThreshold = when (metric) {
            MetricKind.TEMP -> 1.5
            MetricKind.WIND -> 2.0
            MetricKind.CLOUDS, MetricKind.HUMIDITY -> 15.0
            MetricKind.RAIN -> 0.5
        }
        val firstText = formatMetricValue(firstVal, metric, settings)
        val lastText = formatMetricValue(lastVal, metric, settings)
        when {
            delta >= trendThreshold -> "rising from $firstText to $lastText, range $loText to $hiText"
            delta <= -trendThreshold -> "falling from $firstText to $lastText, range $loText to $hiText"
            else -> "steady between $loText and $hiText"
        } + if (peakTime != null && maxVal - minVal >= trendThreshold) ", peak $hiText at $peakTime" else ""
    }

    val gustPart = if (metric == MetricKind.WIND && maxGust.isFinite() && maxGust > maxVal + 0.5) {
        ", gusts up to ${formatMetricValue(maxGust, MetricKind.WIND, settings)}"
    } else {
        ""
    }
    val spreadPart = if (modelCount >= 2 && maxSpread.isFinite()) {
        val significantSpread = when (metric) {
            MetricKind.TEMP -> maxSpread >= 1.0
            MetricKind.WIND -> maxSpread >= 2.0
            MetricKind.RAIN -> maxSpread >= 0.5
            MetricKind.CLOUDS, MetricKind.HUMIDITY -> maxSpread >= 15.0
        }
        if (significantSpread) {
            ", spread up to ${formatSpread(maxSpread, metric, settings)}"
        } else {
            ", tight agreement"
        }
    } else {
        ""
    }
    return "${metric.spokenName} forecast for $horizon, $trendPhrase$gustPart$spreadPart across $modelCountText"
}

internal fun buildMultiModelChartScrubState(
    window: HourlyWindow,
    activeLocalIndex: Int?,
    metric: MetricKind,
    settings: AppSettings,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    val idx = activeLocalIndex ?: return ""
    val pt = window.points.getOrNull(idx) ?: return ""
    val env = pt.envelopeFor(metric)
    val timeStr = formatDayAndTime(pt.epochMillis, timeZoneId, use24Hour)
    val valStr = env?.median?.let { formatMetricValue(it, metric, settings) } ?: "no data"
    val spreadStr = env?.takeIf { it.count >= 2 }?.let { ", spread ${formatSpread(it.spread, metric, settings)}" }.orEmpty()
    val gustStr = if (metric == MetricKind.WIND) {
        pt.windGustsMs?.median?.takeIf { it.isFinite() }?.let { ", gusts ${formatMetricValue(it, MetricKind.WIND, settings)}" }.orEmpty()
    } else {
        ""
    }
    return "$timeStr: $valStr$gustStr$spreadStr"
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
        abs(step - round(step)) < 1e-6 -> 0
        abs(step * 10.0 - round(step * 10.0)) < 1e-6 -> 1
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
            val raw = h.modelValues[model]?.let { ConsensusEngine.sanitizedMetricValue(it, metric) }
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
    val isLargeFont = LocalDensity.current.fontScale >= 1.5f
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
            horizontalArrangement = Arrangement.spacedBy(if (isLargeFont) 10.dp else 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(if (isLargeFont) 8.5.dp else 7.dp)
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

        Box(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onBackTo48h),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 28.dp)
                    .clip(CircleShape)
                    .background(colors.wash)
                    .border(0.75.dp, colors.hairline, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isLargeFont) 7.dp else 5.dp),
            ) {
                Text(
                    text = stringResource(R.string.back_to_48h),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.ink,
                    maxLines = 1,
                )
                CloseGlyph(color = colors.softInk, size = if (isLargeFont) 13.dp else 10.dp)
            }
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
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val textMeasurer = rememberTextMeasurer()

    val chartData = remember(
        window,
        comparison.models,
        metric,
        settings.tempUnit,
        settings.windUnit,
        settings.precipUnit,
    ) {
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
    val scrubDiamondPath = remember { Path() }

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
            Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        }
    }
    val focusedModelStroke = remember(density) {
        with(density) {
            Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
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

    // Pre-measure Y-tick TextLayoutResults & Y-axis unit header outside Canvas draw loop.
    val yUnitStyle = MaterialTheme.typography.labelSmall.copy(
        fontWeight = FontWeight.Medium,
        color = colors.softInk,
    )
    val measuredYUnit = remember(metric, settings.tempUnit, settings.windUnit, settings.precipUnit, yUnitStyle, density) {
        textMeasurer.measure(unitLabel(metric, settings), yUnitStyle)
    }
    val measuredYTicks = remember(axisStyle, density, chartData.scale, locale) {
        chartData.scale.ticks.map { tick ->
            val formatted = formatChartTick(tick, chartData.scale.decimals, locale)
            tick to textMeasurer.measure(formatted, axisStyle)
        }
    }
    val axisHeightPx = remember(axisStyle, density) {
        textMeasurer.measure("00", axisStyle).size.height.toFloat()
    }
    val yAxisWidthPx = remember(measuredYTicks, measuredYUnit, density) {
        val widestTick = measuredYTicks.maxOfOrNull { it.second.size.width } ?: 28
        val widest = maxOf(widestTick, measuredYUnit.size.width)
        widest.toFloat() + with(density) { 10.dp.toPx() }
    }
    val topPadPx = (measuredYUnit.size.height + axisHeightPx * 0.65f + with(density) { 4.dp.toPx() })
        .coerceAtLeast(with(density) { 18.dp.toPx() })
    val bottomPadPx = axisHeightPx + with(density) { 10.dp.toPx() }
    val rightPadPx = with(density) { 8.dp.toPx() }

    val currentCount by rememberUpdatedState(chartData.count)
    val currentYAxisWidth by rememberUpdatedState(yAxisWidthPx)
    val currentRightPad by rememberUpdatedState(rightPadPx)
    val currentIsRtl by rememberUpdatedState(isRtl)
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
                i == 0 -> if (!window.isSingleDay) "Now" else formatChartAxisHour(epoch, tzId, use24Hour)
                hourOfDay % step == 0 -> formatChartAxisHour(epoch, tzId, use24Hour)
                else -> null
            }
            val measured = label?.let { textMeasurer.measure(it, if (isMidnight) dayAxisStyle else axisStyle) }
            Pair(measured, isMidnight)
        }
    }

    val chartA11ySummary = remember(
        window,
        comparison.models.size,
        metric,
        settings.tempUnit,
        settings.windUnit,
        settings.precipUnit,
        tzId,
        use24Hour,
    ) {
        buildMultiModelChartA11ySummary(
            window = window,
            modelCount = comparison.models.size,
            metric = metric,
            settings = settings,
            timeZoneId = tzId,
            use24Hour = use24Hour,
        )
    }
    val chartA11yState = remember(
        window,
        activeLocalIndex,
        metric,
        settings.tempUnit,
        settings.windUnit,
        settings.precipUnit,
        tzId,
        use24Hour,
    ) {
        buildMultiModelChartScrubState(
            window = window,
            activeLocalIndex = activeLocalIndex,
            metric = metric,
            settings = settings,
            timeZoneId = tzId,
            use24Hour = use24Hour,
        )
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
                    val bounds = chartPlotBounds(size.width.toFloat(), currentYAxisWidth, currentRightPad, currentIsRtl)
                    return chartScrubIndexForX(xPx, bounds.plotLeft, bounds.plotRight, currentCount, currentIsRtl)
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
                    val bounds = chartPlotBounds(size.width.toFloat(), currentYAxisWidth, currentRightPad, currentIsRtl)
                    return chartScrubIndexForX(xPx, bounds.plotLeft, bounds.plotRight, currentCount, currentIsRtl)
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

            val vertical = computeChartVerticalLayout(size.height, topPadPx, bottomPadPx) ?: return@Canvas
            val bounds = chartPlotBounds(size.width, yAxisWidthPx, rightPadPx, isRtl)
            val plotLeft = bounds.plotLeft
            val plotTop = vertical.first
            val plotRight = bounds.plotRight
            val plotBottom = vertical.second
            val plotWidth = bounds.plotWidth
            val plotHeight = plotBottom - plotTop
            if (plotWidth <= 1f || plotHeight <= 1f) return@Canvas

            val scale = chartData.scale
            val span = (scale.upper - scale.lower).coerceAtLeast(0.001)

            fun xFor(index: Int): Float = chartXForIndex(index, n, plotLeft, plotWidth, isRtl)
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
                    val bandLeft = minOf(x0, x1)
                    val bandW = abs(x1 - x0).coerceAtLeast(1f)
                    drawRect(
                        color = nightColor,
                        topLeft = Offset(bandLeft, plotTop),
                        size = Size(bandW, plotHeight),
                    )
                    nightStart = -1
                }
            }
            if (nightStart >= 0 && nightStart < n - 1) {
                val x0 = xFor(nightStart)
                val xEnd = if (isRtl) plotLeft else plotRight
                val bandLeft = minOf(x0, xEnd)
                val bandW = abs(xEnd - x0).coerceAtLeast(1f)
                drawRect(
                    color = nightColor,
                    topLeft = Offset(bandLeft, plotTop),
                    size = Size(bandW, plotHeight),
                )
            }

            // 2. Horizontal hairline grid + Y-axis unit header + pre-measured Y-axis labels
            val hairlinePx = 1.dp.toPx()
            val yLabelGapPx = 2.dp.toPx()
            val yAxisPadPx = 8.dp.toPx()
            val topTickIdx = measuredYTicks.lastIndex
            var lastDrawnBottom = Float.NEGATIVE_INFINITY

            // Active unit label (°C / °F / km/h / mm / %) pinned cleanly atop the Y-axis column
            val unitX = if (isRtl) {
                (bounds.yAxisLeft + yAxisPadPx).coerceIn(0f, (size.width - measuredYUnit.size.width).coerceAtLeast(0f))
            } else {
                (bounds.yAxisRight - measuredYUnit.size.width - yAxisPadPx)
                    .coerceIn(0f, (size.width - measuredYUnit.size.width).coerceAtLeast(0f))
            }
            val unitY = 0f
            drawText(measuredYUnit, topLeft = Offset(unitX, unitY))
            lastDrawnBottom = unitY + measuredYUnit.size.height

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
                val yAxisAvailW = (bounds.yAxisRight - bounds.yAxisLeft - yAxisPadPx).coerceAtLeast(0f)
                val tx = if (isRtl) {
                    (bounds.yAxisLeft + yAxisPadPx).coerceIn(0f, (size.width - measured.size.width).coerceAtLeast(0f))
                } else {
                    (bounds.yAxisRight - measured.size.width - yAxisPadPx).coerceIn(0f, (size.width - measured.size.width).coerceAtLeast(0f))
                }
                val ty = (rawY - measured.size.height / 2f).coerceIn(0f, (size.height - measured.size.height).coerceAtLeast(0f))
                val isEndpoint = tIdx == 0 || tIdx == topTickIdx
                val fitsBelowPrev = ty >= lastDrawnBottom + yLabelGapPx
                val fitsAboveBottom = tIdx == 0 || (ty + measured.size.height + yLabelGapPx <= minBottomTickTop)
                val fitsHorizontally = measured.size.width <= yAxisAvailW + 2f || isEndpoint
                if (fitsHorizontally && (isEndpoint || (fitsBelowPrev && fitsAboveBottom))) {
                    if (tIdx == 0 && !fitsBelowPrev && measuredYTicks.size > 1) continue
                    drawText(measured, topLeft = Offset(tx, ty))
                    lastDrawnBottom = ty + measured.size.height
                }
            }

            // 3. Midnight vertical dividers + pre-measured non-overlapping X-axis labels (narrow & RTL clamped)
            var lastDrawnEdge = if (isRtl) Float.POSITIVE_INFINITY else Float.NEGATIVE_INFINITY
            val labelTopY = plotBottom + 5.dp.toPx()
            val xLabelGapPx = 6.dp.toPx()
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
                    val labelW = measured.size.width.toFloat()
                    val desiredLeft = clampCanvasLabelLeftPx(
                        desiredLeftPx = x - labelW / 2f,
                        labelWidthPx = labelW,
                        preferredMinX = plotLeft,
                        preferredMaxX = plotRight,
                        canvasWidthPx = size.width,
                    )
                    val fits = if (isRtl) {
                        desiredLeft + labelW <= lastDrawnEdge - xLabelGapPx
                    } else {
                        desiredLeft >= lastDrawnEdge + xLabelGapPx
                    }
                    if (fits) {
                        drawText(measured, topLeft = Offset(desiredLeft, labelTopY))
                        lastDrawnEdge = if (isRtl) desiredLeft else desiredLeft + labelW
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
                    val minBarH = minOf(2.dp.toPx(), plotHeight)
                    val h = (plotBottom - topY).coerceIn(minBarH, plotHeight)
                    drawRoundRect(
                        color = capsuleColor,
                        topLeft = Offset(x, plotBottom - h),
                        size = Size(barWidth, h),
                        cornerRadius = radius,
                    )
                }
            }

            // 5. Subtle min–max model spread envelope band (segmented cleanly across missing hours & time gaps,
            //    with a sleek vertical spread capsule for single-hour / isolated multi-model runs matching macOS)
            val bandColor = colors.ink.copy(alpha = if (colors.isDark) 0.10f else 0.065f)
            val isolatedBandStrokePx = 5.dp.toPx()
            var runStart = -1
            fun flushBand(endExclusive: Int) {
                val runLen = endExclusive - runStart
                if (runStart < 0 || runLen <= 0) {
                    runStart = -1
                    return
                }
                if (runLen == 1) {
                    val hi = chartData.envMax[runStart]
                    val lo = chartData.envMin[runStart]
                    if (abs(hi - lo) > 1e-6) {
                        val cx = xFor(runStart)
                        drawLine(
                            color = bandColor,
                            start = Offset(cx, yFor(hi)),
                            end = Offset(cx, yFor(lo)),
                            strokeWidth = isolatedBandStrokePx,
                            cap = StrokeCap.Round,
                        )
                    }
                    runStart = -1
                    return
                }
                var hasSpread = false
                for (k in runStart until endExclusive) {
                    if (abs(chartData.envMax[k] - chartData.envMin[k]) > 1e-6) {
                        hasSpread = true
                        break
                    }
                }
                if (!hasSpread) {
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

            // 6. Thin per-model lines (dial unfocused curves to 0.68–0.72 alpha so consensus + spread lead)
            val modelIsolatedR = 2.dp.toPx()
            val unfocusedModelAlpha = if (colors.isDark) 0.72f else 0.68f
            for (mIdx in chartData.models.indices) {
                if (mIdx == focusedModelIdx) continue
                val model = chartData.models[mIdx]
                val mColor = colors.modelColor(model).copy(
                    alpha = if (focusedModelIdx != null) 0.22f else unfocusedModelAlpha,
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
        }

        // 8. Dedicated lightweight scrub overlay Canvas — redraws independently on every scrub drag
        //    without invalidating or repainting the static base chart grid, labels, or model paths.
        val scrubIdx = activeLocalIndex?.takeIf { it in 0 until chartData.count }
        if (scrubIdx != null) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val n = chartData.count
                if (n == 0 || scrubIdx !in 0 until n || size.width <= 1f || size.height <= 1f) return@Canvas
                val vertical = computeChartVerticalLayout(size.height, topPadPx, bottomPadPx) ?: return@Canvas
                val bounds = chartPlotBounds(size.width, yAxisWidthPx, rightPadPx, isRtl)
                val plotLeft = bounds.plotLeft
                val plotTop = vertical.first
                val plotRight = bounds.plotRight
                val plotBottom = vertical.second
                val plotWidth = bounds.plotWidth
                val plotHeight = plotBottom - plotTop
                if (plotWidth <= 1f || plotHeight <= 1f) return@Canvas

                val scale = chartData.scale
                val span = (scale.upper - scale.lower).coerceAtLeast(0.001)
                fun yFor(value: Double): Float {
                    val frac = ((value - scale.lower) / span).toFloat()
                    return (plotBottom - plotHeight * frac).coerceIn(plotTop, plotBottom)
                }

                val focusedModelIdx = focusedModel?.let { chartData.models.indexOf(it) }?.takeIf { it >= 0 }
                val sx = chartXForIndex(scrubIdx, n, plotLeft, plotWidth, isRtl)
                if (n > 1 && scrubIdx < n - 1) {
                    val scrimLeft = if (isRtl) plotLeft else sx
                    val scrimWidth = if (isRtl) (sx - plotLeft).coerceAtLeast(0f) else (plotRight - sx).coerceAtLeast(0f)
                    if (scrimWidth > 0.5f) {
                        drawRect(
                            color = colors.paper.copy(alpha = 0.56f),
                            topLeft = Offset(scrimLeft, plotTop),
                            size = Size(scrimWidth, plotHeight),
                        )
                    }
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
                        scrubDiamondPath.rewind()
                        scrubDiamondPath.moveTo(sx, gy - r)
                        scrubDiamondPath.lineTo(sx + r, gy)
                        scrubDiamondPath.lineTo(sx, gy + r)
                        scrubDiamondPath.lineTo(sx - r, gy)
                        scrubDiamondPath.close()
                        drawPath(scrubDiamondPath, color = colors.paper)
                        drawPath(scrubDiamondPath, color = gustTint, style = scrubGustStroke)
                    }
                }
            }
        }

        // Minimal inline gust legend badge (trailing top corner inside plot — never collides with Y-axis in LTR or RTL)
        if (metric == MetricKind.WIND && chartData.hasGusts) {
            val isLargeFont = density.fontScale >= 1.5f
            val legendDiamond = remember { Path() }
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 10.dp, top = 2.dp)
                    .clip(CircleShape)
                    .background(colors.paper.copy(alpha = 0.85f))
                    .padding(
                        horizontal = if (isLargeFont) 8.dp else 6.dp,
                        vertical = if (isLargeFont) 3.dp else 2.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isLargeFont) 7.dp else 5.dp),
            ) {
                Canvas(
                    modifier = Modifier.size(
                        width = if (isLargeFont) 20.dp else 14.dp,
                        height = if (isLargeFont) 12.dp else 8.dp,
                    ),
                ) {
                    val cy = size.height / 2f
                    drawLine(
                        color = colors.softInk.copy(alpha = 0.7f),
                        start = Offset(0f, cy),
                        end = Offset(size.width, cy),
                        strokeWidth = (if (isLargeFont) 1.5.dp else 1.25.dp).toPx(),
                        pathEffect = legendDashEffect,
                    )
                    val r = (if (isLargeFont) 3.5.dp else 2.6.dp).toPx()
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
 * Computes subtle leading/trailing edge-fade opacities for the 5-tab Models metric switcher.
 * Returns `(0f, 0f)` whenever all 5 tabs fit without horizontal scrolling or before initial layout.
 */
internal fun modelsMetricTabEdgeFadeAlphas(
    scrollValue: Int,
    maxScrollValue: Int,
    fadeRampPx: Float = 24f,
): Pair<Float, Float> {
    if (maxScrollValue <= 0 || maxScrollValue == Int.MAX_VALUE || fadeRampPx <= 0f) return 0f to 0f
    val clamped = scrollValue.coerceIn(0, maxScrollValue)
    val startAlpha = (clamped / fadeRampPx).coerceIn(0f, 1f)
    val endAlpha = ((maxScrollValue - clamped) / fadeRampPx).coerceIn(0f, 1f)
    return startAlpha to endAlpha
}

/**
 * Width (in dp) of the smooth 4-stop horizontal overflow edge-fade cue on [ChartThumbControls].
 * Scales cleanly at large font scales so overflowing trailing tabs (`Clouds` / `Humidity`)
 * dissolve into the paper surface before the clip edge on 360dp 2.0x displays.
 */
internal fun modelsMetricTabFadeWidthDp(fontScale: Float): Float {
    val safeFont = if (fontScale.isFinite()) fontScale.coerceIn(1f, 2.5f) else 1f
    return (38f + (safeFont - 1f) * 14f).coerceIn(38f, 52f)
}

/**
 * Pure layout decision for [ChartThumbControls]: switches from the horizontal underline strip
 * to a balanced 2-column soft-wash grid on narrow phone widths (`availableWidthDp < 500`) at
 * large accessibility font scales (`fontScale >= 1.8f`) so trailing metrics (`Clouds`, `Humidity`)
 * never fade or clip off-screen, while preserving the single-row horizontal bar at normal scales
 * (`1.0x`), intermediate scales (`1.5x` with Pass #23 4-stop fade), and unfolded/wide layouts.
 */
internal fun shouldUseModelsMetricGrid(
    availableWidthDp: Float,
    fontScale: Float,
): Boolean {
    if (!availableWidthDp.isFinite() || !fontScale.isFinite()) return false
    return availableWidthDp < 500f && fontScale >= 1.8f
}

/**
 * Computes the horizontal scroll offset to center a tab inside a Compose `horizontalScroll` Row.
 * In RTL, `positionInParent().x` runs left-to-right while `scrollState.value == 0` anchors the
 * physical right edge, so the target offset must be mirrored around `maxScrollPx`.
 */
internal fun computeMetricTabScrollTargetPx(
    leftPx: Int,
    widthPx: Int,
    viewportWidthPx: Int,
    maxScrollPx: Int,
    isRtl: Boolean,
): Int {
    if (maxScrollPx <= 0 || viewportWidthPx <= 0) return 0
    val ltrTarget = (leftPx + widthPx / 2 - viewportWidthPx / 2).coerceIn(0, maxScrollPx)
    return if (isRtl) (maxScrollPx - ltrTarget).coerceIn(0, maxScrollPx) else ltrTarget
}

/**
 * Thumb-zone controls positioned directly beneath the chart:
 * - Minimalist underline word switcher (`Temp / Wind / Rain / Clouds / Humidity`), adapting to a
 *   balanced 2-column soft-wash grid on narrow `>= 1.8x` displays so every metric stays unclipped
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
    activeModelCount: Int = enabledModelCount,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val useMetricGrid = shouldUseModelsMetricGrid(
                availableWidthDp = maxWidth.value,
                fontScale = density.fontScale,
            )
            if (useMetricGrid) {
                ModelsMetricAdaptiveGrid(
                    selectedMetric = selectedMetric,
                    onSelectMetric = { metric ->
                        if (metric != selectedMetric) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectMetric(metric)
                        }
                    },
                )
            } else {
                // Underline word switcher with smooth 4-stop horizontal overflow edge-fade cue
                val metricScrollState = rememberScrollState()
                val tabBoundsPx = remember { mutableStateMapOf<MetricKind, Pair<Int, Int>>() }
                val tabPadX = if (maxWidth < 310.dp && density.fontScale < 1.25f) 6.dp else 8.dp
                val fadeWidthDp = modelsMetricTabFadeWidthDp(density.fontScale).dp
                val viewportWidthPx = with(density) { maxWidth.roundToPx() }
                val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                val selectedBounds = tabBoundsPx[selectedMetric]
                LaunchedEffect(selectedMetric, selectedBounds, metricScrollState.maxValue, viewportWidthPx, isRtl) {
                    if (metricScrollState.maxValue > 0 && selectedBounds != null) {
                        val (leftPx, widthPx) = selectedBounds
                        val target = computeMetricTabScrollTargetPx(
                            leftPx = leftPx,
                            widthPx = widthPx,
                            viewportWidthPx = viewportWidthPx,
                            maxScrollPx = metricScrollState.maxValue,
                            isRtl = isRtl,
                        )
                        metricScrollState.animateScrollTo(target)
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawWithContent {
                            drawContent()
                            val (startAlpha, endAlpha) = modelsMetricTabEdgeFadeAlphas(
                                scrollValue = metricScrollState.value,
                                maxScrollValue = metricScrollState.maxValue,
                            )
                            val fadeW = fadeWidthDp.toPx().coerceAtMost(size.width * 0.28f)
                            val isRtl = layoutDirection == LayoutDirection.Rtl
                            if (startAlpha > 0.01f) {
                                val leftX = if (isRtl) size.width - fadeW else 0f
                                val startStops = if (isRtl) {
                                    arrayOf(
                                        0.00f to Color.Transparent,
                                        0.45f to colors.paper.copy(alpha = 0.58f * startAlpha),
                                        0.84f to colors.paper.copy(alpha = startAlpha),
                                        1.00f to colors.paper.copy(alpha = startAlpha),
                                    )
                                } else {
                                    arrayOf(
                                        0.00f to colors.paper.copy(alpha = startAlpha),
                                        0.16f to colors.paper.copy(alpha = startAlpha),
                                        0.55f to colors.paper.copy(alpha = 0.58f * startAlpha),
                                        1.00f to Color.Transparent,
                                    )
                                }
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colorStops = startStops,
                                        startX = leftX,
                                        endX = leftX + fadeW,
                                    ),
                                    topLeft = Offset(leftX, 0f),
                                    size = Size(fadeW, size.height),
                                )
                            }
                            if (endAlpha > 0.01f) {
                                val leftX = if (isRtl) 0f else size.width - fadeW
                                val endStops = if (isRtl) {
                                    arrayOf(
                                        0.00f to colors.paper.copy(alpha = endAlpha),
                                        0.16f to colors.paper.copy(alpha = endAlpha),
                                        0.55f to colors.paper.copy(alpha = 0.58f * endAlpha),
                                        1.00f to Color.Transparent,
                                    )
                                } else {
                                    arrayOf(
                                        0.00f to Color.Transparent,
                                        0.45f to colors.paper.copy(alpha = 0.58f * endAlpha),
                                        0.84f to colors.paper.copy(alpha = endAlpha),
                                        1.00f to colors.paper.copy(alpha = endAlpha),
                                    )
                                }
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colorStops = endStops,
                                        startX = leftX,
                                        endX = leftX + fadeW,
                                    ),
                                    topLeft = Offset(leftX, 0f),
                                    size = Size(fadeW, size.height),
                                )
                            }
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(metricScrollState)
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MetricKind.entries.forEach { metric ->
                            val isSelected = metric == selectedMetric
                            Column(
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .onGloballyPositioned { coords ->
                                        tabBoundsPx[metric] = coords.positionInParent().x.roundToInt() to coords.size.width
                                    }
                                    .clip(RoundedCornerShape(10.dp))
                                    .semantics {
                                        selected = isSelected
                                        contentDescription = metric.spokenName
                                    }
                                    .clickable(
                                        role = Role.Tab,
                                        onClick = {
                                            if (!isSelected) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onSelectMetric(metric)
                                            }
                                        },
                                    )
                                    .padding(horizontal = tabPadX, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    text = metric.label,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = if (isSelected) colors.ink else colors.softInk,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Box(
                                    modifier = Modifier
                                        .width(24.dp)
                                        .height(2.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) colors.ink else Color.Transparent),
                                )
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.hairline)

        // Quick Models filter + Share actions (48dp touch targets; wraps cleanly at 2x font)
        val isLargeActionFont = density.fontScale >= 1.5f
        val actionGlyphSize = if (isLargeActionFont) 19.dp else 15.dp
        val actionGlyphGap = if (isLargeActionFont) 9.dp else 7.dp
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
                horizontalArrangement = Arrangement.spacedBy(actionGlyphGap),
            ) {
                SlidersGlyph(color = colors.ink, size = actionGlyphSize)
                val countSuffix = if (activeModelCount in 1 until enabledModelCount) {
                    "$activeModelCount/$enabledModelCount"
                } else {
                    "$enabledModelCount"
                }
                Text(
                    text = "${stringResource(R.string.action_models)} ($countSuffix)",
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
                horizontalArrangement = Arrangement.spacedBy(actionGlyphGap),
            ) {
                ShareGlyph(color = colors.softInk, size = actionGlyphSize)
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

/**
 * Balanced 2-column adaptive metric grid inside a single borderless soft-wash track for narrow
 * phone widths at large accessibility font scales (`>= 1.8x`). Keeps all 5 metrics (`Temp`, `Wind`,
 * `Rain`, `Clouds`, and full-width `Humidity` bottom row) immediately legible and tappable with
 * `>= 48dp` targets and crisp Light / OLED `#000000` Dark active contrast.
 */
@Composable
private fun ModelsMetricAdaptiveGrid(
    selectedMetric: MetricKind,
    onSelectMetric: (MetricKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val trackShape = RoundedCornerShape(12.dp)
    val tileShape = RoundedCornerShape(9.dp)
    val activeTileBg = if (colors.isDark) colors.strongWash else colors.paper
    val activeTileBorder = if (colors.isDark) Color.Transparent else colors.strongLine.copy(alpha = 0.45f)
    val rows = remember { MetricKind.entries.chunked(2) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(trackShape)
            .background(colors.wash)
            .padding(3.dp)
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        rows.forEach { rowMetrics ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                rowMetrics.forEach { metric ->
                    val isSelected = metric == selectedMetric
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(tileShape)
                            .background(if (isSelected) activeTileBg else Color.Transparent)
                            .then(
                                if (isSelected && !colors.isDark) {
                                    Modifier.border(0.75.dp, activeTileBorder, tileShape)
                                } else {
                                    Modifier
                                },
                            )
                            .semantics {
                                selected = isSelected
                                contentDescription = metric.spokenName
                            }
                            .clickable(
                                role = Role.Tab,
                                onClick = { onSelectMetric(metric) },
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = metric.label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (isSelected) colors.ink else colors.softInk,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
