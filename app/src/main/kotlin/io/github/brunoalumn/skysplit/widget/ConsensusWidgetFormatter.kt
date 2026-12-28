package io.github.brunoalumn.skysplit.widget

import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import java.util.Locale
import kotlin.math.roundToInt

/** Semantic indicator tone for the home-screen consensus widget. */
enum class WidgetAgreementTone {
    HIGH,
    MEDIUM,
    LOW,
    NEUTRAL,
}

/**
 * Immutable, UI-framework-free display snapshot rendered into [android.widget.RemoteViews].
 */
data class WidgetDisplayModel(
    val isPlaceholder: Boolean,
    val cityName: String,
    val temperatureText: String,
    val spreadText: String?,
    val agreementLevel: AgreementLevel?,
    val agreementTone: WidgetAgreementTone,
    val agreementText: String,
    val rainOutlookText: String?,
    val isRainLikely: Boolean,
    val highLowText: String?,
    val updatedText: String,
    val modelCountText: String?,
    val contentDescription: String,
    val isStale: Boolean = false,
    val cityId: String? = null,
) {
    /** Compact spread + agreement line (e.g. `"±0.8° · High"` or `"ECMWF"` for a single model). */
    val badgeText: String
        get() = listOfNotNull(
            spreadText?.takeIf { it.isNotBlank() },
            agreementText.takeIf { it.isNotBlank() },
        ).joinToString(" · ")

    /** Header updated label highlighting staleness explicitly when cached data is old. */
    fun headerUpdatedText(compact: Boolean = false): String = when {
        isPlaceholder -> updatedText
        isStale && compact -> "Cached"
        isStale && updatedText.isNotBlank() -> "Cached · $updatedText"
        isStale -> "Cached"
        else -> updatedText
    }
}

/** Responsive typography & visibility decisions for narrow/short cells and 2x system font. */
data class ConsensusWidgetLayoutSpec(
    val tempTextSizeSp: Float,
    val badgeTextSizeSp: Float,
    val showUpdatedInHeader: Boolean,
    val showFooter: Boolean,
    val showModelCount: Boolean,
    val headerTextSizeSp: Float = 13f,
    val updatedTextSizeSp: Float = 11f,
    val footerTextSizeSp: Float = 11f,
    val showRainOutlook: Boolean = true,
    val useCompactStaleBadge: Boolean = false,
)

/** Responsive typography & chart visibility decisions for the sparkline widget. */
data class SparklineWidgetLayoutSpec(
    val cityTextSizeSp: Float,
    val horizonTextSizeSp: Float,
    val tempTextSizeSp: Float,
    val badgeTextSizeSp: Float,
    val rainTextSizeSp: Float,
    val isCompactWidth: Boolean,
    val showRainLine: Boolean,
    val showChart: Boolean,
    val chartWidthDp: Int,
    val chartHeightDp: Int,
)

/**
 * Pure, JVM-testable formatter turning cached forecast state into a [WidgetDisplayModel].
 */
object ConsensusWidgetFormatter {

    private const val DEFAULT_TITLE = "Skysplit"
    private const val PLACEHOLDER_TEMP = "--°"
    private const val PLACEHOLDER_BADGE = "Tap to load"
    private const val PLACEHOLDER_SUBTITLE = "No cached forecast"
    internal const val STALE_THRESHOLD_MILLIS = 90L * 60_000L
    internal const val FUTURE_TIMESTAMP_TOLERANCE_MILLIS = 5L * 60_000L
    internal const val MIN_SPARKLINE_CHART_HEIGHT_DP = 44
    private const val SPARKLINE_COMPACT_WIDTH_THRESHOLD_DP = 210

    /**
     * Computes `nowMillis - lastUpdatedMillis` safely without signed Long overflow.
     * Returns null when [lastUpdatedMillis] is non-positive or subtraction would overflow.
     */
    internal fun safeAgeMillis(nowMillis: Long, lastUpdatedMillis: Long): Long? {
        if (lastUpdatedMillis <= 0L) return null
        if (nowMillis >= 0L && lastUpdatedMillis > Long.MAX_VALUE - FUTURE_TIMESTAMP_TOLERANCE_MILLIS && lastUpdatedMillis > nowMillis) {
            return null
        }
        val diff = nowMillis - lastUpdatedMillis
        if (nowMillis < 0L && lastUpdatedMillis > 0L && diff > 0L) return null
        return diff
    }

