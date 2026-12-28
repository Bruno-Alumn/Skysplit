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

    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var scheme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @State private var path: [Destination]

    init(
        store: IOSWeatherStore,
        sync: IOSTailscaleSyncService,
        initialDestination: Destination? = nil
    ) {
        self.store = store
        self.sync = sync
        self.initialDestination = initialDestination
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
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(for: Destination.self) { destination in
                switch destination {
                case .tailscaleSync:
                    TailscaleSyncDetailView(store: store, sync: sync, onDismissSheet: { dismiss() })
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
        .tint(IOSTheme.accent(scheme))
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
                Text("24-hour").tag(ClockFormat.h24)
                Text("12-hour").tag(ClockFormat.h12)
            }
        }
    }

    private var featuresSection: some View {
        Section("Forecast & Radar") {
            Picker("Outdoor Preset", selection: $store.outdoorPreset) {
                ForEach(OutdoorPreset.allCases, id: \.self) { preset in
                    Text(preset.label).tag(preset)
                }
            }
            Toggle("Show Air Quality & Pollen", isOn: $store.showAirQuality)
                .tint(IOSTheme.accent(scheme))
            Toggle("Saved City Pins on Radar", isOn: $store.radarCityPins)
                .tint(IOSTheme.accent(scheme))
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
                    textColor: tailscaleStatusTextColor
                )
            }

            NavigationLink(value: Destination.homeAssistant) {
                integrationSummaryRow(
                    title: "Home Assistant API",
                    status: homeAssistantSummaryText,
                    dotColor: homeAssistantStatusDotColor,
                    textColor: homeAssistantStatusTextColor
                )
            }
        } header: {
            Text("Sync & Integrations")
        } footer: {
            Text("Sync cities, units, and 30-day accuracy across devices, or connect Home Assistant on your private network.")
                .monospacedDigit()
        }
    }

    @ViewBuilder
    private func integrationSummaryRow(
        title: String,
        status: String,
        dotColor: Color,
        textColor: Color
    ) -> some View {
        let badge = SettingsStatusBadge(text: status, dotColor: dotColor, textColor: textColor)
        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 4) {
                Text(title)
                    .foregroundStyle(.primary)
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
        if sync.isLocalNetworkDenied { return IOSTheme.warning(scheme) }
        guard sync.isEnabled else { return .secondary.opacity(0.45) }
        switch sync.listener {
        case .listening: return IOSTheme.color(for: .high, scheme: scheme)
        case .failed: return IOSTheme.warning(scheme)
        case .starting, .off: return .secondary.opacity(0.45)
        }
    }

    private var tailscaleStatusTextColor: Color {
        if sync.isLocalNetworkDenied { return IOSTheme.warning(scheme) }
        return .secondary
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
        if sync.isLocalNetworkDenied { return IOSTheme.warning(scheme) }
        switch sync.homeAssistantListener {
        case .listening: return IOSTheme.color(for: .high, scheme: scheme)
        case .failed: return IOSTheme.warning(scheme)
        case .starting, .off: return .secondary.opacity(0.45)
        }
    }

    private var homeAssistantStatusTextColor: Color {
        if sync.isLocalNetworkDenied { return IOSTheme.warning(scheme) }
        return .secondary
    }
}

// MARK: - Shared Local Network Permission-Denied Section

private struct LocalNetworkDeniedSection: View {
    @ObservedObject var sync: IOSTailscaleSyncService
    @Environment(\.colorScheme) private var scheme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let tint = IOSTheme.warning(scheme)
        Section {
            VStack(alignment: .leading, spacing: 12) {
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
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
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
                    }
                    .frame(maxWidth: dynamicTypeSize.isAccessibilitySize ? .infinity : nil)
                }
                .buttonStyle(.borderedProminent)
                .tint(IOSTheme.accent(scheme))
                .controlSize(.regular)

                let retryButton = Button("Retry") {
                    sync.retryLocalNetwork()
                }
                .font(.footnote.weight(.semibold))
                .buttonStyle(.bordered)
                .controlSize(.regular)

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
            tint.opacity(scheme == .dark ? 0.14 : 0.08)
        )
    }
}

// MARK: - Unified Status Badge (Single Consistent Indicator Pattern)

private struct SettingsStatusBadge: View {
    let text: String
    let dotColor: Color
    var textColor: Color = .secondary

    var body: some View {
        HStack(spacing: 6) {
            Circle()
                .fill(dotColor)
                .frame(width: 7, height: 7)
                .accessibilityHidden(true)
            Text(text)
                .font(.subheadline)
                .monospacedDigit()
                .foregroundStyle(textColor)
                .lineLimit(1)
        }
    }
}

// MARK: - Framed Input Field Modifier

private struct SettingsInputFrame: ViewModifier {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast

