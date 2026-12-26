package io.github.brunoalumn.skysplit.widget

import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.engine.convert
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import java.util.Locale

/** Interactive forecast window selectable directly on the home-screen sparkline widget. */
enum class WidgetHorizon(
    val hours: Int,
    val badgeLabel: String,
    val spokenLabel: String,
) {
    H12(hours = 12, badgeLabel = "12 h", spokenLabel = "12 hours"),
    H48(hours = 48, badgeLabel = "48 h", spokenLabel = "48 hours"),
    ;

    fun toggled(): WidgetHorizon = when (this) {
        H12 -> H48
        H48 -> H12
    }

    companion object {
        fun fromStored(value: String?): WidgetHorizon = when (value) {
            H48.name -> H48
            else -> H12
        }
    }
}

/** One hour on the widget sparkline, already converted to the user's displayed temperature unit. */
data class SparklineSample(
    val epochMillis: Long,
    val minTemp: Double,
    val medianTemp: Double,
    val maxTemp: Double,
    val rainMm: Double,
)

/** Per-model temperature curve (converted to the user's displayed temperature unit) for spread context. */
data class SparklineModelSeries(
    val model: WeatherModel,
    val values: List<Double?>,
)

/** Compact X-axis time tick positioned along `[0f, 1f]`. */
data class SparklineAxisTick(
    val fraction: Float,
    val label: String,
)

/**
 * Pure, JVM-testable data snapshot driving the 4×2 interactive consensus sparkline widget.
 */
data class SparklineWidgetModel(
    val base: WidgetDisplayModel,
    val horizon: WidgetHorizon,
    val samples: List<SparklineSample>,
    val modelSeries: List<SparklineModelSeries>,
    val minBound: Double,
    val maxBound: Double,
    val lowTempLabel: String?,
    val highTempLabel: String?,
    val peakRainMm: Double,
    val axisTicks: List<SparklineAxisTick>,
    val contentDescription: String,
) {
    val hasSparkline: Boolean
        get() = !base.isPlaceholder && samples.size >= 2 && minBound.isFinite() && maxBound.isFinite()
}

/**
 * Pure formatter turning cached [ComparisonData] into a [SparklineWidgetModel] with zero
 * Android framework dependencies.
 */
object SparklineWidgetFormatter {

    private const val MIN_TEMP_SPAN_C = 4.0

