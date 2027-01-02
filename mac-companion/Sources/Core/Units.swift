// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

enum TemperatureUnit: String, CaseIterable, Codable, Sendable {
    case celsius
    case fahrenheit

    var symbol: String {
        switch self {
        case .celsius: return "°C"
        case .fahrenheit: return "°F"
        }
    }

    var spokenName: String {
        switch self {
        case .celsius: return "degrees Celsius"
        case .fahrenheit: return "degrees Fahrenheit"
        }
    }

    func convert(_ celsius: Double) -> Double {
        switch self {
        case .celsius: return celsius
        case .fahrenheit: return celsius * 9 / 5 + 32
        }
    }

    /// For a difference between two temperatures: a gap of 5 °C is a gap of 9 °F, not of 41 °F.
    func convertDelta(_ celsius: Double) -> Double {
        switch self {
        case .celsius: return celsius
        case .fahrenheit: return celsius * 9 / 5
        }
    }
}

enum WindUnit: String, CaseIterable, Codable, Sendable {
    case kmh
    case mph
    case knots
    case metersPerSecond

    var symbol: String {
        switch self {
        case .kmh: return "km/h"
        case .mph: return "mph"
        case .knots: return "kt"
        case .metersPerSecond: return "m/s"
        }
    }

    func convert(_ metersPerSecond: Double) -> Double {
        switch self {
        case .kmh: return metersPerSecond * 3.6
        case .mph: return metersPerSecond * 3600 / 1609.344
        case .knots: return metersPerSecond * 3600 / 1852
        case .metersPerSecond: return metersPerSecond
        }
    }
}

enum PrecipitationUnit: String, CaseIterable, Codable, Sendable {
    case mm
    case inches

    var symbol: String {
        switch self {
        case .mm: return "mm"
        case .inches: return "in"
        }
    }

    var rateSymbol: String {
        switch self {
        case .mm: return "mm/h"
        case .inches: return "in/h"
        }
    }

    var snowSymbol: String {
        switch self {
        case .mm: return "cm"
        case .inches: return "in"
        }
    }

    var wireCode: String { symbol }

    var spokenRateName: String {
        switch self {
        case .mm: return "millimeters per hour"
        case .inches: return "inches per hour"
        }
    }

    func convert(_ millimeters: Double) -> Double {
        switch self {
        case .mm: return millimeters
        case .inches: return millimeters / 25.4
        }
    }

    func convertSnowCm(_ centimeters: Double) -> Double {
        switch self {
        case .mm: return centimeters
        case .inches: return centimeters / 2.54
        }
    }
}

enum PressureUnit: String, CaseIterable, Codable, Sendable {
    case hpa
    case inHg
    case mmHg

    var symbol: String {
        switch self {
        case .hpa: return "hPa"
        case .inHg: return "inHg"
        case .mmHg: return "mmHg"
        }
    }

    var wireCode: String {
        switch self {
        case .hpa: return "hpa"
        case .inHg: return "inhg"
        case .mmHg: return "mmhg"
        }
    }

    var spokenName: String {
        switch self {
        case .hpa: return "hectopascals"
        case .inHg: return "inches of mercury"
        case .mmHg: return "millimeters of mercury"
        }
    }

    var valueDecimals: Int {
        switch self {
        case .hpa, .mmHg: return 0
        case .inHg: return 2
        }
    }

    var deltaDecimals: Int {
        switch self {
        case .hpa, .mmHg: return 1
        case .inHg: return 2
        }
    }

    var standardAtmosphereLabel: String {
        switch self {
        case .hpa: return "1013"
        case .inHg: return "29.92"
        case .mmHg: return "760"
        }
    }

    func convert(_ hpa: Double) -> Double {
        switch self {
        case .hpa: return hpa
        case .inHg: return hpa * 0.029529983071445
        case .mmHg: return hpa * 0.75006168270417
        }
    }

