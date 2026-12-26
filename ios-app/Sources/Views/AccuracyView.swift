// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// 30-Day Local Model Accuracy leaderboard, trend sparkline, weighting toggle, and CSV/JSON export.
struct AccuracyView: View {
    @ObservedObject var store: IOSWeatherStore
    let isRegularWidth: Bool

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @State private var exportURL: URL?
    @State private var showExportSheet = false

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
                    if isRegularWidth {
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
            .padding(.horizontal, isRegularWidth ? 28 : IOSTheme.horizontalPadding)
            .padding(.top, 14)
            .padding(.bottom, 32)
        }
        .background(IOSTheme.background(scheme))
        .sheet(isPresented: $showExportSheet) {
            if let exportURL {
                IOSShareSheet(items: [exportURL])
            }
        }
    }

    // MARK: - Top Controls

    private var headerControls: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("30-Day Accuracy")
                        .font(.system(size: 20, weight: .semibold))
                        .accessibilityAddTraits(.isHeader)
                    if let city = store.city {
                        Text("\(city.name) · Verified against observations")
                            .font(.system(size: 12.5))
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer()
                Menu {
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
                        .font(.system(size: 13, weight: .medium))
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(Capsule().fill(IOSTheme.subtleFill(scheme)))
                }
                .disabled(store.accuracy.models.isEmpty)
            }

            IOSSegmentedBar(items: AccuracyMetric.allCases, selection: $store.accuracyMetric) {
                AccuracyLabels.title(of: $0)
            }

            Toggle(isOn: $store.weightConsensusByAccuracy) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Weight consensus by local accuracy")
                        .font(.system(size: 14, weight: .medium))
                    Text("Models verified more accurately here carry higher weight in the median.")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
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
        return HStack(spacing: 10) {
            Image(systemName: "network")
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(tint)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text("Tailscale Accuracy Mesh")
                    .font(.system(size: 13.5, weight: .semibold))
                    .foregroundStyle(.primary)
                Text(accuracyMeshDetail)
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 6)
            Text(store.accuracyMeshLastSyncedAt != nil ? "Synced" : "Active")
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(tint)
                .padding(.horizontal, 8)
                .padding(.vertical, 3)
                .background(Capsule().fill(tint.opacity(scheme == .dark ? 0.18 : 0.12)))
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
            HStack(spacing: 10) {
                Circle()
                    .fill(best.color(scheme))
                    .frame(width: 10, height: 10)
                VStack(alignment: .leading, spacing: 2) {
                    Text("\(best.name) leads in \(store.city?.name ?? "this area")")
                        .font(.system(size: 14, weight: .semibold))
                    Text("Ahead of \(runner.shortName) by \(UnitFormatter.fixed(leader.margin, 1)) pts (\(AccuracyLabels.unit(of: store.accuracyMetric)))")
                        .font(.system(size: 12.5))
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }
                Spacer()
            }
            .padding(12)
            .background(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(IOSTheme.elevated(scheme))
            )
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
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(.secondary)
                        .textCase(.uppercase)
                        .tracking(0.5)
                    Spacer()
                    Text("\(trend.days.count) days")
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }

                trendCanvas(trend)
                    .frame(height: 120)

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 12) {
                        ForEach(trend.series, id: \.modelID) { s in
                            if let model = WeatherModel.named(s.modelID) {
                                HStack(spacing: 4) {
                                    Circle()
                                        .fill(model.color(scheme))
                                        .frame(width: 6, height: 6)
                                    Text(model.shortName)
                                        .font(.system(size: 11.5, weight: .medium))
                                        .foregroundStyle(.secondary)
                                    Text(UnitFormatter.fixed(s.latestScore, 0))
                                        .font(.system(size: 11.5, weight: .semibold))
                                        .monospacedDigit()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private func trendCanvas(_ trend: AccuracyTrend) -> some View {
        let allDays = trend.days
        let minDay = allDays.min() ?? 0
        let maxDay = max(allDays.max() ?? 1, minDay + 1)
        let allScores = trend.series.flatMap { $0.points.map(\.score) }
        let lo = max(0, (allScores.min() ?? 50) - 5)
        let hi = min(100, (allScores.max() ?? 100) + 3)
        let span = max(hi - lo, 5)
        let ruleColor = IOSTheme.hairline(scheme, contrast: contrast)

        return Canvas { context, size in
            let plot = CGRect(x: 30, y: 8, width: max(size.width - 36, 10), height: max(size.height - 16, 10))
            func xPos(_ day: Int) -> CGFloat {
                plot.minX + CGFloat(Double(day - minDay) / Double(maxDay - minDay)) * plot.width
            }
            func yPos(_ score: Double) -> CGFloat {
                plot.maxY - CGFloat((score - lo) / span) * plot.height
            }

            for tick in [lo, (lo + hi) / 2, hi] {
                let y = yPos(tick)
                var line = Path()
                line.move(to: CGPoint(x: plot.minX, y: y))
                line.addLine(to: CGPoint(x: plot.maxX, y: y))
                context.stroke(line, with: .color(ruleColor), style: StrokeStyle(lineWidth: 0.5, dash: [2, 3]))

                let lbl = context.resolve(
                    Text(UnitFormatter.fixed(tick, 0))
                        .font(.system(size: 10).monospacedDigit())
                        .foregroundStyle(.secondary)
                )
                context.draw(lbl, at: CGPoint(x: plot.minX - 5, y: y), anchor: .trailing)
            }

            for series in trend.series where series.points.count >= 2 {
                guard let model = WeatherModel.named(series.modelID) else { continue }
                var path = Path()
                for (idx, pt) in series.points.enumerated() {
                    let p = CGPoint(x: xPos(pt.day), y: yPos(pt.score))
                    if idx == 0 { path.move(to: p) } else { path.addLine(to: p) }
                }
                context.stroke(
                    path,
                    with: .color(model.color(scheme)),
                    style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round)
                )
            }
        }
    }

    // MARK: - Ranked Leaderboard

    private var leaderboardSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Model Leaderboard")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                    .tracking(0.5)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Text(AccuracyLabels.unit(of: store.accuracyMetric))
                    .font(.system(size: 11.5))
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

        return VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 10) {
                Text(item.rank.map { "#\($0)" } ?? "·")
                    .font(.system(size: 13, weight: .semibold))
                    .monospacedDigit()
                    .foregroundStyle(item.rank == 1 ? IOSTheme.accent(scheme) : .secondary)
                    .frame(width: 26, alignment: .leading)

                Circle()
                    .fill(model.color(scheme))
                    .frame(width: 8, height: 8)

                VStack(alignment: .leading, spacing: 1) {
                    Text(model.name)
                        .font(.system(size: 14.5, weight: .semibold))
                        .foregroundStyle(.primary)
                    Text(AccuracyLabels.checks(item.sampleCount))
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }

                Spacer()

                if let valueText, item.rank != nil {
                    Text(valueText)
                        .font(.system(size: 16, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                } else {
                    Text("Learning")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.secondary)
                }
            }

            if let rel = item.relativeScore {
                GeometryReader { geo in
                    ZStack(alignment: .leading) {
                        Capsule()
                            .fill(IOSTheme.subtleFill(scheme))
                            .frame(height: 4)
                        Capsule()
                            .fill(model.color(scheme))
                            .frame(width: max(6, geo.size.width * CGFloat(rel)), height: 4)
                    }
                }
                .frame(height: 4)
                .padding(.leading, 36)
            }

            if !tendencies.isEmpty || leads != nil {
                VStack(alignment: .leading, spacing: 2) {
                    if let first = tendencies.first {
                        Text(AccuracyLabels.note(for: first, formatter: store.formatter))
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                    }
                    if let leads {
                        Text(leads)
                            .font(.system(size: 11.5))
                            .monospacedDigit()
                            .foregroundStyle(.tertiary)
                    }
                }
                .padding(.leading, 36)
            }
        }
        .padding(.vertical, 12)
    }

    private var learningState: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(AccuracyLabels.learning(store.accuracy, metric: store.accuracyMetric))
                .font(.system(size: 15, weight: .semibold))
            Text("Skysplit snapshots each model's +6h, +12h, and +24h forecasts locally and grades them once observations arrive. Rankings unlock after \(AccuracyEngine.minSamples) verified checks.")
                .font(.system(size: 13.5))
                .foregroundStyle(.secondary)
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
