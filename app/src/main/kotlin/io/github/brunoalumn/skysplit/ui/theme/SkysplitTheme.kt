package io.github.brunoalumn.skysplit.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import kotlin.math.sqrt

/**
 * Editorial ink-on-paper color tokens shared across all Skysplit 2.0 screens and sheets.
 * Light uses crisp white paper; dark uses true OLED black so only weather model data carries color.
 */
@Immutable
data class SkysplitColors(
    val isDark: Boolean,
    val paper: Color,
    val ink: Color,
    val softInk: Color,
    val hairline: Color,
    val strongLine: Color,
    val wash: Color,
    val strongWash: Color,
    val positive: Color,
    val caution: Color,
    val danger: Color,
) {
    fun modelColor(model: WeatherModel): Color =
        Color(if (isDark) model.darkColorArgb else model.lightColorArgb)

    fun agreementColor(level: AgreementLevel): Color = when (level) {
        AgreementLevel.HIGH -> positive
        AgreementLevel.MEDIUM -> caution
        AgreementLevel.LOW -> danger
    }
}

val LightSkysplitColors = SkysplitColors(
    isDark = false,
    paper = Color(0xFFFFFFFF),
    ink = Color(0xFF0D1014),
    softInk = Color(0xFF666B73),
    hairline = Color(0xFFE7E8EA),
    strongLine = Color(0xFFC3C6CB),
    wash = Color(0xFFF5F5F6),
    strongWash = Color(0xFFECEDEE),
    positive = Color(0xFF0B7A34),
    caution = Color(0xFF9A6200),
    danger = Color(0xFFC62828),
)

val DarkSkysplitColors = SkysplitColors(
    isDark = true,
    paper = Color(0xFF000000),
    ink = Color(0xFFF4F5F6),
    softInk = Color(0xFF8F949C),
    hairline = Color(0xFF1F2226),
    strongLine = Color(0xFF3D4147),
    wash = Color(0xFF0F1113),
    strongWash = Color(0xFF1A1D20),
    positive = Color(0xFF3DBE6C),
    caution = Color(0xFFF2B33D),
    danger = Color(0xFFFF7B72),
)

/** Semantic precipitation ink color tuned for high legibility on white paper and OLED black. */
val SkysplitColors.rainColor: Color
    get() = if (isDark) Color(0xFF52A8FF) else Color(0xFF1C64D1)

/** Semantic wind tint reserved for wind velocity data accents. */
val SkysplitColors.windColor: Color
    get() = if (isDark) Color(0xFF28C48B) else Color(0xFF1A8F5C)

/** Semantic humidity tint reserved for moisture data accents. */
val SkysplitColors.humidityColor: Color
    get() = if (isDark) Color(0xFF47C5D6) else Color(0xFF1A8C9C)

/** Distinct elevated sheet container surface (subtle charcoal above pure #000000 OLED paper). */
val SkysplitColors.sheetSurface: Color
    get() = if (isDark) Color(0xFF0C0E11) else Color(0xFFFFFFFF)

private val LightThermalStops = arrayOf(
    ThermalStop(-30.0, 0x3D, 0x2C, 0x9E),
    ThermalStop(-10.0, 0x5B, 0x4B, 0xC4),
    ThermalStop(2.0, 0x2F, 0x7D, 0xE1),
    ThermalStop(11.0, 0x22, 0xA6, 0xB3),
    ThermalStop(18.0, 0xE0, 0xA2, 0x1B),
    ThermalStop(26.0, 0xEC, 0x6A, 0x2C),
    ThermalStop(35.0, 0xC9, 0x24, 0x3F),
    ThermalStop(45.0, 0x99, 0x10, 0x44),
)

