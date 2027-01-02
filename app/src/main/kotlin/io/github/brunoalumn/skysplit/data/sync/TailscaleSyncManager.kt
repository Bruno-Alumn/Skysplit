package io.github.brunoalumn.skysplit.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.text.format.DateFormat
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.SyncPeer
import io.github.brunoalumn.skysplit.core.model.SyncState
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.sync.SyncAccuracy
import io.github.brunoalumn.skysplit.core.sync.SyncAccuracyCity
import io.github.brunoalumn.skysplit.core.sync.SyncApiKeys
import io.github.brunoalumn.skysplit.core.sync.SyncBundle
import io.github.brunoalumn.skysplit.core.sync.SyncCities
import io.github.brunoalumn.skysplit.core.sync.SyncCity
import io.github.brunoalumn.skysplit.core.sync.SyncCompareModels
import io.github.brunoalumn.skysplit.core.sync.SyncCryptoException
import io.github.brunoalumn.skysplit.core.sync.SyncEnvelope
import io.github.brunoalumn.skysplit.core.sync.SyncPreferences
import io.github.brunoalumn.skysplit.core.sync.SyncReplayGuard
import io.github.brunoalumn.skysplit.core.sync.SyncSection
import io.github.brunoalumn.skysplit.core.sync.SyncSectionState
import io.github.brunoalumn.skysplit.core.sync.SyncSession
import io.github.brunoalumn.skysplit.core.sync.SyncUnits
import io.github.brunoalumn.skysplit.core.sync.TailscaleNetwork
import io.github.brunoalumn.skysplit.core.sync.TailscaleSyncCrypto
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.data.store.PersistedAppState
import io.github.brunoalumn.skysplit.data.store.SyncSecrets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Result of a verified peer TCP frame exchange, carrying the actual connected socket peer IP. */
data class VerifiedExchangeResult(
    val replyFrame: String,
    val remoteSocketIp: String?,
)

/**
 * Pure line-delimited TCP transport for `SKS1:` Tailscale Sync frames (wire-compatible with mac-companion).
 * Enforces a strict 512 KB frame limit before decoding and bounded connection/DNS timeouts.
 */
object SyncTcpTransport {
    const val MAX_FRAME_BYTES: Int = TailscaleSyncCrypto.MAX_FRAME_BYTES
    const val DEFAULT_TIMEOUT_MILLIS: Int = 6_000
    const val CONNECTION_READ_TIMEOUT_MILLIS: Int = 20_000
    private const val DNS_OVERHEAD_MILLIS: Long = 2_000L
    private const val TIMEOUT_STEP_MILLIS: Long = 50L

    /** Sends one `SKS1:` line and reads the single reply line from [host]:[port]. */
    suspend fun exchange(
        host: String,
        port: Int = TailscaleSyncCrypto.PORT,
        frame: String,
        timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
    ): String = exchangeWithVerifiedPeer(
        host = host,
        port = port,
        timeoutMillis = timeoutMillis,
        buildFrame = { frame },
    ).replyFrame

    /**
     * Connects to [host]:[port] FIRST, resolves the actual connected TCP peer socket IP
     * (`socket.inetAddress`), invokes [buildFrame] with that verified IP (so blank-passphrase
     * API key sharing can be gated strictly on the real connected IP rather than an unresolved
     * hostname), writes the frame, and reads the bounded reply line.
     */
    suspend fun exchangeWithVerifiedPeer(
        host: String,
        port: Int = TailscaleSyncCrypto.PORT,
        timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
        buildFrame: suspend (remoteSocketIp: String?) -> String,
    ): VerifiedExchangeResult = withContext(Dispatchers.IO) {
        val socket = Socket()
        val safeTimeoutMillis = timeoutMillis.coerceAtLeast(1)
        val budgetMillis = safeTimeoutMillis.toLong() + DNS_OVERHEAD_MILLIS
        val deadlineNanos = System.nanoTime() + budgetMillis * 1_000_000L
        try {
            withTimeout(budgetMillis) {
                // Blocking socket calls don't notice a timeout or a cancellation, unless the socket closes under them.
                val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        closeQuietly(socket)
                    }
                }
                socket.tcpNoDelay = true
                socket.soTimeout = safeTimeoutMillis
                socket.connect(InetSocketAddress(host, port), safeTimeoutMillis)

                val remoteIp = socket.inetAddress?.hostAddress?.let(SyncBundleBridge::normalizePeerHost)
                val frame = buildFrame(remoteIp)
                val frameBytes = (frame + "\n").toByteArray(Charsets.UTF_8)
                if (frameBytes.size > MAX_FRAME_BYTES + 1) {
                    throw SyncCryptoException(
                        SyncCryptoException.Reason.FRAME_TOO_LARGE,
                        "Outgoing sync frame exceeded $MAX_FRAME_BYTES bytes",
                    )
                }

                val output = socket.getOutputStream()
                output.write(frameBytes)
                output.flush()

                val reply = readFrameLine(BufferedInputStream(socket.getInputStream()), socket, deadlineNanos)
                    ?: throw IOException("No reply from peer")
                closer.cancel()
                VerifiedExchangeResult(replyFrame = reply, remoteSocketIp = remoteIp)
            }
        } catch (te: TimeoutCancellationException) {
            throw SocketTimeoutException("Sync connection timed out")
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            if (System.nanoTime() >= deadlineNanos) throw SocketTimeoutException("Sync connection timed out")
            throw e
        } finally {
            closeQuietly(socket)
        }
    }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    internal fun readFrameLine(
        input: BufferedInputStream,
        socket: Socket? = null,
        deadlineNanos: Long? = null,
    ): String? {
        val buffer = ByteArrayOutputStream(256)
        var socketTimeoutMillis = Long.MAX_VALUE
        while (true) {
            if (deadlineNanos != null) {
                val remainingMillis = (deadlineNanos - System.nanoTime()) / 1_000_000L
                if (remainingMillis <= 0) throw SocketTimeoutException("Sync frame deadline exceeded")
                // Not for every byte: each change is a system call, and a frame can have half a million bytes.
                if (socket != null && socketTimeoutMillis - remainingMillis >= TIMEOUT_STEP_MILLIS) {
                    val boundedTimeout = remainingMillis.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
                    socket.soTimeout = boundedTimeout
                    socketTimeoutMillis = remainingMillis
                }
            }
            val byte = input.read()
            if (byte == -1) {
                if (buffer.size() == 0) return null
                return decodeValidatedFrameBytes(buffer.toByteArray())
            }
            if (byte == '\n'.code) {
                return decodeValidatedFrameBytes(buffer.toByteArray())
            }
            if (buffer.size() > MAX_FRAME_BYTES || (buffer.size() == MAX_FRAME_BYTES && byte != '\r'.code)) {
                throw SyncCryptoException(
                    SyncCryptoException.Reason.FRAME_TOO_LARGE,
                    "Sync frame exceeded $MAX_FRAME_BYTES bytes",
                )
            }
            buffer.write(byte)
        }
    }

    private fun decodeValidatedFrameBytes(raw: ByteArray): String {
        var end = raw.size
        while (end > 0 && raw[end - 1] == '\r'.code.toByte()) {
            end--
        }
        if (end > MAX_FRAME_BYTES) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.FRAME_TOO_LARGE,
                "Sync frame exceeded $MAX_FRAME_BYTES bytes",
            )
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw, 0, end))
                .toString()
        } catch (e: CharacterCodingException) {
            throw SyncCryptoException(
                SyncCryptoException.Reason.MALFORMED_FRAME,
                "Invalid UTF-8 frame",
                e,
            )
        }
    }
}

/**
 * Bounded coroutine TCP server socket that answers line-delimited `SKS1:` sync frames.
 * Starts ONLY when explicitly started, bounds concurrent sockets (16), total connection
 * lifetime (20s), max frames per connection (32), and max frame size (512 KB), and closes its
 * listening socket immediately on [stop].
 */
