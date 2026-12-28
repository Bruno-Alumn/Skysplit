package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.AirQualityMetrics
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.engine.SolarCalculator
import io.github.brunoalumn.skysplit.core.model.AirQualityForecast
import io.github.brunoalumn.skysplit.core.model.AirQualityPoint
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MoonPhaseInfo
import io.github.brunoalumn.skysplit.core.model.PollenLevel
import io.github.brunoalumn.skysplit.core.model.PressureHistory48h
import io.github.brunoalumn.skysplit.core.model.PressureHistoryPoint
import io.github.brunoalumn.skysplit.core.model.PressureTrend
import io.github.brunoalumn.skysplit.core.model.PressureTrendDirection
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.SolarDay
import io.github.brunoalumn.skysplit.core.model.SolarLightPhase
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.SkysplitColors
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Maps a horizontal canvas touch [xPx] across `[plotLeft, plotRight]` for a 24-hour solar day
 * `[dayStartMillis, dayEndMillis)` to the nearest available [HourlyConsensus] global index in
 * [hourly] within that solar day (falling back to the nearest overall forecast hour if no hour
 * falls inside the solar day). Respects RTL mirroring and clamps safely to available hours.
 */
internal fun solarArcHourIndexForX(
    xPx: Float,
    plotLeft: Float,
    plotRight: Float,
    dayStartMillis: Long,
    dayEndMillis: Long,
    hourly: List<HourlyConsensus>,
    isRtl: Boolean = false,
): Int? {
    if (hourly.isEmpty() || !xPx.isFinite() || !plotLeft.isFinite() || !plotRight.isFinite()) {
        return null
    }
    if (hourly.size == 1) return 0

    val plotWidth = (plotRight - plotLeft).coerceAtLeast(1f)
    val rawFraction = if (isRtl) {
        (plotRight - xPx) / plotWidth
    } else {
        (xPx - plotLeft) / plotWidth
    }
    val fraction = rawFraction.coerceIn(0f, 1f).toDouble()
    val daySpan = (dayEndMillis - dayStartMillis).coerceAtLeast(1L)
    val targetMillis = dayStartMillis + (fraction * daySpan.toDouble()).roundToLong()

    var bestDayIdx = -1
    var bestDayDiff = Long.MAX_VALUE
    var bestOverallIdx = 0
    var bestOverallDiff = Long.MAX_VALUE

    for (i in hourly.indices) {
        val ts = hourly[i].epochMillis
        val diff = abs(ts - targetMillis)
        if (diff < bestOverallDiff) {
            bestOverallDiff = diff
            bestOverallIdx = i
        }
        if (ts >= dayStartMillis && ts < dayEndMillis && diff < bestDayDiff) {
            bestDayDiff = diff
            bestDayIdx = i
        }
    }

    return if (bestDayIdx >= 0) bestDayIdx else bestOverallIdx
}

/**
 * Resolves the next selected hour for a horizontal drag scrub event: always pins [targetHourIndex]
 * without toggling off when dragging repeatedly over the same hour.
 */
internal fun resolveDragScrubHour(targetHourIndex: Int?): Int? =
    targetHourIndex?.takeIf { it >= 0 }

/**
 * Resolves the next selected hour for a discrete tap: pins [targetHourIndex], or clears selection
 * (`null`) if the user explicitly tapped the already-pinned hour.
 */
internal fun resolveTapScrubHour(
    currentSelectedHourIndex: Int?,
    targetHourIndex: Int?,
): Int? {
    val target = targetHourIndex?.takeIf { it >= 0 } ?: return currentSelectedHourIndex
    return if (currentSelectedHourIndex == target) null else target
}

/**
 * Resolves the active scrubbed point index inside the 48-hour pressure history, returning `null`
 * when idle or when the scrubbed hour falls outside the 48-hour pressure window.
 */
internal fun resolveScrubbedPressurePointIndex(
    points: List<PressureHistoryPoint>,
    activeGlobalHourIndex: Int?,
): Int? {
    val target = activeGlobalHourIndex ?: return null
    return points.indexOfFirst { it.hourIndex == target }.takeIf { it >= 0 }
}

/**
 * Formats the trailing header readout for the expanded 48-hour pressure chart:
 * shows the active scrubbed timestamp + exact pressure when scrubbed, or the 48h range + net
 * change when idle.
 */
internal fun formatPressureChartHeaderReadout(
    history: PressureHistory48h,
    scrubbedPoint: PressureHistoryPoint?,
    pressureUnit: PressureUnit,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    if (scrubbedPoint != null && scrubbedPoint.medianHpa.isFinite()) {
        val whenLabel = formatEditorialDayAndTime(scrubbedPoint.epochMillis, timeZoneId, use24Hour)
        val valueLabel = formatPressure(scrubbedPoint.medianHpa, pressureUnit)
        return "$whenLabel · $valueLabel"
    }
    val rangeText = "${formatPressure(history.minHpa, pressureUnit, includeUnit = false)}–${formatPressure(history.maxHpa, pressureUnit)}"
    val netText = bindNonBreakingWeatherUnits("${formatPressureDelta(history.netChangeHpa, pressureUnit, includeUnit = true)} / 48 h")
    return "$rangeText · $netText"
}

/**
 * Determines whether the 2x2 Atmosphere grid should stack into a single vertical column so wide
 * Imperial readouts (`29.92 inHg` + trend arrow) never wrap or clip on narrow or scaled displays.
 */
internal fun shouldStackAtmosphereGrid(
    availableWidthDp: Float,
    fontScale: Float,
    pressureUnit: PressureUnit,
): Boolean {
    val safeW = if (availableWidthDp.isFinite()) availableWidthDp else 0f
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    if (safeScale >= 1.5f) return true
    val minWidthDp = if (pressureUnit == PressureUnit.INHG) {
        360f * safeScale.coerceIn(1f, 1.5f)
    } else {
        340f
    }
    return safeW < minWidthDp
}

@Immutable
internal data class AtmosphereTriggerMetrics(
    val alertDotDp: Float,
    val chevronDp: Float,
    val itemSpacingDp: Float,
    val trendArrowDp: Float,
    val minTouchTargetDp: Float = 48f,
)

/**
 * Pure proportional micro-glyph metrics for borderless editorial triggers in
 * [AtmosphereSolarSection] (48 h Pressure history disclosure and AQI scale switcher) across
 * `1.0x–2.0x` font scales, clamped cleanly above `2.0x` while preserving `>= 48dp` touch targets.
 */
internal fun resolveAtmosphereTriggerMetrics(fontScale: Float): AtmosphereTriggerMetrics {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale.coerceIn(1f, 2f) else 1f
    val t = ((safeScale - 1f) / 1.0f).coerceIn(0f, 1f)
    return AtmosphereTriggerMetrics(
        alertDotDp = 5.5f + 3.0f * t,
        chevronDp = 11f + 4.5f * t,
        itemSpacingDp = 4f + 2f * t,
        trendArrowDp = 15f + 5f * t,
        minTouchTargetDp = 48f,
    )
}

@Immutable
internal data class PressureTriggerA11yState(
    val labelText: String,
    val clickLabel: String,
    val stateDescription: String,
    val contentDescription: String,
)

/** Formats the Pressure history trigger label with a non-breaking space (`48\u00A0h`). */
internal fun formatPressureToggleLabel(rawLabel: String = "48 h"): String =
    bindNonBreakingWeatherUnits(rawLabel)

/**
 * Resolves display label and TalkBack accessibility state for the borderless Pressure `48 h`
 * disclosure trigger across collapsed, expanded, storm-front alert, and non-expandable states.
 */
internal fun buildPressureTriggerA11yState(
    pressureHpa: Double?,
    trend: PressureTrend?,
    pressureUnit: PressureUnit,
    canToggleChart: Boolean,
    isChartExpanded: Boolean,
    hasRapidDrop: Boolean,
    rawToggleLabel: String = "48 h",
): PressureTriggerA11yState {
    val spokenPressure = pressureHpa?.let { formatPressure(it, pressureUnit) } ?: "unavailable"
    val spokenSubtitle = if (trend != null) {
        "${trend.direction.label}, ${formatPressureDelta(trend.deltaHpa, pressureUnit, includeUnit = true)} over 3 hours"
    } else {
        "Sea-level pressure"
    }
    val labelText = formatPressureToggleLabel(rawToggleLabel)
    val clickLabel = if (isChartExpanded) "Hide 48 hour pressure chart" else "Show 48 hour pressure chart"
    val stateDesc = when {
        !canToggleChart -> ""
        isChartExpanded -> "48 hour chart expanded"
        else -> "48 hour chart collapsed"
    }
    val contentDesc = buildString {
        append("Pressure $spokenPressure. $spokenSubtitle.")
        if (canToggleChart && hasRapidDrop) {
            append(" Rapid pressure drop storm front detected.")
        }
    }
    return PressureTriggerA11yState(
        labelText = labelText,
        clickLabel = clickLabel,
        stateDescription = stateDesc,
        contentDescription = contentDesc,
    )
}

@Immutable
internal data class AqiTriggerA11yState(
    val labelText: String,
    val clickLabel: String,
    val stateDescription: String,
    val contentDescription: String,
)

/** Formats the AQI scale switcher label with a non-breaking space (`US\u00A0AQI` / `EAQI`). */
internal fun formatAqiTriggerLabel(scale: AqiScale): String =
    scale.shortLabel.replace(' ', '\u00A0')

/**
 * Resolves display label and TalkBack accessibility state for the borderless AQI scale switcher.
 */
internal fun buildAqiTriggerA11yState(scale: AqiScale): AqiTriggerA11yState {
    val nextScale = if (scale == AqiScale.EUROPEAN) AqiScale.US else AqiScale.EUROPEAN
    return AqiTriggerA11yState(
        labelText = formatAqiTriggerLabel(scale),
        clickLabel = "Switch to ${nextScale.displayName}",
        stateDescription = scale.displayName,
        contentDescription = "${scale.displayName}. Tap to switch between European and US AQI.",
    )
}

/**
 * Minimalist editorial Atmosphere & Solar section rendered with pure custom Canvas graphics
 * and 1.dp hairlines (zero Material cards). Reflects either the current hour or the scrubbed hour.
 */
