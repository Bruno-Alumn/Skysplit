package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.OutdoorDaylightMode
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.sheetSurface
import kotlin.math.abs
import kotlin.math.roundToInt

private val WindLimitKmhPresets = listOf(15.0, 20.0, 25.0, 35.0, 50.0)
private val CloudLimitPresets = listOf(
    20.0 to "≤20%",
    40.0 to "≤40%",
    60.0 to "≤60%",
    80.0 to "≤80%",
    100.0 to "Any",
)
private val TempBandPresets = listOf(
    -5.0 to 15.0,
    5.0 to 25.0,
    5.0 to 30.0,
    12.0 to 28.0,
    -15.0 to 40.0,
)
private val DaylightModeOptions = OutdoorDaylightMode.entries.map { it to it.label }

/**
 * Editorial hairline-separated insights: Biggest Split and Best Outdoor Window
 * with an unobtrusive OutdoorPreset strip. Tapping either row jumps the chart to that hour.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InsightsSection(
    comparison: ComparisonData,
    metric: MetricKind,
    settings: AppSettings,
    use24Hour: Boolean,
    selectedGlobalHourIndex: Int?,
    onJumpToHour: (Int) -> Unit,
    onSelectOutdoorPreset: (OutdoorPreset) -> Unit,
    modifier: Modifier = Modifier,
    onUpdateCustomOutdoorThresholds: (CustomOutdoorThresholds) -> Unit = {},
) {
    val colors = LocalSkysplitColors.current
    val tzId = comparison.city.timeZoneId
    val split = comparison.biggestSplit
    val window = comparison.outdoorWindow
    var isEditingCustom by rememberSaveable { mutableStateOf(false) }

    val splitHourIndex = remember(comparison.hourly, split) {
        split?.let { s ->
            comparison.hourly.indexOfFirst { it.epochMillis == s.epochMillis }.takeIf { it >= 0 }
        }
    }
    val windowStartIndex = remember(comparison.hourly, window) {
        window?.let { w ->
            comparison.hourly.indexOfFirst { it.epochMillis >= w.startMillis }.takeIf { it >= 0 }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // Row 1: Biggest Split
        val splitValue = if (split != null) {
            bindNonBreakingWeatherUnits(
                "${formatEditorialDayAndTime(split.epochMillis, tzId, use24Hour)} · ${formatSpread(split.spread, split.metric, settings)}",
            )
        } else {
            stringResource(R.string.models_agree)
        }
        val splitDetail = if (split != null) {
            val hi = formatMetricValue(split.highestValue, split.metric, settings, compact = false)
            val lo = formatMetricValue(split.lowestValue, split.metric, settings, compact = false)
            bindNonBreakingWeatherUnits("${split.highestModel.shortName}\u00A0$hi vs ${split.lowestModel.shortName}\u00A0$lo")
        } else {
            "Close agreement on ${metric.label.lowercase()} for 48\u00A0h"
        }
        val splitSpoken = buildBiggestSplitA11ySummary(
            eyebrow = stringResource(R.string.biggest_split),
            split = split,
            metric = metric,
            settings = settings,
            timeZoneId = tzId,
            use24Hour = use24Hour,
        )

        val insightGlyphT = ((LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
        InsightRow(
            eyebrow = stringResource(R.string.biggest_split),
            headline = splitValue,
            detail = splitDetail,
            spokenDescription = splitSpoken,
            isSelected = splitHourIndex != null && selectedGlobalHourIndex == splitHourIndex,
            enabled = splitHourIndex != null,
            leadingGlyph = { SplitGlyph(color = colors.softInk, size = (14f + 6f * insightGlyphT).dp) },
            onClick = { splitHourIndex?.let(onJumpToHour) },
        )

        HorizontalDivider(thickness = 1.dp, color = colors.hairline)

        // Row 2: Best Outdoor Window
        val windowValue = if (window != null) {
            bindNonBreakingWeatherUnits(formatEditorialTimeRange(window.startMillis, window.endMillis, tzId, use24Hour))
        } else {
            stringResource(R.string.no_outdoor_window)
        }
        val windowDetail = if (window != null) {
            val hours = ((window.endMillis - window.startMillis) / 3_600_000L).toInt().coerceAtLeast(1)
            val agr = "${agreementLabel(window.agreement)} ${stringResource(R.string.agreement_suffix)}"
            val presetSuffix = if (window.preset != OutdoorPreset.GENERAL) " · ${window.preset.label}" else ""
            "$hours\u00A0h · $agr$presetSuffix"
        } else {
            when (settings.outdoorPreset) {
                OutdoorPreset.STARGAZING -> "Too cloudy, wet, or uncertain for stargazing"
                OutdoorPreset.CUSTOM -> "No 2\u00A0h match for your custom thresholds"
                else -> "Too wet, windy, or uncertain for ${settings.outdoorPreset.label.lowercase()}"
            }
        }
        val windowSpoken = buildOutdoorWindowA11ySummary(
            eyebrow = stringResource(R.string.best_outdoor_window),
            window = window,
            preset = settings.outdoorPreset,
            timeZoneId = tzId,
            use24Hour = use24Hour,
        )

        OutdoorWindowInsightBlock(
            eyebrow = stringResource(R.string.best_outdoor_window),
            headline = windowValue,
            detail = windowDetail,
            spokenDescription = windowSpoken,
            isSelected = windowStartIndex != null && selectedGlobalHourIndex == windowStartIndex,
            enabled = windowStartIndex != null,
            accentDotColor = window?.let { colors.agreementColor(it.agreement) },
            selectedPreset = settings.outdoorPreset,
            isEditingCustom = isEditingCustom,
            onSelectPreset = { preset ->
                if (preset == OutdoorPreset.CUSTOM) {
                    isEditingCustom = true
                    onSelectOutdoorPreset(preset)
                } else {
                    isEditingCustom = false
                    onSelectOutdoorPreset(preset)
                }
            },
            onToggleEditCustom = { isEditingCustom = !isEditingCustom },
            onClickRow = { windowStartIndex?.let(onJumpToHour) },
        )

        // Compact Custom Outdoor Thresholds summary + inline editor (synced via Tailscale Sync)
        if (settings.outdoorPreset == OutdoorPreset.CUSTOM) {
            CustomOutdoorThresholdsCard(
                thresholds = settings.customOutdoorThresholds,
                settings = settings,
                expanded = isEditingCustom,
                onToggleExpanded = { isEditingCustom = !isEditingCustom },
                onUpdate = onUpdateCustomOutdoorThresholds,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomOutdoorThresholdsCard(
    thresholds: CustomOutdoorThresholds,
    settings: AppSettings,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onUpdate: (CustomOutdoorThresholds) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val norm = thresholds.normalized()
    val summary = remember(norm, settings.tempUnit, settings.windUnit) {
        val windLabel = formatWindLimitLabel(norm.maxWindKmh, settings.windUnit)
        val cloudLabel = if (norm.maxCloudPct >= 99.5) "Any sky" else "≤${norm.maxCloudPct.roundToInt()}% clouds"
        val tempLabel = Formatters.temperatureRange(norm.minTempC, norm.maxTempC, settings.tempUnit, decimals = 0)
        "${norm.daylightMode.label} · ≤$windLabel · $cloudLabel · $tempLabel"
    }

    val spokenSummary = remember(norm, settings.tempUnit, settings.windUnit) {
        val windLabel = formatWindLimitLabel(norm.maxWindKmh, settings.windUnit)
        val cloudLabel = if (norm.maxCloudPct >= 99.5) "any sky" else "at most ${norm.maxCloudPct.roundToInt()} percent clouds"
        val tempLabel = "${formatTempLimit(norm.minTempC, settings.tempUnit)} to ${formatTempLimit(norm.maxTempC, settings.tempUnit)}"
        "Custom outdoor thresholds: ${norm.daylightMode.label}, wind at most $windLabel, $cloudLabel, temperature $tempLabel"
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.wash.copy(alpha = 0.55f))
            .border(1.dp, colors.hairline, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onToggleExpanded)
                .semantics(mergeDescendants = true) {
                    contentDescription = spokenSummary
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = bindNonBreakingWeatherUnits(summary),
                style = MaterialTheme.typography.labelSmall,
                color = colors.softInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = if (expanded) "Done" else "Tune",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.ink,
                )
                val tuneGlyphT = ((LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
                ChevronDisclosureGlyph(expanded = expanded, color = colors.softInk, size = (12f + 5f * tuneGlyphT).dp)
            }
        }

        if (expanded) {
            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // Sky window (Day / Night / Any)
            ThresholdChipGroup(
                label = "Time of day",
                options = DaylightModeOptions,
                selected = norm.daylightMode,
                onSelect = { mode -> onUpdate(norm.copy(daylightMode = mode)) },
            )

            // Max wind speed
            val windOptions = remember(settings.windUnit) {
                WindLimitKmhPresets.map { kmh ->
                    kmh to "≤${formatWindLimitLabel(kmh, settings.windUnit)}"
                }
            }
            val selectedWind = remember(norm.maxWindKmh) {
                WindLimitKmhPresets.minByOrNull { abs(it - norm.maxWindKmh) } ?: 25.0
            }
            ThresholdChipGroup(
                label = "Max wind",
                options = windOptions,
                selected = selectedWind,
                onSelect = { kmh -> onUpdate(norm.copy(maxWindKmh = kmh)) },
            )

            // Max cloud cover
            val selectedCloud = remember(norm.maxCloudPct) {
                CloudLimitPresets.minByOrNull { abs(it.first - norm.maxCloudPct) }?.first ?: 80.0
            }
            ThresholdChipGroup(
                label = "Max clouds",
                options = CloudLimitPresets,
                selected = selectedCloud,
                onSelect = { pct -> onUpdate(norm.copy(maxCloudPct = pct)) },
            )

            // Temperature comfort band
            val tempBands = remember(settings.tempUnit) {
                TempBandPresets.map { band ->
                    val label = if (band.first <= -14.0 && band.second >= 39.0) {
                        "Any"
                    } else {
                        Formatters.temperatureRange(band.first, band.second, settings.tempUnit, decimals = 0)
                    }
                    band to label
                }
            }
            val selectedTempBand = remember(norm.minTempC, norm.maxTempC, tempBands) {
                tempBands.minByOrNull { (band, _) ->
                    abs(band.first - norm.minTempC) + abs(band.second - norm.maxTempC)
                }?.first ?: (5.0 to 30.0)
            }
            ThresholdChipGroup(
                label = "Temperature",
                options = tempBands,
                selected = selectedTempBand,
                onSelect = { (lo, hi) -> onUpdate(norm.copy(minTempC = lo, maxTempC = hi)) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ThresholdChipGroup(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.softInk,
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            options.forEach { (value, text) ->
                val active = value == selected
                val spokenText = text
                    .replace("≤", "At most ")
                    .replace("–", " to ")
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            this.selected = active
                            contentDescription = "$label: $spokenText"
                        }
                        .clickable(role = Role.RadioButton) { onSelect(value) },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 28.dp)
                            .clip(CircleShape)
                            .background(if (active) colors.strongWash else colors.paper)
                            .border(0.75.dp, if (active) colors.strongLine else colors.hairline, CircleShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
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

private fun formatWindLimitLabel(kmh: Double, unit: WindUnit): String {
    val speedMs = kmh / 3.6
    return Formatters.formatWindSpeed(speedMs, unit, decimals = 0, includeUnit = true)
}

private fun formatTempLimit(celsius: Double, unit: TempUnit): String =
    Formatters.formatTemperature(celsius, unit, decimals = 0, includeUnitSymbol = false)

internal fun buildBiggestSplitA11ySummary(
    eyebrow: String,
    split: io.github.brunoalumn.skysplit.core.model.BiggestSplit?,
    metric: MetricKind,
    settings: AppSettings,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    if (split == null) {
        return "$eyebrow: Models agree closely on ${metric.label.lowercase()} for 48 hours"
    }
    val whenText = formatDayAndTime(split.epochMillis, timeZoneId, use24Hour)
    val spreadText = formatSpread(split.spread, split.metric, settings)
    val hi = formatMetricValue(split.highestValue, split.metric, settings, compact = false)
    val lo = formatMetricValue(split.lowestValue, split.metric, settings, compact = false)
    return "$eyebrow: $whenText, spread $spreadText. ${split.highestModel.displayName} $hi versus ${split.lowestModel.displayName} $lo. Tap to inspect hour."
}

internal fun buildOutdoorWindowA11ySummary(
    eyebrow: String,
    window: io.github.brunoalumn.skysplit.core.model.OutdoorWindow?,
    preset: OutdoorPreset,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    if (window == null) {
        val reason = when (preset) {
            OutdoorPreset.STARGAZING -> "too cloudy, wet, or uncertain for stargazing"
            OutdoorPreset.CUSTOM -> "no 2 hour match for your custom thresholds"
            else -> "too wet, windy, or uncertain for ${preset.label.lowercase()}"
        }
        return "$eyebrow: none in 48 hours, $reason"
    }
    val rangeSpoken = formatTimeRange(window.startMillis, window.endMillis, timeZoneId, use24Hour)
        .replace(" – ", " to ")
        .replace("–", " to ")
    val hours = ((window.endMillis - window.startMillis) / 3_600_000L).toInt().coerceAtLeast(1)
    val durationText = Formatters.formatCount(hours, "hour", "hours")
    val agr = "${agreementLabel(window.agreement)} agreement"
    val presetPart = if (window.preset != OutdoorPreset.GENERAL) ", ${window.preset.label}" else ""
    return "$eyebrow: $rangeSpoken, $durationText, $agr$presetPart. Tap to inspect start hour."
}

private fun compactPresetTriggerLabel(preset: OutdoorPreset): String = when (preset) {
    OutdoorPreset.WATER_WIND -> "Water"
    else -> preset.label
}

@Composable
private fun OutdoorWindowInsightBlock(
    eyebrow: String,
    headline: String,
    detail: String,
    spokenDescription: String,
    isSelected: Boolean,
    enabled: Boolean,
    accentDotColor: Color?,
    selectedPreset: OutdoorPreset,
    isEditingCustom: Boolean,
    onSelectPreset: (OutdoorPreset) -> Unit,
    onToggleEditCustom: () -> Unit,
    onClickRow: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    var menuExpanded by remember { mutableStateOf(false) }
    val isNonDefaultPreset = selectedPreset != OutdoorPreset.GENERAL
    val triggerLabel = compactPresetTriggerLabel(selectedPreset)
    val useReflowHeader = density.fontScale >= 1.35f
    val isLargeFont = density.fontScale >= 1.5f
    val glyphT = ((density.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
    val eyebrowLineHeightDp = with(density) { MaterialTheme.typography.labelSmall.lineHeight.toDp() }
    val outdoorGlyphSize = (14f + 6f * glyphT).dp
    val accentDotSize = (6f + 3.5f * glyphT).dp
    val chevronDownSize = (11f + 5f * glyphT).dp
    val chevronRightSize = (14f + 4f * glyphT).dp
    val glyphTopPad = if (isLargeFont) ((eyebrowLineHeightDp - outdoorGlyphSize) / 2f).coerceAtLeast(0.dp) else 0.dp
    val dotPlaceholderSp = with(density) { accentDotSize.toSp() }
    val inlineDotText = remember(eyebrow, accentDotColor) {
        buildAnnotatedString {
            append(eyebrow.uppercase())
            if (accentDotColor != null) {
                append("\u00A0\u00A0")
                appendInlineContent("agreement_dot")
            }
        }
    }
    val inlineDotContent = remember(accentDotColor, accentDotSize, dotPlaceholderSp) {
        if (accentDotColor == null) {
            emptyMap()
        } else {
            mapOf(
                "agreement_dot" to InlineTextContent(
                    Placeholder(
                        width = dotPlaceholderSp,
                        height = dotPlaceholderSp,
                        placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                    ),
                ) {
                    Box(
                        modifier = Modifier
                            .size(accentDotSize)
                            .clip(CircleShape)
                            .background(accentDotColor),
                    )
                },
            )
        }
    }

    if (useReflowHeader) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (isSelected) colors.wash else Color.Transparent)
                .padding(vertical = 10.dp, horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = if (isLargeFont) Alignment.Top else Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (isLargeFont) 8.dp else 6.dp),
                ) {
                    Box(modifier = Modifier.padding(top = glyphTopPad)) {
                        OutdoorGlyph(color = colors.softInk, size = outdoorGlyphSize)
                    }
                    Text(
                        text = inlineDotText,
                        inlineContent = inlineDotContent,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.7.sp,
                        ),
                        color = colors.softInk,
                        maxLines = 2,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .semantics { heading() },
                    )
                }

                Box {
                    Row(
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.DropdownList) { menuExpanded = true }
                            .semantics {
                                contentDescription = "Outdoor activity preset: ${selectedPreset.label}. Tap to change."
                                stateDescription = selectedPreset.label
                            }
                            .padding(end = 8.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (isLargeFont) 6.dp else 4.dp),
                    ) {
                        Text(
                            text = triggerLabel,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isNonDefaultPreset) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (isNonDefaultPreset) colors.ink else colors.softInk,
                            maxLines = 1,
                            softWrap = false,
                        )
                        ChevronDownGlyph(
                            color = if (isNonDefaultPreset) colors.ink else colors.softInk,
                            size = chevronDownSize,
                        )
                    }
                    OutdoorPresetDropdownMenu(
                        expanded = menuExpanded,
                        selectedPreset = selectedPreset,
                        isEditingCustom = isEditingCustom,
                        onDismiss = { menuExpanded = false },
                        onSelectPreset = onSelectPreset,
                        onToggleEditCustom = onToggleEditCustom,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onClickRow)
                    .semantics(mergeDescendants = true) {
                        selected = isSelected
                        contentDescription = spokenDescription
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.softInk,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (enabled) {
                    ChevronRightGlyph(
                        color = if (isSelected) colors.ink else colors.strongLine,
                        size = chevronRightSize,
                    )
                }
            }
        }
        return
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) colors.wash else Color.Transparent),
    ) {
        // Clickable insight row preserving exact 3dp eyebrow -> headline -> detail rhythm of InsightRow
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClickRow)
                .semantics(mergeDescendants = true) {
                    selected = isSelected
                    contentDescription = spokenDescription
                }
                .padding(vertical = 12.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 108.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutdoorGlyph(color = colors.softInk, size = 14.dp)
                    Text(
                        text = eyebrow.uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.7.sp,
                        ),
                        color = colors.softInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .semantics { heading() },
                    )
                    if (accentDotColor != null) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(accentDotColor),
                        )
                    }
                }

                Text(
                    text = headline,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (enabled) {
                ChevronRightGlyph(
                    color = if (isSelected) colors.ink else colors.strongLine,
                    size = 14.dp,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }
        }

        // Trailing compact inline preset dropdown trigger aligned on the eyebrow row (>= 48dp touch target)
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd),
        ) {
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.DropdownList) { menuExpanded = true }
                    .semantics {
                        contentDescription = "Outdoor activity preset: ${selectedPreset.label}. Tap to change."
                        stateDescription = selectedPreset.label
                    }
                    .padding(top = 10.dp, end = 2.dp),
                contentAlignment = Alignment.TopEnd,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = triggerLabel,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (isNonDefaultPreset) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (isNonDefaultPreset) colors.ink else colors.softInk,
                        maxLines = 1,
                        softWrap = false,
                    )
                    ChevronDownGlyph(
                        color = if (isNonDefaultPreset) colors.ink else colors.softInk,
                        size = 11.dp,
                    )
                }
            }

            OutdoorPresetDropdownMenu(
                expanded = menuExpanded,
                selectedPreset = selectedPreset,
                isEditingCustom = isEditingCustom,
                onDismiss = { menuExpanded = false },
                onSelectPreset = onSelectPreset,
                onToggleEditCustom = onToggleEditCustom,
            )
        }
    }
}

@Composable
private fun OutdoorPresetDropdownMenu(
    expanded: Boolean,
    selectedPreset: OutdoorPreset,
    isEditingCustom: Boolean,
    onDismiss: () -> Unit,
    onSelectPreset: (OutdoorPreset) -> Unit,
    onToggleEditCustom: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = colors.sheetSurface,
    ) {
        OutdoorPreset.entries.forEach { preset ->
            val active = preset == selectedPreset
            DropdownMenuItem(
                text = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (active) colors.ink else Color.Transparent),
                        )
                        Text(
                            text = preset.label,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (active) colors.ink else colors.softInk,
                        )
                    }
                },
                onClick = {
                    onDismiss()
                    onSelectPreset(preset)
                },
            )
        }
        if (selectedPreset == OutdoorPreset.CUSTOM) {
            HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            DropdownMenuItem(
                text = {
                    Text(
                        text = if (isEditingCustom) "Hide thresholds" else "Edit thresholds…",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.ink,
                    )
                },
                onClick = {
                    onDismiss()
                    onToggleEditCustom()
                },
            )
        }
    }
}

@Composable
private fun InsightRow(
    eyebrow: String,
    headline: String,
    detail: String,
    spokenDescription: String,
    isSelected: Boolean,
    enabled: Boolean,
    leadingGlyph: @Composable () -> Unit,
    accentDotColor: androidx.compose.ui.graphics.Color? = null,
    onClick: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val fontScale = density.fontScale
    val isLargeFont = fontScale >= 1.5f
    val glyphT = ((fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
    val eyebrowLineHeightDp = with(density) { MaterialTheme.typography.labelSmall.lineHeight.toDp() }
    val leadingGlyphSize = (14f + 6f * glyphT).dp
    val glyphTopPad = if (isLargeFont) ((eyebrowLineHeightDp - leadingGlyphSize) / 2f).coerceAtLeast(0.dp) else 0.dp
    val accentDotSize = (6f + 3.5f * glyphT).dp
    val dotTopPad = if (isLargeFont) ((eyebrowLineHeightDp - accentDotSize) / 2f).coerceAtLeast(0.dp) else 0.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .background(if (isSelected) colors.wash else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                selected = isSelected
                contentDescription = spokenDescription
            }
            .padding(vertical = 12.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = if (isLargeFont) Alignment.Top else Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isLargeFont) 8.dp else 6.dp),
            ) {
                Box(modifier = Modifier.padding(top = glyphTopPad)) {
                    leadingGlyph()
                }
                Text(
                    text = eyebrow.uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.7.sp,
                    ),
                    color = colors.softInk,
                    maxLines = 2,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .semantics { heading() },
                )
                if (accentDotColor != null) {
                    Box(
                        modifier = Modifier
                            .padding(top = dotTopPad)
                            .size(accentDotSize)
                            .clip(CircleShape)
                            .background(accentDotColor),
                    )
                }
            }

            Text(
                text = headline,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                maxLines = if (isLargeFont) 3 else 2,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = colors.softInk,
                maxLines = if (isLargeFont) 3 else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (enabled) {
            ChevronRightGlyph(
                color = if (isSelected) colors.ink else colors.strongLine,
                size = (14f + 4f * glyphT).dp,
            )
        }
    }
}
