package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.runtime.Immutable
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.engine.convert
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricEnvelope
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WindUnit
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val DEFAULT_HORIZON_HOURS = 48

private val NON_BREAKING_WEATHER_UNIT_REGEX = Regex(
    """(?<=\d) (?=(?:(?:AM|PM|am|pm|mph|km/h|m/s|kt|inHg|hPa|mmHg|in|mm|cm|h|m|ms|pts?)\b|µg/m³))""",
)

private val NON_BREAKING_WEATHER_LABEL_VALUE_REGEX = Regex(
    """(\b(?:Gusts|gusts|Wind chill|wind chill|Feels like|feels like|Peak|peak|Rain|rain|Snow|snow|Wind|wind|Median|median|UV|PM2\.5|PM10|NO₂|O₃|AQI|[HL])) (?=[\u2066\u2212+\-~±≤≥]?\d)""",
)

/**
 * Replaces the ASCII space between:
 * 1. A trailing digit and a 12h meridiem (`AM`/`PM`) or weather unit (`mph`, `inHg`, `in`, `mm`,
 *    `km/h`, `hPa`, `h`, etc.), AND
 * 2. Short weather labels (`Gusts`, `gusts`, `Wind chill`, `Feels like`, `Peak`, `Rain`, `Snow`,
 *    `Wind`, `Median`, `UV`, `PM2.5`, `H`, `L`, etc.) and their immediately following numeric value
 * with a non-breaking space (`\u00A0`) so wrapped UI copy never orphans numeric units like `58 mph`
 * or `−28°` alone on a second line in narrow foldable panes or at 360dp 2.0x font scale.
 */
internal fun bindNonBreakingWeatherUnits(text: String): String {
    if (text.isEmpty() || !text.contains(' ')) return text
    val unitsBound = NON_BREAKING_WEATHER_UNIT_REGEX.replace(text, "\u00A0")
    return NON_BREAKING_WEATHER_LABEL_VALUE_REGEX.replace(unitsBound, "$1\u00A0")
}

/**
 * Packs middot-separated metadata segments (such as hero `H/L · N models · Gusts 58 mph`) into
 * clean lines for a given [availableWidthDp] and [fontScale]:
 * - Always binds weather labels & units with non-breaking spaces via [bindNonBreakingWeatherUnits].
 * - At `>= 1.5x` font scale, stacks segments onto separate separator-free lines.
 * - Below `1.5x`, joins segments on the same line with [separator] while wrapping any segment that
 *   would overflow [availableWidthDp] cleanly onto the next line with zero dangling trailing middot
 *   and zero orphaned numeric units.
 */
internal fun formatWidthAwareMetadataLines(
    parts: List<String>,
    availableWidthDp: Float,
    fontScale: Float,
    separator: String = "  ·  ",
    stackThreshold: Float = 1.5f,
    approxCharWidthDp: Float = 6.6f,
): List<String> {
    val bound = parts.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
        .map(::bindNonBreakingWeatherUnits)
    if (bound.isEmpty()) return emptyList()
    if (bound.size == 1) return bound
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    if (safeScale >= stackThreshold) return bound
    val safeWidthDp = if (availableWidthDp.isFinite() && availableWidthDp > 0f) availableWidthDp else 360f
    val charBudget = (safeWidthDp / (approxCharWidthDp * safeScale)).toInt().coerceAtLeast(16)

    val lines = ArrayList<String>(bound.size)
    var current = bound[0]
    for (i in 1 until bound.size) {
        val next = bound[i]
        if (current.length + separator.length + next.length <= charBudget) {
            current = "$current$separator$next"
        } else {
            lines.add(current)
            current = next
        }
    }
    lines.add(current)
    return lines
}

/**
 * Formats middot-separated metadata segments so they keep the crisp single-line `A · B` rhythm
 * below [stackThreshold] (`< 1.5x`) and reflow into separate separator-free lines at `>= 1.5x`
 * (preventing dangling `·` characters at line ends or starts under `2.0x` font scaling).
 */
