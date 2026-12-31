// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// How answers and failures change the forecasts on screen. Shared by the Mac and iOS apps.
enum RefreshRules {
    /// An old forecast is better than none when the network is down. Up to a point.
    static let usableFor: TimeInterval = 6 * 3600

    static func isUsable(_ forecast: ModelForecast, now: Date) -> Bool {
        (0..<usableFor).contains(now.timeIntervalSince(forecast.fetchedAt))
    }

    /// - Parameter isFinal: asking again won't help, because the model doesn't cover the place or the key is wrong.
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
