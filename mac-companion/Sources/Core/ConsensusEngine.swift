// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Median (or accuracy-weighted consensus) and range of what models say about one value.
struct Envelope: Equatable, Sendable {
    let median: Double
    let min: Double
    let max: Double
    /// Number of models.
    let count: Int
    /// Preserved unweighted median when `median` holds an accuracy-weighted consensus.
    var unweightedMedian: Double? = nil

    var spread: Double { max - min }
}

struct RainAgreement: Equatable, Sendable {
    let rainyModels: Int
    let totalModels: Int

    var ratio: Double { Double(rainyModels) / Double(totalModels) }

    /// Share of models agreeing with the majority, whether it is about rain or dry weather. Between 0.5 and 1.
    var agreement: Double { Double(max(rainyModels, totalModels - rainyModels)) / Double(totalModels) }
}

enum Confidence: Int, Comparable, CaseIterable, Sendable {
    case low
    case medium
    case high

    static func < (lhs: Confidence, rhs: Confidence) -> Bool { lhs.rawValue < rhs.rawValue }

    var label: String {
        switch self {
        case .low: return "Low"
        case .medium: return "Medium"
        case .high: return "High"
        }
    }
}

enum PressureTrendDirection: String, Equatable, Sendable {
    case rising
    case steady
    case falling

    var label: String {
        switch self {
        case .rising: return "Rising"
        case .steady: return "Steady"
        case .falling: return "Falling"
        }
    }
}

struct PressureTrend: Equatable, Sendable {
    let direction: PressureTrendDirection
    let deltaHpa: Double
}

enum RainNowcastSource: String, Equatable, Sendable {
    case models
    case radar
    case radarAndModels
}

enum RainIntensityTier: String, Equatable, Sendable {
    case light
    case moderate
    case heavy

    var label: String {
        switch self {
        case .light: return "Light"
        case .moderate: return "Moderate"
        case .heavy: return "Heavy"
        }
    }
}

struct RainNowcast: Equatable, Sendable {
    let start: Date
    let minutesUntilStart: Int
    let peakRateMmH: Double?
    let intensityTier: RainIntensityTier
    let rainyModels: Int
    let totalModels: Int
    let source: RainNowcastSource
}

/// What models agree on for a given hour.
struct Consensus: Equatable, Sendable {
    var envelopes: [Metric: Envelope] = [:]
    var apparentTemperature: Double?
    var dewPoint: Double?
    var humidity: Double?
    var surfacePressure: Double?
    var uvIndex: Double?
    var windGusts: Envelope?
    /// In degrees.
    var windDirection: Double?
    /// Median of the models providing it, in %.
    var precipitationProbability: Double?
    var rainAgreement: RainAgreement?
    /// Nil when there are fewer than two models to compare.
    var confidence: Confidence?

    subscript(metric: Metric) -> Envelope? { envelopes[metric] }
}

/// Models aligned on the same hours, with their consensus.
struct Comparison: Equatable, Sendable {
    let grid: TimeGrid
    /// In display order.
    let modelIDs: [String]
    /// Samples by model id. Each list has the size of the grid.
    let samples: [String: [HourlySample?]]
    /// Optional per-model accuracy weights when accuracy-weighted consensus is enabled.
    let modelWeights: [String: Double]
    /// True when at least 2 active models have accuracy weights applied.
    let isAccuracyWeighted: Bool
    /// Has the size of the grid.
    let consensus: [Consensus]

    init(forecasts: [ModelForecast], grid: TimeGrid, modelWeights: [String: Double] = [:]) {
        var samples: [String: [HourlySample?]] = [:]
        for forecast in forecasts {
            samples[forecast.modelID] = ForecastAligner.align(forecast, to: grid)
        }
        self.init(grid: grid, modelIDs: forecasts.map(\.modelID), samples: samples, modelWeights: modelWeights)
    }

