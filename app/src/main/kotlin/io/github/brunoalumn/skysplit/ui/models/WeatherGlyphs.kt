package io.github.brunoalumn.skysplit.ui.models

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Crisp geometric weather glyph derived from WMO weather code (0–99) and daylight flag.
 * Pure Canvas drawing with zero stock Material icon dependency and zero per-frame allocations.
 */
@Composable
fun WeatherConditionGlyph(
    weatherCode: Int?,
    isDaylight: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
) {
    val colors = LocalSkysplitColors.current
    val sunColor = if (colors.isDark) Color(0xFFF5BE41) else Color(0xFFE5980B)
    val moonColor = if (colors.isDark) Color(0xFFD8E2F0) else Color(0xFF4A5B75)
    val cloudColor = colors.ink
    val accentRain = colors.rainColor
    val snowColor = if (colors.isDark) Color(0xFF9BD2FF) else Color(0xFF3D8FE0)
    val path = remember { Path() }

    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.068f).coerceAtLeast(1.4f)
                val stroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val code = weatherCode ?: 0
                onDrawBehind {
                    when {
                        code == 0 -> {
                            if (isDaylight) {
                                drawSun(Offset(w * 0.5f, h * 0.5f), w * 0.21f, w * 0.38f, sunColor, stroke)
                            } else {
                                drawMoon(path, Offset(w * 0.52f, h * 0.5f), w * 0.28f, moonColor, stroke)
                            }
                        }
                        code in 1..2 -> {
                            if (isDaylight) {
                                drawSun(Offset(w * 0.64f, h * 0.34f), w * 0.14f, w * 0.26f, sunColor, stroke)
                            } else {
                                drawMoon(path, Offset(w * 0.66f, h * 0.32f), w * 0.17f, moonColor, stroke)
                            }
                            drawCloud(path, Offset(w * 0.44f, h * 0.62f), w * 0.60f, cloudColor, stroke)
                        }
                        code == 3 -> {
                            drawCloud(path, Offset(w * 0.5f, h * 0.54f), w * 0.72f, cloudColor, stroke)
                        }
                        code in 45..48 -> {
                            drawCloud(path, Offset(w * 0.5f, h * 0.42f), w * 0.64f, cloudColor, stroke)
                            val y1 = h * 0.70f
                            val y2 = h * 0.83f
                            drawLine(colors.softInk, Offset(w * 0.22f, y1), Offset(w * 0.78f, y1), strokePx, StrokeCap.Round)
                            drawLine(colors.softInk, Offset(w * 0.30f, y2), Offset(w * 0.70f, y2), strokePx, StrokeCap.Round)
                        }
                        code in 51..67 || code in 80..82 -> {
                            drawCloud(path, Offset(w * 0.5f, h * 0.40f), w * 0.68f, cloudColor, stroke)
                            val heavy = code in 63..65 || code == 82
                            val drops = if (heavy) 3 else 2
                            val startX = if (heavy) w * 0.32f else w * 0.38f
                            val step = w * 0.18f
                            for (i in 0 until drops) {
                                val x = startX + i * step
                                drawLine(
                                    color = accentRain,
                                    start = Offset(x, h * 0.66f),
                                    end = Offset(x - w * 0.06f, h * 0.86f),
                                    strokeWidth = strokePx,
                                    cap = StrokeCap.Round,
                                )
                            }
                        }
                        code in 71..77 || code in 85..86 -> {
                            drawCloud(path, Offset(w * 0.5f, h * 0.40f), w * 0.68f, cloudColor, stroke)
                            val dotRadius = strokePx * 0.78f
                            drawCircle(snowColor, dotRadius, Offset(w * 0.34f, h * 0.74f))
                            drawCircle(snowColor, dotRadius, Offset(w * 0.50f, h * 0.82f))
                            drawCircle(snowColor, dotRadius, Offset(w * 0.66f, h * 0.74f))
                        }
                        code >= 95 -> {
                            drawCloud(path, Offset(w * 0.5f, h * 0.38f), w * 0.68f, cloudColor, stroke)
                            path.rewind()
                            path.moveTo(w * 0.54f, h * 0.58f)
                            path.lineTo(w * 0.42f, h * 0.75f)
                            path.lineTo(w * 0.53f, h * 0.75f)
                            path.lineTo(w * 0.45f, h * 0.92f)
                            drawPath(path, sunColor, style = stroke)
                        }
                        else -> {
                            drawCloud(path, Offset(w * 0.5f, h * 0.54f), w * 0.68f, cloudColor, stroke)
                        }
                    }
                }
            },
    )
}

