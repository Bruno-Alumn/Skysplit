// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// How much warmer or cooler the same local hour of tomorrow is than the current hour.
///
/// Comparing daily highs would mislead in the evening, when today's high is already behind the grid. The same wall-clock
/// hour stays comparable all day.
struct TomorrowDelta: Equatable, Sendable {
    /// Change of the consensus, in °C.
    let deltaC: Double

    init(deltaC: Double) {
        self.deltaC = deltaC
    }

    /// The difference between the consensus at both hours, accuracy weights included, rounded once: 20.4 to 20.6 is the
    /// same temperature, though shown as 20 and 21. Nil unless the same models cover both hours: one that comes or goes
    /// would look like a change of weather.
    init?(comparison: Comparison, timeZone: TimeZone) {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        // 23 or 25 hours away on the days the clock changes.
        guard comparison.grid.size > 0,
              let target = calendar.date(byAdding: .day, value: 1, to: comparison.grid.start)
        else { return nil }
        let index = Int((target.timeIntervalSince(comparison.grid.start) / secondsPerHour).rounded())
        guard comparison.grid.indices.contains(index) else { return nil }
        func models(at hour: Int) -> [String] {
            comparison.modelIDs.filter { comparison.sample($0, at: hour)?.temperature?.isFinite == true }
        }
        guard models(at: 0) == models(at: index),
              let now = comparison.consensus[0][.temperature]?.median,
              let then = comparison.consensus[index][.temperature]?.median,
              now.isFinite, then.isFinite
        else { return nil }
        self.init(deltaC: then - now)
    }

    /// "4° warmer this time tomorrow"
    func text(_ formatter: UnitFormatter) -> String {
        let degrees = abs(formatter.temperature.convertDelta(deltaC)).rounded()
        guard degrees >= 1 else { return "Same temperature this time tomorrow" }
        return "\(UnitFormatter.fixed(degrees, 0))° \(deltaC > 0 ? "warmer" : "cooler") this time tomorrow"
    }
}
