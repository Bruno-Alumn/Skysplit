// SPDX-License-Identifier: LGPL-3.0-only
import Combine
import Foundation
import Network
import Security
import UIKit

/// Native iOS Keychain storage implementing `SyncSecretStore` for Tailscale Sync passphrase & API keys.
final class IOSKeychainSecretStore: SyncSecretStore, @unchecked Sendable {
    private let service = "io.github.brunoalumn.skysplit.ios.sync"
    private let lock = NSLock()

    func secret(for account: String) -> String? {
        lock.lock()
        defer { lock.unlock() }
        let query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: account,
            kSecReturnData: true,
            kSecMatchLimit: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        guard status == errSecSuccess, let data = item as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    @discardableResult
    func setSecret(_ value: String?, for account: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        let baseQuery: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: account,
        ]
        guard let value, !value.isEmpty else {
            let status = SecItemDelete(baseQuery as CFDictionary)
            return status == errSecSuccess || status == errSecItemNotFound
        }
        let data = Data(value.utf8)
        let updateStatus = SecItemUpdate(baseQuery as CFDictionary, [kSecValueData: data] as CFDictionary)
        if updateStatus == errSecSuccess { return true }
        if updateStatus == errSecItemNotFound {
            var addQuery = baseQuery
            addQuery[kSecValueData] = data
            addQuery[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            return SecItemAdd(addQuery as CFDictionary, nil) == errSecSuccess
        }
        return false
    }
}

/// Encrypted Tailscale & Local-Network sync service for iOS & iPadOS (default ON),
/// wire-compatible with Skysplit for Android and macOS via shared `SyncListener`, `SyncClient`, and `SyncCrypto`.
@MainActor
final class IOSTailscaleSyncService: ObservableObject {
    enum ListenerStatus: Equatable {
        case off
        case starting
        case listening
        case failed(String)
    }

    enum PeerActivity: Equatable {
        case testing
        case syncing
        case reachable(milliseconds: Int)
        case synced(Date)
        case failed(String)
    }

    @Published private(set) var isEnabled: Bool
    @Published private(set) var passphrase = ""
    @Published private(set) var syncsAPIKeys: Bool
    @Published private(set) var aemetKey = ""
    @Published private(set) var localAddress: String?
    @Published private(set) var listener = ListenerStatus.off
    @Published private(set) var peers: [SyncPeer] = []
    @Published private(set) var activity: [String: PeerActivity] = [:]
    @Published private(set) var lastSynced: [String: Date]
    @Published private(set) var isSyncingAll = false
    @Published private(set) var failure: String?

    let deviceName: String

    private let store: IOSWeatherStore
    private let preferences: Preferences
    private let secrets: SyncSecretStore
    private let isLive: Bool

    private var record: SyncRecord
    private var apiKeys: [String: String] = [:]
    private var session: SyncSession?
    private let syncListener = SyncListener()
    private var browser: NWBrowser?
    private var services: [(name: String, domain: String)] = []
    private var observation: AnyCancellable?
    private var isApplyingRemoteSync = false
    private var inFlightPeerIDs: Set<String> = []
    private var syncAllTask: Task<Void, Never>?

    init(
        store: IOSWeatherStore,
        preferences: Preferences = Preferences(),
        secrets: SyncSecretStore? = nil,
        isLive: Bool = true
    ) {
        self.store = store
        self.preferences = preferences
        self.secrets = secrets ?? (isLive ? IOSKeychainSecretStore() : MemorySecretStore())
        self.isLive = isLive
        self.deviceName = UIDevice.current.name
        self.isEnabled = preferences.isSyncEnabled
        self.syncsAPIKeys = preferences.syncsAPIKeys
        self.record = preferences.syncRecord
        self.lastSynced = preferences.syncLastSynced
    }

    deinit {
        observation?.cancel()
        syncAllTask?.cancel()
        browser?.cancel()
        syncListener.stop()
    }

    func start() {
        if !isLive {
            loadDemoPeers()
            return
        }
        loadSecrets()
        localAddress = TailscaleNetwork.localTailscaleIP()
        rebuildPeerList()
        observation = store.objectWillChange
            .debounce(for: .seconds(1.5), scheduler: RunLoop.main)
            .sink { [weak self] _ in
                self?.handleStoreChange()
            }
        if isEnabled {
            activate()
        }
    }

