package io.github.brunoalumn.skysplit.ui.shell

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import kotlinx.coroutines.CancellationException

/**
 * Adaptive layout posture across phones, narrow cover screens, foldables (book & tabletop),
 * landscape handsets, and tablets.
 */
@Immutable
enum class LayoutPosture {
    /** Standard portrait phone or narrow cover screen. */
    COMPACT,

    /** Unfolded foldable, vertical-hinge book posture, or tablet -> two side-by-side panes. */
    WIDE_SPLIT,

    /** Half-open horizontal hinge -> top ambient display, bottom interactive controls. */
    TABLETOP,

    /** Short wide landscape handset or cover screen -> vertical floating side GlassRail. */
    COMPACT_LANDSCAPE,
}

@Immutable
data class FoldPostureState(
    val posture: LayoutPosture = LayoutPosture.COMPACT,
    val hingeBoundsDp: DpRect? = null,
    val splitRatio: Float = 0.5f,
    val isBookPosture: Boolean = false,
) {
    val isTabletop: Boolean get() = posture == LayoutPosture.TABLETOP
    val isWideSplit: Boolean get() = posture == LayoutPosture.WIDE_SPLIT
    val usesSideRail: Boolean get() = posture == LayoutPosture.COMPACT_LANDSCAPE
}

/**
 * OEM-safe foldable posture observer backed by Jetpack WindowManager [WindowInfoTracker].
 * Never crashes on devices without vendor window extensions or in preview/test hosts.
 */
@Composable
fun rememberFoldPosture(
    windowWidthDp: Dp,
    windowHeightDp: Dp,
    forceTabletop: Boolean = false,
): FoldPostureState {
    val context = LocalContext.current
    val density = LocalDensity.current
    val activity = remember(context) { context.findActivity() }
    var layoutInfo by remember { mutableStateOf<WindowLayoutInfo?>(null) }

    LaunchedEffect(activity) {
        if (activity == null) return@LaunchedEffect
        try {
            WindowInfoTracker.getOrCreate(activity)
                .windowLayoutInfo(activity)
                .collect { info -> layoutInfo = info }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // OEM-safe fallback when vendor WindowExtensions are absent or incompatible.
        }
    }

    return remember(layoutInfo, windowWidthDp, windowHeightDp, forceTabletop, density) {
        if (forceTabletop) {
            return@remember FoldPostureState(
                posture = LayoutPosture.TABLETOP,
                splitRatio = 0.48f,
            )
        }

        val foldingFeature = layoutInfo?.displayFeatures
            ?.filterIsInstance<FoldingFeature>()
            ?.firstOrNull()

        if (foldingFeature != null) {
            val bounds = foldingFeature.bounds
            val hingeDp = with(density) {
                DpRect(
                    left = bounds.left.toDp(),
                    top = bounds.top.toDp(),
                    right = bounds.right.toDp(),
                    bottom = bounds.bottom.toDp(),
                )
            }
            val isSeparatingOrHalfOpen =
                foldingFeature.state == FoldingFeature.State.HALF_OPENED || foldingFeature.isSeparating

            if (isSeparatingOrHalfOpen &&
                foldingFeature.orientation == FoldingFeature.Orientation.HORIZONTAL &&
                windowHeightDp >= 420.dp
            ) {
                val ratio = if (windowHeightDp > 0.dp) {
                    (hingeDp.top / windowHeightDp).coerceIn(0.32f, 0.68f)
                } else {
                    0.5f
                }
                return@remember FoldPostureState(
                    posture = LayoutPosture.TABLETOP,
                    hingeBoundsDp = hingeDp,
                    splitRatio = ratio,
                )
            }

            if (isSeparatingOrHalfOpen &&
                foldingFeature.orientation == FoldingFeature.Orientation.VERTICAL &&
                windowWidthDp >= 560.dp
            ) {
                val ratio = if (windowWidthDp > 0.dp) {
                    (hingeDp.left / windowWidthDp).coerceIn(0.35f, 0.65f)
                } else {
                    0.5f
                }
                return@remember FoldPostureState(
                    posture = LayoutPosture.WIDE_SPLIT,
                    hingeBoundsDp = hingeDp,
                    splitRatio = ratio,
                    isBookPosture = true,
                )
            }
        }

        when {
            windowWidthDp >= 720.dp && windowHeightDp >= 480.dp -> FoldPostureState(
                posture = LayoutPosture.WIDE_SPLIT,
                splitRatio = 0.48f,
            )
            windowWidthDp >= 500.dp && windowHeightDp < 480.dp -> FoldPostureState(
                posture = LayoutPosture.COMPACT_LANDSCAPE,
            )
            else -> FoldPostureState(posture = LayoutPosture.COMPACT)
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
