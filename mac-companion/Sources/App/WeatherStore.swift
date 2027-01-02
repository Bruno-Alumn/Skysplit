// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import Foundation
import Network
import SwiftUI
import UniformTypeIdentifiers

enum ModelStatus: Equatable {
    case loading
    case loaded(fetchedAt: Date, isStale: Bool)
    case failed(FetchFailure)
    case needsKey
}

enum ModelFreshnessStatus: Equatable {
    case fresh
    case stale
    case failed
    case missing
}

struct ModelFreshnessEntry: Identifiable, Equatable {
    let model: WeatherModel
    let status: ModelFreshnessStatus
    let fetchedAt: Date?
    let pointCount: Int

    var id: String { model.id }
}

struct CacheDiagnosticsSnapshot: Equatable {
    let capturedAt: Date
    let activeCityName: String
    let modelEntries: [ModelFreshnessEntry]
    let airQualityFetchedAt: Date?
    let airQualityEnabled: Bool
    let warningsFetchedAt: Date?
    let forecastCacheFiles: Int
    let forecastCacheBytes: Int64
    let radarTileCount: Int
    let radarTileBytes: Int64
    let accuracyCacheFiles: Int
    let accuracyCacheBytes: Int64

    var totalCacheBytes: Int64 {
        forecastCacheBytes + radarTileBytes + accuracyCacheBytes
    }

    var freshModelCount: Int {
        modelEntries.filter { $0.status == .fresh }.count
    }
}

/// What there is to tell about finding where the Mac is.
enum LocationState: Equatable {
    case idle
    case locating
    case denied
    case failed
}

/// The hour picked in the chart or in the matrix. It lives apart from the store, so that moving the pointer only
/// redraws what follows it.
@MainActor
final class Scrubber: ObservableObject {
    /// Hour under the pointer.
    @Published var hovered: Int?
    /// Hour that stays selected when the pointer leaves, after a click or a jump from an insight.
    @Published var pinned: Int?
    /// Model transiently highlighted by hovering a chip or compare pill.
    @Published var hoveredModelID: String?
    /// Model pinned for single-model vs consensus delta comparison across the chart.
    @Published var pinnedModelID: String?
    /// The matrix only scrolls by itself when something else leads.
    var isHoveringMatrix = false

    var hour: Int? { hovered ?? pinned }
    var focusedModelID: String? { hoveredModelID ?? pinnedModelID }

    func togglePin(_ hour: Int) {
        pinned = pinned == hour ? nil : hour
    }

    func toggleModelFocus(_ modelID: String) {
        pinnedModelID = pinnedModelID == modelID ? nil : modelID
    }

    func reset(clearPinnedModel: Bool = false) {
        hovered = nil
        pinned = nil
        hoveredModelID = nil
        if clearPinnedModel {
            pinnedModelID = nil
        }
        isHoveringMatrix = false
    }
}

/// Forwards keyboard navigation events (`↑`, `↓`, `Return`) from `StatusController` to `CitySearchView`
/// without triggering menu-bar or main popover redraws.
@MainActor
final class CitySearchNavigator: ObservableObject {
    struct Event: Equatable {
        let id: Int
        let command: CitySearchCommand
    }

    @Published private(set) var event: Event?
    private var nextID = 0

    func send(_ command: CitySearchCommand) {
        nextID &+= 1
        event = Event(id: nextID, command: command)
    }
}

/// Everything the menu bar and the popover show.
@MainActor
final class WeatherStore: ObservableObject {
    static let horizonHours = ConsensusEngine.lookAheadHours
    static let refreshInterval = ForecastCache.freshFor

    @Published private(set) var cities: [City]
    @Published private(set) var city: City?
    /// Whether the city is the place where the Mac is, or will be once it is found.
    @Published private(set) var followsLocation: Bool
    @Published private(set) var locationState = LocationState.idle
    @Published var temperatureUnit: TemperatureUnit {
        didSet {
            preferences.temperatureUnit = temperatureUnit
            refreshSevereAdvisories()
        }
    }
    @Published var windUnit: WindUnit {
        didSet {
            preferences.windUnit = windUnit
            refreshSevereAdvisories()
        }
    }
    @Published var precipitationUnit: PrecipitationUnit {
        didSet {
            preferences.precipitationUnit = precipitationUnit
            refreshSevereAdvisories()
        }
    }
    @Published var pressureUnit: PressureUnit {
        didSet { preferences.pressureUnit = pressureUnit }
    }
    @Published var clockFormat: ClockFormat {
        didSet {
            preferences.clockFormat = clockFormat
            refreshSevereAdvisories()
        }
    }
    @Published private(set) var localeRevision = 0
    @Published var metric: Metric {
        didSet { preferences.metric = metric }
    }
    @Published var stepHours: Int {
        didSet { preferences.stepHours = stepHours }
    }
    /// What the popover shows under its header.
    @Published var tab: PopoverTab {
        didSet {
            preferences.tab = tab
            if tab == .radar {
                refreshCityGlances()
            } else {
                // Immediately stop radar playback & in-flight tile downloads when leaving Radar tab.
                radar.deactivate()
            }
        }
    }
    @Published var menuBarStyle: MenuBarStyle {
        didSet { preferences.menuBarStyle = menuBarStyle }
    }
    @Published var showMenuBarSymbol: Bool {
        didSet { preferences.showMenuBarSymbol = showMenuBarSymbol }
    }
    @Published var weightConsensusByAccuracy: Bool {
        didSet {
            preferences.weightConsensusByAccuracy = weightConsensusByAccuracy
            rebuild()
        }
    }
    @Published var showAirQuality: Bool {
        didSet {
            preferences.showAirQuality = showAirQuality
            if !showAirQuality {
                airQualityTask?.cancel()
                airQuality = nil
            } else if let city, airQuality == nil {
                refreshAirQuality(for: city, force: false)
            }
        }
    }
    @Published var aqiScale: AQIScale {
        didSet { preferences.aqiScale = aqiScale }
    }
    @Published var outdoorPreset: OutdoorPreset {
        didSet {
            preferences.outdoorPreset = outdoorPreset
            rebuild()
        }
    }
    @Published var customOutdoorThresholds: CustomOutdoorThresholds {
        didSet {
            let norm = customOutdoorThresholds.normalized()
            if norm != customOutdoorThresholds {
                customOutdoorThresholds = norm
                return
            }
            preferences.customOutdoorThresholds = norm
            if outdoorPreset == .custom {
                rebuild()
            }
        }
    }
    @Published var radarCityPins: Bool {
        didSet {
            preferences.radarCityPins = radarCityPins
            radar.showCityPins = radarCityPins
            if radarCityPins {
                refreshCityGlances()
            }
        }
    }
    @Published var showDiagnostics = false {
        didSet {
            if showDiagnostics {
                refreshCacheDiagnostics()
            }
        }
    }
    @Published private(set) var cacheDiagnostics: CacheDiagnosticsSnapshot?
    @Published private(set) var airQuality: AirQualityForecast?
    @Published private(set) var officialWarnings: [WeatherAdvisory] = []
    private var warningsFetchedAt: Date?
    @Published var alertSettings: AlertSettings {
        didSet { preferences.alertSettings = alertSettings }
    }
    @Published private(set) var notificationPermissionDenied = false
    @Published var isSearching = false {
        didSet {
            if isSearching, !oldValue {
                refreshCityGlances()
            }
        }
    }
    /// Cached multi-city temperature/rain previews keyed by `City.id` (zero extra network calls).
    @Published private(set) var cityGlances: [Int: CityGlance] = [:]
    /// The radar only works while the popover is open and the Mac is awake/unlocked.
    @Published var isPopoverOpen = false {
        didSet {
            if !isPopoverOpen && oldValue {
                handlePopoverDidClose()
            }
        }
    }

    /// Cleanly tears down transient hover/scrub/model-focus/day-inspection/search/radar state on popover close.
    func handlePopoverDidClose() {
        radar.deactivate()
        glancesTask?.cancel()
        diagnosticsTask?.cancel()
        scrubber.reset(clearPinnedModel: true)
        if city != nil, isSearching {
            isSearching = false
        }
        selectedDayIndex = nil
        expandedDayIndex = nil
        demoAccuracyScrubIndex = nil
    }
    /// True while macOS is sleeping, displays are asleep, or the screen is locked.
    @Published private(set) var isSystemSuspended = false
    @Published private(set) var disabledModelIDs: Set<String>
    /// How right models were lately for the selected city. Nil until it was read from the disk.
    @Published private(set) var accuracy: AccuracyReport?
    /// True when Tailscale Sync (and its Unified Accuracy Mesh) is active.
    @Published private(set) var isAccuracyMeshEnabled = false
    /// Most recent time accuracy history was merged from a tailnet peer.
    @Published private(set) var accuracyMeshLastSyncedAt: Date?
    /// Friendly name of the last peer that exchanged accuracy history over the mesh.
    @Published private(set) var accuracyMeshPeerName: String?
    /// Number of tracked cities included in the most recent accuracy mesh sync.
    @Published private(set) var accuracyMeshCityCount = 0
    @Published private(set) var statuses: [String: ModelStatus] = [:]
    @Published private(set) var comparison: Comparison?
    /// Multi-day comparison backing Days Ahead and day-scoped chart/hourly inspection.
    @Published private(set) var extendedComparison: Comparison?
    /// Index into `days` when the user focuses the chart and hourly table on a specific day; nil shows the next 48 h.
    @Published private(set) var selectedDayIndex: Int?
    /// Index into `days` currently expanded inline inside Days Ahead to show its multi-model envelope sparkline.
    @Published var expandedDayIndex: Int?
    /// Whether the 48-hour sea-level barometric pressure curve is expanded inside Atmosphere & Solar.
    @Published var showPressureChart = false
    /// Optional demo override for 48h pressure curve with storm-front markers used only by `--pressure-front-demo` snapshots.
    @Published var demoPressureHistory: PressureHistory48h?
    @Published private(set) var isRefreshing = false
    /// True while macOS reports no satisfied network path (live app sessions only).
    @Published private(set) var isOffline = false
    @Published private(set) var lastUpdated: Date?
    /// Transient confirmation banner after copying or saving a PNG forecast card.
    @Published private(set) var exportNotice: String?
    /// Active AEMET OpenData API key synced via Tailscale Sync (empty when not configured).
    @Published private(set) var aemetAPIKey = ""

