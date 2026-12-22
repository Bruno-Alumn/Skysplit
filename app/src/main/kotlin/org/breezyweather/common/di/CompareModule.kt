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
import okhttp3.Cache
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
     * Has its own HTTP client: there are hundreds of tiles, which would evict everything else from the cache
     */
    @Provides
    @Singleton
    fun provideRadarRepository(app: Application): RadarRepository {
        return RadarRepository(
            client = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .cache(Cache(File(app.cacheDir, "radar"), 40L * 1024 * 1024))
                .build(),
            userAgent = { BreezyWeather.instance.userAgent },
            clock = SystemClock::elapsedRealtime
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
 * For views, which can’t be injected
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface CompareEntryPoint {
    fun compareRepository(): CompareRepository
    fun compareSelection(): CompareSelection
    fun sourceManager(): SourceManager
}
