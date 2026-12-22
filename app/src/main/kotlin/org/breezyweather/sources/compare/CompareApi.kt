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

package org.breezyweather.sources.compare

import org.breezyweather.sources.compare.json.CompareMetNorwayResult
import org.breezyweather.sources.compare.json.CompareOpenMeteoResult
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Query

interface CompareOpenMeteoApi {
    @GET("v1/forecast?timezone=GMT&timeformat=unixtime&wind_speed_unit=ms")
    suspend fun getForecast(
        @Header("User-Agent") userAgent: String,
        @Query("latitude") latitude: Double,
        @Query("longitude") longitude: Double,
        @Query("models") model: String,
        @Query("hourly") hourly: String,
        @Query("forecast_days") forecastDays: Int,
    ): CompareOpenMeteoResult

    /**
     * Hours that are over, and the current one
     */
    @GET("v1/forecast?timezone=GMT&timeformat=unixtime&wind_speed_unit=ms&forecast_hours=1")
    suspend fun getPastHours(
        @Header("User-Agent") userAgent: String,
        @Query("latitude") latitude: Double,
        @Query("longitude") longitude: Double,
        @Query("hourly") hourly: String,
        @Query("past_hours") pastHours: Int,
    ): CompareOpenMeteoResult
}

interface CompareMetNorwayApi {
    /**
     * An identifying User-Agent is mandatory
     */
    @GET("locationforecast/2.0/complete.json")
    suspend fun getForecast(
        @Header("User-Agent") userAgent: String,
        @Query("lat") latitude: Double,
        @Query("lon") longitude: Double,
    ): CompareMetNorwayResult
}
