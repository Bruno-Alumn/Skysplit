package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.MoonPhaseInfo
import io.github.brunoalumn.skysplit.core.model.MoonPhaseKind
import io.github.brunoalumn.skysplit.core.model.SolarDay
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure astronomical solar calculator and atmospheric physics helpers accurate to a fraction of a degree.
 * Matches `mac-companion/Sources/Core/Solar.swift` so daylight, sunrise/noon/sunset, and fallbacks
 * require zero network calls.
 */
object SolarCalculator {
    private const val DEG_TO_RAD = PI / 180.0
    private const val MS_PER_DAY = 86_400_000.0
    private const val MS_PER_MINUTE = 60_000L
    private const val J2000_DAYS_OFFSET = 10_957.5
    private const val SAMPLE_STEP_MINUTES = 15

    /** Upper limb of the sun above the horizon including atmospheric refraction, in degrees. */
    const val DAYLIGHT_HORIZON_DEG = -0.833

    /** Civil twilight lower bound (Blue Hour runs between -6.0° and -0.833°). */
    const val CIVIL_TWILIGHT_DEG = -6.0

    /** Photographic Golden Hour upper bound (Golden Hour runs between -0.833° and +6.0°). */
    const val GOLDEN_HOUR_TOP_DEG = 6.0

    /** Mean synodic lunar month in days. */
    const val SYNODIC_MONTH_DAYS = 29.530588853

    /**
     * Solar elevation angle above the horizon in degrees at [epochMillis] for ([latitude], [longitude]).
     */
    fun elevationDegrees(epochMillis: Long, latitude: Double, longitude: Double): Double {
        if (!latitude.isFinite() || !longitude.isFinite()) return 0.0
        val clampedLat = latitude.coerceIn(-90.0, 90.0)
        val days = epochMillis.toDouble() / MS_PER_DAY - J2000_DAYS_OFFSET

        val meanLongitude = ForecastAligner.positiveMod(280.460 + 0.9856474 * days, 360.0)
        val meanAnomaly = ForecastAligner.positiveMod(357.528 + 0.9856003 * days, 360.0) * DEG_TO_RAD
        val eclipticLongitude =
            (meanLongitude + 1.915 * sin(meanAnomaly) + 0.020 * sin(2.0 * meanAnomaly)) * DEG_TO_RAD
        val obliquity = (23.439 - 0.0000004 * days) * DEG_TO_RAD

        val rightAscension = atan2(cos(obliquity) * sin(eclipticLongitude), cos(eclipticLongitude))
        val declination = asin((sin(obliquity) * sin(eclipticLongitude)).coerceIn(-1.0, 1.0))

        val siderealHours = ForecastAligner.positiveMod(18.697374558 + 24.06570982441908 * days, 24.0)
        val hourAngle = siderealHours * 15.0 * DEG_TO_RAD + longitude * DEG_TO_RAD - rightAscension

        val phi = clampedLat * DEG_TO_RAD
        val sinElevation = (sin(phi) * sin(declination) + cos(phi) * cos(declination) * cos(hourAngle))
            .coerceIn(-1.0, 1.0)
        return asin(sinElevation) / DEG_TO_RAD
    }

    /**
     * Returns true when the sun is above the horizon (refraction included).
     */
    fun isDaylight(epochMillis: Long, latitude: Double, longitude: Double): Boolean {
        return elevationDegrees(epochMillis, latitude, longitude) > DAYLIGHT_HORIZON_DEG
    }

