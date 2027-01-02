package io.github.brunoalumn.skysplit.core.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import java.util.Locale

/**
 * Weather models compared in Skysplit.
 *
 * [wireId] is the canonical cross-device identifier shared with `mac-companion`'s Tailscale sync protocol.
 * [openMeteoId] is the Open-Meteo `models=` query parameter (null for MET Norway and AEMET, which use native APIs).
 */
@Immutable
@Serializable
enum class WeatherModel(
    val wireId: String,
    val openMeteoId: String?,
    val displayName: String,
    val shortName: String,
    val provider: String,
    val resolutionLabel: String,
    val stepHours: Int,
    val lightColorArgb: Long,
    val darkColorArgb: Long,
) {
    ECMWF(
        wireId = "ecmwf_ifs",
        openMeteoId = "ecmwf_ifs025",
        displayName = "ECMWF IFS",
        shortName = "ECMWF",
        provider = "European Centre",
        resolutionLabel = "25 km",
        stepHours = 3,
        lightColorArgb = 0xFF2A78D6,
        darkColorArgb = 0xFF4DA3FF,
    ),
    GFS(
        wireId = "gfs",
        openMeteoId = "gfs_seamless",
        displayName = "NOAA GFS",
        shortName = "GFS",
        provider = "NOAA",
        resolutionLabel = "3–25 km",
        stepHours = 1,
        lightColorArgb = 0xFFE05A2B,
        darkColorArgb = 0xFFF27449,
    ),
    ICON(
        wireId = "icon",
        openMeteoId = "icon_seamless",
        displayName = "DWD ICON",
        shortName = "ICON",
        provider = "Deutscher Wetterdienst",
        resolutionLabel = "2–11 km",
        stepHours = 1,
        lightColorArgb = 0xFF16A394,
        darkColorArgb = 0xFF26C4B3,
    ),
    METEO_FRANCE(
        wireId = "meteofrance",
        openMeteoId = "meteofrance_seamless",
        displayName = "Météo-France",
        shortName = "M-France",
        provider = "ARPEGE / AROME",
        resolutionLabel = "1.5–25 km",
        stepHours = 1,
        lightColorArgb = 0xFFD49B00,
        darkColorArgb = 0xFFF0B829,
    ),
    MET_NORWAY(
        wireId = "metno",
        openMeteoId = null,
        displayName = "MET Norway",
        shortName = "MET No",
        provider = "Norwegian Meteorological Institute",
        resolutionLabel = "1–9 km",
        stepHours = 1,
        lightColorArgb = 0xFFD95D8B,
        darkColorArgb = 0xFFF078A8,
    ),
    GEM(
        wireId = "gem",
        openMeteoId = "gem_seamless",
        displayName = "ECCC GEM",
        shortName = "GEM",
        provider = "Environment Canada",
        resolutionLabel = "2.5–15 km",
        stepHours = 1,
        lightColorArgb = 0xFF5C8A3C,
        darkColorArgb = 0xFF82B85E,
    ),
    AEMET(
        wireId = "aemet",
        openMeteoId = null,
        displayName = "AEMET",
        shortName = "AEMET",
        provider = "Agencia Estatal de Meteorología",
        resolutionLabel = "Spain · 1 h",
        stepHours = 1,
        lightColorArgb = 0xFF7C4DFF,
        darkColorArgb = 0xFFA47CFF,
    ),
    ;

    companion object {
        val defaultEnabled: Set<WeatherModel> = setOf(ECMWF, GFS, ICON, METEO_FRANCE, MET_NORWAY, AEMET)
        internal val legacyDefaultEnabled: Set<WeatherModel> = setOf(ECMWF, GFS, ICON, METEO_FRANCE, MET_NORWAY)

        fun fromWireId(id: String): WeatherModel? {
            val normalized = id.trim().lowercase(Locale.ROOT)
            return entries.firstOrNull { model ->
                model.wireId == normalized || model.openMeteoId == normalized
            }
        }
    }
}

/**
 * Geographic coverage check for Spain's AEMET OpenData municipality forecasts:
 * Mainland Spain + Balearic Islands, Ceuta & Melilla, and Canary Islands.
 *
 * Strictly excludes neighboring territories (Portugal border towns, Andorra, Gibraltar,
 * French Pyrenees/southern France, and northern Morocco) so non-Spanish cities make zero
 * AEMET HTTP calls, cache writes, or error chips.
 */
object AemetCoverage {
    private val SPAIN_COUNTRY_NAMES: Set<String> = setOf(
        "spain",
        "españa",
        "espana",
        "espagne",
        "spanien",
        "spagna",
        "espanha",
        "spanje",
        "hiszpania",
        "reino de españa",
        "kingdom of spain",
    )

    private val NON_SPAIN_COUNTRY_NAMES: Set<String> = setOf(
        "portugal",
        "france",
        "francia",
        "andorra",
        "gibraltar",
        "morocco",
        "marruecos",
        "maroc",
        "algeria",
        "argelia",
        "algérie",
        "algerie",
        "united kingdom",
        "uk",
        "great britain",
        "united states",
        "usa",
        "italy",
        "italia",
        "germany",
        "alemania",
        "deutschland",
    )

