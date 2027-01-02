// SPDX-License-Identifier: LGPL-3.0-only
//
// What the store of the Mac app shows from saved forecasts and refused requests. Run it with ./test.sh
// Preferences are in memory, files in a temporary folder, and no request leaves the Mac.
import Combine
import Foundation

private final class FakeServer: URLProtocol {
    /// Never answers if nil.
    nonisolated(unsafe) static var status: Int?

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        guard let status = Self.status else { return }
        let response = HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data("{}".utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}

/// Refuses each tile of the map once, then sends an image. Rain images never answer, and their list fails unless
/// `hasRain`. With `isBusy`, it asks to be left alone for 10 minutes instead.
private final class FlakyTileServer: URLProtocol {
    nonisolated(unsafe) private static var asked: Set<String> = []
    nonisolated(unsafe) private static var hasRain = false
    nonisolated(unsafe) private static var isBusy = false
    nonisolated(unsafe) private static var rainStatus: Int? = nil
    nonisolated(unsafe) private static var requests = 0

    static var requestCount: Int { lock.withLock { requests } }

    private static let lock = NSLock()
    private static let image = Data(base64Encoded: "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAD0lEQVR4nGOYiQMwDC0JANZccsFhdpeBAAAAAElFTkSuQmCC")!

    private static var list: Data {
        let now = Int(Date().timeIntervalSince1970)
        let past = [1200, 600, 0].map { #"{"time":\#(now - $0),"path":"/v2/radar/\#(now - $0)"}"# }.joined(separator: ",")
        return Data(#"{"host":"https://tilecache.rainviewer.com","radar":{"past":[\#(past)],"nowcast":[]}}"#.utf8)
    }

    static func reset(hasRain: Bool, isBusy: Bool = false, rainStatus: Int? = nil) {
        lock.withLock { (asked, requests, Self.hasRain, Self.isBusy, Self.rainStatus) = ([], 0, hasRain, isBusy, rainStatus) }
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let address = request.url!.absoluteString
        let (isFirst, hasRain, isBusy, rainStatus) = Self.lock.withLock {
            Self.requests += MapTiles.isMap(address) ? 1 : 0
            return (Self.asked.insert(address).inserted, Self.hasRain, Self.isBusy, Self.rainStatus)
        }
        let isList = request.url! == RainViewerParser.timelineURL
        if hasRain, !isList, !MapTiles.isMap(address) {
            guard let rainStatus else { return }
            let response = HTTPURLResponse(
                url: request.url!, statusCode: rainStatus, httpVersion: nil, headerFields: ["Content-Type": "image/png"]
            )!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: Data())
            client?.urlProtocolDidFinishLoading(self)
            return
        }
        let isRefused = isList ? !hasRain : isFirst || !MapTiles.isMap(address)
        let status = isRefused ? (isBusy ? 429 : 500) : 200
        let response = HTTPURLResponse(
            url: request.url!, statusCode: status, httpVersion: nil, headerFields: [
                "Content-Type": isList ? "application/json" : "image/png", "Retry-After": "600",
            ]
        )!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: isRefused ? Data() : isList ? Self.list : Self.image)
        client?.urlProtocolDidFinishLoading(self)
    }
}

@main
@MainActor
struct WeatherStoreTests {
    static var failures = 0
    static let hour: TimeInterval = 3600
    static let madrid = City(
        id: 3117735, name: "Madrid", region: "", country: "Spain", countryCode: "ES",
        latitude: 40.4165, longitude: -3.7026, timeZoneID: "Europe/Madrid"
    )

    static func expect(_ condition: Bool, _ what: String) {
        if !condition { failures += 1 }
        print("  \(condition ? "ok   " : "FAIL ") \(what)")
    }

    static func waitUntil(_ condition: () -> Bool) async {
        let start = Date()
        while !condition(), Date().timeIntervalSince(start) < 10 { try? await Task.sleep(nanoseconds: 5_000_000) }
    }

