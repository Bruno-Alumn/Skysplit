package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AemetCoverage
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import java.util.Locale
import kotlin.math.roundToInt

enum class AemetInlineCtaState {
    MISSING_KEY,
    INVALID_KEY,
}

internal fun isAemetInvalidKeyError(error: String): Boolean {
    val lower = error.lowercase(Locale.ROOT)
    return ("invalid" in lower && "key" in lower) ||
        ("rejected" in lower && "key" in lower) ||
        "401" in lower ||
        "403" in lower
}

/**
 * Pure visibility resolver for the calm inline Spain AEMET key CTA beneath [ModelValuesStrip].
 * Shows only for Spanish cities when [WeatherModel.AEMET] is enabled and either no key is saved
 * or the configured key was rejected by AEMET OpenData.
 */
internal fun resolveAemetInlineCtaState(
    city: City?,
    enabledModels: Set<WeatherModel>,
    hasAemetKey: Boolean,
    aemetForecastError: String?,
): AemetInlineCtaState? {
    if (city == null) return null
    if (WeatherModel.AEMET !in enabledModels) return null
    if (!AemetCoverage.isInSpain(city)) return null
    if (!hasAemetKey) return AemetInlineCtaState.MISSING_KEY
    val err = aemetForecastError?.trim().orEmpty()
    if (err.isNotEmpty() && isAemetInvalidKeyError(err)) {
        return AemetInlineCtaState.INVALID_KEY
    }
    return null
}

/**
 * Ergonomic hero & pinned scrub readout positioned ALWAYS ABOVE the multi-model chart so your
 * finger never obscures a single number while scrubbing.
 */
@Composable
fun ConsensusHero(
    comparison: ComparisonData,
    metric: MetricKind,
    scrubbedHour: HourlyConsensus?,
    isScrubbingActively: Boolean,
    onClearPinnedHour: () -> Unit,
    settings: AppSettings,
    use24Hour: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    focusedModel: WeatherModel? = null,
    onToggleFocusedModel: (WeatherModel) -> Unit = {},
    aemetCtaState: AemetInlineCtaState? = null,
    onConfigureAemetKey: () -> Unit = {},
) {
    AnimatedContent(
        targetState = scrubbedHour != null,
        transitionSpec = {
            fadeIn(animationSpec = tween(120)) togetherWith fadeOut(animationSpec = tween(90))
        },
        label = "ConsensusHeroReadout",
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 112.dp else 132.dp),
    ) { isInspecting ->
        if (isInspecting && scrubbedHour != null) {
            PinnedScrubReadout(
                comparison = comparison,
                hour = scrubbedHour,
                metric = metric,
                showClearChip = !isScrubbingActively,
                onClear = onClearPinnedHour,
                settings = settings,
                use24Hour = use24Hour,
                compact = compact,
                focusedModel = focusedModel,
                onToggleFocusedModel = onToggleFocusedModel,
            )
        } else {
            IdleConsensusHero(
                comparison = comparison,
                metric = metric,
                settings = settings,
                use24Hour = use24Hour,
                compact = compact,
                focusedModel = focusedModel,
                onToggleFocusedModel = onToggleFocusedModel,
                aemetCtaState = aemetCtaState,
                onConfigureAemetKey = onConfigureAemetKey,
            )
        }
    }
}

