package io.github.brunoalumn.skysplit.ui.sheets

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.CityGlance
import io.github.brunoalumn.skysplit.data.network.ForecastEndpoints
import io.github.brunoalumn.skysplit.ui.models.CloseGlyph
import io.github.brunoalumn.skysplit.ui.models.RainDropGlyph
import io.github.brunoalumn.skysplit.ui.models.SearchGlyph
import io.github.brunoalumn.skysplit.ui.models.TargetLocationGlyph
import io.github.brunoalumn.skysplit.ui.models.WeatherConditionGlyph
import io.github.brunoalumn.skysplit.ui.models.agreementLabel
import io.github.brunoalumn.skysplit.ui.models.formatClockTime
import io.github.brunoalumn.skysplit.ui.models.formatTemperature
import io.github.brunoalumn.skysplit.ui.models.resolve24Hour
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
    val duplicateLabelKeys = remember(deduplicatedResults) {
        deduplicatedResults
            .groupingBy { "${Formatters.foldForComparison(it.name)}|${Formatters.foldForComparison(it.subtitle)}" }
            .eachCount()
            .filterValues { it > 1 }
            .keys
    }
    val duplicateSavedLabelKeys = remember(state.savedCities) {
        state.savedCities
            .groupingBy { "${Formatters.foldForComparison(it.name)}|${Formatters.foldForComparison(it.subtitle)}" }
            .eachCount()
            .filterValues { it > 1 }
            .keys
    }
    val useStackedGlance = LocalDensity.current.fontScale >= 1.5f
    val sanitizedQuery = remember(state.citySearchQuery) {
        ForecastEndpoints.sanitizeGeocodingQuery(state.citySearchQuery)
    }

    SkysplitBottomSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SheetHeader(
                title = "Cities",
                onDismiss = onDismiss,
            )

            // Instant search input with clear button & progress indicator
            MinimalTextField(
                value = state.citySearchQuery,
                onValueChange = onUpdateQuery,
                placeholder = "Search city or region…",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = { onRetrySearch() },
                leading = {
                    SearchGlyph(
                        color = colors.softInk,
                        size = 18.dp,
                    )
                },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.isSearchingCities) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .size(16.dp),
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
                                    size = 16.dp,
                                )
                            }
                        }
                    }
                },
            )

            // Prominent one-tap Current Location row
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val currentLocationCity = state.currentLocationCity
                    ?: state.activeCity?.takeIf { state.isUsingCurrentLocation }
                val currentLocationGlance = currentLocationCity?.let { state.cityGlances[it.id] }
                val activeLocName = currentLocationCity?.let { city ->
                    if (city.subtitle.isNotBlank()) "${city.name} · ${city.subtitle}" else city.name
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
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.wash)
                        .border(
                            width = 1.dp,
                            color = if (state.isUsingCurrentLocation) colors.ink else colors.hairline,
                            shape = RoundedCornerShape(16.dp),
                        )
                        .clickable(role = Role.Button, onClick = onRequestOrUseCurrentLocation)
                        .semantics(mergeDescendants = true) {
                            selected = state.isUsingCurrentLocation
                            contentDescription = currentLocCd
                            stateDescription = if (state.isUsingCurrentLocation) "Active" else "Not active"
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TargetLocationGlyph(
                        color = colors.ink,
                        size = 18.dp,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Current location",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = activeLocName ?: "Use device GPS or network location",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.softInk,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (useStackedGlance && currentLocationGlance != null) {
                            CityGlancePreview(
                                glance = currentLocationGlance,
                                timeZoneId = currentLocationCity.timeZoneId,
                                settings = state.settings,
                                use24Hour = use24Hour,
                                alignEnd = false,
                            )
                        }
                    }
                    if (!useStackedGlance && currentLocationGlance != null) {
                        CityGlancePreview(
                            glance = currentLocationGlance,
                            timeZoneId = currentLocationCity.timeZoneId,
                            settings = state.settings,
                            use24Hour = use24Hour,
                        )
                    }
                    if (state.isUsingCurrentLocation) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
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
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }

            // Live search results
            if (state.citySearchQuery.isNotBlank()) {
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
                                .clip(RoundedCornerShape(14.dp))
                                .background(colors.wash)
                                .border(1.dp, colors.hairline, RoundedCornerShape(14.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = state.citySearchError,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.danger,
                            )
                            MinimalOutlineButton(
                                label = "Retry search",
                                onClick = onRetrySearch,
                            )
                        }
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
                            deduplicatedResults.forEachIndexed { index, city ->
                                key(city.id) {
                                    if (index > 0) {
                                        HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                                    }
                                    val labelKey = "${Formatters.foldForComparison(city.name)}|${Formatters.foldForComparison(city.subtitle)}"
                                    val showCoords = labelKey in duplicateLabelKeys || city.subtitle.isBlank()
                                    val detail = buildList {
                                        if (city.subtitle.isNotBlank()) add(city.subtitle)
                                        if (showCoords) {
                                            val coords = formatRoundedCoords(city)
                                            if (coords.isNotEmpty()) add(coords)
                                        }
                                    }.joinToString(" · ")
                                    val existingSaved = state.savedCities.firstOrNull { Formatters.isSameCity(it, city) }
                                    val isAlreadyActive = existingSaved != null &&
                                        !state.isUsingCurrentLocation &&
                                        state.activeCity?.id == existingSaved.id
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

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .sizeIn(minHeight = 56.dp)
                                            .clickable(role = Role.Button) { actions.addCity(city) }
                                            .semantics(mergeDescendants = true) {
                                                contentDescription = rowCd
                                                selected = isAlreadyActive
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
                                                text = city.name,
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                                                color = colors.ink,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (detail.isNotBlank()) {
                                                Text(
                                                    text = detail,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.softInk,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        Text(
                                            text = actionLabel,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                            color = if (existingSaved != null) colors.softInk else colors.ink,
                                            modifier = Modifier.padding(start = 12.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Saved cities list or calm empty/onboarding prompt
            if (state.savedCities.isEmpty() && state.citySearchQuery.isBlank()) {
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.wash)
                        .border(1.dp, colors.hairline, RoundedCornerShape(14.dp))
                        .semantics(mergeDescendants = true) {}
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "No saved cities yet",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                        color = colors.ink,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "Search above to add cities and compare models side by side. Swipe the city name in the top bar anytime to switch.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.softInk,
                    )
                }
            } else if (state.savedCities.isNotEmpty()) {
                if (state.citySearchQuery.isNotBlank()) {
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                }
                SheetSectionLabel(text = "Saved")
                Column(modifier = Modifier.fillMaxWidth()) {
                    state.savedCities.forEachIndexed { index, city ->
                        key(city.id) {
                            if (index > 0) {
                                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                            }
                            val isActive = !state.isUsingCurrentLocation && state.activeCity?.id == city.id
                            val glance = state.cityGlances[city.id]
                            val savedLabelKey = "${Formatters.foldForComparison(city.name)}|${Formatters.foldForComparison(city.subtitle)}"
                            val savedDetail = buildList {
                                if (city.subtitle.isNotBlank()) add(city.subtitle)
                                if (savedLabelKey in duplicateSavedLabelKeys) {
                                    val coords = formatRoundedCoords(city)
                                    if (coords.isNotEmpty()) add(coords)
                                }
                            }.joinToString(" · ")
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
                                        .clickable(role = Role.Button) { actions.selectCity(city) }
                                        .semantics(mergeDescendants = true) {
                                            selected = isActive
                                            stateDescription = if (isActive) "Active" else "Not active"
                                            contentDescription = buildString {
                                                append(city.name)
                                                if (savedDetail.isNotBlank()) append(", $savedDetail")
                                                glance?.temperatureC?.let {
                                                    append(", ${formatTemperature(it, state.settings.tempUnit)}")
                                                }
                                                glance?.agreement?.let {
                                                    append(", ${agreementLabel(it)} agreement")
                                                }
                                            }
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(
                                        modifier = Modifier.size(10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (isActive) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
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
                                        if (savedDetail.isNotBlank()) {
                                            Text(
                                                text = savedDetail,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.softInk,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (useStackedGlance && glance != null) {
                                            CityGlancePreview(
                                                glance = glance,
                                                timeZoneId = city.timeZoneId,
                                                settings = state.settings,
                                                use24Hour = use24Hour,
                                                alignEnd = false,
                                            )
                                        }
                                    }

                                    if (!useStackedGlance && glance != null) {
                                        CityGlancePreview(
                                            glance = glance,
                                            timeZoneId = city.timeZoneId,
                                            settings = state.settings,
                                            use24Hour = use24Hour,
                                        )
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { actions.removeCity(city) }
                                        .semantics { contentDescription = "Remove ${city.name}" },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CloseGlyph(
                                        color = colors.softInk,
                                        size = 16.dp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Compact cached temperature, agreement dot, weather glyph, and 12-hour rain summary
 * shown inline inside `CitySheet` with zero extra network calls.
 */
@Composable
private fun CityGlancePreview(
    glance: CityGlance,
    timeZoneId: String,
    settings: AppSettings,
    use24Hour: Boolean,
    alignEnd: Boolean = true,
) {
    val colors = LocalSkysplitColors.current
    val formatted = remember(glance, timeZoneId, settings.tempUnit, use24Hour) {
        val tempText = glance.temperatureC?.let { formatTemperature(it, settings.tempUnit) }
            ?: return@remember null
        val rainLabel = when {
            glance.isRainExpected && glance.isRainNow -> "Rain now"
            glance.isRainExpected && glance.rainStartMillis != null ->
                "Rain ${formatClockTime(glance.rainStartMillis, timeZoneId, use24Hour)}"
            glance.isRainExpected && glance.rainReportingModelCount >= 2 ->
                "${glance.rainyModelCount}/${glance.rainReportingModelCount} rain"
            glance.isRainExpected -> "Rain · 12 h"
            else -> null
        }
        val spreadLabel = glance.spreadC?.let { Formatters.formatHalfSpread(it, settings.tempUnit) }
        Triple(tempText, rainLabel, spreadLabel)
    } ?: return
    val (tempText, rainLabel, spreadLabel) = formatted

    Column(
        modifier = Modifier.alpha(if (glance.isStale) 0.72f else 1f),
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (glance.weatherCode != null) {
                WeatherConditionGlyph(
                    weatherCode = glance.weatherCode,
                    isDaylight = glance.isDaylight,
                    size = 15.dp,
                )
            }
            Text(
                text = tempText,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                maxLines = 1,
                softWrap = false,
            )
            if (glance.agreement != null) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(colors.agreementColor(glance.agreement)),
                )
            }
        }
        if (rainLabel != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                RainDropGlyph(
                    color = colors.rainColor,
                    filled = true,
                    size = 8.dp,
                )
                Text(
                    text = rainLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.rainColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        } else if (spreadLabel != null) {
            Text(
                text = spreadLabel,
                style = MaterialTheme.typography.labelSmall,
                color = colors.softInk,
                maxLines = 1,
                softWrap = false,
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

internal fun savedCityDetailLabel(city: City, savedCities: List<City>): String {
    val labelKey = "${Formatters.foldForComparison(city.name)}|${Formatters.foldForComparison(city.subtitle)}"
    val hasDuplicateLabel = savedCities.count {
        "${Formatters.foldForComparison(it.name)}|${Formatters.foldForComparison(it.subtitle)}" == labelKey
    } > 1
    return buildList {
        if (city.subtitle.isNotBlank()) add(city.subtitle)
        if (hasDuplicateLabel) {
            val coords = formatRoundedCoords(city)
            if (coords.isNotEmpty()) add(coords)
        }
    }.joinToString(" · ")
}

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
