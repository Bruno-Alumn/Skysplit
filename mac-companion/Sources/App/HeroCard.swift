// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// What models say about right now, and the two things worth knowing about the next 48 hours.
struct HeroCard: View {
    @ObservedObject var store: WeatherStore
    let summary: ConsensusSummary

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isEditingCustomOutdoor = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var secondaryInk: Color {
        effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary
    }

    private var highLow: (text: String, spoken: String)? {
        DailyOutlook.headlineText(of: store.days, formatter: store.formatter)
    }

    var body: some View {
        let hairline = Theme.border(scheme, contrast: effectiveContrast)
        let hairlineWidth: CGFloat = effectiveContrast == .increased ? 1 : 0.5

        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 1) {
                    HStack(spacing: 6) {
                        SectionEyebrow(store.comparison?.isAccuracyWeighted == true ? "Weighted" : "Consensus now")
                            .fixedSize()
                        if store.comparison?.isAccuracyWeighted == true,
                           let temp = summary.temperature,
                           let unweighted = temp.unweightedMedian {
                            let delta = temp.median - unweighted
                            let displayDelta = store.formatter.temperature.convertDelta(delta)
                            let label: String = abs(displayDelta) >= 0.05
                                ? "Median \(store.formatter.temperature(unweighted, decimals: 1)) (\(store.formatter.signedDelta(delta, metric: .temperature)))"
                                : "Matches median"
                            Text(label)
                                .font(.system(size: 10, weight: .medium))
                                .monospacedDigit()
                                .foregroundStyle(secondaryInk)
                                .lineLimit(1)
                                .minimumScaleFactor(0.8)
                                .help("Accuracy-weighted consensus compared to standard equal-weight median")
                        }
                    }
                    Text(summary.temperature.map { store.formatter.temperature($0.median) } ?? "--°")
                        .font(.system(size: 44, weight: .semibold, design: .rounded))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.82)
                        .contentTransition(reduceMotion ? .identity : .numericText())
                        .padding(.vertical, -4)
                    if let highLow {
                        Text(highLow.text)
                            .font(.system(size: 12, weight: .medium))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                    }
                    if let temperature = summary.temperature, temperature.count >= 2 {
                        Text(range(of: temperature))
                            .font(.system(size: 11, weight: .medium))
                            .monospacedDigit()
                            .foregroundStyle(secondaryInk)
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                    }
                }
                .accessibilityElement(children: .combine)
                .accessibilityLabel(heroAccessibilityLabel)
                .accessibilityAddTraits(.isHeader)

                Spacer(minLength: 0)

                VStack(alignment: .trailing, spacing: 4) {
                    weatherIcon
                    AgreementLine(summary: summary, formatter: store.formatter)
                    rainLine
                }
            }

            if let nowcast = store.rainNowcast {
                RainApproachingChip(
                    nowcast: nowcast,
                    timeLabels: store.timeLabels,
                    onOpenRadar: { store.tab = .radar }
                )
            }

            Rectangle()
                .fill(hairline)
                .frame(height: hairlineWidth)

            HStack(alignment: .top, spacing: 0) {
                splitColumn
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.trailing, 8)

                Rectangle()
                    .fill(hairline)
                    .frame(width: hairlineWidth)
                    .padding(.vertical, 2)

                windowColumn
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.leading, 8)
            }

            if store.outdoorPreset == .custom && isEditingCustomOutdoor {
                CustomOutdoorThresholdsPanel(store: store)
            }
        }
        .padding(Theme.cardPadding)
        .card(cornerRadius: Theme.cornerRadius)
    }

    @ViewBuilder
    private var weatherIcon: some View {
        let symbol = summary.symbolName
        Image(systemName: symbol)
            .symbolRenderingMode(.palette)
            .foregroundStyle(iconPrimaryColor(for: symbol), iconSecondaryColor(for: symbol))
            .font(.system(size: 24, weight: .medium))
            .frame(height: 26)
            .accessibilityHidden(true)
    }

    private func iconPrimaryColor(for symbol: String) -> Color {
        switch symbol {
        case "sun.max.fill":
            return Color(hex: scheme == .dark ? 0xF5BE41 : 0xE5980B)
        case "moon.stars.fill":
            return scheme == .dark ? Color(hex: 0xD8E2F0) : Color(hex: 0x4A5B75)
        case "wind":
            return Color(hex: scheme == .dark ? 0x62C9A8 : 0x1A8C6A)
        default:
            return scheme == .dark ? Color(hex: 0xDCE1E8) : Color(hex: 0x6D7684)
        }
    }

    private func iconSecondaryColor(for symbol: String) -> Color {
        if symbol.contains("rain") || symbol.contains("drizzle") {
            return Theme.rain(scheme)
        }
        if symbol.contains("sun") {
            return Color(hex: scheme == .dark ? 0xF5BE41 : 0xE5980B)
        }
        if symbol.contains("snow") {
            return Color(hex: scheme == .dark ? 0x9BD2FF : 0x3D8FE0)
        }
        return scheme == .dark ? Color(hex: 0x9CA6B5) : Color(hex: 0x526074)
    }

    /// "7 models · 0.9°–8.4°" or "7 models · −14.2° to −9.2°"
    private func range(of temperature: Envelope) -> String {
        let formatter = store.formatter
        let span = formatter.temperatureRange(min: temperature.min, max: temperature.max, decimals: 1)
        return "\(UnitFormatter.plural(temperature.count, "model")) · \(span)"
    }

    private var heroAccessibilityLabel: String {
        let header = store.comparison?.isAccuracyWeighted == true ? "Accuracy-weighted consensus now" : "Consensus now"
        guard let temp = summary.temperature else {
            return ["\(header), no temperature data", highLow?.spoken].compactMap { $0 }.joined(separator: ", ")
        }
        var parts = ["\(header), \(store.formatter.temperature(temp.median)) \(store.formatter.temperature.spokenName)"]
        if let highLow {
            parts.append(highLow.spoken)
        }
        if temp.count >= 2 {
            parts.append("\(UnitFormatter.plural(temp.count, "model")) ranging from \(store.formatter.temperature(temp.min, decimals: 1)) to \(store.formatter.temperature(temp.max, decimals: 1))")
        }
        return parts.joined(separator: ", ")
    }

    // MARK: Rain

    @ViewBuilder
    private var rainLine: some View {
        if let outlook = summary.rainOutlook {
            let expected = summary.isRainExpected
            let tint = expected ? Theme.rain(scheme) : secondaryInk
            HStack(spacing: 4) {
                Image(systemName: expected ? "drop.fill" : "drop")
                    .font(.system(size: 9.5, weight: .semibold))
                    .foregroundStyle(tint)
                    .accessibilityHidden(true)
                Text(rainText(outlook))
                    .font(.system(size: 11, weight: expected ? .medium : .regular))
                    .monospacedDigit()
                    .foregroundStyle(expected ? tint : secondaryInk)
                    .lineLimit(1)
                    .minimumScaleFactor(0.82)
            }
            .help("Models seeing at least \(store.formatter.precipitation(0.1)) in the next \(ConsensusSummary.rainOutlookHours) hours")
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(
                AccessibilityFormatting.rainBadgeLabel(
                    outlook: outlook,
                    isRainExpected: expected,
                    rainStart: summary.rainStart,
                    now: store.comparison?.grid.start,
                    timeLabels: store.timeLabels
                )
            )
        }
    }

    private func rainText(_ outlook: RainAgreement) -> String {
        let hours = ConsensusSummary.rainOutlookHours
        guard summary.isRainExpected else {
            return "\(outlook.totalModels - outlook.rainyModels)/\(outlook.totalModels) dry for \(hours)\u{00A0}h"
        }
        let models = "\(outlook.rainyModels)/\(outlook.totalModels) rain"
        guard let start = summary.rainStart, let now = store.comparison?.grid.start else { return models }
        return UnitFormatter.nonBreakingUnits(start <= now ? "\(models) now" : "\(models) from \(store.timeLabels.time(start))")
    }

    // MARK: Insights

    private var splitColumn: some View {
        let formatter = store.formatter
        let split = store.biggestSplit
        return InsightCell(
            store: store,
            scrubber: store.scrubber,
            title: "Biggest split",
            value: split.map { split in
                "\(store.timeLabels.dayTime(split.time)) · \(formatter.delta(split.spread, metric: split.metric))"
            } ?? "Models agree",
            detail: split.map { split in
                "\(name(split.highestModelID)) \(short(split.highestValue, split.metric))"
                    + " vs \(name(split.lowestModelID)) \(short(split.lowestValue, split.metric))"
            } ?? "On \(store.metric.name.lowercased()) for 48\u{00A0}h",
            hour: split?.index
        ) {
            EmptyView()
        }
        .help("The hour of the next 48 where models disagree the most on \(store.metric.name.lowercased())")
    }

    private var windowColumn: some View {
        let window = store.outdoorWindow
        let preset = store.outdoorPreset
        let emptyDetail: String = switch preset {
        case .stargazing: "Too cloudy, wet or uncertain"
        case .custom: "No 2\u{00A0}h match for thresholds"
        default: "Too wet, windy or uncertain"
        }
        return InsightCell(
            store: store,
            scrubber: store.scrubber,
            title: "Best outdoor",
            value: window.map { UnitFormatter.nonBreakingUnits(store.timeLabels.range(from: $0.start, to: $0.end)) } ?? "None in 48\u{00A0}h",
            detail: window.map { "\($0.hours.count)\u{00A0}h · \($0.confidence.label) agreement" } ?? emptyDetail,
            hour: window?.hours.lowerBound
        ) {
            OutdoorPresetMenu(store: store, isEditingCustom: $isEditingCustomOutdoor)
        }
        .help("The best 2+ hour window in the next 48 h matching \(preset.label)")
    }

    private func name(_ modelID: String) -> String {
        WeatherModel.named(modelID)?.shortName ?? modelID
    }

    /// The unit is already next to the gap, on the line above.
    private func short(_ value: Double, _ metric: Metric) -> String {
        metric == .temperature ? store.formatter.temperature(value) : store.formatter.compact(value, metric: metric)
    }
}

