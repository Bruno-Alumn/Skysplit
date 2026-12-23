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

package org.breezyweather.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import org.breezyweather.ui.theme.compose.DarkError
import org.breezyweather.ui.theme.compose.DarkErrorContainer
import org.breezyweather.ui.theme.compose.DarkOnError
import org.breezyweather.ui.theme.compose.DarkOnErrorContainer
import org.breezyweather.ui.theme.compose.LightError
import org.breezyweather.ui.theme.compose.LightErrorContainer
import org.breezyweather.ui.theme.compose.LightOnError
import org.breezyweather.ui.theme.compose.LightOnErrorContainer
import org.breezyweather.ui.theme.compose.OledBackground
import org.breezyweather.ui.theme.compose.OledHairline
import org.breezyweather.ui.theme.compose.OledOnSurface
import org.breezyweather.ui.theme.compose.OledOnSurfaceVariant
import org.breezyweather.ui.theme.compose.OledOutline
import org.breezyweather.ui.theme.compose.OledSurface
import org.breezyweather.ui.theme.compose.OledSurfaceHigh
import org.breezyweather.ui.theme.compose.PaperBackground
import org.breezyweather.ui.theme.compose.PaperHairline
import org.breezyweather.ui.theme.compose.PaperInk
import org.breezyweather.ui.theme.compose.PaperInkSoft
import org.breezyweather.ui.theme.compose.PaperOutline
import org.breezyweather.ui.theme.compose.PaperSurfaceLow
import org.breezyweather.ui.theme.compose.PaperSurfaceStrongWash
import org.breezyweather.ui.theme.compose.PaperSurfaceWash
import org.junit.jupiter.api.Test
import kotlin.math.max
import kotlin.math.min

class ThemeColorContrastTest {

    private fun contrastRatio(a: Color, b: Color): Double {
        val lumA = a.luminance().toDouble()
        val lumB = b.luminance().toDouble()
        val lighter = max(lumA, lumB)
        val darker = min(lumA, lumB)
        return (lighter + 0.05) / (darker + 0.05)
    }

    @Test
    fun lightInkOnPaperMeetsWcagAA() {
        PaperBackground shouldBe Color(0xFFFFFFFF)
        contrastRatio(PaperInk, PaperBackground) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(PaperInk, PaperSurfaceLow) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(PaperInk, PaperSurfaceWash) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(PaperInk, PaperSurfaceStrongWash) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(PaperInkSoft, PaperBackground) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(PaperInkSoft, PaperSurfaceWash) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(LightOnError, LightError) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(LightOnErrorContainer, LightErrorContainer) shouldBeGreaterThanOrEqual 4.5
    }

    @Test
    fun darkOledColorsMeetWcagAAAndPreserveTrueBlack() {
        OledBackground shouldBe Color(0xFF000000)
        contrastRatio(OledOnSurface, OledBackground) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(OledOnSurface, OledSurface) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(OledOnSurface, OledSurfaceHigh) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(OledOnSurfaceVariant, OledBackground) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(OledOnSurfaceVariant, OledSurface) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(DarkOnError, DarkError) shouldBeGreaterThanOrEqual 4.5
        contrastRatio(DarkOnErrorContainer, DarkErrorContainer) shouldBeGreaterThanOrEqual 4.5
    }

    @Test
    fun outlinesAreVisibleAgainstSurfaces() {
        // Hairline and outline tokens must have distinct luminance from their respective backgrounds
        (PaperOutline.luminance() < PaperHairline.luminance()) shouldBe true
        (PaperHairline.luminance() < PaperBackground.luminance()) shouldBe true
        (OledOutline.luminance() > OledHairline.luminance()) shouldBe true
        (OledHairline.luminance() > OledBackground.luminance()) shouldBe true
    }
}
