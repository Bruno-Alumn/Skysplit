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
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.breezyweather.domain.compare.AccuracyBucket
import org.breezyweather.domain.compare.AccuracyEngine
import org.breezyweather.domain.compare.AccuracyHistory
import org.breezyweather.domain.compare.ForecastPoint
import org.breezyweather.domain.compare.ForecastSnapshot
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.HourlyObservation
import org.breezyweather.domain.compare.ModelForecast
import org.junit.jupiter.api.Test

class AccuracyEngineTest {

    private fun hour(hour: Int) = START + hour * HOUR_IN_MILLIS
    private val today = START / 86_400_000L

    private fun forecast(modelId: String = "a", fetchedAt: Long = START) = hourly(modelId, 72) {
        fairPoint(temperature = it.toDouble(), windSpeed = it / 10.0, precipitation = if (it == 12) 1.0 else 0.0)
    }.copy(fetchedAt = fetchedAt)

    private fun observation(
        hour: Int,
        temperature: Double? = hour.toDouble(),
        windSpeed: Double? = hour / 10.0,
        precipitation: Double? = 0.0,
    ) = HourlyObservation(hour(hour), temperature, windSpeed, precipitation)

    @Test
    fun `captures the forecast for the next 6, 12 and 24 hours`() {
        val history = AccuracyEngine.capture(AccuracyHistory(), listOf(forecast()), START)

        history.pending.shouldContainExactly(
            ForecastSnapshot("a", 6, hour(6), 6.0, 0.6, 0.0),
            ForecastSnapshot("a", 12, hour(12), 12.0, 1.2, 1.0),
            ForecastSnapshot("a", 24, hour(24), 24.0, 2.4, 0.0)
        )
    }

    @Test
    fun `leads are counted from the closest hour, even if the forecast is a bit older`() {
        fun targetsAt(minutes: Int) = AccuracyEngine
            .capture(AccuracyHistory(), listOf(forecast()), START + minutes * 60_000L)
            .pending.map { it.targetTime }

        targetsAt(20) shouldBe listOf(hour(6), hour(12), hour(24))
        targetsAt(40) shouldBe listOf(hour(7), hour(13), hour(25))
        targetsAt(180) shouldBe listOf(hour(9), hour(15), hour(27))
    }

    @Test
    fun `the same forecast is only captured once, and the first one is kept`() {
        val first = AccuracyEngine.capture(AccuracyHistory(), listOf(forecast()), START)
        val second = AccuracyEngine.capture(
            first,
            listOf(hourly("a", 72) { fairPoint(temperature = -10.0) }, forecast("b")),
            START + 60_000L
        )

        second.pending shouldHaveSize 6
        second.pending.first { it.modelId == "a" }.temperature shouldBe 6.0
    }

    @Test
    fun `an outdated forecast is ignored`() {
        AccuracyEngine.capture(AccuracyHistory(), listOf(forecast()), hour(3) + 1).pending.shouldBeEmpty()
    }

    @Test
    fun `models that end too early are only captured for hours they have`() {
        val short = hourly("a", 10) { fairPoint() }
        AccuracyEngine.capture(AccuracyHistory(), listOf(short), START).pending.map { it.leadHours } shouldBe listOf(6)
    }

    @Test
    fun `steps of 3 hours are wet or dry like hourly ones`() {
        val coarse = ModelForecast(
            modelId = "a",
            fetchedAt = START,
            points = List(20) {
                ForecastPoint(hour(it * 3), temperature = 10.0, precipitation = 0.3, precipitationHours = 3)
            }
        )
        val history = AccuracyEngine.capture(AccuracyHistory(), listOf(coarse), START)
        history.pending.forEach { AccuracyEngine.isWet(it.precipitation!!) shouldBe true }
    }

