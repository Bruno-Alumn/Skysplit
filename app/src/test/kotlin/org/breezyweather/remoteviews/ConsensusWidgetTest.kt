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

package org.breezyweather.remoteviews

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotBeBlank
import org.breezyweather.compare.START
import org.breezyweather.compare.compare
import org.breezyweather.compare.fairPoint
import org.breezyweather.compare.hourly
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.domain.compare.ConsensusSummary
import org.breezyweather.domain.compare.Envelope
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.ModelForecast
import org.breezyweather.domain.compare.OutdoorWindow
import org.breezyweather.domain.compare.PeakDivergence
import org.breezyweather.remoteviews.presenters.ConsensusWidgetBucket
import org.breezyweather.remoteviews.presenters.ConsensusWidgetContent
import org.breezyweather.remoteviews.presenters.ConsensusWidgetContent.Footer
import org.breezyweather.remoteviews.presenters.ConsensusWidgetContent.Pill
import org.breezyweather.remoteviews.presenters.ConsensusWidgetContent.Spread
import org.breezyweather.remoteviews.presenters.ConsensusWidgetContent.Tone
import org.breezyweather.remoteviews.presenters.ConsensusWidgetTexts
import org.junit.jupiter.api.Test
import kotlin.math.roundToInt

class ConsensusWidgetTest {

    /**
     * Times are hours since [START], which is also when the widget is displayed
     */
    private object Texts : ConsensusWidgetTexts {
        override val title = "Model consensus"
        override val tapToCompare = "Tap to compare"
        override val noData = "No data"
        override val updating = "Updating…"
        override val biggestSplit = "Biggest split"
        override val bestWindow = "Best outdoor window"
        override val modelsAgree = "Models agree"
        override val needsTwoModels = "Select at least two models"

        override fun temperature(celsius: Double) = "${celsius.roundToInt()}°"
        override fun uncertainty(temperature: Envelope) = "±${temperature.spread / 2}°"
        override fun confidence(confidence: Confidence) = confidence.name
        override fun dry(models: Int, totalModels: Int) = "$models/$totalModels dry"
        override fun rain(models: Int, totalModels: Int, time: Long) = "$models/$totalModels rain · ${time(time)}"
        override fun time(time: Long) = "${(time - START) / HOUR_IN_MILLIS}:00"
        override fun updatedAt(time: Long) = "Updated at ${time(time)}"
        override fun split(divergence: PeakDivergence, highestName: String, lowestName: String): String {
            return "${time(divergence.time)} — $highestName ${temperature(divergence.highestValue)} vs " +
                "$lowestName ${temperature(divergence.lowestValue)}"
        }

        override fun window(window: OutdoorWindow) = "${time(window.start)}–${time(window.end)}"
    }

    private val models = listOf(CompareModel.ECMWF, CompareModel.GFS, CompareModel.ICON, CompareModel.MET_NORWAY)

    private val window = OutdoorWindow(
        start = START + 8 * HOUR_IN_MILLIS,
        end = START + 12 * HOUR_IN_MILLIS,
        confidence = Confidence.HIGH
    )

    private fun forecast(
        model: CompareModel,
        temperature: Double,
        rainAt: Int? = null,
        peak: Double = temperature,
    ) = hourly(model.id, 24) {
        fairPoint(temperature = if (it == 14) peak else temperature, precipitation = if (it == rainAt) 1.0 else 0.0)
    }

    /**
     * ECMWF 18°, GFS 17°, ICON 19° and MET No 18°
     *
     * @param ecmwfPeak what ECMWF says for 14:00
     */
    private fun fourModels(ecmwfPeak: Double = 18.0, rainAt: Int? = null) = arrayOf(
        forecast(CompareModel.ECMWF, 18.0, rainAt, peak = ecmwfPeak),
        forecast(CompareModel.GFS, 17.0, rainAt),
        forecast(CompareModel.ICON, 19.0, rainAt),
        forecast(CompareModel.MET_NORWAY, 18.0)
    )

    private fun summaryOf(vararg forecasts: ModelForecast, bestWindow: OutdoorWindow? = null): ConsensusSummary {
        return ConsensusSummary.create(compare(*forecasts), 12, bestWindow)
    }

    /**
     * 4×1 by default, in a launcher where it’s 320×60 dp
     *
     * @param age of forecasts, in minutes. Null if there is none.
     */
    private fun contentOf(
        summary: ConsensusSummary?,
        widthDp: Float = 320f,
        heightDp: Float = 60f,
        age: Int? = 30,
        place: String? = "Paris",
        fontScale: Float = 1f,
        isRefreshing: Boolean = false,
    ) = ConsensusWidgetContent.create(
        place = place,
        summary = summary,
        models = models,
        lastUpdate = age?.let { START - it * 60_000L },
        now = START,
        widthDp = widthDp,
        heightDp = heightDp,
        fontScale = fontScale,
        isRefreshing = isRefreshing,
        texts = Texts
    )

