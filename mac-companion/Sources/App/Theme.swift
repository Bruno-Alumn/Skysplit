// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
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

/// AppKit activation helper compatible with macOS 13 Ventura through macOS 26+.
enum AppActivation {
    @MainActor
    static func activate() {
        if #available(macOS 14.0, *) {
            NSApp.activate()
        } else {
            NSApp.activate(ignoringOtherApps: true)
        }
    }
}

/// Live display accessibility flags read directly from AppKit so an open popover refreshes immediately
/// when Reduce Transparency or Increase Contrast is toggled in System Settings.
struct DisplayAccessibility: Equatable, Sendable {
    var reduceTransparency: Bool
    var increaseContrast: Bool

    @MainActor
    static var current: DisplayAccessibility {
        DisplayAccessibility(
            reduceTransparency: NSWorkspace.shared.accessibilityDisplayShouldReduceTransparency,
            increaseContrast: NSWorkspace.shared.accessibilityDisplayShouldIncreaseContrast
        )
    }

    func resolvedContrast(_ fallback: ColorSchemeContrast) -> ColorSchemeContrast {
        increaseContrast ? .increased : .standard
    }
}

private struct DisplayAccessibilityKey: EnvironmentKey {
    static let defaultValue: DisplayAccessibility? = nil
}

extension EnvironmentValues {
    var displayAccessibility: DisplayAccessibility? {
        get { self[DisplayAccessibilityKey.self] }
        set { self[DisplayAccessibilityKey.self] = newValue }
    }

    var focusDemoTargets: Set<FocusDemoTarget> {
        get { self[FocusDemoTargetsKey.self] }
        set { self[FocusDemoTargetsKey.self] = newValue }
    }
}

/// Targets that `--focus-demo` snapshots can highlight to visually verify keyboard focus rings
/// across Light, Dark, and Increase Contrast without affecting unfocused production rendering.
enum FocusDemoTarget: String, Hashable, Sendable {
    case headerCityMenu
    case cityPagerPrevious
    case cityPagerNext
    case headerShare
    case headerRefresh
    case headerUnits
    case tabModels
    case tabRadar
    case tabAccuracy
    case metricSegment
    case modelLegendFirst
    case aemetKeyNotice
    case solarArc
    case pressureToggle
    case pressureChart
    case aqiScaleToggle
    case dailyRowFirst
    case dailyFocusChart
    case rainStrips
    case matrixStep
    case matrixModelFirst
    case matrixGrid
    case diagnosticsToggle
    case diagnosticsClearCache
    case diagnosticsRefresh
    case searchField
    case searchClear
    case searchDone
    case searchCurrentLocation
    case searchFirstSavedRow
    case searchRemoveCity
    case searchFirstResultRow
    case radarWindToggle
    case radarRingsToggle
    case radarCityPinsToggle
    case radarZoomIn
    case radarZoomOut
    case radarRecenter
    case radarCurrentLocation
    case radarPlay
    case radarScrubber
    case radarSpeed
    case radarRetry
    case accuracySegment
    case accuracyExport
    case accuracyWeightedToggle
    case accuracyTrendChart
    case syncEnableToggle
    case syncCopyEndpoint
    case syncPassphraseField
    case syncPassphraseReveal
    case syncGeneratePassphrase
    case syncAemetKeyField
    case syncAemetKeyReveal
    case syncClearAemetKey
    case syncAPIKeysToggle
    case syncRefreshPeers
    case syncAllPeers
    case syncFirstPeer
    case syncAddPeerField
    case syncAddPeerButton
}

private struct FocusDemoTargetsKey: EnvironmentKey {
    static let defaultValue: Set<FocusDemoTarget> = []
}

/// Observes system appearance (Light/Dark) and display accessibility (Reduce Transparency / Increase Contrast)
/// across macOS 13–26 so the menu-bar item and an open popover refresh live without closing and reopening.
@MainActor
final class AppearanceMonitor: ObservableObject {
    /// Non-observing default used by offline snapshots so renders stay deterministic.
    static let `static` = AppearanceMonitor()

    @Published private(set) var accessibility: DisplayAccessibility?
    @Published private(set) var revision = 0

    var onChange: (() -> Void)?

