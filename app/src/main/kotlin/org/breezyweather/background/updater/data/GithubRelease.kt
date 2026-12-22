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

package org.breezyweather.background.updater.data

/*
 * Taken from Mihon
 * Apache License, Version 2.0
 *
 * https://github.com/mihonapp/mihon/blob/d29b7c4e5735dc137d578d3bcb3da1f0a02573e8/data/src/main/java/tachiyomi/data/release/GithubRelease.kt
 */

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.breezyweather.background.updater.model.Release

/**
 * Contains information about the latest release from GitHub.
 */
@Serializable
data class GithubRelease(
    @SerialName("tag_name") val version: String,
    @SerialName("body") val info: String? = null,
    @SerialName("html_url") val releaseLink: String,
    @SerialName("assets") val assets: List<GitHubAssets> = emptyList(),
)

/**
 * Assets class containing download url.
 */
@Serializable
data class GitHubAssets(
    val name: String? = null,
    @SerialName("browser_download_url") val downloadLink: String,
    val size: Long = 0L,
    val digest: String? = null,
)

val releaseMapper: (GithubRelease) -> Release = {
    Release(
        it.version,
        it.info.orEmpty(),
        it.releaseLink,
        it.assets.map { asset ->
            Release.Asset(
                name = asset.name ?: asset.downloadLink.substringAfterLast('/'),
                downloadLink = asset.downloadLink,
                size = asset.size,
                digest = asset.digest
            )
        }
    )
}
