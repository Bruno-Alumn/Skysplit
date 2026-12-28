package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WindUnit
import java.text.DateFormat
import java.text.DateFormatSymbols
import java.text.Normalizer
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// MARK: - Unit conversions

/** Converts temperature in °C to [TempUnit]. */
fun TempUnit.convert(celsius: Double): Double = when (this) {
    TempUnit.CELSIUS -> celsius
    TempUnit.FAHRENHEIT -> celsius * 9.0 / 5.0 + 32.0
}

/** Converts a temperature difference in °C to [TempUnit] without adding the 32° offset. */
fun TempUnit.convertDelta(deltaCelsius: Double): Double = when (this) {
    TempUnit.CELSIUS -> deltaCelsius
    TempUnit.FAHRENHEIT -> deltaCelsius * 9.0 / 5.0
}

/** Converts wind speed in m/s to [WindUnit]. */
fun WindUnit.convert(metersPerSecond: Double): Double = when (this) {
    WindUnit.KMH -> metersPerSecond * 3.6
    WindUnit.MPH -> metersPerSecond * 3600.0 / 1609.344
    WindUnit.MS -> metersPerSecond
    WindUnit.KNOTS -> metersPerSecond * 3600.0 / 1852.0
}

/** Converts precipitation in mm to [PrecipUnit]. */
fun PrecipUnit.convert(millimeters: Double): Double = when (this) {
    PrecipUnit.MM -> millimeters
    PrecipUnit.INCHES -> millimeters / 25.4
}

/** Converts atmospheric pressure in hPa to [PressureUnit]. */
fun PressureUnit.convert(hpa: Double): Double = when (this) {
    PressureUnit.HPA -> hpa
    PressureUnit.INHG -> hpa * 0.029529983071445
    PressureUnit.MMHG -> hpa * 0.75006157584566
}

/** Converts a pressure delta in hPa to [PressureUnit]. */
fun PressureUnit.convertDelta(deltaHpa: Double): Double = convert(deltaHpa)

/**
 * A city paired with its disambiguated secondary line (subtitle, plus rounded coordinates
 * only when another distinct city in the same list shares the exact same name and subtitle).
 */
data class DisambiguatedCity(
    val city: City,
    val detail: String,
)

/**
 * Removes near-duplicate geocoding hits (same name & subtitle within 15 km) and appends rounded
 * coordinates when two distinct cities still share an identical label.
 */
fun List<City>.disambiguated(): List<DisambiguatedCity> = Formatters.disambiguateCities(this)

/**
 * Returns this city's disambiguated detail string within [cities].
 */
fun City.disambiguatedDetail(cities: List<City>): String {
    return Formatters.disambiguateCities(cities).firstOrNull { it.city == this }?.detail ?: subtitle
}

/**
 * Pure, locale/RTL/Unicode-digit-safe formatting and unit conversion helpers.
 *
 * Uses [Character.digit] instead of [Char.digitToInt] so Arabic-Indic, Persian, and Bengali
 * digits never throw or render as "-0".
 */
object Formatters {
    private const val MINUS_SIGN = '\u2212'
    private const val LTR_ISOLATE = '\u2066'
    private const val POP_ISOLATE = '\u2069'
    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val DUPLICATE_CITY_DISTANCE_METERS = 15_000.0
    private const val SAME_LOCATION_PROXIMITY_METERS = 1_500.0
    private val COMBINING_MARKS_REGEX = Regex("\\p{Mn}+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    private val COMPASS_8 = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    private val COMPASS_16 = arrayOf(
        "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
        "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW",
    )

    /** Returns [singular] when `count == 1`, otherwise [plural]. */
    fun pluralize(count: Int, singular: String, plural: String = "${singular}s"): String =
        if (count == 1) singular else plural

    /** Formats a localized integer count paired with singular/plural noun, e.g. `"1 model"` vs `"6 models"`. */
    fun formatCount(
        count: Int,
        singular: String,
        plural: String = "${singular}s",
        locale: Locale = Locale.getDefault(),
    ): String = "${formatNumber(count.toDouble(), 0, locale)} ${pluralize(count, singular, plural)}"

