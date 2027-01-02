// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Compact unified interactive model legend bar with current-hour readings.
/// Clicking toggles a model in or out of consensus/chart/matrix; hovering isolates its curve;
/// Option-clicking pins a model comparison against consensus.
struct ModelChips: View {
    @ObservedObject var store: WeatherStore
    var openSync: () -> Void = {}

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var focusedModelID: String?
    @State private var isAEMETNoticeHovered = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var secondaryInk: Color {
        effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary
    }

    init(store: WeatherStore, openSync: @escaping () -> Void = {}) {
        self.store = store
        self.openSync = openSync
        _focusedModelID = State(initialValue: store.scrubber.focusedModelID)
    }

    var body: some View {
        let showsAEMETPrompt = store.needsAEMETKeyForCurrentCity
            || (store.isCityInSpain && store.status(of: .aemet) == .failed(.invalidKey))
        let isInvalidKey = !store.needsAEMETKeyForCurrentCity
            && store.isCityInSpain
            && store.status(of: .aemet) == .failed(.invalidKey)

        VStack(alignment: .leading, spacing: 0) {
            ModelLegendFlow(horizontalSpacing: 4, verticalSpacing: 2) {
                ForEach(Array(store.visibleModels.enumerated()), id: \.element.id) { index, model in
                    let isOn = store.isEnabled(model)
                    let status = store.status(of: model)
                    ModelLegendItem(
                        model: model,
                        isOn: isOn,
                        isFocused: isOn && status != .needsKey && focusedModelID == model.id,
                        demoTarget: index == 0 ? .modelLegendFirst : nil,
                        status: status,
                        // The banner above says it when no model could be updated, and a refresh may still do it.
                        marksStale: !store.isRefreshing && !store.isShowingStaleForecasts,
                        value: value(of: model),
                        spokenValue: spokenValue(of: model),
                        localTimeLabels: store.localTimeLabels,
                        onHoverModel: { hovering in
                            if hovering && isOn && status != .needsKey {
                                store.scrubber.hoveredModelID = model.id
                            } else if !hovering && store.scrubber.hoveredModelID == model.id {
                                store.scrubber.hoveredModelID = nil
                            }
                        },
                        onAction: {
                            if status == .needsKey || status == .failed(.invalidKey) {
                                openSync()
                            } else if isOn && NSEvent.modifierFlags.contains(.option) {
                                store.scrubber.toggleModelFocus(model.id)
                            } else {
                                store.toggle(model)
                            }
                        }
                    )
                }
            }
            .padding(.horizontal, 6)
            .padding(.vertical, 5)
            .frame(maxWidth: .infinity, alignment: .leading)

            if showsAEMETPrompt {
                Rectangle()
                    .fill(Theme.border(scheme, contrast: effectiveContrast))
                    .frame(height: effectiveContrast == .increased ? 1 : 0.5)
                aemetNoticeRow(isInvalidKey: isInvalidKey)
            }
        }
        .card(cornerRadius: Theme.cornerRadius)
        .onReceive(
            store.scrubber.$hoveredModelID
                .combineLatest(store.scrubber.$pinnedModelID)
                .map { $0 ?? $1 }
                .removeDuplicates()
        ) { next in
            if focusedModelID != next { focusedModelID = next }
        }
    }

