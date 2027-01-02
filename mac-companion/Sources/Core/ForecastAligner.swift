// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Aligns forecasts that have different steps on the same hours, so that they can be compared.
enum ForecastAligner {
    /// Beyond that, we would be making up data.
    private static let maxInterpolationGap: TimeInterval = 6 * secondsPerHour
    /// Hard cap on multi-hour precipitation step spans (parity with Android `ForecastAligner.MAX_PRECIP_STEP_HOURS`).
    static let maxPrecipitationStepHours = 24

    /// - Returns: one entry per hour of the grid. Hours for which the model has no data are nil.
    static func align(_ forecast: ModelForecast, to grid: TimeGrid) -> [HourlySample?] {
        let rawPoints = forecast.points
        guard !rawPoints.isEmpty, grid.size > 0 else { return Array(repeating: nil, count: grid.size) }
        let sorted = isSorted(rawPoints) ? rawPoints : rawPoints.sorted { $0.time < $1.time }
        let points = deduplicated(sorted)

        // Index of the last point starting at or before the current hour, plus the last point carrying precip/prob.
        var cursor = -1
        var lastPrecipCursor = -1
        return grid.indices.map { index in
            let time = grid.time(at: index)
            while cursor + 1 < points.count, points[cursor + 1].time <= time {
                cursor += 1
                if points[cursor].precipitation != nil || points[cursor].precipitationProbability != nil {
                    lastPrecipCursor = cursor
                }
            }

            let previous = cursor >= 0 ? points[cursor] : nil
            let next = cursor + 1 < points.count ? points[cursor + 1] : nil
            let overlapping = overlappingPoints(points, cursor: cursor, lastPrecipCursor: lastPrecipCursor, time: time)
            let precip = accumulate(overlapping, time: time)
            let sample = HourlySample(
                temperature: interpolate(time, previous, next, \.temperature, sanitize: { (-100.0...70.0).contains($0) ? $0 : nil }),
                apparentTemperature: interpolate(time, previous, next, \.apparentTemperature, sanitize: { (-120.0...80.0).contains($0) ? $0 : nil }),
                dewPoint: interpolate(time, previous, next, \.dewPoint, sanitize: { (-120.0...70.0).contains($0) ? $0 : nil }),
                humidity: interpolate(time, previous, next, \.humidity, sanitize: { $0 >= -1e-6 ? min(max($0, 0), 100) : nil }),
                surfacePressure: interpolate(time, previous, next, \.surfacePressure, sanitize: { (800.0...1100.0).contains($0) ? $0 : nil }),
                uvIndex: interpolate(time, previous, next, \.uvIndex, sanitize: { ($0 >= -1e-6 && $0 <= 30.0) ? max($0, 0) : nil }),
                windSpeed: interpolate(time, previous, next, \.windSpeed, sanitize: { ($0 >= -1e-6 && $0 <= 150.0) ? max($0, 0) : nil }),
                windGusts: interpolate(time, previous, next, \.windGusts, sanitize: { ($0 >= -1e-6 && $0 <= 150.0) ? max($0, 0) : nil }),
                windDirection: interpolateDirection(time, previous, next),
                precipitation: precip,
                precipitationProbability: overlapping.compactMap { entry in
                    guard let prob = entry.point.precipitationProbability, prob.isFinite, prob >= -1e-6 else { return nil }
                    return min(max(prob, 0), 100)
                }.max(),
                cloudCover: interpolate(time, previous, next, \.cloudCover, sanitize: { $0 >= -1e-6 ? min(max($0, 0), 100) : nil }),
                weatherCode: resolveWeatherCode(time, previous, next),
                precipitationStep: precip != nil
                    ? overlapping.compactMap { longStep($0.point) }.max { $0.total < $1.total }
                    : nil
            )
            return sample.isEmpty ? nil : sample
        }
    }

    private static func isSorted(_ points: [ForecastPoint]) -> Bool {
        guard points.count > 1 else { return true }
        for i in 1..<points.count where points[i].time < points[i - 1].time {
            return false
        }
        return true
    }

