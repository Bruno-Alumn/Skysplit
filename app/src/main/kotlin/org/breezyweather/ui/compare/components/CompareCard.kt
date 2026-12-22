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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import breezyweather.domain.location.model.Location
import kotlinx.coroutines.launch
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareInsights
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.CompareSelection
import org.breezyweather.domain.compare.toPrimaryForecast
import org.breezyweather.sources.compare.CompareRepository
import org.breezyweather.sources.compare.ModelStatus
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.compareCoordinates
import org.breezyweather.ui.compare.getCompareModels
import org.breezyweather.ui.compare.getCompareNow
import org.breezyweather.ui.compare.messageId
import kotlin.math.max

private val ContentMinHeight = 148.dp

/**
 * Current consensus, for the main screen. What is in memory is displayed from the first frame.
 */
@Composable
internal fun ModelConsensusCard(
    location: Location,
    formatter: CompareFormatter,
    primaryName: String?,
    repository: CompareRepository,
    selection: CompareSelection,
    modifier: Modifier = Modifier,
) {
    val coordinates = remember(location) { location.compareCoordinates }
    val models = remember(location, primaryName) { location.getCompareModels(primaryName) }
    val statuses by remember(coordinates) { repository.getStatuses(coordinates) }.collectAsStateWithLifecycle()
    val selectedIds by selection.modelIds.collectAsStateWithLifecycle()

    val scope = rememberCoroutineScope()
    var now by remember { mutableLongStateOf(getCompareNow()) }

    // Weather is updated with the rest of the app: it’s a good time to check if models need to be updated as well.
    // When coming back to the app, weather may still be valid, but models may not, and the hour may have changed.
    LifecycleResumeEffect(coordinates, selectedIds, location.weather?.base?.refreshTime) {
        now = getCompareNow()
        val job = scope.launch {
            repository.refresh(coordinates, models.filter { !it.isPrimary && it.id in selectedIds }.map { it.id })
        }
        onPauseOrDispose { job.cancel() }
    }

    val primaryStatus = remember(location) {
        location.weather?.toPrimaryForecast(location.forecastSource)?.let {
            mapOf(CompareModel.PRIMARY_ID to ModelStatus(forecast = it))
        }
    }
    val data = remember(location, models, statuses, selectedIds, now) {
        CompareData.create(
            location = location,
            models = models,
            selectedIds = selectedIds,
            statuses = statuses + primaryStatus.orEmpty(),
            now = now,
            daysAfterToday = 1
        )
    }
    ModelConsensusCardContent(data, formatter, modifier)
}

@Composable
internal fun ModelConsensusCardContent(
    data: CompareData,
    formatter: CompareFormatter,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(vertical = 20.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 20.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_compare),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.compare_card_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
        }
        // Same height whatever the state is, so that cards below don’t move
        Box(modifier = Modifier.heightIn(min = ContentMinHeight)) {
            when {
                !data.isEmpty -> CardConsensus(data, formatter)
                data.isLoading || data.isWaitingForRequest -> CardPlaceholder()
                else -> CardError(data)
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 20.dp, end = 12.dp)
        ) {
            Text(
                text = stringResource(R.string.compare_card_action),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun CardConsensus(data: CompareData, formatter: CompareFormatter) {
    val now = data.comparison.consensus.first()
    val rainOutlook = remember(data) { CompareInsights.findRainOutlook(data.comparison, RAIN_OUTLOOK_HOURS) }
    Column {
        ConsensusHeadline(
            now = now,
            rainOutlook = rainOutlook,
            formatter = formatter,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
        )
        ModelColumns(data, formatter)
    }
}

/**
 * Current temperature of each model, positioned between the lowest and the highest one
 */
@Composable
private fun ModelColumns(data: CompareData, formatter: CompareFormatter) {
    val envelope = data.comparison.consensus.first()[CompareMetric.TEMPERATURE] ?: return
    val trackColor = MaterialTheme.colorScheme.outlineVariant
    // Don’t make small differences look like large ones
    val range = max(envelope.spread, 4.0)
    val low = (envelope.min + envelope.max - range) / 2
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(top = 4.dp, bottom = 12.dp)
    ) {
        data.displayedModels.forEach { model ->
            val temperature = data.comparison.samples[model.id]?.first()?.temperature
            val color = model.color
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {}
            ) {
                Text(
                    text = temperature?.let { formatter.value(CompareMetric.TEMPERATURE, it) } ?: "–",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
                Canvas(
                    modifier = Modifier
                        .padding(vertical = 4.dp)
                        .size(width = 12.dp, height = 34.dp)
                ) {
                    val radius = 5.dp.toPx()
                    drawLine(
                        color = trackColor,
                        start = Offset(center.x, radius),
                        end = Offset(center.x, size.height - radius),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    temperature?.let {
                        val position = 1 - ((it - low) / range).toFloat()
                        drawCircle(
                            color = color,
                            radius = radius,
                            center = Offset(center.x, radius + position * (size.height - 2 * radius))
                        )
                    }
                }
                Text(
                    text = model.shortName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun CardPlaceholder() {
    val loading = stringResource(R.string.compare_loading)
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .semantics(mergeDescendants = true) { contentDescription = loading }
    ) {
        listOf(0.7f, 1f).forEach {
            Box(
                modifier = Modifier
                    .fillMaxWidth(it)
                    .height(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            )
        }
    }
}

@Composable
private fun CardError(data: CompareData) {
    val error = data.models.firstNotNullOfOrNull { model ->
        data.statuses[model.id]?.error.takeIf { model.id in data.selectedIds }
    }
    Text(
        text = stringResource(error?.messageId ?: R.string.compare_no_data),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
    )
}
