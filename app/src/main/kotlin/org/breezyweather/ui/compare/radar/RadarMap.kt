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
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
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
import kotlin.math.abs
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
    val longestSide: Double = maxOf(size.width, size.height).toDouble()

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
 * Image of the radar that is displayed, and the one it replaces as long as it’s still fading out
 */
@Stable
internal class RadarFrameFader(frame: RadarFrame?) {
    var previous by mutableStateOf<RadarFrame?>(null)
        private set
    var current by mutableStateOf(frame)
        private set

    /**
     * From 0 when only [previous] is visible, to 1 when only [current] is
     */
    var progress by mutableFloatStateOf(1f)
        private set

    /**
     * @param duration of the transition in milliseconds, 0 to replace the image at once
     */
    suspend fun show(frame: RadarFrame?, duration: Int) {
        if (frame == current) return
        // When another transition is interrupted, starts from the image that is the most visible
        val start = previous?.takeIf { progress < 0.5f } ?: current
        current = frame
        previous = start.takeIf { frame != null && duration > 0 && it != frame }
        if (previous == null) {
            progress = 1f
            return
        }
        progress = 0f
        animate(0f, 1f, animationSpec = tween(duration, easing = LinearEasing)) { value, _ -> progress = value }
        previous = null
    }
}

/**
 * @param camera read when drawing, so that moving the map is smooth
 * @param onGestureStart a finger is on the map, which must stop moving by itself
 * @param onFling the finger left the map while moving at this speed, in pixels per second
 * @param onZoomIn at this position, relative to the center of the map
 * @param crossfadeDuration time it takes to go from a frame to another, in milliseconds
 * @param windDirection where the wind comes from, in degrees
 */
@Composable
internal fun RadarMap(
    timeline: RadarTimeline?,
    tileVersion: () -> Int,
    getTile: (String) -> Bitmap?,
    camera: () -> RadarCamera,
    onGestureStart: () -> Unit,
    onCameraChange: (RadarCamera) -> Unit,
    onFling: (Offset) -> Unit,
    onZoomIn: (Offset) -> Unit,
    viewport: RadarViewport,
    onSizeChange: (IntSize) -> Unit,
    frame: RadarFrame?,
    crossfadeDuration: Int,
    location: WorldPoint,
    windDirection: Double?,
    isDark: Boolean,
    accentColor: Color,
    description: String,
    modifier: Modifier = Modifier,
) {
    val currentViewport by rememberUpdatedState(viewport)
    val currentCamera by rememberUpdatedState(camera)
    val currentOnGestureStart by rememberUpdatedState(onGestureStart)
    val currentOnCameraChange by rememberUpdatedState(onCameraChange)
    val currentOnFling by rememberUpdatedState(onFling)
    val currentOnZoomIn by rememberUpdatedState(onZoomIn)
    val mapFilter = if (isDark) DarkMapFilter else LightMapFilter
    val backgroundColor = if (isDark) Color(0xFF1C2027) else Color(0xFFF1F1EF)

    val fader = remember { RadarFrameFader(frame) }
    val currentCrossfadeDuration by rememberUpdatedState(crossfadeDuration)
    LaunchedEffect(frame) { fader.show(frame, currentCrossfadeDuration) }
    val radarPaint = remember { Paint().apply { alpha = RADAR_ALPHA } }

    Canvas(
        modifier = modifier
            .onSizeChanged(onSizeChange)
            .clipToBounds()
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                detectMapGestures(
                    onStart = { currentOnGestureStart() },
                    onTransform = { centroid, pan, zoom ->
                        currentOnCameraChange(
                            currentCamera().transformBy(
                                panX = pan.x.toDouble(),
                                panY = pan.y.toDouble(),
                                zoomFactor = zoom.toDouble(),
                                centroidX = (centroid.x - size.width / 2f).toDouble(),
                                centroidY = (centroid.y - size.height / 2f).toDouble(),
                                tileSize = currentViewport.tileSize
                            )
                        )
                    },
                    onFling = { currentOnFling(it) }
                )
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { currentOnZoomIn(it - Offset(size.width / 2f, size.height / 2f)) }
                )
            }
    ) {
        // Draws again when a tile is available
        if (tileVersion() < 0) return@Canvas
        val visibleCamera = camera()

        drawRect(backgroundColor)
        viewport.getMapTiles(visibleCamera).forEach { tile ->
            drawTile(tile, mapFilter) { getTile(RadarRepository.getMapTileUrl(it)) }
        }
        val current = fader.current
        if (current != null && timeline != null) {
            val tiles = viewport.getRadarTiles(visibleCamera)
            val previous = fader.previous
            val progress = fader.progress
            if (previous != null && progress < 1f) {
                // Both images are added up in a layer of their own. Drawing one above the other would make rain
                // that doesn’t move lighter during the transition.
                drawIntoCanvas { canvas ->
                    canvas.saveLayer(size.toRect(), radarPaint)
                    tiles.forEach { tile ->
                        drawTile(tile, alpha = 1f - progress) { getTile(timeline.getTileUrl(previous, it)) }
                    }
                    tiles.forEach { tile ->
                        drawTile(tile, alpha = progress, blendMode = BlendMode.Plus) {
                            getTile(timeline.getTileUrl(current, it))
                        }
                    }
                    canvas.restore()
                }
            } else {
                tiles.forEach { tile ->
                    drawTile(tile, alpha = RADAR_ALPHA) { getTile(timeline.getTileUrl(current, it)) }
                }
            }
        }

        val (x, y) = visibleCamera.offsetOf(location, viewport.tileSize)
        val pin = center + Offset(x.toFloat(), y.toFloat())
        if (windDirection != null) drawWind(pin, windDirection, isDark)
        // High-contrast ring + center dot on both light and dark maps (accentColor is near-white in dark mode)
        val pinCenterColor = if (isDark) Color(0xFF0D1014) else accentColor
        drawCircle(Color.Black.copy(alpha = if (isDark) 0.45f else 0.25f), radius = 11.dp.toPx(), center = pin)
        drawCircle(Color.White, radius = 9.dp.toPx(), center = pin)
        drawCircle(pinCenterColor, radius = 5.5.dp.toPx(), center = pin)
    }
}

