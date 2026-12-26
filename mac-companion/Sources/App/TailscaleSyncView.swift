// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import SwiftUI

/// The window of Tailscale Sync: the switch, the passphrase, the API keys and the devices to sync with.
struct TailscaleSyncView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.colorSchemeContrast) private var contrast
    static let size = CGSize(width: 500, height: 772)

    @ObservedObject var service: TailscaleSyncService

    @State private var passphraseDraft = ""
    @State private var isPassphraseVisible = false
    @State private var isConfirmingNewPassphrase = false
    @State private var hasCopied = false
    @State private var hasCopiedHAEndpoint = false
    @State private var keyDraft = ""
    @State private var isKeyVisible = false
    @State private var newPeer = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 11) {
            header
            thisMac
            homeAssistantCard
            passphraseCard
            keysCard
            devicesCard
        }
        .padding(16)
        .frame(minWidth: Self.size.width, minHeight: 700, maxHeight: .infinity, alignment: .top)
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
        HStack(spacing: 12) {
            Image(systemName: "arrow.triangle.2.circlepath")
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(Theme.accent(colorScheme))
                .frame(width: 36, height: 36)
                .background(
                    Theme.accent(colorScheme).opacity(colorScheme == .dark ? 0.18 : 0.11),
                    in: RoundedRectangle(cornerRadius: 9, style: .continuous)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 9, style: .continuous)
                        .strokeBorder(Theme.accent(colorScheme).opacity(0.28), lineWidth: 0.5)
                )
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text("Tailscale Sync")
                    .font(.system(size: 15, weight: .semibold))
                    .accessibilityAddTraits(.isHeader)
                Text("Auto-syncs cities, models, accuracy history, units & keys across your tailnet.")
                    .font(.system(size: 11.5))
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            SyncSwitch(isOn: Binding(get: { service.isEnabled }, set: { service.setEnabled($0) }))
        }
    }

    // MARK: - This Mac

    private var thisMac: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                Text("This Mac")
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .accessibilityAddTraits(.isHeader)
                if let address = service.localAddress {
                    Text(address)
                        .font(.system(size: 12.5, weight: .medium, design: .monospaced))
                        .textSelection(.enabled)
                    Text("port \(String(SyncCrypto.port))")
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                } else {
                    Label("Tailscale is not connected", systemImage: "exclamationmark.triangle.fill")
                        .font(.system(size: 12, weight: .medium))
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
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .card()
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
            Circle().fill(color).frame(width: 7, height: 7).accessibilityHidden(true)
            Text(text).font(.system(size: 11.5, weight: .medium))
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

    // MARK: - Home Assistant & Accuracy Mesh

    private var homeAssistantCard: some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: 8) {
                Text("Accuracy Mesh & Home Assistant")
                    .font(.system(size: 12.5, weight: .semibold))
                    .accessibilityAddTraits(.isHeader)
                meshStatusPill
                Spacer(minLength: 6)
                homeAssistantStatus
            }
            if let endpoint = service.homeAssistantEndpointURL {
                HStack(spacing: 6) {
                    Text(endpoint)
                        .font(.system(size: 11.5, weight: .medium, design: .monospaced))
                        .foregroundStyle(.primary)
                        .textSelection(.enabled)
                        .lineLimit(1)
                        .truncationMode(.middle)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(
                            RoundedRectangle(cornerRadius: 6, style: .continuous)
                                .fill(Theme.innerWash(colorScheme))
                        )
                    Button(hasCopiedHAEndpoint ? "Copied" : "Copy") {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(endpoint, forType: .string)
                        hasCopiedHAEndpoint = true
                    }
                    .controlSize(.small)
                    .help("Copy the Home Assistant API URL for Skysplit integration setup")
                }
            }
            if service.isEnabled, service.lastAccuracyMeshSync != nil {
                TimelineView(.periodic(from: .now, by: 30)) { timeline in
                    Text(homeAssistantCaption(now: timeline.date))
                        .font(.system(size: 10.5))
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            } else {
                Text(homeAssistantCaption(now: Date()))
                    .font(.system(size: 10.5))
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .card()
    }

    @ViewBuilder
    private var meshStatusPill: some View {
        let tint: Color = service.isEnabled
            ? Theme.color(for: .high, scheme: colorScheme)
            : .secondary
        let text: String = {
            guard service.isEnabled else { return "Mesh off" }
            if service.accuracyMeshCityCount > 0 {
                let count = service.accuracyMeshCityCount
                return "Mesh · \(count == 1 ? "1 city" : "\(count) cities")"
            }
            return "Mesh on"
        }()
        Text(text)
            .font(.system(size: 9.5, weight: .semibold))
            .foregroundStyle(tint)
            .padding(.horizontal, 6)
            .padding(.vertical, 1.5)
            .background(Capsule().fill(tint.opacity(colorScheme == .dark ? 0.18 : 0.11)))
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
            Circle().fill(color).frame(width: 7, height: 7).accessibilityHidden(true)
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
        case .listening: return "Accepts read-only GET requests from loopback, Tailscale, and private LAN only (zero secrets)"
        case let .failed(reason): return reason
        }
    }

    private func homeAssistantCaption(now: Date) -> String {
        if !service.isEnabled {
            return "Turn Tailscale Sync on to share verified accuracy across devices and expose the read-only Home Assistant JSON API on port \(HomeAssistantAPI.defaultPort)."
        }
        if case let .failed(reason) = service.homeAssistantListener {
            return "Home Assistant API error: \(reason)"
        }
        if let lastMesh = service.lastAccuracyMeshSync {
            let age = TailscaleSyncService.relativeAge(lastMesh, now: now)
            return "Read-only local/tailnet JSON API (zero secrets) · Accuracy mesh merged \(age)."
        }
        return "Read-only local/tailnet JSON API (zero secrets) · Accuracy history merges automatically with peers."
    }

    // MARK: - Passphrase

    private var passphraseCard: some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: 6) {
                Text("Passphrase")
                    .font(.system(size: 12.5, weight: .semibold))
                    .accessibilityAddTraits(.isHeader)
                Text("Optional").font(.system(size: 11.5)).foregroundStyle(.secondary)
            }
            HStack(spacing: 6) {
                secretField("None needed", accessibilityLabel: "Sync passphrase", text: $passphraseDraft, isVisible: isPassphraseVisible) {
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
            .disabled(!service.isReady)
            Text(passphraseNote)
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(12)
        .card()
        .confirmationDialog(
            "Replace the passphrase?", isPresented: $isConfirmingNewPassphrase
        ) {
            Button("Replace") { service.generatePassphrase() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Devices that have the current one stop syncing with this Mac until you give them the new one.")
        }
    }

    private var hasUnsavedPassphrase: Bool {
        passphraseDraft.trimmingCharacters(in: .whitespacesAndNewlines) != service.passphrase
    }

    private var passphraseNote: String {
        if !service.isReady { return "Reading what was saved…" }
        if hasUnsavedPassphrase, passphraseDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return "Save to go without a passphrase. Remove it on your other devices too."
        }
        return service.passphrase.isEmpty && !hasUnsavedPassphrase
            ? "No passphrase needed on your tailnet — peers discover and sync automatically. Set one only to share API keys over local Wi-Fi."
            : "Use the same passphrase in Skysplit on every device."
    }

    private func copyPassphrase() {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(service.passphrase, forType: .string)
        hasCopied = true
    }

    // MARK: - API keys

    private var keysCard: some View {
        VStack(alignment: .leading, spacing: 7) {
            Toggle(isOn: Binding(get: { service.syncsAPIKeys }, set: { service.setSyncsAPIKeys($0) })) {
                Text("Sync weather API keys")
                    .font(.system(size: 12.5, weight: .semibold))
                    .accessibilityAddTraits(.isHeader)
            }
            .toggleStyle(.checkbox)
            .tint(Theme.accent(colorScheme))
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    Text("AEMET API key")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.secondary)
                    aemetKeyStatusPill
                    Spacer(minLength: 4)
                }
                HStack(spacing: 6) {
                    secretField("Paste your key here", accessibilityLabel: "AEMET API key", text: $keyDraft, isVisible: isKeyVisible) {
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
            }
            .disabled(!service.isReady)
            Text(keysNote)
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(12)
        .card()
    }

    @ViewBuilder
    private var aemetKeyStatusPill: some View {
        if !service.aemetKey.isEmpty {
            let tint = Theme.color(for: .high, scheme: colorScheme)
            let label = service.aemetKeySourcePeer.map { "Synced from \($0)" } ?? "Active"
            HStack(spacing: 4) {
                Image(systemName: service.aemetKeySourcePeer != nil ? "arrow.triangle.2.circlepath" : "checkmark.circle.fill")
                    .font(.system(size: 8.5, weight: .semibold))
                    .accessibilityHidden(true)
                Text(label)
                    .font(.system(size: 9.5, weight: .semibold))
                    .lineLimit(1)
            }
            .foregroundStyle(tint)
            .padding(.horizontal, 6)
            .padding(.vertical, 1.5)
            .background(Capsule().fill(tint.opacity(colorScheme == .dark ? 0.18 : 0.11)))
            .accessibilityLabel("AEMET key status: \(label)")
        } else {
            Text("Not set")
                .font(.system(size: 9.5, weight: .medium))
                .foregroundStyle(.secondary)
                .padding(.horizontal, 6)
                .padding(.vertical, 1.5)
                .background(Capsule().fill(Theme.innerWash(colorScheme)))
                .accessibilityLabel("AEMET key status: Not set")
        }
    }

    private var keysNote: String {
        if !service.syncsAPIKeys {
            return "Used on this Mac for Spain forecasts. Check the box to share across verified Tailscale peers."
        }
        if !service.passphrase.isEmpty {
            return "Encrypted with your passphrase and shared across your synced devices for Spain forecasts."
        }
        if service.localAddress != nil {
            return "Protected by Tailscale WireGuard — shared only with verified Tailscale IPs (100.64/10, fd7a:115c:a1e0::/48)."
        }
        return "Connect Tailscale (or set a passphrase) to share API keys with other devices."
    }

    // MARK: - Devices

    private var devicesCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Text("Devices")
                    .font(.system(size: 12.5, weight: .semibold))
                    .accessibilityAddTraits(.isHeader)
                if service.isSyncingAll { ProgressView().controlSize(.small) }
                Spacer(minLength: 8)
                Button {
                    Task { await service.refreshPeers() }
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .help("Looks again at which devices are on your tailnet")
                .accessibilityLabel("Refresh the devices")
                Button(service.isSyncingAll ? "Syncing…" : "Sync All Tailnet Devices") {
                    Task { await service.syncAllPeers() }
                }
                .buttonStyle(.borderedProminent)
                .tint(Theme.accent(colorScheme))
                .disabled(!canAsk || service.isSyncingAll || service.peers.isEmpty)
            }
            .controlSize(.small)

            if service.peers.isEmpty {
                Text(emptyNote)
                    .font(.system(size: 11.5))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .padding(.horizontal, 20)
            } else {
                ScrollView(.vertical) {
                    // The time since the last sync goes by.
                    TimelineView(.periodic(from: .now, by: 30)) { timeline in
                        VStack(spacing: 0) {
                            ForEach(service.peers) { peer in
                                if peer.id != service.peers.first?.id { Divider().opacity(0.5) }
                                PeerRow(service: service, peer: peer, canAsk: canAsk, now: timeline.date)
                            }
                        }
                    }
                }
                .frame(maxHeight: .infinity)
            }

            HStack(spacing: 6) {
                TextField("Add a device by its name or 100.x.y.z address", text: $newPeer)
                    .textFieldStyle(.roundedBorder)
                    .onSubmit(addPeer)
                    .accessibilityLabel("Add device by name or Tailscale IP address")
                Button("Add", action: addPeer)
                    .disabled(newPeer.trimmingCharacters(in: .whitespaces).isEmpty)
            }
            .controlSize(.small)
            if let incoming = service.lastIncoming {
                Text("Last sync started by another device: \(incoming.name), \(service.localTimeLabels.time(incoming.date))")
                    .font(.system(size: 10.5))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        .padding(12)
        .frame(maxHeight: .infinity, alignment: .top)
        .card()
    }

    /// Whether other devices can be asked anything.
    private var canAsk: Bool {
        service.isEnabled && service.isReady
    }

    private var emptyNote: String {
        service.canListTailnet
            ? "No tailnet devices discovered yet. Devices on your tailnet appear automatically, and any tailnet device that connects is remembered."
            : "Tailscale didn't list tailnet peers. Incoming tailnet devices are remembered automatically, or add one by name or 100.x.y.z address."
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
        .font(.system(size: 12, design: isVisible && !text.wrappedValue.isEmpty ? .monospaced : .default))
        .autocorrectionDisabled()
        .onSubmit(onSubmit)
        .accessibilityLabel(accessibilityLabel)
    }

    private func revealButton(_ isVisible: Binding<Bool>, targetName: String) -> some View {
        Button {
            isVisible.wrappedValue.toggle()
        } label: {
            Image(systemName: isVisible.wrappedValue ? "eye.slash" : "eye")
                .frame(width: 16)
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

    var body: some View {
        let isOffline = peer.isOnline == false
        HStack(spacing: 9) {
            Circle()
                .fill(dotColor)
                .frame(width: 8, height: 8)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                Text(peer.name)
                    .font(.system(size: 12.5, weight: .semibold))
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
                .foregroundStyle(status.color)
                .multilineTextAlignment(.trailing)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: 104, alignment: .trailing)
                // A long name is what gives way, not what happened nor the buttons.
                .layoutPriority(1)
            Button("Test") {
                Task { await service.pingPeer(peer) }
            }
            .fixedSize()
            .disabled(!canAsk || isBusy)
            .opacity(isOffline ? 0.55 : 1)
            .help(isOffline ? "Device appears offline. Click to check anyway." : "Checks that Skysplit answers there, and how fast")
            .accessibilityLabel("Test connection to \(peer.name)")
            Button("Sync now") {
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
        .padding(.vertical, 6)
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
            parts.append("Added by hand")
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
            return ("Answers in \(milliseconds) ms", Theme.color(for: .high, scheme: colorScheme))
        case let .failed(reason)?:
            return (reason, Theme.warning(colorScheme))
        case .synced?, nil:
            guard let date = service.lastSynced[peer.id] else { return ("Never synced", .secondary) }
            return ("Synced " + TailscaleSyncService.relativeAge(date, now: now), .secondary)
        }
    }
}

/// Crisp switch whose ON state stays unmistakably tinted across macOS 13–26/27 and non-focused windows.
private struct SyncSwitch: View {
    @Binding var isOn: Bool

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Button {
            if reduceMotion {
                isOn.toggle()
            } else {
                withAnimation(.easeInOut(duration: 0.16)) { isOn.toggle() }
            }
        } label: {
            ZStack(alignment: isOn ? .trailing : .leading) {
                Capsule()
                    .fill(isOn ? Theme.accent(scheme) : Color.primary.opacity(scheme == .dark ? 0.18 : 0.14))
                    .overlay(
                        Capsule().strokeBorder(
                            contrast == .increased ? Theme.border(scheme, contrast: .increased) : Color.clear,
                            lineWidth: 1
                        )
                    )
                    .frame(width: 40, height: 22)
                Circle()
                    .fill(Color.white)
                    .shadow(color: .black.opacity(0.22), radius: 1.5, y: 0.5)
                    .frame(width: 18, height: 18)
                    .padding(2)
            }
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Tailscale Sync")
        .accessibilityValue(isOn ? "On" : "Off")
        .accessibilityHint("Toggle automatic sync across your Tailscale devices")
        .accessibilityAddTraits(.isButton)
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
        window.contentMinSize = CGSize(width: TailscaleSyncView.size.width, height: 700)
        window.contentMaxSize = CGSize(width: TailscaleSyncView.size.width, height: 960)
        window.center()
        return window
    }
}
