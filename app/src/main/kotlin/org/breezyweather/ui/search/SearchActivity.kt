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

package org.breezyweather.ui.search

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.ViewModelProvider
import breezyweather.domain.location.model.Location
import dagger.hilt.android.AndroidEntryPoint
import org.breezyweather.BreezyWeather
import org.breezyweather.BuildConfig
import org.breezyweather.R
import org.breezyweather.common.activities.BreezyActivity
import org.breezyweather.common.extensions.inputMethodManager
import org.breezyweather.common.source.ConfigurableSource
import org.breezyweather.common.source.NonFreeNetSource
import org.breezyweather.common.source.RemovedSource
import org.breezyweather.common.source.getName
import org.breezyweather.domain.location.model.getPlace
import org.breezyweather.sources.SourceManager
import org.breezyweather.ui.common.composables.AlertDialogLink
import org.breezyweather.ui.common.composables.AlertDialogNoPadding
import org.breezyweather.ui.common.composables.SecondarySourcesPreference
import org.breezyweather.ui.common.widgets.Material3ExpressiveCardListItem
import org.breezyweather.ui.common.widgets.Material3Scaffold
import org.breezyweather.ui.common.widgets.Material3SearchBarInputField
import org.breezyweather.ui.common.widgets.ResponsiveContentBox
import org.breezyweather.ui.settings.preference.LargeSeparatorItem
import org.breezyweather.ui.settings.preference.composables.RadioButton
import org.breezyweather.ui.theme.compose.BreezyWeatherTheme
import org.breezyweather.ui.theme.compose.SystemBarStyleEffect
import javax.inject.Inject

@AndroidEntryPoint
class SearchActivity : BreezyActivity() {
    private lateinit var viewModel: SearchViewModel

