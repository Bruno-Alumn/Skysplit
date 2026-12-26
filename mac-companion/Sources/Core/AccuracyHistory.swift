// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// What a model predicted for a given hour, a few hours before. Kept until we know what the weather was.
struct ForecastSnapshot: Codable, Hashable, Sendable {
    var modelID: String
    /// How many hours in advance the forecast was made.
    var leadHours: Int
    /// Start of the UTC hour.
    var targetTime: Date
    var temperature: Double?
    var windSpeed: Double?
    /// See `HourlySample.rainAmount`.
    var precipitation: Double?
    /// `precipitation` is a total from that time, during `rainHours`.
    var rainStart: Date
    var rainHours: Int

    init(
        modelID: String,
        leadHours: Int,
        targetTime: Date,
        temperature: Double? = nil,
        windSpeed: Double? = nil,
        precipitation: Double? = nil,
        rainStart: Date? = nil,
        rainHours: Int = 1
    ) {
        self.modelID = modelID
        self.leadHours = leadHours
        self.targetTime = targetTime
        self.temperature = temperature
        self.windSpeed = windSpeed
        self.precipitation = precipitation
        self.rainStart = rainStart ?? targetTime
        self.rainHours = rainHours
    }

    /// From which time it can be verified.
    var maturityTime: Date {
        max(
            targetTime.addingTimeInterval(secondsPerHour),
            rainStart.addingTimeInterval(Double(rainHours) * secondsPerHour)
        )
    }

    func isSameTarget(_ other: ForecastSnapshot) -> Bool {
        modelID == other.modelID && leadHours == other.leadHours && targetTime == other.targetTime
    }

    // Short keys and whole seconds: there are a few hundred of them in the file.
    private enum CodingKeys: String, CodingKey {
        case modelID = "m"
        case leadHours = "l"
        case targetTime = "t"
        case temperature = "c"
        case windSpeed = "w"
        case precipitation = "p"
        case rainStart = "s"
        case rainHours = "h"
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        modelID = try container.decode(String.self, forKey: .modelID)
        leadHours = try container.decode(Int.self, forKey: .leadHours)
        let rawTarget = try container.decode(Double.self, forKey: .targetTime)
        guard rawTarget.isFinite else {
            throw DecodingError.dataCorruptedError(forKey: .targetTime, in: container, debugDescription: "Non-finite targetTime")
        }
        targetTime = Date(timeIntervalSince1970: rawTarget)
        temperature = try container.decodeIfPresent(Double.self, forKey: .temperature)
        windSpeed = try container.decodeIfPresent(Double.self, forKey: .windSpeed)
        precipitation = try container.decodeIfPresent(Double.self, forKey: .precipitation)
        let rawRainStart = try container.decodeIfPresent(Double.self, forKey: .rainStart)
        if let rawRainStart, rawRainStart.isFinite {
            rainStart = Date(timeIntervalSince1970: rawRainStart)
        } else {
            rainStart = targetTime
        }
        rainHours = try container.decodeIfPresent(Int.self, forKey: .rainHours) ?? 1
    }

    func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(modelID, forKey: .modelID)
        try container.encode(leadHours, forKey: .leadHours)
        try container.encode(Int(targetTime.timeIntervalSince1970), forKey: .targetTime)
        try container.encodeIfPresent(temperature, forKey: .temperature)
        try container.encodeIfPresent(windSpeed, forKey: .windSpeed)
        try container.encodeIfPresent(precipitation, forKey: .precipitation)
        if rainStart != targetTime {
            try container.encode(Int(rainStart.timeIntervalSince1970), forKey: .rainStart)
        }
        if rainHours != 1 {
            try container.encode(rainHours, forKey: .rainHours)
        }
    }
}

/// What the weather was during a given hour.
struct HourlyObservation: Equatable, Sendable {
    /// Start of the UTC hour.
    var time: Date
    var temperature: Double?
    var windSpeed: Double?
    /// From `time` to the next hour. Nil as long as the hour is not over.
    var precipitation: Double?
}

/// What models can be ranked by.
enum AccuracyMetric: String, CaseIterable, Sendable {
    /// All criteria below, see `AccuracyEngine.score`.
    case overall
    case temperature
    case rain
    case wind

    /// What is measured. `overall` is made from them.
    static let criteria: [AccuracyMetric] = [.temperature, .rain, .wind]
}