    fun format(
        city: City?,
        comparison: ComparisonData?,
        settings: AppSettings,
        horizon: WidgetHorizon = WidgetHorizon.H12,
        nowMillis: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault(),
        systemIs24Hour: Boolean? = null,
    ): SparklineWidgetModel {
        val base = ConsensusWidgetFormatter.format(
            city = city,
            comparison = comparison,
            settings = settings,
            nowMillis = nowMillis,
            locale = locale,
        )

        if (base.isPlaceholder || comparison == null || comparison.hourly.isEmpty()) {
            return SparklineWidgetModel(
                base = base,
                horizon = horizon,
                samples = emptyList(),
                modelSeries = emptyList(),
                minBound = 0.0,
                maxBound = 1.0,
                lowTempLabel = null,
                highTempLabel = null,
                peakRainMm = 0.0,
                axisTicks = emptyList(),
                contentDescription = base.contentDescription,
            )
        }

        val unit = settings.tempUnit
        val slice = comparison.hourly.take(horizon.hours)
        val validIndices = ArrayList<Int>(slice.size)
        val samples = ArrayList<SparklineSample>(slice.size)

        var rawMin = Double.POSITIVE_INFINITY
        var rawMax = Double.NEGATIVE_INFINITY
        var peakRainMm = 0.0
        var minMedianC = Double.POSITIVE_INFINITY
        var maxMedianC = Double.NEGATIVE_INFINITY

        for (i in slice.indices) {
            val hour = slice[i]
            val tempEnv = hour.temperatureC ?: continue
            if (!tempEnv.min.isFinite() || !tempEnv.median.isFinite() || !tempEnv.max.isFinite()) {
                continue
            }
            val minConverted = unit.convert(tempEnv.min)
            val medianConverted = unit.convert(tempEnv.median)
            val maxConverted = unit.convert(tempEnv.max)
            if (!minConverted.isFinite() || !medianConverted.isFinite() || !maxConverted.isFinite()) {
                continue
            }
            val rainMm = (hour.precipitationMm?.median?.takeIf { it.isFinite() } ?: 0.0).coerceAtLeast(0.0)

            validIndices.add(i)
            samples.add(
                SparklineSample(
                    epochMillis = hour.epochMillis,
                    minTemp = minConverted,
                    medianTemp = medianConverted,
                    maxTemp = maxConverted,
                    rainMm = rainMm,
                ),
            )
            if (minConverted < rawMin) rawMin = minConverted
            if (maxConverted > rawMax) rawMax = maxConverted
            if (tempEnv.median < minMedianC) minMedianC = tempEnv.median
            if (tempEnv.median > maxMedianC) maxMedianC = tempEnv.median
            if (rainMm > peakRainMm) peakRainMm = rainMm
        }

        if (samples.size < 2 || !rawMin.isFinite() || !rawMax.isFinite()) {
            return SparklineWidgetModel(
                base = base,
                horizon = horizon,
                samples = samples,
                modelSeries = emptyList(),
                minBound = 0.0,
                maxBound = 1.0,
                lowTempLabel = null,
                highTempLabel = null,
                peakRainMm = peakRainMm,
                axisTicks = emptyList(),
                contentDescription = base.contentDescription,
            )
        }

        val modelSeries = comparison.models.map { model ->
            val values = validIndices.map { idx ->
                slice[idx].modelValues[model]?.temperatureC
                    ?.takeIf { it.isFinite() }
                    ?.let { unit.convert(it) }
                    ?.takeIf { it.isFinite() }
            }
            SparklineModelSeries(model = model, values = values)
        }

        val minSpan = when (unit) {
            io.github.brunoalumn.skysplit.core.model.TempUnit.CELSIUS -> MIN_TEMP_SPAN_C
            io.github.brunoalumn.skysplit.core.model.TempUnit.FAHRENHEIT -> MIN_TEMP_SPAN_C * 1.8
        }
        var lower = rawMin
        var upper = rawMax
        if (upper - lower < minSpan) {
            val mid = (lower + upper) / 2.0
            lower = mid - minSpan / 2.0
            upper = mid + minSpan / 2.0
        } else {
            val pad = (upper - lower) * 0.08
            lower -= pad
            upper += pad
        }

        val lowTempLabel = if (minMedianC.isFinite()) {
            Formatters.formatTemperature(minMedianC, unit, decimals = 0, includeUnitSymbol = false, locale = locale)
        } else {
            null
        }
        val highTempLabel = if (maxMedianC.isFinite()) {
            Formatters.formatTemperature(maxMedianC, unit, decimals = 0, includeUnitSymbol = false, locale = locale)
        } else {
            null
        }
        val spokenLowTemp = if (minMedianC.isFinite()) {
            Formatters.formatTemperature(minMedianC, unit, decimals = 0, includeUnitSymbol = true, locale = locale)
        } else {
            null
        }
        val spokenHighTemp = if (maxMedianC.isFinite()) {
            Formatters.formatTemperature(maxMedianC, unit, decimals = 0, includeUnitSymbol = true, locale = locale)
        } else {
            null
        }

        val resolvedCity = city ?: comparison.city
        val timeZone = ForecastAligner.resolveTimeZone(resolvedCity.timeZoneId)
        val axisTicks = buildAxisTicks(
            samples = samples,
            horizon = horizon,
            timeZone = timeZone,
            settings = settings,
            locale = locale,
            systemIs24Hour = systemIs24Hour,
        )

        val rangeSummary = if (spokenLowTemp != null && spokenHighTemp != null) {
            "Next ${horizon.spokenLabel}: $spokenLowTemp to $spokenHighTemp"
        } else {
            null
        }
        val peakRainSummary = if (peakRainMm >= ConsensusEngine.RAIN_THRESHOLD_MM) {
            val formattedPeak = Formatters.formatPrecipitation(
                millimeters = peakRainMm,
                unit = settings.precipUnit,
                includeUnit = true,
                locale = locale,
            )
            "Peak rain $formattedPeak/h"
        } else {
            null
        }
        val contentDescription = buildList {
            add(base.contentDescription)
            if (rangeSummary != null) add(rangeSummary)
            if (peakRainSummary != null) add(peakRainSummary)
        }.joinToString(". ")

        return SparklineWidgetModel(
            base = base,
            horizon = horizon,
            samples = samples,
            modelSeries = modelSeries,
            minBound = lower,
            maxBound = upper,
            lowTempLabel = lowTempLabel,
            highTempLabel = highTempLabel,
            peakRainMm = peakRainMm,
            axisTicks = axisTicks,
            contentDescription = contentDescription,
        )
    }

    private fun buildAxisTicks(
        samples: List<SparklineSample>,
        horizon: WidgetHorizon,
        timeZone: java.util.TimeZone,
        settings: AppSettings,
        locale: Locale,
        systemIs24Hour: Boolean?,
    ): List<SparklineAxisTick> {
        val lastIdx = samples.lastIndex
        if (lastIdx <= 0) return emptyList()

        val indices = when (horizon) {
            WidgetHorizon.H12 -> listOf(0, lastIdx / 2, lastIdx).distinct()
            WidgetHorizon.H48 -> listOf(0, lastIdx / 3, (lastIdx * 2) / 3, lastIdx).distinct()
        }

        return indices.map { idx ->
            val fraction = idx.toFloat() / lastIdx.toFloat()
            val label = when {
                idx == 0 -> "Now"
                horizon == WidgetHorizon.H48 -> {
                    val day = Formatters.formatDayName(samples[idx].epochMillis, timeZone, locale = locale)
                    val hour = Formatters.formatClockHour(
                        epochMillis = samples[idx].epochMillis,
                        timeZone = timeZone,
                        clockFormat = settings.clockFormat,
                        locale = locale,
                        systemIs24Hour = systemIs24Hour,
                    )
                    if (day.isNotBlank()) "$day $hour" else hour
                }
                else -> Formatters.formatClockHour(
                    epochMillis = samples[idx].epochMillis,
                    timeZone = timeZone,
                    clockFormat = settings.clockFormat,
                    locale = locale,
                    systemIs24Hour = systemIs24Hour,
                )
            }
            SparklineAxisTick(fraction = fraction, label = label)
        }
    }
}
