// SPDX-License-Identifier: LGPL-3.0-only
import CoreGraphics
import Foundation
import ImageIO
import Network
import SwiftUI
import UIKit

struct IOSRadarCityPin: Identifiable, Equatable {
    let id: Int
    let name: String
    let latitude: Double
    let longitude: Double
    let temperatureText: String
    let isSelected: Bool
}

enum IOSRadarTile {
    case image(CGImage)
    case empty

    var decodedBytes: Int {
        switch self {
        case let .image(cg):
            return max(max(cg.bytesPerRow, cg.width * 4) * max(cg.height, 1), 0)
        case .empty:
            return 0
        }
    }
}

private enum IOSRadarTileError: Error {
    case expiredFrame
}

private actor IOSRadarTileLoader {
    private static let maxTimelineBytes = 512 * 1024
    private static let maxTileBytes = 2 * 1024 * 1024
    private static let maxTilePixelDimension = 1024
    private static let maxTimelineRetries = 1

    private let managedSession: ManagedURLSession
    private let disk: TileDiskCache?
    private var limiter = RateLimiter(maxRequests: 90, window: 60)
    private var rainViewerCooldown = ServerCooldown()
    private var mapCooldown = ServerCooldown()

    init(disk: TileDiskCache?, protocolClasses: [AnyClass]?) {
        let config = URLSessionConfiguration.ephemeral
        if let protocolClasses { config.protocolClasses = protocolClasses }
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 30
        config.httpMaximumConnectionsPerHost = 4
        config.httpAdditionalHeaders = ["User-Agent": ForecastAPI.userAgent]
        managedSession = ManagedURLSession(configuration: config, policy: .radar)
        self.disk = disk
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
        request.setValue("application/json", forHTTPHeaderField: "Accept")

        for attempt in 0...Self.maxTimelineRetries {
            try Task.checkCancellation()
            let data: Data
            let response: URLResponse
            do {
                (data, response) = try await managedSession.session.data(for: request)
            } catch {
                if attempt < Self.maxTimelineRetries && HTTPResilience.isRetryableTransportError(error) {
                    let delay = HTTPResilience.retryDelay(attempt: attempt)
                    try await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
                    continue
                }
                throw error
            }
            if let http = response as? HTTPURLResponse,
               HTTPResilience.isRetryableHTTPStatus(http.statusCode),
               attempt < Self.maxTimelineRetries {
                let header = http.value(forHTTPHeaderField: "Retry-After")
                let headerRetry = http.statusCode == 503 ? HTTPResilience.parseRetryAfter(header, minSeconds: 0.1) : nil
                if let headerRetry, headerRetry > 4.0 {
                    try rainViewerCooldown.note(statusCode: 503, retryAfter: header, now: Date())
                }
                let delay = HTTPResilience.retryDelay(attempt: attempt, retryAfter: headerRetry)
                try await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
                continue
            }
            try check(response, isRainViewer: true, data: data, maxBytes: Self.maxTimelineBytes, expectJSON: true)
            return try RainViewerParser.timeline(from: data)
        }
        throw URLError(.badServerResponse)
    }

    func tile(_ address: String) async throws -> IOSRadarTile {
        let isMap = MapTiles.isMap(address)
        if let saved = disk?.data(for: address) {
            if Self.hasValidRasterMagicBytes(saved), let decoded = Self.decode(saved, isMap: isMap) {
                return decoded
            }
            // Evict corrupted or non-raster cached bytes immediately.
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
            try check(response, isRainViewer: !isMap, data: data, maxBytes: Self.maxTileBytes, expectJSON: false)
        } catch IOSRadarTileError.expiredFrame {
            disk?.remove(address)
            throw IOSRadarTileError.expiredFrame
        }
        guard Self.hasValidRasterMagicBytes(data), let decoded = Self.decode(data, isMap: isMap) else {
            throw URLError(.cannotDecodeContentData)
        }
        disk?.store(data, for: address, timeToLive: isMap ? TileDiskCache.mapTimeToLive : TileDiskCache.radarTimeToLive)
        return decoded
    }

    /// Strict PNG / JPEG / WebP raster magic-byte validation so captive-portal HTML/JSON/SVG never poison `TileDiskCache`.
    static func hasValidRasterMagicBytes(_ data: Data) -> Bool {
        let count = data.count
        guard count >= 3 else { return false }
        let b0 = data[data.startIndex]
        let b1 = data[data.index(data.startIndex, offsetBy: 1)]
        let b2 = data[data.index(data.startIndex, offsetBy: 2)]
        // JPEG: FF D8 FF
        if b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF {
            return true
        }
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if count >= 8,
           b0 == 0x89, b1 == 0x50, b2 == 0x4E,
           data[data.index(data.startIndex, offsetBy: 3)] == 0x47,
           data[data.index(data.startIndex, offsetBy: 4)] == 0x0D,
           data[data.index(data.startIndex, offsetBy: 5)] == 0x0A,
           data[data.index(data.startIndex, offsetBy: 6)] == 0x1A,
           data[data.index(data.startIndex, offsetBy: 7)] == 0x0A {
            return true
        }
        // WebP: RIFF....WEBP (>= 12 bytes)
        if count >= 12,
           b0 == 0x52, b1 == 0x49, b2 == 0x46,
           data[data.index(data.startIndex, offsetBy: 3)] == 0x46,
           data[data.index(data.startIndex, offsetBy: 8)] == 0x57,
           data[data.index(data.startIndex, offsetBy: 9)] == 0x45,
           data[data.index(data.startIndex, offsetBy: 10)] == 0x42,
           data[data.index(data.startIndex, offsetBy: 11)] == 0x50 {
            return true
        }
        return false
    }

    private func check(
        _ response: URLResponse,
        isRainViewer: Bool,
        data: Data,
        maxBytes: Int,
        expectJSON: Bool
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
                throw IOSRadarTileError.expiredFrame
            }
            guard (200..<300).contains(http.statusCode) else {
                throw URLError(.badServerResponse)
            }
            // Reject captive-portal HTML intercepts BEFORE resetting cooldowns or caching.
            if IOSForecastService.isCaptivePortalHTML(response: http, data: data) {
                throw URLError(.cannotDecodeContentData)
            }
            if expectJSON && !IOSForecastService.looksLikeJSON(data) {
                throw URLError(.cannotDecodeContentData)
            }
            if !expectJSON && !Self.hasValidRasterMagicBytes(data) {
                throw URLError(.cannotDecodeContentData)
            }
        } else {
            if byteCount > maxBytes {
                throw URLError(.dataLengthExceedsMaximum)
            }
            if IOSForecastService.isCaptivePortalHTML(response: nil, data: data) {
                throw URLError(.cannotDecodeContentData)
            }
            if expectJSON && !IOSForecastService.looksLikeJSON(data) {
                throw URLError(.cannotDecodeContentData)
            }
            if !expectJSON && !Self.hasValidRasterMagicBytes(data) {
                throw URLError(.cannotDecodeContentData)
            }
        }
    }

    private static func decode(_ data: Data, isMap: Bool) -> IOSRadarTile? {
        guard !data.isEmpty, data.count <= maxTileBytes,
              hasValidRasterMagicBytes(data),
              let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        // Inspect header dimensions before decoding full bitmap to reject decompression bombs.
        if let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
           let width = props[kCGImagePropertyPixelWidth] as? Int,
           let height = props[kCGImagePropertyPixelHeight] as? Int,
           (width <= 0 || height <= 0 || width > maxTilePixelDimension || height > maxTilePixelDimension) {
            return nil
        }
        let options = [kCGImageSourceShouldCacheImmediately: true] as CFDictionary
        guard let image = CGImageSourceCreateImageAtIndex(source, 0, options),
              image.width > 0, image.height > 0,
              image.width <= maxTilePixelDimension, image.height <= maxTilePixelDimension else {
            return nil
        }
        return !isMap && isTransparent(image) ? .empty : .image(image)
    }

    /// Fast zero-allocation alpha check so clear-sky RainViewer tiles store `.empty` (0 bytes) instead of ~1 MB bitmaps.
    private static func isTransparent(_ image: CGImage) -> Bool {
        switch image.alphaInfo {
        case .none, .noneSkipFirst, .noneSkipLast:
            return false
        default:
            break
        }
        let width = image.width
        let height = image.height
        guard width > 0, height > 0 else { return true }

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
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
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
        guard drawn else { return false }
        return stride(from: 3, to: pixels.count, by: 4).allSatisfy { pixels[$0] == 0 }
    }
}

