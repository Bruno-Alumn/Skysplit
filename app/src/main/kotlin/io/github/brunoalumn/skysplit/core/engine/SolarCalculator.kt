package io.github.brunoalumn.skysplit.core.engine

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure astronomical solar elevation calculator accurate to a fraction of a degree.
 * Matches `mac-companion/Sources/Core/Solar.swift` so daylight checks require zero network calls.
 */
object SolarCalculator {
    private const val DEG_TO_RAD = PI / 180.0
    private const val MS_PER_DAY = 86_400_000.0
    private const val J2000_DAYS_OFFSET = 10_957.5

    /** Upper limb of the sun above the horizon including atmospheric refraction, in degrees. */
    const val DAYLIGHT_HORIZON_DEG = -0.833

    /**
     * Solar elevation angle above the horizon in degrees at [epochMillis] for ([latitude], [longitude]).
     */
    fun elevationDegrees(epochMillis: Long, latitude: Double, longitude: Double): Double {
        val days = epochMillis.toDouble() / MS_PER_DAY - J2000_DAYS_OFFSET

        val meanLongitude = ForecastAligner.positiveMod(280.460 + 0.9856474 * days, 360.0)
        val meanAnomaly = ForecastAligner.positiveMod(357.528 + 0.9856003 * days, 360.0) * DEG_TO_RAD
        val eclipticLongitude =
            (meanLongitude + 1.915 * sin(meanAnomaly) + 0.020 * sin(2.0 * meanAnomaly)) * DEG_TO_RAD
        val obliquity = (23.439 - 0.0000004 * days) * DEG_TO_RAD

        val rightAscension = atan2(cos(obliquity) * sin(eclipticLongitude), cos(eclipticLongitude))
        val declination = asin(sin(obliquity) * sin(eclipticLongitude))

        val siderealHours = ForecastAligner.positiveMod(18.697374558 + 24.06570982441908 * days, 24.0)
        val hourAngle = siderealHours * 15.0 * DEG_TO_RAD + longitude * DEG_TO_RAD - rightAscension

        val phi = latitude * DEG_TO_RAD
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
}
