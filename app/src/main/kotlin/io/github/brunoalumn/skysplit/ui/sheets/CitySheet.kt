package io.github.brunoalumn.skysplit.ui.sheets

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.CityGlance
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.data.network.ForecastEndpoints
import io.github.brunoalumn.skysplit.ui.models.ChevronDisclosureGlyph
import io.github.brunoalumn.skysplit.ui.models.CloseGlyph
import io.github.brunoalumn.skysplit.ui.models.RainDropGlyph
import io.github.brunoalumn.skysplit.ui.models.SearchGlyph
import io.github.brunoalumn.skysplit.ui.models.TargetLocationGlyph
import io.github.brunoalumn.skysplit.ui.models.WeatherConditionGlyph
import io.github.brunoalumn.skysplit.ui.models.agreementLabel
import io.github.brunoalumn.skysplit.ui.models.bindNonBreakingWeatherUnits
import io.github.brunoalumn.skysplit.ui.models.formatClockTime
import io.github.brunoalumn.skysplit.ui.models.formatTemperature
import io.github.brunoalumn.skysplit.ui.models.formatWrappedMetadataLines
import io.github.brunoalumn.skysplit.ui.models.resolve24Hour
import io.github.brunoalumn.skysplit.ui.models.splitMiddotSeparatedLines
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import java.util.Locale

