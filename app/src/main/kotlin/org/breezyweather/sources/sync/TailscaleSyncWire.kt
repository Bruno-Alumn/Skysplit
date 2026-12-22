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

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * How frames travel between two devices: one frame per line, over TCP
 */
object TailscaleSyncWire {
    const val PORT = 47835

    /**
     * For devices that are on the same local network
     */
    const val SERVICE_TYPE = "_skysplit-sync._tcp."

    /**
     * Far more than a bundle with hundreds of cities
     */
    const val MAX_FRAME_BYTES = 1 shl 20

    /**
     * @return null if the other device has nothing more to send
     * @throws IOException if what is sent is too long to be a frame
     */
    fun readFrame(input: InputStream): String? {
        val buffer = ByteArrayOutputStream(1024)
        while (true) {
            val byte = input.read()
            if (byte == -1) {
                return if (buffer.size() == 0) null else buffer.toString(Charsets.UTF_8.name())
            }
            if (byte == '\n'.code) return buffer.toString(Charsets.UTF_8.name())
            if (buffer.size() >= MAX_FRAME_BYTES) throw IOException("Frame is too long")
            buffer.write(byte)
        }
    }

    fun writeFrame(output: OutputStream, frame: String) {
        output.write((frame + "\n").toByteArray(Charsets.UTF_8))
        output.flush()
    }

    /**
     * The opposite of [parsePeer]
     *
     * @return such as “192.168.1.20”, or “192.168.1.20:47900” if the port is not the usual one
     */
    fun formatPeer(host: String, port: Int): String = when {
        port == PORT -> host
        ':' in host -> "[$host]:$port"
        else -> "$host:$port"
    }

    /**
     * @param peer a name or an address, which may be followed by a port such as in “macbook:47835” or “[fd7a::1]:47835”
     * @return the host and the port to connect to
     */
    fun parsePeer(peer: String, defaultPort: Int = PORT): Pair<String, Int> {
        val trimmed = peer.trim()
        if (trimmed.startsWith("[")) {
            val end = trimmed.indexOf(']')
            if (end > 0) {
                val port = trimmed.substring(end + 1).removePrefix(":").toIntOrNull()
                return trimmed.substring(1, end) to (port?.takeIf { it in 1..65535 } ?: defaultPort)
            }
        }
        // More than one colon is an IPv6 address
        if (trimmed.count { it == ':' } == 1) {
            val port = trimmed.substringAfter(':').toIntOrNull()
            if (port != null && port in 1..65535) return trimmed.substringBefore(':') to port
        }
        return trimmed to defaultPort
    }
}
