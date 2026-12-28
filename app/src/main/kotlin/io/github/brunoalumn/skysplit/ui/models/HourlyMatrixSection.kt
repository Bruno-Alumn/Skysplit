package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.metricAccentColor
import kotlin.math.floor

internal fun computeMatrixHeaderHeightPx(
    baseHeaderHeightPx: Float,
    maxDayHeightPx: Float,
    maxHourHeightPx: Float,
    verticalPaddingPx: Float,
): Float {
    val safeBase = if (baseHeaderHeightPx.isFinite()) baseHeaderHeightPx.coerceAtLeast(0f) else 0f
    val safeDay = if (maxDayHeightPx.isFinite()) maxDayHeightPx.coerceAtLeast(0f) else 0f
    val safeHour = if (maxHourHeightPx.isFinite()) maxHourHeightPx.coerceAtLeast(0f) else 0f
    val safePad = if (verticalPaddingPx.isFinite()) verticalPaddingPx.coerceAtLeast(0f) else 0f
    return maxOf(safeBase, safeDay + safeHour + safePad)
}

internal fun matrixColumnLeftPx(
    colIndex: Int,
    columnCount: Int,
    colWidthPx: Float,
    isRtl: Boolean = false,
): Float {
    if (columnCount <= 0 || !colWidthPx.isFinite() || colWidthPx <= 0f) return 0f
    val clamped = colIndex.coerceIn(0, columnCount - 1)
    return if (isRtl) (columnCount - 1 - clamped) * colWidthPx else clamped * colWidthPx
}

internal fun matrixColumnIndexForX(
    xPx: Float,
    columnCount: Int,
    colWidthPx: Float,
    isRtl: Boolean = false,
): Int? {
    if (columnCount <= 0 || !xPx.isFinite() || !colWidthPx.isFinite() || colWidthPx <= 0f) return null
    val totalWidth = columnCount * colWidthPx
    val distFromLeading = if (isRtl) totalWidth - xPx else xPx
    return floor(distFromLeading / colWidthPx).toInt().coerceIn(0, columnCount - 1)
}

internal data class MatrixColumn(
    val localStartIndex: Int,
    val localEndIndex: Int,
    val primary: HourlyConsensus,
    val consensusValue: Double?,
    val consensusWindDir: Double?,
    val modelValues: Map<WeatherModel, Double?>,
    val modelWindDirs: Map<WeatherModel, Double?>,
)

