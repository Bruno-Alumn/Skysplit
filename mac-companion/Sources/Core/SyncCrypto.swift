// SPDX-License-Identifier: LGPL-3.0-only
import CommonCrypto
import CryptoKit
import Foundation

/// Why a frame was not accepted, or could not be made.
enum SyncCryptoError: Error, Equatable {
    case keyDerivationFailed
    /// Not `SKS1:` followed by base64 of at least a nonce and a tag.
    case malformedFrame
    /// The passphrase is not the same on both sides, or the frame was altered on its way.
    case authenticationFailed
    case malformedEnvelope
    case unsupportedVersion
    /// The clocks of the two devices are more than 15 minutes apart, or the frame is an old one.
    case clockSkew
    /// A frame with this id was already received.
    case replayed
    /// The answer is not the one to what was asked.
    case unexpectedReply
}

/// The wire format of Tailscale Sync, shared byte for byte with Skysplit for Android:
/// `SKS1:<base64(nonce12 || ciphertext || tag16)>`, one frame per line.
enum SyncCrypto {
    static let port: UInt16 = 47835
    static let bonjourType = "_skysplit-sync._tcp"
    static let framePrefix = "SKS1:"
    /// Hard byte bound on incoming and outgoing wire frames (512 KB) to prevent OOM DoS.
    static let maxFrameBytes = 512 * 1024

    /// What the key is made from when no passphrase is set, so that devices of a tailnet sync without typing
    /// anything. It is the same in every copy of Skysplit, on Android too: it hides nothing by itself, and what
    /// keeps such a sync private is Tailscale.
    static let defaultPassphrase = "skysplit-tailnet-default-v1"

    static let salt = "skysplit-tailscale-sync-v1"
    static let iterations = 100_000
    static let keyLength = 32
    static let nonceLength = 12
    static let tagLength = 16

    /// PBKDF2 with HMAC-SHA256. Takes about 50 ms: derive once per passphrase, not once per frame.
    ///
    /// - Parameter passphrase: blank stands for `defaultPassphrase`.
    static func deriveKey(passphrase: String) throws -> SymmetricKey {
        let isBlank = passphrase.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let password = Array((isBlank ? defaultPassphrase : passphrase).utf8)
        let salt = Array(Self.salt.utf8)
        var derived = [UInt8](repeating: 0, count: keyLength)
        let status = password.withUnsafeBufferPointer { passwordBytes in
            passwordBytes.withMemoryRebound(to: CChar.self) { passwordChars in
                CCKeyDerivationPBKDF(
                    CCPBKDFAlgorithm(kCCPBKDF2),
                    passwordChars.baseAddress, passwordChars.count,
                    salt, salt.count,
                    CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256),
                    UInt32(iterations),
                    &derived, derived.count
                )
            }
        }
        guard status == kCCSuccess else { throw SyncCryptoError.keyDerivationFailed }
        return SymmetricKey(data: derived)
    }

    /// - Parameter nonce: random unless given. Only tests give one.
    /// - Returns: the frame, without the newline that ends it on the wire.
    static func seal(_ plaintext: Data, key: SymmetricKey, nonce: AES.GCM.Nonce = AES.GCM.Nonce()) throws -> String {
        let box = try AES.GCM.seal(plaintext, using: key, nonce: nonce)
        // With a 12-byte nonce, `combined` is exactly nonce || ciphertext || tag.
        guard let combined = box.combined else { throw SyncCryptoError.malformedFrame }
        let frame = framePrefix + combined.base64EncodedString()
        guard frame.utf8.count <= maxFrameBytes else { throw SyncCryptoError.malformedFrame }
        return frame
    }

    static func open(_ frame: String, key: SymmetricKey) throws -> Data {
        guard frame.utf8.count <= maxFrameBytes else { throw SyncCryptoError.malformedFrame }
        let line = frame.trimmingCharacters(in: .whitespacesAndNewlines)
        guard line.hasPrefix(framePrefix) else { throw SyncCryptoError.malformedFrame }
        guard
            let combined = decodeBase64(String(line.dropFirst(framePrefix.count))),
            combined.count >= nonceLength + tagLength,
            let box = try? AES.GCM.SealedBox(combined: combined)
        else { throw SyncCryptoError.malformedFrame }
        do {
            return try AES.GCM.open(box, using: key)
        } catch {
            throw SyncCryptoError.authenticationFailed
        }
    }

    /// Frames are written with the standard alphabet and padding. The URL-safe alphabet and missing padding are
    /// read too, as base64 encoders don't all agree.
    private static func decodeBase64(_ text: String) -> Data? {
        var standard = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while standard.count % 4 != 0 { standard.append("=") }
        return Data(base64Encoded: standard)
    }

    /// 16 random bytes in hexadecimal, for the id of an envelope.
    static func randomID() -> String {
        var generator = SystemRandomNumberGenerator()
        return (0..<16).map { _ in String(format: "%02x", UInt8.random(in: .min ... .max, using: &generator)) }.joined()
    }

    /// 125 bits in five groups that are easy to type on a phone: no 0, 1, l or o.
    static func generatePassphrase() -> String {
        let alphabet = Array("abcdefghijkmnpqrstuvwxyz23456789")
        var generator = SystemRandomNumberGenerator()
        return (0..<5).map { _ in
            String((0..<5).map { _ in alphabet[Int.random(in: 0..<alphabet.count, using: &generator)] })
        }.joined(separator: "-")
    }

    /// Exact UTF-8 byte length of a sealed `SKS1:` frame for a plaintext payload of `plaintextBytes` bytes.
    static func sealedFrameByteCount(plaintextBytes: Int) -> Int {
        let combined = nonceLength + max(plaintextBytes, 0) + tagLength
        let base64Len = ((combined + 2) / 3) * 4
        return framePrefix.utf8.count + base64Len
    }

    static func milliseconds(_ date: Date = Date()) -> Int64 {
        AccuracyEngine.safeEpochMillis(date) ?? 0
    }
}

