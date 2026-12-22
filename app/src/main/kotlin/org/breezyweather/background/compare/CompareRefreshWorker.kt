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
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import org.breezyweather.common.extensions.workManager
import org.breezyweather.remoteviews.presenters.ConsensusWidgetIMP
import org.breezyweather.ui.compare.CompareDataLoader

/**
 * Updates models for the widget, when the user asks for it or when there is nothing to display
 */
@HiltWorker
class CompareRefreshWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters,
    private val dataLoader: CompareDataLoader,
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        if (inputData.getBoolean(KEY_ONLY_IF_MISSING, false)) {
            val location = dataLoader.getFirstLocation()
            if (location == null || dataLoader.isCached(location)) return Result.success()
        }
        try {
            dataLoader.getFirstLocation()?.let { dataLoader.refresh(it, force = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            // Also when it failed, to show that it’s over
            ConsensusWidgetIMP.requestUpdate(context)
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "CompareRefresh"
        private const val WORK_NAME_IF_MISSING = "CompareRefreshIfMissing"
        private const val KEY_ONLY_IF_MISSING = "only_if_missing"

        /**
         * Doesn’t wait for the network: the widget must not look like it’s being updated for hours
         */
        fun start(context: Context) {
            context.workManager.enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<CompareRefreshWorker>().build()
            )
        }

        /**
         * When the first location is replaced, there may be no forecast for the new one yet
         */
        fun startIfMissing(context: Context) {
            context.workManager.enqueueUniqueWork(
                WORK_NAME_IF_MISSING,
                // The first location may change again in the meantime
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<CompareRefreshWorker>()
                    .setInputData(workDataOf(KEY_ONLY_IF_MISSING to true))
                    .build()
            )
        }
    }
}
