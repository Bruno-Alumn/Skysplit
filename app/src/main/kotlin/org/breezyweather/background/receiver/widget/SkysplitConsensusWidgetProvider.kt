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

package org.breezyweather.background.receiver.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import org.breezyweather.BuildConfig
import org.breezyweather.background.compare.CompareRefreshWorker
import org.breezyweather.remoteviews.presenters.ConsensusWidgetIMP
import org.breezyweather.ui.compare.CompareDataLoader
import javax.inject.Inject

@AndroidEntryPoint
class SkysplitConsensusWidgetProvider : AppWidgetProvider() {

    @Inject
    lateinit var dataLoader: CompareDataLoader

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            launch {
                try {
                    // Before the worker, which hides the progress indicator once it’s done
                    updateViews(context, isRefreshing = true)
                } finally {
                    // Even if what we have could not be displayed: new forecasts may fix it
                    CompareRefreshWorker.start(context)
                }
            }
        }
    }

    /**
     * The first widget was added: forecasts may never have been fetched.
     */
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        CompareRefreshWorker.start(context)
    }

    /**
     * Only displays what we have. It must not start a worker: WorkManager may enable or disable its receivers, after
     * which Android updates widgets again.
     */
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        launch { updateViews(context, isRefreshing = false) }
    }

    private suspend fun updateViews(context: Context, isRefreshing: Boolean) {
        ConsensusWidgetIMP.updateWidgetView(
            context = context,
            data = dataLoader.getFirstLocation()?.let { dataLoader.load(it) },
            isRefreshing = isRefreshing
        )
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun launch(block: suspend () -> Unit) {
        // Without it, the process could be killed before the end
        val pendingResult: PendingResult? = goAsync()
        GlobalScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                pendingResult?.finish()
            }
        }
    }

    /**
     * The widget was resized, or the device was folded or rotated: what is displayed depends on the size
     */
    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        onUpdate(context, appWidgetManager, intArrayOf(appWidgetId))
    }

    companion object {
        const val ACTION_REFRESH = "${BuildConfig.APPLICATION_ID}.CONSENSUS_WIDGET_REFRESH"
    }
}
