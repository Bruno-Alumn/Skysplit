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

import org.breezyweather.BreezyWeather
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.ForecastPoint
import org.breezyweather.sources.openmeteo.OpenMeteoService
import retrofit2.Retrofit
import javax.inject.Inject
import javax.inject.Named
import kotlin.math.roundToLong

fun interface ModelForecastFetcher {
    /**
     * Never returns an empty list
     *
     * @throws NoForecastException if the model doesn’t cover the location
     */
    suspend fun fetch(modelId: String, latitude: Double, longitude: Double): List<ForecastPoint>
}

class NoForecastException : Exception()

/**
 * None of these APIs needs a key
 */
class HttpModelForecastFetcher @Inject constructor(
    @Named("JsonClient") private val client: Retrofit.Builder,
    private val openMeteoService: OpenMeteoService,
) : ModelForecastFetcher {

    private var metNorwayApi: CompareMetNorwayApi? = null
    private var openMeteoApi: Pair<String, CompareOpenMeteoApi>? = null

    // The Retrofit builder is mutable, hence the synchronization
    @Synchronized
    private fun getMetNorwayApi(): CompareMetNorwayApi {
        return metNorwayApi ?: client
            .baseUrl(MET_NORWAY_BASE_URL)
            .build()
            .create(CompareMetNorwayApi::class.java)
            .also { metNorwayApi = it }
    }

    @Synchronized
    private fun getOpenMeteoApi(): CompareOpenMeteoApi {
        // Can be changed at any time by the user in settings
        val baseUrl = openMeteoService.forecastBaseUrl
        openMeteoApi?.let { (url, api) -> if (url == baseUrl) return api }
        return client
            .baseUrl(baseUrl)
            .build()
            .create(CompareOpenMeteoApi::class.java)
            .also { openMeteoApi = baseUrl to it }
    }

    override suspend fun fetch(modelId: String, latitude: Double, longitude: Double): List<ForecastPoint> {
        // Truncating avoids being throttled, and gives more privacy. That’s about 10 m.
        val lat = latitude.truncated
        val lon = longitude.truncated
        val userAgent = BreezyWeather.instance.userAgent
        val points = if (modelId == CompareModel.MET_NORWAY.id) {
            getMetNorwayApi().getForecast(userAgent, lat, lon).toForecastPoints()
        } else {
            getOpenMeteoApi().getForecast(
                userAgent = userAgent,
                latitude = lat,
                longitude = lon,
                model = modelId,
                hourly = OPEN_METEO_HOURLY,
                forecastDays = FORECAST_DAYS
            ).toForecastPoints(stepHours = CompareModel.catalog.firstOrNull { it.id == modelId }?.stepHours ?: 1)
        }
        return points.ifEmpty { throw NoForecastException() }
    }

    /**
     * What Open-Meteo knows about hours that are over
     */
    suspend fun fetchPastHours(latitude: Double, longitude: Double, pastHours: Int): List<ForecastPoint> {
        return getOpenMeteoApi().getPastHours(
            userAgent = BreezyWeather.instance.userAgent,
            latitude = latitude.truncated,
            longitude = longitude.truncated,
            hourly = "temperature_2m,precipitation,wind_speed_10m",
            pastHours = pastHours
        ).toForecastPoints()
    }

    private val Double.truncated: Double
        get() = (this * 10_000).roundToLong() / 10_000.0

    companion object {
        private const val MET_NORWAY_BASE_URL = "https://api.met.no/weatherapi/"
        private const val FORECAST_DAYS = 7
        private const val OPEN_METEO_HOURLY = "temperature_2m,relative_humidity_2m,precipitation," +
            "precipitation_probability,cloud_cover,wind_speed_10m,wind_direction_10m,wind_gusts_10m"
    }
}