    @Test
    fun `steps of 3 hours are verified with the rain of these 3 hours`() {
        val coarse = ModelForecast(
            modelId = "a",
            fetchedAt = START,
            points = List(20) {
                val amount = if (it == 2) 0.3 else 0.0
                ForecastPoint(hour(it * 3), temperature = 10.0, precipitation = amount, precipitationHours = 3)
            }
        )
        val history = AccuracyEngine.capture(AccuracyHistory(), listOf(coarse), hour(1)).let { history ->
            history.copy(pending = history.pending.filter { it.leadHours == 6 })
        }
        history.pending.single().let {
            it.targetTime shouldBe hour(7)
            it.rainStart shouldBe hour(6)
            it.rainHours shouldBe 3
        }
        // Not as long as the step is not over
        AccuracyEngine.getMatured(history, hour(9) - 1).shouldBeEmpty()
        AccuracyEngine.getMatured(history, hour(9)) shouldHaveSize 1
        // Nor if an hour is missing
        AccuracyEngine.verify(history, listOf(observation(6), observation(7)), hour(9)).pending shouldHaveSize 1

        fun rainHitRate(vararg amounts: Double) = AccuracyEngine.getReport(
            AccuracyEngine.verify(
                history,
                amounts.mapIndexed { i, it ->
                    observation(6 + i, precipitation = it)
                },
                hour(9)
            )
        ).models.single().rainHitRate
        // It fell during another hour than the one that was captured
        rainHitRate(0.0, 0.0, 0.3) shouldBe 100.0
        rainHitRate(0.1, 0.1, 0.1) shouldBe 100.0
        rainHitRate(0.0, 0.0, 0.1) shouldBe 0.0
    }

    @Test
    fun `hours for which there is only the main source are ignored`() {
        val main = AccuracyEngine.capture(AccuracyHistory(), listOf(forecast("primary:source")), START)
        AccuracyEngine.getMatured(main, hour(7)).shouldBeEmpty()
        AccuracyEngine.verify(main, listOf(observation(6)), hour(7)).buckets.shouldBeEmpty()
        AccuracyEngine.getReport(main).pendingCount shouldBe 0

        val both = AccuracyEngine.capture(main, listOf(forecast("a")), START)
        AccuracyEngine.verify(both, listOf(observation(6)), hour(7)).buckets.map { it.modelId } shouldBe
            listOf("primary:source", "a")
    }

    @Test
    fun `being verified on easier days is not an advantage`() {
        fun day(history: AccuracyHistory, day: Int, vararg errors: Pair<String, Double>): AccuracyHistory {
            val time = START + day * 86_400_000L
            val forecasts = errors.map { (id, error) ->
                hourly(id, 72, start = time) { ForecastPoint(time, temperature = 20.0 + error) }
            }
            val captured = AccuracyEngine.capture(history, forecasts, time)
            val observations = List(26) { HourlyObservation(time + it * HOUR_IN_MILLIS, 20.0) }
            return AccuracyEngine.verify(captured, observations, time + 25 * HOUR_IN_MILLIS)
        }
        var history = AccuracyHistory()
        // The weather is hard to predict, and “good” is always better than “bad”
        repeat(3) { history = day(history, it, "good" to 3.0, "bad" to 4.0) }
        // Then it’s easy, and “new” is the worst
        for (i in 3..5) history = day(history, i, "good" to 0.5, "bad" to 0.8, "new" to 1.0)

        val report = AccuracyEngine.getReport(history)
        // Its average error is the lowest one
        report.models.minBy { it.temperatureError!! }.modelId shouldBe "new"
        report.models.first { it.modelId == "new" }.sampleCount shouldBe 9
        report.bestModelId shouldBe "good"
    }