internal fun formatWrappedMetadataLines(
    parts: List<String>,
    fontScale: Float,
    stackThreshold: Float = 1.5f,
): List<String> {
    val clean = parts.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
    if (clean.isEmpty()) return emptyList()
    if (clean.size == 1) return listOf(bindNonBreakingWeatherUnits(clean[0]))
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    return if (safeScale >= stackThreshold) {
        clean.map(::bindNonBreakingWeatherUnits)
    } else {
        listOf(bindNonBreakingWeatherUnits(clean.joinToString(" · ")))
    }
}

/**
 * Splits a pre-joined `A · B` string via [formatWrappedMetadataLines] so wrapped subtitles and
 * status banners never strand a trailing or leading middot at large font scales.
 */
internal fun splitMiddotSeparatedLines(
    text: String,
    fontScale: Float,
    stackThreshold: Float = 1.5f,
): List<String> {
    if (text.isBlank()) return emptyList()
    val parts = text.split(" · ").mapNotNull { it.trim().takeIf(String::isNotEmpty) }
    return formatWrappedMetadataLines(parts, fontScale, stackThreshold)
}

@Immutable
data class HourlyWindow(
    val points: List<HourlyConsensus>,
    val startGlobalIndex: Int,
    val isSingleDay: Boolean,
)

/**
 * Extracts the active chart/matrix slice from [ComparisonData].
 * - `selectedDayIndex == 0`: default next-48-hour comparison horizon.
 * - `selectedDayIndex > 0`: focuses on that specific day from [ComparisonData.days].
 */
internal fun hourlyWindowForSelection(
    comparison: ComparisonData,
    selectedDayIndex: Int,
): HourlyWindow {
    if (comparison.hourly.isEmpty()) {
        return HourlyWindow(emptyList(), 0, isSingleDay = false)
    }
    if (selectedDayIndex > 0) {
        val day = comparison.days.getOrNull(selectedDayIndex)
            ?: comparison.days.firstOrNull { it.dayIndex == selectedDayIndex }
        if (day != null) {
            val from = day.firstHourIndex.coerceIn(0, comparison.hourly.lastIndex)
            val to = day.lastHourIndex.coerceIn(from, comparison.hourly.lastIndex)
            return HourlyWindow(
                points = comparison.hourly.subList(from, to + 1),
                startGlobalIndex = from,
                isSingleDay = true,
            )
        }
    }
    val count = minOf(comparison.hourly.size, DEFAULT_HORIZON_HOURS)
    return HourlyWindow(
        points = comparison.hourly.subList(0, count),
        startGlobalIndex = 0,
        isSingleDay = false,
    )
}

internal fun convertTemperature(celsius: Double, unit: TempUnit): Double = when (unit) {
    TempUnit.CELSIUS -> celsius
    TempUnit.FAHRENHEIT -> celsius * 9.0 / 5.0 + 32.0
}

internal fun convertTemperatureDelta(deltaC: Double, unit: TempUnit): Double = when (unit) {
    TempUnit.CELSIUS -> deltaC
    TempUnit.FAHRENHEIT -> deltaC * 9.0 / 5.0
}

internal fun convertWind(ms: Double, unit: WindUnit): Double = when (unit) {
    WindUnit.KMH -> ms * 3.6
    WindUnit.MPH -> ms * 2.2369362920544
    WindUnit.MS -> ms
    WindUnit.KNOTS -> ms * 1.9438444924406
}

internal fun convertPrecip(mm: Double, unit: PrecipUnit): Double = when (unit) {
    PrecipUnit.MM -> mm
    PrecipUnit.INCHES -> mm / 25.4
}

internal fun convertMetric(siValue: Double, metric: MetricKind, settings: AppSettings): Double =
    when (metric) {
        MetricKind.TEMP -> convertTemperature(siValue, settings.tempUnit)
        MetricKind.WIND -> convertWind(siValue, settings.windUnit)
        MetricKind.RAIN -> convertPrecip(siValue, settings.precipUnit)
        MetricKind.CLOUDS -> siValue
        MetricKind.HUMIDITY -> siValue
    }

internal fun convertMetricDelta(siDelta: Double, metric: MetricKind, settings: AppSettings): Double =
    when (metric) {
        MetricKind.TEMP -> convertTemperatureDelta(siDelta, settings.tempUnit)
        MetricKind.WIND -> convertWind(siDelta, settings.windUnit)
        MetricKind.RAIN -> convertPrecip(siDelta, settings.precipUnit)
        MetricKind.CLOUDS -> siDelta
        MetricKind.HUMIDITY -> siDelta
    }

