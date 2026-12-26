// SPDX-License-Identifier: LGPL-3.0-only
import CryptoKit
import Foundation

/// Tiles kept on the disk, so that the map is there at once when coming back, and servers are not asked for the same
/// images again. Each tile is only valid for the time given when saving it, and the least recently used ones are
/// removed when there are too many of them.
///
/// It never fails: a tile that can't be read or written is only a tile that is not there.
final class TileDiskCache: @unchecked Sendable {
    static let directoryName = "radar_tiles"
    static let defaultMaxSize = 20 * 1024 * 1024

    /// The map hardly changes, and OpenStreetMap asks for its tiles to be kept.
    static let mapTimeToLive: TimeInterval = 7 * 24 * 3600
    /// Enough to come back to the map or to play the animation again. Images of the radar are replaced by new ones
    /// all the time, so keeping them longer would only fill the disk.
    static let radarTimeToLive: TimeInterval = 20 * 60

    private static let fileExtension = "tile"
    private static let temporaryExtension = "tmp"

    private struct Entry {
        let name: String
        let file: URL
        let size: Int
        /// In seconds since 1970, as written in the name of the file.
        let savedAt: Int
        let timeToLive: Int
        /// Grows each time the tile is used.
        var rank: Int

        /// If it was saved in the future, the clock changed and nothing can be said about its age.
        func isExpired(_ now: Int) -> Bool {
            now < savedAt || now - savedAt >= timeToLive
        }
    }

    private let directory: URL
    private let maxSize: Int
    private let validateRasterImages: Bool
    private let clock: @Sendable () -> Date
    private let lock = NSLock()
    private var entries: [String: Entry] = [:]
    private var isLoaded = false
    private var totalSize = 0
    private var lastRank = 0

    /// - Parameters:
    ///   - directory: must not be used for anything else.
    ///   - maxSize: in bytes.
    ///   - validateRasterImages: when true, rejects non-PNG/JPEG/WebP writes and purges corrupt files on read.
    init(
        directory: URL,
        maxSize: Int = TileDiskCache.defaultMaxSize,
        validateRasterImages: Bool = false,
        clock: @escaping @Sendable () -> Date = { Date() }
    ) {
        self.directory = directory
        self.maxSize = maxSize
        self.validateRasterImages = validateRasterImages
        self.clock = clock
    }

    /// In bytes.
    var size: Int {
        locked {
            load()
            return totalSize
        }
    }

    var count: Int {
        locked {
            load()
            return entries.count
        }
    }

    /// - Returns: nil if it's not there, or no longer valid.
    func data(for key: String) -> Data? {
        locked {
            load()
            let name = Self.name(of: key)
            guard var entry = entries[name] else { return nil }
            let now = clock()
            if entry.isExpired(Self.seconds(now)) {
                delete(name)
                return nil
            }
            guard let data = try? Data(contentsOf: entry.file) else {
                delete(name)
                return nil
            }
            if validateRasterImages && !NetworkSecurity.isValidRasterImage(data) {
                delete(name)
                return nil
            }
            lastRank += 1
            entry.rank = lastRank
            entries[name] = entry
            // Files are sorted by this date when starting again.
            try? FileManager.default.setAttributes([.modificationDate: now], ofItemAtPath: entry.file.path)
            return data
        }
    }

    /// Reads cached tile bytes only when they pass PNG/JPEG/WebP magic-byte validation,
    /// purging any corrupt or captive-portal HTML file found on disk.
    func rasterData(for key: String) -> Data? {
        guard let bytes = data(for: key) else { return nil }
        guard NetworkSecurity.isValidRasterImage(bytes) else {
            remove(key)
            return nil
        }
        return bytes
    }

    /// Stores tile bytes only when they pass PNG/JPEG/WebP magic-byte validation so captive-portal
    /// HTML or corrupt responses can never pollute the disk cache.
    @discardableResult
    func storeRasterTile(_ data: Data, for key: String, timeToLive: TimeInterval) -> Bool {
        guard NetworkSecurity.isValidRasterImage(data) else { return false }
        store(data, for: key, timeToLive: timeToLive)
        return true
    }

