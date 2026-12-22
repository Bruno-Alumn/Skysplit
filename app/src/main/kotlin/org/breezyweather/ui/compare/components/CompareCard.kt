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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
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
import org.breezyweather.domain.compare.Envelope
import org.breezyweather.domain.compare.toPrimaryForecast
import org.breezyweather.sources.compare.CompareRepository
import org.breezyweather.sources.compare.ModelStatus
import org.breezyweather.ui.compare.ChartMath
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.compareCoordinates
import org.breezyweather.ui.compare.getCompareModels
import org.breezyweather.ui.compare.getCompareNow
import org.breezyweather.ui.compare.messageId
import org.breezyweather.ui.compare.rainColor
import org.breezyweather.ui.theme.compose.TABULAR_NUMBERS
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val ContentMinHeight = 250.dp

/**
 * When the trend is beside models, rather than above them
 */
private val WideContentMinHeight = 168.dp

/**
 * Width from which the trend and models are side by side, such as on tablets and unfolded foldables
 */
private val WideCardMinWidth = 600.dp
private val SparklineHeight = 92.dp
private val RangeBarHeight = 30.dp

/**
 * Hours displayed by the trend, after the current one
 */
private const val SPARKLINE_HOURS = 24

/**
 * Smallest range of temperatures to display, in °C. Small differences must not look like large ones.
 */
private const val MIN_TEMPERATURE_RANGE = 4.0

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
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isWide = maxWidth >= WideCardMinWidth
            // Same height whatever the state is, so that cards below don’t move
            Box(modifier = Modifier.heightIn(min = if (isWide) WideContentMinHeight else ContentMinHeight)) {
                when {
                    !data.isEmpty -> CardConsensus(data, formatter, isWide)
                    data.isLoading || data.isWaitingForRequest -> CardPlaceholder()
                    else -> CardError(data)
                }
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

/**
 * @param isWide whether there is room for the trend and models side by side
 */
@Composable
private fun CardConsensus(data: CompareData, formatter: CompareFormatter, isWide: Boolean) {
    val now = data.comparison.consensus.first()
    val rainOutlook = remember(data) { CompareInsights.findRainOutlook(data.comparison, RAIN_OUTLOOK_HOURS) }
    Column {
        ConsensusHeadline(
            now = now,
            rainOutlook = rainOutlook,
            formatter = formatter,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
        )
        if (isWide) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                ConsensusSparkline(data, formatter, modifier = Modifier.weight(1.1f).padding(start = 20.dp))
                CurrentModels(data, formatter, modifier = Modifier.weight(1f))
            }
        } else {
            ConsensusSparkline(data, formatter, modifier = Modifier.padding(horizontal = 20.dp))
            CurrentModels(data, formatter, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
        }
    }
}

/**
 * Temperatures of the next hours, to see at a glance where they go and when models stop agreeing
 */
private class Sparkline(
    val times: List<Long>,
    val series: List<List<Double?>>,
    /**
     * Range between models, when there are at least two of them
     */
    val envelopes: List<Envelope?>,
    val medians: List<Double?>,
    val nights: List<Boolean>,
    val rain: List<ChartPoints.RainBar?>,
    /**
     * Bounds of the vertical axis
     */
    val low: Double,
    val high: Double,
) {
    /**
     * Hours at which the median is the highest and the lowest. The lowest one is null when it would be the same.
     */
    val highIndex: Int = medians.indices.filter { medians[it] != null }.maxBy { medians[it]!! }
    val lowIndex: Int? = medians.indices.filter { medians[it] != null }.minBy { medians[it]!! }
        .takeIf { medians[it] != medians[highIndex] }

    /**
     * Highest or lowest model at the given hour, to write above or below all lines
     */
    fun extremeAt(index: Int, isHighest: Boolean): Double? {
        val values = series.mapNotNull { it[index] }
        return if (isHighest) values.maxOrNull() else values.minOrNull()
    }

    companion object {
        /**
         * @return null if there is nothing to draw a line with
         */
        fun create(data: CompareData): Sparkline? {
            val hours = 0..min(SPARKLINE_HOURS, data.comparison.grid.size - 1)
            val consensus = hours.map { data.comparison.consensus[it] }
            val medians = consensus.map { it[CompareMetric.TEMPERATURE]?.median }
            if (medians.count { it != null } < 2) return null
            val series = data.displayedModels.map { model ->
                val samples = data.comparison.samples.getValue(model.id)
                hours.map { samples[it]?.temperature }
            }
            val values = series.flatten().filterNotNull()
            val range = max(values.max() - values.min(), MIN_TEMPERATURE_RANGE)
            val low = (values.min() + values.max() - range) / 2
            return Sparkline(
                times = hours.map { data.comparison.grid.timeAt(it) },
                series = series,
                envelopes = consensus.map { hour -> hour[CompareMetric.TEMPERATURE]?.takeIf { it.count >= 2 } },
                medians = medians,
                nights = hours.map { !data.daylight[it] },
                rain = ChartPoints.getRain(consensus.map { it[CompareMetric.PRECIPITATION] }),
                low = low,
                high = low + range
            )
        }
    }
}

