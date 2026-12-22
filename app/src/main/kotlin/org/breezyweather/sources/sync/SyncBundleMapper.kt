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

package org.breezyweather.sources.sync

import android.Manifest
import android.content.Context
import android.os.Build
import android.text.format.DateFormat
import breezyweather.data.location.LocationRepository
import breezyweather.domain.location.model.Location
import breezyweather.domain.source.SourceFeature
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.breezyweather.BuildConfig
import org.breezyweather.background.compare.CompareRefreshWorker
import org.breezyweather.common.bus.EventBus
import org.breezyweather.common.extensions.hasPermission
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.CompareSelection
import org.breezyweather.domain.compare.DivergenceSensitivity
import org.breezyweather.domain.compare.OutdoorPreset
import org.breezyweather.domain.compare.OutdoorPresetStore
import org.breezyweather.domain.location.model.applyDefaultPreset
import org.breezyweather.domain.settings.SettingsChangedMessage
import org.breezyweather.domain.settings.SettingsManager
import org.breezyweather.domain.settings.SourceConfigStore
import org.breezyweather.domain.sync.SyncBundle
import org.breezyweather.domain.sync.SyncMergeResult
import org.breezyweather.domain.sync.SyncModelIds
import org.breezyweather.domain.sync.SyncSection
import org.breezyweather.domain.sync.SyncSectionState
import org.breezyweather.remoteviews.presenters.ConsensusWidgetIMP
import org.breezyweather.sources.RefreshHelper
import org.breezyweather.sources.SourceManager
import org.breezyweather.ui.compare.radar.RadarPreferences
import org.breezyweather.unit.precipitation.PrecipitationUnit
import org.breezyweather.unit.speed.SpeedUnit
import org.breezyweather.unit.temperature.TemperatureUnit
import java.util.TimeZone
import javax.inject.Inject
import kotlin.math.abs

/**
 * Turns what the user chose in this app into a [SyncBundle], and back
 *
 * Nothing in the app tells when something was changed, so each section is compared to what it was the last time: see
 * [SyncSectionState].
 */
