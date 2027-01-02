// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Tile of a slippy map ("XYZ"). (0, 0) is the north-west one.
struct TileID: Hashable, Sendable {
    let zoom: Int
    let x: Int
    let y: Int
}

/// Position on the map in Web Mercator, from 0 to 1 whatever the zoom is. (0, 0) is the north-west corner.
struct WorldPoint: Equatable, Sendable {
    /// The map is a square, so it doesn't go up to the poles.
    static let maxLatitude = 85.05112877980659

    var x: Double
    var y: Double

    init(x: Double, y: Double) {
        self.x = x
        self.y = y
    }

    init(latitude: Double, longitude: Double) {
        let safeLat = latitude.isFinite ? latitude : 0
        let safeLon = longitude.isFinite ? longitude : 0
        let radians = min(max(safeLat, -Self.maxLatitude), Self.maxLatitude) * .pi / 180
        x = positiveRemainder((safeLon + 180) / 360, 1)
        y = min(max((1 - asinh(tan(radians)) / .pi) / 2, 0), 1)
    }

    static let minTileZoom = 0
    static let maxTileZoom = 22

    var latitude: Double {
        guard y.isFinite else { return 0 }
        let clampedY = min(max(y, 0), 1)
        let lat = atan(sinh(.pi * (1 - 2 * clampedY))) * 180 / .pi
        return min(max(lat, -Self.maxLatitude), Self.maxLatitude)
    }

    var longitude: Double {
        guard x.isFinite else { return 0 }
        return positiveRemainder(x, 1) * 360 - 180
    }

    func tile(zoom: Int) -> TileID {
        let safeZoom = min(max(zoom, Self.minTileZoom), Self.maxTileZoom)
        let count = 1 << safeZoom
        let wrappedX = x.isFinite ? positiveRemainder(x, 1) : 0.5
        let clampedY = y.isFinite ? min(max(y, 0), 1) : 0.5
        let rawX = Int((wrappedX * Double(count)).rounded(.down))
        let tx = ((rawX % count) + count) % count
        let ty = min(max(Int((clampedY * Double(count)).rounded(.down)), 0), count - 1)
        return TileID(zoom: safeZoom, x: tx, y: ty)
    }

    /// Tile and exact pixel offset inside a `tileSize x tileSize` radar tile at `zoom`.
    func tilePixel(zoom: Int, tileSize: Int = RadarTimeline.tileSize) -> (tile: TileID, x: Int, y: Int) {
        let safeZoom = min(max(zoom, Self.minTileZoom), Self.maxTileZoom)
        let safeTileSize = max(tileSize, 1)
        let count = 1 << safeZoom
        let wrappedX = x.isFinite ? positiveRemainder(x, 1) : 0.5
        let clampedY = y.isFinite ? min(max(y, 0), 1) : 0.5
        let fx = wrappedX * Double(count)
        let fy = clampedY * Double(count)
        let rawX = Int(fx.rounded(.down))
        let tx = ((rawX % count) + count) % count
        let ty = min(max(Int(fy.rounded(.down)), 0), count - 1)
        let px = min(max(Int(((fx - Double(rawX)) * Double(safeTileSize)).rounded(.down)), 0), safeTileSize - 1)
        let py = min(max(Int(((fy - Double(ty)) * Double(safeTileSize)).rounded(.down)), 0), safeTileSize - 1)
        return (TileID(zoom: safeZoom, x: tx, y: ty), px, py)
    }
}

/// Tile to display, with its position in the view in points.
struct VisibleTile: Equatable, Sendable {
    let id: TileID
    let left: Double
    let top: Double
    let size: Double
}

/// What is displayed on the map. Same math as Skysplit for Android.
struct RadarCamera: Equatable, Sendable {
    static let minZoom = 3.0
    static let maxZoom = 11.0
    static let defaultZoom = 7.0
    private static let epsilon = 1e-9

    var center: WorldPoint
    /// Can be anything between two levels of tiles.
    var zoom: Double

    /// Size of the whole world in points.
    ///
    /// - Parameter tileSize: size of a tile in points when `zoom` is the one of the tile.
    private func worldSize(_ tileSize: Double) -> Double {
        tileSize * pow(2, zoom)
    }

    /// Position in the view in points, relative to the center of the map.
    func offset(of point: WorldPoint, tileSize: Double) -> (x: Double, y: Double) {
        guard center.x.isFinite, center.y.isFinite, point.x.isFinite, point.y.isFinite,
              zoom.isFinite, tileSize.isFinite, tileSize > 0 else {
            return (0, 0)
        }
        let worldSize = worldSize(tileSize)
        guard worldSize.isFinite, worldSize > 0 else { return (0, 0) }
        // The shortest way may be through the 180th meridian.
        let dx = positiveRemainder(point.x - center.x + 0.5, 1) - 0.5
        return (dx * worldSize, (point.y - center.y) * worldSize)
    }

    /// Moves the map, as if it was dragged by these numbers of points.
    func panned(byX dx: Double, y dy: Double, tileSize: Double) -> RadarCamera {
        guard center.x.isFinite, center.y.isFinite, zoom.isFinite,
              dx.isFinite, dy.isFinite, tileSize.isFinite, tileSize > 0 else { return self }
        let worldSize = worldSize(tileSize)
        guard worldSize.isFinite, worldSize > 0 else { return self }
        return RadarCamera(
            center: WorldPoint(
                x: positiveRemainder(center.x - dx / worldSize, 1),
                y: min(max(center.y - dy / worldSize, 0), 1)
            ),
            zoom: zoom
        )
    }

    /// What is displayed at this position, in points relative to the center of the map. The opposite of `offset`.
    func point(atX offsetX: Double, y offsetY: Double, tileSize: Double) -> WorldPoint {
        guard center.x.isFinite, center.y.isFinite, zoom.isFinite,
              offsetX.isFinite, offsetY.isFinite, tileSize.isFinite, tileSize > 0 else {
            return WorldPoint(
                x: center.x.isFinite ? positiveRemainder(center.x, 1) : 0.5,
                y: center.y.isFinite ? min(max(center.y, 0), 1) : 0.5
            )
        }
        let worldSize = worldSize(tileSize)
        guard worldSize.isFinite, worldSize > 0 else { return center }
        return WorldPoint(
            x: positiveRemainder(center.x + offsetX / worldSize, 1),
            y: min(max(center.y + offsetY / worldSize, 0), 1)
        )
    }

    /// Whether `point` is in the middle of the map, give or take `tolerance` points.
    func isCentered(on point: WorldPoint, tileSize: Double, tolerance: Double = 1) -> Bool {
        let offset = offset(of: point, tileSize: tileSize)
        return hypot(offset.x, offset.y) <= tolerance
    }

    /// What is at (`focusX`, `focusY`), relative to the center of the map, stays there.
    func zoomed(by factor: Double, focusX: Double = 0, focusY: Double = 0, tileSize: Double) -> RadarCamera {
        guard factor.isFinite, factor > 0 else { return self }
        let baseZoom = zoom.isFinite ? zoom : Self.defaultZoom
        return zoomed(to: baseZoom + log2(factor), focusX: focusX, focusY: focusY, tileSize: tileSize)
    }

    func zoomed(to targetZoom: Double, focusX: Double = 0, focusY: Double = 0, tileSize: Double) -> RadarCamera {
        guard targetZoom.isFinite, focusX.isFinite, focusY.isFinite, tileSize.isFinite, tileSize > 0 else { return self }
        let safeCurrentZoom = zoom.isFinite ? min(max(zoom, Self.minZoom), Self.maxZoom) : Self.defaultZoom
        let safeCenter = WorldPoint(
            x: center.x.isFinite ? positiveRemainder(center.x, 1) : 0.5,
            y: center.y.isFinite ? min(max(center.y, 0), 1) : 0.5
        )
        let newZoom = min(max(targetZoom, Self.minZoom), Self.maxZoom)
        // The scale really applied, once limited.
        let scale = pow(2, newZoom - safeCurrentZoom)
        return RadarCamera(center: safeCenter, zoom: newZoom)
            .panned(byX: focusX * (1 - scale), y: focusY * (1 - scale), tileSize: tileSize)
    }

