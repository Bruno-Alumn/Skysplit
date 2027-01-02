// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

let secondsPerHour: TimeInterval = 3600

/// What the chart and the matrix can show.
enum Metric: String, CaseIterable, Codable, Sendable {
    case temperature
    case wind
    case rain
    case clouds
    case humidity
}

/// A period for which a model only gives a total: the amount is known, but not when it falls.
struct PrecipitationStep: Codable, Equatable, Sendable {
    var start: Date
    var hours: Int
    /// In mm.
    var total: Double
}

/// One step of a model, as its source provides it. Steps may be irregular: hourly at first, then every 3 or 6 hours.
/// Values are stored in fixed units (°C, m/s, mm, %) and only converted when displayed.
struct ForecastPoint: Codable, Equatable, Sendable {
    var time: Date
    var temperature: Double?
    var apparentTemperature: Double? = nil
    var dewPoint: Double? = nil
    var humidity: Double? = nil
    var surfacePressure: Double? = nil
    var uvIndex: Double? = nil
    var windSpeed: Double?
    var windGusts: Double?
    /// Direction the wind is coming from, in degrees.
    var windDirection: Double?
    /// Total falling from `time` and during `precipitationHours`.
    var precipitation: Double?
    var precipitationHours: Int = 1
    /// Covers the same period as `precipitation`.
    var precipitationProbability: Double?
    var cloudCover: Double?
    var weatherCode: Int? = nil
    /// Set when the model has a longer step than this point, because the server spread its total over several hours.
    var precipitationStep: PrecipitationStep?
}

/// Forecast of a single model for one place.
struct ModelForecast: Codable, Equatable, Sendable {
    var modelID: String
    var fetchedAt: Date
    /// Sorted by time.
    var points: [ForecastPoint]
}

/// Values of a model for one hour of the grid, or for a longer block when hours are grouped.
struct HourlySample: Equatable, Sendable {
    var temperature: Double?
    var apparentTemperature: Double? = nil
    var dewPoint: Double? = nil
    var humidity: Double? = nil
    var surfacePressure: Double? = nil
    var uvIndex: Double? = nil
    var windSpeed: Double?
    var windGusts: Double?
    var windDirection: Double?
    var precipitation: Double?
    var precipitationProbability: Double?
    var cloudCover: Double?
    var weatherCode: Int? = nil
    var precipitationStep: PrecipitationStep?

    /// Amount telling whether rain is forecast, whatever the step of the model is.
    /// Never add these values up: use `precipitation` for that.
    var rainAmount: Double? {
        guard let precipitation, precipitation.isFinite, precipitation >= -1e-6, precipitation <= 1000.0 else {
            return nil
        }
        let base = max(precipitation, 0)
        if let stepTotal = precipitationStep?.total,
           stepTotal.isFinite, stepTotal >= -1e-6, stepTotal <= 1000.0 {
            return max(base, max(stepTotal, 0))
        }
        return base
    }

    subscript(metric: Metric) -> Double? {
        switch metric {
        case .temperature: return temperature
        case .wind: return windSpeed
        case .rain: return precipitation
        case .clouds: return cloudCover
        case .humidity: return humidity
        }
    }

    var isEmpty: Bool {
        temperature == nil
            && apparentTemperature == nil
            && dewPoint == nil
            && humidity == nil
            && surfacePressure == nil
            && uvIndex == nil
            && windSpeed == nil
            && windGusts == nil
            && windDirection == nil
            && precipitation == nil
            && precipitationProbability == nil
            && cloudCover == nil
            && weatherCode == nil
    }

    /// Precipitation is added up, and the strongest gusts and the highest probability of the block are kept.
    /// Other values are those at the beginning of the block.
    static func merge(_ samples: [HourlySample?]) -> HourlySample? {
        guard let first = samples.first, var merged = first else { return nil }
        if samples.count == 1 { return merged }
        let others = samples.compactMap { $0 }
        let amounts = others.compactMap(\.precipitation).filter { $0.isFinite && $0 >= 0 }
        merged.windGusts = others.compactMap(\.windGusts).filter { $0.isFinite && $0 >= 0 }.max()
        // Don't pretend the block is dry when part of it is unknown.
        merged.precipitation = amounts.count == samples.count ? amounts.reduce(0, +) : nil
        merged.precipitationStep = others.compactMap(\.precipitationStep)
            .filter { $0.total.isFinite && $0.total >= 0 }
            .max { $0.total < $1.total }
        merged.precipitationProbability = others.compactMap(\.precipitationProbability)
            .filter(\.isFinite)
            .map { min(max($0, 0), 100) }
            .max()
        return merged
    }
}

extension Array where Element == ForecastPoint {
    private static var spreadStepHours: Int { 3 }

    /// Some models only have a total every 3 hours. Open-Meteo spreads it evenly, as if the model was hourly:
    /// 0.2 mm become 0.07 mm for each hour, which looks like dry weather. This restores the initial total.
    ///
    /// - Parameter stepHours: step of the model when it is known to be longer than an hour. Other models switch to
    ///   3 hours after a few days, which is guessed: they would hardly ever give the same non-zero amount 3 times in a
    ///   row otherwise.
    func withPrecipitationSteps(stepHours: Int = 1) -> [ForecastPoint] {
        let spread = Self.spreadStepHours
        let duration = Double(spread) * secondsPerHour
        func block(_ point: ForecastPoint) -> Int {
            Int((point.time.timeIntervalSince1970 / duration).rounded(.down))
        }

        var steps: [Int: PrecipitationStep] = [:]
        for (index, points) in Dictionary(grouping: self, by: block) {
            let amounts = points.compactMap(\.precipitation)
            guard amounts.count == spread, points.allSatisfy({ $0.precipitationHours == 1 }) else { continue }
            let isUniform = amounts[0] > 0 && amounts.allSatisfy { $0 == amounts[0] }
            guard stepHours == spread || isUniform else { continue }
            steps[index] = PrecipitationStep(
                start: Date(timeIntervalSince1970: Double(index) * duration),
                hours: spread,
                // Each hour was rounded to 0.01 mm.
                total: (amounts.reduce(0, +) * 20).rounded() / 20
            )
        }
        if steps.isEmpty { return self }
        return map { point in
            var point = point
            point.precipitationStep = steps[block(point)]
            return point
        }
    }
}