    fun computeLayoutSpec(
        minWidthDp: Int,
        minHeightDp: Int,
        fontScale: Float,
        model: WidgetDisplayModel,
    ): ConsensusWidgetLayoutSpec {
        val isCompactHeight = minHeightDp in 1 until 95
        val isVeryShort = minHeightDp in 1 until 70
        val isCompactWidth = minWidthDp in 1 until 190
        val isVeryNarrow = minWidthDp in 1 until 145
        val safeFontScale = if (fontScale.isFinite()) fontScale.coerceIn(0.85f, 2.5f) else 1f
        // Dampen sp under high font scales (> 1.25x) so 2x system font stays crisp without clipping in fixed home-screen cells.
        val fontDampen = if (safeFontScale > 1.25f) {
            (1.25f / safeFontScale).coerceAtLeast(0.58f)
        } else {
            1f
        }
        val baseTempSp = when {
            isVeryShort || isVeryNarrow -> 24f
            isCompactHeight || isCompactWidth -> 28f
            minHeightDp in 95 until 122 -> 32f
            else -> 36f
        }
        val baseBadgeSp = if (isVeryNarrow) 11f else 12f
        val baseHeaderSp = if (isVeryNarrow) 12f else 13f
        val baseUpdatedSp = if (isVeryNarrow) 10.5f else 11f
        val baseFooterSp = 11f

        val showUpdated = !model.isPlaceholder && (model.updatedText.isNotBlank() || model.isStale) &&
            (!isCompactWidth || model.isStale)
        val showFooter = !isCompactHeight && !model.isPlaceholder &&
            (!model.highLowText.isNullOrBlank() || !model.modelCountText.isNullOrBlank())
        val showModelCount = showFooter && !isCompactWidth && !model.modelCountText.isNullOrBlank()
        // On ultra-short cells under >= 1.5x font scale, drop the secondary rain line so temperature & agreement stay unclipped.
        val showRainOutlook = model.isPlaceholder || !(isVeryShort && safeFontScale >= 1.5f)
        val useCompactStaleBadge = model.isStale && isVeryNarrow

        return ConsensusWidgetLayoutSpec(
            tempTextSizeSp = baseTempSp * fontDampen,
            badgeTextSizeSp = baseBadgeSp * fontDampen,
            showUpdatedInHeader = showUpdated,
            showFooter = showFooter,
            showModelCount = showModelCount,
            headerTextSizeSp = baseHeaderSp * fontDampen,
            updatedTextSizeSp = baseUpdatedSp * fontDampen,
            footerTextSizeSp = baseFooterSp * fontDampen,
            showRainOutlook = showRainOutlook,
            useCompactStaleBadge = useCompactStaleBadge,
        )
    }

