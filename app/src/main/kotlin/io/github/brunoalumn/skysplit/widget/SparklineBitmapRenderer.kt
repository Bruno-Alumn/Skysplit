package io.github.brunoalumn.skysplit.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.ui.theme.DarkSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.LightSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure Android [Canvas] renderer producing a lightweight, high-DPI multi-model sparkline [Bitmap]
 * for [SparklineWidgetProvider].
 *
 * Dimensions are strictly bounded (<= 640×180 px, ~350 KB max) so RemoteViews Binder IPC
 * stays well below Android's 1 MB transaction limit across API 24–37.
 */
object SparklineBitmapRenderer {

    private const val MAX_WIDTH_PX = 640
    private const val MAX_HEIGHT_PX = 180
    private const val MIN_WIDTH_PX = 240
    private const val MIN_HEIGHT_PX = 84

    fun render(
        context: Context,
        model: SparklineWidgetModel,
        widthDp: Int,
        heightDp: Int,
        isDark: Boolean,
    ): Bitmap? {
        if (!model.hasSparkline) return null

        val density = context.resources.displayMetrics.density.coerceIn(1f, 3f)
        val rawW = (widthDp * density).roundToInt().coerceIn(MIN_WIDTH_PX, MAX_WIDTH_PX)
        val rawH = (heightDp * density).roundToInt().coerceIn(MIN_HEIGHT_PX, MAX_HEIGHT_PX)
        val scale = rawW.toFloat() / widthDp.coerceAtLeast(120).toFloat()

        val colors = if (isDark) DarkSkysplitColors else LightSkysplitColors
        val bitmap = createBitmap(rawW, rawH)
        val canvas = Canvas(bitmap)

        val typeface = loadTypeface(context)
        val mediumTypeface = Typeface.create(typeface, Typeface.BOLD)

        val textSizePx = 10f * scale
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.softInk.toArgb()
            textSize = textSizePx
            this.typeface = typeface
        }

        val leftLabelPad = max(
            model.highTempLabel?.let { labelPaint.measureText(it) } ?: 0f,
            model.lowTempLabel?.let { labelPaint.measureText(it) } ?: 0f,
        ) + 7f * scale

        val topPad = 8f * scale
        val bottomAxisHeight = 14f * scale
        val rightPad = 5f * scale

        val plot = RectF(
            leftLabelPad,
            topPad,
            rawW - rightPad,
            rawH - bottomAxisHeight,
        )
        if (plot.width() <= 16f || plot.height() <= 16f) {
            return bitmap
        }

        val samples = model.samples
        val lastIdx = (samples.size - 1).coerceAtLeast(1)
        val span = (model.maxBound - model.minBound).coerceAtLeast(0.1)

        fun xFor(index: Int): Float = plot.left + plot.width() * index / lastIdx
        fun yFor(temp: Double): Float {
            val normalized = ((temp - model.minBound) / span).coerceIn(0.0, 1.0).toFloat()
            return plot.bottom - plot.height() * normalized
        }