    init(grid: TimeGrid, modelIDs: [String], samples: [String: [HourlySample?]], modelWeights: [String: Double] = [:]) {
        self.grid = grid
        self.modelIDs = modelIDs
        self.samples = samples
        let weightedActiveCount = modelIDs.filter { (modelWeights[$0] ?? 0) > 0 }.count
        let useWeights = weightedActiveCount >= 2
        self.modelWeights = useWeights ? modelWeights : [:]
        self.isAccuracyWeighted = useWeights
        let weightsByIndex: [Double] = modelIDs.map { id in
            useWeights ? (modelWeights[id] ?? AccuracyEngine.unrankedModelWeight) : 1.0
        }
        self.consensus = grid.indices.map { index in
            let hourSamples = modelIDs.map { id -> HourlySample? in
                guard let hours = samples[id], hours.indices.contains(index) else { return nil }
                return hours[index]
            }
            if useWeights {
                return ConsensusEngine.consensus(of: hourSamples, weights: weightsByIndex)
            }
            return ConsensusEngine.consensus(of: hourSamples)
        }
    }

    func sample(_ modelID: String, at index: Int) -> HourlySample? {
        guard let hours = samples[modelID], hours.indices.contains(index) else { return nil }
        return hours[index]
    }

    /// Sub-window of this comparison, keeping only the hours in `range` clamped to the grid.
    func slice(_ range: Range<Int>) -> Comparison {
        let lower = min(max(range.lowerBound, 0), grid.size)
        let upper = min(max(range.upperBound, lower), grid.size)
        let clamped = lower..<upper
        let slicedGrid = TimeGrid(start: grid.time(at: lower), size: clamped.count)
        var slicedSamples: [String: [HourlySample?]] = [:]
        for id in modelIDs {
            guard let hours = samples[id] else { continue }
            slicedSamples[id] = clamped.map { hours.indices.contains($0) ? hours[$0] : nil }
        }
        return Comparison(grid: slicedGrid, modelIDs: modelIDs, samples: slicedSamples, modelWeights: modelWeights)
    }

    /// One column of the matrix, covering one or several hours.
    struct Column: Equatable, Sendable {
        let time: Date
        let hours: Range<Int>
        let samples: [String: HourlySample]
        let consensus: Consensus
    }

    /// Groups hours to get one column every `stepHours` hours.
    func columns(stepHours: Int, timeZone: TimeZone) -> [Column] {
        let weightsByIndex: [Double] = modelIDs.map { id in
            isAccuracyWeighted ? (modelWeights[id] ?? AccuracyEngine.unrankedModelWeight) : 1.0
        }
        return grid.blocks(stepHours: stepHours, timeZone: timeZone).map { block in
            var merged: [String: HourlySample] = [:]
            for id in modelIDs {
                guard let hours = samples[id] else { continue }
                merged[id] = HourlySample.merge(Array(hours[block]))
            }
            let columnConsensus: Consensus
            if block.count == 1 {
                columnConsensus = consensus[block.lowerBound]
            } else if isAccuracyWeighted {
                columnConsensus = ConsensusEngine.consensus(of: modelIDs.map { merged[$0] }, weights: weightsByIndex)
            } else {
                columnConsensus = ConsensusEngine.consensus(of: modelIDs.map { merged[$0] })
            }
            return Column(
                time: grid.time(at: block.lowerBound),
                hours: block,
                samples: merged,
                consensus: columnConsensus
            )
        }
    }
}

/// Hour at which models disagree the most.
struct PeakDivergence: Equatable, Sendable {
    let index: Int
    let time: Date
    let metric: Metric
    let highestModelID: String
    let highestValue: Double
    let lowestModelID: String
    let lowestValue: Double

    var spread: Double { highestValue - lowestValue }
}

/// Longest period with good weather for outdoor activities.
struct OutdoorWindow: Equatable, Sendable {
    /// Hours of the grid.
    let hours: Range<Int>
    let start: Date
    let end: Date
    let confidence: Confidence
}

/// Everything Skysplit computes from aligned forecasts. Same rules and thresholds as Skysplit for Android.
enum ConsensusEngine {
    /// Minimum precipitation for a model to be considered as forecasting rain, in mm.
    static let rainThreshold = 0.1

    /// Maximum gaps between the coldest and the warmest model, in °C.
    static let highConfidenceMaxSpread = 3.0
    static let mediumConfidenceMaxSpread = 6.0

    /// Minimum shares of models agreeing on whether it will rain.
    static let highConfidenceMinRainAgreement = 0.8
    static let mediumConfidenceMinRainAgreement = 0.6

    /// Insights only look at the next two days.
    static let lookAheadHours = 48

