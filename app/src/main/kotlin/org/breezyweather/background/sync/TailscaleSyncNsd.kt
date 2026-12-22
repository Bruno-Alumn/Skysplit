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

package org.breezyweather.background.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import org.breezyweather.sources.sync.TailscaleSyncWire
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

/**
 * Tells devices of the local network that this one can be synced with, and finds the ones that say the same
 *
 * It only helps to find devices: what they send is only read if it was sealed with the passphrase. Whatever goes wrong
 * here is ignored, as devices can always be added by name.
 */
internal class TailscaleSyncNsd(context: Context) {
    private val manager = try {
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    } catch (_: RuntimeException) {
        null
    }

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    /**
     * Name that was given to this device, which may not be the one that was asked for
     */
    @Volatile
    private var registeredName: String? = null

    private val devices = LinkedHashMap<String, TailscaleSyncNearbyDevice>()

    /**
     * Services that were found, but whose address is not known yet: before Android 14, asking for a second address
     * before the first one is known fails
     */
    private val unresolved = ArrayDeque<NsdServiceInfo>()
    private var isResolving = false

    @Synchronized
    fun register(port: Int, name: String) {
        val manager = manager ?: return
        if (registrationListener != null) return
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                registeredName = serviceInfo.serviceName
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        try {
            manager.registerService(
                NsdServiceInfo().apply {
                    serviceName = name
                    serviceType = TailscaleSyncWire.SERVICE_TYPE
                    setPort(port)
                },
                NsdManager.PROTOCOL_DNS_SD,
                listener
            )
            registrationListener = listener
        } catch (_: RuntimeException) {
            // Not available on this device
        }
    }

    @Synchronized
    fun unregister() {
        val listener = registrationListener ?: return
        registrationListener = null
        registeredName = null
        try {
            manager?.unregisterService(listener)
        } catch (_: RuntimeException) {
            // Was not registered after all
        }
    }

    /**
     * @param onChange called with all devices that are found, each time one of them appears or disappears
     */
    @Synchronized
    fun startDiscovery(onChange: (List<TailscaleSyncNearbyDevice>) -> Unit) {
        val manager = manager ?: return
        if (discoveryListener != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceName == registeredName) return
                synchronized(devices) { unresolved.add(serviceInfo) }
                resolveNext(manager, onChange)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val found = synchronized(devices) {
                    unresolved.removeAll { it.serviceName == serviceInfo.serviceName }
                    devices.remove(serviceInfo.serviceName)
                    devices.values.toList()
                }
                onChange(found)
            }

            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        try {
            manager.discoverServices(TailscaleSyncWire.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            discoveryListener = listener
        } catch (_: RuntimeException) {
            // Not available on this device
        }
    }

    @Synchronized
    fun stopDiscovery() {
        val listener = discoveryListener ?: return
        discoveryListener = null
        synchronized(devices) {
            devices.clear()
            unresolved.clear()
        }
        try {
            manager?.stopServiceDiscovery(listener)
        } catch (_: RuntimeException) {
            // Was not started after all
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNext(manager: NsdManager, onChange: (List<TailscaleSyncNearbyDevice>) -> Unit) {
        val serviceInfo = synchronized(devices) {
            if (isResolving) return
            unresolved.removeFirstOrNull()?.also { isResolving = true } ?: return
        }
        fun onDone() {
            synchronized(devices) { isResolving = false }
            resolveNext(manager, onChange)
        }
        try {
            manager.resolveService(
                serviceInfo,
                object : NsdManager.ResolveListener {
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val address = resolved.host
                        val host = address?.hostAddress
                        if (host != null && resolved.serviceName != registeredName && !isThisDevice(address)) {
                            val found = synchronized(devices) {
                                devices[resolved.serviceName] = TailscaleSyncNearbyDevice(
                                    name = resolved.serviceName,
                                    host = TailscaleSyncWire.formatPeer(host, resolved.port)
                                )
                                devices.values.toList()
                            }
                            if (synchronized(this@TailscaleSyncNsd) { discoveryListener != null }) onChange(found)
                        }
                        onDone()
                    }

                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = onDone()
                }
            )
        } catch (_: RuntimeException) {
            // Found again later
            synchronized(devices) { isResolving = false }
        }
    }

    /**
     * It is found like any other one, sometimes before the name it was given is known
     */
    private fun isThisDevice(address: InetAddress): Boolean {
        return try {
            NetworkInterface.getByInetAddress(address) != null
        } catch (_: SocketException) {
            false
        }
    }
}
