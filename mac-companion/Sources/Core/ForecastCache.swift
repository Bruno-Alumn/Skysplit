// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Keeps forecasts in memory and on disk, so that reopening the app or switching back to a city costs no request.
actor ForecastCache {
    /// Models are updated every hour at best: asking more often only gets the same answer.
    static let freshFor: TimeInterval = 15 * 60
    /// Air quality and pollen refresh hourly.
    static let airQualityFreshFor: TimeInterval = 60 * 60
    /// Official regional meteorological warnings refresh every 30 minutes.
    static let officialWarningsFreshFor: TimeInterval = 30 * 60
    /// Cached forecasts remain readable offline and for multi-city glance previews up to 6 hours.
    static let offlineReadableFor: TimeInterval = 6 * 3600

    private var memory: [String: ModelForecast] = [:]
    private var airQualityMemory: [String: AirQualityForecast] = [:]
    private var warningsMemory: [String: OfficialWarningsCache] = [:]
    private let directory: URL?

    /// - Parameter directory: nil keeps everything in memory.
    init(directory: URL?) {
        self.directory = directory
        if let directory {
            try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        }
    }

    static func key(modelID: String, latitude: Double, longitude: Double) -> String {
        let place = String(
            format: "%.4f_%.4f",
            locale: Locale(identifier: "en_US_POSIX"),
            ForecastAPI.truncated(latitude),
            ForecastAPI.truncated(longitude)
        )
        return "\(modelID)_\(place)"
    }

    static func airQualityKey(latitude: Double, longitude: Double) -> String {
        let place = String(
            format: "%.4f_%.4f",
            locale: Locale(identifier: "en_US_POSIX"),
            ForecastAPI.truncated(latitude),
            ForecastAPI.truncated(longitude)
        )
        return "aq_\(place)"
    }

    func airQuality(
        for key: String,
        maxAge: TimeInterval = ForecastCache.airQualityFreshFor,
        now: Date = Date()
    ) -> AirQualityForecast? {
        if airQualityMemory[key] == nil, let stored = readAirQualityFromDisk(key) {
            airQualityMemory[key] = stored
        }
        guard let forecast = airQualityMemory[key] else { return nil }
        let age = now.timeIntervalSince(forecast.fetchedAt)
        return age >= 0 && age < maxAge ? forecast : nil
    }

    func storeAirQuality(_ forecast: AirQualityForecast, for key: String) {
        airQualityMemory[key] = forecast
        guard let file = file(for: key), let data = try? JSONEncoder().encode(forecast) else { return }
        try? data.write(to: file, options: .atomic)
    }

    static func officialWarningsKey(latitude: Double, longitude: Double) -> String {
        let place = String(
            format: "%.4f_%.4f",
            locale: Locale(identifier: "en_US_POSIX"),
            ForecastAPI.truncated(latitude),
            ForecastAPI.truncated(longitude)
        )
        return "warn_\(place)"
    }

    func officialWarnings(
        for key: String,
        maxAge: TimeInterval = ForecastCache.officialWarningsFreshFor,
        now: Date = Date()
    ) -> OfficialWarningsCache? {
        if warningsMemory[key] == nil, let stored = readWarningsFromDisk(key) {
            warningsMemory[key] = stored
        }
        guard let cached = warningsMemory[key] else { return nil }
        let age = now.timeIntervalSince(cached.fetchedAt)
        return age >= 0 && age < maxAge ? cached : nil
    }

    func storeOfficialWarnings(_ cache: OfficialWarningsCache, for key: String) {
        warningsMemory[key] = cache
        guard let file = file(for: key), let data = try? JSONEncoder().encode(cache) else { return }
        try? data.write(to: file, options: .atomic)
    }

    /// - Parameter maxAge: how old the forecast can be. A forecast fetched in the future is not trusted either.
    func forecast(for key: String, maxAge: TimeInterval = ForecastCache.freshFor, now: Date = Date()) -> ModelForecast? {
        if memory[key] == nil, let stored = readFromDisk(key) {
            memory[key] = stored
        }
        guard let forecast = memory[key] else { return nil }
        let age = now.timeIntervalSince(forecast.fetchedAt)
        return age >= 0 && age < maxAge ? forecast : nil
    }

    func store(_ forecast: ModelForecast, for key: String) {
        memory[key] = forecast
        guard let file = file(for: key), let data = try? JSONEncoder().encode(forecast) else { return }
        try? data.write(to: file, options: .atomic)
    }

    /// Reads already-cached forecasts for `city` across `models` without performing any network requests.
    func cachedForecasts(
        for city: City,
        models: [WeatherModel],
        maxAge: TimeInterval = ForecastCache.offlineReadableFor,
        now: Date = Date()
    ) -> [ModelForecast] {
        models.compactMap { model in
            let key = Self.key(modelID: model.id, latitude: city.latitude, longitude: city.longitude)
            return forecast(for: key, maxAge: maxAge, now: now)
        }
    }

    /// Forgets forecasts that are too old to be of any use, such as those of cities that were removed.
    func removeAll(olderThan maxAge: TimeInterval, now: Date = Date()) {
        func isExpired(_ fetchedAt: Date) -> Bool {
            now.timeIntervalSince(fetchedAt) >= maxAge
        }

        memory = memory.filter { !isExpired($0.value.fetchedAt) }
        airQualityMemory = airQualityMemory.filter { !isExpired($0.value.fetchedAt) }
        warningsMemory = warningsMemory.filter { !isExpired($0.value.fetchedAt) }
        guard let directory else { return }
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? []
        for file in files where file.pathExtension == "json" {
            guard let data = try? Data(contentsOf: file) else {
                try? FileManager.default.removeItem(at: file)
                continue
            }
            if file.lastPathComponent.hasPrefix("aq_") {
                let aq = try? JSONDecoder().decode(AirQualityForecast.self, from: data)
                if aq.map({ isExpired($0.fetchedAt) }) ?? true {
                    try? FileManager.default.removeItem(at: file)
                }
            } else if file.lastPathComponent.hasPrefix("warn_") {
                let warn = try? JSONDecoder().decode(OfficialWarningsCache.self, from: data)
                if warn.map({ isExpired($0.fetchedAt) }) ?? true {
                    try? FileManager.default.removeItem(at: file)
                }
            } else {
                let forecast = try? JSONDecoder().decode(ModelForecast.self, from: data)
                // A file that can't be read is of no use either.
                if forecast.map({ isExpired($0.fetchedAt) }) ?? true {
                    try? FileManager.default.removeItem(at: file)
                }
            }
        }
    }

    private func file(for key: String) -> URL? {
        directory?.appendingPathComponent(key).appendingPathExtension("json")
    }

    private func readFromDisk(_ key: String) -> ModelForecast? {
        guard let file = file(for: key), let data = try? Data(contentsOf: file) else { return nil }
        return try? JSONDecoder().decode(ModelForecast.self, from: data)
    }

    private func readAirQualityFromDisk(_ key: String) -> AirQualityForecast? {
        guard let file = file(for: key), let data = try? Data(contentsOf: file) else { return nil }
        return try? JSONDecoder().decode(AirQualityForecast.self, from: data)
    }

    private func readWarningsFromDisk(_ key: String) -> OfficialWarningsCache? {
        guard let file = file(for: key), let data = try? Data(contentsOf: file) else { return nil }
        return try? JSONDecoder().decode(OfficialWarningsCache.self, from: data)
    }

    /// Lightweight on-disk cache footprint summary (zero network traffic).
    func diskStats() -> (fileCount: Int, totalBytes: Int64) {
        guard let directory else { return (memory.count, 0) }
        let keys: [URLResourceKey] = [.isRegularFileKey, .fileSizeKey]
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: keys)) ?? []
        var count = 0
        var bytes: Int64 = 0
        for file in files where file.pathExtension == "json" {
            guard let vals = try? file.resourceValues(forKeys: Set(keys)), vals.isRegularFile == true else { continue }
            count += 1
            bytes += Int64(vals.fileSize ?? 0)
        }
        return (count, bytes)
    }
}