    // Set just before `comparison`, which is what tells views to update.
    private(set) var summary: ConsensusSummary?
    private(set) var outdoorWindow: OutdoorWindow?
    private(set) var days: [DailyOutlook] = []
    private(set) var tomorrowDelta: TomorrowDelta?
    private(set) var rainTimeline: RainTimeline?
    /// Cached 48h barometric pressure curve + storm-front markers (rebuilt once per forecast update, not on hover).
    private(set) var pressureHistory48h: PressureHistory48h?
    /// Whether the sun is up, for each hour of the 48 h comparison.
    private(set) var daylight: [Bool] = []
    /// Whether the sun is up, for each hour of `extendedComparison`.
    private(set) var extendedDaylight: [Bool] = []
    /// Optional demo override used only by `--nowcast-demo` snapshots.
    @Published var demoRainNowcast: RainNowcast?
    /// Optional demo override used only by `--advisory-demo` snapshots.
    @Published var demoAdvisories: [WeatherAdvisory]?
    /// Optional demo override used only by `--accuracy-scrub` snapshots to showcase the scrubbed trend tooltip.
    @Published var demoAccuracyScrubIndex: Int?
    /// Optional demo override used only by `--search ... --offline-demo` snapshots to showcase search error states.
    @Published var demoSearchFailure: FetchFailure?
    /// Optional demo override for surface wind ("from" direction degrees, speed m/s) used only by `--wind-from` snapshots.
    @Published var demoWindOverride: (direction: Double, speed: Double)?
    /// Cached severe-weather advisories rebuilt only on forecast/warning/unit/time-zone updates (never per SwiftUI render).
    private(set) var cachedSevereAdvisories: [WeatherAdvisory] = []
    @Published private var radarNowcastStart: Date?
    @Published private var radarNowcastPeakMmH: Double?

    let scrubber = Scrubber()
    let searchNavigator = CitySearchNavigator()
    let radar: RadarStore

    private let preferences: Preferences
    /// Nil never looks for the position of the Mac: for snapshots.
    private let location: LocationService?
    /// Nil never touches `UNUserNotificationCenter`: for snapshots.
    private let notifications: NotificationService?
    private let service: ForecastService
    private let cache: ForecastCache
    private let accuracyStore: AccuracyStore
    private let tracker: AccuracyTracker
    private var forecasts: [String: ModelForecast] = [:]
    private var cityGeneration: UInt64 = 0
    private var refreshGeneration: UInt64 = 0
    private var glancesGeneration: UInt64 = 0
    private var networkMonitor: NWPathMonitor?
    private let networkQueue = DispatchQueue(label: "io.github.brunoalumn.skysplit.weather.net", qos: .utility)
    private var networkRecovery = NetworkRecoveryTracker(debounceDelay: 1.5, cooldown: 15.0)
    private var networkRecoveryTask: Task<Void, Never>?
    private var startTask: Task<Void, Never>?
    private var isStartingInitialLaunch = false
    private var refreshTask: Task<Void, Never>?
    private var aemetTask: Task<Void, Never>?
    private var airQualityTask: Task<Void, Never>?
    private var warningsTask: Task<Void, Never>?
    private var accuracyTask: Task<Void, Never>?
    private var alertPermissionTask: Task<Void, Never>?
    private var glancesTask: Task<Void, Never>?
    private var diagnosticsTask: Task<Void, Never>?
    private var suggestTask: Task<Void, Never>?
    private var exportTask: Task<Void, Never>?
    private var clearTilesTask: Task<Void, Never>?
    private var lastAttempt: Date?
    private var lastCachePruneAt: Date?
    private var failedAttempts = 0

    /// - Parameters:
    ///   - accuracy: where what models said is kept until it can be verified.
    ///   - radarTiles: tiles of the radar that are kept between two launches, if any.
    init(
        preferences: Preferences = Preferences(),
        cache: ForecastCache,
        aemetMunicipalities: AEMETMunicipalityCache = AEMETMunicipalityCache(),
        accuracy: AccuracyStore = AccuracyStore(directory: nil),
        radarTiles: TileDiskCache? = nil,
        location: LocationService? = nil,
        notifications: NotificationService? = nil,
        protocolClasses: [AnyClass]? = nil
    ) {
        self.preferences = preferences
        self.location = location
        self.notifications = notifications
        self.cache = cache
        self.accuracyStore = accuracy
        let service = ForecastService(
            cache: cache,
            aemetMunicipalities: aemetMunicipalities,
            protocolClasses: protocolClasses
        )
        self.service = service
        tracker = AccuracyTracker(store: accuracy) { latitude, longitude, pastHours in
            try await service.observations(latitude: latitude, longitude: longitude, pastHours: pastHours)
        }
        radar = RadarStore(loader: RadarTileLoader(disk: radarTiles))
        tab = preferences.tab
        menuBarStyle = preferences.menuBarStyle
        showMenuBarSymbol = preferences.showMenuBarSymbol
        weightConsensusByAccuracy = preferences.weightConsensusByAccuracy
        showAirQuality = preferences.showAirQuality
        aqiScale = preferences.aqiScale
        outdoorPreset = preferences.outdoorPreset
        customOutdoorThresholds = preferences.customOutdoorThresholds
        radarCityPins = preferences.radarCityPins
        radar.showCityPins = preferences.radarCityPins
        alertSettings = preferences.alertSettings
        let dedupedCities = City.deduplicatedSavedCities(preferences.cities)
        if dedupedCities != preferences.cities {
            preferences.cities = dedupedCities
        }
        cities = dedupedCities
        let followsLocation = location != nil && preferences.followsLocation == true
        self.followsLocation = followsLocation
        city = (followsLocation ? preferences.locatedCity : nil) ?? Self.savedCity(preferences)
        temperatureUnit = preferences.temperatureUnit
        windUnit = preferences.windUnit
        precipitationUnit = preferences.precipitationUnit
        pressureUnit = preferences.pressureUnit
        clockFormat = preferences.clockFormat
        metric = preferences.metric
        stepHours = preferences.stepHours
        disabledModelIDs = preferences.disabledModelIDs
        location?.onEvent = { [weak self] event in self?.handle(event) }
        radar.onNowcastChange = { [weak self] start, peak in
            self?.radarNowcastStart = start
            self?.radarNowcastPeakMmH = peak
            self?.evaluateAlerts()
        }
    }

    deinit {
        networkMonitor?.pathUpdateHandler = nil
        networkMonitor?.cancel()
        networkRecoveryTask?.cancel()
        startTask?.cancel()
        refreshTask?.cancel()
        aemetTask?.cancel()
        airQualityTask?.cancel()
        warningsTask?.cancel()
        accuracyTask?.cancel()
        alertPermissionTask?.cancel()
        glancesTask?.cancel()
        diagnosticsTask?.cancel()
        suggestTask?.cancel()
        exportTask?.cancel()
        clearTilesTask?.cancel()
        service.invalidate()
    }

    /// Cancels all active tasks, invalidates URLSessions, and stops location/radar monitors on app termination.
    func shutdown() {
        networkMonitor?.pathUpdateHandler = nil
        networkMonitor?.cancel()
        networkMonitor = nil
        networkRecoveryTask?.cancel()
        networkRecoveryTask = nil
        startTask?.cancel()
        refreshTask?.cancel()
        aemetTask?.cancel()
        airQualityTask?.cancel()
        warningsTask?.cancel()
        accuracyTask?.cancel()
        alertPermissionTask?.cancel()
        glancesTask?.cancel()
        diagnosticsTask?.cancel()
        suggestTask?.cancel()
        exportTask?.cancel()
        clearTilesTask?.cancel()
        location?.shutdown()
        notifications?.shutdown()
        radar.shutdown()
        service.invalidate()
    }

    /// The city that was last picked.
    private static func savedCity(_ preferences: Preferences) -> City? {
        preferences.cities.first { $0.id == preferences.selectedCityID } ?? preferences.cities.first
    }

    // MARK: - What views read

    var formatter: UnitFormatter {
        UnitFormatter(
            temperature: temperatureUnit,
            wind: windUnit,
            precipitation: precipitationUnit,
            pressure: pressureUnit
        )
    }

    var resolvedUses24Hours: Bool {
        _ = localeRevision
        return clockFormat.resolved24Hours()
    }

    var timeLabels: TimeLabels {
        TimeLabels(timeZone: city?.timeZone ?? .current, uses24Hours: resolvedUses24Hours)
    }

    var localTimeLabels: TimeLabels {
        TimeLabels(timeZone: .current, uses24Hours: resolvedUses24Hours)
    }

    func handleLocaleDidChange() {
        TimeLabels.invalidateLocaleCache()
        localeRevision &+= 1
        refreshSevereAdvisories()
    }

    /// Immediately pauses radar animation & cancels tile fetches when the Mac sleeps or locks.
    func handleSystemSleepOrLock() {
        guard !isSystemSuspended else { return }
        isSystemSuspended = true
        radar.deactivate()
        glancesTask?.cancel()
        diagnosticsTask?.cancel()
    }

    /// Re-enables radar session resumption after wake or screen unlock when the popover is still open.
    func handleSystemWakeOrUnlock() {
        guard isSystemSuspended else { return }
        isSystemSuspended = false
    }

    /// Recomputes timezone-sensitive labels, daily boundaries, solar curves, glances, and quiet-hour alerts
    /// when traveling across time zones or crossing DST without triggering duplicate refresh storms.
    func handleTimeZoneDidChange(now: Date = Date()) {
        NSTimeZone.resetSystemTimeZone()
        TimeLabels.invalidateLocaleCache()
        localeRevision &+= 1
        scrubber.reset()
        pruneExpiredInMemoryState(now: now)
        rebuild(now: now)
        refreshCityGlances(now: now)
        evaluateAlerts(now: now)
        if followsLocation, let location, !location.isUndecided,
           LocationRules.isDue(lastRequest: location.lastRequest, now: now, isOpening: true) {
            location.request()
        }
    }

