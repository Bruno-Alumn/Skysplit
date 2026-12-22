// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// The comparison in a few words, for the menu bar and the top of the popover.
struct ConsensusSummary: Equatable, Sendable {
    /// Same outlook as the Skysplit widget on Android.
    static let rainOutlookHours = 12

    /// Median of all models for the current hour. Nil when no model has it.
    let temperature: Envelope?
    let confidence: Confidence?
    /// Models seeing rain at any time during the next `rainOutlookHours`.
    let rainOutlook: RainAgreement?
    /// When most of the rainy models see rain begin. Nil when most models stay dry.
    let rainStart: Date?
    /// SF Symbol describing the current hour.
    let symbolName: String

    init(comparison: Comparison, isDaylight: Bool) {
        let now = comparison.consensus.first ?? Consensus()
        let outlook = ConsensusEngine.rainOutlook(in: comparison, hours: Self.rainOutlookHours)
        temperature = now[.temperature]
        confidence = now.confidence
        rainOutlook = outlook
        rainStart = Self.rainStart(in: comparison, outlook: outlook)
        symbolName = Self.symbolName(for: now, isDaylight: isDaylight)
    }

    /// In case of doubt, it's better to take an umbrella: a tie counts as rain.
    var isRainExpected: Bool {
        guard let rainOutlook else { return false }
        return rainOutlook.rainyModels > 0 && rainOutlook.rainyModels * 2 >= rainOutlook.totalModels
    }

    /// "18° · 4/5 rain" when most models see rain coming, "18° ±0.8°" otherwise.
    func menuBarTitle(_ formatter: UnitFormatter) -> String {
        guard let temperature else { return "--°" }
        let value = formatter.temperature(temperature.median)
        if isRainExpected, let rainOutlook {
            return "\(value) · \(rainOutlook.rainyModels)/\(rainOutlook.totalModels) rain"
        }
        return temperature.count >= 2 ? "\(value) \(formatter.halfSpread(temperature))" : value
    }

    private static func rainStart(in comparison: Comparison, outlook: RainAgreement?) -> Date? {
        guard let outlook, outlook.rainyModels > 0, outlook.rainyModels * 2 >= outlook.totalModels else { return nil }
        let firstRain: [Int] = comparison.modelIDs.compactMap { id in
            comparison.samples[id]?.prefix(rainOutlookHours).firstIndex { sample in
                sample?.rainAmount.map(ConsensusEngine.isRain) == true
            }
        }.sorted()
        guard !firstRain.isEmpty else { return nil }
        return comparison.grid.time(at: firstRain[(firstRain.count - 1) / 2])
    }

    static func symbolName(for consensus: Consensus, isDaylight: Bool) -> String {
        if let rain = consensus.rainAgreement, rain.rainyModels > 0, rain.rainyModels * 2 >= rain.totalModels {
            if let temperature = consensus[.temperature], temperature.median <= 0.5 { return "cloud.snow.fill" }
            let amount = consensus[.rain]?.median ?? 0
            if amount >= 2.5 { return "cloud.heavyrain.fill" }
            return amount >= 0.5 ? "cloud.rain.fill" : "cloud.drizzle.fill"
        }
        // Strong breeze and above.
        if let wind = consensus[.wind], wind.median >= 10.8 { return "wind" }
        guard let clouds = consensus[.clouds] else {
            return isDaylight ? "cloud.sun.fill" : "cloud.moon.fill"
        }
        if clouds.median < 25 { return isDaylight ? "sun.max.fill" : "moon.stars.fill" }
        if clouds.median < 75 { return isDaylight ? "cloud.sun.fill" : "cloud.moon.fill" }
        return "cloud.fill"
    }
}