private fun DrawScope.drawSun(
    center: Offset,
    coreRadius: Float,
    rayOuter: Float,
    color: Color,
    stroke: Stroke,
) {
    drawCircle(color = color, radius = coreRadius, center = center, style = stroke)
    val rayInner = coreRadius + (rayOuter - coreRadius) * 0.35f
    for (i in 0 until 8) {
        val angle = i * (PI / 4.0)
        val c = cos(angle).toFloat()
        val s = sin(angle).toFloat()
        drawLine(
            color = color,
            start = Offset(center.x + c * rayInner, center.y + s * rayInner),
            end = Offset(center.x + c * rayOuter, center.y + s * rayOuter),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round,
        )
    }
}

private fun DrawScope.drawMoon(
    path: Path,
    center: Offset,
    radius: Float,
    color: Color,
    stroke: Stroke,
) {
    path.rewind()
    val outer = Rect(center.x - radius, center.y - radius, center.x + radius, center.y + radius)
    path.arcTo(outer, startAngleDegrees = -55f, sweepAngleDegrees = 235f, forceMoveTo = true)
    val innerR = radius * 0.78f
    val innerCenter = Offset(center.x + radius * 0.42f, center.y - radius * 0.25f)
    val inner = Rect(
        innerCenter.x - innerR,
        innerCenter.y - innerR,
        innerCenter.x + innerR,
        innerCenter.y + innerR,
    )
    path.arcTo(inner, startAngleDegrees = 140f, sweepAngleDegrees = -155f, forceMoveTo = false)
    path.close()
    drawPath(path, color = color, style = stroke)
}

private fun DrawScope.drawCloud(
    path: Path,
    center: Offset,
    width: Float,
    color: Color,
    stroke: Stroke,
) {
    val left = center.x - width * 0.5f
    val right = center.x + width * 0.5f
    val bottom = center.y + width * 0.22f
    val rSmall = width * 0.20f
    val rLarge = width * 0.27f

    path.rewind()
    path.moveTo(left + rSmall, bottom)
    path.lineTo(right - rSmall * 0.85f, bottom)
    path.cubicTo(
        right + rSmall * 0.15f, bottom,
        right + rSmall * 0.15f, bottom - rSmall * 1.65f,
        right - rSmall * 0.9f, bottom - rSmall * 1.65f,
    )
    path.cubicTo(
        right - rSmall * 0.8f, bottom - rLarge * 2.15f,
        left + rSmall * 1.15f, bottom - rLarge * 2.15f,
        left + rSmall * 0.95f, bottom - rSmall * 1.35f,
    )
    path.cubicTo(
        left - rSmall * 0.12f, bottom - rSmall * 1.35f,
        left - rSmall * 0.12f, bottom,
        left + rSmall, bottom,
    )
    path.close()
    drawPath(path, color = color, style = stroke)
}

@Composable
fun LocationPinGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    size: Dp = 16.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.10f).coerceAtLeast(1.3f)
                val stroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    path.rewind()
                    path.moveTo(w * 0.5f, h * 0.90f)
                    path.cubicTo(w * 0.22f, h * 0.62f, w * 0.16f, h * 0.44f, w * 0.16f, h * 0.36f)
                    path.cubicTo(w * 0.16f, h * 0.17f, w * 0.31f, h * 0.08f, w * 0.50f, h * 0.08f)
                    path.cubicTo(w * 0.69f, h * 0.08f, w * 0.84f, h * 0.17f, w * 0.84f, h * 0.36f)
                    path.cubicTo(w * 0.84f, h * 0.44f, w * 0.78f, h * 0.62f, w * 0.50f, h * 0.90f)
                    path.close()
                    if (filled) {
                        drawPath(path, color = color)
                    } else {
                        drawPath(path, color = color, style = stroke)
                        drawCircle(color = color, radius = w * 0.12f, center = Offset(w * 0.5f, h * 0.36f))
                    }
                }
            },
    )
}