class SyncTcpServer(
    private val port: Int = TailscaleSyncCrypto.PORT,
    private val scope: CoroutineScope,
    private val onFrame: suspend (frame: String, remoteHost: String?) -> String?,
) {
    private val connectionLimit = Semaphore(MAX_CONCURRENT_CONNECTIONS)
    private val activeSockets: MutableSet<Socket> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    val boundPort: Int
        get() = serverSocket?.localPort ?: -1

    val isListening: Boolean
        get() = serverSocket?.let { !it.isClosed && it.isBound } == true

    @Synchronized
    fun start(): Result<Int> {
        if (isListening) return Result.success(boundPort)
        return runCatching {
            val socket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
            serverSocket = socket
            acceptJob = scope.launch(Dispatchers.IO) {
                try {
                    while (isActive && !socket.isClosed) {
                        val client = try {
                            socket.accept()
                        } catch (_: IOException) {
                            break
                        }
                        if (!connectionLimit.tryAcquire()) {
                            try {
                                client.close()
                            } catch (_: Exception) {
                            }
                            continue
                        }
                        activeSockets.add(client)
                        // Also runs when stop() cancels the job before it starts.
                        launch(Dispatchers.IO) { handleClient(client) }.invokeOnCompletion {
                            activeSockets.remove(client)
                            try {
                                client.close()
                            } catch (_: Exception) {
                            }
                            connectionLimit.release()
                        }
                    }
                } finally {
                    synchronized(this@SyncTcpServer) {
                        if (serverSocket === socket) {
                            serverSocket = null
                        }
                    }
                    try {
                        socket.close()
                    } catch (_: Exception) {
                    }
                }
            }
            socket.localPort
        }
    }

    @Synchronized
    fun restart(): Result<Int> {
        stop()
        return start()
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        val socket = serverSocket
        serverSocket = null
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        val toClose = activeSockets.toList()
        activeSockets.clear()
        for (client in toClose) {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun handleClient(client: Socket) {
        try {
            client.tcpNoDelay = true
            val deadlineNanos = System.nanoTime() + CONNECTION_LIFETIME_MILLIS * 1_000_000L
            val remoteHost = client.inetAddress?.hostAddress?.let(SyncBundleBridge::normalizePeerHost)
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()

            var linesRead = 0
            while (!client.isClosed && linesRead < MAX_FRAMES_PER_CONNECTION) {
                val remainingMillis = (deadlineNanos - System.nanoTime()) / 1_000_000L
                if (remainingMillis <= 0L) break
                client.soTimeout = remainingMillis.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

                val line = try {
                    SyncTcpTransport.readFrameLine(input, client, deadlineNanos)
                } catch (_: IOException) {
                    null
                } catch (_: SyncCryptoException) {
                    null
                } ?: break

                linesRead++
                if (line.isBlank()) continue

                val reply = onFrame(line, remoteHost) ?: break
                val replyBytes = (reply + "\n").toByteArray(Charsets.UTF_8)
                if (replyBytes.size > SyncTcpTransport.MAX_FRAME_BYTES + 1) break
                output.write(replyBytes)
                output.flush()
            }
        } catch (_: IOException) {
            // Peer closed or timed out; exit cleanly.
        } finally {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val MAX_CONCURRENT_CONNECTIONS: Int = 16
        private const val CONNECTION_LIFETIME_MILLIS: Long = SyncTcpTransport.CONNECTION_READ_TIMEOUT_MILLIS.toLong()
        internal const val MAX_FRAMES_PER_CONNECTION: Int = 32
    }
}

/**
 * Pure conversion & section-timestamp tracking between [PersistedAppState] and [SyncBundle].
 */
object SyncBundleBridge {
    fun buildOutgoing(
        state: PersistedAppState,
        resolvedClock24h: Boolean,
        nowMillis: Long,
        aemetApiKey: String = "",
        aemetKeyUpdatedAt: Long = 0L,
        includeApiKeys: Boolean = false,
        accuracy: SyncAccuracy? = null,
    ): Pair<SyncBundle, Map<String, SyncSectionState>> {
        val nextSections = LinkedHashMap<String, SyncSectionState>(state.syncSections)

        val syncCityItems = state.savedCities
            .map { SyncCity.fromCity(it) }
            .let { SyncCities(updatedAt = 0L, items = it).sanitized().items }
        val citiesFp = citiesFingerprint(syncCityItems)
        val citiesSection = SyncSectionState.resolve(
            previous = nextSections[SyncSection.CITIES.id],
            fingerprint = citiesFp,
            isDefault = syncCityItems.isEmpty(),
            nowMillis = nowMillis,
        )
        nextSections[SyncSection.CITIES.id] = citiesSection

        val modelIds = WeatherModel.entries.filter { it in state.settings.enabledModels }.map { it.wireId }
        val modelsFp = modelIds.joinToString(",")
        val modelsSection = SyncSectionState.resolve(
            previous = nextSections[SyncSection.COMPARE_MODELS.id],
            fingerprint = modelsFp,
            isDefault = state.settings.enabledModels == WeatherModel.defaultEnabled,
            nowMillis = nowMillis,
        )
        nextSections[SyncSection.COMPARE_MODELS.id] = modelsSection

        val units = SyncUnits.fromSettings(state.settings, updatedAt = 0L, resolvedClock24h = resolvedClock24h)
        val unitsFp = unitsFingerprint(units)
        val defaultSettings = AppSettings()
        val isDefaultUnits = state.settings.tempUnit == defaultSettings.tempUnit &&
            state.settings.windUnit == defaultSettings.windUnit &&
            state.settings.precipUnit == defaultSettings.precipUnit &&
            state.settings.pressureUnit == defaultSettings.pressureUnit &&
            state.settings.clockFormat == defaultSettings.clockFormat
        val unitsSection = SyncSectionState.resolve(
            previous = nextSections[SyncSection.UNITS.id],
            fingerprint = unitsFp,
            isDefault = isDefaultUnits,
            nowMillis = nowMillis,
        )
        nextSections[SyncSection.UNITS.id] = unitsSection

        val prefs = SyncPreferences.fromSettings(state.settings, updatedAt = 0L)
        val prefsFp = preferencesFingerprint(prefs)
        val isDefaultPrefs = state.settings.outdoorPreset == defaultSettings.outdoorPreset &&
            state.settings.customOutdoorThresholds == defaultSettings.customOutdoorThresholds &&
            state.settings.radarWindOverlay == defaultSettings.radarWindOverlay &&
            state.settings.radarCityPins == defaultSettings.radarCityPins &&
            state.settings.radarPlaybackSpeed == defaultSettings.radarPlaybackSpeed &&
            state.settings.divergenceAlertsEnabled == defaultSettings.divergenceAlertsEnabled &&
            state.settings.divergenceStrictMode == defaultSettings.divergenceStrictMode &&
            state.settings.rainStartingAlertsEnabled == defaultSettings.rainStartingAlertsEnabled &&
            state.settings.severeWeatherAlertsEnabled == defaultSettings.severeWeatherAlertsEnabled &&
            state.settings.alertRainThresholdMm == defaultSettings.alertRainThresholdMm &&
            state.settings.alertTempSpreadC == defaultSettings.alertTempSpreadC &&
            state.settings.quietHoursEnabled == defaultSettings.quietHoursEnabled &&
            state.settings.quietHoursStartHour == defaultSettings.quietHoursStartHour &&
            state.settings.quietHoursEndHour == defaultSettings.quietHoursEndHour &&
            state.settings.weightConsensusByAccuracy == defaultSettings.weightConsensusByAccuracy &&
            state.settings.showAirQuality == defaultSettings.showAirQuality &&
            state.settings.aqiScale == defaultSettings.aqiScale
        val prefsSection = SyncSectionState.resolve(
            previous = nextSections[SyncSection.PREFERENCES.id],
            fingerprint = prefsFp,
            isDefault = isDefaultPrefs,
            nowMillis = nowMillis,
        )
        nextSections[SyncSection.PREFERENCES.id] = prefsSection

        val apiKeysSection = if (includeApiKeys) {
            val cleanKey = SyncApiKeys.sanitize(aemetApiKey).orEmpty()
            val map = if (cleanKey.isNotEmpty()) mapOf(SyncApiKeys.KEY_AEMET to cleanKey) else emptyMap()
            val safeNow = nowMillis.coerceAtLeast(0L)
            val maxReasonable = if (safeNow > Long.MAX_VALUE - SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS) {
                Long.MAX_VALUE
            } else {
                safeNow + SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS
            }
            val resolvedUpdatedAt = when {
                aemetKeyUpdatedAt > 0L -> {
                    if (safeNow > 0L && aemetKeyUpdatedAt > maxReasonable) safeNow else aemetKeyUpdatedAt
                }
                // Deterministic legacy epoch (1L) instead of fabricating `nowMillis` on every sync,
                // so an unstamped migrated key shares to empty peers (1L > 0L) without clobbering newer peer keys.
                map.isNotEmpty() -> LEGACY_UNSTAMPED_KEY_EPOCH_MILLIS
                else -> 0L
            }
            SyncApiKeys(updatedAt = resolvedUpdatedAt, keys = map)
        } else {
            null
        }

        val bundle = SyncBundle(
            schemaVersion = SyncBundle.CURRENT_SCHEMA_VERSION,
            cities = SyncCities(updatedAt = citiesSection.updatedAt, items = syncCityItems),
            compareModels = SyncCompareModels(updatedAt = modelsSection.updatedAt, selectedIds = modelIds),
            units = units.copy(updatedAt = unitsSection.updatedAt),
            preferences = prefs.copy(updatedAt = prefsSection.updatedAt),
            apiKeys = apiKeysSection,
            accuracy = accuracy?.sanitized(nowMillis)?.takeUnless { it.isEmpty() },
        )
        return bundle to nextSections
    }

    /**
     * Builds a sanitized, capped [SyncAccuracy] payload from local cities and their disk histories.
     * Merges histories for local cities that share the same canonical `coordKey` (e.g., current
     * location overlapping a saved city) via [AccuracyEngine.mergeHistories].
     */
    fun buildOutgoingAccuracy(
        cities: List<City>,
        historiesByCityId: Map<String, AccuracyHistoryFile>,
        nowMillis: Long,
    ): SyncAccuracy? {
        if (cities.isEmpty() || historiesByCityId.isEmpty()) return null
        val syncCities = ArrayList<SyncAccuracyCity>(cities.size)
        for (city in cities) {
            val history = historiesByCityId[city.id] ?: continue
            if (history.buckets.isEmpty() && history.pending.isEmpty()) continue
            syncCities.add(SyncAccuracyCity.fromHistory(city, history))
        }
        if (syncCities.isEmpty()) return null
        return SyncAccuracy(
            updatedAt = nowMillis.coerceAtLeast(0L),
            cities = syncCities,
        ).sanitized(nowMillis).takeUnless { it.isEmpty() }
    }

    /** Matches a remote [SyncAccuracyCity] against all local cities sharing its canonical coordinates. */
    fun matchLocalCitiesForAccuracy(
        syncCity: SyncAccuracyCity,
        localCities: List<City>,
    ): List<City> {
        if (localCities.isEmpty()) return emptyList()
        return localCities.filter { city ->
            SyncAccuracyCity.matchesCity(syncCity.coordKey, city)
        }
    }

    fun applyMerged(
        current: PersistedAppState,
        merged: SyncBundle,
        adopted: Set<SyncSection>,
        baseSections: Map<String, SyncSectionState>,
    ): PersistedAppState {
        var nextCities = current.savedCities
        var nextSettings = current.settings
        val nextSections = LinkedHashMap<String, SyncSectionState>(baseSections)

        if (SyncSection.CITIES in adopted && merged.cities != null) {
            val validItems = merged.cities.sanitized().items
            if (validItems.isNotEmpty() || merged.cities.items.isEmpty()) {
                val resolvedCities = ArrayList<City>(validItems.size)
                for (syncCity in validItems) {
                    val candidate = syncCity.toCity()
                    val existing = current.savedCities.firstOrNull { saved ->
                        Formatters.isSameCity(saved, candidate)
                    }
                    val chosen = existing ?: candidate
                    if (resolvedCities.none { Formatters.isSameCity(it, chosen) }) {
                        resolvedCities.add(chosen)
                        if (resolvedCities.size >= SyncBundle.MAX_SYNC_CITIES) break
                    }
                }
                nextCities = resolvedCities
                val sanitizedSyncCities = nextCities.map { SyncCity.fromCity(it) }
                nextSections[SyncSection.CITIES.id] = SyncSectionState(
                    fingerprint = citiesFingerprint(sanitizedSyncCities),
                    updatedAt = merged.cities.updatedAt.coerceAtLeast(0L),
                )
            }
        }

        if (SyncSection.COMPARE_MODELS in adopted && merged.compareModels != null) {
            val models = merged.compareModels.toWeatherModels()
            nextSettings = nextSettings.copy(enabledModels = models)
            val fp = WeatherModel.entries.filter { it in models }.joinToString(",") { it.wireId }
            nextSections[SyncSection.COMPARE_MODELS.id] = SyncSectionState(
                fingerprint = fp,
                updatedAt = merged.compareModels.updatedAt.coerceAtLeast(0L),
            )
        }

        if (SyncSection.UNITS in adopted && merged.units != null) {
            val u = merged.units
            nextSettings = nextSettings.copy(
                tempUnit = u.toTempUnit() ?: nextSettings.tempUnit,
                windUnit = u.toWindUnit() ?: nextSettings.windUnit,
                precipUnit = u.toPrecipUnit() ?: nextSettings.precipUnit,
                pressureUnit = u.toPressureUnit() ?: nextSettings.pressureUnit,
                clockFormat = u.clock24h?.let { if (it) ClockFormat.H24 else ClockFormat.H12 } ?: nextSettings.clockFormat,
            )
            val effectiveClock24h = u.clock24h ?: (nextSettings.clockFormat != ClockFormat.H12)
            val canonicalUnits = SyncUnits.fromSettings(nextSettings, updatedAt = 0L, resolvedClock24h = effectiveClock24h)
            nextSections[SyncSection.UNITS.id] = SyncSectionState(
                fingerprint = unitsFingerprint(canonicalUnits),
                updatedAt = u.updatedAt.coerceAtLeast(0L),
            )
        }

        if (SyncSection.PREFERENCES in adopted && merged.preferences != null) {
            val p = merged.preferences.sanitized()
            val safeRain = p.alertRainThresholdMm.takeIf { it.isFinite() }?.coerceIn(0.5, 25.0)
                ?: nextSettings.alertRainThresholdMm
            val safeSpread = p.alertTempSpreadC.takeIf { it.isFinite() }?.coerceIn(1.5, 15.0)
                ?: nextSettings.alertTempSpreadC
            nextSettings = nextSettings.copy(
                outdoorPreset = p.toOutdoorPresetStrict() ?: nextSettings.outdoorPreset,
                customOutdoorThresholds = p.toCustomOutdoorThresholds(nextSettings.customOutdoorThresholds),
                radarWindOverlay = p.radarWindOverlay,
                radarCityPins = p.radarCityPins ?: nextSettings.radarCityPins,
                radarPlaybackSpeed = if (p.radarSpeed >= 2) 2 else 1,
                divergenceAlertsEnabled = p.divergenceAlerts,
                divergenceStrictMode = p.divergenceStrict,
                rainStartingAlertsEnabled = p.rainStartingAlerts,
                severeWeatherAlertsEnabled = p.effectiveSevereWeatherAlerts,
                alertRainThresholdMm = safeRain,
                alertTempSpreadC = safeSpread,
                quietHoursEnabled = p.quietHoursEnabled,
                quietHoursStartHour = ((p.quietHoursStartHour % 24) + 24) % 24,
                quietHoursEndHour = ((p.quietHoursEndHour % 24) + 24) % 24,
                weightConsensusByAccuracy = p.weightConsensusByAccuracy,
                showAirQuality = p.effectiveShowAirQuality,
                aqiScale = p.toAqiScale() ?: nextSettings.aqiScale,
            )
            val canonicalPrefs = SyncPreferences.fromSettings(nextSettings, updatedAt = 0L)
            nextSections[SyncSection.PREFERENCES.id] = SyncSectionState(
                fingerprint = preferencesFingerprint(canonicalPrefs),
                updatedAt = p.updatedAt.coerceAtLeast(0L),
            )
        }

        return current.copy(
            settings = nextSettings,
            savedCities = nextCities,
            syncSections = nextSections,
        )
    }

    private fun citiesFingerprint(items: List<SyncCity>): String = items.joinToString("|") {
        "${it.name}|${it.country}|${String.format(Locale.US, "%.4f,%.4f", it.latitude, it.longitude)}"
    }

    private fun unitsFingerprint(units: SyncUnits): String =
        "${units.temperature}|${units.speed}|${units.precipitation.orEmpty()}|${units.clock24h}|${units.pressure.orEmpty()}"

    private fun preferencesFingerprint(prefs: SyncPreferences): String =
        "${prefs.outdoorPreset}|${prefs.radarWindOverlay}|${prefs.radarSpeed}|${prefs.divergenceAlerts}|${prefs.divergenceStrict}|${prefs.rainStartingAlerts}|${prefs.effectiveSevereWeatherAlerts}|${prefs.alertRainThresholdMm}|${prefs.alertTempSpreadC}|${prefs.quietHoursEnabled}|${prefs.quietHoursStartHour}|${prefs.quietHoursEndHour}|${prefs.weightConsensusByAccuracy}|${prefs.effectiveShowAirQuality}|${prefs.aqiScale.orEmpty()}|${prefs.customOutdoorMaxWindKmh}|${prefs.customOutdoorMaxCloudPct}|${prefs.customOutdoorMinTempC}|${prefs.customOutdoorMaxTempC}|${prefs.customOutdoorDaylightMode.orEmpty()}|${prefs.effectiveRadarCityPins}"

    private const val MAX_PEER_HOST_LENGTH = 255
    internal const val LEGACY_UNSTAMPED_KEY_EPOCH_MILLIS = 1L

    fun normalizePeerHost(raw: String): String {
        var host = raw.trim()
        if (host.isEmpty()) return ""
        if (host.any { it.isWhitespace() || Character.isISOControl(it) }) return ""
        if (host.startsWith("http://", ignoreCase = true)) host = host.substring(7)
        if (host.startsWith("https://", ignoreCase = true)) host = host.substring(8)
        host = host.substringBefore('/')
        if (host.startsWith('[')) {
            val closeIdx = host.indexOf(']')
            if (closeIdx <= 1) return ""
            val afterBracket = host.substring(closeIdx + 1)
            if (afterBracket.isNotEmpty()) {
                if (afterBracket.startsWith(':')) {
                    val portPart = afterBracket.substring(1)
                    if (portPart.isEmpty() || !portPart.all(Char::isDigit)) return ""
                } else if (!afterBracket.startsWith('%')) {
                    return ""
                }
            }
            host = host.substring(1, closeIdx)
        } else {
            val colonIdx = host.lastIndexOf(':')
            if (colonIdx > 0 && host.indexOf(':') == colonIdx) {
                val portPart = host.substring(colonIdx + 1)
                if (portPart.isNotEmpty() && portPart.all(Char::isDigit)) {
                    host = host.substring(0, colonIdx)
                } else {
                    return ""
                }
            }
        }
        val scopeIdx = host.indexOf('%')
        if (scopeIdx >= 0) host = host.substring(0, scopeIdx)
        if (host.startsWith("::ffff:", ignoreCase = true)) {
            val v4 = host.substring(7)
            if (TailscaleNetwork.ipv4Bytes(v4) != null) {
                host = v4
            }
        }
        host = host.trim()
        if (host.isEmpty() || host.length > MAX_PEER_HOST_LENGTH) return ""
        if (host.any { it.isWhitespace() || Character.isISOControl(it) }) return ""
        return if (isValidPeerHost(host)) host else ""
    }

    private fun isValidPeerHost(host: String): Boolean {
        if (TailscaleNetwork.ipv4Bytes(host) != null) return true
        if (TailscaleNetwork.ipv6Bytes(host) != null) return true
        if (host.contains(':')) return false
        val withoutTrailingDot = host.trimEnd('.')
        if (withoutTrailingDot.isEmpty() || withoutTrailingDot.length > MAX_PEER_HOST_LENGTH) return false
        val labels = withoutTrailingDot.split('.')
        return labels.all { label ->
            label.isNotEmpty() &&
                label.length <= 63 &&
                label.first() != '-' &&
                label.last() != '-' &&
                label.all { ch -> ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' }
        }
    }

    /**
     * Checks whether any local section has changed relative to [state.syncSections] without
     * mutating timestamps, used to avoid redundant echo syncs after receiving remote state.
     */
    fun hasPendingLocalChanges(
        state: PersistedAppState,
        resolvedClock24h: Boolean,
    ): Boolean {
        val (_, nextSections) = buildOutgoing(
            state = state,
            resolvedClock24h = resolvedClock24h,
            nowMillis = 1L,
            includeApiKeys = false,
        )
        // If no sections were tracked yet, any non-default section counts as pending.
        if (state.syncSections.isEmpty()) {
            return nextSections.values.any { it.updatedAt > 0L }
        }
        for ((key, next) in nextSections) {
            val prev = state.syncSections[key] ?: return true
            if (prev.fingerprint != next.fingerprint) return true
        }
        return false
    }

    /**
     * Auto-learns any valid incoming Tailscale peer (`100.64.0.0/10`) into the saved peer list,
     * or updates an existing saved peer's device name and last-sync timestamp.
     */
    fun upsertIncomingTailscalePeer(
        peers: List<SyncPeer>,
        remoteHost: String?,
        deviceName: String,
        nowMillis: Long,
        wasSyncExchange: Boolean,
    ): List<SyncPeer> {
        val normalized = remoteHost?.let(::normalizePeerHost).orEmpty()
        if (normalized.isEmpty()) return peers
        val cleanName = deviceName.trim()
        val existingIdx = peers.indexOfFirst { it.host.equals(normalized, ignoreCase = true) }
        if (existingIdx >= 0) {
            val existing = peers[existingIdx]
            val updated = existing.copy(
                deviceName = cleanName.ifBlank { existing.deviceName },
                lastSyncMillis = if (wasSyncExchange) nowMillis else existing.lastSyncMillis,
                lastError = null,
            )
            return peers.toMutableList().apply { set(existingIdx, updated) }
        }
        if (!TailscaleNetwork.isTailscaleAddress(normalized)) return peers
        val incoming = SyncPeer(
            host = normalized,
            deviceName = cleanName.take(64),
            lastSyncMillis = if (wasSyncExchange) nowMillis else null,
            lastError = null,
        )
        if (peers.size < SyncBundle.MAX_SYNC_PEERS) {
            return peers + incoming
        }
        val evictIdx = peers.indices.minByOrNull { peers[it].lastSyncMillis ?: Long.MIN_VALUE } ?: return peers
        return peers.toMutableList().apply {
            removeAt(evictIdx)
            add(incoming)
        }
    }

    /** Masks a private API key for safe display in UI without exposing the full credential. */
    fun maskApiKey(raw: String): String {
        val key = raw.trim()
        if (key.isEmpty()) return ""
        return if (key.length <= 10) {
            "${key.take(2)}••••${key.takeLast(2)}"
        } else {
            "${key.take(6)}••••${key.takeLast(4)}"
        }
    }
}

/**
 * Battery-disciplined Tailscale Sync coordinator for Android:
 * - Enabled by default; auto-starts TCP listener on port 47835 ONLY when `syncEnabled == true`
 *   and a Tailscale CGNAT interface (`100.64.0.0/10`) is active, stopping immediately when off.
 * - Freely shares & accepts the AEMET API key across Tailscale peers (`100.64.0.0/10` / `.ts.net`)
 *   even with a blank passphrase.
 * - Automatically remembers incoming Tailscale peers so bidirectional sync works effortlessly.
 * - NSD `_skysplit-sync._tcp` peer discovery runs while Settings is open (plus a short 8s launch
 *   burst when Tailscale is up and no peers are saved yet).
 */
class TailscaleSyncManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val appStore: AppStore,
    private val onRemoteStateApplied: (PersistedAppState) -> Unit,
    private val onAemetKeyChanged: (String) -> Unit = {},
    private val onAccuracySynced: (updatedCityIds: Set<String>, peerLabel: String) -> Unit = { _, _ -> },
    private val activeCityProvider: () -> City? = { null },
) {
    private val _syncState = MutableStateFlow(SyncState())
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    private val deviceName: String = buildDeviceName()
    val deviceNameLabel: String get() = deviceName
    private val sessionMutex = Mutex()
    private val mergeMutex = Mutex()
    private val syncOperationMutex = Mutex()
    private val lifecycleMutex = Mutex()
    private val syncInProgress = AtomicBoolean(false)
    private val syncPending = AtomicBoolean(false)
    private val isClosed = AtomicBoolean(false)
    private val passphraseGeneration = AtomicLong(0L)
    private var session: SyncSession? = null
    private var passphraseJob: Job? = null
    private var autoSyncJob: Job? = null

    /** A change of this device that no sync has picked up yet: a later call without one must not forget it. */
    private val owesLocalMutation = AtomicBoolean(false)
    private var accuracyAutoSyncJob: Job? = null
    private var launchDiscoveryJob: Job? = null
    private var networkChangeJob: Job? = null

    private val connectivityManager: ConnectivityManager? by lazy {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }
    private val networkCallbackRegistered = AtomicBoolean(false)
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = scheduleNetworkReevaluate()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
            scheduleNetworkReevaluate()
        override fun onLost(network: Network) = scheduleNetworkReevaluate()
    }

    private val tcpServer = SyncTcpServer(
        port = TailscaleSyncCrypto.PORT,
        scope = scope,
        onFrame = ::handleIncomingFrame,
    )

    private val nsdManager: NsdManager? by lazy {
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    }
    private val nsdExecutorLazy = lazy { Executors.newSingleThreadExecutor() }
    private val nsdExecutor by nsdExecutorLazy
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var activeServiceInfoCallbacks: MutableList<Any> = ArrayList()
    private val nsdLock = Any()

    suspend fun initialize() {
        var persisted = appStore.readSettings()
        val effectiveEnabled = persisted.effectiveSyncEnabled
        if (!persisted.syncEnabled && !persisted.syncEnabledUserOverride) {
            persisted = appStore.updateSettings { state ->
                state.copy(
                    syncEnabled = true,
                    syncApiKeys = true,
                    settings = state.settings.copy(syncEnabled = true, syncApiKeys = true),
                )
            }
        }
        val secrets = appStore.readSyncSecrets()
        val localIp = withContext(Dispatchers.IO) { TailscaleNetwork.localTailscaleAddress() }

        _syncState.update {
            it.copy(
                isEnabled = effectiveEnabled,
                passphrase = secrets.passphrase,
                syncApiKeys = persisted.syncApiKeys,
                hasAemetKey = secrets.aemetApiKey.isNotBlank(),
                aemetApiKeyPreview = SyncBundleBridge.maskApiKey(secrets.aemetApiKey),
                aemetKeySyncedFromPeer = secrets.aemetKeySourcePeer,
                localAddress = localIp,
                peers = persisted.syncPeers,
            )
        }

        if (effectiveEnabled) {
            registerNetworkCallback()
            if (localIp != null) {
                ensureSession(secrets.passphrase)
                startListener()
                if (persisted.syncPeers.isNotEmpty()) {
                    syncNow()
                } else {
                    startLaunchDiscoveryBurst()
                }
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        scope.launch {
            lifecycleMutex.withLock {
                if (isClosed.get()) return@withLock
                appStore.updateSettings { state ->
                    state.copy(
                        syncEnabled = enabled,
                        syncEnabledUserOverride = true,
                        settings = state.settings.copy(syncEnabled = enabled),
                    )
                }
                val localIp = withContext(Dispatchers.IO) { TailscaleNetwork.localTailscaleAddress() }
                if (enabled) {
                    val passphrase = _syncState.value.passphrase
                    _syncState.update {
                        it.copy(
                            isEnabled = true,
                            localAddress = localIp,
                            lastError = null,
                        )
                    }
                    registerNetworkCallback()
                    ensureSession(passphrase)
                    if (localIp != null) {
                        startListener()
                        if (_syncState.value.peers.isNotEmpty()) {
                            syncNow()
                        }
                    }
                } else {
                    unregisterNetworkCallback()
                    passphraseJob?.cancel()
                    autoSyncJob?.cancel()
                    accuracyAutoSyncJob?.cancel()
                    launchDiscoveryJob?.cancel()
                    networkChangeJob?.cancel()
                    stopPeerDiscovery()
                    stopListener()
                    _syncState.update {
                        it.copy(
                            isEnabled = false,
                            isListening = false,
                            isSyncing = false,
                            localAddress = localIp,
                            nearbyPeers = emptyList(),
                            lastError = null,
                        )
                    }
                }
            }
        }
    }

    fun setPassphrase(raw: String) {
        val trimmed = raw.trim()
        val generation = passphraseGeneration.incrementAndGet()
        _syncState.update { it.copy(passphrase = trimmed, lastError = null) }
        passphraseJob?.cancel()
        passphraseJob = scope.launch {
            if (passphraseGeneration.get() != generation) return@launch
            appStore.updateSyncSecrets { current ->
                if (passphraseGeneration.get() == generation) {
                    current.copy(passphrase = trimmed)
                } else {
                    current
                }
            }
            if (passphraseGeneration.get() != generation) return@launch
            if (_syncState.value.isEnabled) {
                val applied = recreateSession(trimmed, expectedGeneration = generation)
                if (applied && passphraseGeneration.get() == generation && _syncState.value.peers.isNotEmpty()) {
                    syncNow()
                }
            } else {
                sessionMutex.withLock {
                    if (passphraseGeneration.get() == generation) {
                        session = null
                    }
                }
            }
        }
    }

    fun generatePassphrase() {
        setPassphrase(TailscaleSyncCrypto.generatePassphrase())
    }

    fun setSyncApiKeys(enabled: Boolean) {
        _syncState.update { it.copy(syncApiKeys = enabled, lastError = null) }
        scope.launch {
            appStore.updateSettings { state ->
                state.copy(
                    syncApiKeys = enabled,
                    settings = state.settings.copy(syncApiKeys = enabled),
                )
            }
            if (enabled && _syncState.value.isEnabled && _syncState.value.peers.isNotEmpty()) {
                syncNow()
            }
        }
    }

    fun setAemetApiKey(raw: String) {
        val sanitized = SyncApiKeys.sanitize(raw)
        if (sanitized == null) {
            _syncState.update { it.copy(lastError = "AEMET key is too long") }
            return
        }
        scope.launch {
            val now = System.currentTimeMillis()
            val updated = mergeMutex.withLock {
                appStore.updateSyncSecrets { current ->
                    val maxReasonable = if (now > Long.MAX_VALUE - SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS) {
                        Long.MAX_VALUE
                    } else {
                        now + SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS
                    }
                    val stamped = when {
                        current.aemetKeyUpdatedAt < 0L -> now
                        current.aemetKeyUpdatedAt > maxReasonable -> now
                        current.aemetKeyUpdatedAt == Long.MAX_VALUE -> Long.MAX_VALUE
                        else -> maxOf(now, current.aemetKeyUpdatedAt + 1L)
                    }
                    current.copy(
                        aemetApiKey = sanitized,
                        aemetKeyUpdatedAt = stamped,
                        aemetKeySourcePeer = null,
                    )
                }
            }
            _syncState.update {
                it.copy(
                    hasAemetKey = updated.aemetApiKey.isNotBlank(),
                    aemetApiKeyPreview = SyncBundleBridge.maskApiKey(updated.aemetApiKey),
                    aemetKeySyncedFromPeer = null,
                    lastError = null,
                )
            }
            onAemetKeyChanged(updated.aemetApiKey)
            if (_syncState.value.isEnabled && _syncState.value.syncApiKeys && _syncState.value.peers.isNotEmpty()) {
                syncNow()
            }
        }
    }

    /**
     * Debounced automatic tailnet sync triggered when cities, models, or units change locally.
     * Skips silently when sync is off, no peers are remembered yet, Tailscale is inactive,
     * or no local section actually changed (preventing ping-pong echo loops).
     */
    fun scheduleAutoSync(hasLocalMutation: Boolean = false) {
        val current = _syncState.value
        if (!current.isEnabled || current.peers.isEmpty()) return
        if (hasLocalMutation) owesLocalMutation.set(true)
        autoSyncJob?.cancel()
        autoSyncJob = scope.launch {
            delay(AUTO_SYNC_DEBOUNCE_MILLIS)
            val persisted = appStore.readSettings()
            if (!owesLocalMutation.get() &&
                !SyncBundleBridge.hasPendingLocalChanges(persisted, resolveClock24h(persisted.settings.clockFormat))
            ) {
                return@launch
            }
            val localIp = withContext(Dispatchers.IO) { TailscaleNetwork.localTailscaleAddress() }
            if (localIp != null) {
                if (!tcpServer.isListening && _syncState.value.isEnabled) {
                    ensureSession(_syncState.value.passphrase)
                    startListener()
                }
                owesLocalMutation.set(false)
                syncNow()
            }
        }
    }

    /**
     * Debounced tailnet sync triggered after local accuracy capture/verification so peers pool
     * verified observations and hand off pending snapshots before sleep.
     */
    fun scheduleAccuracySync() {
        val current = _syncState.value
        if (!current.isEnabled || current.peers.isEmpty() || isClosed.get()) return
        accuracyAutoSyncJob?.cancel()
        accuracyAutoSyncJob = scope.launch {
            delay(ACCURACY_SYNC_DEBOUNCE_MILLIS)
            if (isClosed.get() || !_syncState.value.isEnabled) return@launch
            val localIp = withContext(Dispatchers.IO) { TailscaleNetwork.localTailscaleAddress() }
            if (localIp != null) {
                if (!tcpServer.isListening && _syncState.value.isEnabled) {
                    ensureSession(_syncState.value.passphrase)
                    startListener()
                }
                syncNow()
            }
        }
    }

    fun addPeer(rawHost: String) {
        val host = SyncBundleBridge.normalizePeerHost(rawHost)
        if (host.isEmpty()) return
        val existingNearby = _syncState.value.nearbyPeers.firstOrNull { it.host.equals(host, ignoreCase = true) }
        val newPeer = SyncPeer(
            host = host,
            deviceName = existingNearby?.deviceName.orEmpty(),
        )
        scope.launch {
            val updated = appStore.updateSettings { state ->
                if (state.syncPeers.any { it.host.equals(host, ignoreCase = true) }) {
                    state
                } else {
                    val nextPeers = if (state.syncPeers.size < SyncBundle.MAX_SYNC_PEERS) {
                        state.syncPeers + newPeer
                    } else {
                        state.syncPeers.drop(1) + newPeer
                    }
                    state.copy(syncPeers = nextPeers)
                }
            }
            _syncState.update { it.copy(peers = updated.syncPeers, lastError = null) }
            if (_syncState.value.isEnabled) {
                syncNow()
            }
        }
    }

    fun removePeer(host: String) {
        scope.launch {
            val updated = appStore.updateSettings { state ->
                state.copy(syncPeers = state.syncPeers.filterNot { it.host.equals(host, ignoreCase = true) })
            }
            _syncState.update { it.copy(peers = updated.syncPeers) }
        }
    }

    fun pingPeer(host: String) {
        val normalizedHost = SyncBundleBridge.normalizePeerHost(host)
        if (normalizedHost.isEmpty()) return
        scope.launch {
            if (!_syncState.value.isEnabled) return@launch
            val activeSession = ensureSession(_syncState.value.passphrase)
            val now = System.currentTimeMillis()
            val (frame, request) = activeSession.createRequest(
                type = SyncEnvelope.TYPE_PING,
                bundle = null,
                nowMillis = now,
            )
            val started = System.nanoTime()
            try {
                val replyFrame = SyncTcpTransport.exchange(host = normalizedHost, frame = frame)
                val elapsedMs = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
                val reply = activeSession.openReply(replyFrame, request, System.currentTimeMillis())
                updatePeerStatus(normalizedHost) { peer ->
                    peer.copy(
                        deviceName = reply.from.ifBlank { peer.deviceName },
                        latencyMillis = elapsedMs,
                        lastError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                updatePeerStatus(normalizedHost) { peer ->
                    peer.copy(
                        latencyMillis = null,
                        lastError = describeSyncError(e),
                    )
                }
            }
        }
    }

    fun syncNow() {
        if (isClosed.get()) return
        // Coalesce rapid concurrent sync requests so we never build up a sync storm queue.
        if (!syncInProgress.compareAndSet(false, true)) {
            syncPending.set(true)
            return
        }
        scope.launch {
            try {
                do {
                    syncPending.set(false)
                    runSingleSyncSweep()
                } while (syncPending.getAndSet(false) && !isClosed.get() && _syncState.value.isEnabled)
            } finally {
                syncInProgress.set(false)
                if (syncPending.getAndSet(false) && !isClosed.get() && _syncState.value.isEnabled) {
                    syncNow()
                }
            }
        }
    }

    private suspend fun runSingleSyncSweep() {
        syncOperationMutex.withLock {
            if (!_syncState.value.isEnabled) return@withLock
            val localIp = withContext(Dispatchers.IO) { TailscaleNetwork.localTailscaleAddress() }
            if (localIp != null && !tcpServer.isListening) {
                ensureSession(_syncState.value.passphrase)
                startListener()
            }
            val peers = _syncState.value.peers
            if (peers.isEmpty()) {
                _syncState.update {
                    it.copy(
                        localAddress = localIp,
                        lastSummary = if (localIp != null) {
                            "Listening on $localIp · waiting for a tailnet peer"
                        } else {
                            "Waiting for Tailscale"
                        },
                        lastError = null,
                    )
                }
                return@withLock
            }

            _syncState.update {
                it.copy(
                    isSyncing = true,
                    localAddress = localIp,
                    lastError = null,
                )
            }

            val activeSession = ensureSession(_syncState.value.passphrase)
            var syncedCount = 0
            var adoptedSectionsTotal = 0
            var firstError: String? = null

            try {
                val outcomes = coroutineScope {
                    peers.map { peer ->
                        async(Dispatchers.IO) {
                            syncSinglePeer(peer, activeSession, localTailscaleIp = localIp)
                        }
                    }.awaitAll()
                }
                for (outcome in outcomes) {
                    if (outcome.error == null) {
                        syncedCount++
                        adoptedSectionsTotal += outcome.adoptedCount
                    } else if (firstError == null) {
                        firstError = outcome.error
                    }
                }
                val summary = when {
                    syncedCount == 0 -> null
                    adoptedSectionsTotal > 0 -> "Synced with $syncedCount ${if (syncedCount == 1) "peer" else "peers"}"
                    else -> "Up to date ($syncedCount ${if (syncedCount == 1) "peer" else "peers"})"
                }
                _syncState.update {
                    it.copy(
                        isSyncing = false,
                        lastSummary = summary,
                        lastError = if (syncedCount == 0) firstError else null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _syncState.update {
                    it.copy(
                        isSyncing = false,
                        lastError = describeSyncError(e),
                    )
                }
            } finally {
                _syncState.update { if (it.isSyncing) it.copy(isSyncing = false) else it }
            }
        }
    }

    /**
     * Starts local NSD discovery (`_skysplit-sync._tcp.`) while Settings is open (and refreshes
     * Tailscale interface status + auto-starts listener if Tailscale came online).
     */
    fun startPeerDiscovery() {
        launchDiscoveryJob?.cancel()
        scope.launch(Dispatchers.IO) {
            val localIp = TailscaleNetwork.localTailscaleAddress()
            _syncState.update { it.copy(localAddress = localIp) }
            if (!_syncState.value.isEnabled) return@launch
            if (localIp != null && !tcpServer.isListening) {
                ensureSession(_syncState.value.passphrase)
                startListener()
            }

            val manager = nsdManager ?: return@launch
            synchronized(nsdLock) {
                if (discoveryListener != null) return@launch
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                        synchronized(nsdLock) { discoveryListener = null }
                    }

                    override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                        synchronized(nsdLock) { discoveryListener = null }
                    }

                    override fun onDiscoveryStarted(serviceType: String?) = Unit

                    override fun onDiscoveryStopped(serviceType: String?) {
                        synchronized(nsdLock) { discoveryListener = null }
                    }

                    override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                        val name = serviceInfo.serviceName.orEmpty()
                        if (name.equals(deviceName, ignoreCase = true)) return
                        resolveDiscoveredService(manager, serviceInfo)
                    }

                    override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                        val lostName = serviceInfo.serviceName.orEmpty()
                        if (lostName.isBlank()) return
                        _syncState.update { state ->
                            state.copy(
                                nearbyPeers = state.nearbyPeers.filterNot {
                                    it.deviceName.equals(lostName, ignoreCase = true)
                                },
                            )
                        }
                    }
                }
                discoveryListener = listener
                runCatching {
                    manager.discoverServices(
                        TailscaleSyncCrypto.NSD_SERVICE_TYPE,
                        NsdManager.PROTOCOL_DNS_SD,
                        listener,
                    )
                }.onFailure {
                    discoveryListener = null
                }
            }
        }
    }

    private fun startLaunchDiscoveryBurst() {
        launchDiscoveryJob?.cancel()
        launchDiscoveryJob = scope.launch {
            startPeerDiscovery()
            delay(LAUNCH_DISCOVERY_BURST_MILLIS)
            stopPeerDiscovery()
        }
    }

    /**
     * Stops NSD discovery immediately when Settings sheet closes — zero background mDNS drain.
     */
    fun stopPeerDiscovery() {
        val manager = nsdManager ?: return
        synchronized(nsdLock) {
            val listener = discoveryListener
            discoveryListener = null
            if (listener != null) {
                try {
                    manager.stopServiceDiscovery(listener)
                } catch (_: Exception) {
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                for (cb in activeServiceInfoCallbacks) {
                    (cb as? NsdManager.ServiceInfoCallback)?.let { callback ->
                        try {
                            manager.unregisterServiceInfoCallback(callback)
                        } catch (_: Exception) {
                        }
                    }
                }
                activeServiceInfoCallbacks.clear()
            }
        }
    }

    fun close() {
        isClosed.set(true)
        unregisterNetworkCallback()
        passphraseJob?.cancel()
        autoSyncJob?.cancel()
        accuracyAutoSyncJob?.cancel()
        launchDiscoveryJob?.cancel()
        networkChangeJob?.cancel()
        stopPeerDiscovery()
        stopListener()
        if (nsdExecutorLazy.isInitialized()) {
            nsdExecutorLazy.value.shutdownNow()
        }
    }

    private fun registerNetworkCallback() {
        if (isClosed.get()) return
        val cm = connectivityManager ?: return
        if (!networkCallbackRegistered.compareAndSet(false, true)) return
        val request = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, networkCallback)
        }.onFailure {
            networkCallbackRegistered.set(false)
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered.compareAndSet(true, false)) return
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
    }

    private fun scheduleNetworkReevaluate() {
        if (isClosed.get() || !_syncState.value.isEnabled) return
        networkChangeJob?.cancel()
        networkChangeJob = scope.launch(Dispatchers.IO) {
            delay(NETWORK_CHANGE_DEBOUNCE_MILLIS)
            if (isClosed.get() || !_syncState.value.isEnabled) return@launch
            val previousIp = _syncState.value.localAddress
            val currentIp = TailscaleNetwork.localTailscaleAddress()
            if (currentIp != previousIp) {
                _syncState.update { it.copy(localAddress = currentIp) }
            }
            if (currentIp != null) {
                ensureSession(_syncState.value.passphrase)
                if (!tcpServer.isListening || (previousIp != null && previousIp != currentIp)) {
                    restartListener()
                }
                if (previousIp == null && _syncState.value.peers.isNotEmpty()) {
                    syncNow()
                }
            } else if (tcpServer.isListening) {
                stopListener()
            }
        }
    }

    // MARK: - Internal helpers

    private data class PeerSyncOutcome(
        val adoptedCount: Int,
        val error: String?,
    )

    private suspend fun syncSinglePeer(
        peer: SyncPeer,
        activeSession: SyncSession,
        localTailscaleIp: String?,
    ): PeerSyncOutcome {
        return try {
            var requestEnvelope: SyncEnvelope? = null
            var allowKeysForVerifiedPeer = false

            val exchangeResult = SyncTcpTransport.exchangeWithVerifiedPeer(
                host = peer.host,
                buildFrame = { remoteSocketIp ->
                    val now = System.currentTimeMillis()
                    val (outgoingBundle, allowKeys) = mergeMutex.withLock {
                        val persisted = appStore.readSettings()
                        val secrets = stabilizeAemetKeyTimestampLocked(appStore.readSyncSecrets(), now)
                        val resolved24h = resolveClock24h(persisted.settings.clockFormat)
                        val permitted = TailscaleNetwork.allowsApiKeySharing(
                            syncApiKeys = _syncState.value.syncApiKeys,
                            peerHost = remoteSocketIp,
                            hasPassphrase = secrets.passphrase.isNotBlank(),
                            isLocalTailscaleUp = localTailscaleIp != null,
                        )
                        val outgoingAccuracy = loadOutgoingAccuracyLocked(persisted, now)
                        val (bundle, updatedSections) = SyncBundleBridge.buildOutgoing(
                            state = persisted,
                            resolvedClock24h = resolved24h,
                            nowMillis = now,
                            aemetApiKey = secrets.aemetApiKey,
                            aemetKeyUpdatedAt = secrets.aemetKeyUpdatedAt,
                            includeApiKeys = permitted,
                            accuracy = outgoingAccuracy,
                        )
                        if (updatedSections != persisted.syncSections) {
                            appStore.updateSettings { it.copy(syncSections = updatedSections) }
                        }
                        bundle to permitted
                    }
                    allowKeysForVerifiedPeer = allowKeys
                    val (frame, req) = activeSession.createRequest(
                        type = SyncEnvelope.TYPE_SYNC_EXCHANGE,
                        bundle = outgoingBundle,
                        nowMillis = now,
                    )
                    requestEnvelope = req
                    frame
                },
            )

            val sentReq = requestEnvelope ?: throw IOException("Missing sync request")
            val receivedAt = System.currentTimeMillis()
            val reply = activeSession.openReply(exchangeResult.replyFrame, sentReq, receivedAt)
            if (!_syncState.value.isEnabled) {
                return PeerSyncOutcome(0, "Sync disabled")
            }
            val senderLabel = reply.from.ifBlank { peer.deviceName.ifBlank { peer.host } }
            val adoptedCount = mergeRemoteBundle(
                remote = reply.bundle ?: SyncBundle(),
                nowMillis = receivedAt,
                allowApiKeys = allowKeysForVerifiedPeer,
                peerLabel = senderLabel,
            )
            updatePeerStatus(peer.host) { existing ->
                existing.copy(
                    deviceName = reply.from.ifBlank { existing.deviceName },
                    lastSyncMillis = receivedAt,
                    lastError = null,
                )
            }
            PeerSyncOutcome(adoptedCount, null)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val message = describeSyncError(e)
            updatePeerStatus(peer.host) { existing ->
                existing.copy(lastError = message)
            }
            PeerSyncOutcome(0, message)
        }
    }

    private suspend fun handleIncomingFrame(frame: String, remoteHost: String?): String? {
        if (!_syncState.value.isEnabled) return null
        val activeSession = sessionMutex.withLock { session } ?: return null
        val now = System.currentTimeMillis()
        val request = runCatching { activeSession.receiveRequest(frame, now) }.getOrNull() ?: return null
        val normalizedHost = remoteHost?.let(SyncBundleBridge::normalizePeerHost)
        val senderLabel = request.from.ifBlank { normalizedHost ?: "Tailscale peer" }
        val localTailscaleUp = withContext(Dispatchers.IO) { TailscaleNetwork.localTailscaleAddress() != null }
        val allowKeys = TailscaleNetwork.allowsApiKeySharing(
            syncApiKeys = _syncState.value.syncApiKeys,
            peerHost = normalizedHost,
            hasPassphrase = _syncState.value.passphrase.isNotBlank(),
            isLocalTailscaleUp = localTailscaleUp,
        )

        val replyEnvelope = when (request.type) {
            SyncEnvelope.TYPE_PING -> {
                rememberIncomingPeer(
                    remoteHost = normalizedHost,
                    deviceName = request.from,
                    nowMillis = now,
                    wasSyncExchange = false,
                )
                request.answer(
                    type = SyncEnvelope.TYPE_PONG,
                    from = deviceName,
                    nowMillis = now,
                )
            }
            SyncEnvelope.TYPE_SYNC_EXCHANGE -> {
                val remoteBundle = request.bundle ?: SyncBundle()
                val mergedBundle = mergeRemoteAndReturnBundle(
                    remote = remoteBundle,
                    nowMillis = now,
                    allowApiKeys = allowKeys,
                    peerLabel = senderLabel,
                ).fittedForSealedFrame(
                    envelopeId = SyncEnvelope.REPLY_PREFIX + request.id,
                    fromDevice = deviceName,
                    envelopeType = SyncEnvelope.TYPE_SYNC_ACK,
                    nowMillis = now,
                )
                rememberIncomingPeer(
                    remoteHost = normalizedHost,
                    deviceName = request.from,
                    nowMillis = now,
                    wasSyncExchange = true,
                )
                _syncState.update { it.copy(lastSummary = "Synced from $senderLabel", lastError = null) }
                request.answer(
                    type = SyncEnvelope.TYPE_SYNC_ACK,
                    from = deviceName,
                    nowMillis = now,
                    bundle = mergedBundle,
                )
            }
            else -> return null
        }

        return runCatching { activeSession.seal(replyEnvelope) }.getOrNull()
    }

    private suspend fun rememberIncomingPeer(
        remoteHost: String?,
        deviceName: String,
        nowMillis: Long,
        wasSyncExchange: Boolean,
    ) {
        if (remoteHost.isNullOrBlank()) return
        val updated = appStore.updateSettings { state ->
            val nextPeers = SyncBundleBridge.upsertIncomingTailscalePeer(
                peers = state.syncPeers,
                remoteHost = remoteHost,
                deviceName = deviceName,
                nowMillis = nowMillis,
                wasSyncExchange = wasSyncExchange,
            )
            if (nextPeers == state.syncPeers) state else state.copy(syncPeers = nextPeers)
        }
        _syncState.update { it.copy(peers = updated.syncPeers) }
    }

    private suspend fun mergeRemoteBundle(
        remote: SyncBundle,
        nowMillis: Long,
        allowApiKeys: Boolean,
        peerLabel: String,
    ): Int {
        var adoptedCount = 0
        var appliedState: PersistedAppState? = null
        var keyChangedTo: String? = null
        var updatedAccuracyCityIds: Set<String> = emptySet()

        mergeMutex.withLock {
            var adoptedApiKeys: SyncApiKeys? = null
            var mergedAccuracy: SyncAccuracy? = null
            var mergedStateSnapshot: PersistedAppState? = null
            val secrets = stabilizeAemetKeyTimestampLocked(appStore.readSyncSecrets(), nowMillis)
            val preSettings = appStore.readSettings()
            val localAccuracy = loadOutgoingAccuracyLocked(preSettings, nowMillis)

            appStore.updateSettings { current ->
                val resolved24h = resolveClock24h(current.settings.clockFormat)
                val (localBundle, baseSections) = SyncBundleBridge.buildOutgoing(
                    state = current,
                    resolvedClock24h = resolved24h,
                    nowMillis = nowMillis,
                    aemetApiKey = secrets.aemetApiKey,
                    aemetKeyUpdatedAt = secrets.aemetKeyUpdatedAt,
                    includeApiKeys = allowApiKeys,
                    accuracy = localAccuracy,
                )
                val mergeResult = SyncBundle.merge(
                    local = localBundle,
                    remote = if (allowApiKeys) remote else remote.withoutApiKeys(),
                    acceptApiKeys = allowApiKeys,
                    nowMillis = nowMillis,
                )
                adoptedCount = mergeResult.adopted.size
                if (allowApiKeys && SyncSection.API_KEYS in mergeResult.adopted) {
                    adoptedApiKeys = mergeResult.bundle.apiKeys
                }
                if (SyncSection.ACCURACY in mergeResult.adopted) {
                    mergedAccuracy = mergeResult.bundle.accuracy
                }
                val next = SyncBundleBridge.applyMerged(current, mergeResult.bundle, mergeResult.adopted, baseSections)
                appliedState = next
                mergedStateSnapshot = next
                next
            }

            adoptedApiKeys?.let { section ->
                keyChangedTo = applyAdoptedApiKeysLocked(section, peerLabel, nowMillis)
            }
            val accuracyToPersist = mergedAccuracy
            val stateForMatch = mergedStateSnapshot ?: preSettings
            if (accuracyToPersist != null && !accuracyToPersist.isEmpty()) {
                updatedAccuracyCityIds = applyMergedAccuracyLocked(accuracyToPersist, stateForMatch, nowMillis)
            }
        }

        keyChangedTo?.let(onAemetKeyChanged)
        if (updatedAccuracyCityIds.isNotEmpty()) {
            onAccuracySynced(updatedAccuracyCityIds, peerLabel)
        }
        if (adoptedCount > 0) {
            appliedState?.let(onRemoteStateApplied)
        }
        return adoptedCount
    }

    private suspend fun mergeRemoteAndReturnBundle(
        remote: SyncBundle,
        nowMillis: Long,
        allowApiKeys: Boolean,
        peerLabel: String,
    ): SyncBundle {
        var resultBundle = SyncBundle()
        var adoptedCount = 0
        var appliedState: PersistedAppState? = null
        var keyChangedTo: String? = null
        var updatedAccuracyCityIds: Set<String> = emptySet()

        mergeMutex.withLock {
            var adoptedApiKeys: SyncApiKeys? = null
            var mergedAccuracy: SyncAccuracy? = null
            var mergedStateSnapshot: PersistedAppState? = null
            val secrets = stabilizeAemetKeyTimestampLocked(appStore.readSyncSecrets(), nowMillis)
            val preSettings = appStore.readSettings()
            val localAccuracy = loadOutgoingAccuracyLocked(preSettings, nowMillis)

            appStore.updateSettings { current ->
                val resolved24h = resolveClock24h(current.settings.clockFormat)
                val (localBundle, baseSections) = SyncBundleBridge.buildOutgoing(
                    state = current,
                    resolvedClock24h = resolved24h,
                    nowMillis = nowMillis,
                    aemetApiKey = secrets.aemetApiKey,
                    aemetKeyUpdatedAt = secrets.aemetKeyUpdatedAt,
                    includeApiKeys = allowApiKeys,
                    accuracy = localAccuracy,
                )
                val mergeResult = SyncBundle.merge(
                    local = localBundle,
                    remote = if (allowApiKeys) remote else remote.withoutApiKeys(),
                    acceptApiKeys = allowApiKeys,
                    nowMillis = nowMillis,
                )
                resultBundle = mergeResult.bundle
                adoptedCount = mergeResult.adopted.size
                if (allowApiKeys && SyncSection.API_KEYS in mergeResult.adopted) {
                    adoptedApiKeys = mergeResult.bundle.apiKeys
                }
                if (SyncSection.ACCURACY in mergeResult.adopted) {
                    mergedAccuracy = mergeResult.bundle.accuracy
                }
                val next = SyncBundleBridge.applyMerged(current, mergeResult.bundle, mergeResult.adopted, baseSections)
                appliedState = next
                mergedStateSnapshot = next
                next
            }

            adoptedApiKeys?.let { section ->
                keyChangedTo = applyAdoptedApiKeysLocked(section, peerLabel, nowMillis)
            }
            val accuracyToPersist = mergedAccuracy
            val stateForMatch = mergedStateSnapshot ?: preSettings
            if (accuracyToPersist != null && !accuracyToPersist.isEmpty()) {
                updatedAccuracyCityIds = applyMergedAccuracyLocked(accuracyToPersist, stateForMatch, nowMillis)
            }
        }

        keyChangedTo?.let(onAemetKeyChanged)
        if (updatedAccuracyCityIds.isNotEmpty()) {
            onAccuracySynced(updatedAccuracyCityIds, peerLabel)
        }
        if (adoptedCount > 0) {
            appliedState?.let(onRemoteStateApplied)
        }
        return resultBundle
    }

    private suspend fun loadOutgoingAccuracyLocked(
        state: PersistedAppState,
        nowMillis: Long,
    ): SyncAccuracy? {
        val localCities = buildList {
            activeCityProvider()?.let { add(it) }
            addAll(state.savedCities)
            state.currentLocationCity?.let { add(it) }
        }
        if (localCities.isEmpty()) return null
        val histories = appStore.readAccuracyHistories(localCities)
        return SyncBundleBridge.buildOutgoingAccuracy(
            cities = localCities,
            historiesByCityId = histories,
            nowMillis = nowMillis,
        )
    }

    private suspend fun applyMergedAccuracyLocked(
        mergedAccuracy: SyncAccuracy,
        state: PersistedAppState,
        nowMillis: Long,
    ): Set<String> {
        val localCities = buildList {
            activeCityProvider()?.let { add(it) }
            addAll(state.savedCities)
            state.currentLocationCity?.let { add(it) }
        }.distinctBy { it.id }
        val updatedCityIds = LinkedHashSet<String>()
        for (syncCity in mergedAccuracy.cities) {
            val matches = SyncBundleBridge.matchLocalCitiesForAccuracy(syncCity, localCities)
            for (localCity in matches) {
                var didChange = false
                appStore.updateAccuracyHistory(localCity.id) { existing ->
                    val merged = AccuracyEngine.mergeHistories(
                        local = existing,
                        remote = syncCity.toHistoryFile(localCity.id),
                        nowMillis = nowMillis,
                    )
                    if (merged != existing) {
                        didChange = true
                    }
                    merged
                }
                if (didChange) {
                    updatedCityIds.add(localCity.id)
                }
            }
        }
        _syncState.update {
            it.copy(
                accuracyMeshPooledCities = mergedAccuracy.cities.size,
                lastAccuracyMeshSyncMillis = nowMillis,
            )
        }
        return updatedCityIds
    }

    private suspend fun stabilizeAemetKeyTimestampLocked(secrets: SyncSecrets, nowMillis: Long): SyncSecrets {
        if (secrets.aemetApiKey.isBlank()) return secrets
        val safeNow = nowMillis.coerceAtLeast(0L)
        val maxReasonable = if (safeNow > Long.MAX_VALUE - SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS) {
            Long.MAX_VALUE
        } else {
            safeNow + SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS
        }
        val stabilizedTs = when {
            secrets.aemetKeyUpdatedAt <= 0L -> SyncBundleBridge.LEGACY_UNSTAMPED_KEY_EPOCH_MILLIS
            safeNow > 0L && secrets.aemetKeyUpdatedAt > maxReasonable -> safeNow
            else -> secrets.aemetKeyUpdatedAt
        }
        if (stabilizedTs == secrets.aemetKeyUpdatedAt) return secrets
        return appStore.updateSyncSecrets { it.copy(aemetKeyUpdatedAt = stabilizedTs) }
    }

    private suspend fun applyAdoptedApiKeysLocked(section: SyncApiKeys, peerLabel: String, nowMillis: Long): String? {
        val rawAemet = section.keys[SyncApiKeys.KEY_AEMET].orEmpty()
        val cleanAemet = SyncApiKeys.sanitize(rawAemet).orEmpty()
        if (cleanAemet.isEmpty()) return null
        val maxReasonable = if (nowMillis > Long.MAX_VALUE - SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS) {
            Long.MAX_VALUE
        } else {
            nowMillis + SyncReplayGuard.MAX_CLOCK_SKEW_MILLIS
        }
        val safeSectionTs = when {
            section.updatedAt < 0L -> 0L
            section.updatedAt > maxReasonable -> nowMillis.coerceAtLeast(0L)
            else -> section.updatedAt
        }

        var changed = false
        val updated = appStore.updateSyncSecrets { current ->
            val currentTs = current.aemetKeyUpdatedAt.coerceIn(0L, maxReasonable)
            if (current.aemetApiKey != cleanAemet) {
                changed = true
                current.copy(
                    aemetApiKey = cleanAemet,
                    aemetKeyUpdatedAt = maxOf(safeSectionTs, currentTs),
                    aemetKeySourcePeer = peerLabel,
                )
            } else {
                current.copy(aemetKeyUpdatedAt = maxOf(safeSectionTs, currentTs))
            }
        }
        _syncState.update {
            it.copy(
                hasAemetKey = updated.aemetApiKey.isNotBlank(),
                aemetApiKeyPreview = SyncBundleBridge.maskApiKey(updated.aemetApiKey),
                aemetKeySyncedFromPeer = updated.aemetKeySourcePeer,
            )
        }
        return if (changed) updated.aemetApiKey else null
    }

    private suspend fun ensureSession(passphrase: String): SyncSession {
        return sessionMutex.withLock {
            session ?: withContext(Dispatchers.Default) {
                SyncSession(passphrase = passphrase, deviceName = deviceName)
            }.also { session = it }
        }
    }

    private suspend fun recreateSession(passphrase: String, expectedGeneration: Long? = null): Boolean {
        val next = withContext(Dispatchers.Default) {
            SyncSession(passphrase = passphrase, deviceName = deviceName)
        }
        return sessionMutex.withLock {
            if (expectedGeneration != null && passphraseGeneration.get() != expectedGeneration) {
                false
            } else {
                session = next
                true
            }
        }
    }

    private fun startListener() {
        val result = tcpServer.start()
        if (result.isSuccess) {
            val boundPort = result.getOrDefault(TailscaleSyncCrypto.PORT)
            _syncState.update { it.copy(isListening = true, lastError = null) }
            registerNsdService(boundPort)
        } else {
            _syncState.update {
                it.copy(
                    isListening = false,
                    lastError = result.exceptionOrNull()?.message ?: "Could not open sync port",
                )
            }
        }
    }

    private fun restartListener() {
        unregisterNsdService()
        val result = tcpServer.restart()
        if (result.isSuccess) {
            val boundPort = result.getOrDefault(TailscaleSyncCrypto.PORT)
            _syncState.update { it.copy(isListening = true, lastError = null) }
            registerNsdService(boundPort)
        } else {
            _syncState.update {
                it.copy(
                    isListening = false,
                    lastError = result.exceptionOrNull()?.message ?: "Could not open sync port",
                )
            }
        }
    }

    private fun stopListener() {
        unregisterNsdService()
        tcpServer.stop()
        _syncState.update { it.copy(isListening = false) }
    }

    private fun registerNsdService(port: Int) {
        val manager = nsdManager ?: return
        synchronized(nsdLock) {
            if (registrationListener != null) return
            val info = NsdServiceInfo().apply {
                serviceName = deviceName
                serviceType = TailscaleSyncCrypto.NSD_SERVICE_TYPE
                setPort(port)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo?) = Unit
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                    synchronized(nsdLock) { registrationListener = null }
                }

                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo?) {
                    synchronized(nsdLock) { registrationListener = null }
                }

                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                    synchronized(nsdLock) { registrationListener = null }
                }
            }
            registrationListener = listener
            runCatching {
                manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            }.onFailure {
                registrationListener = null
            }
        }
    }

    private fun unregisterNsdService() {
        val manager = nsdManager ?: return
        synchronized(nsdLock) {
            val listener = registrationListener
            registrationListener = null
            if (listener != null) {
                try {
                    manager.unregisterService(listener)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun resolveDiscoveredService(manager: NsdManager, serviceInfo: NsdServiceInfo) {
        if (isClosed.get()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var callbackRef: NsdManager.ServiceInfoCallback? = null
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    synchronized(nsdLock) { callbackRef?.let(activeServiceInfoCallbacks::remove) }
                }

                override fun onServiceUpdated(info: NsdServiceInfo) {
                    val v4 = info.hostAddresses
                        .filterIsInstance<Inet4Address>()
                        .mapNotNull { it.hostAddress }
                        .firstOrNull { TailscaleNetwork.isTailscaleIpv4(it) }
                    val v6 = info.hostAddresses
                        .filterIsInstance<Inet6Address>()
                        .mapNotNull { it.hostAddress }
                        .firstOrNull { TailscaleNetwork.isTailscaleIpv6(it) }
                    val hostAddr = v4 ?: v6 ?: info.hostAddresses.firstOrNull()?.hostAddress
                    if (!hostAddr.isNullOrBlank()) {
                        addNearbyPeer(host = hostAddr, name = info.serviceName.orEmpty())
                    }
                }

                override fun onServiceLost() = Unit

                override fun onServiceInfoCallbackUnregistered() {
                    synchronized(nsdLock) { callbackRef?.let(activeServiceInfoCallbacks::remove) }
                }
            }
            callbackRef = callback
            val shouldRegister = synchronized(nsdLock) {
                if (isClosed.get() || discoveryListener == null || activeServiceInfoCallbacks.size >= MAX_NSD_CALLBACKS) {
                    false
                } else {
                    activeServiceInfoCallbacks.add(callback)
                    true
                }
            }
            if (!shouldRegister) return
            try {
                manager.registerServiceInfoCallback(serviceInfo, nsdExecutor, callback)
            } catch (_: Exception) {
                synchronized(nsdLock) { activeServiceInfoCallbacks.remove(callback) }
            }
        } else {
            @Suppress("DEPRECATION")
            try {
                manager.resolveService(
                    serviceInfo,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) = Unit
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val hostAddr = info.host?.hostAddress
                            if (!hostAddr.isNullOrBlank()) {
                                addNearbyPeer(host = hostAddr, name = info.serviceName.orEmpty())
                            }
                        }
                    },
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun addNearbyPeer(host: String, name: String) {
        val normalized = SyncBundleBridge.normalizePeerHost(host)
        if (normalized.isEmpty()) return
        val localIp = _syncState.value.localAddress
        if (localIp != null && normalized.equals(localIp, ignoreCase = true)) return

        _syncState.update { state ->
            val existingIdx = state.nearbyPeers.indexOfFirst { it.host.equals(normalized, ignoreCase = true) }
            val peer = SyncPeer(host = normalized, deviceName = name)
            val next = if (existingIdx >= 0) {
                state.nearbyPeers.toMutableList().apply { set(existingIdx, peer) }
            } else if (state.nearbyPeers.size < SyncBundle.MAX_SYNC_PEERS) {
                state.nearbyPeers + peer
            } else {
                state.nearbyPeers
            }
            state.copy(nearbyPeers = next)
        }
    }

    private suspend fun updatePeerStatus(host: String, transform: (SyncPeer) -> SyncPeer) {
        val updated = appStore.updateSettings { state ->
            val nextPeers = state.syncPeers.map { peer ->
                if (peer.host.equals(host, ignoreCase = true)) transform(peer) else peer
            }
            state.copy(syncPeers = nextPeers)
        }
        _syncState.update { it.copy(peers = updated.syncPeers) }
    }

    private fun resolveClock24h(clockFormat: ClockFormat): Boolean = when (clockFormat) {
        ClockFormat.H24 -> true
        ClockFormat.H12 -> false
        ClockFormat.SYSTEM -> DateFormat.is24HourFormat(context)
    }

    private fun buildDeviceName(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        val combined = when {
            model.isEmpty() -> "Android"
            manufacturer.isNotEmpty() && model.startsWith(manufacturer, ignoreCase = true) -> model
            manufacturer.isNotEmpty() -> "$manufacturer $model"
            else -> model
        }
        return combined.take(40)
    }

    private fun describeSyncError(error: Throwable): String = when (error) {
        is SocketTimeoutException -> "No answer"
        is SyncCryptoException -> when (error.reason) {
            SyncCryptoException.Reason.FRAME_TOO_LARGE -> "Frame too large"
            SyncCryptoException.Reason.AUTHENTICATION_FAILED,
            SyncCryptoException.Reason.MALFORMED_FRAME,
            -> "Passphrase mismatch"
            SyncCryptoException.Reason.UNSUPPORTED_VERSION -> "Update app to sync with peer"
            SyncCryptoException.Reason.CLOCK_SKEW -> "Clocks over 15 min apart"
            SyncCryptoException.Reason.REPLAYED -> "Duplicate frame"
            else -> "Sync error"
        }
        is IOException -> {
            val msg = error.message.orEmpty().lowercase(Locale.ROOT)
            when {
                "refused" in msg -> "Not listening"
                "no reply" in msg -> "Refused (check passphrase)"
                "unreachable" in msg || "unable to resolve" in msg -> "Unreachable"
                else -> "Connection failed"
            }
        }
        else -> "Sync failed"
    }

    companion object {
        private const val AUTO_SYNC_DEBOUNCE_MILLIS: Long = 1_500L
        private const val ACCURACY_SYNC_DEBOUNCE_MILLIS: Long = 3_000L
        private const val LAUNCH_DISCOVERY_BURST_MILLIS: Long = 8_000L
        private const val NETWORK_CHANGE_DEBOUNCE_MILLIS: Long = 750L
        private const val MAX_NSD_CALLBACKS: Int = 32
    }
}