    fun computeSparklineLayoutSpec(
        widthDp: Int,
        heightDp: Int,
        fontScale: Float,
        model: SparklineWidgetModel,
    ): SparklineWidgetLayoutSpec {
        val safeWidthDp = if (widthDp > 0) widthDp else 276
        val safeHeightDp = if (heightDp > 0) heightDp else 140
        val isCompactWidth = safeWidthDp < SPARKLINE_COMPACT_WIDTH_THRESHOLD_DP
        val safeFontScale = if (fontScale.isFinite()) fontScale.coerceIn(0.85f, 2.5f) else 1f
        val fontDampen = if (safeFontScale > 1.25f) {
            (1.25f / safeFontScale).coerceAtLeast(0.58f)
        } else {
            1f
        }

        val citySp = (if (isCompactWidth) 12f else 13f) * fontDampen
        val horizonSp = 11f * fontDampen
        val tempSp = (if (isCompactWidth) 24f else 30f) * fontDampen
        val badgeSp = 11.5f * fontDampen
        val rainSp = 11f * fontDampen

        // Estimate rendered vertical chrome (root padding + header row + hero row + chart top margin).
        val headerRowDp = maxOf(32f, citySp * safeFontScale * 1.35f)
        val heroTempDp = tempSp * safeFontScale * 1.15f
        val heroBadgeAndRainDp = (badgeSp + rainSp) * safeFontScale * 1.35f + 4f
        val heroBadgeOnlyDp = badgeSp * safeFontScale * 1.35f

        val base = model.base
        val hasRainContent = base.isPlaceholder ||
            (base.isStale && base.updatedText.isNotBlank()) ||
            !base.rainOutlookText.isNullOrBlank()
        val chromeWithRain = (24f + headerRowDp + 4f + maxOf(heroTempDp, heroBadgeAndRainDp) + 8f).roundToInt()
        val chromeWithoutRain = (24f + headerRowDp + 4f + maxOf(heroTempDp, heroBadgeOnlyDp) + 8f).roundToInt()

        val chartHeightWithRain = safeHeightDp - chromeWithRain
        val chartHeightWithoutRain = safeHeightDp - chromeWithoutRain

        // Keep rain/stale line unless dropping it is what gives the sparkline enough vertical room on short cells.
        val showRainLine = when {
            !hasRainContent -> false
            base.isPlaceholder || base.isStale -> true
            !model.hasSparkline -> true
            chartHeightWithRain >= MIN_SPARKLINE_CHART_HEIGHT_DP -> true
            chartHeightWithoutRain >= MIN_SPARKLINE_CHART_HEIGHT_DP -> false
            else -> true
        }

        val rawChartHeight = if (showRainLine) chartHeightWithRain else chartHeightWithoutRain
        val chartWidthDp = (safeWidthDp - 32).coerceIn(SparklineBitmapRenderer.MIN_WIDTH_DP, SparklineBitmapRenderer.MAX_WIDTH_DP)
        val showChart = model.hasSparkline && rawChartHeight >= MIN_SPARKLINE_CHART_HEIGHT_DP
        val chartHeightDp = rawChartHeight.coerceIn(
            SparklineBitmapRenderer.MIN_HEIGHT_DP,
            SparklineBitmapRenderer.MAX_HEIGHT_DP,
        )

        return SparklineWidgetLayoutSpec(
            cityTextSizeSp = citySp,
            horizonTextSizeSp = horizonSp,
            tempTextSizeSp = tempSp,
            badgeTextSizeSp = badgeSp,
            rainTextSizeSp = rainSp,
            isCompactWidth = isCompactWidth,
            showRainLine = showRainLine,
            showChart = showChart,
            chartWidthDp = chartWidthDp,
            chartHeightDp = chartHeightDp,
        )
    }

