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
     * Those that are only looked for on the device
     */
    private val savedTileJobs = HashMap<String, Job>()

    /**
     * Not on the device, so there is no need to look for them again
     */
    private val unsavedTiles = HashSet<String>()
    private var optionalTiles = emptyList<String>()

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
        requestTiles(requestedTiles, optionalTiles)
        refresh()
    }

    /**
     * Loads these tiles, in this order. Others are no longer needed.
     *
     * @param optionalUrls tiles that are not worth asking servers for, but are taken if they are still on the device:
     * it costs nothing, and they are there at once if they end up being needed
     */
    fun requestTiles(urls: List<String>, optionalUrls: List<String> = emptyList()) {
        requestedTiles = urls
        optionalTiles = optionalUrls
        val requested = urls.toSet()
        val optional = optionalUrls.toSet() - requested
        tileJobs.cancelUnless { it in requested }
        // Including those that are now needed for good, which must be downloaded if they are not on the device
        savedTileJobs.cancelUnless { it in optional }
        failedTiles.retainAll(requested)
        unsavedTiles.retainAll(optional)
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
        optional.forEach { url ->
            if (url in savedTileJobs || url in unsavedTiles || repository.getCachedTile(url) != null) return@forEach
            savedTileJobs[url] = viewModelScope.launch {
                val isLoaded = try {
                    repository.loadTile(url, onlyIfSaved = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ensureActive()
                    false
                }
                if (isLoaded) tileVersion++ else unsavedTiles.add(url)
                savedTileJobs.remove(url)
            }
        }
    }

    private fun HashMap<String, Job>.cancelUnless(isNeeded: (String) -> Boolean) {
        entries.removeAll { (url, job) ->
            (!isNeeded(url)).also { if (it) job.cancel() }
        }
    }

    fun getTile(url: String): Bitmap? = repository.getCachedTile(url)

    /**
     * Whether there is no need to wait, even if some tiles failed
     */
    fun areSettled(urls: List<String>): Boolean = urls.all { it in failedTiles || repository.getCachedTile(it) != null }

    fun areLoaded(urls: List<String>): Boolean = urls.all { repository.getCachedTile(it) != null }

    /**
     * Sends them to the GPU now, rather than when they are displayed for the first time in the middle of the animation
     */
    fun prepareTiles(urls: List<String>) {
        urls.forEach { repository.getCachedTile(it)?.prepareToDraw() }
    }
}
