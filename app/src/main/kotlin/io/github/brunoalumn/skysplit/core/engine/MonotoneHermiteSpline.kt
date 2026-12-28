package io.github.brunoalumn.skysplit.core.engine

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Single cubic Bézier segment from `(startX, startY)` to `(endX, endY)` with control points
 * `(c1x, c1y)` and `(c2x, c2y)`.
 */
data class CubicBezierSegment(
    val startX: Float,
    val startY: Float,
    val c1x: Float,
    val c1y: Float,
    val c2x: Float,
    val c2y: Float,
    val endX: Float,
    val endY: Float,
)

/**
 * Pure, JVM-testable Fritsch–Carlson monotone cubic Hermite spline solver using Fritsch–Butland
 * weighted harmonic tangents. Guarantees C¹ continuity and strict local monotonicity (zero
 * spurious vertical overshoots between forecast samples).
 */
object MonotoneHermiteSpline {

    fun computeSegments(
        xs: FloatArray,
        ys: FloatArray,
        minY: Float = Float.NEGATIVE_INFINITY,
        maxY: Float = Float.POSITIVE_INFINITY,
    ): List<CubicBezierSegment> {
        val n = minOf(xs.size, ys.size)
        if (n < 2) return emptyList()

        val loY = if (minY.isFinite() && maxY.isFinite()) minOf(minY, maxY) else minY
        val hiY = if (minY.isFinite() && maxY.isFinite()) maxOf(minY, maxY) else maxY
        fun clampY(v: Float): Float {
            var r = v
            if (loY.isFinite() && r < loY) r = loY
            if (hiY.isFinite() && r > hiY) r = hiY
            return r
        }

        if (n == 2) {
            val dx = (xs[1] - xs[0]) / 3f
            val dy = (ys[1] - ys[0]) / 3f
            return listOf(
                CubicBezierSegment(
                    startX = xs[0],
                    startY = ys[0],
                    c1x = xs[0] + dx,
                    c1y = clampY(ys[0] + dy),
                    c2x = xs[1] - dx,
                    c2y = clampY(ys[1] - dy),
                    endX = xs[1],
                    endY = ys[1],
                ),
            )
        }

        val h = FloatArray(n - 1)
        val delta = FloatArray(n - 1)
        for (k in 0 until n - 1) {
            val dx = xs[k + 1] - xs[k]
            val safeDx = if (abs(dx) > 1e-6f) dx else 1e-6f
            h[k] = safeDx
            delta[k] = (ys[k + 1] - ys[k]) / safeDx
        }

        // Initial slopes via Fritsch–Butland weighted harmonic mean (smooth, overshoot-free)
        val m = FloatArray(n)
        m[0] = delta[0]
        m[n - 1] = delta[n - 2]
        for (k in 1 until n - 1) {
            val dPrev = delta[k - 1]
            val dNext = delta[k]
            if (dPrev * dNext <= 0f || abs(dPrev) < 1e-9f || abs(dNext) < 1e-9f) {
                m[k] = 0f
            } else {
                val w1 = 2f * abs(h[k]) + abs(h[k - 1])
                val w2 = abs(h[k]) + 2f * abs(h[k - 1])
                m[k] = (w1 + w2) / (w1 / dPrev + w2 / dNext)
            }
        }

        // Fritsch–Carlson monotonicity enforcement (alpha² + beta² <= 9)
        for (k in 0 until n - 1) {
            val dk = delta[k]
            if (abs(dk) < 1e-9f) {
                m[k] = 0f
                m[k + 1] = 0f
            } else {
                var alpha = m[k] / dk
                var beta = m[k + 1] / dk
                if (alpha < 0f) {
                    m[k] = 0f
                    alpha = 0f
                }
                if (beta < 0f) {
                    m[k + 1] = 0f
                    beta = 0f
                }
                val r2 = alpha * alpha + beta * beta
                if (r2 > 9f) {
                    val tau = 3f / sqrt(r2)
                    m[k] = tau * alpha * dk
                    m[k + 1] = tau * beta * dk
                }
            }
        }

        val segments = ArrayList<CubicBezierSegment>(n - 1)
        for (k in 0 until n - 1) {
            val step = (xs[k + 1] - xs[k]) / 3f
            val c1y = clampY(ys[k] + m[k] * step)
            val c2y = clampY(ys[k + 1] - m[k + 1] * step)
            segments.add(
                CubicBezierSegment(
                    startX = xs[k],
                    startY = ys[k],
                    c1x = xs[k] + step,
                    c1y = c1y,
                    c2x = xs[k + 1] - step,
                    c2y = c2y,
                    endX = xs[k + 1],
                    endY = ys[k + 1],
                ),
            )
        }
        return segments
    }
}
