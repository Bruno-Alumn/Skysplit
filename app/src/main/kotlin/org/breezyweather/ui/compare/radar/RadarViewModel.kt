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

package org.breezyweather.ui.compare.radar

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.breezyweather.domain.radar.RadarTimeline
import org.breezyweather.sources.radar.RadarRepository
import javax.inject.Inject

/**
 * Must only be used from the main thread
 */
@HiltViewModel
internal class RadarViewModel @Inject constructor(
    private val repository: RadarRepository,
) : ViewModel() {

    /**
     * Null if it’s not loaded yet, or if it failed
     */
    var timeline by mutableStateOf<RadarTimeline?>(null)
        private set
    var hasTimelineError by mutableStateOf(false)
        private set
    private var timelineJob: Job? = null

    /**
     * Changes each time a tile is available
     */
    var tileVersion by mutableIntStateOf(0)
        private set
    var hasTileError by mutableStateOf(false)
        private set
    private val tileJobs = HashMap<String, Job>()
    private val failedTiles = HashSet<String>()
    private var requestedTiles = emptyList<String>()

    /**
     * There is a new image every 10 minutes. The current ones are kept if it fails.
     */
    fun refresh() {
        if (timelineJob?.isActive == true) return
        hasTimelineError = false
        timelineJob = viewModelScope.launch {
            try {
                timeline = repository.getTimeline()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                hasTimelineError = true
            }
        }
    }

    fun retry() {
        failedTiles.clear()
        requestTiles(requestedTiles)
        refresh()
    }

    /**
     * Loads these tiles, in this order. Others are no longer needed.
     */
    fun requestTiles(urls: List<String>) {
        requestedTiles = urls
        val requested = urls.toSet()
        tileJobs.entries.removeAll { (url, job) ->
            (url !in requested).also { if (it) job.cancel() }
        }
        failedTiles.retainAll(requested)
        hasTileError = failedTiles.isNotEmpty()
        requested.forEach { url ->
            if (url in tileJobs || url in failedTiles || repository.getCachedTile(url) != null) return@forEach
            tileJobs[url] = viewModelScope.launch {
                try {
                    repository.loadTile(url)
                    tileVersion++
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // If it’s no longer needed, or was requested again since then
                    ensureActive()
                    failedTiles.add(url)
                    hasTileError = true
                }
                tileJobs.remove(url)
            }
        }
    }

    fun getTile(url: String): Bitmap? = repository.getCachedTile(url)

    /**
     * Whether there is no need to wait, even if some tiles failed
     */
    fun areSettled(urls: List<String>): Boolean = urls.all { it in failedTiles || repository.getCachedTile(it) != null }
}
