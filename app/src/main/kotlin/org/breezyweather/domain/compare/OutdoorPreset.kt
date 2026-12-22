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

package org.breezyweather.domain.compare

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val KMH_PER_MS = 3.6

/**
 * Floating-point tolerance, as 25 km/h must still be 25 km/h after a few conversions
 */
private const val EPSILON = 1e-6

/**
 * What the user plans to do outside, as good weather for sailing is bad weather for cycling
 *
 * All of them need dry weather, daylight and models that agree: see [CompareInsights.findBestOutdoorWindow]. Limits are
 * declared in km/h, in which they are round numbers, but everything else is in m/s like the rest of the domain.
 *
 * Names are not translated yet.
 *
 * @param id what is saved, so that entries can be renamed
 * @param shortName must be short enough for a chip
 * @param windowTitle title of the best window, which tells what it is good for
 * @param noWindowText what to say when there is no window in the next 48 hours
 * @param maxWindGustsKmh hours for which no model has gusts are not rejected
 * @param minWindSpeedKmh for activities that need wind
 * @param maxGustRatio highest gusts compared to wind speed, above which wind is too irregular
 * @param idealMaxCloudCover in %. Hours with more clouds are suitable, but count half as much.
 * @param idealMaxGustRatio hours with gusts that are stronger than that are suitable, but count half as much
 */
enum class OutdoorPreset(
    val id: String,
    val shortName: String,
    val windowTitle: String,
    val noWindowText: String,
    maxWindSpeedKmh: Double,
    maxWindGustsKmh: Double,
    minWindSpeedKmh: Double? = null,
    val maxGustRatio: Double? = null,
    val idealMaxCloudCover: Double? = null,
    val idealMaxGustRatio: Double? = null,
) {
    GENERAL(
        id = "general",
        shortName = "General",
        windowTitle = "Best outdoor window",
        noWindowText = "Nothing dry, calm and certain enough in the next 48 hours",
        maxWindSpeedKmh = 25.0,
        maxWindGustsKmh = 45.0
    ),
    CYCLING(
        id = "cycling",
        shortName = "Cycling",
        windowTitle = "Best cycling window",
        noWindowText = "Nothing dry and calm enough to ride in the next 48 hours",
        maxWindSpeedKmh = 18.0,
        maxWindGustsKmh = 32.0
    ),

    /**
     * Wind matters less on foot, but the view does
     */
    HIKING(
        id = "hiking",
        shortName = "Hiking",
        windowTitle = "Best hiking window",
        noWindowText = "Nothing dry and certain enough to hike in the next 48 hours",
        maxWindSpeedKmh = 30.0,
        maxWindGustsKmh = 50.0,
        idealMaxCloudCover = 60.0
    ),

    /**
     * Sailing, windsurfing, kitesurfing… Wind is what we are looking for, as long as it’s steady.
     */
    WATER_WIND(
        id = "water_wind",
        shortName = "Water / Wind",
        windowTitle = "Best water / wind window",
        noWindowText = "No dry and steady wind in the next 48 hours",
        maxWindSpeedKmh = 50.0,
        maxWindGustsKmh = 70.0,
        minWindSpeedKmh = 18.0,
        maxGustRatio = 2.0,
        idealMaxGustRatio = 1.5
    ),
    ;

    /**
     * In m/s
     */
    val maxWindSpeed: Double = maxWindSpeedKmh / KMH_PER_MS
    val maxWindGusts: Double = maxWindGustsKmh / KMH_PER_MS
    val minWindSpeed: Double? = minWindSpeedKmh?.let { it / KMH_PER_MS }

    /**
     * Whether some suitable hours are better than others
     */
    val hasPreferences: Boolean
        get() = idealMaxCloudCover != null || idealMaxGustRatio != null

    /**
     * Whether wind allows this activity. Rain and daylight are checked for all activities, so they are not part of it.
     *
     * @param windSpeed in m/s
     * @param windGusts in m/s, null if unknown
     */
    fun accepts(windSpeed: Double, windGusts: Double?): Boolean {
        if (windSpeed > maxWindSpeed + EPSILON) return false
        if (minWindSpeed != null && windSpeed < minWindSpeed - EPSILON) return false
        if (windGusts != null) {
            if (windGusts > maxWindGusts + EPSILON) return false
            if (maxGustRatio != null && windGusts > windSpeed * maxGustRatio + EPSILON) return false
        }
        return true
    }

    /**
     * Whether an hour that [accepts] the wind is as good as it gets. What is unknown can’t be ideal.
     *
     * @param cloudCover in %, null if unknown
     */
    fun isIdeal(windSpeed: Double, windGusts: Double?, cloudCover: Double?): Boolean {
        if (idealMaxCloudCover != null && (cloudCover == null || cloudCover > idealMaxCloudCover + EPSILON)) {
            return false
        }
        if (idealMaxGustRatio != null && (windGusts == null || windGusts > windSpeed * idealMaxGustRatio + EPSILON)) {
            return false
        }
        return true
    }

    /**
     * How much an hour is worth when looking for the best window: 0 if it’s not suitable
     */
    fun weightOf(windSpeed: Double, windGusts: Double?, cloudCover: Double?): Double = when {
        !accepts(windSpeed, windGusts) -> 0.0
        isIdeal(windSpeed, windGusts, cloudCover) -> IDEAL_WEIGHT
        else -> SUITABLE_WEIGHT
    }

    /**
     * What a suitable hour is, such as “Dry · wind ≤ 25 km/h · gusts ≤ 45 km/h”
     *
     * @param formatSpeed formats a speed in m/s with the unit chosen by the user
     */
    fun describe(formatSpeed: (Double) -> String): String = listOfNotNull(
        "Dry",
        minWindSpeed?.let { "steady wind ≥ ${formatSpeed(it)}" } ?: "wind ≤ ${formatSpeed(maxWindSpeed)}",
        when {
            idealMaxCloudCover != null -> "clear skies preferred"
            idealMaxGustRatio != null -> "few gusts preferred"
            else -> "gusts ≤ ${formatSpeed(maxWindGusts)}"
        }
    ).joinToString(" · ")

    /**
     * Such as “Best cycling window · Today 14:00–18:00”
     *
     * @param day such as Today, Tomorrow or Friday
     * @param title [windowTitle], or its translation
     */
    fun formatWindow(day: String, start: String, end: String, title: String = windowTitle): String {
        return "$title · $day $start–$end"
    }

    companion object {
        const val IDEAL_WEIGHT = 1.0
        const val SUITABLE_WEIGHT = 0.5

        /**
         * Falls back to [GENERAL] if nothing valid was saved
         */
        fun fromId(id: String?): OutdoorPreset = entries.firstOrNull { it.id == id } ?: GENERAL
    }
}

/**
 * Activity chosen by the user
 *
 * @param read returns the value given to [write] the last time, or null if there was none
 */
class OutdoorPresetStore(
    read: () -> String?,
    private val write: (String) -> Unit,
) {
    private val _preset = MutableStateFlow(OutdoorPreset.fromId(read()))
    val preset: StateFlow<OutdoorPreset> = _preset.asStateFlow()

    fun select(preset: OutdoorPreset) {
        if (_preset.value == preset) return
        _preset.value = preset
        write(preset.id)
    }

    companion object {
        /**
         * Where the id of the preset is kept on the device
         */
        const val PREFERENCES_NAME = "compare"
        const val KEY_OUTDOOR_PRESET = "outdoor_preset"
    }
}
