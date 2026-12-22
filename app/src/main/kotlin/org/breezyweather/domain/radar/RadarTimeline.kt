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

package org.breezyweather.domain.radar

/**
 * Image of the rain at a given time, for the whole world
 */
data class RadarFrame(
    /**
     * Epoch in milliseconds
     */
    val time: Long,
    val path: String,
    val isForecast: Boolean = false,
)

data class RadarTimeline(
    val host: String,
    /**
     * From the oldest to the newest. Never empty.
     */
    val frames: List<RadarFrame>,
) {
    /**
     * Last frame that is not a forecast
     */
    val latestIndex: Int = frames.indexOfLast { !it.isForecast }.coerceAtLeast(0)

    /**
     * In minutes, compared to the last frame that is not a forecast
     */
    fun offsetInMinutes(index: Int): Int {
        return ((frames[index].time - frames[latestIndex].time) / 60_000L).toInt()
    }

    /**
     * All frames, the ones that will be needed first at the beginning: the one being displayed, those just after and
     * just before it so that moving to them is immediate, then the others as the animation plays them.
     */
    fun getLoadingOrder(current: Int): List<Int> {
        val size = frames.size
        val around = listOf(current, current + 1, current - 1 + size)
        return (around + (2 until size).map { current + it }).map { it % size }.distinct()
    }

    /**
     * If the server or the device stopped updating it, don’t say that it’s now
     */
    fun isLive(now: Long): Boolean = now - frames[latestIndex].time < MAX_LIVE_AGE

    fun getTileUrl(frame: RadarFrame, tile: TileId): String {
        return "$host${frame.path}/$TILE_SIZE/${tile.zoom}/${tile.x}/${tile.y}/$COLOR_SCHEME/$OPTIONS.png"
    }

    companion object {
        /**
         * Beyond that, the server returns an image saying that it’s not supported
         */
        const val MAX_TILE_ZOOM = 7
        const val TILE_SIZE = 512

        /**
         * “Universal Blue”, the only one that is still available
         */
        private const val COLOR_SCHEME = 2

        /**
         * Smoothed, and with snow
         */
        private const val OPTIONS = "1_1"
        private const val MAX_LIVE_AGE = 25 * 60_000L
    }
}