    private fun ConsensusWidgetContent.shouldHaveNoBlankText() {
        location.shouldNotBeBlank()
        temperature.shouldNotBeBlank()
        rain.shouldNotBeBlank()
        spread?.text?.shouldNotBeBlank()
        models.forEach {
            it.name.shouldNotBeBlank()
            it.value.shouldNotBeBlank()
        }
        footer?.run {
            title.shouldNotBeBlank()
            text.shouldNotBeBlank()
            status?.shouldNotBeBlank()
        }
    }

    @Test
    fun `the height decides what is displayed`() {
        // 4×1 in landscape and in portrait, 4×2 in landscape and in portrait
        ConsensusWidgetBucket.of(51f) shouldBe ConsensusWidgetBucket.COMPACT
        ConsensusWidgetBucket.of(95f) shouldBe ConsensusWidgetBucket.COMPACT
        ConsensusWidgetBucket.of(102f) shouldBe ConsensusWidgetBucket.STANDARD
        ConsensusWidgetBucket.of(117f) shouldBe ConsensusWidgetBucket.STANDARD
        ConsensusWidgetBucket.of(149f) shouldBe ConsensusWidgetBucket.STANDARD
        ConsensusWidgetBucket.of(150f) shouldBe ConsensusWidgetBucket.EXPANDED
        ConsensusWidgetBucket.of(220f) shouldBe ConsensusWidgetBucket.EXPANDED
        ConsensusWidgetBucket.of(0f) shouldBe ConsensusWidgetBucket.COMPACT
    }

    @Test
    fun `larger fonts need more height`() {
        ConsensusWidgetBucket.of(102f, fontScale = 1.3f) shouldBe ConsensusWidgetBucket.COMPACT
        ConsensusWidgetBucket.of(105f, fontScale = 1.3f) shouldBe ConsensusWidgetBucket.STANDARD
        ConsensusWidgetBucket.of(160f, fontScale = 1.3f) shouldBe ConsensusWidgetBucket.STANDARD
        ConsensusWidgetBucket.of(220f, fontScale = 1.3f) shouldBe ConsensusWidgetBucket.EXPANDED
        // Smaller fonts don’t make it less readable
        ConsensusWidgetBucket.of(150f, fontScale = 0.85f) shouldBe ConsensusWidgetBucket.EXPANDED
        ConsensusWidgetBucket.of(140f, fontScale = 0.85f) shouldBe ConsensusWidgetBucket.STANDARD
    }

    @Test
    fun `a single row only has the consensus`() {
        val content = contentOf(summaryOf(*fourModels(ecmwfPeak = 25.0), bestWindow = window))
        content shouldBe ConsensusWidgetContent(
            bucket = ConsensusWidgetBucket.COMPACT,
            location = "Paris",
            temperature = "18°",
            temperatureSizeDp = 38f,
            spread = Spread("±1.0° · HIGH", Confidence.HIGH),
            rain = "4/4 dry",
            isRainExpected = false,
            models = emptyList(),
            hiddenModels = 0,
            footer = null,
            isRefreshing = false
        )
    }

    @Test
    fun `two rows also have models, an insight and the time of the update`() {
        val content = contentOf(summaryOf(*fourModels(ecmwfPeak = 21.0)), widthDp = 360f, heightDp = 220f)
        content shouldBe ConsensusWidgetContent(
            bucket = ConsensusWidgetBucket.EXPANDED,
            location = "Paris",
            temperature = "18°",
            temperatureSizeDp = 48f,
            spread = Spread("±1.0° · HIGH", Confidence.HIGH),
            rain = "4/4 dry",
            isRainExpected = false,
            models = listOf(
                Pill("ECMWF", "18°", CompareModel.ECMWF.darkColor.toInt()),
                Pill("GFS", "17°", CompareModel.GFS.darkColor.toInt()),
                Pill("ICON", "19°", CompareModel.ICON.darkColor.toInt()),
                Pill("MET No", "18°", CompareModel.MET_NORWAY.darkColor.toInt())
            ),
            hiddenModels = 0,
            footer = Footer(
                title = "Biggest split",
                tone = Tone.NOTABLE,
                text = "14:00 — ECMWF 21° vs GFS 17°",
                status = "Updated at 0:00",
                isStale = false,
                focusTime = START + 14 * HOUR_IN_MILLIS
            ),
            isRefreshing = false
        )
    }

