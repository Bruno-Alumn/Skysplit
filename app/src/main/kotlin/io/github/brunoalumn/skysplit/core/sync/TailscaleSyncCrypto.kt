package io.github.brunoalumn.skysplit.core.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor
import kotlin.io.encoding.Base64

/**
 * Failure reasons when sealing, opening, or validating Tailscale Sync frames.
 */
class SyncCryptoException(
    val reason: Reason,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Reason {
        FRAME_TOO_LARGE,
        MALFORMED_FRAME,
        AUTHENTICATION_FAILED,
        MALFORMED_ENVELOPE,
        UNSUPPORTED_VERSION,
        CLOCK_SKEW,
        REPLAYED,
        UNEXPECTED_REPLY,
    }
}

/**
 * 256-bit AES key derived from a Tailscale Sync passphrase via PBKDF2-HMAC-SHA256.
 * [toString] is redacted so key material is never accidentally logged.
 */
class SyncKey internal constructor(bytes: ByteArray) {
    internal val spec: SecretKeySpec = SecretKeySpec(bytes.copyOf(), "AES")

    internal fun encodedHex(): String = spec.encoded.joinToString("") { "%02x".format(it) }

    override fun toString(): String = "SyncKey(redacted)"
}

/**
 * Encrypted envelope carried inside an `SKS1:` wire frame.
 *
 * Matches `mac-companion/Sources/Core/SyncCrypto.swift` byte for byte:
 * - `re` and `bundle` are omitted from JSON when null (`SyncBundle.JSON` has `explicitNulls = false`).
 * - Replies set `id = "re:" + request.id` (matching macOS & Android v1.9.0); [re] is also supported for peers that send it.
 */
@Serializable
data class SyncEnvelope(
    val v: Int = VERSION,
    val id: String = "",
    val ts: Long = 0L,
    val from: String = "",
    val type: String = "",
    val re: String? = null,
    val bundle: SyncBundle? = null,
) {
    fun answer(
        type: String,
        from: String,
        nowMillis: Long,
        bundle: SyncBundle? = null,
    ): SyncEnvelope = SyncEnvelope(
        v = VERSION,
        id = REPLY_PREFIX + id,
        ts = nowMillis,
        from = from,
        type = type,
        re = null,
        bundle = bundle,
    )

    companion object {
        const val VERSION = 1
        const val TYPE_PING = "PING"
        const val TYPE_PONG = "PONG"
        const val TYPE_SYNC_EXCHANGE = "SYNC_EXCHANGE"
        const val TYPE_SYNC_ACK = "SYNC_ACK"
        const val REPLY_PREFIX = "re:"
    }
}

/**
 * Tailscale Sync wire encryption, byte-for-byte compatible with `mac-companion/Sources/Core/SyncCrypto.swift`.
 *
 * Wire frame format (one frame per line):
 * `SKS1:<base64(nonce12 || ciphertext || tag16)>`
 *
 * Key derivation:
 * PBKDF2-HMAC-SHA256, salt `"skysplit-tailscale-sync-v1"`, 100,000 iterations, 32-byte key.
 * Blank passphrase defaults to `"skysplit-tailnet-default-v1"`.
 */
object TailscaleSyncCrypto {
    const val PORT: Int = 47835
    const val BONJOUR_TYPE: String = "_skysplit-sync._tcp"
    const val NSD_SERVICE_TYPE: String = "_skysplit-sync._tcp."

    const val FRAME_PREFIX: String = "SKS1:"
    /** Strict 512 KB cap enforced before Base64 decoding or buffering to prevent OOM DoS. */
    const val MAX_FRAME_BYTES: Int = 512 * 1024
    const val MAX_ENVELOPE_ID_LENGTH: Int = 128
    const val DEFAULT_PASSPHRASE: String = "skysplit-tailnet-default-v1"
    const val SALT: String = "skysplit-tailscale-sync-v1"
    const val ITERATIONS: Int = 100_000
    const val KEY_BYTES: Int = 32
    const val NONCE_BYTES: Int = 12
    const val TAG_BYTES: Int = 16

    private const val HMAC_ALG = "HmacSHA256"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"

    /** Unambiguous characters (no 0, 1, l, o) matching `SyncCrypto.swift` (125 bits in 5×5 groups). */
    private const val PASSPHRASE_ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"
    private const val PASSPHRASE_GROUPS = 5
    private const val PASSPHRASE_GROUP_LENGTH = 5

