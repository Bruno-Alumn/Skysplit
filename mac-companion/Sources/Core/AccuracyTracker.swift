// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Remembers what models predicted, and verifies it later. Nothing leaves the Mac, apart from asking Open-Meteo what
/// the weather was.
actor AccuracyTracker {
    /// - Parameter pastHours: how far to go back in time.
    typealias Fetcher = @Sendable (_ latitude: Double, _ longitude: Double, _ pastHours: Int) async throws
        -> [HourlyObservation]

    /// There is something new every hour at most.
    static let fetchInterval: TimeInterval = 20 * 60
    /// Caps in-memory place histories for long-running menu-bar sessions.
    private static let maxMemoryPlaces = 24

    private struct Place {
        var history: AccuracyHistory
        var lastFetch: Date?
        var lastAccess: UInt64 = 0
    }

    private let store: AccuracyStore
    private let fetch: Fetcher
    /// Bounded in-memory cache of visited places.
    private var places: [String: Place] = [:]
    private var accessCounter: UInt64 = 0
    private var isPruned = false

    init(store: AccuracyStore, fetch: @escaping Fetcher) {
        self.store = store
        self.fetch = fetch
    }

    /// What is known so far, without asking anything.
    func report(latitude: Double, longitude: Double, now: Date = Date()) -> AccuracyReport {
        AccuracyEngine.report(place(AccuracyStore.key(latitude: latitude, longitude: longitude)).history, now: now)
    }

    /// Raw stored history (daily buckets + pending snapshots) for CSV/JSON export.
    func history(latitude: Double, longitude: Double) -> AccuracyHistory {
        place(AccuracyStore.key(latitude: latitude, longitude: longitude)).history
    }

    /// Exports tracked cities' pruned accuracy histories into a bounded wire `SyncAccuracy` payload.
    func exportSyncAccuracy(for cities: [City], now: Date = Date()) -> SyncAccuracy? {
        var seenCoordKeys: Set<String> = []
        var exported: [SyncAccuracyCity] = []
        for city in cities where city.hasValidCoordinates {
            let coordKey = AccuracyStore.canonicalCoordKey(latitude: city.latitude, longitude: city.longitude)
            guard seenCoordKeys.insert(coordKey).inserted else { continue }
            let diskKey = AccuracyStore.key(latitude: city.latitude, longitude: city.longitude)
            let localHistory = place(diskKey).history
            if let wireCity = SyncAccuracyCity.fromLocal(city: city, history: localHistory, now: now) {
                exported.append(wireCity)
            }
            if exported.count >= SyncAccuracy.maxCities { break }
        }
        guard !exported.isEmpty else { return nil }
        let payload = SyncAccuracy(updatedAt: SyncCrypto.milliseconds(now), cities: exported).capped(now: now)
        return payload.isEmpty ? nil : payload
    }

    /// Merges an incoming peer's `AccuracyHistory` for a single coordinate using idempotent CRDT rules.
    func mergeRemoteHistory(
        latitude: Double,
        longitude: Double,
        remote: AccuracyHistory,
        now: Date = Date()
    ) -> (report: AccuracyReport, didChange: Bool) {
        let key = AccuracyStore.key(latitude: latitude, longitude: longitude)
        let before = place(key).history
        let merged = AccuracyEngine.merge(local: before, remote: remote, now: now)
        let didChange = merged != before
        if didChange {
            save(merged, for: key)
        }
        return (AccuracyEngine.report(merged, now: now), didChange)
    }

    /// Merges incoming `SyncAccuracy` city histories into matching local tracked cities via CRDT union.
    func mergeSyncAccuracy(
        _ remote: SyncAccuracy,
        for cities: [City],
        now: Date = Date()
    ) -> (matchedCount: Int, changedCoordKeys: Set<String>) {
        var matchedCount = 0
        var changedCoordKeys: Set<String> = []
        for wireCity in remote.cities where !wireCity.isEmpty {
            let localMatches = cities.filter { city in
                guard city.hasValidCoordinates else { return false }
                let cityCoordKey = AccuracyStore.canonicalCoordKey(latitude: city.latitude, longitude: city.longitude)
                return AccuracyStore.coordKeysMatch(cityCoordKey, wireCity.coordKey)
            }
            guard !localMatches.isEmpty else { continue }
            matchedCount += 1
            let remoteHistory = wireCity.toLocalHistory()
            var seenDiskKeys: Set<String> = []
            for city in localMatches {
                let diskKey = AccuracyStore.key(latitude: city.latitude, longitude: city.longitude)
                guard seenDiskKeys.insert(diskKey).inserted else { continue }
                let outcome = mergeRemoteHistory(
                    latitude: city.latitude,
                    longitude: city.longitude,
                    remote: remoteHistory,
                    now: now
                )
                if outcome.didChange {
                    changedCoordKeys.insert(AccuracyStore.canonicalCoordKey(latitude: city.latitude, longitude: city.longitude))
                }
            }
        }
        return (matchedCount, changedCoordKeys)
    }

    /// Computes accuracy reports keyed by canonical `coordKey` for every unique tracked city (used by Home Assistant API).
    func reports(for cities: [City], now: Date = Date()) -> [(city: City, coordKey: String, report: AccuracyReport)] {
        var seen: Set<String> = []
        var result: [(city: City, coordKey: String, report: AccuracyReport)] = []
        for city in cities where city.hasValidCoordinates {
            let coordKey = AccuracyStore.canonicalCoordKey(latitude: city.latitude, longitude: city.longitude)
            guard seen.insert(coordKey).inserted else { continue }
            let rep = report(latitude: city.latitude, longitude: city.longitude, now: now)
            result.append((city: city, coordKey: coordKey, report: rep))
        }
        return result
    }

    /// Remembers what these forecasts say for the next hours, then verifies those for which the time has come.
    /// The latter does nothing most of the time.
    func update(
        latitude: Double,
        longitude: Double,
        forecasts: [ModelForecast],
        now: Date = Date()
    ) async -> AccuracyReport {
        let key = AccuracyStore.key(latitude: latitude, longitude: longitude)
        let captured = AccuracyEngine.capture(place(key).history, forecasts: forecasts, now: now)
        // Also drops what is outdated.
        let pruned = AccuracyEngine.prune(captured, now: now)
        save(pruned, for: key)

        let oldest = AccuracyEngine.matured(pruned, now: now).map { min($0.targetTime, $0.rainStart) }.min()
        // The clock of the Mac may have been changed.
        let isRecent = places[key]?.lastFetch.map { (0..<Self.fetchInterval).contains(now.timeIntervalSince($0)) }
        guard let oldest, isRecent != true else { return AccuracyEngine.report(pruned, now: now) }

        let previousFetch = places[key]?.lastFetch
        places[key]?.lastFetch = now
        let pastHours = min(max(Int(now.timeIntervalSince(oldest) / secondsPerHour) + 1, 1), ForecastAPI.maxPastHours)
        let observations: [HourlyObservation]
        do {
            observations = try await fetch(latitude, longitude, pastHours)
        } catch is CancellationError {
            places[key]?.lastFetch = previousFetch
            return AccuracyEngine.report(place(key).history, now: now)
        } catch let error as URLError where error.code == .cancelled {
            places[key]?.lastFetch = previousFetch
            return AccuracyEngine.report(place(key).history, now: now)
        } catch {
            // When it fails, we will try again later: there are 3 days to do so.
            observations = []
        }
        if Task.isCancelled {
            places[key]?.lastFetch = previousFetch
            return AccuracyEngine.report(place(key).history, now: now)
        }
        // Other forecasts may have been captured in the meantime.
        let verified = AccuracyEngine.verify(place(key).history, observations: observations, now: now)
        save(verified, for: key)
        return AccuracyEngine.report(verified, now: now)
    }

    private func place(_ key: String) -> Place {
        accessCounter &+= 1
        if var existing = places[key] {
            existing.lastAccess = accessCounter
            places[key] = existing
            return existing
        }
        if !isPruned {
            isPruned = true
            store.prune()
        }
        if places.count >= Self.maxMemoryPlaces,
           let oldestKey = places.min(by: { $0.value.lastAccess < $1.value.lastAccess })?.key {
            places.removeValue(forKey: oldestKey)
        }
        let place = Place(history: store.read(key), lastFetch: nil, lastAccess: accessCounter)
        places[key] = place
        return place
    }

    private func save(_ history: AccuracyHistory, for key: String) {
        guard history != places[key]?.history else { return }
        places[key]?.history = history
        store.write(history, for: key)
    }
}
