// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import CoreLocation

/// Finds where the Mac is, once each time it is asked to, and the name of the place.
@MainActor
final class LocationService: NSObject, CLLocationManagerDelegate {
    enum Event {
        /// The user has just allowed it, or already had: the position is on its way.
        case locating
        case found(City)
        /// Refused for Skysplit, or turned off for the whole Mac.
        case denied
        /// No Wi-Fi around, for example.
        case failed
    }

    var onEvent: ((Event) -> Void)?

    private let manager = CLLocationManager()
    private let geocoder = CLGeocoder()
    private(set) var lastRequest: Date?
    /// macOS also tells about the permission when the app starts, which nobody asked for.
    private var isWaiting = false

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
    }

    var isUndecided: Bool { manager.authorizationStatus == .notDetermined }

    /// Asks for the permission when the user was never asked.
    func request() {
        isWaiting = true
        proceed()
    }

    static func openSettings() {
        let page = "x-apple.systempreferences:com.apple.preference.security?Privacy_LocationServices"
        if let url = URL(string: page) { NSWorkspace.shared.open(url) }
    }

    private func proceed() {
        guard isWaiting else { return }
        switch manager.authorizationStatus {
        case .notDetermined:
            manager.requestWhenInUseAuthorization()
        case .denied, .restricted:
            isWaiting = false
            onEvent?(.denied)
        default:
            isWaiting = false
            lastRequest = Date()
            onEvent?(.locating)
            manager.requestLocation()
        }
    }

    private func found(_ location: CLLocation) async {
        // Without a name, the position is still worth showing.
        let place = try? await geocoder.reverseGeocodeLocation(location).first
        onEvent?(.found(.located(
            latitude: location.coordinate.latitude,
            longitude: location.coordinate.longitude,
            name: place?.locality ?? place?.subLocality ?? place?.subAdministrativeArea ?? place?.administrativeArea,
            region: place?.administrativeArea,
            country: place?.country,
            countryCode: place?.isoCountryCode,
            timeZoneID: (place?.timeZone ?? .current).identifier
        )))
    }

    // MARK: - CLLocationManagerDelegate

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor in
            // Still no answer: asking again would be endless.
            if !isUndecided { proceed() }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let location = locations.last else { return }
        Task { @MainActor in await found(location) }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        let isDenied = (error as? CLError)?.code == .denied
        Task { @MainActor in onEvent?(isDenied ? .denied : .failed) }
    }
}