@Composable
fun ChevronDownGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.12f).coerceAtLeast(1.4f)
                val stroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    path.rewind()
                    path.moveTo(w * 0.22f, h * 0.36f)
                    path.lineTo(w * 0.50f, h * 0.66f)
                    path.lineTo(w * 0.78f, h * 0.36f)
                    drawPath(path, color, style = stroke)
                }
            },
    )
}

@Composable
fun ChevronRightGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
) {
    val path = remember { Path() }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer { if (isRtl) scaleX = -1f }
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.12f).coerceAtLeast(1.3f)
                val stroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    path.rewind()
                    path.moveTo(w * 0.36f, h * 0.22f)
                    path.lineTo(w * 0.66f, h * 0.50f)
                    path.lineTo(w * 0.36f, h * 0.78f)
                    drawPath(path, color, style = stroke)
                }
            },
    )
}

@Composable
fun SettingsGearGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val center = Offset(w * 0.5f, w * 0.5f)
                val strokePx = (w * 0.085f).coerceAtLeast(1.4f)
                val stroke = Stroke(strokePx)
                val inner = w * 0.31f
                val outer = w * 0.43f
                onDrawBehind {
                    if (w <= 0f) return@onDrawBehind
                    drawCircle(color, radius = w * 0.14f, center = center, style = stroke)
                    drawCircle(color, radius = w * 0.30f, center = center, style = stroke)
                    for (i in 0 until 8) {
                        val a = i * (PI / 4.0)
                        val c = cos(a).toFloat()
                        val s = sin(a).toFloat()
                        drawLine(
                            color = color,
                            start = Offset(center.x + c * inner, center.y + s * inner),
                            end = Offset(center.x + c * outer, center.y + s * outer),
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                    }
                }
            },
    )
}

@Composable
fun RefreshGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val strokePx = (w * 0.095f).coerceAtLeast(1.4f)
                val arcStroke = Stroke(strokePx, cap = StrokeCap.Round)
                val arrowStroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val pad = w * 0.18f
                val arcSize = Size((w - pad * 2f).coerceAtLeast(0f), (w - pad * 2f).coerceAtLeast(0f))
                onDrawBehind {
                    if (w <= 0f) return@onDrawBehind
                    drawArc(
                        color = color,
                        startAngle = -50f,
                        sweepAngle = 290f,
                        useCenter = false,
                        topLeft = Offset(pad, pad),
                        size = arcSize,
                        style = arcStroke,
                    )
                    path.rewind()
                    path.moveTo(w * 0.66f, w * 0.14f)
                    path.lineTo(w * 0.79f, w * 0.28f)
                    path.lineTo(w * 0.60f, w * 0.32f)
                    drawPath(path, color, style = arrowStroke)
                }
            },
    )
}

private val SLIDER_ROWS = floatArrayOf(0.26f, 0.50f, 0.74f)
private val SLIDER_KNOBS = floatArrayOf(0.36f, 0.68f, 0.44f)

@Composable
fun SlidersGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.10f).coerceAtLeast(1.3f)
                val stroke = Stroke(strokePx)
                val r = w * 0.09f
                onDrawBehind {
                    for (i in 0..2) {
                        val y = h * SLIDER_ROWS[i]
                        val kx = w * SLIDER_KNOBS[i]
                        drawLine(color, Offset(w * 0.12f, y), Offset(kx - r, y), strokePx, StrokeCap.Round)
                        drawLine(color, Offset(kx + r, y), Offset(w * 0.88f, y), strokePx, StrokeCap.Round)
                        drawCircle(color, r, Offset(kx, y), style = stroke)
                    }
                }
            },
    )
}

@Composable
fun ShareGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.10f).coerceAtLeast(1.3f)
                val stroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    drawLine(color, Offset(w * 0.5f, h * 0.62f), Offset(w * 0.5f, h * 0.14f), strokePx, StrokeCap.Round)
                    path.rewind()
                    path.moveTo(w * 0.30f, h * 0.32f)
                    path.lineTo(w * 0.50f, h * 0.12f)
                    path.lineTo(w * 0.70f, h * 0.32f)
                    drawPath(path, color, style = stroke)

                    path.rewind()
                    path.moveTo(w * 0.22f, h * 0.48f)
                    path.lineTo(w * 0.22f, h * 0.84f)
                    path.lineTo(w * 0.78f, h * 0.84f)
                    path.lineTo(w * 0.78f, h * 0.48f)
                    drawPath(path, color, style = stroke)
                }
            },
    )
}