    /// About 25 km/h, which is a moderate breeze.
    static let maxOutdoorWindSpeed = 7.0
    /// About 45 km/h.
    static let maxOutdoorWindGusts = 12.5
    /// At most one model out of five can forecast rain.
    static let maxOutdoorRainyModelsRatio = 0.2
    static let minOutdoorWindowHours = 2

    /// 3-hour barometric tendency threshold in hPa (±1.0 hPa marks rising or falling).
    static let pressureTrendThresholdHpa = 1.0

    /// Inline "Rain approaching" nowcast lookahead in hours.
    static let rainNowcastLookaheadHours = 2

    /// A spread of 3.0000000000000004 is still a spread of 3.
    private static let epsilon = 1e-6

    // MARK: - One hour

    static func consensus(of samples: [HourlySample?]) -> Consensus {
        let available = samples.compactMap { $0 }
        if available.isEmpty { return Consensus() }

        var envelopes: [Metric: Envelope] = [:]
        for metric in Metric.allCases {
            envelopes[metric] = envelope(of: available.compactMap { $0[metric] })
        }
        let humidityMedian = median(available.compactMap(\.humidity))
        let dewPointMedian = median(available.compactMap(\.dewPoint)) ?? {
            if let temp = envelopes[.temperature]?.median, let humidityMedian {
                return Solar.dewPoint(temperature: temp, humidity: humidityMedian)
            }
            return nil
        }()
        let rain = rainAgreement(of: available.compactMap(\.rainAmount))
        return Consensus(
            envelopes: envelopes,
            apparentTemperature: median(available.compactMap(\.apparentTemperature)),
            dewPoint: dewPointMedian,
            humidity: humidityMedian,
            surfacePressure: median(available.compactMap(\.surfacePressure)),
            uvIndex: median(available.compactMap(\.uvIndex)),
            windGusts: envelope(of: available.compactMap(\.windGusts)),
            windDirection: averageDirection(
                available.compactMap { sample in
                    sample.windDirection.map { (direction: $0, speed: sample.windSpeed ?? 0) }
                }
            ),
            precipitationProbability: median(available.compactMap(\.precipitationProbability)),
            rainAgreement: rain,
            confidence: confidence(temperature: envelopes[.temperature], rain: rain)
        )
    }

    /// Accuracy-weighted consensus preserving each metric's unweighted median in `Envelope.unweightedMedian`.
    static func consensus(of samples: [HourlySample?], weights: [Double]) -> Consensus {
        let paired: [(sample: HourlySample, weight: Double)] = zip(samples, weights).compactMap { sample, weight in
            guard let sample else { return nil }
            return (sample, weight)
        }
        if paired.isEmpty { return Consensus() }

        var envelopes: [Metric: Envelope] = [:]
        for metric in Metric.allCases {
            envelopes[metric] = weightedEnvelope(
                of: paired.compactMap { item in item.sample[metric].map { ($0, item.weight) } }
            )
        }
        let humidityWeighted = weightedMean(of: paired.compactMap { item in item.sample.humidity.map { ($0, item.weight) } })
        let dewPointWeighted = weightedMean(of: paired.compactMap { item in item.sample.dewPoint.map { ($0, item.weight) } }) ?? {
            if let temp = envelopes[.temperature]?.median, let humidityWeighted {
                return Solar.dewPoint(temperature: temp, humidity: humidityWeighted)
            }
            return nil
        }()
        let rain = rainAgreement(of: paired.compactMap { $0.sample.rainAmount })
        return Consensus(
            envelopes: envelopes,
            apparentTemperature: weightedMean(of: paired.compactMap { item in item.sample.apparentTemperature.map { ($0, item.weight) } }),
            dewPoint: dewPointWeighted,
            humidity: humidityWeighted,
            surfacePressure: weightedMean(of: paired.compactMap { item in item.sample.surfacePressure.map { ($0, item.weight) } }),
            uvIndex: weightedMean(of: paired.compactMap { item in item.sample.uvIndex.map { ($0, item.weight) } }),
            windGusts: weightedEnvelope(of: paired.compactMap { item in item.sample.windGusts.map { ($0, item.weight) } }),
            windDirection: averageDirection(
                paired.compactMap { item in
                    item.sample.windDirection.map { (direction: $0, speed: (item.sample.windSpeed ?? 0) * item.weight) }
                }
            ),
            precipitationProbability: weightedMean(of: paired.compactMap { item in item.sample.precipitationProbability.map { ($0, item.weight) } }),
            rainAgreement: rain,
            confidence: confidence(temperature: envelopes[.temperature], rain: rain)
        )
    }

