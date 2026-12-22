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

/**
 * A weather model that can be compared to others
 */
data class CompareModel(
    val id: String,
    val name: String,
    /**
     * Must be short enough to be used as a legend in charts and tables
     */
    val shortName: String,
    /**
     * Grid resolution. Regional models with a finer grid are used when they cover the location.
     */
    val resolutionInKm: ClosedFloatingPointRange<Double>? = null,
    /**
     * How often a new run is available, in hours
     */
    val updateInterval: IntRange? = null,
    /**
     * Time between two forecasts, at least for the first days
     */
    val stepHours: Int = 1,
    /**
     * Colors identify the model, they must not depend on other selected models
     */
    val lightColor: Long,
    val darkColor: Long,
) {

    val isPrimary: Boolean
        get() = id == PRIMARY_ID

    companion object {
        /**
         * Main source of the location. As its forecast is already available in the app, it’s never fetched.
         */
        const val PRIMARY_ID = "primary"

        val ECMWF = CompareModel(
            id = "ecmwf_ifs025",
            name = "ECMWF IFS",
            shortName = "ECMWF",
            resolutionInKm = 25.0..25.0,
            updateInterval = 6..6,
            stepHours = 3,
            lightColor = 0xFF2A78D6,
            darkColor = 0xFF3987E5
        )
        val GFS = CompareModel(
            id = "gfs_seamless",
            name = "NOAA GFS",
            shortName = "GFS",
            resolutionInKm = 3.0..25.0,
            updateInterval = 1..6,
            lightColor = 0xFFEB6834,
            darkColor = 0xFFD95926
        )
        val ICON = CompareModel(
            id = "icon_seamless",
            name = "DWD ICON",
            shortName = "ICON",
            resolutionInKm = 2.0..11.0,
            updateInterval = 3..6,
            lightColor = 0xFF1BAF7A,
            darkColor = 0xFF199E70
        )
        val METEO_FRANCE = CompareModel(
            id = "meteofrance_seamless",
            name = "Météo-France ARPEGE/AROME",
            shortName = "M-France",
            resolutionInKm = 1.5..25.0,
            updateInterval = 3..6,
            lightColor = 0xFFEDA100,
            darkColor = 0xFFC98500
        )
        val MET_NORWAY = CompareModel(
            id = "metno",
            name = "MET Norway",
            shortName = "MET No",
            resolutionInKm = 1.0..9.0,
            updateInterval = 1..6,
            lightColor = 0xFFE87BA4,
            darkColor = 0xFFD55181
        )
        val GEM = CompareModel(
            id = "gem_seamless",
            name = "ECCC GEM",
            shortName = "GEM",
            resolutionInKm = 2.5..15.0,
            updateInterval = 6..12,
            lightColor = 0xFF008300,
            darkColor = 0xFF008300
        )

        /**
         * All models that can be fetched, in display order
         */
        val catalog: List<CompareModel> = listOf(ECMWF, GFS, ICON, METEO_FRANCE, MET_NORWAY, GEM)

        val defaultSelection: Set<String> = setOf(ECMWF, GFS, ICON, METEO_FRANCE, MET_NORWAY)
            .mapTo(LinkedHashSet()) { it.id }

        fun primary(name: String) = CompareModel(
            id = PRIMARY_ID,
            name = name,
            shortName = name,
            lightColor = 0xFF4A3AA7,
            darkColor = 0xFF9085E9
        )
    }
}
