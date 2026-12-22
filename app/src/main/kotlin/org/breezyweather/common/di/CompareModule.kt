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

package org.breezyweather.common.di

import android.app.Application
import android.os.SystemClock
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.breezyweather.BreezyWeather
import org.breezyweather.domain.compare.CompareSelection
import org.breezyweather.domain.settings.SettingsManager
import org.breezyweather.remoteviews.presenters.ConsensusWidgetIMP
import org.breezyweather.sources.SourceManager
import org.breezyweather.sources.compare.AccuracyRepository
import org.breezyweather.sources.compare.AccuracyStore
import org.breezyweather.sources.compare.CompareRepository
import org.breezyweather.sources.compare.ForecastDiskCache
import org.breezyweather.sources.compare.HttpModelForecastFetcher
import org.breezyweather.sources.compare.HttpObservationFetcher
import org.breezyweather.sources.radar.RadarRepository
import org.breezyweather.sources.radar.RadarTileDiskCache
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@InstallIn(SingletonComponent::class)
@Module
class CompareModule {

    @Provides
    @Singleton
    fun provideCompareRepository(
        app: Application,
        fetcher: HttpModelForecastFetcher,
        accuracyRepository: AccuracyRepository,
    ): CompareRepository {
        return CompareRepository(
            fetcher = fetcher,
            diskCache = ForecastDiskCache(
                directory = File(app.cacheDir, "compare"),
                maxAge = CompareRepository.MAX_AGE,
                clock = System::currentTimeMillis
            ),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            ioDispatcher = Dispatchers.IO,
            clock = System::currentTimeMillis,
            onUpdated = { coordinates, forecasts ->
                ConsensusWidgetIMP.requestUpdate(app)
                accuracyRepository.record(coordinates, forecasts)
                accuracyRepository.verify(coordinates)
            }
        )
    }

    @Provides
    @Singleton
    fun provideAccuracyRepository(app: Application, fetcher: HttpObservationFetcher): AccuracyRepository {
        return AccuracyRepository(
            fetcher = fetcher,
            store = AccuracyStore(
                directory = File(app.filesDir, "accuracy"),
                clock = System::currentTimeMillis
            ),
            ioDispatcher = Dispatchers.IO,
            clock = System::currentTimeMillis
        )
    }

    /**
     * Has its own HTTP client, and its own cache: there are hundreds of tiles, which would evict everything else from
     * the cache of other requests
     */
    @Provides
    @Singleton
    fun provideRadarRepository(app: Application): RadarRepository {
        val cacheDir = app.cacheDir
        // Up to 40 MB that nothing reads anymore
        CoroutineScope(Dispatchers.IO).launch { deleteLegacyRadarCache(cacheDir) }
        return RadarRepository(
            client = createRadarClient(),
            userAgent = { BreezyWeather.instance.userAgent },
            clock = SystemClock::elapsedRealtime,
            tileCache = createRadarTileCache(cacheDir)
        )
    }

    @Provides
    @Singleton
    fun provideCompareSelection(app: Application): CompareSelection {
        val settings = SettingsManager.getInstance(app)
        return CompareSelection(
            read = { settings.compareModels },
            write = { settings.compareModels = it }
        )
    }
}

/**
 * Tiles are only kept once on the device, by [RadarTileDiskCache]: it knows how long each kind of tile is valid, which
 * a cache of HTTP responses would only duplicate.
 */
internal fun createRadarClient(): OkHttpClient {
    return OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
}

internal fun createRadarTileCache(cacheDir: File): RadarTileDiskCache {
    return RadarTileDiskCache(
        directory = File(cacheDir, RadarTileDiskCache.DIRECTORY_NAME),
        maxSize = RadarTileDiskCache.MAX_SIZE,
        clock = System::currentTimeMillis
    )
}

/**
 * Tiles used to be kept a second time by the HTTP client, in this directory
 */
internal fun deleteLegacyRadarCache(cacheDir: File) {
    File(cacheDir, LEGACY_RADAR_CACHE_DIRECTORY).deleteRecursively()
}

internal const val LEGACY_RADAR_CACHE_DIRECTORY = "radar"

/**
 * For views, which can’t be injected
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface CompareEntryPoint {
    fun compareRepository(): CompareRepository
    fun compareSelection(): CompareSelection
    fun sourceManager(): SourceManager
}
