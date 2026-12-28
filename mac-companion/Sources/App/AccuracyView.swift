// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Which models were right lately for this city: what they said 6, 12 and 24 hours ahead, compared to what happened.
struct AccuracySection: View {
    @ObservedObject var store: WeatherStore

    @State private var metric = AccuracyMetric.overall
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let effectiveReduceTransparency = displayAccessibility?.reduceTransparency ?? reduceTransparency
        ScrollView(.vertical) {
            VStack(spacing: 10) {
                let report = store.accuracy ?? AccuracyReport()
                let canExport = !report.models.isEmpty || report.pendingCount > 0

                HStack(spacing: 8) {
                    SegmentedBar(
                        items: AccuracyMetric.allCases,
                        selection: $metric,
                        focusTarget: { $0 == .overall ? .accuracySegment : nil }
                    ) {
                        AccuracyLabels.title(of: $0)
                    }

                    Menu {
                        Button {
                            store.copyAccuracyExport(format: .csv, metric: metric)
                        } label: {
                            Label("Copy CSV", systemImage: "doc.on.doc")
                        }
                        Button {
                            store.copyAccuracyExport(format: .json, metric: metric)
                        } label: {
                            Label("Copy JSON", systemImage: "curlybraces")
                        }
                        Divider()
                        Button {
                            store.saveAccuracyExport(format: .csv, metric: metric)
                        } label: {
                            Label("Save CSV…", systemImage: "arrow.down.doc")
                        }
                        Button {
                            store.saveAccuracyExport(format: .json, metric: metric)
                        } label: {
                            Label("Save JSON…", systemImage: "arrow.down.doc")
                        }
                    } label: {
                        HStack(spacing: 4) {
                            Image(systemName: "square.and.arrow.up")
                                .font(.system(size: 11, weight: .medium))
                            Text("Export")
                                .font(.system(size: 11.5, weight: .medium))
                        }
                        .foregroundStyle(canExport ? .primary : .secondary)
                    }
                    .menuStyle(.borderlessButton)
                    .menuIndicator(.hidden)
                    .padding(.horizontal, 10)
                    .frame(height: 30)
                    .background(
                        RoundedRectangle(cornerRadius: 9, style: .continuous)
                            .fill(Theme.cardFill(scheme, reduceTransparency: effectiveReduceTransparency))
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 9, style: .continuous)
                            .strokeBorder(
                                Theme.border(scheme, contrast: effectiveContrast),
                                lineWidth: effectiveContrast == .increased ? 1 : 0.5
                            )
                    )
                    .contentShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                    .keyboardFocusRing(cornerRadius: 9, demoTarget: .accuracyExport)
                    .disabled(!canExport)
                    .opacity(canExport ? 1 : (effectiveContrast == .increased ? 0.6 : 0.45))
                    .fixedSize()
                    .help("Export per-city accuracy verification as CSV or JSON")
                    .accessibilityLabel("Export accuracy data as CSV or JSON")
                }

                let ranking = report.ranking(of: metric)
                let rankedCount = ranking.filter { $0.rank != nil }.count
                let headlineScores: [String: String] = ranking.reduce(into: [:]) { acc, item in
                    if item.rank != nil, let score = item.score, score.isFinite {
                        acc[item.modelID] = UnitFormatter.fixed(score, 0)
                    }
                }
                if store.accuracy == nil && store.city != nil {
                    HStack(spacing: 8) {
                        ProgressView().controlSize(.small)
                        Text("Loading accuracy history…")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(Theme.cardPadding)
                    .card()
                } else if report.isLearning(metric) {
                    LearningCard(
                        store: store,
                        report: report,
                        rankedCount: rankedCount,
                        metric: metric,
                        labels: store.timeLabels
                    )
                } else {
                    LeaderCard(
                        store: store,
                        report: report,
                        ranking: ranking,
                        rankedCount: rankedCount,
                        metric: metric,
                        cityName: store.city?.name ?? "",
                        formatter: store.formatter
                    )
                }
                let rankedIDs = Set(ranking.filter { $0.rank != nil }.map(\.modelID))
                let rawTrend = report.trend(of: metric)
                let filteredTrend = AccuracyTrend(
                    days: rawTrend.days,
                    series: rawTrend.series.filter { rankedIDs.contains($0.modelID) }
                )
                if filteredTrend.days.count >= 2, !filteredTrend.series.isEmpty {
                    AccuracyTrendCard(
                        trend: filteredTrend,
                        metric: metric,
                        headlineScores: headlineScores,
                        demoScrubIndex: store.demoAccuracyScrubIndex
                    )
                }
                Leaderboard(
                    ranking: ranking,
                    visibleModels: store.visibleModels,
                    metric: metric,
                    formatter: store.formatter
                )
                VStack(alignment: .leading, spacing: 3) {
                    if store.isAccuracyMeshEnabled || store.accuracyMeshLastSyncedAt != nil {
                        AccuracyMeshFootnote(store: store)
                    }
                    Text(Self.explanation)
                        .font(.system(size: 10))
                        .monospacedDigit()
                        .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                        .help("Forecasts for 6, 12, and 24 h ahead are verified against Open-Meteo observations and merged across your Tailscale devices without double-counting.")
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, Theme.margin)
            .padding(.top, 8)
            .padding(.bottom, Theme.margin)
        }
    }

    private static let explanation = "6/12/24 h vs Open-Meteo · 50% temp · 30% rain · 20% wind · \(AccuracyEngine.windowInDays) d"
}

