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

package org.breezyweather.background.compare

import org.breezyweather.domain.compare.Divergence
import org.breezyweather.domain.compare.DivergenceAlertLog

/**
 * What a notification says about a [Divergence]. It’s only made of text, so that it doesn’t need a device to be tested.
 */
internal data class DivergenceMessage(
    /**
     * Who disagrees with whom, on a single line, such as “Thu 15:00 · ICON 12 mm rain vs ECMWF & GFS dry”
     */
    val summary: String,
    /**
     * What each model says, from the highest to the lowest, such as “ICON: 12 mm”
     */
    val predictions: List<String>,
) {
    /**
     * For when the notification is expanded
     */
    val bigText: String
        get() = (listOf(summary) + predictions).joinToString("\n")

    /**
     * Words of a message, which come from string resources. Each of them is a format string, so that their order can
     * change from a language to another.
     */
    data class Labels(
        /**
         * Wettest model with its amount, then models that stay dry
         */
        val rain: String,
        /**
         * Windiest model with its gusts, then models that stay calm
         */
        val gust: String,
        /**
         * Hottest model with its temperature, then the coldest one
         */
        val temperature: String,
        /**
         * All models of a list but the last one, then the last one
         */
        val listEnd: String,
        /**
         * Number of models that disagree, then number of models
         */
        val modelCount: String,
    )

    companion object {
        /**
         * With more names, the summary would not fit in a line. They are all in [predictions] anyway.
         */
        const val MAX_NAMES = 3

        /**
         * @param time day and hour of [Divergence.time]
         * @param nameOf short name of a model
         * @param format a value having the unit of [Divergence.highestValue], with its unit
         * @param labels words to put around them
         */
        fun create(
            divergence: Divergence,
            time: String,
            nameOf: (modelId: String) -> String,
            format: (value: Double) -> String,
            labels: Labels,
        ): DivergenceMessage {
            val highest = "${nameOf(divergence.highestModelId)} ${format(divergence.highestValue)}"
            val opposing = divergence.opposingModelIds.map(nameOf)
            val statement = when (divergence) {
                is Divergence.Rain -> String.format(
                    labels.rain,
                    highest,
                    opposing.joinOrCount(divergence.dryModels, divergence.totalModels, labels)
                )
                is Divergence.Gust -> String.format(
                    labels.gust,
                    highest,
                    opposing.joinOrCount(divergence.calmModels, divergence.totalModels, labels)
                )
                is Divergence.Temperature -> String.format(
                    labels.temperature,
                    highest,
                    "${nameOf(divergence.lowestModelId)} ${format(divergence.lowestValue)}"
                )
            }
            return DivergenceMessage(
                summary = "$time · $statement",
                predictions = divergence.predictions.map { "${nameOf(it.modelId)}: ${format(it.value)}" }
            )
        }

        /**
         * Such as “ECMWF, GFS & ICON”, or “4 of 6 models” when there are too many of them
         */
        private fun List<String>.joinOrCount(count: Int, total: Int, labels: Labels): String = when {
            isEmpty() || size > MAX_NAMES -> String.format(labels.modelCount, count, total)
            size == 1 -> first()
            else -> String.format(labels.listEnd, dropLast(1).joinToString(", "), last())
        }

        /**
         * A notification replaces the previous one about the same event, instead of being added to it. Other events keep
         * theirs, as they may not have been read yet.
         */
        fun tagOf(divergence: Divergence): String {
            return "${divergence.metric.name}_${Math.floorDiv(divergence.time, DivergenceAlertLog.EVENT_WINDOW)}"
        }
    }
}
