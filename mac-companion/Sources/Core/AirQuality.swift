// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// European (EEA) or US (EPA) Air Quality Index scale. Wire-compatible with Android's `AqiScale`.
enum AQIScale: String, CaseIterable, Codable, Sendable {
    case european = "EAQI"
    case us = "US"

    var shortLabel: String {
        switch self {
        case .european: return "EAQI"
        case .us: return "US AQI"
        }
    }

    var displayName: String {
        switch self {
        case .european: return "European AQI"
        case .us: return "US AQI"
        }
    }

    static func fromWireCode(_ raw: String?) -> AQIScale? {
        guard let normalized = raw?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() else {
            return nil
        }
        switch normalized {
        case "EAQI", "EU", "EUROPEAN": return .european
        case "US", "USAQI", "US_AQI": return .us
        default: return nil
        }
    }
}

enum PollenLevel: Int, Comparable, Codable, Sendable {
    case none = 0
    case low = 1
    case moderate = 2
    case high = 3
    case veryHigh = 4

    static func < (lhs: PollenLevel, rhs: PollenLevel) -> Bool { lhs.rawValue < rhs.rawValue }

    var label: String {
        switch self {
        case .none: return "None"
        case .low: return "Low"
        case .moderate: return "Moderate"
        case .high: return "High"
        case .veryHigh: return "Very high"
        }
    }
}

struct PollenSummary: Equatable, Sendable {
    let dominantType: String?
    let peakGrains: Double
    let level: PollenLevel
    let isAvailable: Bool
}

struct AirQualityPoint: Codable, Equatable, Sendable {
    var time: Date
    var europeanAQI: Int?
    var usAQI: Int?
    var pm25: Double?
    var pm10: Double?
    var ozone: Double?
    var alderPollen: Double?
    var birchPollen: Double?
    var grassPollen: Double?
    var mugwortPollen: Double?
    var olivePollen: Double?
    var ragweedPollen: Double?

    private var validEuropeanAQI: Int? {
        europeanAQI.flatMap { $0 >= 0 ? $0 : nil }
    }

    private var validUSAQI: Int? {
        usAQI.flatMap { $0 >= 0 ? $0 : nil }
    }

    var hasBothAQIScales: Bool {
        validEuropeanAQI != nil && validUSAQI != nil
    }

    func aqiValue(for scale: AQIScale) -> Int? {
        switch scale {
        case .european: return validEuropeanAQI ?? validUSAQI
        case .us: return validUSAQI ?? validEuropeanAQI
        }
    }

    func resolvedScale(preferring scale: AQIScale) -> AQIScale {
        switch scale {
        case .european: return validEuropeanAQI != nil ? .european : .us
        case .us: return validUSAQI != nil ? .us : .european
        }
    }

    var pollenSummary: PollenSummary {
        AirQualityMetrics.summarizePollen(self)
    }
}

struct AirQualityForecast: Codable, Equatable, Sendable {
    var fetchedAt: Date
    var points: [AirQualityPoint]

    /// Returns the hourly air-quality point nearest to `date` within `maxDelta` (default 90 min).
    func point(nearestTo date: Date, maxDelta: TimeInterval = 90 * 60) -> AirQualityPoint? {
        var best: AirQualityPoint?
        var bestDelta = TimeInterval.infinity
        for pt in points {
            let delta = abs(pt.time.timeIntervalSince(date))
            if delta <= maxDelta, delta < bestDelta {
                bestDelta = delta
                best = pt
            }
        }
        return best
    }
}

/// Pure classification & formatting helpers for Air Quality, Pollen, and enriched Menu-Bar tooltips.
/// Mirrors Android's `AirQualityMetrics`.
enum AirQualityMetrics {
    /// 0 = Good, 1 = Fair/Mod, 2 = Mod/Sensitive, 3 = Poor/Unhealthy, 4 = Very poor/Hazardous.
    static func severityTier(aqi: Int, scale: AQIScale) -> Int {
        switch scale {
        case .european:
            if aqi < 20 { return 0 }
            if aqi < 40 { return 1 }
            if aqi < 60 { return 2 }
            if aqi < 80 { return 3 }
            return 4
        case .us:
            if aqi <= 50 { return 0 }
            if aqi <= 100 { return 1 }
            if aqi <= 150 { return 2 }
            if aqi <= 200 { return 3 }
            return 4
        }
    }

    static func categoryLabel(aqi: Int, scale: AQIScale) -> String {
        switch scale {
        case .european:
            if aqi < 20 { return "Good" }
            if aqi < 40 { return "Fair" }
            if aqi < 60 { return "Moderate" }
            if aqi < 80 { return "Poor" }
            if aqi < 100 { return "Very poor" }
            return "Extremely poor"
        case .us:
            if aqi <= 50 { return "Good" }
            if aqi <= 100 { return "Moderate" }
            if aqi <= 150 { return "Sensitive" }
            if aqi <= 200 { return "Unhealthy" }
            if aqi <= 300 { return "Very unhealthy" }
            return "Hazardous"
        }
    }