    /// Reconciles cached state, `lastUpdated`, and refresh scheduling after NTP or manual system clock jumps.
    func handleClockDidChange(now: Date = Date()) {
        TimeLabels.invalidateLocaleCache()
        localeRevision &+= 1
        scrubber.reset()
        pruneExpiredInMemoryState(now: now)
        let forecastCache = cache
        let accStore = accuracyStore
        lastCachePruneAt = now
        Task.detached(priority: .background) {
            await forecastCache.removeAll(olderThan: 24 * 3600, now: now)
            accStore.prune(now: now)
        }
        rebuild(now: now)
        refreshCityGlances(now: now)
        tick(now: now)
    }

    /// Drops future-dated or expired (`>= staleFor`) in-memory snapshots and marks aged forecasts as stale.
    @discardableResult
    private func pruneExpiredInMemoryState(now: Date) -> Bool {
        let skewTolerance: TimeInterval = 5 * 60
        var didEvictForecasts = false
        for (modelID, forecast) in forecasts {
            let age = now.timeIntervalSince(forecast.fetchedAt)
            if age < -skewTolerance || age >= ForecastService.staleFor {
                forecasts.removeValue(forKey: modelID)
                statuses.removeValue(forKey: modelID)
                didEvictForecasts = true
            } else if age >= ForecastCache.freshFor, case .loaded(let fetchedAt, false) = statuses[modelID] {
                statuses[modelID] = .loaded(fetchedAt: fetchedAt, isStale: true)
            }
        }
        if let aq = airQuality {
            let age = now.timeIntervalSince(aq.fetchedAt)
            if age < -skewTolerance || age >= ForecastService.staleFor {
                airQuality = nil
            }
        }
        if let warnAt = warningsFetchedAt {
            let age = now.timeIntervalSince(warnAt)
            if age < -skewTolerance || age >= ForecastService.staleFor {
                officialWarnings = []
                warningsFetchedAt = nil
                refreshSevereAdvisories(now: now)
            }
        }
        cityGlances = CityShortcuts.prunedGlances(cityGlances, keeping: switchableCities, now: now)
        if forecasts.isEmpty {
            lastUpdated = nil
        } else if let updated = lastUpdated, now.timeIntervalSince(updated) < -skewTolerance {
            lastUpdated = forecasts.values.map(\.fetchedAt).max()
        }
        return didEvictForecasts
    }

    /// Last known device-location city, if resolved.
    var locatedCity: City? {
        preferences.locatedCity
    }

    /// Ordered switchable cities (`[locatedCity?, ...savedCities]`) for header dots and `⌘[` / `⌘]`.
    var switchableCities: [City] {
        CityShortcuts.switchableCities(locatedCity: preferences.locatedCity, savedCities: cities, activeCity: city)
    }

    /// Active index in `switchableCities`.
    var activeSwitchableIndex: Int? {
        CityShortcuts.activeIndex(in: switchableCities, activeCity: city)
    }

    /// Whether the active city lies inside AEMET's Spanish coverage area.
    var isCityInSpain: Bool {
        city.map(AEMET.isInSpain(city:)) ?? false
    }

    /// Models applicable to the active city (omits AEMET silently outside Spain).
    var visibleModels: [WeatherModel] {
        isCityInSpain ? WeatherModel.catalog : WeatherModel.catalog.filter { $0.source != .aemet }
    }

    /// Number of models that will actually be queried for the active city (omits AEMET in Spain when no key is set).
    var requestableModelsCount: Int {
        visibleModels.filter { $0.source != .aemet || !aemetAPIKey.isEmpty }.count
    }

    /// True when viewing a Spanish city without an AEMET API key configured yet.
    var needsAEMETKeyForCurrentCity: Bool {
        isCityInSpain && aemetAPIKey.isEmpty && forecasts[WeatherModel.aemet.id] == nil
    }

    /// Models with a forecast, in display order.
    var comparedModels: [WeatherModel] {
        (activeComparison?.modelIDs ?? []).compactMap(WeatherModel.named)
    }

    /// Day currently focused in the chart and hourly table, or nil for the default 48 h view.
    var selectedDay: DailyOutlook? {
        guard let selectedDayIndex, days.indices.contains(selectedDayIndex) else { return nil }
        return days[selectedDayIndex]
    }

    /// Comparison currently displayed in the chart and hourly table (either 48 h or the selected day).
    var activeComparison: Comparison? {
        guard let selectedDay, let extendedComparison else { return comparison }
        let range = DailyOutlook.chartRange(for: selectedDay, in: extendedComparison.grid.size)
        guard !range.isEmpty else { return comparison }
        return extendedComparison.slice(range)
    }

    /// Daylight flags aligned with `activeComparison`.
    var activeDaylight: [Bool] {
        guard let selectedDay, let extendedComparison else { return daylight }
        let range = DailyOutlook.chartRange(for: selectedDay, in: extendedComparison.grid.size)
        guard !range.isEmpty, range.upperBound <= extendedDaylight.count else { return daylight }
        return Array(extendedDaylight[range])
    }

    /// Toggle focusing a day from Days Ahead in the chart and hourly table.
    func toggleDaySelection(at index: Int) {
        guard days.indices.contains(index) else { return }
        if selectedDayIndex == index {
            selectedDayIndex = nil
        } else {
            selectedDayIndex = index
        }
        scrubber.reset()
    }

    /// Return the chart and hourly table to the default 48-hour horizon.
    func clearDaySelection() {
        guard selectedDayIndex != nil else { return }
        selectedDayIndex = nil
        scrubber.reset()
    }

    /// Pin an hour on the 48-hour view (used by Hero insight pills, which always refer to the next 48 h).
    func toggleInsightHour(_ hour: Int) {
        if selectedDayIndex != nil {
            selectedDayIndex = nil
            scrubber.reset()
            scrubber.pinned = hour
        } else {
            scrubber.togglePin(hour)
        }
    }

    var biggestSplit: PeakDivergence? {
        comparison.flatMap { ConsensusEngine.biggestSplit(in: $0, metric: metric) }
    }

    /// Builds a minimalist PNG forecast card snapshot for the active city, metric, and day selection.
    func buildShareCardSnapshot() -> ShareCardSnapshot? {
        guard let city, let active = activeComparison else { return nil }
        let dayTitle: String? = selectedDay.map { day in
            if let idx = selectedDayIndex, idx == 0 { return "Today" }
            if let idx = selectedDayIndex, idx == 1 { return "Tomorrow" }
            return timeLabels.weekday(day.start)
        }
        return ShareCardSnapshot.build(
            city: city,
            comparison: active,
            summary: (selectedDayIndex ?? 0) == 0 ? summary : nil,
            metric: metric,
            formatter: formatter,
            timeLabels: timeLabels,
            selectedDayTitle: dayTitle,
            dayRain: selectedDay?.rain,
            biggestSplit: selectedDay == nil ? biggestSplit : nil,
            updatedAt: lastUpdated
        )
    }

    /// Copies the minimalist PNG forecast card to the system pasteboard and displays a calm confirmation banner.
    @discardableResult
    func copyForecastCard(isDark: Bool? = nil) -> Bool {
        guard let snapshot = buildShareCardSnapshot() else { return false }
        let dark = isDark ?? ShareCardRenderer.isSystemDark
        let ok = ShareCardRenderer.copyToPasteboard(snapshot, isDark: dark)
        if ok {
            showExportNotice("Copied forecast card")
        }
        return ok
    }

    func showExportNotice(_ text: String) {
        exportNotice = text
    }

    func dismissExportNotice() {
        exportNotice = nil
    }

    /// Copies the active city's accuracy verification data as RFC-4180 CSV or structured JSON
    /// directly to the macOS pasteboard.
    func copyAccuracyExport(format: AccuracyExportFormat, metric: AccuracyMetric) {
        guard let city, let report = accuracy else { return }
        let fmt = formatter
        exportTask?.cancel()
        exportTask = Task { [weak self] in
            guard let self else { return }
            let history = await self.tracker.history(latitude: city.latitude, longitude: city.longitude)
            guard !Task.isCancelled else { return }
            let content = Self.renderAccuracyExport(
                format: format,
                city: city,
                report: report,
                history: history,
                metric: metric,
                formatter: fmt
            )
            let pb = NSPasteboard.general
            pb.clearContents()
            if pb.setString(content, forType: .string) {
                self.showExportNotice("Copied accuracy \(format.label)")
            }
        }
    }

    /// Opens a native `NSSavePanel` to save the active city's accuracy verification CSV or JSON.
    func saveAccuracyExport(format: AccuracyExportFormat, metric: AccuracyMetric) {
        guard let city, let report = accuracy else { return }
        let fmt = formatter
        let now = Date()
        exportTask?.cancel()
        exportTask = Task { [weak self] in
            guard let self else { return }
            let history = await self.tracker.history(latitude: city.latitude, longitude: city.longitude)
            guard !Task.isCancelled else { return }
            let content = Self.renderAccuracyExport(
                format: format,
                city: city,
                report: report,
                history: history,
                metric: metric,
                formatter: fmt,
                now: now
            )
            let filename = AccuracyExporter.suggestedFilename(
                cityName: city.name,
                format: format,
                exportedAt: now
            )
            let panel = NSSavePanel()
            panel.title = "Export Skysplit Accuracy (\(format.label))"
            panel.nameFieldStringValue = filename
            panel.allowedContentTypes = [format == .csv ? .commaSeparatedText : .json]
            panel.canCreateDirectories = true
            AppActivation.activate()
            panel.begin { [weak self] response in
                guard response == .OK, let url = panel.url else { return }
                do {
                    try content.write(to: url, atomically: true, encoding: .utf8)
                    Task { @MainActor [weak self] in
                        self?.showExportNotice("Saved accuracy \(format.label)")
                    }
                } catch {
                    // Leave notice unset on write failure.
                }
            }
        }
    }

