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

package org.breezyweather.sync

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import org.breezyweather.domain.sync.SyncBundle
import org.breezyweather.domain.sync.SyncCrypto
import org.breezyweather.domain.sync.SyncCryptoException
import org.breezyweather.domain.sync.SyncCryptoException.Reason
import org.breezyweather.domain.sync.SyncEnvelope
import org.breezyweather.domain.sync.SyncReplayGuard
import org.junit.jupiter.api.Test
import kotlin.io.encoding.Base64

/**
 * Known answers were computed on macOS with CommonCrypto (PBKDF2) and CryptoKit (AES-GCM), which is what SkysplitBar
 * uses: both sides must give exactly the same bytes
 */
class SyncCryptoTest {

    private val key = SyncCrypto.deriveKey(PASSPHRASE)

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private fun reasonOf(block: () -> Unit): Reason = shouldThrow<SyncCryptoException> { block() }.reason

    @Test
    fun `key is derived with PBKDF2-HMAC-SHA256`() {
        key.spec.encoded.toHex() shouldBe KEY_HEX
        key.spec.algorithm shouldBe "AES"
        // Passphrases are UTF-8
        SyncCrypto.deriveKey("contraseña-☂️").spec.encoded.toHex() shouldBe
            "b4dcecd4406c333bc36486733fb521f9296686583f4b859546b3b86ae5ad695c"
    }

    @Test
    fun `key is the same on devices without PBKDF2WithHmacSHA256`() {
        SyncCrypto.pbkdf2(
            PASSPHRASE.toByteArray(),
            SyncCrypto.SALT.toByteArray(),
            SyncCrypto.ITERATIONS
        ).toHex() shouldBe KEY_HEX
        SyncCrypto.pbkdf2(
            "contraseña-☂️".toByteArray(),
            SyncCrypto.SALT.toByteArray(),
            SyncCrypto.ITERATIONS
        ).toHex() shouldBe "b4dcecd4406c333bc36486733fb521f9296686583f4b859546b3b86ae5ad695c"
    }

    @Test
    fun `blank passphrase is the default of the tailnet`() {
        SyncCrypto.DEFAULT_PASSPHRASE shouldBe "skysplit-tailnet-default-v1"
        // Computed with hashlib.pbkdf2_hmac of Python
        SyncCrypto.deriveKey("").spec.encoded.toHex() shouldBe DEFAULT_KEY_HEX
        SyncCrypto.deriveKey("  \n").spec.encoded.toHex() shouldBe DEFAULT_KEY_HEX
        SyncCrypto.deriveKey(SyncCrypto.DEFAULT_PASSPHRASE).spec.encoded.toHex() shouldBe DEFAULT_KEY_HEX
    }

    @Test
    fun `passphrase can be of any length, and is not the default`() {
        val short = SyncCrypto.deriveKey("a")
        SyncCrypto.open(short, SyncCrypto.seal(short, PLAINTEXT)) shouldBe PLAINTEXT
        reasonOf { SyncCrypto.open(SyncCrypto.deriveKey(""), SyncCrypto.seal(short, PLAINTEXT)) } shouldBe
            Reason.AUTHENTICATION
    }

    @Test
    fun `parameters are the ones of the specification`() {
        SyncCrypto.PREFIX shouldBe "SKS1:"
        SyncCrypto.SALT shouldBe "skysplit-tailscale-sync-v1"
        SyncCrypto.ITERATIONS shouldBe 100_000
        SyncCrypto.KEY_BYTES shouldBe 32
        SyncCrypto.IV_BYTES shouldBe 12
        SyncCrypto.TAG_BYTES shouldBe 16
        SyncReplayGuard.WINDOW_MILLIS shouldBe 900_000L
    }

    @Test
    fun `frame is the known answer`() {
        SyncCrypto.seal(key, PLAINTEXT, IV) shouldBe FRAME
    }

