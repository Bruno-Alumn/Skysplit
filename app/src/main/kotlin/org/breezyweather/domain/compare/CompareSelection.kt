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

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Models selected by the user
 *
 * @param read returns the value given to [write] the last time, or null if there was none
 */
class CompareSelection(
    read: () -> String?,
    private val write: (String) -> Unit,
) {
    private val _modelIds = MutableStateFlow(fromValue(read()))
    val modelIds: StateFlow<Set<String>> = _modelIds.asStateFlow()

    /**
     * @param available models the user can choose from at the moment
     * @return false if it’s the last available model that is still selected, as there must be at least one
     */
    @Synchronized
    fun toggle(modelId: String, available: Collection<String>): Boolean {
        val current = _modelIds.value
        val updated = if (modelId in current) current - modelId else current + modelId
        if (updated.none { it in available }) return false
        _modelIds.value = updated
        write(toValue(updated))
        return true
    }

    /**
     * For what comes from another device of the user, where other models may be available
     *
     * @return false if nothing changed: there must be at least one model, and they may already be the selected ones
     */
    @Synchronized
    fun replace(modelIds: Set<String>): Boolean {
        val updated = modelIds.filterTo(LinkedHashSet()) { it in knownIds }
        if (updated.isEmpty() || updated == _modelIds.value) return false
        _modelIds.value = updated
        write(toValue(updated))
        return true
    }

    companion object {
        private const val SEPARATOR = "&"
        private val knownIds = CompareModel.catalog.map { it.id } + CompareModel.PRIMARY_ID

        fun toValue(modelIds: Set<String>): String = knownIds.filter { it in modelIds }.joinToString(SEPARATOR)

        /**
         * Falls back to the default selection if there is nothing valid in [value]
         */
        fun fromValue(value: String?): Set<String> {
            return value?.split(SEPARATOR)
                ?.filterTo(LinkedHashSet()) { it in knownIds }
                ?.takeIf { it.isNotEmpty() }
                ?: CompareModel.defaultSelection
        }
    }
}
