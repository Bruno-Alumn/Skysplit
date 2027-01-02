// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI
import UIKit

/// Human-first Settings sheet: leads with Units and Forecast & Radar preferences,
/// then organizes Tailscale Sync and Home Assistant API as clean native NavigationLink detail pages
/// with one unified status indicator style and auto-saving framed inputs.
struct SettingsSyncSheet: View {
    enum Destination: Hashable {
        case tailscaleSync
        case homeAssistant
    }

    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var sync: IOSTailscaleSyncService
    var initialDestination: Destination? = nil
    var demoScrollTarget: String? = nil

    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @State private var path: [Destination]

    init(
        store: IOSWeatherStore,
        sync: IOSTailscaleSyncService,
        initialDestination: Destination? = nil,
        demoScrollTarget: String? = nil
    ) {
        self.store = store
        self.sync = sync
        self.initialDestination = initialDestination
        self.demoScrollTarget = demoScrollTarget
        _path = State(initialValue: initialDestination.map { [$0] } ?? [])
    }

    var body: some View {
        NavigationStack(path: $path) {
            Form {
                if sync.isLocalNetworkDenied {
                    LocalNetworkDeniedSection(sync: sync)
                }
                unitsSection
                featuresSection
                integrationsSection
            }
            .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(for: Destination.self) { destination in
                switch destination {
                case .tailscaleSync:
                    TailscaleSyncDetailView(
                        store: store,
                        sync: sync,
                        demoScrollTarget: demoScrollTarget,
                        onDismissSheet: { dismiss() }
                    )
                case .homeAssistant:
                    HomeAssistantDetailView(sync: sync, onDismissSheet: { dismiss() })
                }
            }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { dismiss() }
                        .fontWeight(.semibold)
                }
            }
            .onAppear {
                sync.beginDiscovery()
            }
            .onDisappear {
                sync.endDiscovery()
            }
        }
        .tint(IOSTheme.accent(scheme, contrast: contrast))
        .pageSheetSizing()
    }

    // MARK: - Units & Forecast (First Viewport!)

    private var unitsSection: some View {
        Section("Units") {
            Picker("Temperature", selection: $store.temperatureUnit) {
                ForEach(TemperatureUnit.allCases, id: \.self) { unit in
                    Text(unit.symbol).tag(unit)
                }
            }
            Picker("Wind Speed", selection: $store.windUnit) {
                ForEach(WindUnit.allCases, id: \.self) { unit in
                    Text(unit.symbol).tag(unit)
                }
            }
            Picker("Precipitation", selection: $store.precipitationUnit) {
                ForEach(PrecipitationUnit.allCases, id: \.self) { unit in
                    Text(unit.symbol).tag(unit)
                }
            }
            Picker("Pressure", selection: $store.pressureUnit) {
                ForEach(PressureUnit.allCases, id: \.self) { unit in
                    Text(unit.symbol).tag(unit)
                }
            }
            Picker("Clock", selection: $store.clockFormat) {
                Text("System").tag(ClockFormat.system)
                Text("24-hour").monospacedDigit().tag(ClockFormat.h24)
                Text("12-hour").monospacedDigit().tag(ClockFormat.h12)
            }
        }
        .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)
    }

    private var featuresSection: some View {
        Section("Forecast & Radar") {
            Picker("Outdoor Preset", selection: $store.outdoorPreset) {
                ForEach(OutdoorPreset.allCases, id: \.self) { preset in
                    Text(preset.label).tag(preset)
                }
            }
            if store.outdoorPreset == .custom { customOutdoorPickers }
            Toggle("Show Air Quality & Pollen", isOn: $store.showAirQuality)
                .tint(IOSTheme.accent(scheme, contrast: contrast))
                .contrastAwareToggleStyle()
            Toggle("Saved City Pins on Radar", isOn: $store.radarCityPins)
                .tint(IOSTheme.accent(scheme, contrast: contrast))
                .contrastAwareToggleStyle()
        }
        .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)
    }

    /// The same limits as in the Mac and Android apps.
    @ViewBuilder
    private var customOutdoorPickers: some View {
        let limits = store.customOutdoorThresholds
        Picker("Sky", selection: $store.customOutdoorThresholds.daylightMode) {
            ForEach(OutdoorDaylightMode.allCases, id: \.self) { Text($0.label).tag($0) }
        }
        Picker("Max Wind", selection: Binding(
            get: { limits.nearestWindLimit },
            set: { store.customOutdoorThresholds.maxWindKmh = $0 }
        )) {
            ForEach(CustomOutdoorThresholds.windLimitsKmh, id: \.self) { kmh in
                Text("\(UnitFormatter.fixed(store.formatter.wind.convert(kmh / 3.6), 0))\u{00A0}\(store.windUnit.symbol)").tag(kmh)
            }
        }
        Picker("Max Clouds", selection: Binding(
            get: { limits.nearestCloudLimit },
            set: { store.customOutdoorThresholds.maxCloudPct = $0 }
        )) {
            ForEach(CustomOutdoorThresholds.cloudLimitsPct, id: \.self) { percent in
                Text(percent >= 100 ? "Any" : "\(Int(percent))%").tag(percent)
            }
        }
        Picker("Temperature Range", selection: Binding(
            get: { limits.nearestTempBand },
            set: { index in
                var next = limits
                next.minTempC = CustomOutdoorThresholds.tempBands[index].min
                next.maxTempC = CustomOutdoorThresholds.tempBands[index].max
                store.customOutdoorThresholds = next
            }
        )) {
            ForEach(CustomOutdoorThresholds.tempBands.indices, id: \.self) { index in
                let band = CustomOutdoorThresholds.tempBands[index]
                Text(band.max >= 40 ? "Any" : store.formatter.temperatureRange(min: band.min, max: band.max)).tag(index)
            }
        }
    }

    // MARK: - Sync & Integrations (Clean NavigationLinks + Unified Status Style)

    private var integrationsSection: some View {
        Section {
            NavigationLink(value: Destination.tailscaleSync) {
                integrationSummaryRow(
                    title: "Tailscale & LAN Sync",
                    status: tailscaleSummaryText,
                    dotColor: tailscaleStatusDotColor,
                    isWarning: sync.isLocalNetworkDenied
                )
            }

            NavigationLink(value: Destination.homeAssistant) {
                integrationSummaryRow(
                    title: "Home Assistant API",
                    status: homeAssistantSummaryText,
                    dotColor: homeAssistantStatusDotColor,
                    isWarning: sync.isLocalNetworkDenied
                )
            }
        } header: {
            Text("Sync & Integrations")
        } footer: {
            Text("Sync cities, units, and 30-day accuracy over Tailscale or LAN, or serve Home Assistant locally.")
                .monospacedDigit()
                .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
        }
        .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)
    }

    @ViewBuilder
    private func integrationSummaryRow(
        title: String,
        status: String,
        dotColor: Color,
        isWarning: Bool
    ) -> some View {
        let badge = SettingsStatusBadge(text: status, dotColor: dotColor, isWarning: isWarning)
        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 6) {
                Text(title)
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
                badge
            }
            .padding(.vertical, 2)
        } else {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) {
                    Text(title)
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    badge
                }

                VStack(alignment: .leading, spacing: 4) {
                    Text(title)
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: false, vertical: true)
                    badge
                }
                .padding(.vertical, 2)
            }
        }
    }

    // MARK: - Unified Status Helpers

    private var tailscaleSummaryText: String {
        if sync.isLocalNetworkDenied { return "Permission needed" }
        guard sync.isEnabled else { return "Off" }
        switch sync.listener {
        case .listening:
            let n = sync.peers.count
            return n > 0 ? "On · \(n) \(n == 1 ? "peer" : "peers")" : "Listening"
        case .starting:
            return "Starting…"
        case .failed:
            return "Unavailable"
        case .off:
            return "Off"
        }
    }

    private var tailscaleStatusDotColor: Color {
        if sync.isLocalNetworkDenied { return IOSTheme.warning(scheme, contrast: contrast) }
        guard sync.isEnabled else { return IOSTheme.secondaryInk(scheme, contrast: contrast).opacity(0.55) }
        switch sync.listener {
        case .listening: return IOSTheme.color(for: .high, scheme: scheme)
        case .failed: return IOSTheme.warning(scheme, contrast: contrast)
        case .starting, .off: return IOSTheme.secondaryInk(scheme, contrast: contrast).opacity(0.55)
        }
    }

    private var homeAssistantSummaryText: String {
        if sync.isLocalNetworkDenied { return "Permission needed" }
        switch sync.homeAssistantListener {
        case .listening: return "Active"
        case .starting: return "Starting…"
        case .failed: return "Unavailable"
        case .off: return "Off"
        }
    }

    private var homeAssistantStatusDotColor: Color {
        if sync.isLocalNetworkDenied { return IOSTheme.warning(scheme, contrast: contrast) }
        switch sync.homeAssistantListener {
        case .listening: return IOSTheme.color(for: .high, scheme: scheme)
        case .failed: return IOSTheme.warning(scheme, contrast: contrast)
        case .starting, .off: return IOSTheme.secondaryInk(scheme, contrast: contrast).opacity(0.55)
        }
    }
}

