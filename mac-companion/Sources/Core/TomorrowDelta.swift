// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// How much warmer or cooler the same local hour of tomorrow is than the current hour.
///
/// Comparing daily highs would mislead in the evening, when today's high is already behind the grid. The same wall-clock
/// hour stays comparable all day, and pairing each model with itself keeps a warm-biased model from skewing the result.
struct TomorrowDelta: Equatable, Sendable {
    /// Median of the change seen by each model, in °C.
    let deltaC: Double
    let modelCount: Int

    init(deltaC: Double, modelCount: Int) {
        self.deltaC = deltaC
        self.modelCount = modelCount
    }

    /// Nil when no model covers both hours.
    init?(comparison: Comparison, timeZone: TimeZone) {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        // 23 or 25 hours away on the days the clock changes.
        guard comparison.grid.size > 0,
              let target = calendar.date(byAdding: .day, value: 1, to: comparison.grid.start)
        else { return nil }
        let index = Int((target.timeIntervalSince(comparison.grid.start) / secondsPerHour).rounded())
        guard comparison.grid.indices.contains(index) else { return nil }
        let deltas = comparison.modelIDs.compactMap { id -> Double? in
            guard let now = comparison.sample(id, at: 0)?.temperature,
                  let then = comparison.sample(id, at: index)?.temperature,
                  now.isFinite, then.isFinite
            else { return nil }
            return then - now
        }
        guard let median = ConsensusEngine.median(deltas) else { return nil }
        self.init(deltaC: median, modelCount: deltas.count)
    }

    /// "4° warmer this time tomorrow"
    func text(_ formatter: UnitFormatter) -> String {
        let degrees = abs(formatter.temperature.convertDelta(deltaC)).rounded()
        guard degrees >= 1 else { return "Same temperature this time tomorrow" }
        return "\(UnitFormatter.fixed(degrees, 0))° \(deltaC > 0 ? "warmer" : "cooler") this time tomorrow"
    }
}
