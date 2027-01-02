// SPDX-License-Identifier: LGPL-3.0-only
import Combine
import Foundation
import Network
import Security
import SystemConfiguration

// MARK: - Keychain

/// Where versions before 1.5 kept the passphrase and the API keys. It is only read, once, to move them to
/// `FileSecretStore`. What is there is left as it was.
enum LegacyKeychain {
    private static let service = "io.github.brunoalumn.skysplit.mac.sync"

    /// macOS may ask the user for permission, as this build is not the one that saved it.
    @Sendable static func secret(for account: String) -> LegacySecret {
        let query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: account,
            kSecReturnData: true,
            kSecMatchLimit: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        switch SecItemCopyMatching(query as CFDictionary, &item) {
        case errSecSuccess:
            guard let data = item as? Data, let text = String(data: data, encoding: .utf8) else { return .missing }
            return .found(text)
        case errSecItemNotFound:
            return .missing
        case errSecUserCanceled, errSecAuthFailed:
            return .denied
        default:
            return .unavailable
        }
    }
}

// MARK: - Service

/// Syncs cities, models, units and, when asked to, private API keys with Skysplit on other devices: phones of the
/// tailnet, and devices of the local network that advertise `_skysplit-sync._tcp`. Everything is encrypted, with a
/// passphrase that all devices share if the user sets one. Nothing listens and nothing is sent until the user turns it on.
@MainActor
final class TailscaleSyncService: ObservableObject {
    enum ListenerStatus: Equatable {
        case off
        case starting
        case listening
        case failed(String)
    }

    /// What is going on with a peer, or what came out of the last try.
    enum PeerActivity: Equatable {
        case testing
        case syncing
        case reachable(milliseconds: Int)
        case synced(Date)
        case failed(String)
    }

    struct Incoming: Equatable {
        var name: String
        var date: Date
    }

    static let autoSyncInterval: TimeInterval = 15 * 60

    @Published private(set) var isEnabled: Bool
    /// False until the secrets were read: there is nothing to edit before that.
    @Published private(set) var isReady = false
    /// Empty when none is set, which is fine: see `SyncCrypto.defaultPassphrase`.
    @Published private(set) var passphrase = ""
    @Published private(set) var syncsAPIKeys: Bool
    @Published private(set) var aemetKey = ""
    /// Name of the peer that last provided the AEMET API key over Tailscale Sync, if any.
    @Published private(set) var aemetKeySourcePeer: String?
    /// The 100.x.y.z (or fd7a:115c:a1e0::) address of this Mac. Nil when Tailscale is not connected.
    @Published private(set) var localAddress: String?
    @Published private(set) var listener = ListenerStatus.off
    /// Status of the read-only Home Assistant local/tailnet HTTP JSON API server on port 47836.
    @Published private(set) var homeAssistantListener = ListenerStatus.off
    /// Timestamp of the last peer accuracy mesh exchange.
    @Published private(set) var lastAccuracyMeshSync: Date?
    /// Number of tracked cities synced in the last accuracy mesh exchange.
    @Published private(set) var accuracyMeshCityCount = 0
    @Published private(set) var peers: [SyncPeer] = []
    @Published private(set) var activity: [String: PeerActivity] = [:]
    @Published private(set) var lastSynced: [String: Date]
    /// The last device that synced with this Mac by itself.
    @Published private(set) var lastIncoming: Incoming?
    /// False when the devices of the tailnet can't be listed, and have to be added by hand.
    @Published private(set) var canListTailnet = true
    @Published private(set) var isSyncingAll = false
    /// Why the passphrase or a key could not be saved.
    @Published private(set) var failure: String?
    /// Monotonic token incremented whenever the user opens Tailscale Sync from a Spain AEMET key CTA.
    @Published private(set) var aemetKeyFocusRequestID = 0
    /// True while a request to focus the AEMET API key field is waiting to be consumed by `TailscaleSyncView`.
    @Published private(set) var pendingAEMETKeyFocus = false

    func requestAEMETKeyFocus() {
        pendingAEMETKeyFocus = true
        aemetKeyFocusRequestID &+= 1
    }

    func consumeAEMETKeyFocus() {
        pendingAEMETKeyFocus = false
    }

    /// How this Mac names itself to other devices.
    let deviceName: String

    /// Local-time formatter honoring the user's 12h/24h clock preference.
    var localTimeLabels: TimeLabels { store.localTimeLabels }

    /// Copyable Home Assistant local/tailnet endpoint (`http://<tailscale-ip>:47836`), or loopback when offline.
    var homeAssistantEndpointURL: String? {
        guard isEnabled else { return nil }
        if let address = localAddress, !address.isEmpty {
            let formattedHost = address.contains(":") ? "[\(address)]" : address
            return "http://\(formattedHost):\(HomeAssistantAPI.defaultPort)"
        }
        return "http://127.0.0.1:\(HomeAssistantAPI.defaultPort)"
    }

    private let store: WeatherStore
    private let preferences: Preferences
    private let secrets: SyncSecretStore
    /// False never touches the network, for snapshots.
    private let isLive: Bool