@Composable
fun CloseGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val pad = w * 0.24f
        val strokePx = (w * 0.12f).coerceAtLeast(1.4f)
        drawLine(color, Offset(pad, pad), Offset(w - pad, w - pad), strokePx, StrokeCap.Round)
        drawLine(color, Offset(w - pad, pad), Offset(pad, w - pad), strokePx, StrokeCap.Round)
    }
}

@Composable
fun RainDropGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    filled: Boolean = true,
    size: Dp = 12.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.11f).coerceAtLeast(1.2f)
                val stroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    path.rewind()
                    path.moveTo(w * 0.50f, h * 0.10f)
                    path.cubicTo(w * 0.82f, h * 0.48f, w * 0.84f, h * 0.88f, w * 0.50f, h * 0.88f)
                    path.cubicTo(w * 0.16f, h * 0.88f, w * 0.18f, h * 0.48f, w * 0.50f, h * 0.10f)
                    path.close()
                    if (filled) {
                        drawPath(path, color)
                    } else {
                        drawPath(path, color, style = stroke)
                    }
                }
            },
    )
}

@Composable
fun SplitGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
) {
    val path = remember { Path() }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer { if (isRtl) scaleX = -1f }
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.11f).coerceAtLeast(1.3f)
                val stroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    drawLine(color, Offset(w * 0.14f, h * 0.50f), Offset(w * 0.46f, h * 0.50f), strokePx, StrokeCap.Round)
                    path.rewind()
                    path.moveTo(w * 0.46f, h * 0.50f)
                    path.lineTo(w * 0.84f, h * 0.22f)
                    path.moveTo(w * 0.46f, h * 0.50f)
                    path.lineTo(w * 0.84f, h * 0.78f)
                    drawPath(path, color, style = stroke)
                }
            },
    )
}

@Composable
fun OutdoorGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.11f).coerceAtLeast(1.3f)
                val circleStroke = Stroke(strokePx)
                val mountainStroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    drawCircle(color, radius = w * 0.14f, center = Offset(w * 0.30f, h * 0.30f), style = circleStroke)
                    path.rewind()
                    path.moveTo(w * 0.12f, h * 0.82f)
                    path.lineTo(w * 0.46f, h * 0.44f)
                    path.lineTo(w * 0.64f, h * 0.62f)
                    path.lineTo(w * 0.76f, h * 0.48f)
                    path.lineTo(w * 0.90f, h * 0.82f)
                    drawPath(path, color, style = mountainStroke)
                }
            },
    )
}

@Composable
fun WindArrowGlyph(
    fromDegrees: Double,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 12.dp,
) {
    val path = remember { Path() }
    val safeDeg = if (fromDegrees.isFinite()) (fromDegrees + 180.0).toFloat() else 0f
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        // Wind "from" degrees: arrow points where wind is going (+180°)
        rotate(degrees = safeDeg, pivot = Offset(w * 0.5f, h * 0.5f)) {
            path.rewind()
            path.moveTo(w * 0.50f, h * 0.12f)
            path.lineTo(w * 0.78f, h * 0.84f)
            path.lineTo(w * 0.50f, h * 0.66f)
            path.lineTo(w * 0.22f, h * 0.84f)
            path.close()
            drawPath(path, color)
        }
    }
}

@Composable
fun TabModelsGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.085f).coerceAtLeast(1.4f)
                val stroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    path.rewind()
                    path.moveTo(w * 0.14f, h * 0.64f)
                    path.cubicTo(w * 0.34f, h * 0.28f, w * 0.62f, h * 0.44f, w * 0.86f, h * 0.26f)
                    drawPath(path, color, style = stroke)

                    path.rewind()
                    path.moveTo(w * 0.14f, h * 0.76f)
                    path.cubicTo(w * 0.36f, h * 0.54f, w * 0.64f, h * 0.72f, w * 0.86f, h * 0.50f)
                    drawPath(path, color.copy(alpha = 0.55f), style = stroke)
                }
            },
    )
}

