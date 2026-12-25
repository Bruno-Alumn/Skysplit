// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Why a model has no forecast.
enum FetchFailure: Error, Equatable, Sendable {
    case offline
    case timedOut
    case rateLimited
    case server
    case notAvailable
    case invalidKey

    var message: String {
        switch self {
        case .offline: return "Can't reach the server. Check your connection."
        case .timedOut: return "The server took too long to answer."
        case .rateLimited: return "Too many requests. Try again later."
        case .server: return "The server had a problem."
        case .notAvailable: return "Doesn't cover this location."
        case .invalidKey: return "Invalid AEMET API key. Check Tailscale Sync."
        }
    }
}

enum ModelOutcome: Sendable {
    /// - Parameter isStale: the network failed, and this is what was fetched earlier.
    case loaded(ModelForecast, isStale: Bool)
    case failed(FetchFailure)
}

/// Talks to Open-Meteo, MET Norway, and AEMET. Each model has its own request, so that one failing leaves the others alone.
struct ForecastService: Sendable {
    /// When the network is down, an old forecast is better than none. Up to a point.
    static let staleFor: TimeInterval = 6 * 3600
    /// Clicking Refresh over and over doesn't hammer the servers.
    static let forcedRefreshMinAge: TimeInterval = 60

    private let cache: ForecastCache
    private let aemetMunicipalities: AEMETMunicipalityCache
    private let session: URLSession

    init(
        cache: ForecastCache,
        aemetMunicipalities: AEMETMunicipalityCache = AEMETMunicipalityCache()
    ) {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 15
        configuration.timeoutIntervalForResource = 30
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.httpAdditionalHeaders = ["User-Agent": ForecastAPI.userAgent]
        self.session = URLSession(configuration: configuration)
        self.cache = cache
        self.aemetMunicipalities = aemetMunicipalities
    }