    private val secureRandom = SecureRandom()
    private val standardBase64 = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

    /**
     * Derives the 256-bit AES sync key from [passphrase] (blank -> [DEFAULT_PASSPHRASE]).
     * Cache the returned [SyncKey] while the passphrase is unchanged.
     */
    fun deriveKey(passphrase: String): SyncKey {
        val effective = if (passphrase.isBlank()) DEFAULT_PASSPHRASE else passphrase
        val saltBytes = SALT.toByteArray(Charsets.UTF_8)
        val derived = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec(effective.toCharArray(), saltBytes, ITERATIONS, KEY_BYTES * 8))
                .encoded
        } catch (_: GeneralSecurityException) {
            // API 24-25 fallback where PBKDF2WithHmacSHA256 is absent from the JCA provider.
            pbkdf2HmacSha256(effective.toByteArray(Charsets.UTF_8), saltBytes, ITERATIONS)
        }
        return SyncKey(derived)
    }

    /**
     * Pure HMAC-SHA256 PBKDF2 for a single 32-byte block (API 24-25 fallback & unit-testable).
     */
    internal fun pbkdf2HmacSha256(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        val mac = Mac.getInstance(HMAC_ALG)
        val keyBytes = if (password.isEmpty()) ByteArray(1) else password
        mac.init(SecretKeySpec(keyBytes, HMAC_ALG))
        val saltBlock = ByteArray(salt.size + 4)
        salt.copyInto(saltBlock)
        saltBlock[salt.size + 3] = 1
        var u = mac.doFinal(saltBlock)
        val result = u.copyOf()
        repeat(iterations - 1) {
            u = mac.doFinal(u)
            for (i in result.indices) {
                result[i] = result[i] xor u[i]
            }
        }
        return result
    }

    /**
     * Exact UTF-8 byte length of an `SKS1:` wire frame sealing [plaintextUtf8Bytes] plaintext bytes
     * (`"SKS1:"` + standard Base64 of `nonce12 || ciphertext || tag16`, zero AES-GCM padding).
     */
    fun sealedFrameByteLength(plaintextUtf8Bytes: Int): Int {
        if (plaintextUtf8Bytes < 0) return Int.MAX_VALUE
        val combined = NONCE_BYTES.toLong() + plaintextUtf8Bytes.toLong() + TAG_BYTES.toLong()
        val base64Len = ((combined + 2L) / 3L) * 4L
        val total = FRAME_PREFIX.length.toLong() + base64Len
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Encrypts [plaintext] bytes into an `SKS1:` frame without trailing newline.
     * [nonce] must be random in production; only pass a fixed 12-byte nonce in deterministic tests.
     */
    fun seal(
        key: SyncKey,
        plaintext: ByteArray,
        nonce: ByteArray = ByteArray(NONCE_BYTES).also(secureRandom::nextBytes),
    ): String {
        require(nonce.size == NONCE_BYTES) { "Nonce must be exactly $NONCE_BYTES bytes" }
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key.spec, GCMParameterSpec(TAG_BYTES * 8, nonce))
        val cipherAndTag = cipher.doFinal(plaintext)
        val combined = ByteArray(NONCE_BYTES + cipherAndTag.size)
        nonce.copyInto(combined, destinationOffset = 0)
        cipherAndTag.copyInto(combined, destinationOffset = NONCE_BYTES)
        val frame = FRAME_PREFIX + Base64.Default.encode(combined)
        if (frame.length > MAX_FRAME_BYTES) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.FRAME_TOO_LARGE,
                "Sealed sync frame exceeded $MAX_FRAME_BYTES bytes",
            )
        }
        return frame
    }

    /** Encrypts UTF-8 [plaintext] into an `SKS1:` frame without trailing newline. */
    fun seal(
        key: SyncKey,
        plaintext: String,
        nonce: ByteArray = ByteArray(NONCE_BYTES).also(secureRandom::nextBytes),
    ): String = seal(key, plaintext.toByteArray(Charsets.UTF_8), nonce)

    /**
     * Decrypts and authenticates an `SKS1:` frame, accepting both standard and URL-safe Base64
     * with or without padding. Enforces [MAX_FRAME_BYTES] before Base64 decoding to prevent OOM DoS.
     */
    fun open(key: SyncKey, frame: String): ByteArray {
        if (frame.length > MAX_FRAME_BYTES) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.FRAME_TOO_LARGE,
                "Sync frame exceeded $MAX_FRAME_BYTES bytes",
            )
        }
        val line = frame.trim()
        if (line.toByteArray(Charsets.UTF_8).size > MAX_FRAME_BYTES) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.FRAME_TOO_LARGE,
                "Sync frame exceeded $MAX_FRAME_BYTES bytes",
            )
        }
        if (!line.startsWith(FRAME_PREFIX)) {
            throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED_FRAME, "Missing SKS1: prefix")
        }
        val payload = line.substring(FRAME_PREFIX.length)
            .replace('-', '+')
            .replace('_', '/')
        val combined = try {
            standardBase64.decode(payload)
        } catch (e: IllegalArgumentException) {
            throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED_FRAME, "Invalid Base64 payload", e)
        }
        if (combined.size < NONCE_BYTES + TAG_BYTES) {
            throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED_FRAME, "Frame shorter than nonce + tag")
        }
        return try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key.spec, GCMParameterSpec(TAG_BYTES * 8, combined, 0, NONCE_BYTES))
            cipher.doFinal(combined, NONCE_BYTES, combined.size - NONCE_BYTES)
        } catch (e: GeneralSecurityException) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.AUTHENTICATION_FAILED,
                "Passphrase mismatch or tampered frame",
                e,
            )
        }
    }

    /**
     * Decrypts and authenticates an `SKS1:` frame into a strict UTF-8 string, rejecting malformed
     * byte sequences with [SyncCryptoException.Reason.MALFORMED_ENVELOPE].
     */
    fun openString(key: SyncKey, frame: String): String {
        val bytes = open(key, frame)
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.MALFORMED_ENVELOPE,
                "Invalid UTF-8 payload in sync frame",
                e,
            )
        }
    }

    /** Generates 16 random bytes as 32 lowercase hex characters for [SyncEnvelope.id]. */
    fun randomId(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        val hexChars = "0123456789abcdef"
        val out = CharArray(32)
        for (i in 0 until 16) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(out)
    }

    /**
     * Generates a human-friendly 125-bit passphrase in 5 groups of 5 unambiguous characters,
     * e.g. `"k7qf2-m9xrt-4hj8w-plc3d-8vbn2"`.
     */
    fun generatePassphrase(): String {
        val out = StringBuilder(PASSPHRASE_GROUPS * PASSPHRASE_GROUP_LENGTH + PASSPHRASE_GROUPS - 1)
        for (group in 0 until PASSPHRASE_GROUPS) {
            if (group > 0) out.append('-')
            for (j in 0 until PASSPHRASE_GROUP_LENGTH) {
                out.append(PASSPHRASE_ALPHABET[secureRandom.nextInt(PASSPHRASE_ALPHABET.length)])
            }
        }
        return out.toString()
    }
}