@Composable
fun TabRadarGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val center = Offset(w * 0.5f, w * 0.5f)
                val strokePx = (w * 0.085f).coerceAtLeast(1.4f)
                val stroke = Stroke(strokePx)
                onDrawBehind {
                    if (w <= 0f) return@onDrawBehind
                    drawCircle(color, radius = w * 0.38f, center = center, style = stroke)
                    drawCircle(color.copy(alpha = 0.55f), radius = w * 0.20f, center = center, style = stroke)
                    drawCircle(color, radius = w * 0.06f, center = center)
                    drawLine(
                        color = color,
                        start = center,
                        end = Offset(center.x + w * 0.26f, center.y - w * 0.26f),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                }
            },
    )
}

@Composable
fun TabAccuracyGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val barW = w * 0.16f
        val r = CornerRadius(barW * 0.4f, barW * 0.4f)
        drawRoundRect(color.copy(alpha = 0.6f), Offset(w * 0.16f, h * 0.52f), Size(barW, h * 0.32f), r)
        drawRoundRect(color, Offset(w * 0.42f, h * 0.22f), Size(barW, h * 0.62f), r)
        drawRoundRect(color.copy(alpha = 0.75f), Offset(w * 0.68f, h * 0.38f), Size(barW, h * 0.46f), r)
    }
}

@Composable
fun SearchGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val strokePx = (w * 0.10f).coerceAtLeast(1.4f)
                val stroke = Stroke(strokePx)
                onDrawBehind {
                    if (w <= 0f) return@onDrawBehind
                    drawCircle(
                        color = color,
                        radius = w * 0.27f,
                        center = Offset(w * 0.43f, w * 0.43f),
                        style = stroke,
                    )
                    drawLine(
                        color = color,
                        start = Offset(w * 0.63f, w * 0.63f),
                        end = Offset(w * 0.85f, w * 0.85f),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                }
            },
    )
}

@Composable
fun TargetLocationGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val c = w * 0.5f
                val strokePx = (w * 0.095f).coerceAtLeast(1.4f)
                val stroke = Stroke(strokePx)
                onDrawBehind {
                    if (w <= 0f) return@onDrawBehind
                    drawCircle(color, radius = w * 0.27f, center = Offset(c, c), style = stroke)
                    drawCircle(color, radius = w * 0.09f, center = Offset(c, c))
                    drawLine(color, Offset(c, w * 0.10f), Offset(c, w * 0.22f), strokePx, StrokeCap.Round)
                    drawLine(color, Offset(c, w * 0.78f), Offset(c, w * 0.90f), strokePx, StrokeCap.Round)
                    drawLine(color, Offset(w * 0.10f, c), Offset(w * 0.22f, c), strokePx, StrokeCap.Round)
                    drawLine(color, Offset(w * 0.78f, c), Offset(w * 0.90f, c), strokePx, StrokeCap.Round)
                }
            },
    )
}

@Composable
fun VisibilityGlyph(
    visible: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.095f).coerceAtLeast(1.4f)
                val stroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    path.rewind()
                    path.moveTo(w * 0.12f, h * 0.50f)
                    path.cubicTo(w * 0.28f, h * 0.22f, w * 0.72f, h * 0.22f, w * 0.88f, h * 0.50f)
                    path.cubicTo(w * 0.72f, h * 0.78f, w * 0.28f, h * 0.78f, w * 0.12f, h * 0.50f)
                    drawPath(path, color, style = stroke)
                    drawCircle(color, radius = w * 0.11f, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
                    if (!visible) {
                        drawLine(
                            color = color,
                            start = Offset(w * 0.20f, h * 0.82f),
                            end = Offset(w * 0.80f, h * 0.18f),
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                    }
                }
            },
    )
}

@Composable
fun PlusGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val c = w * 0.5f
        val pad = w * 0.22f
        val strokePx = (w * 0.10f).coerceAtLeast(1.5f)
        drawLine(color, Offset(pad, c), Offset(w - pad, c), strokePx, StrokeCap.Round)
        drawLine(color, Offset(c, pad), Offset(c, w - pad), strokePx, StrokeCap.Round)
    }
}

