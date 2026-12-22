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

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle

/**
 * All digits have the same width, so that numbers are aligned in tables, and don’t move when they are updated
 */
const val TABULAR_NUMBERS = "tnum"

private fun TextStyle.withTabularNumbers() = copy(fontFeatureSettings = TABULAR_NUMBERS)

val Typography = Typography().run {
    copy(
        displayLarge = displayLarge.withTabularNumbers(),
        displayMedium = displayMedium.withTabularNumbers(),
        displaySmall = displaySmall.withTabularNumbers(),
        headlineLarge = headlineLarge.withTabularNumbers(),
        headlineMedium = headlineMedium.withTabularNumbers(),
        headlineSmall = headlineSmall.withTabularNumbers(),
        titleLarge = titleLarge.withTabularNumbers(),
        titleMedium = titleMedium.withTabularNumbers(),
        titleSmall = titleSmall.withTabularNumbers(),
        bodyLarge = bodyLarge.withTabularNumbers(),
        bodyMedium = bodyMedium.withTabularNumbers(),
        bodySmall = bodySmall.withTabularNumbers(),
        labelLarge = labelLarge.withTabularNumbers(),
        labelMedium = labelMedium.withTabularNumbers(),
        labelSmall = labelSmall.withTabularNumbers()
    )
}