    func convertDelta(_ deltaHpa: Double) -> Double {
        convert(deltaHpa)
    }
}

/// Turns values stored in °C, m/s, mm, hPa and % into what is displayed.
struct UnitFormatter: Equatable, Sendable {
    var temperature: TemperatureUnit = .celsius
    var wind: WindUnit = .kmh
    var precipitation: PrecipitationUnit = .mm
    var pressure: PressureUnit = .hpa

    func unitLabel(for metric: Metric) -> String {
        switch metric {
        case .temperature: return temperature.symbol
        case .wind: return wind.symbol
        case .rain: return precipitation.symbol
        case .clouds, .humidity: return "%"
        }
    }

    /// In the displayed unit, as a number.
    func convert(_ value: Double, metric: Metric) -> Double {
        switch metric {
        case .temperature: return temperature.convert(value)
        case .wind: return wind.convert(value)
        case .rain: return precipitation.convert(value)
        case .clouds, .humidity: return value
        }
    }

    /// Same as `convert`, for a difference between two values.
    func convertDelta(_ value: Double, metric: Metric) -> Double {
        metric == .temperature ? temperature.convertDelta(value) : convert(value, metric: metric)
    }

    /// "18°"
    func temperature(_ celsius: Double, decimals: Int = 0) -> String {
        guard celsius.isFinite else { return "–" }
        return Self.fixed(temperature.convert(celsius), decimals) + "°"
    }

    /// Formatted temperature range (`"0.9°–8.4°"`, `"−14.2° to −9.2°"`, `"−4° to 6°"`).
    /// Uses `" to "` whenever either formatted bound is negative so a range dash never collides with a minus sign.
    func temperatureRange(min: Double, max: Double, decimals: Int = 0) -> String {
        guard min.isFinite, max.isFinite else { return "–" }
        let lo = temperature(min, decimals: decimals)
        let hi = temperature(max, decimals: decimals)
        if lo.hasPrefix("−") || hi.hasPrefix("−") {
            return "\(lo) to \(hi)"
        }
        return "\(lo)–\(hi)"
    }

    /// "±0.8°": half the gap between the coldest and the warmest model.
    func halfSpread(_ envelope: Envelope) -> String {
        guard envelope.spread.isFinite else { return "±–" }
        return "±" + Self.fixed(temperature.convertDelta(max(envelope.spread, 0)) / 2, 1) + "°"
    }

    /// Half-spread formatted for any forecast metric ("±0.8°", "±3.5 km/h", "±0.6 mm", "±12%").
    func halfSpread(_ envelope: Envelope, metric: Metric) -> String {
        guard envelope.spread.isFinite else { return "±–" }
        let half = max(envelope.spread, 0) / 2
        switch metric {
        case .temperature:
            return halfSpread(envelope)
        case .wind:
            return "±" + Self.fixed(wind.convert(half), 1) + " " + wind.symbol
        case .rain:
            return "±" + precipitation(half)
        case .clouds, .humidity:
            return "±" + Self.fixed(min(max(half, 0), 100), 0) + "%"
        }
    }

    /// Bare number for the matrix, where the unit is given once for all cells.
    func compact(_ value: Double, metric: Metric) -> String {
        guard value.isFinite else { return "–" }
        switch metric {
        case .temperature:
            return Self.fixed(convert(value, metric: .temperature), 0)
        case .wind:
            return Self.fixed(wind.convert(max(value, 0)), 0)
        case .clouds, .humidity:
            return Self.fixed(min(max(value, 0), 100), 0)
        case .rain:
            let converted = precipitation.convert(max(value, 0))
            switch precipitation {
            case .mm:
                // Hundredths of a millimeter are noise: a short zero reads better in a narrow cell.
                if converted < 0.05 { return "0" }
                return Self.fixed(converted, converted < 9.95 ? 1 : 0)
            case .inches:
                if converted < 0.005 { return "0" }
                return Self.fixed(converted, converted < 9.995 ? 2 : 1)
            }
        }
    }

