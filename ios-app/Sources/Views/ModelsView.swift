// SPDX-License-Identifier: LGPL-3.0-only
import CoreText
import SwiftUI
import UIKit

/// Primary Models screen: consensus hero readout, wrapping model chips, metric switcher,
/// custom Canvas chart with temporal anchors, hairline insights, 24h rain & 7-day outlook,
/// hourly matrix, and full-width atmosphere/solar on iPad.
struct ModelsView: View {
    @ObservedObject var store: IOSWeatherStore
    let isRegularWidth: Bool
    var hasBottomTabBar: Bool = true
    var showDetailLocationHeader: Bool = false
    var demoScrollTarget: String? = nil
    var demoExpandAdvisories: Bool = false
    var onOpenAEMETSettings: () -> Void = {}
    var onOpenCities: () -> Void = {}
    var onEditOutdoorLimits: () -> Void = {}

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .subheadline) private var rawInsightIconSize: CGFloat = 15
    @ScaledMetric(relativeTo: .subheadline) private var rawInsightIconSpacing: CGFloat = 10
    @ScaledMetric(relativeTo: .footnote) private var rawInsightScopeSize: CGFloat = 13

    @State private var containerWidth: CGFloat = 0
    @State private var hasAppliedDemoScroll = false

    private var effectiveWidth: CGFloat {
        containerWidth > 0 ? containerWidth : (isRegularWidth ? 760 : 390)
    }

    private var useTwoColumns: Bool {
        let minWidth: CGFloat = dynamicTypeSize >= .xxxLarge ? 780 : 680
        return effectiveWidth >= minWidth && !dynamicTypeSize.isAccessibilitySize
    }

    private var useHorizontalInsights: Bool {
        effectiveWidth >= 560 && !dynamicTypeSize.isAccessibilitySize
    }

    private var stackHero: Bool {
        effectiveWidth < 340 || dynamicTypeSize >= .xxxLarge
    }

    private var chartHorizonLabel: String {
        if let idx = store.selectedDayIndex, store.days.indices.contains(idx) {
            return idx == 0 ? "Today" : (idx == 1 ? "Tomorrow" : store.timeLabels.weekday(store.days[idx].start))
        }
        return "\(IOSWeatherStore.horizonHours)\u{00A0}h"
    }

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: useTwoColumns ? IOSTheme.sectionSpacing : 18) {
                    if showDetailLocationHeader, let city = store.city {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(city.name)
                                .font(.largeTitle.weight(.bold))
                                .foregroundStyle(.primary)
                                .fixedSize(horizontal: false, vertical: true)
                                .dynamicTypeSize(...DynamicTypeSize.accessibility2)
                            if !city.subtitle.isEmpty {
                                Text(city.subtitle)
                                    .font(.subheadline)
                                    .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
                                    .fixedSize(horizontal: false, vertical: true)
                                    .dynamicTypeSize(...DynamicTypeSize.accessibility1)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.top, 2)
                        .accessibilityElement(children: .combine)
                        .accessibilityAddTraits(.isHeader)
                    }

                    if let summary = store.summary, let chartComparison = store.activeChartComparison {
                        if let staleSince = store.staleSince {
                            // The toolbar already says when the phone is offline.
                            Text("\(store.refreshFailed && !store.isOffline ? "Couldn't refresh · " : "")Updated \(store.localTimeLabels.time(staleSince))")
                                .font(.subheadline)
                                .monospacedDigit()
                                .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
                                .fixedSize(horizontal: false, vertical: true)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }

                        if !store.advisories.isEmpty {
                            SevereAdvisoryBanner(
                                advisories: store.advisories,
                                timeLabels: store.timeLabels,
                                initialExpanded: demoExpandAdvisories,
                                onJumpToHour: { hour in
                                    store.showHour(hour)
                                }
                            )
                        }

                        ModelsHeroHeaderView(
                            store: store,
                            scrubber: store.scrubber,
                            summary: summary,
                            chartComparison: chartComparison,
                            useTwoColumns: useTwoColumns,
                            stackHero: stackHero
                        )

                        VStack(alignment: .leading, spacing: 0) {
                            ModelChipsBar(
                                store: store,
                                scrubber: store.scrubber,
                                onOpenAEMETSettings: onOpenAEMETSettings
                            )

                            if store.needsAEMETKeyForCurrentCity {
                                aemetInlineNotice(isInvalidKey: false)
                            } else if store.hasInvalidAEMETKeyForCurrentCity {
                                aemetInlineNotice(isInvalidKey: true)
                            }
                        }
                        .id("chips")

                        VStack(alignment: .leading, spacing: 12) {
                            metricHeaderRow

                            MultiModelChartView(
                                comparison: chartComparison,
                                daylight: store.activeChartDaylight,
                                metric: store.metric,
                                formatter: store.formatter,
                                labels: store.timeLabels,
                                horizonLabel: chartHorizonLabel,
                                chartHeight: useTwoColumns ? 264 : 222,
                                scrubber: store.scrubber
                            )
                        }
                        .id("chart")

                        insightsStrip
                            .id("insights")

                        if useTwoColumns {
                            HStack(alignment: .top, spacing: 28) {
                                DaysAheadAndRainView(store: store)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .id("days")
                                HourlyMatrixView(
                                    comparison: chartComparison,
                                    metric: store.metric,
                                    stepHours: $store.stepHours,
                                    formatter: store.formatter,
                                    labels: store.timeLabels,
                                    timeZone: store.timeZone,
                                    scrubber: store.scrubber
                                )
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .id("matrix")
                            }
                            HairlineDivider()
                            AtmosphereSolarView(store: store)
                                .id("atmosphere")
                        } else {
                            DaysAheadAndRainView(store: store)
                                .id("days")
                            HairlineDivider()
                            HourlyMatrixView(
                                comparison: chartComparison,
                                metric: store.metric,
                                stepHours: $store.stepHours,
                                formatter: store.formatter,
                                labels: store.timeLabels,
                                timeZone: store.timeZone,
                                scrubber: store.scrubber
                            )
                            .id("matrix")
                            HairlineDivider()
                            AtmosphereSolarView(store: store)
                                .id("atmosphere")
                        }
                    } else if store.isRefreshing {
                        loadingState
                    } else {
                        emptyOrErrorState
                    }
                }
                .padding(.horizontal, useTwoColumns ? 28 : (isRegularWidth ? 24 : IOSTheme.horizontalPadding))
                .padding(.top, useTwoColumns ? 10 : 4)
                .padding(.bottom, hasBottomTabBar ? 84 : 36)
            }
            .softBottomScrollEdge()
            .measureWidth($containerWidth)
            .background(IOSTheme.background(scheme))
            .refreshable {
                await store.refreshAsync(force: true)
            }
            .onChange(of: store.summary != nil) { _, hasSummary in
                applyDemoScrollIfNeeded(proxy: proxy, hasSummary: hasSummary)
            }
            .onAppear {
                applyDemoScrollIfNeeded(proxy: proxy, hasSummary: store.summary != nil)
            }
        }
    }

    private func applyDemoScrollIfNeeded(proxy: ScrollViewProxy, hasSummary: Bool) {
        guard hasSummary, !hasAppliedDemoScroll, let target = demoScrollTarget, !target.isEmpty else { return }
        hasAppliedDemoScroll = true
        DispatchQueue.main.async {
            proxy.scrollTo(target, anchor: .top)
        }
    }

    // MARK: - Inline Spain AEMET Notice (Calm, Borderless Typography)

    private func aemetInlineNotice(isInvalidKey: Bool) -> some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let leadText = Text(isInvalidKey ? "AEMET key rejected" : "AEMET 1\u{00A0}h Spain model")
            .foregroundStyle(secondaryInk)
        let actionText = Text(isInvalidKey ? "Fix key…" : "Set key…")
            .fontWeight(.semibold)
            .foregroundStyle(accent)

        return Button(action: onOpenAEMETSettings) {
            HStack(alignment: .firstTextBaseline, spacing: dynamicTypeSize.isAccessibilitySize ? 10 : 5) {
                Image(systemName: isInvalidKey ? "exclamationmark.triangle.fill" : "key.fill")
                    .font(.caption2)
                    .foregroundStyle(isInvalidKey ? IOSTheme.warning(scheme, contrast: contrast) : secondaryInk)
                    .accessibilityHidden(true)
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline, spacing: 4) {
                        leadText
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                        Text("·")
                            .foregroundStyle(secondaryInk)
                            .accessibilityHidden(true)
                        actionText
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                    }

                    VStack(alignment: .leading, spacing: 2) {
                        leadText
                            .fixedSize(horizontal: false, vertical: true)
                        actionText
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .font(.caption)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 2)
            .padding(.top, 2)
            .padding(.bottom, 2)
            .frame(minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(
            isInvalidKey
                ? "AEMET API key rejected. Fix key in Settings."
                : "AEMET 1-hour Spain model requires an API key. Set key in Settings."
        )
        .accessibilityHint("Double-tap to open Tailscale Sync and configure the AEMET API key.")
    }

    // MARK: - Metric Switcher + Selected Day Filter

    @ViewBuilder
    private var metricHeaderRow: some View {
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let metricBar = IOSSegmentedBar(items: Metric.allCases, selection: $store.metric) { $0.title }
            .frame(maxWidth: useTwoColumns ? 460 : .infinity, alignment: .leading)

        if let dayIdx = store.selectedDayIndex, store.days.indices.contains(dayIdx) {
            let dayPill = Button {
                store.toggleDaySelection(at: dayIdx)
            } label: {
                HStack(spacing: 4) {
                    Text(store.timeLabels.weekday(store.days[dayIdx].start))
                        .lineLimit(1)
                    Image(systemName: "xmark")
                        .font(.caption2.weight(.bold))
                        .accessibilityHidden(true)
                }
                .font(.caption.weight(.semibold))
                .fixedSize(horizontal: true, vertical: false)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(Capsule().fill(accent.opacity(contrast == .increased ? 0.18 : 0.14)))
                .overlay(
                    Capsule()
                        .strokeBorder(contrast == .increased ? accent : Color.clear, lineWidth: 1)
                )
                .foregroundStyle(accent)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Clear day filter \(store.timeLabels.weekday(store.days[dayIdx].start))")

            if dynamicTypeSize.isAccessibilitySize || effectiveWidth < 520 {
                VStack(alignment: .leading, spacing: 6) {
                    metricBar
                    dayPill
                }
            } else {
                HStack(spacing: 10) {
                    metricBar
                    dayPill
                }
            }
        } else {
            metricBar
        }
    }

    // MARK: - Calm Hairline-Divided Insights

    @ViewBuilder
    private var insightsStrip: some View {
        let hasWindow = store.comparison != nil
        let hasSplit: Bool = {
            guard let split = store.biggestSplit else { return false }
            return WeatherModel.named(split.highestModelID) != nil && WeatherModel.named(split.lowestModelID) != nil
        }()

        if hasWindow || hasSplit {
            VStack(spacing: 0) {
                HairlineDivider()
                if useHorizontalInsights && hasWindow && hasSplit {
                    HStack(alignment: .center, spacing: 0) {
                        outdoorWindowRow(store.outdoorWindow)
                            .padding(.trailing, 16)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        Rectangle()
                            .fill(IOSTheme.hairline(scheme, contrast: contrast))
                            .frame(width: contrast == .increased ? 1 : 0.5)
                            .padding(.vertical, 8)
                        if let split = store.biggestSplit,
                           let high = WeatherModel.named(split.highestModelID),
                           let low = WeatherModel.named(split.lowestModelID) {
                            biggestSplitRow(split: split, high: high, low: low)
                                .padding(.leading, 16)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }
                } else {
                    VStack(spacing: 0) {
                        if hasWindow {
                            outdoorWindowRow(store.outdoorWindow)
                        }
                        if hasWindow && hasSplit {
                            HairlineDivider()
                        }
                        if let split = store.biggestSplit,
                           let high = WeatherModel.named(split.highestModelID),
                           let low = WeatherModel.named(split.lowestModelID) {
                            biggestSplitRow(split: split, high: high, low: low)
                        }
                    }
                }
                HairlineDivider()
            }
        }
    }

    private var insightIconFontSize: CGFloat {
        min(max(rawInsightIconSize, 15), 28)
    }

    private var insightIconSlotWidth: CGFloat {
        ceil(insightIconFontSize * 1.45)
    }

    private var insightIconSpacing: CGFloat {
        min(max(rawInsightIconSpacing, 10), 16)
    }

    private var insightScopeFontSize: CGFloat {
        min(max(rawInsightScopeSize, 13), 24)
    }

    private func biggestSplitRow(split: PeakDivergence, high: WeatherModel, low: WeatherModel) -> some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let isAX = dynamicTypeSize.isAccessibilitySize
        let iconSize = insightIconFontSize
        let iconSlotWidth = insightIconSlotWidth
        let iconSpacing = insightIconSpacing
        let scopeSize = insightScopeFontSize
        return Button {
            store.showHour(split.index)
        } label: {
            HStack(alignment: isAX ? .firstTextBaseline : .center, spacing: iconSpacing) {
                Image(systemName: "arrow.triangle.branch")
                    .font(.system(size: iconSize, weight: .medium))
                    .foregroundStyle(IOSTheme.warning(scheme, contrast: contrast))
                    .frame(minWidth: iconSlotWidth, alignment: .center)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    let splitTime = store.timeLabels.dayTime(split.time).nonBreakingWeatherUnits
                    ViewThatFits(in: .horizontal) {
                        HStack(alignment: .firstTextBaseline, spacing: 4) {
                            Text("Biggest split")
                                .lineLimit(1)
                                .fixedSize(horizontal: true, vertical: false)
                            Text("·")
                                .accessibilityHidden(true)
                            Text(splitTime)
                                .lineLimit(1)
                                .fixedSize(horizontal: true, vertical: false)
                        }
                        VStack(alignment: .leading, spacing: 1) {
                            Text("Biggest split")
                                .fixedSize(horizontal: false, vertical: true)
                            Text(splitTime)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .font(.caption.weight(.medium))
                    .foregroundStyle(secondaryInk)
                    .monospacedDigit()

                    let modelsPair = "\(high.shortName) vs \(low.shortName)"
                    let spreadText = store.formatter.delta(split.spread, metric: split.metric).nonBreakingWeatherUnits
                    ViewThatFits(in: .horizontal) {
                        HStack(alignment: .firstTextBaseline, spacing: 4) {
                            Text(modelsPair)
                                .lineLimit(1)
                                .fixedSize(horizontal: true, vertical: false)
                            Text("·")
                                .accessibilityHidden(true)
                            Text(spreadText)
                                .lineLimit(1)
                                .fixedSize(horizontal: true, vertical: false)
                        }
                        VStack(alignment: .leading, spacing: 1) {
                            Text(modelsPair)
                                .fixedSize(horizontal: false, vertical: true)
                            Text(spreadText)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .font(.subheadline.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
                }
                Spacer(minLength: 8)
                Image(systemName: "scope")
                    .font(.system(size: scopeSize, weight: .medium))
                    .foregroundStyle(secondaryInk)
                    .accessibilityHidden(true)
            }
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity, minHeight: 52, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Biggest model split at \(store.timeLabels.dayTime(split.time)): \(high.name) versus \(low.name), spread \(store.formatter.delta(split.spread, metric: split.metric))")
        .accessibilityHint("Double-tap to jump chart to this hour.")
    }

    private func outdoorWindowRow(_ window: OutdoorWindow?) -> some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let iconSize = insightIconFontSize
        let iconSlotWidth = insightIconSlotWidth
        let iconSpacing = insightIconSpacing
        let presetIndent = iconSlotWidth + iconSpacing
        let presetMenu = Menu {
            ForEach(OutdoorPreset.allCases, id: \.self) { preset in
                Button {
                    store.outdoorPreset = preset
                } label: {
                    Label(preset.label, systemImage: preset == store.outdoorPreset ? "checkmark" : preset.symbolName)
                }
            }
            if store.outdoorPreset == .custom {
                Divider()
                Button("Edit Custom Limits…", systemImage: "slider.horizontal.3", action: onEditOutdoorLimits)
            }
        } label: {
            HStack(spacing: 4) {
                Text(store.outdoorPreset.label)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(secondaryInk)
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
                Image(systemName: "chevron.up.chevron.down")
                    .font(.caption2.weight(.semibold))
                    .imageScale(.small)
                    .foregroundStyle(secondaryInk)
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, contrast == .increased ? 10 : 6)
            .padding(.vertical, contrast == .increased ? 5 : 0)
            .background(
                Capsule()
                    .fill(contrast == .increased ? IOSTheme.subtleFill(scheme, contrast: contrast) : Color.clear)
            )
            .overlay(
                Capsule()
                    .strokeBorder(IOSTheme.controlBorder(scheme, contrast: contrast), lineWidth: 1)
            )
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .fixedSize(horizontal: true, vertical: false)
        .tint(.primary)
        .accessibilityLabel("Outdoor activity preset, \(store.outdoorPreset.label)")
        .accessibilityHint("Double-tap to choose a different outdoor preset.")

        let icon = Image(systemName: store.outdoorPreset.symbolName)
            .font(.system(size: iconSize, weight: .medium))
            .foregroundStyle(window.map { IOSTheme.color(for: $0.confidence, scheme: scheme) } ?? secondaryInk)
            .frame(minWidth: iconSlotWidth, alignment: .center)
            .accessibilityHidden(true)

        let titleText = Text(store.outdoorPreset.windowTitle)
            .font(.caption.weight(.medium))
            .foregroundStyle(secondaryInk)
        let rangeLabel = window.map { store.timeLabels.range(from: $0.start, to: $0.end).nonBreakingWeatherUnits }
            ?? "None in \(IOSWeatherStore.horizonHours)\u{00A0}h"
        let rangeText = Text(rangeLabel)
            .font(.subheadline.weight(.semibold))
            .monospacedDigit()
            .foregroundStyle(.primary)

        func readout(fits: Bool) -> some View {
            Button {
                if let window { store.showHour(window.hours.lowerBound) }
            } label: {
                HStack(alignment: fits ? .center : .firstTextBaseline, spacing: iconSpacing) {
                    icon
                    VStack(alignment: .leading, spacing: 2) {
                        titleText
                        rangeText
                        if window == nil {
                            Text(store.outdoorPreset.noWindowReason)
                                .font(.caption)
                                .foregroundStyle(secondaryInk)
                        }
                    }
                    .lineLimit(fits ? 1 : nil)
                    .fixedSize(horizontal: fits, vertical: true)
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .allowsHitTesting(window != nil)
            .accessibilityElement(children: .combine)
            .accessibilityRemoveTraits(window == nil ? .isButton : [])
            .accessibilityHint(window == nil ? "" : "Double-tap to jump chart to this hour.")
        }

        let stackedRow = VStack(alignment: .leading, spacing: 2) {
            readout(fits: false)
            ViewThatFits(in: .horizontal) {
                presetMenu
                    .padding(.leading, presetIndent)
                presetMenu
            }
        }

        return Group {
            if dynamicTypeSize.isAccessibilitySize {
                stackedRow
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .center, spacing: iconSpacing) {
                        readout(fits: true)
                        Spacer(minLength: 8)
                        presetMenu
                    }

                    stackedRow
                }
            }
        }
        .padding(.vertical, 6)
        .frame(maxWidth: .infinity, minHeight: 52, alignment: .leading)
    }

    // MARK: - Loading & Error States

    private var loadingState: some View {
        VStack(spacing: 12) {
            ProgressView()
                .controlSize(.regular)
            Text("Asking \(UnitFormatter.plural(store.applicableModels.filter { store.isModelEnabled($0.id) }.count, "model"))…")
                .font(.subheadline)
                .monospacedDigit()
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, minHeight: 300)
    }

    @ViewBuilder
    private var noCityButtons: some View {
        Button {
            onOpenCities()
        } label: {
            Text("Choose City")
                .font(.subheadline.weight(.semibold))
                .padding(.horizontal, 10)
                .frame(minHeight: 36)
        }
        .buttonStyle(.borderedProminent)
        .tint(IOSTheme.accent(scheme, contrast: contrast))
        Button {
            store.requestCurrentLocation()
        } label: {
            Text("Use Current Location")
                .font(.subheadline.weight(.semibold))
                .padding(.horizontal, 10)
                .frame(minHeight: 36)
        }
        .buttonStyle(.bordered)
        .tint(IOSTheme.accent(scheme, contrast: contrast))
        .contrastBorderedControl()
    }

    private var emptyOrErrorState: some View {
        let isNoCity = store.city == nil
        let isOffline = store.isOffline || store.failure == .offline
        let titleText: String = {
            if isNoCity { return "No City Selected" }
            if isOffline { return "You're Offline" }
            switch store.failure {
            case .captivePortal: return "Network Sign-In Required"
            case .timedOut: return "Forecast Timed Out"
            case .rateLimited: return "Rate Limit Reached"
            default: return "Couldn't Load Forecast"
            }
        }()
        let detailText: String = {
            if isNoCity {
                return "Choose a city to see what each weather model forecasts, and where they agree."
            }
            if isOffline {
                return "Connect to the internet to load the forecast."
            }
            return store.failure?.message ?? "No forecast loaded yet."
        }()

        return VStack(alignment: .leading, spacing: 0) {
            Text(titleText)
                .font(.title3.weight(.semibold))
                .foregroundStyle(.primary)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            Text(detailText)
                .font(.subheadline)
                .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: 520, alignment: .leading)
                .padding(.top, 4)

            Group {
                if isNoCity {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 10) { noCityButtons }
                        VStack(alignment: .leading, spacing: 10) { noCityButtons }
                    }
                } else {
                    Button {
                        store.refresh(force: true)
                    } label: {
                        Text("Try Again")
                            .font(.subheadline.weight(.semibold))
                            .padding(.horizontal, 10)
                            .frame(minHeight: 36)
                    }
                    .buttonStyle(.bordered)
                    .tint(IOSTheme.accent(scheme, contrast: contrast))
                    .contrastBorderedControl()
                    .accessibilityHint("Retry fetching weather forecasts")
                }
            }
            .frame(minHeight: 44)
            .padding(.top, 16)
        }
        .padding(.top, 20)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Isolated Hero header observing `store.scrubber` so active chart/matrix scrubbing
/// brings the Hero into clear, unmistakable alignment with `ModelChipsBar` and `MultiModelChartView`
/// (showing the scrubbed hour's consensus temp, condition, spread, agreement, and a single 44pt return-to-Now chip)
/// without invalidating the entire `ModelsView` ScrollView tree on each drag tick.
private struct ModelsHeroHeaderView: View {
    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var scrubber: IOSScrubber
    let summary: ConsensusSummary
    let chartComparison: Comparison
    let useTwoColumns: Bool
    let stackHero: Bool

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .largeTitle) private var scaledCompactHero: CGFloat = 56
    @ScaledMetric(relativeTo: .largeTitle) private var scaledRegularHero: CGFloat = 64
    @ScaledMetric(relativeTo: .footnote) private var rawAgreementDotSize: CGFloat = 6.5
    @ScaledMetric(relativeTo: .footnote) private var rawAgreementHCDotSize: CGFloat = 7.5
    @ScaledMetric(relativeTo: .footnote) private var rawAgreementDotGap: CGFloat = 5.5
    @ScaledMetric(relativeTo: .footnote) private var scaledAgreementCapHeight: CGFloat = 9.2

    private var activeScrubHour: Int? {
        let count = min(chartComparison.grid.size, chartComparison.consensus.count)
        guard count > 0, let raw = scrubber.scrubbedHour, (0..<count).contains(raw) else { return nil }
        return raw
    }

    var body: some View {
        let heroFontSize = min(useTwoColumns ? scaledRegularHero : scaledCompactHero, useTwoColumns ? 76 : 68)
        let layout = stackHero
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(alignment: .center, spacing: 14))
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)

        if let scrubHour = activeScrubHour {
            let consensus = chartComparison.consensus[scrubHour]
            let scrubbedDate = chartComparison.grid.time(at: scrubHour)
            let isDaylight = store.activeChartDaylight.indices.contains(scrubHour) ? store.activeChartDaylight[scrubHour] : true
            let symbolName = ConsensusSummary.symbolName(for: consensus, isDaylight: isDaylight)
            let condition = IOSTheme.conditionLabel(for: symbolName)
            let temp = consensus[.temperature]
            let confidence = consensus.confidence
            let rainAgreement = consensus.rainAgreement
            let rainMedian = consensus[.rain]?.median

            let returnChip = scrubbedReturnChip(date: scrubbedDate)
            let conditionLead = HStack(alignment: .firstTextBaseline, spacing: dynamicTypeSize.isAccessibilitySize ? 10 : 6) {
                Image(systemName: symbolName)
                    .symbolRenderingMode(.hierarchical)
                    .font(.body)
                    .foregroundStyle(.primary)
                    .accessibilityHidden(true)
                Text(condition)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            layout {
                if let temp, temp.median.isFinite {
                    Text(store.formatter.temperature(temp.median))
                        .font(.system(size: heroFontSize, weight: .light))
                        .monospacedDigit()
                        .tracking(-1.5)
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 4) {
                    ViewThatFits(in: .horizontal) {
                        HStack(alignment: .center, spacing: 8) {
                            conditionLead
                                .fixedSize(horizontal: true, vertical: false)
                            returnChip
                                .fixedSize(horizontal: true, vertical: false)
                        }

                        VStack(alignment: .leading, spacing: 4) {
                            returnChip
                            conditionLead
                        }
                    }

                    heroMetadataLine(
                        temp: temp,
                        confidence: confidence,
                        isWeighted: store.weightConsensusByAccuracy && chartComparison.isAccuracyWeighted
                    )

                    if let rain = rainAgreement, rain.rainyModels > 0 {
                        let rainModels = UnitFormatter.modelsSeeRain(rain.rainyModels, of: rain.totalModels)
                        let amountText: String? = {
                            if let mm = rainMedian, mm.isFinite, ConsensusEngine.isRain(mm) {
                                return store.formatter.precipitation(mm).nonBreakingWeatherUnits
                            }
                            return nil
                        }()
                        if let amountText {
                            ViewThatFits(in: .horizontal) {
                                HStack(alignment: .firstTextBaseline, spacing: 4) {
                                    Text(rainModels)
                                        .lineLimit(1)
                                        .fixedSize(horizontal: true, vertical: false)
                                    Text("·")
                                        .accessibilityHidden(true)
                                    Text(amountText)
                                        .lineLimit(1)
                                        .fixedSize(horizontal: true, vertical: false)
                                }
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(rainModels)
                                        .fixedSize(horizontal: false, vertical: true)
                                    Text(amountText)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                            }
                            .font(.footnote.weight(.medium))
                            .monospacedDigit()
                            .foregroundStyle(IOSTheme.rain(scheme, contrast: contrast))
                        } else {
                            Text(rainModels)
                                .font(.footnote.weight(.medium))
                                .monospacedDigit()
                                .foregroundStyle(IOSTheme.rain(scheme, contrast: contrast))
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }

                if !stackHero {
                    Spacer(minLength: 0)
                }
            }
            .accessibilityElement(children: .contain)
        } else {
            let condition = IOSTheme.conditionLabel(for: summary.symbolName)
            let highLow = DailyOutlook.headlineText(of: store.days, formatter: store.formatter)

            layout {
                if let temp = summary.temperature {
                    Text(store.formatter.temperature(temp.median))
                        .font(.system(size: heroFontSize, weight: .light))
                        .monospacedDigit()
                        .tracking(-1.5)
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 4) {
                    let conditionLeadSingleLine = HStack(spacing: 6) {
                        Image(systemName: summary.symbolName)
                            .symbolRenderingMode(.hierarchical)
                            .font(.body)
                            .foregroundStyle(.primary)
                            .accessibilityHidden(true)
                        Text(condition)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                    }
                    let conditionLeadWrapped = HStack(alignment: .firstTextBaseline, spacing: dynamicTypeSize.isAccessibilitySize ? 10 : 6) {
                        Image(systemName: summary.symbolName)
                            .symbolRenderingMode(.hierarchical)
                            .font(.body)
                            .foregroundStyle(.primary)
                            .accessibilityHidden(true)
                        Text(condition)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                            .fixedSize(horizontal: false, vertical: true)
                    }

                    if let hlString = highLow?.text {
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: 6) {
                                conditionLeadSingleLine
                                Text("·")
                                    .foregroundStyle(secondaryInk)
                                    .accessibilityHidden(true)
                                Text(hlString)
                                    .font(.subheadline)
                                    .monospacedDigit()
                                    .foregroundStyle(secondaryInk)
                                    .lineLimit(1)
                            }
                            .fixedSize(horizontal: true, vertical: false)

                            VStack(alignment: .leading, spacing: 2) {
                                conditionLeadWrapped
                                Text(hlString)
                                    .font(.subheadline)
                                    .monospacedDigit()
                                    .foregroundStyle(secondaryInk)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    } else {
                        conditionLeadWrapped
                    }

                    heroMetadataLine(
                        temp: summary.temperature,
                        confidence: summary.confidence,
                        isWeighted: store.weightConsensusByAccuracy && store.comparison?.isAccuracyWeighted == true
                    )

                    if let nowcast = store.rainNowcast {
                        let countdown = ConsensusEngine.formatNowcastCountdown(
                            minutes: nowcast.minutesUntilStart,
                            approximate: nowcast.source == .models
                        )
                        let lead = "\(nowcast.intensityTier.label) rain \(countdown)".nonBreakingWeatherUnits
                        let models = "\(nowcast.rainyModels)/\(nowcast.totalModels) models"
                        ViewThatFits(in: .horizontal) {
                            HStack(alignment: .firstTextBaseline, spacing: 4) {
                                Text(lead)
                                    .lineLimit(1)
                                    .fixedSize(horizontal: true, vertical: false)
                                Text("·")
                                    .accessibilityHidden(true)
                                Text(models)
                                    .lineLimit(1)
                                    .fixedSize(horizontal: true, vertical: false)
                            }
                            VStack(alignment: .leading, spacing: 1) {
                                Text(lead)
                                    .fixedSize(horizontal: false, vertical: true)
                                Text(models)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                        .font(.footnote.weight(.medium))
                        .monospacedDigit()
                        .foregroundStyle(IOSTheme.rain(scheme, contrast: contrast))
                    } else if let rain = summary.rainOutlook, rain.rainyModels > 0 {
                        Text((UnitFormatter.modelsSeeRain(rain.rainyModels, of: rain.totalModels) + " in next 12\u{00A0}h"))
                            .font(.footnote)
                            .monospacedDigit()
                            .foregroundStyle(IOSTheme.rain(scheme, contrast: contrast))
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                if !stackHero {
                    Spacer(minLength: 0)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(heroAccessibilityLabel(summary, condition: condition, highLow: highLow?.spoken))
        }
    }

    private func scrubbedReturnChip(date: Date) -> some View {
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let fillOpacity: Double = contrast == .increased
            ? (scheme == .dark ? 0.24 : 0.16)
            : (scheme == .dark ? 0.18 : 0.12)
        let timeLabel = store.timeLabels.dayTime(date).nonBreakingWeatherUnits

        return Button {
            scrubber.scrubbedHour = nil
        } label: {
            HStack(spacing: 4) {
                Text(timeLabel)
                    .font(.caption.weight(.semibold))
                    .monospacedDigit()
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                Image(systemName: "xmark")
                    .font(.caption2.weight(.bold))
                    .imageScale(.small)
                    .accessibilityHidden(true)
            }
            .foregroundStyle(accent)
            .padding(.horizontal, 9)
            .padding(.vertical, 4)
            .background(
                Capsule()
                    .fill(accent.opacity(fillOpacity))
            )
            .overlay(
                Capsule()
                    .strokeBorder(
                        contrast == .increased ? accent.opacity(0.92) : Color.clear,
                        lineWidth: 1.25
                    )
            )
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Inspecting \(store.timeLabels.dayTime(date)). Double-tap to return to now.")
    }

    @ViewBuilder
    private func heroMetadataLine(
        temp: Envelope?,
        confidence: Confidence?,
        isWeighted: Bool
    ) -> some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let confView = Group {
            if let conf = confidence {
                let confColor = IOSTheme.color(for: conf, scheme: scheme)
                let dotSize = contrast == .increased
                    ? min(max(rawAgreementHCDotSize, 7.5), 14.5)
                    : min(max(rawAgreementDotSize, 6.5), 13.0)
                let dotGap = min(max(rawAgreementDotGap, 5.5), 11.0)
                HStack(alignment: .firstTextBaseline, spacing: dotGap) {
                    Circle()
                        .fill(confColor)
                        .frame(width: dotSize, height: dotSize)
                        .alignmentGuide(.firstTextBaseline) { dim in
                            dim.height / 2 + scaledAgreementCapHeight / 2
                        }
                        .accessibilityHidden(true)
                    Text("\(conf.label) agreement")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(confColor)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }

        if let temp, temp.count >= 2 {
            let rangeText = store.formatter.rangeText(min: temp.min, max: temp.max, metric: .temperature)
            let countText = "\(temp.count) models"
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 6) {
                    confView
                    if confidence != nil {
                        Text("·")
                            .foregroundStyle(secondaryInk)
                            .accessibilityHidden(true)
                    }
                    Text("\(rangeText) · \(countText)")
                        .font(.footnote.weight(.medium))
                        .monospacedDigit()
                        .foregroundStyle(secondaryInk)
                    if isWeighted {
                        Text("· Weighted")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(accent)
                    }
                }
                .fixedSize(horizontal: true, vertical: false)

                VStack(alignment: .leading, spacing: 2) {
                    confView
                    ViewThatFits(in: .horizontal) {
                        HStack(alignment: .firstTextBaseline, spacing: 4) {
                            Text(rangeText)
                                .lineLimit(1)
                                .fixedSize(horizontal: true, vertical: false)
                            Text("·")
                                .accessibilityHidden(true)
                            Text(countText)
                                .lineLimit(1)
                                .fixedSize(horizontal: true, vertical: false)
                            if isWeighted {
                                Text("·")
                                    .accessibilityHidden(true)
                                Text("Weighted")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(accent)
                                    .lineLimit(1)
                                    .fixedSize(horizontal: true, vertical: false)
                            }
                        }

                        VStack(alignment: .leading, spacing: 1) {
                            ViewThatFits(in: .horizontal) {
                                HStack(alignment: .firstTextBaseline, spacing: 4) {
                                    Text(rangeText)
                                        .lineLimit(1)
                                        .fixedSize(horizontal: true, vertical: false)
                                    Text("·")
                                        .accessibilityHidden(true)
                                    Text(countText)
                                        .lineLimit(1)
                                        .fixedSize(horizontal: true, vertical: false)
                                }
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(rangeText)
                                        .fixedSize(horizontal: false, vertical: true)
                                    Text(countText)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                            }
                            if isWeighted {
                                Text("Weighted")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(accent)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    }
                    .font(.footnote.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(secondaryInk)
                }
            }
        } else {
            HStack(spacing: 6) {
                confView
                if isWeighted {
                    Text("Weighted by local accuracy")
                        .font(.footnote.weight(.medium))
                        .foregroundStyle(accent)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    private func heroAccessibilityLabel(
        _ summary: ConsensusSummary,
        condition: String,
        highLow: String?
    ) -> String {
        var parts: [String] = []
        if let city = store.city {
            parts.append(city.name)
        }
        if let temp = summary.temperature {
            parts.append("consensus \(store.formatter.temperature(temp.median))")
        }
        parts.append(condition)
        if let highLow {
            parts.append(highLow)
        }
        if let temp = summary.temperature, temp.count >= 2 {
            parts.append("range \(store.formatter.temperature(temp.min)) to \(store.formatter.temperature(temp.max)) across \(temp.count) models")
        }
        if let conf = summary.confidence {
            parts.append("\(conf.label) agreement")
        }
        if store.weightConsensusByAccuracy && store.comparison?.isAccuracyWeighted == true {
            parts.append("weighted by local accuracy")
        }
        if let nowcast = store.rainNowcast {
            let countdown = ConsensusEngine.formatNowcastCountdown(
                            minutes: nowcast.minutesUntilStart,
                            approximate: nowcast.source == .models
                        )
            parts.append("\(nowcast.intensityTier.label) rain \(countdown), \(nowcast.rainyModels) of \(nowcast.totalModels) models")
        } else if let rain = summary.rainOutlook, rain.rainyModels > 0 {
            parts.append(UnitFormatter.modelsSeeRain(rain.rainyModels, of: rain.totalModels) + " in the next 12 hours")
        }
        return parts.joined(separator: ", ")
    }
}

/// Borderless typographic model readouts directly on paper, matching Android & macOS parity.
/// Renders a subtle tonal capsule only when a model is actively isolated/focused, while
/// guaranteeing >= 44pt invisible touch targets and wrapping cleanly on every viewport width.
private struct ModelChipsBar: View {
    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var scrubber: IOSScrubber
    var onOpenAEMETSettings: () -> Void = {}

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @ScaledMetric(relativeTo: .caption) private var rawDotSize: CGFloat = 6.5
    @ScaledMetric(relativeTo: .caption) private var rawHCDotSize: CGFloat = 7.5
    @ScaledMetric(relativeTo: .caption) private var rawDotToNameGap: CGFloat = 5.0
    @ScaledMetric(relativeTo: .caption) private var rawNameToValueGap: CGFloat = 4.5
    @ScaledMetric(relativeTo: .caption) private var rawChipHorizontalSpacing: CGFloat = 12
    @ScaledMetric(relativeTo: .caption) private var rawStatusIconSize: CGFloat = 9.5

    var body: some View {
        let hour = scrubber.scrubbedHour ?? 0
        let hasFocus = scrubber.focusedModelID != nil
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let dotSize = contrast == .increased
            ? min(max(rawHCDotSize, 7.5), 15.5)
            : min(max(rawDotSize, 6.5), 14.0)
        let dotStrokeWidth: CGFloat = dotSize >= 12 ? 2.2 : 1.5
        let dotToNameGap = min(max(rawDotToNameGap, 5.0), 11.0)
        let nameToValueGap = min(max(rawNameToValueGap, 4.5), 10.0)
        let chipHorizontalSpacing = min(max(rawChipHorizontalSpacing, 12.0), 24.0)
        let statusIconSize = min(max(rawStatusIconSize, 9.5), 20.0)
        WrappingFlowLayout(
            horizontalSpacing: chipHorizontalSpacing,
            verticalSpacing: dynamicTypeSize.isAccessibilitySize ? 4 : -10
        ) {
            ForEach(store.applicableModels) { model in
                let isEnabled = store.isModelEnabled(model.id)
                let isFocused = isEnabled && scrubber.focusedModelID == model.id
                let isDimmed = hasFocus && !isFocused
                let currentValue = store.activeChartComparison?.sample(model.id, at: hour).flatMap {
                    ConsensusEngine.sanitizedMetricValue($0, metric: store.metric)
                }
                let status = store.statuses[model.id]
                let needsKeyAction: Bool = {
                    if case .needsKey = status { return true }
                    if case .failed(.invalidKey) = status { return true }
                    return false
                }()

                Button {
                    if needsKeyAction {
                        onOpenAEMETSettings()
                    } else if isEnabled {
                        scrubber.toggleModelFocus(model.id)
                    } else {
                        store.toggleModel(model.id)
                    }
                } label: {
                    HStack(alignment: .center, spacing: nameToValueGap) {
                        HStack(alignment: .center, spacing: dotToNameGap) {
                            Circle()
                                .strokeBorder(model.color(scheme), lineWidth: dotStrokeWidth)
                                .background(Circle().fill(model.color(scheme).opacity(isEnabled ? 1 : 0)))
                                .frame(width: dotSize, height: dotSize)
                                .accessibilityHidden(true)
                            Text(model.shortName)
                                .font(.caption.weight(isFocused ? .semibold : .medium))
                                .foregroundStyle(isFocused ? Color.primary : secondaryInk)
                                .fixedSize(horizontal: true, vertical: false)
                        }
                        if let val = currentValue, val.isFinite, isEnabled {
                            Text(store.formatter.chipValue(val, metric: store.metric))
                                .font(.caption.weight(.semibold))
                                .monospacedDigit()
                                .foregroundStyle(.primary)
                                .fixedSize(horizontal: true, vertical: false)
                        } else if case .needsKey = status {
                            Image(systemName: "key.fill")
                                .font(.system(size: statusIconSize, weight: .medium))
                                .foregroundStyle(secondaryInk)
                                .accessibilityHidden(true)
                        } else if case .failed(.invalidKey) = status {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .font(.system(size: statusIconSize, weight: .medium))
                                .foregroundStyle(IOSTheme.warning(scheme, contrast: contrast))
                                .accessibilityHidden(true)
                        } else if case .loading = status {
                            ProgressView()
                                .controlSize(.mini)
                        }
                    }
                    .padding(.horizontal, isFocused ? (dynamicTypeSize.isAccessibilitySize ? 14 : 8) : 2)
                    .padding(.vertical, 4)
                    .background(
                        Capsule()
                            .fill(
                                isFocused
                                    ? model.color(scheme).opacity(scheme == .dark ? 0.24 : 0.14)
                                    : Color.clear
                            )
                    )
                    .overlay(
                        Capsule()
                            .strokeBorder(
                                isFocused
                                    ? model.color(scheme).opacity(contrast == .increased ? 0.95 : (scheme == .dark ? 0.50 : 0.35))
                                    : Color.clear,
                                lineWidth: isFocused ? (contrast == .increased ? 1.25 : 0.75) : 0
                            )
                    )
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                    .opacity(!isEnabled ? 0.52 : (isDimmed ? 0.45 : 1.0))
                }
                .buttonStyle(.plain)
                .contextMenu {
                    Button(isEnabled ? "Hide \(model.name)" : "Show \(model.name)") {
                        store.toggleModel(model.id)
                    }
                    if isEnabled {
                        Button(isFocused ? "Clear Focus" : "Focus \(model.name) vs Consensus") {
                            scrubber.toggleModelFocus(model.id)
                        }
                    }
                }
                .accessibilityLabel(chipAccessibilityLabel(model: model, isEnabled: isEnabled, isFocused: isFocused, value: currentValue, status: status))
                .accessibilityHint(
                    needsKeyAction
                        ? "Double-tap to open Settings and configure the AEMET API key."
                        : (isEnabled ? "Double-tap to focus or clear focus. Long-press to hide." : "Double-tap to enable this model.")
                )
                .accessibilityAddTraits(isFocused ? .isSelected : [])
            }
        }
        .padding(.vertical, dynamicTypeSize.isAccessibilitySize ? 0 : -6)
    }

    private func chipAccessibilityLabel(
        model: WeatherModel,
        isEnabled: Bool,
        isFocused: Bool,
        value: Double?,
        status: ModelStatus?
    ) -> String {
        var parts = [model.name]
        if !isEnabled {
            parts.append("hidden")
        } else {
            var isKeyAction = false
            if let value, value.isFinite {
                parts.append(store.formatter.detailed(value, metric: store.metric))
            } else if case .needsKey = status {
                parts.append("needs API key")
                isKeyAction = true
            } else if case .failed(.invalidKey) = status {
                parts.append("API key rejected")
                isKeyAction = true
            } else if case .failed = status {
                parts.append("unavailable")
            } else if case .loading = status {
                parts.append("loading")
            }
            if !isKeyAction {
                parts.append(isFocused ? "focused" : "enabled")
            }
        }
        return parts.joined(separator: ", ")
    }
}

/// Calm hairline-bordered severe-weather advisory banner supporting multi-advisory stacking.
/// Displays the highest-severity advisory collapsed with a quiet `+N` count, and expands inline
/// inside the same container (hairline-separated, zero box/pill bloat) with `12h`/`24h` expiry
/// and `>= 44pt` peak-hour jump actions across `large` and `AX5` Dynamic Type.
private struct SevereAdvisoryBanner: View {
    let advisories: [WeatherAdvisory]
    let timeLabels: TimeLabels
    let initialExpanded: Bool
    let onJumpToHour: (Int) -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isExpanded: Bool
    @State private var bannerWidth: CGFloat = 0

    init(
        advisories: [WeatherAdvisory],
        timeLabels: TimeLabels,
        initialExpanded: Bool = false,
        onJumpToHour: @escaping (Int) -> Void
    ) {
        self.advisories = advisories
        self.timeLabels = timeLabels
        self.initialExpanded = initialExpanded
        self.onJumpToHour = onJumpToHour
        _isExpanded = State(initialValue: initialExpanded)
    }

    private var canExpand: Bool {
        guard let primary = advisories.first else { return false }
        if advisories.count > 1 { return true }
        if let desc = primary.description, !desc.isEmpty { return true }
        return primary.expires != nil || primary.peakHourIndex != nil
    }

    private static func normalizedDescription(_ raw: String) -> String {
        raw
            .replacingOccurrences(of: "(Up to ", with: "(up to ")
            .nonBreakingWeatherUnits
    }

    /// Ensures collapsed advisory summaries truncate strictly on word boundaries (never slicing a word
    /// mid-letter on line 3) while preserving full text whenever it fits within `maxLines`.
    private static func wordBoundaryTruncated(
        _ raw: String,
        maxLines: Int,
        availableWidth: CGFloat,
        font: UIFont
    ) -> String {
        guard maxLines > 0, availableWidth > 40, !raw.isEmpty else { return raw }
        let attrs: [NSAttributedString.Key: Any] = [.font: font]
        let ns = raw as NSString
        let attributed = NSAttributedString(string: raw, attributes: attrs)
        let typesetter = CTTypesetterCreateWithAttributedString(attributed)

        var start = 0
        var lastLineStart = 0
        for line in 0..<maxLines {
            lastLineStart = start
            let count = CTTypesetterSuggestLineBreak(typesetter, start, Double(availableWidth))
            if count <= 0 { break }
            start += count
            if start >= ns.length {
                return raw
            }
            if line == maxLines - 1 {
                break
            }
        }

        if start >= ns.length {
            return raw
        }

        let prefixBeforeLast = ns.substring(to: lastLineStart)
        let lastLineCandidate = ns.substring(with: NSRange(location: lastLineStart, length: max(start - lastLineStart, 0)))
        var trimmed = lastLineCandidate.trimmingCharacters(in: .whitespacesAndNewlines)
        let trailingPunct = CharacterSet(charactersIn: "·,:;-–—")

        while !trimmed.isEmpty {
            let cleaned = trimmed
                .trimmingCharacters(in: .whitespacesAndNewlines)
                .trimmingCharacters(in: trailingPunct)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            if cleaned.isEmpty { break }
            let candidate = cleaned + "…"
            let width = (candidate as NSString).size(withAttributes: attrs).width
            if width <= availableWidth {
                return prefixBeforeLast + candidate
            }
            if let spaceRange = cleaned.range(of: " ", options: .backwards) {
                trimmed = String(cleaned[..<spaceRange.lowerBound])
            } else {
                break
            }
        }

        let fallbackPrefix = prefixBeforeLast
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: trailingPunct)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return fallbackPrefix.isEmpty ? raw : (fallbackPrefix + "…")
    }

    @ViewBuilder
    private func advisorySummaryText(_ raw: String, collapsedWidth: CGFloat?) -> some View {
        let normalized = raw.nonBreakingWeatherUnits
        let parts = normalized.components(separatedBy: " · ")
        if parts.count == 2 {
            let leadDisplay: String = {
                guard let collapsedWidth else { return parts[0] }
                return Self.wordBoundaryTruncated(
                    parts[0],
                    maxLines: 2,
                    availableWidth: collapsedWidth,
                    font: UIFont.preferredFont(forTextStyle: .footnote)
                )
            }()
            let tailDisplay: String = {
                guard let collapsedWidth else { return parts[1] }
                return Self.wordBoundaryTruncated(
                    parts[1],
                    maxLines: 1,
                    availableWidth: collapsedWidth,
                    font: UIFont.preferredFont(forTextStyle: .footnote)
                )
            }()
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline, spacing: 4) {
                    Text(parts[0])
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                    Text("·")
                        .accessibilityHidden(true)
                    Text(parts[1])
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(leadDisplay)
                        .fixedSize(horizontal: false, vertical: true)
                    Text(tailDisplay)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .font(.footnote)
            .monospacedDigit()
            .foregroundStyle(.primary)
        } else if let collapsedWidth {
            let font = UIFont.preferredFont(forTextStyle: .footnote)
            let display = Self.wordBoundaryTruncated(
                normalized,
                maxLines: 3,
                availableWidth: collapsedWidth,
                font: font
            )
            Text(display)
                .font(.footnote)
                .monospacedDigit()
                .foregroundStyle(.primary)
                .fixedSize(horizontal: false, vertical: true)
        } else {
            Text(normalized)
                .font(.footnote)
                .monospacedDigit()
                .foregroundStyle(.primary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    var body: some View {
        if let primary = advisories.first {
            let tint = IOSTheme.severityColor(primary.severity, scheme: scheme, contrast: contrast)
            let extraCount = max(advisories.count - 1, 0)
            let sourceLabel = primary.isOfficial ? primary.source : primary.severity.label
            let collapsedSummaryWidth: CGFloat? = {
                guard !isExpanded && !dynamicTypeSize.isAccessibilitySize else { return nil }
                let estimated = bannerWidth > 0 ? (bannerWidth - 24 - 28 - (canExpand ? 20 : 0)) : 280
                return max(estimated, 120)
            }()

            VStack(alignment: .leading, spacing: 0) {
                Button {
                    guard canExpand else { return }
                    if reduceMotion {
                        isExpanded.toggle()
                    } else {
                        withAnimation(.easeOut(duration: 0.18)) {
                            isExpanded.toggle()
                        }
                    }
                } label: {
                    Group {
                        if dynamicTypeSize.isAccessibilitySize {
                            VStack(alignment: .leading, spacing: 4) {
                                HStack(alignment: .firstTextBaseline, spacing: 6) {
                                    HStack(alignment: .firstTextBaseline, spacing: 5) {
                                        Image(systemName: "exclamationmark.triangle.fill")
                                            .accessibilityHidden(true)
                                        Text(sourceLabel)
                                            .fixedSize(horizontal: false, vertical: true)
                                        if extraCount > 0 {
                                            Text("+\(extraCount)")
                                                .fixedSize(horizontal: true, vertical: false)
                                        }
                                    }
                                    .font(.subheadline.weight(.semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(tint)
                                    Spacer(minLength: 4)
                                    if canExpand {
                                        Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                                            .font(.caption.weight(.semibold))
                                            .foregroundStyle(tint)
                                            .accessibilityHidden(true)
                                    }
                                }
                                Text(primary.title)
                                    .font(.subheadline.weight(.semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(tint)
                                    .fixedSize(horizontal: false, vertical: true)
                                advisorySummaryText(primary.summary, collapsedWidth: nil)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        } else {
                            HStack(alignment: .top, spacing: 10) {
                                Image(systemName: "exclamationmark.triangle.fill")
                                    .font(.subheadline)
                                    .foregroundStyle(tint)
                                    .padding(.top, 2)
                                    .accessibilityHidden(true)
                                VStack(alignment: .leading, spacing: 2) {
                                    ViewThatFits(in: .horizontal) {
                                        HStack(alignment: .firstTextBaseline, spacing: 4) {
                                            Text(sourceLabel)
                                                .lineLimit(1)
                                                .fixedSize(horizontal: true, vertical: false)
                                            Text("·")
                                                .accessibilityHidden(true)
                                            Text(primary.title)
                                                .lineLimit(1)
                                                .fixedSize(horizontal: true, vertical: false)
                                            if extraCount > 0 {
                                                Text("·")
                                                    .accessibilityHidden(true)
                                                Text("+\(extraCount)")
                                                    .lineLimit(1)
                                                    .fixedSize(horizontal: true, vertical: false)
                                            }
                                        }

                                        VStack(alignment: .leading, spacing: 1) {
                                            HStack(alignment: .firstTextBaseline, spacing: 5) {
                                                Text(sourceLabel)
                                                    .fixedSize(horizontal: true, vertical: false)
                                                if extraCount > 0 {
                                                    Text("+\(extraCount)")
                                                        .fixedSize(horizontal: true, vertical: false)
                                                }
                                            }
                                            Text(primary.title)
                                                .fixedSize(horizontal: false, vertical: true)
                                        }
                                    }
                                    .font(.subheadline.weight(.semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(tint)

                                    advisorySummaryText(primary.summary, collapsedWidth: collapsedSummaryWidth)
                                }
                                Spacer(minLength: 6)
                                if canExpand {
                                    Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(tint)
                                        .padding(.top, 3)
                                        .accessibilityHidden(true)
                                }
                            }
                        }
                    }
                    .padding(12)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(!canExpand)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(ChartLayout.severeAdvisorySummary(advisories: advisories, timeLabels: timeLabels))
                .accessibilityValue(canExpand ? (isExpanded ? "Expanded" : "Collapsed") : "")
                .accessibilityHint(canExpand ? (isExpanded ? "Double-tap to collapse advisories." : "Double-tap to expand all \(advisories.count) advisories.") : "")

                if isExpanded && canExpand {
                    VStack(alignment: .leading, spacing: 0) {
                        Rectangle()
                            .fill(tint.opacity(contrast == .increased ? 0.55 : 0.25))
                            .frame(height: IOSTheme.hairlineWidth(contrast))

                        ForEach(Array(advisories.enumerated()), id: \.element.id) { index, advisory in
                            if index > 0 {
                                HairlineDivider()
                            }
                            advisoryDetailRow(advisory: advisory, showTitleAndSummary: index > 0)
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.bottom, 6)
                }
            }
            .measureWidth($bannerWidth)
            .background(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(tint.opacity(scheme == .dark ? (contrast == .increased ? 0.18 : 0.14) : (contrast == .increased ? 0.11 : 0.08)))
            )
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(tint.opacity(contrast == .increased ? 0.78 : 0.35), lineWidth: contrast == .increased ? 1.25 : 0.75)
            )
        }
    }

    private func advisoryDetailRow(advisory: WeatherAdvisory, showTitleAndSummary: Bool) -> some View {
        let rowTint = IOSTheme.severityColor(advisory.severity, scheme: scheme, contrast: contrast)
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let rowSource = advisory.isOfficial ? advisory.source : advisory.severity.label

        let expiryText: String? = advisory.expires.map {
            "Until \(timeLabels.dayTime($0))".nonBreakingWeatherUnits
        }

        let inspectButton: AnyView = {
            guard let peakIdx = advisory.peakHourIndex else { return AnyView(EmptyView()) }
            return AnyView(
                Button {
                    onJumpToHour(peakIdx)
                } label: {
                    HStack(spacing: 4) {
                        Text("Inspect hour")
                            .font(.caption.weight(.semibold))
                        Image(systemName: "scope")
                            .font(.caption2.weight(.semibold))
                            .accessibilityHidden(true)
                    }
                    .foregroundStyle(rowTint)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Inspect peak hour for \(advisory.title)")
                .accessibilityHint("Double-tap to jump chart to this hour.")
            )
        }()

        return VStack(alignment: .leading, spacing: 4) {
            if showTitleAndSummary {
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline, spacing: 4) {
                        Text(rowSource)
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                        Text("·")
                            .accessibilityHidden(true)
                        Text(advisory.title)
                            .lineLimit(1)
                            .fixedSize(horizontal: true, vertical: false)
                    }
                    VStack(alignment: .leading, spacing: 1) {
                        Text(rowSource)
                            .fixedSize(horizontal: false, vertical: true)
                        Text(advisory.title)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .font(.subheadline.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(rowTint)
                advisorySummaryText(advisory.summary, collapsedWidth: nil)
            }

            if let desc = advisory.description, !desc.isEmpty {
                Text(Self.normalizedDescription(desc))
                    .font(.caption)
                    .monospacedDigit()
                    .foregroundStyle(secondaryInk)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if expiryText != nil || advisory.peakHourIndex != nil {
                if dynamicTypeSize.isAccessibilitySize {
                    VStack(alignment: .leading, spacing: 2) {
                        if let expiryText {
                            Text(expiryText)
                                .font(.caption)
                                .monospacedDigit()
                                .foregroundStyle(secondaryInk)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        inspectButton
                    }
                } else {
                    ViewThatFits(in: .horizontal) {
                        HStack(alignment: .center, spacing: 8) {
                            if let expiryText {
                                Text(expiryText)
                                    .font(.caption)
                                    .monospacedDigit()
                                    .foregroundStyle(secondaryInk)
                                    .lineLimit(1)
                                    .fixedSize(horizontal: true, vertical: false)
                            }
                            Spacer(minLength: 8)
                            inspectButton
                                .fixedSize(horizontal: true, vertical: false)
                        }

                        VStack(alignment: .leading, spacing: 2) {
                            if let expiryText {
                                Text(expiryText)
                                    .font(.caption)
                                    .monospacedDigit()
                                    .foregroundStyle(secondaryInk)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            inspectButton
                        }
                    }
                }
            }
        }
        .padding(.top, 10)
        .padding(.bottom, (advisory.peakHourIndex != nil) ? 0 : 8)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
