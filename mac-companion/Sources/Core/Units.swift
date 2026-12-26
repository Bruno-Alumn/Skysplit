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

/// Turns values stored in °C, m/s, mm and % into what is displayed.
struct UnitFormatter: Equatable, Sendable {
    var temperature: TemperatureUnit = .celsius
    var wind: WindUnit = .kmh

    func unitLabel(for metric: Metric) -> String {
        switch metric {
        case .temperature: return temperature.symbol
        case .wind: return wind.symbol
        case .rain: return "mm"
        case .clouds: return "%"
        }
    }

    /// In the displayed unit, as a number.
    func convert(_ value: Double, metric: Metric) -> Double {
        switch metric {
        case .temperature: return temperature.convert(value)
        case .wind: return wind.convert(value)
        case .rain, .clouds: return value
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

    /// "±0.8°": half the gap between the coldest and the warmest model.
    func halfSpread(_ envelope: Envelope) -> String {
        guard envelope.spread.isFinite else { return "±–" }
        return "±" + Self.fixed(temperature.convertDelta(envelope.spread) / 2, 1) + "°"
    }

    /// Bare number for the matrix, where the unit is given once for all cells.
    func compact(_ value: Double, metric: Metric) -> String {
        guard value.isFinite else { return "–" }
        switch metric {
        case .temperature, .wind, .clouds:
            return Self.fixed(convert(value, metric: metric), 0)
        case .rain:
            // Hundredths of a millimeter are noise: a short zero reads better in a narrow cell.
            if value < 0.05 { return "0" }
            return Self.fixed(value, value < 9.95 ? 1 : 0)
        }
    }

    /// Number with its unit, for the chart tooltip and the insights.
    func detailed(_ value: Double, metric: Metric) -> String {
        guard value.isFinite else { return "–" }
        switch metric {
        case .temperature: return temperature(value, decimals: 1)
        case .wind: return Self.fixed(wind.convert(value), 0) + " " + wind.symbol
        case .rain: return Self.fixed(value, 1) + " mm"
        case .clouds: return Self.fixed(value, 0) + "%"
        }
    }

    /// A gap between two models, such as "4.2°" or "12 km/h".
    func delta(_ value: Double, metric: Metric) -> String {
        guard value.isFinite else { return "–" }
        switch metric {
        case .temperature: return Self.fixed(temperature.convertDelta(value), 1) + "°"
        default: return detailed(value, metric: metric)
        }
    }

    /// Signed difference against consensus, such as "+1.4°", "−0.8°", "+6 km/h", "−0.5 mm", "+10%".
    func signedDelta(_ value: Double, metric: Metric) -> String {
        guard value.isFinite else { return "–" }
        let converted = convertDelta(value, metric: metric)
        guard converted.isFinite else { return "–" }
        let threshold: Double = (metric == .temperature || metric == .rain) ? 0.05 : 0.5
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
            return prefix + Self.fixed(magnitude < 0.05 ? 0 : magnitude, 1) + " mm"
        case .clouds:
            return prefix + Self.fixed(magnitude, 0) + "%"
        }
    }

    static func pressure(_ hpa: Double) -> String {
        guard hpa.isFinite else { return "–" }
        return "\(Int(hpa.rounded())) hPa"
    }

    static func pressureDelta(_ deltaHpa: Double) -> String {
        guard deltaHpa.isFinite else { return "–" }
        let prefix: String
        if deltaHpa >= 0.05 {
            prefix = "+"
        } else if deltaHpa <= -0.05 {
            prefix = "−"
        } else {
            prefix = ""
        }
        let mag = abs(deltaHpa)
        return prefix + Self.fixed(mag < 0.05 ? 0 : mag, 1)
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
        let text = String(format: "%.\(clampedDecimals)f", abs(rounded))
        return rounded < 0 ? "−" + text : text
    }
}
