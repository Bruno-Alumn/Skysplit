package io.github.brunoalumn.skysplit.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.isRenderEffectSupported
import com.kyant.backdrop.isRuntimeShaderSupported
import com.kyant.backdrop.shadow.Shadow
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors

/**
 * Shared backdrop captured behind floating glass navigation and radar controls.
 */
val LocalGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }

fun isGlassBlurSupported(): Boolean = isRenderEffectSupported()

fun isGlassLensSupported(): Boolean = isRuntimeShaderSupported()

@Composable
fun rememberOptionalGlassBackdrop(
    onDraw: ContentDrawScope.() -> Unit = { drawContent() },
): LayerBackdrop? = if (isGlassBlurSupported()) rememberLayerBackdrop(onDraw = onDraw) else null

fun Modifier.captureGlassBackdrop(backdrop: LayerBackdrop?): Modifier =
    if (backdrop != null) layerBackdrop(backdrop) else this

/**
 * Floating translucent liquid-glass container with graceful API 24–30 and API 31–32 fallbacks.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    backdrop: Backdrop? = LocalGlassBackdrop.current,
    elevated: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val isBlurred = backdrop != null && isGlassBlurSupported()
    val hasLens = isBlurred && isGlassLensSupported()

    val fill = if (colors.isDark) {
        Color(0xFF0B0D10).copy(
            alpha = when {
                hasLens -> 0.62f
                isBlurred -> 0.68f
                else -> 0.94f
            }
        )
    } else {
        colors.paper.copy(
            alpha = when {
                hasLens -> 0.70f
                isBlurred -> 0.76f
                else -> 0.96f
            }
        )
    }
    val edge = if (colors.isDark) {
        Color.White.copy(alpha = if (hasLens) 0.14f else 0.16f)
    } else {
        Color.Black.copy(alpha = if (hasLens) 0.08f else 0.10f)
    }

    val surfaceModifier = when {
        backdrop == null || !isBlurred -> {
            val base = if (elevated) {
                Modifier.shadow(
                    elevation = 6.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = 0.18f),
                    spotColor = Color.Black.copy(alpha = 0.18f),
                )
            } else {
                Modifier
            }
            base.clip(shape).background(fill).border(0.75.dp, edge, shape)
        }

        !hasLens -> Modifier
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(12.dp.toPx())
                },
                highlight = null,
                shadow = { Shadow(radius = 16.dp, color = Color.Black.copy(alpha = 0.08f)) },
                onDrawSurface = { drawRect(fill) },
            )
            .border(0.75.dp, edge, shape)
            .clip(shape)

        else -> Modifier
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(12.dp.toPx())
                    lens(refractionHeight = 14.dp.toPx(), refractionAmount = 22.dp.toPx())
                },
                shadow = { Shadow(radius = 16.dp, color = Color.Black.copy(alpha = 0.08f)) },
                onDrawSurface = { drawRect(fill) },
            )
            .clip(shape)
    }

    Box(
        modifier = modifier.then(surfaceModifier),
        content = content,
    )
}

/**
 * Pill-shaped glass container for floating badges, buttons, and map controls.
 */
@Composable
fun GlassPill(
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = LocalGlassBackdrop.current,
    elevated: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    GlassSurface(
        modifier = modifier,
        shape = CircleShape,
        backdrop = backdrop,
        elevated = elevated,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/**
 * Floating 3-tab glass navigation bar (Models / Radar / Accuracy).
 */
@Composable
fun GlassNavBar(
    selectedTab: SkysplitTab,
    onSelectTab: (SkysplitTab) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = LocalGlassBackdrop.current,
) {
    val colors = LocalSkysplitColors.current
    GlassSurface(
        modifier = modifier.height(56.dp),
        shape = CircleShape,
        backdrop = backdrop,
    ) {
        Row(
            modifier = Modifier.padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SkysplitTab.entries.forEach { tab ->
                val isSelected = tab == selectedTab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) colors.ink.copy(alpha = 0.10f) else Color.Transparent)
                        .clickable { onSelectTab(tab) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isSelected) colors.ink else colors.softInk,
                    )
                }
            }
        }
    }
}