@Composable
private fun IdleConsensusHero(
    comparison: ComparisonData,
    metric: MetricKind,
    settings: AppSettings,
    use24Hour: Boolean,
    compact: Boolean,
    focusedModel: WeatherModel?,
    onToggleFocusedModel: (WeatherModel) -> Unit,
    aemetCtaState: AemetInlineCtaState?,
    onConfigureAemetKey: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val current = comparison.current
    val headline = remember(comparison.days) { ConsensusEngine.headlineDay(comparison.days) }
    val headlineDay = headline?.first
    val isTomorrow = headline?.second == true
    val weatherCode = remember(current) { current?.let(::dominantWeatherCode) }
    val rainOutlook12h = remember(comparison.hourly) { compute12hRainOutlook(comparison.hourly) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
    ) {
        // Eyebrow label (+ optional accuracy-weighted consensus comparison badge; wraps cleanly at 2x font)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    if (comparison.isAccuracyWeighted) R.string.accuracy_weighted_now else R.string.consensus_now,
                ).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.9.sp,
                ),
                color = colors.softInk,
                maxLines = 2,
                modifier = Modifier.semantics { heading() },
            )
            val weightedMedianTemp = current?.temperatureC?.takeIf { comparison.isAccuracyWeighted }
            val unweightedTemp = weightedMedianTemp?.unweightedMedian
            if (weightedMedianTemp != null &&
                unweightedTemp != null &&
                weightedMedianTemp.median.isFinite() &&
                unweightedTemp.isFinite()
            ) {
                val delta = weightedMedianTemp.median - unweightedTemp
                val medianStr = formatTemperature(unweightedTemp, settings.tempUnit, 1)
                val badgeText = if (kotlin.math.abs(delta) >= 0.05) {
                    val deltaStr = formatSignedDelta(delta, MetricKind.TEMP, settings)
                    "Median $medianStr ($deltaStr)"
                } else {
                    "Matches median"
                }
                Text(
                    text = bindNonBreakingWeatherUnits(badgeText),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.softInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Primary temperature + glyph + calm borderless status lines (wraps cleanly at 2x font)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            val baseTempSp = if (compact) 46f else 56f
            // Gently cap display numeral scaling above 1.35x so giant numerals never clip condition text on 320dp.
            val clampedTempSp = if (density.fontScale > 1.35f) {
                (baseTempSp * 1.35f / density.fontScale).sp
            } else {
                baseTempSp.sp
            }
            val clampedLineSp = if (density.fontScale > 1.35f) {
                ((baseTempSp + 4f) * 1.35f / density.fontScale).sp
            } else {
                (baseTempSp + 4f).sp
            }
            val tempText = current?.temperatureC?.median
                ?.let { formatTemperature(it, settings.tempUnit) }
                ?: "--°"
            val condText = weatherCodeLabel(weatherCode)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) {
                    contentDescription = buildString {
                        append(if (current?.temperatureC?.median != null) tempText else "Temperature unavailable")
                        if (condText.isNotEmpty()) append(", $condText")
                    }
                },
            ) {
                Text(
                    text = tempText,
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontSize = clampedTempSp,
                        lineHeight = clampedLineSp,
                        fontWeight = FontWeight.Light,
                    ),
                    color = colors.ink,
                    maxLines = 1,
                    softWrap = false,
                )

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    WeatherConditionGlyph(
                        weatherCode = weatherCode,
                        isDaylight = current?.isDaylight ?: true,
                        size = if (compact) 26.dp else 30.dp,
                    )
                    if (condText.isNotEmpty()) {
                        Text(
                            text = condText,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.softInk,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Column(
                horizontalAlignment = if (density.fontScale >= 1.4f) Alignment.Start else Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (current != null) {
                    val tempEnv = current.temperatureC
                    val spreadPart = tempEnv?.takeIf { it.count >= 2 }
                        ?.let { formatHalfSpread(it, MetricKind.TEMP, settings) }
                    AgreementBadge(
                        level = current.agreement,
                        prefix = spreadPart,
                    )
                }

                if (rainOutlook12h != null) {
                    RainOutlookBadge(
                        outlook = rainOutlook12h,
                        timeZoneId = comparison.city.timeZoneId,
                        use24Hour = use24Hour,
                    )
                }
            }
        }

        // H / L of today, or of tomorrow late in the evening, and model range subtitle (with natural TalkBack phrasing, non-breaking gusts & zero dangling middots)
        val highLowParts = remember(headline, current, metric, settings) {
            buildList(3) {
                val hi = headlineDay?.highTempC?.median?.let { formatTemperature(it, settings.tempUnit) }
                val lo = headlineDay?.lowTempC?.median?.let { formatTemperature(it, settings.tempUnit) }
                if (hi != null && lo != null) {
                    add("${if (isTomorrow) "Tomorrow " else ""}H $hi · L $lo")
                }
                val tempEnv = current?.temperatureC
                if (tempEnv != null && tempEnv.count >= 2) {
                    add(
                        "${Formatters.formatCount(tempEnv.count, "model", "models")}: " +
                            formatTemperatureRange(tempEnv.min, tempEnv.max, settings.tempUnit, 1),
                    )
                }
                if (metric == MetricKind.WIND) {
                    current?.windGustsMs?.median?.let { gustMs ->
                        add("Gusts ${formatMetricValue(gustMs, MetricKind.WIND, settings)}")
                    }
                }
            }
        }
        val highLowSpoken = remember(headline, current, metric, settings) {
            buildHeroHighLowA11ySummary(
                highTempC = headlineDay?.highTempC?.median,
                lowTempC = headlineDay?.lowTempC?.median,
                isTomorrow = isTomorrow,
                currentTempEnv = current?.temperatureC,
                gustsMs = if (metric == MetricKind.WIND) current?.windGustsMs?.median else null,
                settings = settings,
            )
        }
        if (highLowParts.isNotEmpty()) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {
                        if (highLowSpoken.isNotEmpty()) {
                            contentDescription = highLowSpoken
                        }
                    },
            ) {
                val subtitleLines = remember(highLowParts, maxWidth, density.fontScale) {
                    formatWidthAwareMetadataLines(
                        parts = highLowParts,
                        availableWidthDp = maxWidth.value,
                        fontScale = density.fontScale,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    subtitleLines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = colors.softInk,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Compact per-model value row for active metric (tap any model to compare against consensus)
        if (current != null && comparison.models.isNotEmpty()) {
            if (focusedModel != null && focusedModel in comparison.models) {
                FocusedModelDeltaStrip(
                    model = focusedModel,
                    hour = current,
                    metric = metric,
                    settings = settings,
                    onClear = { onToggleFocusedModel(focusedModel) },
                )
            }
            val stripToCtaSpacing = when {
                aemetCtaState == null -> 0.dp
                shouldStackAemetInlineCta(density.fontScale) -> 2.dp
                else -> (-16).dp
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(stripToCtaSpacing),
            ) {
                ModelValuesStrip(
                    comparison = comparison,
                    hour = current,
                    metric = metric,
                    settings = settings,
                    focusedModel = focusedModel,
                    onToggleFocusedModel = onToggleFocusedModel,
                )
                if (aemetCtaState != null) {
                    AemetInlineKeyCta(
                        state = aemetCtaState,
                        onClick = onConfigureAemetKey,
                    )
                }
            }
        } else if (aemetCtaState != null) {
            AemetInlineKeyCta(
                state = aemetCtaState,
                onClick = onConfigureAemetKey,
            )
        }
    }
}

/**
 * At `>= 1.5×` font scale, breaks the inline Spain AEMET prompt cleanly onto 2 structured lines
 * (`AEMET 1 h Spain model` / `Set key…`) so it never truncates or leaves a dangling separator.
 */
internal fun shouldStackAemetInlineCta(fontScale: Float): Boolean =
    fontScale.isFinite() && fontScale >= 1.5f

/**
 * Calm, borderless inline Spain AEMET key CTA positioned directly beneath [ModelValuesStrip].
 * Uses an invisible >= 48dp touch target with zero promo boxes, fills, or alert banners, and
 * wraps cleanly onto 2 lines at >= 1.5x font scale with zero ellipsis.
 */
@Composable
private fun AemetInlineKeyCta(
    state: AemetInlineCtaState,
    onClick: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    val stackTwoLines = shouldStackAemetInlineCta(fontScale)
    val isInvalid = state == AemetInlineCtaState.INVALID_KEY
    val leadCopy = if (isInvalid) "AEMET key rejected" else "AEMET 1\u00A0h Spain model"
    val actionCopy = if (isInvalid) "Fix key…" else "Set key…"
    val spokenLabel = if (isInvalid) {
        "AEMET API key rejected. Fix key in Settings."
    } else {
        "AEMET 1-hour Spain model requires an API key. Set key in Settings."
    }
    val annotated = remember(isInvalid, colors) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = colors.softInk, fontWeight = FontWeight.Normal)) {
                append("$leadCopy ")
            }
            withStyle(SpanStyle(color = colors.softInk.copy(alpha = 0.6f))) {
                append("· ")
            }
            withStyle(SpanStyle(color = colors.ink, fontWeight = FontWeight.SemiBold)) {
                append(actionCopy)
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = spokenLabel
            }
            .padding(vertical = if (stackTwoLines) 6.dp else 0.dp),
        verticalAlignment = if (stackTwoLines) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (stackTwoLines) 8.dp else 6.dp),
    ) {
        val glyphT = ((fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
        val ctaGlyphSize = (13f + 5f * glyphT).dp
        Box(
            modifier = Modifier.padding(top = if (stackTwoLines) 5.dp else 0.dp),
        ) {
            if (isInvalid) {
                AlertTriangleGlyph(color = colors.caution, size = ctaGlyphSize)
            } else {
                KeyGlyph(color = colors.softInk, size = ctaGlyphSize)
            }
        }
        if (stackTwoLines) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = leadCopy,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                    softWrap = true,
                )
                Text(
                    text = actionCopy,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.ink,
                    softWrap = true,
                )
            }
        } else {
            Text(
                text = annotated,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 2,
                softWrap = true,
            )
        }
    }
}