private struct AccuracyMeshFootnote: View {
    @ObservedObject var store: WeatherStore
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let isSynced = store.accuracyMeshLastSyncedAt != nil
        let dotColor = isSynced ? Theme.color(for: .high, scheme: scheme) : Theme.accent(scheme)
        HStack(spacing: 5) {
            Circle()
                .fill(dotColor)
                .frame(width: 5.5, height: 5.5)
                .accessibilityHidden(true)
            Text(detail)
                .font(.system(size: 10))
                .monospacedDigit()
                .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary)
                .lineLimit(1)
        }
        .accessibilityElement(children: .combine)
    }

    private var detail: String {
        if let syncedAt = store.accuracyMeshLastSyncedAt {
            let age = TailscaleSyncService.relativeAge(syncedAt, now: Date())
            let cityPart = store.accuracyMeshCityCount > 0
                ? " · \(store.accuracyMeshCityCount == 1 ? "1 city" : "\(store.accuracyMeshCityCount) cities")"
                : ""
            if let peer = store.accuracyMeshPeerName, !peer.isEmpty {
                return "Accuracy mesh synced with \(peer) \(age)\(cityPart)"
            }
            return "Accuracy mesh synced \(age)\(cityPart)"
        }
        return "Accuracy mesh active across Tailscale devices"
    }
}

// MARK: - Header

/// Shown until a first model was verified often enough to be ranked, unified with the inline weighting toggle.
private struct LearningCard: View {
    @ObservedObject var store: WeatherStore
    let report: AccuracyReport
    let rankedCount: Int
    let metric: AccuracyMetric
    let labels: TimeLabels

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        let checks = min(report.checkCount(of: metric), AccuracyEngine.minSamples)
        let fraction = Double(checks) / Double(max(AccuracyEngine.minSamples, 1))
        VStack(alignment: .leading, spacing: 9) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 7) {
                    Image(systemName: "hourglass")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(Theme.accent(scheme))
                        .accessibilityHidden(true)
                    Text(AccuracyLabels.learning(report, metric: metric))
                        .font(.system(size: 13.5, weight: .semibold))
                        .monospacedDigit()
                        .accessibilityAddTraits(.isHeader)
                }
                GeometryReader { proxy in
                    ZStack(alignment: .leading) {
                        Capsule()
                            .fill(Color.primary.opacity(effectiveContrast == .increased ? 0.22 : 0.09))
                            .overlay(
                                Capsule()
                                    .strokeBorder(
                                        effectiveContrast == .increased ? Theme.border(scheme, contrast: .increased) : Color.clear,
                                        lineWidth: 0.5
                                    )
                            )
                        if checks > 0 {
                            Capsule()
                                .fill(Theme.accent(scheme))
                                .frame(width: max(proxy.size.width * fraction, 4))
                        }
                    }
                }
                .frame(height: 4.5)
                .accessibilityHidden(true)
                Text(UnitFormatter.nonBreakingUnits(detail))
                    .font(.system(size: 11))
                    .monospacedDigit()
                    .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityElement(children: .combine)

            Rectangle()
                .fill(Theme.border(scheme, contrast: effectiveContrast))
                .frame(height: effectiveContrast == .increased ? 1 : 0.5)

            WeightedConsensusRow(store: store, rankedCount: rankedCount)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(Theme.cardPadding)
        .card()
    }

    private var detail: String {
        guard report.pendingCount > 0 else {
            return "Forecasts will be saved at the next update, and verified once their hour is over."
        }
        let waitingText = report.pendingCount == 1
            ? "1 forecast is waiting for its hour"
            : "\(report.pendingCount) forecasts are waiting for their hour"
        var parts = [waitingText]
        if let next = report.nextCheckTime {
            parts.append(next <= Date() ? "next check at the next update" : "next check \(labels.dayTime(next))")
        }
        var text = parts.joined(separator: " · ") + "."
        if let ranking = report.rankingTime, ranking > Date() {
            text += " First ranking expected \(labels.dayTime(ranking))."
        }
        return text
    }
}

/// The model that was right the most often, and how far ahead it is, with the inline weighting toggle.
private struct LeaderCard: View {
    @ObservedObject var store: WeatherStore
    let report: AccuracyReport
    let ranking: [ModelRanking]
    let rankedCount: Int
    let metric: AccuracyMetric
    let cityName: String
    let formatter: UnitFormatter

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        if let best = ranking.first(where: { $0.rank == 1 }) {
            let model = WeatherModel.named(best.modelID)
            let accent = model?.color(scheme) ?? Theme.accent(scheme)
            VStack(alignment: .leading, spacing: 9) {
                VStack(alignment: .leading, spacing: 4) {
                    SectionEyebrow(cityName.isEmpty ? title : "\(title) in \(cityName)")
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        HStack(spacing: 7) {
                            Circle()
                                .fill(accent)
                                .frame(width: 8, height: 8)
                                .accessibilityHidden(true)
                            Text(model?.name ?? best.modelID)
                                .font(.system(size: 20, weight: .semibold, design: .rounded))
                                .foregroundStyle(.primary)
                                .lineLimit(1)
                                .minimumScaleFactor(0.75)
                        }
                        Spacer(minLength: 4)
                        VStack(alignment: .trailing, spacing: 0) {
                            Text(AccuracyLabels.value(of: best.accuracy, metric: metric, formatter: formatter) ?? "–")
                                .font(.system(size: 22, weight: .semibold, design: .rounded))
                                .monospacedDigit()
                                .foregroundStyle(.primary)
                            Text(AccuracyLabels.unit(of: metric))
                                .font(.system(size: 9.5, weight: .medium))
                                .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary)
                        }
                        .fixedSize()
                    }
                    Text(standing(of: best))
                        .font(.system(size: 11, weight: .medium))
                        .monospacedDigit()
                        .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isHeader)

                Rectangle()
                    .fill(Theme.border(scheme, contrast: effectiveContrast))
                    .frame(height: effectiveContrast == .increased ? 1 : 0.5)

