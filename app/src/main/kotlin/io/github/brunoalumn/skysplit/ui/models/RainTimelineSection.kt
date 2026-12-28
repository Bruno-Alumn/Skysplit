package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PrecipitationTotals24h
import io.github.brunoalumn.skysplit.core.model.RainTimeline
import io.github.brunoalumn.skysplit.core.model.RainTimelineRow
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import kotlin.math.floor
import kotlin.math.sqrt

internal data class RainCapsuleMetrics(
    val widthPx: Float,
    val heightPx: Float,
    val alpha: Float,
)

/**
 * Computes bounded raindrop capsule dimensions safe even on ultra-narrow split-screen/cover
 * columns or tiny heights where `minDropWPx > dropMaxW` or `minDropHPx > maxH`.
 */
internal fun computeRainLabelColumnWidthDp(
    maxMeasuredLabelWidthDp: Float,
    fontScale: Float,
): Float {
    val safeFont = if (fontScale.isFinite()) fontScale.coerceIn(1f, 2.5f) else 1f
    val safeMeasured = if (maxMeasuredLabelWidthDp.isFinite()) maxMeasuredLabelWidthDp.coerceAtLeast(0f) else 0f
    // Dot (7dp) + spacing (6dp) + breathing room (5dp) = 18dp
    val needed = safeMeasured + 18f
    val fallback = 74f * safeFont.coerceIn(1f, 1.55f)
    return maxOf(74f, fallback, needed).coerceAtMost(132f)
}

internal fun computeRainStripRowHeightDp(
    measuredLabelHeightDp: Float,
    fontScale: Float,
): Float {
    val safeFont = if (fontScale.isFinite()) fontScale.coerceIn(1f, 2.5f) else 1f
    val safeMeasured = if (measuredLabelHeightDp.isFinite()) measuredLabelHeightDp.coerceAtLeast(0f) else 0f
    return maxOf(22f * safeFont.coerceIn(1f, 1.65f), safeMeasured + 6f)
}

internal fun computeRainCapsuleMetrics(
    colWidthPx: Float,
    canvasHeightPx: Float,
    gapPx: Float,
    verticalPadPx: Float,
    minDropHPx: Float,
    minDropWPx: Float,
    mm: Double,
): RainCapsuleMetrics? {
    if (!colWidthPx.isFinite() || !canvasHeightPx.isFinite() || colWidthPx <= 1f || canvasHeightPx <= 1f) {
        return null
    }
    if (!mm.isFinite() || mm < 0.095) return null
    val maxH = (canvasHeightPx - verticalPadPx).coerceAtLeast(1f)
    val cellInnerW = (colWidthPx - gapPx * 2f).coerceAtLeast(1f)
    val dropMaxW = minOf(cellInnerW, maxH * 1.4f).coerceAtLeast(1f)
    val intensity = sqrt((mm / 6.0).coerceIn(0.0, 1.0)).toFloat()
    val safeMinH = minOf(minDropHPx.coerceAtLeast(1f), maxH)
    val safeMinW = minOf(minDropWPx.coerceAtLeast(1f), dropMaxW)
    val dropH = (maxH * (0.28f + 0.72f * intensity)).coerceIn(safeMinH, maxH)
    val dropW = (dropMaxW * (0.62f + 0.38f * intensity)).coerceIn(safeMinW, dropMaxW)
    val alpha = (0.38f + 0.62f * intensity).coerceIn(0.35f, 1f)
    return RainCapsuleMetrics(widthPx = dropW, heightPx = dropH, alpha = alpha)
}

internal fun rainStripCellLeftPx(
    hourIndex: Int,
    hourCount: Int,
    widthPx: Float,
    isRtl: Boolean = false,
): Float {
    val safeCount = hourCount.coerceAtLeast(1)
    val safeW = if (widthPx.isFinite()) widthPx.coerceAtLeast(0f) else 0f
    val colW = safeW / safeCount
    val clamped = hourIndex.coerceIn(0, safeCount - 1)
    return if (isRtl) safeW - (clamped + 1) * colW else clamped * colW
}

