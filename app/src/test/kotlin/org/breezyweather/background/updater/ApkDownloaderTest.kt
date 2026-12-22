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

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class ApkDownloaderTest {

    @TempDir
    lateinit var root: File

    private val directory by lazy { File(root, "updates") }
    private val content = ByteArray(300_000) { it.toByte() }
    private val digest = "sha256:" + MessageDigest.getInstance("SHA-256").digest(content)
        .joinToString("") { "%02x".format(it) }
    private val progress = mutableListOf<Int?>()

    private fun download(code: Int = 200, expectedSize: Long? = null, expectedDigest: String? = null) = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor {
            Response.Builder()
                .request(it.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("")
                .body(content.toResponseBody())
                .build()
        }.build()
        ApkDownloader(client, directory).download(
            link = "https://example.com/skysplit.apk",
            userAgent = "test",
            expectedSize = expectedSize,
            expectedDigest = expectedDigest,
            onProgress = { progress.add(it) }
        )
    }

    @Test
    fun `downloads the file and tells the progress`() {
        val file = download(expectedSize = content.size.toLong(), expectedDigest = digest)
        file.readBytes().contentEquals(content) shouldBe true
        progress.last() shouldBe 100
        progress.filterNotNull() shouldBe progress.filterNotNull().distinct().sorted()
        directory.listFiles()!!.toList() shouldBe listOf(file)
    }

    @Test
    fun `replaces the previous version`() {
        directory.mkdirs()
        File(directory, "old.apk").writeText("old")
        download().name shouldBe "update.apk"
        directory.list()!!.toList() shouldBe listOf("update.apk")
    }

    @Test
    fun `never keeps a wrong file`() {
        shouldThrow<IOException> { download(code = 404) }
        shouldThrow<IOException> { download(expectedSize = 10L) }
        shouldThrow<IOException> { download(expectedDigest = "sha256:0123") }
        directory.list()!!.toList().shouldBeEmpty()
        // Can’t be verified, but Android checks the signature anyway
        download(expectedDigest = "md5:0123").exists() shouldBe true
    }
}
