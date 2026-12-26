// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// How much detail the menu-bar title displays alongside (or instead of) the weather symbol.
enum MenuBarStyle: String, Codable, CaseIterable, Sendable {
    /// Temperature plus spread ("18° ±0.8°"), or rain agreement when wet ("18° · 4/5 rain").
    case detailed
    /// Rain agreement when wet ("18° · 4/5 rain"), otherwise clean temperature ("18°").
    case tempAndRain
    /// Temperature only ("18°").
    case compact

    var title: String {
        switch self {
        case .detailed: return "Temperature & Spread"
        case .tempAndRain: return "Temperature & Rain"
        case .compact: return "Temperature Only"
        }
    }
}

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
        guard let rainOutlook, rainOutlook.totalModels > 0 else { return false }
        let rainy = min(max(rainOutlook.rainyModels, 0), rainOutlook.totalModels)
        return rainy > 0 && rainy * 2 >= rainOutlook.totalModels
    }

    /// Formats the consensus for the menu bar according to the chosen style.
    /// - `.detailed`: "18° · 4/5 rain" when most models see rain coming, "18° ±0.8°" otherwise.
    /// - `.tempAndRain`: "18° · 4/5 rain" when most models see rain coming, "18°" otherwise.
    /// - `.compact`: "18°" only.
    func menuBarTitle(_ formatter: UnitFormatter, style: MenuBarStyle = .detailed) -> String {
        guard let temperature, temperature.median.isFinite else { return "--°" }
        let value = formatter.temperature(temperature.median)
        switch style {
        case .detailed:
            if isRainExpected, let rainOutlook, rainOutlook.totalModels > 0 {
                let rainy = min(max(rainOutlook.rainyModels, 0), rainOutlook.totalModels)
                return "\(value) · \(rainy)/\(rainOutlook.totalModels) rain"
            }
            return temperature.count >= 2 && temperature.spread.isFinite
                ? "\(value) \(formatter.halfSpread(temperature))"
                : value
        case .tempAndRain:
            if isRainExpected, let rainOutlook, rainOutlook.totalModels > 0 {
                let rainy = min(max(rainOutlook.rainyModels, 0), rainOutlook.totalModels)
                return "\(value) · \(rainy)/\(rainOutlook.totalModels) rain"
            }
            return value
        case .compact:
            return value
        }
    }

    /// Strips control/newline characters, collapses whitespace, and caps overly long city labels for menu-bar tooltips & VoiceOver.
    static func sanitizedDisplayCityName(_ raw: String?, maxLength: Int = 48) -> String? {
        guard let raw else { return nil }
        let limit = max(maxLength, 4)
        let scalars = raw.unicodeScalars.map { scalar -> UnicodeScalar in
            if CharacterSet.controlCharacters.contains(scalar) || CharacterSet.newlines.contains(scalar) {
                return " "
            }
            return scalar
        }
        let cleaned = String(String.UnicodeScalarView(scalars))
            .split(whereSeparator: \.isWhitespace)
            .joined(separator: " ")
        guard !cleaned.isEmpty else { return nil }
        guard cleaned.count > limit else { return cleaned }
        let prefix = String(cleaned.prefix(limit - 1)).trimmingCharacters(in: .whitespaces)
        return prefix + "…"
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