internal fun unitLabel(metric: MetricKind, settings: AppSettings): String = when (metric) {
    MetricKind.TEMP -> settings.tempUnit.symbol
    MetricKind.WIND -> settings.windUnit.symbol
    MetricKind.RAIN -> settings.precipUnit.symbol
    MetricKind.CLOUDS -> "%"
    MetricKind.HUMIDITY -> "%"
}

internal fun formatTemperature(celsius: Double, unit: TempUnit, decimals: Int = 0): String =
    Formatters.formatTemperature(
        celsius = celsius,
        unit = unit,
        decimals = decimals.coerceAtLeast(0),
        includeUnitSymbol = false,
    )

internal fun formatTemperatureRange(
    minC: Double,
    maxC: Double,
    unit: TempUnit,
    decimals: Int = 0,
): String = Formatters.temperatureRange(
    minC = minC,
    maxC = maxC,
    unit = unit,
    decimals = decimals.coerceAtLeast(0),
)

internal fun formatMetricValue(
    siValue: Double,
    metric: MetricKind,
    settings: AppSettings,
    compact: Boolean = false,
): String {
    if (!siValue.isFinite()) {
        return when (metric) {
            MetricKind.TEMP -> "--°"
            MetricKind.WIND -> if (compact) "--" else "-- ${settings.windUnit.symbol}"
            MetricKind.RAIN -> if (compact) "--" else "-- ${settings.precipUnit.symbol}"
            MetricKind.CLOUDS, MetricKind.HUMIDITY -> if (compact) "--" else "--%"
        }
    }
    val v = convertMetric(siValue, metric, settings)
    if (!v.isFinite()) return "--"
    return when (metric) {
        MetricKind.TEMP -> Formatters.formatTemperature(
            celsius = siValue,
            unit = settings.tempUnit,
            decimals = if (compact) 0 else 1,
            includeUnitSymbol = false,
        )
        MetricKind.WIND -> Formatters.formatWindSpeed(
            speedMs = siValue.coerceAtLeast(0.0),
            unit = settings.windUnit,
            decimals = 0,
            includeUnit = !compact,
        )
        MetricKind.RAIN -> {
            val safeSi = siValue.coerceAtLeast(0.0)
            Formatters.formatPrecipitation(
                millimeters = safeSi,
                unit = settings.precipUnit,
                includeUnit = !compact,
                compactZero = true,
            )
        }
        MetricKind.CLOUDS, MetricKind.HUMIDITY -> {
            val pct = v.coerceIn(0.0, 100.0)
            val num = Formatters.formatNumber(pct, 0)
            if (compact) num else "$num%"
        }
    }
}

internal fun formatSpread(
    siSpread: Double,
    metric: MetricKind,
    settings: AppSettings,
): String {
    if (!siSpread.isFinite()) return "--"
    val d = abs(convertMetricDelta(siSpread, metric, settings))
    if (!d.isFinite()) return "--"
    return when (metric) {
        MetricKind.TEMP -> "${Formatters.formatNumber(d, 1)}°"
        MetricKind.WIND -> "${Formatters.formatNumber(d, 0)} ${settings.windUnit.symbol}"
        MetricKind.RAIN -> if (settings.precipUnit == PrecipUnit.INCHES) {
            "${Formatters.formatNumber(d, 2)} in"
        } else {
            "${Formatters.formatNumber(d, 1)} mm"
        }
        MetricKind.CLOUDS, MetricKind.HUMIDITY -> "${Formatters.formatNumber(d, 0)}%"
    }
}

internal fun formatHalfSpread(
    envelope: MetricEnvelope,
    metric: MetricKind,
    settings: AppSettings,
): String {
    if (!envelope.spread.isFinite()) return "±--"
    if (metric == MetricKind.TEMP) {
        return Formatters.formatHalfSpread(envelope.spread, settings.tempUnit)
    }
    val half = abs(convertMetricDelta(envelope.spread / 2.0, metric, settings))
    if (!half.isFinite()) return "±--"
    val locale = Locale.getDefault()
    val raw = when (metric) {
        MetricKind.TEMP -> Formatters.formatHalfSpread(envelope.spread, settings.tempUnit, locale)
        MetricKind.WIND -> "±${Formatters.formatNumber(half, 0, locale)} ${settings.windUnit.symbol}"
        MetricKind.RAIN -> if (settings.precipUnit == PrecipUnit.INCHES) {
            "±${Formatters.formatNumber(half, 2, locale)} in"
        } else {
            "±${Formatters.formatNumber(half, 1, locale)} mm"
        }
        MetricKind.CLOUDS, MetricKind.HUMIDITY -> "±${Formatters.formatNumber(half, 0, locale)}%"
    }
    return if (isRtlLocale(locale) && !raw.startsWith("\u2066")) {
        "\u2066$raw\u2069"
    } else {
        raw
    }
}