    private var appAppearanceObservation: NSKeyValueObservation?
    private var workspaceObserver: NSObjectProtocol?
    private var themeObserver: NSObjectProtocol?
    private var pendingNotify: DispatchWorkItem?
    private var lastAppearanceName: NSAppearance.Name?
    private var isStarted = false

    deinit {
        pendingNotify?.cancel()
        appAppearanceObservation?.invalidate()
        if let workspaceObserver {
            NSWorkspace.shared.notificationCenter.removeObserver(workspaceObserver)
        }
        if let themeObserver {
            DistributedNotificationCenter.default().removeObserver(themeObserver)
        }
    }

    /// Starts observing system appearance and display accessibility options.
    /// Deliberately avoids KVO on NSStatusBarButton.effectiveAppearance, which AppKit toggles
    /// while rendering menu-bar replicant snapshots and would otherwise create a redraw feedback loop.
    func start(observing _: NSStatusBarButton? = nil) {
        accessibility = .current
        lastAppearanceName = NSApplication.shared.effectiveAppearance.name
        guard !isStarted else { return }
        isStarted = true

        appAppearanceObservation = NSApplication.shared.observe(\.effectiveAppearance, options: [.new]) { [weak self] _, _ in
            Task { @MainActor [weak self] in
                self?.scheduleNotify()
            }
        }
        workspaceObserver = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.accessibilityDisplayOptionsDidChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.scheduleNotify()
            }
        }
        themeObserver = DistributedNotificationCenter.default().addObserver(
            forName: Notification.Name("AppleInterfaceThemeChangedNotification"),
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.scheduleNotify()
            }
        }
    }

    /// Re-reads display accessibility immediately (for example, when reopening the popover).
    func refresh() {
        guard isStarted else { return }
        let current = DisplayAccessibility.current
        if accessibility != current {
            accessibility = current
        }
    }

    /// Coalesces simultaneous KVO and distributed theme notifications onto the next run-loop turn.
    private func scheduleNotify() {
        pendingNotify?.cancel()
        let work = DispatchWorkItem { [weak self] in
            Task { @MainActor [weak self] in
                self?.applyChange()
            }
        }
        pendingNotify = work
        DispatchQueue.main.async(execute: work)
    }

    private func applyChange() {
        pendingNotify = nil
        let nextAccessibility = DisplayAccessibility.current
        let nextAppearanceName = NSApplication.shared.effectiveAppearance.name
        guard nextAccessibility != accessibility || nextAppearanceName != lastAppearanceName else { return }
        accessibility = nextAccessibility
        lastAppearanceName = nextAppearanceName
        revision &+= 1
        onChange?()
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

    /// Sized so Header, Tabs, Hero, Model Chips, Metric Picker, and the full 48h Chart + legend sit cleanly above the fold.
    static let popoverSize = CGSize(width: 424, height: 610)
    static let minPopoverHeight: CGFloat = 460
    static let margin: CGFloat = 14
    /// Container surface radius (`10pt`) — cards and top-level framed panels.
    static let cornerRadius: CGFloat = 10
    /// Inner control / interactive row radius (`6pt`).
    static let controlRadius: CGFloat = 6
    /// Unified card interior padding (`12pt`).
    static let cardPadding: CGFloat = 12

    /// High-contrast accent tuned for both light and dark modes.
    static func accent(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color(hex: 0x52A8FF) : Color(hex: 0x155FE6)
    }

    /// Minimalist card surface — crisp ink-on-light paper and elevated dark charcoal,
    /// adapting cleanly to vibrancy, Liquid Glass, and Reduced Transparency.
    static func cardFill(_ scheme: ColorScheme, reduceTransparency: Bool = false) -> Color {
        if scheme == .dark {
            return Color(hex: 0x1B1D21, opacity: reduceTransparency ? 1.0 : 0.78)
        }
        return Color(hex: 0xFFFFFF, opacity: reduceTransparency ? 1.0 : 0.72)
    }

    /// Subtle inner surface for nested pills (insights, controls) inside a card.
    static func innerWash(_ scheme: ColorScheme, isHovered: Bool = false) -> Color {
        if scheme == .dark {
            return Color.white.opacity(isHovered ? 0.10 : 0.055)
        }
        return Color.black.opacity(isHovered ? 0.065 : 0.038)
    }

    /// Crisp hairline border, strengthened automatically when Increase Contrast is active.
    static func border(_ scheme: ColorScheme, contrast: ColorSchemeContrast = .standard) -> Color {
        let increased = contrast == .increased
        if scheme == .dark {
            return Color.white.opacity(increased ? 0.28 : 0.10)
        }
        return Color.black.opacity(increased ? 0.24 : 0.09)
    }

    /// Opaque backdrop color matching the card surface, for Canvas halos that must stay synced with live theme switches.
    static func canvasHalo(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color(hex: 0x1B1D21) : Color(hex: 0xFFFFFF)
    }

    /// Always shown next to the name of the level, so that color is not the only way to tell them apart.
    static func color(for confidence: Confidence, scheme: ColorScheme) -> Color {
        Color(hex: scheme == .dark ? confidence.darkColor : confidence.lightColor)
    }

    /// Rain at its strongest. Lighter rain is more transparent.
    static func rain(_ scheme: ColorScheme) -> Color {
        Color(hex: scheme == .dark ? 0x52A8FF : 0x1C64D1)
    }

    /// For words. The orange of the system is too light to be read on a light background.
    static func warning(_ scheme: ColorScheme) -> Color {
        color(for: .medium, scheme: scheme)
    }

    /// High-contrast multi-stop thermal scale tuned so freezing, cold, cool, mild, and warm bands read distinctly.
    private static func temperatureColor(_ celsius: Double, scheme: ColorScheme) -> Color {
        // (temp °C, R, G, B, opacity)
        let stops: [(Double, Double, Double, Double, Double)] = scheme == .dark
            ? [
                (-12, 0x7A, 0x5C, 0xFF, 0.44),
                (-2,  0x4B, 0x7B, 0xFF, 0.40),
                (3,   0x2F, 0xA4, 0xFF, 0.34),
                (8,   0x1F, 0xBF, 0xB8, 0.30),
                (14,  0x63, 0xC4, 0x6A, 0.28),
                (20,  0xF5, 0xBE, 0x41, 0.34),
                (27,  0xFF, 0x7B, 0x3D, 0.40),
                (35,  0xFF, 0x4B, 0x63, 0.46),
            ]
            : [
                (-12, 0x53, 0x3F, 0xBF, 0.36),
                (-2,  0x2B, 0x62, 0xD9, 0.34),
                (3,   0x1D, 0x8C, 0xD4, 0.28),
                (8,   0x14, 0xA3, 0x9C, 0.26),
                (14,  0x4C, 0xA6, 0x56, 0.24),
                (20,  0xE0, 0x9E, 0x14, 0.30),
                (27,  0xE6, 0x60, 0x24, 0.35),
                (35,  0xC9, 0x24, 0x3F, 0.40),
            ]
        if celsius <= stops[0].0 {
            let s = stops[0]
            return Color(.sRGB, red: s.1 / 255, green: s.2 / 255, blue: s.3 / 255, opacity: s.4)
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
                opacity: lo.4 + (hi.4 - lo.4) * t
            )
        }
        let s = stops[stops.count - 1]
        return Color(.sRGB, red: s.1 / 255, green: s.2 / 255, blue: s.3 / 255, opacity: s.4)
    }

    /// Background of a cell of the matrix. Stays restrained so ink remains razor-sharp in both themes.
    ///
    /// - Parameter value: in the unit of the forecasts, so that colors don't change with the displayed unit.
    static func cellColor(metric: Metric, value: Double, scheme: ColorScheme = .light) -> Color {
        guard value.isFinite else { return .clear }
        let maxOpacity = scheme == .dark ? 0.44 : 0.36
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
        case .humidity:
            return scaled(scheme == .dark ? 0x47C5D6 : 0x1A8C9C, 0.15 + 0.85 * max(value, 0) / 100)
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

/// Unified instrument section-header grammar used across Models, Accuracy, and Tailscale Sync.
struct SectionEyebrow: View {
    let title: String

    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    init(_ title: String) {
        self.title = title
    }

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        Text(title)
            .textCase(.uppercase)
            .font(.system(size: 10, weight: .semibold))
            .tracking(0.7)
            .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary)
            .lineLimit(1)
            .accessibilityAddTraits(.isHeader)
    }
}

