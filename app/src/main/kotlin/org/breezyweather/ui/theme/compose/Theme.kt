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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = Cobalt80,
    onPrimary = Cobalt20,
    primaryContainer = Cobalt30,
    onPrimaryContainer = Cobalt90,
    inversePrimary = Cobalt40,
    secondary = Sky80,
    onSecondary = Sky20,
    secondaryContainer = Sky30,
    onSecondaryContainer = Sky90,
    tertiary = Amber80,
    onTertiary = Amber20,
    tertiaryContainer = Amber30,
    onTertiaryContainer = Amber90,
    surfaceTint = Cobalt80
)

private val LightColorScheme = lightColorScheme(
    primary = Cobalt40,
    onPrimary = Neutral100,
    primaryContainer = Cobalt90,
    onPrimaryContainer = Cobalt10,
    inversePrimary = Cobalt80,
    secondary = Sky40,
    onSecondary = Neutral100,
    secondaryContainer = Sky90,
    onSecondaryContainer = Sky10,
    tertiary = Amber40,
    onTertiary = Neutral100,
    tertiaryContainer = Amber90,
    onTertiaryContainer = Amber10,
    background = Neutral98,
    onBackground = Neutral10,
    surface = Neutral98,
    onSurface = Neutral10,
    surfaceVariant = NeutralVariant90,
    onSurfaceVariant = NeutralVariant30,
    surfaceTint = Cobalt40,
    outline = NeutralVariant50,
    outlineVariant = NeutralVariant80,
    surfaceBright = Neutral98,
    surfaceDim = Neutral87,
    surfaceContainerLowest = Neutral100,
    surfaceContainerLow = Neutral96,
    surfaceContainer = Neutral94,
    surfaceContainerHigh = Neutral92,
    surfaceContainerHighest = Neutral90
)

/**
 * Keeps accents, but uses black for the background, and the same neutral surfaces whatever the wallpaper is
 */
private fun ColorScheme.withOledSurfaces() = copy(
    background = OledBackground,
    onBackground = OledOnSurface,
    surface = OledBackground,
    onSurface = OledOnSurface,
    surfaceVariant = OledSurfaceHighest,
    onSurfaceVariant = OledOnSurfaceVariant,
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

@Composable
fun BreezyWeatherTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Dynamic color is available on Android 12+
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    // Changes when the wallpaper does
    val configuration = LocalConfiguration.current
    val colorScheme = remember(context, configuration, darkTheme, dynamicColor) {
        val isDynamic = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        if (darkTheme) {
            (if (isDynamic) dynamicDarkColorScheme(context) else DarkColorScheme).withOledSurfaces()
        } else {
            if (isDynamic) dynamicLightColorScheme(context) else LightColorScheme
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
    color = MaterialTheme.colorScheme.primary,
    bounded = bounded
)
