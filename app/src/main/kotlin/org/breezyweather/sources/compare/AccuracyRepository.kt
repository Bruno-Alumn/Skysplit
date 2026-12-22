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

import breezyweather.domain.location.model.Location
import breezyweather.domain.weather.model.Weather
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.breezyweather.domain.compare.AccuracyEngine
import org.breezyweather.domain.compare.AccuracyHistory
import org.breezyweather.domain.compare.AccuracyReport
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.HourlyObservation
import org.breezyweather.domain.compare.ModelForecast
import org.breezyweather.domain.compare.hasDistinctPrimarySource
import org.breezyweather.domain.compare.isPrimarySourceReference
import org.breezyweather.domain.compare.toPrimaryForecast
import org.breezyweather.unit.speed.SpeedUnit
import org.breezyweather.unit.temperature.TemperatureUnit
import kotlin.math.abs

fun interface ObservationFetcher {
    /**
     * @param pastHours how far to go back in time
     */
    suspend fun fetch(latitude: Double, longitude: Double, pastHours: Int): List<HourlyObservation>
}

/**
 * Remembers what models predicted, and verifies it later. Nothing leaves the device.
 */
class AccuracyRepository(
    private val fetcher: ObservationFetcher,
    private val store: AccuracyStore,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
) {
    private class Place(var history: AccuracyHistory) {
        var lastFetch: Long? = null
    }

    /**
     * There are only a few places, and their history is small
     */
    private val places = HashMap<String, Place>()
    private val reports = HashMap<String, MutableStateFlow<AccuracyReport?>>()
    private val mutex = Mutex()
    private val fetchMutex = Mutex()
    private var isPruned = false

    /**
     * Null until something calls one of the methods below
     */
    fun getReport(coordinates: CompareCoordinates): StateFlow<AccuracyReport?> {
        return getMutableReport(coordinates).asStateFlow()
    }

    private fun getMutableReport(coordinates: CompareCoordinates) = synchronized(reports) {
        reports.getOrPut(AccuracyStore.keyOf(coordinates)) { MutableStateFlow(null) }
    }

    /**
     * Remembers what these forecasts say for the next hours
     */
    suspend fun record(coordinates: CompareCoordinates, forecasts: Collection<ModelForecast>) {
        update(coordinates) { AccuracyEngine.capture(it, forecasts, clock()) }
    }

    /**
     * Remembers what the main source says, for now and for the next hours
     *
     * @param onlyIfCompared does nothing if there is no other model to compare it to
     */
    suspend fun record(location: Location, onlyIfCompared: Boolean = false) {
        val weather = location.weather ?: return
        val coordinates = CompareCoordinates(location.latitude, location.longitude)
        if (onlyIfCompared && !isCompared(coordinates)) return
        val forecast = if (location.hasDistinctPrimarySource && !location.isPrimarySourceReference) {
            weather.toPrimaryForecast(location.forecastSource)
                ?.let { it.copy(modelId = accuracyIdOf(it.modelId, location.forecastSource)) }
        } else {
            null
        }
        val measurement = if (location.currentSource.orEmpty() in sourcesWithoutStations) null else weather.measurement
        update(coordinates) { history ->
            AccuracyEngine.capture(history, listOfNotNull(forecast), clock()).let {
                if (measurement == null) {
                    it
                } else {
                    AccuracyEngine.addMeasurement(
                        history = it,
                        time = measurement.time,
                        temperature = measurement.temperature,
                        windSpeed = measurement.windSpeed
                    )
                }
            }
        }
    }

    /**
     * What was really measured. When something is missing, or when the source fails, the current weather is completed with
     * the forecast of the main source, which must not be verified against itself.
     */
    private val Weather.measurement: HourlyObservation?
        get() {
            val measuredAt = base.currentUpdateTime?.time ?: return null
            // It was not updated the last time, unlike the forecast
            if (measuredAt < (base.refreshTime?.time ?: return null)) return null
            val forecasts = hourlyForecast.filter { abs(it.date.time - measuredAt) <= 2 * HOUR_IN_MILLIS }
            return HourlyObservation(
                time = measuredAt,
                // The missing ones are copied as is from the forecast
                temperature = current?.temperature?.temperature
                    ?.takeIf { value -> forecasts.none { it.temperature?.temperature == value } }
                    ?.toDouble(TemperatureUnit.CELSIUS),
                windSpeed = current?.wind?.speed
                    ?.takeIf { value -> forecasts.none { it.wind?.speed == value } }
                    ?.toDouble(SpeedUnit.METER_PER_SECOND)
            )
        }

    private suspend fun isCompared(coordinates: CompareCoordinates): Boolean {
        return getPlace(coordinates).history.pending.any { !it.modelId.startsWith(CompareModel.PRIMARY_ID) }
    }

    /**
     * Verifies forecasts for which the time has come. Does nothing most of the time.
     */
    suspend fun verify(coordinates: CompareCoordinates) = fetchMutex.withLock {
        val now = clock()
        val place = getPlace(coordinates)
        val oldest = AccuracyEngine.getMatured(AccuracyEngine.prune(place.history, now), now)
            .minOfOrNull { minOf(it.targetTime, it.rainStart) }
            // Also drops what is outdated
            ?: return@withLock update(coordinates) { AccuracyEngine.prune(it, now) }
        // The device clock may have been changed
        if (place.lastFetch?.let { now - it in 0 until FETCH_INTERVAL } == true) return@withLock

        place.lastFetch = now
        val observations = try {
            withTimeoutOrNull(CompareRepository.TIMEOUT) {
                fetcher.fetch(
                    latitude = coordinates.latitude,
                    longitude = coordinates.longitude,
                    pastHours = ((now - oldest) / HOUR_IN_MILLIS + 1).toInt()
                )
            }
        } catch (e: CancellationException) {
            place.lastFetch = null
            throw e
        } catch (_: Exception) {
            // We will try again later: there are 3 days to do so
            null
        }
        update(coordinates) { AccuracyEngine.verify(it, observations.orEmpty(), now) }
    }

    private suspend fun update(coordinates: CompareCoordinates, transform: (AccuracyHistory) -> AccuracyHistory) {
        val place = getPlace(coordinates)
        mutex.withLock {
            val updated = transform(place.history)
            if (updated != place.history) {
                place.history = updated
                withContext(ioDispatcher) { store.write(coordinates, updated) }
            }
            getMutableReport(coordinates).value = AccuracyEngine.getReport(updated)
        }
    }

    private suspend fun getPlace(coordinates: CompareCoordinates): Place = mutex.withLock {
        places.getOrPut(AccuracyStore.keyOf(coordinates)) {
            withContext(ioDispatcher) {
                if (!isPruned) {
                    isPruned = true
                    store.prune()
                }
                Place(store.read(coordinates))
            }
        }
    }

    companion object {
        /**
         * There is something new every hour at most
         */
        const val FETCH_INTERVAL = 20 * 60_000L

        /**
         * Their “current weather” is another forecast, such as when there is no source for it at all
         */
        private val sourcesWithoutStations = setOf("", "openmeteo", "metno")

        /**
         * The main source can be changed at any time, whereas history is kept
         */
        fun accuracyIdOf(modelId: String, forecastSource: String): String {
            return if (modelId == CompareModel.PRIMARY_ID) "$modelId:$forecastSource" else modelId
        }
    }
}
