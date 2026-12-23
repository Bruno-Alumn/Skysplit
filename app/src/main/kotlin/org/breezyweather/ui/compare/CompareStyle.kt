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

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.sources.compare.CompareError
import kotlin.math.sqrt

/**
 * How the content is split, in dp
 *
 * @param firstSize width of the pane at the start, or height of the one at the top
 * @param gap between both panes: nothing can be displayed there
 */
internal data class PaneLayout(
    val kind: Kind,
    val firstSize: Float = 0f,
    val gap: Float = 0f,
) {
    enum class Kind {
        /**
         * Phones, and cover screens of foldables
         */
        SINGLE,

        /**
         * Unfolded foldables, tablets, and phones in landscape
         */
        SIDE_BY_SIDE,

        /**
         * Foldables that are half opened on a table: what to look at is above the hinge, what to touch is below
         */
        TABLETOP,
    }
}

/**
 * Where the screen folds, in dp from the start or the top of the content
 *
 * @param isVertical whether halves are side by side
 */
internal data class Hinge(
    val isVertical: Boolean,
    val start: Float,
    val end: Float,
    val isHalfOpened: Boolean,
)

/**
 * What changes with the size of the window, in dp
 */
internal object CompareLayout {
    /**
     * Width from which the chart and the rest are side by side. Unfolded foldables are at least that wide, and some of
     * them don’t tell where they fold when they are flat.
     */
    const val TWO_PANE_MIN_WIDTH = 640f

    /**
     * On tablets, lines that are too long are hard to read
     */
    const val MAX_CONTENT_WIDTH = 840f

    /**
     * Height of the window below which there is no room for tabs above or below the content
     */
    private const val SHORT_WINDOW_HEIGHT = 480f

    /**
     * Halves that are smaller than that are not worth being separate panes
     */
    private const val MIN_PANE_WIDTH = 280f
    private const val MIN_TOP_PANE_HEIGHT = 240f
    private const val MIN_BOTTOM_PANE_HEIGHT = 160f

    /**
     * What is above and below the chart in its card
     */
    private const val CHART_CARD_EXTRAS = 220f

    fun hasSideTabs(windowHeight: Float): Boolean = windowHeight < SHORT_WINDOW_HEIGHT

    /**
     * Panes never cross the hinge, even when the screen is flat: there is still a crease
     */
    fun panesOf(width: Float, height: Float, hinge: Hinge?): PaneLayout = when {
        hinge != null && hinge.isVertical && hinge.start >= MIN_PANE_WIDTH && width - hinge.end >= MIN_PANE_WIDTH ->
            PaneLayout(
                PaneLayout.Kind.SIDE_BY_SIDE,
                firstSize = hinge.start.coerceAtLeast(0f),
                gap = (hinge.end - hinge.start).coerceAtLeast(0f)
            )
        hinge != null && !hinge.isVertical && hinge.isHalfOpened &&
            hinge.start >= MIN_TOP_PANE_HEIGHT && height - hinge.end >= MIN_BOTTOM_PANE_HEIGHT ->
            PaneLayout(
                PaneLayout.Kind.TABLETOP,
                firstSize = hinge.start.coerceAtLeast(0f),
                gap = (hinge.end - hinge.start).coerceAtLeast(0f)
            )
        width >= TWO_PANE_MIN_WIDTH -> PaneLayout(PaneLayout.Kind.SIDE_BY_SIDE, firstSize = width / 2)
        else -> PaneLayout(PaneLayout.Kind.SINGLE)
    }

    /**
     * The whole card must be visible at once, to see values while the finger is on the chart
     *
     * @param availableHeight height of the pane which contains the chart
     */
    fun chartHeight(kind: PaneLayout.Kind, availableHeight: Float): Float = when (kind) {
        PaneLayout.Kind.SINGLE -> (availableHeight * 0.34f).coerceIn(150f, 260f)
        else -> (availableHeight - CHART_CARD_EXTRAS).coerceIn(150f, 340f)
    }
}

internal val isDarkTheme: Boolean
    @Composable
    @ReadOnlyComposable
    get() = MaterialTheme.colorScheme.surface.luminance() < 0.5f

internal val CompareModel.color: Color
    @Composable
    @ReadOnlyComposable
    get() = Color(if (isDarkTheme) darkColor else lightColor)

@get:StringRes
internal val CompareMetric.shortNameId: Int
    get() = when (this) {
        CompareMetric.TEMPERATURE -> R.string.compare_metric_temperature
        CompareMetric.WIND -> R.string.compare_metric_wind
        CompareMetric.PRECIPITATION -> R.string.compare_metric_rain
        CompareMetric.CLOUD_COVER -> R.string.compare_metric_clouds
        CompareMetric.HUMIDITY -> R.string.compare_metric_humidity
    }