internal fun buildMatrixColumns(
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
                pts[k].precipitationMm?.median?.takeIf { it.isFinite() }?.let {
                    sum += it.coerceAtLeast(0.0)
                    any = true
                }
            }
            if (any) sum else null
        } else {
            primary.envelopeFor(metric)?.median?.takeIf { it.isFinite() }
        }

        val mVals = HashMap<WeatherModel, Double?>(models.size)
        val mDirs = HashMap<WeatherModel, Double?>(models.size)
        for (model in models) {
            if (metric == MetricKind.RAIN && step > 1) {
                var sum = 0.0
                var any = false
                for (k in i..end) {
                    pts[k].modelValues[model]?.precipitationMm?.takeIf { it.isFinite() }?.let {
                        sum += it.coerceAtLeast(0.0)
                        any = true
                    }
                }
                mVals[model] = if (any) sum else null
            } else {
                mVals[model] = primary.modelValues[model]?.valueFor(metric)?.takeIf { it.isFinite() }
            }
            mDirs[model] = primary.modelValues[model]?.windDirectionDeg?.takeIf { it.isFinite() }
        }

        result.add(
            MatrixColumn(
                localStartIndex = i,
                localEndIndex = end,
                primary = primary,
                consensusValue = consensusVal,
                consensusWindDir = primary.windDirectionDeg?.takeIf { it.isFinite() },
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
    val selectedStroke = remember(density) { with(density) { Stroke(width = 1.25.dp.toPx()) } }

    val columns = remember(window, comparison.models, metric, stepHours) {
        buildMatrixColumns(window, comparison.models, metric, stepHours)
    }
    val models = comparison.models
    val tzId = comparison.city.timeZoneId
    val unitStr = unitLabel(metric, settings)

    val fontScaleClamped = density.fontScale.coerceIn(1f, 1.55f)
    val labelFontScale = density.fontScale.coerceIn(1f, 1.85f)
    val verticalFontScale = density.fontScale.coerceIn(1f, 1.65f)
    val labelWidth = (82.dp * labelFontScale).coerceAtMost(148.dp)
    val baseColWidth = 48.dp * fontScaleClamped
    val baseHeaderHeight = 36.dp * verticalFontScale
    val baseRowHeight = (if (metric == MetricKind.WIND) 42.dp else 34.dp) * verticalFontScale
    val consensusGap = 6.dp

    val selectedColIndex = remember(columns, activeLocalIndex) {
        if (activeLocalIndex == null) {
            null
        } else {
            columns.indexOfFirst { activeLocalIndex in it.localStartIndex..it.localEndIndex }
                .takeIf { it >= 0 }
        }
    }

    val dayStyle = MaterialTheme.typography.labelSmall.copy(
        fontWeight = FontWeight.SemiBold,
        color = colors.ink,
        fontFeatureSettings = "tnum",
    )
    val hourStyle = MaterialTheme.typography.labelSmall.copy(
        color = colors.softInk,
        fontFeatureSettings = "tnum",
    )
    val consensusValStyle = MaterialTheme.typography.labelMedium.copy(
        fontWeight = FontWeight.SemiBold,
        color = colors.ink,
        fontFeatureSettings = "tnum",
    )
    val modelValStyle = MaterialTheme.typography.labelSmall.copy(
        color = colors.ink,
        fontFeatureSettings = "tnum",
    )
    val mutedValStyle = MaterialTheme.typography.labelSmall.copy(
        color = colors.softInk.copy(alpha = 0.55f),
        fontFeatureSettings = "tnum",
    )

    // Precompute & pre-measure every column and cell once per data/style change so the Canvas draw
    // loop performs zero string formatting, zero calendar lookups, and zero map allocations.
    val precomputedColumns = remember(
        columns,
        models,
        metric,
        settings.tempUnit,
        settings.windUnit,
        settings.precipUnit,
        tzId,
        use24Hour,
        colors,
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

        val dashMeasured = textMeasurer.measure("·", mutedValStyle)
        mutedMap["·"] = dashMeasured

        fun buildCell(valueSi: Double?, windDir: Double?, isConsensus: Boolean): PrecomputedMatrixCell {
            if (valueSi == null || !valueSi.isFinite()) {
                return PrecomputedMatrixCell(
                    measured = dashMeasured,
                    isMissing = true,
                    accentColor = null,
                    windDir = null,
                )
            }
            val isQuietDry = metric == MetricKind.RAIN && valueSi < 0.05
            val str = formatMetricValue(valueSi, metric, settings, compact = true)
            val measured = when {
                isQuietDry -> mutedMap.getOrPut(str) { textMeasurer.measure(str, mutedValStyle) }
                isConsensus -> consensusMap.getOrPut(str) { textMeasurer.measure(str, consensusValStyle) }
                else -> modelMap.getOrPut(str) { textMeasurer.measure(str, modelValStyle) }
            }
            val accent = colors.metricAccentColor(metric, valueSi).takeIf { it.alpha > 0.02f }
            val safeDir = windDir?.takeIf { it.isFinite() }
            return PrecomputedMatrixCell(
                measured = measured,
                isMissing = false,
                accentColor = accent,
                windDir = if (metric == MetricKind.WIND) safeDir else null,
            )
        }

        columns.mapIndexed { colIdx, col ->
            val startsNewDay = colIdx == 0 || !isSameLocalDay(
                columns[colIdx - 1].primary.epochMillis,
                col.primary.epochMillis,
                tzId,
            )
            val measuredDay = if (startsNewDay) {
                val dayText = formatWeekday(col.primary.epochMillis, tzId, short = true)
                dayMap.getOrPut(dayText) { textMeasurer.measure(dayText, dayStyle) }
            } else {
                null
            }
            val hourText = formatHourShort(col.primary.epochMillis, tzId, use24Hour)
            val measuredHour = hourMap.getOrPut(hourText) { textMeasurer.measure(hourText, hourStyle) }
            val consensusCell = buildCell(col.consensusValue, col.consensusWindDir, isConsensus = true)
            val modelCells = models.map { model ->
                buildCell(col.modelValues[model], col.modelWindDirs[model], isConsensus = false)
            }
            PrecomputedMatrixColumn(
                startsNewDay = startsNewDay,
                measuredDay = measuredDay,
                measuredHour = measuredHour,
                consensusCell = consensusCell,
                modelCells = modelCells,
            )
        }
    }

    // Dynamically expand column width, header height & row height when extreme values (-40°, 122°,
    // 185, 7.87) or large font scales exceed the default cell box, guaranteeing zero text clipping or overlap.
    val cellMetrics = remember(precomputedColumns, baseColWidth, baseHeaderHeight, baseRowHeight, metric, density) {
        var maxW = 0
        var maxH = 0
        var maxDayH = 0
        var maxHourH = 0
        for (col in precomputedColumns) {
            col.measuredDay?.let {
                if (it.size.width > maxW) maxW = it.size.width
                if (it.size.height > maxDayH) maxDayH = it.size.height
            }
            if (col.measuredHour.size.width > maxW) maxW = col.measuredHour.size.width
            if (col.measuredHour.size.height > maxHourH) maxHourH = col.measuredHour.size.height
            if (col.consensusCell.measured.size.width > maxW) maxW = col.consensusCell.measured.size.width
            if (col.consensusCell.measured.size.height > maxH) maxH = col.consensusCell.measured.size.height
            for (mc in col.modelCells) {
                if (mc.measured.size.width > maxW) maxW = mc.measured.size.width
                if (mc.measured.size.height > maxH) maxH = mc.measured.size.height
            }
        }
        with(density) {
            val minColPx = maxOf(baseColWidth.toPx(), maxW + 12.dp.toPx())
            val minHeaderPx = computeMatrixHeaderHeightPx(
                baseHeaderHeightPx = baseHeaderHeight.toPx(),
                maxDayHeightPx = maxDayH.toFloat(),
                maxHourHeightPx = maxHourH.toFloat(),
                verticalPaddingPx = 10.dp.toPx(),
            )
            val overheadPx = if (metric == MetricKind.WIND) 22.dp.toPx() else 10.dp.toPx()
            val minRowPx = maxOf(baseRowHeight.toPx(), maxH + overheadPx)
            Triple(minColPx.toDp(), minHeaderPx.toDp(), minRowPx.toDp())
        }
    }
    val colWidth = cellMetrics.first
    val headerHeight = cellMetrics.second
    val rowHeight = cellMetrics.third
    val totalHeight = headerHeight + consensusGap + rowHeight * (models.size + 1)
    val colWidthPx = with(density) { colWidth.toPx() }

    LaunchedEffect(selectedColIndex, colWidthPx) {
        if (selectedColIndex != null && colWidthPx > 0f) {
            val targetPx = (selectedColIndex * colWidthPx - colWidthPx).toInt().coerceAtLeast(0)
            scrollState.animateScrollTo(targetPx.coerceAtMost(scrollState.maxValue))
        }
    }

    val currentColumns by rememberUpdatedState(columns)
    val currentColWidthPx by rememberUpdatedState(colWidthPx)
    val currentIsRtl by rememberUpdatedState(isRtl)
    val currentActiveLocal by rememberUpdatedState(activeLocalIndex)
    val currentOnSelect by rememberUpdatedState(onSelectLocalIndex)

    val matrixA11yDescription = remember(columns, metric, unitStr, models.size) {
        "Hourly ${metric.label.lowercase()} table in $unitStr across ${Formatters.formatCount(models.size, "model", "models")} and ${Formatters.formatCount(columns.size, "time slot", "time slots")}"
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
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Section header + compact 1 h / 3 h toggle (28dp visual pill inside 48dp touch boxes)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = stringResource(R.string.hourly_matrix).uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                    ),
                    color = colors.softInk,
                    maxLines = 1,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = metric.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                    maxLines = 1,
                )
            }

            val isLargeToggleFont = density.fontScale >= 1.3f
            Box(
                contentAlignment = Alignment.Center,
            ) {
                // Compact visual pill track centered vertically behind >= 48dp hit targets;
                // expands cleanly with taller thumbs at large font scales so thumbs never protrude.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .padding(vertical = if (isLargeToggleFont) 0.dp else 8.dp)
                        .clip(CircleShape)
                        .background(colors.wash)
                        .border(0.75.dp, colors.hairline, CircleShape),
                )
                Row(
                    modifier = Modifier
                        .padding(horizontal = 3.dp)
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf(1, 3).forEach { step ->
                        val active = stepHours == step
                        val activeBg = if (colors.isDark) colors.strongWash else colors.paper
                        val activeBorder = if (colors.isDark) colors.strongLine else colors.hairline
                        Box(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { selected = active }
                                .clickable(role = Role.RadioButton, onClick = { onStepHoursChange(step) })
                                .padding(vertical = if (isLargeToggleFont) 3.dp else 0.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 28.dp)
                                    .clip(CircleShape)
                                    .background(if (active) activeBg else Color.Transparent)
                                    .then(
                                        if (active) {
                                            Modifier.border(0.75.dp, activeBorder, CircleShape)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "$step\u00A0h",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = if (active) colors.ink else colors.softInk,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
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

                val matrixDotSize = (7f + 3f * ((density.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)).dp
                Row(
                    modifier = Modifier
                        .height(rowHeight)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(matrixDotSize)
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
                                .size(matrixDotSize)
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

            // Horizontally scrollable hourly Canvas with subtle trailing scroll-edge fade
            Box(modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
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
                                val cols = currentColumns
                                val idx = matrixColumnIndexForX(
                                    xPx = offset.x,
                                    columnCount = cols.size,
                                    colWidthPx = currentColWidthPx,
                                    isRtl = currentIsRtl,
                                ) ?: return@detectTapGestures
                                val targetLocal = cols[idx].localStartIndex
                                val next = if (currentActiveLocal == targetLocal) null else targetLocal
                                currentOnSelect(next)
                            }
                        },
                ) {
                    if (size.width <= 1f || size.height <= 1f || precomputedColumns.isEmpty()) return@Canvas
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

                    val colCount = precomputedColumns.size
                    for (colIdx in precomputedColumns.indices) {
                        val col = precomputedColumns[colIdx]
                        val colLeft = matrixColumnLeftPx(colIdx, colCount, colWidthPx, isRtl)
                        val colCenterX = colLeft + colWidthPx / 2f

                        // Selected column subtle highlight + outline
                        if (colIdx == selectedColIndex) {
                            val padPx = 1.dp.toPx()
                            val boxW = (colWidthPx - padPx * 2f).coerceAtLeast(1f)
                            val boxH = (size.height - padPx * 2f).coerceAtLeast(1f)
                            drawRoundRect(
                                color = colors.wash,
                                topLeft = Offset(colLeft + padPx, padPx),
                                size = Size(boxW, boxH),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                            )
                            drawRoundRect(
                                color = colors.ink.copy(alpha = 0.65f),
                                topLeft = Offset(colLeft + padPx, padPx),
                                size = Size(boxW, boxH),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                                style = selectedStroke,
                            )
                        }

                        // Day boundary divider cleanly between previous day's last slot and new day's first slot (mirrored in RTL)
                        if (col.startsNewDay) {
                            if (colIdx > 0) {
                                val dividerX = if (isRtl) colLeft + colWidthPx else colLeft
                                drawLine(
                                    color = colors.strongLine.copy(alpha = 0.7f),
                                    start = Offset(dividerX, 2.dp.toPx()),
                                    end = Offset(dividerX, size.height),
                                    strokeWidth = hairlinePx,
                                )
                            }
                            col.measuredDay?.let { measuredDay ->
                                val dayX = (colCenterX - measuredDay.size.width / 2f)
                                    .coerceIn(colLeft + 2.dp.toPx(), (colLeft + colWidthPx - measuredDay.size.width - 2.dp.toPx()).coerceAtLeast(colLeft + 2.dp.toPx()))
                                drawText(measuredDay, topLeft = Offset(dayX, 2.dp.toPx()))
                            }
                        }

                        // Hour label
                        val measuredHour = col.measuredHour
                        drawText(
                            measuredHour,
                            topLeft = Offset(
                                colCenterX - measuredHour.size.width / 2f,
                                headerPx - measuredHour.size.height - 4.dp.toPx(),
                            ),
                        )

                        // Consensus cell (row 0)
                        drawPrecomputedMatrixCell(
                            cell = col.consensusCell,
                            colLeft = colLeft,
                            colWidthPx = colWidthPx,
                            rowTop = rowTop(0),
                            rowHeightPx = rowPx,
                            isConsensus = true,
                            inkColor = colors.ink,
                            arrowPath = arrowPath,
                        )

                        // Per-model cells
                        for (mIdx in col.modelCells.indices) {
                            drawPrecomputedMatrixCell(
                                cell = col.modelCells[mIdx],
                                colLeft = colLeft,
                                colWidthPx = colWidthPx,
                                rowTop = rowTop(mIdx + 1),
                                rowHeightPx = rowPx,
                                isConsensus = false,
                                inkColor = colors.softInk,
                                arrowPath = arrowPath,
                            )
                        }
                    }
                }
                }
                if (scrollState.canScrollBackward) {
                    val startStops = if (isRtl) {
                        arrayOf(
                            0.00f to Color.Transparent,
                            0.55f to colors.paper.copy(alpha = 0.65f),
                            1.00f to colors.paper,
                        )
                    } else {
                        arrayOf(
                            0.00f to colors.paper,
                            0.45f to colors.paper.copy(alpha = 0.65f),
                            1.00f to Color.Transparent,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(18.dp)
                            .height(totalHeight)
                            .background(Brush.horizontalGradient(colorStops = startStops)),
                    )
                }
                if (scrollState.canScrollForward) {
                    val endStops = if (isRtl) {
                        arrayOf(
                            0.00f to colors.paper,
                            0.18f to colors.paper,
                            0.58f to colors.paper.copy(alpha = 0.60f),
                            1.00f to Color.Transparent,
                        )
                    } else {
                        arrayOf(
                            0.00f to Color.Transparent,
                            0.42f to colors.paper.copy(alpha = 0.60f),
                            0.82f to colors.paper,
                            1.00f to colors.paper,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(30.dp)
                            .height(totalHeight)
                            .background(Brush.horizontalGradient(colorStops = endStops)),
                    )
                }
            }
        }
    }
}

private class PrecomputedMatrixCell(
    val measured: TextLayoutResult,
    val isMissing: Boolean,
    val accentColor: Color?,
    val windDir: Double?,
)

private class PrecomputedMatrixColumn(
    val startsNewDay: Boolean,
    val measuredDay: TextLayoutResult?,
    val measuredHour: TextLayoutResult,
    val consensusCell: PrecomputedMatrixCell,
    val modelCells: List<PrecomputedMatrixCell>,
)

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPrecomputedMatrixCell(
    cell: PrecomputedMatrixCell,
    colLeft: Float,
    colWidthPx: Float,
    rowTop: Float,
    rowHeightPx: Float,
    isConsensus: Boolean,
    inkColor: Color,
    arrowPath: Path,
) {
    val cx = colLeft + colWidthPx / 2f
    val measured = cell.measured
    if (cell.isMissing) {
        drawText(
            measured,
            topLeft = Offset(cx - measured.size.width / 2f, rowTop + (rowHeightPx - measured.size.height) / 2f),
        )
        return
    }

    val windDir = cell.windDir
    val showWindArrow = windDir != null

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
    val accentColor = cell.accentColor
    if (accentColor != null) {
        val minTickW = minOf(12.dp.toPx(), colWidthPx)
        val tickW = (colWidthPx * 0.44f).coerceIn(minTickW, colWidthPx)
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
    if (windDir != null && windDir.isFinite()) {
        val arrowSize = 8.dp.toPx()
        val arrowCenterY = rowTop + 9.dp.toPx()
        rotate(degrees = (windDir + 180.0).toFloat(), pivot = Offset(cx, arrowCenterY)) {
            arrowPath.rewind()
            arrowPath.moveTo(cx, arrowCenterY - arrowSize * 0.55f)
            arrowPath.lineTo(cx + arrowSize * 0.40f, arrowCenterY + arrowSize * 0.45f)
            arrowPath.lineTo(cx, arrowCenterY + arrowSize * 0.22f)
            arrowPath.lineTo(cx - arrowSize * 0.40f, arrowCenterY + arrowSize * 0.45f)
            arrowPath.close()
            drawPath(arrowPath, color = inkColor)
        }
    }
}