    fun format(
        city: City?,
        comparison: ComparisonData?,
        settings: AppSettings,
        nowMillis: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault(),
    ): WidgetDisplayModel {
        val current = comparison?.current
        if (comparison == null || current == null || comparison.models.isEmpty()) {
            val cityLabel = city?.name?.takeIf { it.isNotBlank() } ?: DEFAULT_TITLE
            return WidgetDisplayModel(
                isPlaceholder = true,
                cityName = cityLabel,
                temperatureText = PLACEHOLDER_TEMP,
                spreadText = null,
                agreementLevel = null,
                agreementTone = WidgetAgreementTone.NEUTRAL,
                agreementText = PLACEHOLDER_BADGE,
                rainOutlookText = null,
                isRainLikely = false,
                highLowText = null,
                updatedText = PLACEHOLDER_SUBTITLE,
                modelCountText = null,
                contentDescription = "$cityLabel. $PLACEHOLDER_SUBTITLE. $PLACEHOLDER_BADGE.",
                cityId = city?.id,
            )
        }

        val resolvedCity = city ?: comparison.city
        val cityName = resolvedCity.name.takeIf { it.isNotBlank() } ?: DEFAULT_TITLE

        val tempEnv = current.temperatureC
        val medianC = tempEnv?.median?.takeIf { it.isFinite() }
        val temperatureText = medianC?.let { valueC ->
            Formatters.formatTemperature(
                celsius = valueC,
                unit = settings.tempUnit,
                decimals = 0,
                includeUnitSymbol = false,
                locale = locale,
            )
        } ?: PLACEHOLDER_TEMP
        val spokenTempText = medianC?.let { valueC ->
            Formatters.formatTemperature(
                celsius = valueC,
                unit = settings.tempUnit,
                decimals = 0,
                includeUnitSymbol = true,
                locale = locale,
            )
        } ?: PLACEHOLDER_TEMP

        // Spread is only meaningful when at least 2 models contribute a finite spread.
        val spreadText = tempEnv?.takeIf { it.count >= 2 && it.spread.isFinite() }?.let { env ->
            Formatters.formatHalfSpread(
                spreadC = env.spread,
                unit = settings.tempUnit,
                locale = locale,
            )
        }

        val hasMultiModelComparison = comparison.models.size >= 2 ||
            (tempEnv?.count ?: 0) >= 2 ||
            current.rainReportingModelCount >= 2

        val agreementLevel = if (hasMultiModelComparison) {
            ConsensusEngine.agreementLevel(
                temperature = tempEnv,
                rainyModels = current.rainyModelCount,
                rainTotalModels = current.rainReportingModelCount,
            ) ?: current.agreement
        } else {
            null
        }

        val agreementTone = when (agreementLevel) {
            AgreementLevel.HIGH -> WidgetAgreementTone.HIGH
            AgreementLevel.MEDIUM -> WidgetAgreementTone.MEDIUM
            AgreementLevel.LOW -> WidgetAgreementTone.LOW
            null -> WidgetAgreementTone.NEUTRAL
        }

        val agreementText = when (agreementLevel) {
            AgreementLevel.HIGH -> "High"
            AgreementLevel.MEDIUM -> "Medium"
            AgreementLevel.LOW -> "Low"
            null -> comparison.models.firstOrNull()?.shortName ?: "1 model"
        }

        val rainOutlook = compute12hRainOutlook(comparison.hourly, comparison.models, locale)
        val today = comparison.days.firstOrNull()
        val highC = today?.highTempC?.median?.takeIf { it.isFinite() }
        val lowC = today?.lowTempC?.median?.takeIf { it.isFinite() }
        val highText = highC?.let { hi ->
            Formatters.formatTemperature(hi, settings.tempUnit, decimals = 0, includeUnitSymbol = false, locale = locale)
        }
        val lowText = lowC?.let { lo ->
            Formatters.formatTemperature(lo, settings.tempUnit, decimals = 0, includeUnitSymbol = false, locale = locale)
        }
        val highLowText = if (highText != null && lowText != null) "H $highText · L $lowText" else null
        val spokenHighLowText = if (highC != null && lowC != null) {
            val hiSpoken = Formatters.formatTemperature(highC, settings.tempUnit, decimals = 0, includeUnitSymbol = true, locale = locale)
            val loSpoken = Formatters.formatTemperature(lowC, settings.tempUnit, decimals = 0, includeUnitSymbol = true, locale = locale)
            "High $hiSpoken, low $loSpoken"
        } else {
            null
        }

        val ageMillis = safeAgeMillis(nowMillis = nowMillis, lastUpdatedMillis = comparison.lastUpdatedMillis)
        val isFutureSkewed = ageMillis == null || ageMillis < -FUTURE_TIMESTAMP_TOLERANCE_MILLIS
        val allHoursExpired = comparison.hourly.lastOrNull()?.let { lastHour ->
            val end = if (lastHour.epochMillis > Long.MAX_VALUE - ForecastAligner.HOUR_MILLIS) {
                Long.MAX_VALUE
            } else {
                lastHour.epochMillis + ForecastAligner.HOUR_MILLIS
            }
            end <= nowMillis
        } ?: false
        val isStale = isFutureSkewed || ageMillis > STALE_THRESHOLD_MILLIS || allHoursExpired
        val updatedText = if (isFutureSkewed) {
            ""
        } else {
            Formatters.formatRelativeUpdateTime(comparison.lastUpdatedMillis, nowMillis, locale)
        }

        val modelCount = comparison.models.size
        val modelCountNumber = Formatters.formatNumber(modelCount.toDouble(), 0, locale)
        val modelCountText = if (modelCount == 1) "$modelCountNumber model" else "$modelCountNumber models"

        val badgeSummary = listOfNotNull(spreadText, agreementText).joinToString(" ")
        val contentDescription = buildList {
            add("$cityName $spokenTempText")
            if (badgeSummary.isNotBlank()) add(badgeSummary)
            rainOutlook.label?.let { add(it) }
            spokenHighLowText?.let { add(it) }
            if (updatedText.isNotBlank()) {
                add(if (isStale) "Cached forecast, updated $updatedText" else "Updated $updatedText")
            } else if (isStale) {
                add("Cached forecast")
            }
        }.joinToString(". ")

        return WidgetDisplayModel(
            isPlaceholder = false,
            cityName = cityName,
            temperatureText = temperatureText,
            spreadText = spreadText,
            agreementLevel = agreementLevel,
            agreementTone = agreementTone,
            agreementText = agreementText,
            rainOutlookText = rainOutlook.label,
            isRainLikely = rainOutlook.isLikely,
            highLowText = highLowText,
            updatedText = updatedText,
            modelCountText = modelCountText,
            contentDescription = contentDescription,
            isStale = isStale,
            cityId = resolvedCity.id.takeIf { it.isNotBlank() },
        )
    }