@Composable
fun AtmosphereSolarSection(
    comparison: ComparisonData,
    activeGlobalHourIndex: Int?,
    settings: AppSettings,
    use24Hour: Boolean,
    modifier: Modifier = Modifier,
    airQuality: AirQualityForecast? = null,
    onSetAqiScale: (AqiScale) -> Unit = {},
    onScrubHour: ((Int?) -> Unit)? = null,
    onScrubActiveChange: (Boolean) -> Unit = {},
    demoExpandPressure: Boolean = false,
) {
    val colors = LocalSkysplitColors.current
    val hourIndex = (activeGlobalHourIndex ?: 0).coerceIn(0, (comparison.hourly.size - 1).coerceAtLeast(0))
    val hour = comparison.hourly.getOrNull(hourIndex) ?: return
    val isInspecting = activeGlobalHourIndex != null && activeGlobalHourIndex in comparison.hourly.indices
    val tzId = comparison.city.timeZoneId
    val timeZone = remember(tzId) { ForecastAligner.resolveTimeZone(tzId) }

    val referenceMillis = remember(hour.epochMillis, isInspecting) {
        if (isInspecting) {
            hour.epochMillis
        } else {
            // Keep the live sun marker aligned with the actual minute when viewing "Now".
            val now = System.currentTimeMillis()
            if (abs(now - hour.epochMillis) < 2L * ForecastAligner.HOUR_MILLIS) now else hour.epochMillis
        }
    }

    val solarDay = remember(referenceMillis, comparison.city.latitude, comparison.city.longitude, tzId) {
        SolarCalculator.computeSolarDay(
            referenceMillis = referenceMillis,
            latitude = comparison.city.latitude,
            longitude = comparison.city.longitude,
            timeZone = timeZone,
        )
    }

    val moonPhase = remember(referenceMillis) {
        SolarCalculator.computeMoonPhase(referenceMillis)
    }

    val elevationSamples = remember(
        solarDay.dayStartMillis,
        solarDay.dayEndMillis,
        comparison.city.latitude,
        comparison.city.longitude,
    ) {
        SolarCalculator.elevationCurve(
            dayStartMillis = solarDay.dayStartMillis,
            dayEndMillis = solarDay.dayEndMillis,
            latitude = comparison.city.latitude,
            longitude = comparison.city.longitude,
            sampleCount = 49,
        )
    }

    val pressureTrend = remember(comparison.hourly, hourIndex) {
        ConsensusEngine.pressureTrend(comparison.hourly, hourIndex)
    }

    val pressureHistory = remember(comparison.hourly) {
        ConsensusEngine.pressureHistory48h(comparison.hourly)
    }
    var showPressureChart by rememberSaveable(comparison.city.id) { mutableStateOf(demoExpandPressure) }
    LaunchedEffect(demoExpandPressure) {
        if (demoExpandPressure) {
            showPressureChart = true
        }
    }

    // Resolve UV from models first; fall back to astronomical clear-sky + cloud attenuation if no model supplies UV.
    val modelUv = hour.uvIndex
    val resolvedUv = remember(modelUv, solarDay.currentElevationDeg, hour.cloudCoverPct?.median) {
        modelUv ?: SolarCalculator.estimateUvIndex(solarDay.currentElevationDeg, hour.cloudCoverPct?.median)
    }
    val uvIsEstimated = modelUv == null

    val todayPeakUv = remember(comparison.hourly, solarDay.dayStartMillis, solarDay.dayEndMillis, comparison.city) {
        var peak: Double? = null
        var peakMillis: Long? = null
        for (h in comparison.hourly) {
            if (h.epochMillis in solarDay.dayStartMillis until solarDay.dayEndMillis) {
                val u = h.uvIndex ?: SolarCalculator.estimateUvIndex(
                    SolarCalculator.elevationDegrees(h.epochMillis, comparison.city.latitude, comparison.city.longitude),
                    h.cloudCoverPct?.median,
                )
                if (peak == null || u > peak) {
                    peak = u
                    peakMillis = h.epochMillis
                }
            }
        }
        peak?.let { it to peakMillis }
    }

    val activeAirQualityPoint = remember(airQuality, hour.epochMillis, settings.showAirQuality) {
        if (settings.showAirQuality) airQuality?.pointAt(hour.epochMillis) else null
    }

    val actualTempC = hour.temperatureC?.median
    val feelsLikeC = hour.apparentTemperatureC ?: actualTempC
    val dewPointC = hour.dewPointC
    val pressureHpa = hour.pressureHpa

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Section Eyebrow + context timestamp (fixed minHeight = 48.dp keeps zero vertical jitter between idle & scrubbed)
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.atmosphere_solar).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                ),
                color = colors.softInk,
                maxLines = 2,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .semantics { heading() },
            )
            if (isInspecting) {
                val scrubbedLabel = formatEditorialDayAndTime(hour.epochMillis, tzId, use24Hour)
                if (onScrubHour != null) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { onScrubHour(null) }
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Inspecting $scrubbedLabel. Tap to reset to now."
                            }
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = scrubbedLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        CloseGlyph(
                            color = colors.softInk,
                            size = if (LocalDensity.current.fontScale >= 1.5f) 12.dp else 10.dp,
                        )
                    }
                } else {
                    Text(
                        text = scrubbedLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                val solarNoonLabel = solarDay.solarNoonMillis?.let {
                    "${stringResource(R.string.solar_noon_label)} ${formatClockTime(it, tzId, use24Hour)}"
                }.orEmpty()
                if (solarNoonLabel.isNotEmpty()) {
                    Text(
                        text = solarNoonLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Custom Canvas Solar Daylight Arc + Golden/Blue Hour & Moon Phase
        SolarDaylightArcBlock(
            solarDay = solarDay,
            moonPhase = moonPhase,
            elevationSamples = elevationSamples,
            hourly = comparison.hourly,
            activeGlobalHourIndex = activeGlobalHourIndex,
            resolvedHourIndex = hourIndex,
            isInspecting = isInspecting,
            timeZoneId = tzId,
            use24Hour = use24Hour,
            onScrubHour = onScrubHour,
            onScrubActiveChange = onScrubActiveChange,
        )

        HorizontalDivider(thickness = 1.dp, color = colors.hairline)

        // 2x2 Minimalist Atmosphere Grid — automatically stacks to 1 column on narrow screens or >= 1.5x font scale
        val density = LocalDensity.current
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val useStackedGrid = shouldStackAtmosphereGrid(
                availableWidthDp = maxWidth.value,
                fontScale = density.fontScale,
                pressureUnit = settings.pressureUnit,
            )
            val peakUvTime = todayPeakUv?.second?.takeIf { todayPeakUv.first >= 1.0 }?.let {
                formatClockTime(it, tzId, use24Hour)
            }
            if (useStackedGrid) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    FeelsLikeCell(
                        feelsLikeC = feelsLikeC,
                        actualTempC = actualTempC,
                        settings = settings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                    )
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                    DewPointCell(
                        dewPointC = dewPointC,
                        humidityPct = hour.humidityPct?.median,
                        settings = settings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                    )
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                    PressureCell(
                        pressureHpa = pressureHpa,
                        trend = pressureTrend,
                        pressureUnit = settings.pressureUnit,
                        canToggleChart = pressureHistory != null,
                        isChartExpanded = showPressureChart && pressureHistory != null,
                        hasRapidDrop = pressureHistory?.hasRapidDrop == true,
                        onToggleChart = {
                            if (pressureHistory != null) {
                                showPressureChart = !showPressureChart
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                    )
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                    UvIndexCell(
                        uvIndex = resolvedUv,
                        peakUvToday = todayPeakUv?.first,
                        peakUvTimeLabel = peakUvTime,
                        isEstimated = uvIsEstimated,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, bottom = 2.dp),
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Row 1: Feels Like | Dew Point
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                    ) {
                        FeelsLikeCell(
                            feelsLikeC = feelsLikeC,
                            actualTempC = actualTempC,
                            settings = settings,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp, top = 4.dp, bottom = 10.dp),
                        )

                        VerticalHairline(colors.hairline)

                        DewPointCell(
                            dewPointC = dewPointC,
                            humidityPct = hour.humidityPct?.median,
                            settings = settings,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 12.dp, top = 4.dp, bottom = 10.dp),
                        )
                    }

                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)

                    // Row 2: Surface Pressure + 3h Trend (tap to toggle 48h curve) | UV Index + Scale Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                    ) {
                        PressureCell(
                            pressureHpa = pressureHpa,
                            trend = pressureTrend,
                            pressureUnit = settings.pressureUnit,
                            canToggleChart = pressureHistory != null,
                            isChartExpanded = showPressureChart && pressureHistory != null,
                            hasRapidDrop = pressureHistory?.hasRapidDrop == true,
                            onToggleChart = {
                                if (pressureHistory != null) {
                                    showPressureChart = !showPressureChart
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp, top = 10.dp, bottom = 2.dp),
                        )

                        VerticalHairline(colors.hairline)

                        UvIndexCell(
                            uvIndex = resolvedUv,
                            peakUvToday = todayPeakUv?.first,
                            peakUvTimeLabel = peakUvTime,
                            isEstimated = uvIsEstimated,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 12.dp, top = 10.dp, bottom = 2.dp),
                        )
                    }
                }
            }
        }

        if (pressureHistory != null) {
            AnimatedVisibility(
                visible = showPressureChart,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                    BarometricPressureChartBlock(
                        history = pressureHistory,
                        pressureUnit = settings.pressureUnit,
                        activeGlobalHourIndex = activeGlobalHourIndex,
                        timeZoneId = tzId,
                        use24Hour = use24Hour,
                        onScrubHour = onScrubHour,
                        onScrubActiveChange = onScrubActiveChange,
                    )
                }
            }
        }

        if (activeAirQualityPoint != null) {
            HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            AirQualityPollenBlock(
                point = activeAirQualityPoint,
                preferredScale = settings.aqiScale,
                onToggleScale = {
                    val next = if (settings.aqiScale == AqiScale.EUROPEAN) AqiScale.US else AqiScale.EUROPEAN
                    onSetAqiScale(next)
                },
            )
        }
    }
}

@Composable
private fun VerticalHairline(color: Color) {
    Canvas(
        modifier = Modifier
            .width(1.dp)
            .fillMaxHeight(),
    ) {
        drawLine(
            color = color,
            start = Offset(size.width / 2f, 0f),
            end = Offset(size.width / 2f, size.height),
            strokeWidth = size.width,
        )
    }
}

internal fun buildSolarArcA11ySummary(
    solarDay: SolarDay,
    moonPhase: MoonPhaseInfo,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    val sunriseText = solarDay.sunriseMillis?.let { formatClockTime(it, timeZoneId, use24Hour) }
        ?: if (solarDay.isPolarDay) "All day" else "unavailable"
    val sunsetText = solarDay.sunsetMillis?.let { formatClockTime(it, timeZoneId, use24Hour) }
        ?: if (solarDay.isPolarDay) "All day" else "unavailable"
    val daylightHeadline = formatDurationMinutes(solarDay.daylightDurationMinutes)
    val daylightSubtitle = when {
        solarDay.isPolarDay -> "24 hours of daylight"
        solarDay.isPolarNight -> "sun below horizon"
        solarDay.activeLightPhase == SolarLightPhase.GOLDEN_HOUR -> "golden hour now"
        solarDay.activeLightPhase == SolarLightPhase.BLUE_HOUR -> "blue hour now"
        solarDay.remainingDaylightMinutes > 0 -> "${formatDurationMinutes(solarDay.remainingDaylightMinutes)} left"
        solarDay.minutesUntilSunrise != null -> "sunrise in ${formatDurationMinutes(solarDay.minutesUntilSunrise)}"
        else -> "after sunset"
    }
    val beforeNoon = solarDay.solarNoonMillis?.let { solarDay.referenceMillis < it } ?: false
    val activeGoldenRange = if (beforeNoon) {
        solarDay.morningGoldenRange ?: solarDay.eveningGoldenRange
    } else {
        solarDay.eveningGoldenRange ?: solarDay.morningGoldenRange
    }
    val activeBlueRange = if (beforeNoon) {
        solarDay.morningBlueRange ?: solarDay.eveningBlueRange
    } else {
        solarDay.eveningBlueRange ?: solarDay.morningBlueRange
    }
    val goldenText = activeGoldenRange?.let { (start, end) ->
        "${formatClockTime(start, timeZoneId, use24Hour)} to ${formatClockTime(end, timeZoneId, use24Hour)}"
    }
    val blueText = activeBlueRange?.let { (start, end) ->
        "${formatClockTime(start, timeZoneId, use24Hour)} to ${formatClockTime(end, timeZoneId, use24Hour)}"
    }
    return buildString {
        append("Solar daylight. ")
        if (solarDay.isPolarDay) {
            append("Midnight sun, 24 hours of daylight.")
        } else if (solarDay.isPolarNight) {
            append("Polar night, sun stays below the horizon.")
        } else {
            append("Sunrise $sunriseText, sunset $sunsetText, $daylightHeadline of daylight, $daylightSubtitle.")
            if (goldenText != null) append(" Golden hour $goldenText.")
            if (blueText != null) append(" Blue hour $blueText.")
        }
        append(" Moon ${moonPhase.kind.label}, ${moonPhase.illuminationPct}% illuminated.")
    }
}

