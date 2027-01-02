// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI
import UIKit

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

/// Custom environment key enabling deterministic `-demo-increase-contrast` previews while
/// always honoring the real iOS Accessibility Increase Contrast setting (`colorSchemeContrast`).
private struct IncreaseContrastOverrideKey: EnvironmentKey {
    static let defaultValue = false
}

extension EnvironmentValues {
    var increaseContrastOverride: Bool {
        get { self[IncreaseContrastOverrideKey.self] }
        set { self[IncreaseContrastOverrideKey.self] = newValue }
    }

    /// Effective contrast combining system Increase Contrast with the optional demo launch override.
    var effectiveContrast: ColorSchemeContrast {
        (colorSchemeContrast == .increased || increaseContrastOverride) ? .increased : .standard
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
    static func elevated(_ scheme: ColorScheme, contrast: ColorSchemeContrast = .standard) -> Color {
        if contrast == .increased {
            return scheme == .dark ? Color(hex: 0x161A22) : Color(hex: 0xF0F2F6)
        }
        return scheme == .dark ? Color(hex: 0x101216) : Color(hex: 0xF7F8FA)
    }

    /// Subtle surface for active pills or compact controls.
    static func subtleFill(_ scheme: ColorScheme, contrast: ColorSchemeContrast = .standard) -> Color {
        if contrast == .increased {
            return scheme == .dark ? Color.white.opacity(0.12) : Color.black.opacity(0.075)
        }
        return scheme == .dark ? Color.white.opacity(0.07) : Color.black.opacity(0.045)
    }

    /// Crisp hairline rule that adapts cleanly to Increase Contrast.
    static func hairline(_ scheme: ColorScheme, contrast: ColorSchemeContrast = .standard) -> Color {
        let increased = contrast == .increased
        if scheme == .dark {
            return Color.white.opacity(increased ? 0.38 : 0.12)
        }
        return Color.black.opacity(increased ? 0.32 : 0.09)
    }

    /// Canonical hairline stroke width (`0.5pt` standard, `1pt` crisp hairline under Increase Contrast).
    static func hairlineWidth(_ contrast: ColorSchemeContrast) -> CGFloat {
        contrast == .increased ? 1.0 : 0.5
    }

    /// Crisp 1pt border token for inputs, segmented rails, badges, and secondary controls under Increase Contrast.
    static func controlBorder(_ scheme: ColorScheme, contrast: ColorSchemeContrast) -> Color {
        guard contrast == .increased else { return .clear }
        return scheme == .dark ? Color.white.opacity(0.48) : Color.black.opacity(0.38)
    }

    /// Secondary ink that stays calm native `.secondary` at standard contrast and steps up to
    /// high-legibility slate/silver under Increase Contrast.
    static func secondaryInk(_ scheme: ColorScheme, contrast: ColorSchemeContrast) -> Color {
        guard contrast == .increased else { return .secondary }
        return scheme == .dark ? Color(hex: 0xCDD3DC) : Color(hex: 0x363C45)
    }

    /// Crisp contrast-aware ink for the pinned iPad sidebar footer (`Tailscale Sync · N peers` + icon)
    /// so Dark and Increase Contrast modes remain unmistakably legible on elevated sidebar chrome.
    static func sidebarFooterInk(_ scheme: ColorScheme, contrast: ColorSchemeContrast) -> Color {
        if contrast == .increased {
            return scheme == .dark ? Color(hex: 0xDCE2EB) : Color(hex: 0x242A33)
        }
        return scheme == .dark ? Color(hex: 0xB4BCC8) : Color(hex: 0x4B525E)
    }

    static func accent(_ scheme: ColorScheme, contrast: ColorSchemeContrast = .standard) -> Color {
        if contrast == .increased {
            return scheme == .dark ? Color(hex: 0x6EBCFF) : Color(hex: 0x0B46BA)
        }
        return scheme == .dark ? Color(hex: 0x52A8FF) : Color(hex: 0x155FE6)
    }

    static func canvasHalo(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? .black : .white
    }

    static func color(for confidence: Confidence, scheme: ColorScheme) -> Color {
        Color(hex: scheme == .dark ? confidence.darkColor : confidence.lightColor)
    }

    /// Canonical `UIColor` token for `Confidence` (from `ConsensusEngine.swift`), used by high-DPI Share Card rendering.
    static func uiColor(for confidence: Confidence, isDark: Bool) -> UIColor {
        uiColor(hex: isDark ? confidence.darkColor : confidence.lightColor)
    }

    /// Canonical `UIColor` token for `WeatherModel` (from `WeatherModel.swift`), used by high-DPI Share Card rendering.
    static func uiColor(for model: WeatherModel, isDark: Bool) -> UIColor {
        uiColor(hex: isDark ? model.darkColor : model.lightColor)
    }

    static func uiColor(hex: UInt32, alpha: CGFloat = 1.0) -> UIColor {
        UIColor(
            red: CGFloat((hex >> 16) & 0xFF) / 255.0,
            green: CGFloat((hex >> 8) & 0xFF) / 255.0,
            blue: CGFloat(hex & 0xFF) / 255.0,
            alpha: alpha
        )
    }

    static func rain(_ scheme: ColorScheme, contrast: ColorSchemeContrast = .standard) -> Color {
        if contrast == .increased {
            return Color(hex: scheme == .dark ? 0x6EBCFF : 0x1149A8)
        }
        return Color(hex: scheme == .dark ? 0x52A8FF : 0x1C64D1)
    }

    static func snow(_ scheme: ColorScheme) -> Color {
        Color(hex: scheme == .dark ? 0xB8DCFF : 0x2563A8)
    }

    static func warning(_ scheme: ColorScheme, contrast: ColorSchemeContrast = .standard) -> Color {
        if contrast == .increased {
            return Color(hex: scheme == .dark ? 0xF7C95E : 0x7D4F00)
        }
        return color(for: .medium, scheme: scheme)
    }

    static func severityColor(_ severity: WeatherAdvisorySeverity, scheme: ColorScheme, contrast: ColorSchemeContrast = .standard) -> Color {
        if contrast == .increased {
            switch severity {
            case .extreme: return Color(hex: scheme == .dark ? 0xFF8A80 : 0xB31919)
            case .severe: return Color(hex: scheme == .dark ? 0xFFB066 : 0x9A4200)
            case .moderate: return warning(scheme, contrast: contrast)
            }
        }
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

    /// Interpolated thermal hue for a Celsius value, used for both matrix cells and temperature range bars.
    static func temperatureColor(_ celsius: Double, scheme: ColorScheme, opacity: Double? = nil) -> Color {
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
        let alpha = opacity ?? (scheme == .dark ? 0.14 : 0.17)
        if !celsius.isFinite || celsius <= stops[0].0 {
            let s = stops[0]
            return Color(.sRGB, red: s.1 / 255, green: s.2 / 255, blue: s.3 / 255, opacity: alpha)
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
                opacity: alpha
            )
        }
        let s = stops[stops.count - 1]
        return Color(.sRGB, red: s.1 / 255, green: s.2 / 255, blue: s.3 / 255, opacity: alpha)
    }

    /// Vivid temperature stop color for Days Ahead range gradients.
    static func temperatureGradientColor(_ celsius: Double, scheme: ColorScheme) -> Color {
        temperatureColor(celsius, scheme: scheme, opacity: 0.95)
    }

    /// Intensity-coded precipitation blue for the 24h Rain Timeline (never model rainbow hues).
    static func rainIntensityColor(mm: Double, scheme: ColorScheme) -> Color {
        guard mm.isFinite, mm > 0 else { return .clear }
        if mm < 0.5 {
            return Color(hex: scheme == .dark ? 0x64B5F6 : 0x56A8E8, opacity: scheme == .dark ? 0.72 : 0.78)
        } else if mm < 2.0 {
            return Color(hex: scheme == .dark ? 0x3B8EF3 : 0x1E6FD9, opacity: scheme == .dark ? 0.88 : 0.88)
        } else if mm < 5.0 {
            return Color(hex: scheme == .dark ? 0x2563EB : 0x154EB8, opacity: 0.95)
        } else {
            return Color(hex: scheme == .dark ? 0x4F46E5 : 0x1E3A8A, opacity: 1.0)
        }
    }

    /// Calm subtle background wash for Hourly Comparison matrix cells.
    static func cellColor(metric: Metric, value: Double, scheme: ColorScheme) -> Color {
        guard value.isFinite else { return .clear }
        let maxOpacity = scheme == .dark ? 0.50 : 0.36
        func scaled(_ hex: UInt32, _ intensity: Double) -> Color {
            let safe = intensity.isFinite ? intensity : 0
            return Color(hex: hex, opacity: min(max(safe, 0), 1) * maxOpacity)
        }
        switch metric {
        case .temperature:
            return temperatureColor(value, scheme: scheme, opacity: scheme == .dark ? 0.28 : 0.24)
        case .wind:
            return scaled(scheme == .dark ? 0x28C48B : 0x1BAF7A, 0.12 + max(value, 0) / 20)
        case .rain:
            return value < 0.05 ? .clear : scaled(scheme == .dark ? 0x4DA3FF : 0x2A78D6, 0.25 + (max(value, 0) / 6).squareRoot())
        case .clouds:
            return scaled(0x8A8F9A, max(value, 0) / 100)
        case .humidity:
            return scaled(scheme == .dark ? 0x47C5D6 : 0x1A8C9C, 0.15 + 0.85 * max(value, 0) / 100)
        }
    }

    /// Concise human condition label derived from `ConsensusSummary.symbolName`.
    static func conditionLabel(for symbolName: String) -> String {
        switch symbolName {
        case "sun.max.fill": return "Clear"
        case "moon.stars.fill": return "Clear night"
        case "cloud.sun.fill", "cloud.moon.fill": return "Partly cloudy"
        case "cloud.fill": return "Overcast"
        case "cloud.drizzle.fill": return "Light rain"
        case "cloud.rain.fill": return "Rain"
        case "cloud.heavyrain.fill": return "Heavy rain"
        case "cloud.snow.fill": return "Snow"
        case "wind": return "Windy"
        default: return "Fair"
        }
    }
}

extension String {
    private static let nonBreakingUnitRegex: NSRegularExpression? = try? NSRegularExpression(
        pattern: "(?<=[0-9°]) (?=(?:inHg|hPa|mmHg|km/h|mm/h|in/h|mph|m/s|kt|mm|in|cm|µg/m³|°F|°C|AM|PM|ms|pts|h)(?![A-Za-z]))",
        options: []
    )