@Composable
fun MinusGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val c = w * 0.5f
        val pad = w * 0.22f
        val strokePx = (w * 0.10f).coerceAtLeast(1.5f)
        drawLine(color, Offset(pad, c), Offset(w - pad, c), strokePx, StrokeCap.Round)
    }
}

@Composable
fun WindFlowGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.09f).coerceAtLeast(1.4f)
                val stroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    path.rewind()
                    path.moveTo(w * 0.14f, h * 0.40f)
                    path.lineTo(w * 0.64f, h * 0.40f)
                    path.cubicTo(w * 0.78f, h * 0.40f, w * 0.80f, h * 0.20f, w * 0.66f, h * 0.20f)
                    path.cubicTo(w * 0.58f, h * 0.20f, w * 0.54f, h * 0.26f, w * 0.54f, h * 0.30f)
                    drawPath(path, color, style = stroke)

                    path.rewind()
                    path.moveTo(w * 0.14f, h * 0.58f)
                    path.lineTo(w * 0.74f, h * 0.58f)
                    path.cubicTo(w * 0.88f, h * 0.58f, w * 0.88f, h * 0.78f, w * 0.74f, h * 0.78f)
                    path.cubicTo(w * 0.66f, h * 0.78f, w * 0.63f, h * 0.72f, w * 0.63f, h * 0.68f)
                    drawPath(path, color, style = stroke)

                    drawLine(color.copy(alpha = 0.7f), Offset(w * 0.20f, h * 0.74f), Offset(w * 0.46f, h * 0.74f), strokePx, StrokeCap.Round)
                }
            },
    )
}

@Composable
fun PlayGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    val path = remember { Path() }
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        path.rewind()
        path.moveTo(w * 0.30f, h * 0.20f)
        path.lineTo(w * 0.80f, h * 0.50f)
        path.lineTo(w * 0.30f, h * 0.80f)
        path.close()
        drawPath(path, color)
    }
}

@Composable
fun PauseGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val barW = w * 0.18f
        val barH = h * 0.56f
        val top = (h - barH) * 0.5f
        val r = CornerRadius(barW * 0.4f, barW * 0.4f)
        drawRoundRect(color, Offset(w * 0.26f, top), Size(barW, barH), r)
        drawRoundRect(color, Offset(w * 0.56f, top), Size(barW, barH), r)
    }
}

@Composable
fun WarningTriangleGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.105f).coerceAtLeast(1.3f)
                val stroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    path.rewind()
                    path.moveTo(w * 0.50f, h * 0.12f)
                    path.lineTo(w * 0.89f, h * 0.84f)
                    path.lineTo(w * 0.11f, h * 0.84f)
                    path.close()
                    drawPath(path, color = color, style = stroke)
                    drawLine(
                        color = color,
                        start = Offset(w * 0.50f, h * 0.38f),
                        end = Offset(w * 0.50f, h * 0.59f),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                    drawCircle(
                        color = color,
                        radius = strokePx * 0.58f,
                        center = Offset(w * 0.50f, h * 0.72f),
                    )
                }
            },
    )
}

/**
 * Geometrically accurate minimalist Moon phase disc rendered purely in Canvas.
 * [phaseFraction] runs in `[0.0, 1.0)` (0 = New, 0.25 = First Quarter, 0.5 = Full, 0.75 = Last Quarter).
 */
