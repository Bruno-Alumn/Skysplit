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
import io.kotest.matchers.collections.shouldBeStrictlyIncreasing
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.breezyweather.domain.compare.CompareInsights
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.domain.compare.ConsensusCalculator
import org.breezyweather.domain.compare.Envelope
import org.breezyweather.domain.compare.ForecastPoint
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.HourlySample
import org.breezyweather.domain.compare.ModelComparison
import org.breezyweather.domain.compare.OutdoorPreset
import org.breezyweather.domain.compare.OutdoorPresetStore
import org.breezyweather.domain.compare.OutdoorWindow
import org.breezyweather.domain.compare.RainAgreement
import org.breezyweather.domain.compare.TimeGrid
import org.breezyweather.ui.compare.CompareShare
import org.breezyweather.ui.compare.CompareShareCard
import org.breezyweather.ui.compare.ShareCardLayout
import org.breezyweather.ui.compare.ShareCardRenderer
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

class CompareShareAndPresetTest {

    private fun hour(hour: Int) = START + hour * HOUR_IN_MILLIS

    /**
     * Limits of presets are in km/h, whereas forecasts are in m/s
     */
    private fun kmh(value: Double) = value / 3.6

    /**
     * From 6:00 to 21:00
     */
    private val isDaylight = { time: Long -> ((time - START) / HOUR_IN_MILLIS) % 24 in 6..20 }

    /**
     * Dry weather, with wind in km/h
     */
    private fun point(
        wind: Double = 8.0,
        gusts: Double? = 14.0,
        cloudCover: Double? = 20.0,
        precipitation: Double = 0.0,
        temperature: Double = 20.0,
    ) = ForecastPoint(
        time = 0L,
        temperature = temperature,
        precipitation = precipitation,
        windSpeed = kmh(wind),
        windGusts = gusts?.let { kmh(it) },
        cloudCover = cloudCover
    )

    /**
     * Two models that agree on everything, so that medians are the values of [point]
     */
    private fun agreed(point: (hour: Int) -> ForecastPoint): ModelComparison {
        return compare(hourly("a", 72, point = point), hourly("b", 72, point = point))
    }

    private fun window(comparison: ModelComparison, preset: OutdoorPreset): OutdoorWindow? {
        return CompareInsights.findBestOutdoorWindow(comparison, preset, isDaylight)
    }

    // Presets

    @Test
    fun `general accepts wind up to 25 kmh and gusts up to 45 kmh`() {
        val preset = OutdoorPreset.GENERAL
        preset.accepts(kmh(25.0), kmh(45.0)) shouldBe true
        preset.accepts(0.0, 0.0) shouldBe true
        preset.accepts(kmh(25.5), kmh(30.0)) shouldBe false
        preset.accepts(kmh(20.0), kmh(45.5)) shouldBe false
        // Models don’t always have gusts
        preset.accepts(kmh(25.0), null) shouldBe true

        preset.maxWindSpeed * 3.6 shouldBe (25.0 plusOrMinus 1e-9)
        preset.maxWindGusts * 3.6 shouldBe (45.0 plusOrMinus 1e-9)
        preset.minWindSpeed.shouldBeNull()
        // All suitable hours are worth the same
        preset.hasPreferences shouldBe false
        preset.weightOf(kmh(10.0), kmh(20.0), cloudCover = 100.0) shouldBe OutdoorPreset.IDEAL_WEIGHT
        preset.weightOf(kmh(10.0), null, cloudCover = null) shouldBe OutdoorPreset.IDEAL_WEIGHT
        preset.weightOf(kmh(26.0), kmh(30.0), cloudCover = 0.0) shouldBe 0.0
    }

    @Test
    fun `cycling is stricter about wind and gusts`() {
        val preset = OutdoorPreset.CYCLING
        preset.accepts(kmh(18.0), kmh(32.0)) shouldBe true
        preset.accepts(kmh(18.5), kmh(20.0)) shouldBe false
        preset.accepts(kmh(12.0), kmh(32.5)) shouldBe false
        preset.accepts(kmh(18.0), null) shouldBe true
        preset.hasPreferences shouldBe false

        // What is fine for a walk is not for a ride
        OutdoorPreset.GENERAL.accepts(kmh(22.0), kmh(40.0)) shouldBe true
        preset.accepts(kmh(22.0), kmh(40.0)) shouldBe false
        preset.weightOf(kmh(22.0), kmh(40.0), cloudCover = 0.0) shouldBe 0.0
        preset.weightOf(kmh(15.0), kmh(25.0), cloudCover = 100.0) shouldBe OutdoorPreset.IDEAL_WEIGHT
    }