        // Subtle top & bottom hairline guides
        val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.hairline.toArgb()
            strokeWidth = max(1f, 0.8f * scale)
        }
        canvas.drawLine(plot.left, plot.top, plot.right, plot.top, guidePaint)
        canvas.drawLine(plot.left, plot.bottom, plot.right, plot.bottom, guidePaint)

        // Left min/max temperature bounds
        labelPaint.textAlign = Paint.Align.RIGHT
        model.highTempLabel?.let { hi ->
            canvas.drawText(hi, plot.left - 5f * scale, plot.top + textSizePx * 0.72f, labelPaint)
        }
        model.lowTempLabel?.let { lo ->
            canvas.drawText(lo, plot.left - 5f * scale, plot.bottom, labelPaint)
        }

        // Precipitation capsules along the baseline whenever rain is forecast
        if (model.peakRainMm >= ConsensusEngine.RAIN_THRESHOLD_MM) {
            val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.rainColor.copy(alpha = if (isDark) 0.55f else 0.45f).toArgb()
                style = Paint.Style.FILL
            }
            val rainScaleMax = max(model.peakRainMm, 3.0)
            val maxBarHeight = plot.height() * 0.34f
            val stepPx = plot.width() / samples.size.coerceAtLeast(1)
            val barHalfW = (stepPx * 0.28f).coerceIn(1.5f * scale, 4.5f * scale)
            val barRadius = barHalfW
            val barRect = RectF()
            for (i in samples.indices) {
                val rain = samples[i].rainMm
                if (rain < ConsensusEngine.RAIN_THRESHOLD_MM) continue
                val ratio = sqrt((rain / rainScaleMax).coerceIn(0.0, 1.0)).toFloat()
                val h = max(3f * scale, maxBarHeight * ratio)
                val cx = xFor(i)
                barRect.set(
                    max(plot.left, cx - barHalfW),
                    plot.bottom - h,
                    min(plot.right, cx + barHalfW),
                    plot.bottom,
                )
                canvas.drawRoundRect(barRect, barRadius, barRadius, rainPaint)
            }
        }

        // Translucent multi-model spread band
        val bandPath = Path()
        bandPath.moveTo(xFor(0), yFor(samples[0].maxTemp))
        for (i in 1 until samples.size) {
            bandPath.lineTo(xFor(i), yFor(samples[i].maxTemp))
        }
        for (i in samples.indices.reversed()) {
            bandPath.lineTo(xFor(i), yFor(samples[i].minTemp))
        }
        bandPath.close()
        val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.copy(alpha = if (isDark) 0.14f else 0.08f).toArgb()
            style = Paint.Style.FILL
        }
        canvas.drawPath(bandPath, bandPaint)

        // Subtle per-model curves in each model's signature hue
        val modelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.2f, 1.1f * scale)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path()
        val modelAlpha = if (isDark) 0.52f else 0.42f
        for (series in model.modelSeries) {
            modelPaint.color = colors.modelColor(series.model).copy(alpha = modelAlpha).toArgb()
            path.reset()
            var started = false
            for (i in series.values.indices) {
                val value = series.values[i]
                if (value == null) {
                    started = false
                    continue
                }
                val px = xFor(i)
                val py = yFor(value)
                if (!started) {
                    path.moveTo(px, py)
                    started = true
                } else {
                    path.lineTo(px, py)
                }
            }
            if (started) {
                canvas.drawPath(path, modelPaint)
            }
        }

        // Bold consensus median line
        val consensusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.toArgb()
            style = Paint.Style.STROKE
            strokeWidth = max(2.2f, 2.2f * scale)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        path.reset()
        path.moveTo(xFor(0), yFor(samples[0].medianTemp))
        for (i in 1 until samples.size) {
            path.lineTo(xFor(i), yFor(samples[i].medianTemp))
        }
        canvas.drawPath(path, consensusPaint)

        // Crisp "Now" indicator dot at index 0
        val dotHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.paper.toArgb()
            style = Paint.Style.FILL
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.toArgb()
            style = Paint.Style.FILL
        }
        val nowX = xFor(0)
        val nowY = yFor(samples[0].medianTemp)
        canvas.drawCircle(nowX, nowY, 4.2f * scale, dotHaloPaint)
        canvas.drawCircle(nowX, nowY, 2.7f * scale, dotPaint)

        // Bottom X-axis time ticks with overlap prevention on narrow widgets & 12h AM/PM labels
        val axisY = rawH - 2f * scale
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.softInk.toArgb()
            textSize = 9.5f * scale
            this.typeface = typeface
        }
        val minTickGapPx = 6f * scale
        var lastTickRight = Float.NEGATIVE_INFINITY
        val lastTickIdx = model.axisTicks.lastIndex
        for ((idx, tick) in model.axisTicks.withIndex()) {
            val rawX = plot.left + plot.width() * tick.fraction
            axisPaint.typeface = if (idx == 0) mediumTypeface else typeface
            val labelWidth = axisPaint.measureText(tick.label)
            val leftEdge: Float
            val drawX: Float
            when {
                tick.fraction <= 0.02f -> {
                    axisPaint.textAlign = Paint.Align.LEFT
                    drawX = rawX
                    leftEdge = rawX
                }
                tick.fraction >= 0.98f -> {
                    axisPaint.textAlign = Paint.Align.RIGHT
                    drawX = rawX
                    leftEdge = rawX - labelWidth
                }
                else -> {
                    axisPaint.textAlign = Paint.Align.CENTER
                    drawX = rawX
                    leftEdge = rawX - labelWidth / 2f
                }
            }
            // Always draw first and last ticks if they fit; drop interior ticks that would collide.
            val collidesWithPrev = leftEdge < lastTickRight + minTickGapPx
            val collidesWithEnd = idx in 1 until lastTickIdx && lastTickIdx > 0 && run {
                val endTick = model.axisTicks[lastTickIdx]
                val endWidth = axisPaint.measureText(endTick.label)
                val endLeft = plot.left + plot.width() * endTick.fraction - endWidth
                (leftEdge + labelWidth + minTickGapPx) > endLeft
            }
            if (!collidesWithPrev && !collidesWithEnd) {
                canvas.drawText(tick.label, drawX, axisY, axisPaint)
                lastTickRight = leftEdge + labelWidth
            }
        }

        return bitmap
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