/// Manages the interactive Radar map, RainViewer + OSM tiles, playback, storm track, and demo mode.
@MainActor
final class IOSRadarStore: ObservableObject {
    static let speeds = [1, 2]
    private static let frameDuration: TimeInterval = 0.45
    private static let lastFrameDuration: TimeInterval = 1.2
    private static let maxFrameLoadingTime: TimeInterval = 4
    private static let maxRadarTiles = 9
    private static let maxConcurrentRequests = 6
    private static let expiredRefreshCooldown: TimeInterval = 30
    private static let prefetchDebounceDelay: TimeInterval = 0.12
    private static let maxMemoryTileCount = 96
    /// Holds the map of a large iPad and two images of the radar, 9 tiles of 1 MB each. Less would load them forever.
    private static let maxMemoryBytes = 32 * 1024 * 1024

    @Published private(set) var timeline: RadarTimeline?
    @Published var frameIndex: Int = 0
    @Published var camera = RadarCamera(center: WorldPoint(latitude: 40.4165, longitude: -3.7026), zoom: RadarCamera.defaultZoom)
    @Published private(set) var cityPoint = WorldPoint(latitude: 40.4165, longitude: -3.7026)
    @Published var isPlaying = false
    @Published var speed = 1
    @Published var showCityPins = true
    @Published var cityPins: [IOSRadarCityPin] = []
    @Published private(set) var isLoading = false
    @Published private(set) var hasFailed = false
    /// The last failure is that the server of the radar asked to be left alone for a while.
    @Published private(set) var isServerBusy = false
    @Published private(set) var isTimelineStale = false
    @Published private(set) var tileRevision: UInt64 = 0
    @Published private(set) var stormTrack: StormTrack?
    @Published private(set) var isDemoMode = false
    @Published private(set) var isDemoOffline = false