/// A clean minimalist surface with hairline border that respects vibrancy, Reduced Transparency, and Increase Contrast.
struct Card: ViewModifier {
    var cornerRadius: CGFloat = Theme.cornerRadius

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.displayAccessibility) private var displayAccessibility

    func body(content: Content) -> some View {
        let effectiveReduceTransparency = displayAccessibility?.reduceTransparency ?? reduceTransparency
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        content
            .background(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(Theme.cardFill(scheme, reduceTransparency: effectiveReduceTransparency))
            )
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(
                        Theme.border(scheme, contrast: effectiveContrast),
                        lineWidth: effectiveContrast == .increased ? 1 : 0.5
                    )
            )
    }
}

/// Tracks active keyboard focus inside the popover without triggering SwiftUI view invalidations,
/// allowing `StatusController`'s key monitor to yield Space to focused buttons and Left/Right to focused plots.
@MainActor
final class PopoverFocusTracker {
    private var controlIDs: Set<UUID> = []
    private var plotIDs: Set<UUID> = []

    var hasFocusedControl: Bool { !controlIDs.isEmpty }
    var hasFocusedPlot: Bool { !plotIDs.isEmpty }

    func setControlFocused(_ id: UUID, _ focused: Bool) {
        if focused {
            controlIDs.insert(id)
        } else {
            controlIDs.remove(id)
        }
    }

