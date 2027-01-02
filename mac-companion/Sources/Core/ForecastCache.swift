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
    /// In-memory and disk bounds preventing unbounded growth on multi-week menu-bar sessions.
    static let maxMemoryForecasts = 64
    static let maxMemorySideCaches = 24
    static let maxDiskFiles = 200
    static let maxDiskBytes: Int64 = 25 * 1024 * 1024
    /// Single-file size ceiling (4 MB) preventing OOM when reading a corrupted cache file.
    static let maxSingleFileBytes = 4 * 1024 * 1024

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
            trimMemory(&airQualityMemory, limit: Self.maxMemorySideCaches) { $0.fetchedAt }
        }
        guard let forecast = airQualityMemory[key] else { return nil }
        let age = now.timeIntervalSince(forecast.fetchedAt)
        return Self.isReadable(age: age, maxAge: maxAge, freshFor: Self.airQualityFreshFor) ? forecast : nil
    }

    func storeAirQuality(_ forecast: AirQualityForecast, for key: String) {
        guard !forecast.points.isEmpty, forecast.fetchedAt.timeIntervalSince1970.isFinite else { return }
        airQualityMemory[key] = forecast
        trimMemory(&airQualityMemory, limit: Self.maxMemorySideCaches) { $0.fetchedAt }
        guard let file = file(for: key), let data = try? JSONEncoder().encode(forecast) else { return }
        try? data.write(to: file, options: .atomic)
        trimDiskBudgetIfNeeded()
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
            trimMemory(&warningsMemory, limit: Self.maxMemorySideCaches) { $0.fetchedAt }
        }
        guard let cached = warningsMemory[key] else { return nil }
        let age = now.timeIntervalSince(cached.fetchedAt)
        return Self.isReadable(age: age, maxAge: maxAge, freshFor: Self.officialWarningsFreshFor) ? cached : nil
    }

    func storeOfficialWarnings(_ cache: OfficialWarningsCache, for key: String) {
        guard cache.fetchedAt.timeIntervalSince1970.isFinite else { return }
        warningsMemory[key] = cache
        trimMemory(&warningsMemory, limit: Self.maxMemorySideCaches) { $0.fetchedAt }
        guard let file = file(for: key), let data = try? JSONEncoder().encode(cache) else { return }
        try? data.write(to: file, options: .atomic)
        trimDiskBudgetIfNeeded()
    }

    /// - Parameter maxAge: how old the forecast can be. A forecast fetched in the future is evicted and not trusted.
    func forecast(for key: String, maxAge: TimeInterval = ForecastCache.freshFor, now: Date = Date()) -> ModelForecast? {
        if memory[key] == nil, let stored = readFromDisk(key) {
            memory[key] = stored
            trimMemory(&memory, limit: Self.maxMemoryForecasts) { $0.fetchedAt }
        }
        guard let forecast = memory[key] else { return nil }
        let age = now.timeIntervalSince(forecast.fetchedAt)
        return Self.isReadable(age: age, maxAge: maxAge, freshFor: Self.freshFor) ? forecast : nil
    }

    /// What was stored a little after now, because the clock was corrected since, is not fresh but still good enough when
    /// the network is not there. From further in the future it is not used, but kept: the clock may be wrong right now.
    private static func isReadable(age: TimeInterval, maxAge: TimeInterval, freshFor: TimeInterval) -> Bool {
        if age < 0 { return maxAge > freshFor && age >= -RefreshRules.clockSkew }
        return age < maxAge
    }

    func remove(for key: String) {
        memory.removeValue(forKey: key)
        airQualityMemory.removeValue(forKey: key)
        warningsMemory.removeValue(forKey: key)
        if let file = file(for: key) {
            try? FileManager.default.removeItem(at: file)
        }
    }

    func removeModel(id modelID: String) {
        guard !modelID.isEmpty, modelID != "aq", modelID != "warn" else { return }
        memory = memory.filter { $0.value.modelID != modelID }
        guard let directory else { return }
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? []
        for file in files where file.pathExtension == "json"
            && Self.matchesModelKey(file.deletingPathExtension().lastPathComponent, modelID: modelID)
        {
            try? FileManager.default.removeItem(at: file)
        }
    }

    /// True when a cache file stem has the exact `<modelID>_<lat>_<lon>` shape for `modelID`,
    /// preventing prefix collisions (e.g. `"gfs"` vs `"gfs_seamless"`) or side-cache (`aq_`/`warn_`) deletion.
    static func matchesModelKey(_ stem: String, modelID: String) -> Bool {
        guard !modelID.isEmpty, modelID != "aq", modelID != "warn" else { return false }
        let prefix = "\(modelID)_"
        guard stem.hasPrefix(prefix) else { return false }
        let coords = stem.dropFirst(prefix.count).split(separator: "_", omittingEmptySubsequences: false)
        guard coords.count == 2,
              let lat = Double(coords[0]), let lon = Double(coords[1]),
              lat.isFinite, lon.isFinite
        else { return false }
        return true
    }

    func store(_ forecast: ModelForecast, for key: String) {
        guard !forecast.modelID.isEmpty, !forecast.points.isEmpty, forecast.fetchedAt.timeIntervalSince1970.isFinite else {
            return
        }
        memory[key] = forecast
        trimMemory(&memory, limit: Self.maxMemoryForecasts) { $0.fetchedAt }
        guard let file = file(for: key), let data = try? JSONEncoder().encode(forecast) else { return }
        try? data.write(to: file, options: .atomic)
        trimDiskBudgetIfNeeded()
    }

    /// Lightweight write-time disk budget check so rapid multi-city browsing never exceeds
    /// `maxDiskFiles` or `maxDiskBytes` between 6-hour full prunes.
    private func trimDiskBudgetIfNeeded() {
        guard let directory else { return }
        let keys: [URLResourceKey] = [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey]
        guard let files = try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: keys) else {
            return
        }
        var jsonFiles: [(url: URL, modified: Date, size: Int64)] = []
        var totalBytes: Int64 = 0
        for file in files where file.pathExtension == "json" {
            guard let vals = try? file.resourceValues(forKeys: Set(keys)), vals.isRegularFile == true else { continue }
            let size = Int64(vals.fileSize ?? 0)
            totalBytes += size
            jsonFiles.append((file, vals.contentModificationDate ?? .distantPast, size))
        }
        guard jsonFiles.count > Self.maxDiskFiles || totalBytes > Self.maxDiskBytes else { return }
        jsonFiles.sort { $0.modified < $1.modified }
        var remaining = jsonFiles.count
        for entry in jsonFiles {
            if remaining <= Self.maxDiskFiles && totalBytes <= Self.maxDiskBytes { break }
            try? FileManager.default.removeItem(at: entry.url)
            remaining -= 1
            totalBytes -= entry.size
        }
    }

    private func trimMemory<V>(_ cache: inout [String: V], limit: Int, date: (V) -> Date) {
        while cache.count > limit, let oldestKey = cache.min(by: { date($0.value) < date($1.value) })?.key {
            cache.removeValue(forKey: oldestKey)
        }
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

    /// Forgets forecasts that are too old to be of any use, removes orphan temporary or corrupt files,
    /// and trims disk cache to `maxDiskFiles` and `maxDiskBytes`.
    func removeAll(olderThan maxAge: TimeInterval, now: Date = Date()) {
        func isExpired(_ fetchedAt: Date) -> Bool {
            let age = now.timeIntervalSince(fetchedAt)
            return age < -RefreshRules.clockSkew || age >= maxAge
        }

        memory = memory.filter { !isExpired($0.value.fetchedAt) }
        airQualityMemory = airQualityMemory.filter { !isExpired($0.value.fetchedAt) }
        warningsMemory = warningsMemory.filter { !isExpired($0.value.fetchedAt) }
        guard let directory else { return }
        let keys: [URLResourceKey] = [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey]
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: keys)) ?? []
        var kept: [(url: URL, fetchedAt: Date, size: Int64)] = []
        var totalBytes: Int64 = 0

        for file in files {
            let vals = try? file.resourceValues(forKeys: Set(keys))
            if vals?.isRegularFile != true { continue }
            guard file.pathExtension == "json" else {
                // Clean up interrupted atomic write temporaries or stray files in the dedicated cache dir.
                try? FileManager.default.removeItem(at: file)
                continue
            }
            if let fileSize = vals?.fileSize, fileSize > Self.maxSingleFileBytes {
                try? FileManager.default.removeItem(at: file)
                continue
            }
            guard let data = try? Data(contentsOf: file) else {
                try? FileManager.default.removeItem(at: file)
                continue
            }
            let fetchedAt: Date?
            if file.lastPathComponent.hasPrefix("aq_") {
                if let decoded = try? JSONDecoder().decode(AirQualityForecast.self, from: data),
                   !decoded.points.isEmpty, decoded.fetchedAt.timeIntervalSince1970.isFinite {
                    fetchedAt = decoded.fetchedAt
                } else {
                    fetchedAt = nil
                }
            } else if file.lastPathComponent.hasPrefix("warn_") {
                if let decoded = try? JSONDecoder().decode(OfficialWarningsCache.self, from: data),
                   decoded.fetchedAt.timeIntervalSince1970.isFinite {
                    fetchedAt = decoded.fetchedAt
                } else {
                    fetchedAt = nil
                }
            } else {
                if let decoded = try? JSONDecoder().decode(ModelForecast.self, from: data),
                   !decoded.modelID.isEmpty, !decoded.points.isEmpty, decoded.fetchedAt.timeIntervalSince1970.isFinite {
                    fetchedAt = decoded.fetchedAt
                } else {
                    fetchedAt = nil
                }
            }
            guard let fetchedAt, !isExpired(fetchedAt) else {
                try? FileManager.default.removeItem(at: file)
                continue
            }
            let size = Int64(vals?.fileSize ?? data.count)
            totalBytes += size
            kept.append((file, fetchedAt, size))
        }

        if kept.count > Self.maxDiskFiles || totalBytes > Self.maxDiskBytes {
            kept.sort { $0.fetchedAt < $1.fetchedAt }
            var remainingCount = kept.count
            for entry in kept {
                if remainingCount <= Self.maxDiskFiles && totalBytes <= Self.maxDiskBytes { break }
                try? FileManager.default.removeItem(at: entry.url)
                remainingCount -= 1
                totalBytes -= entry.size
            }
        }
    }

    private func file(for key: String) -> URL? {
        directory?.appendingPathComponent(key).appendingPathExtension("json")
    }

    private func readBoundedData(from file: URL) -> Data? {
        // A file that is not there yet may be written right after this check. It must not be taken for a broken one.
        guard let size = try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize else { return nil }
        guard size <= Self.maxSingleFileBytes else {
            try? FileManager.default.removeItem(at: file)
            return nil
        }
        // A read that fails says nothing about the file: it can work the next time.
        guard let rawData = try? Data(contentsOf: file), rawData.count <= Self.maxSingleFileBytes else { return nil }
        return NetworkSecurity.stripUTF8BOM(rawData)
    }

    private func readFromDisk(_ key: String) -> ModelForecast? {
        guard let file = file(for: key), let data = readBoundedData(from: file) else { return nil }
        guard let decoded = try? JSONDecoder().decode(ModelForecast.self, from: data),
              !decoded.modelID.isEmpty, !decoded.points.isEmpty, decoded.fetchedAt.timeIntervalSince1970.isFinite else {
            try? FileManager.default.removeItem(at: file)
            return nil
        }
        return decoded
    }

    private func readAirQualityFromDisk(_ key: String) -> AirQualityForecast? {
        guard let file = file(for: key), let data = readBoundedData(from: file) else { return nil }
        guard let decoded = try? JSONDecoder().decode(AirQualityForecast.self, from: data),
              !decoded.points.isEmpty, decoded.fetchedAt.timeIntervalSince1970.isFinite else {
            try? FileManager.default.removeItem(at: file)
            return nil
        }
        return decoded
    }

    private func readWarningsFromDisk(_ key: String) -> OfficialWarningsCache? {
        guard let file = file(for: key), let data = readBoundedData(from: file) else { return nil }
        guard let decoded = try? JSONDecoder().decode(OfficialWarningsCache.self, from: data),
              decoded.fetchedAt.timeIntervalSince1970.isFinite else {
            try? FileManager.default.removeItem(at: file)
            return nil
        }
        return decoded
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
