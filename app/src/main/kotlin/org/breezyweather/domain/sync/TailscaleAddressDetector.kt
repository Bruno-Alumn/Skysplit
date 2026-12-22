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

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

/**
 * Finds the address this device has on the tailnet of the user, if Tailscale is connected
 *
 * Tailscale gives each device an IPv4 address in 100.64.0.0/10, which is reserved for that kind of use and is not
 * routed on the Internet.
 */
object TailscaleAddressDetector {

    /**
     * @param address 4 bytes (IPv4) or 16 bytes (IPv6)
     */
    fun isTailscaleAddress(address: ByteArray): Boolean {
        return when (address.size) {
            4 -> address[0] == 100.toByte() &&
                // 100.64.0.0 to 100.127.255.255
                (address[1].toInt() and 0xC0) == 0x40
            16 -> address[0] == 0xfd.toByte() &&
                address[1] == 0x7a.toByte() &&
                address[2] == 0x11.toByte() &&
                address[3] == 0x5c.toByte() &&
                address[4] == 0xa1.toByte() &&
                address[5] == 0xe0.toByte()
            else -> false
        }
    }

    fun isTailscaleAddress(address: InetAddress): Boolean {
        return isTailscaleAddress(address.address)
    }

    /**
     * @return such as “100.96.171.48”
     */
    fun find(addresses: Iterable<InetAddress>): String? {
        return addresses.firstOrNull { it is Inet4Address && isTailscaleAddress(it) }?.hostAddress
    }

    /**
     * @return null if Tailscale is not connected
     */
    fun detect(): String? {
        val addresses = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { networkInterface ->
                    try {
                        networkInterface.isUp
                    } catch (_: SocketException) {
                        false
                    }
                }
                .flatMap { it.inetAddresses.toList() }
        } catch (_: SocketException) {
            emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
        return find(addresses)
    }
}