    @Test
    fun `hiking tolerates more wind and prefers clear skies`() {
        val preset = OutdoorPreset.HIKING
        preset.accepts(kmh(30.0), kmh(50.0)) shouldBe true
        preset.accepts(kmh(30.5), kmh(40.0)) shouldBe false
        preset.accepts(kmh(20.0), kmh(50.5)) shouldBe false
        // Too windy for other activities
        OutdoorPreset.GENERAL.accepts(kmh(28.0), kmh(40.0)) shouldBe false
        OutdoorPreset.CYCLING.accepts(kmh(28.0), kmh(40.0)) shouldBe false
        preset.accepts(kmh(28.0), kmh(40.0)) shouldBe true

        preset.hasPreferences shouldBe true
        // Clear or partly cloudy
        preset.isIdeal(kmh(10.0), kmh(20.0), cloudCover = 0.0) shouldBe true
        preset.isIdeal(kmh(10.0), kmh(20.0), cloudCover = 60.0) shouldBe true
        preset.isIdeal(kmh(10.0), kmh(20.0), cloudCover = 60.5) shouldBe false
        preset.isIdeal(kmh(10.0), kmh(20.0), cloudCover = null) shouldBe false
        // Gusts don’t matter as long as they are tolerated
        preset.isIdeal(kmh(10.0), null, cloudCover = 30.0) shouldBe true

        preset.weightOf(kmh(10.0), kmh(20.0), cloudCover = 30.0) shouldBe OutdoorPreset.IDEAL_WEIGHT
        preset.weightOf(kmh(10.0), kmh(20.0), cloudCover = 95.0) shouldBe OutdoorPreset.SUITABLE_WEIGHT
        preset.weightOf(kmh(10.0), kmh(20.0), cloudCover = null) shouldBe OutdoorPreset.SUITABLE_WEIGHT
        // A clear sky doesn’t make up for a storm
        preset.weightOf(kmh(40.0), kmh(60.0), cloudCover = 0.0) shouldBe 0.0
    }

    @Test
    fun `water and wind needs steady wind of at least 18 kmh`() {
        val preset = OutdoorPreset.WATER_WIND
        preset.minWindSpeed.shouldNotBeNull() * 3.6 shouldBe (18.0 plusOrMinus 1e-9)
        preset.accepts(kmh(18.0), kmh(27.0)) shouldBe true
        preset.accepts(kmh(35.0), kmh(50.0)) shouldBe true
        // Not enough wind, which is what all other activities are looking for
        preset.accepts(kmh(17.5), kmh(20.0)) shouldBe false
        preset.accepts(0.0, 0.0) shouldBe false
        OutdoorPreset.CYCLING.accepts(kmh(17.5), kmh(20.0)) shouldBe true
        // Too much of it
        preset.accepts(kmh(50.0), kmh(60.0)) shouldBe true
        preset.accepts(kmh(51.0), kmh(60.0)) shouldBe false
        preset.accepts(kmh(40.0), kmh(71.0)) shouldBe false
        // Gusts twice as strong as the wind are squalls
        preset.accepts(kmh(20.0), kmh(40.0)) shouldBe true
        preset.accepts(kmh(20.0), kmh(41.0)) shouldBe false
        preset.accepts(kmh(20.0), null) shouldBe true

        preset.hasPreferences shouldBe true
        preset.isIdeal(kmh(20.0), kmh(30.0), cloudCover = 100.0) shouldBe true
        preset.isIdeal(kmh(20.0), kmh(31.0), cloudCover = 0.0) shouldBe false
        // Can’t tell whether it’s steady
        preset.isIdeal(kmh(20.0), null, cloudCover = 0.0) shouldBe false

        preset.weightOf(kmh(24.0), kmh(30.0), cloudCover = null) shouldBe OutdoorPreset.IDEAL_WEIGHT
        preset.weightOf(kmh(24.0), kmh(44.0), cloudCover = null) shouldBe OutdoorPreset.SUITABLE_WEIGHT
        preset.weightOf(kmh(24.0), null, cloudCover = null) shouldBe OutdoorPreset.SUITABLE_WEIGHT
        preset.weightOf(kmh(10.0), kmh(12.0), cloudCover = null) shouldBe 0.0
        preset.weightOf(kmh(24.0), kmh(55.0), cloudCover = null) shouldBe 0.0
    }

    @Test
    fun `presets are described with the unit of the user`() {
        val inKmh = { speed: Double -> "${(speed * 3.6).roundToInt()} km/h" }
        OutdoorPreset.GENERAL.describe(inKmh) shouldBe "Dry · wind ≤ 25 km/h · gusts ≤ 45 km/h"
        OutdoorPreset.CYCLING.describe(inKmh) shouldBe "Dry · wind ≤ 18 km/h · gusts ≤ 32 km/h"
        OutdoorPreset.HIKING.describe(inKmh) shouldBe "Dry · wind ≤ 30 km/h · clear skies preferred"
        OutdoorPreset.WATER_WIND.describe(inKmh) shouldBe "Dry · steady wind ≥ 18 km/h · few gusts preferred"

        val inMph = { speed: Double -> "${(speed * 2.236936).roundToInt()} mph" }
        OutdoorPreset.CYCLING.describe(inMph) shouldBe "Dry · wind ≤ 11 mph · gusts ≤ 20 mph"
    }

