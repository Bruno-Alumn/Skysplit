package io.github.brunoalumn.skysplit.core.contract

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import io.github.brunoalumn.skysplit.core.engine.AccuracyExportFormat
import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.AccuracySummary
import io.github.brunoalumn.skysplit.core.model.ActiveSheet
import io.github.brunoalumn.skysplit.core.model.AirQualityForecast
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.CacheDiagnosticsSnapshot
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.CityGlance
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.OutdoorPreset
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.RadarState
import io.github.brunoalumn.skysplit.core.model.SettingsScrollTarget
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.core.model.SyncState
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.core.model.UpdateState
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit

/**
 * Single immutable reactive state snapshot for Skysplit 2.0 UI.
 * Annotated with [Immutable] so Compose skips recomposing subtrees whose inputs did not change.
 */
@Immutable
data class SkysplitUiState(
    val isHydrated: Boolean = false,
    val activeCity: City? = null,
    val currentLocationCity: City? = null,
    val savedCities: List<City> = emptyList(),
    val cityGlances: Map<String, CityGlance> = emptyMap(),
    val isUsingCurrentLocation: Boolean = true,
    val locationPermissionDenied: Boolean = false,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
    val comparisonData: ComparisonData? = null,
    val airQuality: AirQualityForecast? = null,
    val officialWarnings: List<WeatherAdvisory> = emptyList(),
    val selectedDayIndex: Int = 0,
    val selectedHourIndex: Int? = null,
    val selectedMetric: MetricKind = MetricKind.TEMP,
    val matrixStepHours: Int = 3,
    val radarState: RadarState = RadarState(),
    val accuracySummary: AccuracySummary? = null,
    val selectedAccuracyMetric: AccuracyMetric = AccuracyMetric.OVERALL,
    val settings: AppSettings = AppSettings(),
    val cacheDiagnostics: CacheDiagnosticsSnapshot? = null,
    val syncState: SyncState = SyncState(),
    val updateState: UpdateState = UpdateState(),
    val activeTab: SkysplitTab = SkysplitTab.MODELS,
    val activeSheet: ActiveSheet = ActiveSheet.NONE,
    val settingsScrollTarget: SettingsScrollTarget? = null,
    val citySearchQuery: String = "",
    val citySearchResults: List<City> = emptyList(),
    val isSearchingCities: Boolean = false,
    val citySearchError: String? = null,
)

/**
 * UI action contract decoupling all Compose screens and sheets from concrete data repositories.
 */
@Stable
interface SkysplitActions {
    // Navigation & sheets
    fun selectTab(tab: SkysplitTab)
    fun openSheet(sheet: ActiveSheet)
    fun openAemetSettings()
    fun dismissSheet()

    // Forecast & comparison
    fun refresh()
    fun selectDay(dayIndex: Int)
    fun selectHour(hourIndex: Int?)
    fun selectMetric(metric: MetricKind)
    fun setMatrixStepHours(stepHours: Int)
    fun selectOutdoorPreset(preset: OutdoorPreset)
    fun updateCustomOutdoorThresholds(thresholds: CustomOutdoorThresholds)
    fun shareComparison()

    // Cities & location
    fun selectCity(city: City)
    fun stepCity(delta: Int)
    fun useCurrentLocation()
    fun addCity(city: City)
    fun removeCity(city: City)

    /** Moves a saved city one place up or down in the list. */
    fun moveCity(city: City, up: Boolean)
    fun updateCitySearchQuery(query: String)
    fun retryCitySearch()
    fun onLocationPermissionResult(granted: Boolean)

    // Weather models
    fun toggleModel(model: WeatherModel)
    fun resetModelsToDefault()

    // Radar
    fun refreshRadar()

    /** Asks for the list of images without saying so on screen, unless it has been asked for already. */
    fun refreshRadarQuietly()
    fun syncRadarFreshness() = Unit
    fun setRadarPlaying(playing: Boolean)
    fun seekRadarFrame(index: Int)
    fun cycleRadarSpeed()
    fun toggleRadarWindOverlay()
    fun toggleRadarRangeRings()
    fun toggleRadarCityPins()
    fun getCachedRadarTile(url: String): Bitmap?
    /** Whether a tile that was requested has loaded, or failed by itself. */
    fun isRadarTileSettled(url: String): Boolean
    /** @param awaitedUrls the tiles of an image that playback waits for while it shows others. */
    fun requestRadarTiles(
        urls: List<String>,
        optionalUrls: List<String> = emptyList(),
        awaitedUrls: List<String> = emptyList(),
    )

    // Accuracy
    fun selectAccuracyMetric(metric: AccuracyMetric)
    fun verifyAccuracyNow()
    fun exportAccuracy(format: AccuracyExportFormat)

    // Settings
    fun setTempUnit(unit: TempUnit)
    fun setWindUnit(unit: WindUnit)
    fun setPrecipUnit(unit: PrecipUnit)
    fun setPressureUnit(unit: PressureUnit)
    fun setClockFormat(format: ClockFormat)
    fun setThemeMode(mode: ThemeMode)
    fun setDivergenceAlerts(enabled: Boolean)
    fun setDivergenceStrict(strict: Boolean)
    fun setRainStartingAlerts(enabled: Boolean)
    fun setSevereWeatherAlerts(enabled: Boolean)
    fun setAlertRainThresholdMm(thresholdMm: Double)
    fun setAlertTempSpreadC(thresholdC: Double)
    fun setQuietHoursEnabled(enabled: Boolean)
    fun setQuietHoursWindow(startHour: Int, endHour: Int)
    fun setWeightConsensusByAccuracy(enabled: Boolean)
    fun setShowAirQuality(enabled: Boolean)
    fun setAqiScale(scale: AqiScale)
    fun setAutoCheckUpdates(enabled: Boolean)
    fun refreshCacheDiagnostics()
    fun clearRadarTileCache()

