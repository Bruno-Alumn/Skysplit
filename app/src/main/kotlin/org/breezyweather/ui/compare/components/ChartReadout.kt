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

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.core.os.ConfigurationCompat
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareInsights
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.Consensus
import org.breezyweather.ui.compare.ChartMath
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.color
import org.breezyweather.ui.compare.messageId
import org.breezyweather.ui.compare.nameId
import org.breezyweather.ui.compare.rainColor
import org.breezyweather.ui.theme.compose.TABULAR_NUMBERS
import java.util.Locale
import kotlin.math.ceil

private const val NO_VALUE = "–"

/**
 * Font size from which texts no longer fit next to the consensus on phones
 */
private const val LARGE_FONT_SCALE = 1.3f

/**
 * Width below which stacking the headline above agreement details avoids cramped single-line truncation
 */
private val NarrowHeaderWidth = 340.dp

/**
 * What models say at the selected hour. It’s above the chart rather than next to the cursor, so that it’s never hidden
 * by the finger or by the hand. It always has the same height, as the chart must not move while it’s being touched.
 *
 * @param cursor index in the grid of the hour selected in the chart
 * @param defaultHour what is displayed when no hour is selected
 */
@Composable
internal fun ChartReadout(
    data: CompareData,
    metric: CompareMetric,
    bestModelId: String?,
    formatter: CompareFormatter,
    cursor: () -> Int?,
    defaultHour: Int,
    onShowModels: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hour = (cursor() ?: defaultHour).coerceIn(data.comparison.grid.indices)
    val consensus = data.comparison.consensus[hour]
    Column(modifier = modifier.fillMaxWidth()) {
        val headline = @Composable { Headline(data, consensus, metric, hour, formatter) }
        val details = @Composable { detailsModifier: Modifier ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = detailsModifier) {
                AgreementLine(consensus, metric, formatter)
                SecondaryLine(data, consensus, metric, formatter, isNow = hour == 0)
            }
        }
        val headerModifier = Modifier.padding(horizontal = 20.dp).semantics(mergeDescendants = true) {}
        val fontScale = LocalDensity.current.fontScale
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (fontScale >= LARGE_FONT_SCALE || maxWidth < NarrowHeaderWidth) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = headerModifier) {
                    headline()
                    details(Modifier)
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = headerModifier
                ) {
                    headline()
                    details(Modifier.weight(1f))
                }
            }
        }
        ModelValues(
            data = data,
            metric = metric,
            hour = hour,
            bestModelId = bestModelId,
            formatter = formatter,
            onClick = onShowModels,
            modifier = Modifier.padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 4.dp)
        )
    }
}

/**
 * When, and what most models say
 */
@Composable
private fun Headline(
    data: CompareData,
    consensus: Consensus,
    metric: CompareMetric,
    hour: Int,
    formatter: CompareFormatter,
) {
    val time = data.comparison.grid.timeAt(hour)
    // What is next to it doesn’t move with each digit
    Column(modifier = Modifier.widthIn(min = 112.dp)) {
        Text(
            text = if (hour == 0) {
                stringResource(R.string.compare_now)
            } else {
                stringResource(R.string.compare_day_and_time, formatter.weekday(time), formatter.time(time))
            },
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = TABULAR_NUMBERS),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        val value = consensus[metric]?.let { formatter.value(metric, it.median) }
        val minHeadlineFontSize = with(LocalDensity.current) { 36.dp.toSp() }
        val maxHeadlineFontSize = with(LocalDensity.current) { 78.dp.toSp() }.let { cap ->
            if (64.sp > cap) cap else 64.sp
        }
        Row {
            Text(
                text = value ?: NO_VALUE,
                style = MaterialTheme.typography.displayLarge.copy(
                    fontSize = maxHeadlineFontSize,
                    lineHeight = maxHeadlineFontSize * 1.06f
                ),
                fontWeight = FontWeight.Light,
                color = MaterialTheme.colorScheme.onSurface,
                autoSize = if (maxHeadlineFontSize > minHeadlineFontSize) {
                    TextAutoSize.StepBased(
                        minFontSize = minHeadlineFontSize,
                        maxFontSize = maxHeadlineFontSize,
                        stepSize = 2.sp
                    )
                } else {
                    null
                },
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.weight(1f, fill = false).alignByBaseline()
            )
            formatter.unitName(metric)?.takeIf { value != null }?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline().padding(start = 4.dp)
                )
            }
        }
    }
}

/**
 * How much models agree
 */
@Composable
private fun AgreementLine(consensus: Consensus, metric: CompareMetric, formatter: CompareFormatter) {
    val envelope = consensus[metric]?.takeIf { it.count >= 2 }
    // It’s about temperatures and rain
    val confidence = consensus.confidence.takeIf {
        metric == CompareMetric.TEMPERATURE || metric == CompareMetric.PRECIPITATION
    }
    ReadoutLine(
        text = listOfNotNull(
            envelope?.let { formatter.uncertainty(metric, it) },
            confidence?.let { stringResource(it.nameId) }
        ).joinToString(" · ").ifEmpty { NO_VALUE },
        marker = {
            ModelDot(color = confidence?.color ?: MaterialTheme.colorScheme.onSurfaceVariant)
        }
    )
}

