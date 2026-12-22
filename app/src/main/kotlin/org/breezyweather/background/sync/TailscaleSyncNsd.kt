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
                resolve(manager, serviceInfo, onChange)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val found = synchronized(devices) {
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
        synchronized(devices) { devices.clear() }
        try {
            manager?.stopServiceDiscovery(listener)
        } catch (_: RuntimeException) {
            // Was not started after all
        }
    }

    @Suppress("DEPRECATION")
    private fun resolve(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo,
        onChange: (List<TailscaleSyncNearbyDevice>) -> Unit,
    ) {
        try {
            manager.resolveService(
                serviceInfo,
                object : NsdManager.ResolveListener {
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val host = resolved.host?.hostAddress ?: return
                        // This device, under the name it was given
                        if (resolved.serviceName == registeredName) return
                        val peer = if (resolved.port == TailscaleSyncWire.PORT) host else host + ":" + resolved.port
                        val found = synchronized(devices) {
                            devices[resolved.serviceName] = TailscaleSyncNearbyDevice(resolved.serviceName, peer)
                            devices.values.toList()
                        }
                        onChange(found)
                    }

                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                }
            )
        } catch (_: RuntimeException) {
            // Found again later
        }
    }
}
