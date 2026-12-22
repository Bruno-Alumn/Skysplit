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

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.breezyweather.background.updater.model.Release
import org.breezyweather.background.updater.model.ReleaseVersion
import org.junit.jupiter.api.Test

class ReleaseTest {

    private val pixel = listOf("arm64-v8a", "armeabi-v7a", "armeabi")

    private fun release(vararg names: String) = Release(
        version = "v1.1.0",
        info = "",
        releaseLink = "https://example.com/release",
        assets = names.map { Release.Asset(it, "https://example.com/$it") }
    )

    private fun Release.assetFor(vararg abis: String) = getDownloadAsset(abis.toList(), "skysplit")?.downloadLink
        ?.removePrefix("https://example.com/")

    @Test
    fun `asset matching the ABI is preferred`() {
        val release = release(
            "skysplit-universal-v1.1.0.apk",
            "skysplit-x86-v1.1.0.apk",
            "skysplit-x86_64-v1.1.0.apk",
            "skysplit-armeabi-v7a-v1.1.0.apk",
            "skysplit-arm64-v8a-v1.1.0.apk",
            "skysplit-arm64-v8a-v1.1.0.apk.sha256"
        )
        release.assetFor(*pixel.toTypedArray()) shouldBe "skysplit-arm64-v8a-v1.1.0.apk"
        release.assetFor("armeabi-v7a", "armeabi") shouldBe "skysplit-armeabi-v7a-v1.1.0.apk"
        release.assetFor("x86_64", "x86") shouldBe "skysplit-x86_64-v1.1.0.apk"
        release.assetFor("x86") shouldBe "skysplit-x86-v1.1.0.apk"
        release.assetFor("riscv64") shouldBe "skysplit-universal-v1.1.0.apk"
    }

    @Test
    fun `universal APK is used if there is none for the ABI`() {
        release("skysplit-x86-v1.1.0.apk", "skysplit-universal-v1.1.0.apk")
            .assetFor(*pixel.toTypedArray()) shouldBe "skysplit-universal-v1.1.0.apk"
        release("skysplit-v1.1.0.apk").assetFor(*pixel.toTypedArray()) shouldBe "skysplit-v1.1.0.apk"
    }

    @Test
    fun `releases without a compatible APK have no download link`() {
        release().assetFor(*pixel.toTypedArray()).shouldBeNull()
        release("source.zip", "checksums.txt").assetFor(*pixel.toTypedArray()).shouldBeNull()
        release("skysplit-x86_64-v1.1.0.apk").assetFor(*pixel.toTypedArray()).shouldBeNull()
        release("skysplit-arm64-v8a-v1.1.0-unsigned.apk").assetFor(*pixel.toTypedArray()).shouldBeNull()
    }

    @Test
    fun `versions are compared numerically`() {
        ReleaseVersion.isNewer("1.0.0", "v1.0.1") shouldBe true
        ReleaseVersion.isNewer("1.9.0", "v1.10.0") shouldBe true
        ReleaseVersion.isNewer("1.0.0", "2.0") shouldBe true
        ReleaseVersion.isNewer("1.0.0", "skysplit-v1.1.0") shouldBe true
        ReleaseVersion.isNewer("1.0.0", "v1.0.0") shouldBe false
        ReleaseVersion.isNewer("1.0.0", "v1.0") shouldBe false
        ReleaseVersion.isNewer("1.1.0", "v1.0.9") shouldBe false
        ReleaseVersion.isNewer("10.0.0", "v9.9.9") shouldBe false
    }

    @Test
    fun `variants of the installed version are supported`() {
        ReleaseVersion.isNewer("1.0.0_freenet", "v1.0.0") shouldBe false
        ReleaseVersion.isNewer("1.0.0-debug", "v1.0.1") shouldBe true
        // A stable version replaces its pre-releases, but not the opposite
        ReleaseVersion.isNewer("1.1.0-beta2", "v1.1.0") shouldBe true
        ReleaseVersion.isNewer("1.1.0", "v1.1.0-beta2") shouldBe false
    }

    @Test
    fun `unreadable tags are never an update`() {
        ReleaseVersion.isNewer("1.0.0", "") shouldBe false
        ReleaseVersion.isNewer("1.0.0", "nightly") shouldBe false
        ReleaseVersion.parseOrNull("nightly").shouldBeNull()
    }
}
