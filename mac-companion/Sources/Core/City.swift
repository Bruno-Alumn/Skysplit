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
}
