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
package org.breezyweather.domain.compare

/**
 * What models say about a day
 */
data class DayOutlook(
    val day: TimeGrid.DayRange,
    /**
     * Lowest temperature of the day, according to each model
     */
    val low: Envelope,
    /**
     * Highest temperature of the day, according to each model
     */
    val high: Envelope,
    val rain: RainAgreement?,
    /**
     * Median of the daily totals, in mm
     */
    val precipitation: Double?,
    /**
     * Null if there are less than two models to compare
     */
    val confidence: Confidence?,
)

object DailyOutlook {

    /**
     * Models don’t all go as far as the others. The warmest hour of half a day is not the high of that day, so a model
     * needs most of the hours to count.
     */
    private const val MIN_COVERAGE = 0.75

    /**
     * @param days see [TimeGrid.toDays]. The first one is what is left of today.
     * @return days for which there is at least one model
     */
    fun create(comparison: ModelComparison, days: List<TimeGrid.DayRange>): List<DayOutlook> = days.mapNotNull { day ->
        val samples = comparison.samples.values.map { it.subList(day.firstIndex, day.lastIndex + 1) }
        val temperatures = samples.mapNotNull { hours -> hours.valuesOfDay { it.temperature } }
        val low = ConsensusCalculator.envelopeOf(temperatures.map { it.min() }) ?: return@mapNotNull null
        val high = ConsensusCalculator.envelopeOf(temperatures.map { it.max() }) ?: return@mapNotNull null
        val rain = ConsensusCalculator.rainAgreementOf(
            samples.mapNotNull { hours -> hours.valuesOfDay { it.rainAmount }?.max() }
        )
        DayOutlook(
            day = day,
            low = low,
            high = high,
            rain = rain,
            precipitation = ConsensusCalculator.envelopeOf(
                samples.mapNotNull { hours -> hours.valuesOfDay { it.precipitation }?.sum() }
            )?.median,
            confidence = listOfNotNull(
                ConsensusCalculator.confidenceOf(low, rain),
                ConsensusCalculator.confidenceOf(high, rain)
            ).minOrNull()
        )
    }

    private fun List<HourlySample?>.valuesOfDay(value: (HourlySample) -> Double?): List<Double>? {
        return mapNotNull { sample -> sample?.let(value) }
            .takeIf { it.isNotEmpty() && it.size >= size * MIN_COVERAGE }
    }
}
