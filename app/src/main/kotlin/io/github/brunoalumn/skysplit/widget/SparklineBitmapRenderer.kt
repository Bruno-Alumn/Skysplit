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
import io.github.brunoalumn.skysplit.core.engine.CubicBezierSegment
import io.github.brunoalumn.skysplit.core.engine.MonotoneHermiteSpline
import io.github.brunoalumn.skysplit.ui.theme.DarkSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.LightSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Uniformly scaled pixel dimensions and scale factor for [SparklineBitmapRenderer]. */
data class SparklineBitmapGeometry(
    val widthPx: Int,
    val heightPx: Int,
    val scale: Float,
) {
    val estimatedBytes: Long
        get() = widthPx.toLong() * heightPx.toLong() * 4L
}

/**
 * Pure Android [Canvas] renderer producing a lightweight, high-DPI multi-model sparkline [Bitmap]
 * for [SparklineWidgetProvider].
 *
 * Dimensions are uniformly scaled and strictly bounded (<= 420 KB ARGB_8888) so RemoteViews
 * Binder IPC stays well below Android's 1 MB transaction limit across API 24–37 without aspect
 * ratio distortion.
 */
object SparklineBitmapRenderer {

    internal const val MIN_WIDTH_DP = 104
    internal const val MAX_WIDTH_DP = 480
    internal const val MIN_HEIGHT_DP = 40
    internal const val MAX_HEIGHT_DP = 220

    internal const val MAX_WIDTH_PX = 640
    internal const val MAX_HEIGHT_PX = 240
    internal const val MAX_BITMAP_BYTES = 420_000L
    internal const val MAX_DUAL_BITMAP_BYTES = 200_000L

    /**
     * Returns original indices of finite samples in [samples] so per-model series stay index-aligned
     * even if a synthetic or partially corrupt model contains non-finite sample entries.
     */
    internal fun alignFiniteSampleIndices(samples: List<SparklineSample>): List<Int> {
        val indices = ArrayList<Int>(samples.size)
        for (i in samples.indices) {
            val s = samples[i]
            if (s.minTemp.isFinite() && s.medianTemp.isFinite() && s.maxTemp.isFinite()) {
                indices.add(i)
            }
        }
        return indices
    }

    /**
     * Computes uniform `(widthPx, heightPx, scale)` matching `(widthDp, heightDp)` aspect ratio
     * while strictly respecting [MAX_WIDTH_PX], [MAX_HEIGHT_PX], and [maxBitmapBytes].
     */
    fun computeRenderGeometry(
        widthDp: Int,
        heightDp: Int,
        density: Float,
        maxBitmapBytes: Long = MAX_BITMAP_BYTES,
    ): SparklineBitmapGeometry? {
        if (widthDp < MIN_WIDTH_DP || heightDp < MIN_HEIGHT_DP) return null
        val safeW = widthDp.coerceIn(MIN_WIDTH_DP, MAX_WIDTH_DP)
        val safeH = heightDp.coerceIn(MIN_HEIGHT_DP, MAX_HEIGHT_DP)
        val safeDensity = if (density.isFinite()) density.coerceIn(1f, 3f) else 1f
        val safeMaxBytes = maxBitmapBytes.coerceIn(16_384L, MAX_BITMAP_BYTES)

        var scale = minOf(
            safeDensity,
            MAX_WIDTH_PX.toFloat() / safeW.toFloat(),
            MAX_HEIGHT_PX.toFloat() / safeH.toFloat(),
        ).coerceAtLeast(0.5f)

        var pxW = (safeW * scale).roundToInt().coerceIn(1, MAX_WIDTH_PX)
        var pxH = (safeH * scale).roundToInt().coerceIn(1, MAX_HEIGHT_PX)

        val bytes = pxW.toLong() * pxH.toLong() * 4L
        if (bytes > safeMaxBytes) {
            val shrink = sqrt(safeMaxBytes.toDouble() / bytes.toDouble()).toFloat()
            scale *= shrink
            pxW = floor(pxW * shrink).toInt().coerceAtLeast(1)
            pxH = floor(pxH * shrink).toInt().coerceAtLeast(1)
        }

        return SparklineBitmapGeometry(
            widthPx = pxW,
            heightPx = pxH,
            scale = scale,
        )
    }

