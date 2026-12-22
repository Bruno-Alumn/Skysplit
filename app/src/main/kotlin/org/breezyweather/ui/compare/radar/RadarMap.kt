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

package org.breezyweather.ui.compare.radar

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.breezyweather.domain.radar.RadarCamera
import org.breezyweather.domain.radar.RadarFrame
import org.breezyweather.domain.radar.RadarTimeline
import org.breezyweather.domain.radar.TileId
import org.breezyweather.domain.radar.VisibleTile
import org.breezyweather.domain.radar.WorldPoint
import org.breezyweather.sources.radar.RadarRepository
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal val RadarCameraSaver = listSaver<RadarCamera, Double>(
    save = { listOf(it.center.x, it.center.y, it.zoom) },
    restore = { (x, y, zoom) -> RadarCamera(WorldPoint(x, y), zoom) }
)

/**
 * Tiles that are needed to display the map
 *
 * @param density of the screen. Text of the map would be too small to be read without it.
 */
internal class RadarViewport(
    private val size: IntSize,
    density: Float,
) {
    val tileSize: Double = (MAP_TILE_SIZE * (density / 1.6).coerceAtLeast(1.0))

    fun getMapTiles(camera: RadarCamera): List<VisibleTile> = camera.getVisibleTiles(
        tileZoom = camera.zoom.roundToInt(),
        width = size.width.toDouble(),
        height = size.height.toDouble(),
        tileSize = tileSize
    )

    fun getRadarTiles(camera: RadarCamera): List<VisibleTile> {
        val width = size.width.toDouble()
        val height = size.height.toDouble()
        return camera.getVisibleTiles(
            tileZoom = camera.getTileZoom(
                maxZoom = RadarTimeline.MAX_TILE_ZOOM,
                maxTiles = MAX_RADAR_TILES,
                width = width,
                height = height,
                tileSize = tileSize
            ),
            width = width,
            height = height,
            tileSize = tileSize
        )
    }

    companion object {
        private const val MAP_TILE_SIZE = 256

        /**
         * For each of the 13 images. There can’t be more than 100 requests per minute.
         */
        private const val MAX_RADAR_TILES = 9
    }
}

/**
 * @param camera read when drawing, so that moving the map is smooth
 * @param windDirection where the wind comes from, in degrees
 */
@Composable
internal fun RadarMap(
    viewModel: RadarViewModel,
    camera: () -> RadarCamera,
    onCameraChange: (RadarCamera) -> Unit,
    onZoomIn: (Offset) -> Unit,
    viewport: RadarViewport,
    onSizeChange: (IntSize) -> Unit,
    frame: RadarFrame?,
    location: WorldPoint,
    windDirection: Double?,
    isDark: Boolean,
    accentColor: Color,
    description: String,
    modifier: Modifier = Modifier,
) {
    val currentViewport by rememberUpdatedState(viewport)
    val currentCamera by rememberUpdatedState(camera)
    val currentOnCameraChange by rememberUpdatedState(onCameraChange)
    val currentOnZoomIn by rememberUpdatedState(onZoomIn)
    val mapFilter = if (isDark) DarkMapFilter else LightMapFilter
    val backgroundColor = if (isDark) Color(0xFF1C2027) else Color(0xFFF1F1EF)

    Canvas(
        modifier = modifier
            .onSizeChanged(onSizeChange)
            .clipToBounds()
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val tileSize = currentViewport.tileSize
                    currentOnCameraChange(
                        currentCamera()
                            .panBy(pan.x.toDouble(), pan.y.toDouble(), tileSize)
                            .zoomBy(
                                factor = zoom.toDouble(),
                                focusX = (centroid.x - size.width / 2f).toDouble(),
                                focusY = (centroid.y - size.height / 2f).toDouble(),
                                tileSize = tileSize
                            )
                    )
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { currentOnZoomIn(it - Offset(size.width / 2f, size.height / 2f)) }
                )
            }
    ) {
        // Draws again when a tile is available
        viewModel.tileVersion
        val visibleCamera = camera()

        drawRect(backgroundColor)
        viewport.getMapTiles(visibleCamera).forEach { tile ->
            drawTile(tile, mapFilter) { viewModel.getTile(RadarRepository.getMapTileUrl(it)) }
        }
        val timeline = viewModel.timeline
        if (frame != null && timeline != null) {
            viewport.getRadarTiles(visibleCamera).forEach { tile ->
                drawTile(tile, alpha = RADAR_ALPHA) { viewModel.getTile(timeline.getTileUrl(frame, it)) }
            }
        }

        val (x, y) = visibleCamera.offsetOf(location, viewport.tileSize)
        val pin = center + Offset(x.toFloat(), y.toFloat())
        if (windDirection != null) drawWind(pin, windDirection, isDark)
        drawCircle(Color.Black.copy(alpha = 0.25f), radius = 11.dp.toPx(), center = pin)
        drawCircle(Color.White, radius = 9.dp.toPx(), center = pin)
        drawCircle(accentColor, radius = 6.dp.toPx(), center = pin)
    }
}