private val DarkThermalStops = arrayOf(
    ThermalStop(-30.0, 0xA5, 0x94, 0xFF),
    ThermalStop(-10.0, 0x8E, 0x7D, 0xFF),
    ThermalStop(2.0, 0x4F, 0x9D, 0xFF),
    ThermalStop(11.0, 0x3C, 0xC6, 0xCF),
    ThermalStop(18.0, 0xF5, 0xBE, 0x41),
    ThermalStop(26.0, 0xFF, 0x81, 0x48),
    ThermalStop(35.0, 0xFF, 0x50, 0x68),
    ThermalStop(45.0, 0xFF, 0x3B, 0x8D),
)

private data class ThermalStop(
    val celsius: Double,
    val r: Int,
    val g: Int,
    val b: Int,
)

/** Smooth multi-stop thermal scale for daily range bars and matrix cells. */
fun SkysplitColors.thermalColor(celsius: Double, alpha: Float = 1f): Color {
    val safeAlpha = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 1f
    if (!celsius.isFinite()) return softInk.copy(alpha = safeAlpha)
    val stops = if (isDark) DarkThermalStops else LightThermalStops
    if (celsius <= stops[0].celsius) {
        val s = stops[0]
        return Color(s.r / 255f, s.g / 255f, s.b / 255f, safeAlpha)
    }
    for (i in 1 until stops.size) {
        val hi = stops[i]
        if (celsius <= hi.celsius) {
            val lo = stops[i - 1]
            val t = ((celsius - lo.celsius) / (hi.celsius - lo.celsius)).toFloat().coerceIn(0f, 1f)
            return Color(
                red = (lo.r + (hi.r - lo.r) * t) / 255f,
                green = (lo.g + (hi.g - lo.g) * t) / 255f,
                blue = (lo.b + (hi.b - lo.b) * t) / 255f,
                alpha = safeAlpha,
            )
        }
    }
    val last = stops[stops.lastIndex]
    return Color(last.r / 255f, last.g / 255f, last.b / 255f, safeAlpha)
}

/** [metricAccentColor] softened into the fill of a matrix cell: [SkysplitColors.ink] stays legible on it. */
fun SkysplitColors.metricFillColor(metric: MetricKind, siValue: Double): Color =
    metricAccentColor(metric, siValue).let { it.copy(alpha = it.alpha * if (isDark) 0.44f else 0.24f) }

/** Semantic accent tint for a metric value in canonical SI units (°C, m/s, mm, %). */
fun SkysplitColors.metricAccentColor(metric: MetricKind, siValue: Double): Color {
    if (!siValue.isFinite()) return Color.Transparent
    return when (metric) {
        MetricKind.TEMP -> thermalColor(siValue, alpha = if (isDark) 0.92f else 0.88f)
        MetricKind.WIND -> {
            val safe = siValue.coerceAtLeast(0.0)
            when {
                safe >= 20.8 -> {
                    val alpha = (0.75 + 0.25 * ((safe - 20.8) / 21.0).coerceIn(0.0, 1.0)).toFloat()
                    danger.copy(alpha = alpha)
                }
                safe >= 13.9 -> {
                    val alpha = (0.65 + 0.25 * ((safe - 13.9) / 6.9).coerceIn(0.0, 1.0)).toFloat()
                    caution.copy(alpha = alpha)
                }
                else -> {
                    val intensity = (safe / 13.9).coerceIn(0.18, 0.90).toFloat()
                    windColor.copy(alpha = intensity)
                }
            }
        }
        MetricKind.RAIN -> {
            val safe = siValue.coerceAtLeast(0.0)
            if (safe < 0.05) {
                Color.Transparent
            } else {
                val intensity = (0.35 + 0.65 * sqrt((safe / 6.0).coerceIn(0.0, 1.0))).toFloat()
                rainColor.copy(alpha = intensity)
            }
        }
        MetricKind.CLOUDS -> {
            val intensity = (0.14 + 0.65 * (siValue / 100.0).coerceIn(0.0, 1.0)).toFloat()
            softInk.copy(alpha = intensity)
        }
        MetricKind.HUMIDITY -> {
            val intensity = (0.20 + 0.72 * (siValue / 100.0).coerceIn(0.0, 1.0)).toFloat()
            humidityColor.copy(alpha = intensity)
        }
    }
}

