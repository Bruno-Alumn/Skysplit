package io.github.brunoalumn.skysplit.widget

import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import java.util.Locale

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
) {
    /** Compact spread + agreement line (e.g. `"±0.8° · High"` or `"ECMWF"` for a single model). */
    val badgeText: String
        get() = listOfNotNull(
            spreadText?.takeIf { it.isNotBlank() },
            agreementText.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
}

/** Responsive typography & visibility decisions for narrow/short cells and 2x system font. */
data class ConsensusWidgetLayoutSpec(
    val tempTextSizeSp: Float,
    val badgeTextSizeSp: Float,
    val showUpdatedInHeader: Boolean,
    val showFooter: Boolean,
    val showModelCount: Boolean,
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
        val safeFontScale = fontScale.coerceIn(0.85f, 2.5f)
        // Dampen sp under high font scales (> 1.3x) so 2x system font stays crisp without clipping in fixed home-screen cells.
        val fontDampen = if (safeFontScale > 1.25f) {
            (1.25f / safeFontScale).coerceAtLeast(0.62f)
        } else {
            1f
        }
        val baseTempSp = when {
            isVeryShort || isVeryNarrow -> 24f
            isCompactHeight || isCompactWidth -> 28f
            else -> 36f
        }
        val baseBadgeSp = if (isVeryNarrow) 11f else 12f
        val showUpdated = !model.isPlaceholder && model.updatedText.isNotBlank() && (!isCompactWidth || model.isStale)
        val showFooter = !isCompactHeight && !model.isPlaceholder &&
            (!model.highLowText.isNullOrBlank() || !model.modelCountText.isNullOrBlank())
        val showModelCount = showFooter && !isCompactWidth && !model.modelCountText.isNullOrBlank()

        return ConsensusWidgetLayoutSpec(
            tempTextSizeSp = baseTempSp * fontDampen,
            badgeTextSizeSp = baseBadgeSp * fontDampen,
            showUpdatedInHeader = showUpdated,
            showFooter = showFooter,
            showModelCount = showModelCount,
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
            )
        }

        val resolvedCity = city ?: comparison.city
        val cityName = resolvedCity.name.takeIf { it.isNotBlank() } ?: DEFAULT_TITLE

        val tempEnv = current.temperatureC
        val temperatureText = tempEnv?.median?.let { medianC ->
            Formatters.formatTemperature(
                celsius = medianC,
                unit = settings.tempUnit,
                decimals = 0,
                includeUnitSymbol = false,
                locale = locale,
            )
        } ?: PLACEHOLDER_TEMP

        // Spread is only meaningful when at least 2 models contribute.
        val spreadText = tempEnv?.takeIf { it.count >= 2 }?.let { env ->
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

        val rainOutlook = compute12hRainOutlook(comparison.hourly, comparison.models)
        val today = comparison.days.firstOrNull()
        val highText = today?.highTempC?.median?.let { hi ->
            Formatters.formatTemperature(hi, settings.tempUnit, decimals = 0, includeUnitSymbol = false, locale = locale)
        }
        val lowText = today?.lowTempC?.median?.let { lo ->
            Formatters.formatTemperature(lo, settings.tempUnit, decimals = 0, includeUnitSymbol = false, locale = locale)
        }
        val highLowText = if (highText != null && lowText != null) "H $highText · L $lowText" else null

        val isStale = comparison.lastUpdatedMillis > 0L &&
            (nowMillis - comparison.lastUpdatedMillis) > STALE_THRESHOLD_MILLIS
        val updatedText = if (comparison.lastUpdatedMillis > 0L) {
            Formatters.formatRelativeUpdateTime(comparison.lastUpdatedMillis, nowMillis, locale)
        } else {
            ""
        }

        val modelCount = comparison.models.size
        val modelCountText = if (modelCount == 1) "1 model" else "$modelCount models"

        val badgeSummary = listOfNotNull(spreadText, agreementText).joinToString(" ")
        val contentDescription = buildList {
            add("$cityName $temperatureText")
            if (badgeSummary.isNotBlank()) add(badgeSummary)
            rainOutlook.label?.let { add(it) }
            highLowText?.let { add(it) }
            if (updatedText.isNotBlank()) {
                add(if (isStale) "Cached forecast, updated $updatedText" else "Updated $updatedText")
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
        )
    }

    private data class RainOutlookResult(
        val label: String?,
        val isLikely: Boolean,
    )

    private fun compute12hRainOutlook(
        hourly: List<HourlyConsensus>,
        models: List<WeatherModel>,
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
                val amountMm = hour.modelValues[model]?.effectiveRainMm ?: continue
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

        val hoursWindow = ConsensusEngine.SUMMARY_RAIN_OUTLOOK_HOURS
        return when {
            rainyModels <= 0 -> RainOutlookResult(
                label = "Dry · $hoursWindow h",
                isLikely = false,
            )
            reportingModels == 1 -> RainOutlookResult(
                label = "Rain · $hoursWindow h",
                isLikely = true,
            )
            else -> RainOutlookResult(
                label = "$rainyModels/$reportingModels rain · $hoursWindow h",
                isLikely = rainyModels * 2 >= reportingModels,
            )
        }
    }
}
