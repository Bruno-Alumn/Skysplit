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
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Answers other devices of the user, which connect through Tailscale or the local network
 *
 * Anything can connect, so nothing is answered to what was not sealed with the passphrase: the connection is closed,
 * without telling why.
 *
 * @param key null if sync is turned off, in which case nothing is answered
 * @param deviceName name of this device, which is shown on the other one
 * @param onExchange gets what the other device has and its name, and returns what both devices have once merged
 * @param port 0 for any port that is free
 * @param bindAddress null for all addresses of this device
 */
class TailscaleSyncServer(
    private val key: () -> SyncKey?,
    private val deviceName: () -> String,
    private val onExchange: (remote: SyncBundle, from: String, remoteAddress: InetAddress) -> SyncBundle,
    private val clock: () -> Long = System::currentTimeMillis,
    private val port: Int = TailscaleSyncWire.PORT,
    private val bindAddress: InetAddress? = null,
    private val readTimeoutMillis: Int = READ_TIMEOUT_MILLIS,
) {
    private val replayGuard = SyncReplayGuard(clock)
    private val connections = Collections.synchronizedSet(HashSet<Socket>())

    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null

    val isRunning: Boolean
        @Synchronized get() = serverSocket?.isClosed == false

    /**
     * Port that is listened to, or null when it is not running
     */
    val localPort: Int?
        @Synchronized get() = serverSocket?.takeIf { !it.isClosed }?.localPort

    /**
     * Does nothing if it is already running
     *
     * @return the port that is listened to
     * @throws IOException if the port can’t be used
     */
    @Synchronized
    fun start(): Int {
        serverSocket?.takeIf { !it.isClosed }?.let { return it.localPort }

        val socket = ServerSocket()
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(bindAddress, port), BACKLOG)
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        val executor = ThreadPoolExecutor(0, MAX_CONNECTIONS, 30L, TimeUnit.SECONDS, SynchronousQueue()) { runnable ->
            Thread(runnable, "TailscaleSyncConnection").apply { isDaemon = true }
        }
        serverSocket = socket
        this.executor = executor
        Thread({ accept(socket, executor) }, "TailscaleSyncServer").apply { isDaemon = true }.start()
        return socket.localPort
    }

    @Synchronized
    fun stop() {
        try {
            serverSocket?.close()
        } catch (_: IOException) {
            // Closed anyway
        }
        serverSocket = null
        executor?.shutdownNow()
        executor = null
        synchronized(connections) {
            connections.forEach { it.closeQuietly() }
            connections.clear()
        }
    }

    private fun accept(serverSocket: ServerSocket, executor: ExecutorService) {
        while (!serverSocket.isClosed) {
            val socket = try {
                serverSocket.accept()
            } catch (_: IOException) {
                // Stopped, most of the time
                if (serverSocket.isClosed) return else continue
            }
            try {
                executor.execute { handle(socket) }
            } catch (_: RejectedExecutionException) {
                // Too many connections at the same time, or stopped
                socket.closeQuietly()
            }
        }
    }

    private fun handle(socket: Socket) {
        connections.add(socket)
        try {
            socket.soTimeout = readTimeoutMillis
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            repeat(MAX_FRAMES_PER_CONNECTION) {
                val frame = TailscaleSyncWire.readFrame(input) ?: return
                val key = key() ?: return
                val answer = answer(SyncEnvelope.open(key, frame), socket.inetAddress) ?: return
                TailscaleSyncWire.writeFrame(output, answer.seal(key))
            }
        } catch (_: IOException) {
            // The other device went away
        } catch (_: SyncCryptoException) {
            // Not from a device of the user, or sent again by someone else: nothing to say
        } catch (_: RuntimeException) {
            // Whatever is sent must not stop the app
        } finally {
            connections.remove(socket)
            socket.closeQuietly()
        }
    }

    /**
     * @return null if there is nothing to answer to this
     */
    private fun answer(request: SyncEnvelope, remoteAddress: InetAddress): SyncEnvelope? {
        replayGuard.check(request.id, request.ts)
        return when (request.type) {
            SyncEnvelope.PING -> request.answer(SyncEnvelope.PONG, deviceName(), clock())
            SyncEnvelope.SYNC_EXCHANGE -> {
                val remote = request.bundle ?: return null
                val merged = onExchange(remote, request.from, remoteAddress)
                request.answer(SyncEnvelope.SYNC_ACK, deviceName(), clock(), merged)
            }
            else -> null
        }
    }

    private fun Socket.closeQuietly() {
        try {
            close()
        } catch (_: IOException) {
            // Closed anyway
        }
    }

    companion object {
        private const val BACKLOG = 8
        private const val MAX_CONNECTIONS = 4
        private const val MAX_FRAMES_PER_CONNECTION = 4
        private const val READ_TIMEOUT_MILLIS = 10_000
    }
}