/// Errors of a model for all snapshots of a UTC day made the same number of hours in advance. Only sums are kept, so
/// that 30 days of 6 models stay small.
struct AccuracyBucket: Codable, Equatable, Sendable {
    var modelID: String
    /// Number of days since 1970.
    var day: Int
    /// See `ForecastSnapshot.leadHours`.
    var leadHours: Int
    var sampleCount = 0
    var temperatureCount = 0
    var temperatureErrorSum = 0.0
    var windCount = 0
    var windErrorSum = 0.0
    var rainCount = 0
    var rainHits = 0
    /// Number of samples for which there was at least another model to compare to.
    var relativeCount = 0
    /// Sum of differences between the score of this model, and the average score of all models for the same forecast.
    var relativeScoreSum = 0.0
    /// Sum of forecast − observation, which is positive when the model is too warm.
    var temperatureBiasSum = 0.0
    /// Positive when the model sees more wind than there is.
    var windBiasSum = 0.0
    /// Number of times rain was forecast and didn't come. Other errors are rain that was not forecast.
    var rainFalseAlarms = 0
    /// Same as `relativeCount` and `relativeScoreSum`, for each criterion.
    var temperatureRelativeCount = 0
    var temperatureRelativeSum = 0.0
    var rainRelativeCount = 0
    var rainRelativeSum = 0.0
    var windRelativeCount = 0
    var windRelativeSum = 0.0

    private enum CodingKeys: String, CodingKey {
        case modelID = "m"
        case day = "d"
        case leadHours = "l"
        case sampleCount = "n"
        case temperatureCount = "cn"
        case temperatureErrorSum = "ce"
        case windCount = "wn"
        case windErrorSum = "we"
        case rainCount = "rn"
        case rainHits = "rh"
        case relativeCount = "vn"
        case relativeScoreSum = "vs"
        case temperatureBiasSum = "cb"
        case windBiasSum = "wb"
        case rainFalseAlarms = "rf"
        case temperatureRelativeCount = "cv"
        case temperatureRelativeSum = "cs"
        case rainRelativeCount = "rv"
        case rainRelativeSum = "rs"
        case windRelativeCount = "wv"
        case windRelativeSum = "ws"
    }

    /// `modelID`, `day` and `leadHours` are the ones of the first bucket.
    static func + (lhs: AccuracyBucket, rhs: AccuracyBucket) -> AccuracyBucket {
        var sum = lhs
        sum.sampleCount += rhs.sampleCount
        sum.temperatureCount += rhs.temperatureCount
        sum.temperatureErrorSum += rhs.temperatureErrorSum
        sum.windCount += rhs.windCount
        sum.windErrorSum += rhs.windErrorSum
        sum.rainCount += rhs.rainCount
        sum.rainHits += rhs.rainHits
        sum.relativeCount += rhs.relativeCount
        sum.relativeScoreSum += rhs.relativeScoreSum
        sum.temperatureBiasSum += rhs.temperatureBiasSum
        sum.windBiasSum += rhs.windBiasSum
        sum.rainFalseAlarms += rhs.rainFalseAlarms
        sum.temperatureRelativeCount += rhs.temperatureRelativeCount
        sum.temperatureRelativeSum += rhs.temperatureRelativeSum
        sum.rainRelativeCount += rhs.rainRelativeCount
        sum.rainRelativeSum += rhs.rainRelativeSum
        sum.windRelativeCount += rhs.windRelativeCount
        sum.windRelativeSum += rhs.windRelativeSum
        return sum
    }
}

/// Everything we know about the accuracy of models at a given place.
struct AccuracyHistory: Codable, Equatable, Sendable {
    /// Forecasts waiting for their hour to be over.
    var pending: [ForecastSnapshot] = []
    var buckets: [AccuracyBucket] = []

    init(pending: [ForecastSnapshot] = [], buckets: [AccuracyBucket] = []) {
        self.pending = pending
        self.buckets = buckets
    }

    private enum CodingKeys: String, CodingKey {
        case pending
        case buckets
    }

    /// Tolerant element-wise salvage decoder: a single corrupt snapshot/bucket or a corrupt section
    /// never wipes the remaining valid 30-day accuracy history.
    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        pending = (try? container.decodeIfPresent(LossyArray<ForecastSnapshot>.self, forKey: .pending))?.elements ?? []
        buckets = (try? container.decodeIfPresent(LossyArray<AccuracyBucket>.self, forKey: .buckets))?.elements ?? []
    }
}

