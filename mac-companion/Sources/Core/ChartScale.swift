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
        guard estimatedCount.isFinite, estimatedCount <= 64 else { return [Self.cleanZero(lower), Self.cleanZero(upper)] }
        return Array(stride(from: lower, through: upper + step / 1000, by: step)).map(Self.cleanZero)
    }

    /// Enough to tell two ticks apart (0 for integer steps, 1 for tenths like 0.5/2.5, 2 for hundredths).
    var decimals: Int {
        guard step.isFinite, step > 0 else { return 0 }
        if abs(step - step.rounded()) < 1e-9 { return 0 }
        if abs(step * 10 - (step * 10).rounded()) < 1e-9 { return 1 }
        return 2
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

        var step = Self.roundStep((high - low) / 4)
        var lower = Self.cleanZero((low / step).rounded(.down) * step)
        var upper = Self.cleanZero((high / step).rounded(.up) * step)

        // Refine oversized 5×10^k steps (e.g. -40..50°C or 0..100 mm) to 2.5×10^k (25, 250...)
        // when the initial bounds would leave only 2–3 ticks across a wide extreme range.
        let initialTickCount = Int(((upper - lower) / step).rounded()) + 1
        if initialTickCount <= 3, step >= 10 {
            let half = step / 2
            let halfLower = Self.cleanZero((low / half).rounded(.down) * half)
            let halfUpper = Self.cleanZero((high / half).rounded(.up) * half)
            let halfCount = Int(((halfUpper - halfLower) / half).rounded()) + 1
            if (4...6).contains(halfCount) {
                step = half
                lower = halfLower
                upper = halfUpper
            }
        }

        self.step = step
        self.lower = lower
        self.upper = upper
    }

    /// 1, 2 or 5 times a power of ten.
    static func roundStep(_ raw: Double) -> Double {
        guard raw > 0, raw.isFinite else { return 1 }
        let magnitude = pow(10, log10(raw).rounded(.down))
        let normalized = raw / magnitude
        let rounded: Double = normalized <= 1 ? 1 : normalized <= 2 ? 2 : normalized <= 5 ? 5 : 10
        return rounded * magnitude
    }

    private static func cleanZero(_ value: Double) -> Double {
        abs(value) < 1e-12 ? 0.0 : value
    }
}
