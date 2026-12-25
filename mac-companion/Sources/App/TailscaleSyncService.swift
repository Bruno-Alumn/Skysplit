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
    /// The 100.x.y.z address of this Mac. Nil when Tailscale is not connected.
    @Published private(set) var localAddress: String?
    @Published private(set) var listener = ListenerStatus.off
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

    /// How this Mac names itself to other devices.
    let deviceName: String

    private let store: WeatherStore
    private let preferences: Preferences
    private let secrets: SyncSecretStore
    /// False never touches the network, for snapshots.
    private let isLive: Bool

    private var record: SyncRecord
    private var apiKeys: [String: String] = [:]
    private var session: SyncSession?
    private let syncListener = SyncListener()
    private var browser: NWBrowser?
    private var tailnet: [TailscalePeer] = []
    private var services: [(name: String, domain: String)] = []
    private var observation: AnyCancellable?
    private var lastAutoSync: Date?
    /// Something changed while a sync was running: another one follows.
    private var isSyncQueued = false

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
    }

    // MARK: - Starting and stopping

    /// Called once, when the app opens. Loads saved secrets (including any AEMET API key) immediately,
    /// and starts Tailscale Sync right away when enabled (ON by default).
    func start() {
        // A setting that changes here is stamped right away, then sent.
        observation = store.objectWillChange
            .debounce(for: .seconds(1.5), scheduler: RunLoop.main)
            .sink { [weak self] _ in self?.storeDidChange() }
        Task {
            await loadSecrets()
            if isEnabled {
                activate()
            }
        }
    }

    /// Called when the window opens.
    func windowDidOpen() {
        localAddress = TailscaleNetwork.localAddress()
        Task {
            await loadSecrets()
            await refreshPeers()
        }
    }

    /// Called every minute to keep the tailnet listener healthy and auto-sync every 15 minutes.
    func tick(now: Date = Date()) {
        guard isLive, isEnabled, session != nil else { return }
        localAddress = TailscaleNetwork.localAddress()
        if case .failed = listener { startListener() }
        if lastAutoSync.map({ now.timeIntervalSince($0) >= Self.autoSyncInterval }) ?? true {
            Task { await syncAllPeers() }
        }
    }

    /// Called when the Mac wakes from sleep: immediately refreshes tailnet status and syncs all online peers.
    func didWake() {
        guard isLive, isEnabled, session != nil else { return }
        localAddress = TailscaleNetwork.localAddress()
        if case .failed = listener { startListener() }
        Task { await syncAllPeers() }
    }

    func setEnabled(_ isOn: Bool) {
        guard isOn != isEnabled else { return }
        isEnabled = isOn
        preferences.isSyncEnabled = isOn
        if isOn {
            Task {
                await loadSecrets()
                activate()
            }
        } else {
            deactivate()
        }
    }

    private func activate() {
        guard isEnabled, isLive else { return }
        localAddress = TailscaleNetwork.localAddress()
        startListener()
        startBrowser()
        Task { await syncAllPeers() }
    }

    private func deactivate() {
        syncListener.stop()
        listener = .off
        browser?.cancel()
        browser = nil
        services = []
        activity = [:]
        rebuildPeers()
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
            startListener()
            Task { await syncAllPeers() }
        }
    }

    func generatePassphrase() {
        setPassphrase(SyncCrypto.generatePassphrase())
    }

    func setSyncsAPIKeys(_ isOn: Bool) {
        guard isOn != syncsAPIKeys else { return }
        syncsAPIKeys = isOn
        preferences.syncsAPIKeys = isOn
        if isOn, isEnabled { Task { await syncAllPeers() } }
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
        saveAPIKeys(keys)
        record.apiKeysUpdatedAt = SyncReconciler.stamp(SyncCrypto.milliseconds(), after: record.apiKeysUpdatedAt)
        preferences.syncRecord = record
        if isEnabled, syncsAPIKeys { Task { await syncAllPeers() } }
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

    /// What this Mac has to say, sections that changed here being stamped now.
    ///
    /// - Parameter withKeys: see `allowsKeys`.
    private func outgoingBundle(now: Int64, withKeys: Bool) -> SyncBundle {
        var record = record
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

    /// Merges what another device says with what this Mac has, and makes the result the settings of the Mac.
    ///
    /// - Returns: the merged bundle, which is what both devices now have.
    private func take(_ remote: SyncBundle, now: Int64, withKeys: Bool) -> SyncBundle {
        let merged = SyncBundle.merge(
            local: outgoingBundle(now: now, withKeys: withKeys),
            remote: withKeys ? remote : remote.withoutAPIKeys()
        )
        var record = record
        let outcome = SyncReconciler.incorporate(merged, record: &record, local: store.syncSettings)
        store.apply(outcome.settings)
        // Should the store have kept something of its own, that is not a change to send back.
        SyncReconciler.adopt(store.syncSettings, in: &record)
        save(record)
        if let keys = outcome.apiKeys { saveAPIKeys(keys) }
        return merged
    }

    private func allowsKeys(with host: String?, isKnownTailnetPeer: Bool = false) -> Bool {
        let isTailscaleUp = TailscaleNetwork.localAddress() != nil || !tailnet.isEmpty || isKnownTailnetPeer
        return SyncKeyPolicy.allowsKeys(
            isOn: syncsAPIKeys,
            hasPassphrase: !passphrase.isEmpty,
            host: host,
            isTailscaleUp: isTailscaleUp
        )
    }

    private func save(_ record: SyncRecord) {
        guard record != self.record else { return }
        self.record = record
        preferences.syncRecord = record
    }

    private func storeDidChange() {
        guard isLive, isEnabled, session != nil else { return }
        guard SyncReconciler.hasLocalChanges(store.syncSettings, since: record) else { return }
        _ = outgoingBundle(now: SyncCrypto.milliseconds(), withKeys: false)
        Task { await syncAllPeers() }
    }

    // MARK: - Listening

    private func startListener() {
        guard isEnabled, isLive else { return }
        guard session != nil else {
            syncListener.stop()
            listener = .failed("The key that encrypts could not be made")
            return
        }
        // What answers reads the passphrase of the moment: a new one needs no new listener.
        guard listener != .listening, listener != .starting else { return }
        listener = .starting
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
            listener = .failed(reason)
        case .stopped:
            break
        }
    }

    /// Answers a frame another device sent. Nil closes the connection without a word.
    private func answer(_ frame: String, from remoteHost: String?) -> String? {
        guard isEnabled, var session else { return nil }
        let now = SyncCrypto.milliseconds()
        let isTailnetHost = remoteHost.map(SyncKeyPolicy.isTailnet) ?? false
        let withKeys = allowsKeys(with: remoteHost, isKnownTailnetPeer: isTailnetHost)
        var sender: String?
        let reply = session.answer(frame, now: now) { remote, name in
            sender = name
            return take(remote, now: now, withKeys: withKeys)
        }
        // The session remembers which frames it has seen.
        self.session = session
        if reply != nil, let sender {
            let date = Date()
            lastIncoming = Incoming(name: sender.isEmpty ? (remoteHost ?? "A device") : sender, date: date)
            // Automatically remember any incoming Tailscale peer (100.64.0.0/10) so bidirectional sync needs zero setup.
            if let remoteHost, TailscaleNetwork.isTailscaleAddress(remoteHost) {
                rememberIncomingTailnetPeer(remoteHost)
            }
            if let peer = SyncPeerList.peer(at: remoteHost, in: peers) { noteSynced(peer, at: date) }
        }
        return reply
    }

    private func rememberIncomingTailnetPeer(_ host: String) {
        guard SyncPeerList.peer(at: host, in: peers) == nil else { return }
        let normalized = SyncPeerList.normalized(host)
        guard !normalized.isEmpty else { return }
        var manual = preferences.syncManualPeers
        if !manual.contains(normalized) {
            manual.append(normalized)
            preferences.syncManualPeers = manual
        }
        rebuildPeers()
    }

    // MARK: - Peers

    /// Looks again at which devices are on the tailnet.
    func refreshPeers() async {
        guard isLive else { return }
        localAddress = TailscaleNetwork.localAddress()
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
        guard !host.isEmpty, !manual.contains(host) else { return }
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
            // It answers in a few milliseconds, or not at all.
            DispatchQueue.global().asyncAfter(deadline: .now() + 5) {
                if process.isRunning { process.terminate() }
            }
            let data = output.fileHandleForReading.readDataToEndOfFile()
            process.waitUntilExit()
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
        activity[peer.id] = .testing
        do {
            let request = try session.request(type: SyncEnvelope.ping, now: SyncCrypto.milliseconds())
            let started = DispatchTime.now().uptimeNanoseconds
            let answer = try await SyncClient.exchange(with: endpoint(of: peer), frame: request.frame)
            let elapsed = Int((DispatchTime.now().uptimeNanoseconds - started) / 1_000_000)
            _ = try session.reply(answer, to: request.envelope, now: SyncCrypto.milliseconds())
            activity[peer.id] = .reachable(milliseconds: elapsed)
            return true
        } catch {
            activity[peer.id] = .failed(Self.describe(error))
            return false
        }
    }

    /// Sends what this Mac has to a peer, and takes what it answers.
    @discardableResult
    func sync(with peer: SyncPeer) async -> Bool {
        guard isEnabled, let session else { return false }
        activity[peer.id] = .syncing
        do {
            let now = SyncCrypto.milliseconds()
            let isTailnetPeer = peer.origin == .tailscale || (peer.address.map(SyncKeyPolicy.isTailnet) ?? false)
            let withKeys = allowsKeys(with: peer.address, isKnownTailnetPeer: isTailnetPeer)
            let request = try session.request(
                type: SyncEnvelope.exchange, bundle: outgoingBundle(now: now, withKeys: withKeys), now: now
            )
            let answer = try await SyncClient.exchange(with: endpoint(of: peer), frame: request.frame)
            let received = SyncCrypto.milliseconds()
            let reply = try session.reply(answer, to: request.envelope, now: received)
            // Sync may have been turned off while waiting.
            guard isEnabled else { return false }
            _ = take(
                reply.bundle ?? SyncBundle(),
                now: received,
                withKeys: allowsKeys(with: peer.address, isKnownTailnetPeer: isTailnetPeer)
            )
            let date = Date()
            noteSynced(peer, at: date)
            activity[peer.id] = .synced(date)
            return true
        } catch {
            activity[peer.id] = .failed(Self.describe(error))
            return false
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
        isSyncingAll = true
        lastAutoSync = Date()
        await refreshPeers()

        let before = record
        let reached = await syncAll(peers.filter { $0.isOnline != false })
        if record != before, reached.count > 1 {
            _ = await syncAll(reached)
        }
        isSyncingAll = false
        if isSyncQueued {
            isSyncQueued = false
            await syncAllPeers()
        }
    }

    /// - Returns: the peers that answered.
    private func syncAll(_ targets: [SyncPeer]) async -> [SyncPeer] {
        await withTaskGroup(of: SyncPeer?.self) { group in
            for peer in targets {
                group.addTask { await self.sync(with: peer) ? peer : nil }
            }
            var reached: [SyncPeer] = []
            for await peer in group {
                if let peer { reached.append(peer) }
            }
            return reached
        }
    }

    private func noteSynced(_ peer: SyncPeer, at date: Date) {
        lastSynced[peer.id] = date
        preferences.syncLastSynced = lastSynced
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
        var details: [String] = []
        if !peers.isEmpty {
            details.append(peers.count == 1 ? "1 device" : "\(peers.count) devices")
        }
        if let last = lastSyncDate {
            details.append("Synced \(Self.relativeAge(last, now: now))")
        }
        if details.isEmpty { return "Sync Tailnet" }
        return "Sync Tailnet (\(details.joined(separator: " · ")))"
    }

    /// One-click menu helper: enables sync if needed and syncs all online tailnet peers immediately.
    func triggerQuickSync() {
        Task {
            if !isEnabled {
                setEnabled(true)
            } else {
                await syncAllPeers()
            }
        }
    }

    /// "just now", "2 min ago", "3 days ago".
    static func relativeAge(_ date: Date, now: Date) -> String {
        let seconds = now.timeIntervalSince(date)
        if seconds < 60 { return "just now" }
        if seconds < 3600 { return "\(Int(seconds / 60)) min ago" }
        if seconds < 86_400 { return "\(Int(seconds / 3600)) h ago" }
        let days = Int(seconds / 86_400)
        return days == 1 ? "yesterday" : "\(days) days ago"
    }

    /// A few words for the row of the peer.
    private static func describe(_ error: Error) -> String {
        switch error {
        case SyncTransportError.timedOut:
            return "No answer"
        case SyncTransportError.unreachable:
            return "Not listening"
        case SyncTransportError.noReply:
            return "Refused: other passphrase or clock"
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
        /// Out of the box: on, without a passphrase.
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
        if demo == .off {
            isEnabled = false
            listener = .off
            passphrase = ""
            aemetKey = ""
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
        guard demo != .empty else { return }

        passphrase = demo == .blank ? "" : "kq7hd-m3wpx-8ctne-v52bj-yfa9r"
        aemetKey = "eyJhbGciOiJIUzI1NiJ9.demo"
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
