// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// One file per place. Unlike forecasts, it can't be downloaded again, so it is not kept with the caches.
struct AccuracyStore: Sendable {
    /// Maximum number of per-place accuracy files retained on disk (least recently modified evicted first).
    static let maxStoredPlaces = 64
    /// Single-file size ceiling (4 MB) preventing OOM when reading a corrupted accuracy history file.
    static let maxSingleFileBytes = 4 * 1024 * 1024

    /// Nil keeps nothing: for tests and snapshots.
    let directory: URL?

    /// `~/Library/Application Support/SkysplitBar`
    static var defaultDirectory: URL? {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first?
            .appendingPathComponent("SkysplitBar")
    }

    /// About 10 km. Accuracy of models is the same in the whole city.
    /// Used for local on-disk macOS filenames (`accuracy_<lat>_<lon>.json`).
    static func key(latitude: Double, longitude: Double) -> String {
        // Avoids having both 0.0 and -0.0 and guards non-finite coordinates.
        func format(_ value: Double) -> String {
            let safe = value.isFinite ? value : 0
            return String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), (safe * 10).rounded() / 10 + 0)
        }
        return "\(format(latitude))_\(format(longitude))"
    }

    /// Cross-platform canonical wire coordinate key (`"%.2f,%.2f"`, POSIX/US locale) shared by Android, macOS,
    /// iOS, and Home Assistant (`-0.00 -> 0.00`, `-180.00 -> 180.00`, polar lon `0.00`).
    static func canonicalCoordKey(latitude: Double, longitude: Double) -> String {
        var lat = latitude.isFinite ? min(max(latitude, -90.0), 90.0) : 0.0
        var lon = longitude.isFinite ? longitude : 0.0
        while lon > 180.0 { lon -= 360.0 }
        while lon < -180.0 { lon += 360.0 }
        if abs(lat) < 0.005 { lat = 0.0 }
        if abs(lat) >= 89.995 {
            lon = 0.0
        } else if abs(lon) < 0.005 {
            lon = 0.0
        } else if abs(lon) >= 179.995 {
            lon = 180.0
        }
        let roundedLat = (lat * 100.0).rounded() / 100.0 + 0.0
        let roundedLon = (lon * 100.0).rounded() / 100.0 + 0.0
        let latText = String(format: "%.2f", locale: Locale(identifier: "en_US_POSIX"), roundedLat)
        let lonText = String(format: "%.2f", locale: Locale(identifier: "en_US_POSIX"), roundedLon)
        return "\(latText),\(lonText)"
    }

    /// Parses a canonical (`"40.42,-3.70"`) or legacy (`"40.4_-3.7"`) coordinate key.
    static func parseCoordKey(_ raw: String) -> (latitude: Double, longitude: Double)? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let sep: Character = trimmed.contains(",") ? "," : "_"
        let parts = trimmed.split(separator: sep, omittingEmptySubsequences: false)
        guard parts.count == 2,
              let lat = Double(parts[0].trimmingCharacters(in: .whitespaces)),
              let lon = Double(parts[1].trimmingCharacters(in: .whitespaces)),
              lat.isFinite, lon.isFinite,
              abs(lat) <= 90.0, abs(lon) <= 180.0 else {
            return nil
        }
        return (lat, lon)
    }

    /// Matches two coordinate keys by exact canonical equality or antimeridian/polar-safe proximity (`<= 0.05°`).
    static func coordKeysMatch(_ a: String, _ b: String, toleranceDegrees: Double = 0.05) -> Bool {
        let normA = a.trimmingCharacters(in: .whitespacesAndNewlines)
        let normB = b.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normA.isEmpty, !normB.isEmpty else { return false }
        if normA == normB { return true }
        guard let pa = parseCoordKey(normA), let pb = parseCoordKey(normB) else { return false }
        if canonicalCoordKey(latitude: pa.latitude, longitude: pa.longitude)
            == canonicalCoordKey(latitude: pb.latitude, longitude: pb.longitude) {
            return true
        }
        let dLat = abs(pa.latitude - pb.latitude)
        guard dLat <= toleranceDegrees else { return false }
        if abs(pa.latitude) >= 89.95 && abs(pb.latitude) >= 89.95 { return true }
        let rawDLon = abs(pa.longitude - pb.longitude)
        let dLon = min(rawDLon, 360.0 - rawDLon)
        return dLon <= toleranceDegrees
    }

    func read(_ key: String) -> AccuracyHistory {
        guard let file = file(for: key) else { return AccuracyHistory() }
        if let size = try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize,
           size > Self.maxSingleFileBytes {
            try? FileManager.default.removeItem(at: file)
            return AccuracyHistory()
        }
        guard let rawData = try? Data(contentsOf: file) else { return AccuracyHistory() }
        let data = NetworkSecurity.stripUTF8BOM(rawData)
        guard data.count <= Self.maxSingleFileBytes,
              let decoded = try? JSONDecoder().decode(AccuracyHistory.self, from: data) else {
            // Unparseable or oversized file: remove so it doesn't linger on disk.
            try? FileManager.default.removeItem(at: file)
            return AccuracyHistory()
        }
        return Self.sanitize(decoded)
    }

    /// Drops corrupt/non-finite entries, merges duplicate buckets, clamps counters, and enforces collection caps.
    static func sanitize(_ history: AccuracyHistory) -> AccuracyHistory {
        var cleanPending: [ForecastSnapshot] = []
        cleanPending.reserveCapacity(min(history.pending.count, AccuracyEngine.maxPendingSnapshots))
        var seenPending: Set<String> = []
        for snap in history.pending {
            guard !snap.modelID.isEmpty,
                  snap.leadHours > 0,
                  snap.targetTime.timeIntervalSince1970.isFinite,
                  snap.rainStart.timeIntervalSince1970.isFinite else { continue }
            var copy = snap
            copy.rainHours = min(max(snap.rainHours, 1), AccuracyEngine.maxSnapshotRainHours)
            if let t = copy.temperature, (!t.isFinite || !(-95.0...65.0).contains(t)) { copy.temperature = nil }
            if let w = copy.windSpeed, (!w.isFinite || !(0.0...120.0).contains(w)) { copy.windSpeed = nil }
            if let p = copy.precipitation, (!p.isFinite || !(0.0...500.0).contains(p)) { copy.precipitation = nil }
            if copy.temperature == nil && copy.windSpeed == nil && copy.precipitation == nil { continue }
            let dedupKey = "\(copy.modelID)|\(copy.leadHours)|\(Int64(copy.targetTime.timeIntervalSince1970.rounded()))"
            guard seenPending.insert(dedupKey).inserted else { continue }
            cleanPending.append(copy)
            if cleanPending.count >= AccuracyEngine.maxPendingSnapshots { break }
        }

        var cleanBuckets: [AccuracyBucket] = []
        var bucketIndexByKey: [String: Int] = [:]
        cleanBuckets.reserveCapacity(min(history.buckets.count, AccuracyEngine.maxBuckets))
        for bucket in history.buckets {
            guard !bucket.modelID.isEmpty,
                  bucket.leadHours > 0,
                  bucket.sampleCount > 0,
                  bucket.temperatureCount >= 0,
                  bucket.windCount >= 0,
                  bucket.rainCount >= 0,
                  bucket.rainHits >= 0,
                  bucket.relativeCount >= 0,
                  bucket.rainFalseAlarms >= 0,
                  bucket.temperatureRelativeCount >= 0,
                  bucket.rainRelativeCount >= 0,
                  bucket.windRelativeCount >= 0,
                  bucket.temperatureErrorSum.isFinite,
                  bucket.windErrorSum.isFinite,
                  bucket.relativeScoreSum.isFinite,
                  bucket.temperatureBiasSum.isFinite,
                  bucket.windBiasSum.isFinite,
                  bucket.temperatureErrorSum >= 0,
                  bucket.windErrorSum >= 0,
                  bucket.temperatureRelativeSum.isFinite,
                  bucket.rainRelativeSum.isFinite,
                  bucket.windRelativeSum.isFinite else { continue }
            var copy = bucket
            copy.verifiedHoursMask &= AccuracyBucket.validHoursMask
            copy.rainHits = min(max(copy.rainHits, 0), copy.rainCount)
            copy.rainFalseAlarms = min(max(copy.rainFalseAlarms, 0), max(copy.rainCount - copy.rainHits, 0))
            if abs(copy.temperatureBiasSum) > copy.temperatureErrorSum {
                copy.temperatureBiasSum = min(max(copy.temperatureBiasSum, -copy.temperatureErrorSum), copy.temperatureErrorSum)
            }
            if abs(copy.windBiasSum) > copy.windErrorSum {
                copy.windBiasSum = min(max(copy.windBiasSum, -copy.windErrorSum), copy.windErrorSum)
            }
            let bKey = "\(copy.modelID)|\(copy.day)|\(copy.leadHours)"
            if let existingIdx = bucketIndexByKey[bKey] {
                cleanBuckets[existingIdx] = cleanBuckets[existingIdx] + copy
            } else if cleanBuckets.count < AccuracyEngine.maxBuckets {
                bucketIndexByKey[bKey] = cleanBuckets.count
                cleanBuckets.append(copy)
            }
        }
        return AccuracyHistory(pending: cleanPending, buckets: cleanBuckets)
    }

    /// When there is no space left, the history is still in memory.
    func write(_ history: AccuracyHistory, for key: String) {
        guard let directory, let file = file(for: key), let data = try? JSONEncoder().encode(history) else { return }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        // Atomic: never a truncated file if the app is quit in the meantime.
        try? data.write(to: file, options: .atomic)
    }

    /// Removes places for which nothing happened for so long that everything in the file is outdated,
    /// deletes orphan temporary / unreadable files, and caps total retained places.
    func prune(now: Date = Date()) {
        guard let directory else { return }
        let keys: [URLResourceKey] = [.contentModificationDateKey, .isRegularFileKey, .fileSizeKey]
        let files = (try? FileManager.default.contentsOfDirectory(
            at: directory, includingPropertiesForKeys: keys
        )) ?? []
        let maxAge = Double(AccuracyEngine.windowInDays) * 24 * secondsPerHour
        var kept: [(url: URL, modified: Date)] = []

        for file in files where file.lastPathComponent.hasPrefix(Self.prefix) {
            let vals = try? file.resourceValues(forKeys: Set(keys))
            if vals?.isRegularFile != true { continue }
            if file.pathExtension == "tmp" {
                try? FileManager.default.removeItem(at: file)
                continue
            }
            guard file.pathExtension == "json" else { continue }
            let modified = vals?.contentModificationDate ?? .distantPast
            let fileSize = vals?.fileSize ?? 0
            if fileSize == 0 || now.timeIntervalSince(modified) > maxAge {
                try? FileManager.default.removeItem(at: file)
                continue
            }
            kept.append((file, modified))
        }

        if kept.count > Self.maxStoredPlaces {
            let sorted = kept.sorted { $0.modified < $1.modified }
            for victim in sorted.prefix(kept.count - Self.maxStoredPlaces) {
                try? FileManager.default.removeItem(at: victim.url)
            }
        }
    }

    private static let prefix = "accuracy_"

    func diskStats() -> (fileCount: Int, totalBytes: Int64) {
        guard let directory else { return (0, 0) }
        let keys: [URLResourceKey] = [.isRegularFileKey, .fileSizeKey]
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: keys)) ?? []
        var count = 0
        var bytes: Int64 = 0
        for file in files where file.lastPathComponent.hasPrefix(Self.prefix) && file.pathExtension == "json" {
            guard let vals = try? file.resourceValues(forKeys: Set(keys)), vals.isRegularFile == true else { continue }
            count += 1
            bytes += Int64(vals.fileSize ?? 0)
        }
        return (count, bytes)
    }

    private func file(for key: String) -> URL? {
        directory?.appendingPathComponent(Self.prefix + key).appendingPathExtension("json")
    }
}
