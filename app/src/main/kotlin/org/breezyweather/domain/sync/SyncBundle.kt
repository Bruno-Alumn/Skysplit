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

package org.breezyweather.domain.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/**
 * What devices of the same user share, which is the same for Skysplit for Android and SkysplitBar for macOS
 *
 * Each section is sent as a whole with the time it was last changed by the user, in milliseconds since the epoch. A
 * section that was never changed has 0, so that a device that was just installed takes what other devices have rather
 * than giving them its defaults.
 */
@Serializable
data class SyncBundle(
    val schemaVersion: Int = SCHEMA_VERSION,
    val cities: Cities = Cities(),
    val compareModels: CompareModels = CompareModels(),
    val units: Units = Units(),
    val preferences: Preferences = Preferences(),
    /**
     * Only there when the user asked for keys to be shared by the device that sends it
     */
    val apiKeys: ApiKeys? = null,
) {

    @Serializable
    data class Cities(
        val updatedAt: Long = 0L,
        val items: List<City> = emptyList(),
    )

    @Serializable
    data class City(
        val name: String = "",
        val country: String = "",
        val latitude: Double = 0.0,
        val longitude: Double = 0.0,
        /**
         * Such as “Europe/Lisbon”
         */
        val timeZone: String = "",
        val forecastSource: String = "",
    )

    /**
     * @param selectedIds see [SyncModelIds]
     */
    @Serializable
    data class CompareModels(
        val updatedAt: Long = 0L,
        val selectedIds: List<String> = emptyList(),
    )

    /**
     * @param temperature “C” or “F”
     * @param speed “km/h”, “mph”, “kt” or “m/s”
     * @param precipitation “mm” or “in”
     */
    @Serializable
    data class Units(
        val updatedAt: Long = 0L,
        val temperature: String = TEMPERATURE_CELSIUS,
        val speed: String = SPEED_KMH,
        val precipitation: String = PRECIPITATION_MM,
        val clock24h: Boolean = true,
    )

    /**
     * @param outdoorPreset “GENERAL”, “CYCLING”, “HIKING” or “WATER_WIND”
     * @param radarSpeed how many times faster than normal the radar is played
     */
    @Serializable
    data class Preferences(
        val updatedAt: Long = 0L,
        val outdoorPreset: String = "GENERAL",
        val radarWindOverlay: Boolean = true,
        val radarSpeed: Int = 1,
        val divergenceAlerts: Boolean = false,
        val divergenceStrict: Boolean = false,
    )

    /**
     * Only sent when the user asked for it on this device, and only taken from another device in that case
     *
     * @param keys from the id of a source, such as “aemet”, to its key
     */
    @Serializable
    data class ApiKeys(
        val updatedAt: Long = 0L,
        val keys: Map<String, String> = emptyMap(),
    ) {
        /**
         * Keys must never end up in a log
         */
        override fun toString(): String = "ApiKeys(updatedAt=$updatedAt, keys=${keys.keys})"
    }

    fun updatedAt(section: SyncSection): Long = when (section) {
        SyncSection.CITIES -> cities.updatedAt
        SyncSection.COMPARE_MODELS -> compareModels.updatedAt
        SyncSection.UNITS -> units.updatedAt
        SyncSection.PREFERENCES -> preferences.updatedAt
        SyncSection.API_KEYS -> apiKeys?.updatedAt ?: 0L
    }

    /**
     * What a device that doesn’t share its keys sends
     */
    fun withoutApiKeys(): SyncBundle = if (apiKeys == null) this else copy(apiKeys = null)

    /**
     * Whether there is nothing in a section that can’t be found again easily, which is then worth less than
     * whatever another device has
     */
    private fun hasNothingToLose(section: SyncSection): Boolean = when (section) {
        SyncSection.CITIES -> cities.items.isEmpty()
        SyncSection.API_KEYS -> apiKeys?.keys.isNullOrEmpty()
        else -> false
    }

    /**
     * The same section has the same fingerprint, whenever it was changed
     */
    fun fingerprint(section: SyncSection): String {
        val content = when (section) {
            SyncSection.CITIES -> JSON.encodeToString(Cities.serializer(), cities.copy(updatedAt = 0L))
            SyncSection.COMPARE_MODELS -> JSON.encodeToString(
                CompareModels.serializer(),
                compareModels.copy(updatedAt = 0L, selectedIds = compareModels.selectedIds.sorted())
            )
            SyncSection.UNITS -> JSON.encodeToString(Units.serializer(), units.copy(updatedAt = 0L))
            SyncSection.PREFERENCES -> JSON.encodeToString(Preferences.serializer(), preferences.copy(updatedAt = 0L))
            SyncSection.API_KEYS -> JSON.encodeToString(
                ApiKeys.serializer(),
                ApiKeys(keys = apiKeys?.keys.orEmpty().toSortedMap())
            )
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(content.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        const val SCHEMA_VERSION = 1

        const val TEMPERATURE_CELSIUS = "C"
        const val TEMPERATURE_FAHRENHEIT = "F"
        const val SPEED_KMH = "km/h"
        const val SPEED_MPH = "mph"
        const val SPEED_KNOTS = "kt"
        const val SPEED_MS = "m/s"
        const val PRECIPITATION_MM = "mm"
        const val PRECIPITATION_INCH = "in"

        /**
         * All fields are always written, so that the other side doesn’t need to know defaults, except keys when
         * they are not shared. Fields that are not known yet are ignored, and fields that are missing or null get
         * their default value: a section that is missing was never changed.
         */
        internal val JSON = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
            explicitNulls = false
        }

        /**
         * @throws IllegalArgumentException if it is not a bundle
         */
        fun fromJson(json: String): SyncBundle = JSON.decodeFromString(serializer(), json)

        /**
         * A section is replaced by the one of [remote] when that one was changed later, and only in that case: when
         * both were changed at the same time, each device keeps its own.
         *
         * Cities and keys can’t be found again easily, so nothing never replaces something: a device without any
         * city, or without any key, doesn’t remove the ones of this device, even if that is its latest state. And
         * something replaces nothing when neither was changed after the other, which is what happens the first time
         * a device that was just installed syncs with a Mac: both say that the other one knows better.
         *
         * @param acceptApiKeys whether the user shares keys on this device. If not, keys of [remote] are ignored, and
         * the result has none.
         */
        fun merge(local: SyncBundle, remote: SyncBundle, acceptApiKeys: Boolean): SyncMergeResult {
            val adopted = SyncSection.entries.filterTo(LinkedHashSet()) { section ->
                if (section == SyncSection.API_KEYS && (!acceptApiKeys || remote.apiKeys == null)) {
                    return@filterTo false
                }
                val localTime = local.updatedAt(section)
                val remoteTime = remote.updatedAt(section)
                when {
                    remoteTime > localTime -> !remote.hasNothingToLose(section) || local.hasNothingToLose(section)
                    remoteTime == localTime -> local.hasNothingToLose(section) && !remote.hasNothingToLose(section)
                    else -> false
                }
            }
            return SyncMergeResult(
                bundle = SyncBundle(
                    schemaVersion = SCHEMA_VERSION,
                    cities = if (SyncSection.CITIES in adopted) remote.cities else local.cities,
                    compareModels = if (SyncSection.COMPARE_MODELS in adopted) {
                        remote.compareModels
                    } else {
                        local.compareModels
                    },
                    units = if (SyncSection.UNITS in adopted) remote.units else local.units,
                    preferences = if (SyncSection.PREFERENCES in adopted) remote.preferences else local.preferences,
                    apiKeys = when {
                        SyncSection.API_KEYS in adopted -> remote.apiKeys
                        acceptApiKeys -> local.apiKeys
                        // Whatever is in there, it must not leave this device
                        else -> null
                    }
                ),
                adopted = adopted,
                changes = SyncChanges.between(local, remote, adopted)
            )
        }
    }
}

enum class SyncSection(val id: String) {
    CITIES("cities"),
    COMPARE_MODELS("compareModels"),
    UNITS("units"),
    PREFERENCES("preferences"),
    API_KEYS("apiKeys"),
    ;

    companion object {
        fun fromId(id: String?): SyncSection? = entries.firstOrNull { it.id == id }
    }
}

/**
 * @param bundle what both devices have once [adopted] sections are applied on this one
 * @param adopted sections of the other device that are newer than the ones of this device
 */
data class SyncMergeResult(
    val bundle: SyncBundle,
    val adopted: Set<SyncSection>,
    val changes: SyncChanges = SyncChanges(),
)

/**
 * What a sync changed on this device, to tell the user
 *
 * @param cities number of cities this device now has, if they changed
 * @param apiKeys ids of sources for which the key was added, replaced or removed
 */
data class SyncChanges(
    val cities: Int? = null,
    val apiKeys: Set<String> = emptySet(),
    val compareModels: Boolean = false,
    val units: Boolean = false,
    val preferences: Boolean = false,
) {
    val isEmpty: Boolean
        get() = cities == null && apiKeys.isEmpty() && !compareModels && !units && !preferences

    /**
     * Changes of several syncs in a row
     */
    operator fun plus(other: SyncChanges) = SyncChanges(
        cities = other.cities ?: cities,
        apiKeys = apiKeys + other.apiKeys,
        compareModels = compareModels || other.compareModels,
        units = units || other.units,
        preferences = preferences || other.preferences
    )

    companion object {
        internal fun between(local: SyncBundle, remote: SyncBundle, adopted: Set<SyncSection>) = SyncChanges(
            cities = remote.cities.items.size.takeIf { SyncSection.CITIES in adopted },
            apiKeys = if (SyncSection.API_KEYS in adopted) {
                val localKeys = local.apiKeys?.keys.orEmpty()
                val remoteKeys = remote.apiKeys?.keys.orEmpty()
                (localKeys.keys + remoteKeys.keys).filterTo(sortedSetOf()) {
                    localKeys[it].orEmpty() != remoteKeys[it].orEmpty()
                }
            } else {
                emptySet()
            },
            compareModels = SyncSection.COMPARE_MODELS in adopted,
            units = SyncSection.UNITS in adopted,
            preferences = SyncSection.PREFERENCES in adopted
        )
    }
}

/**
 * Models have the same short id on all platforms, whatever the id of the API that is used to fetch them
 */
object SyncModelIds {
    private val canonicalIds = linkedMapOf(
        "ecmwf_ifs025" to "ecmwf_ifs",
        "gfs_seamless" to "gfs",
        "icon_seamless" to "icon",
        "meteofrance_seamless" to "meteofrance",
        "metno" to "metno",
        "gem_seamless" to "gem"
    )

    /**
     * @return null for something that only exists on this device, such as the main source of a location
     */
    fun toCanonical(localId: String): String? = canonicalIds[localId]

    /**
     * Ids of the API are accepted as well
     *
     * @return null for a model that this version doesn’t know
     */
    fun toLocal(canonicalId: String): String? {
        return canonicalIds.entries.firstOrNull { it.value == canonicalId }?.key
            ?: canonicalId.takeIf { it in canonicalIds }
    }
}

/**
 * When a section was last changed by the user, which is only known by comparing it to what it was the last time
 *
 * @param fingerprint see [SyncBundle.fingerprint]
 */
@Serializable
data class SyncSectionState(
    val fingerprint: String,
    val updatedAt: Long,
) {
    companion object {
        /**
         * @param previous null if this section was never synced
         * @param isDefault whether there is nothing in this section that the user chose
         */
        fun resolve(previous: SyncSectionState?, fingerprint: String, isDefault: Boolean, now: Long): SyncSectionState {
            return when {
                previous == null -> SyncSectionState(fingerprint, if (isDefault) 0L else now)
                previous.fingerprint == fingerprint -> previous
                // Always later than what other devices already have
                else -> SyncSectionState(fingerprint, maxOf(now, previous.updatedAt + 1))
            }
        }
    }
}