    func body(content: Content) -> some View {
        content
            .padding(.horizontal, 10)
            .padding(.vertical, 9)
            .background(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(IOSTheme.subtleFill(scheme))
            )
            .overlay(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(
                        contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : Color.clear,
                        lineWidth: 1
                    )
            )
    }
}

// MARK: - Tailscale & LAN Sync Detail Screen

private struct TailscaleSyncDetailView: View {
    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var sync: IOSTailscaleSyncService
    var onDismissSheet: () -> Void = {}

    @Environment(\.colorScheme) private var scheme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @State private var passphraseDraft = ""
    @State private var aemetKeyDraft = ""
    @State private var newPeerHost = ""
    @State private var savedConfirmation: String?

    var body: some View {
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
                .tint(IOSTheme.accent(scheme))

                HStack {
                    Text("Status")
                    Spacer()
                    SettingsStatusBadge(
                        text: listenerText,
                        dotColor: listenerDotColor,
                        textColor: sync.isLocalNetworkDenied ? IOSTheme.warning(scheme) : .secondary
                    )
                }

                if let addr = sync.localAddress {
                    HStack {
                        Text("Device IP")
                        Spacer()
                        Text(addr)
                            .font(.system(.subheadline, design: .monospaced))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .truncationMode(.middle)
                            .textSelection(.enabled)
                    }
                }

                if let failure = sync.failure {
                    Text(failure)
                        .font(.caption)
                        .foregroundStyle(IOSTheme.color(for: .low, scheme: scheme))
                }
            } footer: {
                Text("Encrypted device-to-device sync over your Tailscale network or Wi-Fi.")
            }