    @Test
    fun `window labels tell which activity they are for`() {
        OutdoorPreset.GENERAL.formatWindow("Today", "14:00", "18:00") shouldBe "Best outdoor window · Today 14:00–18:00"
        OutdoorPreset.CYCLING.formatWindow("Today", "14:00", "18:00") shouldBe "Best cycling window · Today 14:00–18:00"
        OutdoorPreset.HIKING.formatWindow("Tomorrow", "9:00 AM", "4:00 PM") shouldBe
            "Best hiking window · Tomorrow 9:00 AM–4:00 PM"
        OutdoorPreset.WATER_WIND.formatWindow("Friday", "11:00", "17:00") shouldBe
            "Best water / wind window · Friday 11:00–17:00"
        // Translated title
        OutdoorPreset.GENERAL.formatWindow("Demain", "14:00", "18:00", title = "Meilleur créneau") shouldBe
            "Meilleur créneau · Demain 14:00–18:00"

        OutdoorPreset.entries.forEach {
            it.shortName.isNotBlank() shouldBe true
            it.noWindowText.isNotBlank() shouldBe true
        }
        OutdoorPreset.entries.map { it.windowTitle }.distinct() shouldHaveSize 4
        OutdoorPreset.entries.map { it.shortName }.distinct() shouldHaveSize 4
    }

    @Test
    fun `presets are saved by id`() {
        OutdoorPreset.entries shouldContainExactly listOf(
            OutdoorPreset.GENERAL,
            OutdoorPreset.CYCLING,
            OutdoorPreset.HIKING,
            OutdoorPreset.WATER_WIND
        )
        OutdoorPreset.entries.map { it.id }.distinct() shouldHaveSize 4
        OutdoorPreset.entries.forEach { OutdoorPreset.fromId(it.id) shouldBe it }
        OutdoorPreset.fromId(null) shouldBe OutdoorPreset.GENERAL
        OutdoorPreset.fromId("") shouldBe OutdoorPreset.GENERAL
        OutdoorPreset.fromId("paragliding") shouldBe OutdoorPreset.GENERAL
        // Ids are not names of entries
        OutdoorPreset.fromId("CYCLING") shouldBe OutdoorPreset.GENERAL
    }

    @Test
    fun `chosen preset is restored and only written when it changes`() {
        val written = mutableListOf<String>()
        OutdoorPresetStore(read = { null }, write = { written.add(it) }).preset.value shouldBe OutdoorPreset.GENERAL
        OutdoorPresetStore(read = { "nothing" }, write = { written.add(it) }).preset.value shouldBe
            OutdoorPreset.GENERAL

        val store = OutdoorPresetStore(read = { "hiking" }, write = { written.add(it) })
        store.preset.value shouldBe OutdoorPreset.HIKING
        store.select(OutdoorPreset.HIKING)
        written.shouldBeEmpty()

        store.select(OutdoorPreset.WATER_WIND)
        store.preset.value shouldBe OutdoorPreset.WATER_WIND
        store.select(OutdoorPreset.WATER_WIND)
        store.select(OutdoorPreset.GENERAL)
        written shouldContainExactly listOf("water_wind", "general")
        // What is written is what is read the next time
        OutdoorPresetStore(read = { written.first() }, write = {}).preset.value shouldBe OutdoorPreset.WATER_WIND
    }

    // Best windows

    @Test
    fun `general window is the same with or without a preset`() {
        val comparisons = listOf(
            agreed { point() },
            agreed { point(precipitation = if (it < 14 || it > 23) 1.0 else 0.0) },
            agreed { point(wind = if (it in 9..30) 40.0 else 8.0) },
            agreed { point(precipitation = 1.0) }
        )
        comparisons.forEach {
            window(it, OutdoorPreset.GENERAL) shouldBe CompareInsights.findBestOutdoorWindow(it, isDaylight)
        }
        window(comparisons[0], OutdoorPreset.GENERAL) shouldBe
            OutdoorWindow(start = hour(6), end = hour(21), confidence = Confidence.HIGH)
        window(comparisons[1], OutdoorPreset.GENERAL) shouldBe
            OutdoorWindow(start = hour(14), end = hour(21), confidence = Confidence.HIGH)
        window(comparisons[3], OutdoorPreset.GENERAL).shouldBeNull()
    }

    @Test
    fun `limits are part of what is suitable`() {
        // Exactly 25 km/h and 45 km/h, after being converted to m/s and averaged
        window(agreed { point(wind = 25.0, gusts = 45.0) }, OutdoorPreset.GENERAL).shouldNotBeNull()
        window(agreed { point(wind = 25.2, gusts = 45.0) }, OutdoorPreset.GENERAL).shouldBeNull()
        window(agreed { point(wind = 25.0, gusts = 45.2) }, OutdoorPreset.GENERAL).shouldBeNull()
        window(agreed { point(wind = 18.0, gusts = 32.0) }, OutdoorPreset.CYCLING).shouldNotBeNull()
        window(agreed { point(wind = 30.0, gusts = 50.0) }, OutdoorPreset.HIKING).shouldNotBeNull()
        window(agreed { point(wind = 18.0, gusts = 27.0) }, OutdoorPreset.WATER_WIND).shouldNotBeNull()
    }

