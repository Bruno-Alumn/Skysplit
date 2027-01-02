// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// One model's current-hour value shown in the `MODELS COMPARED` grid of a forecast share card.
struct ShareCardModelRow: Equatable, Sendable {
    let model: WeatherModel
    let valueText: String
}

/// One model's converted hourly series plotted inside a forecast share card chart.
struct ShareCardSeries: Equatable, Sendable {
    let model: WeatherModel
    let values: [Double?]
}

/// Compact X-axis time label placed along `[0, 1]`.
struct ShareCardAxisTick: Equatable, Sendable {
    let fraction: Double
    let label: String
}

/// Pure, platform-agnostic data snapshot driving macOS minimalist PNG forecast card rendering.
struct ShareCardSnapshot: Equatable, Sendable {
    let cityName: String
    let subtitle: String
    let heroTempText: String
    let agreementLabel: String?
    let confidence: Confidence?
    let spreadDetailText: String?
    let isAccuracyWeighted: Bool
    let metric: Metric
    let temperatureUnit: TemperatureUnit
    let precipitationUnit: PrecipitationUnit
    let scale: ChartScale
    let hourCount: Int
    let envelopeMin: [Double?]
    let envelopeMedian: [Double?]
    let envelopeMax: [Double?]
    /// Number of contributing models per hour (spread band requires >= 2).
    let envelopeCount: [Int]
    let gustsMedian: [Double?]
    let modelSeries: [ShareCardSeries]
    let axisTicks: [ShareCardAxisTick]
    let modelRows: [ShareCardModelRow]
    let footerText: String
    let suggestedFileName: String

    /// Freezing threshold in the snapshot's displayed temperature unit (`32°F` or `0°C`).
    var freezingReferenceValue: Double {
        temperatureUnit == .fahrenheit ? 32.0 : 0.0
    }

    /// True when plotting Temperature across the freezing point in the displayed unit.
    var showsFreezingReferenceLine: Bool {
        metric == .temperature
            && scale.lower < freezingReferenceValue - 0.1
            && scale.upper > freezingReferenceValue + 0.1
    }

