package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.AirQualityPoint
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.PollenLevel
import io.github.brunoalumn.skysplit.core.model.PollenSummary

/**
 * Pure classification helpers for European/US Air Quality Index, particulate/ozone readouts,
 * and European CAMS pollen grains/m³ levels. Mirrors `mac-companion/Sources/Core/AirQuality.swift`.
 */
object AirQualityMetrics {
    /**
     * Normalized 0..4 severity tier shared by Android and macOS color ramps:
     * 0 = Good, 1 = Fair / Moderate, 2 = Moderate / Sensitive, 3 = Poor / Unhealthy, 4 = Very poor / Hazardous.
     */
    fun severityTier(aqi: Int, scale: AqiScale): Int = when (scale) {
        AqiScale.EUROPEAN -> when {
            aqi < 20 -> 0
            aqi < 40 -> 1
            aqi < 60 -> 2
            aqi < 80 -> 3
            else -> 4
        }
        AqiScale.US -> when {
            aqi <= 50 -> 0
            aqi <= 100 -> 1
            aqi <= 150 -> 2
            aqi <= 200 -> 3
            else -> 4
        }
    }

    /** Human-readable category label matching official EEA (European) and EPA (US) scales. */
    fun categoryLabel(aqi: Int, scale: AqiScale): String = when (scale) {
        AqiScale.EUROPEAN -> when {
            aqi < 20 -> "Good"
            aqi < 40 -> "Fair"
            aqi < 60 -> "Moderate"
            aqi < 80 -> "Poor"
            aqi < 100 -> "Very poor"
            else -> "Extremely poor"
        }
        AqiScale.US -> when {
            aqi <= 50 -> "Good"
            aqi <= 100 -> "Moderate"
            aqi <= 150 -> "Sensitive"
            aqi <= 200 -> "Unhealthy"
            aqi <= 300 -> "Very unhealthy"
            else -> "Hazardous"
        }
    }

    /** Fractional position along the custom Canvas AQI scale bar in `[0.0, 1.0]`. */
    fun scaleFraction(aqi: Int, scale: AqiScale): Float {
        val maxVal = when (scale) {
            AqiScale.EUROPEAN -> 100f
            AqiScale.US -> 300f
        }
        return (aqi.coerceAtLeast(0).toFloat() / maxVal).coerceIn(0f, 1f)
    }

    /**
     * Classifies the highest non-null pollen concentration (grains/m³) among the 6 tracked CAMS species.
     * Returns `isAvailable = false` outside Europe where Open-Meteo returns null for all pollen fields.
     */
    fun summarizePollen(point: AirQualityPoint): PollenSummary {
        val candidates = listOf(
            "Alder" to point.alderPollen,
            "Birch" to point.birchPollen,
            "Grass" to point.grassPollen,
            "Mugwort" to point.mugwortPollen,
            "Olive" to point.olivePollen,
            "Ragweed" to point.ragweedPollen,
        )
        var anyPresent = false
        var bestName: String? = null
        var bestValue = -1.0
        for ((name, value) in candidates) {
            if (value == null || !value.isFinite() || value < 0.0) continue
            anyPresent = true
            if (value > bestValue) {
                bestValue = value
                bestName = name
            }
        }
        if (!anyPresent || bestValue < 0.0) {
            return PollenSummary(dominantType = null, peakGrains = 0.0, level = PollenLevel.NONE, isAvailable = false)
        }
        val level = pollenLevel(bestValue)
        return PollenSummary(
            dominantType = if (level == PollenLevel.NONE) null else bestName,
            peakGrains = bestValue,
            level = level,
            isAvailable = true,
        )
    }

    fun pollenLevel(grainsPerM3: Double): PollenLevel = when {
        !grainsPerM3.isFinite() || grainsPerM3 < 1.0 -> PollenLevel.NONE
        grainsPerM3 < 20.0 -> PollenLevel.LOW
        grainsPerM3 < 60.0 -> PollenLevel.MODERATE
        grainsPerM3 < 150.0 -> PollenLevel.HIGH
        else -> PollenLevel.VERY_HIGH
    }
}