    private var record: SyncRecord
    private var apiKeys: [String: String] = [:]
    private var session: SyncSession?
    private let syncListener = SyncListener()
    private let homeAssistantServer = HomeAssistantServer()
    private var browser: NWBrowser?
    private var launchBrowseTask: Task<Void, Never>?
    private var startTask: Task<Void, Never>?
    private var windowOpenTask: Task<Void, Never>?
    private var syncAllTask: Task<Void, Never>?
    private var syncAllToken: UInt64 = 0
    private var quickSyncTask: Task<Void, Never>?
    private var isWindowOpen = false
    private var tailnet: [TailscalePeer] = []
    private var services: [(name: String, domain: String)] = []
    private var observation: AnyCancellable?
    private var lastObservedSyncSettings: SyncLocalSettings?
    private var lastAutoSync: Date?
    private var lastListenerLocalAddress: String?
    /// True while applying a remote bundle into `store` so local Combine observers never trigger an echo sync.
    private var isApplyingRemoteSync = false
    /// Prevents overlapping TCP syncs to the same peer from concurrent manual & background triggers.
    private var inFlightPeerIDs: Set<String> = []
    /// Something changed while a sync was running: another one follows (bounded to prevent ping-pong loops).
    private var isSyncQueued = false

    private static let launchDiscoveryBurstSeconds: UInt64 = 8
    private static let maxQueuedSyncPasses = 2

    init(
        store: WeatherStore,
        preferences: Preferences = Preferences(),
        secrets: SyncSecretStore = FileSecretStore(
            file: FileSecretStore.defaultFile, legacy: LegacyKeychain.secret(for:)
        ),
        isLive: Bool = true
    ) {
        self.store = store
        self.preferences = preferences
        self.secrets = secrets
        self.isLive = isLive
        deviceName = (SCDynamicStoreCopyComputerName(nil, nil) as String?) ?? "Mac"
        isEnabled = preferences.isSyncEnabled
        syncsAPIKeys = preferences.syncsAPIKeys
        record = preferences.syncRecord
        lastSynced = preferences.syncLastSynced
        store.setAccuracyMeshEnabled(isEnabled)
    }

    deinit {
        observation?.cancel()
        launchBrowseTask?.cancel()
        startTask?.cancel()
        windowOpenTask?.cancel()
        syncAllTask?.cancel()
        quickSyncTask?.cancel()
        browser?.cancel()
        syncListener.stop()
        homeAssistantServer.stop()
    }

    func shutdown() {
        observation?.cancel()
        observation = nil
        startTask?.cancel()
        startTask = nil
        windowOpenTask?.cancel()
        windowOpenTask = nil
        syncAllTask?.cancel()
        syncAllTask = nil
        quickSyncTask?.cancel()
        quickSyncTask = nil
        deactivate()
    }

    // MARK: - Starting and stopping

    /// Called once, when the app opens. Loads saved secrets (including any AEMET API key) immediately,
    /// and starts Tailscale Sync right away when enabled (ON by default).
    func start() {
        lastObservedSyncSettings = store.syncSettings
        // A setting that changes here is stamped right away, then sent.
        observation = store.objectWillChange
            .debounce(for: .seconds(1.5), scheduler: RunLoop.main)
            .sink { [weak self] _ in self?.storeDidChange() }
        startTask?.cancel()
        startTask = Task { [weak self] in
            guard let self else { return }
            await self.loadSecrets()
            guard !Task.isCancelled else { return }
            if self.isEnabled {
                self.activate()
            }
        }
    }

    /// Called when the Tailscale Sync window opens: enables Bonjour discovery only while the window is visible.
    func windowDidOpen() {
        isWindowOpen = true
        launchBrowseTask?.cancel()
        launchBrowseTask = nil
        localAddress = TailscaleNetwork.localTailscaleIP()
        if isLive, isEnabled {
            startBrowser()
        }
        windowOpenTask?.cancel()
        windowOpenTask = Task { [weak self] in
            guard let self else { return }
            await self.loadSecrets()
            guard !Task.isCancelled else { return }
            await self.refreshPeers()
        }
    }

    /// Called when the Tailscale Sync window closes: stops Bonjour discovery immediately for ~0% idle mDNS CPU.
    func windowDidClose() {
        isWindowOpen = false
        windowOpenTask?.cancel()
        windowOpenTask = nil
        launchBrowseTask?.cancel()
        launchBrowseTask = nil
        stopBrowser()
    }

    /// Called every minute to keep the tailnet listener healthy and auto-sync every 15 minutes.
    func tick(now: Date = Date()) {
        guard isLive, isEnabled, session != nil else { return }
        let currentLocal = TailscaleNetwork.localTailscaleIP()
        let interfaceChanged = currentLocal != localAddress
        let needsInterfaceRebind = interfaceChanged && currentLocal != nil && currentLocal != lastListenerLocalAddress
        localAddress = currentLocal
        if case .failed = listener {
            startListener(forceRestart: true)
        } else if needsInterfaceRebind {
            // Tailscale came online or rotated IP: rebind cleanly so incoming connections succeed immediately.
            startListener(forceRestart: true)
        }
        if case .failed = homeAssistantListener {
            startHomeAssistantServer(forceRestart: true)
        } else if needsInterfaceRebind {
            startHomeAssistantServer(forceRestart: true)
        }
        let autoSyncDue = lastAutoSync.map { last in
            let elapsed = now.timeIntervalSince(last)
            return elapsed < 0 || elapsed >= Self.autoSyncInterval
        } ?? true
        if autoSyncDue {
            scheduleSyncAll()
        }
    }

