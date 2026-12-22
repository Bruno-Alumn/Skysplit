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

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import org.breezyweather.BuildConfig
import org.breezyweather.common.extensions.getUriCompat
import java.io.File
import java.io.IOException

/**
 * Android always asks the user to confirm, and refuses APKs that are not signed with the same key as this app
 */
internal class AppUpdateInstaller(
    private val context: Context,
) {
    /**
     * @throws IOException if it’s not a newer version of this app
     */
    fun check(file: File) {
        val info = context.packageManager.getPackageArchiveInfo(file.path, 0) ?: throw IOException("Not an APK")
        if (info.packageName != context.packageName) throw IOException("Not this app: ${info.packageName}")
        if (PackageInfoCompat.getLongVersionCode(info) <= BuildConfig.VERSION_CODE) {
            throw IOException("Not a newer version: ${info.versionName}")
        }
    }

    fun getInstallIntent(file: File): Intent = getInstallIntent(file, Intent.ACTION_VIEW)

    private fun getInstallIntent(file: File, action: String) = Intent(action).apply {
        setDataAndType(file.getUriCompat(context), "application/vnd.android.package-archive")
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
    }

    /**
     * @param releaseLink opened in the browser if no app can install it
     */
    fun install(file: File, releaseLink: String) {
        @Suppress("DEPRECATION")
        val isStarted = start(getInstallIntent(file)) ||
            start(getInstallIntent(file, Intent.ACTION_INSTALL_PACKAGE))
        if (!isStarted) openInBrowser(releaseLink)
    }

    fun openInBrowser(link: String): Boolean {
        return start(Intent(Intent.ACTION_VIEW, link.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun start(intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
