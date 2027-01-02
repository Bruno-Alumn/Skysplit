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

    var ratio: Double { totalModels > 0 ? Double(rainyModels) / Double(totalModels) : 0 }

    /// Share of models agreeing with the majority, whether it is about rain or dry weather. Between 0.5 and 1.
    var agreement: Double {
        totalModels > 0 ? Double(max(rainyModels, totalModels - rainyModels)) / Double(totalModels) : 0
    }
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

    /// Canonical cross-platform light-mode sRGB hex token shared across macOS, iOS, and Android.
    var lightColor: UInt32 {
        switch self {
        case .high: return 0x0B7A34
        case .medium: return 0x9A6200
        case .low: return 0xC62828
        }
    }

    /// Canonical cross-platform dark-mode sRGB hex token shared across macOS, iOS, and Android.
    var darkColor: UInt32 {
        switch self {
        case .high: return 0x3DBE6C
        case .medium: return 0xF2B33D
        case .low: return 0xFF7B72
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

struct PressureHistoryPoint: Equatable, Sendable {
    let hourIndex: Int
    let time: Date
    let medianHpa: Double
    let minHpa: Double
    let maxHpa: Double
    let modelCount: Int
    let delta3hHpa: Double?
}

struct PressureFrontMarker: Equatable, Sendable {
    let hourIndex: Int
    let time: Date
    let pressureHpa: Double
    let dropHpa: Double
    let windowHours: Int
    let isSevere: Bool
    let label: String
}

struct PressureHistory48h: Equatable, Sendable {
    let points: [PressureHistoryPoint]
    let minHpa: Double
    let maxHpa: Double
    let netChangeHpa: Double
    let frontMarkers: [PressureFrontMarker]

    var hasRapidDrop: Bool { !frontMarkers.isEmpty }
    var hasEnvelopeSpread: Bool {
        points.contains { $0.modelCount >= 2 && ($0.maxHpa - $0.minHpa) >= 0.3 }
    }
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

    init(
        forecasts: [ModelForecast],
        grid: TimeGrid,
        modelWeights: [String: Double] = [:],
        daylight: [Bool]? = nil
    ) {
        var samples: [String: [HourlySample?]] = [:]
        for forecast in forecasts {
            samples[forecast.modelID] = ForecastAligner.align(forecast, to: grid)
        }
        self.init(
            grid: grid,
            modelIDs: forecasts.map(\.modelID),
            samples: samples,
            modelWeights: modelWeights,
            daylight: daylight
        )
    }

    init(
        grid: TimeGrid,
        modelIDs: [String],
        samples: [String: [HourlySample?]],
        modelWeights: [String: Double] = [:],
        daylight: [Bool]? = nil
    ) {
        self.grid = grid
        self.modelIDs = modelIDs
        self.samples = samples
        let sanitizedWeights: [String: Double] = modelWeights.reduce(into: [:]) { acc, entry in
            if entry.value.isFinite && entry.value > 0 {
                acc[entry.key] = entry.value
            }
        }
        let weightedActiveCount = modelIDs.filter { sanitizedWeights[$0] != nil }.count
        let useWeights = weightedActiveCount >= 2
        self.modelWeights = useWeights ? sanitizedWeights : [:]
        self.isAccuracyWeighted = useWeights
        let explicitWeightFlags: [Bool] = modelIDs.map { sanitizedWeights[$0] != nil }
        let weightsByIndex: [Double] = modelIDs.map { id in
            useWeights ? (sanitizedWeights[id] ?? AccuracyEngine.unrankedModelWeight) : 1.0
        }
        self.consensus = grid.indices.map { index in
            let hourSamples = modelIDs.map { id -> HourlySample? in
                guard let hours = samples[id], hours.indices.contains(index) else { return nil }
                return hours[index]
            }
            let hourDaylight: Bool? = daylight.flatMap { $0.indices.contains(index) ? $0[index] : nil }
            if useWeights {
                let rankedPresentAtHour = zip(hourSamples, explicitWeightFlags).filter { $0.0 != nil && $0.1 }.count
                if rankedPresentAtHour >= 2 {
                    return ConsensusEngine.consensus(
                        of: hourSamples,
                        weights: weightsByIndex,
                        rankedFlags: explicitWeightFlags,
                        isDaylight: hourDaylight
                    )
                }
            }
            return ConsensusEngine.consensus(of: hourSamples, isDaylight: hourDaylight)
        }
    }

    private init(
        grid: TimeGrid,
        modelIDs: [String],
        samples: [String: [HourlySample?]],
        modelWeights: [String: Double],
        isAccuracyWeighted: Bool,
        consensus: [Consensus]
    ) {
        self.grid = grid
        self.modelIDs = modelIDs
        self.samples = samples
        self.modelWeights = modelWeights
        self.isAccuracyWeighted = isAccuracyWeighted
        self.consensus = consensus
    }

    func sample(_ modelID: String, at index: Int) -> HourlySample? {
        guard let hours = samples[modelID], hours.indices.contains(index) else { return nil }
        return hours[index]
    }

    /// Sub-window of this comparison, keeping only the hours in `range` clamped to the grid.
    /// Slices precomputed consensus directly so daylight-clamped UV is preserved without redundant recomputation.
    func slice(_ range: Range<Int>) -> Comparison {
        let lower = min(max(range.lowerBound, 0), grid.size)
        let upper = min(max(range.upperBound, lower), grid.size)
        let clamped = lower..<upper
        let slicedGrid = TimeGrid(start: grid.time(at: lower), size: clamped.count)
        var slicedSamples: [String: [HourlySample?]] = [:]
        slicedSamples.reserveCapacity(modelIDs.count)
        for id in modelIDs {
            guard let hours = samples[id] else { continue }
            slicedSamples[id] = clamped.map { hours.indices.contains($0) ? hours[$0] : nil }
        }
        let slicedConsensus = Array(consensus[clamped])
        return Comparison(
            grid: slicedGrid,
            modelIDs: modelIDs,
            samples: slicedSamples,
            modelWeights: modelWeights,
            isAccuracyWeighted: isAccuracyWeighted,
            consensus: slicedConsensus
        )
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
        let explicitWeightFlags: [Bool] = modelIDs.map { modelWeights[$0] != nil }
        let weightsByIndex: [Double] = modelIDs.map { id in
            isAccuracyWeighted ? (modelWeights[id] ?? AccuracyEngine.unrankedModelWeight) : 1.0
        }
        return grid.blocks(stepHours: stepHours, timeZone: timeZone).map { block in
            var merged: [String: HourlySample] = [:]
            for id in modelIDs {
                guard let hours = samples[id] else { continue }
                merged[id] = HourlySample.merge(Array(hours[block]))
            }
            let columnSamples = modelIDs.map { merged[$0] }
            let columnConsensus: Consensus
            if block.count == 1 {
                columnConsensus = consensus[block.lowerBound]
            } else if isAccuracyWeighted,
                      zip(columnSamples, explicitWeightFlags).filter({ $0.0 != nil && $0.1 }).count >= 2 {
                columnConsensus = ConsensusEngine.consensus(
                    of: columnSamples,
                    weights: weightsByIndex,
                    rankedFlags: explicitWeightFlags
                )
            } else {
                columnConsensus = ConsensusEngine.consensus(of: columnSamples)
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

/// Daylight constraint for outdoor windows.
enum OutdoorDaylightMode: String, Codable, CaseIterable, Sendable {
    case daylight = "DAY"
    case night = "NIGHT"
    case any = "ANY"

    var label: String {
        switch self {
        case .daylight: return "Day"
        case .night: return "Night"
        case .any: return "Any"
        }
    }

    static func fromWireCode(_ code: String?) -> OutdoorDaylightMode {
        switch code?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
        case "NIGHT": return .night
        case "ANY": return .any
        default: return .daylight
        }
    }
}

/// Customizable outdoor-window thresholds synced via Tailscale Sync.
struct CustomOutdoorThresholds: Codable, Equatable, Sendable {
    static let defaultMaxWindKmh = 25.0
    static let defaultMaxCloudPct = 80.0
    static let defaultMinTempC = 5.0
    static let defaultMaxTempC = 30.0

    /// What the editors offer.
    static let windLimitsKmh: [Double] = [15, 20, 25, 35, 50]
    static let cloudLimitsPct: [Double] = [20, 40, 60, 80, 100]
    static let tempBands: [(min: Double, max: Double)] = [(-5, 15), (5, 25), (5, 30), (12, 28), (-15, 40)]

    /// The limits on offer that are closest to these, which may come from another device.
    var nearestWindLimit: Double {
        Self.windLimitsKmh.min { abs($0 - maxWindKmh) < abs($1 - maxWindKmh) } ?? Self.defaultMaxWindKmh
    }

    var nearestCloudLimit: Double {
        Self.cloudLimitsPct.min { abs($0 - maxCloudPct) < abs($1 - maxCloudPct) } ?? Self.defaultMaxCloudPct
    }

    var nearestTempBand: Int {
        func gap(_ index: Int) -> Double {
            abs(Self.tempBands[index].min - minTempC) + abs(Self.tempBands[index].max - maxTempC)
        }
        return Self.tempBands.indices.min { gap($0) < gap($1) } ?? 2
    }

    var maxWindKmh: Double = defaultMaxWindKmh
    var maxCloudPct: Double = defaultMaxCloudPct
    var minTempC: Double = defaultMinTempC
    var maxTempC: Double = defaultMaxTempC
    var daylightMode: OutdoorDaylightMode = .daylight

    func normalized() -> CustomOutdoorThresholds {
        let safeWind = maxWindKmh.isFinite ? maxWindKmh : Self.defaultMaxWindKmh
        let safeCloud = maxCloudPct.isFinite ? maxCloudPct : Self.defaultMaxCloudPct
        let safeMin = minTempC.isFinite ? minTempC : Self.defaultMinTempC
        let safeMax = maxTempC.isFinite ? maxTempC : Self.defaultMaxTempC
        let wind = min(max(safeWind, 10.0), 60.0)
        let cloud = min(max(safeCloud, 10.0), 100.0)
        let lo = min(max(safeMin, -20.0), 35.0)
        let hi = min(max(safeMax, lo + 2.0), 45.0)
        return CustomOutdoorThresholds(
            maxWindKmh: wind,
            maxCloudPct: cloud,
            minTempC: lo,
            maxTempC: hi,
            daylightMode: daylightMode
        )
    }
}

/// Outdoor activity presets aligned 1:1 with Android's `OutdoorPreset` wire IDs.
enum OutdoorPreset: String, Codable, CaseIterable, Sendable {
    case general = "GENERAL"
    case running = "RUNNING"
    case cycling = "CYCLING"
    case hiking = "HIKING"
    case stargazing = "STARGAZING"
    case waterWind = "WATER_WIND"
    case custom = "CUSTOM"

    var label: String {
        switch self {
        case .general: return "General"
        case .running: return "Run"
        case .cycling: return "Cycle"
        case .hiking: return "Hiking"
        case .stargazing: return "Stargaze"
        case .waterWind: return "Water / Wind"
        case .custom: return "Custom"
        }
    }

    /// Why there is no window.
    var noWindowReason: String {
        switch self {
        case .stargazing: return "Too cloudy, wet or uncertain"
        case .custom: return "No 2\u{00A0}h match for limits"
        default: return "Too wet, windy or uncertain"
        }
    }

    var windowTitle: String {
        switch self {
        case .general: return "Best outdoor window"
        case .running: return "Best run window"
        case .cycling: return "Best cycling window"
        case .hiking: return "Best hiking window"
        case .stargazing: return "Best stargazing window"
        case .waterWind: return "Best water / wind window"
        case .custom: return "Best custom window"
        }
    }

    var symbolName: String {
        switch self {
        case .general: return "figure.walk"
        case .running: return "figure.run"
        case .cycling: return "bicycle"
        case .hiking: return "figure.hiking"
        case .stargazing: return "sparkles"
        case .waterWind: return "wind"
        case .custom: return "slider.horizontal.3"
        }
    }

    static func fromWireIdStrict(_ id: String?) -> OutdoorPreset? {
        guard let normalized = id?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased(),
              !normalized.isEmpty else {
            return nil
        }
        return OutdoorPreset(rawValue: normalized)
    }

    static func fromWireId(_ id: String?) -> OutdoorPreset {
        fromWireIdStrict(id) ?? .general
    }
}

/// Longest period with good weather for outdoor activities.
struct OutdoorWindow: Equatable, Sendable {
    /// Hours of the grid.
    let hours: Range<Int>
    let start: Date
    let end: Date
    let confidence: Confidence
    let preset: OutdoorPreset

    init(hours: Range<Int>, start: Date, end: Date, confidence: Confidence, preset: OutdoorPreset = .general) {
        self.hours = hours
        self.start = start
        self.end = end
        self.confidence = confidence
        self.preset = preset
    }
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

    /// Exact 25 km/h (6.944 m/s), matching Skysplit for Android's `GENERAL` preset.
    static let maxOutdoorWindSpeed = 25.0 / 3.6
    /// Exact 45 km/h (12.5 m/s).
    static let maxOutdoorWindGusts = 45.0 / 3.6
    /// At most one model out of five can forecast rain.
    static let maxOutdoorRainyModelsRatio = 0.2
    /// High precipitation probability rejects an outdoor window even when accumulation is 0 mm trace.
    static let maxOutdoorPrecipProbabilityPct = 60.0
    /// Moderate precipitation probability downgrades an ideal outdoor hour to suitable (0.5).
    static let idealMaxOutdoorPrecipProbabilityPct = 40.0
    static let minOutdoorWindowHours = 2

    /// 3-hour barometric tendency threshold in hPa (±1.0 hPa marks rising or falling).
    static let pressureTrendThresholdHpa = 1.0

    /// Rapid barometric drop thresholds signaling approaching storm fronts.
    static let pressureRapidDrop3hHpa = -4.0
    static let pressureSevereDrop3hHpa = -6.0
    static let pressureRapidDrop6hHpa = -6.0
    static let pressureSevereDrop6hHpa = -10.0
    static let pressureFrontMinSeparationHours = 6

    /// Inline "Rain approaching" nowcast lookahead in hours.
    static let rainNowcastLookaheadHours = 2

    /// A spread of 3.0000000000000004 is still a spread of 3.
    private static let epsilon = 1e-6

    /// Minimum MAD outlier floor per metric family (matching Android `ConsensusEngine` Pass 11 contract).
    static let defaultMinOutlierDelta = 6.0
    static let percentageMinOutlierDelta = 25.0
    static let uvMinOutlierDelta = 3.0
    static let snowRatioMinOutlierDelta = 0.4

    static func sanitizedMetricValue(_ sample: HourlySample, metric: Metric) -> Double? {
        guard let raw = sample[metric], raw.isFinite else { return nil }
        switch metric {
        case .temperature:
            return (-100.0...70.0).contains(raw) ? raw : nil
        case .wind:
            return raw >= -epsilon && raw <= 150.0 ? max(raw, 0) : nil
        case .rain:
            return raw >= -epsilon && raw <= 1000.0 ? max(raw, 0) : nil
        case .clouds, .humidity:
            return raw >= -epsilon ? min(max(raw, 0), 100) : nil
        }
    }

    static func sanitizedApparentTemperature(_ raw: Double?) -> Double? {
        guard let raw, raw.isFinite, (-120.0...80.0).contains(raw) else { return nil }
        return raw
    }

    static func sanitizedDewPoint(_ raw: Double?) -> Double? {
        guard let raw, raw.isFinite, (-120.0...70.0).contains(raw) else { return nil }
        return raw
    }

    static func sanitizedWindGust(_ raw: Double?) -> Double? {
        guard let raw, raw.isFinite, raw >= -epsilon, raw <= 150.0 else { return nil }
        return max(raw, 0)
    }

    static func sanitizedUVIndex(_ raw: Double?) -> Double? {
        guard let raw, raw.isFinite, raw >= -epsilon, raw <= 30.0 else { return nil }
        return max(raw, 0)
    }

    static func sanitizedPressure(_ raw: Double?) -> Double? {
        guard let raw, raw.isFinite, (800.0...1100.0).contains(raw) else { return nil }
        return raw
    }

    private static func minOutlierDelta(for metric: Metric) -> Double {
        switch metric {
        case .clouds, .humidity: return percentageMinOutlierDelta
        case .temperature, .wind, .rain: return defaultMinOutlierDelta
        }
    }

    // MARK: - One hour

    static func consensus(of samples: [HourlySample?], isDaylight: Bool? = nil) -> Consensus {
        let available = samples.compactMap { $0 }
        if available.isEmpty { return Consensus() }

        var envelopes: [Metric: Envelope] = [:]
        for metric in Metric.allCases {
            envelopes[metric] = envelope(of: available.compactMap { sanitizedMetricValue($0, metric: metric) })
        }
        let humidityMedian = envelopes[.humidity]?.median
        let dewPointMedian = median(available.compactMap { sanitizedDewPoint($0.dewPoint) }) ?? {
            if let temp = envelopes[.temperature]?.median, let humidityMedian {
                return Solar.dewPoint(temperature: temp, humidity: humidityMedian)
            }
            return nil
        }()
        let rain = rainAgreement(of: available.compactMap(\.rainAmount))
        let rawUV = median(available.compactMap { sanitizedUVIndex($0.uvIndex) })
        let resolvedUV: Double? = (rawUV != nil && isDaylight == false) ? 0.0 : rawUV
        return Consensus(
            envelopes: envelopes,
            apparentTemperature: median(available.compactMap { sanitizedApparentTemperature($0.apparentTemperature) }),
            dewPoint: dewPointMedian,
            humidity: humidityMedian,
            surfacePressure: median(available.compactMap { sanitizedPressure($0.surfacePressure) }),
            uvIndex: resolvedUV,
            windGusts: envelope(of: available.compactMap { sanitizedWindGust($0.windGusts) }),
            windDirection: averageDirection(
                available.compactMap { sample in
                    sample.windDirection.map { dir in
                        let safeSpeed = sanitizedMetricValue(sample, metric: .wind) ?? 0
                        return (direction: dir, speed: safeSpeed)
                    }
                }
            ),
            precipitationProbability: median(available.compactMap {
                $0.precipitationProbability.flatMap { $0.isFinite && $0 >= -epsilon ? min(max($0, 0), 100) : nil }
            }),
            rainAgreement: rain,
            confidence: confidence(temperature: envelopes[.temperature], rain: rain)
        )
    }

    /// Accuracy-weighted consensus preserving each metric's unweighted median in `Envelope.unweightedMedian`.
    /// When `rankedFlags` is provided, each metric requires at least 2 explicitly ranked models contributing
    /// data to apply outlier-resistant weighted mean, falling back cleanly to the unweighted median when
    /// short-horizon models drop off mid-week so unranked models never suffer an arithmetic-mean cliff.
    static func consensus(
        of samples: [HourlySample?],
        weights: [Double],
        rankedFlags: [Bool]? = nil,
        isDaylight: Bool? = nil
    ) -> Consensus {
        let flags = rankedFlags ?? Array(repeating: true, count: samples.count)
        let paired: [(sample: HourlySample, weight: Double, isRanked: Bool)] = zip(zip(samples, weights), flags).compactMap { pair, isRanked in
            guard let sample = pair.0 else { return nil }
            let safeWeight = pair.1.isFinite && pair.1 > 0 ? pair.1 : AccuracyEngine.unrankedModelWeight
            return (sample, safeWeight, isRanked)
        }
        if paired.isEmpty { return Consensus() }

        func envFor(minOutlierDelta: Double = defaultMinOutlierDelta, _ extract: (HourlySample) -> Double?) -> Envelope? {
            let items: [(value: Double, weight: Double, isRanked: Bool)] = paired.compactMap { item in
                guard let v = extract(item.sample), v.isFinite else { return nil }
                return (v, item.weight, item.isRanked)
            }
            guard !items.isEmpty else { return nil }
            let rankedCount = items.filter(\.isRanked).count
            if rankedCount >= 2 {
                return weightedEnvelope(of: items.map { ($0.value, $0.weight) }, minOutlierDelta: minOutlierDelta)
            }
            return envelope(of: items.map(\.value))
        }

        func scalarFor(minOutlierDelta: Double = defaultMinOutlierDelta, _ extract: (HourlySample) -> Double?) -> Double? {
            let items: [(value: Double, weight: Double, isRanked: Bool)] = paired.compactMap { item in
                guard let v = extract(item.sample), v.isFinite else { return nil }
                return (v, item.weight, item.isRanked)
            }
            guard !items.isEmpty else { return nil }
            let rankedCount = items.filter(\.isRanked).count
            if rankedCount >= 2 {
                return weightedMean(of: items.map { ($0.value, $0.weight) }, minOutlierDelta: minOutlierDelta)
            }
            return median(items.map(\.value))
        }

        var envelopes: [Metric: Envelope] = [:]
        for metric in Metric.allCases {
            envelopes[metric] = envFor(minOutlierDelta: minOutlierDelta(for: metric)) {
                sanitizedMetricValue($0, metric: metric)
            }
        }
        let humidityWeighted = envelopes[.humidity]?.median
        let dewPointWeighted = scalarFor { sanitizedDewPoint($0.dewPoint) } ?? {
            if let temp = envelopes[.temperature]?.median, let humidityWeighted {
                return Solar.dewPoint(temperature: temp, humidity: humidityWeighted)
            }
            return nil
        }()
        let rain = rainAgreement(of: paired.compactMap { $0.sample.rainAmount })
        let rankedWindCount = paired.filter { $0.isRanked && $0.sample.windDirection?.isFinite == true }.count
        let rawUV = scalarFor(minOutlierDelta: uvMinOutlierDelta) { sanitizedUVIndex($0.uvIndex) }
        let resolvedUV: Double? = (rawUV != nil && isDaylight == false) ? 0.0 : rawUV
        return Consensus(
            envelopes: envelopes,
            apparentTemperature: scalarFor { sanitizedApparentTemperature($0.apparentTemperature) },
            dewPoint: dewPointWeighted,
            humidity: humidityWeighted,
            surfacePressure: scalarFor { sanitizedPressure($0.surfacePressure) },
            uvIndex: resolvedUV,
            windGusts: envFor { sanitizedWindGust($0.windGusts) },
            windDirection: averageDirection(
                paired.compactMap { item in
                    item.sample.windDirection.map { dir in
                        let safeSpeed = sanitizedMetricValue(item.sample, metric: .wind) ?? 0
                        return (direction: dir, speed: safeSpeed * (rankedWindCount >= 2 ? item.weight : 1.0))
                    }
                }
            ),
            precipitationProbability: scalarFor(minOutlierDelta: percentageMinOutlierDelta) {
                $0.precipitationProbability.flatMap { $0.isFinite && $0 >= -epsilon ? min(max($0, 0), 100) : nil }
            },
            rainAgreement: rain,
            confidence: confidence(temperature: envelopes[.temperature], rain: rain)
        )
    }

    /// MAD-guarded accuracy-weighted mean matching Android `ConsensusEngine` Pass 11 contract.
    /// For `>= 3` positive-weight finite pairs, excludes rogue outliers with `|v - median| > max(3.5 * 1.4826 * MAD, minOutlierDelta)`
    /// whenever at least 2 inliers remain, preventing a single broken model from skewing weighted consensus.
    static func weightedMean(
        of pairs: [(value: Double, weight: Double)],
        minOutlierDelta: Double = defaultMinOutlierDelta
    ) -> Double? {
        let finitePairs = pairs.filter { $0.value.isFinite }
        if finitePairs.isEmpty { return nil }
        if finitePairs.count == 1 { return finitePairs[0].value }

        let positivePairs = finitePairs.filter { $0.weight.isFinite && $0.weight > 0 }
        guard !positivePairs.isEmpty else {
            return median(finitePairs.map(\.value))
        }
        if positivePairs.count == 1 { return positivePairs[0].value }

        let activePairs: [(value: Double, weight: Double)]
        if positivePairs.count >= 3, let med = median(positivePairs.map(\.value)) {
            let deviations = positivePairs.map { abs($0.value - med) }
            let mad = median(deviations) ?? 0.0
            let safeMinDelta = (minOutlierDelta.isFinite && minOutlierDelta > 0) ? minOutlierDelta : defaultMinOutlierDelta
            let cutoff = max(3.5 * 1.4826 * mad, safeMinDelta)
            let inliers = positivePairs.filter { abs($0.value - med) <= cutoff + 1e-9 }
            activePairs = inliers.count >= 2 ? inliers : positivePairs
        } else {
            activePairs = positivePairs
        }

        var weightedSum = 0.0
        var totalWeight = 0.0
        for pair in activePairs {
            weightedSum += pair.value * pair.weight
            totalWeight += pair.weight
        }
        if totalWeight > 0 && weightedSum.isFinite && totalWeight.isFinite {
            let result = weightedSum / totalWeight
            if result.isFinite { return result }
        }
        return median(finitePairs.map(\.value))
    }

    static func weightedEnvelope(
        of pairs: [(value: Double, weight: Double)],
        minOutlierDelta: Double = defaultMinOutlierDelta
    ) -> Envelope? {
        let finitePairs = pairs.filter { $0.value.isFinite }
        guard !finitePairs.isEmpty else { return nil }
        let values = finitePairs.map(\.value)
        guard let unweighted = median(values), let minVal = values.min(), let maxVal = values.max() else { return nil }
        let weighted = weightedMean(of: finitePairs, minOutlierDelta: minOutlierDelta) ?? unweighted
        return Envelope(
            median: weighted,
            min: minVal,
            max: maxVal,
            count: finitePairs.count,
            unweightedMedian: unweighted
        )
    }

    /// 3-hour barometric tendency at `hour` in `comparison` (forward 3h change, falling back to trailing 3h near end).
    static func pressureTrend(in comparison: Comparison, at hour: Int) -> PressureTrend? {
        guard comparison.consensus.indices.contains(hour),
              let current = comparison.consensus[hour].surfacePressure,
              current.isFinite
        else { return nil }
        let delta: Double
        if hour + 3 < comparison.consensus.count,
           let future = comparison.consensus[hour + 3].surfacePressure,
           future.isFinite {
            delta = future - current
        } else if hour - 3 >= 0,
                  let past = comparison.consensus[hour - 3].surfacePressure,
                  past.isFinite {
            delta = current - past
        } else {
            return nil
        }
        guard delta.isFinite else { return nil }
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

    /// Builds the 48-hour sea-level barometric pressure curve, multi-model pressure envelope,
    /// and rapid-drop storm-front markers directly from aligned forecasts.
    /// Parity-aligned with Android `ConsensusEngine.pressureHistory48h`.
    static func pressureHistory48h(
        in comparison: Comparison,
        maxHours: Int = lookAheadHours
    ) -> PressureHistory48h? {
        let limit = min(comparison.consensus.count, maxHours)
        guard limit >= 2 else { return nil }

        var points: [PressureHistoryPoint] = []
        points.reserveCapacity(limit)
        var minHpa = Double.infinity
        var maxHpa = -Double.infinity

        for i in 0..<limit {
            guard let median = comparison.consensus[i].surfacePressure, median.isFinite else { continue }
            var lo = median
            var hi = median
            var count = 0
            for id in comparison.modelIDs {
                guard let p = comparison.sample(id, at: i)?.surfacePressure,
                      p.isFinite, (800.0...1100.0).contains(p) else { continue }
                count += 1
                if p < lo { lo = p }
                if p > hi { hi = p }
            }
            if lo < minHpa { minHpa = lo }
            if hi > maxHpa { maxHpa = hi }

            let trailing3h: Double? = i >= 3
                ? comparison.consensus[i - 3].surfacePressure.flatMap { $0.isFinite ? median - $0 : nil }
                : nil
            let forward3h: Double? = (trailing3h == nil && i + 3 < limit)
                ? comparison.consensus[i + 3].surfacePressure.flatMap { $0.isFinite ? $0 - median : nil }
                : nil

            points.append(
                PressureHistoryPoint(
                    hourIndex: i,
                    time: comparison.grid.time(at: i),
                    medianHpa: median,
                    minHpa: lo,
                    maxHpa: hi,
                    modelCount: max(count, 1),
                    delta3hHpa: trailing3h ?? forward3h
                )
            )
        }

        guard points.count >= 2, minHpa.isFinite, maxHpa.isFinite else { return nil }

        var candidates: [PressureFrontMarker] = []
        for i in 0..<limit {
            guard let cur = comparison.consensus[i].surfacePressure, cur.isFinite else { continue }
            let drop3 = i >= 3 ? comparison.consensus[i - 3].surfacePressure.flatMap { $0.isFinite ? cur - $0 : nil } : nil
            let drop6 = i >= 6 ? comparison.consensus[i - 6].surfacePressure.flatMap { $0.isFinite ? cur - $0 : nil } : nil

            let isRapid3 = drop3.map { $0 <= pressureRapidDrop3hHpa + epsilon } ?? false
            let isRapid6 = drop6.map { $0 <= pressureRapidDrop6hHpa + epsilon } ?? false
            guard isRapid3 || isRapid6 else { continue }

            let use3h: Bool
            if isRapid3 && isRapid6, let d3 = drop3, let d6 = drop6 {
                use3h = (d3 / 3.0) <= (d6 / 6.0)
            } else {
                use3h = isRapid3
            }
            let chosenDrop = use3h ? (drop3 ?? 0) : (drop6 ?? 0)
            let windowH = use3h ? 3 : 6
            let isSevere = (drop3.map { $0 <= pressureSevereDrop3hHpa + epsilon } ?? false)
                || (drop6.map { $0 <= pressureSevereDrop6hHpa + epsilon } ?? false)
            let label = UnitFormatter().pressureFrontLabel(dropHpa: chosenDrop, windowHours: windowH, isSevere: isSevere)
            candidates.append(
                PressureFrontMarker(
                    hourIndex: i,
                    time: comparison.grid.time(at: i),
                    pressureHpa: cur,
                    dropHpa: chosenDrop,
                    windowHours: windowH,
                    isSevere: isSevere,
                    label: label
                )
            )
        }

        var markers: [PressureFrontMarker] = []
        for cand in candidates {
            if let last = markers.last, cand.hourIndex - last.hourIndex < pressureFrontMinSeparationHours {
                let candRate = cand.dropHpa / Double(cand.windowHours)
                let lastRate = last.dropHpa / Double(last.windowHours)
                if candRate < lastRate - epsilon {
                    markers[markers.count - 1] = cand
                }
            } else {
                markers.append(cand)
            }
        }

        let netChange = (points.last?.medianHpa ?? 0) - (points.first?.medianHpa ?? 0)
        return PressureHistory48h(
            points: points,
            minHpa: minHpa,
            maxHpa: maxHpa,
            netChangeHpa: netChange,
            frontMarkers: markers
        )
    }

    /// Signed difference between `modelID`'s value and consensus median at `hour` (`modelValue - consensusMedian`).
    static func modelDelta(in comparison: Comparison, modelID: String, metric: Metric, at hour: Int) -> Double? {
        guard comparison.consensus.indices.contains(hour),
              let sample = comparison.sample(modelID, at: hour),
              let modelValue = sanitizedMetricValue(sample, metric: metric),
              let medianValue = comparison.consensus[hour][metric]?.median,
              medianValue.isFinite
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

        let currentIndex = (0..<comparison.consensus.count).first { index in
            let start = comparison.grid.time(at: index)
            return now >= start && now < start.addingTimeInterval(secondsPerHour)
        }

        if let currentIndex,
           let currentRain = comparison.consensus[currentIndex].rainAgreement,
           currentRain.totalModels > 0,
           currentRain.rainyModels * 2 >= currentRain.totalModels {
            return nil
        }

        var modelStart: Date?
        var modelRainy = 0
        var modelTotal = 0
        var modelPeak: Double?

        if !comparison.consensus.isEmpty {
            let scanStart = currentIndex.map { $0 + 1 } ?? 0
            for index in scanStart..<comparison.consensus.count {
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
        let peak = [radarPeakMmH, modelPeak].compactMap { val -> Double? in
            guard let val, val.isFinite, val >= 0 else { return nil }
            return val
        }.max()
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
        guard let rateMmH, rateMmH.isFinite, rateMmH >= 1.0 else { return .light }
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
        let finite = values.filter(\.isFinite)
        if finite.isEmpty { return nil }
        let sorted = finite.sorted()
        let middle = sorted.count / 2
        return sorted.count % 2 == 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2
    }

    static func envelope(of values: [Double]) -> Envelope? {
        let finite = values.filter(\.isFinite)
        guard let median = median(finite), let min = finite.min(), let max = finite.max() else { return nil }
        return Envelope(median: median, min: min, max: max, count: finite.count)
    }

    static func isRain(_ amount: Double) -> Bool {
        amount.isFinite && amount >= rainThreshold - epsilon
    }

    /// - Parameter amounts: see `HourlySample.rainAmount`.
    static func rainAgreement(of amounts: [Double]) -> RainAgreement? {
        let valid = amounts.filter { $0.isFinite && $0 >= -epsilon }
        if valid.isEmpty { return nil }
        return RainAgreement(rainyModels: valid.filter(isRain).count, totalModels: valid.count)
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
        let valid = winds.filter { $0.direction.isFinite && $0.speed.isFinite && $0.speed >= 0 }
        if valid.isEmpty { return nil }
        // Direction still matters when all models forecast calm wind.
        let weighted = valid.contains { $0.speed > 0 } ? valid : valid.map { (direction: $0.direction, speed: 1.0) }
        let x = weighted.reduce(0) { $0 + cos($1.direction * .pi / 180) * $1.speed }
        let y = weighted.reduce(0) { $0 + sin($1.direction * .pi / 180) * $1.speed }
        let normSquared = x * x + y * y
        guard normSquared.isFinite, normSquared >= 1e-9 else { return nil }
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
        case .humidity: return 15.0
        }
    }

    /// - Returns: nil when models agree on the next 48 hours, or when there are fewer than two of them.
    static func biggestSplit(in comparison: Comparison, metric: Metric = .temperature) -> PeakDivergence? {
        var peak: (index: Int, spread: Double)?
        for index in nextHours(of: comparison) {
            guard let envelope = comparison.consensus[index][metric],
                  envelope.count >= 2,
                  envelope.spread.isFinite else { continue }
            // The first hour wins when several have the same spread.
            if let current = peak, envelope.spread <= current.spread { continue }
            peak = (index, envelope.spread)
        }
        guard let peak, peak.spread >= minDivergence(for: metric) - epsilon else { return nil }

        var highest: (id: String, value: Double)?
        var lowest: (id: String, value: Double)?
        var count = 0
        for id in comparison.modelIDs {
            guard let sample = comparison.sample(id, at: peak.index),
                  let value = sanitizedMetricValue(sample, metric: metric) else { continue }
            count += 1
            if value > (highest?.value ?? -.infinity) { highest = (id, value) }
            if value < (lowest?.value ?? .infinity) { lowest = (id, value) }
        }
        guard count >= 2, let highest, let lowest,
              highest.value - lowest.value >= minDivergence(for: metric) - epsilon else { return nil }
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
    static func bestOutdoorWindow(
        in comparison: Comparison,
        preset: OutdoorPreset = .general,
        customThresholds: CustomOutdoorThresholds = CustomOutdoorThresholds(),
        isDaylight: (Date) -> Bool
    ) -> OutdoorWindow? {
        let normalizedCustom = customThresholds.normalized()
        var best: Range<Int>?
        var bestScore = 0.0
        var windowStart: Int?
        var windowScore = 0.0
        let hours = nextHours(of: comparison)
        for index in hours.lowerBound...hours.upperBound {
            let weight: Double
            if index < hours.upperBound {
                weight = outdoorHourWeight(
                    comparison.consensus[index],
                    preset: preset,
                    customThresholds: normalizedCustom,
                    isDaylight: isDaylight(comparison.grid.time(at: index))
                )
            } else {
                weight = 0.0
            }
            if weight > 0 {
                if windowStart == nil {
                    windowStart = index
                    windowScore = weight
                } else {
                    windowScore += weight
                }
            } else if let start = windowStart {
                // First window wins on exact score ties.
                if index - start >= minOutdoorWindowHours && windowScore > bestScore + epsilon {
                    best = start..<index
                    bestScore = windowScore
                }
                windowStart = nil
                windowScore = 0.0
            }
        }

        guard let best, best.count >= minOutdoorWindowHours else { return nil }
        let confidentHours = best.filter { comparison.consensus[$0].confidence == .high }.count
        return OutdoorWindow(
            hours: best,
            start: comparison.grid.time(at: best.lowerBound),
            end: comparison.grid.time(at: best.upperBound),
            confidence: confidentHours * 2 > best.count ? .high : .medium,
            preset: preset
        )
    }

    /// Number of models forecasting rain at any time during the next `hours`. Models can agree that it will rain
    /// without agreeing on when.
    static func rainOutlook(in comparison: Comparison, hours: Int) -> RainAgreement? {
        let peaks: [Double] = comparison.modelIDs.compactMap { id in
            comparison.samples[id]?.prefix(hours).compactMap { $0?.rainAmount }.filter(\.isFinite).max()
        }
        return rainAgreement(of: peaks)
    }

    static func isSuitableForOutdoor(
        _ consensus: Consensus,
        preset: OutdoorPreset = .general,
        customThresholds: CustomOutdoorThresholds = CustomOutdoorThresholds(),
        isDaylight: Bool = true
    ) -> Bool {
        outdoorHourWeight(
            consensus,
            preset: preset,
            customThresholds: customThresholds.normalized(),
            isDaylight: isDaylight
        ) > 0
    }

    private struct OutdoorProfile {
        let maxWindMs: Double
        let maxGustsMs: Double
        var daylightMode: OutdoorDaylightMode = .daylight
        var minWindMs: Double? = nil
        var maxGustRatio: Double? = nil
        var maxCloudPct: Double? = nil
        var minTempC: Double? = nil
        var maxTempC: Double? = nil
        var idealMaxCloudPct: Double? = nil
        var idealMaxGustRatio: Double? = nil
        var idealMinTempC: Double? = nil
        var idealMaxTempC: Double? = nil

        func accepts(windMs: Double, gustsMs: Double?, cloudPct: Double?, tempC: Double?) -> Bool {
            if windMs > maxWindMs + ConsensusEngine.epsilon { return false }
            if let minWindMs, windMs < minWindMs - ConsensusEngine.epsilon { return false }
            if let gustsMs {
                if gustsMs > maxGustsMs + ConsensusEngine.epsilon { return false }
                if let maxGustRatio, gustsMs > windMs * maxGustRatio + ConsensusEngine.epsilon { return false }
            }
            if let maxCloudPct, maxCloudPct < 100.0 - ConsensusEngine.epsilon {
                guard let cloudPct, cloudPct <= maxCloudPct + ConsensusEngine.epsilon else { return false }
            }
            if let minTempC, let tempC, tempC < minTempC - ConsensusEngine.epsilon { return false }
            if let maxTempC, let tempC, tempC > maxTempC + ConsensusEngine.epsilon { return false }
            return true
        }

        func isIdeal(windMs: Double, gustsMs: Double?, cloudPct: Double?, tempC: Double?) -> Bool {
            if let idealMaxCloudPct {
                guard let cloudPct, cloudPct <= idealMaxCloudPct + ConsensusEngine.epsilon else { return false }
            }
            if let idealMaxGustRatio {
                guard let gustsMs, gustsMs <= windMs * idealMaxGustRatio + ConsensusEngine.epsilon else { return false }
            }
            if let idealMinTempC, let tempC, tempC < idealMinTempC - ConsensusEngine.epsilon { return false }
            if let idealMaxTempC, let tempC, tempC > idealMaxTempC + ConsensusEngine.epsilon { return false }
            return true
        }
    }

    private static func outdoorProfile(
        for preset: OutdoorPreset,
        custom: CustomOutdoorThresholds
    ) -> OutdoorProfile {
        switch preset {
        case .general:
            return OutdoorProfile(maxWindMs: maxOutdoorWindSpeed, maxGustsMs: maxOutdoorWindGusts)
        case .running:
            return OutdoorProfile(
                maxWindMs: 22.0 / 3.6,
                maxGustsMs: 38.0 / 3.6,
                minTempC: 4.0,
                maxTempC: 24.0,
                idealMinTempC: 8.0,
                idealMaxTempC: 18.0
            )
        case .cycling:
            return OutdoorProfile(maxWindMs: 18.0 / 3.6, maxGustsMs: 32.0 / 3.6)
        case .hiking:
            return OutdoorProfile(maxWindMs: 30.0 / 3.6, maxGustsMs: 50.0 / 3.6, idealMaxCloudPct: 60.0)
        case .stargazing:
            return OutdoorProfile(
                maxWindMs: 25.0 / 3.6,
                maxGustsMs: 40.0 / 3.6,
                daylightMode: .night,
                maxCloudPct: 25.0,
                idealMaxCloudPct: 15.0
            )
        case .waterWind:
            return OutdoorProfile(
                maxWindMs: 50.0 / 3.6,
                maxGustsMs: 70.0 / 3.6,
                minWindMs: 18.0 / 3.6,
                maxGustRatio: 2.0,
                idealMaxGustRatio: 1.5
            )
        case .custom:
            let windMs = custom.maxWindKmh / 3.6
            return OutdoorProfile(
                maxWindMs: windMs,
                maxGustsMs: windMs * 1.75,
                daylightMode: custom.daylightMode,
                maxCloudPct: custom.maxCloudPct,
                minTempC: custom.minTempC,
                maxTempC: custom.maxTempC,
                idealMaxCloudPct: custom.maxCloudPct < 100.0 ? min(custom.maxCloudPct, 50.0) : nil
            )
        }
    }

    private static func outdoorHourWeight(
        _ consensus: Consensus,
        preset: OutdoorPreset,
        customThresholds: CustomOutdoorThresholds,
        isDaylight: Bool
    ) -> Double {
        let profile = outdoorProfile(for: preset, custom: customThresholds)
        switch profile.daylightMode {
        case .daylight: if !isDaylight { return 0.0 }
        case .night: if isDaylight { return 0.0 }
        case .any: break
        }
        guard
            let confidence = consensus.confidence,
            let rain = consensus.rainAgreement,
            let precipitation = consensus[.rain],
            let wind = consensus[.wind],
            confidence >= .medium,
            rain.ratio <= maxOutdoorRainyModelsRatio + epsilon,
            precipitation.median < rainThreshold - epsilon
        else { return 0.0 }

        if let prob = consensus.precipitationProbability, prob.isFinite,
           prob >= maxOutdoorPrecipProbabilityPct - epsilon {
            return 0.0
        }

        let gusts = consensus.windGusts?.median
        let clouds = consensus[.clouds]?.median
        let tempC = consensus[.temperature]?.median
        guard profile.accepts(windMs: wind.median, gustsMs: gusts, cloudPct: clouds, tempC: tempC) else {
            return 0.0
        }
        let precipProbIdeal = consensus.precipitationProbability.map {
            !$0.isFinite || $0 < idealMaxOutdoorPrecipProbabilityPct - epsilon
        } ?? true
        return (precipProbIdeal && profile.isIdeal(windMs: wind.median, gustsMs: gusts, cloudPct: clouds, tempC: tempC))
            ? 1.0
            : 0.5
    }

    private static func nextHours(of comparison: Comparison) -> Range<Int> {
        0..<min(comparison.grid.size, lookAheadHours)
    }
}
