package io.github.brunoalumn.skysplit.data

import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WeatherModel.AEMET
import io.github.brunoalumn.skysplit.core.model.WeatherModel.ECMWF
import io.github.brunoalumn.skysplit.core.model.WeatherModel.GEM
import io.github.brunoalumn.skysplit.core.model.WeatherModel.GFS
import io.github.brunoalumn.skysplit.data.ForecastFetcher.Needs
import io.github.brunoalumn.skysplit.data.network.AemetClient
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.data.store.CachedCityForecast
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext

/** Runs the real fetcher and disk store. The test decides when each request ends; disk and computation take a step. */
@OptIn(ExperimentalCoroutinesApi::class)
class ForecastFetcherTest {
    @TempDir
    lateinit var dir: File

    private val madrid = City("madrid", "Madrid", countryCode = "ES", latitude = 40.42, longitude = -3.70)
    private val now = System.currentTimeMillis()

    private fun ok(vararg models: WeatherModel, at: Long = now) = models.associateWith {
        ModelForecast(it, at, List(24) { h -> ForecastPoint((now / HOUR + h) * HOUR, temperatureC = 20.0) })
    }

    private fun failed(vararg models: WeatherModel) =
        models.associateWith { ModelForecast(it, now, emptyList(), error = "Network error") }

    /** Runs in place when already on the main thread and queues otherwise, like Dispatchers.Main.immediate. */
    private class MainImmediate(private val queue: CoroutineDispatcher) : CoroutineDispatcher() {
        private var onMain = false

        override fun isDispatchNeeded(context: CoroutineContext) = !onMain
        override fun dispatch(context: CoroutineContext, block: Runnable) = queue.dispatch(context) { run(block::run) }

        fun run(block: () -> Unit) {
            onMain = true
            try {
                block()
            } finally {
                onMain = false
            }
        }
    }

    private class Request(val models: Set<WeatherModel>) {
        val response = CompletableDeferred<Map<WeatherModel, ModelForecast>>()
    }

    private inner class Rig(private val test: TestScope, enabled: Set<WeatherModel>) {
        val state = MutableStateFlow(
            SkysplitUiState(isHydrated = true, activeCity = madrid, settings = AppSettings(enabledModels = enabled)),
        )
        val memory = CityScopedMemoryCache()
        val guard = CitySwitchGuard()
        val store = AppStore(Files.createTempDirectory(dir.toPath(), "s").toFile(), StandardTestDispatcher(test.testScheduler))
        val requests = ArrayList<Request>()
        var key = ""
        var recomputed = 0
        var saved = 0
        var whileComputing: () -> Unit = {}
        var generation = guard.advance(madrid.id)

        private val main = MainImmediate(StandardTestDispatcher(test.testScheduler))
        private val scope = CoroutineScope(main + SupervisorJob())

        val fetcher = ForecastFetcher(
            scope = scope,
            uiState = state,
            memory = memory,
            citySwitchGuard = guard,
            recoveryGate = ConnectivityRecoveryGate(),
            appStore = store,
            aemetApiKey = { key },
            hooks = object : ForecastFetcher.Hooks {
                override fun compare(
                    city: City,
                    forecasts: Map<WeatherModel, ModelForecast>,
                    settings: AppSettings,
                    nowMillis: Long,
                    history: AccuracyHistoryFile,
                    refreshedAtMillis: Long,
                ) = ConsensusEngine.compute(
                    city,
                    forecasts,
                    settings.enabledModels,
                    nowMillis = nowMillis,
                    refreshedAtMillis = refreshedAtMillis,
                ).also { whileComputing() }

                override fun summarize(
                    history: AccuracyHistoryFile,
                    cityName: String,
                    metric: AccuracyMetric,
                    settings: AppSettings,
                ) = AccuracyEngine.summarize(history, cityName, metric)

                override fun recompute() { recomputed++ }
                override fun knownSecrets() = emptyList<String>()
                override fun deletedCityIds() = emptySet<String>()
                override fun onForecastsSaved() { saved++ }
                override fun onRefreshWritten(cityId: String, nowMillis: Long) = Unit
                override fun onAccuracyCaptured() = Unit
            },
            computeDispatcher = StandardTestDispatcher(test.testScheduler),
            fetchForecasts = { _, models, _, _ -> Request(models).also { requests += it }.response.await() },
        )

        fun refresh() = main.run { fetcher.refresh(madrid, generation) }

        fun open(needs: Needs) = main.run { fetcher.open(madrid, needs, generation) }

        fun removeAemetKey() {
            key = ""
            main.run { scope.launch { fetcher.removeAemet(madrid) } }
        }

        fun changeAemetKey(new: String) {
            key = new
            fetcher.onAemetKeyChanged()
            main.run { fetcher.fetchMissing(madrid, setOf(AEMET), generation) }
        }

        fun enable(model: WeatherModel) {
            state.update { it.copy(settings = it.settings.copy(enabledModels = it.settings.enabledModels + model)) }
            main.run { fetcher.fetchMissing(madrid, setOf(model), generation) }
        }

        /** Answers every request still open, including those that an earlier answer leads to. */
        fun answerAll() {
            while (true) {
                test.advanceUntilIdle()
                val open = requests.filter { it.response.isActive }.ifEmpty { return }
                open.forEach { it.response.complete(ok(*it.models.toTypedArray())) }
            }
        }

        suspend fun disk() = store.readForecastCache(madrid.id, AppStore.EXTENDED_OFFLINE_CACHE_AGE_MILLIS)!!
    }

