// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Vertical axis of the chart: round bounds, and a few round values in between.
struct ChartScale: Equatable, Sendable {
    let lower: Double
    let upper: Double
    let step: Double

    var ticks: [Double] {
        guard step > 0, step.isFinite, lower.isFinite, upper.isFinite, upper >= lower else { return [] }
        let estimatedCount = (upper - lower) / step
        guard estimatedCount.isFinite, estimatedCount <= 64 else { return [lower, upper] }
        return Array(stride(from: lower, through: upper + step / 1000, by: step))
    }

    /// Enough to tell two ticks apart.
    var decimals: Int {
        if step < 0.1 - 1e-9 { return 2 }
        if step < 1 - 1e-9 { return 1 }
        return 0
    }

    /// - Parameter values: in the displayed unit.
    /// - Parameter minSpan: optional override (e.g. `0.1` for precipitation in inches).
    init(values: [Double], metric: Metric, minSpan customMinSpan: Double? = nil) {
        if metric == .clouds {
            (lower, upper, step) = (0, 100, 25)
            return
        }

        let finite = values.filter(\.isFinite)
        var low = finite.min() ?? 0
        var high = finite.max() ?? 0
        // A flat line in the middle of the chart says "models agree" better than a zoom on tenths of a degree.
        let defaultSpan: Double = metric == .rain ? 1 : 4
        let minSpan = (customMinSpan.flatMap { $0.isFinite && $0 > 0 ? $0 : nil }) ?? defaultSpan
        if metric == .temperature {
            if high - low < minSpan {
                let middle = (low + high) / 2
                low = middle - minSpan / 2
                high = middle + minSpan / 2
            }
        } else {
            // Wind and rain start at zero, so that heights can be compared.
            low = 0
            high = max(high, minSpan)
        }

        let step = Self.roundStep((high - low) / 4)
        self.step = step
        lower = (low / step).rounded(.down) * step
        upper = (high / step).rounded(.up) * step
    }

    /// 1, 2 or 5 times a power of ten.
    static func roundStep(_ raw: Double) -> Double {
        guard raw > 0, raw.isFinite else { return 1 }
        let magnitude = pow(10, log10(raw).rounded(.down))
        let normalized = raw / magnitude
        let rounded: Double = normalized <= 1 ? 1 : normalized <= 2 ? 2 : normalized <= 5 ? 5 : 10
        return rounded * magnitude
    }
}