    @Test
    fun `score is the one of average errors when all models are verified for the same hours`() {
        val models = listOf(
            forecast("a"),
            hourly("b", 72) { fairPoint(temperature = it + 2.0, windSpeed = 1.0, precipitation = 1.0) }
        )
        val history = AccuracyEngine.verify(
            AccuracyEngine.capture(AccuracyHistory(), models, START),
            listOf(observation(6, temperature = 7.0), observation(12), observation(24)),
            hour(25)
        )
        AccuracyEngine.getReport(history).models shouldHaveSize 2
        AccuracyEngine.getReport(history).models.forEach {
            it.score shouldBe (
                AccuracyEngine.scoreOf(it.temperatureError, it.windError, it.rainHitRate)!! plusOrMinus 1e-9
                )
        }
    }

    @Test
    fun `nothing is verified before the hour is over`() {
        val history = AccuracyEngine.capture(AccuracyHistory(), listOf(forecast()), START)
        AccuracyEngine.getMatured(history, hour(7) - 1).shouldBeEmpty()
        AccuracyEngine.getMatured(history, hour(7)).map { it.targetTime } shouldBe listOf(hour(6))

        val tooEarly = AccuracyEngine.verify(history, listOf(observation(6)), hour(7) - 1)
        tooEarly.pending shouldHaveSize 3
        tooEarly.buckets.shouldBeEmpty()
    }

    @Test
    fun `matured forecasts are matched with the observation of the same hour`() {
        val captured = AccuracyEngine.capture(AccuracyHistory(), listOf(forecast()), START)
        val verified = AccuracyEngine.verify(
            captured,
            listOf(
                observation(5, temperature = 100.0),
                observation(6, temperature = 7.5, windSpeed = 0.1),
                observation(12, temperature = 11.5, windSpeed = 1.3, precipitation = 0.1)
            ),
            hour(13)
        )

        verified.pending.map { it.leadHours } shouldBe listOf(24)
        val model = AccuracyEngine.getReport(verified).models.single()
        model.sampleCount shouldBe 2
        model.temperatureError!! shouldBe (1.0 plusOrMinus 1e-9)
        model.windError!! shouldBe (0.3 plusOrMinus 1e-9)
        // Was right at 6:00, but forecast 1 mm at 12:00
        model.rainHitRate!! shouldBe (50.0 plusOrMinus 1e-9)
        model.rank.shouldBeNull()
    }

    @Test
    fun `verifying again doesn’t count twice`() {
        val captured = AccuracyEngine.capture(AccuracyHistory(), listOf(forecast()), START)
        val once = AccuracyEngine.verify(captured, listOf(observation(6)), hour(8))
        AccuracyEngine.verify(once, listOf(observation(6)), hour(8)) shouldBe once
    }

    @Test
    fun `forecasts wait for a missing observation, then are dropped`() {
        val captured = AccuracyEngine.capture(AccuracyHistory(), listOf(forecast()), START)
        AccuracyEngine.verify(captured, emptyList(), hour(48)).pending shouldHaveSize 3

        val dropped = AccuracyEngine.verify(captured, emptyList(), hour(24 + 73))
        dropped.pending.shouldBeEmpty()
        dropped.buckets.shouldBeEmpty()
    }

    @Test
    fun `measurements are preferred, but rain still has to be known`() {
        val captured = AccuracyEngine.capture(AccuracyHistory(), listOf(forecast()), START).let {
            it.copy(pending = it.pending.take(1))
        }
        val measured = AccuracyEngine.addMeasurement(captured, hour(6) + 5 * 60_000L, 8.0, null)
        AccuracyEngine.verify(measured, emptyList(), hour(8)).pending shouldHaveSize 1

        val verified = AccuracyEngine.verify(measured, listOf(observation(6)), hour(8))
        val model = AccuracyEngine.getReport(verified).models.single()
        model.temperatureError shouldBe 2.0
        model.windError shouldBe 0.0
        model.rainHitRate shouldBe 100.0

        // Better than nothing
        val partial = AccuracyEngine.verify(measured, emptyList(), hour(43))
        AccuracyEngine.getReport(partial).models.single().let {
            it.temperatureError shouldBe 2.0
            it.rainHitRate.shouldBeNull()
        }
    }