val LocalSkysplitColors = staticCompositionLocalOf { LightSkysplitColors }

@OptIn(ExperimentalTextApi::class)
val GeistFontFamily: FontFamily = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
    FontFamily(
        listOf(
            FontWeight.Light,
            FontWeight.Normal,
            FontWeight.Medium,
            FontWeight.SemiBold,
            FontWeight.Bold,
        ).map { weight ->
            Font(
                resId = R.font.geist,
                weight = weight,
                variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
            )
        }
    )
} else {
    FontFamily.SansSerif
}

private val DefaultTypography = Typography()

val SkysplitTypography: Typography = DefaultTypography.run {
    fun TextStyle.inGeist(tracking: Float = 0f, tabular: Boolean = true): TextStyle = copy(
        fontFamily = GeistFontFamily,
        letterSpacing = tracking.em,
        fontFeatureSettings = if (tabular) "tnum" else null,
    )

    copy(
        displayLarge = displayLarge.inGeist(tracking = -0.04f, tabular = true),
        displayMedium = displayMedium.inGeist(tracking = -0.04f, tabular = true),
        displaySmall = displaySmall.inGeist(tracking = -0.03f, tabular = true),
        headlineLarge = headlineLarge.inGeist(tracking = -0.02f, tabular = true),
        headlineMedium = headlineMedium.inGeist(tracking = -0.02f, tabular = true),
        headlineSmall = headlineSmall.inGeist(tracking = -0.02f, tabular = true),
        titleLarge = titleLarge.inGeist(tracking = -0.015f, tabular = true),
        titleMedium = titleMedium.inGeist(tracking = -0.01f, tabular = true),
        titleSmall = titleSmall.inGeist(tabular = true),
        bodyLarge = bodyLarge.inGeist(),
        bodyMedium = bodyMedium.inGeist(),
        bodySmall = bodySmall.inGeist(),
        labelLarge = labelLarge.inGeist(),
        labelMedium = labelMedium.inGeist(),
        labelSmall = labelSmall.inGeist(),
    )
}

@Composable
fun SkysplitTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val isDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colors = if (isDark) DarkSkysplitColors else LightSkysplitColors
    val sheetBg = colors.sheetSurface
    val materialScheme = if (isDark) {
        darkColorScheme(
            primary = colors.ink,
            onPrimary = colors.paper,
            secondaryContainer = colors.strongWash,
            onSecondaryContainer = colors.ink,
            background = colors.paper,
            onBackground = colors.ink,
            surface = colors.paper,
            onSurface = colors.ink,
            onSurfaceVariant = colors.softInk,
            outline = colors.strongLine,
            outlineVariant = colors.hairline,
            surfaceContainerLowest = colors.paper,
            surfaceContainerLow = sheetBg,
            surfaceContainer = colors.wash,
            surfaceContainerHigh = colors.wash,
            surfaceContainerHighest = colors.strongWash,
            inverseSurface = colors.ink,
            inverseOnSurface = colors.paper,
        )
    } else {
        lightColorScheme(
            primary = colors.ink,
            onPrimary = colors.paper,
            secondaryContainer = colors.strongWash,
            onSecondaryContainer = colors.ink,
            background = colors.paper,
            onBackground = colors.ink,
            surface = colors.paper,
            onSurface = colors.ink,
            onSurfaceVariant = colors.softInk,
            outline = colors.strongLine,
            outlineVariant = colors.hairline,
            surfaceContainerLowest = colors.paper,
            surfaceContainerLow = sheetBg,
            surfaceContainer = colors.wash,
            surfaceContainerHigh = colors.wash,
            surfaceContainerHighest = colors.strongWash,
            inverseSurface = colors.ink,
            inverseOnSurface = colors.paper,
        )
    }

    CompositionLocalProvider(LocalSkysplitColors provides colors) {
        MaterialTheme(
            colorScheme = materialScheme,
            typography = SkysplitTypography,
            content = content,
        )
    }
}