    /// Binds numeric values to their trailing weather/time unit with a non-breaking space (`\u{00A0}`)
    /// so numbers never orphan from units (`1\u{00A0}h`, `29.92\u{00A0}inHg`, `42\u{00A0}mph`, `12:00\u{00A0}PM`)
    /// across `AX5` line wraps while leaving normal prose words untouched.
    var nonBreakingWeatherUnits: String {
        guard contains(" "), let regex = Self.nonBreakingUnitRegex else { return self }
        let range = NSRange(startIndex..<endIndex, in: self)
        return regex.stringByReplacingMatches(in: self, options: [], range: range, withTemplate: "\u{00A0}")
    }
}

extension UnitFormatter {
    /// Consistent chip/inline readout value with `°` / `%` or non-breaking metric unit.
    func chipValue(_ value: Double, metric: Metric) -> String {
        guard value.isFinite else { return "–" }
        switch metric {
        case .temperature:
            return temperature(value, decimals: 0)
        case .wind:
            return Self.fixed(wind.convert(max(value, 0)), 0) + "\u{00A0}" + wind.symbol
        case .rain:
            let converted = precipitation.convert(max(value, 0))
            if precipitation == .mm && converted < 0.05 { return "0\u{00A0}mm" }
            if precipitation == .inches && converted < 0.005 { return "0\u{00A0}in" }
            return precipitation(value).nonBreakingWeatherUnits
        case .clouds, .humidity:
            return Self.fixed(min(max(value, 0), 100), 0) + "%"
        }
    }

