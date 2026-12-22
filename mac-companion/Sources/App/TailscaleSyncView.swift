// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import SwiftUI

/// The window of Tailscale Sync: the switch, the passphrase, the API keys and the devices to sync with.
struct TailscaleSyncView: View {
    static let size = CGSize(width: 500, height: 640)

    @ObservedObject var service: TailscaleSyncService

    @State private var passphraseDraft = ""
    @State private var isPassphraseVisible = false
    @State private var isConfirmingNewPassphrase = false
    @State private var hasCopied = false
    @State private var keyDraft = ""
    @State private var isKeyVisible = false
    @State private var newPeer = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            header
            thisMac
            passphraseCard
            keysCard
            devicesCard
        }
        .padding(16)
        .frame(width: Self.size.width, height: Self.size.height, alignment: .top)
        // What is typed is only a draft until it is saved.
        .onReceive(service.$passphrase) { passphraseDraft = $0 }
        .onReceive(service.$aemetKey) { keyDraft = $0 }
    }

    // MARK: - Header

    private var header: some View {
        HStack(spacing: 12) {
            Image(systemName: "arrow.triangle.2.circlepath")
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 38, height: 38)
                .background(Theme.brandGradient, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text("Tailscale Sync").font(.system(size: 15, weight: .semibold))
                Text("Cities, models and units, encrypted between your devices.")
                    .font(.system(size: 11.5))
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            Toggle("Tailscale Sync", isOn: Binding(get: { service.isEnabled }, set: { service.setEnabled($0) }))
                .toggleStyle(.switch)
                .labelsHidden()
        }
    }

    // MARK: - This Mac

    private var thisMac: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                Text("This Mac").font(.system(size: 11.5, weight: .semibold)).foregroundStyle(.secondary)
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
                        .foregroundStyle(.orange)
                }
                Spacer(minLength: 8)
                listenerStatus
            }
            if let failure = service.failure {
                Text(failure)
                    .font(.system(size: 11))
                    .foregroundStyle(.orange)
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
            case .needsPassphrase: return ("Needs a passphrase", .orange)
            case .starting: return ("Starting…", .secondary)
            case .listening: return ("Listening", .green)
            case .failed: return ("Can't listen", .orange)
            }
        }()
        return HStack(spacing: 5) {
            Circle().fill(color).frame(width: 7, height: 7)
            Text(text).font(.system(size: 11.5, weight: .medium))
        }
        .help(listenerHelp)
    }

    private var listenerHelp: String {
        switch service.listener {
        case .off: return "Turn Tailscale Sync on to let your phones sync with this Mac"
        case .needsPassphrase: return "Type or generate a passphrase"
        case .starting: return "Opening port \(SyncCrypto.port)"
        case .listening: return "Phones can sync with this Mac whenever it is awake"
        case let .failed(reason): return reason
        }
    }

    // MARK: - Passphrase

    private var passphraseCard: some View {
        VStack(alignment: .leading, spacing: 7) {
            Text("Passphrase").font(.system(size: 12.5, weight: .semibold))
            HStack(spacing: 6) {
                secretField("Shared passphrase", text: $passphraseDraft, isVisible: isPassphraseVisible) {
                    service.setPassphrase(passphraseDraft)
                }
                revealButton($isPassphraseVisible)
                if hasUnsavedPassphrase {
                    Button("Save") { service.setPassphrase(passphraseDraft) }
                        .keyboardShortcut(.defaultAction)
                        .disabled(isPassphraseTooShort)
                } else {
                    Button(hasCopied ? "Copied" : "Copy", action: copyPassphrase)
                        .disabled(service.passphrase.isEmpty)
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
            Text(passphraseNote.text)
                .font(.system(size: 11))
                .foregroundStyle(passphraseNote.isWarning ? Color.orange : Color.secondary)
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

    /// Nothing at all is fine: it removes the passphrase.
    private var isPassphraseTooShort: Bool {
        let count = passphraseDraft.trimmingCharacters(in: .whitespacesAndNewlines).count
        return count > 0 && count < SyncCrypto.minPassphraseLength
    }

    private var passphraseNote: (text: String, isWarning: Bool) {
        if !service.isReady { return ("Reading the keychain…", false) }
        if isPassphraseTooShort {
            return ("A passphrase has at least \(SyncCrypto.minPassphraseLength) characters.", true)
        }
        if !service.passphrase.isEmpty, service.passphrase.count < 12 {
            return ("A short passphrase can be guessed by who records what is sent. Generate one instead.", true)
        }
        return ("Use the same passphrase in Skysplit on every device. It is kept in the keychain of this Mac.", false)
    }

    private func copyPassphrase() {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(service.passphrase, forType: .string)
        hasCopied = true
        Task {
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            hasCopied = false
        }
    }

    // MARK: - API keys

    private var keysCard: some View {
        VStack(alignment: .leading, spacing: 7) {
            Toggle(isOn: Binding(get: { service.syncsAPIKeys }, set: { service.setSyncsAPIKeys($0) })) {
                Text("Sync private API keys (e.g. AEMET)").font(.system(size: 12.5, weight: .semibold))
            }
            .toggleStyle(.checkbox)
            HStack(spacing: 6) {
                Text("AEMET API key").font(.system(size: 12))
                secretField("Paste your key here", text: $keyDraft, isVisible: isKeyVisible) {
                    service.setAEMETKey(keyDraft)
                }
                revealButton($isKeyVisible)
                Button("Save") { service.setAEMETKey(keyDraft) }
                    .disabled(SyncAPIKeys.cleaned(keyDraft) == service.aemetKey)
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

    private var keysNote: String {
        service.syncsAPIKeys
            ? "Paste it here once: it goes, encrypted, to every device that syncs API keys too. It is kept in the keychain."
            : "The key stays in the keychain of this Mac. Check the box to send it, encrypted, to your other devices."
    }

    // MARK: - Devices

    private var devicesCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Text("Devices").font(.system(size: 12.5, weight: .semibold))
                if service.isSyncingAll { ProgressView().controlSize(.small) }
                Spacer(minLength: 8)
                Button {
                    Task { await service.refreshPeers() }
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .help("Looks again at which devices are on your tailnet")
                .accessibilityLabel("Refresh the devices")
                Button("Sync All") {
                    Task { await service.syncAllPeers() }
                }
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
                Button("Add", action: addPeer)
                    .disabled(newPeer.trimmingCharacters(in: .whitespaces).isEmpty)
            }
            .controlSize(.small)
            if let incoming = service.lastIncoming {
                Text("Last sync started by another device: \(incoming.name), \(TimeLabels(timeZone: .current).time(incoming.date))")
                    .font(.system(size: 10.5))
                    .foregroundStyle(.tertiary)
                    .lineLimit(1)
            }
        }
        .padding(12)
        .frame(maxHeight: .infinity, alignment: .top)
        .card()
    }

    /// Whether other devices can be asked anything.
    private var canAsk: Bool {
        service.isEnabled && service.isReady && !service.passphrase.isEmpty
    }

    private var emptyNote: String {
        service.canListTailnet
            ? "No phone on your tailnet yet. Phones that run Tailscale show up here by themselves. "
                + "Add a computer by its name or its 100.x.y.z address."
            : "Tailscale didn't say which devices are on your tailnet. Add them by their name or their 100.x.y.z address."
    }

    private func addPeer() {
        service.addPeer(newPeer)
        newPeer = ""
    }

    // MARK: - Pieces

    /// A field for something secret, which is only readable when asked.
    private func secretField(
        _ prompt: String,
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
        .font(.system(size: 12, design: .monospaced))
        .autocorrectionDisabled()
        .onSubmit(onSubmit)
    }

    private func revealButton(_ isVisible: Binding<Bool>) -> some View {
        Button {
            isVisible.wrappedValue.toggle()
        } label: {
            Image(systemName: isVisible.wrappedValue ? "eye.slash" : "eye")
                .frame(width: 16)
        }
        .help(isVisible.wrappedValue ? "Hide" : "Show")
        .accessibilityLabel(isVisible.wrappedValue ? "Hide" : "Show")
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
        HStack(spacing: 9) {
            Circle()
                .fill(dotColor)
                .frame(width: 8, height: 8)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                Text(peer.name)
                    .font(.system(size: 12.5, weight: .semibold))
                    .lineLimit(1)
                    .truncationMode(.middle)
                Text(detail)
                    .font(.system(size: 10.5))
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .lineLimit(1)
            }
            .layoutPriority(1)
            Spacer(minLength: 6)
            Text(status.text)
                .font(.system(size: 10.5, weight: .medium))
                .foregroundStyle(status.color)
                .multilineTextAlignment(.trailing)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: 128, alignment: .trailing)
            Button("Test") {
                Task { await service.pingPeer(peer) }
            }
            .disabled(!canAsk || isBusy)
            .help("Checks that Skysplit answers there, and how fast")
            Button("Sync now") {
                Task { await service.sync(with: peer) }
            }
            .disabled(!canAsk || isBusy)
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
    }

    private var isBusy: Bool {
        let activity = service.activity[peer.id]
        return activity == .testing || activity == .syncing
    }

    private var dotColor: Color {
        switch peer.isOnline {
        case true?: return .green
        case false?: return Color.secondary.opacity(0.45)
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
            return ("Answers in \(milliseconds) ms", Theme.color(for: .high, scheme: colorScheme))
        case let .failed(reason)?:
            return (reason, .orange)
        case .synced?, nil:
            guard let date = service.lastSynced[peer.id] else { return ("Never synced", .secondary) }
            return ("Synced " + Self.ago(date, now: now), .secondary)
        }
    }

    /// "just now", "2 min ago", "3 days ago".
    static func ago(_ date: Date, now: Date) -> String {
        let seconds = now.timeIntervalSince(date)
        if seconds < 60 { return "just now" }
        if seconds < 3600 { return "\(Int(seconds / 60)) min ago" }
        if seconds < 86_400 { return "\(Int(seconds / 3600)) h ago" }
        let days = Int(seconds / 86_400)
        return days == 1 ? "yesterday" : "\(days) days ago"
    }
}

// MARK: - Window

/// Opens the window. A sheet would close with the popover, which goes away as soon as something else is clicked.
@MainActor
final class SyncWindowController {
    private let service: TailscaleSyncService
    private var window: NSWindow?

    init(service: TailscaleSyncService) {
        self.service = service
    }

    func show() {
        let window = window ?? makeWindow()
        self.window = window
        service.windowDidOpen()
        // A menu-bar app is never active by itself, and the window would open behind everything else.
        NSApp.activate(ignoringOtherApps: true)
        window.makeKeyAndOrderFront(nil)
    }

    private func makeWindow() -> NSWindow {
        let window = NSWindow(
            contentRect: NSRect(origin: .zero, size: TailscaleSyncView.size),
            styleMask: [.titled, .closable],
            backing: .buffered,
            defer: false
        )
        window.title = "Tailscale Sync"
        // The window is opened again and again: it must outlive its closing.
        window.isReleasedWhenClosed = false
        window.contentViewController = NSHostingController(rootView: TailscaleSyncView(service: service))
        window.setContentSize(TailscaleSyncView.size)
        window.center()
        return window
    }
}
