// SPDX-License-Identifier: LGPL-3.0-only
import CoreGraphics
import Foundation
import ImageIO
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

    private let managedSession: ManagedURLSession
    private let disk: TileDiskCache?
    private var limiter = RateLimiter(maxRequests: 90, window: 60)
    private var rainViewerCooldownUntil: Date?

    init(disk: TileDiskCache?) {
        let config = URLSessionConfiguration.ephemeral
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
        if let until = rainViewerCooldownUntil {
            if until.timeIntervalSinceNow > 0 && until.timeIntervalSinceNow <= 300 {
                throw URLError(.resourceUnavailable)
            }
            rainViewerCooldownUntil = nil
        }
        guard NetworkSecurity.isAllowedURL(RainViewerParser.timelineURL, policy: .radar) else {
            throw URLError(.badURL)
        }
        var request = URLRequest(url: RainViewerParser.timelineURL)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        let (data, response) = try await managedSession.session.data(for: request)
        try check(response, isRainViewer: true, byteCount: data.count, maxBytes: Self.maxTimelineBytes)
        return try RainViewerParser.timeline(from: data)
    }

    func tile(_ address: String) async throws -> IOSRadarTile {
        let isMap = MapTiles.isMap(address)
        if let saved = disk?.data(for: address) {
            if let decoded = Self.decode(saved, isMap: isMap) { return decoded }
            disk?.remove(address)
        }
        guard let url = URL(string: address), NetworkSecurity.isAllowedURL(url, policy: .radar) else {
            throw URLError(.badURL)
        }
        if !isMap {
            if let until = rainViewerCooldownUntil, until.timeIntervalSinceNow > 0 && until.timeIntervalSinceNow <= 300 {
                throw URLError(.resourceUnavailable)
            }
            let wait = limiter.reserve(now: Date())
            if wait > 0 { try await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000)) }
        }
        let (data, response) = try await managedSession.session.data(from: url)
        do {
            try check(response, isRainViewer: !isMap, byteCount: data.count, maxBytes: Self.maxTileBytes)
        } catch IOSRadarTileError.expiredFrame {
            disk?.remove(address)
            throw IOSRadarTileError.expiredFrame
        }
        guard let decoded = Self.decode(data, isMap: isMap) else {
            throw URLError(.cannotDecodeContentData)
        }
        disk?.store(data, for: address, timeToLive: isMap ? TileDiskCache.mapTimeToLive : TileDiskCache.radarTimeToLive)
        return decoded
    }

    private func check(_ response: URLResponse, isRainViewer: Bool, byteCount: Int, maxBytes: Int) throws {
        if let http = response as? HTTPURLResponse {
            if http.expectedContentLength > Int64(maxBytes) || byteCount > maxBytes {
                throw URLError(.dataLengthExceedsMaximum)
            }
            if http.statusCode == 429 {
                if isRainViewer {
                    let retryAfter = HTTPResilience.parseRetryAfter(
                        http.value(forHTTPHeaderField: "Retry-After"),
                        minSeconds: 10,
                        maxSeconds: 300
                    )
                    rainViewerCooldownUntil = Date().addingTimeInterval(min(max(retryAfter ?? 30, 10), 300))
                }
                throw URLError(.resourceUnavailable)
            }
            if isRainViewer && (http.statusCode == 404 || http.statusCode == 410) {
                throw IOSRadarTileError.expiredFrame
            }
            guard (200..<300).contains(http.statusCode) else {
                throw URLError(.badServerResponse)
            }
            if isRainViewer { rainViewerCooldownUntil = nil }
        } else if byteCount > maxBytes {
            throw URLError(.dataLengthExceedsMaximum)
        }
    }

    private static func decode(_ data: Data, isMap: Bool) -> IOSRadarTile? {
        guard !data.isEmpty, data.count <= maxTileBytes,
              let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options = [kCGImageSourceShouldCacheImmediately: true] as CFDictionary
        guard let image = CGImageSourceCreateImageAtIndex(source, 0, options),
              image.width > 0, image.height > 0,
              image.width <= maxTilePixelDimension, image.height <= maxTilePixelDimension else {
            return nil
        }
        return .image(image)
    }
}

