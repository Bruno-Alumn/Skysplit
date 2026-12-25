// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Keeps forecasts in memory and on disk, so that reopening the app or switching back to a city costs no request.
actor ForecastCache {
    /// Models are updated every hour at best: asking more often only gets the same answer.
    static let freshFor: TimeInterval = 15 * 60
    /// Cached forecasts remain readable offline and for multi-city glance previews up to 6 hours.
    static let offlineReadableFor: TimeInterval = 6 * 3600

    private var memory: [String: ModelForecast] = [:]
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
        func isExpired(_ forecast: ModelForecast) -> Bool {
            now.timeIntervalSince(forecast.fetchedAt) >= maxAge
        }

        memory = memory.filter { !isExpired($0.value) }
        guard let directory else { return }
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? []
        for file in files where file.pathExtension == "json" {
            let forecast = (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode(ModelForecast.self, from: $0) }
            // A file that can't be read is of no use either.
            if forecast.map(isExpired) ?? true {
                try? FileManager.default.removeItem(at: file)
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
}