// MARK: - Shared Local Network Permission-Denied Section

private struct LocalNetworkDeniedSection: View {
    @ObservedObject var sync: IOSTailscaleSyncService
    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let tint = IOSTheme.warning(scheme, contrast: contrast)
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        Section {
            VStack(alignment: .leading, spacing: 12) {
                if dynamicTypeSize.isAccessibilitySize {
                    VStack(alignment: .leading, spacing: 6) {
                        Image(systemName: "wifi.exclamationmark")
                            .font(.title3.weight(.semibold))
                            .foregroundStyle(tint)
                            .accessibilityHidden(true)
                        Text("Local Network Access Needed")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityAddTraits(.isHeader)
                        Text("Allow Local Network access in Settings → Privacy & Security → Local Network to sync devices and serve Home Assistant.")
                            .font(.footnote)
                            .foregroundStyle(secondaryInk)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                } else {
                    HStack(alignment: .top, spacing: 10) {
                        Image(systemName: "wifi.exclamationmark")
                            .font(.title3.weight(.semibold))
                            .foregroundStyle(tint)
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Local Network Access Needed")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(.primary)
                                .accessibilityAddTraits(.isHeader)
                            Text("Allow Local Network access in Settings → Privacy & Security → Local Network to sync devices and serve Home Assistant.")
                                .font(.footnote)
                                .foregroundStyle(secondaryInk)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }

                let openButton = Button {
                    if let url = URL(string: UIApplication.openSettingsURLString) {
                        UIApplication.shared.open(url)
                    }
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "gear")
                            .font(.footnote.weight(.semibold))
                            .accessibilityHidden(true)
                        Text("Open Settings")
                            .font(.footnote.weight(.semibold))
                            .multilineTextAlignment(.center)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: dynamicTypeSize.isAccessibilitySize ? .infinity : nil, minHeight: 32)
                }
                .buttonStyle(.borderedProminent)
                .tint(IOSTheme.accent(scheme, contrast: contrast))
                .controlSize(.regular)
                .frame(minHeight: 44)

                let retryButton = Button {
                    sync.retryLocalNetwork()
                } label: {
                    Text("Retry")
                        .font(.footnote.weight(.semibold))
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: dynamicTypeSize.isAccessibilitySize ? .infinity : nil, minHeight: 32)
                }
                .buttonStyle(.bordered)
                .controlSize(.regular)
                .contrastBorderedControl(border: tint)
                .frame(minHeight: 44)

                if dynamicTypeSize.isAccessibilitySize {
                    VStack(alignment: .leading, spacing: 8) {
                        openButton
                        retryButton
                    }
                } else {
                    HStack(spacing: 10) {
                        openButton
                        retryButton
                    }
                }
            }
            .padding(.vertical, 6)
        }
        .listRowBackground(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(tint.opacity(scheme == .dark ? (contrast == .increased ? 0.20 : 0.14) : (contrast == .increased ? 0.13 : 0.08)))
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(contrast == .increased ? tint.opacity(0.75) : Color.clear, lineWidth: 1)
                )
        )
    }
}

