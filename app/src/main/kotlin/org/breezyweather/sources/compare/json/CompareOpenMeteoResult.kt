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

package org.breezyweather.sources.compare.json

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class CompareOpenMeteoResult(
    val hourly: CompareOpenMeteoHourly? = null,
)

@Serializable
data class CompareOpenMeteoHourly(
    /**
     * Epoch in seconds
     */
    val time: List<Long> = emptyList(),
    @SerialName("temperature_2m") val temperature: List<Double?>? = null,
    @SerialName("relative_humidity_2m") val humidity: List<Double?>? = null,
    val precipitation: List<Double?>? = null,
    @SerialName("precipitation_probability") val precipitationProbability: List<Double?>? = null,
    @SerialName("cloud_cover") val cloudCover: List<Double?>? = null,
    @SerialName("wind_speed_10m") val windSpeed: List<Double?>? = null,
    @SerialName("wind_direction_10m") val windDirection: List<Double?>? = null,
    @SerialName("wind_gusts_10m") val windGusts: List<Double?>? = null,
)
