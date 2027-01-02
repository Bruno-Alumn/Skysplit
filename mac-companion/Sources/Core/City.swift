// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// A place found with the Open-Meteo geocoding API.
struct City: Codable, Hashable, Identifiable, Sendable {
    /// GeoNames id.
    var id: Int
    var name: String
    var region: String?
    var country: String?
    var countryCode: String?
    var latitude: Double
    var longitude: Double
    /// Such as "Europe/Lisbon".
    var timeZoneID: String?

    /// Hours are shown in the local time of the city, not of the Mac.
    var timeZone: TimeZone {
        guard let raw = timeZoneID?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty else {
            return .current
        }
        return Self.resolveTimeZone(identifier: raw) ?? .current
    }

    /// Resolves both IANA identifiers (`"Asia/Kolkata"`) and fixed-offset strings (`"UTC+05:30"`, `"GMT+05:45"`, `"UTC-0400"`).
    static func resolveTimeZone(identifier raw: String) -> TimeZone? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let upper = trimmed.uppercased()
        // Offsets are never left to Foundation: `TimeZone(identifier: "UTC+05:+3")` stops the app.
        guard upper.hasPrefix("UTC") || upper.hasPrefix("GMT") else { return TimeZone(identifier: trimmed) }
        let rest = upper.dropFirst(3)
        if rest.isEmpty || rest == "0" {
            return TimeZone(identifier: "GMT")
        }
        guard let signChar = rest.first, signChar == "+" || signChar == "-" else { return nil }
        let sign = signChar == "+" ? 1 : -1
        let digits = rest.dropFirst()
        // `Int` would take a second sign, as in "UTC+-5".
        let isDigit = { (character: Character) in character.isASCII && character.isNumber }
        let hours: Int
        let minutes: Int
        if let colon = digits.firstIndex(of: ":") {
            let hPart = digits[..<colon]
            let mPart = digits[digits.index(after: colon)...]
            guard (1...2).contains(hPart.count), mPart.count == 2,
                  hPart.allSatisfy(isDigit), mPart.allSatisfy(isDigit),
                  let h = Int(hPart), let m = Int(mPart) else { return nil }
            hours = h
            minutes = m
        } else if digits.count == 4, digits.allSatisfy(isDigit),
                  let h = Int(digits.prefix(2)), let m = Int(digits.suffix(2)) {
            hours = h
            minutes = m
        } else if (1...2).contains(digits.count), digits.allSatisfy(isDigit),
                  let h = Int(digits) {
            hours = h
            minutes = 0
        } else {
            return nil
        }
        guard hours <= 14, minutes < 60 else { return nil }
        let totalSeconds = sign * (hours * 3600 + minutes * 60)
        guard abs(totalSeconds) <= 14 * 3600 else { return nil }
        return TimeZone(secondsFromGMT: totalSeconds)
    }

    /// "Lisbon District, Portugal"
    var subtitle: String {
        var parts: [String] = []
        if let region, !region.isEmpty, Self.normalizedText(region) != Self.normalizedText(name) {
            parts.append(region)
        }
        if let country, !country.isEmpty { parts.append(country) }
        return parts.joined(separator: ", ")
    }

    /// True when latitude and longitude are finite and within valid geographic bounds (`[-90, 90]`, `[-180, 180]`).
    var hasValidCoordinates: Bool {
        latitude.isFinite && longitude.isFinite
            && (-90.0...90.0).contains(latitude)
            && (-180.0...180.0).contains(longitude)
    }

    /// Diacritic-folded, case-insensitive, whitespace-collapsed key for matching city labels across locales/NFD/NFC.
    static func normalizedText(_ text: String) -> String {
        let collapsed = text
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .split(whereSeparator: \.isWhitespace)
            .joined(separator: " ")
        return collapsed
            .folding(options: [.diacriticInsensitive, .caseInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .lowercased()
    }

    /// True when two cities represent the same saved place: identical ID, < 1.5 km coordinate proximity
    /// (covering localized names like Lisboa/Lisbon or Zurich/Zürich), or identical folded name + compatible
    /// subtitle within 15 km.
    func matchesSavedCity(_ other: City) -> Bool {
        if id == other.id { return true }
        guard hasValidCoordinates, other.hasValidCoordinates else { return false }
        let meters = distance(to: other)
        if meters < 1_500.0 { return true }
        guard meters < 15_000.0 else { return false }
        let nameA = Self.normalizedText(name)
        let nameB = Self.normalizedText(other.name)
        guard !nameA.isEmpty, nameA == nameB else { return false }
        let subA = Self.normalizedText(subtitle)
        let subB = Self.normalizedText(other.subtitle)
        if subA.isEmpty || subB.isEmpty || subA == subB { return true }
        let countryA = Self.normalizedText(country ?? "")
        let countryB = Self.normalizedText(other.country ?? "")
        return !countryA.isEmpty && countryA == countryB
    }

    /// Diacritic-insensitive substring match against city name or subtitle (for local/offline search).
    func matchesSearchQuery(_ query: String) -> Bool {
        let needle = Self.normalizedText(query)
        guard !needle.isEmpty else { return true }
        return Self.normalizedText(name).contains(needle) || Self.normalizedText(subtitle).contains(needle)
    }

    /// Filters invalid coordinates and removes duplicate saved cities while preserving order.
    static func deduplicatedSavedCities(_ cities: [City]) -> [City] {
        var unique: [City] = []
        for city in cities where city.hasValidCoordinates && !city.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            if !unique.contains(where: { $0.matchesSavedCity(city) }) {
                unique.append(city)
            }
        }
        return unique
    }

    /// Removes near-duplicate geocoding hits (same diacritic-folded name & subtitle within 15 km) and appends
    /// rounded coordinates when two distinct places still share an identical label.
    static func disambiguated(_ cities: [City]) -> [(city: City, detail: String)] {
        let duplicateDistanceMeters = 15_000.0
        var unique: [City] = []
        for city in cities where city.hasValidCoordinates {
            let cityName = normalizedText(city.name)
            let citySub = normalizedText(city.subtitle)
            let isNearDuplicate = unique.contains { existing in
                normalizedText(existing.name) == cityName
                    && normalizedText(existing.subtitle) == citySub
                    && existing.distance(to: city) < duplicateDistanceMeters
            }
            if !isNearDuplicate { unique.append(city) }
        }
        let counts = Dictionary(grouping: unique) { "\(normalizedText($0.name))|\(normalizedText($0.subtitle))" }
            .mapValues(\.count)
        return unique.map { city in
            let key = "\(normalizedText(city.name))|\(normalizedText(city.subtitle))"
            let base = city.subtitle
            guard (counts[key] ?? 0) > 1 else { return (city, base) }
            let coords = Self.formattedCoordinates(latitude: city.latitude, longitude: city.longitude)
            return (city, base.isEmpty ? coords : "\(base) · \(coords)")
        }
    }

    /// Appends rounded coordinates for any saved cities sharing identical folded name & subtitle while
    /// preserving every saved city and its order.
    static func disambiguatedSaved(_ cities: [City]) -> [(city: City, detail: String)] {
        let counts = Dictionary(grouping: cities) { "\(normalizedText($0.name))|\(normalizedText($0.subtitle))" }
            .mapValues(\.count)
        return cities.map { city in
            let key = "\(normalizedText(city.name))|\(normalizedText(city.subtitle))"
            let base = city.subtitle
            guard (counts[key] ?? 0) > 1 else { return (city, base) }
            let coords = Self.formattedCoordinates(latitude: city.latitude, longitude: city.longitude)
            return (city, base.isEmpty ? coords : "\(base) · \(coords)")
        }
    }

    static func formattedCoordinates(latitude: Double, longitude: Double) -> String {
        guard latitude.isFinite, longitude.isFinite else { return "" }
        let roundedLat = (latitude * 10).rounded() / 10
        let roundedLon = (longitude * 10).rounded() / 10
        let normLat = roundedLat == 0 ? 0.0 : roundedLat
        let normLon = roundedLon == 0 ? 0.0 : roundedLon
        let latDir = normLat >= 0 ? "N" : "S"
        let lonDir = normLon >= 0 ? "E" : "W"
        return String(
            format: "%.1f°%@ %.1f°%@",
            locale: Locale(identifier: "en_US_POSIX"),
            abs(normLat), latDir, abs(normLon), lonDir
        )
    }
}
