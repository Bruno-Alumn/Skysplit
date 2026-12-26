// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// The place where the Mac is, which is shown like a city but is not one of the saved ones: it is neither in the list
/// of cities nor synced.
extension City {
    /// Below the ids of cities that come from a phone, which are negative too.
    private static let locatedIDBase = -1_000_000_000_000

    static let currentLocationName = "Current Location"

    var isCurrentLocation: Bool { id < Self.locatedIDBase }

    /// - Parameter name: nil when the name of the place is not known.
    static func located(
        latitude: Double,
        longitude: Double,
        name: String?,
        region: String? = nil,
        country: String? = nil,
        countryCode: String? = nil,
        timeZoneID: String?
    ) -> City {
        // About 100 m: enough for the weather and the map.
        let safeLat = latitude.isFinite ? min(max(latitude, -90.0), 90.0) : 0.0
        let safeLon = longitude.isFinite ? min(max(longitude, -180.0), 180.0) : 0.0
        let roundedLat = (safeLat * 1000).rounded() / 1000
        let roundedLon = (safeLon * 1000).rounded() / 1000
        let normLat = roundedLat == 0 ? 0.0 : roundedLat
        let normLon = roundedLon == 0 ? 0.0 : roundedLon
        return City(
            // Another place has another id, so that an answer for the previous one is never taken for the new one.
            id: locatedIDBase + SyncReconciler.syntheticID(latitude: normLat, longitude: normLon),
            name: name.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0.trimmingCharacters(in: .whitespacesAndNewlines) } ?? currentLocationName,
            region: region,
            country: country,
            countryCode: countryCode,
            latitude: normLat,
            longitude: normLon,
            timeZoneID: timeZoneID
        )
    }

    /// The same place under the name of another one.
    func renamed(like other: City) -> City {
        var city = other
        city.id = id
        city.latitude = latitude
        city.longitude = longitude
        return city
    }

    /// In meters, along the surface (antimeridian-safe Haversine; returns `.infinity` for non-finite coordinates).
    func distance(to other: City) -> Double {
        guard latitude.isFinite, longitude.isFinite, other.latitude.isFinite, other.longitude.isFinite else {
            return .infinity
        }
        let toRadians = Double.pi / 180
        let latitudes = (latitude * toRadians, other.latitude * toRadians)
        let a = pow(sin((latitudes.1 - latitudes.0) / 2), 2)
            + cos(latitudes.0) * cos(latitudes.1) * pow(sin((other.longitude - longitude) * toRadians / 2), 2)
        return 2 * 6_371_000 * asin(min(max(a, 0), 1).squareRoot())
    }
}

enum LocationRules {
    /// Wi-Fi never gives exactly the same position twice: nothing is fetched again for less than that.
    static let minimumMove: Double = 500
    /// How old a position can be when the popover opens, and the rest of the time.
    static let freshWhenOpened: TimeInterval = 5 * 60
    static let freshInBackground: TimeInterval = 30 * 60

    /// - Returns: what to show now that the Mac was found at `found`.
    static func update(_ previous: City?, with found: City) -> City {
        guard let previous, previous.distance(to: found) < minimumMove else { return found }
        // The name can only be asked for with a connection: it may come later than the position.
        return found.name == City.currentLocationName ? previous : previous.renamed(like: found)
    }

    static func isDue(lastRequest: Date?, now: Date, isOpening: Bool) -> Bool {
        guard let lastRequest else { return true }
        let elapsed = now.timeIntervalSince(lastRequest)
        return elapsed < 0 || elapsed >= (isOpening ? freshWhenOpened : freshInBackground)
    }

    /// Rejects non-finite, out-of-range, negative-accuracy (`CLLocation.horizontalAccuracy < 0`),
    /// and synthetic `(0, 0)` zero-accuracy fixes so CoreLocation errors never teleport to Null Island.
    static func isValidFix(latitude: Double, longitude: Double, horizontalAccuracy: Double) -> Bool {
        guard latitude.isFinite, longitude.isFinite, horizontalAccuracy.isFinite else { return false }
        guard (-90.0...90.0).contains(latitude), (-180.0...180.0).contains(longitude) else { return false }
        guard horizontalAccuracy >= 0 else { return false }
        if latitude == 0 && longitude == 0 && horizontalAccuracy == 0 { return false }
        return true
    }
}