/// Way a model is wrong most of the time.
struct AccuracyTendency: Equatable, Sendable {
    /// One of `AccuracyMetric.criteria`.
    let metric: AccuracyMetric
    /// Whether the model forecasts more than what happens: too warm, too windy, or rain that doesn't come.
    let isOver: Bool
    /// Average of forecast − observation, in °C or in m/s. For rain, it's the share of errors that were rain forecast
    /// for nothing, in %: 100 if the model never missed rain, 0 if it never forecast it for nothing.
    let value: Double
}

/// Accuracy of a model for forecasts made a given number of hours in advance.
struct LeadAccuracy: Equatable, Sendable {
    let leadHours: Int
    let sampleCount: Int
    let temperatureCount: Int
    /// Same units as `ModelAccuracy`.
    let temperatureError: Double?
    let windCount: Int
    let windError: Double?
    let rainCount: Int
    let rainHitRate: Double?
    /// Same as `ModelAccuracy.score`, compared to other models for the same lead.
    let score: Double?
}

/// Rolling accuracy of a model.
struct ModelAccuracy: Equatable, Sendable {
    let modelID: String
    let sampleCount: Int
    /// Mean absolute error in °C.
    let temperatureError: Double?
    /// Mean absolute error in m/s.
    let windError: Double?
    /// How often the model was right about whether it would rain, in %.
    let rainHitRate: Double?
    /// From 0 to 100. Doesn't depend on whether the weather was easy to predict when this model was verified.
    let score: Double
    /// Starts at 1. Nil if there are not enough samples yet.
    var rank: Int?
    /// Number of forecasts that were verified for each criterion.
    let temperatureCount: Int
    let windCount: Int
    let rainCount: Int
    /// From 0 to 100 for each of `AccuracyMetric.criteria` that was verified, adjusted in the same way as `score`.
    let criterionScores: [AccuracyMetric: Double]
    /// Average of forecast − observation in °C, which is positive when the model is too warm. It's about 0 when the
    /// model is as often too warm as too cold, whatever `temperatureError` is.
    let temperatureBias: Double?
    /// Average of forecast − observation in m/s.
    let windBias: Double?
    /// Only what is systematic enough to be worth telling, with at most one for each criterion.
    let tendencies: [AccuracyTendency]
    /// From the shortest lead to the longest one, for those that were verified.
    let leads: [LeadAccuracy]

    func count(of metric: AccuracyMetric) -> Int {
        switch metric {
        case .overall: return sampleCount
        case .temperature: return temperatureCount
        case .rain: return rainCount
        case .wind: return windCount
        }
    }

    /// What the model is ranked by, from 0 to 100.
    func score(of metric: AccuracyMetric) -> Double? {
        metric == .overall ? score : criterionScores[metric]
    }

    /// What it means for the user: score, average error or hit rate.
    func value(of metric: AccuracyMetric) -> Double? {
        switch metric {
        case .overall: return score
        case .temperature: return temperatureError
        case .rain: return rainHitRate
        case .wind: return windError
        }
    }

    /// For `overall`, everything the model tends to get wrong.
    func tendencies(of metric: AccuracyMetric) -> [AccuracyTendency] {
        metric == .overall ? tendencies : tendencies.filter { $0.metric == metric }
    }
}

/// Place of a model for a given `AccuracyMetric`.
struct ModelRanking: Equatable, Sendable {
    let accuracy: ModelAccuracy
    /// From 0 to 100. Nil if the model was never verified for this metric.
    let score: Double?
    let sampleCount: Int
    /// Starts at 1. Nil if there are not enough samples yet.
    var rank: Int?
    /// `score` compared to the one of the best model, from 0 to 1. Nil if there is no `rank`.
    var relativeScore: Double?

    var modelID: String { accuracy.modelID }
}

/// Model that is ahead of others by more than what luck explains.
struct AccuracyLeader: Equatable, Sendable {
    let modelID: String
    let runnerUpID: String
    /// How many points out of 100 it is ahead of `runnerUpID`.
    let margin: Double
}

/// Daily score point for one model in the accuracy history trend sparkline.
struct AccuracyTrendPoint: Equatable, Sendable {
    /// UTC day number since 1970.
    let day: Int
    /// Score from 0 to 100.
    let score: Double
}