internal fun rainStripHourForX(
    xPx: Float,
    widthPx: Float,
    hourCount: Int,
    isRtl: Boolean = false,
): Int? {
    if (hourCount <= 0 || !xPx.isFinite() || !widthPx.isFinite() || widthPx <= 0f) return null
    val normalized = if (isRtl) (widthPx - xPx) / widthPx else xPx / widthPx
    return floor(normalized.coerceIn(0f, 1f) * hourCount).toInt().coerceIn(0, hourCount - 1)
}

internal fun buildRainTimelineRowA11ySummary(
    row: RainTimelineRow,
    startMillis: Long,
    hourCount: Int,
    timeZoneId: String,
    use24Hour: Boolean,
    precipUnit: PrecipUnit,
): String {
    val wetHours = ArrayList<Int>(hourCount)
    var peakMm = 0.0
    var missingCount = 0
    for (i in 0 until hourCount) {
        val v = row.hourlyAmountsMm.getOrNull(i)
        when {
            v == null || !v.isFinite() -> missingCount++
            v >= 0.095 -> {
                wetHours.add(i)
                if (v > peakMm) peakMm = v
            }
        }
    }
    return buildString {
        append(row.model.displayName)
        append(": ")
        if (wetHours.isEmpty()) {
            append("dry for ${Formatters.formatCount(hourCount, "hour", "hours")}")
        } else {
            val firstStr = formatClockTime(startMillis + wetHours.first() * 3_600_000L, timeZoneId, use24Hour)
            val lastStr = formatClockTime(startMillis + (wetHours.last() + 1) * 3_600_000L, timeZoneId, use24Hour)
            val peakRate = "${formatAccumulationBare(peakMm, precipUnit)} ${precipUnit.symbol}/h"
            append("rain from $firstStr to $lastStr (${Formatters.formatCount(wetHours.size, "hour", "hours")}, peak $peakRate)")
        }
        if (missingCount > 0) {
            append(", no data for ${Formatters.formatCount(missingCount, "hour", "hours")}")
        }
    }
}

internal fun buildRainDryRowA11ySummary(modelCount: Int, headline: String): String {
    val fallback = if (modelCount == 1) {
        "1 model dry for 24 hours"
    } else {
        "All ${Formatters.formatCount(modelCount, "model", "models")} dry for 24 hours"
    }
    val text = headline.ifBlank { fallback }
    return "Rain timeline: $text"
}

/**
 * 24-hour per-model raindrop timeline.
 * Collapses cleanly to a single quiet line when all models agree on dry weather.
 * Tapping any hour jumps the multi-model chart to that hour.
 */