/**
 * Rejects frames outside the 15-minute clock skew window and previously seen envelope IDs.
 * Thread-safe for concurrent listener connections.
 */
class SyncReplayGuard(
    private val maxClockSkewMillis: Long = MAX_CLOCK_SKEW_MILLIS,
    maxRemembered: Int = MAX_REMEMBERED,
) {
    private val effectiveMaxRemembered: Int = maxRemembered.coerceAtLeast(1)

    // Insertion-ordered map so bounded eviction always removes the oldest-admitted entry in O(1),
    // preventing attacker-controlled future timestamps from evicting legitimate recent IDs.
    private val seen = LinkedHashMap<String, Long>(64, 0.75f, false)

    @Synchronized
    internal fun size(): Int = seen.size

    @Synchronized
    fun prune(nowMillis: Long): Int {
        val pruneWindow = if (maxClockSkewMillis > Long.MAX_VALUE / 2L) Long.MAX_VALUE else maxClockSkewMillis * 2L
        var removed = 0
        val iterator = seen.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (!isWithinWindow(nowMillis = nowMillis, timestampMillis = entry.value, windowMillis = pruneWindow)) {
                iterator.remove()
                removed++
            }
        }
        return removed
    }

    @Synchronized
    fun admit(envelope: SyncEnvelope, nowMillis: Long) {
        admit(id = envelope.id, sentAtMillis = envelope.ts, nowMillis = nowMillis)
    }

    @Synchronized
    fun admit(id: String, sentAtMillis: Long, nowMillis: Long) {
        if (!isWithinWindow(nowMillis = nowMillis, timestampMillis = sentAtMillis, windowMillis = maxClockSkewMillis)) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.CLOCK_SKEW,
                "Envelope timestamp outside ${maxClockSkewMillis}ms clock window",
            )
        }
        if (id.isEmpty() || id.length > TailscaleSyncCrypto.MAX_ENVELOPE_ID_LENGTH || id.any(Character::isISOControl)) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.MALFORMED_ENVELOPE,
                "Invalid envelope id",
            )
        }
        prune(nowMillis)
        if (seen.containsKey(id)) {
            throw SyncCryptoException(SyncCryptoException.Reason.REPLAYED, "Duplicate envelope id")
        }
        while (seen.size >= effectiveMaxRemembered) {
            val oldestKey = seen.keys.firstOrNull() ?: break
            seen.remove(oldestKey)
        }
        seen[id] = sentAtMillis
    }

    companion object {
        /** 15 minutes in milliseconds, matching `mac-companion` and Android v1.9.0. */
        const val MAX_CLOCK_SKEW_MILLIS: Long = 900_000L
        const val MAX_REMEMBERED: Int = 4096

        /**
         * Overflow-safe check that `|nowMillis - timestampMillis| <= windowMillis`.
         * Avoids signed `Long` subtraction overflow when `timestampMillis` is near `Long.MIN_VALUE` / `Long.MAX_VALUE`.
         */
        internal fun isWithinWindow(nowMillis: Long, timestampMillis: Long, windowMillis: Long): Boolean {
            if (windowMillis < 0L) return false
            val diff = if (nowMillis >= timestampMillis) {
                val d = nowMillis - timestampMillis
                if (d < 0L) return false
                d
            } else {
                val d = timestampMillis - nowMillis
                if (d < 0L) return false
                d
            }
            return diff <= windowMillis
        }
    }
}

