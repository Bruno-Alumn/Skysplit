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

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.breezyweather.domain.compare.ModelForecast
import retrofit2.HttpException
import java.io.IOException
import java.util.Locale

/**
 * Forecasts for locations closer than about 100 m are shared
 */
data class CompareCoordinates(
    val latitude: Double,
    val longitude: Double,
) {
    val key: String = String.format(Locale.ROOT, "%.3f_%.3f", latitude, longitude)

    override fun equals(other: Any?) = other is CompareCoordinates && other.key == key
    override fun hashCode() = key.hashCode()
}

enum class CompareError {
    NETWORK,
    TIMEOUT,

    /**
     * Too many requests
     */
    RATE_LIMITED,

    /**
     * The server failed, or answered with something we don’t understand
     */
    SERVER,

    /**
     * The model doesn’t cover this location
     */
    NOT_AVAILABLE,
}

data class ModelStatus(
    /**
     * May be outdated if there is an [error], or if it [isLoading]
     */
    val forecast: ModelForecast? = null,
    val isLoading: Boolean = false,
    val error: CompareError? = null,
    /**
     * Last time we tried to fetch the forecast, whether it was successful or not
     */
    val lastAttempt: Long = 0L,
)

/**
 * Gets forecasts from all models at the same time. Each of them is independent: a slow or failing model never prevents
 * others from being displayed.
 *
 * What we already have is always emitted first, and then each model as soon as it’s available.
 *
 * @param scope requests are shared between screens, and survive them
 * @param onUpdated called in [scope] with new forecasts, once there is no other model being updated for the location
 */
