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

package org.breezyweather.compare

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.breezyweather.domain.compare.ForecastPoint
import org.breezyweather.domain.compare.ModelForecast
import org.breezyweather.sources.compare.CompareCoordinates
import org.breezyweather.sources.compare.CompareError
import org.breezyweather.sources.compare.CompareRepository
import org.breezyweather.sources.compare.ForecastDiskCache
import org.breezyweather.sources.compare.ModelForecastFetcher
import org.breezyweather.sources.compare.NoForecastException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class CompareRepositoryTest {

    @TempDir
    lateinit var directory: File

    private val paris = CompareCoordinates(48.8566, 2.3522)
    private val points = listOf(ForecastPoint(time = START, temperature = 12.0, precipitation = 0.3))
    private val requests = mutableListOf<String>()
    private val updates = mutableListOf<List<String>>()

    private var clockOffset = START

    private fun TestScope.clock() = clockOffset + currentTime
    private fun TestScope.createCache() = ForecastDiskCache(directory, CompareRepository.MAX_AGE) { clock() }
    private fun TestScope.createRepository(fetcher: ModelForecastFetcher): CompareRepository {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return CompareRepository(
            fetcher = { modelId, latitude, longitude ->
                requests.add(modelId)
                fetcher.fetch(modelId, latitude, longitude)
            },
            diskCache = createCache(),
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
            clock = { clock() },
            onUpdated = { _, forecasts -> updates.add(forecasts.map { it.modelId }) }
        )
    }

    @Test
    fun `tells which forecasts are new once all of them are available`() = runTest {
        val repository = createRepository { modelId, _, _ ->
            when (modelId) {
                "slow" -> delay(1000)
                "broken" -> throw IOException()
            }
            points
        }
        launch { repository.refresh(paris, listOf("slow", "fast", "broken")) }
        launch { repository.refresh(paris, listOf("other")) }
        runCurrent()
        updates.shouldBeEmpty()
        advanceUntilIdle()
        updates.single() shouldContainExactlyInAnyOrder listOf("slow", "fast", "other")

        // Nothing new
        repository.refresh(paris, listOf("slow", "fast"))
        advanceUntilIdle()
        updates.size shouldBe 1
        repository.refresh(paris, listOf("fast"), force = true)
        advanceUntilIdle()
        updates.last() shouldContainExactly listOf("fast")
    }

    @Test
    fun `gets what is already there without fetching`() = runTest {
        createRepository { _, _, _ -> points }.refresh(paris, listOf("a"))
        requests.clear()
        val restarted = createRepository { _, _, _ -> points }
        restarted.getCached(paris, listOf("a", "b")).mapValues { it.value.points } shouldBe mapOf("a" to points)
        requests.shouldBeEmpty()
    }

    @Test
    fun `models are fetched in parallel`() = runTest {
        val repository = createRepository { _, _, _ ->
            delay(1000)
            points
        }
        repository.refresh(paris, listOf("a", "b", "c", "d", "e"))
        currentTime shouldBe 1000
        repository.getStatuses(paris).value.values.map { it.forecast?.points } shouldContainExactly List(5) { points }
    }

    @Test
    fun `a failing or slow model does not affect others`() = runTest {
        val repository = createRepository { modelId, _, _ ->
            when (modelId) {
                "network" -> throw IOException()
                "coverage" -> throw NoForecastException()
                "crash" -> throw IllegalStateException()
                "stuck" -> awaitCancellation()
                else -> points
            }
        }
        val job = launch {
            repository.refresh(paris, listOf("network", "coverage", "crash", "stuck", "ok"))
        }
        runCurrent()
        // Available before others have finished
        repository.getStatuses(paris).value.getValue("ok").let {
            it.forecast.shouldNotBeNull()
            it.isLoading shouldBe false
            it.error.shouldBeNull()
        }
        repository.getStatuses(paris).value.getValue("stuck").isLoading shouldBe true

        job.join()
        currentTime shouldBe CompareRepository.TIMEOUT
        val statuses = repository.getStatuses(paris).value
        statuses.mapValues { it.value.error } shouldBe mapOf(
            "network" to CompareError.NETWORK,
            "coverage" to CompareError.NOT_AVAILABLE,
            "crash" to CompareError.SERVER,
            "stuck" to CompareError.TIMEOUT,
            "ok" to null
        )
        statuses.values.filter { it.isLoading }.shouldBeEmpty()
    }

    @Test
    fun `forecasts are cached for 15 minutes, unless forced`() = runTest {
        val repository = createRepository { _, _, _ -> points }
        repository.refresh(paris, listOf("a"))
        repository.refresh(paris, listOf("a"))
        requests.size shouldBe 1

        repository.refresh(paris, listOf("a"), force = true)
        requests.size shouldBe 2

        clockOffset += CompareRepository.TIME_TO_LIVE - 1
        repository.refresh(paris, listOf("a", "b"))
        requests shouldContainExactly listOf("a", "a", "b")

        clockOffset += 1
        repository.refresh(paris, listOf("a", "b"))
        requests shouldContainExactly listOf("a", "a", "b", "a")
    }

    @Test
    fun `cache is specific to a location`() = runTest {
        val repository = createRepository { _, latitude, _ -> listOf(ForecastPoint(START, temperature = latitude)) }
        val oslo = CompareCoordinates(59.91, 10.75)
        repository.refresh(paris, listOf("a"))
        repository.refresh(oslo, listOf("a"))
        // Same place
        repository.refresh(CompareCoordinates(48.85663, 2.35218), listOf("a"))
        requests.size shouldBe 2
        repository.getStatuses(oslo).value.getValue("a").forecast?.points?.first()?.temperature shouldBe 59.91
        repository.getStatuses(paris).value.getValue("a").forecast?.points?.first()?.temperature shouldBe 48.8566
    }

    @Test
    fun `forecasts are restored from disk after a restart, and displayed while updating`() = runTest {
        createRepository { _, _, _ -> points }.refresh(paris, listOf("a", "b"))
        requests.clear()

        // Still valid
        val upToDate = createRepository { _, _, _ -> error("Not expected") }
        upToDate.getStatuses(paris).value.shouldBeEmpty()
        upToDate.refresh(paris, listOf("a"))
        upToDate.getStatuses(paris).value.getValue("a").forecast?.points shouldBe points
        requests.shouldBeEmpty()

        // Outdated, and we are offline
        clockOffset += CompareRepository.TIME_TO_LIVE
        val outdated = createRepository { _, _, _ ->
            delay(500)
            throw IOException()
        }
        val job = launch { outdated.refresh(paris, listOf("a")) }
        runCurrent()
        outdated.getStatuses(paris).value.getValue("a").let {
            it.forecast?.points shouldBe points
            it.isLoading shouldBe true
        }
        job.join()
        outdated.getStatuses(paris).value.getValue("a").let {
            it.forecast?.points shouldBe points
            it.error shouldBe CompareError.NETWORK
        }
    }

    @Test
    fun `failures are not retried immediately`() = runTest {
        val repository = createRepository { _, _, _ -> throw IOException() }
        repository.refresh(paris, listOf("a"))
        repository.refresh(paris, listOf("a"))
        requests.size shouldBe 1
        clockOffset += CompareRepository.RETRY_INTERVAL
        repository.refresh(paris, listOf("a"))
        requests.size shouldBe 2
        repository.refresh(paris, listOf("a"), force = true)
        requests.size shouldBe 3
    }

    @Test
    fun `simultaneous requests are shared`() = runTest {
        val repository = createRepository { _, _, _ ->
            delay(1000)
            points
        }
        val card = launch { repository.refresh(paris, listOf("a", "b")) }
        val screen = launch { repository.refresh(paris, listOf("b", "c"), force = true) }
        card.join()
        screen.join()
        requests shouldContainExactlyInAnyOrder listOf("a", "b", "c")
        repository.getStatuses(paris).value.values.filter { it.isLoading }.shouldBeEmpty()
    }

    @Test
    fun `leaving the screen does not cancel the request for others`() = runTest {
        val repository = createRepository { _, _, _ ->
            delay(1000)
            points
        }
        val card = launch { repository.refresh(paris, listOf("a")) }
        runCurrent()
        card.cancel()
        repository.refresh(paris, listOf("a"))
        requests.size shouldBe 1
        repository.getStatuses(paris).value.getValue("a").forecast.shouldNotBeNull()
    }

    @Test
    fun `corrupted and expired files are ignored`() = runTest {
        val cache = createCache()
        cache.write(paris, ModelForecast("a", clock(), points))
        cache.read(paris, "a")?.points shouldBe points
        cache.read(paris, "b").shouldBeNull()

        directory.listFiles().shouldNotBeNull().single().writeText("{\"m\":")
        cache.read(paris, "a").shouldBeNull()

        cache.write(paris, ModelForecast("a", clock(), points))
        clockOffset += CompareRepository.MAX_AGE + 1
        cache.read(paris, "a").shouldBeNull()
    }
}