    /** Formats a `rainy/total` model rain phrase with grammatical agreement, e.g. `"1/1 model sees rain now"` vs `"3/6 models see rain now"`. */
    fun formatModelRainRatio(
        rainyCount: Int,
        totalCount: Int,
        suffix: String = "rain",
    ): String {
        val noun = pluralize(totalCount, "model", "models")
        val verb = if (totalCount == 1) "sees" else "see"
        return "$rainyCount/$totalCount $noun $verb $suffix"
    }

    /**
     * Handles all Unicode decimal digits (Arabic-Indic, Persian, Bengali, etc.), unlike
     * Kotlin's [Char.digitToInt] which only accepts ASCII digits.
     */
    fun Char.isNonZeroUnicodeDigit(): Boolean = isDigit() && Character.digit(this, 10) > 0

    /**
     * Strips digits (including non-ASCII Unicode digits), whitespace, decimal/grouping separators,
     * and BiDi control marks from a formatted measurement.
     */
    fun stripNumericParts(formatted: String): String = formatted.filterNot { ch ->
        ch.isDigit() ||
            ch.isWhitespace() ||
            Character.isSpaceChar(ch) ||
            ch == '.' ||
            ch == ',' ||
            ch == '\u066B' ||
            ch == '\u066C' ||
            ch == '\u200E' ||
            ch == '\u200F' ||
            ch in '\u2066'..'\u2069'
    }.trim()

    /**
     * Formats [value] with [decimals] fractional digits in [locale], never outputting "-0" or "−0",
     * and using a true minus sign (`−`) for negative values.
     */
    fun formatNumber(
        value: Double,
        decimals: Int = 0,
        locale: Locale = Locale.getDefault(),
        useMinusSign: Boolean = true,
    ): String {
        if (!value.isFinite()) return "--"
        val safeDecimals = decimals.coerceIn(0, 4)
        val scale = 10.0.pow(safeDecimals)
        val scaled = value * scale
        if (!scaled.isFinite()) return "--"
        // Half-away-from-zero rounding (matches macOS Double.rounded()) so 0.05 -> 0.1 and 2.5 -> 3 consistently.
        val roundedAbs = floor(abs(scaled) + 0.5) / scale
        if (!roundedAbs.isFinite()) return "--"
        val normalized = if (roundedAbs == 0.0) 0.0 else if (value < 0.0) -roundedAbs else roundedAbs

        val nf = NumberFormat.getNumberInstance(locale).apply {
            isGroupingUsed = false
            minimumFractionDigits = safeDecimals
            maximumFractionDigits = safeDecimals
        }
        val formatted = nf.format(abs(normalized))
        if (normalized >= 0.0 || formatted.none { it.isNonZeroUnicodeDigit() }) {
            return nf.format(0.0).takeIf { normalized < 0.0 } ?: formatted
        }
        val sign = if (useMinusSign) MINUS_SIGN else '-'
        return if (isRtlLocale(locale)) {
            "$LTR_ISOLATE$sign$formatted$POP_ISOLATE"
        } else {
            "$sign$formatted"
        }
    }

    /** Formats a temperature in °C as e.g. `"18°"` or `"64°F"`. */
    fun formatTemperature(
        celsius: Double,
        unit: TempUnit = TempUnit.CELSIUS,
        decimals: Int = 0,
        includeUnitSymbol: Boolean = false,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (!celsius.isFinite()) return "--°"
        val converted = unit.convert(celsius)
        val number = formatNumber(converted, decimals, locale)
        return if (includeUnitSymbol) "$number${unit.symbol}" else "$number°"
    }