    /// Consistent Hourly Matrix cell text with `°` / `%` so temperature cells never drop `°`.
    func matrixCell(_ value: Double, metric: Metric) -> String {
        guard value.isFinite else { return "—" }
        switch metric {
        case .temperature:
            return temperature(value, decimals: 0)
        case .clouds, .humidity:
            return Self.fixed(min(max(value, 0), 100), 0) + "%"
        case .wind, .rain:
            return compact(value, metric: metric)
        }
    }

    /// Formatted spread range with consistent non-breaking units.
    /// Renders `"−14° to −9°"` / `"−4° to 6°"` whenever either formatted temperature bound is negative
    /// (eliminating double-minus `"−14°–−9°"`), keeping compact `"16°–20°"` when both are non-negative.
    func rangeText(min lo: Double, max hi: Double, metric: Metric, temperatureDecimals: Int = 0) -> String {
        guard lo.isFinite, hi.isFinite else { return "–" }
        switch metric {
        case .temperature:
            let loText = temperature(lo, decimals: temperatureDecimals)
            let hiText = temperature(hi, decimals: temperatureDecimals)
            let hasNegative = loText.hasPrefix("−") || loText.hasPrefix("-")
                || hiText.hasPrefix("−") || hiText.hasPrefix("-")
            return hasNegative ? "\(loText) to \(hiText)" : "\(loText)–\(hiText)"
        case .wind:
            return "\(compact(lo, metric: .wind))–\(compact(hi, metric: .wind))\u{00A0}\(wind.symbol)"
        case .rain:
            return "\(compact(lo, metric: .rain))–\(compact(hi, metric: .rain))\u{00A0}\(precipitation.symbol)"
        case .clouds, .humidity:
            return "\(compact(lo, metric: metric))%–\(compact(hi, metric: metric))%"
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
        case .humidity: return "Humidity"
        }
    }

    var name: String {
        switch self {
        case .temperature: return "Temperature"
        case .wind: return "Wind speed"
        case .rain: return "Rain"
        case .clouds: return "Cloud cover"
        case .humidity: return "Humidity"
        }
    }
}

/// Hairline horizontal rule separating minimalist sections without card clutter.
struct HairlineDivider: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast

    var body: some View {
        Rectangle()
            .fill(IOSTheme.hairline(scheme, contrast: contrast))
            .frame(height: IOSTheme.hairlineWidth(contrast))
    }
}

/// High-contrast switch style used ONLY when Increase Contrast is active;
/// standard contrast uses the 100% native iOS `.switch` toggle untouched.
private struct HighContrastSwitchToggleStyle: ToggleStyle {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        let onFill = IOSTheme.accent(scheme, contrast: contrast)
        let offFill = IOSTheme.elevated(scheme, contrast: contrast)
        let trackBorder = configuration.isOn
            ? (scheme == .dark ? Color.white.opacity(0.80) : Color.black.opacity(0.55))
            : IOSTheme.controlBorder(scheme, contrast: contrast)
        let thumbBorder = scheme == .dark ? Color.black.opacity(0.45) : Color.black.opacity(0.38)
        let toggleAction: () -> Void = {
            if reduceMotion {
                configuration.isOn.toggle()
            } else {
                withAnimation(.easeOut(duration: 0.16)) {
                    configuration.isOn.toggle()
                }
            }
        }

