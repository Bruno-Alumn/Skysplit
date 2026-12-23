package io.github.brunoalumn.skysplit.data

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.ActiveSheet
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Phase 1 compiling stub ViewModel. Phase 2 (`data` worker) replaces this with full repository wiring.
 */
class SkysplitViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(SkysplitUiState())
    val uiState: StateFlow<SkysplitUiState> = _uiState.asStateFlow()

    val actions: SkysplitActions = object : SkysplitActions {
        override fun selectTab(tab: SkysplitTab) = _uiState.update { it.copy(activeTab = tab) }
        override fun openSheet(sheet: ActiveSheet) = _uiState.update { it.copy(activeSheet = sheet) }
        override fun dismissSheet() = _uiState.update { it.copy(activeSheet = ActiveSheet.NONE) }
        override fun refresh() = Unit
        override fun selectDay(dayIndex: Int) = _uiState.update { it.copy(selectedDayIndex = dayIndex, selectedHourIndex = null) }
        override fun selectHour(hourIndex: Int?) = _uiState.update { it.copy(selectedHourIndex = hourIndex) }
        override fun selectMetric(metric: MetricKind) = _uiState.update { it.copy(selectedMetric = metric) }
        override fun setMatrixStepHours(stepHours: Int) = _uiState.update { it.copy(matrixStepHours = stepHours) }
        override fun selectOutdoorPreset(preset: OutdoorPreset) = _uiState.update {
            it.copy(settings = it.settings.copy(outdoorPreset = preset))
        }
        override fun shareComparison() = Unit
        override fun selectCity(city: City) = _uiState.update {
            it.copy(activeCity = city, isUsingCurrentLocation = city.isCurrentLocation, activeSheet = ActiveSheet.NONE)
        }
        override fun useCurrentLocation() = _uiState.update { it.copy(isUsingCurrentLocation = true) }
        override fun addCity(city: City) = _uiState.update { state ->
            val updated = (state.savedCities + city).distinctBy { it.id }
            state.copy(savedCities = updated, activeCity = city, isUsingCurrentLocation = false, activeSheet = ActiveSheet.NONE)
        }
        override fun removeCity(city: City) = _uiState.update { state ->
            state.copy(savedCities = state.savedCities.filterNot { it.id == city.id })
        }
        override fun updateCitySearchQuery(query: String) = _uiState.update { it.copy(citySearchQuery = query) }
        override fun onLocationPermissionResult(granted: Boolean) = _uiState.update {
            it.copy(locationPermissionDenied = !granted)
        }
        override fun toggleModel(model: WeatherModel) = _uiState.update { state ->
            val current = state.settings.enabledModels
            val next = if (model in current && current.size > 1) current - model else current + model
            state.copy(settings = state.settings.copy(enabledModels = next))
        }
        override fun resetModelsToDefault() = _uiState.update {
            it.copy(settings = it.settings.copy(enabledModels = WeatherModel.defaultEnabled))
        }
        override fun refreshRadar() = Unit
        override fun setRadarPlaying(playing: Boolean) = _uiState.update {
            it.copy(radarState = it.radarState.copy(isPlaying = playing))
        }
        override fun seekRadarFrame(index: Int) = _uiState.update {
            it.copy(radarState = it.radarState.copy(activeFrameIndex = index))
        }
        override fun cycleRadarSpeed() = _uiState.update { state ->
            val next = if (state.radarState.playbackSpeed == 1) 2 else 1
            state.copy(
                radarState = state.radarState.copy(playbackSpeed = next),
                settings = state.settings.copy(radarPlaybackSpeed = next),
            )
        }
        override fun toggleRadarWindOverlay() = _uiState.update { state ->
            val next = !state.radarState.showWindOverlay
            state.copy(
                radarState = state.radarState.copy(showWindOverlay = next),
                settings = state.settings.copy(radarWindOverlay = next),
            )
        }
        override fun getCachedRadarTile(url: String): Bitmap? = null
        override fun requestRadarTiles(urls: List<String>, optionalUrls: List<String>) = Unit
        override fun selectAccuracyMetric(metric: AccuracyMetric) = _uiState.update {
            it.copy(selectedAccuracyMetric = metric)
        }
        override fun verifyAccuracyNow() = Unit
        override fun setTempUnit(unit: TempUnit) = _uiState.update {
            it.copy(settings = it.settings.copy(tempUnit = unit))
        }
        override fun setWindUnit(unit: WindUnit) = _uiState.update {
            it.copy(settings = it.settings.copy(windUnit = unit))
        }
        override fun setPrecipUnit(unit: PrecipUnit) = _uiState.update {
            it.copy(settings = it.settings.copy(precipUnit = unit))
        }
        override fun setClockFormat(format: ClockFormat) = _uiState.update {
            it.copy(settings = it.settings.copy(clockFormat = format))
        }
        override fun setThemeMode(mode: ThemeMode) = _uiState.update {
            it.copy(settings = it.settings.copy(themeMode = mode))
        }
        override fun setDivergenceAlerts(enabled: Boolean) = _uiState.update {
            it.copy(settings = it.settings.copy(divergenceAlertsEnabled = enabled))
        }
        override fun setDivergenceStrict(strict: Boolean) = _uiState.update {
            it.copy(settings = it.settings.copy(divergenceStrictMode = strict))
        }
        override fun setAutoCheckUpdates(enabled: Boolean) = _uiState.update {
            it.copy(settings = it.settings.copy(autoCheckUpdates = enabled))
        }
        override fun setSyncEnabled(enabled: Boolean) = _uiState.update {
            it.copy(syncState = it.syncState.copy(isEnabled = enabled))
        }
        override fun setSyncPassphrase(passphrase: String) = _uiState.update {
            it.copy(syncState = it.syncState.copy(passphrase = passphrase))
        }
        override fun generateSyncPassphrase() = Unit
        override fun addSyncPeer(host: String) = Unit
        override fun removeSyncPeer(host: String) = Unit
        override fun pingSyncPeer(host: String) = Unit
        override fun syncNow() = Unit
        override fun startPeerDiscovery() = Unit
        override fun stopPeerDiscovery() = Unit
        override fun checkForUpdates() = Unit
        override fun downloadUpdate() = Unit
        override fun installReadyUpdate() = Unit
    }
}
