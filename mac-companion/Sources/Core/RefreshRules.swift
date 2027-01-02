// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// The answer of `work`, or nil when it takes longer than `seconds`. Doesn't wait for work that ignores cancellation,
/// as a task group would.
func firstAnswer<T: Sendable>(within seconds: TimeInterval, _ work: @escaping @Sendable () async -> T) async -> T? {
    let answers = AsyncStream<T?> { continuation in
        let worker = Task {
            continuation.yield(await work())
            continuation.finish()
        }
        let timer = Task {
            guard (try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))) != nil else { return }
            continuation.yield(nil)
            continuation.finish()
        }
        continuation.onTermination = { _ in
            worker.cancel()
            timer.cancel()
        }
    }
    for await answer in answers { return answer }
    return nil
}

/// How answers and failures change the forecasts on screen. Shared by the Mac and iOS apps.
enum RefreshRules {
    /// An old forecast is better than none when the network is down. Up to a point.
    static let usableFor: TimeInterval = 6 * 3600

    static func isUsable(_ forecast: ModelForecast, now: Date) -> Bool {
        (0..<usableFor).contains(now.timeIntervalSince(forecast.fetchedAt))
    }

    /// Clocks of the phone and of the forecast may differ a little.
    static let clockSkew: TimeInterval = 5 * 60

    /// What time does to forecasts on screen when nothing refreshes them.
    static func age(fetchedAt: Date, now: Date) -> Age {
        let age = now.timeIntervalSince(fetchedAt)
        if age < -clockSkew || age >= usableFor { return .expired }
        return age >= ForecastCache.freshFor ? .stale : .fresh
    }

    enum Age { case fresh, stale, expired }

    /// Whether it is time to ask again. A last time in the future means that the clock was set back since.
    static func isDue(last: Date, interval: TimeInterval, now: Date) -> Bool {
        let age = now.timeIntervalSince(last)
        return age < 0 || age >= interval
    }

    /// Open-Meteo answers 400 and AEMET 404 when a model has nothing for a place. Other refusals say nothing about it.
    static func isNotCovered(httpStatus: Int) -> Bool {
        [400, 404, 422].contains(httpStatus)
    }

    /// - Parameter isFinal: the forecast may not be used anymore, because its key was refused. Not covering the place is
    ///   no such reason: the model did a moment ago, so the refusal is more likely a passing fault.
    static func keeps(_ existing: ModelForecast?, afterFinalFailure isFinal: Bool, now: Date) -> Bool {
        guard let existing, !isFinal else { return false }
        return isUsable(existing, now: now)
    }

    /// An AEMET answer belongs to the key it was asked with, which may have been changed or removed since.
    static func accepts(_ model: WeatherModel, requestKey: String, currentKey: String) -> Bool {
        model.source != .aemet || requestKey == currentKey
    }

    /// The time to show for the forecasts: that of the newest one the last refresh brought, or else of the newest kept.
    static func updatedAt(fresh: [Date], stale: [Date]) -> Date? {
        fresh.max() ?? stale.max()
    }
}
