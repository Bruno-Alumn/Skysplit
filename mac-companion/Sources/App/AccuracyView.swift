// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Which models were right lately for this city: what they said 6, 12 and 24 hours ahead, compared to what happened.
struct AccuracySection: View {
    @ObservedObject var store: WeatherStore

    @State private var metric = AccuracyMetric.overall
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        ScrollView(.vertical) {
            VStack(spacing: 10) {
                let report = store.accuracy ?? AccuracyReport()
                let canExport = !report.models.isEmpty || report.pendingCount > 0

                HStack(spacing: 8) {
                    SegmentedBar(items: AccuracyMetric.allCases, selection: $metric) {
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
                                .font(.system(size: 10.5, weight: .medium))
                            Text("Export")
                                .font(.system(size: 11, weight: .medium))
                        }
                        .foregroundStyle(canExport ? .primary : .secondary)
                        .padding(.horizontal, 9)
                        .frame(height: 26)
                        .background(
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .fill(Theme.innerWash(scheme))
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .strokeBorder(
                                    Theme.border(scheme, contrast: effectiveContrast),
                                    lineWidth: effectiveContrast == .increased ? 1 : 0.5
                                )
                        )
                        .contentShape(Rectangle())
                    }
                    .menuStyle(.borderlessButton)
                    .menuIndicator(.hidden)
                    .disabled(!canExport)
                    .opacity(canExport ? 1 : 0.45)
                    .fixedSize()
                    .help("Export per-city accuracy verification as CSV or JSON")
                    .accessibilityLabel("Export accuracy data as CSV or JSON")
                }

                let ranking = report.ranking(of: metric)
                if store.accuracy == nil && store.city != nil {
                    HStack(spacing: 8) {
                        ProgressView().controlSize(.small)
                        Text("Loading accuracy history…")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(12)
                    .card(cornerRadius: 12)
                } else if report.isLearning(metric) {
                    LearningCard(report: report, metric: metric, labels: store.timeLabels)
                } else {
                    LeaderCard(
                        report: report,
                        ranking: ranking,
                        metric: metric,
                        cityName: store.city?.name ?? "",
                        formatter: store.formatter
                    )
                }
                WeightedConsensusCard(
                    store: store,
                    rankedCount: ranking.filter { $0.rank != nil }.count
                )
                if store.isAccuracyMeshEnabled || store.accuracyMeshLastSyncedAt != nil {
                    AccuracyMeshStatusCard(store: store)
                }
                let trend = report.trend(of: metric)
                if trend.days.count >= 2, !trend.series.isEmpty {
                    AccuracyTrendCard(trend: trend, metric: metric)
                }
                Leaderboard(
                    ranking: ranking,
                    visibleModels: store.visibleModels,
                    metric: metric,
                    formatter: store.formatter
                )
                Text(Self.explanation)
                    .font(.system(size: 10))
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, Theme.margin)
            .padding(.top, 10)
            .padding(.bottom, Theme.margin)
        }
    }

    private static let explanation = "At each update, what every model says for 6, 12 and 24 hours later is saved on "
        + "your Mac and merged across your Tailscale devices without double-counting. Once that hour is over, it is "
        + "compared to what Open-Meteo has for it. As that partly comes from models too, small gaps don't mean much. "
        + "The score out of 100 is half temperature, 30% rain and 20% wind, over the last \(AccuracyEngine.windowInDays) days."
}

private struct AccuracyMeshStatusCard: View {
    @ObservedObject var store: WeatherStore
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let tint = store.accuracyMeshLastSyncedAt != nil
            ? Theme.color(for: .high, scheme: scheme)
            : Theme.accent(scheme)
        HStack(spacing: 8) {
            Image(systemName: "network")
                .font(.system(size: 11.5, weight: .semibold))
                .foregroundStyle(tint)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1.5) {
                Text("Tailscale Accuracy Mesh")
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundStyle(.primary)
                Text(detail)
                    .font(.system(size: 10))
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 4)
            Text(store.accuracyMeshLastSyncedAt != nil ? "Synced" : "Active")
                .font(.system(size: 9.5, weight: .semibold))
                .foregroundStyle(tint)
                .padding(.horizontal, 6.5)
                .padding(.vertical, 2)
                .background(Capsule().fill(tint.opacity(scheme == .dark ? 0.18 : 0.11)))
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .card(cornerRadius: 10)
        .accessibilityElement(children: .combine)
    }

    private var detail: String {
        if let syncedAt = store.accuracyMeshLastSyncedAt {
            let age = TailscaleSyncService.relativeAge(syncedAt, now: Date())
            let cityPart = store.accuracyMeshCityCount > 0
                ? " · \(store.accuracyMeshCityCount == 1 ? "1 city" : "\(store.accuracyMeshCityCount) cities")"
                : ""
            if let peer = store.accuracyMeshPeerName, !peer.isEmpty {
                return "Merged with \(peer) \(age)\(cityPart)"
            }
            return "Last mesh merge \(age)\(cityPart)"
        }
        return "Merging verified hours automatically with your Tailscale devices"
    }
}

