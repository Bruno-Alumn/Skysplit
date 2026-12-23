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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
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
import androidx.compose.runtime.rememberUpdatedState
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.isRenderEffectSupported
import com.kyant.backdrop.isRuntimeShaderSupported
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.launch
import org.breezyweather.ui.compare.isDarkTheme
import kotlin.math.roundToInt

/**
 * Android 12+ (API 31+): RenderEffect blur/vibrancy is supported.
 */
internal fun isGlassBlurSupported(): Boolean = isRenderEffectSupported()

/**
 * Android 13+ (API 33+): AGSL RuntimeShader lens refraction and shader highlights are supported.
 */
internal fun isGlassLensSupported(): Boolean = isRuntimeShaderSupported()

/**
 * Only allocates an offscreen layer backdrop on API 31+ where blur is supported; avoids wasted full-screen
 * offscreen rendering on API 24–30.
 */
@Composable
internal fun rememberOptionalLayerBackdrop(
    onDraw: ContentDrawScope.() -> Unit = { drawContent() },
): LayerBackdrop? = if (isGlassBlurSupported()) rememberLayerBackdrop(onDraw = onDraw) else null

internal fun Modifier.optionalLayerBackdrop(backdrop: LayerBackdrop?): Modifier {
    return if (backdrop != null) layerBackdrop(backdrop) else this
}

/**
 * Surface of what floats above the content
 *
 * @param backdrop what is behind, or null if there is nothing to see through
 * @param hasLens true on API 33+ where AGSL refraction and specular highlight shaders are available
 * @param elevated whether to draw a subtle drop shadow on API 24–30 flat fallback surfaces
 */
@Immutable
internal class GlassStyle(
    val fill: Color,
    val edge: Color,
    val backdrop: Backdrop?,
    val hasLens: Boolean = false,
    val elevated: Boolean = true,
)

@Composable
internal fun rememberGlass(backdrop: Backdrop?, elevated: Boolean = true): GlassStyle {
    val isDark = isDarkTheme
    val paper = MaterialTheme.colorScheme.surface
    return remember(isDark, paper, backdrop, elevated) {
        // Before Android 12 (API 31), what is behind can’t be blurred: texts would be mixed up
        val isBlurred = backdrop != null && isGlassBlurSupported()
        val hasLens = isBlurred && isGlassLensSupported()
        if (isDark) {
            GlassStyle(
                fill = Color(0xFF0B0D10).copy(
                    alpha = when {
                        hasLens -> 0.62f
                        isBlurred -> 0.68f
                        else -> 0.94f
                    }
                ),
                edge = Color.White.copy(alpha = if (hasLens) 0.14f else 0.16f),
                backdrop = backdrop.takeIf { isBlurred },
                hasLens = hasLens,
                elevated = elevated
            )
        } else {
            GlassStyle(
                fill = paper.copy(
                    alpha = when {
                        hasLens -> 0.70f
                        isBlurred -> 0.76f
                        else -> 0.96f
                    }
                ),
                edge = Color.Black.copy(alpha = if (hasLens) 0.08f else 0.10f),
                backdrop = backdrop.takeIf { isBlurred },
                hasLens = hasLens,
                elevated = elevated
            )
        }
    }
}

/**
 * @param shape must have round corners
 */
