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

import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Tile of a slippy map (“XYZ”). (0, 0) is the north-west one.
 */
data class TileId(
    val zoom: Int,
    val x: Int,
    val y: Int,
)

/**
 * Position on the map in Web Mercator, from 0 to 1 whatever the zoom is. (0, 0) is the north-west corner.
 */
data class WorldPoint(
    val x: Double,
    val y: Double,
) {
    val latitude: Double
        get() = Math.toDegrees(atan(sinh(PI * (1 - 2 * y))))
    val longitude: Double
        get() = x * 360 - 180

    fun toTile(zoom: Int): TileId {
        val count = 1 shl zoom
        return TileId(
            zoom = zoom,
            x = floor(x * count).toInt().coerceIn(0, count - 1),
            y = floor(y * count).toInt().coerceIn(0, count - 1)
        )
    }

    companion object {
        /**
         * The map is a square, so it doesn’t go up to the poles
         */
        const val MAX_LATITUDE = 85.05112877980659

        fun of(latitude: Double, longitude: Double): WorldPoint {
            val radians = Math.toRadians(latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE))
            return WorldPoint(
                x = ((longitude + 180) / 360).mod(1.0),
                y = ((1 - asinh(tan(radians)) / PI) / 2).coerceIn(0.0, 1.0)
            )
        }
    }
}

/**
 * Tile to display, with its position on the screen in pixels
 */
data class VisibleTile(
    val id: TileId,
    val left: Double,
    val top: Double,
    val size: Double,
)

/**
 * What is displayed on the map
 *
 * @param zoom can be anything between two levels of tiles
 */
data class RadarCamera(
    val center: WorldPoint,
    val zoom: Double,
) {
    /**
     * Size of the whole world in pixels
     *
     * @param tileSize size of a tile in pixels when [zoom] is the one of the tile
     */
    private fun worldSize(tileSize: Double): Double = tileSize * 2.0.pow(zoom)

    /**
     * Position on the screen in pixels, relative to the center of the map
     */
    fun offsetOf(point: WorldPoint, tileSize: Double): Pair<Double, Double> {
        val worldSize = worldSize(tileSize)
        // The shortest way may be through the 180th meridian
        val dx = (point.x - center.x + 0.5).mod(1.0) - 0.5
        return dx * worldSize to (point.y - center.y) * worldSize
    }

    /**
     * Moves the map, as if the finger moved by these numbers of pixels
     */
    fun panBy(dx: Double, dy: Double, tileSize: Double): RadarCamera {
        val worldSize = worldSize(tileSize)
        return copy(
            center = WorldPoint(
                x = (center.x - dx / worldSize).mod(1.0),
                y = (center.y - dy / worldSize).coerceIn(0.0, 1.0)
            )
        )
    }

    /**
     * What is at ([focusX], [focusY]), relative to the center of the map, stays there
     */
    fun zoomBy(factor: Double, focusX: Double, focusY: Double, tileSize: Double): RadarCamera {
        return zoomTo(zoom + ln(factor) / ln(2.0), focusX, focusY, tileSize)
    }

    fun zoomTo(zoom: Double, focusX: Double = 0.0, focusY: Double = 0.0, tileSize: Double): RadarCamera {
        val newZoom = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        // The scale really applied, once limited
        val scale = 2.0.pow(newZoom - this.zoom)
        return copy(zoom = newZoom).panBy(focusX * (1 - scale), focusY * (1 - scale), tileSize)
    }

    /**
     * Tiles needed to fill a map of [width] × [height] pixels, the closest to the center first
     */
    fun getVisibleTiles(tileZoom: Int, width: Double, height: Double, tileSize: Double): List<VisibleTile> {
        if (width <= 0 || height <= 0) return emptyList()
        val count = 1 shl tileZoom
        val size = worldSize(tileSize) / count
        val originX = width / 2 - center.x * count * size
        val originY = height / 2 - center.y * count * size
        val columns = floor(-originX / size).toInt()..floor((width - originX) / size - EPSILON).toInt()
        val rows = floor(-originY / size).toInt()..floor((height - originY) / size - EPSILON).toInt()
        return rows.filter { it in 0 until count }
            .flatMap { row ->
                columns.map { column ->
                    VisibleTile(
                        id = TileId(tileZoom, column.mod(count), row),
                        left = originX + column * size,
                        top = originY + row * size,
                        size = size
                    )
                }
            }
            .sortedBy {
                val dx = it.left + size / 2 - width / 2
                val dy = it.top + size / 2 - height / 2
                dx * dx + dy * dy
            }
    }

    /**
     * The most detailed tiles that need at most [maxTiles] tiles to fill the map. It must not depend on the center,
     * otherwise tiles would be loaded again when moving the map.
     */
    fun getTileZoom(maxZoom: Int, maxTiles: Int, width: Double, height: Double, tileSize: Double): Int {
        for (tileZoom in minOf(maxZoom, MAX_ZOOM.toInt()) downTo 1) {
            val size = worldSize(tileSize) / (1 shl tileZoom)
            val columns = floor(width / size).toInt() + 2
            val rows = floor(height / size).toInt() + 2
            if (columns * rows <= maxTiles) return tileZoom
        }
        return 0
    }

    companion object {
        const val MIN_ZOOM = 3.0
        const val MAX_ZOOM = 11.0
        const val DEFAULT_ZOOM = 7.0
        private const val EPSILON = 1e-9
    }
}
