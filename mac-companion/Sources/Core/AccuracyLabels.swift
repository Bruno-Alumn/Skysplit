// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Accuracy in words, for the Accuracy tab.
enum AccuracyLabels {
    static func title(of metric: AccuracyMetric) -> String {
        switch metric {
        case .overall: return "Overall"
        case .temperature: return "Temp"
        case .rain: return "Rain"
        case .wind: return "Wind"
        }
    }

    /// "Learning accuracy · 2/6 checks", until a first model was verified often enough to be ranked.
    static func learning(_ report: AccuracyReport, metric: AccuracyMetric = .overall) -> String {
        let checks = min(report.checkCount(of: metric), AccuracyEngine.minSamples)
        return "Learning accuracy · \(checks)/\(AccuracyEngine.minSamples) checks"
    }

    /// "42 checks"
    static func checks(_ count: Int) -> String {
        count == 1 ? "1 check" : "\(count) checks"
    }

    /// What the model is ranked by, as it reads best: a score out of 100, an average error or a share of hits.
    static func value(of model: ModelAccuracy, metric: AccuracyMetric, formatter: UnitFormatter) -> String? {
        guard let value = model.value(of: metric) else { return nil }
        switch metric {
        case .overall: return UnitFormatter.fixed(value, 0)
        case .temperature: return "±" + formatter.delta(value, metric: .temperature)
        case .rain: return UnitFormatter.fixed(value, 0) + "%"
        case .wind: return "±" + windDelta(value, formatter)
        }
    }

    /// What the value above is, in a few words.
    static func unit(of metric: AccuracyMetric) -> String {
        switch metric {
        case .overall: return "out of 100"
        case .temperature: return "average error"
        case .rain: return "right about rain"
        case .wind: return "average error"
        }
    }

    /// "Runs warm by 0.8°": the way a model is wrong most of the time.
    static func note(for tendency: AccuracyTendency, formatter: UnitFormatter) -> String {
        switch tendency.metric {
        case .temperature:
            let gap = formatter.delta(abs(tendency.value), metric: .temperature)
            return tendency.isOver ? "Runs warm by \(gap)" : "Runs cool by \(gap)"
        case .wind:
            let gap = windDelta(abs(tendency.value), formatter)
            return tendency.isOver ? "Wind \(gap) too strong" : "Wind \(gap) too weak"
        case .rain, .overall:
            return tendency.isOver ? "Often sees rain that doesn't come" : "Often misses rain"
        }
    }

    /// "+6 h 88 · +12 h 85 · +24 h 79": the score for each number of hours in advance.
    static func leads(of model: ModelAccuracy) -> String? {
        let parts = model.leads.compactMap { lead in
            lead.score.map { "+\(lead.leadHours) h \(UnitFormatter.fixed($0, 0))" }
        }
        return parts.count >= 2 ? parts.joined(separator: " · ") : nil
    }

    /// Errors on wind are small: whole km/h would hide the difference between two models.
    private static func windDelta(_ metersPerSecond: Double, _ formatter: UnitFormatter) -> String {
        UnitFormatter.fixed(formatter.wind.convert(metersPerSecond), 1) + " " + formatter.wind.symbol
    }
}
