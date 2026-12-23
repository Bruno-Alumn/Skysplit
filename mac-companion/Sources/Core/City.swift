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
        if let region, !region.isEmpty, region != name { parts.append(region) }
        if let country, !country.isEmpty { parts.append(country) }
        return parts.joined(separator: ", ")
    }

    /// Removes near-duplicate geocoding hits (same name & subtitle within 15 km) and appends rounded coordinates
    /// when two distinct places still share an identical label.
    static func disambiguated(_ cities: [City]) -> [(city: City, detail: String)] {
        let duplicateDistanceMeters = 15_000.0
        var unique: [City] = []
        for city in cities {
            let isNearDuplicate = unique.contains { existing in
                existing.name.caseInsensitiveCompare(city.name) == .orderedSame
                    && existing.subtitle.caseInsensitiveCompare(city.subtitle) == .orderedSame
                    && existing.distance(to: city) < duplicateDistanceMeters
            }
            if !isNearDuplicate { unique.append(city) }
        }
        let counts = Dictionary(grouping: unique) { "\($0.name.lowercased())|\($0.subtitle.lowercased())" }
            .mapValues(\.count)
        return unique.map { city in
            let key = "\(city.name.lowercased())|\(city.subtitle.lowercased())"
            let base = city.subtitle
            guard (counts[key] ?? 0) > 1 else { return (city, base) }
            let coords = Self.formattedCoordinates(latitude: city.latitude, longitude: city.longitude)
            return (city, base.isEmpty ? coords : "\(base) · \(coords)")
        }
    }

    private static func formattedCoordinates(latitude: Double, longitude: Double) -> String {
        let latDir = latitude >= 0 ? "N" : "S"
        let lonDir = longitude >= 0 ? "E" : "W"
        return String(
            format: "%.1f°%@ %.1f°%@",
            locale: Locale(identifier: "en_US_POSIX"),
            abs(latitude), latDir, abs(longitude), lonDir
        )
    }
}
