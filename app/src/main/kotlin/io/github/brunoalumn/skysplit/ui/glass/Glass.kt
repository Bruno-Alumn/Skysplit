package io.github.brunoalumn.skysplit.ui.glass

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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.ui.models.TabAccuracyGlyph
import io.github.brunoalumn.skysplit.ui.models.TabModelsGlyph
import io.github.brunoalumn.skysplit.ui.models.TabRadarGlyph
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.SkysplitColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Shared backdrop captured behind floating glass navigation and radar controls.
 */
val LocalGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** Android 12+ (API 31+): RenderEffect blur and vibrancy are supported. */
fun isGlassBlurSupported(): Boolean = isRenderEffectSupported()

/** Android 13+ (API 33+): AGSL RuntimeShader lens refraction and specular highlights are supported. */
fun isGlassLensSupported(): Boolean = isRuntimeShaderSupported()

/**
 * Allocates an offscreen layer backdrop only on API 31+ where RenderEffect blur is supported,
 * avoiding offscreen pass overhead on API 24–30 devices.
 */
@Composable
fun rememberOptionalGlassBackdrop(
    onDraw: ContentDrawScope.() -> Unit = { drawContent() },
): LayerBackdrop? = if (isGlassBlurSupported()) rememberLayerBackdrop(onDraw = onDraw) else null

fun Modifier.captureGlassBackdrop(backdrop: LayerBackdrop?): Modifier =
    if (backdrop != null) layerBackdrop(backdrop) else this

private fun glassFillColor(colors: SkysplitColors, isBlurred: Boolean, hasLens: Boolean): Color =
    if (colors.isDark) {
        Color(0xFF0C0E12).copy(
            alpha = when {
                hasLens -> 0.62f
                isBlurred -> 0.72f
                else -> 0.94f
            }
        )
    } else {
        colors.paper.copy(
            alpha = when {
                hasLens -> 0.72f
                isBlurred -> 0.80f
                else -> 0.96f
            }
        )
    }

private fun glassEdgeColor(colors: SkysplitColors, hasLens: Boolean): Color =
    if (colors.isDark) {
        Color.White.copy(alpha = if (hasLens) 0.14f else 0.16f)
    } else {
        Color.Black.copy(alpha = if (hasLens) 0.08f else 0.10f)
    }

private fun Modifier.glassSurfaceModifier(
    colors: SkysplitColors,
    shape: Shape,
    backdrop: Backdrop?,
    elevated: Boolean,
): Modifier {
    val isBlurred = backdrop != null && isGlassBlurSupported()
    val hasLens = isBlurred && isGlassLensSupported()
    val fill = glassFillColor(colors, isBlurred, hasLens)
    val edge = glassEdgeColor(colors, hasLens)

    return when {
        backdrop == null || !isBlurred -> {
            val base = if (elevated) {
                shadow(
                    elevation = 8.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.42f else 0.16f),
                    spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.42f else 0.16f),
                )
            } else {
                this
            }
            base.clip(shape).background(fill).border(0.75.dp, edge, shape)
        }

        !hasLens -> this
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(12.dp.toPx())
                },
                highlight = null,
                shadow = {
                    if (elevated) {
                        Shadow(radius = 16.dp, color = Color.Black.copy(alpha = 0.09f))
                    } else {
                        null
                    }
                },
                onDrawSurface = { drawRect(fill) },
            )
            .border(0.75.dp, edge, shape)
            .clip(shape)

        else -> this
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(12.dp.toPx())
                    lens(refractionHeight = 14.dp.toPx(), refractionAmount = 22.dp.toPx())
                },
                highlight = { Highlight.Default.copy(alpha = if (colors.isDark) 0.45f else 0.65f) },
                shadow = {
                    if (elevated) {
                        Shadow(radius = 16.dp, color = Color.Black.copy(alpha = 0.09f))
                    } else {
                        null
                    }
                },
                onDrawSurface = { drawRect(fill) },
            )
            .clip(shape)
    }
}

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
    Box(
        modifier = modifier.glassSurfaceModifier(colors, shape, backdrop, elevated),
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

private val BarPadding = 5.dp
private val BaseRailWidth = 62.dp
private val LensSpring = spring<Float>(dampingRatio = 0.78f, stiffness = 420f)
private val PressSpring = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 520f)

