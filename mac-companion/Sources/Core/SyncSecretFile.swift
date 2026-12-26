// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// What came out of looking for a secret where versions before 1.5 kept it: the login keychain.
enum LegacySecret: Equatable, Sendable {
    case found(String)
    case missing
    /// The user said no. They are not asked again.
    case denied
    /// The keychain is locked, or doesn't answer for now: worth another try the next time the app opens.
    case unavailable
}

/// The passphrase and the API keys, in a JSON file that only the user can read (0600).
///
/// The keychain ties what it keeps to the signature of the app. A build that is signed ad hoc has a new one each
/// time, and macOS then asks for the password of the user again. A file has no such ties.
final class FileSecretStore: SyncSecretStore, @unchecked Sendable {
    static let fileName = "sync-secrets.json"
    /// Hard file-size cap (128 KB) preventing OOM when reading a corrupted secrets file.
    static let maxFileBytes = 128 * 1024

    /// `~/Library/Application Support/SkysplitBar/sync-secrets.json`
    static var defaultFile: URL {
        let directory = AccuracyStore.defaultDirectory
            ?? URL(fileURLWithPath: NSHomeDirectory(), isDirectory: true)
                .appendingPathComponent("Library/Application Support/SkysplitBar")
        return directory.appendingPathComponent(fileName)
    }

    private struct Contents: Codable, Equatable {
        var passphrase: String?
        var apiKeys: [String: String]?
        /// The keychain was looked at once. Without this, a key that the user removes would come back from there.
        var importedFromKeychain: Bool?
    }

    private let file: URL
    private let legacy: (@Sendable (String) -> LegacySecret)?
    private let lock = NSLock()
    /// Nil until the first read.
    private var loaded: Contents?

    /// - Parameter legacy: looks for a secret in the keychain, given its account. Only called on the first read, when
    ///   the file has no AEMET key and nothing was taken from the keychain yet. It may take as long as the user does.
    init(file: URL, legacy: (@Sendable (String) -> LegacySecret)? = nil) {
        self.file = file
        self.legacy = legacy
    }

    // MARK: SyncSecretStore

    func secret(for account: String) -> String? {
        lock.lock()
        defer { lock.unlock() }
        let contents = load()
        switch account {
        case SyncSecretAccount.passphrase: return contents.passphrase
        case SyncSecretAccount.apiKeys: return contents.apiKeys.flatMap(Self.encode)
        default: return nil
        }
    }

    @discardableResult
    func setSecret(_ value: String?, for account: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        var contents = load()
        let value = (value?.isEmpty ?? true) ? nil : value
        switch account {
        case SyncSecretAccount.passphrase:
            contents.passphrase = value
        case SyncSecretAccount.apiKeys:
            let keys = value.flatMap(Self.decode)
            // Something that is not a list of keys must not erase those there are.
            guard value == nil || keys != nil else { return false }
            contents.apiKeys = keys
        default:
            return false
        }
        // Even if it can't be saved, it is good until the app quits.
        loaded = contents
        return write(contents)
    }

    // MARK: File

    private func load() -> Contents {
        if let loaded { return loaded }
        var contents = Contents()
        var recoveredCorruptFile = false
        if FileManager.default.fileExists(atPath: file.path) {
            // A file that was restored or copied may have lost its permissions.
            chmod(file.path, 0o600)
            let size = (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            if size > Self.maxFileBytes {
                recoveredCorruptFile = true
            } else if let rawData = try? Data(contentsOf: file) {
                let data = NetworkSecurity.stripUTF8BOM(rawData)
                if let decoded = try? JSONDecoder().decode(Contents.self, from: data) {
                    contents = decoded
                } else if let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
                    // Salvage valid top-level fields independently so one corrupt section never wipes valid secrets.
                    if let pass = obj["passphrase"] as? String, !pass.isEmpty {
                        contents.passphrase = pass
                    }
                    if let rawKeys = obj["apiKeys"] as? [String: Any] {
                        var salvagedKeys: [String: String] = [:]
                        for (k, v) in rawKeys {
                            if let str = v as? String, !k.isEmpty, !str.isEmpty {
                                salvagedKeys[k] = str
                            }
                        }
                        if !salvagedKeys.isEmpty {
                            contents.apiKeys = salvagedKeys
                        }
                    }
                    if let imported = obj["importedFromKeychain"] as? Bool {
                        contents.importedFromKeychain = imported
                    }
                    recoveredCorruptFile = true
                } else {
                    recoveredCorruptFile = true
                }
            }
            if recoveredCorruptFile {
                // Corrupt or oversized secrets file: heal cleanly while preserving any salvaged fields.
                if contents.importedFromKeychain == nil {
                    contents.importedFromKeychain = true
                }
                write(contents)
            }
        }
        if let legacy, contents.importedFromKeychain != true, contents.apiKeys?[SyncAPIKeys.aemet] == nil {
            takeLegacySecrets(into: &contents, from: legacy)
            write(contents)
        }
        loaded = contents
        return contents
    }

