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

/// Skysplit's minimalist visual tokens for iOS & iPadOS:
/// pure white in light mode, OLED true black in dark mode, crisp tabular typography,
/// and restrained color reserved strictly for weather data and model curves.
enum IOSTheme {
    static let brandStart = Color(hex: 0x155FE6)
    static let brandMiddle = Color(hex: 0x1C74EA)
    static let brandEnd = Color(hex: 0x38BDF8)

    static let horizontalPadding: CGFloat = 18
    static let sectionSpacing: CGFloat = 24
    static let cornerRadius: CGFloat = 12

    /// Pure white light canvas, OLED true black dark canvas.
    static func background(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? .black : .white
    }

    /// Subtle elevated wash for inset surfaces (sidebar, sheets, grouped bars).
    static func elevated(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color(hex: 0x101216) : Color(hex: 0xF7F8FA)
    }

    /// Subtle surface for active pills or compact controls.
    static func subtleFill(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color.white.opacity(0.07) : Color.black.opacity(0.045)
    }

    /// Crisp hairline rule that adapts cleanly to Increase Contrast.
    static func hairline(_ scheme: ColorScheme, contrast: ColorSchemeContrast = .standard) -> Color {
        let increased = contrast == .increased
        if scheme == .dark {
            return Color.white.opacity(increased ? 0.30 : 0.12)
        }
        return Color.black.opacity(increased ? 0.25 : 0.09)
    }

    static func accent(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color(hex: 0x52A8FF) : Color(hex: 0x155FE6)
    }

    static func canvasHalo(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? .black : .white
    }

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

    static func rain(_ scheme: ColorScheme) -> Color {
        Color(hex: scheme == .dark ? 0x52A8FF : 0x1C64D1)
    }

    static func snow(_ scheme: ColorScheme) -> Color {
        Color(hex: scheme == .dark ? 0xB8DCFF : 0x2563A8)
    }

    static func warning(_ scheme: ColorScheme) -> Color {
        color(for: .medium, scheme: scheme)
    }

    static func severityColor(_ severity: WeatherAdvisorySeverity, scheme: ColorScheme) -> Color {
        switch severity {
        case .extreme: return color(for: .low, scheme: scheme)
        case .severe: return Color(hex: scheme == .dark ? 0xFF9F43 : 0xC95B00)
        case .moderate: return color(for: .medium, scheme: scheme)
        }
    }

    static func aqiColor(_ value: Int, scale: AQIScale, scheme: ColorScheme) -> Color {
        switch scale {
        case .european:
            switch value {
            case ..<20: return Color(hex: scheme == .dark ? 0x3DBE6C : 0x0B7A34)
            case 20..<40: return Color(hex: scheme == .dark ? 0x7ED957 : 0x36730F)
            case 40..<60: return Color(hex: scheme == .dark ? 0xF2B33D : 0x9A6200)
            case 60..<80: return Color(hex: scheme == .dark ? 0xFF8C42 : 0xC95B00)
            default: return Color(hex: scheme == .dark ? 0xFF7B72 : 0xC62828)
            }
        case .us:
            switch value {
            case ..<51: return Color(hex: scheme == .dark ? 0x3DBE6C : 0x0B7A34)
            case 51..<101: return Color(hex: scheme == .dark ? 0xF2B33D : 0x9A6200)
            case 101..<151: return Color(hex: scheme == .dark ? 0xFF8C42 : 0xC95B00)
            default: return Color(hex: scheme == .dark ? 0xFF7B72 : 0xC62828)
            }
        }
    }

    private static func temperatureColor(_ celsius: Double, scheme: ColorScheme) -> Color {
        let stops: [(Double, Double, Double, Double)] = scheme == .dark
            ? [
                (-10, 0x8E, 0x7D, 0xFF),
                (2, 0x4F, 0x9D, 0xFF),
                (11, 0x3C, 0xC6, 0xCF),
                (18, 0xF5, 0xBE, 0x41),
                (26, 0xFF, 0x81, 0x48),
                (35, 0xFF, 0x50, 0x68),
            ]
            : [
                (-10, 0x5B, 0x4B, 0xC4),
                (2, 0x2F, 0x7D, 0xE1),
                (11, 0x22, 0xA6, 0xB3),
                (18, 0xE0, 0xA2, 0x1B),
                (26, 0xEC, 0x6A, 0x2C),
                (35, 0xC9, 0x24, 0x3F),
            ]
        let opacity = scheme == .dark ? 0.30 : 0.22
        if celsius <= stops[0].0 {
            let s = stops[0]
            return Color(.sRGB, red: s.1 / 255, green: s.2 / 255, blue: s.3 / 255, opacity: opacity)
        }
        for i in 1..<stops.count where celsius <= stops[i].0 {
            let lo = stops[i - 1]
            let hi = stops[i]
            let t = (celsius - lo.0) / (hi.0 - lo.0)
            return Color(
                .sRGB,
                red: (lo.1 + (hi.1 - lo.1) * t) / 255,
                green: (lo.2 + (hi.2 - lo.2) * t) / 255,
                blue: (lo.3 + (hi.3 - lo.3) * t) / 255,
                opacity: opacity
            )
        }
        let s = stops[stops.count - 1]
        return Color(.sRGB, red: s.1 / 255, green: s.2 / 255, blue: s.3 / 255, opacity: opacity)
    }

