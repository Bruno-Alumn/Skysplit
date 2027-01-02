// SPDX-License-Identifier: LGPL-3.0-only
import Combine
import XCTest

/// Answers every request, so that the tests never use the network.
private final class FakeServer: URLProtocol {
    enum Answer { case offline, never, status(Int) }
    nonisolated(unsafe) static var answer = Answer.offline

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        switch Self.answer {
        case .never:
            break
        case .offline:
            client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
        case let .status(code):
            let response = HTTPURLResponse(url: request.url!, statusCode: code, httpVersion: nil, headerFields: nil)!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: Data("{}".utf8))
            client?.urlProtocolDidFinishLoading(self)
        }
    }
}

/// Refuses each tile of the map once, then sends an image. Rain images never answer, and their list fails unless
/// `hasRain`. With `isBusy`, it asks to be left alone for 10 minutes instead.
private final class FlakyTileServer: URLProtocol {
    nonisolated(unsafe) private static var asked: Set<String> = []
    nonisolated(unsafe) private static var hasRain = false
    nonisolated(unsafe) private static var isBusy = false
    nonisolated(unsafe) private static var rainStatus: Int? = nil
    nonisolated(unsafe) private static var hangList = false
    nonisolated(unsafe) private static var requests = 0

    static var requestCount: Int { lock.withLock { requests } }

    private static let lock = NSLock()
    private static let image = Data(base64Encoded: "iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAD0lEQVR4nGOYiQMwDC0JANZccsFhdpeBAAAAAElFTkSuQmCC")!

    /// The time of the newest image, or nil for the current time.
    nonisolated(unsafe) private static var newest: Int?

    static func setNewest(_ time: Int?) { lock.withLock { newest = time } }