        HStack(alignment: .center, spacing: 12) {
            configuration.label
                .frame(maxWidth: .infinity, alignment: .leading)
            ZStack(alignment: configuration.isOn ? .trailing : .leading) {
                Capsule()
                    .fill(configuration.isOn ? onFill : offFill)
                    .overlay(
                        Capsule()
                            .strokeBorder(trackBorder, lineWidth: 1.5)
                    )
                    .frame(width: 51, height: 31)

                Circle()
                    .fill(Color.white)
                    .overlay(
                        Circle()
                            .strokeBorder(thumbBorder, lineWidth: 1.0)
                    )
                    .frame(width: 25, height: 25)
                    .padding(3)
            }
            .frame(minWidth: 51, minHeight: 44)
            .accessibilityHidden(true)
        }
        .contentShape(Rectangle())
        .onTapGesture(perform: toggleAction)
        .accessibilityElement(children: .combine)
        .accessibilityValue(configuration.isOn ? "On" : "Off")
        .accessibilityAddTraits(.isToggle)
        .accessibilityAction(.default, toggleAction)
    }
}

private struct ContrastAwareToggleModifier: ViewModifier {
    @Environment(\.effectiveContrast) private var contrast

    @ViewBuilder
    func body(content: Content) -> some View {
        if contrast == .increased {
            content.toggleStyle(HighContrastSwitchToggleStyle())
        } else {
            content.toggleStyle(.switch)
        }
    }
}

private struct ContrastBorderedCapsuleModifier: ViewModifier {
    let customBorder: Color?

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast

    func body(content: Content) -> some View {
        content
            .buttonBorderShape(.capsule)
            .overlay(
                Capsule()
                    .strokeBorder(
                        contrast == .increased
                            ? (customBorder ?? IOSTheme.controlBorder(scheme, contrast: contrast))
                            : Color.clear,
                        lineWidth: 1
                    )
                    .allowsHitTesting(false)
            )
    }
}