private val RTL_LANGUAGE_CODES = setOf("ar", "fa", "he", "iw", "ur", "yi", "ji", "ps", "sd", "ug", "ckb", "dv")

private fun isRtlLocale(locale: Locale): Boolean {
    if (locale.language.lowercase(Locale.ROOT) in RTL_LANGUAGE_CODES) return true
    val display = locale.getDisplayName(locale)
    if (display.isEmpty()) return false
    val dir = Character.getDirectionality(display[0])
    return dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
        dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
}

internal fun compassDirection(degrees: Double): String {
    if (!degrees.isFinite()) return ""
    val normalized = ((degrees % 360.0) + 360.0) % 360.0
    val index = ((normalized + 22.5) / 45.0).toInt() % 8
    return when (index) {
        0 -> "N"
        1 -> "NE"
        2 -> "E"
        3 -> "SE"
        4 -> "S"
        5 -> "SW"
        6 -> "W"
        else -> "NW"
    }
}

internal fun compassDirectionSpoken(degrees: Double): String {
    if (!degrees.isFinite()) return ""
    val normalized = ((degrees % 360.0) + 360.0) % 360.0
    val index = ((normalized + 22.5) / 45.0).toInt() % 8
    return when (index) {
        0 -> "north"
        1 -> "northeast"
        2 -> "east"
        3 -> "southeast"
        4 -> "south"
        5 -> "southwest"
        6 -> "west"
        else -> "northwest"
    }
}

internal fun agreementLabel(level: AgreementLevel): String = when (level) {
    AgreementLevel.HIGH -> "High"
    AgreementLevel.MEDIUM -> "Medium"
    AgreementLevel.LOW -> "Low"
}

internal fun dominantWeatherCode(hour: HourlyConsensus): Int? {
    val codes = hour.modelValues.values.mapNotNull { it.weatherCode }
    if (codes.isEmpty()) {
        val precip = hour.precipitationMm?.median ?: 0.0
        val clouds = hour.cloudCoverPct?.median ?: 0.0
        return when {
            precip >= 2.0 -> 63
            precip >= 0.1 -> 61
            clouds >= 80.0 -> 3
            clouds >= 35.0 -> 2
            else -> 0
        }
    }
    return codes.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
}

internal fun weatherCodeLabel(code: Int?): String = when (code) {
    null -> ""
    0 -> "Clear"
    1 -> "Mostly clear"
    2 -> "Partly cloudy"
    3 -> "Overcast"
    45, 48 -> "Fog"
    51, 53, 55, 56, 57 -> "Drizzle"
    61, 63, 65, 66, 67 -> "Rain"
    71, 73, 75, 77, 85, 86 -> "Snow"
    80, 81, 82 -> "Showers"
    95, 96, 99 -> "Thunderstorm"
    else -> "Cloudy"
}

internal fun resolve24Hour(clockFormat: ClockFormat, is24HourSystem: Boolean): Boolean = when (clockFormat) {
    ClockFormat.SYSTEM -> is24HourSystem
    ClockFormat.H24 -> true
    ClockFormat.H12 -> false
}

private val threadLocalFormatters = object : ThreadLocal<HashMap<String, SimpleDateFormat>>() {
    override fun initialValue(): HashMap<String, SimpleDateFormat> = HashMap(16)
}

private val threadLocalCalendars = object : ThreadLocal<HashMap<String, Calendar>>() {
    override fun initialValue(): HashMap<String, Calendar> = HashMap(8)
}

private val threadLocalDate = object : ThreadLocal<Date>() {
    override fun initialValue(): Date = Date()
}

