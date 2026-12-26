// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// One chip per model, with what it says for the current hour. Clicking a chip takes the model in or out of the
/// consensus, the chart and the matrix. Chips are also the legend of the chart.
struct ModelChips: View {
    @ObservedObject var store: WeatherStore
    var openSync: () -> Void = {}

    @State private var focusedModelID: String?
    private let columns = Array(repeating: GridItem(.flexible(), spacing: 6), count: 3)

    init(store: WeatherStore, openSync: @escaping () -> Void = {}) {
        self.store = store
        self.openSync = openSync
        _focusedModelID = State(initialValue: store.scrubber.focusedModelID)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            LazyVGrid(columns: columns, spacing: 6) {
                ForEach(store.visibleModels) { model in
                    let isOn = store.isEnabled(model)
                    let status = store.status(of: model)
                    ModelChip(
                        model: model,
                        isOn: isOn,
                        isFocused: isOn && status != .needsKey && focusedModelID == model.id,
                        status: status,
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
            if store.needsAEMETKeyForCurrentCity {
                aemetNoticeRow(
                    symbol: "key.fill",
                    text: "Add or sync an AEMET API key in Tailscale Sync to enable Spain's AEMET model.",
                    actionTitle: "Set Key…"
                )
            } else if store.isCityInSpain && store.status(of: .aemet) == .failed(.invalidKey) {
                aemetNoticeRow(
                    symbol: "exclamationmark.triangle.fill",
                    text: "AEMET rejected the API key. Update or re-sync it in Tailscale Sync.",
                    actionTitle: "Fix Key…"
                )
            }
        }
        .onReceive(
            store.scrubber.$hoveredModelID
                .combineLatest(store.scrubber.$pinnedModelID)
                .map { $0 ?? $1 }
                .removeDuplicates()
        ) { next in
            if focusedModelID != next { focusedModelID = next }
        }
    }

    private func aemetNoticeRow(symbol: String, text: String, actionTitle: String) -> some View {
        HStack(spacing: 5) {
            Image(systemName: symbol)
                .font(.system(size: 9.5))
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
            Text(text)
                .font(.system(size: 10.5))
                .foregroundStyle(.secondary)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 4)
            Button(actionTitle, action: openSync)
                .buttonStyle(.link)
                .font(.system(size: 10.5, weight: .medium))
        }
        .padding(.horizontal, 4)
    }

    private func value(of model: WeatherModel) -> String? {
        guard let value = store.comparison?.sample(model.id, at: 0)?[store.metric] else { return nil }
        let formatter = store.formatter
        switch store.metric {
        case .temperature: return formatter.temperature(value, decimals: 1)
        case .clouds: return formatter.compact(value, metric: .clouds) + "%"
        case .wind, .rain: return formatter.compact(value, metric: store.metric)
        }
    }

    private func spokenValue(of model: WeatherModel) -> String? {
        guard let value = store.comparison?.sample(model.id, at: 0)?[store.metric] else { return nil }
        let formatter = store.formatter
        switch store.metric {
        case .temperature:
            return "\(formatter.temperature(value, decimals: 1)) \(formatter.temperature.spokenName)"
        case .wind, .rain, .clouds:
            return formatter.detailed(value, metric: store.metric)
        }
    }
}

private struct ModelChip: View {
    let model: WeatherModel
    let isOn: Bool
    let isFocused: Bool
    let status: ModelStatus
    /// For the current hour. Nil when the model is off or has no data.
    let value: String?
    let spokenValue: String?
    let localTimeLabels: TimeLabels
    let onHoverModel: (Bool) -> Void
    let onAction: () -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var isHovered = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var effectiveReduceTransparency: Bool {
        displayAccessibility?.reduceTransparency ?? reduceTransparency
    }

    var body: some View {
        Button(action: onAction) {
            HStack(spacing: 0) {
                Circle()
                    .strokeBorder(model.color(scheme), lineWidth: 1.5)
                    .background(Circle().fill(model.color(scheme).opacity(isOn ? 1 : 0)))
                    .frame(width: 8, height: 8)
                    .accessibilityHidden(true)
                Text(model.shortName)
                    .font(.system(size: 11.5, weight: isFocused ? .semibold : .medium))
                    .foregroundStyle(isOn ? .primary : .secondary)
                    .padding(.leading, 6)
                Spacer(minLength: 4)
                trailing
            }
            .lineLimit(1)
            .padding(.horizontal, 8)
            .frame(height: 26)
            .background(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(chipFill)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(
                        isFocused
                            ? model.color(scheme).opacity(scheme == .dark ? 0.72 : 0.60)
                            : isOn
                                ? Theme.border(scheme, contrast: effectiveContrast)
                                : Color.primary.opacity(effectiveContrast == .increased ? 0.16 : 0.05),
                        lineWidth: isFocused ? 1 : (effectiveContrast == .increased ? 1 : 0.5)
                    )
            )
            .opacity(isOn ? 1 : 0.72)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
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

    private var chipFill: Color {
        if isHovered {
            return scheme == .dark ? Color.white.opacity(0.11) : Color.black.opacity(0.065)
        }
        return isOn
            ? Theme.cardFill(scheme, reduceTransparency: effectiveReduceTransparency)
            : Color.primary.opacity(scheme == .dark ? 0.03 : 0.02)
    }

    @ViewBuilder
    private var trailing: some View {
        switch status {
        case .loading:
            ProgressView().controlSize(.mini)
        case .needsKey:
            Image(systemName: "key.fill")
                .font(.system(size: 9.5))
                .foregroundStyle(.secondary)
        case .failed:
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 10))
                .foregroundStyle(Theme.warning(scheme))
        case let .loaded(_, isStale):
            if isOn {
                HStack(spacing: 3) {
                    if isStale {
                        Image(systemName: "clock.arrow.circlepath").font(.system(size: 9))
                    }
                    Text(value ?? "–")
                        .font(.system(size: 11.5))
                        .monospacedDigit()
                }
                .foregroundStyle(.secondary)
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
