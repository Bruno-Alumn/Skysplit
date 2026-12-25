// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// What models agree on for one local day. The first day is what is left of today, and the last one may be cut by the
/// end of the grid.
struct DailyOutlook: Equatable, Sendable {
    /// A model missing more hours than that could have missed the warmest or the coldest one, or the rain.
    static let minCoverage = 0.75
    /// How far to look. Models are not worth comparing much later, and some of them stop before.
    static let daysAfterToday = 5

    /// Hours of the grid.
    let hours: Range<Int>
    let start: Date
    /// First hour that is not part of the day.
    let end: Date
    /// Highs of the models. Nil when no model has enough temperatures, and so is `low`.
    let high: Envelope?
    let low: Envelope?
    /// Models seeing rain at any time of the day. Nil when no model has enough of it.
    let rain: RainAgreement?
    /// Median of the totals of the models, in mm.
    let precipitation: Double?
    /// Nil when there are fewer than two models to compare.
    let confidence: Confidence?

    /// One entry per day of the grid, without the days no model covers well enough.
    static func days(in comparison: Comparison, timeZone: TimeZone) -> [DailyOutlook] {
        // Blocks never span two days, so that blocks of 24 hours are days, even when the clock changes.
        comparison.grid.blocks(stepHours: 24, timeZone: timeZone).compactMap { hours in
            day(hours, in: comparison)
        }
    }

    /// Hours of the extended grid to show in the chart and hourly table when inspecting this day.
    /// A late-evening "Today" with fewer than 6 hours left expands to the next 24 hours so the chart stays readable;
    /// full days include the next midnight hour when available so the curve reaches the end of the day cleanly.
    static func chartRange(for day: DailyOutlook, in gridSize: Int) -> Range<Int> {
        guard gridSize > 0 else { return 0..<0 }
        let lower = min(max(day.hours.lowerBound, 0), gridSize)
        if lower == 0, day.hours.count < 6 {
            return 0..<min(24, gridSize)
        }
        let upper = min(max(day.hours.upperBound + 1, lower), gridSize)
        return lower..<upper
    }

    private static func day(_ hours: Range<Int>, in comparison: Comparison) -> DailyOutlook? {
        let useWeights = comparison.isAccuracyWeighted
        var highs: [(Double, Double)] = []
        var lows: [(Double, Double)] = []
        var rainPeaks: [Double] = []
        var totals: [(Double, Double)] = []
        for id in comparison.modelIDs {
            let weight = useWeights ? (comparison.modelWeights[id] ?? AccuracyEngine.unrankedModelWeight) : 1.0
            let samples = hours.compactMap { comparison.sample(id, at: $0) }
            let temperatures = samples.compactMap(\.temperature)
            if covers(temperatures.count, of: hours), let high = temperatures.max(), let low = temperatures.min() {
                highs.append((high, weight))
                lows.append((low, weight))
            }
            let amounts = samples.compactMap(\.rainAmount)
            if covers(amounts.count, of: hours), let peak = amounts.max() {
                rainPeaks.append(peak)
                // `rainAmount` may be the total of several hours: only `precipitation` can be added up.
                totals.append((samples.compactMap(\.precipitation).reduce(0, +), weight))
            }
        }
        if highs.isEmpty && rainPeaks.isEmpty { return nil }

        let high = useWeights ? ConsensusEngine.weightedEnvelope(of: highs) : ConsensusEngine.envelope(of: highs.map(\.0))
        let low = useWeights ? ConsensusEngine.weightedEnvelope(of: lows) : ConsensusEngine.envelope(of: lows.map(\.0))
        let rain = ConsensusEngine.rainAgreement(of: rainPeaks)
        let precip = useWeights ? ConsensusEngine.weightedMean(of: totals) : ConsensusEngine.median(totals.map(\.0))
        return DailyOutlook(
            hours: hours,
            start: comparison.grid.time(at: hours.lowerBound),
            end: comparison.grid.time(at: hours.upperBound),
            high: high,
            low: low,
            rain: rain,
            precipitation: precip,
            confidence: [high, low].compactMap { ConsensusEngine.confidence(temperature: $0, rain: rain) }.min()
        )
    }

    private static func covers(_ count: Int, of hours: Range<Int>) -> Bool {
        count > 0 && Double(count) >= Double(hours.count) * minCoverage
    }
}