/// Crisp minimalist segmented control styled to match Skysplit's monochrome typography
/// while guaranteeing >= 44pt HIG touch targets without marshmallow pill bloat.
/// Metric selectors of 4–5 items stay on a single balanced row whenever natural widths fit
/// (`BalancedSegmentedRowLayout`), step cleanly into a balanced `3 + 2` two-row layout when
/// single-row overflows at larger text sizes, and adapt to a uniform 2-column grid (half-width
/// trailing slot for 5 items) at `AX3–AX5` so every option stays immediately visible and tappable.
struct IOSSegmentedBar<Item: Hashable>: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let items: [Item]
    @Binding var selection: Item
    var compact = false
    let title: (Item) -> String

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @ScaledMetric(relativeTo: .caption) private var compactHeight: CGFloat = 32
    @ScaledMetric(relativeTo: .footnote) private var regularHeight: CGFloat = 34

    private var useAdaptiveGrid: Bool {
        !compact
            && (4...5).contains(items.count)
            && horizontalSizeClass == .compact
            && dynamicTypeSize >= .accessibility3
    }

    private var supportsWrappedGrid: Bool {
        !compact && (4...5).contains(items.count)
    }

    private var thumbFill: Color {
        if scheme == .dark {
            return contrast == .increased ? Color(hex: 0x2A303B) : Color(hex: 0x22252B)
        }
        return Color.white
    }

    private var thumbBorder: Color {
        if contrast == .increased {
            return scheme == .dark ? Color.white.opacity(0.78) : Color.black.opacity(0.65)
        }
        return IOSTheme.hairline(scheme, contrast: contrast)
    }

    private var thumbBorderWidth: CGFloat {
        contrast == .increased ? 1.25 : 0.5
    }

    private var inactiveInk: Color {
        IOSTheme.secondaryInk(scheme, contrast: contrast)
    }

    var body: some View {
        let radius: CGFloat = compact ? 7 : 9
        let trackRadius: CGFloat = compact ? 9 : 11
        let visualSegmentHeight = compact
            ? min(compactHeight, dynamicTypeSize.isAccessibilitySize ? 54 : 44)
            : min(regularHeight, dynamicTypeSize.isAccessibilitySize ? 64 : 50)
        let adaptiveScroll = !compact && items.count >= 3
        let trackFill = IOSTheme.subtleFill(scheme, contrast: contrast)
        let trackBorder = IOSTheme.controlBorder(scheme, contrast: contrast)
        let trackBorderWidth: CGFloat = contrast == .increased ? 1.25 : 0

        if useAdaptiveGrid {
            adaptiveGrid(
                rows: twoColumnRows,
                tileHeight: max(44, visualSegmentHeight),
                strictNoShrink: false,
                balanceTrailingOddSlot: true,
                trackFill: trackFill,
                trackBorder: trackBorder,
                trackBorderWidth: trackBorderWidth
            )
        } else if supportsWrappedGrid {
            ViewThatFits(in: .horizontal) {
                segmentsRow(
                    radius: radius,
                    trackRadius: trackRadius,
                    visualSegmentHeight: visualSegmentHeight,
                    scrolling: false,
                    strictNoShrink: true,
                    includeTrackBackground: true,
                    trackFill: trackFill,
                    trackBorder: trackBorder,
                    trackBorderWidth: trackBorderWidth
                )

                if items.count == 5 {
                    adaptiveGrid(
                        rows: [Array(items.prefix(3)), Array(items.dropFirst(3))],
                        tileHeight: max(44, visualSegmentHeight),
                        strictNoShrink: true,
                        balanceTrailingOddSlot: false,
                        trackFill: trackFill,
                        trackBorder: trackBorder,
                        trackBorderWidth: trackBorderWidth
                    )
                }

                adaptiveGrid(
                    rows: twoColumnRows,
                    tileHeight: max(44, visualSegmentHeight),
                    strictNoShrink: false,
                    balanceTrailingOddSlot: true,
                    trackFill: trackFill,
                    trackBorder: trackBorder,
                    trackBorderWidth: trackBorderWidth
                )
            }
        } else if adaptiveScroll {
            ViewThatFits(in: .horizontal) {
                segmentsRow(
                    radius: radius,
                    trackRadius: trackRadius,
                    visualSegmentHeight: visualSegmentHeight,
                    scrolling: false,
                    strictNoShrink: true,
                    includeTrackBackground: true,
                    trackFill: trackFill,
                    trackBorder: trackBorder,
                    trackBorderWidth: trackBorderWidth
                )

                ScrollableSegmentedTrack(
                    selection: selection,
                    isFirstSelected: items.first == selection,
                    trackRadius: trackRadius,
                    trackHeight: visualSegmentHeight + 6,
                    trackFill: trackFill,
                    trackBorder: trackBorder,
                    trackBorderWidth: trackBorderWidth
                ) {
                    segmentsRow(
                        radius: radius,
                        trackRadius: trackRadius,
                        visualSegmentHeight: visualSegmentHeight,
                        scrolling: true,
                        strictNoShrink: true,
                        includeTrackBackground: false,
                        trackFill: trackFill,
                        trackBorder: trackBorder,
                        trackBorderWidth: trackBorderWidth
                    )
                }
            }
        } else {
            segmentsRow(
                radius: radius,
                trackRadius: trackRadius,
                visualSegmentHeight: visualSegmentHeight,
                scrolling: false,
                strictNoShrink: false,
                includeTrackBackground: true,
                trackFill: trackFill,
                trackBorder: trackBorder,
                trackBorderWidth: trackBorderWidth
            )
        }
    }

    private var twoColumnRows: [[Item]] {
        stride(from: 0, to: items.count, by: 2).map { Array(items[$0..<min($0 + 2, items.count)]) }
    }

    private func adaptiveGrid(
        rows: [[Item]],
        tileHeight: CGFloat,
        strictNoShrink: Bool,
        balanceTrailingOddSlot: Bool,
        trackFill: Color,
        trackBorder: Color,
        trackBorderWidth: CGFloat
    ) -> some View {
        let tileRadius: CGFloat = 10
        let containerPadding: CGFloat = 4
        let containerRadius: CGFloat = tileRadius + containerPadding
        let gridSpacing: CGFloat = 4

        return VStack(spacing: gridSpacing) {
            ForEach(rows.indices, id: \.self) { rowIndex in
                let row = rows[rowIndex]
                HStack(spacing: gridSpacing) {
                    ForEach(row, id: \.self) { item in
                        let isSelected = selection == item
                        Button {
                            if reduceMotion {
                                selection = item
                            } else {
                                withAnimation(.easeOut(duration: 0.16)) {
                                    selection = item
                                }
                            }
                        } label: {
                            Text(title(item))
                                .font(Font.footnote.weight(isSelected ? .semibold : .medium))
                                .monospacedDigit()
                                .lineLimit(1)
                                .minimumScaleFactor(strictNoShrink ? 1.0 : 0.78)
                                .fixedSize(horizontal: strictNoShrink, vertical: false)
                                .foregroundStyle(isSelected ? Color.primary : inactiveInk)
                                .padding(.horizontal, 8)
                                .padding(.vertical, 4)
                                .frame(maxWidth: .infinity, minHeight: tileHeight)
                                .background(
                                    RoundedRectangle(cornerRadius: tileRadius, style: .continuous)
                                        .fill(isSelected ? thumbFill : Color.clear)
                                )
                                .overlay(
                                    RoundedRectangle(cornerRadius: tileRadius, style: .continuous)
                                        .strokeBorder(
                                            isSelected ? thumbBorder : Color.clear,
                                            lineWidth: thumbBorderWidth
                                        )
                                )
                                .shadow(
                                    color: isSelected && scheme == .light ? Color.black.opacity(0.06) : .clear,
                                    radius: 1.5,
                                    y: 0.5
                                )
                                .contentShape(RoundedRectangle(cornerRadius: tileRadius, style: .continuous))
                        }
                        .buttonStyle(.plain)
                        .id(item)
                        .accessibilityAddTraits(isSelected ? .isSelected : [])
                    }
                    if balanceTrailingOddSlot && row.count == 1 {
                        Color.clear
                            .frame(maxWidth: .infinity, minHeight: tileHeight)
                            .accessibilityHidden(true)
                    }
                }
            }
        }
        .padding(containerPadding)
        .background(
            RoundedRectangle(cornerRadius: containerRadius, style: .continuous)
                .fill(trackFill)
        )
        .overlay(
            RoundedRectangle(cornerRadius: containerRadius, style: .continuous)
                .strokeBorder(trackBorder, lineWidth: trackBorderWidth)
                .allowsHitTesting(false)
        )
    }

    private func segmentsRow(
        radius: CGFloat,
        trackRadius: CGFloat,
        visualSegmentHeight: CGFloat,
        scrolling: Bool,
        strictNoShrink: Bool,
        includeTrackBackground: Bool,
        trackFill: Color,
        trackBorder: Color,
        trackBorderWidth: CGFloat
    ) -> some View {
        let rowContent = ForEach(items, id: \.self) { item in
            let isSelected = selection == item
            Button {
                if reduceMotion {
                    selection = item
                } else {
                    withAnimation(.easeOut(duration: 0.16)) {
                        selection = item
                    }
                }
            } label: {
                Text(title(item))
                    .font((compact ? Font.caption : Font.footnote).weight(isSelected ? .semibold : .medium))
                    .monospacedDigit()
                    .lineLimit(1)
                    .minimumScaleFactor(strictNoShrink ? 1.0 : 0.78)
                    .fixedSize(horizontal: strictNoShrink, vertical: false)
                    .foregroundStyle(isSelected ? Color.primary : inactiveInk)
                    .padding(.horizontal, scrolling ? 12 : (compact ? 11 : (items.count >= 5 ? 6 : 8)))
                    .frame(
                        minWidth: 44,
                        maxWidth: (compact || scrolling) ? nil : .infinity,
                        minHeight: visualSegmentHeight
                    )
                    .background(
                        RoundedRectangle(cornerRadius: radius, style: .continuous)
                            .fill(isSelected ? thumbFill : Color.clear)
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: radius, style: .continuous)
                            .strokeBorder(
                                isSelected ? thumbBorder : Color.clear,
                                lineWidth: thumbBorderWidth
                            )
                    )
                    .shadow(
                        color: isSelected && scheme == .light ? Color.black.opacity(0.06) : .clear,
                        radius: 1.5,
                        y: 0.5
                    )
                    .frame(minHeight: max(44, visualSegmentHeight))
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .id(item)
            .accessibilityAddTraits(isSelected ? .isSelected : [])
        }

        return Group {
            if !compact && !scrolling && strictNoShrink {
                BalancedSegmentedRowLayout(spacing: 2) {
                    rowContent
                }
            } else {
                HStack(spacing: 2) {
                    rowContent
                }
            }
        }
        .padding(.horizontal, scrolling ? 4 : 3)
        .frame(minHeight: visualSegmentHeight + 6)
        .background {
            if includeTrackBackground {
                RoundedRectangle(cornerRadius: trackRadius, style: .continuous)
                    .fill(trackFill)
                    .overlay(
                        RoundedRectangle(cornerRadius: trackRadius, style: .continuous)
                            .strokeBorder(trackBorder, lineWidth: trackBorderWidth)
                    )
                    .frame(height: visualSegmentHeight + 6)
            }
        }
    }
}

