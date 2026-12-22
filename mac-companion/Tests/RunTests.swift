// SPDX-License-Identifier: LGPL-3.0-only
//
// Standalone test runner: no XCTest, no package. Run it with ./test.sh
import Foundation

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
    clouds: Double? = 20
) -> HourlySample {
    HourlySample(
        temperature: temperature,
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

        test("best outdoor window rejects wind above 7 m/s and gusts above 12.5 m/s") {
            func suitable(wind: Double, gusts: Double?) -> Bool {
                let samples = [sample(18, wind: wind, gusts: gusts), sample(19, wind: wind, gusts: gusts)]
                return ConsensusEngine.isSuitableForOutdoor(ConsensusEngine.consensus(of: samples))
            }
            expect(suitable(wind: 7, gusts: 12.5))
            expect(suitable(wind: 5, gusts: nil))
            expect(!suitable(wind: 7.5, gusts: 10))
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
            let empty = ConsensusSummary(comparison: compare([]), isDaylight: true)
            expectEqual(empty.menuBarTitle(celsius), "--°")
            expectEqual(empty.rainOutlook, nil)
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

        test("the six models of Skysplit are all there") {
            expectEqual(
                WeatherModel.catalog.map(\.id),
                ["ecmwf_ifs025", "gfs_seamless", "icon_seamless", "meteofrance_seamless", "metno", "gem_seamless"]
            )
            expectEqual(WeatherModel.catalog.filter { $0.source == .metNorway }.map(\.id), ["metno"])
            expectEqual(WeatherModel.named("gem_seamless")?.shortName, "GEM")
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
        }

        await asyncTest("forecasts survive a restart") {
            await ForecastCache(directory: directory).store(forecast, for: key)
            let reopened = ForecastCache(directory: directory)
            expectEqual(await reopened.forecast(for: key, now: noon.addingTimeInterval(60)), forecast)
            expectEqual(await reopened.forecast(for: "other", now: noon), nil)
            let file = directory.appendingPathComponent("gfs_seamless_52.5200_13.4050.json")
            expect(FileManager.default.fileExists(atPath: file.path))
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
        test("the answer of RainViewer becomes a timeline, from the oldest image") {
            let timeline = try RainViewerParser.timeline(from: Data(rainViewerJSON.utf8))
            expectEqual(timeline.host, "https://tilecache.rainviewer.com")
            expectEqual(timeline.frames.map(\.path), ["/v2/radar/aaaa", "/v2/radar/bbbb", "/v2/radar/cccc", "/v2/radar/zzzz"])
            expectEqual(timeline.frames[0].time, Date(timeIntervalSince1970: 1_797_935_400))
            expectEqual(timeline.latestIndex, 3)
            expectEqual(timeline.offsetInMinutes(3), 0)
            expectEqual(timeline.offsetInMinutes(0), -120)
            expectEqual(timeline.offsetInMinutes(2), -100)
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
            expectEqual(error(#"{"host": "https://a.b", "radar": {"past": []}}"#), .noFrames)
            expectEqual(error(#"{"host": "https://a.b"}"#), .noFrames)
            expectEqual(error(#"{"host": "https://a.b", "radar": {"nowcast": [{"time": 1, "path": "/n"}]}}"#), .noFrames)
            expectEqual(error(#"{"host": "http://a.b", "radar": {"past": [{"time": 1, "path": "/a"}]}}"#), .invalidHost)
            expectEqual(error(#"{"radar": {"past": [{"time": 1, "path": "/a"}]}}"#), .invalidHost)
            // A path that could lead to another server is left out.
            expectEqual(error(#"{"host": "https://a.b", "radar": {"past": [{"time": 1, "path": "@evil.example/a"}]}}"#), .noFrames)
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

        test("requests wait when there are too many of them") {
            var limiter = RateLimiter(maxRequests: 3, window: 60)
            expectClose(limiter.reserve(now: noon), 0)
            expectClose(limiter.reserve(now: noon.addingTimeInterval(1)), 0)
            expectClose(limiter.reserve(now: noon.addingTimeInterval(2)), 0)
            // The fourth one waits for the first one to be a minute old, and the next one for the second.
            expectClose(limiter.reserve(now: noon.addingTimeInterval(3)), 57)
            expectClose(limiter.reserve(now: noon.addingTimeInterval(3)), 58)
            // Later, there is room again.
            expectClose(limiter.reserve(now: noon.addingTimeInterval(200)), 0)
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
            expectEqual(await reopened.report(latitude: lisbon.latitude, longitude: lisbon.longitude), later)
            expectEqual(await reopened.report(latitude: 59.9, longitude: 10.7), AccuracyReport())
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

        test("GitHub is asked every 12 hours at most") {
            expect(ReleaseCheck.isDue(lastCheck: nil, now: noon))
            expect(!ReleaseCheck.isDue(lastCheck: noon, now: noon.addingTimeInterval(60)))
            expect(!ReleaseCheck.isDue(lastCheck: noon, now: hour(12).addingTimeInterval(-1)))
            expect(ReleaseCheck.isDue(lastCheck: noon, now: hour(12)))
            // The clock was changed.
            expect(ReleaseCheck.isDue(lastCheck: hour(5), now: noon))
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
            expectEqual(PopoverShortcuts.command(for: .character("1"), tab: .models, isCommandDown: true), nil)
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
}
