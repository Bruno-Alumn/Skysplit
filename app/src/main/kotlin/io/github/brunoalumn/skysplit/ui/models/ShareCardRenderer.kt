package io.github.brunoalumn.skysplit.ui.models

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.engine.MonotoneHermiteSpline
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.ui.theme.DarkSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.LightSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.SkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Offscreen editorial poster renderer for sharing a crisp Skysplit multi-model comparison PNG
 * via Android's FileProvider (`cache/shares/`).
 */
object ShareCardRenderer {

    private const val WIDTH = 1080
    private const val HEIGHT = 1350

    suspend fun shareComparisonCard(
        context: Context,
        comparison: ComparisonData,
        metric: MetricKind,
        selectedDayIndex: Int,
        settings: AppSettings,
        isDark: Boolean,
        use24Hour: Boolean,
    ): Boolean = runCatching {
        val uri = withContext(Dispatchers.IO) {
            val bitmap = renderBitmap(
                context = context,
                comparison = comparison,
                metric = metric,
                selectedDayIndex = selectedDayIndex,
                settings = settings,
                isDark = isDark,
                use24Hour = use24Hour,
            )
            val shareDir = File(context.cacheDir, "shares").apply { mkdirs() }
            val outFile = File(shareDir, "skysplit-forecast.png")
            FileOutputStream(outFile).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, stream)
            }
            bitmap.recycle()

            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile,
            )
        }

        withContext(Dispatchers.Main.immediate) {
            val headline = formatComparisonHeadline(comparison, use24Hour)
            val clip = ClipData.newRawUri("Skysplit forecast", uri)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = clip
                putExtra(
                    Intent.EXTRA_TEXT,
                    "${comparison.city.name} · ${headline.ifBlank { "Skysplit forecast" }}",
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(
                sendIntent,
                context.getString(R.string.share_chooser_title),
            ).apply {
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        }
        true
    }.getOrDefault(false)

    fun renderBitmap(
        context: Context,
        comparison: ComparisonData,
        metric: MetricKind,
        selectedDayIndex: Int,
        settings: AppSettings,
        isDark: Boolean,
        use24Hour: Boolean,
    ): Bitmap {
        val colors: SkysplitColors = if (isDark) DarkSkysplitColors else LightSkysplitColors
        val bitmap = createBitmap(WIDTH, HEIGHT)
        val canvas = Canvas(bitmap)
        canvas.drawColor(colors.paper.toArgb())

        val baseTypeface = loadTypeface(context)
        val lightTypeface = createWeightedTypeface(baseTypeface, weight = 300, boldFallback = false)
        val mediumTypeface = createWeightedTypeface(baseTypeface, weight = 500, boldFallback = false)
        val boldTypeface = createWeightedTypeface(baseTypeface, weight = 600, boldFallback = true)
        val pad = 72f

        val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.toArgb()
            typeface = boldTypeface
            fontFeatureSettings = "tnum"
        }
        val softPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.softInk.toArgb()
            typeface = baseTypeface
            fontFeatureSettings = "tnum"
        }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.hairline.toArgb()
            strokeWidth = 2f
            style = Paint.Style.STROKE
        }

        // Header: City (auto-scaled + word-boundary fitted so it never collides with wordmark or clips mid-word)
        softPaint.textSize = 24f
        softPaint.typeface = mediumTypeface
        softPaint.letterSpacing = 0.14f
        val wordmarkWidth = softPaint.measureText("SKYSPLIT")
        softPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("SKYSPLIT", WIDTH - pad, 108f, softPaint)
        softPaint.textAlign = Paint.Align.LEFT
        softPaint.letterSpacing = 0f

        val maxCityWidth = (WIDTH - pad * 2f - wordmarkWidth - 44f).coerceAtLeast(160f)
        inkPaint.typeface = boldTypeface
        val fittedCity = fitPosterText(
            rawText = comparison.city.name,
            maxWidthPx = maxCityWidth,
            baseTextSizePx = 52f,
            minTextSizePx = 32f,
            stepPx = 2f,
        ) { text, sizePx ->
            inkPaint.textSize = sizePx
            inkPaint.measureText(text)
        }
        inkPaint.textSize = fittedCity.textSizePx
        canvas.drawText(fittedCity.text, pad, 118f, inkPaint)

        val tzId = comparison.city.timeZoneId
        val anchorHour = posterHour(comparison, selectedDayIndex)
        val dayWindowLabel = dayLabel(comparison, selectedDayIndex)?.let { day ->
            val time = anchorHour?.let { formatClockTime(it.epochMillis, tzId, use24Hour) }
            if (time != null) "$day at $time" else day
        }
        val updatedLabel = formatDayAndTime(comparison.lastUpdatedMillis, tzId, use24Hour)
        val weightedSuffix = if (comparison.isAccuracyWeighted) " · Accuracy-weighted" else ""
        softPaint.typeface = baseTypeface
        softPaint.textSize = 26f
        val subtitleRaw = if (dayWindowLabel != null) {
            "${metric.label} · ${unitLabel(metric, settings)} · $dayWindowLabel · $updatedLabel$weightedSuffix"
        } else {
            "${metric.label} · ${unitLabel(metric, settings)} · $updatedLabel$weightedSuffix"
        }
        val fittedSubtitle = fitPosterText(
            rawText = subtitleRaw,
            maxWidthPx = WIDTH - pad * 2f,
            baseTextSizePx = 26f,
            minTextSizePx = 21f,
            stepPx = 1f,
        ) { text, sizePx ->
            softPaint.textSize = sizePx
            softPaint.measureText(text)
        }
        softPaint.textSize = fittedSubtitle.textSizePx
        canvas.drawText(fittedSubtitle.text, pad, 162f, softPaint)

        canvas.drawLine(pad, 200f, WIDTH - pad, 200f, linePaint)

        // Hero consensus number (auto-fitted left) + right-aligned agreement column (never overflows right margin)
        val current = anchorHour
        val rightEdge = WIDTH - pad
        var rightColumnLeft = rightEdge
        if (current != null) {
            val agrColor = colors.agreementColor(current.agreement).toArgb()
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = agrColor }

            inkPaint.textSize = 30f
            inkPaint.typeface = boldTypeface
            val agrText = "${agreementLabel(current.agreement)} agreement"
            val agrWidth = inkPaint.measureText(agrText)
            inkPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(agrText, rightEdge, 288f, inkPaint)
            inkPaint.textAlign = Paint.Align.LEFT

            val dotCenterX = (rightEdge - agrWidth - 20f).coerceAtLeast(WIDTH * 0.48f)
            canvas.drawCircle(dotCenterX, 278f, 9f, dotPaint)
            rightColumnLeft = minOf(rightColumnLeft, dotCenterX - 18f)

            val activeEnv = current.envelopeFor(metric) ?: current.temperatureC
            val spreadMetric = if (current.envelopeFor(metric) != null) metric else MetricKind.TEMP
            val spreadStr = when {
                activeEnv != null && activeEnv.count >= 2 && activeEnv.spread.isFinite() ->
                    "${formatHalfSpread(activeEnv, spreadMetric, settings)} across ${Formatters.formatCount(activeEnv.count, "model", "models")}"
                comparison.models.size == 1 -> "Single model"
                else -> null
            }
            if (spreadStr != null) {
                softPaint.textSize = 25f
                val maxSpreadW = (WIDTH * 0.52f)
                val fittedSpread = ellipsizeAtWordBoundary(spreadStr, softPaint, maxSpreadW)
                val spreadW = softPaint.measureText(fittedSpread)
                softPaint.textAlign = Paint.Align.RIGHT
                canvas.drawText(fittedSpread, rightEdge, 334f, softPaint)
                softPaint.textAlign = Paint.Align.LEFT
                rightColumnLeft = minOf(rightColumnLeft, rightEdge - spreadW)
            }
        }

        val heroValue = formatPosterHeroValue(
            comparison = comparison,
            metric = metric,
            settings = settings,
            selectedDayIndex = selectedDayIndex,
        )
        val maxHeroWidth = (rightColumnLeft - pad - 24f).coerceAtLeast(220f)
        inkPaint.typeface = lightTypeface
        inkPaint.textSize = 136f
        while (inkPaint.textSize > 78f && inkPaint.measureText(heroValue) > maxHeroWidth) {
            inkPaint.textSize -= 6f
        }
        canvas.drawText(heroValue, pad, 344f, inkPaint)

        // Multi-model chart panel (slightly tighter when 7+ models are shown so all rows fit cleanly)
        val hasFourModelRows = comparison.models.size > 6
        val chartBottom = if (hasFourModelRows) 836f else 860f
        val chartRect = RectF(pad, 404f, WIDTH - pad, chartBottom)
        drawPosterChart(
            canvas = canvas,
            rect = chartRect,
            comparison = comparison,
            metric = metric,
            selectedDayIndex = selectedDayIndex,
            settings = settings,
            colors = colors,
            typeface = baseTypeface,
            emphasisTypeface = mediumTypeface,
            use24Hour = use24Hour,
        )

        val dividerY = chartBottom + 36f
        canvas.drawLine(pad, dividerY, WIDTH - pad, dividerY, linePaint)

        // Active models snapshot grid header + inline right-aligned `— Consensus  ■ Spread` legend
        val sectionHeaderY = dividerY + 46f
        softPaint.textSize = 22f
        softPaint.typeface = mediumTypeface
        softPaint.letterSpacing = 0.08f
        canvas.drawText(MODELS_COMPARED_HEADER, pad, sectionHeaderY, softPaint)
        softPaint.letterSpacing = 0f

        drawCompactChartLegend(
            canvas = canvas,
            rightEdge = WIDTH - pad,
            baselineY = sectionHeaderY,
            colors = colors,
            typeface = mediumTypeface,
        )
        softPaint.typeface = baseTypeface

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val gridCols = computePosterModelGridColumns(width = WIDTH.toFloat(), pad = pad, gutter = 56f)
        val rowPitch = if (hasFourModelRows) 56f else 66f
        val firstRowY = dividerY + 98f
        comparison.models.take(8).forEachIndexed { idx, model ->
            val col = idx % 2
            val row = idx / 2
            val x = if (col == 0) gridCols.col0Left else gridCols.col1Left
            val colRight = if (col == 0) gridCols.col0Right else gridCols.col1Right
            val y = firstRowY + row * rowPitch
            dotPaint.color = colors.modelColor(model).toArgb()
            canvas.drawCircle(x + 11f, y - 9f, 8.5f, dotPaint)

            val valText = current?.modelValues?.get(model)
                ?.let { ConsensusEngine.sanitizedMetricValue(it, metric) }
                ?.let { formatMetricValue(it, metric, settings) } ?: "–"
            inkPaint.textSize = if (hasFourModelRows) 27f else 29f
            inkPaint.typeface = boldTypeface
            val valWidth = inkPaint.measureText(valText)
            inkPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(valText, colRight, y, inkPaint)
            inkPaint.textAlign = Paint.Align.LEFT

            inkPaint.typeface = baseTypeface
            val maxNameW = (colRight - (x + 34f) - valWidth - 20f).coerceAtLeast(80f)
            canvas.drawText(ellipsizeAtWordBoundary(model.displayName, inkPaint, maxNameW), x + 34f, y, inkPaint)
        }

        // Editorial rain outlook + biggest-split footer (1:1 parity with macOS & iOS Share Cards)
        canvas.drawLine(pad, 1218f, WIDTH - pad, 1218f, linePaint)
        val footerRaw = buildPosterFooter(
            comparison = comparison,
            metric = metric,
            settings = settings,
            use24Hour = use24Hour,
            selectedDayIndex = selectedDayIndex,
        )
        val fittedFooter = fitPosterText(
            rawText = footerRaw,
            maxWidthPx = WIDTH - pad * 2f,
            baseTextSizePx = 25f,
            minTextSizePx = 19f,
            stepPx = 1f,
        ) { text, sizePx ->
            softPaint.textSize = sizePx
            softPaint.measureText(text)
        }
        softPaint.textSize = fittedFooter.textSizePx
        canvas.drawText(fittedFooter.text, pad, 1274f, softPaint)

        return bitmap
    }

    internal data class PosterAxisTick(
        val index: Int,
        val label: String,
    )

    internal data class FreezingReferenceSpec(
        val value: Double,
        val label: String,
        val matchesAxisTick: Boolean,
    )

    /** Freezing point in the displayed temperature unit (`32.0` °F or `0.0` °C). */
    internal fun freezingReferenceValue(tempUnit: TempUnit): Double = when (tempUnit) {
        TempUnit.CELSIUS -> 0.0
        TempUnit.FAHRENHEIT -> 32.0
    }

    /** Compact tabular freezing hairline label (`32°` in Fahrenheit, `0°` in Celsius). */
    internal fun freezingReferenceLabel(tempUnit: TempUnit): String = when (tempUnit) {
        TempUnit.CELSIUS -> "0°"
        TempUnit.FAHRENHEIT -> "32°"
    }

    /**
     * Resolves the dashed freezing reference hairline specification for Temperature charts
     * whose Y-axis spans freezing with clean clearance from the top/bottom axis bounds.
     * Returns `null` for non-temperature metrics, sub-freezing/above-freezing ranges, or ranges
     * where freezing sits awkwardly flush against the top/bottom plot edge.
     */
    internal fun computeFreezingReference(
        metric: MetricKind,
        tempUnit: TempUnit,
        scale: ChartScale,
    ): FreezingReferenceSpec? {
        if (metric != MetricKind.TEMP) return null
        if (!scale.lower.isFinite() || !scale.upper.isFinite()) return null
        val span = scale.upper - scale.lower
        if (!span.isFinite() || span <= 0.2) return null
        val threshold = freezingReferenceValue(tempUnit)
        if (scale.lower >= threshold - 0.1 || scale.upper <= threshold + 0.1) return null
        val normalizedPos = (threshold - scale.lower) / span
        if (normalizedPos < 0.06 || normalizedPos > 0.94) return null
        val matchesAxisTick = scale.ticks.any { it.isFinite() && abs(it - threshold) < 1e-4 }
        return FreezingReferenceSpec(
            value = threshold,
            label = freezingReferenceLabel(tempUnit),
            matchesAxisTick = matchesAxisTick,
        )
    }

    /**
     * Picks the clearest baseline Y (above vs below the dashed freezing hairline) for the right-aligned
     * `"32°"` / `"0°"` tag so trailing model curves near the right plot edge never strike through it.
     */
    internal fun resolveFreezingTagBaselineY(
        freezingY: Float,
        plotTop: Float,
        plotBottom: Float,
        rightEdgeCurveYs: List<Float>,
    ): Float {
        val aboveBaseline = freezingY - 8f
        val belowBaseline = (freezingY + 22f).coerceAtMost(plotBottom - 4f)
        val fitsAbove = freezingY - plotTop >= 30f
        val fitsBelow = plotBottom - freezingY >= 26f
        if (!fitsAbove) return belowBaseline
        if (!fitsBelow) return aboveBaseline

        val aboveHits = rightEdgeCurveYs.count { y -> y.isFinite() && y in (freezingY - 32f)..(freezingY - 2f) }
        val belowHits = rightEdgeCurveYs.count { y -> y.isFinite() && y in (freezingY + 4f)..(freezingY + 32f) }
        return if (aboveHits > belowHits) belowBaseline else aboveBaseline
    }

    /** The hour the big number is about: now, or noon of a day ahead. */
    private fun posterHour(comparison: ComparisonData, selectedDayIndex: Int) =
        if (selectedDayIndex <= 0 || selectedDayIndex !in comparison.days.indices) {
            comparison.current
        } else {
            val hours = hourlyWindowForSelection(comparison, selectedDayIndex).points
            // The last day may end before noon, and noon is not the 13th hour when the clock changes.
            hours.firstOrNull { localHourOfDay(it.epochMillis, comparison.city.timeZoneId) == 12 } ?: hours.firstOrNull()
        }

    /** The name of a day ahead, and null for today. */
    private fun dayLabel(comparison: ComparisonData, selectedDayIndex: Int): String? = when {
        selectedDayIndex <= 0 || selectedDayIndex !in comparison.days.indices -> null
        selectedDayIndex == 1 -> "Tomorrow"
        else -> hourlyWindowForSelection(comparison, selectedDayIndex).points.firstOrNull()
            ?.let { formatWeekday(it.epochMillis, comparison.city.timeZoneId, short = false) }
    }

    /**
     * Formats the hero consensus figure for the Share Card header, rounding Temperature to an
     * integer degree (`8°` instead of `7.5°`) for 1:1 parity with macOS & iOS Share Cards.
     */
    internal fun formatPosterHeroValue(
        comparison: ComparisonData,
        metric: MetricKind,
        settings: AppSettings,
        selectedDayIndex: Int = 0,
    ): String {
        val current = posterHour(comparison, selectedDayIndex)
        if (metric == MetricKind.TEMP) {
            val median = current?.temperatureC?.median?.takeIf { it.isFinite() } ?: return "--°"
            return formatTemperature(median, settings.tempUnit, decimals = 0)
        }
        val activeMedian = current?.envelopeFor(metric)?.median?.takeIf { it.isFinite() }
        if (activeMedian != null) {
            return formatMetricValue(activeMedian, metric, settings)
        }
        return current?.temperatureC?.median?.takeIf { it.isFinite() }
            ?.let { formatTemperature(it, settings.tempUnit, decimals = 0) }
            ?: "--°"
    }

    /**
     * Builds day-anchored X-axis ticks (`Now`, `Mon 16`, `Tue 04`, `Tue 15`, `Wed 03`) on multi-day
     * 48h horizons, or clean clock ticks on single-day views (1:1 parity with macOS & iOS).
     */
    internal fun buildPosterAxisTicks(
        epochMillis: LongArray,
        selectedDayIndex: Int,
        timeZoneId: String,
        use24Hour: Boolean,
    ): List<PosterAxisTick> {
        val n = epochMillis.size
        if (n == 0) return emptyList()
        val last = n - 1
        if (last == 0) {
            val label = if (selectedDayIndex == 0) {
                "Now"
            } else {
                formatClockTime(epochMillis[0], timeZoneId, use24Hour)
            }
            return listOf(PosterAxisTick(index = 0, label = label))
        }
        val stepCount = if (last >= 36) 4 else 3
        val indices = ArrayList<Int>(stepCount + 1)
        for (s in 0..stepCount) {
            val idx = ((last * s).toDouble() / stepCount.toDouble()).roundToInt().coerceIn(0, last)
            if (indices.lastOrNull() != idx) {
                indices.add(idx)
            }
        }
        return indices.map { idx ->
            val label = when {
                idx == 0 && selectedDayIndex == 0 -> "Now"
                selectedDayIndex > 0 -> formatClockTime(epochMillis[idx], timeZoneId, use24Hour)
                else -> "${formatWeekday(epochMillis[idx], timeZoneId, short = true)} ${formatHourShort(epochMillis[idx], timeZoneId, use24Hour)}"
            }
            PosterAxisTick(index = idx, label = label)
        }
    }

    /**
     * Builds the editorial rain-outlook + biggest-split Share Card footer:
     * `"Dry outlook (12 h) · Biggest split Wed 03:00 · 10.3°"` or
     * `"4/6 models see rain (12 h) · Biggest split Wed 03:00 · 10.3°"`,
     * matching macOS & iOS Share Cards 1:1.
     */
    internal fun buildPosterFooter(
        comparison: ComparisonData,
        metric: MetricKind,
        settings: AppSettings,
        use24Hour: Boolean,
        selectedDayIndex: Int = 0,
    ): String {
        val parts = ArrayList<String>(2)
        val isFutureDay = selectedDayIndex > 0 && selectedDayIndex in comparison.days.indices
        val targetHours = if (isFutureDay) {
            hourlyWindowForSelection(comparison, selectedDayIndex).points
        } else {
            comparison.hourly.take(ConsensusEngine.SUMMARY_RAIN_OUTLOOK_HOURS)
        }
        val outlookScope = if (isFutureDay) {
            dayLabel(comparison, selectedDayIndex) ?: "day"
        } else {
            "12 h"
        }

        if (targetHours.isNotEmpty() && comparison.models.isNotEmpty()) {
            var rainyModels = 0
            var totalRainReporting = 0
            for (model in comparison.models) {
                var hasRainData = false
                var seesRain = false
                for (hour in targetHours) {
                    val amt = hour.modelValues[model]?.effectiveRainMm ?: continue
                    hasRainData = true
                    if (ConsensusEngine.isRain(amt)) {
                        seesRain = true
                        break
                    }
                }
                if (hasRainData) {
                    totalRainReporting++
                    if (seesRain) rainyModels++
                }
            }
            if (totalRainReporting > 0) {
                val isRainExpected = rainyModels > 0 && rainyModels * 2 >= totalRainReporting
                if (isRainExpected) {
                    parts.add(Formatters.formatModelRainRatio(rainyModels, totalRainReporting, "rain ($outlookScope)"))
                } else {
                    parts.add("Dry outlook ($outlookScope)")
                }
            }
        }

        if (!isFutureDay) {
            val split = comparison.biggestSplit
                ?.takeIf { it.metric == metric && it.spread.isFinite() }
                ?: if (comparison.models.size >= 2) ConsensusEngine.biggestSplit(comparison, metric) else null
            if (split != null && split.spread.isFinite()) {
                val splitTime = formatDayAndTime(split.epochMillis, comparison.city.timeZoneId, use24Hour)
                val splitDelta = formatSpread(split.spread, split.metric, settings)
                parts.add("Biggest split $splitTime · $splitDelta")
            }
        }

        if (parts.isNotEmpty()) {
            return parts.joinToString(" · ")
        }

        val providersNote = if (WeatherModel.AEMET in comparison.models) {
            "Open-Meteo, MET Norway & AEMET"
        } else {
            "Open-Meteo & MET Norway"
        }
        return "${Formatters.formatCount(comparison.models.size, "weather model", "weather models")} · $providersNote"
    }

    internal fun formatPosterTick(value: Double, decimals: Int, locale: Locale = Locale.getDefault()): String =
        formatChartTick(value, decimals, locale)

    internal class PosterChartData(
        val count: Int,
        val epochMillis: LongArray,
        val envMin: DoubleArray,
        val envMax: DoubleArray,
        val envValid: BooleanArray,
        val consensusMedian: DoubleArray,
        val modelSeries: List<DoubleArray>,
        val rainOverlayMm: DoubleArray,
        val maxRainMm: Double,
        val scale: ChartScale,
    )

    internal fun buildPosterChartData(
        comparison: ComparisonData,
        metric: MetricKind,
        selectedDayIndex: Int,
        settings: AppSettings,
    ): PosterChartData {
        val window = hourlyWindowForSelection(comparison, selectedDayIndex)
        val hours = window.points
        val n = hours.size
        val epochs = LongArray(n)
        val eMin = DoubleArray(n) { Double.NaN }
        val eMax = DoubleArray(n) { Double.NaN }
        val eValid = BooleanArray(n)
        val med = DoubleArray(n) { Double.NaN }
        val rainMm = DoubleArray(n)
        val modelSeries = List(comparison.models.size) { DoubleArray(n) { Double.NaN } }
        val allValues = ArrayList<Double>(n * (comparison.models.size + 3))
        var maxRain = 0.0

        for (i in 0 until n) {
            val h = hours[i]
            epochs[i] = h.epochMillis
            val r = h.precipitationMm?.median?.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
            rainMm[i] = r
            if (r > maxRain) maxRain = r

            h.envelopeFor(metric)?.let { env ->
                val m = convertMetric(env.median, metric, settings)
                val lo = convertMetric(env.min, metric, settings)
                val hi = convertMetric(env.max, metric, settings)
                if (m.isFinite()) {
                    med[i] = m
                    allValues.add(m)
                }
                if (lo.isFinite() && hi.isFinite()) {
                    val safeLo = minOf(lo, hi)
                    val safeHi = maxOf(lo, hi)
                    eMin[i] = safeLo
                    eMax[i] = safeHi
                    eValid[i] = env.count >= 2
                    allValues.add(safeLo)
                    allValues.add(safeHi)
                }
            }

            comparison.models.forEachIndexed { mIdx, model ->
                val raw = h.modelValues[model]?.let { ConsensusEngine.sanitizedMetricValue(it, metric) }
                if (raw != null && raw.isFinite()) {
                    val c = convertMetric(raw, metric, settings)
                    if (c.isFinite()) {
                        modelSeries[mIdx][i] = c
                        allValues.add(c)
                    }
                }
            }
        }

        return PosterChartData(
            count = n,
            epochMillis = epochs,
            envMin = eMin,
            envMax = eMax,
            envValid = eValid,
            consensusMedian = med,
            modelSeries = modelSeries,
            rainOverlayMm = rainMm,
            maxRainMm = maxRain,
            scale = computeChartScale(allValues, metric, settings.precipUnit),
        )
    }

    internal data class FittedPosterText(
        val text: String,
        val textSizePx: Float,
        val wasTruncated: Boolean,
    )

    internal data class PosterModelGridColumns(
        val col0Left: Float,
        val col0Right: Float,
        val col1Left: Float,
        val col1Right: Float,
    )

    internal fun computePosterModelGridColumns(
        width: Float,
        pad: Float,
        gutter: Float = 56f,
    ): PosterModelGridColumns {
        val usable = (width - pad * 2f).coerceAtLeast(160f)
        val safeGutter = gutter.coerceIn(16f, usable * 0.25f)
        val colW = (usable - safeGutter) / 2f
        return PosterModelGridColumns(
            col0Left = pad,
            col0Right = pad + colW,
            col1Left = pad + colW + safeGutter,
            col1Right = width - pad,
        )
    }

    internal fun computePosterYAxisMarginPx(
        widestTickPx: Float,
        chartWidthPx: Float,
    ): Float {
        val safeTick = if (widestTickPx.isFinite()) widestTickPx.coerceAtLeast(0f) else 0f
        val safeChartW = if (chartWidthPx.isFinite()) chartWidthPx.coerceAtLeast(120f) else 936f
        return maxOf(74f, safeTick + 22f).coerceAtMost(safeChartW * 0.28f)
    }

    /**
     * Fits editorial poster text (city title, subtitle, or footer) within [maxWidthPx] by first
     * scaling typography down smoothly from [baseTextSizePx] to [minTextSizePx], and only then
     * truncating cleanly at a whole-word boundary (never mid-word unless a single token exceeds
     * [maxWidthPx]).
     */
    internal fun fitPosterText(
        rawText: String,
        maxWidthPx: Float,
        baseTextSizePx: Float,
        minTextSizePx: Float,
        stepPx: Float = 2f,
        measureWidth: (text: String, textSizePx: Float) -> Float,
    ): FittedPosterText {
        val clean = rawText.trim().replace(Regex("\\s+"), " ")
        val safeBase = baseTextSizePx.coerceAtLeast(1f)
        val safeMin = minTextSizePx.coerceIn(1f, safeBase)
        val safeStep = stepPx.coerceAtLeast(0.5f)
        if (clean.isEmpty() || !maxWidthPx.isFinite() || maxWidthPx <= 0f) {
            return FittedPosterText(text = clean, textSizePx = safeBase, wasTruncated = false)
        }
        var size = safeBase
        while (size >= safeMin - 1e-3f) {
            val clampedSize = size.coerceAtLeast(safeMin)
            if (measureWidth(clean, clampedSize) <= maxWidthPx) {
                return FittedPosterText(text = clean, textSizePx = clampedSize, wasTruncated = false)
            }
            if (clampedSize <= safeMin + 1e-3f) break
            size -= safeStep
        }
        val ellipsis = "…"
        val words = clean.split(' ')
        if (words.size > 1) {
            for (count in (words.size - 1) downTo 1) {
                val candidate = words.take(count).joinToString(" ").trimEnd(' ', ',', '·', '-', '–', '/') + ellipsis
                if (measureWidth(candidate, safeMin) <= maxWidthPx) {
                    return FittedPosterText(text = candidate, textSizePx = safeMin, wasTruncated = true)
                }
            }
        }
        var end = clean.length - 1
        while (end > 1 && measureWidth(clean.substring(0, end).trimEnd() + ellipsis, safeMin) > maxWidthPx) {
            end--
        }
        val fallback = clean.substring(0, end.coerceAtLeast(1)).trimEnd() + ellipsis
        return FittedPosterText(text = fallback, textSizePx = safeMin, wasTruncated = true)
    }

    private fun ellipsizeAtWordBoundary(text: String, paint: Paint, maxWidthPx: Float): String {
        val fitted = fitPosterText(
            rawText = text,
            maxWidthPx = maxWidthPx,
            baseTextSizePx = paint.textSize,
            minTextSizePx = paint.textSize,
            stepPx = 1f,
        ) { candidate, _ -> paint.measureText(candidate) }
        return fitted.text
    }

    private fun drawPosterChart(
        canvas: Canvas,
        rect: RectF,
        comparison: ComparisonData,
        metric: MetricKind,
        selectedDayIndex: Int,
        settings: AppSettings,
        colors: SkysplitColors,
        typeface: Typeface,
        emphasisTypeface: Typeface,
        use24Hour: Boolean,
    ) {
        val data = buildPosterChartData(comparison, metric, selectedDayIndex, settings)
        val n = data.count
        if (n == 0) return

        val scale = data.scale
        val minV = scale.lower
        val maxV = scale.upper
        val span = (maxV - minV).coerceAtLeast(0.01)

        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.hairline.toArgb()
            strokeWidth = 2f
        }
        val freezingRef = computeFreezingReference(
            metric = metric,
            tempUnit = settings.tempUnit,
            scale = scale,
        )
        val freezingLinePaint = if (freezingRef != null) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.rainColor.copy(alpha = if (colors.isDark) 0.54f else 0.44f).toArgb()
                strokeWidth = 2.2f
                style = Paint.Style.STROKE
                pathEffect = DashPathEffect(floatArrayOf(8f, 7f), 0f)
            }
        } else {
            null
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.softInk.toArgb()
            textSize = 23f
            this.typeface = typeface
            fontFeatureSettings = "tnum"
            textAlign = Paint.Align.RIGHT
        }

        // Dynamic left margin so wide labels (−40, −15, 122, 200, 8.00) never clip or overlap the plot
        val formattedTicks = scale.ticks.map { it to formatPosterTick(it, scale.decimals) }
        val widestTick = formattedTicks.maxOfOrNull { labelPaint.measureText(it.second) } ?: 56f
        val leftMargin = computePosterYAxisMarginPx(widestTickPx = widestTick, chartWidthPx = rect.width())
        val plot = RectF(rect.left + leftMargin, rect.top + 20f, rect.right, rect.bottom - 36f)
        if (plot.width() <= 1f || plot.height() <= 1f) return

        fun xFor(i: Int): Float = chartXForIndex(i, n, plot.left, plot.width())
        fun yFor(v: Double): Float {
            val frac = ((v - minV) / span).toFloat()
            return (plot.bottom - plot.height() * frac).coerceIn(plot.top, plot.bottom)
        }
        fun hasGapBefore(i: Int): Boolean =
            i > 0 && isChartTimeGap(data.epochMillis[i - 1], data.epochMillis[i])

        // Gridlines & unit-aware non-overlapping Y labels
        var lastLabelBottom = Float.NEGATIVE_INFINITY
        val minBottomLabelTop = if (formattedTicks.size >= 2) {
            val bottomTick = formattedTicks[0].first
            val by = plot.bottom - (plot.height() * ((bottomTick - minV) / span)).toFloat()
            by - 12f
        } else {
            Float.POSITIVE_INFINITY
        }
        for (idx in formattedTicks.lastIndex downTo 0) {
            val (tick, label) = formattedTicks[idx]
            val rawY = plot.bottom - (plot.height() * ((tick - minV) / span)).toFloat()
            if (rawY < plot.top - 4f || rawY > plot.bottom + 4f) continue
            val isFreezingTick = freezingRef != null && abs(tick - freezingRef.value) < 1e-4
            if (!isFreezingTick) {
                canvas.drawLine(plot.left, rawY, plot.right, rawY, gridPaint)
            }
            val labelTop = rawY - 12f
            val fitsBelowPrev = labelTop >= lastLabelBottom + 6f
            val fitsAboveBottom = idx == 0 || (rawY + 12f + 6f <= minBottomLabelTop)
            val isEndpoint = idx == formattedTicks.lastIndex || idx == 0
            if (isEndpoint || (fitsBelowPrev && fitsAboveBottom)) {
                if (idx == 0 && !fitsBelowPrev && formattedTicks.size > 1) continue
                canvas.drawText(label, plot.left - 16f, rawY + 8f, labelPaint)
                lastLabelBottom = rawY + 12f
            }
        }

        // Unit-aware dashed freezing reference hairline (0°C or 32°F) drawn cleanly behind curves
        val freezingY = if (freezingRef != null && freezingLinePaint != null) {
            val y = yFor(freezingRef.value)
            canvas.drawLine(plot.left, y, plot.right, y, freezingLinePaint)
            y
        } else {
            Float.NaN
        }

        // Precipitation capsules (full-height for RAIN metric, subtle bottom overlay otherwise)
        if (data.maxRainMm >= 0.05) {
            val slotW = (plot.width() / n.coerceAtLeast(1)).coerceAtMost(24f)
            val barW = (slotW * 0.56f).coerceIn(6f, 16f)
            val cornerR = barW / 2f
            val capsuleAlpha = if (metric == MetricKind.RAIN) {
                if (colors.isDark) 0.36f else 0.26f
            } else {
                if (colors.isDark) 0.24f else 0.16f
            }
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.rainColor.copy(alpha = capsuleAlpha).toArgb()
                style = Paint.Style.FILL
            }
            val maxOverlayH = plot.height() * 0.18f
            val maxRainNorm = data.maxRainMm.coerceAtLeast(2.0)
            val barRect = RectF()
            for (i in 0 until n) {
                val mm = data.rainOverlayMm[i]
                if (!mm.isFinite() || mm < 0.05) continue
                val cx = xFor(i)
                val left = (cx - barW / 2f).coerceIn(plot.left, (plot.right - barW).coerceAtLeast(plot.left))
                val topY = if (metric == MetricKind.RAIN) {
                    yFor(convertMetric(mm, MetricKind.RAIN, settings))
                } else {
                    val hFrac = (mm / maxRainNorm).coerceIn(0.15, 1.0).toFloat()
                    (plot.bottom - maxOverlayH * hFrac).coerceIn(plot.top, plot.bottom)
                }
                val minBarH = minOf(4f, plot.height())
                val h = (plot.bottom - topY).coerceIn(minBarH, plot.height())
                barRect.set(left, plot.bottom - h, left + barW, plot.bottom)
                canvas.drawRoundRect(barRect, cornerR, cornerR, barPaint)
            }
        }

        // Segmented Fritsch–Carlson monotone cubic Hermite spread band (only when >= 2 models contribute; never bridges across missing hours/time gaps)
        val bandPath = Path()
        val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.copy(alpha = if (colors.isDark) 0.12f else 0.08f).toArgb()
            style = Paint.Style.FILL
        }
        val bandCapsulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.copy(alpha = if (colors.isDark) 0.12f else 0.08f).toArgb()
            style = Paint.Style.STROKE
            strokeWidth = 14f
            strokeCap = Paint.Cap.ROUND
        }
        var bandStart = -1
        fun flushPosterBand(endExclusive: Int) {
            val runLen = endExclusive - bandStart
            if (bandStart < 0 || runLen <= 0) {
                bandStart = -1
                return
            }
            if (runLen == 1) {
                val hi = data.envMax[bandStart]
                val lo = data.envMin[bandStart]
                if (abs(hi - lo) > 1e-6) {
                    val cx = xFor(bandStart)
                    canvas.drawLine(cx, yFor(hi), cx, yFor(lo), bandCapsulePaint)
                }
                bandStart = -1
                return
            }
            val xs = FloatArray(runLen)
            val upperYs = FloatArray(runLen)
            val lowerYs = FloatArray(runLen)
            for (j in 0 until runLen) {
                val idx = bandStart + j
                xs[j] = xFor(idx)
                upperYs[j] = yFor(data.envMax[idx])
                lowerYs[j] = yFor(data.envMin[idx])
            }
            val upperSegments = MonotoneHermiteSpline.computeSegments(xs, upperYs, plot.top, plot.bottom)
            val lowerSegments = MonotoneHermiteSpline.computeSegments(xs, lowerYs, plot.top, plot.bottom)
            bandPath.rewind()
            bandPath.moveTo(xs[0], upperYs[0])
            for (seg in upperSegments) {
                bandPath.cubicTo(seg.c1x, seg.c1y, seg.c2x, seg.c2y, seg.endX, seg.endY)
            }
            bandPath.lineTo(xs[runLen - 1], lowerYs[runLen - 1])
            for (seg in lowerSegments.asReversed()) {
                bandPath.cubicTo(seg.c2x, seg.c2y, seg.c1x, seg.c1y, seg.startX, seg.startY)
            }
            bandPath.close()
            canvas.drawPath(bandPath, bandPaint)
            bandStart = -1
        }
        for (i in 0 until n) {
            if (data.envValid[i] && data.envMin[i].isFinite() && data.envMax[i].isFinite()) {
                if (bandStart >= 0 && hasGapBefore(i)) {
                    flushPosterBand(i)
                }
                if (bandStart < 0) bandStart = i
            } else {
                flushPosterBand(i)
            }
        }
        flushPosterBand(n)

        // Segmented monotone-cubic curve helper (breaks across missing/NaN/time gaps + dots for isolated points)
        val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val path = Path()

        fun drawPosterSeries(series: DoubleArray, argb: Int, strokeWidth: Float, dotRadius: Float) {
            curvePaint.color = argb
            curvePaint.strokeWidth = strokeWidth
            dotPaint.color = argb
            path.rewind()
            val runs = segmentChartSeries(series, data.epochMillis)
            for (run in runs) {
                val count = run.last - run.first + 1
                if (count == 1) {
                    canvas.drawCircle(xFor(run.first), yFor(series[run.first]), dotRadius, dotPaint)
                } else {
                    val xs = FloatArray(count)
                    val ys = FloatArray(count)
                    for (j in 0 until count) {
                        val idx = run.first + j
                        xs[j] = xFor(idx)
                        ys[j] = yFor(series[idx])
                    }
                    appendMonotoneCubicToPath(path, xs, ys, plot.top, plot.bottom)
                }
            }
            canvas.drawPath(path, curvePaint)
        }

        // Per-model curves (Fritsch–Carlson monotone cubic Hermite splines)
        for (mIdx in comparison.models.indices) {
            drawPosterSeries(
                series = data.modelSeries[mIdx],
                argb = colors.modelColor(comparison.models[mIdx]).copy(alpha = 0.86f).toArgb(),
                strokeWidth = 3.8f,
                dotRadius = 5f,
            )
        }

        // Solid primary-ink Consensus curve (subtle paper halo for crisp separation + bold spline)
        drawPosterSeries(
            series = data.consensusMedian,
            argb = colors.paper.copy(alpha = 0.84f).toArgb(),
            strokeWidth = 9.6f,
            dotRadius = 8.5f,
        )
        drawPosterSeries(
            series = data.consensusMedian,
            argb = colors.ink.toArgb(),
            strokeWidth = 5.6f,
            dotRadius = 7f,
        )

        // Discreet right-aligned freezing hairline tag ("32°" or "0°") placed on the clearest side of
        // the dashed line with a borderless paper halo so curves never obscure it in Light or OLED Dark.
        if (freezingRef != null && freezingY.isFinite()) {
            val rightStart = (n - 3).coerceAtLeast(0)
            val rightEdgeYs = ArrayList<Float>(16)
            for (i in rightStart until n) {
                val medV = data.consensusMedian[i]
                if (medV.isFinite()) rightEdgeYs.add(yFor(medV))
                for (series in data.modelSeries) {
                    val mv = series[i]
                    if (mv.isFinite()) rightEdgeYs.add(yFor(mv))
                }
            }
            val tagBaselineY = resolveFreezingTagBaselineY(
                freezingY = freezingY,
                plotTop = plot.top,
                plotBottom = plot.bottom,
                rightEdgeCurveYs = rightEdgeYs,
            )
            val tagX = plot.right - 4f
            val freezingTagHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.paper.copy(alpha = 0.90f).toArgb()
                textSize = 20f
                this.typeface = emphasisTypeface
                fontFeatureSettings = "tnum"
                textAlign = Paint.Align.RIGHT
                style = Paint.Style.STROKE
                strokeWidth = 5f
                strokeJoin = Paint.Join.ROUND
            }
            val freezingTagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.rainColor.copy(alpha = if (colors.isDark) 0.92f else 0.86f).toArgb()
                textSize = 20f
                this.typeface = emphasisTypeface
                fontFeatureSettings = "tnum"
                textAlign = Paint.Align.RIGHT
            }
            canvas.drawText(freezingRef.label, tagX, tagBaselineY, freezingTagHaloPaint)
            canvas.drawText(freezingRef.label, tagX, tagBaselineY, freezingTagPaint)
        }

        // Day-anchored X-axis time ticks along the reserved bottom gutter
        val xLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.softInk.toArgb()
            textSize = 22f
            this.typeface = typeface
            fontFeatureSettings = "tnum"
        }
        val tzId = comparison.city.timeZoneId
        val ticks = buildPosterAxisTicks(
            epochMillis = data.epochMillis,
            selectedDayIndex = selectedDayIndex,
            timeZoneId = tzId,
            use24Hour = use24Hour,
        )
        val xBaselineY = rect.bottom - 2f
        ticks.forEachIndexed { pos, tick ->
            xLabelPaint.typeface = if (pos == 0) emphasisTypeface else typeface
            val cx = xFor(tick.index)
            xLabelPaint.textAlign = when {
                ticks.size == 1 -> Paint.Align.CENTER
                pos == 0 -> Paint.Align.LEFT
                pos == ticks.lastIndex -> Paint.Align.RIGHT
                else -> Paint.Align.CENTER
            }
            val drawX = when {
                ticks.size == 1 -> plot.centerX()
                pos == 0 -> plot.left
                pos == ticks.lastIndex -> plot.right
                else -> cx
            }
            canvas.drawText(tick.label, drawX, xBaselineY, xLabelPaint)
        }
    }

    internal const val MODELS_COMPARED_HEADER = "MODELS COMPARED"
    internal const val LEGEND_CONSENSUS_LABEL = "Consensus"
    internal const val LEGEND_SPREAD_LABEL = "Spread"

    internal data class ShareCardPaletteSpec(
        val paperArgb: Int,
        val inkArgb: Int,
        val highConfidenceArgb: Int,
        val mediumConfidenceArgb: Int,
        val lowConfidenceArgb: Int,
        val modelArgbs: Map<WeatherModel, Int>,
    )

    internal fun paletteSpec(isDark: Boolean): ShareCardPaletteSpec {
        val colors = if (isDark) DarkSkysplitColors else LightSkysplitColors
        return ShareCardPaletteSpec(
            paperArgb = colors.paper.toArgb(),
            inkArgb = colors.ink.toArgb(),
            highConfidenceArgb = colors.positive.toArgb(),
            mediumConfidenceArgb = colors.caution.toArgb(),
            lowConfidenceArgb = colors.danger.toArgb(),
            modelArgbs = WeatherModel.entries.associateWith { colors.modelColor(it).toArgb() },
        )
    }

    internal data class CompactLegendLayout(
        val consensusLineStartX: Float,
        val consensusLineEndX: Float,
        val consensusLabelRightX: Float,
        val spreadSwatchLeftX: Float,
        val spreadSwatchRightX: Float,
        val spreadLabelRightX: Float,
    )

    internal fun computeCompactLegendLayout(
        rightEdge: Float,
        consensusLabelWidth: Float,
        spreadLabelWidth: Float,
    ): CompactLegendLayout {
        val swatchW = 20f
        val swatchToLabelGap = 9f
        val itemGap = 24f
        val lineW = 24f
        val lineToLabelGap = 9f

        val spreadLabelRight = rightEdge
        val spreadSwatchRight = spreadLabelRight - spreadLabelWidth - swatchToLabelGap
        val spreadSwatchLeft = spreadSwatchRight - swatchW

        val consensusLabelRight = spreadSwatchLeft - itemGap
        val consensusLineEnd = consensusLabelRight - consensusLabelWidth - lineToLabelGap
        val consensusLineStart = consensusLineEnd - lineW

        return CompactLegendLayout(
            consensusLineStartX = consensusLineStart,
            consensusLineEndX = consensusLineEnd,
            consensusLabelRightX = consensusLabelRight,
            spreadSwatchLeftX = spreadSwatchLeft,
            spreadSwatchRightX = spreadSwatchRight,
            spreadLabelRightX = spreadLabelRight,
        )
    }

    private fun drawCompactChartLegend(
        canvas: Canvas,
        rightEdge: Float,
        baselineY: Float,
        colors: SkysplitColors,
        typeface: Typeface,
    ) {
        val legendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.softInk.toArgb()
            textSize = 21f
            this.typeface = typeface
            fontFeatureSettings = "tnum"
            textAlign = Paint.Align.RIGHT
        }
        val spreadW = legendPaint.measureText(LEGEND_SPREAD_LABEL)
        val consensusW = legendPaint.measureText(LEGEND_CONSENSUS_LABEL)
        val layout = computeCompactLegendLayout(
            rightEdge = rightEdge,
            consensusLabelWidth = consensusW,
            spreadLabelWidth = spreadW,
        )
        val midY = baselineY - 7.5f

        // Rightmost: [rounded swatch] Spread
        canvas.drawText(LEGEND_SPREAD_LABEL, layout.spreadLabelRightX, baselineY, legendPaint)
        val swatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.copy(alpha = if (colors.isDark) 0.24f else 0.16f).toArgb()
            style = Paint.Style.FILL
        }
        val swatchHalfH = 6f
        val swatchRect = RectF(
            layout.spreadSwatchLeftX,
            midY - swatchHalfH,
            layout.spreadSwatchRightX,
            midY + swatchHalfH,
        )
        canvas.drawRoundRect(swatchRect, 3.5f, 3.5f, swatchPaint)

        // Left of Spread: [solid ink line] Consensus
        canvas.drawText(LEGEND_CONSENSUS_LABEL, layout.consensusLabelRightX, baselineY, legendPaint)
        val consensusLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.toArgb()
            style = Paint.Style.STROKE
            strokeWidth = 4.4f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(
            layout.consensusLineStartX,
            midY,
            layout.consensusLineEndX,
            midY,
            consensusLinePaint,
        )
    }

    private fun appendMonotoneCubicToPath(
        path: Path,
        xs: FloatArray,
        ys: FloatArray,
        minY: Float,
        maxY: Float,
    ) {
        if (xs.isEmpty()) return
        path.moveTo(xs[0], ys[0])
        val segments = MonotoneHermiteSpline.computeSegments(xs, ys, minY = minY, maxY = maxY)
        for (seg in segments) {
            path.cubicTo(seg.c1x, seg.c1y, seg.c2x, seg.c2y, seg.endX, seg.endY)
        }
    }

    private fun createWeightedTypeface(base: Typeface, weight: Int, boldFallback: Boolean): Typeface {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(base, weight, false)
        } else {
            Typeface.create(base, if (boldFallback) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun loadTypeface(context: Context): Typeface {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { ResourcesCompat.getFont(context, R.font.geist) }.getOrNull()
                ?: Typeface.SANS_SERIF
        } else {
            Typeface.SANS_SERIF
        }
    }
}
