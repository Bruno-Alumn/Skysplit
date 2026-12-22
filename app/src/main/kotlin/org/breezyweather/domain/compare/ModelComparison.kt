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

import java.util.TimeZone

/**
 * Models aligned on the same hours, with their consensus
 */
data class ModelComparison(
    val grid: TimeGrid,
    /**
     * Samples by model id, in display order. Each list has the size of [grid].
     */
    val samples: Map<String, List<HourlySample?>>,
    /**
     * Has the size of [grid]
     */
    val consensus: List<Consensus>,
) {

    /**
     * Groups hours to get one column every [stepHours] hours
     */
    fun toColumns(stepHours: Int, timeZone: TimeZone): List<Column> {
        return grid.toBlocks(stepHours, timeZone).map { block ->
            val columnSamples = samples.mapValues { (_, hours) ->
                HourlySample.merge(hours.subList(block.first, block.last + 1))
            }
            Column(
                time = grid.timeAt(block.first),
                firstIndex = block.first,
                lastIndex = block.last,
                samples = columnSamples,
                consensus = if (block.first == block.last) {
                    consensus[block.first]
                } else {
                    ConsensusCalculator.compute(columnSamples.values)
                }
            )
        }
    }

    data class Column(
        val time: Long,
        val firstIndex: Int,
        val lastIndex: Int,
        val samples: Map<String, HourlySample?>,
        val consensus: Consensus,
    )

    companion object {
        fun create(forecasts: List<ModelForecast>, grid: TimeGrid): ModelComparison {
            val samples = forecasts.associate { it.modelId to ForecastAligner.align(it, grid) }
            return ModelComparison(
                grid = grid,
                samples = samples,
                consensus = grid.indices.map { index ->
                    ConsensusCalculator.compute(samples.values.map { it[index] })
                }
            )
        }
    }
}
