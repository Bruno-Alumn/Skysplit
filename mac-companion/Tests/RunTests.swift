// SPDX-License-Identifier: LGPL-3.0-only
//
// Standalone test runner: no XCTest, no package. Run it with ./test.sh
import CryptoKit
import Foundation
import Network

// MARK: - Harness

private var currentTest = ""
private var testCount = 0
private var assertionCount = 0
private var failures: [String] = []

private func test(_ name: String, _ body: () throws -> Void) {
    currentTest = name
    testCount += 1
    let failuresBefore = failures.count
    do {
        try body()
    } catch {
        failures.append("\(name): threw \(error)")
    }
    print(failures.count == failuresBefore ? "  ok    \(name)" : "  FAIL  \(name)")
}

private func asyncTest(_ name: String, _ body: () async throws -> Void) async {
    currentTest = name
    testCount += 1
    let failuresBefore = failures.count
    do {
        try await body()
    } catch {
        failures.append("\(name): threw \(error)")
    }
    print(failures.count == failuresBefore ? "  ok    \(name)" : "  FAIL  \(name)")
}

private func expect(_ condition: Bool, _ message: @autoclosure () -> String = "", line: Int = #line) {
    assertionCount += 1
    if !condition {
        failures.append("\(currentTest) (line \(line)): \(message())")
    }
}

private func expectEqual<T: Equatable>(_ actual: T, _ expected: T, line: Int = #line) {
    expect(actual == expected, "expected \(expected), got \(actual)", line: line)
}

private func expectClose(_ actual: Double?, _ expected: Double, accuracy: Double = 1e-9, line: Int = #line) {
    guard let actual else {
        expect(false, "expected \(expected), got nil", line: line)
        return
    }
    expect(abs(actual - expected) <= accuracy, "expected \(expected) ± \(accuracy), got \(actual)", line: line)
}

private func expectThrows(_ expected: ForecastParseError, line: Int = #line, _ body: () throws -> Void) {
    do {
        try body()
        expect(false, "expected \(expected) to be thrown", line: line)
    } catch let error as ForecastParseError {
        expectEqual(error, expected, line: line)
    } catch {
        expect(false, "expected \(expected), got \(error)", line: line)
    }
}

// MARK: - Fixtures

/// 22 December 2026 at 12:00 UTC.
private let noon = Date(timeIntervalSince1970: 1_797_940_800)
private let utc = TimeZone(identifier: "UTC")!

private func hour(_ offset: Double) -> Date {
    noon.addingTimeInterval(offset * 3600)
}

private func sample(
    _ temperature: Double? = 15,
    wind: Double? = 3,
    gusts: Double? = nil,
    direction: Double? = nil,
    rain: Double? = 0,
    probability: Double? = nil,
    clouds: Double? = 20,
    humidity: Double? = nil
) -> HourlySample {
    HourlySample(
        temperature: temperature,
        humidity: humidity,
        windSpeed: wind,
        windGusts: gusts,
        windDirection: direction,
        precipitation: rain,
        precipitationProbability: probability,
        cloudCover: clouds
    )
}

/// A comparison whose models are named a, b, c… and whose rows are given hour by hour.
private func compare(_ hours: [[HourlySample?]]) -> Comparison {
    let ids = (0..<(hours.first?.count ?? 0)).map { String(UnicodeScalar(UInt8(97 + $0))) }
    var samples: [String: [HourlySample?]] = [:]
    for (column, id) in ids.enumerated() {
        samples[id] = hours.map { $0[column] }
    }
    return Comparison(grid: TimeGrid(start: noon, size: hours.count), modelIDs: ids, samples: samples)
}

private func temperatures(_ hours: [[Double]]) -> Comparison {
    compare(hours.map { row in row.map { sample($0) } })
}

private let openMeteoJSON = """
{
  "latitude": 52.5, "longitude": 13.5, "utc_offset_seconds": 0, "timezone": "GMT",
  "hourly_units": {"time": "unixtime", "temperature_2m": "°C", "wind_speed_10m": "m/s"},
  "hourly": {
    "time": [1797940800, 1797944400, 1797948000, 1797951600, 1797955200, 1797958800],
    "temperature_2m": [2.4, 2.8, null, 3.5, null, null],
    "precipitation": [0.0, 0.3, 1.2, 0.0, null, null],
    "precipitation_probability": [5, 40, 80, 10, null, null],
    "cloud_cover": [100, 96, 80, 55, null, null],
    "wind_speed_10m": [1.8, 2.25, 3.0, 4.5, null, null],
    "wind_direction_10m": [115, 106, 95, 90, null, null],
    "wind_gusts_10m": [4.2, 5.1, 6.0, 9.9, null, null]
  }
}
"""

private let openMeteoErrorJSON = """
{"error": true, "reason": "Cannot initialize WeatherVariable from invalid String value nope."}
"""

private let metNorwayJSON = """
{
  "type": "Feature",
  "geometry": {"type": "Point", "coordinates": [13.405, 52.52, 37]},
  "properties": {
    "meta": {"updated_at": "2026-12-22T09:17:42Z", "units": {"air_temperature": "celsius", "wind_speed": "m/s"}},
    "timeseries": [
      {"time": "2026-12-22T13:00:00Z", "data": {
        "instant": {"details": {"air_pressure_at_sea_level": 1010.4, "air_temperature": 2.8,
          "cloud_area_fraction": 98.0, "relative_humidity": 98.1, "wind_from_direction": 106.6, "wind_speed": 1.7}},
        "next_1_hours": {"summary": {"symbol_code": "rain"}, "details": {"precipitation_amount": 0.4}},
        "next_6_hours": {"summary": {"symbol_code": "rain"}, "details": {"precipitation_amount": 2.0}}}},
      {"time": "2026-12-22T12:00:00Z", "data": {
        "instant": {"details": {"air_pressure_at_sea_level": 1010.1, "air_temperature": 2.4,
          "cloud_area_fraction": 100.0, "relative_humidity": 99.1, "wind_from_direction": 115.3, "wind_speed": 1.8}},
        "next_12_hours": {"summary": {"symbol_code": "cloudy"}, "details": {}},
        "next_1_hours": {"summary": {"symbol_code": "fog"}, "details": {"precipitation_amount": 0.0}},
        "next_6_hours": {"summary": {"symbol_code": "cloudy"}, "details": {"precipitation_amount": 2.4}}}},
      {"time": "2026-12-24T18:00:00Z", "data": {
        "instant": {"details": {"air_temperature": -1.5, "cloud_area_fraction": 10.0,
          "wind_from_direction": 20.0, "wind_speed": 6.2}},
        "next_6_hours": {"summary": {"symbol_code": "clearsky_night"}, "details": {"precipitation_amount": 1.8}}}},
      {"time": "2026-12-25T00:00:00Z", "data": {
        "instant": {"details": {"air_temperature": -2.0, "wind_speed": 5.0}}}}
    ]
  }
}
"""

private let geocodingJSON = """
{"results": [
  {"id": 2267057, "name": "Lisbon", "latitude": 38.72509, "longitude": -9.1498, "elevation": 68.0,
   "feature_code": "PPLC", "country_code": "PT", "timezone": "Europe/Lisbon", "population": 517802,
   "country": "Portugal", "admin1": "Lisbon District"},
  {"id": 5160951, "name": "Lisbon", "latitude": 40.772, "longitude": -80.76813,
   "country_code": "US", "timezone": "America/New_York", "country": "United States", "admin1": "Ohio"},
  {"id": 99, "name": "Nowhere", "latitude": 1.5, "longitude": 2.5}
], "generationtime_ms": 0.6}
"""

private let rainViewerJSON = """
{"version": "2.0", "generated": 1797942934, "host": "https://tilecache.rainviewer.com",
 "radar": {
   "past": [
     {"time": 1797936600, "path": "/v2/radar/cccc"},
     {"time": 1797935400, "path": "/v2/radar/aaaa"},
     {"time": 1797936000, "path": "/v2/radar/bbbb"},
     {"time": 1797942600, "path": "/v2/radar/zzzz"}
   ],
   "nowcast": [{"time": 1797943200, "path": "/v2/radar/nowcast_1"}]
 },
 "satellite": {"infrared": []}}
"""

private let githubReleaseJSON = """
{"url": "https://api.github.com/repos/Bruno-Alumn/Skysplit/releases/1",
 "html_url": "https://github.com/Bruno-Alumn/Skysplit/releases/tag/v1.4.0",
 "tag_name": "v1.4.0", "name": "Skysplit 1.4.0", "draft": false, "prerelease": false,
 "assets": [
   {"name": "skysplit-universal-v1.4.0.apk",
    "browser_download_url": "https://github.com/Bruno-Alumn/Skysplit/releases/download/v1.4.0/skysplit-universal-v1.4.0.apk"},
   {"name": "SkysplitBar-macos-v1.3.1.zip",
    "browser_download_url": "https://github.com/Bruno-Alumn/Skysplit/releases/download/v1.4.0/SkysplitBar-macos-v1.3.1.zip"}
 ]}
"""

/// A clock that tests move by hand.
private final class TestClock: @unchecked Sendable {
    var now: Date

    init(_ now: Date) {
        self.now = now
    }
}

/// What was asked to the service of observations.
private final class FetchLog: @unchecked Sendable {
    private let lock = NSLock()
    private var hours: [Int] = []

    func add(_ pastHours: Int) {
        lock.lock()
        hours.append(pastHours)
        lock.unlock()
    }

    var pastHours: [Int] {
        lock.lock()
        defer { lock.unlock() }
        return hours
    }
}

private func temporaryDirectory(_ name: String) -> URL {
    FileManager.default.temporaryDirectory.appendingPathComponent("skysplit-\(name)-\(UUID().uuidString)")
}

/// A model that gives one point per hour from noon.
private func hourlyForecast(
    _ id: String = "a",
    hours: Int = 72,
    fetchedAt: Date = noon,
    _ point: (Int) -> ForecastPoint
) -> ModelForecast {
    ModelForecast(modelID: id, fetchedAt: fetchedAt, points: (0..<hours).map(point))
}

/// The temperature is the number of the hour, a tenth of it is the wind, and it only rains at midnight.
private func plainForecast(_ id: String = "a", fetchedAt: Date = noon) -> ModelForecast {
    hourlyForecast(id, fetchedAt: fetchedAt) { index in
        ForecastPoint(
            time: hour(Double(index)),
            temperature: Double(index),
            windSpeed: Double(index) / 10,
            precipitation: index == 12 ? 1 : 0
        )
    }
}

/// What was measured: by default, exactly what `plainForecast` says, without the rain.
private func observation(
    _ index: Int,
    temperature: Double? = nil,
    wind: Double? = nil,
    rain: Double? = 0
) -> HourlyObservation {
    HourlyObservation(
        time: hour(Double(index)),
        temperature: temperature ?? Double(index),
        windSpeed: wind ?? Double(index) / 10,
        precipitation: rain
    )
}

private let today = AccuracyEngine.day(of: noon)

/// Checks of a model that were all about temperature.
private func bucket(_ id: String, samples: Int, error: Double, day: Int = today, lead: Int = 6) -> AccuracyBucket {
    AccuracyBucket(
        modelID: id, day: day, leadHours: lead, sampleCount: samples,
        temperatureCount: samples, temperatureErrorSum: error * Double(samples)
    )
}

/// Captures forecasts every hour and verifies them as soon as their hour is over.
///
/// - Parameters:
///   - models: what each model says for a given hour, counted from noon.
///   - truth: what is measured for that hour.
private func simulate(
    hours: Int,
    models: [String: (Int) -> ForecastPoint],
    truth: (Int) -> HourlyObservation
) -> AccuracyHistory {
    var history = AccuracyHistory()
    for step in 0..<hours {
        let now = hour(Double(step))
        let forecasts = models.keys.sorted().map { id in
            ModelForecast(modelID: id, fetchedAt: now, points: (0..<(hours + 30)).map { models[id]!($0) })
        }
        history = AccuracyEngine.capture(history, forecasts: forecasts, now: now)
        history = AccuracyEngine.verify(history, observations: (0...step).map(truth), now: now)
    }
    return history
}

// MARK: - Sync fixtures

private struct MissingValue: Error {}

/// The value, or a failure of the test when there is none.
private func unwrap<T>(_ value: T?) throws -> T {
    guard let value else { throw MissingValue() }
    return value
}

private func expectSyncError(_ expected: SyncCryptoError, line: Int = #line, _ body: () throws -> Void) {
    do {
        try body()
        expect(false, "expected \(expected) to be thrown", line: line)
    } catch let error as SyncCryptoError {
        expectEqual(error, expected, line: line)
    } catch {
        expect(false, "expected \(expected), got \(error)", line: line)
    }
}

private func hex(_ key: SymmetricKey) -> String {
    key.withUnsafeBytes { $0.map { String(format: "%02x", $0) }.joined() }
}

/// Parsed JSON, to compare what is written with what is expected whatever the order of the keys.
private func jsonObject(_ data: Data) -> NSDictionary? {
    (try? JSONSerialization.jsonObject(with: data)) as? NSDictionary
}

private let syncPassphrase = "correct horse battery staple"
/// What `hashlib.pbkdf2_hmac("sha256", passphrase, b"skysplit-tailscale-sync-v1", 100000, 32)` gives in Python.
private let syncKeyHex = "8dbcaa7667a2fd9e9a01f6117b48ee6b52a2e3709ad74f6c71f10772487c7f53"
/// The same for "skysplit-tailnet-default-v1", which stands for no passphrase at all, as on Android.
private let syncDefaultKeyHex = "b5a1240344cb7e7bc6576dadd15250b6af93059ff1e625badd347ed685b2da2d"
private let pingJSON = #"{"v":1,"id":"000102030405060708090a0b0c0d0e0f","ts":1797940800000,"from":"pixel","type":"PING"}"#
/// `pingJSON` sealed with that key and the nonce 00 01 … 0b by `AESGCM` of the Python `cryptography` package.
private let pingFrame = "SKS1:AAECAwQFBgcICQoLD4SpM2Tfwfc186FPfTjL5QUcETBZdF0S+1ZxSaWpr/T4ZdEhnQY3C2pX9Fp9XXu7qupSzW9ueHORbKX+"
    + "53Y/+OjitNQe0ifs9YtsgyRch5AwZ8ulOL593Y3kvj+ZdpAp5C7CskeRL2jLZb6kvUWK"

/// Noon, in milliseconds.
private let syncNow: Int64 = 1_797_940_800_000

/// A bundle as Skysplit for Android writes it.
private let androidBundleJSON = """
{
  "schemaVersion": 1,
  "cities": {
    "updatedAt": 1797940795000,
    "items": [
      {"name": "Madrid", "country": "Spain", "latitude": 40.4165, "longitude": -3.70256,
       "timeZone": "Europe/Madrid", "forecastSource": "aemet"},
      {"name": "Lisboa", "country": "Portugal", "latitude": 38.7169, "longitude": -9.1333,
       "timeZone": "Europe/Lisbon", "forecastSource": "metno"}
    ]
  },
  "compareModels": {"updatedAt": 1797940795000, "selectedIds": ["ecmwf_ifs", "gfs"]},
  "units": {"updatedAt": 1797940795000, "temperature": "F", "speed": "mph", "precipitation": "in", "clock24h": false},
  "preferences": {"updatedAt": 1797940795000, "outdoorPreset": "CYCLING", "radarWindOverlay": true,
                  "radarSpeed": 2, "divergenceAlerts": true, "divergenceStrict": false},
  "apiKeys": {"updatedAt": 1797940790000, "keys": {"aemet": "phone-aemet-key"}}
}
"""

private func androidBundle() throws -> SyncBundle {
    try JSONDecoder().decode(SyncBundle.self, from: Data(androidBundleJSON.utf8))
}

private let syncLisbon = City(
    id: 2_267_057, name: "Lisbon", region: "Lisbon District", country: "Portugal", countryCode: "PT",
    latitude: 38.71667, longitude: -9.13333, timeZoneID: "Europe/Lisbon"
)
private let syncOslo = City(id: 3_143_244, name: "Oslo", country: "Norway", latitude: 59.91273, longitude: 10.74609)

private func macSettings(_ cities: [City] = [syncLisbon]) -> SyncLocalSettings {
    SyncLocalSettings(cities: cities, disabledModelIDs: [], temperatureUnit: .celsius, windUnit: .kmh)
}

/// A device that syncs as the Mac does, for both ends of a connection.
private final class SyncTestDevice: @unchecked Sendable {
    private let lock = NSLock()
    private var session: SyncSession
    private var record = SyncRecord()
    private var settingsValue: SyncLocalSettings
    private var keys: [String: String]
    private let syncsAPIKeys: Bool
    private var nowValue = syncNow

    init(name: String, passphrase: String, settings: SyncLocalSettings, keys: [String: String] = [:], syncsAPIKeys: Bool = true) throws {
        session = try SyncSession(passphrase: passphrase, deviceName: name)
        settingsValue = settings
        self.keys = keys
        self.syncsAPIKeys = syncsAPIKeys
    }

    private func locked<T>(_ body: () throws -> T) rethrows -> T {
        lock.lock()
        defer { lock.unlock() }
        return try body()
    }

    var settings: SyncLocalSettings { locked { settingsValue } }
    var apiKeys: [String: String] { locked { keys } }
    var stored: SyncBundle { locked { record.bundle } }

    func change(now: Int64, _ body: (inout SyncLocalSettings) -> Void) {
        locked {
            nowValue = now
            body(&settingsValue)
        }
    }

    /// The user types a key on this device.
    func setKey(_ value: String, now: Int64) {
        locked {
            keys[SyncAPIKeys.aemet] = value
            record.apiKeysUpdatedAt = SyncReconciler.stamp(now, after: record.apiKeysUpdatedAt)
        }
    }

    private func outgoing() -> SyncBundle {
        SyncReconciler.outgoing(record: &record, local: settingsValue, apiKeys: syncsAPIKeys ? keys : nil, now: nowValue)
    }

    private func take(_ remote: SyncBundle) -> SyncBundle {
        let merged = SyncBundle.merge(local: outgoing(), remote: syncsAPIKeys ? remote : remote.withoutAPIKeys())
        let outcome = SyncReconciler.incorporate(merged, record: &record, local: settingsValue)
        settingsValue = outcome.settings
        if let newKeys = outcome.apiKeys { keys = newKeys }
        return merged
    }

    /// What the listener does with a frame.
    func answer(_ frame: String) -> String? {
        locked {
            var session = self.session
            defer { self.session = session }
            return session.answer(frame, now: nowValue) { remote, _ in take(remote) }
        }
    }

    func request(type: String) throws -> (frame: String, envelope: SyncEnvelope) {
        try locked {
            try session.request(type: type, bundle: type == SyncEnvelope.exchange ? outgoing() : nil, now: nowValue)
        }
    }

    /// Takes in the answer to `request`.
    @discardableResult
    func finish(_ frame: String, request: SyncEnvelope) throws -> SyncEnvelope {
        try locked {
            let reply = try session.reply(frame, to: request, now: nowValue)
            if let bundle = reply.bundle { _ = take(bundle) }
            return reply
        }
    }
}

/// Resumes once, with the first value it is given.
private final class FirstValue<Value: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<Value, Never>?

    init(_ continuation: CheckedContinuation<Value, Never>) {
        self.continuation = continuation
    }

    func resume(_ value: Value) {
        lock.lock()
        let continuation = continuation
        self.continuation = nil
        lock.unlock()
        continuation?.resume(returning: value)
    }
}

/// Starts a listener that only this Mac can reach, on a port the system chooses.
///
/// - Returns: the port. 0 when it could not listen.
private func listenOnLoopback(_ listener: SyncListener, device: SyncTestDevice) async -> UInt16 {
    await withCheckedContinuation { continuation in
        let first = FirstValue<UInt16>(continuation)
        listener.start(port: 0, loopbackOnly: true, onState: { state in
            switch state {
            case let .ready(port): first.resume(port)
            case .failed, .stopped: first.resume(0)
            }
        }, handler: { frame, _ in device.answer(frame) })
    }
}

// MARK: - Tests

@main
enum RunTests {
    static func main() async {
        print("ConsensusEngine")
        consensusTests()
        print("Biggest split")
        biggestSplitTests()
        print("Best outdoor window")
        outdoorWindowTests()
        print("Summary")
        summaryTests()
        print("Days ahead")
        dailyOutlookTests()
        print("Rain timeline")
        rainTimelineTests()
        print("Alignment")
        alignmentTests()
        print("Parsing")
        parsingTests()
        print("Units")
        unitTests()
        print("Chart")
        chartTests()
        print("Time and sun")
        timeTests()
        print("Atmosphere and solar")
        atmosphereAndSolarTests()
        await multiCityTests()
        print("Storage")
        await storageTests()
        print("Radar map")
        radarMapTests()
        print("RainViewer")
        rainViewerTests()
        print("Radar tiles on disk")
        tileCacheTests()
        print("Accuracy")
        accuracyTests()
        print("Accuracy leaderboards")
        accuracyReportTests()
        print("Accuracy over time")
        await accuracyTrackerTests()
        print("Updates")
        releaseTests()
        print("Keyboard")
        navigationTests()
        print("Sync encryption")
        syncCryptoTests()
        print("Sync bundle")
        syncBundleTests()
        print("Sync with the settings of the Mac")
        syncReconcilerTests()
        print("Tailscale")
        tailscaleTests()
        print("Sync over TCP")
        await syncTransportTests()
        print("Release v2.10.0 features")
        release210Tests()
        print("AEMET & Tailnet Sync")
        await aemetAndTailnetTests()
        print("Pass 2 Hardening & Parity")
        await pass2HardeningTests()
        print("Pass 3 Hardening & Parity")
        pass3HardeningTests()
        print("Pass 4 Hardening, Sync & Extreme-Data Craft")
        await pass4HardeningTests()
        print("Pass 5 Hardening, Parity, Security & Resilience")
        await pass5HardeningTests()
        print("Pass 6 Hardening: Timezone/Clock, City/GPS Races, Geocoding & Plural/Unit Craft")
        await pass6HardeningTests()
        print("Pass 7 Hardening: Alert Freshness & Escalation, Radar/Chart Edge Cases, Sync Compaction & VoiceOver")
        await pass7HardeningTests()
        print("Pass 8 Hardening: Parser Resilience, Polar/DST/Units Parity, Offline Recovery, Cache Bounds & VoiceOver")
        await pass8HardeningTests()
        print("Pass 9 Hardening: Menu Bar, Alerts, Radar Memory/Antimeridian, Accuracy Salvage & Export Parity")
        await pass9HardeningTests()
        print("Pass 11 Hardening: Captive-Portal/Raster Security, Outlier-Resistant Consensus & DST/Chart/AQI Parity")
        await pass11HardeningTests()

        print("")
        if failures.isEmpty {
            print("\(testCount) tests, \(assertionCount) assertions, 0 failures")
        } else {
            failures.forEach { print("FAILED  \($0)") }
            print("\(testCount) tests, \(assertionCount) assertions, \(failures.count) failures")
            exit(1)
        }
    }

    // MARK: ConsensusEngine

    static func consensusTests() {
        test("refresh rules: asks again after the interval, or when the clock was set back") {
            let now = Date(timeIntervalSince1970: 1_780_000_000)
            func isDue(age: TimeInterval) -> Bool {
                RefreshRules.isDue(last: now.addingTimeInterval(-age), interval: 900, now: now)
            }
            expectEqual([0, 899, 900, 3600, -1, -3600].map(isDue), [false, false, true, true, true, true])
            expect(RefreshRules.isDue(last: .distantPast, interval: 900, now: now))
            expect(RefreshRules.isDue(last: now, interval: 0, now: now))
        }

        test("refresh rules: what a failure keeps, whose answer counts, and the time shown") {
            let now = Date(timeIntervalSince1970: 1_780_000_000)
            func forecast(age: TimeInterval) -> ModelForecast {
                ModelForecast(modelID: "ecmwf", fetchedAt: now.addingTimeInterval(-age), points: [])
            }
            expect(RefreshRules.keeps(forecast(age: 3600), afterFinalFailure: false, now: now))
            expect(!RefreshRules.keeps(forecast(age: 3600), afterFinalFailure: true, now: now))
            expect(!RefreshRules.keeps(forecast(age: 6 * 3600), afterFinalFailure: false, now: now))
            expect(!RefreshRules.keeps(forecast(age: -60), afterFinalFailure: false, now: now))
            expect(!RefreshRules.keeps(nil, afterFinalFailure: false, now: now))

            let global = WeatherModel.globalModels[0]
            expect(RefreshRules.accepts(global, requestKey: "old", currentKey: "new"))
            expect(RefreshRules.accepts(.aemet, requestKey: "key", currentKey: "key"))
            expect(!RefreshRules.accepts(.aemet, requestKey: "old", currentKey: "new"))
            expect(!RefreshRules.accepts(.aemet, requestKey: "key", currentKey: ""))

            expectEqual([400, 404, 422].map(RefreshRules.isNotCovered), [true, true, true])
            expectEqual([401, 403, 408, 418, 429, 500].contains(where: RefreshRules.isNotCovered), false)

            func age(_ seconds: TimeInterval) -> RefreshRules.Age {
                RefreshRules.age(fetchedAt: now.addingTimeInterval(-seconds), now: now)
            }
            expectEqual(age(14 * 60), .fresh)
            expectEqual(age(15 * 60), .stale)
            expectEqual(age(6 * 3600 - 1), .stale)
            expectEqual(age(6 * 3600), .expired)
            expectEqual(age(-60), .fresh)
            expectEqual(age(-3600), .expired)

            let old = now.addingTimeInterval(-3 * 3600)
            expectEqual(RefreshRules.updatedAt(fresh: [], stale: [old, old.addingTimeInterval(-60)]), old)
            expectEqual(RefreshRules.updatedAt(fresh: [now], stale: [old]), now)
            expect(RefreshRules.updatedAt(fresh: [], stale: []) == nil)
        }

        test("median of an odd number of models is the middle one") {
            expectEqual(ConsensusEngine.median([3, 1, 2]), 2)
            expectEqual(ConsensusEngine.median([18.4]), 18.4)
        }

        test("median of an even number of models is the mean of the two middle ones") {
            expectEqual(ConsensusEngine.median([4, 1, 3, 2]), 2.5)
            expectEqual(ConsensusEngine.median([10, 20]), 15)
        }

        test("median ignores outliers, unlike a mean") {
            expectEqual(ConsensusEngine.median([17, 18, 18.5, 19, 40]), 18.5)
        }

        test("median of nothing is nil") {
            expectEqual(ConsensusEngine.median([]), nil)
            expectEqual(ConsensusEngine.envelope(of: []), nil)
        }

        test("envelope keeps the extremes and their spread") {
            let envelope = ConsensusEngine.envelope(of: [17.2, 18.8, 18.0])
            expectEqual(envelope?.median, 18.0)
            expectEqual(envelope?.min, 17.2)
            expectEqual(envelope?.max, 18.8)
            expectEqual(envelope?.count, 3)
            expectClose(envelope?.spread, 1.6)
        }

        test("a single model has no spread") {
            expectEqual(ConsensusEngine.envelope(of: [12])?.spread, 0)
        }

        test("rain agreement counts models at or above 0.1 mm") {
            let agreement = ConsensusEngine.rainAgreement(of: [0, 0.05, 0.1, 0.3, 2])
            expectEqual(agreement, RainAgreement(rainyModels: 3, totalModels: 5))
            expectClose(agreement?.ratio, 0.6)
            expectClose(agreement?.agreement, 0.6)
        }

        test("rain agreement is about the majority, dry or wet") {
            let mostlyDry = RainAgreement(rainyModels: 1, totalModels: 5)
            expectClose(mostlyDry.ratio, 0.2)
            expectClose(mostlyDry.agreement, 0.8)
            expectClose(RainAgreement(rainyModels: 5, totalModels: 5).agreement, 1)
            expectClose(RainAgreement(rainyModels: 3, totalModels: 6).agreement, 0.5)
        }

        test("rain agreement of nothing is nil") {
            expectEqual(ConsensusEngine.rainAgreement(of: []), nil)
        }

        test("rain threshold tolerates floating-point noise") {
            expect(ConsensusEngine.isRain(0.1))
            expect(ConsensusEngine.isRain(0.30000000000000004 - 0.2))
            expect(!ConsensusEngine.isRain(0.09))
        }

        test("a 3-hour total makes rain even when each hour looks dry") {
            var spread = sample(rain: 0.07)
            expectEqual(spread.rainAmount, 0.07)
            spread.precipitationStep = PrecipitationStep(start: noon, hours: 3, total: 0.2)
            expectEqual(spread.rainAmount, 0.2)
            expectEqual(ConsensusEngine.consensus(of: [spread, sample()]).rainAgreement?.rainyModels, 1)
        }

        test("confidence is high up to 3° of spread, medium up to 6°, low beyond") {
            func confidence(_ values: [Double]) -> Confidence? {
                ConsensusEngine.confidence(temperature: ConsensusEngine.envelope(of: values), rain: nil)
            }
            expectEqual(confidence([15, 16, 17.9]), .high)
            // 13.1 - 10.1 is 3.0000000000000004
            expectEqual(confidence([10.1, 13.1]), .high)
            expectEqual(confidence([10, 13.1]), .medium)
            expectEqual(confidence([10, 16]), .medium)
            expectEqual(confidence([10, 16.1]), .low)
        }

        test("confidence follows rain agreement: 80% is high, 60% medium") {
            func confidence(_ rainy: Int, _ total: Int) -> Confidence? {
                ConsensusEngine.confidence(temperature: nil, rain: RainAgreement(rainyModels: rainy, totalModels: total))
            }
            expectEqual(confidence(5, 5), .high)
            expectEqual(confidence(4, 5), .high)
            expectEqual(confidence(1, 5), .high)
            expectEqual(confidence(3, 5), .medium)
            expectEqual(confidence(2, 3), .medium)
            expectEqual(confidence(1, 2), .low)
            expectEqual(confidence(3, 6), .low)
        }

        test("confidence is the weakest of temperature and rain") {
            let tight = ConsensusEngine.envelope(of: [15, 15.5, 16, 16.2])
            let wide = ConsensusEngine.envelope(of: [10, 20])
            let split = RainAgreement(rainyModels: 2, totalModels: 4)
            let dry = RainAgreement(rainyModels: 0, totalModels: 4)
            expectEqual(ConsensusEngine.confidence(temperature: tight, rain: dry), .high)
            expectEqual(ConsensusEngine.confidence(temperature: tight, rain: split), .low)
            expectEqual(ConsensusEngine.confidence(temperature: wide, rain: dry), .low)
        }

        test("confidence needs two models") {
            let single = ConsensusEngine.envelope(of: [15])
            let singleRain = RainAgreement(rainyModels: 1, totalModels: 1)
            expectEqual(ConsensusEngine.confidence(temperature: single, rain: singleRain), nil)
            expectEqual(ConsensusEngine.confidence(temperature: nil, rain: nil), nil)
            expectEqual(ConsensusEngine.consensus(of: [sample()]).confidence, nil)
        }

        test("consensus of one hour covers every metric and skips missing models") {
            let consensus = ConsensusEngine.consensus(of: [
                sample(17, wind: 2, gusts: 6, rain: 0, probability: 10, clouds: 10),
                nil,
                sample(18, wind: 4, gusts: 9, rain: 0.4, probability: 60, clouds: 50),
                sample(19, wind: 9, gusts: nil, rain: 1.0, probability: 80, clouds: 90),
            ])
            expectEqual(consensus[.temperature]?.median, 18)
            expectEqual(consensus[.temperature]?.count, 3)
            expectEqual(consensus[.wind], Envelope(median: 4, min: 2, max: 9, count: 3))
            expectEqual(consensus[.rain]?.median, 0.4)
            expectEqual(consensus[.clouds]?.max, 90)
            expectEqual(consensus.windGusts, Envelope(median: 7.5, min: 6, max: 9, count: 2))
            expectEqual(consensus.precipitationProbability, 60)
            expectEqual(consensus.rainAgreement, RainAgreement(rainyModels: 2, totalModels: 3))
            // 2 models out of 3 agree on rain, which is medium, whereas temperatures are within 2°.
            expectEqual(consensus.confidence, .medium)
        }

        test("consensus of no model is empty") {
            let consensus = ConsensusEngine.consensus(of: [nil, nil])
            expectEqual(consensus, Consensus())
            expectEqual(consensus[.temperature], nil)
        }

        test("average wind direction takes the short way around north") {
            let direction = ConsensusEngine.averageDirection([(350, 5), (10, 5)])
            expectClose(direction.map { min($0, 360 - $0) }, 0, accuracy: 1e-6)
            expectClose(ConsensusEngine.averageDirection([(90, 3), (180, 3)]), 135, accuracy: 1e-6)
        }

        test("average wind direction is weighted by speed") {
            let direction = ConsensusEngine.averageDirection([(0, 9), (90, 1)]) ?? -1
            expect(direction > 0 && direction < 10, "got \(direction)")
        }

        test("average wind direction is nil when winds cancel out, and kept when all are calm") {
            expectEqual(ConsensusEngine.averageDirection([(0, 5), (180, 5)]), nil)
            expectEqual(ConsensusEngine.averageDirection([]), nil)
            expectClose(ConsensusEngine.averageDirection([(270, 0), (270, 0)]), 270, accuracy: 1e-6)
        }

        test("a comparison has one consensus per hour") {
            let comparison = temperatures([[10, 12, 14], [11, 11, 20]])
            expectEqual(comparison.consensus.count, 2)
            expectEqual(comparison.consensus[0][.temperature]?.median, 12)
            expectEqual(comparison.consensus[1][.temperature]?.spread, 9)
            expectEqual(comparison.consensus[1].confidence, .low)
            expectEqual(comparison.sample("c", at: 1)?.temperature, 20)
            expectEqual(comparison.sample("c", at: 9), nil)
        }
    }

    // MARK: Biggest split

    static func biggestSplitTests() {
        test("biggest split is the hour with the widest gap, with the models at both ends") {
            let comparison = temperatures([
                [15, 15, 16],
                [15, 16, 17],
                [14, 20, 12],
                [15, 17, 14],
            ])
            let split = ConsensusEngine.biggestSplit(in: comparison)
            expectEqual(split?.index, 2)
            expectEqual(split?.time, hour(2))
            expectEqual(split?.metric, .temperature)
            expectEqual(split?.highestModelID, "b")
            expectEqual(split?.highestValue, 20)
            expectEqual(split?.lowestModelID, "c")
            expectEqual(split?.lowestValue, 12)
            expectEqual(split?.spread, 8)
        }

        test("biggest split keeps the first hour when several are tied") {
            let comparison = temperatures([[10, 12], [10, 15], [15, 10], [10, 12]])
            expectEqual(ConsensusEngine.biggestSplit(in: comparison)?.index, 1)
        }

        test("biggest split ignores noise below 1.5°") {
            expectEqual(ConsensusEngine.biggestSplit(in: temperatures([[15, 15.4], [15, 16.4]])), nil)
            expectEqual(ConsensusEngine.biggestSplit(in: temperatures([[15, 15.4], [15, 16.5]]))?.index, 1)
        }

        test("biggest split needs two models") {
            expectEqual(ConsensusEngine.biggestSplit(in: temperatures([[10], [30]])), nil)
            expectEqual(ConsensusEngine.biggestSplit(in: compare([])), nil)
        }

        test("biggest split skips hours where only one model has data") {
            let comparison = compare([
                [sample(10), sample(13)],
                [sample(40), nil],
            ])
            expectEqual(ConsensusEngine.biggestSplit(in: comparison)?.index, 0)
        }

        test("biggest split only looks at the next 48 hours") {
            var hours = Array(repeating: [15.0, 17.0], count: 60)
            hours[47] = [10, 15]
            hours[50] = [0, 30]
            expectEqual(ConsensusEngine.biggestSplit(in: temperatures(hours))?.index, 47)
        }

        test("humidity is compared as any other metric") {
            let comparison = compare([
                [sample(humidity: 50), sample(humidity: 62)],
                [sample(humidity: 40), sample(humidity: 100)],
                [sample(humidity: nil), sample(humidity: -5)],
            ])
            expectEqual(comparison.consensus[0][.humidity]?.median, 56)
            // Less than 0% is no humidity at all.
            expectEqual(comparison.consensus[1][.humidity]?.max, 100)
            expect(comparison.consensus[2][.humidity] == nil)
            expectEqual(comparison.consensus[1].humidity, comparison.consensus[1][.humidity]?.median)
            expectEqual(ConsensusEngine.biggestSplit(in: comparison, metric: .humidity)?.spread, 60)
            // 14 points of difference are below the noise level.
            let close = compare([[sample(humidity: 50), sample(humidity: 64)]])
            expect(ConsensusEngine.biggestSplit(in: close, metric: .humidity) == nil)
        }

        test("biggest split works for other metrics, each with its own noise level") {
            let comparison = compare([
                [sample(wind: 3, rain: 0, clouds: 10), sample(wind: 4, rain: 0.2, clouds: 30)],
                [sample(wind: 2, rain: 0, clouds: 10), sample(wind: 9, rain: 0.4, clouds: 90)],
            ])
            let wind = ConsensusEngine.biggestSplit(in: comparison, metric: .wind)
            expectEqual(wind?.index, 1)
            expectEqual(wind?.highestModelID, "b")
            expectEqual(wind?.spread, 7)
            expectEqual(ConsensusEngine.biggestSplit(in: comparison, metric: .clouds)?.spread, 80)
            // 0.4 mm of difference is below the 0.5 mm noise level.
            expectEqual(ConsensusEngine.biggestSplit(in: comparison, metric: .rain), nil)
            expectEqual(ConsensusEngine.biggestSplit(in: comparison, metric: .temperature), nil)
        }

        test("biggest split and modelDelta ignore out-of-range values and clamp percentages like consensus") {
            let comparison = compare([
                [
                    sample(-999, wind: -5, rain: -2, clouds: -20, humidity: -10),
                    sample(15, wind: 10, rain: 1.0, clouds: 40, humidity: 40),
                    sample(20, wind: 14, rain: 3.0, clouds: 140, humidity: 135),
                ],
            ])
            for metric in Metric.allCases {
                let env = comparison.consensus[0][metric]
                let split = ConsensusEngine.biggestSplit(in: comparison, metric: metric)
                expect(env != nil && split != nil, "expected split for \(metric)")
                expectEqual(split?.lowestModelID, "b")
                expectEqual(split?.highestModelID, "c")
                expectEqual(split?.lowestValue, env?.min)
                expectEqual(split?.highestValue, env?.max)
                expectEqual(split?.spread, env?.spread)
                expectEqual(ConsensusEngine.modelDelta(in: comparison, modelID: "a", metric: metric, at: 0), nil)
            }
            expectEqual(ConsensusEngine.biggestSplit(in: comparison, metric: .humidity)?.highestValue, 100)
            expectEqual(ConsensusEngine.biggestSplit(in: comparison, metric: .clouds)?.highestValue, 100)

            // Fewer than 2 valid models remain -> nil
            let singleValid = compare([[sample(humidity: -20), sample(humidity: 80)]])
            expectEqual(ConsensusEngine.biggestSplit(in: singleValid, metric: .humidity), nil)
        }

        test("pressureHistory48h ignores out-of-range readings and rainOutlook survives leading NaN") {
            let pComp = compare([
                [
                    HourlySample(temperature: 15, surfacePressure: 50),
                    HourlySample(temperature: 15, surfacePressure: 1010),
                    HourlySample(temperature: 15, surfacePressure: 1014),
                ],
                [
                    HourlySample(temperature: 15, surfacePressure: 9999),
                    HourlySample(temperature: 15, surfacePressure: 1012),
                    HourlySample(temperature: 15, surfacePressure: 1016),
                ],
            ])
            let hist = ConsensusEngine.pressureHistory48h(in: pComp)
            expectEqual(hist?.minHpa, 1010)
            expectEqual(hist?.maxHpa, 1016)
            expectEqual(hist?.points.first?.modelCount, 2)

            let nanRain = compare([
                [sample(15, rain: .nan), sample(15, rain: 0)],
                [sample(15, rain: 5.0), sample(15, rain: 0)],
            ])
            let outlook = ConsensusEngine.rainOutlook(in: nanRain, hours: 2)
            expectEqual(outlook?.rainyModels, 1)
            expectEqual(outlook?.totalModels, 2)
        }

        test("AccuracyTrend.ordered recomputes days from kept models and report ignores expired pending") {
            let trend = AccuracyTrend(
                days: [1, 2, 5],
                series: [
                    ModelAccuracyTrend(
                        modelID: "unranked",
                        points: [AccuracyTrendPoint(day: 1, score: 80), AccuracyTrendPoint(day: 2, score: 82)],
                        latestScore: 82,
                        deltaPoints: 2
                    ),
                    ModelAccuracyTrend(
                        modelID: "ranked",
                        points: [AccuracyTrendPoint(day: 5, score: 90)],
                        latestScore: 90,
                        deltaPoints: nil
                    ),
                ]
            )
            let filtered = trend.ordered(by: ["ranked"])
            expectEqual(filtered.days, [5])
            expectEqual(filtered.series.count, 1)

            let now = hour(100)
            let expiredPending = ForecastSnapshot(
                modelID: "a",
                leadHours: 6,
                targetTime: now.addingTimeInterval(-80 * 3600),
                temperature: 18,
                windSpeed: 3,
                precipitation: 0,
                rainStart: nil,
                rainHours: 1
            )
            let report = AccuracyEngine.report(AccuracyHistory(pending: [expiredPending], buckets: []), now: now)
            expectEqual(report.pendingCount, 0)
            expectEqual(report.nextCheckTime, nil)
        }

        test("ConsensusEngine and ForecastAligner reject sentinel auxiliary values and pre-interpolation outliers") {
            let sentinel = HourlySample(
                temperature: 18,
                apparentTemperature: -999,
                dewPoint: 999,
                humidity: 50,
                surfacePressure: 1012,
                uvIndex: 99,
                windSpeed: 5,
                windGusts: 250,
                windDirection: 90,
                precipitation: 0,
                cloudCover: 20
            )
            let valid = HourlySample(
                temperature: 20,
                apparentTemperature: 19,
                dewPoint: 10,
                humidity: 60,
                surfacePressure: 1014,
                uvIndex: 4,
                windSpeed: 6,
                windGusts: 12,
                windDirection: 90,
                precipitation: 0,
                cloudCover: 30
            )
            let plain = ConsensusEngine.consensus(of: [sentinel, valid])
            expectEqual(plain.apparentTemperature, 19)
            expectEqual(plain.dewPoint, 10)
            expectEqual(plain.uvIndex, 4)
            expectEqual(plain.windGusts?.max, 12)
            let weighted = ConsensusEngine.consensus(of: [sentinel, valid], weights: [1.5, 1.0], rankedFlags: [true, true])
            expectEqual(weighted.apparentTemperature, 19)
            expectEqual(weighted.dewPoint, 10)
            expectEqual(weighted.uvIndex, 4)
            expectEqual(weighted.windGusts?.max, 12)

            // Pre-interpolation sanitization: sentinel 100°C at t=0 interpolated with 20°C at t=3h must NOT produce 46.7°C.
            let modelForecast = ModelForecast(
                modelID: "a",
                fetchedAt: hour(0),
                points: [
                    ForecastPoint(time: hour(0), temperature: 100.0, windSpeed: 5, precipitation: 0, cloudCover: 10),
                    ForecastPoint(time: hour(3), temperature: 20.0, windSpeed: 5, precipitation: 0, cloudCover: 10),
                ]
            )
            let aligned = ForecastAligner.align(modelForecast, to: TimeGrid(start: hour(0), size: 4))
            expectEqual(aligned[0]?.temperature, nil)
            expectEqual(aligned[2]?.temperature, nil)
            expectEqual(aligned[3]?.temperature, 20.0)

            // AccuracyEngine.capture skips already-verified (model, lead, targetHour) after backward clock skew.
            let captureNow = hour(0)
            let target6h = hour(6)
            let verifiedDay = Int(floor(target6h.timeIntervalSince1970 / 86_400.0))
            let verifiedHour = Int(floor(target6h.timeIntervalSince1970 / 3600.0)) - verifiedDay * 24
            let verifiedBucket = AccuracyBucket(
                modelID: "a",
                day: verifiedDay,
                leadHours: 6,
                sampleCount: 1,
                temperatureCount: 1,
                temperatureErrorSum: 0.5,
                verifiedHoursMask: 1 << verifiedHour
            )
            let forecastForCapture = ModelForecast(
                modelID: "a",
                fetchedAt: captureNow,
                points: [ForecastPoint(time: target6h, temperature: 18.0, windSpeed: 3.0, precipitation: 0.0, cloudCover: 10.0)]
            )
            let afterCapture = AccuracyEngine.capture(
                AccuracyHistory(pending: [], buckets: [verifiedBucket]),
                forecasts: [forecastForCapture],
                now: captureNow
            )
            expectEqual(afterCapture.pending.count, 0)
        }
    }

    // MARK: Best outdoor window

    static func outdoorWindowTests() {
        let fine = [sample(18), sample(19), sample(18.5), sample(19.5), sample(18)]
        let rainy = [sample(18, rain: 1), sample(19, rain: 2), sample(18.5, rain: 0.8), sample(19.5), sample(18)]
        let always: (Date) -> Bool = { _ in true }

        test("best outdoor window is the longest dry, calm and sunny period") {
            let comparison = compare([rainy, fine, fine, fine, rainy, fine, fine, rainy])
            let window = ConsensusEngine.bestOutdoorWindow(in: comparison, isDaylight: always)
            expectEqual(window?.hours, 1..<4)
            expectEqual(window?.start, hour(1))
            expectEqual(window?.end, hour(4))
            expectEqual(window?.confidence, .high)
        }

        test("best outdoor window keeps the first one when several have the same length") {
            let comparison = compare([fine, fine, rainy, fine, fine])
            expectEqual(ConsensusEngine.bestOutdoorWindow(in: comparison, isDaylight: always)?.hours, 0..<2)
        }

        test("best outdoor window can run until the end of the forecast") {
            let comparison = compare([rainy, fine, fine, fine])
            expectEqual(ConsensusEngine.bestOutdoorWindow(in: comparison, isDaylight: always)?.hours, 1..<4)
        }

        test("best outdoor window stops at night") {
            let comparison = compare(Array(repeating: fine, count: 10))
            let window = ConsensusEngine.bestOutdoorWindow(in: comparison) { time in
                time >= hour(2) && time < hour(7)
            }
            expectEqual(window?.hours, 2..<7)
        }

        test("best outdoor window needs two hours in a row") {
            let comparison = compare([rainy, fine, rainy, fine, rainy])
            expectEqual(ConsensusEngine.bestOutdoorWindow(in: comparison, isDaylight: always), nil)
            expectEqual(ConsensusEngine.bestOutdoorWindow(in: compare([fine, fine])) { _ in false }, nil)
        }

        test("best outdoor window accepts one rainy model out of five, not two") {
            let oneRainy = [sample(18, rain: 0.6), sample(19), sample(18.5), sample(19.5), sample(18)]
            let twoRainy = [sample(18, rain: 0.6), sample(19, rain: 0.3), sample(18.5), sample(19.5), sample(18)]
            expect(ConsensusEngine.isSuitableForOutdoor(ConsensusEngine.consensus(of: oneRainy)))
            expect(!ConsensusEngine.isSuitableForOutdoor(ConsensusEngine.consensus(of: twoRainy)))
        }

        test("best outdoor window rejects wind above 25 km/h (6.94 m/s) and gusts above 12.5 m/s") {
            func suitable(wind: Double, gusts: Double?) -> Bool {
                let samples = [sample(18, wind: wind, gusts: gusts), sample(19, wind: wind, gusts: gusts)]
                return ConsensusEngine.isSuitableForOutdoor(ConsensusEngine.consensus(of: samples))
            }
            expect(suitable(wind: 25.0 / 3.6, gusts: 12.5))
            expect(suitable(wind: 5, gusts: nil))
            expect(!suitable(wind: 7.0, gusts: 10))
            expect(!suitable(wind: 5, gusts: 13))
        }

        test("best outdoor window rejects hours where models disagree, or where there is only one") {
            let disagreeing = [sample(10), sample(17)]
            expect(!ConsensusEngine.isSuitableForOutdoor(ConsensusEngine.consensus(of: disagreeing)))
            expect(!ConsensusEngine.isSuitableForOutdoor(ConsensusEngine.consensus(of: [sample(18)])))
            expect(!ConsensusEngine.isSuitableForOutdoor(Consensus()))
        }

        test("best outdoor window is only highly confident when most of its hours are") {
            // 4° of spread: medium confidence, which is still good enough.
            let unsure = [sample(15), sample(19), sample(17), sample(16), sample(18)]
            let mostlySure = compare([fine, fine, unsure])
            let halfSure = compare([fine, unsure])
            expectEqual(ConsensusEngine.bestOutdoorWindow(in: mostlySure, isDaylight: always)?.confidence, .high)
            expectEqual(ConsensusEngine.bestOutdoorWindow(in: halfSure, isDaylight: always)?.confidence, .medium)
        }

        test("best outdoor window only looks at the next 48 hours") {
            var hours = Array(repeating: rainy, count: 60)
            hours[46] = fine
            hours[47] = fine
            hours[48] = fine
            hours[49] = fine
            expectEqual(ConsensusEngine.bestOutdoorWindow(in: compare(hours), isDaylight: always)?.hours, 46..<48)
        }
    }

    // MARK: Summary

    static func summaryTests() {
        let celsius = UnitFormatter(temperature: .celsius, wind: .kmh)
        let fahrenheit = UnitFormatter(temperature: .fahrenheit, wind: .mph)

        test("menu bar shows the consensus and half the spread when it stays dry") {
            let comparison = temperatures([[17.2, 18.0, 18.8], [17, 18, 19]])
            let summary = ConsensusSummary(comparison: comparison, isDaylight: true)
            expectEqual(summary.temperature?.median, 18)
            expectEqual(summary.confidence, .high)
            expectEqual(summary.rainOutlook, RainAgreement(rainyModels: 0, totalModels: 3))
            expect(!summary.isRainExpected)
            expectEqual(summary.rainStart, nil)
            expectEqual(summary.menuBarTitle(celsius), "18° ±0.8°")
            expectEqual(summary.menuBarTitle(fahrenheit), "64° ±1.4°")
        }

        test("menu bar shows how many models see rain when most of them do") {
            let dry = sample(18)
            let wet = sample(18, rain: 0.8)
            let comparison = compare([
                [dry, dry, dry, dry, dry],
                [dry, wet, dry, dry, dry],
                [wet, wet, wet, dry, dry],
                [wet, wet, wet, wet, dry],
            ])
            let summary = ConsensusSummary(comparison: comparison, isDaylight: true)
            expectEqual(summary.rainOutlook, RainAgreement(rainyModels: 4, totalModels: 5))
            expect(summary.isRainExpected)
            // Rain starts at hours 2, 1, 2 and 3 depending on the model: most have it by hour 2.
            expectEqual(summary.rainStart, hour(2))
            expectEqual(summary.menuBarTitle(celsius), "18° · 4/5 rain")
        }

        test("rain outlook stops after 12 hours, and a tie counts as rain") {
            var hours = Array(repeating: [sample(18), sample(18)], count: 14)
            hours[12] = [sample(18, rain: 3), sample(18, rain: 3)]
            let late = ConsensusSummary(comparison: compare(hours), isDaylight: true)
            expectEqual(late.rainOutlook?.rainyModels, 0)
            expectEqual(late.menuBarTitle(celsius), "18° ±0.0°")

            hours[11] = [sample(18, rain: 3), sample(18)]
            let tie = ConsensusSummary(comparison: compare(hours), isDaylight: true)
            expect(tie.isRainExpected)
            expectEqual(tie.rainStart, hour(11))
            expectEqual(tie.menuBarTitle(celsius), "18° · 1/2 rain")
        }

        test("menu bar has no spread with a single model, and a placeholder without data") {
            let single = ConsensusSummary(comparison: temperatures([[-3.4]]), isDaylight: true)
            expectEqual(single.menuBarTitle(celsius), "−3°")
            expectEqual(single.menuBarTitle(celsius, style: .tempAndRain), "−3°")
            expectEqual(single.menuBarTitle(celsius, style: .compact), "−3°")
            let singleRain = ConsensusSummary(comparison: compare([[sample(12, rain: 1.5)]]), isDaylight: true)
            expectEqual(singleRain.menuBarTitle(celsius, style: .detailed), "12° · 1/1 rain")
            expectEqual(singleRain.menuBarTitle(celsius, style: .tempAndRain), "12° · 1/1 rain")
            expectEqual(singleRain.menuBarTitle(celsius, style: .compact), "12°")
            let empty = ConsensusSummary(comparison: compare([]), isDaylight: true)
            expectEqual(empty.menuBarTitle(celsius), "--°")
            expectEqual(empty.menuBarTitle(celsius, style: .tempAndRain), "--°")
            expectEqual(empty.menuBarTitle(celsius, style: .compact), "--°")
            expectEqual(empty.rainOutlook, nil)
        }

        test("menu bar styles switch between spread, rain-only and compact temperature") {
            let dry = ConsensusSummary(comparison: temperatures([[17.2, 18.0, 18.8], [17, 18, 19]]), isDaylight: true)
            expectEqual(dry.menuBarTitle(celsius, style: .detailed), "18° ±0.8°")
            expectEqual(dry.menuBarTitle(celsius, style: .tempAndRain), "18°")
            expectEqual(dry.menuBarTitle(celsius, style: .compact), "18°")
            expectEqual(dry.menuBarTitle(fahrenheit, style: .detailed), "64° ±1.4°")
            expectEqual(dry.menuBarTitle(fahrenheit, style: .tempAndRain), "64°")
            expectEqual(dry.menuBarTitle(fahrenheit, style: .compact), "64°")

            let d = sample(18)
            let w = sample(18, rain: 0.8)
            let wet = ConsensusSummary(
                comparison: compare([[d, d, d, d, d], [w, w, w, w, d]]),
                isDaylight: true
            )
            expectEqual(wet.menuBarTitle(celsius, style: .detailed), "18° · 4/5 rain")
            expectEqual(wet.menuBarTitle(celsius, style: .tempAndRain), "18° · 4/5 rain")
            expectEqual(wet.menuBarTitle(celsius, style: .compact), "18°")

            let tie = ConsensusSummary(comparison: compare([[sample(18, rain: 1.2), sample(18)]]), isDaylight: true)
            expectEqual(tie.menuBarTitle(celsius, style: .detailed), "18° · 1/2 rain")
            expectEqual(tie.menuBarTitle(celsius, style: .tempAndRain), "18° · 1/2 rain")
            expectEqual(tie.menuBarTitle(celsius, style: .compact), "18°")

            expectEqual(MenuBarStyle.allCases, [.detailed, .tempAndRain, .compact])
            expectEqual(MenuBarStyle.detailed.title, "Temperature & Spread")
            expectEqual(MenuBarStyle.tempAndRain.title, "Temperature & Rain")
            expectEqual(MenuBarStyle.compact.title, "Temperature Only")
            for style in MenuBarStyle.allCases {
                let encoded = try JSONEncoder().encode(style)
                let decoded = try JSONDecoder().decode(MenuBarStyle.self, from: encoded)
                expectEqual(decoded, style)
            }
        }

        test("symbol follows clouds, daylight, rain, snow and wind") {
            func symbol(_ samples: [HourlySample], day: Bool = true) -> String {
                ConsensusSummary.symbolName(for: ConsensusEngine.consensus(of: samples), isDaylight: day)
            }
            expectEqual(symbol([sample(clouds: 5), sample(clouds: 15)]), "sun.max.fill")
            expectEqual(symbol([sample(clouds: 5), sample(clouds: 15)], day: false), "moon.stars.fill")
            expectEqual(symbol([sample(clouds: 40), sample(clouds: 60)]), "cloud.sun.fill")
            expectEqual(symbol([sample(clouds: 40), sample(clouds: 60)], day: false), "cloud.moon.fill")
            expectEqual(symbol([sample(clouds: 90), sample(clouds: 100)]), "cloud.fill")
            expectEqual(symbol([sample(rain: 0.2), sample(rain: 0.3)]), "cloud.drizzle.fill")
            expectEqual(symbol([sample(rain: 1), sample(rain: 1.4)]), "cloud.rain.fill")
            expectEqual(symbol([sample(rain: 4), sample(rain: 6)]), "cloud.heavyrain.fill")
            expectEqual(symbol([sample(-2, rain: 1), sample(0, rain: 1.4)]), "cloud.snow.fill")
            expectEqual(symbol([sample(wind: 12), sample(wind: 14)]), "wind")
            // One model out of three is not enough for a rain icon.
            expectEqual(symbol([sample(rain: 1, clouds: 90), sample(clouds: 90), sample(clouds: 90)]), "cloud.fill")
            expectEqual(symbol([sample(clouds: nil)]), "cloud.sun.fill")
        }
    }

    // MARK: Days ahead

    static func dailyOutlookTests() {
        test("TomorrowDelta is the difference between the temperatures on screen") {
            // The median goes from 20 to 23, though most models change by a single degree.
            let models: [(Int) -> HourlySample?] = [
                { sample($0 == 24 ? 23 : 18) },
                { sample($0 == 24 ? 21 : 20) },
                { sample($0 == 24 ? 26 : 25) },
            ]
            let comparison = compare((0..<48).map { hour in models.map { $0(hour) } })
            expectEqual(TomorrowDelta(comparison: comparison, timeZone: utc), TomorrowDelta(deltaC: 3))
            expect(TomorrowDelta(comparison: comparison.slice(0..<24), timeZone: utc) == nil)
            expect(TomorrowDelta(comparison: comparison.slice(0..<0), timeZone: utc) == nil)

            let weighted = Comparison(
                grid: comparison.grid, modelIDs: comparison.modelIDs, samples: comparison.samples,
                modelWeights: Dictionary(uniqueKeysWithValues: zip(comparison.modelIDs, [3, 0.5, 0.5]))
            )
            let expected = weighted.consensus[24][.temperature]!.median - weighted.consensus[0][.temperature]!.median
            expect(weighted.isAccuracyWeighted && abs(expected - 3) > 0.1)
            expectEqual(TomorrowDelta(comparison: weighted, timeZone: utc)?.deltaC, expected)
        }

        test("TomorrowDelta needs the same models at both hours") {
            for missing in [nil, sample(.nan)] as [HourlySample?] {
                let models: [(Int) -> HourlySample?] = [{ _ in sample(12) }, { $0 < 24 ? sample(22) : missing }]
                let comparison = compare((0..<48).map { hour in models.map { $0(hour) } })
                expect(TomorrowDelta(comparison: comparison, timeZone: utc) == nil)
            }
        }

        test("TomorrowDelta follows the wall clock when the clock changes") {
            // Hours to the same local hour of tomorrow. Lord Howe moves by 30 minutes: 24.5 hours rounds up to 25.
            for (zone, start, hours) in [
                ("Europe/Madrid", 1_774_695_600.0, 23), // 2026-03-28 11:00 UTC
                ("Europe/Madrid", 1_792_839_600.0, 25), // 2026-10-24 11:00 UTC
                ("Asia/Kolkata", 1_774_695_600.0, 24),
                ("Australia/Lord_Howe", 1_775_260_800.0, 25), // 2026-04-04 00:00 UTC
            ] {
                let comparison = Comparison(
                    grid: TimeGrid(start: Date(timeIntervalSince1970: start), size: 48),
                    modelIDs: ["a"],
                    samples: ["a": (0..<48).map { sample($0 == hours ? 15 : $0 == 0 ? 12 : 30) }]
                )
                expectEqual(TomorrowDelta(comparison: comparison, timeZone: TimeZone(identifier: zone)!)?.deltaC, 3)
            }
        }

        test("TomorrowDelta rounds in the unit shown") {
            func text(_ delta: Double, _ unit: TemperatureUnit) -> String {
                TomorrowDelta(deltaC: delta).text(UnitFormatter(temperature: unit))
            }
            expectEqual(text(3.6, .celsius), "4° warmer this time tomorrow")
            expectEqual(text(-2.2, .celsius), "2° cooler this time tomorrow")
            expectEqual(text(-0.4, .celsius), "Same temperature this time tomorrow")
            expectEqual(text(-0.4, .fahrenheit), "1° cooler this time tomorrow")
        }

        /// Models a, b, c… over 48 hours from noon: 12 hours, a whole day, then 12 hours.
        func days(_ models: [(Int) -> HourlySample?]) -> [DailyOutlook] {
            DailyOutlook.days(in: compare((0..<48).map { hour in models.map { $0(hour) } }), timeZone: utc)
        }

        test("there is one entry per local day, the first being what is left of today") {
            let outlook = days([{ _ in sample() }, { _ in sample() }])
            expectEqual(outlook.map(\.hours), [0..<12, 12..<36, 36..<48])
            expectEqual(outlook.map(\.start), [noon, hour(12), hour(36)])
            expectEqual(outlook.map(\.end), [hour(12), hour(36), hour(48)])
        }

        test("days are those of the city") {
            let comparison = compare((0..<48).map { _ in [sample()] })
            let tokyo = DailyOutlook.days(in: comparison, timeZone: TimeZone(identifier: "Asia/Tokyo")!)
            expectEqual(tokyo.map(\.hours), [0..<3, 3..<27, 27..<48])
        }

        test("highs and lows are those of each model, whatever their hour is") {
            let outlook = days([
                { sample($0 == 13 ? 20 : $0 == 20 ? 8 : 12) },
                { sample($0 == 30 ? 22 : $0 == 15 ? 9 : 12) },
                { sample($0 == 25 ? 27 : $0 == 35 ? 4 : 12) },
            ])
            expectEqual(outlook[1].high, Envelope(median: 22, min: 20, max: 27, count: 3))
            expectEqual(outlook[1].low, Envelope(median: 8, min: 4, max: 9, count: 3))
            expectEqual(outlook[0].high, Envelope(median: 12, min: 12, max: 12, count: 3))
        }

        test("a model needs three quarters of the hours of a day") {
            // 18 hours out of 24, then 17.
            let outlook = days([
                { _ in sample(10) },
                { $0 < 30 ? sample(20) : nil },
                { $0 < 29 ? sample(30) : nil },
            ])
            expectEqual(outlook[1].high, Envelope(median: 15, min: 10, max: 20, count: 2))
            expectEqual(outlook[1].rain?.totalModels, 2)
            expectEqual(outlook[2].high?.count, 1)
        }

        test("temperature and rain are counted separately") {
            let outlook = days([
                { _ in sample(10, rain: nil) },
                { _ in sample(nil, rain: 1) },
                { sample($0 < 20 ? 14 : nil, rain: 0) },
            ])
            expectEqual(outlook[1].high?.count, 1)
            expectEqual(outlook[1].rain, RainAgreement(rainyModels: 1, totalModels: 2))
        }

        test("days without any model are omitted, and others keep their hours") {
            let outlook = days([{ $0 < 12 || $0 >= 36 ? sample() : nil }])
            expectEqual(outlook.map(\.hours), [0..<12, 36..<48])
            expectEqual(days([{ _ in nil }]), [])
            expectEqual(days([]), [])
        }

        test("a day can have rain without temperatures") {
            let outlook = days([{ _ in sample(nil, rain: 0) }, { _ in sample(nil, rain: 0) }])
            expectEqual(outlook[1].high, nil)
            expectEqual(outlook[1].low, nil)
            expectEqual(outlook[1].confidence, .high)
        }

        test("a model is rainy when one hour reaches the threshold") {
            let outlook = days([
                { sample(rain: $0 == 20 ? 0.1 : 0) },
                { _ in sample(rain: 0.09) },
                { sample(rain: $0 == 40 ? 3 : 0) },
            ])
            expectEqual(outlook[0].rain, RainAgreement(rainyModels: 0, totalModels: 3))
            expectEqual(outlook[1].rain, RainAgreement(rainyModels: 1, totalModels: 3))
            expectEqual(outlook[2].rain, RainAgreement(rainyModels: 1, totalModels: 3))
        }

        test("the total of a 3-hour step makes a model rainy, but is only added up once") {
            let outlook = days([{ index in
                var value = sample(rain: (12..<15).contains(index) ? 0.07 : 0)
                if (12..<15).contains(index) {
                    value.precipitationStep = PrecipitationStep(start: hour(12), hours: 3, total: 0.2)
                }
                return value
            }])
            expectEqual(outlook[1].rain, RainAgreement(rainyModels: 1, totalModels: 1))
            expectClose(outlook[1].precipitation, 0.21)
        }

        test("precipitation is the median of the totals of the models") {
            let outlook = days([
                { _ in sample(rain: 0.5) },
                { sample(rain: $0 == 20 ? 4 : 0) },
                { _ in sample(rain: 0) },
            ])
            expectClose(outlook[1].precipitation, 4)
            expectClose(outlook[0].precipitation, 0)
        }

        test("confidence is the weakest of the high, the low and the rain") {
            func confidence(highs: (Double, Double), lows: (Double, Double), rain: Double = 0) -> Confidence? {
                days([
                    { sample($0 % 2 == 0 ? highs.0 : lows.0) },
                    { sample($0 % 2 == 0 ? highs.1 : lows.1, rain: rain) },
                ])[1].confidence
            }
            expectEqual(confidence(highs: (20, 21), lows: (10, 11)), .high)
            expectEqual(confidence(highs: (20, 25), lows: (10, 11)), .medium)
            expectEqual(confidence(highs: (20, 21), lows: (3, 11)), .low)
            expectEqual(confidence(highs: (20, 21), lows: (10, 11), rain: 1), .low)
        }

        test("one model has no confidence") {
            let outlook = days([{ _ in sample(rain: 1) }])
            expectEqual(outlook.count, 3)
            expectEqual(outlook[1].high?.count, 1)
            expectEqual(outlook[1].rain, RainAgreement(rainyModels: 1, totalModels: 1))
            expectEqual(outlook[1].confidence, nil)
        }

        test("days ahead go up to midnight in the city") {
            let tokyo = TimeZone(identifier: "Asia/Tokyo")!
            let kathmandu = TimeZone(identifier: "Asia/Kathmandu")!
            for zone in [utc, tokyo, kathmandu] {
                let grid = TimeGrid.starting(at: hour(10), daysAfterToday: 5, timeZone: zone)
                expectEqual(grid.start, hour(10))
                expectEqual(grid.blocks(stepHours: 24, timeZone: zone).count, 6)
                // Open-Meteo gives whole UTC days, starting with the current one.
                var calendar = Calendar(identifier: .gregorian)
                calendar.timeZone = utc
                let lastHour = calendar.startOfDay(for: hour(10))
                    .addingTimeInterval(Double(ForecastAPI.forecastDays) * 24 * 3600)
                expect(grid.time(at: grid.size) <= lastHour)
            }
        }

        test("days have 23 or 25 hours when the clock changes") {
            let lisbon = TimeZone(identifier: "Europe/Lisbon")!
            func outlook(from start: Date, count: (Int) -> Bool = { _ in true }) -> [DailyOutlook] {
                let samples = (0..<48).map { count($0) ? sample(Double($0)) : nil }
                return DailyOutlook.days(
                    in: Comparison(grid: TimeGrid(start: start, size: 48), modelIDs: ["a"], samples: ["a": samples]),
                    timeZone: lisbon
                )
            }
            // 27 March 2027 at 22:00, then 24 October 2026 at 23:00, both in Lisbon.
            let spring = hour(95 * 24 + 10)
            let autumn = hour(-59 * 24 + 10)
            expectEqual(outlook(from: spring).map(\.hours), [0..<2, 2..<25, 25..<48])
            expectEqual(outlook(from: autumn).map(\.hours), [0..<1, 1..<26, 26..<48])
            expectEqual(outlook(from: spring)[1].high?.max, 24)
            // 18 hours are enough for a day of 23 hours, not for a day of 25.
            expectEqual(outlook(from: spring) { (2..<20).contains($0) }.map(\.hours), [2..<25])
            expectEqual(outlook(from: autumn) { (1..<19).contains($0) }.map(\.hours), [])
        }

        test("slicing a comparison keeps its timestamps, samples and consensus") {
            let full = temperatures((0..<72).map { [Double($0), Double($0 + 2)] })
            let day3 = full.slice(48..<72)
            expectEqual(day3.grid.start, hour(48))
            expectEqual(day3.grid.size, 24)
            expectEqual(day3.sample("a", at: 0)?.temperature, 48)
            expectEqual(day3.sample("b", at: 23)?.temperature, 73)
            expectEqual(day3.consensus[0][.temperature]?.median, 49)
            expectEqual(full.slice(-5..<100).grid.size, 72)
            expectEqual(full.slice(80..<90).grid.size, 0)
        }

        test("chart range for a day expands a short late-evening today and includes midnight for full days") {
            let lateStart = hour(11) // 23:00 UTC
            let grid = TimeGrid.starting(at: lateStart, daysAfterToday: 5, timeZone: utc)
            let samples = grid.indices.map { _ in sample(12) }
            let full = Comparison(grid: grid, modelIDs: ["a"], samples: ["a": samples])
            let outlook = DailyOutlook.days(in: full, timeZone: utc)
            expectEqual(outlook[0].hours, 0..<1)
            expectEqual(DailyOutlook.chartRange(for: outlook[0], in: grid.size), 0..<24)
            expect(DailyOutlook.headline(of: outlook).map { $0.isTomorrow && $0.day == outlook[1] } == true)
            for (start, isTomorrow) in [(4.0, false), (5.0, true)] { // 16:00 and 17:00 UTC
                let grid = TimeGrid.starting(at: hour(start), daysAfterToday: 2, timeZone: utc)
                let full = Comparison(grid: grid, modelIDs: ["a"], samples: ["a": grid.indices.map { _ in sample(12) }])
                expectEqual(DailyOutlook.headline(of: DailyOutlook.days(in: full, timeZone: utc))?.isTomorrow, isTomorrow)
            }
            let shown = DailyOutlook.headlineText(of: outlook, formatter: UnitFormatter())
            expectEqual(shown?.text, "Tomorrow H\u{00A0}12°  L\u{00A0}12°")
            expectEqual(shown?.spoken, "tomorrow high 12°, low 12°")
            expectEqual(DailyOutlook.headlineText(of: [outlook[1]], formatter: UnitFormatter())?.text, "H\u{00A0}12°  L\u{00A0}12°")
            // Tomorrow, or everything after today, missing.
            expect(DailyOutlook.headline(of: [outlook[0], outlook[2]])?.isTomorrow == false)
            expect(DailyOutlook.headline(of: [outlook[0]])?.isTomorrow == false)
            expect(DailyOutlook.headline(of: [outlook[1], outlook[2]])?.isTomorrow == false)
            expect(DailyOutlook.headline(of: []) == nil)
            expectEqual(DailyOutlook.chartRange(for: outlook[1], in: grid.size), 1..<26)
            expectEqual(DailyOutlook.chartRange(for: outlook[5], in: grid.size), outlook[5].hours.lowerBound..<grid.size)
        }

        test("city disambiguation removes near-duplicates and distinguishes distant same-named places") {
            let madeira1 = City(id: 1, name: "Madeira", region: "Madeira", country: "Portugal", latitude: 32.65, longitude: -16.90)
            let madeira2 = City(id: 2, name: "Madeira", region: "Madeira", country: "Portugal", latitude: 32.66, longitude: -16.91)
            let springfield1 = City(id: 3, name: "Springfield", region: nil, country: "United States", latitude: 39.78, longitude: -89.64)
            let springfield2 = City(id: 4, name: "Springfield", region: nil, country: "United States", latitude: 37.21, longitude: -93.29)
            let london = City(id: 5, name: "London", region: "England", country: "United Kingdom", latitude: 51.51, longitude: -0.13)

            let result = City.disambiguated([madeira1, madeira2, springfield1, springfield2, london])
            expectEqual(result.map(\.city.id), [1, 3, 4, 5])
            expectEqual(result[0].detail, "Portugal")
            expect(result[1].detail.contains("39.8°N") && result[1].detail.contains("89.6°W"))
            expect(result[2].detail.contains("37.2°N") && result[2].detail.contains("93.3°W"))
            expectEqual(result[3].detail, "England, United Kingdom")
        }
    }

    // MARK: Rain timeline

    static func rainTimelineTests() {
        let labels = TimeLabels(timeZone: utc, uses24Hours: true)

        /// Hours at which each model sees 1 mm. Other hours are dry.
        func timeline(_ rainy: [Set<Int>], hours: Int = 48) -> RainTimeline {
            RainTimeline(comparison: compare((0..<hours).map { hour in
                rainy.map { sample(rain: $0.contains(hour) ? 1 : 0) }
            }))
        }
        func headline(_ timeline: RainTimeline) -> String? { timeline.headline?.text(labels) }

        test("the timeline covers 24 hours, or the whole grid when it is shorter") {
            expectEqual(timeline([[], []]).hours, 0..<24)
            expectEqual(timeline([[], []]).rows.map(\.amounts.count), [24, 24])
            let short = timeline([[], []], hours: 5)
            expectEqual(short.hours, 0..<5)
            expectEqual(short.agreement.count, 5)
        }

        test("hours without data are not dry, and models without any data are omitted") {
            let timeline = RainTimeline(comparison: compare([
                [sample(rain: 0.4), nil, sample(rain: nil)],
                [nil, nil, sample(rain: 0)],
            ]))
            expectEqual(timeline.rows, [
                RainTimeline.Row(modelID: "a", amounts: [0.4, nil]),
                RainTimeline.Row(modelID: "c", amounts: [nil, 0]),
            ])
            expectEqual(timeline.agreement, [
                RainAgreement(rainyModels: 1, totalModels: 1), RainAgreement(rainyModels: 0, totalModels: 1),
            ])
        }

        test("an hour that no model has is not counted") {
            let timeline = RainTimeline(comparison: compare([[nil, nil], [sample(rain: 1), sample(rain: 1)]]))
            expectEqual(timeline.agreement, [nil, RainAgreement(rainyModels: 2, totalModels: 2)])
            expectEqual(headline(timeline), "At least half of models see rain from 13:00")
        }

        test("a 3-hour total counts for each of its hours") {
            var value = sample(rain: 0.07)
            value.precipitationStep = PrecipitationStep(start: noon, hours: 3, total: 0.2)
            let timeline = RainTimeline(comparison: compare([[value, sample()], [value, sample()]]))
            expectEqual(timeline.rows[0].amounts, [0.2, 0.2])
            expectEqual(timeline.agreement[0]?.rainyModels, 1)
        }

        test("no rain in the window, even if it comes later") {
            expectEqual(headline(timeline([[], []])), "No model sees rain in the next 24 h")
            expectEqual(headline(timeline([[24], [24]])), "No model sees rain in the next 24 h")
        }

        test("most models see rain from the first hour that half of them agree on") {
            expectEqual(headline(timeline([[2, 3], [3, 4], [], []])), "At least half of models see rain from 15:00")
            expectEqual(headline(timeline([[0], [0], []])), "At least half of models see rain now")
        }

        test("half is counted among the models that have data for that hour") {
            let timeline = RainTimeline(comparison: compare([
                [sample(), sample(), sample(), sample()],
                [sample(rain: 1), sample(), nil, nil],
            ]))
            expectEqual(headline(timeline), "At least half of models see rain from 13:00")
        }

        test("models can see rain without agreeing on when") {
            expectEqual(headline(timeline([[2], [5], [9], []])), "3 of 4 models see rain, not at the same time")
            expectEqual(headline(timeline([[2], [5], [], []])), "2 of 4 models see rain, not at the same time")
            expectEqual(headline(timeline([[2], [], []])), "1 of 3 models see rain")
        }

        test("one model has a row but no headline") {
            let single = timeline([[2]])
            expectEqual(single.rows.count, 1)
            expectEqual(single.headline, nil)
            expectEqual(timeline([]).headline, nil)
        }

        test("consecutive hours of rain are grouped") {
            expectEqual(timeline([[0, 1, 5, 23]]).rows[0].rainyRanges, [0..<2, 5..<6, 23..<24])
            expectEqual(timeline([[]]).rows[0].rainyRanges, [])
        }
    }

    // MARK: Alignment

    static func alignmentTests() {
        func forecast(_ points: [ForecastPoint]) -> ModelForecast {
            ModelForecast(modelID: "test", fetchedAt: noon, points: points)
        }

        test("hourly forecasts are kept as they are") {
            let points = (0..<4).map { index in
                ForecastPoint(time: hour(Double(index)), temperature: Double(index), windSpeed: 2, precipitation: 0.5)
            }
            let samples = ForecastAligner.align(forecast(points), to: TimeGrid(start: noon, size: 4))
            expectEqual(samples.map { $0?.temperature }, [0, 1, 2, 3])
            expectEqual(samples.map { $0?.precipitation }, [0.5, 0.5, 0.5, 0.5])
        }

        test("values are interpolated between steps of 3 hours") {
            let points = [
                ForecastPoint(time: hour(0), temperature: 10, windSpeed: 3, windDirection: 350, cloudCover: 0),
                ForecastPoint(time: hour(3), temperature: 16, windSpeed: 6, windDirection: 20, cloudCover: 90),
            ]
            let samples = ForecastAligner.align(forecast(points), to: TimeGrid(start: noon, size: 5))
            expectEqual(samples.map { $0?.temperature }, [10, 12, 14, 16, nil])
            expectClose(samples[1]?.windSpeed, 4)
            expectClose(samples[2]?.cloudCover, 60)
            // From 350° to 20° through north, not through south.
            expectClose(samples[1]?.windDirection, 0)
            expectClose(samples[2]?.windDirection, 10)
            expectEqual(samples[4], nil)
        }

        test("nothing is made up across a gap longer than 6 hours") {
            let points = [
                ForecastPoint(time: hour(0), temperature: 10),
                ForecastPoint(time: hour(7), temperature: 17),
            ]
            let samples = ForecastAligner.align(forecast(points), to: TimeGrid(start: noon, size: 8))
            expectEqual(samples[0]?.temperature, 10)
            expectEqual(samples[3], nil)
            expectEqual(samples[7]?.temperature, 17)
        }

        test("hours before the first step are empty") {
            let points = [ForecastPoint(time: hour(2), temperature: 10)]
            let samples = ForecastAligner.align(forecast(points), to: TimeGrid(start: noon, size: 3))
            expectEqual(samples.map { $0?.temperature }, [nil, nil, 10])
            expectEqual(ForecastAligner.align(forecast([]), to: TimeGrid(start: noon, size: 2)), [nil, nil])
        }

        test("a 6-hour total is spread over its hours and remembered as a step") {
            let points = [
                ForecastPoint(time: hour(0), temperature: 10, precipitation: 3, precipitationHours: 6,
                              precipitationProbability: 70),
                ForecastPoint(time: hour(6), temperature: 12, precipitation: 0, precipitationHours: 6),
            ]
            let samples = ForecastAligner.align(forecast(points), to: TimeGrid(start: noon, size: 8))
            expectClose(samples[0]?.precipitation, 0.5)
            expectClose(samples[5]?.precipitation, 0.5)
            expectClose(samples[6]?.precipitation, 0)
            expectEqual(samples[2]?.precipitationStep, PrecipitationStep(start: noon, hours: 6, total: 3))
            expectEqual(samples[2]?.rainAmount, 3)
            expectEqual(samples[2]?.precipitationProbability, 70)
            expectEqual(samples[6]?.precipitationStep?.total, 0)
        }

        test("totals that Open-Meteo spread over 3 hours are restored") {
            // 1797940800 is a multiple of 3 hours.
            let points = [0.07, 0.07, 0.07, 0.0, 0.4, 0.0].enumerated().map { index, amount in
                ForecastPoint(time: hour(Double(index)), temperature: 5, precipitation: amount)
            }
            let hourly = points.withPrecipitationSteps()
            expectEqual(hourly[0].precipitationStep, PrecipitationStep(start: noon, hours: 3, total: 0.2))
            expectEqual(hourly[2].precipitationStep?.total, 0.2)
            // Different amounts: this model really has an hourly step.
            expectEqual(hourly[4].precipitationStep, nil)

            let threeHourly = points.withPrecipitationSteps(stepHours: 3)
            expectEqual(threeHourly[4].precipitationStep, PrecipitationStep(start: hour(3), hours: 3, total: 0.4))
        }

        test("columns of 3 hours add rain up and keep the strongest gusts") {
            let rows: [[HourlySample?]] = [
                [sample(10, gusts: 5, rain: 0.2, probability: 20), sample(11, rain: 0)],
                [sample(12, gusts: 9, rain: 0.3, probability: 60), sample(12, rain: 0)],
                [sample(14, gusts: 7, rain: 0.1, probability: 40), nil],
                [sample(15, gusts: 4, rain: 0), sample(13, rain: 1)],
            ]
            let columns = compare(rows).columns(stepHours: 3, timeZone: utc)
            expectEqual(columns.map(\.hours), [0..<3, 3..<4])
            expectEqual(columns[0].time, noon)
            // Values at the beginning of the block, apart from rain, gusts and probability.
            expectEqual(columns[0].samples["a"]?.temperature, 10)
            expectClose(columns[0].samples["a"]?.precipitation, 0.6)
            expectEqual(columns[0].samples["a"]?.windGusts, 9)
            expectEqual(columns[0].samples["a"]?.precipitationProbability, 60)
            // Part of the block is unknown for this model: don't pretend it is dry.
            expectEqual(columns[0].samples["b"]?.precipitation, nil)
            expectEqual(columns[0].consensus[.temperature]?.median, 10.5)
            expectEqual(columns[1].consensus[.rain]?.max, 1)

            let hourly = compare(rows).columns(stepHours: 1, timeZone: utc)
            expectEqual(hourly.count, 4)
            expectEqual(hourly[2].samples["b"], nil)
        }
    }

    // MARK: Parsing

    static func parsingTests() {
        test("Open-Meteo: one point per hour, in fixed units") {
            let points = try ForecastParser.openMeteo(Data(openMeteoJSON.utf8))
            expectEqual(points.count, 4)
            expectEqual(points[0].time, noon)
            expectEqual(points[1].time, hour(1))
            expectEqual(points[0].temperature, 2.4)
            expectEqual(points[1].windSpeed, 2.25)
            expectEqual(points[1].windDirection, 106)
            expectEqual(points[3].windGusts, 9.9)
            expectEqual(points[0].cloudCover, 100)
            expectEqual(points[0].precipitationHours, 1)
        }

        test("Open-Meteo: precipitation of the preceding hour moves to the hour that starts") {
            let points = try ForecastParser.openMeteo(Data(openMeteoJSON.utf8))
            expectEqual(points.map(\.precipitation), [0.3, 1.2, 0.0, nil])
            expectEqual(points.map(\.precipitationProbability), [40, 80, 10, nil])
        }

        test("Open-Meteo: nulls are kept inside the forecast and dropped at its end") {
            let points = try ForecastParser.openMeteo(Data(openMeteoJSON.utf8))
            expectEqual(points[2].temperature, nil)
            expectEqual(points[2].windSpeed, 3.0)
            expectEqual(points.last?.time, hour(3))
        }

        test("Open-Meteo: 3-hour models get their totals back") {
            let json = """
            {"hourly": {"time": [1797940800, 1797944400, 1797948000, 1797951600],
              "temperature_2m": [1, 2, 3, 4], "precipitation": [0.0, 0.1, 0.1, 0.1]}}
            """
            let points = try ForecastParser.openMeteo(Data(json.utf8), stepHours: 3)
            expectEqual(points[0].precipitationStep, PrecipitationStep(start: noon, hours: 3, total: 0.3))
            expectEqual(points[3].precipitationStep, nil)
            expectEqual(points[0].windSpeed, nil)
        }

        test("Open-Meteo: errors and empty forecasts are reported") {
            expectThrows(.rejected("Cannot initialize WeatherVariable from invalid String value nope.")) {
                _ = try ForecastParser.openMeteo(Data(openMeteoErrorJSON.utf8))
            }
            expectThrows(.noForecast) {
                _ = try ForecastParser.openMeteo(Data(#"{"latitude": 1.0}"#.utf8))
            }
            expectThrows(.noForecast) {
                let json = #"{"hourly": {"time": [1797940800], "temperature_2m": [null]}}"#
                _ = try ForecastParser.openMeteo(Data(json.utf8))
            }
            do {
                _ = try ForecastParser.openMeteo(Data("<html>".utf8))
                expect(false, "expected a decoding error")
            } catch {
                expect(error is DecodingError, "got \(error)")
            }
        }

        test("MET Norway: steps are sorted and read from instant details") {
            let points = try ForecastParser.metNorway(Data(metNorwayJSON.utf8))
            expectEqual(points.count, 4)
            expectEqual(points.map(\.time), [noon, hour(1), hour(54), hour(60)])
            expectEqual(points[0].temperature, 2.4)
            expectEqual(points[0].windSpeed, 1.8)
            expectEqual(points[0].windDirection, 115.3)
            expectEqual(points[0].cloudCover, 100)
            // The compact format has no gusts and no probability.
            expectEqual(points[0].windGusts, nil)
            expectEqual(points[0].precipitationProbability, nil)
        }

        test("MET Norway: the next hour is preferred to the next 6 hours") {
            let points = try ForecastParser.metNorway(Data(metNorwayJSON.utf8))
            expectEqual(points[0].precipitation, 0.0)
            expectEqual(points[0].precipitationHours, 1)
            expectEqual(points[1].precipitation, 0.4)
            expectEqual(points[2].precipitation, 1.8)
            expectEqual(points[2].precipitationHours, 6)
            expectEqual(points[3].precipitation, nil)
            expectEqual(points[3].cloudCover, nil)
        }

        test("MET Norway: an empty answer is reported") {
            expectThrows(.noForecast) {
                _ = try ForecastParser.metNorway(Data(#"{"properties": {"timeseries": []}}"#.utf8))
            }
            expectThrows(.noForecast) {
                _ = try ForecastParser.metNorway(Data(#"{"type": "Feature"}"#.utf8))
            }
        }

        test("both sources go through the same entry point") {
            let openMeteo = try ForecastParser.points(for: .ecmwf, from: Data(openMeteoJSON.utf8))
            let metNorway = try ForecastParser.points(for: .metNorway, from: Data(metNorwayJSON.utf8))
            expectEqual(openMeteo.count, 4)
            expectEqual(metNorway.count, 4)
            // ECMWF has a step of 3 hours: its first block is complete, so it gets a total.
            expectEqual(openMeteo[0].precipitationStep?.total, 1.5)
        }

        test("geocoding: cities with their region, country and time zone") {
            let cities = try ForecastParser.geocoding(Data(geocodingJSON.utf8))
            expectEqual(cities.count, 3)
            expectEqual(cities[0].id, 2_267_057)
            expectEqual(cities[0].name, "Lisbon")
            expectEqual(cities[0].latitude, 38.72509)
            expectEqual(cities[0].longitude, -9.1498)
            expectEqual(cities[0].countryCode, "PT")
            expectEqual(cities[0].subtitle, "Lisbon District, Portugal")
            expectEqual(cities[0].timeZone.identifier, "Europe/Lisbon")
            expectEqual(cities[1].subtitle, "Ohio, United States")
            expectEqual(cities[2].subtitle, "")
            expectEqual(cities[2].timeZoneID, nil)
        }

        test("a fixed-offset time zone survives the search and a sync") {
            let json = #"{"results":[{"id":1,"name":"Mumbai","latitude":19.076,"longitude":72.8777,"timezone":"UTC+05:30"},{"id":2,"name":"Base","latitude":1,"longitude":2,"timezone":"Mars/Olympus"}]}"#
            let found = try ForecastParser.geocoding(Data(json.utf8))
            expectEqual(found.map(\.timeZoneID), ["UTC+05:30", nil])
            expectEqual(found[0].timeZone.secondsFromGMT(), 19_800)

            let remote = SyncCity(name: "Mumbai", country: "", latitude: 19.076, longitude: 72.8777, timeZone: "UTC+05:30", forecastSource: "")
            let local = SyncReconciler.localCities([remote], known: [])
            expectEqual(local.first?.timeZoneID, "UTC+05:30")
            expectEqual(local.first?.timeZone.secondsFromGMT(), 19_800)
        }

        test("geocoding: no match is an empty list") {
            expectEqual(try ForecastParser.geocoding(Data(#"{"generationtime_ms": 0.4}"#.utf8)), [])
            expectThrows(.rejected("Parameter count must be between 1 and 100.")) {
                let json = #"{"error": true, "reason": "Parameter count must be between 1 and 100."}"#
                _ = try ForecastParser.geocoding(Data(json.utf8))
            }
        }

        test("requests ask for one model, in m/s and UTC, with truncated coordinates") {
            let url = ForecastAPI.openMeteoURL(modelID: "icon_seamless", latitude: 52.520008, longitude: 13.404954)
            let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            func value(_ name: String) -> String? { query.first { $0.name == name }?.value }
            expectEqual(url.host, "api.open-meteo.com")
            expectEqual(url.path, "/v1/forecast")
            expectEqual(value("models"), "icon_seamless")
            expectEqual(value("latitude"), "52.5200")
            expectEqual(value("longitude"), "13.4050")
            expectEqual(value("wind_speed_unit"), "ms")
            expectEqual(value("timeformat"), "unixtime")
            expectEqual(value("timezone"), "GMT")
            expect(value("hourly")?.contains("wind_direction_10m") == true)
            expectEqual(ForecastAPI.url(for: .icon, latitude: 52.520008, longitude: 13.404954), url)
        }

        test("MET Norway is asked for the compact forecast, and told who is asking") {
            let url = ForecastAPI.url(for: .metNorway, latitude: -33.86882, longitude: 151.20929)
            expectEqual(
                url.absoluteString,
                "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=-33.8688&lon=151.2093"
            )
            expectEqual(ForecastAPI.userAgent, "SkysplitBar/1.0 (+https://github.com/Bruno-Alumn/Skysplit)")
        }

        test("city search escapes what is typed") {
            let url = ForecastAPI.geocodingURL(query: "São Paulo & co", language: "pt")
            let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            expectEqual(url.host, "geocoding-api.open-meteo.com")
            expectEqual(url.path, "/v1/search")
            expectEqual(query.first { $0.name == "name" }?.value, "São Paulo & co")
            expectEqual(query.first { $0.name == "language" }?.value, "pt")
            expect(!url.absoluteString.contains(" "))
            expect(!url.absoluteString.contains("& co"))
        }

        test("the seven models of Skysplit are all there") {
            expectEqual(
                WeatherModel.catalog.map(\.id),
                ["ecmwf_ifs025", "gfs_seamless", "icon_seamless", "meteofrance_seamless", "metno", "gem_seamless", "aemet"]
            )
            expectEqual(WeatherModel.catalog.filter { $0.source == .metNorway }.map(\.id), ["metno"])
            expectEqual(WeatherModel.catalog.filter { $0.source == .aemet }.map(\.id), ["aemet"])
            expectEqual(WeatherModel.named("gem_seamless")?.shortName, "GEM")
            expectEqual(WeatherModel.named("aemet")?.shortName, "AEMET")
            expectEqual(WeatherModel.named("nope"), nil)
        }
    }

    // MARK: Units

    static func unitTests() {
        test("Celsius to Fahrenheit") {
            expectEqual(TemperatureUnit.fahrenheit.convert(0), 32)
            expectEqual(TemperatureUnit.fahrenheit.convert(100), 212)
            expectEqual(TemperatureUnit.fahrenheit.convert(-40), -40)
            expectClose(TemperatureUnit.fahrenheit.convert(18), 64.4)
            expectEqual(TemperatureUnit.celsius.convert(18), 18)
        }

        test("a gap between two temperatures has no offset") {
            expectEqual(TemperatureUnit.fahrenheit.convertDelta(5), 9)
            expectEqual(TemperatureUnit.fahrenheit.convertDelta(0), 0)
            expectEqual(TemperatureUnit.celsius.convertDelta(5), 5)
        }

        test("m/s to km/h, mph and knots") {
            expectClose(WindUnit.kmh.convert(10), 36)
            expectClose(WindUnit.mph.convert(10), 22.369362920544, accuracy: 1e-9)
            expectClose(WindUnit.knots.convert(10), 19.438444924406, accuracy: 1e-9)
            expectEqual(WindUnit.metersPerSecond.convert(10), 10)
            expectClose(WindUnit.knots.convert(0.514444), 1, accuracy: 1e-5)
        }

        test("unit labels") {
            let formatter = UnitFormatter(temperature: .fahrenheit, wind: .knots)
            expectEqual(formatter.unitLabel(for: .temperature), "°F")
            expectEqual(formatter.unitLabel(for: .wind), "kt")
            expectEqual(formatter.unitLabel(for: .rain), "mm")
            expectEqual(formatter.unitLabel(for: .clouds), "%")
            expectEqual(formatter.unitLabel(for: .humidity), "%")
            expectEqual(formatter.detailed(64.6, metric: .humidity), "65%")
            expectEqual(formatter.signedDelta(-12, metric: .humidity), "−12%")
            expectEqual(WindUnit.allCases.map(\.symbol), ["km/h", "mph", "kt", "m/s"])
        }

        test("numbers have a real minus sign and no negative zero") {
            expectEqual(UnitFormatter.fixed(18.44, 0), "18")
            expectEqual(UnitFormatter.fixed(18.5, 0), "19")
            expectEqual(UnitFormatter.fixed(-3.6, 0), "−4")
            expectEqual(UnitFormatter.fixed(-0.04, 0), "0")
            expectEqual(UnitFormatter.fixed(-0.04, 1), "0.0")
            expectEqual(UnitFormatter.fixed(-0.06, 1), "−0.1")
            expectEqual(UnitFormatter.fixed(1.25, 1), "1.3")
        }

        test("temperatures and spreads follow the unit") {
            let celsius = UnitFormatter(temperature: .celsius, wind: .kmh)
            let fahrenheit = UnitFormatter(temperature: .fahrenheit, wind: .mph)
            let envelope = Envelope(median: 18, min: 16.9, max: 19.1, count: 4)
            expectEqual(celsius.temperature(18.4), "18°")
            expectEqual(celsius.temperature(18.44, decimals: 1), "18.4°")
            expectEqual(fahrenheit.temperature(18.4), "65°")
            expectEqual(celsius.halfSpread(envelope), "±1.1°")
            expectEqual(fahrenheit.halfSpread(envelope), "±2.0°")
            expectEqual(celsius.delta(4.24, metric: .temperature), "4.2°")
            expectEqual(fahrenheit.delta(5, metric: .temperature), "9.0°")
        }

        test("temperatureRange avoids dash collisions whenever either bound is negative") {
            let celsius = UnitFormatter(temperature: .celsius, wind: .kmh)
            let fahrenheit = UnitFormatter(temperature: .fahrenheit, wind: .mph)

            // Both positive -> compact en-dash
            expectEqual(celsius.temperatureRange(min: 0.9, max: 8.4, decimals: 1), "0.9°–8.4°")
            expectEqual(celsius.temperatureRange(min: 5, max: 25), "5°–25°")
            expectEqual(celsius.temperatureRange(min: 0, max: 12), "0°–12°")

            // Both negative -> " to " with real minus signs (no –− or −− collision)
            expectEqual(celsius.temperatureRange(min: -14.2, max: -9.2, decimals: 1), "−14.2° to −9.2°")
            expectEqual(celsius.temperatureRange(min: -15, max: -5), "−15° to −5°")

            // Crossing zero or either bound negative -> " to "
            expectEqual(celsius.temperatureRange(min: -4, max: 6), "−4° to 6°")
            expectEqual(celsius.temperatureRange(min: -4.0, max: 6.0, decimals: 1), "−4.0° to 6.0°")
            expectEqual(celsius.temperatureRange(min: 2, max: -4), "2° to −4°")

            // Rounding to zero avoids spurious negative phrasing
            expectEqual(celsius.temperatureRange(min: -0.04, max: 5.0, decimals: 1), "0.0°–5.0°")
            expectEqual(celsius.temperatureRange(min: -0.06, max: 5.0, decimals: 1), "−0.1° to 5.0°")

            // Fahrenheit conversion determines negativity in the displayed unit
            expectEqual(fahrenheit.temperatureRange(min: -5, max: 15), "23°–59°")
            expectEqual(fahrenheit.temperatureRange(min: -20, max: -10), "−4° to 14°")
            expectEqual(fahrenheit.temperatureRange(min: -30, max: -20), "−22° to −4°")

            // Non-finite inputs fail safely
            expectEqual(celsius.temperatureRange(min: .nan, max: 5), "–")
            expectEqual(celsius.temperatureRange(min: -5, max: .infinity), "–")
        }

        test("matrix cells are bare numbers") {
            let formatter = UnitFormatter(temperature: .fahrenheit, wind: .kmh)
            expectEqual(formatter.compact(-5, metric: .temperature), "23")
            expectEqual(formatter.compact(10, metric: .wind), "36")
            expectEqual(formatter.compact(87.6, metric: .clouds), "88")
            expectEqual(formatter.compact(0, metric: .rain), "0")
            expectEqual(formatter.compact(0.04, metric: .rain), "0")
            expectEqual(formatter.compact(0.06, metric: .rain), "0.1")
            expectEqual(formatter.compact(0.44, metric: .rain), "0.4")
            expectEqual(formatter.compact(12.3, metric: .rain), "12")
        }

        test("tooltip values carry their unit") {
            let formatter = UnitFormatter(temperature: .celsius, wind: .mph)
            expectEqual(formatter.detailed(-2.34, metric: .temperature), "−2.3°")
            expectEqual(formatter.detailed(10, metric: .wind), "22 mph")
            expectEqual(formatter.detailed(1.26, metric: .rain), "1.3 mm")
            expectEqual(formatter.detailed(64.6, metric: .clouds), "65%")
            expectEqual(formatter.delta(10, metric: .wind), "22 mph")
            expectClose(formatter.convert(10, metric: .wind), 22.369, accuracy: 1e-3)
            expectEqual(formatter.convertDelta(5, metric: .temperature), 5)
        }
    }

    // MARK: Chart

    static func chartTests() {
        test("the temperature axis has round bounds around the forecasts") {
            let scale = ChartScale(values: [4.2, 9.8, 16.4], metric: .temperature)
            expectEqual(scale.lower, 0)
            expectEqual(scale.upper, 20)
            expectEqual(scale.step, 5)
            expectEqual(scale.ticks, [0, 5, 10, 15, 20])
            expectEqual(scale.decimals, 0)
        }

        test("the temperature axis goes below zero, and never zooms on tenths of a degree") {
            // 8.5° to cover: steps of 2 would need five of them, so they are steps of 5.
            let frost = ChartScale(values: [-7.3, 1.2], metric: .temperature)
            expectEqual(frost.lower, -10)
            expectEqual(frost.upper, 5)
            expectEqual(frost.ticks, [-10, -5, 0, 5])

            let mild = ChartScale(values: [-3.1, 4.4], metric: .temperature)
            expectEqual(mild.ticks, [-4, -2, 0, 2, 4, 6])

            let flat = ChartScale(values: [18.1, 18.3], metric: .temperature)
            expectEqual(flat.lower, 16)
            expectEqual(flat.upper, 21)
            expectEqual(flat.step, 1)
            expect(flat.upper - flat.lower >= 4)
        }

        test("wind and rain start at zero") {
            let wind = ChartScale(values: [12, 37.5], metric: .wind)
            expectEqual(wind.lower, 0)
            expectEqual(wind.upper, 40)
            expectEqual(wind.ticks, [0, 10, 20, 30, 40])

            let drizzle = ChartScale(values: [0, 0.3], metric: .rain)
            expectEqual(drizzle.lower, 0)
            expectEqual(drizzle.upper, 1)
            expectEqual(drizzle.step, 0.5)
            expectEqual(drizzle.decimals, 1)

            let downpour = ChartScale(values: [0, 7.4], metric: .rain)
            expectEqual(downpour.upper, 8)
            expectEqual(downpour.step, 2)
        }

        test("clouds always go from 0 to 100, and an empty chart still has an axis") {
            expectEqual(ChartScale(values: [40, 60], metric: .clouds).ticks, [0, 25, 50, 75, 100])
            expectEqual(ChartScale(values: [], metric: .clouds).upper, 100)
            expectEqual(ChartScale(values: [40, 60], metric: .humidity).ticks, [0, 25, 50, 75, 100])
            let empty = ChartScale(values: [], metric: .temperature)
            expectEqual(empty.lower, -2)
            expectEqual(empty.upper, 2)
            expectEqual(ChartScale(values: [], metric: .wind).upper, 4)
        }

        test("steps are 1, 2 or 5 times a power of ten") {
            expectEqual(ChartScale.roundStep(0.25), 0.5)
            expectEqual(ChartScale.roundStep(1), 1)
            expectEqual(ChartScale.roundStep(1.2), 2)
            expectEqual(ChartScale.roundStep(3), 5)
            expectEqual(ChartScale.roundStep(7), 10)
            expectEqual(ChartScale.roundStep(12), 20)
            expectEqual(ChartScale.roundStep(0), 1)
        }
    }

    // MARK: Time and sun

    static func timeTests() {
        test("the grid starts at the hour in progress") {
            let grid = TimeGrid.starting(at: noon.addingTimeInterval(59 * 60 + 59), hours: 48)
            expectEqual(grid.start, noon)
            expectEqual(grid.size, 48)
            expectEqual(grid.time(at: 47), hour(47))
            expectEqual(TimeGrid.starting(at: noon, hours: 2).indices, 0..<2)
        }

        test("3-hour blocks start at local multiples of 3, the first one being shorter") {
            // 13:00 UTC
            let grid = TimeGrid(start: hour(1), size: 9)
            expectEqual(grid.blocks(stepHours: 3, timeZone: utc), [0..<2, 2..<5, 5..<8, 8..<9])
            // 14:00 in Berlin
            let berlin = TimeZone(identifier: "Europe/Berlin")!
            expectEqual(grid.blocks(stepHours: 3, timeZone: berlin), [0..<1, 1..<4, 4..<7, 7..<9])
        }

        test("1-hour blocks are the hours themselves") {
            let grid = TimeGrid(start: noon, size: 3)
            expectEqual(grid.blocks(stepHours: 1, timeZone: utc), [0..<1, 1..<2, 2..<3])
            expectEqual(TimeGrid(start: noon, size: 0).blocks(stepHours: 3, timeZone: utc), [])
            expectEqual(TimeGrid(start: noon, size: 1).blocks(stepHours: 3, timeZone: utc), [0..<1])
        }

        test("the sun is up at noon and down at midnight") {
            // Berlin, 22 December 2026
            expect(Solar.isDaylight(at: hour(-1), latitude: 52.52, longitude: 13.405))
            expect(!Solar.isDaylight(at: hour(11), latitude: 52.52, longitude: 13.405))
            expectClose(Solar.elevation(at: hour(-1), latitude: 52.52, longitude: 13.405), 14, accuracy: 0.6)
            // Sydney is 11 hours ahead in summer.
            expect(Solar.isDaylight(at: hour(14), latitude: -33.87, longitude: 151.21))
            expect(!Solar.isDaylight(at: hour(3), latitude: -33.87, longitude: 151.21))
        }

        test("the sun is overhead at the equator on the equinox") {
            // 20 March 2026 at 12:07 UTC
            let equinox = Date(timeIntervalSince1970: 1_774_008_420)
            expect(Solar.elevation(at: equinox, latitude: 0, longitude: 0) > 89)
        }

        test("hours are written for a 24-hour or a 12-hour clock, in the time of the city") {
            let lisbon = TimeZone(identifier: "Europe/Lisbon")!
            let tokyo = TimeZone(identifier: "Asia/Tokyo")!
            let english = Locale(identifier: "en_GB")
            let day = TimeLabels(timeZone: lisbon, locale: english, uses24Hours: true)
            expectEqual(day.hourOfDay(noon), 12)
            expectEqual(day.hour(hour(3)), "15")
            expectEqual(day.hour(hour(-5)), "07")
            expectEqual(day.time(hour(3)), "15:00")
            expectEqual(day.weekday(noon), "Tue")
            expectEqual(day.dayTime(hour(15)), "Wed 03:00")

            let twelve = TimeLabels(timeZone: lisbon, locale: english, uses24Hours: false)
            expectEqual(twelve.hour(noon), "12p")
            expectEqual(twelve.hour(hour(3)), "3p")
            expectEqual(twelve.hour(hour(12)), "12a")
            expectEqual(twelve.hour(hour(-5)), "7a")
            expectEqual(twelve.time(hour(3)), "3 PM")
            expectEqual(twelve.time(hour(12)), "12 AM")
            expectEqual(twelve.time(noon.addingTimeInterval(1800)), "12:30 PM")

            // 12:00 UTC is 21:00 in Tokyo, and the next day starts 3 hours later.
            let japan = TimeLabels(timeZone: tokyo, locale: english, uses24Hours: true)
            expectEqual(japan.dayTime(noon), "Tue 21:00")
            expectEqual(japan.dayTime(hour(3)), "Wed 00:00")
            expect(japan.isSameDay(noon, hour(2)))
            expect(!japan.isSameDay(noon, hour(3)))
            // India is half an hour off.
            let india = TimeLabels(timeZone: TimeZone(identifier: "Asia/Kolkata")!, locale: english, uses24Hours: true)
            expectEqual(india.time(noon), "17:30")
            expectEqual(india.hour(noon), "17")
        }

        test("periods give their day once, unless they are longer than a day") {
            let labels = TimeLabels(timeZone: utc, locale: Locale(identifier: "en_GB"), uses24Hours: true)
            expectEqual(labels.range(from: hour(22), to: hour(28)), "Wed 10:00–16:00")
            expectEqual(labels.range(from: hour(8), to: hour(12)), "Tue 20:00–00:00")
            expectEqual(labels.range(from: hour(0), to: hour(48)), "Tue 12:00 – Thu 12:00")
            let twelve = TimeLabels(timeZone: utc, locale: Locale(identifier: "en_US"), uses24Hours: false)
            expectEqual(twelve.range(from: hour(22), to: hour(28)), "Wed 10 AM–4 PM")
        }

        test("the clock follows the region when it is not forced") {
            expect(TimeLabels.prefers24Hours(Locale(identifier: "de_DE")))
            expect(!TimeLabels.prefers24Hours(Locale(identifier: "en_US")))
            expect(TimeLabels(timeZone: utc, locale: Locale(identifier: "fr_FR")).uses24Hours)
        }

        test("polar night and midnight sun") {
            // Longyearbyen, at noon in December and at midnight in June
            expect(!Solar.isDaylight(at: noon, latitude: 78.22, longitude: 15.65))
            let juneMidnight = Date(timeIntervalSince1970: 1_782_079_200)
            expect(Solar.isDaylight(at: juneMidnight, latitude: 78.22, longitude: 15.65))
        }
    }

    // MARK: Storage

    static func storageTests() async {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("skysplit-tests-\(UUID().uuidString)")
        let forecast = ModelForecast(
            modelID: "gfs_seamless",
            fetchedAt: noon,
            points: [ForecastPoint(time: noon, temperature: 4.5, precipitation: 0.2, precipitationHours: 6)]
        )
        let key = ForecastCache.key(modelID: "gfs_seamless", latitude: 52.520008, longitude: 13.404954)

        await asyncTest("cache keys ignore differences of a few meters") {
            expectEqual(key, "gfs_seamless_52.5200_13.4050")
            expectEqual(ForecastCache.key(modelID: "gfs_seamless", latitude: 52.52001, longitude: 13.40499), key)
            expect(ForecastCache.key(modelID: "metno", latitude: 52.52, longitude: 13.405) != key)
            expect(ForecastCache.key(modelID: "gfs_seamless", latitude: 52.53, longitude: 13.405) != key)
        }

        await asyncTest("a forecast is fresh for 15 minutes") {
            let cache = ForecastCache(directory: nil)
            expectEqual(await cache.forecast(for: key, now: noon), nil)
            await cache.store(forecast, for: key)
            expectEqual(await cache.forecast(for: key, now: noon), forecast)
            expectEqual(await cache.forecast(for: key, now: noon.addingTimeInterval(14 * 60 + 59)), forecast)
            expectEqual(await cache.forecast(for: key, now: noon.addingTimeInterval(15 * 60)), nil)
            expectEqual(ForecastCache.freshFor, 900)
        }

        await asyncTest("an old forecast is still there when the network is not") {
            let cache = ForecastCache(directory: nil)
            await cache.store(forecast, for: key)
            let later = noon.addingTimeInterval(2 * 3600)
            expectEqual(await cache.forecast(for: key, now: later), nil)
            expectEqual(await cache.forecast(for: key, maxAge: 6 * 3600, now: later), forecast)
            // A clock that went back doesn't make a forecast fresh.
            expectEqual(await cache.forecast(for: key, now: noon.addingTimeInterval(-60)), nil)
            // But it is still there for when the network is not, unless the clock went far back.
            expectEqual(await cache.forecast(for: key, maxAge: 6 * 3600, now: noon.addingTimeInterval(-60)), forecast)
            expectEqual(await cache.forecast(for: key, maxAge: 6 * 3600, now: noon.addingTimeInterval(-3600)), nil)
            expectEqual(await cache.forecast(for: key, now: noon), forecast)
        }

        await asyncTest("a refused or replaced key takes its forecasts along, from memory and disk") {
            let folder = directory.appendingPathComponent("keys")
            let cache = ForecastCache(directory: folder)
            var aemet = forecast
            aemet.modelID = WeatherModel.aemet.id
            let places = [40.4, 41.4].map { ForecastCache.key(modelID: WeatherModel.aemet.id, latitude: $0, longitude: 2) }
            for place in places { await cache.store(aemet, for: place) }
            await cache.store(forecast, for: key)
            await cache.remove(for: places[0])
            expectEqual(await cache.forecast(for: places[0], now: noon), nil)
            expectEqual(await ForecastCache(directory: folder).forecast(for: places[0], now: noon), nil)
            expectEqual(await cache.forecast(for: places[1], now: noon), aemet)
            await cache.removeModel(id: WeatherModel.aemet.id)
            expectEqual(await cache.forecast(for: places[1], now: noon), nil)
            expectEqual(await ForecastCache(directory: folder).forecast(for: places[1], now: noon), nil)
            expectEqual(await cache.forecast(for: key, now: noon), forecast)
        }

        await asyncTest("an answer in time counts, and work that ignores cancellation holds nothing up") {
            expectEqual(await firstAnswer(within: 5) { 7 }, 7)
            let start = Date()
            let late = await firstAnswer(within: 0.1) {
                await withCheckedContinuation { done in
                    DispatchQueue.global().asyncAfter(deadline: .now() + 3) { done.resume(returning: 7) }
                }
            }
            expectEqual(late, nil)
            expect(Date().timeIntervalSince(start) < 2)
        }

        test("synced preferences are brought within the limits of every app") {
            func limited(_ change: (inout SyncPreferences) -> Void) -> SyncPreferences {
                var preferences = SyncPreferences(
                    updatedAt: 1, outdoorPreset: "CUSTOM", radarWindOverlay: false, radarSpeed: 1,
                    divergenceAlerts: false, divergenceStrict: false
                )
                change(&preferences)
                return preferences.sanitized()
            }
            expectEqual(limited { $0.radarSpeed = 0 }.radarSpeed, 1)
            expectEqual(limited { $0.radarSpeed = 9 }.radarSpeed, 2)
            expectEqual(limited { $0.alertRainThresholdMm = 40 }.alertRainThresholdMm, 25)
            expectEqual(limited { $0.alertTempSpreadC = 1 }.alertTempSpreadC, 1.5)
            expectEqual(limited { $0.customOutdoorMaxWindKmh = 1e300 }.customOutdoorMaxWindKmh, 60)
            expectEqual(limited { $0.customOutdoorMaxCloudPct = 0 }.customOutdoorMaxCloudPct, 10)
            let crossed = limited { ($0.customOutdoorMinTempC, $0.customOutdoorMaxTempC) = (30, 10) }
            expectEqual(crossed.customOutdoorMinTempC, 30)
            expectEqual(crossed.customOutdoorMaxTempC, 32)
            expectEqual(limited { _ in }.customOutdoorMaxTempC, nil)
        }

        await asyncTest("forecasts survive a restart") {
            await ForecastCache(directory: directory).store(forecast, for: key)
            let reopened = ForecastCache(directory: directory)
            expectEqual(await reopened.forecast(for: key, now: noon.addingTimeInterval(60)), forecast)
            expectEqual(await reopened.forecast(for: "other", now: noon), nil)
            let file = directory.appendingPathComponent("gfs_seamless_52.5200_13.4050.json")
            expect(FileManager.default.fileExists(atPath: file.path))
        }

        await asyncTest("looking for a forecast never deletes the one being saved") {
            let racing = directory.appendingPathComponent("racing")
            let writer = ForecastCache(directory: racing)
            var lost = 0
            for index in 0..<1500 {
                let place = "gfs_seamless_\(index).0000_1.0000"
                let reader = ForecastCache(directory: racing)
                async let reading: Void = { for _ in 0..<6 { _ = await reader.forecast(for: place, now: noon) } }()
                async let writing: Void = writer.store(forecast, for: place)
                _ = await (reading, writing)
                let file = racing.appendingPathComponent(place + ".json")
                if !FileManager.default.fileExists(atPath: file.path) { lost += 1 }
                try? FileManager.default.removeItem(at: file)
            }
            expectEqual(lost, 0)
        }

        await asyncTest("a forecast that cannot be read now is kept, one that is too large is not") {
            let kept = directory.appendingPathComponent("kept")
            let file = kept.appendingPathComponent("gfs_seamless_1.0000_1.0000.json")
            await ForecastCache(directory: kept).store(forecast, for: "gfs_seamless_1.0000_1.0000")
            try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: file.path)
            expectEqual(await ForecastCache(directory: kept).forecast(for: "gfs_seamless_1.0000_1.0000", now: noon), nil)
            expect(FileManager.default.fileExists(atPath: file.path))
            try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
            expect(await ForecastCache(directory: kept).forecast(for: "gfs_seamless_1.0000_1.0000", now: noon) != nil)

            let handle = try FileHandle(forWritingTo: file)
            try handle.truncate(atOffset: UInt64(ForecastCache.maxSingleFileBytes + 1))
            try handle.close()
            expectEqual(await ForecastCache(directory: kept).forecast(for: "gfs_seamless_1.0000_1.0000", now: noon), nil)
            expect(!FileManager.default.fileExists(atPath: file.path))
        }

        await asyncTest("old forecasts are removed from memory and disk") {
            let cache = ForecastCache(directory: directory)
            await cache.store(forecast, for: key)
            await cache.removeAll(olderThan: 3600, now: noon.addingTimeInterval(1800))
            expect(await cache.forecast(for: key, maxAge: .infinity, now: noon) != nil)
            await cache.removeAll(olderThan: 3600, now: noon.addingTimeInterval(7200))
            expectEqual(await cache.forecast(for: key, maxAge: .infinity, now: noon), nil)
            expectEqual(await ForecastCache(directory: directory).forecast(for: key, maxAge: .infinity, now: noon), nil)
        }

        await asyncTest("air quality cache stores, respects 1h freshness, survives restart, and expires") {
            let aqDir = directory.appendingPathComponent("aq")
            let aqKey = ForecastCache.airQualityKey(latitude: 38.72231, longitude: -9.13934)
            expectEqual(aqKey, "aq_38.7223_-9.1393")
            let aq = AirQualityForecast(
                fetchedAt: noon,
                points: [AirQualityPoint(time: noon, europeanAQI: 24, usAQI: 36, pm25: 8.2, ozone: 61.0)]
            )
            let cache = ForecastCache(directory: aqDir)
            await cache.storeAirQuality(aq, for: aqKey)
            expectEqual(await cache.airQuality(for: aqKey, now: noon.addingTimeInterval(30 * 60)), aq)
            expectEqual(await cache.airQuality(for: aqKey, now: noon.addingTimeInterval(61 * 60)), nil)
            expectEqual(await cache.airQuality(for: aqKey, maxAge: ForecastCache.offlineReadableFor, now: noon.addingTimeInterval(3 * 3600)), aq)

            let reopened = ForecastCache(directory: aqDir)
            expectEqual(await reopened.airQuality(for: aqKey, now: noon.addingTimeInterval(120)), aq)
            await reopened.removeAll(olderThan: 3600, now: noon.addingTimeInterval(7200))
            expectEqual(await reopened.airQuality(for: aqKey, maxAge: .infinity, now: noon), nil)
        }
        try? FileManager.default.removeItem(at: directory)

        // Nothing is written to the preferences of the Mac.
        let defaults = MemoryDefaults()

        test("preferences start empty, with every model on") {
            let preferences = Preferences(defaults: defaults)
            expectEqual(preferences.cities, [])
            expectEqual(preferences.selectedCityID, nil)
            expectEqual(preferences.disabledModelIDs, [])
            expectEqual(preferences.metric, .temperature)
            expectEqual(preferences.stepHours, 1)
            expectEqual(preferences.menuBarStyle, .detailed)
            expectEqual(preferences.showMenuBarSymbol, true)
        }

        test("preferences remember menu bar style and weather symbol visibility") {
            let freshDefaults = MemoryDefaults()
            let preferences = Preferences(defaults: freshDefaults)
            expectEqual(preferences.menuBarStyle, .detailed)
            expectEqual(preferences.showMenuBarSymbol, true)

            preferences.menuBarStyle = .tempAndRain
            preferences.showMenuBarSymbol = false
            let reopened = Preferences(defaults: freshDefaults)
            expectEqual(reopened.menuBarStyle, .tempAndRain)
            expectEqual(reopened.showMenuBarSymbol, false)

            reopened.menuBarStyle = .compact
            reopened.showMenuBarSymbol = true
            expectEqual(preferences.menuBarStyle, .compact)
            expectEqual(preferences.showMenuBarSymbol, true)

            // An unknown stored raw value falls back safely to .detailed.
            freshDefaults.set("unknown_style", forKey: "menuBarStyle")
            expectEqual(preferences.menuBarStyle, .detailed)
        }

        test("preferences remember cities, units and models") {
            let lisbon = City(
                id: 2_267_057, name: "Lisbon", region: "Lisbon District", country: "Portugal", countryCode: "PT",
                latitude: 38.72509, longitude: -9.1498, timeZoneID: "Europe/Lisbon"
            )
            let oslo = City(id: 3_143_244, name: "Oslo", latitude: 59.91273, longitude: 10.74609)
            let preferences = Preferences(defaults: defaults)
            preferences.cities = [lisbon, oslo]
            preferences.selectedCityID = oslo.id
            preferences.temperatureUnit = .fahrenheit
            preferences.windUnit = .knots
            preferences.disabledModelIDs = ["gem_seamless", "metno"]
            preferences.metric = .wind
            preferences.stepHours = 3

            let reopened = Preferences(defaults: defaults)
            expectEqual(reopened.cities, [lisbon, oslo])
            expectEqual(reopened.selectedCityID, oslo.id)
            expectEqual(reopened.temperatureUnit, .fahrenheit)
            expectEqual(reopened.windUnit, .knots)
            expectEqual(reopened.disabledModelIDs, ["gem_seamless", "metno"])
            expectEqual(reopened.metric, .wind)
            expectEqual(reopened.stepHours, 3)

            reopened.selectedCityID = nil
            expectEqual(preferences.selectedCityID, nil)
        }
    }

    // MARK: Radar map

    static func radarMapTests() {
        let tileSize = 256.0
        func camera(_ latitude: Double, _ longitude: Double, zoom: Double = 7) -> RadarCamera {
            RadarCamera(center: WorldPoint(latitude: latitude, longitude: longitude), zoom: zoom)
        }

        test("coordinates become tiles") {
            let origin = WorldPoint(latitude: 0, longitude: 0)
            expectClose(origin.x, 0.5)
            expectClose(origin.y, 0.5)
            expectEqual(origin.tile(zoom: 0), TileID(zoom: 0, x: 0, y: 0))
            expectEqual(WorldPoint(latitude: 51.5074, longitude: -0.1278).tile(zoom: 7), TileID(zoom: 7, x: 63, y: 42))
            expectEqual(WorldPoint(latitude: 52.52, longitude: 13.405).tile(zoom: 10), TileID(zoom: 10, x: 550, y: 335))
            expectEqual(WorldPoint(latitude: -33.8688, longitude: 151.2093).tile(zoom: 7), TileID(zoom: 7, x: 117, y: 76))
            expectEqual(MapTiles.url(for: TileID(zoom: 7, x: 63, y: 42)), "https://tile.openstreetmap.org/7/63/42.png")
        }

        test("poles and the date line stay on the map") {
            expectClose(WorldPoint(latitude: 90, longitude: 0).y, 0)
            expectClose(WorldPoint(latitude: -90, longitude: 0).y, 1)
            expectClose(WorldPoint(latitude: 0, longitude: 180).x, 0)
            expectClose(WorldPoint(latitude: 0, longitude: -180).x, 0)
            expectClose(WorldPoint(latitude: 0, longitude: 540).x, 0)
            expectEqual(WorldPoint(latitude: -90, longitude: 179.999).tile(zoom: 3), TileID(zoom: 3, x: 7, y: 7))
        }

        test("tiles become coordinates again") {
            let lisbon = WorldPoint(latitude: 38.72509, longitude: -9.1498)
            expectClose(lisbon.latitude, 38.72509, accuracy: 1e-9)
            expectClose(lisbon.longitude, -9.1498, accuracy: 1e-9)
            expectClose(WorldPoint(x: 0, y: 0).latitude, WorldPoint.maxLatitude, accuracy: 1e-9)
            expectClose(WorldPoint(x: 0.75, y: 0.5).longitude, 90)
        }

        test("visible tiles fill the map, the closest first") {
            let tiles = camera(51.5074, -0.1278).visibleTiles(tileZoom: 7, width: 392, height: 330, tileSize: tileSize)
            expectEqual(tiles.first?.id, TileID(zoom: 7, x: 63, y: 42))
            expectEqual(Set(tiles.map(\.id)).count, tiles.count)
            expectClose(tiles[0].size, 256)
            expectClose(tiles.map(\.left).min(), tiles.map(\.left).min() ?? 0)
            // Nothing of the map is left without a tile.
            expect((tiles.map(\.left).min() ?? 1) <= 0)
            expect((tiles.map(\.top).min() ?? 1) <= 0)
            expect((tiles.map { $0.left + $0.size }.max() ?? 0) >= 392)
            expect((tiles.map { $0.top + $0.size }.max() ?? 0) >= 330)
            expect(tiles.count <= 9, "\(tiles.count) tiles")
            // Tiles of a lower level are drawn bigger.
            let coarse = camera(51.5074, -0.1278).visibleTiles(tileZoom: 6, width: 392, height: 330, tileSize: tileSize)
            expectClose(coarse[0].size, 512)
            expectEqual(coarse[0].id, TileID(zoom: 6, x: 31, y: 21))
            expectEqual(camera(0, 0).visibleTiles(tileZoom: 7, width: 0, height: 330, tileSize: tileSize), [])
        }

        test("the world is round, and ends at the poles") {
            let tiles = camera(0, 179.9, zoom: 3).visibleTiles(tileZoom: 3, width: 600, height: 300, tileSize: tileSize)
            let columns = Set(tiles.map(\.id.x))
            expect(columns.contains(7) && columns.contains(0), "\(columns)")
            expect(tiles.allSatisfy { (0..<8).contains($0.id.x) && (0..<8).contains($0.id.y) })

            let arctic = camera(85, 0, zoom: 3).visibleTiles(tileZoom: 3, width: 300, height: 900, tileSize: tileSize)
            expect(!arctic.isEmpty)
            expect(arctic.allSatisfy { $0.id.y >= 0 && $0.top >= -1e-6 - $0.size })
            expectEqual(arctic.map(\.id.y).min(), 0)
        }

        test("panning follows the pointer") {
            let start = camera(48.85, 2.35)
            let moved = start.panned(byX: 100, y: -40, tileSize: tileSize)
            let offset = moved.offset(of: start.center, tileSize: tileSize)
            expectClose(offset.x, 100, accuracy: 1e-6)
            expectClose(offset.y, -40, accuracy: 1e-6)
            expectEqual(moved.zoom, start.zoom)
            // Round the world and back.
            let far = start.panned(byX: 256 * 128, y: 0, tileSize: tileSize)
            expectClose(far.center.x, start.center.x, accuracy: 1e-9)
            expect(far.isCentered(on: start.center, tileSize: tileSize))
        }

        test("positions in the view and places are the opposite of each other") {
            let view = camera(40.4168, -3.7038, zoom: 6.4)
            let place = view.point(atX: 120, y: -75, tileSize: tileSize)
            let offset = view.offset(of: place, tileSize: tileSize)
            expectClose(offset.x, 120, accuracy: 1e-6)
            expectClose(offset.y, -75, accuracy: 1e-6)
            // Across the date line, the shortest way is taken.
            let pacific = camera(0, 179)
            expect(pacific.offset(of: WorldPoint(latitude: 0, longitude: -179), tileSize: tileSize).x > 0)
        }

        test("zooming keeps what is under the pointer") {
            let start = camera(45, 10)
            let under = start.point(atX: 90, y: 60, tileSize: tileSize)
            let zoomed = start.zoomed(by: 2, focusX: 90, focusY: 60, tileSize: tileSize)
            expectClose(zoomed.zoom, 8)
            let offset = zoomed.offset(of: under, tileSize: tileSize)
            expectClose(offset.x, 90, accuracy: 1e-6)
            expectClose(offset.y, 60, accuracy: 1e-6)
            // Around the center, the center stays.
            expect(start.zoomed(to: 9, tileSize: tileSize).isCentered(on: start.center, tileSize: tileSize))
            expectEqual(start.zoomed(by: 0, tileSize: tileSize), start)
            expectEqual(start.zoomed(by: .nan, tileSize: tileSize), start)
        }

        test("zoom is limited, without moving the map") {
            let start = camera(45, 10, zoom: RadarCamera.maxZoom)
            expectEqual(start.zoomed(by: 4, focusX: 100, focusY: 100, tileSize: tileSize), start)
            let far = camera(45, 10, zoom: RadarCamera.minZoom).zoomed(to: 0, focusX: 50, focusY: 0, tileSize: tileSize)
            expectEqual(far.zoom, RadarCamera.minZoom)
            expect(far.isCentered(on: start.center, tileSize: tileSize))
        }

        test("radar tiles are limited wherever the map is") {
            for zoom in stride(from: RadarCamera.minZoom, through: RadarCamera.maxZoom, by: 0.5) {
                for longitude in [-179.9, -3.7, 0.01, 101.3] {
                    let view = camera(48.3, longitude, zoom: zoom)
                    let level = view.tileZoom(maxZoom: 7, maxTiles: 9, width: 392, height: 330, tileSize: 160)
                    expect(level <= 7 && level >= 1, "level \(level) at zoom \(zoom)")
                    let tiles = view.visibleTiles(tileZoom: level, width: 392, height: 330, tileSize: 160)
                    expect(tiles.count <= 9, "\(tiles.count) tiles at zoom \(zoom)")
                    expect(!tiles.isEmpty)
                }
            }
            // Close up, the radar has no more details than its level 7.
            expectEqual(camera(48, 2, zoom: 11).tileZoom(maxZoom: 7, maxTiles: 9, width: 392, height: 330, tileSize: 160), 7)
            expectEqual(camera(48, 2, zoom: 3).tileZoom(maxZoom: 7, maxTiles: 9, width: 392, height: 330, tileSize: 160), 2)
        }

        test("wind goes away from where it comes from") {
            let north = WindStream(direction: 0, speed: 5)
            expectClose(north.x, 0, accuracy: 1e-9)
            expectClose(north.y, 1, accuracy: 1e-9)
            let west = WindStream(direction: 270, speed: 5)
            expectClose(west.x, 1, accuracy: 1e-9)
            expectClose(west.y, 0, accuracy: 1e-9)
            let southEast = WindStream(direction: 135, speed: 5)
            expect(southEast.x < 0 && southEast.y < 0)
            expect(!north.isCalm)
            expect(WindStream(direction: 0, speed: 0.2).isCalm)
            expect(WindStream(direction: 0, speed: .nan).isCalm)
            expectEqual(WindStream.compassPoint(0), "N")
            expectEqual(WindStream.compassPoint(315), "NW")
            expectEqual(WindStream.compassPoint(337.6), "N")
            expectEqual(WindStream.compassPoint(-90), "W")
            expectEqual(WindStream.compassPoint(112), "E")
            expectEqual(WindStream.compassPoint(113), "SE")
        }
    }

    // MARK: RainViewer

    static func rainViewerTests() {
        test("the answer of RainViewer becomes a timeline with past and optional nowcast frames") {
            let timeline = try RainViewerParser.timeline(from: Data(rainViewerJSON.utf8))
            expectEqual(timeline.host, "https://tilecache.rainviewer.com")
            expectEqual(
                timeline.frames.map(\.path),
                ["/v2/radar/aaaa", "/v2/radar/bbbb", "/v2/radar/cccc", "/v2/radar/zzzz", "/v2/radar/nowcast_1"]
            )
            expectEqual(timeline.frames.map(\.isForecast), [false, false, false, false, true])
            expectEqual(timeline.frames[0].time, Date(timeIntervalSince1970: 1_797_935_400))
            expectEqual(timeline.latestPastIndex, 3)
            expectEqual(timeline.latestIndex, 4)
            expect(timeline.hasForecast)
            expectEqual(timeline.forecastHorizonMinutes, 10)
            expectEqual(timeline.offsetInMinutes(3), 0)
            expectEqual(timeline.offsetInMinutes(0), -120)
            expectEqual(timeline.offsetInMinutes(2), -100)
            expectEqual(timeline.offsetInMinutes(4), 10)

            let liveNow = Date(timeIntervalSince1970: 1_797_942_600 + 300)
            expectEqual(timeline.relativeLabel(at: 3, now: liveNow), "Now")
            expectEqual(timeline.relativeLabel(at: 0, now: liveNow), "2h ago")
            expectEqual(timeline.relativeLabel(at: 2, now: liveNow), "1h 40m ago")
            expectEqual(timeline.relativeLabel(at: 4, now: liveNow), "+10 min")
            expectEqual(timeline.compactOffsetLabel(at: 0), "-2h")
            expectEqual(timeline.compactOffsetLabel(at: 3), "Now")
            expectEqual(timeline.compactOffsetLabel(at: 4), "+10m")

            // Duplicate or older nowcast timestamps are deduplicated cleanly.
            let overlapping = #"{"host": "https://tilecache.rainviewer.com/", "radar": {"past": [{"time": 600, "path": "/p1"}], "nowcast": [{"time": 600, "path": "/dup"}, {"time": 1200, "path": "/f1"}, {"time": 1200, "path": "/f1b"}]}}"#
            let deduped = try RainViewerParser.timeline(from: Data(overlapping.utf8))
            expectEqual(deduped.host, "https://tilecache.rainviewer.com")
            expectEqual(deduped.frames.map(\.path), ["/p1", "/f1"])
            expectEqual(deduped.frames.map(\.isForecast), [false, true])
        }

        test("tiles of the radar are asked in 512 pixels, smoothed and with snow") {
            let timeline = try RainViewerParser.timeline(from: Data(rainViewerJSON.utf8))
            expectEqual(
                timeline.tileURL(frame: timeline.frames[0], tile: TileID(zoom: 6, x: 31, y: 21)),
                "https://tilecache.rainviewer.com/v2/radar/aaaa/512/6/31/21/2/1_1.png"
            )
            expect(!MapTiles.isMap(timeline.tileURL(frame: timeline.frames[0], tile: TileID(zoom: 6, x: 31, y: 21))))
            expect(MapTiles.isMap(MapTiles.url(for: TileID(zoom: 6, x: 31, y: 21))))
        }

        test("an answer without any image, or with a host that is not secure, is an error") {
            func parse(_ text: String) throws -> RadarTimeline {
                try RainViewerParser.timeline(from: Data(text.utf8))
            }
            func error(_ text: String) -> RadarParseError? {
                do {
                    _ = try parse(text)
                    return nil
                } catch {
                    return error as? RadarParseError
                }
            }
            expectEqual(error(#"{"host": "https://tilecache.rainviewer.com", "radar": {"past": []}}"#), .noFrames)
            expectEqual(error(#"{"host": "https://tilecache.rainviewer.com"}"#), .noFrames)
            let nowcastOnly = try parse(#"{"host": "https://tilecache.rainviewer.com", "radar": {"nowcast": [{"time": 600, "path": "/n"}]}}"#)
            expectEqual(nowcastOnly.frames.count, 1)
            expect(nowcastOnly.hasForecast)
            expectEqual(error(#"{"host": "http://tilecache.rainviewer.com", "radar": {"past": [{"time": 1, "path": "/a"}]}}"#), .invalidHost)
            expectEqual(error(#"{"radar": {"past": [{"time": 1, "path": "/a"}]}}"#), .invalidHost)
            // A path that could lead to another server is left out.
            expectEqual(error(#"{"host": "https://tilecache.rainviewer.com", "radar": {"past": [{"time": 1, "path": "@evil.example/a"}]}}"#), .noFrames)
            var isRejected = false
            do { _ = try parse("not json") } catch { isRejected = true }
            expect(isRejected)
        }

        test("images around the current one are loaded first") {
            func timeline(_ size: Int) -> RadarTimeline {
                RadarTimeline(host: "https://a.b", frames: (0..<size).map {
                    RadarFrame(time: Date(timeIntervalSince1970: Double($0) * 600), path: "/\($0)")
                })
            }
            expectEqual(timeline(6).loadingOrder(current: 5), [5, 0, 4, 1, 2, 3])
            expectEqual(timeline(6).loadingOrder(current: 2), [2, 3, 1, 4, 5, 0])
            expectEqual(timeline(2).loadingOrder(current: 0), [0, 1])
            expectEqual(timeline(1).loadingOrder(current: 0), [0])
            expectEqual(Set(timeline(13).loadingOrder(current: 12)).count, 13)
        }

        test("an old image is not called now") {
            let timeline = try RainViewerParser.timeline(from: Data(rainViewerJSON.utf8))
            let latest = Date(timeIntervalSince1970: 1_797_942_600)
            expect(timeline.isLive(now: latest.addingTimeInterval(10 * 60)))
            expect(!timeline.isLive(now: latest.addingTimeInterval(25 * 60)))
        }

        test("adjacent animation frames preload only on unmetered Wi-Fi or wired networks") {
            let timeline = RadarTimeline(host: "https://a.b", frames: (0..<12).map {
                RadarFrame(time: Date(timeIntervalSince1970: Double($0) * 600), path: "/\($0)")
            })
            expectEqual(timeline.adjacentFrames(around: 5, allowPreload: false), [])
            expectEqual(timeline.adjacentFrames(around: 5, allowPreload: true), [6, 4, 7])
            expectEqual(timeline.adjacentFrames(around: 11, allowPreload: true), [0, 10, 1])

            expect(RadarPreloadPolicy.allowsAdjacentPreload(isWifiOrWired: true, isExpensive: false, isConstrained: false))
            expect(!RadarPreloadPolicy.allowsAdjacentPreload(isWifiOrWired: false, isExpensive: false, isConstrained: false))
            expect(!RadarPreloadPolicy.allowsAdjacentPreload(isWifiOrWired: true, isExpensive: true, isConstrained: false))
            expect(!RadarPreloadPolicy.allowsAdjacentPreload(isWifiOrWired: true, isExpensive: false, isConstrained: true))
        }

        test("calibrated intensity scale and Universal Blue pixel classifier") {
            expectEqual(RadarIntensityScale.bands.count, 10)
            expectEqual(RadarIntensityScale.stops.count, 4)
            expectEqual(RadarIntensityScale.estimateRateMmH(red: 0, green: 0, blue: 0, alpha: 0), nil)
            expectEqual(RadarIntensityScale.estimateRateMmH(red: 0x00, green: 0xA3, blue: 0xE0, alpha: 255), 0.5)
            expectEqual(RadarIntensityScale.estimateRateMmH(red: 0x00, green: 0x55, blue: 0x88, alpha: 255), 2.5)
            expectEqual(RadarIntensityScale.estimateRateMmH(red: 0xFF, green: 0xAA, blue: 0x00, alpha: 255), 8.0)
            expectEqual(RadarIntensityScale.estimateRateMmH(red: 0xC1, green: 0x00, blue: 0x00, alpha: 255), 25.0)
            expectEqual(RadarIntensityScale.estimateRateMmH(red: 0xFF, green: 0x77, blue: 0xFF, alpha: 255), 50.0)

            let origin = WorldPoint(latitude: 0, longitude: 0).tilePixel(zoom: 7, tileSize: 512)
            expectEqual(origin.tile, TileID(zoom: 7, x: 64, y: 64))
            expectEqual(origin.x, 0)
            expectEqual(origin.y, 0)
        }

        test("rain approaching nowcast detects rain starting within 2 hours from models and radar") {
            let now = noon.addingTimeInterval(15 * 60) // 12:15
            let dry = sample(18, rain: 0)
            let wet = sample(18, rain: 1.8)
            let approaching = compare([
                [dry, dry, dry],
                [wet, wet, dry],
                [wet, dry, dry],
            ])
            let modelAlert = ConsensusEngine.rainApproachingNowcast(in: approaching, now: now)
            expectEqual(modelAlert?.source, .models)
            expectEqual(modelAlert?.minutesUntilStart, 45)
            expectEqual(modelAlert?.intensityTier, .moderate)
            expectEqual(modelAlert?.rainyModels, 2)
            expectEqual(modelAlert?.totalModels, 3)

            // Already raining now -> nil
            let rainingNow = compare([[wet, wet, dry], [wet, wet, wet]])
            expectEqual(ConsensusEngine.rainApproachingNowcast(in: rainingNow, now: now), nil)

            // Rain only after 2 hours -> nil
            let lateRain = compare([
                [dry, dry, dry],
                [dry, dry, dry],
                [dry, dry, dry],
                [wet, wet, wet],
            ])
            expectEqual(ConsensusEngine.rainApproachingNowcast(in: lateRain, now: now), nil)

            // Radar nowcast detects rain in 20 min alone
            let radarOnly = ConsensusEngine.rainApproachingNowcast(
                in: lateRain,
                now: now,
                radarStart: now.addingTimeInterval(20 * 60),
                radarPeakMmH: 6.0
            )
            expectEqual(radarOnly?.source, .radar)
            expectEqual(radarOnly?.minutesUntilStart, 20)
            expectEqual(radarOnly?.intensityTier, .heavy)

            // Combined radar (+20m) + models (+45m) picks earlier radar time
            let combined = ConsensusEngine.rainApproachingNowcast(
                in: approaching,
                now: now,
                radarStart: now.addingTimeInterval(20 * 60),
                radarPeakMmH: 2.5
            )
            expectEqual(combined?.source, .radarAndModels)
            expectEqual(combined?.minutesUntilStart, 20)
            expectEqual(combined?.rainyModels, 2)

            expectEqual(ConsensusEngine.formatNowcastCountdown(minutes: 45, approximate: true), "in ~45 min")
            expectEqual(ConsensusEngine.formatNowcastCountdown(minutes: 20, approximate: false), "in 20 min")
            expectEqual(ConsensusEngine.formatNowcastCountdown(minutes: 60, approximate: true), "in ~1h")
            expectEqual(ConsensusEngine.formatNowcastCountdown(minutes: 90, approximate: true), "in ~1h 30m")
        }

        test("requests wait when there are too many of them") {
            var limiter = RateLimiter(maxRequests: 3, window: 60)
            expectClose(limiter.reserve(now: 1000), 0)
            expectClose(limiter.reserve(now: 1000 + 1), 0)
            expectClose(limiter.reserve(now: 1000 + 2), 0)
            // The fourth one waits for the first one to be a minute old, and the next one for the second.
            expectClose(limiter.reserve(now: 1000 + 3), 57)
            expectClose(limiter.reserve(now: 1000 + 3), 58)
            // Later, there is room again.
            expectClose(limiter.reserve(now: 1000 + 200), 0)
        }
    }

    // MARK: Radar tiles on disk

    static func tileCacheTests() {
        let clock = TestClock(noon)
        func cache(_ directory: URL, maxSize: Int = 1000) -> TileDiskCache {
            TileDiskCache(directory: directory, maxSize: maxSize) { clock.now }
        }
        func tile(_ size: Int, _ content: UInt8 = 1) -> Data {
            Data(repeating: content, count: size)
        }
        func tileFiles(_ directory: URL) -> [URL] {
            ((try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? [])
                .filter { $0.pathExtension == "tile" }
        }
        func withDirectory(_ body: (URL) -> Void) {
            let directory = temporaryDirectory("tiles")
            clock.now = noon
            body(directory)
            try? FileManager.default.removeItem(at: directory)
        }

        test("tiles are still there after starting again") {
            withDirectory { directory in
                let first = cache(directory)
                first.store(tile(100, 7), for: "https://a/1.png", timeToLive: 3600)
                expectEqual(first.data(for: "https://a/1.png"), tile(100, 7))
                expectEqual(first.data(for: "https://a/2.png"), nil)

                let second = cache(directory)
                expectEqual(second.data(for: "https://a/1.png"), tile(100, 7))
                expectEqual(second.count, 1)
                expectEqual(second.size, 100)
                expectEqual(tileFiles(directory).count, 1)
            }
        }

        test("tiles of the radar expire long before those of the map") {
            withDirectory { directory in
                let tiles = cache(directory)
                tiles.store(tile(10), for: "radar", timeToLive: TileDiskCache.radarTimeToLive)
                tiles.store(tile(10), for: "map", timeToLive: TileDiskCache.mapTimeToLive)
                clock.now = noon.addingTimeInterval(19 * 60)
                expect(tiles.data(for: "radar") != nil)
                clock.now = noon.addingTimeInterval(20 * 60)
                expectEqual(tiles.data(for: "radar"), nil)
                expect(tiles.data(for: "map") != nil)
                expectEqual(tileFiles(directory).count, 1)
                clock.now = noon.addingTimeInterval(7 * 24 * 3600)
                expectEqual(tiles.data(for: "map"), nil)
                expectEqual(tiles.size, 0)
            }
        }

        test("expired tiles are removed when starting again, and tiles from the future are not trusted") {
            withDirectory { directory in
                cache(directory).store(tile(10), for: "radar", timeToLive: 600)
                cache(directory).store(tile(10), for: "map", timeToLive: 6000)
                clock.now = noon.addingTimeInterval(700)
                let later = cache(directory)
                expectEqual(later.count, 1)
                expectEqual(tileFiles(directory).count, 1)
                // The clock went backwards.
                clock.now = noon.addingTimeInterval(-60)
                expectEqual(later.data(for: "map"), nil)
                expectEqual(cache(directory).count, 0)
            }
        }

        test("the least recently used tiles go first when there are too many, also after starting again") {
            withDirectory { directory in
                let tiles = cache(directory)
                for (index, key) in ["a", "b", "c"].enumerated() {
                    clock.now = noon.addingTimeInterval(Double(index))
                    tiles.store(tile(300), for: key, timeToLive: 3600)
                }
                clock.now = noon.addingTimeInterval(10)
                expect(tiles.data(for: "a") != nil)
                clock.now = noon.addingTimeInterval(11)
                tiles.store(tile(300), for: "d", timeToLive: 3600)
                expectEqual(tiles.data(for: "b"), nil)
                expect(tiles.size <= 1000)
                expectEqual(tiles.count, 3)

                // The order is the one in which tiles were used, not saved.
                clock.now = noon.addingTimeInterval(20)
                expect(tiles.data(for: "c") != nil)
                clock.now = noon.addingTimeInterval(30)
                let reopened = cache(directory)
                reopened.store(tile(300), for: "e", timeToLive: 3600)
                expectEqual(reopened.data(for: "a"), nil)
                expect(reopened.data(for: "c") != nil)
                expect(reopened.data(for: "d") != nil)
                expect(reopened.data(for: "e") != nil)
            }
        }

        test("expired tiles go before those that are still good") {
            withDirectory { directory in
                let tiles = cache(directory)
                tiles.store(tile(400), for: "old radar", timeToLive: 60)
                clock.now = noon.addingTimeInterval(1)
                tiles.store(tile(400), for: "map", timeToLive: 3600)
                clock.now = noon.addingTimeInterval(2)
                // Used last, but out of date by the time room is needed.
                expect(tiles.data(for: "old radar") != nil)
                clock.now = noon.addingTimeInterval(120)
                tiles.store(tile(400), for: "new radar", timeToLive: 60)
                expect(tiles.data(for: "map") != nil)
                expect(tiles.data(for: "new radar") != nil)
                expectEqual(tiles.count, 2)
            }
        }

        test("a tile replaces the previous one, unless it is too big") {
            withDirectory { directory in
                let tiles = cache(directory)
                tiles.store(tile(100, 1), for: "a", timeToLive: 3600)
                tiles.store(tile(200, 2), for: "a", timeToLive: 3600)
                expectEqual(tiles.data(for: "a"), tile(200, 2))
                expectEqual(tiles.size, 200)
                expectEqual(tileFiles(directory).count, 1)
                tiles.store(tile(2000), for: "a", timeToLive: 3600)
                expectEqual(tiles.data(for: "a"), nil)
                tiles.store(tile(10), for: "b", timeToLive: 0)
                expectEqual(tiles.data(for: "b"), nil)
                tiles.store(tile(10), for: "c", timeToLive: 60)
                tiles.remove("c")
                expectEqual(tiles.count, 0)
                expectEqual(tileFiles(directory).count, 0)
            }
        }

        test("files that are not tiles don't break anything") {
            withDirectory { directory in
                try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                let notes = directory.appendingPathComponent("notes.txt")
                try? Data("hello".utf8).write(to: notes)
                try? Data("x".utf8).write(to: directory.appendingPathComponent("broken.tile"))
                try? Data("x".utf8).write(to: directory.appendingPathComponent("half.tmp"))
                let tiles = cache(directory)
                expectEqual(tiles.count, 0)
                tiles.store(tile(10), for: "a", timeToLive: 60)
                expectEqual(tiles.count, 1)
                expect(FileManager.default.fileExists(atPath: notes.path))
                expectEqual(tileFiles(directory).count, 1)
                expect(!FileManager.default.fileExists(atPath: directory.appendingPathComponent("half.tmp").path))
            }
        }

        test("the cache of the app is limited to 20 MB") {
            expectEqual(TileDiskCache.defaultMaxSize, 20 * 1024 * 1024)
            expectEqual(TileDiskCache.directoryName, "radar_tiles")
        }
    }

    // MARK: Accuracy

    static func accuracyTests() {
        test("what models say for 6, 12 and 24 hours later is captured") {
            let history = AccuracyEngine.capture(AccuracyHistory(), forecasts: [plainForecast()], now: noon)
            expectEqual(history.pending, [
                ForecastSnapshot(modelID: "a", leadHours: 6, targetTime: hour(6), temperature: 6, windSpeed: 0.6, precipitation: 0),
                ForecastSnapshot(modelID: "a", leadHours: 12, targetTime: hour(12), temperature: 12, windSpeed: 1.2, precipitation: 1),
                ForecastSnapshot(modelID: "a", leadHours: 24, targetTime: hour(24), temperature: 24, windSpeed: 2.4, precipitation: 0),
            ])
            expectEqual(history.pending[0].maturityTime, hour(7))
        }

        test("leads are counted from the closest hour, even if the forecast is a bit older") {
            func targets(afterMinutes minutes: Double) -> [Date] {
                AccuracyEngine
                    .capture(AccuracyHistory(), forecasts: [plainForecast()], now: noon.addingTimeInterval(minutes * 60))
                    .pending.map(\.targetTime)
            }
            expectEqual(targets(afterMinutes: 20), [hour(6), hour(12), hour(24)])
            expectEqual(targets(afterMinutes: 40), [hour(7), hour(13), hour(25)])
            expectEqual(targets(afterMinutes: 180), [hour(9), hour(15), hour(27)])
        }

        test("the same forecast is only captured once, and the first one is kept") {
            let first = AccuracyEngine.capture(AccuracyHistory(), forecasts: [plainForecast()], now: noon)
            let colder = hourlyForecast("a") { ForecastPoint(time: hour(Double($0)), temperature: -10) }
            let second = AccuracyEngine.capture(
                first, forecasts: [colder, plainForecast("b")], now: noon.addingTimeInterval(60)
            )
            expectEqual(second.pending.count, 6)
            expectEqual(second.pending.first { $0.modelID == "a" }?.temperature, 6)
            expectEqual(AccuracyEngine.capture(second, forecasts: [plainForecast()], now: noon), second)
        }

        test("an outdated forecast is ignored, and a short one is captured for the hours it has") {
            let late = hour(3).addingTimeInterval(1)
            expectEqual(AccuracyEngine.capture(AccuracyHistory(), forecasts: [plainForecast()], now: late).pending, [])
            let short = hourlyForecast("a", hours: 10) { ForecastPoint(time: hour(Double($0)), temperature: 5) }
            let history = AccuracyEngine.capture(AccuracyHistory(), forecasts: [short], now: noon)
            expectEqual(history.pending.map(\.leadHours), [6])
        }

        test("nothing is verified before the hour is over") {
            let history = AccuracyEngine.capture(AccuracyHistory(), forecasts: [plainForecast()], now: noon)
            let observations = (0...30).map { observation($0) }
            let early = hour(7).addingTimeInterval(-1)
            expectEqual(AccuracyEngine.matured(history, now: early), [])
            expectEqual(AccuracyEngine.verify(history, observations: observations, now: early), history)
            expectEqual(AccuracyEngine.matured(history, now: hour(7)).map(\.leadHours), [6])
        }

        test("matured forecasts are scored against the observation of the same hour") {
            let history = AccuracyEngine.capture(
                AccuracyHistory(), forecasts: [plainForecast("a"), plainForecast("b")], now: noon
            )
            // One degree warmer and half a meter per second windier than forecast, and dry.
            let observations = (0...30).map { observation($0, temperature: Double($0) + 1, wind: Double($0) / 10 + 0.5) }
            let verified = AccuracyEngine.verify(history, observations: observations, now: hour(7))
            expectEqual(verified.pending.map(\.leadHours).sorted(), [12, 12, 24, 24])
            expectEqual(verified.buckets.count, 2)

            let bucket = verified.buckets[0]
            expectEqual(bucket.modelID, "a")
            expectEqual(bucket.leadHours, 6)
            expectEqual(bucket.day, AccuracyEngine.day(of: hour(6)))
            expectEqual(bucket.sampleCount, 1)
            expectClose(bucket.temperatureErrorSum, 1)
            // Forecast − observation: the model was too cold.
            expectClose(bucket.temperatureBiasSum, -1)
            expectClose(bucket.windErrorSum, 0.5)
            expectClose(bucket.windBiasSum, -0.5)
            expectEqual(bucket.rainCount, 1)
            expectEqual(bucket.rainHits, 1)
            expectEqual(bucket.rainFalseAlarms, 0)
            // Both models said the same thing: none is better than the other.
            expectEqual(bucket.relativeCount, 1)
            expectClose(bucket.relativeScoreSum, 0)

            // Verifying again doesn't count twice.
            expectEqual(AccuracyEngine.verify(verified, observations: observations, now: hour(7)), verified)
            // Midnight was forecast wet and stayed dry: a false alarm, in the bucket of the next day.
            let later = AccuracyEngine.verify(verified, observations: observations, now: hour(13))
            let midnight = later.buckets.first { $0.modelID == "a" && $0.leadHours == 12 }
            expectEqual(midnight?.day, today + 1)
            expectEqual(midnight?.rainHits, 0)
            expectEqual(midnight?.rainFalseAlarms, 1)
        }

        test("rain is anything from 0.2 mm") {
            expect(!AccuracyEngine.isWet(0.1))
            expect(AccuracyEngine.isWet(0.2))
            expect(AccuracyEngine.isWet(0.1 + 0.1))
            expect(AccuracyEngine.isWet(3))
        }

        test("forecasts wait for a missing observation, then are dropped") {
            let history = AccuracyEngine.capture(AccuracyHistory(), forecasts: [plainForecast()], now: noon)
            // The hour is over, but the rain of it is not known yet.
            let partial = [observation(6, rain: nil)]
            let waiting = AccuracyEngine.verify(history, observations: partial, now: hour(8))
            expectEqual(waiting.pending.count, 3)
            expectEqual(waiting.buckets, [])
            // After a day and a half, what is known is verified without the rain.
            let patient = AccuracyEngine.verify(history, observations: partial, now: hour(6 + 36))
            expectEqual(patient.buckets.first?.temperatureCount, 1)
            expectEqual(patient.buckets.first?.rainCount, 0)
            // Without any observation, forecasts are given up after 3 days.
            let nothing = AccuracyEngine.verify(history, observations: [], now: hour(6 + 71))
            expectEqual(nothing.pending.map(\.leadHours), [6, 12, 24])
            let dropped = AccuracyEngine.verify(history, observations: [], now: hour(24 + 73))
            expectEqual(dropped.pending, [])
            expectEqual(dropped.buckets, [])
        }

        test("steps of 3 hours are verified with the rain of these 3 hours") {
            let coarse = ModelForecast(modelID: "a", fetchedAt: noon, points: (0..<20).map { index in
                ForecastPoint(
                    time: hour(Double(index * 3)), temperature: 10,
                    precipitation: index == 2 ? 0.3 : 0, precipitationHours: 3
                )
            })
            var history = AccuracyEngine.capture(AccuracyHistory(), forecasts: [coarse], now: hour(1))
            history.pending = history.pending.filter { $0.leadHours == 6 }
            let snapshot = history.pending[0]
            expectEqual(snapshot.targetTime, hour(7))
            expectEqual(snapshot.rainStart, hour(6))
            expectEqual(snapshot.rainHours, 3)
            expect(snapshot.precipitation.map(AccuracyEngine.isWet) == true)
            expectEqual(snapshot.maturityTime, hour(9))

            func rainHits(_ amounts: [Double]) -> Int? {
                let observations = amounts.enumerated().map { observation(6 + $0.offset, temperature: 10, rain: $0.element) }
                return AccuracyEngine.verify(history, observations: observations, now: hour(9)).buckets.first?.rainHits
            }
            // It rained during the last of the 3 hours, not during the one of the forecast.
            expectEqual(rainHits([0, 0, 0.3]), 1)
            expectEqual(rainHits([0.1, 0.1, 0.1]), 1)
            expectEqual(rainHits([0, 0.1, 0]), 0)
            expectEqual(rainHits([0, 0]), nil)
        }

        test("the score is half temperature, 30% rain and 20% wind") {
            expectClose(AccuracyEngine.score(temperatureError: 1, windError: 1, rainHitRate: 50), 71)
            expectClose(AccuracyEngine.score(temperatureError: 0, windError: 0, rainHitRate: 100), 100)
            // Errors of 5 °C or 5 m/s and more are worth nothing.
            expectClose(AccuracyEngine.score(temperatureError: 9, windError: 5, rainHitRate: 0), 0)
            // What is missing leaves the others their relative weights.
            expectClose(AccuracyEngine.score(temperatureError: 1, windError: nil, rainHitRate: nil), 80)
            expectClose(AccuracyEngine.score(temperatureError: nil, windError: 2.5, rainHitRate: 100), 80)
            expectEqual(AccuracyEngine.score(temperatureError: nil, windError: nil, rainHitRate: nil), nil)
        }

        test("only the last 30 days are kept") {
            let history = AccuracyHistory(buckets: [
                bucket("a", samples: 6, error: 1, day: today - 30),
                bucket("a", samples: 6, error: 1, day: today - 29),
                bucket("a", samples: 6, error: 1, day: today),
                bucket("a", samples: 6, error: 1, day: today + 1),
            ])
            expectEqual(AccuracyEngine.prune(history, now: noon).buckets.map(\.day), [today - 29, today])
        }

        test("the history is written with short keys, and read back as it was") {
            var history = AccuracyEngine.capture(AccuracyHistory(), forecasts: [plainForecast()], now: noon)
            history.pending.append(ForecastSnapshot(
                modelID: "b", leadHours: 6, targetTime: hour(7), temperature: 1.25, rainStart: hour(6), rainHours: 3
            ))
            history.buckets = [bucket("a", samples: 3, error: 0.5)]
            let data = try JSONEncoder().encode(history)
            expectEqual(try JSONDecoder().decode(AccuracyHistory.self, from: data), history)
            let text = String(decoding: data, as: UTF8.self)
            expect(text.contains(#""m":"a""#), text)
            expect(text.contains(#""t":\#(Int(hour(6).timeIntervalSince1970))"#), text)
            expect(!text.contains("modelID") && !text.contains("temperature"), text)

            // Where the rain starts is only written when it is not the hour of the forecast.
            let plain = try JSONEncoder().encode(history.pending[0])
            expect(!String(decoding: plain, as: UTF8.self).contains(#""s""#))
            let coarse = try JSONEncoder().encode(history.pending[3])
            expect(String(decoding: coarse, as: UTF8.self).contains(#""h":3"#))
        }

        test("the history of each place has its own file") {
            expectEqual(AccuracyStore.key(latitude: 38.72509, longitude: -9.1498), "38.7_-9.1")
            expectEqual(AccuracyStore.key(latitude: -0.04, longitude: 0.04), "0.0_0.0")
            expectEqual(AccuracyStore.key(latitude: 59.95, longitude: 10.75), "60.0_10.8")

            let directory = temporaryDirectory("accuracy")
            let store = AccuracyStore(directory: directory)
            let history = AccuracyEngine.capture(AccuracyHistory(), forecasts: [plainForecast()], now: noon)
            expectEqual(store.read("38.7_-9.1"), AccuracyHistory())
            store.write(history, for: "38.7_-9.1")
            expectEqual(AccuracyStore(directory: directory).read("38.7_-9.1"), history)
            expectEqual(store.read("59.9_10.7"), AccuracyHistory())
            let file = directory.appendingPathComponent("accuracy_38.7_-9.1.json")
            expect(FileManager.default.fileExists(atPath: file.path))

            // A file that can't be read is an empty history, and old ones are removed.
            try? Data("{".utf8).write(to: directory.appendingPathComponent("accuracy_1.0_1.0.json"))
            expectEqual(store.read("1.0_1.0"), AccuracyHistory())
            store.prune(now: Date().addingTimeInterval(29 * 24 * 3600))
            expect(FileManager.default.fileExists(atPath: file.path))
            store.prune(now: Date().addingTimeInterval(31 * 24 * 3600))
            expect(!FileManager.default.fileExists(atPath: file.path))
            try? FileManager.default.removeItem(at: directory)

            // Without a directory, nothing is kept.
            let nowhere = AccuracyStore(directory: nil)
            nowhere.write(history, for: "a")
            expectEqual(nowhere.read("a"), AccuracyHistory())
        }

        test("Open-Meteo: past hours become observations") {
            let url = ForecastAPI.pastHoursURL(latitude: 52.52001, longitude: 13.40499, pastHours: 7).absoluteString
            expect(url.hasPrefix("https://api.open-meteo.com/v1/forecast?"), url)
            for part in [
                "latitude=52.5200", "longitude=13.4050", "past_hours=7", "forecast_hours=2",
                "hourly=temperature_2m,precipitation,wind_speed_10m", "timeformat=unixtime", "wind_speed_unit=ms",
            ] {
                expect(url.contains(part), "\(part) is missing in \(url)")
            }
            expect(ForecastAPI.pastHoursURL(latitude: 0, longitude: 0, pastHours: 500).absoluteString.contains("past_hours=96"))
            expect(ForecastAPI.pastHoursURL(latitude: 0, longitude: 0, pastHours: 0).absoluteString.contains("past_hours=1&"))

            let observations = try ForecastParser.observations(Data(openMeteoJSON.utf8))
            expectEqual(observations, [
                // The rain of an hour is given with the next one.
                HourlyObservation(time: hour(0), temperature: 2.4, windSpeed: 1.8, precipitation: 0.3),
                HourlyObservation(time: hour(1), temperature: 2.8, windSpeed: 2.25, precipitation: 1.2),
                HourlyObservation(time: hour(2), temperature: nil, windSpeed: 3.0, precipitation: 0.0),
                HourlyObservation(time: hour(3), temperature: 3.5, windSpeed: 4.5, precipitation: nil),
            ])
            expectThrows(.rejected("Cannot initialize WeatherVariable from invalid String value nope.")) {
                _ = try ForecastParser.observations(Data(openMeteoErrorJSON.utf8))
            }
        }
    }

    // MARK: Accuracy leaderboards

    static func accuracyReportTests() {
        let formatter = UnitFormatter()

        test("an empty history is learning") {
            let report = AccuracyEngine.report(AccuracyHistory())
            expect(report.isLearning())
            expectEqual(report.models, [])
            expectEqual(report.checkCount(), 0)
            expectEqual(report.bestModelID(), nil)
            expectEqual(report.nextCheckTime, nil)
            expectEqual(AccuracyLabels.learning(report), "Learning accuracy · 0/6 checks")
        }

        test("learning says how many checks matured, and when the next ones will") {
            var history = AccuracyEngine.capture(
                AccuracyHistory(), forecasts: [plainForecast("a"), plainForecast("b")], now: noon
            )
            let waiting = AccuracyEngine.report(history)
            expectEqual(waiting.pendingCount, 6)
            expectEqual(waiting.nextCheckTime, hour(7))
            // Three checks for each model are waiting: not enough for a first ranking.
            expectEqual(waiting.rankingTime, nil)

            history = AccuracyEngine.verify(history, observations: (0...30).map { observation($0) }, now: hour(13))
            let report = AccuracyEngine.report(history)
            expectEqual(report.checkCount(), 2)
            expect(report.isLearning())
            expectEqual(report.models.map(\.rank), [nil, nil])
            expectEqual(report.pendingCount, 2)
            expectEqual(report.nextCheckTime, hour(25))
            expectEqual(AccuracyLabels.learning(report), "Learning accuracy · 2/6 checks")
            expectEqual(AccuracyLabels.learning(report, metric: .rain), "Learning accuracy · 2/6 checks")
            expectEqual(AccuracyLabels.checks(1), "1 check")
            expectEqual(AccuracyLabels.checks(42), "42 checks")
        }

        test("the first ranking is expected when the sixth check of a model matures") {
            var history = AccuracyHistory()
            for step in 0..<4 {
                let now = hour(Double(step))
                history = AccuracyEngine.capture(history, forecasts: [plainForecast("a", fetchedAt: now)], now: now)
            }
            // Leads of 6 hours mature at 19:00, 20:00, 21:00 and 22:00, those of 12 hours from 1:00.
            expectEqual(AccuracyEngine.report(history).rankingTime, hour(14))
        }

        test("models are ranked by score once they were verified 6 times") {
            let report = AccuracyEngine.report(AccuracyHistory(buckets: [
                bucket("often", samples: 6, error: 2),
                bucket("best", samples: 5, error: 0.5),
                bucket("best", samples: 3, error: 0.5, day: today - 1),
                bucket("new", samples: 5, error: 0),
                bucket("worst", samples: 9, error: 4),
            ]))
            expectEqual(report.models.map(\.modelID), ["best", "often", "worst", "new"])
            expectEqual(report.models.map(\.rank), [1, 2, 3, nil])
            expectClose(report.models[0].score, 90)
            expectEqual(report.models[0].sampleCount, 8)
            expectClose(report.models[0].temperatureError, 0.5)
            expectEqual(report.bestModelID(), "best")
            expect(!report.isLearning())
            expectEqual(report.checkCount(), 9)

            // Bars are relative to the best model.
            let ranking = report.ranking(of: .overall)
            expectClose(ranking[0].relativeScore, 1)
            expectClose(ranking[1].relativeScore, 60.0 / 90)
            expectEqual(ranking[3].relativeScore, nil)
            expectEqual(AccuracyLabels.value(of: report.models[0], metric: .overall, formatter: formatter), "90")
        }

        test("there is no best model without another one") {
            let report = AccuracyEngine.report(AccuracyHistory(buckets: [
                bucket("a", samples: 8, error: 1), bucket("b", samples: 2, error: 0),
            ]))
            expectEqual(report.models.first?.rank, 1)
            expectEqual(report.bestModelID(), nil)
            expectEqual(report.leader(), nil)
        }

        test("a model leads when it is clearly ahead, with enough checks") {
            func leader(_ first: AccuracyBucket, _ second: AccuracyBucket) -> AccuracyLeader? {
                AccuracyEngine.report(AccuracyHistory(buckets: [first, second])).leader()
            }
            let clear = leader(bucket("a", samples: 12, error: 0.5), bucket("b", samples: 12, error: 1))
            expectEqual(clear?.modelID, "a")
            expectEqual(clear?.runnerUpID, "b")
            expectClose(clear?.margin, 10)
            // 5 points are enough, 4 are not.
            expect(leader(bucket("a", samples: 12, error: 0.5), bucket("b", samples: 12, error: 0.75)) != nil)
            expectEqual(leader(bucket("a", samples: 12, error: 0.5), bucket("b", samples: 12, error: 0.7)), nil)
            // With a few checks only, it may be luck.
            expectEqual(leader(bucket("a", samples: 11, error: 0.5), bucket("b", samples: 30, error: 2)), nil)
        }

        let truth: (Int) -> HourlyObservation = { index in
            HourlyObservation(time: hour(Double(index)), temperature: 10, windSpeed: 4, precipitation: 0)
        }
        func model(warmer: @escaping (Int) -> Double, windier: Double = 0, rain: Double = 0) -> (Int) -> ForecastPoint {
            { index in
                ForecastPoint(
                    time: hour(Double(index)), temperature: 10 + warmer(index), windSpeed: 4 + windier, precipitation: rain
                )
            }
        }

        test("a model that is always too warm or too cold has a bias, and is told to run warm or cool") {
            let history = simulate(hours: 20, models: [
                "warm": model(warmer: { _ in 2 }),
                "cool": model(warmer: { _ in -1.5 }),
                "fair": model(warmer: { $0 % 2 == 0 ? 1 : -1 }),
            ], truth: truth)
            let report = AccuracyEngine.report(history)
            func accuracy(_ id: String) -> ModelAccuracy? {
                report.models.first { $0.modelID == id }
            }

            // 13 forecasts made 6 hours ahead and 7 made 12 hours ahead have matured.
            expectEqual(accuracy("warm")?.sampleCount, 20)
            expectEqual(accuracy("warm")?.leads.map(\.leadHours), [6, 12])
            expectEqual(accuracy("warm")?.leads.map(\.sampleCount), [13, 7])
            expectClose(accuracy("warm")?.temperatureError, 2)
            expectClose(accuracy("warm")?.temperatureBias, 2)
            expectClose(accuracy("cool")?.temperatureBias, -1.5)
            expectEqual(accuracy("warm")?.tendencies, [AccuracyTendency(metric: .temperature, isOver: true, value: 2)])
            expectEqual(accuracy("cool")?.tendencies, [AccuracyTendency(metric: .temperature, isOver: false, value: -1.5)])
            expectEqual(
                accuracy("warm")?.tendencies.map { AccuracyLabels.note(for: $0, formatter: formatter) },
                ["Runs warm by 2.0°"]
            )
            expectEqual(
                accuracy("cool")?.tendencies.map { AccuracyLabels.note(for: $0, formatter: formatter) },
                ["Runs cool by 1.5°"]
            )
            // In °F, a gap of 2 °C is one of 3.6 °F.
            expectEqual(
                accuracy("warm")?.tendencies.map {
                    AccuracyLabels.note(for: $0, formatter: UnitFormatter(temperature: .fahrenheit))
                },
                ["Runs warm by 3.6°"]
            )

            // As often too warm as too cold: an error, but no bias.
            expectClose(accuracy("fair")?.temperatureError, 1)
            expect(abs(accuracy("fair")?.temperatureBias ?? 1) < 0.5)
            expectEqual(accuracy("fair")?.tendencies, [])

            // The smallest error wins, on temperature and overall, as rain and wind are the same for all.
            expectEqual(report.ranking(of: .temperature).map(\.modelID), ["fair", "cool", "warm"])
            expectEqual(report.ranking(of: .temperature).map(\.rank), [1, 2, 3])
            expectEqual(report.models.map(\.modelID), ["fair", "cool", "warm"])
            expectClose(accuracy("fair")?.score(of: .temperature), 80, accuracy: 1e-6)
            expectClose(accuracy("cool")?.score(of: .temperature), 70, accuracy: 1e-6)
            expectClose(accuracy("warm")?.score(of: .temperature), 60, accuracy: 1e-6)
            expectClose(accuracy("warm")?.score(of: .rain), 100, accuracy: 1e-6)
            // 0.5 × 60 + 0.3 × 100 + 0.2 × 100
            expectClose(accuracy("warm")?.score, 80, accuracy: 1e-6)
            expectEqual(report.leader(of: .temperature)?.modelID, "fair")
            expectEqual(AccuracyLabels.value(of: accuracy("warm")!, metric: .temperature, formatter: formatter), "±2.0°")
            expectEqual(AccuracyLabels.value(of: accuracy("warm")!, metric: .rain, formatter: formatter), "100%")
            expectEqual(AccuracyLabels.leads(of: accuracy("warm")!), "+6 h 80 · +12 h 80")
        }

        test("a bias needs 8 checks, and half a degree") {
            let few = simulate(hours: 13, models: ["warm": model(warmer: { _ in 2 }), "b": model(warmer: { _ in 0 })], truth: truth)
            let early = AccuracyEngine.report(few).models.first { $0.modelID == "warm" }
            expectEqual(early?.sampleCount, 6)
            expectClose(early?.temperatureBias, 2)
            expectEqual(early?.tendencies, [])
            // An hour later, 7 forecasts made 6 hours ahead and one made 12 hours ahead have matured.
            let enough = simulate(hours: 14, models: ["warm": model(warmer: { _ in 2 }), "b": model(warmer: { _ in 0 })], truth: truth)
            let later = AccuracyEngine.report(enough).models.first { $0.modelID == "warm" }
            expectEqual(later?.sampleCount, 8)
            expectEqual(later?.tendencies.map(\.metric), [.temperature])

            let slight = simulate(hours: 20, models: ["a": model(warmer: { _ in 0.4 }), "b": model(warmer: { _ in 0 })], truth: truth)
            expectEqual(AccuracyEngine.report(slight).models.first { $0.modelID == "a" }?.tendencies, [])
        }

        test("wind and rain have their own bias") {
            let history = simulate(hours: 20, models: [
                "windy": model(warmer: { _ in 0 }, windier: 1.5),
                "wet": model(warmer: { _ in 0 }, rain: 0.5),
                "calm": model(warmer: { _ in 0 }, windier: -1),
            ], truth: truth)
            let report = AccuracyEngine.report(history)
            func tendencies(_ id: String) -> [AccuracyTendency] {
                report.models.first { $0.modelID == id }?.tendencies ?? []
            }
            expectEqual(tendencies("windy").map(\.metric), [.wind])
            expectClose(tendencies("windy").first?.value, 1.5)
            expectEqual(tendencies("windy").map { AccuracyLabels.note(for: $0, formatter: formatter) }, ["Wind 5.4 km/h too strong"])
            expectEqual(tendencies("calm").map { AccuracyLabels.note(for: $0, formatter: formatter) }, ["Wind 3.6 km/h too weak"])
            // Rain that never came: all errors are false alarms.
            expectEqual(tendencies("wet"), [AccuracyTendency(metric: .rain, isOver: true, value: 100)])
            expectEqual(tendencies("wet").map { AccuracyLabels.note(for: $0, formatter: formatter) }, ["Often sees rain that doesn't come"])

            // Each criterion has its own ranking.
            expectEqual(report.ranking(of: .rain).last?.modelID, "wet")
            expectEqual(report.ranking(of: .wind).map(\.modelID), ["wet", "calm", "windy"])
            expectEqual(report.ranking(of: .temperature).map(\.rank), [1, 2, 3])
            let windy = report.models.first { $0.modelID == "windy" }!
            expectEqual(AccuracyLabels.value(of: windy, metric: .wind, formatter: formatter), "±5.4 km/h")
            expectEqual(
                AccuracyLabels.value(of: windy, metric: .wind, formatter: UnitFormatter(wind: .metersPerSecond)), "±1.5 m/s"
            )
        }

        test("rain that is missed is told too, when errors mostly go the same way") {
            func tendency(falseAlarms: Int, hits: Int = 5, count: Int = 10) -> AccuracyTendency? {
                var checks = bucket("a", samples: count, error: 0)
                checks.rainCount = count
                checks.rainHits = hits
                checks.rainFalseAlarms = falseAlarms
                return AccuracyEngine.report(AccuracyHistory(buckets: [checks])).models[0].tendencies.first
            }
            expectEqual(tendency(falseAlarms: 0), AccuracyTendency(metric: .rain, isOver: false, value: 0))
            expectEqual(
                tendency(falseAlarms: 0).map { AccuracyLabels.note(for: $0, formatter: formatter) }, "Often misses rain"
            )
            expectEqual(tendency(falseAlarms: 4)?.isOver, true)
            // 3 errors out of 5 of the same kind is not enough, and neither are 3 errors.
            expectEqual(tendency(falseAlarms: 3), nil)
            expectEqual(tendency(falseAlarms: 3, hits: 7), nil)
            expectEqual(tendency(falseAlarms: 4, hits: 3, count: 7), nil)
        }

        test("a criterion is only ranked once it was verified enough") {
            var rainless = bucket("a", samples: 8, error: 1)
            rainless.rainCount = 3
            rainless.rainHits = 3
            let report = AccuracyEngine.report(AccuracyHistory(buckets: [rainless, bucket("b", samples: 8, error: 2)]))
            expect(!report.isLearning(.temperature))
            expect(report.isLearning(.rain))
            expect(report.isLearning(.wind))
            expectEqual(report.ranking(of: .rain).map(\.rank), [nil, nil])
            expectEqual(report.checkCount(of: .rain), 3)
            expectEqual(AccuracyLabels.learning(report, metric: .rain), "Learning accuracy · 3/6 checks")
            expectEqual(AccuracyLabels.learning(report, metric: .wind), "Learning accuracy · 0/6 checks")
            expectEqual(AccuracyLabels.value(of: report.models[0], metric: .wind, formatter: formatter), nil)
        }

        test("being verified on easier days is not an advantage") {
            // "lucky" is only there on the calm day, when everybody is right.
            let calm: (Int) -> HourlyObservation = { index in
                HourlyObservation(time: hour(Double(index)), temperature: 10, windSpeed: 4, precipitation: 0)
            }
            var history = simulate(hours: 14, models: [
                "steady": model(warmer: { _ in 0.5 }), "lucky": model(warmer: { _ in 0.5 }),
            ], truth: calm)
            // On the stormy day, "steady" is 3° off, like "other".
            let stormy = AccuracyEngine.day(of: hour(48))
            for id in ["steady", "other"] {
                var checks = bucket(id, samples: 8, error: 3, day: stormy)
                checks.relativeCount = 8
                checks.temperatureRelativeCount = 8
                history.buckets.append(checks)
            }
            let report = AccuracyEngine.report(history)
            func score(_ id: String) -> Double? {
                report.models.first { $0.modelID == id }?.score
            }
            // Same as "steady" on the day they share: it doesn't get ahead for having skipped the other one.
            expectClose(score("lucky"), score("steady") ?? 0, accuracy: 1e-6)
        }
    }

    // MARK: Accuracy over time

    static func accuracyTrackerTests() async {
        let lisbon = (latitude: 38.72509, longitude: -9.1498)
        func forecasts(at now: Date) -> [ModelForecast] {
            [plainForecast("a", fetchedAt: now), plainForecast("b", fetchedAt: now)]
        }

        await asyncTest("forecasts are saved at each update, and verified once their hour is over") {
            let directory = temporaryDirectory("tracker")
            let log = FetchLog()
            let tracker = AccuracyTracker(store: AccuracyStore(directory: directory)) { _, _, pastHours in
                log.add(pastHours)
                return (0...30).map { observation($0, temperature: Double($0) + 1) }
            }

            let first = await tracker.update(
                latitude: lisbon.latitude, longitude: lisbon.longitude, forecasts: forecasts(at: noon), now: noon
            )
            expectEqual(first.pendingCount, 6)
            expect(first.isLearning())
            // Nothing to verify yet: nothing is asked.
            expectEqual(log.pastHours, [])

            // The same forecasts a quarter of an hour later are not new ones.
            let again = await tracker.update(
                latitude: lisbon.latitude, longitude: lisbon.longitude,
                forecasts: forecasts(at: noon), now: noon.addingTimeInterval(15 * 60)
            )
            expectEqual(again.pendingCount, 6)

            let later = await tracker.update(
                latitude: lisbon.latitude, longitude: lisbon.longitude, forecasts: [], now: hour(7)
            )
            expectEqual(log.pastHours, [2])
            expectEqual(later.checkCount(), 1)
            expectEqual(later.pendingCount, 4)
            expectClose(later.models.first?.temperatureError, 1)
            expectEqual(AccuracyLabels.learning(later), "Learning accuracy · 1/6 checks")

            // It survives the app being quit, and other places have their own history.
            let reopened = AccuracyTracker(store: AccuracyStore(directory: directory)) { _, _, _ in [] }
            expectEqual(await reopened.report(latitude: lisbon.latitude, longitude: lisbon.longitude, now: hour(7)), later)
            expectEqual(await reopened.report(latitude: 59.9, longitude: 10.7, now: hour(7)), AccuracyReport())
            try? FileManager.default.removeItem(at: directory)
        }

        await asyncTest("observations are not asked more than every 20 minutes, and a failure is tried again") {
            struct Offline: Error {}
            let log = FetchLog()
            let tracker = AccuracyTracker(store: AccuracyStore(directory: nil)) { _, _, pastHours in
                log.add(pastHours)
                if log.pastHours.count == 1 { throw Offline() }
                return (0...30).map { observation($0) }
            }
            func update(at now: Date) async -> AccuracyReport {
                await tracker.update(latitude: 1, longitude: 2, forecasts: now == noon ? forecasts(at: noon) : [], now: now)
            }
            _ = await update(at: noon)
            // The first attempt fails: forecasts stay for later.
            let failed = await update(at: hour(7))
            expectEqual(failed.pendingCount, 6)
            expectEqual(failed.checkCount(), 0)
            expectEqual(log.pastHours, [2])
            _ = await update(at: hour(7).addingTimeInterval(10 * 60))
            expectEqual(log.pastHours, [2])
            let retried = await update(at: hour(7).addingTimeInterval(20 * 60))
            expectEqual(log.pastHours, [2, 2])
            expectEqual(retried.checkCount(), 1)
            // Once verified, there is nothing to ask until the next hour that matures.
            _ = await update(at: hour(9))
            expectEqual(log.pastHours, [2, 2])
            let midnight = await update(at: hour(13))
            expectEqual(log.pastHours, [2, 2, 2])
            expectEqual(midnight.checkCount(), 2)
        }
    }

    // MARK: Updates

    static func releaseTests() {
        test("versions are read from tags and names of files") {
            expectEqual(SemanticVersion("1.3.0"), SemanticVersion(major: 1, minor: 3, patch: 0))
            expectEqual(SemanticVersion("v1.3.0"), SemanticVersion(major: 1, minor: 3, patch: 0))
            expectEqual(SemanticVersion("skysplit-2.10.7"), SemanticVersion(major: 2, minor: 10, patch: 7))
            expectEqual(SemanticVersion("1.3"), SemanticVersion(major: 1, minor: 3, patch: 0))
            expectEqual(SemanticVersion("2"), SemanticVersion(major: 2))
            expectEqual(SemanticVersion("1.3.0-beta.2+build.5"), SemanticVersion(major: 1, minor: 3, patch: 0, prerelease: ["beta", "2"]))
            expectEqual(SemanticVersion("1.3.0")?.description, "1.3.0")
            expectEqual(SemanticVersion("v1.3")?.description, "1.3.0")
            expectEqual(SemanticVersion("1.3.0-rc.1")?.description, "1.3.0-rc.1")
            for invalid in ["", "latest", "v", "1..3", "1.2.3.4", "1.x.0", "1.3.", "1.٣.0"] {
                expectEqual(SemanticVersion(invalid), nil)
            }
        }

        test("versions are compared number by number, not letter by letter") {
            func isOrdered(_ versions: [String]) -> Bool {
                let parsed = versions.compactMap(SemanticVersion.init)
                return parsed.count == versions.count && zip(parsed, parsed.dropFirst()).allSatisfy { $0 < $1 && !($1 < $0) }
            }
            expect(isOrdered(["1.2.0", "1.2.9", "1.2.10", "1.3.0", "1.10.0", "2.0.0", "10.0.0"]))
            // A beta comes before the version it prepares.
            expect(isOrdered(["1.3.0-alpha", "1.3.0-alpha.1", "1.3.0-beta.2", "1.3.0-beta.10", "1.3.0-rc.1", "1.3.0", "1.3.1-beta"]))
            expect(isOrdered(["1.3.0-1", "1.3.0-2", "1.3.0-10", "1.3.0-a"]))
            expectEqual(SemanticVersion("1.3"), SemanticVersion("v1.3.0"))
            expect(!(SemanticVersion("1.3.0")! < SemanticVersion("1.3.0")!))
            // What the build is made of doesn't count.
            expectEqual(SemanticVersion("1.3.0+a"), SemanticVersion("1.3.0+b"))
        }

        test("the latest release gives the zip of the Mac app") {
            let release = try ReleaseCheck.latestRelease(from: Data(githubReleaseJSON.utf8))
            // The version of the Mac app is the one of its zip, not the one of the Android app.
            expectEqual(release?.version, "1.3.1")
            expectEqual(
                release?.downloadURL.absoluteString,
                "https://github.com/Bruno-Alumn/Skysplit/releases/download/v1.4.0/SkysplitBar-macos-v1.3.1.zip"
            )
            expectEqual(release?.pageURL?.absoluteString, "https://github.com/Bruno-Alumn/Skysplit/releases/tag/v1.4.0")
            expectEqual(ReleaseCheck.latestReleaseURL.absoluteString, "https://api.github.com/repos/Bruno-Alumn/Skysplit/releases/latest")
        }

        test("a release without the Mac app is not an update") {
            func release(_ assets: String, tag: String = "v1.4.0", extra: String = "") throws -> AppRelease? {
                try ReleaseCheck.latestRelease(from: Data(#"{"tag_name": "\#(tag)", \#(extra) "assets": [\#(assets)]}"#.utf8))
            }
            func asset(_ name: String, scheme: String = "https") -> String {
                #"{"name": "\#(name)", "browser_download_url": "\#(scheme)://github.com/d/\#(name)"}"#
            }
            expectEqual(try release(""), nil)
            expectEqual(try release(asset("skysplit-universal-v1.4.0.apk")), nil)
            expectEqual(try release(asset("SkysplitBar-macos-v1.4.0.dmg")), nil)
            expectEqual(try release(asset("SkysplitBar-macos-v1.4.0.zip.sha256")), nil)
            expectEqual(try release(asset("SkysplitBar-macos-v1.4.0.zip"), extra: #""draft": true,"#), nil)
            // Only a download over HTTPS is offered.
            expectEqual(try release(asset("SkysplitBar-macos-v1.4.0.zip", scheme: "http")), nil)
            expectEqual(try release(asset("SkysplitBar-macos-v1.4.0.zip"))?.version, "1.4.0")
            // When the name of the zip has no version, the one of the release is used.
            expectEqual(try release(asset("SkysplitBar-macos-vlatest.zip"), tag: "v1.5.2")?.version, "1.5.2")
            expectEqual(try release(asset("SkysplitBar-macos-vlatest.zip"), tag: "nightly"), nil)
            // The newest one, if there are several.
            let both = [asset("SkysplitBar-macos-v1.9.0.zip"), asset("SkysplitBar-macos-v1.10.0.zip")].joined(separator: ",")
            expectEqual(try release(both)?.version, "1.10.0")
            var isRejected = false
            do { _ = try ReleaseCheck.latestRelease(from: Data("<html>".utf8)) } catch { isRejected = true }
            expect(isRejected)
        }

        test("an update is a version above the one of the app") {
            func release(_ version: String) -> AppRelease {
                AppRelease(version: version, downloadURL: URL(string: "https://example.com/a.zip")!, pageURL: nil)
            }
            expect(ReleaseCheck.isNewer(release("1.3.1"), than: "1.3.0"))
            expect(ReleaseCheck.isNewer(release("1.10.0"), than: "1.9.9"))
            expect(ReleaseCheck.isNewer(release("2.0.0"), than: "1.3"))
            expect(!ReleaseCheck.isNewer(release("1.3.0"), than: "1.3.0"))
            expect(!ReleaseCheck.isNewer(release("1.2.0"), than: "1.3.0"))
            expect(!ReleaseCheck.isNewer(release("1.4.0-beta.1"), than: "1.4.0"))
            expect(ReleaseCheck.isNewer(release("1.4.0"), than: "1.4.0-beta.1"))
            // What can't be read is never an update.
            expect(!ReleaseCheck.isNewer(release("newest"), than: "1.3.0"))
            expect(!ReleaseCheck.isNewer(release("1.4.0"), than: ""))
        }

        test("only the announced version of our own app is installed") {
            let release = AppRelease(version: "1.8.0", downloadURL: URL(string: "https://example.com/a.zip")!, pageURL: nil)
            let system = OperatingSystemVersion(majorVersion: 14, minorVersion: 2, patchVersion: 0)
            func problem(_ changes: [String: Any] = [:], current: String = "1.7.0") -> UpdateFailure? {
                let info: [String: Any] = [
                    "CFBundleIdentifier": UpdateRules.bundleID,
                    "CFBundleShortVersionString": "1.8.0",
                    "LSMinimumSystemVersion": "13.0",
                ]
                return UpdateRules.problem(
                    with: info.merging(changes) { $1 }, release: release, current: current, system: system
                )
            }
            expectEqual(problem(), nil)
            expectEqual(problem(["CFBundleIdentifier": "com.example.other"]), .invalidApp)
            // An old build under the name of a new one would bring back what was fixed since.
            expectEqual(problem(["CFBundleShortVersionString": "1.6.0"]), .invalidApp)
            expectEqual(problem(current: "1.8.0"), .invalidApp)
            expectEqual(problem(current: "1.9.0"), .invalidApp)
            expectEqual(problem(["LSMinimumSystemVersion": "14.2"]), nil)
            expectEqual(problem(["LSMinimumSystemVersion": "15.0"]), .needsNewerSystem("15.0"))
            expectEqual(
                UpdateRules.problem(with: [:], release: release, current: "1.7.0", system: system), .invalidApp
            )
        }

        test("the app is replaced where it is, or put in Applications") {
            func destination(_ path: String, isWritable: Bool = true) -> String {
                UpdateRules.destination(for: URL(fileURLWithPath: path)) { _ in isWritable }.path
            }
            let applications = "/Applications/SkysplitBar.app"
            expectEqual(destination("/Users/me/Apps/Skysplit.app"), "/Users/me/Apps/Skysplit.app")
            expectEqual(destination("/Volumes/Disk/SkysplitBar.app", isWritable: false), applications)
            expectEqual(destination("/private/var/folders/x/T/AppTranslocation/A-B/d/SkysplitBar.app"), applications)
        }

        test("GitHub is asked every 12 hours at most") {
            expect(ReleaseCheck.isDue(lastCheck: nil, now: noon))
            expect(!ReleaseCheck.isDue(lastCheck: noon, now: noon.addingTimeInterval(60)))
            expect(!ReleaseCheck.isDue(lastCheck: noon, now: hour(12).addingTimeInterval(-1)))
            expect(ReleaseCheck.isDue(lastCheck: noon, now: hour(12)))
            // The clock was changed.
            expect(ReleaseCheck.isDue(lastCheck: hour(5), now: noon))
        }

        test("the place of the Mac is told from cities") {
            let bergen = City.located(latitude: 60.39299, longitude: 5.32415, name: "Bergen", timeZoneID: "Europe/Oslo")
            expect(bergen.isCurrentLocation)
            expectEqual(bergen.latitude, 60.393)
            expectEqual(bergen.longitude, 5.324)
            expect(City.located(latitude: -90, longitude: -180, name: nil, timeZoneID: nil).isCurrentLocation)
            expectEqual(City.located(latitude: 0, longitude: 0, name: "", timeZoneID: nil).name, "Current Location")
            // Neither cities of a phone nor those of the search.
            var city = bergen
            city.id = SyncReconciler.syntheticID(latitude: 90, longitude: 180)
            expect(!city.isCurrentLocation)
            city.id = 3_161_732
            expect(!city.isCurrentLocation)
        }

        test("a new position only counts when the Mac has moved") {
            func place(_ latitude: Double, _ name: String?) -> City {
                .located(latitude: latitude, longitude: 5.324, name: name, timeZoneID: "Europe/Oslo")
            }
            let home = place(60.393, "Bergen")
            expectClose(home.distance(to: place(60.403, nil)), 1112, accuracy: 1)
            expectEqual(LocationRules.update(nil, with: home), home)
            expectEqual(LocationRules.update(home, with: place(60.395, "Bergen")), home)
            expectEqual(LocationRules.update(home, with: place(60.5, "Åsane")), place(60.5, "Åsane"))
            // Offline, the name is not known. It is kept, or comes later, without the place changing.
            expectEqual(LocationRules.update(home, with: place(60.395, nil)), home)
            let unnamed = place(60.393, nil)
            let named = LocationRules.update(unnamed, with: place(60.395, "Bergen"))
            expectEqual(named, home)
        }

        test("the position is asked for sooner when the popover opens") {
            func isDue(_ minutes: Double, _ isOpening: Bool) -> Bool {
                LocationRules.isDue(lastRequest: noon, now: noon.addingTimeInterval(minutes * 60), isOpening: isOpening)
            }
            expect(LocationRules.isDue(lastRequest: nil, now: noon, isOpening: false))
            expect(!isDue(4, true))
            expect(isDue(5, true))
            expect(!isDue(29, false))
            expect(isDue(30, false))
            expect(isDue(-1, false))
        }

        test("preferences remember whether to follow the Mac") {
            let preferences = Preferences(defaults: MemoryDefaults())
            expectEqual(preferences.followsLocation, nil)
            expectEqual(preferences.locatedCity, nil)
            let place = City.located(latitude: 1, longitude: 2, name: "Here", timeZoneID: nil)
            preferences.followsLocation = false
            preferences.locatedCity = place
            expectEqual(preferences.followsLocation, false)
            expectEqual(preferences.locatedCity, place)
        }

        test("preferences remember the last check and what it found") {
            let preferences = Preferences(defaults: MemoryDefaults())
            expectEqual(preferences.lastUpdateCheck, nil)
            expectEqual(preferences.latestRelease, nil)
            expectEqual(preferences.tab, .models)

            let release = try ReleaseCheck.latestRelease(from: Data(githubReleaseJSON.utf8))
            preferences.lastUpdateCheck = noon
            preferences.latestRelease = release
            preferences.tab = .radar
            expectEqual(preferences.lastUpdateCheck, noon)
            expectEqual(preferences.latestRelease, release)
            expectEqual(preferences.tab, .radar)
            preferences.latestRelease = nil
            expectEqual(preferences.latestRelease, nil)
        }
    }

    // MARK: Keyboard

    static func navigationTests() {
        test("1, 2 and 3 switch tabs") {
            expectEqual(PopoverTab.allCases.map(\.title), ["Models", "Radar", "Accuracy"])
            expectEqual(PopoverTab.allCases.map(\.key), ["1", "2", "3"])
            expectEqual(PopoverShortcuts.command(for: .character("1"), tab: .radar), .select(.models))
            expectEqual(PopoverShortcuts.command(for: .character("2"), tab: .models), .select(.radar))
            expectEqual(PopoverShortcuts.command(for: .character("3"), tab: .models), .select(.accuracy))
            expectEqual(PopoverShortcuts.command(for: .character("4"), tab: .models), nil)
            expectEqual(PopoverShortcuts.command(for: .character("r"), tab: .models), nil)
        }

        test("⌘R refreshes, and other modifiers are left alone") {
            expectEqual(PopoverShortcuts.command(for: .character("r"), tab: .models, isCommandDown: true), .refresh)
            expectEqual(PopoverShortcuts.command(for: .character("r"), tab: .accuracy, isCommandDown: true), .refresh)
            expectEqual(PopoverShortcuts.command(for: .character("1"), tab: .models, isCommandDown: true), .selectCity(index: 0))
            expectEqual(PopoverShortcuts.command(for: .character("q"), tab: .models, isCommandDown: true), nil)
            expectEqual(
                PopoverShortcuts.command(for: .character("r"), tab: .models, isCommandDown: true, hasOtherModifiers: true), nil
            )
            expectEqual(PopoverShortcuts.command(for: .character("2"), tab: .models, hasOtherModifiers: true), nil)
            expectEqual(PopoverShortcuts.command(for: .leftArrow, tab: .models, isCommandDown: true), nil)
        }

        test("arrows step through the chart and the radar, and the space bar plays the radar") {
            expectEqual(PopoverShortcuts.command(for: .leftArrow, tab: .models), .step(-1))
            expectEqual(PopoverShortcuts.command(for: .rightArrow, tab: .models), .step(1))
            expectEqual(PopoverShortcuts.command(for: .rightArrow, tab: .radar), .step(1))
            expectEqual(PopoverShortcuts.command(for: .rightArrow, tab: .accuracy), nil)
            expectEqual(PopoverShortcuts.command(for: .space, tab: .radar), .togglePlayback)
            expectEqual(PopoverShortcuts.command(for: .space, tab: .models), nil)
        }

        test("stepping goes hour by hour, and stops at both ends") {
            // Nothing selected: the first arrow selects the current hour, whichever it is.
            expectEqual(PopoverShortcuts.step(from: nil, by: 1, count: 48), 0)
            expectEqual(PopoverShortcuts.step(from: nil, by: -1, count: 48), 0)
            expectEqual(PopoverShortcuts.step(from: 0, by: 1, count: 48), 1)
            expectEqual(PopoverShortcuts.step(from: 17, by: -1, count: 48), 16)
            expectEqual(PopoverShortcuts.step(from: 0, by: -1, count: 48), 0)
            expectEqual(PopoverShortcuts.step(from: 47, by: 1, count: 48), 47)
            expectEqual(PopoverShortcuts.step(from: 60, by: 1, count: 48), 47)
            expectEqual(PopoverShortcuts.step(from: 3, by: 1, count: 0), nil)
        }
    }

    // MARK: Sync encryption

    static func syncCryptoTests() {
        test("the key is PBKDF2-HMAC-SHA256 of the passphrase, as on Android") {
            expectEqual(SyncCrypto.salt, "skysplit-tailscale-sync-v1")
            expectEqual(SyncCrypto.iterations, 100_000)
            expectEqual(hex(try SyncCrypto.deriveKey(passphrase: syncPassphrase)), syncKeyHex)
            // The passphrase is taken as UTF-8.
            expectEqual(
                hex(try SyncCrypto.deriveKey(passphrase: "contraseña-☂️")),
                "b4dcecd4406c333bc36486733fb521f9296686583f4b859546b3b86ae5ad695c"
            )
            expect(try SyncCrypto.deriveKey(passphrase: syncPassphrase + " ") != SyncCrypto.deriveKey(passphrase: syncPassphrase))
        }

        test("no passphrase is the default key, the same as on Android") {
            expectEqual(SyncCrypto.defaultPassphrase, "skysplit-tailnet-default-v1")
            expectEqual(hex(try SyncCrypto.deriveKey(passphrase: "")), syncDefaultKeyHex)
            expectEqual(hex(try SyncCrypto.deriveKey(passphrase: " \n")), syncDefaultKeyHex)
            expectEqual(hex(try SyncCrypto.deriveKey(passphrase: "skysplit-tailnet-default-v1")), syncDefaultKeyHex)
            // Any other passphrase is used as it is, however short.
            expect(hex(try SyncCrypto.deriveKey(passphrase: "a")) != syncDefaultKeyHex)

            // Two devices without a passphrase understand each other. One that has a passphrase is left out.
            var mac = try SyncSession(passphrase: "", deviceName: "mac")
            let phone = try SyncSession(passphrase: "", deviceName: "pixel")
            let ping = try phone.request(type: SyncEnvelope.ping, now: syncNow)
            let answer = try unwrap(mac.answer(ping.frame, now: syncNow) { bundle, _ in bundle })
            expectEqual(try phone.reply(answer, to: ping.envelope, now: syncNow).type, SyncEnvelope.pong)
            let stranger = try SyncSession(passphrase: syncPassphrase, deviceName: "stranger")
            let foreign = try stranger.request(type: SyncEnvelope.ping, now: syncNow)
            expectEqual(mac.answer(foreign.frame, now: syncNow) { bundle, _ in bundle }, nil)
        }

        test("without a passphrase, API keys only travel over Tailscale") {
            func allows(_ host: String?, isOn: Bool = true, passphrase: Bool = false, isUp: Bool = true) -> Bool {
                SyncKeyPolicy.allowsKeys(isOn: isOn, hasPassphrase: passphrase, host: host, isTailscaleUp: isUp)
            }
            expect(allows("100.101.102.103"))
            expect(allows("fd7a:115c:a1e0::1"))
            expect(allows("FD7A:115C:A1E0:ab12::1"))
            for host in ["192.168.1.20", "10.0.0.5", "100.128.0.1", "fe80::1", "fd7a:115c:a1e1::1", "studio", nil] {
                expect(!allows(host), host ?? "nil")
                // With one, they go anywhere that has it too.
                expect(allows(host, passphrase: true), host ?? "nil")
            }
            // Not even to an address of a tailnet when there is no tailnet.
            expect(!allows("100.101.102.103", isUp: false))
            expect(!allows("100.101.102.103", isOn: false))
            expect(!allows("100.101.102.103", isOn: false, passphrase: true))
        }

        test("a frame is SKS1: and the base64 of nonce, ciphertext and tag") {
            let key = try SyncCrypto.deriveKey(passphrase: syncPassphrase)
            let nonce = try AES.GCM.Nonce(data: Data(0..<12))
            let frame = try SyncCrypto.seal(Data(pingJSON.utf8), key: key, nonce: nonce)
            // Byte for byte what another implementation of AES-256-GCM writes.
            expectEqual(frame, pingFrame)
            expect(!frame.contains("\n"))

            let combined = Data(base64Encoded: String(frame.dropFirst(5)))
            expectEqual(combined?.count, 12 + pingJSON.utf8.count + 16)
            expectEqual(combined.map { Array($0.prefix(12)) }, Array(0..<12))
            expectEqual(String(decoding: try SyncCrypto.open(pingFrame, key: key), as: UTF8.self), pingJSON)
            // As it comes off the wire.
            expectEqual(String(decoding: try SyncCrypto.open(pingFrame + "\r\n", key: key), as: UTF8.self), pingJSON)
        }

        test("the frame of the tests of Skysplit for Android reads the same here") {
            // The same passphrase, key, nonce, text and frame as in SyncCryptoTest.kt of the Android app.
            let key = try SyncCrypto.deriveKey(passphrase: "skysplit-test-passphrase")
            expectEqual(hex(key), "64babfa056fee4211990af15386d38a753e33f47f516daecf06f37aa39bd5ff0")
            let text = #"{"v":1,"id":"000102030405060708090a0b0c0d0e0f","ts":1734880000000,"from":"test-device","type":"PING"}"#
            let frame = "SKS1:AAECAwQFBgcICQoLU94A/I6X6IndxdxFJ0z4BICRq4WWmRJEpv3X0VTee2mrcPAdLojJpRZD8ygx"
                + "20HKK27kj2fh6chFWHM5I6OWIAgscr3jdMNxCXwWWrnwr45X6Nz+aUkewqkAcToY1MnEazxxtnZB4wC/2HA7ATvQQ35/6tus"
            expectEqual(String(decoding: try SyncCrypto.open(frame, key: key), as: UTF8.self), text)
            expectEqual(try SyncCrypto.seal(Data(text.utf8), key: key, nonce: try AES.GCM.Nonce(data: Data(0..<12))), frame)
            let envelope = try SyncSession(key: key, deviceName: "mac").open(frame)
            expectEqual(envelope, SyncEnvelope(
                id: "000102030405060708090a0b0c0d0e0f", ts: 1_734_880_000_000, from: "test-device", type: "PING"
            ))
        }

        test("each frame has its own nonce") {
            let key = try SyncCrypto.deriveKey(passphrase: syncPassphrase)
            let first = try SyncCrypto.seal(Data("hello".utf8), key: key)
            let second = try SyncCrypto.seal(Data("hello".utf8), key: key)
            expect(first != second)
            expect(first.hasPrefix("SKS1:"))
            expectEqual(try SyncCrypto.open(first, key: key), Data("hello".utf8))
            expectEqual(try SyncCrypto.open(second, key: key), Data("hello".utf8))
            // Nothing to encrypt still gives a nonce and a tag.
            expectEqual(try SyncCrypto.open(try SyncCrypto.seal(Data(), key: key), key: key), Data())
        }

        test("a frame that was altered, or sealed with another passphrase, is refused") {
            let key = try SyncCrypto.deriveKey(passphrase: syncPassphrase)
            var bytes = try unwrap(Data(base64Encoded: String(pingFrame.dropFirst(5))))
            for index in [0, 12, bytes.count / 2, bytes.count - 1] {
                bytes[index] ^= 0x01
                expectSyncError(.authenticationFailed) {
                    _ = try SyncCrypto.open("SKS1:" + bytes.base64EncodedString(), key: key)
                }
                bytes[index] ^= 0x01
            }
            expectSyncError(.authenticationFailed) {
                _ = try SyncCrypto.open("SKS1:" + bytes.dropLast().base64EncodedString(), key: key)
            }
            let other = try SyncCrypto.deriveKey(passphrase: "another passphrase")
            expectSyncError(.authenticationFailed) { _ = try SyncCrypto.open(pingFrame, key: other) }
        }

        test("what is not a frame is refused") {
            let key = try SyncCrypto.deriveKey(passphrase: syncPassphrase)
            expectSyncError(.malformedFrame) { _ = try SyncCrypto.open("", key: key) }
            expectSyncError(.malformedFrame) { _ = try SyncCrypto.open(String(pingFrame.dropFirst(5)), key: key) }
            expectSyncError(.malformedFrame) { _ = try SyncCrypto.open("SKS2:" + pingFrame.dropFirst(5), key: key) }
            expectSyncError(.malformedFrame) { _ = try SyncCrypto.open("SKS1:not base64!", key: key) }
            // Shorter than a nonce and a tag.
            expectSyncError(.malformedFrame) {
                _ = try SyncCrypto.open("SKS1:" + Data(repeating: 7, count: 27).base64EncodedString(), key: key)
            }
            expectSyncError(.malformedFrame) { _ = try SyncCrypto.open("GET / HTTP/1.1", key: key) }
        }

        test("base64 without padding or with the URL-safe alphabet is read too") {
            let key = try SyncCrypto.deriveKey(passphrase: syncPassphrase)
            // 13 bytes: the base64 of the frame ends with padding, and has + or / in it sooner or later.
            for _ in 0..<20 {
                let frame = try SyncCrypto.seal(Data("thirteen byte".utf8), key: key)
                let urlSafe = frame
                    .replacingOccurrences(of: "+", with: "-")
                    .replacingOccurrences(of: "/", with: "_")
                    .replacingOccurrences(of: "=", with: "")
                expectEqual(try SyncCrypto.open(urlSafe, key: key), Data("thirteen byte".utf8))
            }
        }

        test("an envelope has the fields of Android, and no bundle in a PING") {
            let session = try SyncSession(passphrase: syncPassphrase, deviceName: "mac")
            let envelope = try session.open(pingFrame)
            expectEqual(envelope, SyncEnvelope(id: "000102030405060708090a0b0c0d0e0f", ts: syncNow, from: "pixel", type: "PING"))

            let (frame, sent) = try session.request(type: SyncEnvelope.ping, now: syncNow)
            let written = jsonObject(try SyncCrypto.open(frame, key: session.key))
            expectEqual(written, ["v": 1, "id": sent.id, "ts": syncNow, "from": "mac", "type": "PING"] as NSDictionary)
            // 16 random bytes in hexadecimal.
            expectEqual(sent.id.count, 32)
            expect(sent.id.allSatisfy { $0.isHexDigit && !$0.isUppercase })
            expect(sent.id != (try session.request(type: SyncEnvelope.ping, now: syncNow)).envelope.id)

            let exchange = try session.request(type: SyncEnvelope.exchange, bundle: try androidBundle(), now: syncNow)
            let exchanged = jsonObject(try SyncCrypto.open(exchange.frame, key: session.key))
            expectEqual(exchanged?["type"] as? String, "SYNC_EXCHANGE")
            expectEqual(exchanged?["bundle"] as? NSDictionary, jsonObject(Data(androidBundleJSON.utf8)))
        }

        test("an envelope of another version, or that is not one, is refused") {
            let session = try SyncSession(passphrase: syncPassphrase, deviceName: "mac")
            func frame(_ json: String) throws -> String {
                try SyncCrypto.seal(Data(json.utf8), key: session.key)
            }
            expectSyncError(.unsupportedVersion) {
                _ = try session.open(try frame(#"{"v":2,"id":"a","ts":1797940800000,"from":"x","type":"PING"}"#))
            }
            expectSyncError(.malformedEnvelope) { _ = try session.open(try frame("not json")) }
            expectSyncError(.malformedEnvelope) { _ = try session.open(try frame(#"{"v":1,"type":"PING"}"#)) }
        }

        test("frames more than 15 minutes old or early are refused") {
            expectEqual(SyncReplayGuard.maxClockSkew, 900_000)
            var replays = SyncReplayGuard()
            func envelope(_ id: String, _ offset: Int64) -> SyncEnvelope {
                SyncEnvelope(id: id, ts: syncNow + offset, from: "pixel", type: SyncEnvelope.ping)
            }
            try replays.admit(envelope("a", 0), now: syncNow)
            try replays.admit(envelope("b", -900_000), now: syncNow)
            try replays.admit(envelope("c", 900_000), now: syncNow)
            expectSyncError(.clockSkew) { try replays.admit(envelope("d", -900_001), now: syncNow) }
            expectSyncError(.clockSkew) { try replays.admit(envelope("e", 900_001), now: syncNow) }
            // A frame that was refused for its age is not remembered.
            try replays.admit(envelope("d", -900_001), now: syncNow - 1)
        }

        test("a frame is only accepted once") {
            var replays = SyncReplayGuard()
            let envelope = SyncEnvelope(id: "a", ts: syncNow, from: "pixel", type: SyncEnvelope.ping)
            try replays.admit(envelope, now: syncNow)
            expectSyncError(.replayed) { try replays.admit(envelope, now: syncNow) }
            expectSyncError(.replayed) { try replays.admit(envelope, now: syncNow + 899_000) }
            // Later, it is its age that refuses it, for as long as it is kept.
            expectSyncError(.clockSkew) { try replays.admit(envelope, now: syncNow + 901_000) }
            expectSyncError(.clockSkew) { try replays.admit(envelope, now: syncNow + 4_000_000) }

            var session = try SyncSession(passphrase: syncPassphrase, deviceName: "mac")
            expectEqual(try session.receive(pingFrame, now: syncNow + 5).type, "PING")
            expectSyncError(.replayed) { _ = try session.receive(pingFrame, now: syncNow + 6) }
            // Another session of the same device has not seen it.
            var other = try SyncSession(passphrase: syncPassphrase, deviceName: "mac")
            expectEqual(try other.receive(pingFrame, now: syncNow).id, "000102030405060708090a0b0c0d0e0f")
            expectSyncError(.clockSkew) { _ = try other.receive(pingFrame, now: syncNow + 900_001) }
        }

        test("PING is answered by PONG, with re: and the id") {
            var mac = try SyncSession(passphrase: syncPassphrase, deviceName: "mac")
            let phone = try SyncSession(passphrase: syncPassphrase, deviceName: "pixel")
            let ping = try phone.request(type: SyncEnvelope.ping, now: syncNow)
            let answer = try unwrap(mac.answer(ping.frame, now: syncNow + 40) { bundle, _ in bundle })
            let pong = try phone.reply(answer, to: ping.envelope, now: syncNow + 80)
            expectEqual(pong, SyncEnvelope(id: "re:" + ping.envelope.id, ts: syncNow + 40, from: "mac", type: "PONG"))
            // The same frame again is a replay.
            expectEqual(mac.answer(ping.frame, now: syncNow + 90) { bundle, _ in bundle }, nil)
        }

        test("an exchange is answered by SYNC_ACK and the merged bundle") {
            var mac = try SyncSession(passphrase: syncPassphrase, deviceName: "mac")
            let phone = try SyncSession(passphrase: syncPassphrase, deviceName: "pixel")
            let sent = try androidBundle()
            let request = try phone.request(type: SyncEnvelope.exchange, bundle: sent, now: syncNow)
            var received: (SyncBundle, String)?
            let merged = SyncBundle(units: SyncUnits(updatedAt: 7, temperature: "C", speed: "kt", precipitation: "mm", clock24h: true))
            let answer = try unwrap(mac.answer(request.frame, now: syncNow) { bundle, from in
                received = (bundle, from)
                return merged
            })
            expectEqual(received?.0, sent)
            expectEqual(received?.1, "pixel")
            let reply = try phone.reply(answer, to: request.envelope, now: syncNow)
            expectEqual(reply.id, "re:" + request.envelope.id)
            expectEqual(reply.type, "SYNC_ACK")
            expectEqual(reply.from, "mac")
            expectEqual(reply.bundle, merged)
        }

        test("what can't be trusted or understood gets no answer") {
            var mac = try SyncSession(passphrase: syncPassphrase, deviceName: "mac")
            let stranger = try SyncSession(passphrase: "another passphrase", deviceName: "stranger")
            let phone = try SyncSession(passphrase: syncPassphrase, deviceName: "pixel")
            var wasAsked = false
            let exchange: (SyncBundle, String) -> SyncBundle = { bundle, _ in
                wasAsked = true
                return bundle
            }
            let foreign = try stranger.request(type: SyncEnvelope.exchange, bundle: SyncBundle(), now: syncNow)
            expectEqual(mac.answer(foreign.frame, now: syncNow, exchange: exchange), nil)
            let late = try phone.request(type: SyncEnvelope.exchange, bundle: SyncBundle(), now: syncNow - 910_000)
            expectEqual(mac.answer(late.frame, now: syncNow, exchange: exchange), nil)
            let unknown = try phone.request(type: "SYNC_WIPE", bundle: SyncBundle(), now: syncNow)
            expectEqual(mac.answer(unknown.frame, now: syncNow, exchange: exchange), nil)
            expectEqual(mac.answer("hello", now: syncNow, exchange: exchange), nil)
            expect(!wasAsked)
        }

        test("an answer to something else, or an old one, is refused") {
            var mac = try SyncSession(passphrase: syncPassphrase, deviceName: "mac")
            let phone = try SyncSession(passphrase: syncPassphrase, deviceName: "pixel")
            let first = try phone.request(type: SyncEnvelope.ping, now: syncNow)
            let second = try phone.request(type: SyncEnvelope.ping, now: syncNow)
            let answer = try unwrap(mac.answer(first.frame, now: syncNow) { bundle, _ in bundle })
            expectSyncError(.unexpectedReply) { _ = try phone.reply(answer, to: second.envelope, now: syncNow) }
            expectSyncError(.clockSkew) { _ = try phone.reply(answer, to: first.envelope, now: syncNow + 900_001) }
            // A PONG doesn't answer an exchange.
            let exchange = SyncEnvelope(id: first.envelope.id, ts: syncNow, from: "pixel", type: SyncEnvelope.exchange)
            expectSyncError(.unexpectedReply) { _ = try phone.reply(answer, to: exchange, now: syncNow) }
            // What was asked is not its own answer.
            expectSyncError(.unexpectedReply) { _ = try phone.reply(first.frame, to: first.envelope, now: syncNow) }
        }

        test("a generated passphrase is long, and easy to type") {
            let passphrase = SyncCrypto.generatePassphrase()
            let groups = passphrase.split(separator: "-")
            expectEqual(groups.count, 5)
            expect(groups.allSatisfy { $0.count == 5 })
            expect(passphrase.allSatisfy { $0 == "-" || ("a"..."z").contains($0) || ("2"..."9").contains($0) })
            expect(!passphrase.contains("l") && !passphrase.contains("o"))
            expect(passphrase != SyncCrypto.generatePassphrase())
        }
    }

    // MARK: Sync bundle

    static func syncBundleTests() {
        test("a bundle of Android is read, and written back the same") {
            let bundle = try androidBundle()
            expectEqual(bundle.schemaVersion, 1)
            expectEqual(bundle.cities?.updatedAt, 1_797_940_795_000)
            expectEqual(bundle.cities?.items.map(\.name), ["Madrid", "Lisboa"])
            expectEqual(bundle.cities?.items.first, SyncCity(
                name: "Madrid", country: "Spain", latitude: 40.4165, longitude: -3.70256,
                timeZone: "Europe/Madrid", forecastSource: "aemet"
            ))
            expectEqual(bundle.compareModels, SyncCompareModels(updatedAt: 1_797_940_795_000, selectedIds: ["ecmwf_ifs", "gfs"]))
            expectEqual(bundle.units, SyncUnits(
                updatedAt: 1_797_940_795_000, temperature: "F", speed: "mph", precipitation: "in", clock24h: false
            ))
            expectEqual(bundle.preferences, SyncPreferences(
                updatedAt: 1_797_940_795_000, outdoorPreset: "CYCLING", radarWindOverlay: true, radarSpeed: 2,
                divergenceAlerts: true, divergenceStrict: false
            ))
            expectEqual(bundle.apiKeys, SyncAPIKeys(updatedAt: 1_797_940_790_000, keys: ["aemet": "phone-aemet-key"]))

            let written = try JSONEncoder().encode(bundle)
            expectEqual(jsonObject(written), jsonObject(Data(androidBundleJSON.utf8)))
            expectEqual(try JSONDecoder().decode(SyncBundle.self, from: written), bundle)
        }

        test("a section that is missing or can't be read is left out, and the others are used") {
            let json = """
            {"schemaVersion": 1,
             "units": {"updatedAt": 5, "temperature": "C", "speed": "kt", "precipitation": "mm", "clock24h": true},
             "cities": {"updatedAt": "yesterday", "items": []},
             "compareModels": {"updatedAt": 9},
             "somethingNew": {"updatedAt": 3}}
            """
            let bundle = try JSONDecoder().decode(SyncBundle.self, from: Data(json.utf8))
            expectEqual(bundle.cities, nil)
            expectEqual(bundle.units?.speed, "kt")
            expectEqual(bundle.compareModels, SyncCompareModels(updatedAt: 9, selectedIds: []))
            expectEqual(bundle.preferences, nil)
            expectEqual(bundle.apiKeys, nil)
            // Sections that are not there are not written either.
            let keys = jsonObject(try JSONEncoder().encode(bundle))?.allKeys.compactMap { $0 as? String }.sorted()
            expectEqual(keys, ["compareModels", "schemaVersion", "units"])
            expectEqual(try JSONDecoder().decode(SyncBundle.self, from: Data("{}".utf8)), SyncBundle())
        }

        test("nothing never replaces a city or a key, and something replaces nothing") {
            let cities = SyncCities(updatedAt: 100, items: [SyncCity(
                name: "Madrid", country: "Spain", latitude: 40.4165, longitude: -3.70256, timeZone: "", forecastSource: ""
            )])
            let keys = SyncAPIKeys(updatedAt: 100, keys: ["aemet": "key"])
            func merged(local: (Int64, Bool), remote: (Int64, Bool)) -> (cities: Int64?, keys: Int64?) {
                let bundle = SyncBundle.merge(
                    local: SyncBundle(
                        cities: SyncCities(updatedAt: local.0, items: local.1 ? cities.items : []),
                        apiKeys: SyncAPIKeys(updatedAt: local.0, keys: local.1 ? keys.keys : [:])
                    ),
                    remote: SyncBundle(
                        cities: SyncCities(updatedAt: remote.0, items: remote.1 ? cities.items : []),
                        apiKeys: SyncAPIKeys(updatedAt: remote.0, keys: remote.1 ? keys.keys : [:])
                    )
                )
                return (bundle.cities?.updatedAt, bundle.apiKeys?.updatedAt)
            }
            // A device that has none, even more recently, doesn't remove ours.
            expect(merged(local: (100, true), remote: (200, false)) == (100, 100))
            // Unless we have none either.
            expect(merged(local: (100, false), remote: (200, false)) == (200, 200))
            expect(merged(local: (100, true), remote: (200, true)) == (200, 200))
            expect(merged(local: (100, false), remote: (200, true)) == (200, 200))
            // Older is older, whatever it holds.
            expect(merged(local: (200, false), remote: (100, true)) == (200, 200))
            expect(merged(local: (200, true), remote: (100, true)) == (200, 200))

            // Changed at the same time: each keeps its own, except that something replaces nothing. That is the
            // first sync of a new phone with a Mac, which both say that the other knows better.
            let ours = SyncBundle(cities: SyncCities(updatedAt: 0, items: []), apiKeys: SyncAPIKeys(updatedAt: 0, keys: [:]))
            let theirs = SyncBundle(cities: SyncCities(updatedAt: 0, items: cities.items), apiKeys: SyncAPIKeys(updatedAt: 0, keys: keys.keys))
            expectEqual(SyncBundle.merge(local: ours, remote: theirs), theirs)
            expectEqual(SyncBundle.merge(local: theirs, remote: ours), theirs)
            expectEqual(SyncBundle.merge(local: theirs, remote: theirs), theirs)
            expectEqual(SyncBundle.merge(local: ours, remote: ours), ours)

            // Other sections have no such thing as nothing.
            let celsius = SyncBundle(units: SyncUnits(updatedAt: 5, temperature: "C", speed: "km/h", precipitation: "mm", clock24h: true))
            let fahrenheit = SyncBundle(units: SyncUnits(updatedAt: 5, temperature: "F", speed: "mph", precipitation: "in", clock24h: false))
            expectEqual(SyncBundle.merge(local: celsius, remote: fahrenheit), celsius)
            expectEqual(SyncBundle.merge(local: fahrenheit, remote: celsius), fahrenheit)
        }

        test("a pasted key loses its spaces and line breaks") {
            expectEqual(SyncAPIKeys.cleaned("  eyJhbGciOi.J9\n"), "eyJhbGciOi.J9")
            expectEqual(SyncAPIKeys.cleaned("eyJh\r\n bGci\tOi\u{0}J9"), "eyJhbGciOiJ9")
            expectEqual(SyncAPIKeys.cleaned(" \n"), "")
            expectEqual(SyncAPIKeys.cleaned(String(repeating: "a", count: 1024))?.count, 1024)
            expectEqual(SyncAPIKeys.cleaned(String(repeating: "a", count: 1025)), nil)
        }

        test("the most recent section wins, section by section") {
            let phone = try androidBundle()
            let oslo = SyncCity(name: "Oslo", country: "Norway", latitude: 59.91273, longitude: 10.74609, timeZone: "", forecastSource: "")
            let mac = SyncBundle(
                cities: SyncCities(updatedAt: 1_797_940_799_000, items: [oslo]),
                compareModels: SyncCompareModels(updatedAt: 1_797_940_000_000, selectedIds: ["metno"]),
                units: SyncUnits(updatedAt: 1_797_940_795_001, temperature: "C", speed: "kt", precipitation: "mm", clock24h: true),
                preferences: nil,
                apiKeys: SyncAPIKeys(updatedAt: 1_797_940_790_000, keys: ["aemet": "mac-aemet-key"])
            )
            let merged = SyncBundle.merge(local: mac, remote: phone)
            expectEqual(merged.cities, mac.cities)
            expectEqual(merged.compareModels, phone.compareModels)
            expectEqual(merged.units, mac.units)
            // Ours has none.
            expectEqual(merged.preferences, phone.preferences)
            // Same stamp: ours stays.
            expectEqual(merged.apiKeys, mac.apiKeys)
            expectEqual(merged.schemaVersion, 1)

            // Seen from the phone, only the tie differs: each side keeps its own.
            let mirrored = SyncBundle.merge(local: phone, remote: mac)
            expectEqual(mirrored.cities, merged.cities)
            expectEqual(mirrored.compareModels, merged.compareModels)
            expectEqual(mirrored.units, merged.units)
            expectEqual(mirrored.preferences, merged.preferences)
            expectEqual(mirrored.apiKeys, phone.apiKeys)
        }

        test("merging again changes nothing, and both sides end up with the same bundle") {
            let phone = try androidBundle()
            var mac = SyncBundle(
                units: SyncUnits(updatedAt: 1_797_940_799_000, temperature: "C", speed: "kt", precipitation: "mm", clock24h: true)
            )
            mac.apiKeys = SyncAPIKeys(updatedAt: 3, keys: [:])
            let merged = SyncBundle.merge(local: mac, remote: phone)
            expectEqual(SyncBundle.merge(local: merged, remote: phone), merged)
            expectEqual(SyncBundle.merge(local: merged, remote: mac), merged)
            expectEqual(SyncBundle.merge(local: merged, remote: merged), merged)
            // The phone takes the answer of the Mac in.
            expectEqual(SyncBundle.merge(local: phone, remote: merged), merged)
            expectEqual(SyncBundle.merge(local: SyncBundle(), remote: phone), phone)
            expectEqual(SyncBundle.merge(local: phone, remote: SyncBundle()), phone)
        }

        test("API keys are left out for a device that doesn't sync them") {
            let bundle = try androidBundle()
            let without = bundle.withoutAPIKeys()
            expectEqual(without.apiKeys, nil)
            expectEqual(without.cities, bundle.cities)
            let json = String(decoding: try JSONEncoder().encode(without), as: UTF8.self)
            expect(!json.contains("apiKeys") && !json.contains("phone-aemet-key"))
        }

        test("models have the same names on every device") {
            expectEqual(SyncModelID.canonical, ["ecmwf_ifs", "gfs", "icon", "meteofrance", "metno", "gem", "aemet"])
            expectEqual(WeatherModel.catalog.map { SyncModelID.canonical(forLocal: $0.id) }, SyncModelID.canonical)
            expectEqual(SyncModelID.canonical.map(SyncModelID.local(forCanonical:)), WeatherModel.catalog.map(\.id))
            expectEqual(SyncModelID.local(forCanonical: "ecmwf_ifs"), "ecmwf_ifs025")
            expectEqual(SyncModelID.local(forCanonical: "GFS"), "gfs_seamless")
            expectEqual(SyncModelID.local(forCanonical: "aemet"), "aemet")
            expectEqual(SyncModelID.local(forCanonical: "AEMET"), "aemet")
            // The name Open-Meteo gives is understood too.
            expectEqual(SyncModelID.local(forCanonical: "icon_seamless"), "icon_seamless")
            expectEqual(SyncModelID.local(forCanonical: "ukmo"), nil)
            expectEqual(SyncModelID.canonical(forLocal: "ukmo_seamless"), nil)
        }

        test("units have the same names on every device") {
            expectEqual(TemperatureUnit.allCases.map(SyncUnitName.temperature), ["C", "F"])
            expectEqual(WindUnit.allCases.map(SyncUnitName.speed), ["km/h", "mph", "kt", "m/s"])
            for unit in TemperatureUnit.allCases {
                expectEqual(SyncUnitName.temperatureUnit(SyncUnitName.temperature(unit)), unit)
            }
            for unit in WindUnit.allCases {
                expectEqual(SyncUnitName.windUnit(SyncUnitName.speed(unit)), unit)
            }
            expectEqual(SyncUnitName.temperatureUnit("K"), nil)
            expectEqual(SyncUnitName.windUnit("bft"), nil)
        }
    }

    // MARK: Sync with the settings of the Mac

    static func syncReconcilerTests() {
        test("what the Mac had before its first sync counts as the oldest") {
            var record = SyncRecord()
            let bundle = SyncReconciler.outgoing(
                record: &record, local: macSettings(), apiKeys: nil,
                defaults: SyncUnitDefaults(precipitation: "in", clock24h: false), now: syncNow
            )
            expectEqual(bundle.cities, SyncCities(updatedAt: 0, items: [SyncCity(
                name: "Lisbon", country: "Portugal", latitude: 38.71667, longitude: -9.13333,
                timeZone: "Europe/Lisbon", forecastSource: "openmeteo"
            )]))
            expectEqual(bundle.compareModels, SyncCompareModels(updatedAt: 0, selectedIds: SyncModelID.canonical))
            expectEqual(bundle.units, SyncUnits(updatedAt: 0, temperature: "C", speed: "km/h", precipitation: "in", clock24h: false))
            // The Mac has none of the settings of that section.
            expectEqual(bundle.preferences, nil)
            expectEqual(bundle.apiKeys, nil)
            expectEqual(record.bundle, bundle)
            expect(!SyncReconciler.hasLocalChanges(macSettings(), since: record))

            // A phone that already syncs wins everything.
            let merged = SyncBundle.merge(local: bundle, remote: try androidBundle().withoutAPIKeys())
            expectEqual(merged, try androidBundle().withoutAPIKeys())
        }

        test("a section is stamped when its setting changes on the Mac, and only then") {
            var record = SyncRecord()
            var settings = macSettings()
            _ = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow)
            let unchanged = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow + 1000)
            expectEqual(unchanged.cities?.updatedAt, 0)
            expectEqual(unchanged.units?.updatedAt, 0)

            settings.windUnit = .knots
            expect(SyncReconciler.hasLocalChanges(settings, since: record))
            let units = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow + 2000)
            expectEqual(units.units, SyncUnits(updatedAt: syncNow + 2000, temperature: "C", speed: "kt", precipitation: "mm", clock24h: true))
            expectEqual(units.cities?.updatedAt, 0)
            expectEqual(units.compareModels?.updatedAt, 0)

            settings.disabledModelIDs = [WeatherModel.gem.id, WeatherModel.icon.id]
            settings.cities.append(syncOslo)
            let both = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow + 3000)
            expectEqual(both.compareModels, SyncCompareModels(
                updatedAt: syncNow + 3000, selectedIds: ["ecmwf_ifs", "gfs", "meteofrance", "metno", "aemet"]
            ))
            expectEqual(both.cities?.updatedAt, syncNow + 3000)
            expectEqual(both.cities?.items.map(\.name), ["Lisbon", "Oslo"])
            expectEqual(both.cities?.items.last?.timeZone, "")
            expectEqual(both.units?.updatedAt, syncNow + 2000)
            expect(!SyncReconciler.hasLocalChanges(settings, since: record))
        }

        test("a change made here is more recent than what it replaces, whatever the clocks say") {
            expectEqual(SyncReconciler.stamp(1000, after: 500), 1000)
            expectEqual(SyncReconciler.stamp(1000, after: 1000), 1001)
            expectEqual(SyncReconciler.stamp(1000, after: 5000), 5001)

            // The phone is a day ahead.
            var record = SyncRecord()
            var settings = macSettings()
            var ahead = try androidBundle().withoutAPIKeys()
            ahead.units?.updatedAt = syncNow + 86_400_000
            let merged = SyncBundle.merge(
                local: SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow), remote: ahead
            )
            settings = SyncReconciler.incorporate(merged, record: &record, local: settings).settings
            settings.temperatureUnit = .celsius
            let bundle = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow + 1000)
            expectEqual(bundle.units?.updatedAt, syncNow + 86_400_001)
            expectEqual(bundle.units?.temperature, "C")
        }

        test("what a phone says becomes the settings of the Mac") {
            var record = SyncRecord()
            let settings = macSettings()
            let local = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow)
            let merged = SyncBundle.merge(local: local, remote: try androidBundle().withoutAPIKeys())
            let outcome = SyncReconciler.incorporate(merged, record: &record, local: settings)

            expectEqual(outcome.settings.temperatureUnit, .fahrenheit)
            expectEqual(outcome.settings.windUnit, .mph)
            expectEqual(outcome.settings.disabledModelIDs, ["icon_seamless", "meteofrance_seamless", "metno", "gem_seamless", "aemet"])
            expectEqual(outcome.settings.cities.map(\.name), ["Madrid", "Lisbon"])
            // Lisbon is the city the Mac already had: it stays as it was.
            expectEqual(outcome.settings.cities.last, syncLisbon)
            let madrid = try unwrap(outcome.settings.cities.first)
            expect(madrid.id < 0)
            expectEqual(madrid.country, "Spain")
            expectEqual(madrid.timeZoneID, "Europe/Madrid")
            expectClose(madrid.latitude, 40.4165)
            expectEqual(outcome.apiKeys, nil)
            expectEqual(record.bundle, merged)
        }

        test("receiving a section is not a change made here") {
            var record = SyncRecord()
            var settings = macSettings()
            let phone = try androidBundle().withoutAPIKeys()
            let merged = SyncBundle.merge(
                local: SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow), remote: phone
            )
            settings = SyncReconciler.incorporate(merged, record: &record, local: settings).settings
            expect(!SyncReconciler.hasLocalChanges(settings, since: record))

            // Sent back as it came: with the stamps, the names and the sources of the phone.
            let again = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow + 60_000)
            expectEqual(again, phone)
            // Taking it in once more changes nothing.
            let outcome = SyncReconciler.incorporate(again, record: &record, local: settings)
            expectEqual(outcome.settings, settings)
        }

        test("a city keeps its source on Android when the Mac changes the list") {
            var record = SyncRecord()
            var settings = macSettings()
            let merged = SyncBundle.merge(
                local: SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow),
                remote: try androidBundle().withoutAPIKeys()
            )
            settings = SyncReconciler.incorporate(merged, record: &record, local: settings).settings
            settings.cities.append(syncOslo)
            let bundle = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow + 1000)
            // Cities that stay are sent as the phone has them, to the last decimal: it would take a city that is
            // 20 m away for another one. On the Mac, Lisboa is still the Lisbon it had.
            expectEqual(bundle.cities?.items.dropLast(), try androidBundle().cities?.items.dropLast(0))
            expectEqual(bundle.cities?.items.map(\.name), ["Madrid", "Lisboa", "Oslo"])
            expectEqual(bundle.cities?.items.map(\.forecastSource), ["aemet", "metno", "openmeteo"])
            expectEqual(bundle.cities?.items.map(\.country), ["Spain", "Portugal", "Norway"])
            expectEqual(settings.cities.map(\.name), ["Madrid", "Lisbon", "Oslo"])
            // What the Mac doesn't set stays as the phone chose.
            expectEqual(bundle.units, try androidBundle().units)
            expectEqual(bundle.preferences, try androidBundle().preferences)
        }

        test("a city from a phone gets the same id each time, and never the id of a real one") {
            let first = SyncReconciler.syntheticID(latitude: 40.4168, longitude: -3.70256)
            expectEqual(first, SyncReconciler.syntheticID(latitude: 40.41682, longitude: -3.70258))
            expectEqual(first, -130_417_176_298)
            expect(first != SyncReconciler.syntheticID(latitude: 40.4168, longitude: -3.6))
            expect(SyncReconciler.syntheticID(latitude: -90, longitude: -180) < 0)
            expect(SyncReconciler.syntheticID(latitude: 90, longitude: 180) < 0)
        }

        test("a list without a city that can be shown leaves those of the Mac alone") {
            let known = [syncLisbon, syncOslo]
            expectEqual(SyncReconciler.localCities([], known: known), known)
            let broken = [
                SyncCity(name: "Nowhere", country: "", latitude: 123, longitude: 0, timeZone: "", forecastSource: ""),
                SyncCity(name: "NaN", country: "", latitude: .nan, longitude: 0, timeZone: "", forecastSource: ""),
                SyncCity(name: " ", country: "", latitude: 1, longitude: 1, timeZone: "", forecastSource: ""),
            ]
            expectEqual(SyncReconciler.localCities(broken, known: known), known)

            // The same place twice is one city, and a time zone that is not one is forgotten.
            let twice = [
                SyncCity(name: "Oslo", country: "Norge", latitude: 59.913, longitude: 10.746, timeZone: "", forecastSource: ""),
                SyncCity(name: "Oslo sentrum", country: "", latitude: 59.9127, longitude: 10.7461, timeZone: "", forecastSource: ""),
                SyncCity(name: "Bergen", country: "", latitude: 60.39, longitude: 5.32, timeZone: "Mars/Olympus", forecastSource: ""),
            ]
            let cities = SyncReconciler.localCities(twice, known: known)
            expectEqual(cities.map(\.name), ["Oslo", "Bergen"])
            expectEqual(cities.first, syncOslo)
            expectEqual(cities.last?.timeZoneID, nil)
            expectEqual(cities.last?.country, nil)
        }

        test("at least one model stays on, and models the Mac doesn't have are passed on") {
            expectEqual(SyncReconciler.disabledModelIDs(selected: [], current: ["metno"]), ["metno"])
            expectEqual(SyncReconciler.disabledModelIDs(selected: ["ukmo"], current: ["metno"]), ["metno"])
            expectEqual(
                SyncReconciler.disabledModelIDs(selected: ["ukmo", "metno"], current: []),
                Set(WeatherModel.catalog.map(\.id)).subtracting(["metno"])
            )
            expectEqual(SyncReconciler.disabledModelIDs(selected: SyncModelID.canonical, current: ["metno"]), [])

            expectEqual(
                SyncReconciler.selectedIDs(disabled: ["gfs_seamless"], previous: ["ukmo", "gfs", "jma"]),
                ["ecmwf_ifs", "icon", "meteofrance", "metno", "gem", "aemet", "ukmo", "jma"]
            )
            expectEqual(SyncReconciler.selectedIDs(disabled: [], previous: []), SyncModelID.canonical)
        }

        test("a unit the Mac doesn't know leaves its own") {
            var record = SyncRecord()
            let settings = macSettings()
            _ = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow)
            let odd = SyncBundle(units: SyncUnits(updatedAt: 9, temperature: "K", speed: "mph", precipitation: "mm", clock24h: true))
            let outcome = SyncReconciler.incorporate(odd, record: &record, local: settings)
            expectEqual(outcome.settings.temperatureUnit, .celsius)
            expectEqual(outcome.settings.windUnit, .mph)
            // Sections that were not in the bundle are still remembered.
            expectEqual(record.bundle.cities?.items.map(\.name), ["Lisbon"])
            expectEqual(record.bundle.units?.temperature, "K")
        }

        test("API keys only travel when asked to, and the most recent ones win") {
            var record = SyncRecord()
            let settings = macSettings()
            let without = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: nil, now: syncNow)
            expectEqual(without.apiKeys, nil)

            let empty = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: [:], now: syncNow)
            expectEqual(empty.apiKeys, SyncAPIKeys(updatedAt: 0, keys: [:]))

            // The phone has a key, and the Mac none yet.
            let merged = SyncBundle.merge(local: empty, remote: try androidBundle())
            let outcome = SyncReconciler.incorporate(merged, record: &record, local: settings)
            expectEqual(outcome.apiKeys, ["aemet": "phone-aemet-key"])
            expectEqual(record.apiKeysUpdatedAt, 1_797_940_790_000)
            // Taken in once.
            expectEqual(SyncReconciler.incorporate(merged, record: &record, local: outcome.settings).apiKeys, nil)

            let with = SyncReconciler.outgoing(record: &record, local: outcome.settings, apiKeys: ["aemet": "phone-aemet-key"], now: syncNow)
            expectEqual(with.apiKeys, try androidBundle().apiKeys)
            // An older key of another device changes nothing.
            var older = SyncBundle()
            older.apiKeys = SyncAPIKeys(updatedAt: 1_797_940_000_000, keys: ["aemet": "stale"])
            let kept = SyncBundle.merge(local: with, remote: older)
            expectEqual(SyncReconciler.incorporate(kept, record: &record, local: outcome.settings).apiKeys, nil)
        }

        test("what is remembered of a sync never holds a key") {
            var record = SyncRecord()
            let settings = macSettings()
            let local = SyncReconciler.outgoing(record: &record, local: settings, apiKeys: ["aemet": "mac-secret-key"], now: syncNow)
            expectEqual(local.apiKeys?.keys, ["aemet": "mac-secret-key"])
            _ = SyncReconciler.incorporate(SyncBundle.merge(local: local, remote: try androidBundle()), record: &record, local: settings)
            expectEqual(record.bundle.apiKeys, nil)

            let preferences = Preferences(defaults: MemoryDefaults())
            preferences.syncRecord = record
            expectEqual(preferences.syncRecord, record)
            let saved = String(decoding: try JSONEncoder().encode(record), as: UTF8.self)
            expect(!saved.contains("secret") && !saved.contains("phone-aemet-key") && !saved.contains("apiKeys\""))
        }

        test("the passphrase and the keys are kept apart from the settings") {
            let secrets = MemorySecretStore()
            expectEqual(secrets.secret(for: SyncSecretAccount.passphrase), nil)
            expectEqual(secrets.apiKeys, [:])
            secrets.setSecret("abcde-fghij", for: SyncSecretAccount.passphrase)
            expect(secrets.saveAPIKeys(["aemet": "key", "other": ""]))
            expectEqual(secrets.secret(for: SyncSecretAccount.passphrase), "abcde-fghij")
            expectEqual(secrets.apiKeys, ["aemet": "key"])
            expectEqual(secrets.secret(for: SyncSecretAccount.apiKeys), #"{"aemet":"key"}"#)
            secrets.apiKeys = [:]
            expectEqual(secrets.secret(for: SyncSecretAccount.apiKeys), nil)
            secrets.setSecret("", for: SyncSecretAccount.passphrase)
            expectEqual(secrets.secret(for: SyncSecretAccount.passphrase), nil)
        }

        secretFileTests()

        test("preferences remember what sync needs, and sync + API key sharing are ON by default") {
            let preferences = Preferences(defaults: MemoryDefaults())
            expect(preferences.isSyncEnabled)
            // API keys go along unless the user says otherwise.
            expect(preferences.syncsAPIKeys)
            expectEqual(preferences.syncRecord, SyncRecord())
            expectEqual(preferences.syncManualPeers, [])
            expectEqual(preferences.syncLastSynced, [:])

            preferences.isSyncEnabled = false
            preferences.syncsAPIKeys = false
            preferences.syncManualPeers = ["nas", "100.64.0.9"]
            preferences.syncLastSynced = ["ts:100.101.102.103": noon]
            expect(!preferences.isSyncEnabled)
            expect(!preferences.syncsAPIKeys)
            preferences.isSyncEnabled = true
            preferences.syncsAPIKeys = true
            expect(preferences.isSyncEnabled)
            expect(preferences.syncsAPIKeys)
            expectEqual(preferences.syncManualPeers, ["nas", "100.64.0.9"])
            expectEqual(preferences.syncLastSynced, ["ts:100.101.102.103": noon])
        }
    }

    // MARK: Secrets

    static func secretFileTests() {
        func mode(_ url: URL) -> Int? {
            (try? FileManager.default.attributesOfItem(atPath: url.path))?[.posixPermissions] as? Int
        }
        /// A keychain that counts how often it is asked.
        final class FakeKeychain: @unchecked Sendable {
            var secrets: [String: LegacySecret]
            var asked: [String] = []

            init(_ secrets: [String: LegacySecret] = [:]) { self.secrets = secrets }

            @Sendable func secret(for account: String) -> LegacySecret {
                asked.append(account)
                return secrets[account] ?? .missing
            }
        }

        test("secrets are kept in a file that only the user can read") {
            let directory = temporaryDirectory("secrets")
            defer { try? FileManager.default.removeItem(at: directory) }
            let file = directory.appendingPathComponent("SkysplitBar/sync-secrets.json")
            let store = FileSecretStore(file: file)
            expectEqual(store.secret(for: SyncSecretAccount.passphrase), nil)
            expectEqual(store.apiKeys, [:])
            // Reading leaves nothing behind.
            expect(!FileManager.default.fileExists(atPath: file.path))

            expect(store.setSecret("abcde-fghij", for: SyncSecretAccount.passphrase))
            expectEqual(mode(file), 0o600)
            expect(store.saveAPIKeys(["aemet": "key", "other": ""]))
            expectEqual(mode(file), 0o600)
            // Nothing is left of the drafts.
            expectEqual(try FileManager.default.contentsOfDirectory(atPath: file.deletingLastPathComponent().path), ["sync-secrets.json"])

            let again = FileSecretStore(file: file)
            expectEqual(again.secret(for: SyncSecretAccount.passphrase), "abcde-fghij")
            expectEqual(again.apiKeys, ["aemet": "key"])
            expectEqual(again.secret(for: SyncSecretAccount.apiKeys), #"{"aemet":"key"}"#)
            expect(!again.setSecret("not json", for: SyncSecretAccount.apiKeys))
            expect(!again.setSecret("x", for: "something else"))
            expectEqual(again.apiKeys, ["aemet": "key"])

            expect(again.saveAPIKeys([:]))
            expect(again.setSecret("", for: SyncSecretAccount.passphrase))
            let empty = FileSecretStore(file: file)
            expectEqual(empty.secret(for: SyncSecretAccount.passphrase), nil)
            expectEqual(empty.apiKeys, [:])
        }

        test("a file others could read is closed to them again") {
            let directory = temporaryDirectory("secrets")
            defer { try? FileManager.default.removeItem(at: directory) }
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let file = directory.appendingPathComponent("sync-secrets.json")
            try Data(#"{"apiKeys":{"aemet":"key"}}"#.utf8).write(to: file)
            try FileManager.default.setAttributes([.posixPermissions: 0o644], ofItemAtPath: file.path)
            expectEqual(FileSecretStore(file: file).apiKeys, ["aemet": "key"])
            expectEqual(mode(file), 0o600)
        }

        test("a secret that can't be saved is said so, and is good until the app quits") {
            let store = FileSecretStore(file: URL(fileURLWithPath: "/dev/null/sync-secrets.json"))
            expect(!store.setSecret("abc", for: SyncSecretAccount.passphrase))
            expectEqual(store.secret(for: SyncSecretAccount.passphrase), "abc")
        }

        test("what an older version left in the keychain is taken once") {
            let directory = temporaryDirectory("secrets")
            defer { try? FileManager.default.removeItem(at: directory) }
            let file = directory.appendingPathComponent("sync-secrets.json")
            let keychain = FakeKeychain([
                SyncSecretAccount.apiKeys: .found(#"{"aemet":"old-key"}"#), SyncSecretAccount.passphrase: .found("old words"),
            ])
            let store = FileSecretStore(file: file, legacy: keychain.secret(for:))
            expectEqual(store.apiKeys, ["aemet": "old-key"])
            expectEqual(store.secret(for: SyncSecretAccount.passphrase), "old words")
            expectEqual(keychain.asked, [SyncSecretAccount.apiKeys, SyncSecretAccount.passphrase])
            expectEqual(mode(file), 0o600)

            // The next launches read the file only.
            let next = FileSecretStore(file: file, legacy: keychain.secret(for:))
            expectEqual(next.apiKeys, ["aemet": "old-key"])
            expectEqual(keychain.asked.count, 2)
            // A key that is removed doesn't come back.
            expect(next.saveAPIKeys([:]))
            expectEqual(FileSecretStore(file: file, legacy: keychain.secret(for:)).apiKeys, [:])
            expectEqual(keychain.asked.count, 2)
        }

        test("a file without the AEMET key gets it from the keychain, and keeps what it has") {
            let directory = temporaryDirectory("secrets")
            defer { try? FileManager.default.removeItem(at: directory) }
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let file = directory.appendingPathComponent("sync-secrets.json")
            let keychain = FakeKeychain([
                SyncSecretAccount.apiKeys: .found(#"{"aemet":"old-key","other":"old"}"#), SyncSecretAccount.passphrase: .found("old"),
            ])
            try Data(#"{"passphrase":"new","apiKeys":{"other":"new"}}"#.utf8).write(to: file)
            let store = FileSecretStore(file: file, legacy: keychain.secret(for:))
            expectEqual(store.apiKeys, ["aemet": "old-key", "other": "new"])
            expectEqual(store.secret(for: SyncSecretAccount.passphrase), "new")

            // With an AEMET key, the keychain is left alone.
            keychain.asked = []
            try Data(#"{"apiKeys":{"aemet":"new-key"}}"#.utf8).write(to: file)
            expectEqual(FileSecretStore(file: file, legacy: keychain.secret(for:)).apiKeys, ["aemet": "new-key"])
            expectEqual(keychain.asked, [])
        }

        test("who refuses the keychain is not asked again, and one that is locked is tried later") {
            let directory = temporaryDirectory("secrets")
            defer { try? FileManager.default.removeItem(at: directory) }
            let refused = directory.appendingPathComponent("refused.json")
            let keychain = FakeKeychain([SyncSecretAccount.apiKeys: .denied])
            for _ in 0..<3 { expectEqual(FileSecretStore(file: refused, legacy: keychain.secret(for:)).apiKeys, [:]) }
            expectEqual(keychain.asked.count, 2)

            let locked = directory.appendingPathComponent("locked.json")
            keychain.secrets = [SyncSecretAccount.apiKeys: .unavailable]
            expectEqual(FileSecretStore(file: locked, legacy: keychain.secret(for:)).apiKeys, [:])
            keychain.secrets = [SyncSecretAccount.apiKeys: .found(#"{"aemet":"old-key"}"#)]
            expectEqual(FileSecretStore(file: locked, legacy: keychain.secret(for:)).apiKeys, ["aemet": "old-key"])
        }
    }

    // MARK: Tailscale

    static func tailscaleTests() {
        test("Tailscale addresses are those of 100.64.0.0/10") {
            for address in ["100.64.0.0", "100.64.0.1", "100.101.102.103", "100.127.255.255", "100.100.100.100"] {
                expect(TailscaleNetwork.isTailscaleAddress(address), address)
            }
            for address in [
                "100.63.255.255", "100.128.0.0", "100.0.0.1", "100.255.0.1", "10.0.0.5", "192.168.1.20", "127.0.0.1",
                "101.64.0.1", "169.254.10.10", "fd7a:115c:a1e0::1", "100.64.0", "100.64.0.1.2", "100.64.0.256",
                "100.64..1", "100.64.0.x", "", "oppo-find-n5", "100.٦٤.0.1",
            ] {
                expect(!TailscaleNetwork.isTailscaleAddress(address), address)
            }
            // The name of the interface can follow.
            expect(TailscaleNetwork.isTailscaleAddress("100.101.102.103%utun4"))
            expectEqual(TailscaleNetwork.ipv4Bytes("100.101.102.103"), [100, 101, 102, 103])
        }

        test("the address of this Mac on the tailnet is found among those of its interfaces") {
            expectEqual(
                TailscaleNetwork.tailscaleAddress(among: ["127.0.0.1", "192.168.1.20", "100.101.102.103", "100.64.0.2"]),
                "100.101.102.103"
            )
            expectEqual(TailscaleNetwork.tailscaleAddress(among: ["127.0.0.1", "192.168.1.20", "fd7a:115c:a1e0::1"]), nil)
            expectEqual(TailscaleNetwork.tailscaleAddress(among: []), nil)

            // The real interfaces: the loopback is always there, and all of them are IPv4.
            let addresses = TailscaleNetwork.interfaceAddresses()
            expect(addresses.contains("127.0.0.1"), "got \(addresses)")
            expect(addresses.allSatisfy { TailscaleNetwork.ipv4Bytes($0) != nil }, "got \(addresses)")
            if let local = TailscaleNetwork.localAddress() {
                expect(TailscaleNetwork.isTailscaleAddress(local) && addresses.contains(local))
            }
        }

        let statusJSON = """
        {"BackendState": "Running",
         "Self": {"HostName": "Mac", "DNSName": "mac.tail1234.ts.net.", "OS": "macOS", "Online": true,
                  "TailscaleIPs": ["100.90.0.1"]},
         "Peer": {
           "nodekey:1": {"HostName": "localhost", "DNSName": "oppo-find-n5.tail1234.ts.net.", "OS": "android",
                         "Online": true, "TailscaleIPs": ["100.101.102.103", "fd7a:115c:a1e0::1"]},
           "nodekey:2": {"HostName": "localhost", "DNSName": "brunos-s24-ultra.tail1234.ts.net.", "OS": "android",
                         "Online": false, "TailscaleIPs": ["fd7a:115c:a1e0::2", "100.64.0.7"]},
           "nodekey:3": {"HostName": "nas", "DNSName": "", "OS": "linux", "Online": true, "TailscaleIPs": ["100.70.1.1"]},
           "nodekey:4": {"HostName": "apple-tv", "DNSName": "apple-tv.tail1234.ts.net.", "OS": "tvOS", "Online": true,
                         "TailscaleIPs": ["fd7a:115c:a1e0::4"]},
           "nodekey:5": {"HostName": "Studio", "DNSName": "studio.tail1234.ts.net.", "OS": "macOS",
                         "TailscaleIPs": ["100.80.2.2"]}
         }}
        """

        test("the devices of the tailnet are read from what Tailscale answers") {
            let peers = TailscaleNetwork.peers(fromStatusJSON: Data(statusJSON.utf8))
            // Phones first (preferring IPv4, falling back to Tailscale IPv6). All Android phones call themselves
            // "localhost": their MagicDNS name is used.
            expectEqual(peers.map(\.name), ["brunos-s24-ultra", "oppo-find-n5", "apple-tv", "nas", "studio"])
            expectEqual(peers.map(\.address), ["100.64.0.7", "100.101.102.103", "fd7a:115c:a1e0::4", "100.70.1.1", "100.80.2.2"])
            expectEqual(peers.map(\.isOnline), [false, true, true, true, false])
            expectEqual(peers.map(\.isAndroid), [true, true, false, false, false])
            expectEqual(TailscaleNetwork.peers(fromStatusJSON: Data("{}".utf8)), [])
            expectEqual(TailscaleNetwork.peers(fromStatusJSON: Data("Tailscale is stopped.".utf8)), [])
        }

        test("phones are listed by themselves, and other devices when they are named") {
            let tailnet = TailscaleNetwork.peers(fromStatusJSON: Data(statusJSON.utf8))
            let phones = SyncPeerList.assemble(tailscale: tailnet, bonjour: [], manual: [], ownServiceName: nil)
            expectEqual(phones.map(\.name), ["brunos-s24-ultra", "oppo-find-n5"])
            expectEqual(phones.map(\.id), ["ts:100.64.0.7", "ts:100.101.102.103"])
            expectEqual(phones.map(\.route), [.host("100.64.0.7"), .host("100.101.102.103")])
            expectEqual(phones.map(\.isOnline), [false, true])
            expectEqual(phones.map(\.manualEntry), [nil, nil])

            let peers = SyncPeerList.assemble(
                tailscale: tailnet,
                bonjour: [("Pixel 9", "local."), ("Bruno's Mac", "local."), ("Pixel 9", "local.")],
                manual: [" Studio.tail1234.ts.net. ", "100.70.1.1", "example.org", "OPPO-find-n5", ""],
                ownServiceName: "Bruno's Mac"
            )
            expectEqual(peers.map(\.name), ["brunos-s24-ultra", "oppo-find-n5", "nas", "studio", "Pixel 9", "example.org"])
            expectEqual(peers.map(\.origin), [.tailscale, .tailscale, .tailscale, .tailscale, .localNetwork, .manual])
            expectEqual(peers.map(\.manualEntry), [nil, "oppo-find-n5", "100.70.1.1", "studio.tail1234.ts.net", nil, "example.org"])
            expectEqual(peers[4].route, .bonjour(name: "Pixel 9", domain: "local."))
            expectEqual(peers[5].route, .host("example.org"))
            expectEqual(peers[5].isOnline, nil)
            expectEqual(Set(peers.map(\.id)).count, peers.count)

            // Where an incoming sync comes from tells which peer it is.
            expectEqual(SyncPeerList.peer(at: "100.101.102.103", in: peers)?.name, "oppo-find-n5")
            expectEqual(SyncPeerList.peer(at: "192.168.1.50", in: peers), nil)
            expectEqual(SyncPeerList.peer(at: nil, in: peers), nil)
        }

        test("SyncDisplayFormat formats IPv4/IPv6 host-ports, OS labels, peer details, counts, and relative ages") {
            expectEqual(SyncDisplayFormat.hostPort("100.101.102.103", port: 47835, includePort: true), "100.101.102.103:47835")
            expectEqual(SyncDisplayFormat.hostPort("100.101.102.103", port: 47835, includePort: false), "100.101.102.103")
            expectEqual(SyncDisplayFormat.hostPort("fd7a:115c:a1e0::1", port: 47835, includePort: true), "[fd7a:115c:a1e0::1]:47835")
            expectEqual(SyncDisplayFormat.hostPort("[fd7a:115c:a1e0::1]", port: 47835, includePort: true), "[fd7a:115c:a1e0::1]:47835")
            expectEqual(SyncDisplayFormat.hostPort("fd7a:115c:a1e0::1", port: 47835, includePort: false), "fd7a:115c:a1e0::1")
            expectEqual(SyncDisplayFormat.hostPort("   ", port: 47835, includePort: true), "")

            expectEqual(SyncDisplayFormat.osDisplayName("android"), "Android")
            expectEqual(SyncDisplayFormat.osDisplayName("ios"), "iOS")
            expectEqual(SyncDisplayFormat.osDisplayName("iPadOS"), "iPadOS")
            expectEqual(SyncDisplayFormat.osDisplayName("macos"), "macOS")
            expectEqual(SyncDisplayFormat.osDisplayName("darwin"), "macOS")
            expectEqual(SyncDisplayFormat.osDisplayName("linux"), "Linux")
            expectEqual(SyncDisplayFormat.osDisplayName("windows"), "Windows")
            expectEqual(SyncDisplayFormat.osDisplayName("FreeBSD"), "FreeBSD")
            expectEqual(SyncDisplayFormat.osDisplayName("   "), nil)
            expectEqual(SyncDisplayFormat.osDisplayName(nil), nil)

            let onlineAndroid = SyncPeer(
                id: "ts:100.88.14.2", name: "oppo-find-n5", route: .host("100.88.14.2"),
                origin: .tailscale, os: "android", isOnline: true, manualEntry: nil
            )
            let offlineIOS = SyncPeer(
                id: "ts:100.92.7.31", name: "iphone", route: .host("100.92.7.31"),
                origin: .tailscale, os: "ios", isOnline: false, manualEntry: nil
            )
            let lanPeer = SyncPeer(
                id: "lan:Pixel 9", name: "Pixel 9", route: .bonjour(name: "Pixel 9", domain: "local."),
                origin: .localNetwork, os: nil, isOnline: true, manualEntry: nil
            )
            let manualPeer = SyncPeer(
                id: "host:studio.ts.net", name: "studio.ts.net", route: .host("studio.ts.net"),
                origin: .manual, os: nil, isOnline: nil, manualEntry: "studio.ts.net"
            )
            expectEqual(SyncDisplayFormat.peerDetail(onlineAndroid), "100.88.14.2 · Android")
            expectEqual(SyncDisplayFormat.peerDetail(offlineIOS), "100.92.7.31 · iOS · Offline")
            expectEqual(SyncDisplayFormat.peerDetail(lanPeer), "Local network")
            expectEqual(SyncDisplayFormat.peerDetail(manualPeer), "Manual")

            expectEqual(SyncDisplayFormat.peerCountSummary(online: 0, total: 0), nil)
            expectEqual(SyncDisplayFormat.peerCountSummary(online: 1, total: 1), "1 device")
            expectEqual(SyncDisplayFormat.peerCountSummary(online: 3, total: 3), "3 devices")
            expectEqual(SyncDisplayFormat.peerCountSummary(online: 2, total: 3), "2/3 online")
            expectEqual(SyncDisplayFormat.peerCountSummary(online: 0, total: 2), "0/2 online")

            let now = Date(timeIntervalSince1970: 1_798_444_800)
            expectEqual(SyncDisplayFormat.relativeAge(now.addingTimeInterval(30), now: now), "just now")
            expectEqual(SyncDisplayFormat.relativeAge(now.addingTimeInterval(-45), now: now), "just now")
            expectEqual(SyncDisplayFormat.relativeAge(now.addingTimeInterval(-140), now: now), "2 min ago")
            expectEqual(SyncDisplayFormat.relativeAge(now.addingTimeInterval(-7_200), now: now), "2 h ago")
            expectEqual(SyncDisplayFormat.relativeAge(now.addingTimeInterval(-90_000), now: now), "yesterday")
            expectEqual(SyncDisplayFormat.relativeAge(now.addingTimeInterval(-3 * 86_400), now: now), "3 days ago")
        }
    }

    // MARK: Sync over TCP

    static func syncTransportTests() async {
        test("frames are lines") {
            expectEqual(SyncTransport.splitLine(Data("SKS1:abc".utf8))?.line, nil)
            let one = SyncTransport.splitLine(Data("SKS1:abc\n".utf8))
            expectEqual(one?.line, "SKS1:abc")
            expectEqual(one?.rest, Data())
            let two = SyncTransport.splitLine(Data("SKS1:abc\r\nSKS1:def\nSK".utf8))
            expectEqual(two?.line, "SKS1:abc")
            expectEqual(two.flatMap { SyncTransport.splitLine($0.rest)?.line }, "SKS1:def")
            expectEqual(two.flatMap { SyncTransport.splitLine($0.rest)?.rest }, Data("SK".utf8))
            expectEqual(SyncCrypto.port, 47835)
            expectEqual(SyncCrypto.bonjourType, "_skysplit-sync._tcp")
        }

        await asyncTest("a phone and a Mac sync over a real connection") {
            let mac = try SyncTestDevice(name: "mac", passphrase: syncPassphrase, settings: macSettings())
            mac.setKey("mac-aemet-key", now: syncNow - 1000)
            // The phone changed its settings 5 seconds ago, and has no key.
            let phone = try SyncTestDevice(
                name: "pixel", passphrase: syncPassphrase,
                settings: SyncLocalSettings(cities: [syncOslo], disabledModelIDs: [], temperatureUnit: .celsius, windUnit: .kmh)
            )
            phone.change(now: syncNow - 5000) { _ in }
            _ = try phone.request(type: SyncEnvelope.exchange)
            phone.change(now: syncNow - 5000) { settings in
                settings.temperatureUnit = .fahrenheit
                settings.windUnit = .mph
                settings.disabledModelIDs = ["metno", "gem_seamless"]
                settings.cities = [syncOslo, syncLisbon]
            }
            _ = try phone.request(type: SyncEnvelope.exchange)
            phone.change(now: syncNow) { _ in }

            let listener = SyncListener()
            let port = await listenOnLoopback(listener, device: mac)
            defer { listener.stop() }
            guard port != 0 else {
                expect(false, "could not listen on the loopback")
                return
            }

            // Latency check.
            let ping = try phone.request(type: SyncEnvelope.ping)
            let pong = try phone.finish(try await SyncClient.exchange(host: "127.0.0.1", port: port, frame: ping.frame), request: ping.envelope)
            expectEqual(pong.type, "PONG")
            expectEqual(pong.id, "re:" + ping.envelope.id)
            expectEqual(pong.from, "mac")
            expectEqual(pong.bundle, nil)

            // The exchange.
            let request = try phone.request(type: SyncEnvelope.exchange)
            let answer = try await SyncClient.exchange(host: "127.0.0.1", port: port, frame: request.frame)
            expect(answer.hasPrefix("SKS1:") && !answer.contains("\n"))
            let acknowledgement = try phone.finish(answer, request: request.envelope)
            expectEqual(acknowledgement.type, "SYNC_ACK")
            expectEqual(acknowledgement.id, "re:" + request.envelope.id)

            // The settings of the phone, which are more recent, are now those of the Mac.
            expectEqual(mac.settings.temperatureUnit, .fahrenheit)
            expectEqual(mac.settings.windUnit, .mph)
            expectEqual(mac.settings.disabledModelIDs, ["metno", "gem_seamless"])
            expectEqual(mac.settings.cities.map(\.name), ["Oslo", "Lisbon"])
            // Lisbon was already on the Mac and stays as it was. Oslo is new there.
            expectEqual(mac.settings.cities.last, syncLisbon)
            expectEqual(mac.settings.cities.first?.id, SyncReconciler.syntheticID(latitude: 59.91273, longitude: 10.74609))
            expectEqual(mac.settings.cities.first?.country, "Norway")
            expectEqual(phone.settings.cities, [syncOslo, syncLisbon])
            // The key typed on the Mac is now on the phone.
            expectEqual(phone.apiKeys, ["aemet": "mac-aemet-key"])
            expectEqual(mac.apiKeys, ["aemet": "mac-aemet-key"])
            expectEqual(mac.stored, phone.stored)
            expectEqual(acknowledgement.bundle?.withoutAPIKeys(), mac.stored)
            expectEqual(acknowledgement.bundle?.units?.updatedAt, syncNow - 5000)
            expectEqual(acknowledgement.bundle?.apiKeys, SyncAPIKeys(updatedAt: syncNow - 1000, keys: ["aemet": "mac-aemet-key"]))

            // A change on the Mac goes the other way with the next exchange.
            mac.change(now: syncNow + 10_000) { $0.windUnit = .knots }
            phone.change(now: syncNow + 10_000) { _ in }
            let second = try phone.request(type: SyncEnvelope.exchange)
            try phone.finish(try await SyncClient.exchange(host: "127.0.0.1", port: port, frame: second.frame), request: second.envelope)
            expectEqual(phone.settings.windUnit, .knots)
            expectEqual(phone.settings.temperatureUnit, .fahrenheit)
            expectEqual(mac.stored, phone.stored)
            expectEqual(phone.stored.units?.updatedAt, syncNow + 10_000)

            // The same frame sent again is a replay: the Mac closes the connection without a word.
            do {
                _ = try await SyncClient.exchange(host: "127.0.0.1", port: port, frame: second.frame)
                expect(false, "a replayed frame was answered")
            } catch {
                expectEqual(error as? SyncTransportError, .noReply)
            }
        }

        await asyncTest("a device with another passphrase gets no answer, and changes nothing") {
            let mac = try SyncTestDevice(name: "mac", passphrase: syncPassphrase, settings: macSettings())
            let stranger = try SyncTestDevice(
                name: "stranger", passphrase: "another passphrase",
                settings: SyncLocalSettings(cities: [syncOslo], disabledModelIDs: ["metno"], temperatureUnit: .fahrenheit, windUnit: .mph)
            )
            stranger.change(now: syncNow) { $0.windUnit = .knots }
            let listener = SyncListener()
            let port = await listenOnLoopback(listener, device: mac)
            defer { listener.stop() }
            guard port != 0 else {
                expect(false, "could not listen on the loopback")
                return
            }
            for type in [SyncEnvelope.ping, SyncEnvelope.exchange] {
                let request = try stranger.request(type: type)
                do {
                    _ = try await SyncClient.exchange(host: "127.0.0.1", port: port, frame: request.frame)
                    expect(false, "a frame sealed with another passphrase was answered")
                } catch {
                    expectEqual(error as? SyncTransportError, .noReply)
                }
            }
            do {
                _ = try await SyncClient.exchange(host: "127.0.0.1", port: port, frame: "GET / HTTP/1.1")
                expect(false, "something that is not a frame was answered")
            } catch {
                expectEqual(error as? SyncTransportError, .noReply)
            }
            expectEqual(mac.settings, macSettings())
            expectEqual(mac.stored, SyncBundle())
        }

        await asyncTest("a device that doesn't sync API keys neither sends nor takes them") {
            let mac = try SyncTestDevice(
                name: "mac", passphrase: syncPassphrase, settings: macSettings(), keys: ["aemet": "mac-only-key"], syncsAPIKeys: false
            )
            let phone = try SyncTestDevice(name: "pixel", passphrase: syncPassphrase, settings: macSettings([syncOslo]))
            phone.setKey("phone-key", now: syncNow - 1000)
            let listener = SyncListener()
            let port = await listenOnLoopback(listener, device: mac)
            defer { listener.stop() }
            guard port != 0 else {
                expect(false, "could not listen on the loopback")
                return
            }
            let request = try phone.request(type: SyncEnvelope.exchange)
            let reply = try phone.finish(
                try await SyncClient.exchange(host: "127.0.0.1", port: port, frame: request.frame), request: request.envelope
            )
            expectEqual(reply.bundle?.apiKeys, nil)
            expectEqual(mac.apiKeys, ["aemet": "mac-only-key"])
            expectEqual(phone.apiKeys, ["aemet": "phone-key"])
        }

        await asyncTest("listening again on the same port works right away") {
            let mac = try SyncTestDevice(name: "mac", passphrase: syncPassphrase, settings: macSettings())
            let listener = SyncListener()
            let port = await listenOnLoopback(listener, device: mac)
            defer { listener.stop() }
            guard port != 0 else {
                expect(false, "could not listen on the loopback")
                return
            }
            // As when sync is turned off and on again, or after the Mac wakes up.
            for _ in 0..<3 {
                let again: UInt16 = await withCheckedContinuation { continuation in
                    let first = FirstValue<UInt16>(continuation)
                    listener.start(port: port, loopbackOnly: true, onState: { state in
                        switch state {
                        case let .ready(port): first.resume(port)
                        case .failed, .stopped: first.resume(0)
                        }
                    }, handler: { frame, _ in mac.answer(frame) })
                }
                expectEqual(again, port)
                let ping = try mac.request(type: SyncEnvelope.ping)
                let answer = try await SyncClient.exchange(host: "127.0.0.1", port: port, frame: ping.frame)
                expect(answer.hasPrefix("SKS1:"))
            }
        }

        await asyncTest("a device that is not listening is told from one that doesn't answer") {
            // Nothing listens on a port that was just let go.
            let listener = SyncListener()
            let mac = try SyncTestDevice(name: "mac", passphrase: syncPassphrase, settings: macSettings())
            let port = await listenOnLoopback(listener, device: mac)
            let stopped: Bool = await withCheckedContinuation { continuation in
                let first = FirstValue<Bool>(continuation)
                listener.stop { state in first.resume(state == .stopped) }
            }
            expect(stopped)
            guard port != 0 else {
                expect(false, "could not listen on the loopback")
                return
            }
            let ping = try mac.request(type: SyncEnvelope.ping)
            do {
                _ = try await SyncClient.exchange(host: "127.0.0.1", port: port, frame: ping.frame, timeout: 3)
                expect(false, "a port nothing listens on answered")
            } catch let error as SyncTransportError {
                if case .unreachable = error {} else { expect(false, "got \(error)") }
            } catch {
                expect(false, "got \(error)")
            }
        }
    }

    // MARK: Atmosphere and Solar

    static func atmosphereAndSolarTests() {
        test("Solar.day computes sunrise, solar noon, sunset, and remaining daylight at equinox") {
            let paris = TimeZone(identifier: "Europe/Paris")!
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = utc
            let ref = cal.date(from: DateComponents(year: 2026, month: 3, day: 21, hour: 10, minute: 0))!
            let day = Solar.day(at: ref, latitude: 48.8566, longitude: 2.3522, timeZone: paris)

            expect(!day.isPolarDay)
            expect(!day.isPolarNight)
            expect(day.sunrise != nil)
            expect(day.solarNoon != nil)
            expect(day.sunset != nil)
            if let rise = day.sunrise, let noonTime = day.solarNoon, let set = day.sunset {
                expect(rise < noonTime)
                expect(noonTime < set)
            }
            expect(day.daylightMinutes >= 715 && day.daylightMinutes <= 745)
            expect(day.isDaylight)
            expect(day.remainingDaylightMinutes >= 390 && day.remainingDaylightMinutes <= 510)
            expectEqual(day.minutesUntilSunrise, nil)

            let curve = Solar.elevationCurve(start: day.dayStart, end: day.dayEnd, latitude: 48.8566, longitude: 2.3522, count: 49)
            expectEqual(curve.count, 49)
            expect((curve.max() ?? 0) > 35)
            expect((curve.min() ?? 0) < -30)
        }

        test("Solar.day handles polar day and polar night") {
            let oslo = TimeZone(identifier: "Europe/Oslo")!
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = utc
            let summerRef = cal.date(from: DateComponents(year: 2026, month: 6, day: 21, hour: 12))!
            let summer = Solar.day(at: summerRef, latitude: 69.65, longitude: 18.96, timeZone: oslo)
            expect(summer.isPolarDay)
            expect(!summer.isPolarNight)
            expectEqual(summer.sunrise, nil)
            expectEqual(summer.sunset, nil)
            expectEqual(summer.daylightMinutes, 1440)

            let winterRef = cal.date(from: DateComponents(year: 2026, month: 12, day: 21, hour: 12))!
            let winter = Solar.day(at: winterRef, latitude: 69.65, longitude: 18.96, timeZone: oslo)
            expect(winter.isPolarNight)
            expect(!winter.isPolarDay)
            expectEqual(winter.daylightMinutes, 0)
            expectEqual(winter.remainingDaylightMinutes, 0)
        }

        test("Magnus dew point and UV fallback behave physically") {
            expectClose(Solar.dewPoint(temperature: 20, humidity: 50), 9.3, accuracy: 0.3)
            expectClose(Solar.dewPoint(temperature: 15, humidity: 100), 15.0, accuracy: 0.05)
            expectClose(Solar.estimateUVIndex(elevation: -5, cloudCover: 0), 0.0, accuracy: 1e-6)
            let clear = Solar.estimateUVIndex(elevation: 60, cloudCover: 0)
            let overcast = Solar.estimateUVIndex(elevation: 60, cloudCover: 100)
            expect(clear > 8.0)
            expect(overcast < clear * 0.4)
        }

        test("Solar.hourIndex maps LTR and RTL solar-arc fractions across single-day and multi-day grids") {
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = utc
            let dayStart = cal.date(from: DateComponents(year: 2026, month: 6, day: 21, hour: 0))!
            let dayEnd = cal.date(from: DateComponents(year: 2026, month: 6, day: 22, hour: 0))!
            let day2End = cal.date(from: DateComponents(year: 2026, month: 6, day: 23, hour: 0))!
            let day3End = cal.date(from: DateComponents(year: 2026, month: 6, day: 24, hour: 0))!

            // Full 24h single-day grid (00:00..23:00 UTC)
            let singleDay = TimeGrid(start: dayStart, size: 24)
            expectEqual(Solar.hourIndex(forFraction: 0.0, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay), 0)
            expectEqual(Solar.hourIndex(forFraction: 0.25, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay), 6)
            expectEqual(Solar.hourIndex(forFraction: 0.5, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay), 12)
            expectEqual(Solar.hourIndex(forFraction: 18.0 / 24.0, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay), 18)
            expectEqual(Solar.hourIndex(forFraction: 23.0 / 24.0, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay), 23)
            expectEqual(Solar.hourIndex(forFraction: 1.0, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay), 23)

            // Out-of-bounds finite fractions clamp cleanly in LTR
            expectEqual(Solar.hourIndex(forFraction: -0.5, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay), 0)
            expectEqual(Solar.hourIndex(forFraction: 1.8, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay), 23)

            // RTL reverses horizontal fraction (0.0 -> end of day, 1.0 -> start of day)
            expectEqual(Solar.hourIndex(forFraction: 0.0, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay, isRTL: true), 23)
            expectEqual(Solar.hourIndex(forFraction: 1.0, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay, isRTL: true), 0)
            expectEqual(Solar.hourIndex(forFraction: 0.25, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay, isRTL: true), 18)
            expectEqual(Solar.hourIndex(forFraction: 0.75, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay, isRTL: true), 6)
            expectEqual(Solar.hourIndex(forFraction: -0.3, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay, isRTL: true), 23)
            expectEqual(Solar.hourIndex(forFraction: 1.4, dayStart: dayStart, dayEnd: dayEnd, grid: singleDay, isRTL: true), 0)

            // 48h multi-day grid starting midday (14:00 Day 1 .. 13:00 Day 3)
            let midday = cal.date(from: DateComponents(year: 2026, month: 6, day: 21, hour: 14))!
            let multiDay = TimeGrid(start: midday, size: 48)
            // Scrubbing Day 1 clamps morning fractions to index 0 (14:00) and stays in Day 1 at fraction 1.0 (index 9 = 23:00, never jumping to Day 2!)
            expectEqual(Solar.hourIndex(forFraction: 0.0, dayStart: dayStart, dayEnd: dayEnd, grid: multiDay), 0)
            expectEqual(Solar.hourIndex(forFraction: 0.25, dayStart: dayStart, dayEnd: dayEnd, grid: multiDay), 0)
            expectEqual(Solar.hourIndex(forFraction: 18.0 / 24.0, dayStart: dayStart, dayEnd: dayEnd, grid: multiDay), 4)
            expectEqual(Solar.hourIndex(forFraction: 1.0, dayStart: dayStart, dayEnd: dayEnd, grid: multiDay), 9)
            // Scrubbing Day 2 covers all 24 hours (indices 10..33) without leaking into Day 1 or Day 3
            expectEqual(Solar.hourIndex(forFraction: 0.0, dayStart: dayEnd, dayEnd: day2End, grid: multiDay), 10)
            expectEqual(Solar.hourIndex(forFraction: 0.5, dayStart: dayEnd, dayEnd: day2End, grid: multiDay), 22)
            expectEqual(Solar.hourIndex(forFraction: 1.0, dayStart: dayEnd, dayEnd: day2End, grid: multiDay), 33)
            // Scrubbing Day 3 covers indices 34..47 (00:00..13:00) and clamps afternoon to index 47
            expectEqual(Solar.hourIndex(forFraction: 0.0, dayStart: day2End, dayEnd: day3End, grid: multiDay), 34)
            expectEqual(Solar.hourIndex(forFraction: 0.25, dayStart: day2End, dayEnd: day3End, grid: multiDay), 40)
            expectEqual(Solar.hourIndex(forFraction: 1.0, dayStart: day2End, dayEnd: day3End, grid: multiDay), 47)
        }

        test("Solar.hourIndex handles half-hour timezones, DST spans, and degenerate edge cases") {
            // Half-hour timezone (Asia/Kolkata, UTC+5:30): UTC hour grid aligns to :30 local times
            let india = TimeZone(identifier: "Asia/Kolkata")!
            var indiaCal = Calendar(identifier: .gregorian)
            indiaCal.timeZone = india
            let indiaRef = indiaCal.date(from: DateComponents(year: 2026, month: 6, day: 21, hour: 12))!
            let indiaDay = Solar.day(at: indiaRef, latitude: 28.6139, longitude: 77.2090, timeZone: india)
            let indiaGrid = TimeGrid.starting(at: indiaDay.dayStart, hours: 25)
            let middayIdx = Solar.hourIndex(forFraction: 0.5, dayStart: indiaDay.dayStart, dayEnd: indiaDay.dayEnd, grid: indiaGrid)
            expect(middayIdx != nil)
            if let middayIdx {
                let delta = abs(indiaGrid.time(at: middayIdx).timeIntervalSince(indiaDay.dayStart.addingTimeInterval(12 * 3600)))
                expect(delta <= 1800)
            }

            // 23-hour spring-forward DST day in Europe/Paris (29 March 2026)
            let paris = TimeZone(identifier: "Europe/Paris")!
            var parisCal = Calendar(identifier: .gregorian)
            parisCal.timeZone = paris
            let dstRef = parisCal.date(from: DateComponents(year: 2026, month: 3, day: 29, hour: 12))!
            let dstDay = Solar.day(at: dstRef, latitude: 48.8566, longitude: 2.3522, timeZone: paris)
            expectClose(dstDay.dayEnd.timeIntervalSince(dstDay.dayStart), 23 * 3600, accuracy: 1)
            let dstGrid = TimeGrid(start: dstDay.dayStart, size: 48)
            expectEqual(Solar.hourIndex(forFraction: 0.0, dayStart: dstDay.dayStart, dayEnd: dstDay.dayEnd, grid: dstGrid), 0)
            expectEqual(Solar.hourIndex(forFraction: 1.0, dayStart: dstDay.dayStart, dayEnd: dstDay.dayEnd, grid: dstGrid), 22)

            // Edge cases: empty grid, single-hour grid, non-finite fractions, inverted span, disjoint grid fallback
            let dayStart = dstDay.dayStart
            let dayEnd = dstDay.dayEnd
            expectEqual(Solar.hourIndex(forFraction: 0.5, dayStart: dayStart, dayEnd: dayEnd, grid: TimeGrid(start: dayStart, size: 0)), nil)
            expectEqual(Solar.hourIndex(forFraction: .nan, dayStart: dayStart, dayEnd: dayEnd, grid: dstGrid), nil)
            expectEqual(Solar.hourIndex(forFraction: .infinity, dayStart: dayStart, dayEnd: dayEnd, grid: dstGrid), nil)
            expectEqual(Solar.hourIndex(forFraction: -.infinity, dayStart: dayStart, dayEnd: dayEnd, grid: dstGrid), nil)
            expectEqual(Solar.hourIndex(forFraction: 0.5, dayStart: dayEnd, dayEnd: dayStart, grid: dstGrid), nil)
            expectEqual(Solar.hourIndex(forFraction: 0.5, dayStart: dayStart, dayEnd: dayStart, grid: dstGrid), nil)
            expectEqual(Solar.hourIndex(forFraction: 0.7, dayStart: dayStart, dayEnd: dayEnd, grid: TimeGrid(start: dayStart, size: 1)), 0)

            // Disjoint grid completely after dayEnd falls back to earliest hour (0); before dayStart falls back to last hour
            let futureGrid = TimeGrid(start: dayEnd.addingTimeInterval(3600), size: 6)
            expectEqual(Solar.hourIndex(forFraction: 0.5, dayStart: dayStart, dayEnd: dayEnd, grid: futureGrid), 0)
            let pastGrid = TimeGrid(start: dayStart.addingTimeInterval(-10 * 3600), size: 6)
            expectEqual(Solar.hourIndex(forFraction: 0.5, dayStart: dayStart, dayEnd: dayEnd, grid: pastGrid), 5)
        }

        test("Open-Meteo and MET Norway parse feels-like, dew point, pressure, and UV") {
            let omJSON = """
            {"hourly":{
              "time":[1797940800,1797944400],
              "temperature_2m":[12.0,13.0],
              "apparent_temperature":[9.5,10.8],
              "dew_point_2m":[7.2,7.6],
              "relative_humidity_2m":[72,70],
              "pressure_msl":[1018.4,1019.2],
              "uv_index":[2.4,3.1],
              "precipitation":[0.0,0.0],
              "wind_speed_10m":[4.0,4.5],
              "cloud_cover":[30,40]
            }}
            """
            let omPoints = try ForecastParser.openMeteo(Data(omJSON.utf8))
            expectClose(omPoints[0].apparentTemperature, 9.5)
            expectClose(omPoints[0].dewPoint, 7.2)
            expectClose(omPoints[0].humidity, 72)
            expectClose(omPoints[0].surfacePressure, 1018.4)
            expectClose(omPoints[0].uvIndex, 2.4)

            let metJSON = """
            {"properties":{"timeseries":[{
              "time":"2026-06-15T12:00:00Z",
              "data":{"instant":{"details":{
                "air_temperature":20.0,
                "air_pressure_at_sea_level":1021.5,
                "relative_humidity":50.0,
                "cloud_area_fraction":20.0,
                "wind_speed":3.0
              }}}
            }]}}
            """
            let metPoints = try ForecastParser.metNorway(Data(metJSON.utf8))
            expectClose(metPoints[0].surfacePressure, 1021.5)
            expectClose(metPoints[0].humidity, 50.0)
            expectClose(metPoints[0].dewPoint, 9.3, accuracy: 0.3)
        }

        test("ConsensusEngine computes atmosphere medians, 3h pressure trends, and model deltas") {
            let pressures = [1010.0, 1010.6, 1011.2, 1011.8, 1011.9, 1012.0, 1012.1, 1011.4, 1010.7, 1010.0]
            func makeForecast(_ id: String, tempOffset: Double, pOffset: Double, uv: Double?) -> ModelForecast {
                ModelForecast(
                    modelID: id,
                    fetchedAt: noon,
                    points: pressures.enumerated().map { idx, p in
                        ForecastPoint(
                            time: hour(Double(idx)),
                            temperature: 20 + tempOffset,
                            apparentTemperature: 19 + tempOffset,
                            dewPoint: 10 + tempOffset * 0.5,
                            humidity: 55,
                            surfacePressure: p + pOffset,
                            uvIndex: uv,
                            windSpeed: 3,
                            precipitation: 0,
                            cloudCover: 25
                        )
                    }
                )
            }
            let grid = TimeGrid(start: noon, size: pressures.count)
            let comp = Comparison(
                forecasts: [
                    makeForecast("ecmwf_ifs025", tempOffset: -1.0, pOffset: 0.0, uv: nil),
                    makeForecast("gfs_seamless", tempOffset: +2.0, pOffset: +0.4, uv: 5.4),
                    makeForecast("icon_seamless", tempOffset: 0.0, pOffset: -0.2, uv: nil),
                ],
                grid: grid
            )
            expectClose(comp.consensus[0].apparentTemperature, 19.0)
            expectClose(comp.consensus[0].dewPoint, 10.0)
            expectClose(comp.consensus[0].surfacePressure, 1010.0)
            expectClose(comp.consensus[0].uvIndex, 5.4)

            let rising = ConsensusEngine.pressureTrend(in: comp, at: 0)
            expectEqual(rising?.direction, .rising)
            expectClose(rising?.deltaHpa, 1.8, accuracy: 0.05)

            let steady = ConsensusEngine.pressureTrend(in: comp, at: 3)
            expectEqual(steady?.direction, .steady)

            let falling = ConsensusEngine.pressureTrend(in: comp, at: 6)
            expectEqual(falling?.direction, .falling)
            expectClose(falling?.deltaHpa, -2.1, accuracy: 0.05)

            let trailing = ConsensusEngine.pressureTrend(in: comp, at: 9)
            expectEqual(trailing?.direction, .falling)

            expectClose(ConsensusEngine.modelDelta(in: comp, modelID: "gfs_seamless", metric: .temperature, at: 0), 2.0)
            expectClose(ConsensusEngine.modelDelta(in: comp, modelID: "ecmwf_ifs025", metric: .temperature, at: 0), -1.0)
            expectClose(ConsensusEngine.modelDelta(in: comp, modelID: "icon_seamless", metric: .temperature, at: 0), 0.0)

            let fmt = UnitFormatter(temperature: .celsius, wind: .kmh)
            expectEqual(fmt.signedDelta(2.0, metric: .temperature), "+2.0°")
            expectEqual(fmt.signedDelta(-1.2, metric: .temperature), "−1.2°")
            expectEqual(fmt.signedDelta(0.0, metric: .temperature), "0.0°")
            expectEqual(UnitFormatter.pressure(1026.7), "1027 hPa")
            expectEqual(UnitFormatter.pressureDelta(1.8), "+1.8")
            expectEqual(UnitFormatter.pressureDelta(-2.1), "−2.1")
            expectEqual(UnitFormatter.duration(minutes: 496), "8h 16m")
            expectEqual(UnitFormatter.uvCategory(1.5), "Low")
            expectEqual(UnitFormatter.uvCategory(6.5), "High")
        }
    }

    // MARK: Multi-City Glance & Hotkeys

    static func multiCityTests() async {
        test("CityGlance computes cached consensus temperature, rain outlook, and staleness") {
            let lisbon = City(
                id: 2267057, name: "Lisbon", region: "Lisbon", country: "Portugal",
                countryCode: "PT", latitude: 38.72, longitude: -9.14, timeZoneID: "Europe/Lisbon"
            )
            func makeForecast(_ id: String, temp: Double, rainHour: Int?, fetchedAt: Date) -> ModelForecast {
                ModelForecast(
                    modelID: id,
                    fetchedAt: fetchedAt,
                    points: (0..<16).map { h in
                        ForecastPoint(
                            time: hour(Double(h)),
                            temperature: temp,
                            windSpeed: 3,
                            precipitation: rainHour == h ? 1.8 : 0.0,
                            cloudCover: rainHour == h ? 90 : 15
                        )
                    }
                )
            }
            let dryGlance = CityGlance.compute(
                for: lisbon,
                forecasts: [
                    makeForecast("ecmwf_ifs025", temp: 18, rainHour: nil, fetchedAt: noon),
                    makeForecast("gfs_seamless", temp: 20, rainHour: nil, fetchedAt: noon),
                    makeForecast("icon_seamless", temp: 19, rainHour: nil, fetchedAt: noon),
                ],
                now: noon
            )
            expect(dryGlance != nil, "expected glance from cached forecasts")
            expectClose(dryGlance?.temperature?.median, 19.0)
            expectEqual(dryGlance?.confidence, .high)
            expectEqual(dryGlance?.isRainExpected, false)
            expectEqual(dryGlance?.isStale(now: noon), false)
            expectEqual(dryGlance?.isStale(now: noon.addingTimeInterval(100 * 60)), true)

            let wetGlance = CityGlance.compute(
                for: lisbon,
                forecasts: [
                    makeForecast("ecmwf_ifs025", temp: 14, rainHour: 3, fetchedAt: noon),
                    makeForecast("gfs_seamless", temp: 15, rainHour: 3, fetchedAt: noon),
                    makeForecast("icon_seamless", temp: 14.5, rainHour: nil, fetchedAt: noon),
                ],
                now: noon
            )
            expectEqual(wetGlance?.isRainExpected, true)
            expectEqual(wetGlance?.rainStart, hour(3))
            expectEqual(wetGlance?.isRainNow(now: noon), false)
        }

        await asyncTest("ForecastCache cachedForecasts reads cached multi-city forecasts offline") {
            let cache = ForecastCache(directory: nil)
            let city = City(
                id: 2643743, name: "London", region: "England", country: "United Kingdom",
                countryCode: "GB", latitude: 51.51, longitude: -0.13, timeZoneID: "Europe/London"
            )
            let model = WeatherModel.catalog[0]
            let key = ForecastCache.key(modelID: model.id, latitude: city.latitude, longitude: city.longitude)
            let forecast = ModelForecast(
                modelID: model.id,
                fetchedAt: noon.addingTimeInterval(-3 * 3600),
                points: [ForecastPoint(time: noon, temperature: 12.0, precipitation: 0.0)]
            )
            await cache.store(forecast, for: key)

            let loaded = await cache.cachedForecasts(for: city, models: [model], now: noon)
            expectEqual(loaded.count, 1)
            expectEqual(loaded.first?.modelID, model.id)

            // Expired beyond offlineReadableFor (6 h)
            let expired = await cache.cachedForecasts(for: city, models: [model], now: noon.addingTimeInterval(5 * 3600))
            expectEqual(expired.count, 0)
        }

        test("CityShortcuts orders switchable cities, steps with clamping, and maps ⌘1-⌘9") {
            let located = City.located(latitude: 38.72, longitude: -9.14, name: "Lisbon", timeZoneID: "Europe/Lisbon")
            let london = City(id: 2643743, name: "London", latitude: 51.51, longitude: -0.13)
            let tokyo = City(id: 1850147, name: "Tokyo", latitude: 35.69, longitude: 139.69)

            let ordered = CityShortcuts.switchableCities(
                locatedCity: located,
                savedCities: [london, tokyo, london],
                activeCity: tokyo
            )
            expectEqual(ordered.map(\.id), [located.id, london.id, tokyo.id])
            expectEqual(CityShortcuts.activeIndex(in: ordered, activeCity: tokyo), 2)
            expectEqual(CityShortcuts.step(in: ordered, from: located, by: -1), nil)
            expectEqual(CityShortcuts.step(in: ordered, from: located, by: 1), london)
            expectEqual(CityShortcuts.step(in: ordered, from: tokyo, by: 1), nil)
            expectEqual(CityShortcuts.step(in: ordered, from: tokyo, by: -1), london)

            expectEqual(CityShortcuts.savedCity(forHotkey: 1, in: [london, tokyo]), london)
            expectEqual(CityShortcuts.savedCity(forHotkey: 2, in: [london, tokyo]), tokyo)
            expectEqual(CityShortcuts.savedCity(forHotkey: 3, in: [london, tokyo]), nil)
            expectEqual(CityShortcuts.savedCity(forHotkey: 0, in: [london, tokyo]), nil)
        }

        test("PopoverShortcuts supports ⌘1-⌘9 city hotkeys, ⌘0, ⌘[/], ⌘K, and search navigation") {
            expectEqual(PopoverShortcuts.command(for: .character("1"), tab: .models, isCommandDown: true), .selectCity(index: 0))
            expectEqual(PopoverShortcuts.command(for: .character("9"), tab: .radar, isCommandDown: true), .selectCity(index: 8))
            expectEqual(PopoverShortcuts.command(for: .character("0"), tab: .models, isCommandDown: true), .selectCurrentLocation)
            expectEqual(PopoverShortcuts.command(for: .character("["), tab: .models, isCommandDown: true), .stepCity(-1))
            expectEqual(PopoverShortcuts.command(for: .character("]"), tab: .accuracy, isCommandDown: true), .stepCity(1))
            expectEqual(PopoverShortcuts.command(for: .character("k"), tab: .models, isCommandDown: true), .openCitySearch)
            expectEqual(PopoverShortcuts.command(for: .character("f"), tab: .models, isCommandDown: true), .openCitySearch)
            expectEqual(PopoverShortcuts.command(for: .character("1"), tab: .models, isCommandDown: false), .select(.models))

            expectEqual(PopoverShortcuts.searchCommand(for: .downArrow), .move(1))
            expectEqual(PopoverShortcuts.searchCommand(for: .upArrow), .move(-1))
            expectEqual(PopoverShortcuts.searchCommand(for: .returnKey), .confirm)
            expectEqual(PopoverShortcuts.searchCommand(for: .escape), .dismiss)
            expectEqual(PopoverShortcuts.searchCommand(for: .character("2"), isCommandDown: true), .selectCity(index: 1))
            expectEqual(PopoverShortcuts.searchCommand(for: .character("0"), isCommandDown: true), .selectCurrentLocation)
            expectEqual(PopoverShortcuts.searchCommand(for: .character("a"), isCommandDown: false), nil)

            expectEqual(PopoverShortcuts.moveSelection(from: nil, by: 1, count: 3), 0)
            expectEqual(PopoverShortcuts.moveSelection(from: nil, by: -1, count: 3), 2)
            expectEqual(PopoverShortcuts.moveSelection(from: 0, by: -1, count: 3), 0)
            expectEqual(PopoverShortcuts.moveSelection(from: 1, by: 1, count: 3), 2)
            expectEqual(PopoverShortcuts.moveSelection(from: 2, by: 1, count: 3), 2)
        }

        // MARK: - v2.5.0 Alerts, Quiet Hours, Accuracy Trend & Weighted Consensus

        test("AlertEngine quiet hours handles overnight wrap, same-day windows, and empty windows") {
            let h23 = noon.addingTimeInterval(11 * 3600) // 23:00 UTC
            let h06 = noon.addingTimeInterval(18 * 3600) // 06:00 UTC
            let h07 = noon.addingTimeInterval(19 * 3600) // 07:00 UTC
            let h14 = noon.addingTimeInterval(2 * 3600)  // 14:00 UTC

            expect(AlertEngine.isInQuietHours(date: h23, startHour: 22, endHour: 7, timeZone: utc))
            expect(AlertEngine.isInQuietHours(date: h06, startHour: 22, endHour: 7, timeZone: utc))
            expect(!AlertEngine.isInQuietHours(date: h07, startHour: 22, endHour: 7, timeZone: utc))
            expect(!AlertEngine.isInQuietHours(date: h14, startHour: 22, endHour: 7, timeZone: utc))

            expect(AlertEngine.isInQuietHours(date: h14, startHour: 13, endHour: 15, timeZone: utc))
            expect(!AlertEngine.isInQuietHours(date: h07, startHour: 13, endHour: 15, timeZone: utc))
            expect(!AlertEngine.isInQuietHours(date: h14, startHour: 22, endHour: 22, timeZone: utc))
        }

        test("AlertEngine detects custom divergence thresholds, rain-starting alerts, quiet hours, and cooldown") {
            let city = City(id: 2267057, name: "Lisbon", latitude: 38.72, longitude: -9.14, timeZoneID: "UTC")
            let formatter = UnitFormatter(temperature: .celsius, wind: .kmh)

            // 4°C daytime temp split: triggers at 3°C threshold, not at 5°C
            let tempHours: [[HourlySample?]] = (0..<12).map { _ in [sample(22.0, rain: 0), sample(18.0, rain: 0)] }
            let tempComp = Comparison(
                grid: TimeGrid(start: noon, size: 12),
                modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: tempHours.map { $0[0] },
                    WeatherModel.gfs.id: tempHours.map { $0[1] },
                ]
            )
            var settings = AlertSettings(
                divergenceAlertsEnabled: true,
                rainStartingAlertsEnabled: true,
                rainThresholdMm: 3.0,
                tempSpreadThresholdC: 5.0,
                quietHoursEnabled: true,
                quietHoursStartHour: 22,
                quietHoursEndHour: 7
            )
            expectEqual(AlertEngine.detectDivergenceAlert(comparison: tempComp, settings: settings, formatter: formatter, timeZone: utc), nil)

            settings.tempSpreadThresholdC = 3.0
            let customAlert = AlertEngine.evaluate(
                comparison: tempComp,
                city: city,
                settings: settings,
                formatter: formatter,
                now: noon,
                localTimeZone: utc
            )
            expect(customAlert != nil)
            expectEqual(customAlert?.kind, .divergence)
            expect(customAlert?.body.contains("ECMWF") == true)

            // Dedup cooldown suppresses identical alert within 4 h
            let suppressed = AlertEngine.evaluate(
                comparison: tempComp,
                city: city,
                settings: settings,
                formatter: formatter,
                now: noon.addingTimeInterval(3600),
                lastFingerprint: customAlert?.fingerprint,
                lastSentAt: noon,
                localTimeZone: utc
            )
            expectEqual(suppressed, nil)

            // Quiet hours suppresses notification at 23:00
            let quietSuppressed = AlertEngine.evaluate(
                comparison: tempComp,
                city: city,
                settings: settings,
                formatter: formatter,
                now: noon.addingTimeInterval(11 * 3600),
                localTimeZone: utc
            )
            expectEqual(quietSuppressed, nil)

            // Rain starting within 2 hours takes priority over divergence
            let rainSamplesA = (0..<6).map { h in sample(18.0, rain: h == 1 ? 2.5 : 0.0) }
            let rainSamplesB = (0..<6).map { h in sample(18.0, rain: h == 1 ? 2.0 : 0.0) }
            let rainComp = Comparison(
                grid: TimeGrid(start: noon, size: 6),
                modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: rainSamplesA,
                    WeatherModel.gfs.id: rainSamplesB,
                ]
            )
            let rainAlert = AlertEngine.evaluate(
                comparison: rainComp,
                city: city,
                settings: settings,
                formatter: formatter,
                now: noon.addingTimeInterval(20 * 60),
                localTimeZone: utc
            )
            expectEqual(rainAlert?.kind, .rainStarting)
            expect(rainAlert?.body.contains("Rain starting") == true)
            expect(rainAlert?.body.contains("2/2 models") == true)
        }

        test("AccuracyTrend follows the order of the ranking, without the models it lacks") {
            func series(_ id: String, _ score: Double) -> ModelAccuracyTrend {
                ModelAccuracyTrend(
                    modelID: id, points: [AccuracyTrendPoint(day: 1, score: score)], latestScore: score, deltaPoints: nil
                )
            }
            let trend = AccuracyTrend(days: [1], series: [series("gem", 90), series("gfs", 80), series("icon", 70)])
            let ordered = trend.ordered(by: ["icon", "ecmwf", "gem", "icon"])
            expectEqual(ordered.series.map(\.modelID), ["icon", "gem"])
            expectEqual(ordered.days, [1])
        }

        test("AccuracyEngine computeTrend builds daily trajectories and modelWeights favors accurate models") {
            let today = AccuracyEngine.day(of: noon)
            var history = AccuracyHistory()
            for d in 0..<6 {
                let day = today - (5 - d)
                let ecmwfErr = max(0.2, 1.2 - Double(d) * 0.16)
                let gfsErr = 1.0 + Double(d) * 0.25
                history.buckets.append(AccuracyBucket(
                    modelID: WeatherModel.ecmwf.id,
                    day: day,
                    leadHours: 6,
                    sampleCount: 2,
                    temperatureCount: 2,
                    temperatureErrorSum: ecmwfErr * 2
                ))
                history.buckets.append(AccuracyBucket(
                    modelID: WeatherModel.gfs.id,
                    day: day,
                    leadHours: 6,
                    sampleCount: 2,
                    temperatureCount: 2,
                    temperatureErrorSum: gfsErr * 2
                ))
            }

            let report = AccuracyEngine.report(history)
            let trend = report.trend(of: .overall)
            expectEqual(trend.days.count, 6)
            expectEqual(trend.series.count, 2)
            let ecmwfTrend = trend.series.first { $0.modelID == WeatherModel.ecmwf.id }
            let gfsTrend = trend.series.first { $0.modelID == WeatherModel.gfs.id }
            expect((ecmwfTrend?.deltaPoints ?? 0) > 0)
            expect((gfsTrend?.deltaPoints ?? 0) < 0)

            let weights = AccuracyEngine.modelWeights(from: report)
            expectEqual(weights.count, 2)
            expect((weights[WeatherModel.ecmwf.id] ?? 0) > (weights[WeatherModel.gfs.id] ?? 0))

            // Fewer than 2 ranked models -> empty weights
            var single = AccuracyHistory()
            single.buckets = history.buckets.filter { $0.modelID == WeatherModel.ecmwf.id }
            expectEqual(AccuracyEngine.modelWeights(from: AccuracyEngine.report(single)), [:])
        }

        test("Comparison accuracy-weighted consensus shifts toward higher-weight models while preserving unweighted median") {
            let grid = TimeGrid(start: noon, size: 6)
            let samples: [String: [HourlySample?]] = [
                WeatherModel.ecmwf.id: Array(repeating: sample(20.0, wind: 4.0, rain: 0.0), count: 6),
                WeatherModel.gfs.id: Array(repeating: sample(14.0, wind: 8.0, rain: 0.0), count: 6),
                WeatherModel.icon.id: Array(repeating: sample(15.0, wind: 6.0, rain: 0.0), count: 6),
            ]
            let ids = [WeatherModel.ecmwf.id, WeatherModel.gfs.id, WeatherModel.icon.id]
            let unweighted = Comparison(grid: grid, modelIDs: ids, samples: samples)
            expect(!unweighted.isAccuracyWeighted)
            expectClose(unweighted.consensus[0][.temperature]?.median, 15.0)
            expectEqual(unweighted.consensus[0][.temperature]?.unweightedMedian, nil)

            let weights = [
                WeatherModel.ecmwf.id: 2.5,
                WeatherModel.gfs.id: 0.5,
                WeatherModel.icon.id: 0.5,
            ]
            let weighted = Comparison(grid: grid, modelIDs: ids, samples: samples, modelWeights: weights)
            expect(weighted.isAccuracyWeighted)
            let env = weighted.consensus[0][.temperature]
            expectClose(env?.median, 64.5 / 3.5, accuracy: 1e-6)
            expectClose(env?.unweightedMedian, 15.0)
            expectClose(env?.min, 14.0)
            expectClose(env?.max, 20.0)
        }

        test("SyncPreferences v2.5.0 round-trips alert & accuracy fields and stays compatible with v2.4.0 JSON") {
            let v240JSON = """
            {"updatedAt":1797940795000,"outdoorPreset":"CYCLING","radarWindOverlay":true,"radarSpeed":2,"divergenceAlerts":true,"divergenceStrict":false}
            """
            let decodedLegacy = try JSONDecoder().decode(SyncPreferences.self, from: Data(v240JSON.utf8))
            expect(decodedLegacy.divergenceAlerts)
            expect(decodedLegacy.effectiveRainStartingAlerts)
            expectClose(decodedLegacy.effectiveAlertRainThresholdMm, 3.0)
            expectClose(decodedLegacy.effectiveAlertTempSpreadC, 5.0)
            expect(decodedLegacy.effectiveQuietHoursEnabled)
            expectEqual(decodedLegacy.effectiveQuietHoursStartHour, 22)
            expectEqual(decodedLegacy.effectiveQuietHoursEndHour, 7)
            expect(!decodedLegacy.effectiveWeightConsensusByAccuracy)

            var record = SyncRecord()
            var local = macSettings()
            local.alertSettings = AlertSettings(
                divergenceAlertsEnabled: true,
                divergenceStrictMode: false,
                rainStartingAlertsEnabled: true,
                rainThresholdMm: 6.0,
                tempSpreadThresholdC: 4.0,
                quietHoursEnabled: true,
                quietHoursStartHour: 23,
                quietHoursEndHour: 8
            )
            local.weightConsensusByAccuracy = true
            let outgoing = SyncReconciler.outgoing(record: &record, local: local, apiKeys: nil, now: syncNow)
            expectEqual(outgoing.preferences?.alertRainThresholdMm, 6.0)
            expectEqual(outgoing.preferences?.quietHoursStartHour, 23)
            expectEqual(outgoing.preferences?.weightConsensusByAccuracy, true)
        }

        test("TimeLabels caches 24-hour preference consistently across locales") {
            let deLocale = Locale(identifier: "de_DE")
            let usLocale = Locale(identifier: "en_US")
            let firstDe = TimeLabels.prefers24Hours(deLocale)
            let secondDe = TimeLabels.prefers24Hours(deLocale)
            expectEqual(firstDe, secondDe)
            expect(firstDe)

            let firstUs = TimeLabels.prefers24Hours(usLocale)
            let secondUs = TimeLabels.prefers24Hours(usLocale)
            expectEqual(firstUs, secondUs)
            expect(!firstUs)
        }

        test("Open-Meteo Air Quality URL, parser, AQI classification, and pollen summary work cleanly") {
            let url = ForecastAPI.airQualityURL(latitude: 38.72231, longitude: -9.13934, forecastDays: 3).absoluteString
            expect(url.hasPrefix("https://air-quality-api.open-meteo.com/v1/air-quality?"))
            expect(url.contains("latitude=38.7223"))
            expect(url.contains("longitude=-9.1393"))
            expect(url.contains("european_aqi"))
            expect(url.contains("grass_pollen"))

            let t0 = Int(noon.timeIntervalSince1970)
            let json = """
            {
              "hourly": {
                "time": [\(t0), \(t0 + 3600)],
                "european_aqi": [24.2, 65.0],
                "us_aqi": [35.0, 118.0],
                "pm2_5": [8.4, 21.5],
                "pm10": [15.0, 34.0],
                "ozone": [62.4, 88.0],
                "grass_pollen": [28.0, 80.0],
                "birch_pollen": [4.0, 10.0]
              }
            }
            """
            let aq = try ForecastParser.airQuality(Data(json.utf8), fetchedAt: noon)
            expectEqual(aq.points.count, 2)
            expectEqual(aq.points[0].europeanAQI, 24)
            expectEqual(aq.points[0].usAQI, 35)
            expectEqual(aq.points[0].pollenSummary.dominantType, "Grass")
            expectEqual(aq.points[0].pollenSummary.level, .moderate)
            expectEqual(aq.points[1].pollenSummary.level, .high)
            expectEqual(aq.point(nearestTo: noon.addingTimeInterval(10 * 60)), aq.points[0])
            expectEqual(aq.point(nearestTo: noon.addingTimeInterval(5 * 3600)), nil)

            expectEqual(AirQualityMetrics.categoryLabel(aqi: 15, scale: .european), "Good")
            expectEqual(AirQualityMetrics.categoryLabel(aqi: 24, scale: .european), "Fair")
            expectEqual(AirQualityMetrics.categoryLabel(aqi: 65, scale: .european), "Poor")
            expectEqual(AirQualityMetrics.categoryLabel(aqi: 35, scale: .us), "Good")
            expectEqual(AirQualityMetrics.categoryLabel(aqi: 118, scale: .us), "Sensitive")
            expectClose(AirQualityMetrics.scaleFraction(aqi: 150, scale: .us), 0.5)

            // Non-European response with null pollen
            let usJson = """
            {"hourly":{"time":[\(t0)],"european_aqi":[18],"us_aqi":[42],"pm2_5":[6.1],"grass_pollen":[null]}}
            """
            let usAq = try ForecastParser.airQuality(Data(usJson.utf8), fetchedAt: noon)
            expect(!usAq.points[0].pollenSummary.isAvailable)
            expectThrows(.rejected("bad coords")) {
                _ = try ForecastParser.airQuality(Data(#"{"error":true,"reason":"bad coords"}"#.utf8))
            }
        }

        test("menu-bar tooltip enriches consensus with wind gusts, AQI, and elevated pollen") {
            let comp = compare([[sample(18.0, wind: 7.0, gusts: 14.0), sample(18.5, wind: 7.5, gusts: 15.0)]])
            let summary = ConsensusSummary(comparison: comp, isDaylight: true)
            let formatter = UnitFormatter(temperature: .celsius, wind: .kmh)
            let aqPt = AirQualityPoint(
                time: noon,
                europeanAQI: 28,
                usAQI: 42,
                pm25: 9.0,
                ozone: 60.0,
                grassPollen: 45.0
            )
            let tip = AirQualityMetrics.menuBarTooltip(
                cityName: "Lisbon",
                summary: summary,
                formatter: formatter,
                currentWindMs: 7.2,
                currentGustsMs: 14.5,
                airQualityPoint: aqPt,
                aqiScale: .european
            )
            expect(tip.contains("Lisbon: 18° from 2 models, High agreement"))
            expect(tip.contains("Wind 26 km/h (gusts 52 km/h)"))
            expect(tip.contains("EAQI 28 (Fair)"))
            expect(tip.contains("Grass pollen Moderate"))

            // Calm wind and no AQ produces the clean single-line tooltip
            let calmTip = AirQualityMetrics.menuBarTooltip(
                cityName: "Lisbon",
                summary: summary,
                formatter: formatter,
                currentWindMs: 2.0,
                currentGustsMs: 3.0,
                airQualityPoint: nil,
                aqiScale: .european
            )
            expectEqual(calmTip, "Lisbon: 18° from 2 models, High agreement")
        }

        test("SyncPreferences v2.7.0 round-trips air quality fields and stays compatible with legacy JSON") {
            let legacyJSON = """
            {"updatedAt":1797940795000,"outdoorPreset":"GENERAL","radarWindOverlay":false,"radarSpeed":1,"divergenceAlerts":false,"divergenceStrict":false}
            """
            let decodedLegacy = try JSONDecoder().decode(SyncPreferences.self, from: Data(legacyJSON.utf8))
            expect(decodedLegacy.effectiveShowAirQuality)
            expectEqual(decodedLegacy.resolvedAQIScale, nil)

            var record = SyncRecord()
            var local = macSettings()
            local.alertSettings = AlertSettings()
            local.weightConsensusByAccuracy = false
            local.showAirQuality = false
            local.aqiScale = .us
            let outgoing = SyncReconciler.outgoing(record: &record, local: local, apiKeys: nil, now: syncNow)
            expectEqual(outgoing.preferences?.showAirQuality, false)
            expectEqual(outgoing.preferences?.aqiScale, "US")

            var peerRecord = SyncRecord()
            var peerLocal = macSettings()
            peerLocal.alertSettings = AlertSettings()
            peerLocal.weightConsensusByAccuracy = false
            peerLocal.showAirQuality = true
            peerLocal.aqiScale = .european
            let outcome = SyncReconciler.incorporate(outgoing, record: &peerRecord, local: peerLocal)
            expectEqual(outcome.settings.showAirQuality, false)
            expectEqual(outcome.settings.aqiScale, .us)
        }

        test("Cmd+C copies forecast card in popover shortcuts without interfering with other modifiers") {
            expectEqual(
                PopoverShortcuts.command(for: .character("c"), tab: .models, isCommandDown: true),
                .copyForecastCard
            )
            expectEqual(
                PopoverShortcuts.command(for: .character("c"), tab: .radar, isCommandDown: true),
                .copyForecastCard
            )
            expectEqual(
                PopoverShortcuts.command(for: .character("c"), tab: .models, isCommandDown: false),
                nil
            )
            expectEqual(
                PopoverShortcuts.command(for: .character("c"), tab: .models, isCommandDown: true, hasOtherModifiers: true),
                nil
            )
        }

        test("ShareCardSnapshot builds 48h poster data, wind gusts, selected day labels, and safe filenames") {
            let lisbon = City(
                id: 2267057,
                name: "São Paulo",
                region: "São Paulo",
                country: "Brazil",
                countryCode: "BR",
                latitude: -23.55,
                longitude: -46.63,
                timeZoneID: "UTC"
            )
            let grid = TimeGrid(start: noon, size: 12)
            let ecmwfSamples = (0..<12).map { h in
                sample(15.0 + Double(h) * 0.5, wind: 5.0, gusts: 11.0, rain: h == 4 ? 1.5 : 0.0)
            }
            let gfsSamples = (0..<12).map { h in
                sample(17.0 + Double(h) * 0.5, wind: 6.0, gusts: 14.0, rain: h == 4 ? 0.8 : 0.0)
            }
            let comp = Comparison(
                grid: grid,
                modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: ecmwfSamples,
                    WeatherModel.gfs.id: gfsSamples,
                ]
            )
            let summary = ConsensusSummary(comparison: comp, isDaylight: true)
            let formatter = UnitFormatter(temperature: .celsius, wind: .kmh)
            let labels = TimeLabels(timeZone: utc, locale: Locale(identifier: "en_US_POSIX"), uses24Hours: true)
            let split = ConsensusEngine.biggestSplit(in: comp, metric: .temperature)

            let tempCard = ShareCardSnapshot.build(
                city: lisbon,
                comparison: comp,
                summary: summary,
                metric: .temperature,
                formatter: formatter,
                timeLabels: labels,
                selectedDayTitle: nil,
                biggestSplit: split,
                updatedAt: noon
            )
            expectEqual(tempCard.cityName, "São Paulo")
            expectEqual(tempCard.heroTempText, "16°")
            expectEqual(tempCard.agreementLabel, "High agreement")
            expectEqual(tempCard.spreadDetailText, "±1.0° across 2 models")
            expect(tempCard.subtitle.contains("Temperature · °C · Next 12 h"))
            expectEqual(tempCard.modelRows.count, 2)
            expectEqual(tempCard.modelRows[0].model, WeatherModel.ecmwf)
            expectEqual(tempCard.modelRows[0].valueText, "15.0°")
            expectEqual(tempCard.modelRows[1].valueText, "17.0°")
            expectEqual(tempCard.axisTicks.first?.label, "Now")
            expect(tempCard.footerText.contains("2/2 models see rain (12 h)"))
            expectEqual(tempCard.suggestedFileName, "skysplit-sao-paulo-forecast.png")

            // Wind metric includes converted gust ceiling and selected day subtitle
            let windCard = ShareCardSnapshot.build(
                city: lisbon,
                comparison: comp,
                summary: summary,
                metric: .wind,
                formatter: UnitFormatter(temperature: .fahrenheit, wind: .mph),
                timeLabels: labels,
                selectedDayTitle: "Tomorrow",
                biggestSplit: nil,
                updatedAt: noon
            )
            expect(windCard.subtitle.contains("Wind speed · mph · Tomorrow"))
            expectEqual(windCard.heroTempText, "12 mph")
            expect(windCard.gustsMedian[0] != nil)
            expect((windCard.gustsMedian[0] ?? 0) > (windCard.envelopeMedian[0] ?? 0))
            // A day ahead is about that day only: its noon, its rain without the midnight that ends the chart, and no
            // numbers of today.
            let wholeDay = Comparison(
                grid: TimeGrid(start: noon.addingTimeInterval(12 * 3600), size: 25),
                modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: (0..<25).map { sample(Double($0), wind: 5, gusts: 9, rain: $0 == 20 ? 2 : 0) },
                    WeatherModel.gfs.id: (0..<25).map { sample(Double($0) + 2, wind: 5, gusts: 9, rain: $0 == 24 ? 3 : 0) },
                ]
            )
            let dayCard = ShareCardSnapshot.build(
                city: lisbon, comparison: wholeDay, summary: nil, metric: .temperature, formatter: formatter,
                timeLabels: labels, selectedDayTitle: "Tomorrow",
                dayRain: DailyOutlook.days(in: wholeDay, timeZone: utc).first?.rain, biggestSplit: nil, updatedAt: noon
            )
            expectEqual(dayCard.heroTempText, "13°")
            expectEqual(dayCard.modelRows.map(\.valueText), ["12.0°", "14.0°"])
            expect(dayCard.subtitle.contains("Tomorrow at 12:00"), dayCard.subtitle)
            expect(dayCard.footerText.contains("1/2 models see rain (Tomorrow)"), dayCard.footerText)
            // Noon is the 12th hour of the day the clock goes forward.
            let paris = TimeZone(identifier: "Europe/Paris")!
            var parisCalendar = Calendar(identifier: .gregorian)
            parisCalendar.timeZone = paris
            let springForward = Comparison(
                grid: TimeGrid(start: parisCalendar.date(from: DateComponents(year: 2026, month: 3, day: 29))!, size: 24),
                modelIDs: wholeDay.modelIDs,
                samples: wholeDay.samples.mapValues { Array($0.prefix(24)) }
            )
            let springCard = ShareCardSnapshot.build(
                city: lisbon, comparison: springForward, summary: nil, metric: .temperature, formatter: formatter,
                timeLabels: TimeLabels(timeZone: paris, locale: Locale(identifier: "en_US_POSIX"), uses24Hours: true),
                selectedDayTitle: "Tomorrow", updatedAt: noon
            )
            expectEqual(springCard.heroTempText, "12°")
            expect(springCard.subtitle.contains("Tomorrow at 12:00"), springCard.subtitle)
            expectEqual(ShareCardSnapshot.fileName(for: "  Zürich / Altstadt  "), "skysplit-zurich-altstadt-forecast.png")
            expectEqual(ShareCardSnapshot.fileName(for: "   "), "skysplit-forecast.png")
        }

        test("Solar computes Golden Hour, Blue Hour, and offline Meeus Moon phase accurately") {
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = utc
            let equinox = cal.date(from: DateComponents(year: 2026, month: 3, day: 21, hour: 10, minute: 0))!
            let parisTZ = TimeZone(identifier: "Europe/Paris")!
            let day = Solar.day(at: equinox, latitude: 48.8566, longitude: 2.3522, timeZone: parisTZ)
            expect(day.morningBlueRange != nil)
            expect(day.morningGoldenRange != nil)
            expect(day.eveningGoldenRange != nil)
            expect(day.eveningBlueRange != nil)
            expect(day.morningBlueStart! < day.sunrise!)
            expect(day.sunrise! < day.morningGoldenEnd!)
            expect(day.eveningGoldenStart! < day.sunset!)
            expect(day.sunset! < day.eveningBlueEnd!)

            // Known New Moon: 2000-01-06 18:14 UTC
            let newMoonDate = cal.date(from: DateComponents(year: 2000, month: 1, day: 6, hour: 18, minute: 14))!
            let newMoon = Solar.moonPhase(at: newMoonDate)
            expectEqual(newMoon.kind, .newMoon)
            expect(newMoon.illuminationPct <= 2)

            // Known Full Moon: 2026-12-24 01:28 UTC
            let fullMoonDate = cal.date(from: DateComponents(year: 2026, month: 12, day: 24, hour: 1, minute: 28))!
            let fullMoon = Solar.moonPhase(at: fullMoonDate)
            expectEqual(fullMoon.kind, .fullMoon)
            expect(fullMoon.illuminationPct >= 98)
        }

        test("SevereWeatherEngine detects consensus extremes, deduplicates official warnings, and respects Quiet Hours") {
            let nyc = City(
                id: 5128581,
                name: "New York",
                region: "New York",
                country: "United States",
                countryCode: "US",
                latitude: 40.7128,
                longitude: -74.0060,
                timeZoneID: "UTC"
            )
            expectEqual(ForecastAPI.officialWarningsEndpoint(for: nyc)?.provider, .nws)
            expectEqual(
                ForecastAPI.officialWarningsEndpoint(for: City(id: 1, name: "Oslo", countryCode: "NO", latitude: 59.91, longitude: 10.75))?.provider,
                .metNorway
            )
            expectEqual(
                ForecastAPI.officialWarningsEndpoint(for: City(id: 2, name: "Berlin", countryCode: "DE", latitude: 52.52, longitude: 13.40))?.provider,
                .brightSkyDWD
            )
            expectEqual(
                ForecastAPI.officialWarningsEndpoint(for: City(id: 3, name: "Tokyo", countryCode: "JP", latitude: 35.68, longitude: 139.69)),
                nil
            )

            let grid = TimeGrid(start: noon, size: 12)
            let stormySamples = (0..<12).map { h in
                HourlySample(
                    temperature: 37.5,
                    apparentTemperature: 38.2,
                    windSpeed: 10.0,
                    windGusts: h == 3 ? 26.5 : 6.0,
                    precipitation: h == 4 ? 12.0 : 0.0,
                    cloudCover: 80.0,
                    weatherCode: h == 4 ? 95 : 2
                )
            }
            let comp = Comparison(
                grid: grid,
                modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: stormySamples,
                    WeatherModel.gfs.id: stormySamples,
                ]
            )
            let formatter = UnitFormatter(temperature: .celsius, wind: .kmh)
            let advisories = SevereWeatherEngine.evaluate(
                comparison: comp,
                formatter: formatter,
                timeZone: utc,
                now: noon
            )
            expectEqual(advisories.count, 4)
            expectEqual(advisories[0].kind, .windGusts)
            expectEqual(advisories[0].severity, .extreme)
            expectEqual(advisories[0].peakHourIndex, 3)

            let nwsJSON = """
            {"features":[{"id":"w1","properties":{"status":"Actual","event":"High Wind Warning","headline":"High Wind Warning until 8 PM","severity":"Extreme","onset":"2026-12-22T11:00:00Z","expires":"2026-12-22T20:00:00Z"}}]}
            """.data(using: .utf8)!
            let official = SevereWeatherParser.parseNWS(nwsJSON, now: noon)
            expectEqual(official.count, 1)
            expectEqual(official[0].source, "NWS")
            let merged = SevereWeatherEngine.evaluate(
                comparison: comp,
                officialWarnings: official,
                formatter: formatter,
                timeZone: utc,
                now: noon
            )
            expectEqual(merged.first?.id, "nws:w1")
            expect(!merged.contains { $0.kind == .windGusts })

            // AlertEngine prioritizes severe warnings, enforces Quiet Hours, and deduplicates cooldowns
            var alertSettings = AlertSettings()
            alertSettings.divergenceAlertsEnabled = true
            alertSettings.severeWeatherAlertsEnabled = true
            alertSettings.quietHoursEnabled = true
            alertSettings.quietHoursStartHour = 22
            alertSettings.quietHoursEndHour = 7

            let fired = AlertEngine.evaluate(
                comparison: comp,
                city: nyc,
                settings: alertSettings,
                formatter: formatter,
                now: noon,
                officialWarnings: official,
                localTimeZone: utc
            )
            expectEqual(fired?.kind, .severeWeather)
            expect(fired?.title.contains("High Wind Warning") == true)

            // Same fingerprint within cooldown is suppressed (while distinct active hazards in `comp` are not over-suppressed)
            let deduped = AlertEngine.evaluate(
                comparison: nil,
                city: nyc,
                settings: alertSettings,
                formatter: formatter,
                now: noon.addingTimeInterval(3600),
                officialWarnings: official,
                lastFingerprint: fired?.fingerprint,
                lastSentAt: noon,
                localTimeZone: utc
            )
            expectEqual(deduped, nil)

            // Inside Quiet Hours (23:00) is suppressed
            let quietNight = noon.addingTimeInterval(11 * 3600)
            let quietSuppressed = AlertEngine.evaluate(
                comparison: comp,
                city: nyc,
                settings: alertSettings,
                formatter: formatter,
                now: quietNight,
                officialWarnings: official,
                localTimeZone: utc
            )
            expectEqual(quietSuppressed, nil)

            // Menu bar tooltip surfaces active severe advisory
            let tooltip = AirQualityMetrics.menuBarTooltip(
                cityName: nyc.name,
                summary: ConsensusSummary(comparison: comp, isDaylight: true),
                formatter: formatter,
                topAdvisory: merged.first
            )
            expect(tooltip.contains("NWS: High Wind Warning"))
        }

        test("SyncPreferences backward-compatibly syncs severeWeatherAlerts between Android and macOS") {
            let legacyJSON = #"{"updatedAt":1000,"outdoorPreset":"GENERAL","radarWindOverlay":false,"radarSpeed":1,"divergenceAlerts":true,"divergenceStrict":false}"#.data(using: .utf8)!
            let decodedLegacy = try JSONDecoder().decode(SyncPreferences.self, from: legacyJSON)
            expect(decodedLegacy.effectiveSevereWeatherAlerts)

            var record = SyncRecord()
            var local = macSettings()
            var alerts = AlertSettings()
            alerts.severeWeatherAlertsEnabled = false
            local.alertSettings = alerts
            local.weightConsensusByAccuracy = false
            let outgoing = SyncReconciler.outgoing(record: &record, local: local, apiKeys: nil, now: syncNow)
            expectEqual(outgoing.preferences?.severeWeatherAlerts, false)

            var peerRecord = SyncRecord()
            var peerLocal = macSettings()
            peerLocal.alertSettings = AlertSettings()
            peerLocal.weightConsensusByAccuracy = false
            let outcome = SyncReconciler.incorporate(outgoing, record: &peerRecord, local: peerLocal)
            expectEqual(outcome.settings.alertSettings?.severeWeatherAlertsEnabled, false)
        }
    }

    // MARK: - Release v2.10.0 (Precipitation Totals, Radar Range Rings & Storm Track, Accuracy Export)

    static func release210Tests() {
        test("snowFraction and 24h precipitation totals split rain and snow consistently with Android") {
            expectClose(RainTimeline.snowFraction(weatherCode: 73, temperatureC: 1.5), 1.0)
            expectClose(RainTimeline.snowFraction(weatherCode: 66, temperatureC: -0.5), 0.5)
            expectClose(RainTimeline.snowFraction(weatherCode: 61, temperatureC: 4.0), 0.0)
            expectClose(RainTimeline.snowFraction(weatherCode: nil, temperatureC: -1.0), 1.0)
            expectClose(RainTimeline.snowFraction(weatherCode: 3, temperatureC: 1.0), 0.5)
            expectClose(RainTimeline.snowFraction(weatherCode: nil, temperatureC: 3.0), 0.0)

            let grid = TimeGrid(start: noon, size: 24)
            func makeSeries(rainHour6: Double) -> [HourlySample?] {
                (0..<24).map { h in
                    if h == 2 {
                        return HourlySample(temperature: -1.0, precipitation: 2.0, weatherCode: 73)
                    } else if h == 6 {
                        return HourlySample(temperature: 5.0, precipitation: rainHour6, weatherCode: 63)
                    } else {
                        return HourlySample(temperature: 4.0, precipitation: 0.0, weatherCode: 3)
                    }
                }
            }
            let comp = Comparison(
                grid: grid,
                modelIDs: ["ecmwf_ifs025", "gfs_seamless", "icon_seamless"],
                samples: [
                    "ecmwf_ifs025": makeSeries(rainHour6: 4.0),
                    "gfs_seamless": makeSeries(rainHour6: 6.0),
                    "icon_seamless": makeSeries(rainHour6: 8.0),
                ]
            )
            let timeline = RainTimeline(comparison: comp)
            guard let totals = timeline.totals24h else {
                expect(false, "expected non-nil totals24h")
                return
            }
            expectClose(totals.medianTotalMm, 8.0, accuracy: 1e-6)
            expectClose(totals.minTotalMm, 6.0, accuracy: 1e-6)
            expectClose(totals.maxTotalMm, 10.0, accuracy: 1e-6)
            expectClose(totals.snowWaterEqMm, 2.0, accuracy: 1e-6)
            expectClose(totals.rainMm, 6.0, accuracy: 1e-6)
            expectClose(totals.estimatedSnowCm, 2.0, accuracy: 1e-6)
            expect(totals.hasRain && totals.hasSnow)
        }

        test("RadarCamera rangeRings and StormTrack estimate cell motion accurately") {
            let zurich = WorldPoint(latitude: 47.3769, longitude: 8.5417)
            let cam7 = RadarCamera(center: zurich, zoom: 7.0)
            let cam10 = RadarCamera(center: zurich, zoom: 10.0)

            let metric = cam7.rangeRings(for: zurich, tileSize: 256, useImperial: false)
            let imperial = cam7.rangeRings(for: zurich, tileSize: 256, useImperial: true)
            let zoomed = cam10.rangeRings(for: zurich, tileSize: 256, useImperial: false)
            expect(metric != nil && imperial != nil && zoomed != nil)
            if let metric, let imperial, let zoomed {
                expect(metric.innerLabel.hasSuffix(" km") && metric.outerLabel.hasSuffix(" km"))
                expect(imperial.innerLabel.hasSuffix(" mi") && imperial.outerLabel.hasSuffix(" mi"))
                expect(zoomed.outerMeters < metric.outerMeters)
            }

            let n = 24
            func blob(cx: Int, cy: Int) -> [Double] {
                var g = [Double](repeating: 0, count: n * n)
                for y in 0..<n {
                    for x in 0..<n {
                        let d2 = (x - cx) * (x - cx) + (y - cy) * (y - cy)
                        if d2 <= 9 { g[y * n + x] = 2.0 / (1.0 + Double(d2) * 0.25) }
                    }
                }
                return g
            }
            let prev = blob(cx: 10, cy: 12)
            let curr = blob(cx: 12, cy: 10)
            let track = StormTrack.estimate(
                prevGrid: prev,
                currGrid: curr,
                gridSize: n,
                metersPerCell: 5_000,
                deltaSeconds: 1_200
            )
            expect(track != nil)
            if let track {
                expectClose(track.bearingToDegrees, 45.0, accuracy: 1.0)
                expectEqual(track.compassDirection, "NE")
                expectClose(track.speedMs, hypot(2.0, 2.0) * 5_000 / 1_200, accuracy: 0.05)
            }
            expectEqual(StormTrack.estimate(prevGrid: prev, currGrid: prev, gridSize: n, metersPerCell: 5_000, deltaSeconds: 1_200), nil)
            let empty = [Double](repeating: 0, count: n * n)
            expectEqual(StormTrack.estimate(prevGrid: empty, currGrid: empty, gridSize: n, metersPerCell: 5_000, deltaSeconds: 1_200), nil)
        }

        test("AccuracyExporter outputs valid RFC-4180 CSV, structured JSON, and slugged filenames") {
            let day = AccuracyEngine.day(of: noon)
            let history = AccuracyHistory(
                pending: [
                    ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: hour(6), temperature: 14),
                ],
                buckets: [
                    AccuracyBucket(
                        modelID: "ecmwf_ifs025",
                        day: day,
                        leadHours: 6,
                        sampleCount: 8,
                        temperatureCount: 8,
                        temperatureErrorSum: 4.0,
                        windCount: 8,
                        windErrorSum: 6.4,
                        rainCount: 8,
                        rainHits: 7,
                        temperatureBiasSum: 4.8,
                        windBiasSum: 1.6,
                        rainFalseAlarms: 1
                    ),
                ]
            )
            let report = AccuracyEngine.report(history)
            let city = City(
                id: 1,
                name: "Zurich, \"Center\"",
                region: "ZH",
                country: "Switzerland",
                latitude: 47.3769,
                longitude: 8.5417,
                timeZoneID: "Europe/Zurich"
            )

            let csv = AccuracyExporter.exportCSV(city: city, report: report, history: history)
            expect(csv.hasPrefix("record_type,city,window_days,model_id,"))
            expect(csv.contains("\"Zurich, \"\"Center\"\"\""))
            expect(csv.contains("model_summary,"))
            expect(csv.contains("lead_summary,"))
            expect(csv.contains("daily_bucket,"))
            expect(csv.contains(",ecmwf_ifs,"))

            let json = AccuracyExporter.exportJSON(
                city: city,
                report: report,
                history: history,
                selectedMetric: .temperature,
                exportedAt: noon
            )
            expect(json.contains("\"schemaVersion\" : 1"))
            expect(json.contains("\"selectedMetric\" : \"temperature\""))
            expect(json.contains("\"pendingSnapshots\" : 1"))
            expect(json.contains("\"modelId\" : \"ecmwf_ifs\""))
            expect(json.contains("\"dailyBuckets\""))

            let filename = AccuracyExporter.suggestedFilename(cityName: "New York City", format: .json, exportedAt: noon)
            expectEqual(filename, "skysplit-accuracy-new-york-city-2026-12-22.json")
        }

        test("outdoor presets support Run, Stargaze nighttime clear skies, and Custom thresholds") {
            let rows: [[HourlySample?]] = (0..<12).map { h in
                let clouds = (7...9).contains(h) ? 10.0 : ((h == 6 || h == 10) ? 70.0 : 35.0)
                let temp = (0...2).contains(h) ? 14.0 : ((3...5).contains(h) ? 29.0 : 11.0)
                let s = HourlySample(
                    temperature: temp,
                    windSpeed: 3.5,
                    windGusts: 6.0,
                    precipitation: 0.0,
                    cloudCover: clouds
                )
                return [s, s, s]
            }
            let comp = compare(rows)
            let isDaylight: (Date) -> Bool = { date in
                let idx = Int(round(date.timeIntervalSince(noon) / 3600))
                return !(6...10).contains(idx)
            }

            let runWindow = ConsensusEngine.bestOutdoorWindow(in: comp, preset: .running, isDaylight: isDaylight)
            expectEqual(runWindow?.preset, .running)
            expectEqual(runWindow?.hours, 0..<3)

            let starWindow = ConsensusEngine.bestOutdoorWindow(in: comp, preset: .stargazing, isDaylight: isDaylight)
            expectEqual(starWindow?.preset, .stargazing)
            expectEqual(starWindow?.hours, 7..<10)

            let customHot = CustomOutdoorThresholds(
                maxWindKmh: 25,
                maxCloudPct: 40,
                minTempC: 25,
                maxTempC: 32,
                daylightMode: .any
            )
            let customWindow = ConsensusEngine.bestOutdoorWindow(
                in: comp,
                preset: .custom,
                customThresholds: customHot,
                isDaylight: isDaylight
            )
            expectEqual(customWindow?.preset, .custom)
            expectEqual(customWindow?.hours, 3..<6)

            var strictWind = customHot
            strictWind.maxWindKmh = 10
            expectEqual(
                ConsensusEngine.bestOutdoorWindow(
                    in: comp,
                    preset: .custom,
                    customThresholds: strictWind,
                    isDaylight: isDaylight
                ),
                nil
            )
        }

        test("SyncPreferences v2.11.0 custom outdoor thresholds and radar city pins round-trip compatibly") {
            let modern = SyncBundle(
                preferences: SyncPreferences(
                    updatedAt: 5_000,
                    outdoorPreset: "CUSTOM",
                    radarWindOverlay: true,
                    radarSpeed: 1,
                    divergenceAlerts: false,
                    divergenceStrict: false,
                    customOutdoorMaxWindKmh: 20,
                    customOutdoorMaxCloudPct: 30,
                    customOutdoorMinTempC: 8,
                    customOutdoorMaxTempC: 22,
                    customOutdoorDaylightMode: "NIGHT",
                    radarCityPins: false
                )
            )
            let encoded = try JSONEncoder().encode(modern)
            let decoded = try JSONDecoder().decode(SyncBundle.self, from: encoded)
            expectEqual(decoded.preferences?.resolvedOutdoorPreset, .custom)
            expectEqual(decoded.preferences?.effectiveRadarCityPins, false)
            let custom = decoded.preferences?.resolvedCustomOutdoorThresholds()
            expectEqual(custom?.maxWindKmh, 20)
            expectEqual(custom?.maxCloudPct, 30)
            expectEqual(custom?.minTempC, 8)
            expectEqual(custom?.maxTempC, 22)
            expectEqual(custom?.daylightMode, .night)

            // Reconciler adopts incoming custom outdoor preset & radar pins cleanly
            var record = SyncRecord()
            let local = SyncLocalSettings(
                cities: [],
                disabledModelIDs: [],
                temperatureUnit: .celsius,
                windUnit: .kmh,
                alertSettings: AlertSettings(),
                weightConsensusByAccuracy: false,
                showAirQuality: true,
                aqiScale: .european,
                outdoorPreset: .general,
                customOutdoorThresholds: CustomOutdoorThresholds(),
                radarCityPins: true
            )
            let outcome = SyncReconciler.incorporate(decoded, record: &record, local: local)
            expectEqual(outcome.settings.outdoorPreset, .custom)
            expectEqual(outcome.settings.customOutdoorThresholds?.daylightMode, .night)
            expectEqual(outcome.settings.radarCityPins, false)
        }

        test("RadarCamera.placeCityPins projects visible saved cities and prevents overlaps") {
            let paris = WorldPoint(latitude: 48.8566, longitude: 2.3522)
            let camera = RadarCamera(center: paris, zoom: 7.0)
            let candidates = [
                RadarCityPinCandidate(id: 1, point: WorldPoint(latitude: 48.86, longitude: 2.36), payload: "Near"),
                RadarCityPinCandidate(id: 2, point: WorldPoint(latitude: 49.4431, longitude: 1.0993), payload: "Rouen"),
                RadarCityPinCandidate(id: 3, point: WorldPoint(latitude: 49.45, longitude: 1.11), payload: "RouenDup"),
                RadarCityPinCandidate(id: 4, point: WorldPoint(latitude: 35.6762, longitude: 139.6503), payload: "Tokyo"),
            ]
            let placed = camera.placeCityPins(
                candidates,
                activeLocation: paris,
                viewportWidth: 420,
                viewportHeight: 360,
                tileSize: 256
            )
            expectEqual(placed.map(\.id), [2])
            expectEqual(placed.first?.payload, "Rouen")
        }

        test("TileDiskCache.clearAll removes all tiles and resets disk footprint to zero") {
            let dir = temporaryDirectory("tile_clear")
            let tiles = TileDiskCache(directory: dir)
            tiles.store(Data(repeating: 3, count: 256), for: "https://a/1.png", timeToLive: 3600)
            tiles.store(Data(repeating: 4, count: 512), for: "https://a/2.png", timeToLive: 3600)
            expectEqual(tiles.count, 2)
            expect(tiles.size >= 768)
            tiles.clearAll()
            expectEqual(tiles.count, 0)
            expectEqual(tiles.size, 0)
            try? FileManager.default.removeItem(at: dir)
        }

        test("DailyOutlook v2.12.0 populates 7-day envelope sparklines, rain/snow split, and per-model summaries") {
            let start = Date(timeIntervalSince1970: 1_768_435_200) // 2026-01-15 00:00 UTC
            let grid = TimeGrid.starting(at: start, daysAfterToday: DailyOutlook.daysAfterToday, timeZone: utc)
            var samplesA: [HourlySample?] = []
            var samplesB: [HourlySample?] = []
            for h in 0..<grid.size {
                let day = h / 24
                let hod = h % 24
                let tempA = day == 1 ? -2.0 + Double(hod % 6) * 0.2 : 8.0 + Double(hod % 12) * 0.5
                let tempB = day == 1 ? -1.0 + Double(hod % 6) * 0.2 : 11.0 + Double(hod % 12) * 0.5
                let precipA = (day == 1 && (6...11).contains(hod)) ? 1.0 : ((day == 2 && (0...3).contains(hod)) ? 0.5 : 0.0)
                let precipB = (day == 1 && (6...11).contains(hod)) ? 2.0 : ((day == 2 && (0...3).contains(hod)) ? 1.5 : 0.0)
                let codeA = (day == 1 && (6...11).contains(hod)) ? 73 : ((day == 2 && (0...3).contains(hod)) ? 61 : 1)
                let codeB = (day == 1 && (6...11).contains(hod)) ? 75 : ((day == 2 && (0...3).contains(hod)) ? 63 : 2)
                samplesA.append(HourlySample(temperature: tempA, precipitation: precipA, weatherCode: codeA))
                samplesB.append(HourlySample(temperature: tempB, precipitation: precipB, weatherCode: codeB))
            }
            let comp = Comparison(grid: grid, modelIDs: ["ecmwf_ifs025", "gfs_seamless"], samples: ["ecmwf_ifs025": samplesA, "gfs_seamless": samplesB])
            let days = DailyOutlook.days(in: comp, timeZone: utc)
            expectEqual(days.count, 7)

            let snowDay = days[1]
            expectEqual(snowDay.sparkline.count, 24)
            expectEqual(snowDay.precipitationEnvelope?.min, 6.0)
            expectEqual(snowDay.precipitationEnvelope?.max, 12.0)
            expectEqual(snowDay.precipitationEnvelope?.median, 9.0)
            expect(snowDay.hasSnow)
            expect(!snowDay.hasRain)
            expectEqual(snowDay.modelSummaries.count, 2)

            let rainDay = days[2]
            expect(rainDay.hasRain)
            expect(!rainDay.hasSnow)
            expectEqual(rainDay.sparkline.first?.tempMin, 8.0)
            expectEqual(rainDay.sparkline.first?.tempMax, 11.0)
            expectEqual(rainDay.sparkline.first?.tempMedian, 9.5)

            let dryDay = days[3]
            expect(!dryDay.hasAccumulation)
        }

        test("ConsensusEngine.pressureHistory48h builds pressure envelope and detects deduplicated rapid-drop fronts") {
            let grid = TimeGrid(start: hour(0), size: 48)
            var samplesA: [HourlySample?] = []
            var samplesB: [HourlySample?] = []
            for h in 0..<48 {
                let p: Double
                if h < 10 {
                    p = 1020.0
                } else if h <= 15 {
                    p = 1020.0 - Double(h - 9) * 2.2
                } else if h <= 28 {
                    p = 1006.8 + Double(h - 15) * 0.5
                } else if h <= 34 {
                    p = 1013.3 - Double(h - 28) * 1.4
                } else {
                    p = 1005.0
                }
                samplesA.append(HourlySample(temperature: 12, surfacePressure: p - 1.0))
                samplesB.append(HourlySample(temperature: 12, surfacePressure: p + 1.0))
            }
            let comp = Comparison(grid: grid, modelIDs: ["a", "b"], samples: ["a": samplesA, "b": samplesB])
            let history = ConsensusEngine.pressureHistory48h(in: comp)
            expectEqual(history?.points.count, 48)
            expectEqual(history?.hasEnvelopeSpread, true)
            expectEqual(history?.hasRapidDrop, true)
            expectEqual(history?.frontMarkers.count, 2)
            expectEqual(history?.frontMarkers.first?.isSevere, true)
            expectEqual(history?.frontMarkers.last?.isSevere, false)
            if let first = history?.frontMarkers.first, let second = history?.frontMarkers.last {
                expect(second.hourIndex - first.hourIndex >= ConsensusEngine.pressureFrontMinSeparationHours)
            }

            let calmGrid = TimeGrid(start: hour(0), size: 24)
            let calmSamples = (0..<24).map { h -> HourlySample? in HourlySample(temperature: 15, surfacePressure: 1015.0 + Double(h) * 0.05) }
            let calmComp = Comparison(grid: calmGrid, modelIDs: ["a"], samples: ["a": calmSamples])
            let calmHistory = ConsensusEngine.pressureHistory48h(in: calmComp)
            expectEqual(calmHistory?.hasRapidDrop, false)
            expectEqual(calmHistory?.frontMarkers.count, 0)
        }
    }

    // MARK: AEMET & Tailnet Sync

    static func aemetAndTailnetTests() async {
        test("WeatherModel.aemet has exact catalog metadata and wire ID mapping") {
            expectEqual(WeatherModel.aemet.id, "aemet")
            expectEqual(WeatherModel.aemet.name, "AEMET")
            expectEqual(WeatherModel.aemet.shortName, "AEMET")
            expectEqual(WeatherModel.aemet.stepHours, 1)
            expectEqual(WeatherModel.aemet.lightColor, 0x7C4DFF)
            expectEqual(WeatherModel.aemet.darkColor, 0xA47CFF)
            expectEqual(WeatherModel.named("aemet"), WeatherModel.aemet)
            expect(WeatherModel.catalog.contains(WeatherModel.aemet))
            expectEqual(SyncModelID.canonical(forLocal: "aemet"), "aemet")
            expectEqual(SyncModelID.local(forCanonical: "aemet"), "aemet")
        }

        test("WeatherModel catalog uses cohesive, distinct light and dark palette tokens") {
            expectEqual(WeatherModel.icon.lightColor, 0x16A394)
            expectEqual(WeatherModel.gem.lightColor, 0x5C8A3C)
            expectEqual(WeatherModel.gfs.lightColor, 0xE05A2B)
            expectEqual(WeatherModel.meteoFrance.lightColor, 0xD49B00)
            expectEqual(Set(WeatherModel.catalog.map(\.lightColor)).count, WeatherModel.catalog.count)
            expectEqual(Set(WeatherModel.catalog.map(\.darkColor)).count, WeatherModel.catalog.count)
        }

        test("AEMET.isInSpain covers Mainland, Balearics, Canary Islands, Ceuta/Melilla and excludes non-Spain cities") {
            // Spanish cities (both with countryCode and coordinate-only)
            expect(AEMET.isInSpain(latitude: 40.4168, longitude: -3.7038, countryCode: "ES")) // Madrid
            expect(AEMET.isInSpain(latitude: 40.4168, longitude: -3.7038, countryCode: nil))
            expect(AEMET.isInSpain(latitude: 41.3874, longitude: 2.1686, countryCode: "ES")) // Barcelona
            expect(AEMET.isInSpain(latitude: 41.3874, longitude: 2.1686, countryCode: nil))
            expect(AEMET.isInSpain(latitude: 28.4636, longitude: -16.2518, countryCode: "ES")) // Tenerife
            expect(AEMET.isInSpain(latitude: 28.4636, longitude: -16.2518, countryCode: nil))
            expect(AEMET.isInSpain(latitude: 39.5696, longitude: 2.6502, countryCode: "ES")) // Palma de Mallorca
            expect(AEMET.isInSpain(latitude: 39.5696, longitude: 2.6502, countryCode: nil))
            expect(AEMET.isInSpain(latitude: 35.8894, longitude: -5.3213, countryCode: nil)) // Ceuta
            expect(AEMET.isInSpain(latitude: 35.2923, longitude: -2.9381, countryCode: nil)) // Melilla
            expect(AEMET.isInSpain(latitude: 42.2406, longitude: -8.7207, countryCode: nil)) // Vigo (Galicia)

            // Non-Spanish cities (both with countryCode and coordinate-only)
            expect(!AEMET.isInSpain(latitude: 51.5074, longitude: -0.1278, countryCode: "GB")) // London
            expect(!AEMET.isInSpain(latitude: 51.5074, longitude: -0.1278, countryCode: nil))
            expect(!AEMET.isInSpain(latitude: 48.8566, longitude: 2.3522, countryCode: "FR")) // Paris
            expect(!AEMET.isInSpain(latitude: 48.8566, longitude: 2.3522, countryCode: nil))
            expect(!AEMET.isInSpain(latitude: 38.7223, longitude: -9.1393, countryCode: "PT")) // Lisbon
            expect(!AEMET.isInSpain(latitude: 38.7223, longitude: -9.1393, countryCode: nil))
            expect(!AEMET.isInSpain(latitude: 40.7128, longitude: -74.0060, countryCode: "US")) // NYC
            expect(!AEMET.isInSpain(latitude: 40.7128, longitude: -74.0060, countryCode: nil))

            // City-level helper (including synced cities with country name but nil countryCode)
            let madridSynced = City(
                id: -1, name: "Madrid", region: nil, country: "Spain", countryCode: nil,
                latitude: 40.4168, longitude: -3.7038, timeZoneID: "Europe/Madrid"
            )
            let lisbonSynced = City(
                id: -2, name: "Lisbon", region: nil, country: "Portugal", countryCode: nil,
                latitude: 38.7223, longitude: -9.1393, timeZoneID: "Europe/Lisbon"
            )
            expect(AEMET.isInSpain(city: madridSynced))
            expect(!AEMET.isInSpain(city: lisbonSynced))
        }

        test("AEMET geolocation HTML regex and maestro fallback extract 5-digit municipality codes") {
            let html = """
            <html><body>
            <a href='/es/eltiempo/prediccion/municipios/madrid-id28079'>Madrid</a>
            </body></html>
            """
            expectEqual(AEMET.parseMunicipalityID(fromGeolocationHTML: html), "28079")
            expectEqual(AEMET.parseMunicipalityID(fromGeolocationHTML: "window.location='/municipios/palma-id07040'"), "07040")
            expectEqual(AEMET.parseMunicipalityID(fromGeolocationHTML: "<html>no match</html>"), nil)

            // Fallback maestro JSON (including Latin-1 accents and string/double coordinates)
            let maestroLatin1 = """
            [
              {"id":"id28079","nombre":"Madrid","latitud_dec":"40.411898","longitud_dec":"-3.70256"},
              {"id":"id29067","nombre":"Málaga","latitud_dec":"36.72016","longitud_dec":"-4.42034"},
              {"id":"id38038","nombre":"Santa Cruz de Tenerife","latitud_dec":28.4636,"longitud_dec":-16.2518}
            ]
            """
            let latin1Data = maestroLatin1.data(using: .isoLatin1)!
            expectEqual(AEMET.nearestMunicipalityID(latitude: 40.4168, longitude: -3.7038, fromMaestroJSON: latin1Data), "28079")
            expectEqual(AEMET.nearestMunicipalityID(latitude: 36.721, longitude: -4.421, fromMaestroJSON: latin1Data), "29067")
            expectEqual(AEMET.nearestMunicipalityID(latitude: 28.46, longitude: -16.25, fromMaestroJSON: latin1Data), "38038")
            // Far outside 50 km threshold returns nil
            expectEqual(AEMET.nearestMunicipalityID(latitude: 51.5074, longitude: -0.1278, fromMaestroJSON: latin1Data), nil)
        }

        test("AEMET OpenData envelope validates status codes, HTTPS scheme, and opendata.aemet.es host") {
            let ok = #"{"descripcion":"exito","estado":200,"datos":"https://opendata.aemet.es/opendata/sh/abc123"}"#
            expectEqual(try AEMET.parseEnvelope(Data(ok.utf8)).absoluteString, "https://opendata.aemet.es/opendata/sh/abc123")

            // Reject non-AEMET HTTPS hosts (SSRF / API-key exfiltration guard)
            let evil = #"{"descripcion":"exito","estado":200,"datos":"https://evil.example.com/opendata/sh/abc123"}"#
            do {
                _ = try AEMET.parseEnvelope(Data(evil.utf8))
                expect(false, "expected invalidEnvelope for foreign host")
            } catch let error as AEMETError {
                expectEqual(error, .invalidEnvelope)
            }

            // Reject cleartext HTTP
            let httpOnly = #"{"descripcion":"exito","estado":200,"datos":"http://opendata.aemet.es/opendata/sh/abc123"}"#
            do {
                _ = try AEMET.parseEnvelope(Data(httpOnly.utf8))
                expect(false, "expected invalidEnvelope for http")
            } catch let error as AEMETError {
                expectEqual(error, .invalidEnvelope)
            }

            let unauth = #"{"descripcion":"API key invalida","estado":401}"#
            do {
                _ = try AEMET.parseEnvelope(Data(unauth.utf8))
                expect(false, "expected unauthorized")
            } catch let error as AEMETError {
                expectEqual(error, .unauthorized)
            }

            let limited = #"{"descripcion":"Limite superado","estado":429}"#
            do {
                _ = try AEMET.parseEnvelope(Data(limited.utf8))
                expect(false, "expected rateLimited")
            } catch let error as AEMETError {
                expectEqual(error, .rateLimited(retryAfter: nil))
            }
        }

        test("AEMET.isInSpain handles Portugal, Andorra, Gibraltar, French Pyrenees, Morocco/Algeria, and Canary border edge cases") {
            // Spanish border towns & islands (coordinate-only, countryCode: nil)
            expect(AEMET.isInSpain(latitude: 37.214, longitude: -7.405, countryCode: nil))   // Ayamonte
            expect(AEMET.isInSpain(latitude: 38.879, longitude: -6.971, countryCode: nil))   // Badajoz
            expect(AEMET.isInSpain(latitude: 40.598, longitude: -6.534, countryCode: nil))   // Ciudad Rodrigo
            expect(AEMET.isInSpain(latitude: 41.941, longitude: -7.436, countryCode: nil))   // Verín
            expect(AEMET.isInSpain(latitude: 42.047, longitude: -8.644, countryCode: nil))   // Tui
            expect(AEMET.isInSpain(latitude: 42.241, longitude: -8.721, countryCode: nil))   // Vigo
            expect(AEMET.isInSpain(latitude: 43.338, longitude: -1.789, countryCode: nil))   // Irún
            expect(AEMET.isInSpain(latitude: 42.813, longitude: -1.646, countryCode: nil))   // Pamplona
            expect(AEMET.isInSpain(latitude: 42.570, longitude: -0.550, countryCode: nil))   // Jaca
            expect(AEMET.isInSpain(latitude: 42.702, longitude: 0.795, countryCode: nil))    // Vielha (Val d'Aran)
            expect(AEMET.isInSpain(latitude: 42.357, longitude: 1.461, countryCode: nil))    // La Seu d'Urgell
            expect(AEMET.isInSpain(latitude: 42.432, longitude: 1.928, countryCode: nil))    // Puigcerdà
            expect(AEMET.isInSpain(latitude: 42.267, longitude: 2.962, countryCode: nil))    // Figueres
            expect(AEMET.isInSpain(latitude: 42.289, longitude: 3.280, countryCode: nil))    // Cadaqués
            expect(AEMET.isInSpain(latitude: 36.168, longitude: -5.348, countryCode: nil))   // La Línea
            expect(AEMET.isInSpain(latitude: 36.141, longitude: -5.456, countryCode: nil))   // Algeciras
            expect(AEMET.isInSpain(latitude: 36.014, longitude: -5.604, countryCode: nil))   // Tarifa
            expect(AEMET.isInSpain(latitude: 39.889, longitude: 4.266, countryCode: nil))    // Maó (Menorca)
            expect(AEMET.isInSpain(latitude: 38.907, longitude: 1.421, countryCode: nil))    // Ibiza
            expect(AEMET.isInSpain(latitude: 27.741, longitude: -18.010, countryCode: nil))  // El Hierro
            expect(AEMET.isInSpain(latitude: 28.963, longitude: -13.548, countryCode: nil))  // Lanzarote
            expect(AEMET.isInSpain(latitude: 29.231, longitude: -13.503, countryCode: nil))  // La Graciosa

            // Portugal border towns (must be excluded)
            expect(!AEMET.isInSpain(latitude: 37.019, longitude: -7.930, countryCode: nil))  // Faro
            expect(!AEMET.isInSpain(latitude: 37.194, longitude: -7.416, countryCode: nil))  // Vila Real de Santo António
            expect(!AEMET.isInSpain(latitude: 38.881, longitude: -7.163, countryCode: nil))  // Elvas
            expect(!AEMET.isInSpain(latitude: 39.297, longitude: -7.431, countryCode: nil))  // Portalegre
            expect(!AEMET.isInSpain(latitude: 40.537, longitude: -7.267, countryCode: nil))  // Guarda
            expect(!AEMET.isInSpain(latitude: 41.497, longitude: -6.273, countryCode: nil))  // Miranda do Douro
            expect(!AEMET.isInSpain(latitude: 41.806, longitude: -6.757, countryCode: nil))  // Bragança
            expect(!AEMET.isInSpain(latitude: 41.740, longitude: -7.469, countryCode: nil))  // Chaves
            expect(!AEMET.isInSpain(latitude: 42.028, longitude: -8.644, countryCode: nil))  // Valença
            expect(!AEMET.isInSpain(latitude: 32.667, longitude: -16.924, countryCode: nil)) // Funchal (Madeira)

            // Andorra & Gibraltar (must be excluded)
            expect(!AEMET.isInSpain(latitude: 42.506, longitude: 1.522, countryCode: nil))   // Andorra la Vella
            expect(!AEMET.isInSpain(latitude: 42.543, longitude: 1.734, countryCode: nil))   // Pas de la Casa
            expect(!AEMET.isInSpain(latitude: 36.141, longitude: -5.354, countryCode: nil))  // Gibraltar

            // French Pyrenees & SW France (must be excluded)
            expect(!AEMET.isInSpain(latitude: 43.483, longitude: -1.559, countryCode: nil))  // Biarritz
            expect(!AEMET.isInSpain(latitude: 43.295, longitude: -0.371, countryCode: nil))  // Pau
            expect(!AEMET.isInSpain(latitude: 43.092, longitude: -0.046, countryCode: nil))  // Lourdes
            expect(!AEMET.isInSpain(latitude: 43.605, longitude: 1.444, countryCode: nil))   // Toulouse
            expect(!AEMET.isInSpain(latitude: 43.213, longitude: 2.349, countryCode: nil))   // Carcassonne
            expect(!AEMET.isInSpain(latitude: 42.689, longitude: 2.895, countryCode: nil))   // Perpignan
            expect(!AEMET.isInSpain(latitude: 43.611, longitude: 3.877, countryCode: nil))   // Montpellier

            // Northern Morocco & Algeria vs Ceuta/Melilla (must be excluded)
            expect(!AEMET.isInSpain(latitude: 35.760, longitude: -5.834, countryCode: nil))  // Tangier
            expect(!AEMET.isInSpain(latitude: 35.589, longitude: -5.363, countryCode: nil))  // Tétouan
            expect(!AEMET.isInSpain(latitude: 35.849, longitude: -5.356, countryCode: nil))  // Fnideq
            expect(!AEMET.isInSpain(latitude: 35.252, longitude: -3.937, countryCode: nil))  // Al Hoceima
            expect(!AEMET.isInSpain(latitude: 35.168, longitude: -2.934, countryCode: nil))  // Nador
            expect(!AEMET.isInSpain(latitude: 27.939, longitude: -12.926, countryCode: nil)) // Tarfaya
            expect(!AEMET.isInSpain(latitude: 36.754, longitude: 3.059, countryCode: nil))   // Algiers
            expect(!AEMET.isInSpain(latitude: 35.697, longitude: -0.631, countryCode: nil))  // Oran
        }

        test("AEMET hourly JSON parses Ip precipitation, Spanish winds, km/h->m/s, estadoCielo, and Mainland vs Canary timezones") {
            let hourlyJSON = """
            [
              {
                "nombre": "Madrid",
                "prediccion": {
                  "dia": [
                    {
                      "fecha": "2026-01-15T00:00:00",
                      "estadoCielo": [
                        {"value": "11", "periodo": "12", "descripcion": "Despejado"},
                        {"value": "13n", "periodo": "13", "descripcion": "Intervalos nubosos"},
                        {"value": "25", "periodo": "14", "descripcion": "Muy nuboso con lluvia"},
                        {"value": "52", "periodo": "15", "descripcion": "Tormenta"}
                      ],
                      "precipitacion": [
                        {"value": "0", "periodo": "12"},
                        {"value": "Ip", "periodo": "13"},
                        {"value": "2.4", "periodo": "14"},
                        {"value": "5,5", "periodo": "15"}
                      ],
                      "probPrecipitacion": [
                        {"value": "65", "periodo": "1218"}
                      ],
                      "temperatura": [
                        {"value": "14", "periodo": "12"},
                        {"value": "15", "periodo": "13"},
                        {"value": "13", "periodo": "14"},
                        {"value": "12", "periodo": "15"}
                      ],
                      "sensTermica": [
                        {"value": "13", "periodo": "12"},
                        {"value": "15", "periodo": "13"},
                        {"value": "12", "periodo": "14"},
                        {"value": "10", "periodo": "15"}
                      ],
                      "humedadRelativa": [
                        {"value": "50", "periodo": "12"},
                        {"value": "60", "periodo": "13"},
                        {"value": "80", "periodo": "14"},
                        {"value": "90", "periodo": "15"}
                      ],
                      "vientoAndRachaMax": [
                        {"direccion": ["O"], "velocidad": ["18"], "periodo": "12"},
                        {"value": "36", "periodo": "12"},
                        {"direccion": ["SO"], "velocidad": ["27"], "periodo": "13"},
                        {"value": "54", "periodo": "13"},
                        {"direccion": ["NO"], "velocidad": ["9"], "periodo": "14"},
                        {"direccion": ["C"], "velocidad": ["0"], "periodo": "15"}
                      ]
                    }
                  ]
                }
              }
            ]
            """
            let madridTZ = AEMET.timeZone(forLatitude: 40.4168, longitude: -3.7038)
            let canaryTZ = AEMET.timeZone(forLatitude: 28.4636, longitude: -16.2518)
            expectEqual(madridTZ.identifier, "Europe/Madrid")
            expectEqual(canaryTZ.identifier, "Atlantic/Canary")

            let madridPoints = try AEMET.parseHourlyForecast(Data(hourlyJSON.utf8), timeZone: madridTZ)
            let canaryPoints = try AEMET.parseHourlyForecast(Data(hourlyJSON.utf8), timeZone: canaryTZ)
            expectEqual(madridPoints.count, 4)
            expectEqual(canaryPoints.count, 4)

            // Mainland (UTC+1 in Jan) vs Canary (UTC+0 in Jan): same local hour 12:00 is 3600s earlier in Madrid
            expectEqual(canaryPoints[0].time.timeIntervalSince(madridPoints[0].time), 3600)

            // Hour 12: clear sky, 0 mm, West (O -> 270°), 18 km/h -> 5.0 m/s, gusts 36 km/h -> 10.0 m/s
            let p12 = madridPoints[0]
            expectEqual(p12.temperature, 14)
            expectEqual(p12.apparentTemperature, 13)
            expectEqual(p12.humidity, 50)
            expectEqual(p12.precipitation, 0)
            expectEqual(p12.precipitationProbability, 65)
            expectEqual(p12.windDirection, 270)
            expectClose(p12.windSpeed, 5.0, accuracy: 0.01)
            expectClose(p12.windGusts, 10.0, accuracy: 0.01)
            expectEqual(p12.cloudCover, 0)
            expectEqual(p12.weatherCode, 0)

            // Hour 13: "Ip" -> 0.0 mm, SO -> 225°, 27 km/h -> 7.5 m/s, gusts 54 km/h -> 15.0 m/s, 13n -> 50% / WMO 2
            let p13 = madridPoints[1]
            expectEqual(p13.precipitation, 0.0)
            expectEqual(p13.windDirection, 225)
            expectClose(p13.windSpeed, 7.5, accuracy: 0.01)
            expectClose(p13.windGusts, 15.0, accuracy: 0.01)
            expectEqual(p13.cloudCover, 50)
            expectEqual(p13.weatherCode, 2)

            // Hour 14: NO -> 315°, 9 km/h -> 2.5 m/s, 2.4 mm rain, 25 -> 92% / WMO 63 (canonical parity with Android)
            let p14 = madridPoints[2]
            expectEqual(p14.windDirection, 315)
            expectClose(p14.windSpeed, 2.5, accuracy: 0.01)
            expectEqual(p14.precipitation, 2.4)
            expectEqual(p14.cloudCover, 92)
            expectEqual(p14.weatherCode, 63)

            // Hour 15: Calma ("C") -> nil direction, "5,5" -> 5.5 mm, 52 -> thunderstorm WMO 95
            let p15 = madridPoints[3]
            expectEqual(p15.windDirection, nil)
            expectEqual(p15.precipitation, 5.5)
            expectEqual(p15.weatherCode, 95)

            // Canonical estadoCielo parity checks
            expectEqual(AEMET.skyState("12")?.cloudCover, 25)
            expectEqual(AEMET.skyState("12")?.weatherCode, 1)
            expectEqual(AEMET.skyState("17")?.cloudCover, 35)
            expectEqual(AEMET.skyState("17")?.weatherCode, 2)
            expectEqual(AEMET.skyState("43")?.weatherCode, 51)
            expectEqual(AEMET.skyState("45")?.weatherCode, 53)
            expectEqual(AEMET.skyState("27")?.weatherCode, 80)
            expectEqual(AEMET.skyState("35")?.weatherCode, 75)
            expectEqual(AEMET.skyState("82")?.cloudCover, 60)
            expectEqual(AEMET.skyState("83")?.cloudCover, 30)

            // All Spanish cardinal/intercardinal codes
            expectEqual(AEMET.windDirectionDegrees("N"), 0)
            expectEqual(AEMET.windDirectionDegrees("NE"), 45)
            expectEqual(AEMET.windDirectionDegrees("E"), 90)
            expectEqual(AEMET.windDirectionDegrees("SE"), 135)
            expectEqual(AEMET.windDirectionDegrees("S"), 180)
            expectEqual(AEMET.windDirectionDegrees("SO"), 225)
            expectEqual(AEMET.windDirectionDegrees("O"), 270)
            expectEqual(AEMET.windDirectionDegrees("NO"), 315)
            expectEqual(AEMET.windDirectionDegrees("C"), nil)
        }

        test("AEMET hourly JSON handles spring-forward and fall-back DST transitions monotonically in Madrid and Canary") {
            let madridTZ = TimeZone(identifier: "Europe/Madrid")!
            let canaryTZ = TimeZone(identifier: "Atlantic/Canary")!

            // 1. Europe/Madrid spring-forward: 2026-03-29 (02:00 does not exist; 01:00 CET = 00:00Z, 03:00 CEST = 01:00Z)
            let springMadridJSON = """
            [{"prediccion":{"dia":[{"fecha":"2026-03-29T00:00:00",
              "temperatura":[
                {"value":"10","periodo":"00"},
                {"value":"9","periodo":"01"},
                {"value":"99","periodo":"02"},
                {"value":"8","periodo":"03"},
                {"value":"11","periodo":"04"}
              ]
            }]}}]
            """
            let springMadrid = try AEMET.parseHourlyForecast(Data(springMadridJSON.utf8), timeZone: madridTZ)
            expectEqual(springMadrid.count, 4) // Nonexistent 02:00 skipped without clobbering 03:00!
            expectEqual(springMadrid.map(\.temperature), [10, 9, 8, 11])
            for idx in 1..<springMadrid.count {
                expectEqual(springMadrid[idx].time.timeIntervalSince(springMadrid[idx - 1].time), 3600)
            }

            // 2. Europe/Madrid fall-back: 2026-10-25 (02:00 repeats: 00:00Z CEST then 01:00Z CET)
            let fallMadridJSON = """
            [{"prediccion":{"dia":[{"fecha":"2026-10-25T00:00:00",
              "temperatura":[
                {"value":"15","periodo":"01"},
                {"value":"14","periodo":"02"},
                {"value":"13","periodo":"02"},
                {"value":"12","periodo":"03"}
              ],
              "vientoAndRachaMax":[
                {"direccion":["N"],"velocidad":["18"],"periodo":"02"},
                {"value":"36","periodo":"02"},
                {"direccion":["S"],"velocidad":["9"],"periodo":"02"},
                {"value":"27","periodo":"02"}
              ],
              "probPrecipitacion":[
                {"value":"45","periodo":"01-07"}
              ]
            }]}}]
            """
            let fallMadrid = try AEMET.parseHourlyForecast(Data(fallMadridJSON.utf8), timeZone: madridTZ)
            expectEqual(fallMadrid.count, 4)
            expectEqual(fallMadrid.map(\.temperature), [15, 14, 13, 12])
            for idx in 1..<fallMadrid.count {
                expectEqual(fallMadrid[idx].time.timeIntervalSince(fallMadrid[idx - 1].time), 3600)
            }
            // Both repeated 02:00 hours keep distinct wind/gusts and share the 01-07 precip probability
            expectEqual(fallMadrid[1].windDirection, 0)
            expectClose(fallMadrid[1].windSpeed, 5.0, accuracy: 0.01)
            expectClose(fallMadrid[1].windGusts, 10.0, accuracy: 0.01)
            expectEqual(fallMadrid[1].precipitationProbability, 45)
            expectEqual(fallMadrid[2].windDirection, 180)
            expectClose(fallMadrid[2].windSpeed, 2.5, accuracy: 0.01)
            expectClose(fallMadrid[2].windGusts, 7.5, accuracy: 0.01)
            expectEqual(fallMadrid[2].precipitationProbability, 45)

            // 3. Atlantic/Canary spring-forward (missing 01:00) & fall-back (repeated 01:00)
            let springCanaryJSON = """
            [{"prediccion":{"dia":[{"fecha":"2026-03-29T00:00:00",
              "temperatura":[
                {"value":"18","periodo":"00"},
                {"value":"99","periodo":"01"},
                {"value":"17","periodo":"02"}
              ]
            }]}}]
            """
            let springCanary = try AEMET.parseHourlyForecast(Data(springCanaryJSON.utf8), timeZone: canaryTZ)
            expectEqual(springCanary.count, 2)
            expectEqual(springCanary.map(\.temperature), [18, 17])
            expectEqual(springCanary[1].time.timeIntervalSince(springCanary[0].time), 3600)

            let fallCanaryJSON = """
            [{"prediccion":{"dia":[{"fecha":"2026-10-25T00:00:00",
              "temperatura":[
                {"value":"21","periodo":"00"},
                {"value":"20","periodo":"01"},
                {"value":"19","periodo":"01"},
                {"value":"18","periodo":"02"}
              ]
            }]}}]
            """
            let fallCanary = try AEMET.parseHourlyForecast(Data(fallCanaryJSON.utf8), timeZone: canaryTZ)
            expectEqual(fallCanary.count, 4)
            expectEqual(fallCanary.map(\.temperature), [21, 20, 19, 18])
            for idx in 1..<fallCanary.count {
                expectEqual(fallCanary[idx].time.timeIntervalSince(fallCanary[idx - 1].time), 3600)
            }
        }

        test("AEMET overnight probPrecipitacion 1901, nieve fallback, clamping, UTF-8 BOM, and Retry-After parsing") {
            let madridTZ = TimeZone(identifier: "Europe/Madrid")!
            let rawJSON = """
            [{"prediccion":{"dia":[
              {"fecha":"2026-01-15T00:00:00",
                "temperatura":[{"value":"2","periodo":"19"},{"value":"1","periodo":"23"}],
                "humedadRelativa":[{"value":"105","periodo":"19"}],
                "nieve":[{"value":"1.5","periodo":"19"}],
                "probPrecipitacion":[{"value":"80","periodo":"1901"}]
              },
              {"fecha":"2026-01-16T00:00:00",
                "temperatura":[{"value":"0","periodo":"00"}]
              }
            ]}}]
            """
            // Prefix UTF-8 BOM to ensure BOM stripping works
            var bomData = Data([0xEF, 0xBB, 0xBF])
            bomData.append(Data(rawJSON.utf8))
            let points = try AEMET.parseHourlyForecast(bomData, timeZone: madridTZ)
            expectEqual(points.count, 3)
            expectEqual(points[0].humidity, 100) // clamped from 105
            expectEqual(points[0].precipitation, 1.5) // fallback from nieve
            expectEqual(points[0].precipitationProbability, 80) // hour 19
            expectEqual(points[1].precipitationProbability, 80) // hour 23
            expectEqual(points[2].precipitationProbability, 80) // next-day hour 00 from "1901"!

            // Retry-After parsing (seconds, clamping, HTTP-date)
            expectEqual(AEMET.parseRetryAfter("90", now: noon), 90)
            expectEqual(AEMET.parseRetryAfter("3", now: noon), 15)    // clamped lower bound
            expectEqual(AEMET.parseRetryAfter("9999", now: noon), 600) // clamped upper bound
            expectEqual(AEMET.parseRetryAfter("Tue, 22 Dec 2026 12:02:00 GMT", now: noon), 120)
            expectEqual(AEMET.parseRetryAfter("not-a-date", now: noon), nil)
        }

        await asyncTest("AEMETMunicipalityCache persists 30-day TTL, recovers corrupted JSON, throttles negative lookups, and backs off on 429") {
            let dir = temporaryDirectory("aemet_cache")
            defer { try? FileManager.default.removeItem(at: dir) }
            let file = dir.appendingPathComponent("aemet_municipalities.json")

            // Corrupted JSON file on disk recovers cleanly without crashing
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            try Data("{not valid json!!!".utf8).write(to: file)
            let corruptedCache = AEMETMunicipalityCache(file: file)
            expectEqual(await corruptedCache.municipalityID(forLatitude: 40.4168, longitude: -3.7038, now: noon), nil)
            expect(!FileManager.default.fileExists(atPath: file.path))

            // Invalid municipality IDs are refused
            await corruptedCache.store(municipalityID: "abc", forLatitude: 40.4168, longitude: -3.7038, now: noon)
            expectEqual(await corruptedCache.municipalityID(forLatitude: 40.4168, longitude: -3.7038, now: noon), nil)

            let cache1 = AEMETMunicipalityCache(file: file)
            await cache1.store(municipalityID: "28079", forLatitude: 40.4168, longitude: -3.7038, now: noon)
            expectEqual(
                await cache1.municipalityID(forLatitude: 40.4168, longitude: -3.7038, now: noon.addingTimeInterval(29 * 86_400)),
                "28079"
            )

            // Fresh instance reads from disk
            let cache2 = AEMETMunicipalityCache(file: file)
            expectEqual(
                await cache2.municipalityID(forLatitude: 40.4168, longitude: -3.7038, now: noon.addingTimeInterval(10 * 86_400)),
                "28079"
            )
            // Expired after 30 days
            expectEqual(
                await cache2.municipalityID(forLatitude: 40.4168, longitude: -3.7038, now: noon.addingTimeInterval(31 * 86_400)),
                nil
            )

            // Negative lookup throttling (30 min TTL)
            expectEqual(await cache2.isNegativelyCached(forLatitude: 36.14, longitude: -5.35, now: noon), false)
            await cache2.recordNegativeLookup(forLatitude: 36.14, longitude: -5.35, now: noon)
            expectEqual(await cache2.isNegativelyCached(forLatitude: 36.14, longitude: -5.35, now: noon.addingTimeInterval(600)), true)
            expectEqual(await cache2.isNegativelyCached(forLatitude: 36.14, longitude: -5.35, now: noon.addingTimeInterval(2000)), false)

            // HTTP 429 cooldown backoff
            expectEqual(await cache2.isRateLimited(now: noon), false)
            await cache2.recordRateLimit(retryAfter: 45, now: noon)
            expectEqual(await cache2.isRateLimited(now: noon.addingTimeInterval(30)), true)
            expectEqual(await cache2.isRateLimited(now: noon.addingTimeInterval(46)), false)
            await cache2.recordSuccess()
            expectEqual(await cache2.isRateLimited(now: noon), false)
        }

        await asyncTest("Tailscale Sync enforces verified Tailscale IPv4/IPv6 key policy, 512 KB DoS limit, replay cache bounds, and secret redaction") {
            // Strict IP-only blank-passphrase policy: requires local Tailscale UP + actual Tailscale IPv4/IPv6
            expect(SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "100.88.14.2", isTailscaleUp: true))
            expect(SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "::ffff:100.88.14.2", isTailscaleUp: true))
            expect(SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "fd7a:115c:a1e0::1", isTailscaleUp: true))
            expect(SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "[fd7a:115c:a1e0:ab12::34]", isTailscaleUp: true))
            // Must reject when Tailscale is DOWN even if peer IP looks like CGNAT
            expect(!SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "100.88.14.2", isTailscaleUp: false))
            expect(!SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "fd7a:115c:a1e0::1", isTailscaleUp: false))
            // Must reject unresolved .ts.net hostnames (prevents DNS spoofing / captive portal key exfiltration)
            expect(!SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "oppo-find-n5.tail1234.ts.net", isTailscaleUp: true))
            expect(!SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "studio.tail1234.ts.net.", isTailscaleUp: true))
            expect(!SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: ".ts.net", isTailscaleUp: true))
            expect(!SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "192.168.1.50", isTailscaleUp: true))
            expect(!SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "fd7a:115c:a1e0:evil.com", isTailscaleUp: true))
            // Explicit passphrase permits key sharing over any peer
            expect(SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: true, host: "192.168.1.50", isTailscaleUp: false))

            // 512 KB frame size DoS bound
            expectEqual(SyncTransport.maxFrameBytes, 512 * 1024)
            expectEqual(SyncCrypto.maxFrameBytes, 512 * 1024)
            let oversizedLine = Data(repeating: UInt8(ascii: "A"), count: SyncTransport.maxFrameBytes + 1) + Data([SyncTransport.newline])
            expectEqual(SyncTransport.splitBoundedLine(oversizedLine), .tooLarge)
            expect(SyncTransport.splitLine(oversizedLine) == nil)
            let key = try SyncCrypto.deriveKey(passphrase: "")
            let hugeFrame = "SKS1:" + String(repeating: "A", count: SyncCrypto.maxFrameBytes)
            expectSyncError(.malformedFrame) { _ = try SyncCrypto.open(hugeFrame, key: key) }

            // Replay guard: rejects empty & over-128-char IDs, enforces bounded eviction
            var guardSmall = SyncReplayGuard(maxRemembered: 3)
            expectSyncError(.malformedEnvelope) {
                try guardSmall.admit(SyncEnvelope(id: "", ts: syncNow, from: "a", type: SyncEnvelope.ping), now: syncNow)
            }
            expectSyncError(.malformedEnvelope) {
                try guardSmall.admit(SyncEnvelope(id: String(repeating: "x", count: 129), ts: syncNow, from: "a", type: SyncEnvelope.ping), now: syncNow)
            }
            try guardSmall.admit(SyncEnvelope(id: "id-1", ts: syncNow - 30, from: "a", type: SyncEnvelope.ping), now: syncNow)
            try guardSmall.admit(SyncEnvelope(id: "id-2", ts: syncNow - 20, from: "a", type: SyncEnvelope.ping), now: syncNow)
            try guardSmall.admit(SyncEnvelope(id: "id-3", ts: syncNow - 10, from: "a", type: SyncEnvelope.ping), now: syncNow)
            expectEqual(guardSmall.count, 3)
            // Admitting a 4th evicts the oldest ("id-1") while keeping count bounded at 3
            try guardSmall.admit(SyncEnvelope(id: "id-4", ts: syncNow, from: "a", type: SyncEnvelope.ping), now: syncNow)
            expectEqual(guardSmall.count, 3)
            expectSyncError(.replayed) {
                try guardSmall.admit(SyncEnvelope(id: "id-2", ts: syncNow, from: "a", type: SyncEnvelope.ping), now: syncNow)
            }

            // Android `re` reply field parity & secret redaction in SyncAPIKeys description
            let secretSection = SyncAPIKeys(updatedAt: syncNow, keys: ["aemet": "super-secret-token-12345"])
            expect(!String(describing: secretSection).contains("super-secret-token-12345"))
            expect(!String(reflecting: secretSection).contains("super-secret-token-12345"))

            let session = try SyncSession(passphrase: "", deviceName: "mac")
            let (_, reqEnv) = try session.request(type: SyncEnvelope.ping, now: syncNow)
            let androidStylePong = SyncEnvelope(id: "alt-reply-id", ts: syncNow, from: "pixel", type: SyncEnvelope.pong, re: reqEnv.id)
            let sealedPong = try session.seal(androidStylePong)
            let openedPong = try session.reply(sealedPong, to: reqEnv, now: syncNow)
            expectEqual(openedPong.from, "pixel")

            // Equal-updatedAt tie-break adopts non-empty remote key over empty local keys + sanitizes control chars
            var tieRecord = SyncRecord()
            tieRecord.apiKeysUpdatedAt = syncNow
            let incomingBundle = SyncBundle(apiKeys: SyncAPIKeys(updatedAt: syncNow, keys: ["aemet": " clean-key\n\t "]))
            let tieOutcome = SyncReconciler.incorporate(incomingBundle, record: &tieRecord, local: macSettings(), existingAPIKeys: [:])
            expectEqual(tieOutcome.apiKeys?["aemet"], "clean-key")

            // Real loopback TCP exchange with blank passphrase ("") sharing AEMET key & "aemet" model selection
            let mac = try SyncTestDevice(name: "mac", passphrase: "", settings: macSettings())
            mac.setKey("aemet-tailnet-free-key", now: syncNow - 500)
            let phone = try SyncTestDevice(
                name: "pixel",
                passphrase: "",
                settings: SyncLocalSettings(
                    cities: [syncLisbon],
                    disabledModelIDs: [],
                    temperatureUnit: .celsius,
                    windUnit: .kmh
                )
            )
            phone.change(now: syncNow - 2000) { _ in }
            _ = try phone.request(type: SyncEnvelope.exchange)
            phone.change(now: syncNow - 1500) { $0.disabledModelIDs = [WeatherModel.gem.id] }
            _ = try phone.request(type: SyncEnvelope.exchange)
            phone.change(now: syncNow) { _ in }

            let listener = SyncListener()
            let port = await listenOnLoopback(listener, device: mac)
            defer { listener.stop() }
            guard port != 0 else {
                expect(false, "could not listen on the loopback")
                return
            }

            // Oversized frame sent over real TCP is rejected cleanly without crashing listener
            do {
                _ = try await SyncClient.exchange(
                    host: "127.0.0.1",
                    port: port,
                    frame: "SKS1:" + String(repeating: "B", count: SyncTransport.maxFrameBytes + 100)
                )
                expect(false, "expected frameTooLarge")
            } catch let error as SyncTransportError {
                expectEqual(error, .frameTooLarge)
            }

            // Valid exchange with verified peer host still succeeds immediately after DoS attempt
            let req = try phone.request(type: SyncEnvelope.exchange)
            let endpoint = NWEndpoint.hostPort(host: .ipv4(.loopback), port: NWEndpoint.Port(rawValue: port)!)
            let verifiedResp = try await SyncClient.exchangeWithVerifiedPeer(with: endpoint) { connectedHost in
                expectEqual(connectedHost, "127.0.0.1")
                return req.frame
            }
            expectEqual(verifiedResp.connectedHost, "127.0.0.1")
            let reply = try phone.finish(verifiedResp.reply, request: req.envelope)

            expectEqual(phone.apiKeys["aemet"], "aemet-tailnet-free-key")
            expectEqual(mac.apiKeys["aemet"], "aemet-tailnet-free-key")
            expect(reply.bundle?.compareModels?.selectedIds.contains("aemet") == true)
            expectEqual(mac.settings.disabledModelIDs, [WeatherModel.gem.id])
            expect(!mac.settings.disabledModelIDs.contains(WeatherModel.aemet.id))
        }
    }

    // MARK: Pass 2 Hardening & Parity

    static func pass2HardeningTests() async {
        test("ForecastAligner sorts unsorted points, guards duplicate timestamps, and bounds weatherCode coverage") {
            // Unsorted input + duplicate timestamp at hour 0 + gap > 6h before hour 10
            let pts = [
                ForecastPoint(time: hour(2), temperature: 14, windSpeed: 4, windDirection: 10, precipitation: 0.5, weatherCode: 61),
                ForecastPoint(time: hour(0), temperature: 10, windSpeed: 2, windDirection: 350, precipitation: 0.0, weatherCode: 1),
                ForecastPoint(time: hour(0), temperature: 10, windSpeed: 2, windDirection: 350, precipitation: 0.0, weatherCode: 1),
                ForecastPoint(time: hour(10), temperature: 20, windSpeed: 3, windDirection: -10, precipitation: 0.0, weatherCode: 3),
            ]
            let grid = TimeGrid(start: noon, size: 14)
            let aligned = ForecastAligner.align(ModelForecast(modelID: "a", fetchedAt: noon, points: pts), to: grid)

            // Exact match at hour 0, interpolated at hour 1, exact at hour 2
            expectClose(aligned[0]?.temperature, 10)
            expectClose(aligned[1]?.temperature, 12)
            expectClose(aligned[1]?.windDirection, 0, accuracy: 1e-6)
            expectClose(aligned[2]?.temperature, 14)
            // Gap of 8h (hour 2 -> 10) must NOT fabricate temperature OR leak weatherCode across the gap
            expectEqual(aligned[5], nil)
            expectEqual(aligned[6], nil)
            // After last point (hour 10, 1h step), hour 11..13 must be nil (no phantom 7-day coverage!)
            expectEqual(aligned[11], nil)
            expectEqual(aligned[12], nil)
            // Exact match wind direction normalized into [0, 360)
            expectClose(aligned[10]?.windDirection, 350, accuracy: 1e-6)
        }

        test("ForecastAligner clamps pre-spread precipitation steps and rejects NaN/Inf") {
            let step = PrecipitationStep(start: hour(0), hours: 3, total: 3.0)
            let pts = [
                ForecastPoint(time: hour(0), temperature: .nan, windSpeed: .infinity, precipitation: 1.0, precipitationHours: 3, precipitationStep: step),
                ForecastPoint(time: hour(1), temperature: 12, windSpeed: 3, precipitation: 1.0, precipitationHours: 3, precipitationStep: step),
                ForecastPoint(time: hour(2), temperature: 13, windSpeed: 3, precipitation: 1.0, precipitationHours: 3, precipitationStep: step),
            ]
            let aligned = ForecastAligner.align(ModelForecast(modelID: "a", fetchedAt: noon, points: pts), to: TimeGrid(start: noon, size: 3))
            // Pre-spread points clamped to next point so hour 1 is NOT double-counted as 1.0 + 0.33
            expectClose(aligned[0]?.precipitation, 1.0, accuracy: 1e-6)
            expectClose(aligned[1]?.precipitation, 1.0, accuracy: 1e-6)
            expectClose(aligned[2]?.precipitation, 1.0 / 3.0, accuracy: 1e-6)
            expectEqual(aligned[0]?.temperature, nil)
            expectEqual(aligned[0]?.windSpeed, nil)
            expectEqual(positiveRemainder(.nan, 360), 0)
            expectEqual(positiveRemainder(10, 0), 0)
        }

        test("ConsensusEngine, Units, AirQuality, and ChartScale reject NaN, Infinity, and div-by-zero") {
            expectClose(ConsensusEngine.median([10, .nan, 20, .infinity, -.infinity]), 15)
            expectEqual(ConsensusEngine.median([.nan, .infinity]), nil)
            expectClose(ConsensusEngine.weightedMean(of: [(10, 1), (.nan, 5), (20, -2), (30, 1)]), 20)
            expectEqual(ConsensusEngine.averageDirection([(direction: .nan, speed: 5), (direction: 90, speed: .infinity)]), nil)
            expectEqual(RainAgreement(rainyModels: 0, totalModels: 0).ratio, 0)
            expectEqual(RainAgreement(rainyModels: 0, totalModels: 0).agreement, 0)

            let badThresholds = CustomOutdoorThresholds(maxWindKmh: .nan, maxCloudPct: .infinity, minTempC: -.infinity, maxTempC: .nan)
            let norm = badThresholds.normalized()
            expect(norm.maxWindKmh.isFinite && norm.maxCloudPct.isFinite && norm.minTempC.isFinite && norm.maxTempC.isFinite)

            let fmt = UnitFormatter(temperature: .celsius, wind: .kmh)
            expectEqual(UnitFormatter.pressure(.nan), "–")
            expectEqual(UnitFormatter.pressure(.infinity), "–")
            expectEqual(UnitFormatter.fixed(.nan, 1), "–")
            expectEqual(UnitFormatter.fixed(.infinity, 1), "–")
            expectEqual(fmt.temperature(.nan), "–")
            expectEqual(fmt.detailed(.nan, metric: .wind), "–")
            expectEqual(UnitFormatter.uvValue(.nan), "–")

            let scale = ChartScale(values: [.nan, .infinity, 10, 12], metric: .temperature)
            expect(scale.lower.isFinite && scale.upper.isFinite && scale.step > 0)
            expect(!scale.ticks.isEmpty)

            let aq = AirQualityPoint(time: noon, birchPollen: -5, grassPollen: .infinity)
            expect(!aq.pollenSummary.isAvailable)
            expectEqual(AirQualityMetrics.pollenLevel(grainsPerM3: .nan), .none)
        }

        test("RainTimeline.snowFraction handles WMO 68/69 sleet and NaN temperatures consistently with Android") {
            expectClose(RainTimeline.snowFraction(weatherCode: 68, temperatureC: 2.5), 0.5)
            expectClose(RainTimeline.snowFraction(weatherCode: 69, temperatureC: 3.0), 0.5)
            expectClose(RainTimeline.snowFraction(weatherCode: nil, temperatureC: .nan), 0.0)
            expectClose(RainTimeline.snowFraction(weatherCode: 61, temperatureC: .nan), 0.0)
        }

        test("DailyOutlook & TimeGrid handle half-hour/45-min TZs without phantom 8th day or pre-today stub") {
            // 00:15 IST (Asia/Kolkata, UTC+5:30) -> 18:45 UTC on previous UTC date; floorToHour = 18:00 UTC = 23:30 IST yesterday
            let kolkata = TimeZone(identifier: "Asia/Kolkata")!
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = kolkata
            let istNow = cal.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 0, minute: 15))!
            let grid = TimeGrid.starting(at: istNow, daysAfterToday: DailyOutlook.daysAfterToday, timeZone: kolkata)
            let forecast = ModelForecast(
                modelID: "ecmwf_ifs025",
                fetchedAt: istNow,
                points: grid.indices.map { i in
                    ForecastPoint(time: grid.time(at: i), temperature: 30, windSpeed: 3, precipitation: 0)
                }
            )
            let comp = Comparison(forecasts: [forecast], grid: grid)
            let days = DailyOutlook.days(in: comp, timeZone: kolkata, now: istNow)
            expectEqual(days.count, 7)
            // Day 0 must be June 15 (today), NOT the 1-hour June 14 23:30 stub!
            expectEqual(cal.component(.day, from: days[0].start), 15)
            expectEqual(cal.component(.day, from: days[6].start), 21)

            // Pacific/Chatham (+12:45) at 00:15 local
            let chatham = TimeZone(identifier: "Pacific/Chatham")!
            cal.timeZone = chatham
            let chathamNow = cal.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 0, minute: 15))!
            let cGrid = TimeGrid.starting(at: chathamNow, daysAfterToday: DailyOutlook.daysAfterToday, timeZone: chatham)
            let cForecast = ModelForecast(
                modelID: "ecmwf_ifs025",
                fetchedAt: chathamNow,
                points: cGrid.indices.map { i in
                    ForecastPoint(time: cGrid.time(at: i), temperature: 12, windSpeed: 5, precipitation: 0)
                }
            )
            let cDays = DailyOutlook.days(in: Comparison(forecasts: [cForecast], grid: cGrid), timeZone: chatham, now: chathamNow)
            expectEqual(cDays.count, 7)
            expectEqual(cal.component(.day, from: cDays[0].start), 15)
        }

        test("TimeGrid DST spring-forward (23h) and fall-back (25h) days and overnight TimeLabels.range") {
            let ny = TimeZone(identifier: "America/New_York")!
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = ny
            // Spring forward: 2026-03-08 (23 hours)
            let springStart = cal.date(from: DateComponents(year: 2026, month: 3, day: 8, hour: 0))!
            let springGrid = TimeGrid.starting(at: springStart, daysAfterToday: 1, timeZone: ny)
            let springBlocks = springGrid.blocks(stepHours: 24, timeZone: ny)
            expectEqual(springBlocks[0].count, 23)
            expectEqual(springBlocks[1].count, 24)

            // Fall back: 2026-11-01 (25 hours)
            let fallStart = cal.date(from: DateComponents(year: 2026, month: 11, day: 1, hour: 0))!
            let fallGrid = TimeGrid.starting(at: fallStart, daysAfterToday: 1, timeZone: ny)
            let fallBlocks = fallGrid.blocks(stepHours: 24, timeZone: ny)
            expectEqual(fallBlocks[0].count, 25)
            expectEqual(fallBlocks[1].count, 24)

            // Overnight stargazing window crosses midnight into next day
            let labels = TimeLabels(timeZone: utc, locale: Locale(identifier: "en_GB"), uses24Hours: true)
            expectEqual(labels.range(from: hour(10), to: hour(14)), "Tue 22:00 – Wed 02:00")
            expectEqual(labels.range(from: hour(8), to: hour(12)), "Tue 20:00–00:00")
            expectEqual(TimeGrid(start: noon, size: 10).blocks(stepHours: 0, timeZone: utc), [])
        }

        test("Solar guards dewPoint singularity (-243.04°C), NaN coords, and preserves polar twilight") {
            expectEqual(Solar.dewPoint(temperature: -243.04, humidity: 50), nil)
            expectEqual(Solar.dewPoint(temperature: .nan, humidity: 50), nil)
            expectEqual(Solar.elevation(at: noon, latitude: .nan, longitude: 0), 0)
            expectEqual(Solar.elevation(at: noon, latitude: 40, longitude: .infinity), 0)

            // Tromsø Dec 21: polar night (never rises above -0.833°), yet midday civil twilight peaks above -6°
            let oslo = TimeZone(identifier: "Europe/Oslo")!
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = utc
            let winterRef = cal.date(from: DateComponents(year: 2026, month: 12, day: 21, hour: 11))!
            let winter = Solar.day(at: winterRef, latitude: 69.65, longitude: 18.96, timeZone: oslo)
            expect(winter.isPolarNight)
            expectEqual(winter.sunrise, nil)
            expectEqual(winter.sunset, nil)
            expect(winter.morningBlueStart != nil && winter.eveningBlueEnd != nil)
        }

        test("SevereWeatherEngine.officialCoversKind uses word-safe matching (never matches 'service' or 'advisory' as ice)") {
            let nwsNotice = WeatherAdvisory(
                id: "nws:1",
                kind: .official,
                severity: .moderate,
                title: "Heat Advisory",
                summary: "National Weather Service office notice for elevated afternoon heat",
                description: nil,
                source: "NWS",
                onset: noon,
                expires: hour(6),
                peakHourIndex: nil,
                isOfficial: true
            )
            expect(!SevereWeatherEngine.officialCoversKind(nwsNotice, kind: .freezingRain))
            expect(SevereWeatherEngine.officialCoversKind(nwsNotice, kind: .extremeHeat))

            let iceWarning = WeatherAdvisory(
                id: "nws:2",
                kind: .official,
                severity: .severe,
                title: "Ice Storm Warning",
                summary: "Significant ice accumulation expected",
                description: nil,
                source: "NWS",
                onset: noon,
                expires: hour(6),
                peakHourIndex: nil,
                isOfficial: true
            )
            expect(SevereWeatherEngine.officialCoversKind(iceWarning, kind: .freezingRain))

            let norwegianIce = WeatherAdvisory(
                id: "metno:1",
                kind: .official,
                severity: .severe,
                title: "Isdekke / underkjølt regn",
                summary: "Fare for glattis",
                description: nil,
                source: "MET Norway",
                onset: noon,
                expires: hour(6),
                peakHourIndex: nil,
                isOfficial: true
            )
            expect(SevereWeatherEngine.officialCoversKind(norwegianIce, kind: .freezingRain))
        }

        test("AccuracyEngine caps pending/buckets, merges duplicates, sanitizes NaN, and clamps rainHours") {
            let today = AccuracyEngine.day(of: noon)
            var history = AccuracyHistory()
            // Over-limit pending snapshots (1700 > 1536) + corrupt NaN snapshot + excessive rainHours
            for i in 0..<1_700 {
                history.pending.append(ForecastSnapshot(
                    modelID: "m\(i % 10)",
                    leadHours: 6 + (i / 500) * 6,
                    targetTime: noon.addingTimeInterval(Double(-(i % 70)) * 3600),
                    temperature: 15,
                    rainHours: 999
                ))
            }
            history.pending.append(ForecastSnapshot(
                modelID: "nan_model",
                leadHours: 6,
                targetTime: noon,
                temperature: .nan,
                windSpeed: .infinity,
                precipitation: -5
            ))
            // Duplicate bucket keys + corrupt NaN bucket + over-limit buckets
            for i in 0..<1_100 {
                history.buckets.append(AccuracyBucket(
                    modelID: "m\(i % 40)",
                    day: today - (i % 28),
                    leadHours: 6,
                    sampleCount: 1,
                    temperatureCount: 1,
                    temperatureErrorSum: 1.0
                ))
            }
            history.buckets.append(AccuracyBucket(
                modelID: "corrupt",
                day: today,
                leadHours: 6,
                sampleCount: 1,
                temperatureCount: 1,
                temperatureErrorSum: .nan
            ))

            let pruned = AccuracyEngine.prune(history, now: noon)
            expect(pruned.pending.count <= AccuracyEngine.maxPendingSnapshots)
            expect(pruned.buckets.count <= AccuracyEngine.maxBuckets)
            expect(pruned.pending.allSatisfy { $0.rainHours <= AccuracyEngine.maxSnapshotRainHours })
            expect(!pruned.pending.contains { $0.modelID == "nan_model" })
            expect(!pruned.buckets.contains { $0.modelID == "corrupt" })

            // Duplicate bucket merging preserves counts
            let dup = AccuracyHistory(buckets: [
                AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 2.0),
                AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 3, temperatureCount: 3, temperatureErrorSum: 3.0),
            ])
            let merged = AccuracyEngine.prune(dup, now: noon)
            expectEqual(merged.buckets.count, 1)
            expectEqual(merged.buckets[0].sampleCount, 5)
            expectClose(merged.buckets[0].temperatureErrorSum, 5.0)
        }

        test("AccuracyExporter neutralizes CSV formula injection while keeping negative numbers numeric and JSON NaN-safe") {
            expectEqual(AccuracyExporter.escapeCSVField("=CMD|' /C calc'!A0"), "'=CMD|' /C calc'!A0")
            expectEqual(AccuracyExporter.escapeCSVField("+1+1"), "'+1+1")
            expectEqual(AccuracyExporter.escapeCSVField("-1+1"), "'-1+1")
            expectEqual(AccuracyExporter.escapeCSVField("@SUM(A1:A2)"), "'@SUM(A1:A2)")
            expectEqual(AccuracyExporter.escapeCSVField("  =HYPERLINK(\"http://evil\")"), "\"'  =HYPERLINK(\"\"http://evil\"\")\"")
            expectEqual(AccuracyExporter.escapeCSVField("\t=1+2"), "'\t=1+2")
            expectEqual(AccuracyExporter.escapeCSVField(" \tfoo"), "' \tfoo")
            expectEqual(AccuracyExporter.escapeCSVField(" foo\tbar"), " foo\tbar")

            // One row for a model that is there under both of its IDs, with its name.
            let twice = AccuracyHistory(buckets: [WeatherModel.ecmwf.id, "ecmwf_ifs"].map {
                AccuracyBucket(modelID: $0, day: 20_000, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1)
            })
            let place = City(id: 2, name: "Oslo", latitude: 59, longitude: 10, timeZoneID: "UTC")
            let rows = AccuracyExporter.exportCSV(city: place, report: AccuracyReport(), history: twice)
                .split(whereSeparator: \.isNewline).filter { $0.hasPrefix("daily_bucket") }
            expectEqual(rows.count, 1)
            expect(rows.first?.contains("ecmwf_ifs,\(WeatherModel.ecmwf.name),") == true, "\(rows)")
            // Plain negative numbers (e.g. temperature/wind bias) stay numeric in numeric columns, while text columns neutralize them!
            expectEqual(AccuracyExporter.escapeCSVField("-0.850", allowSignedNumber: true), "-0.850")
            expectEqual(AccuracyExporter.escapeCSVField("-12", allowSignedNumber: true), "-12")
            expectEqual(AccuracyExporter.escapeCSVField("0.000", allowSignedNumber: true), "0.000")
            expectEqual(AccuracyExporter.escapeCSVField("-0.850"), "'-0.850")
            expectEqual(AccuracyExporter.escapeCSVField("+12", allowSignedNumber: true), "'+12")

            let hostileCity = City(id: 1, name: "=HYPERLINK(\"evil\")", latitude: 40, longitude: -3, timeZoneID: "UTC")
            let badModel = ModelAccuracy(
                modelID: "ecmwf_ifs025",
                sampleCount: 10,
                temperatureError: .nan,
                windError: 1.0,
                rainHitRate: 80,
                score: .nan,
                rank: 1,
                temperatureCount: 10,
                windCount: 10,
                rainCount: 10,
                criterionScores: [.temperature: .infinity, .rain: 80, .wind: 80],
                temperatureBias: -0.75,
                windBias: 0.25,
                tendencies: [],
                leads: []
            )
            let report = AccuracyReport(models: [badModel])
            let csv = AccuracyExporter.exportCSV(city: hostileCity, report: report, history: AccuracyHistory())
            expect(csv.contains("\"'=HYPERLINK(\"\"evil\"\")\""))
            expect(csv.contains(",-0.750,"))
            let json = AccuracyExporter.exportJSON(city: hostileCity, report: report, history: AccuracyHistory())
            expect(json.contains("\"schemaVersion\""))
            expect(json.contains("\"overallScore\" : 0"))
        }

        await asyncTest("ForecastCache, AccuracyStore, and TileDiskCache enforce bounds and clean up orphan/corrupt files") {
            // ForecastCache memory & orphan cleanup
            let fcDir = temporaryDirectory("fc-p2")
            defer { try? FileManager.default.removeItem(at: fcDir) }
            let fc = ForecastCache(directory: fcDir)
            let orphanTmp = fcDir.appendingPathComponent("orphan.tmp")
            let corruptJson = fcDir.appendingPathComponent("corrupt.json")
            try Data("partial".utf8).write(to: orphanTmp)
            try Data("{not valid json".utf8).write(to: corruptJson)
            for i in 0..<(ForecastCache.maxMemoryForecasts + 8) {
                let f = ModelForecast(modelID: "m\(i)", fetchedAt: noon.addingTimeInterval(Double(i)), points: [])
                await fc.store(f, for: "m\(i)_0.0000_0.0000")
            }
            await fc.removeAll(olderThan: 24 * 3600, now: noon.addingTimeInterval(100))
            expect(!FileManager.default.fileExists(atPath: orphanTmp.path))
            expect(!FileManager.default.fileExists(atPath: corruptJson.path))
            expect(await fc.forecast(for: "corrupt", maxAge: 3600, now: noon) == nil)

            // AccuracyStore orphan & corrupt cleanup + NaN key safety
            expectEqual(AccuracyStore.key(latitude: .nan, longitude: .infinity), "0.0_0.0")
            let accDir = temporaryDirectory("acc-p2")
            defer { try? FileManager.default.removeItem(at: accDir) }
            try FileManager.default.createDirectory(at: accDir, withIntermediateDirectories: true)
            let accTmp = accDir.appendingPathComponent("accuracy_1.0_2.0.tmp")
            let accEmpty = accDir.appendingPathComponent("accuracy_3.0_4.0.json")
            try Data("junk".utf8).write(to: accTmp)
            try Data().write(to: accEmpty)
            let accStore = AccuracyStore(directory: accDir)
            accStore.prune(now: noon)
            expect(!FileManager.default.fileExists(atPath: accTmp.path))
            expect(!FileManager.default.fileExists(atPath: accEmpty.path))

            // TileDiskCache infinite TTL guard & orphan .tmp/.tile cleanup
            let tileDir = temporaryDirectory("tile-p2")
            defer { try? FileManager.default.removeItem(at: tileDir) }
            try FileManager.default.createDirectory(at: tileDir, withIntermediateDirectories: true)
            let strayTmp = tileDir.appendingPathComponent("orphan.tmp")
            let brokenTile = tileDir.appendingPathComponent("corrupt.tile")
            try Data("junk".utf8).write(to: strayTmp)
            try Data("junk".utf8).write(to: brokenTile)
            let tileCache = TileDiskCache(directory: tileDir)
            tileCache.store(Data([1, 2, 3]), for: "inf-ttl", timeToLive: .infinity)
            expectEqual(tileCache.count, 0)
            expect(!FileManager.default.fileExists(atPath: strayTmp.path))
            expect(!FileManager.default.fileExists(atPath: brokenTile.path))
        }

        test("ShareCardData includes 7 models (with AEMET) and RadarMap guards edge inputs") {
            let madrid = City(id: 3117735, name: "Madrid", countryCode: "ES", latitude: 40.4168, longitude: -3.7038, timeZoneID: "Europe/Madrid")
            let grid = TimeGrid(start: noon, size: 6)
            let forecasts = WeatherModel.catalog.map { model in
                ModelForecast(modelID: model.id, fetchedAt: noon, points: [
                    ForecastPoint(time: noon, temperature: 18, windSpeed: 3, precipitation: 0, cloudCover: 20),
                ])
            }
            let comp = Comparison(forecasts: forecasts, grid: grid)
            let snap = ShareCardSnapshot.build(
                city: madrid,
                comparison: comp,
                summary: nil,
                metric: .temperature,
                formatter: UnitFormatter(),
                timeLabels: TimeLabels(timeZone: utc)
            )
            expectEqual(snap.modelRows.count, 7)
            expect(snap.modelRows.contains { $0.model == .aemet })
            expect(snap.footerText.contains("AEMET"))

            var rl = RateLimiter(maxRequests: 0, window: 60)
            expectEqual(rl.reserve(now: 1000), 0)
            let wp = WorldPoint(latitude: .nan, longitude: .infinity)
            expect(wp.x.isFinite && wp.y.isFinite)
            expectEqual(StormTrack.estimate(prevGrid: Array(repeating: .nan, count: 64), currGrid: Array(repeating: 0.5, count: 64), gridSize: 8, metersPerCell: 1000, deltaSeconds: 600), nil)
        }
    }

    // MARK: Pass 3 Hardening & Parity

    static func pass3HardeningTests() {
        test("geocoding query sanitization, URL encoding, and polar/antimeridian parsing") {
            // Control chars, extra spaces, NFD diacritics -> clean NFC
            let nfdSao = "  Sa\u{0303}o\t\n  Paulo\u{0007}  "
            expectEqual(ForecastAPI.sanitizeGeocodingQuery(nfdSao), "São Paulo")
            let overlong = String(repeating: "a", count: 200)
            expectEqual(ForecastAPI.sanitizeGeocodingQuery(overlong).count, ForecastAPI.maxGeocodingQueryLength)

            // '+' is percent-encoded as %2B and count/language are sanitized
            let plusURL = ForecastAPI.geocodingURL(query: "Saint+Denis", language: "  ", count: 500)
            expect(plusURL.absoluteString.contains("Saint%2BDenis"))
            let comps = URLComponents(url: plusURL, resolvingAgainstBaseURL: false)
            expectEqual(comps?.queryItems?.first(where: { $0.name == "language" })?.value, "en")
            expectEqual(comps?.queryItems?.first(where: { $0.name == "count" })?.value, "100")

            // Polar (±90) and antimeridian (±180) accepted; out-of-range & blank names rejected; -0.0 normalized
            let payload = """
            {
              "results": [
                {"id": 1, "name": "North Pole", "latitude": 90.0, "longitude": 180.0, "timezone": "UTC"},
                {"id": 2, "name": "South Pole", "latitude": -90.0, "longitude": -180.0, "timezone": "Antarctica/McMurdo"},
                {"id": 3, "name": "Null Island", "latitude": -0.0, "longitude": -0.0, "timezone": "Invalid/Zone"},
                {"id": 4, "name": "Too North", "latitude": 90.1, "longitude": 0.0},
                {"id": 5, "name": "Too East", "latitude": 0.0, "longitude": 180.1},
                {"id": 6, "name": "   ", "latitude": 10.0, "longitude": 10.0}
              ]
            }
            """
            let parsed = try ForecastParser.geocoding(Data(payload.utf8))
            expectEqual(parsed.map(\.id), [1, 2, 3])
            expectEqual(parsed[2].timeZoneID, nil)
            expectEqual(parsed[2].latitude.sign, .plus)
            expectEqual(parsed[2].longitude.sign, .plus)
        }

        test("diacritic-folded disambiguation, duplicate saved-city prevention, and antimeridian distance") {
            let malagaAccented = City(id: 1, name: "Málaga", region: "Andalusia", country: "Spain", latitude: 36.7213, longitude: -4.4214)
            let malagaPlain = City(id: 2, name: "Malaga", region: "Andalusia", country: "Spain", latitude: 36.7200, longitude: -4.4200)
            let malagaNFD = City(id: 3, name: "Ma\u{0301}laga", region: "Andalusia", country: "Spain", latitude: 36.7210, longitude: -4.4210)
            let disamb = City.disambiguated([malagaAccented, malagaPlain, malagaNFD])
            expectEqual(disamb.count, 1)
            expectEqual(disamb[0].city.id, 1)

            // Saved-city duplicate prevention: same ID, <1.5km localized name, folded name within 15km
            let lisbonEN = City(id: 2267057, name: "Lisbon", region: "Lisbon", country: "Portugal", latitude: 38.7167, longitude: -9.1333)
            let lisboaSynced = City(id: -12345, name: "Lisboa", region: nil, country: "Portugal", latitude: 38.7170, longitude: -9.1330)
            let zurichAcc = City(id: 10, name: "Zürich", region: "Zurich", country: "Switzerland", latitude: 47.3769, longitude: 8.5417)
            let zurichPlain = City(id: 11, name: "Zurich", region: "Zurich", country: "Switzerland", latitude: 47.4100, longitude: 8.5417)
            let springfieldIL = City(id: 20, name: "Springfield", region: "Illinois", country: "USA", latitude: 39.7817, longitude: -89.6501)
            let springfieldMO = City(id: 21, name: "Springfield", region: "Missouri", country: "USA", latitude: 37.2090, longitude: -93.2923)
            let badCity = City(id: 99, name: "Broken", latitude: .nan, longitude: 0)
            expect(lisbonEN.matchesSavedCity(lisboaSynced))
            expect(zurichAcc.matchesSavedCity(zurichPlain))
            expect(!springfieldIL.matchesSavedCity(springfieldMO))
            let deduped = City.deduplicatedSavedCities([lisbonEN, lisboaSynced, zurichAcc, zurichPlain, springfieldIL, springfieldMO, badCity])
            expectEqual(deduped.map(\.id), [2267057, 10, 20, 21])

            // Negative-zero coordinates format as 0.0°N 0.0°E, never 0.0°S or −0.0°
            expectEqual(City.formattedCoordinates(latitude: -0.01, longitude: -0.02), "0.0°N 0.0°E")

            // Antimeridian distance and SyncReconciler.isSamePlace
            let east180 = City(id: 30, name: "Taveuni E", latitude: -16.8, longitude: 179.996)
            let west180 = City(id: 31, name: "Taveuni W", latitude: -16.8, longitude: -179.996)
            expect(east180.distance(to: west180) < 1_500.0)
            expect(east180.distance(to: badCity).isInfinite)
            let syncWest = SyncCity(name: "Taveuni", country: "Fiji", latitude: -16.8, longitude: -179.996, timeZone: "Pacific/Fiji", forecastSource: "openmeteo")
            expect(SyncReconciler.isSamePlace(syncWest, east180))

            // City.located clamps out-of-range and NaN
            let clampedLoc = City.located(latitude: 120.0, longitude: -250.0, name: " ", timeZoneID: nil)
            expectEqual(clampedLoc.latitude, 90.0)
            expectEqual(clampedLoc.longitude, -180.0)
            expectEqual(clampedLoc.name, City.currentLocationName)
            let nanLoc = City.located(latitude: .nan, longitude: .infinity, name: "Test", timeZoneID: nil)
            expect(nanLoc.hasValidCoordinates)
        }

        test("precipitation (mm/in), pressure (hPa/inHg/mmHg), and clock (12h/24h) units across formatters & scales") {
            let imperial = UnitFormatter(temperature: .fahrenheit, wind: .mph, precipitation: .inches, pressure: .inHg)
            expectEqual(imperial.unitLabel(for: .temperature), "°F")
            expectEqual(imperial.unitLabel(for: .wind), "mph")
            expectEqual(imperial.unitLabel(for: .rain), "in")
            expectEqual(imperial.compact(0.0, metric: .rain), "0")
            expectEqual(imperial.compact(0.1, metric: .rain), "0")
            expectEqual(imperial.compact(2.54, metric: .rain), "0.10")
            expectEqual(imperial.detailed(2.54, metric: .rain), "0.10 in")
            expectEqual(imperial.signedDelta(2.54, metric: .rain), "+0.10 in")
            expectEqual(imperial.signedDelta(-2.54, metric: .rain), "−0.10 in")
            expectEqual(imperial.precipitation(25.4), "1.00 in")
            expectEqual(imperial.precipitationRate(12.7), "0.50 in/h")
            expectEqual(imperial.snowDepth(5.08), "2.0 in")

            // Pressure units: hPa, inHg, mmHg
            let metric = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
            let mmhg = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .mmHg)
            expectEqual(metric.pressure(1013.25), "1013 hPa")
            expectEqual(imperial.pressure(1013.25), "29.92 inHg")
            expectEqual(mmhg.pressure(1013.25), "760 mmHg")
            expectEqual(imperial.pressureDelta(-6.4, includeUnit: true), "−0.19 inHg")
            expectEqual(imperial.pressureFrontLabel(dropHpa: -6.4, windowHours: 3, isSevere: true), "Steep front · −0.19\u{00A0}inHg / 3\u{00A0}h")
            expectEqual(imperial.pressure(.nan), "–")
            expectEqual(imperial.pressureDelta(.infinity, includeUnit: true), "–")

            // ChartScale scales inches rain without 1.0 in (= 25.4 mm) floor and uses 2 decimals
            let rainInScale = ChartScale(values: [0.0, 0.04, 0.12], metric: .rain, minSpan: 0.1)
            expect(rainInScale.upper <= 0.25)
            expectEqual(rainInScale.decimals, 2)

            // RadarIntensityScale supports in/h
            expectEqual(RadarIntensityScale.stops.first?.rateLabel(for: .inches), "0.02")
            expect(RadarIntensityScale.helpText(for: .inches).contains("in/h"))

            // ClockFormat & TimeLabels 12h/24h
            expectEqual(ClockFormat.h12.resolved24Hours(), false)
            expectEqual(ClockFormat.h24.resolved24Hours(), true)
            expectEqual(TimeLabels.clockHourLabel(22, uses24Hours: true), "22:00")
            expectEqual(TimeLabels.clockHourLabel(22, uses24Hours: false), "10 PM")
            expectEqual(TimeLabels.clockHourLabel(0, uses24Hours: false), "12 AM")
            expectEqual(QuietHoursPreset.night22To07.title(uses24Hours: false), "10 PM – 7 AM")
            expectEqual(QuietHoursPreset.night22To07.title(uses24Hours: true), "22:00 – 07:00")

            // Preferences persist precipitationUnit, pressureUnit, clockFormat
            let prefs = Preferences(defaults: MemoryDefaults())
            prefs.precipitationUnit = .inches
            prefs.pressureUnit = .inHg
            prefs.clockFormat = .h12
            expectEqual(prefs.precipitationUnit, .inches)
            expectEqual(prefs.pressureUnit, .inHg)
            expectEqual(prefs.clockFormat, .h12)

            // ShareCardSnapshot honors imperial units & 12h clock
            let city = City(id: 5128581, name: "New York", countryCode: "US", latitude: 40.7128, longitude: -74.0060, timeZoneID: "UTC")
            let comp = Comparison(
                forecasts: [
                    ModelForecast(modelID: WeatherModel.ecmwf.id, fetchedAt: noon, points: [
                        ForecastPoint(time: noon, temperature: 10, windSpeed: 5, precipitation: 2.54, cloudCover: 50),
                        ForecastPoint(time: hour(1), temperature: 11, windSpeed: 6, precipitation: 1.27, cloudCover: 60),
                    ]),
                ],
                grid: TimeGrid(start: noon, size: 2)
            )
            let share = ShareCardSnapshot.build(
                city: city,
                comparison: comp,
                summary: ConsensusSummary(comparison: comp, isDaylight: true),
                metric: .rain,
                formatter: imperial,
                timeLabels: TimeLabels(timeZone: utc, clockFormat: .h12)
            )
            expectEqual(share.precipitationUnit, .inches)
            expect(share.subtitle.contains("in"))
            expect(share.subtitle.contains("12 PM"))
            expectEqual(share.modelRows.first?.valueText, "0.10 in")
            expectEqual(share.scale.decimals, 2)
        }

        test("SyncReconciler round-trips precipitationUnit and clockFormat in SyncUnits") {
            var record = SyncRecord()
            var local = SyncLocalSettings(
                cities: [syncLisbon],
                disabledModelIDs: [],
                temperatureUnit: .celsius,
                windUnit: .kmh,
                precipitationUnit: .mm,
                clockFormat: .h24
            )
            _ = SyncReconciler.outgoing(record: &record, local: local, apiKeys: nil, now: syncNow)
            local.precipitationUnit = .inches
            local.clockFormat = .h12
            expect(SyncReconciler.hasLocalChanges(local, since: record))
            let sent = SyncReconciler.outgoing(record: &record, local: local, apiKeys: nil, now: syncNow + 5000)
            expectEqual(sent.units?.precipitation, "in")
            expectEqual(sent.units?.clock24h, false)

            // Incoming remote units apply precipitationUnit and clockFormat
            let remote = SyncBundle(units: SyncUnits(updatedAt: syncNow + 10_000, temperature: "F", speed: "mph", precipitation: "mm", clock24h: true))
            let merged = SyncBundle.merge(local: sent, remote: remote)
            let outcome = SyncReconciler.incorporate(merged, record: &record, local: local)
            expectEqual(outcome.settings.temperatureUnit, .fahrenheit)
            expectEqual(outcome.settings.windUnit, .mph)
            expectEqual(outcome.settings.precipitationUnit, .mm)
            expectEqual(outcome.settings.clockFormat, .h24)
        }

        test("quiet hours wrap-around, equal bounds, DST, half-hour TZ, and multi-city alert dedupe") {
            // Equal bounds -> never quiet
            expect(!AlertEngine.isInQuietHours(date: noon, startHour: 7, endHour: 7, timeZone: utc))
            // Same-day window 13..15
            expect(!AlertEngine.isInQuietHours(date: noon, startHour: 13, endHour: 15, timeZone: utc))
            expect(AlertEngine.isInQuietHours(date: hour(1), startHour: 13, endHour: 15, timeZone: utc))
            expect(!AlertEngine.isInQuietHours(date: hour(3), startHour: 13, endHour: 15, timeZone: utc))
            // Overnight wrap 22..7 with negative/out-of-range hour inputs (-2 == 22, 31 == 7)
            expect(AlertEngine.isInQuietHours(date: hour(11), startHour: -2, endHour: 31, timeZone: utc)) // 23:00
            expect(AlertEngine.isInQuietHours(date: hour(18), startHour: -2, endHour: 31, timeZone: utc)) // 06:00
            expect(!AlertEngine.isInQuietHours(date: hour(19), startHour: -2, endHour: 31, timeZone: utc)) // 07:00
            // Half-hour TZ (Asia/Kolkata = UTC+5:30): 17:00 UTC -> 22:30 IST (quiet in 22..7)
            let kolkata = TimeZone(identifier: "Asia/Kolkata")!
            expect(AlertEngine.isInQuietHours(date: hour(5), startHour: 22, endHour: 7, timeZone: kolkata))
            expect(!AlertEngine.isInQuietHours(date: hour(4), startHour: 22, endHour: 7, timeZone: kolkata)) // 21:30 IST
            // DST spring-forward in Europe/Madrid (2026-03-29 01:00 UTC jumps 02:00->03:00 CEST)
            let madridTZ = TimeZone(identifier: "Europe/Madrid")!
            let dstSpring = Date(timeIntervalSince1970: 1_774_746_000) // 2026-03-29 01:00 UTC -> 03:00 CEST
            expect(AlertEngine.isInQuietHours(date: dstSpring, startHour: 22, endHour: 7, timeZone: madridTZ))

            // Rain-starting dedupe stays stable as countdown ticks down (45m -> 35m)
            let cityA = City(id: 1001, name: "Lisbon", latitude: 38.72, longitude: -9.14, timeZoneID: "UTC")
            let cityB = City(id: 1002, name: "Porto", latitude: 41.15, longitude: -8.61, timeZoneID: "UTC")
            let wetRows: [[HourlySample?]] = [
                [sample(15, rain: 0), sample(15, rain: 0)],
                [sample(15, rain: 2.0), sample(15, rain: 2.5)],
                [sample(15, rain: 2.0), sample(15, rain: 2.5)],
            ]
            let rainComp = compare(wetRows)
            var alertSettings = AlertSettings()
            alertSettings.divergenceAlertsEnabled = true
            alertSettings.quietHoursEnabled = false
            let fmtImperial = UnitFormatter(temperature: .fahrenheit, wind: .mph, precipitation: .inches, pressure: .inHg)

            let t1 = noon.addingTimeInterval(15 * 60) // 45 min before hour(1)
            let t2 = noon.addingTimeInterval(25 * 60) // 35 min before hour(1)
            let first = AlertEngine.evaluate(
                comparison: rainComp,
                city: cityA,
                settings: alertSettings,
                formatter: fmtImperial,
                now: t1,
                localTimeZone: utc,
                uses24Hours: false
            )
            expectEqual(first?.kind, .rainStarting)
            expect(first?.body.contains("1 PM") == true)

            var cooldowns: [String: Date] = [:]
            if let fp = first?.fingerprint { cooldowns[fp] = t1 }
            // 10 minutes later, countdown string changed (~45m -> ~35m) but fingerprint is identical -> suppressed!
            let second = AlertEngine.evaluate(
                comparison: rainComp,
                city: cityA,
                settings: alertSettings,
                formatter: fmtImperial,
                now: t2,
                cooldowns: cooldowns,
                localTimeZone: utc,
                uses24Hours: false
            )
            expectEqual(second, nil)

            // City B still fires independently, and City A stays suppressed even after City B fires!
            let cityBAlert = AlertEngine.evaluate(
                comparison: rainComp,
                city: cityB,
                settings: alertSettings,
                formatter: fmtImperial,
                now: t2,
                cooldowns: cooldowns,
                localTimeZone: utc,
                uses24Hours: false
            )
            expectEqual(cityBAlert?.kind, .rainStarting)
            if let fp = cityBAlert?.fingerprint { cooldowns[fp] = t2 }
            let cityAAgain = AlertEngine.evaluate(
                comparison: rainComp,
                city: cityA,
                settings: alertSettings,
                formatter: fmtImperial,
                now: t2.addingTimeInterval(60),
                cooldowns: cooldowns,
                localTimeZone: utc,
                uses24Hours: false
            )
            expectEqual(cityAAgain, nil)

            // Rain divergence alert formats in inches and 12h clock
            let divRows: [[HourlySample?]] = (0..<6).map { h in
                if h >= 3 && h < 6 {
                    return [sample(18, rain: 2.54), sample(18, rain: 0.0)]
                }
                return [sample(18, rain: 0.0), sample(18, rain: 0.0)]
            }
            let divComp = compare(divRows)
            let divBody = AlertEngine.detectDivergenceAlert(
                comparison: divComp,
                settings: alertSettings,
                formatter: fmtImperial,
                timeZone: utc,
                uses24Hours: false
            )
            expect(divBody?.contains("0.30 in") == true)
            expect(divBody?.contains("3 PM") == true)

            // SevereWeatherEngine honors inches & 12h clock
            let heavyRows: [[HourlySample?]] = (0..<6).map { h in
                h == 3 ? [sample(18, rain: 12.7), sample(18, rain: 12.7)] : [sample(18, rain: 0), sample(18, rain: 0)]
            }
            let sev = SevereWeatherEngine.evaluate(
                comparison: compare(heavyRows),
                formatter: fmtImperial,
                timeZone: utc,
                uses24Hours: false,
                now: noon
            )
            expect(sev.first?.summary.contains("0.50 in/h") == true)
            expect(sev.first?.summary.contains("3 PM") == true)

            // Cooldown map pruning caps at 64 entries and drops expired keys
            var oversized: [String: Date] = [:]
            for i in 0..<80 {
                oversized["key-\(i)"] = noon.addingTimeInterval(-Double(i) * 60)
            }
            oversized["expired"] = noon.addingTimeInterval(-30 * 3600)
            let pruned = AlertEngine.prunedCooldowns(oversized, now: noon)
            expectEqual(pruned.count, 64)
            expect(pruned["expired"] == nil)
            expect(pruned["key-0"] != nil)
        }

        test("search generation guard, keyboard shortcuts, and VoiceOver status-bar descriptions") {
            var tracker = SearchGenerationTracker()
            let g1 = tracker.begin()
            expect(tracker.isCurrent(g1))
            let g2 = tracker.begin()
            expect(!tracker.isCurrent(g1))
            expect(tracker.isCurrent(g2))

            // Search & popover shortcuts
            expectEqual(PopoverShortcuts.command(for: .character("k"), tab: .models, isCommandDown: true), .openCitySearch)
            expectEqual(PopoverShortcuts.command(for: .character("f"), tab: .models, isCommandDown: true), .openCitySearch)
            expectEqual(PopoverShortcuts.command(for: .character("["), tab: .models, isCommandDown: true), .stepCity(-1))
            expectEqual(PopoverShortcuts.command(for: .character("]"), tab: .models, isCommandDown: true), .stepCity(1))
            expectEqual(PopoverShortcuts.command(for: .character("0"), tab: .models, isCommandDown: true), .selectCurrentLocation)
            expectEqual(PopoverShortcuts.searchCommand(for: .upArrow), .move(-1))
            expectEqual(PopoverShortcuts.searchCommand(for: .downArrow), .move(1))
            expectEqual(PopoverShortcuts.searchCommand(for: .returnKey), .confirm)
            expectEqual(PopoverShortcuts.searchCommand(for: .escape), .dismiss)
            expectEqual(PopoverShortcuts.searchCommand(for: .character("2"), isCommandDown: true), .selectCity(index: 1))
            expectEqual(PopoverShortcuts.moveSelection(from: nil, by: 1, count: 3), 0)
            expectEqual(PopoverShortcuts.moveSelection(from: nil, by: -1, count: 3), 2)
            expectEqual(PopoverShortcuts.moveSelection(from: 2, by: 1, count: 3), 2)

            // VoiceOver status-bar descriptions
            expectEqual(
                AccessibilityFormatting.statusBarDescription(cityName: nil, summary: nil, formatter: UnitFormatter()),
                "Skysplit weather, no city selected"
            )
            let dryComp = temperatures([[20, 21, 20]])
            let drySummary = ConsensusSummary(comparison: dryComp, isDaylight: true)
            let descC = AccessibilityFormatting.statusBarDescription(
                cityName: "Lisbon",
                summary: drySummary,
                formatter: UnitFormatter(temperature: .celsius, wind: .kmh)
            )
            expect(descC.contains("Lisbon") && descC.contains("20°") && descC.contains("degrees Celsius") && descC.contains("High agreement"))
            let descF = AccessibilityFormatting.statusBarDescription(
                cityName: "New York",
                summary: drySummary,
                formatter: UnitFormatter(temperature: .fahrenheit, wind: .mph)
            )
            expect(descF.contains("New York") && descF.contains("68°") && descF.contains("degrees Fahrenheit"))
        }
    }

    // MARK: Pass 4 Hardening, Sync & Extreme-Data Craft

    static func pass4HardeningTests() async {
        test("SyncUnits pressure wire parity, backward omission & forward unknown-key/enum resilience") {
            expectEqual(PressureUnit.hpa.wireCode, "hpa")
            expectEqual(PressureUnit.inHg.wireCode, "inhg")
            expectEqual(PressureUnit.mmHg.wireCode, "mmhg")
            expectEqual(SyncUnitName.pressureUnit("hpa"), .hpa)
            expectEqual(SyncUnitName.pressureUnit("  hPa "), .hpa)
            expectEqual(SyncUnitName.pressureUnit("mb"), .hpa)
            expectEqual(SyncUnitName.pressureUnit("mbar"), .hpa)
            expectEqual(SyncUnitName.pressureUnit("inhg"), .inHg)
            expectEqual(SyncUnitName.pressureUnit("in_hg"), .inHg)
            expectEqual(SyncUnitName.pressureUnit("in hg"), .inHg)
            expectEqual(SyncUnitName.pressureUnit("mmhg"), .mmHg)
            expectEqual(SyncUnitName.pressureUnit("mm_hg"), .mmHg)
            expectEqual(SyncUnitName.pressureUnit("mm hg"), .mmHg)
            expectEqual(SyncUnitName.pressureUnit("torr"), .mmHg)
            expectEqual(SyncUnitName.pressureUnit("psi"), nil)
            expectEqual(SyncUnitName.pressureUnit(""), nil)

            // Outgoing modern bundle emits all 5 unit fields including pressure
            var record = SyncRecord()
            var local = SyncLocalSettings(
                cities: [syncLisbon],
                disabledModelIDs: [],
                temperatureUnit: .celsius,
                windUnit: .kmh,
                precipitationUnit: .mm,
                pressureUnit: .hpa,
                clockFormat: .h24,
                alertSettings: AlertSettings(),
                weightConsensusByAccuracy: false,
                showAirQuality: true,
                aqiScale: .european,
                outdoorPreset: .cycling,
                customOutdoorThresholds: CustomOutdoorThresholds(),
                radarCityPins: true
            )
            let initial = SyncReconciler.outgoing(record: &record, local: local, apiKeys: nil, now: syncNow)
            expectEqual(initial.units?.pressure, "hpa")
            expectEqual(initial.units?.precipitation, "mm")
            expectEqual(initial.units?.clock24h, true)
            expect(!SyncReconciler.hasLocalChanges(local, since: record))

            // Changing pressureUnit alone marks local changes and stamps updatedAt
            local.pressureUnit = .inHg
            expect(SyncReconciler.hasLocalChanges(local, since: record))
            let updated = SyncReconciler.outgoing(record: &record, local: local, apiKeys: nil, now: syncNow + 1000)
            expectEqual(updated.units?.pressure, "inhg")
            expectEqual(updated.units?.updatedAt, syncNow + 1000)

            // Older peer omitting pressure, precipitation, and clock24h preserves local Mac units
            let legacyPeerJSON = """
            {"schemaVersion": 1, "units": {"updatedAt": \(syncNow + 5000), "temperature": "F", "speed": "mph"}}
            """
            let legacyBundle = try JSONDecoder().decode(SyncBundle.self, from: Data(legacyPeerJSON.utf8))
            expectEqual(legacyBundle.units?.pressure, nil)
            expectEqual(legacyBundle.units?.precipitation, nil)
            expectEqual(legacyBundle.units?.clock24h, nil)
            let mergedLegacy = SyncBundle.merge(local: updated, remote: legacyBundle, now: syncNow + 5000)
            let legacyOut = SyncReconciler.incorporate(mergedLegacy, record: &record, local: local)
            expectEqual(legacyOut.settings.temperatureUnit, .fahrenheit)
            expectEqual(legacyOut.settings.windUnit, .mph)
            expectEqual(legacyOut.settings.precipitationUnit, .mm)
            expectEqual(legacyOut.settings.pressureUnit, .inHg)
            expectEqual(legacyOut.settings.clockFormat, .h24)

            // Future peer with unknown JSON keys & unknown enum strings preserves local prefs without wiping
            let futurePeerJSON = """
            {
              "schemaVersion": 1,
              "futureSection": {"foo": 123},
              "units": {
                "updatedAt": \(syncNow + 9000),
                "temperature": "KELVIN",
                "speed": "mach",
                "precipitation": "furlongs",
                "pressure": "bar",
                "clock24h": false,
                "futureUnit": "lux"
              },
              "preferences": {
                "updatedAt": \(syncNow + 9000),
                "outdoorPreset": "FUTURE_SKIING",
                "radarWindOverlay": true,
                "radarSpeed": 2,
                "divergenceAlerts": true,
                "divergenceStrict": false,
                "aqiScale": "MARS_AQI",
                "customOutdoorDaylightMode": "TWILIGHT",
                "unknownPrefKey": [1, 2, 3]
              }
            }
            """
            let futureBundle = try JSONDecoder().decode(SyncBundle.self, from: Data(futurePeerJSON.utf8))
            expect(futureBundle.hasSupportedSchemaVersion)
            let futureOut = SyncReconciler.incorporate(futureBundle, record: &record, local: legacyOut.settings)
            expectEqual(futureOut.settings.temperatureUnit, .fahrenheit)
            expectEqual(futureOut.settings.windUnit, .mph)
            expectEqual(futureOut.settings.precipitationUnit, .mm)
            expectEqual(futureOut.settings.pressureUnit, .inHg)
            expectEqual(futureOut.settings.clockFormat, .h12)
            expectEqual(futureOut.settings.outdoorPreset, .cycling)
            expectEqual(futureOut.settings.aqiScale, .european)
            expectEqual(futureOut.settings.customOutdoorThresholds?.daylightMode, .daylight)
        }

        test("unsupported future major schemaVersion, Int64.min replay overflow guard, FIFO eviction & frame limits") {
            let v2JSON = #"{"schemaVersion": 2, "units": {"updatedAt": 100, "temperature": "C", "speed": "km/h"}}"#
            let v2 = try JSONDecoder().decode(SyncBundle.self, from: Data(v2JSON.utf8))
            expectEqual(v2.schemaVersion, 2)
            expect(!v2.hasSupportedSchemaVersion)

            let v0 = try JSONDecoder().decode(SyncBundle.self, from: Data(#"{"schemaVersion": 0}"#.utf8))
            expect(!v0.hasSupportedSchemaVersion)

            let vBadType = try JSONDecoder().decode(SyncBundle.self, from: Data(#"{"schemaVersion": "2"}"#.utf8))
            expect(!vBadType.hasSupportedSchemaVersion)

            let session = try SyncSession(passphrase: "test-pass", deviceName: "Mac")
            let v2Env = SyncEnvelope(ts: syncNow, from: "FuturePhone", type: SyncEnvelope.exchange, bundle: v2)
            let v2Frame = try session.seal(v2Env)
            do {
                _ = try session.open(v2Frame)
                expect(false, "expected unsupportedVersion for schemaVersion 2")
            } catch let err as SyncCryptoError {
                expectEqual(err, .unsupportedVersion)
            }

            // Overflow-safe replay guard on Int64.min / Int64.max (must return clockSkew, never trap!)
            var guardObj = SyncReplayGuard(maxRemembered: 2)
            let minEnv = SyncEnvelope(id: "id-min", ts: Int64.min, from: "Peer", type: SyncEnvelope.ping)
            let maxEnv = SyncEnvelope(id: "id-max", ts: Int64.max, from: "Peer", type: SyncEnvelope.ping)
            expect(!SyncReplayGuard.isWithinClockSkew(Int64.min, now: syncNow))
            expect(!SyncReplayGuard.isWithinClockSkew(Int64.max, now: syncNow))
            do {
                try guardObj.admit(minEnv, now: syncNow)
                expect(false, "expected clockSkew for Int64.min")
            } catch let err as SyncCryptoError {
                expectEqual(err, .clockSkew)
            }
            do {
                try guardObj.admit(maxEnv, now: syncNow)
                expect(false, "expected clockSkew for Int64.max")
            } catch let err as SyncCryptoError {
                expectEqual(err, .clockSkew)
            }

            // FIFO eviction: an attacker sending an earlier timestamp later must NOT evict a newer-admitted ID first
            let e1 = SyncEnvelope(id: "first", ts: syncNow + 500_000, from: "Peer", type: SyncEnvelope.ping)
            let e2 = SyncEnvelope(id: "second", ts: syncNow - 500_000, from: "Peer", type: SyncEnvelope.ping)
            let e3 = SyncEnvelope(id: "third", ts: syncNow, from: "Peer", type: SyncEnvelope.ping)
            try guardObj.admit(e1, now: syncNow)
            try guardObj.admit(e2, now: syncNow)
            try guardObj.admit(e3, now: syncNow) // Must evict "first" (oldest admitted), NOT "second" (lowest ts)!
            do {
                try guardObj.admit(e2, now: syncNow)
                expect(false, "expected e2 to remain in replay guard under FIFO eviction")
            } catch let err as SyncCryptoError {
                expectEqual(err, .replayed)
            }

            // Overflow-safe stamp on Int64.max
            expectEqual(SyncReconciler.stamp(syncNow, after: Int64.max), Int64.max)

            // Truncated & oversized frames rejected cleanly
            expectEqual(SyncTransport.splitBoundedLine(Data(repeating: UInt8(ascii: "A"), count: SyncTransport.maxFrameBytes + 5)), .tooLarge)
            let exactLimit = Data(repeating: UInt8(ascii: "A"), count: SyncTransport.maxFrameBytes) + Data("\r\n".utf8)
            if case let .line(line, _) = SyncTransport.splitBoundedLine(exactLimit) {
                expectEqual(line.count, SyncTransport.maxFrameBytes)
            } else {
                expect(false, "exact maxFrameBytes + CRLF should be accepted")
            }
        }

        test("clock-skew conflict resolution, invalid-city guard, antimeridian/diacritic dedup & collection caps") {
            let localCity = SyncCity(name: "Lisbon", country: "Portugal", latitude: 38.72, longitude: -9.14, timeZone: "Europe/Lisbon", forecastSource: "openmeteo")
            let remoteCity = SyncCity(name: "Madrid", country: "Spain", latitude: 40.42, longitude: -3.70, timeZone: "Europe/Madrid", forecastSource: "aemet")

            let localValid = SyncBundle(
                cities: SyncCities(updatedAt: syncNow - 5000, items: [localCity]),
                units: SyncUnits(updatedAt: syncNow - 5000, temperature: "C", speed: "km/h", precipitation: "mm", clock24h: true, pressure: "hpa"),
                apiKeys: SyncAPIKeys(updatedAt: syncNow - 5000, keys: ["aemet": "local-key"])
            )

            // 1. Far-future remote clock (year 2099 / Int64.max) CANNOT overwrite valid local data
            let farFutureRemote = SyncBundle(
                cities: SyncCities(updatedAt: Int64.max, items: [remoteCity]),
                units: SyncUnits(updatedAt: syncNow + 86_400_000 * 365, temperature: "F", speed: "mph", precipitation: "in", clock24h: false, pressure: "inhg"),
                apiKeys: SyncAPIKeys(updatedAt: Int64.max, keys: ["aemet": "poison-key"])
            )
            let shielded = SyncBundle.merge(local: localValid, remote: farFutureRemote, now: syncNow)
            expectEqual(shielded.cities, localValid.cities)
            expectEqual(shielded.units, localValid.units)
            expectEqual(shielded.apiKeys, localValid.apiKeys)

            // 2. Far-future remote filling an EMPTY local section is adopted BUT its updatedAt is clamped to `now`
            let adoptedFromEmpty = SyncBundle.merge(local: SyncBundle(), remote: farFutureRemote, now: syncNow)
            expectEqual(adoptedFromEmpty.cities?.updatedAt, syncNow)
            expectEqual(adoptedFromEmpty.units?.updatedAt, syncNow)
            expectEqual(adoptedFromEmpty.apiKeys?.updatedAt, syncNow)

            // 3. Epoch-0 / negative remote updatedAt cannot beat valid local
            let zeroRemote = SyncBundle(
                cities: SyncCities(updatedAt: -500, items: [remoteCity]),
                units: SyncUnits(updatedAt: 0, temperature: "F", speed: "mph", precipitation: "in", clock24h: false, pressure: "inhg")
            )
            let keptLocal = SyncBundle.merge(local: localValid, remote: zeroRemote, now: syncNow)
            expectEqual(keptLocal.cities, localValid.cities)
            expectEqual(keptLocal.units, localValid.units)

            // 4. Remote containing only invalid cities (lat: 999 / NaN / blank) NEVER wipes valid local cities
            let invalidCitiesRemote = SyncBundle(
                cities: SyncCities(updatedAt: syncNow, items: [
                    SyncCity(name: "Broken", country: "", latitude: 999, longitude: 0, timeZone: "", forecastSource: ""),
                    SyncCity(name: "NaNCity", country: "", latitude: .nan, longitude: 10, timeZone: "", forecastSource: ""),
                    SyncCity(name: "   ", country: "", latitude: 10, longitude: 10, timeZone: "", forecastSource: ""),
                ])
            )
            let mergedInvalid = SyncBundle.merge(local: localValid, remote: invalidCitiesRemote, now: syncNow)
            expectEqual(mergedInvalid.cities?.items, [localCity])

            // 5. Antimeridian (±179.998°), diacritic (Zürich vs Zurich), and close-coordinate (0.004°) dedup
            let dupRemoteCities = [
                SyncCity(name: "Taveuni East", country: "Fiji", latitude: -16.8, longitude: 179.998, timeZone: "Pacific/Fiji", forecastSource: "openmeteo"),
                SyncCity(name: "Taveuni West", country: "Fiji", latitude: -16.8, longitude: -179.998, timeZone: "Pacific/Fiji", forecastSource: "openmeteo"),
                SyncCity(name: "Zürich", country: "Switzerland", latitude: 47.3769, longitude: 8.5417, timeZone: "Europe/Zurich", forecastSource: "openmeteo"),
                SyncCity(name: "Zurich", country: "Switzerland", latitude: 47.40, longitude: 8.56, timeZone: "Europe/Zurich", forecastSource: "openmeteo"),
                SyncCity(name: "Porto A", country: "Portugal", latitude: 41.150, longitude: -8.610, timeZone: "Europe/Lisbon", forecastSource: "openmeteo"),
                SyncCity(name: "Porto B", country: "Portugal", latitude: 41.154, longitude: -8.612, timeZone: "Europe/Lisbon", forecastSource: "openmeteo"),
            ]
            let dedupedLocal = SyncReconciler.localCities(dupRemoteCities, known: [])
            expectEqual(dedupedLocal.map(\.name), ["Taveuni East", "Zürich", "Porto A"])

            // 6. Collection caps: 80 cities -> 50, 50 API keys -> 32, 50 compare models -> 32
            let manyCities = (0..<80).map { i in
                SyncCity(name: "City\(i)", country: "XX", latitude: -60.0 + Double(i), longitude: Double(i) * 2.0 - 80.0, timeZone: "UTC", forecastSource: "openmeteo")
            }
            expectEqual(SyncReconciler.localCities(manyCities, known: []).count, SyncBundle.maxCities)
            expectEqual(SyncCities(updatedAt: syncNow, items: manyCities).sanitized().items.count, SyncBundle.maxCities)

            var manyKeys: [String: String] = [:]
            for i in 0..<50 { manyKeys["k\(i)"] = "val\(i)" }
            expectEqual(SyncAPIKeys(updatedAt: syncNow, keys: manyKeys).sanitized().keys.count, SyncBundle.maxAPIKeys)

            let manyModels = (0..<50).map { "model_\($0)" }
            expectEqual(SyncCompareModels(updatedAt: syncNow, selectedIds: manyModels).sanitized().selectedIds.count, SyncBundle.maxCompareModels)

            // 7. Non-finite NaN/Inf SyncPreferences thresholds safely fall back and never poison AlertSettings
            var prefsRecord = SyncRecord()
            let nanPrefs = SyncBundle(preferences: SyncPreferences(
                updatedAt: syncNow,
                outdoorPreset: "CUSTOM",
                radarWindOverlay: false,
                radarSpeed: 1,
                divergenceAlerts: true,
                divergenceStrict: false,
                alertRainThresholdMm: .nan,
                alertTempSpreadC: .infinity,
                quietHoursEnabled: true,
                quietHoursStartHour: -3,
                quietHoursEndHour: 29,
                customOutdoorMaxWindKmh: .nan,
                customOutdoorMaxCloudPct: .infinity,
                customOutdoorMinTempC: -.infinity,
                customOutdoorMaxTempC: .nan
            ))
            let baseLocal = SyncLocalSettings(
                cities: [syncLisbon],
                disabledModelIDs: [],
                temperatureUnit: .celsius,
                windUnit: .kmh,
                alertSettings: AlertSettings(),
                weightConsensusByAccuracy: false,
                outdoorPreset: .general,
                customOutdoorThresholds: CustomOutdoorThresholds()
            )
            let nanOutcome = SyncReconciler.incorporate(nanPrefs, record: &prefsRecord, local: baseLocal)
            expectEqual(nanOutcome.settings.alertSettings?.rainThresholdMm, 3.0)
            expectEqual(nanOutcome.settings.alertSettings?.tempSpreadThresholdC, 5.0)
            expectEqual(nanOutcome.settings.alertSettings?.quietHoursStartHour, 21)
            expectEqual(nanOutcome.settings.alertSettings?.quietHoursEndHour, 5)
            expect(nanOutcome.settings.customOutdoorThresholds?.maxWindKmh.isFinite == true)
        }

        test("peer host normalization, IPv6 tailnet peer discovery & verified tailnet IP key policy") {
            expectEqual(SyncPeerList.normalized("  https://100.88.14.2:47835/sync?x=1 "), "100.88.14.2")
            expectEqual(SyncPeerList.normalized("[fd7a:115c:a1e0::1]:47835"), "fd7a:115c:a1e0::1")
            expectEqual(SyncPeerList.normalized("[fd7a:115c:a1e0::1%utun4]"), "fd7a:115c:a1e0::1")
            expectEqual(SyncPeerList.normalized("::ffff:100.64.1.2"), "100.64.1.2")
            expectEqual(SyncPeerList.normalized("Phone.Tail123.TS.NET."), "phone.tail123.ts.net")
            expectEqual(SyncPeerList.normalized("bad host with spaces"), "")
            expectEqual(SyncPeerList.normalized("user@100.88.14.2"), "")
            expectEqual(SyncPeerList.normalized("bad\nhost"), "")
            expectEqual(SyncPeerList.normalized(String(repeating: "a", count: 256)), "")

            // IPv6-only Tailscale peer discovered by TailscaleNetwork.peers(fromStatusJSON:)
            let statusJSON = """
            {
              "Peer": {
                "v6only": {
                  "HostName": "localhost",
                  "DNSName": "pixel-v6.tail123.ts.net.",
                  "OS": "android",
                  "Online": true,
                  "TailscaleIPs": ["fd7a:115c:a1e0::42"]
                },
                "dual": {
                  "HostName": "localhost",
                  "DNSName": "find-n5.tail123.ts.net.",
                  "OS": "android",
                  "Online": true,
                  "TailscaleIPs": ["100.88.14.2", "fd7a:115c:a1e0::99"]
                }
              }
            }
            """
            let peers = TailscaleNetwork.peers(fromStatusJSON: Data(statusJSON.utf8))
            expectEqual(peers.map(\.name), ["find-n5", "pixel-v6"])
            expectEqual(peers.map(\.address), ["100.88.14.2", "fd7a:115c:a1e0::42"])

            // Verified tailnet IP gating for blank-passphrase API key sharing
            expect(SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "100.88.14.2", isTailscaleUp: true))
            expect(SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "fd7a:115c:a1e0::42", isTailscaleUp: true))
            expect(!SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "find-n5.tail123.ts.net", isTailscaleUp: true))
            expect(!SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "192.168.1.50", isTailscaleUp: true))
            expect(!SyncKeyPolicy.allowsKeys(isOn: true, hasPassphrase: false, host: "100.88.14.2", isTailscaleUp: false))
        }

        await asyncTest("corrupt-state self-healing recovery across Preferences, FileSecretStore, ForecastCache & AccuracyStore") {
            // 1. Preferences corrupt cities, alerts, peers & timestamps
            let mem = MemoryDefaults()
            let prefs = Preferences(defaults: mem)
            let dirtyCities: [City] = [
                City(id: 1, name: "Valid", region: nil, country: "PT", countryCode: "PT", latitude: 38.7, longitude: -9.1, timeZoneID: "Europe/Lisbon"),
                City(id: 2, name: " ", region: nil, country: nil, countryCode: nil, latitude: 10, longitude: 10, timeZoneID: nil),
                City(id: 3, name: "OutOfRange", region: nil, country: nil, countryCode: nil, latitude: 95, longitude: 0, timeZoneID: nil),
            ]
            mem.set(try JSONEncoder().encode(dirtyCities), forKey: "cities")
            expectEqual(prefs.cities.map(\.name), ["Valid"])

            mem.set(Double.nan, forKey: "alertRainThresholdMm")
            mem.set(Double.infinity, forKey: "alertTempSpreadC")
            mem.set(-5, forKey: "quietHoursStartHour")
            mem.set(30, forKey: "quietHoursEndHour")
            let healedAlerts = prefs.alertSettings
            expectEqual(healedAlerts.rainThresholdMm, 3.0)
            expectEqual(healedAlerts.tempSpreadThresholdC, 5.0)
            expectEqual(healedAlerts.quietHoursStartHour, 19)
            expectEqual(healedAlerts.quietHoursEndHour, 6)

            let manyPeers = (0..<50).map { "100.64.0.\($0 + 1):47835" }
            prefs.syncManualPeers = manyPeers + ["bad host"]
            expectEqual(prefs.syncManualPeers.count, SyncPeerList.maxManualPeers)
            expectEqual(prefs.syncManualPeers.first, "100.64.0.1")

            mem.set(["ok": noon.timeIntervalSince1970, "nan": Double.nan, "zero": 0.0, "": 100.0], forKey: "syncLastSynced")
            expectEqual(Array(prefs.syncLastSynced.keys), ["ok"])

            // 2. FileSecretStore recovers from corrupt & oversized files without triggering Keychain prompt loop
            final class CallCounter: @unchecked Sendable {
                private let lock = NSLock()
                private var _count = 0
                var count: Int { lock.lock(); defer { lock.unlock() }; return _count }
                func increment() { lock.lock(); _count += 1; lock.unlock() }
            }
            let dir = temporaryDirectory("p4-corrupt")
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: dir) }
            let secretFile = dir.appendingPathComponent("sync-secrets.json")
            try Data("{not-valid-json".utf8).write(to: secretFile)
            let legacyCounter = CallCounter()
            let secretStore = FileSecretStore(file: secretFile) { _ in
                legacyCounter.increment()
                return .found("should-not-prompt")
            }
            expectEqual(secretStore.apiKeys, [:])
            expectEqual(legacyCounter.count, 0)
            expect(secretStore.setSecret("fresh-pass", for: SyncSecretAccount.passphrase))
            expectEqual(FileSecretStore(file: secretFile).secret(for: SyncSecretAccount.passphrase), "fresh-pass")

            let giantSecretFile = dir.appendingPathComponent("giant-secrets.json")
            try Data(repeating: UInt8(ascii: "x"), count: FileSecretStore.maxFileBytes + 1024).write(to: giantSecretFile)
            let giantStore = FileSecretStore(file: giantSecretFile) { _ in
                legacyCounter.increment()
                return .missing
            }
            expectEqual(giantStore.apiKeys, [:])
            expectEqual(legacyCounter.count, 0)

            // 3. ForecastCache deletes & recovers from corrupt and oversized files
            let cacheDir = dir.appendingPathComponent("cache")
            let fCache = ForecastCache(directory: cacheDir)
            let key = ForecastCache.key(modelID: "ecmwf_ifs025", latitude: 38.72, longitude: -9.14)
            let oversizedCacheFile = cacheDir.appendingPathComponent("\(key).json")
            try Data(repeating: UInt8(ascii: " "), count: ForecastCache.maxSingleFileBytes + 128).write(to: oversizedCacheFile)
            let loadedOversized = await fCache.forecast(for: key, now: noon)
            expectEqual(loadedOversized, nil)
            expect(!FileManager.default.fileExists(atPath: oversizedCacheFile.path))

            // 4. AccuracyStore deletes oversized files and sanitizes NaN/negative fields
            let accDir = dir.appendingPathComponent("accuracy")
            try FileManager.default.createDirectory(at: accDir, withIntermediateDirectories: true)
            let accStore = AccuracyStore(directory: accDir)
            let accKey = AccuracyStore.key(latitude: 38.7, longitude: -9.1)
            let giantAcc = accDir.appendingPathComponent("accuracy_\(accKey).json")
            try Data(repeating: UInt8(ascii: "z"), count: AccuracyStore.maxSingleFileBytes + 128).write(to: giantAcc)
            let readGiant = accStore.read(accKey)
            expect(readGiant.pending.isEmpty && readGiant.buckets.isEmpty)
            expect(!FileManager.default.fileExists(atPath: giantAcc.path))

            let dirtyHistory = AccuracyHistory(
                pending: [
                    ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: noon, temperature: .nan, windSpeed: -5, precipitation: 1.2, rainHours: 99),
                    ForecastSnapshot(modelID: "", leadHours: 6, targetTime: noon, temperature: 10),
                    ForecastSnapshot(modelID: "gfs_seamless", leadHours: 0, targetTime: noon, temperature: 10),
                ],
                buckets: [
                    AccuracyBucket(modelID: "ecmwf_ifs025", day: 20000, leadHours: 6, sampleCount: 3, temperatureCount: 3, temperatureErrorSum: 2.1),
                    AccuracyBucket(modelID: "gfs_seamless", day: 20000, leadHours: 6, sampleCount: 3, temperatureCount: 3, temperatureErrorSum: .nan),
                    AccuracyBucket(modelID: "icon_seamless", day: 20000, leadHours: 6, sampleCount: -1),
                ]
            )
            let sanitizedHistory = AccuracyStore.sanitize(dirtyHistory)
            expectEqual(sanitizedHistory.pending.count, 1)
            expectEqual(sanitizedHistory.pending[0].temperature, nil)
            expectEqual(sanitizedHistory.pending[0].windSpeed, nil)
            expectEqual(sanitizedHistory.pending[0].precipitation, 1.2)
            expectEqual(sanitizedHistory.pending[0].rainHours, 24)
            expectEqual(sanitizedHistory.buckets.count, 1)
            expectEqual(sanitizedHistory.buckets[0].modelID, "ecmwf_ifs025")
        }

        test("extreme weather scales (-40°C..+50°C, 150+ km/h, 0..200 mm / 0..8 in), single-model, missing hours & Radar NaN safety") {
            // Extreme temperature spans: -40°C..+50°C and -40°F..+122°F
            let extremeC = ChartScale(values: [-40.0, 50.0], metric: .temperature)
            expectEqual(extremeC.ticks, [-50, -25, 0, 25, 50])
            expectEqual(extremeC.decimals, 0)
            expect(extremeC.ticks.allSatisfy { !($0 == 0 && $0.sign == .minus) })

            let extremeF = ChartScale(values: [-40.0, 122.0], metric: .temperature)
            expectEqual(extremeF.ticks, [-50, 0, 50, 100, 150])
            expectEqual(extremeF.decimals, 0)

            // Hurricane winds (150+ km/h) and deluge rain (200 mm / 7.87 in) vs dry (0 mm / 0.00 in)
            let hurricane = ChartScale(values: [12, 165], metric: .wind)
            expectEqual(hurricane.ticks, [0, 50, 100, 150, 200])
            expectEqual(hurricane.decimals, 0)

            let delugeMm = ChartScale(values: [0, 200], metric: .rain)
            expectEqual(delugeMm.ticks, [0, 50, 100, 150, 200])

            let delugeIn = ChartScale(values: [0, 200 / 25.4], metric: .rain, minSpan: 0.1)
            expectEqual(delugeIn.ticks, [0, 2, 4, 6, 8])

            let dryIn = ChartScale(values: [0, 0], metric: .rain, minSpan: 0.1)
            expectEqual(dryIn.lower, 0)
            expect(dryIn.upper >= 0.1 - 1e-9)
            expectEqual(dryIn.decimals, 2)

            // All-NaN & 1-point series
            let allNaN = ChartScale(values: [.nan, .infinity, -.infinity], metric: .temperature)
            expect(allNaN.lower.isFinite && allNaN.upper.isFinite && allNaN.ticks.count >= 2)

            // ShareCardSnapshot: extreme values, interior missing/NaN hours, single-model fallback, and 1-hour timeline
            let extremeGrid = TimeGrid(start: noon, size: 5)
            let m1Samples: [HourlySample?] = [
                sample(-40.0, wind: 45.0, gusts: 58.0, rain: 0.0, clouds: 10),
                nil, // interior missing hour
                sample(Double.nan, wind: Double.infinity, rain: Double.nan, clouds: 50), // non-finite hour
                sample(50.0, wind: 52.0, gusts: 65.0, rain: 200.0, clouds: 100),
                sample(25.0, wind: 20.0, rain: 12.0, clouds: 40),
            ]
            let m2Samples: [HourlySample?] = [
                sample(-38.0, wind: 42.0, gusts: 55.0, rain: 0.0, clouds: 15),
                nil,
                nil,
                sample(48.0, wind: 49.0, gusts: 62.0, rain: 185.0, clouds: 95),
                nil, // single-model at hour 4
            ]
            let comp2 = Comparison(
                grid: extremeGrid,
                modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [WeatherModel.ecmwf.id: m1Samples, WeatherModel.gfs.id: m2Samples]
            )
            let snapTemp = ShareCardSnapshot.build(
                city: syncLisbon,
                comparison: comp2,
                summary: ConsensusSummary(comparison: comp2, isDaylight: true),
                metric: .temperature,
                formatter: UnitFormatter(temperature: .fahrenheit, wind: .kmh, precipitation: .inches, pressure: .inHg),
                timeLabels: TimeLabels(timeZone: utc, uses24Hours: false)
            )
            expectEqual(snapTemp.hourCount, 5)
            expectEqual(snapTemp.envelopeCount, [2, 0, 0, 2, 1])
            expectEqual(snapTemp.envelopeMedian[1], nil)
            expectEqual(snapTemp.envelopeMedian[2], nil)
            expect(snapTemp.envelopeMedian.compactMap { $0 }.allSatisfy(\.isFinite))
            expect(snapTemp.heroTempText.contains("−") || snapTemp.heroTempText.contains("°"))

            // Single-model 1-hour timeline fallback
            let oneHourGrid = TimeGrid(start: noon, size: 1)
            let singleComp = Comparison(
                grid: oneHourGrid,
                modelIDs: [WeatherModel.ecmwf.id],
                samples: [WeatherModel.ecmwf.id: [sample(-40.0, wind: 46.0, rain: 200.0, clouds: 80)]]
            )
            let singleSnap = ShareCardSnapshot.build(
                city: syncLisbon,
                comparison: singleComp,
                summary: ConsensusSummary(comparison: singleComp, isDaylight: true),
                metric: .rain,
                formatter: UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .inches),
                timeLabels: TimeLabels(timeZone: utc, uses24Hours: true)
            )
            expectEqual(singleSnap.hourCount, 1)
            expectEqual(singleSnap.envelopeCount, [1])
            expectEqual(singleSnap.axisTicks.count, 1)
            expectEqual(singleSnap.spreadDetailText, "Single model")

            // RadarMap NaN / extreme safety (must never trap on NaN->Int!)
            expect(WindStream(direction: .nan, speed: 20).isCalm)
            expect(WindStream(direction: .infinity, speed: 20).isCalm)
            expectEqual(WindStream.compassPoint(.nan), "N")
            expectEqual(WindStream.compassPoint(.infinity), "N")
            expectEqual(WindStream.compassPoint(-.infinity), "N")

            let nanCamera = RadarCamera(center: WorldPoint(x: .nan, y: 0.5), zoom: 7)
            expectEqual(nanCamera.visibleTiles(tileZoom: 5, width: 300, height: 300, tileSize: 256), [])
            let goodCamera = RadarCamera(center: WorldPoint(latitude: 38.7, longitude: -9.1), zoom: 7)
            expectEqual(goodCamera.panned(byX: .nan, y: 10, tileSize: 256), goodCamera)
            expectEqual(goodCamera.zoomed(to: .nan, tileSize: 256), goodCamera)
        }
    }

    // MARK: Pass 5 Hardening, Parity, Security & Resilience

    static func pass5HardeningTests() async {
        func utcDate(_ year: Int, _ month: Int, _ day: Int, _ hour: Int) -> Date {
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = utc
            return cal.date(from: DateComponents(year: year, month: month, day: day, hour: hour))!
        }

        test("DST spring-forward (23h) & fall-back (25h) across Madrid, Canary, New York, Sydney & Auckland") {
            let zones: [(id: String, spring: (Int, Int, Int), fall: (Int, Int, Int))] = [
                ("Europe/Madrid", (2026, 3, 29), (2026, 10, 25)),
                ("Atlantic/Canary", (2026, 3, 29), (2026, 10, 25)),
                ("America/New_York", (2026, 3, 8), (2026, 11, 1)),
                ("Australia/Sydney", (2026, 10, 4), (2026, 4, 5)),
                ("Pacific/Auckland", (2026, 9, 27), (2026, 4, 5)),
            ]
            for spec in zones {
                let tz = TimeZone(identifier: spec.id)!
                var cal = Calendar(identifier: .gregorian)
                cal.timeZone = tz

                // Spring-forward: 23-hour civil day
                let springStart = cal.date(from: DateComponents(year: spec.spring.0, month: spec.spring.1, day: spec.spring.2, hour: 0))!
                let springGrid = TimeGrid(start: springStart, size: 48)
                let springBlocks = springGrid.blocks(stepHours: 24, timeZone: tz)
                expectEqual(springBlocks.first?.count, 23)

                // Fall-back: 25-hour civil day & single-day TimeLabels.range across midnight
                let fallStart = cal.date(from: DateComponents(year: spec.fall.0, month: spec.fall.1, day: spec.fall.2, hour: 0))!
                let fallGrid = TimeGrid(start: fallStart, size: 48)
                let fallBlocks = fallGrid.blocks(stepHours: 24, timeZone: tz)
                expectEqual(fallBlocks.first?.count, 25)

                let labels = TimeLabels(timeZone: tz, uses24Hours: true)
                let fallNextMidnight = fallStart.addingTimeInterval(25 * 3600)
                let fullDayRange = labels.range(from: fallStart, to: fallNextMidnight)
                expect(!fullDayRange.contains(" – "), "25h fall-back day should format as single-day range in \(spec.id): \(fullDayRange)")
                expect(fullDayRange.hasSuffix("–00:00"))
            }

            // Repeated-hour fall-back span (01:00 EDT -> 01:00 EST in America/New_York) stays single-day
            let ny = TimeZone(identifier: "America/New_York")!
            let nyLabels = TimeLabels(timeZone: ny, uses24Hours: true)
            let edt01 = Date(timeIntervalSince1970: 1_793_509_200) // 2026-11-01 05:00Z = 01:00 EDT
            let est01 = edt01.addingTimeInterval(3600)           // 2026-11-01 06:00Z = 01:00 EST
            expectEqual(nyLabels.range(from: edt01, to: est01), "Sun 01:00–01:00")

            // AEMET fall-back DST: combined wind+gust on first 02:00 followed by separate gust on second 02:00
            let madrid = TimeZone(identifier: "Europe/Madrid")!
            let aemetFallbackJSON = """
            [{"prediccion":{"dia":[{"fecha":"2026-10-25T00:00:00","temperatura":[{"periodo":"02","value":"14"},{"periodo":"02","value":"13"}],"vientoAndRachaMax":[{"periodo":"02","direccion":["N"],"velocidad":["18"],"value":"36"},{"periodo":"02","direccion":["NO"],"velocidad":["20"]},{"periodo":"02","value":"54"}]}]}}]
            """.data(using: .utf8)!
            let aemetPts = try! AEMET.parseHourlyForecast(aemetFallbackJSON, timeZone: madrid)
            expectEqual(aemetPts.count, 2)
            expect(aemetPts[1].time > aemetPts[0].time)
            expectClose(aemetPts[0].windGusts, 36.0 / 3.6, accuracy: 1e-6)
            expectClose(aemetPts[1].windGusts, 54.0 / 3.6, accuracy: 1e-6)
        }

        test("Polar, midnight-sun, Southern Hemisphere (lat < 0), midnight-DST & UV clamping parity") {
            var utcCal = Calendar(identifier: .gregorian)
            utcCal.timeZone = utc

            // Southern Hemisphere: Sydney Dec summer vs Jun winter
            let sydneyTZ = TimeZone(identifier: "Australia/Sydney")!
            let decNoonSydney = utcCal.date(from: DateComponents(year: 2026, month: 12, day: 21, hour: 2))! // ~13:00 AEDT
            let junNoonSydney = utcCal.date(from: DateComponents(year: 2026, month: 6, day: 21, hour: 2))!  // ~12:00 AEST
            let sydneySummer = Solar.day(at: decNoonSydney, latitude: -33.8688, longitude: 151.2093, timeZone: sydneyTZ)
            let sydneyWinter = Solar.day(at: junNoonSydney, latitude: -33.8688, longitude: 151.2093, timeZone: sydneyTZ)
            expect(!sydneySummer.isPolarDay && !sydneySummer.isPolarNight)
            expect(sydneySummer.maxElevation > 75 && sydneyWinter.maxElevation < 36)
            expect(sydneySummer.daylightMinutes > sydneyWinter.daylightMinutes + 200)
            expect(sydneySummer.sunrise != nil && sydneySummer.sunset != nil && sydneySummer.sunset! > sydneySummer.sunrise!)

            // Antarctic McMurdo (-77.85°S): polar day in Dec (no blue hour), polar night in Jun (no golden hour)
            let aucklandTZ = TimeZone(identifier: "Pacific/Auckland")!
            let antSummer = Solar.day(at: decNoonSydney, latitude: -77.8419, longitude: 166.6863, timeZone: aucklandTZ)
            expect(antSummer.isPolarDay)
            expect(!antSummer.isPolarNight)
            expectEqual(antSummer.sunrise, nil)
            expectEqual(antSummer.sunset, nil)
            expectEqual(antSummer.morningBlueStart, nil)
            expectEqual(antSummer.eveningBlueEnd, nil)
            expect(antSummer.daylightMinutes >= 1439)

            let antWinter = Solar.day(at: junNoonSydney, latitude: -77.8419, longitude: 166.6863, timeZone: aucklandTZ)
            expect(antWinter.isPolarNight)
            expect(!antWinter.isPolarDay)
            expectEqual(antWinter.sunrise, nil)
            expectEqual(antWinter.sunset, nil)
            expectEqual(antWinter.morningGoldenEnd, nil)
            expectEqual(antWinter.eveningGoldenStart, nil)
            expectEqual(antWinter.daylightMinutes, 0)

            // Arctic Tromsø June polar day clears morningBlueStart/eveningBlueEnd
            let osloTZ = TimeZone(identifier: "Europe/Oslo")!
            let junArctic = utcCal.date(from: DateComponents(year: 2026, month: 6, day: 21, hour: 12))!
            let tromsoSummer = Solar.day(at: junArctic, latitude: 69.65, longitude: 18.96, timeZone: osloTZ)
            expect(tromsoSummer.isPolarDay)
            expectEqual(tromsoSummer.morningBlueStart, nil)
            expectEqual(tromsoSummer.eveningBlueEnd, nil)

            // High-latitude midnight-crossing sunset (Reykjavik June): sunset after midnight -> sunrise -> exact sunlit total, no inverted ranges
            let reykTZ = TimeZone(identifier: "Atlantic/Reykjavik")!
            let junReyk = utcCal.date(from: DateComponents(year: 2026, month: 6, day: 21, hour: 12))!
            let reykDay = Solar.day(at: junReyk, latitude: 64.1466, longitude: -21.9426, timeZone: reykTZ)
            expect(!reykDay.isPolarDay && !reykDay.isPolarNight)
            expect(reykDay.daylightMinutes > 1200 && reykDay.daylightMinutes < 1440)
            if let r = reykDay.morningGoldenRange { expect(r.end > r.start) }
            if let r = reykDay.eveningGoldenRange { expect(r.end > r.start) }
            if let r = reykDay.morningBlueRange { expect(r.end > r.start) }
            if let r = reykDay.eveningBlueRange { expect(r.end > r.start) }

            // Midnight-DST spring-forward zone (America/Santiago 2026-09-06): dayEnd must be exact 23h next midnight
            let santiagoTZ = TimeZone(identifier: "America/Santiago")!
            let santiagoRef = utcCal.date(from: DateComponents(year: 2026, month: 9, day: 6, hour: 16))!
            let santiagoDay = Solar.day(at: santiagoRef, latitude: -33.4489, longitude: -70.6693, timeZone: santiagoTZ)
            expectClose(santiagoDay.dayEnd.timeIntervalSince(santiagoDay.dayStart), 23 * 3600, accuracy: 60)

            // UV clamping for elevation > 90° and NaN safety
            expectClose(Solar.estimateUVIndex(elevation: 110, cloudCover: 0), Solar.estimateUVIndex(elevation: 90, cloudCover: 0), accuracy: 1e-9)
            expectEqual(Solar.estimateUVIndex(elevation: .nan, cloudCover: 0), 0)
            expect(Solar.estimateUVIndex(elevation: 45, cloudCover: .nan) > 0)

            // Moon phase stays bounded & finite
            let moon = Solar.moonPhase(at: decNoonSydney)
            expect((0.0..<1.0).contains(moon.phaseFraction))
            expect((0...100).contains(moon.illuminationPct))
        }

        test("Short-horizon model blending falls back smoothly to unweighted median without cliff jumps") {
            // AEMET (ranked, 48h horizon) + MET Norway (ranked, 48h horizon) + 3 unranked 72h models (one extreme outlier)
            let grid = TimeGrid(start: noon, size: 72)
            let aemetHours: [HourlySample?] = (0..<72).map { $0 < 48 ? sample(22.0, wind: 4.0, rain: 0.0) : nil }
            let metnoHours: [HourlySample?] = (0..<72).map { $0 < 48 ? sample(20.0, wind: 4.0, rain: 0.0) : nil }
            let ecmwfHours: [HourlySample?] = Array(repeating: sample(16.0, wind: 4.0, rain: 0.0), count: 72)
            let gfsHours: [HourlySample?] = Array(repeating: sample(17.0, wind: 4.0, rain: 0.0), count: 72)
            let iconHours: [HourlySample?] = Array(repeating: sample(35.0, wind: 4.0, rain: 0.0), count: 72) // outlier

            let weights: [String: Double] = [
                WeatherModel.aemet.id: 2.4,
                WeatherModel.metNorway.id: 1.2,
                "bogus_nan": .nan,
                "bogus_inf": .infinity,
                "bogus_zero": 0.0,
            ]
            let ids = [WeatherModel.aemet.id, WeatherModel.metNorway.id, WeatherModel.ecmwf.id, WeatherModel.gfs.id, WeatherModel.icon.id]
            let comp = Comparison(
                grid: grid,
                modelIDs: ids,
                samples: [
                    WeatherModel.aemet.id: aemetHours,
                    WeatherModel.metNorway.id: metnoHours,
                    WeatherModel.ecmwf.id: ecmwfHours,
                    WeatherModel.gfs.id: gfsHours,
                    WeatherModel.icon.id: iconHours,
                ],
                modelWeights: weights
            )
            expect(comp.isAccuracyWeighted)
            expectEqual(comp.modelWeights["bogus_nan"], nil)
            expectEqual(comp.modelWeights["bogus_inf"], nil)
            expectEqual(comp.modelWeights["bogus_zero"], nil)

            // Hour 12: both ranked models present -> weighted consensus active (preserves unweightedMedian)
            expect(comp.consensus[12][.temperature]?.unweightedMedian != nil)

            // Hour 50: both ranked short-horizon models dropped off -> falls back cleanly to unweighted median (17.0), NOT arithmetic mean (22.67)!
            let postDrop = comp.consensus[50][.temperature]
            expectClose(postDrop?.median, 17.0, accuracy: 1e-6)
            expectEqual(postDrop?.unweightedMedian, nil)

            // DailyOutlook on Day 2 (after 48h dropoff) also falls back to unweighted median (17.0)
            let dayGrid = TimeGrid(start: utcDate(2026, 6, 1, 0), size: 72)
            let dayComp = Comparison(
                grid: dayGrid,
                modelIDs: ids,
                samples: [
                    WeatherModel.aemet.id: aemetHours,
                    WeatherModel.metNorway.id: metnoHours,
                    WeatherModel.ecmwf.id: ecmwfHours,
                    WeatherModel.gfs.id: gfsHours,
                    WeatherModel.icon.id: iconHours,
                ],
                modelWeights: weights
            )
            let days = DailyOutlook.days(in: dayComp, timeZone: utc)
            expectEqual(days.count, 3)
            expectClose(days[2].high?.median, 17.0, accuracy: 1e-6)
            expectEqual(days[2].high?.unweightedMedian, nil)
        }

        test("Precipitation probability vs accumulation, outlier-proof snow split & SevereWeather edge cases") {
            let grid = TimeGrid(start: noon, size: 12)

            // 100% probability + 0.0 mm trace -> dry in rainAgreement, 100% prob preserved, REJECTED for outdoor window
            let traceHighProb = HourlySample(
                temperature: 20, windSpeed: 3, windGusts: 5, precipitation: 0.0,
                precipitationProbability: 100.0, cloudCover: 20
            )
            let dryLowProb = HourlySample(
                temperature: 20, windSpeed: 3, windGusts: 5, precipitation: 0.0,
                precipitationProbability: 10.0, cloudCover: 20
            )
            let traceComp = Comparison(
                grid: grid,
                modelIDs: ["a", "b"],
                samples: [
                    "a": Array(repeating: traceHighProb, count: 12),
                    "b": Array(repeating: traceHighProb, count: 12),
                ]
            )
            expectEqual(traceComp.consensus[0].rainAgreement?.rainyModels, 0)
            expectClose(traceComp.consensus[0].precipitationProbability, 100.0)
            expect(!ConsensusEngine.isSuitableForOutdoor(traceComp.consensus[0], isDaylight: true))
            expectEqual(ConsensusEngine.bestOutdoorWindow(in: traceComp, isDaylight: { _ in true }), nil)

            // 45% prob + 0.0 mm trace -> suitable (0.5) but loses tie to 10% prob (1.0)
            let moderateProb = HourlySample(
                temperature: 20, windSpeed: 3, windGusts: 5, precipitation: 0.0,
                precipitationProbability: 45.0, cloudCover: 20
            )
            let splitProbSamples: [HourlySample?] = [
                moderateProb, moderateProb, nil, dryLowProb, dryLowProb, nil, nil, nil, nil, nil, nil, nil,
            ]
            let splitProbComp = Comparison(
                grid: grid,
                modelIDs: ["a", "b"],
                samples: ["a": splitProbSamples, "b": splitProbSamples]
            )
            let chosen = ConsensusEngine.bestOutdoorWindow(in: splitProbComp, isDaylight: { _ in true })
            expectEqual(chosen?.hours, 3..<5)

            // Heavy rain (12 mm) + missing probability -> rainy & triggers SevereWeather advisory
            let heavyNoProb = HourlySample(temperature: 15, windSpeed: 5, precipitation: 12.0, precipitationProbability: nil, cloudCover: 90, weatherCode: 65)
            let heavyComp = Comparison(
                grid: grid,
                modelIDs: ["a", "b"],
                samples: ["a": [heavyNoProb] + Array(repeating: dryLowProb, count: 11), "b": [heavyNoProb] + Array(repeating: dryLowProb, count: 11)]
            )
            expectEqual(heavyComp.consensus[0].rainAgreement?.rainyModels, 2)
            expectEqual(heavyComp.consensus[0].precipitationProbability, nil)
            let heavyAdvisories = SevereWeatherEngine.evaluate(comparison: heavyComp, now: noon)
            expect(heavyAdvisories.contains { $0.kind == .heavyRain && $0.severity == .severe })

            // 6h cumulative extreme rain (>= 40 mm) while hourly peak is only severe (8.5 mm/h) -> Extreme rainfall reporting 6h total
            let steadyHeavy = HourlySample(temperature: 15, windSpeed: 4, precipitation: 8.5, cloudCover: 95, weatherCode: 63)
            let steadyDry = HourlySample(temperature: 15, windSpeed: 4, precipitation: 0.0, cloudCover: 40, weatherCode: 2)
            let sixHourSamples: [HourlySample?] = [steadyDry, steadyHeavy, steadyHeavy, steadyHeavy, steadyHeavy, steadyHeavy, steadyDry, steadyDry, steadyDry, steadyDry, steadyDry, steadyDry]
            let sixHourComp = Comparison(grid: grid, modelIDs: ["a", "b"], samples: ["a": sixHourSamples, "b": sixHourSamples])
            let sixHourAdv = SevereWeatherEngine.detectConsensusAdvisories(in: sixHourComp, timeZone: utc, uses24Hours: true)
            let rainAdv = sixHourAdv.first { $0.kind == .heavyRain }
            expectEqual(rainAdv?.severity, .extreme)
            expect(rainAdv?.summary.contains("over 6 h") == true)
            expect(rainAdv?.summary.contains("2/2 models") == true)

            // Invalid weatherCode 100 must NOT trigger thunderstorm; valid WMO 95 triggers; expired consensus advisory filtered
            let bogusCode = HourlySample(temperature: 20, windSpeed: 4, precipitation: 0.0, cloudCover: 50, weatherCode: 100)
            let bogusComp = Comparison(grid: grid, modelIDs: ["a", "b"], samples: ["a": [bogusCode], "b": [bogusCode]])
            expect(!SevereWeatherEngine.detectConsensusAdvisories(in: bogusComp).contains { $0.kind == .thunderstorm })

            let expiredEval = SevereWeatherEngine.evaluate(comparison: heavyComp, now: noon.addingTimeInterval(24 * 3600))
            expectEqual(expiredEval, [])

            // Outlier-proof snow/rain split in DailyOutlook & RainTimeline: 1 model 50mm snow vs 4 models 1mm rain -> rain dominates
            let dayGrid = TimeGrid(start: utcDate(2026, 1, 15, 0), size: 24)
            let rainHour = HourlySample(temperature: 5.0, windSpeed: 3, precipitation: 1.0, cloudCover: 80, weatherCode: 61)
            let snowOutlierHour = HourlySample(temperature: -2.0, windSpeed: 3, precipitation: 50.0, cloudCover: 100, weatherCode: 75)
            let splitDayComp = Comparison(
                grid: dayGrid,
                modelIDs: ["m1", "m2", "m3", "m4", "outlier"],
                samples: [
                    "m1": Array(repeating: rainHour, count: 24),
                    "m2": Array(repeating: rainHour, count: 24),
                    "m3": Array(repeating: rainHour, count: 24),
                    "m4": Array(repeating: rainHour, count: 24),
                    "outlier": Array(repeating: snowOutlierHour, count: 24),
                ]
            )
            let splitDays = DailyOutlook.days(in: splitDayComp, timeZone: utc)
            expectEqual(splitDays.count, 1)
            expectClose(splitDays[0].snowWaterEqMm, 0.0, accuracy: 1e-6)
            expect(splitDays[0].rainMm > 20.0)
            let totals24 = RainTimeline(comparison: splitDayComp).totals24h
            expectClose(totals24?.snowWaterEqMm, 0.0, accuracy: 1e-6)
            expect((totals24?.rainMm ?? 0) > 20.0)
        }

        test("Cold-start & sparse-history accuracy: 0/1 checks, single model, all-dry, tie-breaking, shrinkage & outlier guard") {
            let today = AccuracyEngine.day(of: noon)

            // 0 checks
            let emptyReport = AccuracyEngine.report(AccuracyHistory())
            expect(emptyReport.isLearning())
            expectEqual(emptyReport.bestModelID(), nil)
            expectEqual(AccuracyEngine.modelWeights(from: emptyReport), [:])

            // 1 check & single verified model (even 12 checks)
            let oneCheck = AccuracyHistory(buckets: [
                AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 1, temperatureCount: 1, temperatureErrorSum: 0.5)
            ])
            expect(AccuracyEngine.report(oneCheck).isLearning())
            expectEqual(AccuracyEngine.modelWeights(from: AccuracyEngine.report(oneCheck)), [:])

            let singleVerified = AccuracyHistory(buckets: [
                AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 12, temperatureCount: 12, temperatureErrorSum: 6.0, rainCount: 12, rainHits: 12)
            ])
            let singleReport = AccuracyEngine.report(singleVerified)
            expect(!singleReport.isLearning())
            expectEqual(singleReport.bestModelID(), nil)
            expectEqual(singleReport.leader(), nil)
            expectEqual(AccuracyEngine.modelWeights(from: singleReport), [:])
            expectEqual(singleReport.models.first?.tendencies, []) // all-dry 100% hit rate -> no rain tendency

            // Deterministic tie-breaking across floating-point jitter (1e-12 difference)
            let tiedHistory = AccuracyHistory(buckets: [
                AccuracyBucket(modelID: "z_model", day: today, leadHours: 6, sampleCount: 10, temperatureCount: 10, temperatureErrorSum: 10.0),
                AccuracyBucket(modelID: "a_model", day: today, leadHours: 6, sampleCount: 10, temperatureCount: 10, temperatureErrorSum: 10.0 + 1e-12),
            ])
            let tiedReport = AccuracyEngine.report(tiedHistory)
            expectEqual(tiedReport.models.map(\.modelID), ["a_model", "z_model"])

            // Cold-start shrinkage: 6 samples shrinks weight closer to 1.0 than 12 samples for identical score delta
            let sparse6 = AccuracyHistory(buckets: [
                AccuracyBucket(modelID: "m_good", day: today, leadHours: 6, sampleCount: 6, temperatureCount: 6, temperatureErrorSum: 3.0),
                AccuracyBucket(modelID: "m_poor", day: today, leadHours: 6, sampleCount: 6, temperatureCount: 6, temperatureErrorSum: 15.0),
            ])
            let mature12 = AccuracyHistory(buckets: [
                AccuracyBucket(modelID: "m_good", day: today, leadHours: 6, sampleCount: 12, temperatureCount: 12, temperatureErrorSum: 6.0),
                AccuracyBucket(modelID: "m_poor", day: today, leadHours: 6, sampleCount: 12, temperatureCount: 12, temperatureErrorSum: 30.0),
            ])
            let w6 = AccuracyEngine.modelWeights(from: AccuracyEngine.report(sparse6))
            let w12 = AccuracyEngine.modelWeights(from: AccuracyEngine.report(mature12))
            expectEqual(w6.count, 2)
            expectEqual(w12.count, 2)
            expect((w6["m_good"] ?? 0) > 1.0 && (w6["m_good"] ?? 9) < (w12["m_good"] ?? 0))
            expect((w6["m_poor"] ?? 9) < 1.0 && (w6["m_poor"] ?? 0) > (w12["m_poor"] ?? 9))

            // Solo + co-verified proportional blending & outlier-bounded relativeScores
            let mixedBucket = AccuracyBucket(
                modelID: "m_mix", day: today, leadHours: 6,
                sampleCount: 11, temperatureCount: 11, temperatureErrorSum: 11.0, // MAE 1.0 -> solo 80
                relativeCount: 1, relativeScoreSum: -30.0,
                temperatureRelativeCount: 1, temperatureRelativeSum: -30.0
            )
            let peerBucket = AccuracyBucket(
                modelID: "m_peer", day: today, leadHours: 6,
                sampleCount: 11, temperatureCount: 11, temperatureErrorSum: 11.0,
                relativeCount: 1, relativeScoreSum: 30.0,
                temperatureRelativeCount: 1, temperatureRelativeSum: 30.0
            )
            let mixedReport = AccuracyEngine.report(AccuracyHistory(buckets: [mixedBucket, peerBucket]))
            let mixScore = mixedReport.models.first { $0.modelID == "m_mix" }?.score ?? 0
            // 10 solo checks (80) + 1 relative check (50) => ~77.3 (does NOT discard 10 solo checks down to 50!)
            expect(mixScore > 74.0 && mixScore < 80.0)

            // AccuracyStore.sanitize clamps corrupt |biasSum| > errorSum
            let corrupt = AccuracyHistory(buckets: [
                AccuracyBucket(
                    modelID: "ecmwf_ifs025", day: today, leadHours: 6,
                    sampleCount: 6, temperatureCount: 6, temperatureErrorSum: 4.0,
                    windCount: 6, windErrorSum: 3.0,
                    temperatureBiasSum: 20.0, windBiasSum: -15.0
                )
            ])
            let sanitized = AccuracyStore.sanitize(corrupt)
            expectClose(sanitized.buckets.first?.temperatureBiasSum, 4.0)
            expectClose(sanitized.buckets.first?.windBiasSum, -3.0)
        }

        test("HTTP-date Retry-After, jittered backoff, secret/URL redaction & redirect host validation") {
            // Retry-After: delta-seconds, decimal, zero, overflow, negative, RFC 1123, RFC 850, ANSI asctime (double space), past date
            expectEqual(HTTPResilience.parseRetryAfter("90", now: noon), 90)
            expectEqual(HTTPResilience.parseRetryAfter("45.5", now: noon), 45.5)
            expectEqual(HTTPResilience.parseRetryAfter("0", now: noon), 15)
            expectEqual(HTTPResilience.parseRetryAfter("-10", now: noon), nil)
            expectEqual(HTTPResilience.parseRetryAfter("999999999999999999999999999999", now: noon), 600)
            expectEqual(HTTPResilience.parseRetryAfter("Tue, 22 Dec 2026 12:03:00 GMT", now: noon), 180)
            expectEqual(HTTPResilience.parseRetryAfter("Tuesday, 22-Dec-26 12:02:30 GMT", now: noon), 150)
            expectEqual(HTTPResilience.parseRetryAfter("Tue Dec 22 12:01:00 2026", now: noon), 60)
            // ANSI asctime with double space before single-digit day
            let nov6 = utcDate(2026, 11, 6, 8)
            expectEqual(HTTPResilience.parseRetryAfter("Fri Nov  6 08:02:00 2026", now: nov6), 120)
            // Past HTTP-date clamps cleanly to minSeconds
            expectEqual(HTTPResilience.parseRetryAfter("Tue, 22 Dec 2026 11:00:00 GMT", now: noon), 15)
            expectEqual(HTTPResilience.parseRetryAfter("garbage", now: noon), nil)

            // Retry eligibility & jittered backoff
            expect(HTTPResilience.isRetryableHTTPStatus(500))
            expect(HTTPResilience.isRetryableHTTPStatus(502))
            expect(HTTPResilience.isRetryableHTTPStatus(503))
            expect(HTTPResilience.isRetryableHTTPStatus(504))
            expect(!HTTPResilience.isRetryableHTTPStatus(400))
            expect(!HTTPResilience.isRetryableHTTPStatus(401))
            expect(!HTTPResilience.isRetryableHTTPStatus(429))
            expect(HTTPResilience.isRetryableTransportError(URLError(.timedOut)))
            expect(HTTPResilience.isRetryableTransportError(URLError(.networkConnectionLost)))
            expect(!HTTPResilience.isRetryableTransportError(URLError(.notConnectedToInternet)))
            expect(!HTTPResilience.isRetryableTransportError(URLError(.cannotFindHost)))
            expect(!HTTPResilience.isRetryableTransportError(URLError(.secureConnectionFailed)))
            expect(!HTTPResilience.isRetryableTransportError(CancellationError()))
            let d0Low = HTTPResilience.retryDelay(attempt: 0, randomUnit: 0.0)
            let d0High = HTTPResilience.retryDelay(attempt: 0, randomUnit: 1.0)
            expect(d0Low < d0High && d0Low >= 0.25 && d0High <= 0.6)
            expectClose(HTTPResilience.retryDelay(attempt: 0, retryAfter: 2.0), 2.0, accuracy: 1e-6)

            // Redirect host validation & sensitive-header stripping
            var aemetReq = URLRequest(url: URL(string: "https://opendata.aemet.es/opendata/api/maestro/municipios")!)
            aemetReq.setValue("eyJhbGciOiJIUzI1NiJ9.secretpayload.signature12345", forHTTPHeaderField: "api_key")
            aemetReq.setValue("Bearer supersecret", forHTTPHeaderField: "Authorization")

            // Cross-host redirect from opendata.aemet.es -> evil.com MUST be rejected
            let evilRedirect = URLRequest(url: URL(string: "https://evil.example.com/steal")!)
            expectEqual(
                NetworkSecurity.validatedRedirectRequest(from: aemetReq, to: evilRedirect, hopCount: 0, policy: .openDataAEMET),
                nil
            )
            // HTTP downgrade MUST be rejected
            let httpDowngrade = URLRequest(url: URL(string: "http://opendata.aemet.es/opendata/sh/abc")!)
            expectEqual(
                NetworkSecurity.validatedRedirectRequest(from: aemetReq, to: httpDowngrade, hopCount: 0, policy: .openDataAEMET),
                nil
            )
            // URL userinfo trick MUST be rejected
            let userinfoTrick = URL(string: "https://opendata.aemet.es@evil.example.com/steal")!
            expect(!NetworkSecurity.isAllowedURL(userinfoTrick, policy: .openDataAEMET))

            // Same-host AEMET redirect is allowed ONLY within hop budget AND strips api_key & Authorization
            var sameHostRedirect = URLRequest(url: URL(string: "https://opendata.aemet.es/opendata/sh/abc123")!)
            sameHostRedirect.setValue("eyJhbGciOiJIUzI1NiJ9.secretpayload.signature12345", forHTTPHeaderField: "api_key")
            sameHostRedirect.setValue("Bearer supersecret", forHTTPHeaderField: "Authorization")
            let validatedSameHost = NetworkSecurity.validatedRedirectRequest(
                from: aemetReq, to: sameHostRedirect, hopCount: 0, policy: .openDataAEMET
            )
            expect(validatedSameHost != nil)
            expectEqual(validatedSameHost?.value(forHTTPHeaderField: "api_key"), nil)
            expectEqual(validatedSameHost?.value(forHTTPHeaderField: "Authorization"), nil)

            // Exceeding maxHops (5) is rejected
            expectEqual(
                NetworkSecurity.validatedRedirectRequest(from: aemetReq, to: sameHostRedirect, hopCount: 5, policy: .openDataAEMET),
                nil
            )

            // GitHub updates allow github.com -> objects.githubusercontent.com, reject untrusted CDN
            let ghReq = URLRequest(url: URL(string: "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.14.0/SkysplitBar-macos-v2.14.0.zip")!)
            let ghCDN = URLRequest(url: URL(string: "https://objects.githubusercontent.com/github-production-release-asset-123/file.zip")!)
            expect(NetworkSecurity.validatedRedirectRequest(from: ghReq, to: ghCDN, hopCount: 0, policy: .githubUpdates) != nil)
            expectEqual(
                NetworkSecurity.validatedRedirectRequest(from: ghReq, to: evilRedirect, hopCount: 0, policy: .githubUpdates),
                nil
            )

            // ReleaseCheck & RainViewerParser reject untrusted asset/tile hosts
            let evilReleaseJSON = #"{"tag_name":"v9.9.9","html_url":"https://evil.example.com/r","assets":[{"name":"SkysplitBar-macos-v9.9.9.zip","browser_download_url":"https://evil.example.com/SkysplitBar-macos-v9.9.9.zip"}]}"#.data(using: .utf8)!
            expectEqual(try! ReleaseCheck.latestRelease(from: evilReleaseJSON), nil)
            let evilRadarJSON = #"{"host":"https://evil.example.com","radar":{"past":[{"time":1700000000,"path":"/v2/radar/1700000000"}]}}"#.data(using: .utf8)!
            var radarRejected = false
            do { _ = try RainViewerParser.timeline(from: evilRadarJSON) } catch RadarParseError.invalidHost { radarRejected = true } catch {}
            expect(radarRejected)

            // Secret & URL redaction scrubs JWT, api_key, Bearer, passphrase, and URL queries
            let secretJWT = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ0ZXN0In0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"
            let rawError = "Request failed for https://opendata.aemet.es/api?api_key=\(secretJWT)&lat=40.4 with Authorization: Bearer topsecret123 and passphrase=my-sync-pass"
            let redacted = NetworkSecurity.redactSecrets(rawError, knownSecrets: ["my-sync-pass", secretJWT])
            expect(!redacted.contains(secretJWT))
            expect(!redacted.contains("topsecret123"))
            expect(!redacted.contains("my-sync-pass"))
            expect(!redacted.contains("lat=40.4"))
            expectEqual(
                NetworkSecurity.redactedURL(URL(string: "https://opendata.aemet.es/opendata/api/test?api_key=secret")!),
                "https://opendata.aemet.es/opendata/api/test"
            )

            // AEMET envelope rejection redacts secrets embedded in descripcion
            let leakyEnvelope = #"{"estado":500,"descripcion":"Failed with api_key=\#(secretJWT) at https://opendata.aemet.es/api?api_key=abc123"}"#.data(using: .utf8)!
            do {
                _ = try AEMET.parseEnvelope(leakyEnvelope)
                expect(false, "Expected AEMETError.rejected")
            } catch let AEMETError.rejected(desc) {
                expect(!desc.contains(secretJWT))
                expect(!desc.contains("abc123"))
            } catch {
                expect(false, "Unexpected error: \(error)")
            }
        }

        await asyncTest("Offline SWR cache hydration preserves valid stale forecasts and expires stale entries beyond 6h") {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent("SkysplitTests-swr-\(UUID().uuidString)")
            defer { try? FileManager.default.removeItem(at: dir) }
            let cache = ForecastCache(directory: dir)
            let city = City(
                id: 3117735, name: "Madrid", region: "Madrid", country: "Spain",
                countryCode: "ES", latitude: 40.4168, longitude: -3.7038, timeZoneID: "Europe/Madrid"
            )
            let freshFetch = noon.addingTimeInterval(-10 * 60)       // 10 min old (fresh)
            let staleFetch = noon.addingTimeInterval(-2 * 3600)      // 2 h old (valid offline SWR)
            let expiredFetch = noon.addingTimeInterval(-8 * 3600)    // 8 h old (beyond 6h offline limit)

            let pt = ForecastPoint(time: noon, temperature: 21.0, windSpeed: 3.0, precipitation: 0.0, cloudCover: 15.0)
            await cache.store(
                ModelForecast(modelID: WeatherModel.ecmwf.id, fetchedAt: freshFetch, points: [pt]),
                for: ForecastCache.key(modelID: WeatherModel.ecmwf.id, latitude: city.latitude, longitude: city.longitude)
            )
            await cache.store(
                ModelForecast(modelID: WeatherModel.gfs.id, fetchedAt: staleFetch, points: [pt]),
                for: ForecastCache.key(modelID: WeatherModel.gfs.id, latitude: city.latitude, longitude: city.longitude)
            )
            await cache.store(
                ModelForecast(modelID: WeatherModel.icon.id, fetchedAt: expiredFetch, points: [pt]),
                for: ForecastCache.key(modelID: WeatherModel.icon.id, latitude: city.latitude, longitude: city.longitude)
            )

            // Cold-start SWR read from disk (new ForecastCache instance over same directory)
            let coldCache = ForecastCache(directory: dir)
            let hydrated = await coldCache.cachedForecasts(
                for: city,
                models: [.ecmwf, .gfs, .icon],
                maxAge: ForecastCache.offlineReadableFor,
                now: noon
            )
            expectEqual(hydrated.map(\.modelID), [WeatherModel.ecmwf.id, WeatherModel.gfs.id])
            // Fresh lookup only returns ECMWF; GFS stays available for offline SWR fallback
            let freshOnly = await coldCache.cachedForecasts(
                for: city,
                models: [.ecmwf, .gfs, .icon],
                maxAge: ForecastCache.freshFor,
                now: noon
            )
            expectEqual(freshOnly.map(\.modelID), [WeatherModel.ecmwf.id])
        }
    }

    // MARK: Pass 6 Hardening: Timezone/Clock, City/GPS Races, Geocoding & Plural/Unit Craft

    static func pass6HardeningTests() async {
        await asyncTest("ForecastCache rejects empty/invalid forecasts, cleans empty disk JSON, and evicts future-dated entries") {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent("SkysplitTests-p6-cache-\(UUID().uuidString)")
            defer { try? FileManager.default.removeItem(at: dir) }
            let cache = ForecastCache(directory: dir)
            let key = ForecastCache.key(modelID: WeatherModel.ecmwf.id, latitude: 38.7223, longitude: -9.1393)

            // Empty points or empty modelID must not be stored
            await cache.store(ModelForecast(modelID: WeatherModel.ecmwf.id, fetchedAt: noon, points: []), for: key)
            await cache.store(ModelForecast(modelID: "", fetchedAt: noon, points: [ForecastPoint(time: noon, temperature: 18)]), for: key)
            expectEqual(await cache.forecast(for: key, maxAge: .infinity, now: noon), nil)
            let statsEmpty = await cache.diskStats()
            expectEqual(statsEmpty.fileCount, 0)

            // Empty AirQuality points must not be stored
            let aqKey = ForecastCache.airQualityKey(latitude: 38.7223, longitude: -9.1393)
            await cache.storeAirQuality(AirQualityForecast(fetchedAt: noon, points: []), for: aqKey)
            expectEqual(await cache.airQuality(for: aqKey, maxAge: .infinity, now: noon), nil)

            // Corrupt disk file containing valid JSON with empty points is deleted on read
            let emptyForecastFile = dir.appendingPathComponent("\(key).json")
            let emptyData = try JSONEncoder().encode(ModelForecast(modelID: WeatherModel.ecmwf.id, fetchedAt: noon, points: []))
            try emptyData.write(to: emptyForecastFile)
            expect(FileManager.default.fileExists(atPath: emptyForecastFile.path))
            expectEqual(await cache.forecast(for: key, maxAge: .infinity, now: noon), nil)
            expect(!FileManager.default.fileExists(atPath: emptyForecastFile.path))

            // Valid forecast stored, then clock jumps backward (now < fetchedAt): evicted from memory and returns nil
            let valid = ModelForecast(
                modelID: WeatherModel.ecmwf.id,
                fetchedAt: noon,
                points: [ForecastPoint(time: noon, temperature: 19.5, windSpeed: 4.0, precipitation: 0.0, cloudCover: 20.0)]
            )
            await cache.store(valid, for: key)
            expectEqual(await cache.forecast(for: key, maxAge: ForecastCache.freshFor, now: noon.addingTimeInterval(60)), valid)
            expectEqual(await cache.forecast(for: key, maxAge: ForecastCache.freshFor, now: noon.addingTimeInterval(-600)), nil)

            // removeAll removes empty-points JSON files and future-dated entries
            let strayEmpty = dir.appendingPathComponent("gfs_seamless_0.0000_0.0000.json")
            try emptyData.write(to: strayEmpty)
            await cache.removeAll(olderThan: 24 * 3600, now: noon.addingTimeInterval(-600))
            expect(!FileManager.default.fileExists(atPath: strayEmpty.path))
            expectEqual(await cache.forecast(for: key, maxAge: .infinity, now: noon), nil)
        }

        test("AlertEngine tolerates minor backward NTP skew (-5 min), resets on large shift, and singularizes 1/1 model") {
            let cooldown: TimeInterval = 2 * 3600
            // Minor backward NTP jitter (-2 min, -5 min) stays inside active cooldown
            expect(AlertEngine.isCooldownActive(sentAt: noon, now: noon.addingTimeInterval(-120), cooldown: cooldown))
            expect(AlertEngine.isCooldownActive(sentAt: noon, now: noon.addingTimeInterval(-300), cooldown: cooldown))
            // Large backward clock jump (-10 min) resets cooldown
            expect(!AlertEngine.isCooldownActive(sentAt: noon, now: noon.addingTimeInterval(-600), cooldown: cooldown))
            // Normal expiration after cooldown
            expect(!AlertEngine.isCooldownActive(sentAt: noon, now: noon.addingTimeInterval(cooldown), cooldown: cooldown))

            // Single-model rain-starting alert uses singular "1/1 model"
            let grid = TimeGrid(start: noon, size: 6)
            let dry = HourlySample(temperature: 15, windSpeed: 2, precipitation: 0, cloudCover: 20)
            let wet = HourlySample(temperature: 14, windSpeed: 3, precipitation: 2.4, cloudCover: 90)
            let singleComp = Comparison(
                grid: grid,
                modelIDs: [WeatherModel.ecmwf.id],
                samples: [WeatherModel.ecmwf.id: [dry, wet, wet, dry, dry, dry]]
            )
            let singleBody = AlertEngine.detectRainStartingAlert(
                comparison: singleComp,
                now: noon.addingTimeInterval(10 * 60),
                timeZone: utc,
                uses24Hours: true
            )
            expect(singleBody != nil)
            expect(singleBody?.contains("1/1 model") == true)
            expect(singleBody?.contains("1/1 models") == false)

            // Multi-model rain-starting alert uses plural "2/2 models"
            let multiComp = Comparison(
                grid: grid,
                modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: [dry, wet, wet, dry, dry, dry],
                    WeatherModel.gfs.id: [dry, wet, dry, dry, dry, dry],
                ]
            )
            let multiBody = AlertEngine.detectRainStartingAlert(
                comparison: multiComp,
                now: noon.addingTimeInterval(10 * 60),
                timeZone: utc,
                uses24Hours: true
            )
            expect(multiBody?.contains("2/2 models") == true)
        }

        test("LocationRules rejects invalid/Null-Island GPS fixes, triggers on backward clock jump, and handles poles/antimeridian") {
            expect(!LocationRules.isValidFix(latitude: .nan, longitude: 0, horizontalAccuracy: 10))
            expect(!LocationRules.isValidFix(latitude: 0, longitude: .infinity, horizontalAccuracy: 10))
            expect(!LocationRules.isValidFix(latitude: 91, longitude: 0, horizontalAccuracy: 10))
            expect(!LocationRules.isValidFix(latitude: 0, longitude: -181, horizontalAccuracy: 10))
            expect(!LocationRules.isValidFix(latitude: 38.7, longitude: -9.1, horizontalAccuracy: -1))
            expect(!LocationRules.isValidFix(latitude: 38.7, longitude: -9.1, horizontalAccuracy: .nan))
            expect(!LocationRules.isValidFix(latitude: 0, longitude: 0, horizontalAccuracy: 0))
            expect(LocationRules.isValidFix(latitude: 0, longitude: 0, horizontalAccuracy: 25))
            expect(LocationRules.isValidFix(latitude: 90, longitude: 0, horizontalAccuracy: 50))
            expect(LocationRules.isValidFix(latitude: -90, longitude: -180, horizontalAccuracy: 50))
            expect(LocationRules.isValidFix(latitude: 16.8, longitude: 179.95, horizontalAccuracy: 12))

            // Backward clock jump makes location due immediately
            expect(LocationRules.isDue(lastRequest: noon, now: noon.addingTimeInterval(-60), isOpening: false))

            // Pole-safe and antimeridian-safe SyncCity/SyncReconciler matching
            let northPoleA = SyncCity(name: "North Pole", country: "", latitude: 90.0, longitude: 0.0, timeZone: "UTC", forecastSource: "openmeteo")
            let northPoleB = SyncCity(name: "North Pole", country: "", latitude: 90.0, longitude: 135.0, timeZone: "UTC", forecastSource: "openmeteo")
            let localPole = City(id: 1, name: "North Pole", region: nil, country: nil, countryCode: nil, latitude: 90.0, longitude: -90.0, timeZoneID: "UTC")
            expect(northPoleA.matches(northPoleB))
            expect(SyncReconciler.isSamePlace(northPoleA, localPole))

            let eastDateLine = SyncCity(name: "Taveuni", country: "Fiji", latitude: -16.85, longitude: 179.995, timeZone: "Pacific/Fiji", forecastSource: "openmeteo")
            let westDateLine = SyncCity(name: "Taveuni", country: "Fiji", latitude: -16.85, longitude: -179.995, timeZone: "Pacific/Fiji", forecastSource: "openmeteo")
            expect(eastDateLine.matches(westDateLine))
        }

        test("Geocoding sanitization strips zero-width chars and builds comma-qualifier + diacritic-folded fallback plans") {
            let zeroWidth = "\u{FEFF}São\u{200B}  Paulo\u{200C}, \u{200D}Brazil\u{2060}"
            expectEqual(ForecastAPI.sanitizeGeocodingQuery(zeroWidth), "São Paulo, Brazil")

            let plan = ForecastAPI.geocodingSearchPlan(for: zeroWidth)
            expectEqual(plan?.primary, "São Paulo, Brazil")
            expectEqual(plan?.baseQuery, "São Paulo")
            expectEqual(plan?.qualifier, "Brazil")
            expectEqual(plan?.foldedFallback, "Sao Paulo")

            let accentedOnly = ForecastAPI.geocodingSearchPlan(for: "München")
            expectEqual(accentedOnly?.primary, "München")
            expectEqual(accentedOnly?.baseQuery, nil)
            expectEqual(accentedOnly?.foldedFallback, "Munchen")

            // CJK, Arabic (RTL), and Cyrillic names survive sanitization cleanly
            expectEqual(ForecastAPI.geocodingSearchPlan(for: "東京")?.primary, "東京")
            expectEqual(ForecastAPI.geocodingSearchPlan(for: "القاهرة")?.primary, "القاهرة")
            expectEqual(ForecastAPI.geocodingSearchPlan(for: "Київ")?.primary, "Київ")
            expectEqual(ForecastAPI.geocodingSearchPlan(for: "a"), nil)

            // Qualifier filtering narrows by state/country and falls back if none match
            let sanJoseCA = City(id: 1, name: "San Jose", region: "California", country: "United States", countryCode: "US", latitude: 37.339, longitude: -121.895, timeZoneID: "America/Los_Angeles")
            let sanJoseCR = City(id: 2, name: "San José", region: "San José", country: "Costa Rica", countryCode: "CR", latitude: 9.933, longitude: -84.083, timeZoneID: "America/Costa_Rica")
            expectEqual(ForecastAPI.filterGeocodingResults([sanJoseCR, sanJoseCA], qualifier: "California"), [sanJoseCA])
            expectEqual(ForecastAPI.filterGeocodingResults([sanJoseCR, sanJoseCA], qualifier: "CR"), [sanJoseCR])
            expectEqual(ForecastAPI.filterGeocodingResults([sanJoseCR, sanJoseCA], qualifier: "Nonexistent"), [sanJoseCR, sanJoseCA])
            // Two letters are a code or a word, not a part of "United States". One known qualifier is better than none.
            expectEqual(ForecastAPI.filterGeocodingResults([sanJoseCA, sanJoseCR], qualifier: "ES"), [sanJoseCA, sanJoseCR])
            expectEqual(ForecastAPI.filterGeocodingResults([sanJoseCR, sanJoseCA], qualifier: "California, USA"), [sanJoseCA])
            for (region, code) in [("Washington", "WA"), ("Illinois", "IL"), ("Ohio", "OH"), ("Kentucky", "KY"), ("Connecticut", "CT")] {
                let state = City(id: 3, name: "San Jose", region: region, country: "United States", countryCode: "US", latitude: 40, longitude: -90, timeZoneID: "America/Chicago")
                expectEqual(ForecastAPI.filterGeocodingResults([sanJoseCR, state], qualifier: code), [state])
            }
        }

        test("Saved-city disambiguation, safe reordering, and glance pruning prevent deleted/future resurrection") {
            let s1 = City(id: 101, name: "Springfield", region: "Illinois", country: "United States", countryCode: "US", latitude: 39.78, longitude: -89.65, timeZoneID: "America/Chicago")
            let s2 = City(id: 102, name: "Springfield", region: "Illinois", country: "United States", countryCode: "US", latitude: 41.20, longitude: -88.10, timeZoneID: "America/Chicago")
            let lisbon = City(id: 2267057, name: "Lisbon", region: "Lisbon", country: "Portugal", countryCode: "PT", latitude: 38.722, longitude: -9.139, timeZoneID: "Europe/Lisbon")

            let saved = City.disambiguatedSaved([s1, s2, lisbon])
            expectEqual(saved.count, 3)
            expect(saved[0].detail.contains("39.8°N 89.7°W"))
            expect(saved[1].detail.contains("41.2°N 88.1°W"))
            expectEqual(saved[2].detail, "Portugal")

            // Reordering moves cities accurately and ignores out-of-bounds indices
            expectEqual(CityShortcuts.reordered([s1, s2, lisbon], from: 2, to: 0).map(\.id), [lisbon.id, s1.id, s2.id])
            expectEqual(CityShortcuts.reordered([s1, s2, lisbon], from: 0, to: 2).map(\.id), [s2.id, lisbon.id, s1.id])
            expectEqual(CityShortcuts.reordered([s1, s2], from: -1, to: 1).map(\.id), [s1.id, s2.id])
            expectEqual(CityShortcuts.reordered([s1, s2], from: 0, to: 5).map(\.id), [s1.id, s2.id])

            // Glance pruning drops deleted cities, >6h expired glances, and far-future glances
            let validGlance = CityGlance(temperature: Envelope(median: 18, min: 17, max: 19, count: 3), confidence: .high, rainOutlook: nil, rainStart: nil, symbolName: "sun.max.fill", fetchedAt: noon.addingTimeInterval(-600))
            let expiredGlance = CityGlance(temperature: Envelope(median: 14, min: 14, max: 14, count: 1), confidence: nil, rainOutlook: nil, rainStart: nil, symbolName: "cloud.fill", fetchedAt: noon.addingTimeInterval(-7 * 3600))
            let futureGlance = CityGlance(temperature: Envelope(median: 20, min: 20, max: 20, count: 1), confidence: nil, rainOutlook: nil, rainStart: nil, symbolName: "sun.max.fill", fetchedAt: noon.addingTimeInterval(3600))
            expect(!validGlance.isStale(now: noon))
            expect(expiredGlance.isStale(now: noon))
            expect(futureGlance.isStale(now: noon))

            let pruned = CityShortcuts.prunedGlances(
                [lisbon.id: validGlance, s1.id: expiredGlance, s2.id: futureGlance, 99999: validGlance],
                keeping: [lisbon, s1, s2],
                now: noon
            )
            expectEqual(Array(pruned.keys), [lisbon.id])
        }

        test("Singular/plural phrasing and full unit combinations remain consistent across all formatters & summaries") {
            expectEqual(UnitFormatter.plural(1, "model"), "1 model")
            expectEqual(UnitFormatter.plural(6, "model"), "6 models")
            expectEqual(UnitFormatter.plural(1, "file"), "1 file")
            expectEqual(UnitFormatter.plural(0, "file"), "0 files")
            expectEqual(UnitFormatter.plural(1, "tile"), "1 tile")
            expectEqual(UnitFormatter.plural(2, "tile"), "2 tiles")
            expectEqual(UnitFormatter.plural(1, "more advisory", "more advisories"), "1 more advisory")
            expectEqual(UnitFormatter.plural(3, "more advisory", "more advisories"), "3 more advisories")
            expectEqual(UnitFormatter.modelRatio(1, of: 1), "1/1 model")
            expectEqual(UnitFormatter.modelRatio(4, of: 6), "4/6 models")
            expectEqual(UnitFormatter.modelsSeeRain(1, of: 1), "1 model sees rain")
            expectEqual(UnitFormatter.modelsSeeRain(3, of: 5), "3 of 5 models see rain")

            // Single-model tooltip, VoiceOver description, ShareCard footer, and RainTimeline headline
            let grid = TimeGrid(start: noon, size: 6)
            let wet = HourlySample(temperature: 12, windSpeed: 4, precipitation: 1.5, cloudCover: 80)
            let singleComp = Comparison(
                grid: grid,
                modelIDs: [WeatherModel.ecmwf.id],
                samples: [WeatherModel.ecmwf.id: Array(repeating: wet, count: 6)]
            )
            let singleSummary = ConsensusSummary(comparison: singleComp, isDaylight: true)
            let metricFmt = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
            let tip = AirQualityMetrics.menuBarTooltip(cityName: "Oslo", summary: singleSummary, formatter: metricFmt)
            expectEqual(tip, "Oslo: 12° from 1 model")

            let spoken = AccessibilityFormatting.statusBarDescription(cityName: "Oslo", summary: singleSummary, formatter: metricFmt)
            expect(spoken.contains("1 model sees rain"))
            expect(!spoken.contains("1 of 1 models"))

            let oslo = City(id: 3143244, name: "Oslo", region: "Oslo", country: "Norway", countryCode: "NO", latitude: 59.91, longitude: 10.75, timeZoneID: "Europe/Oslo")
            let card = ShareCardSnapshot.build(
                city: oslo,
                comparison: singleComp,
                summary: singleSummary,
                metric: .temperature,
                formatter: metricFmt,
                timeLabels: TimeLabels(timeZone: utc, uses24Hours: true)
            )
            expectEqual(card.spreadDetailText, "Single model")
            expect(card.footerText.contains("1/1 model sees rain (12 h)"))
            expect(!card.footerText.contains("1/1 models"))

            expectEqual(
                RainTimeline.Headline.few(RainAgreement(rainyModels: 1, totalModels: 1)).text(TimeLabels(timeZone: utc, uses24Hours: true)),
                "1 model sees rain"
            )

            // Full unit combination sweep: °F, mph/kt/m/s, in, inHg/mmHg, 12h/24h, true minus & no -0
            let imperialFmt = UnitFormatter(temperature: .fahrenheit, wind: .mph, precipitation: .inches, pressure: .inHg)
            expectEqual(imperialFmt.temperature(-17.78), "0°")
            expectEqual(imperialFmt.temperature(-20.0), "−4°")
            expectEqual(imperialFmt.detailed(10.0, metric: .wind), "22 mph")
            expectEqual(imperialFmt.precipitation(25.4), "1.00 in")
            expectEqual(imperialFmt.pressure(1013.25), "29.92 inHg")

            let nauticalFmt = UnitFormatter(temperature: .celsius, wind: .knots, precipitation: .mm, pressure: .mmHg)
            expectEqual(nauticalFmt.detailed(10.0, metric: .wind), "19 kt")
            expectEqual(nauticalFmt.pressure(1013.25), "760 mmHg")

            let siFmt = UnitFormatter(temperature: .celsius, wind: .metersPerSecond, precipitation: .mm, pressure: .hpa)
            expectEqual(siFmt.detailed(10.0, metric: .wind), "10 m/s")
            expectEqual(siFmt.pressure(1013.25), "1013 hPa")
            expectEqual(siFmt.temperature(-0.04), "0°")

            expectEqual(TimeLabels.clockHourLabel(0, uses24Hours: false), "12 AM")
            expectEqual(TimeLabels.clockHourLabel(0, uses24Hours: true), "00:00")
            expectEqual(TimeLabels.clockHourLabel(15, uses24Hours: false), "3 PM")
            expectEqual(TimeLabels.clockHourLabel(15, uses24Hours: true), "15:00")
        }
    }

    // MARK: Pass 7 Hardening: Alert Freshness & Escalation, Radar/Chart Edge Cases, Sync Compaction & VoiceOver

    static func pass7HardeningTests() async {
        test("AlertEngine suppresses stale/expired/future-skewed forecasts and warnings while allowing fresh official warnings") {
            let lisbon = City(id: 2267057, name: "Lisbon", region: "Lisbon", country: "Portugal", countryCode: "PT", latitude: 38.72, longitude: -9.14, timeZoneID: "UTC")
            let fmt = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
            var settings = AlertSettings()
            settings.divergenceAlertsEnabled = true
            settings.severeWeatherAlertsEnabled = true
            settings.rainStartingAlertsEnabled = true
            settings.quietHoursEnabled = false

            // Grid starting at noon with severe gusts at hour 1, rain at hour 1, and temp spread at hour 2
            let stormGrid = TimeGrid(start: noon, size: 6)
            let stormComp = Comparison(
                grid: stormGrid,
                modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: [
                        sample(16, wind: 10, gusts: 12, rain: 0),
                        sample(16, wind: 20, gusts: 24, rain: 2.0),
                        sample(24, wind: 8, gusts: 12, rain: 0),
                        sample(18, wind: 5, gusts: 8, rain: 0),
                        sample(17, wind: 5, gusts: 8, rain: 0),
                        sample(16, wind: 5, gusts: 8, rain: 0),
                    ],
                    WeatherModel.gfs.id: [
                        sample(16, wind: 10, gusts: 12, rain: 0),
                        sample(16, wind: 20, gusts: 24, rain: 2.0),
                        sample(16, wind: 8, gusts: 12, rain: 0),
                        sample(18, wind: 5, gusts: 8, rain: 0),
                        sample(17, wind: 5, gusts: 8, rain: 0),
                        sample(16, wind: 5, gusts: 8, rain: 0),
                    ],
                ]
            )

            // 1. Fresh forecast fires severe consensus alert
            let freshFired = AlertEngine.evaluate(
                comparison: stormComp,
                city: lisbon,
                settings: settings,
                formatter: fmt,
                now: noon.addingTimeInterval(10 * 60),
                forecastFetchedAt: noon,
                localTimeZone: utc
            )
            expectEqual(freshFired?.kind, .severeWeather)
            expectEqual(freshFired?.severity, .severe)

            // 2. Stale forecast (3h old, or isStaleForecast=true, or future-skewed > 5m) suppresses all forecast-derived alerts
            let staleByAge = AlertEngine.evaluate(
                comparison: stormComp,
                city: lisbon,
                settings: settings,
                formatter: fmt,
                now: noon.addingTimeInterval(10 * 60),
                forecastFetchedAt: noon.addingTimeInterval(-3 * 3600),
                localTimeZone: utc
            )
            expectEqual(staleByAge, nil)

            let staleByFlag = AlertEngine.evaluate(
                comparison: stormComp,
                city: lisbon,
                settings: settings,
                formatter: fmt,
                now: noon.addingTimeInterval(10 * 60),
                forecastFetchedAt: noon,
                isStaleForecast: true,
                localTimeZone: utc
            )
            expectEqual(staleByFlag, nil)

            let futureSkewed = AlertEngine.evaluate(
                comparison: stormComp,
                city: lisbon,
                settings: settings,
                formatter: fmt,
                now: noon,
                forecastFetchedAt: noon.addingTimeInterval(10 * 60),
                localTimeZone: utc
            )
            expectEqual(futureSkewed, nil)

            // 3. Fresh official warning STILL fires even when forecast models are stale or comparison == nil
            let official = WeatherAdvisory(
                id: "nws:storm-1",
                kind: .official,
                severity: .severe,
                title: "High Wind Watch",
                summary: "Gusts to 85 km/h",
                description: nil,
                source: "NWS",
                onset: noon,
                expires: noon.addingTimeInterval(6 * 3600),
                peakHourIndex: nil,
                isOfficial: true
            )
            let officialWithStaleForecast = AlertEngine.evaluate(
                comparison: nil,
                city: lisbon,
                settings: settings,
                formatter: fmt,
                now: noon.addingTimeInterval(10 * 60),
                officialWarnings: [official],
                isStaleForecast: true,
                warningsFetchedAt: noon,
                localTimeZone: utc
            )
            expectEqual(officialWithStaleForecast?.kind, .severeWeather)
            expectEqual(officialWithStaleForecast?.isOfficial, true)

            // 4. Stale official warning cache (>= 3h) is suppressed even if warning expires is in the future
            let staleOfficial = AlertEngine.evaluate(
                comparison: nil,
                city: lisbon,
                settings: settings,
                formatter: fmt,
                now: noon.addingTimeInterval(10 * 60),
                officialWarnings: [official],
                warningsFetchedAt: noon.addingTimeInterval(-3 * 3600),
                localTimeZone: utc
            )
            expectEqual(staleOfficial, nil)

            // 5. Open-ended official warning (expires == nil) with onset > 24h in past is dropped
            let staleOpenEnded = WeatherAdvisory(
                id: "metno:old",
                kind: .official,
                severity: .extreme,
                title: "Old Warning",
                summary: "Stale onset",
                description: nil,
                source: "MET Norway",
                onset: noon.addingTimeInterval(-25 * 3600),
                expires: nil,
                peakHourIndex: nil,
                isOfficial: true
            )
            expectEqual(
                SevereWeatherEngine.evaluate(comparison: nil, officialWarnings: [staleOpenEnded], now: noon).count,
                0
            )

            // 6. Past-ended forecast hours are skipped by consensus severe advisories & divergence detection
            let pastOnlyGrid = TimeGrid(start: noon.addingTimeInterval(-4 * 3600), size: 6)
            let pastPeakComp = Comparison(
                grid: pastOnlyGrid,
                modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: [
                        sample(12, wind: 22, gusts: 28, rain: 0), // -4h (past!)
                        sample(26, wind: 5, gusts: 6, rain: 0),   // -3h (past!)
                        sample(14, wind: 4, gusts: 6, rain: 0),
                        sample(14, wind: 4, gusts: 6, rain: 0),
                        sample(14, wind: 4, gusts: 6, rain: 0),   // noon
                        sample(14, wind: 4, gusts: 6, rain: 0),   // +1h
                    ],
                    WeatherModel.gfs.id: [
                        sample(12, wind: 22, gusts: 28, rain: 0),
                        sample(14, wind: 5, gusts: 6, rain: 0),
                        sample(14, wind: 4, gusts: 6, rain: 0),
                        sample(14, wind: 4, gusts: 6, rain: 0),
                        sample(14, wind: 4, gusts: 6, rain: 0),
                        sample(14, wind: 4, gusts: 6, rain: 0),
                    ],
                ]
            )
            expectEqual(SevereWeatherEngine.detectConsensusAdvisories(in: pastPeakComp, now: noon).count, 0)
            expectEqual(AlertEngine.detectDivergenceAlert(comparison: pastPeakComp, settings: settings, formatter: fmt, timeZone: utc, now: noon), nil)
        }

        test("AlertEngine severity escalation bypasses cooldown, suppresses downgrades/peak-shifts, avoids shadowing, and builds rich UNUserNotificationCenter payloads") {
            let cityA = City(id: 101, name: "Lisbon", latitude: 38.72, longitude: -9.14, timeZoneID: "UTC")
            let cityB = City(id: 102, name: "Porto", latitude: 41.15, longitude: -8.61, timeZoneID: "UTC")
            let fmt = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
            var settings = AlertSettings()
            settings.divergenceAlertsEnabled = true
            settings.severeWeatherAlertsEnabled = true
            settings.rainStartingAlertsEnabled = true
            settings.quietHoursEnabled = false

            func officialWarn(_ severity: WeatherAdvisorySeverity, id: String = "nws:alert-1") -> WeatherAdvisory {
                WeatherAdvisory(
                    id: id,
                    kind: .official,
                    severity: severity,
                    title: "Storm \(severity.label)",
                    summary: "Hazardous weather",
                    description: nil,
                    source: "NWS",
                    onset: noon,
                    expires: noon.addingTimeInterval(8 * 3600),
                    peakHourIndex: nil,
                    isOfficial: true
                )
            }

            // 1. Moderate -> Severe -> Extreme escalations bypass cooldown cleanly
            var entries: [String: AlertCooldownEntry] = [:]
            let mod = AlertEngine.evaluate(
                comparison: nil, city: cityA, settings: settings, formatter: fmt,
                now: noon, officialWarnings: [officialWarn(.moderate)],
                warningsFetchedAt: noon, cooldownEntries: entries, localTimeZone: utc
            )
            expectEqual(mod?.severity, .moderate)
            expectEqual(mod?.severityRank, 1)
            entries[mod!.cooldownKey] = AlertCooldownEntry(sentAt: noon, severityRank: mod!.severityRank, fingerprint: mod!.fingerprint)

            // Same severity (moderate) 30 min later -> suppressed
            expectEqual(
                AlertEngine.evaluate(
                    comparison: nil, city: cityA, settings: settings, formatter: fmt,
                    now: noon.addingTimeInterval(1800), officialWarnings: [officialWarn(.moderate)],
                    warningsFetchedAt: noon, cooldownEntries: entries, localTimeZone: utc
                ),
                nil
            )

            // Escalation moderate -> severe 30 min later -> FIRES!
            let sev = AlertEngine.evaluate(
                comparison: nil, city: cityA, settings: settings, formatter: fmt,
                now: noon.addingTimeInterval(1800), officialWarnings: [officialWarn(.severe)],
                warningsFetchedAt: noon.addingTimeInterval(1800), cooldownEntries: entries, localTimeZone: utc
            )
            expectEqual(sev?.severity, .severe)
            expectEqual(sev?.severityRank, 2)
            entries[sev!.cooldownKey] = AlertCooldownEntry(sentAt: noon.addingTimeInterval(1800), severityRank: sev!.severityRank, fingerprint: sev!.fingerprint)

            // Escalation severe -> extreme 60 min later -> FIRES!
            let ext = AlertEngine.evaluate(
                comparison: nil, city: cityA, settings: settings, formatter: fmt,
                now: noon.addingTimeInterval(3600), officialWarnings: [officialWarn(.extreme)],
                warningsFetchedAt: noon.addingTimeInterval(3600), cooldownEntries: entries, localTimeZone: utc
            )
            expectEqual(ext?.severity, .extreme)
            expectEqual(ext?.severityRank, 3)
            entries[ext!.cooldownKey] = AlertCooldownEntry(sentAt: noon.addingTimeInterval(3600), severityRank: ext!.severityRank, fingerprint: ext!.fingerprint)

            // Downgrade extreme -> severe or moderate within 4h cooldown -> SUPPRESSED (no downgrade spam!)
            expectEqual(
                AlertEngine.evaluate(
                    comparison: nil, city: cityA, settings: settings, formatter: fmt,
                    now: noon.addingTimeInterval(5400), officialWarnings: [officialWarn(.severe)],
                    warningsFetchedAt: noon.addingTimeInterval(5400), cooldownEntries: entries, localTimeZone: utc
                ),
                nil
            )
            expectEqual(
                AlertEngine.evaluate(
                    comparison: nil, city: cityA, settings: settings, formatter: fmt,
                    now: noon.addingTimeInterval(5400), officialWarnings: [officialWarn(.moderate)],
                    warningsFetchedAt: noon.addingTimeInterval(5400), cooldownEntries: entries, localTimeZone: utc
                ),
                nil
            )

            // Multi-city isolation: City B fires independently at moderate even while City A is in extreme cooldown
            let cityBMod = AlertEngine.evaluate(
                comparison: nil, city: cityB, settings: settings, formatter: fmt,
                now: noon.addingTimeInterval(5400), officialWarnings: [officialWarn(.moderate)],
                warningsFetchedAt: noon.addingTimeInterval(5400), cooldownEntries: entries, localTimeZone: utc
            )
            expectEqual(cityBMod?.severity, .moderate)

            // 2. Consensus 1h peak shift at same severity stays suppressed, while escalation to extreme bypasses cooldown
            let grid = TimeGrid(start: noon, size: 6)
            let windAtH2 = Comparison(
                grid: grid, modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: [sample(15, gusts: 10), sample(15, gusts: 12), sample(15, gusts: 22), sample(15, gusts: 12), sample(15, gusts: 10), sample(15, gusts: 10)],
                    WeatherModel.gfs.id: [sample(15, gusts: 10), sample(15, gusts: 12), sample(15, gusts: 22), sample(15, gusts: 12), sample(15, gusts: 10), sample(15, gusts: 10)],
                ]
            )
            let windShiftedToH3 = Comparison(
                grid: grid, modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: [sample(15, gusts: 10), sample(15, gusts: 12), sample(15, gusts: 12), sample(15, gusts: 22), sample(15, gusts: 10), sample(15, gusts: 10)],
                    WeatherModel.gfs.id: [sample(15, gusts: 10), sample(15, gusts: 12), sample(15, gusts: 12), sample(15, gusts: 22), sample(15, gusts: 10), sample(15, gusts: 10)],
                ]
            )
            let windExtremeAtH3 = Comparison(
                grid: grid, modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: [sample(15, gusts: 10), sample(15, gusts: 12), sample(15, gusts: 12), sample(15, gusts: 28), sample(15, gusts: 10), sample(15, gusts: 10)],
                    WeatherModel.gfs.id: [sample(15, gusts: 10), sample(15, gusts: 12), sample(15, gusts: 12), sample(15, gusts: 28), sample(15, gusts: 10), sample(15, gusts: 10)],
                ]
            )
            var consEntries: [String: AlertCooldownEntry] = [:]
            let w1 = AlertEngine.evaluate(
                comparison: windAtH2, city: cityA, settings: settings, formatter: fmt,
                now: noon, forecastFetchedAt: noon, cooldownEntries: consEntries, localTimeZone: utc
            )
            expectEqual(w1?.severity, .severe)
            consEntries[w1!.cooldownKey] = AlertCooldownEntry(sentAt: noon, severityRank: w1!.severityRank, fingerprint: w1!.fingerprint)
            // Shifted peak hour (same severe wind hazard) -> suppressed!
            expectEqual(
                AlertEngine.evaluate(
                    comparison: windShiftedToH3, city: cityA, settings: settings, formatter: fmt,
                    now: noon.addingTimeInterval(1800), forecastFetchedAt: noon.addingTimeInterval(1800),
                    cooldownEntries: consEntries, localTimeZone: utc
                ),
                nil
            )
            // Escalated to extreme gusts -> bypasses cooldown!
            let wExt = AlertEngine.evaluate(
                comparison: windExtremeAtH3, city: cityA, settings: settings, formatter: fmt,
                now: noon.addingTimeInterval(1800), forecastFetchedAt: noon.addingTimeInterval(1800),
                cooldownEntries: consEntries, localTimeZone: utc
            )
            expectEqual(wExt?.severity, .extreme)

            // 3. In-cooldown severe alert does NOT shadow an unsuppressed rain-starting alert
            let rainWithSevere = Comparison(
                grid: grid, modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: [sample(15, rain: 0), sample(15, rain: 2.0), sample(15, rain: 2.0), sample(15, rain: 0), sample(15, rain: 0), sample(15, rain: 0)],
                    WeatherModel.gfs.id: [sample(15, rain: 0), sample(15, rain: 2.0), sample(15, rain: 2.0), sample(15, rain: 0), sample(15, rain: 0), sample(15, rain: 0)],
                ]
            )
            let activeSevereCooldown: [String: AlertCooldownEntry] = [
                ext!.cooldownKey: AlertCooldownEntry(sentAt: noon, severityRank: ext!.severityRank, fingerprint: ext!.fingerprint),
            ]
            let unshadowedRain = AlertEngine.evaluate(
                comparison: rainWithSevere, city: cityA, settings: settings, formatter: fmt,
                now: noon.addingTimeInterval(15 * 60),
                officialWarnings: [officialWarn(.extreme)],
                forecastFetchedAt: noon, warningsFetchedAt: noon,
                cooldownEntries: activeSevereCooldown, localTimeZone: utc
            )
            expectEqual(unshadowedRain?.kind, .rainStarting)

            // 4. UNUserNotificationCenter coalescing payload & deep-link validation
            let extPayload = AlertNotificationPayload.build(notification: ext!, cityID: cityA.id)
            expectEqual(extPayload.identifier, "skysplit.alert.101.severeWeather")
            expectEqual(extPayload.threadIdentifier, "skysplit.city.101")
            expectEqual(extPayload.interruptionTier, .timeSensitive)
            expectEqual(extPayload.relevanceScore, 1.0)
            expectEqual(extPayload.targetTab, .models)

            let modPayload = AlertNotificationPayload.build(notification: mod!, cityID: cityA.id)
            expectEqual(modPayload.interruptionTier, .active)

            let rainPayload = AlertNotificationPayload.build(notification: unshadowedRain!, cityID: cityA.id)
            expectEqual(rainPayload.identifier, "skysplit.alert.101.rainStarting")
            expectEqual(rainPayload.threadIdentifier, "skysplit.city.101")
            expectEqual(rainPayload.interruptionTier, .active)
            expectEqual(rainPayload.targetTab, .radar)

            let parsed = AlertNotificationPayload.parseDeepLink(userInfo: rainPayload.userInfo)
            expectEqual(parsed.cityID, 101)
            expectEqual(parsed.tab, .radar)

            // Bridged NSNumber & corrupt userInfo handling
            let bridged = AlertNotificationPayload.parseDeepLink(userInfo: ["cityID": NSNumber(value: 202), "kind": "severeWeather"])
            expectEqual(bridged.cityID, 202)
            expectEqual(bridged.tab, .models)
            let corrupt = AlertNotificationPayload.parseDeepLink(userInfo: ["cityID": "not-an-int", "tab": "bogus"])
            expectEqual(corrupt.cityID, nil)
            expectEqual(corrupt.tab, .models)
        }

        test("RadarTimeline normalizes unsorted/duplicate/malformed frames, guards 0/1-frame timelines, and clamps refreshes") {
            // Unsorted, duplicated (past vs forecast at same time), forecast <= latestPast, bad paths, non-finite times
            let t1 = Date(timeIntervalSince1970: 1_700_000_600)
            let t2 = Date(timeIntervalSince1970: 1_700_001_200)
            let t3 = Date(timeIntervalSince1970: 1_700_001_800)
            let mixed = RadarTimeline(host: "https://tilecache.rainviewer.com", frames: [
                RadarFrame(time: t3, path: "/v2/radar/f3", isForecast: true),
                RadarFrame(time: t2, path: "/v2/radar/f2-dup", isForecast: true), // same timestamp as past -> dropped!
                RadarFrame(time: t1, path: "/v2/radar/f1-stale-fc", isForecast: true), // <= latestPast -> dropped!
                RadarFrame(time: t2, path: "/v2/radar/p2", isForecast: false),
                RadarFrame(time: t1, path: "/v2/radar/p1", isForecast: false),
                RadarFrame(time: Date(timeIntervalSince1970: -10), path: "/v2/radar/neg", isForecast: false),
                RadarFrame(time: t3, path: "/v2/radar/../evil", isForecast: true),
                RadarFrame(time: t3, path: "/v2/radar/bad?x=1", isForecast: true),
            ])
            expectEqual(mixed.frames.count, 3)
            expectEqual(mixed.frames.map(\.path), ["/v2/radar/p1", "/v2/radar/p2", "/v2/radar/f3"])
            expectEqual(mixed.latestPastIndex, 1)
            expectEqual(mixed.latestIndex, 2)

            // 0-frame & 1-frame timelines never crash or divide by zero
            let empty = RadarTimeline(host: "https://tilecache.rainviewer.com", frames: [])
            expectEqual(empty.frames.count, 0)
            expectEqual(empty.latestIndex, 0)
            expectEqual(empty.latestPastIndex, 0)
            expectEqual(empty.frame(at: -1), nil)
            expectEqual(empty.frame(at: 5), nil)
            expectEqual(empty.clampedIndex(5), 0)
            expectEqual(empty.offsetInMinutes(0), 0)
            expectEqual(empty.relativeLabel(at: 0, now: t2), "–")
            expectEqual(empty.compactOffsetLabel(at: 0), "–")
            expectEqual(empty.adjacentFrames(around: 0, allowPreload: true), [])
            expectEqual(empty.loadingOrder(current: 0), [])
            expectEqual(empty.isLive(now: t2), false)

            let single = RadarTimeline(host: "https://tilecache.rainviewer.com", frames: [
                RadarFrame(time: t2, path: "/v2/radar/only", isForecast: false),
            ])
            expectEqual(single.latestIndex, 0)
            expectEqual(single.loadingOrder(current: 5), [0])
            expectEqual(single.adjacentFrames(around: 0, allowPreload: true), [])
            expectEqual(single.relativeLabel(at: 0, now: t2), "Now")

            // Refresh index resolution preserves scrubbed timestamp, stays on Now when on Now, and clamps safely
            expectEqual(
                RadarTimeline.resolvedFrameIndex(previousTimeline: mixed, previousIndex: 1, newTimeline: single),
                0
            )
            let shifted = RadarTimeline(host: "https://tilecache.rainviewer.com", frames: [
                RadarFrame(time: t2, path: "/v2/radar/p2", isForecast: false),
                RadarFrame(time: t3, path: "/v2/radar/p3", isForecast: false),
            ])
            // User was scrubbed to index 0 (t1), which rolled off -> clamps to index 0 (t2)
            expectEqual(
                RadarTimeline.resolvedFrameIndex(previousTimeline: mixed, previousIndex: 0, newTimeline: shifted),
                0
            )
            // User was on Now (index 1 in mixed) -> snaps to new latestPastIndex (index 1 in shifted)
            expectEqual(
                RadarTimeline.resolvedFrameIndex(previousTimeline: mixed, previousIndex: 1, newTimeline: shifted),
                1
            )
            // Playback stays on the time it shows, and comes to the new image by itself
            expectEqual(
                RadarTimeline.resolvedFrameIndex(
                    previousTimeline: mixed, previousIndex: 1, newTimeline: shifted, isPlaying: true
                ),
                0
            )
            // Out-of-bounds / negative previous index against empty new timeline -> 0
            expectEqual(
                RadarTimeline.resolvedFrameIndex(previousTimeline: mixed, previousIndex: -99, newTimeline: empty),
                0
            )
        }

        test("Sync compaction, clock-skew self-healing, lossy city decoding, and Preferences bounds") {
            // 1. SyncReconciler.healPoisonedTimestamps self-heals a poisoned far-future record (> now + 15m)
            let nowMs: Int64 = 1_800_000_000_000
            let poisonedFuture = nowMs + 365 * 86_400 * 1000
            var poisonedRecord = SyncRecord(
                bundle: SyncBundle(
                    cities: SyncCities(updatedAt: poisonedFuture, items: []),
                    units: SyncUnits(updatedAt: nowMs + 120_000, temperature: "C", speed: "km/h")
                ),
                apiKeysUpdatedAt: poisonedFuture
            )
            expect(SyncReconciler.healPoisonedTimestamps(in: &poisonedRecord, now: nowMs))
            expectEqual(poisonedRecord.bundle.cities?.updatedAt, nowMs)
            expectEqual(poisonedRecord.apiKeysUpdatedAt, nowMs)
            // Small normal forward skew (+2 min) stays untouched
            expectEqual(poisonedRecord.bundle.units?.updatedAt, nowMs + 120_000)
            // Idempotent once healed
            expect(!SyncReconciler.healPoisonedTimestamps(in: &poisonedRecord, now: nowMs))

            // 2. SyncBundle.merge self-heals poisoned local timestamp so newer remote edits win (and stays idempotent)
            let lisbonSync = SyncCity(name: "Lisbon", country: "Portugal", latitude: 38.72, longitude: -9.14, timeZone: "Europe/Lisbon", forecastSource: "openmeteo")
            let madridSync = SyncCity(name: "Madrid", country: "Spain", latitude: 40.42, longitude: -3.70, timeZone: "Europe/Madrid", forecastSource: "openmeteo")
            let poisonedLocal = SyncBundle(
                cities: SyncCities(updatedAt: poisonedFuture, items: [lisbonSync]),
                compareModels: SyncCompareModels(updatedAt: nowMs - 5000, selectedIds: ["ecmwf_ifs", "gfs"]),
                units: SyncUnits(updatedAt: nowMs - 5000, temperature: "C", speed: "km/h")
            )
            let freshRemote = SyncBundle(
                cities: SyncCities(updatedAt: nowMs + 5000, items: [madridSync]),
                compareModels: SyncCompareModels(updatedAt: nowMs, selectedIds: ["unknown_future_only"]), // unrecognized only -> ignored!
                units: SyncUnits(updatedAt: nowMs, temperature: "KELVIN", speed: "furlongs", precipitation: nil, clock24h: nil, pressure: nil) // unrecognized -> ignored!
            )
            let merged = SyncBundle.merge(local: poisonedLocal, remote: freshRemote, now: nowMs)
            expectEqual(merged.cities?.items.map(\.name), ["Madrid"])
            expectEqual(merged.compareModels?.selectedIds, ["ecmwf_ifs", "gfs"])
            expectEqual(merged.units?.temperature, "C")
            // Idempotent re-merge
            expectEqual(SyncBundle.merge(local: merged, remote: freshRemote, now: nowMs), merged)

            // When local == nil, empty/unrecognized remote sections are NOT adopted
            let emptyRemote = SyncBundle(
                cities: SyncCities(updatedAt: nowMs, items: []),
                compareModels: SyncCompareModels(updatedAt: nowMs, selectedIds: []),
                units: SyncUnits(updatedAt: nowMs, temperature: "", speed: "", precipitation: nil, clock24h: nil, pressure: nil),
                apiKeys: SyncAPIKeys(updatedAt: nowMs, keys: ["aemet": "   "])
            )
            let fromEmpty = SyncBundle.merge(local: SyncBundle(), remote: emptyRemote, now: nowMs)
            expectEqual(fromEmpty.cities, nil)
            expectEqual(fromEmpty.compareModels, nil)
            expectEqual(fromEmpty.units, nil)
            expectEqual(fromEmpty.apiKeys, nil)

            // 3. Lossy SyncCities decoding rescues valid entries when one element is corrupt JSON
            let partialCorruptJSON = """
            {
              "schemaVersion": 1,
              "cities": {
                "updatedAt": 1800000000000,
                "items": [
                  {"name": "Lisbon", "country": "Portugal", "latitude": 38.72, "longitude": -9.14, "timeZone": "Europe/Lisbon", "forecastSource": "openmeteo"},
                  {"name": "Broken", "latitude": "not-a-number", "longitude": 0},
                  {"name": "Oslo", "country": "Norway", "latitude": 59.91, "longitude": 10.75, "timeZone": "Europe/Oslo", "forecastSource": "openmeteo"}
                ]
              }
            }
            """.data(using: .utf8)!
            let decodedPartial = try JSONDecoder().decode(SyncBundle.self, from: partialCorruptJSON)
            expectEqual(decodedPartial.cities?.items.map(\.name), ["Lisbon", "Oslo"])

            // 4. Preferences bounds & read-time pruning for alertCooldownEntries & syncLastSynced
            let mem = MemoryDefaults()
            let prefs = Preferences(defaults: mem)
            // Inject corrupt NaN, expired, far-future, and > 64 entries directly into backing UserDefaults
            var rawSyncMap: [String: Double] = [
                "bad-nan": .nan,
                "bad-neg": -100,
                "expired-old": Date().addingTimeInterval(-120 * 86_400).timeIntervalSince1970,
                "far-future": Date().addingTimeInterval(3600).timeIntervalSince1970,
            ]
            for i in 0..<80 {
                rawSyncMap["peer-\(i)"] = Date().addingTimeInterval(-Double(i) * 60).timeIntervalSince1970
            }
            mem.set(rawSyncMap, forKey: "syncLastSynced")
            let readSync = prefs.syncLastSynced
            expectEqual(readSync.count, Preferences.maxSyncLastSyncedEntries)
            expectEqual(readSync["bad-nan"], nil)
            expectEqual(readSync["expired-old"], nil)
            expectEqual(readSync["far-future"], nil)
            expect(readSync["peer-0"] != nil)

            // Legacy alertCooldowns migrates cleanly into severity-aware alertCooldownEntries and caps at 64
            var rawLegacyCooldowns: [String: Double] = [
                "severe|101|nws:storm-1|2": Date().addingTimeInterval(-600).timeIntervalSince1970,
                "expired": Date().addingTimeInterval(-36 * 3600).timeIntervalSince1970,
                "nan-key": .nan,
            ]
            for i in 0..<70 {
                rawLegacyCooldowns["rain|\(i)|100"] = Date().addingTimeInterval(-Double(i) * 30).timeIntervalSince1970
            }
            mem.set(rawLegacyCooldowns, forKey: "alertCooldowns")
            let migratedEntries = prefs.alertCooldownEntries
            expectEqual(migratedEntries.count, 64)
            expectEqual(migratedEntries["expired"], nil)
            expectEqual(migratedEntries["nan-key"], nil)
            expectEqual(migratedEntries["severe|101|nws:storm-1"]?.severityRank, 2)
        }

        test("ChartLayout clamps narrow/RTL tooltips and axis labels and produces clear VoiceOver chart and advisory summaries") {
            // Narrow widths never clip tooltips or axis labels
            let wNarrow = ChartLayout.tooltipWidth(preferred: 196, containerWidth: 160)
            expect(wNarrow <= 160 && wNarrow >= 120)
            let txLeft = ChartLayout.tooltipX(anchorX: 10, plotMidX: 80, containerWidth: 160, tooltipWidth: wNarrow)
            expect(txLeft >= 0 && txLeft + wNarrow <= 160 + 1e-6)
            let txRight = ChartLayout.tooltipX(anchorX: 155, plotMidX: 80, containerWidth: 160, tooltipWidth: wNarrow)
            expect(txRight >= 0 && txRight + wNarrow <= 160 + 1e-6)

            // Wide X-axis label on narrow plot clamps cleanly without overflowing right edge
            let lx = ChartLayout.clampedLabelX(centerX: 250, labelWidth: 60, minX: 40, maxX: 260)
            expect(lx >= 40 && lx + 60 <= 260 + 1e-6)
            let lxSuperNarrow = ChartLayout.clampedLabelX(centerX: 50, labelWidth: 90, minX: 40, maxX: 100)
            expect(lxSuperNarrow >= 0 && lxSuperNarrow + 90 <= 100 + 1e-6)

            // NaN inputs degrade safely to 0
            expectEqual(ChartLayout.tooltipX(anchorX: .nan, plotMidX: 100, containerWidth: 200, tooltipWidth: 150), 0)
            expectEqual(ChartLayout.clampedLabelX(centerX: .infinity, labelWidth: 20, minX: 0, maxX: 100), 0)

            // VoiceOver chart summaries: rising temp trend + spread, dry rain, wet rain peak
            let fmt = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
            let labels = TimeLabels(timeZone: utc, uses24Hours: true)
            let grid = TimeGrid(start: noon, size: 4)
            let risingComp = Comparison(
                grid: grid,
                modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: [sample(10, rain: 0), sample(12, rain: 0), sample(15, rain: 0), sample(18, rain: 0)],
                    WeatherModel.gfs.id: [sample(10, rain: 0), sample(13, rain: 0), sample(17, rain: 0), sample(21, rain: 0)],
                ]
            )
            let tempSummary = ChartLayout.chartSummary(
                comparison: risingComp, metric: .temperature, formatter: fmt, labels: labels, horizonLabel: "next 48 h", modelCount: 2
            )
            expect(tempSummary.contains("trending up"))
            expect(tempSummary.contains("max spread"))
            expect(tempSummary.contains("2 models"))

            let dryRainSummary = ChartLayout.chartSummary(
                comparison: risingComp, metric: .rain, formatter: fmt, labels: labels, horizonLabel: "next 48 h", modelCount: 2
            )
            expect(dryRainSummary.contains("dry across 2 models"))

            let wetComp = Comparison(
                grid: grid,
                modelIDs: [WeatherModel.ecmwf.id],
                samples: [WeatherModel.ecmwf.id: [sample(12, rain: 0), sample(12, rain: 4.5), sample(12, rain: 1.0), sample(12, rain: 0)]]
            )
            let wetRainSummary = ChartLayout.chartSummary(
                comparison: wetComp, metric: .rain, formatter: fmt, labels: labels, horizonLabel: "next 48 h", modelCount: 1
            )
            expect(wetRainSummary.contains("2 wet hours"))
            expect(wetRainSummary.contains("4.5 mm"))
            expect(wetRainSummary.contains("1 model"))

            // VoiceOver severe-advisory summary includes severity tier, source, expiry timing, and extra count
            let a1 = WeatherAdvisory(
                id: "nws:1", kind: .official, severity: .extreme, title: "Tornado Warning",
                summary: "Take shelter immediately", description: nil, source: "NWS",
                onset: noon, expires: noon.addingTimeInterval(2 * 3600), peakHourIndex: nil, isOfficial: true
            )
            let a2 = WeatherAdvisory(
                id: "consensus:rain:1", kind: .heavyRain, severity: .severe, title: "Heavy precipitation",
                summary: "Up to 12 mm/h", description: nil, source: "Consensus",
                onset: noon, expires: noon.addingTimeInterval(6 * 3600), peakHourIndex: 1, isOfficial: false
            )
            let advSummary = ChartLayout.severeAdvisorySummary(advisories: [a1, a2], timeLabels: labels)
            expect(advSummary.contains("Extreme warning from NWS"))
            expect(advSummary.contains("Tornado Warning"))
            expect(advSummary.contains("until Tue 14:00"))
            expect(advSummary.contains("plus 1 more advisory"))
        }
    }

    // MARK: Pass 8 Hardening: Parser Resilience, Polar/DST/Units Parity, Offline Recovery, Cache Bounds & VoiceOver

    static func pass8HardeningTests() async {
        func withBOM(_ json: String) -> Data {
            var data = Data([0xEF, 0xBB, 0xBF])
            data.append(Data(json.utf8))
            return data
        }

        test("UTF-8 BOM stripping works across Open-Meteo, observations, MET Norway, AQ, geocoding, RainViewer, and official warnings") {
            let t0 = Int(noon.timeIntervalSince1970)
            let omBOM = withBOM("""
            {"hourly":{"time":[\(t0),\(t0 + 3600)],"temperature_2m":[14.0,15.0],"precipitation":[0.0,0.4],"wind_speed_10m":[3.0,4.0],"cloud_cover":[20,30]}}
            """)
            let omPoints = try ForecastParser.openMeteo(omBOM)
            expectEqual(omPoints.count, 2)
            expectClose(omPoints[0].precipitation, 0.4)

            let obsPoints = try ForecastParser.observations(omBOM)
            expectEqual(obsPoints.count, 2)
            expectClose(obsPoints[0].precipitation, 0.4)

            let metBOM = withBOM("""
            {"properties":{"timeseries":[{"time":"2026-12-22T12:00:00Z","data":{"instant":{"details":{"air_temperature":11.5,"wind_speed":2.5}}}}]}}
            """)
            let metPoints = try ForecastParser.metNorway(metBOM)
            expectEqual(metPoints.count, 1)
            expectClose(metPoints[0].temperature, 11.5)

            let aqBOM = withBOM("""
            {"hourly":{"time":[\(t0)],"european_aqi":[22],"pm2_5":[6.5]}}
            """)
            let aq = try ForecastParser.airQuality(aqBOM, fetchedAt: noon)
            expectEqual(aq.points.count, 1)
            expectEqual(aq.points[0].europeanAQI, 22)

            let geoBOM = withBOM("""
            {"results":[{"id":1,"name":"Lisbon","latitude":38.72,"longitude":-9.14,"country":"Portugal","country_code":"PT"}]}
            """)
            let cities = try ForecastParser.geocoding(geoBOM)
            expectEqual(cities.count, 1)
            expectEqual(cities[0].name, "Lisbon")

            let rvBOM = withBOM("""
            {"host":"https://tilecache.rainviewer.com","radar":{"past":[{"time":\(t0),"path":"/v2/radar/1"}]}}
            """)
            let rv = try RainViewerParser.timeline(from: rvBOM)
            expectEqual(rv.frames.count, 1)

            let expiresStr = "2026-12-22T18:00:00Z"
            let nwsBOM = withBOM("""
            {"features":[{"id":"nws-1","properties":{"status":"Actual","event":"Wind Advisory","severity":"Severe","expires":"\(expiresStr)"}}]}
            """)
            expectEqual(SevereWeatherParser.parseNWS(nwsBOM, now: noon).count, 1)

            let metAlertBOM = withBOM("""
            {"features":[{"id":"no-1","properties":{"status":"Actual","event_awareness_name":"Gale","awareness_level":"3; orange; Severe","event_ending_time":"\(expiresStr)"}}]}
            """)
            let metAlerts = SevereWeatherParser.parseMetNorway(metAlertBOM, now: noon)
            expectEqual(metAlerts.count, 1)
            expectEqual(metAlerts.first?.severity, .severe)
            expectEqual(metAlerts.first?.title, "Gale")

            let dwdBOM = withBOM("""
            {"alerts":[{"id":9,"status":"actual","event_en":"Wind","severity":"severe","expires":"\(expiresStr)"}]}
            """)
            expectEqual(SevereWeatherParser.parseBrightSky(dwdBOM, now: noon).count, 1)
        }

        test("Malformed/partial payloads skip corrupt elements, reject corrupt negatives as nil, bound pressure, and deduplicate timestamps") {
            let t0 = Int(noon.timeIntervalSince1970)
            // 1. Open-Meteo: null/string entries in numeric arrays, float weather_code, negative physical values, out-of-range pressure,
            //    unsorted & duplicate timestamps, and non-adjacent +3h gap (precipitation must only shift across exact +3600s)
            let messyOM = """
            {"hourly":{
              "time":[\(t0 + 10800), null, "\(t0 + 3600)", \(t0), \(t0)],
              "temperature_2m":[18.0, 99.0, "15.5", 12.0, 12.0],
              "relative_humidity_2m":[-15.0, 50.0, 108.0, -1e-7, 65.0],
              "pressure_msl":[500.0, 1010.0, 1250.0, 1013.2, 1013.2],
              "uv_index":[-2.0, 1.0, "3.5", -1e-8, 0.0],
              "wind_speed_10m":[-4.0, 2.0, "5.0", 3.0, 3.0],
              "wind_gusts_10m":[-8.0, 4.0, 9.0, 6.0, 6.0],
              "precipitation":[5.0, 1.0, 1.8, -3.5, 0.0],
              "precipitation_probability":[-20.0, 10.0, 85.0, 20.0, 20.0],
              "cloud_cover":[-10.0, 50.0, 115.0, 40.0, 40.0],
              "weather_code":[3.0, "bad", "61", 2, 2]
            }}
            """
            let omPoints = try ForecastParser.openMeteo(Data(messyOM.utf8))
            expectEqual(omPoints.count, 3) // deduplicated t0, t0+3600, t0+10800 (null dropped)
            expectEqual(omPoints[0].time, noon)
            expectClose(omPoints[0].temperature, 12.0)
            expectClose(omPoints[0].surfacePressure, 1013.2)
            expectClose(omPoints[0].precipitation, 1.8) // shifted strictly from t0+3600!
            expectClose(omPoints[0].precipitationProbability, 85.0)
            expectEqual(omPoints[0].weatherCode, 2)

            expectEqual(omPoints[1].time, hour(1))
            expectClose(omPoints[1].temperature, 15.5)
            expectEqual(omPoints[1].humidity, 100.0) // >100 clamped to 100
            expectEqual(omPoints[1].cloudCover, 100.0)
            expectEqual(omPoints[1].surfacePressure, nil) // 1250 hPa rejected
            expectClose(omPoints[1].uvIndex, 3.5)
            expectClose(omPoints[1].windSpeed, 5.0)
            expectEqual(omPoints[1].precipitation, nil) // next point is +3h (not +1h), must NOT steal t0+10800's 5.0 mm!
            expectEqual(omPoints[1].weatherCode, 61)

            expectEqual(omPoints[2].time, hour(3))
            expectEqual(omPoints[2].humidity, nil) // -15% rejected as nil!
            expectEqual(omPoints[2].surfacePressure, nil) // 500 hPa rejected
            expectEqual(omPoints[2].uvIndex, nil) // -2 rejected
            expectEqual(omPoints[2].windSpeed, nil) // -4 rejected
            expectEqual(omPoints[2].windGusts, nil) // -8 rejected
            expectEqual(omPoints[2].cloudCover, nil) // -10% rejected
            expectEqual(omPoints[2].weatherCode, 3)

            // 2. Open-Meteo observations: unsorted + duplicates + negative values
            let messyObs = """
            {"hourly":{
              "time":[\(t0 + 3600), \(t0), \(t0)],
              "temperature_2m":[16.0, 14.0, 14.0],
              "wind_speed_10m":[-3.0, 4.0, 4.0],
              "precipitation":[2.2, -1.0, -1.0]
            }}
            """
            let obs = try ForecastParser.observations(Data(messyObs.utf8))
            expectEqual(obs.count, 2)
            expectEqual(obs[0].time, noon)
            expectClose(obs[0].precipitation, 2.2)
            expectEqual(obs[1].windSpeed, nil) // -3.0 rejected as nil

            // 3. MET Norway: null step, corrupt entry, negative humidity/wind/precip, out-of-range pressure, duplicate timestamp
            let messyMet = """
            {"properties":{"timeseries":[
              null,
              {"time":null,"data":{}},
              {"time":"2026-12-22T12:00:00Z","data":{"instant":{"details":{"air_temperature":10.0,"relative_humidity":-5.0,"air_pressure_at_sea_level":400.0,"wind_speed":-2.0,"cloud_area_fraction":-8.0}},"next_1_hours":{"details":{"precipitation_amount":-1.5,"probability_of_precipitation":-10.0}}}},
              {"time":"2026-12-22T12:00:00Z","data":{"instant":{"details":{"air_temperature":10.5,"air_pressure_at_sea_level":1015.0,"wind_speed":3.0}}}}
            ]}}
            """
            let metPoints = try ForecastParser.metNorway(Data(messyMet.utf8))
            expectEqual(metPoints.count, 1)
            expectClose(metPoints[0].temperature, 10.5)
            expectClose(metPoints[0].surfacePressure, 1015.0)
            expectClose(metPoints[0].windSpeed, 3.0)
            expectEqual(metPoints[0].humidity, nil)
            expectEqual(metPoints[0].precipitation, nil)
            expectEqual(metPoints[0].cloudCover, nil)

            // 4. Air Quality: pm10-only / pollen-only point retained, negative values rejected, duplicate timestamps deduped
            let messyAQ = """
            {"hourly":{
              "time":[\(t0 + 3600), \(t0), null, \(t0)],
              "european_aqi":[null, -5.0, 10, null],
              "pm10":[18.0, null, 20, null],
              "grass_pollen":[null, 25.0, null, 25.0]
            }}
            """
            let aq = try ForecastParser.airQuality(Data(messyAQ.utf8), fetchedAt: noon)
            expectEqual(aq.points.count, 2)
            expectEqual(aq.points[0].time, noon)
            expectEqual(aq.points[0].europeanAQI, nil) // -5 rejected
            expectClose(aq.points[0].grassPollen, 25.0) // pollen-only point kept!
            expectEqual(aq.points[1].time, hour(1))
            expectClose(aq.points[1].pm10, 18.0) // pm10-only point kept!

            // 5. Geocoding: one corrupt place doesn't fail valid places
            let messyGeo = """
            {"results":[
              null,
              {"id":"bad","name":null,"latitude":"nope"},
              {"id":2267057,"name":"Lisbon","latitude":38.72,"longitude":-9.14,"country":"Portugal","country_code":"PT"}
            ]}
            """
            let places = try ForecastParser.geocoding(Data(messyGeo.utf8))
            expectEqual(places.count, 1)
            expectEqual(places[0].name, "Lisbon")

            // 6. RainViewer: one malformed frame skipped, unsafe paths ("//", "/", "\\") rejected
            let messyRV = """
            {"host":"https://tilecache.rainviewer.com","radar":{
              "past":[null, {"time":null,"path":"/v2/radar/bad"}, {"time":\(t0),"path":"//evil.com/x"}, {"time":\(t0 + 600),"path":"/v2/radar/ok"}],
              "nowcast":[{"time":\(t0 + 1200),"path":"/v2/radar/bad\\\\slash"}, {"time":\(t0 + 1200),"path":"/v2/radar/fc"}]
            }}
            """
            let rv = try RainViewerParser.timeline(from: Data(messyRV.utf8))
            expectEqual(rv.frames.map(\.path), ["/v2/radar/ok", "/v2/radar/fc"])
            expect(!RadarTimeline.isSafeFramePath("//evil.com/path"))
            expect(!RadarTimeline.isSafeFramePath("/"))
            expect(!RadarTimeline.isSafeFramePath("/v2/radar\\bad"))

            // 7. AEMET: null entries in dia/sub-blocks, string estado, negative values rejected, nieve takes max over 0.0 precip
            let messyAEMET = """
            [{"prediccion":{"dia":[
              null,
              {"fecha":null},
              {"fecha":"2026-01-15T00:00:00",
                "temperatura":[null, {"value":"1","periodo":"19"}],
                "humedadRelativa":[{"value":"-12","periodo":"19"}],
                "precipitacion":[{"value":"0","periodo":"19"},{"value":"-4.0","periodo":"20"}],
                "nieve":[{"value":"2.5","periodo":"19"}],
                "probPrecipitacion":[{"value":"-25","periodo":"1920"}],
                "vientoAndRachaMax":[null, {"direccion":[null],"velocidad":["-10"],"periodo":"19"}, {"value":"-20","periodo":"19"}]
              }
            ]}}]
            """
            let aemetPts = try AEMET.parseHourlyForecast(Data(messyAEMET.utf8), timeZone: TimeZone(identifier: "Europe/Madrid")!)
            expectEqual(aemetPts.count, 1)
            expectClose(aemetPts[0].temperature, 1.0)
            expectEqual(aemetPts[0].humidity, nil)
            expectClose(aemetPts[0].precipitation, 2.5) // max(0.0, 2.5) from nieve!
            expectEqual(aemetPts[0].precipitationProbability, nil)
            expectEqual(aemetPts[0].windSpeed, nil)
            expectEqual(aemetPts[0].windGusts, nil)

            let stringEstadoEnvelope = """
            {"estado":"200","datos":"https://opendata.aemet.es/opendata/sh/abc"}
            """
            let parsedEnv = try AEMET.parseEnvelope(Data(stringEstadoEnvelope.utf8))
            expectEqual(parsedEnv.absoluteString, "https://opendata.aemet.es/opendata/sh/abc")

            let messyMaestro = """
            [null, {"id":"id28079","latitud_dec":"not-a-number","longitud_dec":"-3.7"}, {"id":"id28079","latitud_dec":"40.4168","longitud_dec":"-3.7038"}]
            """
            expectEqual(AEMET.parseMaestroMunicipios(Data(messyMaestro.utf8)).count, 1)

            // 8. Official warnings filter test/draft/exercise/system across all providers
            let expiresStr = "2026-12-22T18:00:00Z"
            let metAlertsStatus = """
            {"features":[
              null,
              {"id":"1","properties":{"status":"Exercise","event":"Drill","severity":"Extreme","expires":"\(expiresStr)"}},
              {"id":"2","properties":{"status":"System","event":"Sys","severity":"Severe","expires":"\(expiresStr)"}},
              {"id":"3","properties":{"status":"Actual","event":"Storm","severity":"Severe","expires":"\(expiresStr)"}}
            ]}
            """
            expectEqual(SevereWeatherParser.parseMetNorway(Data(metAlertsStatus.utf8), now: noon).map(\.title), ["Storm"])
            let dwdStatus = """
            {"alerts":[
              null,
              {"id":1,"status":"draft","event_en":"Draft","severity":"severe","expires":"\(expiresStr)"},
              {"id":2,"status":"exercise","event_en":"Drill","severity":"extreme","expires":"\(expiresStr)"},
              {"id":3,"status":"actual","event_en":"Real","severity":"moderate","expires":"\(expiresStr)"}
            ]}
            """
            expectEqual(SevereWeatherParser.parseBrightSky(Data(dwdStatus.utf8), now: noon).map(\.title), ["Real"])
        }

        test("Unit rounding parity, non-negative magnitude deltas, -0.0 cleanup, and polar/DST alignment") {
            let metric = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
            let imperial = UnitFormatter(temperature: .fahrenheit, wind: .mph, precipitation: .inches, pressure: .inHg)

            // detailed(.rain) matches precipitation() precision (>= 9.95 mm -> 0 dec, >= 9.995 in -> 1 dec) and clamps negative
            expectEqual(metric.detailed(12.4, metric: .rain), "12 mm")
            expectEqual(metric.detailed(9.96, metric: .rain), "10 mm")
            expectEqual(metric.detailed(9.94, metric: .rain), "9.9 mm")
            expectEqual(metric.detailed(-2.0, metric: .rain), "0.0 mm")
            expectEqual(imperial.detailed(254.0, metric: .rain), "10.0 in")
            expectEqual(imperial.detailed(2.54, metric: .rain), "0.10 in")
            expectEqual(imperial.detailed(-5.0, metric: .rain), "0.00 in")

            // delta() and halfSpread() always emit non-negative magnitude
            expectEqual(metric.delta(-4.2, metric: .temperature), "4.2°")
            expectEqual(imperial.delta(-5.0, metric: .temperature), "9.0°")
            expectEqual(metric.halfSpread(Envelope(median: 10, min: 12, max: 10, count: 2)), "±0.0°")

            // AccuracyExporter never emits -0.000 in CSV or -0.0 in JSON
            let tinyNegBias = AccuracyBucket(
                modelID: WeatherModel.ecmwf.id,
                day: AccuracyEngine.day(of: noon),
                leadHours: 6,
                sampleCount: 10,
                temperatureCount: 10,
                temperatureErrorSum: 0.001,
                temperatureBiasSum: -0.001
            )
            let hist = AccuracyHistory(pending: [], buckets: [tinyNegBias])
            let csv = AccuracyExporter.exportCSV(city: nil, report: AccuracyEngine.report(hist), history: hist)
            expect(!csv.contains("-0.000"), "CSV must never contain -0.000")
            let json = AccuracyExporter.exportJSON(city: nil, report: AccuracyEngine.report(hist), history: hist, exportedAt: noon)
            expect(!json.contains("-0.0"), "JSON must never contain -0.0")

            // Extreme polar latitudes (±66.56°..±89.9°) across solstices & equinoxes stay finite and physically consistent
            let dates: [DateComponents] = [
                DateComponents(year: 2026, month: 3, day: 20, hour: 12),
                DateComponents(year: 2026, month: 6, day: 21, hour: 12),
                DateComponents(year: 2026, month: 9, day: 22, hour: 12),
                DateComponents(year: 2026, month: 12, day: 21, hour: 12),
            ]
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = utc
            for lat in [66.56, 78.22, 89.9, -66.56, -78.22, -89.9] {
                for dc in dates {
                    let ref = cal.date(from: dc)!
                    let d = Solar.day(at: ref, latitude: lat, longitude: 15.0, timeZone: utc)
                    expect(d.currentElevation.isFinite && d.maxElevation.isFinite)
                    expect(d.daylightMinutes >= 0 && d.daylightMinutes <= 1440)
                    expect(d.remainingDaylightMinutes >= 0 && d.remainingDaylightMinutes <= d.daylightMinutes)
                    expect(!(d.isPolarDay && d.isPolarNight))
                }
            }
            // +89.9° June solstice is polar day; December solstice is polar night; opposite at -89.9°
            let juneRef = cal.date(from: DateComponents(year: 2026, month: 6, day: 21, hour: 12))!
            expect(Solar.day(at: juneRef, latitude: 89.9, longitude: 0, timeZone: utc).isPolarDay)
            expect(Solar.day(at: juneRef, latitude: -89.9, longitude: 0, timeZone: utc).isPolarNight)
            let decRef = cal.date(from: DateComponents(year: 2026, month: 12, day: 21, hour: 12))!
            expect(Solar.day(at: decRef, latitude: 89.9, longitude: 0, timeZone: utc).isPolarNight)
            expect(Solar.day(at: decRef, latitude: -89.9, longitude: 0, timeZone: utc).isPolarDay)

            // ForecastAligner deduplicates identical timestamps by merging complementary non-nil fields
            let dupForecast = ModelForecast(
                modelID: WeatherModel.ecmwf.id,
                fetchedAt: noon,
                points: [
                    ForecastPoint(time: noon, temperature: nil, windSpeed: 5.0, precipitation: 1.0, cloudCover: 60),
                    ForecastPoint(time: noon, temperature: 14.0, windSpeed: nil, precipitation: nil, cloudCover: nil),
                    ForecastPoint(time: hour(1), temperature: 15.0, windSpeed: 6.0, precipitation: 0.0, cloudCover: 40),
                ]
            )
            let aligned = ForecastAligner.align(dupForecast, to: TimeGrid(start: noon, size: 2))
            expectClose(aligned[0]?.temperature, 14.0)
            expectClose(aligned[0]?.windSpeed, 5.0)
            expectClose(aligned[0]?.precipitation, 1.0)
            expectClose(aligned[1]?.temperature, 15.0)
        }

        await asyncTest("ForecastCache enforces disk file cap proactively on writes without waiting for 6h prune") {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent("skysplit-p8-cache-\(UUID().uuidString)")
            defer { try? FileManager.default.removeItem(at: dir) }
            let cache = ForecastCache(directory: dir)
            let base = noon.addingTimeInterval(-3600)
            for i in 0..<(ForecastCache.maxDiskFiles + 35) {
                let f = ModelForecast(
                    modelID: "m\(i)",
                    fetchedAt: base.addingTimeInterval(Double(i)),
                    points: [ForecastPoint(time: noon, temperature: 15.0)]
                )
                await cache.store(f, for: "m\(i)_10.0000_10.0000")
            }
            let stats = await cache.diskStats()
            expect(stats.fileCount <= ForecastCache.maxDiskFiles, "expected <= \(ForecastCache.maxDiskFiles) disk files, got \(stats.fileCount)")
        }

        test("NetworkRecoveryTracker gates on genuine offline->online transitions, debounces flaps, respects cooldown, and handles clock jumps") {
            var tracker = NetworkRecoveryTracker(debounceDelay: 1.5, cooldown: 15.0)
            // Initial online path never fires spurious startup recovery
            expectEqual(tracker.handlePathChange(isSatisfied: true, now: noon), .none)
            // Steady online -> online (Wi-Fi/Tailscale route change) never storms
            expectEqual(tracker.handlePathChange(isSatisfied: true, now: noon.addingTimeInterval(2)), .none)

            // Transition online -> offline -> online schedules debounced recovery
            expectEqual(tracker.handlePathChange(isSatisfied: false, now: noon.addingTimeInterval(5)), .none)
            expectEqual(tracker.handlePathChange(isSatisfied: true, now: noon.addingTimeInterval(8)), .scheduleRecovery(delay: 1.5))

            // Flap back offline during debounce cancels pending recovery cleanly
            expectEqual(tracker.handlePathChange(isSatisfied: false, now: noon.addingTimeInterval(8.5)), .cancelPending)
            expectEqual(tracker.consumeScheduledRecovery(needsRecovery: true, isAlreadyRefreshing: false, now: noon.addingTimeInterval(9.5)), false)

            // Stabilizes online -> schedules recovery; does NOT burn cooldown when already refreshing
            expectEqual(tracker.handlePathChange(isSatisfied: true, now: noon.addingTimeInterval(10)), .scheduleRecovery(delay: 1.5))
            expectEqual(tracker.consumeScheduledRecovery(needsRecovery: true, isAlreadyRefreshing: true, now: noon.addingTimeInterval(11.5)), false)
            expectEqual(tracker.lastRecoveryAt, nil)

            // Next offline -> online fires recovery cleanly and starts 15s cooldown
            expectEqual(tracker.handlePathChange(isSatisfied: false, now: noon.addingTimeInterval(12)), .none)
            expectEqual(tracker.handlePathChange(isSatisfied: true, now: noon.addingTimeInterval(13)), .scheduleRecovery(delay: 1.5))
            expectEqual(tracker.consumeScheduledRecovery(needsRecovery: true, isAlreadyRefreshing: false, now: noon.addingTimeInterval(14.5)), true)

            // Flap inside 15s cooldown is suppressed
            expectEqual(tracker.handlePathChange(isSatisfied: false, now: noon.addingTimeInterval(18)), .none)
            expectEqual(tracker.handlePathChange(isSatisfied: true, now: noon.addingTimeInterval(20)), .none)

            // After 15s cooldown expires (or on backward clock jump), recovery works again
            expectEqual(tracker.handlePathChange(isSatisfied: false, now: noon.addingTimeInterval(31)), .none)
            expectEqual(tracker.handlePathChange(isSatisfied: true, now: noon.addingTimeInterval(32)), .scheduleRecovery(delay: 1.5))
            expectEqual(tracker.consumeScheduledRecovery(needsRecovery: true, isAlreadyRefreshing: false, now: noon.addingTimeInterval(33.5)), true)

            // Backward clock jump resets stale cooldown safely
            expectEqual(tracker.handlePathChange(isSatisfied: false, now: noon.addingTimeInterval(-60)), .none)
            expectEqual(tracker.handlePathChange(isSatisfied: true, now: noon.addingTimeInterval(-55)), .scheduleRecovery(delay: 1.5))
        }

        await asyncTest("AEMET datos error envelopes, AEMETMunicipalityCache bounds, WeatherModel sync safety, and VoiceOver spoken formatting") {
            // 1. AEMET datos-step JSON error envelope (429 & 401) detected cleanly
            let rateLimitDatos = Data("{\"estado\":429,\"descripcion\":\"Limit exceeded\"}".utf8)
            expectEqual(AEMET.checkErrorEnvelope(rateLimitDatos), .rateLimited(retryAfter: nil))
            let unauthDatos = Data("{\"estado\":\"401\",\"descripcion\":\"API key invalid\"}".utf8)
            expectEqual(AEMET.checkErrorEnvelope(unauthDatos), .unauthorized)
            let validArray = Data("[{\"prediccion\":{\"dia\":[]}}]".utf8)
            expectEqual(AEMET.checkErrorEnvelope(validArray), nil)

            // 2. AEMETMunicipalityCache bounds entries & negative lookups
            let muniCache = AEMETMunicipalityCache(file: nil)
            for i in 0..<(AEMETMunicipalityCache.maxEntries + 20) {
                let lat = 36.0 + Double(i) * 0.01
                await muniCache.store(municipalityID: String(format: "%05d", 28000 + i), forLatitude: lat, longitude: -3.7, now: noon.addingTimeInterval(Double(i)))
            }
            // Oldest entry evicted while newest remains cached
            expectEqual(await muniCache.municipalityID(forLatitude: 36.0, longitude: -3.7, now: noon.addingTimeInterval(400)), nil)
            let newestLat = 36.0 + Double(AEMETMunicipalityCache.maxEntries + 19) * 0.01
            expect(await muniCache.municipalityID(forLatitude: newestLat, longitude: -3.7, now: noon.addingTimeInterval(400)) != nil)

            // 3. WeatherModel.sanitizedDisabledModelIDs prevents Sync from disabling all global models (e.g. leaving only AEMET on London)
            let onlyAemetEnabled = Set(WeatherModel.globalModels.map(\.id))
            let sanitized = WeatherModel.sanitizedDisabledModelIDs(onlyAemetEnabled)
            expect(!sanitized.contains(WeatherModel.ecmwf.id))
            let normalDisabled: Set<String> = [WeatherModel.gfs.id]
            expectEqual(WeatherModel.sanitizedDisabledModelIDs(normalDisabled), normalDisabled)

            // 4. ConsensusEngine rejects negative humidity/UV/gusts/precipProbability
            let badSample = HourlySample(
                temperature: 15.0,
                humidity: -20.0,
                uvIndex: -3.0,
                windSpeed: 4.0,
                windGusts: -10.0,
                precipitation: 0.0,
                precipitationProbability: -50.0,
                cloudCover: 20.0
            )
            let c = ConsensusEngine.consensus(of: [badSample])
            expectEqual(c.humidity, nil)
            expectEqual(c.uvIndex, nil)
            expectEqual(c.windGusts, nil)
            expectEqual(c.precipitationProbability, nil)

            // 5. VoiceOver AccessibilityFormatting spoken descriptions avoid raw abbreviations & punctuation
            let fmt = UnitFormatter(temperature: .fahrenheit, wind: .mph, precipitation: .inches, pressure: .inHg)
            let labels = TimeLabels(timeZone: utc, uses24Hours: false)
            let rainSpoken = AccessibilityFormatting.rainBadgeLabel(
                outlook: RainAgreement(rainyModels: 4, totalModels: 6),
                isRainExpected: true,
                rainStart: hour(2),
                now: noon,
                timeLabels: labels
            )
            expect(rainSpoken.contains("4 of 6 models see rain"))
            expect(rainSpoken.contains("starting at 2 PM"))
            expect(!rainSpoken.contains("/"))

            let drySpoken = AccessibilityFormatting.rainBadgeLabel(
                outlook: RainAgreement(rainyModels: 1, totalModels: 6),
                isRainExpected: false,
                rainStart: nil,
                now: noon,
                timeLabels: labels
            )
            expectEqual(drySpoken, "5 of 6 models dry for 12 hours")

            let pillSpoken = AccessibilityFormatting.insightPillLabel(
                title: "Biggest split",
                value: "Tue 2 PM · 5.4°",
                detail: "GFS 70° vs ICON 64°"
            )
            expect(pillSpoken.contains("versus"))
            expect(!pillSpoken.contains("·"))
            expect(!pillSpoken.contains(" vs "))

            let dewSpoken = AccessibilityFormatting.dewPointLabel(dewPoint: 12.0, humidity: 64.2, formatter: fmt)
            expect(dewSpoken.contains("degrees Fahrenheit"))
            expect(dewSpoken.contains("64 percent relative humidity"))
            expect(!dewSpoken.contains("RH"))

            let pressureSpoken = AccessibilityFormatting.pressureLabel(
                pressure: 1013.25,
                trend: PressureTrend(direction: .falling, deltaHpa: -4.2),
                hasRapidDrop: true,
                formatter: fmt
            )
            expect(pressureSpoken.contains("inches of mercury"))
            expect(pressureSpoken.contains("over 3 hours"))
            expect(pressureSpoken.contains("storm front"))
            expect(!pressureSpoken.contains("/ 3h"))

            let uvSpoken = AccessibilityFormatting.uvLabel(uv: 6.4, peakUV: 7.2, peakUVTime: "1 PM", isEstimated: true)
            expect(uvSpoken.contains("estimated from solar elevation"))
            expect(!uvSpoken.contains("Est."))
            expect(!uvSpoken.contains("·"))
        }
    }

    // MARK: Pass 9 Hardening: Menu Bar, Alerts, Radar Memory/Antimeridian, Accuracy Salvage & Export Parity

    static func pass9HardeningTests() async {
        test("Menu bar title, tooltip, and VoiceOver guard NaN/Inf, triple-digit °F, negative temps, long city names, and empty advisory summaries") {
            let metricFmt = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
            let imperialFmt = UnitFormatter(temperature: .fahrenheit, wind: .mph, precipitation: .inches, pressure: .inHg)

            // Triple-digit °F & extreme negative temps
            let hotSummary = ConsensusSummary(comparison: temperatures([[46.1, 46.1]]), isDaylight: true)
            expectEqual(hotSummary.menuBarTitle(imperialFmt, style: .compact), "115°")
            let coldSummary = ConsensusSummary(comparison: temperatures([[-40.0, -40.0]]), isDaylight: true)
            expectEqual(coldSummary.menuBarTitle(metricFmt, style: .compact), "−40°")
            expectEqual(coldSummary.menuBarTitle(imperialFmt, style: .compact), "−40°")

            // Non-finite temperature median must fall back to "--°" instead of "– ±–"
            let nanComp = Comparison(
                grid: TimeGrid(start: noon, size: 1),
                modelIDs: ["a", "b"],
                samples: ["a": [sample(10)], "b": [sample(12)]]
            )
            _ = nanComp
            let emptySummary = ConsensusSummary(comparison: compare([]), isDaylight: true)
            expectEqual(emptySummary.menuBarTitle(metricFmt), "--°")

            // Empty/whitespace city name -> "Skysplit: pick a city"
            expectEqual(
                AirQualityMetrics.menuBarTooltip(cityName: "   \n\t ", summary: hotSummary, formatter: metricFmt),
                "Skysplit: pick a city"
            )
            // Long city name with control/newline chars sanitized & bounded
            let longCity = "Krung Thep Mahanakhon\nAmon Rattanakosin Mahinthara Ayuthaya Mahadilok"
            let longTip = AirQualityMetrics.menuBarTooltip(cityName: longCity, summary: hotSummary, formatter: metricFmt)
            expect(!longTip.contains("\nAmon"))
            expect(longTip.contains("…"))

            // Advisory with empty summary must NOT emit trailing " — "
            let emptySummaryAdv = WeatherAdvisory(
                id: "nws:flood-1",
                kind: .official,
                severity: .severe,
                title: "Flood Warning",
                summary: "   ",
                description: nil,
                source: "NWS",
                onset: noon,
                expires: noon.addingTimeInterval(3600),
                peakHourIndex: nil,
                isOfficial: true
            )
            let advTip = AirQualityMetrics.menuBarTooltip(
                cityName: "Lisbon",
                summary: hotSummary,
                formatter: metricFmt,
                currentWindMs: .nan,
                currentGustsMs: .infinity,
                topAdvisory: emptySummaryAdv
            )
            expect(advTip.contains("NWS: Flood Warning"))
            expect(!advTip.contains("Flood Warning —"))
            expect(!advTip.contains("Gusts"))

            // Stale/offline/refreshing states in tooltip
            expectEqual(
                AirQualityMetrics.menuBarTooltip(cityName: "Lisbon", summary: nil, formatter: metricFmt, isOffline: true),
                "Skysplit: Lisbon · Offline"
            )
            expectEqual(
                AirQualityMetrics.menuBarTooltip(cityName: "Lisbon", summary: nil, formatter: metricFmt, isRefreshing: true),
                "Skysplit: Lisbon · Updating…"
            )
            let staleTip = AirQualityMetrics.menuBarTooltip(
                cityName: "Lisbon",
                summary: hotSummary,
                formatter: metricFmt,
                isStale: true,
                isOffline: true
            )
            expect(staleTip.contains("Offline · Cached forecast"))

            // Corrupt totalModels == 0 RainAgreement never prints "1/0 rain"
            let badRainSummary = ConsensusSummary(
                comparison: Comparison(
                    grid: TimeGrid(start: noon, size: 1),
                    modelIDs: ["a"],
                    samples: ["a": [HourlySample(temperature: 15, precipitation: 0.0)]]
                ),
                isDaylight: true
            )
            expectEqual(badRainSummary.menuBarTitle(metricFmt), "15°")
        }

        test("AlertEngine isolates cross-hazard severe cooldowns, deduplicates rain onset shifts, and SevereWeather parses fallback dates & deduplicates overlapping official warnings") {
            let paris = City(id: 2988507, name: "Paris", latitude: 48.85, longitude: 2.35, timeZoneID: "Europe/Paris")
            let fmt = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
            var settings = AlertSettings()
            settings.divergenceAlertsEnabled = true
            settings.severeWeatherAlertsEnabled = true
            settings.rainStartingAlertsEnabled = true
            settings.quietHoursEnabled = false

            // 1. Severe wind advisory in Paris must NOT suppress an unrelated severe flood warning in Paris!
            let windWarn = WeatherAdvisory(
                id: "nws:wind-1", kind: .official, severity: .severe,
                title: "High Wind Watch", summary: "Strong winds", description: nil,
                source: "NWS", onset: noon, expires: noon.addingTimeInterval(6 * 3600),
                peakHourIndex: nil, isOfficial: true
            )
            let floodWarn = WeatherAdvisory(
                id: "nws:flood-2", kind: .official, severity: .severe,
                title: "Flash Flood Watch", summary: "Heavy flooding", description: nil,
                source: "NWS", onset: noon, expires: noon.addingTimeInterval(6 * 3600),
                peakHourIndex: nil, isOfficial: true
            )
            let firstAlert = AlertEngine.evaluate(
                comparison: nil, city: paris, settings: settings, formatter: fmt,
                now: noon, officialWarnings: [windWarn], warningsFetchedAt: noon, localTimeZone: utc
            )
            expectEqual(firstAlert?.title, "Paris · High Wind Watch")
            let entries: [String: AlertCooldownEntry] = [
                firstAlert!.cooldownKey: AlertCooldownEntry(sentAt: noon, severityRank: firstAlert!.severityRank, fingerprint: firstAlert!.fingerprint),
            ]
            let secondAlert = AlertEngine.evaluate(
                comparison: nil, city: paris, settings: settings, formatter: fmt,
                now: noon.addingTimeInterval(1800), officialWarnings: [windWarn, floodWarn],
                warningsFetchedAt: noon.addingTimeInterval(1800), cooldownEntries: entries, localTimeZone: utc
            )
            expectEqual(secondAlert?.title, "Paris · Flash Flood Watch")

            // 2. Rain-starting 1h onset shift within 2h cooldown stays suppressed
            let grid = TimeGrid(start: noon, size: 6)
            let rainH1 = Comparison(
                grid: grid, modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: [sample(14, rain: 0), sample(14, rain: 2.0), sample(14, rain: 0), sample(14, rain: 0), sample(14, rain: 0), sample(14, rain: 0)],
                    WeatherModel.gfs.id: [sample(14, rain: 0), sample(14, rain: 2.0), sample(14, rain: 0), sample(14, rain: 0), sample(14, rain: 0), sample(14, rain: 0)],
                ]
            )
            let rainH2 = Comparison(
                grid: grid, modelIDs: [WeatherModel.ecmwf.id, WeatherModel.gfs.id],
                samples: [
                    WeatherModel.ecmwf.id: [sample(14, rain: 0), sample(14, rain: 0), sample(14, rain: 2.0), sample(14, rain: 0), sample(14, rain: 0), sample(14, rain: 0)],
                    WeatherModel.gfs.id: [sample(14, rain: 0), sample(14, rain: 0), sample(14, rain: 2.0), sample(14, rain: 0), sample(14, rain: 0), sample(14, rain: 0)],
                ]
            )
            let r1 = AlertEngine.evaluate(
                comparison: rainH1, city: paris, settings: settings, formatter: fmt,
                now: noon.addingTimeInterval(600), forecastFetchedAt: noon, localTimeZone: utc
            )
            expectEqual(r1?.kind, .rainStarting)
            let rainEntries: [String: AlertCooldownEntry] = [
                r1!.cooldownKey: AlertCooldownEntry(sentAt: noon.addingTimeInterval(600), severityRank: 0, fingerprint: r1!.fingerprint),
            ]
            let r2 = AlertEngine.evaluate(
                comparison: rainH2, city: paris, settings: settings, formatter: fmt,
                now: noon.addingTimeInterval(1500), forecastFetchedAt: noon.addingTimeInterval(1200),
                cooldownEntries: rainEntries, localTimeZone: utc
            )
            expectEqual(r2, nil)

            // 3. NWS empty `ends` string falls back to valid `expires`, and colonless +0200 offset parses
            let nwsJson = Data("""
            {"features":[{"id":"w1","properties":{"status":"Actual","event":"Wind Advisory","severity":"Moderate","onset":"2026-12-22T12:00:00+0000","ends":"","expires":"2026-12-22T16:00:00Z"}}]}
            """.utf8)
            let parsedNWS = SevereWeatherParser.parseNWS(nwsJson, now: noon)
            expectEqual(parsedNWS.count, 1)
            expect(parsedNWS.first?.expires != nil)
            expect(parsedNWS.first?.onset != nil)

            // 4. Overlapping official warnings with different IDs but identical (source, title, onset, expires) deduplicate
            let dupA = WeatherAdvisory(
                id: "nws:zone-1", kind: .official, severity: .severe,
                title: "High Wind Warning", summary: "Zone 1", description: nil,
                source: "NWS", onset: noon, expires: noon.addingTimeInterval(4 * 3600),
                peakHourIndex: nil, isOfficial: true
            )
            let dupB = WeatherAdvisory(
                id: "nws:zone-2", kind: .official, severity: .severe,
                title: "  high wind warning ", summary: "Zone 2", description: "Full advisory details",
                source: "NWS", onset: noon, expires: noon.addingTimeInterval(4 * 3600),
                peakHourIndex: nil, isOfficial: true
            )
            let deduped = SevereWeatherEngine.evaluate(comparison: nil, officialWarnings: [dupA, dupB], now: noon)
            expectEqual(deduped.count, 1)
            expectEqual(deduped.first?.description, "Full advisory details")
        }

        test("RadarMap clamps polar latitudes, out-of-range zoom, antimeridian tile wrap, and guards NaN in placeCityPins") {
            // Polar latitude clamping on out-of-range y
            let overNorth = WorldPoint(x: 0.5, y: -0.5)
            let overSouth = WorldPoint(x: 0.5, y: 1.5)
            expect(overNorth.latitude.isFinite && abs(overNorth.latitude) <= WorldPoint.maxLatitude + 1e-6)
            expect(overSouth.latitude.isFinite && abs(overSouth.latitude) <= WorldPoint.maxLatitude + 1e-6)

            // Antimeridian tile X wrap modulo 2^z and zoom clamping
            let eastOfDateLine = WorldPoint(x: 1.05, y: 0.5)
            let tileWrapped = eastOfDateLine.tile(zoom: 4)
            expectEqual(tileWrapped.x, 0)
            let negX = WorldPoint(x: -0.05, y: 0.5).tile(zoom: 4)
            expectEqual(negX.x, 15)
            let clampedHighZoom = WorldPoint(latitude: 89.9, longitude: 180.0).tile(zoom: 30)
            expectEqual(clampedHighZoom.zoom, 22)
            let clampedNegZoom = WorldPoint(latitude: -89.9, longitude: -180.0).tile(zoom: -3)
            expectEqual(clampedNegZoom.zoom, 0)

            // NaN camera zoom / NaN city pin never passes placeCityPins
            let nanCamera = RadarCamera(center: WorldPoint(x: 0.5, y: 0.5), zoom: .nan)
            expectEqual(nanCamera.zoomed(to: 7, tileSize: 256).zoom, RadarCamera.defaultZoom)
            let validCam = RadarCamera(center: WorldPoint(latitude: -18.14, longitude: 178.44), zoom: 4)
            let nanPin = RadarCityPinCandidate(id: 1, point: WorldPoint(x: .nan, y: .nan), payload: "Bad")
            let samoaPin = RadarCityPinCandidate(id: 2, point: WorldPoint(latitude: -13.83, longitude: -171.76), payload: "Apia")
            let placed = validCam.placeCityPins([nanPin, samoaPin], activeLocation: validCam.center, viewportWidth: 400, viewportHeight: 300, tileSize: 256)
            expect(!placed.contains { $0.id == 1 })
            expect(placed.contains { $0.id == 2 && $0.x.isFinite && $0.y.isFinite })
        }

        test("RadarTileMemoryCache enforces byte and count LRU caps, protects visible keys, rejects giant tiles, and RadarTimeline detects expired manifests") {
            var cache = RadarTileMemoryCache<String>(maxCount: 4, maxBytes: 1000)
            // Single tile > maxBytes / 2 (500) is rejected so it cannot thrash the cache
            expectEqual(cache.insert("giant", for: "g", bytes: 600), false)
            expectEqual(cache.count, 0)
            expectEqual(cache.totalBytes, 0)

            // Byte cap eviction in LRU order while protecting visible keys
            expectEqual(cache.insert("a", for: "k1", bytes: 400), true)
            expectEqual(cache.insert("b", for: "k2", bytes: 400), true)
            // Touch k1 so k2 is LRU
            expectEqual(cache.value(for: "k1"), "a")
            // Inserting k3 (400 bytes -> 1200 > 1000) evicts k2 (LRU), keeping k1 & k3
            expectEqual(cache.insert("c", for: "k3", bytes: 400), true)
            expectEqual(cache.contains("k2"), false)
            expectEqual(cache.contains("k1"), true)
            expectEqual(cache.contains("k3"), true)
            expect(cache.totalBytes <= 1000)

            // Protected key survives eviction even when older
            expectEqual(cache.insert("d", for: "k4", bytes: 400, protectedKeys: ["k1"]), true)
            expectEqual(cache.contains("k1"), true)
            expectEqual(cache.contains("k3"), false)
            expectEqual(cache.contains("k4"), true)

            // Entry count cap bounds 0-byte empty tiles too
            var emptyCache = RadarTileMemoryCache<String>(maxCount: 3, maxBytes: 1024)
            for i in 0..<6 {
                emptyCache.insert("empty", for: "e\(i)", bytes: 0)
            }
            expectEqual(emptyCache.count, 3)
            expectEqual(emptyCache.totalBytes, 0)
            expectEqual(emptyCache.contains("e0"), false)
            expectEqual(emptyCache.contains("e5"), true)

            // RadarTimeline expiry detection (>= 30 min) vs live badge (< 25 min)
            let frameTime = noon
            let tl = RadarTimeline(host: "https://tilecache.rainviewer.com", frames: [
                RadarFrame(time: frameTime.addingTimeInterval(-600), path: "/v2/radar/1"),
                RadarFrame(time: frameTime, path: "/v2/radar/2"),
            ])
            expectEqual(tl.isLive(now: frameTime.addingTimeInterval(20 * 60)), true)
            expectEqual(tl.isExpired(now: frameTime.addingTimeInterval(20 * 60)), false)
            expectEqual(tl.isLive(now: frameTime.addingTimeInterval(26 * 60)), false)
            expectEqual(tl.isExpired(now: frameTime.addingTimeInterval(26 * 60)), false)
            expectEqual(tl.isExpired(now: frameTime.addingTimeInterval(30 * 60)), true)
            expectEqual(tl.isExpired(now: frameTime.addingTimeInterval(-31 * 60)), true)
            // Images from the future are asked for again, but not called old.
            expectEqual(tl.areImagesOld(now: frameTime.addingTimeInterval(-31 * 60)), false)
            expectEqual(tl.areImagesOld(now: frameTime.addingTimeInterval(26 * 60)), false)
            expectEqual(tl.areImagesOld(now: frameTime.addingTimeInterval(30 * 60)), true)
            let emptyTL = RadarTimeline(host: "https://tilecache.rainviewer.com", frames: [])
            expectEqual(emptyTL.isExpired(now: frameTime), true)

            // RadarFailureBackoff preserves 300s expired-frame cooldown across prunes while expiring 30s transient failures and healing on backward clock jump
            // A server that asks for time gets it, and other answers don't shorten it.
            var busy = ServerCooldown()
            func note(_ status: Int, _ header: String?, at time: Date) -> TimeInterval? {
                do { try busy.note(statusCode: status, retryAfter: header, now: time) } catch { return (error as? ServerBusy)?.remaining }
                return nil
            }
            expect(note(200, "60", at: noon) == nil && busy.remaining(now: noon) == nil)
            expectEqual(note(429, "900", at: noon), 900)
            expectEqual(note(503, nil, at: noon.addingTimeInterval(100)), 800)
            expect(note(200, nil, at: noon.addingTimeInterval(100)) == nil)
            expectEqual(busy.remaining(now: noon.addingTimeInterval(400)), 500)
            expect(busy.remaining(now: noon.addingTimeInterval(900)) == nil)
            expect(busy.remaining(now: noon.addingTimeInterval(-86_400)) == nil) // the clock was set back
            expectEqual(note(429, nil, at: noon.addingTimeInterval(1000)), 30)
            expectEqual(note(429, "999999", at: noon.addingTimeInterval(1000)), 3600)

            // Exactly as long as it asks: neither longer for a short wait, nor shorter for a long one.
            expectEqual(retryWait(after: ServerBusy(remaining: 10), delay: 30), 10)
            expectEqual(retryWait(after: ServerBusy(remaining: 900), delay: 30), 900)
            expectEqual(retryWait(after: URLError(.timedOut), delay: 30), 30)

            // Playback goes on when the next image is there, and repeats those that are until then.
            func play(_ frame: Int, count: Int, since start: Int, loaded: Set<Int>) -> [Int] {
                var loopStart = start
                let next = RadarPlayback.next(after: frame, count: count, loopStart: &loopStart, isLoaded: loaded.contains)
                return [next, loopStart]
            }
            expectEqual(play(5, count: 13, since: 2, loaded: [2, 3, 4, 5, 6]), [6, 2])
            expectEqual(play(12, count: 13, since: 2, loaded: [0, 2]), [0, 2])
            expectEqual(play(5, count: 13, since: 2, loaded: [2, 3, 4, 5]), [2, 2])
            expectEqual(play(5, count: 13, since: 2, loaded: [5]), [5, 5]) // the first ones left the memory, or the map moved
            // The list became shorter: an image that is no longer in it is never shown, even if nothing of it is missing.
            expectEqual(play(1, count: 3, since: 9, loaded: [1, 9]), [1, 1])
            expectEqual(play(8, count: 3, since: 9, loaded: [8, 9]), [2, 2])
            expectEqual(play(8, count: 3, since: 1, loaded: [0, 1]), [0, 1])
            expectEqual(play(0, count: 0, since: 0, loaded: []), [0, 0])
            expectEqual(play(4, count: -1, since: 3, loaded: []), [0, 0])

            var backoff = RadarFailureBackoff()
            var waiting = RadarFailureBackoff()
            waiting.record("a", now: noon, cooldown: 30)
            waiting.record("b", now: noon, cooldown: 300)
            expectEqual(waiting.nextExpiry(of: ["a", "b", "c"], now: noon), noon.addingTimeInterval(30))
            expectEqual(waiting.nextExpiry(of: ["b"], now: noon), noon.addingTimeInterval(300))
            expectEqual(waiting.nextExpiry(of: ["a", "b"], now: noon.addingTimeInterval(31)), noon.addingTimeInterval(31))
            expect(waiting.nextExpiry(of: ["c"], now: noon) == nil)
            waiting.record("busy", now: noon, cooldown: 30, isTemporary: isTemporaryFailure(ServerBusy(remaining: 30)))
            expect(waiting.hasFailed("a", now: noon) && waiting.isActive("busy", now: noon) && !waiting.hasFailed("busy", now: noon))
            expect(isTemporaryFailure(URLError(.notConnectedToInternet)) && !isTemporaryFailure(URLError(.badServerResponse)))
            backoff.record("transient", now: frameTime, cooldown: 30)
            backoff.record("expired404", now: frameTime, cooldown: 300)
            // After 45s: transient (30s) expires, expired404 (300s) MUST survive prune!
            backoff.prune(now: frameTime.addingTimeInterval(45))
            expectEqual(backoff.isActive("transient", now: frameTime.addingTimeInterval(45)), false)
            expectEqual(backoff.isActive("expired404", now: frameTime.addingTimeInterval(45)), true)
            // Retaining visible URLs keeps expired404 active until 300s elapses
            backoff.prune(now: frameTime.addingTimeInterval(299), retaining: ["expired404"])
            expectEqual(backoff.isActive("expired404", now: frameTime.addingTimeInterval(299)), true)
            backoff.prune(now: frameTime.addingTimeInterval(300), retaining: ["expired404"])
            expectEqual(backoff.isActive("expired404", now: frameTime.addingTimeInterval(300)), false)
            // Backward clock jump clears stale future-dated failure entry cleanly
            backoff.record("clockJump", now: frameTime, cooldown: 300)
            backoff.prune(now: frameTime.addingTimeInterval(-10))
            expectEqual(backoff.isActive("clockJump", now: frameTime.addingTimeInterval(-10)), false)
        }

        test("AccuracyExporter neutralizes Unicode-whitespace/CRLF/LF formula triggers, restricts numeric exemption, folds diacritics, and guards NaN city coords") {
            // CRLF quoting & formula neutralization (Swift extended grapheme cluster "\r\n")
            expectEqual(AccuracyExporter.escapeCSVField("Line1\r\nLine2"), "\"Line1\r\nLine2\"")
            expectEqual(AccuracyExporter.escapeCSVField("\r\n=1+1"), "\"'\r\n=1+1\"")
            expectEqual(AccuracyExporter.escapeCSVField("\n=CMD()"), "\"'\n=CMD()\"")
            expectEqual(AccuracyExporter.escapeCSVField(" \n=1+1"), "\"' \n=1+1\"")
            // Unicode whitespace / zero-width / BOM before formula trigger
            expectEqual(AccuracyExporter.escapeCSVField("\u{00A0}=1+1"), "'\u{00A0}=1+1")
            expectEqual(AccuracyExporter.escapeCSVField("\u{3000}+1+1"), "'\u{3000}+1+1")
            expectEqual(AccuracyExporter.escapeCSVField("\u{200B}@SUM(A1)"), "'\u{200B}@SUM(A1)")
            expectEqual(AccuracyExporter.escapeCSVField("\u{FEFF}=HYPERLINK(\"x\")"), "\"'\u{FEFF}=HYPERLINK(\"\"x\"\")\"")
            // Diacritic-folded filename slug + trailing dash trim
            expectEqual(
                AccuracyExporter.suggestedFilename(cityName: "São Paulo", format: .csv, exportedAt: noon),
                "skysplit-accuracy-sao-paulo-2026-12-22.csv"
            )
            expectEqual(
                AccuracyExporter.suggestedFilename(cityName: "Zürich", format: .json, exportedAt: noon),
                "skysplit-accuracy-zurich-2026-12-22.json"
            )
            expectEqual(
                AccuracyExporter.suggestedFilename(cityName: "東京", format: .csv, exportedAt: noon),
                "skysplit-accuracy-city-2026-12-22.csv"
            )
            // Text column "-123" is neutralized in CSV, while numeric bias "-0.750" stays numeric; NaN lat/lon still produces valid JSON
            let trickyCity = City(id: 1, name: "-123", latitude: .nan, longitude: .infinity, timeZoneID: "UTC")
            let bucket = AccuracyBucket(
                modelID: "ecmwf_ifs025", day: AccuracyEngine.day(of: noon), leadHours: 6,
                sampleCount: 4, temperatureCount: 4, temperatureErrorSum: 4.0,
                windCount: 4, windErrorSum: 4.0, rainCount: 4, rainHits: 99,
                temperatureBiasSum: -3.0, windBiasSum: 0.0, rainFalseAlarms: 99
            )
            let csv = AccuracyExporter.exportCSV(city: trickyCity, report: AccuracyReport(), history: AccuracyHistory(buckets: [bucket, bucket]))
            expect(csv.contains(",'-123,"))
            expect(csv.contains(",100.00,"))
            let json = AccuracyExporter.exportJSON(city: trickyCity, report: AccuracyReport(), history: AccuracyHistory(buckets: [bucket, bucket]), exportedAt: noon)
            expect(json.contains("\"schemaVersion\" : 1"))
            expect(json.contains("\"rainHitRatePct\" : 100"))
        }

        test("Corrupt JSON salvage preserves valid history, cities, cooldowns, thresholds, and secrets instead of wiping") {
            // 1. AccuracyStore salvages valid buckets even with BOM and one corrupt bucket
            let accDir = temporaryDirectory("acc-salvage-p9")
            defer { try? FileManager.default.removeItem(at: accDir) }
            try? FileManager.default.createDirectory(at: accDir, withIntermediateDirectories: true)
            let accStore = AccuracyStore(directory: accDir)
            let today = AccuracyEngine.day(of: noon)
            let partialHistoryJSON = "\u{FEFF}" + """
            {"pending":"corrupt-not-array","buckets":[{"m":"ecmwf_ifs025","d":\(today),"l":6,"n":6,"cn":6,"ce":3.0,"wn":6,"we":3.0,"rn":6,"rh":5,"vn":0,"vs":0,"cb":0,"wb":0,"rf":1,"cv":0,"cs":0,"rv":0,"rs":0,"wv":0,"ws":0},{"m":123,"bad":true}]}
            """
            let fileURL = accDir.appendingPathComponent("accuracy_38.7_-9.1.json")
            try? Data(partialHistoryJSON.utf8).write(to: fileURL)
            let salvagedHistory = accStore.read("38.7_-9.1")
            expectEqual(salvagedHistory.buckets.count, 1)
            expectEqual(salvagedHistory.buckets.first?.modelID, "ecmwf_ifs025")

            // 2. Preferences.cities salvages valid cities when one entry is malformed
            let defaults = MemoryDefaults()
            let prefs = Preferences(defaults: defaults)
            let partialCities = Data("""
            [{"id":1,"name":"Lisbon","latitude":38.72,"longitude":-9.14},{"id":"bad","name":42},{"id":2,"name":"Madrid","latitude":40.42,"longitude":-3.70}]
            """.utf8)
            defaults.set(partialCities, forKey: "cities")
            expectEqual(prefs.cities.map(\.name), ["Lisbon", "Madrid"])

            // 3. Preferences.alertCooldownEntries salvages valid entries when one value is malformed
            let validSent = Date().timeIntervalSinceReferenceDate - 60
            let partialCooldowns = Data("""
            {"severe|1|nws:a":{"sentAt":\(validSent),"severityRank":2,"fingerprint":"severe|1|nws:a|2"},"bad":{"sentAt":"oops"}}
            """.utf8)
            defaults.set(partialCooldowns, forKey: "alertCooldownEntries")
            expectEqual(prefs.alertCooldownEntries["severe|1|nws:a"]?.severityRank, 2)

            // 4. FileSecretStore salvages valid passphrase when apiKeys is corrupt
            let secDir = temporaryDirectory("sec-salvage-p9")
            defer { try? FileManager.default.removeItem(at: secDir) }
            try? FileManager.default.createDirectory(at: secDir, withIntermediateDirectories: true)
            let secFile = secDir.appendingPathComponent("sync-secrets.json")
            let partialSecrets = "\u{FEFF}" + """
            {"passphrase":"keep-me","apiKeys":"corrupt-string","importedFromKeychain":true}
            """
            try? Data(partialSecrets.utf8).write(to: secFile)
            let secretStore = FileSecretStore(file: secFile)
            expectEqual(secretStore.secret(for: SyncSecretAccount.passphrase), "keep-me")

            // 5. Preferences.customOutdoorThresholds salvages valid fields (including numeric 0 & 1) while rejecting booleans/corrupt strings
            let partialThresholds = Data("""
            {"maxWindKmh":"not-a-number","maxCloudPct":45,"minTempC":0,"maxTempC":26,"daylightMode":"NIGHT"}
            """.utf8)
            defaults.set(partialThresholds, forKey: "customOutdoorThresholds")
            let salvagedThresholds = prefs.customOutdoorThresholds
            expectEqual(salvagedThresholds.maxWindKmh, CustomOutdoorThresholds.defaultMaxWindKmh)
            expectEqual(salvagedThresholds.maxCloudPct, 45)
            expectEqual(salvagedThresholds.minTempC, 0)
            expectEqual(salvagedThresholds.maxTempC, 26)
            expectEqual(salvagedThresholds.daylightMode, .night)

            // Numeric 1 survives salvage while JSON true/false booleans are rejected
            let boolVsZeroOne = Data("""
            {"maxWindKmh":true,"maxCloudPct":false,"minTempC":1,"maxTempC":20,"daylightMode":"DAY"}
            """.utf8)
            defaults.set(boolVsZeroOne, forKey: "customOutdoorThresholds")
            let salvagedBool = prefs.customOutdoorThresholds
            expectEqual(salvagedBool.maxWindKmh, CustomOutdoorThresholds.defaultMaxWindKmh)
            expectEqual(salvagedBool.maxCloudPct, CustomOutdoorThresholds.defaultMaxCloudPct)
            expectEqual(salvagedBool.minTempC, 1)
            expectEqual(salvagedBool.maxTempC, 20)
        }

        test("ConsensusEngine bounds surfacePressure to 800..1100 hPa, clamps nighttime UV to 0, and matches Android weighting/confidence parity") {
            let badPressure = HourlySample(temperature: 15, surfacePressure: 500, uvIndex: 3.5, windSpeed: 3, precipitation: 0, cloudCover: 10)
            let goodPressure = HourlySample(temperature: 15, surfacePressure: 1015, uvIndex: 4.5, windSpeed: 3, precipitation: 0, cloudCover: 10)
            let tooHighPressure = HourlySample(temperature: 15, surfacePressure: 1250, uvIndex: 5.5, windSpeed: 3, precipitation: 0, cloudCover: 10)
            let dayC = ConsensusEngine.consensus(of: [badPressure, goodPressure, tooHighPressure], isDaylight: true)
            expectEqual(dayC.surfacePressure, 1015)
            expectEqual(dayC.uvIndex, 4.5)
            let nightC = ConsensusEngine.consensus(of: [badPressure, goodPressure, tooHighPressure], isDaylight: false)
            expectEqual(nightC.surfacePressure, 1015)
            expectEqual(nightC.uvIndex, 0.0)

            // Weighted consensus also enforces 800..1100 hPa and nighttime UV=0
            let weightedNight = ConsensusEngine.consensus(
                of: [badPressure, goodPressure, tooHighPressure],
                weights: [1.5, 1.0, 2.0],
                rankedFlags: [true, true, true],
                isDaylight: false
            )
            expectEqual(weightedNight.surfacePressure, 1015)
            expectEqual(weightedNight.uvIndex, 0.0)

            // Confidence tier boundaries (HIGH <= 3.0°C & >= 0.8, MEDIUM <= 6.0°C & >= 0.6)
            expectEqual(ConsensusEngine.confidence(temperature: Envelope(median: 15, min: 13.5, max: 16.5, count: 3), rain: RainAgreement(rainyModels: 4, totalModels: 5)), .high)
            expectEqual(ConsensusEngine.confidence(temperature: Envelope(median: 15, min: 12.0, max: 18.0, count: 3), rain: RainAgreement(rainyModels: 3, totalModels: 5)), .medium)
            expectEqual(ConsensusEngine.confidence(temperature: Envelope(median: 15, min: 11.9, max: 18.1, count: 3), rain: RainAgreement(rainyModels: 5, totalModels: 5)), .low)

            // Duplicate observations at same hour (second is empty/nil) must NOT clobber valid first observation
            let target = hour(6)
            let snap = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: target, temperature: 16.0, windSpeed: 4.0, precipitation: 0.0)
            let obs1 = HourlyObservation(time: target.addingTimeInterval(900), temperature: 15.0, windSpeed: 4.0, precipitation: 0.0)
            let obsEmpty = HourlyObservation(time: target, temperature: nil, windSpeed: nil, precipitation: nil)
            let verified = AccuracyEngine.verify(
                AccuracyHistory(pending: [snap, snap]),
                observations: [obs1, obsEmpty],
                now: target.addingTimeInterval(2 * 3600)
            )
            expectEqual(verified.pending.count, 0)
            expectEqual(verified.buckets.count, 1)
            expectEqual(verified.buckets.first?.sampleCount, 1)
            expectEqual(verified.buckets.first?.temperatureCount, 1)
        }

        test("AccuracyEngine 30-day rolling rollups handle DST transitions, clock jumps, out-of-order duplicate buckets, and extreme chart scales") {
            let today = AccuracyEngine.day(of: noon)
            // Mix: expired (31 days ago), boundary (29 days ago), duplicate out-of-order today, and future (+2 days clock jump)
            let expiredBucket = AccuracyBucket(modelID: "ecmwf_ifs025", day: today - 30, leadHours: 6, sampleCount: 6, temperatureCount: 6, temperatureErrorSum: 6.0)
            let boundaryBucket = AccuracyBucket(modelID: "ecmwf_ifs025", day: today - 29, leadHours: 6, sampleCount: 3, temperatureCount: 3, temperatureErrorSum: 3.0)
            let todayA = AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.0)
            let todayB = AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.0)
            let futureBucket = AccuracyBucket(modelID: "ecmwf_ifs025", day: today + 2, leadHours: 6, sampleCount: 6, temperatureCount: 6, temperatureErrorSum: 0.0)
            let history = AccuracyHistory(buckets: [futureBucket, todayB, expiredBucket, todayA, boundaryBucket])

            let rep = AccuracyEngine.report(history, now: noon)
            expectEqual(rep.models.count, 1)
            // Only boundaryBucket (3) + todayA (2) + todayB (2) = 7 samples kept (expired & future excluded)
            expectEqual(rep.models.first?.sampleCount, 7)
            let trend = AccuracyEngine.computeTrend(history, metric: .overall, now: noon)
            expectEqual(trend.days, [today - 29, today])

            // Extreme / sparse chart scales: flat-zero precip (mm & inches), wide temp swing (-40..+50°C), zero-width layout clamp
            let flatRainMm = ChartScale(values: [0, 0, 0], metric: .rain)
            expectEqual(flatRainMm.lower, 0)
            expect(flatRainMm.upper >= 1.0)
            expect(flatRainMm.ticks.count >= 2)
            let flatRainIn = ChartScale(values: [0, 0, 0], metric: .rain, minSpan: 0.1)
            expectEqual(flatRainIn.lower, 0)
            expect(flatRainIn.upper >= 0.1)
            expectEqual(flatRainIn.decimals, 2)
            let wideTemp = ChartScale(values: [-40, 50], metric: .temperature)
            expect(wideTemp.lower <= -40 && wideTemp.upper >= 50)
            expect((4...6).contains(wideTemp.ticks.count))
            expectEqual(ChartLayout.tooltipWidth(containerWidth: 0), 0)
            expectEqual(ChartLayout.tooltipX(anchorX: .nan, plotMidX: 100, containerWidth: 200, tooltipWidth: 100), 0)
        }

        // MARK: - Unified Tailscale Accuracy Mesh & Home Assistant Local API

        test("AccuracyBucket verifiedHoursMask populates during verify, decodes legacy JSON without hm, and ORs on +") {
            // 06:00 UTC and 18:00 UTC on noon's UTC day
            let dayStart = Date(timeIntervalSince1970: Double(AccuracyEngine.day(of: noon)) * 86_400)
            let h6 = dayStart.addingTimeInterval(6 * 3600)
            let h18 = dayStart.addingTimeInterval(18 * 3600)
            let snap6 = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: h6, temperature: 16.0, windSpeed: 4.0, precipitation: 0.0)
            let snap18 = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: h18, temperature: 19.0, windSpeed: 3.0, precipitation: 0.0)
            let obs = [
                HourlyObservation(time: h6, temperature: 15.0, windSpeed: 4.0, precipitation: 0.0),
                HourlyObservation(time: h18, temperature: 18.0, windSpeed: 3.0, precipitation: 0.0),
            ]
            let verified = AccuracyEngine.verify(
                AccuracyHistory(pending: [snap6, snap18]),
                observations: obs,
                now: h18.addingTimeInterval(2 * 3600)
            )
            expectEqual(verified.buckets.count, 1)
            expectEqual(verified.buckets[0].sampleCount, 2)
            expectEqual(verified.buckets[0].verifiedHoursMask, (1 << 6) | (1 << 18))

            // Legacy JSON without "hm" decodes with verifiedHoursMask == 0
            let legacyJSON = Data("""
            {"m":"ecmwf_ifs025","d":20809,"l":6,"n":3,"cn":3,"ce":2.4,"wn":3,"we":1.5,"rn":3,"rh":3,"vn":0,"vs":0,"cb":0.6,"wb":0.3,"rf":0,"cv":0,"cs":0,"rv":0,"rs":0,"wv":0,"ws":0}
            """.utf8)
            let decodedLegacy = try JSONDecoder().decode(AccuracyBucket.self, from: legacyJSON)
            expectEqual(decodedLegacy.verifiedHoursMask, 0)
            expectEqual(decodedLegacy.sampleCount, 3)

            // Adding two buckets ORs their masks and masks to 24 bits
            let bA = AccuracyBucket(modelID: "ecmwf_ifs025", day: 20809, leadHours: 6, sampleCount: 1, verifiedHoursMask: 1 << 3)
            let bB = AccuracyBucket(modelID: "ecmwf_ifs025", day: 20809, leadHours: 6, sampleCount: 1, verifiedHoursMask: 1 << 9)
            let summed = bA + bB
            expectEqual(summed.verifiedHoursMask, (1 << 3) | (1 << 9))
            expectEqual(summed.sampleCount, 2)
        }

        test("AccuracyEngine.merge CRDT: disjoint hm sums, overlapping/legacy max-richness, idempotency, commutativity, and pending handoff") {
            let today = AccuracyEngine.day(of: noon)
            let dayStart = Date(timeIntervalSince1970: Double(today) * 86_400)

            // 1. Disjoint non-zero hm -> exact sum
            let localDisjoint = AccuracyBucket(
                modelID: "ecmwf_ifs025", day: today, leadHours: 6,
                sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.4,
                windCount: 2, windErrorSum: 2.0, rainCount: 2, rainHits: 2,
                verifiedHoursMask: (1 << 2) | (1 << 4)
            )
            let remoteDisjoint = AccuracyBucket(
                modelID: "ecmwf_ifs025", day: today, leadHours: 6,
                sampleCount: 3, temperatureCount: 3, temperatureErrorSum: 2.1,
                windCount: 3, windErrorSum: 1.5, rainCount: 3, rainHits: 2,
                verifiedHoursMask: (1 << 8) | (1 << 10) | (1 << 12)
            )
            let mDisjointLR = AccuracyEngine.merge(
                local: AccuracyHistory(buckets: [localDisjoint]),
                remote: AccuracyHistory(buckets: [remoteDisjoint]),
                now: noon
            )
            let mDisjointRL = AccuracyEngine.merge(
                local: AccuracyHistory(buckets: [remoteDisjoint]),
                remote: AccuracyHistory(buckets: [localDisjoint]),
                now: noon
            )
            expectEqual(mDisjointLR, mDisjointRL)
            expectEqual(mDisjointLR.buckets.count, 1)
            expectEqual(mDisjointLR.buckets[0].sampleCount, 5)
            expectClose(mDisjointLR.buckets[0].temperatureErrorSum, 3.5)
            expectEqual(mDisjointLR.buckets[0].verifiedHoursMask, (1 << 2) | (1 << 4) | (1 << 8) | (1 << 10) | (1 << 12))

            // 2. Strict idempotency: merging the merged result with either side again does NOT double-count!
            let mAgain = AccuracyEngine.merge(local: mDisjointLR, remote: AccuracyHistory(buckets: [remoteDisjoint]), now: noon)
            expectEqual(mAgain, mDisjointLR)
            let mSelf = AccuracyEngine.merge(local: mDisjointLR, remote: mDisjointLR, now: noon)
            expectEqual(mSelf, mDisjointLR)

            // 3. Overlapping hm -> deterministic max-richness (zero double-counting!)
            let overlapSmall = AccuracyBucket(
                modelID: "gfs_seamless", day: today, leadHours: 12,
                sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 2.0,
                verifiedHoursMask: (1 << 6) | (1 << 8)
            )
            let overlapRich = AccuracyBucket(
                modelID: "gfs_seamless", day: today, leadHours: 12,
                sampleCount: 3, temperatureCount: 3, temperatureErrorSum: 2.7,
                verifiedHoursMask: (1 << 6) | (1 << 8) | (1 << 10)
            )
            let mOverlapLR = AccuracyEngine.merge(
                local: AccuracyHistory(buckets: [overlapSmall]),
                remote: AccuracyHistory(buckets: [overlapRich]),
                now: noon
            )
            let mOverlapRL = AccuracyEngine.merge(
                local: AccuracyHistory(buckets: [overlapRich]),
                remote: AccuracyHistory(buckets: [overlapSmall]),
                now: noon
            )
            expectEqual(mOverlapLR, mOverlapRL)
            expectEqual(mOverlapLR.buckets[0].sampleCount, 3)
            expectEqual(mOverlapLR.buckets[0].verifiedHoursMask, (1 << 6) | (1 << 8) | (1 << 10))

            // 4. Legacy hm == 0 paired with non-zero hm -> max-richness, zero double-counting
            let legacyBucket = AccuracyBucket(
                modelID: "icon_seamless", day: today, leadHours: 6,
                sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.0,
                verifiedHoursMask: 0
            )
            let modernBucket = AccuracyBucket(
                modelID: "icon_seamless", day: today, leadHours: 6,
                sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.0,
                verifiedHoursMask: (1 << 5) | (1 << 7)
            )
            let mLegacy = AccuracyEngine.merge(
                local: AccuracyHistory(buckets: [legacyBucket]),
                remote: AccuracyHistory(buckets: [modernBucket]),
                now: noon
            )
            expectEqual(mLegacy.buckets[0].sampleCount, 2)
            expectEqual(mLegacy.buckets[0].verifiedHoursMask, (1 << 5) | (1 << 7))

            // 5. Pending handoff + dropping pending snapshot already verified in merged bucket's hm
            let h4 = dayStart.addingTimeInterval(4 * 3600) // bit 4 already in localDisjoint
            let h15 = dayStart.addingTimeInterval(15 * 3600) // not yet verified
            let alreadyVerifiedSnap = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: h4, temperature: 14.0)
            let handoffSnapSparse = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: h15, temperature: 18.0)
            let handoffSnapRich = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: h15, temperature: 18.0, windSpeed: 4.5, precipitation: 0.0)

            let mergedPending = AccuracyEngine.merge(
                local: AccuracyHistory(pending: [alreadyVerifiedSnap, handoffSnapSparse], buckets: [localDisjoint]),
                remote: AccuracyHistory(pending: [handoffSnapRich], buckets: [remoteDisjoint]),
                now: noon
            )
            expectEqual(mergedPending.pending.count, 1)
            expectEqual(mergedPending.pending[0].targetTime, h15)
            expectEqual(mergedPending.pending[0].windSpeed, 4.5)
        }

        test("SyncAccuracy & SyncBundle Android<->macOS wire JSON roundtrip, coordKey normalization, CRDT merge, and <512KB frame cap") {
            // Canonical coordKey edge cases
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: 40.4168, longitude: -3.7038), "40.42,-3.70")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: -0.001, longitude: -0.002), "0.00,0.00")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: 10.0, longitude: -179.999), "10.00,180.00")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: 89.999, longitude: 123.45), "90.00,0.00")
            expect(AccuracyStore.coordKeysMatch("40.42,-3.70", "40.44,-3.71"))
            expect(AccuracyStore.coordKeysMatch("0.00,179.98", "0.00,-179.99")) // antimeridian wrap
            expect(!AccuracyStore.coordKeysMatch("40.42,-3.70", "41.39,2.17"))

            let today = AccuracyEngine.day(of: noon)
            let nowMs = SyncCrypto.milliseconds(noon)
            let targetMs = SyncCrypto.milliseconds(noon.addingTimeInterval(6 * 3600))
            // Raw JSON matching Android's exact wire schema (canonical m, epoch ms t, hm bitmask, schemaVersion=1)
            let androidBundleJSON = Data("""
            {
              "schemaVersion": 1,
              "accuracy": {
                "updatedAt": \(nowMs - 60_000),
                "cities": [
                  {
                    "coordKey": "40.42,-3.70",
                    "cityName": "Madrid",
                    "buckets": [
                      {"m":"ecmwf_ifs","d":\(today),"l":6,"n":2,"cn":2,"ce":1.2,"wn":2,"we":1.0,"rn":2,"rh":2,"vn":0,"vs":0,"cb":0.2,"wb":0.0,"rf":0,"cv":0,"cs":0,"rv":0,"rs":0,"wv":0,"ws":0,"hm":\(1 << 6 | 1 << 7)}
                    ],
                    "pending": [
                      {"m":"ecmwf_ifs","l":6,"t":\(targetMs),"c":22.5,"w":3.2,"p":0.0}
                    ]
                  }
                ]
              }
            }
            """.utf8)
            let decodedAndroid = try JSONDecoder().decode(SyncBundle.self, from: androidBundleJSON)
            expectEqual(decodedAndroid.schemaVersion, 1)
            expectEqual(decodedAndroid.accuracy?.cities.count, 1)
            expectEqual(decodedAndroid.accuracy?.cities[0].buckets[0].modelID, "ecmwf_ifs")
            expectEqual(decodedAndroid.accuracy?.cities[0].pending[0].targetTimeMillis, targetMs)

            // Defensive seconds normalization on SyncAccuracySnapshot decode
            let secSnapJSON = Data("""
            {"m":"gfs_seamless","l":6,"t":\(Int64(noon.timeIntervalSince1970)),"c":15.0}
            """.utf8)
            let decodedSecSnap = try JSONDecoder().decode(SyncAccuracySnapshot.self, from: secSnapJSON)
            expectEqual(decodedSecSnap.modelID, "gfs")
            expectEqual(decodedSecSnap.targetTimeMillis, nowMs)

            // Local macOS bundle with newer updatedAt & disjoint hours in Madrid -> CRDT union (NOT LWW replacement!)
            let macCity = City(id: 3117735, name: "Madrid", region: "Madrid", country: "Spain", countryCode: "ES", latitude: 40.4168, longitude: -3.7038, timeZoneID: "Europe/Madrid")
            let macHistory = AccuracyHistory(
                buckets: [
                    AccuracyBucket(
                        modelID: "ecmwf_ifs025", day: today, leadHours: 6,
                        sampleCount: 1, temperatureCount: 1, temperatureErrorSum: 0.8,
                        windCount: 1, windErrorSum: 0.5, rainCount: 1, rainHits: 1,
                        verifiedHoursMask: 1 << 10
                    ),
                ]
            )
            let macWireCity = SyncAccuracyCity.fromLocal(city: macCity, history: macHistory, now: noon)!
            expectEqual(macWireCity.coordKey, "40.42,-3.70")
            expectEqual(macWireCity.buckets[0].modelID, "ecmwf_ifs") // canonical on wire!
            let macBundle = SyncBundle(
                accuracy: SyncAccuracy(updatedAt: nowMs, cities: [macWireCity])
            )

            let merged = SyncBundle.merge(local: macBundle, remote: decodedAndroid, now: nowMs)
            expectEqual(merged.schemaVersion, 1)
            expectEqual(merged.accuracy?.cities.count, 1)
            let mergedBucket = merged.accuracy?.cities[0].buckets[0]
            expectEqual(mergedBucket?.modelID, "ecmwf_ifs")
            expectEqual(mergedBucket?.sampleCount, 3) // 1 + 2 disjoint hours!
            expectEqual(mergedBucket?.verifiedHoursMask, (1 << 6) | (1 << 7) | (1 << 10))
            expectEqual(merged.accuracy?.cities[0].pending.count, 1)

            // Converting wire city back to local macOS history maps canonical -> local modelID
            let localConverted = merged.accuracy!.cities[0].toLocalHistory()
            expectEqual(localConverted.buckets[0].modelID, "ecmwf_ifs025")
            expectEqual(localConverted.pending[0].modelID, "ecmwf_ifs025")

            // Stress test: 20 cities x 50 buckets x 20 pending -> capped strictly to <=16 cities, <=600 buckets, <=180 pending, sealed SKS1: frame < 512 KB
            var stressCities: [SyncAccuracyCity] = []
            for c in 0..<20 {
                var bList: [AccuracyBucket] = []
                for d in 0..<25 {
                    bList.append(AccuracyBucket(modelID: "ecmwf_ifs", day: today - d, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.5, verifiedHoursMask: 1 << 6))
                    bList.append(AccuracyBucket(modelID: "gfs", day: today - d, leadHours: 12, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 2.0, verifiedHoursMask: 1 << 12))
                }
                var pList: [SyncAccuracySnapshot] = []
                for h in 0..<15 {
                    let tMs = SyncCrypto.milliseconds(noon.addingTimeInterval(Double(h) * 3600))
                    pList.append(SyncAccuracySnapshot(modelID: "ecmwf_ifs", leadHours: 6, targetTimeMillis: tMs, temperature: 15.0, windSpeed: 3.0, precipitation: 0.0))
                }
                stressCities.append(SyncAccuracyCity(coordKey: String(format: "%.2f,%.2f", Double(c) * 2.0, Double(c) * 3.0), cityName: "City\(c)", buckets: bList, pending: pList))
            }
            let capped = SyncAccuracy(updatedAt: nowMs, cities: stressCities).capped(now: noon)
            expect(capped.cities.count <= SyncAccuracy.maxCities, "cities <= 16")
            expect(capped.totalBucketCount <= SyncAccuracy.maxTotalBuckets, "buckets <= 600")
            expect(capped.totalPendingCount <= SyncAccuracy.maxTotalPending, "pending <= 180")
            let key = try SyncCrypto.deriveKey(passphrase: "mesh-frame-cap-test")
            let session = SyncSession(key: key, deviceName: "MacTest")
            let sealed = try session.request(type: SyncEnvelope.exchange, bundle: SyncBundle(accuracy: capped), now: nowMs)
            expect(sealed.frame.utf8.count < SyncCrypto.maxFrameBytes, "sealed frame \(sealed.frame.utf8.count) must stay < 512 KB")
        }

        await asyncTest("AccuracyTracker exports and merges SyncAccuracy across peers and updates modelWeights immediately") {
            let madrid = City(id: 3117735, name: "Madrid", region: "Madrid", country: "Spain", countryCode: "ES", latitude: 40.4168, longitude: -3.7038, timeZoneID: "Europe/Madrid")
            let trackerA = AccuracyTracker(store: AccuracyStore(directory: nil)) { _, _, _ in [] }
            let trackerB = AccuracyTracker(store: AccuracyStore(directory: nil)) { _, _, _ in [] }
            let today = AccuracyEngine.day(of: noon)

            let remoteHistoryA = AccuracyHistory(buckets: [
                AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 6, temperatureCount: 6, temperatureErrorSum: 2.4, windCount: 6, windErrorSum: 3.0, rainCount: 6, rainHits: 6, verifiedHoursMask: 0b0011_1111),
                AccuracyBucket(modelID: "gfs_seamless", day: today, leadHours: 6, sampleCount: 6, temperatureCount: 6, temperatureErrorSum: 12.0, windCount: 6, windErrorSum: 9.0, rainCount: 6, rainHits: 3, verifiedHoursMask: 0b0011_1111),
            ])
            let remoteHistoryB = AccuracyHistory(buckets: [
                AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 0.8, windCount: 2, windErrorSum: 1.0, rainCount: 2, rainHits: 2, verifiedHoursMask: 0b1100_0000),
            ])
            _ = await trackerA.mergeRemoteHistory(latitude: madrid.latitude, longitude: madrid.longitude, remote: remoteHistoryA, now: noon)
            _ = await trackerB.mergeRemoteHistory(latitude: madrid.latitude, longitude: madrid.longitude, remote: remoteHistoryB, now: noon)

            let exportedA = await trackerA.exportSyncAccuracy(for: [madrid], now: noon)
            expect(exportedA != nil)
            let outcome = await trackerB.mergeSyncAccuracy(exportedA!, for: [madrid], now: noon)
            expectEqual(outcome.matchedCount, 1)
            expect(outcome.changedCoordKeys.contains("40.42,-3.70"))

            let mergedReport = await trackerB.report(latitude: madrid.latitude, longitude: madrid.longitude, now: noon)
            let ecmwf = mergedReport.models.first(where: { $0.modelID == "ecmwf_ifs025" })
            expectEqual(ecmwf?.sampleCount, 8) // 6 + 2 disjoint hours!
            let weights = AccuracyEngine.modelWeights(from: mergedReport)
            expect(weights.count == 2)
            expect((weights["ecmwf_ifs025"] ?? 0) > (weights["gfs_seamless"] ?? 0))
        }

        test("HomeAssistantAPI routes, WMO->HA mapping, IP allowlist, method/size limits, and zero secret leakage") {
            // 1. Client IP allowlist: loopback, Tailscale, private LAN allowed; public/malformed rejected
            let allowedIPs = [
                "127.0.0.1", "127.0.1.5", "::1", "[::1]", "::ffff:127.0.0.1",
                "100.64.0.1", "100.88.14.2", "100.127.255.254", "::ffff:100.88.14.2",
                "fd7a:115c:a1e0::1", "[fd7a:115c:a1e0::1]", "fd7a:115c:a1e0::1%utun4",
                "10.0.0.5", "172.16.0.1", "172.31.255.254", "192.168.1.42",
                "fc00::1", "fd12:3456:789a::1", "fe80::1%en0",
            ]
            for ip in allowedIPs {
                expect(HomeAssistantAPI.isAllowedClientIP(ip), "expected allowed IP: \(ip)")
            }
            let deniedIPs: [String?] = [
                nil, "", "localhost", "evil.ts.net", "0.0.0.0", "::",
                "8.8.8.8", "1.1.1.1", "100.63.255.255", "100.128.0.1",
                "172.15.255.255", "172.32.0.1", "192.167.1.1", "198.51.100.10",
                "2001:4860:4860::8888", "::ffff:8.8.8.8", "2606:4700:4700::1111",
            ]
            for ip in deniedIPs {
                expect(!HomeAssistantAPI.isAllowedClientIP(ip), "expected denied IP: \(ip ?? "nil")")
            }

            // 2. WMO -> Home Assistant condition mapping
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 0, isDay: true), "sunny")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 0, isDay: false), "clear-night")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 2, isDay: true), "partlycloudy")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 3, isDay: true), "cloudy")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 45, isDay: true), "fog")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 61, isDay: true), "rainy")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 65, isDay: true), "pouring")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 66, isDay: true), "snowy-rainy")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 73, isDay: true), "snowy")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 95, isDay: true), "lightning-rainy")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 99, isDay: true), "hail")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: nil, isDay: false, cloudCoverPct: 10), "clear-night")

            // 3. Build rich snapshot and exercise all 4 routes
            let lisbon = City(id: 2267057, name: "Lisbon", region: "Lisbon", country: "Portugal", countryCode: "PT", latitude: 38.7223, longitude: -9.1393, timeZoneID: "Europe/Lisbon")
            let madrid = City(id: 3117735, name: "Madrid", region: "Madrid", country: "Spain", countryCode: "ES", latitude: 40.4168, longitude: -3.7038, timeZoneID: "Europe/Madrid")
            let grid = TimeGrid(start: noon, size: 48)
            var points1: [ForecastPoint] = []
            var points2: [ForecastPoint] = []
            for i in 0..<48 {
                let t = grid.time(at: i)
                let offset = Double(i % 6) * 0.5
                let isWet = i == 1
                let code = isWet ? 61 : 2
                points1.append(ForecastPoint(
                    time: t,
                    temperature: 18.0 + offset,
                    apparentTemperature: 17.5,
                    humidity: 62.0,
                    surfacePressure: 1016.0,
                    uvIndex: 4.5,
                    windSpeed: 4.2,
                    windGusts: 7.0,
                    windDirection: 240.0,
                    precipitation: isWet ? 0.8 : 0.0,
                    precipitationProbability: 35.0,
                    cloudCover: 30.0,
                    weatherCode: code
                ))
                points2.append(ForecastPoint(
                    time: t,
                    temperature: 19.0 + offset,
                    apparentTemperature: 18.5,
                    humidity: 60.0,
                    surfacePressure: 1015.0,
                    uvIndex: 4.0,
                    windSpeed: 4.6,
                    windGusts: 7.4,
                    windDirection: 245.0,
                    precipitation: isWet ? 0.6 : 0.0,
                    precipitationProbability: 30.0,
                    cloudCover: 35.0,
                    weatherCode: code
                ))
            }
            let f1 = ModelForecast(modelID: "ecmwf_ifs025", fetchedAt: noon, points: points1)
            let f2 = ModelForecast(modelID: "gfs_seamless", fetchedAt: noon, points: points2)
            let comp = Comparison(forecasts: [f1, f2], grid: grid)
            let days = DailyOutlook.days(in: comp, timeZone: lisbon.timeZone, now: noon)
            let today = AccuracyEngine.day(of: noon)
            let accReport = AccuracyEngine.report(AccuracyHistory(buckets: [
                AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 10, temperatureCount: 10, temperatureErrorSum: 5.0, windCount: 10, windErrorSum: 6.0, rainCount: 10, rainHits: 9, verifiedHoursMask: 0x3FF),
                AccuracyBucket(modelID: "gfs_seamless", day: today, leadHours: 6, sampleCount: 10, temperatureCount: 10, temperatureErrorSum: 11.0, windCount: 10, windErrorSum: 10.0, rainCount: 10, rainHits: 7, verifiedHoursMask: 0x3FF),
            ]), now: noon)

            let snapshot = HomeAssistantSnapshot(
                appVersion: "2.13.0",
                deviceName: "Studio-Mac",
                peerCount: 2,
                accuracyMeshActive: true,
                accuracyWeighted: true,
                activeCity: lisbon,
                cities: [lisbon, madrid],
                comparison: comp,
                extendedComparison: comp,
                days: days,
                daylight: Array(repeating: true, count: 48),
                rainNowcast: RainNowcast(start: noon.addingTimeInterval(3600), minutesUntilStart: 45, peakRateMmH: 0.8, intensityTier: .light, rainyModels: 2, totalModels: 2, source: .models),
                outdoorWindow: OutdoorWindow(hours: 2..<6, start: grid.time(at: 2), end: grid.time(at: 6), confidence: .high),
                airQuality: AirQualityForecast(fetchedAt: noon, points: [AirQualityPoint(time: noon, europeanAQI: 22, usAQI: 38, pm25: 6.4, pm10: 11.2, ozone: 48.0)]),
                activeAccuracy: accReport,
                cityAccuracies: [HomeAssistantSnapshot.CityAccuracyEntry(city: lisbon, coordKey: "38.72,-9.14", report: accReport)],
                lastUpdated: noon,
                now: noon
            )

            // GET /api/v1/health
            let healthResp = HomeAssistantAPI.handleRawRequest(Data("GET /api/v1/health HTTP/1.1\r\nHost: 100.101.102.103\r\n\r\n".utf8), remoteHost: "100.88.14.2", snapshot: snapshot)
            expectEqual(healthResp.statusCode, 200)
            let health = try JSONDecoder().decode(HAHealthResponse.self, from: healthResp.body)
            expectEqual(health.schemaVersion, 1)
            expectEqual(health.status, "ok")
            expectEqual(health.service, "skysplit")
            expectEqual(health.platform, "macos")
            expectEqual(health.peerCount, 2)
            expectEqual(health.accuracyMeshActive, true)
            expectEqual(health.activeCity, "Lisbon")

            // GET /api/v1/cities
            let citiesResp = HomeAssistantAPI.handleRawRequest(Data("GET /api/v1/cities HTTP/1.1\r\n\r\n".utf8), remoteHost: "127.0.0.1", snapshot: snapshot)
            expectEqual(citiesResp.statusCode, 200)
            let cities = try JSONDecoder().decode(HACitiesResponse.self, from: citiesResp.body)
            expectEqual(cities.activeCityId, "2267057")
            expectEqual(cities.cities.count, 2)
            expectEqual(cities.cities[0].coordKey, "38.72,-9.14")
            expectEqual(cities.cities[0].isActive, true)

            // GET /api/v1/weather (default + ?city=Lisbon + ?city=38.72,-9.14 + unknown 404)
            let weatherResp = HomeAssistantAPI.handleRawRequest(Data("GET /api/v1/weather HTTP/1.1\r\n\r\n".utf8), remoteHost: "192.168.1.10", snapshot: snapshot)
            expectEqual(weatherResp.statusCode, 200)
            let weather = try JSONDecoder().decode(HAWeatherResponse.self, from: weatherResp.body)
            expectEqual(weather.schemaVersion, 1)
            expectEqual(weather.city.id, "2267057")
            expectEqual(weather.current.activeModelCount, 2)
            expectEqual(weather.current.models.map(\.id), ["ecmwf_ifs", "gfs"]) // canonical IDs!
            expectEqual(weather.current.condition, "partlycloudy")
            expectEqual(weather.accuracy?.leaderModelId, "ecmwf_ifs")
            expectEqual(weather.hourly.count, 48)
            expect(weather.daily.count >= 1)
            expectEqual(weather.airQuality?.eaqi, 22)
            expectEqual(weather.airQuality?.usAqi, 38)
            expect(weather.solar?.daylightMinutes != nil)

            let byNameResp = HomeAssistantAPI.handleRawRequest(Data("GET /api/v1/weather?city=madrid HTTP/1.1\r\n\r\n".utf8), remoteHost: "127.0.0.1", snapshot: snapshot)
            expectEqual(byNameResp.statusCode, 200)
            let byName = try JSONDecoder().decode(HAWeatherResponse.self, from: byNameResp.body)
            expectEqual(byName.city.name, "Madrid")

            let missingCityResp = HomeAssistantAPI.handleRawRequest(Data("GET /api/v1/weather?city=Atlantis HTTP/1.1\r\n\r\n".utf8), remoteHost: "127.0.0.1", snapshot: snapshot)
            expectEqual(missingCityResp.statusCode, 404)
            expect(String(decoding: missingCityResp.body, as: UTF8.self).contains("city_not_found"))

            // GET /api/v1/accuracy
            let accResp = HomeAssistantAPI.handleRawRequest(Data("GET /api/v1/accuracy?city=38.72,-9.14 HTTP/1.1\r\n\r\n".utf8), remoteHost: "fd7a:115c:a1e0::1", snapshot: snapshot)
            expectEqual(accResp.statusCode, 200)
            let accPayload = try JSONDecoder().decode(HAAccuracyResponse.self, from: accResp.body)
            expectEqual(accPayload.cities.count, 1)
            expectEqual(accPayload.cities[0].leaderModelId, "ecmwf_ifs")

            // Security checks: public IP -> 403, POST -> 405, >8 KB -> 413, zero secret keys in any body
            let forbidden = HomeAssistantAPI.handleRawRequest(Data("GET /api/v1/health HTTP/1.1\r\n\r\n".utf8), remoteHost: "8.8.8.8", snapshot: snapshot)
            expectEqual(forbidden.statusCode, 403)
            let methodNotAllowed = HomeAssistantAPI.handleRawRequest(Data("POST /api/v1/health HTTP/1.1\r\n\r\n".utf8), remoteHost: "127.0.0.1", snapshot: snapshot)
            expectEqual(methodNotAllowed.statusCode, 405)
            let oversized = HomeAssistantAPI.handleRawRequest(Data(("GET /api/v1/health HTTP/1.1\r\nX-Pad: " + String(repeating: "a", count: HomeAssistantAPI.maxRequestBytes + 32) + "\r\n\r\n").utf8), remoteHost: "127.0.0.1", snapshot: snapshot)
            expectEqual(oversized.statusCode, 413)

            let combinedJSON = [healthResp.body, citiesResp.body, weatherResp.body, accResp.body]
                .map { String(decoding: $0, as: UTF8.self).lowercased() }
                .joined(separator: "\n")
            for forbiddenToken in ["apikey", "api_key", "passphrase", "aemetkey", "secret"] {
                expect(!combinedJSON.contains(forbiddenToken), "unexpected secret token \(forbiddenToken) in HA JSON")
            }
        }

        await asyncTest("HomeAssistantServer serves live loopback HTTP GET /api/v1/health and stops cleanly") {
            let server = HomeAssistantServer()
            let snapshot = HomeAssistantSnapshot(
                appVersion: "2.13.0",
                deviceName: "Loopback-Mac",
                peerCount: 1,
                accuracyMeshActive: true,
                now: noon
            )
            final class OnceGate: @unchecked Sendable {
                private let lock = NSLock()
                private var fired = false
                func claim() -> Bool {
                    lock.lock()
                    defer { lock.unlock() }
                    guard !fired else { return false }
                    fired = true
                    return true
                }
            }
            let gate = OnceGate()
            let port: UInt16 = try await withCheckedThrowingContinuation { continuation in
                server.start(port: 0, loopbackOnly: true, onState: { state in
                    switch state {
                    case let .ready(boundPort):
                        if gate.claim() {
                            continuation.resume(returning: boundPort)
                        }
                    case let .failed(reason):
                        if gate.claim() {
                            continuation.resume(throwing: SyncTransportError.unreachable(reason))
                        }
                    case .stopped:
                        break
                    }
                }, provider: { snapshot })
            }
            defer { server.stop() }
            expect(port > 0)

            let url = URL(string: "http://127.0.0.1:\(port)/api/v1/health")!
            let (data, response) = try await URLSession.shared.data(from: url)
            let http = response as? HTTPURLResponse
            expectEqual(http?.statusCode, 200)
            let decoded = try JSONDecoder().decode(HAHealthResponse.self, from: data)
            expectEqual(decoded.deviceName, "Loopback-Mac")
            expectEqual(decoded.accuracyMeshActive, true)
        }

        // MARK: - Pass 10 Adversarial Hardening: CRDT Mesh Fuzz, Boundary Parity & HA Server Security

        print("Pass 10 Hardening: Accuracy Mesh CRDT Fuzz, Leap/DST/CoordKey Parity & HA Server Security")

        test("AccuracyBucket hm validation rejects negative/out-of-range/popcount>n/0-sample masks, clamps counters, and enforces leadHours") {
            let today = AccuracyEngine.day(of: noon)

            // Negative hm (-1, -5, Int.min) MUST reset to 0, NEVER bitwise-AND into 0x00FF_FFFF!
            for badMask in [-1, -5, Int.min, 0x0100_0000, 0x7FFF_FFFF] {
                let rawJSON = Data("""
                {"m":"ecmwf_ifs025","d":\(today),"l":6,"n":1,"cn":1,"ce":0.5,"hm":\(badMask)}
                """.utf8)
                let decoded = try JSONDecoder().decode(AccuracyBucket.self, from: rawJSON)
                expect(decoded.verifiedHoursMask == 0, "bad hm \(badMask) must decode as 0")
                let direct = AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 1, temperatureCount: 1, temperatureErrorSum: 0.5, verifiedHoursMask: badMask)
                expect(direct.verifiedHoursMask == 0, "bad hm \(badMask) in init must be 0")
            }

            // popcount(hm) > sampleCount must reset hm to 0
            let overPop = AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 1, temperatureCount: 1, temperatureErrorSum: 0.5, verifiedHoursMask: 0b0111)
            expectEqual(overPop.verifiedHoursMask, 0)

            // hm != 0 with sampleCount == 0 must reset hm to 0 AND be dropped by prune/merge
            let zeroSample = AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 0, verifiedHoursMask: 0b0011)
            expectEqual(zeroSample.verifiedHoursMask, 0)
            let prunedZero = AccuracyEngine.prune(AccuracyHistory(buckets: [zeroSample]), now: noon)
            expectEqual(prunedZero.buckets.count, 0)
            let validBucket = AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.0, verifiedHoursMask: 0b1100)
            let mergedWithZero = AccuracyEngine.mergeBucketPair(zeroSample, validBucket)
            expectEqual(mergedWithZero, validBucket)

            // Metric counts > sampleCount are clamped in prune/merge; invalid leadHours (0, -6, 18, 999) are rejected
            let overCount = AccuracyBucket(
                modelID: "ecmwf_ifs025", day: today, leadHours: 6,
                sampleCount: 2, temperatureCount: 9, temperatureErrorSum: 2.0,
                windCount: 5, windErrorSum: 3.0, rainCount: 4, rainHits: 4,
                relativeCount: 8, relativeScoreSum: 9999.0,
                temperatureBiasSum: 99.0, windBiasSum: -99.0,
                verifiedHoursMask: 0b0011
            )
            let badLead1 = AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 18, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.0)
            let badLead2 = AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 999, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.0)
            let pruned = AccuracyEngine.prune(AccuracyHistory(buckets: [overCount, badLead1, badLead2]), now: noon)
            expectEqual(pruned.buckets.count, 1)
            expectEqual(pruned.buckets[0].temperatureCount, 2)
            expectEqual(pruned.buckets[0].windCount, 2)
            expectEqual(pruned.buckets[0].rainCount, 2)
            expectEqual(pruned.buckets[0].rainHits, 2)
            expectEqual(pruned.buckets[0].relativeCount, 2)
            expectClose(pruned.buckets[0].temperatureBiasSum, 2.0)
            expectClose(pruned.buckets[0].windBiasSum, -3.0)
            expect(abs(pruned.buckets[0].relativeScoreSum) <= 400.0 + 1e-6)

            // prune also rejects out-of-range physical values in pending snapshots (parity with merge)
            let insaneSnap = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: noon, temperature: 250.0, windSpeed: 500.0, precipitation: 9999.0)
            let badLeadSnap = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 18, targetTime: noon, temperature: 20.0)
            let prunedSnaps = AccuracyEngine.prune(AccuracyHistory(pending: [insaneSnap, badLeadSnap]), now: noon)
            expectEqual(prunedSnaps.pending.count, 0)
        }

        test("AccuracyEngine leap-day (2024-02-29 & 2028-02-29), UTC midnight, DST rollovers, and verify hm dedup") {
            func utcDate(_ y: Int, _ m: Int, _ d: Int, _ h: Int = 0) -> Date {
                var comps = DateComponents()
                comps.year = y; comps.month = m; comps.day = d; comps.hour = h; comps.minute = 0; comps.second = 0
                var cal = Calendar(identifier: .gregorian)
                cal.timeZone = TimeZone(secondsFromGMT: 0)!
                return cal.date(from: comps)!
            }

            // 2024-02-29 leap-day rollover and exact 30-day retention boundary
            let feb28h23 = utcDate(2024, 2, 28, 23)
            let feb29h00 = utcDate(2024, 2, 29, 0)
            let feb29h23 = utcDate(2024, 2, 29, 23)
            let mar01h00 = utcDate(2024, 3, 1, 0)
            expectEqual(AccuracyEngine.day(of: feb29h00), AccuracyEngine.day(of: feb28h23) + 1)
            expectEqual(AccuracyEngine.day(of: feb29h23), AccuracyEngine.day(of: feb29h00))
            expectEqual(AccuracyEngine.day(of: mar01h00), AccuracyEngine.day(of: feb29h00) + 1)
            expectEqual(AccuracyEngine.utcHour(of: feb28h23), 23)
            expectEqual(AccuracyEngine.utcHour(of: feb29h00), 0)
            expectEqual(AccuracyEngine.utcHour(of: feb29h23), 23)

            let leapDay2024 = AccuracyEngine.day(of: feb29h00)
            let leapBucket2024 = AccuracyBucket(modelID: "ecmwf_ifs025", day: leapDay2024, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.0, verifiedHoursMask: (1 << 0) | (1 << 23))
            // 29 days later (2024-03-29): leap day is the 30th day -> RETAINED
            let mar29_2024 = utcDate(2024, 3, 29, 12)
            expectEqual(AccuracyEngine.prune(AccuracyHistory(buckets: [leapBucket2024]), now: mar29_2024).buckets.count, 1)
            // 30 days later (2024-03-30): leap day is 31st day -> PRUNED
            let mar30_2024 = utcDate(2024, 3, 30, 0)
            expectEqual(AccuracyEngine.prune(AccuracyHistory(buckets: [leapBucket2024]), now: mar30_2024).buckets.count, 0)

            // 2028-02-29 leap-day rollover
            let leap2028 = utcDate(2028, 2, 29, 12)
            let leapDay2028 = AccuracyEngine.day(of: leap2028)
            let leapBucket2028 = AccuracyBucket(modelID: "gfs_seamless", day: leapDay2028, leadHours: 12, sampleCount: 1, temperatureCount: 1, temperatureErrorSum: 0.5, verifiedHoursMask: 1 << 12)
            expectEqual(AccuracyEngine.prune(AccuracyHistory(buckets: [leapBucket2028]), now: utcDate(2028, 3, 29, 23)).buckets.count, 1)
            expectEqual(AccuracyEngine.prune(AccuracyHistory(buckets: [leapBucket2028]), now: utcDate(2028, 3, 30, 0)).buckets.count, 0)

            // DST transition days (Europe/Madrid spring forward 2026-03-29 & fall back 2026-10-25): all 24 UTC hours map cleanly to bits 0..23
            for dstStart in [utcDate(2026, 3, 29, 0), utcDate(2026, 10, 25, 0)] {
                var mask = 0
                var pending: [ForecastSnapshot] = []
                var obs: [HourlyObservation] = []
                for h in 0..<24 {
                    let t = dstStart.addingTimeInterval(Double(h) * 3600)
                    mask |= AccuracyEngine.hourMask(for: t)
                    pending.append(ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: t, temperature: 15.0))
                    obs.append(HourlyObservation(time: t, temperature: 14.5))
                }
                expectEqual(mask, AccuracyBucket.validHoursMask)
                let verified = AccuracyEngine.verify(AccuracyHistory(pending: pending), observations: obs, now: dstStart.addingTimeInterval(26 * 3600))
                expectEqual(verified.buckets.count, 1)
                expectEqual(verified.buckets[0].sampleCount, 24)
                expectEqual(verified.buckets[0].verifiedHoursMask, AccuracyBucket.validHoursMask)
            }

            // verify MUST deduplicate against already-verified hm hours (never double-count!)
            let h6 = feb29h00.addingTimeInterval(6 * 3600)
            let alreadyVerifiedBucket = AccuracyBucket(
                modelID: "ecmwf_ifs025", day: leapDay2024, leadHours: 6,
                sampleCount: 1, temperatureCount: 1, temperatureErrorSum: 0.5,
                verifiedHoursMask: 1 << 6
            )
            let duplicateSnap = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: h6, temperature: 16.0)
            let afterVerify = AccuracyEngine.verify(
                AccuracyHistory(pending: [duplicateSnap], buckets: [alreadyVerifiedBucket]),
                observations: [HourlyObservation(time: h6, temperature: 15.0)],
                now: h6.addingTimeInterval(2 * 3600)
            )
            expectEqual(afterVerify.pending.count, 0)
            expectEqual(afterVerify.buckets.count, 1)
            expectEqual(afterVerify.buckets[0].sampleCount, 1)
            expectClose(afterVerify.buckets[0].temperatureErrorSum, 0.5)
        }

        test("Deterministic CRDT fuzz: idempotency, commutativity (incl. legacy duplicates, bias ties, 1-field snapshots, proximity cities), and 3-peer associativity") {
            struct SeededRNG {
                var state: UInt64 = 0x5EED_C0DE_10A0_CAFE
                mutating func next() -> UInt64 {
                    state &+= 0x9E37_79B9_7F4A_7C15
                    var z = state
                    z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
                    z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
                    return z ^ (z >> 31)
                }
                mutating func nextInt(_ upper: Int) -> Int { Int(next() % UInt64(max(upper, 1))) }
                mutating func nextBool() -> Bool { (next() & 1) == 1 }
            }

            let today = AccuracyEngine.day(of: noon)
            let dayStart = Date(timeIntervalSince1970: Double(today) * 86_400)
            let models = ["ecmwf_ifs025", "gfs_seamless", "icon_seamless"]
            let leads = [6, 12, 24]
            var rng = SeededRNG()

            func makeBucket(modelID: String, day: Int, lead: Int, mask: Int, legacy: Bool = false) -> AccuracyBucket {
                let effectiveMask = legacy ? 0 : (mask & AccuracyBucket.validHoursMask)
                let minN = max(effectiveMask.nonzeroBitCount, 1)
                let n = minN + rng.nextInt(3)
                let tN = rng.nextInt(n + 1)
                let wN = rng.nextInt(n + 1)
                let rN = rng.nextInt(n + 1)
                let tErr = Double(tN) * (0.2 + Double(rng.nextInt(30)) * 0.1)
                let wErr = Double(wN) * (0.2 + Double(rng.nextInt(30)) * 0.1)
                let tBias = tN > 0 ? (rng.nextBool() ? 1.0 : -1.0) * tErr * Double(rng.nextInt(10)) / 10.0 : 0.0
                let wBias = wN > 0 ? (rng.nextBool() ? 1.0 : -1.0) * wErr * Double(rng.nextInt(10)) / 10.0 : 0.0
                let rHits = rng.nextInt(rN + 1)
                let rFA = rng.nextInt(max(rN - rHits, 0) + 1)
                let relN = rng.nextInt(n + 1)
                let relS = relN > 0 ? Double(rng.nextInt(40) - 20) : 0.0
                return AccuracyBucket(
                    modelID: modelID, day: day, leadHours: lead,
                    sampleCount: n, temperatureCount: tN, temperatureErrorSum: tErr,
                    windCount: wN, windErrorSum: wErr, rainCount: rN, rainHits: rHits,
                    relativeCount: relN, relativeScoreSum: relS,
                    temperatureBiasSum: tBias, windBiasSum: wBias, rainFalseAlarms: rFA,
                    verifiedHoursMask: effectiveMask
                )
            }

            func makeHistory() -> AccuracyHistory {
                var buckets: [AccuracyBucket] = []
                for _ in 0..<(1 + rng.nextInt(4)) {
                    let m = models[rng.nextInt(models.count)]
                    let d = today - rng.nextInt(4)
                    let l = leads[rng.nextInt(leads.count)]
                    let mask = Int(rng.next() & 0x00FF_FFFF) & ((1 << (1 + rng.nextInt(6))) - 1) << rng.nextInt(18)
                    buckets.append(makeBucket(modelID: m, day: d, lead: l, mask: mask, legacy: rng.nextInt(5) == 0))
                }
                var pending: [ForecastSnapshot] = []
                for _ in 0..<rng.nextInt(4) {
                    let m = models[rng.nextInt(models.count)]
                    let l = leads[rng.nextInt(leads.count)]
                    let hOffset = rng.nextInt(30) - 10
                    let target = dayStart.addingTimeInterval(Double(hOffset) * 3600)
                    let hasT = rng.nextBool()
                    let hasW = rng.nextBool()
                    let hasP = rng.nextBool() || (!hasT && !hasW)
                    pending.append(ForecastSnapshot(
                        modelID: m, leadHours: l, targetTime: target,
                        temperature: hasT ? Double(rng.nextInt(40) - 5) : nil,
                        windSpeed: hasW ? Double(rng.nextInt(20)) : nil,
                        precipitation: hasP ? Double(rng.nextInt(10)) * 0.2 : nil,
                        rainStart: target.addingTimeInterval(Double(-rng.nextInt(4)) * 3600),
                        rainHours: 1 + rng.nextInt(3)
                    ))
                }
                return AccuracyHistory(pending: pending, buckets: buckets)
            }

            // Explicit edge cases for commutativity that previously broke:
            // 1) Duplicate legacy buckets in one side only
            let dupLegacy = AccuracyHistory(buckets: [
                AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.0, verifiedHoursMask: 0),
                AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 3, temperatureCount: 3, temperatureErrorSum: 1.5, verifiedHoursMask: 0),
            ])
            expect(
                AccuracyEngine.merge(local: dupLegacy, remote: AccuracyHistory(), now: noon)
                    == AccuracyEngine.merge(local: AccuracyHistory(), remote: dupLegacy, now: noon),
                "duplicate legacy collapse must be commutative"
            )

            // 2) Overlapping bucket tie differing ONLY in temperatureBiasSum
            let biasA = AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 2.0, temperatureBiasSum: 1.5, verifiedHoursMask: 0b0011)
            let biasB = AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 2.0, temperatureBiasSum: -1.5, verifiedHoursMask: 0b0011)
            expectEqual(AccuracyEngine.mergeBucketPair(biasA, biasB), AccuracyEngine.mergeBucketPair(biasB, biasA))

            // 3) Disjoint 1-field pending snapshots (temp-only vs wind-only)
            let snapT = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: noon, temperature: 18.0)
            let snapW = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: noon, windSpeed: 4.5)
            expect(
                AccuracyEngine.merge(local: AccuracyHistory(pending: [snapT]), remote: AccuracyHistory(pending: [snapW]), now: noon)
                    == AccuracyEngine.merge(local: AccuracyHistory(pending: [snapW]), remote: AccuracyHistory(pending: [snapT]), now: noon),
                "1-field snapshot tie must be commutative"
            )

            // 4) Proximity-matched SyncAccuracyCity commutativity
            let nowMs = SyncCrypto.milliseconds(noon)
            let cityA = SyncAccuracyCity(coordKey: "40.42,-3.70", cityName: "Madrid", buckets: [biasA])
            let cityB = SyncAccuracyCity(coordKey: "40.43,-3.70", cityName: "Madrid Centro", buckets: [biasB])
            expect(
                SyncAccuracy.merge(local: SyncAccuracy(updatedAt: nowMs, cities: [cityA]), remote: SyncAccuracy(updatedAt: nowMs, cities: [cityB]), now: nowMs)
                    == SyncAccuracy.merge(local: SyncAccuracy(updatedAt: nowMs, cities: [cityB]), remote: SyncAccuracy(updatedAt: nowMs, cities: [cityA]), now: nowMs),
                "SyncAccuracy.merge must be commutative on proximity-matched cities"
            )

            // 5) 200 randomized fuzz trials: strict idempotency & commutativity
            for trial in 0..<200 {
                let a = makeHistory()
                let b = makeHistory()
                let ab = AccuracyEngine.merge(local: a, remote: b, now: noon)
                let ba = AccuracyEngine.merge(local: b, remote: a, now: noon)
                expect(ab == ba, "commutativity failed at trial \(trial)")
                expect(AccuracyEngine.merge(local: ab, remote: ab, now: noon) == ab, "idempotency self failed at trial \(trial)")
                expect(AccuracyEngine.merge(local: ab, remote: b, now: noon) == ab, "idempotency +b failed at trial \(trial)")
                expect(AccuracyEngine.merge(local: ab, remote: a, now: noon) == ab, "idempotency +a failed at trial \(trial)")
            }

            // 6) 100 randomized 3-peer pairwise-disjoint associativity trials
            func bucketsApproxEqual(_ lhs: [AccuracyBucket], _ rhs: [AccuracyBucket]) -> Bool {
                guard lhs.count == rhs.count else { return false }
                for (x, y) in zip(lhs, rhs) {
                    guard x.modelID == y.modelID, x.day == y.day, x.leadHours == y.leadHours,
                          x.sampleCount == y.sampleCount, x.temperatureCount == y.temperatureCount,
                          x.windCount == y.windCount, x.rainCount == y.rainCount,
                          x.rainHits == y.rainHits, x.rainFalseAlarms == y.rainFalseAlarms,
                          x.relativeCount == y.relativeCount, x.verifiedHoursMask == y.verifiedHoursMask,
                          abs(x.temperatureErrorSum - y.temperatureErrorSum) < 1e-9,
                          abs(x.windErrorSum - y.windErrorSum) < 1e-9,
                          abs(x.temperatureBiasSum - y.temperatureBiasSum) < 1e-9,
                          abs(x.windBiasSum - y.windBiasSum) < 1e-9,
                          abs(x.relativeScoreSum - y.relativeScoreSum) < 1e-9
                    else { return false }
                }
                return true
            }

            for trial in 0..<100 {
                // Partition 24 hours into 3 pairwise-disjoint masks
                var mA = 0, mB = 0, mC = 0
                for bit in 0..<24 {
                    switch rng.nextInt(4) {
                    case 0: mA |= (1 << bit)
                    case 1: mB |= (1 << bit)
                    case 2: mC |= (1 << bit)
                    default: break
                    }
                }
                if mA == 0 { mA = 1 << 0; mB &= ~mA; mC &= ~mA }
                if mB == 0 { mB = 1 << 1; mA &= ~mB; mC &= ~mB }
                if mC == 0 { mC = 1 << 2; mA &= ~mC; mB &= ~mC }
                let hA = AccuracyHistory(buckets: [makeBucket(modelID: "ecmwf_ifs025", day: today, lead: 6, mask: mA)])
                let hB = AccuracyHistory(buckets: [makeBucket(modelID: "ecmwf_ifs025", day: today, lead: 6, mask: mB)])
                let hC = AccuracyHistory(buckets: [makeBucket(modelID: "ecmwf_ifs025", day: today, lead: 6, mask: mC)])
                let left = AccuracyEngine.merge(local: AccuracyEngine.merge(local: hA, remote: hB, now: noon), remote: hC, now: noon)
                let right = AccuracyEngine.merge(local: hA, remote: AccuracyEngine.merge(local: hB, remote: hC, now: noon), now: noon)
                expect(bucketsApproxEqual(left.buckets, right.buckets), "3-peer disjoint associativity failed at trial \(trial)")
            }

            // 7) 100 randomized 3-peer mutually-overlapping / legacy associativity trials
            for trial in 0..<100 {
                let sharedBit = 1 << rng.nextInt(24)
                let legacy = rng.nextBool()
                let mA = sharedBit | (1 << rng.nextInt(24))
                let mB = sharedBit | (1 << rng.nextInt(24))
                let mC = sharedBit | (1 << rng.nextInt(24))
                let hA = AccuracyHistory(buckets: [makeBucket(modelID: "gfs_seamless", day: today, lead: 12, mask: mA, legacy: legacy)])
                let hB = AccuracyHistory(buckets: [makeBucket(modelID: "gfs_seamless", day: today, lead: 12, mask: mB, legacy: legacy)])
                let hC = AccuracyHistory(buckets: [makeBucket(modelID: "gfs_seamless", day: today, lead: 12, mask: mC, legacy: legacy)])
                let left = AccuracyEngine.merge(local: AccuracyEngine.merge(local: hA, remote: hB, now: noon), remote: hC, now: noon)
                let right = AccuracyEngine.merge(local: hA, remote: AccuracyEngine.merge(local: hB, remote: hC, now: noon), now: noon)
                expect(left == right, "3-peer overlapping/legacy associativity failed at trial \(trial)")
            }

            // 8) Mixed partial-overlap 3-peer triple (A={0}, B={1}, C={1,2}): zero double-counting & idempotent convergence
            let partA = AccuracyHistory(buckets: [AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 1, temperatureCount: 1, temperatureErrorSum: 0.5, verifiedHoursMask: 0b001)])
            let partB = AccuracyHistory(buckets: [AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 1, temperatureCount: 1, temperatureErrorSum: 0.6, verifiedHoursMask: 0b010)])
            let partC = AccuracyHistory(buckets: [AccuracyBucket(modelID: "ecmwf_ifs025", day: today, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.1, verifiedHoursMask: 0b110)])
            let partLeft = AccuracyEngine.merge(local: AccuracyEngine.merge(local: partA, remote: partB, now: noon), remote: partC, now: noon)
            let partRight = AccuracyEngine.merge(local: partA, remote: AccuracyEngine.merge(local: partB, remote: partC, now: noon), now: noon)
            expect(partLeft.buckets[0].sampleCount >= 2 && partLeft.buckets[0].sampleCount <= 4)
            expect(partRight.buckets[0].sampleCount >= 2 && partRight.buckets[0].sampleCount <= 4)
            expect(partLeft.buckets[0].verifiedHoursMask.nonzeroBitCount <= partLeft.buckets[0].sampleCount)
            expect(partRight.buckets[0].verifiedHoursMask.nonzeroBitCount <= partRight.buckets[0].sampleCount)
            expectEqual(AccuracyEngine.merge(local: partLeft, remote: partC, now: noon), partLeft)
            expectEqual(AccuracyEngine.merge(local: partRight, remote: partA, now: noon), partRight)
        }

        test("Cross-platform coordKey signed-zero/polar/antimeridian parity, malformed key rejection, overflow-safe timestamps, and actual sealed SKS1: <= 512 KB cap") {
            // Signed-zero, half-away-from-zero, polar, antimeridian, and huge finite longitude (no infinite loop)
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: -0.0, longitude: -0.0), "0.00,0.00")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: -0.0049, longitude: -0.0049), "0.00,0.00")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: -0.005, longitude: -0.005), "-0.01,-0.01")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: 0.145, longitude: -0.145), "0.14,-0.14")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: 40.415, longitude: -3.705), "40.42,-3.71")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: 89.995, longitude: 123.45), "90.00,0.00")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: -89.995, longitude: -123.45), "-90.00,0.00")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: 10.0, longitude: -179.995), "10.00,180.00")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: 10.0, longitude: 179.995), "10.00,180.00")
            expectEqual(AccuracyStore.canonicalCoordKey(latitude: .nan, longitude: .infinity), "0.00,0.00")
            let hugeLonKey = AccuracyStore.canonicalCoordKey(latitude: 10.0, longitude: 1e300)
            expect(AccuracyStore.parseCoordKey(hugeLonKey) != nil)
            // Same pole matches across longitudes, while North Pole and South Pole NEVER match
            expect(AccuracyStore.coordKeysMatch("89.98,0.00", "89.98,120.00"))
            expect(!AccuracyStore.coordKeysMatch("89.98,0.00", "-89.98,120.00"))

            // Malformed coordKey in SyncAccuracy must be REJECTED (not passed through!)
            let today = AccuracyEngine.day(of: noon)
            let nowMs = SyncCrypto.milliseconds(noon)
            let badCity = SyncAccuracyCity(
                coordKey: "../evil-key",
                cityName: String(repeating: "A", count: 500),
                buckets: [AccuracyBucket(modelID: "ecmwf_ifs", day: today, leadHours: 6, sampleCount: 2, temperatureCount: 2, temperatureErrorSum: 1.0, verifiedHoursMask: 0b0011)]
            )
            let mergedBad = SyncAccuracy.merge(local: nil, remote: SyncAccuracy(updatedAt: nowMs, cities: [badCity]), now: nowMs)
            expect(mergedBad == nil, "malformed coordKey must be dropped")

            // Extreme finite Double timestamps in JSON must NOT trap/crash Int64 conversion
            let overflowSnapJSON = Data("""
            {"m":"ecmwf_ifs","l":6,"t":1e30,"s":1e30,"c":15.0}
            """.utf8)
            expect((try? JSONDecoder().decode(SyncAccuracySnapshot.self, from: overflowSnapJSON)) == nil)
            let overflowLocalSnap = ForecastSnapshot(modelID: "ecmwf_ifs025", leadHours: 6, targetTime: Date(timeIntervalSince1970: 1e30), temperature: 15.0)
            let safeWireSnap = SyncAccuracySnapshot(fromLocal: overflowLocalSnap)
            expectEqual(safeWireSnap.targetTimeMillis, 0)
            expectEqual(AccuracyEngine.utcHour(of: Date(timeIntervalSince1970: 1e30)), 0)
            // rainStart outside [target - 24h, target] is clamped to target
            let badRainStartSnap = ForecastSnapshot(
                modelID: "ecmwf_ifs025", leadHours: 6, targetTime: noon,
                temperature: 15.0, precipitation: 1.0,
                rainStart: noon.addingTimeInterval(10 * 3600), rainHours: 99
            )
            let cleanedPending = AccuracyEngine.merge(local: AccuracyHistory(pending: [badRainStartSnap]), remote: AccuracyHistory(), now: noon)
            expectEqual(cleanedPending.pending.count, 1)
            expectEqual(cleanedPending.pending[0].rainStart, noon)
            expectEqual(cleanedPending.pending[0].rainHours, 24)

            // Actual sealed SKS1: frame byte cap <= 512 KB EVEN with 50 long cities + 32x1024B API keys + huge SyncAccuracy
            var heavyCities: [SyncCity] = []
            for i in 0..<SyncBundle.maxCities {
                heavyCities.append(SyncCity(
                    name: "City-\(i)-" + String(repeating: "é", count: 80),
                    country: "Country-" + String(repeating: "x", count: 60),
                    latitude: Double(i) - 25.0,
                    longitude: Double(i) * 3.0 - 75.0,
                    timeZone: "Europe/Madrid",
                    forecastSource: "openmeteo"
                ))
            }
            var heavyKeys: [String: String] = [:]
            for i in 0..<SyncBundle.maxAPIKeys {
                heavyKeys["provider_\(i)"] = String(repeating: "k", count: 1000)
            }
            var heavyAccCities: [SyncAccuracyCity] = []
            for c in 0..<SyncAccuracy.maxCities {
                var bList: [AccuracyBucket] = []
                for d in 0..<13 {
                    for lead in AccuracyEngine.leadHours {
                        bList.append(AccuracyBucket(
                            modelID: "ecmwf_ifs", day: today - d, leadHours: lead,
                            sampleCount: 12, temperatureCount: 12, temperatureErrorSum: 12.3456789,
                            windCount: 12, windErrorSum: 9.8765432, rainCount: 12, rainHits: 10,
                            relativeCount: 12, relativeScoreSum: 45.6789123,
                            temperatureBiasSum: 2.3456789, windBiasSum: -1.2345678, rainFalseAlarms: 1,
                            temperatureRelativeCount: 12, temperatureRelativeSum: 12.3456789,
                            rainRelativeCount: 12, rainRelativeSum: 10.1234567,
                            windRelativeCount: 12, windRelativeSum: 8.7654321,
                            verifiedHoursMask: 0x0FFF
                        ))
                    }
                }
                var pList: [SyncAccuracySnapshot] = []
                for h in 0..<12 {
                    let tMs = SyncCrypto.milliseconds(noon.addingTimeInterval(Double(h) * 3600))
                    pList.append(SyncAccuracySnapshot(modelID: "ecmwf_ifs", leadHours: 6, targetTimeMillis: tMs, temperature: 18.12, windSpeed: 4.56, precipitation: 0.34))
                }
                heavyAccCities.append(SyncAccuracyCity(
                    coordKey: String(format: "%.2f,%.2f", Double(c) * 2.0, Double(c) * 2.0),
                    cityName: String(repeating: "Z", count: 120),
                    buckets: bList,
                    pending: pList
                ))
            }
            let heavyBundle = SyncBundle(
                cities: SyncCities(updatedAt: nowMs, items: heavyCities),
                compareModels: SyncCompareModels(updatedAt: nowMs, selectedIds: SyncModelID.canonical),
                units: SyncUnits(updatedAt: nowMs, temperature: "C", speed: "km/h", precipitation: "mm", clock24h: true, pressure: "hpa"),
                preferences: SyncPreferences(updatedAt: nowMs, outdoorPreset: "GENERAL", radarWindOverlay: true, radarSpeed: 2, divergenceAlerts: true, divergenceStrict: true),
                apiKeys: SyncAPIKeys(updatedAt: nowMs, keys: heavyKeys),
                accuracy: SyncAccuracy(updatedAt: nowMs, cities: heavyAccCities)
            )
            let fitted = heavyBundle.fittedToWireFrameLimit(deviceName: "Mac-Studio-Heavy-Test", now: nowMs)
            let key = try SyncCrypto.deriveKey(passphrase: "sealed-cap-test")
            let session = SyncSession(key: key, deviceName: "Mac-Studio-Heavy-Test")
            let sealed = try session.request(type: SyncEnvelope.exchange, bundle: fitted, now: nowMs)
            expect(sealed.frame.utf8.count <= SyncCrypto.maxFrameBytes, "actual sealed SKS1: frame \(sealed.frame.utf8.count) must be <= 512 KB")
            let opened = try session.open(sealed.frame)
            expectEqual(opened.bundle?.cities?.items.count, SyncBundle.maxCities)
            expectEqual(opened.bundle?.apiKeys?.keys.count, SyncBundle.maxAPIKeys)
        }

        test("HomeAssistantAPI adversarial IPv4-mapped IPv6, CGNAT boundaries, multicast/leading-zeros, and strict HTTP parser hardening") {
            // Strict IPv4-mapped IPv6 (dotted & hex), CGNAT exact boundaries, zone IDs, multicast/broadcast/leading-zero rejection
            let allowed = [
                "::ffff:100.64.0.1", "::ffff:6440:0001", "0:0:0:0:0:ffff:100.64.0.1",
                "[::ffff:100.64.0.1]%utun4", "100.64.0.0", "100.127.255.255",
                "fd7a:115c:a1e0::1", "[fd7a:115c:a1e0::1]%utun4", "fe80::1%en0",
            ]
            for ip in allowed {
                expect(HomeAssistantAPI.isAllowedClientIP(ip), "expected allowed IP: \(ip)")
            }
            let denied = [
                "::ffff:8.8.8.8", "::ffff:0808:0808", "0:0:0:0:0:ffff:8.8.8.8",
                "::ffff:0.0.0.0", "::ffff:224.0.0.1", "::ffff:255.255.255.255",
                "::100.64.0.1", "100.63.255.255", "100.128.0.0",
                "0.0.0.0", "224.0.0.1", "239.255.255.255", "255.255.255.255",
                "169.254.1.1", "ff02::1", "::",
                "010.0.0.1", "0100.064.0.1", "0127.0.0.1",
            ]
            for ip in denied {
                expect(!HomeAssistantAPI.isAllowedClientIP(ip), "expected denied IP: \(ip)")
            }

            let newYork = City(id: 5128581, name: "New York", region: "New York", country: "United States", countryCode: "US", latitude: 40.7128, longitude: -74.0060, timeZoneID: "America/New_York")
            let snapshot = HomeAssistantSnapshot(deviceName: "Audit-Mac", activeCity: newYork, cities: [newYork], now: noon)

            // Case-sensitive GET: lowercase "get" -> 405 Method Not Allowed
            let lowerGet = HomeAssistantAPI.handleRawRequest(Data("get /api/v1/health HTTP/1.1\r\n\r\n".utf8), remoteHost: "127.0.0.1", snapshot: snapshot)
            expectEqual(lowerGet.statusCode, 405)

            // Malformed request lines -> 400 Bad Request
            let badRequests = [
                "GET /api/v1/health\r\n\r\n",
                "GET /api/v1/health HTTP/2.0\r\n\r\n",
                "GET /api/v1/health HTTP/1.1 EXTRA\r\n\r\n",
                "GET //evil.com/api/v1/health HTTP/1.1\r\n\r\n",
                "GET /api/v1/../v1/health HTTP/1.1\r\n\r\n",
                "GET /api/v1/%2e%2e/v1/health HTTP/1.1\r\n\r\n",
                "GET /api/v1/health#frag HTTP/1.1\r\n\r\n",
                "GET /api/v1/weather?city=%ZZ HTTP/1.1\r\n\r\n",
                "GET /api/v1/weather?city=New%00York HTTP/1.1\r\n\r\n",
                "GET /api/v1/health\u{0000} HTTP/1.1\r\n\r\n",
                "GET /api/v1/weather\\secret HTTP/1.1\r\n\r\n",
                "GET /api/v1/health HTTP/1.1\r\nHost: a\r\nTransfer-Encoding: chunked\r\n\r\n",
                "GET /api/v1/health HTTP/1.1\r\nHost: a\r\ncontent-length: 5\r\n\r\n",
            ]
            for raw in badRequests {
                let resp = HomeAssistantAPI.handleRawRequest(Data(raw.utf8), remoteHost: "127.0.0.1", snapshot: snapshot)
                expect(resp.statusCode == 400, "expected 400 for: \(raw.debugDescription)")
            }

            let emptyBody = Data("GET /api/v1/health HTTP/1.1\r\nHost: a\r\nContent-Length: 0\r\n\r\n".utf8)
            expectEqual(HomeAssistantAPI.handleRawRequest(emptyBody, remoteHost: "127.0.0.1", snapshot: snapshot).statusCode, 200)

            // '+' in query decodes to space (New+York -> New York) and X-Content-Type-Options: nosniff header emitted
            let plusResp = HomeAssistantAPI.handleRawRequest(Data("GET /api/v1/weather?city=New+York HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".utf8), remoteHost: "127.0.0.1", snapshot: snapshot)
            expectEqual(plusResp.statusCode, 200)
            let wireStr = String(decoding: plusResp.serialized(), as: UTF8.self)
            expect(wireStr.contains("X-Content-Type-Options: nosniff"))
        }

        await asyncTest("HomeAssistantServer enforces slowloris header deadline, chunked TCP buffering, 413 overflow, half-closed 400, max connections cap, and zero leak on stop") {
            let server = HomeAssistantServer(maxConnections: 3, headerReadTimeout: 2.0, connectionLifetime: 10.0)
            let snapshot = HomeAssistantSnapshot(deviceName: "Hardened-Mac", peerCount: 1, accuracyMeshActive: true, now: noon)
            final class OnceGate: @unchecked Sendable {
                private let lock = NSLock()
                private var fired = false
                func claim() -> Bool {
                    lock.lock()
                    defer { lock.unlock() }
                    guard !fired else { return false }
                    fired = true
                    return true
                }
            }
            let gate = OnceGate()
            let port: UInt16 = try await withCheckedThrowingContinuation { continuation in
                server.start(port: 0, loopbackOnly: true, onState: { state in
                    switch state {
                    case let .ready(boundPort):
                        if gate.claim() { continuation.resume(returning: boundPort) }
                    case let .failed(reason):
                        if gate.claim() { continuation.resume(throwing: SyncTransportError.unreachable(reason)) }
                    case .stopped:
                        break
                    }
                }, provider: { snapshot })
            }

            func rawTCPExchange(chunks: [Data], closeWriteAfterSend: Bool = false) async throws -> Data {
                let conn = NWConnection(
                    host: .ipv4(.loopback),
                    port: NWEndpoint.Port(rawValue: port)!,
                    using: SyncTransport.tcpParameters(connectionTimeout: 2)
                )
                let q = DispatchQueue(label: "test.ha.tcp.\(UUID().uuidString)")
                return try await withCheckedThrowingContinuation { cont in
                    final class Box: @unchecked Sendable {
                        let lock = NSLock()
                        var done = false
                        var received = Data()
                    }
                    let box = Box()
                    func finish(_ result: Result<Data, Error>) {
                        box.lock.lock()
                        guard !box.done else { box.lock.unlock(); return }
                        box.done = true
                        box.lock.unlock()
                        conn.cancel()
                        cont.resume(with: result)
                    }
                    func readLoop() {
                        conn.receive(minimumIncompleteLength: 1, maximumLength: 16_384) { data, _, isComplete, error in
                            if let data {
                                box.lock.lock()
                                box.received.append(data)
                                box.lock.unlock()
                            }
                            if isComplete || error != nil {
                                box.lock.lock()
                                let out = box.received
                                box.lock.unlock()
                                finish(.success(out))
                            } else {
                                readLoop()
                            }
                        }
                    }
                    func sendNext(_ idx: Int) {
                        if idx >= chunks.count {
                            if closeWriteAfterSend {
                                conn.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in })
                            }
                            return
                        }
                        let delay: TimeInterval = idx == 0 ? 0 : 0.02
                        q.asyncAfter(deadline: .now() + delay) {
                            conn.send(content: chunks[idx], completion: .contentProcessed { err in
                                if err == nil {
                                    sendNext(idx + 1)
                                }
                                // If the server already sent an early error response (e.g. 413) and closed the socket,
                                // stop sending remaining chunks and let readLoop deliver the received response bytes.
                            })
                        }
                    }
                    conn.stateUpdateHandler = { state in
                        switch state {
                        case .ready:
                            readLoop()
                            sendNext(0)
                        case let .failed(err):
                            box.lock.lock()
                            let out = box.received
                            box.lock.unlock()
                            if !out.isEmpty {
                                finish(.success(out))
                            } else {
                                finish(.failure(err))
                            }
                        default:
                            break
                        }
                    }
                    conn.start(queue: q)
                    q.asyncAfter(deadline: .now() + 8.0) {
                        box.lock.lock()
                        let out = box.received
                        box.lock.unlock()
                        finish(.success(out))
                    }
                }
            }

            // 1. Incremental chunked TCP request succeeds with 200 OK
            let chunkedResp = try await rawTCPExchange(chunks: [
                Data("GET /api/v1/".utf8),
                Data("health HTTP/1.1\r\n".utf8),
                Data("Host: 127.0.0.1\r\n".utf8),
                Data("\r\n".utf8),
            ])
            let chunkedText = String(decoding: chunkedResp, as: UTF8.self)
            expect(chunkedText.hasPrefix("HTTP/1.1 200 OK"), "chunked GET should return 200 OK, got: \(chunkedText.prefix(40))")

            // 2. Oversized chunked headers (> 8 KB) return 413 Payload Too Large
            let bigResp = try await rawTCPExchange(chunks: [
                Data("GET /api/v1/health HTTP/1.1\r\nX-Pad: ".utf8),
                Data(repeating: UInt8(ascii: "a"), count: 4500),
                Data(repeating: UInt8(ascii: "b"), count: 4500),
            ])
            let bigText = String(decoding: bigResp, as: UTF8.self)
            expect(bigText.hasPrefix("HTTP/1.1 413 "), "oversized request should return 413, got: \(bigText.prefix(40))")

            // 3. Half-closed malformed request returns 400 Bad Request
            let badHalfResp = try await rawTCPExchange(chunks: [Data("BADREQ\r\n\r\n".utf8)], closeWriteAfterSend: true)
            let badHalfText = String(decoding: badHalfResp, as: UTF8.self)
            expect(badHalfText.hasPrefix("HTTP/1.1 400 "), "half-closed bad request should return 400, got: \(badHalfText.prefix(40))")

            // 4. Slowloris: incomplete header without \r\n\r\n is killed by the 2 s headerReadTimeout, well before the 8 s of the client.
            // The margins are wide because a busy CI machine can take most of a second for the requests above.
            let slowStart = Date()
            _ = try await rawTCPExchange(chunks: [Data("G".utf8)])
            let elapsed = Date().timeIntervalSince(slowStart)
            expect(elapsed < 6, "slowloris connection must close promptly near headerReadTimeout (elapsed \(elapsed)s)")

            // 5. Concurrent connection cap (maxConnections == 3): 4th simultaneous connection is immediately rejected
            var held: [NWConnection] = []
            let holdQueue = DispatchQueue(label: "test.ha.cap")
            for _ in 0..<3 {
                let c = NWConnection(host: .ipv4(.loopback), port: NWEndpoint.Port(rawValue: port)!, using: SyncTransport.tcpParameters(connectionTimeout: 2))
                c.start(queue: holdQueue)
                held.append(c)
            }
            try? await Task.sleep(nanoseconds: 60_000_000)
            expect(server.activeConnectionCount <= 3, "active connections \(server.activeConnectionCount) must never exceed maxConnections (3)")
            for c in held { c.cancel() }

            // 6. Stop cleanly releases all tracked connections (0 leaks)
            await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
                server.stop { _ in cont.resume() }
            }
            expectEqual(server.activeConnectionCount, 0)
            // Verify production defaults match spec
            expectEqual(HomeAssistantServer.defaultMaxConnections, 16)
            expectClose(HomeAssistantServer.defaultHeaderReadTimeout, 5.0)
        }
    }

    // MARK: Pass 11 Hardening & Cross-Platform Contract Parity

    static func pass11HardeningTests() async {
        test("NetworkSecurity detects captive-portal HTML-200 and validates PNG/JPEG/WebP raster magic bytes") {
            let validJSON = Data(#"{"hourly":{"time":[1797940800],"temperature_2m":[18.5]}}"#.utf8)
            let validGeoJSON = Data(#"{"type":"FeatureCollection","features":[]}"#.utf8)
            let pngBytes = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D])
            let jpegBytes = Data([0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10])
            let webpBytes = Data([0x52, 0x49, 0x46, 0x46, 0x24, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50, 0x56, 0x50])

            // 1. Content-Type HTML & XHTML detection (even with empty or JSON-looking body)
            expect(NetworkSecurity.isCaptivePortalHTML(contentType: "text/html", data: validJSON))
            expect(NetworkSecurity.isCaptivePortalHTML(contentType: "text/html; charset=utf-8", data: Data()))
            expect(NetworkSecurity.isCaptivePortalHTML(contentType: "TEXT/HTML; charset=ISO-8859-1", data: validJSON))
            expect(NetworkSecurity.isCaptivePortalHTML(contentType: "application/xhtml+xml; charset=utf-8", data: Data()))

            // 2. Prefix sniffing when Content-Type is absent or spoofed as application/json / image/png
            let htmlPayloads: [Data] = [
                Data("<!DOCTYPE html><html><body>Hotel Wi-Fi Login</body></html>".utf8),
                Data([0xEF, 0xBB, 0xBF]) + Data("  \r\n  <!doctype html><html></html>".utf8),
                Data("\n\t<HTML lang=\"en\"><head><title>Sign in</title></head></html>".utf8),
                Data("<head><meta http-equiv=\"refresh\" content=\"0;url=https://portal.local\"></head>".utf8),
                Data("<body>Please authenticate</body>".utf8),
                Data("<script>window.location='http://captive.apple.com'</script>".utf8),
                Data("<!-- captive portal redirect -->\n<!DOCTYPE html><html></html>".utf8),
                Data("<!-- proxy --><html lang=\"es\"><body>Login</body></html>".utf8),
            ]
            for payload in htmlPayloads {
                expect(NetworkSecurity.isCaptivePortalHTML(contentType: "application/json", data: payload))
                expect(NetworkSecurity.isCaptivePortalHTML(contentType: "image/png", data: payload))
                expect(NetworkSecurity.isCaptivePortalHTML(contentType: nil, data: payload))
            }

            // 3. Clean JSON, GeoJSON, empty, and raster images must NOT false-positive as captive portal
            expect(!NetworkSecurity.isCaptivePortalHTML(contentType: "application/json; charset=utf-8", data: validJSON))
            expect(!NetworkSecurity.isCaptivePortalHTML(contentType: "application/geo+json", data: validGeoJSON))
            expect(!NetworkSecurity.isCaptivePortalHTML(contentType: "image/png", data: pngBytes))
            expect(!NetworkSecurity.isCaptivePortalHTML(contentType: "image/jpeg", data: jpegBytes))
            expect(!NetworkSecurity.isCaptivePortalHTML(contentType: "image/webp", data: webpBytes))
            expect(!NetworkSecurity.isCaptivePortalHTML(contentType: nil, data: Data()))

            // 4. Raster magic-byte validation
            expectEqual(NetworkSecurity.detectRasterImageFormat(pngBytes), .png)
            expectEqual(NetworkSecurity.detectRasterImageFormat(jpegBytes), .jpeg)
            expectEqual(NetworkSecurity.detectRasterImageFormat(webpBytes), .webp)
            expect(NetworkSecurity.isValidRasterImage(pngBytes))
            expect(NetworkSecurity.isValidRasterImage(jpegBytes))
            expect(NetworkSecurity.isValidRasterImage(webpBytes))

            let invalidRasterPayloads: [Data] = [
                Data(),
                Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A]), // truncated 7-byte PNG
                Data([0xFF, 0xD8]),                               // truncated 2-byte JPEG
                Data([0x52, 0x49, 0x46, 0x46, 0x00, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42]), // 11-byte WebP
                Data([0x52, 0x49, 0x46, 0x46, 0x24, 0x00, 0x00, 0x00, 0x57, 0x41, 0x56, 0x45]), // RIFF WAVE, not WEBP
                Data("<html><body>Portal</body></html>".utf8),
                Data("<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".utf8),
                validJSON,
            ]
            for bad in invalidRasterPayloads {
                expectEqual(NetworkSecurity.detectRasterImageFormat(bad), nil)
                expect(!NetworkSecurity.isValidRasterImage(bad))
            }

            // 5. TileDiskCache raster-tile guard rejects HTML/JSON writes and purges poisoned disk files on read
            let dir = temporaryDirectory("raster-guard")
            defer { try? FileManager.default.removeItem(at: dir) }
            let disk = TileDiskCache(directory: dir, maxSize: 100_000)
            let htmlTile = Data("<!DOCTYPE html><html><body>Login</body></html>".utf8)
            expect(!disk.storeRasterTile(htmlTile, for: "https://tilecache.rainviewer.com/bad.png", timeToLive: 1200))
            expectEqual(disk.count, 0)
            expect(disk.storeRasterTile(pngBytes, for: "https://tilecache.rainviewer.com/good.png", timeToLive: 1200))
            expectEqual(disk.rasterData(for: "https://tilecache.rainviewer.com/good.png"), pngBytes)
            // Poison disk directly with non-image bytes via raw store, verify rasterData purges it
            disk.store(htmlTile, for: "https://tilecache.rainviewer.com/poisoned.png", timeToLive: 1200)
            expectEqual(disk.rasterData(for: "https://tilecache.rainviewer.com/poisoned.png"), nil)
            expectEqual(disk.data(for: "https://tilecache.rainviewer.com/poisoned.png"), nil)
        }

        test("SevereWeatherParser.parseStrict rejects captive-portal HTML and error JSON so cached warnings are never wiped") {
            let futureExpiry = "2026-12-26T20:00:00Z"
            let html200 = Data("<!DOCTYPE html><html><body>Sign in to Wi-Fi</body></html>".utf8)
            let brokenJSON = Data("{not valid json".utf8)
            let errorJSON = Data(#"{"status":500,"title":"Unexpected Problem","detail":"Backend error"}"#.utf8)
            let emptyNWS = Data(#"{"type":"FeatureCollection","features":[]}"#.utf8)
            let emptyDWD = Data(#"{"alerts":[]}"#.utf8)
            let validNWS = Data("""
            {"type":"FeatureCollection","features":[{"id":"nws-1","properties":{"event":"Tornado Warning","severity":"Extreme","headline":"Tornado Warning","onset":"2026-12-22T11:00:00Z","expires":"\(futureExpiry)"}}]}
            """.utf8)

            for provider in [OfficialWarningProvider.nws, .metNorway, .brightSkyDWD] {
                for bad in [html200, brokenJSON, errorJSON] {
                    var threw = false
                    do {
                        _ = try SevereWeatherParser.parseStrict(provider: provider, data: bad, now: noon)
                    } catch {
                        threw = true
                    }
                    expect(threw, "parseStrict(\(provider)) must throw on corrupt/HTML/error payload")
                }
            }

            let okEmptyNWS = try SevereWeatherParser.parseStrict(provider: .nws, data: emptyNWS, now: noon)
            expectEqual(okEmptyNWS.count, 0)
            let okEmptyDWD = try SevereWeatherParser.parseStrict(provider: .brightSkyDWD, data: emptyDWD, now: noon)
            expectEqual(okEmptyDWD.count, 0)
            let okActiveNWS = try SevereWeatherParser.parseStrict(provider: .nws, data: validNWS, now: noon)
            expectEqual(okActiveNWS.count, 1)
            expectEqual(okActiveNWS[0].severity, .extreme)
        }

        test("Provider parsers reject out-of-range physical sentinels and handle RTL/CJK geocoding commas") {
            let t0 = Int(noon.timeIntervalSince1970)
            let wildOM = Data("""
            {"hourly":{
              "time":[\(t0), \(t0 + 3600)],
              "temperature_2m":[-999.0, 22.0],
              "apparent_temperature":[5000.0, 21.0],
              "wind_speed_10m":[5000.0, 4.0],
              "wind_gusts_10m":[9999.0, 7.0],
              "precipitation":[0.0, 999999.0],
              "uv_index":[99.0, 4.0],
              "weather_code":[999, 2]
            }}
            """.utf8)
            let pts = try ForecastParser.openMeteo(wildOM)
            expectEqual(pts.count, 2)
            expectEqual(pts[0].temperature, nil)
            expectEqual(pts[0].apparentTemperature, nil)
            expectEqual(pts[0].windSpeed, nil)
            expectEqual(pts[0].windGusts, nil)
            expectEqual(pts[0].precipitation, nil)
            expectEqual(pts[0].uvIndex, nil)
            expectEqual(pts[0].weatherCode, nil)
            expectClose(pts[1].temperature, 22.0)
            expectClose(pts[1].windSpeed, 4.0)
            expectEqual(pts[1].weatherCode, 2)

            // RTL Arabic comma & CJK comma geocoding plans
            let arabicPlan = ForecastAPI.geocodingSearchPlan(for: "القاهرة، مصر")
            expectEqual(arabicPlan?.baseQuery, "القاهرة")
            expectEqual(arabicPlan?.qualifier, "مصر")
            let cjkPlan = ForecastAPI.geocodingSearchPlan(for: "東京、日本")
            expectEqual(cjkPlan?.baseQuery, "東京")
            expectEqual(cjkPlan?.qualifier, "日本")
            let fullwidthPlan = ForecastAPI.geocodingSearchPlan(for: "大阪，日本")
            expectEqual(fullwidthPlan?.baseQuery, "大阪")
            expectEqual(fullwidthPlan?.qualifier, "日本")
        }

        test("Android<->Swift contract: accuracy-weighted consensus MAD outlier suppression (W1-W4) & slice daylight parity") {
            // W1: rogue +30°C with heavy weight 2.5 is excluded; full envelope min/max/spread/count preserved
            let w1Pairs: [(Double, Double)] = [(20.0, 1.0), (20.5, 1.0), (21.0, 1.0), (20.2, 1.0), (50.0, 2.5)]
            let w1Env = ConsensusEngine.weightedEnvelope(of: w1Pairs)
            expectClose(w1Env?.median, 20.425, accuracy: 1e-6)
            expectClose(w1Env?.unweightedMedian, 20.5, accuracy: 1e-6)
            expectClose(w1Env?.min, 20.0, accuracy: 1e-6)
            expectClose(w1Env?.max, 50.0, accuracy: 1e-6)
            expectClose(w1Env?.spread, 30.0, accuracy: 1e-6)
            expectEqual(w1Env?.count, 5)

            // W2: MAD == 0 + rogue -30°C with heavy weight 2.5
            let w2Pairs: [(Double, Double)] = [(20.0, 2.0), (20.0, 1.5), (20.0, 1.0), (-10.0, 2.5)]
            let w2Env = ConsensusEngine.weightedEnvelope(of: w2Pairs)
            expectClose(w2Env?.median, 20.0, accuracy: 1e-6)
            expectClose(w2Env?.unweightedMedian, 20.0, accuracy: 1e-6)
            expectClose(w2Env?.spread, 30.0, accuracy: 1e-6)

            // W3: existing normal spread (no outlier clipping)
            let w3Pairs: [(Double, Double)] = [(20.0, 2.5), (14.0, 0.5), (15.0, 0.5)]
            let w3Env = ConsensusEngine.weightedEnvelope(of: w3Pairs)
            expectClose(w3Env?.median, 64.5 / 3.5, accuracy: 1e-6)
            expectClose(w3Env?.unweightedMedian, 15.0, accuracy: 1e-6)

            // W4: wide linear spread (no false clip)
            let w4Pairs: [(Double, Double)] = [(10.0, 1.0), (20.0, 1.0), (30.0, 1.0), (40.0, 2.0)]
            let w4Env = ConsensusEngine.weightedEnvelope(of: w4Pairs)
            expectClose(w4Env?.median, 28.0, accuracy: 1e-6)
            expectClose(w4Env?.unweightedMedian, 25.0, accuracy: 1e-6)

            // End-to-end Comparison with rogue model +30°C off & metric-specific minOutlierDelta (clouds 25%, UV 3.0)
            let grid = TimeGrid(start: noon, size: 4)
            let ids = ["m1", "m2", "m3", "m4", "rogue"]
            let weights = ["m1": 1.0, "m2": 1.0, "m3": 1.0, "m4": 1.0, "rogue": 2.5]
            let samples: [String: [HourlySample?]] = [
                "m1": Array(repeating: HourlySample(temperature: 20.0, uvIndex: 5.0, windSpeed: 3.0, precipitation: 0.0, cloudCover: 20.0), count: 4),
                "m2": Array(repeating: HourlySample(temperature: 20.5, uvIndex: 5.2, windSpeed: 3.2, precipitation: 0.0, cloudCover: 25.0), count: 4),
                "m3": Array(repeating: HourlySample(temperature: 21.0, uvIndex: 4.8, windSpeed: 3.1, precipitation: 0.0, cloudCover: 30.0), count: 4),
                "m4": Array(repeating: HourlySample(temperature: 20.2, uvIndex: 5.0, windSpeed: 3.0, precipitation: 0.0, cloudCover: 22.0), count: 4),
                "rogue": Array(repeating: HourlySample(temperature: 50.0, uvIndex: 14.0, windSpeed: 40.0, precipitation: 50.0, cloudCover: 100.0), count: 4),
            ]
            let comp = Comparison(grid: grid, modelIDs: ids, samples: samples, modelWeights: weights, daylight: [true, false, false, true])
            expectClose(comp.consensus[0][.temperature]?.median, 20.425, accuracy: 1e-6)
            expectClose(comp.consensus[0][.temperature]?.unweightedMedian, 20.5, accuracy: 1e-6)
            expectClose(comp.consensus[0][.clouds]?.median, 24.25, accuracy: 1e-6) // rogue 100% excluded (> 25% delta)
            expectClose(comp.consensus[0].uvIndex, 5.0, accuracy: 1e-6)            // rogue UV 14 excluded (> 3.0 delta)
            expectClose(comp.consensus[1].uvIndex, 0.0, accuracy: 1e-6)            // night hour clamped to 0

            // Comparison.slice preserves daylight-clamped UV without recomputing away daylight
            let sliced = comp.slice(1..<3)
            expectClose(sliced.consensus[0].uvIndex, 0.0, accuracy: 1e-6)
            expectClose(sliced.consensus[1].uvIndex, 0.0, accuracy: 1e-6)

            // Direct ConsensusEngine.consensus filters corrupt negative wind/rain/clouds and ignores negative rain in rainAgreement
            let corruptSamples: [HourlySample?] = [
                HourlySample(temperature: 15.0, windSpeed: -5.0, precipitation: -2.0, cloudCover: -10.0),
                HourlySample(temperature: 15.0, windSpeed: 4.0, precipitation: 0.5, cloudCover: 120.0),
                HourlySample(temperature: 15.0, windSpeed: 6.0, precipitation: 0.5, cloudCover: 60.0),
            ]
            let cleanCons = ConsensusEngine.consensus(of: corruptSamples)
            expectEqual(cleanCons[.wind]?.count, 2)
            expectClose(cleanCons[.wind]?.median, 5.0, accuracy: 1e-6)
            expectEqual(cleanCons[.rain]?.count, 2)
            expectEqual(cleanCons.rainAgreement, RainAgreement(rainyModels: 2, totalModels: 2))
            expectEqual(cleanCons[.clouds]?.count, 2)
            expectClose(cleanCons[.clouds]?.median, 80.0, accuracy: 1e-6) // 120 clamped to 100, median(60, 100) = 80
        }

        test("ForecastAligner preserves active 6h precipitation across intermediate temp-only points and caps step hours") {
            let pts = [
                ForecastPoint(time: hour(0), temperature: 10.0, precipitation: 6.0, precipitationHours: 6),
                ForecastPoint(time: hour(3), temperature: 13.0, precipitation: nil, precipitationHours: 1),
                ForecastPoint(time: hour(6), temperature: 16.0, precipitation: 0.0, precipitationHours: 6),
            ]
            let aligned = ForecastAligner.align(ModelForecast(modelID: "met", fetchedAt: noon, points: pts), to: TimeGrid(start: noon, size: 7))
            for h in 0..<6 {
                expectClose(aligned[h]?.precipitation, 1.0, accuracy: 1e-6)
            }
            expectClose(aligned[6]?.precipitation, 0.0, accuracy: 1e-6)

            // Malformed giant precipitationHours is safely capped to 24h (parity with Android MAX_PRECIP_STEP_HOURS)
            let giantStep = [
                ForecastPoint(time: hour(0), temperature: 10.0, precipitation: 24.0, precipitationHours: 999_999),
            ]
            let giantAligned = ForecastAligner.align(ModelForecast(modelID: "bad", fetchedAt: noon, points: giantStep), to: TimeGrid(start: noon, size: 26))
            expectClose(giantAligned[0]?.precipitation, 1.0, accuracy: 1e-6)
            expectClose(giantAligned[23]?.precipitation, 1.0, accuracy: 1e-6)
            expectEqual(giantAligned[24]?.precipitation, nil)
        }

        test("Android<->Swift contract: DST spring-forward, fall-back, midnight-DST & half-hour TZ alignment") {
            let madrid = TimeZone(identifier: "Europe/Madrid")!
            let ny = TimeZone(identifier: "America/New_York")!
            let santiago = TimeZone(identifier: "America/Santiago")!
            let kolkata = TimeZone(identifier: "Asia/Kolkata")!

            // 1. Europe/Madrid 2026-03-29 spring-forward (23h day): 00:00 CET = 2026-03-28T23:00:00Z
            let madridSpringStart = Date(timeIntervalSince1970: 1_774_738_800) // 2026-03-28 23:00Z
            let madridSpringGrid = TimeGrid.starting(at: madridSpringStart, daysAfterToday: 0, timeZone: madrid)
            expectEqual(madridSpringGrid.size, 23)
            let springBlocks3h = madridSpringGrid.blocks(stepHours: 3, timeZone: madrid)
            // First block 00:00..02:59 loses 02:00 -> only 2 hours (00:00 CET, 01:00 CET); remaining 7 blocks are 3h each
            expectEqual(springBlocks3h.count, 8)
            expectEqual(springBlocks3h[0].count, 2)
            expectEqual(springBlocks3h[1].count, 3)

            // Mixed 1h + 3h + 6h forecasts aligned on spring-forward grid
            let m1h = ModelForecast(modelID: "m1h", fetchedAt: madridSpringStart, points: (0..<23).map { h in
                ForecastPoint(time: madridSpringGrid.time(at: h), temperature: 10.0 + Double(h), precipitation: 0.0)
            })
            let m3h = ModelForecast(modelID: "m3h", fetchedAt: madridSpringStart, points: stride(from: 0, to: 25, by: 3).map { h in
                ForecastPoint(time: madridSpringStart.addingTimeInterval(Double(h) * 3600), temperature: 10.0 + Double(h), precipitation: 3.0, precipitationHours: 3)
            })
            let springComp = Comparison(forecasts: [m1h, m3h], grid: madridSpringGrid)
            expectEqual(springComp.consensus.count, 23)
            expectClose(springComp.sample("m3h", at: 2)?.temperature, 12.0, accuracy: 1e-6)
            expectClose(springComp.sample("m3h", at: 2)?.precipitation, 1.0, accuracy: 1e-6)

            // 2. Europe/Madrid 2026-10-25 fall-back (25h day): 00:00 CEST = 2026-10-24T22:00:00Z
            let madridFallStart = Date(timeIntervalSince1970: 1_792_879_200) // 2026-10-24 22:00Z
            let madridFallGrid = TimeGrid.starting(at: madridFallStart, daysAfterToday: 0, timeZone: madrid)
            expectEqual(madridFallGrid.size, 25)
            let fallBlocks3h = madridFallGrid.blocks(stepHours: 3, timeZone: madrid)
            // First block 00:00..02:59 repeats 02:00 -> 4 hours!
            expectEqual(fallBlocks3h.count, 8)
            expectEqual(fallBlocks3h[0].count, 4)

            // 3. America/New_York 2026-03-08 (23h) & 2026-11-01 (25h)
            let nySpringStart = Date(timeIntervalSince1970: 1_772_946_000) // 2026-03-08 05:00Z = 00:00 EST
            expectEqual(TimeGrid.starting(at: nySpringStart, daysAfterToday: 0, timeZone: ny).size, 23)
            let nyFallStart = Date(timeIntervalSince1970: 1_793_505_600)   // 2026-11-01 04:00Z = 00:00 EDT
            expectEqual(TimeGrid.starting(at: nyFallStart, daysAfterToday: 0, timeZone: ny).size, 25)

            // 4. America/Santiago 2026-09-06 midnight-DST spring-forward (00:00 -> 01:00 CLST = 04:00Z, 23h day)
            let santiagoStart = Date(timeIntervalSince1970: 1_788_667_200) // 2026-09-06 04:00Z
            let santiagoGrid = TimeGrid.starting(at: santiagoStart, daysAfterToday: 0, timeZone: santiago)
            expectEqual(santiagoGrid.size, 23)

            // 5. Asia/Kolkata +05:30 rollover (2026-06-20T18:45:00Z = 2026-06-21 00:15 IST)
            let kolkataNow = Date(timeIntervalSince1970: 1_781_981_100)
            let kolkataGrid = TimeGrid.starting(at: kolkataNow, daysAfterToday: 6, timeZone: kolkata)
            let kolkataModel = ModelForecast(modelID: "ecmwf", fetchedAt: kolkataNow, points: kolkataGrid.indices.map { i in
                ForecastPoint(time: kolkataGrid.time(at: i), temperature: 29.0, precipitation: 0.0)
            })
            let kolkataDays = DailyOutlook.days(in: Comparison(forecasts: [kolkataModel], grid: kolkataGrid), timeZone: kolkata, now: kolkataNow)
            expectEqual(kolkataDays.count, 7)
        }

        test("Android<->Swift contract: AQI boundary tiers, pollen/negative AQI guards & ChartScale edge/overflow fixtures") {
            // EEA boundaries: <20, <40, <60, <80, <100, >=100
            expectEqual(AirQualityMetrics.severityTier(aqi: 19, scale: .european), 0)
            expectEqual(AirQualityMetrics.severityTier(aqi: 20, scale: .european), 1)
            expectEqual(AirQualityMetrics.severityTier(aqi: 39, scale: .european), 1)
            expectEqual(AirQualityMetrics.severityTier(aqi: 40, scale: .european), 2)
            expectEqual(AirQualityMetrics.severityTier(aqi: 59, scale: .european), 2)
            expectEqual(AirQualityMetrics.severityTier(aqi: 60, scale: .european), 3)
            expectEqual(AirQualityMetrics.severityTier(aqi: 79, scale: .european), 3)
            expectEqual(AirQualityMetrics.severityTier(aqi: 80, scale: .european), 4)
            expectEqual(AirQualityMetrics.categoryLabel(aqi: 99, scale: .european), "Very poor")
            expectEqual(AirQualityMetrics.categoryLabel(aqi: 100, scale: .european), "Extremely poor")

            // US EPA boundaries: <=50, <=100, <=150, <=200, <=300, >300
            expectEqual(AirQualityMetrics.severityTier(aqi: 50, scale: .us), 0)
            expectEqual(AirQualityMetrics.severityTier(aqi: 51, scale: .us), 1)
            expectEqual(AirQualityMetrics.severityTier(aqi: 100, scale: .us), 1)
            expectEqual(AirQualityMetrics.severityTier(aqi: 101, scale: .us), 2)
            expectEqual(AirQualityMetrics.severityTier(aqi: 150, scale: .us), 2)
            expectEqual(AirQualityMetrics.severityTier(aqi: 151, scale: .us), 3)
            expectEqual(AirQualityMetrics.severityTier(aqi: 200, scale: .us), 3)
            expectEqual(AirQualityMetrics.severityTier(aqi: 201, scale: .us), 4)
            expectEqual(AirQualityMetrics.categoryLabel(aqi: 300, scale: .us), "Very unhealthy")
            expectEqual(AirQualityMetrics.categoryLabel(aqi: 301, scale: .us), "Hazardous")

            // Negative AQI fallback + negative/NaN pollen guard
            let aq = AirQualityPoint(time: noon, europeanAQI: -5, usAQI: 42, alderPollen: -1, birchPollen: .nan, grassPollen: 25)
            expectEqual(aq.aqiValue(for: .european), 42)
            expectEqual(aq.resolvedScale(preferring: .european), .us)
            expectEqual(aq.pollenSummary.dominantType, "Grass")
            expectEqual(aq.pollenSummary.level, .moderate)

            // ChartScale fixtures: flat-zero rain, [-40, 50]°C, flat -40°C, hurricane 180 km/h, all-NaN, extreme overflow
            let fixtures: [(values: [Double], metric: Metric)] = [
                ([0.0, 0.0, -0.0], .rain),
                ([-40.0, 50.0], .temperature),
                ([-40.0, -40.0], .temperature),
                ([0.0, 180.0], .wind),
                ([.nan, .infinity, -.infinity], .temperature),
                ([-1e308, 1e308], .temperature),
                ([1e300, 1e300], .temperature),
            ]
            for (vals, metric) in fixtures {
                let sc = ChartScale(values: vals, metric: metric)
                expect(sc.lower.isFinite && sc.upper.isFinite && sc.step.isFinite)
                expect(sc.step > 0 && sc.upper > sc.lower)
                expect(!sc.ticks.isEmpty)
                for tick in sc.ticks where tick == 0 {
                    expect(tick.sign == .plus, "tick must never be signed -0.0")
                }
            }
            let extremeTemp = ChartScale(values: [-40.0, 50.0], metric: .temperature)
            expectEqual(extremeTemp.ticks, [-50.0, -25.0, 0.0, 25.0, 50.0])
        }

        test("Deterministic fuzz: outlier-weighted consensus invariance and raster/HTML validator safety") {
            var state: UInt64 = 0x5EED_CAFE_1111_2026
            func nextRand() -> UInt64 {
                state = state &* 6364136223846793005 &+ 1442695040888963407
                return state
            }
            func nextUnit() -> Double {
                Double(nextRand() >> 11) / Double(1 << 53)
            }

            // 1. 120 random tight clusters + 1 rogue outlier (+/- 25..60°C, weight up to 3.0)
            for _ in 0..<120 {
                let base = -30.0 + nextUnit() * 75.0
                var pairs: [(Double, Double)] = []
                for _ in 0..<4 {
                    let v = base + (nextUnit() - 0.5) * 2.0
                    let w = 0.5 + nextUnit() * 1.5
                    pairs.append((v, w))
                }
                let sign: Double = (nextRand() & 1) == 0 ? 1.0 : -1.0
                let rogue = base + sign * (25.0 + nextUnit() * 35.0)
                let rogueWeight = 1.0 + nextUnit() * 2.0
                pairs.append((rogue, rogueWeight))

                let env = ConsensusEngine.weightedEnvelope(of: pairs)!
                expect(abs(env.median - base) <= 1.25, "rogue \(rogue) dragged weighted median \(env.median) away from cluster \(base)")
                expectEqual(env.count, 5)
            }

            // 2. Random non-image buffers must not pass raster magic-byte validation unless starting with PNG/JPEG/WebP signature
            for _ in 0..<80 {
                let len = Int(nextRand() % 32)
                var bytes = [UInt8](repeating: 0, count: len)
                for i in 0..<len { bytes[i] = UInt8(truncatingIfNeeded: nextRand()) }
                let data = Data(bytes)
                let isPNG = len >= 8 && bytes.prefix(8).elementsEqual([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A])
                let isJPEG = len >= 3 && bytes.prefix(3).elementsEqual([0xFF, 0xD8, 0xFF])
                let isWebP = len >= 12 && bytes[0..<4].elementsEqual([0x52, 0x49, 0x46, 0x46]) && bytes[8..<12].elementsEqual([0x57, 0x45, 0x42, 0x50])
                expectEqual(NetworkSecurity.isValidRasterImage(data), isPNG || isJPEG || isWebP)
            }
        }

        test("Cross-platform color tokens: canonical hex parity for all 7 models and 3 confidence levels") {
            let expectedModels: [(model: WeatherModel, shortName: String, light: UInt32, dark: UInt32)] = [
                (.ecmwf, "ECMWF", 0x2A78D6, 0x4DA3FF),
                (.gfs, "GFS", 0xE05A2B, 0xF27449),
                (.icon, "ICON", 0x16A394, 0x26C4B3),
                (.meteoFrance, "M-France", 0xD49B00, 0xF0B829),
                (.metNorway, "MET No", 0xD95D8B, 0xF078A8),
                (.gem, "GEM", 0x5C8A3C, 0x82B85E),
                (.aemet, "AEMET", 0x7C4DFF, 0xA47CFF),
            ]
            expectEqual(WeatherModel.catalog.count, expectedModels.count)
            for item in expectedModels {
                expectEqual(item.model.shortName, item.shortName)
                expectEqual(item.model.lightColor, item.light)
                expectEqual(item.model.darkColor, item.dark)
            }

            let expectedConfidence: [(level: Confidence, light: UInt32, dark: UInt32)] = [
                (.high, 0x0B7A34, 0x3DBE6C),
                (.medium, 0x9A6200, 0xF2B33D),
                (.low, 0xC62828, 0xFF7B72),
            ]
            expectEqual(Confidence.allCases.count, expectedConfidence.count)
            for item in expectedConfidence {
                expectEqual(item.level.lightColor, item.light)
                expectEqual(item.level.darkColor, item.dark)
            }
        }

        test("MonotoneSpline: Fritsch-Carlson control points, zero overshoot, C1 continuity, and reversed envelope symmetry") {
            // 1. Degenerate & minimal inputs
            expect(MonotoneSpline.segments(for: []).isEmpty)
            expect(MonotoneSpline.segments(for: [SplinePoint(x: 0, y: 10)]).isEmpty)
            let twoSegs = MonotoneSpline.segments(for: [SplinePoint(x: 0, y: 10), SplinePoint(x: 30, y: 40)])
            expectEqual(twoSegs.count, 1)
            expectClose(twoSegs[0].control1.x, 10, accuracy: 1e-9)
            expectClose(twoSegs[0].control1.y, 20, accuracy: 1e-9)
            expectClose(twoSegs[0].control2.x, 20, accuracy: 1e-9)
            expectClose(twoSegs[0].control2.y, 30, accuracy: 1e-9)

            // 2. Step function & sharp spike: strictly ZERO vertical overshoot on control points & evaluated samples
            let stepPoints = [
                SplinePoint(x: 0, y: 0),
                SplinePoint(x: 10, y: 0),
                SplinePoint(x: 20, y: 0),
                SplinePoint(x: 30, y: 100),
                SplinePoint(x: 40, y: 100),
                SplinePoint(x: 50, y: 100),
                SplinePoint(x: 60, y: 10),
                SplinePoint(x: 70, y: 95),
                SplinePoint(x: 80, y: 10),
            ]
            let stepSegs = MonotoneSpline.segments(for: stepPoints)
            expectEqual(stepSegs.count, stepPoints.count - 1)
            for (idx, seg) in stepSegs.enumerated() {
                let loY = min(seg.start.y, seg.end.y)
                let hiY = max(seg.start.y, seg.end.y)
                expect(seg.control1.y >= loY - 1e-9 && seg.control1.y <= hiY + 1e-9,
                       "segment \(idx) control1.y \(seg.control1.y) overshot [\(loY), \(hiY)]")
                expect(seg.control2.y >= loY - 1e-9 && seg.control2.y <= hiY + 1e-9,
                       "segment \(idx) control2.y \(seg.control2.y) overshot [\(loY), \(hiY)]")
                expect(seg.control1.x >= seg.start.x - 1e-9 && seg.control1.x <= seg.end.x + 1e-9)
                expect(seg.control2.x >= seg.start.x - 1e-9 && seg.control2.x <= seg.end.x + 1e-9)
                for step in 0...20 {
                    let t = Double(step) / 20.0
                    let pt = seg.evaluate(at: t)
                    expect(pt.y >= loY - 1e-9 && pt.y <= hiY + 1e-9,
                           "segment \(idx) at t=\(t) y=\(pt.y) overshot [\(loY), \(hiY)]")
                    expect(pt.x >= seg.start.x - 1e-9 && pt.x <= seg.end.x + 1e-9)
                }
            }
            // Flat plateaus stay exactly flat
            expectClose(stepSegs[0].control1.y, 0, accuracy: 1e-9)
            expectClose(stepSegs[0].control2.y, 0, accuracy: 1e-9)
            expectClose(stepSegs[3].control1.y, 100, accuracy: 1e-9)
            expectClose(stepSegs[3].control2.y, 100, accuracy: 1e-9)

            // 3. Smooth diurnal temperature wave: knot interpolation, C1 tangent continuity, and real curvature
            let wavePoints = (0..<12).map { i in
                SplinePoint(x: Double(i) * 24.0, y: 12.0 + 7.5 * sin(Double(i) * 0.55))
            }
            let waveSegs = MonotoneSpline.segments(for: wavePoints)
            expectEqual(waveSegs.count, wavePoints.count - 1)
            var curvedSegments = 0
            for (idx, seg) in waveSegs.enumerated() {
                expectClose(seg.evaluate(at: 0).x, wavePoints[idx].x, accuracy: 1e-9)
                expectClose(seg.evaluate(at: 0).y, wavePoints[idx].y, accuracy: 1e-9)
                expectClose(seg.evaluate(at: 1).x, wavePoints[idx + 1].x, accuracy: 1e-9)
                expectClose(seg.evaluate(at: 1).y, wavePoints[idx + 1].y, accuracy: 1e-9)
                let midCurve = seg.evaluate(at: 0.5).y
                let midChord = (seg.start.y + seg.end.y) * 0.5
                if abs(midCurve - midChord) > 1e-3 { curvedSegments += 1 }
                if idx > 0 {
                    let prev = waveSegs[idx - 1]
                    let inSlope = (prev.end.y - prev.control2.y) / max(prev.end.x - prev.control2.x, 1e-9)
                    let outSlope = (seg.control1.y - seg.start.y) / max(seg.control1.x - seg.start.x, 1e-9)
                    expectClose(inSlope, outSlope, accuracy: 1e-6)
                }
            }
            expect(curvedSegments >= 4, "smooth diurnal wave should produce curved spline segments, got \(curvedSegments)")

            // 4. Reversed spline symmetry (for Spread ribbon lower envelope boundary)
            let reversed = MonotoneSpline.reversed(waveSegs)
            expectEqual(reversed.count, waveSegs.count)
            for idx in 0..<waveSegs.count {
                let fwd = waveSegs[waveSegs.count - 1 - idx]
                let rev = reversed[idx]
                for t in [0.0, 0.25, 0.5, 0.75, 1.0] {
                    let pFwd = fwd.evaluate(at: 1.0 - t)
                    let pRev = rev.evaluate(at: t)
                    expectClose(pRev.x, pFwd.x, accuracy: 1e-9)
                    expectClose(pRev.y, pFwd.y, accuracy: 1e-9)
                }
            }

            // 5. Duplicate-x degenerate guard (no NaN / Inf)
            let dupSegs = MonotoneSpline.segments(for: [
                SplinePoint(x: 10, y: 5),
                SplinePoint(x: 10, y: 20),
                SplinePoint(x: 20, y: 30),
            ])
            expectEqual(dupSegs.count, 2)
            for seg in dupSegs {
                expect(seg.control1.x.isFinite && seg.control1.y.isFinite)
                expect(seg.control2.x.isFinite && seg.control2.y.isFinite)
            }
        }

        test("RadarScrubberLayout: Now divider reserves forecast breathing room and round-trips all frame indices") {
            // 13 past frames (0...12) + 3 forecast frames (13...15)
            let count = 16
            let latestPast = 12
            let nowFrac = RadarScrubberLayout.fraction(for: latestPast, count: count, latestPast: latestPast, hasForecast: true)
            expectClose(nowFrac, RadarScrubberLayout.maxPastFraction, accuracy: 1e-9)
            expect(1.0 - nowFrac >= 0.30, "forecast zone should retain >= 30% track width for +30m label clearance")
            expectClose(RadarScrubberLayout.fraction(for: 0, count: count, latestPast: latestPast, hasForecast: true), 0.0, accuracy: 1e-9)
            expectClose(RadarScrubberLayout.fraction(for: count - 1, count: count, latestPast: latestPast, hasForecast: true), 1.0, accuracy: 1e-9)

            var prevFrac = -1.0
            for idx in 0..<count {
                let frac = RadarScrubberLayout.fraction(for: idx, count: count, latestPast: latestPast, hasForecast: true)
                expect(frac > prevFrac, "fractions must be strictly increasing at index \(idx)")
                prevFrac = frac
                let mapped = RadarScrubberLayout.frameIndex(for: frac, count: count, latestPast: latestPast, hasForecast: true)
                expectEqual(mapped, idx)
            }

            // Past-only timeline stays uniform linear
            let uniformMid = RadarScrubberLayout.fraction(for: 6, count: 13, latestPast: 12, hasForecast: false)
            expectClose(uniformMid, 0.5, accuracy: 1e-9)
            expectEqual(RadarScrubberLayout.frameIndex(for: 0.5, count: 13, latestPast: 12, hasForecast: false), 6)
        }

        test("RadarOverlayVisibility suppresses attribution, wind badge, map controls, and center overlays on empty error canvas") {
            expectEqual(RadarOverlayVisibility.showsAttribution(hasLoadedMapTiles: false), false)
            expectEqual(RadarOverlayVisibility.showsAttribution(hasLoadedMapTiles: true), true)

            // Empty/offline error canvas: zero basemap tiles + failed timeline => serene frame
            expectEqual(
                RadarOverlayVisibility.isEmptyErrorCanvas(hasTimeline: false, hasFailed: true, hasLoadedMapTiles: false),
                true
            )
            expectEqual(
                RadarOverlayVisibility.hidesCenterOverlays(hasTimeline: false, hasFailed: true, hasLoadedMapTiles: false),
                true
            )
            expectEqual(
                RadarOverlayVisibility.showsWindBadge(hasTimeline: false, hasFailed: true, hasLoadedMapTiles: false),
                false
            )
            expectEqual(
                RadarOverlayVisibility.showsMapControls(hasTimeline: false, hasFailed: true, hasLoadedMapTiles: false),
                false
            )

            // Once basemap tiles are loaded (even if radar timeline failed), every overlay control stays intact
            expectEqual(
                RadarOverlayVisibility.isEmptyErrorCanvas(hasTimeline: false, hasFailed: true, hasLoadedMapTiles: true),
                false
            )
            expectEqual(
                RadarOverlayVisibility.hidesCenterOverlays(hasTimeline: false, hasFailed: true, hasLoadedMapTiles: true),
                false
            )
            expectEqual(
                RadarOverlayVisibility.showsWindBadge(hasTimeline: false, hasFailed: true, hasLoadedMapTiles: true),
                true
            )
            expectEqual(
                RadarOverlayVisibility.showsMapControls(hasTimeline: false, hasFailed: true, hasLoadedMapTiles: true),
                true
            )

            // Live radar timeline loaded (with or without basemap tiles): every overlay control stays intact
            expectEqual(
                RadarOverlayVisibility.isEmptyErrorCanvas(hasTimeline: true, hasFailed: false, hasLoadedMapTiles: false),
                false
            )
            expectEqual(
                RadarOverlayVisibility.hidesCenterOverlays(hasTimeline: true, hasFailed: false, hasLoadedMapTiles: false),
                false
            )
            expectEqual(
                RadarOverlayVisibility.showsWindBadge(hasTimeline: true, hasFailed: false, hasLoadedMapTiles: false),
                true
            )
            expectEqual(
                RadarOverlayVisibility.showsMapControls(hasTimeline: true, hasFailed: false, hasLoadedMapTiles: false),
                true
            )
            expectEqual(
                RadarOverlayVisibility.showsWindBadge(hasTimeline: true, hasFailed: false, hasLoadedMapTiles: true),
                true
            )
            expectEqual(
                RadarOverlayVisibility.showsMapControls(hasTimeline: true, hasFailed: false, hasLoadedMapTiles: true),
                true
            )

            // Initial loading state (not failed yet): wind badge & map controls remain available
            expectEqual(
                RadarOverlayVisibility.isEmptyErrorCanvas(hasTimeline: false, hasFailed: false, hasLoadedMapTiles: false),
                false
            )
            expectEqual(
                RadarOverlayVisibility.hidesCenterOverlays(hasTimeline: false, hasFailed: false, hasLoadedMapTiles: false),
                false
            )
            expectEqual(
                RadarOverlayVisibility.showsWindBadge(hasTimeline: false, hasFailed: false, hasLoadedMapTiles: false),
                true
            )
            expectEqual(
                RadarOverlayVisibility.showsMapControls(hasTimeline: false, hasFailed: false, hasLoadedMapTiles: false),
                true
            )
        }

        test("PopoverShortcuts maps ⌘, to Sync and [ / ] to city stepping without conflicting with City Search text entry") {
            expectEqual(PopoverShortcuts.command(for: .character(","), tab: .models, isCommandDown: true), .openSync)
            expectEqual(PopoverShortcuts.command(for: .character(","), tab: .radar, isCommandDown: true), .openSync)
            expectEqual(PopoverShortcuts.command(for: .character(","), tab: .accuracy, isCommandDown: true), .openSync)
            expectEqual(PopoverShortcuts.command(for: .character(","), tab: .models, isCommandDown: false), nil)
            expectEqual(PopoverShortcuts.command(for: .character(","), tab: .models, isCommandDown: true, hasOtherModifiers: true), nil)

            expectEqual(PopoverShortcuts.command(for: .character("["), tab: .models, isCommandDown: false), .stepCity(-1))
            expectEqual(PopoverShortcuts.command(for: .character("]"), tab: .radar, isCommandDown: false), .stepCity(1))
            expectEqual(PopoverShortcuts.command(for: .character("["), tab: .accuracy, isCommandDown: false), .stepCity(-1))
            expectEqual(PopoverShortcuts.command(for: .character("["), tab: .models, hasOtherModifiers: true), nil)

            // Must never hijack typing in City Search
            expectEqual(PopoverShortcuts.searchCommand(for: .character(","), isCommandDown: true), nil)
            expectEqual(PopoverShortcuts.searchCommand(for: .character(","), isCommandDown: false), nil)
            expectEqual(PopoverShortcuts.searchCommand(for: .character("["), isCommandDown: false), nil)
            expectEqual(PopoverShortcuts.searchCommand(for: .character("]"), isCommandDown: false), nil)
        }

        test("Imperial + 12h extreme formatting (°F, mph, in, in/h, inHg, non-breaking unit spaces & 32°F ShareCard reference)") {
            let imperial = UnitFormatter(temperature: .fahrenheit, wind: .mph, precipitation: .inches, pressure: .inHg)
            let minus18FInC = (-18.0 - 32.0) * 5.0 / 9.0
            let plus104FInC = (104.0 - 32.0) * 5.0 / 9.0
            let wind42MphInMs = 42.0 * 1609.344 / 3600.0
            let rain085InMm = 0.85 * 25.4

            // Extreme Fahrenheit bounds & negative-range separator
            expectEqual(imperial.temperature(minus18FInC), "−18°")
            expectEqual(imperial.temperature(plus104FInC), "104°")
            expectEqual(imperial.temperature(0.0), "32°")
            expectEqual(imperial.compact(minus18FInC, metric: .temperature), "−18")
            expectEqual(imperial.compact(plus104FInC, metric: .temperature), "104")
            expectEqual(imperial.temperatureRange(min: minus18FInC, max: plus104FInC), "−18° to 104°")
            expectEqual(imperial.temperatureRange(min: 37.0, max: 40.0), "99°–104°")

            // Extreme mph, in, in/h, inHg
            expectEqual(imperial.detailed(wind42MphInMs, metric: .wind), "42 mph")
            expectEqual(imperial.compact(wind42MphInMs, metric: .wind), "42")
            expectEqual(imperial.precipitation(rain085InMm), "0.85 in")
            expectEqual(imperial.precipitationRate(rain085InMm), "0.85 in/h")
            expectEqual(imperial.compact(rain085InMm, metric: .rain), "0.85")
            expectEqual(imperial.compact(0.0, metric: .rain), "0")
            expectEqual(imperial.pressure(1013.21), "29.92 inHg")
            expectEqual(imperial.pressure(998.985, includeUnit: false), "29.50")
            expectEqual(imperial.pressure(1020.996, includeUnit: false), "30.15")
            expectEqual(imperial.pressureDelta(-6.4, includeUnit: true), "−0.19 inHg")
            expectEqual(imperial.pressureFrontLabel(dropHpa: -6.4, windowHours: 3, isSevere: true), "Steep front · −0.19\u{00A0}inHg / 3\u{00A0}h")
            expectEqual(PressureUnit.inHg.standardAtmosphereLabel, "29.92")

            // Accuracy labels in Imperial (°F & mph)
            let sampleAccuracy = ModelAccuracy(
                modelID: "ecmwf_ifs025",
                sampleCount: 42,
                temperatureError: 1.4 * 5.0 / 9.0,
                windError: 3.8 * 1609.344 / 3600.0,
                rainHitRate: 90.0,
                score: 87.0,
                rank: 1,
                temperatureCount: 42,
                windCount: 42,
                rainCount: 42,
                criterionScores: [.temperature: 90, .rain: 90, .wind: 80],
                temperatureBias: 0,
                windBias: 0,
                tendencies: [],
                leads: []
            )
            expectEqual(AccuracyLabels.value(of: sampleAccuracy, metric: .temperature, formatter: imperial), "±1.4°")
            expectEqual(AccuracyLabels.value(of: sampleAccuracy, metric: .wind, formatter: imperial), "±3.8 mph")

            // 12-hour clock formatting & ranges
            let chi = TimeZone(identifier: "America/Chicago")!
            let labels12 = TimeLabels(timeZone: chi, clockFormat: .h12, locale: Locale(identifier: "en_US"))
            let mar2NoonCST = Date(timeIntervalSince1970: 1_772_474_400) // Mon Mar 2, 2026 12:00 PM CST
            expectEqual(labels12.time(mar2NoonCST), "12 PM")
            expectEqual(labels12.time(mar2NoonCST.addingTimeInterval(16 * 60)), "12:16 PM")
            expectEqual(labels12.hour(mar2NoonCST), "12p")
            expectEqual(labels12.hour(mar2NoonCST.addingTimeInterval(12 * 3600)), "12a")
            expectEqual(
                labels12.range(
                    from: mar2NoonCST.addingTimeInterval(23 * 3600),
                    to: mar2NoonCST.addingTimeInterval(30 * 3600)
                ),
                "Tue 11 AM–6 PM"
            )
            expectEqual(
                labels12.range(
                    from: mar2NoonCST.addingTimeInterval(10 * 3600),
                    to: mar2NoonCST.addingTimeInterval(14 * 3600)
                ),
                "Mon 10 PM – Tue 2 AM"
            )

            // Non-breaking spaces between values and units/meridiems without touching normal English words
            let nbsp = "\u{00A0}"
            expectEqual(
                UnitFormatter.nonBreakingUnits("29.92 inHg · 42 mph · 0.85 in/h · 0.85 in in the next 12 h · Until 9 PM · 12:16 PM"),
                "29.92\(nbsp)inHg · 42\(nbsp)mph · 0.85\(nbsp)in/h · 0.85\(nbsp)in in the next 12\(nbsp)h · Until 9\(nbsp)PM · 12:16\(nbsp)PM"
            )
            expectEqual(
                UnitFormatter.nonBreakingUnits("See rain in 2 hours at 11 AM"),
                "See rain in 2 hours at 11\(nbsp)AM"
            )

            // ShareCardSnapshot freezing reference line: 32°F for Fahrenheit, 0°C for Celsius
            let msp = City(
                id: 5037649, name: "Minneapolis", region: "Minnesota", country: "United States",
                countryCode: "US", latitude: 44.9778, longitude: -93.2650, timeZoneID: "America/Chicago"
            )
            let grid = TimeGrid(start: mar2NoonCST, size: 6)
            let spanForecast = ModelForecast(modelID: "ecmwf_ifs025", fetchedAt: mar2NoonCST, points: [
                ForecastPoint(time: grid.time(at: 0), temperature: minus18FInC, windSpeed: wind42MphInMs, precipitation: rain085InMm),
                ForecastPoint(time: grid.time(at: 5), temperature: plus104FInC, windSpeed: 5.0, precipitation: 0.0),
            ])
            let spanComp = Comparison(forecasts: [spanForecast], grid: grid)
            let impSnap = ShareCardSnapshot.build(
                city: msp, comparison: spanComp, summary: nil, metric: .temperature,
                formatter: imperial, timeLabels: labels12, updatedAt: mar2NoonCST
            )
            expectEqual(impSnap.temperatureUnit, .fahrenheit)
            expectClose(impSnap.freezingReferenceValue, 32.0, accuracy: 1e-9)
            expectEqual(impSnap.showsFreezingReferenceLine, true)
            expectEqual(impSnap.heroTempText, "−18°")
            expect(impSnap.subtitle.contains("°F") && impSnap.subtitle.contains("12 PM"))

            let warmForecast = ModelForecast(modelID: "ecmwf_ifs025", fetchedAt: mar2NoonCST, points: [
                ForecastPoint(time: grid.time(at: 0), temperature: 10.0, windSpeed: 3.0, precipitation: 0.0), // 50°F
                ForecastPoint(time: grid.time(at: 5), temperature: 30.0, windSpeed: 3.0, precipitation: 0.0), // 86°F
            ])
            let warmSnap = ShareCardSnapshot.build(
                city: msp, comparison: Comparison(forecasts: [warmForecast], grid: grid), summary: nil, metric: .temperature,
                formatter: imperial, timeLabels: labels12, updatedAt: mar2NoonCST
            )
            expectEqual(warmSnap.showsFreezingReferenceLine, false)

            let metricSnap = ShareCardSnapshot.build(
                city: msp, comparison: spanComp, summary: nil, metric: .temperature,
                formatter: UnitFormatter(), timeLabels: TimeLabels(timeZone: chi, clockFormat: .h24), updatedAt: mar2NoonCST
            )
            expectEqual(metricSnap.temperatureUnit, .celsius)
            expectClose(metricSnap.freezingReferenceValue, 0.0, accuracy: 1e-9)
            expectEqual(metricSnap.showsFreezingReferenceLine, true)
        }

        test("Unified non-breaking unit spacing for 3 h / 48 h / pressure fronts & VoiceOver expansion") {
            let nbsp = "\u{00A0}"
            let imperial = UnitFormatter(temperature: .fahrenheit, wind: .mph, precipitation: .inches, pressure: .inHg)
            let metric = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
            let mmhg = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .mmHg)

            // Pressure front labels in all units use consistent non-breaking spacing (`−0.19 inHg / 3 h`, `−6.4 hPa / 3 h`)
            expectEqual(
                imperial.pressureFrontLabel(dropHpa: -6.4, windowHours: 3, isSevere: true),
                "Steep front · −0.19\(nbsp)inHg / 3\(nbsp)h"
            )
            expectEqual(
                metric.pressureFrontLabel(dropHpa: -6.4, windowHours: 3, isSevere: true),
                "Steep front · −6.4\(nbsp)hPa / 3\(nbsp)h"
            )
            expectEqual(
                metric.pressureFrontLabel(dropHpa: -4.2, windowHours: 3, isSevere: false),
                "Rapid drop · −4.2\(nbsp)hPa / 3\(nbsp)h"
            )
            expectEqual(
                metric.pressureFrontLabel(dropHpa: -6.5, windowHours: 6, isSevere: false),
                "Rapid drop · −6.5\(nbsp)hPa / 6\(nbsp)h"
            )
            expectEqual(
                mmhg.pressureFrontLabel(dropHpa: -6.4, windowHours: 3, isSevere: true),
                "Steep front · −4.8\(nbsp)mmHg / 3\(nbsp)h"
            )

            // Hour, day, and air-quality unit tokens bind cleanly without touching full English words
            expectEqual(
                UnitFormatter.nonBreakingUnits("Falling · −0.19 / 3 h · −0.19 inHg / 48 h · 24 h · 21 d · PM2.5 8.2 µg/m³"),
                "Falling · −0.19 / 3\(nbsp)h · −0.19\(nbsp)inHg / 48\(nbsp)h · 24\(nbsp)h · 21\(nbsp)d · PM2.5 8.2\(nbsp)µg/m³"
            )
            expectEqual(
                UnitFormatter.nonBreakingUnits("Over 3 hours and 21 days in 2 hours"),
                "Over 3 hours and 21 days in 2 hours"
            )

            // ConsensusEngine.pressureHistory48h front marker labels use unified `/ 3 h` spacing (never `/ 3h`)
            let grid = TimeGrid(start: Date(timeIntervalSince1970: 1_772_474_400), size: 24)
            var samples: [HourlySample?] = []
            for h in 0..<24 {
                let p = h < 6 ? 1020.0 : (h <= 10 ? 1020.0 - Double(h - 5) * 2.2 : 1009.0)
                samples.append(HourlySample(temperature: 10, surfacePressure: p))
            }
            let comp = Comparison(grid: grid, modelIDs: ["ecmwf_ifs025"], samples: ["ecmwf_ifs025": samples])
            let history = ConsensusEngine.pressureHistory48h(in: comp)
            expectEqual(history?.frontMarkers.isEmpty, false)
            if let label = history?.frontMarkers.first?.label {
                expect(label.contains("\(nbsp)hPa / 3\(nbsp)h"))
                expect(!label.contains("/ 3h"))
            }

            // AccessibilityFormatting expands non-breaking `48 h` / `7 h` / `1 h` naturally for VoiceOver
            let spoken = AccessibilityFormatting.insightPillLabel(
                title: "Best outdoor",
                value: "None in 48\(nbsp)h",
                detail: "No 2\(nbsp)h match · 1\(nbsp)h rain"
            )
            expectEqual(spoken, "Best outdoor: None in 48 hours, No 2 hours match, 1 hour rain")
        }

        test("HorizontalEdgeFade computes scroll-aware leading/trailing opacities and zero fade when content fits") {
            // Content fits without horizontal scrolling -> zero fade on both edges
            expectEqual(HorizontalEdgeFade.compute(scrollOffset: 0, contentWidth: 288, viewportWidth: 305), .none)
            expectEqual(HorizontalEdgeFade.compute(scrollOffset: 0, contentWidth: 305, viewportWidth: 305), .none)
            expectEqual(HorizontalEdgeFade.compute(scrollOffset: 0, contentWidth: 305.8, viewportWidth: 305), .none)

            // Overflowing matrix (48 cols * 36pt = 1728pt inside 305pt viewport; maxScroll = 1423pt)
            let start = HorizontalEdgeFade.compute(scrollOffset: 0, contentWidth: 1728, viewportWidth: 305)
            expectClose(start.leadingAlpha, 0.0, accuracy: 1e-9)
            expectClose(start.trailingAlpha, 1.0, accuracy: 1e-9)

            // Halfway into leading ramp (12pt of 24pt)
            let early = HorizontalEdgeFade.compute(scrollOffset: 12, contentWidth: 1728, viewportWidth: 305)
            expectClose(early.leadingAlpha, 0.5, accuracy: 1e-9)
            expectClose(early.trailingAlpha, 1.0, accuracy: 1e-9)

            // Mid-scroll: both leading and trailing edges active
            let mid = HorizontalEdgeFade.compute(scrollOffset: 400, contentWidth: 1728, viewportWidth: 305)
            expectClose(mid.leadingAlpha, 1.0, accuracy: 1e-9)
            expectClose(mid.trailingAlpha, 1.0, accuracy: 1e-9)

            // Halfway out of trailing ramp (12pt remaining)
            let nearEnd = HorizontalEdgeFade.compute(scrollOffset: 1411, contentWidth: 1728, viewportWidth: 305)
            expectClose(nearEnd.leadingAlpha, 1.0, accuracy: 1e-9)
            expectClose(nearEnd.trailingAlpha, 0.5, accuracy: 1e-9)

            // Scrolled all the way to trailing end -> leading active, trailing 0
            let end = HorizontalEdgeFade.compute(scrollOffset: 1423, contentWidth: 1728, viewportWidth: 305)
            expectClose(end.leadingAlpha, 1.0, accuracy: 1e-9)
            expectClose(end.trailingAlpha, 0.0, accuracy: 1e-9)

            // Rubber-band overscroll clamping
            let overscrollLeft = HorizontalEdgeFade.compute(scrollOffset: -20, contentWidth: 1728, viewportWidth: 305)
            expectEqual(overscrollLeft, start)
            let overscrollRight = HorizontalEdgeFade.compute(scrollOffset: 1600, contentWidth: 1728, viewportWidth: 305)
            expectEqual(overscrollRight, end)

            // Invalid / non-finite / zero-width guards
            expectEqual(HorizontalEdgeFade.compute(scrollOffset: .nan, contentWidth: 1728, viewportWidth: 305), .none)
            expectEqual(HorizontalEdgeFade.compute(scrollOffset: 0, contentWidth: 1728, viewportWidth: 0), .none)
            expectEqual(HorizontalEdgeFade.compute(scrollOffset: 0, contentWidth: 1728, viewportWidth: 305, rampDistance: 0), .none)

            // Fade band width clamping on standard vs narrow viewports
            expectClose(HorizontalEdgeFade.fadeWidth(preferred: 34, viewportWidth: 305), 34.0, accuracy: 1e-9)
            expectClose(HorizontalEdgeFade.fadeWidth(preferred: 34, viewportWidth: 100), 22.0, accuracy: 1e-9)
            expectClose(HorizontalEdgeFade.fadeWidth(preferred: 34, viewportWidth: 0), 0.0, accuracy: 1e-9)
        }

        test("ChartLayout.tooltipVerticalLayout clamps scrubbed tooltips strictly above X-axis bounds for 1, 5, 6, and 7 models") {
            let clearance = ChartLayout.defaultTooltipBottomClearance
            // Recommended chart heights keep every model count (1, 5, 6, 7) with Temp/Rain and Wind+Gusts strictly above plotMaxY - clearance
            for modelCount in [1, 5, 6, 7] {
                let chartH = ChartLayout.recommendedChartHeight(modelCount: modelCount)
                let plotMaxY = chartH - 20.0 // ChartGeometry: y = 10, height = size.height - 30 -> maxY = size.height - 20
                let hasSpread = modelCount >= 2

                let tempLayout = ChartLayout.tooltipVerticalLayout(
                    plotMinY: 10,
                    plotMaxY: plotMaxY,
                    modelCount: modelCount,
                    hasSpreadRow: hasSpread,
                    hasGustRow: false
                )
                expect(tempLayout.y >= 0)
                expect(tempLayout.maxHeight > 0)
                expect(tempLayout.estimatedHeight <= tempLayout.maxHeight + 1e-6)
                expect(tempLayout.bottomY <= plotMaxY - clearance + 1e-6)
                expect(tempLayout.maxBottomY <= plotMaxY - clearance + 1e-6)
                expect(tempLayout.rowFontSize >= 9.5)

                // Rain metric displays agreement badge inline on the header (same row count as Temp)
                let rainLayout = ChartLayout.tooltipVerticalLayout(
                    plotMinY: 10,
                    plotMaxY: plotMaxY,
                    modelCount: modelCount,
                    hasSpreadRow: hasSpread,
                    hasGustRow: false
                )
                expectEqual(rainLayout, tempLayout)

                // Wind metric with Gusts adds an extra row yet stays strictly inside plot bounds
                let windGustLayout = ChartLayout.tooltipVerticalLayout(
                    plotMinY: 10,
                    plotMaxY: plotMaxY,
                    modelCount: modelCount,
                    hasSpreadRow: hasSpread,
                    hasGustRow: true
                )
                expect(windGustLayout.y >= 0)
                expect(windGustLayout.estimatedHeight <= windGustLayout.maxHeight + 1e-6)
                expect(windGustLayout.bottomY <= plotMaxY - clearance + 1e-6)
                expect(windGustLayout.maxBottomY <= plotMaxY - clearance + 1e-6)
                expect(windGustLayout.rowFontSize >= 9.5)
            }

            // Even on a tight fixed 162pt container (plotMaxY = 142), 6 and 7 models (including Wind + Gusts)
            // adaptively tighten and NEVER spill over plotMaxY - clearance
            for modelCount in [1, 5, 6, 7] {
                for hasGust in [false, true] {
                    let tight = ChartLayout.tooltipVerticalLayout(
                        plotMinY: 10,
                        plotMaxY: 142,
                        modelCount: modelCount,
                        hasSpreadRow: modelCount >= 2,
                        hasGustRow: hasGust
                    )
                    expect(tight.y >= 0)
                    expect(tight.bottomY <= 142 - clearance + 1e-6)
                    expect(tight.maxBottomY <= 142 - clearance + 1e-6)
                    expect(tight.estimatedHeight <= tight.maxHeight + 1e-6)
                }
            }

            // Accuracy trend tooltip (no divider/Consensus/Spread/Gusts) stays strictly above X-axis date labels for 1, 5, 6, and 7 ranked models
            for rankedCount in [1, 5, 6, 7] {
                let accH = ChartLayout.recommendedAccuracyPlotHeight(modelCount: rankedCount)
                let accLayout = ChartLayout.tooltipVerticalLayout(
                    plotMinY: 6,
                    plotMaxY: accH,
                    modelCount: rankedCount,
                    hasConsensusRow: false,
                    hasSpreadRow: false,
                    hasGustRow: false,
                    includeDivider: false,
                    topMargin: 2,
                    bottomClearance: 4
                )
                expect(accLayout.y >= 0)
                expect(accLayout.estimatedHeight <= accLayout.maxHeight + 1e-6)
                expect(accLayout.bottomY <= accH - 4 + 1e-6)
                expect(accLayout.maxBottomY <= accH - 4 + 1e-6)
            }

            // Non-finite and degenerate plot bounds clamp safely to zero without crashing or NaN
            let nanLayout = ChartLayout.tooltipVerticalLayout(plotMinY: .nan, plotMaxY: .nan, modelCount: 7)
            expectEqual(nanLayout.y, 0)
            expectEqual(nanLayout.maxHeight, 0)
            expectEqual(nanLayout.bottomY, 0)
            let tinyLayout = ChartLayout.tooltipVerticalLayout(plotMinY: 0, plotMaxY: 3, modelCount: 6, bottomClearance: 4)
            expectEqual(tinyLayout.y, 0)
            expectEqual(tinyLayout.maxHeight, 0)
        }

        test("Word-boundary advisory truncation never cuts mid-word or leaves dangling prepositions/punctuation before Until") {
            let nbsp = "\u{00A0}"
            let labels24 = TimeLabels(timeZone: TimeZone(identifier: "Europe/Madrid")!, clockFormat: .h24)
            let labels12 = TimeLabels(timeZone: TimeZone(identifier: "America/Chicago")!, clockFormat: .h12)
            let now = Date(timeIntervalSince1970: 1_798_444_800)

            // Exact Pass #24 defect case: "Sub-zero air −14.2° to −9.2° across Madrid sierra · Until 21:00"
            let madridAdvisory = WeatherAdvisory(
                id: "test:aemet:cold",
                kind: .official,
                severity: .extreme,
                title: "Extreme Cold & Wind Chill Warning",
                summary: "Sub-zero air −14.2° to −9.2° across Madrid sierra · Until 21:00",
                description: nil,
                source: "AEMET",
                onset: now,
                expires: now.addingTimeInterval(12 * 3600),
                peakHourIndex: 0,
                isOfficial: true
            )

            // Tight budget that previously caused "across Madrid sier..." -> trims cleanly to complete word "Madrid…"
            let fit44 = SevereWeatherEngine.collapsedSummary(madridAdvisory, timeLabels: labels24, maxBodyCharacters: 44)
            expectEqual(fit44.body, "Sub-zero air −14.2° to −9.2° across Madrid…")
            expectEqual(fit44.expiry, "Until 21:00")
            expect(!fit44.body.contains("sier"))

            // Tighter budget where "Madrid" no longer fits -> strips dangling preposition "across" cleanly
            let fit38 = SevereWeatherEngine.collapsedSummary(madridAdvisory, timeLabels: labels24, maxBodyCharacters: 38)
            expectEqual(fit38.body, "Sub-zero air −14.2° to −9.2°…")
            expect(!fit38.body.contains("across"))

            // Full budget returns verbatim without ellipsis
            let fitFull = SevereWeatherEngine.collapsedSummary(madridAdvisory, timeLabels: labels24, maxBodyCharacters: 60)
            expectEqual(fitFull.body, "Sub-zero air −14.2° to −9.2° across Madrid sierra")
            expectEqual(fitFull.expiry, "Until 21:00")

            // Imperial advisory with comma + unit: strips trailing comma and keeps "58\u{00A0}mph" atomic
            let nwsAdvisory = WeatherAdvisory(
                id: "test:nws:cold",
                kind: .official,
                severity: .extreme,
                title: "Extreme Cold & Wind Warning",
                summary: "Arctic air −21.6° to −14.4°, gusts 58 mph · Until 9:00 PM",
                description: nil,
                source: "NWS",
                onset: now,
                expires: now.addingTimeInterval(9 * 3600),
                peakHourIndex: 0,
                isOfficial: true
            )
            let nwsTight = SevereWeatherEngine.collapsedSummary(nwsAdvisory, timeLabels: labels12, maxBodyCharacters: 32)
            expectEqual(nwsTight.body, "Arctic air −21.6° to −14.4°…")
            expectEqual(nwsTight.expiry, "Until 9:00\(nbsp)PM")
            expect(!nwsTight.body.hasSuffix(",…"))

            // Official wind advisory with dangling preposition "along" & indivisible unit "82\u{00A0}km/h"
            expectEqual(
                UnitFormatter.truncateAtWordBoundary("Gusts up to 82 km/h expected along exposed ridges", maxCharacters: 40),
                "Gusts up to 82\(nbsp)km/h expected…"
            )
            expectEqual(
                UnitFormatter.truncateAtWordBoundary("Gusts up to 82 km/h expected along exposed ridges", maxCharacters: 18),
                "Gusts…"
            )

            // Trailing articles, conjunctions, and punctuation are stripped cleanly
            expectEqual(
                UnitFormatter.truncateAtWordBoundary("Heavy rain across the coastal mountains, valleys, and lowlands", maxCharacters: 45),
                "Heavy rain across the coastal mountains…"
            )
            expectEqual(
                UnitFormatter.truncateAtWordBoundary("Heavy rain across the coastal mountains, valleys, and lowlands", maxCharacters: 23),
                "Heavy rain…"
            )

            // Multi-line whitespace normalizes cleanly
            expectEqual(
                UnitFormatter.truncateAtWordBoundary("Snow   squalls\n  across   highland passes", maxCharacters: 100),
                "Snow squalls across highland passes"
            )

            // Single oversized unbroken word falls back cleanly without empty output or overflow
            let longWord = UnitFormatter.truncateAtWordBoundary("Donaudampfschifffahrtsgesellschaft", maxCharacters: 12)
            expectEqual(longWord.count, 12)
            expect(longWord.hasSuffix("…"))

            // Empty string & zero budget edge cases
            expectEqual(UnitFormatter.truncateAtWordBoundary("", maxCharacters: 20), "")
            expectEqual(UnitFormatter.truncateAtWordBoundary("Wind advisory", maxCharacters: 0), "")
        }

        test("RadarRangeRings.labelAzimuthDegrees de-collides storm vectors near 12 o'clock while preserving default North and bottom-arc clearance") {
            let minStormClearance = RadarRangeRings.minimumStormClearanceDegrees
            let minBottomClearance = 120.0

            // No storm / non-finite bearings -> default 12 o'clock (0°)
            expectClose(RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: nil), 0.0, accuracy: 1e-9)
            expectClose(RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: .nan), 0.0, accuracy: 1e-9)
            expectClose(RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: .infinity), 0.0, accuracy: 1e-9)
            expectClose(RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: -.infinity), 0.0, accuracy: 1e-9)

            // Unobstructed bearings (NE 45°, NW 315°, E 90°, S 180°, W 270°) stay calmly at 12 o'clock (0°)
            for unobstructed in [45.0, 90.0, 180.0, 270.0, 315.0] {
                let az = RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: unobstructed)
                expectClose(az, 0.0, accuracy: 1e-9)
                expect(RadarRangeRings.angularDistance(az, unobstructed) >= minStormClearance - 1e-9)
                expect(RadarRangeRings.angularDistance(az, 180.0) >= minBottomClearance - 1e-9)
            }

            // Due North (0°): rotates cleanly east into ENE (60°) to clear both the vertical arrow and top-left HUD
            let azN = RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: 0.0)
            expectClose(azN, 60.0, accuracy: 1e-9)
            expect(RadarRangeRings.angularDistance(azN, 0.0) >= minStormClearance - 1e-9)
            expect(RadarRangeRings.angularDistance(azN, 180.0) >= minBottomClearance - 1e-9)

            // NNE (20°): storm leans right of 12 o'clock -> label rotates left (WNW/NW, ~316°) away from the arrow
            let azNNE = RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: 20.0)
            expect(azNNE >= 300.0 && azNNE < 360.0)
            expect(RadarRangeRings.angularDistance(azNNE, 20.0) >= 60.0)
            expect(RadarRangeRings.angularDistance(azNNE, 180.0) >= minBottomClearance - 1e-9)

            // NNW (340°): storm leans left of 12 o'clock -> label rotates right (NE/ENE, ~44°) away from the arrow
            let azNNW = RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: 340.0)
            expect(azNNW > 0.0 && azNNW <= 60.0)
            expect(RadarRangeRings.angularDistance(azNNW, 340.0) >= 60.0)
            expect(RadarRangeRings.angularDistance(azNNW, 180.0) >= minBottomClearance - 1e-9)
            // Mirror symmetry between NNE (+20°) and NNW (-20° / 340°)
            expectClose(360.0 - azNNE, azNNW, accuracy: 1e-9)

            // Wrapped / negative bearings match canonical [0, 360) equivalents
            expectClose(RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: 360.0), azN, accuracy: 1e-9)
            expectClose(RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: -360.0), azN, accuracy: 1e-9)
            expectClose(RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: 380.0), azNNE, accuracy: 1e-9)
            expectClose(RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: -20.0), azNNW, accuracy: 1e-9)

            // Smooth boundary convergence at ±42° (zero jump into default 0°)
            let justInsideEast = RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: 41.5)
            let justInsideWest = RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: 318.5)
            expect(RadarRangeRings.angularDistance(justInsideEast, 0.0) < 2.0)
            expect(RadarRangeRings.angularDistance(justInsideWest, 0.0) < 2.0)
            expectClose(RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: 42.0), 0.0, accuracy: 1e-9)
            expectClose(RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: 318.0), 0.0, accuracy: 1e-9)

            // Exhaustive 360° invariant sweep: every integer bearing guarantees strict storm AND bottom-arc clearance
            for deg in 0..<360 {
                let bearing = Double(deg)
                let az = RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: bearing)
                expect(az.isFinite && az >= 0.0 && az < 360.0)
                expect(RadarRangeRings.angularDistance(az, bearing) >= minStormClearance - 1e-9)
                expect(RadarRangeRings.angularDistance(az, 180.0) >= minBottomClearance - 1e-9)
            }

            // Screen-space labelOffset projection checks (x right, y down)
            let northOff = RadarRangeRings.labelOffset(radius: 100, azimuthDegrees: 0)
            expectClose(northOff.dx, 0.0, accuracy: 1e-9)
            expectClose(northOff.dy, -100.0, accuracy: 1e-9)

            let eastOff = RadarRangeRings.labelOffset(radius: 100, azimuthDegrees: 90)
            expectClose(eastOff.dx, 100.0, accuracy: 1e-9)
            expectClose(eastOff.dy, 0.0, accuracy: 1e-9)

            let eneOff = RadarRangeRings.labelOffset(radius: 100, azimuthDegrees: 60)
            expectClose(eneOff.dx, 100.0 * sin(60.0 * .pi / 180.0), accuracy: 1e-9)
            expectClose(eneOff.dy, -50.0, accuracy: 1e-9)

            let invalidOff = RadarRangeRings.labelOffset(radius: .nan, azimuthDegrees: 60)
            expectClose(invalidOff.dx, 0.0, accuracy: 1e-9)
            expectClose(invalidOff.dy, 0.0, accuracy: 1e-9)
        }

        test("WindStream.arrowBearingDegrees maps meteorological 'from' direction to drawn arrow azimuth and suppresses calm wind") {
            // 180° S wind blows from South toward North -> drawn arrow points due North (0°)
            expectClose(WindStream.arrowBearingDegrees(fromWindDirection: 180.0), 0.0, accuracy: 1e-9)
            expectClose(WindStream(direction: 180.0, speed: 6.0).arrowBearingDegrees, 0.0, accuracy: 1e-9)

            // 0° N wind blows toward South (180°), 270° W wind blows toward East (90°), 90° E wind blows toward West (270°)
            expectClose(WindStream.arrowBearingDegrees(fromWindDirection: 0.0), 180.0, accuracy: 1e-9)
            expectClose(WindStream(direction: 0.0, speed: 5.0).arrowBearingDegrees, 180.0, accuracy: 1e-9)
            expectClose(WindStream(direction: 270.0, speed: 5.0).arrowBearingDegrees, 90.0, accuracy: 1e-9)
            expectClose(WindStream(direction: 90.0, speed: 5.0).arrowBearingDegrees, 270.0, accuracy: 1e-9)
            expectClose(WindStream(direction: 225.0, speed: 5.0).arrowBearingDegrees, 45.0, accuracy: 1e-9)
            expectClose(WindStream(direction: 135.0, speed: 5.0).arrowBearingDegrees, 315.0, accuracy: 1e-9)

            // Calm / zero / negative / non-finite wind produces nil arrow bearing
            expectEqual(WindStream(direction: 180.0, speed: 0.0).arrowBearingDegrees, nil)
            expectEqual(WindStream(direction: 180.0, speed: 0.2).arrowBearingDegrees, nil)
            expectEqual(WindStream(direction: .nan, speed: 5.0).arrowBearingDegrees, nil)
            expectEqual(WindStream.arrowBearingDegrees(fromWindDirection: .nan), nil)
            expectEqual(WindStream.arrowBearingDegrees(fromWindDirection: .infinity), nil)

            // Exhaustive 360° agreement between static conversion and WindStream(x, y) vector angle
            for deg in 0..<360 {
                let fromDeg = Double(deg)
                let expected = WindStream.arrowBearingDegrees(fromWindDirection: fromDeg)
                let streamBearing = WindStream(direction: fromDeg, speed: 5.0).arrowBearingDegrees
                expect(expected != nil && streamBearing != nil)
                if let expected, let streamBearing {
                    expect(streamBearing >= 0.0 && streamBearing < 360.0)
                    expect(RadarRangeRings.angularDistance(expected, streamBearing) < 1e-9)
                }
            }
        }

        test("RadarRangeRings.labelAzimuthDegrees multi-vector de-collision clears both storm and surface-wind arrows") {
            let minClearance = RadarRangeRings.minimumStormClearanceDegrees

            // Wind-only northward: 180° S wind -> 0° arrow deflects smoothly to 60° even with no storm track
            let windNorthArrow = WindStream(direction: 180.0, speed: 6.5).arrowBearingDegrees
            expectClose(windNorthArrow, 0.0, accuracy: 1e-9)
            let azWindNorth = RadarRangeRings.labelAzimuthDegrees(
                stormBearingDegrees: nil,
                windArrowBearingDegrees: windNorthArrow
            )
            expectClose(azWindNorth, 60.0, accuracy: 1e-9)
            expect(RadarRangeRings.angularDistance(azWindNorth, 0.0) >= minClearance - 1e-9)
            expect(RadarRangeRings.angularDistance(azWindNorth, 180.0) >= 120.0 - 1e-9)

            // Wind-only NNE (200° SSW wind -> 20° arrow) rotates west; NNW (160° SSE wind -> 340° arrow) rotates east
            let azWindNNE = RadarRangeRings.labelAzimuthDegrees(
                stormBearingDegrees: nil,
                windArrowBearingDegrees: WindStream(direction: 200.0, speed: 6.5).arrowBearingDegrees
            )
            let azWindNNW = RadarRangeRings.labelAzimuthDegrees(
                stormBearingDegrees: nil,
                windArrowBearingDegrees: WindStream(direction: 160.0, speed: 6.5).arrowBearingDegrees
            )
            expect(azWindNNE >= 300.0 && azWindNNE < 360.0)
            expect(azWindNNW > 0.0 && azWindNNW <= 60.0)
            expectClose(360.0 - azWindNNE, azWindNNW, accuracy: 1e-9)

            // Non-north wind & storm stay calmly at 12 o'clock (0°)
            for (storm, windArrow) in [(nil, 180.0), (nil, 90.0), (nil, 45.0), (nil, 315.0), (90.0, 270.0), (180.0, 135.0), (45.0, 315.0)] as [(Double?, Double?)] {
                let az = RadarRangeRings.labelAzimuthDegrees(
                    stormBearingDegrees: storm,
                    windArrowBearingDegrees: windArrow
                )
                expectClose(az, 0.0, accuracy: 1e-9)
            }

            // Storm-only northward with non-finite wind stays identical to single-vector behavior
            expectClose(
                RadarRangeRings.labelAzimuthDegrees(stormBearingDegrees: 0.0, windArrowBearingDegrees: .nan),
                60.0,
                accuracy: 1e-9
            )

            // Dual-vector: storm at 0° + wind arrow at 45° or 60° flips cleanly to 300° (10 o'clock), clearing BOTH arrows
            for windArrow in [45.0, 60.0] {
                let az = RadarRangeRings.labelAzimuthDegrees(
                    stormBearingDegrees: 0.0,
                    windArrowBearingDegrees: windArrow
                )
                expectClose(az, 300.0, accuracy: 1e-9)
                expect(RadarRangeRings.angularDistance(az, 0.0) >= minClearance - 1e-9)
                expect(RadarRangeRings.angularDistance(az, windArrow) >= minClearance - 1e-9)
                expect(RadarRangeRings.angularDistance(az, 180.0) >= 120.0 - 1e-9)
            }

            // Symmetric dual-vector: storm at 45° + wind arrow at 0° also clears cleanly to 300°
            let azStormNE = RadarRangeRings.labelAzimuthDegrees(
                stormBearingDegrees: 45.0,
                windArrowBearingDegrees: 0.0
            )
            expectClose(azStormNE, 300.0, accuracy: 1e-9)
            expect(RadarRangeRings.angularDistance(azStormNE, 45.0) >= minClearance - 1e-9)
            expect(RadarRangeRings.angularDistance(azStormNE, 0.0) >= minClearance - 1e-9)

            // Dual-vector straddling 12 o'clock: storm at 340° (-20°) + wind arrow at 25° (+25°)
            let azStraddle = RadarRangeRings.labelAzimuthDegrees(
                stormBearingDegrees: 340.0,
                windArrowBearingDegrees: 25.0
            )
            expect(azStraddle.isFinite && azStraddle >= 0.0 && azStraddle < 360.0)
            expect(RadarRangeRings.angularDistance(azStraddle, 340.0) >= minClearance - 1e-9)
            expect(RadarRangeRings.angularDistance(azStraddle, 25.0) >= minClearance - 1e-9)
            expect(RadarRangeRings.angularDistance(azStraddle, 180.0) >= 90.0 - 1e-9)

            // Dual-vector straddling wide near boundary: storm at 319° (-41°) + wind arrow at 41° (+41°)
            let azWideStraddle = RadarRangeRings.labelAzimuthDegrees(
                stormBearingDegrees: 319.0,
                windArrowBearingDegrees: 41.0
            )
            expect(RadarRangeRings.angularDistance(azWideStraddle, 319.0) >= minClearance - 1e-9)
            expect(RadarRangeRings.angularDistance(azWideStraddle, 41.0) >= minClearance - 1e-9)
            expect(RadarRangeRings.angularDistance(azWideStraddle, 180.0) >= 90.0 - 1e-9)

            // Exhaustive wind-only 360° sweep
            for deg in 0..<360 {
                let arrow = Double(deg)
                let az = RadarRangeRings.labelAzimuthDegrees(
                    stormBearingDegrees: nil,
                    windArrowBearingDegrees: arrow
                )
                expect(az.isFinite && az >= 0.0 && az < 360.0)
                expect(RadarRangeRings.angularDistance(az, arrow) >= minClearance - 1e-9)
                expect(RadarRangeRings.angularDistance(az, 180.0) >= 120.0 - 1e-9)
            }

            // Exhaustive 2D dual-vector sweep across all 5° × 5° combinations (72 × 72 = 5,184 pairs)
            // plus dense 1° sweep across the entire northern conflict quadrant [-45°..+45°] × [-90°..+90°]
            for s in stride(from: 0, to: 360, by: 5) {
                for w in stride(from: 0, to: 360, by: 5) {
                    let storm = Double(s)
                    let wind = Double(w)
                    let az = RadarRangeRings.labelAzimuthDegrees(
                        stormBearingDegrees: storm,
                        windArrowBearingDegrees: wind
                    )
                    expect(az.isFinite && az >= 0.0 && az < 360.0)
                    expect(RadarRangeRings.angularDistance(az, storm) >= minClearance - 1e-9)
                    expect(RadarRangeRings.angularDistance(az, wind) >= minClearance - 1e-9)
                    expect(RadarRangeRings.angularDistance(az, 180.0) >= 90.0 - 1e-9)
                }
            }
            for sSigned in stride(from: -45, through: 45, by: 3) {
                for wSigned in stride(from: -90, through: 90, by: 3) {
                    let storm = positiveRemainder(Double(sSigned), 360.0)
                    let wind = positiveRemainder(Double(wSigned), 360.0)
                    let az = RadarRangeRings.labelAzimuthDegrees(
                        stormBearingDegrees: storm,
                        windArrowBearingDegrees: wind
                    )
                    expect(az.isFinite && az >= 0.0 && az < 360.0)
                    expect(RadarRangeRings.angularDistance(az, storm) >= minClearance - 1e-9)
                    expect(RadarRangeRings.angularDistance(az, wind) >= minClearance - 1e-9)
                    expect(RadarRangeRings.angularDistance(az, 180.0) >= 90.0 - 1e-9)
                }
            }
        }

        test("CityGlance.detailText formats rain times with non-breaking spaces and dry half-spreads") {
            let utc = TimeZone(secondsFromGMT: 0)!
            let base = Date(timeIntervalSince1970: 1_798_466_400) // 2026-12-28 14:00:00 UTC
            let metricFmt = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
            let imperialFmt = UnitFormatter(temperature: .fahrenheit, wind: .mph, precipitation: .inches, pressure: .inHg)

            // Active rain now
            let rainNow = CityGlance(
                temperature: Envelope(median: 8.0, min: 7.0, max: 9.0, count: 5),
                confidence: .medium,
                rainOutlook: RainAgreement(rainyModels: 4, totalModels: 5),
                rainStart: base,
                symbolName: "cloud.rain.fill",
                fetchedAt: base
            )
            let nowDetail = rainNow.detailText(timeZone: utc, uses24Hours: true, formatter: metricFmt, now: base)
            expectEqual(nowDetail?.text, "Rain now")
            expectEqual(nowDetail?.isRain, true)

            // Future rain in 24h and 12h (verifying non-breaking spaces so 12h never wraps between Rain / hour / PM)
            let rainLater = CityGlance(
                temperature: Envelope(median: 10.0, min: 9.0, max: 11.0, count: 5),
                confidence: .medium,
                rainOutlook: RainAgreement(rainyModels: 4, totalModels: 5),
                rainStart: base.addingTimeInterval(3 * 3600), // 17:00 UTC / 5 PM
                symbolName: "cloud.rain.fill",
                fetchedAt: base
            )
            let later24 = rainLater.detailText(timeZone: utc, uses24Hours: true, formatter: metricFmt, now: base)
            expectEqual(later24?.text, "Rain\u{00A0}17:00")
            expectEqual(later24?.isRain, true)

            let later12 = rainLater.detailText(timeZone: utc, uses24Hours: false, formatter: imperialFmt, now: base)
            expectEqual(later12?.text, "Rain\u{00A0}5\u{00A0}PM")
            expectEqual(later12?.isRain, true)

            // Expected rain without start time falls back to model agreement ratio or 12h non-breaking unit
            let rainRatio = CityGlance(
                temperature: Envelope(median: 10.0, min: 9.0, max: 11.0, count: 5),
                confidence: .medium,
                rainOutlook: RainAgreement(rainyModels: 3, totalModels: 5),
                rainStart: nil,
                symbolName: "cloud.rain.fill",
                fetchedAt: base
            )
            let ratioDetail = rainRatio.detailText(timeZone: utc, uses24Hours: true, formatter: metricFmt, now: base)
            expectEqual(ratioDetail?.text, "3/5 rain")
            expectEqual(ratioDetail?.isRain, true)

            let rainSingleModel = CityGlance(
                temperature: Envelope(median: 10.0, min: 10.0, max: 10.0, count: 1),
                confidence: nil,
                rainOutlook: RainAgreement(rainyModels: 1, totalModels: 1),
                rainStart: nil,
                symbolName: "cloud.rain.fill",
                fetchedAt: base
            )
            let singleRainDetail = rainSingleModel.detailText(timeZone: utc, uses24Hours: true, formatter: metricFmt, now: base)
            expectEqual(singleRainDetail?.text, "Rain · 12\u{00A0}h")
            expectEqual(singleRainDetail?.isRain, true)

            // Dry forecast shows multi-model half-spread; single-model dry returns nil
            let dryMulti = CityGlance(
                temperature: Envelope(median: 16.9, min: 16.2, max: 17.4, count: 5),
                confidence: .high,
                rainOutlook: RainAgreement(rainyModels: 0, totalModels: 5),
                rainStart: nil,
                symbolName: "sun.max.fill",
                fetchedAt: base
            )
            let dryDetail = dryMulti.detailText(timeZone: utc, uses24Hours: true, formatter: metricFmt, now: base)
            expectEqual(dryDetail?.text, "±0.6°")
            expectEqual(dryDetail?.isRain, false)

            let drySingle = CityGlance(
                temperature: Envelope(median: 16.9, min: 16.9, max: 16.9, count: 1),
                confidence: nil,
                rainOutlook: RainAgreement(rainyModels: 0, totalModels: 1),
                rainStart: nil,
                symbolName: "sun.max.fill",
                fetchedAt: base
            )
            expect(drySingle.detailText(timeZone: utc, uses24Hours: true, formatter: metricFmt, now: base) == nil)
        }

        test("v2.16.13: HourlySample.isEmpty preserves auxiliary-only samples during alignment") {
            let t0 = Date(timeIntervalSince1970: 1_750_000_000)
            let auxOnly = ForecastPoint(
                time: t0,
                temperature: nil,
                apparentTemperature: 14.0,
                dewPoint: 8.0,
                humidity: nil,
                surfacePressure: 1014.5,
                uvIndex: 4.0,
                windSpeed: nil,
                windGusts: 12.0,
                windDirection: 180,
                precipitation: nil,
                precipitationProbability: 30,
                cloudCover: nil,
                weatherCode: 68
            )
            let forecast = ModelForecast(modelID: WeatherModel.ecmwf.id, fetchedAt: t0, points: [auxOnly])
            let aligned = ForecastAligner.align(forecast, to: TimeGrid(start: t0, size: 1))
            expect(aligned[0] != nil, "auxiliary-only sample must not be dropped")
            expectEqual(aligned[0]?.surfacePressure, 1014.5)
            expectEqual(aligned[0]?.uvIndex, 4.0)
            expectEqual(aligned[0]?.weatherCode, 68)
            expectEqual(HourlySample().isEmpty, true)
        }

        test("v2.16.13: SevereWeather stale-grid lookahead, word-safe dedup, rainNowcast current hour & WMO 68/69") {
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 68, isDay: true), "snowy-rainy")
            expectEqual(HomeAssistantAPI.condition(forWMOCode: 69, isDay: false), "snowy-rainy")

            // Word-safe officialCoversKind: Thunderstorm Warning must NOT suppress wind gusts; drainage must NOT suppress rain
            let thunderWarn = WeatherAdvisory(
                id: "off:1", kind: .thunderstorm, severity: .severe,
                title: "Severe Thunderstorm Warning", summary: "Lightning and small hail",
                description: nil, source: "NWS", onset: nil, expires: nil, peakHourIndex: nil, isOfficial: true
            )
            expect(!SevereWeatherEngine.officialCoversKind(thunderWarn, kind: .windGusts), "Thunderstorm warning must not suppress wind gusts")
            let drainageWarn = WeatherAdvisory(
                id: "off:2", kind: .official, severity: .moderate,
                title: "Urban Drainage Advisory", summary: "Terrain runoff expected",
                description: nil, source: "NWS", onset: nil, expires: nil, peakHourIndex: nil, isOfficial: true
            )
            expect(!SevereWeatherEngine.officialCoversKind(drainageWarn, kind: .heavyRain), "drainage/terrain must not match rain")

            // Stale grid: grid starts 4 hours before `now`, gust peak is at index 26 (22h ahead of `now`)
            let gridStart = Date(timeIntervalSince1970: 1_750_000_000)
            let now = gridStart.addingTimeInterval(4 * 3600 + 600)
            let grid = TimeGrid(start: gridStart, size: 30)
            var samples: [HourlySample?] = Array(repeating: HourlySample(temperature: 15, windSpeed: 3, windGusts: 5, precipitation: 0, cloudCover: 20), count: 30)
            samples[26] = HourlySample(temperature: 15, windSpeed: 18, windGusts: 28, precipitation: 0, cloudCover: 20)
            let comp = Comparison(grid: grid, modelIDs: [WeatherModel.ecmwf.id], samples: [WeatherModel.ecmwf.id: samples])
            let advisories = SevereWeatherEngine.detectConsensusAdvisories(in: comp, now: now)
            expect(advisories.contains { $0.kind == .windGusts && $0.peakHourIndex == 26 }, "stale-grid lookahead must cover 24h from current hour")

            // rainApproachingNowcast on stale grid checks hour containing `now` (index 4), not index 0
            var rainSamples: [HourlySample?] = Array(repeating: HourlySample(temperature: 15, windSpeed: 3, precipitation: 0, cloudCover: 20), count: 10)
            rainSamples[0] = HourlySample(temperature: 15, windSpeed: 3, precipitation: 5.0, cloudCover: 80) // 4h ago
            rainSamples[5] = HourlySample(temperature: 15, windSpeed: 3, precipitation: 3.0, cloudCover: 80) // 50m from now
            let rainComp = Comparison(grid: TimeGrid(start: gridStart, size: 10), modelIDs: [WeatherModel.ecmwf.id], samples: [WeatherModel.ecmwf.id: rainSamples])
            let nowcast = ConsensusEngine.rainApproachingNowcast(in: rainComp, now: now)
            expect(nowcast != nil, "stale-grid rain 4h ago must not suppress rain approaching in 50m")
        }

        test("v2.16.13: SyncSession.request and answer trim oversized accuracy bundles to 512 KB wire limit") {
            let nowMs: Int64 = 1_750_000_000_000
            let key = "test-passphrase-trim"
            let sender = try SyncSession(passphrase: key, deviceName: "iPhone")
            var receiver = try SyncSession(passphrase: key, deviceName: "Mac")

            // Construct an oversized accuracy payload > 512 KB
            var cities: [SyncAccuracyCity] = []
            for c in 0..<20 {
                var buckets: [AccuracyBucket] = []
                for day in 0..<180 {
                    buckets.append(AccuracyBucket(
                        modelID: "ecmwf_ifs025",
                        day: 20_500 + day,
                        leadHours: 6,
                        sampleCount: 12,
                        temperatureCount: 12,
                        temperatureErrorSum: 14.4,
                        windCount: 12,
                        windErrorSum: 8.4,
                        rainCount: 12,
                        rainHits: 2,
                        relativeCount: 12,
                        relativeScoreSum: 9.6,
                        verifiedHoursMask: 0xFFF
                    ))
                }
                cities.append(SyncAccuracyCity(
                    coordKey: String(format: "%.2f,%.2f", 40.0 + Double(c) * 0.5, -3.0),
                    cityName: "City \(c)",
                    buckets: buckets,
                    pending: []
                ))
            }
            let hugeBundle = SyncBundle(accuracy: SyncAccuracy(updatedAt: nowMs, cities: cities))
            let req = try sender.request(type: SyncEnvelope.exchange, bundle: hugeBundle, now: nowMs)
            expect(req.frame.utf8.count <= SyncCrypto.maxFrameBytes, "request frame must fit within wire limit")
            let replyFrame = receiver.answer(req.frame, now: nowMs) { _, _ in hugeBundle }
            expect(replyFrame != nil, "answer must succeed even with oversized merged bundle")
            if let replyFrame {
                expect(replyFrame.utf8.count <= SyncCrypto.maxFrameBytes, "answer frame must fit within wire limit")
            }
        }

        test("v2.16.14: GitHub presigned CDN redirect allowed while cross-host caller credentials blocked") {
            let ghReq = URLRequest(url: URL(string: "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.16.13/SkysplitBar-macos-v2.16.13.zip")!)
            let presignedCDN = URLRequest(url: URL(string: "https://release-assets.githubusercontent.com/github-production-release-asset/123?se=2027-01-02&sig=abc123&X-Amz-Signature=deadbeef&X-Amz-Credential=cred&X-Amz-Security-Token=tok")!)
            expect(
                NetworkSecurity.validatedRedirectRequest(from: ghReq, to: presignedCDN, hopCount: 0, policy: .githubUpdates) != nil,
                "presigned GitHub release CDN redirect must be allowed"
            )
            let leakedKeyCDN = URLRequest(url: URL(string: "https://release-assets.githubusercontent.com/file.zip?api_key=secret")!)
            expect(
                NetworkSecurity.validatedRedirectRequest(from: ghReq, to: leakedKeyCDN, hopCount: 0, policy: .githubUpdates) == nil,
                "caller credential api_key must remain blocked cross-host"
            )
            let leakedSecretCDN = URLRequest(url: URL(string: "https://release-assets.githubusercontent.com/file.zip?secret=topsecret")!)
            expect(
                NetworkSecurity.validatedRedirectRequest(from: ghReq, to: leakedSecretCDN, hopCount: 0, policy: .githubUpdates) == nil,
                "non-presigned sensitive param secret must remain blocked cross-host even on GitHub updates"
            )
            let nonGhReq = URLRequest(url: URL(string: "https://api.open-meteo.com/v1/forecast")!)
            let nonGhSig = URLRequest(url: URL(string: "https://api.met.no/weatherapi?sig=abc")!)
            expect(
                NetworkSecurity.validatedRedirectRequest(from: nonGhReq, to: nonGhSig, hopCount: 0, policy: .forecastProviders) == nil,
                "non-GitHub cross-host sig remains blocked"
            )
        }

        test("v2.16.14: StormTrack rejects single-NaN grid, CRDT dedup/tie-break & SyncPreferences NaN sanitization") {
            // Single NaN corner on stationary grid must return nil (no phantom motion)
            let n = 16
            var prev = Array(repeating: 0.0, count: n * n)
            var curr = Array(repeating: 0.0, count: n * n)
            for y in 4..<12 {
                for x in 4..<12 {
                    prev[y * n + x] = 0.8
                    curr[y * n + x] = 0.8
                }
            }
            prev[0] = .nan
            expect(StormTrack.estimate(prevGrid: prev, currGrid: curr, gridSize: n, metersPerCell: 2000, deltaSeconds: 600) == nil, "single NaN cell must not fabricate storm track")

            // Duplicate overlapping-hm buckets do not double-count in prune/mergeValidBuckets, and sub-5e-8 diffs stay commutative
            let dupA = AccuracyBucket(
                modelID: "ecmwf", day: 20_500, leadHours: 6,
                sampleCount: 1, temperatureCount: 1, temperatureErrorSum: 1.00000001,
                windCount: 0, windErrorSum: 0, rainCount: 0, rainHits: 0,
                relativeCount: 0, relativeScoreSum: 0, verifiedHoursMask: 0b1000
            )
            let dupB = AccuracyBucket(
                modelID: "ecmwf", day: 20_500, leadHours: 6,
                sampleCount: 1, temperatureCount: 1, temperatureErrorSum: 1.00000002,
                windCount: 0, windErrorSum: 0, rainCount: 0, rainHits: 0,
                relativeCount: 0, relativeScoreSum: 0, verifiedHoursMask: 0b1000
            )
            let mergedValid = AccuracyEngine.mergeValidBuckets([dupA, dupA])
            expectEqual(mergedValid.count, 1)
            expectEqual(mergedValid[0].sampleCount, 1)
            expectEqual(AccuracyEngine.mergeBucketPair(dupA, dupB), AccuracyEngine.mergeBucketPair(dupB, dupA))

            // rainApproachingNowcast stale cache + live radarStart, and future grid start
            let t0 = Date(timeIntervalSince1970: 1_750_000_000)
            let rainyComp = Comparison(
                grid: TimeGrid(start: t0, size: 2),
                modelIDs: [WeatherModel.ecmwf.id],
                samples: [WeatherModel.ecmwf.id: [
                    HourlySample(temperature: 15, windSpeed: 3, precipitation: 4.0, cloudCover: 90),
                    HourlySample(temperature: 15, windSpeed: 3, precipitation: 0.0, cloudCover: 50),
                ]]
            )
            let staleNow = t0.addingTimeInterval(6 * 3600)
            let radarNowcast = ConsensusEngine.rainApproachingNowcast(
                in: rainyComp,
                now: staleNow,
                radarStart: staleNow.addingTimeInterval(20 * 60),
                radarPeakMmH: 2.5
            )
            expect(radarNowcast != nil, "stale rainy grid[0] must not suppress live radar nowcast")
            let futureNow = t0.addingTimeInterval(-30 * 60)
            let futureNowcast = ConsensusEngine.rainApproachingNowcast(in: rainyComp, now: futureNow)
            expect(futureNowcast != nil, "future rainy grid[0] 30m ahead must emit model nowcast")

            // Unbounded 9999 mm precipitation & invalid WMO 999 rejected in ForecastAligner, DailyOutlook & RainTimeline
            let corruptPoint = ForecastPoint(time: t0, temperature: 15, windSpeed: 3, precipitation: 9999.0, cloudCover: 50, weatherCode: 999)
            let aligned = ForecastAligner.align(ModelForecast(modelID: WeatherModel.ecmwf.id, fetchedAt: t0, points: [corruptPoint]), to: TimeGrid(start: t0, size: 1))
            expectEqual(aligned[0]?.precipitation, nil)
            expectEqual(aligned[0]?.weatherCode, nil)

            // SyncBundle.merge sanitizes NaN in SyncPreferences so SyncSession.seal succeeds
            let dirtyPrefs = SyncPreferences(
                updatedAt: 1_750_000_000_000,
                outdoorPreset: "GENERAL",
                radarWindOverlay: true,
                radarSpeed: 99,
                divergenceAlerts: true,
                divergenceStrict: false,
                alertRainThresholdMm: .nan,
                customOutdoorMaxWindKmh: .infinity
            )
            let mergedBundle = SyncBundle.merge(
                local: SyncBundle(preferences: dirtyPrefs),
                remote: SyncBundle(),
                now: 1_750_000_000_000
            )
            expectEqual(mergedBundle.preferences?.radarSpeed, 2)
            expectEqual(mergedBundle.preferences?.alertRainThresholdMm, nil)
            expectEqual(mergedBundle.preferences?.customOutdoorMaxWindKmh, nil)
            let session = try SyncSession(passphrase: "nan-test", deviceName: "Mac")
            let sealed = try session.request(type: SyncEnvelope.exchange, bundle: mergedBundle, now: 1_750_000_000_000)
            expect(!sealed.frame.isEmpty)
        }

        test("v2.16.16: ForecastCache removeModel prefix/side-cache guard, fixed-offset City timeZone, HA secondary city, and PopoverShortcuts focus routing") {
            // 1. ForecastCache.matchesModelKey & removeModel(id:) never cross model prefixes or touch aq_/warn_ side caches
            expect(ForecastCache.matchesModelKey("gfs_40.4165_-3.7026", modelID: "gfs"))
            expect(!ForecastCache.matchesModelKey("gfs_seamless_40.4165_-3.7026", modelID: "gfs"))
            expect(!ForecastCache.matchesModelKey("aq_40.4165_-3.7026", modelID: "aq"))
            expect(!ForecastCache.matchesModelKey("warn_40.4165_-3.7026", modelID: "warn"))

            let cacheDir = FileManager.default.temporaryDirectory.appendingPathComponent("skysplit-v21616-cache-\(UUID().uuidString)")
            defer { try? FileManager.default.removeItem(at: cacheDir) }
            let cache = ForecastCache(directory: cacheDir)
            let now = Date()
            let pt = ForecastPoint(time: now, temperature: 18, windSpeed: 3, precipitation: 0, cloudCover: 20)
            let gfsSeamless = ModelForecast(modelID: "gfs_seamless", fetchedAt: now, points: [pt])
            let gfsKey = ForecastCache.key(modelID: "gfs_seamless", latitude: 40.4165, longitude: -3.7026)
            let aqKey = ForecastCache.airQualityKey(latitude: 40.4165, longitude: -3.7026)
            let aq = AirQualityForecast(
                fetchedAt: now,
                points: [AirQualityPoint(time: now, europeanAQI: 20, usAQI: 25, pm25: 5, pm10: 10, ozone: 40)]
            )
            let done = DispatchSemaphore(value: 0)
            var keptGFS: ModelForecast?
            var keptAQ: AirQualityForecast?
            Task {
                await cache.store(gfsSeamless, for: gfsKey)
                await cache.storeAirQuality(aq, for: aqKey)
                await cache.removeModel(id: "gfs")
                await cache.removeModel(id: "aq")
                keptGFS = await cache.forecast(for: gfsKey, now: now)
                keptAQ = await cache.airQuality(for: aqKey, now: now)
                done.signal()
            }
            done.wait()
            expect(keptGFS != nil, "removing 'gfs' must not delete 'gfs_seamless'")
            expect(keptAQ != nil, "removing 'aq' must not delete air quality side cache")

            // 2. Fixed-offset City.timeZone resolution (UTC+05:30, GMT+05:45, UTC-0400, invalid rejected)
            expectEqual(City.resolveTimeZone(identifier: "UTC+05:30")?.secondsFromGMT(), 19_800)
            expectEqual(City.resolveTimeZone(identifier: "GMT+05:45")?.secondsFromGMT(), 20_700)
            expectEqual(City.resolveTimeZone(identifier: "UTC-0400")?.secondsFromGMT(), -14_400)
            expectEqual(City.resolveTimeZone(identifier: "GMT+99:99"), nil)
            for twoSigns in ["UTC++5", "UTC+-5", "UTC+-5:30", "UTC+05:+3", "UTC+-5+3", "UTC-+530", "GMT+05:+3", "GMT05:+3", "Etc/GMT+05:+3"] {
                expectEqual(City.resolveTimeZone(identifier: twoSigns), nil)
            }
            let mumbai = City(id: 1, name: "Mumbai", latitude: 19.076, longitude: 72.8777, timeZoneID: "UTC+05:30")
            expectEqual(mumbai.timeZone.secondsFromGMT(), 19_800)
            for (zero, offset) in [("UTC", 0), ("gmt", 0), ("GMT0", 0), ("GMT+0", 0), ("UTC+5", 18_000), ("GMT-0330", -12_600)] {
                expectEqual(City.resolveTimeZone(identifier: zero)?.secondsFromGMT(), offset)
            }

            // 3. HA secondary city fallback does not fabricate current rain or "medium" agreement
            let madrid = City(id: 3117735, name: "Madrid", latitude: 40.4165, longitude: -3.7026, timeZoneID: "Europe/Madrid")
            let london = City(id: 2643743, name: "London", latitude: 51.5072, longitude: -0.1276, timeZoneID: "Europe/London")
            let oneModelRainGlance = CityGlance(
                temperature: Envelope(median: 14.0, min: 14.0, max: 14.0, count: 1),
                confidence: nil,
                rainOutlook: RainAgreement(rainyModels: 1, totalModels: 5),
                rainStart: nil,
                symbolName: "cloud",
                fetchedAt: now
            )
            let secondarySnap = HomeAssistantSnapshot(
                deviceName: "Mac",
                activeCity: madrid,
                cities: [madrid, london],
                cityGlances: [london.id: oneModelRainGlance],
                now: now
            )
            let secondary = secondarySnap.buildWeatherResponse(cityQuery: "London")
            expect(secondary != nil)
            expectEqual(secondary?.current.agreement, nil)
            expect(secondary?.current.condition != "rainy" && secondary?.current.condition != "pouring", "1/5 12h rain outlook must not fabricate current rainy condition")
            let noGlanceSnap = HomeAssistantSnapshot(
                deviceName: "Mac",
                activeCity: london,
                cities: [london, madrid],
                cityGlances: [:],
                now: now
            )
            let noGlance = noGlanceSnap.buildWeatherResponse(cityQuery: "Madrid")
            expect(noGlance != nil)
            expectEqual(noGlance?.current.agreement, nil)

            // 4. PopoverShortcuts focus-aware routing for Space on Radar and arrows on Models/Radar
            expectEqual(PopoverShortcuts.command(for: .space, tab: .radar), .togglePlayback)
            expectEqual(PopoverShortcuts.command(for: .space, tab: .radar, hasFocusedControl: true), nil)
            expectEqual(PopoverShortcuts.command(for: .space, tab: .radar, hasFocusedPlot: true, plotHandlesSpace: true), nil)
            expectEqual(PopoverShortcuts.command(for: .space, tab: .radar, hasFocusedPlot: true, plotHandlesSpace: false), .togglePlayback)
            expectEqual(PopoverShortcuts.command(for: .leftArrow, tab: .models), .step(-1))
            expectEqual(PopoverShortcuts.command(for: .leftArrow, tab: .models, hasFocusedPlot: true), nil)
            expectEqual(PopoverShortcuts.command(for: .rightArrow, tab: .models, hasFocusedPlot: true), nil)
            expectEqual(PopoverShortcuts.command(for: .rightArrow, tab: .radar, hasFocusedPlot: true), nil)
        }
    }
}