/**
 * Stateful Tailscale Sync protocol session for sealing requests, validating replies,
 * and answering incoming peer frames with replay and clock-skew protection.
 */
class SyncSession(
    val key: SyncKey,
    val deviceName: String,
    private val replayGuard: SyncReplayGuard = SyncReplayGuard(),
) {
    constructor(passphrase: String, deviceName: String) : this(
        key = TailscaleSyncCrypto.deriveKey(passphrase),
        deviceName = deviceName,
    )

    /** Seals [envelope] as an `SKS1:` wire frame. */
    fun seal(
        envelope: SyncEnvelope,
        nonce: ByteArray? = null,
    ): String {
        val json = SyncBundle.JSON.encodeToString(SyncEnvelope.serializer(), envelope)
        return if (nonce != null) {
            TailscaleSyncCrypto.seal(key, json, nonce)
        } else {
            TailscaleSyncCrypto.seal(key, json)
        }
    }

    /** Decrypts and parses [frame] into a [SyncEnvelope] without checking clock skew or replays. */
    fun open(frame: String): SyncEnvelope {
        val plaintext = TailscaleSyncCrypto.openString(key, frame)
        val root = try {
            SyncBundle.JSON.parseToJsonElement(plaintext)
        } catch (e: Exception) {
            throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED_ENVELOPE, "Invalid envelope JSON", e)
        }
        val obj = root as? JsonObject
            ?: throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED_ENVELOPE, "Envelope must be a JSON object")

        val versionElem = obj["v"]
        val version = when {
            versionElem == null || versionElem is JsonNull -> SyncEnvelope.VERSION
            else -> (versionElem as? JsonPrimitive)?.intOrNull
                ?: throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED_ENVELOPE, "Invalid envelope version field")
        }
        if (version != SyncEnvelope.VERSION) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.UNSUPPORTED_VERSION,
                "Unsupported envelope version: $version",
            )
        }

        val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED_ENVELOPE, "Missing envelope id")
        if (id.isEmpty() || id.length > TailscaleSyncCrypto.MAX_ENVELOPE_ID_LENGTH || id.any(Character::isISOControl)) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.MALFORMED_ENVELOPE,
                "Invalid envelope id",
            )
        }

        val ts = (obj["ts"] as? JsonPrimitive)?.longOrNull
            ?: throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED_ENVELOPE, "Missing envelope timestamp")
        val from = (obj["from"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.filterNot(Character::isISOControl)?.trim()?.take(120).orEmpty()
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED_ENVELOPE, "Missing envelope type")
        val re = (obj["re"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { it.length <= TailscaleSyncCrypto.MAX_ENVELOPE_ID_LENGTH && it.none(Character::isISOControl) }

        val bundleElem = obj["bundle"]
        val bundle = if (bundleElem == null || bundleElem is JsonNull) {
            null
        } else {
            SyncBundle.decodeFromJsonElement(bundleElem).also { it.validateSchemaVersion() }
        }

        return SyncEnvelope(
            v = version,
            id = id,
            ts = ts,
            from = from,
            type = type,
            re = re,
            bundle = bundle,
        )
    }

    /** Creates and seals a request envelope (`PING` or `SYNC_EXCHANGE`), trimming accuracy if needed to stay `<= 512 KB`. */
    fun createRequest(
        type: String,
        bundle: SyncBundle? = null,
        nowMillis: Long,
    ): Pair<String, SyncEnvelope> {
        val requestId = TailscaleSyncCrypto.randomId()
        val fittedBundle = bundle?.fittedForSealedFrame(
            envelopeId = requestId,
            fromDevice = deviceName,
            envelopeType = type,
            nowMillis = nowMillis,
        )
        val envelope = SyncEnvelope(
            v = SyncEnvelope.VERSION,
            id = requestId,
            ts = nowMillis,
            from = deviceName,
            type = type,
            bundle = fittedBundle,
        )
        return seal(envelope) to envelope
    }

    /** Opens and validates the peer's reply frame to [request]. */
    fun openReply(
        frame: String,
        request: SyncEnvelope,
        nowMillis: Long,
    ): SyncEnvelope {
        val reply = open(frame)
        if (!SyncReplayGuard.isWithinWindow(nowMillis = nowMillis, timestampMillis = reply.ts, windowMillis = SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS)) {
            throw SyncCryptoException(SyncCryptoException.Reason.CLOCK_SKEW, "Reply outside clock skew window")
        }
        val expectedType = when (request.type) {
            SyncEnvelope.TYPE_PING -> SyncEnvelope.TYPE_PONG
            else -> SyncEnvelope.TYPE_SYNC_ACK
        }
        val matchesId = reply.id == SyncEnvelope.REPLY_PREFIX + request.id || reply.re == request.id
        if (!matchesId || reply.type != expectedType) {
            throw SyncCryptoException(SyncCryptoException.Reason.UNEXPECTED_REPLY, "Unexpected reply type or id")
        }
        return reply
    }

    /** Opens an incoming peer request, enforcing clock-skew and replay protection. */
    fun receiveRequest(frame: String, nowMillis: Long): SyncEnvelope {
        val envelope = open(frame)
        replayGuard.admit(envelope, nowMillis)
        return envelope
    }

    /**
     * Handles an incoming peer frame and returns the sealed response frame, or null when the
     * frame must be silently dropped (wrong passphrase, replayed, skewed clock, or unknown type).
     */
    fun answer(
        frame: String,
        nowMillis: Long,
        onExchange: (remoteBundle: SyncBundle, fromDevice: String) -> SyncBundle,
    ): String? {
        val request = runCatching { receiveRequest(frame, nowMillis) }.getOrNull() ?: return null
        val reply = when (request.type) {
            SyncEnvelope.TYPE_PING -> request.answer(
                type = SyncEnvelope.TYPE_PONG,
                from = deviceName,
                nowMillis = nowMillis,
            )
            SyncEnvelope.TYPE_SYNC_EXCHANGE -> {
                val merged = onExchange(request.bundle ?: SyncBundle(), request.from)
                val fitted = merged.fittedForSealedFrame(
                    envelopeId = SyncEnvelope.REPLY_PREFIX + request.id,
                    fromDevice = deviceName,
                    envelopeType = SyncEnvelope.TYPE_SYNC_ACK,
                    nowMillis = nowMillis,
                )
                request.answer(
                    type = SyncEnvelope.TYPE_SYNC_ACK,
                    from = deviceName,
                    nowMillis = nowMillis,
                    bundle = fitted,
                )
            }
            else -> return null
        }
        return runCatching { seal(reply) }.getOrNull()
    }
}