    /// A store that opens Madrid, with a saved forecast of each global model.
    static func open(
        in folder: URL, accuracy: AccuracyStore = AccuracyStore(directory: nil), age: TimeInterval, without missing: String? = nil, hidden: Set<String> = [], isWeighted: Bool = false
    ) async -> WeatherStore {
        let cache = ForecastCache(directory: folder.appendingPathComponent(UUID().uuidString))
        let now = Date()
        let start = Date(timeIntervalSince1970: (now.timeIntervalSince1970 / hour).rounded(.down) * hour)
        for (index, model) in WeatherModel.globalModels.enumerated() where model.id != missing {
            let points = (0..<72).map {
                ForecastPoint(
                    time: start.addingTimeInterval(Double($0) * hour),
                    temperature: model.id == WeatherModel.ecmwf.id ? 10 : 20 + Double(index),
                    precipitation: 0
                )
            }
            let modelAge = hidden.contains(model.id) ? 60 : age
            await cache.store(
                ModelForecast(modelID: model.id, fetchedAt: now.addingTimeInterval(-modelAge), points: points),
                for: ForecastCache.key(modelID: model.id, latitude: madrid.latitude, longitude: madrid.longitude)
            )
        }
        let preferences = Preferences(defaults: MemoryDefaults())
        preferences.cities = [madrid]
        preferences.selectedCityID = madrid.id
        preferences.disabledModelIDs = hidden
        preferences.weightConsensusByAccuracy = isWeighted
        let store = WeatherStore(
            preferences: preferences,
            cache: cache,
            aemetMunicipalities: AEMETMunicipalityCache(file: nil),
            accuracy: accuracy,
            protocolClasses: [FakeServer.self]
        )
        store.start()
        return store
    }

