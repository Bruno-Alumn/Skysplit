// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Why a model has no forecast.
enum FetchFailure: Error, Equatable, Sendable {
    case offline
    case timedOut
    case rateLimited
    case server
    case notAvailable

    var message: String {
        switch self {
        case .offline: return "Can't reach the server. Check your connection."
        case .timedOut: return "The server took too long to answer."
        case .rateLimited: return "Too many requests. Try again later."
        case .server: return "The server had a problem."
        case .notAvailable: return "Doesn't cover this location."
        }
    }
}

enum ModelOutcome: Sendable {
    /// - Parameter isStale: the network failed, and this is what was fetched earlier.
    case loaded(ModelForecast, isStale: Bool)
    case failed(FetchFailure)
}

/// Talks to Open-Meteo and MET Norway. Each model has its own request, so that one failing leaves the others alone.
struct ForecastService: Sendable {
    /// When the network is down, an old forecast is better than none. Up to a point.
    static let staleFor: TimeInterval = 6 * 3600
    /// Clicking Refresh over and over doesn't hammer the servers.
    static let forcedRefreshMinAge: TimeInterval = 60

    private let cache: ForecastCache
    private let session: URLSession

    init(cache: ForecastCache) {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 15
        configuration.timeoutIntervalForResource = 30
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.httpAdditionalHeaders = ["User-Agent": ForecastAPI.userAgent]
        self.session = URLSession(configuration: configuration)
        self.cache = cache
    }

    /// Fetches every model at the same time, and reports each one as soon as it is known.
    func fetchAll(
        for city: City,
        force: Bool,
        onResult: @MainActor @Sendable (WeatherModel, ModelOutcome) -> Void
    ) async {
        await withTaskGroup(of: (WeatherModel, ModelOutcome).self) { group in
            for model in WeatherModel.catalog {
                group.addTask {
                    (model, await fetch(model, for: city, force: force))
                }
            }
            for await (model, outcome) in group {
                await onResult(model, outcome)
            }
        }
    }

    /// Never throws: a failure is an outcome like any other.
    func fetch(_ model: WeatherModel, for city: City, force: Bool) async -> ModelOutcome {
        let key = ForecastCache.key(modelID: model.id, latitude: city.latitude, longitude: city.longitude)
        let maxAge = force ? Self.forcedRefreshMinAge : ForecastCache.freshFor
        if let cached = await cache.forecast(for: key, maxAge: maxAge) {
            return .loaded(cached, isStale: false)
        }

        do {
            let url = ForecastAPI.url(for: model, latitude: city.latitude, longitude: city.longitude)
            let points = try ForecastParser.points(for: model, from: try await data(from: url))
            let forecast = ModelForecast(modelID: model.id, fetchedAt: Date(), points: points)
            await cache.store(forecast, for: key)
            return .loaded(forecast, isStale: false)
        } catch {
            let failure = Self.failure(for: error)
            if failure != .notAvailable, let old = await cache.forecast(for: key, maxAge: Self.staleFor) {
                return .loaded(old, isStale: true)
            }
            return .failed(failure)
        }
    }

    /// Fetches optional lightweight Open-Meteo Air Quality & Pollen hourly data (1h fresh, 6h stale fallback).
    func fetchAirQuality(for city: City, force: Bool) async -> AirQualityForecast? {
        let key = ForecastCache.airQualityKey(latitude: city.latitude, longitude: city.longitude)
        let maxAge = force ? ForecastCache.freshFor : ForecastCache.airQualityFreshFor
        if let cached = await cache.airQuality(for: key, maxAge: maxAge) {
            return cached
        }
        do {
            let url = ForecastAPI.airQualityURL(latitude: city.latitude, longitude: city.longitude)
            let forecast = try ForecastParser.airQuality(try await data(from: url))
            await cache.storeAirQuality(forecast, for: key)
            return forecast
        } catch {
            return await cache.airQuality(for: key, maxAge: Self.staleFor)
        }
    }

    /// Fetches official regional weather warnings (NOAA NWS in US, MET Norway MetAlerts in NO, Bright Sky DWD in DE).
    /// Returns immediately with zero network traffic outside covered countries.
    func fetchOfficialWarnings(for city: City, force: Bool) async -> [WeatherAdvisory] {
        guard let endpoint = ForecastAPI.officialWarningsEndpoint(for: city) else { return [] }
        let key = ForecastCache.officialWarningsKey(latitude: city.latitude, longitude: city.longitude)
        let maxAge = force ? ForecastCache.freshFor : ForecastCache.officialWarningsFreshFor
        if let cached = await cache.officialWarnings(for: key, maxAge: maxAge) {
            return cached.warnings
        }
        do {
            let raw = try await data(from: endpoint.url)
            let now = Date()
            let warnings = SevereWeatherParser.parse(provider: endpoint.provider, data: raw, now: now)
            await cache.storeOfficialWarnings(OfficialWarningsCache(fetchedAt: now, warnings: warnings), for: key)
            return warnings
        } catch {
            return await cache.officialWarnings(for: key, maxAge: Self.staleFor)?.warnings ?? []
        }
    }

    /// What the weather was during the last hours, to verify what models said about them.
    func observations(latitude: Double, longitude: Double, pastHours: Int) async throws -> [HourlyObservation] {
        let url = ForecastAPI.pastHoursURL(latitude: latitude, longitude: longitude, pastHours: pastHours)
        return try ForecastParser.observations(try await data(from: url))
    }

    func searchCities(_ query: String, language: String) async throws -> [City] {
        do {
            let data = try await data(from: ForecastAPI.geocodingURL(query: query, language: language))
            return try ForecastParser.geocoding(data)
        } catch {
            throw Self.failure(for: error)
        }
    }

    private func data(from url: URL) async throws -> Data {
        let (data, response) = try await session.data(from: url)
        guard let status = (response as? HTTPURLResponse)?.statusCode else { return data }
        switch status {
        case 200..<300: return data
        case 429: throw FetchFailure.rateLimited
        // Open-Meteo answers 400 when a model has nothing for these coordinates.
        case 400..<500: throw FetchFailure.notAvailable
        default: throw FetchFailure.server
        }
    }

    private static func failure(for error: Error) -> FetchFailure {
        if let failure = error as? FetchFailure { return failure }
        if error is ForecastParseError { return .notAvailable }
        if error is DecodingError { return .server }
        if (error as? URLError)?.code == .timedOut { return .timedOut }
        return .offline
    }
}
