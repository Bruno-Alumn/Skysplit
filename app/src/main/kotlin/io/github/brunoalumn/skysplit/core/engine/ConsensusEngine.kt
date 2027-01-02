package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.BiggestSplit
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds
import io.github.brunoalumn.skysplit.core.model.DailyModelSummary
import io.github.brunoalumn.skysplit.core.model.DailyOutlookDay
import io.github.brunoalumn.skysplit.core.model.DailySparklinePoint
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricEnvelope
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.OutdoorDaylightMode
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.OutdoorWindow
import io.github.brunoalumn.skysplit.core.model.PrecipitationTotals24h
import io.github.brunoalumn.skysplit.core.model.PressureFrontMarker
import io.github.brunoalumn.skysplit.core.model.PressureHistory48h
import io.github.brunoalumn.skysplit.core.model.PressureHistoryPoint
import io.github.brunoalumn.skysplit.core.model.PressureTrend
import io.github.brunoalumn.skysplit.core.model.PressureTrendDirection
import io.github.brunoalumn.skysplit.core.model.RainIntensityTier
import io.github.brunoalumn.skysplit.core.model.RainNowcast
import io.github.brunoalumn.skysplit.core.model.RainNowcastSource
import io.github.brunoalumn.skysplit.core.model.RainTimeline
import io.github.brunoalumn.skysplit.core.model.RainTimelineRow
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure, deterministic multi-model consensus engine for Skysplit 2.0.
 *
 * Parity-aligned with `mac-companion/Sources/Core/ConsensusEngine.swift` and Skysplit v1.9.0
 * outdoor presets and divergence alerts.
 */
object ConsensusEngine {
    /** Minimum precipitation in mm for a model to be counted as forecasting rain. */
    const val RAIN_THRESHOLD_MM = 0.1

    /** Temperature spread thresholds (°C) for High / Medium agreement. */
    const val HIGH_AGREEMENT_MAX_TEMP_SPREAD_C = 3.0
    const val MEDIUM_AGREEMENT_MAX_TEMP_SPREAD_C = 6.0

    /** Rain majority agreement ratios for High / Medium agreement. */
    const val HIGH_AGREEMENT_MIN_RAIN_RATIO = 0.8
    const val MEDIUM_AGREEMENT_MIN_RAIN_RATIO = 0.6

    /** Insights (biggest split, outdoor window) inspect the next 48 hours. */
    const val INSIGHTS_LOOKAHEAD_HOURS = 48

    /** Rain timeline covers the next 24 hours. */
    const val RAIN_TIMELINE_HOURS = 24

    /** Summary headline checks rain outlook over the next 12 hours. */
    const val SUMMARY_RAIN_OUTLOOK_HOURS = 12

    /** Inline "Rain approaching" nowcast chip checks rain starting within 2 hours. */
    const val RAIN_NOWCAST_LOOKAHEAD_HOURS = 2

    /** Maximum fraction of models forecasting rain in an outdoor window (1 in 5). */
    const val MAX_OUTDOOR_RAINY_MODEL_RATIO = 0.2
    const val MIN_OUTDOOR_WINDOW_HOURS = 2
    /** Precipitation probability thresholds (%) for outdoor window rejection / ideal downgrade. */
    const val MAX_OUTDOOR_PRECIP_PROB_PCT = 60.0
    const val IDEAL_MAX_OUTDOOR_PRECIP_PROB_PCT = 40.0

    /** Minimum daily hour coverage for a model to contribute to a day's outlook. */
    const val DAILY_MIN_COVERAGE = 0.75
    const val DAILY_OUTLOOK_MAX_DAYS = 7

    /** Divergence detection window and thresholds (matching Skysplit v1.9.0). */
    const val DIVERGENCE_LOOKAHEAD_HOURS = 36
    const val DIVERGENCE_RAIN_WINDOW_HOURS = 3
    const val DIVERGENCE_DRY_THRESHOLD_MM = 0.2
    const val DIVERGENCE_GUST_TOLERANCE_HOURS = 2
    const val DIVERGENCE_CALM_GUSTS_MS = 25.0 / 3.6

    /** Minimum outlier deviation floors for MAD-gated accuracy-weighted consensus (parity with Swift Core). */
    const val DEFAULT_WEIGHTED_OUTLIER_DELTA = 6.0
    const val PERCENT_WEIGHTED_OUTLIER_DELTA = 25.0
    const val UV_WEIGHTED_OUTLIER_DELTA = 3.0
    const val SNOW_RATIO_WEIGHTED_OUTLIER_DELTA = 0.4

    private const val EPSILON = 1e-6
    private const val DEG_TO_RAD = PI / 180.0
    private const val KMH_PER_MS = 3.6
    private const val IDEAL_HOUR_WEIGHT = 1.0
    private const val SUITABLE_HOUR_WEIGHT = 0.5

    /**
     * How current the shown forecasts are: the last refresh of the city ([refreshedAtMillis]), or the newest forecast
     * shown when that is older, as with a model that failed in the last refresh. Null when neither is known.
     */
    internal fun updatedAt(refreshedAtMillis: Long?, newestForecastMillis: Long): Long? =
        listOfNotNull(refreshedAtMillis, newestForecastMillis).filter { it > 0L }.minOrNull()