    private static func renderAccuracyExport(
        format: AccuracyExportFormat,
        city: City,
        report: AccuracyReport,
        history: AccuracyHistory,
        metric: AccuracyMetric,
        formatter: UnitFormatter,
        now: Date = Date()
    ) -> String {
        switch format {
        case .csv:
            return AccuracyExporter.exportCSV(city: city, report: report, history: history, formatter: formatter)
        case .json:
            return AccuracyExporter.exportJSON(
                city: city,
                report: report,
                history: history,
                selectedMetric: metric,
                formatter: formatter,
                exportedAt: now
            )
        }
    }

    /// Current hour air-quality point for the menu-bar tooltip when Air Quality is enabled.
    var currentAirQualityPoint: AirQualityPoint? {
        guard showAirQuality, let airQuality else { return nil }
        let targetDate = comparison?.grid.start ?? Date()
        return airQuality.point(nearestTo: targetDate)
    }

    /// Rain approaching within 2 hours detected by models and/or RainViewer nowcast frames.
    var rainNowcast: RainNowcast? {
        if let demoRainNowcast { return demoRainNowcast }
        guard let comparison else { return nil }
        return ConsensusEngine.rainApproachingNowcast(
            in: comparison,
            now: Date(),
            radarStart: radarNowcastStart,
            radarPeakMmH: radarNowcastPeakMmH
        )
    }

    /// Active severe-weather advisories combining official regional warnings & 24h consensus extremes.
    var severeAdvisories: [WeatherAdvisory] {
        if let demoAdvisories { return demoAdvisories }
        return cachedSevereAdvisories
    }

    private func refreshSevereAdvisories(now: Date = Date()) {
        cachedSevereAdvisories = SevereWeatherEngine.evaluate(
            comparison: comparison,
            officialWarnings: officialWarnings,
            formatter: formatter,
            timeZone: city?.timeZone ?? .current,
            uses24Hours: resolvedUses24Hours,
            now: now
        )
    }

    func isEnabled(_ model: WeatherModel) -> Bool {
        !disabledModelIDs.contains(model.id)
    }

    func status(of model: WeatherModel) -> ModelStatus {
        statuses[model.id] ?? .loading
    }

    /// True when the displayed consensus comes exclusively from stale offline cache fallback.
    var isShowingStaleForecasts: Bool {
        guard comparison != nil else { return false }
        let loadedStatuses: [Bool] = visibleModels.filter(isEnabled).compactMap { model in
            if case let .loaded(_, isStale) = status(of: model) { return isStale }
            return nil
        }
        return !loadedStatuses.isEmpty && loadedStatuses.allSatisfy { $0 }
    }

    /// What went wrong when there is nothing to show.
    var failure: FetchFailure? {
        guard comparison == nil, !isRefreshing else { return nil }
        let failures: [FetchFailure] = visibleModels.filter(isEnabled).compactMap { model in
            if case let .failed(failure) = status(of: model) { return failure }
            return nil
        }
        // Captive-portal sign-in and offline network state explain everything else.
        return failures.first { $0 == .captivePortal }
            ?? failures.first { $0 == .offline }
            ?? failures.first
    }

    // MARK: - Cities

    func start() {
        startNetworkMonitorIfNeeded()
        startTask?.cancel()
        isStartingInitialLaunch = true
        let launchCityGen = cityGeneration
        startTask = Task { [weak self] in
            guard let self else { return }
            defer { self.isStartingInitialLaunch = false }
            await self.cache.removeAll(olderThan: 24 * 3600)
            self.lastCachePruneAt = Date()
            if self.city == nil { await self.suggestCity() }
            guard !Task.isCancelled, self.cityGeneration == launchCityGen else { return }
            self.isStartingInitialLaunch = false
            self.refreshCityGlances()
            self.loadAccuracy()
            self.refresh()
        }
    }

