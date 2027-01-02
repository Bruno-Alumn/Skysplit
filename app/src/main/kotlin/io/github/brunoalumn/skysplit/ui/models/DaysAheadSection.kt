package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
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
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.engine.TomorrowDelta
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.DailyModelSummary
import io.github.brunoalumn.skysplit.core.model.DailyOutlookDay
import io.github.brunoalumn.skysplit.core.model.DailySparklinePoint
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import io.github.brunoalumn.skysplit.ui.theme.thermalColor
import kotlin.math.sqrt

/**
 * Computes a shared fixed temperature column width (in dp) across all 7 rows of [DaysAheadSection]
 * so wide Imperial extremes (`−18°`, `104°`) never clip AND thermal range rails stay vertically
 * aligned to the exact pixel across every day from 1.0x to 2.0x font scale.
 */
internal fun computeDaysAheadTempColumnWidthDp(
    maxMeasuredTempWidthDp: Float,
    fontScale: Float,
    twoLine: Boolean,
): Float {
    val safeFont = if (fontScale.isFinite() && fontScale > 0f) fontScale.coerceIn(1f, 2.5f) else 1f
    val safeMeasured = if (maxMeasuredTempWidthDp.isFinite()) maxMeasuredTempWidthDp.coerceAtLeast(0f) else 0f
    val baseMin = if (twoLine) 38f * safeFont.coerceIn(1f, 1.55f) else 38f
    val maxCap = if (twoLine) 92f else 64f
    return maxOf(baseMin, safeMeasured + 4f).coerceAtMost(maxCap)
}

/**
 * 7-day "Days ahead" outlook with shared-scale thermal range bars and interactive inline
 * multi-model envelope sparkline expansion (temperature spread band, per-hour agreement ticks,
 * daily rain/snow split bar, per-model breakdown, and 1-tap focus in the main chart).
 */