/// Horizontal segmented row that uses exact equal segment widths when room permits, gracefully
/// allocates each segment's natural minimum width + equal slack on compact widths so no label
/// ("Humidity") can ever touch its rounded pill border, and lets `ViewThatFits` step to 2 rows
/// cleanly as soon as the sum of natural widths exceeds the container.
private struct BalancedSegmentedRowLayout: Layout {
    let spacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard !subviews.isEmpty else { return .zero }
        let idealSizes = subviews.map { $0.sizeThatFits(.unspecified) }
        let minWidths = idealSizes.map { max(44, ceil($0.width)) }
        let maxHeight = idealSizes.map(\.height).max() ?? 44
        let totalSpacing = spacing * CGFloat(max(subviews.count - 1, 0))
        let requiredWidth = minWidths.reduce(0, +) + totalSpacing
        let resolvedWidth: CGFloat
        if let proposed = proposal.width, proposed.isFinite {
            resolvedWidth = max(proposed, requiredWidth)
        } else {
            resolvedWidth = requiredWidth
        }
        return CGSize(width: resolvedWidth, height: maxHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard !subviews.isEmpty else { return }
        let minWidths = subviews.map { max(44, ceil($0.sizeThatFits(.unspecified).width)) }
        let totalSpacing = spacing * CGFloat(max(subviews.count - 1, 0))
        let availableForItems = max(bounds.width - totalSpacing, CGFloat(subviews.count))
        let equalSlot = availableForItems / CGFloat(subviews.count)
        let maxMinWidth = minWidths.max() ?? 44
        let useEqual = equalSlot >= maxMinWidth
        let requiredItemsWidth = minWidths.reduce(0, +)
        let bonusPerItem = max(availableForItems - requiredItemsWidth, 0) / CGFloat(subviews.count)

        var x = bounds.minX
        for (index, subview) in subviews.enumerated() {
            let width = useEqual ? equalSlot : (minWidths[index] + bonusPerItem)
            subview.place(
                at: CGPoint(x: x, y: bounds.midY),
                anchor: .leading,
                proposal: ProposedViewSize(width: width, height: bounds.height)
            )
            x += width + spacing
        }
    }
}

