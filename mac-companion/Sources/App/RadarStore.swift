// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import ImageIO
import SwiftUI

/// A tile once downloaded and decoded.
enum RadarTile {
    case image(CGImage)
    /// It doesn't rain most of the time: a tile with nothing on it doesn't need a megabyte of memory.
    case empty
}

/// Downloads the list of radar images and the tiles, and keeps tiles on the disk.
actor RadarTileLoader {
    private let session: URLSession
    private let disk: TileDiskCache?
    /// The limit of RainViewer is 100 requests a minute for an IP address, which may be shared.
    private var limiter = RateLimiter(maxRequests: 90, window: 60)

    /// - Parameter disk: nil to keep nothing between two launches.
    init(disk: TileDiskCache?) {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 15
        configuration.timeoutIntervalForResource = 30
        configuration.httpMaximumConnectionsPerHost = 4
        // OpenStreetMap wants to know who asks for its tiles.
        configuration.httpAdditionalHeaders = ["User-Agent": ForecastAPI.userAgent]
        session = URLSession(configuration: configuration)
        self.disk = disk
    }

    func timeline() async throws -> RadarTimeline {
        var request = URLRequest(url: RainViewerParser.timelineURL)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        let (data, response) = try await session.data(for: request)
        try Self.check(response)
        return try RainViewerParser.timeline(from: data)
    }

    func tile(_ address: String) async throws -> RadarTile {
        let isMap = MapTiles.isMap(address)
        if let saved = disk?.data(for: address) {
            if let tile = Self.decode(saved, isMap: isMap) { return tile }
            // Better to download it again than to never display it.
            disk?.remove(address)
        }
        guard let url = URL(string: address) else { throw URLError(.badURL) }

        if !isMap {
            let wait = limiter.reserve(now: Date())
            if wait > 0 { try await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000)) }
        }
        let (data, response) = try await session.data(from: url)
        try Self.check(response)
        guard let tile = Self.decode(data, isMap: isMap) else { throw URLError(.cannotDecodeContentData) }
        disk?.store(
            data,
            for: address,
            timeToLive: isMap ? TileDiskCache.mapTimeToLive : TileDiskCache.radarTimeToLive
        )
        return tile
    }

    private static func check(_ response: URLResponse) throws {
        if let status = (response as? HTTPURLResponse)?.statusCode, !(200..<300).contains(status) {
            throw URLError(.badServerResponse)
        }
    }

    /// - Returns: nil if it's not an image.
    private static func decode(_ data: Data, isMap: Bool) -> RadarTile? {
        let options = [kCGImageSourceShouldCacheImmediately: true] as CFDictionary
        guard
            let source = CGImageSourceCreateWithData(data as CFData, nil),
            let image = CGImageSourceCreateImageAtIndex(source, 0, options)
        else { return nil }
        return !isMap && isTransparent(image) ? .empty : .image(image)
    }

    private static func isTransparent(_ image: CGImage) -> Bool {
        switch image.alphaInfo {
        case .none, .noneSkipFirst, .noneSkipLast: return false
        default: break
        }
        let width = image.width
        let height = image.height
        var pixels = [UInt8](repeating: 0, count: width * height * 4)
        let isDrawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress,
                width: width,
                height: height,
                bitsPerComponent: 8,
                bytesPerRow: width * 4,
                space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) else { return false }
            context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        guard isDrawn else { return false }
        return stride(from: 3, to: pixels.count, by: 4).allSatisfy { pixels[$0] == 0 }
    }
}

/// The radar of the popover: where the map is, which image is shown, and the tiles that were loaded.
@MainActor
final class RadarStore: ObservableObject {
    /// New images come every 10 minutes.
    private static let refreshInterval: TimeInterval = 5 * 60
    private static let frameDuration: TimeInterval = 0.42
    /// The animation stops for a moment on the latest image, which is the one that matters.
    private static let lastFrameDuration: TimeInterval = 1.2
    private static let maxFrameLoadingTime: TimeInterval = 4
    private static let maxRadarTiles = 9
    private static let maxConcurrentRequests = 6
    /// A tile that failed is not asked again right away.
    private static let retryDelay: TimeInterval = 30
    static let speeds = [1, 2]