    @Test
    fun `cycling window waits for the wind to drop`() {
        // Breezy mornings, then calm afternoons
        val comparison = agreed {
            if (it % 24 < 14) point(wind = 22.0, gusts = 38.0) else point(wind = 12.0, gusts = 20.0)
        }
        window(comparison, OutdoorPreset.GENERAL).shouldNotBeNull().start shouldBe hour(6)
        window(comparison, OutdoorPreset.CYCLING) shouldBe
            OutdoorWindow(start = hour(14), end = hour(21), confidence = Confidence.HIGH)
    }

    @Test
    fun `cycling window avoids gusts even when the wind is light`() {
        val comparison = agreed { point(wind = 10.0, gusts = if (it % 24 in 6..11) 40.0 else 18.0) }
        window(comparison, OutdoorPreset.GENERAL).shouldNotBeNull().start shouldBe hour(6)
        window(comparison, OutdoorPreset.CYCLING) shouldBe
            OutdoorWindow(start = hour(12), end = hour(21), confidence = Confidence.HIGH)
        // Nothing for two days
        window(agreed { point(wind = 21.0, gusts = 30.0) }, OutdoorPreset.CYCLING).shouldBeNull()
    }

    @Test
    fun `hiking window tolerates wind that is too strong for other activities`() {
        val comparison = agreed { point(wind = 28.0, gusts = 42.0) }
        window(comparison, OutdoorPreset.GENERAL).shouldBeNull()
        window(comparison, OutdoorPreset.CYCLING).shouldBeNull()
        window(comparison, OutdoorPreset.HIKING) shouldBe
            OutdoorWindow(start = hour(6), end = hour(21), confidence = Confidence.HIGH)
        // But not a gale
        window(agreed { point(wind = 34.0, gusts = 42.0) }, OutdoorPreset.HIKING).shouldBeNull()
        window(agreed { point(wind = 28.0, gusts = 56.0) }, OutdoorPreset.HIKING).shouldBeNull()
    }

    @Test
    fun `hiking window prefers a clear day to a longer overcast one`() {
        // Overcast all day today, then rain until noon tomorrow, followed by 9 hours of sun
        val comparison = agreed {
            point(
                cloudCover = if (it < 24) 90.0 else 15.0,
                precipitation = if (it in 24..35) 1.0 else 0.0
            )
        }
        window(comparison, OutdoorPreset.GENERAL) shouldBe
            OutdoorWindow(start = hour(6), end = hour(21), confidence = Confidence.HIGH)
        window(comparison, OutdoorPreset.HIKING) shouldBe
            OutdoorWindow(start = hour(36), end = hour(45), confidence = Confidence.HIGH)
    }

    @Test
    fun `hiking window is still found under clouds`() {
        val overcast = agreed { point(cloudCover = 100.0) }
        window(overcast, OutdoorPreset.HIKING) shouldBe
            OutdoorWindow(start = hour(6), end = hour(21), confidence = Confidence.HIGH)
        // Models that don’t have cloud cover
        window(agreed { point(cloudCover = null) }, OutdoorPreset.HIKING).shouldNotBeNull().start shouldBe hour(6)

        // 15 overcast hours are worth more than 4 sunny ones
        val shortSun = agreed {
            point(
                cloudCover = if (it < 24) 90.0 else 15.0,
                precipitation = if (it in 24..40) 1.0 else 0.0
            )
        }
        window(shortSun, OutdoorPreset.HIKING).shouldNotBeNull().start shouldBe hour(6)

        // The whole period is kept when only a part of it is clear
        val clearing = agreed {
            point(cloudCover = if (it < 12) 90.0 else 30.0, precipitation = if (it < 24) 0.0 else 1.0)
        }
        window(clearing, OutdoorPreset.HIKING) shouldBe
            OutdoorWindow(start = hour(6), end = hour(21), confidence = Confidence.HIGH)
    }

    @Test
    fun `water and wind window is when the wind blows`() {
        // Calm, except from 10:00 to 16:00 today
        val comparison = agreed {
            if (it in 10..15) point(wind = 26.0, gusts = 33.0) else point(wind = 7.0, gusts = 12.0)
        }
        window(comparison, OutdoorPreset.WATER_WIND) shouldBe
            OutdoorWindow(start = hour(10), end = hour(16), confidence = Confidence.HIGH)
        // The opposite of what others are looking for
        window(comparison, OutdoorPreset.CYCLING) shouldBe
            OutdoorWindow(start = hour(30), end = hour(45), confidence = Confidence.HIGH)

        // A calm day has nothing to offer
        window(agreed { point(wind = 7.0, gusts = 12.0) }, OutdoorPreset.WATER_WIND).shouldBeNull()
        window(agreed { point(wind = 7.0, gusts = 12.0) }, OutdoorPreset.GENERAL).shouldNotBeNull()
    }

