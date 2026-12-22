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

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.breezyweather.domain.compare.OutdoorPresetStore
import org.breezyweather.domain.sync.SyncBundle
import org.breezyweather.domain.sync.SyncChanges
import org.breezyweather.domain.sync.SyncCrypto
import org.breezyweather.domain.sync.SyncKey
import org.breezyweather.domain.sync.SyncMergeResult
import org.breezyweather.domain.sync.TailscaleAddressDetector
import org.breezyweather.sources.sync.SyncBundleMapper
import org.breezyweather.sources.sync.SyncPeer
import org.breezyweather.sources.sync.SyncPeerError
import org.breezyweather.sources.sync.SyncPeerResult
import org.breezyweather.sources.sync.TailscaleSyncClient
import org.breezyweather.sources.sync.TailscaleSyncServer
import org.breezyweather.sources.sync.TailscaleSyncStore
import org.breezyweather.ui.compare.radar.RadarPreferences
import java.io.IOException
import java.net.InetAddress
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the last sync did
 *
 * @param peers number of devices that were asked, 0 when another device asked this one
 * @param synced number of devices that answered
 * @param changes what changed on this device
 * @param error why the first device that didn’t answer could not be synced
 * @param from name of the device that asked, when it was not this one
 */
data class TailscaleSyncReport(
    val peers: Int,
    val synced: Int,
    val changes: SyncChanges,
    val at: Long,
    val error: SyncPeerError? = null,
    val from: String? = null,
)

/**
 * A device with this app that was found on the local network
 */
data class TailscaleSyncNearbyDevice(
    val name: String,
    val host: String,
)

/**
 * Whether a device answers
 *
 * @param latencyMillis null while waiting for the answer, or if there was none
 */
data class TailscaleSyncPing(
    val isRunning: Boolean = false,
    val latencyMillis: Long? = null,
    val error: SyncPeerError? = null,
)

/**
 * @param passphrase empty when devices use the one that is built in
 * @param localAddress address of this device on the tailnet, or null if Tailscale is not connected
 * @param canUseLocalNetwork false if the user has to let the app find devices on the local network first
 * @param isListening whether other devices can sync with this one right now
 */
data class TailscaleSyncState(
    val isEnabled: Boolean = false,
    val passphrase: String = "",
    val includeApiKeys: Boolean = true,
    val peers: List<SyncPeer> = emptyList(),
    val localAddress: String? = null,
    val canUseLocalNetwork: Boolean = true,
    val isListening: Boolean = false,
    val isSyncing: Boolean = false,
    val pings: Map<String, TailscaleSyncPing> = emptyMap(),
    val nearbyDevices: List<TailscaleSyncNearbyDevice> = emptyList(),
    val report: TailscaleSyncReport? = null,
)

/**
 * Keeps devices of the user in sync, through Tailscale: cities, models, units, preferences and, unless turned off,
 * keys of sources
 *
 * Devices talk to each other directly, and only when the app is used: other devices can sync with this one while the
 * app is open, and this one syncs with the other ones when the app is opened or left, when settings are opened, when
 * something that is synced is changed, and a few times a day in the background.
 */
