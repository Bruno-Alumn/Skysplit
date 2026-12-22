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

package org.breezyweather.background.updater.interactor

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import org.breezyweather.background.updater.data.ReleaseService
import org.breezyweather.background.updater.model.Release
import org.breezyweather.background.updater.model.ReleaseVersion
import org.breezyweather.domain.settings.SettingsManager
import retrofit2.HttpException
import java.util.Date
import javax.inject.Inject
import kotlin.time.Duration.Companion.days

/**
 * Taken from Mihon
 * Apache License, Version 2.0
 *
 * https://github.com/mihonapp/mihon/blob/aa498360db90350f2642e6320dc55e7d474df1fd/domain/src/main/java/tachiyomi/domain/release/interactor/GetApplicationRelease.kt
 */
class GetApplicationRelease @Inject constructor(
    @ApplicationContext val context: Context,
    val service: ReleaseService,
) {

    suspend fun await(
        arguments: Arguments,
    ): Result {
        val now = Date().time

        val lastChecked = SettingsManager.getInstance(context).appUpdateCheckLastTimestamp

        // Limit checks to once every day at most
        // (a date in the future means that the clock was changed, so it can’t be trusted)
        if (!arguments.forceCheck && now in lastChecked..<lastChecked + 1.days.inWholeMilliseconds) {
            return Result.NoNewUpdate
        }

        val release = try {
            service.latest(arguments.org, arguments.repository)
        } catch (e: HttpException) {
            // GitHub returns a 404 when nothing has been released yet
            if (e.code() != 404) throw e
            null
        }

        SettingsManager.getInstance(context).appUpdateCheckLastTimestamp = now

        if (release == null) return Result.NoNewUpdate

        // Check if latest version is different from current version
        val isNewVersion = ReleaseVersion.isNewer(
            currentVersion = arguments.versionName,
            latestVersion = release.version
        )
        return when {
            isNewVersion -> Result.NewUpdate(release)
            else -> Result.NoNewUpdate
        }
    }

    data class Arguments(
        val versionName: String,
        val org: String,
        val repository: String,
        val forceCheck: Boolean = false,
    )

    sealed interface Result {
        data class NewUpdate(val release: Release) : Result
        data object NoNewUpdate : Result
        data object OsTooOld : Result
        data object UnsupportedFeature : Result
    }
}
