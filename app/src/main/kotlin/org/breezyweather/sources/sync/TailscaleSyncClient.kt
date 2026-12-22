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

package org.breezyweather.sources.sync

import org.breezyweather.domain.sync.SyncBundle
import org.breezyweather.domain.sync.SyncCryptoException
import org.breezyweather.domain.sync.SyncEnvelope
import org.breezyweather.domain.sync.SyncKey
import org.breezyweather.domain.sync.SyncReplayGuard
import org.breezyweather.domain.sync.TailscaleAddressDetector
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.math.abs

/**
 * Why another device could not be reached, or what it answered could not be used
 */
enum class SyncPeerError {
    /**
     * No device has this name: Tailscale may be disconnected, or the name may be wrong
     */
    UNKNOWN_HOST,

    /**
     * The device is off, not on the tailnet, or the app is not open on it
     */
    UNREACHABLE,

    TIMEOUT,

    /**
     * The device closed the connection without answering, which is what it does when the passphrase is not the same
     */
    REJECTED,

    /**
     * The clock of one of the devices is wrong
     */
    CLOCK,

    /**
     * Not what was expected from a device with the same version
     */
    BAD_ANSWER,
}

sealed interface SyncPeerResult<out T> {
    /**
     * @param from name of the device that answered
     * @param latencyMillis time it took to get the answer, once connected
     */
    data class Success<T>(
        val value: T,
        val from: String,
        val latencyMillis: Long,
    ) : SyncPeerResult<T>

    data class Failure(
        val error: SyncPeerError,
    ) : SyncPeerResult<Nothing>
}

/**
 * Talks to [TailscaleSyncServer] on another device of the user, or to SkysplitBar on a Mac
 *
 * Nothing here can be called from the main thread.
 *
 * @param deviceName name of this device, which is shown on the other one
 * @param elapsedClock to measure durations, in nanoseconds
 */
class TailscaleSyncClient(
    private val deviceName: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val elapsedClock: () -> Long = System::nanoTime,
    private val defaultPort: Int = TailscaleSyncWire.PORT,
    private val connectTimeoutMillis: Int = CONNECT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = READ_TIMEOUT_MILLIS,
) {

    /**
     * Sends what this device has, and gets what both devices have once the other one has merged it with its own
     *
     * @param peer see [TailscaleSyncWire.parsePeer]
     */
    fun syncWithPeer(
        peer: String,
        key: SyncKey,
        local: SyncBundle,
        allowApiKeysOffTailnet: Boolean = true,
    ): SyncPeerResult<SyncBundle> {
        return when (
            val result = roundTrip(
                peer = peer,
                key = key,
                type = SyncEnvelope.SYNC_EXCHANGE,
                answerType = SyncEnvelope.SYNC_ACK,
                bundle = local,
                allowApiKeysOffTailnet = allowApiKeysOffTailnet
            )
        ) {
            is SyncPeerResult.Failure -> result
            is SyncPeerResult.Success ->
                result.value.bundle
                    ?.let { SyncPeerResult.Success(it, result.from, result.latencyMillis) }
                    ?: SyncPeerResult.Failure(SyncPeerError.BAD_ANSWER)
        }
    }

    /**
     * @return how long the other device took to answer, in milliseconds: [SyncPeerResult.Success.value] is the same
     * as [SyncPeerResult.Success.latencyMillis]
     */
    fun pingPeer(peer: String, key: SyncKey): SyncPeerResult<Long> {
        return when (val result = roundTrip(peer, key, SyncEnvelope.PING, SyncEnvelope.PONG, null)) {
            is SyncPeerResult.Failure -> result
            is SyncPeerResult.Success -> SyncPeerResult.Success(result.latencyMillis, result.from, result.latencyMillis)
        }
    }

    private fun roundTrip(
        peer: String,
        key: SyncKey,
        type: String,
        answerType: String,
        bundle: SyncBundle?,
        allowApiKeysOffTailnet: Boolean = true,
    ): SyncPeerResult<SyncEnvelope> {
        val (host, port) = TailscaleSyncWire.parsePeer(peer, defaultPort)
        if (host.isEmpty()) return SyncPeerResult.Failure(SyncPeerError.UNKNOWN_HOST)

        val socket = Socket()
        try {
            val remoteAddress = try {
                // Resolves the name, which fails with UnknownHostException
                InetAddress.getByName(host).also {
                    socket.connect(InetSocketAddress(it, port), connectTimeoutMillis)
                }
            } catch (_: UnknownHostException) {
                return SyncPeerResult.Failure(SyncPeerError.UNKNOWN_HOST)
            } catch (_: IOException) {
                return SyncPeerResult.Failure(SyncPeerError.UNREACHABLE)
            }
            socket.soTimeout = readTimeoutMillis
            socket.tcpNoDelay = true

            // Under the built-in passphrase, API keys stay on the tailnet and never travel over shared Wi-Fi
            val stripApiKeys = !allowApiKeysOffTailnet && !TailscaleAddressDetector.isTailscaleAddress(remoteAddress)
            val outgoingBundle = if (stripApiKeys) bundle?.copy(apiKeys = null) else bundle
            val request = SyncEnvelope.request(type, deviceName(), clock(), outgoingBundle)
            val frame = request.seal(key)
            val start = elapsedClock()
            TailscaleSyncWire.writeFrame(socket.getOutputStream(), frame)
            val answerFrame = TailscaleSyncWire.readFrame(BufferedInputStream(socket.getInputStream()))
                ?: return SyncPeerResult.Failure(SyncPeerError.REJECTED)
            val latency = ((elapsedClock() - start) / NANOS_PER_MILLI).coerceAtLeast(0L)

            val rawAnswer = try {
                SyncEnvelope.open(key, answerFrame)
            } catch (e: SyncCryptoException) {
                return SyncPeerResult.Failure(
                    if (e.reason == SyncCryptoException.Reason.AUTHENTICATION) {
                        SyncPeerError.REJECTED
                    } else {
                        SyncPeerError.BAD_ANSWER
                    }
                )
            }
            val answer = if (stripApiKeys && rawAnswer.bundle?.apiKeys != null) {
                rawAnswer.copy(bundle = rawAnswer.bundle.copy(apiKeys = null))
            } else {
                rawAnswer
            }
            return when {
                // An answer to something else, which may have been recorded earlier
                answer.id != SyncEnvelope.ANSWER_PREFIX + request.id -> SyncPeerResult.Failure(SyncPeerError.BAD_ANSWER)
                answer.type != answerType -> SyncPeerResult.Failure(SyncPeerError.BAD_ANSWER)
                abs(clock() - answer.ts) > SyncReplayGuard.WINDOW_MILLIS -> SyncPeerResult.Failure(SyncPeerError.CLOCK)
                else -> SyncPeerResult.Success(answer, answer.from, latency)
            }
        } catch (_: SocketTimeoutException) {
            return SyncPeerResult.Failure(SyncPeerError.TIMEOUT)
        } catch (_: IOException) {
            // Closed while answering
            return SyncPeerResult.Failure(SyncPeerError.REJECTED)
        } finally {
            try {
                socket.close()
            } catch (_: IOException) {
                // Closed anyway
            }
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MILLIS = 5_000
        private const val READ_TIMEOUT_MILLIS = 10_000
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