@Composable
fun MoonPhaseGlyph(
    phaseFraction: Double,
    litColor: Color,
    ringColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val r = (minOf(w, h) * 0.44f).coerceAtLeast(2f)
                val cx = w * 0.5f
                val cy = h * 0.5f
                val strokePx = (w * 0.085f).coerceAtLeast(1.1f)
                val ringStroke = Stroke(width = strokePx)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    val safePhase = if (phaseFraction.isFinite()) phaseFraction else 0.0
                    val phase = ((safePhase % 1.0) + 1.0) % 1.0
                    val litFraction = ((1.0 - cos(phase * 2.0 * PI)) * 0.5).coerceIn(0.0, 1.0)

                    // Subtle dark base ring
                    drawCircle(
                        color = ringColor.copy(alpha = 0.22f),
                        radius = r,
                        center = Offset(cx, cy),
                    )

                    if (litFraction >= 0.985) {
                        drawCircle(color = litColor, radius = r, center = Offset(cx, cy))
                    } else if (litFraction > 0.015) {
                        // Build lit lune: outer semicircle on the lit limb + elliptical terminator arc.
                        val waxing = phase < 0.5
                        val terminatorRx = (r * kotlin.math.abs(cos(phase * 2.0 * PI)).toFloat()).coerceAtLeast(0.01f)
                        val isGibbous = litFraction > 0.5

                        path.rewind()
                        val outer = Rect(cx - r, cy - r, cx + r, cy + r)
                        val termRect = Rect(cx - terminatorRx, cy - r, cx + terminatorRx, cy + r)

                        if (waxing) {
                            // Lit limb on right (-90° -> +90°)
                            path.arcTo(outer, startAngleDegrees = -90f, sweepAngleDegrees = 180f, forceMoveTo = true)
                            if (isGibbous) {
                                // Bulge left from bottom (+90°) to top (-90°)
                                path.arcTo(termRect, startAngleDegrees = 90f, sweepAngleDegrees = 180f, forceMoveTo = false)
                            } else {
                                // Curve right from bottom (+90°) to top (-90°)
                                path.arcTo(termRect, startAngleDegrees = 90f, sweepAngleDegrees = -180f, forceMoveTo = false)
                            }
                        } else {
                            // Lit limb on left (+90° -> +270°)
                            path.arcTo(outer, startAngleDegrees = 90f, sweepAngleDegrees = 180f, forceMoveTo = true)
                            if (isGibbous) {
                                // Bulge right from top (-90°) to bottom (+90°)
                                path.arcTo(termRect, startAngleDegrees = -90f, sweepAngleDegrees = 180f, forceMoveTo = false)
                            } else {
                                // Curve left from top (-90°) to bottom (+90°)
                                path.arcTo(termRect, startAngleDegrees = -90f, sweepAngleDegrees = -180f, forceMoveTo = false)
                            }
                        }
                        path.close()
                        drawPath(path, color = litColor)
                    }

                    drawCircle(
                        color = ringColor.copy(alpha = 0.65f),
                        radius = r,
                        center = Offset(cx, cy),
                        style = ringStroke,
                    )
                }
            },
    )
}

/**
 * Minimalist concentric distance-rings glyph for the Radar overlay control stack.
 */
@Composable
fun RangeRingsGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    val dashEffect = remember {
        androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(4.5f, 3.5f), 0f)
    }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val center = Offset(w * 0.5f, w * 0.5f)
                val strokePx = (w * 0.085f).coerceAtLeast(1.3f)
                val outerStroke = Stroke(width = strokePx, pathEffect = dashEffect)
                val innerStroke = Stroke(width = strokePx * 0.9f)
                onDrawBehind {
                    if (w <= 0f) return@onDrawBehind
                    drawCircle(color = color, radius = w * 0.42f, center = center, style = outerStroke)
                    drawCircle(color = color.copy(alpha = 0.8f), radius = w * 0.24f, center = center, style = innerStroke)
                    drawCircle(color = color, radius = w * 0.075f, center = center)
                }
            },
    )
}

/**
 * Directional arrow pointing TOWARD [bearingToDegrees] (0° = North, 90° = East) for storm-track readout.
 */
@Composable
fun StormDirectionGlyph(
    bearingToDegrees: Double,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
) {
    val path = remember { Path() }
    val safeDeg = if (bearingToDegrees.isFinite()) bearingToDegrees.toFloat() else 0f
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.12f).coerceAtLeast(1.4f)
                val stroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    rotate(degrees = safeDeg, pivot = Offset(w * 0.5f, h * 0.5f)) {
                        drawLine(
                            color = color,
                            start = Offset(w * 0.5f, h * 0.84f),
                            end = Offset(w * 0.5f, h * 0.16f),
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                        path.rewind()
                        path.moveTo(w * 0.26f, h * 0.40f)
                        path.lineTo(w * 0.50f, h * 0.14f)
                        path.lineTo(w * 0.74f, h * 0.40f)
                        drawPath(path = path, color = color, style = stroke)
                    }
                }
            },
    )
}

/**
 * Minimalist saved-city map-pin glyph for the Radar overlay control stack.
 */
