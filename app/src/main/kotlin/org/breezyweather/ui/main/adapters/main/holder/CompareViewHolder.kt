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

package org.breezyweather.ui.main.adapters.main.holder

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import breezyweather.domain.location.model.Location
import dagger.hilt.android.EntryPointAccessors
import org.breezyweather.R
import org.breezyweather.common.activities.BreezyActivity
import org.breezyweather.common.di.CompareEntryPoint
import org.breezyweather.common.utils.helpers.IntentHelper
import org.breezyweather.ui.compare.components.ModelConsensusCard
import org.breezyweather.ui.compare.rememberCompareFormatter
import org.breezyweather.ui.theme.ThemeManager
import org.breezyweather.ui.theme.compose.BreezyWeatherTheme
import org.breezyweather.ui.theme.resource.providers.ResourceProvider

class CompareViewHolder(parent: ViewGroup) : AbstractMainCardViewHolder(
    LayoutInflater.from(parent.context).inflate(R.layout.container_main_compare, parent, false)
) {

    override fun onBindView(
        activity: BreezyActivity,
        location: Location,
        provider: ResourceProvider,
        listAnimationEnabled: Boolean,
        itemAnimationEnabled: Boolean,
    ) {
        super.onBindView(activity, location, provider, listAnimationEnabled, itemAnimationEnabled)

        itemView.setOnClickListener {
            IntentHelper.startCompareActivity(activity, location.formattedId)
        }
        val entryPoint = EntryPointAccessors.fromApplication(activity, CompareEntryPoint::class.java)
        itemView.findViewById<ComposeView>(R.id.container_main_compare_content).setContent {
            // Must stay here: what is below may be skipped when only units changed
            val formatter = rememberCompareFormatter(location)
            BreezyWeatherTheme(!ThemeManager.isLightTheme(activity, location)) {
                ModelConsensusCard(
                    location = location,
                    formatter = formatter,
                    primaryName = entryPoint.sourceManager().getSource(location.forecastSource)?.name,
                    repository = entryPoint.compareRepository(),
                    selection = entryPoint.compareSelection()
                )
            }
        }
    }
}
