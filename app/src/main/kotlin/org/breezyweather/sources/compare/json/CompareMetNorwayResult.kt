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
import org.breezyweather.common.serializer.DateSerializer
import java.util.Date

@Serializable
data class CompareMetNorwayResult(
    val properties: CompareMetNorwayProperties? = null,
)

@Serializable
data class CompareMetNorwayProperties(
    val timeseries: List<CompareMetNorwayTimeseries>? = null,
)

@Serializable
data class CompareMetNorwayTimeseries(
    @Serializable(DateSerializer::class) val time: Date,
    val data: CompareMetNorwayData? = null,
)

@Serializable
data class CompareMetNorwayData(
    val instant: CompareMetNorwayPeriod? = null,
    @SerialName("next_1_hours") val next1Hours: CompareMetNorwayPeriod? = null,
    @SerialName("next_6_hours") val next6Hours: CompareMetNorwayPeriod? = null,
)

@Serializable
data class CompareMetNorwayPeriod(
    val details: CompareMetNorwayDetails? = null,
)

@Serializable
data class CompareMetNorwayDetails(
    @SerialName("air_temperature") val temperature: Double? = null,
    @SerialName("relative_humidity") val humidity: Double? = null,
    @SerialName("cloud_area_fraction") val cloudCover: Double? = null,
    @SerialName("wind_speed") val windSpeed: Double? = null,
    @SerialName("wind_speed_of_gust") val windGusts: Double? = null,
    @SerialName("wind_from_direction") val windDirection: Double? = null,
    @SerialName("precipitation_amount") val precipitation: Double? = null,
    @SerialName("probability_of_precipitation") val precipitationProbability: Double? = null,
)