    @Inject
    lateinit var sourceManager: SourceManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        initModel()
        setContent {
            val darkTheme = isSystemInDarkTheme()
            SystemBarStyleEffect(lightBars = !darkTheme)
            BreezyWeatherTheme(darkTheme = darkTheme) {
                ContentView()
            }
        }
    }

    @Composable
    private fun ContentView() {
        val context = LocalContext.current
        val dialogLinkOpenState = remember { mutableStateOf(false) }
        val dialogLocationSearchSourceOpenState = viewModel.dialogLocationSearchSourceOpenState.collectAsState()
        val dialogLocationSourcesOpenState = viewModel.dialogLocationSourcesOpenState.collectAsState()
        val selectedLocation = viewModel.selectedLocation.collectAsState()
        val isLoading = viewModel.isLoading.collectAsState()
        var text by rememberSaveable { mutableStateOf("") }
        var latestTextSearch by rememberSaveable { mutableStateOf("") }
        val locationSearchSourceState = viewModel.locationSearchSource.collectAsState()
        val locationSearchSource = sourceManager.getLocationSearchSourceOrDefault(locationSearchSourceState.value)

        Material3Scaffold(
            bottomBar = {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(
                                    WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                                )
                            )
                    ) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.location_results_by,
                                    locationSearchSource.locationSearchAttribution
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        ) { paddings ->
            Surface(
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxSize()
            ) {
                ResponsiveContentBox(
                    modifier = Modifier.padding(paddings)
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Material3SearchBarInputField(
                            query = text,
                            onSearch = {
                                if (it.isNotEmpty()) {
                                    hideKeyboard()
                                    viewModel.requestLocationList(it)
                                    latestTextSearch = it
                                }
                            },
                            onQueryChange = { text = it },
                            active = true,
                            onActiveChange = {
                                if (!it) finishSelf(null)
                            },
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.location_search_placeholder),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                IconButton(onClick = { finishSelf(null) }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = stringResource(R.string.action_back),
                                        tint = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            },
                            trailingIcon = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (text.isNotEmpty()) {
                                        IconButton(onClick = { text = "" }) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = stringResource(R.string.action_close),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    IconButton(onClick = { viewModel.openDialogLocationSearchSource() }) {
                                        Icon(
                                            imageVector = Icons.Filled.Tune,
                                            contentDescription = stringResource(R.string.location_search_change_source),
                                            tint = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val listResourceState = viewModel.listResource.collectAsState()
                        if (listResourceState.value.second == LoadableLocationStatus.LOADING || isLoading.value) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        if (listResourceState.value.first.isNotEmpty()) {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize()
                            ) {
                                itemsIndexed(listResourceState.value.first) { index, location ->
                                    ListItem(
                                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                        headlineContent = {
                                            Text(
                                                text = location.getPlace(context),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                        },
                                        supportingContent = {
                                            val admin = location.administrationLevels()
                                            if (admin.isNotEmpty()) {
                                                Text(
                                                    text = admin,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                            }
                                        },
                                        modifier = Modifier.clickable {
                                            viewModel.setSelectedLocation(location, locationSearchSource)
                                        }
                                    )
                                    if (index < listResourceState.value.first.lastIndex) {
                                        HorizontalDivider(
                                            color = MaterialTheme.colorScheme.outlineVariant,
                                            modifier = Modifier.padding(horizontal = 16.dp)
                                        )
                                    }
                                }
                            }
                            if (dialogLocationSourcesOpenState.value && selectedLocation.value != null) {
                                SecondarySourcesPreference(
                                    sourceManager = sourceManager,
                                    location = selectedLocation.value!!,
                                    onClose = { location: Location? ->
                                        if (location != null) {
                                            finishSelf(location)
                                        }
                                        viewModel.closeDialogLocationSources()
                                    }
                                )
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(dimensionResource(R.dimen.normal_margin))
                            ) {
                                if (latestTextSearch.isNotEmpty() &&
                                    listResourceState.value.second == LoadableLocationStatus.SUCCESS
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.location_search_no_results,
                                            locationSearchSource.name,
                                            latestTextSearch
                                        ),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(dimensionResource(R.dimen.small_margin)))
                                    Text(
                                        text = stringResource(R.string.location_search_no_results_advice),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (dialogLocationSearchSourceOpenState.value) {
            AlertDialogNoPadding(
                onDismissRequest = { viewModel.closeDialogLocationSearchSource() },
                title = {
                    Text(
                        text = stringResource(R.string.location_search_source),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                text = {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (BuildConfig.FLAVOR == "freenet") {
                            item {
                                Material3ExpressiveCardListItem(
                                    surface = MaterialTheme.colorScheme.secondaryContainer,
                                    onSurface = MaterialTheme.colorScheme.onSecondaryContainer,
                                    isFirst = true,
                                    isLast = true,
                                    modifier = Modifier.padding(horizontal = dimensionResource(R.dimen.small_margin))
                                ) {
                                    Column(
                                        modifier = Modifier.padding(
                                            top = dimensionResource(R.dimen.normal_margin),
                                            start = dimensionResource(R.dimen.normal_margin),
                                            end = dimensionResource(R.dimen.normal_margin)
                                        )
                                    ) {
                                        Text(
                                            text = stringResource(R.string.settings_weather_source_freenet_disclaimer),
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        if (BuildConfig.INSTALL_INSTRUCTIONS_LINK.startsWith("https://") &&
                                            (
                                                !BuildConfig.INSTALL_INSTRUCTIONS_LINK.contains(
                                                    "breezy",
                                                    ignoreCase = true
                                                ) ||
                                                    BreezyWeather.instance.isSignedByBreezy ||
                                                    BreezyWeather.instance.debugMode
                                                )
                                        ) {
                                            TextButton(
                                                modifier = Modifier.align(Alignment.CenterHorizontally),
                                                onClick = {
                                                    dialogLinkOpenState.value = true
                                                }
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.action_learn_more)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                LargeSeparatorItem()
                            }
                        }
                        itemsIndexed(sourceManager.getLocationSearchSources()) { _, it ->
                            val enabled = it !is RemovedSource &&
                                (it !is ConfigurableSource || it.isConfigured) &&
                                (BuildConfig.FLAVOR != "freenet" || it !is NonFreeNetSource)
                            RadioButton(
                                selected = locationSearchSource.id == it.id,
                                enabled = enabled,
                                onClick = {
                                    if (enabled) {
                                        viewModel.closeDialogLocationSearchSource()
                                        viewModel.setEnabledSource(it.id)
                                        if (text.isNotEmpty()) {
                                            viewModel.requestLocationList(text)
                                        }
                                    }
                                },
                                text = it.getName(context)
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { viewModel.closeDialogLocationSearchSource() }
                    ) {
                        Text(
                            text = stringResource(android.R.string.cancel),
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            )
        }

        if (dialogLinkOpenState.value) {
            AlertDialogLink(
                onClose = { dialogLinkOpenState.value = false },
                linkToOpen = BuildConfig.INSTALL_INSTRUCTIONS_LINK
            )
        }
    }

    // init.
    private fun initModel() {
        viewModel = ViewModelProvider(this)[SearchViewModel::class.java]
    }

    // control.
    private fun finishSelf(location: Location?) {
        if (location != null) {
            setResult(RESULT_OK, Intent().putExtra(KEY_LOCATION, location))
        }
        ActivityCompat.finishAfterTransition(this)
    }

    private fun hideKeyboard() {
        currentFocus?.let {
            inputMethodManager.hideSoftInputFromWindow(it.windowToken, 0)
        }
    }

    fun openDialogLocationSearchSource() {
        viewModel.openDialogLocationSearchSource()
    }

    companion object {
        const val KEY_LOCATION = "location"
    }
}
