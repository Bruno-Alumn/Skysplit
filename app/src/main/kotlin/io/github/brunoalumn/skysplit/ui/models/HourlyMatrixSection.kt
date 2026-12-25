package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.metricAccentColor
import kotlin.math.floor

private data class MatrixColumn(
    val localStartIndex: Int,
    val localEndIndex: Int,
    val primary: HourlyConsensus,
    val consensusValue: Double?,
    val consensusWindDir: Double?,
    val modelValues: Map<WeatherModel, Double?>,
    val modelWindDirs: Map<WeatherModel, Double?>,
)

private fun buildMatrixColumns(
    window: HourlyWindow,
    models: List<WeatherModel>,
    metric: MetricKind,
    stepHours: Int,
): List<MatrixColumn> {
    val pts = window.points
    if (pts.isEmpty()) return emptyList()
    val step = stepHours.coerceIn(1, 3)
    val result = ArrayList<MatrixColumn>((pts.size + step - 1) / step)
    var i = 0
    while (i < pts.size) {
        val end = minOf(i + step - 1, pts.lastIndex)
        val primary = pts[i]
        val consensusVal = if (metric == MetricKind.RAIN && step > 1) {
            var sum = 0.0
            var any = false
            for (k in i..end) {
                pts[k].precipitationMm?.median?.let {
                    sum += it
                    any = true
                }
            }
            if (any) sum else null
        } else {
            primary.envelopeFor(metric)?.median
        }

        val mVals = HashMap<WeatherModel, Double?>(models.size)
        val mDirs = HashMap<WeatherModel, Double?>(models.size)
        for (model in models) {
            if (metric == MetricKind.RAIN && step > 1) {
                var sum = 0.0
                var any = false
                for (k in i..end) {
                    pts[k].modelValues[model]?.precipitationMm?.let {
                        sum += it
                        any = true
                    }
                }
                mVals[model] = if (any) sum else null
            } else {
                mVals[model] = primary.modelValues[model]?.valueFor(metric)
            }
            mDirs[model] = primary.modelValues[model]?.windDirectionDeg
        }

        result.add(
            MatrixColumn(
                localStartIndex = i,
                localEndIndex = end,
                primary = primary,
                consensusValue = consensusVal,
                consensusWindDir = primary.windDirectionDeg,
                modelValues = mVals,
                modelWindDirs = mDirs,
            ),
        )
        i += step
    }
    return result
}

/**
 * Editorial hourly comparison matrix with:
 * - Clean 1 h / 3 h switcher
 * - Hairline grid & RTL-mirrored local-midnight day dividers
 * - Colored underline ticks under values (keeping ink crisp on white/OLED black)
 * - Rotated wind direction arrows for WIND metric
 * - >= 48dp touch columns synced with the multi-model chart
 */
