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

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.CancellationException
import org.breezyweather.ui.compare.Hinge
import org.breezyweather.ui.compare.PaneLayout

/**
 * Null when there is no fold, or when the window is only on one side of it
 *
 * @param content position in the window of what may be crossed by the hinge
 */
@Composable
internal fun rememberHinge(content: Rect): Hinge? {
    val activity = LocalActivity.current ?: return null
    val fold by produceState<FoldingFeature?>(null, activity) {
        try {
            WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { info ->
                value = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Broken OEM window extension must never crash the screen
            value = null
        }
    }
    val bounds = fold?.bounds ?: return null
    if (content.isEmpty) return null
    val density = LocalDensity.current.density
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val isVertical = fold?.orientation == FoldingFeature.Orientation.VERTICAL
    val (start, end) = when {
        !isVertical -> bounds.top - content.top to bounds.bottom - content.top
        isRtl -> content.right - bounds.right to content.right - bounds.left
        else -> bounds.left - content.left to bounds.right - content.left
    }
    return Hinge(
        isVertical = isVertical,
        start = start / density,
        end = end / density,
        isHalfOpened = fold?.state == FoldingFeature.State.HALF_OPENED
    )
}

/**
 * Two independent panes, on each side of the hinge if there is one
 */
@Composable
internal fun TwoPanes(
    layout: PaneLayout,
    first: @Composable () -> Unit,
    second: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val firstSize = layout.firstSize.coerceAtLeast(0f).dp
    val gap = layout.gap.coerceAtLeast(0f).dp
    if (layout.kind == PaneLayout.Kind.TABLETOP) {
        Column(modifier = modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxWidth().height(firstSize)) { first() }
            Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(top = gap)) { second() }
        }
    } else {
        Row(modifier = modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxHeight().width(firstSize)) { first() }
            Box(modifier = Modifier.weight(1f).fillMaxHeight().padding(start = gap)) { second() }
        }
    }
}

/**
 * Sections above each other
 */
@Composable
internal fun PaneList(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        state = state,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.fillMaxSize(),
        content = content
    )
}