    @Test
    fun `known answer is opened`() {
        SyncCrypto.open(key, FRAME) shouldBe PLAINTEXT
        // As it is read from the network
        SyncCrypto.open(key, FRAME + "\n") shouldBe PLAINTEXT
        SyncCrypto.open(key, FRAME + "\r\n") shouldBe PLAINTEXT

        val envelope = SyncEnvelope.open(key, FRAME)
        envelope shouldBe SyncEnvelope(
            v = 1,
            id = "000102030405060708090a0b0c0d0e0f",
            ts = 1734880000000L,
            from = "test-device",
            type = SyncEnvelope.PING,
            bundle = null
        )
    }

    @Test
    fun `frame is the IV, the ciphertext and the tag`() {
        val frame = SyncCrypto.seal(key, PLAINTEXT, IV)
        val bytes = Base64.Default.decode(frame.removePrefix("SKS1:"))
        bytes.size shouldBe 12 + PLAINTEXT.toByteArray().size + 16
        bytes.copyOf(12) shouldBe IV
    }

    @Test
    fun `frame without padding is opened`() {
        // 29 bytes, which is not a multiple of 3
        val padded = SyncCrypto.seal(key, "a", IV)
        padded.last() shouldBe '='
        SyncCrypto.open(key, padded) shouldBe "a"
        SyncCrypto.open(key, padded.trimEnd('=')) shouldBe "a"
    }

    @Test
    fun `frame is a single line, whatever its length`() {
        val text = "é☂\n".repeat(5_000)
        val frame = SyncCrypto.seal(key, text)
        frame shouldStartWith "SKS1:"
        frame shouldNotContain "\n"
        frame shouldNotContain "\r"
        SyncCrypto.open(key, frame) shouldBe text
    }

    @Test
    fun `IV is random`() {
        val first = SyncCrypto.seal(key, PLAINTEXT)
        val second = SyncCrypto.seal(key, PLAINTEXT)
        first shouldNotBe second
        first.substring(0, 21) shouldNotBe second.substring(0, 21)
        SyncCrypto.open(key, first) shouldBe PLAINTEXT
        SyncCrypto.open(key, second) shouldBe PLAINTEXT
    }

    @Test
    fun `frame that was changed is rejected`() {
        val bytes = Base64.Default.decode(FRAME.removePrefix("SKS1:"))
        // In the IV, in the ciphertext and in the tag
        listOf(0, 11, 12, bytes.size / 2, bytes.size - 16, bytes.size - 1).forEach { index ->
            val changed = bytes.copyOf().also { it[index] = (it[index].toInt() xor 0x01).toByte() }
            reasonOf { SyncCrypto.open(key, "SKS1:" + Base64.Default.encode(changed)) } shouldBe Reason.AUTHENTICATION
        }
    }

    @Test
    fun `frame that was cut is rejected`() {
        val bytes = Base64.Default.decode(FRAME.removePrefix("SKS1:"))
        reasonOf {
            SyncCrypto.open(key, "SKS1:" + Base64.Default.encode(bytes.copyOf(bytes.size - 1)))
        } shouldBe Reason.AUTHENTICATION
        // Not even an IV and a tag
        reasonOf { SyncCrypto.open(key, "SKS1:" + Base64.Default.encode(bytes.copyOf(27))) } shouldBe Reason.MALFORMED
        reasonOf { SyncCrypto.open(key, "SKS1:") } shouldBe Reason.MALFORMED
    }

    @Test
    fun `what is not a frame is rejected`() {
        reasonOf { SyncCrypto.open(key, "") } shouldBe Reason.MALFORMED
        reasonOf { SyncCrypto.open(key, "SKS2:" + FRAME.removePrefix("SKS1:")) } shouldBe Reason.MALFORMED
        reasonOf { SyncCrypto.open(key, FRAME.removePrefix("SKS1:")) } shouldBe Reason.MALFORMED
        reasonOf { SyncCrypto.open(key, "SKS1:not base64 at all!") } shouldBe Reason.MALFORMED
        reasonOf { SyncCrypto.open(key, "GET / HTTP/1.1") } shouldBe Reason.MALFORMED
    }

