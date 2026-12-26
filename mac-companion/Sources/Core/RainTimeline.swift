// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// 24-hour accumulated rainfall vs snowfall (liquid water equivalent) across compared models.
struct PrecipitationTotals24h: Equatable, Sendable {
    let medianTotalMm: Double
    let minTotalMm: Double
    let maxTotalMm: Double
    let rainMm: Double
    let snowWaterEqMm: Double
    let modelCount: Int

    /// Approximate snow depth in cm assuming a standard 10:1 snow-to-liquid ratio.
    var estimatedSnowCm: Double { snowWaterEqMm }
    var hasRain: Bool { rainMm >= 0.05 }
    var hasSnow: Bool { snowWaterEqMm >= 0.05 }
    var rainShare: Double {
        medianTotalMm > 1e-6 ? min(max(rainMm / medianTotalMm, 0), 1) : 0
    }
    var snowShare: Double {
        medianTotalMm > 1e-6 ? min(max(snowWaterEqMm / medianTotalMm, 0), 1) : 0
    }
}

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
                return "\(UnitFormatter.modelsSeeRain(rain.rainyModels, of: rain.totalModels)), not at the same time"
            case let .few(rain):
                return UnitFormatter.modelsSeeRain(rain.rainyModels, of: rain.totalModels)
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
    /// 24-hour rainfall vs snowfall accumulation summary when precipitation is expected.
    let totals24h: PrecipitationTotals24h?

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
        totals24h = rows.contains(where: \.isRainy)
            ? Self.computeTotals24h(comparison: comparison, hours: hours)
            : nil
    }

    /// Classifies an hourly point's snow fraction in `[0, 1]` using WMO weather code and a `0°C..2°C` ramp.
    /// Parity-aligned with Android `ConsensusEngine.snowFraction`.
    static func snowFraction(weatherCode: Int?, temperatureC: Double?) -> Double {
        let validTemp: Double? = temperatureC.flatMap { $0.isFinite ? $0 : nil }
        if let code = weatherCode {
            switch code {
            case 71...77, 85, 86:
                return 1.0
            case 56, 57, 66, 67, 68, 69:
                return 0.5
            case 51...55, 61...65, 80...82, 95...99:
                return (validTemp ?? 1.0) <= 0.0 ? 0.5 : 0.0
            default:
                break
            }
        }
        guard let temp = validTemp else { return 0.0 }
        if temp <= 0.0 { return 1.0 }
        if temp >= 2.0 { return 0.0 }
        return (2.0 - temp) / 2.0
    }

    static func computeTotals24h(comparison: Comparison, hours: Range<Int>) -> PrecipitationTotals24h? {
        guard !hours.isEmpty, !comparison.modelIDs.isEmpty else { return nil }
        struct ModelPrecip {
            let totalMm: Double
            let snowRatio: Double?
            let coveredHours: Int
        }
        var collected: [ModelPrecip] = []

        for modelID in comparison.modelIDs {
            var coveredHours = 0
            var totalMm = 0.0
            var snowMm = 0.0
            for hour in hours {
                guard let sample = comparison.sample(modelID, at: hour),
                      let precip = sample.precipitation,
                      precip.isFinite, precip >= 0
                else { continue }
                coveredHours += 1
                if precip > 0 {
                    totalMm += precip
                    let temp = sample.temperature ?? comparison.consensus[hour][.temperature]?.median
                    snowMm += precip * snowFraction(weatherCode: sample.weatherCode, temperatureC: temp)
                }
            }
            if coveredHours > 0 {
                let ratio: Double? = totalMm > 1e-6 ? min(max(snowMm / totalMm, 0), 1) : nil
                collected.append(ModelPrecip(totalMm: totalMm, snowRatio: ratio, coveredHours: coveredHours))
            }
        }
        guard !collected.isEmpty else { return nil }

        // Prefer models covering >= 75% of the 24h window so short-horizon dropouts don't skew totals;
        // fall back to all reporting models only when none reaches 75%.
        let minCovered = Double(hours.count) * DailyOutlook.minCoverage - 1e-6
        let fullCoverage = collected.filter { Double($0.coveredHours) >= minCovered }
        let selected = fullCoverage.isEmpty ? collected : fullCoverage

        guard let env = ConsensusEngine.envelope(of: selected.map(\.totalMm)) else { return nil }
        if env.median < 0.05 && env.max < 0.2 { return nil }

        let wetRatios = selected.compactMap(\.snowRatio)
        let snowRatio = min(max(ConsensusEngine.median(wetRatios) ?? 0.0, 0), 1)
        let rainMm = env.median * (1.0 - snowRatio)
        let snowWaterEqMm = env.median * snowRatio
        return PrecipitationTotals24h(
            medianTotalMm: env.median,
            minTotalMm: env.min,
            maxTotalMm: env.max,
            rainMm: rainMm,
            snowWaterEqMm: snowWaterEqMm,
            modelCount: env.count
        )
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