/**
 * Moving the map with a finger, and zooming with two of them around the place that is between them
 *
 * @param onStart as soon as a finger is on the map
 * @param onTransform fingers are now around `centroid`, after moving by `pan` and getting `zoom` times as far from
 * each other
 * @param onFling the map was thrown at this speed, in pixels per second
 */
private suspend fun PointerInputScope.detectMapGestures(
    onStart: () -> Unit,
    onTransform: (centroid: Offset, pan: Offset, zoom: Float) -> Unit,
    onFling: (velocity: Offset) -> Unit,
) {
    val minFlingSpeed = MinFlingSpeed.toPx()
    val maxFlingSpeed = MaxFlingSpeed.toPx()
    awaitEachGesture {
        val touchSlop = viewConfiguration.touchSlop
        val velocityTracker = VelocityTracker()
        var travel = Offset.Zero
        var zoom = 1f
        var isPastTouchSlop = false
        var hadSeveralFingers = false
        var isCanceled: Boolean

        awaitFirstDown(requireUnconsumed = false)
        onStart()
        do {
            val event = awaitPointerEvent()
            isCanceled = event.changes.any { it.isConsumed }
            if (!isCanceled) {
                val zoomChange = event.calculateZoom()
                val panChange = event.calculatePan()
                if (event.changes.count { it.pressed } > 1) hadSeveralFingers = true
                travel += panChange
                if (!isPastTouchSlop) {
                    zoom *= zoomChange
                    val zoomMotion = abs(1 - zoom) * event.calculateCentroidSize(useCurrent = false)
                    isPastTouchSlop = zoomMotion > touchSlop || travel.getDistance() > touchSlop
                }
                if (isPastTouchSlop) {
                    val centroid = event.calculateCentroid(useCurrent = true)
                    if (centroid.isSpecified && (zoomChange != 1f || panChange != Offset.Zero)) {
                        onTransform(centroid, panChange, zoomChange)
                    }
                    // The centroid jumps when a finger is added or removed, but not the distance it covered
                    velocityTracker.addPosition(event.changes.first().uptimeMillis, travel)
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            }
        } while (!isCanceled && event.changes.any { it.pressed })

        // Fingers never leave at the same time after zooming: the last one must not throw the map away
        if (isPastTouchSlop && !isCanceled && !hadSeveralFingers) {
            val velocity = velocityTracker.calculateVelocity().let { Offset(it.x, it.y) }
            val speed = velocity.getDistance()
            if (speed >= minFlingSpeed) onFling(velocity * (minOf(speed, maxFlingSpeed) / speed))
        }
    }
}

/**
 * As long as it’s not available, displays a part of a less detailed one
 */
private fun DrawScope.drawTile(
    tile: VisibleTile,
    colorFilter: ColorFilter? = null,
    alpha: Float = 1f,
    blendMode: BlendMode = DrawScope.DefaultBlendMode,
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
        // Nothing on this one, or evicted and recycled
        if (bitmap.isRecycled || bitmap.width <= 1 || bitmap.height <= 1) return
        val sourceWidth = bitmap.width shr levels
        val sourceHeight = bitmap.height shr levels
        if (sourceWidth <= 0 || sourceHeight <= 0) continue
        val srcX = ((tile.id.x - (id.x shl levels)) * sourceWidth).coerceIn(0, bitmap.width - sourceWidth)
        val srcY = ((tile.id.y - (id.y shl levels)) * sourceHeight).coerceIn(0, bitmap.height - sourceHeight)
        drawImage(
            image = bitmap.asImageBitmap(),
            srcOffset = IntOffset(x = srcX, y = srcY),
            srcSize = IntSize(sourceWidth, sourceHeight),
            dstOffset = IntOffset(left, top),
            dstSize = size,
            alpha = alpha,
            colorFilter = colorFilter,
            blendMode = blendMode,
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
 * Per second. Below that, the finger stopped before leaving the map.
 */
private val MinFlingSpeed = 120.dp
private val MaxFlingSpeed = 3200.dp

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