    private static var list: Data {
        let now = lock.withLock { newest } ?? Int(Date().timeIntervalSince1970)
        let past = [1200, 600, 0].map { #"{"time":\#(now - $0),"path":"/v2/radar/\#(now - $0)"}"# }.joined(separator: ",")
        return Data(#"{"host":"https://tilecache.rainviewer.com","radar":{"past":[\#(past)],"nowcast":[]}}"#.utf8)
    }

    static func reset(hasRain: Bool, isBusy: Bool = false, rainStatus: Int? = nil, hangList: Bool = false) {
        lock.withLock {
            (asked, requests, Self.hasRain, Self.isBusy, Self.rainStatus, Self.hangList) =
                ([], 0, hasRain, isBusy, rainStatus, hangList)
        }
        setNewest(nil)
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let address = request.url!.absoluteString
        let (isFirst, hasRain, isBusy, rainStatus, hangList) = Self.lock.withLock {
            Self.requests += MapTiles.isMap(address) ? 1 : 0
            return (Self.asked.insert(address).inserted, Self.hasRain, Self.isBusy, Self.rainStatus, Self.hangList)
        }
        let isList = request.url! == RainViewerParser.timelineURL
        if isList && hangList {
            return
        }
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

/// What the store shows between a saved forecast, a slow or failing network, and time passing.
@MainActor
final class IOSWeatherStoreTests: XCTestCase {
    private let hour: TimeInterval = 3600
    private let ecmwf = WeatherModel.ecmwf.id
    private let gfs = WeatherModel.gfs.id
    private let metNorway = WeatherModel.globalModels.first { $0.source == .metNorway }!.id
    private let madrid = City(
        id: 3117735, name: "Madrid", region: "", country: "Spain", countryCode: "ES",
        latitude: 40.4165, longitude: -3.7026, timeZoneID: "Europe/Madrid"
    )
    private var folder: URL!

    override func setUp() async throws {
        FakeServer.answer = .offline
        folder = FileManager.default.temporaryDirectory.appendingPathComponent("SkysplitTests-\(UUID().uuidString)")
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: folder)
    }

    /// A store showing Madrid, with a forecast saved for each global model.
    /// - Parameter age: of the saved forecasts, unless `ages` has another for the model. None is saved if negative.
    private func open(
        age: TimeInterval,
        ages: [String: TimeInterval] = [:],
        hidden: Set<String> = [],
        temperatures: [String: Double] = [:],
        isWeighted: Bool = false,
        isLaunch: Bool = false
    ) async -> IOSWeatherStore {
        let cache = ForecastCache(directory: folder.appendingPathComponent("forecasts"))
        let now = Date()
        let start = Date(timeIntervalSince1970: (now.timeIntervalSince1970 / hour).rounded(.down) * hour)
        for model in WeatherModel.globalModels {
            let age = ages[model.id] ?? age
            guard age >= 0 else { continue }
            let points = (0..<72).map {
                ForecastPoint(
                    time: start.addingTimeInterval(Double($0) * hour),
                    temperature: temperatures[model.id] ?? 20,
                    precipitation: 0
                )
            }
            await cache.store(
                ModelForecast(modelID: model.id, fetchedAt: now.addingTimeInterval(-age), points: points),
                for: ForecastCache.key(modelID: model.id, latitude: madrid.latitude, longitude: madrid.longitude)
            )
        }
        let preferences = Preferences(defaults: MemoryDefaults())
        preferences.disabledModelIDs = hidden
        preferences.weightConsensusByAccuracy = isWeighted
        if isLaunch {
            preferences.cities = [madrid]
            preferences.selectedCityID = madrid.id
        }
        let store = IOSWeatherStore(preferences: preferences, folder: folder, protocolClasses: [FakeServer.self])
        if isLaunch { store.start() } else { store.select(madrid) }
        return store
    }

    private func wait(_ seconds: TimeInterval) async {
        try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
    }

    private func waitUntil(_ what: String, line: UInt = #line, _ condition: () -> Bool) async {
        let start = Date()
        while !condition() {
            guard Date().timeIntervalSince(start) < 10 else { return XCTFail("Never: \(what)", line: line) }
            await wait(0.01)
        }
    }

    private func finishRefresh(_ store: IOSWeatherStore, line: UInt = #line) async {
        await waitUntil("the refresh ends", line: line) { !store.isRefreshing }
    }

    private func assertAge(_ date: Date?, _ age: TimeInterval, line: UInt = #line) {
        guard let date else { return XCTFail("No date", line: line) }
        XCTAssertEqual(Date().timeIntervalSince(date), age, accuracy: 30, line: line)
    }

    func testSavedForecastsShowWhileTheNetworkAnswers() async {
        FakeServer.answer = .never
        let store = await open(age: 5 * hour)
        await waitUntil("saved forecasts show") { store.comparison != nil }
        XCTAssertTrue(store.isRefreshing)
        assertAge(store.lastUpdated, 5 * hour)
        XCTAssertNil(store.staleSince, "A quick refresh doesn't flash the age")
        await waitUntil("a slow refresh shows the age") { store.staleSince != nil }
        XCTAssertTrue(store.isRefreshing)
        XCTAssertFalse(store.refreshFailed)
    }

    func testAnInsightLeavesTheSelectedDay() async {
        FakeServer.answer = .never
        let store = await open(age: 5 * hour)
        await waitUntil("saved forecasts show") { store.comparison != nil && store.days.count > 1 }
        store.toggleDaySelection(at: 1)
        XCTAssertNotEqual(store.activeChartComparison?.grid, store.comparison?.grid)
        store.showHour(30)
        XCTAssertNil(store.selectedDayIndex)
        XCTAssertEqual(store.activeChartComparison?.grid, store.comparison?.grid)
        XCTAssertEqual(store.scrubber.scrubbedHour, 30)
    }

    func testForecastsOlderThanSixHoursAreNotShown() async {
        let store = await open(age: 7 * hour)
        await finishRefresh(store)
        XCTAssertNil(store.comparison)
        XCTAssertEqual(store.failure, .offline)
    }

    func testKeyKnownAtLaunchKeepsTheSavedForecasts() async {
        let store = await open(age: 60, isLaunch: true)
        await finishRefresh(store)
        let cache = ForecastCache(directory: folder.appendingPathComponent("forecasts"))
        let key = ForecastCache.key(modelID: WeatherModel.aemet.id, latitude: madrid.latitude, longitude: madrid.longitude)
        let point = ForecastPoint(time: Date(), temperature: 9, precipitation: 0)
        await cache.store(ModelForecast(modelID: WeatherModel.aemet.id, fetchedAt: Date(), points: [point]), for: key)
        let file = folder.appendingPathComponent("forecasts").appendingPathComponent(key + ".json")

        store.updateAEMETKey("first")
        await wait(0.3)
        XCTAssertFalse(store.isRefreshing, "The other models have nothing to do with the key")
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))

        store.updateAEMETKey("second")
        await waitUntil("forecasts of the replaced key are gone") { !FileManager.default.fileExists(atPath: file.path) }

        store.updateAEMETKey(nil)
        XCTAssertEqual(store.statuses[WeatherModel.aemet.id], .needsKey)
        XCTAssertNotNil(store.comparison)
    }

    func testAnotherCityStartsWithoutTheAccuracyOfTheLast() async {
        let store = await open(age: 60, isLaunch: true)
        await finishRefresh(store)
        var oslo = madrid
        (oslo.id, oslo.name, oslo.latitude, oslo.longitude) = (1, "Oslo", 59.91, 10.75)
        store.select(oslo)
        XCTAssertTrue(store.accuracy.models.isEmpty)
        XCTAssertTrue(store.advisories.isEmpty)
    }

    func testRefusalKeepsTheLastForecast() async {
        for status in [400, 403, 404, 408] {
            FakeServer.answer = .status(status)
            let store = await open(age: hour)
            await finishRefresh(store)
            XCTAssertNotNil(store.comparison, "HTTP \(status)")
            XCTAssertTrue(store.refreshFailed, "HTTP \(status)")
            assertAge(store.staleSince, hour)
        }
    }

    func testRefusalWithoutForecastSaysWhy() async {
        for (status, failure) in [(400, FetchFailure.notAvailable), (403, .server)] {
            FakeServer.answer = .status(status)
            let store = await open(age: hour, ages: [gfs: -1])
            await finishRefresh(store)
            XCTAssertEqual(store.statuses[gfs], .failed(failure), "HTTP \(status)")
        }
    }

    func testOnlyVisibleModelsSetTheTime() async {
        let store = await open(age: 3 * hour, ages: [metNorway: 60], hidden: [metNorway])
        await finishRefresh(store)
        XCTAssertTrue(store.refreshFailed)
        assertAge(store.staleSince, 3 * hour)
        store.toggleModel(metNorway)
        assertAge(store.lastUpdated, 60)
        XCTAssertNil(store.staleSince)
        store.toggleModel(metNorway)
        assertAge(store.staleSince, 3 * hour)
    }

    func testRefreshCancelledInTheBackgroundStartsAgain() async {
        FakeServer.answer = .never
        let store = await open(age: 60, ages: [gfs: -1])
        await waitUntil("saved forecasts show") { store.comparison != nil }
        store.handleSceneBackground()
        XCTAssertFalse(store.isRefreshing)
        XCTAssertFalse(store.refreshFailed)
        FakeServer.answer = .offline
        store.handleSceneActive()
        XCTAssertTrue(store.isRefreshing)
        await finishRefresh(store)
        XCTAssertEqual(store.statuses[gfs], .failed(.offline))
        store.handleSceneBackground()
    }

    func testReturningAsksForOneRefusedModelOnlyOnceInAWhile() async {
        FakeServer.answer = .status(400)
        let store = await open(age: 60, ages: [gfs: hour])
        await finishRefresh(store)
        XCTAssertTrue(store.hasStaleData)
        store.handleSceneBackground()
        store.handleSceneActive()
        XCTAssertFalse(store.isRefreshing)

        FakeServer.answer = .never
        store.refresh(force: false)
        store.handleSceneBackground()
        store.handleSceneActive()
        XCTAssertTrue(store.isRefreshing, "A cancelled refresh doesn't count")
        store.handleSceneBackground()
    }

    func testReturningAsksAgainWhenEverythingIsOld() async {
        let store = await open(age: hour)
        await finishRefresh(store)
        store.handleSceneBackground()
        store.handleSceneActive()
        XCTAssertTrue(store.isRefreshing)
        store.handleSceneBackground()
    }

    func testAgeStaysFromOfflineUntilNewerForecasts() async {
        let store = await open(age: ForecastCache.freshFor - 6)
        await finishRefresh(store)
        XCTAssertNil(store.staleSince)
        store.handleNetworkPathUpdate(isSatisfied: false)
        XCTAssertNotNil(store.staleSince)
        await wait(6.5)
        store.handleNetworkPathUpdate(isSatisfied: true)
        XCTAssertNotNil(store.staleSince)
        await waitUntil("coming back online refreshes") { store.refreshFailed }
    }

    func testForecastsExpireOnScreen() async {
        let store = await open(age: 6 * hour - 6)
        await finishRefresh(store)
        XCTAssertNotNil(store.comparison)
        store.handleNetworkPathUpdate(isSatisfied: false)
        await wait(6.5)
        store.handleSceneActive()
        await finishRefresh(store)
        XCTAssertNil(store.comparison)
        XCTAssertNil(store.staleSince)
        XCTAssertEqual(store.failure, .offline)
        store.handleSceneBackground()
    }

    func testFirstConsensusIsAlreadyWeighted() async {
        var history = AccuracyHistory()
        for model in WeatherModel.globalModels {
            let error = model.id == ecmwf ? 0.1 : 6.0
            history.buckets.append(AccuracyBucket(
                modelID: model.id,
                day: AccuracyEngine.day(of: Date()),
                leadHours: 6,
                sampleCount: 60,
                temperatureCount: 60,
                temperatureErrorSum: error * 60
            ))
        }
        AccuracyStore(directory: folder.appendingPathComponent("accuracy"))
            .write(history, for: AccuracyStore.key(latitude: madrid.latitude, longitude: madrid.longitude))

        FakeServer.answer = .never
        var values: [String: Double] = [ecmwf: 10]
        for (index, model) in WeatherModel.globalModels.filter({ $0.id != ecmwf }).enumerated() {
            values[model.id] = 20 + Double(index)
        }
        let plain = await open(age: 60, temperatures: values)
        await waitUntil("saved forecasts show") { plain.comparison != nil }
        let store = await open(age: 60, temperatures: values, isWeighted: true, isLaunch: true)
        var shown: [Double] = []
        let observer = store.$summary.sink { if let value = $0?.temperature?.median { shown.append(value) } }
        await waitUntil("saved forecasts show") { store.comparison != nil }
        await wait(0.5)
        observer.cancel()
        store.handleSceneBackground()
        XCTAssertEqual(Set(shown).count, 1, "\(shown)")
        XCTAssertNotEqual(shown.first, plain.summary?.temperature?.median, "The weights change nothing here")
    }

    func testRadarFillsItsHolesWhileTheMapStaysInPlace() async {
        await fillHoles(hasRain: false)
    }

    func testRadarFillsItsHolesWhileRainImagesAreStillLoading() async {
        await fillHoles(hasRain: true)
    }

    func testServerThatAsksForTimeIsLeftAlone() async {
        FlakyTileServer.reset(hasRain: false, isBusy: true)
        let radar = IOSRadarStore(diskCache: nil, tileRetryDelay: 0.2, protocolClasses: [FlakyTileServer.self])
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the map is refused") { FlakyTileServer.requestCount > 0 }
        try? await Task.sleep(nanoseconds: 700_000_000)
        let asked = FlakyTileServer.requestCount
        try? await Task.sleep(nanoseconds: 1_000_000_000)
        XCTAssertEqual(FlakyTileServer.requestCount, asked)
        await waitUntil("the list is refused") { radar.hasFailed }
        XCTAssertTrue(radar.isServerBusy)
        radar.reload()
        await waitUntil("the list is refused again") { radar.hasFailed }
        XCTAssertTrue(radar.isServerBusy)
        radar.deactivate()

        FlakyTileServer.reset(hasRain: false)
        let other = IOSRadarStore(diskCache: nil, protocolClasses: [FlakyTileServer.self])
        other.activate(for: madrid, isDemo: false)
        await waitUntil("the list fails") { other.hasFailed }
        XCTAssertFalse(other.isServerBusy)
        other.deactivate()
    }

    func testRadarAsksAgainForItsListOnlyWhileOnScreen() async {
        FlakyTileServer.reset(hasRain: false)
        let radar = IOSRadarStore(diskCache: nil, tileRetryDelay: 0.5, protocolClasses: [FlakyTileServer.self])
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the list fails") { radar.hasFailed }
        radar.pauseForInactive()
        FlakyTileServer.reset(hasRain: true)
        await wait(1.5)
        XCTAssertNil(radar.timeline)
        XCTAssertTrue(radar.hasFailed)

        FlakyTileServer.reset(hasRain: false)
        radar.resumeFromInactive(for: madrid, isDemo: false)
        await waitUntil("the list fails again") { radar.hasFailed }
        FlakyTileServer.reset(hasRain: true)
        await waitUntil("the list loads by itself") { radar.timeline != nil }
        XCTAssertFalse(radar.hasFailed)
        radar.deactivate()
    }

    func testRadarLooksForNewImagesOnlyWhileOnScreen() async {
        FlakyTileServer.reset(hasRain: true)
        let radar = IOSRadarStore(diskCache: nil, timelineFreshFor: 1.2, protocolClasses: [FlakyTileServer.self])
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the list loads") { radar.timeline != nil }
        let first = radar.timeline
        await waitUntil("newer images come by themselves") { radar.timeline != first }
        XCTAssertFalse(radar.isLoading)

        radar.pauseForInactive()
        await wait(0.3) // for a request that was already sent
        let paused = radar.timeline
        await wait(2.5)
        XCTAssertEqual(radar.timeline, paused)
        radar.resumeFromInactive(for: madrid, isDemo: false)
        await waitUntil("they come again") { radar.timeline != paused }

        // A failure doesn't hide images that are still good.
        let last = radar.timeline
        FlakyTileServer.reset(hasRain: false)
        await wait(2.5)
        XCTAssertNotNil(last)
        XCTAssertNotNil(radar.timeline)
        XCTAssertFalse(radar.hasFailed)
        radar.deactivate()
    }

    func testDemoAfterLiveModeIsLeftAlone() async {
        FlakyTileServer.reset(hasRain: false)
        let radar = IOSRadarStore(diskCache: nil, tileRetryDelay: 0.3, protocolClasses: [FlakyTileServer.self])
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the list fails") { radar.hasFailed }
        FlakyTileServer.reset(hasRain: true)
        radar.activate(for: madrid, isDemo: true)
        let demo = radar.timeline
        await wait(1)
        XCTAssertNotNil(demo)
        XCTAssertEqual(radar.timeline, demo)
        radar.deactivate()
    }

    func testDemoDoesNotCountAsALoadedList() async {
        FlakyTileServer.reset(hasRain: true)
        let radar = IOSRadarStore(diskCache: nil, protocolClasses: [FlakyTileServer.self])
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the list loads") { radar.timeline != nil }
        radar.activate(for: madrid, isDemo: true)
        let demo = radar.timeline
        radar.activate(for: madrid, isDemo: false)
        XCTAssertNotEqual(radar.timeline, demo)
        await waitUntil("the list loads again") { radar.timeline != nil }

        radar.activate(for: madrid, isDemo: true)
        FlakyTileServer.reset(hasRain: false)
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the list fails") { radar.hasFailed }
        XCTAssertNil(radar.timeline, "The demo is not shown as real")
        radar.deactivate()
    }

    func testRadarStaysCurrentWhenTheClockIsSetBack() async {
        FlakyTileServer.reset(hasRain: true)
        nonisolated(unsafe) var offset: TimeInterval = 0
        let radar = IOSRadarStore(
            diskCache: nil, timelineFreshFor: 2, clock: { Date().addingTimeInterval(offset) },
            protocolClasses: [FlakyTileServer.self]
        )
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the list loads") { radar.timeline != nil }
        radar.pauseForInactive()
        let first = radar.timeline
        // Less than what makes the images themselves too old.
        offset = -600
        radar.resumeFromInactive(for: madrid, isDemo: false)
        XCTAssertFalse(radar.isLoading)
        await waitUntil("newer images come by themselves") { radar.timeline != first }
        radar.deactivate()
    }

    func testRecentImagesAreNotCalledOldWhenTheClockIsWrong() async {
        for (offset, isStale) in [(-3600.0, false), (0, false), (3600, true)] {
            FlakyTileServer.reset(hasRain: true)
            let radar = IOSRadarStore(
                diskCache: nil, clock: { Date().addingTimeInterval(offset) }, protocolClasses: [FlakyTileServer.self]
            )
            radar.activate(for: madrid, isDemo: false)
            await waitUntil("the list loads") { radar.timeline != nil }
            XCTAssertEqual(radar.isTimelineStale, isStale, "\(offset)")
            radar.deactivate()
        }
    }

    func testImagesAreNoLongerCalledOldOnceTheClockIsRight() async {
        FlakyTileServer.reset(hasRain: true)
        nonisolated(unsafe) var offset: TimeInterval = 3600
        let radar = IOSRadarStore(
            diskCache: nil, clock: { Date().addingTimeInterval(offset) }, protocolClasses: [FlakyTileServer.self]
        )
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the list loads") { radar.timeline != nil }
        XCTAssertTrue(radar.isTimelineStale)
        radar.pauseForInactive()
        offset = 0
        radar.resumeFromInactive(for: madrid, isDemo: false)
        await waitUntil("images are called recent again") { !radar.isTimelineStale }
        radar.deactivate()
    }

    func testImagesAreNoLongerCalledOldOnceTheClockIsRightWhileOffline() async {
        FlakyTileServer.reset(hasRain: true)
        nonisolated(unsafe) var offset: TimeInterval = 3600
        let radar = IOSRadarStore(
            diskCache: nil, clock: { Date().addingTimeInterval(offset) }, protocolClasses: [FlakyTileServer.self]
        )
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the list loads") { radar.timeline != nil }
        XCTAssertTrue(radar.isTimelineStale)

        // Go offline and fix the clock while away.
        FlakyTileServer.reset(hasRain: false)
        radar.pauseForInactive()
        offset = 0
        radar.resumeFromInactive(for: madrid, isDemo: false)
        XCTAssertFalse(radar.isTimelineStale)
        XCTAssertFalse(radar.hasFailed)
        radar.deactivate()
    }

    func testClockCorrectionInForegroundWhileOfflineClearsStale() async {
        FlakyTileServer.reset(hasRain: true)
        nonisolated(unsafe) var offset: TimeInterval = 3600
        let radar = IOSRadarStore(
            diskCache: nil, clock: { Date().addingTimeInterval(offset) }, protocolClasses: [FlakyTileServer.self]
        )
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the list loads") { radar.timeline != nil }
        XCTAssertTrue(radar.isTimelineStale)

        FlakyTileServer.reset(hasRain: false)
        offset = 0
        NotificationCenter.default.post(name: .NSSystemClockDidChange, object: nil)
        await waitUntil("stale flag clears on clock notification") { !radar.isTimelineStale }
        XCTAssertFalse(radar.hasFailed)
        radar.deactivate()
    }

    func testForegroundClockCorrectionClearsPriorOfflineForceFailure() async {
        FlakyTileServer.reset(hasRain: true)
        nonisolated(unsafe) var offset: TimeInterval = 3600
        let radar = IOSRadarStore(
            diskCache: nil, tileRetryDelay: 0.5, clock: { Date().addingTimeInterval(offset) },
            protocolClasses: [FlakyTileServer.self]
        )
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the list loads") { radar.timeline != nil }
        XCTAssertTrue(radar.isTimelineStale)

        // Go offline while clock is still ahead and trigger a forced refresh via scrub -> hasFailed becomes true.
        FlakyTileServer.reset(hasRain: false)
        radar.selectFrame(0)
        await waitUntil("forced offline refresh fails") { radar.hasFailed }
        XCTAssertTrue(radar.hasFailed)

        // Fix the clock while still offline in the foreground -> both isTimelineStale and hasFailed clear.
        offset = 0
        NotificationCenter.default.post(name: .NSSystemClockDidChange, object: nil)
        await waitUntil("stale and failed clear on clock fix") { !radar.isTimelineStale && !radar.hasFailed }
        XCTAssertFalse(radar.isTimelineStale)
        XCTAssertFalse(radar.hasFailed)
        radar.deactivate()
    }

    func testExpiredTileErrorKeepsTimelineStaleWhileOffline() async {
        FlakyTileServer.reset(hasRain: true, rainStatus: 404)
        let radar = IOSRadarStore(diskCache: nil, protocolClasses: [FlakyTileServer.self])
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("404 marks timeline stale") { radar.timeline != nil && radar.isTimelineStale }

        // Offline reload() + background/resume must NOT drop 404 staleness until a newer manifest loads.
        FlakyTileServer.reset(hasRain: false)
        radar.reload()
        await waitUntil("offline reload fails") { radar.hasFailed }
        XCTAssertTrue(radar.isTimelineStale)

        radar.pauseForInactive()
        radar.resumeFromInactive(for: madrid, isDemo: false)
        await waitUntil("offline resume retries and keeps stale") { !radar.isLoading && radar.isTimelineStale }
        XCTAssertTrue(radar.isTimelineStale)
        XCTAssertTrue(radar.hasFailed)
        radar.deactivate()
    }

    func testBusyServerIsNotAskedMoreOftenThanAnother() {
        XCTAssertEqual(IOSRadarStore.listRetryWait(after: ServerBusy(remaining: 10), delay: 300), 300)
        XCTAssertEqual(IOSRadarStore.listRetryWait(after: ServerBusy(remaining: 900), delay: 300), 900)
        XCTAssertEqual(IOSRadarStore.listRetryWait(after: URLError(.timedOut), delay: 30), 30)
    }

    func testPlaybackWaitsForTheNextImage() async {
        FlakyTileServer.reset(hasRain: true)
        let radar = IOSRadarStore(diskCache: nil, protocolClasses: [FlakyTileServer.self])
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("the list loads") { radar.timeline != nil }
        let first = radar.frameIndex
        radar.togglePlayback()
        try? await Task.sleep(nanoseconds: 2_500_000_000)
        XCTAssertTrue(radar.isPlaying)
        XCTAssertEqual(radar.frameIndex, first)
        radar.deactivate()
    }

    func testNewImagesDoNotMakePlaybackJump() async {
        for isPlaying in [true, false] {
            FlakyTileServer.reset(hasRain: true)
            let now = Int(Date().timeIntervalSince1970)
            FlakyTileServer.setNewest(now - 600)
            let radar = IOSRadarStore(diskCache: nil, timelineFreshFor: 1, protocolClasses: [FlakyTileServer.self])
            radar.activate(for: madrid, isDemo: false)
            await waitUntil("the list loads") { radar.timeline != nil }
            let first = radar.timeline
            let shown = radar.currentFrame?.time
            XCTAssertEqual(shown, Date(timeIntervalSince1970: TimeInterval(now - 600)))
            if isPlaying { radar.togglePlayback() }
            FlakyTileServer.setNewest(now)
            await waitUntil("a new image comes") { radar.timeline != first }
            // The images never load here, so playback waits where it is.
            XCTAssertEqual(radar.isPlaying, isPlaying)
            XCTAssertEqual(radar.currentFrame?.time, isPlaying ? shown : Date(timeIntervalSince1970: TimeInterval(now)))
            radar.deactivate()
        }
    }

    func testClockCorrectionCancelsHangingForcedRefresh() async {
        FlakyTileServer.reset(hasRain: true)
        var offset: TimeInterval = 3600 // clock +1h fast
        let radar = IOSRadarStore(
            diskCache: nil,
            tileRetryDelay: 0.5,
            clock: { Date().addingTimeInterval(offset) },
            protocolClasses: [FlakyTileServer.self]
        )
        radar.activate(for: madrid, isDemo: false)
        await waitUntil("initial timeline loads under fast clock") { radar.timeline != nil }
        XCTAssertTrue(radar.isTimelineStale)

        // Start a forced refresh that hangs indefinitely (simulating blackholed offline socket)
        FlakyTileServer.reset(hasRain: false, hangList: true)
        radar.reload()
        XCTAssertTrue(radar.isLoading)

        // Fix the clock back to real time while still offline
        offset = 0
        NotificationCenter.default.post(name: .NSSystemClockDidChange, object: nil)
        await waitUntil("stale state and hanging refresh clear immediately") {
            !radar.isTimelineStale && !radar.isLoading && !radar.hasFailed
        }
        XCTAssertFalse(radar.isTimelineStale)
        XCTAssertFalse(radar.isLoading)
        XCTAssertFalse(radar.hasFailed)
        radar.deactivate()
    }

    func testWeatherStoreClockAndTimeZoneChangeReactsAndInvalidatesLocale() {
        let store = IOSWeatherStore(isDemo: true)
        let beforeRev = store.localeRevision
        store.handleTimeZoneOrLocaleDidChange()
        XCTAssertEqual(store.localeRevision, beforeRev &+ 1)
        store.handleSystemClockDidChange()
        XCTAssertEqual(store.localeRevision, beforeRev &+ 2)
    }

    func testColdLaunchPrefersLocatedCityWhenFollowingLocation() {
        let suiteName = "io.github.brunoalumn.skysplit.test.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let prefs = Preferences(defaults: defaults)
        let saved = City(id: 2643743, name: "London", region: "England", country: "UK", countryCode: "GB", latitude: 51.5072, longitude: -0.1276, timeZoneID: "Europe/London")
        let located = City.located(latitude: 40.4165, longitude: -3.7026, name: "Madrid", region: "Madrid", country: "Spain", countryCode: "ES", timeZoneID: "Europe/Madrid")
        prefs.cities = [saved]
        prefs.selectedCityID = saved.id
        prefs.locatedCity = located
        prefs.followsLocation = true

        let store = IOSWeatherStore(preferences: prefs, isDemo: true)
        XCTAssertEqual(store.city?.id, located.id)
        XCTAssertEqual(store.city?.name, "Madrid")
        XCTAssertTrue(store.followsLocation)
    }

    func testAskingModelCountExcludesAEMETWithoutKeyInSpain() {
        let suiteName = "io.github.brunoalumn.skysplit.test.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let prefs = Preferences(defaults: defaults)
        let london = City(id: 2643743, name: "London", region: "England", country: "UK", countryCode: "GB", latitude: 51.5072, longitude: -0.1276, timeZoneID: "Europe/London")
        prefs.cities = [madrid, london]
        prefs.selectedCityID = madrid.id

        let store = IOSWeatherStore(preferences: prefs, isDemo: true)
        XCTAssertEqual(store.askingModelCount, 6)
        store.updateAEMETKey("valid-aemet-key")
        XCTAssertEqual(store.askingModelCount, 7)
        store.select(london)
        XCTAssertEqual(store.askingModelCount, 6)
    }

    func testCachedForecastWithSmallNegativeClockSkewIsMarkedStaleDuringRefresh() async {
        let suiteName = "io.github.brunoalumn.skysplit.test.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("skysplit-ios-skew-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: folder) }

