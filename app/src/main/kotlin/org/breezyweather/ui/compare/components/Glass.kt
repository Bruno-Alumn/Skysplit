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

package org.breezyweather.ui.compare.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.isRenderEffectSupported
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.launch
import org.breezyweather.ui.compare.isDarkTheme
import kotlin.math.roundToInt

/**
 * Surface of what floats above the content
 *
 * @param backdrop what is behind, or null if there is nothing to see through
 */
@Immutable
internal class GlassStyle(
    val fill: Color,
    val edge: Color,
    val backdrop: Backdrop?,
)

@Composable
internal fun rememberGlass(backdrop: Backdrop?): GlassStyle {
    val isDark = isDarkTheme
    val paper = MaterialTheme.colorScheme.surface
    return remember(isDark, paper, backdrop) {
        // Before Android 12, what is behind can’t be blurred: texts would be mixed up
        val isBlurred = backdrop != null && isRenderEffectSupported()
        if (isDark) {
            GlassStyle(
                fill = Color(0xFF0B0D10).copy(alpha = if (isBlurred) 0.62f else 0.92f),
                edge = Color.White.copy(alpha = 0.14f),
                backdrop = backdrop.takeIf { isBlurred }
            )
        } else {
            GlassStyle(
                fill = paper.copy(alpha = if (isBlurred) 0.7f else 0.94f),
                edge = Color.Black.copy(alpha = 0.08f),
                backdrop = backdrop.takeIf { isBlurred }
            )
        }
    }
}

/**
 * @param shape must have round corners
 */
internal fun Modifier.glass(style: GlassStyle, shape: Shape): Modifier {
    if (style.backdrop == null) return clip(shape).background(style.fill).border(0.75.dp, style.edge, shape)
    return drawBackdrop(
        backdrop = style.backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            blur(12.dp.toPx())
            lens(refractionHeight = 14.dp.toPx(), refractionAmount = 22.dp.toPx())
        },
        shadow = { Shadow(radius = 16.dp, color = Color.Black.copy(alpha = 0.08f)) },
        onDrawSurface = { drawRect(style.fill) }
    ).clip(shape)
}

/**
 * Tabs in a floating piece of glass. The selected one is under a lens, which can be dragged from one to another.
 *
 * @param backdrop what is behind the bar
 */
@Composable
internal fun <T> GlassTabs(
    items: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
) {
    val glass = rememberGlass(backdrop)
    val bar = rememberLayerBackdrop()
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val ink = MaterialTheme.colorScheme.onSurface
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val selectedIndex = items.indexOf(selected).coerceAtLeast(0)
    val lastIndex = items.lastIndex.toFloat()

    val position = remember { Animatable(selectedIndex.toFloat()) }
    val press = remember { Animatable(0f) }
    var isDragging by remember { mutableStateOf(false) }
    val nearest by remember(items) { derivedStateOf { position.value.roundToInt().coerceIn(items.indices) } }
    LaunchedEffect(selectedIndex, isDragging) {
        if (!isDragging) position.animateTo(selectedIndex.toFloat(), LensSpring)
    }

    BoxWithConstraints(
        modifier = modifier
            .height(BarHeight)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    scope.launch { press.animateTo(1f, spring(stiffness = Spring.StiffnessMedium)) }
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                    } while (event.changes.any { it.pressed })
                    scope.launch { press.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) }
                }
            }
    ) {
        val tabWidth = (maxWidth - BarPadding * 2) / items.size
        val tabWidthPx = with(LocalDensity.current) { tabWidth.toPx() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .draggable(
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta ->
                        val before = nearest
                        val target = position.value + (if (isRtl) -delta else delta) / tabWidthPx
                        scope.launch {
                            position.snapTo(target.coerceIn(0f, lastIndex))
                            if (nearest != before) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    },
                    onDragStarted = { isDragging = true },
                    onDragStopped = {
                        val target = nearest
                        onSelect(items[target])
                        // Doesn’t go back to the previous tab until the new one is known
                        position.animateTo(target.toFloat(), LensSpring)
                        isDragging = false
                    }
                )
        ) {
            // The lens magnifies the glass along with its words
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(bar)
                    .glass(glass, CircleShape)
                    .padding(BarPadding)
                    .selectableGroup()
            ) {
                items.forEachIndexed { index, item ->
                    Word(
                        text = label(item),
                        isSelected = index == if (isDragging) nearest else selectedIndex,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .selectable(
                                selected = index == selectedIndex,
                                interactionSource = null,
                                // The lens already moves to what is touched
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelect(item) }
                            )
                    )
                }
            }
            Box(
                modifier = Modifier
                    .padding(BarPadding)
                    .width(tabWidth)
                    .fillMaxHeight()
                    .graphicsLayer { translationX = position.value * tabWidthPx * if (isRtl) -1 else 1 }
                    .drawBackdrop(
                        backdrop = bar,
                        shape = { CircleShape },
                        effects = {
                            lens(
                                refractionHeight = 10.dp.toPx() * press.value,
                                refractionAmount = 14.dp.toPx() * press.value,
                                chromaticAberration = true
                            )
                        },
                        highlight = { Highlight.Default.copy(alpha = press.value.coerceIn(0f, 1f)) },
                        shadow = {
                            Shadow(
                                radius = 12.dp,
                                color = Color.Black.copy(alpha = 0.12f),
                                alpha = press.value.coerceIn(0f, 1f)
                            )
                        },
                        layerBlock = {
                            scaleX = 1f + 0.10f * press.value
                            scaleY = 1f + 0.18f * press.value
                        },
                        onDrawSurface = {
                            drawRect(ink.copy(alpha = (0.09f - 0.06f * press.value).coerceIn(0f, 1f)))
                        }
                    )
            )
        }
    }
}

private val BarHeight = 60.dp
private val BarPadding = 5.dp

/**
 * Barely goes too far, like something that floats
 */
private val LensSpring = spring<Float>(dampingRatio = 0.78f, stiffness = 420f)
