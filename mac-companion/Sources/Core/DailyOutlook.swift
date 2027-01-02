// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Hourly sample backing the inline multi-model envelope sparkline inside Days Ahead.
struct DailySparklinePoint: Equatable, Sendable {
    let time: Date
    let tempMedian: Double?
    let tempMin: Double?
    let tempMax: Double?
    let precipMedianMm: Double
    let precipMaxMm: Double
    let snowFraction: Double
    let confidence: Confidence?
}

/// Per-model daily temperature & precipitation summary shown inside an expanded Days Ahead row.
struct DailyModelSummary: Equatable, Sendable {
    let modelID: String
    let lowTempC: Double?
    let highTempC: Double?
    let totalPrecipMm: Double?
    let isRainy: Bool
}

/// What models agree on for one local day. The first day is what is left of today, and the last one may be cut by the
/// end of the grid.
struct DailyOutlook: Equatable, Sendable {
    /// A model missing more hours than that could have missed the warmest or the coldest one, or the rain.
    static let minCoverage = 0.75
    /// Full 7-day outlook (today + 6 days), matching Skysplit for Android.
    static let daysAfterToday = 6

    /// Hours of the grid.
    let hours: Range<Int>
    let start: Date
    /// First hour that is not part of the day.
    let end: Date
    /// Highs of the models. Nil when no model has enough temperatures, and so is `low`.
    let high: Envelope?
    let low: Envelope?
    /// Models seeing rain at any time of the day. Nil when no model has enough of it.
    let rain: RainAgreement?
    /// Median of the totals of the models, in mm.
    let precipitation: Double?
    /// Full multi-model daily precipitation accumulation envelope (min, median, max, count), in mm.
    let precipitationEnvelope: Envelope?
    /// Median liquid rain component, in mm.
    let rainMm: Double
    /// Median snow/frozen water-equivalent component, in mm.
    let snowWaterEqMm: Double
    /// Nil when there are fewer than two models to compare.
    let confidence: Confidence?
    /// Hourly multi-model temperature envelope & precipitation sparkline for this day.
    let sparkline: [DailySparklinePoint]
    /// Per-model low/high & daily precipitation breakdown for this day.
    let modelSummaries: [DailyModelSummary]

    /// Approximate snow depth in cm assuming a standard 10:1 snow-to-liquid ratio.
    var estimatedSnowCm: Double { snowWaterEqMm }
    var hasRain: Bool { rainMm >= 0.05 }
    var hasSnow: Bool { snowWaterEqMm >= 0.05 }
    var rainShare: Double {
        let total = rainMm + snowWaterEqMm
        return total > 1e-6 ? min(max(rainMm / total, 0), 1) : 0
    }
    var snowShare: Double {
        let total = rainMm + snowWaterEqMm
        return total > 1e-6 ? min(max(snowWaterEqMm / total, 0), 1) : 0
    }
    var hasAccumulation: Bool {
        let med = precipitationEnvelope?.median ?? precipitation ?? 0
        let maxVal = precipitationEnvelope?.max ?? med
        return med >= 0.05 || maxVal >= 0.2
    }

    /// One entry per day of the grid (capped to 7 local days), without the days no model covers well enough.
    /// When `now` is provided, skips any leading pre-today stub block created when UTC hour flooring falls
    /// before local midnight in half-hour/45-min time zones (e.g. `Asia/Kolkata`, `Pacific/Chatham`).
    static func days(in comparison: Comparison, timeZone: TimeZone, now: Date? = nil) -> [DailyOutlook] {
        // Blocks never span two days, so that blocks of 24 hours are days, even when the clock changes.
        var blocks = comparison.grid.blocks(stepHours: 24, timeZone: timeZone)
        if let now, let first = blocks.first {
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = timeZone
            let todayStart = calendar.startOfDay(for: now)
            if comparison.grid.time(at: first.lowerBound) < todayStart {
                blocks.removeFirst()
            }
        }
        let maxDays = daysAfterToday + 1
        var result: [DailyOutlook] = []
        result.reserveCapacity(min(blocks.count, maxDays))
        for hours in blocks {
            if result.count >= maxDays { break }
            if let outlook = day(hours, in: comparison) {
                result.append(outlook)
            }
        }
        return result
    }

