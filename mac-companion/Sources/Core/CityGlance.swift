// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Compact cached weather preview for a city, computed strictly from on-disk/memory cache with zero network requests.
struct CityGlance: Equatable, Sendable {
    /// Glances older than 90 minutes are subtly dimmed while remaining useful offline.
    static let staleAfter: TimeInterval = 90 * 60

    let temperature: Envelope?
    let confidence: Confidence?
    let rainOutlook: RainAgreement?
    let rainStart: Date?
    let symbolName: String
    let fetchedAt: Date

    var isRainExpected: Bool {
        guard let rainOutlook else { return false }
        return rainOutlook.rainyModels > 0 && rainOutlook.rainyModels * 2 >= rainOutlook.totalModels
    }

    func isRainNow(now: Date = Date()) -> Bool {
        guard isRainExpected, let rainStart else { return false }
        let currentHour = TimeGrid.starting(at: now, hours: 1).start
        return rainStart <= currentHour
    }

    func isStale(now: Date = Date()) -> Bool {
        let age = now.timeIntervalSince(fetchedAt)
        return age < 0 || age > Self.staleAfter
    }

    /// Compact secondary detail line for city-picker glance rows (`Rain now`, `Rain 19:00`, `4/5 rain`, `Rain · 12 h`, or `±0.6°`).
    func detailText(
        timeZone: TimeZone,
        uses24Hours: Bool,
        formatter: UnitFormatter,
        now: Date = Date()
    ) -> (text: String, isRain: Bool)? {
        if isRainExpected {
            if isRainNow(now: now) {
                return ("Rain now", true)
            }
            if let rainStart {
                let timeText = UnitFormatter.nonBreakingUnits(
                    TimeLabels(timeZone: timeZone, uses24Hours: uses24Hours).time(rainStart)
                )
                return ("Rain\u{00A0}\(timeText)", true)
            }
            if let outlook = rainOutlook, outlook.totalModels >= 2 {
                return ("\(outlook.rainyModels)/\(outlook.totalModels) rain", true)
            }
            return ("Rain · 12\u{00A0}h", true)
        }
        if let temp = temperature, temp.count >= 2 {
            return (formatter.halfSpread(temp), false)
        }
        return nil
    }

    /// Builds a `CityGlance` from already-cached forecasts aligned to the current hour at `now`.
    static func compute(
        for city: City,
        forecasts: [ModelForecast],
        now: Date = Date()
    ) -> CityGlance? {
        guard !forecasts.isEmpty else { return nil }
        let grid = TimeGrid.starting(at: now, hours: ConsensusSummary.rainOutlookHours)
        let comparison = Comparison(forecasts: forecasts, grid: grid)
        let isDaylight = Solar.isDaylight(at: now, latitude: city.latitude, longitude: city.longitude)
        let summary = ConsensusSummary(comparison: comparison, isDaylight: isDaylight)
        guard summary.temperature != nil || summary.rainOutlook != nil else { return nil }
        let latestFetch = forecasts.map(\.fetchedAt).max() ?? now
        return CityGlance(
            temperature: summary.temperature,
            confidence: summary.confidence,
            rainOutlook: summary.rainOutlook,
            rainStart: summary.rainStart,
            symbolName: summary.symbolName,
            fetchedAt: latestFetch
        )
    }
}

/// Deterministic city ordering and hotkey mapping shared between `WeatherStore`, `HeaderBar`, and `CitySearchView`.
enum CityShortcuts {
    /// Ordered list of switchable cities for header dots and `⌘[` / `⌘]` stepping:
    /// `[locatedCity (when known), ...savedCities]`, deduplicated by ID.
    static func switchableCities(
        locatedCity: City?,
        savedCities: [City],
        activeCity: City?
    ) -> [City] {
        var result: [City] = []
        var seen = Set<Int>()

        func appendUnique(_ city: City?) {
            guard let city, seen.insert(city.id).inserted else { return }
            result.append(city)
        }

        appendUnique(locatedCity)
        if let activeCity, activeCity.isCurrentLocation {
            appendUnique(activeCity)
        }
        for saved in savedCities {
            appendUnique(saved)
        }
        if let activeCity, !seen.contains(activeCity.id) {
            result.insert(activeCity, at: 0)
        }
        return result
    }

    static func activeIndex(in cities: [City], activeCity: City?) -> Int? {
        guard let activeCity else { return nil }
        return cities.firstIndex { $0.id == activeCity.id }
    }

    /// Steps one city backwards (`-1`) or forwards (`+1`), clamped to bounds.
    static func step(in cities: [City], from activeCity: City?, by delta: Int) -> City? {
        guard cities.count >= 2, delta != 0 else { return nil }
        guard let index = activeIndex(in: cities, activeCity: activeCity) else {
            return delta > 0 ? cities.first : cities.last
        }
        let target = index + delta
        guard cities.indices.contains(target) else { return nil }
        return cities[target]
    }

    /// Maps `⌘1`–`⌘9` (1-based digit `1...9`) directly to saved cities (`0...8`).
    static func savedCity(forHotkey digit: Int, in savedCities: [City]) -> City? {
        guard (1...9).contains(digit) else { return nil }
        let index = digit - 1
        guard savedCities.indices.contains(index) else { return nil }
        return savedCities[index]
    }

    /// Reorders `savedCities` by moving the city at `sourceIndex` to `destinationIndex`, ignoring invalid indices.
    static func reordered(_ savedCities: [City], from sourceIndex: Int, to destinationIndex: Int) -> [City] {
        guard savedCities.indices.contains(sourceIndex),
              savedCities.indices.contains(destinationIndex),
              sourceIndex != destinationIndex else { return savedCities }
        var copy = savedCities
        let item = copy.remove(at: sourceIndex)
        copy.insert(item, at: destinationIndex)
        return copy
    }

    /// Filters a glance dictionary to keep only currently valid switchable cities with non-expired, non-future snapshots.
    static func prunedGlances(
        _ glances: [Int: CityGlance],
        keeping switchable: [City],
        now: Date = Date(),
        maxAge: TimeInterval = ForecastCache.offlineReadableFor
    ) -> [Int: CityGlance] {
        let validIDs = Set(switchable.map(\.id))
        return glances.filter { id, glance in
            guard validIDs.contains(id) else { return false }
            let age = now.timeIntervalSince(glance.fetchedAt)
            return age >= -300 && age < maxAge
        }
    }
}