    @Test
    fun `a short second row has models, but nothing below`() {
        val content = contentOf(summaryOf(*fourModels(ecmwfPeak = 21.0)), heightDp = 117f)
        content.bucket shouldBe ConsensusWidgetBucket.STANDARD
        content.models.map { it.name } shouldBe listOf("ECMWF", "GFS", "ICON")
        content.hiddenModels shouldBe 1
        content.footer.shouldBeNull()
        content.temperatureSizeDp shouldBe 38f
    }

    @Test
    fun `the insight is the biggest split when it is notable`() {
        // The window is what matters when models agree
        contentOf(summaryOf(*fourModels(), bestWindow = window), heightDp = 220f).footer shouldBe Footer(
            title = "Best outdoor window",
            tone = Tone.GOOD,
            text = "8:00–12:00",
            status = "Updated at 0:00",
            isStale = false,
            focusTime = START + 8 * HOUR_IN_MILLIS
        )

        val notable = contentOf(summaryOf(*fourModels(ecmwfPeak = 21.0), bestWindow = window), heightDp = 220f)
        notable.footer.shouldNotBeNull().run {
            title shouldBe "Biggest split"
            tone shouldBe Tone.NOTABLE
            text shouldBe "14:00 — ECMWF 21° vs GFS 17°"
        }

        val split = contentOf(summaryOf(*fourModels(ecmwfPeak = 25.0), bestWindow = window), heightDp = 220f)
        split.footer.shouldNotBeNull().run {
            tone shouldBe Tone.SPLIT
            text shouldBe "14:00 — ECMWF 25° vs GFS 17°"
            focusTime shouldBe START + 14 * HOUR_IN_MILLIS
        }
    }

    @Test
    fun `there is always an insight when there are models`() {
        // Not notable, but there is nothing else to say
        contentOf(summaryOf(*fourModels()), heightDp = 220f).footer.shouldNotBeNull().run {
            title shouldBe "Biggest split"
            tone shouldBe Tone.NEUTRAL
            text shouldBe "0:00 — ICON 19° vs GFS 17°"
        }

        val agreement = summaryOf(forecast(CompareModel.ECMWF, 18.0), forecast(CompareModel.GFS, 18.0))
        contentOf(agreement, heightDp = 220f).footer shouldBe Footer(
            title = "Biggest split",
            tone = Tone.NEUTRAL,
            text = "Models agree",
            status = "Updated at 0:00",
            isStale = false,
            focusTime = null
        )

        val single = contentOf(summaryOf(forecast(CompareModel.ECMWF, 18.0)), heightDp = 220f)
        single.footer.shouldNotBeNull().text shouldBe "Select at least two models"
        single.spread.shouldBeNull()
        single.temperature shouldBe "18°"
        single.rain shouldBe "1/1 dry"
        single.models shouldBe listOf(Pill("ECMWF", "18°", CompareModel.ECMWF.darkColor.toInt()))
        single.shouldHaveNoBlankText()
    }

    @Test
    fun `rain is expected when most models say so`() {
        val content = contentOf(summaryOf(*fourModels(rainAt = 5)))
        content.rain shouldBe "3/4 rain · 5:00"
        content.isRainExpected shouldBe true
        // The agreement is about the current hour, which is dry for everybody
        content.spread shouldBe Spread("±1.0° · HIGH", Confidence.HIGH)
    }

    @Test
    fun `old forecasts tell when they were updated`() {
        val summary = summaryOf(*fourModels())
        // Two hours are not old yet
        contentOf(summary, age = 120).location shouldBe "Paris"
        contentOf(summary, age = 121).location shouldBe "Paris · -2:00"
        contentOf(summary, age = 180).location shouldBe "Paris · -3:00"
        contentOf(summary, heightDp = 117f, age = 300).location shouldBe "Paris · -5:00"

        // The footer already tells it
        val fresh = contentOf(summary, heightDp = 220f, age = 120)
        fresh.location shouldBe "Paris"
        fresh.footer.shouldNotBeNull().status shouldBe "Updated at -2:00"
        fresh.footer.shouldNotBeNull().isStale shouldBe false
        val stale = contentOf(summary, heightDp = 220f, age = 300)
        stale.location shouldBe "Paris"
        stale.footer.shouldNotBeNull().status shouldBe "Updated at -5:00"
        stale.footer.shouldNotBeNull().isStale shouldBe true

        ConsensusWidgetContent.isStale(null, START) shouldBe false
        ConsensusWidgetContent.isStale(START, START) shouldBe false
        // When the clock of the device was changed
        ConsensusWidgetContent.isStale(START + HOUR_IN_MILLIS, START) shouldBe false
        ConsensusWidgetContent.isStale(START - 12 * HOUR_IN_MILLIS, START) shouldBe true
    }