internal fun resolveScrubReadoutFontSp(
    compact: Boolean,
    fontScale: Float,
): Float {
    val baseSp = if (compact) 30f else 36f
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    val maxMultiplier = 1.45f
    return if (safeScale > maxMultiplier) baseSp * maxMultiplier / safeScale else baseSp
}

@Composable
private fun PinnedScrubReadout(
    comparison: ComparisonData,
    hour: HourlyConsensus,
    metric: MetricKind,
    showClearChip: Boolean,
    onClear: () -> Unit,
    settings: AppSettings,
    use24Hour: Boolean,
    compact: Boolean,
    focusedModel: WeatherModel?,
    onToggleFocusedModel: (WeatherModel) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    val tzId = comparison.city.timeZoneId
    val timeLabel = formatEditorialDayAndTime(hour.epochMillis, tzId, use24Hour)
    val envelope = hour.envelopeFor(metric)
    val consensusText = envelope?.median?.let { formatMetricValue(it, metric, settings) } ?: "–"
    val spreadText = envelope?.takeIf { it.count >= 2 }?.let {
        if (metric == MetricKind.TEMP) {
            "${formatHalfSpread(it, metric, settings)} · ${formatTemperatureRange(it.min, it.max, settings.tempUnit, 1)}"
        } else {
            "${formatHalfSpread(it, metric, settings)} (${formatSpread(it.spread, metric, settings)} spread)"
        }
    }
    val readoutFontSp = resolveScrubReadoutFontSp(compact = compact, fontScale = fontScale).sp

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                AgreementBadge(level = hour.agreement, prefix = null)
            }

            // Keep reset chip in layout with alpha fade while actively dragging so chart & hero never jump vertically.
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .graphicsLayer { alpha = if (showClearChip) 1f else 0f }
                    .clickable(enabled = showClearChip, role = Role.Button, onClick = onClear)
                    .semantics {
                        if (showClearChip) {
                            contentDescription = "Clear selected hour"
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 30.dp)
                        .clip(CircleShape)
                        .background(colors.wash)
                        .border(0.75.dp, colors.hairline, CircleShape)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = stringResource(R.string.action_close),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = colors.ink,
                        maxLines = 1,
                        softWrap = false,
                    )
                    val closeT = ((fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
                    CloseGlyph(
                        color = colors.softInk,
                        size = (11f + 5f * closeT).dp,
                    )
                }
            }
        }

        // Large consensus figure + spread + extra context (wind direction / rain model count)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = consensusText,
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontSize = readoutFontSp,
                    lineHeight = (readoutFontSp.value * 1.15f).sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = colors.ink,
                maxLines = 1,
                softWrap = false,
            )

            Column(
                verticalArrangement = Arrangement.Center,
            ) {
                if (spreadText != null) {
                    Text(
                        text = bindNonBreakingWeatherUnits(spreadText),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.softInk,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val contextNote = when {
                    comparison.isAccuracyWeighted && envelope?.unweightedMedian != null -> {
                        "Weighted · Median ${formatMetricValue(envelope.unweightedMedian, metric, settings)}"
                    }
                    metric == MetricKind.WIND -> {
                        val dirPart = hour.windDirectionDeg?.takeIf { it.isFinite() }?.let { deg ->
                            "From ${compassDirection(deg)} (${deg.roundToInt()}°)"
                        }
                        val gustPart = hour.windGustsMs?.takeIf { it.median.isFinite() }?.let { gEnv ->
                            val gMed = formatMetricValue(gEnv.median, MetricKind.WIND, settings)
                            if (gEnv.count >= 2 && (gEnv.max - gEnv.min) >= 2.0 && gEnv.min.isFinite() && gEnv.max.isFinite()) {
                                val gMin = convertWind(gEnv.min, settings.windUnit).coerceAtLeast(0.0).roundToInt()
                                val gMax = convertWind(gEnv.max, settings.windUnit).coerceAtLeast(0.0).roundToInt()
                                "Gusts $gMed ($gMin–$gMax)"
                            } else {
                                "Gusts $gMed"
                            }
                        }
                        listOfNotNull(dirPart, gustPart).joinToString(" · ").ifEmpty { null }
                    }
                    metric == MetricKind.RAIN -> if (hour.rainReportingModelCount > 0) {
                        Formatters.formatModelRainRatio(hour.rainyModelCount, hour.rainReportingModelCount, "rain")
                    } else {
                        null
                    }
                    else -> null
                }
                if (contextNote != null) {
                    val spokenNote = when {
                        metric == MetricKind.WIND -> {
                            val dirSpoken = hour.windDirectionDeg?.takeIf { it.isFinite() }?.let { deg ->
                                "From ${compassDirectionSpoken(deg)}"
                            }
                            val gustSpoken = hour.windGustsMs?.takeIf { it.median.isFinite() }?.let { gEnv ->
                                "gusts ${formatMetricValue(gEnv.median, MetricKind.WIND, settings)}"
                            }
                            listOfNotNull(dirSpoken, gustSpoken).joinToString(", ")
                        }
                        else -> contextNote.replace(" · ", ", ")
                    }
                    Text(
                        text = bindNonBreakingWeatherUnits(contextNote),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (metric == MetricKind.RAIN && hour.rainyModelCount > 0) {
                            colors.rainColor
                        } else {
                            colors.softInk
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics {
                            if (spokenNote.isNotEmpty()) contentDescription = spokenNote
                        },
                    )
                }
            }
        }

        // Focused single-model vs consensus delta readout when a model is selected
        if (focusedModel != null && focusedModel in comparison.models) {
            FocusedModelDeltaStrip(
                model = focusedModel,
                hour = hour,
                metric = metric,
                settings = settings,
                onClear = { onToggleFocusedModel(focusedModel) },
            )
        }

        // Every active model's value & color dot (tap any model to compare against consensus)
        ModelValuesStrip(
            comparison = comparison,
            hour = hour,
            metric = metric,
            settings = settings,
            focusedModel = focusedModel,
            onToggleFocusedModel = onToggleFocusedModel,
        )
    }
}