    /// Hours of the extended grid to show in the chart and hourly table when inspecting this day.
    /// A late-evening "Today" with fewer than 6 hours left expands to the next 24 hours so the chart stays readable;
    /// full days include the next midnight hour when available so the curve reaches the end of the day cleanly.
    static func chartRange(for day: DailyOutlook, in gridSize: Int) -> Range<Int> {
        guard gridSize > 0 else { return 0..<0 }
        let lower = min(max(day.hours.lowerBound, 0), gridSize)
        if lower == 0, day.hours.count < 6 {
            return 0..<min(24, gridSize)
        }
        let upper = min(max(day.hours.upperBound + 1, lower), gridSize)
        return lower..<upper
    }

    /// The day whose high and low belong next to the current temperature. From 17:00 the warmest hours are over, and
    /// what is left of today is no longer its high: tomorrow's are shown instead.
    static func headline(of days: [DailyOutlook]) -> (day: DailyOutlook, isTomorrow: Bool)? {
        guard let today = days.first else { return nil }
        // Tomorrow is missing when no model covers it.
        if today.hours.count < 8, days.count > 1, days[1].hours.lowerBound == today.hours.upperBound {
            return (days[1], true)
        }
        return (today, false)
    }

    /// "H 26°  L 16°", or "Tomorrow H 26°  L 16°", and how to say it.
    static func headlineText(of days: [DailyOutlook], formatter: UnitFormatter) -> (text: String, spoken: String)? {
        guard let (day, isTomorrow) = headline(of: days),
              let high = day.high?.median, let low = day.low?.median, high.isFinite, low.isFinite
        else { return nil }
        let (hi, lo) = (formatter.temperature(high), formatter.temperature(low))
        return (
            "\(isTomorrow ? "Tomorrow " : "")H\u{00A0}\(hi)  L\u{00A0}\(lo)",
            "\(isTomorrow ? "tomorrow" : "today") high \(hi), low \(lo)"
        )
    }