private fun cachedDateFormat(pattern: String, timeZoneId: String): SimpleDateFormat {
    val tzKey = timeZoneId.ifBlank { "UTC" }
    val locale = Locale.getDefault()
    val key = "$pattern|$tzKey|${locale.toLanguageTag()}"
    val map = threadLocalFormatters.get()!!
    return map.getOrPut(key) {
        if (map.size >= 32) map.clear()
        SimpleDateFormat(pattern, locale).apply {
            timeZone = ForecastAligner.resolveTimeZone(tzKey)
        }
    }
}

private fun cachedCalendar(timeZoneId: String): Calendar {
    val tzKey = timeZoneId.ifBlank { "UTC" }
    val map = threadLocalCalendars.get()!!
    return map.getOrPut(tzKey) {
        if (map.size >= 16) map.clear()
        Calendar.getInstance(ForecastAligner.resolveTimeZone(tzKey))
    }
}

private fun formatWithCache(pattern: String, timeZoneId: String, epochMillis: Long): String {
    val date = threadLocalDate.get()!!
    date.time = epochMillis
    return cachedDateFormat(pattern, timeZoneId).format(date)
}

internal fun cityTimeZone(timeZoneId: String): TimeZone =
    ForecastAligner.resolveTimeZone(timeZoneId)

internal fun localHourOfDay(epochMillis: Long, timeZoneId: String): Int {
    val cal = cachedCalendar(timeZoneId)
    cal.timeInMillis = epochMillis
    return cal.get(Calendar.HOUR_OF_DAY)
}

internal fun isSameLocalDay(aMillis: Long, bMillis: Long, timeZoneId: String): Boolean {
    val cal = cachedCalendar(timeZoneId)
    cal.timeInMillis = aMillis
    val yearA = cal.get(Calendar.YEAR)
    val dayA = cal.get(Calendar.DAY_OF_YEAR)
    cal.timeInMillis = bMillis
    return yearA == cal.get(Calendar.YEAR) && dayA == cal.get(Calendar.DAY_OF_YEAR)
}

internal fun formatHourShort(
    epochMillis: Long,
    timeZoneId: String,
    use24Hour: Boolean,
): String = Formatters.formatClockHour(
    epochMillis = epochMillis,
    timeZone = cityTimeZone(timeZoneId),
    clockFormat = if (use24Hour) ClockFormat.H24 else ClockFormat.H12,
)

/** Unified clock grammar for chart X-axis ticks (`6 AM` / `12 PM` in 12h, `06:00` in 24h). */
internal fun formatChartAxisHour(
    epochMillis: Long,
    timeZoneId: String,
    use24Hour: Boolean,
): String = Formatters.formatClockTime(
    epochMillis = epochMillis,
    timeZone = cityTimeZone(timeZoneId),
    clockFormat = if (use24Hour) ClockFormat.H24 else ClockFormat.H12,
)

/** Unified editorial day + clock time (`Tue 5 AM` / `Tue 05:00`, omitting redundant `:00` in 12h). */
internal fun formatEditorialDayAndTime(
    epochMillis: Long,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    val day = formatWeekday(epochMillis, timeZoneId, short = true)
    val clock = Formatters.formatClockTime(
        epochMillis = epochMillis,
        timeZone = cityTimeZone(timeZoneId),
        clockFormat = if (use24Hour) ClockFormat.H24 else ClockFormat.H12,
    )
    return "$day $clock"
}

/** Unified editorial time range (`Mon 9 AM–6 PM` / `Mon 09:00–18:00`, matching chart & Insights). */
internal fun formatEditorialTimeRange(
    startMillis: Long,
    endMillis: Long,
    timeZoneId: String,
    use24Hour: Boolean,
): String = Formatters.formatTimeRange(
    startMillis = startMillis,
    endMillis = endMillis,
    timeZone = cityTimeZone(timeZoneId),
    clockFormat = if (use24Hour) ClockFormat.H24 else ClockFormat.H12,
)

internal fun formatClockTime(
    epochMillis: Long,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    val pattern = if (use24Hour) "HH:mm" else "h:mm a"
    return formatWithCache(pattern, timeZoneId, epochMillis)
}

internal fun formatWeekday(
    epochMillis: Long,
    timeZoneId: String,
    short: Boolean = true,
): String {
    val pattern = if (short) "EEE" else "EEEE"
    return formatWithCache(pattern, timeZoneId, epochMillis)
}