    @Test
    fun `water and wind window prefers steady wind to a longer gusty day`() {
        // Gusty all day today, steady for 10 hours tomorrow
        val comparison = agreed {
            when (it) {
                in 0..23 -> point(wind = 25.0, gusts = 45.0)
                in 34..43 -> point(wind = 25.0, gusts = 31.0)
                else -> point(wind = 6.0, gusts = 10.0)
            }
        }
        window(comparison, OutdoorPreset.WATER_WIND) shouldBe
            OutdoorWindow(start = hour(34), end = hour(44), confidence = Confidence.HIGH)

        // Gusty wind is better than nothing
        val gusty = agreed { if (it < 24) point(wind = 25.0, gusts = 45.0) else point(wind = 6.0, gusts = 10.0) }
        window(gusty, OutdoorPreset.WATER_WIND) shouldBe
            OutdoorWindow(start = hour(6), end = hour(21), confidence = Confidence.HIGH)
        // Without gusts, wind is suitable, but it can’t be said to be steady
        window(agreed { point(wind = 25.0, gusts = null) }, OutdoorPreset.WATER_WIND).shouldNotBeNull()
    }

    @Test
    fun `water and wind window avoids squalls, storms and rain`() {
        window(agreed { point(wind = 20.0, gusts = 45.0) }, OutdoorPreset.WATER_WIND).shouldBeNull()
        window(agreed { point(wind = 55.0, gusts = 65.0) }, OutdoorPreset.WATER_WIND).shouldBeNull()
        window(agreed { point(wind = 40.0, gusts = 75.0) }, OutdoorPreset.WATER_WIND).shouldBeNull()
        window(agreed { point(wind = 25.0, gusts = 31.0, precipitation = 1.0) }, OutdoorPreset.WATER_WIND)
            .shouldBeNull()
    }

    @Test
    fun `no preset finds a window in the rain, at night, or when models disagree`() {
        // Wind that suits all of them
        val windy = { point(wind = 18.0, gusts = 26.0) }
        val rainy = agreed { windy().copy(precipitation = 1.0) }
        val fair = agreed { windy() }
        val single = compare(hourly("a", 72) { windy() })
        val split = compare(
            hourly("a", 72) { windy() },
            hourly("b", 72) { windy().copy(precipitation = 1.0) }
        )
        val missingWind = agreed { windy().copy(windSpeed = null, windGusts = null) }
        OutdoorPreset.entries.forEach { preset ->
            window(fair, preset) shouldBe OutdoorWindow(start = hour(6), end = hour(21), confidence = Confidence.HIGH)
            window(rainy, preset).shouldBeNull()
            window(single, preset).shouldBeNull()
            window(split, preset).shouldBeNull()
            window(missingWind, preset).shouldBeNull()
            window(compare(), preset).shouldBeNull()
            CompareInsights.findBestOutdoorWindow(fair, preset) { false }.shouldBeNull()
            // A single hour is too short
            CompareInsights.findBestOutdoorWindow(fair, preset) { it == hour(12) }.shouldBeNull()
            CompareInsights.findBestOutdoorWindow(fair, preset) { it == hour(12) || it == hour(13) } shouldBe
                OutdoorWindow(start = hour(12), end = hour(14), confidence = Confidence.HIGH)
        }
    }

    @Test
    fun `windows are in the next 48 hours, and the earliest wins`() {
        // Only suitable on the third day
        val late = agreed { if (it >= 48) point(wind = 18.0, gusts = 26.0) else point(precipitation = 1.0) }
        // The last hours of the second day are at night
        val cut = agreed { if (it >= 44) point(wind = 18.0, gusts = 26.0) else point(precipitation = 1.0) }
        // Two afternoons that are the same
        val twice = agreed {
            if (it % 24 in 13..17) point(wind = 18.0, gusts = 26.0) else point(precipitation = 1.0)
        }
        OutdoorPreset.entries.forEach { preset ->
            window(late, preset).shouldBeNull()
            window(cut, preset).shouldBeNull()
            // Ends with what we look at, even though it goes on
            CompareInsights.findBestOutdoorWindow(cut, preset) { true } shouldBe
                OutdoorWindow(start = hour(44), end = hour(48), confidence = Confidence.HIGH)
            window(twice, preset) shouldBe
                OutdoorWindow(start = hour(13), end = hour(18), confidence = Confidence.HIGH)
        }
    }

    @Test
    fun `window confidence follows the agreement between models`() {
        // 4 °C apart, which is a medium agreement
        val comparison = compare(
            hourly("a", 72) { point(wind = 18.0, gusts = 26.0, temperature = 20.0) },
            hourly("b", 72) { point(wind = 18.0, gusts = 26.0, temperature = 24.0) }
        )
        OutdoorPreset.entries.forEach {
            window(comparison, it) shouldBe
                OutdoorWindow(start = hour(6), end = hour(21), confidence = Confidence.MEDIUM)
        }
    }

    // Image to share

    private object FakeTexts : CompareShareCard.Texts {
        override val appName = "Skysplit"
        override val subtitle = "Compare models"
        override val consensusTitle = "Consensus"
        override val chartTitle = "Next 24 h"
        override val high = "High"
        override val low = "Low"
        override val rain = "Rain"
        override val wind = "Wind"
        override val footer = "Open-Meteo.com"

