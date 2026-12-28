package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import java.util.Locale

internal fun advisorySeverityLabel(severity: WeatherAdvisorySeverity): String = when (severity) {
    WeatherAdvisorySeverity.EXTREME -> "Extreme"
    WeatherAdvisorySeverity.SEVERE -> "Severe"
    WeatherAdvisorySeverity.MODERATE -> "Moderate"
}

/**
 * Formats the calm inline source metadata label for [SevereAdvisoryStrip] (borderless editorial
 * typography — no pill-in-box capsules inside the advisory strip).
 */
internal fun formatAdvisorySourceLabel(
    isOfficial: Boolean,
    source: String,
    consensusFallback: String = "Consensus",
): String {
    val raw = if (isOfficial) source.trim().ifEmpty { consensusFallback } else consensusFallback
    return raw.uppercase(Locale.ROOT)
}

/**
 * Keeps the inline source tag and multi-advisory `+N` count atomically paired so `· +2` never
 * orphans onto a new line starting with a middle dot at 360dp 2.0x font scale.
 */
internal fun formatAdvisorySourceWithCount(
    sourceLabel: String,
    extraCount: Int,
): String = if (extraCount > 0) {
    "$sourceLabel\u00A0·\u00A0+$extraCount"
} else {
    sourceLabel
}

/**
 * Prevents mid-word clipping of advisory summaries at 2.0x accessibility font scale while keeping
 * collapsed advisories compact at 1.0x.
 */
internal fun resolveAdvisorySummaryMaxLines(
    expanded: Boolean,
    fontScale: Float,
): Int {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    return when {
        expanded -> if (safeScale >= 1.5f) 5 else 4
        safeScale >= 1.5f -> 3
        else -> 2
    }
}

/** Prevents mid-sentence truncation of expanded advisory descriptions at >= 1.5x font scales. */
internal fun resolveAdvisoryDetailMaxLines(fontScale: Float): Int {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    return if (safeScale >= 1.5f) 8 else 5
}

internal fun buildSevereAdvisoryA11ySummary(
    advisories: List<WeatherAdvisory>,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    val primary = advisories.firstOrNull() ?: return ""
    val severityLabel = advisorySeverityLabel(primary.severity)
    val extraCount = (advisories.size - 1).coerceAtLeast(0)
    val expiryText = primary.expiresMillis?.takeIf { it > 0L }?.let {
        "Until ${formatDayAndTime(it, timeZoneId, use24Hour)}"
    }
    return buildString {
        if (primary.isOfficial) {
            append("$severityLabel official warning from ${primary.source}: ")
        } else {
            append("$severityLabel weather advisory: ")
        }
        append(primary.title)
        if (primary.summary.isNotBlank()) {
            append(". ${primary.summary.replace(" · ", ", ")}")
        }
        if (expiryText != null) {
            append(". $expiryText")
        }
        if (extraCount > 0) {
            append(". Plus ${Formatters.formatCount(extraCount, "more advisory", "more advisories")}")
        }
    }
}

internal data class AdvisoryContainerStyle(
    val fillAlpha: Float,
    val hairlineAlpha: Float,
    val accentRailWidthDp: Float,
    val verticalPaddingDp: Float,
    val headerRowGapDp: Float,
)

/**
 * Resolves calm, typographic visual metrics for [SevereAdvisoryStrip].
 * Replaces heavy 4-sided alert boxes with a whisper tint, leading accent rail, and compact
 * vertical rhythm — especially lightened at `>= 1.5x` accessibility font scales.
 */
internal fun resolveAdvisoryContainerStyle(
    isDark: Boolean,
    fontScale: Float,
): AdvisoryContainerStyle {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    val largeFont = safeScale >= 1.5f
    return AdvisoryContainerStyle(
        fillAlpha = when {
            isDark && largeFont -> 0.07f
            isDark -> 0.085f
            largeFont -> 0.04f
            else -> 0.05f
        },
        hairlineAlpha = if (isDark) 0.16f else 0.12f,
        accentRailWidthDp = 2.5f,
        verticalPaddingDp = if (largeFont) 7f else 8f,
        headerRowGapDp = if (largeFont) 2f else 3f,
    )
}

/**
 * Calm minimalist severe-weather advisory strip rendered with a whisper semantic tint, leading
 * accent rail, and 0.75.dp hairline (zero heavy boxed alert banners). Tap to expand full details
 * or jump directly to the peak hour.
 */
