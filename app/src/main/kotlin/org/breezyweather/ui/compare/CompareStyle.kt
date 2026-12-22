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
import androidx.compose.ui.graphics.luminance
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.sources.compare.CompareError
import kotlin.math.abs
import kotlin.math.sqrt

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

private val Cold = Color(0xFF2A78D6)
private val Hot = Color(0xFFE8552D)
private val Rain = Color(0xFF2A78D6)
private val Wind = Color(0xFF1BAF7A)
private val Cloud = Color(0xFF8A8F9A)
private val Humidity = Color(0xFF14A3B8)

/**
 * Background of table cells. It’s light enough for the text to be readable in both themes.
 *
 * @param value in the unit used in the domain
 */
internal fun CompareMetric.cellColor(value: Double): Color {
    fun Color.scaled(intensity: Double) = copy(alpha = (intensity.coerceIn(0.0, 1.0) * MAX_CELL_ALPHA).toFloat())
    return when (this) {
        CompareMetric.TEMPERATURE -> {
            val intensity = (value - MILD_TEMPERATURE) / 22
            (if (intensity < 0) Cold else Hot).scaled(abs(intensity))
        }
        CompareMetric.WIND -> Wind.scaled(value / 20)
        // Most of the time, it’s less than 1 mm
        CompareMetric.PRECIPITATION -> if (value < 0.05) Color.Transparent else Rain.scaled(0.15 + sqrt(value / 6))
        CompareMetric.CLOUD_COVER -> Cloud.scaled(value / 100)
        CompareMetric.HUMIDITY -> Humidity.scaled((value - 30) / 70)
    }
}

private const val MILD_TEMPERATURE = 13.0
private const val MAX_CELL_ALPHA = 0.5
