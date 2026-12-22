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

package org.breezyweather.sources.compare

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.breezyweather.domain.compare.AccuracyEngine
import org.breezyweather.domain.compare.AccuracyHistory
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * One file per place. Unlike forecasts, it can’t be downloaded again, so it must not be in the cache directory.
 * Methods are blocking
 */
class AccuracyStore(
    private val directory: File,
    private val clock: () -> Long,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun read(coordinates: CompareCoordinates): AccuracyHistory {
        val file = fileFor(coordinates)
        return try {
            if (!file.exists()) AccuracyHistory() else json.decodeFromString(file.readText())
        } catch (_: IOException) {
            AccuracyHistory()
        } catch (_: SerializationException) {
            AccuracyHistory()
        } catch (_: IllegalArgumentException) {
            AccuracyHistory()
        }
    }

    fun write(coordinates: CompareCoordinates, history: AccuracyHistory) {
        try {
            directory.mkdirs()
            // Avoid leaving a truncated file if the process is killed
            val temporaryFile = File.createTempFile("accuracy", ".tmp", directory)
            temporaryFile.writeText(json.encodeToString(AccuracyHistory.serializer(), history))
            if (!temporaryFile.renameTo(fileFor(coordinates))) temporaryFile.delete()
        } catch (_: IOException) {
            // No space left. We still have it in memory.
        }
    }

    /**
     * Removes places for which nothing happened for so long that everything in the file is outdated
     */
    fun prune() {
        directory.listFiles()?.forEach { file ->
            if (clock() - file.lastModified() > AccuracyEngine.WINDOW_IN_DAYS * 86_400_000L) file.delete()
        }
    }

    private fun fileFor(coordinates: CompareCoordinates) = File(directory, "${keyOf(coordinates)}.json")

    companion object {
        /**
         * About 10 km. Accuracy of models is the same in the whole city, and the current position changes all the time.
         */
        fun keyOf(coordinates: CompareCoordinates): String {
            // Avoid having both 0.0 and -0.0
            fun format(value: Double) = String.format(Locale.ROOT, "%.1f", Math.round(value * 10) / 10.0 + 0.0)
            return "${format(coordinates.latitude)}_${format(coordinates.longitude)}"
        }
    }
}
