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

import androidx.compose.ui.graphics.Color

// Minimalist ink-on-paper light theme. Must be consistent with values/colors.xml

val PaperBackground = Color(0xFFFFFFFF)
val PaperSurface = Color(0xFFFFFFFF)
val PaperSurfaceLow = Color(0xFFF8F9FA)
val PaperSurfaceWash = Color(0xFFF5F5F6)
val PaperSurfaceStrongWash = Color(0xFFECEDEE)
val PaperSurfaceHighest = Color(0xFFE4E6E9)
val PaperHairline = Color(0xFFE7E8EA)
val PaperOutline = Color(0xFFC3C6CB)
val PaperInk = Color(0xFF0D1014)
val PaperInkSecondary = Color(0xFF3C424B)
val PaperInkSoft = Color(0xFF5A6069)

// True-black OLED dark theme. Must be consistent with values-night/colors.xml

val OledBackground = Color(0xFF000000)
val OledSurface = Color(0xFF0F1113)
val OledSurfaceHigh = Color(0xFF1A1D20)
val OledSurfaceHighest = Color(0xFF252830)
val OledHairline = Color(0xFF1F2226)
val OledOutline = Color(0xFF3D4147)
val OledOnSurface = Color(0xFFF4F5F6)
val OledOnSurfaceSecondary = Color(0xFFC5C9D0)
val OledOnSurfaceVariant = Color(0xFF9AA0A8)

// Semantic error tokens

val LightError = Color(0xFFB3261E)
val LightOnError = Color(0xFFFFFFFF)
val LightErrorContainer = Color(0xFFF9DEDC)
val LightOnErrorContainer = Color(0xFF410E0B)

val DarkError = Color(0xFFFF7B72)
val DarkOnError = Color(0xFF3B0907)
val DarkErrorContainer = Color(0xFF5C1512)
val DarkOnErrorContainer = Color(0xFFFFDAD6)