    /// Tiles needed to fill a map of `width` × `height` points, the closest to the center first.
    func visibleTiles(tileZoom: Int, width: Double, height: Double, tileSize: Double) -> [VisibleTile] {
        guard center.x.isFinite, center.y.isFinite, zoom.isFinite,
              width.isFinite, height.isFinite, tileSize.isFinite,
              width > 0, height > 0, tileSize > 0, tileZoom >= 0, tileZoom <= 22 else { return [] }
        let count = 1 << tileZoom
        let size = worldSize(tileSize) / Double(count)
        guard size.isFinite, size > 0 else { return [] }
        let originX = width / 2 - center.x * Double(count) * size
        let originY = height / 2 - center.y * Double(count) * size
        let firstColumn = Int((-originX / size).rounded(.down))
        let lastColumn = Int(((width - originX) / size - Self.epsilon).rounded(.down))
        let firstRow = Int((-originY / size).rounded(.down))
        let lastRow = Int(((height - originY) / size - Self.epsilon).rounded(.down))
        guard firstColumn <= lastColumn, firstRow <= lastRow else { return [] }

        var tiles: [VisibleTile] = []
        // Nothing beyond the poles, whereas the world goes on to the east and to the west.
        for row in firstRow...lastRow where (0..<count).contains(row) {
            for column in firstColumn...lastColumn {
                tiles.append(VisibleTile(
                    id: TileID(zoom: tileZoom, x: ((column % count) + count) % count, y: row),
                    left: originX + Double(column) * size,
                    top: originY + Double(row) * size,
                    size: size
                ))
            }
        }
        func distance(_ tile: VisibleTile) -> Double {
            hypot(tile.left + size / 2 - width / 2, tile.top + size / 2 - height / 2)
        }
        return tiles.sorted { distance($0) < distance($1) }
    }

    /// Highest level of tiles for which the map never needs more than `maxTiles` of them.
    func tileZoom(maxZoom: Int, maxTiles: Int, width: Double, height: Double, tileSize: Double) -> Int {
        guard width.isFinite, height.isFinite, tileSize.isFinite,
              width > 0, height > 0, tileSize > 0, maxTiles > 0 else { return 0 }
        var tileZoom = min(maxZoom, Int(Self.maxZoom))
        while tileZoom >= 1 {
            let size = worldSize(tileSize) / Double(1 << tileZoom)
            guard size.isFinite, size > 0 else { return 0 }
            let columns = Int((width / size).rounded(.down)) + 2
            let rows = Int((height / size).rounded(.down)) + 2
            if columns * rows <= maxTiles { return tileZoom }
            tileZoom -= 1
        }
        return 0
    }
}

/// Image of the rain at a given time, for the whole world.
struct RadarFrame: Equatable, Sendable {
    let time: Date
    let path: String
    /// True for RainViewer nowcast/forecast frames beyond the latest observed radar scan.
    let isForecast: Bool

    init(time: Date, path: String, isForecast: Bool = false) {
        self.time = time
        self.path = path
        self.isForecast = isForecast
    }
}

/// Images of the last two hours plus optional RainViewer nowcast/forecast frames.
struct RadarTimeline: Equatable, Sendable {
    /// Beyond that, the server returns an image saying that it's not supported.
    static let maxTileZoom = 7
    static let tileSize = 512
    /// "Universal Blue", the only one that is still available.
    private static let colorScheme = 2
    /// Smoothed, and with snow.
    private static let options = "1_1"
    private static let maxLiveAge: TimeInterval = 25 * 60
    /// Manifest age past which RainViewer frames are considered expired and require an automatic refresh (parity with Android).
    static let maxExpiredAge: TimeInterval = 30 * 60

    let host: String
    /// From the oldest to the newest, deduplicated by timestamp (past strictly before forecast).
    let frames: [RadarFrame]

    init(host: String, frames: [RadarFrame]) {
        self.host = host
        self.frames = Self.normalizeFrames(frames)
    }

    /// Validates paths and timestamps, sorts ascending by timestamp, deduplicates preferring past over forecast,
    /// and removes any forecast frame at or before the latest past scan.
    static func normalizeFrames(_ rawFrames: [RadarFrame]) -> [RadarFrame] {
        var pastByTime: [Int64: RadarFrame] = [:]
        var forecastByTime: [Int64: RadarFrame] = [:]
        for frame in rawFrames {
            let epoch = frame.time.timeIntervalSince1970
            guard epoch.isFinite, epoch >= 0, isSafeFramePath(frame.path) else { continue }
            let key = Int64(epoch.rounded())
            if frame.isForecast {
                if forecastByTime[key] == nil {
                    forecastByTime[key] = frame
                }
            } else if pastByTime[key] == nil {
                pastByTime[key] = frame
            }
        }
        let past = pastByTime.keys.sorted().compactMap { pastByTime[$0] }
        let latestPastKey = pastByTime.keys.max()
        let forecast = forecastByTime.keys.sorted().compactMap { key -> RadarFrame? in
            guard pastByTime[key] == nil else { return nil }
            if let latestPastKey, key <= latestPastKey { return nil }
            return forecastByTime[key]
        }
        return past + forecast
    }

    static func isSafeFramePath(_ path: String) -> Bool {
        guard path.hasPrefix("/"),
              path.count > 1,
              !path.hasPrefix("//"),
              path.count <= 256,
              !path.contains(".."),
              !path.contains("\\"),
              !path.contains("?"),
              !path.contains("#"),
              !path.unicodeScalars.contains(where: {
                  CharacterSet.whitespacesAndNewlines.contains($0) || CharacterSet.controlCharacters.contains($0)
              })
        else { return false }
        return true
    }

    /// Safe indexed lookup returning nil when `frames` is empty.
    func frame(at index: Int) -> RadarFrame? {
        guard !frames.isEmpty else { return nil }
        let clamped = min(max(index, 0), latestIndex)
        return frames[clamped]
    }

    /// Safely clamps a frame index into `0...latestIndex` (or `0` when empty).
    func clampedIndex(_ index: Int) -> Int {
        guard !frames.isEmpty else { return 0 }
        return min(max(index, 0), latestIndex)
    }

    /// Resolves the active frame index across a manifest refresh without out-of-bounds traps:
    /// stays on `latestPastIndex` ("Now") when previously on Now and not playing, preserves the timestamp otherwise,
    /// and clamps cleanly for 0/1-frame manifests.
    static func resolvedFrameIndex(
        previousTimeline: RadarTimeline?,
        previousIndex: Int,
        newTimeline: RadarTimeline,
        isPlaying: Bool = false
    ) -> Int {
        guard !newTimeline.frames.isEmpty else { return 0 }
        guard let previousTimeline, !previousTimeline.frames.isEmpty else {
            return newTimeline.latestPastIndex
        }
        let safePrev = previousTimeline.clampedIndex(previousIndex)
        let wasLatestPast = safePrev == previousTimeline.latestPastIndex
        // Playback comes to the new one by itself, once it has loaded.
        if wasLatestPast, !isPlaying {
            return newTimeline.latestPastIndex
        }
        let shownTime = previousTimeline.frames[safePrev].time
        let matched = newTimeline.frames.firstIndex { $0.time >= shownTime } ?? newTimeline.latestPastIndex
        return newTimeline.clampedIndex(matched)
    }

