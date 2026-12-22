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
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.breezyweather.domain.compare.AccuracyBucket
import org.breezyweather.domain.compare.AccuracyEngine
import org.breezyweather.domain.compare.AccuracyHistory
import org.breezyweather.domain.compare.AccuracyLeader
import org.breezyweather.domain.compare.AccuracyMetric
import org.breezyweather.domain.compare.AccuracyReport
import org.breezyweather.domain.compare.AccuracyTendency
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
        // Nor is it for a single criterion
        report.rankingOf(AccuracyMetric.TEMPERATURE).map { it.modelId } shouldBe listOf("good", "new", "bad")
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

    /**
     * What a model says, depending on the number of hours ahead
     */
    private fun steady(
        temperature: Double = 20.0,
        windSpeed: Double = 2.0,
        precipitation: Double = 0.0,
    ): (Int) -> ForecastPoint = { fairPoint(temperature, precipitation, windSpeed) }

    /**
     * Models are captured at the beginning of the day, and verified once the 3 leads are over: 3 checks for each of them
     *
     * @param actual weather of the whole day
     */
    private fun AccuracyHistory.afterDay(
        day: Int,
        vararg models: Pair<String, (Int) -> ForecastPoint>,
        actual: ForecastPoint = fairPoint(),
    ): AccuracyHistory {
        val time = START + day * 86_400_000L
        val captured = AccuracyEngine.capture(
            this,
            models.map { (id, point) -> hourly(id, 72, start = time, point = point) },
            time
        )
        val observations = List(26) {
            HourlyObservation(time + it * HOUR_IN_MILLIS, actual.temperature, actual.windSpeed, actual.precipitation)
        }
        return AccuracyEngine.verify(captured, observations, time + 25 * HOUR_IN_MILLIS)
    }

    private fun reportAfter(days: Int, vararg models: Pair<String, (Int) -> ForecastPoint>): AccuracyReport {
        var history = AccuracyHistory()
        repeat(days) { history = history.afterDay(it, *models) }
        return AccuracyEngine.getReport(history)
    }

    private fun AccuracyReport.model(modelId: String) = models.first { it.modelId == modelId }

    @Test
    fun `each criterion has its own ranking`() {
        var history = AccuracyHistory()
        repeat(4) { day ->
            history = history.afterDay(
                day,
                // Always sees rain that doesn’t come
                "thermo" to steady(temperature = 20.5, windSpeed = 5.0, precipitation = 1.0),
                "rainy" to steady(temperature = 22.0, windSpeed = 4.0),
                "windy" to steady(temperature = 23.0, windSpeed = 2.2, precipitation = if (day == 0) 1.0 else 0.0)
            )
        }
        val report = AccuracyEngine.getReport(history)

        report.rankingOf(AccuracyMetric.TEMPERATURE).map { it.modelId to it.rank } shouldBe
            listOf("thermo" to 1, "rainy" to 2, "windy" to 3)
        report.rankingOf(AccuracyMetric.RAIN).map { it.modelId to it.rank } shouldBe
            listOf("rainy" to 1, "windy" to 2, "thermo" to 3)
        report.rankingOf(AccuracyMetric.WIND).map { it.modelId to it.rank } shouldBe
            listOf("windy" to 1, "rainy" to 2, "thermo" to 3)
        // Half for temperature, 30% for rain, 20% for wind
        report.rankingOf(AccuracyMetric.OVERALL).map { it.modelId to it.rank } shouldBe
            listOf("rainy" to 1, "windy" to 2, "thermo" to 3)

        report.bestModelIdOf(AccuracyMetric.TEMPERATURE) shouldBe "thermo"
        report.bestModelIdOf(AccuracyMetric.RAIN) shouldBe "rainy"
        report.bestModelIdOf(AccuracyMetric.WIND) shouldBe "windy"
        report.bestModelId shouldBe "rainy"

        // What is displayed for each of them
        report.model("thermo").valueOf(AccuracyMetric.TEMPERATURE)!! shouldBe (0.5 plusOrMinus 1e-9)
        report.model("rainy").valueOf(AccuracyMetric.RAIN) shouldBe 100.0
        report.model("windy").valueOf(AccuracyMetric.RAIN) shouldBe 75.0
        report.model("windy").valueOf(AccuracyMetric.WIND)!! shouldBe (0.2 plusOrMinus 1e-9)
        report.models.forEach { it.countOf(AccuracyMetric.RAIN) shouldBe 12 }
    }

    @Test
    fun `scores of criteria are those of average errors when all models are verified for the same hours`() {
        val report = reportAfter(
            2,
            "a" to steady(temperature = 21.0, windSpeed = 2.5, precipitation = 1.0),
            "b" to steady(temperature = 17.0, windSpeed = 9.0)
        )
        report.model("a").let {
            it.scoreOf(AccuracyMetric.TEMPERATURE)!! shouldBe (80.0 plusOrMinus 1e-9)
            it.scoreOf(AccuracyMetric.WIND)!! shouldBe (90.0 plusOrMinus 1e-9)
            it.scoreOf(AccuracyMetric.RAIN)!! shouldBe (0.0 plusOrMinus 1e-9)
            it.scoreOf(AccuracyMetric.OVERALL) shouldBe it.score
        }
        report.model("b").let {
            it.scoreOf(AccuracyMetric.TEMPERATURE)!! shouldBe (40.0 plusOrMinus 1e-9)
            // An error of 7 m/s is not worse than one of 5 m/s
            it.scoreOf(AccuracyMetric.WIND)!! shouldBe (0.0 plusOrMinus 1e-9)
            it.scoreOf(AccuracyMetric.RAIN)!! shouldBe (100.0 plusOrMinus 1e-9)
        }
    }

    @Test
    fun `a criterion is only ranked once it was verified enough`() {
        // Rain is not known yet, and nothing says how much wind there was
        fun verify(history: AccuracyHistory, day: Int): AccuracyHistory {
            val time = START + day * 86_400_000L
            val forecasts = listOf("a" to 21.0, "b" to 22.0).map { (id, temperature) ->
                hourly(id, 72, start = time) { fairPoint(temperature = temperature) }
            }
            return AccuracyEngine.verify(
                AccuracyEngine.capture(history, forecasts, time),
                List(26) { HourlyObservation(time + it * HOUR_IN_MILLIS, temperature = 20.0) },
                time + 61 * HOUR_IN_MILLIS
            )
        }
        val report = AccuracyEngine.getReport(verify(verify(AccuracyHistory(), 0), 1))

        report.isLearning shouldBe false
        report.isLearning(AccuracyMetric.TEMPERATURE) shouldBe false
        report.checkCountOf(AccuracyMetric.TEMPERATURE) shouldBe 6
        report.isLearning(AccuracyMetric.RAIN) shouldBe true
        report.checkCountOf(AccuracyMetric.RAIN) shouldBe 0
        report.bestModelIdOf(AccuracyMetric.RAIN).shouldBeNull()
        report.rankingOf(AccuracyMetric.WIND).map { Triple(it.modelId, it.rank, it.score) } shouldBe
            listOf(Triple("a", null, null), Triple("b", null, null))
        report.leaderOf(AccuracyMetric.RAIN).shouldBeNull()
    }

    @Test
    fun `a model that is always too warm or too cold has a bias`() {
        val models = arrayOf(
            "warm" to steady(temperature = 21.2),
            "cool" to steady(temperature = 19.1),
            "slight" to steady(temperature = 20.4),
            "half" to steady(temperature = 20.5)
        )
        val report = reportAfter(3, *models)

        report.model("warm").let {
            it.temperatureBias!! shouldBe (1.2 plusOrMinus 1e-9)
            val tendency = it.tendenciesOf(AccuracyMetric.TEMPERATURE).single()
            tendency.isOver shouldBe true
            tendency.value shouldBe (1.2 plusOrMinus 1e-9)
            // Nothing else to say about it
            it.tendenciesOf(AccuracyMetric.OVERALL) shouldBe listOf(tendency)
            it.tendenciesOf(AccuracyMetric.RAIN).shouldBeEmpty()
        }
        report.model("cool").let {
            it.temperatureBias!! shouldBe (-0.9 plusOrMinus 1e-9)
            val tendency = it.tendenciesOf(AccuracyMetric.TEMPERATURE).single()
            tendency.isOver shouldBe false
            tendency.value shouldBe (-0.9 plusOrMinus 1e-9)
        }
        // Less than half a degree is not worth telling, half a degree is
        report.model("slight").let {
            it.temperatureBias!! shouldBe (0.4 plusOrMinus 1e-9)
            it.tendencies.shouldBeEmpty()
        }
        report.model("half").tendencies shouldBe listOf(AccuracyTendency(AccuracyMetric.TEMPERATURE, true, 0.5))

        // 6 checks are enough to be ranked, not to tell that it’s more than bad luck
        reportAfter(2, *models).models.forEach {
            it.sampleCount shouldBe 6
            it.rank.shouldNotBeNull()
            it.tendencies.shouldBeEmpty()
        }
    }

    @Test
    fun `a model that is as often too warm as too cold has no bias, whatever its error is`() {
        var history = AccuracyHistory()
        repeat(4) { day ->
            history = history.afterDay(
                day,
                "erratic" to steady(temperature = if (day % 2 == 0) 23.0 else 17.0),
                "warm" to steady(temperature = 21.0)
            )
        }
        val report = AccuracyEngine.getReport(history)

        report.model("erratic").let {
            it.temperatureError!! shouldBe (3.0 plusOrMinus 1e-9)
            it.temperatureBias!! shouldBe (0.0 plusOrMinus 1e-9)
            it.tendencies.shouldBeEmpty()
        }
        // The one with a bias is still the most accurate
        report.bestModelIdOf(AccuracyMetric.TEMPERATURE) shouldBe "warm"
        report.model("warm").tendencies.single().isOver shouldBe true
    }

    @Test
    fun `wind and rain have their own bias`() {
        var history = AccuracyHistory()
        repeat(4) { day ->
            history = history.afterDay(
                day,
                "wolf" to steady(precipitation = 1.0, windSpeed = 3.5),
                "blind" to steady(precipitation = 0.0, windSpeed = 1.0),
                "fair" to steady(precipitation = if (day < 2) 0.0 else 2.0, windSpeed = 2.5),
                // Wrong both ways
                "coin" to steady(precipitation = if (day % 2 == 0) 0.0 else 2.0),
                // It rains during the last two days
                actual = fairPoint(precipitation = if (day < 2) 0.0 else 2.0)
            )
        }
        val report = AccuracyEngine.getReport(history)

        // Rain that didn’t come is all it got wrong
        report.model("wolf").let {
            it.rainHitRate shouldBe 50.0
            it.tendenciesOf(AccuracyMetric.RAIN) shouldBe listOf(AccuracyTendency(AccuracyMetric.RAIN, true, 100.0))
            it.windBias!! shouldBe (1.5 plusOrMinus 1e-9)
            it.tendenciesOf(AccuracyMetric.WIND).single().let { wind ->
                wind.isOver shouldBe true
                wind.value shouldBe (1.5 plusOrMinus 1e-9)
            }
            it.tendenciesOf(AccuracyMetric.OVERALL).map { tendency -> tendency.metric } shouldBe
                listOf(AccuracyMetric.RAIN, AccuracyMetric.WIND)
        }
        // Rain it didn’t see
        report.model("blind").let {
            it.rainHitRate shouldBe 50.0
            it.tendenciesOf(AccuracyMetric.RAIN) shouldBe listOf(AccuracyTendency(AccuracyMetric.RAIN, false, 0.0))
            it.tendenciesOf(AccuracyMetric.WIND).single().isOver shouldBe false
        }
        report.model("fair").let {
            it.rainHitRate shouldBe 100.0
            // Half a meter per second is nothing
            it.windBias!! shouldBe (0.5 plusOrMinus 1e-9)
            it.tendencies.shouldBeEmpty()
        }
        report.model("coin").let {
            it.rainHitRate shouldBe 50.0
            it.tendencies.shouldBeEmpty()
        }
    }

    @Test
    fun `accuracy is known for each lead`() {
        val report = reportAfter(
            4,
            // The further it looks, the more it’s wrong
            "drifting" to { hour: Int -> fairPoint(temperature = 20.0 + hour / 12.0) },
            "steady" to steady(temperature = 21.0)
        )

        report.model("drifting").let {
            it.leads.map { lead -> lead.leadHours to lead.sampleCount } shouldBe listOf(6 to 4, 12 to 4, 24 to 4)
            it.leads.map { lead -> lead.temperatureError } shouldBe listOf(0.5, 1.0, 2.0)
            it.leadOf(6)!!.valueOf(AccuracyMetric.TEMPERATURE) shouldBe 0.5
            it.leadOf(24)!!.countOf(AccuracyMetric.RAIN) shouldBe 4
            it.leadOf(24)!!.rainHitRate shouldBe 100.0
            it.leadOf(6)!!.score!! shouldBe (95.0 plusOrMinus 1e-9)
            it.leadOf(24)!!.score!! shouldBe (80.0 plusOrMinus 1e-9)
            it.leadOf(48).shouldBeNull()
            // All leads together
            it.temperatureError!! shouldBe (3.5 / 3 plusOrMinus 1e-9)
        }
        report.model("steady").leads.forEach { it.score!! shouldBe (90.0 plusOrMinus 1e-9) }
        // Better for the next hours, worse for tomorrow
        report.bestModelId shouldBe "steady"
    }

    @Test
    fun `what was verified before leads were kept apart still counts`() {
        var history = AccuracyHistory(buckets = listOf(bucket("a", 10, 3.0), bucket("b", 10, 1.0)))
        AccuracyEngine.getReport(history).let { report ->
            report.model("a").leads.shouldBeEmpty()
            report.model("a").temperatureBias.shouldBeNull()
            report.model("a").tendencies.shouldBeEmpty()
            report.rankingOf(AccuracyMetric.TEMPERATURE).map { it.modelId to it.rank } shouldBe
                listOf("b" to 1, "a" to 2)
            report.isLearning(AccuracyMetric.RAIN) shouldBe true
        }

        repeat(3) { history = history.afterDay(it, "a" to steady(temperature = 21.0), "b" to steady(18.0)) }
        val report = AccuracyEngine.getReport(history)
        report.model("a").let {
            it.sampleCount shouldBe 19
            it.temperatureError!! shouldBe (39.0 / 19 plusOrMinus 1e-9)
            // Only known for the last ones
            it.temperatureBias!! shouldBe (1.0 plusOrMinus 1e-9)
            it.tendencies.single().isOver shouldBe true
            it.leads.sumOf { lead -> lead.sampleCount } shouldBe 9
        }
        report.model("b").tendencies.single().value shouldBe (-2.0 plusOrMinus 1e-9)
        history.buckets.map { it.leadHours }.distinct() shouldBe listOf(0, 6, 12, 24)
    }

    @Test
    fun `a model leads when it’s clearly ahead, with enough checks`() {
        fun leaderOf(vararg buckets: AccuracyBucket) = AccuracyEngine
            .getReport(AccuracyHistory(buckets = buckets.toList()))
            .leaderOf(AccuracyMetric.OVERALL)

        leaderOf(bucket("a", 12, 0.5), bucket("b", 12, 1.0)).shouldNotBeNull().let {
            it.modelId shouldBe "a"
            it.runnerUpId shouldBe "b"
            it.margin shouldBe (10.0 plusOrMinus 1e-9)
        }
        // 5 points are enough, which is a quarter of a degree
        leaderOf(bucket("a", 12, 0.5), bucket("b", 12, 0.75), bucket("c", 12, 4.0))?.runnerUpId shouldBe "b"
        leaderOf(bucket("a", 12, 0.5), bucket("b", 12, 0.7)).shouldBeNull()
        // It could still be luck
        leaderOf(bucket("a", 11, 0.5), bucket("b", 30, 1.0)).shouldBeNull()
        // Nobody to be ahead of
        leaderOf(bucket("a", 12, 0.5), bucket("b", 5, 1.0)).shouldBeNull()
        leaderOf(bucket("a", 12, 0.5)).shouldBeNull()
        leaderOf().shouldBeNull()
    }

    @Test
    fun `each criterion has its own leader`() {
        val report = reportAfter(
            4,
            "thermo" to steady(temperature = 20.5, windSpeed = 4.0),
            "windy" to steady(temperature = 21.5, windSpeed = 2.5)
        )
        report.leaderOf(AccuracyMetric.TEMPERATURE).shouldNotBeNull().let {
            it.copy(margin = 0.0) shouldBe AccuracyLeader("thermo", "windy", 0.0)
            it.margin shouldBe (20.0 plusOrMinus 1e-9)
        }
        report.leaderOf(AccuracyMetric.WIND)?.modelId shouldBe "windy"
        // Both of them were always right
        report.leaderOf(AccuracyMetric.RAIN).shouldBeNull()
        // 10 points for temperature, and 6 the other way for wind
        report.leaderOf(AccuracyMetric.OVERALL).shouldBeNull()
        report.bestModelId shouldBe "thermo"
    }

    @Test
    fun `bars are relative to the best model`() {
        val report = AccuracyEngine.getReport(
            AccuracyHistory(buckets = listOf(bucket("a", 6, 1.0), bucket("b", 6, 3.0), bucket("c", 5, 0.0)))
        )
        report.rankingOf(AccuracyMetric.OVERALL).map { it.modelId to it.relativeScore } shouldBe
            listOf("a" to 1.0, "b" to 0.5, "c" to null)
        report.rankingOf(AccuracyMetric.TEMPERATURE).map { it.modelId to it.relativeScore } shouldBe
            listOf("a" to 1.0, "b" to 0.5, "c" to null)
        // Nothing to compare to
        AccuracyEngine.getReport(AccuracyHistory(buckets = listOf(bucket("a", 6, 9.0))))
            .rankingOf(AccuracyMetric.OVERALL).single().relativeScore shouldBe 1.0
    }

    @Test
    fun `ranks of criteria don’t depend on models that are not available`() {
        val report = reportAfter(
            2,
            "old" to steady(temperature = 20.0),
            "a" to steady(temperature = 21.0),
            "b" to steady(temperature = 22.0)
        ).filter(listOf("a", "b"))
        report.rankingOf(AccuracyMetric.TEMPERATURE).map { it.modelId to it.rank } shouldBe listOf("a" to 1, "b" to 2)
        report.bestModelIdOf(AccuracyMetric.TEMPERATURE) shouldBe "a"
        report.rankingOf(AccuracyMetric.TEMPERATURE).first().relativeScore shouldBe 1.0
    }

    @Test
    fun `tells when the first ranking is expected`() {
        val once = AccuracyEngine.capture(AccuracyHistory(), listOf(forecast("a"), forecast("b")), START)
        // 3 forecasts are waiting, and 6 are needed
        AccuracyEngine.getReport(once).rankingTime.shouldBeNull()

        val twice = AccuracyEngine.capture(
            once,
            listOf(forecast("a", fetchedAt = hour(1)), forecast("b", fetchedAt = hour(1))),
            hour(1)
        )
        // Once the hour starting at 25:00 is over
        AccuracyEngine.getReport(twice).rankingTime shouldBe hour(26)

        val started = AccuracyEngine.verify(twice, List(9) { observation(it) }, hour(9))
        AccuracyEngine.getReport(started).let {
            it.checkCount shouldBe 2
            it.rankingTime shouldBe hour(26)
        }

        val ranked = AccuracyEngine.verify(started, List(27) { observation(it) }, hour(26))
        AccuracyEngine.getReport(ranked).let {
            it.isLearning shouldBe false
            it.rankingTime.shouldBeNull()
        }
    }
}