    private static func day(_ hours: Range<Int>, in comparison: Comparison) -> DailyOutlook? {
        let useWeights = comparison.isAccuracyWeighted
        var highs: [(value: Double, weight: Double, isRanked: Bool)] = []
        var lows: [(value: Double, weight: Double, isRanked: Bool)] = []
        var rainPeaks: [Double] = []
        var totals: [(value: Double, weight: Double, isRanked: Bool)] = []
        var wetSnowRatios: [(value: Double, weight: Double, isRanked: Bool)] = []
        var modelSummaries: [DailyModelSummary] = []

        for id in comparison.modelIDs {
            let explicitWeight = comparison.modelWeights[id]
            let isRanked = useWeights && explicitWeight != nil
            let weight = useWeights ? (explicitWeight ?? AccuracyEngine.unrankedModelWeight) : 1.0
            let hourSamples: [(hour: Int, sample: HourlySample)] = hours.compactMap { hour in
                comparison.sample(id, at: hour).map { (hour, $0) }
            }
            let temperatures = hourSamples.compactMap { item -> Double? in
                guard let t = item.sample.temperature, t.isFinite else { return nil }
                return t
            }
            let hasTemp = covers(temperatures.count, of: hours)
            let modelHigh = temperatures.max()
            let modelLow = temperatures.min()
            if hasTemp, let high = modelHigh, let low = modelLow {
                highs.append((high, weight, isRanked))
                lows.append((low, weight, isRanked))
            }

            let amounts = hourSamples.compactMap { item -> Double? in
                guard let amt = item.sample.rainAmount, amt.isFinite else { return nil }
                return amt
            }
            let hasRain = covers(amounts.count, of: hours)
            var precipSum = 0.0
            var snowSum = 0.0
            for item in hourSamples {
                guard let precip = ConsensusEngine.sanitizedMetricValue(item.sample, metric: .rain), precip > 0 else { continue }
                precipSum += precip
                let temp = item.sample.temperature ?? comparison.consensus[item.hour][.temperature]?.median
                snowSum += precip * RainTimeline.snowFraction(weatherCode: item.sample.weatherCode, temperatureC: temp)
            }
            let rainPeak = amounts.max()
            if hasRain, let peak = rainPeak {
                rainPeaks.append(peak)
                totals.append((precipSum, weight, isRanked))
                if precipSum > 1e-6 {
                    wetSnowRatios.append((min(max(snowSum / precipSum, 0), 1), weight, isRanked))
                }
            }

            if hasTemp || hasRain {
                modelSummaries.append(
                    DailyModelSummary(
                        modelID: id,
                        lowTempC: hasTemp ? modelLow : nil,
                        highTempC: hasTemp ? modelHigh : nil,
                        totalPrecipMm: hasRain ? precipSum : nil,
                        isRainy: hasRain && (rainPeak.map(ConsensusEngine.isRain) == true)
                    )
                )
            }
        }
        if highs.isEmpty && rainPeaks.isEmpty { return nil }

        func dayEnvelope(_ items: [(value: Double, weight: Double, isRanked: Bool)]) -> Envelope? {
            guard !items.isEmpty else { return nil }
            if useWeights && items.filter(\.isRanked).count >= 2 {
                return ConsensusEngine.weightedEnvelope(of: items.map { ($0.value, $0.weight) })
            }
            return ConsensusEngine.envelope(of: items.map(\.value))
        }

        let high = dayEnvelope(highs)
        let low = dayEnvelope(lows)
        let rain = ConsensusEngine.rainAgreement(of: rainPeaks)
        let precipEnv = dayEnvelope(totals)
        let precip = precipEnv?.median
        // Outlier-proof phase split: median (or accuracy-weighted when >= 2 ranked wet models contribute)
        // of per-wet-model snow ratios instead of an unweighted precipitation-volume sum.
        let snowRatio: Double = {
            guard !wetSnowRatios.isEmpty else { return 0.0 }
            let raw: Double?
            if useWeights && wetSnowRatios.filter(\.isRanked).count >= 2 {
                raw = ConsensusEngine.weightedMean(
                    of: wetSnowRatios.map { ($0.value, $0.weight) },
                    minOutlierDelta: ConsensusEngine.snowRatioMinOutlierDelta
                )
            } else {
                raw = ConsensusEngine.median(wetSnowRatios.map(\.value))
            }
            return min(max(raw ?? 0.0, 0), 1)
        }()
        let rainMm = (precip ?? 0.0) * (1.0 - snowRatio)
        let snowWaterEqMm = (precip ?? 0.0) * snowRatio

        let sparkline: [DailySparklinePoint] = hours.map { hour in
            let cons = comparison.consensus[hour]
            let tempEnv = cons[.temperature]
            let rainEnv = cons[.rain]
            var hourWetRatios: [Double] = []
            for id in comparison.modelIDs {
                guard let sample = comparison.sample(id, at: hour),
                      let p = sample.precipitation,
                      p.isFinite,
                      p > 0
                else { continue }
                let t = sample.temperature ?? tempEnv?.median
                hourWetRatios.append(RainTimeline.snowFraction(weatherCode: sample.weatherCode, temperatureC: t))
            }
            let hourSnowFrac = ConsensusEngine.median(hourWetRatios).map { min(max($0, 0), 1) }
                ?? RainTimeline.snowFraction(weatherCode: nil, temperatureC: tempEnv?.median)
            return DailySparklinePoint(
                time: comparison.grid.time(at: hour),
                tempMedian: tempEnv?.median,
                tempMin: tempEnv?.min,
                tempMax: tempEnv?.max,
                precipMedianMm: rainEnv?.median ?? 0,
                precipMaxMm: rainEnv?.max ?? 0,
                snowFraction: hourSnowFrac,
                confidence: cons.confidence
            )
        }

        return DailyOutlook(
            hours: hours,
            start: comparison.grid.time(at: hours.lowerBound),
            end: comparison.grid.time(at: hours.upperBound),
            high: high,
            low: low,
            rain: rain,
            precipitation: precip,
            precipitationEnvelope: precipEnv,
            rainMm: rainMm,
            snowWaterEqMm: snowWaterEqMm,
            confidence: [high, low].compactMap { ConsensusEngine.confidence(temperature: $0, rain: rain) }.min(),
            sparkline: sparkline,
            modelSummaries: modelSummaries
        )
    }

    private static func covers(_ count: Int, of hours: Range<Int>) -> Bool {
        count > 0 && Double(count) >= Double(hours.count) * minCoverage - 1e-6
    }
}