    static func main() async {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("SkysplitTests-\(UUID().uuidString)")

        for status in [400, 403, 404] {
            FakeServer.status = status
            let store = await open(in: folder, age: hour, without: WeatherModel.gfs.id)
            await waitUntil { store.comparison != nil && !store.isRefreshing }
            expect(store.isShowingStaleForecasts, "HTTP \(status) keeps the last forecasts")
            expect(store.status(of: .gfs) == .failed(status == 403 ? .server : .notAvailable), "HTTP \(status) says why there is none")
        }

        FakeServer.status = 404
        let hidden = await open(in: folder, age: 3 * hour, hidden: [WeatherModel.gfs.id])
        await waitUntil { hidden.comparison != nil && !hidden.isRefreshing }
        let shownAge = hidden.lastUpdated.map { Date().timeIntervalSince($0) } ?? 0
        expect(abs(shownAge - 3 * hour) < 30, "a hidden model doesn't set the time")

        FakeServer.status = nil
        var history = AccuracyHistory()
        for model in WeatherModel.globalModels {
            history.buckets.append(AccuracyBucket(
                modelID: model.id, day: AccuracyEngine.day(of: Date()), leadHours: 6, sampleCount: 60,
                temperatureCount: 60, temperatureErrorSum: model.id == WeatherModel.ecmwf.id ? 6 : 360
            ))
        }
        let accuracyFolder = folder.appendingPathComponent("accuracy")
        AccuracyStore(directory: accuracyFolder)
            .write(history, for: AccuracyStore.key(latitude: madrid.latitude, longitude: madrid.longitude))
        let plain = await open(in: folder, age: 60)
        await waitUntil { plain.comparison != nil }
        let weighted = await open(
            in: folder, accuracy: AccuracyStore(directory: accuracyFolder), age: 60, isWeighted: true
        )
        var shown: [Double] = []
        let observer = weighted.$comparison.sink { _ in
            if let median = weighted.summary?.temperature?.median { shown.append(median) }
        }
        await waitUntil { weighted.comparison != nil }
        try? await Task.sleep(nanoseconds: 300_000_000)
        observer.cancel()
        expect(Set(shown).count == 1, "the first consensus is already weighted \(shown)")
        expect(shown.first != plain.summary?.temperature?.median, "the weights change it")

        for hasRain in [false, true] {
            FlakyTileServer.reset(hasRain: hasRain)
            let suffix = hasRain ? ", rain images still loading" : ""
            let radar = RadarStore(
                loader: RadarTileLoader(disk: nil, protocolClasses: [FlakyTileServer.self]), tileRetryDelay: 0.5
            )
            radar.setViewport(CGSize(width: 400, height: 400), scale: 2)
            let running = Task { await radar.run(latitude: madrid.latitude, longitude: madrid.longitude) }
            await waitUntil { radar.hasMissingTiles }
            expect(!radar.mapTiles.isEmpty && radar.hasMissingTiles, "the map has holes when its tiles fail\(suffix)")
            await waitUntil { radar.mapTiles.allSatisfy { radar.mapImage($0.id) != nil } }
            expect(radar.mapTiles.allSatisfy { radar.mapImage($0.id) != nil }, "they fill in while the map stays in place\(suffix)")
            expect(radar.hasFailed == !hasRain && !radar.isServerBusy, "another failure isn't a busy server\(suffix)")
            running.cancel()
        }

        FlakyTileServer.reset(hasRain: true)
        let player = RadarStore(loader: RadarTileLoader(disk: nil, protocolClasses: [FlakyTileServer.self]))
        player.setViewport(CGSize(width: 400, height: 400), scale: 2)
        let playing = Task { await player.run(latitude: madrid.latitude, longitude: madrid.longitude) }
        await waitUntil { player.timeline != nil }
        let first = player.frameIndex
        player.togglePlayback()
        try? await Task.sleep(nanoseconds: 2_000_000_000)
        expect(player.isPlaying && player.frameIndex == first, "playback waits for the next rain image")
        playing.cancel()

        FlakyTileServer.reset(hasRain: false, isBusy: true)
        let patient = RadarStore(
            loader: RadarTileLoader(disk: nil, protocolClasses: [FlakyTileServer.self]), tileRetryDelay: 0.2
        )
        patient.setViewport(CGSize(width: 400, height: 400), scale: 2)
        let waiting = Task { await patient.run(latitude: madrid.latitude, longitude: madrid.longitude) }
        await waitUntil { patient.hasMissingTiles && patient.isIdle }
        let asked = FlakyTileServer.requestCount
        try? await Task.sleep(nanoseconds: 1_000_000_000)
        expect(asked > 0 && FlakyTileServer.requestCount == asked, "a server that asks for time is left alone")
        expect(patient.hasFailed && patient.isServerBusy, "the radar says that its server is busy")
        waiting.cancel()

        // Clock corrected while offline clears clock-induced staleness immediately without marking failed.
        FlakyTileServer.reset(hasRain: true)
        nonisolated(unsafe) var clockOffset: TimeInterval = 3600
        let clockRadar = RadarStore(
            loader: RadarTileLoader(disk: nil, protocolClasses: [FlakyTileServer.self]),
            clock: { Date().addingTimeInterval(clockOffset) }
        )
        clockRadar.setViewport(CGSize(width: 400, height: 400), scale: 2)
        let clockTask = Task { await clockRadar.run(latitude: madrid.latitude, longitude: madrid.longitude) }
        await waitUntil { clockRadar.timeline != nil }
        expect(clockRadar.isTimelineStale, "fast clock marks radar images stale")
        FlakyTileServer.reset(hasRain: false)
        clockOffset = 0
        NotificationCenter.default.post(name: .NSSystemClockDidChange, object: nil)
        await waitUntil { !clockRadar.isTimelineStale }
        expect(!clockRadar.isTimelineStale && !clockRadar.hasFailed, "fixing the clock while offline clears stale banner")
        clockTask.cancel()

        // HTTP 404 expired-tile error stays flagged across offline retry() and popover stop()/reopen until a newer manifest loads.
        FlakyTileServer.reset(hasRain: true, rainStatus: 404)
        let expiredRadar = RadarStore(
            loader: RadarTileLoader(disk: nil, protocolClasses: [FlakyTileServer.self])
        )
        expiredRadar.setViewport(CGSize(width: 400, height: 400), scale: 2)
        let expiredTask1 = Task { await expiredRadar.run(latitude: madrid.latitude, longitude: madrid.longitude) }
        await waitUntil { expiredRadar.timeline != nil && expiredRadar.isTimelineStale }
        expect(expiredRadar.isTimelineStale, "404 tile marks macOS timeline stale")
        FlakyTileServer.reset(hasRain: false)
        expiredRadar.retry()
        try? await Task.sleep(nanoseconds: 250_000_000)
        expect(expiredRadar.isTimelineStale, "offline retry preserves 404 staleness when no new manifest loads")
        expiredTask1.cancel()
        await expiredTask1.value
        let expiredTask2 = Task { await expiredRadar.run(latitude: madrid.latitude, longitude: madrid.longitude) }
        await waitUntil { expiredRadar.isTimelineStale }
        expect(expiredRadar.isTimelineStale, "reopening popover after stop() still flags dead 404 timeline")
        expiredTask2.cancel()

        // AEMETMunicipalityCache recovers from backward clock jump > 600s on 429 cooldown
        let aemetCache = AEMETMunicipalityCache(file: nil)
        let futureClock = Date(timeIntervalSince1970: 1_800_000_000)
        let realClock = futureClock.addingTimeInterval(-7200)
        await aemetCache.recordRateLimit(retryAfter: 120, now: futureClock)
        expect(await aemetCache.isRateLimited(now: futureClock.addingTimeInterval(30)), "AEMET cooldown active within 120s")
        expect(!(await aemetCache.isRateLimited(now: realClock)), "backward clock jump > 600s clears poisoned AEMET cooldown")
        await aemetCache.recordRateLimit(retryAfter: 60, now: realClock)
        expect(await aemetCache.isRateLimited(now: realClock.addingTimeInterval(30)), "fresh AEMET cooldown active after rollback")
        expect(!(await aemetCache.isRateLimited(now: realClock.addingTimeInterval(61))), "fresh AEMET cooldown expires cleanly")

        print(failures == 0 ? "\nAll WeatherStore tests passed." : "\n\(failures) WeatherStore checks failed.")
        try? FileManager.default.removeItem(at: folder)
        exit(failures == 0 ? 0 : 1)
    }
}
