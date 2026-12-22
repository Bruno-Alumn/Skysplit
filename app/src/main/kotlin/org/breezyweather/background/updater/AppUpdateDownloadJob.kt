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

package org.breezyweather.background.updater

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorker
import androidx.lifecycle.Lifecycle
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.breezyweather.BreezyWeather
import org.breezyweather.BuildConfig
import org.breezyweather.background.updater.model.Release
import org.breezyweather.common.extensions.cancelNotification
import org.breezyweather.common.extensions.setForegroundSafely
import org.breezyweather.common.extensions.workManager
import org.breezyweather.remoteviews.Notifications
import java.io.File

/**
 * Downloads the APK of a new version, then asks the user to install it. If anything goes wrong, the release can still be
 * downloaded with a browser.
 */
@HiltWorker
class AppUpdateDownloadJob @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters,
    private val client: OkHttpClient,
) : CoroutineWorker(context, workerParams) {

    private val notifier = AppUpdateNotifier(context)
    private val version = inputData.getString(KEY_VERSION).orEmpty()

    override suspend fun doWork(): Result {
        val link = inputData.getString(KEY_DOWNLOAD_LINK) ?: return Result.failure()
        val releaseLink = inputData.getString(KEY_RELEASE_LINK) ?: return Result.failure()
        val installer = AppUpdateInstaller(context)
        setForegroundSafely()

        try {
            val file = withContext(Dispatchers.IO) {
                val downloader = ApkDownloader(
                    // There is no point in keeping it in the cache as well
                    client = client.newBuilder().cache(null).apply { interceptors().clear() }.build(),
                    directory = File(context.cacheDir, DIRECTORY)
                )
                downloader.download(
                    link = link,
                    // The installed version must not be shared, see the privacy policy
                    userAgent = BuildConfig.GITHUB_REPO,
                    expectedSize = inputData.getLong(KEY_SIZE, 0L).takeIf { it > 0 },
                    expectedDigest = inputData.getString(KEY_DIGEST),
                    onProgress = { notifier.showProgress(version, it) }
                ).also { installer.check(it) }
            }
            notifier.promptInstall(version, installer.getInstallIntent(file))
            // Android doesn’t let us open anything when the user is doing something else
            if (isInForeground()) installer.install(file, releaseLink)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            notifier.showDownloadError(version, releaseLink)
            if (isInForeground()) installer.openInBrowser(releaseLink)
            return Result.failure()
        } finally {
            // Android only does it by itself if it let us start a foreground service
            context.cancelNotification(Notifications.ID_APP_UPDATE_DOWNLOAD)
        }
        return Result.success()
    }

    private fun isInForeground(): Boolean {
        return BreezyWeather.instance.topActivity?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_APP_UPDATE_DOWNLOAD,
            notifier.buildProgress(version, progress = null),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
        )
    }

    companion object {
        /**
         * Must match provider_paths.xml
         */
        private const val DIRECTORY = "updates"
        private const val WORK_NAME = "AppUpdateDownload"

        internal const val KEY_VERSION = "version"
        internal const val KEY_RELEASE_LINK = "release_link"
        internal const val KEY_DOWNLOAD_LINK = "download_link"
        internal const val KEY_SIZE = "size"
        internal const val KEY_DIGEST = "digest"

        /**
         * Opens the release in the browser if there is no APK for this device, or if notifications are disabled: nothing
         * would tell the user that it’s being downloaded, nor that it’s ready
         */
        fun start(context: Context, release: Release) {
            val asset = release.getDownloadAsset()
            if (asset == null || !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                AppUpdateInstaller(context).openInBrowser(release.releaseLink)
            } else {
                start(context, release.version, release.releaseLink, asset)
            }
        }

        internal fun start(context: Context, version: String, releaseLink: String, asset: Release.Asset) {
            // The result must be a new notification, as Android may ignore updates when there are too many of them
            context.cancelNotification(Notifications.ID_APP_UPDATER)
            context.workManager.enqueueUniqueWork(
                WORK_NAME,
                // Already being downloaded
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<AppUpdateDownloadJob>()
                    .setInputData(
                        workDataOf(
                            KEY_VERSION to version,
                            KEY_RELEASE_LINK to releaseLink,
                            KEY_DOWNLOAD_LINK to asset.downloadLink,
                            KEY_SIZE to asset.size,
                            KEY_DIGEST to asset.digest
                        )
                    )
                    .build()
            )
        }
    }
}