    /// Last frame in the timeline (equals `0` when empty, `latestPastIndex` when no forecast frames exist).
    var latestIndex: Int { max(frames.count - 1, 0) }

    /// Index of the most recent observed ("Now") radar scan, or 0 if only forecast frames exist or empty.
    var latestPastIndex: Int {
        frames.lastIndex(where: { !$0.isForecast }) ?? 0
    }

    var hasForecast: Bool {
        frames.contains(where: \.isForecast)
    }

    var forecastHorizonMinutes: Int {
        guard hasForecast else { return 0 }
        return max(offsetInMinutes(latestIndex), 0)
    }

    /// Minutes relative to the latest observed scan: negative for past, 0 for Now, positive for forecast.
    func offsetInMinutes(_ index: Int) -> Int {
        guard !frames.isEmpty, frames.indices.contains(latestPastIndex) else { return 0 }
        let clamped = clampedIndex(index)
        let deltaMinutes = frames[clamped].time.timeIntervalSince(frames[latestPastIndex].time) / 60
        guard deltaMinutes.isFinite else { return 0 }
        let bounded = min(max(deltaMinutes, -525_600), 525_600)
        return Int(bounded.rounded())
    }

    /// Human-readable relative timestamp label ("Now", "40 min ago", "1h 30m ago", "+20 min").
    func relativeLabel(at index: Int, now: Date = Date()) -> String {
        guard let frame = frame(at: index) else { return "–" }
        let clamped = clampedIndex(index)
        if !frame.isForecast && clamped == latestPastIndex {
            return isLive(now: now) ? "Now" : "Latest"
        }
        let offset = offsetInMinutes(clamped)
        if offset == 0 { return "Latest" }
        if offset < 0 {
            let mins = -offset
            if mins < 60 { return "\(mins) min ago" }
            if mins % 60 == 0 { return "\(mins / 60)h ago" }
            return "\(mins / 60)h \(mins % 60)m ago"
        }
        if offset < 60 { return "+\(offset) min" }
        if offset % 60 == 0 { return "+\(offset / 60)h" }
        return "+\(offset / 60)h \(offset % 60)m"
    }

    /// Compact relative label for scrubber endpoints ("-2h", "-40m", "Now", "+30m").
    func compactOffsetLabel(at index: Int) -> String {
        guard !frames.isEmpty else { return "–" }
        let offset = offsetInMinutes(index)
        if offset == 0 { return "Now" }
        if offset < 0 {
            let mins = -offset
            if mins < 60 { return "-\(mins)m" }
            if mins % 60 == 0 { return "-\(mins / 60)h" }
            return "-\(mins / 60)h\(mins % 60)m"
        }
        if offset < 60 { return "+\(offset)m" }
        if offset % 60 == 0 { return "+\(offset / 60)h" }
        return "+\(offset / 60)h\(offset % 60)m"
    }

    /// Immediate neighboring animation frames to preload on unmetered Wi-Fi / wired networks.
    func adjacentFrames(around current: Int, allowPreload: Bool) -> [Int] {
        guard allowPreload, frames.count > 1, frames.indices.contains(current) else { return [] }
        let size = frames.count
        var result: [Int] = []
        for raw in [current + 1, current - 1 + size, current + 2] {
            let wrapped = ((raw % size) + size) % size
            if wrapped != current && !result.contains(wrapped) {
                result.append(wrapped)
            }
        }
        return result
    }

    /// All frames, the ones that will be needed first at the beginning: the one being displayed, those just after and
    /// just before it so that moving to them is immediate, then the others as the animation plays them.
    func loadingOrder(current: Int) -> [Int] {
        let size = frames.count
        guard size > 0 else { return [] }
        if size == 1 { return [0] }
        let safeCurrent = clampedIndex(current)
        var order: [Int] = []
        for index in [safeCurrent, safeCurrent + 1, safeCurrent - 1 + size] + (2..<max(size, 2)).map({ safeCurrent + $0 }) {
            let wrapped = ((index % size) + size) % size
            if !order.contains(wrapped) { order.append(wrapped) }
        }
        return order
    }

    /// If the server or the Mac stopped updating it, don't say that it's now.
    func isLive(now: Date) -> Bool {
        guard frames.indices.contains(latestPastIndex) else { return false }
        return abs(now.timeIntervalSince(frames[latestPastIndex].time)) < Self.maxLiveAge
    }

    /// True when the latest observed radar scan is older than `maxAge` (default 30 min) or far in the future,
    /// indicating the manifest needs a fresh RainViewer timeline fetch instead of looping dead tile URLs.
    func isExpired(now: Date, maxAge: TimeInterval = Self.maxExpiredAge) -> Bool {
        guard !frames.isEmpty, frames.indices.contains(latestPastIndex), maxAge.isFinite, maxAge > 0 else {
            return true
        }
        let age = now.timeIntervalSince(frames[latestPastIndex].time)
        return !age.isFinite || abs(age) >= maxAge
    }

    /// Whether the images can be called expired on screen. They can't when only the clock is wrong: then `isExpired`
    /// takes images from the future for old ones, so that the list is asked for again.
    func areImagesOld(now: Date) -> Bool {
        isExpired(now: now) && (frames.isEmpty || now >= frames[latestPastIndex].time)
    }

    func tileURL(frame: RadarFrame, tile: TileID) -> String {
        "\(host)\(frame.path)/\(Self.tileSize)/\(tile.zoom)/\(tile.x)/\(tile.y)/\(Self.colorScheme)/\(Self.options).png"
    }
}

/// Preloading policy for adjacent animation frames (Wi-Fi / wired Ethernet only, never cellular/metered).
enum RadarPreloadPolicy {
    static func allowsAdjacentPreload(isWifiOrWired: Bool, isExpensive: Bool, isConstrained: Bool) -> Bool {
        isWifiOrWired && !isExpensive && !isConstrained
    }
}

/// RainViewer Universal Blue (scheme 2) precipitation scale calibrated to dBZ and rainfall rate (Z = 200 R^1.6).
enum RadarIntensityScale {
    struct Stop: Equatable, Sendable {
        let label: String
        let dbzLabel: String
        let mmPerHourLabel: String
        let inchesPerHourLabel: String
        let hex: UInt32

        func rateLabel(for unit: PrecipitationUnit) -> String {
            switch unit {
            case .mm: return mmPerHourLabel
            case .inches: return inchesPerHourLabel
            }
        }
    }

    /// 10 stepped color bands from 15 dBZ (light drizzle) to 60 dBZ (extreme storm/hail).
    static let bands: [UInt32] = [
        0x88DDEE, 0x00A3E0, 0x0077AA, 0x005588, 0xFFEE00, 0xFFAA00, 0xFF4400, 0xC10000, 0xFFAAFF, 0xFF77FF,
    ]

    static let stops: [Stop] = [
        Stop(label: "Light", dbzLabel: "20 dBZ", mmPerHourLabel: "0.5", inchesPerHourLabel: "0.02", hex: 0x00A3E0),
        Stop(label: "Mod", dbzLabel: "30 dBZ", mmPerHourLabel: "2.5", inchesPerHourLabel: "0.10", hex: 0x005588),
        Stop(label: "Heavy", dbzLabel: "40 dBZ", mmPerHourLabel: "12", inchesPerHourLabel: "0.5", hex: 0xFFAA00),
        Stop(label: "Storm", dbzLabel: "50+ dBZ", mmPerHourLabel: "50+", inchesPerHourLabel: "2.0+", hex: 0xC10000),
    ]