    private fun rigTest(vararg enabled: WeatherModel, body: suspend Rig.(TestScope) -> Unit) =
        runTest { Rig(this, enabled.toSet()).body(this) }

    @Test
    fun `a refresh and a model enabled meanwhile keep each other's forecasts, whichever ends first`() {
        for (refreshFirst in listOf(true, false)) {
            rigTest(ECMWF, GFS) {
                refresh()
                enable(GEM)
                val (all, gem) = requests
                assertEquals(listOf(setOf(ECMWF, GFS), setOf(GEM)), requests.map { it.models })
                val answers = listOf<() -> Any>({ all.response.complete(ok(ECMWF, GFS)) }, { gem.response.complete(ok(GEM)) })
                for (answer in if (refreshFirst) answers else answers.reversed()) answer()
                answerAll()
                assertEquals(2, requests.size) // nothing had to be fetched again
                val three = setOf(ECMWF, GFS, GEM)
                assertEquals(three, memory.forecastsFor(madrid.id).keys)
                assertEquals(three, disk().forecasts.map { it.model }.toSet())
                assertEquals(three, state.value.comparisonData!!.models.toSet())
                assertFalse(state.value.isRefreshing)
            }
        }
    }

    @Test
    fun `answers older than those of another fetch are not a failure`() {
        val newer = ok(ECMWF, GFS, at = now + 1_000L)
        val result = ForecastSwrMerger.merge(newer, ok(ECMWF, GFS), nowMillis = now)
        assertFalse(result.allFetchedFailed)
        assertEquals(newer, result.mergedForecasts)
        assertTrue(ForecastSwrMerger.merge(newer, failed(ECMWF, GFS), nowMillis = now).allFetchedFailed)
    }

    @Test
    fun `a new AEMET key is used even while a refresh with the old one runs`() = rigTest(ECMWF, AEMET) { test ->
        key = "old"
        refresh()
        test.advanceUntilIdle()
        enable(AEMET)
        test.advanceUntilIdle()
        assertEquals(1, requests.size) // the refresh brings it
        key = "new"
        enable(AEMET)
        test.advanceUntilIdle()
        assertEquals(setOf(AEMET), requests.last().models)
        answerAll()
        assertFalse(state.value.isRefreshing)
    }

    @Test
    fun `a model kept from before the last refresh shows its own time`() = rigTest(ECMWF, GFS) { test ->
        val old = now - 10 * HOUR
        memory.setCitySnapshot(madrid.id, ok(ECMWF, GFS, at = old), emptyMap(), AccuracyHistoryFile(cityId = madrid.id), null, old)
        refresh()
        test.advanceUntilIdle()
        requests.last().response.complete(ok(GFS) + failed(ECMWF))
        test.advanceUntilIdle()
        val kept = memory.forecastsFor(madrid.id)
        val refreshed = memory.refreshedAtFor(madrid.id)
        assertTrue(refreshed!! >= now)
        fun shown(vararg models: WeatherModel) =
            ConsensusEngine.compute(madrid, kept, models.toSet(), refreshedAtMillis = refreshed).lastUpdatedMillis
        assertEquals(old, shown(ECMWF))
        assertEquals(now, shown(ECMWF, GFS))
    }

