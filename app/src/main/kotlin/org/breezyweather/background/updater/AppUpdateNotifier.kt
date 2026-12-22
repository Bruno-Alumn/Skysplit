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

package org.breezyweather.background.updater

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import org.breezyweather.R
import org.breezyweather.background.receiver.NotificationReceiver
import org.breezyweather.background.updater.model.Release
import org.breezyweather.common.extensions.notificationBuilder
import org.breezyweather.common.extensions.notify
import org.breezyweather.remoteviews.Notifications

internal class AppUpdateNotifier(
    private val context: Context,
) {

    private val notificationBuilder = context.notificationBuilder(Notifications.CHANNEL_APP_UPDATE).apply {
        setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
    }

    /**
     * Call to show notification.
     *
     * @param id id of the notification channel.
     */
    private fun NotificationCompat.Builder.show(id: Int = Notifications.ID_APP_UPDATER) {
        context.notify(id, build())
    }

    fun cancel() {
        NotificationReceiver.dismissNotification(context, Notifications.ID_APP_UPDATER)
    }

    fun promptOldAndroidVersion() {
        with(notificationBuilder) {
            setContentTitle(context.getString(R.string.about_update_check_eol))
            setSmallIcon(android.R.drawable.stat_sys_download_done)
            clearActions()
        }
        notificationBuilder.show()
    }

    @SuppressLint("LaunchActivityFromNotification")
    fun promptUpdate(release: Release) {
        with(notificationBuilder) {
            setContentTitle(context.getString(R.string.notification_app_update_available))
            setContentText(release.version)
            setSmallIcon(android.R.drawable.stat_sys_download_done)
            setContentIntent(getOpenLinkIntent(release.releaseLink))
            setAutoCancel(true)

            clearActions()
            addAction(
                android.R.drawable.stat_sys_download_done,
                context.getString(R.string.action_update),
                // Directly get the APK matching this device when there is one
                release.getDownloadAsset()
                    ?.let { NotificationReceiver.downloadUpdatePendingBroadcast(context, release, it) }
                    ?: getOpenLinkIntent(release.releaseLink)
            )
        }
        notificationBuilder.show()
    }

    /**
     * @param progress percentage, or null if unknown
     */
    fun buildProgress(version: String, progress: Int?): Notification {
        return context.notificationBuilder(Notifications.CHANNEL_APP_UPDATE) {
            setContentTitle(context.getString(R.string.notification_app_update_downloading, version))
            setSmallIcon(android.R.drawable.stat_sys_download)
            setProgress(100, progress ?: 0, progress == null)
            setCategory(NotificationCompat.CATEGORY_PROGRESS)
            setOngoing(true)
            setOnlyAlertOnce(true)
            setSilent(true)
            // Otherwise, Android waits for 10 seconds, and the download would already be over
            setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        }.build()
    }

    fun showProgress(version: String, progress: Int?) {
        context.notify(Notifications.ID_APP_UPDATE_DOWNLOAD, buildProgress(version, progress))
    }

    /**
     * The user may have left the app since the beginning of the download
     */
    fun promptInstall(version: String, installIntent: Intent) {
        showResult(
            title = context.getString(R.string.notification_app_update_downloaded, version),
            text = context.getString(R.string.notification_app_update_install),
            intent = PendingIntent.getActivity(
                context,
                Notifications.ID_APP_UPDATE_DOWNLOAD,
                installIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
    }

    fun showDownloadError(version: String, releaseLink: String) {
        showResult(
            title = context.getString(R.string.notification_app_update_error, version),
            text = context.getString(R.string.notification_app_update_open_browser),
            intent = getOpenLinkIntent(releaseLink)
        )
    }

    private fun showResult(title: String, text: String, intent: PendingIntent) {
        // The other one is removed at the end of the job
        with(notificationBuilder) {
            setContentTitle(title)
            setContentText(text)
            setSmallIcon(android.R.drawable.stat_sys_download_done)
            setContentIntent(intent)
            setAutoCancel(true)
            clearActions()
        }
        notificationBuilder.show()
    }

    private fun getOpenLinkIntent(link: String): PendingIntent {
        return PendingIntent.getActivity(
            context,
            link.hashCode(),
            Intent(Intent.ACTION_VIEW, link.toUri()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