internal data class GlassNavBarContainerMetrics(
    val horizontalPaddingDp: Float,
    val maxWidthDp: Float,
)

internal data class GlassNavBarMetrics(
    val barHeightDp: Float,
    val barPaddingDp: Float,
    val tabHorizontalPaddingDp: Float,
    val useBoundedFontSize: Boolean,
    val boundedFontSizeSp: Float,
    val boundedLineHeightSp: Float,
    val useCompactFallbackStyle: Boolean,
)

/**
 * Resolves outer horizontal padding and max capsule width for [GlassNavBar].
 * Preserves exact 1.0x proportions while giving narrow phones and foldables extra horizontal
 * breathing room at >= 1.5x accessibility font scales.
 */
internal fun resolveGlassNavBarContainerMetrics(
    windowWidthDp: Float,
    fontScale: Float,
): GlassNavBarContainerMetrics {
    val safeWidth = windowWidthDp.coerceAtLeast(240f)
    val safeScale = fontScale.coerceAtLeast(1f)
    if (safeScale < 1.5f) {
        return GlassNavBarContainerMetrics(
            horizontalPaddingDp = if (safeWidth < 340f) 12f else 24f,
            maxWidthDp = 360f,
        )
    }
    return GlassNavBarContainerMetrics(
        horizontalPaddingDp = if (safeWidth < 380f) 8f else 12f,
        maxWidthDp = 420f,
    )
}

/**
 * Resolves height, padding, and bounded label typography for [GlassNavBar].
 * Keeps 1.0x–1.25x untouched and gently bounds the rendered label size at >= 1.25x–2.0x
 * proportionally to each tab's width so "Models", "Radar", and "Accuracy" never clip or crowd
 * the floating capsule on narrow phones while maintaining >= 48dp touch targets.
 */
internal fun resolveGlassNavBarMetrics(
    barWidthDp: Float,
    fontScale: Float,
    tabCount: Int = 3,
): GlassNavBarMetrics {
    val safeScale = fontScale.coerceAtLeast(1f)
    val safeTabs = tabCount.coerceAtLeast(1)
    val barPaddingDp = 5f
    val innerWidthDp = (barWidthDp - barPaddingDp * 2f).coerceAtLeast(1f)
    val tabWidthDp = innerWidthDp / safeTabs

    if (safeScale <= 1.25f) {
        val compact = tabWidthDp < 104f
        return GlassNavBarMetrics(
            barHeightDp = (58f * safeScale).coerceAtLeast(58f),
            barPaddingDp = barPaddingDp,
            tabHorizontalPaddingDp = if (compact) 4f else 6f,
            useBoundedFontSize = false,
            boundedFontSizeSp = 14f,
            boundedLineHeightSp = 20f,
            useCompactFallbackStyle = compact,
        )
    }

    val desiredEffectiveDp = 14f * safeScale
    val maxEffectiveForTabDp = ((tabWidthDp - 28f) / 4.85f).coerceIn(13.5f, 18.5f)
    val effectiveLabelDp = desiredEffectiveDp.coerceAtMost(maxEffectiveForTabDp)
    val boundedSp = effectiveLabelDp / safeScale
    val boundedLineHeightSp = (effectiveLabelDp * 1.25f) / safeScale
    val barHeightDp = (58f + (effectiveLabelDp - 14f).coerceAtLeast(0f) * 3.0f).coerceIn(58f, 74f)

    return GlassNavBarMetrics(
        barHeightDp = barHeightDp,
        barPaddingDp = barPaddingDp,
        tabHorizontalPaddingDp = 8f,
        useBoundedFontSize = true,
        boundedFontSizeSp = boundedSp,
        boundedLineHeightSp = boundedLineHeightSp,
        useCompactFallbackStyle = false,
    )
}