/**
 * As long as it’s not available, displays a part of a less detailed one
 */
private fun DrawScope.drawTile(
    tile: VisibleTile,
    colorFilter: ColorFilter? = null,
    alpha: Float = 1f,
    getBitmap: (TileId) -> Bitmap?,
) {
    // Both sides are rounded the same way, so that there is no gap between tiles
    val left = tile.left.roundToInt()
    val top = tile.top.roundToInt()
    val size = IntSize(
        width = (tile.left + tile.size).roundToInt() - left,
        height = (tile.top + tile.size).roundToInt() - top
    )
    for (levels in 0..minOf(MAX_FALLBACK_LEVELS, tile.id.zoom)) {
        val id = TileId(tile.id.zoom - levels, tile.id.x shr levels, tile.id.y shr levels)
        val bitmap = getBitmap(id) ?: continue
        // Nothing on this one
        if (bitmap.width <= 1) return
        val sourceSize = bitmap.width shr levels
        drawImage(
            image = bitmap.asImageBitmap(),
            srcOffset = IntOffset(
                x = (tile.id.x - (id.x shl levels)) * sourceSize,
                y = (tile.id.y - (id.y shl levels)) * sourceSize
            ),
            srcSize = IntSize(sourceSize, sourceSize),
            dstOffset = IntOffset(left, top),
            dstSize = size,
            alpha = alpha,
            colorFilter = colorFilter,
            filterQuality = FilterQuality.Low
        )
        return
    }
}

/**
 * Arrow going where the wind goes
 */
private fun DrawScope.drawWind(pin: Offset, direction: Double, isDark: Boolean) {
    val angle = Math.toRadians(direction + 180)
    val vector = Offset(sin(angle).toFloat(), -cos(angle).toFloat())
    val side = Offset(-vector.y, vector.x)
    val start = pin + vector * 12.dp.toPx()
    val end = pin + vector * 40.dp.toPx()
    val head = 7.dp.toPx()

    // The outline makes it visible above rain
    listOf(
        5.dp to (if (isDark) Color.Black else Color.White),
        2.5.dp to (if (isDark) Color.White else Color.Black)
    ).forEach { (width, color) ->
        fun line(from: Offset, to: Offset) = drawLine(color, from, to, width.toPx(), StrokeCap.Round)
        line(start, end)
        line(end, end - vector * head + side * head)
        line(end, end - vector * head - side * head)
    }
}

private const val RADAR_ALPHA = 0.8f
private const val MAX_FALLBACK_LEVELS = 4

/**
 * Colors must be discreet, otherwise the rain is hard to see
 */
private val LightMapFilter = ColorFilter.colorMatrix(mapMatrix(saturation = 0.3f, scale = 0.85f, offset = 38f))

/**
 * Light becomes dark, and the other way round
 */
private val DarkMapFilter = ColorFilter.colorMatrix(mapMatrix(saturation = 0f, scale = -0.8f, offset = 226f))

private fun mapMatrix(saturation: Float, scale: Float, offset: Float): ColorMatrix {
    val luminance = floatArrayOf(0.213f, 0.715f, 0.072f)
    val values = FloatArray(20)
    for (row in 0..2) {
        for (column in 0..2) {
            val identity = if (row == column) saturation else 0f
            values[row * 5 + column] = scale * (luminance[column] * (1 - saturation) + identity)
        }
        values[row * 5 + 4] = offset
    }
    // A bit of blue is easier on the eyes than pure gray
    if (scale < 0) values[14] += 8f
    values[18] = 1f
    return ColorMatrix(values)
}