    private let loader: IOSRadarTileLoader
    private var memoryTiles = RadarTileMemoryCache<IOSRadarTile>(
        maxCount: IOSRadarStore.maxMemoryTileCount,
        maxBytes: IOSRadarStore.maxMemoryBytes
    )
    private var inFlight: Set<String> = []
    private var failedBackoff = RadarFailureBackoff()
    private var timelineTask: Task<Void, Never>?
    /// Asks again for the list of images while the radar is on screen: soon when it failed, or later for new ones.
    private var timelineRefreshTask: Task<Void, Never>?
    private var timelineFetchedAt: Date?
    private var lastExpiredRefreshAt: Date?
    private var playbackTask: Task<Void, Never>?
    private var prefetchDebounceTask: Task<Void, Never>?
    private let tileRetryDelay: TimeInterval
    private let timelineFreshFor: TimeInterval
    private let clock: () -> Date
    /// Asks again for the tiles on screen that failed.
    private var missingTilesTask: Task<Void, Never>?
    private var tileTasks: [String: Task<Void, Never>] = [:]
    private var tileRequestTokens: [String: UInt64] = [:]
    private var nextTileToken: UInt64 = 0
    private var pathMonitor: NWPathMonitor?
    private let pathQueue = DispatchQueue(label: "io.github.brunoalumn.skysplit.ios.radar.net", qos: .utility)
    private var networkRecovery = NetworkRecoveryTracker(debounceDelay: 1.0, cooldown: 10.0)
    private var networkRecoveryTask: Task<Void, Never>?
    private var viewportSize = CGSize(width: 390, height: 420)
    private var isActive = false
    private var isPaused = false
    private var resumePlaybackOnActive = false
    private var hasExpiredFrameError = false
    private var memoryWarningObserver: NSObjectProtocol?
    private var clockObserver: NSObjectProtocol?