/// Borderless typographic agreement readout: "• ±3.8° · Low agreement"
private struct AgreementLine: View {
    let summary: ConsensusSummary
    let formatter: UnitFormatter

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let dotColor = summary.confidence.map { Theme.color(for: $0, scheme: scheme) }
        HStack(spacing: 5) {
            if let dotColor {
                Circle()
                    .fill(dotColor)
                    .frame(width: 6.5, height: 6.5)
                    .accessibilityHidden(true)
            }
            Text(text)
                .font(.system(size: 11.5, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.82)
        }
        .help("± is half the gap between the coldest and the warmest model")
        .accessibilityElement(children: .combine)
        .accessibilityLabel(spokenAgreement)
    }

    private var spokenAgreement: String {
        guard let temperature = summary.temperature, let confidence = summary.confidence else {
            return "One model, nothing to compare"
        }
        return "Model spread \(formatter.halfSpread(temperature)) \(formatter.temperature.spokenName), \(confidence.label) agreement"
    }

    private var text: String {
        guard let temperature = summary.temperature, let confidence = summary.confidence else {
            return "One model, nothing to compare"
        }
        return "\(formatter.halfSpread(temperature)) · \(confidence.label) agreement"
    }
}

/// Borderless hairline-divided insight column. Clicking selects its hour in the 48 h chart and matrix.
private struct InsightCell<HeaderAccessory: View>: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var scrubber: Scrubber
    let title: String
    let value: String
    let detail: String
    let hour: Int?
    @ViewBuilder var headerAccessory: HeaderAccessory

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var isHovered = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var secondaryInk: Color {
        effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack(alignment: .center, spacing: 4) {
                Text(title)
                    .textCase(.uppercase)
                    .font(.system(size: 9.5, weight: .semibold))
                    .tracking(0.6)
                    .foregroundStyle(secondaryInk)
                    .lineLimit(1)
                Spacer(minLength: 2)
                headerAccessory
            }

            if let hour {
                Button {
                    store.toggleInsightHour(hour)
                } label: {
                    insightBody
                }
                .buttonStyle(.plain)
                .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                .onHover { isHovered = $0 }
                .accessibilityLabel(AccessibilityFormatting.insightPillLabel(title: title, value: value, detail: detail))
                .accessibilityHint(isSelected ? "Click to unpin this hour" : "Click to inspect this hour on the chart")
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            } else {
                insightBody
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel(AccessibilityFormatting.insightPillLabel(title: title, value: value, detail: detail))
            }
        }
    }

    private var insightBody: some View {
        VStack(alignment: .leading, spacing: 1.5) {
            Text(value)
                .font(.system(size: 12.5, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(isSelected ? Theme.accent(scheme) : .primary)
            Text(detail)
                .font(.system(size: 10.5))
                .monospacedDigit()
                .foregroundStyle(secondaryInk)
        }
        .lineLimit(1)
        .minimumScaleFactor(0.8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.vertical, 2)
        .padding(.horizontal, 4)
        .padding(.horizontal, -4)
        .background(
            RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                .fill(
                    isSelected
                        ? Theme.accent(scheme).opacity(scheme == .dark ? 0.16 : 0.09)
                        : (isHovered ? Theme.innerWash(scheme) : Color.clear)
                )
        )
        .contentShape(Rectangle())
    }

    private var isSelected: Bool {
        hour != nil && store.selectedDayIndex == nil && scrubber.pinned == hour
    }
}

/// Compact inline menu next to `BEST OUTDOOR` (`General ⌄`), replacing the 7-pill row.
private struct OutdoorPresetMenu: View {
    @ObservedObject var store: WeatherStore
    @Binding var isEditingCustom: Bool

    @Environment(\.colorScheme) private var scheme

    private var currentLabel: String {
        switch store.outdoorPreset {
        case .hiking: return "Hike"
        case .waterWind: return "Wind"
        default: return store.outdoorPreset.label
        }
    }

    var body: some View {
        HStack(spacing: 4) {
            Menu {
                ForEach(OutdoorPreset.allCases, id: \.self) { preset in
                    Button {
                        if preset == .custom {
                            store.outdoorPreset = .custom
                            isEditingCustom = true
                        } else {
                            store.outdoorPreset = preset
                            isEditingCustom = false
                        }
                    } label: {
                        if store.outdoorPreset == preset {
                            Label(preset.label, systemImage: "checkmark")
                        } else {
                            Text(preset.label)
                        }
                    }
                }
                if store.outdoorPreset == .custom {
                    Divider()
                    Button(isEditingCustom ? "Hide Thresholds" : "Edit Thresholds…") {
                        isEditingCustom.toggle()
                    }
                }
            } label: {
                Text(currentLabel)
                    .font(.system(size: 10, weight: .medium))
                    .foregroundStyle(store.outdoorPreset == .general ? .secondary : Theme.accent(scheme))
            }
            .menuStyle(.borderlessButton)
            .keyboardFocusRing(cornerRadius: 4, inset: -2)
            .fixedSize()
            .help("Choose outdoor activity preset (synced via Tailscale)")
            .accessibilityLabel("Outdoor preset: \(store.outdoorPreset.label)")

            if store.outdoorPreset == .custom {
                Button {
                    isEditingCustom.toggle()
                } label: {
                    Image(systemName: isEditingCustom ? "chevron.up" : "slider.horizontal.3")
                        .font(.system(size: 8.5, weight: .semibold))
                        .foregroundStyle(Theme.accent(scheme))
                }
                .buttonStyle(.plain)
                .keyboardFocusRing(cornerRadius: 4)
                .help(isEditingCustom ? "Hide custom thresholds" : "Edit custom thresholds")
                .accessibilityLabel(isEditingCustom ? "Hide custom thresholds" : "Edit custom thresholds")
            }
        }
    }
}

/// Inline "Rain approaching" nowcast chip shown when radar or models detect rain starting within 2 hours.
private struct RainApproachingChip: View {
    let nowcast: RainNowcast
    let timeLabels: TimeLabels
    let onOpenRadar: () -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var isHovered = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var secondaryInk: Color {
        effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary
    }

    var body: some View {
        let rainTint = Theme.rain(scheme)
        let countdown = ConsensusEngine.formatNowcastCountdown(
            minutes: nowcast.minutesUntilStart,
            approximate: nowcast.source == .models
        )
        let detail = buildDetail()

        Button(action: onOpenRadar) {
            HStack(spacing: 8) {
                Image(systemName: "drop.fill")
                    .font(.system(size: 10.5, weight: .semibold))
                    .foregroundStyle(rainTint)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 1) {
                    Text("Rain approaching \(countdown)")
                        .font(.system(size: 11.5, weight: .semibold))
                        .foregroundStyle(.primary)
                    Text(detail)
                        .font(.system(size: 10))
                        .monospacedDigit()
                        .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary)
                }
                .lineLimit(1)
                .truncationMode(.tail)
                Spacer(minLength: 4)
                HStack(spacing: 2) {
                    Text("Radar")
                        .font(.system(size: 11, weight: .semibold))
                    Image(systemName: "chevron.forward")
                        .font(.system(size: 9, weight: .bold))
                        .accessibilityHidden(true)
                }
                .foregroundStyle(rainTint)
            }
            .padding(.horizontal, 9)
            .padding(.vertical, 6)
            .background(
                RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                    .fill(rainTint.opacity(isHovered ? (scheme == .dark ? 0.24 : 0.14) : (scheme == .dark ? 0.16 : 0.09)))
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                    .strokeBorder(
                        rainTint.opacity(effectiveContrast == .increased ? 0.65 : (scheme == .dark ? 0.36 : 0.24)),
                        lineWidth: effectiveContrast == .increased ? 1 : 0.5
                    )
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .keyboardFocusRing(cornerRadius: Theme.controlRadius)
        .onHover { isHovered = $0 }
        .help("Open live precipitation radar")
        .accessibilityLabel("Rain approaching \(countdown), \(detail). Open radar.")
    }

    private func buildDetail() -> String {
        var parts = [timeLabels.time(nowcast.start)]
        switch nowcast.source {
        case .radar:
            parts.append("Radar")
        case .radarAndModels:
            if nowcast.totalModels > 0 {
                parts.append("Radar & \(UnitFormatter.modelRatio(nowcast.rainyModels, of: nowcast.totalModels))")
            } else {
                parts.append("Radar & models")
            }
        case .models:
            if nowcast.totalModels > 0 {
                parts.append(UnitFormatter.modelRatio(nowcast.rainyModels, of: nowcast.totalModels))
            }
        }
        if nowcast.intensityTier != .light {
            parts.append(nowcast.intensityTier.label)
        }
        return parts.joined(separator: " · ")
    }
}

/// Compact inline threshold customizer when the `Custom` outdoor preset is active.
private struct CustomOutdoorThresholdsPanel: View {
    @ObservedObject var store: WeatherStore

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var secondaryInk: Color {
        effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary
    }

    private static let windLimitsKmh: [Double] = [15, 20, 25, 35, 50]
    private static let cloudLimitsPct: [Double] = [20, 40, 60, 80, 100]
    private static let tempBands: [(min: Double, max: Double)] = [
        (-5, 15), (5, 25), (5, 30), (12, 28), (-15, 40),
    ]

    var body: some View {
        let current = store.customOutdoorThresholds.normalized()
        VStack(alignment: .leading, spacing: 6) {
            thresholdRow(label: "Sky") {
                ForEach(OutdoorDaylightMode.allCases, id: \.self) { mode in
                    chip(mode.label, accessibilityLabel: "Sky: \(mode.label)", selected: current.daylightMode == mode) {
                        var next = current
                        next.daylightMode = mode
                        store.customOutdoorThresholds = next
                    }
                }
            }
            thresholdRow(label: "Wind") {
                let nearest = Self.windLimitsKmh.min(by: { abs($0 - current.maxWindKmh) < abs($1 - current.maxWindKmh) }) ?? 25
                ForEach(Self.windLimitsKmh, id: \.self) { kmh in
                    let formatted = windLabel(kmh)
                    chip("≤\(formatted)", accessibilityLabel: "Max wind \(formatted)", selected: abs(nearest - kmh) < 0.1) {
                        var next = current
                        next.maxWindKmh = kmh
                        store.customOutdoorThresholds = next
                    }
                }
            }
            thresholdRow(label: "Clouds") {
                let nearest = Self.cloudLimitsPct.min(by: { abs($0 - current.maxCloudPct) < abs($1 - current.maxCloudPct) }) ?? 80
                ForEach(Self.cloudLimitsPct, id: \.self) { pct in
                    let label = pct >= 99.5 ? "Any" : "≤\(Int(pct))%"
                    chip(label, accessibilityLabel: "Max cloud cover \(label)", selected: abs(nearest - pct) < 0.1) {
                        var next = current
                        next.maxCloudPct = pct
                        store.customOutdoorThresholds = next
                    }
                }
            }
            thresholdRow(label: "Temp") {
                let nearestIdx = Self.tempBands.indices.min(by: { a, b in
                    let da = abs(Self.tempBands[a].min - current.minTempC) + abs(Self.tempBands[a].max - current.maxTempC)
                    let db = abs(Self.tempBands[b].min - current.minTempC) + abs(Self.tempBands[b].max - current.maxTempC)
                    return da < db
                }) ?? 2
                ForEach(Array(Self.tempBands.enumerated()), id: \.offset) { idx, band in
                    let label = (band.min <= -14 && band.max >= 39)
                        ? "Any"
                        : store.formatter.temperatureRange(min: band.min, max: band.max)
                    let spoken = (band.min <= -14 && band.max >= 39)
                        ? "Temperature range Any"
                        : "Temperature range \(tempLimit(band.min)) to \(tempLimit(band.max)) \(store.temperatureUnit.spokenName)"
                    chip(label, accessibilityLabel: spoken, selected: idx == nearestIdx) {
                        var next = current
                        next.minTempC = band.min
                        next.maxTempC = band.max
                        store.customOutdoorThresholds = next
                    }
                }
            }
        }
        .padding(.horizontal, 9)
        .padding(.vertical, 7)
        .background(
            RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                .fill(Theme.innerWash(scheme))
        )
        .overlay(
            RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                .strokeBorder(Theme.border(scheme, contrast: effectiveContrast), lineWidth: effectiveContrast == .increased ? 1 : 0.5)
        )
    }

    private func thresholdRow<Content: View>(label: String, @ViewBuilder content: () -> Content) -> some View {
        HStack(spacing: 6) {
            Text(label)
                .font(.system(size: 9.5, weight: .semibold))
                .foregroundStyle(.secondary)
                .frame(width: 40, alignment: .leading)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 4) {
                    content()
                }
            }
        }
    }

    private func chip(_ title: String, accessibilityLabel: String? = nil, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 9.5, weight: selected ? .semibold : .regular))
                .monospacedDigit()
                .foregroundStyle(selected ? (scheme == .dark ? Color.black : Color.white) : .primary)
                .padding(.horizontal, 6)
                .frame(height: 18)
                .background(
                    RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                        .fill(selected ? Color.primary : Color.clear)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                        .strokeBorder(
                            selected ? Color.primary : Theme.border(scheme, contrast: effectiveContrast),
                            lineWidth: 0.6
                        )
                )
        }
        .buttonStyle(.plain)
        .keyboardFocusRing(cornerRadius: Theme.controlRadius)
        .accessibilityLabel(accessibilityLabel ?? title)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func windLabel(_ kmh: Double) -> String {
        let converted = store.formatter.wind.convert(kmh / 3.6)
        return "\(UnitFormatter.fixed(converted, 0)) \(store.windUnit.symbol)"
    }

    private func tempLimit(_ celsius: Double) -> String {
        store.formatter.temperature(celsius)
    }
}
