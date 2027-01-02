// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Why a model has no forecast.
enum FetchFailure: Error, Equatable, Sendable {
    case offline
    case captivePortal
    case timedOut
    case rateLimited
    case server
    case notAvailable
    case invalidKey

    /// What was fetched with the same key may not be used anymore.
    var isFinal: Bool { self == .invalidKey }

    var message: String {
        switch self {
        case .offline: return "Can't reach the server. Check your connection."
        case .captivePortal: return "Network sign-in required. Open a browser to connect."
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

/// Tracks per-host HTTP 429 cooldowns with exponential escalation so rate-limited providers aren't hammered on retries.
private actor HostRateLimiter {
    private var cooldowns: [String: Date] = [:]
    private var consecutiveHits: [String: Int] = [:]

    func isRateLimited(host: String, now: Date = Date()) -> Bool {
        guard let until = cooldowns[host] else { return false }
        let remaining = until.timeIntervalSince(now)
        if remaining <= 0 || remaining > 600 {
            cooldowns.removeValue(forKey: host)
            return false
        }
        return true
    }

    func recordRateLimit(host: String, retryAfter: TimeInterval?, now: Date = Date()) {
        // Prune expired entries so the map stays small over long sessions.
        cooldowns = cooldowns.filter { _, until in
            let remaining = until.timeIntervalSince(now)
            return remaining > 0 && remaining <= 600
        }
        let hits = min(consecutiveHits[host, default: 0] + 1, 6)
        consecutiveHits[host] = hits
        let fallback = min(60.0 * pow(2.0, Double(hits - 1)), 600.0)
        let duration = min(max(retryAfter ?? fallback, 15), 600)
        let nextUntil = now.addingTimeInterval(duration)
        if let existing = cooldowns[host], existing > nextUntil {
            return
        }
        cooldowns[host] = nextUntil
    }

    func recordSuccess(host: String) {
        cooldowns.removeValue(forKey: host)
        consecutiveHits.removeValue(forKey: host)
    }
}

/// Talks to Open-Meteo, MET Norway, and AEMET. Each model has its own request, so that one failing leaves the others alone.
final class ForecastService: Sendable {
    /// When the network is down, an old forecast is better than none. Up to a point.
    static let staleFor = RefreshRules.usableFor
    /// Clicking Refresh over and over doesn't hammer the servers.
    static let forcedRefreshMinAge: TimeInterval = 60
    /// Bounds response payloads so malformed or hostile endpoints cannot exhaust RAM.
    static let maxResponseBytes = 4 * 1024 * 1024
    static let maxAEMETMaestroBytes = 8 * 1024 * 1024
    /// Maximum inline retries for transient 5xx/transport blips (total attempts = 1 + maxRetries).
    private static let maxTransientRetries = 2
    private static let maxInlineRetryAfterSeconds: TimeInterval = 4.0

    private let cache: ForecastCache
    private let aemetMunicipalities: AEMETMunicipalityCache
    private let hostRateLimiter = HostRateLimiter()
    private let providerSession: ManagedURLSession
    private let aemetOpenDataSession: ManagedURLSession

    init(
        cache: ForecastCache,
        aemetMunicipalities: AEMETMunicipalityCache = AEMETMunicipalityCache(),
        protocolClasses: [AnyClass]? = nil
    ) {
        func makeConfig() -> URLSessionConfiguration {
            let configuration = URLSessionConfiguration.ephemeral
            configuration.timeoutIntervalForRequest = 15
            configuration.timeoutIntervalForResource = 30
            configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
            configuration.httpAdditionalHeaders = ["User-Agent": ForecastAPI.userAgent]
            if let protocolClasses { configuration.protocolClasses = protocolClasses }
            return configuration
        }
        self.providerSession = ManagedURLSession(
            configuration: makeConfig(),
            policy: .forecastProviders
        )
        self.aemetOpenDataSession = ManagedURLSession(
            configuration: makeConfig(),
            policy: .openDataAEMET
        )
        self.cache = cache
        self.aemetMunicipalities = aemetMunicipalities
    }

    func invalidate() {
        providerSession.invalidate()
        aemetOpenDataSession.invalidate()
    }

    deinit {
        invalidate()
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
        await withTaskGroup(of: (WeatherModel, ModelOutcome?).self) { group in
            for model in models {
                group.addTask {
                    if Task.isCancelled { return (model, nil) }
                    if model.source == .aemet {
                        return (model, await self.fetchAEMET(for: city, apiKey: cleanKey, force: force))
                    }
                    return (model, await self.fetch(model, for: city, force: force))
                }
            }
            for await (model, outcome) in group {
                guard !Task.isCancelled, let outcome else { continue }
                await onResult(model, outcome)
            }
        }
    }

    /// Never throws: a failure is an outcome like any other. Returns nil only when cancelled.
    func fetch(_ model: WeatherModel, for city: City, force: Bool) async -> ModelOutcome? {
        if Task.isCancelled { return nil }
        let key = ForecastCache.key(modelID: model.id, latitude: city.latitude, longitude: city.longitude)
        let maxAge = force ? Self.forcedRefreshMinAge : ForecastCache.freshFor
        if let cached = await cache.forecast(for: key, maxAge: maxAge) {
            return .loaded(cached, isStale: false)
        }

        let url = ForecastAPI.url(for: model, latitude: city.latitude, longitude: city.longitude)
        let host = url.host?.lowercased() ?? ""
        if !host.isEmpty, await hostRateLimiter.isRateLimited(host: host) {
            if let old = await cache.forecast(for: key, maxAge: Self.staleFor) {
                return .loaded(old, isStale: true)
            }
            return .failed(.rateLimited)
        }

        do {
            let points = try ForecastParser.points(for: model, from: try await data(from: url))
            if Task.isCancelled { return nil }
            let forecast = ModelForecast(modelID: model.id, fetchedAt: Date(), points: points)
            await cache.store(forecast, for: key)
            return .loaded(forecast, isStale: false)
        } catch {
            if Self.isCancellation(error) { return nil }
            let failure = Self.failure(for: error)
            if let old = await cache.forecast(for: key, maxAge: Self.staleFor) {
                return .loaded(old, isStale: true)
            }
            return .failed(failure)
        }
    }

    /// Fetches official Spanish AEMET hourly municipality forecast (two-step OpenData envelope + 30-day cached municipality lookup).
    func fetchAEMET(for city: City, apiKey: String, force: Bool) async -> ModelOutcome? {
        if Task.isCancelled { return nil }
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
            // Never attach `api_key` header on `datos` temporary-token URLs (prevents key exposure).
            let hourlyData = try await aemetData(from: datosURL, apiKey: nil)
            if Task.isCancelled { return nil }
            if let envelopeError = AEMET.checkErrorEnvelope(hourlyData) {
                // This address takes no key.
                throw envelopeError == .unauthorized ? FetchFailure.server : envelopeError
            }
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
            if Self.isCancellation(error) { return nil }
            if case let AEMETError.rateLimited(retryAfter) = error {
                await aemetMunicipalities.recordRateLimit(retryAfter: retryAfter)
            } else if case FetchFailure.rateLimited = error {
                await aemetMunicipalities.recordRateLimit(retryAfter: nil)
            }
            let failure = Self.failure(for: error)
            if failure.isFinal {
                await cache.remove(for: cacheKey)
            } else if let old = await cache.forecast(for: cacheKey, maxAge: Self.staleFor) {
                return .loaded(old, isStale: true)
            }
            return .failed(failure)
        }
    }

    func purgeAEMETCache() async {
        await cache.removeModel(id: WeatherModel.aemet.id)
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

        // Primary: AEMET web geolocation endpoint (fast, lightweight HTML — legitimately returns text/html).
        if let htmlData = try? await data(
            from: AEMET.geolocationURL(latitude: city.latitude, longitude: city.longitude),
            allowHTML: true
        ),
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
            let maestroRaw = try await aemetData(
                from: AEMET.maestroMunicipiosURL,
                apiKey: apiKey,
                maxBytes: Self.maxAEMETMaestroBytes
            )
            let normalized = AEMET.utf8Data(from: maestroRaw)
            let firstByte = normalized.first { $0 != 0x20 && $0 != 0x09 && $0 != 0x0A && $0 != 0x0D }
            let maestroJSON: Data
            if firstByte == UInt8(ascii: "{") {
                // Propagate envelope 401/403/429 errors explicitly instead of swallowing them into noMunicipality.
                let datosURL = try AEMET.parseEnvelope(normalized)
                // Never attach `api_key` header on `datos` URLs.
                maestroJSON = try await aemetData(from: datosURL, apiKey: nil, maxBytes: Self.maxAEMETMaestroBytes)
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

    private func aemetData(
        from url: URL,
        apiKey: String?,
        maxBytes: Int = ForecastService.maxResponseBytes
    ) async throws -> Data {
        guard NetworkSecurity.isAllowedURL(url, policy: .openDataAEMET) else {
            throw AEMETError.invalidEnvelope
        }
        var request = URLRequest(url: url)
        if let apiKey, !apiKey.isEmpty {
            request.setValue(apiKey, forHTTPHeaderField: "api_key")
        }
        request.setValue("application/json", forHTTPHeaderField: "Accept")

        for attempt in 0...Self.maxTransientRetries {
            try Task.checkCancellation()
            let data: Data
            let response: URLResponse
            do {
                (data, response) = try await aemetOpenDataSession.session.data(for: request)
            } catch {
                if Self.isCancellation(error) { throw CancellationError() }
                if attempt < Self.maxTransientRetries && HTTPResilience.isRetryableTransportError(error) {
                    let delay = HTTPResilience.retryDelay(attempt: attempt)
                    try await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
                    continue
                }
                throw error
            }
            guard let http = response as? HTTPURLResponse else {
                guard data.count <= maxBytes else { throw FetchFailure.server }
                if NetworkSecurity.isCaptivePortalHTML(contentType: nil, data: data) {
                    throw FetchFailure.captivePortal
                }
                return data
            }
            if http.expectedContentLength > Int64(maxBytes) || data.count > maxBytes {
                throw FetchFailure.server
            }
            switch http.statusCode {
            case 200..<300:
                if NetworkSecurity.isCaptivePortalHTML(
                    contentType: http.value(forHTTPHeaderField: "Content-Type"),
                    data: data
                ) {
                    throw FetchFailure.captivePortal
                }
                return data
            case 401, 403:
                // The data itself is at a temporary address that takes no key.
                if apiKey == nil { throw FetchFailure.server }
                throw AEMETError.unauthorized
            case 429:
                let retryAfter = AEMET.parseRetryAfter(http.value(forHTTPHeaderField: "Retry-After"))
                throw AEMETError.rateLimited(retryAfter: retryAfter)
            case 400..<500:
                throw RefreshRules.isNotCovered(httpStatus: http.statusCode) ? FetchFailure.notAvailable : .server
            default:
                if HTTPResilience.isRetryableHTTPStatus(http.statusCode) {
                    let headerRetry = http.statusCode == 503
                        ? HTTPResilience.parseRetryAfter(http.value(forHTTPHeaderField: "Retry-After"), minSeconds: 0.1, maxSeconds: 600)
                        : nil
                    if let headerRetry, headerRetry > Self.maxInlineRetryAfterSeconds {
                        throw AEMETError.rateLimited(retryAfter: min(max(headerRetry, 15), 600))
                    }
                    if attempt < Self.maxTransientRetries {
                        let delay = HTTPResilience.retryDelay(attempt: attempt, retryAfter: headerRetry)
                        try await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
                        continue
                    }
                }
                throw FetchFailure.server
            }
        }
        throw FetchFailure.server
    }

    /// Fetches optional lightweight Open-Meteo Air Quality & Pollen hourly data (1h fresh, 6h stale fallback).
    func fetchAirQuality(for city: City, force: Bool) async -> AirQualityForecast? {
        if Task.isCancelled { return nil }
        let key = ForecastCache.airQualityKey(latitude: city.latitude, longitude: city.longitude)
        let maxAge = force ? Self.forcedRefreshMinAge : ForecastCache.airQualityFreshFor
        if let cached = await cache.airQuality(for: key, maxAge: maxAge) {
            return cached
        }
        let url = ForecastAPI.airQualityURL(latitude: city.latitude, longitude: city.longitude)
        if let host = url.host?.lowercased(), await hostRateLimiter.isRateLimited(host: host) {
            return await cache.airQuality(for: key, maxAge: Self.staleFor)
        }
        do {
            let forecast = try ForecastParser.airQuality(try await data(from: url))
            if Task.isCancelled { return nil }
            await cache.storeAirQuality(forecast, for: key)
            return forecast
        } catch {
            if Self.isCancellation(error) { return nil }
            return await cache.airQuality(for: key, maxAge: Self.staleFor)
        }
    }

    /// Fetches official regional weather warnings (NOAA NWS in US, MET Norway MetAlerts in NO, Bright Sky DWD in DE),
    /// preserving the true cache `fetchedAt` timestamp so offline fallback warnings never masquerade as freshly fetched.
    func fetchOfficialWarningsCache(for city: City, force: Bool) async -> OfficialWarningsCache? {
        if Task.isCancelled { return nil }
        guard let endpoint = ForecastAPI.officialWarningsEndpoint(for: city) else { return nil }
        let key = ForecastCache.officialWarningsKey(latitude: city.latitude, longitude: city.longitude)
        let maxAge = force ? Self.forcedRefreshMinAge : ForecastCache.officialWarningsFreshFor
        if let cached = await cache.officialWarnings(for: key, maxAge: maxAge) {
            return cached
        }
        if let host = endpoint.url.host?.lowercased(), await hostRateLimiter.isRateLimited(host: host) {
            return await cache.officialWarnings(for: key, maxAge: Self.staleFor)
        }
        do {
            let raw = try await data(from: endpoint.url)
            if Task.isCancelled { return nil }
            let now = Date()
            let warnings = try SevereWeatherParser.parseStrict(provider: endpoint.provider, data: raw, now: now)
            let entry = OfficialWarningsCache(fetchedAt: now, warnings: warnings)
            await cache.storeOfficialWarnings(entry, for: key)
            return entry
        } catch {
            if Self.isCancellation(error) { return nil }
            return await cache.officialWarnings(for: key, maxAge: Self.staleFor)
        }
    }

    /// Fetches official regional weather warnings (NOAA NWS in US, MET Norway MetAlerts in NO, Bright Sky DWD in DE).
    /// Returns immediately with zero network traffic outside covered countries.
    func fetchOfficialWarnings(for city: City, force: Bool) async -> [WeatherAdvisory] {
        await fetchOfficialWarningsCache(for: city, force: force)?.warnings ?? []
    }

    /// What the weather was during the last hours, to verify what models said about them.
    func observations(latitude: Double, longitude: Double, pastHours: Int) async throws -> [HourlyObservation] {
        let url = ForecastAPI.pastHoursURL(latitude: latitude, longitude: longitude, pastHours: pastHours)
        return try ForecastParser.observations(try await data(from: url))
    }

    func searchCities(_ query: String, language: String) async throws -> [City] {
        guard let plan = ForecastAPI.geocodingSearchPlan(for: query) else { return [] }
        func fetchMatches(_ term: String) async throws -> [City] {
            let payload = try await data(from: ForecastAPI.geocodingURL(query: term, language: language))
            return try ForecastParser.geocoding(payload)
        }
        do {
            var hits = try await fetchMatches(plan.primary)
            if hits.isEmpty, let baseQuery = plan.baseQuery {
                hits = ForecastAPI.filterGeocodingResults(try await fetchMatches(baseQuery), qualifier: plan.qualifier)
            }
            if hits.isEmpty, let folded = plan.foldedFallback {
                hits = ForecastAPI.filterGeocodingResults(try await fetchMatches(folded), qualifier: plan.qualifier)
            }
            return hits
        } catch {
            if Self.isCancellation(error) { throw CancellationError() }
            throw Self.failure(for: error)
        }
    }

    private func data(
        from url: URL,
        maxBytes: Int = ForecastService.maxResponseBytes,
        allowHTML: Bool = false
    ) async throws -> Data {
        guard NetworkSecurity.isAllowedURL(url, policy: .forecastProviders) else {
            throw FetchFailure.server
        }
        let host = url.host?.lowercased() ?? ""
        for attempt in 0...Self.maxTransientRetries {
            try Task.checkCancellation()
            let data: Data
            let response: URLResponse
            do {
                (data, response) = try await providerSession.session.data(from: url)
            } catch {
                if Self.isCancellation(error) { throw CancellationError() }
                if attempt < Self.maxTransientRetries && HTTPResilience.isRetryableTransportError(error) {
                    let delay = HTTPResilience.retryDelay(attempt: attempt)
                    try await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
                    continue
                }
                throw error
            }
            guard let http = response as? HTTPURLResponse else {
                guard data.count <= maxBytes else { throw FetchFailure.server }
                if !allowHTML && NetworkSecurity.isCaptivePortalHTML(contentType: nil, data: data) {
                    throw FetchFailure.captivePortal
                }
                return data
            }
            if http.expectedContentLength > Int64(maxBytes) || data.count > maxBytes {
                throw FetchFailure.server
            }
            switch http.statusCode {
            case 200..<300:
                if !allowHTML && NetworkSecurity.isCaptivePortalHTML(
                    contentType: http.value(forHTTPHeaderField: "Content-Type"),
                    data: data
                ) {
                    // Reject captive-portal HTML-200 cleanly without clearing rate limits or poisoning 429 cooldowns.
                    throw FetchFailure.captivePortal
                }
                if !host.isEmpty { await hostRateLimiter.recordSuccess(host: host) }
                return data
            case 429:
                let retryAfter = AEMET.parseRetryAfter(http.value(forHTTPHeaderField: "Retry-After"))
                if !host.isEmpty { await hostRateLimiter.recordRateLimit(host: host, retryAfter: retryAfter) }
                throw FetchFailure.rateLimited
            case 400..<500:
                throw RefreshRules.isNotCovered(httpStatus: http.statusCode) ? FetchFailure.notAvailable : .server
            default:
                if HTTPResilience.isRetryableHTTPStatus(http.statusCode) {
                    let headerRetry = http.statusCode == 503
                        ? HTTPResilience.parseRetryAfter(http.value(forHTTPHeaderField: "Retry-After"), minSeconds: 0.1, maxSeconds: 600)
                        : nil
                    if let headerRetry, headerRetry > Self.maxInlineRetryAfterSeconds {
                        if !host.isEmpty {
                            await hostRateLimiter.recordRateLimit(host: host, retryAfter: min(max(headerRetry, 15), 600))
                        }
                        throw FetchFailure.rateLimited
                    }
                    if attempt < Self.maxTransientRetries {
                        let delay = HTTPResilience.retryDelay(attempt: attempt, retryAfter: headerRetry)
                        try await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
                        continue
                    }
                }
                throw FetchFailure.server
            }
        }
        throw FetchFailure.server
    }

    private static func isCancellation(_ error: Error) -> Bool {
        Task.isCancelled || error is CancellationError || (error as? URLError)?.code == .cancelled
    }

    private static func failure(for error: Error) -> FetchFailure {
        if let failure = error as? FetchFailure { return failure }
        if let parseErr = error as? SevereWeatherParseError {
            return parseErr == .captivePortalHTML ? .captivePortal : .server
        }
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