    @Published private(set) var timeline: RadarTimeline?
    @Published private(set) var isLoadingTimeline = false
    /// The list of images couldn't be fetched, and there is none to show.
    @Published private(set) var hasFailed = false
    @Published private(set) var frameIndex = 0
    @Published private(set) var isPlaying = false
    @Published private(set) var speed = 1
    @Published private(set) var camera = RadarCamera(center: WorldPoint(x: 0.5, y: 0.5), zoom: RadarCamera.defaultZoom)
    /// Grows each time a tile arrives, so that the map is drawn again.
    @Published private(set) var revision = 0

    private(set) var location: WorldPoint?
    private(set) var viewSize: CGSize = .zero
    /// Size in points of a tile whose zoom is the one of the camera.
    private(set) var tileSize: Double = 256

    private let loader: RadarTileLoader
    private var tiles: [String: RadarTile] = [:]
    private var failures: [String: Date] = [:]
    /// Tiles being downloaded, and those waiting for their turn, the most needed first.
    private var downloads: [String: Task<Void, Never>] = [:]
    private var queue: [String] = []
    private var timelineFetchedAt: Date?
    private var isActive = false
    private var settleTask: Task<Void, Never>?
    private var playTask: Task<Void, Never>?
    private var cameraTask: Task<Void, Never>?

    init(loader: RadarTileLoader) {
        self.loader = loader
    }

    // MARK: - Lifetime

    /// Keeps the radar up to date for as long as it is on screen: call it from a task tied to the view.
    func run(latitude: Double, longitude: Double) async {
        let place = WorldPoint(latitude: latitude, longitude: longitude)
        if location != place {
            location = place
            camera = RadarCamera(center: place, zoom: RadarCamera.defaultZoom)
        }
        isActive = true
        defer { stop() }
        while !Task.isCancelled {
            await refreshTimeline()
            // Sooner after a failure, as the connection may come back.
            let wait = timeline == nil ? 20 : Self.refreshInterval
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
        }
    }

    /// Nothing moves and nothing stays in memory once the popover is closed.
    private func stop() {
        isActive = false
        isPlaying = false
        playTask?.cancel()
        settleTask?.cancel()
        cameraTask?.cancel()
        downloads.values.forEach { $0.cancel() }
        downloads = [:]
        queue = []
        tiles = [:]
        failures = [:]
    }

    func retry() {
        Task { await refreshTimeline(force: true) }
    }

    private func refreshTimeline(force: Bool = false) async {
        if !force, timeline != nil, let fetchedAt = timelineFetchedAt,
           (0..<Self.refreshInterval).contains(Date().timeIntervalSince(fetchedAt)) {
            scheduleLoading()
            return
        }
        isLoadingTimeline = true
        defer { isLoadingTimeline = false }
        do {
            let fresh = try await loader.timeline()
            timelineFetchedAt = Date()
            hasFailed = false
            if fresh != timeline {
                // Stays on the latest image when it was the one shown, and on the same time otherwise.
                let shown = timeline.map { $0.frames[min(frameIndex, $0.latestIndex)] }
                let wasLatest = timeline.map { frameIndex == $0.latestIndex } ?? true
                timeline = fresh
                frameIndex = wasLatest
                    ? fresh.latestIndex
                    : fresh.frames.firstIndex { $0.time >= (shown?.time ?? .distantFuture) } ?? fresh.latestIndex
            }
        } catch {
            if Task.isCancelled { return }
            hasFailed = timeline == nil
        }
        scheduleLoading()
    }

    // MARK: - Map

    /// - Parameter scale: number of pixels in a point.
    func setViewport(_ size: CGSize, scale: CGFloat) {
        // Tiles of 256 pixels are a bit small on a Retina display, and blurred when they take 256 points.
        let tileSize = 256 * max(1, Double(scale) / 1.6) / Double(max(scale, 1))
        guard size != viewSize || tileSize != self.tileSize else { return }
        viewSize = size
        self.tileSize = tileSize
        scheduleLoading()
    }

    var mapTiles: [VisibleTile] {
        let zoom = min(max(Int(camera.zoom.rounded()), 0), MapTiles.maxZoom)
        return camera.visibleTiles(
            tileZoom: zoom, width: viewSize.width, height: viewSize.height, tileSize: tileSize
        )
    }

    var radarTiles: [VisibleTile] {
        let zoom = camera.tileZoom(
            maxZoom: RadarTimeline.maxTileZoom,
            maxTiles: Self.maxRadarTiles,
            width: viewSize.width,
            height: viewSize.height,
            tileSize: tileSize
        )
        return camera.visibleTiles(
            tileZoom: zoom, width: viewSize.width, height: viewSize.height, tileSize: tileSize
        )
    }

