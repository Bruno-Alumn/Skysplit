package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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

private val COLLAPSED_WHITESPACE_REGEX = Regex("""\s+""")
private val TRAILING_CONNECTOR_CHARS = setOf('·', ',', ';', ':', '-', '\u2013', '\u2014', '/', '(')

/**
 * Truncates [text] cleanly at a word boundary so collapsed advisory descriptions never cut a word
 * in half (e.g. before `· Until ...`). Treats ASCII spaces as break points while keeping
 * non-breaking spaces (`\u00A0`) atomic so unit pairs like `58\u00A0mph` or `12:00\u00A0PM` are
 * never split mid-token.
 */
internal fun truncateAtWordBoundary(
    text: String,
    maxChars: Int,
): String {
    val normalized = COLLAPSED_WHITESPACE_REGEX.replace(text.trim()) { match ->
        if (match.value.contains('\u00A0')) "\u00A0" else " "
    }
    if (normalized.isEmpty() || maxChars <= 0) return ""
    if (normalized.length <= maxChars) return normalized
    if (maxChars == 1) return "…"

    val limit = maxChars - 1 // reserve 1 char for '…'
    val candidate = normalized.substring(0, limit)
    val nextChar = normalized[limit]
    val rawCut = if (nextChar == ' ') {
        candidate
    } else {
        val lastSpace = candidate.lastIndexOf(' ')
        if (lastSpace > 0) {
            candidate.substring(0, lastSpace)
        } else {
            // Single token longer than budget: fall back cleanly without throwing.
            candidate
        }
    }
    val cleaned = rawCut.trimEnd { it == ' ' || it == '\u00A0' || it in TRAILING_CONNECTOR_CHARS }
    if (cleaned.isEmpty()) {
        return candidate.trimEnd { it == ' ' || it == '\u00A0' } + "…"
    }
    return "$cleaned…"
}

/**
 * Splits a trailing `· Until ...` expiry out of [WeatherAdvisory.summary] (or synthesizes it from
 * [WeatherAdvisory.expiresMillis] for official warnings) so collapsed advisories keep the expiry
 * clock intact while truncating the description cleanly at a word boundary, matching macOS.
 */
internal fun splitAdvisorySummaryAndExpiry(
    advisory: WeatherAdvisory,
    timeZoneId: String,
    use24Hour: Boolean,
    untilPrefix: String = "Until",
): Pair<String, String?> {
    val summary = advisory.summary.trim()
    val markers = listOf(" · $untilPrefix ", "\u00A0·\u00A0$untilPrefix ", " · Until ", "\u00A0·\u00A0Until ")
    for (marker in markers) {
        val idx = summary.lastIndexOf(marker)
        if (idx > 0) {
            val body = summary.substring(0, idx).trim()
            val after = summary.substring(idx + marker.length).trim()
            val expiry = if (after.isNotEmpty()) "$untilPrefix $after" else null
            return body to expiry
        }
    }
    val expires = advisory.expiresMillis?.takeIf { it > 0L }
    if (advisory.isOfficial && expires != null) {
        return summary to "$untilPrefix ${formatClockTime(expires, timeZoneId, use24Hour)}"
    }
    return summary to null
}

internal data class CollapsedAdvisoryDisplay(
    val bodyLines: List<String>,
    val inlineExpiry: String?,
    val stackedExpiry: String?,
)

/**
 * Formats a collapsed [SevereAdvisoryStrip] summary with word-boundary truncation and zero
 * dangling middots across both 1.0x and 2.0x accessibility font scales.
 */