    func setEnabled(_ enabled: Bool) {
        guard enabled != isEnabled else { return }
        isEnabled = enabled
        preferences.isSyncEnabled = enabled
        guard isLive else {
            listener = enabled ? .listening : .off
            return
        }
        if enabled {
            activate()
        } else {
            deactivate()
        }
    }

    func setSyncsAPIKeys(_ enabled: Bool) {
        guard enabled != syncsAPIKeys else { return }
        syncsAPIKeys = enabled
        preferences.syncsAPIKeys = enabled
    }

    func savePassphrase(_ next: String) {
        let trimmed = next.trimmingCharacters(in: .whitespacesAndNewlines)
        passphrase = trimmed
        guard isLive else { return }
        if !secrets.setSecret(trimmed.isEmpty ? nil : trimmed, for: SyncSecretAccount.passphrase) {
            failure = "Could not save passphrase to Keychain."
            return
        }
        failure = nil
        if isEnabled {
            rebuildSession()
        }
    }

    func generatePassphrase() {
        savePassphrase(SyncCrypto.generatePassphrase())
    }

    func saveAEMETKey(_ next: String) {
        let trimmed = next.trimmingCharacters(in: .whitespacesAndNewlines)
        aemetKey = trimmed
        if trimmed.isEmpty {
            apiKeys.removeValue(forKey: SyncAPIKeys.aemet)
        } else {
            apiKeys[SyncAPIKeys.aemet] = trimmed
        }
        store.updateAEMETKey(trimmed.isEmpty ? nil : trimmed)
        guard isLive else { return }
        if !secrets.saveAPIKeys(apiKeys) {
            failure = "Could not save AEMET API key to Keychain."
            return
        }
        failure = nil
        record.apiKeysUpdatedAt = SyncReconciler.stamp(SyncCrypto.milliseconds(), after: record.apiKeysUpdatedAt)
        preferences.syncRecord = record
    }

    func addManualPeer(_ rawHost: String) {
        let normalized = SyncPeerList.normalized(rawHost)
        guard !normalized.isEmpty else { return }
        var manual = preferences.syncManualPeers
        if !manual.contains(normalized) {
            manual.append(normalized)
            preferences.syncManualPeers = Array(manual.prefix(SyncPeerList.maxManualPeers))
            rebuildPeerList()
        }
    }

    func removeManualPeer(_ entry: String) {
        var manual = preferences.syncManualPeers
        manual.removeAll { $0 == entry }
        preferences.syncManualPeers = manual
        rebuildPeerList()
    }

    func beginDiscovery() {
        guard isLive, isEnabled else { return }
        localAddress = TailscaleNetwork.localTailscaleIP()
        startBrowser()
    }

    func endDiscovery() {
        guard isLive else { return }
        stopBrowser()
    }

    func syncAll() {
        guard isEnabled, !peers.isEmpty else { return }
        if !isLive {
            let now = Date()
            for peer in peers {
                lastSynced[peer.id] = now
                activity[peer.id] = .synced(now)
            }
            return
        }
        syncAllTask?.cancel()
        isSyncingAll = true
        syncAllTask = Task { [weak self] in
            guard let self else { return }
            for peer in self.peers {
                guard !Task.isCancelled else { break }
                await self.sync(peer)
            }
            self.isSyncingAll = false
        }
    }