    static func helpText(for unit: PrecipitationUnit) -> String {
        let unitLabel = unit.rateSymbol
        let items = stops.map { "\($0.label) \($0.dbzLabel) (\($0.rateLabel(for: unit)) \(unitLabel))" }
        return "Calibrated reflectivity scale: " + items.joined(separator: " · ")
    }

    /// Estimates rainfall intensity in mm/h from a decoded Universal Blue RGBA pixel.
    static func estimateRateMmH(red: UInt8, green: UInt8, blue: UInt8, alpha: UInt8) -> Double? {
        guard alpha >= 48 else { return nil }
        if red >= 180 && blue >= 180 { return 50.0 }
        if red >= 170 && green < 110 { return 25.0 }
        if red >= 200 && green >= 110 && blue < 90 { return 8.0 }
        if blue >= 120 && red < 90 && green < 140 { return 2.5 }
        return 0.5
    }
}

enum MapTiles {
    static let host = "https://tile.openstreetmap.org/"
    static let maxZoom = 19

    static func url(for tile: TileID) -> String {
        "\(host)\(tile.zoom)/\(tile.x)/\(tile.y).png"
    }

    static func isMap(_ url: String) -> Bool {
        url.hasPrefix(host)
    }
}

enum RadarParseError: Error, Equatable {
    /// Tiles tell where the user is: they are only asked over HTTPS.
    case invalidHost
    case noFrames
}

enum RainViewerParser {
    static let timelineURL = URL(string: "https://api.rainviewer.com/public/weather-maps.json")!

    private struct Response: Decodable {
        struct Radar: Decodable {
            let past: LossyArray<Frame>?
            let nowcast: LossyArray<Frame>?
        }

        struct Frame: Decodable {
            /// Epoch in seconds.
            let time: LossyDouble?
            let path: String?
        }

        let host: String?
        let radar: Radar?
    }

    /// Parses observed past scans and optional nowcast/forecast frames, keeping past frames strictly before forecast.
    static func timeline(from data: Data) throws -> RadarTimeline {
        let clean = NetworkSecurity.stripUTF8BOM(data)
        let response = try JSONDecoder().decode(Response.self, from: clean)
        guard let host = response.host,
              let hostURL = URL(string: host),
              NetworkSecurity.isAllowedURL(hostURL, policy: .radar) else {
            throw RadarParseError.invalidHost
        }
        let cleanHost = host.hasSuffix("/") ? String(host.dropLast()) : host
        let rawPast: [RadarFrame] = (response.radar?.past?.elements ?? []).compactMap { frame in
            guard let t = frame.time?.value, t.isFinite, t > 0,
                  let path = frame.path, RadarTimeline.isSafeFramePath(path) else { return nil }
            return RadarFrame(time: Date(timeIntervalSince1970: t), path: path, isForecast: false)
        }
        let rawNowcast: [RadarFrame] = (response.radar?.nowcast?.elements ?? []).compactMap { frame in
            guard let t = frame.time?.value, t.isFinite, t > 0,
                  let path = frame.path, RadarTimeline.isSafeFramePath(path) else { return nil }
            return RadarFrame(time: Date(timeIntervalSince1970: t), path: path, isForecast: true)
        }
        let timeline = RadarTimeline(host: cleanHost, frames: rawPast + rawNowcast)
        if timeline.frames.isEmpty { throw RadarParseError.noFrames }
        return timeline
    }
}

/// Wind as it's drawn above the map, which has the north at the top.
struct WindStream: Equatable, Sendable {
    static let calmSpeed = 0.3

    /// Where the wind goes, as on the screen: to the right for the east. Its length is 1, with `y`.
    let x: Double
    /// To the bottom for the south.
    let y: Double
    /// Whether there is too little wind to tell where it goes.
    let isCalm: Bool

    /// - Parameters:
    ///   - direction: where the wind comes from, in degrees.
    ///   - speed: in m/s.
    init(direction: Double, speed: Double) {
        guard direction.isFinite, speed.isFinite else {
            x = 0
            y = 0
            isCalm = true
            return
        }
        let angle = (direction + 180) * .pi / 180
        x = sin(angle)
        y = -cos(angle)
        isCalm = !(speed >= Self.calmSpeed)
    }

    /// Compass bearing (in `[0, 360)`, clockwise from North) that the drawn wind arrow points TOWARD.
    /// Returns `nil` when wind is calm (`isCalm`) or non-finite.
    var arrowBearingDegrees: Double? {
        guard !isCalm, x.isFinite, y.isFinite, (x != 0 || y != 0) else { return nil }
        let raw = atan2(x, -y) * 180.0 / .pi
        let normalized = positiveRemainder(raw, 360.0)
        if normalized >= 360.0 || abs(normalized - 360.0) < 1e-12 || abs(normalized) < 1e-12 {
            return 0.0
        }
        return normalized
    }

    /// Converts meteorological wind "from" direction (`180°` = South wind) into the compass azimuth
    /// the drawn map arrow points TOWARD (`0°` = North), normalized into `[0, 360)`.
    static func arrowBearingDegrees(fromWindDirection direction: Double) -> Double? {
        guard direction.isFinite else { return nil }
        let normalized = positiveRemainder(direction + 180.0, 360.0)
        return normalized >= 360.0 ? 0.0 : normalized
    }

    /// "NW" when the wind comes from the north-west.
    static func compassPoint(_ direction: Double) -> String {
        guard direction.isFinite else { return "N" }
        let points = ["N", "NE", "E", "SE", "S", "SW", "W", "NW"]
        return points[Int((positiveRemainder(direction, 360) / 45).rounded()) % points.count]
    }
}

/// Concentric distance rings centered on the city marker, scaled dynamically to camera zoom.
struct RadarRangeRings: Equatable, Sendable {
    let innerMeters: Double
    let outerMeters: Double
    let innerLabel: String
    let outerLabel: String
    let innerRadiusPt: Double
    let outerRadiusPt: Double

    /// Default compass azimuth for range-ring distance labels (12 o'clock / due North) when unobstructed.
    static let defaultLabelAzimuthDegrees: Double = 0.0
    /// Minimum angular clearance (in degrees) kept between range-ring labels and active map vectors
    /// (both storm-motion and surface-wind arrows).
    static let minimumStormClearanceDegrees: Double = 42.0
    /// Peak single-vector deflection (in degrees from 12 o'clock) when a vector points directly toward North (`0°`),
    /// placing labels calmly near 2 o'clock (`60°`) or 10 o'clock (`300°`), clear of top HUD overlays and the bottom pin arc.
    static let peakLabelDeflectionDegrees: Double = 60.0
    /// Maximum upper-hemisphere deflection (in degrees from 12 o'clock) allowed when two simultaneous vectors
    /// straddle North, guaranteeing strict `>= 42°` clearance from both arrows and `>= 90°` clearance from South (`180°`).
    static let maxDualVectorDeflectionDegrees: Double = 90.0

    /// Shortest signed angular delta `target - reference` in `(-180, 180]`.
    static func signedAngularDelta(from referenceDegrees: Double, to targetDegrees: Double) -> Double {
        guard referenceDegrees.isFinite, targetDegrees.isFinite else { return 0.0 }
        let diff = positiveRemainder(targetDegrees - referenceDegrees + 180.0, 360.0) - 180.0
        return diff == -180.0 ? 180.0 : diff
    }

    /// Shortest unsigned angular distance between two compass bearings in `[0, 180]`.
    static func angularDistance(_ aDegrees: Double, _ bDegrees: Double) -> Double {
        abs(signedAngularDelta(from: aDegrees, to: bDegrees))
    }

    private static func canonicalAzimuth(_ degrees: Double) -> Double {
        guard degrees.isFinite else { return defaultLabelAzimuthDegrees }
        let normalized = positiveRemainder(degrees, 360.0)
        return normalized >= 360.0 ? 0.0 : normalized
    }