    func mapImage(_ tile: TileID) -> CGImage? {
        if case let .image(image)? = tiles[MapTiles.url(for: tile)] { return image }
        return nil
    }

    /// What to draw for the image that is selected. While it's on its way, the closest image that is already there
    /// takes its place, rather than the rain disappearing for a moment.
    func displayedRadarImage(_ tile: TileID) -> CGImage? {
        guard let timeline else { return nil }
        for frame in [frameIndex, frameIndex - 1, frameIndex + 1, frameIndex - 2] {
            guard timeline.frames.indices.contains(frame) else { continue }
            switch tiles[timeline.tileURL(frame: timeline.frames[frame], tile: tile)] {
            case let .image(image)?: return image
            case .empty?: return nil
            case nil: continue
            }
        }
        return nil
    }

    /// Whether everything the map needs for this image is there, or will never be.
    func isFrameLoaded(_ frame: Int) -> Bool {
        radarAddresses(frame: frame).allSatisfy { tiles[$0] != nil || failures[$0] != nil }
    }

    /// Nothing is being downloaded, and nothing waits to be.
    var isIdle: Bool {
        downloads.isEmpty && queue.isEmpty && !isLoadingTimeline
    }

    /// Some tiles of what is on screen couldn't be downloaded.
    var hasMissingTiles: Bool {
        let needed = mapTiles.map { MapTiles.url(for: $0.id) } + radarAddresses(frame: frameIndex)
        return needed.contains { failures[$0] != nil }
    }

    func pan(byX dx: Double, y dy: Double) {
        cameraTask?.cancel()
        camera = camera.panned(byX: dx, y: dy, tileSize: tileSize)
        scheduleLoading(delay: 0.12)
    }

    /// - Parameter focus: what stays in place, relative to the center of the map.
    func zoom(by factor: Double, focus: CGPoint = .zero) {
        cameraTask?.cancel()
        camera = camera.zoomed(by: factor, focusX: focus.x, focusY: focus.y, tileSize: tileSize)
        scheduleLoading(delay: 0.12)
    }

    /// One level in or out, which is where tiles are the sharpest.
    func zoomStep(_ levels: Double, focus: CGPoint = .zero) {
        let target = (camera.zoom + levels).rounded()
        fly(to: camera.zoomed(to: target, focusX: focus.x, focusY: focus.y, tileSize: tileSize))
    }

    var canZoomIn: Bool { camera.zoom < RadarCamera.maxZoom }
    var canZoomOut: Bool { camera.zoom > RadarCamera.minZoom }

    var isCenteredOnLocation: Bool {
        guard let location else { return true }
        return camera.isCentered(on: location, tileSize: tileSize) && camera.zoom == RadarCamera.defaultZoom
    }

    /// Back to the city. When the map is already there, it's to get back to the initial zoom.
    func centerOnLocation() {
        guard let location else { return }
        let zoom = camera.isCentered(on: location, tileSize: tileSize) ? RadarCamera.defaultZoom : camera.zoom
        fly(to: RadarCamera(center: location, zoom: zoom))
    }

    private func fly(to target: RadarCamera) {
        cameraTask?.cancel()
        let start = camera
        guard start != target else { return }
        let offset = start.offset(of: target.center, tileSize: tileSize)
        // Far away, there would be nothing to see on the way.
        guard hypot(offset.x, offset.y) < 4 * max(viewSize.width, viewSize.height, 1) else {
            camera = target
            scheduleLoading()
            return
        }
        cameraTask = Task {
            let duration = 0.22
            let began = Date()
            while !Task.isCancelled {
                let progress = min(Date().timeIntervalSince(began) / duration, 1)
                let eased = 1 - pow(1 - progress, 3)
                // Along a straight line in the world, which is one on the screen too.
                let dx = positiveRemainder(target.center.x - start.center.x + 0.5, 1) - 0.5
                camera = RadarCamera(
                    center: WorldPoint(
                        x: positiveRemainder(start.center.x + dx * eased, 1),
                        y: start.center.y + (target.center.y - start.center.y) * eased
                    ),
                    zoom: start.zoom + (target.zoom - start.zoom) * eased
                )
                if progress >= 1 { break }
                try? await Task.sleep(nanoseconds: 16_000_000)
            }
            if !Task.isCancelled { scheduleLoading() }
        }
    }

    // MARK: - Images of the radar

    func select(frame: Int) {
        guard let timeline else { return }
        pause()
        frameIndex = min(max(frame, 0), timeline.latestIndex)
        scheduleLoading()
    }

