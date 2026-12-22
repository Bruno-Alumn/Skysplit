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

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.breezyweather.domain.compare.ForecastAligner
import org.breezyweather.domain.compare.ForecastPoint
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.ModelComparison
import org.breezyweather.domain.compare.ModelForecast
import org.breezyweather.domain.compare.TimeGrid
import org.junit.jupiter.api.Test
import java.util.TimeZone

class ForecastAlignerTest {

    private fun forecast(vararg points: ForecastPoint) = ModelForecast("model", START, points.toList())
    private fun hour(hour: Int) = START + hour * HOUR_IN_MILLIS

    @Test
    fun `hourly points are used as is, whenever the model starts`() {
        val forecast = hourly("model", hours = 6, start = START - 2 * HOUR_IN_MILLIS) {
            ForecastPoint(0L, temperature = it.toDouble())
        }
        ForecastAligner.align(forecast, TimeGrid(START, 5)).map { it?.temperature } shouldContainExactly
            listOf(2.0, 3.0, 4.0, 5.0, null)
    }

    @Test
    fun `models with different steps are aligned on the same hours`() {
        val every3Hours = forecast(
            ForecastPoint(hour(0), temperature = 10.0, precipitation = 3.0, precipitationHours = 3),
            ForecastPoint(hour(3), temperature = 16.0, precipitation = 0.0, precipitationHours = 3),
            ForecastPoint(hour(6), temperature = 10.0)
        )
        val every6Hours = forecast(
            ForecastPoint(hour(0), temperature = 0.0, precipitation = 6.0, precipitationHours = 6),
            ForecastPoint(hour(6), temperature = 12.0)
        )
        val grid = TimeGrid(START, 7)
        val samples3 = ForecastAligner.align(every3Hours, grid)
        val samples6 = ForecastAligner.align(every6Hours, grid)
        samples3.map { it?.temperature } shouldContainExactly listOf(10.0, 12.0, 14.0, 16.0, 14.0, 12.0, 10.0)
        samples6.map { it?.temperature } shouldContainExactly listOf(0.0, 2.0, 4.0, 6.0, 8.0, 10.0, 12.0)
        // Totals are split instead of being interpolated
        samples3.map { it?.precipitation }.take(6) shouldContainExactly listOf(1.0, 1.0, 1.0, 0.0, 0.0, 0.0)
        samples6.map { it?.precipitation }.take(6) shouldContainExactly List(6) { 1.0 }
    }

    @Test
    fun `gaps that are too long are not filled, and nothing is made up after the end`() {
        val samples = ForecastAligner.align(
            forecast(
                ForecastPoint(hour(0), temperature = 10.0),
                ForecastPoint(hour(7), temperature = 17.0)
            ),
            TimeGrid(START, 9)
        )
        samples.map { it?.temperature } shouldContainExactly
            listOf(10.0, null, null, null, null, null, null, 17.0, null)
    }

    @Test
    fun `missing values are not replaced with zeros`() {
        val samples = ForecastAligner.align(
            forecast(
                ForecastPoint(hour(0), temperature = 10.0, precipitation = null, cloudCover = null),
                ForecastPoint(hour(1), temperature = null, windSpeed = 3.0)
            ),
            TimeGrid(START, 2)
        )
        samples[0].shouldNotBeNull().precipitation.shouldBeNull()
        samples[0].shouldNotBeNull().cloudCover.shouldBeNull()
        samples[1].shouldNotBeNull().temperature.shouldBeNull()
        samples[1].shouldNotBeNull().windSpeed shouldBe 3.0
    }

    @Test
    fun `wind direction takes the shortest way through north`() {
        val samples = ForecastAligner.align(
            forecast(
                ForecastPoint(hour(0), windSpeed = 5.0, windDirection = 350.0),
                ForecastPoint(hour(2), windSpeed = 5.0, windDirection = 10.0)
            ),
            TimeGrid(START, 3)
        )
        samples.map { it?.windDirection } shouldContainExactly listOf(350.0, 0.0, 10.0)
        ForecastAligner.averageDirection(listOf(350.0 to 5.0, 10.0 to 5.0)).shouldNotBeNull().let {
            minOf(it, 360 - it) shouldBe (0.0 plusOrMinus 1e-6)
        }
        // No dominant direction
        ForecastAligner.averageDirection(listOf(0.0 to 5.0, 180.0 to 5.0)).shouldBeNull()
    }

    @Test
    fun `time zones that are not aligned with UTC hours are supported`() {
        // 5:30 in India
        val india = TimeZone.getTimeZone("Asia/Kolkata")
        val forecast = forecast(
            ForecastPoint(START + HOUR_IN_MILLIS / 2, temperature = 10.0, precipitation = 1.0),
            ForecastPoint(START + 3 * HOUR_IN_MILLIS / 2, temperature = 12.0, precipitation = 2.0),
            ForecastPoint(START + 5 * HOUR_IN_MILLIS / 2, temperature = 14.0, precipitation = 0.0)
        )
        val samples = ForecastAligner.align(forecast, TimeGrid(START, 3))
        samples.map { it?.temperature } shouldContainExactly listOf(null, 11.0, 13.0)
        samples.map { it?.precipitation } shouldContainExactly listOf(0.5, 1.5, 1.0)

        val grid = TimeGrid.create(START + 1, india, daysAfterToday = 1)
        grid.start shouldBe START
        grid.toDays(india).size shouldBe 2
    }