    private data class RainOutlookResult(
        val label: String?,
        val isLikely: Boolean,
    )

    private fun compute12hRainOutlook(
        hourly: List<HourlyConsensus>,
        models: List<WeatherModel>,
        locale: Locale,
    ): RainOutlookResult {
        val slice = hourly.take(ConsensusEngine.SUMMARY_RAIN_OUTLOOK_HOURS)
        if (slice.isEmpty()) return RainOutlookResult(label = null, isLikely = false)

        val candidates = if (models.isNotEmpty()) {
            models
        } else {
            slice.flatMap { it.modelValues.keys }.distinct()
        }

        var reportingModels = 0
        var rainyModels = 0
        for (model in candidates) {
            var hasRainData = false
            var seesRain = false
            for (hour in slice) {
                val amountMm = hour.modelValues[model]?.effectiveRainMm?.takeIf { it.isFinite() } ?: continue
                hasRainData = true
                if (ConsensusEngine.isRain(amountMm)) {
                    seesRain = true
                    break
                }
            }
            if (hasRainData) {
                reportingModels++
                if (seesRain) rainyModels++
            }
        }

        // Fallback when synthetic HourlyConsensus omits per-model points but populates aggregate counters.
        if (reportingModels == 0) {
            reportingModels = slice.maxOfOrNull { it.rainReportingModelCount } ?: 0
            rainyModels = slice.maxOfOrNull { it.rainyModelCount } ?: 0
        }

        if (reportingModels <= 0) {
            return RainOutlookResult(label = null, isLikely = false)
        }

        val hoursText = Formatters.formatNumber(ConsensusEngine.SUMMARY_RAIN_OUTLOOK_HOURS.toDouble(), 0, locale)
        return when {
            rainyModels <= 0 -> RainOutlookResult(
                label = "Dry · $hoursText h",
                isLikely = false,
            )
            reportingModels == 1 -> RainOutlookResult(
                label = "Rain · $hoursText h",
                isLikely = true,
            )
            else -> {
                val rainyText = Formatters.formatNumber(rainyModels.toDouble(), 0, locale)
                val reportingText = Formatters.formatNumber(reportingModels.toDouble(), 0, locale)
                RainOutlookResult(
                    label = "$rainyText/$reportingText rain · $hoursText h",
                    isLikely = rainyModels * 2 >= reportingModels,
                )
            }
        }
    }
}
