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
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.ui.theme.DarkSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.LightSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.SkysplitColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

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
            val clip = ClipData.newRawUri("Skysplit forecast", uri)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = clip
                putExtra(
                    Intent.EXTRA_TEXT,
                    "${comparison.city.name} · ${comparison.summaryHeadline.ifBlank { "Skysplit forecast" }}",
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

        // Header: City + Skysplit wordmark
        inkPaint.textSize = 52f
        canvas.drawText(comparison.city.name, pad, 118f, inkPaint)

        softPaint.textSize = 28f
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

        // Hero consensus number
        val current = comparison.current
        val currentTemp = current?.temperatureC?.median
        inkPaint.textSize = 140f
        val heroTemp = currentTemp?.let { formatTemperature(it, settings.tempUnit) } ?: "--°"
        canvas.drawText(heroTemp, pad, 344f, inkPaint)

        if (current != null) {
            val agrColor = colors.agreementColor(current.agreement).toArgb()
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = agrColor }
            canvas.drawCircle(WIDTH - pad - 240f, 278f, 10f, dotPaint)

            inkPaint.textSize = 32f
            val agrText = "${agreementLabel(current.agreement)} agreement"
            canvas.drawText(agrText, WIDTH - pad - 216f, 290f, inkPaint)

            current.temperatureC?.takeIf { it.count >= 2 }?.let { env ->
                softPaint.textSize = 28f
                val spreadStr = "${formatHalfSpread(env, MetricKind.TEMP, settings)} across ${env.count} models"
                canvas.drawText(spreadStr, WIDTH - pad - 240f, 336f, softPaint)
            }
        }

        // Multi-model chart panel
        val chartRect = RectF(pad, 410f, WIDTH - pad, 860f)
        drawPosterChart(canvas, chartRect, comparison, metric, selectedDayIndex, settings, colors, baseTypeface)

        canvas.drawLine(pad, 904f, WIDTH - pad, 904f, linePaint)

        // Active models snapshot grid
        softPaint.textSize = 24f
        canvas.drawText("MODELS COMPARED", pad, 954f, softPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val colWidth = (WIDTH - pad * 2) / 2f
        comparison.models.take(6).forEachIndexed { idx, model ->
            val col = idx % 2
            val row = idx / 2
            val x = pad + col * colWidth
            val y = 1010f + row * 68f
            dotPaint.color = colors.modelColor(model).toArgb()
            canvas.drawCircle(x + 12f, y - 10f, 9f, dotPaint)

            inkPaint.textSize = 30f
            inkPaint.typeface = baseTypeface
            canvas.drawText(model.displayName, x + 36f, y, inkPaint)

            val valText = current?.modelValues?.get(model)?.valueFor(metric)
                ?.let { formatMetricValue(it, metric, settings) } ?: "–"
            inkPaint.typeface = boldTypeface
            inkPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(valText, x + colWidth - 36f, y, inkPaint)
            inkPaint.textAlign = Paint.Align.LEFT
        }

        // Footer insights
        canvas.drawLine(pad, 1214f, WIDTH - pad, 1214f, linePaint)
        softPaint.textSize = 26f
        val footer = comparison.summaryHeadline.ifBlank {
            "${comparison.models.size} weather models · Open-Meteo & MET Norway"
        }
        canvas.drawText(footer.take(72), pad, 1272f, softPaint)

        return bitmap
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
        val window = hourlyWindowForSelection(comparison, selectedDayIndex)
        val hours = window.points
        if (hours.size < 2) return

        val allValues = mutableListOf<Double>()
        for (h in hours) {
            h.envelopeFor(metric)?.let { env ->
                allValues.add(convertMetric(env.min, metric, settings))
                allValues.add(convertMetric(env.max, metric, settings))
            }
        }
        if (allValues.isEmpty()) return
        var minV = allValues.min()
        var maxV = allValues.max()
        if (maxV - minV < 1.0) {
            minV -= 1.0
            maxV += 1.0
        }
        val span = (maxV - minV).coerceAtLeast(0.1)
        val plot = RectF(rect.left + 72f, rect.top + 20f, rect.right, rect.bottom - 36f)

        fun xFor(i: Int): Float = plot.left + plot.width() * i / (hours.size - 1).coerceAtLeast(1)
        fun yFor(v: Double): Float = plot.bottom - (plot.height() * ((v - minV) / span)).toFloat()

        // Gridlines & Y labels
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
        for (step in 0..3) {
            val v = minV + span * step / 3.0
            val y = yFor(v)
            canvas.drawLine(plot.left, y, plot.right, y, gridPaint)
            canvas.drawText(String.format(Locale.getDefault(), "%.0f", v), plot.left - 16f, y + 8f, labelPaint)
        }

        // Spread band
        val bandPath = Path()
        var started = false
        for (i in hours.indices) {
            val env = hours[i].envelopeFor(metric) ?: continue
            val px = xFor(i)
            val py = yFor(convertMetric(env.max, metric, settings))
            if (!started) {
                bandPath.moveTo(px, py)
                started = true
            } else {
                bandPath.lineTo(px, py)
            }
        }
        if (started) {
            for (i in hours.indices.reversed()) {
                val env = hours[i].envelopeFor(metric) ?: continue
                bandPath.lineTo(xFor(i), yFor(convertMetric(env.min, metric, settings)))
            }
            bandPath.close()
            val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.ink.copy(alpha = if (colors.isDark) 0.12f else 0.08f).toArgb()
                style = Paint.Style.FILL
            }
            canvas.drawPath(bandPath, bandPaint)
        }

        // Per-model curves
        val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path()
        for (model in comparison.models) {
            curvePaint.color = colors.modelColor(model).toArgb()
            path.reset()
            var drawing = false
            for (i in hours.indices) {
                val raw = hours[i].modelValues[model]?.valueFor(metric)
                if (raw == null) {
                    drawing = false
                    continue
                }
                val px = xFor(i)
                val py = yFor(convertMetric(raw, metric, settings))
                if (!drawing) {
                    path.moveTo(px, py)
                    drawing = true
                } else {
                    path.lineTo(px, py)
                }
            }
            canvas.drawPath(path, curvePaint)
        }

        // Consensus curve
        curvePaint.color = colors.ink.toArgb()
        curvePaint.strokeWidth = 6f
        path.reset()
        var drawing = false
        for (i in hours.indices) {
            val env = hours[i].envelopeFor(metric)
            if (env == null) {
                drawing = false
                continue
            }
            val px = xFor(i)
            val py = yFor(convertMetric(env.median, metric, settings))
            if (!drawing) {
                path.moveTo(px, py)
                drawing = true
            } else {
                path.lineTo(px, py)
            }
        }
        canvas.drawPath(path, curvePaint)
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
