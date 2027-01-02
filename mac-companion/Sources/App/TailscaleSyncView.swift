// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import SwiftUI

/// Native macOS Settings-style window for Tailscale Sync: status & local API, security & API keys, and devices.
struct TailscaleSyncView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    static let size = CGSize(width: 488, height: 652)

    private enum FocusField: Hashable {
        case passphrase
        case aemetKey
        case newPeer
    }

    private struct FocusTrigger: Equatable {
        let requestID: Int
        let isReady: Bool
        let isPending: Bool
    }

    @ObservedObject var service: TailscaleSyncService

    @FocusState private var focusedField: FocusField?
    @State private var passphraseDraft = ""
    @State private var isPassphraseVisible = false
    @State private var isConfirmingNewPassphrase = false
    @State private var hasCopied = false
    @State private var hasCopiedHAEndpoint = false
    @State private var keyDraft = ""
    @State private var isKeyVisible = false
    @State private var newPeer = ""

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var hairline: Color {
        Theme.border(colorScheme, contrast: effectiveContrast)
    }

    private var hairlineHeight: CGFloat {
        effectiveContrast == .increased ? 1 : 0.5
    }

    private var promptColor: Color {
        if colorScheme == .dark {
            return Color.white.opacity(effectiveContrast == .increased ? 0.56 : 0.36)
        }
        return Color.black.opacity(effectiveContrast == .increased ? 0.54 : 0.36)
    }

    private var secondaryTint: Color {
        effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary
    }

    private var separatorTint: Color {
        effectiveContrast == .increased ? Color.primary.opacity(0.62) : Color.secondary.opacity(0.65)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            header
            statusAndLocalAPISection
            securityAndKeysSection
            devicesSection
        }
        .padding(14)
        .frame(minWidth: Self.size.width, minHeight: 590, maxHeight: .infinity, alignment: .top)
        // What is typed is only a draft until it is saved.
        .onReceive(service.$passphrase) { passphraseDraft = $0 }
        .onReceive(service.$aemetKey) { keyDraft = $0 }
        .task(id: FocusTrigger(
            requestID: service.aemetKeyFocusRequestID,
            isReady: service.isReady,
            isPending: service.pendingAEMETKeyFocus
        )) {
            guard service.pendingAEMETKeyFocus, service.isReady else { return }
            try? await Task.sleep(nanoseconds: 120_000_000)
            guard !Task.isCancelled else { return }
            focusedField = .aemetKey
            service.consumeAEMETKeyFocus()
        }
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
                Text("Cities, models, accuracy & keys across your tailnet")
                    .font(.system(size: 11.5))
                    .foregroundStyle(secondaryTint)
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            Toggle("Tailscale Sync", isOn: Binding(get: { service.isEnabled }, set: { service.setEnabled($0) }))
                .labelsHidden()
                .toggleStyle(InstrumentSwitchStyle(demoTarget: .syncEnableToggle))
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
                    HStack(spacing: 5) {
                        Text("This Mac")
                            .font(.system(size: 12, weight: .medium))
                        Text("·")
                            .foregroundStyle(separatorTint)
                            .accessibilityHidden(true)
                        if let address = service.localAddress {
                            let hostLabel = SyncDisplayFormat.hostPort(
                                address,
                                port: SyncCrypto.port,
                                includePort: service.listener != .off
                            )
                            Text(hostLabel)
                                .font(.system(size: 11.5, weight: .regular, design: .monospaced))
                                .foregroundStyle(secondaryTint)
                                .textSelection(.enabled)
                                .lineLimit(1)
                                .truncationMode(.middle)
                        } else {
                            HStack(spacing: 4) {
                                Image(systemName: "exclamationmark.triangle.fill")
                                    .font(.system(size: 10.5, weight: .semibold))
                                    .accessibilityHidden(true)
                                Text("Tailscale not connected")
                                    .font(.system(size: 11.5, weight: .medium))
                            }
                            .foregroundStyle(Theme.warning(colorScheme))
                        }
                        Spacer(minLength: 8)
                        listenerStatus
                    }
                    if let last = service.lastSyncDate {
                        TimelineView(.periodic(from: .now, by: 30)) { timeline in
                            Text("Last synced \(TailscaleSyncService.relativeAge(last, now: timeline.date))")
                                .font(.system(size: 10.5))
                                .monospacedDigit()
                                .foregroundStyle(secondaryTint)
                        }
                    }
                    if let failure = service.failure {
                        Text(failure)
                            .font(.system(size: 10.5))
                            .foregroundStyle(Theme.warning(colorScheme))
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.horizontal, Theme.cardPadding)
                .padding(.vertical, 7)

                Rectangle().fill(hairline).frame(height: hairlineHeight)

                // Row 2: Accuracy Mesh & Home Assistant Local API
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 5) {
                        Text("Home Assistant & Mesh")
                            .font(.system(size: 12, weight: .medium))
                        if let meshStatus = meshStatusText {
                            Text("·")
                                .foregroundStyle(separatorTint)
                                .accessibilityHidden(true)
                            Text(meshStatus)
                                .font(.system(size: 11.5))
                                .monospacedDigit()
                                .foregroundStyle(secondaryTint)
                        }
                        Spacer(minLength: 8)
                        homeAssistantStatus
                    }
                    if let endpoint = service.homeAssistantEndpointURL {
                        HStack(spacing: 8) {
                            Text(endpoint)
                                .font(.system(size: 11.5, design: .monospaced))
                                .foregroundStyle(secondaryTint)
                                .textSelection(.enabled)
                                .lineLimit(1)
                                .truncationMode(.middle)
                                .frame(maxWidth: .infinity, alignment: .leading)
                            Button(hasCopiedHAEndpoint ? "Copied" : "Copy") {
                                NSPasteboard.general.clearContents()
                                NSPasteboard.general.setString(endpoint, forType: .string)
                                hasCopiedHAEndpoint = true
                            }
                            .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 9))
                            .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .syncCopyEndpoint)
                            .help("Copy read-only local/tailnet JSON API URL (zero secrets)")
                        }
                    }
                    if service.isEnabled, !isHomeAssistantFailed, service.lastAccuracyMeshSync != nil {
                        TimelineView(.periodic(from: .now, by: 30)) { timeline in
                            Text(homeAssistantCaption(now: timeline.date))
                                .font(.system(size: 10.5))
                                .monospacedDigit()
                                .foregroundStyle(secondaryTint)
                                .lineLimit(1)
                        }
                    } else {
                        Text(homeAssistantCaption(now: Date()))
                            .font(.system(size: 10.5))
                            .foregroundStyle(isHomeAssistantFailed ? Theme.warning(colorScheme) : secondaryTint)
                            .lineLimit(2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.horizontal, Theme.cardPadding)
                .padding(.vertical, 7)
                .help("Read-only local/tailnet JSON API (zero secrets). Accepts GET requests from loopback, Tailscale, and private LAN only.")
            }
            .card(cornerRadius: Theme.cornerRadius)
        }
    }

    private var listenerStatus: some View {
        let (text, color): (String, Color) = {
            switch service.listener {
            case .off: return ("Off", secondaryTint)
            case .starting: return ("Starting…", secondaryTint)
            case .listening: return ("Listening", Theme.color(for: .high, scheme: colorScheme))
            case .failed: return ("Can't listen", Theme.warning(colorScheme))
            }
        }()
        return HStack(spacing: 5) {
            Circle().fill(color).frame(width: 6, height: 6).accessibilityHidden(true)
            Text(text).font(.system(size: 11, weight: .medium))
                .foregroundStyle(service.listener == .off ? secondaryTint : .primary)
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

    private var meshStatusText: String? {
        guard service.isEnabled, service.accuracyMeshCityCount > 0 else { return nil }
        return UnitFormatter.plural(service.accuracyMeshCityCount, "city", "cities")
    }

    private var homeAssistantStatus: some View {
        let (text, color): (String, Color) = {
            switch service.homeAssistantListener {
            case .off: return ("Off", secondaryTint)
            case .starting: return ("Starting…", secondaryTint)
            case .listening: return ("Port \(HomeAssistantAPI.defaultPort)", Theme.color(for: .high, scheme: colorScheme))
            case .failed: return ("API error", Theme.warning(colorScheme))
            }
        }()
        return HStack(spacing: 5) {
            Circle().fill(color).frame(width: 6, height: 6).accessibilityHidden(true)
            Text(text)
                .font(.system(size: 11, weight: .medium))
                .monospacedDigit()
                .foregroundStyle(service.homeAssistantListener == .off ? secondaryTint : .primary)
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

    private var isHomeAssistantFailed: Bool {
        if case .failed = service.homeAssistantListener { return true }
        return false
    }

    private func homeAssistantCaption(now: Date) -> String {
        if !service.isEnabled {
            return "Enable sync to merge accuracy and start the local API"
        }
        if case let .failed(reason) = service.homeAssistantListener {
            return reason
        }
        if let lastMesh = service.lastAccuracyMeshSync {
            let age = TailscaleSyncService.relativeAge(lastMesh, now: now)
            return "Accuracy merged \(age) · Read-only GET, no secrets"
        }
        return "Read-only GET, no secrets · Merges accuracy with peers"
    }

    // MARK: - Section 2: Security & API Keys

    private var securityAndKeysSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            SectionEyebrow("Security & API Keys")

            VStack(alignment: .leading, spacing: 0) {
                // Row 1: Passphrase
                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 5) {
                        Text("Passphrase")
                            .font(.system(size: 12, weight: .medium))
                        Text("·")
                            .foregroundStyle(separatorTint)
                            .accessibilityHidden(true)
                        Text("Optional")
                            .font(.system(size: 10.5))
                            .foregroundStyle(secondaryTint)
                    }
                    HStack(spacing: 6) {
                        secretField(
                            "Optional passphrase",
                            accessibilityLabel: "Sync passphrase",
                            targetName: "passphrase",
                            text: $passphraseDraft,
                            isVisible: $isPassphraseVisible,
                            focus: .passphrase,
                            demoTarget: .syncPassphraseField,
                            revealDemoTarget: .syncPassphraseReveal
                        ) {
                            service.setPassphrase(passphraseDraft)
                        }
                        if hasUnsavedPassphrase {
                            Button("Save") { service.setPassphrase(passphraseDraft) }
                                .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 9))
                                .keyboardShortcut(.defaultAction)
                                .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                        } else if !service.passphrase.isEmpty {
                            Button(hasCopied ? "Copied" : "Copy", action: copyPassphrase)
                                .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 9))
                                .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                                .help("Copies the passphrase, to paste it in Skysplit on another device")
                        }
                        Button("Generate") {
                            if service.passphrase.isEmpty {
                                service.generatePassphrase()
                            } else {
                                isConfirmingNewPassphrase = true
                            }
                        }
                        .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 9))
                        .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .syncGeneratePassphrase)
                        .help("Makes a passphrase that can't be guessed")
                    }
                    .disabled(!service.isReady)

                    Text(passphraseNote)
                        .font(.system(size: 10.5))
                        .foregroundStyle(secondaryTint)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.horizontal, Theme.cardPadding)
                .padding(.vertical, 7)
                .confirmationDialog(
                    "Replace the passphrase?", isPresented: $isConfirmingNewPassphrase
                ) {
                    Button("Replace") { service.generatePassphrase() }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("Devices that have the current one stop syncing with this Mac until you give them the new one.")
                }

                Rectangle().fill(hairline).frame(height: hairlineHeight)

                // Row 2: AEMET API Key
                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 6) {
                        Text("AEMET API key")
                            .font(.system(size: 12, weight: .medium))
                        Spacer(minLength: 6)
                        aemetKeyStatusText
                    }

                    HStack(spacing: 6) {
                        secretField(
                            "AEMET OpenData key (Spain 1 h model)",
                            accessibilityLabel: "AEMET API key",
                            targetName: "AEMET API key",
                            text: $keyDraft,
                            isVisible: $isKeyVisible,
                            focus: .aemetKey,
                            demoTarget: .syncAemetKeyField,
                            revealDemoTarget: .syncAemetKeyReveal
                        ) {
                            service.setAEMETKey(keyDraft)
                        }
                        if hasUnsavedAEMETKey {
                            Button("Save") { service.setAEMETKey(keyDraft) }
                                .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 9))
                                .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                        }
                        if !service.aemetKey.isEmpty {
                            Button("Clear") {
                                keyDraft = ""
                                service.setAEMETKey("")
                            }
                            .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 9))
                            .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .syncClearAemetKey)
                            .help("Remove the AEMET API key from this Mac")
                        }
                    }
                    .disabled(!service.isReady)
                }
                .padding(.horizontal, Theme.cardPadding)
                .padding(.vertical, 7)

                Rectangle().fill(hairline).frame(height: hairlineHeight)

                // Row 3: Key Sharing Toggle
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Share API keys across tailnet")
                            .font(.system(size: 12, weight: .medium))
                        Text(keysNote)
                            .font(.system(size: 10.5))
                            .foregroundStyle(secondaryTint)
                            .lineLimit(1)
                    }
                    Spacer(minLength: 8)
                    Toggle(
                        "Share API keys across tailnet",
                        isOn: Binding(get: { service.syncsAPIKeys }, set: { service.setSyncsAPIKeys($0) })
                    )
                    .labelsHidden()
                    .toggleStyle(InstrumentSwitchStyle(demoTarget: .syncAPIKeysToggle))
                    .accessibilityLabel("Share weather API keys across tailnet")
                    .accessibilityHint(keysNote)
                }
                .padding(.horizontal, Theme.cardPadding)
                .padding(.vertical, 7)
                .help("Shared only with verified Tailscale WireGuard peers (100.64/10, fd7a:115c:a1e0::/48) or passphrase-authenticated local peers.")
            }
            .card(cornerRadius: Theme.cornerRadius)
        }
    }

    private var hasUnsavedPassphrase: Bool {
        passphraseDraft.trimmingCharacters(in: .whitespacesAndNewlines) != service.passphrase
    }

    private var hasUnsavedAEMETKey: Bool {
        (SyncAPIKeys.cleaned(keyDraft) ?? "") != service.aemetKey
    }

    private var passphraseNote: String {
        if !service.isReady { return "Reading saved settings…" }
        if hasUnsavedPassphrase, passphraseDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return "Save to clear — remove it on other devices too"
        }
        return service.passphrase.isEmpty && !hasUnsavedPassphrase
            ? "Tailnet uses WireGuard · Set only for local Wi-Fi"
            : "Use the same passphrase on your other devices"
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
            HStack(spacing: 5) {
                Circle()
                    .fill(Theme.color(for: .high, scheme: colorScheme))
                    .frame(width: 6, height: 6)
                    .accessibilityHidden(true)
                Text(label)
                    .font(.system(size: 10.5))
                    .foregroundStyle(secondaryTint)
                    .lineLimit(1)
            }
            .accessibilityLabel("AEMET key status: \(label)")
        } else {
            Text("Not set")
                .font(.system(size: 10.5))
                .foregroundStyle(secondaryTint)
                .accessibilityLabel("AEMET key status: Not set")
        }
    }

    private var keysNote: String {
        if !service.syncsAPIKeys {
            return "Stored on this Mac only"
        }
        if !service.passphrase.isEmpty {
            return "Encrypted with your passphrase across peers"
        }
        if service.localAddress != nil {
            return "Shared over Tailscale WireGuard with verified peers"
        }
        return "Connect Tailscale or set a passphrase to share"
    }

    // MARK: - Section 3: Devices

    private var peerCountSummary: String? {
        let online = service.peers.filter { $0.isOnline != false }.count
        return SyncDisplayFormat.peerCountSummary(online: online, total: service.peers.count)
    }

    private var devicesSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                SectionEyebrow("Devices")
                if let summary = peerCountSummary {
                    Text("·")
                        .font(.system(size: 10.5))
                        .foregroundStyle(separatorTint)
                        .accessibilityHidden(true)
                    Text(summary)
                        .font(.system(size: 10.5, weight: .medium))
                        .monospacedDigit()
                        .foregroundStyle(secondaryTint)
                }
                if service.isSyncingAll { ProgressView().controlSize(.mini) }
                Spacer(minLength: 8)
                Button {
                    Task { await service.refreshPeers() }
                } label: {
                    Image(systemName: "arrow.clockwise")
                        .font(.system(size: 11, weight: .medium))
                        .frame(width: 12, height: 12)
                }
                .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 6))
                .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .syncRefreshPeers)
                .disabled(!canAsk)
                .help("Refresh tailnet devices")
                .accessibilityLabel("Refresh the devices")
                Button(service.isSyncingAll ? "Syncing…" : "Sync All") {
                    Task { await service.syncAllPeers() }
                }
                .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 9))
                .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .syncAllPeers)
                .disabled(!canAsk || service.isSyncingAll || service.peers.isEmpty)
            }

            VStack(alignment: .leading, spacing: 0) {
                if service.peers.isEmpty {
                    Text(emptyNote)
                        .font(.system(size: 11.5))
                        .foregroundStyle(secondaryTint)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 24)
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
                                    PeerRow(
                                        service: service,
                                        peer: peer,
                                        canAsk: canAsk,
                                        now: timeline.date,
                                        syncDemoTarget: peer.id == service.peers.first?.id ? .syncFirstPeer : nil
                                    )
                                }
                            }
                        }
                    }
                    .frame(maxHeight: 210)
                }

                Rectangle().fill(hairline).frame(height: hairlineHeight)

                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 6) {
                        inlineTextField(
                            "Add device by name or 100.x.y.z",
                            accessibilityLabel: "Add device by name or Tailscale IP address",
                            text: $newPeer,
                            focus: .newPeer,
                            demoTarget: .syncAddPeerField,
                            onSubmit: addPeer
                        )
                        Button("Add", action: addPeer)
                            .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 10))
                            .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .syncAddPeerButton)
                            .disabled(newPeer.trimmingCharacters(in: .whitespaces).isEmpty)
                    }

                    if let incoming = service.lastIncoming {
                        Text("Last incoming · \(incoming.name), \(service.localTimeLabels.time(incoming.date))")
                            .font(.system(size: 10.5))
                            .monospacedDigit()
                            .foregroundStyle(secondaryTint)
                            .lineLimit(1)
                    }
                }
                .padding(.horizontal, Theme.cardPadding)
                .padding(.vertical, 7)
            }
            .card(cornerRadius: Theme.cornerRadius)
        }
    }

    /// Whether other devices can be asked anything.
    private var canAsk: Bool {
        service.isEnabled && service.isReady
    }

    private var emptyNote: String {
        if !service.isEnabled {
            return "Turn on Tailscale Sync to discover devices on your tailnet"
        }
        return service.canListTailnet
            ? "No devices found yet. Tailnet peers appear automatically."
            : "Incoming peers are remembered automatically, or add one below"
    }

    private func addPeer() {
        service.addPeer(newPeer)
        newPeer = ""
    }

    // MARK: - Pieces

    /// Clean inline text input matching Skysplit's hairline control grammar without extra chrome.
    private func inlineTextField(
        _ prompt: String,
        accessibilityLabel: String,
        text: Binding<String>,
        focus: FocusField,
        demoTarget: FocusDemoTarget? = nil,
        onSubmit: @escaping () -> Void
    ) -> some View {
        let isFocused = focusedField == focus
        return ZStack(alignment: .leading) {
            if text.wrappedValue.isEmpty {
                Text(prompt)
                    .font(.system(size: 11.5))
                    .foregroundStyle(promptColor)
                    .lineLimit(1)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
            TextField("", text: text)
                .textFieldStyle(.plain)
                .font(.system(size: 11.5))
                .focused($focusedField, equals: focus)
                .suppressSystemFocusEffect()
                .onSubmit(onSubmit)
                .accessibilityLabel(accessibilityLabel)
        }
            .padding(.horizontal, 8)
            .frame(height: 24)
            .background(
                RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                    .fill(Theme.innerWash(colorScheme))
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                    .strokeBorder(hairline, lineWidth: hairlineHeight)
            )
            .keyboardFocusRing(
                cornerRadius: Theme.controlRadius,
                isFocusedOverride: isFocused,
                demoTarget: demoTarget
            )
    }

    /// Secret input with an inline borderless visibility toggle (no extra boxed chrome).
    private func secretField(
        _ prompt: String,
        accessibilityLabel: String,
        targetName: String,
        text: Binding<String>,
        isVisible: Binding<Bool>,
        focus: FocusField,
        demoTarget: FocusDemoTarget? = nil,
        revealDemoTarget: FocusDemoTarget? = nil,
        onSubmit: @escaping () -> Void
    ) -> some View {
        let isFocused = focusedField == focus
        return HStack(spacing: 6) {
            ZStack(alignment: .leading) {
                if text.wrappedValue.isEmpty {
                    Text(prompt)
                        .font(.system(size: 11.5))
                        .foregroundStyle(promptColor)
                        .lineLimit(1)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
                Group {
                    if isVisible.wrappedValue {
                        TextField("", text: text)
                    } else {
                        SecureField("", text: text)
                    }
                }
                .textFieldStyle(.plain)
                .font(.system(size: 11.5, design: isVisible.wrappedValue && !text.wrappedValue.isEmpty ? .monospaced : .default))
                .autocorrectionDisabled()
                .focused($focusedField, equals: focus)
                .suppressSystemFocusEffect()
                .onSubmit(onSubmit)
                .accessibilityLabel(accessibilityLabel)
            }

            if !text.wrappedValue.isEmpty {
                Button {
                    isVisible.wrappedValue.toggle()
                } label: {
                    Image(systemName: isVisible.wrappedValue ? "eye.slash" : "eye")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(secondaryTint)
                        .frame(width: 20, height: 18)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .keyboardFocusRing(cornerRadius: 4, demoTarget: revealDemoTarget)
                .help(isVisible.wrappedValue ? "Hide \(targetName)" : "Show \(targetName)")
                .accessibilityLabel(isVisible.wrappedValue ? "Hide \(targetName)" : "Show \(targetName)")
            }
        }
        .padding(.leading, 8)
        .padding(.trailing, text.wrappedValue.isEmpty ? 8 : 4)
        .frame(height: 24)
        .background(
            RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                .fill(Theme.innerWash(colorScheme))
        )
        .overlay(
            RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                .strokeBorder(hairline, lineWidth: hairlineHeight)
        )
        .keyboardFocusRing(
            cornerRadius: Theme.controlRadius,
            isFocusedOverride: isFocused,
            demoTarget: demoTarget
        )
    }
}

// MARK: - A device

private struct PeerRow: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @ObservedObject var service: TailscaleSyncService
    let peer: SyncPeer
    let canAsk: Bool
    let now: Date
    var syncDemoTarget: FocusDemoTarget? = nil

    @State private var isHovered = false
    @FocusState private var isPingFocused: Bool
    @AccessibilityFocusState private var isPingA11yFocused: Bool

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var secondaryTint: Color {
        effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary
    }

    var body: some View {
        let isOffline = peer.isOnline == false
        HStack(spacing: 8) {
            Circle()
                .fill(dotColor)
                .frame(width: 6, height: 6)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                Text(peer.name)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(isOffline ? (effectiveContrast == .increased ? Color.primary.opacity(0.76) : secondaryTint) : .primary)
                    .lineLimit(1)
                    .truncationMode(.middle)
                Text(detail)
                    .font(.system(size: 10.5))
                    .foregroundStyle(secondaryTint)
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
                .truncationMode(.tail)
                .layoutPriority(1)

            Button {
                Task { await service.pingPeer(peer) }
            } label: {
                Image(systemName: "waveform.path.ecg")
                    .font(.system(size: 10.5))
                    .foregroundStyle(secondaryTint)
                    .frame(width: 18, height: 18)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .focused($isPingFocused)
            .accessibilityFocused($isPingA11yFocused)
            .keyboardFocusRing(cornerRadius: 4)
            .opacity(isHovered || isPingFocused || isPingA11yFocused ? 1 : 0)
            .disabled(!canAsk || isBusy)
            .help("Test connection latency")
            .accessibilityLabel("Test connection to \(peer.name)")

            Button("Sync") {
                Task { await service.sync(with: peer) }
            }
            .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 9))
            .fixedSize()
            .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: syncDemoTarget)
            .disabled(!canAsk || isBusy)
            .opacity(isOffline ? (effectiveContrast == .increased ? 0.86 : 0.78) : 1)
            .accessibilityLabel("Sync now with \(peer.name)")

            if peer.manualEntry != nil {
                Button {
                    service.removePeer(peer)
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.68) : Color.secondary.opacity(0.75))
                        .frame(width: 18, height: 18)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .keyboardFocusRing(isCapsule: true)
                .help("Remove from the list")
                .accessibilityLabel("Remove \(peer.name)")
            }
        }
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
        case false?: return Color.secondary.opacity(effectiveContrast == .increased ? 0.72 : 0.42)
        case nil: return Color.secondary.opacity(0.8)
        }
    }

    /// "100.88.14.2 · Android"
    private var detail: String {
        SyncDisplayFormat.peerDetail(peer)
    }

    private var status: (text: String, color: Color) {
        switch service.activity[peer.id] {
        case .testing?:
            return ("Testing…", secondaryTint)
        case .syncing?:
            return ("Syncing…", secondaryTint)
        case let .reachable(milliseconds)?:
            if let date = service.lastSynced[peer.id] {
                return ("\(milliseconds) ms · \(TailscaleSyncService.relativeAge(date, now: now))", Theme.color(for: .high, scheme: colorScheme))
            }
            return ("\(milliseconds) ms", Theme.color(for: .high, scheme: colorScheme))
        case let .failed(reason)?:
            return (reason, Theme.warning(colorScheme))
        case .synced?, nil:
            guard let date = service.lastSynced[peer.id] else { return ("Never synced", secondaryTint) }
            return ("Synced " + TailscaleSyncService.relativeAge(date, now: now), secondaryTint)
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
