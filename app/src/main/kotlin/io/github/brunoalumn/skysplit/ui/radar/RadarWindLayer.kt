package io.github.brunoalumn.skysplit.ui.radar

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.ui.models.WindArrowGlyph
import io.github.brunoalumn.skysplit.ui.models.bindNonBreakingWeatherUnits
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private data class WindParticleSeed(
    val xFrac: Float,
    val yFrac: Float,
    val phaseOffset: Float,
    val lengthFactor: Float,
)

private const val WIND_PARTICLE_COUNT = 26

private fun generateWindSeeds(): List<WindParticleSeed> = List(WIND_PARTICLE_COUNT) { index ->
    // Golden-ratio low-discrepancy distribution so streaks spread evenly without clustering.
    val xFrac = ((index * 0.6180339887f) % 1f)
    val yFrac = (((index + 0.5f) / WIND_PARTICLE_COUNT.toFloat()) + (index % 3) * 0.03f) % 1f
    val phase = ((index * 0.3819660113f) % 1f)
    val lenFactor = 0.72f + ((index * 7) % 5) * 0.14f
    WindParticleSeed(
        xFrac = xFrac,
        yFrac = yFrac,
        phaseOffset = phase,
        lengthFactor = lenFactor,
    )
}

/**
 * Minimalist flowing wind streaks strictly gated on [enabled] and [Lifecycle.State.RESUMED]
 * so it consumes 0% CPU/GPU whenever backgrounded, disabled, or on another tab.
 */
@Composable
internal fun RadarWindLayer(
    enabled: Boolean,
    windSpeedMs: Double?,
    windDirectionDeg: Double?,
    modifier: Modifier = Modifier,
) {
    if (!enabled ||
        windSpeedMs == null ||
        windDirectionDeg == null ||
        !windSpeedMs.isFinite() ||
        !windDirectionDeg.isFinite() ||
        windSpeedMs <= 0.15
    ) {
        return
    }

    val colors = LocalSkysplitColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val seeds = remember { generateWindSeeds() }
    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
    var elapsedSeconds by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(lifecycleOwner, enabled, reduceMotion) {
        if (reduceMotion) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var lastNanos = 0L
            while (true) {
                withFrameNanos { frameNanos ->
                    if (lastNanos != 0L) {
                        val deltaSec = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
                        elapsedSeconds = (elapsedSeconds + deltaSec) % 3600f
                    }
                    lastNanos = frameNanos
                }
            }
        }
    }

    val dirVector = remember(windDirectionDeg) {
        val rad = Math.toRadians(RadarMath.downwindBearingDegrees(windDirectionDeg))
        // Compass bearing: 0° = North (0, -1), 90° = East (+1, 0)
        Pair(sin(rad).toFloat(), (-cos(rad)).toFloat())
    }
    val dirX = dirVector.first
    val dirY = dirVector.second

    val strokeColor = if (colors.isDark) Color(0xFFE6ECF5) else Color(0xFF1A222D)

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val visuals = RadarMath.computeWindVectorVisuals(
            windSpeedMs = windSpeedMs,
            viewportMinPx = minOf(w, h),
            density = density,
        ) ?: return@Canvas

        val travelPx = visuals.travelPx
        val baseStreakPx = visuals.baseStreakPx * 0.85f
        val cycleSpeed = visuals.cycleSpeed
        val maxAlpha = (if (colors.isDark) 0.28f else 0.22f) + visuals.intensityFraction * 0.12f
        val mainStrokeWidth = (1.15f + visuals.intensityFraction * 0.35f).dp.toPx()

        for (seed in seeds) {
            val progress = (seed.phaseOffset + elapsedSeconds * cycleSpeed) % 1f
            val envelope = sin(progress * PI).toFloat().coerceIn(0f, 1f)
            val alpha = (envelope * maxAlpha).coerceIn(0f, 0.44f)
            if (alpha <= 0.02f) continue

            val anchorX = seed.xFrac * w
            val anchorY = seed.yFrac * h
            val shift = (progress - 0.5f) * travelPx

            val headX = anchorX + dirX * shift
            val headY = anchorY + dirY * shift
            val tailLength = (baseStreakPx * seed.lengthFactor * (0.45f + 0.55f * envelope))
                .coerceAtMost(minOf(w, h) * 0.22f)
            val tailX = headX - dirX * tailLength
            val tailY = headY - dirY * tailLength

            val start = Offset(tailX, tailY)
            val end = Offset(headX, headY)

            // Tapered streak fading smoothly from transparent tail to soft luminous head
            drawLine(
                brush = Brush.linearGradient(
                    colors = listOf(Color.Transparent, strokeColor.copy(alpha = alpha)),
                    start = start,
                    end = end,
                ),
                start = start,
                end = end,
                strokeWidth = mainStrokeWidth,
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * Compact consensus wind indicator (`14 km/h NW` + directional arrow).
 */
@Composable
internal fun WindSummaryContent(
    windSpeedMs: Double,
    windDirectionDeg: Double,
    windUnit: WindUnit,
    modifier: Modifier = Modifier,
    maxFontScale: Float? = null,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val speedLabel = RadarMath.formatWindSpeed(windSpeedMs, windUnit)
    val hudLabel = RadarMath.formatRadarHudWindLabel(windSpeedMs, windDirectionDeg, windUnit)
    val spokenDir = RadarMath.windDirectionSpoken(windDirectionDeg)

    val baseLabelSp = MaterialTheme.typography.labelMedium.fontSize.let {
        if (it.isSp) it.value else 12f
    }
    val effectiveScale = if (maxFontScale != null) {
        RadarMath.effectiveHudScale(density.fontScale, maxFontScale)
    } else {
        density.fontScale.coerceAtLeast(1f)
    }
    val resolvedFontSp = if (maxFontScale != null) {
        RadarMath.scaledHudFontSp(baseLabelSp, density.fontScale, maxFontScale).sp
    } else {
        MaterialTheme.typography.labelMedium.fontSize
    }
    val arrowSize = (13f * effectiveScale.coerceIn(1f, 1.35f)).dp

    Row(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Wind $speedLabel from $spokenDir"
        },
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WindArrowGlyph(
            fromDegrees = windDirectionDeg,
            color = colors.ink,
            size = arrowSize,
        )
        Text(
            text = bindNonBreakingWeatherUnits(hudLabel),
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = resolvedFontSp,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
            color = colors.ink,
            maxLines = 1,
            softWrap = false,
        )
    }
}