    /// What the file has already is more recent, and stays.
    private func takeLegacySecrets(into contents: inout Contents, from legacy: (String) -> LegacySecret) {
        let keys = legacy(SyncSecretAccount.apiKeys)
        if case let .found(text) = keys, let found = Self.decode(text) {
            let merged = found.merging(contents.apiKeys ?? [:]) { _, kept in kept }
            contents.apiKeys = merged.isEmpty ? nil : merged
        }
        let passphrase = legacy(SyncSecretAccount.passphrase)
        if case let .found(text) = passphrase, contents.passphrase == nil, !text.isEmpty {
            contents.passphrase = text
        }
        if keys != .unavailable, passphrase != .unavailable { contents.importedFromKeychain = true }
    }

    /// The file is never readable by others, not even while it is written, and never half written.
    @discardableResult
    private func write(_ contents: Contents) -> Bool {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        guard let data = try? encoder.encode(contents) else { return false }
        let directory = file.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)

        let draft = directory.appendingPathComponent(".\(Self.fileName).\(UUID().uuidString)")
        let descriptor = open(draft.path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0o600)
        guard descriptor >= 0 else { return false }
        let handle = FileHandle(fileDescriptor: descriptor, closeOnDealloc: true)
        do {
            try handle.write(contentsOf: data)
            try handle.synchronize()
            try handle.close()
        } catch {
            unlink(draft.path)
            return false
        }
        guard rename(draft.path, file.path) == 0 else {
            unlink(draft.path)
            return false
        }
        return true
    }

    // MARK: Keys

    private static func decode(_ text: String) -> [String: String]? {
        try? JSONDecoder().decode([String: String].self, from: Data(text.utf8))
    }

    private static func encode(_ keys: [String: String]) -> String? {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        return (try? encoder.encode(keys)).map { String(decoding: $0, as: UTF8.self) }
    }
}

/// Whether private API keys may go to a device, or be taken from it.
enum SyncKeyPolicy {
    /// Without a passphrase, the key that encrypts is the same in every copy of Skysplit. What keeps a sync private
    /// is then Tailscale, so API keys stay strictly restricted to verified connected Tailscale peer IPs
    /// (`100.64.0.0/10` or `fd7a:115c:a1e0::/48`) while a local Tailscale interface is actually up.
    ///
    /// Unresolved hostnames (including `.ts.net` DNS names) are NEVER trusted blindly without verifying the actual
    /// connected socket IP address first.
    ///
    /// - Parameters:
    ///   - host: the verified connected peer IP address (e.g. from `NWConnection.currentPath?.remoteEndpoint`).
    ///   - isTailscaleUp: must reflect an active local Tailscale interface (`TailscaleNetwork.localAddress() != nil`).
    static func allowsKeys(isOn: Bool, hasPassphrase: Bool, host: String?, isTailscaleUp: Bool) -> Bool {
        guard isOn else { return false }
        if hasPassphrase { return true }
        guard isTailscaleUp, let host else { return false }
        return isTailnetIP(host)
    }

    /// Strictly checks whether `host` is a literal Tailscale IP (`100.64.0.0/10` or `fd7a:115c:a1e0::/48`).
    /// Rejects unresolved hostnames (including `.ts.net`) so DNS spoofing or captive portals cannot leak API keys.
    static func isTailnetIP(_ host: String) -> Bool {
        TailscaleNetwork.isTailscaleIP(host)
    }

    /// True for Tailscale IPs (`100.64.0.0/10`, `fd7a:115c:a1e0::/48`) or MagicDNS `.ts.net` names (UI display only;
    /// never used to authorize blank-passphrase API key transmission without verifying the connected socket IP).
    static func isTailnetHostNameOrIP(_ host: String) -> Bool {
        let trimmed = host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let clean = trimmed.hasSuffix(".") ? String(trimmed.dropLast()) : trimmed
        if isTailnetIP(clean) { return true }
        return clean.hasSuffix(".ts.net") && clean.count > ".ts.net".count
    }
}