    /// Merges adjacent points sharing an identical timestamp so complementary non-nil fields are preserved
    /// and `overlappingPoints` never double-counts duplicate periods.
    private static func deduplicated(_ sorted: [ForecastPoint]) -> [ForecastPoint] {
        guard sorted.count > 1 else { return sorted }
        var hasDuplicate = false
        for i in 1..<sorted.count where sorted[i].time == sorted[i - 1].time {
            hasDuplicate = true
            break
        }
        guard hasDuplicate else { return sorted }
        var result: [ForecastPoint] = []
        result.reserveCapacity(sorted.count)
        for point in sorted {
            if let last = result.last, last.time == point.time {
                result[result.count - 1] = ForecastPoint(
                    time: point.time,
                    temperature: point.temperature ?? last.temperature,
                    apparentTemperature: point.apparentTemperature ?? last.apparentTemperature,
                    dewPoint: point.dewPoint ?? last.dewPoint,
                    humidity: point.humidity ?? last.humidity,
                    surfacePressure: point.surfacePressure ?? last.surfacePressure,
                    uvIndex: point.uvIndex ?? last.uvIndex,
                    windSpeed: point.windSpeed ?? last.windSpeed,
                    windGusts: point.windGusts ?? last.windGusts,
                    windDirection: point.windDirection ?? last.windDirection,
                    precipitation: point.precipitation ?? last.precipitation,
                    precipitationHours: point.precipitation != nil ? point.precipitationHours : last.precipitationHours,
                    precipitationProbability: point.precipitationProbability ?? last.precipitationProbability,
                    cloudCover: point.cloudCover ?? last.cloudCover,
                    weatherCode: point.weatherCode ?? last.weatherCode,
                    precipitationStep: point.precipitationStep ?? last.precipitationStep
                )
            } else {
                result.append(point)
            }
        }
        return result
    }

    private static func interpolate(
        _ time: Date,
        _ previous: ForecastPoint?,
        _ next: ForecastPoint?,
        _ value: KeyPath<ForecastPoint, Double?>,
        sanitize: (Double) -> Double?
    ) -> Double? {
        guard let previous, let rawFrom = previous[keyPath: value], rawFrom.isFinite,
              let from = sanitize(rawFrom) else { return nil }
        if previous.time == time { return from }
        guard let next, let rawTo = next[keyPath: value], rawTo.isFinite,
              let to = sanitize(rawTo) else { return nil }
        let gap = next.time.timeIntervalSince(previous.time)
        guard gap > 0, gap <= maxInterpolationGap else { return nil }
        let result = from + (to - from) * time.timeIntervalSince(previous.time) / gap
        return result.isFinite ? sanitize(result) : nil
    }

    /// Takes the shortest way: halfway between 350° and 10° is 0°, not 180°.
    private static func interpolateDirection(_ time: Date, _ previous: ForecastPoint?, _ next: ForecastPoint?) -> Double? {
        guard let previous, let from = previous.windDirection, from.isFinite else { return nil }
        if previous.time == time { return positiveRemainder(from, 360) }
        guard let next, let to = next.windDirection, to.isFinite else { return nil }
        let gap = next.time.timeIntervalSince(previous.time)
        guard gap > 0, gap <= maxInterpolationGap else { return nil }
        let difference = positiveRemainder(positiveRemainder(to - from, 360) + 540, 360) - 180
        let result = positiveRemainder(from + difference * time.timeIntervalSince(previous.time) / gap, 360)
        return result.isFinite ? result : nil
    }

    /// Resolves weather code only within valid model coverage (matching Android `ForecastAligner.resolveWeatherCode`).
    private static func resolveWeatherCode(_ time: Date, _ previous: ForecastPoint?, _ next: ForecastPoint?) -> Int? {
        func validCode(_ code: Int?) -> Int? {
            guard let code, (0...99).contains(code) else { return nil }
            return code
        }
        if let previous, previous.time == time { return validCode(previous.weatherCode) }
        if let previous, let prevCode = validCode(previous.weatherCode), let next {
            let gap = next.time.timeIntervalSince(previous.time)
            if gap > 0 && gap <= maxInterpolationGap {
                let distPrev = time.timeIntervalSince(previous.time)
                let distNext = next.time.timeIntervalSince(time)
                if distNext < distPrev, let nextCode = validCode(next.weatherCode) {
                    return nextCode
                }
                return prevCode
            }
        }
        if let previous, let prevCode = validCode(previous.weatherCode) {
            let clampedHours = min(max(1, previous.precipitationHours), maxPrecipitationStepHours)
            let stepEnd = previous.time.addingTimeInterval(Double(clampedHours) * secondsPerHour)
            if time < stepEnd { return prevCode }
        }
        return nil
    }

