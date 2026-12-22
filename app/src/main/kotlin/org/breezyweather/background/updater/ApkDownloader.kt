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

package org.breezyweather.background.updater

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * @param directory only for this use: everything else in it is deleted
 */
internal class ApkDownloader(
    private val client: OkHttpClient,
    private val directory: File,
) {
    /**
     * @param expectedDigest such as `sha256:0123…`. Ignored if it’s from another algorithm.
     * @param onProgress called with a percentage, or null if the size is unknown
     * @throws IOException if the file could not be downloaded, or is not the expected one
     */
    suspend fun download(
        link: String,
        userAgent: String,
        expectedSize: Long?,
        expectedDigest: String?,
        onProgress: (Int?) -> Unit,
    ): File {
        // An update takes a lot of space, don’t keep old ones
        directory.deleteRecursively()
        if (!directory.mkdirs()) throw IOException("Can’t create $directory")
        val temporaryFile = File(directory, "update.tmp")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            execute(Request.Builder().url(link).header("User-Agent", userAgent).build()).use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                val size = response.body.contentLength().takeIf { it > 0 } ?: expectedSize
                var progress = -1
                var downloaded = 0L
                val buffer = ByteArray(BUFFER_SIZE)
                temporaryFile.outputStream().use { output ->
                    val input = response.body.byteStream()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        downloaded += count
                        if (size != null) {
                            val newProgress = (downloaded * 100 / size).toInt().coerceAtMost(100)
                            // Android ignores notifications that are updated too often
                            if (newProgress >= progress + PROGRESS_STEP || (newProgress == 100 && progress != 100)) {
                                progress = newProgress
                                onProgress(progress)
                            }
                        }
                    }
                }
                if (expectedSize != null && downloaded != expectedSize) {
                    throw IOException("Expected $expectedSize bytes, but got $downloaded")
                }
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            val expectedSha256 = expectedDigest?.takeIf { it.startsWith(DIGEST_PREFIX) }?.removePrefix(DIGEST_PREFIX)
            if (expectedSha256 != null && !expectedSha256.equals(sha256, ignoreCase = true)) {
                throw IOException("Wrong digest: $sha256")
            }
            val file = File(directory, "update.apk")
            if (!temporaryFile.renameTo(file)) throw IOException("Can’t rename $temporaryFile")
            return file
        } finally {
            temporaryFile.delete()
        }
    }

    private suspend fun execute(request: Request): Response = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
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

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_STEP = 2
        private const val DIGEST_PREFIX = "sha256:"
    }
}
