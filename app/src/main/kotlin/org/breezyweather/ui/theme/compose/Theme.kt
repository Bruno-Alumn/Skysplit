/*
 * This file is part of Breezy Weather.
 *
 * Breezy Weather is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Breezy Weather is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Breezy Weather. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.ui.theme.compose

import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import org.breezyweather.common.extensions.setSystemBarStyle

private val DarkColorScheme = darkColorScheme(
    primary = OledOnSurface,
    onPrimary = OledBackground,
    primaryContainer = OledSurfaceHigh,
    onPrimaryContainer = OledOnSurface,
    inversePrimary = PaperInk,
    secondary = OledOnSurfaceSecondary,
    onSecondary = OledBackground,
    secondaryContainer = OledSurface,
    onSecondaryContainer = OledOnSurface,
    tertiary = OledOnSurface,
    onTertiary = OledBackground,
    tertiaryContainer = OledSurfaceHigh,
    onTertiaryContainer = OledOnSurface,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer,
    background = OledBackground,
    onBackground = OledOnSurface,
    surface = OledBackground,
    onSurface = OledOnSurface,
    surfaceVariant = OledSurfaceHigh,
    onSurfaceVariant = OledOnSurfaceVariant,
    surfaceTint = Color.Transparent,
    inverseSurface = OledOnSurface,
    inverseOnSurface = OledBackground,
    outline = OledOutline,
    outlineVariant = OledHairline,
    surfaceBright = OledSurfaceHighest,
    surfaceDim = OledBackground,
    surfaceContainerLowest = OledBackground,
    surfaceContainerLow = OledSurface,
    surfaceContainer = OledSurface,
    surfaceContainerHigh = OledSurfaceHigh,
    surfaceContainerHighest = OledSurfaceHighest
)

private val LightColorScheme = lightColorScheme(
    primary = PaperInk,
    onPrimary = PaperBackground,
    primaryContainer = PaperSurfaceStrongWash,
    onPrimaryContainer = PaperInk,
    inversePrimary = OledOnSurface,
    secondary = PaperInkSecondary,
    onSecondary = PaperBackground,
    secondaryContainer = PaperSurfaceWash,
    onSecondaryContainer = PaperInk,
    tertiary = PaperInk,
    onTertiary = PaperBackground,
    tertiaryContainer = PaperSurfaceStrongWash,
    onTertiaryContainer = PaperInk,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer,
    background = PaperBackground,
    onBackground = PaperInk,
    surface = PaperSurface,
    onSurface = PaperInk,
    surfaceVariant = PaperSurfaceWash,
    onSurfaceVariant = PaperInkSoft,
    surfaceTint = Color.Transparent,
    inverseSurface = PaperInk,
    inverseOnSurface = PaperBackground,
    outline = PaperOutline,
    outlineVariant = PaperHairline,
    surfaceBright = PaperBackground,
    surfaceDim = PaperSurfaceHighest,
    surfaceContainerLowest = PaperBackground,
    surfaceContainerLow = PaperSurfaceLow,
    surfaceContainer = PaperSurfaceWash,
    surfaceContainerHigh = PaperSurfaceStrongWash,
    surfaceContainerHighest = PaperSurfaceHighest
)

/**
 * Keeps accents when dynamic color is explicitly requested, but enforces true-black OLED surfaces
 * and disables tonal surface tinting.
 */
private fun ColorScheme.withOledSurfaces() = copy(
    background = OledBackground,
    onBackground = OledOnSurface,
    surface = OledBackground,
    onSurface = OledOnSurface,
    surfaceVariant = OledSurfaceHigh,
    onSurfaceVariant = OledOnSurfaceVariant,
    surfaceTint = Color.Transparent,
    outline = OledOutline,
    outlineVariant = OledHairline,
    surfaceBright = OledSurfaceHighest,
    surfaceDim = OledBackground,
    surfaceContainerLowest = OledBackground,
    surfaceContainerLow = OledSurface,
    surfaceContainer = OledSurface,
    surfaceContainerHigh = OledSurfaceHigh,
    surfaceContainerHighest = OledSurfaceHighest
)

/**
 * Ensures status and navigation bar icon contrast matches the active Compose theme across API 24–37,
 * including Android 10–17 where per-app or per-location dark mode may differ from the system night mode.
 */
@Composable
fun SystemBarStyleEffect(lightBars: Boolean) {
    val activity = LocalActivity.current
    LaunchedEffect(activity, lightBars) {
        activity?.window?.setSystemBarStyle(lightBars)
    }
}

@Composable
fun BreezyWeatherTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Skysplit uses a curated minimalist ink-on-paper palette by default so wallpaper colors
    // don't reintroduce stock Material purple/pastel clutter.
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val colorScheme = remember(context, configuration, darkTheme, dynamicColor) {
        val isDynamic = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        if (darkTheme) {
            if (isDynamic) dynamicDarkColorScheme(context).withOledSurfaces() else DarkColorScheme
        } else {
            if (isDynamic) dynamicLightColorScheme(context).copy(surfaceTint = Color.Transparent) else LightColorScheme
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}

@Composable
fun themeRipple(
    bounded: Boolean = true,
) = ripple(
    color = MaterialTheme.colorScheme.onSurface,
    bounded = bounded
)