@Composable
fun HourlyMatrixSection(
    comparison: ComparisonData,
    window: HourlyWindow,
    metric: MetricKind,
    stepHours: Int,
    activeLocalIndex: Int?,
    settings: AppSettings,
    use24Hour: Boolean,
    onStepHoursChange: (Int) -> Unit,
    onSelectLocalIndex: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (window.points.isEmpty()) return

    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val textMeasurer = rememberTextMeasurer()
    val scrollState = rememberScrollState()
    val arrowPath = remember { Path() }

    val columns = remember(window, comparison.models, metric, stepHours) {
        buildMatrixColumns(window, comparison.models, metric, stepHours)
    }
    val models = comparison.models
    val tzId = comparison.city.timeZoneId
    val unitStr = unitLabel(metric, settings)

    val fontScaleClamped = density.fontScale.coerceIn(1f, 1.45f)
    val labelWidth = 82.dp * fontScaleClamped
    val colWidth = 48.dp * fontScaleClamped
    val headerHeight = 36.dp * fontScaleClamped
    val rowHeight = (if (metric == MetricKind.WIND) 42.dp else 34.dp) * fontScaleClamped
    val consensusGap = 6.dp
    val totalHeight = headerHeight + consensusGap + rowHeight * (models.size + 1)
    val colWidthPx = with(density) { colWidth.toPx() }

    val selectedColIndex = remember(columns, activeLocalIndex) {
        if (activeLocalIndex == null) {
            null
        } else {
            columns.indexOfFirst { activeLocalIndex in it.localStartIndex..it.localEndIndex }
                .takeIf { it >= 0 }
        }
    }

    LaunchedEffect(selectedColIndex, colWidthPx) {
        if (selectedColIndex != null && colWidthPx > 0f) {
            val targetPx = (selectedColIndex * colWidthPx - colWidthPx).toInt().coerceAtLeast(0)
            scrollState.animateScrollTo(targetPx.coerceAtMost(scrollState.maxValue))
        }
    }

    val currentColumns by rememberUpdatedState(columns)
    val currentColWidthPx by rememberUpdatedState(colWidthPx)
    val currentActiveLocal by rememberUpdatedState(activeLocalIndex)
    val currentOnSelect by rememberUpdatedState(onSelectLocalIndex)

    val dayStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, color = colors.ink)
    val hourStyle = MaterialTheme.typography.labelSmall.copy(color = colors.softInk)
    val consensusValStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, color = colors.ink)
    val modelValStyle = MaterialTheme.typography.labelSmall.copy(color = colors.ink)
    val mutedValStyle = MaterialTheme.typography.labelSmall.copy(color = colors.softInk.copy(alpha = 0.55f))

    // Pre-measure every distinct label and cell value once per data/style change (zero per-frame text measurement).
    val measuredCache = remember(
        columns,
        models,
        metric,
        settings,
        tzId,
        use24Hour,
        dayStyle,
        hourStyle,
        consensusValStyle,
        modelValStyle,
        mutedValStyle,
        density,
    ) {
        val dayMap = HashMap<String, TextLayoutResult>(8)
        val hourMap = HashMap<String, TextLayoutResult>(24)
        val consensusMap = HashMap<String, TextLayoutResult>(48)
        val modelMap = HashMap<String, TextLayoutResult>(64)
        val mutedMap = HashMap<String, TextLayoutResult>(8)

        mutedMap["·"] = textMeasurer.measure("·", mutedValStyle)

        fun measureCell(valueSi: Double?, isConsensus: Boolean) {
            if (valueSi == null) return
            val isQuietDry = metric == MetricKind.RAIN && valueSi < 0.05
            val str = formatMetricValue(valueSi, metric, settings, compact = true)
            if (isQuietDry) {
                if (str !in mutedMap) mutedMap[str] = textMeasurer.measure(str, mutedValStyle)
            } else if (isConsensus) {
                if (str !in consensusMap) consensusMap[str] = textMeasurer.measure(str, consensusValStyle)
            } else {
                if (str !in modelMap) modelMap[str] = textMeasurer.measure(str, modelValStyle)
            }
        }

        columns.forEachIndexed { colIdx, col ->
            val startsNewDay = colIdx == 0 || !isSameLocalDay(
                columns[colIdx - 1].primary.epochMillis,
                col.primary.epochMillis,
                tzId,
            )
            if (startsNewDay) {
                val dayText = formatWeekday(col.primary.epochMillis, tzId, short = true)
                if (dayText !in dayMap) dayMap[dayText] = textMeasurer.measure(dayText, dayStyle)
            }
            val hourText = formatHourShort(col.primary.epochMillis, tzId, use24Hour)
            if (hourText !in hourMap) hourMap[hourText] = textMeasurer.measure(hourText, hourStyle)
            measureCell(col.consensusValue, isConsensus = true)
            for (model in models) {
                measureCell(col.modelValues[model], isConsensus = false)
            }
        }
        MatrixMeasuredCache(dayMap, hourMap, consensusMap, modelMap, mutedMap)
    }

    val matrixA11yDescription = remember(columns, metric, unitStr, models.size) {
        "Hourly ${metric.label.lowercase()} table in $unitStr across ${models.size} models and ${columns.size} time slots"
    }
    val matrixA11yState = remember(columns, selectedColIndex, metric, settings, tzId, use24Hour) {
        val colIdx = selectedColIndex ?: return@remember ""
        val col = columns.getOrNull(colIdx) ?: return@remember ""
        val time = formatDayAndTime(col.primary.epochMillis, tzId, use24Hour)
        val value = col.consensusValue?.let { formatMetricValue(it, metric, settings) } ?: "no data"
        "$time consensus $value"
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Section header + 1 h / 3 h toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.hourly_matrix),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.ink,
                    maxLines = 1,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "${metric.label} ($unitStr)",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                    maxLines = 1,
                )
            }

            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.wash)
                    .padding(3.dp)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(1, 3).forEach { step ->
                    val active = stepHours == step
                    Box(
                        modifier = Modifier
                            .heightIn(min = 38.dp)
                            .clip(CircleShape)
                            .background(if (active) colors.paper else Color.Transparent)
                            .semantics { selected = active }
                            .clickable(role = Role.RadioButton, onClick = { onStepHoursChange(step) })
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "$step h",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (active) colors.ink else colors.softInk,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // Sticky left labels + horizontally scrolling Canvas grid
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            // Sticky model label column
            Column(modifier = Modifier.width(labelWidth)) {
                Box(
                    modifier = Modifier
                        .height(headerHeight)
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    contentAlignment = Alignment.BottomStart,
                ) {
                    Text(
                        text = unitStr,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
                        maxLines = 1,
                    )
                }

                Row(
                    modifier = Modifier
                        .height(rowHeight)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(colors.ink),
                    )
                    Text(
                        text = stringResource(R.string.consensus_label),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Box(modifier = Modifier.height(consensusGap))

                models.forEach { model ->
                    Row(
                        modifier = Modifier
                            .height(rowHeight)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(colors.modelColor(model)),
                        )
                        Text(
                            text = model.shortName,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.softInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Vertical hairline separating sticky labels from scrolling columns
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(totalHeight)
                    .background(colors.hairline),
            )

            // Horizontally scrollable hourly Canvas
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(scrollState),
            ) {
                val canvasWidth = colWidth * columns.size
                Canvas(
                    modifier = Modifier
                        .width(canvasWidth)
                        .height(totalHeight)
                        .semantics {
                            contentDescription = matrixA11yDescription
                            if (matrixA11yState.isNotEmpty()) {
                                stateDescription = matrixA11yState
                            }
                            if (columns.isNotEmpty()) {
                                val actions = ArrayList<CustomAccessibilityAction>(3)
                                val cur = selectedColIndex
                                if (cur == null || cur < columns.lastIndex) {
                                    actions.add(
                                        CustomAccessibilityAction("Next time slot") {
                                            val nextCol = if (cur == null) 0 else (cur + 1).coerceAtMost(columns.lastIndex)
                                            currentOnSelect(columns[nextCol].localStartIndex)
                                            true
                                        },
                                    )
                                }
                                if (cur != null && cur > 0) {
                                    actions.add(
                                        CustomAccessibilityAction("Previous time slot") {
                                            currentOnSelect(columns[(cur - 1).coerceAtLeast(0)].localStartIndex)
                                            true
                                        },
                                    )
                                }
                                if (cur != null) {
                                    actions.add(
                                        CustomAccessibilityAction("Clear selected time slot") {
                                            currentOnSelect(null)
                                            true
                                        },
                                    )
                                }
                                customActions = actions
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                val cw = currentColWidthPx
                                val cols = currentColumns
                                if (cw > 0f && cols.isNotEmpty()) {
                                    val idx = floor(offset.x / cw).toInt().coerceIn(0, cols.lastIndex)
                                    val targetLocal = cols[idx].localStartIndex
                                    val next = if (currentActiveLocal == targetLocal) null else targetLocal
                                    currentOnSelect(next)
                                }
                            }
                        },
                ) {
                    val headerPx = headerHeight.toPx()
                    val rowPx = rowHeight.toPx()
                    val gapPx = consensusGap.toPx()
                    val hairlinePx = 1.dp.toPx()

                    fun rowTop(rowIndex: Int): Float =
                        headerPx + rowIndex * rowPx + if (rowIndex > 0) gapPx else 0f

                    // Horizontal hairline under header & under consensus
                    drawLine(
                        color = colors.hairline,
                        start = Offset(0f, headerPx),
                        end = Offset(size.width, headerPx),
                        strokeWidth = hairlinePx,
                    )
                    drawLine(
                        color = colors.hairline,
                        start = Offset(0f, headerPx + rowPx + gapPx / 2f),
                        end = Offset(size.width, headerPx + rowPx + gapPx / 2f),
                        strokeWidth = hairlinePx,
                    )

                    columns.forEachIndexed { colIdx, col ->
                        val colLeft = colIdx * colWidthPx
                        val colCenterX = colLeft + colWidthPx / 2f

                        // Selected column subtle highlight + outline
                        if (colIdx == selectedColIndex) {
                            drawRoundRect(
                                color = colors.wash,
                                topLeft = Offset(colLeft + 1.dp.toPx(), 1.dp.toPx()),
                                size = Size(colWidthPx - 2.dp.toPx(), size.height - 2.dp.toPx()),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                            )
                            drawRoundRect(
                                color = colors.ink.copy(alpha = 0.65f),
                                topLeft = Offset(colLeft + 1.dp.toPx(), 1.dp.toPx()),
                                size = Size(colWidthPx - 2.dp.toPx(), size.height - 2.dp.toPx()),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                                style = Stroke(width = 1.25.dp.toPx()),
                            )
                        }

                        // Day boundary divider (mirrored cleanly on leading edge for RTL)
                        val startsNewDay = colIdx == 0 || !isSameLocalDay(
                            columns[colIdx - 1].primary.epochMillis,
                            col.primary.epochMillis,
                            tzId,
                        )
                        if (startsNewDay) {
                            if (colIdx > 0) {
                                val dividerX = if (isRtl) colLeft + colWidthPx else colLeft
                                drawLine(
                                    color = colors.strongLine.copy(alpha = 0.7f),
                                    start = Offset(dividerX, 2.dp.toPx()),
                                    end = Offset(dividerX, size.height),
                                    strokeWidth = hairlinePx,
                                )
                            }
                            val dayText = formatWeekday(col.primary.epochMillis, tzId, short = true)
                            val measuredDay = measuredCache.days[dayText] ?: textMeasurer.measure(dayText, dayStyle)
                            val dayX = (colCenterX - measuredDay.size.width / 2f)
                                .coerceIn(colLeft + 2.dp.toPx(), colLeft + colWidthPx - measuredDay.size.width - 2.dp.toPx())
                            drawText(measuredDay, topLeft = Offset(dayX, 2.dp.toPx()))
                        }

                        // Hour label
                        val hourText = formatHourShort(col.primary.epochMillis, tzId, use24Hour)
                        val measuredHour = measuredCache.hours[hourText] ?: textMeasurer.measure(hourText, hourStyle)
                        drawText(
                            measuredHour,
                            topLeft = Offset(
                                colCenterX - measuredHour.size.width / 2f,
                                headerPx - measuredHour.size.height - 4.dp.toPx(),
                            ),
                        )

                        // Consensus cell (row 0)
                        drawMatrixCell(
                            valueSi = col.consensusValue,
                            windDir = col.consensusWindDir,
                            metric = metric,
                            settings = settings,
                            colLeft = colLeft,
                            colWidthPx = colWidthPx,
                            rowTop = rowTop(0),
                            rowHeightPx = rowPx,
                            isConsensus = true,
                            measuredCache = measuredCache,
                            textMeasurer = textMeasurer,
                            valStyle = consensusValStyle,
                            mutedStyle = mutedValStyle,
                            inkColor = colors.ink,
                            accentColor = col.consensusValue?.let { colors.metricAccentColor(metric, it) },
                            arrowPath = arrowPath,
                        )

                        // Per-model cells
                        models.forEachIndexed { mIdx, model ->
                            val v = col.modelValues[model]
                            drawMatrixCell(
                                valueSi = v,
                                windDir = col.modelWindDirs[model],
                                metric = metric,
                                settings = settings,
                                colLeft = colLeft,
                                colWidthPx = colWidthPx,
                                rowTop = rowTop(mIdx + 1),
                                rowHeightPx = rowPx,
                                isConsensus = false,
                                measuredCache = measuredCache,
                                textMeasurer = textMeasurer,
                                valStyle = modelValStyle,
                                mutedStyle = mutedValStyle,
                                inkColor = colors.softInk,
                                accentColor = v?.let { colors.metricAccentColor(metric, it) },
                                arrowPath = arrowPath,
                            )
                        }
                    }
                }
            }
        }
    }
}

private class MatrixMeasuredCache(
    val days: Map<String, TextLayoutResult>,
    val hours: Map<String, TextLayoutResult>,
    val consensus: Map<String, TextLayoutResult>,
    val model: Map<String, TextLayoutResult>,
    val muted: Map<String, TextLayoutResult>,
)

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMatrixCell(
    valueSi: Double?,
    windDir: Double?,
    metric: MetricKind,
    settings: AppSettings,
    colLeft: Float,
    colWidthPx: Float,
    rowTop: Float,
    rowHeightPx: Float,
    isConsensus: Boolean,
    measuredCache: MatrixMeasuredCache,
    textMeasurer: androidx.compose.ui.text.TextMeasurer,
    valStyle: androidx.compose.ui.text.TextStyle,
    mutedStyle: androidx.compose.ui.text.TextStyle,
    inkColor: Color,
    accentColor: Color?,
    arrowPath: Path,
) {
    val cx = colLeft + colWidthPx / 2f
    if (valueSi == null) {
        val dash = measuredCache.muted["·"] ?: textMeasurer.measure("·", mutedStyle)
        drawText(
            dash,
            topLeft = Offset(cx - dash.size.width / 2f, rowTop + (rowHeightPx - dash.size.height) / 2f),
        )
        return
    }

    val isQuietDry = metric == MetricKind.RAIN && valueSi < 0.05
    val textStr = formatMetricValue(valueSi, metric, settings, compact = true)
    val measured = when {
        isQuietDry -> measuredCache.muted[textStr] ?: textMeasurer.measure(textStr, mutedStyle)
        isConsensus -> measuredCache.consensus[textStr] ?: textMeasurer.measure(textStr, valStyle)
        else -> measuredCache.model[textStr] ?: textMeasurer.measure(textStr, valStyle)
    }
    val showWindArrow = metric == MetricKind.WIND && windDir != null

    val textY = if (showWindArrow) {
        rowTop + rowHeightPx - measured.size.height - 6.dp.toPx()
    } else {
        rowTop + (rowHeightPx - measured.size.height) / 2f - 1.dp.toPx()
    }
    drawText(
        measured,
        topLeft = Offset(cx - measured.size.width / 2f, textY),
    )

    // Colored underline tick beneath value (keeps paper pure white / OLED black)
    if (accentColor != null && accentColor.alpha > 0.02f) {
        val tickW = (colWidthPx * 0.44f).coerceAtLeast(12.dp.toPx())
        val tickH = if (isConsensus) 2.2.dp.toPx() else 1.75.dp.toPx()
        val tickY = rowTop + rowHeightPx - tickH - 2.dp.toPx()
        drawRoundRect(
            color = accentColor,
            topLeft = Offset(cx - tickW / 2f, tickY),
            size = Size(tickW, tickH),
            cornerRadius = CornerRadius(tickH / 2f, tickH / 2f),
        )
    }

    // Rotated wind arrow above value
    if (metric == MetricKind.WIND && windDir != null) {
        val arrowSize = 8.dp.toPx()
        val arrowCenterY = rowTop + 9.dp.toPx()
        rotate(degrees = (windDir + 180.0).toFloat(), pivot = Offset(cx, arrowCenterY)) {
            arrowPath.reset()
            arrowPath.moveTo(cx, arrowCenterY - arrowSize * 0.55f)
            arrowPath.lineTo(cx + arrowSize * 0.40f, arrowCenterY + arrowSize * 0.45f)
            arrowPath.lineTo(cx, arrowCenterY + arrowSize * 0.22f)
            arrowPath.lineTo(cx - arrowSize * 0.40f, arrowCenterY + arrowSize * 0.45f)
            arrowPath.close()
            drawPath(arrowPath, color = inkColor)
        }
    }
}