    /// Number with its unit, for the chart tooltip and the insights.
    func detailed(_ value: Double, metric: Metric) -> String {
        guard value.isFinite else { return "–" }
        switch metric {
        case .temperature: return temperature(value, decimals: 1)
        case .wind: return Self.fixed(wind.convert(max(value, 0)), 0) + " " + wind.symbol
        case .rain: return precipitation(value)
        case .clouds, .humidity: return Self.fixed(min(max(value, 0), 100), 0) + "%"
        }
    }

    /// Formatted precipitation accumulation (`"4.2 mm"`, `"18 mm"`, `"0.16 in"`, `"10.2 in"`).
    func precipitation(_ millimeters: Double, includeUnit: Bool = true) -> String {
        guard millimeters.isFinite else { return includeUnit ? "– \(precipitation.symbol)" : "–" }
        let converted = precipitation.convert(max(millimeters, 0))
        let number: String
        switch precipitation {
        case .mm:
            number = Self.fixed(converted, converted >= 9.95 ? 0 : 1)
        case .inches:
            number = Self.fixed(converted, converted >= 9.995 ? 1 : 2)
        }
        return includeUnit ? "\(number) \(precipitation.symbol)" : number
    }

    /// Formatted precipitation intensity rate (`"2.5 mm/h"` or `"0.10 in/h"`).
    func precipitationRate(_ millimetersPerHour: Double) -> String {
        guard millimetersPerHour.isFinite else { return "– \(precipitation.rateSymbol)" }
        let converted = precipitation.convert(max(millimetersPerHour, 0))
        let number: String
        switch precipitation {
        case .mm:
            number = Self.fixed(converted, converted >= 9.95 ? 0 : 1)
        case .inches:
            number = Self.fixed(converted, converted >= 9.995 ? 1 : 2)
        }
        return "\(number) \(precipitation.rateSymbol)"
    }

    /// Formatted estimated snow depth (`"3.5 cm"` or `"1.4 in"`).
    func snowDepth(_ centimeters: Double, includeUnit: Bool = true) -> String {
        guard centimeters.isFinite else { return includeUnit ? "– \(precipitation.snowSymbol)" : "–" }
        let converted = precipitation.convertSnowCm(max(centimeters, 0))
        let number = Self.fixed(converted, converted >= 9.95 ? 0 : 1)
        return includeUnit ? "\(number) \(precipitation.snowSymbol)" : number
    }

    /// A gap between two models, such as "4.2°", "12 km/h", or "0.15 in".
    func delta(_ value: Double, metric: Metric) -> String {
        guard value.isFinite else { return "–" }
        let magnitude = abs(value)
        switch metric {
        case .temperature: return Self.fixed(temperature.convertDelta(magnitude), 1) + "°"
        default: return detailed(magnitude, metric: metric)
        }
    }

    /// Signed difference against consensus, such as "+1.4°", "−0.8°", "+6 km/h", "−0.5 mm", "−0.04 in", "+10%".
    func signedDelta(_ value: Double, metric: Metric) -> String {
        guard value.isFinite else { return "–" }
        let converted = convertDelta(value, metric: metric)
        guard converted.isFinite else { return "–" }
        let threshold: Double = switch metric {
        case .temperature: 0.05
        case .rain: precipitation == .inches ? 0.005 : 0.05
        case .wind, .clouds, .humidity: 0.5
        }
        let prefix: String
        if converted >= threshold {
            prefix = "+"
        } else if converted <= -threshold {
            prefix = "−"
        } else {
            prefix = ""
        }
        let magnitude = abs(converted)
        switch metric {
        case .temperature:
            return prefix + Self.fixed(magnitude < 0.05 ? 0 : magnitude, 1) + "°"
        case .wind:
            return prefix + Self.fixed(magnitude, 0) + " " + wind.symbol
        case .rain:
            let decimals = precipitation == .inches ? 2 : 1
            return prefix + Self.fixed(magnitude < threshold ? 0 : magnitude, decimals) + " " + precipitation.symbol
        case .clouds, .humidity:
            return prefix + Self.fixed(magnitude, 0) + "%"
        }
    }