    // Counter-clockwise Mainland Spain polygon (lat, lon pairs) tracing:
    // Atlantic/Guadiana coast -> Portugal border (excluding Faro, Vila Real de Santo António,
    // Elvas, Portalegre, Guarda, Miranda do Douro, Bragança, Chaves, Valença) -> Galicia/Cantabrian
    // coast -> Pyrenees border (excluding Hendaye, Biarritz, Pau, Lourdes, Toulouse, Andorra,
    // Perpignan, Montpellier) -> Mediterranean coast (excluding Gibraltar and Morocco).
    private val MAINLAND_POLY_LAT = doubleArrayOf(
        35.995, 36.500, 37.170, 37.230, 38.050, 38.500, 38.880, 39.350, 39.750,
        40.300, 40.600, 41.050, 41.500, 41.850, 41.970, 41.880, 41.860,
        42.040, 41.880, 42.900, 43.380, 43.790, 43.550, 43.470, 43.360,
        43.050, 42.730, 42.850, 42.680, 42.440, 42.440, 42.280, 41.800,
        41.350, 40.680, 38.730, 37.600, 36.720, 36.160,
    )
    private val MAINLAND_POLY_LON = doubleArrayOf(
        -5.615, -6.320, -7.410, -7.410, -7.320, -7.250, -7.050, -7.300, -7.050,
        -6.950, -6.850, -6.820, -6.220, -6.580, -6.850, -7.430, -8.120,
        -8.630, -8.890, -9.320, -8.500, -7.690, -5.660, -3.800, -1.790,
        -0.780, 0.150, 0.720, 1.380, 1.780, 3.170, 3.330, 3.220,
        2.200, 0.880, 0.250, -0.680, -2.180, -5.330,
    )

    fun isInSpain(city: City): Boolean {
        val normalizedCode = city.countryCode.trim()
        if (normalizedCode.isNotEmpty()) {
            return normalizedCode.equals("ES", ignoreCase = true)
        }
        val normalizedCountry = city.country.trim().lowercase(Locale.ROOT)
        if (normalizedCountry.isNotEmpty()) {
            if (normalizedCountry in SPAIN_COUNTRY_NAMES) return true
            if (normalizedCountry in NON_SPAIN_COUNTRY_NAMES) return false
        }
        return isInSpain(city.latitude, city.longitude, countryCode = null)
    }

    fun isInSpain(latitude: Double, longitude: Double, countryCode: String? = null): Boolean {
        val normalizedCode = countryCode?.trim().orEmpty()
        if (normalizedCode.isNotEmpty()) {
            return normalizedCode.equals("ES", ignoreCase = true)
        }
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        if (isInCanaryIslands(latitude, longitude)) return true
        if (isInCeuta(latitude, longitude) || isInMelilla(latitude, longitude)) return true
        if (isInBalearics(latitude, longitude)) return true
        return isInMainlandSpain(latitude, longitude)
    }

    fun isInCanaryIslands(latitude: Double, longitude: Double): Boolean =
        latitude.isFinite() && longitude.isFinite() &&
            latitude in 27.5..29.5 && longitude in -18.3..-13.3

    private fun isInCeuta(latitude: Double, longitude: Double): Boolean =
        latitude in 35.86..35.93 && longitude in -5.39..-5.27

    private fun isInMelilla(latitude: Double, longitude: Double): Boolean =
        latitude in 35.26..35.33 && longitude in -2.98..-2.91

    private fun isInBalearics(latitude: Double, longitude: Double): Boolean =
        latitude in 38.60..40.15 && longitude in 1.10..4.38

    private fun isInAndorra(latitude: Double, longitude: Double): Boolean =
        latitude in 42.428..42.656 && longitude in 1.413..1.787

    private fun isInGibraltar(latitude: Double, longitude: Double): Boolean =
        latitude in 36.105..36.156 && longitude in -5.368..-5.334

    private fun isInMainlandSpain(latitude: Double, longitude: Double): Boolean {
        if (latitude !in 35.99..43.85 || longitude !in -9.35..3.40) return false
        if (isInAndorra(latitude, longitude) || isInGibraltar(latitude, longitude)) return false
        return pointInPolygon(latitude, longitude, MAINLAND_POLY_LAT, MAINLAND_POLY_LON)
    }

    private fun pointInPolygon(
        lat: Double,
        lon: Double,
        polyLat: DoubleArray,
        polyLon: DoubleArray,
    ): Boolean {
        var inside = false
        var j = polyLat.size - 1
        for (i in polyLat.indices) {
            val yi = polyLat[i]
            val xi = polyLon[i]
            val yj = polyLat[j]
            val xj = polyLon[j]
            val intersects = ((yi > lat) != (yj > lat)) &&
                (lon < (xj - xi) * (lat - yi) / (yj - yi) + xi)
            if (intersects) inside = !inside
            j = i
        }
        return inside
    }

    /**
     * Resolves the IANA time zone for AEMET municipality hourly forecasts:
     * Canary Islands use `Atlantic/Canary`; Mainland, Balearics, Ceuta & Melilla use `Europe/Madrid`.
     */
    fun timeZoneIdFor(latitude: Double, longitude: Double): String =
        if (isInCanaryIslands(latitude, longitude)) "Atlantic/Canary" else "Europe/Madrid"
}

@Immutable
@Serializable
data class City(
    val id: String,
    val name: String,
    val region: String = "",
    val country: String = "",
    val countryCode: String = "",
    val latitude: Double,
    val longitude: Double,
    val timeZoneId: String = "UTC",
    val isCurrentLocation: Boolean = false,
) {
    val subtitle: String
        get() = listOf(region, country)
            .filter { it.isNotBlank() && !it.equals(name, ignoreCase = true) }
            .distinct()
            .joinToString(", ")

    val coordKey: String
        get() = canonicalCoordKey(latitude, longitude)

    companion object {
        private fun roundHalfAwayFromZeroCentidegrees(value: Double): Double {
            val scaled = kotlin.math.abs(value) * 100.0
            val rounded = kotlin.math.floor(scaled + 0.5) / 100.0
            if (rounded == 0.0) return 0.0
            return if (value < 0.0) -rounded else rounded
        }

        /**
         * Canonical `%.2f,%.2f` coordinate key (US/POSIX locale) parity-locked across Android, macOS,
         * iOS, and Home Assistant:
         * - Half-away-from-zero centidegree rounding (`floor(|v| * 100 + 0.5) / 100`)
         * - Signed-zero normalized (`|v| < 0.005 -> 0.00`)
         * - Polar canonicalization (`|lat| >= 89.995 -> ±90.00,0.00`)
         * - Antimeridian canonicalization (`|lon| >= 179.995 -> lat,180.00`)
         */
        fun canonicalCoordKey(latitude: Double, longitude: Double): String {
            if (!latitude.isFinite() ||
                !longitude.isFinite() ||
                latitude !in -90.0..90.0 ||
                longitude !in -180.0..180.0
            ) {
                return "0.00,0.00"
            }
            val safeLat = if (kotlin.math.abs(latitude) < 0.005) {
                0.0
            } else {
                roundHalfAwayFromZeroCentidegrees(latitude).coerceIn(-90.0, 90.0)
            }
            val safeLon = when {
                kotlin.math.abs(safeLat) >= 89.995 -> 0.0
                kotlin.math.abs(longitude) < 0.005 -> 0.0
                kotlin.math.abs(longitude) >= 179.995 -> 180.0
                else -> roundHalfAwayFromZeroCentidegrees(longitude).coerceIn(-180.0, 180.0)
            }
            val normLat = if (safeLat == 0.0) 0.0 else safeLat
            val normLon = if (safeLon == 0.0) 0.0 else safeLon
            return String.format(Locale.US, "%.2f,%.2f", normLat, normLon)
        }
    }
}