    func sync(_ peer: SyncPeer) async {
        guard isEnabled else { return }
        if !isLive {
            let now = Date()
            lastSynced[peer.id] = now
            activity[peer.id] = .synced(now)
            return
        }
        guard !inFlightPeerIDs.contains(peer.id), let session else { return }
        inFlightPeerIDs.insert(peer.id)
        defer { inFlightPeerIDs.remove(peer.id) }
        activity[peer.id] = .syncing

        let endpoint = endpointFor(peer)
        let nowMs = SyncCrypto.milliseconds()
        _ = SyncReconciler.healPoisonedTimestamps(in: &record, now: nowMs)
        let includeKeysByPassphrase = syncsAPIKeys && !passphrase.isEmpty
        let allowsAPIKeys = syncsAPIKeys
        let localSnapshot = store.syncSettings
        let currentKeys = apiKeys

        final class ExchangeState: @unchecked Sendable {
            private let lock = NSLock()
            var record: SyncRecord
            var envelope: SyncEnvelope?
            init(record: SyncRecord) { self.record = record }
            func withLock<T>(_ body: (ExchangeState) throws -> T) rethrows -> T {
                lock.lock()
                defer { lock.unlock() }
                return try body(self)
            }
        }
        let state = ExchangeState(record: record)

        do {
            let response = try await SyncClient.exchangeWithVerifiedPeer(with: endpoint) { connectedHost in
                let allowKeys = includeKeysByPassphrase
                    || (allowsAPIKeys && connectedHost.map(TailscaleNetwork.isTailscaleAddress) == true)
                return try state.withLock { box in
                    let outgoing = SyncReconciler.outgoing(
                        record: &box.record,
                        local: localSnapshot,
                        apiKeys: allowKeys ? currentKeys : nil,
                        now: nowMs
                    )
                    let req = try session.request(type: SyncEnvelope.exchange, bundle: outgoing, now: nowMs)
                    box.envelope = req.envelope
                    return req.frame
                }
            }
            let (updatedRecord, requestEnvelope) = state.withLock { ($0.record, $0.envelope) }
            record = updatedRecord
            guard let requestEnvelope else {
                activity[peer.id] = .failed("No reply")
                return
            }
            let reply = try session.reply(response.reply, to: requestEnvelope, now: SyncCrypto.milliseconds())
            if let remoteBundle = reply.bundle {
                applyMergedBundle(remoteBundle, remoteHost: response.connectedHost)
            }
            let finishedAt = Date()
            lastSynced[peer.id] = finishedAt
            preferences.syncLastSynced = lastSynced
            activity[peer.id] = .synced(finishedAt)
        } catch let err as SyncTransportError {
            activity[peer.id] = .failed(transportMessage(err))
        } catch let err as SyncCryptoError {
            activity[peer.id] = .failed(cryptoMessage(err))
        } catch {
            activity[peer.id] = .failed("Could not reach peer")
        }
    }

    // MARK: - Internals

    private func loadSecrets() {
        passphrase = secrets.secret(for: SyncSecretAccount.passphrase) ?? ""
        apiKeys = secrets.apiKeys
        aemetKey = apiKeys[SyncAPIKeys.aemet] ?? ""
        if !aemetKey.isEmpty {
            store.updateAEMETKey(aemetKey)
        }
    }

    private func activate() {
        rebuildSession()
        startListener()
        startBrowser()
    }

    private func deactivate() {
        stopBrowser()
        syncListener.stop { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.listener = .off
            }
        }
        session = nil
        listener = .off
    }

    private func rebuildSession() {
        do {
            session = try SyncSession(passphrase: passphrase, deviceName: deviceName)
            failure = nil
        } catch {
            failure = "Could not derive encryption key."
        }
    }

