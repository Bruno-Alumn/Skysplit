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
import org.breezyweather.domain.compare.ModelForecast
import java.io.File
import java.io.IOException

/**
 * One file per location and model
 * Methods are blocking
 */
class ForecastDiskCache(
    private val directory: File,
    private val maxAge: Long,
    private val clock: () -> Long,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun read(coordinates: CompareCoordinates, modelId: String): ModelForecast? {
        val file = fileFor(coordinates, modelId)
        return try {
            if (!file.exists()) return null
            json.decodeFromString<ModelForecast>(file.readText())
                .takeIf { it.modelId == modelId && it.fetchedAt in clock() - maxAge..clock() }
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            // Corrupted, or from an older version of the app. It will be replaced on next update.
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun write(coordinates: CompareCoordinates, forecast: ModelForecast) {
        try {
            directory.mkdirs()
            // Avoid leaving a truncated file if the process is killed
            val temporaryFile = File.createTempFile("forecast", ".tmp", directory)
            temporaryFile.writeText(json.encodeToString(ModelForecast.serializer(), forecast))
            if (!temporaryFile.renameTo(fileFor(coordinates, forecast.modelId))) temporaryFile.delete()
        } catch (_: IOException) {
            // No space left. We still have it in memory.
        }
    }

    /**
     * Removes forecasts that are too old to be used, such as those of removed locations
     */
    fun prune() {
        directory.listFiles()?.forEach { file ->
            if (clock() - file.lastModified() > maxAge) file.delete()
        }
    }

    private fun fileFor(coordinates: CompareCoordinates, modelId: String): File {
        return File(directory, "${coordinates.key}_$modelId.json")
    }
}
