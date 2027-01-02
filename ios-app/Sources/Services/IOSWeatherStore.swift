// SPDX-License-Identifier: LGPL-3.0-only
import Foundation
import Network
import SwiftUI

enum ModelStatus: Equatable {
    case loading
    case loaded(fetchedAt: Date, isStale: Bool)
    case failed(FetchFailure)
    case needsKey
}

enum LocationState: Equatable {
    case idle
    case locating
    case denied
    case failed
}

/// Separate scrubber object so touch dragging across the chart only invalidates chart/matrix readouts.
@MainActor
final class IOSScrubber: ObservableObject {
    @Published var scrubbedHour: Int?
    @Published var focusedModelID: String?

    func toggleModelFocus(_ modelID: String) {
        focusedModelID = focusedModelID == modelID ? nil : modelID
    }

    func reset(clearModelFocus: Bool = false) {
        scrubbedHour = nil
        if clearModelFocus {
            focusedModelID = nil
        }
    }
}

/// Main weather state for the iOS & iPadOS app, sharing Skysplit's pure-Swift Core engine.
@MainActor
final class IOSWeatherStore: ObservableObject {
    static let horizonHours = ConsensusEngine.lookAheadHours
    static let refreshInterval = ForecastCache.freshFor

    @Published private(set) var cities: [City]
    @Published private(set) var city: City?
    @Published private(set) var followsLocation: Bool
    @Published private(set) var locationState = LocationState.idle