        override fun temperature(value: Double) = "${value.roundToInt()}°"
        override fun precipitation(value: Double) = String.format(Locale.ROOT, "%.1f mm", value)
        override fun windSpeed(value: Double) = "${(value * 3.6).roundToInt()} km/h"
        override fun uncertainty(temperature: Envelope) = String.format(Locale.ROOT, "±%.1f°", temperature.spread / 2)
        override fun agreement(confidence: Confidence) = when (confidence) {
            Confidence.HIGH -> "High agreement"
            Confidence.MEDIUM -> "Medium agreement"
            Confidence.LOW -> "Low agreement"
        }

        override fun rainOutlook(outlook: RainAgreement) = if (outlook.rainyModels == 0) {
            "Dry for the next 12 h"
        } else {
            "${outlook.rainyModels}/${outlook.totalModels} see rain within 12 h"
        }

        override fun hour(time: Long) = String.format(Locale.ROOT, "%02d:00", ((time - START) / HOUR_IN_MILLIS) % 24)
    }

    /**
     * Samples that are given as they are, including hours without any
     */
    private fun comparisonOf(
        vararg samples: Pair<CompareModel, (hour: Int) -> HourlySample?>,
        hours: Int = 72,
    ): ModelComparison {
        val grid = TimeGrid(START, hours)
        val aligned = samples.associate { (model, sample) -> model.id to List(hours) { sample(it) } }
        return ModelComparison(
            grid = grid,
            samples = aligned,
            consensus = grid.indices.map { index -> ConsensusCalculator.compute(aligned.values.map { it[index] }) }
        )
    }

    private fun card(
        comparison: ModelComparison,
        models: List<CompareModel> = CompareModel.catalog,
        window: String? = null,
    ) = CompareShareCard.create(
        comparison = comparison,
        models = models,
        place = "Lyon",
        timestamp = "18 Jun 2026 · 00:00",
        window = window,
        texts = FakeTexts
    )

    /**
     * Three models, with a shower at 3:00 that ICON doesn’t forecast
     */
    private val threeModels = comparisonOf(
        CompareModel.ECMWF to { HourlySample(18.0 + it, kmh(10.0 + it), precipitation = if (it == 3) 1.2 else 0.0) },
        CompareModel.GFS to { HourlySample(20.0 + it, kmh(30.0), precipitation = if (it == 3) 0.4 else 0.0) },
        CompareModel.ICON to { HourlySample(19.0 - it, kmh(12.0), precipitation = 0.0) }
    )

    @Test
    fun `card has the consensus, the place and when it was made`() {
        val card = card(threeModels, window = "Best cycling window · Today 14:00–18:00")
        card.appName shouldBe "Skysplit"
        card.subtitle shouldBe "Compare models"
        card.place shouldBe "Lyon"
        card.timestamp shouldBe "18 Jun 2026 · 00:00"
        card.consensusTitle shouldBe "Consensus"
        card.footer shouldBe "Open-Meteo.com"
        // Median of 18, 19 and 20, which are 2 °C apart
        card.temperature shouldBe "19°"
        card.confidence shouldBe Confidence.HIGH
        card.agreement shouldBe "±1.0° · High agreement"
        card.rain shouldBe "2/3 see rain within 12 h"
        card.window shouldBe "Best cycling window · Today 14:00–18:00"
        card.columns shouldContainExactly listOf("High", "Low", "Rain", "Wind")
    }

    @Test
    fun `card has a row per displayed model for the next 24 hours`() {
        // Météo-France is selected, but it has nothing here: GEM comes first in the list, and still ends up last
        val comparison = comparisonOf(
            CompareModel.ECMWF to { HourlySample(18.0 + it, kmh(10.0 + it), precipitation = if (it < 4) 0.5 else 0.0) },
            CompareModel.GEM to { HourlySample(if (it == 30) 45.0 else 12.0, kmh(if (it == 30) 90.0 else 20.0)) }
        )
        val card = card(
            comparison,
            models = listOf(CompareModel.ECMWF, CompareModel.METEO_FRANCE, CompareModel.GEM)
        )
        card.rows shouldContainExactly listOf(
            CompareShareCard.Row(
                name = "ECMWF",
                color = CompareModel.ECMWF.darkColor,
                // Hours 0 to 23
                high = "41°",
                low = "18°",
                rain = "2.0 mm",
                wind = "33 km/h"
            ),
            // What happens after 24 hours is not part of it, and there is no rain to add up
            CompareShareCard.Row(
                name = "GEM",
                color = CompareModel.GEM.darkColor,
                high = "12°",
                low = "12°",
                rain = "–",
                wind = "20 km/h"
            )
        )
        card.chart.series.map { it.color } shouldContainExactly
            listOf(CompareModel.ECMWF.darkColor, CompareModel.GEM.darkColor)
    }

