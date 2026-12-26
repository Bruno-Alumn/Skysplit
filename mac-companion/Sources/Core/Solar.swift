// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Active photographic twilight or golden-hour light phase.
enum SolarLightPhase: String, Equatable, Sendable {
    case blueHour
    case goldenHour

    var label: String {
        switch self {
        case .blueHour: return "Blue hour"
        case .goldenHour: return "Golden hour"
        }
    }
}

/// Canonical 8-phase lunar cycle matching Android's `MoonPhaseKind`.
enum MoonPhaseKind: String, Equatable, Sendable {
    case newMoon
    case waxingCrescent
    case firstQuarter
    case waxingGibbous
    case fullMoon
    case waningGibbous
    case lastQuarter
    case waningCrescent

    var label: String {
        switch self {
        case .newMoon: return "New moon"
        case .waxingCrescent: return "Waxing crescent"
        case .firstQuarter: return "First quarter"
        case .waxingGibbous: return "Waxing gibbous"
        case .fullMoon: return "Full moon"
        case .waningGibbous: return "Waning gibbous"
        case .lastQuarter: return "Last quarter"
        case .waningCrescent: return "Waning crescent"
        }
    }
}

/// Offline astronomical Moon phase & illumination computed with zero network calls.
struct MoonPhase: Equatable, Sendable {
    /// Synodic phase fraction in `[0, 1)` (0 = New, 0.25 = First Quarter, 0.5 = Full, 0.75 = Last Quarter).
    let phaseFraction: Double
    /// Illuminated fraction of the lunar disc in `[0, 1]`.
    let illumination: Double
    /// Rounded illumination percentage `0...100`.
    let illuminationPct: Int
    /// Lunar age in synodic days `0...29.53`.
    let ageDays: Double
    let kind: MoonPhaseKind