    @Test
    fun `removing the only model forgets the time of its refresh`() = rigTest(AEMET) {
        val old = now - 3 * HOUR
        memory.setCitySnapshot(madrid.id, ok(AEMET, at = old), emptyMap(), AccuracyHistoryFile(cityId = madrid.id), null, old)
        removeAemetKey()
        answerAll()
        enable(ECMWF)
        answerAll()
        assertTrue(disk().fetchedAtMillis >= now)
    }

    @Test
    fun `opening a city fetches everything, only what its cache lacks, or nothing`() {
        val lisbon = City("lisbon", "Lisbon", countryCode = "PT", latitude = 38.72, longitude = -9.14)
        val enabled = setOf(ECMWF, GFS, AEMET)
        fun needs(forecasts: Map<WeatherModel, ModelForecast>?, city: City = madrid, age: Long = 0L, key: String = "") =
            ForecastFetcher.needs(
                city, enabled, forecasts?.let { CachedCityForecast(city.id, now - age, it.values.toList()) }, now, key,
            )
        assertEquals(Needs.ALL, needs(null))
        assertEquals(Needs.ALL, needs(ok(ECMWF, GFS), age = HOUR))
        assertEquals(Needs.ALL, needs(ok(GEM))) // nothing to show
        assertEquals(Needs.ALL, needs(failed(ECMWF, GFS)))
        assertEquals(Needs.MISSING, needs(ok(ECMWF)))
        assertEquals(Needs.NOTHING, needs(ok(ECMWF, GFS)))
        assertEquals(Needs.NOTHING, needs(ok(ECMWF) + failed(GFS))) // not retried at every launch
        assertEquals(Needs.MISSING, needs(ok(ECMWF, GFS), key = "key"))
        assertEquals(Needs.NOTHING, needs(ok(ECMWF, GFS), city = lisbon, key = "key"))
    }

    @Test
    fun `a failed model stays in the cache with its error, and is not asked for again`() = rigTest(ECMWF, GFS) { test ->
        refresh()
        test.advanceUntilIdle()
        requests[0].response.complete(ok(ECMWF) + failed(GFS))
        answerAll()
        assertEquals(Needs.NOTHING, ForecastFetcher.needs(madrid, setOf(ECMWF, GFS), disk(), now, ""))
    }

    @Test
    fun `failing to complete a recent cache keeps it without a failure notice`() = rigTest(ECMWF, GFS) { test ->
        memory.setCitySnapshot(madrid.id, ok(ECMWF), emptyMap(), AccuracyHistoryFile(cityId = madrid.id), null, now)
        state.update { it.copy(comparisonData = ConsensusEngine.compute(madrid, ok(ECMWF), setOf(ECMWF, GFS))) }
        open(Needs.MISSING)
        test.advanceUntilIdle()
        assertEquals(listOf(setOf(GFS)), requests.map { it.models })
        requests[0].response.complete(failed(GFS))
        answerAll()
        assertNull(state.value.errorMessage)
        assertEquals(listOf(ECMWF), state.value.comparisonData!!.models)
        assertFalse(state.value.isRefreshing)
    }

    @Test
    fun `a refused key removes the forecast it brought, on screen and on disk`() {
        val refused = mapOf(AEMET to ModelForecast(AEMET, now, emptyList(), error = AemetClient.INVALID_KEY_ERROR))
        // The other models answer, or fail too.
        for (others in listOf(ok(ECMWF), failed(ECMWF))) {
            rigTest(ECMWF, AEMET) { test ->
                key = "old"
                refresh()
                answerAll()
                assertTrue(AEMET in state.value.comparisonData!!.models)
                refresh()
                val savedBefore = saved
                requests.last().response.complete(others + refused)
                answerAll()
                assertEquals(savedBefore + 1, saved) // tells the widget
                assertEquals(AemetClient.INVALID_KEY_ERROR, memory.forecastsFor(madrid.id).getValue(AEMET).error)
                assertTrue(memory.forecastsFor(madrid.id).getValue(ECMWF).points.isNotEmpty())
                assertEquals(listOf(ECMWF), disk().forecasts.filter { it.points.isNotEmpty() }.map { it.model })
                if (others.getValue(ECMWF).error == null) {
                    assertEquals(listOf(ECMWF), state.value.comparisonData!!.models)
                } else {
                    assertEquals(1, recomputed)
                }
            }
        }
    }

