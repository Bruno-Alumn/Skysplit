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
        guard let oldest, isRecent != true else { return AccuracyEngine.report(pruned) }

        let previousFetch = places[key]?.lastFetch
        places[key]?.lastFetch = now
        let pastHours = min(max(Int(now.timeIntervalSince(oldest) / secondsPerHour) + 1, 1), ForecastAPI.maxPastHours)
        let observations: [HourlyObservation]
        do {
            observations = try await fetch(latitude, longitude, pastHours)
        } catch is CancellationError {
            places[key]?.lastFetch = previousFetch
            return AccuracyEngine.report(place(key).history)
        } catch let error as URLError where error.code == .cancelled {
            places[key]?.lastFetch = previousFetch
            return AccuracyEngine.report(place(key).history)
        } catch {
            // When it fails, we will try again later: there are 3 days to do so.
            observations = []
        }
        if Task.isCancelled {
            places[key]?.lastFetch = previousFetch
            return AccuracyEngine.report(place(key).history)
        }
        // Other forecasts may have been captured in the meantime.
        let verified = AccuracyEngine.verify(place(key).history, observations: observations, now: now)
        save(verified, for: key)
        return AccuracyEngine.report(verified)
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
