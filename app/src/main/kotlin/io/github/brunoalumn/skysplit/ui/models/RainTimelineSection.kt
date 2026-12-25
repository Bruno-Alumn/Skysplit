package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.RainTimeline
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import kotlin.math.floor
import kotlin.math.sqrt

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
) {
    val timeline = comparison.rainTimeline ?: return
    if (timeline.rows.isEmpty()) return

    val colors = LocalSkysplitColors.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.rain_timeline),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                maxLines = 1,
                modifier = Modifier.semantics { heading() },
            )
            if (activeGlobalHourIndex != null && activeGlobalHourIndex in 0 until timeline.hourCount) {
                val h = comparison.hourly.getOrNull(activeGlobalHourIndex)
                if (h != null) {
                    val label = "${formatClockTime(h.epochMillis, comparison.city.timeZoneId, use24Hour)} · ${h.rainyModelCount}/${h.rainReportingModelCount} rain"
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
                        maxLines = 1,
                    )
                }
            }
        }

        if (timeline.isDry) {
            // Collapse cleanly to one quiet editorial line when all models are dry
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RainDropGlyph(color = colors.softInk, filled = false, size = 13.dp)
                Text(
                    text = timeline.headline.ifBlank { "All ${timeline.rows.size} models dry for 24 h" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.softInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            if (timeline.headline.isNotBlank()) {
                Text(
                    text = timeline.headline,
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
                selectedHour = activeGlobalHourIndex?.takeIf { it in 0 until timeline.hourCount },
                onSelectHour = onSelectHour,
            )
        }
    }
}

@Composable
private fun RainStripsBlock(
    timeline: RainTimeline,
    timeZoneId: String,
    use24Hour: Boolean,
    selectedHour: Int?,
    onSelectHour: (Int) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val hourCount = timeline.hourCount.coerceAtLeast(1)
    val labelColWidth = (74.dp * density.fontScale.coerceIn(1f, 1.3f))
    val rowHeight = 22.dp
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(4f, 3f), 0f) }

    val currentHourCount by rememberUpdatedState(hourCount)
    val currentOnSelect by rememberUpdatedState(onSelectHour)

    val axisStyle = MaterialTheme.typography.labelSmall.copy(color = colors.softInk)
    val dayAxisStyle = MaterialTheme.typography.labelSmall.copy(
        fontWeight = FontWeight.SemiBold,
        color = colors.ink,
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
                    val firstRainHour = remember(row.hourlyAmountsMm) {
                        row.hourlyAmountsMm.indexOfFirst { it != null && it >= 0.095 }.takeIf { it >= 0 }
                    }
                    val spokenRowSummary = remember(row, timeline.startMillis, timeZoneId, use24Hour) {
                        val wetHours = row.hourlyAmountsMm.indices.filter {
                            val v = row.hourlyAmountsMm[it]
                            v != null && v >= 0.095
                        }
                        val missingCount = row.hourlyAmountsMm.count { it == null }
                        buildString {
                            append(row.model.displayName)
                            append(": ")
                            if (wetHours.isEmpty()) {
                                append("dry for $hourCount hours")
                            } else {
                                val firstStr = formatClockTime(timeline.startMillis + wetHours.first() * 3_600_000L, timeZoneId, use24Hour)
                                val lastStr = formatClockTime(timeline.startMillis + (wetHours.last() + 1) * 3_600_000L, timeZoneId, use24Hour)
                                append("rain from $firstStr to $lastStr (${wetHours.size} ${if (wetHours.size == 1) "hour" else "hours"})")
                            }
                            if (missingCount > 0) {
                                append(", no data for $missingCount ${if (missingCount == 1) "hour" else "hours"}")
                            }
                        }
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
                        Row(
                            modifier = Modifier.width(labelColWidth),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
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
                                        if (size.width > 0) {
                                            val idx = floor((offset.x / size.width) * currentHourCount)
                                                .toInt()
                                                .coerceIn(0, currentHourCount - 1)
                                            currentOnSelect(idx)
                                        }
                                    }
                                },
                        ) {
                            val colW = size.width / hourCount
                            val gapX = 1.dp.toPx()
                            val dropMaxW = (colW - gapX * 2f).coerceAtLeast(2f)
                            val maxH = (size.height - 4.dp.toPx()).coerceAtLeast(4f)
                            val dryColor = colors.ink.copy(alpha = if (colors.isDark) 0.11f else 0.08f)
                            val missingStroke = Stroke(width = 0.8.dp.toPx(), pathEffect = dashEffect)

                            for (i in 0 until hourCount) {
                                val mm = row.hourlyAmountsMm.getOrNull(i)
                                val cellLeft = i * colW + gapX
                                val cx = cellLeft + dropMaxW / 2f

                                if (mm == null) {
                                    drawRoundRect(
                                        color = colors.strongLine.copy(alpha = 0.6f),
                                        topLeft = Offset(cellLeft, 3.dp.toPx()),
                                        size = Size(dropMaxW, size.height - 6.dp.toPx()),
                                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                                        style = missingStroke,
                                    )
                                } else if (mm < 0.095) {
                                    // Quiet dry dash
                                    val dryH = 2.dp.toPx()
                                    drawRoundRect(
                                        color = dryColor,
                                        topLeft = Offset(cellLeft, size.height - dryH - 3.dp.toPx()),
                                        size = Size(dropMaxW, dryH),
                                        cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                                    )
                                } else {
                                    // Raindrop capsule scaling cleanly in height & opacity with mm/h
                                    val intensity = sqrt((mm / 6.0).coerceIn(0.0, 1.0)).toFloat()
                                    val dropH = (maxH * (0.28f + 0.72f * intensity)).coerceAtLeast(4.dp.toPx())
                                    val dropW = (dropMaxW * (0.62f + 0.38f * intensity)).coerceAtLeast(2.5.dp.toPx())
                                    val alpha = (0.38f + 0.62f * intensity).coerceIn(0.35f, 1f)
                                    drawRoundRect(
                                        color = colors.rainColor.copy(alpha = alpha),
                                        topLeft = Offset(cx - dropW / 2f, size.height - dropH - 2.dp.toPx()),
                                        size = Size(dropW, dropH),
                                        cornerRadius = CornerRadius(dropW / 2f, dropW / 2f),
                                    )
                                }
                            }

                            if (selectedHour != null && selectedHour in 0 until hourCount) {
                                val sx = selectedHour * colW
                                drawRoundRect(
                                    color = colors.ink.copy(alpha = 0.75f),
                                    topLeft = Offset(sx, 0.5.dp.toPx()),
                                    size = Size(colW.coerceAtLeast(2f), size.height - 1.dp.toPx()),
                                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                                    style = Stroke(width = 1.25.dp.toPx()),
                                )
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
                val colW = size.width / hourCount
                var lastRight = -1000f
                for (i in 0 until hourCount) {
                    val measured = measuredAxisLabels[i] ?: continue
                    val desiredX = if (i == 0) {
                        0f
                    } else {
                        ((i + 0.5f) * colW - measured.size.width / 2f)
                            .coerceIn(0f, (size.width - measured.size.width).coerceAtLeast(0f))
                    }
                    if (desiredX >= lastRight + 4.dp.toPx()) {
                        drawText(measured, topLeft = Offset(desiredX, 2.dp.toPx()))
                        lastRight = desiredX + measured.size.width
                    }
                }
            }
        }
    }
}