    /// The previous or the next image.
    func step(_ delta: Int) {
        guard let timeline,
              let next = PopoverShortcuts.step(from: frameIndex, by: delta, count: timeline.frames.count) else { return }
        select(frame: next)
    }

    func togglePlayback() {
        isPlaying ? pause() : play()
    }

    func pause() {
        isPlaying = false
        playTask?.cancel()
    }

    func cycleSpeed() {
        let index = Self.speeds.firstIndex(of: speed) ?? 0
        speed = Self.speeds[(index + 1) % Self.speeds.count]
    }

    private func play() {
        guard let timeline, timeline.frames.count > 1, isActive else { return }
        isPlaying = true
        playTask?.cancel()
        playTask = Task {
            // Playing from the latest image starts again from the oldest one.
            if frameIndex == timeline.latestIndex { frameIndex = 0 }
            while !Task.isCancelled {
                guard let timeline = self.timeline else { break }
                let isLatest = frameIndex >= timeline.latestIndex
                let duration = (isLatest ? Self.lastFrameDuration : Self.frameDuration) / Double(speed)
                try? await Task.sleep(nanoseconds: UInt64(duration * 1_000_000_000))
                if Task.isCancelled { break }

                let next = isLatest ? 0 : frameIndex + 1
                // Rather a pause than an image with holes in it.
                var waited: TimeInterval = 0
                while !isFrameLoaded(next), waited < Self.maxFrameLoadingTime, !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 100_000_000)
                    waited += 0.1
                }
                if Task.isCancelled { break }
                frameIndex = min(next, (self.timeline?.latestIndex ?? 0))
            }
        }
    }

    // MARK: - Tiles

    private func radarAddresses(frame: Int) -> [String] {
        guard let timeline, timeline.frames.indices.contains(frame) else { return [] }
        return radarTiles.map { timeline.tileURL(frame: timeline.frames[frame], tile: $0.id) }
    }

    /// - Parameter delay: lets a gesture settle, so that images of the radar are not downloaded for places the map
    ///   only goes through.
    private func scheduleLoading(delay: TimeInterval = 0) {
        guard isActive, viewSize.width > 0, viewSize.height > 0 else { return }
        // What is on screen comes first, and is asked for at once.
        enqueue(neededAddresses(allFrames: false), isComplete: false)
        settleTask?.cancel()
        settleTask = Task {
            if delay > 0 {
                try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            }
            if Task.isCancelled { return }
            let needed = neededAddresses(allFrames: true)
            forgetTiles(except: Set(needed))
            enqueue(needed, isComplete: true)
        }
    }

    /// The map and the image that is shown first, then the other images in the order the animation needs them.
    private func neededAddresses(allFrames: Bool) -> [String] {
        var addresses = mapTiles.map { MapTiles.url(for: $0.id) }
        guard let timeline else { return addresses }
        let frames = allFrames ? timeline.loadingOrder(current: frameIndex) : [frameIndex]
        for frame in frames {
            addresses += radarAddresses(frame: frame)
        }
        return addresses
    }

    private func forgetTiles(except needed: Set<String>) {
        let now = Date()
        tiles = tiles.filter { needed.contains($0.key) }
        failures = failures.filter { needed.contains($0.key) && now.timeIntervalSince($0.value) < Self.retryDelay }
    }

    /// - Parameter isComplete: nothing else is needed anymore: other downloads are given up.
    private func enqueue(_ needed: [String], isComplete: Bool) {
        let wanted = needed.filter { tiles[$0] == nil && failures[$0] == nil && downloads[$0] == nil }
        if isComplete {
            let all = Set(needed)
            for (address, task) in downloads where !all.contains(address) {
                task.cancel()
                downloads[address] = nil
            }
            queue = wanted
        } else {
            let first = Set(wanted)
            queue = wanted + queue.filter { !first.contains($0) }
        }
        startDownloads()
    }

    private func startDownloads() {
        while downloads.count < Self.maxConcurrentRequests, !queue.isEmpty {
            let address = queue.removeFirst()
            if tiles[address] != nil || downloads[address] != nil { continue }
            downloads[address] = Task { [loader] in
                let tile = try? await loader.tile(address)
                // When it was given up, another download may already have taken its place.
                if Task.isCancelled { return }
                downloads[address] = nil
                if let tile {
                    tiles[address] = tile
                } else {
                    failures[address] = Date()
                }
                revision += 1
                startDownloads()
            }
        }
    }
}
