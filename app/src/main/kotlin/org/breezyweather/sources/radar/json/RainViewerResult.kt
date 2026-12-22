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

package org.breezyweather.sources.radar.json

import kotlinx.serialization.Serializable

@Serializable
data class RainViewerResult(
    val host: String? = null,
    val radar: RainViewerRadar? = null,
)

@Serializable
data class RainViewerRadar(
    val past: List<RainViewerFrame>? = null,
    /**
     * Empty since 2026
     */
    val nowcast: List<RainViewerFrame>? = null,
)

@Serializable
data class RainViewerFrame(
    /**
     * Epoch in seconds
     */
    val time: Long,
    val path: String,
)