/// Chronological daily accuracy trajectory for one weather model.
struct ModelAccuracyTrend: Equatable, Sendable {
    let modelID: String
    let points: [AccuracyTrendPoint]
    let latestScore: Double
    /// Recent vs earlier score delta in points, or nil when fewer than 2 days exist.
    let deltaPoints: Double?
}

/// Multi-model daily accuracy history trend for a city and metric.
struct AccuracyTrend: Equatable, Sendable {
    var days: [Int] = []
    var series: [ModelAccuracyTrend] = []
}

struct AccuracyReport: Equatable, Sendable {
    /// Ranked models first, from the best to the worst.
    var models: [ModelAccuracy] = []
    /// Number of forecasts that will be verified later.
    var pendingCount = 0
    /// When the next forecast can be verified, which may already be in the past.
    var nextCheckTime: Date?
    /// When there will be enough verified forecasts to rank a first model, if those that are waiting are enough for
    /// that. Nil once a model is ranked.
    var rankingTime: Date?
    /// Per-metric chronological daily accuracy trend trajectories for sparkline rendering.
    var trends: [AccuracyMetric: AccuracyTrend] = [:]

    func trend(of metric: AccuracyMetric) -> AccuracyTrend {
        trends[metric] ?? AccuracyTrend()
    }

    /// All models from the best to the worst for this metric, then those that can't be ranked yet.
    func ranking(of metric: AccuracyMetric) -> [ModelRanking] {
        var ranking: [ModelRanking]
        if metric == .overall {
            ranking = models.map {
                ModelRanking(accuracy: $0, score: $0.score, sampleCount: $0.sampleCount, rank: $0.rank)
            }
        } else {
            func isRankable(_ model: ModelRanking) -> Bool {
                model.score != nil && model.sampleCount >= AccuracyEngine.minSamples
            }
            ranking = models
                .map { ModelRanking(accuracy: $0, score: $0.score(of: metric), sampleCount: $0.count(of: metric)) }
                .sorted { first, second in
                    if isRankable(first) != isRankable(second) { return isRankable(first) }
                    let firstQ = first.score.map(AccuracyEngine.quantizedScore) ?? Int64.min
                    let secondQ = second.score.map(AccuracyEngine.quantizedScore) ?? Int64.min
                    if firstQ != secondQ { return firstQ > secondQ }
                    if first.sampleCount != second.sampleCount { return first.sampleCount > second.sampleCount }
                    return first.modelID < second.modelID
                }
            for index in ranking.indices where isRankable(ranking[index]) {
                ranking[index].rank = index + 1
            }
        }
        guard let bestScore = ranking.first(where: { $0.rank != nil })?.score else { return ranking }
        for index in ranking.indices {
            guard ranking[index].rank != nil, let score = ranking[index].score else { continue }
            // All of them are equally bad if the best one has no point at all.
            ranking[index].relativeScore = bestScore > 0 ? min(max(score / bestScore, 0), 1) : 1
        }
        return ranking
    }

    /// Number of verified forecasts of the model that has the most of them.
    func checkCount(of metric: AccuracyMetric = .overall) -> Int {
        models.map { $0.count(of: metric) }.max() ?? 0
    }

    func isLearning(_ metric: AccuracyMetric = .overall) -> Bool {
        !ranking(of: metric).contains { $0.rank != nil }
    }

    /// Being the best means nothing without anyone to compare to.
    func bestModelID(of metric: AccuracyMetric = .overall) -> String? {
        let ranking = ranking(of: metric)
        guard ranking.filter({ $0.rank != nil }).count >= 2 else { return nil }
        return ranking.first { $0.rank == 1 }?.modelID
    }

    /// - Returns: nil as long as the best model could be another one with a few more forecasts.
    func leader(of metric: AccuracyMetric = .overall) -> AccuracyLeader? {
        let ranked = ranking(of: metric).filter { $0.rank != nil }
        guard ranked.count >= 2, let best = ranked[0].score, let next = ranked[1].score else { return nil }
        let margin = best - next
        guard
            ranked[0].sampleCount >= AccuracyEngine.clearLeadSamples,
            margin >= AccuracyEngine.clearLeadMargin - AccuracyEngine.scorePrecision
        else { return nil }
        return AccuracyLeader(modelID: ranked[0].modelID, runnerUpID: ranked[1].modelID, margin: margin)
    }
}
