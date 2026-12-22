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
}