/// Manages the interactive Radar map, RainViewer + OSM tiles, playback, storm track, and demo mode.
@MainActor
final class IOSRadarStore: ObservableObject {
    static let speeds = [1, 2]
    private static let frameDuration: TimeInterval = 0.45
    private static let lastFrameDuration: TimeInterval = 1.2
    private static let maxRadarTiles = 9
    private static let maxConcurrentRequests = 6
    private static let timelineFreshFor: TimeInterval = 600
    private static let maxMemoryTileCount = 96
    private static let maxMemoryBytes = 16 * 1024 * 1024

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
    @Published private(set) var tileRevision: UInt64 = 0
    @Published private(set) var stormTrack: StormTrack?
    @Published private(set) var isDemoMode = false

    private let loader: IOSRadarTileLoader
    private var memoryTiles = RadarTileMemoryCache<IOSRadarTile>(
        maxCount: IOSRadarStore.maxMemoryTileCount,
        maxBytes: IOSRadarStore.maxMemoryBytes
    )
    private var inFlight: Set<String> = []
    private var failedBackoff = RadarFailureBackoff()
    private var timelineTask: Task<Void, Never>?
    private var timelineFetchedAt: Date?
    private var playbackTask: Task<Void, Never>?
    private var tileTasks: [String: Task<Void, Never>] = [:]
    private var viewportSize = CGSize(width: 390, height: 420)
    private var isActive = false
    private var resumePlaybackOnActive = false
    private var memoryWarningObserver: NSObjectProtocol?

