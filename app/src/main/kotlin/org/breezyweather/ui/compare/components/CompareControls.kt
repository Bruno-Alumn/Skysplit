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

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.sources.compare.ModelStatus
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.CompareTab
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.isDarkTheme
import org.breezyweather.ui.compare.messageId
import org.breezyweather.ui.compare.shortNameId

/**
 * Menu that can be told apart from the cards it is on top of, which are almost as dark
 */
@Composable
internal fun CompareMenu(
    isExpanded: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = isExpanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(14.dp),
        shadowElevation = 0.dp,
        containerColor = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        content = content
    )
}

@get:StringRes
private val CompareTab.nameId: Int
    get() = when (this) {
        CompareTab.MODELS -> R.string.compare_models
        CompareTab.RADAR -> R.string.compare_radar
        CompareTab.ACCURACY -> R.string.compare_accuracy
    }

/**
 * Words, with a short line which slides below the selected one
 *
 * @param style of all words. They are only told apart by their color, so that nothing moves.
 */
@Composable
internal fun <T> WordTabs(
    items: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.labelLarge,
    role: Role = Role.Tab,
) {
    val position by animateFloatAsState(
        targetValue = items.indexOf(selected).coerceAtLeast(0).toFloat(),
        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
    )
    val ink = MaterialTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                val item = size.width / items.size
                val width = 18.dp.toPx()
                val left = (position + 0.5f) * item - width / 2
                drawRoundRect(
                    color = ink,
                    topLeft = Offset(
                        if (layoutDirection == LayoutDirection.Rtl) size.width - left - width else left,
                        size.height - 6.dp.toPx()
                    ),
                    size = Size(width, 2.dp.toPx()),
                    cornerRadius = CornerRadius(1.dp.toPx())
                )
            }
            .selectableGroup()
    ) {
        items.forEach { item ->
            Word(
                text = label(item),
                isSelected = item == selected,
                style = style,
                autoSize = true,
                modifier = Modifier
                    .weight(1f)
                    .selectable(selected = item == selected, role = role, onClick = { onSelect(item) })
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 3.dp)
            )
        }
    }
}

@Composable
internal fun Word(
    text: String,
    isSelected: Boolean,
    style: TextStyle,
    modifier: Modifier = Modifier,
    autoSize: Boolean = false,
) {
    val color by animateColorAsState(
        if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    )
    val minFontSize = with(LocalDensity.current) { 10.dp.toSp() }
    val resolvedAutoSize = if (autoSize && style.fontSize > minFontSize) {
        TextAutoSize.StepBased(minFontSize = minFontSize, maxFontSize = style.fontSize, stepSize = 0.5.sp)
    } else {
        null
    }
    Box(contentAlignment = Alignment.Center, modifier = modifier) {
        Text(
            text = text,
            style = style,
            fontWeight = FontWeight.Medium,
            color = color,
            autoSize = resolvedAutoSize,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * At the bottom, where thumbs are
 *
 * @param backdrop content of the screen, which goes below the bar, or null on API 24–30
 * @param isFaded hides texts little by little as they get to the bottom
 */
@Composable
internal fun BottomTabs(
    tabs: List<CompareTab>,
    selected: CompareTab,
    onSelect: (CompareTab) -> Unit,
    backdrop: Backdrop?,
    isFaded: Boolean,
    modifier: Modifier = Modifier,
) {
    val paper = MaterialTheme.colorScheme.surface
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                if (isFaded) drawRect(Brush.verticalGradient(listOf(paper.copy(alpha = 0f), paper)))
            }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp)
    ) {
        GlassTabs(
            items = tabs,
            selected = selected,
            label = { stringResource(it.nameId) },
            onSelect = onSelect,
            backdrop = backdrop,
            modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth()
        )
    }
}

/**
 * On the side when the window is short, to leave its height to the content
 */
@Composable
internal fun SideTabs(
    tabs: List<CompareTab>,
    selected: CompareTab,
    onSelect: (CompareTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
    Column(
        modifier = modifier
            .width(92.dp * fontScale)
            .verticalScroll(rememberScrollState())
            .selectableGroup()
    ) {
        tabs.forEach { tab ->
            val isSelected = tab == selected
            val mark by animateFloatAsState(if (isSelected) 1f else 0f)
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(tab) })
                    .drawBehind {
                        val height = 18.dp.toPx() * mark
                        drawRect(
                            color = ink,
                            topLeft = Offset(mirrored(12.dp.toPx(), 2.dp.toPx()), (size.height - height) / 2),
                            size = Size(2.dp.toPx(), height)
                        )
                    }
                    .heightIn(min = 48.dp)
                    .padding(start = 22.dp, end = 8.dp)
            ) {
                Word(stringResource(tab.nameId), isSelected, MaterialTheme.typography.labelLarge, autoSize = true)
            }
        }
    }
}

