// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import SwiftUI

/// Native macOS Settings-style window for Tailscale Sync: status & local API, security & API keys, and devices.
struct TailscaleSyncView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.colorSchemeContrast) private var contrast
    static let size = CGSize(width: 488, height: 616)

    @ObservedObject var service: TailscaleSyncService

    @State private var passphraseDraft = ""
    @State private var isPassphraseVisible = false
    @State private var isConfirmingNewPassphrase = false
    @State private var hasCopied = false
    @State private var hasCopiedHAEndpoint = false
    @State private var keyDraft = ""
    @State private var isKeyVisible = false
    @State private var newPeer = ""

    private var hairline: Color {
        Theme.border(colorScheme, contrast: contrast)
    }

    private var hairlineHeight: CGFloat {
        contrast == .increased ? 1 : 0.5
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 11) {
            header
            statusAndLocalAPISection
            securityAndKeysSection
            devicesSection
        }
        .padding(14)
        .frame(minWidth: Self.size.width, minHeight: 560, maxHeight: .infinity, alignment: .top)
        // What is typed is only a draft until it is saved.
        .onReceive(service.$passphrase) { passphraseDraft = $0 }
        .onReceive(service.$aemetKey) { keyDraft = $0 }
        .task(id: hasCopied) {
            guard hasCopied else { return }
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            if !Task.isCancelled { hasCopied = false }
        }
        .task(id: hasCopiedHAEndpoint) {
            guard hasCopiedHAEndpoint else { return }
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            if !Task.isCancelled { hasCopiedHAEndpoint = false }
        }
    }

    // MARK: - Header

    private var header: some View {
        HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Tailscale Sync")
                    .font(.system(size: 15, weight: .semibold))
                    .accessibilityAddTraits(.isHeader)
                Text("Syncs cities, models, accuracy, units & keys across your tailnet.")
                    .font(.system(size: 11.5))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            Toggle("Tailscale Sync", isOn: Binding(get: { service.isEnabled }, set: { service.setEnabled($0) }))
                .labelsHidden()
                .toggleStyle(.switch)
                .controlSize(.small)
                .tint(Theme.accent(colorScheme))
                .accessibilityLabel("Tailscale Sync")
                .accessibilityHint("Toggle automatic sync across your Tailscale devices")
        }
    }

    // MARK: - Section 1: Status & Local API

    private var statusAndLocalAPISection: some View {
        VStack(alignment: .leading, spacing: 6) {
            SectionEyebrow("Status & Local API")

            VStack(alignment: .leading, spacing: 0) {
                // Row 1: This Mac
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        Text("This Mac")
                            .font(.system(size: 12, weight: .medium))
                        if let address = service.localAddress {
                            Text("\(address):\(String(SyncCrypto.port))")
                                .font(.system(size: 12, weight: .regular, design: .monospaced))
                                .foregroundStyle(.secondary)
                                .textSelection(.enabled)
                        } else {
                            Label("Tailscale not connected", systemImage: "exclamationmark.triangle.fill")
                                .font(.system(size: 11.5, weight: .medium))
                                .foregroundStyle(Theme.warning(colorScheme))
                        }
                        Spacer(minLength: 8)
                        listenerStatus
                    }
                    if let last = service.lastSyncDate {
                        TimelineView(.periodic(from: .now, by: 30)) { timeline in
                            Text("Last synced \(TailscaleSyncService.relativeAge(last, now: timeline.date))")
                                .font(.system(size: 10.5))
                                .foregroundStyle(.secondary)
                        }
                    }
                    if let failure = service.failure {
                        Text(failure)
                            .font(.system(size: 11))
                            .foregroundStyle(Theme.warning(colorScheme))
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.horizontal, Theme.cardPadding)
                .padding(.vertical, 8)

                Rectangle().fill(hairline).frame(height: hairlineHeight)

                // Row 2: Accuracy Mesh & Home Assistant Local API
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 6) {
                        Text("Home Assistant & Mesh")
                            .font(.system(size: 12, weight: .medium))
                        Text("·")
                            .foregroundStyle(.secondary)
                        Text(meshStatusText)
                            .font(.system(size: 11.5))
                            .foregroundStyle(.secondary)
                        Spacer(minLength: 8)
                        homeAssistantStatus
                    }
                    if let endpoint = service.homeAssistantEndpointURL {
                        HStack(spacing: 8) {
                            Text(endpoint)
                                .font(.system(size: 11.5, design: .monospaced))
                                .foregroundStyle(.secondary)
                                .textSelection(.enabled)
                                .lineLimit(1)
                                .truncationMode(.middle)
                                .frame(maxWidth: .infinity, alignment: .leading)
                            Button(hasCopiedHAEndpoint ? "Copied" : "Copy") {
                                NSPasteboard.general.clearContents()
                                NSPasteboard.general.setString(endpoint, forType: .string)
                                hasCopiedHAEndpoint = true
                            }
                            .controlSize(.small)
                            .help("Copy read-only local/tailnet JSON API URL (zero secrets)")
                        }
                    }
                    if service.isEnabled, service.lastAccuracyMeshSync != nil {
                        TimelineView(.periodic(from: .now, by: 30)) { timeline in
                            Text(homeAssistantCaption(now: timeline.date))
                                .font(.system(size: 10.5))
                                .foregroundStyle(.secondary)
                                .lineLimit(2)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    } else {
                        Text(homeAssistantCaption(now: Date()))
                            .font(.system(size: 10.5))
                            .foregroundStyle(.secondary)
                            .lineLimit(2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.horizontal, Theme.cardPadding)
                .padding(.vertical, 8)
                .help("Read-only local/tailnet JSON API (zero secrets). Accepts GET requests from loopback, Tailscale, and private LAN only.")
            }
            .card(cornerRadius: Theme.cornerRadius)
        }
    }

    private var listenerStatus: some View {
        let (text, color): (String, Color) = {
            switch service.listener {
            case .off: return ("Off", .secondary)
            case .starting: return ("Starting…", .secondary)
            case .listening: return ("Listening", Theme.color(for: .high, scheme: colorScheme))
            case .failed: return ("Can't listen", Theme.warning(colorScheme))
            }
        }()
        return HStack(spacing: 5) {
            Circle().fill(color).frame(width: 6.5, height: 6.5).accessibilityHidden(true)
            Text(text).font(.system(size: 11, weight: .medium))
        }
        .help(listenerHelp)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Sync listener: \(text). \(listenerHelp)")
    }

    private var listenerHelp: String {
        switch service.listener {
        case .off: return "Turn Tailscale Sync on to let your phones sync with this Mac"
        case .starting: return "Opening port \(SyncCrypto.port)"
        case .listening: return "Phones can sync with this Mac whenever it is awake"
        case let .failed(reason): return reason
        }
    }

    private var meshStatusText: String {
        guard service.isEnabled else { return "Mesh off" }
        if service.accuracyMeshCityCount > 0 {
            let count = service.accuracyMeshCityCount
            return count == 1 ? "1 city" : "\(count) cities"
        }
        return "Mesh active"
    }

    private var homeAssistantStatus: some View {
        let (text, color): (String, Color) = {
            switch service.homeAssistantListener {
            case .off: return ("API off", .secondary)
            case .starting: return ("Starting…", .secondary)
            case .listening: return ("Port \(HomeAssistantAPI.defaultPort)", Theme.color(for: .high, scheme: colorScheme))
            case .failed: return ("API error", Theme.warning(colorScheme))
            }
        }()
        return HStack(spacing: 5) {
            Circle().fill(color).frame(width: 6.5, height: 6.5).accessibilityHidden(true)
            Text(text).font(.system(size: 11, weight: .medium))
        }
        .help(homeAssistantHelp)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Home Assistant API: \(text). \(homeAssistantHelp)")
    }

    private var homeAssistantHelp: String {
        switch service.homeAssistantListener {
        case .off: return "Turn Tailscale Sync on to expose the read-only Home Assistant JSON API"
        case .starting: return "Opening read-only Home Assistant API on port \(HomeAssistantAPI.defaultPort)"
        case .listening: return "Read-only GET endpoint for loopback, Tailscale, and private LAN (zero secrets)"
        case let .failed(reason): return reason
        }
    }

    private func homeAssistantCaption(now: Date) -> String {
        if !service.isEnabled {
            return "Enable sync to share verified accuracy and expose the local Home Assistant API."
        }
        if case let .failed(reason) = service.homeAssistantListener {
            return "Home Assistant API error: \(reason)"
        }
        if let lastMesh = service.lastAccuracyMeshSync {
            let age = TailscaleSyncService.relativeAge(lastMesh, now: now)
            return "Read-only local JSON API · Accuracy mesh merged \(age)."
        }
        return "Read-only local JSON API · Accuracy history merges automatically."
    }

    // MARK: - Section 2: Security & API Keys

    private var securityAndKeysSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            SectionEyebrow("Security & API Keys")

            VStack(alignment: .leading, spacing: 0) {
                // Row 1: Passphrase
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 6) {
                        Text("Passphrase")
                            .font(.system(size: 12, weight: .medium))
                        Text("Optional")
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                    }
                    HStack(spacing: 6) {
                        secretField("None needed on tailnet", accessibilityLabel: "Sync passphrase", text: $passphraseDraft, isVisible: isPassphraseVisible) {
                            service.setPassphrase(passphraseDraft)
                        }
                        revealButton($isPassphraseVisible, targetName: "passphrase").disabled(passphraseDraft.isEmpty)
                        if hasUnsavedPassphrase {
                            Button("Save") { service.setPassphrase(passphraseDraft) }
                                .keyboardShortcut(.defaultAction)
                        } else if !service.passphrase.isEmpty {
                            Button(hasCopied ? "Copied" : "Copy", action: copyPassphrase)
                                .help("Copies the passphrase, to paste it in Skysplit on another device")
                        }
                        Button("Generate") {
                            if service.passphrase.isEmpty {
                                service.generatePassphrase()
                            } else {
                                isConfirmingNewPassphrase = true
                            }
                        }
                        .help("Makes a passphrase that can't be guessed")
                    }
                    .controlSize(.small)
                    .disabled(!service.isReady)

                    Text(passphraseNote)
                        .font(.system(size: 10.5))
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.horizontal, Theme.cardPadding)
                .padding(.vertical, 8)
                .confirmationDialog(
                    "Replace the passphrase?", isPresented: $isConfirmingNewPassphrase
                ) {
                    Button("Replace") { service.generatePassphrase() }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("Devices that have the current one stop syncing with this Mac until you give them the new one.")
                }

                Rectangle().fill(hairline).frame(height: hairlineHeight)

                // Row 2: Weather API Keys
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 8) {
                        Toggle(isOn: Binding(get: { service.syncsAPIKeys }, set: { service.setSyncsAPIKeys($0) })) {
                            Text("Sync weather API keys")
                                .font(.system(size: 12, weight: .medium))
                        }
                        .toggleStyle(.checkbox)
                        .tint(Theme.accent(colorScheme))

                        Spacer(minLength: 6)

                        aemetKeyStatusText
                    }

                    HStack(spacing: 6) {
                        Text("AEMET")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(.secondary)
                            .frame(width: 42, alignment: .leading)
                        secretField("Paste AEMET API key", accessibilityLabel: "AEMET API key", text: $keyDraft, isVisible: isKeyVisible) {
                            service.setAEMETKey(keyDraft)
                        }
                        revealButton($isKeyVisible, targetName: "AEMET API key").disabled(keyDraft.isEmpty)
                        Button("Save") { service.setAEMETKey(keyDraft) }
                            .disabled(SyncAPIKeys.cleaned(keyDraft) == service.aemetKey)
                        if !service.aemetKey.isEmpty {
                            Button("Clear") {
                                keyDraft = ""
                                service.setAEMETKey("")
                            }
                            .help("Remove the AEMET API key from this Mac")
                        }
                    }
                    .controlSize(.small)
                    .disabled(!service.isReady)

                    Text(keysNote)
                        .font(.system(size: 10.5))
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .help("Shared only with verified Tailscale WireGuard peers (100.64/10, fd7a:115c:a1e0::/48) or passphrase-authenticated local peers.")
                }
                .padding(.horizontal, Theme.cardPadding)
                .padding(.vertical, 8)
            }
            .card(cornerRadius: Theme.cornerRadius)
        }
    }

    private var hasUnsavedPassphrase: Bool {
        passphraseDraft.trimmingCharacters(in: .whitespacesAndNewlines) != service.passphrase
    }

    private var passphraseNote: String {
        if !service.isReady { return "Reading saved settings…" }
        if hasUnsavedPassphrase, passphraseDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return "Save to clear passphrase. Remove it on other devices too."
        }
        return service.passphrase.isEmpty && !hasUnsavedPassphrase
            ? "Peers on your tailnet sync automatically. Set one only to share keys over local Wi-Fi."
            : "Use the same passphrase in Skysplit on every device."
    }

    private func copyPassphrase() {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(service.passphrase, forType: .string)
        hasCopied = true
    }

    @ViewBuilder
    private var aemetKeyStatusText: some View {
        if !service.aemetKey.isEmpty {
            let label = service.aemetKeySourcePeer.map { "Synced from \($0)" } ?? "Active"
            HStack(spacing: 4) {
                Circle()
                    .fill(Theme.color(for: .high, scheme: colorScheme))
                    .frame(width: 5.5, height: 5.5)
                    .accessibilityHidden(true)
                Text(label)
                    .font(.system(size: 10.5))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            .accessibilityLabel("AEMET key status: \(label)")
        } else {
            Text("Not set")
                .font(.system(size: 10.5))
                .foregroundStyle(.secondary)
                .accessibilityLabel("AEMET key status: Not set")
        }
    }

    private var keysNote: String {
        if !service.syncsAPIKeys {
            return "Used on this Mac for Spain forecasts. Enable above to share across your tailnet."
        }
        if !service.passphrase.isEmpty {
            return "Encrypted with your passphrase and shared across synced devices."
        }
        if service.localAddress != nil {
            return "Protected by Tailscale WireGuard — shared only with verified tailnet peers."
        }
        return "Connect Tailscale (or set a passphrase) to share API keys with other devices."
    }

    // MARK: - Section 3: Devices

    private var devicesSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                SectionEyebrow("Devices")
                if service.isSyncingAll { ProgressView().controlSize(.mini) }
                Spacer(minLength: 8)
                Button {
                    Task { await service.refreshPeers() }
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .controlSize(.small)
                .help("Refresh tailnet devices")
                .accessibilityLabel("Refresh the devices")
                Button(service.isSyncingAll ? "Syncing…" : "Sync All") {
                    Task { await service.syncAllPeers() }
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
                .disabled(!canAsk || service.isSyncingAll || service.peers.isEmpty)
            }

            VStack(alignment: .leading, spacing: 0) {
                if service.peers.isEmpty {
                    Text(emptyNote)
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 22)
                        .padding(.horizontal, 16)
                } else {
                    ScrollView(.vertical) {
                        TimelineView(.periodic(from: .now, by: 30)) { timeline in
                            VStack(spacing: 0) {
                                ForEach(service.peers) { peer in
                                    if peer.id != service.peers.first?.id {
                                        Rectangle()
                                            .fill(hairline)
                                            .frame(height: hairlineHeight)
                                            .padding(.horizontal, Theme.cardPadding)
                                    }
                                    PeerRow(service: service, peer: peer, canAsk: canAsk, now: timeline.date)
                                }
                            }
                        }
                    }
                    .frame(maxHeight: 196)
                }

                Rectangle().fill(hairline).frame(height: hairlineHeight)

                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 6) {
                        TextField("Add device by name or 100.x.y.z", text: $newPeer)
                            .textFieldStyle(.roundedBorder)
                            .onSubmit(addPeer)
                            .accessibilityLabel("Add device by name or Tailscale IP address")
                        Button("Add", action: addPeer)
                            .disabled(newPeer.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                    .controlSize(.small)

                    if let incoming = service.lastIncoming {
                        Text("Last incoming sync: \(incoming.name), \(service.localTimeLabels.time(incoming.date))")
                            .font(.system(size: 10.5))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
                .padding(.horizontal, Theme.cardPadding)
                .padding(.vertical, 8)
            }
            .card(cornerRadius: Theme.cornerRadius)
        }
    }

    /// Whether other devices can be asked anything.
    private var canAsk: Bool {
        service.isEnabled && service.isReady
    }

    private var emptyNote: String {
        service.canListTailnet
            ? "No tailnet devices discovered yet. Devices on your tailnet appear automatically."
            : "Incoming tailnet devices are remembered automatically, or add one by name or 100.x.y.z."
    }

    private func addPeer() {
        service.addPeer(newPeer)
        newPeer = ""
    }

    // MARK: - Pieces

    /// A field for something secret, which is only readable when asked.
    private func secretField(
        _ prompt: String,
        accessibilityLabel: String,
        text: Binding<String>,
        isVisible: Bool,
        onSubmit: @escaping () -> Void
    ) -> some View {
        Group {
            if isVisible {
                TextField(prompt, text: text)
            } else {
                SecureField(prompt, text: text)
            }
        }
        .textFieldStyle(.roundedBorder)
        .font(.system(size: 11.5, design: isVisible && !text.wrappedValue.isEmpty ? .monospaced : .default))
        .autocorrectionDisabled()
        .onSubmit(onSubmit)
        .accessibilityLabel(accessibilityLabel)
    }

    private func revealButton(_ isVisible: Binding<Bool>, targetName: String) -> some View {
        Button {
            isVisible.wrappedValue.toggle()
        } label: {
            Image(systemName: isVisible.wrappedValue ? "eye.slash" : "eye")
                .frame(width: 14)
        }
        .help(isVisible.wrappedValue ? "Hide \(targetName)" : "Show \(targetName)")
        .accessibilityLabel(isVisible.wrappedValue ? "Hide \(targetName)" : "Show \(targetName)")
    }
}