    /// Calm hairline-integrated footer row inside the model legend card, aligned on the exact 12 pt card grid.
    private func aemetNoticeRow(isInvalidKey: Bool) -> some View {
        Button(action: openSync) {
            HStack(alignment: .firstTextBaseline, spacing: 5) {
                Image(systemName: isInvalidKey ? "exclamationmark.triangle.fill" : "key.fill")
                    .font(.system(size: 9.5, weight: .medium))
                    .foregroundStyle(isInvalidKey ? Theme.warning(scheme) : secondaryInk)
                    .accessibilityHidden(true)
                Text(isInvalidKey ? "AEMET key rejected" : "AEMET 1 h Spain model")
                    .font(.system(size: 11))
                    .foregroundStyle(isInvalidKey ? Theme.warning(scheme) : secondaryInk)
                    .lineLimit(1)
                Spacer(minLength: 8)
                Text(isInvalidKey ? "Fix key…" : "Set key…")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(Theme.accent(scheme))
                    .underline(isAEMETNoticeHovered)
            }
            .padding(.horizontal, 6)
            .padding(.vertical, 4)
            .background(
                RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                    .fill(isAEMETNoticeHovered ? Theme.innerWash(scheme, isHovered: true) : Color.clear)
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .aemetKeyNotice)
        .padding(.horizontal, 6)
        .padding(.vertical, 3)
        .onHover { isAEMETNoticeHovered = $0 }
        .help(
            isInvalidKey
                ? "AEMET rejected the API key. Open Tailscale Sync to fix it."
                : "Open Tailscale Sync to set or sync an AEMET API key for Spain's 1 h model."
        )
        .accessibilityLabel(
            isInvalidKey
                ? "AEMET key rejected. Fix key in Tailscale Sync."
                : "AEMET 1-hour Spain model requires an API key. Set key in Tailscale Sync."
        )
        .accessibilityHint("Opens Tailscale Sync and focuses the AEMET API key field.")
    }

    private func value(of model: WeatherModel) -> String? {
        guard let sample = store.activeComparison?.sample(model.id, at: 0),
              let value = ConsensusEngine.sanitizedMetricValue(sample, metric: store.metric) else { return nil }
        let formatter = store.formatter
        switch store.metric {
        case .temperature: return formatter.temperature(value, decimals: 1)
        case .clouds, .humidity: return formatter.compact(value, metric: store.metric) + "%"
        case .wind: return "\(formatter.compact(value, metric: .wind)) \(formatter.wind.symbol)"
        case .rain: return "\(formatter.compact(value, metric: .rain)) \(formatter.precipitation.symbol)"
        }
    }

    private func spokenValue(of model: WeatherModel) -> String? {
        guard let sample = store.activeComparison?.sample(model.id, at: 0),
              let value = ConsensusEngine.sanitizedMetricValue(sample, metric: store.metric) else { return nil }
        let formatter = store.formatter
        switch store.metric {
        case .temperature:
            return "\(formatter.temperature(value, decimals: 1)) \(formatter.temperature.spokenName)"
        case .wind, .rain, .clouds, .humidity:
            return formatter.detailed(value, metric: store.metric)
        }
    }
}

/// Flow-wrapping layout that distributes model legend entries across 2 balanced rows without orphan boxes.
private struct ModelLegendFlow: Layout {
    let horizontalSpacing: CGFloat
    let verticalSpacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        let rows = computeRows(maxWidth: maxWidth, subviews: subviews)
        let totalHeight = rows.reduce(CGFloat(0)) { acc, row in
            acc + row.height
        } + CGFloat(max(rows.count - 1, 0)) * verticalSpacing
        let maxRowWidth = rows.map(\.width).max() ?? 0
        return CGSize(
            width: proposal.width ?? maxRowWidth,
            height: totalHeight
        )
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let rows = computeRows(maxWidth: bounds.width, subviews: subviews)
        var y = bounds.minY
        for row in rows {
            var x = bounds.minX
            for item in row.items {
                let itemY = y + (row.height - item.size.height) / 2
                subviews[item.index].place(
                    at: CGPoint(x: x, y: itemY),
                    anchor: .topLeading,
                    proposal: ProposedViewSize(item.size)
                )
                x += item.size.width + horizontalSpacing
            }
            y += row.height + verticalSpacing
        }
    }

    private struct RowItem {
        let index: Int
        let size: CGSize
    }

    private struct Row {
        var items: [RowItem] = []
        var width: CGFloat = 0
        var height: CGFloat = 0
    }

    private func computeRows(maxWidth: CGFloat, subviews: Subviews) -> [Row] {
        var rows: [Row] = []
        var current = Row()
        for (index, subview) in subviews.enumerated() {
            let size = subview.sizeThatFits(.unspecified)
            let needed = current.items.isEmpty ? size.width : current.width + horizontalSpacing + size.width
            if !current.items.isEmpty && needed > maxWidth {
                rows.append(current)
                current = Row(items: [RowItem(index: index, size: size)], width: size.width, height: size.height)
            } else {
                current.items.append(RowItem(index: index, size: size))
                current.width = needed
                current.height = max(current.height, size.height)
            }
        }
        if !current.items.isEmpty {
            rows.append(current)
        }
        return rows
    }
}