    /**
     * Computes the full [ComparisonData] snapshot for [city] from raw [modelForecasts].
     *
     * When [modelWeights] contains at least 2 ranked models, [MetricEnvelope.median] holds the
     * accuracy-weighted consensus and [MetricEnvelope.unweightedMedian] preserves the standard
     * unweighted median for direct comparison.
     *
     * [refreshedAtMillis] is when the city was last refreshed. Without it, the newest forecast counts, which is too
     * recent if only one model was fetched later.
     */
    fun compute(
        city: City,
        modelForecasts: Map<WeatherModel, ModelForecast>,
        enabledModels: Set<WeatherModel> = WeatherModel.defaultEnabled,
        outdoorPreset: OutdoorPreset = OutdoorPreset.GENERAL,
        nowMillis: Long = System.currentTimeMillis(),
        modelWeights: Map<WeatherModel, Double> = emptyMap(),
        customOutdoorThresholds: CustomOutdoorThresholds = CustomOutdoorThresholds(),
        refreshedAtMillis: Long? = null,
    ): ComparisonData {
        val timeZone = ForecastAligner.resolveTimeZone(city.timeZoneId)
        val orderedEnabled = WeatherModel.entries.filter { it in enabledModels }
        val failedModels = LinkedHashSet<WeatherModel>()
        val activeModels = ArrayList<WeatherModel>(orderedEnabled.size)
        val includedForecasts = LinkedHashMap<WeatherModel, ModelForecast>(orderedEnabled.size)

        var latestFetchMillis = 0L
        for (model in orderedEnabled) {
            val forecast = modelForecasts[model]
            if (forecast != null) {
                includedForecasts[model] = forecast
                if (forecast.error != null) {
                    failedModels.add(model)
                } else if (forecast.points.isNotEmpty()) {
                    activeModels.add(model)
                    if (forecast.fetchedAtMillis > latestFetchMillis) {
                        latestFetchMillis = forecast.fetchedAtMillis
                    }
                }
            }
        }

        val lastUpdated = updatedAt(refreshedAtMillis, latestFetchMillis) ?: nowMillis
        if (activeModels.isEmpty()) {
            return ComparisonData(
                city = city,
                models = emptyList(),
                forecasts = includedForecasts,
                hourly = emptyList(),
                days = emptyList(),
                rainTimeline = null,
                biggestSplit = null,
                outdoorWindow = null,
                summaryHeadline = "No forecast data",
                lastUpdatedMillis = lastUpdated,
                failedModels = failedModels,
            )
        }

        val fullGrid = ForecastAligner.buildLocalDaysGrid(
            nowMillis = nowMillis,
            daysAfterToday = DAILY_OUTLOOK_MAX_DAYS - 1,
            timeZone = timeZone,
        )
        val alignedByModel = HashMap<WeatherModel, Array<ForecastPoint?>>(activeModels.size)
        var lastNonEmptyIndex = -1
        for (model in activeModels) {
            val aligned = ForecastAligner.align(includedForecasts.getValue(model), fullGrid)
            alignedByModel[model] = aligned
            for (idx in aligned.lastIndex downTo (lastNonEmptyIndex + 1)) {
                if (aligned[idx] != null) {
                    lastNonEmptyIndex = idx
                    break
                }
            }
        }

        val effectiveSize = (lastNonEmptyIndex + 1).coerceAtLeast(0)
        if (effectiveSize == 0) {
            return ComparisonData(
                city = city,
                models = activeModels,
                forecasts = includedForecasts,
                hourly = emptyList(),
                days = emptyList(),
                rainTimeline = null,
                biggestSplit = null,
                outdoorWindow = null,
                summaryHeadline = "No forecast data",
                lastUpdatedMillis = lastUpdated,
                failedModels = failedModels,
            )
        }

        val activeWeightedCount = activeModels.count { model ->
            val w = modelWeights[model]
            w != null && w.isFinite() && w > 0.0
        }
        val useWeights = activeWeightedCount >= 2
        val hourly = ArrayList<HourlyConsensus>(effectiveSize)
        val modelCount = activeModels.size
        val isRankedModel = BooleanArray(modelCount) { idx ->
            if (!useWeights) {
                false
            } else {
                val w = modelWeights[activeModels[idx]]
                w != null && w.isFinite() && w > 0.0
            }
        }
        val resolvedWeights = DoubleArray(modelCount) { idx ->
            if (useWeights) {
                val w = modelWeights[activeModels[idx]]
                if (w != null && w.isFinite() && w > 0.0) w else AccuracyEngine.UNRANKED_MODEL_WEIGHT
            } else {
                1.0
            }
        }
        // Scratch buffers reused across hours to avoid per-hour list churn.
        val tempBuf = DoubleArray(modelCount)
        val tempWBuf = DoubleArray(modelCount)
        val apparentBuf = DoubleArray(modelCount)
        val apparentWBuf = DoubleArray(modelCount)
        val dewPointBuf = DoubleArray(modelCount)
        val dewPointWBuf = DoubleArray(modelCount)
        val windBuf = DoubleArray(modelCount)
        val windWBuf = DoubleArray(modelCount)
        val gustBuf = DoubleArray(modelCount)
        val gustWBuf = DoubleArray(modelCount)
        val dirBuf = DoubleArray(modelCount)
        val dirSpeedBuf = DoubleArray(modelCount)
        val dirWeightedSpeedBuf = DoubleArray(modelCount)
        val precipBuf = DoubleArray(modelCount)
        val precipWBuf = DoubleArray(modelCount)
        val probBuf = DoubleArray(modelCount)
        val probWBuf = DoubleArray(modelCount)
        val cloudBuf = DoubleArray(modelCount)
        val cloudWBuf = DoubleArray(modelCount)
        val humidityBuf = DoubleArray(modelCount)
        val humidityWBuf = DoubleArray(modelCount)
        val pressureBuf = DoubleArray(modelCount)
        val pressureWBuf = DoubleArray(modelCount)
        val uvBuf = DoubleArray(modelCount)
        val uvWBuf = DoubleArray(modelCount)

        for (i in 0 until effectiveSize) {
            val epochMillis = fullGrid[i]
            // Evaluate daylight at hour midpoint (+30 min) for parity with macOS and accurate sunrise/sunset hour edges.
            val isDaylight = SolarCalculator.isDaylight(
                epochMillis + ForecastAligner.HOUR_MILLIS / 2L,
                city.latitude,
                city.longitude,
            )
            val modelValues = LinkedHashMap<WeatherModel, ForecastPoint>(modelCount)

            var tempN = 0
            var tempRankedN = 0
            var apparentN = 0
            var apparentRankedN = 0
            var dewPointN = 0
            var dewPointRankedN = 0
            var windN = 0
            var windRankedN = 0
            var gustN = 0
            var gustRankedN = 0
            var dirN = 0
            var dirRankedN = 0
            var precipN = 0
            var precipRankedN = 0
            var probN = 0
            var probRankedN = 0
            var cloudN = 0
            var cloudRankedN = 0
            var humidityN = 0
            var humidityRankedN = 0
            var pressureN = 0
            var pressureRankedN = 0
            var uvN = 0
            var uvRankedN = 0
            var rainyCount = 0
            var rainReportingCount = 0

            for (m in 0 until modelCount) {
                val model = activeModels[m]
                val w = resolvedWeights[m]
                val ranked = isRankedModel[m]
                val pt = alignedByModel.getValue(model)[i] ?: continue
                modelValues[model] = pt

                sanitizedMetricValue(pt, MetricKind.TEMP)?.let {
                    tempBuf[tempN] = it; tempWBuf[tempN] = w; tempN++; if (ranked) tempRankedN++
                }
                pt.apparentTemperatureC?.takeIf { it.isFinite() && it in -120.0..80.0 }?.let {
                    apparentBuf[apparentN] = it; apparentWBuf[apparentN] = w; apparentN++; if (ranked) apparentRankedN++
                }
                pt.dewPointC?.takeIf { it.isFinite() && it in -120.0..70.0 }?.let {
                    dewPointBuf[dewPointN] = it; dewPointWBuf[dewPointN] = w; dewPointN++; if (ranked) dewPointRankedN++
                }
                sanitizedMetricValue(pt, MetricKind.WIND)?.let {
                    windBuf[windN] = it; windWBuf[windN] = w; windN++; if (ranked) windRankedN++
                }
                pt.windGustsMs?.takeIf { it.isFinite() && it >= -EPSILON && it <= 150.0 }?.let {
                    gustBuf[gustN] = it.coerceAtLeast(0.0); gustWBuf[gustN] = w; gustN++; if (ranked) gustRankedN++
                }
                pt.windDirectionDeg?.takeIf { it.isFinite() }?.let {
                    val safeSpeed = sanitizedMetricValue(pt, MetricKind.WIND) ?: 0.0
                    dirBuf[dirN] = it
                    dirSpeedBuf[dirN] = safeSpeed
                    dirWeightedSpeedBuf[dirN] = safeSpeed * w
                    dirN++
                    if (ranked) dirRankedN++
                }
                sanitizedMetricValue(pt, MetricKind.RAIN)?.let {
                    precipBuf[precipN] = it; precipWBuf[precipN] = w; precipN++; if (ranked) precipRankedN++
                }
                pt.precipitationProbabilityPct?.takeIf { it.isFinite() && it >= -EPSILON }?.let {
                    probBuf[probN] = it.coerceIn(0.0, 100.0); probWBuf[probN] = w; probN++; if (ranked) probRankedN++
                }
                sanitizedMetricValue(pt, MetricKind.CLOUDS)?.let {
                    cloudBuf[cloudN] = it; cloudWBuf[cloudN] = w; cloudN++; if (ranked) cloudRankedN++
                }
                sanitizedMetricValue(pt, MetricKind.HUMIDITY)?.let {
                    humidityBuf[humidityN] = it; humidityWBuf[humidityN] = w; humidityN++; if (ranked) humidityRankedN++
                }
                pt.pressureHpa?.takeIf { it.isFinite() && it in 800.0..1100.0 }?.let {
                    pressureBuf[pressureN] = it; pressureWBuf[pressureN] = w; pressureN++; if (ranked) pressureRankedN++
                }
                pt.uvIndex?.takeIf { it.isFinite() && it >= -EPSILON && it <= 30.0 }?.let {
                    uvBuf[uvN] = it.coerceAtLeast(0.0); uvWBuf[uvN] = w; uvN++; if (ranked) uvRankedN++
                }

                pt.effectiveRainMm?.takeIf { it.isFinite() }?.let { rainMm ->
                    rainReportingCount++
                    if (isRain(rainMm)) rainyCount++
                }
            }

            // Require >= 2 explicitly ranked models contributing to each metric at this hour;
            // when short-horizon ranked models (e.g. 48h AEMET / MET Norway) drop off mid-week,
            // fall back cleanly to the outlier-resistant unweighted median instead of arithmetic mean.
            val tempEnv = if (useWeights && tempRankedN >= 2) {
                weightedEnvelopeFromBuffer(tempBuf, tempWBuf, tempN)
            } else {
                envelopeFromBuffer(tempBuf, tempN)
            }
            val humidityEnv = if (useWeights && humidityRankedN >= 2) {
                weightedEnvelopeFromBuffer(humidityBuf, humidityWBuf, humidityN, PERCENT_WEIGHTED_OUTLIER_DELTA)
            } else {
                envelopeFromBuffer(humidityBuf, humidityN)
            }
            val consensusDewPoint = (
                if (useWeights && dewPointRankedN >= 2) {
                    weightedMeanFromBuffer(dewPointBuf, dewPointWBuf, dewPointN)
                } else {
                    medianFromBuffer(dewPointBuf, dewPointN)
                }
                ) ?: if (tempEnv != null && humidityEnv != null) {
                SolarCalculator.dewPointFromHumidity(tempEnv.median, humidityEnv.median)
            } else {
                null
            }
            val rawUv = if (useWeights && uvRankedN >= 2) {
                weightedMeanFromBuffer(uvBuf, uvWBuf, uvN, UV_WEIGHTED_OUTLIER_DELTA)
            } else {
                medianFromBuffer(uvBuf, uvN)
            }
            val consensusUv = if (rawUv != null && !isDaylight) 0.0 else rawUv
            val agreement = agreementLevel(tempEnv, rainyCount, rainReportingCount) ?: AgreementLevel.LOW

            hourly.add(
                HourlyConsensus(
                    epochMillis = epochMillis,
                    isDaylight = isDaylight,
                    temperatureC = tempEnv,
                    apparentTemperatureC = if (useWeights && apparentRankedN >= 2) {
                        weightedMeanFromBuffer(apparentBuf, apparentWBuf, apparentN)
                    } else {
                        medianFromBuffer(apparentBuf, apparentN)
                    },
                    dewPointC = consensusDewPoint,
                    windSpeedMs = if (useWeights && windRankedN >= 2) {
                        weightedEnvelopeFromBuffer(windBuf, windWBuf, windN)
                    } else {
                        envelopeFromBuffer(windBuf, windN)
                    },
                    windGustsMs = if (useWeights && gustRankedN >= 2) {
                        weightedEnvelopeFromBuffer(gustBuf, gustWBuf, gustN)
                    } else {
                        envelopeFromBuffer(gustBuf, gustN)
                    },
                    windDirectionDeg = averageWindDirection(
                        dirBuf,
                        if (useWeights && dirRankedN >= 2) dirWeightedSpeedBuf else dirSpeedBuf,
                        dirN,
                    ),
                    precipitationMm = if (useWeights && precipRankedN >= 2) {
                        weightedEnvelopeFromBuffer(precipBuf, precipWBuf, precipN)
                    } else {
                        envelopeFromBuffer(precipBuf, precipN)
                    },
                    precipitationProbabilityPct = if (useWeights && probRankedN >= 2) {
                        weightedMeanFromBuffer(probBuf, probWBuf, probN, PERCENT_WEIGHTED_OUTLIER_DELTA)
                    } else {
                        medianFromBuffer(probBuf, probN)
                    },
                    cloudCoverPct = if (useWeights && cloudRankedN >= 2) {
                        weightedEnvelopeFromBuffer(cloudBuf, cloudWBuf, cloudN, PERCENT_WEIGHTED_OUTLIER_DELTA)
                    } else {
                        envelopeFromBuffer(cloudBuf, cloudN)
                    },
                    humidityPct = humidityEnv,
                    pressureHpa = if (useWeights && pressureRankedN >= 2) {
                        weightedMeanFromBuffer(pressureBuf, pressureWBuf, pressureN)
                    } else {
                        medianFromBuffer(pressureBuf, pressureN)
                    },
                    uvIndex = consensusUv,
                    rainyModelCount = rainyCount,
                    rainReportingModelCount = rainReportingCount,
                    agreement = agreement,
                    modelValues = modelValues,
                )
            )
        }

        val trimmedGrid = if (effectiveSize == fullGrid.size) fullGrid else fullGrid.copyOf(effectiveSize)
        val days = buildDailyOutlook(trimmedGrid, hourly, activeModels, timeZone, nowMillis, resolvedWeights, isRankedModel, useWeights)
        val rainTimeline = buildRainTimeline(hourly, activeModels, timeZone)
        val split = biggestSplit(hourly, activeModels, MetricKind.TEMP)
        val outdoorWindow = findOutdoorWindow(
            hourly = hourly,
            preset = outdoorPreset,
            timeZone = timeZone,
            customThresholds = customOutdoorThresholds,
        )
        val headline = buildSummaryHeadline(hourly, activeModels, timeZone)

        return ComparisonData(
            city = city,
            models = activeModels,
            forecasts = includedForecasts,
            hourly = hourly,
            days = days,
            rainTimeline = rainTimeline,
            biggestSplit = split,
            outdoorWindow = outdoorWindow,
            summaryHeadline = headline,
            lastUpdatedMillis = lastUpdated,
            failedModels = failedModels,
            isAccuracyWeighted = useWeights,
        )
    }

    // MARK: - Core statistics

