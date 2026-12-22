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

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.sources.compare.ModelStatus
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.ComparePreset
import org.breezyweather.ui.compare.CompareTab
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.iconId
import org.breezyweather.ui.compare.messageId
import org.breezyweather.ui.compare.shortNameId

@Composable
internal fun PresetChips(
    selected: ComparePreset?,
    onSelect: (ComparePreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = modifier
    ) {
        items(ComparePreset.entries, key = { it.name }) { preset ->
            FilterChip(
                selected = preset == selected,
                onClick = { onSelect(preset) },
                label = {
                    Text(
                        stringResource(
                            when (preset) {
                                ComparePreset.ALL_ROUND -> R.string.compare_preset_all_round
                                ComparePreset.WIND -> R.string.compare_preset_wind
                                ComparePreset.RAIN -> R.string.compare_preset_rain
                                ComparePreset.SKY -> R.string.compare_preset_sky
                            }
                        )
                    )
                },
                shape = CircleShape
            )
        }
    }
}

/**
 * They are also the legend of the chart
 */
@Composable
internal fun ModelChips(
    data: CompareData,
    bestModelId: String?,
    onToggle: (CompareModel) -> Unit,
    onShowDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LazyRow(
        state = listState,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = modifier.fadingEnd(listState)
    ) {
        items(data.models, key = { it.id }) { model ->
            ModelChip(
                model = model,
                isSelected = model.id in data.selectedIds,
                isBest = model.id == bestModelId,
                status = data.statuses[model.id],
                onClick = { onToggle(model) },
                onLongClick = onShowDetails
            )
        }
    }
}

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
        shape = RoundedCornerShape(16.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        content = content
    )
}

/**
 * Fades out what is cut at the end of a row, to tell that there is more
 */
private fun Modifier.fadingEnd(state: LazyListState): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        if (state.canScrollForward) {
            val width = 28.dp.toPx()
            val isLtr = layoutDirection == LayoutDirection.Ltr
            val left = if (isLtr) size.width - width else 0f
            val colors = listOf(Color.Black, Color.Transparent)
            drawRect(
                brush = Brush.horizontalGradient(if (isLtr) colors else colors.reversed(), left, left + width),
                topLeft = Offset(left, 0f),
                size = Size(width, size.height),
                blendMode = BlendMode.DstIn
            )
        }
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ModelChip(
    model: CompareModel,
    isSelected: Boolean,
    isBest: Boolean,
    status: ModelStatus?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val description = when {
        !isSelected -> null
        status?.isLoading == true -> stringResource(R.string.compare_loading)
        status?.error != null -> stringResource(status.error.messageId)
        else -> null
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .clip(CircleShape)
            .background(if (isSelected) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
            .border(
                BorderStroke(
                    1.dp,
                    if (isSelected) model.color.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant
                ),
                CircleShape
            )
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.compare_models_details),
                onLongClick = onLongClick,
                onClick = onClick
            )
            .semantics {
                role = Role.Checkbox
                selected = isSelected
                description?.let { stateDescription = it }
            }
            .heightIn(min = 36.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        StatusDot(model, isSelected, status)
        Text(
            text = model.shortName,
            style = MaterialTheme.typography.labelLarge,
            color = if (isSelected) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1
        )
        if (isBest) RankBadge(rank = 1)
        if (isSelected && status?.error != null && !status.isLoading) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun StatusDot(model: CompareModel, isSelected: Boolean, status: ModelStatus?) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(12.dp)) {
        when {
            isSelected && status?.isLoading == true -> CircularProgressIndicator(
                color = model.color,
                strokeWidth = 2.dp,
                modifier = Modifier.size(12.dp)
            )
            isSelected -> ModelDot(color = model.color, size = 10.dp)
            else -> Box(
                modifier = Modifier
                    .size(10.dp)
                    .border(1.5.dp, model.color, CircleShape)
            )
        }
    }
}

@Composable
internal fun TabSwitcher(
    tabs: List<CompareTab>,
    selected: CompareTab,
    onSelect: (CompareTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(4.dp)
            .selectableGroup()
    ) {
        tabs.forEach { tab ->
            val isSelected = tab == selected
            val background by animateColorAsState(
                if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
            )
            Text(
                text = stringResource(
                    when (tab) {
                        CompareTab.MODELS -> R.string.compare_models
                        CompareTab.RADAR -> R.string.compare_radar
                        CompareTab.ACCURACY -> R.string.compare_accuracy
                    }
                ),
                style = MaterialTheme.typography.labelLarge,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(background)
                    .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(tab) })
                    .padding(vertical = 10.dp, horizontal = 4.dp)
            )
        }
    }
}

@Composable
internal fun MetricSwitcher(
    selected: CompareMetric,
    onSelect: (CompareMetric) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(4.dp)
            .selectableGroup()
    ) {
        CompareMetric.entries.forEach { metric ->
            val isSelected = metric == selected
            val color = if (isSelected) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(metric) })
                    .padding(vertical = 8.dp, horizontal = 2.dp)
            ) {
                Icon(
                    painter = painterResource(metric.iconId),
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(metric.shortNameId),
                    style = MaterialTheme.typography.labelSmall,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun StepSwitcher(
    stepHours: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(3.dp)
            .selectableGroup()
    ) {
        listOf(1, 3).forEach { step ->
            val isSelected = step == stepHours
            Text(
                text = stringResource(R.string.compare_step_hours, step),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(step) })
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }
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
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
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
                        .clickable(role = Role.Switch) { onToggle(model) }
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
                    Switch(checked = isSelected, onCheckedChange = null)
                }
            }
        }
    }
}

@Composable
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