    static func weightedMean(of pairs: [(value: Double, weight: Double)]) -> Double? {
        if pairs.isEmpty { return nil }
        if pairs.count == 1 { return pairs[0].value }
        var weightedSum = 0.0
        var totalWeight = 0.0
        for pair in pairs where pair.weight > 0 {
            weightedSum += pair.value * pair.weight
            totalWeight += pair.weight
        }
        return totalWeight > 0 ? weightedSum / totalWeight : median(pairs.map(\.value))
    }

    static func weightedEnvelope(of pairs: [(value: Double, weight: Double)]) -> Envelope? {
        guard !pairs.isEmpty else { return nil }
        let values = pairs.map(\.value)
        guard let unweighted = median(values), let minVal = values.min(), let maxVal = values.max() else { return nil }
        let weighted = weightedMean(of: pairs) ?? unweighted
        return Envelope(
            median: weighted,
            min: minVal,
            max: maxVal,
            count: pairs.count,
            unweightedMedian: unweighted
        )
    }

    /// 3-hour barometric tendency at `hour` in `comparison` (forward 3h change, falling back to trailing 3h near end).
    static func pressureTrend(in comparison: Comparison, at hour: Int) -> PressureTrend? {
        guard comparison.consensus.indices.contains(hour),
              let current = comparison.consensus[hour].surfacePressure
        else { return nil }
        let delta: Double
        if hour + 3 < comparison.consensus.count, let future = comparison.consensus[hour + 3].surfacePressure {
            delta = future - current
        } else if hour - 3 >= 0, let past = comparison.consensus[hour - 3].surfacePressure {
            delta = current - past
        } else {
            return nil
        }
        let direction: PressureTrendDirection
        if delta >= pressureTrendThresholdHpa - epsilon {
            direction = .rising
        } else if delta <= -pressureTrendThresholdHpa + epsilon {
            direction = .falling
        } else {
            direction = .steady
        }
        return PressureTrend(direction: direction, deltaHpa: delta)
    }

    /// Signed difference between `modelID`'s value and consensus median at `hour` (`modelValue - consensusMedian`).
    static func modelDelta(in comparison: Comparison, modelID: String, metric: Metric, at hour: Int) -> Double? {
        guard comparison.consensus.indices.contains(hour),
              let modelValue = comparison.sample(modelID, at: hour)?[metric],
              let medianValue = comparison.consensus[hour][metric]?.median
        else { return nil }
        return modelValue - medianValue
    }

    /// Detects rain approaching within the next 2 hours from multi-model hourly forecasts and/or
    /// RainViewer nowcast frames. Returns nil if already raining now or no rain starts within 2 hours.
    static func rainApproachingNowcast(
        in comparison: Comparison,
        now: Date,
        radarStart: Date? = nil,
        radarPeakMmH: Double? = nil
    ) -> RainNowcast? {
        let lookaheadSeconds = TimeInterval(rainNowcastLookaheadHours * 3600)

        if let currentRain = comparison.consensus.first?.rainAgreement,
           currentRain.totalModels > 0,
           currentRain.rainyModels * 2 >= currentRain.totalModels {
            return nil
        }

        var modelStart: Date?
        var modelRainy = 0
        var modelTotal = 0
        var modelPeak: Double?

        if comparison.consensus.count > 1 {
            for index in 1..<comparison.consensus.count {
                let time = comparison.grid.time(at: index)
                let delta = time.timeIntervalSince(now)
                if delta <= 0 { continue }
                if delta > lookaheadSeconds { break }
                let consensus = comparison.consensus[index]
                if let rain = consensus.rainAgreement,
                   rain.totalModels > 0,
                   rain.rainyModels * 2 >= rain.totalModels {
                    modelStart = time
                    modelRainy = rain.rainyModels
                    modelTotal = rain.totalModels
                    let nextRate = index + 1 < comparison.consensus.count ? comparison.consensus[index + 1][.rain]?.median : nil
                    let currentRate = consensus[.rain]?.median ?? consensus[.rain]?.max
                    modelPeak = [currentRate, nextRate].compactMap { $0 }.max()
                    break
                }
            }
        }

        let validRadarStart: Date? = radarStart.flatMap { start in
            let delta = start.timeIntervalSince(now)
            return (delta >= 60 && delta <= lookaheadSeconds) ? start : nil
        }

        let source: RainNowcastSource
        let chosenStart: Date
        switch (validRadarStart, modelStart) {
        case let (r?, m?):
            source = .radarAndModels
            chosenStart = min(r, m)
        case let (r?, nil):
            source = .radar
            chosenStart = r
        case let (nil, m?):
            source = .models
            chosenStart = m
        case (nil, nil):
            return nil
        }

        let minutes = min(max(Int((chosenStart.timeIntervalSince(now) / 60).rounded()), 1), rainNowcastLookaheadHours * 60)
        let peak = [radarPeakMmH, modelPeak].compactMap { $0 }.max()
        return RainNowcast(
            start: chosenStart,
            minutesUntilStart: minutes,
            peakRateMmH: peak,
            intensityTier: rainIntensityTier(peak),
            rainyModels: modelRainy,
            totalModels: modelTotal,
            source: source
        )
    }