    @Test
    fun `card chart has the temperature of each model and rain they agree on`() {
        val chart = card(threeModels).chart
        chart.title shouldBe "Next 24 h"
        // From now to the same hour tomorrow
        chart.size shouldBe 25
        chart.series shouldHaveSize 3
        chart.series.forEach { it.temperatures shouldHaveSize 25 }
        chart.series[0].temperatures.first() shouldBe 18.0
        chart.series[0].temperatures.last() shouldBe 42.0
        chart.series[2].temperatures.last() shouldBe -5.0
        chart.min shouldBe -5.0
        chart.max shouldBe 44.0
        chart.minLabel shouldBe "-5°"
        chart.maxLabel shouldBe "44°"
        // Median of 1.2, 0.4 and 0 mm
        chart.rain shouldHaveSize 25
        chart.rain[3] shouldBe 0.4
        chart.rain.filterIndexed { index, _ -> index != 3 }.forEach { it shouldBe 0.0 }
        chart.hours shouldContainExactly listOf(0 to "00:00", 6 to "06:00", 12 to "12:00", 18 to "18:00", 24 to "00:00")
    }

    @Test
    fun `card says what it does not know`() {
        // Nothing is selected, or nothing was fetched
        val empty = card(compare())
        empty.temperature shouldBe CompareShareCard.MISSING
        empty.confidence.shouldBeNull()
        empty.agreement.shouldBeNull()
        empty.rain.shouldBeNull()
        empty.window.shouldBeNull()
        empty.rows.shouldBeEmpty()
        empty.chart.series.shouldBeEmpty()
        empty.chart.min.shouldBeNull()
        empty.chart.max.shouldBeNull()
        empty.chart.minLabel shouldBe ""
        empty.chart.maxLabel shouldBe ""

        // A single model has nothing to agree with
        val single = card(comparisonOf(CompareModel.ICON to { HourlySample(temperature = 11.4, precipitation = 0.0) }))
        single.temperature shouldBe "11°"
        single.confidence.shouldBeNull()
        single.agreement.shouldBeNull()
        single.rain shouldBe "Dry for the next 12 h"
        single.rows.single() shouldBe CompareShareCard.Row(
            name = "ICON",
            color = CompareModel.ICON.darkColor,
            high = "11°",
            low = "11°",
            rain = "0.0 mm",
            wind = CompareShareCard.MISSING
        )

        // A model that stops after 6 hours, and another one that starts later
        val partial = card(
            comparisonOf(
                CompareModel.GFS to { if (it < 6) HourlySample(10.0 + it, precipitation = 0.1) else null },
                CompareModel.ICON to { if (it >= 30) HourlySample(30.0) else null }
            )
        )
        partial.rows.map { it.name } shouldContainExactly listOf("GFS", "ICON")
        partial.rows[0].high shouldBe "15°"
        partial.rows[0].low shouldBe "10°"
        partial.rows[1] shouldBe CompareShareCard.Row(
            name = "ICON",
            color = CompareModel.ICON.darkColor,
            high = CompareShareCard.MISSING,
            low = CompareShareCard.MISSING,
            rain = CompareShareCard.MISSING,
            wind = CompareShareCard.MISSING
        )
        partial.chart.series[0].temperatures.drop(6).forEach { it.shouldBeNull() }
        partial.chart.series[1].temperatures.forEach { it.shouldBeNull() }
        partial.chart.max shouldBe 15.0
        partial.chart.rain.drop(6).forEach { it.shouldBeNull() }
    }

    @Test
    fun `card agreement follows the spread and rain`() {
        val low = card(
            comparisonOf(
                CompareModel.ECMWF to { HourlySample(10.0, precipitation = 0.0) },
                CompareModel.GFS to { HourlySample(18.0, precipitation = 0.0) }
            )
        )
        low.temperature shouldBe "14°"
        low.confidence shouldBe Confidence.LOW
        low.agreement shouldBe "±4.0° · Low agreement"
        low.rain shouldBe "Dry for the next 12 h"

        // Rain that comes after the next 12 hours is not part of the outlook
        val later = card(
            comparisonOf(
                CompareModel.ECMWF to { HourlySample(10.0, precipitation = if (it == 20) 3.0 else 0.0) },
                CompareModel.GFS to { HourlySample(10.0, precipitation = if (it == 2) 3.0 else 0.0) }
            )
        )
        later.rain shouldBe "1/2 see rain within 12 h"
        later.rows.map { it.rain } shouldContainExactly listOf("3.0 mm", "3.0 mm")
    }

    @Test
    fun `card chart stops where the forecast stops`() {
        val chart = card(
            comparisonOf(CompareModel.GFS to { HourlySample(10.0, precipitation = 0.0) }, hours = 10)
        ).chart
        chart.size shouldBe 10
        chart.series.single().temperatures shouldHaveSize 10
        chart.hours shouldContainExactly listOf(0 to "00:00", 6 to "06:00")
    }