                WeightedConsensusRow(store: store, rankedCount: rankedCount)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(Theme.cardPadding)
            .card()
        }
    }

    /// A model is only called the most accurate when it is clearly ahead.
    private var title: String {
        report.leader(of: metric) != nil ? "Most accurate" : "Ahead so far"
    }

    /// How sure it is, in a sentence.
    private func standing(of best: ModelRanking) -> String {
        let period = "Last \(AccuracyEngine.windowInDays) days · \(AccuracyLabels.checks(best.sampleCount))"
        let ranked = ranking.filter { $0.rank != nil }
        guard ranked.count >= 2, let first = ranked[0].score, let second = ranked[1].score else {
            return "\(period) · the only model verified often enough so far"
        }
        let runnerUp = WeatherModel.named(ranked[1].modelID)?.shortName ?? ranked[1].modelID
        let marginInt = Int((first - second).rounded())
        let margin = UnitFormatter.fixed(first - second, 0)
        if report.leader(of: metric) != nil {
            let unitWord = marginInt == 1 ? "point" : "points"
            return "\(period) · \(margin) \(unitWord) ahead of \(runnerUp)"
        }
        return "\(period) · too close to \(runnerUp) to call yet"
    }
}

// MARK: - Leaderboard

private struct Leaderboard: View {
    let ranking: [ModelRanking]
    let visibleModels: [WeatherModel]
    let metric: AccuracyMetric
    let formatter: UnitFormatter

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        let hairline = Theme.border(scheme, contrast: effectiveContrast)
        let hairlineHeight: CGFloat = effectiveContrast == .increased ? 1 : 0.5
        // Models that were never verified are listed too, so that all applicable ones are always there.
        let known = Set(ranking.map(\.modelID))
        let waiting = visibleModels.filter { !known.contains($0.id) }
        VStack(spacing: 0) {
            ForEach(Array(ranking.enumerated()), id: \.element.modelID) { index, model in
                if index > 0 { Rectangle().fill(hairline).frame(height: hairlineHeight) }
                LeaderboardRow(model: model, metric: metric, formatter: formatter)
            }
            ForEach(waiting) { model in
                if !ranking.isEmpty || model != waiting.first { Rectangle().fill(hairline).frame(height: hairlineHeight) }
                WaitingRow(model: model, checks: 0)
            }
        }
        .padding(.horizontal, Theme.cardPadding)
        .padding(.vertical, 2)
        .card()
    }
}