    /// - Parameter dayRain: rain of the selected day. The hours of the chart also include the midnight that ends it.
    static func build(
        city: City,
        comparison: Comparison,
        summary: ConsensusSummary?,
        metric: Metric,
        formatter: UnitFormatter,
        timeLabels: TimeLabels,
        selectedDayTitle: String? = nil,
        dayRain: RainAgreement? = nil,
        biggestSplit: PeakDivergence? = nil,
        updatedAt: Date? = nil
    ) -> ShareCardSnapshot {
        let models = comparison.modelIDs.compactMap(WeatherModel.named)
        let hourCount = comparison.grid.size

        var allValues: [Double] = []
        var envMin: [Double?] = []
        var envMed: [Double?] = []
        var envMax: [Double?] = []
        var envCount: [Int] = []
        var gustsMed: [Double?] = []
        envMin.reserveCapacity(hourCount)
        envMed.reserveCapacity(hourCount)
        envMax.reserveCapacity(hourCount)
        envCount.reserveCapacity(hourCount)
        gustsMed.reserveCapacity(hourCount)

        for i in 0..<hourCount {
            let c = comparison.consensus[i]
            if let env = c[metric], env.min.isFinite, env.median.isFinite, env.max.isFinite {
                let lo = formatter.convert(env.min, metric: metric)
                let md = formatter.convert(env.median, metric: metric)
                let hi = formatter.convert(env.max, metric: metric)
                if lo.isFinite && md.isFinite && hi.isFinite {
                    envMin.append(lo)
                    envMed.append(md)
                    envMax.append(hi)
                    envCount.append(env.count)
                    allValues.append(lo)
                    allValues.append(hi)
                } else {
                    envMin.append(nil)
                    envMed.append(nil)
                    envMax.append(nil)
                    envCount.append(0)
                }
            } else {
                envMin.append(nil)
                envMed.append(nil)
                envMax.append(nil)
                envCount.append(0)
            }

            if metric == .wind, let g = c.windGusts, g.median.isFinite {
                let convertedGust = formatter.convert(g.median, metric: .wind)
                if convertedGust.isFinite {
                    gustsMed.append(convertedGust)
                    allValues.append(convertedGust)
                } else {
                    gustsMed.append(nil)
                }
            } else {
                gustsMed.append(nil)
            }
        }

        let series: [ShareCardSeries] = models.map { model in
            let samples = comparison.samples[model.id] ?? []
            let values: [Double?] = (0..<hourCount).map { i in
                guard i < samples.count,
                      let sample = samples[i],
                      let raw = ConsensusEngine.sanitizedMetricValue(sample, metric: metric)
                else { return nil }
                let converted = formatter.convert(raw, metric: metric)
                return converted.isFinite ? converted : nil
            }
            return ShareCardSeries(model: model, values: values)
        }

        let rainMinSpan: Double? = (metric == .rain && formatter.precipitation == .inches) ? 0.1 : nil
        let scale = ChartScale(values: allValues, metric: metric, minSpan: rainMinSpan)

        // The big number of a day ahead is about noon, or about its first hour when the forecast ends before noon.
        let isFutureFocusedDay = summary == nil && selectedDayTitle != nil && selectedDayTitle != "Today"
        // Noon is not always the 13th hour: the clock may change that day.
        let noonIndex = (0..<hourCount).first { timeLabels.hourOfDay(comparison.grid.time(at: $0)) == 12 }
        let anchorIndex = isFutureFocusedDay ? (noonIndex ?? 0) : 0
        let nowConsensus = comparison.consensus.indices.contains(anchorIndex)
            ? comparison.consensus[anchorIndex]
            : comparison.consensus.first
        let activeEnvelope = metric == .temperature
            ? (summary?.temperature ?? nowConsensus?[.temperature])
            : (nowConsensus?[metric] ?? summary?.temperature ?? nowConsensus?[.temperature])
        let activeSpreadMetric: Metric = (metric == .temperature || nowConsensus?[metric] != nil)
            ? metric
            : .temperature

        let heroTempText: String = {
            if metric == .temperature {
                let value = summary?.temperature?.median ?? nowConsensus?[.temperature]?.median
                return value.map { formatter.temperature($0) } ?? "--°"
            }
            if let value = nowConsensus?[metric]?.median, value.isFinite {
                return formatter.detailed(value, metric: metric)
            }
            let fallback = summary?.temperature?.median ?? nowConsensus?[.temperature]?.median
            return fallback.map { formatter.temperature($0) } ?? "--°"
        }()

        let confidence = summary?.confidence ?? nowConsensus?.confidence
        let agreementLabel = confidence.map { "\($0.label) agreement" }
        let spreadDetailText: String? = {
            if let env = activeEnvelope, env.count >= 2, env.spread.isFinite {
                let prefix = comparison.isAccuracyWeighted ? "Weighted · " : ""
                return "\(prefix)\(formatter.halfSpread(env, metric: activeSpreadMetric)) across \(UnitFormatter.plural(env.count, "model"))"
            }
            if models.count == 1 {
                return "Single model"
            }
            return nil
        }()

        var windowLabel = selectedDayTitle ?? "Next \(hourCount) h"
        if isFutureFocusedDay, hourCount > 0 {
            windowLabel += " at \(timeLabels.time(comparison.grid.time(at: anchorIndex)))"
        }
        let updatedLabel = updatedAt.map { timeLabels.dayTime($0) } ?? timeLabels.dayTime(comparison.grid.start)
        let subtitle = "\(metricName(metric)) · \(formatter.unitLabel(for: metric)) · \(windowLabel) · \(updatedLabel)"

        let axisTicks = buildAxisTicks(grid: comparison.grid, timeLabels: timeLabels, selectedDayTitle: selectedDayTitle)

        let modelRows: [ShareCardModelRow] = models.prefix(8).map { model in
            let modelSamples = comparison.samples[model.id] ?? []
            let sample = modelSamples.indices.contains(anchorIndex) ? modelSamples[anchorIndex] : modelSamples.first ?? nil
            let raw = sample.flatMap { ConsensusEngine.sanitizedMetricValue($0, metric: metric) }
            let formatted = raw.map { formatter.detailed($0, metric: metric) } ?? "–"
            return ShareCardModelRow(model: model, valueText: formatted)
        }

        let hasAEMET = models.contains { $0.source == .aemet }
        let footerText = buildFooter(
            summary: summary,
            dayRain: dayRain,
            selectedDayTitle: selectedDayTitle,
            biggestSplit: biggestSplit,
            modelCount: models.count,
            hasAEMET: hasAEMET,
            formatter: formatter,
            timeLabels: timeLabels
        )

        return ShareCardSnapshot(
            cityName: city.name,
            subtitle: subtitle,
            heroTempText: heroTempText,
            agreementLabel: agreementLabel,
            confidence: confidence,
            spreadDetailText: spreadDetailText,
            isAccuracyWeighted: comparison.isAccuracyWeighted,
            metric: metric,
            temperatureUnit: formatter.temperature,
            precipitationUnit: formatter.precipitation,
            scale: scale,
            hourCount: hourCount,
            envelopeMin: envMin,
            envelopeMedian: envMed,
            envelopeMax: envMax,
            envelopeCount: envCount,
            gustsMedian: gustsMed,
            modelSeries: series,
            axisTicks: axisTicks,
            modelRows: modelRows,
            footerText: footerText,
            suggestedFileName: fileName(for: city.name)
        )
    }