    @Test
    fun `another passphrase is rejected`() {
        val other = SyncCrypto.deriveKey(PASSPHRASE + " ")
        reasonOf { SyncCrypto.open(other, FRAME) } shouldBe Reason.AUTHENTICATION
        reasonOf { SyncEnvelope.open(other, FRAME) } shouldBe Reason.AUTHENTICATION
        reasonOf { SyncCrypto.open(SyncCrypto.deriveKey(PASSPHRASE.uppercase()), FRAME) } shouldBe
            Reason.AUTHENTICATION
    }

    @Test
    fun `what is sealed but is not an envelope is rejected`() {
        reasonOf { SyncEnvelope.open(key, SyncCrypto.seal(key, "not JSON")) } shouldBe Reason.MALFORMED
        reasonOf { SyncEnvelope.open(key, SyncCrypto.seal(key, "[1, 2]")) } shouldBe Reason.MALFORMED
        // From a version that doesn’t exist yet
        reasonOf {
            SyncEnvelope.open(key, SyncCrypto.seal(key, PLAINTEXT.replace("\"v\":1", "\"v\":2")))
        } shouldBe Reason.MALFORMED
    }

    @Test
    fun `envelope has the fields of the specification`() {
        val bundle = SyncBundle(units = SyncBundle.Units(updatedAt = 5L, temperature = "F"))
        val envelope = SyncEnvelope(
            id = "000102030405060708090a0b0c0d0e0f",
            ts = 1734880000000L,
            from = "Pixel",
            type = SyncEnvelope.SYNC_EXCHANGE,
            bundle = bundle
        )
        SyncCrypto.open(key, envelope.seal(key)) shouldBe "{\"v\":1,\"id\":\"000102030405060708090a0b0c0d0e0f\"," +
            "\"ts\":1734880000000,\"from\":\"Pixel\",\"type\":\"SYNC_EXCHANGE\",\"bundle\":" + bundle.toJson() + "}"
        SyncEnvelope.open(key, envelope.seal(key)) shouldBe envelope
    }

    @Test
    fun `envelope without bundle has no such field`() {
        val envelope = SyncEnvelope(id = "ab", ts = 1L, from = "Pixel", type = SyncEnvelope.PING)
        SyncCrypto.open(key, envelope.seal(key)) shouldBe
            "{\"v\":1,\"id\":\"ab\",\"ts\":1,\"from\":\"Pixel\",\"type\":\"PING\"}"
    }

    @Test
    fun `fields that are not known yet are ignored`() {
        val json = "{\"v\":1,\"id\":\"ab\",\"ts\":7,\"from\":\"Mac\",\"type\":\"PONG\",\"bundle\":null," +
            "\"mood\":{\"sunny\":true},\"extra\":[1,2]}"
        SyncEnvelope.open(key, SyncCrypto.seal(key, json)) shouldBe
            SyncEnvelope(id = "ab", ts = 7L, from = "Mac", type = SyncEnvelope.PONG)
    }

    @Test
    fun `requests have a random id of 16 bytes`() {
        val first = SyncEnvelope.request(SyncEnvelope.PING, "Pixel", now = 42L)
        val second = SyncEnvelope.request(SyncEnvelope.PING, "Pixel", now = 42L)
        first.id shouldMatch "[0-9a-f]{32}"
        first.id shouldNotBe second.id
        first.ts shouldBe 42L
        first.v shouldBe 1
    }

    @Test
    fun `answer has the id of the request`() {
        val request = SyncEnvelope.request(SyncEnvelope.SYNC_EXCHANGE, "Pixel", now = 42L, bundle = SyncBundle())
        val bundle = SyncBundle(cities = SyncBundle.Cities(updatedAt = 3L))
        request.answer(SyncEnvelope.SYNC_ACK, from = "Mac", now = 50L, bundle = bundle) shouldBe SyncEnvelope(
            id = "re:" + request.id,
            ts = 50L,
            from = "Mac",
            type = "SYNC_ACK",
            bundle = bundle
        )
        request.answer(SyncEnvelope.PONG, from = "Mac", now = 50L).bundle shouldBe null
    }

