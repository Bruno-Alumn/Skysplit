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

import breezyweather.domain.location.model.Location
import breezyweather.domain.weather.model.Base
import breezyweather.domain.weather.model.Current
import breezyweather.domain.weather.model.Hourly
import breezyweather.domain.weather.model.Temperature
import breezyweather.domain.weather.model.Weather
import breezyweather.domain.weather.model.Wind
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.breezyweather.domain.compare.AccuracyBucket
import org.breezyweather.domain.compare.AccuracyEngine
import org.breezyweather.domain.compare.AccuracyHistory
import org.breezyweather.domain.compare.AccuracyMetric
import org.breezyweather.domain.compare.AccuracyTendency
import org.breezyweather.domain.compare.ForecastSnapshot
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.HourlyObservation
import org.breezyweather.sources.compare.AccuracyRepository
import org.breezyweather.sources.compare.AccuracyStore
import org.breezyweather.sources.compare.CompareCoordinates
import org.breezyweather.unit.speed.Speed.Companion.metersPerSecond
import org.breezyweather.unit.temperature.Temperature.Companion.celsius
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
class AccuracyRepositoryTest {

    @TempDir
    lateinit var directory: File

    private val paris = CompareCoordinates(48.8566, 2.3522)
    private var now = START
    private val fetchedHours = mutableListOf<Int>()
    private var isOffline = false

    private fun createStore() = AccuracyStore(directory) { now }

    private fun TestScope.createRepository() = AccuracyRepository(
        fetcher = { _, _, pastHours ->
            fetchedHours.add(pastHours)
            if (isOffline) throw IOException()
            List(pastHours + 1) {
                HourlyObservation(
                    time = now / HOUR_IN_MILLIS * HOUR_IN_MILLIS - it * HOUR_IN_MILLIS,
                    temperature = 20.0,
                    windSpeed = 2.0,
                    precipitation = 0.0
                )
            }
        },
        store = createStore(),
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        clock = { now }
    )

    private fun forecast(modelId: String, temperature: Double) =
        hourly(modelId, 72, start = now) { fairPoint(temperature = temperature) }

    @Test
    fun `learns, then ranks models`() = runTest {
        val repository = createRepository()
        repository.getReport(paris).value.shouldBeNull()

        // Every 6 hours for 2 days
        repeat(8) {
            repository.record(paris, listOf(forecast("good", 20.5), forecast("bad", 24.0)))
            now += 6 * HOUR_IN_MILLIS
            repository.verify(paris)
        }

        val report = repository.getReport(paris).value.shouldNotBeNull()
        report.models.map { it.modelId to it.rank } shouldContainExactly listOf("good" to 1, "bad" to 2)
        report.models.map { it.temperatureError } shouldContainExactly listOf(0.5, 4.0)
        report.models.map { it.rainHitRate } shouldContainExactly listOf(100.0, 100.0)
        report.bestModelId shouldBe "good"
        // Nothing tells them apart when it comes to rain and wind
        report.bestModelIdOf(AccuracyMetric.TEMPERATURE) shouldBe "good"
        report.rankingOf(AccuracyMetric.RAIN).map { it.score } shouldContainExactly listOf(100.0, 100.0)
        report.leaderOf(AccuracyMetric.TEMPERATURE)?.modelId shouldBe "good"
        report.leaderOf(AccuracyMetric.RAIN).shouldBeNull()
    }

    @Test
    fun `tells how each model is wrong, even after a restart`() = runTest {
        val repository = createRepository()
        // Every 6 hours for 2 days, whereas it’s always 20 °C
        repeat(8) {
            repository.record(paris, listOf(forecast("warm", 21.5), forecast("cool", 19.0), forecast("right", 20.0)))
            now += 6 * HOUR_IN_MILLIS
            repository.verify(paris)
        }

        val report = repository.getReport(paris).value.shouldNotBeNull()
        report.rankingOf(AccuracyMetric.TEMPERATURE).map { it.modelId to it.rank } shouldContainExactly
            listOf("right" to 1, "cool" to 2, "warm" to 3)
        report.models.associate { it.modelId to it.tendenciesOf(AccuracyMetric.OVERALL) } shouldBe mapOf(
            "right" to emptyList(),
            "cool" to listOf(AccuracyTendency(AccuracyMetric.TEMPERATURE, isOver = false, value = -1.0)),
            "warm" to listOf(AccuracyTendency(AccuracyMetric.TEMPERATURE, isOver = true, value = 1.5))
        )
        // The last forecasts are still waiting for the hour they are about
        report.models.forEach { model ->
            model.leads.map { it.leadHours to it.sampleCount } shouldContainExactly listOf(6 to 7, 12 to 6, 24 to 4)
        }
        report.leaderOf(AccuracyMetric.TEMPERATURE)?.runnerUpId shouldBe "cool"

        val restarted = createRepository()
        restarted.verify(paris)
        restarted.getReport(paris).value shouldBe report
    }