    @Test
    fun `a refusal of the old key leaves the forecast of the new one`() = rigTest(ECMWF, AEMET) { test ->
        val refused = mapOf(AEMET to ModelForecast(AEMET, now, emptyList(), error = AemetClient.INVALID_KEY_ERROR))
        key = "old"
        refresh()
        test.advanceUntilIdle()
        key = "new"
        enable(AEMET)
        test.advanceUntilIdle()
        requests[1].response.complete(ok(AEMET))
        test.advanceUntilIdle()
        requests[0].response.complete(ok(ECMWF) + refused)
        answerAll()
        assertNull(memory.forecastsFor(madrid.id).getValue(AEMET).error)
        assertEquals(setOf(ECMWF, AEMET), state.value.comparisonData!!.models.toSet())
        assertEquals(setOf(ECMWF, AEMET), disk().forecasts.filter { it.points.isNotEmpty() }.map { it.model }.toSet())
        assertTrue(memory.failuresFor(madrid.id).isEmpty())
    }

    @Test
    fun `a changed key is used at once, though the old one brought a forecast`() = rigTest(ECMWF, AEMET) { test ->
        key = "old"
        refresh()
        answerAll()
        changeAemetKey("new")
        test.advanceUntilIdle()
        assertEquals(listOf(setOf(ECMWF, AEMET), setOf(AEMET)), requests.map { it.models })
        // Until it answers, the forecast stays, and turning on another model does not lose the request.
        assertTrue(AEMET in state.value.comparisonData!!.models)
        enable(GFS)
        test.advanceUntilIdle()
        assertEquals(setOf(AEMET, GFS), requests.last().models)
        answerAll()
        enable(GEM)
        test.advanceUntilIdle()
        assertEquals(setOf(GEM), requests.last().models) // the new key was answered
        answerAll()
        assertFalse(state.value.isRefreshing)
    }

    @Test
    fun `a key changed during a refresh is used at once, though the old one brought a forecast`() =
        rigTest(ECMWF, AEMET) { test ->
            val refused = mapOf(AEMET to ModelForecast(AEMET, now, emptyList(), error = AemetClient.INVALID_KEY_ERROR))
            key = "old"
            refresh()
            answerAll()
            refresh()
            test.advanceUntilIdle()
            changeAemetKey("new")
            test.advanceUntilIdle()
            assertEquals(setOf(AEMET), requests.last().models)
            requests[1].response.complete(ok(ECMWF) + refused)
            requests[2].response.complete(refused)
            answerAll()
            assertEquals(3, requests.size)
            assertEquals(AemetClient.INVALID_KEY_ERROR, memory.forecastsFor(madrid.id).getValue(AEMET).error)
            assertEquals(listOf(ECMWF), state.value.comparisonData!!.models)
        }

    @Test
    fun `a new key that got no answer is asked again with the next city, however recent its cache`() = rigTest(ECMWF, AEMET) { test ->
        key = "old"
        refresh()
        answerAll()
        changeAemetKey("new")
        test.advanceUntilIdle()
        requests.last().response.complete(failed(AEMET))
        test.advanceUntilIdle()
        open(Needs.NOTHING)
        test.advanceUntilIdle()
        assertEquals(3, requests.size)
        assertEquals(setOf(AEMET), requests.last().models)
        answerAll()
        open(Needs.NOTHING)
        test.advanceUntilIdle()
        assertEquals(3, requests.size) // the new key was answered
        assertFalse(state.value.isRefreshing)
    }

    @Test
    fun `a late answer to the old key does not undo the answer to the new one`() = rigTest(ECMWF, AEMET) { test ->
        val refused = mapOf(AEMET to ModelForecast(AEMET, now, emptyList(), error = AemetClient.INVALID_KEY_ERROR))
        key = "old"
        refresh()
        test.advanceUntilIdle()
        changeAemetKey("wrong")
        test.advanceUntilIdle()
        requests[1].response.complete(refused)
        test.advanceUntilIdle()
        requests[0].response.complete(ok(ECMWF, AEMET))
        answerAll()
        assertEquals(listOf(ECMWF), state.value.comparisonData!!.models)
        assertEquals(2, requests.size) // the refused key is not tried again
    }