/**
 * One thin line by model, the range between them, their median, and rain at the bottom. Their highest and lowest
 * points have their values, and what is around is as discreet as possible.
 */
@Composable
private fun ConsensusSparkline(
    data: CompareData,
    formatter: CompareFormatter,
    modifier: Modifier = Modifier,
) {
    val sparkline = remember(data) { Sparkline.create(data) }
    if (sparkline == null) {
        // Keeps the place, as models are not all available at the same time
        Spacer(modifier = modifier.height(SparklineHeight))
        return
    }
    val textMeasurer = rememberTextMeasurer()
    val seriesColors = data.displayedModels.map { it.color }
    val medianColor = MaterialTheme.colorScheme.onSurface
    val hairlineColor = MaterialTheme.colorScheme.outlineVariant
    val rain = rainColor
    val hourStyle = MaterialTheme.typography.labelSmall.copy(
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontFeatureSettings = TABULAR_NUMBERS
    )
    val valueStyle = hourStyle.copy(color = medianColor, fontWeight = FontWeight.SemiBold)

    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(SparklineHeight)
            .drawWithCache {
                // Values are above the highest point, and below the lowest one, where rain is
                val top = 19.dp.toPx()
                val bottom = size.height - 36.dp.toPx()
                val baseline = size.height - 17.dp.toPx()
                val step = size.width / (sparkline.times.size - 1)
                val x = { index: Int -> index * step }
                val y = { value: Double ->
                    bottom - ((value - sparkline.low) / (sparkline.high - sparkline.low) * (bottom - top)).toFloat()
                }

                val lines = sparkline.series.map { linePath(it, x, y) }
                val median = linePath(sparkline.medians, x, y)
                val band = bandPath(sparkline.envelopes, x, y)
                val rainHeight = baseline - bottom
                val consensusRain = barsPath(sparkline.rain.map { it?.consensus }, x, baseline, rainHeight, this)
                val highestRain = barsPath(sparkline.rain.map { it?.highest }, x, baseline, rainHeight, this)
                val lineStroke = Stroke(1.25.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val medianStroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)

                val hours = sparkline.times.map { textMeasurer.measure(formatter.hour(it), hourStyle) }
                val interval = ChartMath.labelInterval(step, hours.maxOf { it.size.width }.toFloat(), 22.dp.toPx())
                val highest = sparkline.medians[sparkline.highIndex]!!
                val highLabel = textMeasurer.measure(formatter.value(CompareMetric.TEMPERATURE, highest), valueStyle)
                val lowest = sparkline.lowIndex?.let { sparkline.medians[it] }
                val lowLabel = lowest?.let {
                    textMeasurer.measure(formatter.value(CompareMetric.TEMPERATURE, it), valueStyle)
                }
                val highPoint = Offset(x(sparkline.highIndex), y(highest))
                val lowPoint = sparkline.lowIndex?.let { index -> lowest?.let { Offset(x(index), y(it)) } }
                val highLabelBottom = y(sparkline.extremeAt(sparkline.highIndex, isHighest = true) ?: highest)
                val lowLabelLeft = if (lowPoint != null && lowLabel != null) {
                    (lowPoint.x - lowLabel.size.width / 2).coerceIn(0f, size.width - lowLabel.size.width)
                } else {
                    0f
                }
                val lowLabelTop = sparkline.lowIndex?.let { index ->
                    if (lowLabel == null) return@let null
                    val below = y(sparkline.extremeAt(index, isHighest = false) ?: sparkline.low) + 2.dp.toPx()
                    val above = y(sparkline.extremeAt(index, isHighest = true) ?: sparkline.high) - 3.dp.toPx() -
                        lowLabel.size.height
                    val rainTop = sparkline.rain.indices
                        .filter { x(it + 1) > lowLabelLeft && x(it) < lowLabelLeft + lowLabel.size.width }
                        .maxOfOrNull { sparkline.rain[it]?.highest ?: 0f }
                        ?.let { baseline - it * rainHeight }
                        ?: baseline
                    val isNextToHighest = abs(highPoint.x - x(index)) < lowLabel.size.width + highLabel.size.width
                    // Not on top of rain, where it would be hard to read
                    if (below + lowLabel.size.height > rainTop && above >= 0f && !isNextToHighest) above else below
                }

                onDrawBehind {
                    ChartMath.segments(sparkline.nights.map { isNight -> isNight.takeIf { it } }).forEach {
                        val left = x(it.first)
                        drawRect(
                            color = medianColor.copy(alpha = 0.04f),
                            topLeft = Offset(left, 0f),
                            size = Size(x(min(it.last + 1, sparkline.times.lastIndex)) - left, baseline)
                        )
                    }
                    drawPath(highestRain, rain.copy(alpha = 0.16f))
                    drawPath(consensusRain, rain.copy(alpha = 0.42f))
                    drawLine(hairlineColor, Offset(0f, baseline), Offset(size.width, baseline), 1.dp.toPx())
                    for (index in hours.indices step interval) {
                        val label = hours[index]
                        drawText(
                            textLayoutResult = label,
                            topLeft = Offset(
                                (x(index) - label.size.width / 2).coerceIn(0f, size.width - label.size.width),
                                baseline + 2.dp.toPx()
                            )
                        )
                    }

                    drawPath(band, medianColor.copy(alpha = 0.10f))
                    lines.forEachIndexed { index, path ->
                        drawPath(path, seriesColors[index].copy(alpha = 0.85f), style = lineStroke)
                    }
                    drawPath(median, medianColor, style = medianStroke)

                    drawCircle(medianColor, radius = 3.dp.toPx(), center = highPoint)
                    drawText(
                        textLayoutResult = highLabel,
                        topLeft = Offset(
                            (highPoint.x - highLabel.size.width / 2).coerceIn(0f, size.width - highLabel.size.width),
                            (highLabelBottom - 3.dp.toPx() - highLabel.size.height).coerceAtLeast(0f)
                        )
                    )
                    if (lowPoint != null && lowLabel != null && lowLabelTop != null) {
                        drawCircle(medianColor, radius = 3.dp.toPx(), center = lowPoint)
                        drawText(
                            textLayoutResult = lowLabel,
                            topLeft = Offset(
                                lowLabelLeft,
                                lowLabelTop
                            )
                        )
                    }
                }
            }
    )
}

