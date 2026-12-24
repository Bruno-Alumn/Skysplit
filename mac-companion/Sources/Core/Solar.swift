// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Astronomical solar cycle for one local calendar day, calculated offline with zero network calls.
struct SolarDay: Equatable, Sendable {
    let dayStart: Date
    let dayEnd: Date
    let reference: Date
    let sunrise: Date?
    let solarNoon: Date?
    let sunset: Date?
    let daylightMinutes: Int
    let remainingDaylightMinutes: Int
    let minutesUntilSunrise: Int?
    let currentElevation: Double
    let maxElevation: Double
    let isPolarDay: Bool
    let isPolarNight: Bool

    var isDaylight: Bool {
        currentElevation > Solar.daylightHorizonDegrees
    }

    /// Fractional position across the local calendar day in `[0, 1]`.
    var dayFraction: Double {
        let span = max(dayEnd.timeIntervalSince(dayStart), 1)
        return min(max(reference.timeIntervalSince(dayStart) / span, 0), 1)
    }
}

/// Position of the sun, good to a fraction of a degree. Enough to tell day from night, compute sunrise/noon/sunset,
/// and provide physical atmospheric fallbacks without another network request.
enum Solar {
    /// Upper limb of the sun above the horizon including atmospheric refraction, in degrees.
    static let daylightHorizonDegrees: Double = -0.833

    /// Angle of the sun above the horizon, in degrees.
    static func elevation(at date: Date, latitude: Double, longitude: Double) -> Double {
        let radians = Double.pi / 180
        // Days since 1 January 2000 at noon UTC.
        let days = date.timeIntervalSince1970 / 86_400 - 10_957.5

        let meanLongitude = positiveRemainder(280.460 + 0.9856474 * days, 360)
        let meanAnomaly = positiveRemainder(357.528 + 0.9856003 * days, 360) * radians
        let eclipticLongitude = (meanLongitude + 1.915 * sin(meanAnomaly) + 0.020 * sin(2 * meanAnomaly)) * radians
        let obliquity = (23.439 - 0.0000004 * days) * radians

        let rightAscension = atan2(cos(obliquity) * sin(eclipticLongitude), cos(eclipticLongitude))
        let declination = asin(sin(obliquity) * sin(eclipticLongitude))

        let siderealHours = positiveRemainder(18.697374558 + 24.06570982441908 * days, 24)
        let hourAngle = siderealHours * 15 * radians + longitude * radians - rightAscension

        let phi = latitude * radians
        let sinElev = min(max(sin(phi) * sin(declination) + cos(phi) * cos(declination) * cos(hourAngle), -1), 1)
        return asin(sinElev) / radians
    }

    /// The sun is up when its upper edge is above the horizon, refraction included.
    static func isDaylight(at date: Date, latitude: Double, longitude: Double) -> Bool {
        elevation(at: date, latitude: latitude, longitude: longitude) > daylightHorizonDegrees
    }

