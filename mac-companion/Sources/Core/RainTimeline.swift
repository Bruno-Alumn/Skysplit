// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// When each model sees rain during the next hours. Models can agree that it will rain without agreeing on when.
struct RainTimeline: Equatable, Sendable {
    static let maxHours = 24

    struct Row: Equatable, Sendable {
        let modelID: String
        /// Rain of each hour, in mm: see `HourlySample.rainAmount`. Nil where the model has no data.
        let amounts: [Double?]

        var isRainy: Bool { amounts.contains { $0.map(ConsensusEngine.isRain) == true } }

        /// Consecutive hours with rain.
        var rainyRanges: [Range<Int>] {
            var ranges: [Range<Int>] = []
            for (index, amount) in amounts.enumerated() where amount.map(ConsensusEngine.isRain) == true {
                if let last = ranges.last, last.upperBound == index {
                    ranges[ranges.count - 1] = last.lowerBound..<(index + 1)
                } else {
                    ranges.append(index..<(index + 1))
                }
            }
            return ranges
        }
    }

    enum Headline: Equatable, Sendable {
        case dry(hours: Int)
        /// First hour at which at least half of the models see rain. Hour 0 is the one in progress.
        case most(hour: Int, time: Date)
        /// Never half of the models at once, though at least half of them see rain at some point.
        case scattered(RainAgreement)
        case few(RainAgreement)

        func text(_ labels: TimeLabels) -> String {
            switch self {
            case let .dry(hours):
                return "No model sees rain in the next \(hours) h"
            case let .most(hour, time):
                return hour == 0 ? "At least half of models see rain now" : "At least half of models see rain from \(labels.time(time))"
            case let .scattered(rain):
                return "\(rain.rainyModels) of \(rain.totalModels) models see rain, not at the same time"
            case let .few(rain):
                return "\(rain.rainyModels) of \(rain.totalModels) models see rain"
            }
        }
    }

    /// First hours of the grid.
    let hours: Range<Int>
    /// In display order, without the models that have no data at all.
    let rows: [Row]
    /// Models seeing rain, among those with data, for each hour. Nil when none has data.
    let agreement: [RainAgreement?]
    /// Nil when there are fewer than two models to compare.
    let headline: Headline?

    var isDry: Bool { !rows.contains(where: \.isRainy) }

    init(comparison: Comparison) {
        let hours = 0..<min(comparison.grid.size, Self.maxHours)
        let rows: [Row] = comparison.modelIDs.compactMap { id in
            let amounts = hours.map { comparison.sample(id, at: $0)?.rainAmount }
            return amounts.contains { $0 != nil } ? Row(modelID: id, amounts: amounts) : nil
        }
        let agreement = hours.map { hour in
            ConsensusEngine.rainAgreement(of: rows.compactMap { $0.amounts[hour] })
        }
        self.hours = hours
        self.rows = rows
        self.agreement = agreement
        headline = Self.headline(rows: rows, agreement: agreement, grid: comparison.grid)
    }

    private static func headline(rows: [Row], agreement: [RainAgreement?], grid: TimeGrid) -> Headline? {
        guard rows.count >= 2 else { return nil }
        let rain = RainAgreement(rainyModels: rows.filter(\.isRainy).count, totalModels: rows.count)
        if rain.rainyModels == 0 { return .dry(hours: agreement.count) }
        // A tie counts as rain, as in the menu bar.
        if let hour = agreement.firstIndex(where: { $0.map { $0.rainyModels * 2 >= $0.totalModels } == true }) {
            return .most(hour: hour, time: grid.time(at: hour))
        }
        return rain.rainyModels * 2 >= rain.totalModels ? .scattered(rain) : .few(rain)
    }
}