// MARK: - Envelope

/// What is encrypted in a frame.
struct SyncEnvelope: Codable, Equatable, Sendable {
    static let version = 1
    static let exchange = "SYNC_EXCHANGE"
    static let acknowledgement = "SYNC_ACK"
    static let ping = "PING"
    static let pong = "PONG"
    static let replyPrefix = "re:"

    var v: Int
    var id: String
    /// When it was sent, in milliseconds since 1970.
    var ts: Int64
    /// Name of the device that sent it.
    var from: String
    var type: String
    /// Optional request id reference accepted from Android peers alongside `id == "re:" + request.id`.
    var re: String?
    /// Left out of `PING` and `PONG`.
    var bundle: SyncBundle?

    init(
        id: String = SyncCrypto.randomID(),
        ts: Int64,
        from: String,
        type: String,
        re: String? = nil,
        bundle: SyncBundle? = nil
    ) {
        v = Self.version
        self.id = id
        self.ts = ts
        self.from = from
        self.type = type
        self.re = re
        self.bundle = bundle
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        v = try container.decode(Int.self, forKey: .v)
        id = try container.decode(String.self, forKey: .id)
        ts = try container.decode(Int64.self, forKey: .ts)
        from = (try? container.decodeIfPresent(String.self, forKey: .from)) ?? ""
        type = try container.decode(String.self, forKey: .type)
        re = try? container.decodeIfPresent(String.self, forKey: .re)
        bundle = try? container.decodeIfPresent(SyncBundle.self, forKey: .bundle)
    }
}

// MARK: - Replays

/// Refuses frames that are too old, too far in the future, or that were already received.
struct SyncReplayGuard: Sendable {
    /// 15 minutes, as on Android.
    static let maxClockSkew: Int64 = 900_000
    /// A flood of valid frames can't make it grow without end.
    static let defaultMaxRemembered = 4096
    /// Maximum length of an envelope id in UTF-8 characters (prevents memory bloat in `seen`).
    static let maxIDLength = 128

    private let maxRemembered: Int
    /// When each id was sent, plus monotonic admission sequence for FIFO eviction (never attacker-controlled `ts`).
    private var seen: [String: (ts: Int64, seq: UInt64)] = [:]
    private var nextSeq: UInt64 = 0

    init(maxRemembered: Int = SyncReplayGuard.defaultMaxRemembered) {
        self.maxRemembered = max(1, maxRemembered)
    }

    var count: Int { seen.count }

    /// Overflow-safe window check: `|ts - now| <= maxSkew` without trapping on `Int64.min` / `Int64.max`.
    static func isWithinClockSkew(_ ts: Int64, now: Int64, maxSkew: Int64 = maxClockSkew) -> Bool {
        let skew = max(maxSkew, 0)
        let lower = now >= Int64.min + skew ? now - skew : Int64.min
        let upper = now <= Int64.max - skew ? now + skew : Int64.max
        return ts >= lower && ts <= upper
    }

