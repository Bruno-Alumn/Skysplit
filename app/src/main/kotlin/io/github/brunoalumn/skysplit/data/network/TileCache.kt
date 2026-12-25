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
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
        if (bytes.isEmpty()) return
        synchronized(ioLock) {
            if (!directory.exists()) directory.mkdirs()
            val target = fileFor(url)
            val tmp = File(directory, "${target.name}.tmp.${System.nanoTime()}")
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
                pruneIfNeeded(nowMillis)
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

    private fun pruneIfNeeded(nowMillis: Long) {
        val files = directory.listFiles()?.filter { it.isFile && it.name.endsWith(TILE_EXT) } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return

        val remaining = ArrayList<File>(files.size)
        for (file in files) {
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
        private const val TILE_EXT = ".tile"

        fun isOsmTile(url: String): Boolean = url.startsWith("https://tile.openstreetmap.org/")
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
) {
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

    private val inFlightMutex = Mutex()
    private val inFlight = HashMap<String, Deferred<Bitmap?>>()
    private val failures = ConcurrentHashMap<String, Long>()
    private val concurrencyLimit = Semaphore(MAX_CONCURRENT_REQUESTS)
    private val prefetchLimit = Semaphore(MAX_CONCURRENT_PREFETCH)
    private val activeVisibleLoads = MutableStateFlow(0)
    private val prefetchJob = AtomicReference<Job?>(null)

    // Sliding-window rate limiter for RainViewer (90 req / 60s keeps safely under their 100/min limit).
    private val rateLimitMutex = Mutex()
    private val rainViewerTimestamps = ArrayDeque<Long>()

    /** Instant O(1) main-thread memory lookup. */
    fun getCached(url: String): Bitmap? = memory.get(url)

    /**
     * Fetches missing [visibleUrls] with strict priority ahead of [optionalUrls] (prefetch ring /
     * next animation frame). Stale prefetch batches are cancelled on each request so prefetch
     * tiles never starve visible viewport tiles.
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

        if (pendingVisible.isNotEmpty()) {
            // Increment activeVisibleLoads synchronously before launching optional prefetch so
            // optional coroutines cannot acquire permits ahead of visible tiles.
            activeVisibleLoads.update { it + pendingVisible.size }
            for (url in pendingVisible) {
                scope.launch(Dispatchers.IO) {
                    try {
                        val loaded = loadTile(scope, url)
                        if (loaded != null) onTileLoaded()
                    } finally {
                        activeVisibleLoads.update { (it - 1).coerceAtLeast(0) }
                    }
                }
            }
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
        prefetchJob.getAndSet(null)?.cancel()
        memory.evictAll()
        failures.clear()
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
        if (memory.get(url) != null) return true
        val failedAt = failures[url]
        if (failedAt != null && nowMillis - failedAt < FAILURE_BACKOFF_MILLIS) return true
        return false
    }

    private suspend fun loadTile(scope: CoroutineScope, url: String): Bitmap? {
        memory.get(url)?.let { return it }

        val deferred = inFlightMutex.withLock {
            inFlight[url] ?: scope.async(Dispatchers.IO) {
                try {
                    fetchAndDecode(url)
                } finally {
                    inFlightMutex.withLock {
                        inFlight.remove(url)
                    }
                }
            }.also { inFlight[url] = it }
        }
        return deferred.await()
    }

    private suspend fun fetchAndDecode(url: String): Bitmap? {
        val isOsm = TileDiskStore.isOsmTile(url)
        val now = System.currentTimeMillis()

        // 1. Disk cache lookup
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

        // 2. Network download (bounded concurrency + RainViewer rate limiting)
        return concurrencyLimit.withPermit {
            memory.get(url)?.let { return@withPermit it }
            if (!isOsm) {
                awaitRainViewerSlot()
            }
            try {
                val bytes = downloadBytes(url)
                val decoded = decodeTileBitmap(bytes, isOsm)
                if (decoded != null) {
                    val ttl = if (isOsm) TileDiskStore.OSM_TTL_MILLIS else TileDiskStore.RADAR_TTL_MILLIS
                    disk.write(url, bytes, ttl)
                    memory.put(url, decoded)
                    failures.remove(url)
                    decoded
                } else {
                    failures[url] = System.currentTimeMillis()
                    pruneExpiredFailures()
                    null
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                failures[url] = System.currentTimeMillis()
                pruneExpiredFailures()
                null
            }
        }
    }

    private fun pruneExpiredFailures() {
        if (failures.size <= MAX_FAILURE_ENTRIES) return
        val cutoff = System.currentTimeMillis() - FAILURE_BACKOFF_MILLIS
        val iter = failures.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value < cutoff) {
                iter.remove()
            }
        }
    }

    private suspend fun awaitRainViewerSlot() {
        val waitMs = rateLimitMutex.withLock {
            val now = System.currentTimeMillis()
            while (rainViewerTimestamps.isNotEmpty() && now - rainViewerTimestamps.first() >= RATE_WINDOW_MILLIS) {
                rainViewerTimestamps.removeFirst()
            }
            if (rainViewerTimestamps.size < RAINVIEWER_MAX_PER_MIN) {
                rainViewerTimestamps.addLast(now)
                0L
            } else {
                val slotTime = rainViewerTimestamps.first() + RATE_WINDOW_MILLIS
                rainViewerTimestamps.addLast(slotTime)
                (slotTime - now).coerceAtLeast(0L)
            }
        }
        if (waitMs > 0L) {
            delay(waitMs)
        }
    }

    private suspend fun downloadBytes(url: String): ByteArray = suspendCancellableCoroutine { cont ->
        val request = Request.Builder()
            .url(url)
            .get()
            .build()
        val call = httpClient.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful) {
                        if (cont.isActive) {
                            cont.resumeWithException(HttpStatusException(res.code, "Tile HTTP ${res.code}"))
                        }
                        return
                    }
                    try {
                        val bytes = res.body.bytes()
                        if (cont.isActive) cont.resume(bytes)
                    } catch (e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                }
            }
        })
    }

    private fun decodeTileBitmap(bytes: ByteArray, isOsm: Boolean): Bitmap? {
        if (bytes.isEmpty()) return null
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = if (isOsm) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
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
        private const val MAX_CONCURRENT_REQUESTS: Int = 6
        private const val MAX_CONCURRENT_PREFETCH: Int = 2
        private const val FAILURE_BACKOFF_MILLIS: Long = 30_000L
        private const val MAX_FAILURE_ENTRIES: Int = 256
        private const val RAINVIEWER_MAX_PER_MIN: Int = 90
        private const val RATE_WINDOW_MILLIS: Long = 60_000L
    }
}