    var isWaxing: Bool { phaseFraction < 0.5 }
}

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
    var morningBlueStart: Date? = nil
    var morningGoldenEnd: Date? = nil
    var eveningGoldenStart: Date? = nil
    var eveningBlueEnd: Date? = nil

    var isDaylight: Bool {
        currentElevation > Solar.daylightHorizonDegrees
    }

    var activeLightPhase: SolarLightPhase? {
        if currentElevation >= Solar.civilTwilightDegrees && currentElevation <= Solar.daylightHorizonDegrees {
            return .blueHour
        }
        if currentElevation > Solar.daylightHorizonDegrees && currentElevation <= Solar.goldenHourTopDegrees {
            return .goldenHour
        }
        return nil
    }

    var morningGoldenRange: (start: Date, end: Date)? {
        guard let sunrise, let morningGoldenEnd, morningGoldenEnd > sunrise else { return nil }
        return (sunrise, morningGoldenEnd)
    }

    var eveningGoldenRange: (start: Date, end: Date)? {
        guard let eveningGoldenStart, let sunset, sunset > eveningGoldenStart else { return nil }
        return (eveningGoldenStart, sunset)
    }

    var morningBlueRange: (start: Date, end: Date)? {
        guard let morningBlueStart, let sunrise, sunrise > morningBlueStart else { return nil }
        return (morningBlueStart, sunrise)
    }

    var eveningBlueRange: (start: Date, end: Date)? {
        guard let sunset, let eveningBlueEnd, eveningBlueEnd > sunset else { return nil }
        return (sunset, eveningBlueEnd)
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
    /// Civil twilight lower bound (Blue Hour runs between -6.0° and -0.833°).
    static let civilTwilightDegrees: Double = -6.0
    /// Photographic Golden Hour upper bound (Golden Hour runs between -0.833° and +6.0°).
    static let goldenHourTopDegrees: Double = 6.0
    /// Mean synodic lunar month in days.
    static let synodicMonthDays: Double = 29.530588853

    /// Angle of the sun above the horizon, in degrees.
    static func elevation(at date: Date, latitude: Double, longitude: Double) -> Double {
        let timestamp = date.timeIntervalSince1970
        guard timestamp.isFinite, latitude.isFinite, longitude.isFinite else { return 0 }
        let clampedLat = min(max(latitude, -90), 90)
        let radians = Double.pi / 180
        // Days since 1 January 2000 at noon UTC.
        let days = timestamp / 86_400 - 10_957.5

        let meanLongitude = positiveRemainder(280.460 + 0.9856474 * days, 360)
        let meanAnomaly = positiveRemainder(357.528 + 0.9856003 * days, 360) * radians
        let eclipticLongitude = (meanLongitude + 1.915 * sin(meanAnomaly) + 0.020 * sin(2 * meanAnomaly)) * radians
        let obliquity = (23.439 - 0.0000004 * days) * radians

        let rightAscension = atan2(cos(obliquity) * sin(eclipticLongitude), cos(eclipticLongitude))
        let sinDecl = min(max(sin(obliquity) * sin(eclipticLongitude), -1), 1)
        let declination = asin(sinDecl)

        let siderealHours = positiveRemainder(18.697374558 + 24.06570982441908 * days, 24)
        let hourAngle = siderealHours * 15 * radians + longitude * radians - rightAscension

        let phi = clampedLat * radians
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
        var morningBlueStart: Date?
        var morningGoldenEnd: Date?
        var eveningGoldenStart: Date?
        var eveningBlueEnd: Date?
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

            if morningBlueStart == nil, prevElevation <= civilTwilightDegrees, elev > civilTwilightDegrees {
                morningBlueStart = bisectCrossing(from: prevTime, to: t, threshold: civilTwilightDegrees, rising: true, latitude: latitude, longitude: longitude)
            }
            if sunrise == nil, prevElevation <= daylightHorizonDegrees, elev > daylightHorizonDegrees {
                sunrise = bisectCrossing(from: prevTime, to: t, threshold: daylightHorizonDegrees, rising: true, latitude: latitude, longitude: longitude)
            }
            if morningGoldenEnd == nil, prevElevation <= goldenHourTopDegrees, elev > goldenHourTopDegrees {
                morningGoldenEnd = bisectCrossing(from: prevTime, to: t, threshold: goldenHourTopDegrees, rising: true, latitude: latitude, longitude: longitude)
            }
            if eveningGoldenStart == nil, prevElevation > goldenHourTopDegrees, elev <= goldenHourTopDegrees {
                eveningGoldenStart = bisectCrossing(from: prevTime, to: t, threshold: goldenHourTopDegrees, rising: false, latitude: latitude, longitude: longitude)
            }
            if sunset == nil, prevElevation > daylightHorizonDegrees, elev <= daylightHorizonDegrees {
                sunset = bisectCrossing(from: prevTime, to: t, threshold: daylightHorizonDegrees, rising: false, latitude: latitude, longitude: longitude)
            }
            if eveningBlueEnd == nil, prevElevation > civilTwilightDegrees, elev <= civilTwilightDegrees {
                eveningBlueEnd = bisectCrossing(from: prevTime, to: t, threshold: civilTwilightDegrees, rising: false, latitude: latitude, longitude: longitude)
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

        // Cross-check coarse sweep against refined peak so brief high-latitude horizon peeks aren't misclassified.
        let isPolarDay = allAbove && sunrise == nil && sunset == nil
        let isPolarNight = allBelow && maxElevation <= daylightHorizonDegrees && sunrise == nil && sunset == nil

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
            isPolarNight: isPolarNight,
            morningBlueStart: morningBlueStart,
            morningGoldenEnd: morningGoldenEnd,
            eveningGoldenStart: eveningGoldenStart,
            eveningBlueEnd: eveningBlueEnd
        )
    }

    /// Offline astronomical Moon phase & illumination (Meeus Ch. 48 principal terms, identical to Android).
    static func moonPhase(at date: Date) -> MoonPhase {
        let radians = Double.pi / 180
        let days = date.timeIntervalSince1970 / 86_400 - 10_957.5
        let meanElongDeg = positiveRemainder(297.8502 + 12.19074912 * days, 360)
        let sunAnomalyRad = positiveRemainder(357.5291 + 0.98560028 * days, 360) * radians
        let moonAnomalyRad = positiveRemainder(134.9634 + 13.06499295 * days, 360) * radians
        let elongRad = meanElongDeg * radians

        let trueElongDeg = positiveRemainder(
            meanElongDeg
                + 6.289 * sin(moonAnomalyRad)
                - 2.100 * sin(sunAnomalyRad)
                + 1.274 * sin(2 * elongRad - moonAnomalyRad)
                + 0.658 * sin(2 * elongRad)
                + 0.214 * sin(2 * moonAnomalyRad)
                + 0.110 * sin(elongRad),
            360
        )

        let phaseFraction = min(max(trueElongDeg / 360.0, 0), 0.999999)
        let illumination = min(max((1.0 - cos(trueElongDeg * radians)) * 0.5, 0), 1)
        let illuminationPct = min(max(Int((illumination * 100.0).rounded()), 0), 100)
        let ageDays = phaseFraction * synodicMonthDays

        let kind: MoonPhaseKind
        if phaseFraction < 0.03 || phaseFraction >= 0.97 {
            kind = .newMoon
        } else if phaseFraction < 0.22 {
            kind = .waxingCrescent
        } else if phaseFraction < 0.28 {
            kind = .firstQuarter
        } else if phaseFraction < 0.47 {
            kind = .waxingGibbous
        } else if phaseFraction < 0.53 {
            kind = .fullMoon
        } else if phaseFraction < 0.72 {
            kind = .waningGibbous
        } else if phaseFraction < 0.78 {
            kind = .lastQuarter
        } else {
            kind = .waningCrescent
        }

        return MoonPhase(
            phaseFraction: phaseFraction,
            illumination: illumination,
            illuminationPct: illuminationPct,
            ageDays: ageDays,
            kind: kind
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
        guard abs(b + temperature) > 1e-6 else { return nil }
        let gamma = log(rh / 100) + (a * temperature) / (b + temperature)
        let denom = a - gamma
        guard denom.isFinite, abs(denom) > 1e-9 else { return nil }
        let result = (b * gamma) / denom
        return result.isFinite ? result : nil
    }

    /// Fallback clear-sky + Kasten-Czeplak cloud-attenuated UV index used only when no enabled model supplies UV.
    static func estimateUVIndex(elevation: Double, cloudCover: Double?) -> Double {
        guard elevation.isFinite, elevation > 0 else { return 0 }
        let sinElev = min(max(sin(elevation * .pi / 180), 0), 1)
        let clearSky = 12.5 * pow(sinElev, 1.3)
        let safeCloud = cloudCover.flatMap { $0.isFinite ? $0 : nil } ?? 0
        let cloudFraction = min(max(safeCloud, 0), 100) / 100
        let cloudFactor = 1 - 0.75 * pow(cloudFraction, 3.4)
        return min(max(clearSky * cloudFactor, 0), 14)
    }

    private static func bisectCrossing(
        from start: Date,
        to end: Date,
        threshold: Double,
        rising: Bool,
        latitude: Double,
        longitude: Double
    ) -> Date {
        var lo = start
        var hi = end
        for _ in 0..<12 {
            let mid = lo.addingTimeInterval(hi.timeIntervalSince(lo) / 2)
            let above = elevation(at: mid, latitude: latitude, longitude: longitude) > threshold
            if rising {
                if above { hi = mid } else { lo = mid }
            } else {
                if above { lo = mid } else { hi = mid }
            }
        }
        return lo.addingTimeInterval(hi.timeIntervalSince(lo) / 2)
    }
}