    /**
     * Formats a temperature range cleanly without double-minus collisions:
     * uses `" to "` whenever either formatted bound is negative (e.g. `"−14.2° to −9.2°"`,
     * `"−4° to 6°"`) and an en-dash when both formatted bounds are non-negative (e.g. `"5.8°–8.4°"`,
     * `"16°–20°"`).
     */
    fun temperatureRange(
        minC: Double,
        maxC: Double,
        unit: TempUnit = TempUnit.CELSIUS,
        decimals: Int = 0,
        locale: Locale = Locale.getDefault(),
    ): String {
        val safeDecimals = decimals.coerceIn(0, 4)
        val lo = formatTemperature(minC, unit, safeDecimals, includeUnitSymbol = false, locale = locale)
        val hi = formatTemperature(maxC, unit, safeDecimals, includeUnitSymbol = false, locale = locale)
        val hasNegative = lo.contains(MINUS_SIGN) || hi.contains(MINUS_SIGN)
        return if (hasNegative) "$lo to $hi" else "$lo–$hi"
    }

    /** Formats half the temperature spread as e.g. `"±0.8°"`. */
    fun formatHalfSpread(
        spreadC: Double,
        unit: TempUnit = TempUnit.CELSIUS,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (!spreadC.isFinite()) return "±--°"
        val halfDelta = abs(unit.convertDelta(spreadC)) / 2.0
        val number = formatNumber(halfDelta, decimals = 1, locale = locale)
        return if (isRtlLocale(locale)) {
            "${LTR_ISOLATE}±$number°$POP_ISOLATE"
        } else {
            "±$number°"
        }
    }

    /** Formats a difference between two values in [metric], e.g. `"4.2°"`, `"12 km/h"`, `"1.5 mm"`, `"25%"`. */
    fun formatDelta(
        deltaSi: Double,
        metric: MetricKind,
        tempUnit: TempUnit = TempUnit.CELSIUS,
        windUnit: WindUnit = WindUnit.KMH,
        precipUnit: PrecipUnit = PrecipUnit.MM,
        locale: Locale = Locale.getDefault(),
    ): String {
        val magnitude = abs(deltaSi)
        return when (metric) {
            MetricKind.TEMP -> "${formatNumber(tempUnit.convertDelta(magnitude), 1, locale)}°"
            MetricKind.WIND -> formatWindSpeed(magnitude, windUnit, decimals = 0, includeUnit = true, locale = locale)
            MetricKind.RAIN -> formatPrecipitation(magnitude, precipUnit, includeUnit = true, compactZero = false, locale = locale)
            MetricKind.CLOUDS, MetricKind.HUMIDITY -> formatPercent(magnitude, locale)
        }
    }

    /** Formats wind speed in m/s with optional unit suffix, e.g. `"14 km/h"`. */
    fun formatWindSpeed(
        speedMs: Double,
        unit: WindUnit = WindUnit.KMH,
        decimals: Int = 0,
        includeUnit: Boolean = true,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (!speedMs.isFinite()) return if (includeUnit) "-- ${unit.symbol}" else "--"
        val number = formatNumber(unit.convert(speedMs), decimals, locale)
        return if (includeUnit) "$number ${unit.symbol}" else number
    }

    /** Returns an 8-point or 16-point compass abbreviation (e.g. `"NW"`, `"NNW"`) for [degrees]. */
    fun compassDirection(degrees: Double, sixteenPoint: Boolean = false): String {
        if (!degrees.isFinite()) return ""
        val normalized = ForecastAligner.positiveMod(degrees, 360.0)
        return if (sixteenPoint) {
            val idx = ((normalized + 11.25) / 22.5).toInt() % 16
            COMPASS_16[idx]
        } else {
            val idx = ((normalized + 22.5) / 45.0).toInt() % 8
            COMPASS_8[idx]
        }
    }

    /** Formats wind speed and optional compass direction, e.g. `"14 km/h NW"`. */
    fun formatWind(
        speedMs: Double,
        directionDeg: Double?,
        unit: WindUnit = WindUnit.KMH,
        decimals: Int = 0,
        locale: Locale = Locale.getDefault(),
    ): String {
        val speed = formatWindSpeed(speedMs, unit, decimals, includeUnit = true, locale = locale)
        val dir = directionDeg?.let { compassDirection(it) }.orEmpty()
        return if (dir.isEmpty()) speed else "$speed $dir"
    }