// MARK: - A device

private struct PeerRow: View {
    @Environment(\.colorScheme) private var colorScheme
    @ObservedObject var service: TailscaleSyncService
    let peer: SyncPeer
    let canAsk: Bool
    let now: Date

    @State private var isHovered = false

    var body: some View {
        let isOffline = peer.isOnline == false
        HStack(spacing: 8) {
            Circle()
                .fill(dotColor)
                .frame(width: 7, height: 7)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                Text(peer.name)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(isOffline ? .secondary : .primary)
                    .lineLimit(1)
                    .truncationMode(.middle)
                Text(detail)
                    .font(.system(size: 10.5))
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            Text(status.text)
                .font(.system(size: 10.5, weight: .medium))
                .monospacedDigit()
                .foregroundStyle(status.color)
                .multilineTextAlignment(.trailing)
                .lineLimit(1)
                .layoutPriority(1)

            if isHovered {
                Button {
                    Task { await service.pingPeer(peer) }
                } label: {
                    Image(systemName: "waveform.path.ecg")
                        .font(.system(size: 10.5))
                }
                .buttonStyle(.borderless)
                .disabled(!canAsk || isBusy)
                .help("Test connection latency")
                .accessibilityLabel("Test connection to \(peer.name)")
            }

            Button("Sync") {
                Task { await service.sync(with: peer) }
            }
            .fixedSize()
            .disabled(!canAsk || isBusy)
            .opacity(isOffline ? 0.55 : 1)
            .accessibilityLabel("Sync now with \(peer.name)")

            if peer.manualEntry != nil {
                Button {
                    service.removePeer(peer)
                } label: {
                    Image(systemName: "xmark.circle.fill").foregroundStyle(.tertiary)
                }
                .buttonStyle(.borderless)
                .help("Remove from the list")
                .accessibilityLabel("Remove \(peer.name)")
            }
        }
        .controlSize(.small)
        .padding(.horizontal, Theme.cardPadding)
        .padding(.vertical, 6)
        .onHover { isHovered = $0 }
        .contextMenu {
            Button("Sync Now") {
                Task { await service.sync(with: peer) }
            }
            .disabled(!canAsk || isBusy)
            Button("Test Connection") {
                Task { await service.pingPeer(peer) }
            }
            .disabled(!canAsk || isBusy)
            if peer.manualEntry != nil {
                Divider()
                Button("Remove Device", role: .destructive) {
                    service.removePeer(peer)
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("\(peer.name), \(detail), \(status.text)")
    }

    private var isBusy: Bool {
        let activity = service.activity[peer.id]
        return activity == .testing || activity == .syncing
    }

    private var dotColor: Color {
        switch peer.isOnline {
        case true?: return Theme.color(for: .high, scheme: colorScheme)
        case false?: return Color.secondary.opacity(0.4)
        case nil: return Color.secondary.opacity(0.8)
        }
    }

    /// "100.88.14.2 · Android"
    private var detail: String {
        var parts: [String] = []
        switch peer.origin {
        case .tailscale:
            if let address = peer.address { parts.append(address) }
            if let os = peer.os, !os.isEmpty { parts.append(os.lowercased() == "android" ? "Android" : os) }
            if peer.isOnline == false { parts.append("Offline") }
        case .localNetwork:
            parts.append("Local network")
        case .manual:
            parts.append("Manual")
        }
        return parts.joined(separator: " · ")
    }

    private var status: (text: String, color: Color) {
        switch service.activity[peer.id] {
        case .testing?:
            return ("Testing…", .secondary)
        case .syncing?:
            return ("Syncing…", .secondary)
        case let .reachable(milliseconds)?:
            if let date = service.lastSynced[peer.id] {
                return ("\(milliseconds) ms · \(TailscaleSyncService.relativeAge(date, now: now))", Theme.color(for: .high, scheme: colorScheme))
            }
            return ("\(milliseconds) ms", Theme.color(for: .high, scheme: colorScheme))
        case let .failed(reason)?:
            return (reason, Theme.warning(colorScheme))
        case .synced?, nil:
            guard let date = service.lastSynced[peer.id] else { return ("Never synced", .secondary) }
            return ("Synced " + TailscaleSyncService.relativeAge(date, now: now), .secondary)
        }
    }
}

// MARK: - Window

/// Opens the window and tears down its SwiftUI hosting view on close so `TimelineView` and Bonjour
/// discovery never tick in the background when the window is closed.
@MainActor
final class SyncWindowController: NSObject, NSWindowDelegate {
    private let service: TailscaleSyncService
    private var window: NSWindow?

    init(service: TailscaleSyncService) {
        self.service = service
        super.init()
    }

    deinit {
        guard let closing = window else { return }
        if Thread.isMainThread {
            MainActor.assumeIsolated {
                closing.delegate = nil
                closing.contentViewController = nil
                closing.close()
            }
        } else {
            DispatchQueue.main.async {
                closing.delegate = nil
                closing.contentViewController = nil
                closing.close()
            }
        }
    }

    func show() {
        let window = window ?? makeWindow()
        self.window = window
        service.windowDidOpen()
        // A menu-bar app is never active by itself, and the window would open behind everything else.
        AppActivation.activate()
        window.makeKeyAndOrderFront(nil)
    }

    func windowWillClose(_ notification: Notification) {
        service.windowDidClose()
        if let closing = notification.object as? NSWindow, closing === window {
            closing.contentViewController = nil
            closing.delegate = nil
            window = nil
        }
    }

    private func makeWindow() -> NSWindow {
        let window = NSWindow(
            contentRect: NSRect(origin: .zero, size: TailscaleSyncView.size),
            styleMask: [.titled, .closable, .resizable],
            backing: .buffered,
            defer: false
        )
        window.title = "Tailscale Sync"
        window.isReleasedWhenClosed = false
        window.delegate = self
        window.contentViewController = NSHostingController(rootView: TailscaleSyncView(service: service))
        window.setContentSize(TailscaleSyncView.size)
        window.contentMinSize = CGSize(width: TailscaleSyncView.size.width, height: 540)
        window.contentMaxSize = CGSize(width: TailscaleSyncView.size.width, height: 860)
        window.center()
        return window
    }
}