    /// - Parameters:
    ///   - tileRetryDelay: how long a tile that failed, or the list of images, is left alone.
    ///   - timelineFreshFor: how long after it loaded the list of images is asked for again, for new ones.
    ///   - clock: tells how old the list of images is.
    ///   - protocolClasses: answer the requests instead of the network, in tests.
    init(
        diskCache: TileDiskCache?,
        tileRetryDelay: TimeInterval = 30,
        timelineFreshFor: TimeInterval = 5 * 60,
        clock: @escaping () -> Date = { Date() },
        protocolClasses: [AnyClass]? = nil
    ) {
        self.loader = IOSRadarTileLoader(disk: diskCache, protocolClasses: protocolClasses)
        self.tileRetryDelay = tileRetryDelay
        self.timelineFreshFor = timelineFreshFor
        self.clock = clock
        self.memoryWarningObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.handleMemoryWarning()
            }
        }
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
        if let observer = memoryWarningObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        if let observer = clockObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        pathMonitor?.pathUpdateHandler = nil
        pathMonitor?.cancel()
        networkRecoveryTask?.cancel()
        prefetchDebounceTask?.cancel()
        missingTilesTask?.cancel()
        timelineTask?.cancel()
        timelineRefreshTask?.cancel()
        playbackTask?.cancel()
        tileTasks.values.forEach { $0.cancel() }
    }

    var currentFrame: RadarFrame? {
        guard let timeline, timeline.frames.indices.contains(frameIndex) else { return nil }
        return timeline.frames[frameIndex]
    }

    /// Whether at least one visible basemap tile (or the stylized online demo basemap) is ready to display.
    var hasLoadedMapTiles: Bool {
        if isDemoMode {
            return !isDemoOffline
        }
        return visibleMapTiles(in: viewportSize).contains { tile in
            cachedImage(for: MapTiles.url(for: tile.id)) != nil
        }
    }

    func activate(for city: City, isDemo: Bool, demoOffline: Bool = false) {
        isActive = true
        isPaused = false
        if isDemoMode, !isDemo {
            // The images of the demo are not real. Without any, the list is loaded.
            stopPlayback()
            timeline = nil
            timelineFetchedAt = nil
            hasExpiredFrameError = false
            frameIndex = 0
            stormTrack = nil
        }
        isDemoMode = isDemo
        isDemoOffline = isDemo && demoOffline
        let nextPoint = WorldPoint(latitude: city.latitude, longitude: city.longitude)
        if nextPoint != cityPoint {
            cityPoint = nextPoint
            camera = RadarCamera(center: nextPoint, zoom: RadarCamera.defaultZoom)
            failedBackoff = RadarFailureBackoff()
            cancelInFlightTiles()
        }
        if isDemo {
            stopPathMonitor()
            timelineTask?.cancel()
            timelineTask = nil
            timelineRefreshTask?.cancel()
            timelineRefreshTask = nil
            cancelInFlightTiles()
            if isDemoOffline {
                seedDemoOfflineState()
            } else {
                seedDemoTimeline()
            }
            return
        }
        startPathMonitorIfNeeded()
        loadTimelineIfNeeded()
        schedulePrefetch(delay: 0)
    }

    func pauseForInactive() {
        isPaused = true
        timelineRefreshTask?.cancel()
        timelineRefreshTask = nil
        if isPlaying {
            resumePlaybackOnActive = true
            stopPlayback()
        }
        prefetchDebounceTask?.cancel()
        prefetchDebounceTask = nil
        cancelInFlightTiles()
    }

    func resumeFromInactive(for city: City, isDemo: Bool, demoOffline: Bool = false) {
        let shouldResume = resumePlaybackOnActive
        resumePlaybackOnActive = false
        activate(for: city, isDemo: isDemo, demoOffline: demoOffline)
        if shouldResume, let timeline, timeline.frames.count > 1 {
            startPlayback()
        }
    }

    func deactivate(preservePlaybackIntent: Bool = false, purgeMemory: Bool = false) {
        if preservePlaybackIntent {
            if isPlaying {
                resumePlaybackOnActive = true
            }
        } else {
            resumePlaybackOnActive = false
        }
        isActive = false
        stopPlayback()
        stopPathMonitor()
        prefetchDebounceTask?.cancel()
        prefetchDebounceTask = nil
        timelineTask?.cancel()
        timelineTask = nil
        timelineRefreshTask?.cancel()
        timelineRefreshTask = nil
        isLoading = false
        cancelInFlightTiles()
        if purgeMemory {
            memoryTiles.removeAll()
        }
    }

    private func startPathMonitorIfNeeded() {
        guard pathMonitor == nil else { return }
        networkRecovery.reset()
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            let isSatisfied = path.status == .satisfied
            Task { @MainActor [weak self] in
                self?.handleNetworkPathUpdate(isSatisfied: isSatisfied)
            }
        }
        pathMonitor = monitor
        monitor.start(queue: pathQueue)
    }

    private func stopPathMonitor() {
        pathMonitor?.pathUpdateHandler = nil
        pathMonitor?.cancel()
        pathMonitor = nil
        networkRecoveryTask?.cancel()
        networkRecoveryTask = nil
        networkRecovery.reset()
    }

    private func handleNetworkPathUpdate(isSatisfied: Bool) {
        guard isActive, !isDemoMode else { return }
        switch networkRecovery.handlePathChange(isSatisfied: isSatisfied) {
        case .none:
            break
        case .cancelPending:
            networkRecoveryTask?.cancel()
            networkRecoveryTask = nil
        case let .scheduleRecovery(delay):
            networkRecoveryTask?.cancel()
            networkRecoveryTask = Task { [weak self] in
                if delay > 0 {
                    try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
                }
                guard let self, !Task.isCancelled, self.isActive, !self.isDemoMode else { return }
                self.networkRecoveryTask = nil
                let now = self.clock()
                self.syncTimelineStaleness(now: now)
                let expired = self.timeline?.isExpired(now: now) ?? true
                let needsRecovery = self.timeline == nil || self.hasFailed || self.isTimelineStale || expired || self.hasMissingVisibleTiles(now: now)
                if self.networkRecovery.consumeScheduledRecovery(
                    needsRecovery: needsRecovery,
                    isAlreadyRefreshing: self.isLoading
                ) {
                    self.failedBackoff = RadarFailureBackoff()
                    if self.timeline == nil || self.hasFailed || self.isTimelineStale || expired {
                        self.loadTimeline(force: true)
                    }
                    self.schedulePrefetch(delay: 0)
                }
            }
        }
    }

    private func hasMissingVisibleTiles(now: Date) -> Bool {
        visibleTileAddresses().contains { failedBackoff.isActive($0, now: now) || !memoryTiles.contains($0) }
    }

    var canZoomIn: Bool {
        camera.zoom < RadarCamera.maxZoom
    }

    var canZoomOut: Bool {
        camera.zoom > RadarCamera.minZoom
    }

    private func cancelInFlightTiles() {
        missingTilesTask?.cancel()
        missingTilesTask = nil
        tileTasks.values.forEach { $0.cancel() }
        tileTasks.removeAll()
        tileRequestTokens.removeAll()
        inFlight.removeAll()
    }

    private func cancelObsoleteInFlightTiles(keeping needed: Set<String>, preserveBaseMap: Bool) {
        for (address, task) in tileTasks {
            if needed.contains(address) { continue }
            if preserveBaseMap && MapTiles.isMap(address) { continue }
            task.cancel()
            tileTasks.removeValue(forKey: address)
            tileRequestTokens.removeValue(forKey: address)
            inFlight.remove(address)
        }
    }

    private func handleMemoryWarning() {
        if isActive && !isDemoMode {
            let visibleKeys = Set(neededAddresses())
            memoryTiles.retainOnly(visibleKeys)
        } else {
            memoryTiles.removeAll()
        }
        tileRevision &+= 1
    }

    func recenter() {
        camera = RadarCamera(center: cityPoint, zoom: RadarCamera.defaultZoom)
        cancelObsoleteInFlightTiles(keeping: Set(neededAddresses()), preserveBaseMap: false)
        schedulePrefetch(delay: 0)
    }

    func updateViewport(_ size: CGSize) {
        guard size.width > 10, size.height > 10 else { return }
        let changed = abs(size.width - viewportSize.width) > 4 || abs(size.height - viewportSize.height) > 4
        viewportSize = size
        if changed && isActive && !isDemoMode {
            schedulePrefetch(delay: 0.08)
        }
    }

    func pan(by translation: CGSize) {
        camera = camera.panned(byX: Double(translation.width), y: Double(translation.height), tileSize: Double(RadarTimeline.tileSize))
        guard isActive, !isDemoMode else { return }
        cancelObsoleteInFlightTiles(keeping: Set(neededAddresses()), preserveBaseMap: false)
        schedulePrefetch(delay: Self.prefetchDebounceDelay)
    }

    func zoom(by factor: Double) {
        camera = camera.zoomed(by: factor, tileSize: Double(RadarTimeline.tileSize))
        guard isActive, !isDemoMode else { return }
        cancelObsoleteInFlightTiles(keeping: Set(neededAddresses()), preserveBaseMap: false)
        schedulePrefetch(delay: Self.prefetchDebounceDelay)
    }

    func zoomStep(_ delta: Double) {
        camera = camera.zoomed(to: camera.zoom + delta, tileSize: Double(RadarTimeline.tileSize))
        guard isActive, !isDemoMode else { return }
        cancelObsoleteInFlightTiles(keeping: Set(neededAddresses()), preserveBaseMap: false)
        schedulePrefetch(delay: Self.prefetchDebounceDelay)
    }

    func togglePlayback() {
        resumePlaybackOnActive = false
        if isPlaying {
            stopPlayback()
        } else {
            startPlayback()
        }
    }

    func cycleSpeed() {
        speed = speed == 1 ? 2 : 1
    }

    func selectFrame(_ index: Int) {
        guard let timeline, !timeline.frames.isEmpty else { return }
        if isPlaying {
            stopPlayback()
        }
        let next = timeline.clampedIndex(index)
        let changed = next != frameIndex
        frameIndex = next
        guard !isDemoMode else { return }
        let now = clock()
        syncTimelineStaleness(now: now)
        if timeline.areImagesOld(now: now) {
            handleExpiredManifest(now: now)
        }
        if changed {
            cancelObsoleteInFlightTiles(keeping: Set(neededAddresses()), preserveBaseMap: true)
        }
        schedulePrefetch(delay: changed ? Self.prefetchDebounceDelay : 0)
    }

    func cachedImage(for address: String) -> CGImage? {
        guard let tile = memoryTiles.peek(address), case let .image(img) = tile else { return nil }
        return img
    }

    /// Returns the best available radar tile image for `tileID`, falling back to adjacent frames while loading
    /// (and returning `nil` immediately when the current frame decoded as transparent `.empty`).
    func displayedRadarImage(for tileID: TileID) -> CGImage? {
        guard let timeline else { return nil }
        for frame in [frameIndex, frameIndex - 1, frameIndex + 1, frameIndex - 2] {
            guard timeline.frames.indices.contains(frame) else { continue }
            let url = timeline.tileURL(frame: timeline.frames[frame], tile: tileID)
            switch memoryTiles.peek(url) {
            case let .image(image)?:
                return image
            case .empty?:
                return nil
            case nil:
                continue
            }
        }
        return nil
    }

    func visibleMapTiles(in size: CGSize) -> [VisibleTile] {
        let zoom = min(max(Int(camera.zoom.rounded()), 1), MapTiles.maxZoom)
        return camera.visibleTiles(
            tileZoom: zoom,
            width: Double(size.width),
            height: Double(size.height),
            tileSize: Double(RadarTimeline.tileSize)
        )
    }

    func visibleRadarTiles(in size: CGSize) -> [VisibleTile] {
        guard timeline != nil else { return [] }
        let zoom = camera.tileZoom(
            maxZoom: RadarTimeline.maxTileZoom,
            maxTiles: Self.maxRadarTiles,
            width: Double(size.width),
            height: Double(size.height),
            tileSize: Double(RadarTimeline.tileSize)
        )
        return camera.visibleTiles(
            tileZoom: zoom,
            width: Double(size.width),
            height: Double(size.height),
            tileSize: Double(RadarTimeline.tileSize)
        )
    }

    func reload() {
        if isDemoMode {
            if isDemoOffline {
                seedDemoOfflineState()
            } else {
                seedDemoTimeline()
            }
            return
        }
        failedBackoff = RadarFailureBackoff()
        hasFailed = false
        isServerBusy = false
        syncTimelineStaleness(now: clock())
        lastExpiredRefreshAt = nil
        loadTimeline(force: true)
        schedulePrefetch(delay: 0)
    }

    private func syncTimelineStaleness(now: Date) {
        isTimelineStale = timeline.map { hasExpiredFrameError || $0.areImagesOld(now: now) } ?? false
    }

    private func handleSystemClockDidChange() {
        guard !isDemoMode else { return }
        let now = clock()
        syncTimelineStaleness(now: now)
        guard isActive, !isPaused, let current = timeline else { return }
        if !hasExpiredFrameError && !current.isExpired(now: now) {
            timelineTask?.cancel()
            timelineTask = nil
            timelineRefreshTask?.cancel()
            timelineRefreshTask = nil
            isLoading = false
            hasFailed = false
            isServerBusy = false
            if let timelineFetchedAt {
                let age = max(0, now.timeIntervalSince(timelineFetchedAt))
                scheduleTimelineRefresh(after: max(0, timelineFreshFor - age), force: false)
            }
            return
        }
        if current.isExpired(now: now) {
            loadTimeline(force: false, isAutomatic: true)
        }
    }

    private func loadTimelineIfNeeded() {
        let now = clock()
        syncTimelineStaleness(now: now)
        let isStale = timelineFetchedAt.map { now.timeIntervalSince($0) >= timelineFreshFor } ?? true
        let isExpired = timeline?.isExpired(now: now) ?? true
        if timeline != nil && !hasExpiredFrameError && !isExpired && !isTimelineStale && hasFailed {
            hasFailed = false
            isServerBusy = false
        }
        // Images called old while the clock was ahead are re-checked without forcing an offline error.
        if timeline == nil || hasFailed || isStale || isExpired || isTimelineStale {
            loadTimeline(force: (isExpired || hasExpiredFrameError) && timeline != nil)
        } else if timelineTask == nil, let timelineFetchedAt {
            // The age is negative when the clock was set back.
            let age = max(0, now.timeIntervalSince(timelineFetchedAt))
            scheduleTimelineRefresh(after: timelineFreshFor - age, force: false)
        }
    }

    /// Triggers a 30-second debounced RainViewer manifest refresh when displayed frames expire (`>= 30 min`) or return HTTP 404/410.
    private func handleExpiredManifest(now: Date? = nil) {
        let now = now ?? clock()
        guard isActive, !isDemoMode else { return }
        syncTimelineStaleness(now: now)
        if !isTimelineStale {
            isTimelineStale = true
        }
        if timelineTask != nil { return }
        if let last = lastExpiredRefreshAt {
            let elapsed = now.timeIntervalSince(last)
            if elapsed >= 0 && elapsed < Self.expiredRefreshCooldown {
                return
            }
        }
        lastExpiredRefreshAt = now
        loadTimeline(force: true)
    }

    /// - Parameter isAutomatic: nobody asked for it, so what is on screen stays until the list has loaded.
    private func loadTimeline(force: Bool, isAutomatic: Bool = false) {
        if !force, timelineTask != nil { return }
        timelineTask?.cancel()
        timelineRefreshTask?.cancel()
        timelineRefreshTask = nil
        if !isAutomatic {
            isLoading = true
            hasFailed = false
        }
        timelineTask = Task { [weak self] in
            guard let self else { return }
            do {
                let loaded = try await self.loader.timeline()
                guard !Task.isCancelled else { return }
                let now = self.clock()
                let previousTimeline = self.timeline
                let previousIndex = self.frameIndex
                self.timelineFetchedAt = now
                if loaded != previousTimeline {
                    self.hasExpiredFrameError = false
                    let nextIndex = RadarTimeline.resolvedFrameIndex(
                        previousTimeline: previousTimeline,
                        previousIndex: previousIndex,
                        newTimeline: loaded,
                        isPlaying: self.isPlaying
                    )
                    self.timeline = loaded
                    self.frameIndex = nextIndex
                    if loaded.frames.count < 2 {
                        self.stopPlayback()
                    }
                    self.failedBackoff.removeAll { !MapTiles.isMap($0) }
                }
                self.syncTimelineStaleness(now: now)
                self.isLoading = false
                self.hasFailed = false
                self.isServerBusy = false
                self.schedulePrefetch(delay: 0)
                self.scheduleTimelineRefresh(after: self.timelineFreshFor, force: false)
            } catch {
                guard !Task.isCancelled else { return }
                self.isLoading = false
                let now = self.clock()
                self.syncTimelineStaleness(now: now)
                let stillNeedsForce = force && (
                    self.timeline == nil
                        || self.hasExpiredFrameError
                        || self.isTimelineStale
                        || (self.timeline?.isExpired(now: now) ?? true)
                )
                self.isServerBusy = error is ServerBusy
                self.hasFailed = self.timeline == nil || stillNeedsForce
                let delay = self.hasFailed ? self.tileRetryDelay : self.timelineFreshFor
                self.scheduleTimelineRefresh(after: Self.listRetryWait(after: error, delay: delay), force: stillNeedsForce)
            }
            self.timelineTask = nil
        }
    }

    /// A server that is busy is not asked more often than one that isn't.
    nonisolated static func listRetryWait(after error: Error, delay: TimeInterval) -> TimeInterval {
        max(retryWait(after: error, delay: delay), delay)
    }

    private func scheduleTimelineRefresh(after delay: TimeInterval, force: Bool) {
        timelineRefreshTask?.cancel()
        timelineRefreshTask = nil
        guard isActive, !isPaused, !isDemoMode else { return }
        timelineRefreshTask = Task { [weak self] in
            // A bit later, so that the server's wait is surely over.
            try? await Task.sleep(nanoseconds: UInt64((delay + 0.05) * 1_000_000_000))
            guard let self, !Task.isCancelled, self.isActive, !self.isPaused, !self.isDemoMode else { return }
            self.timelineRefreshTask = nil
            self.loadTimeline(force: force, isAutomatic: true)
        }
    }

    private func visibleTileAddresses() -> [String] {
        var addresses: [String] = []
        for tile in visibleMapTiles(in: viewportSize) {
            addresses.append(MapTiles.url(for: tile.id))
        }
        return addresses + radarAddresses(frame: frameIndex)
    }

    private func radarAddresses(frame: Int) -> [String] {
        guard let timeline, timeline.frames.indices.contains(frame) else { return [] }
        return visibleRadarTiles(in: viewportSize).map { timeline.tileURL(frame: timeline.frames[frame], tile: $0.id) }
    }

    /// What is on screen, then the next image while playing.
    private func neededAddresses() -> [String] {
        guard isPlaying, let timeline, timeline.frames.count > 1 else { return visibleTileAddresses() }
        return visibleTileAddresses() + radarAddresses(frame: (frameIndex + 1) % timeline.frames.count)
    }

    /// Whether everything the map needs for this image is there, or failed by itself.
    private func isFrameLoaded(_ frame: Int) -> Bool {
        let now = Date()
        return radarAddresses(frame: frame).allSatisfy { memoryTiles.contains($0) || failedBackoff.hasFailed($0, now: now) }
    }

    private func schedulePrefetch(delay: TimeInterval) {
        guard isActive, !isDemoMode else { return }
        prefetchDebounceTask?.cancel()
        if delay <= 0 {
            prefetchDebounceTask = nil
            prefetchVisibleTiles()
            return
        }
        prefetchDebounceTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            guard let self, !Task.isCancelled, self.isActive, !self.isDemoMode else { return }
            self.prefetchDebounceTask = nil
            self.prefetchVisibleTiles()
        }
    }

    func prefetchVisibleTiles() {
        guard isActive, !isDemoMode else { return }
        let addresses = neededAddresses()
        let protectedKeys = Set(addresses)
        let now = Date()
        failedBackoff.prune(now: now)
        for address in addresses {
            // Rain images may wait a minute for the limit of their server: the map does not wait with them.
            let isMap = MapTiles.isMap(address)
            guard inFlight.count(where: { MapTiles.isMap($0) == isMap }) < Self.maxConcurrentRequests else { continue }
            if memoryTiles.contains(address) || inFlight.contains(address) || failedBackoff.isActive(address, now: now) {
                continue
            }
            inFlight.insert(address)
            nextTileToken &+= 1
            let token = nextTileToken
            tileRequestTokens[address] = token
            let task = Task { [weak self] in
                guard let self else { return }
                do {
                    let decoded = try await self.loader.tile(address)
                    guard !Task.isCancelled, self.tileRequestTokens[address] == token else { return }
                    self.memoryTiles.insert(
                        decoded,
                        for: address,
                        bytes: decoded.decodedBytes,
                        protectedKeys: protectedKeys
                    )
                    self.inFlight.remove(address)
                    self.tileTasks.removeValue(forKey: address)
                    self.tileRequestTokens.removeValue(forKey: address)
                    self.tileRevision &+= 1
                    if self.isActive && !self.isDemoMode {
                        self.prefetchVisibleTiles()
                    }
                } catch IOSRadarTileError.expiredFrame {
                    guard !Task.isCancelled, self.tileRequestTokens[address] == token else { return }
                    self.inFlight.remove(address)
                    self.tileTasks.removeValue(forKey: address)
                    self.tileRequestTokens.removeValue(forKey: address)
                    self.failedBackoff.record(address, now: Date(), cooldown: 300)
                    self.hasExpiredFrameError = true
                    self.handleExpiredManifest(now: self.clock())
                    // The tiles of the map may still be waiting for their turn.
                    self.prefetchVisibleTiles()
                } catch {
                    guard !Task.isCancelled, self.tileRequestTokens[address] == token else { return }
                    self.inFlight.remove(address)
                    self.tileTasks.removeValue(forKey: address)
                    self.tileRequestTokens.removeValue(forKey: address)
                    let wait = retryWait(after: error, delay: self.tileRetryDelay)
                    self.failedBackoff.record(address, now: Date(), cooldown: wait, isTemporary: isTemporaryFailure(error))
                    if self.isActive && !self.isDemoMode {
                        self.prefetchVisibleTiles()
                    }
                }
            }
            tileTasks[address] = task
        }
        scheduleMissingTiles()
    }

    /// The map would keep its holes until it moves otherwise.
    private func scheduleMissingTiles() {
        missingTilesTask?.cancel()
        missingTilesTask = nil
        let now = Date()
        guard !failedBackoff.isEmpty, let next = failedBackoff.nextExpiry(of: neededAddresses(), now: now) else { return }
        missingTilesTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64((next.timeIntervalSince(now) + 0.05) * 1_000_000_000))
            guard let self, !Task.isCancelled else { return }
            self.prefetchVisibleTiles()
        }
    }

    private func startPlayback() {
        guard let timeline, timeline.frames.count > 1 else { return }
        isPlaying = true
        schedulePrefetch(delay: 0)
        playbackTask?.cancel()
        playbackTask = Task { [weak self] in
            var loopStart = self?.frameIndex ?? 0
            while !Task.isCancelled {
                guard let self, self.isPlaying, let tl = self.timeline, tl.frames.count > 1 else { break }
                if !self.isDemoMode {
                    let now = self.clock()
                    self.syncTimelineStaleness(now: now)
                    if tl.areImagesOld(now: now) {
                        self.handleExpiredManifest(now: now)
                    }
                }
                let isLast = self.frameIndex >= tl.frames.count - 1
                let delay = (isLast ? Self.lastFrameDuration : Self.frameDuration) / Double(max(self.speed, 1))
                try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
                // Rather a pause than an image with holes in it.
                var waited: TimeInterval = 0
                while !self.isDemoMode,
                      // The list may have been refreshed in the meantime.
                      !self.isFrameLoaded(RadarPlayback.following(self.frameIndex, count: self.timeline?.frames.count ?? 0)),
                      waited < Self.maxFrameLoadingTime, !Task.isCancelled, self.isPlaying {
                    try? await Task.sleep(nanoseconds: 100_000_000)
                    waited += 0.1
                }
                guard !Task.isCancelled, self.isPlaying, let currentTL = self.timeline, !currentTL.frames.isEmpty else { break }
                let count = currentTL.frames.count
                // Then it repeats those that have loaded.
                self.frameIndex = RadarPlayback.next(after: self.frameIndex, count: count, loopStart: &loopStart) {
                    self.isDemoMode || self.isFrameLoaded($0)
                }
                if !self.isDemoMode {
                    self.prefetchVisibleTiles()
                }
            }
        }
    }

    private func stopPlayback() {
        isPlaying = false
        playbackTask?.cancel()
        playbackTask = nil
    }

    private func seedDemoOfflineState() {
        stopPlayback()
        timeline = nil
        frameIndex = 0
        stormTrack = nil
        isLoading = false
        hasFailed = true
        isServerBusy = false
        hasExpiredFrameError = false
        timelineFetchedAt = nil
        isTimelineStale = false
    }

    private func seedDemoTimeline() {
        hasExpiredFrameError = false
        timelineFetchedAt = nil
        let now = Date()
        let base = Date(timeIntervalSince1970: floor(now.timeIntervalSince1970 / 600) * 600)
        var frames: [RadarFrame] = []
        for idx in -6...3 {
            let t = base.addingTimeInterval(Double(idx) * 600)
            frames.append(RadarFrame(
                time: t,
                path: "/v2/radar/\(Int(t.timeIntervalSince1970))",
                isForecast: idx > 0
            ))
        }
        timeline = RadarTimeline(host: "https://tilecache.rainviewer.com", frames: frames)
        frameIndex = 6
        let args = ProcessInfo.processInfo.arguments
        let env = ProcessInfo.processInfo.environment
        let suppressStorm = args.contains("-demo-no-storm")
            || args.contains("--demo-no-storm")
            || env["SKYSPLIT_DEMO_NO_STORM"] == "1"
        if suppressStorm {
            stormTrack = nil
        } else {
            let demoBearing: Double = {
                if let idx = args.firstIndex(of: "-demo-storm-bearing"), idx + 1 < args.count,
                   let val = Double(args[idx + 1]), val.isFinite {
                    return val
                }
                if let idx = args.firstIndex(of: "--demo-storm-bearing"), idx + 1 < args.count,
                   let val = Double(args[idx + 1]), val.isFinite {
                    return val
                }
                if let raw = env["SKYSPLIT_DEMO_STORM_BEARING"], let val = Double(raw), val.isFinite {
                    return val
                }
                return 62
            }()
            stormTrack = StormTrack(bearingToDegrees: demoBearing, speedMs: 11.4, correlation: 0.86)
        }
        isLoading = false
        hasFailed = false
        isServerBusy = false
        isTimelineStale = false
    }
}