/**
 * Signature floating Liquid Glass 3-tab navigation bar (Models / Radar / Accuracy).
 * Supports both tapping and smoothly dragging the spring-animated refracting lens across tabs.
 *
 * Tiered API 24–37 rendering:
 * - API 33+: AGSL refracting lens + specular highlight magnifying the bar and labels cleanly.
 * - API 31–32: RenderEffect blur + crisp behind-text sliding pill (never doubled text).
 * - API 24–30: Frosted solid pill + hairline border + behind-text sliding pill, zero backdrop overhead.
 */
@Composable
fun GlassNavBar(
    selectedTab: SkysplitTab,
    onSelectTab: (SkysplitTab) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = LocalGlassBackdrop.current,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scope = rememberCoroutineScope()

    val tabs = SkysplitTab.entries
    val selectedIndex = tabs.indexOf(selectedTab).coerceAtLeast(0)
    val maxIndex = (tabs.size - 1).coerceAtLeast(1)

    val currentOnSelect by rememberUpdatedState(onSelectTab)
    val currentSelectedIndex by rememberUpdatedState(selectedIndex)
    val currentIsRtl by rememberUpdatedState(isRtl)

    val useLens = isGlassLensSupported()
    val barBackdrop = if (useLens) rememberLayerBackdrop() else null

    val position = remember { Animatable(selectedIndex.toFloat()) }
    val press = remember { Animatable(0f) }
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(selectedIndex) {
        if (!isDragging) {
            position.animateTo(selectedIndex.toFloat(), LensSpring)
        }
    }

    val nearestIndex by remember {
        derivedStateOf { position.value.roundToInt().coerceIn(0, maxIndex) }
    }

    LaunchedEffect(nearestIndex, isDragging) {
        if (isDragging) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    val edge = glassEdgeColor(colors, useLens)

    BoxWithConstraints(
        modifier = modifier,
    ) {
        val metrics = resolveGlassNavBarMetrics(
            barWidthDp = maxWidth.value,
            fontScale = density.fontScale,
            tabCount = tabs.size,
        )
        val barPadding = metrics.barPaddingDp.dp
        val innerWidth = (maxWidth - barPadding * 2).coerceAtLeast(1.dp)
        val tabWidth = innerWidth / tabs.size
        val tabWidthPx = with(density) { tabWidth.toPx() }
        val currentTabWidthPx by rememberUpdatedState(tabWidthPx)

        val dragState = rememberDraggableState { delta ->
            val widthPx = currentTabWidthPx
            if (widthPx > 0.5f) {
                val signedDelta = if (currentIsRtl) -delta else delta
                val target = (position.value + signedDelta / widthPx).coerceIn(0f, maxIndex.toFloat())
                scope.launch { position.snapTo(target) }
            }
        }

        val interactiveModifier = Modifier
            .fillMaxWidth()
            .height(metrics.barHeightDp.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    scope.launch { press.animateTo(1f, PressSpring) }
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                    } while (event.changes.any { it.pressed })
                    scope.launch { press.animateTo(0f, PressSpring) }
                }
            }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                onDragStarted = {
                    isDragging = true
                    scope.launch { press.animateTo(1f, PressSpring) }
                },
                onDragStopped = { velocity ->
                    isDragging = false
                    val widthPx = currentTabWidthPx
                    val projected = if (widthPx > 0.5f) {
                        val signedVel = if (currentIsRtl) -velocity else velocity
                        (position.value + signedVel / widthPx * 0.08f)
                            .roundToInt()
                            .coerceIn(0, maxIndex)
                    } else {
                        currentSelectedIndex
                    }
                    scope.launch {
                        press.animateTo(0f, PressSpring)
                        position.animateTo(projected.toFloat(), LensSpring)
                    }
                    if (projected != currentSelectedIndex) {
                        currentOnSelect(tabs[projected])
                    }
                },
            )

        Box(modifier = interactiveModifier) {
            val activeLabelIndex = if (isDragging) nearestIndex else selectedIndex

            val tabTextStyle = when {
                metrics.useBoundedFontSize -> MaterialTheme.typography.titleSmall.copy(
                    fontSize = metrics.boundedFontSizeSp.sp,
                    lineHeight = metrics.boundedLineHeightSp.sp,
                )
                metrics.useCompactFallbackStyle -> MaterialTheme.typography.labelMedium
                else -> MaterialTheme.typography.titleSmall
            }
            val tabHorizontalPad = metrics.tabHorizontalPaddingDp.dp

            val tabRow: @Composable (Modifier) -> Unit = { rowMod ->
                Row(
                    modifier = rowMod
                        .padding(barPadding)
                        .selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEachIndexed { index, tab ->
                        val isActive = index == activeLabelIndex
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .selectable(
                                    selected = index == selectedIndex,
                                    interactionSource = null,
                                    indication = null,
                                    role = Role.Tab,
                                    onClick = {
                                        if (index != currentSelectedIndex) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            currentOnSelect(tab)
                                        }
                                    },
                                )
                                .padding(horizontal = tabHorizontalPad),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = tab.label,
                                style = tabTextStyle.copy(
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (isActive) colors.ink else colors.softInk,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            val isPressingLens = useLens && barBackdrop != null && press.value > 0.01f

            // Outer glass surface carries the soft elevation shadow outside the inner clip.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .glassSurfaceModifier(colors, CircleShape, backdrop, elevated = true),
            )

            // Clip the active pill and AGSL refracting lens strictly inside the outer bar CircleShape
            // so no halo or lens edge can ever protrude past the bar rim.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape),
            ) {
                if (isPressingLens) {
                    tabRow(
                        Modifier
                            .fillMaxSize()
                            .layerBackdrop(barBackdrop),
                    )
                    Box(
                        modifier = Modifier
                            .padding(barPadding)
                            .width(tabWidth)
                            .fillMaxHeight()
                            .graphicsLayer {
                                val dir = if (isRtl) -1f else 1f
                                translationX = position.value * tabWidthPx * dir
                            }
                            .drawBackdrop(
                                backdrop = barBackdrop,
                                shape = { CircleShape },
                                effects = {
                                    lens(
                                        refractionHeight = 10.dp.toPx() * press.value,
                                        refractionAmount = 14.dp.toPx() * press.value,
                                        chromaticAberration = true,
                                    )
                                },
                                highlight = {
                                    Highlight.Default.copy(
                                        alpha = (0.72f * press.value).coerceIn(0f, 1f),
                                    )
                                },
                                shadow = {
                                    Shadow(
                                        radius = 10.dp,
                                        color = Color.Black.copy(alpha = 0.10f),
                                        alpha = press.value.coerceIn(0f, 1f),
                                    )
                                },
                                layerBlock = {
                                    scaleX = 1f + 0.04f * press.value
                                    scaleY = 1f + 0.06f * press.value
                                },
                                onDrawSurface = {
                                    val alpha = (0.09f - 0.05f * press.value).coerceIn(0.02f, 0.12f)
                                    drawRect(colors.ink.copy(alpha = alpha))
                                },
                            ),
                    )
                } else {
                    // Idle (press == 0f) and API 24–32: crisp behind-text sliding capsule with zero
                    // idle AGSL refraction/highlight ghost ring.
                    Box(
                        modifier = Modifier
                            .padding(barPadding)
                            .width(tabWidth)
                            .fillMaxHeight()
                            .graphicsLayer {
                                val dir = if (isRtl) -1f else 1f
                                translationX = position.value * tabWidthPx * dir
                                scaleX = 1f + 0.03f * press.value
                                scaleY = 1f + 0.04f * press.value
                            }
                            .clip(CircleShape)
                            .background(
                                colors.ink.copy(
                                    alpha = ((if (colors.isDark) 0.14f else 0.085f) + 0.04f * press.value)
                                        .coerceIn(0f, 0.22f),
                                ),
                            )
                            .border(
                                width = 0.75.dp,
                                color = edge.copy(alpha = (edge.alpha * (0.65f + 0.35f * press.value)).coerceIn(0f, 1f)),
                                shape = CircleShape,
                            ),
                    )
                    tabRow(Modifier.fillMaxSize())
                }
            }
        }
    }
}