    func setPlotFocused(_ id: UUID, _ focused: Bool) {
        if focused {
            plotIDs.insert(id)
        } else {
            plotIDs.remove(id)
        }
    }

    func reset() {
        controlIDs.removeAll()
        plotIDs.removeAll()
    }
}

private struct PopoverFocusTrackerKey: EnvironmentKey {
    static let defaultValue: PopoverFocusTracker? = nil
}

extension EnvironmentValues {
    var popoverFocusTracker: PopoverFocusTracker? {
        get { self[PopoverFocusTrackerKey.self] }
        set { self[PopoverFocusTrackerKey.self] = newValue }
    }
}

/// Crisp, understated instrument keyboard focus ring for `.buttonStyle(.plain)` and borderless controls.
/// Zero visual noise when unfocused; renders a `1.5pt` (`2.0pt` in Increase Contrast) accent outline when
/// focused via macOS Full Keyboard Access or targeted by `--focus-demo`.
struct KeyboardFocusRing: ViewModifier {
    var cornerRadius: CGFloat = Theme.controlRadius
    var isCapsule: Bool = false
    var inset: CGFloat = 0
    var isFocusedOverride: Bool? = nil
    var demoTarget: FocusDemoTarget? = nil
    var tracksPlotFocus: Bool = false

    @FocusState private var isFocused: Bool
    @State private var focusToken = UUID()
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.focusDemoTargets) private var focusDemoTargets
    @Environment(\.popoverFocusTracker) private var focusTracker

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var liveFocused: Bool {
        isFocusedOverride ?? isFocused
    }

    private var showsRing: Bool {
        let demoFocused = demoTarget.map { focusDemoTargets.contains($0) } ?? false
        return liveFocused || demoFocused
    }

    private func reportFocus(_ focused: Bool) {
        if tracksPlotFocus {
            focusTracker?.setPlotFocused(focusToken, focused)
        } else {
            focusTracker?.setControlFocused(focusToken, focused)
        }
    }

    func body(content: Content) -> some View {
        let increased = effectiveContrast == .increased
        let lineWidth: CGFloat = increased ? 2.0 : 1.5
        let accent = Theme.accent(scheme)
        let ringColor = accent.opacity(increased ? 1.0 : (scheme == .dark ? 0.95 : 0.92))
        let glowColor = accent.opacity(increased ? (scheme == .dark ? 0.36 : 0.24) : (scheme == .dark ? 0.24 : 0.16))

        attachedFocus(to: content)
            .suppressSystemFocusEffect()
            .onAppear {
                if liveFocused { reportFocus(true) }
            }
            .onValueChange(of: liveFocused) { focused in
                reportFocus(focused)
            }
            .onDisappear {
                reportFocus(false)
            }
            .overlay {
                if showsRing {
                    focusOutline(lineWidth: lineWidth, color: ringColor)
                        .shadow(color: glowColor, radius: 1.5, y: 0)
                        .allowsHitTesting(false)
                }
            }
    }

    @ViewBuilder
    private func attachedFocus(to content: Content) -> some View {
        if isFocusedOverride != nil {
            content
        } else {
            content.focused($isFocused)
        }
    }

    @ViewBuilder
    private func focusOutline(lineWidth: CGFloat, color: Color) -> some View {
        if isCapsule {
            if inset < 0 {
                Capsule(style: .circular)
                    .inset(by: inset)
                    .stroke(color, lineWidth: lineWidth)
            } else {
                Capsule(style: .circular)
                    .inset(by: inset)
                    .strokeBorder(color, lineWidth: lineWidth)
            }
        } else {
            if inset < 0 {
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .inset(by: inset)
                    .stroke(color, lineWidth: lineWidth)
            } else {
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .inset(by: inset)
                    .strokeBorder(color, lineWidth: lineWidth)
            }
        }
    }
}