/**
 * Compact cached weather summary for one city shown in `CitySheet` without extra network requests.
 */
@Immutable
data class CityGlance(
    val cityId: String,
    val temperatureC: Double? = null,
    val spreadC: Double? = null,
    val agreement: AgreementLevel? = null,
    val rainyModelCount: Int = 0,
    val rainReportingModelCount: Int = 0,
    val isRainExpected: Boolean = false,
    val rainStartMillis: Long? = null,
    val isRainNow: Boolean = false,
    val weatherCode: Int? = null,
    val isDaylight: Boolean = true,
    val fetchedAtMillis: Long = 0L,
    val isStale: Boolean = false,
)

/**
 * Single forecast step in canonical SI units (°C, m/s, mm, %, degrees).
 */
@Immutable
@Serializable
data class ForecastPoint(
    val epochMillis: Long,
    val temperatureC: Double? = null,
    val apparentTemperatureC: Double? = null,
    val dewPointC: Double? = null,
    val windSpeedMs: Double? = null,
    val windGustsMs: Double? = null,
    val windDirectionDeg: Double? = null,
    val precipitationMm: Double? = null,
    val precipitationProbabilityPct: Double? = null,
    val cloudCoverPct: Double? = null,
    val humidityPct: Double? = null,
    val pressureHpa: Double? = null,
    val uvIndex: Double? = null,
    val weatherCode: Int? = null,
    val precipitationStepHours: Int = 1,
    val precipitationStepTotalMm: Double? = null,
    val precipitationStepStartMillis: Long? = null,
) {
    /** Rain amount used for wet/dry detection, preserving 3-hour totals spread across hourly slots. */
    val effectiveRainMm: Double?
        get() {
            val rawPrecip = precipitationMm?.takeIf { it.isFinite() && it >= -1e-6 && it <= 1000.0 } ?: return null
            val precip = rawPrecip.coerceAtLeast(0.0)
            val total = precipitationStepTotalMm
                ?.takeIf { it.isFinite() && it >= -1e-6 && it <= 1000.0 }
                ?.coerceAtLeast(0.0)
            return if (total != null) maxOf(precip, total) else precip
        }

    fun valueFor(metric: MetricKind): Double? = when (metric) {
        MetricKind.TEMP -> temperatureC
        MetricKind.WIND -> windSpeedMs
        MetricKind.RAIN -> precipitationMm
        MetricKind.CLOUDS -> cloudCoverPct
        MetricKind.HUMIDITY -> humidityPct
    }
}

@Immutable
@Serializable
data class ModelForecast(
    val model: WeatherModel,
    val fetchedAtMillis: Long,
    val points: List<ForecastPoint>,
    val error: String? = null,
)

@Immutable
enum class AgreementLevel {
    HIGH,
    MEDIUM,
    LOW,
}

@Immutable
data class MetricEnvelope(
    val median: Double,
    val min: Double,
    val max: Double,
    val spread: Double,
    val count: Int,
    /** Unweighted median preserved when [median] represents an accuracy-weighted consensus. */
    val unweightedMedian: Double? = null,
)

@Immutable
enum class PressureTrendDirection(val label: String) {
    RISING("Rising"),
    STEADY("Steady"),
    FALLING("Falling"),
}

@Immutable
data class PressureTrend(
    val direction: PressureTrendDirection,
    val deltaHpa: Double,
)

@Immutable
data class PressureHistoryPoint(
    val hourIndex: Int,
    val epochMillis: Long,
    val medianHpa: Double,
    val minHpa: Double,
    val maxHpa: Double,
    val modelCount: Int,
    val delta3hHpa: Double? = null,
)

@Immutable
data class PressureFrontMarker(
    val hourIndex: Int,
    val epochMillis: Long,
    val pressureHpa: Double,
    val dropHpa: Double,
    val windowHours: Int,
    val isSevere: Boolean,
    val label: String,
)

@Immutable
data class PressureHistory48h(
    val points: List<PressureHistoryPoint>,
    val minHpa: Double,
    val maxHpa: Double,
    val netChangeHpa: Double,
    val frontMarkers: List<PressureFrontMarker> = emptyList(),
) {
    val hasRapidDrop: Boolean
        get() = frontMarkers.isNotEmpty()

    val hasEnvelopeSpread: Boolean
        get() = points.any { it.modelCount >= 2 && (it.maxHpa - it.minHpa) >= 0.3 }
}

@Immutable
enum class SolarLightPhase(val label: String) {
    BLUE_HOUR("Blue hour"),
    GOLDEN_HOUR("Golden hour"),
}

@Immutable
enum class MoonPhaseKind(val label: String) {
    NEW_MOON("New moon"),
    WAXING_CRESCENT("Waxing crescent"),
    FIRST_QUARTER("First quarter"),
    WAXING_GIBBOUS("Waxing gibbous"),
    FULL_MOON("Full moon"),
    WANING_GIBBOUS("Waning gibbous"),
    LAST_QUARTER("Last quarter"),
    WANING_CRESCENT("Waning crescent"),
}