@Composable
fun CityPinsGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.085f).coerceAtLeast(1.3f)
                val pinStroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val secondaryStroke = Stroke(width = strokePx * 0.85f)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    // Primary left-center pin outline
                    val cx = w * 0.44f
                    val cy = h * 0.38f
                    val r = w * 0.22f
                    path.rewind()
                    path.moveTo(cx, h * 0.84f)
                    path.cubicTo(cx - r * 1.15f, h * 0.62f, cx - r * 1.15f, cy - r * 0.2f, cx - r, cy)
                    path.cubicTo(cx - r, cy - r * 1.05f, cx + r, cy - r * 1.05f, cx + r, cy)
                    path.cubicTo(cx + r * 1.15f, cy - r * 0.2f, cx + r * 1.15f, h * 0.62f, cx, h * 0.84f)
                    path.close()
                    drawPath(path = path, color = color, style = pinStroke)
                    drawCircle(color = color, radius = w * 0.075f, center = Offset(cx, cy))
                    // Secondary subtle pin dot to suggest multiple cities
                    drawCircle(
                        color = color.copy(alpha = 0.72f),
                        radius = w * 0.11f,
                        center = Offset(w * 0.78f, h * 0.34f),
                        style = secondaryStroke,
                    )
                    drawLine(
                        color = color.copy(alpha = 0.72f),
                        start = Offset(w * 0.78f, h * 0.45f),
                        end = Offset(w * 0.78f, h * 0.62f),
                        strokeWidth = strokePx * 0.85f,
                        cap = StrokeCap.Round,
                    )
                }
            },
    )
}

/**
 * Compact disclosure chevron pointing down (collapsed) or up (expanded).
 */
@Composable
fun ChevronDisclosureGlyph(
    expanded: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.12f).coerceAtLeast(1.4f)
                val stroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    path.rewind()
                    if (expanded) {
                        path.moveTo(w * 0.22f, h * 0.64f)
                        path.lineTo(w * 0.50f, h * 0.36f)
                        path.lineTo(w * 0.78f, h * 0.64f)
                    } else {
                        path.moveTo(w * 0.22f, h * 0.36f)
                        path.lineTo(w * 0.50f, h * 0.64f)
                        path.lineTo(w * 0.78f, h * 0.36f)
                    }
                    drawPath(path = path, color = color, style = stroke)
                }
            },
    )
}

/**
 * Crisp geometric key glyph for the calm inline Spain AEMET key CTA.
 */
@Composable
fun KeyGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 13.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.11f).coerceAtLeast(1.25f)
                val stroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    // Key bow (ring on left)
                    val bowCenter = Offset(w * 0.31f, h * 0.50f)
                    val bowRadius = w * 0.19f
                    drawCircle(color = color, radius = bowRadius, center = bowCenter, style = stroke)
                    // Key shaft extending right
                    val shaftStart = bowCenter.x + bowRadius
                    val shaftEnd = w * 0.90f
                    drawLine(
                        color = color,
                        start = Offset(shaftStart, h * 0.50f),
                        end = Offset(shaftEnd, h * 0.50f),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                    // Two crisp key teeth
                    drawLine(
                        color = color,
                        start = Offset(w * 0.72f, h * 0.50f),
                        end = Offset(w * 0.72f, h * 0.69f),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = color,
                        start = Offset(w * 0.88f, h * 0.50f),
                        end = Offset(w * 0.88f, h * 0.66f),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                }
            },
    )
}

/**
 * Crisp geometric warning triangle glyph for rejected API key inline notices.
 */
@Composable
fun AlertTriangleGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 13.dp,
) {
    val path = remember { Path() }
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val strokePx = (w * 0.11f).coerceAtLeast(1.25f)
                val stroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    path.rewind()
                    path.moveTo(w * 0.50f, h * 0.14f)
                    path.lineTo(w * 0.88f, h * 0.84f)
                    path.lineTo(w * 0.12f, h * 0.84f)
                    path.close()
                    drawPath(path = path, color = color, style = stroke)
                    drawLine(
                        color = color,
                        start = Offset(w * 0.50f, h * 0.42f),
                        end = Offset(w * 0.50f, h * 0.61f),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                    drawCircle(
                        color = color,
                        radius = strokePx * 0.55f,
                        center = Offset(w * 0.50f, h * 0.73f),
                    )
                }
            },
    )
}
