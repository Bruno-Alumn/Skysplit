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

package org.breezyweather.background.updater.model

import android.os.Build
import org.breezyweather.BuildConfig

/**
 * Contains information about the latest release.
 */
data class Release(
    val version: String,
    val info: String,
    val releaseLink: String,
    private val assets: List<Asset> = emptyList(),
) {

    /**
     * Get the APK that best fits this device.
     *
     * Order of preference:
     * 1. APK built for one of the [supportedAbis], most preferred ABI first (`skysplit-arm64-v8a-v1.0.0.apk`)
     * 2. Universal APK (`skysplit-universal-v1.0.0.apk`)
     * 3. APK which doesn’t mention any ABI (`skysplit-v1.0.0.apk`)
     *
     * Assets starting with [prefix] are looked up first, but a release named slightly differently still works.
     *
     * @return null if there is no compatible APK, in which case [releaseLink] should be opened instead
     */
    fun getDownloadAsset(
        supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
        prefix: String = BuildConfig.GITHUB_RELEASE_PREFIX,
    ): Asset? {
        val apks = assets.filter { asset ->
            asset.downloadLink.startsWith("https://") &&
                asset.name.endsWith(".apk", ignoreCase = true) &&
                EXCLUDED_VARIANTS.none { asset.name.contains(it, ignoreCase = true) }
        }
        val (official, others) = apks.partition { it.name.startsWith(prefix, ignoreCase = true) }
        return selectApk(official, supportedAbis) ?: selectApk(others, supportedAbis)
    }

    private fun selectApk(apks: List<Asset>, supportedAbis: List<String>): Asset? {
        return supportedAbis.firstNotNullOfOrNull { abi -> apks.firstOrNull { it.abi == abi } }
            ?: apks.firstOrNull { it.name.contains("universal", ignoreCase = true) }
            ?: apks.firstOrNull { it.abi == null }
    }

    /**
     * File attached to a release
     */
    data class Asset(
        val name: String,
        val downloadLink: String,
        /**
         * In bytes, or 0 if unknown
         */
        val size: Long = 0L,
        /**
         * Such as `sha256:0123…`
         */
        val digest: String? = null,
    ) {
        /**
         * ABI mentioned in the file name, or null if there is none
         */
        val abi: String?
            get() {
                val normalizedName = name.lowercase().replace('_', '-')
                return when {
                    "arm64" in normalizedName -> "arm64-v8a"
                    "armeabi" in normalizedName || "armv7" in normalizedName -> "armeabi-v7a"
                    // Must be checked before x86
                    "x86-64" in normalizedName || "x64" in normalizedName -> "x86_64"
                    "x86" in normalizedName -> "x86"
                    else -> null
                }
            }
    }

    companion object {
        private val EXCLUDED_VARIANTS = arrayOf("freenet", "debug", "unsigned")
    }
}
