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
        let radians = min(max(latitude, -Self.maxLatitude), Self.maxLatitude) * .pi / 180
        x = positiveRemainder((longitude + 180) / 360, 1)
        y = min(max((1 - asinh(tan(radians)) / .pi) / 2, 0), 1)
    }

    var latitude: Double { atan(sinh(.pi * (1 - 2 * y))) * 180 / .pi }
    var longitude: Double { x * 360 - 180 }

    func tile(zoom: Int) -> TileID {
        let count = 1 << zoom
        return TileID(
            zoom: zoom,
            x: min(max(Int((x * Double(count)).rounded(.down)), 0), count - 1),
            y: min(max(Int((y * Double(count)).rounded(.down)), 0), count - 1)
        )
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
        let worldSize = worldSize(tileSize)
        // The shortest way may be through the 180th meridian.
        let dx = positiveRemainder(point.x - center.x + 0.5, 1) - 0.5
        return (dx * worldSize, (point.y - center.y) * worldSize)
    }

    /// Moves the map, as if it was dragged by these numbers of points.
    func panned(byX dx: Double, y dy: Double, tileSize: Double) -> RadarCamera {
        let worldSize = worldSize(tileSize)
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
        let worldSize = worldSize(tileSize)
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
        return zoomed(to: zoom + log2(factor), focusX: focusX, focusY: focusY, tileSize: tileSize)
    }

    func zoomed(to zoom: Double, focusX: Double = 0, focusY: Double = 0, tileSize: Double) -> RadarCamera {
        let newZoom = min(max(zoom, Self.minZoom), Self.maxZoom)
        // The scale really applied, once limited.
        let scale = pow(2, newZoom - self.zoom)
        return RadarCamera(center: center, zoom: newZoom)
            .panned(byX: focusX * (1 - scale), y: focusY * (1 - scale), tileSize: tileSize)
    }

    /// Tiles needed to fill a map of `width` × `height` points, the closest to the center first.
    func visibleTiles(tileZoom: Int, width: Double, height: Double, tileSize: Double) -> [VisibleTile] {
        guard width > 0, height > 0, tileZoom >= 0 else { return [] }
        let count = 1 << tileZoom
        let size = worldSize(tileSize) / Double(count)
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
        var tileZoom = min(maxZoom, Int(Self.maxZoom))
        while tileZoom >= 1 {
            let size = worldSize(tileSize) / Double(1 << tileZoom)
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
}

/// Images of the last two hours, as listed by RainViewer.
struct RadarTimeline: Equatable, Sendable {
    /// Beyond that, the server returns an image saying that it's not supported.
    static let maxTileZoom = 7
    static let tileSize = 512
    /// "Universal Blue", the only one that is still available.
    private static let colorScheme = 2
    /// Smoothed, and with snow.
    private static let options = "1_1"
    private static let maxLiveAge: TimeInterval = 25 * 60

    let host: String
    /// From the oldest to the newest. Never empty.
    let frames: [RadarFrame]

    var latestIndex: Int { frames.count - 1 }

    /// Compared to the newest frame: 0 for it, negative for the others.
    func offsetInMinutes(_ index: Int) -> Int {
        Int((frames[index].time.timeIntervalSince(frames[latestIndex].time) / 60).rounded())
    }

    /// All frames, the ones that will be needed first at the beginning: the one being displayed, those just after and
    /// just before it so that moving to them is immediate, then the others as the animation plays them.
    func loadingOrder(current: Int) -> [Int] {
        let size = frames.count
        var order: [Int] = []
        for index in [current, current + 1, current - 1 + size] + (2..<max(size, 2)).map({ current + $0 }) {
            let wrapped = ((index % size) + size) % size
            if !order.contains(wrapped) { order.append(wrapped) }
        }
        return order
    }

    /// If the server or the Mac stopped updating it, don't say that it's now.
    func isLive(now: Date) -> Bool {
        now.timeIntervalSince(frames[latestIndex].time) < Self.maxLiveAge
    }

    func tileURL(frame: RadarFrame, tile: TileID) -> String {
        "\(host)\(frame.path)/\(Self.tileSize)/\(tile.zoom)/\(tile.x)/\(tile.y)/\(Self.colorScheme)/\(Self.options).png"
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
            let past: [Frame]?
        }

        struct Frame: Decodable {
            /// Epoch in seconds.
            let time: Double
            let path: String
        }

        let host: String?
        let radar: Radar?
    }

    /// Only what was measured is kept: RainViewer no longer has a forecast.
    static func timeline(from data: Data) throws -> RadarTimeline {
        let response = try JSONDecoder().decode(Response.self, from: data)
        guard let host = response.host, host.hasPrefix("https://"), URL(string: host)?.host != nil else {
            throw RadarParseError.invalidHost
        }
        let frames = (response.radar?.past ?? [])
            .filter { $0.path.hasPrefix("/") }
            .sorted { $0.time < $1.time }
            .map { RadarFrame(time: Date(timeIntervalSince1970: $0.time), path: $0.path) }
        if frames.isEmpty { throw RadarParseError.noFrames }
        return RadarTimeline(host: host, frames: frames)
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
        let angle = (direction + 180) * .pi / 180
        x = sin(angle)
        y = -cos(angle)
        isCalm = !(speed >= Self.calmSpeed)
    }

    /// "NW" when the wind comes from the north-west.
    static func compassPoint(_ direction: Double) -> String {
        let points = ["N", "NE", "E", "SE", "S", "SW", "W", "NW"]
        return points[Int((positiveRemainder(direction, 360) / 45).rounded()) % points.count]
    }
}

/// Lets at most `maxRequests` through during any period of `window` seconds. RainViewer allows 100 a minute for an IP
/// address, which may be shared.
struct RateLimiter: Sendable {
    let maxRequests: Int
    let window: TimeInterval
    private var times: [Date] = []

    init(maxRequests: Int, window: TimeInterval) {
        self.maxRequests = maxRequests
        self.window = window
    }

    /// Books the next request.
    ///
    /// - Returns: how long it has to wait before being sent.
    mutating func reserve(now: Date) -> TimeInterval {
        var start = now
        if times.count >= maxRequests {
            start = max(now, times[times.count - maxRequests].addingTimeInterval(window))
        }
        times.append(start)
        if times.count > maxRequests { times.removeFirst(times.count - maxRequests) }
        return start.timeIntervalSince(now)
    }
}
