/*
 * This file is part of Breezy Weather.
 *
 * Breezy Weather is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Breezy Weather is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Breezy Weather. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.background.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import org.breezyweather.common.extensions.workManager
import java.util.concurrent.TimeUnit

/**
 * Syncs with other devices of the user from time to time, so that this one is up to date even if the app is not
 * opened for days
 */
@HiltWorker
class TailscaleSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val syncManager: TailscaleSyncManager,
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        try {
            syncManager.syncAll(isQuiet = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
        }
        // Devices that are off are not a reason to try again sooner
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "TailscaleSync"
        private const val INTERVAL_HOURS = 6L

        /**
         * @param enabled false to stop syncing in the background
         */
        fun schedule(context: Context, enabled: Boolean) {
            if (!enabled) {
                context.workManager.cancelUniqueWork(WORK_NAME)
                return
            }
            context.workManager.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<TailscaleSyncWorker>(INTERVAL_HOURS, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
            )
        }
    }
}