private struct LeaderboardRow: View {
    let model: ModelRanking
    let metric: AccuracyMetric
    let formatter: UnitFormatter

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        if let rank = model.rank {
            ranked(rank)
        } else {
            WaitingRow(model: WeatherModel.named(model.modelID), id: model.modelID, checks: model.sampleCount)
        }
    }

    private func ranked(_ rank: Int) -> some View {
        let catalog = WeatherModel.named(model.modelID)
        let color = catalog?.color(scheme) ?? .secondary
        let mutedInk: Color = effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary
        let labelInk: Color = effectiveContrast == .increased ? Color.primary.opacity(0.68) : Color.secondary.opacity(0.82)
        let valueInk: Color = effectiveContrast == .increased ? Color.primary.opacity(0.92) : Color.primary.opacity(0.82)
        return HStack(alignment: .top, spacing: 8) {
            Text("#\(rank)")
                .font(.system(size: 11, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(rank == 1 ? .primary : mutedInk)
                .frame(width: 20, alignment: .leading)
                .padding(.top, 1)
            VStack(alignment: .leading, spacing: 4.5) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Circle().fill(color).frame(width: 8, height: 8)
                    Text(catalog?.shortName ?? model.modelID)
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    Text(AccuracyLabels.checks(model.sampleCount))
                        .font(.system(size: 10))
                        .monospacedDigit()
                        .foregroundStyle(mutedInk)
                    Text(AccuracyLabels.value(of: model.accuracy, metric: metric, formatter: formatter) ?? "–")
                        .font(.system(size: 12, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                        .frame(minWidth: headlineValueMinWidth, alignment: .trailing)
                }
                GeometryReader { proxy in
                    ZStack(alignment: .leading) {
                        Capsule()
                            .fill(Color.primary.opacity(effectiveContrast == .increased ? 0.20 : 0.08))
                        Capsule()
                            .fill(color)
                            .frame(width: max(proxy.size.width * (model.relativeScore ?? 0), 4))
                    }
                }
                .frame(height: 4)
                if metric == .overall {
                    criteriaColumns(labelInk: labelInk, valueInk: valueInk)
                    if let leadScores = leadColumnsData {
                        leadColumns(leadScores, labelInk: labelInk, valueInk: valueInk)
                    }
                }
                if let biasLine = tendencyLine {
                    Text(biasLine)
                        .font(.system(size: 10.5))
                        .monospacedDigit()
                        .foregroundStyle(mutedInk)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .padding(.vertical, 8)
        .help(catalog?.name ?? model.modelID)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spokenSummary(rank: rank, name: catalog?.name ?? model.modelID))
    }

    /// Fixed-width tabular metric columns so Temp MAE, Rain hit rate, and Wind MAE align vertically across rows.
    @ViewBuilder
    private func criteriaColumns(labelInk: Color, valueInk: Color) -> some View {
        let tempVal = AccuracyLabels.value(of: model.accuracy, metric: .temperature, formatter: formatter) ?? "–"
        let rainVal = AccuracyLabels.value(of: model.accuracy, metric: .rain, formatter: formatter) ?? "–"
        let windVal = AccuracyLabels.value(of: model.accuracy, metric: .wind, formatter: formatter) ?? "–"
        HStack(spacing: 0) {
            metricColumn(label: "Temp", value: tempVal, labelInk: labelInk, valueInk: valueInk)
                .frame(width: 96, alignment: .leading)
            metricColumn(label: "Rain", value: rainVal, labelInk: labelInk, valueInk: valueInk)
                .frame(width: 78, alignment: .leading)
            metricColumn(label: "Wind", value: windVal, labelInk: labelInk, valueInk: valueInk)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .font(.system(size: 10.5))
        .monospacedDigit()
        .lineLimit(1)
    }

    /// Fixed-width tabular lead-time columns (+6 h / +12 h / +24 h) aligned beneath the criteria columns.
    @ViewBuilder
    private func leadColumns(
        _ leads: [(label: String, score: String)],
        labelInk: Color,
        valueInk: Color
    ) -> some View {
        HStack(spacing: 0) {
            ForEach(Array(leads.enumerated()), id: \.offset) { idx, lead in
                let col = metricColumn(label: lead.label, value: lead.score, labelInk: labelInk, valueInk: valueInk)
                if idx == 0 {
                    col.frame(width: 96, alignment: .leading)
                } else if idx == 1 {
                    col.frame(width: 78, alignment: .leading)
                } else {
                    col.frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
        .font(.system(size: 10))
        .monospacedDigit()
        .lineLimit(1)
    }

    private func metricColumn(label: String, value: String, labelInk: Color, valueInk: Color) -> some View {
        HStack(spacing: 4) {
            Text(label)
                .foregroundStyle(labelInk)
            Text(value)
                .fontWeight(.medium)
                .foregroundStyle(valueInk)
                .monospacedDigit()
        }
    }

    private var headlineValueMinWidth: CGFloat {
        switch metric {
        case .overall: return 26
        case .rain: return 40
        case .temperature: return 48
        case .wind: return 64
        }
    }

    private var leadColumnsData: [(label: String, score: String)]? {
        let parts: [(label: String, score: String)] = model.accuracy.leads.compactMap { lead in
            lead.score.map { ("+\(lead.leadHours) h", UnitFormatter.fixed($0, 0)) }
        }
        return parts.count >= 2 ? parts : nil
    }

    private var tendencyLine: String? {
        let tendencies = model.accuracy.tendencies(of: metric).map {
            AccuracyLabels.note(for: $0, formatter: formatter).replacingOccurrences(of: " ", with: "\u{a0}")
        }
        return tendencies.isEmpty ? nil : tendencies.joined(separator: " · ")
    }

    private func spokenSummary(rank: Int, name: String) -> String {
        let scoreText = AccuracyLabels.value(of: model.accuracy, metric: metric, formatter: formatter) ?? "no score"
        let unitText = AccuracyLabels.unit(of: metric)
        var parts = ["Rank \(rank): \(name), \(scoreText) \(unitText)"]
        parts.append(contentsOf: notes.map { $0.replacingOccurrences(of: "\u{a0}", with: " ") })
        return parts.joined(separator: ". ")
    }

    /// What is behind the place of the model, and the way it is wrong when it is.
    private var notes: [String] {
        let accuracy = model.accuracy
        var first = [AccuracyLabels.checks(model.sampleCount)]
        if metric == .overall {
            first += AccuracyMetric.criteria.compactMap { criterion in
                AccuracyLabels.value(of: accuracy, metric: criterion, formatter: formatter).map { value in
                    criterion == .rain ? "\(value) rain" : criterion == .wind ? "\(value) wind" : value
                }
            }
        } else {
            first.append(AccuracyLabels.unit(of: metric))
        }
        var notes = [first.joined(separator: " · ")]
        // Lines break between two notes, not in the middle of "4.7 km/h".
        let tendencies = accuracy.tendencies(of: metric).map {
            AccuracyLabels.note(for: $0, formatter: formatter).replacingOccurrences(of: " ", with: "\u{a0}")
        }
        if !tendencies.isEmpty { notes.append(tendencies.joined(separator: " · ")) }
        if metric == .overall, let leads = AccuracyLabels.leads(of: accuracy) { notes.append(leads) }
        return notes
    }
}

/// A model that was not verified often enough to have a place.
private struct WaitingRow: View {
    let model: WeatherModel?
    var id = ""
    let checks: Int

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        let mutedTint: Color = effectiveContrast == .increased ? Color.primary.opacity(0.76) : Color.secondary
        HStack(spacing: 8) {
            Text("–")
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(mutedTint)
                .frame(width: 20, alignment: .leading)
            // Spaced as in the rows of the models that are ranked.
            HStack(spacing: 6) {
                Circle()
                    .strokeBorder(model?.color(scheme) ?? .secondary, lineWidth: 1.5)
                    .frame(width: 8, height: 8)
                Text(model?.shortName ?? id)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.86) : Color.secondary)
            }
            Spacer(minLength: 4)
            Text("\(min(checks, AccuracyEngine.minSamples))/\(AccuracyEngine.minSamples) checks")
                .font(.system(size: 11))
                .monospacedDigit()
                .foregroundStyle(mutedTint)
        }
        .padding(.vertical, 7)
        .help(model?.name ?? id)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(model?.name ?? id), waiting for ranking, \(min(checks, AccuracyEngine.minSamples)) of \(AccuracyEngine.minSamples) checks")
    }
}

// MARK: - Weighted Consensus & History Trend

private struct WeightedConsensusRow: View {
    @ObservedObject var store: WeatherStore
    let rankedCount: Int

    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 1.5) {
                Text("Weight consensus by accuracy")
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundStyle(.primary)
                Text(subtitle)
                    .font(.system(size: 10.5))
                    .monospacedDigit()
                    .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 8)
            Toggle("", isOn: $store.weightConsensusByAccuracy)
                .labelsHidden()
                .toggleStyle(InstrumentSwitchStyle(demoTarget: .accuracyWeightedToggle))
                .accessibilityLabel("Weight consensus by accuracy")
                .accessibilityHint(subtitle)
        }
    }

    private var subtitle: String {
        guard store.weightConsensusByAccuracy else {
            return "Weight models by local 30-day track record instead of equal median"
        }
        guard rankedCount >= 2 else {
            return "Enabled · activates once 2+ models reach \(AccuracyEngine.minSamples) checks"
        }
        if let comp = store.comparison, comp.isAccuracyWeighted,
           let temp = comp.consensus.first?[.temperature],
           let unweighted = temp.unweightedMedian {
            let weightedStr = store.formatter.temperature(temp.median, decimals: 1)
            let medianStr = store.formatter.temperature(unweighted, decimals: 1)
            let delta = temp.median - unweighted
            let displayDelta = store.formatter.temperature.convertDelta(delta)
            if abs(displayDelta) >= 0.05 {
                let deltaStr = store.formatter.signedDelta(delta, metric: .temperature)
                return "Active · Now \(weightedStr) weighted vs \(medianStr) median (\(deltaStr))"
            }
            return "Active · Now \(weightedStr) (matches median)"
        }
        return "Active · weighting consensus by verified 30-day accuracy"
    }
}

private struct AccuracyTrendCard: View {
    let trend: AccuracyTrend
    let metric: AccuracyMetric
    var headlineScores: [String: String] = [:]
    var demoScrubIndex: Int? = nil

    @State private var hoveredDayIndex: Int?
    @State private var pinnedDayIndex: Int?
    @FocusState private var isChartFocused: Bool
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private static let padX: CGFloat = 5
    private static let padY: CGFloat = 6
    private static let tooltipWidth: CGFloat = 132

    private var plotHeight: CGFloat {
        CGFloat(ChartLayout.recommendedAccuracyPlotHeight(modelCount: trend.series.count))
    }

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var firstDay: Int { trend.days.first ?? 0 }
    private var lastDay: Int { trend.days.last ?? firstDay }
    private var spanDays: Int { max(lastDay - firstDay, 1) }

    private var resolvedDemoIndex: Int? {
        guard let idx = demoScrubIndex, !trend.days.isEmpty else { return nil }
        return min(max(idx, 0), trend.days.count - 1)
    }

    private var activeDayIndex: Int? {
        let raw = hoveredDayIndex ?? pinnedDayIndex ?? resolvedDemoIndex
        guard let idx = raw, trend.days.indices.contains(idx) else { return nil }
        return idx
    }

    private var domain: (min: Double, max: Double) {
        let scores = trend.series.flatMap { $0.points.map(\.score) }.filter(\.isFinite)
        let rawMin = min(max(scores.min() ?? 50, 0), 100)
        let rawMax = min(max(scores.max() ?? 100, 0), 100)
        var low = max(0, floor((rawMin - 4) / 10) * 10)
        var high = min(100, ceil((rawMax + 3) / 10) * 10)
        if high - low < 20 {
            high = min(100, low + 20)
            if high - low < 20 { low = max(0, high - 20) }
        }
        // Keep span an even multiple of 20 so the midpoint tick is always a clean multiple of 10 (e.g. 60 / 80 / 100).
        if Int((high - low).rounded()) % 20 != 0 {
            if high <= 90 {
                high += 10
            } else if low >= 10 {
                low -= 10
            }
        }
        return (low, max(low + 20, high))
    }

    private func xPosition(for day: Int, width: CGFloat) -> CGFloat {
        let usable = max(width - Self.padX * 2, 1)
        return Self.padX + CGFloat(day - firstDay) / CGFloat(spanDays) * usable
    }

    private func yPosition(for score: Double, bounds: (min: Double, max: Double), height: CGFloat) -> CGFloat {
        let usable = max(height - Self.padY * 2, 1)
        let scoreSpan = max(bounds.max - bounds.min, 1)
        let normY = min(max((score - bounds.min) / scoreSpan, 0), 1)
        return Self.padY + (1 - CGFloat(normY)) * usable
    }

    private func nearestDayIndex(at x: CGFloat, width: CGFloat) -> Int? {
        guard !trend.days.isEmpty else { return nil }
        let usable = max(width - Self.padX * 2, 1)
        let fraction = min(max((x - Self.padX) / usable, 0), 1)
        let targetDay = Double(firstDay) + Double(fraction) * Double(spanDays)
        var bestIdx = 0
        var bestDist = Double.infinity
        for (i, day) in trend.days.enumerated() {
            let dist = abs(Double(day) - targetDay)
            if dist < bestDist {
                bestDist = dist
                bestIdx = i
            }
        }
        return bestIdx
    }

    private struct ScrubRow: Identifiable {
        let modelID: String
        let shortName: String
        let color: Color
        let score: Double
        var id: String { modelID }
    }

    private func scrubRows(for day: Int) -> [ScrubRow] {
        trend.series.compactMap { series in
            guard let pt = series.points.first(where: { $0.day == day }), pt.score.isFinite else { return nil }
            let catalog = WeatherModel.named(series.modelID)
            return ScrubRow(
                modelID: series.modelID,
                shortName: catalog?.shortName ?? series.modelID,
                color: catalog?.color(scheme) ?? .secondary,
                score: pt.score
            )
        }
        .sorted { lhs, rhs in
            if abs(lhs.score - rhs.score) > 0.05 { return lhs.score > rhs.score }
            return lhs.shortName < rhs.shortName
        }
    }

    var body: some View {
        let bounds = domain
        let startLabel = Self.dayLabel(firstDay)
        let midDay = firstDay + spanDays / 2
        let midLabel = spanDays >= 4 ? Self.dayLabel(midDay) : nil
        let endLabel = Self.dayLabel(lastDay)
        let activeIdx = activeDayIndex
        let activeDay = activeIdx.map { trend.days[$0] }
        let axisInk: Color = effectiveContrast == .increased ? Color.primary.opacity(0.82) : Color.secondary

        VStack(alignment: .leading, spacing: 7) {
            HStack {
                SectionEyebrow("History trend")
                Spacer()
                if let activeDay {
                    Text(Self.dayLabel(activeDay))
                        .font(.system(size: 10, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                } else {
                    Text("\(startLabel) – \(endLabel)")
                        .font(.system(size: 10, weight: .medium))
                        .monospacedDigit()
                        .foregroundStyle(axisInk)
                }
            }

            VStack(spacing: 3) {
                HStack(spacing: 6) {
                    VStack(alignment: .trailing, spacing: 0) {
                        Text("\(Int(bounds.max.rounded()))")
                        Spacer()
                        Text("\(Int(((bounds.min + bounds.max) / 2).rounded()))")
                        Spacer()
                        Text("\(Int(bounds.min.rounded()))")
                    }
                    .font(.system(size: 9, weight: .medium))
                    .monospacedDigit()
                    .foregroundStyle(axisInk)
                    .frame(width: 24, height: plotHeight)

                    GeometryReader { proxy in
                        let plotSize = proxy.size
                        let clampedTooltipW = CGFloat(ChartLayout.tooltipWidth(
                            preferred: Double(Self.tooltipWidth),
                            containerWidth: Double(plotSize.width)
                        ))

                        ZStack(alignment: .topLeading) {
                            Canvas { context, size in
                                let increased = effectiveContrast == .increased
                                let guideColor: Color = increased
                                    ? Theme.border(scheme, contrast: .increased)
                                    : (scheme == .dark ? Color.white.opacity(0.11) : Color.black.opacity(0.085))
                                let guideWidth: CGFloat = increased ? 1.0 : 0.65
                                let usableH = max(size.height - Self.padY * 2, 1)
                                for step in 0...2 {
                                    let y = Self.padY + usableH * CGFloat(step) / 2
                                    var guide = Path()
                                    guide.move(to: CGPoint(x: 0, y: y))
                                    guide.addLine(to: CGPoint(x: size.width, y: y))
                                    context.stroke(guide, with: .color(guideColor), lineWidth: guideWidth)
                                }

                                // Subtle midpoint vertical reference hairline for temporal orientation
                                if midLabel != nil {
                                    let midX = xPosition(for: midDay, width: size.width)
                                    var vGuide = Path()
                                    vGuide.move(to: CGPoint(x: midX, y: Self.padY))
                                    vGuide.addLine(to: CGPoint(x: midX, y: size.height - Self.padY))
                                    context.stroke(
                                        vGuide,
                                        with: .color(guideColor.opacity(increased ? 0.65 : 0.7)),
                                        style: StrokeStyle(lineWidth: increased ? 0.85 : 0.5, dash: [2.5, 3.0])
                                    )
                                }

                                for modelTrend in trend.series {
                                    let color = WeatherModel.named(modelTrend.modelID)?.color(scheme) ?? .secondary
                                    var run: [CGPoint] = []
                                    var lastPoint: CGPoint?
                                    func flushRun() {
                                        defer { run.removeAll(keepingCapacity: true) }
                                        guard !run.isEmpty else { return }
                                        if run.count == 1, let pt = run.first {
                                            let dot = CGRect(x: pt.x - 2.3, y: pt.y - 2.3, width: 4.6, height: 4.6)
                                            context.fill(Path(ellipseIn: dot), with: .color(color))
                                            return
                                        }
                                        let curve = Self.smoothMonotonePath(run)
                                        context.stroke(
                                            curve,
                                            with: .color(color),
                                            style: StrokeStyle(
                                                lineWidth: increased ? 2.1 : 1.75,
                                                lineCap: .round,
                                                lineJoin: .round
                                            )
                                        )
                                    }
                                    for pt in modelTrend.points {
                                        guard pt.score.isFinite else {
                                            flushRun()
                                            continue
                                        }
                                        let point = CGPoint(
                                            x: xPosition(for: pt.day, width: size.width),
                                            y: yPosition(for: pt.score, bounds: bounds, height: size.height)
                                        )
                                        run.append(point)
                                        lastPoint = point
                                    }
                                    flushRun()
                                    if activeDay == nil, let end = lastPoint {
                                        let dot = CGRect(x: end.x - 2.3, y: end.y - 2.3, width: 4.6, height: 4.6)
                                        context.fill(Path(ellipseIn: dot), with: .color(color))
                                    }
                                }

                                // Interactive scrub hairline rule + highlighted haloed dots on each ranked model curve
                                if let activeDay {
                                    let ruleX = xPosition(for: activeDay, width: size.width)
                                    var rule = Path()
                                    rule.move(to: CGPoint(x: ruleX, y: Self.padY))
                                    rule.addLine(to: CGPoint(x: ruleX, y: size.height - Self.padY))
                                    context.stroke(
                                        rule,
                                        with: .color(.primary.opacity(increased ? 0.76 : 0.48)),
                                        lineWidth: increased ? 1.25 : 1
                                    )

                                    let halo = Theme.canvasHalo(scheme)
                                    for modelTrend in trend.series {
                                        guard let pt = modelTrend.points.first(where: { $0.day == activeDay }),
                                              pt.score.isFinite
                                        else { continue }
                                        let color = WeatherModel.named(modelTrend.modelID)?.color(scheme) ?? .secondary
                                        let y = yPosition(for: pt.score, bounds: bounds, height: size.height)
                                        let r: CGFloat = 3.5
                                        let dot = Path(ellipseIn: CGRect(x: ruleX - r, y: y - r, width: r * 2, height: r * 2))
                                        context.fill(dot, with: .color(color))
                                        context.stroke(dot, with: .color(halo), lineWidth: 1.15)
                                    }
                                }
                            }

                            if let activeDay {
                                let rows = scrubRows(for: activeDay)
                                if !rows.isEmpty {
                                    let ruleX = xPosition(for: activeDay, width: plotSize.width)
                                    let tipX = CGFloat(ChartLayout.tooltipX(
                                        anchorX: Double(ruleX),
                                        plotMidX: Double(plotSize.width / 2),
                                        containerWidth: Double(plotSize.width),
                                        tooltipWidth: Double(clampedTooltipW),
                                        gap: 10
                                    ))
                                    let verticalLayout = ChartLayout.tooltipVerticalLayout(
                                        plotMinY: Double(Self.padY),
                                        plotMaxY: Double(plotSize.height),
                                        modelCount: rows.count,
                                        hasConsensusRow: false,
                                        hasSpreadRow: false,
                                        hasGustRow: false,
                                        includeDivider: false,
                                        topMargin: 2,
                                        bottomClearance: 4
                                    )
                                    AccuracyTrendTooltip(
                                        dateLabel: Self.dayLabel(activeDay),
                                        rows: rows,
                                        verticalLayout: verticalLayout
                                    )
                                    .frame(width: clampedTooltipW)
                                    .offset(x: tipX, y: CGFloat(verticalLayout.y))
                                }
                            }
                        }
                        .environment(\.layoutDirection, .leftToRight)
                        .contentShape(Rectangle())
                        .onContinuousHover { phase in
                            switch phase {
                            case let .active(location):
                                let next = nearestDayIndex(at: location.x, width: plotSize.width)
                                if hoveredDayIndex != next { hoveredDayIndex = next }
                            case .ended:
                                if hoveredDayIndex != nil { hoveredDayIndex = nil }
                            }
                        }
                        .gesture(
                            DragGesture(minimumDistance: 0)
                                .onChanged { value in
                                    let next = nearestDayIndex(at: value.location.x, width: plotSize.width)
                                    if hoveredDayIndex != next { hoveredDayIndex = next }
                                }
                                .onEnded { value in
                                    let tapped = nearestDayIndex(at: value.location.x, width: plotSize.width)
                                    if abs(value.translation.width) <= 4, let tapped {
                                        pinnedDayIndex = pinnedDayIndex == tapped ? nil : tapped
                                    }
                                    hoveredDayIndex = nil
                                }
                        )
                    }
                    .frame(height: plotHeight)
                }

                // Crisp X-axis date anchors aligned directly beneath the plot canvas
                HStack(spacing: 0) {
                    Text(startLabel)
                    Spacer()
                    if let midLabel {
                        Text(midLabel)
                        Spacer()
                    }
                    Text(endLabel)
                }
                .font(.system(size: 9, weight: .medium))
                .monospacedDigit()
                .foregroundStyle(axisInk)
                .padding(.leading, 30)
            }

            AccuracyLegendFlow(horizontalSpacing: 10, verticalSpacing: 4) {
                ForEach(trend.series, id: \.modelID) { item in
                    let catalog = WeatherModel.named(item.modelID)
                    let dotColor = catalog?.color(scheme) ?? .secondary
                    let scoreStr = headlineScores[item.modelID]
                        ?? (item.latestScore.isFinite ? "\(Int(item.latestScore.rounded()))" : "–")
                    HStack(spacing: 4) {
                        Circle().fill(dotColor).frame(width: 6, height: 6)
                        Text(catalog?.shortName ?? item.modelID)
                            .font(.system(size: 10, weight: .medium))
                            .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary)
                        Text(scoreStr)
                            .font(.system(size: 10, weight: .semibold))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                        if let delta = item.deltaPoints, delta.isFinite, abs(delta) >= 0.5 {
                            let rounded = Int(abs(delta).rounded())
                            Text(delta > 0 ? "+\(rounded)" : "−\(rounded)")
                                .font(.system(size: 9.5, weight: .semibold))
                                .monospacedDigit()
                                .foregroundStyle(
                                    delta > 0
                                        ? Theme.color(for: .high, scheme: scheme)
                                        : Theme.warning(scheme)
                                )
                        }
                    }
                    .lineLimit(1)
                }
            }
        }
        .padding(Theme.cardPadding)
        .card()
        .focusable(true)
        .focused($isChartFocused)
        .keyboardFocusRing(
            cornerRadius: Theme.cornerRadius,
            isFocusedOverride: isChartFocused,
            demoTarget: .accuracyTrendChart
        )
        .onMoveCommand { direction in
            switch direction {
            case .left:
                stepDay(by: -1)
            case .right:
                stepDay(by: 1)
            default:
                break
            }
        }
        .onExitCommand {
            hoveredDayIndex = nil
            pinnedDayIndex = nil
        }
        .onValueChange(of: metric) { _ in
            hoveredDayIndex = nil
            pinnedDayIndex = nil
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(accessibilitySummary(startLabel: startLabel, endLabel: endLabel))
        .accessibilityValue(scrubAccessibilityValue(activeDay: activeDay))
        .accessibilityHint("Use Left and Right arrows to inspect daily scores across models")
        .accessibilityAdjustableAction { direction in
            stepDay(by: direction == .increment ? 1 : -1)
        }
    }

    private func stepDay(by delta: Int) {
        guard !trend.days.isEmpty else { return }
        let lastIdx = trend.days.count - 1
        let current = activeDayIndex ?? (delta > 0 ? -1 : lastIdx + 1)
        pinnedDayIndex = min(max(current + delta, 0), lastIdx)
    }

    private func scrubAccessibilityValue(activeDay: Int?) -> String {
        guard let activeDay else { return "" }
        let rows = scrubRows(for: activeDay)
        let scores = rows.map { "\($0.shortName) \(Int($0.score.rounded()))" }.joined(separator: ", ")
        return "\(Self.dayLabel(activeDay)): \(scores)"
    }

    /// Fritsch–Carlson monotone cubic Hermite spline: passes cleanly through every daily point
    /// with organic curvature and zero vertical overshoot.
    private static func smoothMonotonePath(_ points: [CGPoint]) -> Path {
        var path = Path()
        guard let first = points.first else { return path }
        path.move(to: first)
        let n = points.count
        guard n > 2 else {
            for pt in points.dropFirst() { path.addLine(to: pt) }
            return path
        }
        var d = [CGFloat](repeating: 0, count: n - 1)
        for k in 0..<(n - 1) {
            let dx = points[k + 1].x - points[k].x
            d[k] = dx > 1e-6 ? (points[k + 1].y - points[k].y) / dx : 0
        }
        var m = [CGFloat](repeating: 0, count: n)
        m[0] = d[0]
        m[n - 1] = d[n - 2]
        for k in 1..<(n - 1) {
            m[k] = (d[k - 1] * d[k] <= 0) ? 0 : (d[k - 1] + d[k]) * 0.5
        }
        for k in 0..<(n - 1) {
            if abs(d[k]) < 1e-6 {
                m[k] = 0
                m[k + 1] = 0
            } else {
                let a = m[k] / d[k]
                let b = m[k + 1] / d[k]
                let r2 = a * a + b * b
                if r2 > 9 {
                    let tau = 3 / r2.squareRoot()
                    m[k] = tau * a * d[k]
                    m[k + 1] = tau * b * d[k]
                }
            }
        }
        for k in 0..<(n - 1) {
            let h = points[k + 1].x - points[k].x
            let cp1 = CGPoint(x: points[k].x + h / 3, y: points[k].y + m[k] * h / 3)
            let cp2 = CGPoint(x: points[k + 1].x - h / 3, y: points[k + 1].y - m[k + 1] * h / 3)
            path.addCurve(to: points[k + 1], control1: cp1, control2: cp2)
        }
        return path
    }

    private func accessibilitySummary(startLabel: String, endLabel: String) -> String {
        let base = "\(AccuracyLabels.title(of: metric)) accuracy history trend from \(startLabel) to \(endLabel) across \(UnitFormatter.plural(trend.days.count, "verified day"))."
        guard let leader = trend.series.first else { return base }
        let name = WeatherModel.named(leader.modelID)?.name ?? leader.modelID
        let score = Int(leader.latestScore.rounded())
        return "\(base) \(name) is latest at \(UnitFormatter.plural(score, "point"))."
    }

    private static let utcDayFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.dateFormat = "MMM d"
        formatter.locale = .autoupdatingCurrent
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        return formatter
    }()

    private static func dayLabel(_ utcDay: Int) -> String {
        let date = Date(timeIntervalSince1970: Double(utcDay) * 86_400)
        return utcDayFormatter.string(from: date)
    }

    private struct AccuracyTrendTooltip: View {
        let dateLabel: String
        let rows: [ScrubRow]
        let verticalLayout: ChartTooltipVerticalLayout

        @Environment(\.colorScheme) private var scheme
        @Environment(\.colorSchemeContrast) private var contrast
        @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
        @Environment(\.displayAccessibility) private var displayAccessibility

        private var effectiveContrast: ColorSchemeContrast {
            displayAccessibility?.resolvedContrast(contrast) ?? contrast
        }

        private var effectiveReduceTransparency: Bool {
            displayAccessibility?.reduceTransparency ?? reduceTransparency
        }

        var body: some View {
            let mutedInk: Color = effectiveContrast == .increased ? Color.primary.opacity(0.82) : Color.secondary
            let rowFont = CGFloat(min(verticalLayout.rowFontSize, 9.5))
            let headerFont = CGFloat(min(verticalLayout.headerFontSize, 10.0))
            let dotSize: CGFloat = rowFont <= 9.0 ? 5.5 : 6.0
            VStack(alignment: .leading, spacing: CGFloat(verticalLayout.rowSpacing)) {
                HStack(spacing: 4) {
                    Text(dateLabel)
                        .font(.system(size: headerFont, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                    Spacer(minLength: 4)
                    Text("pts")
                        .font(.system(size: max(rowFont - 0.5, 8.0), weight: .medium))
                        .foregroundStyle(mutedInk)
                }
                .padding(.bottom, CGFloat(verticalLayout.headerBottomPadding))

                ForEach(rows) { row in
                    HStack(spacing: 5) {
                        Circle()
                            .fill(row.color)
                            .frame(width: dotSize, height: dotSize)
                        Text(row.shortName)
                            .font(.system(size: rowFont, weight: .medium))
                            .foregroundStyle(mutedInk)
                            .lineLimit(1)
                        Spacer(minLength: 4)
                        Text("\(Int(row.score.rounded()))")
                            .font(.system(size: rowFont, weight: .semibold))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                    }
                }
            }
            .padding(.horizontal, 7)
            .padding(.vertical, CGFloat(verticalLayout.verticalPadding))
            .background(tooltipBackground)
            .overlay(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(
                        Theme.border(scheme, contrast: effectiveContrast),
                        lineWidth: effectiveContrast == .increased ? 1 : 0.5
                    )
            )
            .frame(maxHeight: CGFloat(verticalLayout.maxHeight), alignment: .top)
            .shadow(color: .black.opacity(scheme == .dark ? 0.35 : 0.14), radius: 8, y: 2)
            .allowsHitTesting(false)
        }

        @ViewBuilder
        private var tooltipBackground: some View {
            if effectiveReduceTransparency {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(Theme.cardFill(scheme, reduceTransparency: true))
            } else {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(.regularMaterial)
            }
        }
    }
}

/// Compact natural-width flow layout for the Accuracy trend legend so model readouts wrap cleanly
/// without sparse equal-width grid gaps.
private struct AccuracyLegendFlow: Layout {
    let horizontalSpacing: CGFloat
    let verticalSpacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        let rows = computeRows(maxWidth: maxWidth, subviews: subviews)
        let totalHeight = rows.reduce(CGFloat(0)) { $0 + $1.height }
            + CGFloat(max(rows.count - 1, 0)) * verticalSpacing
        let maxRowWidth = rows.map(\.width).max() ?? 0
        return CGSize(width: proposal.width ?? maxRowWidth, height: totalHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let rows = computeRows(maxWidth: bounds.width, subviews: subviews)
        var y = bounds.minY
        for row in rows {
            var x = bounds.minX
            for item in row.items {
                let itemY = y + (row.height - item.size.height) / 2
                subviews[item.index].place(
                    at: CGPoint(x: x, y: itemY),
                    anchor: .topLeading,
                    proposal: ProposedViewSize(item.size)
                )
                x += item.size.width + horizontalSpacing
            }
            y += row.height + verticalSpacing
        }
    }

    private struct RowItem {
        let index: Int
        let size: CGSize
    }

    private struct Row {
        var items: [RowItem] = []
        var width: CGFloat = 0
        var height: CGFloat = 0
    }

    private func computeRows(maxWidth: CGFloat, subviews: Subviews) -> [Row] {
        var rows: [Row] = []
        var current = Row()
        for (index, subview) in subviews.enumerated() {
            let size = subview.sizeThatFits(.unspecified)
            let needed = current.items.isEmpty ? size.width : current.width + horizontalSpacing + size.width
            if !current.items.isEmpty && needed > maxWidth {
                rows.append(current)
                current = Row(items: [RowItem(index: index, size: size)], width: size.width, height: size.height)
            } else {
                current.items.append(RowItem(index: index, size: size))
                current.width = needed
                current.height = max(current.height, size.height)
            }
        }
        if !current.items.isEmpty {
            rows.append(current)
        }
        return rows
    }
}
