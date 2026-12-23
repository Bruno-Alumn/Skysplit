// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

extension Color {
    init(hex: UInt32, opacity: Double = 1) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xFF) / 255,
            green: Double((hex >> 8) & 0xFF) / 255,
            blue: Double(hex & 0xFF) / 255,
            opacity: opacity
        )
    }
}

enum Theme {
    /// The split sky of the Skysplit icon.
    static let brandStart = Color(hex: 0x155FE6)
    static let brandMiddle = Color(hex: 0x1C74EA)
    static let brandEnd = Color(hex: 0x38BDF8)

    static let brandGradient = LinearGradient(
        stops: [
            .init(color: brandStart, location: 0),
            .init(color: brandMiddle, location: 0.55),
            .init(color: brandEnd, location: 1),
        ],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    static let popoverSize = CGSize(width: 420, height: 580)
    static let margin: CGFloat = 14
    static let cornerRadius: CGFloat = 10

    /// Always shown next to the name of the level, so that color is not the only way to tell them apart.
    static func color(for confidence: Confidence, scheme: ColorScheme) -> Color {
        switch (confidence, scheme) {
        case (.high, .dark): return Color(hex: 0x3DBE6C)
        case (.high, _): return Color(hex: 0x0B7A34)
        case (.medium, .dark): return Color(hex: 0xF2B33D)
        case (.medium, _): return Color(hex: 0x9A6200)
        case (.low, .dark): return Color(hex: 0xFF7B72)
        case (.low, _): return Color(hex: 0xC62828)
        }
    }

    /// Rain at its strongest. Lighter rain is more transparent.
    static func rain(_ scheme: ColorScheme) -> Color {
        Color(hex: scheme == .dark ? 0x4DA3FF : 0x1C64D1)
    }

    /// For words. The orange of the system is too light to be read on a light background.
    static func warning(_ scheme: ColorScheme) -> Color {
        color(for: .medium, scheme: scheme)
    }

    /// Background of a cell of the matrix. It stays light enough for the text to be readable in both themes.
    ///
    /// - Parameter value: in the unit of the forecasts, so that colors don't change with the displayed unit.
    static func cellColor(metric: Metric, value: Double) -> Color {
        let maxOpacity = 0.5
        func scaled(_ hex: UInt32, _ intensity: Double) -> Color {
            Color(hex: hex, opacity: min(max(intensity, 0), 1) * maxOpacity)
        }
        switch metric {
        case .temperature:
            // 13 °C is mild: colder is blue, warmer is orange.
            let intensity = (value - 13) / 22
            return scaled(intensity < 0 ? 0x2A78D6 : 0xE8552D, abs(intensity))
        case .wind:
            return scaled(0x1BAF7A, value / 20)
        case .rain:
            // Most of the time, it's less than 1 mm.
            return value < 0.05 ? .clear : scaled(0x2A78D6, 0.15 + (value / 6).squareRoot())
        case .clouds:
            return scaled(0x8A8F9A, value / 100)
        }
    }
}

extension WeatherModel {
    func color(_ scheme: ColorScheme) -> Color {
        Color(hex: scheme == .dark ? darkColor : lightColor)
    }
}

extension Metric {
    var title: String {
        switch self {
        case .temperature: return "Temp"
        case .wind: return "Wind"
        case .rain: return "Rain"
        case .clouds: return "Clouds"
        }
    }

    var name: String {
        switch self {
        case .temperature: return "Temperature"
        case .wind: return "Wind speed"
        case .rain: return "Rain"
        case .clouds: return "Cloud cover"
        }
    }
}

/// A rounded surface that sits on the popover without hiding its vibrancy.
struct Card: ViewModifier {
    func body(content: Content) -> some View {
        content
            .background(
                RoundedRectangle(cornerRadius: Theme.cornerRadius, style: .continuous)
                    .fill(Color.primary.opacity(0.045))
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.cornerRadius, style: .continuous)
                    .strokeBorder(Color.primary.opacity(0.08), lineWidth: 0.5)
            )
    }
}

extension View {
    func card() -> some View {
        modifier(Card())
    }
}
