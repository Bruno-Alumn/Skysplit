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
        Self.fixed(temperature.convert(celsius), decimals) + "°"
    }

    /// "±0.8°": half the gap between the coldest and the warmest model.
    func halfSpread(_ envelope: Envelope) -> String {
        "±" + Self.fixed(temperature.convertDelta(envelope.spread) / 2, 1) + "°"
    }

    /// Bare number for the matrix, where the unit is given once for all cells.
    func compact(_ value: Double, metric: Metric) -> String {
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
        switch metric {
        case .temperature: return temperature(value, decimals: 1)
        case .wind: return Self.fixed(wind.convert(value), 0) + " " + wind.symbol
        case .rain: return Self.fixed(value, 1) + " mm"
        case .clouds: return Self.fixed(value, 0) + "%"
        }
    }

    /// A gap between two models, such as "4.2°" or "12 km/h".
    func delta(_ value: Double, metric: Metric) -> String {
        switch metric {
        case .temperature: return Self.fixed(temperature.convertDelta(value), 1) + "°"
        default: return detailed(value, metric: metric)
        }
    }

    /// Fixed number of decimals, with a real minus sign and never "-0".
    static func fixed(_ value: Double, _ decimals: Int) -> String {
        let scale = pow(10, Double(decimals))
        let rounded = (value * scale).rounded() / scale
        let text = String(format: "%.\(decimals)f", abs(rounded))
        return rounded < 0 ? "−" + text : text
    }
}