@Composable
private fun FocusedModelDeltaStrip(
    model: WeatherModel,
    hour: HourlyConsensus,
    metric: MetricKind,
    settings: AppSettings,
    onClear: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    val isLargeFont = fontScale >= 1.5f
    val modelColor = colors.modelColor(model)
    val modelVal = hour.modelValues[model]?.let { ConsensusEngine.sanitizedMetricValue(it, metric) }
    val consensusVal = hour.envelopeFor(metric)?.median
    val delta = ConsensusEngine.modelDeltaAgainstConsensus(hour, model, metric)

    val valueSummary = if (modelVal != null && consensusVal != null && delta != null) {
        val mStr = formatMetricValue(modelVal, metric, settings)
        val cStr = formatMetricValue(consensusVal, metric, settings)
        val dStr = formatSignedDelta(delta, metric, settings)
        "${model.shortName} $mStr · $dStr ${stringResource(R.string.vs_consensus)} ($cStr)"
    } else {
        "${model.shortName} · No data at this hour"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClear)
            .semantics(mergeDescendants = true) {
                contentDescription = "$valueSummary. Tap to clear model comparison."
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 30.dp)
                .clip(CircleShape)
                .background(modelColor.copy(alpha = if (colors.isDark) 0.16f else 0.10f))
                .border(0.75.dp, modelColor.copy(alpha = if (colors.isDark) 0.42f else 0.28f), CircleShape)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isLargeFont) 8.dp else 6.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(if (isLargeFont) 8.5.dp else 7.dp)
                        .clip(CircleShape)
                        .background(modelColor),
                )
                Text(
                    text = bindNonBreakingWeatherUnits(valueSummary),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            CloseGlyph(color = colors.softInk, size = if (isLargeFont) 14.dp else 11.dp)
        }
    }
}

