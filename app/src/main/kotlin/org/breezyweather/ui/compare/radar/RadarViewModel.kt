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

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.core.content.edit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.breezyweather.domain.radar.RadarTimeline
import org.breezyweather.sources.radar.RadarRepository
import javax.inject.Inject

/**
 * What the user chose on the radar, which is still there the next time the app is launched
 */
internal class RadarPreferences(
    private val store: Store,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        SharedPreferencesStore(context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE))
    )

    /**
     * Where values are kept
     */
    interface Store {
        fun getBoolean(key: String, defaultValue: Boolean): Boolean
        fun putBoolean(key: String, value: Boolean)
        fun getInt(key: String, defaultValue: Int): Int
        fun putInt(key: String, value: Int)
    }

    private class SharedPreferencesStore(
        private val preferences: SharedPreferences,
    ) : Store {
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = try {
            preferences.getBoolean(key, defaultValue)
        } catch (_: ClassCastException) {
            // Something else was saved with this name
            defaultValue
        }

        override fun putBoolean(key: String, value: Boolean) = preferences.edit { putBoolean(key, value) }

        override fun getInt(key: String, defaultValue: Int): Int = try {
            preferences.getInt(key, defaultValue)
        } catch (_: ClassCastException) {
            defaultValue
        }

        override fun putInt(key: String, value: Int) = preferences.edit { putInt(key, value) }
    }

    /**
     * Whether wind is drawn above the map
     */
    var isWindVisible: Boolean
        get() = store.getBoolean(KEY_WIND_VISIBLE, true)
        set(value) = store.putBoolean(KEY_WIND_VISIBLE, value)

    /**
     * One of [SPEEDS], whatever was saved
     */
    var playbackSpeed: Int
        get() = store.getInt(KEY_PLAYBACK_SPEED, DEFAULT_SPEED).takeIf { it in SPEEDS } ?: DEFAULT_SPEED
        set(value) = store.putInt(KEY_PLAYBACK_SPEED, value.takeIf { it in SPEEDS } ?: DEFAULT_SPEED)

    companion object {
        /**
         * How many times faster than normal the animation can be, in the order they are offered
         */
        val SPEEDS = listOf(1, 2)
        const val DEFAULT_SPEED = 1

        const val FILE_NAME = "radar"
        const val KEY_WIND_VISIBLE = "wind_visible"
        const val KEY_PLAYBACK_SPEED = "playback_speed"

        /**
         * The one that comes after this one, back to the first one after the last one
         */
        fun nextSpeed(speed: Int): Int = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]
    }
}

/**
 * Must only be used from the main thread
 */
@HiltViewModel
internal class RadarViewModel @Inject constructor(
    private val repository: RadarRepository,
    private val preferences: RadarPreferences,
) : ViewModel() {

    private val windVisibility = mutableStateOf(preferences.isWindVisible)

    /**
     * Remembered the next time the app is launched
     */
    var isWindVisible: Boolean
        get() = windVisibility.value
        set(value) {
            windVisibility.value = value
            preferences.isWindVisible = value
        }

    private val speed = mutableIntStateOf(preferences.playbackSpeed)

    /**
     * One of [RadarPreferences.SPEEDS]. Remembered the next time the app is launched.
     */
    var playbackSpeed: Int
        get() = speed.intValue
        set(value) {
            preferences.playbackSpeed = value
            // The one that was kept, if this one can’t be
            speed.intValue = preferences.playbackSpeed
        }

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
