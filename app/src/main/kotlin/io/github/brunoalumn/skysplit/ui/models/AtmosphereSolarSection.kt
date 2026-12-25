package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.AirQualityMetrics
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.SolarCalculator
import io.github.brunoalumn.skysplit.core.model.AirQualityForecast
import io.github.brunoalumn.skysplit.core.model.AirQualityPoint
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.MoonPhaseInfo
import io.github.brunoalumn.skysplit.core.model.PollenLevel
import io.github.brunoalumn.skysplit.core.model.PressureTrend
import io.github.brunoalumn.skysplit.core.model.PressureTrendDirection
import io.github.brunoalumn.skysplit.core.model.SolarDay
import io.github.brunoalumn.skysplit.core.model.SolarLightPhase
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.SkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.humidityColor
import io.github.brunoalumn.skysplit.ui.theme.thermalColor
import kotlin.math.abs
import kotlin.math.roundToInt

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
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Section Eyebrow + context timestamp
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.atmosphere_solar).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                ),
                color = colors.softInk,
                maxLines = 1,
                modifier = Modifier.semantics { heading() },
            )
            val contextLabel = if (isInspecting) {
                formatDayAndTime(hour.epochMillis, tzId, use24Hour)
            } else {
                solarDay.solarNoonMillis?.let {
                    "${stringResource(R.string.solar_noon_label)} ${formatClockTime(it, tzId, use24Hour)}"
                } ?: ""
            }
            if (contextLabel.isNotEmpty()) {
                Text(
                    text = contextLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Custom Canvas Solar Daylight Arc + Golden/Blue Hour & Moon Phase
        SolarDaylightArcBlock(
            solarDay = solarDay,
            moonPhase = moonPhase,
            elevationSamples = elevationSamples,
            timeZoneId = tzId,
            use24Hour = use24Hour,
        )

        HorizontalDivider(thickness = 1.dp, color = colors.hairline)

        // 2x2 Minimalist Atmosphere Grid (Feels Like, Dew Point, Pressure + 3h Trend, UV Index)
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

            // Row 2: Surface Pressure + 3h Trend | UV Index + Scale Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
            ) {
                PressureCell(
                    pressureHpa = pressureHpa,
                    trend = pressureTrend,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp, top = 10.dp, bottom = 2.dp),
                )

                VerticalHairline(colors.hairline)

                UvIndexCell(
                    uvIndex = resolvedUv,
                    peakUvToday = todayPeakUv?.first,
                    peakUvTimeLabel = todayPeakUv?.second?.takeIf { (todayPeakUv.first) >= 1.0 }?.let {
                        formatClockTime(it, tzId, use24Hour)
                    },
                    isEstimated = uvIsEstimated,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp, top = 10.dp, bottom = 2.dp),
                )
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