        let prefs = Preferences(defaults: defaults)
        prefs.cities = [madrid]
        prefs.selectedCityID = madrid.id

        let cacheDir = folder.appendingPathComponent("forecasts", isDirectory: true)
        let seedCache = ForecastCache(directory: cacheDir)
        let now = Date()
        let slightlyFuture = now.addingTimeInterval(120) // 2 min ahead after NTP step-back, within 5m clockSkew
        let gridStart = TimeGrid.starting(at: now, hours: 1).start
        let forecast = ModelForecast(
            modelID: WeatherModel.ecmwf.id,
            fetchedAt: slightlyFuture,
            points: [ForecastPoint(time: gridStart, temperature: 18, windSpeed: 3, precipitation: 0, cloudCover: 25)]
        )
        await seedCache.store(
            forecast,
            for: ForecastCache.key(modelID: WeatherModel.ecmwf.id, latitude: madrid.latitude, longitude: madrid.longitude)
        )

        FakeServer.answer = .never
        let store = IOSWeatherStore(
            preferences: prefs,
            isDemo: false,
            folder: folder,
            protocolClasses: [FakeServer.self]
        )
        store.refresh(force: false)
        await waitUntil("cached forecast hydrated during refresh") {
            store.statuses[WeatherModel.ecmwf.id] != nil && store.statuses[WeatherModel.ecmwf.id] != .loading
        }
        guard case let .loaded(_, isStale) = store.statuses[WeatherModel.ecmwf.id] else {
            XCTFail("Expected .loaded status for skewed cached forecast")
            return
        }
        XCTAssertTrue(isStale, "Cached forecast with negative clock-skew age must be marked stale while refresh runs")
    }

    func testSyncDraftStatePreservesRemoteKeyOnDismissAndCommitsLocalEdits() {
        var state = SyncDraftState()
        state.reset(to: "")
        // Remote peer pushes AEMET key while sheet is open -> clean draft adopts it and dismiss is a no-op
        state.syncFromService("synced-key-from-mac")
        XCTAssertEqual(state.draft, "synced-key-from-mac")
        XCTAssertFalse(state.isDirty)
        XCTAssertNil(state.pendingCommit(currentServiceValue: "synced-key-from-mac"))

        // Local user edits draft while another sync arrives -> local draft preserved and committed on dismiss
        state.draft = "my-local-key"
        XCTAssertTrue(state.isDirty)
        state.syncFromService("other-remote-key")
        XCTAssertEqual(state.draft, "my-local-key")
        XCTAssertEqual(state.pendingCommit(currentServiceValue: "other-remote-key"), "my-local-key")
        state.markCommitted("my-local-key")
        XCTAssertFalse(state.isDirty)

        // Local user intentionally clears existing key -> commits empty string
        state.draft = ""
        XCTAssertEqual(state.pendingCommit(currentServiceValue: "my-local-key"), "")
    }

    func testApplySyncedSettingsSwitchesOffDeletedActiveCityAndTemperatureUpdatesRadarPins() {
        let suiteName = "io.github.brunoalumn.skysplit.test.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let prefs = Preferences(defaults: defaults)
        let london = City(id: 2643743, name: "London", region: "England", country: "UK", countryCode: "GB", latitude: 51.5072, longitude: -0.1276, timeZoneID: "Europe/London")
        let paris = City(id: 2988507, name: "Paris", region: "Île-de-France", country: "France", countryCode: "FR", latitude: 48.8566, longitude: 2.3522, timeZoneID: "Europe/Paris")
        prefs.cities = [madrid, london]
        prefs.selectedCityID = madrid.id

        let store = IOSWeatherStore(preferences: prefs, isDemo: true)
        store.start()
        XCTAssertEqual(store.city?.id, madrid.id)
        let celsiusPin = store.radar.cityPins.first(where: { $0.id == madrid.id })?.temperatureText
        store.temperatureUnit = .fahrenheit
        let fahrenheitPin = store.radar.cityPins.first(where: { $0.id == madrid.id })?.temperatureText
        XCTAssertNotNil(celsiusPin)
        XCTAssertNotNil(fahrenheitPin)
        XCTAssertNotEqual(celsiusPin, fahrenheitPin, "Toggling temperatureUnit must immediately re-format Radar city pins")

        // Empty synced cities list is ignored (never strands active city)
        var emptySync = store.syncSettings
        let savedCities = store.cities // Those of the demo, which start() shows instead of the seeded ones
        XCTAssertGreaterThan(savedCities.count, 1)
        emptySync.cities = []
        store.applySyncedSettings(emptySync)
        XCTAssertEqual(store.cities, savedCities)
        XCTAssertEqual(store.city?.id, madrid.id)

        // Removing the active saved city via sync switches cleanly to the first surviving city
        var deletedSync = store.syncSettings
        deletedSync.cities = [london, paris]
        store.applySyncedSettings(deletedSync)
        XCTAssertEqual(store.cities.map(\.id), [london.id, paris.id])
        XCTAssertEqual(store.city?.id, london.id)
    }

    func testIOSTailscaleSyncServiceStampsOfflineEditsAndValidatesAEMETKeyLength() {
        let suiteName = "io.github.brunoalumn.skysplit.test.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let prefs = Preferences(defaults: defaults)
        prefs.cities = [madrid]
        prefs.selectedCityID = madrid.id

        let store = IOSWeatherStore(preferences: prefs, isDemo: true)
        let sync = IOSTailscaleSyncService(store: store, preferences: prefs, isLive: false)
        // Baseline stamp at t0, then offline unit mutation stamped at t1 (peers == [])
        _ = sync.stampLocalChanges(now: 1_750_000_000_000)
        store.temperatureUnit = .fahrenheit
        let stamped = sync.stampLocalChanges(now: 1_750_000_010_000)
        XCTAssertEqual(stamped.units?.updatedAt, 1_750_000_010_000)
        XCTAssertEqual(prefs.syncRecord.bundle.units?.updatedAt, 1_750_000_010_000)

        // Oversized AEMET key is rejected by SyncAPIKeys.cleaned
        let oversized = String(repeating: "x", count: SyncAPIKeys.maxKeyLength + 50)
        XCTAssertFalse(sync.saveAEMETKey(oversized), "a key that is refused must not be confirmed as saved")
        XCTAssertEqual(sync.aemetKey, "")
        XCTAssertNotNil(sync.failure)
        XCTAssertTrue(sync.saveAEMETKey("valid-key"))
        XCTAssertTrue(sync.savePassphrase("correct horse"))
    }

    private func fillHoles(hasRain: Bool) async {
        FlakyTileServer.reset(hasRain: hasRain)
        let radar = IOSRadarStore(diskCache: nil, tileRetryDelay: 0.5, protocolClasses: [FlakyTileServer.self])
        let size = CGSize(width: 390, height: 420)
        radar.activate(for: madrid, isDemo: false)
        let addresses = radar.visibleMapTiles(in: size).map { MapTiles.url(for: $0.id) }
        XCTAssertFalse(addresses.isEmpty)
        if hasRain { await waitUntil("the list loads") { radar.timeline != nil } }
        await waitUntil("every tile loads") { addresses.allSatisfy { radar.cachedImage(for: $0) != nil } }
        radar.deactivate()
    }
}