    static func rainIntensityTier(_ rateMmH: Double?) -> RainIntensityTier {
        guard let rateMmH, rateMmH >= 1.0 else { return .light }
        return rateMmH >= 4.0 ? .heavy : .moderate
    }

    static func formatNowcastCountdown(minutes: Int, approximate: Bool = true) -> String {
        let clamped = max(minutes, 1)
        let prefix = approximate ? "~" : ""
        if clamped < 60 { return "in \(prefix)\(clamped) min" }
        if clamped % 60 == 0 { return "in \(prefix)\(clamped / 60)h" }
        return "in \(prefix)\(clamped / 60)h \(clamped % 60)m"
    }

    static func median(_ values: [Double]) -> Double? {
        if values.isEmpty { return nil }
        let sorted = values.sorted()
        let middle = sorted.count / 2
        return sorted.count % 2 == 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2
    }

    static func envelope(of values: [Double]) -> Envelope? {
        guard let median = median(values), let min = values.min(), let max = values.max() else { return nil }
        return Envelope(median: median, min: min, max: max, count: values.count)
    }

    static func isRain(_ amount: Double) -> Bool {
        amount >= rainThreshold - epsilon
    }

    /// - Parameter amounts: see `HourlySample.rainAmount`.
    static func rainAgreement(of amounts: [Double]) -> RainAgreement? {
        if amounts.isEmpty { return nil }
        return RainAgreement(rainyModels: amounts.filter(isRain).count, totalModels: amounts.count)
    }

    /// Confidence is the weakest of temperature and rain confidences: models agreeing on the temperature don't help
    /// much if half of them forecast rain.
    static func confidence(temperature: Envelope?, rain: RainAgreement?) -> Confidence? {
        var levels: [Confidence] = []
        if let temperature, temperature.count >= 2 {
            if temperature.spread <= highConfidenceMaxSpread + epsilon {
                levels.append(.high)
            } else if temperature.spread <= mediumConfidenceMaxSpread + epsilon {
                levels.append(.medium)
            } else {
                levels.append(.low)
            }
        }
        if let rain, rain.totalModels >= 2 {
            if rain.agreement >= highConfidenceMinRainAgreement - epsilon {
                levels.append(.high)
            } else if rain.agreement >= mediumConfidenceMinRainAgreement - epsilon {
                levels.append(.medium)
            } else {
                levels.append(.low)
            }
        }
        return levels.min()
    }

    /// Average of directions, weighted by speed.
    ///
    /// - Returns: nil when there is no dominant direction.
    static func averageDirection(_ winds: [(direction: Double, speed: Double)]) -> Double? {
        if winds.isEmpty { return nil }
        // Direction still matters when all models forecast calm wind.
        let weighted = winds.contains { $0.speed > 0 } ? winds : winds.map { (direction: $0.direction, speed: 1.0) }
        let x = weighted.reduce(0) { $0 + cos($1.direction * .pi / 180) * $1.speed }
        let y = weighted.reduce(0) { $0 + sin($1.direction * .pi / 180) * $1.speed }
        if x * x + y * y < 1e-9 { return nil }
        return positiveRemainder(atan2(y, x) * 180 / .pi, 360)
    }