class CompareRepository(
    private val fetcher: ModelForecastFetcher,
    private val diskCache: ForecastDiskCache,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    private val onUpdated: suspend (CompareCoordinates, List<ModelForecast>) -> Unit = { _, _ -> },
) {
    /**
     * Most recently used locations are last
     */
    private val statuses = LinkedHashMap<CompareCoordinates, MutableStateFlow<Map<String, ModelStatus>>>(
        MAX_LOCATIONS_IN_MEMORY,
        0.75f,
        true
    )
    private val requests = HashMap<Pair<CompareCoordinates, String>, Request>()

    /**
     * New forecasts [onUpdated] doesn’t know yet. Protected by [requests].
     */
    private val newForecasts = HashMap<CompareCoordinates, MutableMap<String, ModelForecast>>()

    @Volatile
    private var isPruned = false

    /**
     * Status by model id. A model is missing if it has never been requested.
     */
    fun getStatuses(coordinates: CompareCoordinates): StateFlow<Map<String, ModelStatus>> {
        return getMutableStatuses(coordinates).asStateFlow()
    }

    /**
     * Returns once all models are up-to-date, or failed to update
     *
     * @param force fetch even if we have a recent forecast
     */
    suspend fun refresh(
        coordinates: CompareCoordinates,
        modelIds: Collection<String>,
        force: Boolean = false,
    ) {
        modelIds.map { getOrStartRequest(coordinates, it, force) }.awaitAll()
    }

    /**
     * What we already have, without fetching anything
     */
    suspend fun getCached(coordinates: CompareCoordinates, modelIds: Collection<String>): Map<String, ModelForecast> {
        val current = getStatuses(coordinates).value
        return withContext(ioDispatcher) {
            modelIds.mapNotNull { modelId ->
                (current[modelId]?.forecast ?: diskCache.read(coordinates, modelId))?.let { modelId to it }
            }.toMap()
        }
    }

    private fun getMutableStatuses(coordinates: CompareCoordinates) = synchronized(statuses) {
        statuses.getOrPut(coordinates) {
            if (statuses.size >= MAX_LOCATIONS_IN_MEMORY) {
                // Don’t drop what is being displayed
                statuses.entries.firstOrNull { it.value.subscriptionCount.value == 0 }?.let { statuses.remove(it.key) }
            }
            MutableStateFlow(emptyMap())
        }
    }

    private fun getOrStartRequest(
        coordinates: CompareCoordinates,
        modelId: String,
        force: Boolean,
    ): Deferred<Unit> {
        val key = coordinates to modelId
        return synchronized(requests) {
            val current = requests[key]
            if (current != null && (current.isForced || !force)) {
                current.job
            } else {
                val startedAt = clock()
                lateinit var request: Request
                request = Request(
                    job = scope.async(start = CoroutineStart.LAZY) {
                        try {
                            // It may be about to conclude that no update is needed
                            current?.job?.join()
                            val isUpToDate = (getStatuses(coordinates).value[modelId]?.lastAttempt ?: 0L) > startedAt
                            update(coordinates, modelId, force && !isUpToDate)
                        } finally {
                            onRequestCompleted(key, request)
                        }
                    },
                    isForced = force
                )
                requests[key] = request
                request.job
            }
        }.also { it.start() }
    }

    private fun onRequestCompleted(key: Pair<CompareCoordinates, String>, request: Request) {
        val (coordinates, _) = key
        val forecasts = synchronized(requests) {
            if (requests[key] === request) requests.remove(key)
            if (requests.keys.any { it.first == coordinates }) null else newForecasts.remove(coordinates)
        } ?: return
        scope.launch {
            try {
                onUpdated(coordinates, forecasts.values.toList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Must not prevent forecasts from being displayed
                e.printStackTrace()
            }
        }
    }

    private suspend fun update(coordinates: CompareCoordinates, modelId: String, force: Boolean) {
        val flow = getMutableStatuses(coordinates)
        fun setStatus(transform: (ModelStatus) -> ModelStatus) {
            flow.update { it + (modelId to transform(it[modelId] ?: ModelStatus())) }
        }

        try {
            if (flow.value[modelId]?.forecast == null) {
                setStatus { it.copy(isLoading = true) }
                val cached = withContext(ioDispatcher) {
                    pruneOnce()
                    diskCache.read(coordinates, modelId)
                }
                if (cached != null) {
                    setStatus { it.copy(forecast = cached, lastAttempt = maxOf(it.lastAttempt, cached.fetchedAt)) }
                }
            }
            if (!force && !needsUpdate(flow.value[modelId])) return

            setStatus { it.copy(isLoading = true) }
            val result = withTimeoutOrNull(TIMEOUT) {
                fetcher.fetch(modelId, coordinates.latitude, coordinates.longitude)
            }
            if (result == null) {
                setStatus { it.copy(error = CompareError.TIMEOUT, lastAttempt = clock()) }
                return
            }
            val forecast = ModelForecast(modelId = modelId, fetchedAt = clock(), points = result)
            setStatus { it.copy(forecast = forecast, error = null, lastAttempt = forecast.fetchedAt) }
            synchronized(requests) { newForecasts.getOrPut(coordinates) { LinkedHashMap() }[modelId] = forecast }
            withContext(ioDispatcher) { diskCache.write(coordinates, forecast) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setStatus { it.copy(error = e.toCompareError(), lastAttempt = clock()) }
        } finally {
            setStatus { it.copy(isLoading = false) }
        }
    }

    private fun needsUpdate(status: ModelStatus?): Boolean {
        val lastAttempt = status?.lastAttempt ?: return true
        val interval = if (status.error != null) RETRY_INTERVAL else TIME_TO_LIVE
        // The device clock may have been changed
        return clock() - lastAttempt !in 0 until interval
    }

    private fun pruneOnce() {
        if (!isPruned) {
            isPruned = true
            diskCache.prune()
        }
    }

    private fun Exception.toCompareError(): CompareError = when (this) {
        is NoForecastException -> CompareError.NOT_AVAILABLE
        is HttpException -> when (code()) {
            // Open-Meteo answers with 400 when there is no data for the location
            400, 404, 422 -> CompareError.NOT_AVAILABLE
            429 -> CompareError.RATE_LIMITED
            else -> CompareError.SERVER
        }
        is IOException -> CompareError.NETWORK
        else -> CompareError.SERVER
    }

    private class Request(
        val job: Deferred<Unit>,
        val isForced: Boolean,
    )

    companion object {
        /**
         * A forecast is not fetched again during that time, unless the user asks for it
         */
        const val TIME_TO_LIVE = 15 * 60 * 1000L

        /**
         * When it failed, don’t try again each time the user comes back to the main screen
         */
        const val RETRY_INTERVAL = 60 * 1000L

        /**
         * Beyond that, there is no point in displaying an outdated forecast while waiting for a new one
         */
        const val MAX_AGE = 12 * 60 * 60 * 1000L

        const val TIMEOUT = 12_000L

        private const val MAX_LOCATIONS_IN_MEMORY = 12
    }
}
