// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import ImageIO
import Network
import SwiftUI

/// A tile once downloaded and decoded.
enum RadarTile {
    case image(CGImage)
    /// It doesn't rain most of the time: a tile with nothing on it doesn't need a megabyte of memory.
    case empty

    /// Estimated decoded RAM footprint in bytes for explicit tile memory budgeting.
    var decodedBytes: Int {
        switch self {
        case let .image(cg):
            let rowBytes = max(cg.bytesPerRow, cg.width * 4)
            return max(rowBytes * max(cg.height, 1), 0)
        case .empty:
            return 0
        }
    }
}

enum RadarTileError: Error, Equatable {
    /// RainViewer returned HTTP 404/410 for a radar frame tile, indicating the manifest has expired.
    case expiredFrame
    /// Captive portal / proxy intercepted the request with an HTTP 200 HTML sign-in page.
    case captivePortal
}

/// Downloads the list of radar images and the tiles, and keeps tiles on the disk.
actor RadarTileLoader {
    private static let maxTimelineBytes = 512 * 1024
    private static let maxTileBytes = 2 * 1024 * 1024
    private static let maxTilePixelDimension = 1024

    private let managedSession: ManagedURLSession
    private let disk: TileDiskCache?
    /// The limit of RainViewer is 100 requests a minute for an IP address, which may be shared.
    private var limiter = RateLimiter(maxRequests: 90, window: 60)
    private var rainViewerCooldown = ServerCooldown()
    private var mapCooldown = ServerCooldown()

    /// - Parameter disk: nil to keep nothing between two launches.
    /// - Parameter protocolClasses: answer the requests instead of the network, in tests.
    init(disk: TileDiskCache?, protocolClasses: [AnyClass]? = nil) {
        let configuration = URLSessionConfiguration.ephemeral
        if let protocolClasses { configuration.protocolClasses = protocolClasses }
        configuration.timeoutIntervalForRequest = 15
        configuration.timeoutIntervalForResource = 30
        configuration.httpMaximumConnectionsPerHost = 4
        // OpenStreetMap wants to know who asks for its tiles.
        configuration.httpAdditionalHeaders = ["User-Agent": ForecastAPI.userAgent]
        managedSession = ManagedURLSession(configuration: configuration, policy: .radar)
        self.disk = disk
    }

    func invalidate() {
        managedSession.invalidate()
    }

    deinit {
        managedSession.invalidate()
    }

    func timeline() async throws -> RadarTimeline {
        try rainViewerCooldown.check(now: Date())
        guard NetworkSecurity.isAllowedURL(RainViewerParser.timelineURL, policy: .radar) else {
            throw URLError(.badURL)
        }
        var request = URLRequest(url: RainViewerParser.timelineURL)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        let (data, response) = try await managedSession.session.data(for: request)
        try check(
            response,
            isRainViewer: true,
            data: data,
            maxBytes: Self.maxTimelineBytes,
            expectRasterImage: false
        )
        return try RainViewerParser.timeline(from: data)
    }

    func tile(_ address: String) async throws -> RadarTile {
        let isMap = MapTiles.isMap(address)
        if let saved = disk?.rasterData(for: address) {
            if let tile = Self.decode(saved, isMap: isMap) { return tile }
            // Better to download it again than to never display it.
            disk?.remove(address)
        }
        guard let url = URL(string: address), NetworkSecurity.isAllowedURL(url, policy: .radar) else {
            throw URLError(.badURL)
        }

        try (isMap ? mapCooldown : rainViewerCooldown).check(now: Date())
        if !isMap {
            let wait = limiter.reserve(now: ProcessInfo.processInfo.systemUptime)
            if wait > 0 {
                try await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
                try rainViewerCooldown.check(now: Date())
            }
        }
        let (data, response) = try await managedSession.session.data(from: url)
        do {
            try check(
                response,
                isRainViewer: !isMap,
                data: data,
                maxBytes: Self.maxTileBytes,
                expectRasterImage: true
            )
        } catch RadarTileError.expiredFrame {
            disk?.remove(address)
            throw RadarTileError.expiredFrame
        }
        guard let tile = Self.decode(data, isMap: isMap) else { throw URLError(.cannotDecodeContentData) }
        disk?.storeRasterTile(
            data,
            for: address,
            timeToLive: isMap ? TileDiskCache.mapTimeToLive : TileDiskCache.radarTimeToLive
        )
        return tile
    }

    func diskStats() -> (tileCount: Int, totalBytes: Int) {
        guard let disk else { return (0, 0) }
        return (disk.count, disk.size)
    }

    func clearDiskCache() {
        disk?.clearAll()
    }

    private func check(
        _ response: URLResponse,
        isRainViewer: Bool,
        data: Data,
        maxBytes: Int,
        expectRasterImage: Bool
    ) throws {
        let byteCount = data.count
        if let http = response as? HTTPURLResponse {
            if http.expectedContentLength > Int64(maxBytes) || byteCount > maxBytes {
                throw URLError(.dataLengthExceedsMaximum)
            }
            let retryAfter = http.value(forHTTPHeaderField: "Retry-After")
            if isRainViewer {
                try rainViewerCooldown.note(statusCode: http.statusCode, retryAfter: retryAfter, now: Date())
            } else {
                try mapCooldown.note(statusCode: http.statusCode, retryAfter: retryAfter, now: Date())
            }
            if isRainViewer && (http.statusCode == 404 || http.statusCode == 410) {
                throw RadarTileError.expiredFrame
            }
            if !(200..<300).contains(http.statusCode) {
                throw URLError(.badServerResponse)
            }
            if NetworkSecurity.isCaptivePortalHTML(
                contentType: http.value(forHTTPHeaderField: "Content-Type"),
                data: data
            ) {
                throw RadarTileError.captivePortal
            }
            if expectRasterImage && !NetworkSecurity.isValidRasterImage(data) {
                throw URLError(.cannotDecodeContentData)
            }
        } else {
            if byteCount > maxBytes {
                throw URLError(.dataLengthExceedsMaximum)
            }
            if NetworkSecurity.isCaptivePortalHTML(contentType: nil, data: data) {
                throw RadarTileError.captivePortal
            }
            if expectRasterImage && !NetworkSecurity.isValidRasterImage(data) {
                throw URLError(.cannotDecodeContentData)
            }
        }
    }

    /// - Returns: nil if it's not a valid PNG/JPEG/WebP image or exceeds safe pixel bounds.
    private static func decode(_ data: Data, isMap: Bool) -> RadarTile? {
        guard !data.isEmpty, data.count <= maxTileBytes,
              NetworkSecurity.isValidRasterImage(data),
              let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        if let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
           let width = props[kCGImagePropertyPixelWidth] as? Int,
           let height = props[kCGImagePropertyPixelHeight] as? Int,
           (width <= 0 || height <= 0 || width > maxTilePixelDimension || height > maxTilePixelDimension) {
            return nil
        }
        let options = [kCGImageSourceShouldCacheImmediately: true] as CFDictionary
        guard let image = CGImageSourceCreateImageAtIndex(source, 0, options),
              image.width <= maxTilePixelDimension, image.height <= maxTilePixelDimension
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
        guard width > 0, height > 0 else { return true }

        // Fast zero-allocation alpha scan directly on 8-bpc 32-bpp pixel buffer (covers standard RainViewer PNGs).
        if image.bitsPerComponent == 8,
           image.bitsPerPixel == 32,
           let cfData = image.dataProvider?.data,
           let base = CFDataGetBytePtr(cfData)
        {
            let byteCount = CFDataGetLength(cfData)
            let bytesPerRow = image.bytesPerRow
            if bytesPerRow >= width * 4, byteCount >= bytesPerRow * height {
                let alphaOffset: Int
                switch image.alphaInfo {
                case .first, .premultipliedFirst: alphaOffset = 0
                case .last, .premultipliedLast: alphaOffset = 3
                default: alphaOffset = -1
                }
                if alphaOffset >= 0 {
                    // Coarse stride first to bail out immediately on rainy tiles, then exact scan only if coarse is clear.
                    for y in stride(from: 0, to: height, by: 8) {
                        let rowBase = y * bytesPerRow + alphaOffset
                        for x in stride(from: 0, to: width, by: 8) {
                            if base[rowBase + x * 4] != 0 { return false }
                        }
                    }
                    for y in 0..<height {
                        let rowBase = y * bytesPerRow + alphaOffset
                        for x in 0..<width {
                            if base[rowBase + x * 4] != 0 { return false }
                        }
                    }
                    return true
                }
            }
        }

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
    /// Hard memory bounds on decoded tiles held in RAM while panning/animating (both count AND byte caps).
    private static let maxMemoryTiles = RadarTileMemoryCache<RadarTile>.defaultMaxCount
    private static let maxMemoryBytes = RadarTileMemoryCache<RadarTile>.defaultMaxBytes
    /// A tile that failed is not asked again right away.
    private let tileRetryDelay: TimeInterval
    /// Dead 404/410 expired RainViewer tile URLs stay backed off for 5 minutes until manifest refresh replaces them.
    private static let expiredTileBackoff: TimeInterval = 300
    /// Minimum interval between automatic manifest refreshes triggered by expired 404/410 frames.
    private static let expiredRefreshCooldown: TimeInterval = 30
    static let speeds = [1, 2]

    @Published private(set) var timeline: RadarTimeline?
    @Published private(set) var isLoadingTimeline = false
    /// The list of images couldn't be fetched, and there is none to show.
    @Published private(set) var hasFailed = false
    /// True when a captive portal intercepted the RainViewer timeline with an HTML sign-in page.
    @Published private(set) var isCaptivePortal = false
    /// The server of the radar asked to be left alone for a while.
    @Published private(set) var isServerBusy = false
    /// True when the currently shown RainViewer manifest has aged past expiry (`>= 30 min`) or returned 404/410.
    @Published private(set) var isTimelineStale = false
    @Published private(set) var frameIndex = 0
    @Published private(set) var isPlaying = false
    @Published private(set) var speed = 1
    @Published private(set) var camera = RadarCamera(center: WorldPoint(x: 0.5, y: 0.5), zoom: RadarCamera.defaultZoom)
    /// Grows each time a tile arrives, so that the map is drawn again.
    @Published private(set) var revision = 0
    /// True on unmetered Wi-Fi / wired Ethernet; false on tethered cellular hotspots or Low Data Mode.
    @Published private(set) var allowsAdjacentPreload = true
    /// Approaching rain start detected from RainViewer nowcast frames at the city coordinate.
    @Published private(set) var radarNowcastStart: Date?
    @Published private(set) var radarNowcastPeakMmH: Double?
    /// Subtle concentric city distance rings + observed storm-direction motion vector toggle.
    @Published var showRangeRings = true
    /// Consensus wind vector arrow and speed badge overlay toggle.
    @Published var showWindOverlay = true
    /// Optional saved-city temperature pins overlaid on the Radar map.
    @Published var showCityPins = true
    /// Coherent precipitation cell motion vector estimated from cached radar frames.
    @Published private(set) var stormTrack: StormTrack?
    /// Invoked whenever `radarNowcastStart` / `radarNowcastPeakMmH` updates so `WeatherStore` republishes.
    var onNowcastChange: ((Date?, Double?) -> Void)?

    private(set) var location: WorldPoint?
    private(set) var viewSize: CGSize = .zero
    /// Size in points of a tile whose zoom is the one of the camera.
    private(set) var tileSize: Double = 256

    private let loader: RadarTileLoader
    private let clock: () -> Date
    private var clockObserver: NSObjectProtocol?
    private var pathMonitor: NWPathMonitor?
    private let pathQueue = DispatchQueue(label: "io.github.brunoalumn.skysplit.radar.net", qos: .utility)
    private var networkRecovery = NetworkRecoveryTracker(debounceDelay: 1.0, cooldown: 10.0)
    private var networkRecoveryTask: Task<Void, Never>?
    private var tiles = RadarTileMemoryCache<RadarTile>(maxCount: maxMemoryTiles, maxBytes: maxMemoryBytes)
    private var failures = RadarFailureBackoff()
    /// Tiles being downloaded, and those waiting for their turn, the most needed first.
    private var downloads: [String: Task<Void, Never>] = [:]
    private var queue: [String] = []
    private var timelineFetchedAt: Date?
    private var lastExpiredRefreshAt: Date?
    private var hasExpiredFrameError = false
    private var isActive = false
    private var settleTask: Task<Void, Never>?
    private var playTask: Task<Void, Never>?
    private var cameraTask: Task<Void, Never>?
    private var retryTask: Task<Void, Never>?
    private var timelineGeneration: UInt64 = 0
    /// Asks again for the tiles on screen that failed.
    private var missingTilesTask: Task<Void, Never>?
    private var stormTrackTask: Task<Void, Never>?
    private var lastStormTrackKey: String?
    private var lastNowcastKey: String?
    private var demoFailureActive = false

    init(
        loader: RadarTileLoader,
        tileRetryDelay: TimeInterval = 30,
        clock: @escaping () -> Date = { Date() }
    ) {
        self.loader = loader
        self.tileRetryDelay = tileRetryDelay
        self.clock = clock
        self.clockObserver = NotificationCenter.default.addObserver(
            forName: .NSSystemClockDidChange,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.handleSystemClockDidChange()
            }
        }
    }

    deinit {
        if let observer = clockObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        pathMonitor?.pathUpdateHandler = nil
        pathMonitor?.cancel()
        networkRecoveryTask?.cancel()
        playTask?.cancel()
        settleTask?.cancel()
        cameraTask?.cancel()
        retryTask?.cancel()
        missingTilesTask?.cancel()
        stormTrackTask?.cancel()
        downloads.values.forEach { $0.cancel() }
    }

    func shutdown() {
        onNowcastChange = nil
        stop()
        let loader = self.loader
        Task { await loader.invalidate() }
    }

    // MARK: - Lifetime

    /// Keeps the radar up to date for as long as it is on screen: call it from a task tied to the view.
    func run(latitude: Double, longitude: Double) async {
        let place = WorldPoint(latitude: latitude, longitude: longitude)
        if location != place {
            settleTask?.cancel()
            settleTask = nil
            cameraTask?.cancel()
            cameraTask = nil
            stormTrackTask?.cancel()
            stormTrackTask = nil
            downloads.values.forEach { $0.cancel() }
            downloads = [:]
            queue = []
            location = place
            camera = RadarCamera(center: place, zoom: RadarCamera.defaultZoom)
            stormTrack = nil
            lastStormTrackKey = nil
            lastNowcastKey = nil
            failures.removeAll()
            setRadarNowcast(start: nil, peakMmH: nil)
        }
        isActive = true
        startPathMonitor()
        defer { stop() }
        while !Task.isCancelled {
            await refreshTimeline()
            // Sooner after a failure, as the connection may come back.
            let wait = timeline == nil ? 20 : Self.refreshInterval
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
        }
    }

    private func startPathMonitor() {
        pathMonitor?.cancel()
        networkRecovery.reset()
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            let isSatisfied = path.status == .satisfied
            let isWifiOrWired = path.usesInterfaceType(.wifi) || path.usesInterfaceType(.wiredEthernet)
            let allowed = RadarPreloadPolicy.allowsAdjacentPreload(
                isWifiOrWired: isWifiOrWired,
                isExpensive: path.isExpensive,
                isConstrained: path.isConstrained
            )
            Task { @MainActor [weak self] in
                guard let self, self.isActive else { return }
                if self.allowsAdjacentPreload != allowed {
                    self.allowsAdjacentPreload = allowed
                    self.scheduleLoading()
                }
                switch self.networkRecovery.handlePathChange(isSatisfied: isSatisfied) {
                case .none:
                    break
                case .cancelPending:
                    self.networkRecoveryTask?.cancel()
                    self.networkRecoveryTask = nil
                case let .scheduleRecovery(delay):
                    self.networkRecoveryTask?.cancel()
                    self.networkRecoveryTask = Task { [weak self] in
                        if delay > 0 {
                            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
                        }
                        guard let self, !Task.isCancelled, self.isActive else { return }
                        self.networkRecoveryTask = nil
                        let now = self.clock()
                        self.syncTimelineStaleness(now: now)
                        let expired = self.timeline?.isExpired(now: now) ?? true
                        let needsRecovery = self.timeline == nil || self.hasFailed || self.isTimelineStale || expired || self.hasMissingTiles
                        if self.networkRecovery.consumeScheduledRecovery(
                            needsRecovery: needsRecovery,
                            isAlreadyRefreshing: self.isLoadingTimeline
                        ) {
                            self.failures.removeAll()
                            if self.timeline == nil || self.hasFailed || self.isTimelineStale || expired {
                                self.retry()
                            } else {
                                self.scheduleLoading()
                            }
                        }
                    }
                }
            }
        }
        pathMonitor = monitor
        monitor.start(queue: pathQueue)
    }

    /// Immediately halts playback, cancels all in-flight downloads, and frees in-memory tile bitmaps
    /// when closing the popover or switching away from the Radar tab.
    func deactivate() {
        stop()
    }

    /// Nothing moves and nothing stays in memory once the popover is closed.
    private func stop() {
        isActive = false
        isPlaying = false
        pathMonitor?.pathUpdateHandler = nil
        pathMonitor?.cancel()
        pathMonitor = nil
        networkRecoveryTask?.cancel()
        networkRecoveryTask = nil
        networkRecovery.reset()
        playTask?.cancel()
        playTask = nil
        settleTask?.cancel()
        settleTask = nil
        cameraTask?.cancel()
        cameraTask = nil
        retryTask?.cancel()
        retryTask = nil
        missingTilesTask?.cancel()
        missingTilesTask = nil
        stormTrackTask?.cancel()
        stormTrackTask = nil
        timelineGeneration &+= 1
        isLoadingTimeline = false
        downloads.values.forEach { $0.cancel() }
        downloads = [:]
        queue = []
        tiles.removeAll()
        failures.removeAll()
        lastStormTrackKey = nil
        lastNowcastKey = nil
        lastExpiredRefreshAt = nil
        isTimelineStale = false
        isCaptivePortal = false
        isServerBusy = false
    }

    func retry() {
        guard isActive else { return }
        failures.removeAll()
        syncTimelineStaleness(now: clock())
        retryTask?.cancel()
        retryTask = Task { [weak self] in
            await self?.refreshTimeline(force: true)
        }
    }

    private func syncTimelineStaleness(now: Date) {
        isTimelineStale = timeline.map { hasExpiredFrameError || $0.areImagesOld(now: now) } ?? false
    }

    private func handleSystemClockDidChange() {
        let now = clock()
        syncTimelineStaleness(now: now)
        guard isActive, !demoFailureActive, let current = timeline else { return }
        if !hasExpiredFrameError && !current.isExpired(now: now) {
            retryTask?.cancel()
            retryTask = nil
            timelineGeneration &+= 1
            isLoadingTimeline = false
            hasFailed = false
            isServerBusy = false
            isCaptivePortal = false
            return
        }
        if current.isExpired(now: now) {
            retryTask?.cancel()
            retryTask = Task { [weak self] in
                await self?.refreshTimeline(force: false)
            }
        }
    }

    func diskStats() async -> (tileCount: Int, totalBytes: Int) {
        await loader.diskStats()
    }

    func clearTileCache() async {
        tiles.removeAll()
        failures.removeAll()
        stormTrack = nil
        lastStormTrackKey = nil
        lastNowcastKey = nil
        await loader.clearDiskCache()
        revision += 1
        if isActive {
            scheduleLoading()
        }
    }

    private func refreshTimeline(force: Bool = false) async {
        if demoFailureActive {
            hasFailed = true
            isLoadingTimeline = false
            return
        }
        let now = clock()
        syncTimelineStaleness(now: now)
        if !force, !hasExpiredFrameError, let current = timeline, !current.isExpired(now: now), let fetchedAt = timelineFetchedAt,
           (0..<Self.refreshInterval).contains(now.timeIntervalSince(fetchedAt)) {
            scheduleLoading()
            return
        }
        timelineGeneration &+= 1
        let gen = timelineGeneration
        isLoadingTimeline = true
        defer {
            if timelineGeneration == gen {
                isLoadingTimeline = false
            }
        }
        do {
            let fresh = try await loader.timeline()
            guard !Task.isCancelled, isActive, timelineGeneration == gen else { return }
            let refreshedAt = clock()
            timelineFetchedAt = refreshedAt
            hasFailed = false
            isCaptivePortal = false
            isServerBusy = false
            if fresh != timeline {
                hasExpiredFrameError = false
                // Goes on to the latest observed ("Now") image if it was the one shown and nothing plays. Stays on the
                // same time otherwise.
                let nextIndex = RadarTimeline.resolvedFrameIndex(
                    previousTimeline: timeline,
                    previousIndex: frameIndex,
                    newTimeline: fresh,
                    isPlaying: isPlaying
                )
                timeline = fresh
                frameIndex = nextIndex
                if fresh.frames.count < 2 { pause() }
                stormTrack = nil
                lastStormTrackKey = nil
                lastNowcastKey = nil
                setRadarNowcast(start: nil, peakMmH: nil)
                failures.removeAll { !MapTiles.isMap($0) }
            }
            syncTimelineStaleness(now: refreshedAt)
        } catch {
            if Task.isCancelled || timelineGeneration != gen { return }
            isCaptivePortal = (error as? RadarTileError) == .captivePortal
            isServerBusy = error is ServerBusy
            hasFailed = timeline == nil
            syncTimelineStaleness(now: clock())
        }
        if timelineGeneration == gen {
            scheduleLoading()
        }
    }

    /// Triggers a debounced RainViewer manifest refresh when displayed frames expire or return HTTP 404/410.
    private func handleExpiredManifest(now: Date? = nil) {
        let now = now ?? clock()
        guard isActive else { return }
        syncTimelineStaleness(now: now)
        if !isTimelineStale { isTimelineStale = true }
        if isLoadingTimeline { return }
        if let last = lastExpiredRefreshAt {
            let elapsed = now.timeIntervalSince(last)
            if elapsed >= 0 && elapsed < Self.expiredRefreshCooldown {
                return
            }
        }
        lastExpiredRefreshAt = now
        retryTask?.cancel()
        retryTask = Task { [weak self] in
            await self?.refreshTimeline(force: true)
        }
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
        if case let .image(image)? = tiles.value(for: MapTiles.url(for: tile)) { return image }
        return nil
    }

    /// Whether at least one visible basemap tile is currently decoded and ready to display.
    var hasLoadedMapTiles: Bool {
        mapTiles.contains { tile in
            if case .image? = tiles.peek(MapTiles.url(for: tile.id)) { return true }
            return false
        }
    }

    /// Exact tile lookup for a specific frame, distinguishing "decoded as empty" from "not loaded yet".
    func exactRadarTile(_ tile: TileID, for frame: Int) -> RadarTile? {
        guard let timeline, timeline.frames.indices.contains(frame) else { return nil }
        return tiles.value(for: timeline.tileURL(frame: timeline.frames[frame], tile: tile))
    }

    /// What to draw for the image that is selected. While it's on its way, the closest image that is already there
    /// takes its place, rather than the rain disappearing for a moment.
    func displayedRadarImage(_ tile: TileID) -> CGImage? {
        guard let timeline else { return nil }
        for frame in [frameIndex, frameIndex - 1, frameIndex + 1, frameIndex - 2] {
            guard timeline.frames.indices.contains(frame) else { continue }
            switch tiles.value(for: timeline.tileURL(frame: timeline.frames[frame], tile: tile)) {
            case let .image(image)?: return image
            case .empty?: return nil
            case nil: continue
            }
        }
        return nil
    }

    /// Forces the radar error overlay state deterministically for `--radar-error-demo` visual QA snapshots.
    func seedDemoFailure(isCaptivePortal: Bool = false) {
        demoFailureActive = true
        pause()
        retryTask?.cancel()
        retryTask = nil
        settleTask?.cancel()
        settleTask = nil
        downloads.values.forEach { $0.cancel() }
        downloads = [:]
        queue = []
        tiles.removeAll()
        timeline = nil
        isLoadingTimeline = false
        self.isCaptivePortal = isCaptivePortal
        isServerBusy = false
        hasFailed = true
        isTimelineStale = false
        stormTrack = nil
        revision += 1
    }

    /// Appends deterministic forecast frames for offline snapshot inspection when RainViewer's live feed has none.
    func injectNowcastDemoFramesIfNeeded() {
        guard let current = timeline, !current.hasForecast, let last = current.frames.last else { return }
        let synthetic = (1...3).map { step in
            RadarFrame(
                time: last.time.addingTimeInterval(Double(step) * 600),
                path: last.path,
                isForecast: true
            )
        }
        timeline = RadarTimeline(host: current.host, frames: current.frames + synthetic)
        frameIndex = current.frames.count + 1 // +20 min forecast frame
    }

    /// Seeds a deterministic storm motion vector for offline `--nowcast-demo` snapshot inspection when radar is clear.
    func injectStormTrackDemoIfNeeded() {
        guard stormTrack == nil else { return }
        stormTrack = StormTrack(bearingToDegrees: 52, speedMs: 10.6, correlation: 0.84)
    }

    /// Forces a deterministic storm motion bearing for `--storm-bearing` visual QA snapshots.
    func setDemoStormTrack(bearingToDegrees: Double, speedMs: Double = 10.6) {
        stormTrackTask?.cancel()
        stormTrackTask = nil
        stormTrack = StormTrack(
            bearingToDegrees: positiveRemainder(bearingToDegrees, 360.0),
            speedMs: speedMs,
            correlation: 0.86
        )
        revision += 1
    }

    /// Clears any live or seeded storm track vector for `--no-storm-demo` visual QA snapshots.
    func clearDemoStormTrack() {
        stormTrackTask?.cancel()
        stormTrackTask = nil
        stormTrack = nil
        revision += 1
    }

    /// Whether everything the map needs for this image is there, or failed by itself.
    func isFrameLoaded(_ frame: Int) -> Bool {
        let now = Date()
        return radarAddresses(frame: frame).allSatisfy { tiles.contains($0) || failures.hasFailed($0, now: now) }
    }

    /// Nothing is being downloaded, and nothing waits to be.
    var isIdle: Bool {
        downloads.isEmpty && queue.isEmpty && !isLoadingTimeline
    }

    /// Some tiles of what is on screen couldn't be downloaded.
    var hasMissingTiles: Bool {
        let now = Date()
        let needed = mapTiles.map { MapTiles.url(for: $0.id) } + radarAddresses(frame: frameIndex)
        return needed.contains { failures.isActive($0, now: now) }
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
        // Snap immediately when Reduce Motion is enabled or target is far away.
        guard !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion,
              hypot(offset.x, offset.y) < 4 * max(viewSize.width, viewSize.height, 1) else {
            camera = target
            scheduleLoading()
            return
        }
        cameraTask = Task { [weak self] in
            let duration = 0.22
            let began = Date()
            while !Task.isCancelled {
                guard let self, self.isActive else { return }
                let progress = min(Date().timeIntervalSince(began) / duration, 1)
                let eased = 1 - pow(1 - progress, 3)
                // Along a straight line in the world, which is one on the screen too.
                let dx = positiveRemainder(target.center.x - start.center.x + 0.5, 1) - 0.5
                self.camera = RadarCamera(
                    center: WorldPoint(
                        x: positiveRemainder(start.center.x + dx * eased, 1),
                        y: start.center.y + (target.center.y - start.center.y) * eased
                    ),
                    zoom: start.zoom + (target.zoom - start.zoom) * eased
                )
                if progress >= 1 { break }
                try? await Task.sleep(nanoseconds: 16_000_000)
            }
            if !Task.isCancelled { self?.scheduleLoading() }
        }
    }

    // MARK: - Images of the radar

    func select(frame: Int) {
        guard let timeline, !timeline.frames.isEmpty else { return }
        pause()
        let next = timeline.clampedIndex(frame)
        let changed = next != frameIndex
        frameIndex = next
        let now = clock()
        syncTimelineStaleness(now: now)
        if timeline.areImagesOld(now: now) {
            handleExpiredManifest(now: now)
        }
        if changed {
            // Cancel obsolete in-flight radar tile fetches from previously scrubbed frames immediately
            // (preserving base map downloads) so rapid scrubbing never starves the landed frame.
            let currentNeeded = Set(neededAddresses(allFrames: false))
            for (address, task) in downloads where !MapTiles.isMap(address) && !currentNeeded.contains(address) {
                task.cancel()
                downloads[address] = nil
            }
            queue.removeAll { !MapTiles.isMap($0) && !currentNeeded.contains($0) }
        }
        scheduleLoading(delay: changed ? 0.12 : 0)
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
        if isActive { scheduleMissingTiles() }
    }

    func cycleSpeed() {
        let index = Self.speeds.firstIndex(of: speed) ?? 0
        speed = Self.speeds[(index + 1) % Self.speeds.count]
    }

    private func play() {
        guard let timeline, timeline.frames.count > 1, isActive else { return }
        isPlaying = true
        playTask?.cancel()
        playTask = Task { [weak self] in
            guard let self else { return }
            // Playing from the latest image starts again from the oldest one.
            if self.frameIndex == timeline.latestIndex, self.isFrameLoaded(0) { self.frameIndex = 0 }
            self.enqueue(self.neededAddresses(allFrames: false), isComplete: false)
            var loopStart = self.frameIndex
            while !Task.isCancelled {
                guard self.isActive, let timeline = self.timeline, timeline.frames.count > 1 else { break }
                let now = self.clock()
                self.syncTimelineStaleness(now: now)
                if timeline.areImagesOld(now: now) {
                    self.handleExpiredManifest(now: now)
                }
                let isLatest = self.frameIndex >= timeline.latestIndex
                let duration = (isLatest ? Self.lastFrameDuration : Self.frameDuration) / Double(self.speed)
                try? await Task.sleep(nanoseconds: UInt64(duration * 1_000_000_000))
                if Task.isCancelled || !self.isActive { break }

                // Rather a pause than an image with holes in it. The list may have been refreshed in the meantime.
                var waited: TimeInterval = 0
                while !self.isFrameLoaded(RadarPlayback.following(self.frameIndex, count: self.timeline?.frames.count ?? 0)),
                      waited < Self.maxFrameLoadingTime, !Task.isCancelled, self.isActive {
                    try? await Task.sleep(nanoseconds: 100_000_000)
                    waited += 0.1
                }
                guard !Task.isCancelled, self.isActive, let count = self.timeline?.frames.count, count > 1 else { break }
                // Then it repeats those that have loaded.
                self.frameIndex = RadarPlayback.next(
                    after: self.frameIndex, count: count, loopStart: &loopStart, isLoaded: self.isFrameLoaded
                )
                // The memory may not hold every image: those that left it come back from the disk.
                self.enqueue(self.neededAddresses(allFrames: false), isComplete: false)
            }
            self.isPlaying = false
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
        guard isActive, !demoFailureActive, viewSize.width > 0, viewSize.height > 0 else { return }
        // What is on screen comes first, and is asked for at once.
        enqueue(neededAddresses(allFrames: false), isComplete: false)
        settleTask?.cancel()
        settleTask = Task { [weak self] in
            if delay > 0 {
                try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            }
            guard let self, !Task.isCancelled, self.isActive else { return }
            let needed = self.neededAddresses(allFrames: true)
            self.forgetTiles(except: Set(needed))
            self.enqueue(needed, isComplete: true)
        }
    }

    /// The map and the image that is shown first, and the next one while playing, then adjacent/remaining images on unmetered Wi-Fi only.
    private func neededAddresses(allFrames: Bool) -> [String] {
        var addresses = mapTiles.map { MapTiles.url(for: $0.id) }
        guard let timeline else { return addresses }
        let frames: [Int]
        if !allFrames {
            frames = isPlaying && timeline.frames.count > 1 ? [frameIndex, (frameIndex + 1) % timeline.frames.count] : [frameIndex]
        } else if allowsAdjacentPreload {
            frames = timeline.loadingOrder(current: frameIndex)
        } else if isPlaying && timeline.frames.count > 1 {
            frames = [frameIndex, (frameIndex + 1) % timeline.frames.count]
        } else {
            frames = [frameIndex]
        }
        for frame in frames {
            addresses += radarAddresses(frame: frame)
        }
        return addresses
    }

    private func forgetTiles(except needed: Set<String>) {
        let now = Date()
        tiles.retainOnly(needed)
        failures.prune(now: now, retaining: needed)
    }

    /// - Parameter isComplete: nothing else is needed anymore: other downloads are given up.
    private func enqueue(_ needed: [String], isComplete: Bool) {
        let now = Date()
        // Expire old failure cooldowns (and reset on backward clock jump) while keeping 300s expired-frame backoffs intact.
        failures.prune(now: now)
        let wanted = needed.filter { !tiles.contains($0) && !failures.isActive($0, now: now) && downloads[$0] == nil }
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
        guard isActive else { return }
        // Rain images may wait a minute for the limit of their server: the map does not wait with them.
        while let index = queue.firstIndex(where: { hasFreeSlot(isMap: MapTiles.isMap($0)) }) {
            let address = queue.remove(at: index)
            if tiles.contains(address) || downloads[address] != nil { continue }
            downloads[address] = Task { [weak self, loader] in
                let result: Result<RadarTile, Error>
                do {
                    result = .success(try await loader.tile(address))
                } catch {
                    result = .failure(error)
                }
                guard let self, !Task.isCancelled, self.isActive else { return }
                self.downloads[address] = nil
                switch result {
                case let .success(tile):
                    let protected = Set(self.neededAddresses(allFrames: false))
                    self.tiles.insert(tile, for: address, bytes: tile.decodedBytes, protectedKeys: protected)
                case let .failure(error):
                    let now = Date()
                    if case RadarTileError.expiredFrame = error {
                        // Long 300s backoff on dead 404/410 URL and debounced manifest refresh instead of looping.
                        self.failures.record(address, now: now, cooldown: Self.expiredTileBackoff)
                        self.hasExpiredFrameError = true
                        self.handleExpiredManifest(now: self.clock())
                    } else {
                        let wait = retryWait(after: error, delay: self.tileRetryDelay)
                        self.failures.record(address, now: now, cooldown: wait, isTemporary: isTemporaryFailure(error))
                    }
                }
                if !MapTiles.isMap(address) {
                    self.updateRadarNowcastSignal()
                    self.updateStormTrackSignal()
                }
                self.revision += 1
                self.startDownloads()
            }
        }
        scheduleMissingTiles()
    }

    private func hasFreeSlot(isMap: Bool) -> Bool {
        downloads.keys.count { MapTiles.isMap($0) == isMap } < Self.maxConcurrentRequests
    }

    /// The map would keep its holes until it moves otherwise.
    private func scheduleMissingTiles() {
        missingTilesTask?.cancel()
        missingTilesTask = nil
        guard !failures.isEmpty else { return }
        let now = Date()
        let missing = neededAddresses(allFrames: false).filter {
            !tiles.contains($0) && downloads[$0] == nil && !queue.contains($0)
        }
        guard let next = failures.nextExpiry(of: missing, now: now) else { return }
        missingTilesTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64((next.timeIntervalSince(now) + 0.05) * 1_000_000_000))
            guard let self, !Task.isCancelled, self.isActive else { return }
            self.enqueue(self.neededAddresses(allFrames: false), isComplete: false)
        }
    }

    /// Samples already-cached RainViewer tiles at the active city's pixel to detect approaching rain in nowcast frames.
    private func updateRadarNowcastSignal() {
        guard let timeline, timeline.hasForecast, let location,
              timeline.frames.indices.contains(timeline.latestPastIndex) else { return }
        let zoom = camera.tileZoom(
            maxZoom: RadarTimeline.maxTileZoom,
            maxTiles: Self.maxRadarTiles,
            width: max(viewSize.width, 1),
            height: max(viewSize.height, 1),
            tileSize: tileSize
        )
        let sample = location.tilePixel(zoom: zoom, tileSize: RadarTimeline.tileSize)
        let nowURL = timeline.tileURL(frame: timeline.frames[timeline.latestPastIndex], tile: sample.tile)
        let forecastFrames = timeline.frames.filter(\.isForecast)
        let loadedForecastCount = forecastFrames.reduce(0) { count, frame in
            count + (tiles.contains(timeline.tileURL(frame: frame, tile: sample.tile)) ? 1 : 0)
        }
        let nowcastKey = "\(nowURL)|\(tiles.contains(nowURL))|\(loadedForecastCount)"
        guard nowcastKey != lastNowcastKey else { return }
        lastNowcastKey = nowcastKey

        if case let .image(nowImage)? = tiles.peek(nowURL),
           Self.samplePeakRate(in: nowImage, cx: sample.x, cy: sample.y) != nil {
            setRadarNowcast(start: nil, peakMmH: nil)
            return
        }

        for frame in forecastFrames {
            let url = timeline.tileURL(frame: frame, tile: sample.tile)
            guard case let .image(image)? = tiles.peek(url) else { continue }
            if let rate = Self.samplePeakRate(in: image, cx: sample.x, cy: sample.y) {
                setRadarNowcast(start: frame.time, peakMmH: rate)
                return
            }
        }
    }

    private func setRadarNowcast(start: Date?, peakMmH: Double?) {
        guard radarNowcastStart != start || radarNowcastPeakMmH != peakMmH else { return }
        radarNowcastStart = start
        radarNowcastPeakMmH = peakMmH
        onNowcastChange?(start, peakMmH)
    }

    private static func samplePeakRate(in image: CGImage, cx: Int, cy: Int) -> Double? {
        let x0 = max(cx - 2, 0)
        let x1 = min(cx + 2, image.width - 1)
        let y0 = max(cy - 2, 0)
        let y1 = min(cy + 2, image.height - 1)
        guard x0 <= x1, y0 <= y1 else { return nil }
        let patchWidth = x1 - x0 + 1
        let patchHeight = y1 - y0 + 1
        var pixels = [UInt8](repeating: 0, count: patchWidth * patchHeight * 4)
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress,
                width: patchWidth,
                height: patchHeight,
                bitsPerComponent: 8,
                bytesPerRow: patchWidth * 4,
                space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) else { return false }
            // CGContext origin is bottom-left; flip vertically to match top-down slippy tile pixel coords.
            let cropRect = CGRect(x: x0, y: y0, width: patchWidth, height: patchHeight)
            guard let cropped = image.cropping(to: cropRect) else { return false }
            context.draw(cropped, in: CGRect(x: 0, y: 0, width: patchWidth, height: patchHeight))
            return true
        }
        guard drawn else { return nil }
        var peak: Double?
        for offset in stride(from: 0, to: pixels.count, by: 4) {
            let rate = RadarIntensityScale.estimateRateMmH(
                red: pixels[offset],
                green: pixels[offset + 1],
                blue: pixels[offset + 2],
                alpha: pixels[offset + 3]
            )
            if let rate, peak == nil || rate > peak! {
                peak = rate
            }
        }
        return peak
    }

    /// Computes live storm-cell motion vector off the main actor from two already-cached past RainViewer tiles,
    /// deduplicated per `(currFrame, prevFrame, tileID, zoom)` so arriving tiles never stall UI responsiveness.
    private func updateStormTrackSignal() {
        guard let timeline, let location else { return }
        let latestIdx = timeline.latestPastIndex
        guard latestIdx >= 1, timeline.frames.indices.contains(latestIdx) else { return }
        let zoom = camera.tileZoom(
            maxZoom: RadarTimeline.maxTileZoom,
            maxTiles: Self.maxRadarTiles,
            width: max(viewSize.width, 1),
            height: max(viewSize.height, 1),
            tileSize: tileSize
        )
        let tileID = location.tile(zoom: zoom)
        let currFrame = timeline.frames[latestIdx]
        let currURL = timeline.tileURL(frame: currFrame, tile: tileID)
        guard case let .image(currImage)? = tiles.peek(currURL) else { return }

        var chosenPrev: (frame: RadarFrame, url: String, image: CGImage)?
        for idx in [latestIdx - 2, latestIdx - 1] where idx >= 0 {
            let candidate = timeline.frames[idx]
            guard !candidate.isForecast else { continue }
            let url = timeline.tileURL(frame: candidate, tile: tileID)
            if case let .image(prevImage)? = tiles.peek(url) {
                chosenPrev = (candidate, url, prevImage)
                break
            }
        }
        guard let prev = chosenPrev else { return }

        let key = "\(currURL)|\(prev.url)|\(zoom)"
        guard key != lastStormTrackKey else { return }
        lastStormTrackKey = key

        let dt = currFrame.time.timeIntervalSince(prev.frame.time)
        guard dt >= 120 else { return }

        let gridSize = 24
        let clampedLat = min(max(location.latitude, -WorldPoint.maxLatitude), WorldPoint.maxLatitude)
        let tileMeters = 40_075_016.68557849 * cos(clampedLat * .pi / 180.0) / Double(1 << zoom)
        let metersPerCell = max(tileMeters, 1.0) / Double(gridSize)
        let prevImage = prev.image

        stormTrackTask?.cancel()
        stormTrackTask = Task.detached(priority: .utility) { [weak self] in
            guard !Task.isCancelled,
                  let prevGrid = Self.downsampleIntensityGrid(prevImage, gridSize: gridSize),
                  let currGrid = Self.downsampleIntensityGrid(currImage, gridSize: gridSize)
            else { return }
            let track = StormTrack.estimate(
                prevGrid: prevGrid,
                currGrid: currGrid,
                gridSize: gridSize,
                metersPerCell: metersPerCell,
                deltaSeconds: dt
            )
            guard !Task.isCancelled else { return }
            await MainActor.run { [weak self] in
                guard let self, self.isActive, self.lastStormTrackKey == key else { return }
                if let track, self.stormTrack != track {
                    self.stormTrack = track
                }
            }
        }
    }

    nonisolated private static func downsampleIntensityGrid(_ image: CGImage, gridSize: Int) -> [Double]? {
        var pixels = [UInt8](repeating: 0, count: gridSize * gridSize * 4)
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress,
                width: gridSize,
                height: gridSize,
                bitsPerComponent: 8,
                bytesPerRow: gridSize * 4,
                space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) else { return false }
            context.interpolationQuality = .low
            context.draw(image, in: CGRect(x: 0, y: 0, width: gridSize, height: gridSize))
            return true
        }
        guard drawn else { return nil }
        var grid = [Double](repeating: 0, count: gridSize * gridSize)
        // Flip vertical row order so index 0 is north (matching slippy tile top-down coordinates).
        for y in 0..<gridSize {
            let srcRow = (gridSize - 1 - y) * gridSize
            let dstRow = y * gridSize
            for x in 0..<gridSize {
                let offset = (srcRow + x) * 4
                if let rate = RadarIntensityScale.estimateRateMmH(
                    red: pixels[offset],
                    green: pixels[offset + 1],
                    blue: pixels[offset + 2],
                    alpha: pixels[offset + 3]
                ) {
                    grid[dstRow + x] = log(1.0 + rate)
                }
            }
        }
        return grid
    }
}