    /** Formats precipitation in mm using [unit], e.g. `"1.2 mm"` or `"0.05 in"`. */
    fun formatPrecipitation(
        millimeters: Double,
        unit: PrecipUnit = PrecipUnit.MM,
        includeUnit: Boolean = true,
        compactZero: Boolean = false,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (!millimeters.isFinite()) return if (includeUnit) "-- ${unit.symbol}" else "--"
        val converted = unit.convert(millimeters.coerceAtLeast(0.0))
        val number = when (unit) {
            PrecipUnit.MM -> when {
                compactZero && converted < 0.05 -> formatNumber(0.0, 0, locale)
                converted < 9.95 -> formatNumber(converted, 1, locale)
                else -> formatNumber(converted, 0, locale)
            }
            PrecipUnit.INCHES -> when {
                compactZero && converted < 0.005 -> formatNumber(0.0, 0, locale)
                converted < 9.995 -> formatNumber(converted, 2, locale)
                else -> formatNumber(converted, 1, locale)
            }
        }
        return if (includeUnit) "$number ${unit.symbol}" else number
    }

    /** Formats a percentage (0–100) as e.g. `"80%"`. */
    fun formatPercent(percent: Double, locale: Locale = Locale.getDefault()): String {
        if (!percent.isFinite()) return "--%"
        return "${formatNumber(percent, 0, locale)}%"
    }

    /** Formats atmospheric pressure in hPa using [unit], e.g. `"1013 hPa"`, `"29.92 inHg"`, `"760 mmHg"`. */
    fun formatPressure(
        hpa: Double,
        unit: PressureUnit = PressureUnit.HPA,
        includeUnit: Boolean = true,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (!hpa.isFinite()) return if (includeUnit) "-- ${unit.symbol}" else "--"
        val converted = unit.convert(hpa)
        val decimals = if (unit == PressureUnit.INHG) 2 else 0
        val number = formatNumber(converted, decimals, locale)
        return if (includeUnit) "$number ${unit.symbol}" else number
    }

    /** Formats a signed barometric pressure delta in hPa using [unit], e.g. `"+2.4"`, `"−0.12 inHg"`. */
    fun formatPressureDelta(
        deltaHpa: Double,
        unit: PressureUnit = PressureUnit.HPA,
        includeUnit: Boolean = false,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (!deltaHpa.isFinite()) return if (includeUnit) "-- ${unit.symbol}" else "--"
        val converted = unit.convertDelta(deltaHpa)
        if (!converted.isFinite()) return if (includeUnit) "-- ${unit.symbol}" else "--"
        val decimals = if (unit == PressureUnit.INHG) 2 else 1
        val absNumber = formatNumber(abs(converted), decimals, locale)
        val isZero = absNumber.none { it.isNonZeroUnicodeDigit() }
        val signed = when {
            isZero -> absNumber
            converted > 0.0 -> if (isRtlLocale(locale)) "$LTR_ISOLATE+$absNumber$POP_ISOLATE" else "+$absNumber"
            else -> if (isRtlLocale(locale)) "$LTR_ISOLATE$MINUS_SIGN$absNumber$POP_ISOLATE" else "$MINUS_SIGN$absNumber"
        }
        return if (includeUnit) "$signed ${unit.symbol}" else signed
    }

    /** Formats any [MetricKind] value according to [settings]. */
    fun formatMetricValue(
        valueSi: Double,
        metric: MetricKind,
        settings: AppSettings = AppSettings(),
        detailed: Boolean = false,
        locale: Locale = Locale.getDefault(),
    ): String = when (metric) {
        MetricKind.TEMP -> formatTemperature(
            celsius = valueSi,
            unit = settings.tempUnit,
            decimals = if (detailed) 1 else 0,
            includeUnitSymbol = false,
            locale = locale,
        )
        MetricKind.WIND -> formatWindSpeed(
            speedMs = valueSi,
            unit = settings.windUnit,
            decimals = 0,
            includeUnit = detailed,
            locale = locale,
        )
        MetricKind.RAIN -> formatPrecipitation(
            millimeters = valueSi,
            unit = settings.precipUnit,
            includeUnit = detailed,
            compactZero = !detailed,
            locale = locale,
        )
        MetricKind.CLOUDS, MetricKind.HUMIDITY -> if (detailed) {
            formatPercent(valueSi, locale)
        } else {
            formatNumber(valueSi, 0, locale)
        }
    }

