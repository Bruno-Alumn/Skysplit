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
    @Published private(set) var homeAssistantListener = ListenerStatus.off
    @Published private(set) var lastAccuracyMeshSync: Date?
    @Published private(set) var accuracyMeshCityCount = 0
    @Published private(set) var peers: [SyncPeer] = []
    @Published private(set) var activity: [String: PeerActivity] = [:]
    @Published private(set) var lastSynced: [String: Date]
    @Published private(set) var isSyncingAll = false
    @Published private(set) var failure: String?

    let deviceName: String

    /// Copyable Home Assistant local/tailnet endpoint (`http://<tailscale-ip>:47836`), or loopback when offline.
    var homeAssistantEndpointURL: String? {
        guard isEnabled else { return nil }
        if let address = localAddress, !address.isEmpty {
            let formattedHost = address.contains(":") ? "[\(address)]" : address
            return "http://\(formattedHost):\(HomeAssistantAPI.defaultPort)"
        }
        return "http://127.0.0.1:\(HomeAssistantAPI.defaultPort)"
    }

    private let store: IOSWeatherStore
    private let preferences: Preferences
    private let secrets: SyncSecretStore
    private let isLive: Bool

    private var record: SyncRecord
    private var apiKeys: [String: String] = [:]
    private var session: SyncSession?
    private let syncListener = SyncListener()
    private let homeAssistantServer = HomeAssistantServer()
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
        self.store.setAccuracyMeshEnabled(isEnabled)
    }

    deinit {
        observation?.cancel()
        syncAllTask?.cancel()
        browser?.cancel()
        syncListener.stop()
        homeAssistantServer.stop()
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
        store.setAccuracyMeshEnabled(enabled)
        guard isLive else {
            listener = enabled ? .listening : .off
            homeAssistantListener = enabled ? .listening : .off
            return
        }
        if enabled {
            activate()
        } else {
            deactivate()
        }
    }

    func handleSceneActive() {
        guard isLive else { return }
        localAddress = TailscaleNetwork.localTailscaleIP()
        guard isEnabled else { return }
        if session == nil {
            rebuildSession()
        }
        startListener()
        startHomeAssistantServer()
    }

    func handleSceneBackground() {
        guard isLive else { return }
        stopBrowser()
        syncListener.stop { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.listener = .off
            }
        }
        listener = .off
        homeAssistantServer.stop { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.homeAssistantListener = .off
            }
        }
        homeAssistantListener = .off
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
        let bundleWithKeys = await outgoingBundleWithAccuracy(now: nowMs, withKeys: syncsAPIKeys)
        let bundleWithoutKeys = bundleWithKeys.withoutAPIKeys()
        let requestEnvelope = SyncEnvelope(
            ts: nowMs,
            from: deviceName,
            type: SyncEnvelope.exchange,
            bundle: nil
        )
        let isKeysEnabled = syncsAPIKeys
        let hasPassphrase = !passphrase.isEmpty

        do {
            let response = try await SyncClient.exchangeWithVerifiedPeer(with: endpoint) { connectedHost in
                let isTailscaleUp = TailscaleNetwork.localTailscaleIP() != nil
                let allowKeysForSocket = Self.allowsAPIKeys(
                    isOn: isKeysEnabled,
                    hasPassphrase: hasPassphrase,
                    host: connectedHost,
                    isTailscaleUp: isTailscaleUp
                )
                var envelope = requestEnvelope
                envelope.bundle = allowKeysForSocket ? bundleWithKeys : bundleWithoutKeys
                return try session.seal(envelope)
            }
            let receivedMs = SyncCrypto.milliseconds()
            let reply = try session.reply(response.reply, to: requestEnvelope, now: receivedMs)
            guard isEnabled else { return }
            let acceptKeys = allowsKeys(forVerifiedPeerIP: response.connectedHost)
            let peerLabel = reply.from.isEmpty ? peer.name : reply.from
            _ = await take(
                reply.bundle ?? SyncBundle(),
                now: receivedMs,
                withKeys: acceptKeys,
                peerLabel: peerLabel
            )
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
        store.setAccuracyMeshEnabled(true)
        localAddress = TailscaleNetwork.localTailscaleIP()
        rebuildSession()
        startListener()
        startHomeAssistantServer()
        startBrowser()
    }

    private func deactivate() {
        stopBrowser()
        syncListener.stop { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.listener = .off
            }
        }
        homeAssistantServer.stop { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.homeAssistantListener = .off
            }
        }
        session = nil
        listener = .off
        homeAssistantListener = .off
        store.setAccuracyMeshEnabled(false)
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
        guard isEnabled, isLive, session != nil else { return }
        listener = .starting
        syncListener.start(
            port: SyncCrypto.port,
            serviceName: deviceName,
            onState: { [weak self] state in
                Task { @MainActor [weak self] in
                    guard let self, self.isEnabled else { return }
                    switch state {
                    case .ready:
                        self.listener = .listening
                    case let .failed(message):
                        self.listener = .failed(NetworkSecurity.redactSecrets(message, knownSecrets: [self.passphrase, self.aemetKey]))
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

    private func startHomeAssistantServer() {
        guard isEnabled, isLive else { return }
        homeAssistantListener = .starting
        homeAssistantServer.start(
            port: HomeAssistantAPI.defaultPort,
            onState: { [weak self] state in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    guard self.isEnabled else {
                        self.homeAssistantListener = .off
                        return
                    }
                    switch state {
                    case .ready:
                        self.homeAssistantListener = .listening
                    case let .failed(message):
                        self.homeAssistantListener = .failed(NetworkSecurity.redactSecrets(message, knownSecrets: [self.passphrase, self.aemetKey]))
                    case .stopped:
                        self.homeAssistantListener = .off
                    }
                }
            },
            provider: { [weak self] in
                guard let self else { return HomeAssistantSnapshot(platform: "ios") }
                return await self.buildHomeAssistantSnapshot()
            }
        )
    }

    private func buildHomeAssistantSnapshot() async -> HomeAssistantSnapshot {
        let onlinePeers = peers.filter { $0.isOnline != false }.count
        return await store.homeAssistantSnapshot(
            deviceName: deviceName,
            peerCount: onlinePeers,
            meshActive: isEnabled && listener == .listening
        )
    }

    private nonisolated static func allowsAPIKeys(
        isOn: Bool,
        hasPassphrase: Bool,
        host: String?,
        isTailscaleUp: Bool
    ) -> Bool {
        guard isOn else { return false }
        if hasPassphrase { return true }
        guard isTailscaleUp, let host else { return false }
        return TailscaleNetwork.isTailscaleIP(host)
    }

    private func allowsKeys(forVerifiedPeerIP verifiedPeerIP: String?) -> Bool {
        let currentLocal = TailscaleNetwork.localTailscaleIP()
        if localAddress != currentLocal {
            localAddress = currentLocal
        }
        return Self.allowsAPIKeys(
            isOn: syncsAPIKeys,
            hasPassphrase: !passphrase.isEmpty,
            host: verifiedPeerIP,
            isTailscaleUp: currentLocal != nil
        )
    }

    private func outgoingBundleWithAccuracy(now: Int64, withKeys: Bool) async -> SyncBundle {
        _ = SyncReconciler.healPoisonedTimestamps(in: &record, now: now)
        var bundle = SyncReconciler.outgoing(
            record: &record,
            local: store.syncSettings,
            apiKeys: withKeys ? apiKeys : nil,
            now: now
        )
        preferences.syncRecord = record
        let nowDate = Date(timeIntervalSince1970: Double(now) / 1000.0)
        bundle.accuracy = await store.exportSyncAccuracy(now: nowDate)
        return bundle
    }

    private func handleIncomingFrame(_ frame: String, remoteHost: String?) async -> String? {
        guard isEnabled, var currentSession = session else { return nil }
        let nowMs = SyncCrypto.milliseconds()
        guard let request = try? currentSession.receive(frame, now: nowMs) else { return nil }
        // Persist replay-guard admission immediately across await suspension.
        session = currentSession

        let replyEnvelope: SyncEnvelope
        switch request.type {
        case SyncEnvelope.ping:
            replyEnvelope = SyncEnvelope(
                id: SyncEnvelope.replyPrefix + request.id,
                ts: nowMs,
                from: deviceName,
                type: SyncEnvelope.pong
            )
        case SyncEnvelope.exchange:
            let allowKeys = allowsKeys(forVerifiedPeerIP: remoteHost)
            let label = request.from.isEmpty ? (remoteHost ?? "Tailscale peer") : request.from
            let outcome = await take(
                request.bundle ?? SyncBundle(),
                now: nowMs,
                withKeys: allowKeys,
                peerLabel: label
            )
            guard isEnabled else { return nil }
            replyEnvelope = SyncEnvelope(
                id: SyncEnvelope.replyPrefix + request.id,
                ts: SyncCrypto.milliseconds(),
                from: deviceName,
                type: SyncEnvelope.acknowledgement,
                bundle: allowKeys ? outcome.bundle : outcome.bundle.withoutAPIKeys()
            )
        default:
            return nil
        }

        return try? currentSession.seal(replyEnvelope)
    }

    private func take(
        _ remote: SyncBundle,
        now: Int64,
        withKeys: Bool,
        peerLabel: String?
    ) async -> (bundle: SyncBundle, accuracyChanged: Bool) {
        let localBundle = await outgoingBundleWithAccuracy(now: now, withKeys: withKeys)
        let safeRemote = withKeys ? remote : remote.withoutAPIKeys()
        let merged = SyncBundle.merge(local: localBundle, remote: safeRemote, now: now)

        let outcome = SyncReconciler.incorporate(
            merged,
            record: &record,
            local: store.syncSettings,
            existingAPIKeys: apiKeys
        )
        isApplyingRemoteSync = true
        store.applySyncedSettings(outcome.settings)
        isApplyingRemoteSync = false
        SyncReconciler.adopt(store.syncSettings, in: &record)
        preferences.syncRecord = record

        if let newKeys = outcome.apiKeys {
            apiKeys = newKeys
            aemetKey = newKeys[SyncAPIKeys.aemet] ?? ""
            _ = secrets.saveAPIKeys(newKeys)
            store.updateAEMETKey(aemetKey.isEmpty ? nil : aemetKey)
        }

        var accuracyChanged = false
        if let mergedAccuracy = merged.accuracy, !mergedAccuracy.isEmpty {
            let nowDate = Date(timeIntervalSince1970: Double(now) / 1000.0)
            accuracyChanged = await store.mergeSyncAccuracy(
                mergedAccuracy,
                peerName: peerLabel,
                now: nowDate
            )
            lastAccuracyMeshSync = nowDate
            accuracyMeshCityCount = mergedAccuracy.cities.count
        }
        return (merged, accuracyChanged)
    }

    static func relativeAge(_ date: Date, now: Date) -> String {
        let seconds = max(0, now.timeIntervalSince(date))
        if seconds < 60 { return "just now" }
        if seconds < 3600 { return "\(Int(seconds / 60)) min ago" }
        if seconds < 86_400 { return "\(Int(seconds / 3600)) h ago" }
        let days = Int(seconds / 86_400)
        return days == 1 ? "yesterday" : "\(days) days ago"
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
        homeAssistantListener = .listening
        localAddress = "100.84.22.14"
        aemetKey = "demo-aemet-key"
        let now = Date()
        let meshSyncedAt = now.addingTimeInterval(-180)
        lastAccuracyMeshSync = meshSyncedAt
        accuracyMeshCityCount = 5
        store.seedDemoAccuracyMeshStatus(peerName: "MacBook Pro", cityCount: 5, syncedAt: meshSyncedAt)
        peers = [
            SyncPeer(id: "ts:100.84.22.3", name: "MacBook Pro", route: .host("100.84.22.3"), origin: .tailscale, os: "macOS", isOnline: true, manualEntry: "100.84.22.3"),
            SyncPeer(id: "ts:100.84.22.9", name: "Pixel 9 Pro", route: .host("100.84.22.9"), origin: .tailscale, os: "Android", isOnline: true, manualEntry: "100.84.22.9"),
        ]
        lastSynced = [
            "ts:100.84.22.3": meshSyncedAt,
            "ts:100.84.22.9": now.addingTimeInterval(-420),
        ]
    }
}