/**
 * Compact vertical floating Liquid Glass navigation rail for landscape phones and narrow cover screens.
 * Supports tap and smooth vertical drag across tabs with >= 48dp touch targets.
 */
@Composable
fun GlassRail(
    selectedTab: SkysplitTab,
    onSelectTab: (SkysplitTab) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = LocalGlassBackdrop.current,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val tabs = SkysplitTab.entries
    val selectedIndex = tabs.indexOf(selectedTab).coerceAtLeast(0)
    val maxIndex = (tabs.size - 1).coerceAtLeast(1)

    val currentOnSelect by rememberUpdatedState(onSelectTab)
    val currentSelectedIndex by rememberUpdatedState(selectedIndex)

    val position = remember { Animatable(selectedIndex.toFloat()) }
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(selectedIndex) {
        if (!isDragging) {
            position.animateTo(selectedIndex.toFloat(), LensSpring)
        }
    }

    val nearestIndex by remember {
        derivedStateOf { position.value.roundToInt().coerceIn(0, maxIndex) }
    }

    LaunchedEffect(nearestIndex, isDragging) {
        if (isDragging) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    val railWidth = BaseRailWidth
    val itemHeight = 52.dp
    val railHeight = itemHeight * tabs.size + BarPadding * 2
    val itemHeightPx = with(density) { itemHeight.toPx() }
    val currentItemHeightPx by rememberUpdatedState(itemHeightPx)
    val edge = glassEdgeColor(colors, isGlassLensSupported())

    val dragState = rememberDraggableState { delta ->
        val hPx = currentItemHeightPx
        if (hPx > 0.5f) {
            val target = (position.value + delta / hPx).coerceIn(0f, maxIndex.toFloat())
            scope.launch { position.snapTo(target) }
        }
    }

    Box(
        modifier = modifier
            .width(railWidth)
            .height(railHeight)
            .draggable(
                state = dragState,
                orientation = Orientation.Vertical,
                onDragStarted = { isDragging = true },
                onDragStopped = { velocity ->
                    isDragging = false
                    val hPx = currentItemHeightPx
                    val projected = if (hPx > 0.5f) {
                        (position.value + velocity / hPx * 0.08f)
                            .roundToInt()
                            .coerceIn(0, maxIndex)
                    } else {
                        currentSelectedIndex
                    }
                    scope.launch { position.animateTo(projected.toFloat(), LensSpring) }
                    if (projected != currentSelectedIndex) {
                        currentOnSelect(tabs[projected])
                    }
                },
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .glassSurfaceModifier(colors, CircleShape, backdrop, elevated = true),
        )
        Box(
            modifier = Modifier
                .padding(BarPadding)
                .fillMaxWidth()
                .height(itemHeight)
                .graphicsLayer {
                    translationY = position.value * itemHeightPx
                }
                .clip(CircleShape)
                .background(colors.ink.copy(alpha = 0.11f))
                .border(0.75.dp, edge, CircleShape),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(BarPadding)
                .selectableGroup(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val activeIndex = if (isDragging) nearestIndex else selectedIndex
            tabs.forEachIndexed { index, tab ->
                val isActive = index == activeIndex
                val tint = if (isActive) colors.ink else colors.softInk
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .clip(CircleShape)
                        .semantics { contentDescription = tab.label }
                        .selectable(
                            selected = index == selectedIndex,
                            interactionSource = null,
                            indication = null,
                            role = Role.Tab,
                            onClick = {
                                if (index != currentSelectedIndex) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentOnSelect(tab)
                                }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    when (tab) {
                        SkysplitTab.MODELS -> TabModelsGlyph(color = tint, size = 20.dp)
                        SkysplitTab.RADAR -> TabRadarGlyph(color = tint, size = 20.dp)
                        SkysplitTab.ACCURACY -> TabAccuracyGlyph(color = tint, size = 20.dp)
                    }
                }
            }
        }
    }
}
