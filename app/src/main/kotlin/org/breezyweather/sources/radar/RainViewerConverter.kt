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

import org.breezyweather.domain.radar.RadarFrame
import org.breezyweather.domain.radar.RadarTimeline
import org.breezyweather.sources.radar.json.RainViewerFrame
import org.breezyweather.sources.radar.json.RainViewerResult
import java.io.IOException

/**
 * @throws IOException if there is nothing to display
 */
internal fun RainViewerResult.toTimeline(): RadarTimeline {
    // Tiles tell where the user is
    val host = host?.takeIf { it.startsWith("https://") } ?: throw IOException("Invalid host: $host")
    fun List<RainViewerFrame>?.toFrames(isForecast: Boolean) = orEmpty()
        .sortedBy { it.time }
        .map { RadarFrame(it.time * 1000, it.path, isForecast) }

    val past = radar?.past.toFrames(isForecast = false)
    if (past.isEmpty()) throw IOException("No radar image")
    return RadarTimeline(host, past + radar?.nowcast.toFrames(isForecast = true).filter { it.time > past.last().time })
}