    private struct OverlappingEntry {
        let point: ForecastPoint
        let end: Date
    }

    /// Precipitation is a total over a period, so it is spread evenly over the hours of that period instead of being
    /// interpolated.
    private static func accumulate(_ overlapping: [OverlappingEntry], time: Date) -> Double? {
        var total = 0.0
        var covered: TimeInterval = 0
        let hourEnd = time.addingTimeInterval(secondsPerHour)
        for entry in overlapping {
            guard let amount = entry.point.precipitation, amount.isFinite, amount >= 0, amount <= 1000.0 else { continue }
            let periodDuration = entry.end.timeIntervalSince(entry.point.time)
            guard periodDuration > 0 else { continue }
            let overlap = min(entry.end, hourEnd).timeIntervalSince(max(entry.point.time, time))
            guard overlap > 0 else { continue }
            total += amount * overlap / periodDuration
            covered += overlap
        }
        return (covered * 2 >= secondsPerHour && total.isFinite) ? total : nil
    }

    private static func longStep(_ point: ForecastPoint) -> PrecipitationStep? {
        if let step = point.precipitationStep {
            guard step.total.isFinite, step.total >= 0, step.total <= 1000.0 else { return nil }
            return step
        }
        let clampedHours = min(max(1, point.precipitationHours), maxPrecipitationStepHours)
        guard let amount = point.precipitation, amount.isFinite, amount >= 0, amount <= 1000.0, clampedHours > 1 else {
            return nil
        }
        return PrecipitationStep(start: point.time, hours: clampedHours, total: amount)
    }

    private static func effectivePrecipitationEnd(_ point: ForecastPoint, nextPoint: ForecastPoint?) -> Date {
        let clampedHours = min(max(1, point.precipitationHours), maxPrecipitationStepHours)
        let naturalEnd = point.time.addingTimeInterval(Double(clampedHours) * secondsPerHour)
        // Clamp pre-spread hourly points carrying step metadata so overlapping hourly points are never double-counted.
        if let nextPoint,
           nextPoint.time > point.time,
           nextPoint.time < naturalEnd,
           point.precipitationStep != nil {
            return nextPoint.time
        }
        return naturalEnd
    }

    /// Points whose precipitation period includes a part of the hour starting at `time`.
    /// Checks `lastPrecipCursor` when an intermediate non-precip point sits inside an active multi-hour step
    /// (parity with Android `ForecastAligner`).
    private static func overlappingPoints(
        _ points: [ForecastPoint],
        cursor: Int,
        lastPrecipCursor: Int,
        time: Date
    ) -> [OverlappingEntry] {
        var result: [OverlappingEntry] = []
        let hourEnd = time.addingTimeInterval(secondsPerHour)
        let primaryIdx: Int
        if cursor >= 0,
           points[cursor].precipitation == nil,
           points[cursor].precipitationProbability == nil,
           lastPrecipCursor >= 0 {
            primaryIdx = lastPrecipCursor
        } else {
            primaryIdx = cursor
        }
        let candidateIndices: [Int] = (cursor + 1 != primaryIdx) ? [primaryIdx, cursor + 1] : [primaryIdx]
        for idx in candidateIndices {
            guard idx >= 0, idx < points.count else { continue }
            let pt = points[idx]
            let nextPt = idx + 1 < points.count ? points[idx + 1] : nil
            let end = effectivePrecipitationEnd(pt, nextPoint: nextPt)
            if pt.time < hourEnd && end > time {
                result.append(OverlappingEntry(point: pt, end: end))
            }
        }
        return result
    }
}

/// Like Kotlin's `mod` for a positive divisor: the result is never negative.
func positiveRemainder(_ value: Double, _ divisor: Double) -> Double {
    guard value.isFinite, divisor.isFinite, divisor > 0 else { return 0 }
    let remainder = value.truncatingRemainder(dividingBy: divisor)
    if remainder == 0 { return 0 }
    return remainder < 0 ? remainder + divisor : remainder
}