@Composable
fun RainTimelineSection(
    comparison: ComparisonData,
    activeGlobalHourIndex: Int?,
    use24Hour: Boolean,
    onSelectHour: (Int) -> Unit,
    modifier: Modifier = Modifier,
    precipUnit: PrecipUnit = PrecipUnit.MM,
) {
    val timeline = comparison.rainTimeline ?: return
    if (timeline.rows.isEmpty()) return

    val colors = LocalSkysplitColors.current
    val resolvedHeadline = remember(comparison.hourly, comparison.models, comparison.city.timeZoneId, use24Hour) {
        formatRainTimelineHeadline(comparison, use24Hour)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.rain_timeline).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                ),
                color = colors.softInk,
                maxLines = 1,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .semantics { heading() },
            )
            if (activeGlobalHourIndex != null && activeGlobalHourIndex in 0 until timeline.hourCount) {
                val h = comparison.hourly.getOrNull(activeGlobalHourIndex)
                if (h != null) {
                    val label = "${formatClockTime(h.epochMillis, comparison.city.timeZoneId, use24Hour)} · ${h.rainyModelCount}/${h.rainReportingModelCount} rain"
                    Text(
                        text = bindNonBreakingWeatherUnits(label),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.softInk,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (timeline.isDry) {
            // Collapse cleanly to one quiet editorial line when all models are dry
            val fallbackDry = if (timeline.rows.size == 1) {
                "1 model dry for 24\u00A0h"
            } else {
                "All ${Formatters.formatCount(timeline.rows.size, "model", "models")} dry for 24\u00A0h"
            }
            val dryText = resolvedHeadline.ifBlank { fallbackDry }
            val dryA11y = remember(timeline.rows.size, resolvedHeadline) {
                buildRainDryRowA11ySummary(timeline.rows.size, resolvedHeadline)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {
                        contentDescription = dryA11y
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val dryGlyphT = ((LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
                RainDropGlyph(color = colors.softInk, filled = false, size = (13f + 5f * dryGlyphT).dp)
                Text(
                    text = dryText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.softInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            if (resolvedHeadline.isNotBlank()) {
                Text(
                    text = bindNonBreakingWeatherUnits(resolvedHeadline),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            RainStripsBlock(
                timeline = timeline,
                timeZoneId = comparison.city.timeZoneId,
                use24Hour = use24Hour,
                precipUnit = precipUnit,
                selectedHour = activeGlobalHourIndex?.takeIf { it in 0 until timeline.hourCount },
                onSelectHour = onSelectHour,
            )

            timeline.totals24h?.let { totals ->
                PrecipitationTotalsSplitBar(
                    totals = totals,
                    precipUnit = precipUnit,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrecipitationTotalsSplitBar(
    totals: PrecipitationTotals24h,
    precipUnit: PrecipUnit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val snowColor = if (colors.isDark) Color(0xFF9ACCF8) else Color(0xFF5D92C2)
    val snowHatchColor = if (colors.isDark) Color(0xFF0A0D12).copy(alpha = 0.42f) else Color.White.copy(alpha = 0.55f)

    val totalText = formatAccumulation(totals.medianTotalMm, precipUnit)
    val rangeText = if (totals.modelCount >= 2 && totals.maxTotalMm - totals.minTotalMm >= 0.1) {
        "(${formatAccumulationBare(totals.minTotalMm, precipUnit)}–${formatAccumulation(totals.maxTotalMm, precipUnit)})"
    } else {
        null
    }

    val rainText = if (totals.hasRain) "Rain ${formatAccumulation(totals.rainMm, precipUnit)}" else null
    val snowText = if (totals.hasSnow) {
        val depthText = formatSnowDepth(totals.estimatedSnowCm, precipUnit)
        val liquidText = formatAccumulation(totals.snowWaterEqMm, precipUnit)
        "Snow ~$depthText ($liquidText liquid)"
    } else {
        null
    }

    val spokenDescription = buildString {
        append("24-hour accumulated precipitation: median $totalText")
        if (rangeText != null) append(", model range ${rangeText.trim('(', ')')}")
        if (rainText != null) append(". $rainText")
        if (snowText != null) append(". $snowText")
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = spokenDescription
            },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = "24\u00A0h accumulation",
                style = MaterialTheme.typography.labelMedium,
                color = colors.softInk,
                modifier = Modifier.padding(end = 12.dp),
            )
            Text(
                text = bindNonBreakingWeatherUnits(if (rangeText != null) "$totalText $rangeText" else totalText),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (totals.medianTotalMm.isFinite() && totals.medianTotalMm >= 0.05) {
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
            ) {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f) return@Canvas

                drawRect(color = colors.wash, size = size)

                val gapPx = if (totals.hasRain && totals.hasSnow) 2.dp.toPx() else 0f
                val usableW = (w - gapPx).coerceAtLeast(0f)
                val rainShare = totals.rainShare.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
                val snowShare = totals.snowShare.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
                val rainW = usableW * rainShare
                val snowW = (usableW * snowShare).coerceAtMost((usableW - rainW).coerceAtLeast(0f))

                val rainLeft = if (isRtl) (w - rainW).coerceAtLeast(0f) else 0f
                if (rainW > 0.5f) {
                    drawRect(
                        color = colors.rainColor,
                        topLeft = Offset(rainLeft, 0f),
                        size = Size(rainW, h),
                    )
                }
                if (snowW > 0.5f) {
                    val snowLeft = if (isRtl) {
                        val trailingOffset = if (rainW > 0.5f) rainW + gapPx else 0f
                        (w - trailingOffset - snowW).coerceAtLeast(0f)
                    } else {
                        if (rainW > 0.5f) rainW + gapPx else 0f
                    }
                    clipRect(left = snowLeft, top = 0f, right = (snowLeft + snowW).coerceAtMost(w), bottom = h) {
                        drawRect(
                            color = snowColor,
                            topLeft = Offset(snowLeft, 0f),
                            size = Size(snowW, h),
                        )
                        val step = 6.dp.toPx()
                        var x = snowLeft - h
                        while (x < snowLeft + snowW + h) {
                            drawLine(
                                color = snowHatchColor,
                                start = Offset(x, h),
                                end = Offset(x + h, 0f),
                                strokeWidth = 1.1.dp.toPx(),
                            )
                            x += step
                        }
                    }
                }
            }
        }

        val splitDotSize = (7f + 3f * ((LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)).dp
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (rainText != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(splitDotSize)
                            .clip(CircleShape)
                            .background(colors.rainColor),
                    )
                    Text(
                        text = bindNonBreakingWeatherUnits(rainText),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.softInk,
                    )
                }
            }
            if (snowText != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(splitDotSize)
                            .clip(RoundedCornerShape(1.5.dp))
                            .background(snowColor),
                    )
                    Text(
                        text = bindNonBreakingWeatherUnits(snowText),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.softInk,
                    )
                }
            }
            if (totals.medianTotalMm < 0.05 && rangeText != null) {
                Text(
                    text = "Minority precipitation signal across ${Formatters.formatCount(totals.modelCount, "model", "models")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                )
            }
        }
    }
}

private fun formatAccumulationBare(mm: Double, unit: PrecipUnit): String {
    if (!mm.isFinite()) return "--"
    val safe = mm.coerceAtLeast(0.0)
    return when (unit) {
        PrecipUnit.MM -> Formatters.formatNumber(safe, if (safe >= 10.0) 0 else 1)
        PrecipUnit.INCHES -> Formatters.formatNumber(safe / 25.4, 2)
    }
}

private fun formatAccumulation(mm: Double, unit: PrecipUnit): String =
    "${formatAccumulationBare(mm, unit)} ${unit.symbol}"

private fun formatSnowDepth(cm: Double, unit: PrecipUnit): String {
    if (!cm.isFinite()) return "--"
    val safe = cm.coerceAtLeast(0.0)
    return when (unit) {
        PrecipUnit.MM -> "${Formatters.formatNumber(safe, if (safe >= 10.0) 0 else 1)} cm"
        PrecipUnit.INCHES -> {
            val inches = safe / 2.54
            "${Formatters.formatNumber(inches, if (inches >= 10.0) 0 else 1)} in"
        }
    }
}

@Composable
private fun RainStripsBlock(
    timeline: RainTimeline,
    timeZoneId: String,
    use24Hour: Boolean,
    precipUnit: PrecipUnit,
    selectedHour: Int?,
    onSelectHour: (Int) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val textMeasurer = rememberTextMeasurer()

    val hourCount = timeline.hourCount.coerceAtLeast(1)
    val rowLabelStyle = MaterialTheme.typography.labelSmall
    val (labelColWidth, rowHeight) = remember(timeline.rows, rowLabelStyle, density) {
        var maxLabelWPx = 0
        var maxLabelHPx = 0
        for (r in timeline.rows) {
            val m = textMeasurer.measure(r.model.shortName, rowLabelStyle)
            if (m.size.width > maxLabelWPx) maxLabelWPx = m.size.width
            if (m.size.height > maxLabelHPx) maxLabelHPx = m.size.height
        }
        val widthDp = computeRainLabelColumnWidthDp(
            maxMeasuredLabelWidthDp = with(density) { maxLabelWPx.toDp().value },
            fontScale = density.fontScale,
        ).dp
        val heightDp = computeRainStripRowHeightDp(
            measuredLabelHeightDp = with(density) { maxLabelHPx.toDp().value },
            fontScale = density.fontScale,
        ).dp
        widthDp to heightDp
    }
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(4f, 3f), 0f) }
    val missingStroke = remember(density, dashEffect) {
        with(density) { Stroke(width = 0.8.dp.toPx(), pathEffect = dashEffect) }
    }
    val selectedStroke = remember(density) {
        with(density) { Stroke(width = 1.25.dp.toPx()) }
    }

    val currentHourCount by rememberUpdatedState(hourCount)
    val currentIsRtl by rememberUpdatedState(isRtl)
    val currentOnSelect by rememberUpdatedState(onSelectHour)

    val axisStyle = MaterialTheme.typography.labelSmall.copy(
        color = colors.softInk,
        fontFeatureSettings = "tnum",
    )
    val dayAxisStyle = MaterialTheme.typography.labelSmall.copy(
        fontWeight = FontWeight.SemiBold,
        color = colors.ink,
        fontFeatureSettings = "tnum",
    )
    val axisHeightDp = remember(axisStyle, density) {
        with(density) { (textMeasurer.measure("Now", axisStyle).size.height + 6).toDp() }
    }

    val measuredAxisLabels = remember(timeline.startMillis, hourCount, timeZoneId, use24Hour, axisStyle, dayAxisStyle, density) {
        (0 until hourCount).map { hour ->
            val millis = timeline.startMillis + hour * 3_600_000L
            val hod = localHourOfDay(millis, timeZoneId)
            val pair = when {
                hour == 0 -> Pair("Now", false)
                hour >= 3 && hod == 0 -> Pair(formatWeekday(millis, timeZoneId, short = true), true)
                hour >= 3 && hod % 3 == 0 -> Pair(formatHourShort(millis, timeZoneId, use24Hour), false)
                else -> Pair(null, false)
            }
            pair.first?.let { textMeasurer.measure(it, if (pair.second) dayAxisStyle else axisStyle) }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                timeline.rows.forEach { row ->
                    key(row.model) {
                        val firstRainHour = remember(row.hourlyAmountsMm) {
                            row.hourlyAmountsMm.indexOfFirst { it != null && it.isFinite() && it >= 0.095 }.takeIf { it >= 0 }
                        }
                        val spokenRowSummary = remember(row, timeline.startMillis, hourCount, timeZoneId, use24Hour, precipUnit) {
                            buildRainTimelineRowA11ySummary(
                                row = row,
                                startMillis = timeline.startMillis,
                                hourCount = hourCount,
                                timeZoneId = timeZoneId,
                                use24Hour = use24Hour,
                                precipUnit = precipUnit,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(rowHeight)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = spokenRowSummary
                                    if (firstRainHour != null) {
                                        customActions = listOf(
                                            CustomAccessibilityAction("Jump to first rain hour") {
                                                currentOnSelect(firstRainHour)
                                                true
                                            },
                                        )
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val rowDotSize = (7f + 3f * ((density.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)).dp
                            Row(
                                modifier = Modifier.width(labelColWidth),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(rowDotSize)
                                        .clip(CircleShape)
                                        .background(colors.modelColor(row.model)),
                                )
                                Text(
                                    text = row.model.shortName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.softInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Canvas(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(rowHeight)
                                    .pointerInput(Unit) {
                                        detectTapGestures { offset ->
                                            val idx = rainStripHourForX(
                                                xPx = offset.x,
                                                widthPx = size.width.toFloat(),
                                                hourCount = currentHourCount,
                                                isRtl = currentIsRtl,
                                            )
                                            if (idx != null) currentOnSelect(idx)
                                        }
                                    },
                            ) {
                                if (size.width <= 1f || size.height <= 1f) return@Canvas
                                val colW = size.width / hourCount
                                val gapX = 1.dp.toPx().coerceAtMost(colW * 0.25f)
                                val verticalPadPx = 4.dp.toPx().coerceAtMost(size.height * 0.4f)
                                val maxH = (size.height - verticalPadPx).coerceAtLeast(1f)
                                val cellInnerW = (colW - gapX * 2f).coerceAtLeast(1f)
                                val dropMaxW = minOf(cellInnerW, maxH * 1.4f).coerceAtLeast(1f)
                                val minDropHPx = 4.dp.toPx()
                                val minDropWPx = 2.5.dp.toPx()
                                val dryColor = colors.ink.copy(alpha = if (colors.isDark) 0.14f else 0.09f)

                                for (i in 0 until hourCount) {
                                    val mm = row.hourlyAmountsMm.getOrNull(i)
                                    val cellLeft = rainStripCellLeftPx(i, hourCount, size.width, isRtl) + gapX
                                    val cx = cellLeft + cellInnerW / 2f

                                    if (mm == null || !mm.isFinite()) {
                                        val missPad = 3.dp.toPx().coerceAtMost(size.height * 0.25f)
                                        drawRoundRect(
                                            color = colors.strongLine.copy(alpha = 0.6f),
                                            topLeft = Offset(cx - dropMaxW / 2f, missPad),
                                            size = Size(dropMaxW, (size.height - missPad * 2f).coerceAtLeast(1f)),
                                            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                                            style = missingStroke,
                                        )
                                    } else if (mm < 0.095) {
                                        // Quiet dry dash
                                        val dryH = minOf(2.dp.toPx(), maxH)
                                        val dryBottomPad = 3.dp.toPx().coerceAtMost((size.height - dryH).coerceAtLeast(0f))
                                        drawRoundRect(
                                            color = dryColor,
                                            topLeft = Offset(cx - dropMaxW / 2f, (size.height - dryH - dryBottomPad).coerceAtLeast(0f)),
                                            size = Size(dropMaxW, dryH),
                                            cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                                        )
                                    } else {
                                        // Raindrop capsule scaling cleanly in height & opacity with mm/h (clamped for 200+ mm deluge)
                                        val capsule = computeRainCapsuleMetrics(
                                            colWidthPx = colW,
                                            canvasHeightPx = size.height,
                                            gapPx = gapX,
                                            verticalPadPx = verticalPadPx,
                                            minDropHPx = minDropHPx,
                                            minDropWPx = minDropWPx,
                                            mm = mm,
                                        ) ?: continue
                                        val bottomPad = 2.dp.toPx().coerceAtMost((size.height - capsule.heightPx).coerceAtLeast(0f))
                                        drawRoundRect(
                                            color = colors.rainColor.copy(alpha = capsule.alpha),
                                            topLeft = Offset(cx - capsule.widthPx / 2f, (size.height - capsule.heightPx - bottomPad).coerceAtLeast(0f)),
                                            size = Size(capsule.widthPx, capsule.heightPx),
                                            cornerRadius = CornerRadius(capsule.widthPx / 2f, capsule.widthPx / 2f),
                                        )
                                    }
                                }

                                if (selectedHour != null && selectedHour in 0 until hourCount) {
                                    val sx = rainStripCellLeftPx(selectedHour, hourCount, size.width, isRtl)
                                    drawRoundRect(
                                        color = colors.ink.copy(alpha = 0.75f),
                                        topLeft = Offset(sx, 0.5.dp.toPx()),
                                        size = Size(colW.coerceAtLeast(2f), size.height - 1.dp.toPx()),
                                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                                        style = selectedStroke,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3-hour time axis aligned under the strips
        Row(modifier = Modifier.fillMaxWidth()) {
            Spacer(modifier = Modifier.width(labelColWidth))
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(axisHeightDp),
            ) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val colW = size.width / hourCount
                val gapPx = 6.dp.toPx()
                var lastDrawnEdge = if (isRtl) Float.POSITIVE_INFINITY else Float.NEGATIVE_INFINITY
                for (i in 0 until hourCount) {
                    val measured = measuredAxisLabels[i] ?: continue
                    val labelW = measured.size.width.toFloat()
                    val cellLeft = rainStripCellLeftPx(i, hourCount, size.width, isRtl)
                    val desiredRaw = when {
                        i == 0 && !isRtl -> 0f
                        i == 0 && isRtl -> size.width - labelW
                        else -> cellLeft + colW * 0.5f - labelW * 0.5f
                    }
                    val desiredX = clampCanvasLabelLeftPx(
                        desiredLeftPx = desiredRaw,
                        labelWidthPx = labelW,
                        preferredMinX = 0f,
                        preferredMaxX = size.width,
                        canvasWidthPx = size.width,
                    )
                    val fits = if (isRtl) {
                        desiredX + labelW <= lastDrawnEdge - gapPx
                    } else {
                        desiredX >= lastDrawnEdge + gapPx
                    }
                    if (fits) {
                        drawText(measured, topLeft = Offset(desiredX, 2.dp.toPx()))
                        lastDrawnEdge = if (isRtl) desiredX else desiredX + labelW
                    }
                }
            }
        }
    }
}
