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
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.breezyweather.domain.compare.Divergence
import org.breezyweather.domain.compare.DivergenceAlertLog
import org.breezyweather.domain.compare.DivergenceDetector
import org.breezyweather.domain.compare.DivergenceSensitivity
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.ModelComparison
import org.junit.jupiter.api.Test
import java.util.TimeZone

class DivergenceDetectorTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun detect(
        comparison: ModelComparison,
        sensitivity: DivergenceSensitivity = DivergenceSensitivity.STANDARD,
        timeZone: TimeZone = utc,
    ) = DivergenceDetector.detect(comparison, timeZone, sensitivity)

    private fun rainy(modelId: String, vararg amounts: Pair<Int, Double>) = hourly(modelId, 72) { hour ->
        fairPoint(precipitation = amounts.toMap()[hour] ?: 0.0)
    }

    private fun warm(modelId: String, hours: IntRange, temperature: Double) = hourly(modelId, 72) { hour ->
        fairPoint(temperature = if (hour in hours) temperature else 20.0)
    }

    @Test
    fun `nothing to say when models agree`() {
        detect(compare(rainy("a"), rainy("b"), rainy("c"))).shouldBeEmpty()
        // Everybody sees the same storm
        val storm = arrayOf(15 to 4.0, 16 to 8.0)
        detect(compare(rainy("a", *storm), rainy("b", *storm), rainy("c", *storm))).shouldBeEmpty()
    }

    @Test
    fun `rain split`() {
        val comparison = compare(
            rainy("wet", 15 to 1.0, 16 to 2.0, 17 to 0.5),
            rainy("damp", 16 to 0.8),
            rainy("drizzle", 16 to 0.1),
            rainy("dry1"),
            rainy("dry2")
        )
        val rain = detect(comparison).single().shouldBeInstanceOf<Divergence.Rain>()
        rain.time shouldBe START + 16 * HOUR_IN_MILLIS
        rain.windowStart shouldBe START + 15 * HOUR_IN_MILLIS
        rain.highestModelId shouldBe "wet"
        rain.highestValue shouldBe 3.5
        rain.dryModels shouldBe 3
        rain.totalModels shouldBe 5
    }

    @Test
    fun `rain split needs enough rain, and enough dry models`() {
        detect(compare(rainy("a", 15 to 2.9), rainy("b"))).shouldBeEmpty()
        detect(compare(rainy("a", 15 to 3.0), rainy("b"))).size shouldBe 1
        // Spread over more than 3 hours
        detect(compare(rainy("a", 15 to 1.0, 16 to 1.0, 17 to 0.9, 18 to 1.0), rainy("b"))).shouldBeEmpty()

        // 1 dry model out of 3 is less than 40%, 2 out of 5 is exactly that
        val rain = 15 to 4.0
        detect(compare(rainy("a", rain), rainy("b", rain), rainy("c"))).shouldBeEmpty()
        detect(compare(rainy("a", rain), rainy("b", rain), rainy("c", rain), rainy("d"), rainy("e"))).size shouldBe 1
        // 0.2 mm is not dry
        detect(compare(rainy("a", rain), rainy("b", 15 to 0.2))).shouldBeEmpty()
    }

    @Test
    fun `temperature split`() {
        val comparison = compare(warm("hot", 12..15, 24.0), warm("cold", 14..14, 18.0), warm("other", 0..0, 20.0))
        val temperature = detect(comparison).single().shouldBeInstanceOf<Divergence.Temperature>()
        temperature.time shouldBe START + 14 * HOUR_IN_MILLIS
        temperature.highestModelId shouldBe "hot"
        temperature.lowestModelId shouldBe "cold"
        temperature.spread shouldBe 6.0

        detect(compare(warm("a", 12..15, 24.9), warm("b", 0..0, 20.0))).shouldBeEmpty()
        detect(compare(warm("a", 12..15, 25.0), warm("b", 0..0, 20.0))).size shouldBe 1
    }

    @Test
    fun `temperatures only matter from 7 to 22, local time`() {
        val night = compare(warm("a", 1..5, 30.0), warm("b", 0..0, 20.0))
        detect(night).shouldBeEmpty()
        // 10:00 to 14:00
        detect(night, timeZone = TimeZone.getTimeZone("Asia/Tokyo")).size shouldBe 1

        detect(compare(warm("a", 7..7, 30.0), warm("b", 0..0, 20.0))).size shouldBe 1
        detect(compare(warm("a", 22..22, 30.0), warm("b", 0..0, 20.0))).size shouldBe 1
        detect(compare(warm("a", 23..23, 30.0), warm("b", 0..0, 20.0))).shouldBeEmpty()
    }

    @Test
    fun `only the next 36 hours matter`() {
        detect(compare(rainy("a", 40 to 9.0), rainy("b"))).shouldBeEmpty()
        detect(compare(warm("a", 36..44, 30.0), warm("b", 0..0, 20.0))).shouldBeEmpty()
        detect(compare(rainy("a", 35 to 9.0), rainy("b"))).size shouldBe 1
    }

    @Test
    fun `a single model can’t disagree, and missing hours are not dry`() {
        detect(compare(rainy("a", 15 to 9.0))).shouldBeEmpty()
        detect(compare(rainy("a", 15 to 9.0), hourly("b", 10) { fairPoint() })).shouldBeEmpty()
    }

    @Test
    fun `strict only keeps the most striking ones`() {
        val rain = compare(rainy("a", 15 to 4.0), rainy("b"))
        detect(rain, DivergenceSensitivity.STANDARD).size shouldBe 1
        detect(rain, DivergenceSensitivity.STRICT).shouldBeEmpty()
        val temperature = compare(warm("a", 12..15, 26.0), warm("b", 0..0, 20.0))
        detect(temperature, DivergenceSensitivity.STANDARD).size shouldBe 1
        detect(temperature, DivergenceSensitivity.STRICT).shouldBeEmpty()
    }

    @Test
    fun `rain comes first`() {
        val comparison = compare(
            hourly("a", 72) { fairPoint(temperature = 30.0, precipitation = if (it == 15) 5.0 else 0.0) },
            hourly("b", 72) { fairPoint(temperature = 20.0) }
        )
        // Temperatures of today and tomorrow, as the night doesn’t matter
        detect(comparison).map { it::class } shouldBe
            listOf(Divergence.Rain::class, Divergence.Temperature::class, Divergence.Temperature::class)
    }

    @Test
    fun `each event has its own divergence, the strongest one first`() {
        val rain = detect(compare(rainy("a", 5 to 4.0, 30 to 10.0), rainy("b")))
        rain.map { it.time } shouldBe listOf(30, 5).map { START + it * HOUR_IN_MILLIS }

        // It cools down in the evening, but it’s still the same afternoon
        val temperature = detect(
            compare(
                hourly("a", 72) { fairPoint(temperature = mapOf(9 to 26.0, 13 to 27.0, 31 to 30.0)[it] ?: 20.0) },
                warm("b", 0..0, 20.0)
            )
        )
        temperature.map { it.time } shouldBe listOf(31, 13).map { START + it * HOUR_IN_MILLIS }
        temperature.last().period shouldBe START + 9 * HOUR_IN_MILLIS..START + 13 * HOUR_IN_MILLIS
    }

    private fun DivergenceAlertLog.isSentInParis(divergence: Divergence, now: Long) =
        isAlreadySent(48.8566, 2.3522, divergence, now)

    private fun DivergenceAlertLog.plusInParis(divergence: Divergence, now: Long) =
        plus(48.8566, 2.3522, divergence, now)

    private fun hotDay(peak: Int) = Divergence.Temperature(
        time = START + peak * HOUR_IN_MILLIS,
        highestModelId = "a",
        highestValue = 26.0,
        lowestModelId = "b",
        lowestValue = 20.0,
        period = START + 32 * HOUR_IN_MILLIS..START + 44 * HOUR_IN_MILLIS
    )

    @Test
    fun `a long event is only sent once, even if its strongest hour changes`() {
        val log = DivergenceAlertLog().plusInParis(hotDay(33), START)
        log.isSentInParis(hotDay(41), START + 1) shouldBe true
        // Something else in the evening
        log.isSentInParis(rainAt(42), START + 1) shouldBe false
    }

    @Test
    fun `alerts are about a city, not about an exact position`() {
        val log = DivergenceAlertLog().plusInParis(rainAt(24), START)
        // Versailles, then Lyon
        log.isAlreadySent(48.8049, 2.1204, rainAt(24), START + 1) shouldBe true
        log.isAlreadySent(45.7640, 4.8357, rainAt(24), START + 1) shouldBe false
        // On both sides of the 180th meridian
        DivergenceAlertLog().plus(-16.8, 179.95, rainAt(24), START)
            .isAlreadySent(-16.8, -179.95, rainAt(24), START + 1) shouldBe true
    }

    private fun rainAt(hour: Int) = Divergence.Rain(
        time = START + hour * HOUR_IN_MILLIS,
        windowStart = START + hour * HOUR_IN_MILLIS,
        highestModelId = "a",
        highestValue = 5.0,
        dryModels = 2,
        totalModels = 4,
        period = START + hour * HOUR_IN_MILLIS..START + (hour + 2) * HOUR_IN_MILLIS
    )

    @Test
    fun `the same event is only sent once every 12 hours`() {
        val log = DivergenceAlertLog().plusInParis(rainAt(24), START)

        log.isSentInParis(rainAt(24), START + 1) shouldBe true
        // The forecast changed a bit
        log.isSentInParis(rainAt(28), START + 11 * HOUR_IN_MILLIS) shouldBe true
        log.isSentInParis(rainAt(24), START + 12 * HOUR_IN_MILLIS) shouldBe false
        // Other event
        log.isSentInParis(rainAt(31), START + 1) shouldBe false
    }

    @Test
    fun `old alerts are forgotten`() {
        val log = DivergenceAlertLog()
            .plusInParis(rainAt(24), START)
            .plusInParis(rainAt(40), START + 13 * HOUR_IN_MILLIS)
        log.alerts.map { it.eventTime } shouldBe listOf(START + 40 * HOUR_IN_MILLIS)
    }
}
