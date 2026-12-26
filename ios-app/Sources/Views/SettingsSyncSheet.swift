// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI
import UIKit

/// Units, Display preferences, Outdoor preset, and encrypted Tailscale Sync management sheet.
struct SettingsSyncSheet: View {
    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var sync: IOSTailscaleSyncService

    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var scheme

    @State private var passphraseDraft = ""
    @State private var aemetKeyDraft = ""
    @State private var newPeerHost = ""
    @State private var hasCopiedHAEndpoint = false

    var body: some View {
        NavigationStack {
            Form {
                tailscaleSyncSection
                homeAssistantSection
                peersSection
                unitsSection
                featuresSection
            }
            .navigationTitle("Settings & Sync")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { dismiss() }
                        .fontWeight(.semibold)
                }
            }
            .onAppear {
                passphraseDraft = sync.passphrase
                aemetKeyDraft = sync.aemetKey
                sync.beginDiscovery()
            }
            .onDisappear {
                sync.endDiscovery()
            }
            .task(id: hasCopiedHAEndpoint) {
                guard hasCopiedHAEndpoint else { return }
                try? await Task.sleep(nanoseconds: 1_500_000_000)
                if !Task.isCancelled {
                    hasCopiedHAEndpoint = false
                }
            }
        }
    }

    // MARK: - Tailscale Sync

    private var tailscaleSyncSection: some View {
        Section {
            Toggle(
                "Tailscale & LAN Sync",
                isOn: Binding(
                    get: { sync.isEnabled },
                    set: { sync.setEnabled($0) }
                )
            )
            .tint(IOSTheme.accent(scheme))

            HStack {
                Text("Status")
                Spacer()
                Text(listenerText)
                    .foregroundStyle(sync.listener == .listening ? IOSTheme.color(for: .high, scheme: scheme) : .secondary)
            }

            if let addr = sync.localAddress {
                HStack {
                    Text("Tailnet IP")
                    Spacer()
                    Text(addr)
                        .font(.system(.subheadline, design: .monospaced))
                        .foregroundStyle(.secondary)
                }
            }

            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text("Passphrase")
                        .font(.subheadline)
                    Spacer()
                    Button("Generate") {
                        sync.generatePassphrase()
                        passphraseDraft = sync.passphrase
                    }
                    .font(.caption.weight(.semibold))
                }
                HStack {
                    SecureField("Default tailnet encryption", text: $passphraseDraft)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    if passphraseDraft != sync.passphrase {
                        Button("Save") {
                            sync.savePassphrase(passphraseDraft)
                        }
                        .font(.caption.weight(.semibold))
                    }
                }
            }

            Toggle(
                "Sync Private API Keys (AEMET)",
                isOn: Binding(
                    get: { sync.syncsAPIKeys },
                    set: { sync.setSyncsAPIKeys($0) }
                )
            )
            .tint(IOSTheme.accent(scheme))

            VStack(alignment: .leading, spacing: 6) {
                Text("AEMET OpenData API Key (Spain)")
                    .font(.subheadline)
                HStack {
                    SecureField("Optional — synced from Mac/Android", text: $aemetKeyDraft)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    if aemetKeyDraft != sync.aemetKey {
                        Button("Save") {
                            sync.saveAEMETKey(aemetKeyDraft)
                        }
                        .font(.caption.weight(.semibold))
                    }
                }
            }

            if let failure = sync.failure {
                Text(failure)
                    .font(.caption)
                    .foregroundStyle(IOSTheme.color(for: .low, scheme: scheme))
            }
        } header: {
            Text("Tailscale Sync")
        } footer: {
            Text("End-to-end encrypted with AES-256-GCM over TCP port 47835. Syncs saved cities, enabled models, 30-day accuracy history, units, and optional AEMET API key with Skysplit on Mac and Android.")
        }
    }

    // MARK: - Home Assistant Local API & Accuracy Mesh

    private var homeAssistantSection: some View {
        Section {
            HStack {
                Text("Local API Status")
                Spacer()
                HStack(spacing: 6) {
                    Circle()
                        .fill(homeAssistantStatusColor)
                        .frame(width: 8, height: 8)
                        .accessibilityHidden(true)
                    Text(homeAssistantListenerText)
                        .foregroundStyle(sync.homeAssistantListener == .listening ? IOSTheme.color(for: .high, scheme: scheme) : .secondary)
                }
            }

            HStack {
                Text("Accuracy Mesh")
                Spacer()
                Text(accuracyMeshStatusText)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(sync.isEnabled ? IOSTheme.color(for: .high, scheme: scheme) : .secondary)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(
                        Capsule().fill(
                            (sync.isEnabled ? IOSTheme.color(for: .high, scheme: scheme) : Color.secondary)
                                .opacity(scheme == .dark ? 0.18 : 0.12)
                        )
                    )
            }

            if let endpoint = sync.homeAssistantEndpointURL {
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
                    Button(hasCopiedHAEndpoint ? "Copied" : "Copy") {
                        UIPasteboard.general.string = endpoint
                        hasCopiedHAEndpoint = true
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
            }
        } header: {
            Text("Home Assistant API")
        } footer: {
            Text(homeAssistantFooterText)
        }
    }

    private var peersSection: some View {
        Section("Devices") {
            HStack {
                TextField("Tailscale IP or MagicDNS host", text: $newPeerHost)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                Button("Add") {
                    sync.addManualPeer(newPeerHost)
                    newPeerHost = ""
                }
                .disabled(newPeerHost.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }

            if sync.peers.isEmpty {
                Text("No peers found yet. Add your Mac or Android Tailscale IP (100.x.y.z), or keep Skysplit open on the same Wi-Fi.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                ForEach(sync.peers) { peer in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(peer.name)
                                .font(.system(size: 14.5, weight: .medium))
                            Text(peerSubtitle(peer))
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button {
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

    // MARK: - Units & Features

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

    private var listenerText: String {
        switch sync.listener {
        case .off: return "Off"
        case .starting: return "Starting…"
        case .listening: return "Listening · :47835"
        case let .failed(msg): return msg
        }
    }

    private var homeAssistantListenerText: String {
        switch sync.homeAssistantListener {
        case .off: return "Off"
        case .starting: return "Starting…"
        case .listening: return "Listening · :\(HomeAssistantAPI.defaultPort)"
        case let .failed(msg): return msg
        }
    }

    private var homeAssistantStatusColor: Color {
        switch sync.homeAssistantListener {
        case .listening: return IOSTheme.color(for: .high, scheme: scheme)
        case .failed: return IOSTheme.warning(scheme)
        case .off, .starting: return .secondary.opacity(0.5)
        }
    }

    private var accuracyMeshStatusText: String {
        guard sync.isEnabled else { return "Mesh off" }
        if sync.accuracyMeshCityCount > 0 {
            let count = sync.accuracyMeshCityCount
            return "Mesh · \(count == 1 ? "1 city" : "\(count) cities")"
        }
        return "Mesh active"
    }

    private var homeAssistantFooterText: String {
        if !sync.isEnabled {
            return "Turn Tailscale Sync on to merge verified accuracy across devices and expose the read-only Home Assistant JSON API on port \(HomeAssistantAPI.defaultPort)."
        }
        if let lastMesh = sync.lastAccuracyMeshSync {
            let age = IOSTailscaleSyncService.relativeAge(lastMesh, now: Date())
            return "Read-only GET endpoints (/api/v1/health, /cities, /weather, /accuracy) accessible only on loopback, Tailscale, and private LAN with zero secrets. Accuracy mesh merged \(age)."
        }
        return "Read-only GET endpoints (/api/v1/health, /cities, /weather, /accuracy) accessible only on loopback, Tailscale, and private LAN with zero secrets. Pauses cleanly when Skysplit moves to the background."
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