@Singleton
class TailscaleSyncManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: TailscaleSyncStore,
    private val mapper: Lazy<SyncBundleMapper>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * What this device has must not change between the moment it is compared to what another one has and the moment
     * it is replaced
     */
    private val dataMutex = Mutex()

    /**
     * One sync with all devices at a time
     */
    private val syncMutex = Mutex()

    private val client = TailscaleSyncClient(deviceName = ::getDeviceName)
    private val server = TailscaleSyncServer(
        key = ::getKey,
        deviceName = ::getDeviceName,
        onExchange = ::onExchange
    )
    private val nsd = TailscaleSyncNsd(context)

    private val _state = MutableStateFlow(TailscaleSyncState())
    val state: StateFlow<TailscaleSyncState> = _state.asStateFlow()

    private var cachedKey: Pair<String, SyncKey>? = null

    @Volatile
    private var startedActivities = 0
    private var stopServerJob: Job? = null
    private var quietSyncJob: Job? = null

    @Volatile
    private var lastSyncAt = 0L

    /**
     * Finding the country of a new city can take a few seconds
     */
    @Volatile
    private var isApplying = false

    @Volatile
    private var lastApplyAt = 0L

    /**
     * Preferences only keep a weak reference to their listeners
     */
    private val watchedPreferences = ArrayList<SharedPreferences>()
    private val preferencesListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in WATCHED_KEYS && !isApplying && System.currentTimeMillis() - lastApplyAt > APPLY_QUIET_MILLIS) {
            requestQuietSync()
        }
    }

    init {
        publish()
    }

    /**
     * Must be called once, when the app starts
     */
    fun attach(application: Application) {
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    if (startedActivities++ == 0) onForeground()
                }

                override fun onActivityStopped(activity: Activity) {
                    if (--startedActivities <= 0) {
                        startedActivities = 0
                        onBackground()
                    }
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
                override fun onActivityResumed(activity: Activity) {}
                override fun onActivityPaused(activity: Activity) {}
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
                override fun onActivityDestroyed(activity: Activity) {}
            }
        )
        if (store.isEnabled) {
            watchPreferences()
            updateSchedule()
        }
    }

    private fun onForeground() {
        stopServerJob?.cancel()
        refreshLocalAddress()
        updateServer()
        requestQuietSync(minIntervalMillis = FOREGROUND_SYNC_INTERVAL_MILLIS)
    }

    private fun onBackground() {
        // What was changed while the app was open is sent before the app is stopped by the system
        requestQuietSync(delayMillis = 0L, minIntervalMillis = BACKGROUND_SYNC_INTERVAL_MILLIS)
        stopServerJob?.cancel()
        stopServerJob = scope.launch {
            // Activities are stopped and started again when the device is rotated
            delay(STOP_SERVER_DELAY_MILLIS)
            stopServer()
        }
    }

    fun setEnabled(enabled: Boolean) {
        store.isEnabled = enabled
        if (enabled) watchPreferences()
        publish()
        updateServer()
        updateSchedule()
        if (enabled) requestQuietSync(delayMillis = 0L)
    }

    /**
     * @param passphrase blank to use the one that is built in
     */
    fun setPassphrase(passphrase: String) {
        store.passphrase = passphrase.trim()
        publish()
        updateServer()
        requestQuietSync(delayMillis = 0L)
    }

    /**
     * @return the new passphrase, which must be typed or pasted on the other devices
     */
    fun generatePassphrase(): String {
        return SyncCrypto.generatePassphrase().also {
            store.passphrase = it
            publish()
            updateServer()
        }
    }

    fun setIncludeApiKeys(include: Boolean) {
        store.includeApiKeys = include
        publish()
        if (include) requestQuietSync(delayMillis = 0L)
    }

    /**
     * @return false if it is empty or already one of the devices
     */
    fun addPeer(host: String): Boolean {
        val trimmed = host.trim().removeSuffix(".")
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        val peers = store.peers
        if (peers.any { it.host.equals(trimmed, ignoreCase = true) }) return false
        store.peers = peers + SyncPeer(host = trimmed)
        publish()
        updateSchedule()
        requestQuietSync(delayMillis = 0L)
        return true
    }

    fun removePeer(host: String) {
        store.peers = store.peers.filter { it.host != host }
        _state.update { it.copy(pings = it.pings - host) }
        publish()
        updateSchedule()
    }

    fun refreshLocalAddress() {
        scope.launch(Dispatchers.IO) {
            val address = TailscaleAddressDetector.detect()
            _state.update { it.copy(localAddress = address) }
        }
    }

    /**
     * Must be called when the user may have allowed, or no longer allows, access to the local network
     */
    fun refreshLocalNetworkAccess() {
        val canUseLocalNetwork = canUseLocalNetwork()
        if (canUseLocalNetwork == _state.value.canUseLocalNetwork) return
        _state.update { it.copy(canUseLocalNetwork = canUseLocalNetwork) }
        updateServer()
        if (canUseLocalNetwork) requestQuietSync(delayMillis = 0L)
    }

    /**
     * From Android 17, the system blocks devices of the local network until the user allows the app to use it
     */
    private fun canUseLocalNetwork(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN ||
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Looks for devices on the local network as long as the screen that shows them is open
     *
     * Does nothing without access to the local network: the system would open a dialog on top of the screen.
     */
    fun startDiscovery() {
        if (!canUseLocalNetwork()) return
        nsd.startDiscovery { devices ->
            _state.update { it.copy(nearbyDevices = devices) }
        }
    }

    fun stopDiscovery() {
        nsd.stopDiscovery()
        _state.update { it.copy(nearbyDevices = emptyList()) }
    }

    /**
     * Syncs soon, without telling the user unless something changed: does nothing if there is nothing to sync with
     *
     * @param delayMillis several changes in a row are sent together
     * @param minIntervalMillis nothing is done if the last sync was more recent than that
     */
    fun requestQuietSync(delayMillis: Long = QUIET_SYNC_DELAY_MILLIS, minIntervalMillis: Long = 0L) {
        if (!isReady()) return
        if (System.currentTimeMillis() - lastSyncAt < minIntervalMillis) return
        quietSyncJob?.cancel()
        quietSyncJob = scope.launch {
            delay(delayMillis)
            // On its own: another request replaces one that waits, but must not stop a sync halfway
            scope.launch { syncAll(isQuiet = true) }
        }
    }

    private fun isReady() = store.isEnabled && store.peers.isNotEmpty()

    /**
     * Syncs with all devices, one after the other: what the first one has is given to the next ones
     *
     * @param isQuiet whether the user didn’t ask for it, in which case what happened is only told if something changed
     * @return null if there is nothing to sync with
     */
    suspend fun syncAll(isQuiet: Boolean = false): TailscaleSyncReport? {
        if (!isReady()) return null
        return syncMutex.withLock {
            _state.update { it.copy(isSyncing = true) }
            try {
                var changes = SyncChanges()
                var error: SyncPeerError? = null
                val peers = store.peers
                val synced = ArrayList<String>()
                // Devices that were synced before this device got something new from another one
                var outdated = emptyList<String>()
                peers.forEach { peer ->
                    when (val result = syncWithPeer(peer.host)) {
                        is SyncPeerResult.Success -> {
                            if (!result.value.isEmpty) outdated = synced.toList()
                            synced.add(peer.host)
                            changes += result.value
                        }
                        is SyncPeerResult.Failure -> error = error ?: result.error
                    }
                }
                outdated.forEach { syncWithPeer(it) }
                lastSyncAt = System.currentTimeMillis()
                TailscaleSyncReport(peers.size, synced.size, changes, lastSyncAt, error).also { report ->
                    if (!isQuiet || !changes.isEmpty) {
                        _state.update { it.copy(report = report) }
                    }
                }
            } finally {
                _state.update { it.copy(isSyncing = false) }
            }
        }
    }

    /**
     * Sends what this device has to another one, and takes what that one has that is newer
     *
     * @return what changed on this device
     */
    suspend fun syncWithPeer(host: String): SyncPeerResult<SyncChanges> {
        val result = withContext(Dispatchers.IO) {
            val key = getKey() ?: return@withContext SyncPeerResult.Failure(SyncPeerError.REJECTED)
            val local = dataMutex.withLock { mapper.get().export() }
            // Not while holding the lock: the other device may be syncing with this one at the same time
            val allowApiKeysOffTailnet = store.passphrase.isNotBlank()
            when (val answer = client.syncWithPeer(host, key, local, allowApiKeysOffTailnet)) {
                is SyncPeerResult.Failure -> answer
                is SyncPeerResult.Success -> SyncPeerResult.Success(
                    value = merge(answer.value),
                    from = answer.from,
                    latencyMillis = answer.latencyMillis
                )
            }
        }
        updatePeer(host) { peer ->
            when (result) {
                is SyncPeerResult.Success -> peer.copy(
                    deviceName = result.from.takeIf { it.isNotBlank() } ?: peer.deviceName,
                    lastSyncAt = System.currentTimeMillis(),
                    lastError = null
                )
                is SyncPeerResult.Failure -> peer.copy(lastError = result.error.name)
            }
        }
        return result
    }

    /**
     * @return how long another device took to answer, in milliseconds
     */
    suspend fun pingPeer(host: String): SyncPeerResult<Long> {
        _state.update { it.copy(pings = it.pings + (host to TailscaleSyncPing(isRunning = true))) }
        val result = withContext(Dispatchers.IO) {
            getKey()?.let { client.pingPeer(host, it) } ?: SyncPeerResult.Failure(SyncPeerError.REJECTED)
        }
        val ping = when (result) {
            is SyncPeerResult.Success -> TailscaleSyncPing(latencyMillis = result.value)
            is SyncPeerResult.Failure -> TailscaleSyncPing(error = result.error)
        }
        _state.update { it.copy(pings = it.pings + (host to ping)) }
        return result
    }

    /**
     * Called by the server, on one of its threads, when another device syncs with this one
     */
    private fun onExchange(remote: SyncBundle, from: String, remoteAddress: InetAddress): SyncBundle = runBlocking {
        // With the built-in default passphrase, API keys are only exchanged over Tailscale, not shared Wi-Fi
        val allowKeys = store.includeApiKeys &&
            (store.passphrase.isNotBlank() || TailscaleAddressDetector.isTailscaleAddress(remoteAddress))
        val incoming = if (allowKeys) remote else remote.copy(apiKeys = null)
        val result = dataMutex.withLock {
            val merged = SyncBundle.merge(mapper.get().export(), incoming, allowKeys)
            apply(merged)
            merged
        }
        if (!result.changes.isEmpty) {
            val report = TailscaleSyncReport(
                peers = 0,
                synced = 0,
                changes = result.changes,
                at = System.currentTimeMillis(),
                from = from.take(MAX_DEVICE_NAME_LENGTH)
            )
            _state.update { it.copy(report = report) }
        }
        if (allowKeys) result.bundle else result.bundle.copy(apiKeys = null)
    }

    private suspend fun merge(remote: SyncBundle): SyncChanges = dataMutex.withLock {
        // What this device has may have changed while waiting for the answer
        val merged = SyncBundle.merge(mapper.get().export(), remote, store.includeApiKeys)
        apply(merged)
        merged.changes
    }

    private suspend fun apply(result: SyncMergeResult) {
        if (result.adopted.isEmpty()) return
        isApplying = true
        try {
            mapper.get().apply(result)
        } finally {
            lastApplyAt = System.currentTimeMillis()
            isApplying = false
        }
    }

    @Synchronized
    private fun getKey(): SyncKey? {
        if (!store.isEnabled) return null
        val passphrase = store.passphrase
        cachedKey?.takeIf { it.first == passphrase }?.let { return it.second }
        return SyncCrypto.deriveKey(passphrase).also { cachedKey = passphrase to it }
    }

    private fun getDeviceName(): String {
        val name = try {
            Settings.Global.getString(context.contentResolver, "device_name")
        } catch (_: RuntimeException) {
            null
        }
        return (name?.takeIf { it.isNotBlank() } ?: Build.MODEL ?: "Android").take(MAX_DEVICE_NAME_LENGTH)
    }

    private fun updatePeer(host: String, update: (SyncPeer) -> SyncPeer) {
        synchronized(store) {
            store.peers = store.peers.map { if (it.host == host) update(it) else it }
        }
        publish()
    }

    private fun publish() {
        _state.update {
            it.copy(
                isEnabled = store.isEnabled,
                canUseLocalNetwork = canUseLocalNetwork(),
                passphrase = store.passphrase,
                includeApiKeys = store.includeApiKeys,
                peers = store.peers
            )
        }
    }

    /**
     * Other devices can only sync with this one while the app is open: listening all the time would need a
     * notification that never goes away
     */
    private fun updateServer() {
        scope.launch(Dispatchers.IO) {
            if (store.isEnabled && startedActivities > 0) {
                try {
                    val port = server.start()
                    if (canUseLocalNetwork()) nsd.register(port, getDeviceName())
                } catch (_: IOException) {
                    // The port is used by something else: this device can still sync with other ones
                }
                // The first frame is answered faster
                getKey()
            } else {
                stopServer()
            }
            _state.update { it.copy(isListening = server.isRunning) }
        }
    }

    private fun stopServer() {
        nsd.unregister()
        server.stop()
        _state.update { it.copy(isListening = false) }
    }

    private fun updateSchedule() {
        TailscaleSyncWorker.schedule(context, isReady())
    }

    private fun watchPreferences() {
        if (watchedPreferences.isNotEmpty()) return
        val names = listOf(
            context.packageName + "_preferences",
            OutdoorPresetStore.PREFERENCES_NAME,
            RadarPreferences.FILE_NAME,
            // The only key that many users have
            "source_" + SyncBundleMapper.AEMET_ID + "_preferences"
        )
        names.forEach { name ->
            val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            preferences.registerOnSharedPreferenceChangeListener(preferencesListener)
            watchedPreferences.add(preferences)
        }
    }

    companion object {
        private const val MAX_DEVICE_NAME_LENGTH = 64

        private const val QUIET_SYNC_DELAY_MILLIS = 3_000L
        private const val FOREGROUND_SYNC_INTERVAL_MILLIS = 60_000L
        private const val BACKGROUND_SYNC_INTERVAL_MILLIS = 15_000L
        private const val STOP_SERVER_DELAY_MILLIS = 15_000L

        /**
         * Settings that are changed by a sync are not changes made by the user
         */
        private const val APPLY_QUIET_MILLIS = 2_000L

        /**
         * Names under which what is synced is kept, in files that are watched
         */
        private val WATCHED_KEYS = setOf(
            "temperature_unit",
            "speed_unit",
            "precipitation_unit",
            "divergence_notification_switch",
            "divergence_sensitivity",
            "compare_models",
            OutdoorPresetStore.KEY_OUTDOOR_PRESET,
            RadarPreferences.KEY_WIND_VISIBLE,
            RadarPreferences.KEY_PLAYBACK_SPEED,
            SyncBundleMapper.KEY_API_KEY
        )
    }
}