// MARK: - Unified Status Badge (Single Consistent Indicator Pattern)

private struct SettingsStatusBadge: View {
    let text: String
    let dotColor: Color
    var isWarning: Bool = false

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .subheadline) private var scaledDotSize: CGFloat = 7

    var body: some View {
        let dotSize = min(max(scaledDotSize, 7), 11)
        let resolvedTextColor = isWarning
            ? IOSTheme.warning(scheme, contrast: contrast)
            : IOSTheme.secondaryInk(scheme, contrast: contrast)
        let increasedBorder = isWarning
            ? IOSTheme.warning(scheme, contrast: contrast)
            : IOSTheme.controlBorder(scheme, contrast: contrast)

        HStack(alignment: .center, spacing: dynamicTypeSize.isAccessibilitySize ? 8 : 6) {
            Circle()
                .fill(dotColor)
                .frame(width: dotSize, height: dotSize)
                .accessibilityHidden(true)
            Text(text)
                .font(.subheadline.weight(contrast == .increased ? .medium : .regular))
                .monospacedDigit()
                .foregroundStyle(resolvedTextColor)
                .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.horizontal, contrast == .increased ? 10 : 0)
        .padding(.vertical, contrast == .increased ? 4 : 0)
        .background(
            Capsule()
                .fill(contrast == .increased ? IOSTheme.subtleFill(scheme, contrast: contrast) : Color.clear)
        )
        .overlay(
            Capsule()
                .strokeBorder(contrast == .increased ? increasedBorder : Color.clear, lineWidth: 1)
        )
    }
}

/// Adaptive Form key-value row: stays single-line at default Dynamic Type, stacks cleanly
/// without truncating status badges or monospaced IP addresses at AX1–AX5.
private struct AdaptiveSettingsRow<Value: View>: View {
    let title: String
    @ViewBuilder let value: () -> Value

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 6) {
                Text(title)
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
                value()
            }
            .padding(.vertical, 2)
        } else {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) {
                    Text(title)
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    value()
                        .fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 4) {
                    Text(title)
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: false, vertical: true)
                    value()
                }
                .padding(.vertical, 2)
            }
        }
    }
}

// MARK: - Framed Input Field Modifier

private struct SettingsInputFrame: ViewModifier {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast

    func body(content: Content) -> some View {
        content
            .padding(.horizontal, 10)
            .padding(.vertical, 9)
            .frame(minHeight: 44)
            .background(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(IOSTheme.subtleFill(scheme, contrast: contrast))
            )
            .overlay(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(
                        IOSTheme.controlBorder(scheme, contrast: contrast),
                        lineWidth: 1
                    )
            )
    }
}