    /**
     * Computes sunrise, solar noon, sunset, total daylight, and remaining daylight for the local
     * calendar day containing [referenceMillis] in [timeZone].
     *
     * Handles DST transitions, polar day (midnight sun), and polar night safely on Android API 24+.
     */
    fun computeSolarDay(
        referenceMillis: Long,
        latitude: Double,
        longitude: Double,
        timeZone: TimeZone,
    ): SolarDay {
        val startCal = Calendar.getInstance(timeZone).apply {
            timeInMillis = referenceMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayStart = startCal.timeInMillis
        val endCal = (startCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }
        val dayEnd = endCal.timeInMillis
        val daySpanMillis = (dayEnd - dayStart).coerceAtLeast(MS_PER_MINUTE)

        val stepMillis = SAMPLE_STEP_MINUTES * MS_PER_MINUTE
        val steps = ((daySpanMillis + stepMillis - 1L) / stepMillis).toInt().coerceAtLeast(4)

        val safeLat = if (latitude.isFinite()) latitude.coerceIn(-90.0, 90.0) else 0.0
        val safeLon = if (longitude.isFinite()) longitude else 0.0

        var sunrise: Long? = null
        var sunset: Long? = null
        var morningBlueStart: Long? = null
        var morningGoldenEnd: Long? = null
        var eveningGoldenStart: Long? = null
        var eveningBlueEnd: Long? = null
        var bestPeakTime = dayStart + daySpanMillis / 2L
        var bestPeakElev = Double.NEGATIVE_INFINITY
        var bestMinTime = dayStart
        var bestMinElev = Double.POSITIVE_INFINITY
        var allAbove = true
        var allBelow = true

        var prevTime = dayStart
        var prevElev = elevationDegrees(prevTime, safeLat, safeLon)
        if (prevElev > DAYLIGHT_HORIZON_DEG) allBelow = false else allAbove = false
        bestPeakElev = prevElev
        bestPeakTime = prevTime
        bestMinElev = prevElev
        bestMinTime = prevTime

        for (i in 1..steps) {
            val t = if (i == steps) dayEnd else (dayStart + i * stepMillis).coerceAtMost(dayEnd)
            val elev = elevationDegrees(t, safeLat, safeLon)
            if (elev > DAYLIGHT_HORIZON_DEG) allBelow = false else allAbove = false

            if (elev > bestPeakElev) {
                bestPeakElev = elev
                bestPeakTime = t
            }
            if (elev < bestMinElev) {
                bestMinElev = elev
                bestMinTime = t
            }

            if (morningBlueStart == null && prevElev <= CIVIL_TWILIGHT_DEG && elev > CIVIL_TWILIGHT_DEG) {
                morningBlueStart = bisectCrossing(prevTime, t, CIVIL_TWILIGHT_DEG, rising = true, latitude = safeLat, longitude = safeLon)
            }
            if (sunrise == null && prevElev <= DAYLIGHT_HORIZON_DEG && elev > DAYLIGHT_HORIZON_DEG) {
                sunrise = bisectCrossing(prevTime, t, DAYLIGHT_HORIZON_DEG, rising = true, latitude = safeLat, longitude = safeLon)
            }
            if (morningGoldenEnd == null && prevElev <= GOLDEN_HOUR_TOP_DEG && elev > GOLDEN_HOUR_TOP_DEG) {
                morningGoldenEnd = bisectCrossing(prevTime, t, GOLDEN_HOUR_TOP_DEG, rising = true, latitude = safeLat, longitude = safeLon)
            }
            if (eveningGoldenStart == null && prevElev > GOLDEN_HOUR_TOP_DEG && elev <= GOLDEN_HOUR_TOP_DEG) {
                eveningGoldenStart = bisectCrossing(prevTime, t, GOLDEN_HOUR_TOP_DEG, rising = false, latitude = safeLat, longitude = safeLon)
            }
            if (sunset == null && prevElev > DAYLIGHT_HORIZON_DEG && elev <= DAYLIGHT_HORIZON_DEG) {
                sunset = bisectCrossing(prevTime, t, DAYLIGHT_HORIZON_DEG, rising = false, latitude = safeLat, longitude = safeLon)
            }
            if (eveningBlueEnd == null && prevElev > CIVIL_TWILIGHT_DEG && elev <= CIVIL_TWILIGHT_DEG) {
                eveningBlueEnd = bisectCrossing(prevTime, t, CIVIL_TWILIGHT_DEG, rising = false, latitude = safeLat, longitude = safeLon)
            }

            prevTime = t
            prevElev = elev
        }

        // Refine solar noon around the coarse maximum with ternary search (precision ~15 seconds).
        var lo = (bestPeakTime - stepMillis).coerceAtLeast(dayStart)
        var hi = (bestPeakTime + stepMillis).coerceAtMost(dayEnd)
        repeat(14) {
            val m1 = lo + (hi - lo) / 3L
            val m2 = hi - (hi - lo) / 3L
            if (elevationDegrees(m1, safeLat, safeLon) < elevationDegrees(m2, safeLat, safeLon)) {
                lo = m1
            } else {
                hi = m2
            }
        }
        val solarNoon = (lo + hi) / 2L
        val maxElevation = elevationDegrees(solarNoon, safeLat, safeLon)

        // Also refine minimum elevation to catch brief sub-15-minute dips below the horizon near polar day boundaries.
        var minLo = (bestMinTime - stepMillis).coerceAtLeast(dayStart)
        var minHi = (bestMinTime + stepMillis).coerceAtMost(dayEnd)
        repeat(14) {
            val m1 = minLo + (minHi - minLo) / 3L
            val m2 = minHi - (minHi - minLo) / 3L
            if (elevationDegrees(m1, safeLat, safeLon) > elevationDegrees(m2, safeLat, safeLon)) {
                minLo = m1
            } else {
                minHi = m2
            }
        }
        val solarMidnight = (minLo + minHi) / 2L
        val minElevation = elevationDegrees(solarMidnight, safeLat, safeLon)
        val currentElevation = elevationDegrees(referenceMillis, safeLat, safeLon)

        var isPolarDay = allAbove && minElevation > DAYLIGHT_HORIZON_DEG
        var isPolarNight = allBelow && maxElevation <= DAYLIGHT_HORIZON_DEG

        // If solar noon barely grazed above the horizon between 15-min samples, bisect the brief rise/set.
        if (allBelow && maxElevation > DAYLIGHT_HORIZON_DEG) {
            isPolarNight = false
            val riseStart = (solarNoon - stepMillis).coerceAtLeast(dayStart)
            val setEnd = (solarNoon + stepMillis).coerceAtMost(dayEnd)
            if (elevationDegrees(riseStart, safeLat, safeLon) <= DAYLIGHT_HORIZON_DEG) {
                sunrise = bisectCrossing(riseStart, solarNoon, DAYLIGHT_HORIZON_DEG, rising = true, latitude = safeLat, longitude = safeLon)
            }
            if (elevationDegrees(setEnd, safeLat, safeLon) <= DAYLIGHT_HORIZON_DEG) {
                sunset = bisectCrossing(solarNoon, setEnd, DAYLIGHT_HORIZON_DEG, rising = false, latitude = safeLat, longitude = safeLon)
            }
        } else if (allAbove && minElevation <= DAYLIGHT_HORIZON_DEG) {
            isPolarDay = false
            val setStart = (solarMidnight - stepMillis).coerceAtLeast(dayStart)
            val riseEnd = (solarMidnight + stepMillis).coerceAtMost(dayEnd)
            if (elevationDegrees(setStart, safeLat, safeLon) > DAYLIGHT_HORIZON_DEG) {
                sunset = bisectCrossing(setStart, solarMidnight, DAYLIGHT_HORIZON_DEG, rising = false, latitude = safeLat, longitude = safeLon)
            }
            if (elevationDegrees(riseEnd, safeLat, safeLon) > DAYLIGHT_HORIZON_DEG) {
                sunrise = bisectCrossing(solarMidnight, riseEnd, DAYLIGHT_HORIZON_DEG, rising = true, latitude = safeLat, longitude = safeLon)
            }
        }

        val daylightMillis: Long = when {
            isPolarDay -> daySpanMillis
            isPolarNight -> 0L
            sunrise != null && sunset != null && sunset >= sunrise -> sunset - sunrise
            sunrise != null && sunset == null -> (dayEnd - sunrise).coerceAtLeast(0L)
            sunrise == null && sunset != null -> (sunset - dayStart).coerceAtLeast(0L)
            sunrise != null && sunset != null && sunset < sunrise -> {
                // High-latitude midnight crossing: day starts in daylight, sets, then rises again.
                (sunset - dayStart).coerceAtLeast(0L) + (dayEnd - sunrise).coerceAtLeast(0L)
            }
            else -> 0L
        }

        val remainingMillis: Long = when {
            isPolarDay -> (dayEnd - referenceMillis).coerceIn(0L, daySpanMillis)
            isPolarNight -> 0L
            sunrise != null && sunset != null && sunset >= sunrise -> {
                if (referenceMillis in sunrise..sunset) sunset - referenceMillis else 0L
            }
            currentElevation > DAYLIGHT_HORIZON_DEG && sunset != null && sunset > referenceMillis -> {
                sunset - referenceMillis
            }
            currentElevation > DAYLIGHT_HORIZON_DEG -> {
                (dayEnd - referenceMillis).coerceAtLeast(0L)
            }
            else -> 0L
        }

        val minutesUntilSunrise: Int? = when {
            currentElevation > DAYLIGHT_HORIZON_DEG || isPolarNight -> null
            sunrise != null && referenceMillis < sunrise -> {
                ((sunrise - referenceMillis).toDouble() / MS_PER_MINUTE.toDouble()).roundToInt().coerceAtLeast(1)
            }
            else -> null
        }

        return SolarDay(
            dayStartMillis = dayStart,
            dayEndMillis = dayEnd,
            referenceMillis = referenceMillis,
            sunriseMillis = if (isPolarDay || isPolarNight) null else sunrise,
            solarNoonMillis = solarNoon,
            sunsetMillis = if (isPolarDay || isPolarNight) null else sunset,
            daylightDurationMinutes = (daylightMillis.toDouble() / MS_PER_MINUTE.toDouble()).roundToInt().coerceAtLeast(0),
            remainingDaylightMinutes = (remainingMillis.toDouble() / MS_PER_MINUTE.toDouble()).roundToInt().coerceAtLeast(0),
            minutesUntilSunrise = minutesUntilSunrise,
            currentElevationDeg = currentElevation,
            maxElevationDeg = maxElevation,
            isPolarDay = isPolarDay,
            isPolarNight = isPolarNight,
            morningBlueStartMillis = morningBlueStart,
            morningGoldenEndMillis = morningGoldenEnd,
            eveningGoldenStartMillis = eveningGoldenStart,
            eveningBlueEndMillis = eveningBlueEnd,
        )
    }

    /**
     * Pure offline astronomical Moon phase & illumination calculation (Meeus Ch. 48 principal terms,
     * accurate to <0.5% illumination and ~1 hour phase without any network requests).
     * Mirrors `mac-companion/Sources/Core/Solar.swift`.
     */
    fun computeMoonPhase(epochMillis: Long): MoonPhaseInfo {
        val days = epochMillis.toDouble() / MS_PER_DAY - J2000_DAYS_OFFSET
        val meanElongDeg = ForecastAligner.positiveMod(297.8502 + 12.19074912 * days, 360.0)
        val sunAnomalyRad = ForecastAligner.positiveMod(357.5291 + 0.98560028 * days, 360.0) * DEG_TO_RAD
        val moonAnomalyRad = ForecastAligner.positiveMod(134.9634 + 13.06499295 * days, 360.0) * DEG_TO_RAD
        val elongRad = meanElongDeg * DEG_TO_RAD

        // True ecliptic elongation from the Sun (0° = New Moon, 180° = Full Moon).
        val trueElongDeg = ForecastAligner.positiveMod(
            meanElongDeg +
                6.289 * sin(moonAnomalyRad) -
                2.100 * sin(sunAnomalyRad) +
                1.274 * sin(2.0 * elongRad - moonAnomalyRad) +
                0.658 * sin(2.0 * elongRad) +
                0.214 * sin(2.0 * moonAnomalyRad) +
                0.110 * sin(elongRad),
            360.0,
        )

        val phaseFraction = (trueElongDeg / 360.0).coerceIn(0.0, 0.999999)
        val illumination = ((1.0 - cos(trueElongDeg * DEG_TO_RAD)) * 0.5).coerceIn(0.0, 1.0)
        val illuminationPct = (illumination * 100.0).roundToInt().coerceIn(0, 100)
        val ageDays = phaseFraction * SYNODIC_MONTH_DAYS

        val kind = when {
            phaseFraction < 0.03 || phaseFraction >= 0.97 -> MoonPhaseKind.NEW_MOON
            phaseFraction < 0.22 -> MoonPhaseKind.WAXING_CRESCENT
            phaseFraction < 0.28 -> MoonPhaseKind.FIRST_QUARTER
            phaseFraction < 0.47 -> MoonPhaseKind.WAXING_GIBBOUS
            phaseFraction < 0.53 -> MoonPhaseKind.FULL_MOON
            phaseFraction < 0.72 -> MoonPhaseKind.WANING_GIBBOUS
            phaseFraction < 0.78 -> MoonPhaseKind.LAST_QUARTER
            else -> MoonPhaseKind.WANING_CRESCENT
        }

        return MoonPhaseInfo(
            phaseFraction = phaseFraction,
            illumination = illumination,
            illuminationPct = illuminationPct,
            ageDays = ageDays,
            kind = kind,
        )
    }

    /**
     * Samples [sampleCount] solar elevation angles evenly across `[dayStartMillis, dayEndMillis]`
     * for custom Canvas rendering of the solar daylight arc.
     */
    fun elevationCurve(
        dayStartMillis: Long,
        dayEndMillis: Long,
        latitude: Double,
        longitude: Double,
        sampleCount: Int = 49,
    ): DoubleArray {
        val count = sampleCount.coerceAtLeast(2)
        val span = (dayEndMillis - dayStartMillis).coerceAtLeast(1L)
        return DoubleArray(count) { i ->
            val offset = ((span.toDouble() * i.toDouble()) / (count - 1).toDouble()).toLong()
            elevationDegrees(dayStartMillis + offset, latitude, longitude)
        }
    }

    /**
     * Magnus-Tetens dew point approximation (°C) from air temperature (°C) and relative humidity (%).
     * Used as a fallback for models (such as MET Norway compact) that report RH without explicit dew point.
     */
    fun dewPointFromHumidity(temperatureC: Double, relativeHumidityPct: Double): Double? {
        if (!temperatureC.isFinite() || !relativeHumidityPct.isFinite()) return null
        val rh = relativeHumidityPct.coerceIn(1.0, 100.0)
        val a = 17.625
        val b = 243.04
        val tempDenom = b + temperatureC
        if (abs(tempDenom) <= 1e-6) return null
        val gamma = ln(rh / 100.0) + (a * temperatureC) / tempDenom
        val denom = a - gamma
        if (!gamma.isFinite() || abs(denom) <= 1e-6) return null
        val dewPoint = (b * gamma) / denom
        return dewPoint.takeIf { it.isFinite() }
    }

    /**
     * Fallback solar + Kasten-Czeplak cloud-attenuated UV index estimate used only when no enabled
     * weather model supplies an explicit UV index.
     */
    fun estimateUvIndex(elevationDeg: Double, cloudCoverPct: Double?): Double {
        if (!elevationDeg.isFinite() || elevationDeg <= 0.0) return 0.0
        val clampedElev = elevationDeg.coerceAtMost(90.0)
        val sinElev = sin(clampedElev * DEG_TO_RAD).coerceIn(0.0, 1.0)
        val clearSky = 12.5 * sinElev.pow(1.3)
        val safeCloud = cloudCoverPct?.takeIf { it.isFinite() } ?: 0.0
        val cloudFraction = safeCloud.coerceIn(0.0, 100.0) / 100.0
        val cloudFactor = 1.0 - 0.75 * cloudFraction.pow(3.4)
        val uv = clearSky * cloudFactor
        return if (uv.isFinite()) uv.coerceIn(0.0, 14.0) else 0.0
    }

    private fun bisectCrossing(
        startMillis: Long,
        endMillis: Long,
        thresholdDeg: Double,
        rising: Boolean,
        latitude: Double,
        longitude: Double,
    ): Long {
        var lo = startMillis
        var hi = endMillis
        repeat(12) {
            val mid = lo + (hi - lo) / 2L
            val above = elevationDegrees(mid, latitude, longitude) > thresholdDeg
            if (rising) {
                if (above) hi = mid else lo = mid
            } else {
                if (above) lo = mid else hi = mid
            }
        }
        return (lo + hi) / 2L
    }
}
