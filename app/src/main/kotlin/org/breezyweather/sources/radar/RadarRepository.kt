/*
 * This file is part of Skysplit, a fork of Breezy Weather.
 *
 * Skysplit is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Skysplit is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Skysplit. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.sources.radar

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.breezyweather.domain.radar.RadarTimeline
import org.breezyweather.domain.radar.RateLimiter
import org.breezyweather.domain.radar.TileId
import org.breezyweather.sources.radar.json.RainViewerResult
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Images of the radar, and the map behind them
 *
 * @param client must have a cache: OpenStreetMap doesn’t allow downloading the same tiles again and again
 * @param clock for the limit of requests: must never go backwards
 * @param tileCache tiles that are kept on the device between two launches, null to only rely on the cache of
 * [client]. By default, it’s next to that one.
 */
class RadarRepository(
    private val client: OkHttpClient,
    private val userAgent: () -> String,
    clock: () -> Long,
    private val tileCache: RadarTileDiskCache? = client.cache?.let {
        RadarTileDiskCache(
            directory = it.directory.resolveSibling(RadarTileDiskCache.DIRECTORY_NAME),
            maxSize = RadarTileDiskCache.MAX_SIZE,
            clock = System::currentTimeMillis
        )
    },
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The limit is 100 requests per minute and per IP address, which may be shared
     */
    private val radarLimiter = RateLimiter(maxRequests = 90, window = 60_000L, clock = clock)
    private val semaphore = Semaphore(MAX_CONCURRENT_REQUESTS)

    /**
     * Has its own limit, so that what is on the device doesn’t wait for what is being downloaded
     */
    private val diskSemaphore = Semaphore(MAX_CONCURRENT_REQUESTS)

    private val memoryCache = object : LruCache<String, Bitmap>(
        minOf(Runtime.getRuntime().maxMemory() / 4, MAX_MEMORY).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    /**
     * The whole animation must fit in memory, otherwise images would be loaded again and again
     */
    private val radarSampleSize = if (memoryCache.maxSize() < MAX_MEMORY) 2 else 1

    /**
     * Images that are available for the last 2 hours
     *
     * @throws IOException
     */
    suspend fun getTimeline(): RadarTimeline = withContext(Dispatchers.IO) {
        execute(Request.Builder().url(TIMELINE_URL).cacheControl(CacheControl.FORCE_NETWORK)).use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            try {
                json.decodeFromString<RainViewerResult>(response.body.string()).toTimeline()
            } catch (e: SerializationException) {
                throw IOException(e)
            }
        }
    }

    /**
     * Returns immediately, null if it’s not in memory
     */
    fun getCachedTile(url: String): Bitmap? = memoryCache[url]

    /**
     * Once loaded, it’s available with [getCachedTile]
     *
     * @param onlyIfSaved to only take it if it’s still on the device, without asking any server
     * @return whether it’s available
     * @throws IOException
     */
    suspend fun loadTile(url: String, onlyIfSaved: Boolean = false): Boolean {
        if (memoryCache[url] != null) return true
        val bitmap = withContext(Dispatchers.IO) {
            readSavedTile(url) ?: if (onlyIfSaved) null else downloadTile(url)
        } ?: return false
        memoryCache.put(url, bitmap)
        return true
    }

    private suspend fun readSavedTile(url: String): Bitmap? {
        val cache = tileCache ?: return null
        return diskSemaphore.withPermit {
            cache.get(url)?.let { bytes ->
                // Better to download it again than to never display it
                decode(url, bytes) ?: null.also { cache.remove(url) }
            }
        }
    }

    private suspend fun downloadTile(url: String): Bitmap {
        val isMap = url.startsWith(MAP_HOST)
        val builder = Request.Builder().url(url)
        val bytes = semaphore.withPermit {
            // What the cache of the client has doesn’t count for the limit
            execute(builder.cacheControl(ONLY_IF_CACHED)).use { it.readTile() }
        } ?: run {
            if (!isMap) radarLimiter.acquire()
            semaphore.withPermit {
                execute(builder.cacheControl(DEFAULT_CACHE_CONTROL)).use {
                    it.readTile() ?: throw IOException("HTTP ${it.code}")
                }
            }
        }
        val bitmap = decode(url, bytes) ?: throw IOException("Invalid image")
        tileCache?.put(
            key = url,
            bytes = bytes,
            timeToLive = if (isMap) RadarTileDiskCache.MAP_TIME_TO_LIVE else RadarTileDiskCache.RADAR_TIME_TO_LIVE
        )
        return bitmap
    }

    /**
     * @return null if it’s not an image
     */
    private fun decode(url: String, bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply {
            if (!url.startsWith(MAP_HOST)) inSampleSize = radarSampleSize
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        // It doesn’t rain most of the time
        return if (bitmap.isTransparent()) Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) else bitmap
    }

    private fun Response.readTile(): ByteArray? = if (isSuccessful) body.bytes() else null

    private fun Bitmap.isTransparent(): Boolean {
        if (!hasAlpha()) return false
        val row = IntArray(width)
        for (y in 0 until height) {
            getPixels(row, 0, width, 0, y, width, 1)
            if (row.any { it ushr 24 != 0 }) return false
        }
        return true
    }

    private suspend fun execute(request: Request.Builder): Response {
        val call = client.newCall(request.header("User-Agent", userAgent()).build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onResponse(call: Call, response: Response) {
                        continuation.resume(response) { _, value, _ -> value.close() }
                    }

                    override fun onFailure(call: Call, e: IOException) {
                        if (!continuation.isCancelled) continuation.resumeWithException(e)
                    }
                }
            )
        }
    }

    companion object {
        private const val TIMELINE_URL = "https://api.rainviewer.com/public/weather-maps.json"
        private const val MAP_HOST = "https://tile.openstreetmap.org/"
        private const val MAX_CONCURRENT_REQUESTS = 4

        /**
         * 13 images of 9 tiles, 1 MB each when it rains everywhere, and the map
         */
        private const val MAX_MEMORY = 128L * 1024 * 1024
        private val ONLY_IF_CACHED = CacheControl.Builder().onlyIfCached().build()
        private val DEFAULT_CACHE_CONTROL = CacheControl.Builder().build()

        fun getMapTileUrl(tile: TileId): String = "$MAP_HOST${tile.zoom}/${tile.x}/${tile.y}.png"
    }
}