@Immutable
data class MoonPhaseInfo(
    /** Synodic phase fraction in `[0.0, 1.0)` (0 = New, 0.25 = First Quarter, 0.5 = Full, 0.75 = Last Quarter). */
    val phaseFraction: Double,
    /** Illuminated disk fraction in `[0.0, 1.0]`. */
    val illumination: Double,
    /** Rounded illumination percentage `0..100`. */
    val illuminationPct: Int,
    /** Lunar age in synodic days `0.0..29.53`. */
    val ageDays: Double,
    val kind: MoonPhaseKind,
) {
    val isWaxing: Boolean
        get() = phaseFraction < 0.5
}

@Immutable
data class SolarDay(
    val dayStartMillis: Long,
    val dayEndMillis: Long,
    val referenceMillis: Long,
    val sunriseMillis: Long?,
    val solarNoonMillis: Long?,
    val sunsetMillis: Long?,
    val daylightDurationMinutes: Int,
    val remainingDaylightMinutes: Int,
    val minutesUntilSunrise: Int?,
    val currentElevationDeg: Double,
    val maxElevationDeg: Double,
    val isPolarDay: Boolean = false,
    val isPolarNight: Boolean = false,
    val morningBlueStartMillis: Long? = null,
    val morningGoldenEndMillis: Long? = null,
    val eveningGoldenStartMillis: Long? = null,
    val eveningBlueEndMillis: Long? = null,
) {
    val isDaylight: Boolean
        get() = currentElevationDeg.isFinite() && currentElevationDeg > -0.833

    /** Active photographic twilight/light phase at [referenceMillis], if any. */
    val activeLightPhase: SolarLightPhase?
        get() = when {
            !currentElevationDeg.isFinite() -> null
            currentElevationDeg >= -6.0 && currentElevationDeg <= -0.833 -> SolarLightPhase.BLUE_HOUR
            currentElevationDeg > -0.833 && currentElevationDeg <= 6.0 -> SolarLightPhase.GOLDEN_HOUR
            else -> null
        }

    /** Morning golden hour window `[sunrise, +6°]` when both boundaries exist on this local day. */
    val morningGoldenRange: Pair<Long, Long>?
        get() {
            val start = sunriseMillis ?: return null
            val end = morningGoldenEndMillis ?: return null
            return if (end > start) start to end else null
        }

    /** Evening golden hour window `[+6°, sunset]` when both boundaries exist on this local day. */
    val eveningGoldenRange: Pair<Long, Long>?
        get() {
            val start = eveningGoldenStartMillis ?: return null
            val end = sunsetMillis ?: return null
            return if (end > start) start to end else null
        }

    /** Morning blue hour window `[-6°, sunrise]` when both boundaries exist on this local day. */
    val morningBlueRange: Pair<Long, Long>?
        get() {
            val start = morningBlueStartMillis ?: return null
            val end = sunriseMillis ?: return null
            return if (end > start) start to end else null
        }

    /** Evening blue hour window `[sunset, -6°]` when both boundaries exist on this local day. */
    val eveningBlueRange: Pair<Long, Long>?
        get() {
            val start = sunsetMillis ?: return null
            val end = eveningBlueEndMillis ?: return null
            return if (end > start) start to end else null
        }

    /** Fractional position across the local calendar day in `[0.0, 1.0]`. */
    val dayFraction: Double
        get() {
            val span = (dayEndMillis - dayStartMillis).coerceAtLeast(1L)
            return ((referenceMillis - dayStartMillis).toDouble() / span.toDouble()).coerceIn(0.0, 1.0)
        }
}

@Immutable
data class HourlyConsensus(
    val epochMillis: Long,
    val isDaylight: Boolean = true,
    val temperatureC: MetricEnvelope? = null,
    val apparentTemperatureC: Double? = null,
    val dewPointC: Double? = null,
    val windSpeedMs: MetricEnvelope? = null,
    val windGustsMs: MetricEnvelope? = null,
    val windDirectionDeg: Double? = null,
    val precipitationMm: MetricEnvelope? = null,
    val precipitationProbabilityPct: Double? = null,
    val cloudCoverPct: MetricEnvelope? = null,
    val humidityPct: MetricEnvelope? = null,
    val pressureHpa: Double? = null,
    val uvIndex: Double? = null,
    val rainyModelCount: Int = 0,
    val rainReportingModelCount: Int = 0,
    val agreement: AgreementLevel = AgreementLevel.HIGH,
    val modelValues: Map<WeatherModel, ForecastPoint> = emptyMap(),
) {
    fun envelopeFor(metric: MetricKind): MetricEnvelope? = when (metric) {
        MetricKind.TEMP -> temperatureC
        MetricKind.WIND -> windSpeedMs
        MetricKind.RAIN -> precipitationMm
        MetricKind.CLOUDS -> cloudCoverPct
        MetricKind.HUMIDITY -> humidityPct
    }
}

@Immutable
data class BiggestSplit(
    val epochMillis: Long,
    val metric: MetricKind,
    val highestModel: WeatherModel,
    val highestValue: Double,
    val lowestModel: WeatherModel,
    val lowestValue: Double,
    val spread: Double,
)

@Immutable
@Serializable
enum class OutdoorDaylightMode(
    val wireCode: String,
    val label: String,
) {
    DAYLIGHT("DAY", "Day"),
    NIGHT("NIGHT", "Night"),
    ANY("ANY", "Any"),
    ;

    companion object {
        fun fromWireCode(code: String?): OutdoorDaylightMode = when (code?.trim()?.uppercase(Locale.ROOT)) {
            "NIGHT" -> NIGHT
            "ANY" -> ANY
            else -> DAYLIGHT
        }
    }
}