internal fun formatCollapsedAdvisoryDisplay(
    advisory: WeatherAdvisory,
    timeZoneId: String,
    use24Hour: Boolean,
    fontScale: Float,
    availableWidthDp: Float,
    untilPrefix: String = "Until",
): CollapsedAdvisoryDisplay {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    val safeWidthDp = if (availableWidthDp.isFinite() && availableWidthDp > 0f) availableWidthDp else 260f
    val (rawBody, rawExpiry) = splitAdvisorySummaryAndExpiry(
        advisory = advisory,
        timeZoneId = timeZoneId,
        use24Hour = use24Hour,
        untilPrefix = untilPrefix,
    )
    val boundExpiry = rawExpiry?.let(::bindNonBreakingWeatherUnits)
    val avgCharWidthDp = 6.2f * safeScale
    val charsPerLine = (safeWidthDp / avgCharWidthDp).toInt().coerceIn(14, 72)

    if (safeScale >= 1.5f) {
        val parts = rawBody.split(" · ").mapNotNull { it.trim().takeIf(String::isNotEmpty) }
        val lineBudget = (charsPerLine * 2).coerceIn(28, 96)
        val lines = parts.mapIndexed { index, part ->
            val bound = bindNonBreakingWeatherUnits(part)
            if (index == 0) truncateAtWordBoundary(bound, lineBudget) else bound
        }.ifEmpty {
            listOf(truncateAtWordBoundary(bindNonBreakingWeatherUnits(rawBody), lineBudget))
        }
        return CollapsedAdvisoryDisplay(
            bodyLines = lines,
            inlineExpiry = null,
            stackedExpiry = boundExpiry,
        )
    }

    val boundBody = bindNonBreakingWeatherUnits(rawBody)
    return if (boundExpiry != null) {
        val reservedForExpiry = boundExpiry.length + 3 // " · "
        val bodyBudget = (charsPerLine - reservedForExpiry).coerceAtLeast(18)
        CollapsedAdvisoryDisplay(
            bodyLines = listOf(truncateAtWordBoundary(boundBody, bodyBudget)),
            inlineExpiry = boundExpiry,
            stackedExpiry = null,
        )
    } else {
        val twoLineBudget = (charsPerLine * 2 - 4).coerceIn(36, 128)
        CollapsedAdvisoryDisplay(
            bodyLines = listOf(truncateAtWordBoundary(boundBody, twoLineBudget)),
            inlineExpiry = null,
            stackedExpiry = null,
        )
    }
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
    val warningGlyphDp: Float = 14f,
    val chevronGlyphDp: Float = 12f,
)

/**
 * Resolves calm, typographic visual metrics for [SevereAdvisoryStrip].
 * Replaces heavy 4-sided alert boxes with a whisper tint, leading accent rail, compact
 * vertical rhythm, and proportionally scaled warning/disclosure glyphs across `1.0x–2.0x` font
 * scales — especially lightened at `>= 1.5x` accessibility font scales.
 */
internal fun resolveAdvisoryContainerStyle(
    isDark: Boolean,
    fontScale: Float,
): AdvisoryContainerStyle {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale.coerceIn(1f, 2.2f) else 1f
    val t = ((safeScale - 1f) / 1.0f).coerceIn(0f, 1f)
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
        warningGlyphDp = 14f + 7f * t,
        chevronGlyphDp = 12f + 6f * t,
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
                size = containerStyle.warningGlyphDp.dp,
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
                val untilPrefix = stringResource(R.string.advisory_until_prefix)
                if (expanded) {
                    val expandedSummaryLines = remember(primary, timeZoneId, use24Hour, fontScale, untilPrefix) {
                        val (body, _) = splitAdvisorySummaryAndExpiry(
                            advisory = primary,
                            timeZoneId = timeZoneId,
                            use24Hour = use24Hour,
                            untilPrefix = untilPrefix,
                        )
                        splitMiddotSeparatedLines(body, fontScale)
                    }
                    expandedSummaryLines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.softInk,
                            maxLines = resolveAdvisorySummaryMaxLines(expanded = true, fontScale = fontScale),
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val collapsed = remember(
                            primary,
                            timeZoneId,
                            use24Hour,
                            fontScale,
                            maxWidth,
                            untilPrefix,
                        ) {
                            formatCollapsedAdvisoryDisplay(
                                advisory = primary,
                                timeZoneId = timeZoneId,
                                use24Hour = use24Hour,
                                fontScale = fontScale,
                                availableWidthDp = maxWidth.value,
                                untilPrefix = untilPrefix,
                            )
                        }
                        if (collapsed.inlineExpiry != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = collapsed.bodyLines.firstOrNull().orEmpty(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.softInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Text(
                                    text = "·",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.softInk,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Text(
                                    text = collapsed.inlineExpiry,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Medium,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = colors.softInk,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                collapsed.bodyLines.forEach { line ->
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = colors.softInk,
                                        maxLines = resolveAdvisorySummaryMaxLines(expanded = false, fontScale = fontScale),
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (collapsed.stackedExpiry != null) {
                                    Text(
                                        text = collapsed.stackedExpiry,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Medium,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = colors.softInk,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            ChevronDisclosureGlyph(
                expanded = expanded,
                color = accent,
                size = containerStyle.chevronGlyphDp.dp,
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
            val summaryLines = remember(advisory.summary, fontScale) {
                splitMiddotSeparatedLines(advisory.summary, fontScale)
            }
            summaryLines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.softInk,
                )
            }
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