    /// Smooth single-vector deflection away from a single obstructing bearing near 12 o'clock.
    private static func singleVectorLabelAzimuth(for bearing: Double) -> Double {
        let deltaFromNorth = signedAngularDelta(from: defaultLabelAzimuthDegrees, to: bearing)
        let absDelta = abs(deltaFromNorth)
        guard absDelta < minimumStormClearanceDegrees else {
            return defaultLabelAzimuthDegrees
        }
        // Ease-out sine ramp holds generous clearance near N/NNE/NNW and returns smoothly to 0° at ±42°.
        let normalizedProximity = 1.0 - (absDelta / minimumStormClearanceDegrees)
        let deflection = peakLabelDeflectionDegrees * sin(normalizedProximity * (.pi / 2.0))
        // Rotate opposite the vector's lean; tie-break due North (0°) east (60°) to stay well clear of the top-left HUD.
        let signedAzimuth = deltaFromNorth > 0 ? -deflection : deflection
        return canonicalAzimuth(signedAzimuth)
    }

    /// Chooses a clean compass azimuth (degrees clockwise from 12 o'clock North, in `[0, 360)`)
    /// for concentric range-ring distance labels (`30 mi`/`60 mi`, `25 km`/`50 km`).
    ///
    /// - Defaults to `0°` (12 o'clock) when neither active storm-motion nor surface-wind arrow
    ///   obstructs 12 o'clock (`>= minimumStormClearanceDegrees`, e.g. NE `45°`, NW `315°`, E, S, W).
    /// - When a single vector (either storm-motion OR surface-wind arrow) approaches 12 o'clock
    ///   (e.g. N `0°`, NNE `20°`, NNW `340°`), rotates smoothly away into an unobstructed upper-right
    ///   (`(0°, 60°]`) or upper-left (`[300°, 360°)`) arc (`>= 120°` clearance from South).
    /// - When BOTH storm-motion and surface-wind arrows are active simultaneously, guarantees strict
    ///   `>= minimumStormClearanceDegrees` (`42°`) clearance from BOTH vectors while staying inside
    ///   the upper hemisphere (`[-90°, +90°]`, `>= 90°` clear of the South `180°` city-pin arc).
    /// - Parameter stormBearingDegrees: Compass azimuth (`0° = N`, clockwise) that storm cells move TOWARD.
    /// - Parameter windArrowBearingDegrees: Compass azimuth (`0° = N`, clockwise) that the drawn wind arrow points TOWARD
    ///   (i.e. `(windFromDegrees + 180) % 360`, only when the wind overlay is visible and non-calm).
    static func labelAzimuthDegrees(
        stormBearingDegrees: Double?,
        windArrowBearingDegrees: Double? = nil
    ) -> Double {
        var obstacles: [Double] = []
        if let storm = stormBearingDegrees, storm.isFinite {
            obstacles.append(canonicalAzimuth(storm))
        }
        if let wind = windArrowBearingDegrees, wind.isFinite {
            obstacles.append(canonicalAzimuth(wind))
        }
        guard !obstacles.isEmpty else { return defaultLabelAzimuthDegrees }
        if obstacles.count == 1 {
            return singleVectorLabelAzimuth(for: obstacles[0])
        }

        func minClearance(at azimuth: Double) -> Double {
            min(angularDistance(azimuth, obstacles[0]), angularDistance(azimuth, obstacles[1]))
        }

        let clearanceTolerance = 1e-9
        // Unobstructed 12 o'clock remains calm at due North.
        if minClearance(at: defaultLabelAzimuthDegrees) >= minimumStormClearanceDegrees - clearanceTolerance {
            return defaultLabelAzimuthDegrees
        }

        // Start from the vector closest to 12 o'clock (tie-breaking to storm, which draws a longer shaft).
        let delta0 = abs(signedAngularDelta(from: defaultLabelAzimuthDegrees, to: obstacles[0]))
        let delta1 = abs(signedAngularDelta(from: defaultLabelAzimuthDegrees, to: obstacles[1]))
        let primary = delta0 <= delta1 ? obstacles[0] : obstacles[1]

        let preferred = singleVectorLabelAzimuth(for: primary)
        if minClearance(at: preferred) >= minimumStormClearanceDegrees - clearanceTolerance {
            return preferred
        }

        // Mirror across 12 o'clock (e.g. storm 0° + wind arrow 45°/60° flips cleanly from 60° to 300°).
        let preferredSigned = signedAngularDelta(from: defaultLabelAzimuthDegrees, to: preferred)
        let mirrored = canonicalAzimuth(-preferredSigned)
        if minClearance(at: mirrored) >= minimumStormClearanceDegrees - clearanceTolerance {
            return mirrored
        }

        // True dual-vector conflict near North: pick the highest-scoring unobstructed azimuth in [-90°, +90°].
        let maxArc = maxDualVectorDeflectionDegrees
        var candidates: [Double] = []
        candidates.reserveCapacity(200)
        for deg in Int(-maxArc)...Int(maxArc) {
            candidates.append(Double(deg))
        }
        // Include exact clearance/peak boundary points and midpoints so narrow safe gaps are always found exactly.
        let obstacleDeltas = obstacles.map { signedAngularDelta(from: defaultLabelAzimuthDegrees, to: $0) }
        for d in obstacleDeltas {
            for offset in [
                minimumStormClearanceDegrees,
                -minimumStormClearanceDegrees,
                peakLabelDeflectionDegrees,
                -peakLabelDeflectionDegrees,
            ] {
                let candidate = d + offset
                if candidate >= -maxArc && candidate <= maxArc {
                    candidates.append(candidate)
                }
            }
        }
        let midpoint = (obstacleDeltas[0] + obstacleDeltas[1]) * 0.5
        if midpoint >= -maxArc && midpoint <= maxArc {
            candidates.append(midpoint)
        }

        var bestTheta: Double?
        var bestScore = -Double.infinity
        var fallbackTheta = peakLabelDeflectionDegrees
        var fallbackClearance = -Double.infinity

        for theta in candidates {
            let az = canonicalAzimuth(theta)
            let clearance = minClearance(at: az)
            if clearance > fallbackClearance {
                fallbackClearance = clearance
                fallbackTheta = theta
            }
            guard clearance >= minimumStormClearanceDegrees - clearanceTolerance else { continue }
            let effectiveClearance = min(clearance, peakLabelDeflectionDegrees)
            let beyondPeak = max(abs(theta) - peakLabelDeflectionDegrees, 0.0)
            // Prefer East on exact ties to stay farther from the top-left HUD bar.
            let eastBias = theta >= 0.0 ? 1e-4 : 0.0
            let score = effectiveClearance * 1.15 - abs(theta) * 0.65 - beyondPeak * 1.2 + eastBias
            if score > bestScore {
                bestScore = score
                bestTheta = theta
            }
        }

        return canonicalAzimuth(bestTheta ?? fallbackTheta)
    }

    /// Screen-space offset `(dx, dy)` (x right, y down) for a label on a ring of `radius` at `azimuthDegrees`.
    static func labelOffset(radius: Double, azimuthDegrees: Double) -> (dx: Double, dy: Double) {
        guard radius.isFinite, radius >= 0, azimuthDegrees.isFinite else { return (0, 0) }
        let radians = azimuthDegrees * .pi / 180.0
        return (dx: sin(radians) * radius, dy: -cos(radians) * radius)
    }
}

extension RadarCamera {
    private static let earthCircumferenceMeters = 40_075_016.68557849
    private static let metricRingPairsKm: [(Int, Int)] = [
        (5, 10), (10, 25), (25, 50), (50, 100), (100, 250), (250, 500),
    ]
    private static let imperialRingPairsMi: [(Int, Int)] = [
        (3, 6), (5, 15), (15, 30), (30, 60), (60, 150), (150, 300),
    ]

