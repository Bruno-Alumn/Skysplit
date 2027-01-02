// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// 30-Day Local Model Accuracy leaderboard, smoothed trend chart with clean 60/80/100 scale,
/// wrapped legend reconciled with ranked scores, weighting toggle, quiet mesh footnote, and CSV/JSON export.
struct AccuracyView: View {
    @ObservedObject var store: IOSWeatherStore
    let isRegularWidth: Bool
    var hasBottomTabBar: Bool = true
    var demoScrollTarget: String? = nil

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .footnote) private var scaledRankWidth: CGFloat = 26
    @ScaledMetric(relativeTo: .headline) private var scaledScoreWidth: CGFloat = 54
    @ScaledMetric(relativeTo: .caption2) private var scaledLeadColWidth: CGFloat = 62
    @ScaledMetric(relativeTo: .subheadline) private var rawLeaderboardDotSize: CGFloat = 8.0
    @ScaledMetric(relativeTo: .subheadline) private var rawLeaderboardHCDotSize: CGFloat = 9.0
    @ScaledMetric(relativeTo: .subheadline) private var rawLeaderboardDotGap: CGFloat = 9.0
    private struct ExportSheetItem: Identifiable {
        let id = UUID()
        let url: URL
    }

    @State private var exportSheetItem: ExportSheetItem?

    private var leaderboardDotSize: CGFloat {
        contrast == .increased
            ? min(max(rawLeaderboardHCDotSize, 9.0), 17.5)
            : min(max(rawLeaderboardDotSize, 8.0), 16.0)
    }

    private var leaderboardDotGap: CGFloat {
        min(max(rawLeaderboardDotGap, 8.0), 14.0)
    }
    @State private var containerWidth: CGFloat = 0
    @State private var hasAppliedDemoScroll = false

    private var effectiveWidth: CGFloat {
        containerWidth > 0 ? containerWidth : (isRegularWidth ? 760 : 390)
    }

    private var useTwoColumns: Bool {
        let minWidth: CGFloat = dynamicTypeSize >= .xxxLarge ? 780 : 680
        return effectiveWidth >= minWidth && !dynamicTypeSize.isAccessibilitySize
    }

    private var rankings: [ModelRanking] {
        store.accuracy.ranking(of: store.accuracyMetric)
    }

    /// Reconciled headline score lookup keyed by `modelID` for ranked models (`>= minSamples`).
    private var headlineScores: [String: String] {
        var map: [String: String] = [:]
        for item in rankings where item.rank != nil && item.sampleCount >= AccuracyEngine.minSamples {
            if let score = item.score, score.isFinite {
                map[item.modelID] = UnitFormatter.fixed(score, 0)
            }
        }
        return map
    }

    /// Ranked trend series only (never shows unranked `Learning` models).
    private var rankedTrend: AccuracyTrend {
        let scores = headlineScores
        return store.accuracyTrend.ordered(by: rankings.map(\.modelID).filter { scores[$0] != nil })
    }

    var body: some View {
        ScrollViewReader { proxy in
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
                                    trendSection(chartHeight: 204)
                                    HairlineDivider()
                                    weightingToggleRow
                                    if store.isAccuracyMeshEnabled || store.accuracyMeshLastSyncedAt != nil {
                                        accuracyMeshFootnote
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)

                                leaderboardSection
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .id("leaderboard")
                            }
                        } else {
                            leaderCallout
                            trendSection(
                                chartHeight: dynamicTypeSize.isAccessibilitySize
                                    ? 196
                                    : (rankedTrend.series.count >= 6 ? 184 : 162)
                            )
                                .id("trend")
                            HairlineDivider()
                            leaderboardSection
                                .id("leaderboard")
                            HairlineDivider()
                            weightingToggleRow
                            if store.isAccuracyMeshEnabled || store.accuracyMeshLastSyncedAt != nil {
                                accuracyMeshFootnote
                            }
                        }
                    }
                }
                .padding(.horizontal, useTwoColumns ? 28 : (isRegularWidth ? 24 : IOSTheme.horizontalPadding))
                .padding(.top, 12)
                .padding(.bottom, hasBottomTabBar ? 84 : 36)
            }
            .softBottomScrollEdge()
            .measureWidth($containerWidth)
            .background(IOSTheme.background(scheme))
            .onAppear {
                applyDemoScrollIfNeeded(proxy: proxy)
            }
            .sheet(item: $exportSheetItem) { item in
                IOSShareSheet(items: [item.url])
            }
        }
    }

    private func applyDemoScrollIfNeeded(proxy: ScrollViewProxy) {
        guard !hasAppliedDemoScroll, let target = demoScrollTarget, !target.isEmpty else { return }
        hasAppliedDemoScroll = true
        DispatchQueue.main.async {
            proxy.scrollTo(target, anchor: .top)
        }
    }

    // MARK: - Top Controls

    private var headerControls: some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let titleBlock = VStack(alignment: .leading, spacing: 2) {
            Text("30-Day Accuracy")
                .font(.title3.weight(.semibold))
                .accessibilityAddTraits(.isHeader)
            if let city = store.city {
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline, spacing: 4) {
                        Text(city.name)
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                        Text("·")
                            .accessibilityHidden(true)
                        Text("Verified against observations")
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                    }
                    VStack(alignment: .leading, spacing: 1) {
                        Text(city.name)
                            .fixedSize(horizontal: false, vertical: true)
                        Text("Verified against observations")
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .font(.footnote)
                .foregroundStyle(secondaryInk)
            }
        }

        let accent = IOSTheme.accent(scheme, contrast: contrast)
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
                .font(.footnote.weight(.semibold))
                .foregroundStyle(accent)
                .padding(.horizontal, contrast == .increased ? 10 : 4)
                .padding(.vertical, contrast == .increased ? 6 : 0)
                .background(
                    Capsule()
                        .fill(contrast == .increased ? IOSTheme.subtleFill(scheme, contrast: contrast) : Color.clear)
                )
                .overlay(
                    Capsule()
                        .strokeBorder(
                            contrast == .increased ? IOSTheme.controlBorder(scheme, contrast: contrast) : Color.clear,
                            lineWidth: 1
                        )
                )
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .fixedSize(horizontal: true, vertical: false)
        .tint(accent)
        .disabled(store.accuracy.models.isEmpty)
        .opacity(store.accuracy.models.isEmpty ? 0.45 : 1.0)
        .accessibilityLabel("Export accuracy data as CSV or JSON")

        return VStack(alignment: .leading, spacing: 12) {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 6) {
                    titleBlock
                    exportMenu
                }
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .center, spacing: 10) {
                        titleBlock
                        Spacer(minLength: 8)
                        exportMenu
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        titleBlock
                        exportMenu
                    }
                }
            }

            IOSSegmentedBar(items: AccuracyMetric.allCases, selection: $store.accuracyMetric) {
                AccuracyLabels.title(of: $0)
            }
            .frame(maxWidth: useTwoColumns ? 420 : .infinity, alignment: .leading)
        }
    }

    private var weightingToggleRow: some View {
        Toggle(isOn: $store.weightConsensusByAccuracy) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Weight consensus by local accuracy")
                    .font(.subheadline.weight(.medium))
                Text("Models verified more accurately here carry higher weight in the median.")
                    .font(.caption)
                    .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .tint(IOSTheme.accent(scheme, contrast: contrast))
        .contrastAwareToggleStyle()
    }

    // MARK: - Quiet 1-Line Mesh Metadata Footnote

    private var accuracyMeshFootnote: some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        return HStack(alignment: .firstTextBaseline, spacing: 6) {
            Image(systemName: "network")
                .font(.caption)
                .foregroundStyle(secondaryInk)
                .accessibilityHidden(true)
            Text(accuracyMeshFootnoteText)
                .font(.caption)
                .foregroundStyle(secondaryInk)
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
    }

    private var accuracyMeshFootnoteText: String {
        if let syncedAt = store.accuracyMeshLastSyncedAt {
            let age = IOSTailscaleSyncService.relativeAge(syncedAt, now: Date())
            let cityPart = store.accuracyMeshCityCount > 0
                ? " · \(store.accuracyMeshCityCount == 1 ? "1 city" : "\(store.accuracyMeshCityCount) cities")"
                : ""
            if let peer = store.accuracyMeshPeerName, !peer.isEmpty {
                return "Accuracy mesh · Merged with \(peer) \(age)\(cityPart)"
            }
            return "Accuracy mesh · Merged \(age)\(cityPart)"
        }
        return "Accuracy mesh active across your Tailscale devices."
    }

    // MARK: - Leader Callout

    @ViewBuilder
    private var leaderCallout: some View {
        if let leader = store.accuracy.leader(of: store.accuracyMetric),
           let best = WeatherModel.named(leader.modelID),
           let runner = WeatherModel.named(leader.runnerUpID) {
            VStack(alignment: .leading, spacing: 2) {
                Text("\(best.name) leads in \(store.city?.name ?? "this area")")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
                // Whole points, like the scores below.
                Text("\(UnitFormatter.fixed(leader.margin, 0))\u{00A0}points ahead of \(runner.shortName)")
                    .font(.caption)
                    .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
                    .monospacedDigit()
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.vertical, 2)
            .accessibilityElement(children: .combine)
        }
    }

    // MARK: - 30-Day Interactive Trend Chart (Monotone Splines + Touch-to-Scrub Tooltip)

    @ViewBuilder
    private func trendSection(chartHeight: CGFloat) -> some View {
        let trend = rankedTrend
        if trend.days.count >= 2, trend.series.contains(where: { $0.points.count >= 2 }) {
            AccuracyTrendChartView(
                trend: trend,
                metric: store.accuracyMetric,
                cityID: store.city?.id,
                headlineScores: headlineScores,
                chartHeight: chartHeight,
                demoScrubIndex: store.demoAccuracyScrubIndex
            )
        }
    }

    // MARK: - Ranked Leaderboard

    private var leaderboardSection: some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let titleView = Text("Model Leaderboard")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(secondaryInk)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)
        let unitView = Text(AccuracyLabels.unit(of: store.accuracyMetric))
            .font(.caption)
            .foregroundStyle(secondaryInk)

        return VStack(alignment: .leading, spacing: 10) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    titleView
                        .fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    unitView
                        .fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 2) {
                    titleView
                    unitView
                }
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
        let valueText = AccuracyLabels.value(of: item.accuracy, metric: store.accuracyMetric, formatter: store.formatter)?.nonBreakingWeatherUnits
        let tendencies = item.accuracy.tendencies(of: store.accuracyMetric)
        let leads = AccuracyLabels.leads(of: item.accuracy)
        let leadItems = item.accuracy.leads.compactMap { lead -> (hours: Int, score: String)? in
            guard let score = lead.score, score.isFinite else { return nil }
            return (lead.leadHours, UnitFormatter.fixed(score, 0))
        }
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let stackLeaderboardRow = dynamicTypeSize >= .xxxLarge
        let rankColWidth = min(scaledRankWidth, 38)
        let scoreColWidth = min(scaledScoreWidth, 88)
        let dotSize = leaderboardDotSize
        let dotGap = leaderboardDotGap

        let scoreView = Group {
            if let valueText, item.rank != nil {
                Text(valueText)
                    .font(.headline.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
                    .frame(minWidth: stackLeaderboardRow ? nil : scoreColWidth, alignment: .trailing)
            } else {
                Text("Learning")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(secondaryInk)
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
                    .frame(minWidth: stackLeaderboardRow ? nil : scoreColWidth, alignment: .trailing)
            }
        }

        return VStack(alignment: .leading, spacing: 6) {
            if stackLeaderboardRow {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(alignment: .center, spacing: dotGap) {
                        Text(item.rank.map { "#\($0)" } ?? "–")
                            .font(.subheadline.weight(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(item.rank == 1 ? IOSTheme.accent(scheme, contrast: contrast) : secondaryInk)
                            .fixedSize(horizontal: true, vertical: false)
                        Circle()
                            .fill(model.color(scheme))
                            .frame(width: dotSize, height: dotSize)
                            .accessibilityHidden(true)
                        Text(model.name)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    let checksText = Text(AccuracyLabels.checks(item.sampleCount))
                        .font(.caption)
                        .foregroundStyle(secondaryInk)
                        .monospacedDigit()

                    ViewThatFits(in: .horizontal) {
                        HStack(alignment: .firstTextBaseline, spacing: 8) {
                            checksText
                                .fixedSize(horizontal: true, vertical: false)
                            Spacer(minLength: 8)
                            scoreView
                        }

                        VStack(alignment: .leading, spacing: 2) {
                            scoreView
                            checksText
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }
            } else {
                HStack(spacing: 10) {
                    Text(item.rank.map { "#\($0)" } ?? "–")
                        .font(.footnote.weight(.semibold))
                        .monospacedDigit()
                        .foregroundStyle(item.rank == 1 ? IOSTheme.accent(scheme, contrast: contrast) : secondaryInk)
                        .frame(width: rankColWidth, alignment: .leading)

                    Circle()
                        .fill(model.color(scheme))
                        .frame(width: dotSize, height: dotSize)
                        .accessibilityHidden(true)

                    VStack(alignment: .leading, spacing: 1) {
                        Text(model.name)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                            .fixedSize(horizontal: false, vertical: true)
                        Text(AccuracyLabels.checks(item.sampleCount))
                            .font(.caption)
                            .foregroundStyle(secondaryInk)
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
                            .fill(IOSTheme.subtleFill(scheme, contrast: contrast))
                            .overlay(
                                Capsule()
                                    .strokeBorder(contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : Color.clear, lineWidth: 0.75)
                            )
                            .frame(height: 4)
                        Capsule()
                            .fill(model.color(scheme))
                            .frame(width: max(6, geo.size.width * CGFloat(clampedRel)), height: 4)
                    }
                }
                .frame(height: 4)
                .padding(.leading, stackLeaderboardRow ? 0 : rankColWidth + 10)
                .accessibilityHidden(true)
            }

            if !tendencies.isEmpty || leadItems.count >= 2 {
                VStack(alignment: .leading, spacing: 3) {
                    if let first = tendencies.first {
                        Text(AccuracyLabels.note(for: first, formatter: store.formatter).nonBreakingWeatherUnits)
                            .font(.caption)
                            .monospacedDigit()
                            .foregroundStyle(secondaryInk)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if leadItems.count >= 2 {
                        leadHorizonsRow(leadItems, secondaryInk: secondaryInk)
                    }
                }
                .padding(.leading, stackLeaderboardRow ? 0 : rankColWidth + 10)
            }
        }
        .padding(.vertical, 11)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(leaderboardRowAccessibilityLabel(
            model: model,
            item: item,
            valueText: valueText,
            tendencyNote: tendencies.first.map { AccuracyLabels.note(for: $0, formatter: store.formatter) },
            leads: leads
        ))
    }

    @ViewBuilder
    private func leadHorizonsRow(_ items: [(hours: Int, score: String)], secondaryInk: Color) -> some View {
        let leadWidth = min(scaledLeadColWidth, 84)
        if dynamicTypeSize.isAccessibilitySize {
            WrappingFlowLayout(horizontalSpacing: 12, verticalSpacing: 4) {
                ForEach(items, id: \.hours) { entry in
                    HStack(spacing: 4) {
                        Text("+\(entry.hours)\u{00A0}h")
                            .font(.caption2)
                            .foregroundStyle(secondaryInk)
                        Text(entry.score)
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.primary)
                    }
                    .monospacedDigit()
                    .fixedSize(horizontal: true, vertical: false)
                }
            }
        } else {
            HStack(spacing: 10) {
                ForEach(items, id: \.hours) { entry in
                    HStack(spacing: 4) {
                        Text("+\(entry.hours)\u{00A0}h")
                            .font(.caption2)
                            .foregroundStyle(secondaryInk)
                        Text(entry.score)
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.primary)
                    }
                    .monospacedDigit()
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
                    .frame(minWidth: leadWidth, alignment: .leading)
                }
            }
        }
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
        let checks = min(store.accuracy.checkCount(of: store.accuracyMetric), AccuracyEngine.minSamples)
        let progress = Double(checks) / Double(max(AccuracyEngine.minSamples, 1))
        let partialRankings = rankings.filter { $0.sampleCount > 0 }
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)

        return VStack(alignment: .leading, spacing: 0) {
            HairlineDivider()

            VStack(alignment: .leading, spacing: 12) {
                let learningTitle = Text("Learning accuracy")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                    .accessibilityAddTraits(.isHeader)
                let checksBadge = Text("\(checks)/\(AccuracyEngine.minSamples) checks")
                    .font(.footnote.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(checks > 0 ? accent : secondaryInk)

                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        learningTitle.fixedSize(horizontal: true, vertical: false)
                        Spacer(minLength: 8)
                        checksBadge.fixedSize(horizontal: true, vertical: false)
                    }

                    VStack(alignment: .leading, spacing: 4) {
                        learningTitle.fixedSize(horizontal: false, vertical: true)
                        checksBadge.fixedSize(horizontal: false, vertical: true)
                    }
                }

                GeometryReader { geo in
                    ZStack(alignment: .leading) {
                        Capsule()
                            .fill(IOSTheme.subtleFill(scheme, contrast: contrast))
                            .overlay(
                                Capsule()
                                    .strokeBorder(
                                        contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast) : Color.clear,
                                        lineWidth: 0.75
                                    )
                            )
                            .frame(height: 4)
                        if progress > 0 {
                            Capsule()
                                .fill(accent)
                                .frame(width: max(8, geo.size.width * CGFloat(min(max(progress, 0), 1))), height: 4)
                        }
                    }
                }
                .frame(height: 4)
                .accessibilityHidden(true)

                Text("Forecasts at +6\u{00A0}h, +12\u{00A0}h, and +24\u{00A0}h are graded locally once observations arrive. Rankings unlock after \(AccuracyEngine.minSamples) verified checks.")
                    .font(.footnote)
                    .monospacedDigit()
                    .foregroundStyle(secondaryInk)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.vertical, 16)
            .accessibilityElement(children: .combine)
            .accessibilityLabel("\(AccuracyLabels.learning(store.accuracy, metric: store.accuracyMetric)). Forecasts at 6, 12, and 24 hours are graded locally once observations arrive. Rankings unlock after \(AccuracyEngine.minSamples) verified checks.")

            if !partialRankings.isEmpty {
                HairlineDivider()
                VStack(alignment: .leading, spacing: 0) {
                    Text("Collecting Observations")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(secondaryInk)
                        .textCase(.uppercase)
                        .tracking(0.5)
                        .padding(.top, 14)
                        .padding(.bottom, 6)
                        .accessibilityAddTraits(.isHeader)

                    ForEach(Array(partialRankings.enumerated()), id: \.element.modelID) { idx, item in
                        if let model = WeatherModel.named(item.modelID) {
                            let dotSize = leaderboardDotSize
                            let dotGap = leaderboardDotGap
                            let modelLead = HStack(alignment: .center, spacing: dotGap) {
                                Circle()
                                    .fill(model.color(scheme))
                                    .frame(width: dotSize, height: dotSize)
                                    .accessibilityHidden(true)
                                Text(model.name)
                                    .font(.subheadline.weight(.medium))
                                    .foregroundStyle(.primary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            let countText = Text("\(min(item.sampleCount, AccuracyEngine.minSamples))/\(AccuracyEngine.minSamples)")
                                .font(.footnote.weight(.medium))
                                .monospacedDigit()
                                .foregroundStyle(secondaryInk)

                            ViewThatFits(in: .horizontal) {
                                HStack(spacing: 10) {
                                    modelLead.fixedSize(horizontal: true, vertical: false)
                                    Spacer(minLength: 8)
                                    countText.fixedSize(horizontal: true, vertical: false)
                                }

                                VStack(alignment: .leading, spacing: 4) {
                                    modelLead
                                    countText.padding(.leading, dotSize + dotGap)
                                }
                            }
                            .padding(.vertical, 11)
                            .accessibilityElement(children: .combine)
                            .accessibilityLabel("\(model.name), \(item.sampleCount) of \(AccuracyEngine.minSamples) checks")

                            if idx < partialRankings.count - 1 {
                                HairlineDivider()
                            }
                        }
                    }
                }
            }

            if store.isAccuracyMeshEnabled || store.accuracyMeshLastSyncedAt != nil {
                HairlineDivider()
                accuracyMeshFootnote
                    .padding(.top, 14)
            }
        }
    }

    private func triggerExport(_ format: AccuracyExportFormat) {
        if let exported = store.exportAccuracy(format: format) {
            exportSheetItem = ExportSheetItem(url: exported.url)
        }
    }
}

/// Interactive 30-day accuracy trend instrument matching macOS parity:
/// Fritsch–Carlson monotone cubic splines, vertical hairline scrub rule, haloed curve markers,
/// clamped floating tabular tooltip, and crisp touch-to-scrub / tap-to-dismiss gestures.
private struct AccuracyTrendChartView: View {
    private enum ScrubAxis {
        case horizontal
        case vertical
    }

    let trend: AccuracyTrend
    let metric: AccuracyMetric
    let cityID: Int?
    let headlineScores: [String: String]
    let chartHeight: CGFloat
    var demoScrubIndex: Int? = nil

    @State private var draggedDayIndex: Int?
    @State private var pinnedDayIndex: Int?
    @State private var dismissedDemoScrub = false
    @State private var scrubAxis: ScrubAxis?

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @ScaledMetric(relativeTo: .caption2) private var scaledAxisFontSize: CGFloat = 10.5
    @ScaledMetric(relativeTo: .caption) private var rawLegendDotSize: CGFloat = 6.5
    @ScaledMetric(relativeTo: .caption) private var rawLegendHCDotSize: CGFloat = 7.5
    @ScaledMetric(relativeTo: .caption) private var rawLegendDotGap: CGFloat = 5.0
    @ScaledMetric(relativeTo: .caption) private var rawLegendItemSpacing: CGFloat = 4.5
    @ScaledMetric(relativeTo: .caption) private var rawLegendHorizontalSpacing: CGFloat = 12.0
    @ScaledMetric(relativeTo: .caption) private var rawLegendVerticalSpacing: CGFloat = 6.0

    private static let tooltipPreferredWidth: CGFloat = 142

    private var axisFontSize: CGFloat {
        min(max(scaledAxisFontSize, 10.5), 14.5)
    }

    private var plotLeadingInset: CGFloat {
        ceil(axisFontSize * 3.1) + 6
    }

    private var plotTrailingInset: CGFloat { 8 }
    private var plotTopInset: CGFloat { 8 }
    private var plotBottomInset: CGFloat { ceil(axisFontSize * 1.9) + 6 }

    private static let utcDayFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "MMM d"
        f.locale = .autoupdatingCurrent
        f.timeZone = TimeZone(secondsFromGMT: 0)
        return f
    }()

    private var firstDay: Int { trend.days.first ?? 0 }
    private var lastDay: Int { trend.days.last ?? firstDay }
    private var spanDays: Int { max(lastDay - firstDay, 1) }

    private var resolvedDemoIndex: Int? {
        guard !dismissedDemoScrub, let idx = demoScrubIndex, !trend.days.isEmpty else { return nil }
        return min(max(idx, 0), trend.days.count - 1)
    }

    private var activeDayIndex: Int? {
        let raw = draggedDayIndex ?? pinnedDayIndex ?? resolvedDemoIndex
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
        if Int((high - low).rounded()) % 20 != 0 {
            if high <= 90 {
                high += 10
            } else if low >= 10 {
                low -= 10
            }
        }
        return (low, max(low + 20, high))
    }

    private func plotRect(for size: CGSize) -> CGRect {
        CGRect(
            x: plotLeadingInset,
            y: plotTopInset,
            width: max(size.width - plotLeadingInset - plotTrailingInset, 1),
            height: max(size.height - plotTopInset - plotBottomInset, 1)
        )
    }

    private func xPosition(for day: Int, in plot: CGRect) -> CGFloat {
        let norm = min(max(Double(day - firstDay) / Double(spanDays), 0), 1)
        return plot.minX + CGFloat(norm) * plot.width
    }

    private func yPosition(for score: Double, bounds: (min: Double, max: Double), in plot: CGRect) -> CGFloat {
        let span = max(bounds.max - bounds.min, 1)
        let norm = min(max((score - bounds.min) / span, 0), 1)
        return plot.maxY - CGFloat(norm) * plot.height
    }

    private func nearestDayIndex(at x: CGFloat, in plot: CGRect) -> Int? {
        guard !trend.days.isEmpty, plot.width > 1 else { return nil }
        let fraction = min(max((x - plot.minX) / plot.width, 0), 1)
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

    private static func dayLabel(_ utcDay: Int) -> String {
        utcDayFormatter.string(from: Date(timeIntervalSince1970: Double(utcDay) * 86_400))
    }

    var body: some View {
        let bounds = domain
        let yTicks: [Double] = [bounds.min, (bounds.min + bounds.max) / 2, bounds.max]
        let startLabel = Self.dayLabel(firstDay)
        let midDay = firstDay + spanDays / 2
        let midLabel = Self.dayLabel(midDay)
        let endLabel = Self.dayLabel(lastDay)
        let activeIdx = activeDayIndex
        let activeDay = activeIdx.map { trend.days[$0] }
        let gridLineColor: Color = {
            if contrast == .increased {
                return scheme == .dark ? Color.white.opacity(0.46) : Color.black.opacity(0.38)
            }
            return scheme == .dark ? Color.white.opacity(0.18) : Color.black.opacity(0.13)
        }()
        let baselineColor: Color = {
            if contrast == .increased {
                return scheme == .dark ? Color.white.opacity(0.60) : Color.black.opacity(0.52)
            }
            return scheme == .dark ? Color.white.opacity(0.26) : Color.black.opacity(0.20)
        }()
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let tickFontSize = axisFontSize

        let trendTitle = Text("Score Trend")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(secondaryInk)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)

        let trendDateView = Group {
            if let activeDay {
                let accent = IOSTheme.accent(scheme, contrast: contrast)
                Button {
                    draggedDayIndex = nil
                    pinnedDayIndex = nil
                    dismissedDemoScrub = true
                } label: {
                    HStack(spacing: 4) {
                        Text(Self.dayLabel(activeDay))
                        Image(systemName: "xmark")
                            .font(.caption2.weight(.bold))
                            .accessibilityHidden(true)
                    }
                    .font(.caption.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(accent)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Scrubbed date \(Self.dayLabel(activeDay)), tap to clear")
            } else {
                Text("\(startLabel) – \(endLabel)")
                    .font(.caption)
                    .foregroundStyle(secondaryInk)
                    .monospacedDigit()
            }
        }

        VStack(alignment: .leading, spacing: 10) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    trendTitle
                        .fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    trendDateView
                        .fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 2) {
                    trendTitle
                    trendDateView
                }
            }

            GeometryReader { proxy in
                let size = proxy.size
                let plot = plotRect(for: size)
                let clampedTooltipW = CGFloat(ChartLayout.tooltipWidth(
                    preferred: Double(Self.tooltipPreferredWidth),
                    containerWidth: Double(plot.width)
                ))

                ZStack(alignment: .topLeading) {
                    Canvas { context, canvasSize in
                        guard canvasSize.width > 44, canvasSize.height > 32 else { return }
                        let canvasPlot = plotRect(for: canvasSize)

                        // Horizontal gridlines (crisp solid baseline + sharp dashed upper rules) & Y ticks
                        for (tickIdx, tick) in yTicks.enumerated() {
                            let y = yPosition(for: tick, bounds: bounds, in: canvasPlot)
                            var line = Path()
                            line.move(to: CGPoint(x: canvasPlot.minX, y: y))
                            line.addLine(to: CGPoint(x: canvasPlot.maxX, y: y))
                            if tickIdx == 0 {
                                context.stroke(
                                    line,
                                    with: .color(baselineColor),
                                    style: StrokeStyle(lineWidth: contrast == .increased ? 1.25 : 0.75)
                                )
                            } else {
                                context.stroke(
                                    line,
                                    with: .color(gridLineColor),
                                    style: StrokeStyle(
                                        lineWidth: contrast == .increased ? 1.0 : 0.75,
                                        dash: [3, 3]
                                    )
                                )
                            }

                            let lbl = context.resolve(
                                Text("\(Int(tick.rounded()))")
                                    .font(.system(size: tickFontSize, weight: contrast == .increased ? .medium : .regular).monospacedDigit())
                                    .foregroundStyle(secondaryInk)
                            )
                            context.draw(lbl, at: CGPoint(x: canvasPlot.minX - 6, y: y), anchor: .trailing)
                        }

                        // Monotone cubic Hermite splines per ranked model
                        let curveWidth: CGFloat = contrast == .increased ? 2.25 : 1.9
                        for series in trend.series where !series.points.isEmpty {
                            guard let model = WeatherModel.named(series.modelID) else { continue }
                            let color = model.color(scheme)
                            var run: [CGPoint] = []
                            var lastPoint: CGPoint?
                            func flushRun() {
                                defer { run.removeAll(keepingCapacity: true) }
                                guard !run.isEmpty else { return }
                                if run.count == 1, let pt = run.first {
                                    context.fill(
                                        Path(ellipseIn: CGRect(x: pt.x - 2.4, y: pt.y - 2.4, width: 4.8, height: 4.8)),
                                        with: .color(color)
                                    )
                                    return
                                }
                                let path = Self.smoothMonotonePath(run)
                                context.stroke(
                                    path,
                                    with: .color(color),
                                    style: StrokeStyle(lineWidth: curveWidth, lineCap: .round, lineJoin: .round)
                                )
                            }

                            for pt in series.points {
                                if pt.score.isFinite {
                                    let point = CGPoint(
                                        x: xPosition(for: pt.day, in: canvasPlot),
                                        y: yPosition(for: pt.score, bounds: bounds, in: canvasPlot)
                                    )
                                    run.append(point)
                                    lastPoint = point
                                } else {
                                    flushRun()
                                }
                            }
                            flushRun()

                            if activeDay == nil, let end = lastPoint {
                                let r: CGFloat = contrast == .increased ? 2.7 : 2.3
                                let dot = CGRect(x: end.x - r, y: end.y - r, width: r * 2, height: r * 2)
                                context.fill(Path(ellipseIn: dot), with: .color(color))
                            }
                        }

                        // Active scrub hairline rule + haloed markers on each ranked model curve
                        if let activeDay {
                            let ruleX = xPosition(for: activeDay, in: canvasPlot)
                            var rule = Path()
                            rule.move(to: CGPoint(x: ruleX, y: canvasPlot.minY))
                            rule.addLine(to: CGPoint(x: ruleX, y: canvasPlot.maxY))
                            context.stroke(
                                rule,
                                with: .color(.primary.opacity(contrast == .increased ? 0.85 : 0.56)),
                                lineWidth: contrast == .increased ? 1.25 : 1.0
                            )

                            let halo = IOSTheme.canvasHalo(scheme)
                            for series in trend.series {
                                guard let pt = series.points.first(where: { $0.day == activeDay }),
                                      pt.score.isFinite,
                                      let model = WeatherModel.named(series.modelID)
                                else { continue }
                                let y = yPosition(for: pt.score, bounds: bounds, in: canvasPlot)
                                let r: CGFloat = 3.5
                                let dot = Path(ellipseIn: CGRect(x: ruleX - r, y: y - r, width: r * 2, height: r * 2))
                                context.fill(dot, with: .color(model.color(scheme)))
                                context.stroke(dot, with: .color(halo), lineWidth: 1.2)
                            }
                        }

                        // X-axis start, midpoint (when roomy), & end dates
                        let dateY = canvasPlot.maxY + max(11, tickFontSize * 0.95)
                        let xAxisFont = Font.system(size: tickFontSize, weight: contrast == .increased ? .medium : .regular).monospacedDigit()
                        let startResolved = context.resolve(
                            Text(startLabel)
                                .font(xAxisFont)
                                .foregroundStyle(secondaryInk)
                        )
                        let endResolved = context.resolve(
                            Text(endLabel)
                                .font(xAxisFont)
                                .foregroundStyle(secondaryInk)
                        )
                        context.draw(startResolved, at: CGPoint(x: canvasPlot.minX, y: dateY), anchor: .leading)
                        if canvasPlot.width >= 210 && spanDays >= 4 && midLabel != startLabel && midLabel != endLabel {
                            let midResolved = context.resolve(
                                Text(midLabel)
                                    .font(xAxisFont)
                                    .foregroundStyle(secondaryInk)
                            )
                            context.draw(midResolved, at: CGPoint(x: canvasPlot.midX, y: dateY), anchor: .center)
                        }
                        context.draw(endResolved, at: CGPoint(x: canvasPlot.maxX, y: dateY), anchor: .trailing)
                    }

                    // Clamped floating tabular tooltip inside plot bounds (never clipped on iPhone or iPad)
                    if let activeDay {
                        let rows = scrubRows(for: activeDay)
                        if !rows.isEmpty {
                            let ruleX = xPosition(for: activeDay, in: plot)
                            let localTipX = CGFloat(ChartLayout.tooltipX(
                                anchorX: Double(ruleX - plot.minX),
                                plotMidX: Double(plot.width / 2),
                                containerWidth: Double(plot.width),
                                tooltipWidth: Double(clampedTooltipW),
                                gap: 10
                            ))
                            AccuracyTrendTooltip(
                                dateLabel: Self.dayLabel(activeDay),
                                rows: rows,
                                maxHeight: max(plot.height - 2, 88),
                                reduceTransparency: reduceTransparency
                            )
                            .frame(width: clampedTooltipW)
                            .offset(x: plot.minX + localTipX, y: max(plot.minY - 2, 0))
                        }
                    }
                }
                .environment(\.layoutDirection, .leftToRight)
                .contentShape(Rectangle())
                .simultaneousGesture(
                    DragGesture(minimumDistance: 10)
                        .onChanged { value in
                            let dx = abs(value.translation.width)
                            let dy = abs(value.translation.height)
                            if scrubAxis == nil, max(dx, dy) >= 8 {
                                scrubAxis = dx > dy * 1.15 ? .horizontal : .vertical
                            }
                            if scrubAxis == .horizontal {
                                let next = nearestDayIndex(at: value.location.x, in: plot)
                                if draggedDayIndex != next {
                                    draggedDayIndex = next
                                }
                            }
                        }
                        .onEnded { value in
                            if scrubAxis == .horizontal, let nearest = nearestDayIndex(at: value.location.x, in: plot) {
                                pinnedDayIndex = nearest
                                dismissedDemoScrub = true
                            }
                            draggedDayIndex = nil
                            scrubAxis = nil
                        }
                )
                .simultaneousGesture(
                    SpatialTapGesture(count: 1)
                        .onEnded { value in
                            if let nearest = nearestDayIndex(at: value.location.x, in: plot) {
                                let previousActive = pinnedDayIndex ?? resolvedDemoIndex
                                pinnedDayIndex = previousActive == nearest ? nil : nearest
                                dismissedDemoScrub = true
                            }
                        }
                )
                .onDisappear {
                    scrubAxis = nil
                }
            }
            .frame(height: chartHeight)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(accessibilitySummary(startLabel: startLabel, endLabel: endLabel))
            .accessibilityValue(scrubAccessibilityValue(activeDay: activeDay))
            .accessibilityHint("Swipe up or down to inspect daily scores across models.")
            .accessibilityAdjustableAction { direction in
                guard !trend.days.isEmpty else { return }
                let lastIdx = trend.days.count - 1
                let current = activeDayIndex ?? (direction == .increment ? -1 : lastIdx + 1)
                pinnedDayIndex = min(max(current + (direction == .increment ? 1 : -1), 0), lastIdx)
                dismissedDemoScrub = true
            }

            // Wrapping legend with @ScaledMetric dots & spacing matching Pass #26 ModelsView parity
            let legendDotSize = contrast == .increased
                ? min(max(rawLegendHCDotSize, 7.5), 15.5)
                : min(max(rawLegendDotSize, 6.5), 14.0)
            let legendDotGap = min(max(rawLegendDotGap, 5.0), 11.0)
            let legendItemSpacing = min(max(rawLegendItemSpacing, 4.5), 10.0)
            let legendHSpacing = min(max(rawLegendHorizontalSpacing, 12.0), 24.0)
            let legendVSpacing = min(max(rawLegendVerticalSpacing, 6.0), 12.0)

            WrappingFlowLayout(horizontalSpacing: legendHSpacing, verticalSpacing: legendVSpacing) {
                ForEach(trend.series, id: \.modelID) { s in
                    if let model = WeatherModel.named(s.modelID) {
                        let reconciledScore = headlineScores[s.modelID] ?? UnitFormatter.fixed(s.latestScore, 0)
                        HStack(alignment: .center, spacing: legendItemSpacing) {
                            HStack(alignment: .center, spacing: legendDotGap) {
                                Circle()
                                    .fill(model.color(scheme))
                                    .frame(width: legendDotSize, height: legendDotSize)
                                    .accessibilityHidden(true)
                                Text(model.shortName)
                                    .font(.caption.weight(.medium))
                                    .foregroundStyle(secondaryInk)
                                    .fixedSize(horizontal: true, vertical: false)
                            }
                            Text(reconciledScore)
                                .font(.caption.weight(.semibold))
                                .monospacedDigit()
                                .foregroundStyle(.primary)
                                .fixedSize(horizontal: true, vertical: false)
                            if let delta = s.deltaPoints, delta.isFinite, abs(delta) >= 0.5 {
                                let rounded = Int(abs(delta).rounded())
                                Text(delta > 0 ? "+\(rounded)" : "−\(rounded)")
                                    .font(.caption2.weight(.semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(
                                        delta > 0
                                            ? IOSTheme.color(for: .high, scheme: scheme)
                                            : IOSTheme.warning(scheme, contrast: contrast)
                                    )
                                    .fixedSize(horizontal: true, vertical: false)
                            }
                        }
                        .accessibilityElement(children: .combine)
                    }
                }
            }
        }
        .onChange(of: metric) { _, _ in
            draggedDayIndex = nil
            pinnedDayIndex = nil
        }
        .onChange(of: cityID) { _, _ in
            draggedDayIndex = nil
            pinnedDayIndex = nil
            dismissedDemoScrub = false
        }
    }

    private func accessibilitySummary(startLabel: String, endLabel: String) -> String {
        let latest = trend.series.prefix(5).compactMap { series -> String? in
            guard let model = WeatherModel.named(series.modelID) else { return nil }
            let score = headlineScores[series.modelID] ?? UnitFormatter.fixed(series.latestScore, 0)
            return "\(model.name) \(score)"
        }
        let detail = latest.isEmpty ? "" : ". 30-day scores: \(latest.joined(separator: ", "))"
        return "\(AccuracyLabels.title(of: metric)) accuracy score trend from \(startLabel) to \(endLabel) over \(trend.days.count) days\(detail)."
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

    private struct AccuracyTrendTooltip: View {
        let dateLabel: String
        let rows: [ScrubRow]
        let maxHeight: CGFloat
        let reduceTransparency: Bool

        @Environment(\.colorScheme) private var scheme
        @Environment(\.effectiveContrast) private var contrast

        var body: some View {
            let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
            let compact = rows.count >= 6 || maxHeight < 132
            let rowFontSize: CGFloat = compact ? 9.5 : 10.5
            let headerFontSize: CGFloat = compact ? 10 : 11
            let dotSize: CGFloat = compact ? 5 : 6
            VStack(alignment: .leading, spacing: compact ? 1.0 : (rows.count > 4 ? 1.5 : 2.5)) {
                HStack(spacing: 4) {
                    Text(dateLabel)
                        .font(.system(size: headerFontSize, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    Text("pts")
                        .font(.system(size: compact ? 8.5 : 9.5, weight: .medium))
                        .foregroundStyle(secondaryInk)
                }
                .padding(.bottom, compact ? 0.5 : 1)

                ForEach(rows) { row in
                    HStack(spacing: 5) {
                        Circle()
                            .fill(row.color)
                            .frame(width: dotSize, height: dotSize)
                        Text(row.shortName)
                            .font(.system(size: rowFontSize, weight: .medium))
                            .foregroundStyle(secondaryInk)
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                        Spacer(minLength: 4)
                        Text("\(Int(row.score.rounded()))")
                            .font(.system(size: rowFontSize, weight: .semibold))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                    }
                }
            }
            .padding(.horizontal, 8)
            .padding(.vertical, compact ? 4.5 : 6)
            .frame(maxHeight: maxHeight, alignment: .top)
            .clipped()
            .background(tooltipBackground)
            .overlay(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(
                        contrast == .increased
                            ? IOSTheme.controlBorder(scheme, contrast: contrast)
                            : IOSTheme.hairline(scheme, contrast: contrast),
                        lineWidth: contrast == .increased ? 1 : 0.5
                    )
            )
            .shadow(color: .black.opacity(scheme == .dark ? 0.42 : 0.14), radius: 8, y: 2)
            .allowsHitTesting(false)
        }

        @ViewBuilder
        private var tooltipBackground: some View {
            if reduceTransparency || contrast == .increased {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(IOSTheme.elevated(scheme, contrast: contrast))
            } else {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(.regularMaterial)
            }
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
