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
        // Step via midday before taking startOfDay so midnight-DST spring-forward zones (e.g. America/Santiago)
        // never shift `dayEnd` by +1h.
        let middayAnchor = dayStart.addingTimeInterval(12 * 3600)
        let nextDayStart = calendar.date(byAdding: .day, value: 1, to: middayAnchor).map { calendar.startOfDay(for: $0) }
        let dayEnd: Date = {
            if let nextDayStart, nextDayStart > dayStart { return nextDayStart }
            return calendar.date(byAdding: .day, value: 1, to: dayStart) ?? dayStart.addingTimeInterval(86_400)
        }()
        let daySpan = max(dayEnd.timeIntervalSince(dayStart), 60)

        let safeLat = latitude.isFinite ? min(max(latitude, -90), 90) : 0
        let safeLon = longitude.isFinite ? longitude : 0

        let step: TimeInterval = 15 * 60
        let steps = max(Int(ceil(daySpan / step)), 4)

        var rises: [Date] = []
        var sets: [Date] = []
        var blueRises: [Date] = []
        var blueSets: [Date] = []
        var goldenRises: [Date] = []
        var goldenSets: [Date] = []

        var prevTime = dayStart
        var prevElevation = elevation(at: prevTime, latitude: safeLat, longitude: safeLon)
        var bestPeakTime = prevTime
        var bestPeakElevation = prevElevation
        var bestMinTime = prevTime
        var bestMinElevation = prevElevation
        var allAbove = prevElevation > daylightHorizonDegrees
        var allBelow = prevElevation <= daylightHorizonDegrees

        for i in 1...steps {
            let t = i == steps ? dayEnd : min(dayStart.addingTimeInterval(Double(i) * step), dayEnd)
            let elev = elevation(at: t, latitude: safeLat, longitude: safeLon)
            if elev > daylightHorizonDegrees { allBelow = false } else { allAbove = false }

            if elev > bestPeakElevation {
                bestPeakElevation = elev
                bestPeakTime = t
            }
            if elev < bestMinElevation {
                bestMinElevation = elev
                bestMinTime = t
            }

            if prevElevation <= civilTwilightDegrees, elev > civilTwilightDegrees {
                blueRises.append(bisectCrossing(from: prevTime, to: t, threshold: civilTwilightDegrees, rising: true, latitude: safeLat, longitude: safeLon))
            }
            if prevElevation <= daylightHorizonDegrees, elev > daylightHorizonDegrees {
                rises.append(bisectCrossing(from: prevTime, to: t, threshold: daylightHorizonDegrees, rising: true, latitude: safeLat, longitude: safeLon))
            }
            if prevElevation <= goldenHourTopDegrees, elev > goldenHourTopDegrees {
                goldenRises.append(bisectCrossing(from: prevTime, to: t, threshold: goldenHourTopDegrees, rising: true, latitude: safeLat, longitude: safeLon))
            }
            if prevElevation > goldenHourTopDegrees, elev <= goldenHourTopDegrees {
                goldenSets.append(bisectCrossing(from: prevTime, to: t, threshold: goldenHourTopDegrees, rising: false, latitude: safeLat, longitude: safeLon))
            }
            if prevElevation > daylightHorizonDegrees, elev <= daylightHorizonDegrees {
                sets.append(bisectCrossing(from: prevTime, to: t, threshold: daylightHorizonDegrees, rising: false, latitude: safeLat, longitude: safeLon))
            }
            if prevElevation > civilTwilightDegrees, elev <= civilTwilightDegrees {
                blueSets.append(bisectCrossing(from: prevTime, to: t, threshold: civilTwilightDegrees, rising: false, latitude: safeLat, longitude: safeLon))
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
            if elevation(at: m1, latitude: safeLat, longitude: safeLon)
                < elevation(at: m2, latitude: safeLat, longitude: safeLon)
            {
                lo = m1
            } else {
                hi = m2
            }
        }
        let solarNoon = lo.addingTimeInterval(hi.timeIntervalSince(lo) / 2)
        let maxElevation = elevation(at: solarNoon, latitude: safeLat, longitude: safeLon)

        // Refine minimum elevation (solar midnight) to catch brief sub-15-minute dips below horizon near polar day.
        var minLo = max(bestMinTime.addingTimeInterval(-step), dayStart)
        var minHi = min(bestMinTime.addingTimeInterval(step), dayEnd)
        for _ in 0..<14 {
            let span = minHi.timeIntervalSince(minLo)
            let m1 = minLo.addingTimeInterval(span / 3)
            let m2 = minHi.addingTimeInterval(-span / 3)
            if elevation(at: m1, latitude: safeLat, longitude: safeLon)
                > elevation(at: m2, latitude: safeLat, longitude: safeLon)
            {
                minLo = m1
            } else {
                minHi = m2
            }
        }
        let solarMidnight = minLo.addingTimeInterval(minHi.timeIntervalSince(minLo) / 2)
        let minElevation = elevation(at: solarMidnight, latitude: safeLat, longitude: safeLon)
        let currentElevation = elevation(at: reference, latitude: safeLat, longitude: safeLon)

        var isPolarDay = allAbove && minElevation > daylightHorizonDegrees && rises.isEmpty && sets.isEmpty
        var isPolarNight = allBelow && maxElevation <= daylightHorizonDegrees && rises.isEmpty && sets.isEmpty

        // Bisect brief sub-15-minute grazing above or below the horizon so polar transitions never drop daylight.
        if allBelow && maxElevation > daylightHorizonDegrees {
            isPolarNight = false
            let riseStart = max(solarNoon.addingTimeInterval(-step), dayStart)
            let setEnd = min(solarNoon.addingTimeInterval(step), dayEnd)
            if elevation(at: riseStart, latitude: safeLat, longitude: safeLon) <= daylightHorizonDegrees {
                rises.append(bisectCrossing(from: riseStart, to: solarNoon, threshold: daylightHorizonDegrees, rising: true, latitude: safeLat, longitude: safeLon))
            }
            if elevation(at: setEnd, latitude: safeLat, longitude: safeLon) <= daylightHorizonDegrees {
                sets.append(bisectCrossing(from: solarNoon, to: setEnd, threshold: daylightHorizonDegrees, rising: false, latitude: safeLat, longitude: safeLon))
            }
        } else if allAbove && minElevation <= daylightHorizonDegrees {
            isPolarDay = false
            let setStart = max(solarMidnight.addingTimeInterval(-step), dayStart)
            let riseEnd = min(solarMidnight.addingTimeInterval(step), dayEnd)
            if elevation(at: setStart, latitude: safeLat, longitude: safeLon) > daylightHorizonDegrees {
                sets.append(bisectCrossing(from: setStart, to: solarMidnight, threshold: daylightHorizonDegrees, rising: false, latitude: safeLat, longitude: safeLon))
            }
            if elevation(at: riseEnd, latitude: safeLat, longitude: safeLon) > daylightHorizonDegrees {
                rises.append(bisectCrossing(from: solarMidnight, to: riseEnd, threshold: daylightHorizonDegrees, rising: true, latitude: safeLat, longitude: safeLon))
            }
        }

        // Canonical sunrise/sunset ordered around solar noon.
        let sunrise = rises.last(where: { $0 <= solarNoon }) ?? rises.first
        let sunset = sets.first(where: { $0 >= solarNoon }) ?? sets.last

        // Twilight crossings ordered around solar noon; clear physically impossible crossings on polar days/nights.
        let morningBlueStart: Date? = isPolarDay
            ? nil
            : (blueRises.last(where: { $0 <= solarNoon }) ?? blueRises.first)
        let eveningBlueEnd: Date? = isPolarDay
            ? nil
            : (blueSets.first(where: { $0 >= solarNoon }) ?? blueSets.last)
        let morningGoldenEnd: Date? = isPolarNight
            ? nil
            : (goldenRises.last(where: { $0 <= solarNoon }) ?? goldenRises.first)
        let eveningGoldenStart: Date? = isPolarNight
            ? nil
            : (goldenSets.first(where: { $0 >= solarNoon }) ?? goldenSets.last)

        // Exact sunlit intervals across `[dayStart, dayEnd]` (handles midnight-crossing days accurately).
        var events: [(time: Date, isRise: Bool)] = rises.map { ($0, true) } + sets.map { ($0, false) }
        events.sort { $0.time < $1.time }
        var sunlitIntervals: [(start: Date, end: Date)] = []
        if isPolarDay {
            sunlitIntervals = [(dayStart, dayEnd)]
        } else if !isPolarNight {
            var isUp = elevation(at: dayStart, latitude: safeLat, longitude: safeLon) > daylightHorizonDegrees
            var segStart = dayStart
            for event in events {
                if event.isRise && !isUp {
                    segStart = event.time
                    isUp = true
                } else if !event.isRise && isUp {
                    if event.time > segStart {
                        sunlitIntervals.append((segStart, event.time))
                    }
                    isUp = false
                }
            }
            if isUp && dayEnd > segStart {
                sunlitIntervals.append((segStart, dayEnd))
            }
        }

        let daylightSeconds = sunlitIntervals.reduce(0.0) { $0 + max($1.end.timeIntervalSince($1.start), 0) }
        let remainingSeconds: TimeInterval = {
            if isPolarDay {
                return min(max(dayEnd.timeIntervalSince(reference), 0), daySpan)
            }
            if isPolarNight { return 0 }
            if let active = sunlitIntervals.first(where: { reference >= $0.start && reference <= $0.end }) {
                return max(active.end.timeIntervalSince(reference), 0)
            }
            return 0
        }()

        let minutesUntilSunrise: Int?
        if currentElevation <= daylightHorizonDegrees, !isPolarNight,
           let nextRise = rises.first(where: { $0 > reference }) {
            minutesUntilSunrise = max(Int((nextRise.timeIntervalSince(reference) / 60).rounded()), 1)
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
        let ts = date.timeIntervalSince1970
        let safeTs = ts.isFinite ? ts : 0
        let radians = Double.pi / 180
        let days = safeTs / 86_400 - 10_957.5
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

    /// Maps a normalized horizontal position (`fraction` in `[0, 1]`, left-to-right on screen) across
    /// `[dayStart, dayEnd]` to the nearest valid hour index in `grid`.
    ///
    /// When `isRTL` is `true`, `fraction = 0` corresponds to `dayEnd` and `fraction = 1` corresponds to `dayStart`,
    /// matching the RTL-flipped solar arc canvas. Finite out-of-range fractions clamp to `[0, 1]`.
    /// Whenever `grid` contains hours inside `[dayStart, dayEnd)`, selection stays within that solar day so
    /// scrubbing to the right edge never teleports into the next day's arc; otherwise falls back to the nearest
    /// valid hour in `grid`.
    static func hourIndex(
        forFraction fraction: Double,
        dayStart: Date,
        dayEnd: Date,
        grid: TimeGrid,
        isRTL: Bool = false
    ) -> Int? {
        guard grid.size > 0, fraction.isFinite else { return nil }
        let span = dayEnd.timeIntervalSince(dayStart)
        guard span.isFinite, span > 0 else { return nil }

        let clamped = min(max(fraction, 0), 1)
        let timeFraction = isRTL ? (1.0 - clamped) : clamped
        let target = dayStart.addingTimeInterval(span * timeFraction)

        var bestInDay: Int?
        var bestInDayDistance = Double.infinity
        var bestAny = 0
        var bestAnyDistance = Double.infinity

        for i in grid.indices {
            let t = grid.time(at: i)
            let dist = abs(t.timeIntervalSince(target))
            if dist < bestAnyDistance {
                bestAnyDistance = dist
                bestAny = i
            }
            if t >= dayStart && t < dayEnd {
                if dist < bestInDayDistance {
                    bestInDayDistance = dist
                    bestInDay = i
                }
            }
        }
        return bestInDay ?? bestAny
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
        let clampedElev = min(elevation, 90)
        let sinElev = min(max(sin(clampedElev * .pi / 180), 0), 1)
        let clearSky = 12.5 * pow(sinElev, 1.3)
        let safeCloud = cloudCover.flatMap { $0.isFinite ? $0 : nil } ?? 0
        let cloudFraction = min(max(safeCloud, 0), 100) / 100
        let cloudFactor = 1 - 0.75 * pow(cloudFraction, 3.4)
        let uv = clearSky * cloudFactor
        return uv.isFinite ? min(max(uv, 0), 14) : 0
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