    /// Ground meters represented by one screen point at `latitude`.
    func metersPerPoint(latitude: Double, tileSize: Double) -> Double {
        guard latitude.isFinite, zoom.isFinite, tileSize.isFinite, tileSize > 0 else { return 0 }
        let clampedLat = min(max(latitude, -WorldPoint.maxLatitude), WorldPoint.maxLatitude)
        let latRad = clampedLat * .pi / 180
        let worldPt = tileSize * pow(2, min(max(zoom, Self.minZoom), Self.maxZoom))
        guard worldPt.isFinite, worldPt > 0 else { return 0 }
        return max(Self.earthCircumferenceMeters * cos(latRad), 1.0) / worldPt
    }

    /// Selects two visually calm concentric distance rings around `point` (`~58..145 pt` outer radius).
    func rangeRings(for point: WorldPoint, tileSize: Double, useImperial: Bool) -> RadarRangeRings? {
        let mpp = metersPerPoint(latitude: point.latitude, tileSize: tileSize)
        guard mpp > 0 else { return nil }

        let pairs = useImperial ? Self.imperialRingPairsMi : Self.metricRingPairsKm
        let unitMeters = useImperial ? 1_609.344 : 1_000.0
        let suffix = useImperial ? "mi" : "km"
        let targetOuterPt = 104.0

        var best = pairs[0]
        var bestDist = Double.infinity
        for pair in pairs {
            let outerPt = (Double(pair.1) * unitMeters) / mpp
            let diff = abs(outerPt - targetOuterPt)
            if outerPt >= 54 && outerPt <= 156 && diff < bestDist {
                bestDist = diff
                best = pair
            }
        }
        if !bestDist.isFinite {
            for pair in pairs {
                let outerPt = (Double(pair.1) * unitMeters) / mpp
                let diff = abs(outerPt - targetOuterPt)
                if diff < bestDist {
                    bestDist = diff
                    best = pair
                }
            }
        }

        let innerMeters = Double(best.0) * unitMeters
        let outerMeters = Double(best.1) * unitMeters
        let innerPt = innerMeters / mpp
        let outerPt = outerMeters / mpp
        guard outerPt >= 28 && outerPt <= 240 else { return nil }

        return RadarRangeRings(
            innerMeters: innerMeters,
            outerMeters: outerMeters,
            innerLabel: "\(best.0) \(suffix)",
            outerLabel: "\(best.1) \(suffix)",
            innerRadiusPt: innerPt,
            outerRadiusPt: outerPt
        )
    }
}

/// Estimated precipitation cell motion vector from consecutive RainViewer radar frames.
struct StormTrack: Equatable, Sendable {
    /// Direction storm cells are moving TOWARD in degrees (`0 = N`, `90 = E`, `180 = S`, `270 = W`).
    let bearingToDegrees: Double
    /// Estimated storm motion speed in m/s.
    let speedMs: Double
    /// Peak normalized cross-correlation in `[0, 1]`.
    let correlation: Double

    /// Compass direction the storm is heading toward (`"NE"`, `"E"`, etc.).
    var compassDirection: String {
        WindStream.compassPoint(bearingToDegrees)
    }

