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
import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import org.breezyweather.R

/**
 * All digits have the same width, so that numbers are aligned in tables, and don’t move when they are updated
 */
const val TABULAR_NUMBERS = "tnum"

/**
 * Geist variable font on Android 8.0+ (API 26+ where variable font variation settings are supported),
 * falling back cleanly to system SansSerif on Android 7.x (API 24–25) so font weights stay distinct.
 */
@OptIn(ExperimentalTextApi::class)
val SkysplitFontFamily: FontFamily = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
    FontFamily(
        listOf(
            FontWeight.Light,
            FontWeight.Normal,
            FontWeight.Medium,
            FontWeight.SemiBold,
            FontWeight.Bold
        ).map {
            Font(
                R.font.geist,
                weight = it,
                variationSettings = FontVariation.Settings(FontVariation.weight(it.weight))
            )
        }
    )
} else {
    FontFamily.SansSerif
}

private fun TextStyle.inSkysplit(tracking: Float = 0f, tabular: Boolean = true) = copy(
    fontFamily = SkysplitFontFamily,
    letterSpacing = tracking.em,
    fontFeatureSettings = if (tabular) TABULAR_NUMBERS else null
)

val Typography = Typography().run {
    copy(
        displayLarge = displayLarge.inSkysplit(tracking = -0.03f, tabular = true),
        displayMedium = displayMedium.inSkysplit(tracking = -0.03f, tabular = true),
        displaySmall = displaySmall.inSkysplit(tracking = -0.025f, tabular = true),
        headlineLarge = headlineLarge.inSkysplit(tracking = -0.02f, tabular = true),
        headlineMedium = headlineMedium.inSkysplit(tracking = -0.02f, tabular = true),
        headlineSmall = headlineSmall.inSkysplit(tracking = -0.015f, tabular = true),
        titleLarge = titleLarge.inSkysplit(tracking = -0.015f, tabular = true),
        titleMedium = titleMedium.inSkysplit(tracking = -0.01f, tabular = true),
        titleSmall = titleSmall.inSkysplit(tabular = true),
        bodyLarge = bodyLarge.inSkysplit(tabular = true),
        bodyMedium = bodyMedium.inSkysplit(tabular = true),
        bodySmall = bodySmall.inSkysplit(tabular = true),
        labelLarge = labelLarge.inSkysplit(tabular = true),
        labelMedium = labelMedium.inSkysplit(tabular = true),
        labelSmall = labelSmall.inSkysplit(tabular = true)
    )
}
