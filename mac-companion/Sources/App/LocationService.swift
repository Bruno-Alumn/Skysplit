// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import CoreLocation
#if canImport(MapKit)
import MapKit
#endif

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
    private(set) var lastRequest: Date?
    /// macOS also tells about the permission when the app starts, which nobody asked for.
    private var isWaiting = false
    private var isRequestingLocation = false
    private var requestGeneration: UInt64 = 0
    private var geocodeTask: Task<Void, Never>?

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
    }

    deinit {
        geocodeTask?.cancel()
        manager.stopUpdatingLocation()
        manager.delegate = nil
    }

    func shutdown() {
        cancelPending()
        onEvent = nil
        manager.stopUpdatingLocation()
        manager.delegate = nil
    }

    /// Cancels any in-flight location lookup or reverse geocoding so a manual city switch is never raced by GPS.
    func cancelPending() {
        requestGeneration &+= 1
        isWaiting = false
        isRequestingLocation = false
        geocodeTask?.cancel()
        geocodeTask = nil
        manager.stopUpdatingLocation()
    }

    var isUndecided: Bool { manager.authorizationStatus == .notDetermined }

    /// Asks for the permission when the user was never asked.
    func request() {
        requestGeneration &+= 1
        geocodeTask?.cancel()
        geocodeTask = nil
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
            isRequestingLocation = false
            onEvent?(.denied)
        default:
            isWaiting = false
            isRequestingLocation = true
            lastRequest = Date()
            onEvent?(.locating)
            manager.requestLocation()
        }
    }

    private func found(_ location: CLLocation, generation: UInt64) async {
        // Without a name, the position is still worth showing.
        let resolved = await reverseGeocode(location)
        guard !Task.isCancelled, generation == requestGeneration else { return }
        onEvent?(.found(.located(
            latitude: location.coordinate.latitude,
            longitude: location.coordinate.longitude,
            name: resolved.name,
            region: resolved.region,
            country: resolved.country,
            countryCode: resolved.countryCode,
            timeZoneID: (resolved.timeZone ?? .current).identifier
        )))
    }

    private struct ResolvedPlace: Sendable {
        var name: String?
        var region: String?
        var country: String?
        var countryCode: String?
        var timeZone: TimeZone?
    }

    /// The name can wait for the next time: the weather shouldn't.
    private func reverseGeocode(_ location: CLLocation) async -> ResolvedPlace {
        await firstAnswer(within: 4) { await Self.performReverseGeocode(location) } ?? ResolvedPlace()
    }

    private nonisolated static func performReverseGeocode(_ location: CLLocation) async -> ResolvedPlace {
        #if compiler(>=6.2) && canImport(MapKit)
        if #available(macOS 26.0, *) {
            if let request = MKReverseGeocodingRequest(location: location),
               let item = try? await request.mapItems.first {
                let representations = item.addressRepresentations
                let code = representations?.region?.identifier
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                    .uppercased()
                let isoCountryCode = (code?.count == 2) ? code : nil
                return ResolvedPlace(
                    name: representations?.cityName ?? item.name,
                    region: nil,
                    country: representations?.regionName,
                    countryCode: isoCountryCode,
                    timeZone: item.timeZone
                )
            }
            return ResolvedPlace()
        }
        #endif
        return await legacyReverseGeocode(location)
    }

    @available(macOS, introduced: 13.0, deprecated: 26.0, message: "Fallback for macOS 13–25")
    private nonisolated static func legacyReverseGeocode(_ location: CLLocation) async -> ResolvedPlace {
        let place = try? await CLGeocoder().reverseGeocodeLocation(location).first
        return ResolvedPlace(
            name: place?.locality ?? place?.subLocality ?? place?.subAdministrativeArea ?? place?.administrativeArea,
            region: place?.administrativeArea,
            country: place?.country,
            countryCode: place?.isoCountryCode,
            timeZone: place?.timeZone
        )
    }

    // MARK: - CLLocationManagerDelegate

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            // Still no answer: asking again would be endless.
            if !self.isUndecided { self.proceed() }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        let validLocation = locations.last { loc in
            CLLocationCoordinate2DIsValid(loc.coordinate)
                && LocationRules.isValidFix(
                    latitude: loc.coordinate.latitude,
                    longitude: loc.coordinate.longitude,
                    horizontalAccuracy: loc.horizontalAccuracy
                )
        }
        Task { @MainActor [weak self] in
            guard let self, self.isRequestingLocation else { return }
            self.isRequestingLocation = false
            guard let location = validLocation else {
                self.onEvent?(.failed)
                return
            }
            let generation = self.requestGeneration
            self.geocodeTask?.cancel()
            self.geocodeTask = Task { [weak self] in
                await self?.found(location, generation: generation)
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        let isDenied = (error as? CLError)?.code == .denied
        Task { @MainActor [weak self] in
            guard let self, self.isRequestingLocation else { return }
            self.isRequestingLocation = false
            self.onEvent?(isDenied ? .denied : .failed)
        }
    }
}