    private static func metricName(_ metric: Metric) -> String {
        switch metric {
        case .temperature: return "Temperature"
        case .wind: return "Wind speed"
        case .rain: return "Rain"
        case .clouds: return "Cloud cover"
        case .humidity: return "Humidity"
        }
    }

    private static func buildAxisTicks(
        grid: TimeGrid,
        timeLabels: TimeLabels,
        selectedDayTitle: String?
    ) -> [ShareCardAxisTick] {
        guard grid.size > 0 else { return [] }
        let last = grid.size - 1
        if last == 0 {
            let date = grid.time(at: 0)
            let label = selectedDayTitle == nil ? "Now" : timeLabels.time(date)
            return [ShareCardAxisTick(fraction: 0.5, label: label)]
        }
        let stepCount = last >= 36 ? 4 : 3
        var indices: [Int] = []
        for s in 0...stepCount {
            let idx = Int((Double(last * s) / Double(stepCount)).rounded())
            if indices.last != idx { indices.append(idx) }
        }
        return indices.map { idx in
            let fraction = Double(idx) / Double(last)
            let date = grid.time(at: idx)
            let label: String
            if idx == 0 && selectedDayTitle == nil {
                label = "Now"
            } else if selectedDayTitle != nil {
                label = timeLabels.time(date)
            } else {
                label = "\(timeLabels.weekday(date)) \(timeLabels.hour(date))"
            }
            return ShareCardAxisTick(fraction: fraction, label: label)
        }
    }

    private static func buildFooter(
        summary: ConsensusSummary?,
        dayRain: RainAgreement?,
        selectedDayTitle: String?,
        biggestSplit: PeakDivergence?,
        modelCount: Int,
        hasAEMET: Bool,
        formatter: UnitFormatter,
        timeLabels: TimeLabels
    ) -> String {
        var parts: [String] = []
        if let outlook = summary?.rainOutlook {
            if summary?.isRainExpected == true {
                let verb = outlook.totalModels == 1 ? "sees" : "see"
                parts.append("\(UnitFormatter.modelRatio(outlook.rainyModels, of: outlook.totalModels)) \(verb) rain (12 h)")
            } else {
                parts.append("Dry outlook (12 h)")
            }
        } else if let outlook = dayRain, let scope = selectedDayTitle {
            if outlook.rainyModels > 0 && outlook.rainyModels * 2 >= outlook.totalModels {
                let verb = outlook.totalModels == 1 ? "sees" : "see"
                parts.append("\(UnitFormatter.modelRatio(outlook.rainyModels, of: outlook.totalModels)) \(verb) rain (\(scope))")
            } else {
                parts.append("Dry outlook (\(scope))")
            }
        }
        if let split = biggestSplit {
            parts.append("Biggest split \(timeLabels.dayTime(split.time)) · \(formatter.delta(split.spread, metric: split.metric))")
        }
        if !parts.isEmpty {
            return parts.joined(separator: " · ")
        }
        let noun = modelCount == 1 ? "weather model" : "weather models"
        let providers = hasAEMET ? "Open-Meteo, MET Norway & AEMET" : "Open-Meteo & MET Norway"
        return "\(modelCount) \(noun) · \(providers)"
    }

    /// Generates a safe, lowercase ASCII filename such as `"skysplit-lisbon-forecast.png"`.
    static func fileName(for cityName: String) -> String {
        let folded = cityName
            .folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .lowercased()
        var slug = ""
        var previousWasDash = false
        for scalar in folded.unicodeScalars {
            if (scalar.value >= 97 && scalar.value <= 122) || (scalar.value >= 48 && scalar.value <= 57) {
                slug.unicodeScalars.append(scalar)
                previousWasDash = false
            } else if !slug.isEmpty && !previousWasDash {
                slug.append("-")
                previousWasDash = true
            }
        }
        while slug.hasSuffix("-") { slug.removeLast() }
        if slug.isEmpty { return "skysplit-forecast.png" }
        return "skysplit-\(slug)-forecast.png"
    }
}