    @Test
    fun `clock window is 15 minutes, both ways`() {
        val now = 1734880000000L
        val guard = SyncReplayGuard(clock = { now })
        guard.check("a", now)
        guard.check("b", now - 900_000L)
        guard.check("c", now + 900_000L)
        reasonOf { guard.check("d", now - 900_001L) } shouldBe Reason.CLOCK
        reasonOf { guard.check("e", now + 900_001L) } shouldBe Reason.CLOCK
        reasonOf { guard.check("f", 0L) } shouldBe Reason.CLOCK
    }

    @Test
    fun `frame that was already received is rejected`() {
        var now = 1734880000000L
        val guard = SyncReplayGuard(clock = { now })
        guard.check("a", now)
        reasonOf { guard.check("a", now) } shouldBe Reason.REPLAY
        // Whatever the time it claims to have been sent at
        reasonOf { guard.check("a", now + 5L) } shouldBe Reason.REPLAY
        guard.check("b", now)

        // Still refused as long as it would be accepted otherwise
        now += 900_000L
        reasonOf { guard.check("a", now - 900_000L) } shouldBe Reason.REPLAY
        // Then it is too old anyway
        now += 1L
        reasonOf { guard.check("a", now - 900_001L) } shouldBe Reason.CLOCK
    }

    @Test
    fun `frame from the future is not accepted twice`() {
        var now = 1734880000000L
        val guard = SyncReplayGuard(clock = { now })
        val sentAt = now + 900_000L
        guard.check("a", sentAt)
        // Accepted by the clock for 30 minutes: it must be remembered that long
        now += 1_799_999L
        reasonOf { guard.check("a", sentAt) } shouldBe Reason.REPLAY
        now += 2L
        reasonOf { guard.check("a", sentAt) } shouldBe Reason.CLOCK
    }

    @Test
    fun `ids are forgotten once their frame is too old`() {
        var now = 1734880000000L
        val guard = SyncReplayGuard(clock = { now })
        repeat(4_096) { guard.check("id$it", now) }
        // More than what devices of a user send in 15 minutes
        reasonOf { guard.check("one more", now) } shouldBe Reason.REPLAY
        now += 900_001L
        guard.check("one more", now)
        // The same id, in a frame that was sent again by its device much later
        guard.check("id0", now)
    }

    @Test
    fun `frame without id is rejected`() {
        val guard = SyncReplayGuard(clock = { 1000L })
        reasonOf { guard.check("", 1000L) } shouldBe Reason.MALFORMED
    }

    @Test
    fun `generated passphrase is long and easy to type`() {
        val passphrases = List(50) { SyncCrypto.generatePassphrase() }
        passphrases.forEach { it shouldMatch "[A-HJ-NP-Z2-9]{5}(-[A-HJ-NP-Z2-9]{5}){3}" }
        passphrases.toSet().size shouldBe 50
        // Nothing that looks like something else
        passphrases.joinToString("").forEach { it shouldBeIn "ABCDEFGHJKLMNPQRSTUVWXYZ23456789-".toList() }
    }

    @Test
    fun `key is never printed`() {
        key.toString() shouldBe "SyncKey"
    }

    companion object {
        private const val PASSPHRASE = "skysplit-test-passphrase"
        private const val KEY_HEX = "64babfa056fee4211990af15386d38a753e33f47f516daecf06f37aa39bd5ff0"
        private const val DEFAULT_KEY_HEX = "b5a1240344cb7e7bc6576dadd15250b6af93059ff1e625badd347ed685b2da2d"
        private val IV = ByteArray(12) { it.toByte() }
        private const val PLAINTEXT = "{\"v\":1,\"id\":\"000102030405060708090a0b0c0d0e0f\",\"ts\":1734880000000," +
            "\"from\":\"test-device\",\"type\":\"PING\"}"
        private const val FRAME = "SKS1:AAECAwQFBgcICQoLU94A/I6X6IndxdxFJ0z4BICRq4WWmRJEpv3X0VTee2mrcPAdLojJpRZD8ygx" +
            "20HKK27kj2fh6chFWHM5I6OWIAgscr3jdMNxCXwWWrnwr45X6Nz+aUkewqkAcToY1MnEazxxtnZB4wC/2HA7ATvQQ35/6tus"
    }
}