    // MARK: - Time & date formatting

    /** Resolves whether 24-hour clock should be used for [clockFormat], [locale], and optional Android [systemIs24Hour]. */
    fun uses24HourClock(
        clockFormat: ClockFormat = ClockFormat.SYSTEM,
        locale: Locale = Locale.getDefault(),
        systemIs24Hour: Boolean? = null,
    ): Boolean = when (clockFormat) {
        ClockFormat.H24 -> true
        ClockFormat.H12 -> false
        ClockFormat.SYSTEM -> systemIs24Hour ?: localePrefers24Hour(locale)
    }

    /** Inspects [locale]'s short time pattern to determine whether it prefers 24-hour clocks. */
    fun localePrefers24Hour(locale: Locale = Locale.getDefault()): Boolean {
        val df = DateFormat.getTimeInstance(DateFormat.SHORT, locale)
        val pattern = (df as? SimpleDateFormat)?.toPattern() ?: return true
        return !pattern.contains('a')
    }

    /**
     * Compact hour label for matrix columns and chart axes: `"15"` / `"03"` (24h) or `"3p"` / `"12a"` (12h).
     */
    fun formatClockHour(
        epochMillis: Long,
        timeZone: TimeZone,
        clockFormat: ClockFormat = ClockFormat.SYSTEM,
        locale: Locale = Locale.getDefault(),
        systemIs24Hour: Boolean? = null,
    ): String {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = epochMillis }
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        return if (uses24HourClock(clockFormat, locale, systemIs24Hour)) {
            formatTwoDigits(hour24, locale)
        } else {
            val hour12 = if (hour24 % 12 == 0) 12 else hour24 % 12
            val suffix = if (hour24 < 12) "a" else "p"
            "${formatNumber(hour12.toDouble(), 0, locale)}$suffix"
        }
    }

    /**
     * Full clock time in [timeZone]: `"15:00"` (24h) or `"3 PM"` / `"3:30 PM"` (12h).
     */
    fun formatClockTime(
        epochMillis: Long,
        timeZone: TimeZone,
        clockFormat: ClockFormat = ClockFormat.SYSTEM,
        locale: Locale = Locale.getDefault(),
        systemIs24Hour: Boolean? = null,
    ): String {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = epochMillis }
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        return if (uses24HourClock(clockFormat, locale, systemIs24Hour)) {
            "${formatTwoDigits(hour24, locale)}:${formatTwoDigits(minute, locale)}"
        } else {
            val hour12 = if (hour24 % 12 == 0) 12 else hour24 % 12
            val suffix = if (hour24 < 12) "AM" else "PM"
            val hourText = formatNumber(hour12.toDouble(), 0, locale)
            if (minute == 0) {
                "$hourText $suffix"
            } else {
                "$hourText:${formatTwoDigits(minute, locale)} $suffix"
            }
        }
    }

    /**
     * Formats day name in [timeZone]: `"Today"` (dayIndex 0), `"Tomorrow"` (dayIndex 1),
     * or localized short/full weekday name (`"Wed"` / `"Wednesday"`).
     */
    fun formatDayName(
        epochMillis: Long,
        timeZone: TimeZone,
        dayIndex: Int? = null,
        full: Boolean = false,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (dayIndex == 0) return "Today"
        if (dayIndex == 1) return "Tomorrow"
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = epochMillis }
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        val symbols = DateFormatSymbols.getInstance(locale)
        val names = if (full) symbols.weekdays else symbols.shortWeekdays
        return names.getOrNull(dow)?.takeIf { it.isNotEmpty() } ?: ""
    }

    /**
     * Formats a time range in [timeZone]: `"Wed 10:00–16:00"` (or `"Wed 21:00–00:00"` when ending at
     * exact midnight ending the same local day), or `"Wed 22:00 – Thu 02:00"` when crossing past midnight
     * into another local calendar day.
     */
    fun formatTimeRange(
        startMillis: Long,
        endMillis: Long,
        timeZone: TimeZone,
        clockFormat: ClockFormat = ClockFormat.SYSTEM,
        locale: Locale = Locale.getDefault(),
        systemIs24Hour: Boolean? = null,
    ): String {
        val startDay = formatDayName(startMillis, timeZone, dayIndex = null, full = false, locale = locale)
        val startTime = formatClockTime(startMillis, timeZone, clockFormat, locale, systemIs24Hour)
        val endTime = formatClockTime(endMillis, timeZone, clockFormat, locale, systemIs24Hour)
        val sameDay = if (endMillis <= startMillis) {
            true
        } else {
            val cal = Calendar.getInstance(timeZone)
            cal.timeInMillis = startMillis
            val startYear = cal.get(Calendar.YEAR)
            val startDoy = cal.get(Calendar.DAY_OF_YEAR)
            cal.timeInMillis = endMillis
            val endActualSameDay = cal.get(Calendar.YEAR) == startYear && cal.get(Calendar.DAY_OF_YEAR) == startDoy
            if (endActualSameDay) {
                true
            } else {
                // Treat exact 00:00 end as the end of start's day unless it wraps a full day (startTime == endTime).
                cal.timeInMillis = endMillis - 1L
                val endsAtNextMidnight = cal.get(Calendar.YEAR) == startYear && cal.get(Calendar.DAY_OF_YEAR) == startDoy
                endsAtNextMidnight && startTime != endTime
            }
        }
        return if (sameDay) {
            "$startDay $startTime–$endTime"
        } else {
            val endDay = formatDayName(endMillis, timeZone, dayIndex = null, full = false, locale = locale)
            "$startDay $startTime – $endDay $endTime"
        }
    }

    /**
     * Human-readable relative elapsed time since [updatedAtMillis] at [nowMillis].
     */
    fun formatRelativeUpdateTime(
        updatedAtMillis: Long,
        nowMillis: Long,
        locale: Locale = Locale.getDefault(),
    ): String {
        val elapsedMillis = nowMillis - updatedAtMillis
        if (elapsedMillis < 60_000L) return "Just now"
        val minutes = elapsedMillis / 60_000L
        if (minutes < 60L) return "${formatNumber(minutes.toDouble(), 0, locale)} min ago"
        val hours = minutes / 60L
        if (hours < 24L) return "${formatNumber(hours.toDouble(), 0, locale)} h ago"
        val days = hours / 24L
        return "${formatNumber(days.toDouble(), 0, locale)} d ago"
    }

    // MARK: - City disambiguation & deduplication

    /**
     * Canonical diacritic-folded, whitespace-collapsed, root-lowercased form for matching
     * city names across accents and scripts (e.g. `Málaga` == `Malaga`, `Zürich` == `Zurich`).
     */
    fun foldForComparison(text: String): String {
        if (text.isBlank()) return ""
        val decomposed = Normalizer.normalize(text.trim(), Normalizer.Form.NFD)
        val stripped = COMBINING_MARKS_REGEX.replace(decomposed, "")
        return MULTI_SPACE_REGEX.replace(stripped, " ").trim().lowercase(Locale.ROOT)
    }

    /**
     * Returns true when [a] and [b] refer to the same physical city:
     * - identical canonical [City.id], OR
     * - valid coordinates within 1.5 km (handles localized spellings / sync vs geocoding IDs), OR
     * - identical diacritic-folded name within 15 km (and compatible country code when present).
     */
    fun isSameCity(a: City, b: City): Boolean {
        if (a.id.isNotBlank() && a.id == b.id) return true
        val validCoords = isValidCoordinates(a.latitude, a.longitude) && isValidCoordinates(b.latitude, b.longitude)
        if (!validCoords) return false
        val dist = distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
        if (dist < SAME_LOCATION_PROXIMITY_METERS) return true
        val sameName = foldForComparison(a.name) == foldForComparison(b.name)
        if (!sameName) return false
        val sameCountry = a.countryCode.isBlank() || b.countryCode.isBlank() ||
            a.countryCode.equals(b.countryCode, ignoreCase = true)
        return sameCountry && dist < DUPLICATE_CITY_DISTANCE_METERS
    }

    /**
     * Deduplicates near-identical geocoding results (same ID or diacritic-folded name & subtitle
     * within 15 km) and appends rounded coordinates when two distinct places still share the same label.
     */
    fun disambiguateCities(cities: List<City>): List<DisambiguatedCity> {
        if (cities.isEmpty()) return emptyList()
        val unique = ArrayList<City>(cities.size)
        for (city in cities) {
            val foldedName = foldForComparison(city.name)
            val foldedSubtitle = foldForComparison(city.subtitle)
            val isDuplicate = unique.any { existing ->
                (existing.id.isNotBlank() && existing.id == city.id) || (
                    foldForComparison(existing.name) == foldedName &&
                        foldForComparison(existing.subtitle) == foldedSubtitle &&
                        distanceMeters(existing.latitude, existing.longitude, city.latitude, city.longitude) <
                        DUPLICATE_CITY_DISTANCE_METERS
                    )
            }
            if (!isDuplicate) unique.add(city)
        }

        val labelCounts = HashMap<String, Int>(unique.size)
        for (city in unique) {
            val key = disambiguationKey(city)
            labelCounts[key] = (labelCounts[key] ?: 0) + 1
        }

        return unique.map { city ->
            val key = disambiguationKey(city)
            val base = city.subtitle
            if ((labelCounts[key] ?: 0) <= 1) {
                DisambiguatedCity(city, base)
            } else {
                val coords = formatCoordinates(city.latitude, city.longitude)
                val detail = when {
                    coords.isEmpty() -> base
                    base.isEmpty() -> coords
                    else -> "$base · $coords"
                }
                DisambiguatedCity(city, detail)
            }
        }
    }

    internal fun isValidCoordinates(latitude: Double, longitude: Double): Boolean =
        latitude.isFinite() && longitude.isFinite() &&
            latitude in -90.0..90.0 && longitude in -180.0..180.0

    internal fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        if (!isValidCoordinates(lat1, lon1) || !isValidCoordinates(lat2, lon2)) {
            return Double.POSITIVE_INFINITY
        }
        val dLat = Math.toRadians(lat2 - lat1)
        val rawDLon = lon2 - lon1
        val wrappedDLon = ((rawDLon + 540.0) % 360.0) - 180.0
        val dLon = Math.toRadians(wrappedDLon)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val sinLat = sin(dLat / 2.0)
        val sinLon = sin(dLon / 2.0)
        val a = (sinLat * sinLat + cos(rLat1) * cos(rLat2) * sinLon * sinLon).coerceIn(0.0, 1.0)
        return 2.0 * EARTH_RADIUS_METERS * asin(sqrt(a))
    }

    private fun disambiguationKey(city: City): String {
        return "${foldForComparison(city.name)}|${foldForComparison(city.subtitle)}"
    }

    private fun formatCoordinates(latitude: Double, longitude: Double): String {
        if (!isValidCoordinates(latitude, longitude)) return ""
        val safeLat = if (abs(latitude) < 0.05) 0.0 else latitude
        val safeLon = if (abs(longitude) < 0.05) 0.0 else longitude
        val latDir = if (safeLat >= 0.0) "N" else "S"
        val lonDir = if (safeLon >= 0.0) "E" else "W"
        return String.format(Locale.US, "%.1f°%s %.1f°%s", abs(safeLat), latDir, abs(safeLon), lonDir)
    }

    private fun formatTwoDigits(value: Int, locale: Locale): String {
        val nf = NumberFormat.getIntegerInstance(locale).apply {
            isGroupingUsed = false
            minimumIntegerDigits = 2
            maximumIntegerDigits = 2
        }
        return nf.format(value)
    }

    private fun isRtlLocale(locale: Locale): Boolean {
        val lang = locale.language.lowercase(Locale.ROOT)
        return lang == "ar" || lang == "fa" || lang == "he" || lang == "iw" || lang == "ur" || lang == "ps" || lang == "yi"
    }
}