    /// Called when the Mac wakes from sleep: proactively rebinds the listener (macOS sleep can leave
    /// an `NWListener` silently stale while still reporting `.listening`) and syncs all online peers.
    func didWake() {
        guard isLive, isEnabled, session != nil else { return }
        localAddress = TailscaleNetwork.localTailscaleIP()
        startListener(forceRestart: true)
        startHomeAssistantServer(forceRestart: true)
        if isWindowOpen {
            stopBrowser()
            startBrowser()
        }
        scheduleSyncAll()
    }

    func setEnabled(_ isOn: Bool) {
        guard isOn != isEnabled else { return }
        isEnabled = isOn
        preferences.isSyncEnabled = isOn
        store.setAccuracyMeshEnabled(isOn)
        if isOn {
            startTask?.cancel()
            startTask = Task { [weak self] in
                guard let self else { return }
                await self.loadSecrets()
                guard !Task.isCancelled, self.isEnabled else { return }
                self.activate()
            }
        } else {
            deactivate()
        }
    }

    private func scheduleSyncAll() {
        if isSyncingAll {
            isSyncQueued = true
            return
        }
        syncAllTask?.cancel()
        syncAllTask = Task { [weak self] in
            await self?.syncAllPeers()
        }
    }

    private func activate() {
        guard isEnabled, isLive else { return }
        store.setAccuracyMeshEnabled(true)
        localAddress = TailscaleNetwork.localTailscaleIP()
        startListener(forceRestart: false)
        startHomeAssistantServer(forceRestart: false)
        if isWindowOpen {
            startBrowser()
        }
        syncAllTask?.cancel()
        syncAllTask = Task { [weak self] in
            guard let self else { return }
            await self.syncAllPeers()
            guard !Task.isCancelled else { return }
            // Zero background mDNS drain: only run a brief 8s Bonjour burst on launch when no peers are known yet.
            if self.isEnabled, self.isLive, !self.isWindowOpen, self.peers.isEmpty {
                self.startLaunchDiscoveryBurst()
            }
        }
    }

    private func deactivate() {
        launchBrowseTask?.cancel()
        launchBrowseTask = nil
        syncAllToken &+= 1
        syncAllTask?.cancel()
        syncAllTask = nil
        isSyncingAll = false
        isSyncQueued = false
        syncListener.stop()
        listener = .off
        homeAssistantServer.stop()
        homeAssistantListener = .off
        store.setAccuracyMeshEnabled(false)
        lastListenerLocalAddress = nil
        stopBrowser()
        services = []
        activity = [:]
        rebuildPeers()
    }