// MARK: - Tailscale & LAN Sync Detail Screen

/// Reconciles local text-field edits against external sync updates so dismissing the sync sheet
/// never overwrites a passphrase or AEMET API key that arrived from another device while open.
struct SyncDraftState: Equatable {
    var draft: String = ""
    private(set) var syncedBaseline: String = ""

    var isDirty: Bool { draft != syncedBaseline }

    mutating func reset(to value: String) {
        draft = value
        syncedBaseline = value
    }

    mutating func syncFromService(_ value: String) {
        if !isDirty {
            draft = value
        }
        syncedBaseline = value
    }

    mutating func markCommitted(_ value: String) {
        draft = value
        syncedBaseline = value
    }

    func pendingCommit(currentServiceValue: String) -> String? {
        guard isDirty, draft != currentServiceValue else { return nil }
        return draft
    }
}

private struct TailscaleSyncDetailView: View {
    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var sync: IOSTailscaleSyncService
    var demoScrollTarget: String? = nil
    var onDismissSheet: () -> Void = {}

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .subheadline) private var scaledIPFontSize: CGFloat = 15

    @State private var passphraseDraftState = SyncDraftState()
    @State private var isPassphraseVisible = false
    @State private var hasCopiedPassphrase = false
    @State private var aemetKeyDraftState = SyncDraftState()
    @State private var newPeerHost = ""
    @State private var savedConfirmation: String?
    @State private var hasAppliedDemoScroll = false

    var body: some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)

        ScrollViewReader { proxy in
            Form {
                if sync.isLocalNetworkDenied {
                    LocalNetworkDeniedSection(sync: sync)
                }

                Section {
                    Toggle(
                        "Enable Sync",
                        isOn: Binding(
                            get: { sync.isEnabled },
                            set: { sync.setEnabled($0) }
                        )
                    )
                    .tint(accent)
                    .contrastAwareToggleStyle()

                    AdaptiveSettingsRow(title: "Status") {
                        SettingsStatusBadge(
                            text: listenerText,
                            dotColor: listenerDotColor,
                            isWarning: sync.isLocalNetworkDenied
                        )
                    }

                    if let addr = sync.localAddress {
                        AdaptiveSettingsRow(title: "Device IP") {
                            let ipSize = dynamicTypeSize.isAccessibilitySize ? min(scaledIPFontSize, 28) : scaledIPFontSize
                            Text(addr)
                                .font(.system(size: ipSize, design: .monospaced))
                                .monospacedDigit()
                                .foregroundStyle(secondaryInk)
                                .lineLimit(addr.count > 18 ? 2 : 1)
                                .minimumScaleFactor(0.82)
                                .truncationMode(.middle)
                                .fixedSize(horizontal: false, vertical: true)
                                .textSelection(.enabled)
                        }
                    }

                    if let failure = sync.failure {
                        Text(failure)
                            .font(.caption)
                            .foregroundStyle(IOSTheme.color(for: .low, scheme: scheme))
                            .fixedSize(horizontal: false, vertical: true)
                    }
                } footer: {
                    Text("Encrypted peer-to-peer sync over Tailscale or local Wi-Fi.")
                        .foregroundStyle(secondaryInk)
                }
                .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)

                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        let passphraseTitle = Text("Sync Passphrase")
                            .font(.subheadline.weight(.medium))
                            .fixedSize(horizontal: false, vertical: true)
                        let generateButton = Button("Generate") {
                            sync.generatePassphrase()
                            passphraseDraftState.markCommitted(sync.passphrase)
                            isPassphraseVisible = true
                            hasCopiedPassphrase = false
                            showSaved("Passphrase updated")
                        }
                        .font(.footnote.weight(.semibold))
                        .buttonStyle(.bordered)
                        .controlSize(dynamicTypeSize.isAccessibilitySize ? .regular : .small)
                        .contrastBorderedControl()
                        .frame(minHeight: 44)

                        let canCopyPassphrase = !passphraseDraftState.draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        let copyButton = Button(hasCopiedPassphrase ? "Copied" : "Copy") {
                            let pending = passphraseDraftState.pendingCommit(currentServiceValue: sync.passphrase)
                            let didCommit = pending != nil
                            if let pending {
                                guard sync.savePassphrase(pending) else { return }
                                passphraseDraftState.markCommitted(sync.passphrase)
                            }
                            guard !sync.passphrase.isEmpty else { return }
                            UIPasteboard.general.string = sync.passphrase
                            hasCopiedPassphrase = true
                            showSaved(didCommit ? "Passphrase saved and copied" : "Passphrase copied")
                        }
                        .font(.footnote.weight(.semibold))
                        .buttonStyle(.bordered)
                        .controlSize(dynamicTypeSize.isAccessibilitySize ? .regular : .small)
                        .contrastBorderedControl()
                        .frame(minHeight: 44)
                        .disabled(!canCopyPassphrase)
                        .accessibilityLabel(hasCopiedPassphrase ? "Copied sync passphrase" : "Copy sync passphrase")

                        let passphraseActions = ViewThatFits(in: .horizontal) {
                            HStack(spacing: 8) {
                                copyButton.fixedSize(horizontal: true, vertical: false)
                                generateButton.fixedSize(horizontal: true, vertical: false)
                            }

                            VStack(alignment: .leading, spacing: 8) {
                                copyButton
                                generateButton
                            }
                        }

                        if dynamicTypeSize.isAccessibilitySize {
                            VStack(alignment: .leading, spacing: 8) {
                                passphraseTitle
                                passphraseActions
                            }
                        } else {
                            ViewThatFits(in: .horizontal) {
                                HStack(spacing: 8) {
                                    passphraseTitle.fixedSize(horizontal: true, vertical: false)
                                    Spacer(minLength: 8)
                                    HStack(spacing: 8) {
                                        copyButton.fixedSize(horizontal: true, vertical: false)
                                        generateButton.fixedSize(horizontal: true, vertical: false)
                                    }
                                }

                                VStack(alignment: .leading, spacing: 4) {
                                    passphraseTitle
                                    passphraseActions
                                }
                            }
                        }
                        HStack(spacing: 6) {
                            if isPassphraseVisible {
                                TextField("Optional passphrase", text: $passphraseDraftState.draft)
                                    .font(.system(.body, design: .monospaced))
                                    .textInputAutocapitalization(.never)
                                    .autocorrectionDisabled()
                                    .submitLabel(.done)
                                    .onSubmit { commitPassphrase() }
                            } else {
                                SecureField("Optional passphrase", text: $passphraseDraftState.draft)
                                    .textInputAutocapitalization(.never)
                                    .autocorrectionDisabled()
                                    .submitLabel(.done)
                                    .onSubmit { commitPassphrase() }
                            }
                            Button {
                                isPassphraseVisible.toggle()
                            } label: {
                                Image(systemName: isPassphraseVisible ? "eye.slash" : "eye")
                                    .font(.subheadline)
                                    .foregroundStyle(secondaryInk)
                                    .frame(minWidth: 44, minHeight: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(isPassphraseVisible ? "Hide passphrase" : "Show passphrase")
                        }
                        .modifier(SettingsInputFrame())
                        .onChange(of: passphraseDraftState.draft) { _, newValue in
                            if newValue != sync.passphrase {
                                hasCopiedPassphrase = false
                            }
                        }
                    }
                    .padding(.vertical, 2)
                    .id("encryption")

                    Toggle(
                        "Sync Private API Keys (AEMET)",
                        isOn: Binding(
                            get: { sync.syncsAPIKeys },
                            set: { sync.setSyncsAPIKeys($0) }
                        )
                    )
                    .tint(accent)
                    .contrastAwareToggleStyle()

                    VStack(alignment: .leading, spacing: 8) {
                        let trimmedAEMET = aemetKeyDraftState.draft.trimmingCharacters(in: .whitespacesAndNewlines)
                        let aemetStatusText: String = store.hasInvalidAEMETKeyForCurrentCity
                            ? "Rejected"
                            : (trimmedAEMET.isEmpty ? "Optional · Spain" : "Configured")
                        let aemetStatusColor: Color = store.hasInvalidAEMETKeyForCurrentCity
                            ? IOSTheme.warning(scheme, contrast: contrast)
                            : (trimmedAEMET.isEmpty ? secondaryInk : IOSTheme.color(for: .high, scheme: scheme))

                        let aemetTitle = Text("AEMET OpenData Key")
                            .font(.subheadline.weight(.medium))
                            .fixedSize(horizontal: false, vertical: true)
                        let aemetStatus = Text(aemetStatusText)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(aemetStatusColor)

                        if dynamicTypeSize.isAccessibilitySize {
                            VStack(alignment: .leading, spacing: 2) {
                                aemetTitle
                                aemetStatus.fixedSize(horizontal: false, vertical: true)
                            }
                        } else {
                            ViewThatFits(in: .horizontal) {
                                HStack(spacing: 8) {
                                    aemetTitle.fixedSize(horizontal: true, vertical: false)
                                    Spacer(minLength: 8)
                                    aemetStatus.fixedSize(horizontal: true, vertical: false)
                                }
                                VStack(alignment: .leading, spacing: 2) {
                                    aemetTitle
                                    aemetStatus.fixedSize(horizontal: false, vertical: true)
                                }
                            }
                        }

                        SecureField("Paste AEMET API key", text: $aemetKeyDraftState.draft)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .submitLabel(.done)
                            .onSubmit { commitAEMETKey() }
                            .modifier(SettingsInputFrame())

                        if trimmedAEMET.isEmpty || store.hasInvalidAEMETKeyForCurrentCity {
                            VStack(alignment: .leading, spacing: 4) {
                                Text("Free AEMET OpenData key unlocks Spain's 1\u{00A0}h model.")
                                    .font(.caption)
                                    .foregroundStyle(secondaryInk)
                                    .fixedSize(horizontal: false, vertical: true)
                                if let portalURL = URL(string: "https://opendata.aemet.es/centrodedescargas/altaUsuario") {
                                    Link(destination: portalURL) {
                                        (
                                            Text("Get key at opendata.aemet.es ")
                                                + Text(Image(systemName: "arrow.up.right"))
                                        )
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(accent)
                                        .multilineTextAlignment(.leading)
                                        .fixedSize(horizontal: false, vertical: true)
                                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                                        .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                    }
                    .padding(.vertical, 2)
                    .id("aemet")

                    if let savedConfirmation {
                        Label(savedConfirmation, systemImage: "checkmark.circle.fill")
                            .font(.caption.weight(.medium))
                            .foregroundStyle(IOSTheme.color(for: .high, scheme: scheme))
                    }
                } header: {
                    Text("Encryption & Regional Keys")
                } footer: {
                    Text("Stored in Keychain and saved automatically. API keys only sync over Tailscale or with a passphrase.")
                        .foregroundStyle(secondaryInk)
                }
                .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)

                Section("Peers") {
                    let peerField = TextField("IP or hostname", text: $newPeerHost)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .submitLabel(.done)
                        .onSubmit { addPeer() }
                        .modifier(SettingsInputFrame())
                    let isAddDisabled = newPeerHost.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    let addButton = Button {
                        addPeer()
                    } label: {
                        Text("Add")
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: dynamicTypeSize.isAccessibilitySize ? .infinity : nil, minHeight: 32)
                    }
                    .disabled(isAddDisabled)
                    .accessibilityLabel("Add manual peer")

                    Group {
                        if dynamicTypeSize.isAccessibilitySize {
                            VStack(alignment: .leading, spacing: 8) {
                                peerField
                                addButton
                                    .buttonStyle(.bordered)
                                    .controlSize(.regular)
                                    .contrastBorderedControl()
                                    .frame(minHeight: 44)
                            }
                        } else {
                            HStack(spacing: 8) {
                                peerField
                                addButton
                                    .buttonStyle(.bordered)
                                    .controlSize(.regular)
                                    .contrastBorderedControl()
                                    .frame(minWidth: 44, minHeight: 44)
                            }
                        }
                    }
                    .id("devices")
                    .alignmentGuide(.listRowSeparatorLeading) { d in d[.leading] }

                    if sync.peers.isEmpty {
                        Text("No peers found. Add a Tailscale IP or open Skysplit on the same Wi-Fi.")
                            .font(.caption)
                            .foregroundStyle(secondaryInk)
                            .fixedSize(horizontal: false, vertical: true)
                    } else {
                        ForEach(sync.peers) { peer in
                            let syncButton = Button {
                                Task { await sync.sync(peer) }
                            } label: {
                                Group {
                                    if case .syncing = sync.activity[peer.id] {
                                        ProgressView().controlSize(.small)
                                    } else {
                                        Text("Sync")
                                            .font(.footnote.weight(.semibold))
                                    }
                                }
                                .frame(minWidth: 44, minHeight: 30)
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.regular)
                            .contrastBorderedControl()
                            .frame(minWidth: 44, minHeight: 44)
                            .disabled(!sync.isEnabled)
                            .accessibilityLabel("Sync with \(peer.name)")

                            Group {
                                if dynamicTypeSize.isAccessibilitySize {
                                    VStack(alignment: .leading, spacing: 8) {
                                        Text(peer.name)
                                            .font(.body.weight(.medium))
                                            .fixedSize(horizontal: false, vertical: true)
                                        Text(peerSubtitle(peer))
                                            .font(.footnote)
                                            .monospacedDigit()
                                            .foregroundStyle(secondaryInk)
                                            .fixedSize(horizontal: false, vertical: true)
                                        syncButton
                                    }
                                    .padding(.vertical, 2)
                                } else {
                                    HStack(spacing: 10) {
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(peer.name)
                                                .font(.subheadline.weight(.medium))
                                                .fixedSize(horizontal: false, vertical: true)
                                            Text(peerSubtitle(peer))
                                                .font(.caption)
                                                .monospacedDigit()
                                                .foregroundStyle(secondaryInk)
                                                .fixedSize(horizontal: false, vertical: true)
                                        }
                                        Spacer(minLength: 8)
                                        syncButton
                                    }
                                }
                            }
                            .swipeActions(edge: .trailing) {
                                if let manual = peer.manualEntry {
                                    Button(role: .destructive) {
                                        sync.removeManualPeer(manual)
                                    } label: {
                                        Label("Remove", systemImage: "trash")
                                    }
                                }
                            }
                        }

                        Button {
                            sync.syncAll()
                        } label: {
                            HStack {
                                Spacer(minLength: 0)
                                if sync.isSyncingAll {
                                    ProgressView().controlSize(.small)
                                } else {
                                    Text("Sync All Peers")
                                        .fontWeight(.semibold)
                                        .multilineTextAlignment(.center)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                                Spacer(minLength: 0)
                            }
                            .frame(minHeight: 44)
                        }
                        .disabled(!sync.isEnabled || sync.isSyncingAll)
                    }
                }
                .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)
            }
            .onAppear {
                passphraseDraftState.reset(to: sync.passphrase)
                aemetKeyDraftState.reset(to: sync.aemetKey)
                if !hasAppliedDemoScroll, let target = demoScrollTarget, !target.isEmpty {
                    hasAppliedDemoScroll = true
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) {
                        proxy.scrollTo(target, anchor: .top)
                    }
                }
            }
            .onChange(of: sync.passphrase) { _, newValue in
                passphraseDraftState.syncFromService(newValue)
            }
            .onChange(of: sync.aemetKey) { _, newValue in
                aemetKeyDraftState.syncFromService(newValue)
            }
        }
        .navigationTitle("Tailscale & LAN Sync")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Done") {
                    commitPendingDrafts()
                    onDismissSheet()
                }
                .fontWeight(.semibold)
            }
        }
        .onDisappear {
            commitPendingDrafts()
        }
        .task(id: savedConfirmation) {
            guard savedConfirmation != nil else { return }
            try? await Task.sleep(nanoseconds: 1_800_000_000)
            if !Task.isCancelled {
                savedConfirmation = nil
            }
        }
        .task(id: hasCopiedPassphrase) {
            guard hasCopiedPassphrase else { return }
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            if !Task.isCancelled {
                hasCopiedPassphrase = false
            }
        }
    }

    private func addPeer() {
        let trimmed = newPeerHost.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        sync.addManualPeer(trimmed)
        newPeerHost = ""
    }

    private func commitPassphrase() {
        guard let pending = passphraseDraftState.pendingCommit(currentServiceValue: sync.passphrase) else { return }
        guard sync.savePassphrase(pending) else { return }
        passphraseDraftState.markCommitted(sync.passphrase)
        showSaved("Passphrase saved")
    }

    private func commitAEMETKey() {
        guard let pending = aemetKeyDraftState.pendingCommit(currentServiceValue: sync.aemetKey) else { return }
        guard sync.saveAEMETKey(pending) else { return }
        aemetKeyDraftState.markCommitted(sync.aemetKey)
        showSaved("AEMET key saved")
    }

    private func commitPendingDrafts() {
        if let pendingPassphrase = passphraseDraftState.pendingCommit(currentServiceValue: sync.passphrase) {
            sync.savePassphrase(pendingPassphrase)
            passphraseDraftState.markCommitted(sync.passphrase)
        }
        if let pendingAEMET = aemetKeyDraftState.pendingCommit(currentServiceValue: sync.aemetKey) {
            sync.saveAEMETKey(pendingAEMET)
            aemetKeyDraftState.markCommitted(sync.aemetKey)
        }
    }

    private func showSaved(_ message: String) {
        savedConfirmation = message
    }

    private var listenerText: String {
        switch sync.listener {
        case .off: return "Off"
        case .starting: return "Starting…"
        case .listening:
            let n = sync.peers.count
            return n > 0 ? "Listening · \(n) \(n == 1 ? "peer" : "peers")" : "Listening"
        case let .failed(msg): return sync.isLocalNetworkDenied ? "Permission needed" : msg
        }
    }

    private var listenerDotColor: Color {
        switch sync.listener {
        case .listening: return IOSTheme.color(for: .high, scheme: scheme)
        case .failed: return IOSTheme.warning(scheme, contrast: contrast)
        case .off, .starting: return .secondary.opacity(0.45)
        }
    }

    private func peerSubtitle(_ peer: SyncPeer) -> String {
        let addrPrefix = peer.address.map { "\($0) · " } ?? ""
        if let act = sync.activity[peer.id] {
            switch act {
            case .testing: return "\(addrPrefix)Checking…"
            case .syncing: return "\(addrPrefix)Syncing…"
            case let .reachable(ms): return "\(addrPrefix)Reachable (\(ms)\u{00A0}ms)"
            case let .synced(date): return "\(addrPrefix)Synced \(store.localTimeLabels.time(date).nonBreakingWeatherUnits)"
            case let .failed(err): return "\(addrPrefix)\(err)"
            }
        }
        if let last = sync.lastSynced[peer.id] {
            return "\(addrPrefix)Synced \(store.localTimeLabels.time(last).nonBreakingWeatherUnits)"
        }
        return peer.address ?? "Local network"
    }
}