    @Test
    fun `today changes at local midnight`() {
        val india = TimeZone.getTimeZone("Asia/Kolkata")
        val before = TimeGrid.create("2026-06-18T23:50:00+05:30".toMillis(), india, daysAfterToday = 1)
        before.toDays(india).map { it.lastIndex - it.firstIndex + 1 } shouldContainExactly listOf(1, 24)
        // Same UTC hour
        val after = TimeGrid.create("2026-06-19T00:10:00+05:30".toMillis(), india, daysAfterToday = 1)
        after.start shouldBe before.start
        after.toDays(india).map { it.lastIndex - it.firstIndex + 1 } shouldContainExactly listOf(25, 24)
    }

    @Test
    fun `3-hour blocks start on time when the clock changes`() {
        // From 2:59 to 4:00
        val helsinki = TimeZone.getTimeZone("Europe/Helsinki")
        TimeGrid.create("2026-03-29T00:00:00+02:00".toMillis(), helsinki, daysAfterToday = 0)
            .toBlocks(3, helsinki).take(3) shouldContainExactly listOf(0..2, 3..4, 5..7)

        // From 23:59 to 1:00
        val cairo = TimeZone.getTimeZone("Africa/Cairo")
        val spring = TimeGrid.create("2026-04-23T21:00:00+02:00".toMillis(), cairo, daysAfterToday = 1)
        spring.toBlocks(3, cairo).take(3) shouldContainExactly listOf(0..2, 3..4, 5..7)
        spring.toDays(cairo)[1].firstIndex shouldBe 3

        // 2:00 happens twice
        val paris = TimeZone.getTimeZone("Europe/Paris")
        val autumn = TimeGrid.create("2026-10-25T00:00:00+02:00".toMillis(), paris, daysAfterToday = 0)
        autumn.toBlocks(1, paris).size shouldBe 25
        autumn.toBlocks(3, paris).take(2) shouldContainExactly listOf(0..3, 4..6)
    }

    @Test
    fun `days and 3-hour blocks follow local time`() {
        val paris = TimeZone.getTimeZone("Europe/Paris")
        // 19:20 in Paris
        val grid = TimeGrid.create("2026-06-18T17:20:00Z".toMillis(), paris, daysAfterToday = 5)
        grid.start shouldBe "2026-06-18T17:00:00Z".toMillis()
        val days = grid.toDays(paris)
        days.map { it.offset } shouldContainExactly listOf(0, 1, 2, 3, 4, 5)
        days.map { it.lastIndex - it.firstIndex + 1 } shouldContainExactly listOf(5, 24, 24, 24, 24, 24)
        days.last().lastIndex shouldBe grid.size - 1

        // 19:00–21:00, 21:00–0:00, 0:00–3:00
        grid.toBlocks(3, paris).take(3) shouldContainExactly listOf(0..1, 2..4, 5..7)
        grid.toBlocks(1, paris).size shouldBe grid.size
    }

    @Test
    fun `days have 23 or 25 hours when the clock changes`() {
        val paris = TimeZone.getTimeZone("Europe/Paris")
        val spring = TimeGrid.create("2026-03-28T12:00:00+01:00".toMillis(), paris, daysAfterToday = 1)
        spring.toDays(paris).map { it.lastIndex - it.firstIndex + 1 } shouldContainExactly listOf(12, 23)
        val autumn = TimeGrid.create("2026-10-24T12:00:00+02:00".toMillis(), paris, daysAfterToday = 1)
        autumn.toDays(paris).map { it.lastIndex - it.firstIndex + 1 } shouldContainExactly listOf(12, 25)
    }

    @Test
    fun `grouping hours adds up rain and keeps the strongest gusts`() {
        val comparison = ModelComparison.create(
            listOf(
                hourly("a", hours = 6) {
                    ForecastPoint(0L, temperature = it.toDouble(), precipitation = 0.5, windGusts = it * 2.0)
                },
                hourly("b", hours = 4) { ForecastPoint(0L, temperature = 5.0, precipitation = 0.0) }
            ),
            TimeGrid(START, 6)
        )
        val columns = comparison.toColumns(stepHours = 3, TimeZone.getTimeZone("UTC"))
        columns.size shouldBe 2
        columns[0].samples["a"].shouldNotBeNull().let {
            it.temperature shouldBe 0.0
            it.precipitation shouldBe 1.5
            it.windGusts shouldBe 4.0
        }
        // Only one hour out of three is known
        columns[1].samples["b"].shouldNotBeNull().precipitation.shouldBeNull()
        columns[1].consensus.rainAgreement.shouldNotBeNull().totalModels shouldBe 1
    }
}