internal fun buildPressureChartA11ySummary(
    history: PressureHistory48h,
    pressureUnit: PressureUnit,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    val trendWord = when {
        !history.netChangeHpa.isFinite() || abs(history.netChangeHpa) < 1.5 -> "steady"
        history.netChangeHpa > 0.0 -> "rising"
        else -> "falling"
    }
    val minStr = formatPressure(history.minHpa, pressureUnit, includeUnit = false)
    val maxStr = formatPressure(history.maxHpa, pressureUnit)
    val netStr = formatPressureDelta(history.netChangeHpa, pressureUnit, includeUnit = true)
    return buildString {
        append("48-hour barometric pressure $trendWord, ranging from $minStr to $maxStr, net change $netStr.")
        if (history.frontMarkers.isNotEmpty()) {
            history.frontMarkers.forEach { m ->
                val prefix = if (m.isSevere) "Storm front" else "Rapid drop"
                val dropStr = formatPressureDelta(m.dropHpa, pressureUnit, includeUnit = true)
                append(" $prefix $dropStr in ${Formatters.formatCount(m.windowHours, "hour", "hours")} around ${formatDayAndTime(m.epochMillis, timeZoneId, use24Hour)}.")
            }
        }
    }
}

@Composable
private fun SolarDaylightArcBlock(
    solarDay: SolarDay,
    moonPhase: MoonPhaseInfo,
    elevationSamples: DoubleArray,
    hourly: List<HourlyConsensus>,
    activeGlobalHourIndex: Int?,
    resolvedHourIndex: Int,
    isInspecting: Boolean,
    timeZoneId: String,
    use24Hour: Boolean,
    onScrubHour: ((Int?) -> Unit)?,
    onScrubActiveChange: (Boolean) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val haptic = LocalHapticFeedback.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val sunColor = if (colors.isDark) Color(0xFFF5BE41) else Color(0xFFD98B00)
    val goldenColor = if (colors.isDark) Color(0xFFFFB240) else Color(0xFFD47B00)
    val blueHourColor = if (colors.isDark) Color(0xFF7B9BFF) else Color(0xFF3E63D6)
    val moonLitColor = if (colors.isDark) Color(0xFFE6ECF5) else Color(0xFF2D3748)
    val nightDotColor = colors.softInk

    val sunriseText = solarDay.sunriseMillis?.let { formatClockTime(it, timeZoneId, use24Hour) }
        ?: if (solarDay.isPolarDay) "All day" else "–"
    val sunsetText = solarDay.sunsetMillis?.let { formatClockTime(it, timeZoneId, use24Hour) }
        ?: if (solarDay.isPolarDay) "All day" else "–"

    val daylightHeadline = when {
        solarDay.isPolarDay -> "Midnight sun"
        solarDay.isPolarNight -> "Polar night"
        else -> formatDurationMinutes(solarDay.daylightDurationMinutes)
    }
    val daylightSubtitle = when {
        solarDay.isPolarDay -> "24\u00A0h daylight"
        solarDay.isPolarNight -> "Sun below horizon"
        solarDay.activeLightPhase == SolarLightPhase.GOLDEN_HOUR -> "Golden hour now"
        solarDay.activeLightPhase == SolarLightPhase.BLUE_HOUR -> "Blue hour now"
        solarDay.remainingDaylightMinutes > 0 -> "${formatDurationMinutes(solarDay.remainingDaylightMinutes)} left"
        solarDay.minutesUntilSunrise != null -> "Rise in ${formatDurationMinutes(solarDay.minutesUntilSunrise)}"
        else -> "After sunset"
    }

    val beforeNoon = solarDay.solarNoonMillis?.let { solarDay.referenceMillis < it } ?: false
    val activeGoldenRange = if (beforeNoon) {
        solarDay.morningGoldenRange ?: solarDay.eveningGoldenRange
    } else {
        solarDay.eveningGoldenRange ?: solarDay.morningGoldenRange
    }
    val activeBlueRange = if (beforeNoon) {
        solarDay.morningBlueRange ?: solarDay.eveningBlueRange
    } else {
        solarDay.eveningBlueRange ?: solarDay.morningBlueRange
    }
    val goldenText = activeGoldenRange?.let { (start, end) ->
        "${formatClockTime(start, timeZoneId, use24Hour)}–${formatClockTime(end, timeZoneId, use24Hour)}"
    }
    val blueText = activeBlueRange?.let { (start, end) ->
        "${formatClockTime(start, timeZoneId, use24Hour)}–${formatClockTime(end, timeZoneId, use24Hour)}"
    }

    val arcDescription = remember(solarDay, moonPhase, timeZoneId, use24Hour) {
        buildSolarArcA11ySummary(solarDay, moonPhase, timeZoneId, use24Hour)
    }
    val solarDayHourIndices = remember(hourly, solarDay.dayStartMillis, solarDay.dayEndMillis) {
        hourly.indices.filter { idx ->
            val ts = hourly[idx].epochMillis
            ts >= solarDay.dayStartMillis && ts < solarDay.dayEndMillis
        }
    }
    val activeSolarStateDesc = remember(hourly, resolvedHourIndex, isInspecting, daylightSubtitle, timeZoneId, use24Hour) {
        val activeEpoch = hourly.getOrNull(resolvedHourIndex)?.epochMillis
        if (isInspecting && activeEpoch != null) {
            "${formatDayAndTime(activeEpoch, timeZoneId, use24Hour)}, $daylightSubtitle"
        } else {
            ""
        }
    }

    val density = LocalDensity.current
    val padXPx = with(density) { 8.dp.toPx() }
    val currentHourly by rememberUpdatedState(hourly)
    val currentDayStart by rememberUpdatedState(solarDay.dayStartMillis)
    val currentDayEnd by rememberUpdatedState(solarDay.dayEndMillis)
    val currentIsRtl by rememberUpdatedState(isRtl)
    val currentPadXPx by rememberUpdatedState(padXPx)
    val currentActiveGlobalHourIndex by rememberUpdatedState(activeGlobalHourIndex)
    val currentResolvedHourIndex by rememberUpdatedState(resolvedHourIndex)
    val currentSolarDayHourIndices by rememberUpdatedState(solarDayHourIndices)
    val currentOnScrubHour by rememberUpdatedState(onScrubHour)
    val currentOnScrubActiveChange by rememberUpdatedState(onScrubActiveChange)
    val isDraggingRef = remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (isDraggingRef.value) {
                isDraggingRef.value = false
                currentOnScrubActiveChange(false)
            }
        }
    }

    val dayPath = remember { Path() }
    val dayFillPath = remember { Path() }
    val nightPath = remember { Path() }
    val goldenPath = remember { Path() }
    val bluePath = remember { Path() }
    val nightStroke = remember(density) {
        with(density) {
            Stroke(
                width = 1.25.dp.toPx(),
                cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
            )
        }
    }
    val dayStroke = remember(density) {
        with(density) { Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round) }
    }
    val blueStroke = remember(density) {
        with(density) { Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round) }
    }
    val goldenStroke = remember(density) {
        with(density) { Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round) }
    }
    val dayWashColors = remember(sunColor, colors.isDark) {
        listOf(
            sunColor.copy(alpha = if (colors.isDark) 0.24f else 0.18f),
            sunColor.copy(alpha = 0.02f),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = arcDescription
                if (activeSolarStateDesc.isNotEmpty()) {
                    stateDescription = activeSolarStateDesc
                }
                if (currentOnScrubHour != null && solarDayHourIndices.isNotEmpty()) {
                    val actions = ArrayList<CustomAccessibilityAction>(3)
                    val pos = solarDayHourIndices.indexOf(resolvedHourIndex)
                    if (pos < 0 || pos < solarDayHourIndices.lastIndex) {
                        actions.add(
                            CustomAccessibilityAction("Next solar hour") {
                                val indices = currentSolarDayHourIndices
                                if (indices.isEmpty()) return@CustomAccessibilityAction false
                                val curPos = indices.indexOf(currentResolvedHourIndex)
                                val nextIdx = if (curPos < 0) indices.first() else indices[(curPos + 1).coerceAtMost(indices.lastIndex)]
                                currentOnScrubHour?.invoke(nextIdx)
                                true
                            },
                        )
                    }
                    if (pos > 0) {
                        actions.add(
                            CustomAccessibilityAction("Previous solar hour") {
                                val indices = currentSolarDayHourIndices
                                if (indices.isEmpty()) return@CustomAccessibilityAction false
                                val curPos = indices.indexOf(currentResolvedHourIndex)
                                if (curPos <= 0) return@CustomAccessibilityAction false
                                currentOnScrubHour?.invoke(indices[curPos - 1])
                                true
                            },
                        )
                    }
                    if (isInspecting) {
                        actions.add(
                            CustomAccessibilityAction("Reset to now") {
                                currentOnScrubHour?.invoke(null)
                                true
                            },
                        )
                    }
                    if (actions.isNotEmpty()) {
                        customActions = actions
                    }
                }
            },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp)
                .pointerInput(Unit) {
                    fun hourAt(xPx: Float): Int? {
                        val plotLeft = currentPadXPx
                        val plotRight = (size.width.toFloat() - currentPadXPx).coerceAtLeast(plotLeft + 1f)
                        return solarArcHourIndexForX(
                            xPx = xPx,
                            plotLeft = plotLeft,
                            plotRight = plotRight,
                            dayStartMillis = currentDayStart,
                            dayEndMillis = currentDayEnd,
                            hourly = currentHourly,
                            isRtl = currentIsRtl,
                        )
                    }

                    detectTapGestures { offset ->
                        val cb = currentOnScrubHour ?: return@detectTapGestures
                        val tapped = hourAt(offset.x) ?: return@detectTapGestures
                        val next = resolveTapScrubHour(currentActiveGlobalHourIndex, tapped)
                        if (next != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        cb(next)
                    }
                }
                .pointerInput(Unit) {
                    fun hourAt(xPx: Float): Int? {
                        val plotLeft = currentPadXPx
                        val plotRight = (size.width.toFloat() - currentPadXPx).coerceAtLeast(plotLeft + 1f)
                        return solarArcHourIndexForX(
                            xPx = xPx,
                            plotLeft = plotLeft,
                            plotRight = plotRight,
                            dayStartMillis = currentDayStart,
                            dayEndMillis = currentDayEnd,
                            hourly = currentHourly,
                            isRtl = currentIsRtl,
                        )
                    }

                    var lastDraggedHour: Int? = null
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            val cb = currentOnScrubHour ?: return@detectHorizontalDragGestures
                            val target = resolveDragScrubHour(hourAt(offset.x)) ?: return@detectHorizontalDragGestures
                            isDraggingRef.value = true
                            currentOnScrubActiveChange(true)
                            lastDraggedHour = target
                            if (target != currentActiveGlobalHourIndex) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            cb(target)
                        },
                        onHorizontalDrag = { change, _ ->
                            val cb = currentOnScrubHour ?: return@detectHorizontalDragGestures
                            change.consume()
                            val target = resolveDragScrubHour(hourAt(change.position.x)) ?: return@detectHorizontalDragGestures
                            if (target != lastDraggedHour) {
                                lastDraggedHour = target
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                cb(target)
                            }
                        },
                        onDragEnd = {
                            if (isDraggingRef.value) {
                                isDraggingRef.value = false
                                lastDraggedHour = null
                                currentOnScrubActiveChange(false)
                            }
                        },
                        onDragCancel = {
                            if (isDraggingRef.value) {
                                isDraggingRef.value = false
                                lastDraggedHour = null
                                currentOnScrubActiveChange(false)
                            }
                        },
                    )
                }
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val padTop = 10.dp.toPx()
                    val padBottom = 10.dp.toPx()
                    val plotH = (h - padTop - padBottom).coerceAtLeast(1f)
                    val horizonFrac = when {
                        solarDay.isPolarDay -> 0.84f
                        solarDay.isPolarNight -> 0.22f
                        else -> 0.62f
                    }
                    val horizonY = padTop + plotH * horizonFrac
                    val dayWashBrush = Brush.verticalGradient(
                        colors = dayWashColors,
                        startY = padTop,
                        endY = horizonY,
                    )

                    onDrawBehind {
                        if (w <= 2f || h <= padTop + padBottom + 4f || elevationSamples.size < 2) return@onDrawBehind

                        val padX = padXPx
                        val plotW = (w - padX * 2f).coerceAtLeast(1f)

                        var minElev = -12.0
                        var maxElev = 12.0
                        for (e in elevationSamples) {
                            if (!e.isFinite()) continue
                            if (e < minElev) minElev = e
                            if (e > maxElev) maxElev = e
                        }
                        val aboveSpan = (maxElev - SolarCalculator.DAYLIGHT_HORIZON_DEG).coerceAtLeast(8.0)
                        val belowSpan = (SolarCalculator.DAYLIGHT_HORIZON_DEG - minElev).coerceAtLeast(8.0)

                        fun xForFrac(frac: Double): Float {
                            val clamped = frac.coerceIn(0.0, 1.0).toFloat()
                            return if (isRtl) w - padX - plotW * clamped else padX + plotW * clamped
                        }
                        fun yForElev(elev: Double): Float {
                            if (!elev.isFinite()) return horizonY
                            return if (elev >= SolarCalculator.DAYLIGHT_HORIZON_DEG) {
                                val t = ((elev - SolarCalculator.DAYLIGHT_HORIZON_DEG) / aboveSpan).coerceIn(0.0, 1.0).toFloat()
                                horizonY - (horizonY - padTop) * t
                            } else {
                                val t = ((SolarCalculator.DAYLIGHT_HORIZON_DEG - elev) / belowSpan).coerceIn(0.0, 1.0).toFloat()
                                horizonY + (padTop + plotH - horizonY) * t
                            }
                        }

                        // Horizon hairline
                        drawLine(
                            color = colors.strongLine.copy(alpha = 0.7f),
                            start = Offset(padX, horizonY),
                            end = Offset(w - padX, horizonY),
                            strokeWidth = 1.dp.toPx(),
                        )

                        val n = elevationSamples.size
                        val denom = (n - 1).toDouble()

                        // Night curve (dashed muted line) + Daylight curve + warm daylight fill
                        nightPath.rewind()
                        dayPath.rewind()
                        dayFillPath.rewind()

                        var inNight = false
                        var inDay = false
                        var dayStartX = 0f
                        var lastDayX = 0f

                        for (i in 0 until n) {
                            val elev = elevationSamples[i]
                            if (!elev.isFinite()) {
                                inNight = false
                                inDay = false
                                continue
                            }
                            val frac = i / denom
                            val x = xForFrac(frac)
                            val y = yForElev(elev)
                            val isAbove = elev >= SolarCalculator.DAYLIGHT_HORIZON_DEG

                            if (isAbove) {
                                if (!inDay) {
                                    dayPath.moveTo(x, y)
                                    dayFillPath.moveTo(x, horizonY)
                                    dayFillPath.lineTo(x, y)
                                    dayStartX = x
                                    inDay = true
                                } else {
                                    dayPath.lineTo(x, y)
                                    dayFillPath.lineTo(x, y)
                                }
                                lastDayX = x
                                inNight = false
                            } else {
                                if (inDay) {
                                    dayFillPath.lineTo(x, horizonY)
                                    dayFillPath.lineTo(dayStartX, horizonY)
                                    dayFillPath.close()
                                    inDay = false
                                }
                                if (!inNight) {
                                    nightPath.moveTo(x, y)
                                    inNight = true
                                } else {
                                    nightPath.lineTo(x, y)
                                }
                            }
                        }
                        if (inDay) {
                            dayFillPath.lineTo(lastDayX, horizonY)
                            dayFillPath.lineTo(dayStartX, horizonY)
                            dayFillPath.close()
                        }

                        // Soft daylight wash above horizon
                        if (!solarDay.isPolarNight) {
                            drawPath(path = dayFillPath, brush = dayWashBrush)
                        }

                        // Dashed below-horizon arc
                        drawPath(path = nightPath, color = colors.strongLine, style = nightStroke)

                        // Crisp daylight arc
                        drawPath(path = dayPath, color = sunColor, style = dayStroke)

                        // Subtle Blue Hour (-6°..-0.833°) & Golden Hour (-0.833°..+6°) horizon twilight accents
                        val daySpan = (solarDay.dayEndMillis - solarDay.dayStartMillis).coerceAtLeast(1L).toDouble()
                        val bandThickness = 3.dp.toPx()

                        fun drawHorizonBand(range: Pair<Long, Long>?, color: Color, yOffset: Float) {
                            if (range == null) return
                            val x1 = xForFrac((range.first - solarDay.dayStartMillis) / daySpan)
                            val x2 = xForFrac((range.second - solarDay.dayStartMillis) / daySpan)
                            if (abs(x2 - x1) < 1.5f) return
                            drawLine(
                                color = color,
                                start = Offset(x1, horizonY + yOffset),
                                end = Offset(x2, horizonY + yOffset),
                                strokeWidth = bandThickness,
                                cap = StrokeCap.Round,
                            )
                        }

                        drawHorizonBand(solarDay.morningBlueRange, blueHourColor.copy(alpha = if (colors.isDark) 0.72f else 0.62f), bandThickness * 0.65f)
                        drawHorizonBand(solarDay.eveningBlueRange, blueHourColor.copy(alpha = if (colors.isDark) 0.72f else 0.62f), bandThickness * 0.65f)
                        drawHorizonBand(solarDay.morningGoldenRange, goldenColor.copy(alpha = if (colors.isDark) 0.85f else 0.75f), -bandThickness * 0.65f)
                        drawHorizonBand(solarDay.eveningGoldenRange, goldenColor.copy(alpha = if (colors.isDark) 0.85f else 0.75f), -bandThickness * 0.65f)

                        // Emphasize Golden Hour / Blue Hour curve segments softly
                        goldenPath.rewind()
                        bluePath.rewind()
                        var inGolden = false
                        var inBlue = false
                        for (i in 0 until n) {
                            val elev = elevationSamples[i]
                            if (!elev.isFinite()) {
                                inGolden = false
                                inBlue = false
                                continue
                            }
                            val x = xForFrac(i / denom)
                            val y = yForElev(elev)
                            if (elev > SolarCalculator.DAYLIGHT_HORIZON_DEG && elev <= SolarCalculator.GOLDEN_HOUR_TOP_DEG) {
                                if (!inGolden) { goldenPath.moveTo(x, y); inGolden = true } else goldenPath.lineTo(x, y)
                            } else {
                                inGolden = false
                            }
                            if (elev >= SolarCalculator.CIVIL_TWILIGHT_DEG && elev <= SolarCalculator.DAYLIGHT_HORIZON_DEG) {
                                if (!inBlue) { bluePath.moveTo(x, y); inBlue = true } else bluePath.lineTo(x, y)
                            } else {
                                inBlue = false
                            }
                        }
                        drawPath(
                            path = bluePath,
                            color = blueHourColor.copy(alpha = if (colors.isDark) 0.85f else 0.75f),
                            style = blueStroke,
                        )
                        drawPath(path = goldenPath, color = goldenColor, style = goldenStroke)

                        // Solar noon subtle tick
                        solarDay.solarNoonMillis?.let { noon ->
                            val noonFrac = ((noon - solarDay.dayStartMillis) / daySpan).coerceIn(0.0, 1.0)
                            val nx = xForFrac(noonFrac)
                            val ny = yForElev(solarDay.maxElevationDeg)
                            drawLine(
                                color = colors.hairline,
                                start = Offset(nx, ny + 4.dp.toPx()),
                                end = Offset(nx, horizonY),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }

                        // Horizon anchor ticks at Sunrise and Sunset (zero list allocation)
                        val tickHalf = 3.dp.toPx()
                        fun drawAnchorTick(eventMillis: Long?) {
                            if (eventMillis == null) return
                            val frac = ((eventMillis - solarDay.dayStartMillis) / daySpan).coerceIn(0.0, 1.0)
                            val ex = xForFrac(frac)
                            drawLine(
                                color = sunColor,
                                start = Offset(ex, horizonY - tickHalf),
                                end = Offset(ex, horizonY + tickHalf),
                                strokeWidth = 1.5.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                        drawAnchorTick(solarDay.sunriseMillis)
                        drawAnchorTick(solarDay.sunsetMillis)

                        // Active Sun / Moon Marker + scrubbed hairline
                        val curX = xForFrac(solarDay.dayFraction)
                        val curY = yForElev(solarDay.currentElevationDeg)
                        if (isInspecting) {
                            drawLine(
                                color = colors.ink.copy(alpha = if (colors.isDark) 0.48f else 0.38f),
                                start = Offset(curX, padTop),
                                end = Offset(curX, padTop + plotH),
                                strokeWidth = 1.25.dp.toPx(),
                            )
                        }
                        val activeColor = when {
                            solarDay.activeLightPhase == SolarLightPhase.GOLDEN_HOUR -> goldenColor
                            solarDay.activeLightPhase == SolarLightPhase.BLUE_HOUR -> blueHourColor
                            solarDay.isDaylight -> sunColor
                            else -> nightDotColor
                        }
                        val haloAlpha = when {
                            solarDay.isDaylight -> if (colors.isDark) 0.28f else 0.22f
                            solarDay.activeLightPhase == SolarLightPhase.BLUE_HOUR -> if (colors.isDark) 0.30f else 0.22f
                            isInspecting -> if (colors.isDark) 0.20f else 0.14f
                            else -> 0f
                        }
                        if (haloAlpha > 0f) {
                            drawCircle(
                                color = activeColor.copy(alpha = haloAlpha),
                                radius = if (isInspecting) 10.dp.toPx() else 9.dp.toPx(),
                                center = Offset(curX, curY),
                            )
                        }
                        drawCircle(
                            color = colors.paper,
                            radius = if (isInspecting) 5.5.dp.toPx() else 5.dp.toPx(),
                            center = Offset(curX, curY),
                        )
                        drawCircle(
                            color = activeColor,
                            radius = if (isInspecting) 3.8.dp.toPx() else 3.5.dp.toPx(),
                            center = Offset(curX, curY),
                        )
                    }
                },
        )

        // Sunrise · Daylight · Sunset footer (reflows cleanly into 2 calm rows at >= 1.5x font scale)
        if (density.fontScale >= 1.5f) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(horizontalAlignment = Alignment.Start) {
                        Text(
                            text = stringResource(R.string.sunrise_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.softInk,
                            maxLines = 1,
                        )
                        Text(
                            text = sunriseText,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.ink,
                            maxLines = 1,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = stringResource(R.string.sunset_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.softInk,
                            maxLines = 1,
                        )
                        Text(
                            text = sunsetText,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.ink,
                            maxLines = 1,
                        )
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = daylightHeadline,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ink,
                        maxLines = 1,
                    )
                    Text(
                        text = "· $daylightSubtitle",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
                        maxLines = 1,
                    )
                }
            }
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(horizontalAlignment = Alignment.Start) {
                    Text(
                        text = stringResource(R.string.sunrise_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
                        maxLines = 1,
                    )
                    Text(
                        text = sunriseText,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ink,
                        maxLines = 1,
                    )
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = daylightHeadline,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ink,
                        maxLines = 1,
                    )
                    Text(
                        text = daylightSubtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
                        maxLines = 1,
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = stringResource(R.string.sunset_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
                        maxLines = 1,
                    )
                    Text(
                        text = sunsetText,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ink,
                        maxLines = 1,
                    )
                }
            }
        }

        // Compact Golden / Blue Hour + Offline Moon Phase strip (wraps cleanly at 2x font)
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Golden & Blue Hour times
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (goldenText != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Canvas(modifier = Modifier.size(6.dp)) { drawCircle(color = goldenColor) }
                        Text(
                            text = bindNonBreakingWeatherUnits("${stringResource(R.string.golden_hour_short)} $goldenText"),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (solarDay.activeLightPhase == SolarLightPhase.GOLDEN_HOUR) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (solarDay.activeLightPhase == SolarLightPhase.GOLDEN_HOUR) colors.ink else colors.softInk,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (blueText != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Canvas(modifier = Modifier.size(6.dp)) { drawCircle(color = blueHourColor) }
                        Text(
                            text = bindNonBreakingWeatherUnits("${stringResource(R.string.blue_hour_short)} $blueText"),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (solarDay.activeLightPhase == SolarLightPhase.BLUE_HOUR) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (solarDay.activeLightPhase == SolarLightPhase.BLUE_HOUR) colors.ink else colors.softInk,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Right: Geometric Moon Phase glyph + name + illumination %
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MoonPhaseGlyph(
                    phaseFraction = moonPhase.phaseFraction,
                    litColor = moonLitColor,
                    ringColor = colors.softInk,
                    size = 15.dp,
                )
                Column(horizontalAlignment = if (density.fontScale >= 1.4f) Alignment.Start else Alignment.End) {
                    Text(
                        text = moonPhase.kind.label,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = colors.ink,
                        maxLines = 1,
                    )
                    Text(
                        text = "${moonPhase.illuminationPct}% lit",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun FeelsLikeCell(
    feelsLikeC: Double?,
    actualTempC: Double?,
    settings: AppSettings,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val safeFeels = feelsLikeC?.takeIf { it.isFinite() }
    val safeActual = actualTempC?.takeIf { it.isFinite() }
    val valueText = safeFeels?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
    val diffC = if (safeFeels != null && safeActual != null) safeFeels - safeActual else null
    val subtitle = when {
        diffC == null -> "Apparent temperature"
        abs(convertTemperatureDelta(diffC, settings.tempUnit)) < 0.6 -> "Matches actual"
        diffC < 0 -> "${Formatters.formatNumber(abs(convertTemperatureDelta(diffC, settings.tempUnit)), 0)}° colder than actual"
        else -> "${Formatters.formatNumber(abs(convertTemperatureDelta(diffC, settings.tempUnit)), 0)}° warmer than actual"
    }

    val spokenValue = safeFeels?.let { formatTemperature(it, settings.tempUnit) } ?: "unavailable"

    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Feels like $spokenValue. $subtitle"
        },
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.feels_like).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                ),
                color = colors.softInk,
                maxLines = 1,
            )
        }
        Text(
            text = valueText,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.ink,
            maxLines = 1,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = colors.softInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DewPointCell(
    dewPointC: Double?,
    humidityPct: Double?,
    settings: AppSettings,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val safeDew = dewPointC?.takeIf { it.isFinite() }
    val safeHumidity = humidityPct?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
    val valueText = safeDew?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
    val comfort = safeDew?.let(::dewPointComfortLabel)?.takeIf { it.isNotEmpty() }
    val subtitle = buildString {
        if (comfort != null) append(comfort)
        if (safeHumidity != null) {
            if (isNotEmpty()) append(" · ")
            append("${safeHumidity.roundToInt()}% RH")
        }
        if (isEmpty()) append("Moisture threshold")
    }

    val spokenSubtitle = buildString {
        if (comfort != null) append(comfort)
        if (safeHumidity != null) {
            if (isNotEmpty()) append(", ")
            append("${safeHumidity.roundToInt()} percent relative humidity")
        }
        if (isEmpty()) append("Moisture threshold")
    }

    val spokenValue = safeDew?.let { formatTemperature(it, settings.tempUnit) } ?: "unavailable"

    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Dew point $spokenValue. $spokenSubtitle"
        },
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.dew_point).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                ),
                color = colors.softInk,
                maxLines = 1,
            )
        }
        Text(
            text = valueText,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.ink,
            maxLines = 1,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = colors.softInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PressureCell(
    pressureHpa: Double?,
    trend: PressureTrend?,
    pressureUnit: PressureUnit,
    canToggleChart: Boolean,
    isChartExpanded: Boolean,
    hasRapidDrop: Boolean,
    onToggleChart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val triggerMetrics = remember(density.fontScale) {
        resolveAtmosphereTriggerMetrics(density.fontScale)
    }
    val valueText = pressureHpa?.let { formatPressure(it, pressureUnit) } ?: "–"
    val subtitle = if (trend != null) {
        bindNonBreakingWeatherUnits("${trend.direction.label} · ${formatPressureDelta(trend.deltaHpa, pressureUnit)} / 3 h")
    } else {
        "Sea-level pressure"
    }
    val arrowColor = when (trend?.direction) {
        PressureTrendDirection.RISING -> colors.positive
        PressureTrendDirection.FALLING -> colors.caution
        else -> colors.softInk
    }

    val rawToggleLabel = stringResource(R.string.pressure_toggle_label)
    val a11y = remember(pressureHpa, trend, pressureUnit, canToggleChart, isChartExpanded, hasRapidDrop, rawToggleLabel) {
        buildPressureTriggerA11yState(
            pressureHpa = pressureHpa,
            trend = trend,
            pressureUnit = pressureUnit,
            canToggleChart = canToggleChart,
            isChartExpanded = isChartExpanded,
            hasRapidDrop = hasRapidDrop,
            rawToggleLabel = rawToggleLabel,
        )
    }

    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val triggerTonalWash = if (isPressed || isHovered) colors.wash else Color.Transparent

    val cellModifier = if (canToggleChart) {
        modifier
            .heightIn(min = triggerMetrics.minTouchTargetDp.dp)
            .clip(RoundedCornerShape(8.dp))
            .hoverable(interactionSource = interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Button,
                onClickLabel = a11y.clickLabel,
                onClick = onToggleChart,
            )
            .semantics(mergeDescendants = true) {
                stateDescription = a11y.stateDescription
                contentDescription = a11y.contentDescription
            }
    } else {
        modifier.semantics(mergeDescendants = true) {
            contentDescription = a11y.contentDescription
        }
    }

    Column(
        modifier = cellModifier,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.surface_pressure).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                ),
                color = colors.softInk,
                maxLines = 1,
                modifier = Modifier.padding(end = 8.dp),
            )
            if (canToggleChart) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(triggerTonalWash)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(triggerMetrics.itemSpacingDp.dp),
                ) {
                    if (hasRapidDrop) {
                        Box(
                            modifier = Modifier
                                .size(triggerMetrics.alertDotDp.dp)
                                .clip(CircleShape)
                                .background(colors.danger),
                        )
                    }
                    Text(
                        text = a11y.labelText,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (isChartExpanded) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (isChartExpanded) colors.ink else colors.softInk,
                        maxLines = 1,
                        softWrap = false,
                    )
                    ChevronDisclosureGlyph(
                        expanded = isChartExpanded,
                        color = if (isChartExpanded) colors.ink else colors.softInk,
                        size = triggerMetrics.chevronDp.dp,
                    )
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = colors.ink,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (trend != null) {
                PressureTrendArrowGlyph(
                    direction = trend.direction,
                    color = arrowColor,
                    size = triggerMetrics.trendArrowDp.dp,
                )
            }
        }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = colors.softInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BarometricPressureChartBlock(
    history: PressureHistory48h,
    pressureUnit: PressureUnit,
    activeGlobalHourIndex: Int?,
    timeZoneId: String,
    use24Hour: Boolean,
    onScrubHour: ((Int?) -> Unit)?,
    onScrubActiveChange: (Boolean) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val textMeasurer = rememberTextMeasurer()
    val currentActiveGlobalHourIndex by rememberUpdatedState(activeGlobalHourIndex)
    val currentOnScrubHour by rememberUpdatedState(onScrubHour)
    val currentOnScrubActiveChange by rememberUpdatedState(onScrubActiveChange)
    val isDraggingRef = remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (isDraggingRef.value) {
                isDraggingRef.value = false
                currentOnScrubActiveChange(false)
            }
        }
    }

    val points = remember(history.points) {
        history.points.filter { it.medianHpa.isFinite() }
    }
    if (points.size < 2) return

    val lineColor = if (colors.isDark) Color(0xFF5BD4DF) else Color(0xFF147D8B)
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.softInk)
    val refStyle = MaterialTheme.typography.labelSmall.copy(color = colors.softInk.copy(alpha = 0.8f), fontSize = 9.sp)

    val safeMinHpa = remember(history.minHpa, points) {
        if (history.minHpa.isFinite()) history.minHpa
        else points.minOf { minOf(it.medianHpa, it.minHpa.takeIf { v -> v.isFinite() } ?: it.medianHpa) }
    }
    val safeMaxHpa = remember(history.maxHpa, points) {
        if (history.maxHpa.isFinite()) history.maxHpa
        else points.maxOf { maxOf(it.medianHpa, it.maxHpa.takeIf { v -> v.isFinite() } ?: it.medianHpa) }
    }
    val paddedMin = remember(safeMinHpa, safeMaxHpa) {
        val rawSpan = (safeMaxHpa - safeMinHpa).coerceAtLeast(4.0)
        kotlin.math.floor(safeMinHpa - rawSpan * 0.12)
    }
    val paddedMax = remember(safeMinHpa, safeMaxHpa) {
        val rawSpan = (safeMaxHpa - safeMinHpa).coerceAtLeast(4.0)
        kotlin.math.ceil(safeMaxHpa + rawSpan * 0.14)
    }

    val topYLabel = remember(paddedMax, pressureUnit, labelStyle, density) {
        textMeasurer.measure(formatPressure(paddedMax, pressureUnit, includeUnit = false), labelStyle)
    }
    val bottomYLabel = remember(paddedMin, pressureUnit, labelStyle, density) {
        textMeasurer.measure(formatPressure(paddedMin, pressureUnit, includeUnit = false), labelStyle)
    }
    val stdRefLabel = remember(pressureUnit, refStyle, density) {
        textMeasurer.measure(standardPressureReferenceLabel(pressureUnit), refStyle)
    }
    val axisLabelWidthPx = remember(topYLabel, bottomYLabel, density) {
        maxOf(topYLabel.size.width, bottomYLabel.size.width) + with(density) { 8.dp.toPx() }
    }
    val padRightPx = with(density) { 6.dp.toPx() }
    val currentPoints by rememberUpdatedState(points)
    val currentAxisWidthPx by rememberUpdatedState(axisLabelWidthPx)
    val currentPadRightPx by rememberUpdatedState(padRightPx)
    val currentIsRtl by rememberUpdatedState(isRtl)

    val tickIndices = remember(points.size) {
        val last = points.lastIndex
        listOf(0, last / 3, (last * 2) / 3, last).distinct()
    }
    val measuredTicks = remember(points, tickIndices, timeZoneId, use24Hour, labelStyle, density) {
        tickIndices.map { idx ->
            val label = if (idx == 0) "Now" else formatEditorialDayAndTime(points[idx].epochMillis, timeZoneId, use24Hour)
            idx to textMeasurer.measure(label, labelStyle)
        }
    }

    val bandPath = remember { Path() }
    val linePath = remember { Path() }
    val fillPath = remember { Path() }
    val trianglePath = remember { Path() }
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(5f, 5f), 0f) }
    val lineStroke = remember(density) {
        with(density) { Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round) }
    }
    val fillGradientColors = remember(lineColor, colors.isDark) {
        listOf(
            lineColor.copy(alpha = if (colors.isDark) 0.18f else 0.13f),
            lineColor.copy(alpha = 0.01f),
        )
    }
    val frontMarkerPositions = remember(points, history.frontMarkers) {
        history.frontMarkers.mapNotNull { marker ->
            val idx = points.indexOfFirst { it.hourIndex == marker.hourIndex }
            if (idx >= 0) idx to marker else null
        }
    }
    val scrubbedPointIdx = remember(points, activeGlobalHourIndex) {
        resolveScrubbedPressurePointIndex(points, activeGlobalHourIndex)
    }
    val isScrubbedInChart = scrubbedPointIdx != null
    val activeIdx = scrubbedPointIdx ?: 0
    val activeStateDesc = remember(points, activeIdx, pressureUnit, timeZoneId, use24Hour) {
        val pt = points[activeIdx]
        "${formatDayAndTime(pt.epochMillis, timeZoneId, use24Hour)}: ${formatPressure(pt.medianHpa, pressureUnit)}"
    }

    val headerReadoutText = remember(history, points, scrubbedPointIdx, pressureUnit, timeZoneId, use24Hour) {
        formatPressureChartHeaderReadout(
            history = history,
            scrubbedPoint = scrubbedPointIdx?.let(points::getOrNull),
            pressureUnit = pressureUnit,
            timeZoneId = timeZoneId,
            use24Hour = use24Hour,
        )
    }
    val spoken = remember(history, pressureUnit, timeZoneId, use24Hour) {
        buildPressureChartA11ySummary(history, pressureUnit, timeZoneId, use24Hour)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.pressure_history_48h).uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp,
                    ),
                    color = colors.softInk,
                    maxLines = 1,
                    modifier = Modifier.semantics { heading() },
                )
                if (history.hasRapidDrop) {
                    Text(
                        text = stringResource(R.string.storm_front_badge),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 9.5.sp,
                        ),
                        color = colors.danger,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.danger.copy(alpha = if (colors.isDark) 0.20f else 0.12f))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                text = bindNonBreakingWeatherUnits(headerReadoutText),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (isScrubbedInChart) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = if (isScrubbedInChart) colors.ink else colors.softInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(92.dp * density.fontScale.coerceIn(1f, 1.3f))
                .pointerInput(Unit) {
                    fun hourAt(xPx: Float): Int? {
                        val pts = currentPoints
                        if (pts.isEmpty()) return null
                        val bounds = chartPlotBounds(size.width.toFloat(), currentAxisWidthPx, currentPadRightPx, currentIsRtl)
                        val idx = chartScrubIndexForX(xPx, bounds.plotLeft, bounds.plotRight, pts.size, currentIsRtl) ?: return null
                        return pts[idx].hourIndex
                    }

                    detectTapGestures { offset ->
                        val cb = currentOnScrubHour ?: return@detectTapGestures
                        val tapped = hourAt(offset.x) ?: return@detectTapGestures
                        val next = resolveTapScrubHour(currentActiveGlobalHourIndex, tapped)
                        if (next != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        cb(next)
                    }
                }
                .pointerInput(Unit) {
                    fun hourAt(xPx: Float): Int? {
                        val pts = currentPoints
                        if (pts.isEmpty()) return null
                        val bounds = chartPlotBounds(size.width.toFloat(), currentAxisWidthPx, currentPadRightPx, currentIsRtl)
                        val idx = chartScrubIndexForX(xPx, bounds.plotLeft, bounds.plotRight, pts.size, currentIsRtl) ?: return null
                        return pts[idx].hourIndex
                    }

                    var lastDraggedHour: Int? = null
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            val cb = currentOnScrubHour ?: return@detectHorizontalDragGestures
                            val target = resolveDragScrubHour(hourAt(offset.x)) ?: return@detectHorizontalDragGestures
                            isDraggingRef.value = true
                            currentOnScrubActiveChange(true)
                            lastDraggedHour = target
                            if (target != currentActiveGlobalHourIndex) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            cb(target)
                        },
                        onHorizontalDrag = { change, _ ->
                            val cb = currentOnScrubHour ?: return@detectHorizontalDragGestures
                            change.consume()
                            val target = resolveDragScrubHour(hourAt(change.position.x)) ?: return@detectHorizontalDragGestures
                            if (target != lastDraggedHour) {
                                lastDraggedHour = target
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                cb(target)
                            }
                        },
                        onDragEnd = {
                            if (isDraggingRef.value) {
                                isDraggingRef.value = false
                                lastDraggedHour = null
                                currentOnScrubActiveChange(false)
                            }
                        },
                        onDragCancel = {
                            if (isDraggingRef.value) {
                                isDraggingRef.value = false
                                lastDraggedHour = null
                                currentOnScrubActiveChange(false)
                            }
                        },
                    )
                }
                .semantics {
                    contentDescription = spoken
                    stateDescription = activeStateDesc
                    if (currentOnScrubHour != null && points.size > 1) {
                        val actions = ArrayList<CustomAccessibilityAction>(3)
                        if (activeIdx < points.lastIndex) {
                            actions.add(
                                CustomAccessibilityAction("Next pressure hour") {
                                    currentOnScrubHour?.invoke(points[(activeIdx + 1).coerceAtMost(points.lastIndex)].hourIndex)
                                    true
                                },
                            )
                        }
                        if (activeIdx > 0) {
                            actions.add(
                                CustomAccessibilityAction("Previous pressure hour") {
                                    currentOnScrubHour?.invoke(points[(activeIdx - 1).coerceAtLeast(0)].hourIndex)
                                    true
                                },
                            )
                        }
                        if (currentActiveGlobalHourIndex != null) {
                            actions.add(
                                CustomAccessibilityAction("Reset to now") {
                                    currentOnScrubHour?.invoke(null)
                                    true
                                },
                            )
                        }
                        customActions = actions
                    }
                }
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val padTop = 8.dp.toPx()
                    val axisBottomH = (measuredTicks.firstOrNull()?.second?.size?.height ?: 12) + 4.dp.toPx()
                    val plotBottom = (h - axisBottomH).coerceAtLeast(padTop + 12f)
                    val fillBrush = Brush.verticalGradient(
                        colors = fillGradientColors,
                        startY = padTop,
                        endY = plotBottom,
                    )

                    onDrawBehind {
                        if (w <= 20f || h <= padTop + axisBottomH + 8f) return@onDrawBehind

                        val bounds = chartPlotBounds(w, axisLabelWidthPx, padRightPx, isRtl)
                        val plotLeft = bounds.plotLeft
                        val plotRight = bounds.plotRight
                        val plotW = bounds.plotWidth.coerceAtLeast(10f)
                        val plotH = (plotBottom - padTop).coerceAtLeast(12f)

                        val span = (paddedMax - paddedMin).coerceAtLeast(2.0)
                        val n = points.size

                        fun xForIdx(i: Int): Float = chartXForIndex(i, n, plotLeft, plotW, isRtl)
                        fun yForHpa(hpa: Double): Float {
                            val frac = ((hpa - paddedMin) / span).toFloat().coerceIn(0f, 1f)
                            return plotBottom - frac * plotH
                        }
                        fun hasPressureGapBefore(i: Int): Boolean {
                            if (i <= 0) return false
                            val prev = points[i - 1]
                            val curr = points[i]
                            return (curr.hourIndex - prev.hourIndex) > 1 || isChartTimeGap(prev.epochMillis, curr.epochMillis)
                        }

                        // Top & bottom subtle hairlines
                        drawLine(colors.hairline, Offset(plotLeft, padTop), Offset(plotRight, padTop), 0.75.dp.toPx())
                        drawLine(colors.hairline, Offset(plotLeft, plotBottom), Offset(plotRight, plotBottom), 0.75.dp.toPx())

                        // Standard sea-level atmosphere 1013 hPa reference line when inside range
                        if (1013.25 in (paddedMin + 0.8)..(paddedMax - 0.8)) {
                            val refY = yForHpa(1013.25)
                            drawLine(
                                color = colors.strongLine.copy(alpha = 0.65f),
                                start = Offset(plotLeft, refY),
                                end = Offset(plotRight, refY),
                                strokeWidth = 0.9.dp.toPx(),
                                pathEffect = dashEffect,
                            )
                            val refW = stdRefLabel.size.width.toFloat()
                            val refH = stdRefLabel.size.height.toFloat()
                            val refX = if (isRtl) {
                                clampCanvasLabelLeftPx(plotLeft + 2.dp.toPx(), refW, plotLeft, plotRight, w)
                            } else {
                                clampCanvasLabelLeftPx(plotRight - refW, refW, plotLeft, plotRight, w)
                            }
                            val refLabelY = (refY - refH - 1.dp.toPx()).coerceAtLeast(padTop)
                            val fitsInsidePlot = refW + 4.dp.toPx() <= plotW
                            if (fitsInsidePlot) {
                                drawText(stdRefLabel, topLeft = Offset(refX, refLabelY))
                            }
                        }

                        // Multi-model pressure spread band (segmented cleanly across missing hours)
                        if (history.hasEnvelopeSpread) {
                            val spreadFill = lineColor.copy(alpha = if (colors.isDark) 0.16f else 0.12f)
                            var runStart = -1
                            fun flushPressureBand(endExclusive: Int) {
                                if (runStart < 0 || endExclusive - runStart < 2) {
                                    runStart = -1
                                    return
                                }
                                bandPath.rewind()
                                bandPath.moveTo(xForIdx(runStart), yForHpa(points[runStart].maxHpa))
                                for (k in (runStart + 1) until endExclusive) {
                                    bandPath.lineTo(xForIdx(k), yForHpa(points[k].maxHpa))
                                }
                                for (k in (endExclusive - 1) downTo runStart) {
                                    bandPath.lineTo(xForIdx(k), yForHpa(points[k].minHpa))
                                }
                                bandPath.close()
                                drawPath(bandPath, color = spreadFill)
                                runStart = -1
                            }
                            for (i in 0 until n) {
                                val pt = points[i]
                                if (pt.minHpa.isFinite() && pt.maxHpa.isFinite()) {
                                    if (runStart >= 0 && hasPressureGapBefore(i)) {
                                        flushPressureBand(i)
                                    }
                                    if (runStart < 0) runStart = i
                                } else {
                                    flushPressureBand(i)
                                }
                            }
                            flushPressureBand(n)
                        }

                        // Consensus pressure line & soft gradient fill (segmented cleanly across missing hours)
                        var segStart = -1
                        val isolatedDotR = 2.6.dp.toPx()
                        fun flushPressureSegment(endExclusive: Int) {
                            if (segStart < 0) return
                            val segLen = endExclusive - segStart
                            if (segLen == 1) {
                                drawCircle(
                                    color = lineColor,
                                    radius = isolatedDotR,
                                    center = Offset(xForIdx(segStart), yForHpa(points[segStart].medianHpa)),
                                )
                            } else if (segLen >= 2) {
                                linePath.rewind()
                                fillPath.rewind()
                                val firstX = xForIdx(segStart)
                                val firstY = yForHpa(points[segStart].medianHpa)
                                linePath.moveTo(firstX, firstY)
                                fillPath.moveTo(firstX, plotBottom)
                                fillPath.lineTo(firstX, firstY)
                                for (k in (segStart + 1) until endExclusive) {
                                    val x = xForIdx(k)
                                    val y = yForHpa(points[k].medianHpa)
                                    linePath.lineTo(x, y)
                                    fillPath.lineTo(x, y)
                                }
                                fillPath.lineTo(xForIdx(endExclusive - 1), plotBottom)
                                fillPath.close()
                                drawPath(path = fillPath, brush = fillBrush)
                                drawPath(path = linePath, color = lineColor, style = lineStroke)
                            }
                            segStart = -1
                        }
                        for (i in 0 until n) {
                            if (segStart >= 0 && hasPressureGapBefore(i)) {
                                flushPressureSegment(i)
                            }
                            if (segStart < 0) segStart = i
                        }
                        flushPressureSegment(n)

                        // Rapid-drop storm-front vertical dashed markers & downward chevrons
                        for (mIdx in frontMarkerPositions.indices) {
                            val (idx, marker) = frontMarkerPositions[mIdx]
                            if (!marker.pressureHpa.isFinite()) continue
                            val mx = xForIdx(idx)
                            val my = yForHpa(marker.pressureHpa)
                            val markerColor = if (marker.isSevere) colors.danger else colors.caution

                            drawLine(
                                color = markerColor.copy(alpha = 0.72f),
                                start = Offset(mx, padTop),
                                end = Offset(mx, plotBottom),
                                strokeWidth = 1.1.dp.toPx(),
                                pathEffect = dashEffect,
                            )

                            val triSize = 4.2.dp.toPx()
                            val triTop = padTop + 1.dp.toPx()
                            trianglePath.rewind()
                            trianglePath.moveTo(mx - triSize, triTop)
                            trianglePath.lineTo(mx + triSize, triTop)
                            trianglePath.lineTo(mx, triTop + triSize * 1.25f)
                            trianglePath.close()
                            drawPath(trianglePath, color = markerColor)

                            drawCircle(color = colors.paper, radius = 4.2.dp.toPx(), center = Offset(mx, my))
                            drawCircle(color = markerColor, radius = 2.8.dp.toPx(), center = Offset(mx, my))
                        }

                        // Active / scrubbed hour highlight (crisp hairline + white-in-dark / black-in-light dot)
                        val ax = xForIdx(activeIdx)
                        val ay = yForHpa(points[activeIdx].medianHpa)
                        drawLine(
                            color = colors.ink.copy(
                                alpha = if (isScrubbedInChart) {
                                    if (colors.isDark) 0.52f else 0.44f
                                } else {
                                    0.32f
                                },
                            ),
                            start = Offset(ax, padTop),
                            end = Offset(ax, plotBottom),
                            strokeWidth = if (isScrubbedInChart) 1.25.dp.toPx() else 1.dp.toPx(),
                        )
                        drawCircle(
                            color = colors.paper,
                            radius = if (isScrubbedInChart) 5.5.dp.toPx() else 4.8.dp.toPx(),
                            center = Offset(ax, ay),
                        )
                        drawCircle(
                            color = colors.ink,
                            radius = if (isScrubbedInChart) 3.5.dp.toPx() else 3.dp.toPx(),
                            center = Offset(ax, ay),
                        )

                        // Y-axis labels (guarded against horizontal plot overlap & vertical collision on narrow/2x screens)
                        val yAxisPad = 6.dp.toPx()
                        val yAxisAvail = (bounds.yAxisRight - bounds.yAxisLeft - yAxisPad).coerceAtLeast(0f)
                        val topY = (padTop - topYLabel.size.height * 0.25f).coerceAtLeast(0f)
                        val bottomY = (plotBottom - bottomYLabel.size.height * 0.75f).coerceAtMost((h - bottomYLabel.size.height).coerceAtLeast(0f))
                        if (topYLabel.size.width <= yAxisAvail + 2f) {
                            val topX = if (isRtl) {
                                (bounds.yAxisLeft + yAxisPad).coerceIn(0f, (w - topYLabel.size.width).coerceAtLeast(0f))
                            } else {
                                (bounds.yAxisRight - topYLabel.size.width - yAxisPad).coerceIn(0f, (w - topYLabel.size.width).coerceAtLeast(0f))
                            }
                            drawText(topYLabel, topLeft = Offset(topX, topY))
                        }
                        if (bottomYLabel.size.width <= yAxisAvail + 2f && bottomY >= topY + topYLabel.size.height + 2.dp.toPx()) {
                            val bottomX = if (isRtl) {
                                (bounds.yAxisLeft + yAxisPad).coerceIn(0f, (w - bottomYLabel.size.width).coerceAtLeast(0f))
                            } else {
                                (bounds.yAxisRight - bottomYLabel.size.width - yAxisPad).coerceIn(0f, (w - bottomYLabel.size.width).coerceAtLeast(0f))
                            }
                            drawText(bottomYLabel, topLeft = Offset(bottomX, bottomY))
                        }

                        // X-axis labels (strictly clamped within canvas & collision-checked in visual order)
                        val tickY = plotBottom + 3.dp.toPx()
                        val xGapPx = 6.dp.toPx()
                        var lastEdge = if (isRtl) Float.POSITIVE_INFINITY else Float.NEGATIVE_INFINITY
                        for ((idx, measured) in measuredTicks) {
                            val labelW = measured.size.width.toFloat()
                            val desiredRaw = when {
                                idx == 0 && !isRtl -> plotLeft
                                idx == 0 && isRtl -> plotRight - labelW
                                idx == n - 1 && !isRtl -> plotRight - labelW
                                idx == n - 1 && isRtl -> plotLeft
                                else -> xForIdx(idx) - labelW / 2f
                            }
                            val clampedX = clampCanvasLabelLeftPx(
                                desiredLeftPx = desiredRaw,
                                labelWidthPx = labelW,
                                preferredMinX = plotLeft,
                                preferredMaxX = plotRight,
                                canvasWidthPx = w,
                            )
                            val fits = if (isRtl) {
                                clampedX + labelW <= lastEdge - xGapPx
                            } else {
                                clampedX >= lastEdge + xGapPx
                            }
                            if (fits) {
                                drawText(measured, topLeft = Offset(clampedX, tickY))
                                lastEdge = if (isRtl) clampedX else clampedX + labelW
                            }
                        }
                    }
                },
        )

        if (history.frontMarkers.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                history.frontMarkers.forEach { marker ->
                    val tint = if (marker.isSevere) colors.danger else colors.caution
                    val whenLabel = formatDayAndTime(marker.epochMillis, timeZoneId, use24Hour)
                    val prefix = if (marker.isSevere) "Storm front" else "Rapid drop"
                    val dropDeltaSpoken = formatPressureDelta(marker.dropHpa, pressureUnit, includeUnit = true)
                    val markerLabel = bindNonBreakingWeatherUnits("$prefix · $dropDeltaSpoken / ${marker.windowHours} h")
                    val markerSpoken = "$prefix, $dropDeltaSpoken over ${Formatters.formatCount(marker.windowHours, "hour", "hours")} around $whenLabel. Tap to inspect hour."
                    Row(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(tint.copy(alpha = if (colors.isDark) 0.18f else 0.10f))
                            .border(0.75.dp, tint.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                            .clickable(enabled = onScrubHour != null, role = Role.Button) {
                                onScrubHour?.invoke(resolveTapScrubHour(activeGlobalHourIndex, marker.hourIndex))
                            }
                            .semantics(mergeDescendants = true) {
                                contentDescription = markerSpoken
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        PressureTrendArrowGlyph(
                            direction = PressureTrendDirection.FALLING,
                            color = tint,
                            size = 11.dp,
                        )
                        Text(
                            text = bindNonBreakingWeatherUnits("$markerLabel · $whenLabel"),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** Custom Canvas 3-hour barometric tendency vector arrow (`↗`, `→`, `↘`). */
@Composable
fun PressureTrendArrowGlyph(
    direction: PressureTrendDirection,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.13f).coerceAtLeast(1.6f)
                val stroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    path.rewind()
                    when (direction) {
                        PressureTrendDirection.RISING -> {
                            drawLine(color, Offset(w * 0.18f, h * 0.78f), Offset(w * 0.80f, h * 0.22f), strokePx, StrokeCap.Round)
                            path.moveTo(w * 0.44f, h * 0.22f)
                            path.lineTo(w * 0.80f, h * 0.22f)
                            path.lineTo(w * 0.80f, h * 0.58f)
                            drawPath(path, color, style = stroke)
                        }
                        PressureTrendDirection.FALLING -> {
                            drawLine(color, Offset(w * 0.18f, h * 0.22f), Offset(w * 0.80f, h * 0.78f), strokePx, StrokeCap.Round)
                            path.moveTo(w * 0.44f, h * 0.78f)
                            path.lineTo(w * 0.80f, h * 0.78f)
                            path.lineTo(w * 0.80f, h * 0.42f)
                            drawPath(path, color, style = stroke)
                        }
                        PressureTrendDirection.STEADY -> {
                            drawLine(color, Offset(w * 0.16f, h * 0.50f), Offset(w * 0.82f, h * 0.50f), strokePx, StrokeCap.Round)
                            path.moveTo(w * 0.58f, h * 0.26f)
                            path.lineTo(w * 0.82f, h * 0.50f)
                            path.lineTo(w * 0.58f, h * 0.74f)
                            drawPath(path, color, style = stroke)
                        }
                    }
                }
            },
    )
}

@Composable
private fun UvIndexCell(
    uvIndex: Double,
    peakUvToday: Double?,
    peakUvTimeLabel: String?,
    isEstimated: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val valueText = formatUvValue(uvIndex)
    val category = uvCategoryLabel(uvIndex)
    val accent = uvAccentColor(uvIndex, colors)
    val subtitle = buildString {
        append(category)
        if (peakUvToday != null && peakUvToday >= 0.5) {
            append(" · Peak ${formatUvValue(peakUvToday)}")
            if (!peakUvTimeLabel.isNullOrBlank()) {
                append(" $peakUvTimeLabel")
            }
        }
        if (isEstimated) {
            append(" · Est.")
        }
    }

    val spokenSubtitle = buildString {
        append(category)
        if (peakUvToday != null && peakUvToday >= 0.5) {
            append(", peak ${formatUvValue(peakUvToday)}")
            if (!peakUvTimeLabel.isNullOrBlank()) {
                append(" at $peakUvTimeLabel")
            }
        }
        if (isEstimated) {
            append(", estimated")
        }
    }

    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "UV index $valueText, $spokenSubtitle"
        },
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.uv_index).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                ),
                color = colors.softInk,
                maxLines = 1,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                maxLines = 1,
            )
            UvScaleBar(
                uvIndex = uvIndex,
                markerColor = colors.ink,
                haloColor = colors.paper,
                accentColor = accent,
                modifier = Modifier
                    .weight(1f)
                    .height(10.dp),
            )
        }
        Text(
            text = bindNonBreakingWeatherUnits(subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = colors.softInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun UvScaleBar(
    uvIndex: Double,
    markerColor: Color,
    haloColor: Color,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val gradientColors = remember(colors, isRtl) {
        val highColor = if (colors.isDark) Color(0xFFFF8148) else Color(0xFFEC6A2C)
        val base = listOf(colors.positive, colors.caution, highColor, colors.danger)
        if (isRtl) base.asReversed() else base
    }

    Box(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val barBrush = Brush.horizontalGradient(colors = gradientColors)
            val barAlpha = if (colors.isDark) 0.72f else 0.65f

            onDrawBehind {
                if (w <= 4f) return@onDrawBehind
                val barH = 3.5.dp.toPx()
                val barY = (h - barH) / 2f
                val r = CornerRadius(barH / 2f, barH / 2f)

                drawRoundRect(
                    brush = barBrush,
                    topLeft = Offset(0f, barY),
                    size = Size(w, barH),
                    cornerRadius = r,
                    alpha = barAlpha,
                )

                val safeUv = if (uvIndex.isFinite()) uvIndex.coerceAtLeast(0.0) else 0.0
                val frac = (safeUv / 11.0).coerceIn(0.0, 1.0).toFloat()
                val rawDotX = if (isRtl) w * (1f - frac) else w * frac
                val dotX = rawDotX.coerceIn(4.dp.toPx(), (w - 4.dp.toPx()).coerceAtLeast(4.dp.toPx()))
                val cy = h / 2f
                drawCircle(color = haloColor, radius = 4.2.dp.toPx(), center = Offset(dotX, cy))
                drawCircle(
                    color = if (safeUv >= 3.0) accentColor else markerColor,
                    radius = 2.8.dp.toPx(),
                    center = Offset(dotX, cy),
                )
            }
        },
    )
}

private fun uvAccentColor(uv: Double, colors: SkysplitColors): Color = when {
    uv < 3.0 -> colors.positive
    uv < 6.0 -> colors.caution
    uv < 8.0 -> if (colors.isDark) Color(0xFFFF8148) else Color(0xFFEC6A2C)
    else -> colors.danger
}

@Composable
private fun AirQualityPollenBlock(
    point: AirQualityPoint,
    preferredScale: AqiScale,
    onToggleScale: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val resolvedScale = point.resolvedScale(preferredScale)
    val aqiValue = point.aqiValue(preferredScale)
    val canSwitchScale = point.europeanAqi != null && point.usAqi != null
    val category = aqiValue?.let { AirQualityMetrics.categoryLabel(it, resolvedScale) }
    val tier = aqiValue?.let { AirQualityMetrics.severityTier(it, resolvedScale) } ?: 0
    val accent = aqiTierColor(tier, colors)
    val pollen = remember(point) { AirQualityMetrics.summarizePollen(point) }
    val locale = LocalLocale.current.platformLocale

    val detailLine = buildString {
        point.pm25?.takeIf { it.isFinite() }?.let {
            append("PM2.5 ${String.format(locale, "%.1f", it.coerceAtLeast(0.0))} µg/m³")
        }
        point.ozone?.takeIf { it.isFinite() }?.let {
            if (isNotEmpty()) append(" · ")
            append("O₃ ${it.coerceAtLeast(0.0).roundToInt()} µg/m³")
        }
        if (pollen.isAvailable) {
            if (isNotEmpty()) append(" · ")
            if (pollen.dominantType != null && pollen.level != PollenLevel.NONE) {
                append("${pollen.dominantType} pollen: ${pollen.level.label}")
            } else {
                append("Pollen: None")
            }
        } else {
            point.pm10?.takeIf { it.isFinite() }?.let {
                if (isNotEmpty()) append(" · ")
                append("PM10 ${it.coerceAtLeast(0.0).roundToInt()} µg/m³")
            }
        }
    }

    val spokenSummary = buildString {
        append("Air quality ")
        if (aqiValue != null) {
            append("$aqiValue, ${category.orEmpty()}, ${resolvedScale.displayName}. ")
        }
        point.pm25?.takeIf { it.isFinite() }?.let { append("PM 2.5 ${String.format(locale, "%.1f", it.coerceAtLeast(0.0))} micrograms per cubic meter. ") }
        point.ozone?.takeIf { it.isFinite() }?.let { append("Ozone ${it.coerceAtLeast(0.0).roundToInt()} micrograms per cubic meter. ") }
        if (pollen.isAvailable) {
            if (pollen.dominantType != null && pollen.level != PollenLevel.NONE) {
                append("${pollen.dominantType} pollen ${pollen.level.label}.")
            } else {
                append("Pollen none.")
            }
        }
    }

    val density = LocalDensity.current
    val triggerMetrics = remember(density.fontScale) {
        resolveAtmosphereTriggerMetrics(density.fontScale)
    }
    val aqiA11y = remember(resolvedScale) {
        buildAqiTriggerA11yState(resolvedScale)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.air_quality).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                ),
                color = colors.softInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(end = 8.dp)
                    .semantics { heading() },
            )

            if (canSwitchScale) {
                val aqiInteractionSource = remember { MutableInteractionSource() }
                val isAqiPressed by aqiInteractionSource.collectIsPressedAsState()
                val isAqiHovered by aqiInteractionSource.collectIsHoveredAsState()
                Box(
                    modifier = Modifier
                        .sizeIn(
                            minWidth = triggerMetrics.minTouchTargetDp.dp,
                            minHeight = triggerMetrics.minTouchTargetDp.dp,
                        )
                        .clip(RoundedCornerShape(8.dp))
                        .hoverable(interactionSource = aqiInteractionSource)
                        .clickable(
                            interactionSource = aqiInteractionSource,
                            indication = LocalIndication.current,
                            role = Role.Button,
                            onClickLabel = aqiA11y.clickLabel,
                            onClick = onToggleScale,
                        )
                        .semantics {
                            contentDescription = aqiA11y.contentDescription
                            stateDescription = aqiA11y.stateDescription
                        },
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isAqiPressed || isAqiHovered) colors.wash else Color.Transparent)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(triggerMetrics.itemSpacingDp.dp),
                    ) {
                        Text(
                            text = aqiA11y.labelText,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Medium,
                            ),
                            color = colors.softInk,
                            maxLines = 1,
                            softWrap = false,
                        )
                        ChevronDownGlyph(
                            color = colors.softInk,
                            size = triggerMetrics.chevronDp.dp,
                        )
                    }
                }
            } else {
                Text(
                    text = aqiA11y.labelText,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { contentDescription = spokenSummary },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val useStackedAqiBar = LocalDensity.current.fontScale >= 1.5f
            if (useStackedAqiBar) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = aqiValue?.toString() ?: "–",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ink,
                        maxLines = 1,
                    )
                    if (category != null) {
                        Text(
                            text = category,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = accent,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (aqiValue != null) {
                    AqiScaleBar(
                        fraction = AirQualityMetrics.scaleFraction(aqiValue, resolvedScale),
                        accentColor = accent,
                        haloColor = colors.paper,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = aqiValue?.toString() ?: "–",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ink,
                        maxLines = 1,
                    )
                    if (category != null) {
                        Text(
                            text = category,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = accent,
                            maxLines = 1,
                        )
                    }
                    if (aqiValue != null) {
                        AqiScaleBar(
                            fraction = AirQualityMetrics.scaleFraction(aqiValue, resolvedScale),
                            accentColor = accent,
                            haloColor = colors.paper,
                            modifier = Modifier
                                .weight(1f)
                                .height(10.dp),
                        )
                    }
                }
            }

            if (detailLine.isNotEmpty()) {
                Text(
                    text = detailLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AqiScaleBar(
    fraction: Float,
    accentColor: Color,
    haloColor: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val gradientColors = remember(colors, isRtl) {
        val moderate = if (colors.isDark) Color(0xFFFF8148) else Color(0xFFEC6A2C)
        val extreme = if (colors.isDark) Color(0xFFB36BFF) else Color(0xFF7B2CBF)
        val base = listOf(colors.positive, colors.caution, moderate, colors.danger, extreme)
        if (isRtl) base.asReversed() else base
    }

    Box(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val barBrush = Brush.horizontalGradient(colors = gradientColors)
            val barAlpha = if (colors.isDark) 0.72f else 0.65f

            onDrawBehind {
                if (w <= 4f) return@onDrawBehind
                val barH = 3.5.dp.toPx()
                val barY = (h - barH) / 2f
                val r = CornerRadius(barH / 2f, barH / 2f)

                drawRoundRect(
                    brush = barBrush,
                    topLeft = Offset(0f, barY),
                    size = Size(w, barH),
                    cornerRadius = r,
                    alpha = barAlpha,
                )

                val clampedFrac = fraction.coerceIn(0f, 1f)
                val rawDotX = if (isRtl) w * (1f - clampedFrac) else w * clampedFrac
                val dotX = rawDotX.coerceIn(4.dp.toPx(), (w - 4.dp.toPx()).coerceAtLeast(4.dp.toPx()))
                val cy = h / 2f
                drawCircle(color = haloColor, radius = 4.2.dp.toPx(), center = Offset(dotX, cy))
                drawCircle(color = accentColor, radius = 2.8.dp.toPx(), center = Offset(dotX, cy))
            }
        },
    )
}

private fun aqiTierColor(tier: Int, colors: SkysplitColors): Color = when (tier) {
    0 -> colors.positive
    1 -> colors.caution
    2 -> if (colors.isDark) Color(0xFFFF8148) else Color(0xFFEC6A2C)
    3 -> colors.danger
    else -> if (colors.isDark) Color(0xFFB36BFF) else Color(0xFF7B2CBF)
}