@Composable
private fun SolarDaylightArcBlock(
    solarDay: SolarDay,
    moonPhase: MoonPhaseInfo,
    elevationSamples: DoubleArray,
    timeZoneId: String,
    use24Hour: Boolean,
) {
    val colors = LocalSkysplitColors.current
    val sunColor = if (colors.isDark) Color(0xFFF5BE41) else Color(0xFFD98B00)
    val goldenColor = if (colors.isDark) Color(0xFFFFB240) else Color(0xFFD47B00)
    val blueHourColor = if (colors.isDark) Color(0xFF7B9BFF) else Color(0xFF3E63D6)
    val moonLitColor = if (colors.isDark) Color(0xFFE6ECF5) else Color(0xFF2D3748)
    val nightDotColor = colors.softInk

    val sunriseText = solarDay.sunriseMillis?.let { formatClockTime(it, timeZoneId, use24Hour) }
        ?: if (solarDay.isPolarDay) "00:00" else "–"
    val sunsetText = solarDay.sunsetMillis?.let { formatClockTime(it, timeZoneId, use24Hour) }
        ?: if (solarDay.isPolarDay) "24:00" else "–"

    val daylightHeadline = when {
        solarDay.isPolarDay -> "Midnight sun"
        solarDay.isPolarNight -> "Polar night"
        else -> formatDurationMinutes(solarDay.daylightDurationMinutes)
    }
    val daylightSubtitle = when {
        solarDay.isPolarDay -> "24h daylight"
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

    val arcDescription = buildString {
        append("Solar daylight arc. ")
        if (solarDay.isPolarDay) {
            append("Midnight sun, 24 hours of daylight.")
        } else if (solarDay.isPolarNight) {
            append("Polar night, sun stays below the horizon.")
        } else {
            append("Sunrise $sunriseText, sunset $sunsetText, daylight $daylightHeadline, $daylightSubtitle.")
            if (goldenText != null) append(" Golden hour $goldenText.")
            if (blueText != null) append(" Blue hour $blueText.")
        }
        append(" Moon phase ${moonPhase.kind.label}, ${moonPhase.illuminationPct}% illuminated.")
    }

    val dayPath = remember { Path() }
    val dayFillPath = remember { Path() }
    val nightPath = remember { Path() }
    val goldenPath = remember { Path() }
    val bluePath = remember { Path() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = arcDescription },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp),
        ) {
            val w = size.width
            val h = size.height
            if (w <= 2f || h <= 2f || elevationSamples.size < 2) return@Canvas

            val padX = 8.dp.toPx()
            val padTop = 10.dp.toPx()
            val padBottom = 10.dp.toPx()
            val plotW = (w - padX * 2f).coerceAtLeast(1f)
            val plotH = (h - padTop - padBottom).coerceAtLeast(1f)

            var minElev = -12.0
            var maxElev = 12.0
            for (e in elevationSamples) {
                if (e < minElev) minElev = e
                if (e > maxElev) maxElev = e
            }
            val horizonFrac = when {
                solarDay.isPolarDay -> 0.84f
                solarDay.isPolarNight -> 0.22f
                else -> 0.62f
            }
            val horizonY = padTop + plotH * horizonFrac
            val aboveSpan = (maxElev - SolarCalculator.DAYLIGHT_HORIZON_DEG).coerceAtLeast(8.0)
            val belowSpan = (SolarCalculator.DAYLIGHT_HORIZON_DEG - minElev).coerceAtLeast(8.0)

            fun xForFrac(frac: Double): Float = padX + plotW * frac.coerceIn(0.0, 1.0).toFloat()
            fun yForElev(elev: Double): Float {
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
            nightPath.reset()
            dayPath.reset()
            dayFillPath.reset()

            var inNight = false
            var inDay = false
            var dayStartX = 0f
            var lastDayX = 0f

            for (i in 0 until n) {
                val frac = i / denom
                val x = xForFrac(frac)
                val elev = elevationSamples[i]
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
                drawPath(
                    path = dayFillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            sunColor.copy(alpha = if (colors.isDark) 0.24f else 0.18f),
                            sunColor.copy(alpha = 0.02f),
                        ),
                        startY = padTop,
                        endY = horizonY,
                    ),
                )
            }

            // Dashed below-horizon arc
            drawPath(
                path = nightPath,
                color = colors.strongLine,
                style = Stroke(
                    width = 1.25.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
                ),
            )

            // Crisp daylight arc
            drawPath(
                path = dayPath,
                color = sunColor,
                style = Stroke(
                    width = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )

            // Subtle Blue Hour (-6°..-0.833°) & Golden Hour (-0.833°..+6°) horizon twilight accents
            val daySpan = (solarDay.dayEndMillis - solarDay.dayStartMillis).coerceAtLeast(1L).toDouble()
            val bandThickness = 3.dp.toPx()

            fun drawHorizonBand(range: Pair<Long, Long>?, color: Color, yOffset: Float) {
                if (range == null) return
                val x1 = xForFrac((range.first - solarDay.dayStartMillis) / daySpan)
                val x2 = xForFrac((range.second - solarDay.dayStartMillis) / daySpan)
                if (x2 - x1 < 1.5f) return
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
            goldenPath.reset()
            bluePath.reset()
            var inGolden = false
            var inBlue = false
            for (i in 0 until n) {
                val x = xForFrac(i / denom)
                val elev = elevationSamples[i]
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
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
            )
            drawPath(
                path = goldenPath,
                color = goldenColor,
                style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
            )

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

            // Horizon anchor ticks at Sunrise and Sunset
            val tickHalf = 3.dp.toPx()
            listOfNotNull(solarDay.sunriseMillis, solarDay.sunsetMillis).forEach { eventMillis ->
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

            // Active Sun Marker
            val curX = xForFrac(solarDay.dayFraction)
            val curY = yForElev(solarDay.currentElevationDeg)
            val activeColor = if (solarDay.isDaylight) sunColor else nightDotColor
            if (solarDay.isDaylight) {
                drawCircle(
                    color = sunColor.copy(alpha = if (colors.isDark) 0.28f else 0.22f),
                    radius = 9.dp.toPx(),
                    center = Offset(curX, curY),
                )
            }
            drawCircle(
                color = colors.paper,
                radius = 5.dp.toPx(),
                center = Offset(curX, curY),
            )
            drawCircle(
                color = activeColor,
                radius = 3.5.dp.toPx(),
                center = Offset(curX, curY),
            )
        }

        // Sunrise · Daylight · Sunset footer
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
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

        // Compact Golden / Blue Hour + Offline Moon Phase strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Golden & Blue Hour times
            Column(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (goldenText != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Canvas(modifier = Modifier.size(6.dp)) { drawCircle(color = goldenColor) }
                        Text(
                            text = "${stringResource(R.string.golden_hour_short)} $goldenText",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (solarDay.activeLightPhase == SolarLightPhase.GOLDEN_HOUR) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (solarDay.activeLightPhase == SolarLightPhase.GOLDEN_HOUR) colors.ink else colors.softInk,
                            maxLines = 1,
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
                            text = "${stringResource(R.string.blue_hour_short)} $blueText",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (solarDay.activeLightPhase == SolarLightPhase.BLUE_HOUR) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (solarDay.activeLightPhase == SolarLightPhase.BLUE_HOUR) colors.ink else colors.softInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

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
                Column(horizontalAlignment = Alignment.End) {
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
    val valueText = feelsLikeC?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
    val diffC = if (feelsLikeC != null && actualTempC != null) feelsLikeC - actualTempC else null
    val subtitle = when {
        diffC == null -> "Apparent temperature"
        abs(convertTemperatureDelta(diffC, settings.tempUnit)) < 0.6 -> "Matches actual"
        diffC < 0 -> "${abs(convertTemperatureDelta(diffC, settings.tempUnit)).roundToInt()}° colder than actual"
        else -> "${abs(convertTemperatureDelta(diffC, settings.tempUnit)).roundToInt()}° warmer than actual"
    }

    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Feels like $valueText. $subtitle"
        },
        verticalArrangement = Arrangement.spacedBy(3.dp),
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
            if (feelsLikeC != null) {
                val thermal = colors.thermalColor(feelsLikeC)
                Canvas(modifier = Modifier.size(width = 18.dp, height = 5.dp)) {
                    drawRoundRect(
                        color = thermal,
                        cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
                        size = size,
                    )
                }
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

@Composable
private fun DewPointCell(
    dewPointC: Double?,
    humidityPct: Double?,
    settings: AppSettings,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val valueText = dewPointC?.let { formatTemperature(it, settings.tempUnit) } ?: "–"
    val comfort = dewPointC?.let(::dewPointComfortLabel)
    val subtitle = buildString {
        if (comfort != null) append(comfort)
        if (humidityPct != null) {
            if (isNotEmpty()) append(" · ")
            append("${humidityPct.roundToInt()}% RH")
        }
        if (isEmpty()) append("Moisture threshold")
    }

    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Dew point $valueText. $subtitle"
        },
        verticalArrangement = Arrangement.spacedBy(3.dp),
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
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                maxLines = 1,
            )
            if (dewPointC != null) {
                DewPointDotGauge(
                    dewPointC = dewPointC,
                    activeColor = colors.humidityColor,
                    trackColor = colors.hairline,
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

@Composable
private fun DewPointDotGauge(
    dewPointC: Double,
    activeColor: Color,
    trackColor: Color,
) {
    val level = when {
        dewPointC < 10.0 -> 1
        dewPointC < 16.0 -> 2
        dewPointC < 21.0 -> 3
        else -> 4
    }
    Canvas(modifier = Modifier.size(width = 24.dp, height = 6.dp)) {
        val r = size.height / 2f
        val step = (size.width - r * 2f) / 3f
        for (i in 0 until 4) {
            drawCircle(
                color = if (i < level) activeColor else trackColor,
                radius = r * 0.78f,
                center = Offset(r + i * step, size.height / 2f),
            )
        }
    }
}

@Composable
private fun PressureCell(
    pressureHpa: Double?,
    trend: PressureTrend?,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val valueText = pressureHpa?.let(::formatPressureHpa) ?: "–"
    val subtitle = if (trend != null) {
        "${trend.direction.label} · ${formatPressureDelta(trend.deltaHpa)} / 3h"
    } else {
        "Sea-level pressure"
    }
    val arrowColor = when (trend?.direction) {
        PressureTrendDirection.RISING -> colors.positive
        PressureTrendDirection.FALLING -> colors.caution
        else -> colors.softInk
    }

    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Pressure $valueText. $subtitle"
        },
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = stringResource(R.string.surface_pressure).uppercase(),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
            ),
            color = colors.softInk,
            maxLines = 1,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                maxLines = 1,
            )
            if (trend != null) {
                PressureTrendArrowGlyph(
                    direction = trend.direction,
                    color = arrowColor,
                    size = 15.dp,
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

/** Custom Canvas 3-hour barometric tendency vector arrow (`↗`, `→`, `↘`). */
@Composable
fun PressureTrendArrowGlyph(
    direction: PressureTrendDirection,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
) {
    val path = remember { Path() }
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val strokePx = (w * 0.13f).coerceAtLeast(1.6f)
        val stroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
        path.reset()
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

    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "UV index $valueText, $subtitle"
        },
        verticalArrangement = Arrangement.spacedBy(3.dp),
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
            text = subtitle,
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
    val lowColor = colors.positive
    val modColor = colors.caution
    val highColor = if (colors.isDark) Color(0xFFFF8148) else Color(0xFFEC6A2C)
    val extremeColor = colors.danger

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 4f) return@Canvas
        val barH = 3.5.dp.toPx()
        val barY = (h - barH) / 2f
        val r = CornerRadius(barH / 2f, barH / 2f)

        drawRoundRect(
            brush = Brush.horizontalGradient(
                colors = listOf(lowColor, modColor, highColor, extremeColor),
            ),
            topLeft = Offset(0f, barY),
            size = Size(w, barH),
            cornerRadius = r,
            alpha = if (colors.isDark) 0.72f else 0.65f,
        )

        val frac = (uvIndex / 11.0).coerceIn(0.0, 1.0).toFloat()
        val dotX = (w * frac).coerceIn(4.dp.toPx(), (w - 4.dp.toPx()).coerceAtLeast(4.dp.toPx()))
        val cy = h / 2f
        drawCircle(color = haloColor, radius = 4.2.dp.toPx(), center = Offset(dotX, cy))
        drawCircle(
            color = if (uvIndex >= 3.0) accentColor else markerColor,
            radius = 2.8.dp.toPx(),
            center = Offset(dotX, cy),
        )
    }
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
        point.pm25?.let {
            append("PM2.5 ${String.format(locale, "%.1f", it)} µg/m³")
        }
        point.ozone?.let {
            if (isNotEmpty()) append(" · ")
            append("O₃ ${it.roundToInt()} µg/m³")
        }
        if (pollen.isAvailable) {
            if (isNotEmpty()) append(" · ")
            if (pollen.dominantType != null && pollen.level != PollenLevel.NONE) {
                append("${pollen.dominantType} pollen: ${pollen.level.label}")
            } else {
                append("Pollen: None")
            }
        } else {
            point.pm10?.let {
                if (isNotEmpty()) append(" · ")
                append("PM10 ${it.roundToInt()} µg/m³")
            }
        }
    }

    val spokenSummary = buildString {
        append("Air quality ")
        if (aqiValue != null) {
            append("$aqiValue, ${category.orEmpty()}, ${resolvedScale.displayName}. ")
        }
        point.pm25?.let { append("PM 2.5 ${String.format(locale, "%.1f", it)} micrograms per cubic meter. ") }
        point.ozone?.let { append("Ozone ${it.roundToInt()} micrograms per cubic meter. ") }
        if (pollen.isAvailable) {
            if (pollen.dominantType != null && pollen.level != PollenLevel.NONE) {
                append("${pollen.dominantType} pollen ${pollen.level.label}.")
            } else {
                append("Pollen none.")
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.air_quality).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                ),
                color = colors.softInk,
                maxLines = 1,
            )

            if (canSwitchScale) {
                Text(
                    text = resolvedScale.shortLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.ink,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(colors.wash)
                        .border(0.75.dp, colors.hairline, CircleShape)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "Switch AQI scale",
                            onClick = onToggleScale,
                        )
                        .semantics {
                            contentDescription = "${resolvedScale.displayName}. Tap to switch between European and US AQI."
                        }
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                )
            } else {
                Text(
                    text = resolvedScale.shortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.softInk,
                    maxLines = 1,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { contentDescription = spokenSummary },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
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

            if (detailLine.isNotEmpty()) {
                Text(
                    text = detailLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                    maxLines = 2,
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
    val good = colors.positive
    val fair = colors.caution
    val moderate = if (colors.isDark) Color(0xFFFF8148) else Color(0xFFEC6A2C)
    val poor = colors.danger
    val extreme = if (colors.isDark) Color(0xFFB36BFF) else Color(0xFF7B2CBF)

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 4f) return@Canvas
        val barH = 3.5.dp.toPx()
        val barY = (h - barH) / 2f
        val r = CornerRadius(barH / 2f, barH / 2f)

        drawRoundRect(
            brush = Brush.horizontalGradient(
                colors = listOf(good, fair, moderate, poor, extreme),
            ),
            topLeft = Offset(0f, barY),
            size = Size(w, barH),
            cornerRadius = r,
            alpha = if (colors.isDark) 0.72f else 0.65f,
        )

        val dotX = (w * fraction.coerceIn(0f, 1f)).coerceIn(4.dp.toPx(), (w - 4.dp.toPx()).coerceAtLeast(4.dp.toPx()))
        val cy = h / 2f
        drawCircle(color = haloColor, radius = 4.2.dp.toPx(), center = Offset(dotX, cy))
        drawCircle(color = accentColor, radius = 2.8.dp.toPx(), center = Offset(dotX, cy))
    }
}

private fun aqiTierColor(tier: Int, colors: SkysplitColors): Color = when (tier) {
    0 -> colors.positive
    1 -> colors.caution
    2 -> if (colors.isDark) Color(0xFFFF8148) else Color(0xFFEC6A2C)
    3 -> colors.danger
    else -> if (colors.isDark) Color(0xFFB36BFF) else Color(0xFF7B2CBF)
}
