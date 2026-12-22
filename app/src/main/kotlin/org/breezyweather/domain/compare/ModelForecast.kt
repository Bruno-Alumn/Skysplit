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

package org.breezyweather.domain.compare

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Forecast of a single weather model, as provided by its source: steps may be irregular (every hour during the first
 * days, then every 3 or 6 hours).
 *
 * All values are stored in a fixed unit (°C, m/s, mm, %). They are only converted when displayed.
 */
@Serializable
data class ModelForecast(
    @SerialName("m") val modelId: String,
    /**
     * Epoch in milliseconds
     */
    @SerialName("f") val fetchedAt: Long,
    /**
     * Sorted by time
     */
    @SerialName("p") val points: List<ForecastPoint>,
)

@Serializable
data class ForecastPoint(
    /**
     * Epoch in milliseconds
     */
    @SerialName("t") val time: Long,
    /**
     * In °C
     */
    @SerialName("tt") val temperature: Double? = null,
    /**
     * In m/s
     */
    @SerialName("ws") val windSpeed: Double? = null,
    /**
     * In m/s
     */
    @SerialName("wg") val windGusts: Double? = null,
    /**
     * Direction the wind is coming from, in degrees
     */
    @SerialName("wd") val windDirection: Double? = null,
    /**
     * Total falling from [time], and during [precipitationHours], in mm
     */
    @SerialName("pp") val precipitation: Double? = null,
    @SerialName("ph") val precipitationHours: Int = 1,
    /**
     * In %. Covers the same period as [precipitation].
     */
    @SerialName("po") val precipitationProbability: Double? = null,
    /**
     * In %
     */
    @SerialName("cc") val cloudCover: Double? = null,
    /**
     * In %
     */
    @SerialName("rh") val humidity: Double? = null,
)