            Section {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text("Sync Passphrase")
                            .font(.subheadline.weight(.medium))
                        Spacer()
                        Button("Generate") {
                            sync.generatePassphrase()
                            passphraseDraft = sync.passphrase
                            showSaved("Passphrase updated")
                        }
                        .font(.caption.weight(.semibold))
                    }
                    SecureField("Default tailnet encryption", text: $passphraseDraft)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .submitLabel(.done)
                        .onSubmit { commitPassphrase() }
                        .modifier(SettingsInputFrame())
                }
                .padding(.vertical, 2)

                Toggle(
                    "Sync Private API Keys (AEMET)",
                    isOn: Binding(
                        get: { sync.syncsAPIKeys },
                        set: { sync.setSyncsAPIKeys($0) }
                    )
                )
                .tint(IOSTheme.accent(scheme))

                VStack(alignment: .leading, spacing: 8) {
                    Text("AEMET OpenData Key (Spain)")
                        .font(.subheadline.weight(.medium))
                    SecureField("Optional — synced from Mac or Android", text: $aemetKeyDraft)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .submitLabel(.done)
                        .onSubmit { commitAEMETKey() }
                        .modifier(SettingsInputFrame())
                }
                .padding(.vertical, 2)

                if let savedConfirmation {
                    Label(savedConfirmation, systemImage: "checkmark.circle.fill")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(IOSTheme.color(for: .high, scheme: scheme))
                }
            } header: {
                Text("Encryption & Regional Keys")
            } footer: {
                Text("Changes save automatically.")
            }

            Section("Devices") {
                HStack(spacing: 8) {
                    TextField("Tailscale IP or hostname", text: $newPeerHost)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .submitLabel(.done)
                        .onSubmit { addPeer() }
                        .modifier(SettingsInputFrame())
                    Button("Add") { addPeer() }
                        .font(.subheadline.weight(.semibold))
                        .buttonStyle(.borderless)
                        .padding(.horizontal, 4)
                        .frame(minHeight: 44)
                        .disabled(newPeerHost.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .accessibilityLabel("Add manual peer")
                }
                .alignmentGuide(.listRowSeparatorLeading) { d in d[.leading] }

                if sync.peers.isEmpty {
                    Text("No devices found yet. Enter a Tailscale IP or open Skysplit on the same Wi-Fi.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(sync.peers) { peer in
                        let syncButton = Button {
                            Task { await sync.sync(peer) }
                        } label: {
                            if case .syncing = sync.activity[peer.id] {
                                ProgressView().controlSize(.small)
                            } else {
                                Text("Sync")
                                    .font(.caption.weight(.semibold))
                            }
                        }
                        .buttonStyle(.bordered)
                        .disabled(!sync.isEnabled)
                        .accessibilityLabel("Sync with \(peer.name)")

                        Group {
                            if dynamicTypeSize.isAccessibilitySize {
                                VStack(alignment: .leading, spacing: 6) {
                                    Text(peer.name)
                                        .font(.body.weight(.medium))
                                    Text(peerSubtitle(peer))
                                        .font(.caption)
                                        .monospacedDigit()
                                        .foregroundStyle(.secondary)
                                    syncButton
                                }
                            } else {
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(peer.name)
                                            .font(.subheadline.weight(.medium))
                                        Text(peerSubtitle(peer))
                                            .font(.caption)
                                            .monospacedDigit()
                                            .foregroundStyle(.secondary)
                                    }
                                    Spacer()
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
                            Spacer()
                            if sync.isSyncingAll {
                                ProgressView().controlSize(.small)
                            } else {
                                Text("Sync All Devices Now")
                                    .fontWeight(.semibold)
                            }
                            Spacer()
                        }
                    }
                    .disabled(!sync.isEnabled || sync.isSyncingAll)
                }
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
        .onAppear {
            passphraseDraft = sync.passphrase
            aemetKeyDraft = sync.aemetKey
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
    }

    private func addPeer() {
        let trimmed = newPeerHost.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        sync.addManualPeer(trimmed)
        newPeerHost = ""
    }

    private func commitPassphrase() {
        guard passphraseDraft != sync.passphrase else { return }
        sync.savePassphrase(passphraseDraft)
        showSaved("Passphrase saved")
    }

    private func commitAEMETKey() {
        guard aemetKeyDraft != sync.aemetKey else { return }
        sync.saveAEMETKey(aemetKeyDraft)
        showSaved("AEMET key saved")
    }

    private func commitPendingDrafts() {
        if passphraseDraft != sync.passphrase {
            sync.savePassphrase(passphraseDraft)
        }
        if aemetKeyDraft != sync.aemetKey {
            sync.saveAEMETKey(aemetKeyDraft)
        }
    }

    private func showSaved(_ message: String) {
        savedConfirmation = message
    }

    private var listenerText: String {
        switch sync.listener {
        case .off: return "Off"
        case .starting: return "Starting…"
        case .listening: return "Listening"
        case let .failed(msg): return sync.isLocalNetworkDenied ? "Permission needed" : msg
        }
    }

    private var listenerDotColor: Color {
        switch sync.listener {
        case .listening: return IOSTheme.color(for: .high, scheme: scheme)
        case .failed: return IOSTheme.warning(scheme)
        case .off, .starting: return .secondary.opacity(0.45)
        }
    }

    private func peerSubtitle(_ peer: SyncPeer) -> String {
        if let act = sync.activity[peer.id] {
            switch act {
            case .testing: return "Checking…"
            case .syncing: return "Syncing…"
            case let .reachable(ms): return "Reachable (\(ms) ms)"
            case let .synced(date): return "Synced \(store.localTimeLabels.time(date))"
            case let .failed(err): return err
            }
        }
        if let last = sync.lastSynced[peer.id] {
            return "Last synced \(store.localTimeLabels.time(last))"
        }
        return peer.address ?? "Local network"
    }
}

// MARK: - Home Assistant Local API Detail Screen

private struct HomeAssistantDetailView: View {
    @ObservedObject var sync: IOSTailscaleSyncService
    var onDismissSheet: () -> Void = {}

    @Environment(\.colorScheme) private var scheme
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var hasCopiedEndpoint = false

    var body: some View {
        Form {
            if sync.isLocalNetworkDenied {
                LocalNetworkDeniedSection(sync: sync)
            }

            Section {
                HStack {
                    Text("Local API")
                    Spacer()
                    SettingsStatusBadge(
                        text: listenerText,
                        dotColor: listenerDotColor,
                        textColor: sync.isLocalNetworkDenied ? IOSTheme.warning(scheme) : .secondary
                    )
                }

                HStack {
                    Text("Accuracy Mesh")
                    Spacer()
                    SettingsStatusBadge(
                        text: meshText,
                        dotColor: meshDotColor,
                        textColor: sync.isLocalNetworkDenied ? IOSTheme.warning(scheme) : .secondary
                    )
                }

                if let endpoint = sync.homeAssistantEndpointURL {
                    let copyButton = Button(hasCopiedEndpoint ? "Copied" : "Copy") {
                        UIPasteboard.general.string = endpoint
                        hasCopiedEndpoint = true
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                    .accessibilityLabel(hasCopiedEndpoint ? "Copied endpoint URL" : "Copy endpoint URL")

                    if dynamicTypeSize.isAccessibilitySize {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Endpoint URL")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            Text(endpoint)
                                .font(.system(.subheadline, design: .monospaced))
                                .textSelection(.enabled)
                            copyButton
                        }
                    } else {
                        HStack(spacing: 8) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Endpoint URL")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                Text(endpoint)
                                    .font(.system(.subheadline, design: .monospaced))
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
            }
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
        case .failed: return IOSTheme.warning(scheme)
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
        if sync.isLocalNetworkDenied { return IOSTheme.warning(scheme) }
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