/**
 * Current temperature of each model. They are all on the same axis, between the lowest and the highest one, to see
 * which ones agree and which ones stand out.
 */
@Composable
private fun CurrentModels(
    data: CompareData,
    formatter: CompareFormatter,
    modifier: Modifier = Modifier,
) {
    val envelope = data.comparison.consensus.first()[CompareMetric.TEMPERATURE] ?: return
    val temperatures = data.displayedModels.map { data.comparison.samples[it.id]?.first()?.temperature }
    Column(modifier = modifier) {
        // Nothing to compare with a single model
        if (envelope.count >= 2) {
            RangeBar(
                envelope = envelope,
                values = temperatures,
                colors = data.displayedModels.map { it.color },
                formatter = formatter,
                modifier = Modifier.padding(horizontal = 20.dp)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(top = 8.dp)
        ) {
            data.displayedModels.forEachIndexed { index, model ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) {}
                ) {
                    // Same as its line and its dot
                    Box(
                        modifier = Modifier
                            .padding(bottom = 3.dp)
                            .size(width = 14.dp, height = 3.dp)
                            .clip(CircleShape)
                            .background(model.color)
                    )
                    Text(
                        text = temperatures[index]?.let { formatter.value(CompareMetric.TEMPERATURE, it) } ?: "–",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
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
}

/**
 * One dot by model, from the lowest value to the highest one, with a pointer on their median. Models that forecast the
 * same value are stacked, so that how many of them agree is visible.
 *
 * @param values of models, in the same order as [colors]
 */
@Composable
private fun RangeBar(
    envelope: Envelope,
    values: List<Double?>,
    colors: List<Color>,
    formatter: CompareFormatter,
    modifier: Modifier = Modifier,
) {
    val trackColor = MaterialTheme.colorScheme.outlineVariant
    val spreadColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    val medianColor = MaterialTheme.colorScheme.onSurface
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        RangeBarLabel(formatter.value(CompareMetric.TEMPERATURE, envelope.min))
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(RangeBarHeight)
        ) {
            val radius = 3.5.dp.toPx()
            val pointerHeight = 5.dp.toPx()
            val pointerTop = size.height - pointerHeight
            // Dots are on the track and above, the pointer is below
            val trackY = pointerTop - 2.dp.toPx() - radius
            val position = { value: Double ->
                val fraction = ChartMath.rangeFraction(value, envelope.min, envelope.max, MIN_TEMPERATURE_RANGE)
                radius + fraction * (size.width - 2 * radius)
            }

            drawLine(trackColor, Offset(0f, trackY), Offset(size.width, trackY), strokeWidth = 1.dp.toPx())
            drawLine(
                color = spreadColor,
                start = Offset(position(envelope.min), trackY),
                end = Offset(position(envelope.max), trackY),
                strokeWidth = 2 * radius + 4.dp.toPx(),
                cap = StrokeCap.Round
            )

            val medianX = position(envelope.median)
            drawPath(
                path = Path().apply {
                    moveTo(medianX, pointerTop)
                    lineTo(medianX + pointerHeight * 0.8f, size.height)
                    lineTo(medianX - pointerHeight * 0.8f, size.height)
                    close()
                },
                color = medianColor
            )

            val available = values.indices.filter { values[it] != null }
            val positions = available.map { position(values[it]!!) }
            val levels = ChartMath.stackLevels(positions, minGap = 2 * radius + 1.dp.toPx(), maxLevel = 2)
            available.forEachIndexed { index, valueIndex ->
                drawCircle(
                    color = colors[valueIndex],
                    radius = radius,
                    center = Offset(positions[index], trackY - levels[index] * (2 * radius + 1.dp.toPx()))
                )
            }
        }
        RangeBarLabel(formatter.value(CompareMetric.TEMPERATURE, envelope.max))
    }
}

@Composable
private fun RangeBarLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier.padding(bottom = 1.dp)
    )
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