private struct ModelLegendItem: View {
    let model: WeatherModel
    let isOn: Bool
    let isFocused: Bool
    var demoTarget: FocusDemoTarget? = nil
    let status: ModelStatus
    let marksStale: Bool
    let value: String?
    let spokenValue: String?
    let localTimeLabels: TimeLabels
    let onHoverModel: (Bool) -> Void
    let onAction: () -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var isHovered = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var secondaryInk: Color {
        effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary
    }

    var body: some View {
        Button(action: onAction) {
            HStack(spacing: 4.5) {
                Circle()
                    .strokeBorder(model.color(scheme), lineWidth: 1.5)
                    .background(Circle().fill(model.color(scheme).opacity(isOn ? 1 : 0)))
                    .frame(width: 7, height: 7)
                    .accessibilityHidden(true)
                Text(model.shortName)
                    .font(.system(size: 11, weight: isFocused ? .semibold : .medium))
                    .foregroundStyle(isOn ? .primary : secondaryInk)
                trailing
            }
            .lineLimit(1)
            // Rounding of the width would cut the value.
            .fixedSize(horizontal: true, vertical: false)
            .padding(.horizontal, 6)
            .frame(height: 21)
            .background(
                RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                    .fill(itemFill)
            )
            .opacity(isOn ? 1 : (effectiveContrast == .increased ? 0.78 : 0.62))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: demoTarget)
        .onHover { hovering in
            isHovered = hovering
            onHoverModel(hovering)
        }
        .help(tooltip)
        .accessibilityLabel(model.name)
        .accessibilityValue(accessibilityValueText)
        .accessibilityHint(accessibilityHintText)
        .accessibilityAddTraits(isFocused ? .isSelected : [])
    }

    private var itemFill: Color {
        if isFocused {
            return model.color(scheme).opacity(scheme == .dark ? 0.20 : 0.12)
        }
        if isHovered {
            return Theme.innerWash(scheme, isHovered: true)
        }
        return .clear
    }

    private var accessibilityValueText: String {
        switch status {
        case .needsKey:
            return "Needs AEMET API key"
        case .loading:
            return "Loading"
        case let .failed(failure):
            return "Unavailable: \(failure.message)"
        case .loaded:
            return isOn ? (spokenValue ?? value ?? "No data") : "Hidden"
        }
    }

    private var accessibilityHintText: String {
        switch status {
        case .needsKey, .failed(.invalidKey):
            return "Click to open Tailscale Sync and configure the AEMET API key."
        default:
            return isOn
                ? "Click to hide model. Option-click to compare against consensus."
                : "Click to show model."
        }
    }

    @ViewBuilder
    private var trailing: some View {
        switch status {
        case .loading:
            ProgressView().controlSize(.mini)
        case .needsKey:
            Image(systemName: "key.fill")
                .font(.system(size: 9))
                .foregroundStyle(secondaryInk)
        case .failed:
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 9.5))
                .foregroundStyle(Theme.warning(scheme))
        case let .loaded(_, isStale):
            if isOn {
                HStack(spacing: 2.5) {
                    if isStale && marksStale {
                        Image(systemName: "clock.arrow.circlepath").font(.system(size: 8.5))
                    }
                    Text(value ?? "–")
                        .font(.system(size: 11))
                        .monospacedDigit()
                }
                .foregroundStyle(secondaryInk)
            }
        }
    }

    private var tooltip: String {
        switch status {
        case .loading:
            return "\(model.name): loading"
        case .needsKey:
            return "\(model.name): Add or sync an AEMET API key in Tailscale Sync to enable official Spain forecasts."
        case let .failed(failure):
            return "\(model.name): \(failure.message)"
        case let .loaded(fetchedAt, isStale):
            let time = localTimeLabels.time(fetchedAt)
            let state = isStale ? "couldn't be updated, showing the forecast of \(time)" : "updated at \(time)"
            return "\(model.name): \(state). Click to \(isOn ? "hide" : "show"); Option-click to compare vs consensus."
        }
    }
}