    func store(_ data: Data, for key: String, timeToLive: TimeInterval) {
        if validateRasterImages && !NetworkSecurity.isValidRasterImage(data) { return }
        locked {
            load()
            let name = Self.name(of: key)
            delete(name)
            guard timeToLive.isFinite, timeToLive > 0 else { return }
            let lifetime = Int(min(timeToLive, 365 * 24 * 3600))
            guard data.count <= maxSize, lifetime > 0 else { return }

            let now = clock()
            let savedAt = Self.seconds(now)
            let file = directory
                .appendingPathComponent("\(name)_\(String(savedAt, radix: 36))_\(String(lifetime, radix: 36))")
                .appendingPathExtension(Self.fileExtension)
            // Never a half-written tile, even if the app is killed in the meantime.
            let temporary = directory.appendingPathComponent(name).appendingPathExtension(Self.temporaryExtension)
            let files = FileManager.default
            do {
                try files.createDirectory(at: directory, withIntermediateDirectories: true)
                try data.write(to: temporary)
                try files.moveItem(at: temporary, to: file)
                try? files.setAttributes([.modificationDate: now], ofItemAtPath: file.path)
            } catch {
                try? files.removeItem(at: temporary)
                try? files.removeItem(at: file)
                return
            }
            lastRank += 1
            add(Entry(name: name, file: file, size: data.count, savedAt: savedAt, timeToLive: lifetime, rank: lastRank))
            trim(savedAt)
        }
    }

    func remove(_ key: String) {
        locked {
            load()
            delete(Self.name(of: key))
        }
    }

    /// Removes all cached map and radar tiles (plus any interrupted `.tmp` files) from disk cleanly.
    func clearAll() {
        locked {
            load()
            for name in Array(entries.keys) {
                delete(name)
            }
            totalSize = 0
            let files = FileManager.default
            let leftover = (try? files.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.isRegularFileKey])) ?? []
            for file in leftover where file.pathExtension == Self.fileExtension || file.pathExtension == Self.temporaryExtension {
                let isRegular = (try? file.resourceValues(forKeys: [.isRegularFileKey]))?.isRegularFile == true
                if isRegular {
                    try? files.removeItem(at: file)
                }
            }
        }
    }

    private func locked<T>(_ body: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return body()
    }

    /// Reads what previous launches left.
    private func load() {
        if isLoaded { return }
        isLoaded = true
        let now = Self.seconds(clock())
        let files = FileManager.default
        let keys: [URLResourceKey] = [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey]
        let found = (try? files.contentsOfDirectory(at: directory, includingPropertiesForKeys: keys)) ?? []

        var parsed: [(entry: Entry, usedAt: Date)] = []
        for file in found {
            guard let values = try? file.resourceValues(forKeys: Set(keys)), values.isRegularFile == true else { continue }
            if file.pathExtension == Self.temporaryExtension {
                // Writing it was interrupted.
                try? files.removeItem(at: file)
            } else if file.pathExtension == Self.fileExtension {
                if let entry = Self.parse(file, size: values.fileSize ?? 0), !entry.isExpired(now) {
                    parsed.append((entry, values.contentModificationDate ?? .distantPast))
                } else {
                    try? files.removeItem(at: file)
                }
            }
        }
        parsed.sort { $0.usedAt != $1.usedAt ? $0.usedAt < $1.usedAt : $0.entry.name < $1.entry.name }
        for (entry, _) in parsed {
            var entry = entry
            lastRank += 1
            entry.rank = lastRank
            if let existing = entries[entry.name] {
                // Two files for the same tile: the previous one could not be deleted.
                if existing.savedAt >= entry.savedAt {
                    try? files.removeItem(at: entry.file)
                    continue
                }
                delete(existing.name)
            }
            add(entry)
        }
        trim(now)
    }

    private static func parse(_ file: URL, size: Int) -> Entry? {
        let parts = file.deletingPathExtension().lastPathComponent.split(separator: "_", omittingEmptySubsequences: false)
        guard parts.count == 3, !parts[0].isEmpty,
              let savedAt = Int(parts[1], radix: 36), let timeToLive = Int(parts[2], radix: 36) else { return nil }
        return Entry(name: String(parts[0]), file: file, size: size, savedAt: savedAt, timeToLive: timeToLive, rank: 0)
    }

    private func trim(_ now: Int) {
        if totalSize <= maxSize { return }
        // Rather those that can't be used anymore.
        for entry in entries.values where entry.isExpired(now) {
            delete(entry.name)
        }
        while totalSize > maxSize, let oldest = entries.values.min(by: { $0.rank < $1.rank }) {
            delete(oldest.name)
        }
    }

    private func add(_ entry: Entry) {
        entries[entry.name] = entry
        totalSize += entry.size
    }

    private func delete(_ name: String) {
        guard let entry = entries.removeValue(forKey: name) else { return }
        totalSize -= entry.size
        try? FileManager.default.removeItem(at: entry.file)
    }

    private static func seconds(_ date: Date) -> Int {
        let raw = date.timeIntervalSince1970
        guard raw.isFinite else { return 0 }
        return Int(raw.rounded(.down))
    }

    /// Addresses are too long, and have characters that are not allowed in the name of a file.
    private static func name(of key: String) -> String {
        SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}