@Composable
private fun ModelValuesStrip(
    comparison: ComparisonData,
    hour: HourlyConsensus,
    metric: MetricKind,
    settings: AppSettings,
    focusedModel: WeatherModel?,
    onToggleFocusedModel: (WeatherModel) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    val hasFocus = focusedModel != null && focusedModel in comparison.models
    val itemFocusShape = RoundedCornerShape(7.dp)
    // Balance multi-row legend evenly so 5 models render 3+2 (not 4+1 orphan), 6 render 3+3, 7 render 4+3.
    val maxPerRow = when (comparison.models.size) {
        5, 6 -> 3
        7 -> 4
        else -> Int.MAX_VALUE
    }

    val isLargeFont = fontScale >= 1.5f
    val glyphT = ((fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
    val modelDotSize = (6.5f + 3.5f * glyphT).dp
    val innerSpacing = (4.5f + 2f * glyphT).dp

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 0.dp),
        maxItemsInEachRow = maxPerRow,
        horizontalArrangement = Arrangement.spacedBy(if (isLargeFont) 16.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (isLargeFont) 0.dp else (-14).dp),
    ) {
        comparison.models.forEach { model ->
            key(model) {
                val point = hour.modelValues[model]
                val valueStr = point?.let { ConsensusEngine.sanitizedMetricValue(it, metric) }
                    ?.let { formatMetricValue(it, metric, settings) }
                    ?: "–"
                val isFocused = focusedModel == model
                val deltaStr = if (isFocused) {
                    ConsensusEngine.modelDeltaAgainstConsensus(hour, model, metric)
                        ?.let { formatSignedDelta(it, metric, settings) }
                } else {
                    null
                }
                val modelColor = colors.modelColor(model)
                val contentAlpha = if (hasFocus && !isFocused) 0.45f else 1f
                val bgColor = if (isFocused) {
                    modelColor.copy(alpha = if (colors.isDark) 0.18f else 0.11f)
                } else {
                    Color.Transparent
                }

                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClick = { onToggleFocusedModel(model) })
                        .semantics {
                            selected = isFocused
                            stateDescription = if (isFocused) "Comparing against consensus" else "Not focused"
                            contentDescription = buildString {
                                append("${model.displayName} $valueStr")
                                if (deltaStr != null) append(", $deltaStr versus consensus")
                                else append(". Tap to compare against consensus")
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(itemFocusShape)
                            .background(bgColor)
                            .padding(
                                horizontal = if (isFocused) 6.dp else 1.dp,
                                vertical = 3.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(innerSpacing),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(modelDotSize)
                                .clip(CircleShape)
                                .background(modelColor.copy(alpha = contentAlpha)),
                        )
                        Text(
                            text = model.shortName,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (isFocused) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = (if (isFocused) colors.ink else colors.softInk).copy(alpha = contentAlpha),
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            text = valueStr,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = colors.ink.copy(alpha = contentAlpha),
                            maxLines = 1,
                            softWrap = false,
                        )
                        if (deltaStr != null) {
                            Text(
                                text = deltaStr,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = modelColor,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AgreementBadge(
    level: AgreementLevel,
    prefix: String?,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    val glyphT = ((fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
    val tint = colors.agreementColor(level)
    val label = agreementLabel(level)
    val text = bindNonBreakingWeatherUnits(
        if (prefix != null) "$prefix · $label" else "$label ${stringResource(R.string.agreement_suffix)}",
    )
    val spoken = buildAgreementBadgeA11ySummary(level, prefix)

    Row(
        modifier = Modifier
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy((5f + 2.5f * glyphT).dp),
    ) {
        Box(
            modifier = Modifier
                .size((6.5f + 3.5f * glyphT).dp)
                .clip(CircleShape)
                .background(tint),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = colors.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun buildHeroHighLowA11ySummary(
    highTempC: Double?,
    lowTempC: Double?,
    currentTempEnv: io.github.brunoalumn.skysplit.core.model.MetricEnvelope?,
    gustsMs: Double?,
    settings: AppSettings,
    isTomorrow: Boolean = false,
): String = buildString {
    val hi = highTempC?.takeIf { it.isFinite() }?.let { formatTemperature(it, settings.tempUnit) }
    val lo = lowTempC?.takeIf { it.isFinite() }?.let { formatTemperature(it, settings.tempUnit) }
    if (hi != null && lo != null) {
        append(if (isTomorrow) "Tomorrow high $hi, low $lo" else "High $hi, low $lo")
    }
    if (currentTempEnv != null && currentTempEnv.count >= 2 && currentTempEnv.min.isFinite() && currentTempEnv.max.isFinite()) {
        if (isNotEmpty()) append(". ")
        append(
            "${Formatters.formatCount(currentTempEnv.count, "model", "models")} ranging from " +
                "${formatTemperature(currentTempEnv.min, settings.tempUnit, 1)} to " +
                formatTemperature(currentTempEnv.max, settings.tempUnit, 1),
        )
    }
    if (gustsMs != null && gustsMs.isFinite()) {
        if (isNotEmpty()) append(". ")
        append("Gusts ${formatMetricValue(gustsMs, MetricKind.WIND, settings)}")
    }
}

internal fun buildAgreementBadgeA11ySummary(
    level: AgreementLevel,
    spreadPrefix: String?,
): String {
    val base = "${agreementLabel(level)} agreement"
    return if (!spreadPrefix.isNullOrBlank()) "$base, $spreadPrefix" else base
}

internal fun buildRainOutlookBadgeA11ySummary(
    rainyModels: Int,
    totalModels: Int,
    firstRainMillis: Long?,
    isRainNow: Boolean,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    val isWet = rainyModels > 0 && rainyModels * 2 >= totalModels
    val modelNoun = Formatters.pluralize(totalModels, "model", "models")
    return if (!isWet) {
        val dryCount = (totalModels - rainyModels).coerceAtLeast(0)
        "$dryCount of $totalModels $modelNoun dry for 12 hours"
    } else if (isRainNow || firstRainMillis == null) {
        val verb = if (totalModels == 1) "sees" else "see"
        "$rainyModels of $totalModels $modelNoun $verb rain now"
    } else {
        val verb = if (totalModels == 1) "sees" else "see"
        val clock = formatClockTime(firstRainMillis, timeZoneId, use24Hour)
        "$rainyModels of $totalModels $modelNoun $verb rain around $clock"
    }
}

private data class RainOutlook12h(
    val rainyModels: Int,
    val totalModels: Int,
    val firstRainMillis: Long?,
    val isRainNow: Boolean,
)

private fun compute12hRainOutlook(hourly: List<HourlyConsensus>): RainOutlook12h? {
    val slice = hourly.take(12)
    if (slice.isEmpty()) return null
    val reportingModels = slice.flatMap { it.modelValues.keys }.distinct()
    if (reportingModels.isEmpty()) return null

    var rainyModels = 0
    for (model in reportingModels) {
        val seesRain = slice.any { h ->
            val mm = h.modelValues[model]?.effectiveRainMm
            mm != null && mm.isFinite() && mm >= 0.1
        }
        if (seesRain) rainyModels++
    }
    val firstWetHour = slice.firstOrNull { h ->
        h.rainReportingModelCount > 0 && h.rainyModelCount * 2 >= h.rainReportingModelCount
    } ?: slice.firstOrNull { it.rainyModelCount > 0 }

    return RainOutlook12h(
        rainyModels = rainyModels,
        totalModels = reportingModels.size,
        firstRainMillis = firstWetHour?.epochMillis,
        isRainNow = firstWetHour != null && firstWetHour.epochMillis == slice.first().epochMillis,
    )
}

@Composable
private fun RainOutlookBadge(
    outlook: RainOutlook12h,
    timeZoneId: String,
    use24Hour: Boolean,
) {
    val colors = LocalSkysplitColors.current
    val isWet = outlook.rainyModels > 0 && outlook.rainyModels * 2 >= outlook.totalModels
    val accent = if (isWet) colors.rainColor else colors.softInk
    val label = if (!isWet) {
        val dryCount = outlook.totalModels - outlook.rainyModels
        "$dryCount/${outlook.totalModels} dry · 12\u00A0h"
    } else if (outlook.isRainNow || outlook.firstRainMillis == null) {
        "${outlook.rainyModels}/${outlook.totalModels} rain now"
    } else {
        "${outlook.rainyModels}/${outlook.totalModels} rain · ${formatChartAxisHour(outlook.firstRainMillis, timeZoneId, use24Hour)}"
    }
    val spoken = buildRainOutlookBadgeA11ySummary(
        rainyModels = outlook.rainyModels,
        totalModels = outlook.totalModels,
        firstRainMillis = outlook.firstRainMillis,
        isRainNow = outlook.isRainNow,
        timeZoneId = timeZoneId,
        use24Hour = use24Hour,
    )

    val glyphT = ((LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
    Row(
        modifier = Modifier
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy((4f + 2.5f * glyphT).dp),
    ) {
        RainDropGlyph(color = accent, filled = isWet, size = (10f + 5f * glyphT).dp)
        Text(
            text = bindNonBreakingWeatherUnits(label),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (isWet) FontWeight.Medium else FontWeight.Normal,
            ),
            color = if (isWet) accent else colors.softInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
