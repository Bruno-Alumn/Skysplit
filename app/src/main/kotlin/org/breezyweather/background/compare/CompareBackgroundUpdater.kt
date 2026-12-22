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

import android.content.Context
import breezyweather.domain.location.model.Location
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.breezyweather.domain.compare.DivergenceDetector
import org.breezyweather.domain.settings.SettingsManager
import org.breezyweather.remoteviews.presenters.ConsensusWidgetIMP
import org.breezyweather.sources.compare.AccuracyRepository
import org.breezyweather.ui.compare.CompareDataLoader
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.CompareUnits
import org.breezyweather.ui.compare.compareCoordinates
import java.util.TimeZone
import javax.inject.Inject

/**
 * What has to be done with the comparison when weather is updated in background
 */
class CompareBackgroundUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dataLoader: CompareDataLoader,
    private val accuracyRepository: AccuracyRepository,
) {
    /**
     * Never throws: everything else must still work if it fails
     *
     * @param updated locations that were just updated, with their weather
     */
    suspend fun onWeatherUpdated(updated: List<Location>) {
        try {
            withTimeoutOrNull(TIMEOUT) {
                // Does nothing for places where models were not compared recently
                updated.filter { it.isUsable }.forEach {
                    accuracyRepository.record(it, onlyIfCompared = true)
                    accuracyRepository.verify(it.compareCoordinates)
                }
                updateFirstLocation()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * Only fetches forecasts if they are used by something
     */
    private suspend fun updateFirstLocation() {
        val notifier = DivergenceNotifier(context)
        val canNotify = SettingsManager.getInstance(context).isDivergencePushEnabled && notifier.canNotify()
        val isWidgetInUse = ConsensusWidgetIMP.isInUse(context)
        if (!canNotify && !isWidgetInUse) return

        val location = dataLoader.getFirstLocation()?.takeIf { it.isUsable } ?: return
        dataLoader.refresh(location)
        if (canNotify) checkDivergence(location, notifier)
        if (isWidgetInUse) ConsensusWidgetIMP.requestUpdate(context)
    }

    private suspend fun checkDivergence(location: Location, notifier: DivergenceNotifier) {
        val settings = SettingsManager.getInstance(context)
        val data = dataLoader.load(location)
        val now = System.currentTimeMillis()
        val log = settings.divergenceAlertLog
        val divergence = log.getNextAlert(
            latitude = location.latitude,
            longitude = location.longitude,
            divergences = DivergenceDetector.detect(data.comparison, location.timeZone, settings.divergenceSensitivity),
            now = now,
            // The one of the device, as it’s about not waking up the user
            timeZone = TimeZone.getDefault()
        ) ?: return
        notifier.notify(
            data = data,
            divergence = divergence,
            formatter = CompareFormatter(context, location, CompareUnits(context, settings))
        )
        settings.divergenceAlertLog = log.plus(location.latitude, location.longitude, divergence, now)
    }

    companion object {
        private const val TIMEOUT = 45_000L
    }
}
