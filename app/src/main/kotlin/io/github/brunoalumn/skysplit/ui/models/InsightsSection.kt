package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors

/**
 * Editorial hairline-separated insights: Biggest Split and Best Outdoor Window
 * with an unobtrusive OutdoorPreset strip. Tapping either row jumps the chart to that hour.
 */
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
) {
    val colors = LocalSkysplitColors.current
    val tzId = comparison.city.timeZoneId
    val split = comparison.biggestSplit
    val window = comparison.outdoorWindow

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
            "${formatDayAndTime(split.epochMillis, tzId, use24Hour)} · ${formatSpread(split.spread, split.metric, settings)}"
        } else {
            stringResource(R.string.models_agree)
        }
        val splitDetail = if (split != null) {
            val hi = formatMetricValue(split.highestValue, split.metric, settings, compact = false)
            val lo = formatMetricValue(split.lowestValue, split.metric, settings, compact = false)
            "${split.highestModel.shortName} $hi vs ${split.lowestModel.shortName} $lo"
        } else {
            "Close agreement on ${metric.label.lowercase()} for 48 h"
        }

        InsightRow(
            eyebrow = stringResource(R.string.biggest_split),
            headline = splitValue,
            detail = splitDetail,
            isSelected = splitHourIndex != null && selectedGlobalHourIndex == splitHourIndex,
            enabled = splitHourIndex != null,
            leadingGlyph = { SplitGlyph(color = colors.softInk, size = 14.dp) },
            onClick = { splitHourIndex?.let(onJumpToHour) },
        )

        HorizontalDivider(thickness = 1.dp, color = colors.hairline)

        // Row 2: Best Outdoor Window
        val windowValue = if (window != null) {
            formatTimeRange(window.startMillis, window.endMillis, tzId, use24Hour)
        } else {
            stringResource(R.string.no_outdoor_window)
        }
        val windowDetail = if (window != null) {
            val hours = ((window.endMillis - window.startMillis) / 3_600_000L).toInt().coerceAtLeast(1)
            val agr = "${agreementLabel(window.agreement)} ${stringResource(R.string.agreement_suffix)}"
            val presetSuffix = if (window.preset != OutdoorPreset.GENERAL) " · ${window.preset.label}" else ""
            "$hours h · $agr$presetSuffix"
        } else {
            "Too wet, windy, or uncertain for ${settings.outdoorPreset.label.lowercase()}"
        }

        InsightRow(
            eyebrow = stringResource(R.string.best_outdoor_window),
            headline = windowValue,
            detail = windowDetail,
            isSelected = windowStartIndex != null && selectedGlobalHourIndex == windowStartIndex,
            enabled = windowStartIndex != null,
            accentDotColor = window?.let { colors.agreementColor(it.agreement) },
            leadingGlyph = { OutdoorGlyph(color = colors.softInk, size = 14.dp) },
            onClick = { windowStartIndex?.let(onJumpToHour) },
        )

        // Subtle OutdoorPreset strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup()
                .padding(top = 2.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutdoorPreset.entries.forEach { preset ->
                val active = preset == settings.outdoorPreset
                Box(
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .clip(CircleShape)
                        .background(if (active) colors.strongWash else colors.wash.copy(alpha = 0.55f))
                        .semantics { selected = active }
                        .clickable(role = Role.RadioButton, onClick = { onSelectOutdoorPreset(preset) })
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = preset.label,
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

@Composable
private fun InsightRow(
    eyebrow: String,
    headline: String,
    detail: String,
    isSelected: Boolean,
    enabled: Boolean,
    leadingGlyph: @Composable () -> Unit,
    accentDotColor: androidx.compose.ui.graphics.Color? = null,
    onClick: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .background(if (isSelected) colors.wash else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { selected = isSelected }
            .padding(vertical = 12.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                leadingGlyph()
                Text(
                    text = eyebrow.uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.7.sp,
                    ),
                    color = colors.softInk,
                    maxLines = 1,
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
            )
        }
    }
}