    static func scaleFraction(aqi: Int, scale: AQIScale) -> Double {
        let maxVal: Double = scale == .european ? 100 : 300
        return min(max(Double(max(aqi, 0)) / maxVal, 0), 1)
    }

    static func pollenLevel(grainsPerM3: Double) -> PollenLevel {
        guard grainsPerM3.isFinite, grainsPerM3 >= 1.0 else { return .none }
        if grainsPerM3 < 20.0 { return .low }
        if grainsPerM3 < 60.0 { return .moderate }
        if grainsPerM3 < 150.0 { return .high }
        return .veryHigh
    }

    static func summarizePollen(_ point: AirQualityPoint) -> PollenSummary {
        let candidates: [(String, Double?)] = [
            ("Alder", point.alderPollen),
            ("Birch", point.birchPollen),
            ("Grass", point.grassPollen),
            ("Mugwort", point.mugwortPollen),
            ("Olive", point.olivePollen),
            ("Ragweed", point.ragweedPollen),
        ]
        var anyPresent = false
        var bestName: String?
        var bestValue = -1.0
        for (name, value) in candidates {
            guard let value, value.isFinite, value >= 0 else { continue }
            anyPresent = true
            if value > bestValue {
                bestValue = value
                bestName = name
            }
        }
        guard anyPresent, bestValue >= 0 else {
            return PollenSummary(dominantType: nil, peakGrains: 0, level: .none, isAvailable: false)
        }
        let level = pollenLevel(grainsPerM3: bestValue)
        return PollenSummary(
            dominantType: level == .none ? nil : bestName,
            peakGrains: bestValue,
            level: level,
            isAvailable: true
        )
    }

    /// Formats the enriched menu-bar tooltip combining temperature consensus, wind gusts, AQI/pollen,
    /// active severe-weather advisories, and offline/cached/updating status.
    static func menuBarTooltip(
        cityName: String?,
        summary: ConsensusSummary?,
        formatter: UnitFormatter,
        currentWindMs: Double? = nil,
        currentGustsMs: Double? = nil,
        airQualityPoint: AirQualityPoint? = nil,
        aqiScale: AQIScale = .european,
        topAdvisory: WeatherAdvisory? = nil,
        isStale: Bool = false,
        isOffline: Bool = false,
        isRefreshing: Bool = false
    ) -> String {
        guard let cleanCity = ConsensusSummary.sanitizedDisplayCityName(cityName) else {
            return "Skysplit: pick a city"
        }
        guard let summary, let temperature = summary.temperature, temperature.median.isFinite else {
            if isOffline { return "Skysplit: \(cleanCity) · Offline" }
            if isRefreshing { return "Skysplit: \(cleanCity) · Updating…" }
            return "Skysplit: \(cleanCity)"
        }

        var headlineParts = ["\(cleanCity): \(formatter.temperature(temperature.median)) from \(UnitFormatter.plural(max(temperature.count, 1), "model"))"]
        if let confidence = summary.confidence {
            headlineParts.append("\(confidence.label) agreement")
        }
        var lines = [headlineParts.joined(separator: ", ")]

        if isStale {
            lines.append(isOffline ? "Offline · Cached forecast" : "Cached forecast")
        }

        if let advisory = topAdvisory {
            let tag = advisory.isOfficial ? advisory.source : advisory.severity.label
            let cleanTitle = ConsensusSummary.sanitizedDisplayCityName(advisory.title, maxLength: 80) ?? advisory.title
            let cleanSummary = ConsensusSummary.sanitizedDisplayCityName(advisory.summary, maxLength: 140)
            if let cleanSummary, !cleanSummary.isEmpty {
                lines.append("\(tag): \(cleanTitle) — \(cleanSummary)")
            } else {
                lines.append("\(tag): \(cleanTitle)")
            }
        }

        var extras: [String] = []
        if let gusts = currentGustsMs, gusts.isFinite, gusts >= 0 {
            let validWind = currentWindMs.flatMap { ($0.isFinite && $0 >= 0) ? $0 : nil }
            let sustained = validWind ?? 0
            if gusts >= 8.0 || (gusts - sustained) >= 3.0 {
                if let wind = validWind, wind >= 1.0 {
                    extras.append("Wind \(formatter.detailed(wind, metric: .wind)) (gusts \(formatter.detailed(gusts, metric: .wind)))")
                } else {
                    extras.append("Gusts \(formatter.detailed(gusts, metric: .wind))")
                }
            }
        }
        if let aq = airQualityPoint, let aqi = aq.aqiValue(for: aqiScale) {
            let scale = aq.resolvedScale(preferring: aqiScale)
            let cat = categoryLabel(aqi: aqi, scale: scale)
            extras.append("\(scale.shortLabel) \(aqi) (\(cat))")
            let pollen = aq.pollenSummary
            if pollen.isAvailable, pollen.level >= .moderate, let kind = pollen.dominantType {
                extras.append("\(kind) pollen \(pollen.level.label)")
            }
        }
        if !extras.isEmpty {
            lines.append(extras.joined(separator: " · "))
        }
        return lines.joined(separator: "\n")
    }
}