// MARK: - Header

/// Shown until a first model was verified often enough to be ranked.
private struct LearningCard: View {
    let report: AccuracyReport
    let metric: AccuracyMetric
    let labels: TimeLabels

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let checks = min(report.checkCount(of: metric), AccuracyEngine.minSamples)
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Image(systemName: "hourglass")
                    .font(.system(size: 13.5, weight: .semibold))
                    .foregroundStyle(Theme.accent(scheme))
                Text(AccuracyLabels.learning(report, metric: metric))
                    .font(.system(size: 13.5, weight: .semibold))
                    .monospacedDigit()
                    .accessibilityAddTraits(.isHeader)
            }
            ProgressView(value: Double(checks), total: Double(AccuracyEngine.minSamples))
                .tint(Theme.accent(scheme))
                .accessibilityHidden(true)
            Text(detail)
                .font(.system(size: 11))
                .monospacedDigit()
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .card(cornerRadius: 12)
        .accessibilityElement(children: .combine)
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

/// The model that was right the most often, and how far ahead it is.
private struct LeaderCard: View {
    let report: AccuracyReport
    let ranking: [ModelRanking]
    let metric: AccuracyMetric
    let cityName: String
    let formatter: UnitFormatter

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        if let best = ranking.first(where: { $0.rank == 1 }) {
            let model = WeatherModel.named(best.modelID)
            let accent = model?.color(scheme) ?? Theme.accent(scheme)
            HStack(spacing: 12) {
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(accent)
                    .frame(width: 3.5)
                    .padding(.vertical, 2)
                VStack(alignment: .leading, spacing: 5) {
                    Text(cityName.isEmpty ? title : "\(title) in \(cityName)")
                        .textCase(.uppercase)
                        .font(.system(size: 9.5, weight: .semibold))
                        .tracking(0.8)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text(model?.name ?? best.modelID)
                            .font(.system(size: 20, weight: .semibold, design: .rounded))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.75)
                        Spacer(minLength: 4)
                        VStack(alignment: .trailing, spacing: 0) {
                            Text(AccuracyLabels.value(of: best.accuracy, metric: metric, formatter: formatter) ?? "–")
                                .font(.system(size: 22, weight: .semibold, design: .rounded))
                                .monospacedDigit()
                                .foregroundStyle(.primary)
                            Text(AccuracyLabels.unit(of: metric))
                                .font(.system(size: 9.5, weight: .medium))
                                .foregroundStyle(.secondary)
                        }
                        .fixedSize()
                    }
                    Text(standing(of: best))
                        .font(.system(size: 11, weight: .medium))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(12)
            .card(cornerRadius: 12)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)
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
        .padding(.horizontal, 10)
        .padding(.vertical, 2)
        .card()
    }
}

private struct LeaderboardRow: View {
    let model: ModelRanking
    let metric: AccuracyMetric
    let formatter: UnitFormatter