    @Test
    fun `the indicator stays on until both fetches end`() = rigTest(ECMWF, GFS) { test ->
        refresh()
        enable(GEM)
        requests[1].response.complete(ok(GEM))
        test.advanceUntilIdle()
        assertTrue(state.value.isRefreshing)
        requests[0].response.complete(ok(ECMWF, GFS))
        answerAll()
        assertFalse(state.value.isRefreshing)
    }

    @Test
    fun `the indicator clears when a refresh fails while waiting for the other fetch to be merged`() =
        rigTest(ECMWF, GFS) { test ->
            refresh()
            enable(GEM)
            requests[1].response.complete(ok(GEM)) // now saving
            requests[0].response.complete(failed(ECMWF, GFS)) // waits for the merge above, then ends at once
            test.advanceUntilIdle()
            assertFalse(state.value.isRefreshing)
            assertEquals("Couldn't refresh", state.value.errorMessage)
        }

    @Test
    fun `an older city's fetch does not touch the indicator of the next one`() = rigTest(ECMWF) { test ->
        refresh()
        generation = guard.advance("lisbon")
        state.update { it.copy(isRefreshing = true) }
        fetcher.cancel()
        test.advanceUntilIdle()
        assertTrue(state.value.isRefreshing)
    }

    @Test
    fun `an AEMET key removed during the request drops its answer`() = rigTest(ECMWF, AEMET) { test ->
        key = "key"
        refresh()
        removeAemetKey()
        test.advanceUntilIdle()
        requests[0].response.complete(ok(ECMWF, AEMET))
        answerAll()
        assertEquals(setOf(ECMWF), memory.forecastsFor(madrid.id).keys)
        assertEquals(listOf(ECMWF), disk().forecasts.map { it.model })
    }

    @Test
    fun `an AEMET key removed while its forecast is being merged takes it out again`() = rigTest(ECMWF, AEMET) {
        key = "key"
        whileComputing = {
            whileComputing = {}
            removeAemetKey()
        }
        refresh()
        answerAll()
        assertEquals(setOf(ECMWF), memory.forecastsFor(madrid.id).keys)
        assertEquals(listOf(ECMWF), disk().forecasts.map { it.model })
        assertEquals(1, recomputed)
    }

    @Test
    fun `fetching one model keeps the time of the last refresh`() = rigTest(ECMWF, GFS) {
        val old = now - 3 * HOUR
        memory.setCitySnapshot(madrid.id, ok(ECMWF, GFS, at = old), emptyMap(), AccuracyHistoryFile(cityId = madrid.id), null, old)
        // Twice, so that the first one does not count as a refresh for the second.
        for (model in listOf(GEM, WeatherModel.ICON)) {
            enable(model)
            answerAll()
            assertTrue(model in state.value.comparisonData!!.models)
            assertEquals(old, state.value.comparisonData!!.lastUpdatedMillis)
            assertEquals(old, disk().fetchedAtMillis)
        }
        assertTrue(ForegroundFreshness.evaluate(state.value, now + 60_000L).needsFetch)
        refresh()
        answerAll()
        assertTrue(state.value.comparisonData!!.lastUpdatedMillis >= now)
        assertFalse(ForegroundFreshness.evaluate(state.value, now + 60_000L).needsFetch)
    }

    @Test
    fun `one model fetched after a failed refresh leaves the offline notice`() = rigTest(ECMWF) {
        refresh()
        answerAll()
        assertNull(state.value.errorMessage)
        refresh()
        requests.last().response.complete(failed(ECMWF))
        enable(GEM)
        answerAll()
        assertEquals("Couldn't refresh", state.value.errorMessage)
        refresh()
        answerAll()
        assertNull(state.value.errorMessage)
    }

    @Test
    fun `a model turned off while the result is computed leads to a new computation`() = rigTest(ECMWF, GFS) {
        whileComputing = { state.update { it.copy(settings = it.settings.copy(enabledModels = setOf(ECMWF))) } }
        refresh()
        answerAll()
        assertEquals(1, recomputed)
        refresh()
        answerAll()
        assertEquals(1, recomputed)
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}
