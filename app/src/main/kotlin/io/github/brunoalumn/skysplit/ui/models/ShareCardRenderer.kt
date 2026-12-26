package io.github.brunoalumn.skysplit.ui.models

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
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
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.MetricKind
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
        val boldTypeface = Typeface.create(baseTypeface, Typeface.BOLD)
        val pad = 72f

        val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.toArgb()
            typeface = boldTypeface
        }
        val softPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.softInk.toArgb()
            typeface = baseTypeface
        }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.hairline.toArgb()
            strokeWidth = 2f
            style = Paint.Style.STROKE
        }

        // Header: City (ellipsized cleanly to never collide with wordmark) + Skysplit wordmark
        softPaint.textSize = 28f
        val wordmarkWidth = softPaint.measureText("SKYSPLIT")
        val maxCityWidth = (WIDTH - pad * 2f - wordmarkWidth - 32f).coerceAtLeast(160f)
        inkPaint.textSize = 52f
        val fittedCity = ellipsizeToWidth(comparison.city.name, inkPaint, maxCityWidth)
        canvas.drawText(fittedCity, pad, 118f, inkPaint)

        val tzId = comparison.city.timeZoneId
        val updatedLabel = formatDayAndTime(comparison.lastUpdatedMillis, tzId, use24Hour)
        canvas.drawText(
            "${metric.label} · ${unitLabel(metric, settings)} · $updatedLabel",
            pad,
            162f,
            softPaint,
        )

        softPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("SKYSPLIT", WIDTH - pad, 112f, softPaint)
        softPaint.textAlign = Paint.Align.LEFT

        canvas.drawLine(pad, 200f, WIDTH - pad, 200f, linePaint)

        // Hero consensus number (auto-fitted left) + right-aligned agreement column (never overflows right margin)
        val current = comparison.current
        val rightEdge = WIDTH - pad
        var rightColumnLeft = rightEdge
        if (current != null) {
            val agrColor = colors.agreementColor(current.agreement).toArgb()
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = agrColor }

            inkPaint.textSize = 32f
            inkPaint.typeface = boldTypeface
            val agrText = "${agreementLabel(current.agreement)} agreement"
            val agrWidth = inkPaint.measureText(agrText)
            inkPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(agrText, rightEdge, 290f, inkPaint)
            inkPaint.textAlign = Paint.Align.LEFT

            val dotCenterX = (rightEdge - agrWidth - 22f).coerceAtLeast(WIDTH * 0.48f)
            canvas.drawCircle(dotCenterX, 279f, 10f, dotPaint)
            rightColumnLeft = minOf(rightColumnLeft, dotCenterX - 18f)

            val tempEnv = current.temperatureC
            val spreadStr = when {
                tempEnv != null && tempEnv.count >= 2 && tempEnv.spread.isFinite() ->
                    "${formatHalfSpread(tempEnv, MetricKind.TEMP, settings)} across ${Formatters.formatCount(tempEnv.count, "model", "models")}"
                comparison.models.size == 1 -> "Single model"
                else -> null
            }
            if (spreadStr != null) {
                softPaint.textSize = 26f
                val maxSpreadW = (WIDTH * 0.52f)
                val fittedSpread = ellipsizeToWidth(spreadStr, softPaint, maxSpreadW)
                val spreadW = softPaint.measureText(fittedSpread)
                softPaint.textAlign = Paint.Align.RIGHT
                canvas.drawText(fittedSpread, rightEdge, 336f, softPaint)
                softPaint.textAlign = Paint.Align.LEFT
                rightColumnLeft = minOf(rightColumnLeft, rightEdge - spreadW)
            }
        }

        val currentTemp = current?.temperatureC?.median?.takeIf { it.isFinite() }
        val heroTemp = currentTemp?.let { formatTemperature(it, settings.tempUnit) } ?: "--°"
        val maxHeroWidth = (rightColumnLeft - pad - 24f).coerceAtLeast(220f)
        inkPaint.typeface = boldTypeface
        inkPaint.textSize = 140f
        while (inkPaint.textSize > 88f && inkPaint.measureText(heroTemp) > maxHeroWidth) {
            inkPaint.textSize -= 6f
        }
        canvas.drawText(heroTemp, pad, 344f, inkPaint)

        // Multi-model chart panel (slightly tighter when 7+ models are shown so all rows fit cleanly)
        val hasFourModelRows = comparison.models.size > 6
        val chartBottom = if (hasFourModelRows) 836f else 860f
        val chartRect = RectF(pad, 410f, WIDTH - pad, chartBottom)
        drawPosterChart(canvas, chartRect, comparison, metric, selectedDayIndex, settings, colors, baseTypeface)

        val dividerY = chartBottom + 36f
        canvas.drawLine(pad, dividerY, WIDTH - pad, dividerY, linePaint)

        // Active models snapshot grid (renders all models, including 7th model AEMET)
        softPaint.textSize = 24f
        canvas.drawText("MODELS COMPARED", pad, dividerY + 46f, softPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val colWidth = (WIDTH - pad * 2) / 2f
        val rowPitch = if (hasFourModelRows) 56f else 68f
        val firstRowY = dividerY + 96f
        comparison.models.take(8).forEachIndexed { idx, model ->
            val col = idx % 2
            val row = idx / 2
            val x = pad + col * colWidth
            val y = firstRowY + row * rowPitch
            dotPaint.color = colors.modelColor(model).toArgb()
            canvas.drawCircle(x + 12f, y - 10f, 9f, dotPaint)

            val valText = current?.modelValues?.get(model)?.valueFor(metric)
                ?.takeIf { it.isFinite() }
                ?.let { formatMetricValue(it, metric, settings) } ?: "–"
            inkPaint.textSize = if (hasFourModelRows) 28f else 30f
            inkPaint.typeface = boldTypeface
            val valWidth = inkPaint.measureText(valText)
            inkPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(valText, x + colWidth - 36f, y, inkPaint)
            inkPaint.textAlign = Paint.Align.LEFT

            inkPaint.typeface = baseTypeface
            val maxNameW = (colWidth - 72f - valWidth - 16f).coerceAtLeast(80f)
            canvas.drawText(ellipsizeToWidth(model.displayName, inkPaint, maxNameW), x + 36f, y, inkPaint)
        }

        // Footer insights (clock-aware)
        canvas.drawLine(pad, 1218f, WIDTH - pad, 1218f, linePaint)
        softPaint.textSize = 26f
        val headline = formatComparisonHeadline(comparison, use24Hour)
        val providersNote = if (WeatherModel.AEMET in comparison.models) {
            "Open-Meteo, MET Norway & AEMET"
        } else {
            "Open-Meteo & MET Norway"
        }
        val footerRaw = headline.ifBlank {
            "${Formatters.formatCount(comparison.models.size, "weather model", "weather models")} · $providersNote"
        }
        val fittedFooter = ellipsizeToWidth(footerRaw, softPaint, WIDTH - pad * 2f)
        canvas.drawText(fittedFooter, pad, 1274f, softPaint)

        return bitmap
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
                val raw = h.modelValues[model]?.valueFor(metric)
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

    private fun ellipsizeToWidth(text: String, paint: Paint, maxWidthPx: Float): String {
        if (text.isEmpty() || paint.measureText(text) <= maxWidthPx) return text
        val ellipsis = "…"
        var end = text.length - 1
        while (end > 1 && paint.measureText(text.substring(0, end) + ellipsis) > maxWidthPx) {
            end--
        }
        return text.substring(0, end.coerceAtLeast(1)).trimEnd() + ellipsis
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
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.softInk.toArgb()
            textSize = 24f
            this.typeface = typeface
            textAlign = Paint.Align.RIGHT
        }

        // Dynamic left margin so wide labels (-40, 122, 200, 8.00) never clip or overlap the plot
        val formattedTicks = scale.ticks.map { it to formatPosterTick(it, scale.decimals) }
        val widestTick = formattedTicks.maxOfOrNull { labelPaint.measureText(it.second) } ?: 56f
        val leftMargin = maxOf(84f, widestTick + 24f).coerceAtMost(rect.width() * 0.32f)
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
            canvas.drawLine(plot.left, rawY, plot.right, rawY, gridPaint)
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

        // Segmented spread band (only when >= 2 models contribute; never bridges across missing hours/time gaps)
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
                if (kotlin.math.abs(hi - lo) > 1e-6) {
                    val cx = xFor(bandStart)
                    canvas.drawLine(cx, yFor(hi), cx, yFor(lo), bandCapsulePaint)
                }
                bandStart = -1
                return
            }
            bandPath.rewind()
            bandPath.moveTo(xFor(bandStart), yFor(data.envMax[bandStart]))
            for (k in (bandStart + 1) until endExclusive) {
                bandPath.lineTo(xFor(k), yFor(data.envMax[k]))
            }
            for (k in (endExclusive - 1) downTo bandStart) {
                bandPath.lineTo(xFor(k), yFor(data.envMin[k]))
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

        // Segmented curve helper (breaks across missing/NaN/time gaps + renders dots for isolated points)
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
                if (run.first == run.last) {
                    canvas.drawCircle(xFor(run.first), yFor(series[run.first]), dotRadius, dotPaint)
                } else {
                    path.moveTo(xFor(run.first), yFor(series[run.first]))
                    for (k in (run.first + 1)..run.last) {
                        path.lineTo(xFor(k), yFor(series[k]))
                    }
                }
            }
            canvas.drawPath(path, curvePaint)
        }

        // Per-model curves
        for (mIdx in comparison.models.indices) {
            drawPosterSeries(
                series = data.modelSeries[mIdx],
                argb = colors.modelColor(comparison.models[mIdx]).toArgb(),
                strokeWidth = 4f,
                dotRadius = 5f,
            )
        }

        // Consensus curve
        drawPosterSeries(
            series = data.consensusMedian,
            argb = colors.ink.toArgb(),
            strokeWidth = 6f,
            dotRadius = 7.5f,
        )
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
