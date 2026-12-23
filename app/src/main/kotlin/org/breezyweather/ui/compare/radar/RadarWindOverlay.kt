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

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import org.breezyweather.domain.radar.RadarCamera
import org.breezyweather.domain.radar.WindParticles
import org.breezyweather.domain.radar.WindStream
import org.breezyweather.domain.radar.WorldPoint

/**
 * Streaks going where the wind goes, all over the map. They are as fast and as long as the wind is strong.
 *
 * It’s the wind of the forecast for the location, not what is measured everywhere on the map: it tells where the rain
 * that is around is likely to go, nothing more.
 *
 * @param camera read when drawing, so that streaks follow the map when it’s moved
 */
@Composable
internal fun RadarWindOverlay(
    camera: () -> RadarCamera,
    viewport: RadarViewport,
    location: WorldPoint,
    stream: WindStream,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val particles = remember { WindParticles(MAX_PARTICLES) }
    val particle = remember { WindParticles.Particle() }
    // Only read when drawing: nothing is composed or laid out again for each image
    var time by remember { mutableDoubleStateOf(0.0) }
    var isAnimated by remember { mutableStateOf(true) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        // Animations are disabled in the settings of the device
        if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            isAnimated = false
            return@LaunchedEffect
        }
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var previous = withFrameNanos { it }
            while (true) {
                withFrameNanos { now ->
                    // No jump after the app was in the background
                    time += ((now - previous) / NANOS_IN_SECOND).coerceAtMost(MAX_STEP)
                    previous = now
                }
            }
        }
    }

    val color = if (isDark) Color.White else Color(0xFF14202B)
    // In a layer of its own, otherwise the whole map would be drawn again for each image
    Canvas(modifier = modifier.graphicsLayer()) {
        val pace = stream.pace.toFloat()
        val speed = (MinSpeed + (MaxSpeed - MinSpeed) * pace).toPx()
        val segment = (MinLength + (MaxLength - MinLength) * pace).toPx() / SegmentOpacities.size
        val strokeWidth = StrokeWidth.toPx()
        // Streaks appear and disappear outside the map
        val margin = MaxLength.toPx()
        val width = size.width + 2 * margin
        val height = size.height + 2 * margin
        val count = (size.width * size.height / (Spacing.toPx() * Spacing.toPx())).toInt()
            .coerceIn(MIN_PARTICLES, particles.count)
        val direction = Offset(stream.x.toFloat(), stream.y.toFloat())
        val side = Offset(-direction.y, direction.x)
        val (pinX, pinY) = camera().offsetOf(location, viewport.tileSize)
        val now = time

        for (index in 0 until count) {
            particles.locate(index, now, stream.x * speed / width, stream.y * speed / height, particle)
            val opacity = (particle.opacity * MAX_OPACITY).toFloat()
            if (opacity < MIN_OPACITY) continue
            var end = Offset(
                x = ((particle.x + pinX / width).mod(1.0) * width - margin).toFloat(),
                y = ((particle.y + pinY / height).mod(1.0) * height - margin).toFloat()
            )
            if (!isAnimated) {
                // Nothing moves, so it must be said otherwise
                val head = HeadSize.toPx()
                val headColor = color.copy(alpha = opacity)
                drawLine(headColor, end, end - direction * head + side * head, strokeWidth)
                drawLine(headColor, end, end - direction * head - side * head, strokeWidth)
            }
            // Brighter where it’s going
            SegmentOpacities.forEach {
                val start = end - direction * segment
                drawLine(color.copy(alpha = opacity * it), start, end, strokeWidth)
                end = start
            }
        }
    }
}

private const val NANOS_IN_SECOND = 1e9

/**
 * In seconds
 */
private const val MAX_STEP = 0.1
private const val MIN_PARTICLES = 16
private const val MAX_PARTICLES = 96
private const val MAX_OPACITY = 0.5
private const val MIN_OPACITY = 0.02f

/**
 * From the head to the tail
 */
private val SegmentOpacities = floatArrayOf(1f, 0.6f, 0.3f, 0.12f)

/**
 * Average distance between two streaks
 */
private val Spacing = 58.dp

/**
 * Per second
 */
private val MinSpeed = 14.dp
private val MaxSpeed = 120.dp
private val MinLength = 8.dp
private val MaxLength = 34.dp
private val StrokeWidth = 1.5.dp
private val HeadSize = 3.5.dp