@Composable
internal fun MetricSwitcher(
    selected: CompareMetric,
    onSelect: (CompareMetric) -> Unit,
    modifier: Modifier = Modifier,
) {
    WordTabs(
        items = CompareMetric.entries,
        selected = selected,
        label = { stringResource(it.shortNameId) },
        onSelect = onSelect,
        modifier = modifier
    )
}

@Composable
internal fun StepSwitcher(
    stepHours: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
    WordTabs(
        items = listOf(1, 3),
        selected = stepHours,
        label = { stringResource(R.string.compare_step_hours, it) },
        onSelect = onSelect,
        role = Role.RadioButton,
        modifier = modifier.width(112.dp * fontScale)
    )
}

/**
 * Part of a row which is clickable as a whole
 */
@Composable
internal fun InkSwitch(isChecked: Boolean, modifier: Modifier = Modifier) {
    val fraction by animateFloatAsState(if (isChecked) 1f else 0f, spring(stiffness = Spring.StiffnessMedium))
    val ink = MaterialTheme.colorScheme.onSurface
    val paper = MaterialTheme.colorScheme.surface
    val off = MaterialTheme.colorScheme.outline
    Canvas(modifier = modifier.size(width = 36.dp, height = 20.dp)) {
        val stroke = 1.5.dp.toPx()
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(
            color = lerp(off, ink, fraction),
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = radius,
            style = Stroke(stroke)
        )
        drawRoundRect(ink.copy(alpha = fraction), cornerRadius = radius)
        val knob = 6.dp.toPx()
        val x = size.height / 2 + (size.width - size.height) * fraction
        drawCircle(lerp(off, paper, fraction), knob, Offset(mirrored(x, 0f), size.height / 2))
    }
}

/**
 * Pulling the page draws a line at the top, which then goes back and forth until models are updated
 */
@Composable
internal fun RefreshLine(isRefreshing: Boolean, pulled: () -> Float, modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.onSurface
    val sweep = if (isRefreshing) {
        rememberInfiniteTransition().animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 900), RepeatMode.Reverse)
        )
    } else {
        null
    }
    Canvas(modifier = modifier.fillMaxWidth().height(2.dp)) {
        val width: Float
        val left: Float
        if (sweep != null) {
            width = size.width * 0.24f
            left = (size.width - width) * sweep.value
        } else {
            width = size.width * pulled().coerceIn(0f, 1f)
            left = (size.width - width) / 2
        }
        if (width > 0f) drawRect(ink, Offset(left, 0f), Size(width, size.height))
    }
}

/**
 * Resolution, update frequency and status of each model
 */
@Composable
internal fun ModelDetailsSheet(
    data: CompareData,
    formatter: CompareFormatter,
    onToggle: (CompareModel) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
        ),
        containerColor = if (isDarkTheme) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        }
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = stringResource(R.string.compare_models),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
            )
            data.models.forEach { model ->
                val isSelected = model.id in data.selectedIds
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = isSelected, role = Role.Switch, onValueChange = { onToggle(model) })
                        .padding(horizontal = 24.dp, vertical = 12.dp)
                ) {
                    ModelDot(color = model.color, size = 12.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = model.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = getDescription(model),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (isSelected) {
                            val status = data.statuses[model.id]
                            Text(
                                text = getStatus(status, formatter),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (status?.error != null && !status.isLoading) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                    // The whole row is clickable
                    InkSwitch(isChecked = isSelected)
                }
            }
        }
    }
}

@Composable
@ReadOnlyComposable
private fun getDescription(model: CompareModel): String {
    if (model.isPrimary) return stringResource(R.string.compare_model_primary)
    val details = listOfNotNull(
        model.resolutionInKm?.let { range ->
            fun format(value: Double) = if (value % 1 == 0.0) value.toInt().toString() else value.toString()
            stringResource(
                R.string.compare_model_resolution,
                if (range.start == range.endInclusive) {
                    format(range.start)
                } else {
                    "${format(range.start)}–${format(range.endInclusive)}"
                }
            )
        },
        model.updateInterval?.let { range ->
            pluralStringResource(
                R.plurals.compare_model_updates,
                range.last,
                if (range.first == range.last) range.last.toString() else "${range.first}–${range.last}"
            )
        },
        // Avoids thinking that these are two independent forecasts
        if (model == CompareModel.MET_NORWAY) stringResource(R.string.compare_model_met_norway) else null
    )
    return details.joinToString(" · ")
}

@Composable
@ReadOnlyComposable
private fun getStatus(status: ModelStatus?, formatter: CompareFormatter): String {
    val update = status?.forecast?.fetchedAt?.takeIf { it > 0 }?.let {
        stringResource(R.string.compare_updated_at, formatter.time(it))
    }
    return when {
        status == null || status.isLoading -> stringResource(R.string.compare_loading)
        status.error != null -> listOfNotNull(stringResource(status.error.messageId), update).joinToString(" · ")
        else -> update.orEmpty()
    }
}
