/*
 * This file is part of Breezy Weather.
 *
 * Breezy Weather is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Breezy Weather is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Breezy Weather. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.domain.sync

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
import kotlin.math.abs

/**
 * Why a frame of another device was not accepted
 */
class SyncCryptoException(
    val reason: Reason,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Reason {
        /**
         * Not a frame at all
         */
        MALFORMED,

        /**
         * Sealed with another passphrase, or changed on the way
         */
        AUTHENTICATION,

        /**
         * Sent too long ago, or the clock of one of the devices is wrong
         */
        CLOCK,

        /**
         * Already received
         */
        REPLAY,
    }
}

/**
 * Key that both devices get from the passphrase
 */
class SyncKey internal constructor(bytes: ByteArray) {
    internal val spec = SecretKeySpec(bytes, "AES")

    override fun toString(): String = "SyncKey"
}

/**
 * Frames that only devices with the same passphrase can read or write
 *
 * Without a passphrase, all devices use [DEFAULT_PASSPHRASE], so that there is nothing to type. It is in the source
 * code, so it keeps nothing secret by itself: the tailnet, which only has devices of the user, does.
 *
 * A frame is a line: `SKS1:` followed by the Base64, without line breaks, of a random IV of 12 bytes, the ciphertext
 * and the authentication tag of 16 bytes of AES-256-GCM. SkysplitBar for macOS has exactly the same.
 */
object SyncCrypto {
    const val PREFIX = "SKS1:"
    const val SALT = "skysplit-tailscale-sync-v1"

    /**
     * What a blank passphrase stands for. SkysplitBar for macOS has the same: it can’t be changed.
     */
    const val DEFAULT_PASSPHRASE = "skysplit-tailnet-default-v1"
    const val ITERATIONS = 100_000
    const val KEY_BYTES = 32
    const val IV_BYTES = 12
    const val TAG_BYTES = 16

    private const val HMAC = "HmacSHA256"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    /**
     * Letters and digits that can’t be mistaken for one another when they are typed again on another device
     */
    private const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val CODE_GROUPS = 4
    private const val CODE_GROUP_LENGTH = 5

    private val random = SecureRandom()

    /**
     * Padding is written, but not required
     */
    private val base64 = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

    /**
     * Takes a while, on purpose: the result must be kept as long as the passphrase is the same
     *
     * @param passphrase blank for [DEFAULT_PASSPHRASE]
     */
    fun deriveKey(passphrase: String): SyncKey {
        val secret = passphrase.ifBlank { DEFAULT_PASSPHRASE }
        val salt = SALT.toByteArray(Charsets.UTF_8)
        val bytes = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec(secret.toCharArray(), salt, ITERATIONS, KEY_BYTES * 8))
                .encoded
        } catch (_: GeneralSecurityException) {
            // Before Android 8
            pbkdf2(secret.toByteArray(Charsets.UTF_8), salt, ITERATIONS)
        }
        return SyncKey(bytes)
    }

    /**
     * PBKDF2 with HMAC-SHA256, for a key of 32 bytes: as long as the hash, so there is only one block
     */
    internal fun pbkdf2(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        val mac = Mac.getInstance(HMAC)
        // An empty key is not accepted, but is the same as a key of zeros once padded
        mac.init(SecretKeySpec(if (password.isEmpty()) ByteArray(1) else password, HMAC))
        var block = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val result = block.copyOf()
        repeat(iterations - 1) {
            block = mac.doFinal(block)
            for (i in result.indices) {
                result[i] = result[i] xor block[i]
            }
        }
        return result
    }

    /**
     * @param iv only for tests: it must never be used twice with the same key
     * @return a frame, without the line break that ends it
     */
    fun seal(key: SyncKey, plaintext: String, iv: ByteArray = ByteArray(IV_BYTES).also(random::nextBytes)): String {
        require(iv.size == IV_BYTES) { "IV must have $IV_BYTES bytes" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key.spec, GCMParameterSpec(TAG_BYTES * 8, iv))
        return PREFIX + base64.encode(iv + cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8)))
    }

    /**
     * @throws SyncCryptoException if this is not a frame that was sealed with this key
     */
    fun open(key: SyncKey, frame: String): String {
        val line = frame.trimEnd('\n', '\r')
        if (!line.startsWith(PREFIX)) {
            throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED, "Not a frame")
        }
        val bytes = try {
            base64.decode(line.substring(PREFIX.length))
        } catch (e: IllegalArgumentException) {
            throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED, "Not Base64", e)
        }
        if (bytes.size < IV_BYTES + TAG_BYTES) {
            throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED, "Too short")
        }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key.spec, GCMParameterSpec(TAG_BYTES * 8, bytes, 0, IV_BYTES))
            String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.AUTHENTICATION,
                "Another passphrase, or changed on the way",
                e
            )
        }
    }

    /**
     * Such as “K7QF2-M9XRT-4HJ8W-PLC3D”: 100 random bits, which is far more than what can be guessed
     */
    fun generatePassphrase(): String {
        return (0 until CODE_GROUPS).joinToString("-") {
            String(CharArray(CODE_GROUP_LENGTH) { CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)] })
        }
    }

    /**
     * 16 random bytes
     */
    fun randomId(): String {
        return ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    }
}

/**
 * Refuses what was sent too long ago, and what was already received: someone who recorded a frame can’t send it again
 *
 * Ids are only remembered as long as their frame would be accepted.
 */
class SyncReplayGuard(
    private val clock: () -> Long = System::currentTimeMillis,
    private val window: Long = WINDOW_MILLIS,
) {
    /**
     * From the id of a frame to when it was sent
     */
    private val seen = HashMap<String, Long>()

    /**
     * @throws SyncCryptoException if the frame must not be handled
     */
    @Synchronized
    fun check(id: String, sentAt: Long) {
        val now = clock()
        if (abs(now - sentAt) > window) {
            throw SyncCryptoException(SyncCryptoException.Reason.CLOCK, "Sent ${now - sentAt} ms ago")
        }
        if (id.isEmpty()) {
            throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED, "No id")
        }
        seen.values.removeAll { abs(now - it) > window }
        if (seen.size >= MAX_IDS) {
            // More than what devices of a user can send: refuse rather than forget what was received
            throw SyncCryptoException(SyncCryptoException.Reason.REPLAY, "Too many frames")
        }
        if (seen.putIfAbsent(id, sentAt) != null) {
            throw SyncCryptoException(SyncCryptoException.Reason.REPLAY, "Already received")
        }
    }

    companion object {
        /**
         * 15 minutes: clocks that are set by hand are rarely exact
         */
        const val WINDOW_MILLIS = 900_000L
        private const val MAX_IDS = 4096
    }
}
