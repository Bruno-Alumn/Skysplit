package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.DailyOutlookDay
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import io.github.brunoalumn.skysplit.ui.theme.thermalColor

/**
 * 7-day "Days ahead" outlook with shared-scale thermal range bars (thin line = full model spread,
 * bold thermal-gradient bar = consensus low–high). Wraps cleanly onto two lines on narrow or
 * 2x-font screens. Tapping any day focuses the chart and hourly matrix on that day.
 */
@Composable
fun DaysAheadSection(
    comparison: ComparisonData,
    selectedDayIndex: Int,
    settings: AppSettings,
    onSelectDay: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val days = comparison.days
    if (days.isEmpty()) return

    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val tzId = comparison.city.timeZoneId

    val globalRange = remember(days) {
        val lo = days.mapNotNull { it.lowTempC?.min }.minOrNull()
        val hi = days.mapNotNull { it.highTempC?.max }.maxOrNull()
        if (lo != null && hi != null) Pair(lo, maxOf(hi, lo + 1.0)) else null
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.days_ahead),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                maxLines = 1,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Tap day to inspect",
                style = MaterialTheme.typography.labelSmall,
                color = colors.softInk,
                maxLines = 1,
            )
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val useTwoLineLayout = maxWidth < 340.dp || density.fontScale >= 1.35f

            Column(modifier = Modifier.fillMaxWidth()) {
                days.forEachIndexed { idx, day ->
                    val isSelected = selectedDayIndex > 0 && selectedDayIndex == day.dayIndex
                    if (idx > 0) {
                        HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                    }
                    DayOutlookRow(
                        day = day,
                        isToday = idx == 0,
                        isSelected = isSelected,
                        globalRange = globalRange,
                        timeZoneId = tzId,
                        settings = settings,
                        twoLine = useTwoLineLayout,
                        onClick = {
                            val nextIndex = if (day.dayIndex == 0 || isSelected) 0 else day.dayIndex
                            onSelectDay(nextIndex)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun DayOutlookRow(
    day: DailyOutlookDay,
    isToday: Boolean,
    isSelected: Boolean,
    globalRange: Pair<Double, Double>?,
    timeZoneId: String,
    settings: AppSettings,
    twoLine: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val dayName = if (isToday) "Today" else formatWeekday(day.startMillis, timeZoneId, short = true)
    val lowStr = day.lowTempC?.median?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
    val highStr = day.highTempC?.median?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
    val agrColor = colors.agreementColor(day.agreement)
    val hasRain = day.rainyModelCount > 0
    val dayFullName = if (isToday) "Today" else formatWeekday(day.startMillis, timeZoneId, short = false)
    val rowA11yDescription = buildString {
        append("$dayFullName: high $highStr, low $lowStr, ${agreementLabel(day.agreement)} agreement")
        if (day.totalModelCount > 0) {
            append(", ${day.rainyModelCount} of ${day.totalModelCount} models see rain")
        }
    }

    val rowModifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 52.dp)
        .background(if (isSelected) colors.wash else Color.Transparent)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) {
            selected = isSelected
            contentDescription = rowA11yDescription
        }
        .padding(vertical = 10.dp, horizontal = 4.dp)

    if (twoLine) {
        Column(
            modifier = rowModifier,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = dayName,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (isSelected || isToday) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = colors.ink,
                        maxLines = 1,
                    )
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(agrColor),
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (day.totalModelCount > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            RainDropGlyph(
                                color = if (hasRain) colors.rainColor else colors.strongLine,
                                filled = hasRain,
                                size = 10.dp,
                            )
                            Text(
                                text = "${day.rainyModelCount}/${day.totalModelCount}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hasRain) colors.rainColor else colors.softInk,
                                maxLines = 1,
                            )
                        }
                    }
                    ChevronRightGlyph(
                        color = if (isSelected) colors.ink else colors.strongLine,
                        size = 13.dp,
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
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                    maxLines = 1,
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
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.ink,
                    maxLines = 1,
                )
            }
        }
    } else {
        Row(
            modifier = rowModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = dayName,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (isSelected || isToday) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(56.dp),
            )

            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(agrColor),
            )

            Row(
                modifier = Modifier.width(42.dp),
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
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasRain) colors.rainColor else colors.softInk,
                        maxLines = 1,
                    )
                }
            }

            Text(
                text = lowStr,
                style = MaterialTheme.typography.bodySmall,
                color = colors.softInk,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(34.dp),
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
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                textAlign = TextAlign.Start,
                maxLines = 1,
                modifier = Modifier.width(34.dp),
            )

            ChevronRightGlyph(
                color = if (isSelected) colors.ink else colors.strongLine,
                size = 13.dp,
            )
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
    val lowEnv = day.lowTempC
    val highEnv = day.highTempC

    Canvas(modifier = modifier) {
        val w = size.width
        val cy = size.height / 2f
        val trackH = 2.dp.toPx()

        // Subtle baseline track
        drawRoundRect(
            color = colors.hairline,
            topLeft = Offset(0f, cy - trackH / 2f),
            size = Size(w, trackH),
            cornerRadius = CornerRadius(trackH / 2f, trackH / 2f),
        )

        if (globalRange == null || lowEnv == null || highEnv == null) return@Canvas
        val minT = globalRange.first
        val span = (globalRange.second - minT).coerceAtLeast(0.5)

        fun frac(c: Double): Float = ((c - minT) / span).toFloat().coerceIn(0f, 1f)

        // Thin full model range line (low.min .. high.max)
        val spreadStartX = w * frac(lowEnv.min)
        val spreadEndX = (w * frac(highEnv.max)).coerceAtLeast(spreadStartX + 4.dp.toPx())
        val spreadH = 2.dp.toPx()
        drawRoundRect(
            color = colors.strongLine,
            topLeft = Offset(spreadStartX, cy - spreadH / 2f),
            size = Size((spreadEndX - spreadStartX).coerceAtMost(w - spreadStartX), spreadH),
            cornerRadius = CornerRadius(spreadH / 2f, spreadH / 2f),
        )

        // Bold thermal-colored consensus bar (low.median .. high.median)
        val barStartX = w * frac(lowEnv.median)
        val minBarW = 7.dp.toPx()
        val barEndX = (w * frac(highEnv.median)).coerceAtLeast(barStartX + minBarW)
        val clampedStart = barStartX.coerceAtMost((w - minBarW).coerceAtLeast(0f))
        val barW = (barEndX - clampedStart).coerceIn(minBarW, (w - clampedStart).coerceAtLeast(minBarW))
        val barH = 6.dp.toPx()

        val loColor = colors.thermalColor(lowEnv.median)
        val hiColor = colors.thermalColor(highEnv.median)
        val brush = Brush.horizontalGradient(
            colors = listOf(loColor, hiColor),
            startX = clampedStart,
            endX = clampedStart + barW,
        )
        drawRoundRect(
            brush = brush,
            topLeft = Offset(clampedStart, cy - barH / 2f),
            size = Size(barW, barH),
            cornerRadius = CornerRadius(barH / 2f, barH / 2f),
        )
    }
}