internal fun formatDayAndTime(
    epochMillis: Long,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    val pattern = if (use24Hour) "EEE HH:mm" else "EEE h:mm a"
    return formatWithCache(pattern, timeZoneId, epochMillis)
}

internal fun formatTimeRange(
    startMillis: Long,
    endMillis: Long,
    timeZoneId: String,
    use24Hour: Boolean,
): String {
    val startText = formatDayAndTime(startMillis, timeZoneId, use24Hour)
    val startClock = formatClockTime(startMillis, timeZoneId, use24Hour)
    val endClock = formatClockTime(endMillis, timeZoneId, use24Hour)
    val sameDay = if (endMillis <= startMillis) {
        true
    } else {
        // Treat exact 00:00 end as concluding start's local calendar day unless it spans a full day.
        isSameLocalDay(startMillis, endMillis - 1L, timeZoneId) && startClock != endClock
    }
    return if (sameDay) {
        "$startText–$endClock"
    } else {
        "$startText – ${formatDayAndTime(endMillis, timeZoneId, use24Hour)}"
    }
}

/** Formats the comparison summary headline honoring [use24Hour] even if built with default 24h. */
internal fun formatComparisonHeadline(
    comparison: ComparisonData,
    use24Hour: Boolean,
): String {
    val hourly = comparison.hourly
    val models = comparison.models
    val current = hourly.firstOrNull() ?: return comparison.summaryHeadline
    if (models.size < 2) return comparison.summaryHeadline

    val lookahead = minOf(hourly.size, ConsensusEngine.SUMMARY_RAIN_OUTLOOK_HOURS)
    var rainModels = 0
    var totalRainReporting = 0
    val firstRainHours = ArrayList<Int>(models.size)

    for (model in models) {
        var hasRainData = false
        var firstRain = -1
        for (h in 0 until lookahead) {
            val amt = hourly[h].modelValues[model]?.effectiveRainMm ?: continue
            hasRainData = true
            if (firstRain < 0 && ConsensusEngine.isRain(amt)) {
                firstRain = h
            }
        }
        if (hasRainData) {
            totalRainReporting++
            if (firstRain >= 0) {
                rainModels++
                firstRainHours.add(firstRain)
            }
        }
    }

    if (totalRainReporting > 0 && rainModels > 0 && rainModels * 2 >= totalRainReporting) {
        firstRainHours.sort()
        val medianStartHour = firstRainHours[(firstRainHours.size - 1) / 2]
        return if (medianStartHour == 0) {
            Formatters.formatModelRainRatio(rainModels, totalRainReporting, "rain now")
        } else {
            val timeText = formatClockTime(hourly[medianStartHour].epochMillis, comparison.city.timeZoneId, use24Hour)
            Formatters.formatModelRainRatio(rainModels, totalRainReporting, "rain from $timeText")
        }
    }
    return comparison.summaryHeadline
}

/** Formats the 24-hour rain timeline headline honoring [use24Hour]. */
internal fun formatRainTimelineHeadline(
    comparison: ComparisonData,
    use24Hour: Boolean,
): String {
    val timeline = comparison.rainTimeline ?: return ""
    val clockFormat = if (use24Hour) ClockFormat.H24 else ClockFormat.H12
    val tz = ForecastAligner.resolveTimeZone(comparison.city.timeZoneId)
    return ConsensusEngine.buildRainTimeline(
        hourly = comparison.hourly,
        models = comparison.models,
        timeZone = tz,
        clockFormat = clockFormat,
    )?.headline ?: timeline.headline
}

internal fun formatRelativeAge(lastUpdatedMillis: Long, nowMillis: Long): String {
    if (lastUpdatedMillis <= 0L) return ""
    val diffMin = ((nowMillis - lastUpdatedMillis).coerceAtLeast(0L) / 60_000L)
    return when {
        diffMin < 2L -> "just now"
        diffMin < 60L -> "${diffMin}m ago"
        diffMin < 1440L -> "${diffMin / 60L}h ago"
        else -> "${diffMin / 1440L}d ago"
    }
}