    // Tailscale peer sync
    fun setSyncEnabled(enabled: Boolean)
    fun setSyncPassphrase(passphrase: String)
    fun generateSyncPassphrase()
    fun setSyncApiKeys(enabled: Boolean)
    fun setAemetApiKey(apiKey: String)
    fun addSyncPeer(host: String)
    fun removeSyncPeer(host: String)
    fun pingSyncPeer(host: String)
    fun syncNow()
    fun startPeerDiscovery()
    fun stopPeerDiscovery()
    fun setHomeAssistantApiEnabled(enabled: Boolean)

    // GitHub OTA updates
    fun checkForUpdates()
    fun downloadUpdate()
    fun installReadyUpdate()
}

/**
 * Default no-op implementation for Compose previews, tests, and Phase 1 stubs.
 */
@Stable
object NoOpSkysplitActions : SkysplitActions {
    override fun selectTab(tab: SkysplitTab) = Unit
    override fun openSheet(sheet: ActiveSheet) = Unit
    override fun openAemetSettings() = Unit
    override fun dismissSheet() = Unit
    override fun refresh() = Unit
    override fun selectDay(dayIndex: Int) = Unit
    override fun selectHour(hourIndex: Int?) = Unit
    override fun selectMetric(metric: MetricKind) = Unit
    override fun setMatrixStepHours(stepHours: Int) = Unit
    override fun selectOutdoorPreset(preset: OutdoorPreset) = Unit
    override fun updateCustomOutdoorThresholds(thresholds: CustomOutdoorThresholds) = Unit
    override fun shareComparison() = Unit
    override fun selectCity(city: City) = Unit
    override fun stepCity(delta: Int) = Unit
    override fun useCurrentLocation() = Unit
    override fun addCity(city: City) = Unit
    override fun removeCity(city: City) = Unit
    override fun moveCity(city: City, up: Boolean) = Unit
    override fun updateCitySearchQuery(query: String) = Unit
    override fun retryCitySearch() = Unit
    override fun onLocationPermissionResult(granted: Boolean) = Unit
    override fun toggleModel(model: WeatherModel) = Unit
    override fun resetModelsToDefault() = Unit
    override fun refreshRadar() = Unit
    override fun refreshRadarQuietly() = Unit
    override fun setRadarPlaying(playing: Boolean) = Unit
    override fun seekRadarFrame(index: Int) = Unit
    override fun cycleRadarSpeed() = Unit
    override fun toggleRadarWindOverlay() = Unit
    override fun toggleRadarRangeRings() = Unit
    override fun toggleRadarCityPins() = Unit
    override fun getCachedRadarTile(url: String): Bitmap? = null
    override fun isRadarTileSettled(url: String): Boolean = true
    override fun requestRadarTiles(
        urls: List<String>,
        optionalUrls: List<String>,
        awaitedUrls: List<String>,
    ) = Unit
    override fun selectAccuracyMetric(metric: AccuracyMetric) = Unit
    override fun verifyAccuracyNow() = Unit
    override fun exportAccuracy(format: AccuracyExportFormat) = Unit
    override fun setTempUnit(unit: TempUnit) = Unit
    override fun setWindUnit(unit: WindUnit) = Unit
    override fun setPrecipUnit(unit: PrecipUnit) = Unit
    override fun setPressureUnit(unit: PressureUnit) = Unit
    override fun setClockFormat(format: ClockFormat) = Unit
    override fun setThemeMode(mode: ThemeMode) = Unit
    override fun setDivergenceAlerts(enabled: Boolean) = Unit
    override fun setDivergenceStrict(strict: Boolean) = Unit
    override fun setRainStartingAlerts(enabled: Boolean) = Unit
    override fun setSevereWeatherAlerts(enabled: Boolean) = Unit
    override fun setAlertRainThresholdMm(thresholdMm: Double) = Unit
    override fun setAlertTempSpreadC(thresholdC: Double) = Unit
    override fun setQuietHoursEnabled(enabled: Boolean) = Unit
    override fun setQuietHoursWindow(startHour: Int, endHour: Int) = Unit
    override fun setWeightConsensusByAccuracy(enabled: Boolean) = Unit
    override fun setShowAirQuality(enabled: Boolean) = Unit
    override fun setAqiScale(scale: AqiScale) = Unit
    override fun setAutoCheckUpdates(enabled: Boolean) = Unit
    override fun refreshCacheDiagnostics() = Unit
    override fun clearRadarTileCache() = Unit
    override fun setSyncEnabled(enabled: Boolean) = Unit
    override fun setSyncPassphrase(passphrase: String) = Unit
    override fun generateSyncPassphrase() = Unit
    override fun setSyncApiKeys(enabled: Boolean) = Unit
    override fun setAemetApiKey(apiKey: String) = Unit
    override fun addSyncPeer(host: String) = Unit
    override fun removeSyncPeer(host: String) = Unit
    override fun pingSyncPeer(host: String) = Unit
    override fun syncNow() = Unit
    override fun startPeerDiscovery() = Unit
    override fun stopPeerDiscovery() = Unit
    override fun setHomeAssistantApiEnabled(enabled: Boolean) = Unit
    override fun checkForUpdates() = Unit
    override fun downloadUpdate() = Unit
    override fun installReadyUpdate() = Unit
}