    /** Exact median (mean of middle two for even counts), or null if empty or non-finite. */
    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val buf = DoubleArray(values.size)
        var n = 0
        for (v in values) {
            if (v.isFinite()) buf[n++] = v
        }
        return medianFromBuffer(buf, n)
    }

    /** Median, min, max, spread, and sample count of finite [values], or null if empty. */
    fun envelope(values: List<Double>): MetricEnvelope? {
        if (values.isEmpty()) return null
        val buf = DoubleArray(values.size)
        var n = 0
        for (v in values) {
            if (v.isFinite()) buf[n++] = v
        }
        return envelopeFromBuffer(buf, n)
    }

    /** True when [amountMm] is finite and meets or exceeds the 0.1 mm rain threshold (with floating-point tolerance). */
    fun isRain(amountMm: Double): Boolean = amountMm.isFinite() && amountMm >= RAIN_THRESHOLD_MM - EPSILON

    /**
     * Computes consensus agreement level from temperature spread and rain majority share.
     * The weaker criterion decides. Returns null when fewer than 2 models contribute.
     */
    fun agreementLevel(
        temperature: MetricEnvelope?,
        rainyModels: Int,
        rainTotalModels: Int,
    ): AgreementLevel? {
        var weakest: AgreementLevel? = null
        if (temperature != null && temperature.count >= 2 && temperature.spread.isFinite() && temperature.spread >= 0.0) {
            val tempLevel = when {
                temperature.spread <= HIGH_AGREEMENT_MAX_TEMP_SPREAD_C + EPSILON -> AgreementLevel.HIGH
                temperature.spread <= MEDIUM_AGREEMENT_MAX_TEMP_SPREAD_C + EPSILON -> AgreementLevel.MEDIUM
                else -> AgreementLevel.LOW
            }
            weakest = weaker(weakest, tempLevel)
        }
        if (rainTotalModels >= 2) {
            val safeRainy = rainyModels.coerceIn(0, rainTotalModels)
            val majorityShare = maxOf(safeRainy, rainTotalModels - safeRainy).toDouble() / rainTotalModels.toDouble()
            val rainLevel = when {
                majorityShare >= HIGH_AGREEMENT_MIN_RAIN_RATIO - EPSILON -> AgreementLevel.HIGH
                majorityShare >= MEDIUM_AGREEMENT_MIN_RAIN_RATIO - EPSILON -> AgreementLevel.MEDIUM
                else -> AgreementLevel.LOW
            }
            weakest = weaker(weakest, rainLevel)
        }
        return weakest
    }

    /**
     * Speed-weighted circular mean wind direction in `[0.0, 360.0)`.
     * Falls back to equal weights when all speeds are zero; returns null when opposing vectors cancel out.
     */
    fun averageWindDirection(winds: List<Pair<Double, Double>>): Double? {
        if (winds.isEmpty()) return null
        val dirs = DoubleArray(winds.size) { winds[it].first }
        val speeds = DoubleArray(winds.size) { winds[it].second }
        return averageWindDirection(dirs, speeds, winds.size)
    }

    /** 3-hour barometric tendency threshold in hPa (±1.0 hPa marks rising or falling). */
    const val PRESSURE_TREND_THRESHOLD_HPA = 1.0

    /** Rapid barometric pressure drop thresholds signaling approaching storm fronts. */
    const val PRESSURE_RAPID_DROP_3H_HPA = -4.0
    const val PRESSURE_SEVERE_DROP_3H_HPA = -6.0
    const val PRESSURE_RAPID_DROP_6H_HPA = -6.0
    const val PRESSURE_SEVERE_DROP_6H_HPA = -10.0
    const val PRESSURE_FRONT_MIN_SEPARATION_HOURS = 6

    /**
     * Computes the 3-hour surface/MSL barometric pressure trend at [hourIndex] in [hourly].
     * Uses the upcoming 3-hour change `p(i+3) - p(i)` when available, falling back to the trailing
     * 3-hour change `p(i) - p(i-3)` near the end of the forecast window.
     */
    fun pressureTrend(hourly: List<HourlyConsensus>, hourIndex: Int): PressureTrend? {
        if (hourIndex !in hourly.indices) return null
        val current = hourly[hourIndex].pressureHpa?.takeIf { it.isFinite() } ?: return null
        val future = hourly.getOrNull(hourIndex + 3)?.pressureHpa?.takeIf { it.isFinite() }
        val past = hourly.getOrNull(hourIndex - 3)?.pressureHpa?.takeIf { it.isFinite() }
        val delta = when {
            future != null -> future - current
            past != null -> current - past
            else -> return null
        }
        if (!delta.isFinite()) return null
        val direction = when {
            delta >= PRESSURE_TREND_THRESHOLD_HPA - EPSILON -> PressureTrendDirection.RISING
            delta <= -PRESSURE_TREND_THRESHOLD_HPA + EPSILON -> PressureTrendDirection.FALLING
            else -> PressureTrendDirection.STEADY
        }
        return PressureTrend(direction = direction, deltaHpa = delta)
    }

    /**
     * Builds the 48-hour sea-level barometric pressure curve, multi-model pressure envelope,
     * and rapid-drop storm-front markers directly from already-aligned [hourly] forecasts.
     * Parity-aligned with `mac-companion/Sources/Core/ConsensusEngine.swift`.
     */
    fun pressureHistory48h(
        hourly: List<HourlyConsensus>,
        maxHours: Int = INSIGHTS_LOOKAHEAD_HOURS,
    ): PressureHistory48h? {
        val limit = minOf(hourly.size, maxHours)
        if (limit < 2) return null

        val points = ArrayList<PressureHistoryPoint>(limit)
        var minHpa = Double.POSITIVE_INFINITY
        var maxHpa = Double.NEGATIVE_INFINITY

        for (i in 0 until limit) {
            val h = hourly[i]
            val median = h.pressureHpa?.takeIf { it.isFinite() } ?: continue
            var lo = median
            var hi = median
            var count = 0
            for (pt in h.modelValues.values) {
                val p = pt.pressureHpa?.takeIf { it.isFinite() && it in 800.0..1100.0 } ?: continue
                count++
                if (p < lo) lo = p
                if (p > hi) hi = p
            }
            if (lo < minHpa) minHpa = lo
            if (hi > maxHpa) maxHpa = hi

            val trailing3h = if (i >= 3) hourly[i - 3].pressureHpa?.takeIf { it.isFinite() }?.let { median - it } else null
            val forward3h = if (trailing3h == null && i + 3 < limit) hourly[i + 3].pressureHpa?.takeIf { it.isFinite() }?.let { it - median } else null

            points.add(
                PressureHistoryPoint(
                    hourIndex = i,
                    epochMillis = h.epochMillis,
                    medianHpa = median,
                    minHpa = lo,
                    maxHpa = hi,
                    modelCount = count.coerceAtLeast(1),
                    delta3hHpa = (trailing3h ?: forward3h)?.takeIf { it.isFinite() },
                )
            )
        }

        if (points.size < 2 || !minHpa.isFinite() || !maxHpa.isFinite()) return null

        // Detect rapid-drop storm-front candidates (3h drop <= -4 hPa or 6h drop <= -6 hPa).
        val rawCandidates = ArrayList<PressureFrontMarker>()
        for (i in 0 until limit) {
            val cur = hourly[i].pressureHpa?.takeIf { it.isFinite() } ?: continue
            val drop3 = if (i >= 3) hourly[i - 3].pressureHpa?.takeIf { it.isFinite() }?.let { cur - it } else null
            val drop6 = if (i >= 6) hourly[i - 6].pressureHpa?.takeIf { it.isFinite() }?.let { cur - it } else null

            val rapid3 = drop3?.takeIf { it <= PRESSURE_RAPID_DROP_3H_HPA + EPSILON }
            val rapid6 = drop6?.takeIf { it <= PRESSURE_RAPID_DROP_6H_HPA + EPSILON }
            if (rapid3 == null && rapid6 == null) continue

            val use3h = when {
                rapid3 != null && rapid6 != null -> (rapid3 / 3.0) <= (rapid6 / 6.0)
                rapid3 != null -> true
                else -> false
            }
            val chosenDrop = if (use3h) (rapid3 ?: 0.0) else (rapid6 ?: 0.0)
            val windowH = if (use3h) 3 else 6
            val isSevere = (drop3 != null && drop3 <= PRESSURE_SEVERE_DROP_3H_HPA + EPSILON) ||
                (drop6 != null && drop6 <= PRESSURE_SEVERE_DROP_6H_HPA + EPSILON)
            val prefix = if (isSevere) "Steep front" else "Rapid drop"
            val formattedDrop = String.format(Locale.US, "\u2212%.1f", kotlin.math.abs(chosenDrop))
            rawCandidates.add(
                PressureFrontMarker(
                    hourIndex = i,
                    epochMillis = hourly[i].epochMillis,
                    pressureHpa = cur,
                    dropHpa = chosenDrop,
                    windowHours = windowH,
                    isSevere = isSevere,
                    label = "$prefix · $formattedDrop\u00A0hPa / ${windowH}\u00A0h",
                )
            )
        }

        // Collapse adjacent rapid-drop hours into single steepest-drop front markers (>= 6h apart).
        val markers = ArrayList<PressureFrontMarker>()
        for (cand in rawCandidates) {
            val last = markers.lastOrNull()
            if (last != null && cand.hourIndex - last.hourIndex < PRESSURE_FRONT_MIN_SEPARATION_HOURS) {
                val candRate = cand.dropHpa / cand.windowHours.toDouble()
                val lastRate = last.dropHpa / last.windowHours.toDouble()
                if (candRate < lastRate - EPSILON) {
                    markers[markers.lastIndex] = cand
                }
            } else {
                markers.add(cand)
            }
        }

        val netChange = points.last().medianHpa - points.first().medianHpa
        return PressureHistory48h(
            points = points,
            minHpa = minHpa,
            maxHpa = maxHpa,
            netChangeHpa = netChange,
            frontMarkers = markers,
        )
    }

    /**
     * Signed difference between [model]'s value and the consensus median at [hour] for [metric]
     * in canonical SI units (`modelValue - consensusMedian`).
     */
    fun modelDeltaAgainstConsensus(
        hour: HourlyConsensus,
        model: WeatherModel,
        metric: MetricKind,
    ): Double? {
        val pt = hour.modelValues[model] ?: return null
        val modelValue = sanitizedMetricValue(pt, metric) ?: return null
        val consensusMedian = hour.envelopeFor(metric)?.median?.takeIf { it.isFinite() } ?: return null
        return (modelValue - consensusMedian).takeIf { it.isFinite() }
    }

    /**
     * Detects rain approaching within the next 2 hours from multi-model hourly forecasts and/or
     * RainViewer nowcast frames. Returns `null` if it is already raining right now or if no rain
     * is expected to begin within the next 2 hours.
     */
    fun rainApproachingNowcast(
        hourly: List<HourlyConsensus>,
        nowMillis: Long,
        radarStartMillis: Long? = null,
        radarPeakRateMmH: Double? = null,
    ): RainNowcast? {
        val lookaheadMillis = RAIN_NOWCAST_LOOKAHEAD_HOURS * ForecastAligner.HOUR_MILLIS

        // Already raining now -> hero badge already says "rain now"; don't show "Rain approaching".
        val current = hourly.firstOrNull {
            nowMillis >= it.epochMillis && nowMillis < it.epochMillis + ForecastAligner.HOUR_MILLIS
        }
        val rainingNow = current != null &&
            current.rainReportingModelCount > 0 &&
            current.rainyModelCount * 2 >= current.rainReportingModelCount
        if (rainingNow) return null

        var modelStartMillis: Long? = null
        var modelRainyCount = 0
        var modelTotalCount = 0
        var modelPeakMmH: Double? = null

        for (i in hourly.indices) {
            val h = hourly[i]
            val deltaMillis = h.epochMillis - nowMillis
            if (deltaMillis <= 0L) continue
            if (deltaMillis > lookaheadMillis) break
            if (h.rainReportingModelCount > 0 && h.rainyModelCount * 2 >= h.rainReportingModelCount) {
                modelStartMillis = h.epochMillis
                modelRainyCount = h.rainyModelCount
                modelTotalCount = h.rainReportingModelCount
                val curRate = (h.precipitationMm?.median ?: h.precipitationMm?.max)?.takeIf { it.isFinite() && it >= 0.0 }
                val nextRate = hourly.getOrNull(i + 1)?.precipitationMm?.median?.takeIf { it.isFinite() && it >= 0.0 }
                modelPeakMmH = listOfNotNull(curRate, nextRate).maxOrNull()
                break
            }
        }

        val validRadarStart = radarStartMillis?.takeIf { start ->
            val delta = start - nowMillis
            delta in 60_000L..lookaheadMillis
        }

        val source = when {
            validRadarStart != null && modelStartMillis != null -> RainNowcastSource.RADAR_AND_MODELS
            validRadarStart != null -> RainNowcastSource.RADAR
            modelStartMillis != null -> RainNowcastSource.MODELS
            else -> return null
        }

        val chosenStart = when (source) {
            RainNowcastSource.RADAR_AND_MODELS -> minOf(validRadarStart!!, modelStartMillis!!)
            RainNowcastSource.RADAR -> validRadarStart!!
            RainNowcastSource.MODELS -> modelStartMillis!!
        }

        val minutesUntilStart = ((chosenStart - nowMillis + 30_000L) / 60_000L)
            .toInt()
            .coerceIn(1, RAIN_NOWCAST_LOOKAHEAD_HOURS * 60)

        val safeRadarPeak = radarPeakRateMmH?.takeIf { it.isFinite() && it >= 0.0 }
        val peakMmH = listOfNotNull(safeRadarPeak, modelPeakMmH).maxOrNull()
        val intensity = rainIntensityTier(peakMmH)

        return RainNowcast(
            startMillis = chosenStart,
            minutesUntilStart = minutesUntilStart,
            peakRateMmH = peakMmH,
            intensityTier = intensity,
            rainyModelCount = modelRainyCount,
            totalModelCount = modelTotalCount,
            source = source,
        )
    }

    fun rainIntensityTier(rateMmH: Double?): RainIntensityTier = when {
        rateMmH == null || !rateMmH.isFinite() || rateMmH < 1.0 -> RainIntensityTier.LIGHT
        rateMmH < 4.0 -> RainIntensityTier.MODERATE
        else -> RainIntensityTier.HEAVY
    }

    fun formatNowcastCountdown(minutesUntilStart: Int, approximate: Boolean = true): String {
        val clamped = minutesUntilStart.coerceAtLeast(1)
        val prefix = if (approximate) "~" else ""
        return when {
            clamped < 60 -> "in $prefix$clamped min"
            clamped % 60 == 0 -> "in $prefix${clamped / 60}h"
            else -> "in $prefix${clamped / 60}h ${clamped % 60}m"
        }
    }

    // MARK: - Biggest split (next 48h)

    /** Minimum spread below which model disagreement is treated as noise. */
    fun minSplitThreshold(metric: MetricKind): Double = when (metric) {
        MetricKind.TEMP -> 1.5
        MetricKind.WIND -> 2.0
        MetricKind.RAIN -> 0.5
        MetricKind.CLOUDS -> 25.0
        MetricKind.HUMIDITY -> 15.0
    }

    /**
     * Single source of truth for per-model metric value sanitization across consensus envelopes,
     * `biggestSplit`, `modelDeltaAgainstConsensus`, charts, hourly matrix, hero chips, share cards,
     * and peer Home Assistant payloads.
     */
    fun sanitizedMetricValue(point: ForecastPoint, metric: MetricKind): Double? {
        val raw = point.valueFor(metric) ?: return null
        if (!raw.isFinite()) return null
        return when (metric) {
            MetricKind.TEMP -> raw.takeIf { it in -100.0..70.0 }
            MetricKind.WIND -> raw.takeIf { it >= -EPSILON && it <= 150.0 }?.coerceAtLeast(0.0)
            MetricKind.RAIN -> raw.takeIf { it >= -EPSILON && it <= 1000.0 }?.coerceAtLeast(0.0)
            MetricKind.CLOUDS, MetricKind.HUMIDITY -> raw.takeIf { it >= -EPSILON }?.coerceIn(0.0, 100.0)
        }
    }

    /** Finds the peak disagreement in [comparison] over the next 48 hours for [metric]. */
    fun biggestSplit(comparison: ComparisonData, metric: MetricKind = MetricKind.TEMP): BiggestSplit? {
        return biggestSplit(comparison.hourly, comparison.models, metric)
    }

    /** Finds the peak disagreement in [hourly] over the next 48 hours for [metric]. */
    fun biggestSplit(
        hourly: List<HourlyConsensus>,
        models: List<WeatherModel>,
        metric: MetricKind = MetricKind.TEMP,
    ): BiggestSplit? {
        val limit = minOf(hourly.size, INSIGHTS_LOOKAHEAD_HOURS)
        var peakIndex = -1
        var peakSpread = -1.0

        for (i in 0 until limit) {
            val env = hourly[i].envelopeFor(metric) ?: continue
            if (env.count < 2 || !env.spread.isFinite()) continue
            // First hour wins on exact ties.
            if (env.spread > peakSpread) {
                peakSpread = env.spread
                peakIndex = i
            }
        }

        if (peakIndex < 0 || peakSpread < minSplitThreshold(metric) - EPSILON) return null

        val hour = hourly[peakIndex]
        var highestModel: WeatherModel? = null
        var highestValue = Double.NEGATIVE_INFINITY
        var lowestModel: WeatherModel? = null
        var lowestValue = Double.POSITIVE_INFINITY

        var count = 0
        for (model in models) {
            val pt = hour.modelValues[model] ?: continue
            val value = sanitizedMetricValue(pt, metric) ?: continue
            count++
            if (value > highestValue) {
                highestValue = value
                highestModel = model
            }
            if (value < lowestValue) {
                lowestValue = value
                lowestModel = model
            }
        }
        if (count < 2 || highestModel == null || lowestModel == null) return null
        val resolvedSpread = highestValue - lowestValue
        if (!resolvedSpread.isFinite() || resolvedSpread < minSplitThreshold(metric) - EPSILON) return null

        return BiggestSplit(
            epochMillis = hour.epochMillis,
            metric = metric,
            highestModel = highestModel,
            highestValue = highestValue,
            lowestModel = lowestModel,
            lowestValue = lowestValue,
            spread = resolvedSpread,
        )
    }

    // MARK: - Outdoor window (next 48h)

    /**
     * Finds the best consecutive outdoor window (>=2 hours) within the next 48 hours
     * honoring [preset]'s daylight/night, wind, gust, cloud, and temperature preferences.
     */
    fun findOutdoorWindow(
        hourly: List<HourlyConsensus>,
        preset: OutdoorPreset = OutdoorPreset.GENERAL,
        timeZone: TimeZone = TimeZone.getTimeZone("UTC"),
        clockFormat: ClockFormat = ClockFormat.H24,
        customThresholds: CustomOutdoorThresholds = CustomOutdoorThresholds(),
    ): OutdoorWindow? {
        val limit = minOf(hourly.size, INSIGHTS_LOOKAHEAD_HOURS)
        if (limit < MIN_OUTDOOR_WINDOW_HOURS) return null

        val normalizedCustom = customThresholds.normalized()
        var bestStart = -1
        var bestEndExclusive = -1
        var bestScore = 0.0

        var runStart = -1
        var runScore = 0.0

        for (i in 0..limit) {
            val weight = if (i < limit) outdoorHourWeight(hourly[i], preset, normalizedCustom) else 0.0
            if (weight > 0.0) {
                if (runStart < 0) {
                    runStart = i
                    runScore = weight
                } else {
                    runScore += weight
                }
            } else if (runStart >= 0) {
                val length = i - runStart
                if (length >= MIN_OUTDOOR_WINDOW_HOURS && runScore > bestScore + EPSILON) {
                    bestStart = runStart
                    bestEndExclusive = i
                    bestScore = runScore
                }
                runStart = -1
                runScore = 0.0
            }
        }

        if (bestStart < 0) return null

        val length = bestEndExclusive - bestStart
        var highAgreementHours = 0
        for (i in bestStart until bestEndExclusive) {
            if (hourly[i].agreement == AgreementLevel.HIGH) highAgreementHours++
        }
        val windowAgreement = if (highAgreementHours * 2 > length) AgreementLevel.HIGH else AgreementLevel.MEDIUM
        val startMillis = hourly[bestStart].epochMillis
        val endMillis = hourly[bestEndExclusive - 1].epochMillis + ForecastAligner.HOUR_MILLIS
        val rangeText = Formatters.formatTimeRange(startMillis, endMillis, timeZone, clockFormat, Locale.US)
        val title = outdoorWindowTitle(preset)

        return OutdoorWindow(
            startMillis = startMillis,
            endMillis = endMillis,
            agreement = windowAgreement,
            preset = preset,
            summary = "$title · $rangeText",
        )
    }

    /** Returns true if a single hour satisfies all baseline and [preset] outdoor conditions. */
    fun isSuitableForOutdoor(
        hour: HourlyConsensus,
        preset: OutdoorPreset = OutdoorPreset.GENERAL,
        customThresholds: CustomOutdoorThresholds = CustomOutdoorThresholds(),
    ): Boolean {
        return outdoorHourWeight(hour, preset, customThresholds.normalized()) > 0.0
    }

    private fun outdoorHourWeight(
        hour: HourlyConsensus,
        preset: OutdoorPreset,
        customThresholds: CustomOutdoorThresholds,
    ): Double {
        val profile = presetProfile(preset, customThresholds)
        when (profile.daylightMode) {
            OutdoorDaylightMode.DAYLIGHT -> if (!hour.isDaylight) return 0.0
            OutdoorDaylightMode.NIGHT -> if (hour.isDaylight) return 0.0
            OutdoorDaylightMode.ANY -> Unit
        }
        val resolvedAgreement = agreementLevel(hour.temperatureC, hour.rainyModelCount, hour.rainReportingModelCount)
            ?: return 0.0
        if (resolvedAgreement == AgreementLevel.LOW) return 0.0
        if (hour.rainReportingModelCount <= 0) return 0.0
        val rainyRatio = hour.rainyModelCount.toDouble() / hour.rainReportingModelCount.toDouble()
        if (rainyRatio > MAX_OUTDOOR_RAINY_MODEL_RATIO + EPSILON) return 0.0
        val precip = hour.precipitationMm ?: return 0.0
        if (!precip.median.isFinite() || precip.median >= RAIN_THRESHOLD_MM - EPSILON) return 0.0
        val precipProb = hour.precipitationProbabilityPct?.takeIf { it.isFinite() }
        if (precipProb != null && precipProb >= MAX_OUTDOOR_PRECIP_PROB_PCT - EPSILON) return 0.0
        val wind = hour.windSpeedMs?.median?.takeIf { it.isFinite() && it >= 0.0 } ?: return 0.0
        val gusts = hour.windGustsMs?.median?.takeIf { it.isFinite() && it >= 0.0 }
        val clouds = hour.cloudCoverPct?.median?.takeIf { it.isFinite() }
        val tempC = hour.temperatureC?.median?.takeIf { it.isFinite() }

        if (!profile.accepts(wind, gusts, clouds, tempC)) return 0.0
        val probAllowsIdeal = precipProb == null || precipProb < IDEAL_MAX_OUTDOOR_PRECIP_PROB_PCT - EPSILON
        return if (probAllowsIdeal && profile.isIdeal(wind, gusts, clouds, tempC)) {
            IDEAL_HOUR_WEIGHT
        } else {
            SUITABLE_HOUR_WEIGHT
        }
    }

    private data class PresetProfile(
        val maxWindMs: Double,
        val maxGustsMs: Double,
        val daylightMode: OutdoorDaylightMode = OutdoorDaylightMode.DAYLIGHT,
        val minWindMs: Double? = null,
        val maxGustRatio: Double? = null,
        val maxCloudPct: Double? = null,
        val minTempC: Double? = null,
        val maxTempC: Double? = null,
        val idealMaxCloudPct: Double? = null,
        val idealMaxGustRatio: Double? = null,
        val idealMinTempC: Double? = null,
        val idealMaxTempC: Double? = null,
    ) {
        fun accepts(windMs: Double, gustsMs: Double?, cloudPct: Double?, tempC: Double?): Boolean {
            if (windMs > maxWindMs + EPSILON) return false
            if (minWindMs != null && windMs < minWindMs - EPSILON) return false
            if (gustsMs != null) {
                if (gustsMs > maxGustsMs + EPSILON) return false
                if (maxGustRatio != null && gustsMs > windMs * maxGustRatio + EPSILON) return false
            }
            if (maxCloudPct != null && maxCloudPct < 100.0 - EPSILON) {
                if (cloudPct == null || cloudPct > maxCloudPct + EPSILON) return false
            }
            if (minTempC != null && tempC != null && tempC < minTempC - EPSILON) return false
            if (maxTempC != null && tempC != null && tempC > maxTempC + EPSILON) return false
            return true
        }

        fun isIdeal(windMs: Double, gustsMs: Double?, cloudPct: Double?, tempC: Double?): Boolean {
            if (idealMaxCloudPct != null && (cloudPct == null || cloudPct > idealMaxCloudPct + EPSILON)) {
                return false
            }
            if (idealMaxGustRatio != null && (gustsMs == null || gustsMs > windMs * idealMaxGustRatio + EPSILON)) {
                return false
            }
            if (idealMinTempC != null && tempC != null && tempC < idealMinTempC - EPSILON) {
                return false
            }
            if (idealMaxTempC != null && tempC != null && tempC > idealMaxTempC + EPSILON) {
                return false
            }
            return true
        }
    }

    private fun presetProfile(
        preset: OutdoorPreset,
        custom: CustomOutdoorThresholds,
    ): PresetProfile = when (preset) {
        OutdoorPreset.GENERAL -> PresetProfile(
            maxWindMs = 25.0 / KMH_PER_MS,
            maxGustsMs = 45.0 / KMH_PER_MS,
        )
        OutdoorPreset.RUNNING -> PresetProfile(
            maxWindMs = 22.0 / KMH_PER_MS,
            maxGustsMs = 38.0 / KMH_PER_MS,
            minTempC = 4.0,
            maxTempC = 24.0,
            idealMinTempC = 8.0,
            idealMaxTempC = 18.0,
        )
        OutdoorPreset.CYCLING -> PresetProfile(
            maxWindMs = 18.0 / KMH_PER_MS,
            maxGustsMs = 32.0 / KMH_PER_MS,
        )
        OutdoorPreset.HIKING -> PresetProfile(
            maxWindMs = 30.0 / KMH_PER_MS,
            maxGustsMs = 50.0 / KMH_PER_MS,
            idealMaxCloudPct = 60.0,
        )
        OutdoorPreset.STARGAZING -> PresetProfile(
            maxWindMs = 25.0 / KMH_PER_MS,
            maxGustsMs = 40.0 / KMH_PER_MS,
            daylightMode = OutdoorDaylightMode.NIGHT,
            maxCloudPct = 25.0,
            idealMaxCloudPct = 15.0,
        )
        OutdoorPreset.WATER_WIND -> PresetProfile(
            maxWindMs = 50.0 / KMH_PER_MS,
            maxGustsMs = 70.0 / KMH_PER_MS,
            minWindMs = 18.0 / KMH_PER_MS,
            maxGustRatio = 2.0,
            idealMaxGustRatio = 1.5,
        )
        OutdoorPreset.CUSTOM -> {
            val windMs = custom.maxWindKmh / KMH_PER_MS
            PresetProfile(
                maxWindMs = windMs,
                maxGustsMs = windMs * 1.75,
                daylightMode = custom.daylightMode,
                maxCloudPct = custom.maxCloudPct,
                minTempC = custom.minTempC,
                maxTempC = custom.maxTempC,
                idealMaxCloudPct = if (custom.maxCloudPct < 100.0) minOf(custom.maxCloudPct, 50.0) else null,
            )
        }
    }

    private fun outdoorWindowTitle(preset: OutdoorPreset): String = when (preset) {
        OutdoorPreset.GENERAL -> "Best outdoor window"
        OutdoorPreset.RUNNING -> "Best run window"
        OutdoorPreset.CYCLING -> "Best cycling window"
        OutdoorPreset.HIKING -> "Best hiking window"
        OutdoorPreset.STARGAZING -> "Best stargazing window"
        OutdoorPreset.WATER_WIND -> "Best water / wind window"
        OutdoorPreset.CUSTOM -> "Best custom window"
    }

    // MARK: - 7-day Daily Outlook & dayHourRange

    private fun buildDailyOutlook(
        gridMillis: LongArray,
        hourly: List<HourlyConsensus>,
        models: List<WeatherModel>,
        timeZone: TimeZone,
        nowMillis: Long,
        resolvedWeights: DoubleArray = DoubleArray(models.size) { 1.0 },
        isRankedModel: BooleanArray = BooleanArray(models.size) { false },
        useWeights: Boolean = false,
    ): List<DailyOutlookDay> {
        val dayBlocks = ForecastAligner.localBlocks(gridMillis, stepHours = 24, timeZone = timeZone)
        val result = ArrayList<DailyOutlookDay>(minOf(dayBlocks.size, DAILY_OUTLOOK_MAX_DAYS))

        val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val todayKey = nowCal.get(Calendar.YEAR) * 400 + nowCal.get(Calendar.DAY_OF_YEAR)
        val blockCal = Calendar.getInstance(timeZone)

        val highBuf = DoubleArray(models.size)
        val highWBuf = DoubleArray(models.size)
        val lowBuf = DoubleArray(models.size)
        val lowWBuf = DoubleArray(models.size)
        val precipTotalBuf = DoubleArray(models.size)
        val precipWBuf = DoubleArray(models.size)
        val snowRatioBuf = DoubleArray(models.size)
        val snowRatioWBuf = DoubleArray(models.size)
        val hourSnowBuf = DoubleArray(models.size)

        for (block in dayBlocks) {
            if (result.size >= DAILY_OUTLOOK_MAX_DAYS) break
            val dayHours = block.last - block.first + 1
            if (dayHours <= 0) continue

            // In non-whole-hour timezones (e.g. Asia/Kolkata +05:30, Pacific/Chatham +12:45),
            // floorToHour(nowMillis) between 00:00 and 00:29/00:44 local time starts on the previous
            // local day. Skip that 1-hour yesterday stub so days[0] is genuinely Today.
            if (result.isEmpty() && dayBlocks.size > 1) {
                blockCal.timeInMillis = gridMillis[block.last]
                val blockDayKey = blockCal.get(Calendar.YEAR) * 400 + blockCal.get(Calendar.DAY_OF_YEAR)
                if (blockDayKey < todayKey) continue
            }

            var highN = 0
            var highRankedN = 0
            var lowN = 0
            var lowRankedN = 0
            var rainTotalModels = 0
            var rainyModels = 0
            var precipN = 0
            var precipRankedN = 0
            var snowRatioN = 0
            var snowRatioRankedN = 0
            val modelSummaries = ArrayList<DailyModelSummary>(models.size)

            for (mIdx in models.indices) {
                val model = models[mIdx]
                val w = resolvedWeights[mIdx]
                val ranked = isRankedModel[mIdx]
                var tempCount = 0
                var modelMax = Double.NEGATIVE_INFINITY
                var modelMin = Double.POSITIVE_INFINITY
                var rainCount = 0
                var rainPeak = Double.NEGATIVE_INFINITY
                var precipSum = 0.0
                var snowSum = 0.0

                for (h in block) {
                    val hour = hourly[h]
                    val pt = hour.modelValues[model] ?: continue
                    pt.temperatureC?.takeIf { it.isFinite() }?.let { t ->
                        tempCount++
                        if (t > modelMax) modelMax = t
                        if (t < modelMin) modelMin = t
                    }
                    pt.effectiveRainMm?.takeIf { it.isFinite() }?.let { r ->
                        rainCount++
                        if (r > rainPeak) rainPeak = r
                    }
                    sanitizedMetricValue(pt, MetricKind.RAIN)?.takeIf { it > 0.0 }?.let { p ->
                        precipSum += p
                        val sf = snowFraction(pt.weatherCode, pt.temperatureC ?: hour.temperatureC?.median)
                        snowSum += p * sf
                    }
                }

                val hasTemp = coversDay(tempCount, dayHours)
                val hasRain = coversDay(rainCount, dayHours)
                if (hasTemp) {
                    highBuf[highN] = modelMax
                    highWBuf[highN] = w
                    highN++
                    if (ranked) highRankedN++
                    lowBuf[lowN] = modelMin
                    lowWBuf[lowN] = w
                    lowN++
                    if (ranked) lowRankedN++
                }
                if (hasRain) {
                    rainTotalModels++
                    if (isRain(rainPeak)) rainyModels++
                    precipTotalBuf[precipN] = precipSum
                    precipWBuf[precipN] = w
                    precipN++
                    if (ranked) precipRankedN++
                    if (precipSum > EPSILON) {
                        snowRatioBuf[snowRatioN] = (snowSum / precipSum).coerceIn(0.0, 1.0)
                        snowRatioWBuf[snowRatioN] = w
                        snowRatioN++
                        if (ranked) snowRatioRankedN++
                    }
                }
                if (hasTemp || hasRain) {
                    modelSummaries.add(
                        DailyModelSummary(
                            model = model,
                            lowTempC = if (hasTemp) modelMin else null,
                            highTempC = if (hasTemp) modelMax else null,
                            totalPrecipMm = if (hasRain) precipSum else null,
                            isRainy = hasRain && isRain(rainPeak),
                        )
                    )
                }
            }

            if (highN == 0 && rainTotalModels == 0) continue

            val highEnv = if (useWeights && highRankedN >= 2) {
                weightedEnvelopeFromBuffer(highBuf, highWBuf, highN)
            } else {
                envelopeFromBuffer(highBuf, highN)
            }
            val lowEnv = if (useWeights && lowRankedN >= 2) {
                weightedEnvelopeFromBuffer(lowBuf, lowWBuf, lowN)
            } else {
                envelopeFromBuffer(lowBuf, lowN)
            }
            val precipEnv = if (useWeights && precipRankedN >= 2) {
                weightedEnvelopeFromBuffer(precipTotalBuf, precipWBuf, precipN)
            } else {
                envelopeFromBuffer(precipTotalBuf, precipN)
            }
            val precipMedian = precipEnv?.median?.coerceAtLeast(0.0)
            // Outlier-resistant rain/snow split: median (or weighted consensus when >=2 ranked wet models contribute)
            // of per-wet-model snow ratios instead of unweighted sum across models.
            val snowRatio = (
                if (useWeights && snowRatioRankedN >= 2) {
                    weightedMeanFromBuffer(snowRatioBuf, snowRatioWBuf, snowRatioN, SNOW_RATIO_WEIGHTED_OUTLIER_DELTA)
                } else {
                    medianFromBuffer(snowRatioBuf, snowRatioN)
                }
                )?.coerceIn(0.0, 1.0) ?: 0.0
            val rainMm = (precipMedian ?: 0.0) * (1.0 - snowRatio)
            val snowWaterEqMm = (precipMedian ?: 0.0) * snowRatio

            val highAgreement = agreementLevel(highEnv, rainyModels, rainTotalModels)
            val lowAgreement = agreementLevel(lowEnv, rainyModels, rainTotalModels)
            val dayAgreement = weaker(highAgreement, lowAgreement) ?: AgreementLevel.LOW
            val dominantCode = dominantWeatherCode(hourly, block)

            val sparkline = ArrayList<DailySparklinePoint>(dayHours)
            for (h in block) {
                val hour = hourly[h]
                var hourSnowN = 0
                for (pt in hour.modelValues.values) {
                    val p = pt.precipitationMm?.takeIf { it.isFinite() && it > 0.0 } ?: continue
                    if (p > EPSILON && hourSnowN < hourSnowBuf.size) {
                        hourSnowBuf[hourSnowN++] = snowFraction(pt.weatherCode, pt.temperatureC ?: hour.temperatureC?.median)
                    }
                }
                val hourSnowFrac = if (hourSnowN > 0) {
                    (medianFromBuffer(hourSnowBuf, hourSnowN) ?: 0.0).coerceIn(0.0, 1.0)
                } else {
                    snowFraction(null, hour.temperatureC?.median)
                }
                sparkline.add(
                    DailySparklinePoint(
                        epochMillis = hour.epochMillis,
                        tempMedianC = hour.temperatureC?.median,
                        tempMinC = hour.temperatureC?.min,
                        tempMaxC = hour.temperatureC?.max,
                        precipMedianMm = hour.precipitationMm?.median ?: 0.0,
                        precipMaxMm = hour.precipitationMm?.max ?: 0.0,
                        snowFraction = hourSnowFrac,
                        agreement = hour.agreement,
                    )
                )
            }

            result.add(
                DailyOutlookDay(
                    dayIndex = result.size,
                    startMillis = hourly[block.first].epochMillis,
                    endMillis = hourly[block.last].epochMillis + ForecastAligner.HOUR_MILLIS,
                    firstHourIndex = block.first,
                    lastHourIndex = block.last,
                    highTempC = highEnv,
                    lowTempC = lowEnv,
                    precipitationMedianMm = precipMedian,
                    precipitationEnvelopeMm = precipEnv,
                    rainMm = rainMm,
                    snowWaterEqMm = snowWaterEqMm,
                    rainyModelCount = rainyModels,
                    totalModelCount = maxOf(rainTotalModels, highEnv?.count ?: 0),
                    agreement = dayAgreement,
                    dominantWeatherCode = dominantCode,
                    sparkline = sparkline,
                    modelSummaries = modelSummaries,
                )
            )
        }
        return result
    }

    /**
     * The day whose high and low belong next to the current temperature, and whether it is tomorrow.
     *
     * From 17:00 the warmest hours are over, and what is left of today is no longer its high: tomorrow's are shown
     * instead.
     */
    fun headlineDay(days: List<DailyOutlookDay>): Pair<DailyOutlookDay, Boolean>? {
        val today = days.firstOrNull() ?: return null
        // Tomorrow is missing when no model covers it.
        val tomorrow = days.getOrNull(1)?.takeIf { it.firstHourIndex == today.lastHourIndex + 1 }
        val hoursLeft = today.lastHourIndex - today.firstHourIndex + 1
        return if (hoursLeft < 8 && tomorrow != null) tomorrow to true else today to false
    }

    /**
     * Exact hour index range in [ComparisonData.hourly] for inspecting [dayIndex] in charts/tables.
     *
     * Late-evening "Today" with fewer than 6 hours left expands to the next 24 hours so the chart
     * stays readable; full days include the next midnight hour when available.
     */
    fun dayHourRange(comparison: ComparisonData, dayIndex: Int): IntRange {
        val total = comparison.hourly.size
        if (total == 0) return IntRange.EMPTY
        val day = comparison.days.firstOrNull { it.dayIndex == dayIndex }
            ?: comparison.days.getOrNull(dayIndex)
            ?: return 0 until minOf(24, total)

        val lower = day.firstHourIndex.coerceIn(0, total - 1)
        val span = (day.lastHourIndex - day.firstHourIndex + 1).coerceAtLeast(1)
        if (day.dayIndex == 0 && span < 6) {
            return lower until minOf(lower + 24, total)
        }
        val upper = (day.lastHourIndex + 1).coerceIn(lower, total - 1)
        return lower..upper
    }

    // MARK: - 24h Rain Timeline

    /** Builds the 24-hour per-model rain timeline and headline in [timeZone]. */
    fun buildRainTimeline(
        hourly: List<HourlyConsensus>,
        models: List<WeatherModel>,
        timeZone: TimeZone,
        clockFormat: ClockFormat = ClockFormat.H24,
    ): RainTimeline? {
        val hourCount = minOf(hourly.size, RAIN_TIMELINE_HOURS)
        if (hourCount == 0 || models.isEmpty()) return null

        val rows = ArrayList<RainTimelineRow>(models.size)
        for (model in models) {
            var hasAny = false
            var isRainy = false
            val amounts = ArrayList<Double?>(hourCount)
            for (h in 0 until hourCount) {
                val amount = hourly[h].modelValues[model]?.effectiveRainMm
                if (amount != null) {
                    hasAny = true
                    if (isRain(amount)) isRainy = true
                }
                amounts.add(amount)
            }
            if (hasAny) {
                rows.add(RainTimelineRow(model = model, hourlyAmountsMm = amounts, isRainy = isRainy))
            }
        }
        if (rows.isEmpty()) return null

        val isDry = rows.none { it.isRainy }
        val headline = buildRainTimelineHeadline(rows, hourly, hourCount, timeZone, clockFormat)
        val totals24h = if (isDry) null else computePrecipitationTotals24h(hourly, models, hourCount)

        return RainTimeline(
            startMillis = hourly[0].epochMillis,
            hourCount = hourCount,
            rows = rows,
            headline = headline,
            isDry = isDry,
            totals24h = totals24h,
        )
    }

    /**
     * Classifies an hourly precipitation point's frozen/snow fraction in `[0.0, 1.0]` using
     * WMO weather codes when present (including 68/69 sleet) and a physical near-freezing
     * temperature ramp (`0°C..2°C`) otherwise — matching `mac-companion/Sources/Core/RainTimeline.swift`.
     */
    fun snowFraction(weatherCode: Int?, temperatureC: Double?): Double {
        val safeTemp = temperatureC?.takeIf { it.isFinite() }
        if (weatherCode != null) {
            when (weatherCode) {
                in 71..77, 85, 86 -> return 1.0
                56, 57, 66, 67, 68, 69 -> return 0.5
                in 51..55, in 61..65, in 80..82, in 95..99 -> {
                    return if (safeTemp != null && safeTemp <= 0.0) 0.5 else 0.0
                }
            }
        }
        val t = safeTemp ?: return 0.0
        return when {
            t <= 0.0 -> 1.0
            t >= 2.0 -> 0.0
            else -> (2.0 - t) / 2.0
        }
    }

    /**
     * Computes 24-hour accumulated rainfall vs snowfall (liquid water equivalent) across models
     * using exact hourly `precipitationMm` sums (never double-counting 3-hour spread steps).
     */
    fun computePrecipitationTotals24h(
        hourly: List<HourlyConsensus>,
        models: List<WeatherModel>,
        hourCount: Int = minOf(hourly.size, RAIN_TIMELINE_HOURS),
    ): PrecipitationTotals24h? {
        val count = minOf(hourCount, hourly.size)
        if (count <= 0 || models.isEmpty()) return null

        data class ModelAccum(val hoursCovered: Int, val totalMm: Double, val snowRatio: Double?)
        val accums = ArrayList<ModelAccum>(models.size)

        for (model in models) {
            var covered = 0
            var totalMm = 0.0
            var snowMm = 0.0
            for (h in 0 until count) {
                val pt = hourly[h].modelValues[model] ?: continue
                val precip = sanitizedMetricValue(pt, MetricKind.RAIN) ?: continue
                covered++
                if (precip > 0.0) {
                    totalMm += precip
                    val sf = snowFraction(pt.weatherCode, pt.temperatureC ?: hourly[h].temperatureC?.median)
                    snowMm += precip * sf
                }
            }
            if (covered > 0) {
                val ratio = if (totalMm > EPSILON) (snowMm / totalMm).coerceIn(0.0, 1.0) else null
                accums.add(ModelAccum(covered, totalMm, ratio))
            }
        }
        if (accums.isEmpty()) return null

        // Prefer models covering >= 75% of the window so a truncated short-horizon cache doesn't drag totals down.
        val wellCovered = accums.filter { coversDay(it.hoursCovered, count) }
        val chosen = if (wellCovered.isNotEmpty()) wellCovered else accums

        val env = envelope(chosen.map { it.totalMm }) ?: return null
        if (env.median < 0.05 && env.max < 0.2) return null

        val wetSnowRatios = chosen.mapNotNull { it.snowRatio }
        val snowRatio = (median(wetSnowRatios) ?: 0.0).coerceIn(0.0, 1.0)
        val rainMm = env.median * (1.0 - snowRatio)
        val snowWaterEqMm = env.median * snowRatio
        return PrecipitationTotals24h(
            medianTotalMm = env.median,
            minTotalMm = env.min,
            maxTotalMm = env.max,
            rainMm = rainMm,
            snowWaterEqMm = snowWaterEqMm,
            modelCount = env.count,
        )
    }

    /**
     * Groups consecutive rainy hour indices (`>= 0.1 mm`) in [row] into inclusive [IntRange] periods.
     */
    fun rainyPeriods(row: RainTimelineRow): List<IntRange> {
        val periods = ArrayList<IntRange>()
        var start = -1
        for (i in row.hourlyAmountsMm.indices) {
            val amount = row.hourlyAmountsMm[i]
            if (amount != null && isRain(amount)) {
                if (start < 0) start = i
            } else if (start >= 0) {
                periods.add(start until i)
                start = -1
            }
        }
        if (start >= 0) {
            periods.add(start until row.hourlyAmountsMm.size)
        }
        return periods
    }

    private fun buildRainTimelineHeadline(
        rows: List<RainTimelineRow>,
        hourly: List<HourlyConsensus>,
        hourCount: Int,
        timeZone: TimeZone,
        clockFormat: ClockFormat,
    ): String {
        val totalRows = rows.size
        val rainyRows = rows.count { it.isRainy }
        if (totalRows == 1) {
            if (rainyRows == 0) return "No rain expected in the next $hourCount h"
            val firstRainHour = rows[0].hourlyAmountsMm.indexOfFirst { it != null && isRain(it) }
            return if (firstRainHour <= 0) {
                "Rain expected now"
            } else {
                val timeText = Formatters.formatClockTime(hourly[firstRainHour].epochMillis, timeZone, clockFormat, Locale.US)
                "Rain expected from $timeText"
            }
        }

        if (rainyRows == 0) return "No model sees rain in the next $hourCount h"

        var firstMajorityHour = -1
        for (h in 0 until hourCount) {
            var reporting = 0
            var rainy = 0
            for (row in rows) {
                val amt = row.hourlyAmountsMm[h] ?: continue
                reporting++
                if (isRain(amt)) rainy++
            }
            if (reporting > 0 && rainy * 2 >= reporting) {
                firstMajorityHour = h
                break
            }
        }

        if (firstMajorityHour == 0) {
            return "At least half of models see rain now"
        }
        if (firstMajorityHour > 0) {
            val timeText = Formatters.formatClockTime(hourly[firstMajorityHour].epochMillis, timeZone, clockFormat, Locale.US)
            return "At least half of models see rain from $timeText"
        }
        return if (rainyRows * 2 >= totalRows) {
            "$rainyRows of $totalRows models see rain, not at the same time"
        } else {
            "$rainyRows of $totalRows models see rain"
        }
    }

    private fun buildSummaryHeadline(
        hourly: List<HourlyConsensus>,
        models: List<WeatherModel>,
        timeZone: TimeZone,
    ): String {
        val current = hourly.firstOrNull() ?: return "No forecast data"
        if (models.size < 2) {
            return if (models.size == 1) "Single model (${models[0].shortName})" else "No forecast data"
        }

        val lookahead = minOf(hourly.size, SUMMARY_RAIN_OUTLOOK_HOURS)
        var rainModels = 0
        var totalRainReporting = 0
        val firstRainHours = ArrayList<Int>(models.size)

        for (model in models) {
            var hasRainData = false
            var firstRain = -1
            for (h in 0 until lookahead) {
                val amt = hourly[h].modelValues[model]?.effectiveRainMm ?: continue
                hasRainData = true
                if (firstRain < 0 && isRain(amt)) {
                    firstRain = h
                }
            }
            if (hasRainData) {
                totalRainReporting++
                if (firstRain >= 0) {
                    rainModels++
                    firstRainHours.add(firstRain)
                }
            }
        }

        if (totalRainReporting > 0 && rainModels > 0 && rainModels * 2 >= totalRainReporting) {
            firstRainHours.sort()
            val medianStartHour = firstRainHours[(firstRainHours.size - 1) / 2]
            return if (medianStartHour == 0) {
                "$rainModels/$totalRainReporting models see rain now"
            } else {
                val timeText = Formatters.formatClockTime(
                    hourly[medianStartHour].epochMillis,
                    timeZone,
                    ClockFormat.H24,
                    Locale.US,
                )
                "$rainModels/$totalRainReporting models see rain from $timeText"
            }
        }

        return when (current.agreement) {
            AgreementLevel.HIGH -> "Models agree"
            AgreementLevel.MEDIUM -> "Moderate model spread"
            AgreementLevel.LOW -> "Models disagree"
        }
    }

    // MARK: - Background divergence alert detection

    /**
     * Detects significant model divergence over the next 36 hours for background notifications.
     * Priority: rain splits (3 h window) -> gust splits (±2 h tolerance) -> daytime temperature splits.
     *
     * Returns a concise notification message or null if models do not cross the alert thresholds.
     */
    fun detectDivergenceAlert(
        comparison: ComparisonData,
        strict: Boolean = false,
        rainThresholdMm: Double = if (strict) 6.0 else 3.0,
        tempSpreadThresholdC: Double = if (strict) 7.0 else 5.0,
        tempUnit: io.github.brunoalumn.skysplit.core.model.TempUnit = io.github.brunoalumn.skysplit.core.model.TempUnit.CELSIUS,
        windUnit: io.github.brunoalumn.skysplit.core.model.WindUnit = io.github.brunoalumn.skysplit.core.model.WindUnit.KMH,
        precipUnit: io.github.brunoalumn.skysplit.core.model.PrecipUnit = io.github.brunoalumn.skysplit.core.model.PrecipUnit.MM,
        clockFormat: ClockFormat = ClockFormat.H24,
        nowMillis: Long? = null,
        locale: Locale = Locale.US,
    ): String? {
        if (comparison.models.size < 2 || comparison.hourly.isEmpty()) return null
        val startIdx = if (nowMillis != null) {
            comparison.hourly.indexOfFirst { it.epochMillis + ForecastAligner.HOUR_MILLIS > nowMillis }
                .takeIf { it >= 0 } ?: return null
        } else {
            0
        }
        val timeZone = ForecastAligner.resolveTimeZone(comparison.city.timeZoneId)

        val resolvedRainMm = if (rainThresholdMm.isFinite()) rainThresholdMm.coerceAtLeast(0.5) else if (strict) 6.0 else 3.0
        val resolvedTempC = if (tempSpreadThresholdC.isFinite()) tempSpreadThresholdC.coerceAtLeast(1.5) else if (strict) 7.0 else 5.0
        val quietShare = if (strict) 0.5 else 0.4
        val gustThresholdMs = (if (strict) 75.0 else 55.0) / KMH_PER_MS

        val lookaheadEnd = minOf(comparison.hourly.size, startIdx + DIVERGENCE_LOOKAHEAD_HOURS)

        // 1. Rain split (3-hour rolling total)
        detectRainAlert(comparison, startIdx, lookaheadEnd, resolvedRainMm, quietShare, timeZone, precipUnit, clockFormat, locale)
            ?.let { return it }

        // 2. Wind gust split (±2h tolerance window)
        detectGustAlert(comparison, startIdx, lookaheadEnd, gustThresholdMs, quietShare, timeZone, windUnit, clockFormat, locale)
            ?.let { return it }

        // 3. Daytime (07:00..22:00 local) temperature split
        return detectTemperatureAlert(comparison, startIdx, lookaheadEnd, resolvedTempC, timeZone, tempUnit, clockFormat, locale)
    }

    /**
     * Returns true when [epochMillis] falls inside the quiet-hours window `[startHour, endHour)` in [timeZone].
     * Supports overnight wrap-around windows (e.g., 22:00 -> 07:00) and same-day windows (e.g., 13:00 -> 15:00).
     * When `startHour == endHour`, quiet hours are considered empty and return false.
     */
    fun isInQuietHours(
        epochMillis: Long,
        startHour: Int,
        endHour: Int,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Boolean {
        val start = ((startHour % 24) + 24) % 24
        val end = ((endHour % 24) + 24) % 24
        if (start == end) return false
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = epochMillis }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        return if (start < end) {
            hour in start until end
        } else {
            hour >= start || hour < end
        }
    }

    /**
     * Produces a concise notification message when rain is expected to begin within the next 2 hours,
     * matching the inline nowcast chip and macOS `UNUserNotificationCenter` rules.
     */
    fun detectRainStartingAlert(
        comparison: ComparisonData,
        nowMillis: Long,
        radarStartMillis: Long? = null,
        radarPeakRateMmH: Double? = null,
        clockFormat: ClockFormat = ClockFormat.H24,
    ): String? {
        val nowcast = rainApproachingNowcast(
            hourly = comparison.hourly,
            nowMillis = nowMillis,
            radarStartMillis = radarStartMillis,
            radarPeakRateMmH = radarPeakRateMmH,
        ) ?: return null
        val timeZone = ForecastAligner.resolveTimeZone(comparison.city.timeZoneId)
        val countdown = formatNowcastCountdown(
            minutesUntilStart = nowcast.minutesUntilStart,
            approximate = nowcast.source == RainNowcastSource.MODELS,
        )
        val clock = Formatters.formatClockTime(nowcast.startMillis, timeZone, clockFormat, Locale.US)
        val parts = ArrayList<String>(3)
        parts.add("Rain starting $countdown ($clock)")
        if (nowcast.totalModelCount > 0) {
            parts.add("${nowcast.rainyModelCount}/${nowcast.totalModelCount} models")
        }
        if (nowcast.intensityTier != RainIntensityTier.LIGHT) {
            parts.add(nowcast.intensityTier.label)
        }
        return parts.joinToString(" · ")
    }

    private fun detectRainAlert(
        comparison: ComparisonData,
        startIdx: Int,
        lookaheadEnd: Int,
        rainThresholdMm: Double,
        quietShare: Double,
        timeZone: TimeZone,
        precipUnit: io.github.brunoalumn.skysplit.core.model.PrecipUnit,
        clockFormat: ClockFormat,
        locale: Locale,
    ): String? {
        val lastStart = lookaheadEnd - DIVERGENCE_RAIN_WINDOW_HOURS
        if (lastStart < startIdx) return null

        var bestPeakMm = -1.0
        var bestMessage: String? = null

        for (start in startIdx..lastStart) {
            var wettestModel: WeatherModel? = null
            var wettestTotal = -1.0
            var reporting = 0
            val dryModels = ArrayList<WeatherModel>()

            for (model in comparison.models) {
                var sum = 0.0
                var complete = true
                for (h in start until start + DIVERGENCE_RAIN_WINDOW_HOURS) {
                    val amt = comparison.hourly[h].modelValues[model]?.let { sanitizedMetricValue(it, MetricKind.RAIN) }
                    if (amt == null) {
                        complete = false
                        break
                    }
                    sum += amt
                }
                if (!complete) continue
                reporting++
                if (sum > wettestTotal) {
                    wettestTotal = sum
                    wettestModel = model
                }
                if (sum < DIVERGENCE_DRY_THRESHOLD_MM - EPSILON) {
                    dryModels.add(model)
                }
            }

            if (reporting < 2 || wettestModel == null) continue
            if (wettestTotal < rainThresholdMm - EPSILON) continue
            if (dryModels.size < reporting * quietShare - EPSILON) continue

            if (wettestTotal > bestPeakMm) {
                bestPeakMm = wettestTotal
                var peakHourIdx = start
                var peakHourAmt = -1.0
                for (h in start until start + DIVERGENCE_RAIN_WINDOW_HOURS) {
                    val amt = comparison.hourly[h].modelValues[wettestModel]?.precipitationMm ?: 0.0
                    if (amt > peakHourAmt) {
                        peakHourAmt = amt
                        peakHourIdx = h
                    }
                }
                val whenText = formatAlertTime(comparison.hourly[peakHourIdx].epochMillis, timeZone, clockFormat, locale)
                val rainText = Formatters.formatPrecipitation(wettestTotal, unit = precipUnit, locale = locale)
                val dryText = formatModelList(dryModels, reporting)
                bestMessage = "$whenText · ${wettestModel.shortName} sees $rainText rain vs $dryText dry"
            }
        }
        return bestMessage
    }

    private fun detectGustAlert(
        comparison: ComparisonData,
        startIdx: Int,
        lookaheadEnd: Int,
        gustThresholdMs: Double,
        quietShare: Double,
        timeZone: TimeZone,
        windUnit: io.github.brunoalumn.skysplit.core.model.WindUnit,
        clockFormat: ClockFormat,
        locale: Locale,
    ): String? {
        var bestGustMs = -1.0
        var bestMessage: String? = null
        val totalHours = comparison.hourly.size

        for (i in startIdx until lookaheadEnd) {
            val winStart = (i - DIVERGENCE_GUST_TOLERANCE_HOURS).coerceAtLeast(0)
            val winEnd = (i + DIVERGENCE_GUST_TOLERANCE_HOURS).coerceAtMost(totalHours - 1)
            val winSize = winEnd - winStart + 1

            var strongestModel: WeatherModel? = null
            var strongestAtHour = -1.0
            var reporting = 0
            val calmModels = ArrayList<WeatherModel>()

            for (model in comparison.models) {
                var maxInWin = -1.0
                var count = 0
                for (h in winStart..winEnd) {
                    val g = comparison.hourly[h].modelValues[model]?.windGustsMs?.takeIf { it.isFinite() && it >= 0.0 } ?: continue
                    count++
                    if (g > maxInWin) maxInWin = g
                }
                if (count < winSize) continue
                reporting++
                val atHour = comparison.hourly[i].modelValues[model]?.windGustsMs?.takeIf { it.isFinite() && it >= 0.0 }
                if (atHour != null && atHour > strongestAtHour) {
                    strongestAtHour = atHour
                    strongestModel = model
                }
                if (maxInWin <= DIVERGENCE_CALM_GUSTS_MS + EPSILON) {
                    calmModels.add(model)
                }
            }

            if (reporting < 2 || strongestModel == null) continue
            if (strongestAtHour < gustThresholdMs - EPSILON) continue
            if (calmModels.size < reporting * quietShare - EPSILON) continue

            if (strongestAtHour > bestGustMs) {
                bestGustMs = strongestAtHour
                val whenText = formatAlertTime(comparison.hourly[i].epochMillis, timeZone, clockFormat, locale)
                val gustText = Formatters.formatWindSpeed(strongestAtHour, windUnit, locale = locale)
                val calmText = formatModelList(calmModels, reporting)
                bestMessage = "$whenText · ${strongestModel.shortName} sees $gustText gusts vs $calmText calm"
            }
        }
        return bestMessage
    }

    private fun detectTemperatureAlert(
        comparison: ComparisonData,
        startIdx: Int,
        lookaheadEnd: Int,
        tempThresholdC: Double,
        timeZone: TimeZone,
        tempUnit: io.github.brunoalumn.skysplit.core.model.TempUnit,
        clockFormat: ClockFormat,
        locale: Locale,
    ): String? {
        val calendar = Calendar.getInstance(timeZone)
        var bestSpread = -1.0
        var bestMessage: String? = null

        for (i in startIdx until lookaheadEnd) {
            val hour = comparison.hourly[i]
            calendar.timeInMillis = hour.epochMillis
            val minuteOfDay = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
            if (minuteOfDay !in (7 * 60)..(22 * 60)) continue

            var highModel: WeatherModel? = null
            var highVal = Double.NEGATIVE_INFINITY
            var lowModel: WeatherModel? = null
            var lowVal = Double.POSITIVE_INFINITY
            var count = 0

            for (model in comparison.models) {
                val t = hour.modelValues[model]?.temperatureC?.takeIf { it.isFinite() } ?: continue
                count++
                if (t > highVal) {
                    highVal = t
                    highModel = model
                }
                if (t < lowVal) {
                    lowVal = t
                    lowModel = model
                }
            }

            if (count < 2 || highModel == null || lowModel == null) continue
            val spread = highVal - lowVal
            if (spread < tempThresholdC - EPSILON) continue

            if (spread > bestSpread) {
                bestSpread = spread
                val whenText = formatAlertTime(hour.epochMillis, timeZone, clockFormat, locale)
                val highText = Formatters.formatTemperature(highVal, unit = tempUnit, locale = locale)
                val lowText = Formatters.formatTemperature(lowVal, unit = tempUnit, locale = locale)
                bestMessage = "$whenText · ${highModel.shortName} $highText vs ${lowModel.shortName} $lowText"
            }
        }
        return bestMessage
    }

    private fun formatAlertTime(
        epochMillis: Long,
        timeZone: TimeZone,
        clockFormat: ClockFormat = ClockFormat.H24,
        locale: Locale = Locale.US,
    ): String {
        val day = Formatters.formatDayName(epochMillis, timeZone, dayIndex = null, full = false, locale = locale)
        val clock = Formatters.formatClockTime(epochMillis, timeZone, clockFormat, locale)
        return "$day $clock"
    }

    private fun formatModelList(models: List<WeatherModel>, total: Int): String = when {
        models.isEmpty() || models.size > 3 -> "${models.size} of $total models"
        models.size == 1 -> models[0].shortName
        else -> "${models.dropLast(1).joinToString(", ") { it.shortName }} & ${models.last().shortName}"
    }

    // MARK: - Low-allocation internal helpers

    private fun medianFromBuffer(buffer: DoubleArray, count: Int): Double? {
        if (count <= 0) return null
        var validCount = 0
        for (i in 0 until count) {
            val v = buffer[i]
            if (v.isFinite()) buffer[validCount++] = v
        }
        if (validCount <= 0) return null
        if (validCount == 1) return buffer[0]
        buffer.sort(0, validCount)
        val mid = validCount / 2
        return if (validCount % 2 == 1) buffer[mid] else (buffer[mid - 1] + buffer[mid]) / 2.0
    }

    private fun envelopeFromBuffer(buffer: DoubleArray, count: Int): MetricEnvelope? {
        if (count <= 0) return null
        var validCount = 0
        for (i in 0 until count) {
            val v = buffer[i]
            if (v.isFinite()) buffer[validCount++] = v
        }
        if (validCount <= 0) return null
        if (validCount == 1) {
            val v = buffer[0]
            return MetricEnvelope(median = v, min = v, max = v, spread = 0.0, count = 1)
        }
        buffer.sort(0, validCount)
        val min = buffer[0]
        val max = buffer[validCount - 1]
        val mid = validCount / 2
        val median = if (validCount % 2 == 1) buffer[mid] else (buffer[mid - 1] + buffer[mid]) / 2.0
        val spread = (max - min).let { if (it.isFinite()) it.coerceAtLeast(0.0) else 0.0 }
        return MetricEnvelope(
            median = median,
            min = min,
            max = max,
            spread = spread,
            count = validCount,
        )
    }

    internal fun weightedMean(
        pairs: List<Pair<Double, Double>>,
        minOutlierDelta: Double = DEFAULT_WEIGHTED_OUTLIER_DELTA,
    ): Double? {
        if (pairs.isEmpty()) return null
        val values = DoubleArray(pairs.size) { pairs[it].first }
        val weights = DoubleArray(pairs.size) { pairs[it].second }
        return weightedMeanFromBuffer(values, weights, pairs.size, minOutlierDelta)
    }

    internal fun weightedEnvelope(
        pairs: List<Pair<Double, Double>>,
        minOutlierDelta: Double = DEFAULT_WEIGHTED_OUTLIER_DELTA,
    ): MetricEnvelope? {
        if (pairs.isEmpty()) return null
        val values = DoubleArray(pairs.size) { pairs[it].first }
        val weights = DoubleArray(pairs.size) { pairs[it].second }
        return weightedEnvelopeFromBuffer(values, weights, pairs.size, minOutlierDelta)
    }

    private fun weightedMeanFromBuffer(
        values: DoubleArray,
        weights: DoubleArray,
        count: Int,
        minOutlierDelta: Double = DEFAULT_WEIGHTED_OUTLIER_DELTA,
    ): Double? {
        if (count <= 0) return null
        var validCount = 0
        var posWeightCount = 0
        for (i in 0 until count) {
            val v = values[i]
            if (!v.isFinite()) continue
            val w = weights[i]
            values[validCount] = v
            weights[validCount] = w
            validCount++
            if (w.isFinite() && w > 0.0) {
                posWeightCount++
            }
        }
        if (validCount <= 0) return null
        if (validCount == 1) return values[0]

        // MAD-gated outlier suppression (exact parity with Swift Core): when >= 3 positive-weight models
        // contribute, exclude rogue extreme outliers (|v - median| > max(3.5 * 1.4826 * MAD, minOutlierDelta))
        // as long as >= 2 inliers remain.
        if (posWeightCount >= 3) {
            val posVals = DoubleArray(posWeightCount)
            val posWeights = DoubleArray(posWeightCount)
            var p = 0
            for (i in 0 until validCount) {
                val w = weights[i]
                if (w.isFinite() && w > 0.0) {
                    posVals[p] = values[i]
                    posWeights[p] = w
                    p++
                }
            }
            val sortedVals = posVals.copyOf()
            val unweightedMed = medianFromBuffer(sortedVals, posWeightCount)
            if (unweightedMed != null && unweightedMed.isFinite()) {
                val devs = DoubleArray(posWeightCount) { idx -> kotlin.math.abs(posVals[idx] - unweightedMed) }
                val mad = medianFromBuffer(devs, posWeightCount) ?: 0.0
                val safeMinDelta = if (minOutlierDelta.isFinite() && minOutlierDelta > 0.0) {
                    minOutlierDelta
                } else {
                    DEFAULT_WEIGHTED_OUTLIER_DELTA
                }
                val cutoff = maxOf(3.5 * 1.4826 * mad, safeMinDelta)
                var inlierCount = 0
                var inlierWeightedSum = 0.0
                var inlierWeightTotal = 0.0
                for (i in 0 until posWeightCount) {
                    if (kotlin.math.abs(posVals[i] - unweightedMed) <= cutoff + 1e-9) {
                        inlierCount++
                        inlierWeightedSum += posVals[i] * posWeights[i]
                        inlierWeightTotal += posWeights[i]
                    }
                }
                if (inlierCount >= 2 && inlierWeightTotal > 0.0 && inlierWeightTotal.isFinite()) {
                    val result = inlierWeightedSum / inlierWeightTotal
                    if (result.isFinite()) return result
                }
            }
        }

        var weightedSum = 0.0
        var weightTotal = 0.0
        for (i in 0 until validCount) {
            val w = weights[i]
            if (w.isFinite() && w > 0.0) {
                weightedSum += values[i] * w
                weightTotal += w
            }
        }
        if (weightTotal > 0.0 && weightTotal.isFinite()) {
            val result = weightedSum / weightTotal
            if (result.isFinite()) return result
        }
        return medianFromBuffer(values, validCount)
    }

    private fun weightedEnvelopeFromBuffer(
        values: DoubleArray,
        weights: DoubleArray,
        count: Int,
        minOutlierDelta: Double = DEFAULT_WEIGHTED_OUTLIER_DELTA,
    ): MetricEnvelope? {
        if (count <= 0) return null
        var validCount = 0
        for (i in 0 until count) {
            val v = values[i]
            if (v.isFinite()) {
                values[validCount] = v
                weights[validCount] = weights[i]
                validCount++
            }
        }
        if (validCount <= 0) return null
        if (validCount == 1) {
            val v = values[0]
            return MetricEnvelope(median = v, min = v, max = v, spread = 0.0, count = 1, unweightedMedian = v)
        }
        val weighted = weightedMeanFromBuffer(values, weights, validCount, minOutlierDelta)
        values.sort(0, validCount)
        val min = values[0]
        val max = values[validCount - 1]
        val mid = validCount / 2
        val unweighted = if (validCount % 2 == 1) values[mid] else (values[mid - 1] + values[mid]) / 2.0
        val spread = (max - min).let { if (it.isFinite()) it.coerceAtLeast(0.0) else 0.0 }
        return MetricEnvelope(
            median = weighted ?: unweighted,
            min = min,
            max = max,
            spread = spread,
            count = validCount,
            unweightedMedian = unweighted,
        )
    }

    private fun averageWindDirection(directions: DoubleArray, speeds: DoubleArray, count: Int): Double? {
        if (count <= 0) return null
        var validCount = 0
        var anyPositiveSpeed = false
        for (i in 0 until count) {
            val d = directions[i]
            val s = speeds[i]
            if (!d.isFinite() || !s.isFinite()) continue
            val clampedSpeed = s.coerceAtLeast(0.0)
            if (clampedSpeed > 0.0) anyPositiveSpeed = true
            validCount++
        }
        if (validCount == 0) return null
        var x = 0.0
        var y = 0.0
        for (i in 0 until count) {
            val d = directions[i]
            val s = speeds[i]
            if (!d.isFinite() || !s.isFinite()) continue
            val weight = if (anyPositiveSpeed) s.coerceAtLeast(0.0) else 1.0
            val rad = d * DEG_TO_RAD
            x += cos(rad) * weight
            y += sin(rad) * weight
        }
        if (!x.isFinite() || !y.isFinite() || x * x + y * y < 1e-9) return null
        return ForecastAligner.positiveMod(atan2(y, x) / DEG_TO_RAD, 360.0)
    }

    private fun weaker(a: AgreementLevel?, b: AgreementLevel?): AgreementLevel? {
        if (a == null) return b
        if (b == null) return a
        return if (agreementRank(a) <= agreementRank(b)) a else b
    }

    private fun agreementRank(level: AgreementLevel): Int = when (level) {
        AgreementLevel.LOW -> 0
        AgreementLevel.MEDIUM -> 1
        AgreementLevel.HIGH -> 2
    }

    private fun coversDay(count: Int, dayHours: Int): Boolean {
        return count > 0 && count.toDouble() >= dayHours.toDouble() * DAILY_MIN_COVERAGE - EPSILON
    }

    private fun dominantWeatherCode(hourly: List<HourlyConsensus>, range: IntRange): Int? {
        val counts = HashMap<Int, Int>()
        var bestCode: Int? = null
        var bestCount = 0
        // Prefer daytime weather codes if present; fall back to all hours.
        for (preferDay in intArrayOf(1, 0)) {
            counts.clear()
            bestCode = null
            bestCount = 0
            for (h in range) {
                val hour = hourly[h]
                if (preferDay == 1 && !hour.isDaylight) continue
                for (pt in hour.modelValues.values) {
                    val code = pt.weatherCode ?: continue
                    val nextCount = (counts[code] ?: 0) + 1
                    counts[code] = nextCount
                    if (nextCount > bestCount || (nextCount == bestCount && (bestCode == null || code > bestCode))) {
                        bestCount = nextCount
                        bestCode = code
                    }
                }
            }
            if (bestCode != null) return bestCode
        }
        return null
    }
}