    private func startListener() {
        listener = .starting
        syncListener.start(
            port: SyncCrypto.port,
            serviceName: deviceName,
            onState: { [weak self] state in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    switch state {
                    case .ready:
                        self.listener = .listening
                    case let .failed(message):
                        self.listener = .failed(message)
                    case .stopped:
                        self.listener = .off
                    }
                }
            },
            handler: { [weak self] frame, remoteHost in
                guard let self else { return nil }
                return await self.handleIncomingFrame(frame, remoteHost: remoteHost)
            }
        )
    }

    private func handleIncomingFrame(_ frame: String, remoteHost: String?) async -> String? {
        guard var currentSession = session else { return nil }
        let nowMs = SyncCrypto.milliseconds()
        let reply = currentSession.answer(frame, now: nowMs) { remoteBundle, _ in
            let allowKeys = syncsAPIKeys && (!passphrase.isEmpty || remoteHost.map(TailscaleNetwork.isTailscaleAddress) == true)
            _ = SyncReconciler.healPoisonedTimestamps(in: &record, now: nowMs)
            let localBundle = SyncReconciler.outgoing(
                record: &record,
                local: store.syncSettings,
                apiKeys: allowKeys ? apiKeys : nil,
                now: nowMs
            )
            let safeRemote = allowKeys ? remoteBundle : remoteBundle.withoutAPIKeys()
            let merged = SyncBundle.merge(local: localBundle, remote: safeRemote, now: nowMs)
            applyMergedBundle(merged, remoteHost: remoteHost)
            return allowKeys ? merged : merged.withoutAPIKeys()
        }
        session = currentSession
        return reply
    }

    private func applyMergedBundle(_ merged: SyncBundle, remoteHost: String?) {
        let allowKeys = syncsAPIKeys && (!passphrase.isEmpty || remoteHost.map(TailscaleNetwork.isTailscaleAddress) == true)
        let safeBundle = allowKeys ? merged : merged.withoutAPIKeys()
        let outcome = SyncReconciler.incorporate(
            safeBundle,
            record: &record,
            local: store.syncSettings,
            existingAPIKeys: apiKeys
        )
        preferences.syncRecord = record

        isApplyingRemoteSync = true
        store.applySyncedSettings(outcome.settings)
        isApplyingRemoteSync = false

        if let newKeys = outcome.apiKeys {
            apiKeys = newKeys
            aemetKey = newKeys[SyncAPIKeys.aemet] ?? ""
            _ = secrets.saveAPIKeys(newKeys)
            store.updateAEMETKey(aemetKey.isEmpty ? nil : aemetKey)
        }
    }

    private func handleStoreChange() {
        guard isLive, isEnabled, !isApplyingRemoteSync else { return }
        if SyncReconciler.hasLocalChanges(store.syncSettings, since: record) {
            syncAll()
        }
    }

    private func startBrowser() {
        guard browser == nil else { return }
        let params = NWParameters()
        params.includePeerToPeer = false
        let nextBrowser = NWBrowser(for: .bonjour(type: SyncCrypto.bonjourType, domain: nil), using: params)
        nextBrowser.browseResultsChangedHandler = { [weak self] results, _ in
            let discovered: [(name: String, domain: String)] = results.compactMap { result in
                if case let .service(name: name, type: _, domain: domain, interface: _) = result.endpoint {
                    return (name, domain)
                }
                return nil
            }
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.services = discovered
                self.rebuildPeerList()
            }
        }
        nextBrowser.start(queue: DispatchQueue(label: "io.github.brunoalumn.skysplit.ios.bonjour"))
        browser = nextBrowser
    }

    private func stopBrowser() {
        browser?.cancel()
        browser = nil
    }

    private func rebuildPeerList() {
        peers = SyncPeerList.assemble(
            tailscale: [],
            bonjour: services,
            manual: preferences.syncManualPeers,
            ownServiceName: deviceName
        )
    }

    private func endpointFor(_ peer: SyncPeer) -> NWEndpoint {
        switch peer.route {
        case let .host(host):
            return .hostPort(host: NWEndpoint.Host(host), port: NWEndpoint.Port(rawValue: SyncCrypto.port) ?? .any)
        case let .bonjour(name, domain):
            return .service(name: name, type: SyncCrypto.bonjourType, domain: domain, interface: nil)
        }
    }

    private func transportMessage(_ error: SyncTransportError) -> String {
        switch error {
        case .timedOut: return "Timed out"
        case .unreachable: return "Unreachable"
        case .noReply: return "Wrong passphrase or clock skew"
        case .frameTooLarge: return "Payload too large"
        }
    }

    private func cryptoMessage(_ error: SyncCryptoError) -> String {
        switch error {
        case .authenticationFailed: return "Passphrase mismatch"
        case .clockSkew: return "Clock skew > 15m"
        case .unsupportedVersion: return "Update Skysplit"
        default: return "Sync error"
        }
    }

    private func loadDemoPeers() {
        isEnabled = true
        listener = .listening
        localAddress = "100.84.22.14"
        aemetKey = "demo-aemet-key"
        let now = Date()
        peers = [
            SyncPeer(id: "ts:100.84.22.3", name: "MacBook Pro", route: .host("100.84.22.3"), origin: .tailscale, os: "macOS", isOnline: true, manualEntry: "100.84.22.3"),
            SyncPeer(id: "ts:100.84.22.9", name: "Pixel 9 Pro", route: .host("100.84.22.9"), origin: .tailscale, os: "Android", isOnline: true, manualEntry: "100.84.22.9"),
        ]
        lastSynced = [
            "ts:100.84.22.3": now.addingTimeInterval(-180),
            "ts:100.84.22.9": now.addingTimeInterval(-420),
        ]
    }
}