@Immutable
@Serializable
data class CustomOutdoorThresholds(
    val maxWindKmh: Double = DEFAULT_MAX_WIND_KMH,
    val maxCloudPct: Double = DEFAULT_MAX_CLOUD_PCT,
    val minTempC: Double = DEFAULT_MIN_TEMP_C,
    val maxTempC: Double = DEFAULT_MAX_TEMP_C,
    val daylightMode: OutdoorDaylightMode = OutdoorDaylightMode.DAYLIGHT,
) {
    fun normalized(): CustomOutdoorThresholds {
        val safeWind = if (maxWindKmh.isFinite()) maxWindKmh else DEFAULT_MAX_WIND_KMH
        val safeCloud = if (maxCloudPct.isFinite()) maxCloudPct else DEFAULT_MAX_CLOUD_PCT
        val safeMinTemp = if (minTempC.isFinite()) minTempC else DEFAULT_MIN_TEMP_C
        val safeMaxTemp = if (maxTempC.isFinite()) maxTempC else DEFAULT_MAX_TEMP_C
        val wind = safeWind.coerceIn(MIN_WIND_LIMIT_KMH, MAX_WIND_LIMIT_KMH)
        val cloud = safeCloud.coerceIn(10.0, 100.0)
        val lo = safeMinTemp.coerceIn(-20.0, 35.0)
        val hi = safeMaxTemp.coerceIn(lo + 2.0, 45.0)
        return copy(
            maxWindKmh = wind,
            maxCloudPct = cloud,
            minTempC = lo,
            maxTempC = hi,
        )
    }

    companion object {
        const val DEFAULT_MAX_WIND_KMH = 25.0
        const val DEFAULT_MAX_CLOUD_PCT = 80.0
        const val DEFAULT_MIN_TEMP_C = 5.0
        const val DEFAULT_MAX_TEMP_C = 30.0
        const val MIN_WIND_LIMIT_KMH = 10.0
        const val MAX_WIND_LIMIT_KMH = 60.0
    }
}

@Immutable
@Serializable
enum class OutdoorPreset(
    val wireId: String,
    val label: String,
) {
    GENERAL("GENERAL", "General"),
    RUNNING("RUNNING", "Run"),
    CYCLING("CYCLING", "Cycle"),
    HIKING("HIKING", "Hiking"),
    STARGAZING("STARGAZING", "Stargaze"),
    WATER_WIND("WATER_WIND", "Water / Wind"),
    CUSTOM("CUSTOM", "Custom"),
    ;

    companion object {
        fun fromWireId(id: String?): OutdoorPreset {
            val normalized = id?.trim()?.uppercase(Locale.ROOT)
            return entries.firstOrNull { it.wireId == normalized } ?: GENERAL
        }
    }
}

@Immutable
data class OutdoorWindow(
    val startMillis: Long,
    val endMillis: Long,
    val agreement: AgreementLevel,
    val preset: OutdoorPreset = OutdoorPreset.GENERAL,
    val summary: String = "",
)

@Immutable
data class DailySparklinePoint(
    val epochMillis: Long,
    val tempMedianC: Double? = null,
    val tempMinC: Double? = null,
    val tempMaxC: Double? = null,
    val precipMedianMm: Double = 0.0,
    val precipMaxMm: Double = 0.0,
    val snowFraction: Double = 0.0,
    val agreement: AgreementLevel = AgreementLevel.HIGH,
)

@Immutable
data class DailyModelSummary(
    val model: WeatherModel,
    val lowTempC: Double? = null,
    val highTempC: Double? = null,
    val totalPrecipMm: Double? = null,
    val isRainy: Boolean = false,
)

@Immutable
data class DailyOutlookDay(
    val dayIndex: Int,
    val startMillis: Long,
    val endMillis: Long,
    val firstHourIndex: Int,
    val lastHourIndex: Int,
    val highTempC: MetricEnvelope? = null,
    val lowTempC: MetricEnvelope? = null,
    val precipitationMedianMm: Double? = null,
    val precipitationEnvelopeMm: MetricEnvelope? = null,
    val rainMm: Double = 0.0,
    val snowWaterEqMm: Double = 0.0,
    val rainyModelCount: Int = 0,
    val totalModelCount: Int = 0,
    val agreement: AgreementLevel = AgreementLevel.HIGH,
    val dominantWeatherCode: Int? = null,
    val sparkline: List<DailySparklinePoint> = emptyList(),
    val modelSummaries: List<DailyModelSummary> = emptyList(),
) {
    /** Approximate snow depth in cm assuming a 10:1 snow-to-liquid ratio. */
    val estimatedSnowCm: Double
        get() = snowWaterEqMm

    val hasRain: Boolean
        get() = rainMm.isFinite() && rainMm >= 0.05

    val hasSnow: Boolean
        get() = snowWaterEqMm.isFinite() && snowWaterEqMm >= 0.05

    val rainShare: Float
        get() {
            if (!rainMm.isFinite() || !snowWaterEqMm.isFinite()) return 0f
            val total = rainMm + snowWaterEqMm
            return if (total.isFinite() && total > 1e-6) (rainMm / total).toFloat().coerceIn(0f, 1f) else 0f
        }

    val snowShare: Float
        get() {
            if (!rainMm.isFinite() || !snowWaterEqMm.isFinite()) return 0f
            val total = rainMm + snowWaterEqMm
            return if (total.isFinite() && total > 1e-6) (snowWaterEqMm / total).toFloat().coerceIn(0f, 1f) else 0f
        }

    val hasAccumulation: Boolean
        get() {
            val med = (precipitationEnvelopeMm?.median ?: precipitationMedianMm)?.takeIf { it.isFinite() } ?: 0.0
            val max = precipitationEnvelopeMm?.max?.takeIf { it.isFinite() } ?: med
            return med >= 0.05 || max >= 0.2
        }
}