    /// Estimates storm-cell motion from two downsampled `gridSize x gridSize` reflectivity grids.
    /// Parity-aligned with Android `RadarMath.estimateStormTrack`.
    static func estimate(
        prevGrid: [Double],
        currGrid: [Double],
        gridSize: Int,
        metersPerCell: Double,
        deltaSeconds: Double,
        maxShiftCells: Int = 5
    ) -> StormTrack? {
        let total = gridSize * gridSize
        guard gridSize >= 8, prevGrid.count >= total, currGrid.count >= total else { return nil }
        guard metersPerCell.isFinite, deltaSeconds.isFinite, metersPerCell > 0, deltaSeconds >= 120 else { return nil }

        var prevActive = 0
        var currActive = 0
        for i in 0..<total {
            let a = prevGrid[i]
            let b = currGrid[i]
            guard a.isFinite, b.isFinite else { return nil }
            if a > 0.05 { prevActive += 1 }
            if b > 0.05 { currActive += 1 }
        }
        let prevFrac = Double(prevActive) / Double(total)
        let currFrac = Double(currActive) / Double(total)
        guard prevFrac >= 0.015, currFrac >= 0.015, prevFrac <= 0.92, currFrac <= 0.92 else { return nil }

        var bestDx = 0
        var bestDy = 0
        var bestCorr = -1.0
        var zeroCorr = -1.0

        let shift = min(max(maxShiftCells, 1), gridSize / 3)
        for dy in -shift...shift {
            for dx in -shift...shift {
                var dot = 0.0
                var normA = 0.0
                var normB = 0.0
                let yStart = max(0, -dy)
                let yEnd = min(gridSize, gridSize - dy)
                let xStart = max(0, -dx)
                let xEnd = min(gridSize, gridSize - dx)
                for y in yStart..<yEnd {
                    let prevRow = y * gridSize
                    let currRow = (y + dy) * gridSize
                    for x in xStart..<xEnd {
                        let a = prevGrid[prevRow + x]
                        let b = currGrid[currRow + x + dx]
                        dot += a * b
                        normA += a * a
                        normB += b * b
                    }
                }
                let denom = sqrt(normA * normB)
                let corr = denom > 1e-9 ? dot / denom : 0.0
                if dx == 0 && dy == 0 { zeroCorr = corr }
                if corr > bestCorr {
                    bestCorr = corr
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        guard bestCorr >= 0.52, (bestDx != 0 || bestDy != 0) else { return nil }
        guard bestCorr - zeroCorr >= 0.025 else { return nil }

        let distanceMeters = hypot(Double(bestDx), Double(bestDy)) * metersPerCell
        let speedMs = distanceMeters / deltaSeconds
        guard speedMs >= 1.2, speedMs <= 55.0 else { return nil }

        let rawBearing = atan2(Double(bestDx), Double(-bestDy)) * 180.0 / .pi
        let bearing = positiveRemainder(rawBearing, 360.0)
        return StormTrack(bearingToDegrees: bearing, speedMs: speedMs, correlation: bestCorr)
    }
}

/// Lets at most `maxRequests` through during any period of `window` seconds. RainViewer allows 100 a minute for an IP
/// address, which may be shared.
struct RateLimiter: Sendable {
    let maxRequests: Int
    let window: TimeInterval
    private var times: [TimeInterval] = []

    init(maxRequests: Int, window: TimeInterval) {
        self.maxRequests = max(maxRequests, 1)
        self.window = max(window, 0)
    }

    /// Books the next request.
    ///
    /// - Parameter now: `ProcessInfo.systemUptime`. Not the time of day: when that was set back, requests would wait
    ///   until it is as late again.
    /// - Returns: how long it has to wait before being sent.
    mutating func reserve(now: TimeInterval) -> TimeInterval {
        var start = now
        if times.count >= maxRequests {
            start = max(now, times[times.count - maxRequests] + window)
        }
        times.append(start)
        if times.count > maxRequests { times.removeFirst(times.count - maxRequests) }
        return start - now
    }
}

// MARK: - Multi-city radar pins

struct RadarCityPinCandidate<Payload> {
    let id: Int
    let point: WorldPoint
    let payload: Payload
}

struct PlacedRadarCityPin<Payload> {
    let id: Int
    let x: Double
    let y: Double
    let payload: Payload
}

extension RadarCamera {
    /// Projects saved-city pins into viewport coordinates, skipping offscreen pins and pins that
    /// would collide with the active city marker or an already-placed pin.
    func placeCityPins<Payload>(
        _ candidates: [RadarCityPinCandidate<Payload>],
        activeLocation: WorldPoint?,
        viewportWidth: Double,
        viewportHeight: Double,
        tileSize: Double,
        minSpacingX: Double = 78,
        minSpacingY: Double = 28,
        edgeInsetX: Double = 40,
        topInset: Double = 46,
        bottomInset: Double = 40
    ) -> [PlacedRadarCityPin<Payload>] {
        guard !candidates.isEmpty,
              center.x.isFinite, center.y.isFinite, zoom.isFinite,
              viewportWidth.isFinite, viewportHeight.isFinite, tileSize.isFinite,
              viewportWidth > 0, viewportHeight > 0, tileSize > 0 else { return [] }
        let minX = edgeInsetX
        let maxX = viewportWidth - edgeInsetX
        let minY = topInset
        let maxY = viewportHeight - bottomInset
        guard minX < maxX, minY < maxY else { return [] }

        let activePos: (x: Double, y: Double)? = activeLocation.flatMap { loc in
            guard loc.x.isFinite, loc.y.isFinite else { return nil }
            let off = offset(of: loc, tileSize: tileSize)
            let sx = viewportWidth / 2 + off.x
            let sy = viewportHeight / 2 + off.y
            guard sx.isFinite, sy.isFinite else { return nil }
            return (sx, sy)
        }

        var placed: [PlacedRadarCityPin<Payload>] = []
        for candidate in candidates {
            guard candidate.point.x.isFinite, candidate.point.y.isFinite else { continue }
            let off = offset(of: candidate.point, tileSize: tileSize)
            let sx = viewportWidth / 2 + off.x
            let sy = viewportHeight / 2 + off.y
            guard sx.isFinite, sy.isFinite, sx >= minX, sx <= maxX, sy >= minY, sy <= maxY else { continue }
            if let activePos,
               abs(sx - activePos.x) < minSpacingX * 0.72,
               abs(sy - activePos.y) < minSpacingY * 1.15 {
                continue
            }
            let collides = placed.contains { existing in
                abs(sx - existing.x) < minSpacingX && abs(sy - existing.y) < minSpacingY
            }
            if !collides {
                placed.append(PlacedRadarCityPin(id: candidate.id, x: sx, y: sy, payload: candidate.payload))
            }
        }
        return placed
    }
}

/// Bounded in-memory LRU cache for decoded map & radar tiles enforcing BOTH an explicit decoded byte cap
/// and an explicit entry-count cap (preventing either giant bitmaps or thousands of 0-byte empty tiles from
/// exhausting memory). Rejects oversized single entries (`> maxBytes / 2`) so one giant tile cannot thrash the cache.
struct RadarTileMemoryCache<Value> {
    static var defaultMaxCount: Int { 180 }
    static var defaultMaxBytes: Int { 24 * 1024 * 1024 }

    private struct Entry {
        let value: Value
        let bytes: Int
        var rank: UInt64
    }

    let maxCount: Int
    let maxBytes: Int
    private var entries: [String: Entry] = [:]
    private(set) var totalBytes: Int = 0
    private var clock: UInt64 = 0

    init(maxCount: Int = defaultMaxCount, maxBytes: Int = defaultMaxBytes) {
        self.maxCount = max(maxCount, 1)
        self.maxBytes = max(maxBytes, 1)
    }

    var count: Int { entries.count }

    func peek(_ key: String) -> Value? {
        entries[key]?.value
    }

    func contains(_ key: String) -> Bool {
        entries[key] != nil
    }

    mutating func value(for key: String) -> Value? {
        guard var entry = entries[key] else { return nil }
        clock &+= 1
        entry.rank = clock
        entries[key] = entry
        return entry.value
    }

    @discardableResult
    mutating func insert(_ value: Value, for key: String, bytes: Int, protectedKeys: Set<String> = []) -> Bool {
        let safeBytes = max(bytes, 0)
        // Reject oversized single tiles (> maxBytes / 2) so one giant decoded image cannot evict the entire cache.
        if safeBytes > max(maxBytes / 2, 1) {
            return false
        }
        if let existing = entries.removeValue(forKey: key) {
            totalBytes = max(totalBytes - existing.bytes, 0)
        }
        clock &+= 1
        entries[key] = Entry(value: value, bytes: safeBytes, rank: clock)
        totalBytes += safeBytes
        trim(protectedKeys: protectedKeys)
        return true
    }

    mutating func retainOnly(_ keptKeys: Set<String>) {
        var nextBytes = 0
        entries = entries.filter { key, entry in
            if keptKeys.contains(key) {
                nextBytes += entry.bytes
                return true
            }
            return false
        }
        totalBytes = nextBytes
    }

    mutating func removeAll() {
        entries.removeAll()
        totalBytes = 0
    }

    private mutating func trim(protectedKeys: Set<String>) {
        guard entries.count > maxCount || totalBytes > maxBytes else { return }
        let ordered = entries.sorted { $0.value.rank < $1.value.rank }
        // Pass 1: evict least-recently-used non-protected entries.
        for (key, entry) in ordered where !protectedKeys.contains(key) {
            guard entries.count > maxCount || totalBytes > maxBytes else { return }
            entries.removeValue(forKey: key)
            totalBytes = max(totalBytes - entry.bytes, 0)
        }
        // Pass 2: if protected keys alone still exceed the hard cap, evict oldest protected entries too.
        for (key, entry) in ordered where entries[key] != nil {
            guard entries.count > maxCount || totalBytes > maxBytes else { return }
            entries.removeValue(forKey: key)
            totalBytes = max(totalBytes - entry.bytes, 0)
        }
    }
}

/// A server asked to be left alone for a while.
struct ServerBusy: Error, Equatable {
    let remaining: TimeInterval
}

/// Whether a request failed because of the server or the network as a whole, and not because of what it asked for.
func isTemporaryFailure(_ error: Error) -> Bool {
    if error is ServerBusy { return true }
    let own: Set<URLError.Code> = [.badServerResponse, .badURL, .cannotDecodeContentData, .dataLengthExceedsMaximum]
    return (error as? URLError).map { !own.contains($0.code) } ?? false
}

/// How long to leave alone what couldn't be downloaded: as long as its server asks, or `delay`.
func retryWait(after error: Error, delay: TimeInterval) -> TimeInterval {
    (error as? ServerBusy)?.remaining ?? delay
}

/// The order in which playback shows the images of the radar.
enum RadarPlayback {
    /// The image after `frame`, of `count`.
    static func following(_ frame: Int, count: Int) -> Int {
        frame >= 0 && frame < count - 1 ? frame + 1 : 0
    }

    /// The image to show now. While the following one hasn't loaded, it repeats those since `loopStart`, which have.
    /// The list may have become shorter in the meantime.
    static func next(after frame: Int, count: Int, loopStart: inout Int, isLoaded: (Int) -> Bool) -> Int {
        guard count > 0 else {
            loopStart = 0
            return 0
        }
        let following = following(frame, count: count)
        if isLoaded(following) { return following }
        if !(0..<count).contains(loopStart) || !isLoaded(loopStart) {
            loopStart = min(max(frame, 0), count - 1)
        }
        return loopStart
    }
}

/// How long a server that answered 429 or 503 wants to be left alone.
struct ServerCooldown: Sendable {
    private static let limits: ClosedRange<TimeInterval> = 10...3600
    private var until: Date?

    /// Nil when it may be asked. A longer wait than any that is noted means that the clock was set back.
    func remaining(now: Date) -> TimeInterval? {
        guard let left = until?.timeIntervalSince(now), left > 0, left <= Self.limits.upperBound else { return nil }
        return left
    }

    func check(now: Date) throws {
        if let remaining = remaining(now: now) { throw ServerBusy(remaining: remaining) }
    }

    /// Throws if the answer is a refusal. A shorter wait never replaces a longer one.
    mutating func note(statusCode: Int, retryAfter: String?, now: Date) throws {
        guard statusCode == 429 || statusCode == 503 else { return }
        let wait = HTTPResilience.parseRetryAfter(
            retryAfter, now: now, minSeconds: Self.limits.lowerBound, maxSeconds: Self.limits.upperBound
        ) ?? 30
        let longest = max(wait, remaining(now: now) ?? 0)
        until = now.addingTimeInterval(longest)
        throw ServerBusy(remaining: longest)
    }
}

/// Per-URL failure cooldown tracker supporting distinct backoff durations (e.g. 30s transient failure vs
/// 300s expired RainViewer 404/410 frame) while healing cleanly on backward system clock jumps.
struct RadarFailureBackoff: Equatable, Sendable {
    struct Entry: Equatable, Sendable {
        let failedAt: Date
        let cooldown: TimeInterval
        let isTemporary: Bool
    }

    private var entries: [String: Entry] = [:]

    var isEmpty: Bool { entries.isEmpty }
    var count: Int { entries.count }

    /// - Parameter isTemporary: the server or the network rests, and nothing is wrong with what was asked for.
    mutating func record(_ key: String, now: Date, cooldown: TimeInterval, isTemporary: Bool = false) {
        guard !key.isEmpty, now.timeIntervalSince1970.isFinite, cooldown.isFinite, cooldown > 0 else { return }
        entries[key] = Entry(failedAt: now, cooldown: cooldown, isTemporary: isTemporary)
    }

    func isActive(_ key: String, now: Date) -> Bool {
        guard let entry = entries[key] else { return false }
        let elapsed = now.timeIntervalSince(entry.failedAt)
        return elapsed.isFinite && elapsed >= 0 && elapsed < entry.cooldown
    }

    /// Whether it failed by itself, so that there is nothing to wait for.
    func hasFailed(_ key: String, now: Date) -> Bool {
        isActive(key, now: now) && entries[key]?.isTemporary == false
    }

    /// When the first of these keys that failed may be asked for again: now if its wait is over. Nil if none failed.
    func nextExpiry(of keys: [String], now: Date) -> Date? {
        keys.lazy.compactMap { key in
            entries[key].map { isActive(key, now: now) ? $0.failedAt.addingTimeInterval($0.cooldown) : now }
        }.min()
    }

    mutating func prune(now: Date, retaining keptKeys: Set<String>? = nil) {
        entries = entries.filter { key, entry in
            if let keptKeys, !keptKeys.contains(key) { return false }
            let elapsed = now.timeIntervalSince(entry.failedAt)
            return elapsed.isFinite && elapsed >= 0 && elapsed < entry.cooldown
        }
    }

    mutating func removeAll(where shouldRemove: ((String) -> Bool)? = nil) {
        if let shouldRemove {
            entries = entries.filter { !shouldRemove($0.key) }
        } else {
            entries.removeAll()
        }
    }
}

/// Piecewise linear track projection for the Radar timeline scrubber so the `"Now"` divider
/// reserves clean horizontal breathing room for the forecast segment and end timestamp.
enum RadarScrubberLayout {
    /// Maximum track fraction occupied by past frames when forecast frames are present
    /// (reserves 37% for forecast track & 12-hour end timestamps like `+30m · 12:40 PM`).
    static let maxPastFraction: Double = 0.63

    /// Normalized `[0, 1]` position of `index` along the scrubber track.
    static func fraction(
        for index: Int,
        count: Int,
        latestPast: Int,
        hasForecast: Bool
    ) -> Double {
        guard count > 1 else { return 0.5 }
        let clamped = min(max(index, 0), count - 1)
        let last = count - 1
        guard hasForecast, latestPast > 0, latestPast < last else {
            return Double(clamped) / Double(last)
        }
        let nowFrac = min(Double(latestPast) / Double(last), maxPastFraction)
        if clamped <= latestPast {
            return nowFrac * (Double(clamped) / Double(latestPast))
        }
        let forecastSpan = Double(last - latestPast)
        return nowFrac + (1.0 - nowFrac) * (Double(clamped - latestPast) / forecastSpan)
    }

    /// Inverse mapping from a normalized `[0, 1]` drag position back to the nearest frame index.
    static func frameIndex(
        for fraction: Double,
        count: Int,
        latestPast: Int,
        hasForecast: Bool
    ) -> Int {
        guard count > 1 else { return 0 }
        let safeFrac = fraction.isFinite ? min(max(fraction, 0), 1) : 0
        let last = count - 1
        guard hasForecast, latestPast > 0, latestPast < last else {
            return min(max(Int((safeFrac * Double(last)).rounded()), 0), last)
        }
        let nowFrac = min(Double(latestPast) / Double(last), maxPastFraction)
        if safeFrac <= nowFrac {
            let ratio = safeFrac / max(nowFrac, 1e-6)
            return min(max(Int((ratio * Double(latestPast)).rounded()), 0), latestPast)
        }
        let ratio = (safeFrac - nowFrac) / max(1.0 - nowFrac, 1e-6)
        let offset = Int((ratio * Double(last - latestPast)).rounded())
        return min(max(latestPast + offset, latestPast), last)
    }
}

/// Pure visibility rules for radar basemap attribution, canvas overlays, and floating map chrome.
enum RadarOverlayVisibility {
    /// True when the radar failed to load with zero basemap or radar timeline context on screen.
    static func isEmptyErrorCanvas(
        hasTimeline: Bool,
        hasFailed: Bool,
        hasLoadedMapTiles: Bool
    ) -> Bool {
        !hasTimeline && hasFailed && !hasLoadedMapTiles
    }

    /// Basemap attribution (`© OpenStreetMap · RainViewer`) only renders when at least one
    /// basemap tile is actually displayed on the canvas (suppressed on offline/error empty canvas).
    static func showsAttribution(hasLoadedMapTiles: Bool) -> Bool {
        hasLoadedMapTiles
    }

    /// Center city pin, range rings, storm track, and wind vector are suppressed when the radar
    /// failed to load its timeline and no basemap tiles are visible.
    static func hidesCenterOverlays(
        hasTimeline: Bool,
        hasFailed: Bool,
        hasLoadedMapTiles: Bool
    ) -> Bool {
        isEmptyErrorCanvas(
            hasTimeline: hasTimeline,
            hasFailed: hasFailed,
            hasLoadedMapTiles: hasLoadedMapTiles
        )
    }

    /// Floating surface-wind pill is suppressed on an empty/offline error canvas with zero basemap
    /// or radar timeline context so the error card sits in a serene frame.
    static func showsWindBadge(
        hasTimeline: Bool,
        hasFailed: Bool,
        hasLoadedMapTiles: Bool
    ) -> Bool {
        !isEmptyErrorCanvas(
            hasTimeline: hasTimeline,
            hasFailed: hasFailed,
            hasLoadedMapTiles: hasLoadedMapTiles
        )
    }

    /// Floating map overlay controls (layers, zoom/recenter pills, HUD bar, and saved-city pins)
    /// are suppressed on an empty/offline error canvas and restored once basemap or radar context loads.
    static func showsMapControls(
        hasTimeline: Bool,
        hasFailed: Bool,
        hasLoadedMapTiles: Bool
    ) -> Bool {
        !isEmptyErrorCanvas(
            hasTimeline: hasTimeline,
            hasFailed: hasFailed,
            hasLoadedMapTiles: hasLoadedMapTiles
        )
    }
}