    /// Formatted sea-level pressure in the user's preferred unit (`"1013 hPa"`, `"29.92 inHg"`, `"760 mmHg"`).
    func pressure(_ hpa: Double, includeUnit: Bool = true) -> String {
        guard hpa.isFinite else { return "–" }
        let converted = pressure.convert(hpa)
        guard converted.isFinite else { return "–" }
        let number = Self.fixed(converted, pressure.valueDecimals)
        return includeUnit ? "\(number) \(pressure.symbol)" : number
    }

    /// Formatted signed barometric pressure delta (`"+1.5"`, `"−0.19 inHg"`, etc.).
    func pressureDelta(_ deltaHpa: Double, includeUnit: Bool = false) -> String {
        guard deltaHpa.isFinite else { return "–" }
        let converted = pressure.convertDelta(deltaHpa)
        guard converted.isFinite else { return "–" }
        let decimals = pressure.deltaDecimals
        let threshold = decimals >= 2 ? 0.005 : 0.05
        let prefix: String
        if converted >= threshold {
            prefix = "+"
        } else if converted <= -threshold {
            prefix = "−"
        } else {
            prefix = ""
        }
        let mag = abs(converted)
        let number = prefix + Self.fixed(mag < threshold ? 0 : mag, decimals)
        return includeUnit ? "\(number) \(pressure.symbol)" : number
    }

    /// Formatted barometric storm-front marker label in the active pressure unit
    /// (e.g. `"Steep front · −0.19\u{00A0}inHg / 3\u{00A0}h"`, `"Rapid drop · −4.2\u{00A0}hPa / 3\u{00A0}h"`).
    func pressureFrontLabel(dropHpa: Double, windowHours: Int, isSevere: Bool) -> String {
        let prefix = isSevere ? "Steep front" : "Rapid drop"
        let delta = pressureDelta(dropHpa, includeUnit: true)
        return Self.nonBreakingUnits("\(prefix) · \(delta) / \(windowHours) h")
    }

    static func pressure(_ hpa: Double) -> String {
        UnitFormatter().pressure(hpa)
    }

    static func pressureDelta(_ deltaHpa: Double) -> String {
        UnitFormatter().pressureDelta(deltaHpa)
    }

    static func duration(minutes: Int) -> String {
        let safe = max(minutes, 0)
        let hours = safe / 60
        let mins = safe % 60
        if hours == 0 { return "\(mins)m" }
        if mins == 0 { return "\(hours)h" }
        return "\(hours)h \(mins)m"
    }

    static func dewPointComfort(_ celsius: Double) -> String {
        guard celsius.isFinite else { return "–" }
        if celsius < 10 { return "Dry" }
        if celsius < 16 { return "Comfortable" }
        if celsius < 21 { return "Humid" }
        return "Muggy"
    }

    static func uvValue(_ value: Double) -> String {
        guard value.isFinite else { return "–" }
        let safe = max(value, 0)
        if safe < 0.05 { return "0" }
        if safe < 10 { return Self.fixed(safe, 1) }
        return Self.fixed(safe, 0)
    }

    static func uvCategory(_ value: Double) -> String {
        guard value.isFinite else { return "Low" }
        if value < 3 { return "Low" }
        if value < 6 { return "Moderate" }
        if value < 8 { return "High" }
        if value < 11 { return "Very high" }
        return "Extreme"
    }