    @Test
    fun `everything is still there after a restart`() = runTest {
        createRepository().record(paris, listOf(forecast("a", 21.0)))

        now += 7 * HOUR_IN_MILLIS
        val repository = createRepository()
        repository.verify(paris)
        repository.getReport(paris).value.shouldNotBeNull().let {
            it.models.single().sampleCount shouldBe 1
            it.pendingCount shouldBe 2
        }
        createStore().read(paris).buckets.single().temperatureErrorSum shouldBe 1.0
    }

    @Test
    fun `nothing is fetched when there is nothing to verify`() = runTest {
        val repository = createRepository()
        repository.verify(paris)
        repository.record(paris, listOf(forecast("a", 21.0)))
        now += 6 * HOUR_IN_MILLIS
        repository.verify(paris)
        fetchedHours.shouldBeEmpty()

        now += HOUR_IN_MILLIS
        repository.verify(paris)
        repository.verify(paris)
        fetchedHours shouldContainExactly listOf(2)
    }

    @Test
    fun `tries again later when offline`() = runTest {
        val repository = createRepository()
        repository.record(paris, listOf(forecast("a", 21.0)))
        now += 7 * HOUR_IN_MILLIS
        isOffline = true
        repository.verify(paris)
        repository.getReport(paris).value.shouldNotBeNull().pendingCount shouldBe 3

        isOffline = false
        // Not immediately
        repository.verify(paris)
        fetchedHours.size shouldBe 1
        now += AccuracyRepository.FETCH_INTERVAL
        repository.verify(paris)
        repository.getReport(paris).value.shouldNotBeNull().checkCount shouldBe 1
    }

    /**
     * @param measuredAt when the source of current weather was updated for the last time
     */
    private fun location(
        measuredAt: Long,
        temperature: Double = 15.0,
        windSpeed: Double = 3.0,
        forecastSource: String = "accu",
    ) = Location(
        latitude = paris.latitude,
        longitude = paris.longitude,
        forecastSource = forecastSource,
        currentSource = "knmi",
        weather = Weather(
            base = Base(refreshTime = Date(now), forecastUpdateTime = Date(now), currentUpdateTime = Date(measuredAt)),
            current = Current(
                temperature = Temperature(temperature = temperature.celsius),
                wind = Wind(speed = windSpeed.metersPerSecond)
            ),
            hourlyForecast = List(48) {
                Hourly(
                    date = Date(START + it * HOUR_IN_MILLIS),
                    temperature = Temperature(temperature = 12.0.celsius),
                    wind = Wind(speed = 5.0.metersPerSecond)
                )
            }
        )
    )

    @Test
    fun `only what was really measured is used`() = runTest {
        val repository = createRepository()
        fun measurements() = createStore().read(paris).measurements

        repository.record(location(measuredAt = now + 1000L))
        measurements() shouldContainExactly listOf(HourlyObservation(START, 15.0, 3.0))

        // The source has no wind, so it comes from the forecast
        now += HOUR_IN_MILLIS
        repository.record(location(measuredAt = now + 1000L, windSpeed = 5.0))
        measurements().last() shouldBe HourlyObservation(now, 15.0, null)

        // It failed, so everything comes from the forecast, or from the last time
        val before = measurements()
        now += HOUR_IN_MILLIS / 4
        repository.record(location(measuredAt = now - HOUR_IN_MILLIS / 4, temperature = 18.0))
        measurements() shouldBe before
    }

    @Test
    fun `the main source is recorded, unless it’s the reference`() = runTest {
        val repository = createRepository()
        repository.record(location(measuredAt = now, forecastSource = "openmeteo"))
        createStore().read(paris).pending.shouldBeEmpty()

        repository.record(location(measuredAt = now))
        createStore().read(paris).pending.map { it.modelId }.distinct() shouldBe listOf("primary:accu")
    }