    private func startLaunchDiscoveryBurst() {
        launchBrowseTask?.cancel()
        startBrowser()
        launchBrowseTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: Self.launchDiscoveryBurstSeconds * 1_000_000_000)
            guard let self, !Task.isCancelled else { return }
            if !self.isWindowOpen {
                self.stopBrowser()
            }
            self.launchBrowseTask = nil
        }
    }

    /// The first time, macOS may ask to read what an older version left in the keychain, which takes as long as the
    /// user takes: not on the main thread.
    private func loadSecrets() async {
        guard !isReady else { return }
        let secrets = secrets
        let (passphrase, keys) = await Task.detached {
            (secrets.secret(for: SyncSecretAccount.passphrase) ?? "", secrets.apiKeys)
        }.value
        guard !isReady else { return }
        self.passphrase = passphrase
        apiKeys = keys
        aemetKey = keys[SyncAPIKeys.aemet] ?? ""
        store.setAEMETAPIKey(aemetKey)
        session = try? SyncSession(passphrase: passphrase, deviceName: deviceName)
        isReady = true
    }

    // MARK: - Passphrase and keys

    /// An empty passphrase removes it, and sync goes on with the default key.
    func setPassphrase(_ text: String) {
        let passphrase = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isReady, passphrase != self.passphrase else { return }
        failure = secrets.setSecret(passphrase, for: SyncSecretAccount.passphrase)
            ? nil
            : "The passphrase could not be saved. It is kept until Skysplit quits."
        self.passphrase = passphrase
        session = try? SyncSession(passphrase: passphrase, deviceName: deviceName)
        // What other devices answered was with the passphrase that is no longer the one.
        activity = [:]
        if isEnabled {
            startListener(forceRestart: false)
            scheduleSyncAll()
        }
    }

    func generatePassphrase() {
        setPassphrase(SyncCrypto.generatePassphrase())
    }

    func setSyncsAPIKeys(_ isOn: Bool) {
        guard isOn != syncsAPIKeys else { return }
        syncsAPIKeys = isOn
        preferences.syncsAPIKeys = isOn
        if isOn, isEnabled { scheduleSyncAll() }
    }

    /// An empty key removes it from this Mac. Other devices keep theirs: nothing never replaces a key.
    func setAEMETKey(_ text: String) {
        guard isReady else { return }
        guard let key = SyncAPIKeys.cleaned(text) else {
            failure = "That is too long to be an API key."
            return
        }
        guard key != aemetKey else { return }
        var keys = apiKeys
        keys[SyncAPIKeys.aemet] = key.isEmpty ? nil : key
        aemetKeySourcePeer = nil
        saveAPIKeys(keys)
        record.apiKeysUpdatedAt = SyncReconciler.stamp(SyncCrypto.milliseconds(), after: record.apiKeysUpdatedAt)
        preferences.syncRecord = record
        if isEnabled, syncsAPIKeys { scheduleSyncAll() }
    }

    private func saveAPIKeys(_ keys: [String: String]) {
        apiKeys = keys
        aemetKey = keys[SyncAPIKeys.aemet] ?? ""
        store.setAEMETAPIKey(aemetKey)
        failure = secrets.saveAPIKeys(keys)
            ? nil
            : "The API key could not be saved. It is kept until Skysplit quits."
    }

    // MARK: - Bundles

    /// What this Mac has to say, sections that changed here being stamped now (without accuracy history).
    ///
    /// - Parameter withKeys: see `allowsKeys`.
    private func outgoingBundle(now: Int64, withKeys: Bool) -> SyncBundle {
        var record = record
        SyncReconciler.healPoisonedTimestamps(in: &record, now: now)
        let bundle = SyncReconciler.outgoing(
            record: &record,
            local: store.syncSettings,
            apiKeys: withKeys ? apiKeys : nil,
            defaults: Preferences.syncUnitDefaults,
            now: now
        )
        save(record)
        return bundle
    }

    /// Outgoing sync bundle enriched with the Unified Tailscale Accuracy Mesh (`SyncAccuracy`).
    private func outgoingBundleWithAccuracy(now: Int64, withKeys: Bool) async -> SyncBundle {
        var bundle = outgoingBundle(now: now, withKeys: withKeys)
        let nowDate = Date(timeIntervalSince1970: Double(now) / 1000.0)
        bundle.accuracy = await store.exportSyncAccuracy(now: nowDate)
        return bundle
    }

    /// Merges what another device says with what this Mac has (including CRDT accuracy mesh union),
    /// applies settings & merged accuracy to the store, and returns the merged bundle.
    private func take(
        _ remote: SyncBundle,
        now: Int64,
        withKeys: Bool,
        peerLabel: String? = nil
    ) async -> (bundle: SyncBundle, accuracyChanged: Bool) {
        let localBundle = await outgoingBundleWithAccuracy(now: now, withKeys: withKeys)
        let merged = SyncBundle.merge(
            local: localBundle,
            remote: withKeys ? remote : remote.withoutAPIKeys(),
            now: now
        )
        var record = record
        let outcome = SyncReconciler.incorporate(
            merged,
            record: &record,
            local: store.syncSettings,
            existingAPIKeys: apiKeys
        )
        isApplyingRemoteSync = true
        store.apply(outcome.settings)
        lastObservedSyncSettings = store.syncSettings
        isApplyingRemoteSync = false
        // Should the store have kept something of its own, that is not a change to send back.
        SyncReconciler.adopt(store.syncSettings, in: &record)
        save(record)
        if let keys = outcome.apiKeys {
            let incomingAemet = keys[SyncAPIKeys.aemet] ?? ""
            if !incomingAemet.isEmpty && incomingAemet != aemetKey {
                aemetKeySourcePeer = peerLabel
            }
            saveAPIKeys(keys)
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

    /// Strictly checks whether private API keys may be sent to or accepted from `verifiedPeerIP`.
    /// Requires a real local Tailscale interface UP (`TailscaleNetwork.localAddress() != nil`) AND a verified
    /// connected Tailscale peer IP (`100.64.0.0/10` or `fd7a:115c:a1e0::/48`) when no custom passphrase is set.
    private func allowsKeys(forVerifiedPeerIP verifiedPeerIP: String?) -> Bool {
        let currentLocal = TailscaleNetwork.localTailscaleIP()
        if localAddress != currentLocal {
            localAddress = currentLocal
        }
        return SyncKeyPolicy.allowsKeys(
            isOn: syncsAPIKeys,
            hasPassphrase: !passphrase.isEmpty,
            host: verifiedPeerIP,
            isTailscaleUp: currentLocal != nil
        )
    }

    private func save(_ record: SyncRecord) {
        guard record != self.record else { return }
        self.record = record
        preferences.syncRecord = record
    }

    private func storeDidChange() {
        guard isLive, isEnabled, session != nil, !isApplyingRemoteSync else { return }
        let current = store.syncSettings
        // Fast short-circuit so UI-only WeatherStore mutations (popover open/close, refresh spinner, glances)
        // never compute sync fingerprints or wake the network.
        guard current != lastObservedSyncSettings else { return }
        lastObservedSyncSettings = current
        guard SyncReconciler.hasLocalChanges(current, since: record) else { return }
        _ = outgoingBundle(now: SyncCrypto.milliseconds(), withKeys: false)
        scheduleSyncAll()
    }

    // MARK: - Listening

    private func startListener(forceRestart: Bool = false) {
        guard isEnabled, isLive else { return }
        guard session != nil else {
            syncListener.stop()
            listener = .failed("The key that encrypts could not be made")
            return
        }
        if !forceRestart {
            // What answers reads the passphrase of the moment: a new one needs no new listener.
            guard listener != .listening, listener != .starting else { return }
        }
        listener = .starting
        lastListenerLocalAddress = localAddress
        syncListener.start(
            port: SyncCrypto.port,
            serviceName: deviceName,
            onState: { [weak self] state in
                Task { @MainActor in self?.listenerDidChange(state) }
            },
            handler: { [weak self] frame, remoteHost in
                await self?.answer(frame, from: remoteHost)
            }
        )
    }

    private func listenerDidChange(_ state: SyncListener.State) {
        guard isEnabled, session != nil else { return }
        switch state {
        case .ready:
            listener = .listening
        case let .failed(reason):
            listener = .failed(NetworkSecurity.redactSecrets(reason, knownSecrets: [passphrase, aemetKey]))
        case .stopped:
            break
        }
    }

    private func startHomeAssistantServer(forceRestart: Bool = false) {
        guard isEnabled, isLive else { return }
        if !forceRestart {
            guard homeAssistantListener != .listening, homeAssistantListener != .starting else { return }
        }
        homeAssistantListener = .starting
        homeAssistantServer.start(
            port: HomeAssistantAPI.defaultPort,
            onState: { [weak self] state in
                Task { @MainActor in self?.homeAssistantListenerDidChange(state) }
            },
            provider: { [weak self] in
                guard let self else { return HomeAssistantSnapshot() }
                return await self.buildHomeAssistantSnapshot()
            }
        )
    }

    private func homeAssistantListenerDidChange(_ state: HomeAssistantServer.State) {
        guard isEnabled else {
            homeAssistantListener = .off
            return
        }
        switch state {
        case .ready:
            homeAssistantListener = .listening
        case let .failed(reason):
            homeAssistantListener = .failed(NetworkSecurity.redactSecrets(reason, knownSecrets: [passphrase, aemetKey]))
        case .stopped:
            homeAssistantListener = .off
        }
    }

    private func buildHomeAssistantSnapshot() async -> HomeAssistantSnapshot {
        let onlinePeers = peers.filter { $0.isOnline != false }.count
        return await store.homeAssistantSnapshot(
            deviceName: deviceName,
            peerCount: onlinePeers,
            meshActive: isEnabled && listener == .listening
        )
    }

    /// Answers a frame another device sent. Nil closes the connection without a word.
    private func answer(_ frame: String, from remoteHost: String?) async -> String? {
        guard isEnabled, var session else { return nil }
        let now = SyncCrypto.milliseconds()
        guard let request = try? session.receive(frame, now: now) else { return nil }
        // Persist replay-guard admission immediately across await suspension.
        self.session = session

        let replyEnvelope: SyncEnvelope
        switch request.type {
        case SyncEnvelope.ping:
            replyEnvelope = SyncEnvelope(
                id: SyncEnvelope.replyPrefix + request.id,
                ts: now,
                from: deviceName,
                type: SyncEnvelope.pong
            )
        case SyncEnvelope.exchange:
            let withKeys = allowsKeys(forVerifiedPeerIP: remoteHost)
            let label = request.from.isEmpty ? (remoteHost ?? "Tailscale peer") : request.from
            let outcome = await take(
                request.bundle ?? SyncBundle(),
                now: now,
                withKeys: withKeys,
                peerLabel: label
            )
            guard isEnabled else { return nil }
            let replyTs = SyncCrypto.milliseconds()
            let fittedBundle = outcome.bundle.fittedToWireFrameLimit(deviceName: deviceName, now: replyTs)
            replyEnvelope = SyncEnvelope(
                id: SyncEnvelope.replyPrefix + request.id,
                ts: replyTs,
                from: deviceName,
                type: SyncEnvelope.acknowledgement,
                bundle: fittedBundle
            )
        default:
            return nil
        }

        guard let reply = try? session.seal(replyEnvelope) else { return nil }
        let date = Date()
        lastIncoming = Incoming(name: request.from.isEmpty ? (remoteHost ?? "A device") : request.from, date: date)
        // Automatically remember any incoming Tailscale peer (100.64.0.0/10 or fd7a:115c:a1e0::/48)
        // when Tailscale is actually active on this Mac.
        if localAddress != nil, let remoteHost, TailscaleNetwork.isTailscaleIP(remoteHost) {
            rememberIncomingTailnetPeer(remoteHost)
        }
        if let peer = SyncPeerList.peer(at: remoteHost, in: peers) { noteSynced(peer, at: date) }
        return reply
    }

    private func rememberIncomingTailnetPeer(_ host: String) {
        guard SyncPeerList.peer(at: host, in: peers) == nil else { return }
        let normalized = SyncPeerList.normalized(host)
        guard !normalized.isEmpty else { return }
        var manual = preferences.syncManualPeers
        if !manual.contains(normalized), manual.count < SyncPeerList.maxManualPeers {
            manual.append(normalized)
            preferences.syncManualPeers = manual
        }
        rebuildPeers()
    }

    // MARK: - Peers

    /// Looks again at which devices are on the tailnet.
    func refreshPeers() async {
        guard isLive else { return }
        let previousLocal = localAddress
        let currentLocal = TailscaleNetwork.localTailscaleIP()
        localAddress = currentLocal
        if isEnabled, session != nil, currentLocal != nil, currentLocal != previousLocal,
           currentLocal != lastListenerLocalAddress {
            startListener(forceRestart: true)
            startHomeAssistantServer(forceRestart: true)
        }
        if let status = await Self.tailscaleStatus() {
            tailnet = TailscaleNetwork.peers(fromStatusJSON: status)
            canListTailnet = true
        } else {
            tailnet = []
            canListTailnet = false
        }
        rebuildPeers()
    }

    func addPeer(_ entry: String) {
        let host = SyncPeerList.normalized(entry)
        var manual = preferences.syncManualPeers
        guard !host.isEmpty, !manual.contains(host), manual.count < SyncPeerList.maxManualPeers else { return }
        manual.append(host)
        preferences.syncManualPeers = manual
        rebuildPeers()
    }

    func removePeer(_ peer: SyncPeer) {
        guard let entry = peer.manualEntry else { return }
        preferences.syncManualPeers = preferences.syncManualPeers.filter { SyncPeerList.normalized($0) != entry }
        activity[peer.id] = nil
        rebuildPeers()
    }

    private func rebuildPeers() {
        peers = SyncPeerList.assemble(
            tailscale: tailnet,
            bonjour: services,
            manual: preferences.syncManualPeers,
            ownServiceName: deviceName
        )
        let activeIDs = Set(peers.map(\.id)).union(inFlightPeerIDs)
        activity = activity.filter { activeIDs.contains($0.key) }
    }

    private func startBrowser() {
        guard browser == nil else { return }
        let browser = NWBrowser(for: .bonjour(type: SyncCrypto.bonjourType, domain: nil), using: .tcp)
        browser.browseResultsChangedHandler = { [weak self] results, _ in
            let found: [(name: String, domain: String)] = results.compactMap { result in
                guard case let .service(name, _, domain, _) = result.endpoint else { return nil }
                return (name, domain)
            }
            Task { @MainActor in
                guard let self, self.browser != nil else { return }
                self.services = found
                self.rebuildPeers()
            }
        }
        browser.start(queue: .main)
        self.browser = browser
    }

    private func stopBrowser() {
        browser?.cancel()
        browser = nil
    }

    /// What `tailscale status --json` answers. Nil when Tailscale is not installed, or doesn't answer.
    private nonisolated static func tailscaleStatus() async -> Data? {
        await Task.detached { () -> Data? in
            let candidates = [
                "/Applications/Tailscale.app/Contents/MacOS/Tailscale",
                "/usr/local/bin/tailscale",
                "/opt/homebrew/bin/tailscale",
            ]
            guard let path = candidates.first(where: FileManager.default.isExecutableFile(atPath:)) else { return nil }
            let process = Process()
            process.executableURL = URL(fileURLWithPath: path)
            process.arguments = ["status", "--json"]
            let output = Pipe()
            process.standardOutput = output
            process.standardError = FileHandle.nullDevice
            process.standardInput = FileHandle.nullDevice
            do {
                try process.run()
            } catch {
                return nil
            }
            // It answers in a few milliseconds, or not at all; cancel the watchdog as soon as it exits.
            let watchdog = DispatchWorkItem {
                if process.isRunning { process.terminate() }
            }
            DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + 5, execute: watchdog)
            let data = output.fileHandleForReading.readDataToEndOfFile()
            process.waitUntilExit()
            watchdog.cancel()
            try? output.fileHandleForReading.close()
            return process.terminationStatus == 0 && !data.isEmpty ? data : nil
        }.value
    }

    // MARK: - Asking

    private func endpoint(of peer: SyncPeer) -> NWEndpoint {
        switch peer.route {
        case let .host(host):
            return .hostPort(host: NWEndpoint.Host(host), port: NWEndpoint.Port(rawValue: SyncCrypto.port) ?? .any)
        case let .bonjour(name, domain):
            return .service(name: name, type: SyncCrypto.bonjourType, domain: domain, interface: nil)
        }
    }

    /// Checks that a peer answers, and how fast.
    @discardableResult
    func pingPeer(_ peer: SyncPeer) async -> Bool {
        guard isEnabled, let session else { return false }
        guard !inFlightPeerIDs.contains(peer.id) else { return false }
        inFlightPeerIDs.insert(peer.id)
        defer { inFlightPeerIDs.remove(peer.id) }
        activity[peer.id] = .testing
        do {
            let request = try session.request(type: SyncEnvelope.ping, now: SyncCrypto.milliseconds())
            let started = DispatchTime.now().uptimeNanoseconds
            let answer = try await SyncClient.exchange(with: endpoint(of: peer), frame: request.frame)
            let elapsed = max(1, Int((DispatchTime.now().uptimeNanoseconds - started) / 1_000_000))
            _ = try session.reply(answer, to: request.envelope, now: SyncCrypto.milliseconds())
            activity[peer.id] = .reachable(milliseconds: elapsed)
            return true
        } catch {
            activity[peer.id] = .failed(Self.describe(error))
            return false
        }
    }

    /// Sends what this Mac has to a peer, and takes what it answers.
    /// Connects first and verifies the actual connected TCP peer IP before including API keys on blank passphrase.
    @discardableResult
    func sync(with peer: SyncPeer) async -> Bool {
        await syncWithOutcome(peer).succeeded
    }

    private func syncWithOutcome(_ peer: SyncPeer) async -> (succeeded: Bool, accuracyChanged: Bool) {
        guard isEnabled, let session else { return (false, false) }
        guard !inFlightPeerIDs.contains(peer.id) else { return (false, false) }
        inFlightPeerIDs.insert(peer.id)
        defer { inFlightPeerIDs.remove(peer.id) }
        let previousActivity = activity[peer.id]
        activity[peer.id] = .syncing
        do {
            let now = SyncCrypto.milliseconds()
            let bundleWithKeys = await outgoingBundleWithAccuracy(now: now, withKeys: syncsAPIKeys)
                .fittedToWireFrameLimit(deviceName: deviceName, now: now)
            let bundleWithoutKeys = bundleWithKeys.withoutAPIKeys()
                .fittedToWireFrameLimit(deviceName: deviceName, now: now)
            let requestEnvelope = SyncEnvelope(
                ts: now,
                from: deviceName,
                type: SyncEnvelope.exchange,
                bundle: nil
            )
            let isKeysEnabled = syncsAPIKeys
            let hasPassphrase = !passphrase.isEmpty

            let response = try await SyncClient.exchangeWithVerifiedPeer(with: endpoint(of: peer)) { connectedHost in
                let isTailscaleUp = TailscaleNetwork.localTailscaleIP() != nil
                let allowKeysForSocket = SyncKeyPolicy.allowsKeys(
                    isOn: isKeysEnabled,
                    hasPassphrase: hasPassphrase,
                    host: connectedHost,
                    isTailscaleUp: isTailscaleUp
                )
                var envelope = requestEnvelope
                envelope.bundle = allowKeysForSocket ? bundleWithKeys : bundleWithoutKeys
                return try session.seal(envelope)
            }
            let received = SyncCrypto.milliseconds()
            let reply = try session.reply(response.reply, to: requestEnvelope, now: received)
            // Sync may have been turned off while waiting.
            guard isEnabled else { return (false, false) }
            let acceptKeys = allowsKeys(forVerifiedPeerIP: response.connectedHost)
            let peerLabel = reply.from.isEmpty ? peer.name : reply.from
            let outcome = await take(
                reply.bundle ?? SyncBundle(),
                now: received,
                withKeys: acceptKeys,
                peerLabel: peerLabel
            )
            let date = Date()
            noteSynced(peer, at: date)
            activity[peer.id] = .synced(date)
            return (true, outcome.accuracyChanged)
        } catch is CancellationError {
            if isEnabled {
                if let previousActivity {
                    activity[peer.id] = previousActivity
                } else {
                    activity.removeValue(forKey: peer.id)
                }
            }
            return (false, false)
        } catch {
            if isEnabled {
                activity[peer.id] = .failed(Self.describe(error))
            }
            return (false, false)
        }
    }

    /// Syncs with every peer that may answer. When one of them brings something new, the others are told too: the
    /// Mac is what two phones that never meet sync through.
    func syncAllPeers() async {
        guard isLive, isEnabled, session != nil else { return }
        guard !isSyncingAll else {
            isSyncQueued = true
            return
        }
        syncAllToken &+= 1
        let token = syncAllToken
        isSyncingAll = true
        defer {
            if syncAllToken == token {
                isSyncingAll = false
                isSyncQueued = false
            }
        }

        var pass = 0
        repeat {
            guard !Task.isCancelled else { break }
            isSyncQueued = false
            pass += 1
            lastAutoSync = Date()
            await refreshPeers()
            guard !Task.isCancelled else { break }

            let before = record
            let result = await syncAll(peers.filter { $0.isOnline != false })
            guard !Task.isCancelled else { break }
            if (record != before || result.anyAccuracyChanged), result.reached.count > 1 {
                _ = await syncAll(result.reached)
            }
        } while isSyncQueued && pass < Self.maxQueuedSyncPasses && isEnabled && !Task.isCancelled
    }

    /// - Returns: the peers that answered and whether any peer contributed new accuracy history.
    private func syncAll(_ targets: [SyncPeer]) async -> (reached: [SyncPeer], anyAccuracyChanged: Bool) {
        await withTaskGroup(of: (SyncPeer, Bool)?.self) { group in
            for peer in targets {
                group.addTask {
                    let outcome = await self.syncWithOutcome(peer)
                    return outcome.succeeded ? (peer, outcome.accuracyChanged) : nil
                }
            }
            var reached: [SyncPeer] = []
            var anyAccuracyChanged = false
            for await item in group {
                if let (peer, accChanged) = item {
                    reached.append(peer)
                    if accChanged { anyAccuracyChanged = true }
                }
            }
            return (reached, anyAccuracyChanged)
        }
    }

    private func noteSynced(_ peer: SyncPeer, at date: Date) {
        lastSynced[peer.id] = date
        let pruned = Preferences.prunedSyncLastSynced(lastSynced, now: date)
        lastSynced = pruned
        preferences.syncLastSynced = pruned
    }

    // MARK: - Live status for menus

    /// Most recent sync timestamp across all peers and incoming connections.
    var lastSyncDate: Date? {
        [lastSynced.values.max(), lastIncoming?.date].compactMap { $0 }.max()
    }

    /// Concise live menu label such as `"Sync Tailnet (2 devices · Synced just now)"`.
    func quickSyncMenuTitle(now: Date = Date()) -> String {
        if !isEnabled { return "Enable & Sync Tailnet" }
        if isSyncingAll { return "Syncing Tailnet…" }
        if case .failed = listener { return "Sync Tailnet (Listener Error)" }
        var details: [String] = []
        if localAddress == nil && peers.isEmpty {
            details.append("Tailscale offline")
        } else if !peers.isEmpty {
            let online = peers.filter { $0.isOnline != false }.count
            if online < peers.count {
                details.append("\(online)/\(peers.count) online")
            } else {
                details.append(peers.count == 1 ? "1 device" : "\(peers.count) devices")
            }
        }
        if let last = lastSyncDate {
            details.append("Synced \(Self.relativeAge(last, now: now))")
        }
        if details.isEmpty { return "Sync Tailnet" }
        return "Sync Tailnet (\(details.joined(separator: " · ")))"
    }

    /// One-click menu helper: enables sync if needed and syncs all online tailnet peers immediately.
    func triggerQuickSync(onComplete: (@MainActor (String) -> Void)? = nil) {
        quickSyncTask?.cancel()
        quickSyncTask = Task { [weak self] in
            guard let self else { return }
            if !self.isEnabled {
                self.setEnabled(true)
                onComplete?("Tailnet sync enabled")
            } else {
                await self.syncAllPeers()
                guard !Task.isCancelled else { return }
                if self.localAddress == nil && self.peers.isEmpty {
                    onComplete?("Tailscale not connected")
                } else if self.peers.isEmpty {
                    onComplete?("Listening for tailnet peers")
                } else if let last = self.lastSyncDate, Date().timeIntervalSince(last) < 15 {
                    let count = self.peers.filter { $0.isOnline != false }.count
                    onComplete?(count == 1 ? "Synced 1 device" : "Synced \(count) devices")
                } else {
                    onComplete?("No online peers answered")
                }
            }
        }
    }

    /// "just now", "2 min ago", "3 days ago".
    static func relativeAge(_ date: Date, now: Date) -> String {
        SyncDisplayFormat.relativeAge(date, now: now)
    }

    /// A few words for the row of the peer.
    private static func describe(_ error: Error) -> String {
        switch error {
        case is CancellationError:
            return "Cancelled"
        case SyncTransportError.timedOut:
            return "No answer"
        case SyncTransportError.unreachable:
            return "Not listening"
        case SyncTransportError.noReply:
            return "Refused: passphrase or clock"
        case SyncTransportError.frameTooLarge:
            return "Payload too large"
        case SyncCryptoError.unsupportedVersion:
            return "Update Skysplit to sync"
        case SyncCryptoError.authenticationFailed, SyncCryptoError.malformedFrame:
            return "Other passphrase"
        case SyncCryptoError.clockSkew:
            return "Clocks over 15 min apart"
        default:
            return "Failed"
        }
    }

    // MARK: - Snapshots

    /// What to see the window with.
    enum Demo: String {
        /// Active tailnet sync with connected devices and synced AEMET key.
        case connected
        /// Unconfigured first-run state: sync off, no keys, no peers.
        case blank
        case passphrase
        /// Everything that can go wrong, with long names.
        case trouble
        /// On, with no device in sight.
        case empty
        case off
    }

    /// Made-up devices, to see the window without a tailnet.
    func loadDemo(_ demo: Demo) {
        let now = Date()
        isReady = true
        syncsAPIKeys = preferences.syncsAPIKeys
        localAddress = "100.101.102.103"
        if demo == .off || demo == .blank {
            isEnabled = false
            listener = .off
            homeAssistantListener = .off
            lastAccuracyMeshSync = nil
            accuracyMeshCityCount = 0
            passphrase = ""
            aemetKey = ""
            aemetKeySourcePeer = nil
            tailnet = []
            services = []
            lastSynced = [:]
            activity = [:]
            lastIncoming = nil
            rebuildPeers()
            return
        }
        isEnabled = true
        listener = .listening
        homeAssistantListener = .listening
        guard demo != .empty else {
            lastAccuracyMeshSync = nil
            accuracyMeshCityCount = 0
            return
        }

        passphrase = demo == .connected ? "" : "kq7hd-m3wpx-8ctne-v52bj-yfa9r"
        aemetKey = "eyJhbGciOiJIUzI1NiJ9.demo"
        aemetKeySourcePeer = demo == .connected ? "oppo-find-n5" : nil
        lastAccuracyMeshSync = now.addingTimeInterval(-140)
        accuracyMeshCityCount = 3
        tailnet = [
            TailscalePeer(name: "oppo-find-n5", address: "100.88.14.2", os: "android", isOnline: true),
            TailscalePeer(name: "brunos-s24-ultra", address: "100.76.201.9", os: "android", isOnline: true),
            TailscalePeer(name: "brunos-z-flip5", address: "100.92.7.31", os: "android", isOnline: false),
        ]
        lastSynced = ["ts:100.88.14.2": now.addingTimeInterval(-140), "ts:100.92.7.31": now.addingTimeInterval(-3 * 86_400)]
        activity = ["ts:100.88.14.2": .synced(now.addingTimeInterval(-140)), "ts:100.76.201.9": .reachable(milliseconds: 38)]
        lastIncoming = Incoming(name: "oppo-find-n5", date: now.addingTimeInterval(-140))
        if demo == .trouble {
            localAddress = nil
            listener = .failed("Address already in use")
            homeAssistantListener = .failed("Port 47836 already in use")
            failure = "The API key could not be saved. It is kept until Skysplit quits."
            tailnet.append(TailscalePeer(
                name: "living-room-android-tablet-of-the-family", address: "100.100.200.201", os: "android", isOnline: true
            ))
            services = [("Pixel 9 Pro Fold", "local.")]
            preferences.syncManualPeers = ["studio.tail1234.ts.net"]
            activity = [
                "ts:100.88.14.2": .failed(Self.describe(SyncTransportError.noReply)),
                "ts:100.76.201.9": .failed(Self.describe(SyncCryptoError.clockSkew)),
                "ts:100.92.7.31": .failed(Self.describe(SyncTransportError.timedOut)),
                "ts:100.100.200.201": .failed(Self.describe(SyncCryptoError.authenticationFailed)),
                "lan:Pixel 9 Pro Fold": .syncing,
            ]
        }
        rebuildPeers()
    }
}
