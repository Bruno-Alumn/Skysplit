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
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.breezyweather.R
import org.breezyweather.background.compare.DivergenceMessage
import org.breezyweather.background.compare.DivergenceNotifier
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.Divergence
import org.breezyweather.domain.compare.DivergenceAlertLog
import org.breezyweather.domain.compare.DivergenceDetector
import org.breezyweather.domain.compare.DivergenceSensitivity
import org.breezyweather.domain.compare.ForecastPoint
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.ModelComparison
import org.junit.jupiter.api.Test
import java.io.File
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory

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

    /**
     * Speeds are in m/s everywhere, but gusts are easier to read in km/h
     */
    private fun kmh(speed: Double) = speed / 3.6

    /**
     * @param gusts in km/h, for hours that are not calm
     */
    private fun gusty(modelId: String, vararg gusts: Pair<Int, Double>) = hourly(modelId, 72) { hour ->
        fairPoint(windGusts = gusts.toMap()[hour]?.let(::kmh) ?: 4.0)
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
        // Totals of these 3 hours
        rain.predictions shouldBe listOf("wet" to 3.5, "damp" to 0.8, "drizzle" to 0.1, "dry1" to 0.0, "dry2" to 0.0)
            .map { (id, amount) -> Divergence.Prediction(id, amount) }
        rain.opposingModelIds shouldBe listOf("drizzle", "dry1", "dry2")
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
        temperature.predictions shouldBe listOf("hot" to 24.0, "other" to 20.0, "cold" to 18.0)
            .map { (id, value) -> Divergence.Prediction(id, value) }
        temperature.opposingModelIds shouldBe listOf("cold")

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
        detect(compare(gusty("a", 36 to 90.0), gusty("b"))).shouldBeEmpty()
        detect(compare(gusty("a", 35 to 90.0), gusty("b"))).size shouldBe 1
    }

    @Test
    fun `gust split`() {
        val comparison = compare(
            gusty("gale", 14 to 40.0, 15 to 62.0, 16 to 50.0),
            gusty("breeze", 15 to 30.0),
            gusty("calm1"),
            // An hour later, and just calm enough
            gusty("calm2", 16 to 25.0)
        )
        val gust = detect(comparison).single().shouldBeInstanceOf<Divergence.Gust>()
        gust.time shouldBe START + 15 * HOUR_IN_MILLIS
        gust.period shouldBe START + 15 * HOUR_IN_MILLIS..START + 15 * HOUR_IN_MILLIS
        gust.highestModelId shouldBe "gale"
        gust.highestValue shouldBe kmh(62.0)
        gust.calmModels shouldBe 2
        gust.totalModels shouldBe 4
        gust.metric shouldBe CompareMetric.WIND
        // Strongest gusts around that hour
        gust.predictions shouldBe listOf(
            Divergence.Prediction("gale", kmh(62.0)),
            Divergence.Prediction("breeze", kmh(30.0)),
            Divergence.Prediction("calm2", kmh(25.0)),
            Divergence.Prediction("calm1", 4.0)
        )
        gust.opposingModelIds shouldBe listOf("calm2", "calm1")
    }

    @Test
    fun `gust split needs a gale, and enough calm models`() {
        detect(compare(gusty("a", 15 to 54.0), gusty("b"))).shouldBeEmpty()
        detect(compare(gusty("a", 15 to 55.0), gusty("b"))).size shouldBe 1
        // The other one sees wind as well, only less of it
        detect(compare(gusty("a", 15 to 90.0), gusty("b", 15 to 26.0))).shouldBeEmpty()

        // 1 calm model out of 3 is less than 40%, 2 out of 5 is exactly that
        val gale = 15 to 70.0
        detect(compare(gusty("a", gale), gusty("b", gale), gusty("c"))).shouldBeEmpty()
        detect(compare(gusty("a", gale), gusty("b", gale), gusty("c", gale), gusty("d"), gusty("e"))).size shouldBe 1
    }

    @Test
    fun `models don’t have to agree on the hour of a gale`() {
        // Up to 2 hours later, it’s the same squall line
        detect(compare(gusty("a", 15 to 70.0), gusty("b", 16 to 65.0))).shouldBeEmpty()
        detect(compare(gusty("a", 15 to 70.0), gusty("b", 17 to 65.0))).shouldBeEmpty()

        // Each of them sees a gale where the other one sees nothing, and it’s still a single event
        val gust = detect(compare(gusty("a", 15 to 70.0), gusty("b", 18 to 65.0))).single()
        gust.highestModelId shouldBe "a"
        gust.time shouldBe START + 15 * HOUR_IN_MILLIS
        gust.period shouldBe START + 15 * HOUR_IN_MILLIS..START + 18 * HOUR_IN_MILLIS
    }

    @Test
    fun `a long gale is a single event, and gusts matter at night as well`() {
        val gust = detect(
            compare(
                hourly("a", 72) { fairPoint(windGusts = if (it in 1..9) kmh(if (it == 3) 80.0 else 60.0) else 4.0) },
                gusty("b")
            )
        ).single()
        gust.time shouldBe START + 3 * HOUR_IN_MILLIS
        gust.period shouldBe START + HOUR_IN_MILLIS..START + 9 * HOUR_IN_MILLIS
    }

    @Test
    fun `a source without gusts can’t disagree about them`() {
        val noGusts = hourly("primary", 72) { ForecastPoint(0L, temperature = 20.0, windSpeed = 2.0) }
        detect(compare(gusty("a", 15 to 90.0), noGusts)).shouldBeEmpty()
        detect(compare(gusty("a", 15 to 90.0), hourly("b", 10) { fairPoint() })).shouldBeEmpty()

        val gust = detect(compare(gusty("a", 15 to 90.0), noGusts, gusty("b"))).single()
            .shouldBeInstanceOf<Divergence.Gust>()
        gust.totalModels shouldBe 2
        gust.predictions.map { it.modelId } shouldBe listOf("a", "b")
    }

    @Test
    fun `strict only keeps the strongest gales`() {
        val gale = compare(gusty("a", 15 to 60.0), gusty("b"))
        detect(gale, DivergenceSensitivity.STANDARD).size shouldBe 1
        detect(gale, DivergenceSensitivity.STRICT).shouldBeEmpty()
        detect(compare(gusty("a", 15 to 75.0), gusty("b")), DivergenceSensitivity.STRICT).size shouldBe 1
    }

    @Test
    fun `gusts come after rain, and before temperatures`() {
        val comparison = compare(
            hourly("a", 72) {
                fairPoint(
                    temperature = 30.0,
                    precipitation = if (it == 15) 5.0 else 0.0,
                    windGusts = if (it == 30) kmh(70.0) else 4.0
                )
            },
            hourly("b", 72) { fairPoint(temperature = 20.0) }
        )
        detect(comparison).map { it::class } shouldBe listOf(
            Divergence.Rain::class,
            Divergence.Gust::class,
            Divergence.Temperature::class,
            Divergence.Temperature::class
        )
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

    private fun gustAt(hour: Int) = Divergence.Gust(
        time = START + hour * HOUR_IN_MILLIS,
        highestModelId = "a",
        highestValue = 20.0,
        calmModels = 2,
        totalModels = 4,
        period = START + hour * HOUR_IN_MILLIS..START + (hour + 1) * HOUR_IN_MILLIS
    )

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

    @Test
    fun `a gale and rain at the same time are the same event`() {
        val log = DivergenceAlertLog().plusInParis(rainAt(24), START)
        log.isSentInParis(gustAt(26), START + 1) shouldBe true
        log.isSentInParis(gustAt(31), START + 1) shouldBe false

        // The gale lasts longer than expected
        val gale = gustAt(31).copy(period = START + 31 * HOUR_IN_MILLIS..START + 40 * HOUR_IN_MILLIS)
        val later = gustAt(39).copy(period = START + 33 * HOUR_IN_MILLIS..START + 44 * HOUR_IN_MILLIS)
        DivergenceAlertLog().plusInParis(gale, START).let {
            it.alerts.single().metric shouldBe CompareMetric.WIND
            it.isSentInParis(later, START + 1) shouldBe true
            it.isSentInParis(rainAt(39), START + 1) shouldBe false
        }
    }

    private val noon = START + 12 * HOUR_IN_MILLIS

    private fun DivergenceAlertLog.nextInParis(now: Long, vararg divergences: Divergence, timeZone: TimeZone = utc) =
        getNextAlert(48.8566, 2.3522, divergences.toList(), now, timeZone)

    @Test
    fun `the most important alert that was not sent yet comes next`() {
        DivergenceAlertLog().nextInParis(noon).shouldBeNull()
        DivergenceAlertLog().nextInParis(noon, rainAt(24), gustAt(40)) shouldBe rainAt(24)

        val log = DivergenceAlertLog().plusInParis(rainAt(24), noon)
        // The forecast changed a bit, but it’s still the same rain
        log.nextInParis(noon + 4 * HOUR_IN_MILLIS, rainAt(26), gustAt(27), gustAt(40)) shouldBe gustAt(40)
        log.nextInParis(noon + 4 * HOUR_IN_MILLIS, rainAt(26), gustAt(27)).shouldBeNull()
    }

    @Test
    fun `alerts are at least 3 hours apart, whatever they are about`() {
        val log = DivergenceAlertLog().plusInParis(rainAt(24), noon)
        log.isSentInParis(gustAt(40), noon + 1) shouldBe false
        log.isThrottled(noon + 1) shouldBe true

        log.nextInParis(noon + 1, gustAt(40)).shouldBeNull()
        log.nextInParis(noon + 3 * HOUR_IN_MILLIS - 1, gustAt(40)).shouldBeNull()
        log.nextInParis(noon + 3 * HOUR_IN_MILLIS, gustAt(40)) shouldBe gustAt(40)
        // Even somewhere else: it’s still the same person
        log.getNextAlert(45.7640, 4.8357, listOf(gustAt(40)), noon + 1, utc).shouldBeNull()
        // The clock of the device was changed
        log.nextInParis(noon - HOUR_IN_MILLIS, gustAt(40)) shouldBe gustAt(40)
    }

    @Test
    fun `a stormy day is never more than a few alerts`() {
        // Weather is updated every hour, and models disagree about everything, all the time
        val divergences = (13..47 step 2).flatMap { listOf(rainAt(it), gustAt(it), hotDay(it)) }.toTypedArray()
        var log = DivergenceAlertLog()
        val sent = (0 until 24).mapNotNull { hour ->
            val now = START + hour * HOUR_IN_MILLIS
            log.nextInParis(now, *divergences)?.also { log = log.plusInParis(it, now) }?.let { hour }
        }
        // None during the night, then one every 3 hours
        sent shouldBe listOf(7, 10, 13, 16, 19)
    }

    @Test
    fun `nobody is woken up by an alert`() {
        val paris = TimeZone.getTimeZone("Europe/Paris")
        fun isQuiet(time: String) = DivergenceAlertLog.isQuietTime("2026-06-18T$time:00+02:00".toMillis(), paris)
        isQuiet("21:59") shouldBe false
        isQuiet("22:00") shouldBe true
        isQuiet("03:30") shouldBe true
        isQuiet("06:59") shouldBe true
        isQuiet("07:00") shouldBe false

        // 23:00 in Paris. What matters is where the device is, not which place models are compared for.
        val evening = START + 21 * HOUR_IN_MILLIS
        DivergenceAlertLog().nextInParis(evening, rainAt(30), timeZone = paris).shouldBeNull()
        DivergenceAlertLog().nextInParis(evening, rainAt(30), timeZone = utc) shouldBe rainAt(30)
        // It’s not lost: models still disagree in the morning
        val morning = START + 29 * HOUR_IN_MILLIS
        DivergenceAlertLog().nextInParis(morning, rainAt(30), timeZone = paris) shouldBe rainAt(30)
    }

    private val names = mapOf(
        "icon" to "ICON",
        "ecmwf" to "ECMWF",
        "gfs" to "GFS",
        "meteofrance" to "M-France",
        "metno" to "MET No",
        "gem" to "GEM"
    )

    /**
     * Such as “12 mm”
     */
    private fun measure(unit: String): (Double) -> String = { value ->
        (if (value % 1 == 0.0) value.toInt().toString() else value.toString()) + unit
    }

    /**
     * What is in string resources, by name
     */
    private val strings: Map<String, String> by lazy {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(STRINGS_FILE))
            .getElementsByTagName("string")
        (0 until nodes.length).associate {
            val node = nodes.item(it)
            node.attributes.getNamedItem("name").nodeValue to node.textContent
        }
    }

    private val resourceNames: Map<Int, String> by lazy {
        R.string::class.java.fields
            .filter { it.type == Int::class.javaPrimitiveType }
            .associate { it.getInt(null) to it.name }
    }

    /**
     * The ones of notifications, so that what is tested is what is displayed
     */
    private val labels by lazy {
        DivergenceNotifier.getLabels { strings.getValue(resourceNames.getValue(it)) }
    }

    private fun messageOf(
        divergence: Divergence,
        format: (Double) -> String,
        labels: DivergenceMessage.Labels = this.labels,
    ) = DivergenceMessage.create(
        divergence = divergence,
        time = "Thu 15:00",
        nameOf = { names[it] ?: it },
        format = format,
        labels = labels
    )

    @Test
    fun `words of an alert come from string resources`() {
        labels shouldBe DivergenceMessage.Labels(
            rain = strings.getValue("divergence_statement_rain"),
            gust = strings.getValue("divergence_statement_gust"),
            temperature = strings.getValue("divergence_statement_temperature"),
            listEnd = strings.getValue("divergence_model_list_end"),
            modelCount = strings.getValue("divergence_model_count")
        )
        // Each of them is given two things to display
        listOf(labels.rain, labels.gust, labels.temperature, labels.listEnd).forEach {
            it shouldContain "%1\$s"
            it shouldContain "%2\$s"
        }
        labels.modelCount shouldContain "%1\$d"
        labels.modelCount shouldContain "%2\$d"
        String.format(strings.getValue("divergence_gust_title"), "Paris") shouldBe "Wind gust split · Paris"
    }

    @Test
    fun `words of an alert can be in another order in another language`() {
        val french = labels.copy(
            rain = "%2\$s au sec, %1\$s de pluie",
            gust = "%2\$s au calme, %1\$s en rafales",
            temperature = "%2\$s contre %1\$s",
            listEnd = "%1\$s et %2\$s",
            modelCount = "%1\$d modèles sur %2\$d"
        )
        val rain = detect(compare(rainy("ecmwf"), rainy("gfs"), rainy("icon", 15 to 12.0))).single()
        messageOf(rain, measure(" mm"), french).summary shouldBe "Thu 15:00 · ECMWF et GFS au sec, ICON 12 mm de pluie"
        messageOf(rainAt(15), measure(" mm"), french).summary shouldBe
            "Thu 15:00 · 2 modèles sur 4 au sec, a 5 mm de pluie"
        messageOf(gustAt(15), measure(" m/s"), french).summary shouldBe
            "Thu 15:00 · 2 modèles sur 4 au calme, a 20 m/s en rafales"
        messageOf(hotDay(15), measure("°"), french).summary shouldBe "Thu 15:00 · b 20° contre a 26°"
    }

    @Test
    fun `a rain alert tells which model sees rain, and which ones stay dry`() {
        val rain = detect(
            compare(rainy("ecmwf"), rainy("gfs"), rainy("icon", 15 to 12.0), rainy("meteofrance", 15 to 1.4))
        ).single()
        val message = messageOf(rain, measure(" mm"))

        message.summary shouldBe "Thu 15:00 · ICON 12 mm rain vs ECMWF & GFS dry"
        message.predictions shouldBe listOf("ICON: 12 mm", "M-France: 1.4 mm", "ECMWF: 0 mm", "GFS: 0 mm")
        message.bigText shouldBe """
            Thu 15:00 · ICON 12 mm rain vs ECMWF & GFS dry
            ICON: 12 mm
            M-France: 1.4 mm
            ECMWF: 0 mm
            GFS: 0 mm
        """.trimIndent()
    }

    @Test
    fun `a temperature alert tells which models are the furthest apart`() {
        val temperature = detect(
            compare(warm("icon", 15..15, 24.0), warm("gfs", 15..15, 31.0), warm("ecmwf", 15..15, 27.0))
        ).single()
        val message = messageOf(temperature, measure("°"))

        message.summary shouldBe "Thu 15:00 · GFS 31° vs ICON 24°"
        message.predictions shouldBe listOf("GFS: 31°", "ECMWF: 27°", "ICON: 24°")
    }

    @Test
    fun `a gust alert tells which model sees a gale, and which ones stay calm`() {
        val gust = detect(
            compare(gusty("ecmwf", 14 to 18.0), gusty("icon", 15 to 62.0), gusty("gfs", 15 to 22.0))
        ).single()
        val message = messageOf(gust, format = { measure(" km/h")(Math.round(it * 3.6).toDouble()) })

        message.summary shouldBe "Thu 15:00 · ICON 62 km/h gusts vs GFS & ECMWF calm"
        message.bigText shouldBe """
            Thu 15:00 · ICON 62 km/h gusts vs GFS & ECMWF calm
            ICON: 62 km/h
            GFS: 22 km/h
            ECMWF: 18 km/h
        """.trimIndent()
    }

    @Test
    fun `names are replaced by a count when there are too many of them`() {
        fun summaryOf(vararg dry: String) = messageOf(
            detect(compare(rainy("icon", 15 to 12.0), *dry.map { rainy(it) }.toTypedArray())).single(),
            measure(" mm")
        ).summary

        summaryOf("ecmwf") shouldBe "Thu 15:00 · ICON 12 mm rain vs ECMWF dry"
        summaryOf("ecmwf", "gfs", "gem") shouldBe "Thu 15:00 · ICON 12 mm rain vs ECMWF, GFS & GEM dry"
        summaryOf("ecmwf", "gfs", "gem", "metno") shouldBe "Thu 15:00 · ICON 12 mm rain vs 4 of 5 models dry"
        // Not a model we know the name of
        summaryOf("primary") shouldBe "Thu 15:00 · ICON 12 mm rain vs primary dry"
    }

    @Test
    fun `an alert can do without what each model says`() {
        messageOf(rainAt(15), measure(" mm")).let {
            it.summary shouldBe "Thu 15:00 · a 5 mm rain vs 2 of 4 models dry"
            it.predictions.shouldBeEmpty()
            it.bigText shouldBe it.summary
        }
        messageOf(gustAt(15), measure(" m/s")).summary shouldBe "Thu 15:00 · a 20 m/s gusts vs 2 of 4 models calm"
        messageOf(hotDay(15), measure("°")).summary shouldBe "Thu 15:00 · a 26° vs b 20°"
    }

    @Test
    fun `an alert replaces the previous one about the same event, and no other`() {
        DivergenceMessage.tagOf(rainAt(24)) shouldBe DivergenceMessage.tagOf(rainAt(27))
        DivergenceMessage.tagOf(rainAt(24)) shouldNotBe DivergenceMessage.tagOf(rainAt(36))
        DivergenceMessage.tagOf(rainAt(24)) shouldNotBe DivergenceMessage.tagOf(gustAt(24))
        DivergenceMessage.tagOf(rainAt(24)) shouldNotBe DivergenceMessage.tagOf(hotDay(24))
    }

    companion object {
        /**
         * Tests are run from the directory of the module
         */
        private const val STRINGS_FILE = "src/main/res/values/strings_compare.xml"
    }
}
