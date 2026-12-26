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
        timeZoneID.flatMap(TimeZone.init(identifier:)) ?? .current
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
