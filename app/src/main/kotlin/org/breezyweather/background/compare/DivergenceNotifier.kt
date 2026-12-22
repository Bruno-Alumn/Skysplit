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

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.TaskStackBuilder
import androidx.core.content.ContextCompat
import org.breezyweather.R
import org.breezyweather.common.extensions.notificationBuilder
import org.breezyweather.common.extensions.notify
import org.breezyweather.common.utils.helpers.IntentHelper
import org.breezyweather.domain.compare.Divergence
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.location.model.getPlace
import org.breezyweather.remoteviews.Notifications
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter

internal class DivergenceNotifier(
    private val context: Context,
) {
    /**
     * An alert must not be considered as sent if nobody could see it
     */
    fun canNotify(): Boolean {
        val notificationManager = NotificationManagerCompat.from(context)
        val hasPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        return hasPermission &&
            notificationManager.areNotificationsEnabled() &&
            notificationManager.getNotificationChannelCompat(Notifications.CHANNEL_DIVERGENCE)
                ?.importance != NotificationManagerCompat.IMPORTANCE_NONE
    }

    fun notify(data: CompareData, divergence: Divergence, formatter: CompareFormatter) {
        val names = data.models.associate { it.id to it.shortName }
        val time = context.getString(
            R.string.compare_day_and_time,
            formatter.day(divergence.time, data.dayOffsetAt(divergence.time)),
            formatter.time(divergence.time)
        )
        val highestName = names[divergence.highestModelId].orEmpty()
        val highestValue = formatter.measure(divergence.metric, divergence.highestValue)
        val (title, text) = when (divergence) {
            is Divergence.Rain -> context.getString(R.string.divergence_rain_title, time) to
                context.getString(
                    R.string.divergence_rain_text,
                    highestName,
                    highestValue,
                    "${divergence.dryModels}/${divergence.totalModels}"
                )
            is Divergence.Temperature -> context.getString(R.string.divergence_temperature_title, time) to
                context.getString(
                    R.string.divergence_temperature_text,
                    highestName,
                    highestValue,
                    names[divergence.lowestModelId].orEmpty(),
                    formatter.measure(divergence.metric, divergence.lowestValue)
                )
        }

        // Another event must not replace it if it was not read yet
        val tag = "${divergence.metric.name}_${divergence.time}"
        val notification = context.notificationBuilder(Notifications.CHANNEL_DIVERGENCE) {
            setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            setSmallIcon(R.drawable.ic_compare)
            setContentTitle(title)
            setContentText(text)
            setStyle(NotificationCompat.BigTextStyle().bigText(text))
            setSubText(data.location.getPlace(context))
            setCategory(NotificationCompat.CATEGORY_EVENT)
            setAutoCancel(true)
            setContentIntent(getContentIntent(data, divergence, requestCode = tag.hashCode()))
            // Useless once it’s over
            setTimeoutAfter((divergence.period.last + HOUR_IN_MILLIS - System.currentTimeMillis()).coerceAtLeast(1L))
        }.build()
        context.notify(Notifications.ID_DIVERGENCE, notification, tag)
    }

    /**
     * Going back leads to the main screen
     */
    private fun getContentIntent(data: CompareData, divergence: Divergence, requestCode: Int): PendingIntent? {
        return TaskStackBuilder.create(context)
            .addNextIntent(IntentHelper.buildMainActivityIntent(data.location).setPackage(context.packageName))
            .addNextIntent(
                IntentHelper.buildCompareActivityIntent(
                    context = context,
                    formattedId = data.location.formattedId,
                    focusTime = divergence.time,
                    focusMetric = divergence.metric
                )
            )
            .getPendingIntent(
                requestCode,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
    }
}
