// SPDX-License-Identifier: LGPL-3.0-only
import Foundation
import SwiftUI

enum ModelStatus: Equatable {
    case loading
    case loaded(fetchedAt: Date, isStale: Bool)
    case failed(FetchFailure)
}

/// The hour picked in the chart or in the matrix. It lives apart from the store, so that moving the pointer only
/// redraws what follows it.
@MainActor
final class Scrubber: ObservableObject {
    /// Hour under the pointer.
    @Published var hovered: Int?
    /// Hour that stays selected when the pointer leaves, after a click or a jump from an insight.
    @Published var pinned: Int?
    /// The matrix only scrolls by itself when something else leads.
    var isHoveringMatrix = false

    var hour: Int? { hovered ?? pinned }

    func togglePin(_ hour: Int) {
        pinned = pinned == hour ? nil : hour
    }

    func reset() {
        hovered = nil
        pinned = nil
        isHoveringMatrix = false
    }
}

/// Everything the menu bar and the popover show.
@MainActor
final class WeatherStore: ObservableObject {
    static let horizonHours = ConsensusEngine.lookAheadHours
    static let refreshInterval = ForecastCache.freshFor

    @Published private(set) var cities: [City]
    @Published private(set) var city: City?
    @Published var temperatureUnit: TemperatureUnit {
        didSet { preferences.temperatureUnit = temperatureUnit }
    }
    @Published var windUnit: WindUnit {
        didSet { preferences.windUnit = windUnit }
    }
    @Published var metric: Metric {
        didSet { preferences.metric = metric }
    }
    @Published var stepHours: Int {
        didSet { preferences.stepHours = stepHours }
    }
    @Published private(set) var disabledModelIDs: Set<String>
    @Published private(set) var statuses: [String: ModelStatus] = [:]
    @Published private(set) var comparison: Comparison?
    @Published private(set) var isRefreshing = false
    @Published private(set) var lastUpdated: Date?

    // Set just before `comparison`, which is what tells views to update.
    private(set) var summary: ConsensusSummary?
    private(set) var outdoorWindow: OutdoorWindow?
    /// Whether the sun is up, for each hour of the comparison.
    private(set) var daylight: [Bool] = []

    let scrubber = Scrubber()

    private let preferences: Preferences
    private let service: ForecastService
    private let cache: ForecastCache
    private var forecasts: [String: ModelForecast] = [:]
    private var refreshTask: Task<Void, Never>?
    private var lastAttempt: Date?
    private var failedAttempts = 0

    init(preferences: Preferences = Preferences(), cache: ForecastCache) {
        self.preferences = preferences
        self.cache = cache
        service = ForecastService(cache: cache)
        cities = preferences.cities
        city = preferences.cities.first { $0.id == preferences.selectedCityID } ?? preferences.cities.first
        temperatureUnit = preferences.temperatureUnit
        windUnit = preferences.windUnit
        metric = preferences.metric
        stepHours = preferences.stepHours
        disabledModelIDs = preferences.disabledModelIDs
    }

    // MARK: - What views read

    var formatter: UnitFormatter {
        UnitFormatter(temperature: temperatureUnit, wind: windUnit)
    }

    var timeLabels: TimeLabels {
        TimeLabels(timeZone: city?.timeZone ?? .current)
    }

    /// Models with a forecast, in display order.
    var comparedModels: [WeatherModel] {
        (comparison?.modelIDs ?? []).compactMap(WeatherModel.named)
    }

    var biggestSplit: PeakDivergence? {
        comparison.flatMap { ConsensusEngine.biggestSplit(in: $0, metric: metric) }
    }

    func isEnabled(_ model: WeatherModel) -> Bool {
        !disabledModelIDs.contains(model.id)
    }

    func status(of model: WeatherModel) -> ModelStatus {
        statuses[model.id] ?? .loading
    }

    /// What went wrong when there is nothing to show.
    var failure: FetchFailure? {
        guard comparison == nil, !isRefreshing else { return nil }
        let failures: [FetchFailure] = WeatherModel.catalog.filter(isEnabled).compactMap { model in
            if case let .failed(failure) = status(of: model) { return failure }
            return nil
        }
        // Being offline explains everything else.
        return failures.first { $0 == .offline } ?? failures.first
    }

    // MARK: - Cities

    func start() {
        Task {
            await cache.removeAll(olderThan: 24 * 3600)
            if city == nil { await suggestCity() }
            refresh()
        }
    }