/** Formats a signed difference against consensus, e.g. `+1.4°`, `−0.8°`, `+6 km/h`, `−0.4 mm`, `+12%`. */
internal fun formatSignedDelta(
    siDelta: Double,
    metric: MetricKind,
    settings: AppSettings,
): String {
    if (!siDelta.isFinite()) return "--"
    val d = convertMetricDelta(siDelta, metric, settings)
    if (!d.isFinite()) return "--"
    val signThreshold = when (metric) {
        MetricKind.TEMP -> 0.05
        MetricKind.RAIN -> if (settings.precipUnit == PrecipUnit.INCHES) 0.005 else 0.05
        MetricKind.WIND, MetricKind.CLOUDS, MetricKind.HUMIDITY -> 0.5
    }
    val prefix = when {
        d >= signThreshold -> "+"
        d <= -signThreshold -> "\u2212"
        else -> ""
    }
    val mag = abs(d)
    val locale = Locale.getDefault()
    val formatted = when (metric) {
        MetricKind.TEMP -> "$prefix${Formatters.formatNumber(if (mag < 0.05) 0.0 else mag, 1, locale)}°"
        MetricKind.WIND -> "$prefix${Formatters.formatNumber(if (mag < 0.5) 0.0 else mag, 0, locale)} ${settings.windUnit.symbol}"
        MetricKind.RAIN -> if (settings.precipUnit == PrecipUnit.INCHES) {
            "$prefix${Formatters.formatNumber(if (mag < 0.005) 0.0 else mag, 2, locale)} in"
        } else {
            "$prefix${Formatters.formatNumber(if (mag < 0.05) 0.0 else mag, 1, locale)} mm"
        }
        MetricKind.CLOUDS, MetricKind.HUMIDITY -> "$prefix${Formatters.formatNumber(if (mag < 0.5) 0.0 else mag, 0, locale)}%"
    }
    return if (prefix.isNotEmpty() && isRtlLocale(locale)) {
        "\u2066$formatted\u2069"
    } else {
        formatted
    }
}

internal fun formatPressureHpa(pressureHpa: Double): String =
    formatPressure(pressureHpa, PressureUnit.HPA, includeUnit = true)

internal fun formatPressure(
    pressureHpa: Double,
    unit: PressureUnit = PressureUnit.HPA,
    includeUnit: Boolean = true,
): String = Formatters.formatPressure(pressureHpa, unit, includeUnit = includeUnit)

internal fun formatPressureDelta(
    deltaHpa: Double,
    unit: PressureUnit = PressureUnit.HPA,
    includeUnit: Boolean = false,
): String = Formatters.formatPressureDelta(deltaHpa, unit, includeUnit = includeUnit)

internal fun standardPressureReferenceLabel(unit: PressureUnit): String = when (unit) {
    PressureUnit.HPA -> "1013"
    PressureUnit.INHG -> Formatters.formatNumber(unit.convert(1013.25), 2)
    PressureUnit.MMHG -> Formatters.formatNumber(unit.convert(1013.25), 0)
}

internal fun formatDurationMinutes(totalMinutes: Int): String {
    val safe = totalMinutes.coerceAtLeast(0)
    val hours = safe / 60
    val minutes = safe % 60
    return when {
        hours == 0 -> "${minutes}m"
        minutes == 0 -> "${hours}h"
        else -> "${hours}h ${minutes}m"
    }
}

internal fun dewPointComfortLabel(dewPointC: Double): String = when {
    !dewPointC.isFinite() -> ""
    dewPointC < 10.0 -> "Dry"
    dewPointC < 16.0 -> "Comfortable"
    dewPointC < 21.0 -> "Humid"
    else -> "Muggy"
}

internal fun uvCategoryLabel(uv: Double): String = when {
    !uv.isFinite() -> ""
    uv < 3.0 -> "Low"
    uv < 6.0 -> "Moderate"
    uv < 8.0 -> "High"
    uv < 11.0 -> "Very high"
    else -> "Extreme"
}

internal fun formatUvValue(uv: Double): String {
    if (!uv.isFinite()) return "--"
    val safe = uv.coerceAtLeast(0.0)
    return if (safe < 0.05) {
        Formatters.formatNumber(0.0, 0)
    } else if (safe < 10.0) {
        Formatters.formatNumber(safe, 1)
    } else {
        Formatters.formatNumber(safe, 0)
    }
}