    @Test
    fun `the main source alone doesn’t tell when it was updated`() {
        val content = contentOf(summaryOf(*fourModels()), heightDp = 220f, age = null)
        content.location shouldBe "Paris"
        content.footer.shouldNotBeNull().status.shouldBeNull()
        content.footer.shouldNotBeNull().isStale shouldBe false
        content.shouldHaveNoBlankText()
    }

    @Test
    fun `refreshing replaces the time of the update`() {
        val summary = summaryOf(*fourModels())
        val expanded = contentOf(summary, heightDp = 220f, age = 300, isRefreshing = true)
        expanded.isRefreshing shouldBe true
        expanded.footer.shouldNotBeNull().status shouldBe "Updating…"
        expanded.footer.shouldNotBeNull().isStale shouldBe false

        // What we already have remains
        val compact = contentOf(summary, age = 300, isRefreshing = true)
        compact.isRefreshing shouldBe true
        compact.rain shouldBe "4/4 dry"
        compact.location shouldBe "Paris · -5:00"
    }

    @Test
    fun `there is something to read without a location`() {
        listOf(60f, 117f, 220f).forEach { heightDp ->
            val content = contentOf(null, heightDp = heightDp, age = null, place = null)
            content.location shouldBe "Model consensus"
            content.temperature shouldBe "–"
            content.spread.shouldBeNull()
            content.rain shouldBe "Tap to compare"
            content.isRainExpected shouldBe false
            content.models.shouldBeEmpty()
            content.hiddenModels shouldBe 0
            content.footer.shouldBeNull()
            content.temperatureSizeDp shouldBe 38f
            content.shouldHaveNoBlankText()
        }
        contentOf(null, age = null, place = null, isRefreshing = true).rain shouldBe "Updating…"
    }

    @Test
    fun `there is something to read without forecasts`() {
        // Such as when the widget is added without network
        val nothing = ConsensusSummary.create(compare(), 12)
        listOf(60f, 117f, 220f).forEach { heightDp ->
            val content = contentOf(nothing, heightDp = heightDp, age = null)
            content.location shouldBe "Paris"
            content.temperature shouldBe "–"
            content.spread.shouldBeNull()
            content.rain shouldBe "No data"
            content.models.shouldBeEmpty()
            content.footer.shouldBeNull()
            content.shouldHaveNoBlankText()

            contentOf(nothing, heightDp = heightDp, age = null, isRefreshing = true).rain shouldBe "Updating…"
        }
    }

    @Test
    fun `models that are no longer available are not displayed`() {
        val summary = summaryOf(forecast(CompareModel.ECMWF, 18.0), forecast(CompareModel.GEM, 25.0))
        val content = contentOf(summary, heightDp = 220f)
        // Still part of the consensus
        content.temperature shouldBe "22°"
        content.models.map { it.name } shouldBe listOf("ECMWF")
        content.hiddenModels shouldBe 0
        content.shouldHaveNoBlankText()
    }

    @Test
    fun `models are only displayed when there is enough room`() {
        // ECMWF 18°, GFS 17°, ICON 19° and MET No 18°
        val lengths = listOf(8, 6, 7, 9)
        // 360, 320, 276 and 180 dp, which is the smallest width
        ConsensusWidgetContent.fitPills(lengths, 328f) shouldBe 4
        ConsensusWidgetContent.fitPills(lengths, 288f) shouldBe 3
        ConsensusWidgetContent.fitPills(lengths, 244f) shouldBe 2
        ConsensusWidgetContent.fitPills(lengths, 148f) shouldBe 1
        ConsensusWidgetContent.fitPills(lengths, 60f) shouldBe 0
        ConsensusWidgetContent.fitPills(lengths, 0f) shouldBe 0
        ConsensusWidgetContent.fitPills(lengths, -32f) shouldBe 0
        ConsensusWidgetContent.fitPills(emptyList(), 328f) shouldBe 0
        ConsensusWidgetContent.fitPills(lengths.take(2), 328f) shouldBe 2
        // Never more than what the layout has, whatever the width
        ConsensusWidgetContent.fitPills(lengths + lengths, 1000f) shouldBe 4
        // Larger fonts
        ConsensusWidgetContent.fitPills(lengths, 328f, fontScale = 1.3f) shouldBe 3
    }

    @Test
    fun `models without room are counted`() {
        val summary = summaryOf(*fourModels())
        contentOf(summary, widthDp = 276f, heightDp = 220f).run {
            models.map { it.name } shouldBe listOf("ECMWF", "GFS")
            hiddenModels shouldBe 2
        }
        // There is no point in a count alone
        contentOf(summary, widthDp = 90f, heightDp = 220f).run {
            models.shouldBeEmpty()
            hiddenModels shouldBe 0
            shouldHaveNoBlankText()
        }
    }
}
