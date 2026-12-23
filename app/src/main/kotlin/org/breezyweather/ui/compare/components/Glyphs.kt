/*
 * This file is part of Skysplit, a fork of Breezy Weather.
 *
 * Skysplit is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Skysplit is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Skysplit. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.ui.compare.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Thin lines, as light as those of charts
 */
internal object Glyphs {
    val Back = glyph("Back", "M20 12H4.5M10.5 5.5L4 12L10.5 18.5", isDirectional = true)
    val Share = glyph("Share", "M12 15V3.5M7.5 7.5L12 3.5L16.5 7.5M5 12.5V20.5H19V12.5")
    val More = glyph("More", "M4 9H20M4 15.5H14", isDirectional = true)
    val Expand = glyph("Expand", "M7 10L12 15L17 10")
    val Forward = glyph("Forward", "M4 12H19.5M13.5 5.5L20 12L13.5 18.5", isDirectional = true)
    val Check = glyph("Check", "M5 12.5L10 17.5L19.5 7")
    val Adjust = glyph(
        "Adjust",
        "M4 8H12.5M17.5 8H20M4 16H6.5M11.5 16H20M15 5.5A2.5 2.5 0 1 1 15 10.5A2.5 2.5 0 1 1 15 5.5" +
            "M9 13.5A2.5 2.5 0 1 1 9 18.5A2.5 2.5 0 1 1 9 13.5"
    )

    private fun glyph(name: String, path: String, isDirectional: Boolean = false): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = isDirectional)
            .addPath(
                pathData = addPathNodes(path),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.5f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
            .build()
}
