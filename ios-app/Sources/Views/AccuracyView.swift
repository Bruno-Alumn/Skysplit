// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// 30-Day Local Model Accuracy leaderboard, trend sparkline, weighting toggle, and CSV/JSON export.
struct AccuracyView: View {
    @ObservedObject var store: IOSWeatherStore
    let isRegularWidth: Bool

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var exportURL: URL?
    @State private var showExportSheet = false
    @State private var containerWidth: CGFloat = 0

    private var effectiveWidth: CGFloat {
        containerWidth > 0 ? containerWidth : (isRegularWidth ? 760 : 390)
    }

    private var useTwoColumns: Bool {
        effectiveWidth >= 700 && !dynamicTypeSize.isAccessibilitySize
    }

    private var rankings: [ModelRanking] {
        store.accuracy.ranking(of: store.accuracyMetric)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: IOSTheme.sectionSpacing) {
                headerControls

                if store.accuracy.isLearning(store.accuracyMetric) {
                    learningState
                } else {
                    if useTwoColumns {
                        HStack(alignment: .top, spacing: 28) {
                            VStack(alignment: .leading, spacing: 18) {
                                leaderCallout
                                trendSection
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)

                            leaderboardSection
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                    } else {
                        leaderCallout
                        trendSection
                        HairlineDivider()
                        leaderboardSection
                    }
                }
            }
            .padding(.horizontal, useTwoColumns ? 28 : IOSTheme.horizontalPadding)
            .padding(.top, 14)
            .padding(.bottom, 32)
        }
        .measureWidth($containerWidth)
        .background(IOSTheme.background(scheme))
        .sheet(isPresented: $showExportSheet) {
            if let exportURL {
                IOSShareSheet(items: [exportURL])
            }
        }
    }

    // MARK: - Top Controls

    private var headerControls: some View {
        let titleBlock = VStack(alignment: .leading, spacing: 2) {
            Text("30-Day Accuracy")
                .font(.title3.weight(.semibold))
                .accessibilityAddTraits(.isHeader)
            if let city = store.city {
                Text("\(city.name) · Verified against observations")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }

        let exportMenu = Menu {
            Button {
                triggerExport(.csv)
            } label: {
                Label("Export CSV", systemImage: "tablecells")
            }
            Button {
                triggerExport(.json)
            } label: {
                Label("Export JSON", systemImage: "curlybraces")
            }
        } label: {
            Label("Export", systemImage: "square.and.arrow.up")
                .font(.footnote.weight(.medium))
                .padding(.horizontal, 12)
                .padding(.vertical, 7)
                .background(Capsule().fill(IOSTheme.subtleFill(scheme)))
        }
        .disabled(store.accuracy.models.isEmpty)
        .accessibilityLabel("Export accuracy data as CSV or JSON")

        return VStack(alignment: .leading, spacing: 14) {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 8) {
                    titleBlock
                    exportMenu
                }
            } else {
                HStack {
                    titleBlock
                    Spacer()
                    exportMenu
                }
            }

            IOSSegmentedBar(items: AccuracyMetric.allCases, selection: $store.accuracyMetric) {
                AccuracyLabels.title(of: $0)
            }

            Toggle(isOn: $store.weightConsensusByAccuracy) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Weight consensus by local accuracy")
                        .font(.subheadline.weight(.medium))
                    Text("Models verified more accurately here carry higher weight in the median.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .tint(IOSTheme.accent(scheme))

            if store.isAccuracyMeshEnabled || store.accuracyMeshLastSyncedAt != nil {
                accuracyMeshStatusBadge
            }
        }
    }

    // MARK: - Tailscale Accuracy Mesh Badge

    private var accuracyMeshStatusBadge: some View {
        let tint = store.accuracyMeshLastSyncedAt != nil
            ? IOSTheme.color(for: .high, scheme: scheme)
            : IOSTheme.accent(scheme)
        let statusPill = Text(store.accuracyMeshLastSyncedAt != nil ? "Synced" : "Active")
            .font(.caption2.weight(.semibold))
            .foregroundStyle(tint)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(Capsule().fill(tint.opacity(scheme == .dark ? 0.18 : 0.12)))

        return Group {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 8) {
                        Image(systemName: "network")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(tint)
                            .accessibilityHidden(true)
                        Text("Tailscale Accuracy Mesh")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                    }
                    Text(accuracyMeshDetail)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    statusPill
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            } else {
                HStack(spacing: 10) {
                    Image(systemName: "network")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(tint)
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Tailscale Accuracy Mesh")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                        Text(accuracyMeshDetail)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 6)
                    statusPill
                }
            }
        }
        .padding(12)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(IOSTheme.elevated(scheme))
        )
        .accessibilityElement(children: .combine)
    }

    private var accuracyMeshDetail: String {
        if let syncedAt = store.accuracyMeshLastSyncedAt {
            let age = IOSTailscaleSyncService.relativeAge(syncedAt, now: Date())
            let cityPart = store.accuracyMeshCityCount > 0
                ? " · \(store.accuracyMeshCityCount == 1 ? "1 city" : "\(store.accuracyMeshCityCount) cities")"
                : ""
            if let peer = store.accuracyMeshPeerName, !peer.isEmpty {
                return "Merged with \(peer) \(age)\(cityPart)"
            }
            return "Last mesh merge \(age)\(cityPart)"
        }
        return "Merging verified hours automatically across your Tailscale devices without double-counting."
    }

    // MARK: - Leader Callout

    @ViewBuilder
    private var leaderCallout: some View {
        if let leader = store.accuracy.leader(of: store.accuracyMetric),
           let best = WeatherModel.named(leader.modelID),
           let runner = WeatherModel.named(leader.runnerUpID) {
            HStack(alignment: .top, spacing: 10) {
                Circle()
                    .fill(best.color(scheme))
                    .frame(width: 10, height: 10)
                    .padding(.top, 5)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text("\(best.name) leads in \(store.city?.name ?? "this area")")
                        .font(.subheadline.weight(.semibold))
                        .fixedSize(horizontal: false, vertical: true)
                    Text("Ahead of \(runner.shortName) by \(UnitFormatter.fixed(leader.margin, 1)) pts (\(AccuracyLabels.unit(of: store.accuracyMetric)))")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
            }
            .padding(12)
            .background(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(IOSTheme.elevated(scheme))
            )
            .accessibilityElement(children: .combine)
        }
    }

    // MARK: - 30-Day Trend Sparkline

    @ViewBuilder
    private var trendSection: some View {
        let trend = store.accuracyTrend
        if trend.series.contains(where: { $0.points.count >= 2 }) {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("Score Trend")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(.secondary)
                        .textCase(.uppercase)
                        .tracking(0.5)
                        .accessibilityAddTraits(.isHeader)
                    Spacer()
                    Text("\(trend.days.count) days")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }

                trendCanvas(trend)
                    .frame(height: 120)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(trendAccessibilitySummary(trend))

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 12) {
                        ForEach(trend.series, id: \.modelID) { s in
                            if let model = WeatherModel.named(s.modelID) {
                                HStack(spacing: 4) {
                                    Circle()
                                        .fill(model.color(scheme))
                                        .frame(width: 6, height: 6)
                                        .accessibilityHidden(true)
                                    Text(model.shortName)
                                        .font(.caption.weight(.medium))
                                        .foregroundStyle(.secondary)
                                        .fixedSize(horizontal: true, vertical: false)
                                    Text(UnitFormatter.fixed(s.latestScore, 0))
                                        .font(.caption.weight(.semibold))
                                        .monospacedDigit()
                                        .fixedSize(horizontal: true, vertical: false)
                                }
                                .accessibilityElement(children: .combine)
                            }
                        }
                    }
                }
            }
        }
    }

    private func trendAccessibilitySummary(_ trend: AccuracyTrend) -> String {
        let latest = trend.series.prefix(4).compactMap { series -> String? in
            guard let model = WeatherModel.named(series.modelID) else { return nil }
            return "\(model.name) \(UnitFormatter.fixed(series.latestScore, 0))"
        }
        let detail = latest.isEmpty ? "" : ". Latest scores: \(latest.joined(separator: ", "))"
        return "Accuracy score trend over \(trend.days.count) days for \(AccuracyLabels.title(of: store.accuracyMetric))\(detail)."
    }

    private func trendCanvas(_ trend: AccuracyTrend) -> some View {
        let allDays = trend.days
        let minDay = allDays.min() ?? 0
        let maxDay = max(allDays.max() ?? 1, minDay + 1)
        let allScores = trend.series.flatMap { $0.points.map(\.score) }.filter(\.isFinite)
        let lo = max(0, (allScores.min() ?? 50) - 5)
        let hi = min(100, (allScores.max() ?? 100) + 3)
        let span = max(hi - lo, 5)
        let ruleColor = IOSTheme.hairline(scheme, contrast: contrast)

        return Canvas { context, size in
            guard size.width > 44, size.height > 20 else { return }
            let plot = CGRect(x: 34, y: 8, width: size.width - 40, height: size.height - 16)
            func xPos(_ day: Int) -> CGFloat {
                let norm = min(max(Double(day - minDay) / Double(maxDay - minDay), 0), 1)
                return plot.minX + CGFloat(norm) * plot.width
            }
            func yPos(_ score: Double) -> CGFloat {
                let norm = min(max((score - lo) / span, 0), 1)
                return plot.maxY - CGFloat(norm) * plot.height
            }

            for tick in [lo, (lo + hi) / 2, hi] {
                let y = yPos(tick)
                var line = Path()
                line.move(to: CGPoint(x: plot.minX, y: y))
                line.addLine(to: CGPoint(x: plot.maxX, y: y))
                context.stroke(line, with: .color(ruleColor), style: StrokeStyle(lineWidth: contrast == .increased ? 0.75 : 0.5, dash: [2, 3]))

                let lbl = context.resolve(
                    Text(UnitFormatter.fixed(tick, 0))
                        .font(.system(size: 10).monospacedDigit())
                        .foregroundStyle(.secondary)
                )
                context.draw(lbl, at: CGPoint(x: plot.minX - 5, y: y), anchor: .trailing)
            }

            for series in trend.series where !series.points.isEmpty {
                guard let model = WeatherModel.named(series.modelID) else { continue }
                let color = model.color(scheme)
                var run: [CGPoint] = []
                func flushRun() {
                    defer { run.removeAll(keepingCapacity: true) }
                    guard !run.isEmpty else { return }
                    if run.count == 1, let pt = run.first {
                        context.fill(
                            Path(ellipseIn: CGRect(x: pt.x - 2.5, y: pt.y - 2.5, width: 5, height: 5)),
                            with: .color(color)
                        )
                        return
                    }
                    var path = Path()
                    path.move(to: run[0])
                    for p in run.dropFirst() { path.addLine(to: p) }
                    context.stroke(
                        path,
                        with: .color(color),
                        style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round)
                    )
                }

                for pt in series.points {
                    if pt.score.isFinite {
                        run.append(CGPoint(x: xPos(pt.day), y: yPos(pt.score)))
                    } else {
                        flushRun()
                    }
                }
                flushRun()
            }
        }
        .environment(\.layoutDirection, .leftToRight)
    }

    // MARK: - Ranked Leaderboard

    private var leaderboardSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Model Leaderboard")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                    .tracking(0.5)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Text(AccuracyLabels.unit(of: store.accuracyMetric))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            VStack(spacing: 0) {
                ForEach(Array(rankings.enumerated()), id: \.element.modelID) { idx, item in
                    if let model = WeatherModel.named(item.modelID) {
                        leaderboardRow(model: model, item: item)
                        if idx < rankings.count - 1 {
                            HairlineDivider()
                        }
                    }
                }
            }
        }
    }

    private func leaderboardRow(model: WeatherModel, item: ModelRanking) -> some View {
        let valueText = AccuracyLabels.value(of: item.accuracy, metric: store.accuracyMetric, formatter: store.formatter)
        let tendencies = item.accuracy.tendencies(of: store.accuracyMetric)
        let leads = AccuracyLabels.leads(of: item.accuracy)

        let scoreView = Group {
            if let valueText, item.rank != nil {
                Text(valueText)
                    .font(.headline.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
            } else {
                Text("Learning")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(.secondary)
            }
        }

        return VStack(alignment: .leading, spacing: 6) {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 8) {
                        Text(item.rank.map { "#\($0)" } ?? "·")
                            .font(.subheadline.weight(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(item.rank == 1 ? IOSTheme.accent(scheme) : .secondary)
                        Circle()
                            .fill(model.color(scheme))
                            .frame(width: 8, height: 8)
                        Text(model.name)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                    }
                    HStack {
                        Text(AccuracyLabels.checks(item.sampleCount))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .monospacedDigit()
                        Spacer()
                        scoreView
                    }
                }
            } else {
                HStack(spacing: 10) {
                    Text(item.rank.map { "#\($0)" } ?? "·")
                        .font(.footnote.weight(.semibold))
                        .monospacedDigit()
                        .foregroundStyle(item.rank == 1 ? IOSTheme.accent(scheme) : .secondary)
                        .frame(minWidth: 26, alignment: .leading)

                    Circle()
                        .fill(model.color(scheme))
                        .frame(width: 8, height: 8)

                    VStack(alignment: .leading, spacing: 1) {
                        Text(model.name)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                        Text(AccuracyLabels.checks(item.sampleCount))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .monospacedDigit()
                    }

                    Spacer(minLength: 6)

                    scoreView
                }
            }

            if let rel = item.relativeScore {
                GeometryReader { geo in
                    let clampedRel = min(max(rel, 0), 1)
                    ZStack(alignment: .leading) {
                        Capsule()
                            .fill(IOSTheme.subtleFill(scheme))
                            .frame(height: 4)
                        Capsule()
                            .fill(model.color(scheme))
                            .frame(width: max(6, geo.size.width * CGFloat(clampedRel)), height: 4)
                    }
                }
                .frame(height: 4)
                .padding(.leading, dynamicTypeSize.isAccessibilitySize ? 0 : 36)
                .accessibilityHidden(true)
            }

            if !tendencies.isEmpty || leads != nil {
                VStack(alignment: .leading, spacing: 2) {
                    if let first = tendencies.first {
                        Text(AccuracyLabels.note(for: first, formatter: store.formatter))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if let leads {
                        Text(leads)
                            .font(.caption2)
                            .monospacedDigit()
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.leading, dynamicTypeSize.isAccessibilitySize ? 0 : 36)
            }
        }
        .padding(.vertical, 12)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(leaderboardRowAccessibilityLabel(
            model: model,
            item: item,
            valueText: valueText,
            tendencyNote: tendencies.first.map { AccuracyLabels.note(for: $0, formatter: store.formatter) },
            leads: leads
        ))
    }

    private func leaderboardRowAccessibilityLabel(
        model: WeatherModel,
        item: ModelRanking,
        valueText: String?,
        tendencyNote: String?,
        leads: String?
    ) -> String {
        var parts: [String] = []
        if let rank = item.rank {
            parts.append("Rank \(rank)")
        }
        parts.append(model.name)
        if let valueText, item.rank != nil {
            parts.append(valueText)
        } else {
            parts.append("learning")
        }
        parts.append(AccuracyLabels.checks(item.sampleCount))
        if let tendencyNote {
            parts.append(tendencyNote)
        }
        if let leads {
            parts.append(leads)
        }
        return parts.joined(separator: ", ")
    }

    private var learningState: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(AccuracyLabels.learning(store.accuracy, metric: store.accuracyMetric))
                .font(.subheadline.weight(.semibold))
            Text("Skysplit snapshots each model's +6h, +12h, and +24h forecasts locally and grades them once observations arrive. Rankings unlock after \(AccuracyEngine.minSamples) verified checks.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(IOSTheme.elevated(scheme))
        )
    }

    private func triggerExport(_ format: AccuracyExportFormat) {
        if let exported = store.exportAccuracy(format: format) {
            exportURL = exported.url
            showExportSheet = true
        }
    }
}

/// Native UIActivityViewController bridge for exporting CSV/JSON files and forecast text.
struct IOSShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}