@Composable
fun SevereAdvisoryStrip(
    advisories: List<WeatherAdvisory>,
    timeZoneId: String,
    use24Hour: Boolean,
    onJumpToHour: (Int) -> Unit,
    modifier: Modifier = Modifier,
    initialExpanded: Boolean = false,
) {
    val primary = advisories.firstOrNull() ?: return
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    var expanded by rememberSaveable(primary.id, advisories.size) { mutableStateOf(initialExpanded) }
    LaunchedEffect(initialExpanded) {
        if (initialExpanded) {
            expanded = true
        }
    }

    val accent: Color = when (primary.severity) {
        WeatherAdvisorySeverity.EXTREME -> colors.danger
        WeatherAdvisorySeverity.SEVERE,
        WeatherAdvisorySeverity.MODERATE -> colors.caution
    }
    val containerStyle = remember(colors.isDark, fontScale) {
        resolveAdvisoryContainerStyle(isDark = colors.isDark, fontScale = fontScale)
    }
    val extraCount = (advisories.size - 1).coerceAtLeast(0)
    val shape = RoundedCornerShape(10.dp)

    val a11yLabel = remember(advisories, timeZoneId, use24Hour) {
        buildSevereAdvisoryA11ySummary(advisories, timeZoneId, use24Hour)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(accent.copy(alpha = containerStyle.fillAlpha))
            .border(0.75.dp, accent.copy(alpha = containerStyle.hairlineAlpha), shape)
            .drawBehind {
                val railW = containerStyle.accentRailWidthDp.dp.toPx()
                val insetY = 6.dp.toPx().coerceAtMost(size.height * 0.25f)
                val railH = (size.height - insetY * 2f).coerceAtLeast(4f)
                val railX = if (layoutDirection == LayoutDirection.Rtl) size.width - railW else 0f
                drawRoundRect(
                    color = accent.copy(alpha = if (colors.isDark) 0.85f else 0.78f),
                    topLeft = Offset(railX, insetY),
                    size = Size(railW, railH),
                    cornerRadius = CornerRadius(railW / 2f, railW / 2f),
                )
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) "Collapse advisory" else "Expand advisory",
                ) { expanded = !expanded }
                .semantics(mergeDescendants = true) {
                    heading()
                    contentDescription = a11yLabel
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
                .padding(
                    start = 13.dp,
                    end = 11.dp,
                    top = containerStyle.verticalPaddingDp.dp,
                    bottom = containerStyle.verticalPaddingDp.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            WarningTriangleGlyph(
                color = accent,
                size = 14.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(containerStyle.headerRowGapDp.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = primary.title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    AdvisorySourceInlineTag(
                        text = formatAdvisorySourceWithCount(
                            sourceLabel = formatAdvisorySourceLabel(
                                isOfficial = primary.isOfficial,
                                source = primary.source,
                                consensusFallback = stringResource(R.string.advisory_consensus_tag),
                            ),
                            extraCount = extraCount,
                        ),
                        accent = accent,
                    )
                }
                Text(
                    text = bindNonBreakingWeatherUnits(primary.summary),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                    maxLines = resolveAdvisorySummaryMaxLines(expanded = expanded, fontScale = fontScale),
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ChevronDisclosureGlyph(
                expanded = expanded,
                color = accent,
                size = 12.dp,
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 11.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HorizontalDivider(thickness = 1.dp, color = accent.copy(alpha = 0.22f))
                advisories.forEachIndexed { index, advisory ->
                    key(advisory.id) {
                        if (index > 0) {
                            HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                        }
                        AdvisoryDetailRow(
                            advisory = advisory,
                            showHeader = index > 0,
                            timeZoneId = timeZoneId,
                            use24Hour = use24Hour,
                            onJumpToHour = onJumpToHour,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AdvisorySourceInlineTag(
    text: String,
    accent: Color,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
        ),
        color = accent,
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
private fun AdvisoryDetailRow(
    advisory: WeatherAdvisory,
    showHeader: Boolean,
    timeZoneId: String,
    use24Hour: Boolean,
    onJumpToHour: (Int) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    val accent = if (advisory.severity == WeatherAdvisorySeverity.EXTREME) colors.danger else colors.caution

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (showHeader) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = advisory.title,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                AdvisorySourceInlineTag(
                    text = formatAdvisorySourceLabel(
                        isOfficial = advisory.isOfficial,
                        source = advisory.source,
                        consensusFallback = stringResource(R.string.advisory_consensus_tag),
                    ),
                    accent = accent,
                )
            }
            Text(
                text = bindNonBreakingWeatherUnits(advisory.summary),
                style = MaterialTheme.typography.labelSmall,
                color = colors.softInk,
            )
        }

        val detail = advisory.description?.takeIf { it.isNotBlank() }
        if (detail != null) {
            Text(
                text = bindNonBreakingWeatherUnits(detail),
                style = MaterialTheme.typography.bodySmall,
                color = colors.softInk,
                maxLines = resolveAdvisoryDetailMaxLines(fontScale),
                overflow = TextOverflow.Ellipsis,
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            val expiryLabel = advisory.expiresMillis?.takeIf { it > 0L }?.let {
                bindNonBreakingWeatherUnits(
                    "${stringResource(R.string.advisory_until_prefix)} ${formatDayAndTime(it, timeZoneId, use24Hour)}",
                )
            }
            if (expiryLabel != null) {
                Text(
                    text = expiryLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Spacer(modifier = Modifier)
            }

            val peakIdx = advisory.peakHourIndex?.takeIf { it >= 0 }
            if (peakIdx != null) {
                val inspectLabel = stringResource(R.string.advisory_inspect_hour)
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { onJumpToHour(peakIdx) }
                        .semantics(mergeDescendants = true) {
                            contentDescription = "$inspectLabel for ${advisory.title}"
                        }
                        .padding(end = 6.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = inspectLabel,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = accent,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
