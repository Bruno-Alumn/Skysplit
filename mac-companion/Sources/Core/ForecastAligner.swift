// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Aligns forecasts that have different steps on the same hours, so that they can be compared.
enum ForecastAligner {
    /// Beyond that, we would be making up data.
    private static let maxInterpolationGap: TimeInterval = 6 * secondsPerHour

    /// - Returns: one entry per hour of the grid. Hours for which the model has no data are nil.
    static func align(_ forecast: ModelForecast, to grid: TimeGrid) -> [HourlySample?] {
        let points = forecast.points
        guard !points.isEmpty else { return Array(repeating: nil, count: grid.size) }

        // Index of the last point starting at or before the current hour.
        var cursor = -1
        return grid.indices.map { index in
            let time = grid.time(at: index)
            while cursor + 1 < points.count, points[cursor + 1].time <= time { cursor += 1 }

            let previous = cursor >= 0 ? points[cursor] : nil
            let next = cursor + 1 < points.count ? points[cursor + 1] : nil
            let overlapping = overlappingPoints(points, cursor: cursor, time: time)
            let sample = HourlySample(
                temperature: interpolate(time, previous, next, \.temperature),
                apparentTemperature: interpolate(time, previous, next, \.apparentTemperature),
                dewPoint: interpolate(time, previous, next, \.dewPoint),
                humidity: interpolate(time, previous, next, \.humidity),
                surfacePressure: interpolate(time, previous, next, \.surfacePressure),
                uvIndex: interpolate(time, previous, next, \.uvIndex),
                windSpeed: interpolate(time, previous, next, \.windSpeed),
                windGusts: interpolate(time, previous, next, \.windGusts),
                windDirection: interpolateDirection(time, previous, next),
                precipitation: accumulate(overlapping, time: time),
                precipitationProbability: overlapping.compactMap(\.precipitationProbability).max(),
                cloudCover: interpolate(time, previous, next, \.cloudCover),
                weatherCode: previous?.weatherCode ?? next?.weatherCode,
                precipitationStep: overlapping.compactMap(longStep).max { $0.total < $1.total }
            )
            return sample.isEmpty ? nil : sample
        }
    }

    private static func interpolate(
        _ time: Date,
        _ previous: ForecastPoint?,
        _ next: ForecastPoint?,
        _ value: KeyPath<ForecastPoint, Double?>
    ) -> Double? {
        guard let previous, let from = previous[keyPath: value] else { return nil }
        if previous.time == time { return from }
        guard let next, let to = next[keyPath: value] else { return nil }
        let gap = next.time.timeIntervalSince(previous.time)
        if gap > maxInterpolationGap { return nil }
        return from + (to - from) * time.timeIntervalSince(previous.time) / gap
    }

    /// Takes the shortest way: halfway between 350° and 10° is 0°, not 180°.
    private static func interpolateDirection(_ time: Date, _ previous: ForecastPoint?, _ next: ForecastPoint?) -> Double? {
        guard let previous, let from = previous.windDirection else { return nil }
        if previous.time == time { return from }
        guard let next, let to = next.windDirection else { return nil }
        let gap = next.time.timeIntervalSince(previous.time)
        if gap > maxInterpolationGap { return nil }
        let difference = positiveRemainder(positiveRemainder(to - from, 360) + 540, 360) - 180
        return positiveRemainder(from + difference * time.timeIntervalSince(previous.time) / gap, 360)
    }

    /// Precipitation is a total over a period, so it is spread evenly over the hours of that period instead of being
    /// interpolated.
    private static func accumulate(_ overlapping: [ForecastPoint], time: Date) -> Double? {
        var total = 0.0
        var covered: TimeInterval = 0
        let hourEnd = time.addingTimeInterval(secondsPerHour)
        for point in overlapping {
            guard let amount = point.precipitation else { continue }
            let end = precipitationEnd(point)
            let overlap = min(end, hourEnd).timeIntervalSince(max(point.time, time))
            total += amount * overlap / end.timeIntervalSince(point.time)
            covered += overlap
        }
        return covered * 2 >= secondsPerHour ? total : nil
    }

    private static func longStep(_ point: ForecastPoint) -> PrecipitationStep? {
        if let step = point.precipitationStep { return step }
        guard let amount = point.precipitation, point.precipitationHours > 1 else { return nil }
        return PrecipitationStep(start: point.time, hours: point.precipitationHours, total: amount)
    }

    private static func precipitationEnd(_ point: ForecastPoint) -> Date {
        point.time.addingTimeInterval(Double(max(1, point.precipitationHours)) * secondsPerHour)
    }

    /// Points whose precipitation period includes a part of the hour starting at `time`.
    /// Periods don't overlap each other, so there are at most two of them.
    private static func overlappingPoints(_ points: [ForecastPoint], cursor: Int, time: Date) -> [ForecastPoint] {
        var result: [ForecastPoint] = []
        if cursor >= 0, precipitationEnd(points[cursor]) > time {
            result.append(points[cursor])
        }
        if cursor + 1 < points.count, points[cursor + 1].time < time.addingTimeInterval(secondsPerHour) {
            result.append(points[cursor + 1])
        }
        return result
    }
}

/// Like Kotlin's `mod` for a positive divisor: the result is never negative.
func positiveRemainder(_ value: Double, _ divisor: Double) -> Double {
    let remainder = value.truncatingRemainder(dividingBy: divisor)
    return remainder < 0 ? remainder + divisor : remainder
}
