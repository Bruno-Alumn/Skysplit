package io.github.brunoalumn.skysplit.data.network

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.LruCache
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Wi-Fi-only preload policy for adjacent radar animation frames.
 * Keeps cellular radio and data usage minimal while letting Wi-Fi / Ethernet sessions preload
 * neighboring animation frames for silky playback.
 */
object RadarPreloadPolicy {
    fun isUnmeteredWifi(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val activeNetwork = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val isWifiOrEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            val isNotMetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                !cm.isActiveNetworkMetered
            allowsAdjacentPreload(
                hasInternet = hasInternet,
                isWifiOrEthernet = isWifiOrEthernet,
                isNotMetered = isNotMetered,
            )
        } catch (_: Exception) {
            false
        }
    }

    fun allowsAdjacentPreload(
        hasInternet: Boolean,
        isWifiOrEthernet: Boolean,
        isNotMetered: Boolean,
    ): Boolean = hasInternet && isWifiOrEthernet && isNotMetered
}

data class TileDiskStats(
    val tileCount: Int,
    val totalBytes: Long,
)

/**
 * Pure bounded disk LRU cache for map and radar tiles with per-entry expiry timestamps
 * stored in an 8-byte header so file modification times track true LRU access order.
 */
class TileDiskStore(
    private val directory: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    private val ioLock = Any()

    fun read(url: String, nowMillis: Long = System.currentTimeMillis()): ByteArray? = synchronized(ioLock) {
        val file = fileFor(url)
        if (!file.isFile) return null
        val maxFileBytes = maxBytes.coerceAtMost(MAX_SINGLE_TILE_BYTES) + HEADER_BYTES
        if (file.length() <= HEADER_BYTES || file.length() > maxFileBytes) {
            file.delete()
            return null
        }
        return try {
            val payload = DataInputStream(FileInputStream(file)).use { input ->
                val expiresAt = input.readLong()
                if (expiresAt < nowMillis) {
                    null
                } else {
                    input.readBytes()
                }
            }
            if (payload == null) {
                file.delete()
                null
            } else {
                file.setLastModified(nowMillis)
                payload
            }
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    fun write(url: String, bytes: ByteArray, ttlMillis: Long, nowMillis: Long = System.currentTimeMillis()) {
        if (bytes.isEmpty() || ttlMillis <= 0L) return
        val maxPayload = (maxBytes - HEADER_BYTES).coerceAtMost(MAX_SINGLE_TILE_BYTES)
        if (bytes.size.toLong() > maxPayload) return
        synchronized(ioLock) {
            if (!directory.exists()) directory.mkdirs()
            val target = fileFor(url)
            val tmp = File(directory, "${target.name}.tmp.${tempFileSeq.incrementAndGet()}")
            try {
                DataOutputStream(FileOutputStream(tmp)).use { output ->
                    output.writeLong(nowMillis + ttlMillis)
                    output.write(bytes)
                    output.flush()
                }
                if (!tmp.renameTo(target)) {
                    target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.delete()
                        return
                    }
                }
                target.setLastModified(nowMillis)
                pruneIfNeeded(nowMillis, preserveFile = target)
            } catch (_: Exception) {
                tmp.delete()
            }
        }
    }

    fun remove(url: String) = synchronized(ioLock) {
        fileFor(url).delete()
    }

    fun totalBytes(): Long = synchronized(ioLock) {
        directory.listFiles()?.filter { it.isFile && it.name.endsWith(TILE_EXT) }?.sumOf { it.length() } ?: 0L
    }

    fun stats(): TileDiskStats = synchronized(ioLock) {
        var count = 0
        var bytes = 0L
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(TILE_EXT)) {
                count++
                bytes += file.length()
            }
        }
        TileDiskStats(tileCount = count, totalBytes = bytes)
    }

    fun clearAll() = synchronized(ioLock) {
        directory.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(TILE_EXT) || file.name.contains(".tmp."))) {
                file.delete()
            }
        }
    }

    private fun pruneIfNeeded(nowMillis: Long, preserveFile: File? = null) {
        val allFiles = directory.listFiles() ?: return
        val orphanTmpCutoff = nowMillis - ORPHAN_TMP_AGE_MILLIS
        val files = ArrayList<File>(allFiles.size)
        for (file in allFiles) {
            if (!file.isFile) continue
            if (file.name.contains(".tmp.")) {
                if (file.lastModified() in 1L until orphanTmpCutoff) {
                    file.delete()
                }
            } else if (file.name.endsWith(TILE_EXT)) {
                files.add(file)
            }
        }
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return

        val remaining = ArrayList<File>(files.size)
        for (file in files) {
            if (preserveFile != null && file.name == preserveFile.name) continue
            val expired = runCatching {
                DataInputStream(FileInputStream(file)).use { it.readLong() < nowMillis }
            }.getOrDefault(true)
            if (expired) {
                total -= file.length()
                file.delete()
            } else {
                remaining.add(file)
            }
        }

        val targetBytes = (maxBytes * 85L) / 100L
        if (total <= targetBytes) return

        remaining.sortBy { it.lastModified() }
        for (file in remaining) {
            if (total <= targetBytes) break
            total -= file.length()
            file.delete()
        }
    }

    private fun fileFor(url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        val hex = CharArray(digest.size * 2)
        val digits = "0123456789abcdef"
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xFF
            hex[i * 2] = digits[b ushr 4]
            hex[i * 2 + 1] = digits[b and 0x0F]
        }
        return File(directory, String(hex) + TILE_EXT)
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 20L * 1024L * 1024L
        const val OSM_TTL_MILLIS: Long = 7L * 24L * 3_600_000L
        const val RADAR_TTL_MILLIS: Long = 20L * 60_000L
        const val MAX_SINGLE_TILE_BYTES: Long = 2L * 1024L * 1024L
        private const val HEADER_BYTES: Long = 8L
        private const val ORPHAN_TMP_AGE_MILLIS: Long = 5L * 60_000L
        private const val TILE_EXT = ".tile"
        private val tempFileSeq = AtomicLong(0L)

        fun isOsmTile(url: String): Boolean {
            val parsed = url.toHttpUrlOrNull() ?: return false
            return parsed.isHttps && HostAllowlist.OSM_TILES.isAllowed(parsed.host)
        }
    }
}