@Immutable
data class PrecipitationTotals24h(
    val medianTotalMm: Double,
    val minTotalMm: Double,
    val maxTotalMm: Double,
    val rainMm: Double,
    val snowWaterEqMm: Double,
    val modelCount: Int,
) {
    /** Approximate snow accumulation depth in cm assuming a standard 10:1 snow-to-liquid ratio. */
    val estimatedSnowCm: Double
        get() = snowWaterEqMm

    val hasRain: Boolean
        get() = rainMm.isFinite() && rainMm >= 0.05

    val hasSnow: Boolean
        get() = snowWaterEqMm.isFinite() && snowWaterEqMm >= 0.05

    val rainShare: Float
        get() = if (medianTotalMm.isFinite() && rainMm.isFinite() && medianTotalMm > 1e-6) {
            (rainMm / medianTotalMm).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }

    val snowShare: Float
        get() = if (medianTotalMm.isFinite() && snowWaterEqMm.isFinite() && medianTotalMm > 1e-6) {
            (snowWaterEqMm / medianTotalMm).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
}

@Immutable
data class RainTimelineRow(
    val model: WeatherModel,
    val hourlyAmountsMm: List<Double?>,
    val isRainy: Boolean,
)

@Immutable
data class RainTimeline(
    val startMillis: Long,
    val hourCount: Int,
    val rows: List<RainTimelineRow>,
    val headline: String,
    val isDry: Boolean,
    val totals24h: PrecipitationTotals24h? = null,
)

@Immutable
enum class RainNowcastSource {
    MODELS,
    RADAR,
    RADAR_AND_MODELS,
}

@Immutable
enum class RainIntensityTier(val label: String) {
    LIGHT("Light"),
    MODERATE("Moderate"),
    HEAVY("Heavy"),
}

@Immutable
data class RainNowcast(
    val startMillis: Long,
    val minutesUntilStart: Int,
    val peakRateMmH: Double? = null,
    val intensityTier: RainIntensityTier = RainIntensityTier.LIGHT,
    val rainyModelCount: Int = 0,
    val totalModelCount: Int = 0,
    val source: RainNowcastSource = RainNowcastSource.MODELS,
)

@Immutable
data class ComparisonData(
    val city: City,
    val models: List<WeatherModel>,
    val forecasts: Map<WeatherModel, ModelForecast>,
    val hourly: List<HourlyConsensus>,
    val days: List<DailyOutlookDay>,
    val rainTimeline: RainTimeline?,
    val biggestSplit: BiggestSplit?,
    val outdoorWindow: OutdoorWindow?,
    val summaryHeadline: String,
    val lastUpdatedMillis: Long,
    val failedModels: Set<WeatherModel> = emptySet(),
    val isAccuracyWeighted: Boolean = false,
) {
    val current: HourlyConsensus?
        get() = hourly.firstOrNull()
}

@Immutable
enum class AccuracyMetric(val label: String) {
    OVERALL("Overall"),
    TEMPERATURE("Temp"),
    RAIN("Rain"),
    WIND("Wind"),
}

@Immutable
data class LeadScore(
    val leadHours: Int,
    val sampleCount: Int,
    val score: Double?,
)

@Immutable
data class ModelAccuracyScore(
    val model: WeatherModel,
    val rank: Int?,
    val overallScore: Double,
    val temperatureScore: Double? = null,
    val rainScore: Double? = null,
    val windScore: Double? = null,
    val temperatureMaeC: Double? = null,
    val windMaeMs: Double? = null,
    val rainHitRatePct: Double? = null,
    val temperatureBiasC: Double? = null,
    val windBiasMs: Double? = null,
    val sampleCount: Int = 0,
    val tendencyLabel: String? = null,
    val leadScores: List<LeadScore> = emptyList(),
    val temperatureSampleCount: Int? = null,
    val windSampleCount: Int? = null,
    val rainSampleCount: Int? = null,
) {
    fun scoreFor(metric: AccuracyMetric): Double? = when (metric) {
        AccuracyMetric.OVERALL -> overallScore
        AccuracyMetric.TEMPERATURE -> temperatureScore
        AccuracyMetric.RAIN -> rainScore
        AccuracyMetric.WIND -> windScore
    }

    fun sampleCountFor(metric: AccuracyMetric): Int = when (metric) {
        AccuracyMetric.OVERALL -> sampleCount
        AccuracyMetric.TEMPERATURE -> temperatureSampleCount ?: sampleCount
        AccuracyMetric.RAIN -> rainSampleCount ?: sampleCount
        AccuracyMetric.WIND -> windSampleCount ?: sampleCount
    }
}

@Immutable
data class AccuracyTrendPoint(
    val utcDay: Int,
    val score: Double,
)

@Immutable
data class ModelAccuracyTrend(
    val model: WeatherModel,
    val points: List<AccuracyTrendPoint>,
    val latestScore: Double,
    val deltaPoints: Double? = null,
)

@Immutable
data class AccuracyTrend(
    val days: List<Int> = emptyList(),
    val series: List<ModelAccuracyTrend> = emptyList(),
)

@Immutable
data class AccuracySummary(
    val cityName: String,
    val windowDays: Int = 30,
    val scores: List<ModelAccuracyScore> = emptyList(),
    val pendingCount: Int = 0,
    val nextVerificationMillis: Long? = null,
    val rankingReadyMillis: Long? = null,
    val headline: String = "",
    val trend: AccuracyTrend = AccuracyTrend(),
)

@Immutable
enum class MetricKind(val label: String, val spokenName: String) {
    TEMP("Temp", "Temperature"),
    WIND("Wind", "Wind speed"),
    RAIN("Rain", "Rain"),
    CLOUDS("Clouds", "Cloud cover"),
    HUMIDITY("Humidity", "Humidity"),
}

@Immutable
@Serializable
enum class TempUnit(
    val wireCode: String,
    val symbol: String,
) {
    CELSIUS("C", "°C"),
    FAHRENHEIT("F", "°F"),
}

@Immutable
@Serializable
enum class WindUnit(
    val wireCode: String,
    val symbol: String,
) {
    KMH("km/h", "km/h"),
    MPH("mph", "mph"),
    MS("m/s", "m/s"),
    KNOTS("kt", "kt"),
}

@Immutable
@Serializable
enum class PrecipUnit(
    val wireCode: String,
    val symbol: String,
) {
    MM("mm", "mm"),
    INCHES("in", "in"),
}

@Immutable
@Serializable
enum class PressureUnit(
    val wireCode: String,
    val symbol: String,
) {
    HPA("hPa", "hPa"),
    INHG("inHg", "inHg"),
    MMHG("mmHg", "mmHg"),
}

@Immutable
@Serializable
enum class ClockFormat(val label: String) {
    SYSTEM("System"),
    H24("24-hour"),
    H12("12-hour"),
}

@Immutable
@Serializable
enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}