    /// Fetches every applicable model at the same time, and reports each one as soon as it is known.
    func fetchAll(
        for city: City,
        aemetAPIKey: String? = nil,
        force: Bool,
        onResult: @MainActor @Sendable (WeatherModel, ModelOutcome) -> Void
    ) async {
        let cleanKey = aemetAPIKey?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let models = WeatherModel.catalog.filter { model in
            if model.source == .aemet {
                return AEMET.isInSpain(city: city) && !cleanKey.isEmpty
            }
            return true
        }
        await withTaskGroup(of: (WeatherModel, ModelOutcome).self) { group in
            for model in models {
                group.addTask {
                    if model.source == .aemet {
                        return (model, await fetchAEMET(for: city, apiKey: cleanKey, force: force))
                    }
                    return (model, await fetch(model, for: city, force: force))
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

    /// Fetches official Spanish AEMET hourly municipality forecast (two-step OpenData envelope + 30-day cached municipality lookup).
    func fetchAEMET(for city: City, apiKey: String, force: Bool) async -> ModelOutcome {
        guard AEMET.isInSpain(city: city), !apiKey.isEmpty else {
            return .failed(.notAvailable)
        }
        let cacheKey = ForecastCache.key(modelID: WeatherModel.aemet.id, latitude: city.latitude, longitude: city.longitude)
        let maxAge = force ? Self.forcedRefreshMinAge : ForecastCache.freshFor
        if let cached = await cache.forecast(for: cacheKey, maxAge: maxAge) {
            return .loaded(cached, isStale: false)
        }

        // Respect HTTP 429 cooldown backoff without hammering OpenData.
        if await aemetMunicipalities.isRateLimited() {
            if let old = await cache.forecast(for: cacheKey, maxAge: Self.staleFor) {
                return .loaded(old, isStale: true)
            }
            return .failed(.rateLimited)
        }

        do {
            let municipalityID = try await resolveAEMETMunicipality(for: city, apiKey: apiKey)
            let envelopeData = try await aemetData(
                from: AEMET.hourlyEnvelopeURL(municipalityID: municipalityID),
                apiKey: apiKey
            )
            let datosURL = try AEMET.parseEnvelope(envelopeData)
            let hourlyData = try await aemetData(from: datosURL, apiKey: apiKey)
            let tz = AEMET.timeZone(
                forLatitude: city.latitude,
                longitude: city.longitude,
                cityTimeZoneID: city.timeZoneID
            )
            let points = try AEMET.parseHourlyForecast(hourlyData, timeZone: tz)
            await aemetMunicipalities.recordSuccess()
            let forecast = ModelForecast(modelID: WeatherModel.aemet.id, fetchedAt: Date(), points: points)
            await cache.store(forecast, for: cacheKey)
            return .loaded(forecast, isStale: false)
        } catch {
            if case let AEMETError.rateLimited(retryAfter) = error {
                await aemetMunicipalities.recordRateLimit(retryAfter: retryAfter)
            } else if case FetchFailure.rateLimited = error {
                await aemetMunicipalities.recordRateLimit(retryAfter: nil)
            }
            let failure = Self.failure(for: error)
            if failure != .notAvailable && failure != .invalidKey,
               let old = await cache.forecast(for: cacheKey, maxAge: Self.staleFor) {
                return .loaded(old, isStale: true)
            }
            return .failed(failure)
        }
    }

    private func resolveAEMETMunicipality(for city: City, apiKey: String) async throws -> String {
        if let cached = await aemetMunicipalities.municipalityID(
            forLatitude: city.latitude,
            longitude: city.longitude
        ) {
            return cached
        }
        if await aemetMunicipalities.isNegativelyCached(
            forLatitude: city.latitude,
            longitude: city.longitude
        ) {
            throw AEMETError.noMunicipality
        }

        // Primary: AEMET web geolocation endpoint (fast, lightweight HTML).
        if let htmlData = try? await data(from: AEMET.geolocationURL(latitude: city.latitude, longitude: city.longitude)),
           let code = AEMET.parseMunicipalityID(fromGeolocationData: htmlData) {
            await aemetMunicipalities.store(
                municipalityID: code,
                forLatitude: city.latitude,
                longitude: city.longitude
            )
            return code
        }

        // Fallback: AEMET OpenData /api/maestro/municipios nearest-municipality lookup (cached 30 days in memory).
        let municipalities: [AEMET.MaestroMunicipality]
        if let cachedList = await aemetMunicipalities.cachedMaestroList() {
            municipalities = cachedList
        } else {
            let maestroRaw = try await aemetData(from: AEMET.maestroMunicipiosURL, apiKey: apiKey)
            let normalized = AEMET.utf8Data(from: maestroRaw)
            let firstByte = normalized.first { $0 != 0x20 && $0 != 0x09 && $0 != 0x0A && $0 != 0x0D }
            let maestroJSON: Data
            if firstByte == UInt8(ascii: "{") {
                // Propagate envelope 401/403/429 errors explicitly instead of swallowing them into noMunicipality.
                let datosURL = try AEMET.parseEnvelope(normalized)
                maestroJSON = try await aemetData(from: datosURL, apiKey: apiKey)
            } else {
                maestroJSON = normalized
            }
            let parsed = AEMET.parseMaestroMunicipios(maestroJSON)
            if !parsed.isEmpty {
                await aemetMunicipalities.storeMaestroList(parsed)
            }
            municipalities = parsed
        }

        guard let code = AEMET.nearestMunicipalityID(
            latitude: city.latitude,
            longitude: city.longitude,
            in: municipalities
        ) else {
            if !municipalities.isEmpty {
                await aemetMunicipalities.recordNegativeLookup(
                    forLatitude: city.latitude,
                    longitude: city.longitude
                )
            }
            throw AEMETError.noMunicipality
        }
        await aemetMunicipalities.store(
            municipalityID: code,
            forLatitude: city.latitude,
            longitude: city.longitude
        )
        return code
    }

    private func aemetData(from url: URL, apiKey: String) async throws -> Data {
        var request = URLRequest(url: url)
        request.setValue(apiKey, forHTTPHeaderField: "api_key")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else { return data }
        switch http.statusCode {
        case 200..<300: return data
        case 401, 403: throw AEMETError.unauthorized
        case 429:
            let retryAfter = AEMET.parseRetryAfter(http.value(forHTTPHeaderField: "Retry-After"))
            throw AEMETError.rateLimited(retryAfter: retryAfter)
        case 400..<500: throw FetchFailure.notAvailable
        default: throw FetchFailure.server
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
        if let aemetError = error as? AEMETError {
            switch aemetError {
            case .unauthorized: return .invalidKey
            case .rateLimited: return .rateLimited
            case .noMunicipality, .noForecast: return .notAvailable
            case .rejected, .invalidEnvelope: return .server
            }
        }
        if error is ForecastParseError { return .notAvailable }
        if error is DecodingError { return .server }
        if (error as? URLError)?.code == .timedOut { return .timedOut }
        return .offline
    }
}