    @Environment(\.colorScheme) private var scheme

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
        return HStack(alignment: .top, spacing: 8) {
            Text("#\(rank)")
                .font(.system(size: 11, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(rank == 1 ? .primary : .secondary)
                .frame(width: 20, alignment: .leading)
                .padding(.top, 1)
            VStack(alignment: .leading, spacing: 4) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Circle().fill(color).frame(width: 8, height: 8)
                    Text(catalog?.shortName ?? model.modelID)
                        .font(.system(size: 12, weight: .medium))
                    Spacer(minLength: 4)
                    Text(AccuracyLabels.value(of: model.accuracy, metric: metric, formatter: formatter) ?? "–")
                        .font(.system(size: 12, weight: .semibold))
                        .monospacedDigit()
                }
                GeometryReader { proxy in
                    ZStack(alignment: .leading) {
                        Capsule().fill(Color.primary.opacity(0.08))
                        Capsule()
                            .fill(color)
                            .frame(width: max(proxy.size.width * (model.relativeScore ?? 0), 4))
                    }
                }
                .frame(height: 4)
                ForEach(notes, id: \.self) { note in
                    Text(note)
                        .font(.system(size: 10.5))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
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

    var body: some View {
        HStack(spacing: 8) {
            Text("–")
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(.secondary)
                .frame(width: 20, alignment: .leading)
            // Spaced as in the rows of the models that are ranked.
            HStack(spacing: 6) {
                Circle()
                    .strokeBorder(model?.color(scheme) ?? .secondary, lineWidth: 1.5)
                    .frame(width: 8, height: 8)
                Text(model?.shortName ?? id)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 4)
            Text("\(min(checks, AccuracyEngine.minSamples))/\(AccuracyEngine.minSamples) checks")
                .font(.system(size: 11))
                .monospacedDigit()
                .foregroundStyle(.secondary)
        }
        .padding(.vertical, 7)
        .help(model?.name ?? id)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(model?.name ?? id), waiting for ranking, \(min(checks, AccuracyEngine.minSamples)) of \(AccuracyEngine.minSamples) checks")
    }
}

// MARK: - Weighted Consensus & History Trend

private struct WeightedConsensusCard: View {
    @ObservedObject var store: WeatherStore
    let rankedCount: Int

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Weight consensus by accuracy")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.primary)
                    .accessibilityAddTraits(.isHeader)
                Text(subtitle)
                    .font(.system(size: 10.5))
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 8)
            Toggle("", isOn: $store.weightConsensusByAccuracy)
                .labelsHidden()
                .toggleStyle(.switch)
                .tint(Theme.accent(scheme))
                .controlSize(.small)
                .accessibilityLabel("Weight consensus by accuracy")
                .accessibilityHint(subtitle)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .card(cornerRadius: 10)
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

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var firstDay: Int { trend.days.first ?? 0 }
    private var lastDay: Int { trend.days.last ?? firstDay }
    private var spanDays: Int { max(lastDay - firstDay, 1) }

    private var domain: (min: Double, max: Double) {
        let scores = trend.series.flatMap { $0.points.map(\.score) }.filter(\.isFinite)
        let rawMin = min(max(scores.min() ?? 50, 0), 100)
        let rawMax = min(max(scores.max() ?? 100, 0), 100)
        let low = max(0, floor((rawMin - 5) / 5) * 5)
        let clampedLow = min(low, 90)
        let high = min(100, ceil((rawMax + 3) / 5) * 5)
        return (clampedLow, max(clampedLow + 10, high))
    }

    var body: some View {
        let bounds = domain
        let startLabel = Self.dayLabel(firstDay)
        let endLabel = Self.dayLabel(lastDay)
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("History trend")
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundStyle(.primary)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Text("\(startLabel) – \(endLabel)")
                    .font(.system(size: 10, weight: .medium))
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
            }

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
                .foregroundStyle(.secondary)
                .frame(width: 22)

                Canvas { context, size in
                    let padX: CGFloat = 4
                    let padY: CGFloat = 5
                    let w = max(size.width - padX * 2, 1)
                    let h = max(size.height - padY * 2, 1)
                    let scoreSpan = max(bounds.max - bounds.min, 1)

                    let guideColor = Theme.border(scheme, contrast: effectiveContrast)
                    for step in 0...2 {
                        let y = padY + h * CGFloat(step) / 2
                        var guide = Path()
                        guide.move(to: CGPoint(x: 0, y: y))
                        guide.addLine(to: CGPoint(x: size.width, y: y))
                        context.stroke(guide, with: .color(guideColor), lineWidth: 0.6)
                    }

                    for modelTrend in trend.series {
                        let color = WeatherModel.named(modelTrend.modelID)?.color(scheme) ?? .secondary
                        var path = Path()
                        var isDrawing = false
                        var validCount = 0
                        var lastPoint: CGPoint?
                        for pt in modelTrend.points {
                            guard pt.score.isFinite else {
                                isDrawing = false
                                continue
                            }
                            let x = padX + CGFloat(pt.day - firstDay) / CGFloat(spanDays) * w
                            let normY = min(max((pt.score - bounds.min) / scoreSpan, 0), 1)
                            let y = padY + (1 - CGFloat(normY)) * h
                            let point = CGPoint(x: x, y: y)
                            if !isDrawing {
                                path.move(to: point)
                                isDrawing = true
                            } else {
                                path.addLine(to: point)
                            }
                            validCount += 1
                            lastPoint = point
                        }
                        if validCount >= 2 {
                            context.stroke(
                                path,
                                with: .color(color),
                                style: StrokeStyle(lineWidth: 1.75, lineCap: .round, lineJoin: .round)
                            )
                        }
                        if let end = lastPoint {
                            let dot = CGRect(x: end.x - 2.3, y: end.y - 2.3, width: 4.6, height: 4.6)
                            context.fill(Path(ellipseIn: dot), with: .color(color))
                        }
                    }
                }
                .frame(height: 78)
            }

            LazyVGrid(
                columns: [GridItem(.adaptive(minimum: 84), alignment: .leading)],
                alignment: .leading,
                spacing: 4
            ) {
                ForEach(trend.series, id: \.modelID) { item in
                    let catalog = WeatherModel.named(item.modelID)
                    let dotColor = catalog?.color(scheme) ?? .secondary
                    HStack(spacing: 4) {
                        Circle().fill(dotColor).frame(width: 6, height: 6)
                        let scoreStr = item.latestScore.isFinite ? "\(Int(item.latestScore.rounded()))" : "–"
                        Text("\(catalog?.shortName ?? item.modelID) \(scoreStr)")
                            .font(.system(size: 10, weight: .medium))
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
        .padding(10)
        .card(cornerRadius: 10)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(accessibilitySummary(startLabel: startLabel, endLabel: endLabel))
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
}