@Immutable
@Serializable
enum class AqiScale(
    val wireCode: String,
    val shortLabel: String,
    val displayName: String,
) {
    EUROPEAN("EAQI", "EAQI", "European AQI"),
    US("US", "US AQI", "US AQI"),
    ;

    companion object {
        fun fromWireCode(code: String?): AqiScale? = when (code?.trim()?.uppercase(Locale.ROOT)) {
            "EAQI", "EU", "EUROPEAN" -> EUROPEAN
            "US", "USAQI", "US_AQI" -> US
            else -> null
        }
    }
}

@Immutable
enum class PollenLevel(val label: String, val tier: Int) {
    NONE("None", 0),
    LOW("Low", 1),
    MODERATE("Moderate", 2),
    HIGH("High", 3),
    VERY_HIGH("Very high", 4),
}

@Immutable
data class PollenSummary(
    val dominantType: String?,
    val peakGrains: Double,
    val level: PollenLevel,
    val isAvailable: Boolean,
)

@Immutable
@Serializable
data class AirQualityPoint(
    val epochMillis: Long,
    val europeanAqi: Int? = null,
    val usAqi: Int? = null,
    val pm25: Double? = null,
    val pm10: Double? = null,
    val ozone: Double? = null,
    val alderPollen: Double? = null,
    val birchPollen: Double? = null,
    val grassPollen: Double? = null,
    val mugwortPollen: Double? = null,
    val olivePollen: Double? = null,
    val ragweedPollen: Double? = null,
) {
    fun aqiValue(scale: AqiScale): Int? {
        val eu = europeanAqi?.takeIf { it >= 0 }
        val us = usAqi?.takeIf { it >= 0 }
        return when (scale) {
            AqiScale.EUROPEAN -> eu ?: us
            AqiScale.US -> us ?: eu
        }
    }

    fun resolvedScale(preferred: AqiScale): AqiScale {
        val eu = europeanAqi?.takeIf { it >= 0 }
        val us = usAqi?.takeIf { it >= 0 }
        return when (preferred) {
            AqiScale.EUROPEAN -> if (eu != null) AqiScale.EUROPEAN else AqiScale.US
            AqiScale.US -> if (us != null) AqiScale.US else AqiScale.EUROPEAN
        }
    }
}

@Immutable
@Serializable
data class AirQualityForecast(
    val cityId: String,
    val fetchedAtMillis: Long,
    val points: List<AirQualityPoint>,
) {
    /** Returns the hourly air-quality point nearest to [epochMillis] within [maxDeltaMillis]. */
    fun pointAt(epochMillis: Long, maxDeltaMillis: Long = 90L * 60_000L): AirQualityPoint? {
        if (maxDeltaMillis < 0L || points.isEmpty()) return null
        var best: AirQualityPoint? = null
        var bestDelta = Long.MAX_VALUE
        for (pt in points) {
            val diff = pt.epochMillis - epochMillis
            // Guard Long.MIN_VALUE negation overflow.
            val delta = if (diff == Long.MIN_VALUE) Long.MAX_VALUE else kotlin.math.abs(diff)
            if (delta <= maxDeltaMillis && delta < bestDelta) {
                bestDelta = delta
                best = pt
            }
        }
        return best
    }
}

@Immutable
@Serializable
enum class WeatherAdvisorySeverity(val rank: Int, val label: String) {
    MODERATE(1, "Advisory"),
    SEVERE(2, "Watch"),
    EXTREME(3, "Warning"),
}

@Immutable
@Serializable
enum class WeatherAdvisoryKind {
    OFFICIAL,
    WIND_GUSTS,
    HEAVY_RAIN,
    THUNDERSTORM,
    EXTREME_HEAT,
    EXTREME_COLD,
    FREEZING_RAIN,
}

/**
 * Calm minimalist weather advisory produced either by an official meteorological service
 * (NOAA NWS, MET Norway MetAlerts, DWD Bright Sky) or by extreme multi-model consensus thresholds.
 */
@Immutable
@Serializable
data class WeatherAdvisory(
    val id: String,
    val kind: WeatherAdvisoryKind,
    val severity: WeatherAdvisorySeverity,
    val title: String,
    val summary: String,
    val description: String? = null,
    val source: String,
    val onsetMillis: Long? = null,
    val expiresMillis: Long? = null,
    val peakHourIndex: Int? = null,
    val isOfficial: Boolean = false,
)

@Immutable
@Serializable
data class OfficialWarningsCache(
    val cityId: String,
    val fetchedAtMillis: Long,
    val warnings: List<WeatherAdvisory>,
)

@Immutable
@Serializable
data class AppSettings(
    val enabledModels: Set<WeatherModel> = WeatherModel.defaultEnabled,
    val tempUnit: TempUnit = TempUnit.CELSIUS,
    val windUnit: WindUnit = WindUnit.KMH,
    val precipUnit: PrecipUnit = PrecipUnit.MM,
    val pressureUnit: PressureUnit = PressureUnit.HPA,
    val clockFormat: ClockFormat = ClockFormat.SYSTEM,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val outdoorPreset: OutdoorPreset = OutdoorPreset.GENERAL,
    val customOutdoorThresholds: CustomOutdoorThresholds = CustomOutdoorThresholds(),
    val radarWindOverlay: Boolean = true,
    val radarRangeRings: Boolean = true,
    val radarCityPins: Boolean = true,
    val radarPlaybackSpeed: Int = 1,
    val divergenceAlertsEnabled: Boolean = false,
    val divergenceStrictMode: Boolean = false,
    val rainStartingAlertsEnabled: Boolean = true,
    val severeWeatherAlertsEnabled: Boolean = true,
    val alertRainThresholdMm: Double = 3.0,
    val alertTempSpreadC: Double = 5.0,
    val quietHoursEnabled: Boolean = true,
    val quietHoursStartHour: Int = 22,
    val quietHoursEndHour: Int = 7,
    val weightConsensusByAccuracy: Boolean = false,
    val showAirQuality: Boolean = true,
    val aqiScale: AqiScale = AqiScale.EUROPEAN,
    val autoCheckUpdates: Boolean = true,
    val syncEnabled: Boolean = true,
    val syncApiKeys: Boolean = true,
    val homeAssistantApiEnabled: Boolean = false,
)

