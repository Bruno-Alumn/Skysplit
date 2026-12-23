package io.github.brunoalumn.skysplit.ui.sheets

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import java.util.Locale

@Composable
fun CitySheet(
    state: SkysplitUiState,
    actions: SkysplitActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val context = LocalContext.current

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

    fun requestOrUseCurrentLocation() {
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

    val deduplicatedResults = remember(state.citySearchResults) {
        deduplicateSearchResults(state.citySearchResults)
    }
    val duplicateLabelKeys = remember(deduplicatedResults) {
        deduplicatedResults
            .groupingBy { "${it.name.lowercase(Locale.ROOT)}|${it.subtitle.lowercase(Locale.ROOT)}" }
            .eachCount()
            .filterValues { it > 1 }
            .keys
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
                onValueChange = actions::updateCitySearchQuery,
                placeholder = "Search city or region…",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = colors.softInk,
                        modifier = Modifier.size(18.dp),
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
                                    .clickable(role = Role.Button) { actions.updateCitySearchQuery("") },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Clear search",
                                    tint = colors.softInk,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                },
            )

            // Prominent one-tap Current Location row
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                        .clickable(role = Role.Button, onClick = ::requestOrUseCurrentLocation)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MyLocation,
                        contentDescription = null,
                        tint = colors.ink,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Current location",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                        )
                        val activeLocName = state.activeCity
                            ?.takeIf { state.isUsingCurrentLocation }
                            ?.let { city ->
                                if (city.subtitle.isNotBlank()) "${city.name} · ${city.subtitle}" else city.name
                            }
                        Text(
                            text = activeLocName ?: "Use device GPS or network location",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.softInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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

                if (deduplicatedResults.isEmpty() && !state.isSearchingCities) {
                    Text(
                        text = "No matching cities for \"${state.citySearchQuery.trim()}\"",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.softInk,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        deduplicatedResults.forEachIndexed { index, city ->
                            if (index > 0) {
                                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                            }
                            val labelKey = "${city.name.lowercase(Locale.ROOT)}|${city.subtitle.lowercase(Locale.ROOT)}"
                            val showCoords = labelKey in duplicateLabelKeys || city.subtitle.isBlank()
                            val detail = buildList {
                                if (city.subtitle.isNotBlank()) add(city.subtitle)
                                if (showCoords) add(formatRoundedCoords(city))
                            }.joinToString(" · ")

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .sizeIn(minHeight = 56.dp)
                                    .clickable(role = Role.Button) { actions.addCity(city) }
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
                                    )
                                    if (detail.isNotBlank()) {
                                        Text(
                                            text = detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.softInk,
                                        )
                                    }
                                }
                                Text(
                                    text = "Add",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                    color = colors.ink,
                                    modifier = Modifier.padding(start = 12.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Saved cities list
            if (state.savedCities.isNotEmpty()) {
                if (state.citySearchQuery.isNotBlank()) {
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                }
                SheetSectionLabel(text = "Saved")
                Column(modifier = Modifier.fillMaxWidth()) {
                    state.savedCities.forEachIndexed { index, city ->
                        if (index > 0) {
                            HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                        }
                        val isActive = !state.isUsingCurrentLocation && state.activeCity?.id == city.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .sizeIn(minHeight = 56.dp)
                                .clickable(role = Role.Button) { actions.selectCity(city) }
                                .padding(vertical = 6.dp),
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
                                )
                                if (city.subtitle.isNotBlank()) {
                                    Text(
                                        text = city.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.softInk,
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) { actions.removeCity(city) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Remove ${city.name}",
                                    tint = colors.softInk,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun deduplicateSearchResults(results: List<City>): List<City> {
    val seen = LinkedHashSet<String>()
    return results.filter { city ->
        val key = "${city.name.trim().lowercase(Locale.ROOT)}|${city.subtitle.trim().lowercase(Locale.ROOT)}|${city.coordKey}"
        seen.add(key)
    }
}

private fun formatRoundedCoords(city: City): String {
    val latDir = if (city.latitude >= 0) "N" else "S"
    val lonDir = if (city.longitude >= 0) "E" else "W"
    return String.format(
        Locale.US,
        "%.2f°%s, %.2f°%s",
        kotlin.math.abs(city.latitude),
        latDir,
        kotlin.math.abs(city.longitude),
        lonDir,
    )
}