    fun render(
        context: Context,
        model: SparklineWidgetModel,
        widthDp: Int,
        heightDp: Int,
        isDark: Boolean,
        maxBitmapBytes: Long = MAX_BITMAP_BYTES,
    ): Bitmap? {
        if (!model.hasSparkline) return null
        val finiteIndices = alignFiniteSampleIndices(model.samples)
        if (finiteIndices.size < 2 || !model.minBound.isFinite() || !model.maxBound.isFinite()) {
            return null
        }
        val finiteSamples = finiteIndices.map { model.samples[it] }

        val geometry = computeRenderGeometry(
            widthDp = widthDp,
            heightDp = heightDp,
            density = context.resources.displayMetrics.density,
            maxBitmapBytes = maxBitmapBytes,
        ) ?: return null

        val rawW = geometry.widthPx
        val rawH = geometry.heightPx
        val scale = geometry.scale

        val colors = if (isDark) DarkSkysplitColors else LightSkysplitColors
        val bitmap = try {
            createBitmap(rawW, rawH)
        } catch (_: OutOfMemoryError) {
            return null
        }
        val canvas = Canvas(bitmap)

        val typeface = loadTypeface(context)
        val mediumTypeface = Typeface.create(typeface, Typeface.BOLD)

        val isTightHeight = heightDp <= 56
        val textSizePx = (if (isTightHeight) 9f else 10f) * scale
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.softInk.toArgb()
            textSize = textSizePx
            this.typeface = typeface
            fontFeatureSettings = "tnum"
        }

        val leftLabelPad = max(
            model.highTempLabel?.let { labelPaint.measureText(it) } ?: 0f,
            model.lowTempLabel?.let { labelPaint.measureText(it) } ?: 0f,
        ) + 6.5f * scale

        val topPad = (if (isTightHeight) 5.5f else 8f) * scale
        val bottomAxisHeight = (if (isTightHeight) 12.5f else 14f) * scale
        val rightPad = 5f * scale

        val plot = RectF(
            leftLabelPad,
            topPad,
            rawW - rightPad,
            rawH - bottomAxisHeight,
        )
        if (plot.width() <= 16f || plot.height() <= 14f) {
            bitmap.recycle()
            return null
        }

        val lastIdx = (finiteSamples.size - 1).coerceAtLeast(1)
        val span = (model.maxBound - model.minBound).takeIf { it.isFinite() && it > 0.0 }?.coerceAtLeast(0.1) ?: 1.0

        fun xFor(index: Int): Float = plot.left + plot.width() * index / lastIdx
        fun yFor(temp: Double): Float {
            val safeTemp = if (temp.isFinite()) temp else model.minBound
            val normalized = ((safeTemp - model.minBound) / span).coerceIn(0.0, 1.0).toFloat()
            return plot.bottom - plot.height() * normalized
        }