    /// Monitors network path reachability in live app sessions (skipped in offline snapshots where `location == nil`)
    /// so transitioning offline -> online triggers a single debounced recovery refresh without storming on flaps.
    private func startNetworkMonitorIfNeeded() {
        guard location != nil, networkMonitor == nil else { return }
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            let isSatisfied = path.status == .satisfied
            Task { @MainActor [weak self] in
                self?.handleNetworkPathUpdate(isSatisfied: isSatisfied)
            }
        }
        networkMonitor = monitor
        monitor.start(queue: networkQueue)
    }

    private func handleNetworkPathUpdate(isSatisfied: Bool, now: Date = Date()) {
        let offline = !isSatisfied
        if isOffline != offline {
            isOffline = offline
        }
        switch networkRecovery.handlePathChange(isSatisfied: isSatisfied, now: now) {
        case .none:
            break
        case .cancelPending:
            networkRecoveryTask?.cancel()
            networkRecoveryTask = nil
        case let .scheduleRecovery(delay):
            networkRecoveryTask?.cancel()
            networkRecoveryTask = Task { [weak self] in
                if delay > 0 {
                    try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
                }
                guard let self, !Task.isCancelled else { return }
                self.networkRecoveryTask = nil
                guard !self.isSystemSuspended, self.city != nil else { return }
                let hasOutdatedEnabled = self.visibleModels.filter(self.isEnabled).contains { model in
                    switch self.status(of: model) {
                    case .failed, .loaded(_, isStale: true): return true
                    default: return false
                    }
                }
                let needsRecovery = self.comparison == nil
                    || hasOutdatedEnabled
                    || self.failedAttempts > 0
                    || (self.showAirQuality && self.airQuality == nil)
                if self.networkRecovery.consumeScheduledRecovery(
                    needsRecovery: needsRecovery,
                    isAlreadyRefreshing: self.isRefreshing
                ) {
                    self.failedAttempts = 0
                    self.refresh(force: false)
                }
            }
        }
    }

    /// The user picked this city: the position of the Mac is not followed anymore.
    func select(_ city: City) {
        location?.cancelPending()
        suggestTask?.cancel()
        setFollowsLocation(false)
        locationState = .idle
        show(city)
    }

    /// True when `candidate` is already present in saved cities (by ID, folded name, or coordinate proximity).
    func isCitySaved(_ candidate: City) -> Bool {
        cities.contains { $0.matchesSavedCity(candidate) }
    }

    /// Selects a city by ID (used when opening a delivered macOS notification).
    func selectCityByID(_ cityID: Int) {
        if let located = preferences.locatedCity, located.id == cityID {
            useCurrentLocation()
            return
        }
        if let saved = cities.first(where: { $0.id == cityID }) {
            select(saved)
        }
    }

    private func show(_ incoming: City) {
        guard incoming.hasValidCoordinates else { return }
        var resolved = incoming
        if !incoming.isCurrentLocation {
            if let existingIndex = cities.firstIndex(where: { $0.matchesSavedCity(incoming) }) {
                let existing = cities[existingIndex]
                // Upgrade synthetic synced city metadata in-place if user picks a richer GeoNames hit.
                if existing.id < 0 && incoming.id > 0 {
                    cities[existingIndex] = incoming
                    preferences.cities = cities
                    resolved = incoming
                } else {
                    resolved = existing
                }
            } else {
                cities.append(incoming)
                preferences.cities = cities
            }
        }
        let city = resolved
        guard self.city?.id != city.id else { return }
        cityGeneration &+= 1
        refreshGeneration &+= 1
        self.city = city
        if !city.isCurrentLocation { preferences.selectedCityID = city.id }

        refreshTask?.cancel()
        aemetTask?.cancel()
        airQualityTask?.cancel()
        warningsTask?.cancel()
        accuracyTask?.cancel()
        glancesTask?.cancel()
        diagnosticsTask?.cancel()
        suggestTask?.cancel()
        startTask?.cancel()
        isRefreshing = false
        forecasts = [:]
        statuses = [:]
        airQuality = nil
        officialWarnings = []
        warningsFetchedAt = nil
        radarNowcastStart = nil
        radarNowcastPeakMmH = nil
        lastUpdated = nil
        failedAttempts = 0
        accuracy = nil
        selectedDayIndex = nil
        expandedDayIndex = nil
        scrubber.reset(clearPinnedModel: true)
        rebuild()
        loadAccuracy()
        refresh()
    }

    /// The last city can't be removed: there would be nothing left to show.
    func remove(_ city: City) {
        guard cities.count > 1 else { return }
        glancesTask?.cancel()
        cities.removeAll { $0.id == city.id }
        cityGlances.removeValue(forKey: city.id)
        preferences.cities = cities
        if self.city?.id == city.id, let first = cities.first {
            show(first)
        }
    }

    /// Reorders saved cities safely without interrupting an in-flight forecast refresh for the active city.
    func moveSavedCity(from sourceIndex: Int, to destinationIndex: Int) {
        let updated = CityShortcuts.reordered(cities, from: sourceIndex, to: destinationIndex)
        guard updated != cities else { return }
        cities = updated
        preferences.cities = cities
    }

    /// Selects saved city at 0-based `index` (`⌘1`–`⌘9`).
    func selectCityByHotkey(index: Int) {
        guard let target = CityShortcuts.savedCity(forHotkey: index + 1, in: cities) else { return }
        select(target)
    }

    /// Steps to the previous (`-1`) or next (`+1`) city in `switchableCities` (`⌘[` / `⌘]`).
    func stepCity(by delta: Int) {
        guard let target = CityShortcuts.step(in: switchableCities, from: city, by: delta) else { return }
        if target.isCurrentLocation {
            setFollowsLocation(true)
            locationState = .idle
            show(target)
        } else {
            select(target)
        }
    }

    /// Populates `cityGlances` strictly from on-disk/memory `ForecastCache` (zero network requests).
    func refreshCityGlances(now: Date = Date(), forceOverwrite: Bool = false) {
        let candidates = switchableCities
        guard !candidates.isEmpty else { return }
        let enabledModels = WeatherModel.catalog.filter(isEnabled)
        guard !enabledModels.isEmpty else { return }

        glancesTask?.cancel()
        glancesGeneration &+= 1
        let gGen = glancesGeneration
        glancesTask = Task { [weak self] in
            guard let self else { return }
            var loaded: [Int: CityGlance] = [:]
            for candidate in candidates {
                if Task.isCancelled || self.glancesGeneration != gGen { return }
                // Guarantee zero AEMET cache touches for cities outside Spain.
                let candidateModels = enabledModels.filter { $0.source != .aemet || AEMET.isInSpain(city: candidate) }
                let cached = await self.cache.cachedForecasts(for: candidate, models: candidateModels, now: now)
                if let glance = CityGlance.compute(for: candidate, forecasts: cached, now: now) {
                    loaded[candidate.id] = glance
                }
            }
            if Task.isCancelled || self.glancesGeneration != gGen { return }
            let validIDs = Set(self.switchableCities.map(\.id))
            self.cityGlances = self.cityGlances.filter { validIDs.contains($0.key) }
            for (id, glance) in loaded where validIDs.contains(id) {
                if !forceOverwrite, let existing = self.cityGlances[id], existing.fetchedAt > glance.fetchedAt {
                    continue
                }
                self.cityGlances[id] = glance
            }
        }
    }

    /// Seeds saved cities and cached glances for deterministic `--snapshot --cities-demo` QA renders.
    func seedDemoCities(_ demoCities: [City], glances: [Int: CityGlance], located: City? = nil) {
        if let located {
            preferences.locatedCity = located
        }
        for c in demoCities where !cities.contains(where: { $0.id == c.id }) {
            cities.append(c)
        }
        preferences.cities = cities
        for (id, glance) in glances {
            cityGlances[id] = glance
        }
    }

    /// Seeds a complete deterministic offline forecast & city-list fixture for `--hero-stress-demo` snapshots.
    func seedDemoStressForecast(
        city: City,
        savedCities: [City],
        located: City?,
        glances: [Int: CityGlance],
        forecasts demoForecasts: [ModelForecast],
        now: Date
    ) {
        refreshTask?.cancel()
        aemetTask?.cancel()
        airQualityTask?.cancel()
        warningsTask?.cancel()
        accuracyTask?.cancel()
        isRefreshing = false
        isOffline = false
        followsLocation = false
        if let located {
            preferences.locatedCity = located
        }
        cities = savedCities
        preferences.cities = savedCities
        self.city = city
        preferences.selectedCityID = city.id
        aemetAPIKey = "demo-aemet-key"
        forecasts = [:]
        statuses = [:]
        for forecast in demoForecasts {
            forecasts[forecast.modelID] = forecast
            statuses[forecast.modelID] = .loaded(fetchedAt: forecast.fetchedAt, isStale: false)
        }
        lastUpdated = now
        for (id, glance) in glances {
            cityGlances[id] = glance
        }
        rebuild(now: now)
    }

    func searchCities(_ query: String) async -> Result<[City], FetchFailure> {
        do {
            return .success(try await service.searchCities(query, language: Self.language))
        } catch {
            return .failure(error as? FetchFailure ?? .offline)
        }
    }

    /// Cancellation-aware geocoding search returning `nil` when superseded/cancelled so callers never show a false offline error.
    func searchCitiesCancellable(_ query: String) async -> Result<[City], FetchFailure>? {
        do {
            let matches = try await service.searchCities(query, language: Self.language)
            if Task.isCancelled { return nil }
            return .success(matches)
        } catch is CancellationError {
            return nil
        } catch {
            if Task.isCancelled || (error as? URLError)?.code == .cancelled { return nil }
            return .failure(error as? FetchFailure ?? .offline)
        }
    }

    /// On first launch, the time zone of the Mac names a city nearby: "Europe/Lisbon" gives Lisbon.
    /// That's a guess, so it is only kept when the service agrees on the time zone.
    private func suggestCity() async {
        let zone = TimeZone.current.identifier
        guard let name = zone.split(separator: "/").last?.replacingOccurrences(of: "_", with: " ") else { return }
        guard case let .success(matches) = await searchCities(name), city == nil else { return }
        if let match = matches.first(where: { $0.timeZoneID == zone }) {
            show(match)
        }
    }

    // MARK: - Current location

    /// The user asked for it: macOS asks for the permission the first time.
    func useCurrentLocation() {
        guard let location else { return }
        setFollowsLocation(true)
        locationState = .idle
        // The last known position, until the new one comes.
        if let known = preferences.locatedCity, city?.isCurrentLocation != true { show(known) }
        location.request()
    }

    /// The popover opens: unless a city was picked instead, it should be about where the Mac is now.
    func popoverWillOpen(now: Date = Date()) {
        guard let location, preferences.followsLocation != false else { return }
        if preferences.followsLocation == nil || location.isUndecided {
            useCurrentLocation()
        } else if LocationRules.isDue(lastRequest: location.lastRequest, now: now, isOpening: true) {
            location.request()
        }
    }

    func dismissLocationState() {
        if locationState == .denied || locationState == .failed { locationState = .idle }
    }

    private func setFollowsLocation(_ follows: Bool) {
        // Only once the user was asked, so that the city of a first launch doesn't count as an answer.
        preferences.followsLocation = follows
        if followsLocation != follows { followsLocation = follows }
    }

    private func handle(_ event: LocationService.Event) {
        // The user picked a city in the meantime.
        guard followsLocation else { return }
        switch event {
        case .locating:
            if city?.isCurrentLocation != true { locationState = .locating }
        case let .found(found):
            guard found.hasValidCoordinates else { return }
            locationState = .idle
            let place = LocationRules.update(preferences.locatedCity, with: found)
            preferences.locatedCity = place
            if city?.id == place.id {
                if city != place {
                    let previous = city
                    city = place
                    if previous?.timeZoneID != place.timeZoneID {
                        rebuild()
                    }
                    if previous?.countryCode != place.countryCode {
                        refreshOfficialWarnings(for: place, force: false)
                        if AEMET.isInSpain(city: place) && !aemetAPIKey.isEmpty && forecasts[WeatherModel.aemet.id] == nil {
                            refreshAEMETOnly(for: place, apiKey: aemetAPIKey, force: false)
                        }
                    }
                }
            } else {
                show(place)
            }
        case .failed:
            // The last known place is still there: nothing worth bothering the user with.
            locationState = city?.isCurrentLocation == true ? .idle : .failed
        case .denied:
            setFollowsLocation(false)
            locationState = .denied
            preferences.locatedCity = nil
            guard city?.isCurrentLocation != false else { return }
            if let saved = Self.savedCity(preferences) {
                show(saved)
            } else {
                cityGeneration &+= 1
                refreshGeneration &+= 1
                refreshTask?.cancel()
                aemetTask?.cancel()
                airQualityTask?.cancel()
                warningsTask?.cancel()
                accuracyTask?.cancel()
                glancesTask?.cancel()
                diagnosticsTask?.cancel()
                isRefreshing = false
                city = nil
                forecasts = [:]
                statuses = [:]
                airQuality = nil
                officialWarnings = []
                warningsFetchedAt = nil
                lastUpdated = nil
                accuracy = nil
                scrubber.reset()
                rebuild()
                suggestTask?.cancel()
                suggestTask = Task { [weak self] in
                    await self?.suggestCity()
                }
            }
        }
    }

    private static var language: String {
        Locale.preferredLanguages.first.map { String($0.prefix(2)) } ?? "en"
    }

    // MARK: - Models

    /// At least one model stays on.
    func toggle(_ model: WeatherModel) {
        if isEnabled(model) {
            guard visibleModels.filter(isEnabled).count > 1 else { return }
            disabledModelIDs.insert(model.id)
            if scrubber.pinnedModelID == model.id { scrubber.pinnedModelID = nil }
            if scrubber.hoveredModelID == model.id { scrubber.hoveredModelID = nil }
        } else {
            disabledModelIDs.remove(model.id)
        }
        preferences.disabledModelIDs = disabledModelIDs
        updateLastUpdated()
        rebuild()
        refreshCityGlances(forceOverwrite: true)
    }

    /// Called whenever the local or tailnet-synced AEMET API key changes.
    /// Immediately refreshes AEMET forecasts for Spanish cities without disturbing other models.
    func setAEMETAPIKey(_ rawKey: String) {
        let cleaned = SyncAPIKeys.cleaned(rawKey) ?? ""
        guard cleaned != aemetAPIKey else { return }
        // At launch the key only becomes known: what it brought before is still good.
        let isReplaced = !aemetAPIKey.isEmpty
        aemetAPIKey = cleaned
        guard let city, AEMET.isInSpain(city: city) else {
            if isReplaced { Task { [service] in await service.purgeAEMETCache() } }
            return
        }
        if cleaned.isEmpty {
            aemetTask?.cancel()
            forecasts[WeatherModel.aemet.id] = nil
            statuses[WeatherModel.aemet.id] = .needsKey
            Task { [service] in await service.purgeAEMETCache() }
            rebuild()
        } else if comparison != nil {
            refreshAEMETOnly(for: city, apiKey: cleaned, force: isReplaced, purgeCache: isReplaced)
        } else if isReplaced {
            Task { [weak self] in
                await self?.service.purgeAEMETCache()
                guard let self, self.aemetAPIKey == cleaned else { return }
                self.refresh(force: true)
            }
        } else if !isStartingInitialLaunch {
            refresh(force: false)
        }
    }

    /// Seeds a synthetic AEMET forecast for offline `--aemet-demo` visual QA snapshots.
    func seedDemoAEMETForecast(_ forecast: ModelForecast) {
        aemetAPIKey = "demo-aemet-key"
        forecasts[WeatherModel.aemet.id] = forecast
        statuses[WeatherModel.aemet.id] = .loaded(fetchedAt: forecast.fetchedAt, isStale: false)
        rebuild()
    }

    /// Ensures the Spain inline AEMET key-needed CTA renders deterministically for `--aemet-needs-key-demo` snapshots.
    func seedDemoAEMETNeedsKey() {
        aemetTask?.cancel()
        aemetAPIKey = ""
        forecasts[WeatherModel.aemet.id] = nil
        if isCityInSpain {
            statuses[WeatherModel.aemet.id] = .needsKey
        }
        rebuild()
    }

    /// Forces deterministic offline/failed-fetch states for `--offline-demo` and `--offline-stale-demo` snapshots.
    func seedDemoOffline(keepStaleCache: Bool = false, now: Date = Date()) {
        refreshTask?.cancel()
        aemetTask?.cancel()
        airQualityTask?.cancel()
        warningsTask?.cancel()
        isRefreshing = false
        isOffline = true
        if keepStaleCache, !forecasts.isEmpty {
            let staleAt = now.addingTimeInterval(-3 * 3600)
            for model in visibleModels where forecasts[model.id] != nil {
                statuses[model.id] = .loaded(fetchedAt: staleAt, isStale: true)
            }
            lastUpdated = staleAt
            rebuild(now: now)
        } else {
            forecasts = [:]
            statuses = [:]
            for model in visibleModels {
                if model.source == .aemet && aemetAPIKey.isEmpty {
                    statuses[model.id] = .needsKey
                } else {
                    statuses[model.id] = .failed(.offline)
                }
            }
            lastUpdated = nil
            rebuild(now: now)
        }
    }

    /// Forces a deterministic 0-checks warming report for `--accuracy-empty-demo` visual QA snapshots.
    func seedDemoEmptyAccuracy(now: Date = Date()) {
        accuracyTask?.cancel()
        accuracy = AccuracyReport(
            models: [],
            pendingCount: 18,
            nextCheckTime: now.addingTimeInterval(6 * 3600),
            rankingTime: now.addingTimeInterval(36 * 3600)
        )
    }

    /// Seeds a deterministic precomputed accuracy report for offline demo snapshots.
    func seedDemoAccuracyReport(_ report: AccuracyReport) {
        accuracyTask?.cancel()
        accuracy = report
        if weightConsensusByAccuracy { rebuild() }
    }

    // MARK: - Alerts

    func setDivergenceAlertsEnabled(_ enabled: Bool) {
        alertPermissionTask?.cancel()
        if !enabled {
            notificationPermissionDenied = false
            alertSettings.divergenceAlertsEnabled = false
            return
        }
        alertPermissionTask = Task { [weak self] in
            guard let self else { return }
            let granted = await (self.notifications?.requestAuthorization() ?? true)
            guard !Task.isCancelled else { return }
            if granted {
                self.notificationPermissionDenied = false
                self.alertSettings.divergenceAlertsEnabled = true
                self.evaluateAlerts()
            } else {
                self.notificationPermissionDenied = true
                self.alertSettings.divergenceAlertsEnabled = false
            }
        }
    }

    func setQuietHoursPreset(_ preset: QuietHoursPreset) {
        if let window = preset.window {
            alertSettings.quietHoursEnabled = true
            alertSettings.quietHoursStartHour = window.start
            alertSettings.quietHoursEndHour = window.end
        } else {
            alertSettings.quietHoursEnabled = false
        }
    }

    func dismissNotificationPermissionNotice() {
        notificationPermissionDenied = false
        notifications?.dismissPermissionNotice()
    }

    private func evaluateAlerts(now: Date = Date()) {
        guard let notifications, let city else { return }
        guard comparison != nil || !officialWarnings.isEmpty else { return }
        let enabledModels = visibleModels.filter(isEnabled)
        let freshDates: [Date] = enabledModels.compactMap { model in
            if case let .loaded(fetchedAt, false) = status(of: model) { return fetchedAt }
            return nil
        }
        let loadedDates: [Date] = enabledModels.compactMap { model in
            if case let .loaded(fetchedAt, _) = status(of: model) { return fetchedAt }
            return nil
        }
        let forecastFetchedAt = freshDates.max() ?? loadedDates.max()
        notifications.evaluateAndNotify(
            comparison: comparison,
            city: city,
            settings: alertSettings,
            formatter: formatter,
            uses24Hours: resolvedUses24Hours,
            now: now,
            radarStart: radarNowcastStart,
            radarPeakMmH: radarNowcastPeakMmH,
            officialWarnings: officialWarnings,
            forecastFetchedAt: forecastFetchedAt,
            isStaleForecast: isShowingStaleForecasts,
            warningsFetchedAt: warningsFetchedAt
        )
    }

    // MARK: - Sync

    /// What of the settings travels to other devices.
    var syncSettings: SyncLocalSettings {
        SyncLocalSettings(
            cities: cities,
            disabledModelIDs: disabledModelIDs,
            temperatureUnit: temperatureUnit,
            windUnit: windUnit,
            precipitationUnit: precipitationUnit,
            pressureUnit: pressureUnit,
            clockFormat: clockFormat,
            alertSettings: alertSettings,
            weightConsensusByAccuracy: weightConsensusByAccuracy,
            showAirQuality: showAirQuality,
            aqiScale: aqiScale,
            outdoorPreset: outdoorPreset,
            customOutdoorThresholds: customOutdoorThresholds,
            radarCityPins: radarCityPins
        )
    }

    /// Takes the settings that another device chose.
    func apply(_ settings: SyncLocalSettings) {
        if temperatureUnit != settings.temperatureUnit { temperatureUnit = settings.temperatureUnit }
        if windUnit != settings.windUnit { windUnit = settings.windUnit }
        if let syncedPrecip = settings.precipitationUnit, syncedPrecip != precipitationUnit {
            precipitationUnit = syncedPrecip
        }
        if let syncedPressure = settings.pressureUnit, syncedPressure != pressureUnit {
            pressureUnit = syncedPressure
        }
        if let syncedClock = settings.clockFormat, syncedClock != clockFormat {
            clockFormat = syncedClock
        }
        if let syncedAlerts = settings.alertSettings, syncedAlerts != alertSettings {
            alertSettings = syncedAlerts
        }
        if let syncedWeighted = settings.weightConsensusByAccuracy, syncedWeighted != weightConsensusByAccuracy {
            weightConsensusByAccuracy = syncedWeighted
        }
        if let syncedShowAQ = settings.showAirQuality, syncedShowAQ != showAirQuality {
            showAirQuality = syncedShowAQ
        }
        if let syncedScale = settings.aqiScale, syncedScale != aqiScale {
            aqiScale = syncedScale
        }
        if let syncedPreset = settings.outdoorPreset, syncedPreset != outdoorPreset {
            outdoorPreset = syncedPreset
        }
        if let syncedCustom = settings.customOutdoorThresholds, syncedCustom != customOutdoorThresholds {
            customOutdoorThresholds = syncedCustom
        }
        if let syncedPins = settings.radarCityPins, syncedPins != radarCityPins {
            radarCityPins = syncedPins
        }

        // At least one global (non-AEMET) model stays on so non-Spanish cities never lock into zero models.
        let sanitizedDisabled = WeatherModel.sanitizedDisabledModelIDs(settings.disabledModelIDs)
        if sanitizedDisabled != disabledModelIDs {
            disabledModelIDs = sanitizedDisabled
            preferences.disabledModelIDs = disabledModelIDs
            updateLastUpdated()
            rebuild()
            refreshCityGlances(forceOverwrite: true)
        }

        // And there is always a city to show.
        let sanitizedCities = City.deduplicatedSavedCities(settings.cities)
        guard sanitizedCities != cities, !sanitizedCities.isEmpty else { return }
        glancesTask?.cancel()
        cities = sanitizedCities
        preferences.cities = cities
        let validIDs = Set(switchableCities.map(\.id))
        cityGlances = cityGlances.filter { validIDs.contains($0.key) }
        refreshCityGlances()
        // The position of the Mac is its own.
        if let current = city, current.isCurrentLocation || cities.contains(where: { $0.id == current.id }) { return }
        if let first = cities.first { show(first) }
    }

    // MARK: - Unified Accuracy Mesh & Home Assistant Snapshot

    /// Unique tracked cities (active city + located city + saved cities) eligible for Accuracy Mesh sync and HA API.
    var accuracyTrackedCities: [City] {
        var result: [City] = []
        var seen: Set<String> = []
        let candidates = [city, preferences.locatedCity].compactMap { $0 } + cities
        for candidate in candidates where candidate.hasValidCoordinates {
            let key = AccuracyStore.canonicalCoordKey(latitude: candidate.latitude, longitude: candidate.longitude)
            if seen.insert(key).inserted {
                result.append(candidate)
            }
        }
        return result
    }

    func setAccuracyMeshEnabled(_ enabled: Bool) {
        if isAccuracyMeshEnabled != enabled {
            isAccuracyMeshEnabled = enabled
        }
    }

    func seedDemoAccuracyMeshStatus(peerName: String, cityCount: Int, syncedAt: Date) {
        isAccuracyMeshEnabled = true
        accuracyMeshPeerName = peerName
        accuracyMeshCityCount = max(cityCount, 0)
        accuracyMeshLastSyncedAt = syncedAt
    }

    /// Exports pruned accuracy histories for tracked cities into a bounded wire `SyncAccuracy` payload.
    func exportSyncAccuracy(now: Date = Date()) async -> SyncAccuracy? {
        await tracker.exportSyncAccuracy(for: accuracyTrackedCities, now: now)
    }

    /// Merges peer accuracy histories via idempotent CRDT union, immediately refreshing the active city's
    /// `accuracy` report and accuracy-weighted consensus when updated.
    @discardableResult
    func mergeSyncAccuracy(_ remote: SyncAccuracy, peerName: String?, now: Date = Date()) async -> Bool {
        let tracked = accuracyTrackedCities
        let outcome = await tracker.mergeSyncAccuracy(remote, for: tracked, now: now)
        if outcome.matchedCount > 0 {
            accuracyMeshLastSyncedAt = now
            if let peerName, !peerName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                accuracyMeshPeerName = peerName
            }
            accuracyMeshCityCount = outcome.matchedCount
        }
        if let activeCity = city {
            let activeKey = AccuracyStore.canonicalCoordKey(latitude: activeCity.latitude, longitude: activeCity.longitude)
            if outcome.changedCoordKeys.contains(activeKey) || accuracy == nil {
                let freshReport = await tracker.report(
                    latitude: activeCity.latitude,
                    longitude: activeCity.longitude,
                    now: now
                )
                if self.city?.id == activeCity.id {
                    accuracy = freshReport
                    if weightConsensusByAccuracy {
                        rebuild(now: now)
                    }
                }
            }
        }
        return !outcome.changedCoordKeys.isEmpty
    }

    /// Builds a pure-Core, secret-free snapshot for the read-only Home Assistant HTTP JSON API (port 47836).
    func homeAssistantSnapshot(
        deviceName: String,
        peerCount: Int,
        meshActive: Bool,
        now: Date = Date()
    ) async -> HomeAssistantSnapshot {
        let tracked = accuracyTrackedCities
        let rawReports = await tracker.reports(for: tracked, now: now)
        let accuracyEntries = rawReports.map {
            HomeAssistantSnapshot.CityAccuracyEntry(city: $0.city, coordKey: $0.coordKey, report: $0.report)
        }
        let appVersion = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String)
            ?? HomeAssistantAPI.fallbackVersion
        return HomeAssistantSnapshot(
            appVersion: appVersion,
            deviceName: deviceName,
            peerCount: peerCount,
            accuracyMeshActive: meshActive,
            accuracyWeighted: weightConsensusByAccuracy,
            activeCity: city,
            cities: switchableCities,
            comparison: comparison,
            extendedComparison: extendedComparison,
            days: days,
            daylight: daylight,
            rainNowcast: rainNowcast,
            outdoorWindow: outdoorWindow,
            outdoorPreset: outdoorPreset,
            airQuality: showAirQuality ? airQuality : nil,
            pressureHistory48h: pressureHistory48h,
            advisories: severeAdvisories,
            activeAccuracy: accuracy,
            cityAccuracies: accuracyEntries,
            cityGlances: cityGlances,
            lastUpdated: lastUpdated,
            now: now
        )
    }

    // MARK: - Refreshing

    /// - Parameter force: asks the servers again, even if what we have is recent enough.
    func refresh(force: Bool = false) {
        guard let city else { return }
        refreshTask?.cancel()
        aemetTask?.cancel()
        refreshGeneration &+= 1
        let cGen = cityGeneration
        let rGen = refreshGeneration
        isRefreshing = true
        lastAttempt = Date()
        let key = aemetAPIKey
        for model in visibleModels {
            if model.source == .aemet && key.isEmpty {
                statuses[model.id] = .needsKey
            } else if forecasts[model.id] == nil {
                statuses[model.id] = .loading
            }
        }
        if !AEMET.isInSpain(city: city) {
            forecasts[WeatherModel.aemet.id] = nil
            statuses[WeatherModel.aemet.id] = nil
        }

        refreshTask = Task { [weak self] in
            guard let self else { return }
            // Stale-while-revalidate: immediately hydrate any valid cached forecasts before network I/O
            // so switching cities or launching offline never flashes a blank loading screen.
            if self.forecasts.isEmpty {
                // Otherwise the consensus would show without its weights first.
                if self.weightConsensusByAccuracy, self.accuracy == nil { await self.accuracyTask?.value }
                let applicable = self.visibleModels.filter { $0.source != .aemet || !key.isEmpty }
                let cached = await self.cache.cachedForecasts(
                    for: city,
                    models: applicable,
                    maxAge: ForecastService.staleFor
                )
                guard !Task.isCancelled,
                      self.cityGeneration == cGen,
                      self.refreshGeneration == rGen,
                      self.city?.id == city.id else { return }
                if !cached.isEmpty {
                    let now = Date()
                    // The key may have been removed during the read.
                    let keyChanged = key != self.aemetAPIKey
                    for item in cached where !(keyChanged && item.modelID == WeatherModel.aemet.id) {
                        let age = now.timeIntervalSince(item.fetchedAt)
                        let isStale = age < 0 || age >= ForecastCache.freshFor
                        self.forecasts[item.modelID] = item
                        self.statuses[item.modelID] = .loaded(fetchedAt: item.fetchedAt, isStale: isStale)
                    }
                    self.updateLastUpdated()
                    self.rebuild(now: now)
                }
            }
            await self.service.fetchAll(for: city, aemetAPIKey: key.isEmpty ? nil : key, force: force) { [weak self] model, outcome in
                // Strict generation + city-ID guard prevents slow responses from a previous city/refresh overwriting newer state.
                guard let self, !Task.isCancelled,
                      self.cityGeneration == cGen,
                      self.refreshGeneration == rGen,
                      self.city?.id == city.id,
                      RefreshRules.accepts(model, requestKey: key, currentKey: self.aemetAPIKey) else { return }
                self.apply(outcome, to: model)
            }
            guard !Task.isCancelled,
                  self.cityGeneration == cGen,
                  self.refreshGeneration == rGen,
                  self.city?.id == city.id else { return }
            self.finishRefresh()
        }
        if showAirQuality {
            refreshAirQuality(for: city, force: force)
        }
        refreshOfficialWarnings(for: city, force: force)
    }

    private func refreshAEMETOnly(for city: City, apiKey: String, force: Bool, purgeCache: Bool = false) {
        aemetTask?.cancel()
        let cGen = cityGeneration
        statuses[WeatherModel.aemet.id] = .loading
        aemetTask = Task { [weak self] in
            guard let self else { return }
            if purgeCache {
                await self.service.purgeAEMETCache()
            }
            guard !Task.isCancelled else { return }
            guard let outcome = await self.service.fetchAEMET(for: city, apiKey: apiKey, force: force) else { return }
            guard !Task.isCancelled, self.cityGeneration == cGen, self.city?.id == city.id, self.aemetAPIKey == apiKey else { return }
            self.apply(outcome, to: .aemet)
            self.updateAccuracy()
            self.refreshCityGlances()
            self.evaluateAlerts()
        }
    }

    private func refreshOfficialWarnings(for city: City, force: Bool) {
        warningsTask?.cancel()
        guard ForecastAPI.officialWarningsEndpoint(for: city) != nil else {
            officialWarnings = []
            warningsFetchedAt = nil
            refreshSevereAdvisories()
            return
        }
        let cGen = cityGeneration
        warningsTask = Task { [weak self] in
            guard let self else { return }
            let cached = await self.service.fetchOfficialWarningsCache(for: city, force: force)
            guard !Task.isCancelled, self.cityGeneration == cGen, self.city?.id == city.id else { return }
            self.officialWarnings = cached?.warnings ?? []
            self.warningsFetchedAt = cached?.fetchedAt
            self.refreshSevereAdvisories()
            self.evaluateAlerts()
        }
    }

    private func refreshAirQuality(for city: City, force: Bool) {
        airQualityTask?.cancel()
        let cGen = cityGeneration
        airQualityTask = Task { [weak self] in
            guard let self else { return }
            let fetched = await self.service.fetchAirQuality(for: city, force: force)
            guard !Task.isCancelled, self.cityGeneration == cGen, self.city?.id == city.id, self.showAirQuality else { return }
            if let fetched {
                self.airQuality = fetched
            }
        }
    }

    /// Called every minute, and when the Mac wakes up.
    func tick(now: Date = Date()) {
        if followsLocation, let location, !location.isUndecided,
           LocationRules.isDue(lastRequest: location.lastRequest, now: now, isOpening: false) {
            location.request()
        }
        // Periodic cache hygiene for long-running menu-bar sessions (every 6 hours).
        if lastCachePruneAt.map({ now.timeIntervalSince($0) >= 6 * 3600 || now < $0 }) ?? true {
            lastCachePruneAt = now
            let forecastCache = cache
            let accStore = accuracyStore
            Task.detached(priority: .background) {
                await forecastCache.removeAll(olderThan: 24 * 3600, now: now)
                accStore.prune(now: now)
            }
        }
        guard city != nil else { return }
        let didEvictForecasts = pruneExpiredInMemoryState(now: now)
        let gridChanged = comparison.map { $0.grid != TimeGrid.starting(at: now, hours: Self.horizonHours) } ?? false
        if didEvictForecasts || gridChanged {
            if gridChanged, let today = days.first, now >= today.end {
                selectedDayIndex = nil
                expandedDayIndex = nil
            }
            // A new hour has started or expired models were dropped: refresh the consensus right away.
            scrubber.reset()
            rebuild(now: now)
        }
        guard !isRefreshing else { return }
        // When everything failed, try again sooner: after 1 minute, then 2, 4, 8.
        let wait = failedAttempts == 0
            ? Self.refreshInterval
            : min(Self.refreshInterval, 60 * pow(2, Double(failedAttempts - 1)))
        let refreshDue = lastAttempt.map { attempt in
            let elapsed = now.timeIntervalSince(attempt)
            return elapsed < 0 || elapsed >= wait
        } ?? true
        if refreshDue {
            refresh()
        }
    }

    private func apply(_ outcome: ModelOutcome, to model: WeatherModel) {
        switch outcome {
        case let .loaded(forecast, isStale):
            forecasts[model.id] = forecast
            statuses[model.id] = .loaded(fetchedAt: forecast.fetchedAt, isStale: isStale)
        case let .failed(failure):
            // Preserve valid in-memory offline fallback when network transiently fails.
            let existing = forecasts[model.id]
            if let existing, RefreshRules.keeps(existing, afterFinalFailure: failure.isFinal, now: Date()) {
                statuses[model.id] = .loaded(fetchedAt: existing.fetchedAt, isStale: true)
            } else {
                forecasts[model.id] = nil
                statuses[model.id] = .failed(failure)
            }
        }
        rebuild()
    }

    /// Only the models on screen count: a hidden one may have answered when they failed.
    private func updateLastUpdated() {
        var fresh: [Date] = [], stale: [Date] = []
        for model in visibleModels where isEnabled(model) {
            guard case let .loaded(fetchedAt, isStale) = status(of: model) else { continue }
            if isStale { stale.append(fetchedAt) } else { fresh.append(fetchedAt) }
        }
        lastUpdated = RefreshRules.updatedAt(fresh: fresh, stale: stale)
    }

    private func finishRefresh() {
        let fresh: [Date] = statuses.values.compactMap { status in
            if case let .loaded(fetchedAt, false) = status { return fetchedAt }
            return nil
        }
        failedAttempts = fresh.isEmpty ? failedAttempts + 1 : 0
        updateLastUpdated()
        isRefreshing = false
        updateAccuracy()
        refreshCityGlances()
        evaluateAlerts()
    }

    // MARK: - Accuracy

    /// What is already known about the city, before anything is fetched.
    private func loadAccuracy() {
        guard let city else { return }
        accuracyTask?.cancel()
        let cGen = cityGeneration
        accuracyTask = Task { [weak self] in
            guard let self else { return }
            let report = await self.tracker.report(latitude: city.latitude, longitude: city.longitude)
            guard !Task.isCancelled, self.cityGeneration == cGen, self.city?.id == city.id, self.accuracy == nil else {
                return
            }
            self.accuracy = report
            if self.weightConsensusByAccuracy { self.rebuild() }
        }
    }

    /// Saves what models say for later, and verifies what they said earlier. Models that are hidden are followed
    /// too: showing one again doesn't start its history over.
    private func updateAccuracy() {
        guard let city else { return }
        accuracyTask?.cancel()
        let cGen = cityGeneration
        let current = WeatherModel.catalog.compactMap { forecasts[$0.id] }
        accuracyTask = Task { [weak self] in
            guard let self else { return }
            let report = await self.tracker.update(latitude: city.latitude, longitude: city.longitude, forecasts: current)
            guard !Task.isCancelled, self.cityGeneration == cGen, self.city?.id == city.id else { return }
            self.accuracy = report
            if self.weightConsensusByAccuracy { self.rebuild() }
        }
    }

    /// Callback wired by `PopoverView` so `⌘,` opens Tailscale Sync without touching `StatusController.swift`.
    var onOpenSync: (() -> Void)?

    // MARK: - Keyboard

    func perform(_ command: PopoverCommand) {
        switch command {
        case .refresh:
            if !isRefreshing { refresh(force: true) }
        case let .select(tab):
            if self.tab != tab { self.tab = tab }
        case let .step(delta):
            if tab == .radar {
                radar.step(delta)
            } else if let comparison = activeComparison {
                // The arrows lead: step by the active table column stride (`1 h` or `3 h`) so 3 h columns advance cleanly.
                let stepSize = max(stepHours, 1)
                let nextHour: Int?
                if let current = scrubber.hour, stepSize > 1, comparison.grid.size > 0 {
                    nextHour = min(max(current + delta * stepSize, 0), comparison.grid.size - 1)
                } else {
                    nextHour = PopoverShortcuts.step(from: scrubber.hour, by: delta, count: comparison.grid.size)
                }
                if let hour = nextHour {
                    scrubber.isHoveringMatrix = false
                    scrubber.hovered = nil
                    scrubber.pinned = hour
                }
            }
        case .togglePlayback:
            radar.togglePlayback()
        case let .selectCity(index):
            selectCityByHotkey(index: index)
        case .selectCurrentLocation:
            useCurrentLocation()
        case let .stepCity(delta):
            stepCity(by: delta)
        case .openCitySearch:
            isSearching = true
        case .openSync:
            onOpenSync?()
        case .copyForecastCard:
            copyForecastCard()
        }
    }

    func performSearch(_ command: CitySearchCommand) {
        switch command {
        case let .selectCity(index):
            guard CityShortcuts.savedCity(forHotkey: index + 1, in: cities) != nil else { return }
            selectCityByHotkey(index: index)
            isSearching = false
        case .selectCurrentLocation:
            useCurrentLocation()
            isSearching = false
        case .dismiss:
            if city != nil { isSearching = false }
        case .move, .confirm:
            searchNavigator.send(command)
        }
    }

    private func rebuild(now: Date = Date()) {
        let enabled = visibleModels.filter(isEnabled).compactMap { forecasts[$0.id] }
        guard let city, !enabled.isEmpty else {
            summary = nil
            outdoorWindow = nil
            days = []
            tomorrowDelta = nil
            rainTimeline = nil
            pressureHistory48h = nil
            daylight = []
            extendedDaylight = []
            extendedComparison = nil
            selectedDayIndex = nil
            expandedDayIndex = nil
            comparison = nil
            refreshSevereAdvisories(now: now)
            return
        }

        let weights = weightConsensusByAccuracy ? AccuracyEngine.modelWeights(from: accuracy) : [:]
        // An hour is a day hour when the sun is up at its middle.
        let isDaylight: (Date) -> Bool = { time in
            Solar.isDaylight(at: time.addingTimeInterval(1800), latitude: city.latitude, longitude: city.longitude)
        }
        // Build the full 7-day grid once and derive the 48 h horizon via zero-recomputation slicing.
        let daysGrid = TimeGrid.starting(
            at: now,
            daysAfterToday: DailyOutlook.daysAfterToday,
            timeZone: city.timeZone
        )
        let fullDaylight = daysGrid.indices.map { isDaylight(daysGrid.time(at: $0)) }
        let fullComparison = Comparison(forecasts: enabled, grid: daysGrid, modelWeights: weights, daylight: fullDaylight)

        let comparison: Comparison
        let gridDaylight: [Bool]
        if daysGrid.size >= Self.horizonHours {
            comparison = fullComparison.slice(0..<Self.horizonHours)
            gridDaylight = Array(fullDaylight.prefix(Self.horizonHours))
        } else {
            let grid = TimeGrid.starting(at: now, hours: Self.horizonHours)
            gridDaylight = grid.indices.map { isDaylight(grid.time(at: $0)) }
            comparison = Comparison(forecasts: enabled, grid: grid, modelWeights: weights, daylight: gridDaylight)
        }
        summary = ConsensusSummary(
            comparison: comparison,
            isDaylight: Solar.isDaylight(at: now, latitude: city.latitude, longitude: city.longitude)
        )
        outdoorWindow = ConsensusEngine.bestOutdoorWindow(
            in: comparison,
            preset: outdoorPreset,
            customThresholds: customOutdoorThresholds,
            isDaylight: isDaylight
        )
        days = DailyOutlook.days(in: fullComparison, timeZone: city.timeZone, now: now)
        tomorrowDelta = TomorrowDelta(comparison: fullComparison, timeZone: city.timeZone)
        if let index = selectedDayIndex, !days.indices.contains(index) {
            selectedDayIndex = nil
        }
        if let expanded = expandedDayIndex, !days.indices.contains(expanded) {
            expandedDayIndex = nil
        }
        rainTimeline = RainTimeline(comparison: comparison)
        pressureHistory48h = ConsensusEngine.pressureHistory48h(in: comparison)
        daylight = gridDaylight
        extendedDaylight = fullDaylight
        extendedComparison = fullComparison
        self.comparison = comparison
        refreshSevereAdvisories(now: now)
        if let summary {
            let latestFetch = enabled.map(\.fetchedAt).max() ?? now
            cityGlances[city.id] = CityGlance(
                temperature: summary.temperature,
                confidence: summary.confidence,
                rainOutlook: summary.rainOutlook,
                rainStart: summary.rainStart,
                symbolName: summary.symbolName,
                fetchedAt: latestFetch
            )
        }
        if showDiagnostics {
            refreshCacheDiagnostics(now: now)
        }
    }

    // MARK: - Diagnostics

    func toggleRadarCityPins() {
        radarCityPins.toggle()
    }

    /// Computes per-model freshness & on-disk cache footprint without making any network requests.
    func refreshCacheDiagnostics(now: Date = Date()) {
        diagnosticsTask?.cancel()
        let enabledModels = visibleModels.filter(isEnabled)
        let currentForecasts = forecasts
        let currentStatuses = statuses
        let cityName = city?.name ?? ""
        let aqFetchedAt = airQuality?.fetchedAt
        let aqEnabled = showAirQuality
        let warnFetchedAt = warningsFetchedAt
        let accStore = accuracyStore

        diagnosticsTask = Task { [weak self] in
            guard let self else { return }
            let forecastStats = await self.cache.diskStats()
            let tileStats = await self.radar.diskStats()
            let accStats = await Task.detached(priority: .utility) { accStore.diskStats() }.value
            if Task.isCancelled { return }

            let entries: [ModelFreshnessEntry] = enabledModels.map { model in
                if case .failed = currentStatuses[model.id] {
                    return ModelFreshnessEntry(
                        model: model,
                        status: .failed,
                        fetchedAt: currentForecasts[model.id]?.fetchedAt,
                        pointCount: currentForecasts[model.id]?.points.count ?? 0
                    )
                }
                guard let forecast = currentForecasts[model.id], !forecast.points.isEmpty else {
                    return ModelFreshnessEntry(model: model, status: .missing, fetchedAt: nil, pointCount: 0)
                }
                let age = now.timeIntervalSince(forecast.fetchedAt)
                let isFresh = age >= 0 && age <= ForecastCache.freshFor
                return ModelFreshnessEntry(
                    model: model,
                    status: isFresh ? .fresh : .stale,
                    fetchedAt: forecast.fetchedAt,
                    pointCount: forecast.points.count
                )
            }

            self.cacheDiagnostics = CacheDiagnosticsSnapshot(
                capturedAt: now,
                activeCityName: cityName,
                modelEntries: entries,
                airQualityFetchedAt: aqFetchedAt,
                airQualityEnabled: aqEnabled,
                warningsFetchedAt: warnFetchedAt,
                forecastCacheFiles: forecastStats.fileCount,
                forecastCacheBytes: forecastStats.totalBytes,
                radarTileCount: tileStats.tileCount,
                radarTileBytes: Int64(tileStats.totalBytes),
                accuracyCacheFiles: accStats.fileCount,
                accuracyCacheBytes: accStats.totalBytes
            )
        }
    }

    func clearRadarTileCache() {
        clearTilesTask?.cancel()
        clearTilesTask = Task { [weak self] in
            guard let self else { return }
            await self.radar.clearTileCache()
            guard !Task.isCancelled else { return }
            self.refreshCacheDiagnostics()
            self.showExportNotice("Cleared radar tile cache")
        }
    }
}