@Composable
fun CitySheet(
    state: SkysplitUiState,
    actions: SkysplitActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val context = LocalContext.current
    val is24HourSystem = remember(context) { DateFormat.is24HourFormat(context) }
    val use24Hour = remember(state.settings.clockFormat, is24HourSystem) {
        resolve24Hour(state.settings.clockFormat, is24HourSystem)
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        actions.onLocationPermissionResult(granted)
        if (granted) {
            actions.useCurrentLocation()
        }
    }

    val onUpdateQuery = remember(actions) { actions::updateCitySearchQuery }
    val onRetrySearch = remember(actions) { actions::retryCitySearch }
    val onClearSearch = remember(actions) { { actions.updateCitySearchQuery("") } }
    val onAddCity = remember(actions) { actions::addCity }
    val onSelectCity = remember(actions) { actions::selectCity }
    val onRemoveCity = remember(actions) { actions::removeCity }
    val onMoveCity = remember(actions) { actions::moveCity }
    val reorderMode = remember { ReorderMode() }
    val canReorder = ReorderMode.isPossible(state.savedCities.size)
    val isReordering = reorderMode.isOn && canReorder
    LaunchedEffect(canReorder) { reorderMode.onCityCount(state.savedCities.size) }
    val moveTaps = remember { MoveTaps() }
    val onRequestOrUseCurrentLocation: () -> Unit = remember(context, actions, locationPermissionLauncher) {
        {
            val hasFine = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            val hasCoarse = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED

            if (hasFine || hasCoarse) {
                actions.onLocationPermissionResult(true)
                actions.useCurrentLocation()
            } else {
                locationPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                        Manifest.permission.ACCESS_FINE_LOCATION,
                    ),
                )
            }
        }
    }

    val deduplicatedResults = remember(state.citySearchResults) {
        deduplicateSearchResults(state.citySearchResults)
    }
    val preparedSearchRows = remember(
        deduplicatedResults,
        state.savedCities,
        state.activeCity?.id,
        state.isUsingCurrentLocation,
    ) {
        prepareSearchResultRows(
            results = deduplicatedResults,
            savedCities = state.savedCities,
            activeCityId = state.activeCity?.id,
            isUsingCurrentLocation = state.isUsingCurrentLocation,
        )
    }
    val preparedSavedDetails = remember(state.savedCities) {
        precomputeSavedCityDetails(state.savedCities)
    }
    val tempUnit = state.settings.tempUnit
    val density = LocalDensity.current
    val useStackedGlance = shouldStackSheetAccessory(density.fontScale)
    val rowMetrics = remember(density.fontScale) { resolveCitySheetRowMetrics(density.fontScale) }
    val titleLineHeightDp = with(density) { MaterialTheme.typography.titleSmall.lineHeight.toDp() }
    val sanitizedQuery = remember(state.citySearchQuery) {
        ForecastEndpoints.sanitizeGeocodingQuery(state.citySearchQuery)
    }

    SkysplitScrollableSheet(
        title = "Cities",
        onDismiss = onDismiss,
        bodySpacing = 14.dp,
        bottomPadding = 24.dp,
    ) {
            // Calm borderless soft-wash search input matching SettingsSheet aesthetic
            MinimalTextField(
                value = state.citySearchQuery,
                onValueChange = onUpdateQuery,
                placeholder = "Search city or region…",
                borderless = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = { onRetrySearch() },
                leading = {
                    SearchGlyph(
                        color = LocalContentColor.current,
                        size = rowMetrics.searchGlyphDp.dp,
                    )
                },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.isSearchingCities) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .size(rowMetrics.searchSpinnerDp.dp)
                                    .semantics { contentDescription = "Searching cities" },
                                strokeWidth = 1.5.dp,
                                color = colors.softInk,
                            )
                        }
                        if (state.citySearchQuery.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button, onClick = onClearSearch)
                                    .semantics { contentDescription = "Clear search" },
                                contentAlignment = Alignment.Center,
                            ) {
                                CloseGlyph(
                                    color = colors.softInk,
                                    size = rowMetrics.searchClearGlyphDp.dp,
                                )
                            }
                        }
                    }
                },
            )

            // Hairline-editorial Current Location row (matches SavedCityRow — zero wash card stack)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val currentLocationCity = state.currentLocationCity
                    ?: state.activeCity?.takeIf { state.isUsingCurrentLocation }
                val currentLocationGlance = currentLocationCity?.let { state.cityGlances[it.id] }
                val activeLocLines = remember(currentLocationCity, density.fontScale) {
                    if (currentLocationCity == null) {
                        listOf("Use device location")
                    } else {
                        formatWrappedMetadataLines(
                            parts = listOf(currentLocationCity.name, currentLocationCity.subtitle),
                            fontScale = density.fontScale,
                        )
                    }
                }
                val activeLocName = currentLocationCity?.let { city ->
                    if (city.subtitle.isNotBlank()) "${city.name}, ${city.subtitle}" else city.name
                }
                val currentLocCd = buildString {
                    append("Current location")
                    if (!activeLocName.isNullOrBlank()) append(", $activeLocName")
                    currentLocationGlance?.temperatureC?.let {
                        append(", ${formatTemperature(it, state.settings.tempUnit)}")
                    }
                    currentLocationGlance?.agreement?.let {
                        append(", ${agreementLabel(it)} agreement")
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .sizeIn(minHeight = 56.dp)
                        .clickable(role = Role.Button, onClick = onRequestOrUseCurrentLocation)
                        .semantics(mergeDescendants = true) {
                            selected = state.isUsingCurrentLocation
                            contentDescription = currentLocCd
                            stateDescription = if (state.isUsingCurrentLocation) "Active" else "Not active"
                        }
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = if (useStackedGlance) Alignment.Top else Alignment.CenterVertically,
                ) {
                    val locGlyphSize = rowMetrics.locationGlyphDp.dp
                    val locLeadingTopPad = if (useStackedGlance) {
                        ((titleLineHeightDp - locGlyphSize) / 2f).coerceAtLeast(0.dp)
                    } else {
                        0.dp
                    }
                    Box(
                        modifier = Modifier
                            .padding(top = locLeadingTopPad)
                            .size(width = rowMetrics.leadingGutterWidthDp.dp, height = locGlyphSize),
                        contentAlignment = Alignment.Center,
                    ) {
                        TargetLocationGlyph(
                            color = if (state.isUsingCurrentLocation) colors.ink else colors.softInk,
                            size = locGlyphSize,
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Current location",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = if (state.isUsingCurrentLocation) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = colors.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        activeLocLines.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                                maxLines = if (useStackedGlance) 3 else 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (useStackedGlance && currentLocationGlance != null) {
                            CityGlancePreview(
                                glance = currentLocationGlance,
                                timeZoneId = currentLocationCity.timeZoneId,
                                tempUnit = tempUnit,
                                use24Hour = use24Hour,
                                alignEnd = false,
                                rowMetrics = rowMetrics,
                            )
                        }
                    }
                    if (!useStackedGlance && currentLocationGlance != null) {
                        CityGlancePreview(
                            glance = currentLocationGlance,
                            timeZoneId = currentLocationCity.timeZoneId,
                            tempUnit = tempUnit,
                            use24Hour = use24Hour,
                            rowMetrics = rowMetrics,
                        )
                    }
                    if (state.isUsingCurrentLocation) {
                        val activeDotSize = rowMetrics.activeDotDp.dp
                        val dotTopPad = if (useStackedGlance) {
                            ((titleLineHeightDp - activeDotSize) / 2f).coerceAtLeast(0.dp)
                        } else {
                            0.dp
                        }
                        Box(
                            modifier = Modifier
                                .padding(top = dotTopPad)
                                .size(activeDotSize)
                                .clip(CircleShape)
                                .background(colors.ink),
                        )
                    }
                }

                if (state.locationPermissionDenied) {
                    Text(
                        text = "Location permission denied. Grant access in system settings or pick a city below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.caution,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
            }

            // Live search results
            if (state.citySearchQuery.isNotBlank()) {
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                SheetSectionLabel(text = "Search results")

                when {
                    sanitizedQuery.length < 2 -> {
                        Text(
                            text = "Type at least 2 characters to search",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.softInk,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }

                    state.citySearchError != null && !state.isSearchingCities -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.semantics(mergeDescendants = true) {},
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(rowMetrics.errorDotDp.dp)
                                        .clip(CircleShape)
                                        .background(colors.danger),
                                )
                                Text(
                                    text = state.citySearchError,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.danger,
                                )
                            }
                            MinimalOutlineButton(
                                label = "Retry search",
                                onClick = onRetrySearch,
                                modifier = if (useStackedGlance) Modifier.fillMaxWidth() else Modifier,
                            )
                        }
                    }

                    deduplicatedResults.isEmpty() && state.isSearchingCities -> {
                        Text(
                            text = "Searching cities…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.softInk,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }

                    deduplicatedResults.isEmpty() && !state.isSearchingCities -> {
                        Text(
                            text = "No matching cities for \"$sanitizedQuery\"",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.softInk,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }

                    else -> {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            preparedSearchRows.forEachIndexed { index, row ->
                                key(row.city.id) {
                                    if (index > 0) {
                                        HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                                    }
                                    SearchResultRow(
                                        row = row,
                                        isLargeFont = useStackedGlance,
                                        onAddCity = onAddCity,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Saved cities list — reflects active default city cleanly without false empty card-soup
            if (state.savedCities.isEmpty() && state.citySearchQuery.isBlank()) {
                val activeFallbackCity = state.activeCity?.takeIf { !state.isUsingCurrentLocation }
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                if (activeFallbackCity != null) {
                    SheetSectionLabel(text = "Active")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 56.dp)
                            .clickable(role = Role.Button) { onDismiss() }
                            .semantics(mergeDescendants = true) {
                                selected = true
                                stateDescription = "Active"
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = if (useStackedGlance) Alignment.Top else Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val activeDotSize = rowMetrics.activeDotDp.dp
                        val activeDotTopPad = if (useStackedGlance) {
                            ((titleLineHeightDp - activeDotSize) / 2f).coerceAtLeast(0.dp)
                        } else {
                            0.dp
                        }
                        Box(
                            modifier = Modifier
                                .padding(top = activeDotTopPad)
                                .size(width = rowMetrics.leadingGutterWidthDp.dp, height = activeDotSize),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(activeDotSize)
                                    .clip(CircleShape)
                                    .background(colors.ink),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = activeFallbackCity.name,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (activeFallbackCity.subtitle.isNotBlank()) {
                                Text(
                                    text = activeFallbackCity.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.softInk,
                                    maxLines = if (useStackedGlance) 3 else 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (useStackedGlance) {
                                state.cityGlances[activeFallbackCity.id]?.let { glance ->
                                    CityGlancePreview(
                                        glance = glance,
                                        timeZoneId = activeFallbackCity.timeZoneId,
                                        tempUnit = tempUnit,
                                        use24Hour = use24Hour,
                                        alignEnd = false,
                                        rowMetrics = rowMetrics,
                                    )
                                }
                            }
                        }
                        if (!useStackedGlance) {
                            state.cityGlances[activeFallbackCity.id]?.let { glance ->
                                CityGlancePreview(
                                    glance = glance,
                                    timeZoneId = activeFallbackCity.timeZoneId,
                                    tempUnit = tempUnit,
                                    use24Hour = use24Hour,
                                    rowMetrics = rowMetrics,
                                )
                            }
                        }
                    }
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                }
                Text(
                    text = "Search above to add cities.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                    modifier = Modifier.padding(top = 2.dp),
                )
            } else if (state.savedCities.isNotEmpty()) {
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SheetSectionLabel(text = "Saved", modifier = Modifier.weight(1f))
                    if (canReorder) {
                        InlineActionTextButton(
                            label = if (isReordering) "Done" else "Reorder",
                            onClick = reorderMode::toggle,
                            description = if (isReordering) "Done reordering" else "Reorder saved cities",
                        )
                    }
                }
                Column(modifier = Modifier.fillMaxWidth()) {
                    state.savedCities.forEachIndexed { index, city ->
                        key(city.id) {
                            if (index > 0) {
                                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                            }
                            SavedCityRow(
                                city = city,
                                detail = preparedSavedDetails[city.id].orEmpty(),
                                isActive = !state.isUsingCurrentLocation && state.activeCity?.id == city.id,
                                glance = state.cityGlances[city.id],
                                tempUnit = tempUnit,
                                use24Hour = use24Hour,
                                useStackedGlance = useStackedGlance,
                                rowMetrics = rowMetrics,
                                index = index,
                                count = state.savedCities.size,
                                isReordering = isReordering,
                                onSelectCity = onSelectCity,
                                onRemoveCity = onRemoveCity,
                                onMoveCity = onMoveCity,
                                onTapMove = { up ->
                                    val now = SystemClock.uptimeMillis()
                                    onMoveCity(moveTaps.cityToMove(state.savedCities, index, up, now), up)
                                },
                            )
                        }
                    }
                }
            }
    }
}

@androidx.compose.runtime.Immutable
internal data class SearchResultRowModel(
    val city: City,
    val detail: String,
    val isAlreadySaved: Boolean,
    val isAlreadyActive: Boolean,
    val actionLabel: String,
    val contentDescription: String,
)

@Composable
private fun SearchResultRow(
    row: SearchResultRowModel,
    isLargeFont: Boolean,
    onAddCity: (City) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val onClick = remember(row.city, onAddCity) { { onAddCity(row.city) } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = row.contentDescription
                selected = row.isAlreadyActive
            }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = row.city.name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (row.detail.isNotBlank()) {
                val detailLines = remember(row.detail, isLargeFont) {
                    splitMiddotSeparatedLines(row.detail, if (isLargeFont) 2.0f else 1.0f)
                }
                detailLines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.softInk,
                        maxLines = if (isLargeFont) 3 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Text(
            text = row.actionLabel,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = if (row.isAlreadySaved) colors.softInk else colors.ink,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

@Composable
private fun SavedCityRow(
    city: City,
    detail: String,
    isActive: Boolean,
    glance: CityGlance?,
    tempUnit: TempUnit,
    use24Hour: Boolean,
    useStackedGlance: Boolean,
    rowMetrics: CitySheetRowMetrics,
    index: Int,
    count: Int,
    isReordering: Boolean,
    onSelectCity: (City) -> Unit,
    onRemoveCity: (City) -> Unit,
    onMoveCity: (City, Boolean) -> Unit,
    onTapMove: (Boolean) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val titleLineHeightDp = with(density) { MaterialTheme.typography.titleSmall.lineHeight.toDp() }
    val onSelect = remember(city, onSelectCity) { { onSelectCity(city) } }
    val onRemove = remember(city, onRemoveCity) { { onRemoveCity(city) } }
    val rowContentDescription = remember(city.name, detail, glance?.temperatureC, glance?.agreement, tempUnit) {
        buildString {
            append(city.name)
            if (detail.isNotBlank()) append(", $detail")
            glance?.temperatureC?.let {
                append(", ${formatTemperature(it, tempUnit)}")
            }
            glance?.agreement?.let {
                append(", ${agreementLabel(it)} agreement")
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = 56.dp)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .sizeIn(minHeight = 48.dp)
                .then(if (isReordering) Modifier else Modifier.clickable(role = Role.Button, onClick = onSelect))
                .semantics(mergeDescendants = true) {
                    selected = isActive
                    // With its place, so that TalkBack says where the city went.
                    stateDescription = (if (isActive) "Active" else "Not active") +
                        if (count > 1) ", ${index + 1} of $count" else ""
                    contentDescription = rowContentDescription
                    customActions = listOfNotNull(
                        moveAction("Move up", index > 0) { onMoveCity(city, true) },
                        moveAction("Move down", index < count - 1) { onMoveCity(city, false) },
                    )
                },
            verticalAlignment = if (useStackedGlance) Alignment.Top else Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val activeDotSize = rowMetrics.activeDotDp.dp
            val dotTopPad = if (useStackedGlance) {
                ((titleLineHeightDp - activeDotSize) / 2f).coerceAtLeast(0.dp)
            } else {
                0.dp
            }
            Box(
                modifier = Modifier
                    .padding(top = dotTopPad)
                    .size(width = rowMetrics.leadingGutterWidthDp.dp, height = activeDotSize),
                contentAlignment = Alignment.Center,
            ) {
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .size(activeDotSize)
                            .clip(CircleShape)
                            .background(colors.ink),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = city.name,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detail.isNotBlank()) {
                    val detailLines = remember(detail, useStackedGlance) {
                        splitMiddotSeparatedLines(detail, if (useStackedGlance) 2.0f else 1.0f)
                    }
                    detailLines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = colors.softInk,
                            maxLines = if (useStackedGlance) 3 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (useStackedGlance && glance != null && !isReordering) {
                    CityGlancePreview(
                        glance = glance,
                        timeZoneId = city.timeZoneId,
                        tempUnit = tempUnit,
                        use24Hour = use24Hour,
                        alignEnd = false,
                        rowMetrics = rowMetrics,
                    )
                }
            }

            if (!useStackedGlance && glance != null && !isReordering) {
                CityGlancePreview(
                    glance = glance,
                    timeZoneId = city.timeZoneId,
                    tempUnit = tempUnit,
                    use24Hour = use24Hour,
                    rowMetrics = rowMetrics,
                )
            }
        }

        if (isReordering) {
            Row {
                MoveCityButton(city, up = true, enabled = index > 0, rowMetrics, onTapMove)
                MoveCityButton(city, up = false, enabled = index < count - 1, rowMetrics, onTapMove)
            }
            return@Row
        }

        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onRemove)
                .semantics { contentDescription = "Remove ${city.name}" },
            contentAlignment = Alignment.Center,
        ) {
            CloseGlyph(
                color = colors.softInk,
                size = rowMetrics.removeGlyphDp.dp,
            )
        }
    }
}

/** Whether the buttons that move the cities are shown. It ends when there is nothing to reorder anymore. */
internal class ReorderMode {
    var isOn by mutableStateOf(false)
        private set

    fun toggle() {
        isOn = !isOn
    }

    fun onCityCount(count: Int) {
        if (!isPossible(count)) isOn = false
    }

    companion object {
        fun isPossible(count: Int): Boolean = count > 1
    }
}

/**
 * After a move, the button of another city is where the finger is. Quick taps there go on moving the first city,
 * instead of moving the other one, which would undo the move.
 */
internal class MoveTaps {
    private var cityId = ""
    private var index = -1
    private var up = false
    private var lastTapMillis = 0L

    /** The city to move for a tap on the button of the one at [index]. */
    fun cityToMove(cities: List<City>, index: Int, up: Boolean, nowMillis: Long): City {
        val isNext = index == this.index && up == this.up && nowMillis - lastTapMillis <= QUICK_TAP_MILLIS
        // A sync may have removed the first city in the meantime. The taps are then for the one that is there.
        val city = cities.firstOrNull { isNext && it.id == cityId } ?: cities[index]
        cityId = city.id
        this.index = index
        this.up = up
        lastTapMillis = nowMillis
        return city
    }

    companion object {
        const val QUICK_TAP_MILLIS = 700L
    }
}

private fun moveAction(label: String, isPossible: Boolean, move: () -> Unit): CustomAccessibilityAction? =
    if (!isPossible) null else CustomAccessibilityAction(label) { move(); true }

@Composable
private fun MoveCityButton(
    city: City,
    up: Boolean,
    enabled: Boolean,
    rowMetrics: CitySheetRowMetrics,
    onTapMove: (Boolean) -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .alpha(if (enabled) 1f else 0.3f)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button) { onTapMove(up) }
            .semantics { contentDescription = "Move ${city.name} ${if (up) "up" else "down"}" },
        contentAlignment = Alignment.Center,
    ) {
        ChevronDisclosureGlyph(
            expanded = up,
            color = LocalSkysplitColors.current.ink,
            size = rowMetrics.removeGlyphDp.dp,
        )
    }
}

@androidx.compose.runtime.Immutable
internal data class CitySheetRowMetrics(
    val leadingGutterWidthDp: Float,
    val locationGlyphDp: Float,
    val activeDotDp: Float,
    val agreementDotDp: Float,
    val weatherGlyphDp: Float,
    val rainDropGlyphDp: Float,
    val removeGlyphDp: Float,
    val glanceItemSpacingDp: Float,
    val rainItemSpacingDp: Float,
    val searchGlyphDp: Float = 18f,
    val searchClearGlyphDp: Float = 16f,
    val searchSpinnerDp: Float = 16f,
    val errorDotDp: Float = 6.5f,
)

/**
 * Pure proportional glyph & gutter sizing for [CitySheet] rows and search chrome across
 * `1.0x–2.0x` font scales. Unifies the leading indicator gutter across `Current location` and all
 * saved-city rows so every city name shares one razor-straight vertical left spine while scaling
 * search and row micro-glyphs cleanly inside `>= 48dp` touch targets.
 */
internal fun resolveCitySheetRowMetrics(fontScale: Float): CitySheetRowMetrics {
    val safeScale = if (fontScale.isFinite()) fontScale.coerceIn(1f, 2.2f) else 1f
    val t = ((safeScale - 1f) / 1.0f).coerceIn(0f, 1f)
    return CitySheetRowMetrics(
        leadingGutterWidthDp = 18f + 4f * t,
        locationGlyphDp = 18f + 4f * t,
        activeDotDp = 8f + 3f * t,
        agreementDotDp = 6f + 4.5f * t,
        weatherGlyphDp = 15f + 7f * t,
        rainDropGlyphDp = 8f + 4f * t,
        removeGlyphDp = 16f + 6f * t,
        glanceItemSpacingDp = 5f + 3f * t,
        rainItemSpacingDp = 3f + 2f * t,
        searchGlyphDp = 18f + 6f * t,
        searchClearGlyphDp = 16f + 6f * t,
        searchSpinnerDp = 16f + 4f * t,
        errorDotDp = 6.5f + 3.5f * t,
    )
}

/**
 * Compact cached temperature, agreement dot, weather glyph, and 12-hour rain summary
 * shown inline inside `CitySheet` with zero extra network calls.
 */
@Composable
private fun CityGlancePreview(
    glance: CityGlance,
    timeZoneId: String,
    tempUnit: TempUnit,
    use24Hour: Boolean,
    rowMetrics: CitySheetRowMetrics,
    alignEnd: Boolean = true,
) {
    val colors = LocalSkysplitColors.current
    val formatted = remember(glance, timeZoneId, tempUnit, use24Hour) {
        val tempText = glance.temperatureC?.let { formatTemperature(it, tempUnit) }
            ?: return@remember null
        val rainLabel = when {
            glance.isRainExpected && glance.isRainNow -> "Rain now"
            glance.isRainExpected && glance.rainStartMillis != null ->
                bindNonBreakingWeatherUnits("Rain ${formatClockTime(glance.rainStartMillis, timeZoneId, use24Hour)}")
            glance.isRainExpected && glance.rainReportingModelCount >= 2 ->
                "${glance.rainyModelCount}/${glance.rainReportingModelCount} rain"
            glance.isRainExpected -> "Rain · 12\u00A0h"
            else -> null
        }
        val spreadLabel = glance.spreadC?.let { Formatters.formatHalfSpread(it, tempUnit) }
        Triple(tempText, rainLabel, spreadLabel)
    } ?: return
    val (tempText, rainLabel, spreadLabel) = formatted

    Column(
        modifier = Modifier.alpha(if (glance.isStale) 0.82f else 1f),
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(rowMetrics.glanceItemSpacingDp.dp),
        ) {
            if (glance.weatherCode != null) {
                WeatherConditionGlyph(
                    weatherCode = glance.weatherCode,
                    isDaylight = glance.isDaylight,
                    size = rowMetrics.weatherGlyphDp.dp,
                )
            }
            Text(
                text = tempText,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = colors.ink,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (glance.agreement != null) {
                Box(
                    modifier = Modifier
                        .size(rowMetrics.agreementDotDp.dp)
                        .clip(CircleShape)
                        .background(colors.agreementColor(glance.agreement)),
                )
            }
        }
        if (rainLabel != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(rowMetrics.rainItemSpacingDp.dp),
            ) {
                RainDropGlyph(
                    color = colors.rainColor,
                    filled = true,
                    size = rowMetrics.rainDropGlyphDp.dp,
                )
                Text(
                    text = rainLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.rainColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else if (spreadLabel != null) {
            Text(
                text = spreadLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = colors.softInk,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun deduplicateSearchResults(results: List<City>): List<City> {
    if (results.isEmpty()) return emptyList()
    val disambiguated = Formatters.disambiguateCities(results).map { it.city }
    val seen = LinkedHashSet<String>(disambiguated.size)
    return disambiguated.filter { city ->
        val key = "${Formatters.foldForComparison(city.name)}|${Formatters.foldForComparison(city.subtitle)}|${city.coordKey}"
        seen.add(key)
    }
}

internal fun precomputeSavedCityDetails(savedCities: List<City>): Map<String, String> {
    if (savedCities.isEmpty()) return emptyMap()
    val keys = ArrayList<String>(savedCities.size)
    val counts = HashMap<String, Int>(savedCities.size)
    for (city in savedCities) {
        val k = "${Formatters.foldForComparison(city.name)}|${Formatters.foldForComparison(city.subtitle)}"
        keys.add(k)
        counts[k] = (counts[k] ?: 0) + 1
    }
    val result = HashMap<String, String>(savedCities.size)
    for (i in savedCities.indices) {
        val city = savedCities[i]
        val isDup = (counts[keys[i]] ?: 0) > 1
        result[city.id] = buildList(2) {
            if (city.subtitle.isNotBlank()) add(city.subtitle)
            if (isDup) {
                val coords = formatRoundedCoords(city)
                if (coords.isNotEmpty()) add(coords)
            }
        }.joinToString(" · ")
    }
    return result
}

internal fun prepareSearchResultRows(
    results: List<City>,
    savedCities: List<City>,
    activeCityId: String?,
    isUsingCurrentLocation: Boolean,
): List<SearchResultRowModel> {
    if (results.isEmpty()) return emptyList()
    val keys = ArrayList<String>(results.size)
    val counts = HashMap<String, Int>(results.size)
    for (city in results) {
        val k = "${Formatters.foldForComparison(city.name)}|${Formatters.foldForComparison(city.subtitle)}"
        keys.add(k)
        counts[k] = (counts[k] ?: 0) + 1
    }
    return results.mapIndexed { idx, city ->
        val showCoords = (counts[keys[idx]] ?: 0) > 1 || city.subtitle.isBlank()
        val detail = buildList(2) {
            if (city.subtitle.isNotBlank()) add(city.subtitle)
            if (showCoords) {
                val coords = formatRoundedCoords(city)
                if (coords.isNotEmpty()) add(coords)
            }
        }.joinToString(" · ")
        val existingSaved = savedCities.firstOrNull { Formatters.isSameCity(it, city) }
        val isAlreadyActive = existingSaved != null &&
            !isUsingCurrentLocation &&
            activeCityId == existingSaved.id
        val actionLabel = when {
            isAlreadyActive -> "Active"
            existingSaved != null -> "Saved"
            else -> "Add"
        }
        val rowCd = buildString {
            append(city.name)
            if (detail.isNotBlank()) append(", $detail")
            when {
                isAlreadyActive -> append(". Already active.")
                existingSaved != null -> append(". Already saved. Tap to select.")
                else -> append(". Tap to add city.")
            }
        }
        SearchResultRowModel(
            city = city,
            detail = detail,
            isAlreadySaved = existingSaved != null,
            isAlreadyActive = isAlreadyActive,
            actionLabel = actionLabel,
            contentDescription = rowCd,
        )
    }
}

internal fun savedCityDetailLabel(city: City, savedCities: List<City>): String =
    precomputeSavedCityDetails(savedCities)[city.id].orEmpty()

private fun formatRoundedCoords(city: City): String {
    if (!Formatters.isValidCoordinates(city.latitude, city.longitude)) return ""
    val safeLat = if (kotlin.math.abs(city.latitude) < 0.005) 0.0 else city.latitude
    val safeLon = if (kotlin.math.abs(city.longitude) < 0.005) 0.0 else city.longitude
    val latDir = if (safeLat >= 0.0) "N" else "S"
    val lonDir = if (safeLon >= 0.0) "E" else "W"
    return String.format(
        Locale.US,
        "%.2f°%s, %.2f°%s",
        kotlin.math.abs(safeLat),
        latDir,
        kotlin.math.abs(safeLon),
        lonDir,
    )
}