    @Test
    fun `history is shared in the whole city`() {
        AccuracyStore.keyOf(paris) shouldBe "48.9_2.4"
        AccuracyStore.keyOf(CompareCoordinates(48.88, 2.36)) shouldBe "48.9_2.4"
        AccuracyStore.keyOf(CompareCoordinates(-0.01, 0.01)) shouldBe "0.0_0.0"
    }

    @Test
    fun `store keeps everything, and ignores corrupted files`() {
        val history = AccuracyHistory(
            pending = listOf(ForecastSnapshot("a", 6, START, 12.5, null, 0.2)),
            measurements = listOf(HourlyObservation(START, 12.0)),
            buckets = listOf(
                AccuracyBucket("a", 20_000, 3, 3, 1.5, 2, 0.4, 3, 2),
                AccuracyBucket(
                    modelId = "a",
                    day = 20_000,
                    sampleCount = 2,
                    temperatureCount = 2,
                    temperatureErrorSum = 1.5,
                    windCount = 2,
                    windErrorSum = 0.8,
                    rainCount = 2,
                    rainHits = 1,
                    relativeCount = 2,
                    relativeScoreSum = -3.5,
                    leadHours = 24,
                    temperatureBiasSum = -1.5,
                    windBiasSum = 0.2,
                    rainFalseAlarms = 1,
                    temperatureRelativeCount = 2,
                    temperatureRelativeSum = -4.0,
                    rainRelativeCount = 1,
                    rainRelativeSum = 50.0,
                    windRelativeCount = 2,
                    windRelativeSum = 0.25
                )
            )
        )
        val store = createStore()
        store.read(paris) shouldBe AccuracyHistory()
        store.write(paris, history)
        store.read(paris) shouldBe history
        directory.list()!!.toList() shouldBe listOf("48.9_2.4.json")

        File(directory, "48.9_2.4.json").writeText("{\"pending\":[{")
        store.read(paris) shouldBe AccuracyHistory()
    }

    @Test
    fun `store still reads what was written before leads were kept apart`() {
        File(directory, "48.9_2.4.json").writeText(
            """{"pending":[{"m":"a","l":6,"t":1781740800000,"c":12.5}],"buckets":[""" +
                """{"m":"a","d":20622,"n":6,"cn":6,"ce":3.0,"rn":6,"rh":5,"vn":6,"vs":7.5},""" +
                """{"m":"b","d":20622,"n":6,"cn":6,"ce":9.0,"rn":6,"rh":6,"vn":6,"vs":-7.5}]}"""
        )
        val history = createStore().read(paris)

        history.pending.single() shouldBe ForecastSnapshot("a", 6, 1781740800000, 12.5)
        history.buckets.first() shouldBe AccuracyBucket(
            modelId = "a",
            day = 20622,
            sampleCount = 6,
            temperatureCount = 6,
            temperatureErrorSum = 3.0,
            rainCount = 6,
            rainHits = 5,
            relativeCount = 6,
            relativeScoreSum = 7.5
        )
        history.buckets.map { it.leadHours } shouldBe listOf(0, 0)
        AccuracyEngine.getReport(history).let { report ->
            report.models.map { it.modelId to it.rank } shouldBe listOf("a" to 1, "b" to 2)
            report.bestModelIdOf(AccuracyMetric.TEMPERATURE) shouldBe "a"
            report.bestModelIdOf(AccuracyMetric.RAIN) shouldBe "b"
            report.models.forEach {
                it.leads.shouldBeEmpty()
                it.tendencies.shouldBeEmpty()
            }
        }
    }

    @Test
    fun `store forgets places after 30 days`() {
        val store = createStore()
        store.write(paris, AccuracyHistory())
        val file = directory.listFiles()!!.single()
        now = file.lastModified() + AccuracyEngine.WINDOW_IN_DAYS * 86_400_000L
        store.prune()
        file.exists() shouldBe true
        now += 1
        store.prune()
        file.exists() shouldBe false
    }

    @Test
    fun `ranks don’t depend on models that are not available`() {
        val report = AccuracyEngine.getReport(
            AccuracyHistory(
                buckets = listOf("old" to 0.0, "a" to 6.0, "b" to 12.0).map { (id, sum) ->
                    AccuracyBucket(id, START / 86_400_000L, 6, 6, sum)
                }
            )
        )
        report.bestModelId shouldBe "old"
        report.filter(listOf("a", "b")).let {
            it.bestModelId shouldBe "a"
            it.models.map { model -> model.rank } shouldBe listOf(1, 2)
        }
    }
}
