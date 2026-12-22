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

import breezyweather.domain.location.model.Location
import breezyweather.domain.weather.model.Weather
import org.breezyweather.unit.precipitation.PrecipitationUnit
import org.breezyweather.unit.ratio.RatioUnit
import org.breezyweather.unit.speed.SpeedUnit
import org.breezyweather.unit.temperature.TemperatureUnit

private const val OPEN_METEO_SOURCE_ID = "openmeteo"
private const val OPEN_METEO_MODELS_PARAMETER = "weatherModels"
private const val OPEN_METEO_BEST_MATCH = "best_match"
private const val MET_NORWAY_SOURCE_ID = "metno"
private const val BRIGHT_SKY_SOURCE_ID = "brightsky"

/**
 * Sources that give precipitation of the preceding hour. It’s saved as is, whereas we want it for the hour that starts.
 */
private val sourcesWithPrecedingPrecipitation = setOf(OPEN_METEO_SOURCE_ID, BRIGHT_SKY_SOURCE_ID)

/**
 * Open-Meteo renamed some of its models, so the ones used by the main source may differ from those we compare
 */
private val openMeteoModelsInCatalog = setOf(
    "ecmwf_ifs025",
    "gfs_seamless",
    "ncep_gfs_seamless",
    "icon_seamless",
    "dwd_icon_seamless",
    "meteofrance_seamless",
    "gem_seamless",
    "cmc_gem_seamless",
    "metno_seamless"
)

/**
 * Whether the main source of the location provides something different from the models of the catalog. Otherwise, it
 * would count twice in the consensus.
 */
val Location.hasDistinctPrimarySource: Boolean
    get() = when (forecastSource) {
        "" -> false
        MET_NORWAY_SOURCE_ID -> false
        OPEN_METEO_SOURCE_ID -> parameters[OPEN_METEO_SOURCE_ID]
            ?.get(OPEN_METEO_MODELS_PARAMETER)
            .let { it.isNullOrEmpty() || it !in openMeteoModelsInCatalog }
        else -> true
    }

/**
 * Whether the main source is what Open-Meteo considers as the best for this place. The accuracy of models is deduced
 * from it, so it can’t be verified: it would always win.
 */
val Location.isPrimarySourceReference: Boolean
    get() = forecastSource == OPEN_METEO_SOURCE_ID &&
        parameters[OPEN_METEO_SOURCE_ID]
            ?.get(OPEN_METEO_MODELS_PARAMETER)
            .let { it.isNullOrEmpty() || it == OPEN_METEO_BEST_MATCH }

/**
 * Forecast of the main source, as already saved for the location
 *
 * @param sourceId id of the main source
 */
fun Weather.toPrimaryForecast(sourceId: String): ModelForecast? {
    val points = hourlyForecast.map { hourly ->
        ForecastPoint(
            time = hourly.date.time,
            temperature = hourly.temperature?.temperature?.toDouble(TemperatureUnit.CELSIUS),
            windSpeed = hourly.wind?.speed?.toDouble(SpeedUnit.METER_PER_SECOND),
            windGusts = hourly.wind?.gusts?.toDouble(SpeedUnit.METER_PER_SECOND),
            // -1 means variable
            windDirection = hourly.wind?.degree?.takeIf { it >= 0 },
            precipitation = hourly.precipitation?.total?.toDouble(PrecipitationUnit.MILLIMETER),
            precipitationProbability = hourly.precipitationProbability?.total?.toDouble(RatioUnit.PERCENT),
            cloudCover = hourly.cloudCover?.toDouble(RatioUnit.PERCENT),
            humidity = hourly.relativeHumidity?.toDouble(RatioUnit.PERCENT)
        )
    }.sortedBy { it.time }
    if (points.isEmpty()) return null

    return ModelForecast(
        modelId = CompareModel.PRIMARY_ID,
        fetchedAt = base.forecastUpdateTime?.time ?: base.refreshTime?.time ?: 0L,
        points = points.mapIndexed { index, point ->
            val next = points.getOrNull(index + 1)
            if (sourceId in sourcesWithPrecedingPrecipitation) {
                val total = next?.takeIf { it.time - point.time == HOUR_IN_MILLIS }
                point.copy(
                    precipitation = total?.precipitation,
                    precipitationProbability = total?.precipitationProbability
                )
            } else {
                // Some sources only have a forecast every 3 or 6 hours. The last one has the same step as the previous one.
                val step = next?.let { it.time - point.time }
                    ?: points.getOrNull(index - 1)?.let { point.time - it.time }
                    ?: HOUR_IN_MILLIS
                point.copy(precipitationHours = (step / HOUR_IN_MILLIS).toInt().coerceIn(1, 6))
            }
        }.let { if (sourceId == OPEN_METEO_SOURCE_ID) it.withPrecipitationSteps() else it }
    )
}