    /// Remembers the id when the envelope is accepted.
    mutating func admit(_ envelope: SyncEnvelope, now: Int64) throws {
        guard !envelope.id.isEmpty, envelope.id.count <= Self.maxIDLength else {
            throw SyncCryptoError.malformedEnvelope
        }
        guard Self.isWithinClockSkew(envelope.ts, now: now, maxSkew: Self.maxClockSkew) else {
            throw SyncCryptoError.clockSkew
        }
        // Past twice the window, a frame is refused for its age: its id is no longer needed.
        seen = seen.filter { Self.isWithinClockSkew($0.value.ts, now: now, maxSkew: 2 * Self.maxClockSkew) }
        guard seen[envelope.id] == nil else { throw SyncCryptoError.replayed }
        if seen.count >= maxRemembered, let oldest = seen.min(by: { $0.value.seq < $1.value.seq }) {
            seen[oldest.key] = nil
        }
        nextSeq &+= 1
        seen[envelope.id] = (envelope.ts, nextSeq)
    }
}

// MARK: - Session

/// Seals and opens envelopes with one passphrase. Used for what is asked and for what is answered.
struct SyncSession: Sendable {
    let key: SymmetricKey
    /// Goes in `from`.
    let deviceName: String
    private var replays = SyncReplayGuard()

    init(key: SymmetricKey, deviceName: String) {
        self.key = key
        self.deviceName = deviceName
    }

    init(passphrase: String, deviceName: String) throws {
        self.init(key: try SyncCrypto.deriveKey(passphrase: passphrase), deviceName: deviceName)
    }

    func seal(_ envelope: SyncEnvelope) throws -> String {
        try SyncCrypto.seal(try JSONEncoder().encode(envelope), key: key)
    }

    /// Decrypts a frame without judging its age: `receive` and `reply` do that.
    func open(_ frame: String) throws -> SyncEnvelope {
        let plaintext = try SyncCrypto.open(frame, key: key)
        guard let envelope = try? JSONDecoder().decode(SyncEnvelope.self, from: plaintext) else {
            throw SyncCryptoError.malformedEnvelope
        }
        guard envelope.v == SyncEnvelope.version else { throw SyncCryptoError.unsupportedVersion }
        if let bundle = envelope.bundle, !bundle.hasSupportedSchemaVersion {
            throw SyncCryptoError.unsupportedVersion
        }
        return envelope
    }

    // MARK: Asking

    /// - Returns: the frame to send, and the envelope whose id the answer must carry.
    func request(type: String, bundle: SyncBundle? = nil, now: Int64) throws -> (frame: String, envelope: SyncEnvelope) {
        let fitted = bundle?.fittedToWireFrameLimit(deviceName: deviceName, now: now)
        let envelope = SyncEnvelope(ts: now, from: deviceName, type: type, bundle: fitted)
        return (try seal(envelope), envelope)
    }

    /// Opens the answer to `request`. An answer can't be replayed: its id is the one of a request that is only
    /// made once.
    func reply(_ frame: String, to request: SyncEnvelope, now: Int64) throws -> SyncEnvelope {
        let envelope = try open(frame)
        guard SyncReplayGuard.isWithinClockSkew(envelope.ts, now: now) else { throw SyncCryptoError.clockSkew }
        let expectedType = request.type == SyncEnvelope.ping ? SyncEnvelope.pong : SyncEnvelope.acknowledgement
        let matchesID = envelope.id == SyncEnvelope.replyPrefix + request.id || envelope.re == request.id
        guard matchesID, envelope.type == expectedType else {
            throw SyncCryptoError.unexpectedReply
        }
        return envelope
    }

    // MARK: Answering

    /// Opens what another device asks, once.
    mutating func receive(_ frame: String, now: Int64) throws -> SyncEnvelope {
        let envelope = try open(frame)
        try replays.admit(envelope, now: now)
        return envelope
    }

    /// Answers a frame from another device.
    ///
    /// - Parameter exchange: given the bundle and the name of the other device, returns the merged bundle.
    /// - Returns: the frame to send back. Nil when nothing must be answered: the passphrase is wrong, the frame
    ///   is old or replayed, or it asks for something unknown. Saying why would only help who has no passphrase.
    mutating func answer(_ frame: String, now: Int64, exchange: (SyncBundle, String) -> SyncBundle) -> String? {
        guard let request = try? receive(frame, now: now) else { return nil }
        let reply: SyncEnvelope
        switch request.type {
        case SyncEnvelope.ping:
            reply = SyncEnvelope(
                id: SyncEnvelope.replyPrefix + request.id, ts: now, from: deviceName, type: SyncEnvelope.pong
            )
        case SyncEnvelope.exchange:
            let merged = exchange(request.bundle ?? SyncBundle(), request.from)
                .fittedToWireFrameLimit(deviceName: deviceName, now: now)
            reply = SyncEnvelope(
                id: SyncEnvelope.replyPrefix + request.id, ts: now, from: deviceName,
                type: SyncEnvelope.acknowledgement, bundle: merged
            )
        default:
            return nil
        }
        return try? seal(reply)
    }
}