/// Horizontally scrolling segmented-bar container that applies a calm, scroll-aware 4-stop alpha
/// edge-fade mask along overflowing directions (so characters dissolve cleanly before touching the
/// rounded track frame), while preserving crisp Light, Dark, and Increase Contrast borders.
private struct ScrollableSegmentedTrack<Item: Hashable, Content: View>: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let selection: Item
    let isFirstSelected: Bool
    let trackRadius: CGFloat
    let trackHeight: CGFloat
    let trackFill: Color
    var trackBorder: Color = .clear
    var trackBorderWidth: CGFloat = 0
    @ViewBuilder let content: () -> Content

    private struct EdgeFadeState: Equatable {
        var leadingAlpha: CGFloat
        var trailingAlpha: CGFloat
        var viewportWidth: CGFloat

        static var initialOverflow: EdgeFadeState {
            EdgeFadeState(leadingAlpha: 0, trailingAlpha: 1, viewportWidth: 320)
        }
    }

    @State private var fadeState: EdgeFadeState = .initialOverflow

    var body: some View {
        let trackShape = RoundedRectangle(cornerRadius: trackRadius, style: .continuous)
        let maskStops = Self.edgeFadeStops(
            leadingAlpha: fadeState.leadingAlpha,
            trailingAlpha: fadeState.trailingAlpha,
            viewportWidth: fadeState.viewportWidth,
            borderInset: trackBorderWidth + 2
        )

        ScrollViewReader { proxy in
            scrolledContent
                .mask {
                    LinearGradient(
                        stops: maskStops,
                        startPoint: .leading,
                        endPoint: .trailing
                    )
                }
                .onAppear {
                    if !isFirstSelected {
                        DispatchQueue.main.async {
                            proxy.scrollTo(selection, anchor: .center)
                        }
                    }
                }
                .onChange(of: selection) { _, newValue in
                    if reduceMotion {
                        proxy.scrollTo(newValue, anchor: .center)
                    } else {
                        withAnimation(.easeOut(duration: 0.18)) {
                            proxy.scrollTo(newValue, anchor: .center)
                        }
                    }
                }
        }
        .frame(minHeight: max(44, trackHeight))
        .background {
            trackShape
                .fill(trackFill)
                .overlay(
                    trackShape
                        .strokeBorder(trackBorder, lineWidth: trackBorderWidth)
                        .allowsHitTesting(false)
                )
                .frame(height: trackHeight)
        }
    }

    /// Builds a smooth 4-stop ease-out alpha ramp on each overflowing edge so glyphs fade completely
    /// before reaching the rounded clip / Increase Contrast border (zero hard-clipped characters).
    private static func edgeFadeStops(
        leadingAlpha: CGFloat,
        trailingAlpha: CGFloat,
        viewportWidth: CGFloat,
        borderInset: CGFloat
    ) -> [Gradient.Stop] {
        let safeW = max(viewportWidth, 1)
        let fadeWidth = min(max(safeW * 0.16, 40), 64)
        let fadeFrac = Double(min(fadeWidth / safeW, 0.22))
        let insetFrac = Double(min(max(borderInset, 2) / safeW, CGFloat(fadeFrac) * 0.14))
        let span = max(fadeFrac - insetFrac, 0.01)

        let lAlpha = Double(min(max(leadingAlpha, 0), 1))
        let tAlpha = Double(min(max(trailingAlpha, 0), 1))

        var stops: [Gradient.Stop] = []
        if lAlpha > 0.01 {
            stops.append(.init(color: .black.opacity(1.0 - lAlpha), location: 0.0))
            stops.append(.init(color: .black.opacity(1.0 - lAlpha * 0.96), location: insetFrac))
            stops.append(.init(color: .black.opacity(1.0 - lAlpha * 0.62), location: insetFrac + span * 0.34))
            stops.append(.init(color: .black.opacity(1.0 - lAlpha * 0.20), location: insetFrac + span * 0.70))
            stops.append(.init(color: .black, location: fadeFrac))
        } else {
            stops.append(.init(color: .black, location: 0.0))
        }

        if tAlpha > 0.01 {
            stops.append(.init(color: .black, location: 1.0 - fadeFrac))
            stops.append(.init(color: .black.opacity(1.0 - tAlpha * 0.20), location: 1.0 - (insetFrac + span * 0.70)))
            stops.append(.init(color: .black.opacity(1.0 - tAlpha * 0.62), location: 1.0 - (insetFrac + span * 0.34)))
            stops.append(.init(color: .black.opacity(1.0 - tAlpha * 0.96), location: 1.0 - insetFrac))
            stops.append(.init(color: .black.opacity(1.0 - tAlpha), location: 1.0))
        } else {
            stops.append(.init(color: .black, location: 1.0))
        }

        return stops
    }

    @ViewBuilder
    private var scrolledContent: some View {
        if #available(iOS 18.0, *) {
            ScrollView(.horizontal, showsIndicators: false) {
                content()
            }
            .onScrollGeometryChange(for: EdgeFadeState.self) { geo in
                Self.computeFadeState(
                    leadingOffset: geo.contentOffset.x + geo.contentInsets.leading,
                    contentWidth: geo.contentSize.width,
                    viewportWidth: geo.containerSize.width
                )
            } action: { _, next in
                if fadeState != next {
                    fadeState = next
                }
            }
        } else {
            ScrollView(.horizontal, showsIndicators: false) {
                content()
                    .background(
                        GeometryReader { contentGeo in
                            Color.clear.preference(
                                key: SegmentedScrollFrameKey.self,
                                value: contentGeo.frame(in: .named("ios-segmented-scroll"))
                            )
                        }
                    )
            }
            .coordinateSpace(name: "ios-segmented-scroll")
            .background(
                GeometryReader { viewportGeo in
                    Color.clear
                        .onAppear {
                            fadeState.viewportWidth = max(viewportGeo.size.width, 1)
                        }
                        .onChange(of: viewportGeo.size.width) { _, w in
                            fadeState.viewportWidth = max(w, 1)
                        }
                }
            )
            .onPreferenceChange(SegmentedScrollFrameKey.self) { rect in
                let next = Self.computeFadeState(
                    leadingOffset: -rect.minX,
                    contentWidth: rect.width,
                    viewportWidth: fadeState.viewportWidth
                )
                if fadeState != next {
                    fadeState = next
                }
            }
        }
    }

    private static func computeFadeState(
        leadingOffset: CGFloat,
        contentWidth: CGFloat,
        viewportWidth: CGFloat
    ) -> EdgeFadeState {
        let safeViewport = max(viewportWidth, 1)
        let maxScroll = max(contentWidth - safeViewport, 0)
        guard maxScroll > 1 else {
            return EdgeFadeState(leadingAlpha: 0, trailingAlpha: 0, viewportWidth: safeViewport)
        }
        let ramp: CGFloat = 24
        let clampedOffset = min(max(leadingOffset, 0), maxScroll)
        let leading = min(max(clampedOffset / ramp, 0), 1)
        let trailing = min(max((maxScroll - clampedOffset) / ramp, 0), 1)
        return EdgeFadeState(leadingAlpha: leading, trailingAlpha: trailing, viewportWidth: safeViewport)
    }
}