    /// Fixed number of decimals, with a real minus sign and never "-0".
    static func fixed(_ value: Double, _ decimals: Int) -> String {
        guard value.isFinite else { return "–" }
        let clampedDecimals = min(max(decimals, 0), 6)
        let scale = pow(10, Double(clampedDecimals))
        let rounded = (value * scale).rounded() / scale
        guard rounded.isFinite else { return "–" }
        let clean = rounded == 0 ? 0.0 : rounded
        let text = String(format: "%.\(clampedDecimals)f", locale: Locale(identifier: "en_US_POSIX"), abs(clean))
        return clean < 0 ? "−" + text : text
    }

    /// Replaces ordinary spaces immediately preceding unit/meridiem tokens (`inHg`, `hPa`, `mmHg`,
    /// `mph`, `km/h`, `kt`, `m/s`, `in/h`, `mm/h`, `in`, `mm`, `cm`, `µg/m³`, `AM`, `PM`, `h`, `d`)
    /// after a digit with a non-breaking space (`\u{00A0}`) so copy never orphans units across line breaks.
    static func nonBreakingUnits(_ text: String) -> String {
        guard text.contains(" ") else { return text }
        let unitTokens: [String] = [
            "inHg", "mmHg", "hPa",
            "km/h", "mph", "m/s", "kt",
            "in/h", "mm/h", "in", "mm", "cm",
            "µg/m³",
            "AM", "PM",
            "h", "d",
        ]
        var result = text
        for token in unitTokens {
            let needle = " \(token)"
            var searchStart = result.startIndex
            while let range = result.range(of: needle, range: searchStart..<result.endIndex) {
                let beforeSpace = range.lowerBound > result.startIndex ? result.index(before: range.lowerBound) : nil
                let afterToken = range.upperBound < result.endIndex ? result[range.upperBound] : nil
                let precededByDigit = beforeSpace.map { result[$0].isASCII && result[$0].isNumber } ?? false
                let followedByBoundary = afterToken.map { !($0.isLetter || $0.isNumber) } ?? true
                if precededByDigit && followedByBoundary {
                    let replacement = "\u{00A0}\(token)"
                    result.replaceSubrange(range, with: replacement)
                    searchStart = result.index(range.lowerBound, offsetBy: replacement.count)
                } else {
                    searchStart = range.upperBound
                }
            }
        }
        return result
    }

    /// Trailing connector words (prepositions, articles, conjunctions) that should never dangle
    /// immediately before an ellipsis (`…`) when truncating prose at a word boundary.
    private static let danglingTrailingWords: Set<String> = [
        "a", "an", "the", "this", "that", "these", "those",
        "and", "or", "but", "nor", "yet", "so", "vs", "versus",
        "across", "after", "against", "along", "amid", "among", "around", "as", "at",
        "before", "behind", "below", "beneath", "beside", "between", "beyond", "by",
        "during", "for", "from", "in", "inside", "into", "near", "of", "off", "on",
        "onto", "out", "outside", "over", "past", "per", "through", "throughout",
        "till", "to", "toward", "towards", "under", "until", "up", "upon", "via",
        "with", "within", "without",
    ]

    private static let trailingTrimPunctuation: Set<Character> = [
        ",", ";", ":", ".", "·", "-", "–", "—", "(", "[", "/",
    ]

    /// Normalizes ordinary whitespace runs while preserving non-breaking spaces (`\u{00A0}`)
    /// and binding numeric values to their units so quantities stay atomic during truncation.
    private static func normalizeForWordFit(_ text: String) -> String {
        let bound = nonBreakingUnits(text)
        var tokens: [String] = []
        var current = ""
        for ch in bound {
            if ch == "\u{00A0}" {
                current.append(ch)
            } else if ch.isWhitespace || ch.isNewline {
                if !current.isEmpty {
                    tokens.append(current)
                    current = ""
                }
            } else {
                current.append(ch)
            }
        }
        if !current.isEmpty {
            tokens.append(current)
        }
        return tokens.joined(separator: " ")
    }