    // MARK: - Next 48 hours

    /// Below that, disagreements are just noise. In the units of the forecasts.
    static func minDivergence(for metric: Metric) -> Double {
        switch metric {
        case .temperature: return 1.5
        case .wind: return 2.0
        case .rain: return 0.5
        case .clouds: return 25.0
        }
    }

    /// - Returns: nil when models agree on the next 48 hours, or when there are fewer than two of them.
    static func biggestSplit(in comparison: Comparison, metric: Metric = .temperature) -> PeakDivergence? {
        var peak: (index: Int, spread: Double)?
        for index in nextHours(of: comparison) {
            guard let envelope = comparison.consensus[index][metric], envelope.count >= 2 else { continue }
            // The first hour wins when several have the same spread.
            if let current = peak, envelope.spread <= current.spread { continue }
            peak = (index, envelope.spread)
        }
        guard let peak, peak.spread >= minDivergence(for: metric) else { return nil }

        var highest: (id: String, value: Double)?
        var lowest: (id: String, value: Double)?
        for id in comparison.modelIDs {
            guard let value = comparison.sample(id, at: peak.index)?[metric] else { continue }
            if value > (highest?.value ?? -.infinity) { highest = (id, value) }
            if value < (lowest?.value ?? .infinity) { lowest = (id, value) }
        }
        guard let highest, let lowest else { return nil }
        return PeakDivergence(
            index: peak.index,
            time: comparison.grid.time(at: peak.index),
            metric: metric,
            highestModelID: highest.id,
            highestValue: highest.value,
            lowestModelID: lowest.id,
            lowestValue: lowest.value
        )
    }

    /// - Parameter isDaylight: whether the hour starting at the given time is during the day.
    /// - Returns: nil when there are no two consecutive hours of good weather in the next 48 hours.
    static func bestOutdoorWindow(in comparison: Comparison, isDaylight: (Date) -> Bool) -> OutdoorWindow? {
        var best: Range<Int>?
        var windowStart: Int?
        let hours = nextHours(of: comparison)
        for index in hours.lowerBound...hours.upperBound {
            let isSuitable = index < hours.upperBound
                && isSuitableForOutdoor(comparison.consensus[index])
                && isDaylight(comparison.grid.time(at: index))
            if isSuitable {
                if windowStart == nil { windowStart = index }
            } else if let start = windowStart {
                // The first window wins when several have the same length.
                if index - start > (best?.count ?? 0) { best = start..<index }
                windowStart = nil
            }
        }

        guard let best, best.count >= minOutdoorWindowHours else { return nil }
        let confidentHours = best.filter { comparison.consensus[$0].confidence == .high }.count
        return OutdoorWindow(
            hours: best,
            start: comparison.grid.time(at: best.lowerBound),
            end: comparison.grid.time(at: best.upperBound),
            confidence: confidentHours * 2 > best.count ? .high : .medium
        )
    }

    /// Number of models forecasting rain at any time during the next `hours`. Models can agree that it will rain
    /// without agreeing on when.
    static func rainOutlook(in comparison: Comparison, hours: Int) -> RainAgreement? {
        let peaks: [Double] = comparison.modelIDs.compactMap { id in
            comparison.samples[id]?.prefix(hours).compactMap { $0?.rainAmount }.max()
        }
        return rainAgreement(of: peaks)
    }

    static func isSuitableForOutdoor(_ consensus: Consensus) -> Bool {
        guard
            let confidence = consensus.confidence,
            let rain = consensus.rainAgreement,
            let precipitation = consensus[.rain],
            let wind = consensus[.wind]
        else { return false }
        return confidence >= .medium
            && rain.ratio <= maxOutdoorRainyModelsRatio + epsilon
            && precipitation.median < rainThreshold
            && wind.median <= maxOutdoorWindSpeed
            && (consensus.windGusts?.median ?? 0) <= maxOutdoorWindGusts
    }

    private static func nextHours(of comparison: Comparison) -> Range<Int> {
        0..<min(comparison.grid.size, lookAheadHours)
    }
}