/**
 * Rain, or gusts with the wind
 */
@Composable
private fun SecondaryLine(
    data: CompareData,
    consensus: Consensus,
    metric: CompareMetric,
    formatter: CompareFormatter,
    isNow: Boolean,
) {
    if (metric == CompareMetric.WIND) {
        ReadoutLine(
            text = stringResource(R.string.wind_gusts_short) + " " +
                (consensus.windGusts?.let { formatter.measure(CompareMetric.WIND, it.median) } ?: NO_VALUE),
            marker = { LineIcon(painterResource(R.drawable.ic_wind), MaterialTheme.colorScheme.onSurfaceVariant) }
        )
        return
    }
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.ROOT
    val outlook = remember(data) { CompareInsights.findRainOutlook(data.comparison, RAIN_OUTLOOK_HOURS) }
    val agreement = consensus.rainAgreement
    val text = when {
        // What is coming matters more than the current hour
        isNow && outlook != null -> rainOutlookText(outlook)
        agreement == null -> NO_VALUE
        agreement.rainyModels == 0 -> stringResource(R.string.compare_rain_timeline_model_dry)
            .replaceFirstChar { it.titlecase(locale) }
        else -> stringResource(R.string.compare_rain_possible, agreement.rainyModels, agreement.totalModels)
    }
    ReadoutLine(text = text, marker = { LineIcon(painterResource(R.drawable.ic_umbrella), rainColor) })
}

@Composable
private fun LineIcon(painter: Painter, tint: Color) {
    Icon(painter = painter, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
}

@Composable
private fun ReadoutLine(text: String, marker: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(end = 6.dp).size(14.dp)
        ) {
            marker()
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TABULAR_NUMBERS),
            color = MaterialTheme.colorScheme.onSurface,
            // Half of a foldable is narrower than most phones
            autoSize = TextAutoSize.StepBased(
                minFontSize = 11.sp,
                maxFontSize = MaterialTheme.typography.bodyMedium.fontSize,
                stepSize = 0.5.sp
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Value of each model, which is also the legend of the chart. Models can be chosen from there.
 */
@Composable
private fun ModelValues(
    data: CompareData,
    metric: CompareMetric,
    hour: Int,
    bestModelId: String?,
    formatter: CompareFormatter,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val models = data.models.filter { it.id in data.selectedIds }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.compare_models_details), onClick = onClick)
    ) {
        // The last one is the button
        val count = models.size + 1
        val fitting = (maxWidth / (MinValueWidth * fontScale)).toInt().coerceAtLeast(2)
        val rows = ceil(count.toFloat() / fitting).toInt()
        val columns = ceil(count.toFloat() / rows).toInt()
        Column {
            for (row in 0 until rows) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    for (index in row * columns until (row + 1) * columns) {
                        when {
                            index < models.size -> ModelValue(
                                data = data,
                                model = models[index],
                                isBest = models[index].id == bestModelId,
                                metric = metric,
                                hour = hour,
                                formatter = formatter,
                                modifier = Modifier.weight(1f)
                            )
                            index == models.size -> Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Glyphs.Adjust,
                                    contentDescription = stringResource(R.string.compare_models),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            else -> Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

private val MinValueWidth = 56.dp

@Composable
private fun ModelValue(
    data: CompareData,
    model: CompareModel,
    isBest: Boolean,
    metric: CompareMetric,
    hour: Int,
    formatter: CompareFormatter,
    modifier: Modifier = Modifier,
) {
    val status = data.statuses[model.id]
    val sample = data.comparison.samples[model.id]?.get(hour)
    val error = status?.error?.takeUnless { status.isLoading }?.let { stringResource(it.messageId) }
    val color = model.color
    val pulse = if (status?.isLoading == true) {
        rememberInfiniteTransition().animateFloat(
            initialValue = 1f,
            targetValue = 0.2f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 700), RepeatMode.Reverse)
        )
    } else {
        null
    }
    Column(
        modifier = modifier
            .semantics(mergeDescendants = true) { error?.let { stateDescription = it } }
            .padding(end = 8.dp)
            // Same color as its line in the chart. It pulses while the model is being updated.
            .drawBehind {
                drawRoundRect(
                    color = color,
                    size = Size(size.width, 2.5.dp.toPx()),
                    cornerRadius = CornerRadius(1.25.dp.toPx()),
                    alpha = pulse?.value ?: 1f
                )
            }
            .padding(top = 8.dp, bottom = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = sample?.get(metric)?.let { formatter.value(metric, it) } ?: NO_VALUE,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            val direction = sample?.windDirection
            if (metric == CompareMetric.WIND && direction != null) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_upward_alt),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(12.dp)
                        .graphicsLayer { rotationZ = ChartMath.windArrowRotation(direction) }
                )
            }
        }
        Text(
            // The most accurate one lately
            text = if (isBest) "★ ${model.shortName}" else model.shortName,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