    /// Trims trailing punctuation and dangling prepositions/articles/conjunctions from a word prefix
    /// before appending `…`. Returns `nil` if stripping leaves no tokens.
    private static func cleanWordPrefix(_ words: [String]) -> String? {
        var kept = words
        while var last = kept.last {
            while let ch = last.last, trailingTrimPunctuation.contains(ch) {
                last.removeLast()
            }
            if last.isEmpty {
                kept.removeLast()
                continue
            }
            if danglingTrailingWords.contains(last.lowercased()) {
                kept.removeLast()
                continue
            }
            kept[kept.count - 1] = last
            return kept.joined(separator: " ")
        }
        return nil
    }

    /// Fits `text` into the space accepted by `fits` using clean word-boundary truncation.
    /// - Returns the normalized string untouched if it already fits.
    /// - Otherwise trims at a word boundary, stripping trailing punctuation and dangling
    ///   prepositions/articles/conjunctions before appending `"…"` (never cutting mid-word
    ///   when at least one word fits).
    static func fitWordBoundary(_ text: String, fits: (String) -> Bool) -> String {
        let normalized = normalizeForWordFit(text)
        guard !normalized.isEmpty else { return "" }
        if fits(normalized) { return normalized }

        let words = normalized.split(separator: " ", omittingEmptySubsequences: true).map(String.init)
        guard !words.isEmpty else { return "" }

        // Prefer the longest cleaned word-boundary prefix that fits with an ellipsis.
        for count in stride(from: words.count, through: 1, by: -1) {
            guard let cleaned = cleanWordPrefix(Array(words.prefix(count))) else { continue }
            let candidate = cleaned + "…"
            if fits(candidate) {
                return candidate
            }
        }

        // If every word in the fitting prefix was a dangling word (e.g. "in the and"), keep raw whole words.
        for count in stride(from: words.count, through: 1, by: -1) {
            var raw = words.prefix(count).joined(separator: " ")
            while let ch = raw.last, trailingTrimPunctuation.contains(ch) {
                raw.removeLast()
            }
            guard !raw.isEmpty else { continue }
            let candidate = raw + "…"
            if fits(candidate) {
                return candidate
            }
        }

        // Last resort: single unbroken token wider than the container; trim characters cleanly before "…".
        let chars = Array(normalized)
        var lo = 0
        var hi = chars.count
        var best = ""
        while lo <= hi {
            let mid = (lo + hi) / 2
            var prefix = String(chars.prefix(mid))
            while let ch = prefix.last, ch == " " || trailingTrimPunctuation.contains(ch) {
                prefix.removeLast()
            }
            let candidate = prefix + "…"
            if fits(candidate) {
                best = candidate
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return best.isEmpty ? (fits("…") ? "…" : "") : best
    }

    /// Character-budget convenience wrapper around `fitWordBoundary(_:fits:)`.
    static func truncateAtWordBoundary(_ text: String, maxCharacters: Int) -> String {
        guard maxCharacters > 0 else { return "" }
        return fitWordBoundary(text) { $0.count <= maxCharacters }
    }

    /// Singular/plural count phrasing (`"1 model"` vs `"6 models"`, `"1 advisory"` vs `"2 advisories"`).
    static func plural(_ count: Int, _ singular: String, _ plural: String? = nil) -> String {
        let noun = count == 1 ? singular : (plural ?? (singular + "s"))
        return "\(count) \(noun)"
    }

    /// Singular/plural model ratio phrasing (`"1/1 model"` vs `"4/6 models"`).
    static func modelRatio(_ matching: Int, of total: Int) -> String {
        total == 1 ? "\(matching)/1 model" : "\(matching)/\(total) models"
    }

    /// Singular/plural rain-agreement sentence (`"1 model sees rain"` vs `"3 of 6 models see rain"`).
    static func modelsSeeRain(_ rainy: Int, of total: Int) -> String {
        if total == 1 {
            return rainy == 1 ? "1 model sees rain" : "0 of 1 model sees rain"
        }
        return "\(rainy) of \(total) models see rain"
    }
}
