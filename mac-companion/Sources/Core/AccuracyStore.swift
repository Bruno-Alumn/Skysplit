// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// One file per place. Unlike forecasts, it can't be downloaded again, so it is not kept with the caches.
struct AccuracyStore: Sendable {
    /// Nil keeps nothing: for tests and snapshots.
    let directory: URL?

    /// `~/Library/Application Support/SkysplitBar`
    static var defaultDirectory: URL? {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first?
            .appendingPathComponent("SkysplitBar")
    }

    /// About 10 km. Accuracy of models is the same in the whole city.
    static func key(latitude: Double, longitude: Double) -> String {
        // Avoids having both 0.0 and -0.0.
        func format(_ value: Double) -> String {
            String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), (value * 10).rounded() / 10 + 0)
        }
        return "\(format(latitude))_\(format(longitude))"
    }

    func read(_ key: String) -> AccuracyHistory {
        guard let file = file(for: key), let data = try? Data(contentsOf: file) else { return AccuracyHistory() }
        return (try? JSONDecoder().decode(AccuracyHistory.self, from: data)) ?? AccuracyHistory()
    }

    /// When there is no space left, the history is still in memory.
    func write(_ history: AccuracyHistory, for key: String) {
        guard let directory, let file = file(for: key), let data = try? JSONEncoder().encode(history) else { return }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        // Atomic: never a truncated file if the app is quit in the meantime.
        try? data.write(to: file, options: .atomic)
    }

    /// Removes places for which nothing happened for so long that everything in the file is outdated.
    func prune(now: Date = Date()) {
        guard let directory else { return }
        let files = (try? FileManager.default.contentsOfDirectory(
            at: directory, includingPropertiesForKeys: [.contentModificationDateKey]
        )) ?? []
        let maxAge = Double(AccuracyEngine.windowInDays) * 24 * secondsPerHour
        for file in files where file.lastPathComponent.hasPrefix(Self.prefix) && file.pathExtension == "json" {
            let modified = (try? file.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate
            if let modified, now.timeIntervalSince(modified) > maxAge {
                try? FileManager.default.removeItem(at: file)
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
