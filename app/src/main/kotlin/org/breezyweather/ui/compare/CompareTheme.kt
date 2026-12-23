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

package org.breezyweather.ui.compare

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import kotlinx.coroutines.launch
import org.breezyweather.R
import org.breezyweather.ui.theme.compose.Typography as BaseTypography

/**
 * Ink on paper: there is no accent color and there are no containers, so that the only colors are those of the data
 *
 * @param hasOwnSurfaces false inside of a card of the main screen, which has its own background
 */
@Composable
internal fun CompareTheme(
    hasOwnSurfaces: Boolean = true,
    content: @Composable () -> Unit,
) {
    val isDark = isDarkTheme
    val base = MaterialTheme.colorScheme
    val colors = remember(isDark, base, hasOwnSurfaces) {
        val inks = if (isDark) DarkInks else LightInks
        inks.applyTo(base).let { if (hasOwnSurfaces) inks.applySurfacesTo(it) else it }
    }
    MaterialTheme(colorScheme = colors, typography = CompareTypography) {
        val indication = remember(colors.onSurface) { InkIndication(colors.onSurface) }
        CompositionLocalProvider(LocalIndication provides indication, content = content)
    }
}

private class Inks(
    val paper: Color,
    val ink: Color,
    val softInk: Color,
    val line: Color,
    val strongLine: Color,
    val wash: Color,
    val strongWash: Color,
) {
    fun applyTo(base: ColorScheme) = base.copy(
        primary = ink,
        onPrimary = paper,
        secondaryContainer = strongWash,
        onSecondaryContainer = ink,
        onSurface = ink,
        onSurfaceVariant = softInk,
        outline = strongLine,
        outlineVariant = line,
        surfaceContainerHigh = wash,
        surfaceContainerHighest = strongWash,
        inverseSurface = ink,
        inverseOnSurface = paper
    )

    fun applySurfacesTo(base: ColorScheme) = base.copy(
        background = paper,
        onBackground = ink,
        surface = paper,
        surfaceContainerLowest = paper,
        surfaceContainerLow = paper,
        surfaceContainer = paper,
        surfaceTint = Color.Transparent
    )
}

private val LightInks = Inks(
    paper = Color(0xFFFFFFFF),
    ink = Color(0xFF0D1014),
    softInk = Color(0xFF666B73),
    line = Color(0xFFE7E8EA),
    strongLine = Color(0xFFC3C6CB),
    wash = Color(0xFFF5F5F6),
    strongWash = Color(0xFFECEDEE)
)

/**
 * True black, for OLED screens
 */
private val DarkInks = Inks(
    paper = Color(0xFF000000),
    ink = Color(0xFFF4F5F6),
    softInk = Color(0xFF8F949C),
    line = Color(0xFF1F2226),
    strongLine = Color(0xFF3D4147),
    wash = Color(0xFF0F1113),
    strongWash = Color(0xFF1A1D20)
)

@OptIn(ExperimentalTextApi::class)
private val Geist: FontFamily = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
    FontFamily(
        listOf(FontWeight.Light, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map {
            Font(
                R.font.geist,
                weight = it,
                variationSettings = FontVariation.Settings(FontVariation.weight(it.weight))
            )
        }
    )
} else {
    // Variable font axes require API 26+; fall back to system sans-serif so Light/Medium/Bold stay distinct on API 24–25
    FontFamily.SansSerif
}

private val CompareTypography: Typography = BaseTypography.run {
    fun TextStyle.inGeist(tracking: Float = 0f) = copy(fontFamily = Geist, letterSpacing = tracking.em)

    // Tabular digits are for small texts which are aligned: the larger they are, the more their gaps are visible
    fun TextStyle.inLargeGeist(tracking: Float = 0f) = inGeist(tracking).copy(fontFeatureSettings = null)
    copy(
        displayLarge = displayLarge.inLargeGeist(-0.04f),
        displayMedium = displayMedium.inLargeGeist(-0.04f),
        displaySmall = displaySmall.inLargeGeist(-0.03f),
        headlineLarge = headlineLarge.inLargeGeist(-0.02f),
        headlineMedium = headlineMedium.inLargeGeist(-0.02f),
        headlineSmall = headlineSmall.inLargeGeist(-0.02f),
        titleLarge = titleLarge.inLargeGeist(-0.015f),
        titleMedium = titleMedium.inLargeGeist(-0.01f),
        titleSmall = titleSmall.inLargeGeist(),
        bodyLarge = bodyLarge.inGeist(),
        bodyMedium = bodyMedium.inGeist(),
        bodySmall = bodySmall.inGeist(),
        labelLarge = labelLarge.inLargeGeist(),
        labelMedium = labelMedium.inGeist(),
        labelSmall = labelSmall.inGeist()
    )
}

/**
 * What is touched is slightly darker, without anything that spreads from the finger
 */
private data class InkIndication(private val ink: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = InkNode(interactionSource, ink)
}

private class InkNode(
    private val interactionSource: InteractionSource,
    private val ink: Color,
) : Modifier.Node(), DrawModifierNode {
    private val alpha = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            val active = mutableSetOf<Any>()
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press, is FocusInteraction.Focus, is HoverInteraction.Enter ->
                        active.add(interaction)
                    is PressInteraction.Release -> active.remove(interaction.press)
                    is PressInteraction.Cancel -> active.remove(interaction.press)
                    is FocusInteraction.Unfocus -> active.remove(interaction.focus)
                    is HoverInteraction.Exit -> active.remove(interaction.enter)
                }
                val target = if (active.isEmpty()) 0f else PRESSED_ALPHA
                launch { alpha.animateTo(target, tween(if (active.isEmpty()) 260 else 60)) }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (alpha.value > 0f) {
            drawRoundRect(ink.copy(alpha = alpha.value), cornerRadius = CornerRadius(12.dp.toPx()))
        }
    }
}

private const val PRESSED_ALPHA = 0.07f