// MARK: - Home Assistant Local API Detail Screen

private struct HomeAssistantDetailView: View {
    @ObservedObject var sync: IOSTailscaleSyncService
    var onDismissSheet: () -> Void = {}

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .subheadline) private var scaledEndpointFontSize: CGFloat = 15
    @State private var hasCopiedEndpoint = false

    var body: some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)

        Form {
            if sync.isLocalNetworkDenied {
                LocalNetworkDeniedSection(sync: sync)
            }

            Section {
                AdaptiveSettingsRow(title: "Local API") {
                    SettingsStatusBadge(
                        text: listenerText,
                        dotColor: listenerDotColor,
                        isWarning: sync.isLocalNetworkDenied
                    )
                }

                AdaptiveSettingsRow(title: "Accuracy Mesh") {
                    SettingsStatusBadge(
                        text: meshText,
                        dotColor: meshDotColor,
                        isWarning: sync.isLocalNetworkDenied
                    )
                }

                if let endpoint = sync.homeAssistantEndpointURL {
                    let isBlocked = sync.isLocalNetworkDenied
                    let endpointHeader = Text(isBlocked ? "Endpoint URL · Unavailable" : "Endpoint URL")
                        .font(.caption)
                        .foregroundStyle(secondaryInk)
                        .fixedSize(horizontal: false, vertical: true)
                    let copyButton = Button {
                        UIPasteboard.general.string = endpoint
                        hasCopiedEndpoint = true
                    } label: {
                        Text(hasCopiedEndpoint ? "Copied" : "Copy")
                            .font(.footnote.weight(.semibold))
                            .frame(minWidth: 44, minHeight: 30)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.regular)
                    .contrastBorderedControl()
                    .frame(minWidth: 44, minHeight: 44)
                    .disabled(isBlocked)
                    .opacity(isBlocked ? 0.45 : 1.0)
                    .accessibilityLabel(
                        isBlocked
                            ? "Copy unavailable until Local Network permission is allowed"
                            : (hasCopiedEndpoint ? "Copied endpoint URL" : "Copy endpoint URL")
                    )

                    if dynamicTypeSize.isAccessibilitySize {
                        let endpointSize = min(scaledEndpointFontSize, 22)
                        VStack(alignment: .leading, spacing: 8) {
                            endpointHeader
                            Text(endpoint)
                                .font(.system(size: endpointSize, design: .monospaced))
                                .monospacedDigit()
                                .foregroundStyle(isBlocked ? secondaryInk : .primary)
                                .fixedSize(horizontal: false, vertical: true)
                                .textSelection(.enabled)
                            copyButton
                        }
                        .padding(.vertical, 2)
                    } else {
                        HStack(spacing: 8) {
                            VStack(alignment: .leading, spacing: 2) {
                                endpointHeader
                                Text(endpoint)
                                    .font(.system(.subheadline, design: .monospaced))
                                    .monospacedDigit()
                                    .foregroundStyle(isBlocked ? secondaryInk : .primary)
                                    .lineLimit(1)
                                    .truncationMode(.middle)
                                    .textSelection(.enabled)
                            }
                            Spacer(minLength: 6)
                            copyButton
                        }
                    }
                }
            } footer: {
                Text(footerText)
                    .monospacedDigit()
                    .foregroundStyle(secondaryInk)
            }
            .listRowSeparatorTint(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : nil)
        }
        .navigationTitle("Home Assistant API")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Done") { onDismissSheet() }
                    .fontWeight(.semibold)
            }
        }
        .task(id: hasCopiedEndpoint) {
            guard hasCopiedEndpoint else { return }
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            if !Task.isCancelled {
                hasCopiedEndpoint = false
            }
        }
    }

    private var listenerText: String {
        switch sync.homeAssistantListener {
        case .off: return "Off"
        case .starting: return "Starting…"
        case .listening: return "Active · :\(HomeAssistantAPI.defaultPort)"
        case let .failed(msg): return sync.isLocalNetworkDenied ? "Permission needed" : msg
        }
    }

    private var listenerDotColor: Color {
        switch sync.homeAssistantListener {
        case .listening: return IOSTheme.color(for: .high, scheme: scheme)
        case .failed: return IOSTheme.warning(scheme, contrast: contrast)
        case .off, .starting: return .secondary.opacity(0.45)
        }
    }

    private var meshText: String {
        if sync.isLocalNetworkDenied { return "Permission needed" }
        guard sync.isEnabled else { return "Off" }
        if sync.accuracyMeshCityCount > 0 {
            let c = sync.accuracyMeshCityCount
            return "\(c) \(c == 1 ? "city" : "cities")"
        }
        return "Active"
    }

    private var meshDotColor: Color {
        if sync.isLocalNetworkDenied { return IOSTheme.warning(scheme, contrast: contrast) }
        return sync.isEnabled ? IOSTheme.color(for: .high, scheme: scheme) : .secondary.opacity(0.45)
    }

    private var footerText: String {
        if sync.isLocalNetworkDenied {
            return "Local Network permission is required to serve read-only weather and accuracy JSON for Home Assistant."
        }
        if !sync.isEnabled {
            return "Enable Tailscale & LAN Sync to serve read-only weather and accuracy JSON for Home Assistant on your private network."
        }
        if let lastMesh = sync.lastAccuracyMeshSync {
            let age = IOSTailscaleSyncService.relativeAge(lastMesh, now: Date())
            return "Read-only local JSON API with no secrets exposed. Accuracy mesh merged \(age)."
        }
        return "Read-only local JSON API available on loopback, Tailscale, and private Wi-Fi with no secrets exposed."
    }
}