    init(diskCache: TileDiskCache?) {
        self.loader = IOSRadarTileLoader(disk: diskCache)
        self.memoryWarningObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.handleMemoryWarning()
            }
        }
    }

    deinit {
        if let observer = memoryWarningObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        timelineTask?.cancel()
        playbackTask?.cancel()
        tileTasks.values.forEach { $0.cancel() }
    }

    var currentFrame: RadarFrame? {
        guard let timeline, timeline.frames.indices.contains(frameIndex) else { return nil }
        return timeline.frames[frameIndex]
    }

    func activate(for city: City, isDemo: Bool) {
        isActive = true
        isDemoMode = isDemo
        let nextPoint = WorldPoint(latitude: city.latitude, longitude: city.longitude)
        if nextPoint != cityPoint {
            cityPoint = nextPoint
            camera = RadarCamera(center: nextPoint, zoom: RadarCamera.defaultZoom)
        }
        if isDemo {
            seedDemoTimeline()
            return
        }
        loadTimelineIfNeeded()
        prefetchVisibleTiles()
    }

    func pauseForInactive() {
        if isPlaying {
            resumePlaybackOnActive = true
            stopPlayback()
        }
        cancelInFlightTiles()
    }

    func resumeFromInactive(for city: City, isDemo: Bool) {
        let shouldResume = resumePlaybackOnActive
        resumePlaybackOnActive = false
        activate(for: city, isDemo: isDemo)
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
        timelineTask?.cancel()
        timelineTask = nil
        isLoading = false
        cancelInFlightTiles()
        if purgeMemory {
            memoryTiles.removeAll()
        }
    }

    private func cancelInFlightTiles() {
        tileTasks.values.forEach { $0.cancel() }
        tileTasks.removeAll()
        inFlight.removeAll()
    }

    private func handleMemoryWarning() {
        if isActive && !isDemoMode {
            let visibleKeys = Set(visibleTileAddresses())
            memoryTiles.retainOnly(visibleKeys)
        } else {
            memoryTiles.removeAll()
        }
        tileRevision &+= 1
    }

    func recenter() {
        camera = RadarCamera(center: cityPoint, zoom: RadarCamera.defaultZoom)
        prefetchVisibleTiles()
    }

    func updateViewport(_ size: CGSize) {
        guard size.width > 10, size.height > 10 else { return }
        let changed = abs(size.width - viewportSize.width) > 4 || abs(size.height - viewportSize.height) > 4
        viewportSize = size
        if changed && isActive && !isDemoMode {
            prefetchVisibleTiles()
        }
    }

    func pan(by translation: CGSize) {
        camera = camera.panned(byX: Double(translation.width), y: Double(translation.height), tileSize: Double(RadarTimeline.tileSize))
        prefetchVisibleTiles()
    }

    func zoom(by factor: Double) {
        camera = camera.zoomed(by: factor, tileSize: Double(RadarTimeline.tileSize))
        prefetchVisibleTiles()
    }

    func zoomStep(_ delta: Double) {
        camera = camera.zoomed(to: camera.zoom + delta, tileSize: Double(RadarTimeline.tileSize))
        prefetchVisibleTiles()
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
        guard let timeline, timeline.frames.indices.contains(index) else { return }
        frameIndex = index
        prefetchVisibleTiles()
    }

    func cachedImage(for address: String) -> CGImage? {
        guard let tile = memoryTiles.peek(address), case let .image(img) = tile else { return nil }
        return img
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
            seedDemoTimeline()
            return
        }
        failedBackoff = RadarFailureBackoff()
        hasFailed = false
        loadTimeline(force: true)
        prefetchVisibleTiles()
    }

    private func loadTimelineIfNeeded() {
        let isStale = timelineFetchedAt.map { Date().timeIntervalSince($0) >= Self.timelineFreshFor } ?? true
        if timeline == nil || hasFailed || isStale {
            loadTimeline(force: false)
        }
    }

    private func loadTimeline(force: Bool) {
        if !force, timelineTask != nil { return }
        timelineTask?.cancel()
        isLoading = true
        hasFailed = false
        timelineTask = Task { [weak self] in
            guard let self else { return }
            do {
                let loaded = try await self.loader.timeline()
                guard !Task.isCancelled else { return }
                self.timeline = loaded
                self.timelineFetchedAt = Date()
                if loaded.frames.isEmpty {
                    self.frameIndex = 0
                } else {
                    self.frameIndex = min(max(0, loaded.latestPastIndex), loaded.frames.count - 1)
                }
                self.isLoading = false
                self.hasFailed = false
                self.prefetchVisibleTiles()
            } catch {
                guard !Task.isCancelled else { return }
                self.isLoading = false
                let timelineExpired = self.timelineFetchedAt.map { Date().timeIntervalSince($0) >= Self.timelineFreshFor } ?? true
                self.hasFailed = self.timeline == nil || force || timelineExpired
            }
            self.timelineTask = nil
        }
    }

    private func visibleTileAddresses() -> [String] {
        var addresses: [String] = []
        for tile in visibleMapTiles(in: viewportSize) {
            addresses.append(MapTiles.url(for: tile.id))
        }
        if let timeline, let frame = currentFrame {
            for tile in visibleRadarTiles(in: viewportSize) {
                addresses.append(timeline.tileURL(frame: frame, tile: tile.id))
            }
        }
        return addresses
    }

    func prefetchVisibleTiles() {
        guard isActive, !isDemoMode else { return }
        let addresses = visibleTileAddresses()
        let protectedKeys = Set(addresses)
        let now = Date()
        for address in addresses {
            guard inFlight.count < Self.maxConcurrentRequests else { break }
            if memoryTiles.contains(address) || inFlight.contains(address) || failedBackoff.isActive(address, now: now) {
                continue
            }
            inFlight.insert(address)
            let task = Task { [weak self] in
                guard let self else { return }
                do {
                    let decoded = try await self.loader.tile(address)
                    guard !Task.isCancelled else { return }
                    self.memoryTiles.insert(
                        decoded,
                        for: address,
                        bytes: decoded.decodedBytes,
                        protectedKeys: protectedKeys
                    )
                    self.inFlight.remove(address)
                    self.tileTasks.removeValue(forKey: address)
                    self.tileRevision &+= 1
                    if self.isActive && !self.isDemoMode {
                        self.prefetchVisibleTiles()
                    }
                } catch IOSRadarTileError.expiredFrame {
                    self.inFlight.remove(address)
                    self.tileTasks.removeValue(forKey: address)
                    self.failedBackoff.record(address, now: Date(), cooldown: 300)
                    if self.timelineTask == nil {
                        self.loadTimeline(force: false)
                    }
                } catch {
                    self.inFlight.remove(address)
                    self.tileTasks.removeValue(forKey: address)
                    self.failedBackoff.record(address, now: Date(), cooldown: 30)
                    if self.isActive && !self.isDemoMode {
                        self.prefetchVisibleTiles()
                    }
                }
            }
            tileTasks[address] = task
        }
    }

    private func startPlayback() {
        guard let timeline, timeline.frames.count > 1 else { return }
        isPlaying = true
        playbackTask?.cancel()
        playbackTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, self.isPlaying, let tl = self.timeline, !tl.frames.isEmpty else { break }
                let isLast = self.frameIndex == tl.frames.count - 1
                let delay = (isLast ? Self.lastFrameDuration : Self.frameDuration) / Double(max(self.speed, 1))
                try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
                guard !Task.isCancelled, self.isPlaying else { break }
                self.frameIndex = (self.frameIndex + 1) % tl.frames.count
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

    private func seedDemoTimeline() {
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
        stormTrack = StormTrack(bearingToDegrees: 62, speedMs: 11.4, correlation: 0.86)
        isLoading = false
        hasFailed = false
    }
}