    /// Computes sunrise, solar noon, sunset, total daylight, and remaining daylight for the local day of `reference`.
    static func day(
        at reference: Date,
        latitude: Double,
        longitude: Double,
        timeZone: TimeZone
    ) -> SolarDay {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let dayStart = calendar.startOfDay(for: reference)
        let dayEnd = calendar.date(byAdding: .day, value: 1, to: dayStart) ?? dayStart.addingTimeInterval(86_400)
        let daySpan = max(dayEnd.timeIntervalSince(dayStart), 60)

        let step: TimeInterval = 15 * 60
        let steps = max(Int(ceil(daySpan / step)), 4)

        var sunrise: Date?
        var sunset: Date?
        var bestPeakTime = dayStart
        var bestPeakElevation = -Double.infinity
        var allAbove = true
        var allBelow = true

        var prevTime = dayStart
        var prevElevation = elevation(at: prevTime, latitude: latitude, longitude: longitude)
        if prevElevation > daylightHorizonDegrees { allBelow = false } else { allAbove = false }
        bestPeakElevation = prevElevation
        bestPeakTime = prevTime

        for i in 1...steps {
            let t = i == steps ? dayEnd : min(dayStart.addingTimeInterval(Double(i) * step), dayEnd)
            let elev = elevation(at: t, latitude: latitude, longitude: longitude)
            if elev > daylightHorizonDegrees { allBelow = false } else { allAbove = false }

            if elev > bestPeakElevation {
                bestPeakElevation = elev
                bestPeakTime = t
            }

            if sunrise == nil, prevElevation <= daylightHorizonDegrees, elev > daylightHorizonDegrees {
                sunrise = bisectCrossing(from: prevTime, to: t, rising: true, latitude: latitude, longitude: longitude)
            }
            if sunset == nil, prevElevation > daylightHorizonDegrees, elev <= daylightHorizonDegrees {
                sunset = bisectCrossing(from: prevTime, to: t, rising: false, latitude: latitude, longitude: longitude)
            }

            prevTime = t
            prevElevation = elev
        }

        // Refine solar noon with ternary search (~15 second accuracy).
        var lo = max(bestPeakTime.addingTimeInterval(-step), dayStart)
        var hi = min(bestPeakTime.addingTimeInterval(step), dayEnd)
        for _ in 0..<14 {
            let span = hi.timeIntervalSince(lo)
            let m1 = lo.addingTimeInterval(span / 3)
            let m2 = hi.addingTimeInterval(-span / 3)
            if elevation(at: m1, latitude: latitude, longitude: longitude)
                < elevation(at: m2, latitude: latitude, longitude: longitude)
            {
                lo = m1
            } else {
                hi = m2
            }
        }
        let solarNoon = lo.addingTimeInterval(hi.timeIntervalSince(lo) / 2)
        let maxElevation = elevation(at: solarNoon, latitude: latitude, longitude: longitude)
        let currentElevation = elevation(at: reference, latitude: latitude, longitude: longitude)

        let isPolarDay = allAbove
        let isPolarNight = allBelow

        let daylightSeconds: TimeInterval
        if isPolarDay {
            daylightSeconds = daySpan
        } else if isPolarNight {
            daylightSeconds = 0
        } else if let sunrise, let sunset, sunset >= sunrise {
            daylightSeconds = sunset.timeIntervalSince(sunrise)
        } else if let sunrise, sunset == nil {
            daylightSeconds = max(dayEnd.timeIntervalSince(sunrise), 0)
        } else if sunrise == nil, let sunset {
            daylightSeconds = max(sunset.timeIntervalSince(dayStart), 0)
        } else if let sunrise, let sunset {
            daylightSeconds = max(sunset.timeIntervalSince(dayStart), 0) + max(dayEnd.timeIntervalSince(sunrise), 0)
        } else {
            daylightSeconds = 0
        }

        let remainingSeconds: TimeInterval
        if isPolarDay {
            remainingSeconds = min(max(dayEnd.timeIntervalSince(reference), 0), daySpan)
        } else if isPolarNight {
            remainingSeconds = 0
        } else if let sunrise, let sunset, sunset >= sunrise {
            remainingSeconds = (reference >= sunrise && reference <= sunset) ? sunset.timeIntervalSince(reference) : 0
        } else if currentElevation > daylightHorizonDegrees, let sunset, sunset > reference {
            remainingSeconds = sunset.timeIntervalSince(reference)
        } else if currentElevation > daylightHorizonDegrees {
            remainingSeconds = max(dayEnd.timeIntervalSince(reference), 0)
        } else {
            remainingSeconds = 0
        }

        let minutesUntilSunrise: Int?
        if currentElevation <= daylightHorizonDegrees, !isPolarNight, let sunrise, reference < sunrise {
            minutesUntilSunrise = max(Int((sunrise.timeIntervalSince(reference) / 60).rounded()), 1)
        } else {
            minutesUntilSunrise = nil
        }

        return SolarDay(
            dayStart: dayStart,
            dayEnd: dayEnd,
            reference: reference,
            sunrise: (isPolarDay || isPolarNight) ? nil : sunrise,
            solarNoon: solarNoon,
            sunset: (isPolarDay || isPolarNight) ? nil : sunset,
            daylightMinutes: max(Int((daylightSeconds / 60).rounded()), 0),
            remainingDaylightMinutes: max(Int((remainingSeconds / 60).rounded()), 0),
            minutesUntilSunrise: minutesUntilSunrise,
            currentElevation: currentElevation,
            maxElevation: maxElevation,
            isPolarDay: isPolarDay,
            isPolarNight: isPolarNight
        )
    }

    /// Samples `count` solar elevation angles evenly across `[start, end]` for Canvas rendering.
    static func elevationCurve(
        start: Date,
        end: Date,
        latitude: Double,
        longitude: Double,
        count: Int = 49
    ) -> [Double] {
        let samples = max(count, 2)
        let span = max(end.timeIntervalSince(start), 1)
        return (0..<samples).map { i in
            let t = start.addingTimeInterval(span * Double(i) / Double(samples - 1))
            return elevation(at: t, latitude: latitude, longitude: longitude)
        }
    }

    /// Magnus-Tetens dew point approximation (°C) from air temperature (°C) and relative humidity (%).
    static func dewPoint(temperature: Double, humidity: Double) -> Double? {
        guard temperature.isFinite, humidity.isFinite else { return nil }
        let rh = min(max(humidity, 1), 100)
        let a = 17.625
        let b = 243.04
        let gamma = log(rh / 100) + (a * temperature) / (b + temperature)
        let denom = a - gamma
        guard denom != 0 else { return nil }
        return (b * gamma) / denom
    }

    /// Fallback clear-sky + Kasten-Czeplak cloud-attenuated UV index used only when no enabled model supplies UV.
    static func estimateUVIndex(elevation: Double, cloudCover: Double?) -> Double {
        guard elevation.isFinite, elevation > 0 else { return 0 }
        let sinElev = min(max(sin(elevation * .pi / 180), 0), 1)
        let clearSky = 12.5 * pow(sinElev, 1.3)
        let cloudFraction = min(max(cloudCover ?? 0, 0), 100) / 100
        let cloudFactor = 1 - 0.75 * pow(cloudFraction, 3.4)
        return min(max(clearSky * cloudFactor, 0), 14)
    }

    private static func bisectCrossing(
        from start: Date,
        to end: Date,
        rising: Bool,
        latitude: Double,
        longitude: Double
    ) -> Date {
        var lo = start
        var hi = end
        for _ in 0..<12 {
            let mid = lo.addingTimeInterval(hi.timeIntervalSince(lo) / 2)
            let above = elevation(at: mid, latitude: latitude, longitude: longitude) > daylightHorizonDegrees
            if rising {
                if above { hi = mid } else { lo = mid }
            } else {
                if above { lo = mid } else { hi = mid }
            }
        }
        return lo.addingTimeInterval(hi.timeIntervalSince(lo) / 2)
    }
}