/**
 * Bounded two-tier tile cache for OSM base tiles and RainViewer precipitation tiles:
 * - In-memory ~16 MB [LruCache]
 * - 20 MB disk LRU under `cacheDir/radar_tiles/` (OSM 7 days, radar 20 min)
 * - Deduplicated in-flight requests so the same tile URL is never fetched twice simultaneously
 * - 1×1 transparent sentinel bitmap for empty radar tiles (skipped by `RadarMapCanvas`)
 */
class TileCache internal constructor(
    cacheDir: File,
    private val httpClient: OkHttpClient = SkysplitHttp.client,
    memoryLimitBytes: Int = DEFAULT_MEMORY_BYTES,
    diskLimitBytes: Long = TileDiskStore.DEFAULT_MAX_BYTES,
    private val retryPolicy: HttpRetryPolicy = HttpRetryPolicy.SINGLE_RETRY,
) {
    private val safeHttpClient: OkHttpClient = ValidatedHttp.noRedirectClient(httpClient)
    constructor(
        context: Context,
        httpClient: OkHttpClient = SkysplitHttp.client,
        memoryLimitBytes: Int = DEFAULT_MEMORY_BYTES,
        diskLimitBytes: Long = TileDiskStore.DEFAULT_MAX_BYTES,
    ) : this(
        cacheDir = context.cacheDir,
        httpClient = httpClient,
        memoryLimitBytes = memoryLimitBytes,
        diskLimitBytes = diskLimitBytes,
    )

    private val disk = TileDiskStore(
        directory = File(cacheDir, "radar_tiles"),
        maxBytes = diskLimitBytes,
    )

    private val memory = object : LruCache<String, Bitmap>(memoryLimitBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount.coerceAtLeast(1)
        }
    }

    private val emptySentinel: Bitmap by lazy {
        createBitmap(1, 1)
    }

    private data class InFlightEntry(
        val deferred: Deferred<Bitmap?>,
        val waiters: AtomicInteger = AtomicInteger(0),
    )

    private val inFlightLock = Any()
    private val inFlight = ConcurrentHashMap<String, InFlightEntry>()
    private val failures = ConcurrentHashMap<String, Long>()
    private val concurrencyLimit = Semaphore(MAX_CONCURRENT_REQUESTS)
    private val prefetchLimit = Semaphore(MAX_CONCURRENT_PREFETCH)
    private val activeVisibleLoads = MutableStateFlow(0)
    private val visibleJob = AtomicReference<Job?>(null)
    private val prefetchJob = AtomicReference<Job?>(null)

    // Global network/provider backoff guards prevent offline & 429 retry storms.
    private val consecutiveNetworkFailures = AtomicInteger(0)
    private val offlineBackoffUntilMillis = AtomicLong(0L)
    private val rainViewerBackoffUntilMillis = AtomicLong(0L)
    private val osmBackoffUntilMillis = AtomicLong(0L)

    // Sliding-window rate limiter for RainViewer (90 req / 60s keeps safely under their 100/min limit).
    private val rateLimitMutex = Mutex()
    private val rainViewerTimestamps = ArrayDeque<Long>()

    /** Instant O(1) main-thread memory lookup. */
    fun getCached(url: String): Bitmap? {
        val bmp = memory.get(url) ?: return null
        if (bmp.isRecycled) {
            memory.remove(url)
            return null
        }
        return bmp
    }

    /** Number of currently tracked in-flight downloads (visible in tests for cancellation-leak verification). */
    internal fun inFlightCount(): Int = inFlight.size

    /** Clears transient offline/rate-limit backoffs when the user explicitly taps Retry. */
    fun resetBackoff() {
        consecutiveNetworkFailures.set(0)
        offlineBackoffUntilMillis.set(0L)
        rainViewerBackoffUntilMillis.set(0L)
        osmBackoffUntilMillis.set(0L)
        failures.clear()
    }

    /**
     * Cancels all pending visible and prefetch tile jobs immediately (e.g. when switching cities
     * or leaving the Radar tab) without touching decoded bitmaps in cache.
     */
    fun cancelPendingLoads() {
        prefetchJob.getAndSet(null)?.cancel()
        visibleJob.getAndSet(null)?.cancel()
    }

    /**
     * Fetches missing [visibleUrls] with strict priority ahead of [optionalUrls] (prefetch ring /
     * next animation frame). Stale visible and prefetch batches are cancelled cleanly while
     * still-visible URLs remain attached to their deduplicated in-flight downloads.
     */
    fun requestTiles(
        scope: CoroutineScope,
        visibleUrls: List<String>,
        optionalUrls: List<String> = emptyList(),
        onTileLoaded: () -> Unit,
    ) {
        // Cancel any previous prefetch batch immediately so stale prefetch cannot compete with new viewport tiles.
        prefetchJob.getAndSet(null)?.cancel()

        val now = System.currentTimeMillis()
        val pendingVisible = visibleUrls
            .distinct()
            .filterNot { shouldSkip(it, now) }
        val visibleSet = pendingVisible.toHashSet()
        val pendingOptional = optionalUrls
            .distinct()
            .filterNot { it in visibleSet || shouldSkip(it, now) }
            .take(MAX_PREFETCH_BATCH_SIZE)

        val previousVisibleJob = visibleJob.get()
        if (pendingVisible.isNotEmpty()) {
            val batchParent = SupervisorJob(scope.coroutineContext[Job])
            val batchScope = CoroutineScope(scope.coroutineContext + batchParent)
            // Attach/increment refcounts for the new visible batch BEFORE cancelling the previous batch
            // so tiles still in the viewport keep their in-flight downloads alive without restarting.
            val entries = ArrayList<Pair<String, InFlightEntry>>(pendingVisible.size)
            for (url in pendingVisible) {
                entries.add(url to acquireInFlight(scope, url))
            }
            activeVisibleLoads.update { it + entries.size }
            for ((url, entry) in entries) {
                val released = AtomicBoolean(false)
                val childJob = batchScope.launch(Dispatchers.IO) {
                    try {
                        val loaded = awaitAcquiredEntry(url, entry, released)
                        if (loaded != null) onTileLoaded()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        // Failures are recorded inside fetchAndDecode.
                    }
                }
                childJob.invokeOnCompletion {
                    // Guarantee waiter release even if cancelled before Dispatchers.IO starts executing.
                    releaseInFlightOnce(url, entry, released)
                    activeVisibleLoads.update { (it - 1).coerceAtLeast(0) }
                }
            }
            val replaced = visibleJob.getAndSet(batchParent)
            replaced?.cancel()
            if (previousVisibleJob != null && previousVisibleJob !== replaced) {
                previousVisibleJob.cancel()
            }
        } else {
            visibleJob.getAndSet(null)?.cancel()
        }

        if (pendingOptional.isNotEmpty()) {
            val job = scope.launch(Dispatchers.IO) {
                activeVisibleLoads.first { it == 0 }
                for (url in pendingOptional) {
                    launch {
                        prefetchLimit.withPermit {
                            activeVisibleLoads.first { it == 0 }
                            if (shouldSkip(url, System.currentTimeMillis())) return@withPermit
                            val loaded = loadTile(scope, url)
                            if (loaded != null) onTileLoaded()
                        }
                    }
                }
            }
            prefetchJob.getAndSet(job)?.cancel()
        }
    }

    fun clearMemory() {
        memory.evictAll()
    }

    fun diskStats(): TileDiskStats = disk.stats()

    fun clearAll() {
        cancelPendingLoads()
        memory.evictAll()
        resetBackoff()
        disk.clearAll()
    }

    /**
     * Releases decoded tile bitmaps under system memory pressure or when the UI goes to background.
     * Disk cache remains warm so reopening Radar stays fast without re-downloading tiles.
     */
    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> memory.evictAll()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> memory.trimToSize(memory.maxSize() / 2)
        }
    }

    private fun shouldSkip(url: String, nowMillis: Long): Boolean {
        if (url.isBlank()) return true
        if (getCached(url) != null) return true
        val failedAt = failures[url]
        if (failedAt != null && nowMillis - failedAt < FAILURE_BACKOFF_MILLIS) return true
        return false
    }

    private fun acquireInFlight(scope: CoroutineScope, url: String): InFlightEntry {
        synchronized(inFlightLock) {
            val existing = inFlight[url]
            if (existing != null && !existing.deferred.isCancelled) {
                existing.waiters.incrementAndGet()
                return existing
            }
            val created = InFlightEntry(
                deferred = scope.async(Dispatchers.IO) { fetchAndDecode(url) },
                waiters = AtomicInteger(1),
            )
            inFlight[url] = created
            // Non-suspending completion hook guarantees removal even on abrupt cancellation (no Mutex leak).
            created.deferred.invokeOnCompletion {
                inFlight.remove(url, created)
            }
            return created
        }
    }

    private fun releaseInFlightOnce(url: String, entry: InFlightEntry, released: AtomicBoolean) {
        if (!released.compareAndSet(false, true)) return
        val remaining = entry.waiters.decrementAndGet()
        if (remaining <= 0 && !entry.deferred.isCompleted) {
            synchronized(inFlightLock) {
                if (entry.waiters.get() <= 0 && !entry.deferred.isCompleted) {
                    inFlight.remove(url, entry)
                    entry.deferred.cancel()
                }
            }
        }
    }

    private suspend fun awaitAcquiredEntry(
        url: String,
        entry: InFlightEntry,
        released: AtomicBoolean = AtomicBoolean(false),
    ): Bitmap? {
        try {
            return entry.deferred.await()
        } finally {
            releaseInFlightOnce(url, entry, released)
        }
    }

    private suspend fun loadTile(scope: CoroutineScope, url: String): Bitmap? {
        getCached(url)?.let { return it }
        val entry = acquireInFlight(scope, url)
        return awaitAcquiredEntry(url, entry)
    }

    private suspend fun fetchAndDecode(url: String): Bitmap? {
        val isOsm = TileDiskStore.isOsmTile(url)
        val now = System.currentTimeMillis()

        // 1. Disk cache lookup (always works offline even while network backoff is active)
        val diskBytes = disk.read(url, now)
        if (diskBytes != null) {
            val decoded = decodeTileBitmap(diskBytes, isOsm)
            if (decoded != null) {
                memory.put(url, decoded)
                failures.remove(url)
                return decoded
            }
            disk.remove(url)
        }

        // 2. Skip network download while global offline or provider rate-limit backoff is active
        if (now < offlineBackoffUntilMillis.get()) {
            return null
        }
        if (isOsm && now < osmBackoffUntilMillis.get()) {
            return null
        }
        if (!isOsm && now < rainViewerBackoffUntilMillis.get()) {
            return null
        }

        // 3. Network download (bounded concurrency + RainViewer rate limiting + strict host validation)
        return concurrencyLimit.withPermit {
            getCached(url)?.let { return@withPermit it }
            val attemptNow = System.currentTimeMillis()
            if (attemptNow < offlineBackoffUntilMillis.get()) return@withPermit null
            if (isOsm && attemptNow < osmBackoffUntilMillis.get()) return@withPermit null
            if (!isOsm && attemptNow < rainViewerBackoffUntilMillis.get()) return@withPermit null
            if (!isOsm) {
                awaitRainViewerSlot()
            }
            try {
                val bytes = downloadBytes(url, isOsm = isOsm)
                consecutiveNetworkFailures.set(0)
                offlineBackoffUntilMillis.set(0L)
                val decoded = decodeTileBitmap(bytes, isOsm)
                if (decoded != null) {
                    val ttl = if (isOsm) TileDiskStore.OSM_TTL_MILLIS else TileDiskStore.RADAR_TTL_MILLIS
                    disk.write(url, bytes, ttl)
                    memory.put(url, decoded)
                    failures.remove(url)
                    decoded
                } else {
                    recordUrlFailure(url)
                    null
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: RedirectSecurityException) {
                recordUrlFailure(url)
                null
            } catch (e: HttpStatusException) {
                val failNow = System.currentTimeMillis()
                if (e.code == 429 || e.code == 503) {
                    val retryMs = RetryAfterParser.resolveCooldownMillis(
                        header = e.retryAfterHeader,
                        nowMillis = failNow,
                        defaultMillis = RAINVIEWER_RATE_LIMIT_BACKOFF_MILLIS,
                        minMillis = MIN_TILE_RATE_LIMIT_BACKOFF_MILLIS,
                        maxMillis = MAX_TILE_RATE_LIMIT_BACKOFF_MILLIS,
                    )
                    if (isOsm) {
                        bumpAtomicMax(osmBackoffUntilMillis, failNow + retryMs)
                    } else {
                        bumpAtomicMax(rainViewerBackoffUntilMillis, failNow + retryMs)
                    }
                }
                recordUrlFailure(url, failNow)
                null
            } catch (e: IOException) {
                val failNow = System.currentTimeMillis()
                if (isLikelyOfflineException(e)) {
                    val count = consecutiveNetworkFailures.incrementAndGet()
                    if (count >= OFFLINE_FAILURE_THRESHOLD) {
                        bumpAtomicMax(offlineBackoffUntilMillis, failNow + OFFLINE_BACKOFF_MILLIS)
                    }
                }
                recordUrlFailure(url, failNow)
                null
            } catch (_: Exception) {
                recordUrlFailure(url)
                null
            }
        }
    }

    private fun isLikelyOfflineException(e: IOException): Boolean =
        e is UnknownHostException || e is ConnectException || e is NoRouteToHostException

    private fun bumpAtomicMax(target: AtomicLong, candidate: Long) {
        while (true) {
            val prev = target.get()
            if (candidate <= prev) break
            if (target.compareAndSet(prev, candidate)) break
        }
    }

    private fun recordUrlFailure(url: String, nowMillis: Long = System.currentTimeMillis()) {
        failures[url] = nowMillis
        pruneExpiredFailures(nowMillis)
    }

    private fun pruneExpiredFailures(nowMillis: Long = System.currentTimeMillis()) {
        if (failures.size <= MAX_FAILURE_ENTRIES) return
        val cutoff = nowMillis - FAILURE_BACKOFF_MILLIS
        val iter = failures.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value < cutoff) {
                iter.remove()
            }
        }
        // Hard-cap even if > MAX_FAILURE_ENTRIES unique URLs failed within the backoff window.
        if (failures.size > MAX_FAILURE_ENTRIES) {
            val oldest = failures.entries.sortedBy { it.value }.take(failures.size - MAX_FAILURE_ENTRIES)
            for (entry in oldest) {
                failures.remove(entry.key, entry.value)
            }
        }
    }

    internal fun reserveRainViewerSlot(
        nowMillis: Long,
        maxPerWindow: Int = RAINVIEWER_MAX_PER_MIN,
        windowMillis: Long = RATE_WINDOW_MILLIS,
    ): Pair<Long, Long?> {
        val safeMax = maxPerWindow.coerceAtLeast(1)
        val safeWindow = windowMillis.coerceAtLeast(1L)
        while (rainViewerTimestamps.isNotEmpty() && nowMillis - rainViewerTimestamps.first() >= safeWindow) {
            rainViewerTimestamps.removeFirst()
        }
        return if (rainViewerTimestamps.size < safeMax) {
            rainViewerTimestamps.addLast(nowMillis)
            0L to null
        } else {
            // Stagger queued callers against the sliding window rather than assigning the same first() slot to all.
            val anchorIdx = (rainViewerTimestamps.size - safeMax).coerceAtLeast(0)
            val slotTime = maxOf(nowMillis, rainViewerTimestamps[anchorIdx] + safeWindow)
            rainViewerTimestamps.addLast(slotTime)
            (slotTime - nowMillis).coerceAtLeast(0L) to slotTime
        }
    }

    private suspend fun awaitRainViewerSlot() {
        val (waitMs, reservedSlot) = rateLimitMutex.withLock {
            reserveRainViewerSlot(System.currentTimeMillis())
        }
        if (waitMs > 0L) {
            try {
                delay(waitMs)
            } catch (ce: CancellationException) {
                if (reservedSlot != null) {
                    withContext(NonCancellable) {
                        rateLimitMutex.withLock {
                            rainViewerTimestamps.remove(reservedSlot)
                        }
                    }
                }
                throw ce
            }
        }
    }

    private suspend fun downloadBytes(url: String, isOsm: Boolean): ByteArray {
        val allowlist = if (isOsm) HostAllowlist.OSM_TILES else HostAllowlist.RAINVIEWER
        val (bytes, _) = retryPolicy.execute {
            ValidatedHttp.getBytesAndCharset(
                client = safeHttpClient,
                url = url,
                allowlist = allowlist,
                redirectAllowlist = allowlist,
                maxBytes = TileDiskStore.MAX_SINGLE_TILE_BYTES,
            )
        }
        return bytes
    }

    private fun decodeTileBitmap(bytes: ByteArray, isOsm: Boolean): Bitmap? {
        if (bytes.isEmpty() || bytes.size.toLong() > TileDiskStore.MAX_SINGLE_TILE_BYTES) return null
        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOptions)
        } catch (_: Exception) {
            return null
        }
        if (!isAllowedDecodedDimensions(boundsOptions.outWidth, boundsOptions.outHeight, isOsm)) {
            return null
        }

        val options = BitmapFactory.Options().apply {
            inPreferredConfig = if (isOsm) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        val bitmap = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: OutOfMemoryError) {
            memory.trimToSize(memory.maxSize() / 2)
            null
        } catch (_: Exception) {
            null
        } ?: return null
        if (!isOsm && isFullyTransparent(bitmap)) {
            bitmap.recycle()
            return emptySentinel
        }
        return bitmap
    }

    private fun isFullyTransparent(bitmap: Bitmap): Boolean {
        if (!bitmap.hasAlpha()) return false
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return true
        // Fast coarse scan first, then exact scan only if coarse sample is clear.
        val step = 8
        for (y in 0 until height step step) {
            for (x in 0 until width step step) {
                if ((bitmap[x, y] ushr 24) != 0) return false
            }
        }
        val row = IntArray(width)
        for (y in 0 until height) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            for (x in 0 until width) {
                if ((row[x] ushr 24) != 0) return false
            }
        }
        return true
    }

    companion object {
        const val DEFAULT_MEMORY_BYTES: Int = 16 * 1024 * 1024
        internal const val MAX_TILE_DIMENSION_PX: Int = 1024
        internal const val MAX_DECODED_TILE_BYTES: Long = 4L * 1024L * 1024L
        private const val MAX_CONCURRENT_REQUESTS: Int = 6
        private const val MAX_CONCURRENT_PREFETCH: Int = 2
        private const val MAX_PREFETCH_BATCH_SIZE: Int = 32
        private const val FAILURE_BACKOFF_MILLIS: Long = 30_000L
        private const val OFFLINE_FAILURE_THRESHOLD: Int = 2
        private const val OFFLINE_BACKOFF_MILLIS: Long = 10_000L
        private const val RAINVIEWER_RATE_LIMIT_BACKOFF_MILLIS: Long = 30_000L
        private const val MIN_TILE_RATE_LIMIT_BACKOFF_MILLIS: Long = 10_000L
        private const val MAX_TILE_RATE_LIMIT_BACKOFF_MILLIS: Long = 5L * 60_000L
        private const val MAX_FAILURE_ENTRIES: Int = 256
        private const val RAINVIEWER_MAX_PER_MIN: Int = 90
        private const val RATE_WINDOW_MILLIS: Long = 60_000L

        internal fun isAllowedDecodedDimensions(width: Int, height: Int, isOsm: Boolean): Boolean {
            if (width !in 1..MAX_TILE_DIMENSION_PX || height !in 1..MAX_TILE_DIMENSION_PX) {
                return false
            }
            val bytesPerPixel = if (isOsm) 2L else 4L
            return width.toLong() * height.toLong() * bytesPerPixel <= MAX_DECODED_TILE_BYTES
        }
    }
}