private struct SegmentedScrollFrameKey: PreferenceKey {
    static var defaultValue: CGRect = .zero
    static func reduce(value: inout CGRect, nextValue: () -> CGRect) {
        value = nextValue()
    }
}

/// Native SwiftUI wrapping flow layout so chip strips and chart legends wrap cleanly
/// onto balanced rows without ever clipping mid-word on narrow phones or iPad columns.
struct WrappingFlowLayout: Layout {
    var horizontalSpacing: CGFloat = 8
    var verticalSpacing: CGFloat = 6

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        let itemProposal = ProposedViewSize(width: maxWidth.isFinite ? maxWidth : nil, height: nil)
        var currentX: CGFloat = 0
        var currentY: CGFloat = 0
        var lineHeight: CGFloat = 0
        var maxLineWidth: CGFloat = 0

        for subview in subviews {
            let natural = subview.sizeThatFits(.unspecified)
            let size = natural.width > maxWidth ? subview.sizeThatFits(itemProposal) : natural
            let clampedWidth = maxWidth.isFinite ? min(size.width, maxWidth) : size.width
            if currentX > 0 && currentX + clampedWidth > maxWidth {
                maxLineWidth = max(maxLineWidth, currentX - horizontalSpacing)
                currentX = 0
                currentY += lineHeight + verticalSpacing
                lineHeight = 0
            }
            currentX += clampedWidth + horizontalSpacing
            lineHeight = max(lineHeight, size.height)
        }
        maxLineWidth = max(maxLineWidth, max(currentX - horizontalSpacing, 0))
        let totalHeight = currentY + lineHeight
        let resolvedWidth = maxWidth.isFinite ? min(maxWidth, max(maxLineWidth, 0)) : maxLineWidth
        return CGSize(width: resolvedWidth, height: totalHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let maxWidth = bounds.width
        let itemProposal = ProposedViewSize(width: maxWidth, height: nil)
        var currentX = bounds.minX
        var currentY = bounds.minY
        var lineHeight: CGFloat = 0

        for subview in subviews {
            let natural = subview.sizeThatFits(.unspecified)
            let size = natural.width > maxWidth ? subview.sizeThatFits(itemProposal) : natural
            let clampedWidth = min(size.width, maxWidth)
            if currentX > bounds.minX && currentX + clampedWidth > bounds.maxX + 0.5 {
                currentX = bounds.minX
                currentY += lineHeight + verticalSpacing
                lineHeight = 0
            }
            subview.place(
                at: CGPoint(x: currentX, y: currentY),
                anchor: .topLeading,
                proposal: ProposedViewSize(width: clampedWidth, height: size.height)
            )
            currentX += clampedWidth + horizontalSpacing
            lineHeight = max(lineHeight, size.height)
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

    /// Applies comfortable `.page` sheet sizing on iPadOS 18+ while remaining compatible with iOS 17.
    @ViewBuilder
    func pageSheetSizing() -> some View {
        if #available(iOS 18.0, *) {
            self.presentationSizing(.page)
        } else {
            self
        }
    }

    /// Applies crisp high-contrast switch outlines only when Increase Contrast is active;
    /// keeps standard contrast 100% native `.switch`.
    func contrastAwareToggleStyle() -> some View {
        modifier(ContrastAwareToggleModifier())
    }

    /// Adds a crisp concentric 1pt capsule hairline border around `.bordered` controls
    /// ONLY when Increase Contrast is active (zero change at standard contrast).
    func contrastBorderedControl(border: Color? = nil) -> some View {
        modifier(ContrastBorderedCapsuleModifier(customBorder: border))
    }

    /// Applies native iOS 26+ soft scroll-edge fade at the bottom so scrolling content
    /// transitions cleanly beneath the floating Liquid Glass tab bar.
    @ViewBuilder
    func softBottomScrollEdge() -> some View {
        if #available(iOS 26.0, *) {
            self.scrollEdgeEffectStyle(.soft, for: .bottom)
        } else {
            self
        }
    }
}
