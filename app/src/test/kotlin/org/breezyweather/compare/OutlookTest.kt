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
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.domain.compare.DailyOutlook
import org.breezyweather.domain.compare.ModelComparison
import org.breezyweather.domain.compare.RainAgreement
import org.breezyweather.domain.compare.RainTimeline
import org.breezyweather.domain.compare.RainTimeline.Headline
import org.breezyweather.domain.compare.TimeGrid
import org.junit.jupiter.api.Test
import java.util.TimeZone

class OutlookTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun ModelComparison.outlook() = DailyOutlook.create(this, grid.toDays(utc))

    private fun rainy(id: String, vararg rainyHours: Int) =
        hourly(id, 72) { fairPoint(precipitation = if (it in rainyHours) 1.0 else 0.0) }

    @Test
    fun `each day has the lows and highs of models`() {
        val days = compare(
            hourly("a", 72) { fairPoint(temperature = 10.0 + it % 24) },
            hourly("b", 72) { fairPoint(temperature = 11.0 + it % 24) },
            hourly("c", 72) { fairPoint(temperature = 9.0 + it % 24, precipitation = if (it == 30) 2.0 else 0.0) }
        ).outlook()
        days shouldHaveSize 3
        with(days[1]) {
            day.firstIndex shouldBe 24
            low.median shouldBe 10.0
            high.median shouldBe 33.0
            high.min shouldBe 32.0
            high.max shouldBe 34.0
            rain shouldBe RainAgreement(1, 3)
            precipitation shouldBe 0.0
            confidence shouldBe Confidence.MEDIUM
        }
        days[2].confidence shouldBe Confidence.HIGH
    }

    @Test
    fun `models which stop during the day are ignored`() {
        val days = compare(
            hourly("long", 72) { fairPoint(temperature = 20.0) },
            // Three quarters of the second day
            hourly("enough", 42) { fairPoint(temperature = 22.0) },
            hourly("short", 41) { fairPoint(temperature = 30.0) }
        ).outlook()
        days[0].high.count shouldBe 3
        days[1].high.count shouldBe 2
        days[1].high.max shouldBe 22.0
        days[2].high.count shouldBe 1
        days[2].confidence.shouldBeNull()
    }

    @Test
    fun `days without any model are left out`() {
        compare(hourly("a", 30) { fairPoint() }).outlook() shouldHaveSize 1
        compare().outlook().shouldBeEmpty()
    }

    @Test
    fun `a day with a clock change is shorter`() {
        // In Paris, 2026-03-29 has 23 hours
        val start = "2026-03-28T23:00:00Z".toMillis()
        val grid = TimeGrid(start, 47)
        val comparison = ModelComparison.create(
            listOf(hourly("a", 47, start) { fairPoint(temperature = it.toDouble()) }),
            grid
        )
        val days = DailyOutlook.create(comparison, grid.toDays(TimeZone.getTimeZone("Europe/Paris")))
        days.map { it.high.median } shouldBe listOf(22.0, 46.0)
    }

    @Test
    fun `rain is likely when half of the models see it at the same time`() {
        val timeline = RainTimeline.create(compare(rainy("a", 5, 6), rainy("b", 6), rainy("c", 20), rainy("d")))
        timeline.shouldNotBeNull().headline shouldBe Headline.Likely(6)
        timeline.size shouldBe 24
        RainTimeline.create(compare(rainy("a", 0), rainy("b", 0)))!!.headline shouldBe Headline.Likely(0)
    }

    @Test
    fun `models may disagree on when it rains`() {
        RainTimeline.create(compare(rainy("a", 3), rainy("b", 9), rainy("c")))!!.headline shouldBe
            Headline.TimingUnclear(RainAgreement(2, 3))
        RainTimeline.create(compare(rainy("a", 3), rainy("b"), rainy("c")))!!.headline shouldBe
            Headline.Possible(RainAgreement(1, 3))
    }

    @Test
    fun `rain after 24 hours is ignored`() {
        RainTimeline.create(compare(rainy("a", 24), rainy("b", 24)))!!.headline shouldBe Headline.Dry
    }

    @Test
    fun `hours without data are not dry`() {
        val timeline = RainTimeline.create(
            compare(rainy("a", 10), hourly("b", 5) { fairPoint() }, hourly("c", 5) { fairPoint() })
        ).shouldNotBeNull()
        timeline.amounts.getValue("b")[10].shouldBeNull()
        // The only model with data at this hour
        timeline.headline shouldBe Headline.Likely(10)
    }

    @Test
    fun `rain timeline needs two models`() {
        RainTimeline.create(compare(rainy("a", 3))).shouldBeNull()
        RainTimeline.create(compare()).shouldBeNull()
    }
}