    @Published var temperatureUnit: TemperatureUnit {
        didSet {
            preferences.temperatureUnit = temperatureUnit
            if !isBatchUpdating {
                refreshSevereAdvisories()
                updateRadarCityPins()
            }
        }
    }
    @Published var windUnit: WindUnit {
        didSet {
            preferences.windUnit = windUnit
            if !isBatchUpdating { refreshSevereAdvisories() }
        }
    }
    @Published var precipitationUnit: PrecipitationUnit {
        didSet {
            preferences.precipitationUnit = precipitationUnit
            if !isBatchUpdating { refreshSevereAdvisories() }
        }
    }
    @Published var pressureUnit: PressureUnit {
        didSet { preferences.pressureUnit = pressureUnit }
    }
    @Published var clockFormat: ClockFormat {
        didSet {
            preferences.clockFormat = clockFormat
            if !isBatchUpdating { refreshSevereAdvisories() }
        }
    }
    @Published var metric: Metric {
        didSet {
            preferences.metric = metric
            biggestSplit = comparison.flatMap { ConsensusEngine.biggestSplit(in: $0, metric: metric) }
        }
    }
    @Published var stepHours: Int {
        didSet { preferences.stepHours = stepHours }
    }
    @Published var tab: PopoverTab {
        didSet {
            preferences.tab = tab
            if tab == .radar {
                refreshCityGlances()
                if let city {
                    radar.activate(for: city, isDemo: isDemoMode, demoOffline: isDemoOffline)
                }
            } else {
                radar.deactivate(preservePlaybackIntent: false)
            }
        }
    }
    @Published var weightConsensusByAccuracy: Bool {
        didSet {
            preferences.weightConsensusByAccuracy = weightConsensusByAccuracy
            if !isBatchUpdating { rebuild() }
        }
    }
    @Published var showAirQuality: Bool {
        didSet {
            preferences.showAirQuality = showAirQuality
            if !showAirQuality {
                airQualityTask?.cancel()
                airQuality = nil
            } else if let city, airQuality == nil, !isDemoMode {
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
            if !isBatchUpdating { rebuild() }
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
            if outdoorPreset == .custom && !isBatchUpdating {
                rebuild()
            }
        }
    }
    @Published var radarCityPins: Bool {
        didSet {
            preferences.radarCityPins = radarCityPins
            radar.showCityPins = radarCityPins
        }
    }
    @Published var alertSettings: AlertSettings {
        didSet { preferences.alertSettings = alertSettings }
    }

    @Published private(set) var disabledModelIDs: Set<String> {
        didSet {
            // Hiding the only model that answered leaves old forecasts.
            if !isRefreshing, isShowingStaleForecasts { showsAge = true }
        }
    }
    @Published private(set) var statuses: [String: ModelStatus] = [:]
    @Published private(set) var comparison: Comparison?
    @Published private(set) var summary: ConsensusSummary?
    @Published private(set) var outdoorWindow: OutdoorWindow?
    @Published private(set) var biggestSplit: PeakDivergence?
    @Published private(set) var rainTimeline: RainTimeline?
    @Published private(set) var rainNowcast: RainNowcast?
    @Published private(set) var days: [DailyOutlook] = []
    @Published private(set) var tomorrowDelta: TomorrowDelta?
    @Published private(set) var selectedDayIndex: Int?
    @Published var expandedDayIndex: Int?
    @Published private(set) var solar: SolarDay?
    @Published private(set) var moon: MoonPhase = Solar.moonPhase(at: Date())
    @Published private(set) var pressureTrend: PressureTrend?
    @Published private(set) var pressureHistory48h: PressureHistory48h?
    @Published private(set) var airQuality: AirQualityForecast?
    @Published private(set) var officialWarnings: [WeatherAdvisory] = []
    @Published private(set) var advisories: [WeatherAdvisory] = []
    @Published private(set) var cityGlances: [Int: CityGlance] = [:]
    @Published private(set) var accuracy = AccuracyReport()
    /// Whether `accuracy` is that of the city on screen.
    private var hasCityAccuracy = false
    /// When all models were last asked.
    private var lastAttempt = Date.distantPast
    @Published private(set) var accuracyTrend = AccuracyTrend()
    @Published var accuracyMetric: AccuracyMetric = .overall {
        didSet { refreshAccuracyTrend() }
    }
    @Published private(set) var isAccuracyMeshEnabled = false
    @Published private(set) var accuracyMeshLastSyncedAt: Date?
    @Published private(set) var accuracyMeshPeerName: String?
    @Published private(set) var accuracyMeshCityCount = 0
    @Published private(set) var isRefreshing = false
    /// The last refresh brought nothing new for the models on screen.
    @Published private(set) var refreshFailed = false
    /// Off while a refresh may still answer quickly, so that the age doesn't flash by.
    @Published private var showsAge = false
    @Published private(set) var failure: FetchFailure?
    @Published private(set) var isOffline = false

    let scrubber = IOSScrubber()
    let radar: IOSRadarStore
    @Published var demoAccuracyScrubIndex: Int?
    @Published private(set) var localeRevision: UInt64 = 0
    private(set) var isDemoMode = false
    private let demoNoAEMETKey: Bool
    private(set) var isDemoOffline = false
    private let demoStale: Bool
    private let demoRefreshFailed: Bool
    private let demoAccuracyEmpty: Bool
    private let demoExpandDayIndex: Int?
    private let demoScrubHour: Int?
    let demoExpandPressure: Bool
    private let demoStressHero: Bool
    private let demoImperial: Bool
    private let demoMetric: Metric?
    private let demoAccuracyMetric: AccuracyMetric?
    private let demoWindFromDegrees: Double?

    private let preferences: Preferences
    private let cache: ForecastCache
    private let forecastService: IOSForecastService
    private let locationService = IOSLocationService()
    private let accuracyStore: AccuracyStore
    private let accuracyTracker: AccuracyTracker

    private var forecasts: [String: ModelForecast] = [:]
    private var fullComparison: Comparison?
    private var fullDaylight: [Bool] = []
    private var daylight: [Bool] = []
    @Published private(set) var aemetAPIKey: String?
    private var currentHistory = AccuracyHistory()
    private var refreshTask: Task<Void, Never>?
    private var aemetTask: Task<Void, Never>?
    private var pendingRebuildTask: Task<Void, Never>?
    private var airQualityTask: Task<Void, Never>?
    private var warningsTask: Task<Void, Never>?
    private var hasLoadedWarnings = false
    private var accuracyTask: Task<Void, Never>?
    private var cityGlancesTask: Task<Void, Never>?
    private var networkMonitor: NWPathMonitor?
    private let networkQueue = DispatchQueue(label: "io.github.brunoalumn.skysplit.ios.network", qos: .utility)
    private var networkRecovery = NetworkRecoveryTracker(debounceDelay: 1.5, cooldown: 15.0)
    private var networkRecoveryTask: Task<Void, Never>?
    private var hourTicksTask: Task<Void, Never>?
    private var slowRefreshTask: Task<Void, Never>?
    private var systemObservers: [NSObjectProtocol] = []
    private var hasStarted = false
    private var isInBackground = false
    private var isBatchUpdating = false

    private struct SolarDayCacheKey: Hashable {
        let cityID: Int
        let latE3: Int
        let lonE3: Int
        let dayStart: TimeInterval
        let tzID: String
    }

    private struct SolarCurveCacheKey: Hashable {
        let cityID: Int
        let latE3: Int
        let lonE3: Int
        let dayStart: TimeInterval
        let dayEnd: TimeInterval
    }

    private var solarDayCache: [SolarDayCacheKey: SolarDay] = [:]
    private var solarCurveCache: [SolarCurveCacheKey: [Double]] = [:]

    init(
        preferences: Preferences = Preferences(),
        isDemo: Bool = false,
        demoNoAEMETKey: Bool = false,
        demoAccuracyScrubIndex: Int? = nil,
        demoOffline: Bool = false,
        demoStale: Bool = false,
        demoRefreshFailed: Bool = false,
        demoAccuracyEmpty: Bool = false,
        demoExpandDayIndex: Int? = nil,
        demoScrubHour: Int? = nil,
        demoExpandPressure: Bool = false,
        demoStressHero: Bool = false,
        demoImperial: Bool = false,
        demoMetric: Metric? = nil,
        demoAccuracyMetric: AccuracyMetric? = nil,
        demoWindFromDegrees: Double? = nil,
        folder: URL? = nil,
        protocolClasses: [AnyClass]? = nil
    ) {
        self.preferences = preferences
        self.isDemoMode = isDemo
        self.demoNoAEMETKey = demoNoAEMETKey
        self.demoAccuracyScrubIndex = isDemo ? demoAccuracyScrubIndex : nil
        self.isDemoOffline = isDemo && demoOffline
        self.demoStale = isDemo && demoStale
        self.demoRefreshFailed = isDemo && demoRefreshFailed
        self.demoAccuracyEmpty = isDemo && demoAccuracyEmpty
        self.demoExpandDayIndex = isDemo ? demoExpandDayIndex : nil
        self.demoScrubHour = isDemo ? demoScrubHour : nil
        self.demoExpandPressure = isDemo && demoExpandPressure
        self.demoStressHero = isDemo && demoStressHero
        self.demoImperial = isDemo && demoImperial
        self.demoMetric = isDemo ? demoMetric : nil
        self.demoAccuracyMetric = isDemo ? demoAccuracyMetric : nil
        self.demoWindFromDegrees = isDemo ? demoWindFromDegrees : nil

        let cachesDir = folder ?? FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first?
            .appendingPathComponent("Skysplit", isDirectory: true)
        let appSupportDir = folder ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first?
            .appendingPathComponent("Skysplit", isDirectory: true)

        let forecastCache = ForecastCache(directory: isDemo ? nil : cachesDir?.appendingPathComponent("forecasts"))
        let aemetCache = AEMETMunicipalityCache(file: isDemo ? nil : cachesDir?.appendingPathComponent("aemet-municipalities.json"))
        let accStore = AccuracyStore(directory: isDemo ? nil : appSupportDir?.appendingPathComponent("accuracy"))
        let tileCache = isDemo ? nil : cachesDir.map { TileDiskCache(directory: $0.appendingPathComponent(TileDiskCache.directoryName)) }

        self.cache = forecastCache
        self.forecastService = IOSForecastService(
            cache: forecastCache,
            aemetMunicipalities: aemetCache,
            protocolClasses: protocolClasses
        )
        self.accuracyStore = accStore
        let service = self.forecastService
        self.accuracyTracker = AccuracyTracker(store: accStore) { lat, lon, pastHours in
            try await service.observations(latitude: lat, longitude: lon, pastHours: pastHours)
        }
        self.radar = IOSRadarStore(diskCache: tileCache)

        self.cities = preferences.cities
        self.followsLocation = preferences.followsLocation ?? false
        self.temperatureUnit = self.demoImperial ? .fahrenheit : preferences.temperatureUnit
        self.windUnit = self.demoImperial ? .mph : preferences.windUnit
        self.precipitationUnit = self.demoImperial ? .inches : preferences.precipitationUnit
        self.pressureUnit = self.demoImperial ? .inHg : preferences.pressureUnit
        self.clockFormat = self.demoImperial ? .h12 : preferences.clockFormat
        self.metric = self.demoMetric ?? preferences.metric
        self.stepHours = preferences.stepHours
        self.tab = preferences.tab
        self.weightConsensusByAccuracy = preferences.weightConsensusByAccuracy
        self.showAirQuality = preferences.showAirQuality
        self.aqiScale = self.demoImperial ? .us : preferences.aqiScale
        self.outdoorPreset = preferences.outdoorPreset
        self.customOutdoorThresholds = preferences.customOutdoorThresholds
        self.radarCityPins = preferences.radarCityPins
        self.alertSettings = preferences.alertSettings
        self.disabledModelIDs = WeatherModel.sanitizedDisabledModelIDs(preferences.disabledModelIDs)
        if let demoAcc = self.demoAccuracyMetric {
            self.accuracyMetric = demoAcc
        }

        self.radar.showCityPins = preferences.radarCityPins

        if followsLocation, let located = preferences.locatedCity {
            self.city = located
        } else if let savedID = preferences.selectedCityID, let found = cities.first(where: { $0.id == savedID }) {
            self.city = found
        } else {
            self.city = cities.first
        }

        locationService.onEvent = { [weak self] event in
            self?.handleLocationEvent(event)
        }
        installSystemObservers()
    }

    deinit {
        for observer in systemObservers {
            NotificationCenter.default.removeObserver(observer)
        }
        systemObservers.removeAll()
        networkMonitor?.pathUpdateHandler = nil
        networkMonitor?.cancel()
        networkRecoveryTask?.cancel()
        pendingRebuildTask?.cancel()
        refreshTask?.cancel()
        airQualityTask?.cancel()
        warningsTask?.cancel()
        accuracyTask?.cancel()
        cityGlancesTask?.cancel()
        forecastService.invalidate()
    }

    // MARK: - Derived Helpers

    var formatter: UnitFormatter {
        UnitFormatter(
            temperature: temperatureUnit,
            wind: windUnit,
            precipitation: precipitationUnit,
            pressure: pressureUnit
        )
    }

    var timeZone: TimeZone {
        city?.timeZone ?? .current
    }

    var timeLabels: TimeLabels {
        TimeLabels(timeZone: timeZone, clockFormat: clockFormat)
    }

    var localTimeLabels: TimeLabels {
        TimeLabels(timeZone: .current, clockFormat: clockFormat)
    }

    var applicableModels: [WeatherModel] {
        guard let city else { return WeatherModel.globalModels }
        return WeatherModel.catalog.filter { model in
            if model.source == .aemet {
                return AEMET.isInSpain(city: city)
            }
            return true
        }
    }

    var isCityInSpain: Bool {
        guard let city else { return false }
        return AEMET.isInSpain(city: city)
    }

    var hasAEMETAPIKey: Bool {
        guard let key = aemetAPIKey?.trimmingCharacters(in: .whitespacesAndNewlines) else { return false }
        return !key.isEmpty
    }

    var needsAEMETKeyForCurrentCity: Bool {
        isCityInSpain && isModelEnabled(WeatherModel.aemet.id) && !hasAEMETAPIKey
    }

    var hasInvalidAEMETKeyForCurrentCity: Bool {
        guard isCityInSpain && isModelEnabled(WeatherModel.aemet.id) else { return false }
        if case .failed(.invalidKey) = statuses[WeatherModel.aemet.id] {
            return true
        }
        return false
    }

    var enabledModels: [WeatherModel] {
        applicableModels.filter { !disabledModelIDs.contains($0.id) }
    }

    /// Number of enabled models that will actually be queried for the active city (omits AEMET in Spain without a key).
    var askingModelCount: Int {
        enabledModels.filter { $0.source != .aemet || hasAEMETAPIKey }.count
    }

    var hasStaleData: Bool {
        !loadedTimes.stale.isEmpty
    }

    /// A model that a server refuses stays stale while the others are fresh. It isn't asked again at every return.
    private var isStaleDataDue: Bool {
        isShowingStaleForecasts
            || (hasStaleData && RefreshRules.isDue(last: lastAttempt, interval: Self.refreshInterval, now: Date()))
    }

    /// The time of the forecasts on screen.
    var lastUpdated: Date? {
        let loaded = loadedTimes
        return RefreshRules.updatedAt(fresh: loaded.fresh, stale: loaded.stale)
    }

    private var loadedTimes: (fresh: [Date], stale: [Date]) {
        var fresh: [Date] = [], stale: [Date] = []
        for model in enabledModels {
            guard case let .loaded(fetchedAt, isStale) = statuses[model.id] else { continue }
            if isStale { stale.append(fetchedAt) } else { fresh.append(fetchedAt) }
        }
        return (fresh, stale)
    }

    private var isShowingStaleForecasts: Bool {
        let loaded = loadedTimes
        return loaded.fresh.isEmpty && !loaded.stale.isEmpty
    }

    /// Set when the forecasts on screen are old and that is worth telling.
    var staleSince: Date? {
        guard comparison != nil, isOffline || (showsAge && isShowingStaleForecasts) else { return nil }
        return lastUpdated
    }

    private var isWaitingForModels: Bool {
        enabledModels.contains {
            if case .loading = statuses[$0.id] { return true }
            return false
        }
    }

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

    var activeChartComparison: Comparison? {
        guard let fullComparison else { return comparison }
        if let idx = selectedDayIndex, days.indices.contains(idx) {
            let range = DailyOutlook.chartRange(for: days[idx], in: fullComparison.grid.size)
            return fullComparison.slice(range)
        }
        return comparison
    }

    var activeChartDaylight: [Bool] {
        guard let fullComparison, !fullDaylight.isEmpty else { return daylight }
        if let idx = selectedDayIndex, days.indices.contains(idx) {
            let range = DailyOutlook.chartRange(for: days[idx], in: fullComparison.grid.size)
            let lo = min(max(range.lowerBound, 0), fullDaylight.count)
            let hi = min(max(range.upperBound, lo), fullDaylight.count)
            return Array(fullDaylight[lo..<hi])
        }
        return daylight
    }

    var activePressureHistory: PressureHistory48h? {
        if selectedDayIndex == nil {
            return pressureHistory48h
        }
        return activeChartComparison.flatMap { ConsensusEngine.pressureHistory48h(in: $0) }
    }

    func airQualityPoint(at date: Date) -> AirQualityPoint? {
        guard showAirQuality, let airQuality else { return nil }
        return airQuality.point(nearestTo: date)
    }

    var currentAirQualityPoint: AirQualityPoint? {
        airQualityPoint(at: comparison?.grid.start ?? Date())
    }

    func pressureTrend(at hour: Int, in targetComparison: Comparison? = nil) -> PressureTrend? {
        guard let target = targetComparison ?? activeChartComparison ?? comparison else { return nil }
        return ConsensusEngine.pressureTrend(in: target, at: hour)
    }

    func moonPhase(at referenceDate: Date) -> MoonPhase {
        Solar.moonPhase(at: referenceDate)
    }

    /// Computes a `SolarDay` for `referenceDate`, memoizing per-day sunrise/sunset/twilight bisections
    /// so scrubbing smoothly across hours of the same day never re-runs the full astronomical sweep.
    func solarDay(at referenceDate: Date) -> SolarDay? {
        guard let city else { return solar }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = city.timeZone
        let dayStart = calendar.startOfDay(for: referenceDate)
        let latE3 = city.latitude.isFinite ? Int((city.latitude * 1000).rounded()) : 0
        let lonE3 = city.longitude.isFinite ? Int((city.longitude * 1000).rounded()) : 0
        let key = SolarDayCacheKey(
            cityID: city.id,
            latE3: latE3,
            lonE3: lonE3,
            dayStart: dayStart.timeIntervalSince1970,
            tzID: city.timeZone.identifier
        )
        let base: SolarDay
        if let cached = solarDayCache[key] {
            base = cached
        } else {
            let computed = Solar.day(
                at: referenceDate,
                latitude: city.latitude,
                longitude: city.longitude,
                timeZone: city.timeZone
            )
            if solarDayCache.count >= 16 { solarDayCache.removeAll() }
            solarDayCache[key] = computed
            return computed
        }

        let currentElevation = Solar.elevation(at: referenceDate, latitude: city.latitude, longitude: city.longitude)
        let daySpan = max(base.dayEnd.timeIntervalSince(base.dayStart), 60)
        let remainingSeconds: TimeInterval = {
            if base.isPolarDay {
                return min(max(base.dayEnd.timeIntervalSince(referenceDate), 0), daySpan)
            }
            if base.isPolarNight { return 0 }
            if let sunrise = base.sunrise, let sunset = base.sunset {
                if sunrise <= sunset {
                    if referenceDate >= sunrise && referenceDate <= sunset {
                        return max(sunset.timeIntervalSince(referenceDate), 0)
                    }
                    return 0
                } else {
                    return Double(
                        Solar.day(
                            at: referenceDate,
                            latitude: city.latitude,
                            longitude: city.longitude,
                            timeZone: city.timeZone
                        ).remainingDaylightMinutes
                    ) * 60
                }
            } else if base.sunrise != nil || base.sunset != nil {
                return Double(
                    Solar.day(
                        at: referenceDate,
                        latitude: city.latitude,
                        longitude: city.longitude,
                        timeZone: city.timeZone
                    ).remainingDaylightMinutes
                ) * 60
            }
            return 0
        }()
        let minutesUntilSunrise: Int? = {
            guard currentElevation <= Solar.daylightHorizonDegrees, !base.isPolarNight,
                  let sunrise = base.sunrise, sunrise > referenceDate else { return nil }
            return max(Int((sunrise.timeIntervalSince(referenceDate) / 60).rounded()), 1)
        }()
        return SolarDay(
            dayStart: base.dayStart,
            dayEnd: base.dayEnd,
            reference: referenceDate,
            sunrise: base.sunrise,
            solarNoon: base.solarNoon,
            sunset: base.sunset,
            daylightMinutes: base.daylightMinutes,
            remainingDaylightMinutes: max(Int((remainingSeconds / 60).rounded()), 0),
            minutesUntilSunrise: minutesUntilSunrise,
            currentElevation: currentElevation,
            maxElevation: base.maxElevation,
            isPolarDay: base.isPolarDay,
            isPolarNight: base.isPolarNight,
            morningBlueStart: base.morningBlueStart,
            morningGoldenEnd: base.morningGoldenEnd,
            eveningGoldenStart: base.eveningGoldenStart,
            eveningBlueEnd: base.eveningBlueEnd
        )
    }

    /// Memoized solar elevation curve across `[solarDay.dayStart, solarDay.dayEnd]` for Canvas rendering.
    func solarElevationCurve(for solarDay: SolarDay) -> [Double] {
        guard let city else { return [] }
        let latE3 = city.latitude.isFinite ? Int((city.latitude * 1000).rounded()) : 0
        let lonE3 = city.longitude.isFinite ? Int((city.longitude * 1000).rounded()) : 0
        let key = SolarCurveCacheKey(
            cityID: city.id,
            latE3: latE3,
            lonE3: lonE3,
            dayStart: solarDay.dayStart.timeIntervalSince1970,
            dayEnd: solarDay.dayEnd.timeIntervalSince1970
        )
        if let cached = solarCurveCache[key] {
            return cached
        }
        let computed = Solar.elevationCurve(
            start: solarDay.dayStart,
            end: solarDay.dayEnd,
            latitude: city.latitude,
            longitude: city.longitude,
            count: 289
        )
        if solarCurveCache.count >= 16 { solarCurveCache.removeAll() }
        solarCurveCache[key] = computed
        return computed
    }

    /// Consensus surface wind for the current hour (`speedMs` in m/s, `directionDegrees` where wind blows FROM).
    var surfaceWind: (speedMs: Double, directionDegrees: Double)? {
        if isDemoMode, !isDemoOffline, let overrideDir = demoWindFromDegrees, overrideDir.isFinite {
            let normalized = positiveRemainder(overrideDir, 360.0)
            return (speedMs: 6.8, directionDegrees: normalized)
        }
        guard let now = comparison?.consensus.first,
              let speed = now[.wind]?.median,
              let direction = now.windDirection,
              speed.isFinite, direction.isFinite
        else { return nil }
        let stream = WindStream(direction: direction, speed: speed)
        return stream.isCalm ? nil : (speed, direction)
    }

    // MARK: - Lifecycle

    func start(initialTab: PopoverTab? = nil) {
        if let initialTab {
            tab = initialTab
        }
        guard !hasStarted else { return }
        hasStarted = true
        if isDemoMode {
            loadDemoData()
            return
        }
        startNetworkMonitor()
        startHourTicks()
        if let city {
            refresh(force: false)
            if tab == .radar {
                radar.activate(for: city, isDemo: false)
            }
            if followsLocation, !locationService.isUndecided,
               LocationRules.isDue(lastRequest: locationService.lastRequest, now: Date(), isOpening: true) {
                locationService.request()
            }
        } else if followsLocation {
            requestCurrentLocation()
        } else {
            // Seed a sensible first-launch city (Madrid) until the user picks one or enables GPS.
            let starter = City(
                id: 3117735,
                name: "Madrid",
                region: "Madrid",
                country: "Spain",
                countryCode: "ES",
                latitude: 40.4165,
                longitude: -3.7026,
                timeZoneID: "Europe/Madrid"
            )
            addAndSelectCity(starter)
        }
    }

    func handleSceneActive() {
        let returningFromBackground = isInBackground
        isInBackground = false
        if isDemoMode {
            if tab == .radar, let city {
                radar.resumeFromInactive(for: city, isDemo: true, demoOffline: isDemoOffline)
            }
            return
        }
        let now = Date()
        TimeLabels.invalidateLocaleCache()
        localeRevision &+= 1
        if followsLocation, !locationService.isUndecided,
           (city == nil || LocationRules.isDue(lastRequest: locationService.lastRequest, now: now, isOpening: true)) {
            locationService.request()
        }
        guard let city else { return }
        dropPassedTime(now: now)
        startHourTicks()
        // Going to the background may have cancelled a refresh.
        let isWaiting = forecasts.isEmpty || isWaitingForModels
        let stale = isWaiting
            || isStaleDataDue
            || (lastUpdated.map {
                let elapsed = now.timeIntervalSince($0)
                return elapsed < 0 || elapsed >= Self.refreshInterval
            } ?? true)
        if stale && !isRefreshing && (!isOffline || isWaiting) {
            refresh(force: false)
        } else if !isRefreshing {
            // Going to the background may also have cancelled what loads next to the forecasts.
            if !hasCityAccuracy {
                loadCachedAccuracy(for: city)
            }
            if showAirQuality && airQuality == nil && !isOffline {
                refreshAirQuality(for: city, force: false)
            }
            if !hasLoadedWarnings && !isOffline && ForecastAPI.officialWarningsEndpoint(for: city) != nil {
                refreshOfficialWarnings(for: city, force: false)
            }
            if returningFromBackground && tab == .radar {
                refreshCityGlances()
            }
        }
        if tab == .radar {
            radar.resumeFromInactive(for: city, isDemo: false)
        }
    }

    private func installSystemObservers() {
        let tzObserver = NotificationCenter.default.addObserver(
            forName: .NSSystemTimeZoneDidChange,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.handleTimeZoneOrLocaleDidChange()
            }
        }
        let clockObserver = NotificationCenter.default.addObserver(
            forName: .NSSystemClockDidChange,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.handleSystemClockDidChange()
            }
        }
        let localeObserver = NotificationCenter.default.addObserver(
            forName: NSLocale.currentLocaleDidChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.handleTimeZoneOrLocaleDidChange()
            }
        }
        systemObservers = [tzObserver, clockObserver, localeObserver]
    }

    func handleTimeZoneOrLocaleDidChange(now: Date = Date()) {
        NSTimeZone.resetSystemTimeZone()
        TimeLabels.invalidateLocaleCache()
        localeRevision &+= 1
        guard !isDemoMode else { return }
        dropPassedTime(now: now)
        rebuild()
        if !isInBackground {
            startHourTicks()
            if followsLocation, !locationService.isUndecided,
               LocationRules.isDue(lastRequest: locationService.lastRequest, now: now, isOpening: true) {
                locationService.request()
            }
        }
    }

    func handleSystemClockDidChange(now: Date = Date()) {
        TimeLabels.invalidateLocaleCache()
        localeRevision &+= 1
        guard !isDemoMode else { return }
        dropPassedTime(now: now)
        if !isInBackground {
            startHourTicks()
            let stale = forecasts.isEmpty
                || isWaitingForModels
                || isStaleDataDue
                || (lastUpdated.map {
                    let elapsed = now.timeIntervalSince($0)
                    return elapsed < 0 || elapsed >= Self.refreshInterval
                } ?? true)
            if stale && !isRefreshing && (!isOffline || forecasts.isEmpty || isWaitingForModels) {
                refresh(force: false)
            }
        }
    }

    /// A comparison starts at the hour it was built in, shown as "now". Without this, coming back to the app offline, or
    /// leaving it open, would keep an hour that is over, or forecasts too old to use.
    private func dropPassedTime(now: Date = Date()) {
        var hasExpired = false
        for (modelID, forecast) in forecasts {
            switch RefreshRules.age(fetchedAt: forecast.fetchedAt, now: now) {
            case .fresh:
                break
            case .stale:
                if case .loaded(_, false) = statuses[modelID] {
                    statuses[modelID] = .loaded(fetchedAt: forecast.fetchedAt, isStale: true)
                }
            case .expired:
                forecasts[modelID] = nil
                statuses[modelID] = isOffline ? .failed(.offline) : .loading
                hasExpired = true
            }
        }
        guard let grid = comparison?.grid,
              hasExpired || grid.start != TimeGrid.starting(at: now, hours: 0).start else { return }
        if let today = days.first, now >= today.end {
            selectedDayIndex = nil
            expandedDayIndex = nil
        }
        scrubber.reset()
        rebuild()
    }

    private func startHourTicks() {
        hourTicksTask?.cancel()
        hourTicksTask = Task { [weak self] in
            while !Task.isCancelled {
                let elapsed = Date().timeIntervalSince1970.truncatingRemainder(dividingBy: secondsPerHour)
                // Without a tolerance, the system may wake a long sleep minutes late.
                try? await Task.sleep(for: .seconds(secondsPerHour - elapsed + 1), tolerance: .seconds(1), clock: .continuous)
                guard !Task.isCancelled, let self else { return }
                self.dropPassedTime()
                if !self.isRefreshing && (!self.isOffline || self.isWaitingForModels) { self.refresh(force: false) }
            }
        }
    }

    func handleSceneInactive() {
        radar.pauseForInactive()
    }

    func handleSceneBackground() {
        isInBackground = true
        hourTicksTask?.cancel()
        hourTicksTask = nil
        radar.deactivate(preservePlaybackIntent: true, purgeMemory: true)
        networkRecoveryTask?.cancel()
        networkRecoveryTask = nil
        cancelRefresh()
        aemetTask?.cancel()
        aemetTask = nil
        airQualityTask?.cancel()
        airQualityTask = nil
        warningsTask?.cancel()
        warningsTask = nil
        accuracyTask?.cancel()
        accuracyTask = nil
        cityGlancesTask?.cancel()
        cityGlancesTask = nil
        if locationState == .locating {
            locationService.cancelPending()
            locationState = .idle
        }
    }

    // MARK: - Cities & Location

    func selectCity(id: Int) {
        if let saved = cities.first(where: { $0.id == id }) {
            select(saved)
        } else if let located = preferences.locatedCity, located.id == id {
            select(located)
        }
    }

    func select(_ newCity: City) {
        locationService.cancelPending()
        let changed = city?.id != newCity.id || city?.latitude != newCity.latitude || city?.longitude != newCity.longitude
        city = newCity
        followsLocation = newCity.isCurrentLocation
        preferences.followsLocation = followsLocation
        if !newCity.isCurrentLocation {
            preferences.selectedCityID = newCity.id
        } else {
            preferences.locatedCity = newCity
        }
        if changed {
            scrubber.reset(clearModelFocus: true)
            selectedDayIndex = nil
            expandedDayIndex = nil
            demoAccuracyScrubIndex = nil
            if isDemoMode {
                seedDemoWeather(for: newCity)
            } else {
                aemetTask?.cancel()
                aemetTask = nil
                forecasts = [:]
                statuses = [:]
                refreshFailed = false
                showsAge = false
                comparison = nil
                fullComparison = nil
                daylight = []
                airQuality = nil
                officialWarnings = []
                hasLoadedWarnings = false
                advisories = []
                accuracy = AccuracyReport()
                accuracyTrend = AccuracyTrend()
                currentHistory = AccuracyHistory()
                hasCityAccuracy = false
                refresh(force: false)
            }
            if tab == .radar {
                radar.activate(for: newCity, isDemo: isDemoMode, demoOffline: isDemoOffline)
            }
        }
    }

    func isCitySaved(_ candidate: City) -> Bool {
        cities.contains { $0.matchesSavedCity(candidate) }
    }

    func addAndSelectCity(_ newCity: City) {
        if !newCity.isCurrentLocation {
            if let existing = cities.first(where: { $0.matchesSavedCity(newCity) }) {
                select(existing)
                return
            }
            cities.append(newCity)
            cities = Array(City.deduplicatedSavedCities(cities).prefix(SyncBundle.maxCities))
            preferences.cities = cities
        }
        select(newCity)
    }

    func removeCity(_ target: City) {
        cities.removeAll { $0.id == target.id }
        preferences.cities = cities
        cityGlances.removeValue(forKey: target.id)
        if city?.id == target.id {
            if let next = cities.first {
                select(next)
            } else {
                cancelRefresh()
                city = nil
            }
        }
    }

    func moveCities(from source: IndexSet, to destination: Int) {
        var copy = cities
        copy.move(fromOffsets: source, toOffset: destination)
        cities = copy
        preferences.cities = cities
    }

    func requestCurrentLocation() {
        followsLocation = true
        preferences.followsLocation = true
        locationState = .locating
        locationService.request()
    }

    func searchCities(_ query: String) async -> Result<[City], FetchFailure> {
        await searchCitiesCancellable(query) ?? .success([])
    }

    func searchCitiesCancellable(_ query: String) async -> Result<[City], FetchFailure>? {
        let sanitized = ForecastAPI.sanitizeGeocodingQuery(query)
        guard sanitized.count >= 2 else { return .success([]) }
        if isDemoMode {
            if isOffline {
                return .failure(.offline)
            }
            let matches = Self.demoCities.filter { $0.matchesSearchQuery(sanitized) }
            return .success(matches)
        }
        let lang = Locale.preferredLanguages.first?.prefix(2).lowercased() ?? "en"
        do {
            let hits = try await forecastService.searchCities(sanitized, language: String(lang))
            return Task.isCancelled ? nil : .success(hits)
        } catch is CancellationError {
            return nil
        } catch let err as FetchFailure {
            return Task.isCancelled ? nil : .failure(err)
        } catch {
            return Task.isCancelled ? nil : .failure(.offline)
        }
    }

    private func handleLocationEvent(_ event: IOSLocationService.Event) {
        switch event {
        case .locating:
            locationState = .locating
        case let .found(foundCity):
            locationState = .idle
            let resolved = LocationRules.update(preferences.locatedCity, with: foundCity)
            preferences.locatedCity = resolved
            if followsLocation {
                select(resolved)
            }
        case .denied:
            locationState = .denied
            followsLocation = false
            preferences.followsLocation = false
            preferences.locatedCity = nil
            if city?.isCurrentLocation == true {
                if let fallback = cities.first {
                    select(fallback)
                } else {
                    cancelRefresh()
                    city = nil
                }
            }
        case .failed:
            locationState = .failed
        }
    }

    // MARK: - Models & Selection

    func isModelEnabled(_ modelID: String) -> Bool {
        !disabledModelIDs.contains(modelID)
    }

    func toggleModel(_ modelID: String) {
        if disabledModelIDs.contains(modelID) {
            disabledModelIDs.remove(modelID)
        } else {
            let currentlyEnabled = applicableModels.filter { !disabledModelIDs.contains($0.id) }
            guard currentlyEnabled.count > 1 else { return }
            disabledModelIDs.insert(modelID)
            if scrubber.focusedModelID == modelID {
                scrubber.focusedModelID = nil
            }
        }
        disabledModelIDs = WeatherModel.sanitizedDisabledModelIDs(disabledModelIDs)
        preferences.disabledModelIDs = disabledModelIDs
        rebuild()
    }

    func toggleDaySelection(at index: Int) {
        if selectedDayIndex == index {
            selectedDayIndex = nil
        } else if days.indices.contains(index) {
            selectedDayIndex = index
            scrubber.scrubbedHour = nil
        }
    }

    /// Shows an hour of the next 48 on the chart. Insights and advisories are about those, not about a selected day.
    func showHour(_ hour: Int) {
        selectedDayIndex = nil
        scrubber.scrubbedHour = hour
    }

    // MARK: - Refreshing

    func refresh(force: Bool = true) {
        guard let city else { return }
        if isDemoMode {
            seedDemoWeather(for: city)
            return
        }
        cancelRefresh()
        isRefreshing = true
        lastAttempt = Date()
        refreshFailed = false
        failure = nil
        slowRefreshTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(3))
            guard let self, !Task.isCancelled else { return }
            self.showsAge = true
        }

        let targetCity = city
        let cleanAEMET = aemetAPIKey?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        for model in applicableModels {
            if model.source == .aemet && cleanAEMET.isEmpty {
                statuses[model.id] = .needsKey
            } else if forecasts[model.id] == nil {
                statuses[model.id] = .loading
            }
        }
        if cleanAEMET.isEmpty || !isCityInSpain {
            if !isCityInSpain { statuses[WeatherModel.aemet.id] = nil }
            if forecasts.removeValue(forKey: WeatherModel.aemet.id) != nil { rebuild() }
        }

        if !hasCityAccuracy { loadCachedAccuracy(for: targetCity) }
        let accuracyLoading = hasCityAccuracy || !weightConsensusByAccuracy ? nil : accuracyTask

        refreshTask = Task { [weak self] in
            guard let self else { return }
            // Otherwise the consensus would show without its weights first, or with those of another city.
            await accuracyLoading?.value
            guard !Task.isCancelled else { return }
            if self.forecasts.isEmpty {
                await self.showCachedForecasts(for: targetCity, requestAEMETKey: cleanAEMET)
                guard !Task.isCancelled, self.city?.id == targetCity.id else { return }
            }
            var hasChanges = false
            await self.forecastService.fetchAll(for: targetCity, aemetAPIKey: cleanAEMET, force: force) { [weak self] model, outcome in
                guard let self, !Task.isCancelled, self.city?.id == targetCity.id,
                      RefreshRules.accepts(model, requestKey: cleanAEMET, currentKey: self.aemetAPIKey ?? "") else { return }
                if self.apply(outcome, to: model) {
                    hasChanges = true
                    self.scheduleCoalescedRebuild()
                }
            }
            guard !Task.isCancelled, self.city?.id == targetCity.id else { return }
            self.pendingRebuildTask?.cancel()
            self.pendingRebuildTask = nil
            if hasChanges {
                self.rebuild()
            }
            self.slowRefreshTask?.cancel()
            self.isRefreshing = false
            self.refreshFailed = self.isShowingStaleForecasts
            self.showsAge = self.refreshFailed
            if self.forecasts.isEmpty {
                let firstFailure = self.statuses.values.compactMap { status -> FetchFailure? in
                    if case let .failed(err) = status { return err }
                    return nil
                }.first
                self.failure = firstFailure ?? .offline
            } else {
                self.failure = nil
                self.updateAccuracy(for: targetCity)
                self.refreshCityGlances()
            }
        }

        if showAirQuality {
            refreshAirQuality(for: targetCity, force: force)
        }
        refreshOfficialWarnings(for: targetCity, force: force)
    }

    /// Returns whether the forecasts changed.
    private func apply(_ outcome: ModelOutcome, to model: WeatherModel) -> Bool {
        switch outcome {
        case let .loaded(forecast, isStale):
            forecasts[model.id] = forecast
            statuses[model.id] = .loaded(fetchedAt: forecast.fetchedAt, isStale: isStale)
            return true
        case let .failed(failure):
            if let existing = forecasts[model.id],
               RefreshRules.keeps(existing, afterFinalFailure: failure.isFinal, now: Date()) {
                statuses[model.id] = .loaded(fetchedAt: existing.fetchedAt, isStale: true)
                return false
            }
            statuses[model.id] = .failed(failure)
            return forecasts.removeValue(forKey: model.id) != nil
        }
    }

    /// Shows what is on disk while the network answers, which can take a minute on a bad connection.
    private func showCachedForecasts(for targetCity: City, requestAEMETKey: String) async {
        let hasAEMETKey = !requestAEMETKey.isEmpty
        let models = applicableModels.filter { $0.source != .aemet || hasAEMETKey }
        let now = Date()
        let cached = await cache.cachedForecasts(for: targetCity, models: models, maxAge: RefreshRules.usableFor, now: now)
        guard !Task.isCancelled, city?.id == targetCity.id, !cached.isEmpty else { return }
        let currentAEMETKey = aemetAPIKey?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let keyChanged = requestAEMETKey != currentAEMETKey
        var applied = false
        for forecast in cached where !(keyChanged && forecast.modelID == WeatherModel.aemet.id) {
            forecasts[forecast.modelID] = forecast
            let age = now.timeIntervalSince(forecast.fetchedAt)
            let isStale = age < 0 || age >= ForecastCache.freshFor
            statuses[forecast.modelID] = .loaded(fetchedAt: forecast.fetchedAt, isStale: isStale)
            applied = true
        }
        if applied { rebuild() }
    }

    private func cancelRefresh() {
        refreshTask?.cancel()
        refreshTask = nil
        slowRefreshTask?.cancel()
        slowRefreshTask = nil
        if isRefreshing { lastAttempt = .distantPast }
        isRefreshing = false
        if pendingRebuildTask != nil {
            pendingRebuildTask?.cancel()
            pendingRebuildTask = nil
            rebuild()
        }
    }

    func refreshAsync(force: Bool = true) async {
        refresh(force: force)
        await refreshTask?.value
    }

    /// Immediate first-paint rebuild when empty, otherwise coalesced across a 40ms burst to avoid 7× cold-start rebuilds.
    private func scheduleCoalescedRebuild() {
        if comparison == nil {
            pendingRebuildTask?.cancel()
            pendingRebuildTask = nil
            rebuild()
            return
        }
        if pendingRebuildTask != nil { return }
        pendingRebuildTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 40_000_000)
            guard let self, !Task.isCancelled else { return }
            self.pendingRebuildTask = nil
            self.rebuild()
        }
    }

    private func refreshAirQuality(for targetCity: City, force: Bool) {
        airQualityTask?.cancel()
        airQualityTask = Task { [weak self] in
            guard let self else { return }
            let result = await self.forecastService.fetchAirQuality(for: targetCity, force: force)
            guard !Task.isCancelled, self.city?.id == targetCity.id else { return }
            self.airQuality = result
        }
    }

    private func refreshOfficialWarnings(for targetCity: City, force: Bool) {
        warningsTask?.cancel()
        guard ForecastAPI.officialWarningsEndpoint(for: targetCity) != nil else {
            officialWarnings = []
            hasLoadedWarnings = true
            refreshSevereAdvisories()
            return
        }
        warningsTask = Task { [weak self] in
            guard let self else { return }
            let entry = await self.forecastService.fetchOfficialWarningsCache(for: targetCity, force: force)
            guard !Task.isCancelled, self.city?.id == targetCity.id else { return }
            self.officialWarnings = entry?.warnings ?? []
            self.hasLoadedWarnings = entry != nil
            self.refreshSevereAdvisories()
        }
    }

    private func updateAccuracy(for targetCity: City) {
        let loadedForecasts = Array(forecasts.values)
        guard !loadedForecasts.isEmpty else { return }
        accuracyTask?.cancel()
        accuracyTask = Task { [weak self] in
            guard let self else { return }
            let report = await self.accuracyTracker.update(
                latitude: targetCity.latitude,
                longitude: targetCity.longitude,
                forecasts: loadedForecasts
            )
            let history = await self.accuracyTracker.history(
                latitude: targetCity.latitude,
                longitude: targetCity.longitude
            )
            guard !Task.isCancelled, self.city?.id == targetCity.id else { return }
            self.accuracy = report
            self.hasCityAccuracy = true
            self.currentHistory = history
            self.refreshAccuracyTrend()
            if self.weightConsensusByAccuracy {
                self.rebuild()
            }
        }
    }

    func refreshAccuracyTrend() {
        let raw = AccuracyEngine.computeTrend(currentHistory, metric: accuracyMetric)
        let rankedIDs = Set(
            accuracy.ranking(of: accuracyMetric)
                .filter { $0.rank != nil && $0.sampleCount >= AccuracyEngine.minSamples }
                .map(\.modelID)
        )
        let filteredSeries = raw.series.filter { rankedIDs.contains($0.modelID) }
        accuracyTrend = AccuracyTrend(days: raw.days, series: filteredSeries)
    }

    // MARK: - Rebuild Derived Comparison

    func rebuild() {
        guard let city else { return }
        let active = enabledModels.compactMap { forecasts[$0.id] }
        guard !active.isEmpty else {
            comparison = nil
            fullComparison = nil
            summary = nil
            days = []
            tomorrowDelta = nil
            rainTimeline = nil
            rainNowcast = nil
            outdoorWindow = nil
            biggestSplit = nil
            return
        }

        let now = Date()
        let grid = TimeGrid.starting(
            at: now,
            daysAfterToday: DailyOutlook.daysAfterToday,
            timeZone: city.timeZone
        )
        let weights: [String: Double] = weightConsensusByAccuracy
            ? AccuracyEngine.modelWeights(from: accuracy, metric: .overall)
            : [:]
        let isWeighted = weightConsensusByAccuracy && !weights.isEmpty
        let daylightFlags = grid.indices.map { idx in
            Solar.isDaylight(
                at: grid.time(at: idx).addingTimeInterval(secondsPerHour / 2),
                latitude: city.latitude,
                longitude: city.longitude
            )
        }

        let full = Comparison(
            forecasts: active,
            grid: grid,
            modelWeights: isWeighted ? weights : [:],
            daylight: daylightFlags
        )
        let horizon = full.slice(0..<min(Self.horizonHours, full.grid.size))

        fullComparison = full
        comparison = horizon
        fullDaylight = daylightFlags
        daylight = Array(daylightFlags.prefix(horizon.grid.size))

        let isDay = Solar.isDaylight(at: now, latitude: city.latitude, longitude: city.longitude)
        summary = ConsensusSummary(comparison: horizon, isDaylight: isDay)
        days = DailyOutlook.days(in: full, timeZone: city.timeZone, now: now)
        tomorrowDelta = TomorrowDelta(comparison: full, timeZone: city.timeZone)
        rainTimeline = RainTimeline(comparison: horizon)
        rainNowcast = ConsensusEngine.rainApproachingNowcast(in: horizon, now: now)
        outdoorWindow = ConsensusEngine.bestOutdoorWindow(
            in: horizon,
            preset: outdoorPreset,
            customThresholds: customOutdoorThresholds,
            isDaylight: { date in
                Solar.isDaylight(at: date.addingTimeInterval(secondsPerHour / 2), latitude: city.latitude, longitude: city.longitude)
            }
        )
        biggestSplit = ConsensusEngine.biggestSplit(in: horizon, metric: metric)
        solar = Solar.day(at: now, latitude: city.latitude, longitude: city.longitude, timeZone: city.timeZone)
        moon = Solar.moonPhase(at: now)
        pressureTrend = ConsensusEngine.pressureTrend(in: horizon, at: 0)
        pressureHistory48h = ConsensusEngine.pressureHistory48h(in: horizon)
        refreshSevereAdvisories()

        if let summary {
            cityGlances[city.id] = CityGlance(
                temperature: summary.temperature,
                confidence: summary.confidence,
                rainOutlook: summary.rainOutlook,
                rainStart: summary.rainStart,
                symbolName: summary.symbolName,
                fetchedAt: active.map(\.fetchedAt).max() ?? now
            )
        }
        updateRadarCityPins()
    }

    private func refreshSevereAdvisories() {
        guard let comparison else {
            advisories = officialWarnings
            return
        }
        advisories = SevereWeatherEngine.evaluate(
            comparison: comparison,
            officialWarnings: officialWarnings,
            formatter: formatter,
            timeZone: timeZone,
            uses24Hours: clockFormat.resolved24Hours()
        )
    }

    func refreshCityGlances() {
        guard !isDemoMode else {
            updateRadarCityPins()
            return
        }
        let saved = cities
        let disabled = disabledModelIDs
        cityGlancesTask?.cancel()
        cityGlancesTask = Task { [weak self] in
            guard let self else { return }
            let now = Date()
            var loadedGlances: [Int: CityGlance] = [:]
            for savedCity in saved {
                guard !Task.isCancelled else { return }
                let inSpain = AEMET.isInSpain(city: savedCity)
                var loaded: [ModelForecast] = []
                for model in WeatherModel.catalog where !disabled.contains(model.id) && (model.source != .aemet || inSpain) {
                    let key = ForecastCache.key(modelID: model.id, latitude: savedCity.latitude, longitude: savedCity.longitude)
                    if let cached = await self.cache.forecast(for: key, maxAge: ForecastCache.offlineReadableFor) {
                        loaded.append(cached)
                    }
                }
                if let glance = CityGlance.compute(
                    for: savedCity,
                    forecasts: loaded,
                    now: now
                ) {
                    loadedGlances[savedCity.id] = glance
                }
            }
            guard !Task.isCancelled else { return }
            var merged = self.cityGlances
            for (cityID, glance) in loadedGlances {
                if let existing = merged[cityID], existing.fetchedAt > glance.fetchedAt {
                    continue
                }
                merged[cityID] = glance
            }
            self.cityGlances = merged
            self.updateRadarCityPins()
        }
    }

    private func updateRadarCityPins() {
        radar.cityPins = cities.compactMap { savedCity in
            guard let glance = cityGlances[savedCity.id],
                  let temp = glance.temperature?.median else { return nil }
            return IOSRadarCityPin(
                id: savedCity.id,
                name: savedCity.name,
                latitude: savedCity.latitude,
                longitude: savedCity.longitude,
                temperatureText: formatter.temperature(temp),
                isSelected: savedCity.id == city?.id
            )
        }
    }

    // MARK: - Sync Hooks

    func updateAEMETKey(_ key: String?) {
        let trimmed = key?.trimmingCharacters(in: .whitespacesAndNewlines)
        let normalized = (trimmed?.isEmpty == false) ? trimmed : nil
        guard normalized != aemetAPIKey else { return }
        // At launch the key only becomes known: what it brought before is still good.
        let isReplaced = aemetAPIKey != nil
        aemetAPIKey = normalized
        guard hasStarted, !isDemoMode else { return }
        guard let city, AEMET.isInSpain(city: city) else {
            if isReplaced { Task { [forecastService] in await forecastService.purgeAEMETCache() } }
            return
        }
        if let key = normalized {
            if comparison != nil {
                refreshAEMETOnly(for: city, apiKey: key, force: isReplaced, purgesCache: isReplaced)
            } else if isReplaced {
                Task { [weak self] in
                    await self?.forecastService.purgeAEMETCache()
                    guard let self, self.aemetAPIKey == key else { return }
                    self.refresh(force: true)
                }
            } else {
                refresh(force: false)
            }
        } else {
            aemetTask?.cancel()
            aemetTask = nil
            forecasts[WeatherModel.aemet.id] = nil
            statuses[WeatherModel.aemet.id] = .needsKey
            Task { [forecastService] in await forecastService.purgeAEMETCache() }
            rebuild()
        }
    }

    private func refreshAEMETOnly(for targetCity: City, apiKey: String, force: Bool, purgesCache: Bool) {
        aemetTask?.cancel()
        statuses[WeatherModel.aemet.id] = .loading
        aemetTask = Task { [weak self] in
            guard let self else { return }
            if purgesCache { await self.forecastService.purgeAEMETCache() }
            guard !Task.isCancelled else { return }
            guard let outcome = await self.forecastService.fetchAEMET(for: targetCity, apiKey: apiKey, force: force) else {
                return
            }
            guard !Task.isCancelled, self.city?.id == targetCity.id, self.aemetAPIKey == apiKey else { return }
            if self.apply(outcome, to: .aemet) { self.rebuild() }
            self.updateAccuracy(for: targetCity)
            self.refreshCityGlances()
        }
    }

    func applySyncedSettings(_ settings: SyncLocalSettings) {
        var citiesChanged = false
        var replacementCity: City?
        isBatchUpdating = true
        let newCities = Array(City.deduplicatedSavedCities(settings.cities).prefix(SyncBundle.maxCities))
        if !newCities.isEmpty, newCities != cities {
            cities = newCities
            preferences.cities = newCities
            citiesChanged = true
            let validIDs = Set(newCities.map(\.id))
            cityGlances = cityGlances.filter { validIDs.contains($0.key) || $0.key == city?.id }
            if let current = city {
                if !current.isCurrentLocation && !newCities.contains(where: { $0.matchesSavedCity(current) }) {
                    replacementCity = newCities.first
                }
            } else {
                replacementCity = newCities.first
            }
        }
        let cleanDisabled = WeatherModel.sanitizedDisabledModelIDs(settings.disabledModelIDs)
        if cleanDisabled != disabledModelIDs {
            disabledModelIDs = cleanDisabled
            preferences.disabledModelIDs = cleanDisabled
        }
        if settings.temperatureUnit != temperatureUnit { temperatureUnit = settings.temperatureUnit }
        if settings.windUnit != windUnit { windUnit = settings.windUnit }
        if let precip = settings.precipitationUnit, precip != precipitationUnit { precipitationUnit = precip }
        if let press = settings.pressureUnit, press != pressureUnit { pressureUnit = press }
        if let clock = settings.clockFormat, clock != clockFormat { clockFormat = clock }
        if let alerts = settings.alertSettings, alerts != alertSettings { alertSettings = alerts }
        if let weight = settings.weightConsensusByAccuracy, weight != weightConsensusByAccuracy {
            weightConsensusByAccuracy = weight
        }
        if let showAQ = settings.showAirQuality, showAQ != showAirQuality { showAirQuality = showAQ }
        if let scale = settings.aqiScale, scale != aqiScale { aqiScale = scale }
        if let preset = settings.outdoorPreset, preset != outdoorPreset { outdoorPreset = preset }
        if let custom = settings.customOutdoorThresholds, custom != customOutdoorThresholds {
            customOutdoorThresholds = custom
        }
        if let pins = settings.radarCityPins, pins != radarCityPins { radarCityPins = pins }
        isBatchUpdating = false
        if let replacementCity {
            select(replacementCity)
        } else {
            rebuild()
        }
        if citiesChanged {
            refreshCityGlances()
        }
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
        guard !isDemoMode else { return nil }
        return await accuracyTracker.exportSyncAccuracy(for: accuracyTrackedCities, now: now)
    }

    /// Merges peer accuracy histories via idempotent CRDT union (`AccuracyEngine.merge(local:remote:now:)`),
    /// immediately refreshing the active city's `accuracy` report, trend, and accuracy-weighted consensus.
    @discardableResult
    func mergeSyncAccuracy(_ remote: SyncAccuracy, peerName: String?, now: Date = Date()) async -> Bool {
        guard !isDemoMode else { return false }
        let tracked = accuracyTrackedCities
        let outcome = await accuracyTracker.mergeSyncAccuracy(remote, for: tracked, now: now)
        if outcome.matchedCount > 0 {
            accuracyMeshLastSyncedAt = now
            if let peerName, !peerName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                accuracyMeshPeerName = peerName
            }
            accuracyMeshCityCount = outcome.matchedCount
        }
        if let activeCity = city {
            let activeKey = AccuracyStore.canonicalCoordKey(latitude: activeCity.latitude, longitude: activeCity.longitude)
            if outcome.changedCoordKeys.contains(activeKey) || accuracy.models.isEmpty {
                let freshReport = await accuracyTracker.report(
                    latitude: activeCity.latitude,
                    longitude: activeCity.longitude,
                    now: now
                )
                let freshHistory = await accuracyTracker.history(
                    latitude: activeCity.latitude,
                    longitude: activeCity.longitude
                )
                if self.city?.id == activeCity.id {
                    accuracy = freshReport
                    hasCityAccuracy = true
                    currentHistory = freshHistory
                    refreshAccuracyTrend()
                    if weightConsensusByAccuracy {
                        rebuild()
                    }
                }
            }
        }
        return !outcome.changedCoordKeys.isEmpty
    }

    private func loadCachedAccuracy(for targetCity: City) {
        accuracyTask?.cancel()
        accuracyTask = Task { [weak self] in
            guard let self else { return }
            let report = await self.accuracyTracker.report(
                latitude: targetCity.latitude,
                longitude: targetCity.longitude
            )
            let history = await self.accuracyTracker.history(
                latitude: targetCity.latitude,
                longitude: targetCity.longitude
            )
            guard !Task.isCancelled, self.city?.id == targetCity.id else { return }
            self.accuracy = report
            self.hasCityAccuracy = true
            self.currentHistory = history
            self.refreshAccuracyTrend()
            if self.weightConsensusByAccuracy, !self.forecasts.isEmpty {
                self.rebuild()
            }
        }
    }

    /// Builds a pure-Core, secret-free snapshot for the read-only Home Assistant HTTP JSON API (port 47836).
    func homeAssistantSnapshot(
        deviceName: String,
        peerCount: Int,
        meshActive: Bool,
        now: Date = Date()
    ) async -> HomeAssistantSnapshot {
        let tracked = accuracyTrackedCities
        let accuracyEntries: [HomeAssistantSnapshot.CityAccuracyEntry]
        if isDemoMode {
            accuracyEntries = tracked.map { trackedCity in
                let coordKey = AccuracyStore.canonicalCoordKey(latitude: trackedCity.latitude, longitude: trackedCity.longitude)
                return HomeAssistantSnapshot.CityAccuracyEntry(
                    city: trackedCity,
                    coordKey: coordKey,
                    report: trackedCity.id == city?.id ? accuracy : AccuracyReport()
                )
            }
        } else {
            let rawReports = await accuracyTracker.reports(for: tracked, now: now)
            accuracyEntries = rawReports.map {
                HomeAssistantSnapshot.CityAccuracyEntry(city: $0.city, coordKey: $0.coordKey, report: $0.report)
            }
        }
        let appVersion = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String)
            ?? HomeAssistantAPI.fallbackVersion
        return HomeAssistantSnapshot(
            appVersion: appVersion,
            deviceName: deviceName,
            platform: "ios",
            peerCount: peerCount,
            accuracyMeshActive: meshActive,
            accuracyWeighted: weightConsensusByAccuracy,
            activeCity: city,
            cities: tracked,
            comparison: comparison,
            extendedComparison: fullComparison,
            days: days,
            daylight: daylight,
            rainNowcast: rainNowcast,
            outdoorWindow: outdoorWindow,
            outdoorPreset: outdoorPreset,
            airQuality: showAirQuality ? airQuality : nil,
            pressureHistory48h: pressureHistory48h,
            advisories: advisories,
            activeAccuracy: accuracy,
            cityAccuracies: accuracyEntries,
            cityGlances: cityGlances,
            lastUpdated: lastUpdated,
            now: now
        )
    }

    // MARK: - Export

    func exportAccuracy(format: AccuracyExportFormat) -> (filename: String, url: URL)? {
        let content: String
        switch format {
        case .csv:
            content = AccuracyExporter.exportCSV(
                city: city,
                report: accuracy,
                history: currentHistory,
                formatter: formatter
            )
        case .json:
            content = AccuracyExporter.exportJSON(
                city: city,
                report: accuracy,
                history: currentHistory,
                selectedMetric: accuracyMetric,
                formatter: formatter
            )
        }
        let filename = AccuracyExporter.suggestedFilename(cityName: city?.name ?? "city", format: format)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(filename)
        do {
            try Data(content.utf8).write(to: url, options: .atomic)
            return (filename, url)
        } catch {
            return nil
        }
    }

    /// Builds a platform-agnostic `ShareCardSnapshot` for the active city, metric, and selected day.
    func buildShareCardSnapshot() -> ShareCardSnapshot? {
        guard let city, let active = activeChartComparison else { return nil }
        let selectedDay: DailyOutlook? = selectedDayIndex.flatMap { idx in
            days.indices.contains(idx) ? days[idx] : nil
        }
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

    /// Demo-only stress-test `ShareCardSnapshot` exercising long multi-word Spanish city name,
    /// negative-to-positive double-digit temperatures (`−14.2°` to `+14°`), all 7 models,
    /// rain callout, and wide model-split footer through the real `ShareCardSnapshot.build(...)` pipeline.
    func buildStressShareCardSnapshot() -> ShareCardSnapshot {
        let now = Date()
        let stressCity = City(
            id: 3110044,
            name: "San Sebastián de los Reyes",
            region: "Madrid",
            country: "Spain",
            countryCode: "ES",
            latitude: 40.5556,
            longitude: -3.6273,
            timeZoneID: "Europe/Madrid"
        )
        let tz = stressCity.timeZone
        let grid = TimeGrid.starting(at: now, hours: Self.horizonHours)
        let baseStart = grid.start

        // Deterministic 7-model winter-thaw stress scenario:
        // Hour 0 sits around −12°C (models spanning −14.2°C to −9.4°C),
        // warming smoothly across 48h to +14°C with rain across 6/7 models and a ~5.8°C split.
        let specs: [(model: WeatherModel, startOffset: Double, rampBias: Double, phase: Double, rainScale: Double)] = [
            (.ecmwf, -0.1, 0.2, 0.0, 1.0),
            (.gfs, 2.5, 2.4, 0.25, 1.35),
            (.icon, -2.3, -1.6, -0.2, 0.9),
            (.meteoFrance, -0.9, -0.5, 0.12, 1.15),
            (.metNorway, 0.8, 0.9, -0.1, 0.85),
            (.gem, -1.6, -2.6, 0.35, 0.0),
            (.aemet, 0.4, 0.6, -0.05, 1.1),
        ]

        var stressForecasts: [ModelForecast] = []
        for spec in specs {
            var pts: [ForecastPoint] = []
            pts.reserveCapacity(Self.horizonHours)
            for h in 0..<Self.horizonHours {
                let t = baseStart.addingTimeInterval(Double(h) * secondsPerHour)
                let progress = Double(h) / Double(max(Self.horizonHours - 1, 1))
                // Smooth climb from -11.9°C at h=0 up to +13.6°C around h=38..44 with realistic diurnal wave
                let baseCurve = -11.9 + 22.8 * progress + sin((Double(h) - 6.0) / 24.0 * 2.0 * .pi + spec.phase) * 3.1
                let divergenceWeight = exp(-pow((Double(h) - 22.0) / 10.0, 2.0))
                let temp = baseCurve + spec.startOffset * (1.0 - progress * 0.45) + spec.rampBias * divergenceWeight * 1.45
                let wind = max(1.5, 5.4 + sin(Double(h) / 12.0 + spec.phase) * 2.5)
                let gust = wind * 1.55 + 1.8
                let precip: Double = (h >= 4 && h <= 9 && spec.rainScale > 0)
                    ? max(0, (1.0 - abs(Double(h - 6)) * 0.24) * 2.4 * spec.rainScale)
                    : 0.0
                let clouds: Double = precip > 0.1 ? 88.0 : 42.0
                let code: Int = precip >= 1.5 ? 63 : (precip >= 0.2 ? 71 : 2)
                pts.append(ForecastPoint(
                    time: t,
                    temperature: temp,
                    apparentTemperature: temp - 2.2,
                    dewPoint: temp - 3.5,
                    humidity: precip > 0.1 ? 86.0 : 62.0,
                    surfacePressure: 1011.0,
                    uvIndex: 2.0,
                    windSpeed: wind,
                    windGusts: gust,
                    windDirection: 280.0,
                    precipitation: precip,
                    precipitationProbability: precip > 0.1 ? 80.0 : 15.0,
                    cloudCover: clouds,
                    weatherCode: code
                ))
            }
            stressForecasts.append(ModelForecast(modelID: spec.model.id, fetchedAt: now, points: pts))
        }

        let stressComparison = Comparison(forecasts: stressForecasts, grid: grid)
        let stressSummary = ConsensusSummary(comparison: stressComparison, isDaylight: true)
        let stressSplit = ConsensusEngine.biggestSplit(in: stressComparison, metric: .temperature)
        let stressFormatter = demoImperial
            ? formatter
            : UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
        let stressLabels = TimeLabels(timeZone: tz, clockFormat: demoImperial ? .h12 : .h24)

        return ShareCardSnapshot.build(
            city: stressCity,
            comparison: stressComparison,
            summary: stressSummary,
            metric: .temperature,
            formatter: stressFormatter,
            timeLabels: stressLabels,
            selectedDayTitle: nil,
            biggestSplit: stressSplit,
            updatedAt: now
        )
    }

    func shareSummaryText() -> String {
        guard let city, let summary, let temp = summary.temperature else {
            return "Skysplit Multi-Model Weather"
        }
        var lines = [
            "\(city.name) — \(formatter.temperature(temp.median)) (\(formatter.rangeText(min: temp.min, max: temp.max, metric: .temperature)))",
            "Agreement: \(summary.confidence?.label ?? "—") · \(temp.count) models",
        ]
        if let window = outdoorWindow {
            lines.append("\(window.preset.windowTitle): \(timeLabels.range(from: window.start, to: window.end))")
        }
        if let split = biggestSplit, let highModel = WeatherModel.named(split.highestModelID), let lowModel = WeatherModel.named(split.lowestModelID) {
            lines.append("Biggest split at \(timeLabels.dayTime(split.time)): \(highModel.shortName) vs \(lowModel.shortName) (\(formatter.delta(split.spread, metric: split.metric)))")
        }
        lines.append("Shared from Skysplit for iOS")
        return lines.joined(separator: "\n")
    }

    // MARK: - Network Monitor

    private func startNetworkMonitor() {
        networkMonitor?.pathUpdateHandler = nil
        networkMonitor?.cancel()
        networkRecovery.reset()
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            let isSatisfied = path.status == .satisfied
            Task { @MainActor [weak self] in
                self?.handleNetworkPathUpdate(isSatisfied: isSatisfied)
            }
        }
        monitor.start(queue: networkQueue)
        networkMonitor = monitor
    }

    func handleNetworkPathUpdate(isSatisfied: Bool) {
        let offline = !isSatisfied
        if isOffline != offline {
            isOffline = offline
            // Coming back online, the age stays until newer forecasts arrive.
            dropPassedTime()
            showsAge = true
        }
        switch networkRecovery.handlePathChange(isSatisfied: isSatisfied) {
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
                guard !self.isInBackground, self.city != nil else { return }
                let hasFailedEnabled = self.enabledModels.contains { model in
                    if case .failed = self.statuses[model.id] { return true }
                    return false
                }
                self.dropPassedTime()
                let needsRecovery = self.comparison == nil
                    || self.isWaitingForModels
                    || self.hasStaleData
                    || hasFailedEnabled
                    || self.failure != nil
                    || (self.showAirQuality && self.airQuality == nil)
                if self.networkRecovery.consumeScheduledRecovery(
                    needsRecovery: needsRecovery,
                    isAlreadyRefreshing: self.isRefreshing
                ) {
                    self.refresh(force: false)
                }
            }
        }
    }

    // MARK: - Deterministic Demo Seeder (-demo / SKYSPLIT_DEMO=1)

    static let demoStressCity = City(
        id: 3110044,
        name: "San Sebastián de los Reyes",
        region: "Madrid",
        country: "Spain",
        countryCode: "ES",
        latitude: 40.5556,
        longitude: -3.6273,
        timeZoneID: "Europe/Madrid"
    )

    static let demoCities: [City] = [
        City(id: 3117735, name: "Madrid", region: "Madrid", country: "Spain", countryCode: "ES", latitude: 40.4165, longitude: -3.7026, timeZoneID: "Europe/Madrid"),
        City(id: 5391959, name: "San Francisco", region: "California", country: "United States", countryCode: "US", latitude: 37.7749, longitude: -122.4194, timeZoneID: "America/Los_Angeles"),
        City(id: 1850147, name: "Tokyo", region: "Tokyo", country: "Japan", countryCode: "JP", latitude: 35.6895, longitude: 139.6917, timeZoneID: "Asia/Tokyo"),
        City(id: 3143244, name: "Oslo", region: "Oslo", country: "Norway", countryCode: "NO", latitude: 59.9139, longitude: 10.7522, timeZoneID: "Europe/Oslo"),
        City(id: 2657896, name: "Zurich", region: "Zurich", country: "Switzerland", countryCode: "CH", latitude: 47.3769, longitude: 8.5417, timeZoneID: "Europe/Zurich"),
    ]

    private func loadDemoData() {
        let initialCity: City
        if demoStressHero {
            cities = [Self.demoStressCity] + Self.demoCities
            initialCity = Self.demoStressCity
        } else {
            cities = Self.demoCities
            initialCity = Self.demoCities[0]
        }
        city = initialCity
        aemetAPIKey = demoNoAEMETKey ? nil : "demo-aemet-key"

        let now = Date()
        if demoImperial {
            cityGlances = [
                3110044: CityGlance(temperature: Envelope(median: -27.8, min: -29.4, max: -26.1, count: 7), confidence: .low, rainOutlook: RainAgreement(rainyModels: 6, totalModels: 7), rainStart: now.addingTimeInterval(3600), symbolName: "cloud.snow.fill", fetchedAt: now),
                3117735: CityGlance(temperature: Envelope(median: 40.0, min: 38.3, max: 41.7, count: 7), confidence: .medium, rainOutlook: RainAgreement(rainyModels: 7, totalModels: 7), rainStart: now.addingTimeInterval(2 * 3600), symbolName: "cloud.sun.fill", fetchedAt: now),
                5391959: CityGlance(temperature: Envelope(median: 15.6, min: 14.2, max: 17.5, count: 6), confidence: .medium, rainOutlook: RainAgreement(rainyModels: 1, totalModels: 6), rainStart: nil, symbolName: "cloud.sun.fill", fetchedAt: now),
                1850147: CityGlance(temperature: Envelope(median: 36.1, min: 35.0, max: 37.2, count: 6), confidence: .high, rainOutlook: RainAgreement(rainyModels: 0, totalModels: 6), rainStart: nil, symbolName: "sun.max.fill", fetchedAt: now),
                3143244: CityGlance(temperature: Envelope(median: -27.8, min: -29.4, max: -25.6, count: 6), confidence: .low, rainOutlook: RainAgreement(rainyModels: 4, totalModels: 6), rainStart: now.addingTimeInterval(2 * 3600), symbolName: "cloud.snow.fill", fetchedAt: now),
                2657896: CityGlance(temperature: Envelope(median: -12.2, min: -13.9, max: -10.5, count: 6), confidence: .high, rainOutlook: RainAgreement(rainyModels: 2, totalModels: 6), rainStart: now.addingTimeInterval(8 * 3600), symbolName: "cloud.sun.fill", fetchedAt: now),
            ]
        } else {
            cityGlances = [
                3110044: CityGlance(temperature: Envelope(median: -11.9, min: -14.2, max: -9.2, count: 7), confidence: .low, rainOutlook: RainAgreement(rainyModels: 6, totalModels: 7), rainStart: now.addingTimeInterval(3600), symbolName: "cloud.snow.fill", fetchedAt: now),
                3117735: CityGlance(temperature: Envelope(median: 19.2, min: 17.8, max: 20.6, count: 7), confidence: .high, rainOutlook: RainAgreement(rainyModels: 5, totalModels: 7), rainStart: now.addingTimeInterval(5 * 3600), symbolName: "cloud.sun.fill", fetchedAt: now),
                5391959: CityGlance(temperature: Envelope(median: 15.6, min: 14.2, max: 17.5, count: 6), confidence: .medium, rainOutlook: RainAgreement(rainyModels: 1, totalModels: 6), rainStart: nil, symbolName: "cloud.sun.fill", fetchedAt: now),
                1850147: CityGlance(temperature: Envelope(median: 22.4, min: 21.6, max: 23.1, count: 6), confidence: .high, rainOutlook: RainAgreement(rainyModels: 0, totalModels: 6), rainStart: nil, symbolName: "sun.max.fill", fetchedAt: now),
                3143244: CityGlance(temperature: Envelope(median: 8.1, min: 5.4, max: 10.2, count: 6), confidence: .low, rainOutlook: RainAgreement(rainyModels: 4, totalModels: 6), rainStart: now.addingTimeInterval(2 * 3600), symbolName: "cloud.rain.fill", fetchedAt: now),
                2657896: CityGlance(temperature: Envelope(median: 13.8, min: 12.6, max: 15.1, count: 6), confidence: .high, rainOutlook: RainAgreement(rainyModels: 2, totalModels: 6), rainStart: now.addingTimeInterval(8 * 3600), symbolName: "cloud.sun.fill", fetchedAt: now),
            ]
        }

        seedDemoWeather(for: initialCity)
        if tab == .radar {
            radar.activate(for: initialCity, isDemo: true, demoOffline: isDemoOffline)
        }
    }

    private func seedDemoWeather(for targetCity: City) {
        let now = Date()
        if isDemoOffline {
            forecasts = [:]
            statuses = Dictionary(
                uniqueKeysWithValues: applicableModels.map { ($0.id, ModelStatus.failed(.offline)) }
            )
            comparison = nil
            fullComparison = nil
            fullDaylight = []
            daylight = []
            summary = nil
            days = []
            tomorrowDelta = nil
            rainTimeline = nil
            rainNowcast = nil
            outdoorWindow = nil
            biggestSplit = nil
            airQuality = nil
            officialWarnings = []
            advisories = []
            isRefreshing = false
            isOffline = true
            failure = .offline
            seedDemoAccuracy(now: now)
            updateRadarCityPins()
            return
        }

        let isStressScenario = demoStressHero && targetCity.id == Self.demoStressCity.id
        let isImperialStress = demoImperial && !isStressScenario
        let baseStart = TimeGrid.starting(at: now, hours: 168).start

        let baseTemp: Double
        switch targetCity.id {
        case 3110044: baseTemp = -11.8
        case 5391959: baseTemp = 15.5
        case 1850147: baseTemp = 22.0
        case 3143244: baseTemp = 8.0
        case 2657896: baseTemp = 13.5
        default: baseTemp = 19.0
        }

        let modelSpecs: [(model: WeatherModel, tempBias: Double, phaseShift: Double, windBias: Double, rainFactor: Double, rainShift: Int)] = isStressScenario
            ? [
                (.ecmwf, -0.1, 0.0, 0.0, 1.0, 0),
                (.gfs, 2.7, 0.35, 1.4, 1.35, 0),
                (.icon, -2.3, -0.25, -0.4, 0.95, 0),
                (.meteoFrance, -0.8, 0.15, 0.3, 1.15, 0),
                (.metNorway, 0.9, -0.1, 0.5, 0.85, 0),
                (.gem, -1.6, 0.4, 1.0, 0.0, 1),
                (.aemet, 0.4, -0.05, -0.2, 1.1, 0),
            ]
            : (isImperialStress
                ? [
                    (.ecmwf, 0.0, 0.0, 0.0, 1.0, 0),
                    (.gfs, 1.7, 0.28, 1.8, 1.08, 0),
                    (.icon, -1.7, -0.22, -1.3, 0.91, -1),
                    (.meteoFrance, 0.6, 0.14, 0.6, 1.01, 0),
                    (.metNorway, -0.6, -0.08, -0.7, 0.92, 0),
                    (.gem, -1.1, 0.34, 1.1, 0.81, -1),
                    (.aemet, 0.2, -0.04, 0.2, 1.0, 0),
                ]
                : [
                    (.ecmwf, 0.2, 0.0, 0.0, 1.0, 0),
                    (.gfs, 1.3, 0.35, 1.2, 1.35, 1),
                    (.icon, -0.6, -0.25, -0.4, 0.85, 0),
                    (.meteoFrance, 0.5, 0.15, 0.3, 1.1, -1),
                    (.metNorway, -0.3, -0.1, 0.5, 0.9, 0),
                    (.gem, -1.1, 0.45, 0.9, 0.65, 2),
                    (.aemet, 0.1, -0.05, -0.2, 1.05, 0),
                ])

        var seededForecasts: [String: ModelForecast] = [:]
        var seededStatuses: [String: ModelStatus] = [:]
        let isStale = demoStale || demoRefreshFailed
        let fetchedAt = isStale ? now.addingTimeInterval(-3 * secondsPerHour) : now

        for spec in modelSpecs {
            if spec.model.source == .aemet {
                if !AEMET.isInSpain(city: targetCity) { continue }
                if !hasAEMETAPIKey {
                    seededStatuses[spec.model.id] = .needsKey
                    continue
                }
            }
            var points: [ForecastPoint] = []
            points.reserveCapacity(168)
            for h in 0..<168 {
                let t = baseStart.addingTimeInterval(Double(h) * secondsPerHour)
                let dayWave = sin(Double(h - 3) / 24.0 * 2.0 * .pi + spec.phaseShift)
                let synoptic = cos(Double(h) / 56.0 * .pi) * 2.2
                let temp: Double
                let wind: Double
                let precip: Double
                if isImperialStress {
                    // Extreme Imperial visual stress sweep:
                    // Starts at 104°F (40.0°C) at h=0, plunges to −18°F (−27.8°C) around h=12..14,
                    // then swings across wide Imperial extremes across all 7 days (−18°..104°).
                    let swing = cos(Double(h) / 12.0 * .pi) // +1 at h=0, -1 at h=12, +1 at h=24
                    let dayDecay = h >= 24 ? Double(min(h / 24, 6)) * 1.1 : 0.0
                    let baseCurve = 6.1 + 33.9 * swing - dayDecay
                    let divergence = (h >= 12 && h <= 30) ? (spec.tempBias * 1.4) : spec.tempBias
                    temp = baseCurve + divergence

                    // 42 mph (18.78 m/s) at h=0 with realistic gusty profile across 48h
                    wind = max(4.5, 18.78 * (0.72 + 0.28 * cos(Double(h) / 9.0 * .pi + spec.phaseShift * 0.4)) + spec.windBias)

                    // 0.85 in (21.6 mm) peak storm pulse at h=2 & 24h median total = 0.85 in
                    if h == 2 {
                        precip = 21.6 * spec.rainFactor
                    } else if h == 1 && (spec.model == .icon || spec.model == .gem) {
                        precip = spec.model == .icon ? 2.0 : 1.5
                    } else if h == 3 && (spec.model == .gfs || spec.model == .meteoFrance || spec.model == .metNorway) {
                        precip = spec.model == .gfs ? 4.6 : (spec.model == .meteoFrance ? 2.5 : 1.8)
                    } else if h == 28 {
                        precip = 14.2 * spec.rainFactor
                    } else {
                        precip = 0
                    }
                } else if isStressScenario {
                    // Cold front starts at −14.2° to −9.2° at h=0, warming steadily across zero to +8° over 48h
                    // so negative-only ranges ("−14° to −9°") and zero-crossing ranges ("−4° to 6°") both appear.
                    let thawProgress = min(Double(h) / 48.0, 1.0)
                    let baseCurve = -11.9 + 17.5 * thawProgress + sin(Double(h) / 24.0 * 2.0 * .pi + spec.phaseShift) * 2.8
                    let spreadBoost = (h >= 14 && h <= 30) ? 1.25 : 1.0
                    temp = baseCurve + spec.tempBias * spreadBoost
                    wind = (h >= 12 && h <= 20)
                        ? max(1.8, 3.2 + spec.windBias * 0.5)
                        : max(2.4, 7.6 + sin(Double(h) / 10.0 + spec.phaseShift) * 2.8 + spec.windBias)
                    // Imminent rain/sleet approaching at h=1..4 across 6/7 models (triggers Rain Approaching nowcast!)
                    let approaching = (h >= 1 && h <= 4 && spec.rainFactor > 0)
                    let secondPulse = (h >= 24 && h <= 28 && spec.rainFactor > 0)
                    if approaching {
                        let peak = 1.0 - abs(Double(h - 2)) * 0.25
                        precip = max(0, peak * 2.4 * spec.rainFactor)
                    } else if secondPulse {
                        let peak = 1.0 - abs(Double(h - 26)) * 0.25
                        precip = max(0, peak * 1.9 * spec.rainFactor)
                    } else {
                        precip = 0
                    }
                } else {
                    let divergence = (h >= 12 && h <= 36) ? (spec.tempBias * 1.45) : spec.tempBias
                    temp = baseTemp + dayWave * 5.2 + synoptic + divergence
                    wind = max(1.2, 4.1 + sin(Double(h) / 14.0 + spec.phaseShift) * 2.4 + spec.windBias)

                    // Afternoon passing shower around hours 5–9 and a second pulse around hours 28–33.
                    let shower1 = (h >= 5 + spec.rainShift && h <= 8 + spec.rainShift)
                    let shower2 = (h >= 28 + spec.rainShift && h <= 32 + spec.rainShift)
                    if shower1 {
                        let peak = 1.0 - abs(Double(h - (6 + spec.rainShift))) * 0.28
                        precip = max(0, peak * 2.6 * spec.rainFactor)
                    } else if shower2 {
                        let peak = 1.0 - abs(Double(h - (30 + spec.rainShift))) * 0.25
                        precip = max(0, peak * 1.8 * spec.rainFactor)
                    } else {
                        precip = 0
                    }
                }
                let gust = isImperialStress ? (wind * 1.42 + 0.2) : (wind * 1.55 + 1.4)
                let baseCloud: Double = precip > 0.1 ? 84.0 : 34.0
                let clouds = min(100.0, max(8.0, baseCloud + cos(Double(h) / 9.0 + spec.phaseShift) * 22.0))
                let pressure = isImperialStress
                    ? (1013.25 - Double(min(h, 24)) * 0.42 + sin(Double(h) / 12.0) * 1.6 + spec.tempBias * 0.3)
                    : (1018.5 - Double(min(h, 24)) * 0.26 + sin(Double(h) / 18.0) * 1.8 + spec.tempBias * 0.4)
                let rainHum: Double = precip > 0.1 ? 26.0 : 0.0
                let humidity = min(96.0, max(28.0, 56.0 + rainHum - dayWave * 14.0))
                let dewPoint = temp - ((100.0 - humidity) / 5.0)
                let uv = max(0.0, dayWave * 6.8 * (1.0 - clouds / 150.0))
                let code: Int = {
                    if isStressScenario && precip >= 0.2 && h <= 3 { return 66 } // freezing rain
                    return precip >= 1.5 ? 63 : (precip >= 0.2 ? 61 : (clouds > 70 ? 3 : (clouds > 35 ? 2 : 1)))
                }()
                let apparent = temp - (isStressScenario ? 3.2 : (wind > 5.0 ? 1.1 : 0.3))
                let windDir = ((isImperialStress ? 315.0 : 235.0) + Double(h) * 2.5).truncatingRemainder(dividingBy: 360.0)
                let precipProb: Double = precip > 0.1 ? min(95.0, 45.0 + precip * 18.0) : max(5.0, clouds * 0.15)

                let point = ForecastPoint(
                    time: t,
                    temperature: temp,
                    apparentTemperature: apparent,
                    dewPoint: dewPoint,
                    humidity: humidity,
                    surfacePressure: pressure,
                    uvIndex: uv,
                    windSpeed: wind,
                    windGusts: gust,
                    windDirection: windDir,
                    precipitation: precip,
                    precipitationProbability: precipProb,
                    cloudCover: clouds,
                    weatherCode: code
                )
                points.append(point)
            }
            let fc = ModelForecast(modelID: spec.model.id, fetchedAt: fetchedAt, points: points)
            seededForecasts[spec.model.id] = fc
            seededStatuses[spec.model.id] = .loaded(fetchedAt: fetchedAt, isStale: isStale)
        }

        if isStressScenario {
            officialWarnings = [
                WeatherAdvisory(
                    id: "demo:aemet:cold",
                    kind: .extremeCold,
                    severity: .severe,
                    title: "Extreme cold & black ice",
                    summary: "Temps \(formatter.rangeText(min: -14, max: -9, metric: .temperature)) overnight with wind chill near \(formatter.temperature(-15))",
                    description: "AEMET orange cold-wave warning for Comunidad de Madrid.",
                    source: "AEMET",
                    onset: now,
                    expires: now.addingTimeInterval(14 * secondsPerHour),
                    peakHourIndex: 0,
                    isOfficial: true
                ),
            ]
        } else {
            officialWarnings = []
        }

        forecasts = seededForecasts
        statuses = seededStatuses
        refreshFailed = demoRefreshFailed
        showsAge = isStale
        isOffline = demoStale
        isRefreshing = false
        failure = nil

        // Demo Air Quality (48h horizon so scrubbing across all 48h updates Air Quality continuously)
        var aqPoints: [AirQualityPoint] = []
        aqPoints.reserveCapacity(Self.horizonHours)
        for h in 0..<Self.horizonHours {
            let dh = Double(h)
            let eaqi = 26 + Int(sin(dh / 5.0) * 6.0)
            let usaqi = 38 + Int(sin(dh / 5.0) * 9.0)
            let pm25 = 6.4 + sin(dh / 6.0) * 1.4
            let pm10 = 14.2 + cos(dh / 6.0) * 2.5
            let o3 = 64.0 + sin(dh / 4.0) * 12.0
            aqPoints.append(AirQualityPoint(
                time: baseStart.addingTimeInterval(dh * secondsPerHour),
                europeanAQI: eaqi,
                usAQI: usaqi,
                pm25: pm25,
                pm10: pm10,
                ozone: o3,
                alderPollen: 4,
                birchPollen: 12,
                grassPollen: 28,
                mugwortPollen: 2,
                olivePollen: 18,
                ragweedPollen: 1
            ))
        }
        airQuality = AirQualityForecast(fetchedAt: now, points: aqPoints)

        // Demo 30-day accuracy (or warming/empty state when -demo-accuracy-empty is active)
        seedDemoAccuracy(now: now)

        rebuild()
        if let expandIdx = demoExpandDayIndex, days.indices.contains(expandIdx) {
            expandedDayIndex = expandIdx
        }
        if let scrubIdx = demoScrubHour, let comp = activeChartComparison {
            let maxIdx = max(min(comp.grid.size, comp.consensus.count) - 1, 0)
            scrubber.scrubbedHour = min(max(scrubIdx, 0), maxIdx)
        }
    }

    private func seedDemoAccuracy(now: Date) {
        let history = demoAccuracyEmpty
            ? Self.makeDemoWarmingAccuracyHistory(now: now)
            : Self.makeDemoAccuracyHistory(now: now, isImperial: demoImperial)
        currentHistory = history
        accuracy = AccuracyEngine.report(history, now: now)
        refreshAccuracyTrend()
    }

    private static func makeDemoWarmingAccuracyHistory(now: Date) -> AccuracyHistory {
        let today = AccuracyEngine.day(of: now)
        var history = AccuracyHistory()
        history.buckets.append(AccuracyBucket(
            modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 2,
            temperatureCount: 2, temperatureErrorSum: 1.4, windCount: 2, windErrorSum: 1.6, rainCount: 2, rainHits: 2
        ))
        history.buckets.append(AccuracyBucket(
            modelID: "icon_seamless", day: today, leadHours: 6, sampleCount: 2,
            temperatureCount: 2, temperatureErrorSum: 1.8, windCount: 2, windErrorSum: 1.8, rainCount: 2, rainHits: 2
        ))
        history.buckets.append(AccuracyBucket(
            modelID: "metno", day: today, leadHours: 6, sampleCount: 1,
            temperatureCount: 1, temperatureErrorSum: 0.9, windCount: 1, windErrorSum: 1.1, rainCount: 1, rainHits: 1
        ))
        return history
    }

    private static func makeDemoAccuracyHistory(now: Date, isImperial: Bool = false) -> AccuracyHistory {
        let models: [(id: String, temperature: Double, warm: Double, misses: Int, alarms: Int, wind: Double, windy: Double)] = isImperial
            ? [
                ("ecmwf_ifs025", 0.68, 0.2, 0, 1, 0.72, 0.2),
                ("icon_seamless", 0.92, -0.7, 1, 0, 1.02, 0.1),
                ("metno", 1.08, 0.0, 1, 1, 1.18, -0.2),
                ("meteofrance_seamless", 1.22, 0.2, 1, 1, 1.28, 0.3),
                ("gfs_seamless", 1.48, 0.9, 0, 3, 1.45, 1.3),
            ]
            : [
                ("ecmwf_ifs025", 0.55, 0.1, 0, 1, 0.65, 0.2),
                ("icon_seamless", 0.95, -0.7, 1, 0, 0.95, 0.1),
                ("metno", 1.05, 0.0, 1, 1, 1.1, -0.2),
                ("meteofrance_seamless", 1.15, 0.2, 1, 1, 1.05, 0.3),
                ("gfs_seamless", 1.35, 0.9, 0, 3, 1.6, 1.3),
            ]
        let today = AccuracyEngine.day(of: now)
        var history = AccuracyHistory()
        for (mIdx, model) in models.enumerated() {
            for day in 0..<21 {
                let progress = Double(20 - day) / 20.0
                let drift: Double
                switch mIdx {
                case 0: drift = -0.16 * progress + 0.05 * sin(Double(day) * 0.35)
                case 1: drift = 0.05 * sin(Double(day) * 0.42) - 0.04 * progress
                case 2: drift = -0.06 * progress + 0.07 * sin(Double(day) * 0.38)
                case 3: drift = 0.11 * cos(Double(day) * 0.32)
                default: drift = 0.18 * progress - 0.08 + 0.06 * sin(Double(day) * 0.45)
                }
                for (index, lead) in AccuracyEngine.leadHours.enumerated() {
                    let count = 10
                    let factor = 1 + 0.18 * Double(index)
                    let misses = model.misses + (index == 2 && day % 5 == 0 ? 1 : 0)
                    let alarms = model.alarms
                    let dayTempErr = max(0.25, model.temperature + drift)
                    let dayWindErr = max(0.3, model.wind + drift * 0.6)
                    history.buckets.append(AccuracyBucket(
                        modelID: model.id,
                        day: today - day,
                        leadHours: lead,
                        sampleCount: count,
                        temperatureCount: count,
                        temperatureErrorSum: dayTempErr * factor * Double(count),
                        windCount: count,
                        windErrorSum: dayWindErr * factor * Double(count),
                        rainCount: count,
                        rainHits: count - misses - alarms,
                        temperatureBiasSum: model.warm * Double(count),
                        windBiasSum: model.windy * Double(count),
                        rainFalseAlarms: alarms
                    ))
                }
            }
        }
        history.buckets.append(AccuracyBucket(
            modelID: "gem_seamless", day: today, leadHours: 6, sampleCount: 3,
            temperatureCount: 3, temperatureErrorSum: 3.6, windCount: 3, windErrorSum: 3.0, rainCount: 3, rainHits: 2
        ))
        return history
    }
}
