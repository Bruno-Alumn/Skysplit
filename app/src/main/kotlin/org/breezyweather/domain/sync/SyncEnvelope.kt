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

import kotlinx.serialization.Serializable

/**
 * What is sealed in a frame
 *
 * @param id 16 random bytes in hexadecimal for a request, and “re:” followed by the id of the request for its answer
 * @param ts when it was sent, in milliseconds since the epoch
 * @param from name of the device, to show the user
 * @param type one of the constants of the companion
 * @param bundle with [SYNC_EXCHANGE] and [SYNC_ACK] only
 */
@Serializable
data class SyncEnvelope(
    val v: Int = VERSION,
    val id: String = "",
    val ts: Long = 0L,
    val from: String = "",
    val type: String = "",
    val bundle: SyncBundle? = null,
) {

    /**
     * @return what is sent back to the device that sent this
     */
    fun answer(type: String, from: String, now: Long, bundle: SyncBundle? = null) = SyncEnvelope(
        id = ANSWER_PREFIX + id,
        ts = now,
        from = from,
        type = type,
        bundle = bundle
    )

    /**
     * @return a frame, without the line break that ends it
     */
    fun seal(key: SyncKey): String = SyncCrypto.seal(key, SyncBundle.JSON.encodeToString(serializer(), this))

    companion object {
        const val VERSION = 1

        /**
         * A device sends what it has, and gets [SYNC_ACK] with what both devices have once merged
         */
        const val SYNC_EXCHANGE = "SYNC_EXCHANGE"
        const val SYNC_ACK = "SYNC_ACK"

        /**
         * To know whether a device can be reached: the answer is [PONG]
         */
        const val PING = "PING"
        const val PONG = "PONG"

        const val ANSWER_PREFIX = "re:"

        fun request(type: String, from: String, now: Long, bundle: SyncBundle? = null) = SyncEnvelope(
            id = SyncCrypto.randomId(),
            ts = now,
            from = from,
            type = type,
            bundle = bundle
        )

        /**
         * @throws SyncCryptoException if this is not a frame that was sealed with this key, or not something that this
         * version understands
         */
        fun open(key: SyncKey, frame: String): SyncEnvelope {
            val json = SyncCrypto.open(key, frame)
            val envelope = try {
                SyncBundle.JSON.decodeFromString(serializer(), json)
            } catch (e: IllegalArgumentException) {
                throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED, "Not an envelope", e)
            }
            if (envelope.v != VERSION) {
                throw SyncCryptoException(SyncCryptoException.Reason.MALFORMED, "Version ${envelope.v}")
            }
            return envelope
        }
    }
}
