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
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.core.model.WeatherModel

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
    positive = Color(0xFF1A8F5C),
    caution = Color(0xFFC98500),
    danger = Color(0xFFD6453A),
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
    positive = Color(0xFF28C48B),
    caution = Color(0xFFE8A825),
    danger = Color(0xFFF06A5E),
)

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
        displayLarge = displayLarge.inGeist(tracking = -0.04f, tabular = false),
        displayMedium = displayMedium.inGeist(tracking = -0.04f, tabular = false),
        displaySmall = displaySmall.inGeist(tracking = -0.03f, tabular = false),
        headlineLarge = headlineLarge.inGeist(tracking = -0.02f, tabular = false),
        headlineMedium = headlineMedium.inGeist(tracking = -0.02f, tabular = false),
        headlineSmall = headlineSmall.inGeist(tracking = -0.02f, tabular = false),
        titleLarge = titleLarge.inGeist(tracking = -0.015f, tabular = false),
        titleMedium = titleMedium.inGeist(tracking = -0.01f, tabular = false),
        titleSmall = titleSmall.inGeist(tabular = false),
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
            surfaceContainerLow = colors.paper,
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
            surfaceContainerLow = colors.paper,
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