    static func cellColor(metric: Metric, value: Double, scheme: ColorScheme) -> Color {
        guard value.isFinite else { return .clear }
        let maxOpacity = scheme == .dark ? 0.44 : 0.34
        func scaled(_ hex: UInt32, _ intensity: Double) -> Color {
            let safe = intensity.isFinite ? intensity : 0
            return Color(hex: hex, opacity: min(max(safe, 0), 1) * maxOpacity)
        }
        switch metric {
        case .temperature:
            return temperatureColor(value, scheme: scheme)
        case .wind:
            return scaled(scheme == .dark ? 0x28C48B : 0x1BAF7A, max(value, 0) / 20)
        case .rain:
            return value < 0.05 ? .clear : scaled(scheme == .dark ? 0x4DA3FF : 0x2A78D6, 0.18 + (max(value, 0) / 6).squareRoot())
        case .clouds:
            return scaled(0x8A8F9A, max(value, 0) / 100)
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

/// Hairline horizontal rule separating minimalist sections without card clutter.
struct HairlineDivider: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast

    var body: some View {
        Rectangle()
            .fill(IOSTheme.hairline(scheme, contrast: contrast))
            .frame(height: contrast == .increased ? 1 : 0.5)
    }
}

/// Crisp minimalist segmented control styled to match Skysplit's monochrome typography.
struct IOSSegmentedBar<Item: Hashable>: View {
    let items: [Item]
    @Binding var selection: Item
    var compact = false
    let title: (Item) -> String

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .caption) private var compactHeight: CGFloat = 28
    @ScaledMetric(relativeTo: .footnote) private var regularHeight: CGFloat = 32

    var body: some View {
        let radius: CGFloat = compact ? 7 : 9
        let trackRadius: CGFloat = compact ? 9 : 11
        let minSegmentHeight = compact ? min(compactHeight, 44) : min(regularHeight, 48)
        let scrollAtA11y = !compact && dynamicTypeSize.isAccessibilitySize && items.count >= 3

        let segments = HStack(spacing: 2) {
            ForEach(items, id: \.self) { item in
                let isSelected = selection == item
                Button {
                    withAnimation(.easeOut(duration: 0.16)) {
                        selection = item
                    }
                } label: {
                    Text(title(item))
                        .font((compact ? Font.caption : Font.footnote).weight(isSelected ? .semibold : .medium))
                        .monospacedDigit()
                        .lineLimit(1)
                        .minimumScaleFactor(scrollAtA11y ? 1.0 : 0.78)
                        .fixedSize(horizontal: scrollAtA11y, vertical: false)
                        .foregroundStyle(isSelected ? Color.primary : Color.secondary)
                        .padding(.horizontal, scrollAtA11y ? 14 : (compact ? 10 : 8))
                        .padding(.vertical, 4)
                        .frame(maxWidth: (compact || scrollAtA11y) ? nil : .infinity, minHeight: minSegmentHeight)
                        .background(
                            RoundedRectangle(cornerRadius: radius, style: .continuous)
                                .fill(isSelected ? (scheme == .dark ? Color(hex: 0x22252B) : Color.white) : Color.clear)
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: radius, style: .continuous)
                                .strokeBorder(
                                    isSelected ? IOSTheme.hairline(scheme, contrast: contrast) : Color.clear,
                                    lineWidth: contrast == .increased ? 1 : 0.5
                                )
                        )
                        .shadow(
                            color: isSelected && scheme == .light ? Color.black.opacity(0.06) : .clear,
                            radius: 1.5,
                            y: 0.5
                        )
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        }
        .padding(3)
        .background(
            RoundedRectangle(cornerRadius: trackRadius, style: .continuous)
                .fill(IOSTheme.subtleFill(scheme))
        )

        if scrollAtA11y {
            ScrollView(.horizontal, showsIndicators: false) {
                segments
            }
        } else {
            segments
        }
    }
}

extension View {
    /// Measures the view's actual laid-out width without distorting ScrollView or stack sizing.
    func measureWidth(_ width: Binding<CGFloat>) -> some View {
        background(
            GeometryReader { geo in
                Color.clear
                    .onAppear {
                        if geo.size.width > 0 { width.wrappedValue = geo.size.width }
                    }
                    .onChange(of: geo.size.width) { _, newWidth in
                        if newWidth > 0 { width.wrappedValue = newWidth }
                    }
            }
        )
    }
}