extension View {
    func card(cornerRadius: CGFloat = Theme.cornerRadius) -> some View {
        modifier(Card(cornerRadius: cornerRadius))
    }

    /// Applies an understated accent keyboard focus ring aligned to the control's shape.
    func keyboardFocusRing(
        cornerRadius: CGFloat = Theme.controlRadius,
        isCapsule: Bool = false,
        inset: CGFloat = 0,
        isFocusedOverride: Bool? = nil,
        demoTarget: FocusDemoTarget? = nil,
        tracksPlotFocus: Bool = false
    ) -> some View {
        modifier(KeyboardFocusRing(
            cornerRadius: cornerRadius,
            isCapsule: isCapsule,
            inset: inset,
            isFocusedOverride: isFocusedOverride,
            demoTarget: demoTarget,
            tracksPlotFocus: tracksPlotFocus
        ))
    }

    /// Suppresses macOS 14+ default system focus rectangles where a custom aligned focus ring is drawn.
    @ViewBuilder
    func suppressSystemFocusEffect() -> some View {
        if #available(macOS 14.0, *) {
            focusEffectDisabled(true)
        } else {
            self
        }
    }

    /// Deployment-safe `onChange` supporting macOS 13 Ventura without deprecation warnings on macOS 14–26+.
    @ViewBuilder
    func onValueChange<Value: Equatable>(of value: Value, perform action: @escaping (Value) -> Void) -> some View {
        if #available(macOS 14.0, *) {
            onChange(of: value) { _, newValue in
                action(newValue)
            }
        } else {
            onChange(of: value, perform: action)
        }
    }

    /// Deployment-safe Space key press handler for focused non-button controls on macOS 14+.
    /// On macOS 13 Ventura, `StatusController`'s key monitor handles Space for the Radar tab.
    @ViewBuilder
    func onSpaceKeyPress(perform action: @escaping () -> Void) -> some View {
        if #available(macOS 14.0, *) {
            onKeyPress(.space) {
                action()
                return .handled
            }
        } else {
            self
        }
    }
}

/// Compact bordered instrument button with deterministic `Theme.controlRadius` geometry and
/// Increase Contrast legibility across macOS 13–26+ (keeps custom `keyboardFocusRing` concentric).
struct InstrumentButtonStyle: ButtonStyle {
    var minHeight: CGFloat = 24
    var horizontalPadding: CGFloat = 10

    func makeBody(configuration: Configuration) -> some View {
        InstrumentButtonBody(
            configuration: configuration,
            minHeight: minHeight,
            horizontalPadding: horizontalPadding
        )
    }
}

private struct InstrumentButtonBody: View {
    let configuration: ButtonStyle.Configuration
    let minHeight: CGFloat
    let horizontalPadding: CGFloat

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.isEnabled) private var isEnabled
    @State private var isHovered = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        let increased = effectiveContrast == .increased
        let shape = RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
        let fill: Color = {
            if configuration.isPressed {
                return scheme == .dark ? Color.white.opacity(0.18) : Color.black.opacity(0.10)
            }
            if scheme == .dark {
                return Color.white.opacity(isHovered ? 0.14 : (increased ? 0.12 : 0.085))
            }
            return Color.white.opacity(isHovered ? 1.0 : 0.94)
        }()

        configuration.label
            .font(.system(size: 11.5, weight: .medium))
            .foregroundStyle(.primary)
            .padding(.horizontal, horizontalPadding)
            .frame(minHeight: minHeight)
            .background(shape.fill(fill))
            .overlay(
                shape.strokeBorder(
                    Theme.border(scheme, contrast: effectiveContrast),
                    lineWidth: increased ? 1 : 0.5
                )
            )
            .shadow(
                color: scheme == .light ? Color.black.opacity(0.06) : Color.clear,
                radius: 1,
                y: 0.5
            )
            .contentShape(shape)
            .opacity(isEnabled ? 1 : (increased ? 0.55 : 0.45))
            .onHover { isHovered = $0 && isEnabled }
    }
}