        // Subtle top & bottom hairline guides
        val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.hairline.toArgb()
            strokeWidth = max(1f, 0.8f * scale)
        }
        canvas.drawLine(plot.left, plot.top, plot.right, plot.top, guidePaint)
        canvas.drawLine(plot.left, plot.bottom, plot.right, plot.bottom, guidePaint)

        // Left min/max temperature bounds (collision-guarded on tight heights)
        labelPaint.textAlign = Paint.Align.RIGHT
        val highBaseline = plot.top + textSizePx * 0.72f
        val lowBaseline = plot.bottom
        model.highTempLabel?.let { hi ->
            canvas.drawText(hi, plot.left - 5f * scale, highBaseline, labelPaint)
        }
        model.lowTempLabel?.let { lo ->
            if (lowBaseline - highBaseline >= textSizePx * 1.15f) {
                canvas.drawText(lo, plot.left - 5f * scale, lowBaseline, labelPaint)
            }
        }

        // Precipitation capsules along the baseline whenever rain is forecast
        val safePeakRain = if (model.peakRainMm.isFinite()) model.peakRainMm else 0.0
        if (safePeakRain >= ConsensusEngine.RAIN_THRESHOLD_MM) {
            val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.rainColor.copy(alpha = if (isDark) 0.55f else 0.45f).toArgb()
                style = Paint.Style.FILL
            }
            val rainScaleMax = max(safePeakRain, 3.0)
            val maxBarHeight = plot.height() * 0.34f
            val stepPx = plot.width() / finiteSamples.size.coerceAtLeast(1)
            val barHalfW = (stepPx * 0.28f).coerceIn(1.5f * scale, 4.5f * scale)
            val barRadius = barHalfW
            val barRect = RectF()
            for (i in finiteSamples.indices) {
                val rain = finiteSamples[i].rainMm
                if (!rain.isFinite() || rain < ConsensusEngine.RAIN_THRESHOLD_MM) continue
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

        // Translucent Fritsch–Carlson monotone cubic Hermite spread band
        val sampleCount = finiteSamples.size
        val sampleXs = FloatArray(sampleCount) { xFor(it) }
        val maxYs = FloatArray(sampleCount) { yFor(finiteSamples[it].maxTemp) }
        val minYs = FloatArray(sampleCount) { yFor(finiteSamples[it].minTemp) }
        val medianYs = FloatArray(sampleCount) { yFor(finiteSamples[it].medianTemp) }

        val upperBandSegs = computeSplineSegments(sampleXs, maxYs, plot.top, plot.bottom)
        val lowerBandSegs = computeSplineSegments(sampleXs, minYs, plot.top, plot.bottom)
        val bandPath = Path()
        bandPath.moveTo(sampleXs[0], maxYs[0])
        for (seg in upperBandSegs) {
            bandPath.cubicTo(seg.c1x, seg.c1y, seg.c2x, seg.c2y, seg.endX, seg.endY)
        }
        bandPath.lineTo(sampleXs[sampleCount - 1], minYs[sampleCount - 1])
        for (seg in lowerBandSegs.asReversed()) {
            bandPath.cubicTo(seg.c2x, seg.c2y, seg.c1x, seg.c1y, seg.startX, seg.startY)
        }
        bandPath.close()
        val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.copy(alpha = if (isDark) 0.14f else 0.08f).toArgb()
            style = Paint.Style.FILL
        }
        canvas.drawPath(bandPath, bandPaint)

        // Smooth Fritsch–Carlson monotone per-model curves in each model's signature hue
        val modelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.2f, 1.15f * scale)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val modelDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val path = Path()
        val modelAlpha = if (isDark) 0.58f else 0.48f
        val runXs = ArrayList<Float>(sampleCount)
        val runYs = ArrayList<Float>(sampleCount)
        fun flushModelRun() {
            val count = runXs.size
            if (count == 1) {
                canvas.drawCircle(runXs[0], runYs[0], max(1.5f, 1.4f * scale), modelDotPaint)
            } else if (count >= 2) {
                val xs = FloatArray(count) { runXs[it] }
                val ys = FloatArray(count) { runYs[it] }
                val segs = computeSplineSegments(xs, ys, plot.top, plot.bottom)
                path.moveTo(xs[0], ys[0])
                for (seg in segs) {
                    path.cubicTo(seg.c1x, seg.c1y, seg.c2x, seg.c2y, seg.endX, seg.endY)
                }
            }
            runXs.clear()
            runYs.clear()
        }
        for (series in model.modelSeries) {
            val seriesColor = colors.modelColor(series.model).copy(alpha = modelAlpha).toArgb()
            modelPaint.color = seriesColor
            modelDotPaint.color = seriesColor
            path.reset()
            runXs.clear()
            runYs.clear()
            for (i in finiteIndices.indices) {
                val origIdx = finiteIndices[i]
                val value = series.values.getOrNull(origIdx)?.takeIf { it.isFinite() }
                if (value == null) {
                    flushModelRun()
                    continue
                }
                runXs.add(sampleXs[i])
                runYs.add(yFor(value))
            }
            flushModelRun()
            if (!path.isEmpty) {
                canvas.drawPath(path, modelPaint)
            }
        }

        // Bold smooth Fritsch–Carlson consensus median spline (with subtle paper halo for separation)
        val consensusSegs = computeSplineSegments(sampleXs, medianYs, plot.top, plot.bottom)
        path.reset()
        path.moveTo(sampleXs[0], medianYs[0])
        for (seg in consensusSegs) {
            path.cubicTo(seg.c1x, seg.c1y, seg.c2x, seg.c2y, seg.endX, seg.endY)
        }
        val consensusHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.paper.copy(alpha = 0.84f).toArgb()
            style = Paint.Style.STROKE
            strokeWidth = max(3.8f, 3.8f * scale)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(path, consensusHaloPaint)
        val consensusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.ink.toArgb()
            style = Paint.Style.STROKE
            strokeWidth = max(2.2f, 2.2f * scale)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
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
        val nowY = yFor(finiteSamples[0].medianTemp)
        canvas.drawCircle(nowX, nowY, 4.2f * scale, dotHaloPaint)
        canvas.drawCircle(nowX, nowY, 2.7f * scale, dotPaint)

        // Bottom X-axis time ticks with overlap prevention on narrow widgets & 12h AM/PM labels
        val axisY = rawH - 1.5f * scale
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.softInk.toArgb()
            textSize = (if (isTightHeight) 8.8f else 9.5f) * scale
            this.typeface = typeface
            fontFeatureSettings = "tnum"
        }
        val minTickGapPx = 6f * scale
        var lastTickRight = Float.NEGATIVE_INFINITY
        val lastTickIdx = model.axisTicks.lastIndex
        for ((idx, tick) in model.axisTicks.withIndex()) {
            if (!tick.fraction.isFinite() || tick.label.isBlank()) continue
            val clampedFraction = tick.fraction.coerceIn(0f, 1f)
            val rawX = plot.left + plot.width() * clampedFraction
            axisPaint.typeface = if (idx == 0) mediumTypeface else typeface
            val labelWidth = axisPaint.measureText(tick.label)
            val leftEdge: Float
            val drawX: Float
            when {
                clampedFraction <= 0.02f -> {
                    axisPaint.textAlign = Paint.Align.LEFT
                    drawX = rawX
                    leftEdge = rawX
                }
                clampedFraction >= 0.98f -> {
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
                val endLeft = plot.left + plot.width() * endTick.fraction.coerceIn(0f, 1f) - endWidth
                (leftEdge + labelWidth + minTickGapPx) > endLeft
            }
            if (!collidesWithPrev && !collidesWithEnd) {
                canvas.drawText(tick.label, drawX, axisY, axisPaint)
                lastTickRight = leftEdge + labelWidth
            }
        }

        return bitmap
    }

    internal fun computeSplineSegments(
        xs: FloatArray,
        ys: FloatArray,
        minY: Float = Float.NEGATIVE_INFINITY,
        maxY: Float = Float.POSITIVE_INFINITY,
    ): List<CubicBezierSegment> = MonotoneHermiteSpline.computeSegments(xs, ys, minY = minY, maxY = maxY)

    private fun loadTypeface(context: Context): Typeface {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { ResourcesCompat.getFont(context, R.font.geist) }.getOrNull()
                ?: Typeface.SANS_SERIF
        } else {
            Typeface.SANS_SERIF
        }
    }
}