    @Test
    fun `image is 1080 pixels wide and as tall as its content`() {
        val layout = ShareCardLayout.of(rowCount = 5, hasWindow = true)
        layout.width shouldBe 1080
        ShareCardLayout.WIDTH shouldBe 1080
        layout.rows shouldHaveSize 5
        layout.window.shouldNotBeNull()

        // From top to bottom, without overlaps, and inside margins
        layout.sections shouldHaveSize 9 + 5 + 1
        layout.sections.zipWithNext().forEach { (above, below) -> below.top shouldBeGreaterThanOrEqual above.bottom }
        layout.sections.forEach {
            (it in layout.content) shouldBe true
            it.width shouldBeGreaterThan 0f
            it.height shouldBeGreaterThan 0f
        }
        (layout.content in layout.bounds) shouldBe true
        layout.sections.first().top shouldBe ShareCardLayout.PADDING
        layout.sections.last().bottom shouldBe layout.height - ShareCardLayout.PADDING
        // The border is in the margin
        ShareCardLayout.BORDER_INSET shouldBeLessThan ShareCardLayout.PADDING

        // Hours are below the curves, and temperatures on their left
        layout.plot.left shouldBe ShareCardLayout.PADDING + ShareCardLayout.AXIS_WIDTH
        layout.hours.left shouldBe layout.plot.left
        layout.hours.right shouldBe layout.plot.right
        layout.plot.right shouldBe 1080 - ShareCardLayout.PADDING
        layout.rows.forEach { it.height shouldBe ShareCardLayout.ROW_HEIGHT }
    }

    @Test
    fun `image grows with models and with the best window`() {
        val base = ShareCardLayout.of(rowCount = 1, hasWindow = false)
        base.window.shouldBeNull()
        base.sections shouldHaveSize 8 + 1 + 1
        (1..7).map { ShareCardLayout.of(it, hasWindow = false).height }.zipWithNext().forEach { (smaller, larger) ->
            larger - smaller shouldBe ShareCardLayout.ROW_HEIGHT.toInt()
        }
        val withWindow = ShareCardLayout.of(rowCount = 1, hasWindow = true)
        withWindow.height shouldNotBe base.height
        (withWindow.height > base.height) shouldBe true
        // What is above doesn’t move
        withWindow.headline shouldBe base.headline
        withWindow.chartTitle.top shouldBeGreaterThan base.chartTitle.top

        // Nothing to compare yet
        val empty = ShareCardLayout.of(rowCount = 0, hasWindow = false)
        empty.rows.shouldBeEmpty()
        empty.footer.top shouldBeGreaterThan empty.tableHeader.bottom
        // Even with all models, it’s a portrait image that is not too long to be read on a phone
        val full = ShareCardLayout.of(rowCount = 7, hasWindow = true)
        (full.height in 1081..2400) shouldBe true
    }

    @Test
    fun `chart points are inside the plot`() {
        val plot = ShareCardLayout.of(rowCount = 3, hasWindow = false).plot
        ShareCardLayout.xOf(0, 25, plot) shouldBe plot.left
        ShareCardLayout.xOf(24, 25, plot) shouldBe plot.right
        ShareCardLayout.xOf(12, 25, plot) shouldBe (plot.left + plot.right) / 2
        (0..24).map { ShareCardLayout.xOf(it, 25, plot) }.shouldBeStrictlyIncreasing()
        // A single hour
        ShareCardLayout.xOf(0, 1, plot) shouldBe plot.left

        // The warmest at the top
        ShareCardLayout.yOf(-5.0, -5.0, 44.0, plot) shouldBe plot.bottom
        ShareCardLayout.yOf(44.0, -5.0, 44.0, plot) shouldBe plot.top
        ShareCardLayout.yOf(19.5, -5.0, 44.0, plot) shouldBe plot.centerY
        ShareCardLayout.yOf(30.0, -5.0, 44.0, plot) shouldBeLessThan ShareCardLayout.yOf(10.0, -5.0, 44.0, plot)
        // Models that forecast the same temperature all day
        ShareCardLayout.yOf(12.0, 12.0, 12.0, plot) shouldBe plot.centerY
    }

    @Test
    fun `table columns end at the right edge`() {
        val layout = ShareCardLayout.of(rowCount = 3, hasWindow = false)
        val ends = ShareCardLayout.columnEnds(layout.tableHeader)
        ends shouldHaveSize 4
        ends.shouldBeStrictlyIncreasing()
        ends.last() shouldBe layout.tableHeader.right
        // Names of models have the largest part
        (ends.first() - layout.tableHeader.left) shouldBeGreaterThan ends[1] - ends[0]
        // Room for values such as 12.5 mm and 25 km/h
        ends.zipWithNext().forEach { (start, end) -> end - start shouldBeGreaterThanOrEqual 120f }
    }

    @Test
    fun `image is dark, with a color for each level of agreement`() {
        ShareCardRenderer.BACKGROUND shouldBe 0xFF0B0D12.toInt()
        val colors = (Confidence.entries + null).map { ShareCardRenderer.colorOf(it) }
        colors.distinct() shouldHaveSize 4
        colors.forEach { it shouldNotBe ShareCardRenderer.BACKGROUND }
    }

    @Test
    fun `image is written where the file provider can read it`() {
        val external = File("/storage/emulated/0/Android/data/app/cache")
        val internal = File("/data/user/0/app/cache")
        // <external-cache-path path="." />
        CompareShare.fileIn(external, internal) shouldBe File(external, "shared/skysplit-compare.png")
        // <cache-path path="updates/" />, when there is no external storage
        CompareShare.fileIn(null, internal) shouldBe File(internal, "updates/shared/skysplit-compare.png")
        CompareShare.FILE_NAME shouldBe "skysplit-compare.png"
        CompareShare.MIME_TYPE shouldBe "image/png"
    }
}