@get:DrawableRes
internal val CompareMetric.iconId: Int
    get() = when (this) {
        CompareMetric.TEMPERATURE -> R.drawable.ic_device_thermostat
        CompareMetric.WIND -> R.drawable.ic_wind
        CompareMetric.PRECIPITATION -> R.drawable.ic_umbrella
        CompareMetric.CLOUD_COVER -> R.drawable.ic_cloud
        CompareMetric.HUMIDITY -> R.drawable.ic_humidity_percentage
    }

@get:StringRes
internal val Confidence.nameId: Int
    get() = when (this) {
        Confidence.HIGH -> R.string.compare_agreement_high
        Confidence.MEDIUM -> R.string.compare_agreement_medium
        Confidence.LOW -> R.string.compare_agreement_low
    }

/**
 * Always displayed with [nameId], so that it’s not the only way to tell them apart
 */
internal val Confidence.color: Color
    @Composable
    @ReadOnlyComposable
    get() = when (this) {
        Confidence.HIGH -> if (isDarkTheme) Color(0xFF3DBE6C) else Color(0xFF0B7A34)
        Confidence.MEDIUM -> if (isDarkTheme) Color(0xFFF2B33D) else Color(0xFF9A6200)
        Confidence.LOW -> if (isDarkTheme) Color(0xFFFF7B72) else Color(0xFFC62828)
    }

@get:StringRes
internal val CompareError.messageId: Int
    get() = when (this) {
        CompareError.NETWORK -> R.string.compare_error_network
        CompareError.TIMEOUT -> R.string.compare_error_timeout
        CompareError.RATE_LIMITED -> R.string.compare_error_rate_limited
        CompareError.SERVER -> R.string.compare_error_server
        CompareError.NOT_AVAILABLE -> R.string.compare_error_not_available
    }

/**
 * Rain displayed along with another metric
 */
internal val rainColor: Color
    @Composable
    @ReadOnlyComposable
    get() = if (isDarkTheme) Color(0xFF4C9BF0) else Rain

private val Rain = Color(0xFF2A78D6)
private val Wind = Color(0xFF1BAF7A)
private val Cloud = Color(0xFF8A8F9A)
private val Humidity = Color(0xFF14A3B8)

/**
 * From cold to hot, always the same color for the same temperature
 *
 * @param celsius it’s the unit used in the domain
 */
internal fun temperatureColor(celsius: Double, isDark: Boolean): Color {
    val stops = if (isDark) DarkTemperatures else LightTemperatures
    val next = stops.indexOfFirst { it.first >= celsius }
    if (next == 0) return stops.first().second
    if (next < 0) return stops.last().second
    val (low, lowColor) = stops[next - 1]
    val (high, highColor) = stops[next]
    return lerp(lowColor, highColor, ((celsius - low) / (high - low)).toFloat())
}

private val LightTemperatures = listOf(
    -10.0 to Color(0xFF5B4BC4),
    2.0 to Color(0xFF2F7DE1),
    11.0 to Color(0xFF22A6B3),
    18.0 to Color(0xFFE0A21B),
    26.0 to Color(0xFFEC6A2C),
    35.0 to Color(0xFFC9243F)
)
private val DarkTemperatures = listOf(
    -10.0 to Color(0xFF8E7DFF),
    2.0 to Color(0xFF4F9DFF),
    11.0 to Color(0xFF3CC6CF),
    18.0 to Color(0xFFF5BE41),
    26.0 to Color(0xFFFF8148),
    35.0 to Color(0xFFFF5068)
)

/**
 * Marks of table cells.
 *
 * @param value in the unit used in the domain
 */
internal fun CompareMetric.cellColor(value: Double, isDark: Boolean): Color {
    fun Color.scaled(intensity: Double) = copy(alpha = intensity.coerceIn(0.0, 1.0).toFloat())
    return when (this) {
        CompareMetric.TEMPERATURE -> temperatureColor(value, isDark)
        CompareMetric.WIND -> Wind.scaled(value / 20)
        // Most of the time, it’s less than 1 mm
        CompareMetric.PRECIPITATION -> if (value < 0.05) Color.Transparent else Rain.scaled(0.15 + sqrt(value / 6))
        CompareMetric.CLOUD_COVER -> Cloud.scaled(value / 100)
        CompareMetric.HUMIDITY -> Humidity.scaled((value - 30) / 70)
    }
}