    func select(_ city: City) {
        if !cities.contains(where: { $0.id == city.id }) {
            cities.append(city)
            preferences.cities = cities
        }
        guard self.city?.id != city.id else { return }
        self.city = city
        preferences.selectedCityID = city.id

        refreshTask?.cancel()
        forecasts = [:]
        statuses = [:]
        lastUpdated = nil
        failedAttempts = 0
        scrubber.reset()
        rebuild()
        refresh()
    }

    /// The last city can't be removed: there would be nothing left to show.
    func remove(_ city: City) {
        guard cities.count > 1 else { return }
        cities.removeAll { $0.id == city.id }
        preferences.cities = cities
        if self.city?.id == city.id, let first = cities.first {
            select(first)
        }
    }

    func searchCities(_ query: String) async -> Result<[City], FetchFailure> {
        do {
            return .success(try await service.searchCities(query, language: Self.language))
        } catch {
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
            select(match)
        }
    }

    private static var language: String {
        Locale.preferredLanguages.first.map { String($0.prefix(2)) } ?? "en"
    }

    // MARK: - Models

    /// At least one model stays on.
    func toggle(_ model: WeatherModel) {
        if isEnabled(model) {
            guard WeatherModel.catalog.filter(isEnabled).count > 1 else { return }
            disabledModelIDs.insert(model.id)
        } else {
            disabledModelIDs.remove(model.id)
        }
        preferences.disabledModelIDs = disabledModelIDs
        rebuild()
    }

    // MARK: - Refreshing

    /// - Parameter force: asks the servers again, even if what we have is recent enough.
    func refresh(force: Bool = false) {
        guard let city else { return }
        refreshTask?.cancel()
        isRefreshing = true
        lastAttempt = Date()
        for model in WeatherModel.catalog where forecasts[model.id] == nil {
            statuses[model.id] = .loading
        }

        refreshTask = Task {
            await service.fetchAll(for: city, force: force) { [weak self] model, outcome in
                // The answer may come after another city was picked.
                guard let self, !Task.isCancelled, self.city?.id == city.id else { return }
                self.apply(outcome, to: model)
            }
            guard !Task.isCancelled, self.city?.id == city.id else { return }
            finishRefresh()
        }
    }

    /// Called every minute, and when the Mac wakes up.
    func tick(now: Date = Date()) {
        guard city != nil else { return }
        if let comparison, comparison.grid != TimeGrid.starting(at: now, hours: Self.horizonHours) {
            // A new hour has started: the consensus of the menu bar is the one of that hour.
            scrubber.reset()
            rebuild(now: now)
        }
        guard !isRefreshing else { return }
        // When everything failed, try again sooner: after 1 minute, then 2, 4, 8.
        let wait = failedAttempts == 0
            ? Self.refreshInterval
            : min(Self.refreshInterval, 60 * pow(2, Double(failedAttempts - 1)))
        if lastAttempt.map({ now.timeIntervalSince($0) >= wait }) ?? true {
            refresh()
        }
    }

    private func apply(_ outcome: ModelOutcome, to model: WeatherModel) {
        switch outcome {
        case let .loaded(forecast, isStale):
            forecasts[model.id] = forecast
            statuses[model.id] = .loaded(fetchedAt: forecast.fetchedAt, isStale: isStale)
        case let .failed(failure):
            forecasts[model.id] = nil
            statuses[model.id] = .failed(failure)
        }
        rebuild()
    }

    private func finishRefresh() {
        let fresh: [Date] = statuses.values.compactMap { status in
            if case let .loaded(fetchedAt, false) = status { return fetchedAt }
            return nil
        }
        failedAttempts = fresh.isEmpty ? failedAttempts + 1 : 0
        if let latest = fresh.max() { lastUpdated = latest }
        isRefreshing = false
    }

    private func rebuild(now: Date = Date()) {
        let enabled = WeatherModel.catalog.filter(isEnabled).compactMap { forecasts[$0.id] }
        guard let city, !enabled.isEmpty else {
            summary = nil
            outdoorWindow = nil
            daylight = []
            comparison = nil
            return
        }

        let grid = TimeGrid.starting(at: now, hours: Self.horizonHours)
        let comparison = Comparison(forecasts: enabled, grid: grid)
        // An hour is a day hour when the sun is up at its middle.
        let isDaylight: (Date) -> Bool = { time in
            Solar.isDaylight(at: time.addingTimeInterval(1800), latitude: city.latitude, longitude: city.longitude)
        }
        summary = ConsensusSummary(
            comparison: comparison,
            isDaylight: Solar.isDaylight(at: now, latitude: city.latitude, longitude: city.longitude)
        )
        outdoorWindow = ConsensusEngine.bestOutdoorWindow(in: comparison, isDaylight: isDaylight)
        daylight = grid.indices.map { isDaylight(grid.time(at: $0)) }
        self.comparison = comparison
    }
}