class SyncBundleMapper @Inject constructor(
    @ApplicationContext private val context: Context,
    private val locationRepository: LocationRepository,
    private val compareSelection: CompareSelection,
    private val sourceManager: SourceManager,
    private val refreshHelper: RefreshHelper,
    private val store: TailscaleSyncStore,
) {
    private val settings: SettingsManager
        get() = SettingsManager.getInstance(context)
    private val radarPreferences = RadarPreferences(context)
    private val comparePreferences
        get() = context.getSharedPreferences(OutdoorPresetStore.PREFERENCES_NAME, Context.MODE_PRIVATE)

    /**
     * Sources that may have a key. AEMET is always one of them, even when this version of the app can’t use it.
     */
    val keySourceIds: List<String>
        get() = (sourceManager.getConfigurableSources().map { it.id } + AEMET_ID).distinct()

    /**
     * @return what this device has, with the time at which each section was last changed
     */
    suspend fun export(now: Long = System.currentTimeMillis()): SyncBundle {
        val includeApiKeys = store.includeApiKeys
        val local = read(includeApiKeys)
        val states = store.sectionStates.toMutableMap()
        SyncSection.entries.forEach { section ->
            if (section == SyncSection.API_KEYS && !includeApiKeys) return@forEach
            states[section] = SyncSectionState.resolve(
                previous = states[section],
                fingerprint = local.bundle.fingerprint(section),
                isDefault = section in local.defaults,
                now = now
            )
        }
        store.sectionStates = states

        fun updatedAt(section: SyncSection) = states[section]?.updatedAt ?: 0L
        return with(local.bundle) {
            copy(
                cities = cities.copy(updatedAt = updatedAt(SyncSection.CITIES)),
                compareModels = compareModels.copy(updatedAt = updatedAt(SyncSection.COMPARE_MODELS)),
                units = units.copy(updatedAt = updatedAt(SyncSection.UNITS)),
                preferences = preferences.copy(updatedAt = updatedAt(SyncSection.PREFERENCES)),
                // Not even an empty section when keys are not shared: it would say that this device has none
                apiKeys = apiKeys?.copy(updatedAt = updatedAt(SyncSection.API_KEYS))
            )
        }
    }

    /**
     * Replaces what this device has by the sections of another device that are newer
     */
    suspend fun apply(result: SyncMergeResult) {
        val adopted = result.adopted
        if (adopted.isEmpty()) return
        val bundle = result.bundle

        if (SyncSection.CITIES in adopted) applyCities(bundle.cities)
        withContext(Dispatchers.Main) {
            if (SyncSection.COMPARE_MODELS in adopted) applyCompareModels(bundle.compareModels)
            if (SyncSection.UNITS in adopted) applyUnits(bundle.units)
            if (SyncSection.PREFERENCES in adopted) applyPreferences(bundle.preferences)
            if (SyncSection.API_KEYS in adopted) bundle.apiKeys?.let(::applyApiKeys)
        }

        // What this device has may not be exactly what was received, such as when a source doesn’t exist here: that
        // is not a change made by the user
        val local = read(includeApiKeys = SyncSection.API_KEYS in adopted).bundle
        store.sectionStates = store.sectionStates + adopted.associateWith { section ->
            SyncSectionState(local.fingerprint(section), bundle.updatedAt(section))
        }

        withContext(Dispatchers.Main) {
            if (SyncSection.CITIES in adopted) {
                // Tells the main screen to load locations again
                EventBus.instance.with(SettingsChangedMessage::class.java).postValue(SettingsChangedMessage())
                CompareRefreshWorker.startIfMissing(context)
            }
            ConsensusWidgetIMP.requestUpdate(context)
        }
        if (SyncSection.UNITS in adopted) {
            try {
                refreshHelper.updateWidgetIfNecessary(context)
                refreshHelper.updateNotificationIfNecessary(context)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // They are updated with the next refresh
            }
        }
    }

    /**
     * @param bundle without the time at which sections were changed
     * @param defaults sections in which the user chose nothing
     */
    private class Local(
        val bundle: SyncBundle,
        val defaults: Set<SyncSection>,
    )

    private suspend fun read(includeApiKeys: Boolean): Local {
        val cities = locationRepository.getAllLocations(withParameters = false).let(::toCities)
        val units = readUnits()
        val preferences = SyncBundle.Preferences(
            outdoorPreset = OutdoorPreset
                .fromId(comparePreferences.getString(OutdoorPresetStore.KEY_OUTDOOR_PRESET, null))
                .name,
            radarWindOverlay = radarPreferences.isWindVisible,
            radarSpeed = radarPreferences.playbackSpeed,
            divergenceAlerts = settings.isDivergencePushEnabled,
            divergenceStrict = settings.divergenceSensitivity == DivergenceSensitivity.STRICT
        )
        val apiKeys = if (includeApiKeys) readApiKeys() else null

        return Local(
            bundle = SyncBundle(
                cities = SyncBundle.Cities(items = cities),
                compareModels = SyncBundle.CompareModels(
                    selectedIds = toCanonicalModelIds(compareSelection.modelIds.value)
                ),
                units = units,
                preferences = preferences,
                apiKeys = apiKeys?.let { SyncBundle.ApiKeys(keys = it) }
            ),
            defaults = buildSet {
                if (cities.isEmpty()) add(SyncSection.CITIES)
                // Nothing is saved until the user changes something
                if (settings.compareModels == null) add(SyncSection.COMPARE_MODELS)
                if (settings.temperatureUnit == null &&
                    settings.speedUnit == null &&
                    settings.precipitationUnit == null &&
                    store.clock24h == null
                ) {
                    add(SyncSection.UNITS)
                }
                if (preferences == SyncBundle.Preferences()) add(SyncSection.PREFERENCES)
                if (apiKeys.isNullOrEmpty()) add(SyncSection.API_KEYS)
            }
        )
    }

    private fun readUnits() = SyncBundle.Units(
        temperature = toSyncTemperature(settings.getTemperatureUnit(context)),
        speed = toSyncSpeed(settings.getSpeedUnit(context)),
        precipitation = toSyncPrecipitation(settings.getPrecipitationUnit(context)),
        clock24h = store.clock24h ?: DateFormat.is24HourFormat(context)
    )

    private fun readApiKeys(): Map<String, String> {
        val ids = keySourceIds
        val own = ids.mapNotNull { id ->
            SourceConfigStore(context, id).getStringOrNull(KEY_API_KEY)
                ?.takeIf { it.isNotEmpty() }
                ?.let { id to it }
        }
        return store.foreignApiKeys.filterKeys { it !in ids } + own
    }

    private suspend fun applyCities(cities: SyncBundle.Cities) {
        val existing = locationRepository.getAllLocations(withParameters = true)
        val updated = mergeLocations(existing, cities.items, ::isForecastSource, ::createLocation)
        // Nothing that can be a location: locations of this device are worth more than that
        if (updated.all { it.isCurrentPosition } && existing.any { !it.isCurrentPosition }) return
        if (updated.map { it.formattedId to it } != existing.map { it.formattedId to it }) {
            locationRepository.addAll(updated)
        }
    }

    private fun isForecastSource(id: String): Boolean {
        return sourceManager.getWeatherSource(id)?.supportedFeatures?.containsKey(SourceFeature.FORECAST) == true
    }

    /**
     * Sources are chosen as they are for a location that was just searched, unless the other device chose one
     *
     * Devices that only have Open-Meteo say so for all their cities, which is not a choice: this device then does
     * what it does for its own locations, which may be another source in countries that have a better one.
     */
    private suspend fun createLocation(city: SyncBundle.City): Location {
        val country = city.country.trim()
        val location = Location(
            latitude = city.latitude,
            longitude = city.longitude,
            timeZone = TimeZone.getTimeZone(city.timeZone.ifEmpty { "GMT" }),
            country = country,
            countryCode = country.takeIf { code -> code.length == 2 && code.all { it in 'A'..'Z' } },
            city = city.name.trim()
        )
        // Many sources are only available in a country, which is found without network
        val located = if (location.countryCode != null) {
            location
        } else {
            try {
                refreshHelper.requestReverseGeocoding(
                    sourceManager.getReverseGeocodingSourceOrDefault(BuildConfig.DEFAULT_GEOCODING_SOURCE),
                    location,
                    context
                ).let { found ->
                    location.copy(
                        countryCode = found.countryCode,
                        country = location.country.ifEmpty { found.country }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                location
            }
        }
        val preset = located.applyDefaultPreset(sourceManager)
        if (city.forecastSource != GENERIC_FORECAST_SOURCE && isForecastSource(city.forecastSource)) {
            return preset.copy(forecastSource = city.forecastSource)
        }
        val preferred = settings.defaultForecastSource
            .takeIf { it != AUTOMATIC_FORECAST_SOURCE && isForecastSource(it) }
            ?.let { sourceManager.getWeatherSource(it) }
            ?: return preset
        fun ifSupported(feature: SourceFeature) = preferred.id.takeIf {
            feature in preferred.supportedFeatures && preferred.isFeatureSupportedForLocation(located, feature)
        }
        return located.copy(
            forecastSource = preferred.id,
            currentSource = ifSupported(SourceFeature.CURRENT),
            airQualitySource = ifSupported(SourceFeature.AIR_QUALITY),
            pollenSource = ifSupported(SourceFeature.POLLEN),
            minutelySource = ifSupported(SourceFeature.MINUTELY),
            alertSource = ifSupported(SourceFeature.ALERT),
            normalsSource = ifSupported(SourceFeature.NORMALS)
        )
    }

    private fun applyCompareModels(models: SyncBundle.CompareModels) {
        val modelIds = models.selectedIds.mapNotNullTo(LinkedHashSet()) { SyncModelIds.toLocal(it) }
        if (modelIds.isEmpty()) return
        // The main source of a location only exists in this app: other devices have no say about it
        compareSelection.replace(modelIds + compareSelection.modelIds.value.filter { it == CompareModel.PRIMARY_ID })
    }

    /**
     * A unit is only changed when what the other device has can’t be what this device shows: someone who chose
     * kelvins keeps them when another device has degrees Celsius
     */
    private fun applyUnits(units: SyncBundle.Units) {
        val current = readUnits()
        if (units.temperature != current.temperature) {
            when (units.temperature) {
                SyncBundle.TEMPERATURE_CELSIUS -> settings.temperatureUnit = TemperatureUnit.CELSIUS
                SyncBundle.TEMPERATURE_FAHRENHEIT -> settings.temperatureUnit = TemperatureUnit.FAHRENHEIT
            }
        }
        if (units.speed != current.speed) {
            when (units.speed) {
                SyncBundle.SPEED_KMH -> settings.speedUnit = SpeedUnit.KILOMETER_PER_HOUR
                SyncBundle.SPEED_MPH -> settings.speedUnit = SpeedUnit.MILE_PER_HOUR
                SyncBundle.SPEED_KNOTS -> settings.speedUnit = SpeedUnit.KNOT
                SyncBundle.SPEED_MS -> settings.speedUnit = SpeedUnit.METER_PER_SECOND
            }
        }
        if (units.precipitation != current.precipitation) {
            when (units.precipitation) {
                SyncBundle.PRECIPITATION_MM -> settings.precipitationUnit = PrecipitationUnit.MILLIMETER
                SyncBundle.PRECIPITATION_INCH -> settings.precipitationUnit = PrecipitationUnit.INCH
            }
        }
        if (units.clock24h != current.clock24h) {
            store.clock24h = units.clock24h
        }
    }

    private fun applyPreferences(preferences: SyncBundle.Preferences) {
        OutdoorPreset.entries.firstOrNull { it.name == preferences.outdoorPreset }?.let { preset ->
            comparePreferences.edit().putString(OutdoorPresetStore.KEY_OUTDOOR_PRESET, preset.id).apply()
        }
        radarPreferences.isWindVisible = preferences.radarWindOverlay
        if (preferences.radarSpeed in RadarPreferences.SPEEDS) {
            radarPreferences.playbackSpeed = preferences.radarSpeed
        }
        // Alerts that can’t be displayed must not be enabled: the user is asked for the permission in settings
        if (!preferences.divergenceAlerts || canPostNotifications()) {
            settings.isDivergencePushEnabled = preferences.divergenceAlerts
        }
        settings.divergenceSensitivity = if (preferences.divergenceStrict) {
            DivergenceSensitivity.STRICT
        } else {
            DivergenceSensitivity.STANDARD
        }
    }

    private fun canPostNotifications(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.hasPermission(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun applyApiKeys(apiKeys: SyncBundle.ApiKeys) {
        val ids = keySourceIds
        val keys = apiKeys.keys.filter { (id, key) -> isValidApiKey(id, key) }
        ids.forEach { id ->
            val config = SourceConfigStore(context, id)
            val key = keys[id].orEmpty()
            if (key != config.getStringOrNull(KEY_API_KEY).orEmpty()) {
                if (key.isEmpty()) {
                    config.edit().remove(KEY_API_KEY).apply()
                } else {
                    config.edit().putString(KEY_API_KEY, key).apply()
                }
            }
        }
        store.foreignApiKeys = keys.filterKeys { it !in ids }
    }

    private fun SourceConfigStore.getStringOrNull(key: String): String? = try {
        getString(key, null)
    } catch (_: ClassCastException) {
        // Something else was saved with this name
        null
    }

    companion object {
        const val AEMET_ID = "aemet"

        /**
         * Name under which all sources keep their key
         */
        const val KEY_API_KEY = "apikey"

        /**
         * What all devices have, and the only source of the ones that have no other
         */
        private const val GENERIC_FORECAST_SOURCE = "openmeteo"

        /**
         * Value of the setting when the best source of each country is used for new locations
         */
        private const val AUTOMATIC_FORECAST_SOURCE = "auto"

        private const val MAX_CITIES = 200
        private const val MAX_API_KEY_LENGTH = 1024

        /**
         * About 10 meters: the same place, whatever the number of decimals each device keeps
         */
        private const val SAME_PLACE_DEGREES = 1e-4

        internal fun toSyncTemperature(unit: TemperatureUnit): String = when (unit) {
            TemperatureUnit.FAHRENHEIT -> SyncBundle.TEMPERATURE_FAHRENHEIT
            else -> SyncBundle.TEMPERATURE_CELSIUS
        }

        internal fun toSyncSpeed(unit: SpeedUnit): String = when (unit) {
            SpeedUnit.MILE_PER_HOUR, SpeedUnit.FOOT_PER_SECOND -> SyncBundle.SPEED_MPH
            SpeedUnit.KNOT -> SyncBundle.SPEED_KNOTS
            SpeedUnit.METER_PER_SECOND, SpeedUnit.CENTIMETER_PER_SECOND -> SyncBundle.SPEED_MS
            else -> SyncBundle.SPEED_KMH
        }

        internal fun toSyncPrecipitation(unit: PrecipitationUnit): String = when (unit) {
            PrecipitationUnit.INCH -> SyncBundle.PRECIPITATION_INCH
            else -> SyncBundle.PRECIPITATION_MM
        }

        /**
         * In the order of the catalog, without what only exists in this app
         */
        internal fun toCanonicalModelIds(modelIds: Set<String>): List<String> {
            return CompareModel.catalog.filter { it.id in modelIds }.mapNotNull { SyncModelIds.toCanonical(it.id) }
        }

        /**
         * The current position is not a city: each device has its own
         */
        internal fun toCities(locations: List<Location>): List<SyncBundle.City> {
            return locations.filter { !it.isCurrentPosition && it.isUsable }.map { location ->
                SyncBundle.City(
                    name = location.displayName,
                    country = location.country,
                    latitude = location.latitude,
                    longitude = location.longitude,
                    timeZone = location.timeZone.id,
                    forecastSource = location.forecastSource
                )
            }
        }

        private val Location.displayName: String
            get() = customName?.takeIf { it.isNotBlank() } ?: city.ifBlank { district.orEmpty() }

        private fun SyncBundle.City.isValid(): Boolean {
            return latitude in -90.0..90.0 &&
                longitude in -180.0..180.0 &&
                (latitude != 0.0 || longitude != 0.0)
        }

        private fun Location.isAt(city: SyncBundle.City): Boolean {
            return abs(latitude - city.latitude) < SAME_PLACE_DEGREES &&
                abs(longitude - city.longitude) < SAME_PLACE_DEGREES
        }

        /**
         * Locations of this device become the cities of another device, in the same order
         *
         * A location that is one of these cities keeps everything this device knows about it, such as its secondary
         * sources and its weather. Locations that are not one of these cities are removed, except the current
         * position.
         *
         * @param isForecastSource whether this version of the app has a source with this id
         * @param create makes a location for a city that this device doesn’t have yet
         */
        internal suspend fun mergeLocations(
            existing: List<Location>,
            cities: List<SyncBundle.City>,
            isForecastSource: (String) -> Boolean,
            create: suspend (SyncBundle.City) -> Location,
        ): List<Location> {
            val remaining = existing.filterTo(ArrayList()) { !it.isCurrentPosition }
            val synced = ArrayList<Location>()
            cities.asSequence().filter { it.isValid() }.take(MAX_CITIES).forEach { city ->
                // The same city twice
                if (synced.any { it.isAt(city) }) return@forEach
                val match = remaining.firstOrNull { it.isAt(city) }
                if (match == null) {
                    synced.add(create(city))
                    return@forEach
                }
                remaining.remove(match)
                val name = city.name.trim()
                synced.add(
                    match.copy(
                        customName = if (name.isEmpty() || name == match.displayName) match.customName else name,
                        forecastSource = if (isForecastSource(city.forecastSource)) {
                            city.forecastSource
                        } else {
                            match.forecastSource
                        }
                    )
                )
            }
            val leading = existing.takeWhile { it.isCurrentPosition }
            return leading + synced + existing.drop(leading.size).filter { it.isCurrentPosition }
        }

        /**
         * Nothing that could not be a key, as it is written where sources read their own
         */
        internal fun isValidApiKey(sourceId: String, key: String): Boolean {
            return sourceId.isNotEmpty() &&
                sourceId.length <= 64 &&
                sourceId.all { it in 'a'..'z' || it in '0'..'9' || it == '_' } &&
                key.length <= MAX_API_KEY_LENGTH &&
                key.none { it.isISOControl() }
        }
    }
}