@Composable
fun DaysAheadSection(
    comparison: ComparisonData,
    selectedDayIndex: Int,
    settings: AppSettings,
    onSelectDay: (Int) -> Unit,
    modifier: Modifier = Modifier,
    use24Hour: Boolean = true,
) {
    val days = comparison.days
    if (days.isEmpty()) return

    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val tzId = comparison.city.timeZoneId
    val tomorrow = remember(comparison.hourly, tzId) { TomorrowDelta.from(comparison.hourly, tzId) }
    // Another day once today is over: the index would mean another day too.
    var expandedDayIndex by rememberSaveable(comparison.city.id, days.first().endMillis) { mutableStateOf<Int?>(null) }

    val globalRange = remember(days) {
        val lo = days.mapNotNull { it.lowTempC?.min?.takeIf { v -> v.isFinite() } }.minOrNull()
        val hi = days.mapNotNull { it.highTempC?.max?.takeIf { v -> v.isFinite() } }.maxOrNull()
        if (lo != null && hi != null) Pair(lo, maxOf(hi, lo + 1.0)) else null
    }

    val lowTempStyle = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
    val highTempStyle = MaterialTheme.typography.bodySmall.copy(
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    )
    val maxMeasuredTempWidthDp = remember(days, settings.tempUnit, lowTempStyle, highTempStyle, density) {
        var maxPx = 0
        for (day in days) {
            val lo = day.lowTempC?.median?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
            val hi = day.highTempC?.median?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
            val loW = textMeasurer.measure(lo, lowTempStyle).size.width
            val hiW = textMeasurer.measure(hi, highTempStyle).size.width
            if (loW > maxPx) maxPx = loW
            if (hiW > maxPx) maxPx = hiW
        }
        with(density) { maxPx.toDp().value }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.days_ahead).uppercase(),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
            ),
            color = colors.softInk,
            maxLines = 1,
            modifier = Modifier.semantics { heading() },
        )

        tomorrow?.let {
            Text(
                text = it.text(settings.tempUnit),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                color = colors.ink,
            )
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val useTwoLineLayout = maxWidth < 300.dp || density.fontScale >= 1.25f
            val sharedTempColWidth = computeDaysAheadTempColumnWidthDp(
                maxMeasuredTempWidthDp = maxMeasuredTempWidthDp,
                fontScale = density.fontScale,
                twoLine = useTwoLineLayout,
            ).dp

            Column(modifier = Modifier.fillMaxWidth()) {
                days.forEachIndexed { idx, day ->
                    key(day.dayIndex) {
                        val isChartFocused = selectedDayIndex > 0 && selectedDayIndex == day.dayIndex
                        val isExpanded = expandedDayIndex == day.dayIndex
                        if (idx > 0) {
                            HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                        }
                        DayOutlookRow(
                            day = day,
                            isToday = idx == 0,
                            isExpanded = isExpanded,
                            isChartFocused = isChartFocused,
                            globalRange = globalRange,
                            timeZoneId = tzId,
                            settings = settings,
                            twoLine = useTwoLineLayout,
                            tempColWidth = sharedTempColWidth,
                            onClick = {
                                expandedDayIndex = if (isExpanded) null else day.dayIndex
                            },
                        )
                        AnimatedVisibility(
                            visible = isExpanded,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            DayExpandedEnvelopePanel(
                                day = day,
                                isToday = idx == 0,
                                isChartFocused = isChartFocused,
                                timeZoneId = tzId,
                                settings = settings,
                                use24Hour = use24Hour,
                                onToggleFocusChart = {
                                    val nextIndex = if (day.dayIndex == 0 || isChartFocused) 0 else day.dayIndex
                                    onSelectDay(nextIndex)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayOutlookRow(
    day: DailyOutlookDay,
    isToday: Boolean,
    isExpanded: Boolean,
    isChartFocused: Boolean,
    globalRange: Pair<Double, Double>?,
    timeZoneId: String,
    settings: AppSettings,
    twoLine: Boolean,
    tempColWidth: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val glyphT = ((LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
    val agreementDotSize = (7f + 3.5f * glyphT).dp
    val rainDropSize = (10f + 5f * glyphT).dp
    val chevronSize = (13f + 5f * glyphT).dp
    val dayName = if (isToday) "Today" else formatWeekday(day.startMillis, timeZoneId, short = true)
    val lowStr = day.lowTempC?.median?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
    val highStr = day.highTempC?.median?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
    val agrColor = colors.agreementColor(day.agreement)
    val hasRain = day.rainyModelCount > 0
    val dayFullName = if (isToday) "Today" else formatWeekday(day.startMillis, timeZoneId, short = false)
    val rowA11yDescription = buildString {
        append("$dayFullName: high $highStr, low $lowStr, ${agreementLabel(day.agreement)} agreement")
        if (day.totalModelCount > 0) {
            append(", ${day.rainyModelCount} of ${day.totalModelCount} ${Formatters.pluralize(day.totalModelCount, "model", "models")} ${if (day.totalModelCount == 1) "sees" else "see"} rain")
        }
        if (isChartFocused) append(", focused in main chart")
    }

    val rowModifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .background(if (isExpanded || isChartFocused) colors.wash else Color.Transparent)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) {
            selected = isChartFocused
            stateDescription = if (isExpanded) "Expanded" else "Collapsed"
            contentDescription = rowA11yDescription
        }
        .padding(vertical = 9.dp, horizontal = 4.dp)

    if (twoLine) {
        Column(
            modifier = rowModifier,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = dayName,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (isExpanded || isChartFocused || isToday) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Box(
                        modifier = Modifier
                            .size(agreementDotSize)
                            .clip(CircleShape)
                            .background(agrColor),
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (day.totalModelCount > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            RainDropGlyph(
                                color = if (hasRain) colors.rainColor else colors.strongLine,
                                filled = hasRain,
                                size = rainDropSize,
                            )
                            Text(
                                text = "${day.rainyModelCount}/${day.totalModelCount}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = if (hasRain) colors.rainColor else colors.softInk,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    ChevronDisclosureGlyph(
                        expanded = isExpanded,
                        color = if (isExpanded || isChartFocused) colors.ink else colors.strongLine,
                        size = chevronSize,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = lowStr,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.softInk,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.width(tempColWidth),
                )
                ThermalRangeBar(
                    day = day,
                    globalRange = globalRange,
                    modifier = Modifier
                        .weight(1f)
                        .height(10.dp),
                )
                Text(
                    text = highStr,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.ink,
                    textAlign = TextAlign.Start,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.width(tempColWidth),
                )
            }
        }
    } else {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val dayColWidth = (50f * fontScale).dp
        val rainColWidth = (40f * fontScale).dp
        Row(
            modifier = rowModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = dayName,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (isExpanded || isChartFocused || isToday) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(dayColWidth),
            )

            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(agrColor),
            )

            Row(
                modifier = Modifier.width(rainColWidth),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (day.totalModelCount > 0) {
                    RainDropGlyph(
                        color = if (hasRain) colors.rainColor else colors.strongLine,
                        filled = hasRain,
                        size = 10.dp,
                    )
                    Text(
                        text = "${day.rainyModelCount}/${day.totalModelCount}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = if (hasRain) colors.rainColor else colors.softInk,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            Text(
                text = lowStr,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = colors.softInk,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.width(tempColWidth),
            )

            ThermalRangeBar(
                day = day,
                globalRange = globalRange,
                modifier = Modifier
                    .weight(1f)
                    .height(10.dp),
            )

            Text(
                text = highStr,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = colors.ink,
                textAlign = TextAlign.Start,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.width(tempColWidth),
            )

            ChevronDisclosureGlyph(
                expanded = isExpanded,
                color = if (isExpanded || isChartFocused) colors.ink else colors.strongLine,
                size = 13.dp,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DayExpandedEnvelopePanel(
    day: DailyOutlookDay,
    isToday: Boolean,
    isChartFocused: Boolean,
    timeZoneId: String,
    settings: AppSettings,
    use24Hour: Boolean,
    onToggleFocusChart: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val locale = LocalLocale.current.platformLocale
    val dayFullName = if (isToday) "Today" else formatWeekday(day.startMillis, timeZoneId, short = false)
    val maxSpreadC = maxOf(day.highTempC?.spread ?: 0.0, day.lowTempC?.spread ?: 0.0)
    val spreadText = if (maxSpreadC >= 0.05) {
        val delta = convertTemperatureDelta(maxSpreadC, settings.tempUnit)
        "${Formatters.formatNumber(delta, 1, locale)}° spread"
    } else {
        null
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.wash.copy(alpha = if (colors.isDark) 0.55f else 0.72f))
            .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Header: Agreement summary + Focus chart pill
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.padding(end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val panelGlyphT = ((LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .size((7f + 3.5f * panelGlyphT).dp)
                        .clip(CircleShape)
                        .background(colors.agreementColor(day.agreement)),
                )
                val summaryTitle = bindNonBreakingWeatherUnits(
                    buildString {
                        append("$dayFullName · ${agreementLabel(day.agreement)}")
                        if (spreadText != null) append(" · $spreadText")
                    },
                )
                Text(
                    text = summaryTitle,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (day.dayIndex > 0 || isChartFocused) {
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onToggleFocusChart),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isChartFocused) stringResource(R.string.back_to_48h) else stringResource(R.string.focus_in_chart),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (isChartFocused) colors.paper else colors.ink,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (isChartFocused) colors.ink else colors.paper)
                            .border(0.75.dp, if (isChartFocused) colors.ink else colors.hairline, CircleShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }

        // Multi-model temperature envelope & agreement sparkline
        if (day.sparkline.size >= 2) {
            DailyEnvelopeSparkline(
                sparkline = day.sparkline,
                timeZoneId = timeZoneId,
                settings = settings,
                use24Hour = use24Hour,
                dayFullName = dayFullName,
            )
        }

        // Daily precipitation accumulation & rain/snow split bar
        DayPrecipitationSplitBlock(
            day = day,
            precipUnit = settings.precipUnit,
        )

        // Per-model compact breakdown chips
        if (day.modelSummaries.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                day.modelSummaries.forEach { summary ->
                    key(summary.model) {
                        DayModelPill(
                            summary = summary,
                            settings = settings,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DailyEnvelopeSparkline(
    sparkline: List<DailySparklinePoint>,
    timeZoneId: String,
    settings: AppSettings,
    use24Hour: Boolean,
    dayFullName: String,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val textMeasurer = rememberTextMeasurer()

    val validTemps = remember(sparkline) {
        val lo = sparkline.mapNotNull { (it.tempMinC ?: it.tempMedianC)?.takeIf { v -> v.isFinite() } }.minOrNull()
        val hi = sparkline.mapNotNull { (it.tempMaxC ?: it.tempMedianC)?.takeIf { v -> v.isFinite() } }.maxOrNull()
        if (lo != null && hi != null) Pair(lo, maxOf(hi, lo + 1.5)) else null
    }
    if (validTemps == null) return

    val maxPrecip = remember(sparkline) {
        sparkline.maxOfOrNull { pt ->
            val med = pt.precipMedianMm.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
            val mx = pt.precipMaxMm.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
            maxOf(med, mx * 0.5)
        } ?: 0.0
    }
    val snowColor = if (colors.isDark) Color(0xFF9ACCF8) else Color(0xFF5D92C2)
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.softInk)

    val topLabel = remember(validTemps.second, settings.tempUnit, labelStyle, density) {
        textMeasurer.measure(formatTemperature(validTemps.second, settings.tempUnit), labelStyle)
    }
    val bottomLabel = remember(validTemps.first, settings.tempUnit, labelStyle, density) {
        textMeasurer.measure(formatTemperature(validTemps.first, settings.tempUnit), labelStyle)
    }

    val tickIndices = remember(sparkline.size) {
        val last = sparkline.lastIndex
        when {
            last <= 3 -> listOf(0, last).distinct()
            last <= 8 -> listOf(0, last / 2, last).distinct()
            else -> listOf(0, last / 3, (last * 2) / 3, last).distinct()
        }
    }
    val measuredTicks = remember(sparkline, tickIndices, timeZoneId, use24Hour, labelStyle, density) {
        tickIndices.map { idx ->
            idx to textMeasurer.measure(
                formatHourShort(sparkline[idx].epochMillis, timeZoneId, use24Hour),
                labelStyle,
            )
        }
    }

    val bandPath = remember { Path() }
    val medianPath = remember { Path() }
    val zeroDash = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f) }
    val medianStroke = remember(density) {
        with(density) { Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round) }
    }
    val thermalGradientColors = remember(validTemps, colors) {
        listOf(colors.thermalColor(validTemps.second), colors.thermalColor(validTemps.first))
    }

    val spoken = remember(dayFullName, validTemps, settings.tempUnit) {
        val lo = formatTemperature(validTemps.first, settings.tempUnit)
        val hi = formatTemperature(validTemps.second, settings.tempUnit)
        "$dayFullName hourly multi-model temperature envelope spanning $lo to $hi across models."
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(82.dp * density.fontScale.coerceIn(1f, 1.45f))
            .semantics { contentDescription = spoken }
            .drawWithCache {
                val w = size.width
                val h = size.height
                val agreementStripH = 4.dp.toPx()
                val padTop = agreementStripH + 6.dp.toPx()
                val axisBottomH = (measuredTicks.firstOrNull()?.second?.size?.height ?: 12) + 4.dp.toPx()
                val plotBottom = (h - axisBottomH).coerceAtLeast(padTop + 10f)
                val medianBrush = Brush.verticalGradient(
                    colors = thermalGradientColors,
                    startY = padTop,
                    endY = plotBottom,
                )

                onDrawBehind {
                    if (w <= 20f || h <= padTop + axisBottomH + 8f) return@onDrawBehind

                    val axisLabelW = maxOf(topLabel.size.width, bottomLabel.size.width) + 8.dp.toPx()
                    val padRight = 6.dp.toPx()
                    val bounds = chartPlotBounds(w, axisLabelW, padRight, isRtl)
                    val plotLeft = bounds.plotLeft
                    val plotRight = bounds.plotRight
                    val plotW = bounds.plotWidth.coerceAtLeast(10f)
                    val plotH = (plotBottom - padTop).coerceAtLeast(10f)

                    val minT = validTemps.first
                    val maxT = validTemps.second
                    val spanT = (maxT - minT).coerceAtLeast(1.0)
                    val n = sparkline.size
                    val stepX = if (n > 1) plotW / (n - 1).toFloat() else plotW

                    fun xFor(i: Int): Float = chartXForIndex(i, n, plotLeft, plotW, isRtl)
                    fun yFor(tempC: Double): Float {
                        val frac = ((tempC - minT) / spanT).toFloat().coerceIn(0f, 1f)
                        return plotBottom - frac * plotH
                    }

                    // Top per-hour agreement hairline ribbon
                    val segW = (plotW / n.toFloat()).coerceAtLeast(2f)
                    for (i in 0 until n) {
                        val sx = if (isRtl) plotRight - (i + 1) * segW else plotLeft + i * segW
                        drawRoundRect(
                            color = colors.agreementColor(sparkline[i].agreement).copy(alpha = if (colors.isDark) 0.72f else 0.62f),
                            topLeft = Offset(sx + 0.5f, 1.dp.toPx()),
                            size = Size((segW - 1f).coerceAtLeast(1f), agreementStripH - 1.dp.toPx()),
                            cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()),
                        )
                    }

                    // Subtle horizontal baseline & top hairlines
                    drawLine(colors.hairline, Offset(plotLeft, padTop), Offset(plotRight, padTop), 0.75.dp.toPx())
                    drawLine(colors.hairline, Offset(plotLeft, plotBottom), Offset(plotRight, plotBottom), 0.75.dp.toPx())

                    // 0°C freezing reference line if inside the day's temperature range
                    if (0.0 in (minT + 0.2)..(maxT - 0.2)) {
                        val zy = yFor(0.0)
                        drawLine(
                            color = snowColor.copy(alpha = 0.55f),
                            start = Offset(plotLeft, zy),
                            end = Offset(plotRight, zy),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = zeroDash,
                        )
                    }

                    // Baseline rain / snow micro-capsules
                    if (maxPrecip >= 0.08) {
                        val maxBarH = (plotH * 0.34f).coerceAtLeast(1f)
                        val minBarH = minOf(3.dp.toPx(), maxBarH)
                        val maxBarW = minOf(6.dp.toPx(), plotW).coerceAtLeast(1f)
                        val minBarW = minOf(2.dp.toPx(), maxBarW)
                        val barW = (stepX * 0.52f).coerceIn(minBarW, maxBarW)
                        for (i in 0 until n) {
                            val pt = sparkline[i]
                            val mm = pt.precipMedianMm
                            if (!mm.isFinite() || mm < 0.08) continue
                            val intensity = sqrt((mm / maxOf(maxPrecip, 2.5)).coerceIn(0.0, 1.0)).toFloat()
                            val bh = (maxBarH * (0.22f + 0.78f * intensity)).coerceIn(minBarH, maxBarH)
                            val cx = xFor(i)
                            val barColor = if (pt.snowFraction.isFinite() && pt.snowFraction >= 0.5) snowColor else colors.rainColor
                            drawRoundRect(
                                color = barColor.copy(alpha = if (colors.isDark) 0.58f else 0.48f),
                                topLeft = Offset((cx - barW / 2f).coerceIn(plotLeft, (plotRight - barW).coerceAtLeast(plotLeft)), plotBottom - bh),
                                size = Size(barW, bh),
                                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                            )
                        }
                    }

                    fun hasGapBefore(i: Int): Boolean =
                        i > 0 && isChartTimeGap(sparkline[i - 1].epochMillis, sparkline[i].epochMillis)

                    // Multi-model min..max temperature spread envelope band (segmented across missing hours & time gaps)
                    val bandFillColor = colors.ink.copy(alpha = if (colors.isDark) 0.14f else 0.10f)
                    var bandStart = -1
                    fun flushSparkBand(endExclusive: Int) {
                        if (bandStart < 0 || endExclusive - bandStart < 2) {
                            bandStart = -1
                            return
                        }
                        bandPath.rewind()
                        var moved = false
                        for (k in bandStart until endExclusive) {
                            val pt = sparkline[k]
                            val hi = (pt.tempMaxC ?: pt.tempMedianC) ?: continue
                            if (!hi.isFinite()) continue
                            val x = xFor(k)
                            val y = yFor(hi)
                            if (!moved) {
                                bandPath.moveTo(x, y)
                                moved = true
                            } else {
                                bandPath.lineTo(x, y)
                            }
                        }
                        if (moved) {
                            for (k in (endExclusive - 1) downTo bandStart) {
                                val pt = sparkline[k]
                                val lo = (pt.tempMinC ?: pt.tempMedianC) ?: continue
                                if (!lo.isFinite()) continue
                                bandPath.lineTo(xFor(k), yFor(lo))
                            }
                            bandPath.close()
                            drawPath(path = bandPath, color = bandFillColor)
                        }
                        bandStart = -1
                    }
                    for (i in 0 until n) {
                        val pt = sparkline[i]
                        val hi = (pt.tempMaxC ?: pt.tempMedianC)?.takeIf { it.isFinite() }
                        val lo = (pt.tempMinC ?: pt.tempMedianC)?.takeIf { it.isFinite() }
                        if (hi != null && lo != null) {
                            if (bandStart >= 0 && hasGapBefore(i)) {
                                flushSparkBand(i)
                            }
                            if (bandStart < 0) bandStart = i
                        } else {
                            flushSparkBand(i)
                        }
                    }
                    flushSparkBand(n)

                    // Bold thermal-tinted consensus median curve (broken cleanly across missing hours & time gaps)
                    medianPath.rewind()
                    var runStart = -1
                    var runLen = 0
                    val isolatedDotR = 2.4.dp.toPx()
                    fun finishMedianRun() {
                        if (runLen == 1 && runStart >= 0) {
                            val med = sparkline[runStart].tempMedianC
                            if (med != null && med.isFinite()) {
                                drawCircle(
                                    color = colors.thermalColor(med),
                                    radius = isolatedDotR,
                                    center = Offset(xFor(runStart), yFor(med)),
                                )
                            }
                        }
                        runStart = -1
                        runLen = 0
                    }
                    for (i in 0 until n) {
                        val med = sparkline[i].tempMedianC?.takeIf { it.isFinite() }
                        if (med == null) {
                            finishMedianRun()
                            continue
                        }
                        if (runLen > 0 && hasGapBefore(i)) {
                            finishMedianRun()
                        }
                        val x = xFor(i)
                        val y = yFor(med)
                        if (runLen == 0) {
                            medianPath.moveTo(x, y)
                            runStart = i
                            runLen = 1
                        } else {
                            medianPath.lineTo(x, y)
                            runLen++
                        }
                    }
                    finishMedianRun()
                    drawPath(
                        path = medianPath,
                        brush = medianBrush,
                        style = medianStroke,
                    )

                    // Y-axis max / min temperature labels (clamped inside leading Y-axis gutter)
                    val yAxisPad = 6.dp.toPx()
                    val yAxisAvail = (bounds.yAxisRight - bounds.yAxisLeft - yAxisPad).coerceAtLeast(0f)
                    val topYPos = (padTop - topLabel.size.height * 0.25f).coerceAtLeast(0f)
                    val bottomYPos = (plotBottom - bottomLabel.size.height * 0.75f).coerceAtMost((h - bottomLabel.size.height).coerceAtLeast(0f))
                    if (topLabel.size.width <= yAxisAvail + 2f) {
                        val topX = if (isRtl) {
                            (bounds.yAxisLeft + yAxisPad).coerceIn(0f, (w - topLabel.size.width).coerceAtLeast(0f))
                        } else {
                            (bounds.yAxisRight - topLabel.size.width - yAxisPad).coerceIn(0f, (w - topLabel.size.width).coerceAtLeast(0f))
                        }
                        drawText(topLabel, topLeft = Offset(topX, topYPos))
                    }
                    if (bottomLabel.size.width <= yAxisAvail + 2f && bottomYPos >= topYPos + topLabel.size.height + 2.dp.toPx()) {
                        val bottomX = if (isRtl) {
                            (bounds.yAxisLeft + yAxisPad).coerceIn(0f, (w - bottomLabel.size.width).coerceAtLeast(0f))
                        } else {
                            (bounds.yAxisRight - bottomLabel.size.width - yAxisPad).coerceIn(0f, (w - bottomLabel.size.width).coerceAtLeast(0f))
                        }
                        drawText(bottomLabel, topLeft = Offset(bottomX, bottomYPos))
                    }

                    // X-axis hour ticks (clamped & collision-checked in visual order)
                    val tickY = plotBottom + 3.dp.toPx()
                    val tickGapPx = 4.dp.toPx()
                    var lastTickEdge = if (isRtl) Float.POSITIVE_INFINITY else Float.NEGATIVE_INFINITY
                    for ((idx, measured) in measuredTicks) {
                        val labelW = measured.size.width.toFloat()
                        val rawX = when {
                            idx == 0 && !isRtl -> plotLeft
                            idx == 0 && isRtl -> plotRight - labelW
                            idx == n - 1 && !isRtl -> plotRight - labelW
                            idx == n - 1 && isRtl -> plotLeft
                            else -> xFor(idx) - labelW / 2f
                        }
                        val clampedX = clampCanvasLabelLeftPx(
                            desiredLeftPx = rawX,
                            labelWidthPx = labelW,
                            preferredMinX = plotLeft,
                            preferredMaxX = plotRight,
                            canvasWidthPx = w,
                        )
                        val fits = if (isRtl) {
                            clampedX + labelW <= lastTickEdge - tickGapPx
                        } else {
                            clampedX >= lastTickEdge + tickGapPx
                        }
                        if (fits) {
                            drawText(measured, topLeft = Offset(clampedX, tickY))
                            lastTickEdge = if (isRtl) clampedX else clampedX + labelW
                        }
                    }
                }
            },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DayPrecipitationSplitBlock(
    day: DailyOutlookDay,
    precipUnit: PrecipUnit,
) {
    val colors = LocalSkysplitColors.current
    val glyphT = ((LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
    val snowColor = if (colors.isDark) Color(0xFF9ACCF8) else Color(0xFF5D92C2)
    val snowHatchColor = if (colors.isDark) Color(0xFF0A0D12).copy(alpha = 0.42f) else Color.White.copy(alpha = 0.55f)

    if (!day.hasAccumulation && day.rainyModelCount == 0) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RainDropGlyph(color = colors.softInk, filled = false, size = (11f + 5f * glyphT).dp)
            val dryText = when {
                day.totalModelCount <= 0 -> "Dry"
                day.totalModelCount == 1 -> "1 model dry"
                else -> "All ${Formatters.formatCount(day.totalModelCount, "model", "models")} dry"
            }
            Text(
                text = dryText,
                style = MaterialTheme.typography.labelSmall,
                color = colors.softInk,
            )
        }
        return
    }

    val env = day.precipitationEnvelopeMm
    val medianMm = env?.median ?: day.precipitationMedianMm ?: 0.0
    val totalText = formatDayAccum(medianMm, precipUnit)
    val rangeText = if (env != null && env.count >= 2 && env.max - env.min >= 0.1) {
        "(${formatDayAccumBare(env.min, precipUnit)}–${formatDayAccum(env.max, precipUnit)})"
    } else {
        null
    }
    val rainText = if (day.hasRain) "Rain ${formatDayAccum(day.rainMm, precipUnit)}" else null
    val snowText = if (day.hasSnow) {
        "Snow ~${formatDaySnowDepth(day.estimatedSnowCm, precipUnit)} (${formatDayAccum(day.snowWaterEqMm, precipUnit)} liq.)"
    } else {
        null
    }
    val snowSpoken = if (day.hasSnow) {
        "Snow about ${formatDaySnowDepth(day.estimatedSnowCm, precipUnit)}, ${formatDayAccum(day.snowWaterEqMm, precipUnit)} liquid"
    } else {
        null
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = buildString {
                    append("Daily precipitation median $totalText")
                    if (rangeText != null) append(", range ${rangeText.trim('(', ')').replace("–", " to ")}")
                    if (rainText != null) append(". $rainText")
                    if (snowSpoken != null) append(". $snowSpoken")
                }
            },
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Precipitation (${day.rainyModelCount}/${day.totalModelCount} ${Formatters.pluralize(day.totalModelCount, "model", "models")})",
                style = MaterialTheme.typography.labelSmall,
                color = colors.softInk,
                maxLines = 2,
                modifier = Modifier.padding(end = 10.dp),
            )
            Text(
                text = bindNonBreakingWeatherUnits(if (rangeText != null) "$totalText $rangeText" else totalText),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                maxLines = 2,
            )
        }

        if (medianMm >= 0.05) {
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(2.5.dp)),
            ) {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f) return@Canvas
                drawRect(color = colors.hairline, size = size)

                val gapPx = if (day.hasRain && day.hasSnow) 2.dp.toPx() else 0f
                val usableW = (w - gapPx).coerceAtLeast(0f)
                val rainShare = day.rainShare.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
                val snowShare = day.snowShare.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
                val rainW = usableW * rainShare
                val snowW = (usableW * snowShare).coerceAtMost((usableW - rainW).coerceAtLeast(0f))

                val rainLeft = if (isRtl) (w - rainW).coerceAtLeast(0f) else 0f
                if (rainW > 0.5f) {
                    drawRect(color = colors.rainColor, topLeft = Offset(rainLeft, 0f), size = Size(rainW, h))
                }
                if (snowW > 0.5f) {
                    val snowLeft = if (isRtl) {
                        val trailingOffset = if (rainW > 0.5f) rainW + gapPx else 0f
                        (w - trailingOffset - snowW).coerceAtLeast(0f)
                    } else {
                        if (rainW > 0.5f) rainW + gapPx else 0f
                    }
                    clipRect(left = snowLeft, top = 0f, right = (snowLeft + snowW).coerceAtMost(w), bottom = h) {
                        drawRect(color = snowColor, topLeft = Offset(snowLeft, 0f), size = Size(snowW, h))
                        val step = 5.5.dp.toPx()
                        var x = snowLeft - h
                        while (x < snowLeft + snowW + h) {
                            drawLine(
                                color = snowHatchColor,
                                start = Offset(x, h),
                                end = Offset(x + h, 0f),
                                strokeWidth = 1.dp.toPx(),
                            )
                            x += step
                        }
                    }
                }
            }
        }

        val legendDotSize = (6f + 3f * glyphT).dp
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (rainText != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(modifier = Modifier.size(legendDotSize).clip(CircleShape).background(colors.rainColor))
                    Text(text = bindNonBreakingWeatherUnits(rainText), style = MaterialTheme.typography.labelSmall, color = colors.softInk)
                }
            }
            if (snowText != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(modifier = Modifier.size(legendDotSize).clip(RoundedCornerShape(1.5.dp)).background(snowColor))
                    Text(text = bindNonBreakingWeatherUnits(snowText), style = MaterialTheme.typography.labelSmall, color = colors.softInk)
                }
            }
            if (medianMm < 0.05 && rangeText != null) {
                Text(
                    text = "Minority wet signal across models",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                )
            }
        }
    }
}

@Composable
private fun DayModelPill(
    summary: DailyModelSummary,
    settings: AppSettings,
) {
    val colors = LocalSkysplitColors.current
    val glyphT = ((LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
    val lo = summary.lowTempC?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
    val hi = summary.highTempC?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
    val rainPart = summary.totalPrecipMm?.takeIf { it >= 0.1 }?.let { bindNonBreakingWeatherUnits(formatDayAccum(it, settings.precipUnit)) }

    Row(
        modifier = Modifier
            .padding(end = 6.dp, top = 2.dp, bottom = 2.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy((4.5f + 1.5f * glyphT).dp),
    ) {
        Box(
            modifier = Modifier
                .size((6f + 3f * glyphT).dp)
                .clip(CircleShape)
                .background(colors.modelColor(summary.model)),
        )
        Text(
            text = summary.model.shortName,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = colors.ink,
            maxLines = 1,
        )
        Text(
            text = "$lo/$hi",
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = colors.softInk,
            maxLines = 1,
            softWrap = false,
        )
        if (rainPart != null) {
            Text(
                text = rainPart,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                color = colors.rainColor,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

private fun formatDayAccumBare(mm: Double, unit: PrecipUnit): String {
    if (!mm.isFinite()) return "--"
    val safe = mm.coerceAtLeast(0.0)
    return when (unit) {
        PrecipUnit.MM -> Formatters.formatNumber(safe, if (safe >= 10.0) 0 else 1)
        PrecipUnit.INCHES -> Formatters.formatNumber(safe / 25.4, 2)
    }
}

private fun formatDayAccum(mm: Double, unit: PrecipUnit): String =
    "${formatDayAccumBare(mm, unit)} ${unit.symbol}"

private fun formatDaySnowDepth(cm: Double, unit: PrecipUnit): String {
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
private fun ThermalRangeBar(
    day: DailyOutlookDay,
    globalRange: Pair<Double, Double>?,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val lowEnv = day.lowTempC
    val highEnv = day.highTempC
    val finiteRange = lowEnv != null &&
        highEnv != null &&
        lowEnv.min.isFinite() &&
        lowEnv.median.isFinite() &&
        highEnv.median.isFinite() &&
        highEnv.max.isFinite()
    val gradientColors = remember(lowEnv?.median, highEnv?.median, finiteRange, colors, isRtl) {
        if (finiteRange) {
            val base = listOf(colors.thermalColor(lowEnv.median), colors.thermalColor(highEnv.median))
            if (isRtl) base.asReversed() else base
        } else {
            null
        }
    }

    Box(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val cy = h / 2f
            val trackH = 2.dp.toPx()
            val barH = 6.dp.toPx()
            val minBarW = minOf(7.dp.toPx(), w.coerceAtLeast(0f))

            val cachedBar = if (w > 1f && h > 1f && globalRange != null && finiteRange && gradientColors != null) {
                val minT = globalRange.first
                val span = (globalRange.second - minT).coerceAtLeast(0.5)
                fun frac(c: Double): Float = ((c - minT) / span).toFloat().coerceIn(0f, 1f)

                val spreadStartLtr = w * frac(lowEnv.min)
                val spreadEndLtr = (w * frac(highEnv.max)).coerceAtLeast(spreadStartLtr + 4.dp.toPx())
                val spreadW = (spreadEndLtr - spreadStartLtr).coerceAtMost((w - spreadStartLtr).coerceAtLeast(0f))
                val spreadStartX = if (isRtl) (w - spreadStartLtr - spreadW).coerceAtLeast(0f) else spreadStartLtr

                val barStartLtr = (w * frac(lowEnv.median)).coerceAtMost((w - minBarW).coerceAtLeast(0f))
                val barEndLtr = (w * frac(highEnv.median)).coerceAtLeast(barStartLtr + minBarW)
                val barW = (barEndLtr - barStartLtr).coerceIn(minBarW, (w - barStartLtr).coerceAtLeast(minBarW))
                val clampedStart = if (isRtl) (w - barStartLtr - barW).coerceAtLeast(0f) else barStartLtr
                val brush = Brush.horizontalGradient(
                    colors = gradientColors,
                    startX = clampedStart,
                    endX = clampedStart + barW,
                )
                CachedThermalBar(spreadStartX, spreadW, clampedStart, barW, brush)
            } else {
                null
            }

            onDrawBehind {
                if (w <= 1f || h <= 1f) return@onDrawBehind
                // Subtle baseline track
                drawRoundRect(
                    color = colors.hairline,
                    topLeft = Offset(0f, cy - trackH / 2f),
                    size = Size(w, trackH),
                    cornerRadius = CornerRadius(trackH / 2f, trackH / 2f),
                )

                val bar = cachedBar ?: return@onDrawBehind
                // Thin full model range line (low.min .. high.max)
                drawRoundRect(
                    color = colors.strongLine,
                    topLeft = Offset(bar.spreadStartX, cy - trackH / 2f),
                    size = Size(bar.spreadWidth, trackH),
                    cornerRadius = CornerRadius(trackH / 2f, trackH / 2f),
                )

                // Bold thermal-colored consensus bar (low.median .. high.median)
                drawRoundRect(
                    brush = bar.brush,
                    topLeft = Offset(bar.barStartX, cy - barH / 2f),
                    size = Size(bar.barWidth, barH),
                    cornerRadius = CornerRadius(barH / 2f, barH / 2f),
                )
            }
        },
    )
}

private class CachedThermalBar(
    val spreadStartX: Float,
    val spreadWidth: Float,
    val barStartX: Float,
    val barWidth: Float,
    val brush: Brush,
)