    @Test
    fun `measurements made in the middle of an hour are ignored`() {
        AccuracyEngine.addMeasurement(AccuracyHistory(), hour(6) + 30 * 60_000L, 8.0, 1.0) shouldBe AccuracyHistory()
        AccuracyEngine.addMeasurement(AccuracyHistory(), hour(6) - 10 * 60_000L, 8.0, 1.0)
            .measurements.single().time shouldBe hour(6)
    }

    @Test
    fun `rain is anything from 0,2 mm`() {
        AccuracyEngine.isWet(0.19) shouldBe false
        AccuracyEngine.isWet(0.2) shouldBe true
        AccuracyEngine.isWet(0.1 + 0.1) shouldBe true
    }

    @Test
    fun `score combines the three criteria`() {
        AccuracyEngine.scoreOf(0.0, 0.0, 100.0)!! shouldBe (100.0 plusOrMinus 1e-9)
        AccuracyEngine.scoreOf(12.0, 9.0, 0.0)!! shouldBe (0.0 plusOrMinus 1e-9)
        AccuracyEngine.scoreOf(1.0, 2.0, 90.0)!! shouldBe (0.5 * 80 + 0.2 * 60 + 0.3 * 90 plusOrMinus 1e-9)
        // Others keep their relative weights
        AccuracyEngine.scoreOf(1.0, 2.0, null)!! shouldBe ((0.5 * 80 + 0.2 * 60) / 0.7 plusOrMinus 1e-9)
        AccuracyEngine.scoreOf(null, null, null).shouldBeNull()
    }

    private fun bucket(modelId: String, samples: Int, error: Double, day: Long = today) = AccuracyBucket(
        modelId = modelId,
        day = day,
        sampleCount = samples,
        temperatureCount = samples,
        temperatureErrorSum = samples * error
    )

    @Test
    fun `models are ranked by score once there are enough samples`() {
        val report = AccuracyEngine.getReport(
            AccuracyHistory(
                buckets = listOf(
                    bucket("lucky", 5, 0.0),
                    bucket("worst", 8, 2.0),
                    // Spread over many days
                    bucket("best", 3, 0.5),
                    bucket("best", 3, 0.7, today - 1),
                    bucket("average", 6, 1.0)
                )
            )
        )

        report.models.map { it.modelId to it.rank } shouldBe
            listOf("best" to 1, "average" to 2, "worst" to 3, "lucky" to null)
        report.models.first().temperatureError!! shouldBe (0.6 plusOrMinus 1e-9)
        report.bestModelId shouldBe "best"
        report.isLearning shouldBe false
        report.checkCount shouldBe 8
    }

    @Test
    fun `there is no best model without another one`() {
        val report = AccuracyEngine.getReport(
            AccuracyHistory(buckets = listOf(bucket("a", 10, 0.5), bucket("b", 5, 0.5)))
        )
        report.bestModelId.shouldBeNull()
        report.isLearning shouldBe false
    }

    @Test
    fun `an empty history is learning`() {
        val report = AccuracyEngine.getReport(AccuracyHistory())
        report.isLearning shouldBe true
        report.checkCount shouldBe 0
        report.nextCheckTime.shouldBeNull()

        val captured = AccuracyEngine.capture(AccuracyHistory(), listOf(forecast()), START)
        AccuracyEngine.getReport(captured).let {
            it.pendingCount shouldBe 3
            it.nextCheckTime shouldBe hour(7)
        }
    }

    @Test
    fun `only the last 30 days are kept`() {
        val history = AccuracyHistory(
            buckets = listOf(0L, 29L, 30L, 100L).map { bucket("a", 1, 1.0, today - it) },
            measurements = listOf(-80, 0).map { observation(it) }
        )
        val pruned = AccuracyEngine.prune(history, START)
        pruned.buckets.map { today - it.day } shouldBe listOf(0L, 29L)
        pruned.measurements.map { it.time } shouldBe listOf(START)
    }
}
