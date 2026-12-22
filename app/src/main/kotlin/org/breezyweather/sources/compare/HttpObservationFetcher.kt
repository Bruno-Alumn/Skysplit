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

import org.breezyweather.domain.compare.HourlyObservation
import javax.inject.Inject

/**
 * There is no free API giving measurements for the whole world. The closest thing is what Open-Meteo has for hours that
 * just ended: the best model for the place, corrected with the latest measurements.
 */
class HttpObservationFetcher @Inject constructor(
    private val forecastFetcher: HttpModelForecastFetcher,
) : ObservationFetcher {

    override suspend fun fetch(latitude: Double, longitude: Double, pastHours: Int): List<HourlyObservation> {
        return forecastFetcher.fetchPastHours(latitude, longitude, pastHours).map {
            HourlyObservation(
                time = it.time,
                temperature = it.temperature,
                windSpeed = it.windSpeed,
                precipitation = it.precipitation
            )
        }
    }
}