extension Text {
    /// Deployment-safe foreground color for Canvas-resolved `Text` (macOS 13–26+).
    func styled(_ color: Color) -> Text {
        if #available(macOS 14.0, *) {
            return foregroundStyle(color)
        } else {
            return foregroundColor(color)
        }
    }
}

// MARK: - Minimalist Navigation & Segmented Controls

/// Minimalist top-level tab strip with an ink underline — visually distinct from metric switchers below,
/// and consistent across macOS 13 Ventura through macOS 26/27 Tahoe.
struct UnderlineTabBar<Item: Hashable>: View {
    let items: [Item]
    @Binding var selection: Item
    var focusTarget: ((Item) -> FocusDemoTarget?)? = nil
    let title: (Item) -> String

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @FocusState private var focusedItem: Item?
    @State private var hovered: Item?

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        HStack(spacing: 0) {
            ForEach(Array(items.enumerated()), id: \.element) { index, item in
                let isSelected = selection == item
                let isHovered = hovered == item
                Button {
                    selection = item
                } label: {
                    VStack(spacing: 0) {
                        Text(title(item))
                            .font(.system(size: 12.5, weight: isSelected ? .semibold : .medium))
                            .foregroundStyle(labelColor(isSelected: isSelected, isHovered: isHovered))
                            .frame(maxWidth: .infinity)
                            .frame(height: 26)
                            .keyboardFocusRing(
                                cornerRadius: Theme.controlRadius,
                                isFocusedOverride: focusedItem == item,
                                demoTarget: focusTarget?(item)
                            )
                            .padding(.horizontal, 2)
                            .padding(.top, 2)
                            .padding(.bottom, 3)
                        Rectangle()
                            .fill(isSelected ? Color.primary : Color.clear)
                            .frame(height: effectiveContrast == .increased ? 2.5 : 2)
                            .padding(.horizontal, 12)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .focused($focusedItem, equals: item)
                .suppressSystemFocusEffect()
                .onHover { isHovering in
                    hovered = isHovering ? item : (hovered == item ? nil : hovered)
                }
                .accessibilityLabel("\(title(item)) tab")
                .accessibilityHint("Press \(index + 1) to switch to \(title(item))")
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        }
        .padding(.horizontal, Theme.margin)
        .overlay(alignment: .bottom) {
            Rectangle()
                .fill(Theme.border(scheme, contrast: effectiveContrast))
                .frame(height: effectiveContrast == .increased ? 1 : 0.5)
        }
    }

    private func labelColor(isSelected: Bool, isHovered: Bool) -> Color {
        if isSelected { return Color.primary }
        if isHovered { return Color.primary.opacity(0.85) }
        return effectiveContrast == .increased ? Color.primary.opacity(0.76) : Color.secondary
    }
}

/// Full-width or compact minimalist pill switcher. Replaces stock macOS `.segmented` pickers
/// which shrink and flatten inconsistently across macOS 13–26/27.
struct SegmentedBar<Item: Hashable>: View {
    let items: [Item]
    @Binding var selection: Item
    var compact = false
    var focusTarget: ((Item) -> FocusDemoTarget?)? = nil
    let title: (Item) -> String

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var hovered: Item?

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        let radius: CGFloat = compact ? 6 : 7
        let trackRadius: CGFloat = compact ? 8 : 9
        HStack(spacing: 2) {
            ForEach(items, id: \.self) { item in
                segmentButton(item, radius: radius)
            }
        }
        .padding(2)
        .background(
            RoundedRectangle(cornerRadius: trackRadius, style: .continuous)
                .fill(Color.primary.opacity(scheme == .dark ? 0.08 : 0.055))
        )
        .overlay(
            RoundedRectangle(cornerRadius: trackRadius, style: .continuous)
                .strokeBorder(
                    effectiveContrast == .increased ? Theme.border(scheme, contrast: effectiveContrast) : Color.clear,
                    lineWidth: effectiveContrast == .increased ? 1 : 0.5
                )
        )
    }

    private func segmentButton(_ item: Item, radius: CGFloat) -> some View {
        let isSelected = selection == item
        let isHovered = hovered == item
        let textColor: Color = isSelected
            ? .primary
            : (isHovered ? .primary.opacity(0.85) : (effectiveContrast == .increased ? .primary.opacity(0.78) : .secondary))
        let borderColor: Color = isSelected ? Theme.border(scheme, contrast: effectiveContrast) : .clear
        let shadowColor: Color = isSelected && scheme == .light ? Color.black.opacity(0.06) : .clear
        return Button {
            selection = item
        } label: {
            Text(title(item))
                .font(.system(size: compact ? 11 : 12, weight: isSelected ? .semibold : .medium))
                .monospacedDigit()
                .lineLimit(1)
                .minimumScaleFactor(0.85)
                .foregroundStyle(textColor)
                .padding(.horizontal, compact ? 9 : 6)
                .frame(maxWidth: compact ? nil : .infinity)
                .frame(height: compact ? 22 : 26)
                .background(
                    RoundedRectangle(cornerRadius: radius, style: .continuous)
                        .fill(pillFill(isSelected: isSelected, isHovered: isHovered))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: radius, style: .continuous)
                        .strokeBorder(borderColor, lineWidth: effectiveContrast == .increased ? 1 : 0.5)
                )
                .shadow(color: shadowColor, radius: 1.5, y: 0.5)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .keyboardFocusRing(cornerRadius: radius, demoTarget: focusTarget?(item))
        .onHover { isHovering in
            hovered = isHovering ? item : (hovered == item ? nil : hovered)
        }
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    private func pillFill(isSelected: Bool, isHovered: Bool) -> Color {
        if isSelected {
            return scheme == .dark ? Color(hex: 0x2A2D33) : Color.white
        }
        return isHovered ? Color.primary.opacity(0.04) : Color.clear
    }
}

/// Crisp native-proportioned switch toggle that always renders its active accent reliably across
/// macOS 13–26 and inactive/snapshot windows (avoiding grayed-out ON tracks on `NSSwitch`).
struct InstrumentSwitchStyle: ToggleStyle {
    var demoTarget: FocusDemoTarget? = nil

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isEnabled) private var isEnabled

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    func makeBody(configuration: Configuration) -> some View {
        let isOn = configuration.isOn
        let increased = effectiveContrast == .increased
        let trackFill: Color = isOn
            ? Theme.accent(scheme)
            : Color.primary.opacity(increased ? (scheme == .dark ? 0.24 : 0.22) : (scheme == .dark ? 0.16 : 0.14))
        let trackBorder: Color = isOn
            ? (increased ? Color.primary.opacity(scheme == .dark ? 0.35 : 0.25) : Color.clear)
            : Theme.border(scheme, contrast: effectiveContrast)

        Button {
            if reduceMotion {
                configuration.isOn.toggle()
            } else {
                withAnimation(.easeInOut(duration: 0.15)) {
                    configuration.isOn.toggle()
                }
            }
        } label: {
            ZStack(alignment: isOn ? .trailing : .leading) {
                Capsule(style: .circular)
                    .fill(trackFill)
                    .overlay(
                        Capsule(style: .circular)
                            .strokeBorder(trackBorder, lineWidth: increased ? 1 : 0.5)
                    )
                    .frame(width: 30, height: 17)

                Circle()
                    .fill(Color.white)
                    .overlay(
                        Circle()
                            .strokeBorder(
                                increased ? Color.black.opacity(scheme == .dark ? 0.35 : 0.28) : Color.clear,
                                lineWidth: 0.75
                            )
                    )
                    .shadow(color: Color.black.opacity(scheme == .dark ? 0.35 : 0.18), radius: 1.5, y: 0.5)
                    .frame(width: 13, height: 13)
                    .padding(.horizontal, 2)
            }
            .padding(3)
            .contentShape(Capsule(style: .circular))
        }
        .buttonStyle(.plain)
        .keyboardFocusRing(isCapsule: true, inset: 0, demoTarget: demoTarget)
        .opacity(isEnabled ? 1 : 0.45)
        .accessibilityValue(isOn ? "On" : "Off")
    }
}