internal fun Modifier.glass(style: GlassStyle, shape: Shape): Modifier {
    val backdrop = style.backdrop
    if (backdrop == null) {
        val base = if (style.elevated) {
            shadow(
                elevation = 6.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.18f),
                spotColor = Color.Black.copy(alpha = 0.18f)
            )
        } else {
            this
        }
        return base.clip(shape).background(style.fill).border(0.75.dp, style.edge, shape)
    }
    if (!style.hasLens) {
        // API 31–32: RenderEffect blur + vibrancy without AGSL RuntimeShader lens; add crisp hairline edge
        return drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur(12.dp.toPx())
            },
            highlight = null,
            shadow = { Shadow(radius = 16.dp, color = Color.Black.copy(alpha = 0.08f)) },
            onDrawSurface = { drawRect(style.fill) }
        ).border(0.75.dp, style.edge, shape).clip(shape)
    }
    // API 33+: full liquid glass with AGSL refraction lens and specular rim highlight
    return drawBackdrop(
        backdrop = backdrop,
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
 * Tabs in a floating piece of glass. On API 33+, the selected one is under a liquid lens which can be dragged from one
 * to another. On API 24–32, a crisp sliding capsule sits behind the labels without doubling text.
 *
 * @param backdrop what is behind the bar, or null on API 24–30
 */
@Composable
internal fun <T> GlassTabs(
    items: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val glass = rememberGlass(backdrop)
    val useLens = isGlassLensSupported()
    val bar = if (useLens) rememberLayerBackdrop() else null
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val ink = MaterialTheme.colorScheme.onSurface
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val selectedIndex = items.indexOf(selected).coerceAtLeast(0)
    val lastIndex = items.lastIndex.coerceAtLeast(0).toFloat()
    val barHeight = BarHeight * density.fontScale.coerceIn(1f, 1.35f)

    val position = remember { Animatable(selectedIndex.toFloat()) }
    val press = remember { Animatable(0f) }
    var isDragging by remember { mutableStateOf(false) }
    val nearest by remember(items) { derivedStateOf { position.value.roundToInt().coerceIn(items.indices) } }
    LaunchedEffect(selectedIndex, isDragging) {
        if (!isDragging) position.animateTo(selectedIndex.toFloat(), LensSpring)
    }

    val currentItems by rememberUpdatedState(items)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentIsRtl by rememberUpdatedState(isRtl)
    val currentLastIndex by rememberUpdatedState(lastIndex)

    BoxWithConstraints(
        modifier = modifier
            .height(barHeight)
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
        val tabWidth = ((maxWidth - BarPadding * 2) / items.size).coerceAtLeast(0.dp)
        val tabWidthPx = with(density) { tabWidth.toPx() }
        val currentTabWidthPx by rememberUpdatedState(tabWidthPx)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .draggable(
                    orientation = Orientation.Horizontal,
                    enabled = items.size > 1,
                    state = rememberDraggableState { delta ->
                        val widthPx = currentTabWidthPx
                        if (widthPx <= 0f || currentItems.size <= 1) return@rememberDraggableState
                        val before = nearest
                        val target = position.value + (if (currentIsRtl) -delta else delta) / widthPx
                        scope.launch {
                            position.snapTo(target.coerceIn(0f, currentLastIndex))
                            if (nearest != before) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    },
                    onDragStarted = { isDragging = true },
                    onDragStopped = {
                        val target = nearest.coerceIn(currentItems.indices)
                        currentOnSelect(currentItems[target])
                        // Doesn’t go back to the previous tab until the new one is known
                        position.animateTo(target.toFloat(), LensSpring)
                        isDragging = false
                    }
                )
        ) {
            val tabRow: @Composable (Modifier) -> Unit = { rowModifier ->
                Row(
                    modifier = rowModifier
                        .padding(BarPadding)
                        .selectableGroup()
                ) {
                    items.forEachIndexed { index, item ->
                        Word(
                            text = label(item),
                            isSelected = index == if (isDragging) nearest else selectedIndex,
                            style = MaterialTheme.typography.titleSmall,
                            autoSize = true,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .selectable(
                                    selected = index == selectedIndex,
                                    interactionSource = null,
                                    // The indicator already moves to what is touched
                                    indication = null,
                                    role = Role.Tab,
                                    onClick = { onSelect(item) }
                                )
                                .padding(horizontal = 4.dp)
                        )
                    }
                }
            }
            if (useLens && bar != null) {
                // API 33+: the lens magnifies the glass along with its words
                tabRow(
                    Modifier
                        .fillMaxSize()
                        .layerBackdrop(bar)
                        .glass(glass, CircleShape)
                )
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
            } else {
                // API 24–32: draw the bar surface, then the sliding capsule behind the labels so text is never doubled
                Box(modifier = Modifier.fillMaxSize().glass(glass, CircleShape))
                Box(
                    modifier = Modifier
                        .padding(BarPadding)
                        .width(tabWidth)
                        .fillMaxHeight()
                        .graphicsLayer {
                            translationX = position.value * tabWidthPx * if (isRtl) -1 else 1
                            scaleX = 1f + 0.03f * press.value
                            scaleY = 1f + 0.04f * press.value
                        }
                        .clip(CircleShape)
                        .background(ink.copy(alpha = (0.09f + 0.05f * press.value).coerceIn(0f, 1f)))
                        .border(
                            width = 0.75.dp,
                            color = glass.edge.copy(alpha = (glass.edge.alpha * (0.6f + 0.4f * press.value)).coerceIn(0f, 1f)),
                            shape = CircleShape
                        )
                )
                tabRow(Modifier.fillMaxSize())
            }
        }
    }
}

private val BarHeight = 60.dp
private val BarPadding = 5.dp

/**
 * Barely goes too far, like something that floats
 */
private val LensSpring = spring<Float>(dampingRatio = 0.78f, stiffness = 420f)