@Immutable
data class RadarFrame(
    val epochSeconds: Long,
    val path: String,
    val isForecast: Boolean = false,
)

@Immutable
data class StormTrackInfo(
    /** Direction storm cells are moving TOWARD in degrees (0 = N, 90 = E, 180 = S, 270 = W). */
    val bearingToDegrees: Double,
    /** Estimated storm cell speed in meters per second. */
    val speedMs: Double,
)

@Immutable
data class RadarState(
    val host: String = "",
    val frames: List<RadarFrame> = emptyList(),
    val activeFrameIndex: Int = 0,
    val isPlaying: Boolean = false,
    val playbackSpeed: Int = 1,
    val showWindOverlay: Boolean = true,
    val showRangeRings: Boolean = true,
    val showCityPins: Boolean = true,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val tileVersion: Int = 0,
    val windSpeedMs: Double? = null,
    val windDirectionDeg: Double? = null,
    val stormTrack: StormTrackInfo? = null,
    val isWifiPreloadEnabled: Boolean = false,
    val radarNowcastStartMillis: Long? = null,
    val radarNowcastPeakMmH: Double? = null,
) {
    val activeFrame: RadarFrame?
        get() = frames.getOrNull(activeFrameIndex)

    val latestPastIndex: Int
        get() = frames.indexOfLast { !it.isForecast }.let { idx ->
            if (idx >= 0) idx else 0
        }

    val hasForecast: Boolean
        get() = frames.any { it.isForecast }
}

@Immutable
@Serializable
data class SyncPeer(
    val host: String,
    val deviceName: String = "",
    val lastSyncMillis: Long? = null,
    val lastError: String? = null,
    val latencyMillis: Long? = null,
)

@Immutable
data class SyncState(
    val isEnabled: Boolean = true,
    val passphrase: String = "",
    val syncApiKeys: Boolean = true,
    val hasAemetKey: Boolean = false,
    val aemetApiKeyPreview: String = "",
    val aemetKeySyncedFromPeer: String? = null,
    val localAddress: String? = null,
    val isListening: Boolean = false,
    val isSyncing: Boolean = false,
    val peers: List<SyncPeer> = emptyList(),
    val nearbyPeers: List<SyncPeer> = emptyList(),
    val lastSummary: String? = null,
    val lastError: String? = null,
    val accuracyMeshPooledCities: Int = 0,
    val lastAccuracyMeshSyncMillis: Long? = null,
    val isHomeAssistantApiRunning: Boolean = false,
    val homeAssistantApiPort: Int = 47836,
) {
    val isAccuracyMeshActive: Boolean
        get() = isEnabled && (isListening || peers.isNotEmpty())

    override fun toString(): String =
        "SyncState(isEnabled=$isEnabled, hasPassphrase=${passphrase.isNotBlank()}, syncApiKeys=$syncApiKeys, " +
            "hasAemetKey=$hasAemetKey, localAddress=$localAddress, isListening=$isListening, " +
            "isSyncing=$isSyncing, peers=${peers.size}, nearbyPeers=${nearbyPeers.size}, " +
            "accuracyMeshPooledCities=$accuracyMeshPooledCities, isHomeAssistantApiRunning=$isHomeAssistantApiRunning, " +
            "lastSummary=$lastSummary, lastError=$lastError)"
}

@Immutable
data class UpdateState(
    val isChecking: Boolean = false,
    val availableVersion: String? = null,
    val releaseNotes: String? = null,
    val downloadUrl: String? = null,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val readyApkPath: String? = null,
    val errorMessage: String? = null,
    val lastCheckedMillis: Long? = null,
)

@Immutable
enum class SkysplitTab(val label: String) {
    MODELS("Models"),
    RADAR("Radar"),
    ACCURACY("Accuracy"),
}

@Immutable
enum class ModelFreshnessStatus {
    FRESH,
    STALE,
    FAILED,
    MISSING,
}

@Immutable
data class ModelFreshnessEntry(
    val model: WeatherModel,
    val status: ModelFreshnessStatus,
    val fetchedAtMillis: Long? = null,
    val pointCount: Int = 0,
    val error: String? = null,
)

@Immutable
data class CacheDiagnosticsSnapshot(
    val capturedAtMillis: Long = 0L,
    val activeCityName: String = "",
    val modelEntries: List<ModelFreshnessEntry> = emptyList(),
    val airQualityFetchedAtMillis: Long? = null,
    val airQualityEnabled: Boolean = true,
    val warningsFetchedAtMillis: Long? = null,
    val forecastCacheFiles: Int = 0,
    val forecastCacheBytes: Long = 0L,
    val radarTileCount: Int = 0,
    val radarTileBytes: Long = 0L,
    val accuracyCacheFiles: Int = 0,
    val accuracyCacheBytes: Long = 0L,
) {
    val totalCacheBytes: Long
        get() = forecastCacheBytes + radarTileBytes + accuracyCacheBytes

    val freshModelCount: Int
        get() = modelEntries.count { it.status == ModelFreshnessStatus.FRESH }
}

@Immutable
enum class ActiveSheet {
    NONE,
    CITY,
    MODELS,
    SETTINGS,
}

@Immutable
enum class SettingsScrollTarget {
    AEMET_KEY,
}
