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

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.breezyweather.domain.sync.SyncSection
import org.breezyweather.domain.sync.SyncSectionState
import javax.inject.Inject

/**
 * Another device of the user
 *
 * @param host name or address on the tailnet, as typed by the user
 * @param deviceName how the device calls itself, once it answered
 * @param lastSyncAt when it last answered a sync, in milliseconds since the epoch
 * @param lastError name of a [SyncPeerError] if the last sync failed
 */
@Serializable
data class SyncPeer(
    val host: String,
    val deviceName: String? = null,
    val lastSyncAt: Long? = null,
    val lastError: String? = null,
) {
    val error: SyncPeerError?
        get() = SyncPeerError.entries.firstOrNull { it.name == lastError }
}

/**
 * What is remembered about the sync between devices of the user
 *
 * It has its own file, which no other part of the app reads. The passphrase is kept as is, like keys of sources are:
 * the file can only be read by the app.
 */
class TailscaleSyncStore(
    private val preferences: SharedPreferences,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    )

    var isEnabled: Boolean
        get() = preferences.getBoolean(KEY_ENABLED, false)
        set(value) = preferences.edit().putBoolean(KEY_ENABLED, value).apply()

    /**
     * Empty unless the user typed or generated one: see [org.breezyweather.domain.sync.SyncCrypto.DEFAULT_PASSPHRASE]
     */
    var passphrase: String
        get() = preferences.getString(KEY_PASSPHRASE, null).orEmpty()
        set(value) = preferences.edit().putString(KEY_PASSPHRASE, value).apply()

    /**
     * Whether keys are sent to other devices, and taken from them: they are, unless the user turned it off
     */
    var includeApiKeys: Boolean
        get() = preferences.getBoolean(KEY_INCLUDE_API_KEYS, true)
        set(value) = preferences.edit().putBoolean(KEY_INCLUDE_API_KEYS, value).apply()

    var peers: List<SyncPeer>
        get() = decode(KEY_PEERS, ListSerializer(SyncPeer.serializer())) ?: emptyList()
        set(value) = encode(KEY_PEERS, ListSerializer(SyncPeer.serializer()), value)

    /**
     * When each section was last changed, and what it was then
     */
    var sectionStates: Map<SyncSection, SyncSectionState>
        get() = decode(KEY_SECTIONS, MapSerializer(String.serializer(), SyncSectionState.serializer()))
            ?.mapNotNull { (id, state) -> SyncSection.fromId(id)?.let { it to state } }
            ?.toMap()
            ?: emptyMap()
        set(value) = encode(
            KEY_SECTIONS,
            MapSerializer(String.serializer(), SyncSectionState.serializer()),
            value.mapKeys { it.key.id }
        )

    /**
     * What another device chose. There is no such setting in this app, which does what the system does, but it must
     * not be lost when this device sends its units.
     */
    var clock24h: Boolean?
        get() = if (preferences.contains(KEY_CLOCK_24H)) preferences.getBoolean(KEY_CLOCK_24H, true) else null
        set(value) {
            if (value != null) {
                preferences.edit().putBoolean(KEY_CLOCK_24H, value).apply()
            } else {
                preferences.edit().remove(KEY_CLOCK_24H).apply()
            }
        }

    /**
     * Keys of sources that this app doesn’t have, which other devices of the user need
     */
    var foreignApiKeys: Map<String, String>
        get() = decode(KEY_FOREIGN_API_KEYS, MapSerializer(String.serializer(), String.serializer())) ?: emptyMap()
        set(value) = encode(KEY_FOREIGN_API_KEYS, MapSerializer(String.serializer(), String.serializer()), value)

    private fun <T> decode(key: String, serializer: KSerializer<T>): T? {
        val value = try {
            preferences.getString(key, null)
        } catch (_: ClassCastException) {
            null
        } ?: return null
        return try {
            json.decodeFromString(serializer, value)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun <T> encode(key: String, serializer: KSerializer<T>, value: T) {
        preferences.edit().putString(key, json.encodeToString(serializer, value)).apply()
    }

    companion object {
        const val FILE_NAME = "tailscale_sync"

        private const val KEY_ENABLED = "enabled"
        private const val KEY_PASSPHRASE = "passphrase"
        private const val KEY_INCLUDE_API_KEYS = "include_api_keys"
        private const val KEY_PEERS = "peers"
        private const val KEY_SECTIONS = "sections"
        private const val KEY_CLOCK_24H = "clock_24h"
        private const val KEY_FOREIGN_API_KEYS = "foreign_api_keys"

        private val json = Json { ignoreUnknownKeys = true }
    }
}
