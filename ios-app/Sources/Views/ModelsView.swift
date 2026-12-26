// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Primary Models screen: consensus hero readout, model chips, metric switcher,
/// custom Canvas chart, outdoor/divergence insights, 24h rain & 7-day outlook, hourly matrix, and atmosphere/solar.
/// Adapts seamlessly to actual container width (iPhone, iPad Split View, Stage Manager, Landscape) and Accessibility Dynamic Type.
struct ModelsView: View {
    @ObservedObject var store: IOSWeatherStore
    let isRegularWidth: Bool

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .largeTitle) private var scaledCompactHero: CGFloat = 56
    @ScaledMetric(relativeTo: .largeTitle) private var scaledRegularHero: CGFloat = 64

    @State private var containerWidth: CGFloat = 0

    private var effectiveWidth: CGFloat {
        containerWidth > 0 ? containerWidth : (isRegularWidth ? 760 : 390)
    }

    private var useTwoColumns: Bool {
        effectiveWidth >= 700 && !dynamicTypeSize.isAccessibilitySize
    }

    private var useHorizontalInsights: Bool {
        effectiveWidth >= 560 && !dynamicTypeSize.isAccessibilitySize
    }

    private var stackHero: Bool {
        effectiveWidth < 340 || dynamicTypeSize.isAccessibilitySize
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: IOSTheme.sectionSpacing) {
                if let summary = store.summary, let chartComparison = store.activeChartComparison {
                    if !store.advisories.isEmpty {
                        advisoryBanner(store.advisories[0])
                    }

                    heroHeader(summary)

                    ModelChipsBar(store: store, scrubber: store.scrubber)

                    VStack(alignment: .leading, spacing: 14) {
                        metricHeaderRow

                        MultiModelChartView(
                            comparison: chartComparison,
                            metric: store.metric,
                            formatter: store.formatter,
                            labels: store.timeLabels,
                            scrubber: store.scrubber
                        )
                    }

                    insightsStrip

                    HairlineDivider()

                    if useTwoColumns {
                        HStack(alignment: .top, spacing: 28) {
                            DaysAheadAndRainView(store: store)
                                .frame(maxWidth: .infinity, alignment: .leading)
                            VStack(alignment: .leading, spacing: IOSTheme.sectionSpacing) {
                                HourlyMatrixView(
                                    comparison: chartComparison,
                                    metric: store.metric,
                                    stepHours: $store.stepHours,
                                    formatter: store.formatter,
                                    labels: store.timeLabels,
                                    timeZone: store.timeZone,
                                    scrubber: store.scrubber
                                )
                                HairlineDivider()
                                AtmosphereSolarView(store: store)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                    } else {
                        DaysAheadAndRainView(store: store)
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
                        HairlineDivider()
                        AtmosphereSolarView(store: store)
                    }
                } else if store.isRefreshing {
                    loadingState
                } else {
                    emptyOrErrorState
                }
            }
            .padding(.horizontal, useTwoColumns ? 28 : IOSTheme.horizontalPadding)
            .padding(.top, 12)
            .padding(.bottom, 32)
        }
        .measureWidth($containerWidth)
        .background(IOSTheme.background(scheme))
        .refreshable {
            await store.refreshAsync(force: true)
        }
    }

    // MARK: - Metric Switcher + Selected Day Filter

    @ViewBuilder
    private var metricHeaderRow: some View {
        if let dayIdx = store.selectedDayIndex, store.days.indices.contains(dayIdx) {
            let dayPill = Button {
                store.toggleDaySelection(at: dayIdx)
            } label: {
                HStack(spacing: 4) {
                    Text(store.timeLabels.weekday(store.days[dayIdx].start))
                    Image(systemName: "xmark")
                        .font(.caption2.weight(.bold))
                        .accessibilityHidden(true)
                }
                .font(.caption.weight(.semibold))
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .frame(minHeight: 32)
                .background(Capsule().fill(IOSTheme.accent(scheme).opacity(0.14)))
                .foregroundStyle(IOSTheme.accent(scheme))
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Clear day filter \(store.timeLabels.weekday(store.days[dayIdx].start))")

            if dynamicTypeSize.isAccessibilitySize || effectiveWidth < 360 {
                VStack(alignment: .leading, spacing: 8) {
                    IOSSegmentedBar(items: Metric.allCases, selection: $store.metric) { $0.title }
                    dayPill
                }
            } else {
                HStack(spacing: 10) {
                    IOSSegmentedBar(items: Metric.allCases, selection: $store.metric) { $0.title }
                    dayPill
                }
            }
        } else {
            IOSSegmentedBar(items: Metric.allCases, selection: $store.metric) { $0.title }
        }
    }

    // MARK: - Hero Consensus Header

    private func heroHeader(_ summary: ConsensusSummary) -> some View {
        let heroFontSize = min(useTwoColumns ? scaledRegularHero : scaledCompactHero, useTwoColumns ? 76 : 68)
        let layout = stackHero ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(alignment: .center, spacing: 14))

        return layout {
            if let temp = summary.temperature {
                Text(store.formatter.temperature(temp.median))
                    .font(.system(size: heroFontSize, weight: .light))
                    .monospacedDigit()
                    .tracking(-1.5)
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: true, vertical: false)
            }

            VStack(alignment: .leading, spacing: 5) {
                HStack(spacing: 6) {
                    Image(systemName: summary.symbolName)
                        .symbolRenderingMode(.hierarchical)
                        .font(.title3)
                        .foregroundStyle(.primary)
                        .accessibilityHidden(true)
                    if let conf = summary.confidence {
                        HStack(spacing: 5) {
                            Circle()
                                .fill(IOSTheme.color(for: conf, scheme: scheme))
                                .frame(width: 7, height: 7)
                                .accessibilityHidden(true)
                            Text("\(conf.label) agreement")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(IOSTheme.color(for: conf, scheme: scheme))
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }

                heroMetadataLine(summary)

                if let nowcast = store.rainNowcast {
                    let countdown = ConsensusEngine.formatNowcastCountdown(minutes: nowcast.minutesUntilStart)
                    Text("\(nowcast.intensityTier.label) rain \(countdown) · \(nowcast.rainyModels)/\(nowcast.totalModels) models")
                        .font(.footnote.weight(.medium))
                        .foregroundStyle(IOSTheme.rain(scheme))
                        .fixedSize(horizontal: false, vertical: true)
                } else if let rain = summary.rainOutlook, rain.rainyModels > 0 {
                    Text(UnitFormatter.modelsSeeRain(rain.rainyModels, of: rain.totalModels) + " in next 12h")
                        .font(.footnote)
                        .foregroundStyle(IOSTheme.rain(scheme))
                        .fixedSize(horizontal: false, vertical: true)
                }
            }

            if !stackHero {
                Spacer(minLength: 0)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(heroAccessibilityLabel(summary))
    }

    @ViewBuilder
    private func heroMetadataLine(_ summary: ConsensusSummary) -> some View {
        let isWeighted = store.weightConsensusByAccuracy && store.comparison?.isAccuracyWeighted == true
        if let temp = summary.temperature, temp.count >= 2 {
            let rangeText = "\(store.formatter.temperature(temp.min))–\(store.formatter.temperature(temp.max))"
            let countText = "\(temp.count) models"
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 6) {
                    Text(rangeText)
                        .font(.subheadline.weight(.medium))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                    Text("·")
                        .foregroundStyle(.secondary)
                        .accessibilityHidden(true)
                    Text(countText)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    if isWeighted {
                        Text("· Weighted")
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(IOSTheme.accent(scheme))
                    }
                }
                .fixedSize(horizontal: true, vertical: false)

                VStack(alignment: .leading, spacing: 2) {
                    Text("\(rangeText) · \(countText)")
                        .font(.subheadline.weight(.medium))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                    if isWeighted {
                        Text("Weighted by local accuracy")
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(IOSTheme.accent(scheme))
                    }
                }
            }
        } else if isWeighted {
            Text("Weighted by local accuracy")
                .font(.footnote.weight(.medium))
                .foregroundStyle(IOSTheme.accent(scheme))
        }
    }

    private func heroAccessibilityLabel(_ summary: ConsensusSummary) -> String {
        var parts: [String] = []
        if let city = store.city {
            parts.append(city.name)
        }
        if let temp = summary.temperature {
            parts.append("consensus \(store.formatter.temperature(temp.median))")
            if temp.count >= 2 {
                parts.append("range \(store.formatter.temperature(temp.min)) to \(store.formatter.temperature(temp.max)) across \(temp.count) models")
            }
        }
        if let conf = summary.confidence {
            parts.append("\(conf.label) agreement")
        }
        if store.weightConsensusByAccuracy && store.comparison?.isAccuracyWeighted == true {
            parts.append("weighted by local accuracy")
        }
        if let nowcast = store.rainNowcast {
            let countdown = ConsensusEngine.formatNowcastCountdown(minutes: nowcast.minutesUntilStart)
            parts.append("\(nowcast.intensityTier.label) rain \(countdown), \(nowcast.rainyModels) of \(nowcast.totalModels) models")
        } else if let rain = summary.rainOutlook, rain.rainyModels > 0 {
            parts.append(UnitFormatter.modelsSeeRain(rain.rainyModels, of: rain.totalModels) + " in the next 12 hours")
        }
        return parts.joined(separator: ", ")
    }

    // MARK: - Insights Strip

    private var insightsStrip: some View {
        let layout = useHorizontalInsights ? AnyLayout(HStackLayout(spacing: 12)) : AnyLayout(VStackLayout(spacing: 10))
        return layout {
            if let window = store.outdoorWindow {
                outdoorWindowCard(window)
            }

            if let split = store.biggestSplit,
               let high = WeatherModel.named(split.highestModelID),
               let low = WeatherModel.named(split.lowestModelID) {
                Button {
                    store.scrubber.scrubbedHour = split.index
                } label: {
                    HStack(spacing: 10) {
                        Image(systemName: "arrow.triangle.branch")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(IOSTheme.warning(scheme))
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Biggest split · \(store.timeLabels.dayTime(split.time))")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                                .fixedSize(horizontal: false, vertical: true)
                            Text("\(high.shortName) vs \(low.shortName) · \(store.formatter.delta(split.spread, metric: split.metric))")
                                .font(.subheadline.weight(.semibold))
                                .monospacedDigit()
                                .foregroundStyle(.primary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        Spacer(minLength: 4)
                        Image(systemName: "arrow.up.right")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .accessibilityHidden(true)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(IOSTheme.elevated(scheme))
                    )
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Biggest model split at \(store.timeLabels.dayTime(split.time)): \(high.name) versus \(low.name), spread \(store.formatter.delta(split.spread, metric: split.metric))")
                .accessibilityHint("Double-tap to jump chart to this hour.")
            }
        }
    }

    private func outdoorWindowCard(_ window: OutdoorWindow) -> some View {
        let presetMenu = Menu {
            ForEach(OutdoorPreset.allCases, id: \.self) { preset in
                Button {
                    store.outdoorPreset = preset
                } label: {
                    Label(preset.label, systemImage: preset == store.outdoorPreset ? "checkmark" : preset.symbolName)
                }
            }
        } label: {
            Text(store.outdoorPreset.label)
                .font(.caption.weight(.medium))
                .foregroundStyle(.secondary)
                .padding(.horizontal, 9)
                .padding(.vertical, 5)
                .background(Capsule().fill(IOSTheme.subtleFill(scheme)))
        }
        .accessibilityLabel("Outdoor activity preset, \(store.outdoorPreset.label)")
        .accessibilityHint("Double-tap to choose a different outdoor preset.")

        let textContent = VStack(alignment: .leading, spacing: 2) {
            Text(window.preset.windowTitle)
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            Text(store.timeLabels.range(from: window.start, to: window.end))
                .font(.subheadline.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(.primary)
                .fixedSize(horizontal: false, vertical: true)
        }

        return Group {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 8) {
                    HStack(alignment: .top, spacing: 10) {
                        Image(systemName: window.preset.symbolName)
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(IOSTheme.color(for: window.confidence, scheme: scheme))
                            .accessibilityHidden(true)
                        textContent
                    }
                    presetMenu
                }
            } else {
                HStack(spacing: 10) {
                    Image(systemName: window.preset.symbolName)
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(IOSTheme.color(for: window.confidence, scheme: scheme))
                        .accessibilityHidden(true)
                    textContent
                    Spacer(minLength: 4)
                    presetMenu
                }
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(IOSTheme.elevated(scheme))
        )
    }

    // MARK: - Severe Advisory Strip

    private func advisoryBanner(_ advisory: WeatherAdvisory) -> some View {
        let tint = IOSTheme.severityColor(advisory.severity, scheme: scheme)
        let extraCount = max(store.advisories.count - 1, 0)
        return HStack(alignment: .top, spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.subheadline)
                .foregroundStyle(tint)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text("\(advisory.isOfficial ? advisory.source : advisory.severity.label) · \(advisory.title)")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(tint)
                        .fixedSize(horizontal: false, vertical: true)
                    if extraCount > 0 {
                        Text("+\(extraCount)")
                            .font(.caption2.weight(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(tint)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 1.5)
                            .background(Capsule().fill(tint.opacity(scheme == .dark ? 0.22 : 0.14)))
                    }
                }
                Text(advisory.summary)
                    .font(.footnote)
                    .foregroundStyle(.primary)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 3)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
        .padding(12)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(tint.opacity(scheme == .dark ? 0.14 : 0.09))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .strokeBorder(tint.opacity(contrast == .increased ? 0.6 : 0.35), lineWidth: contrast == .increased ? 1 : 0.75)
        )
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(ChartLayout.severeAdvisorySummary(advisories: store.advisories, timeLabels: store.timeLabels))
    }

    // MARK: - Loading & Error States

    private var loadingState: some View {
        VStack(spacing: 12) {
            ProgressView()
            Text("Fetching weather models…")
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, minHeight: 280)
    }

    private var emptyOrErrorState: some View {
        VStack(spacing: 12) {
            Image(systemName: "cloud.slash")
                .font(.largeTitle)
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
            Text(store.failure?.message ?? "No forecast loaded yet.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button("Retry") {
                store.refresh(force: true)
            }
            .buttonStyle(.bordered)
        }
        .frame(maxWidth: .infinity, minHeight: 280)
    }
}

/// Isolated model-chips strip observing `IOSScrubber` directly so tapping chips and dragging
/// the chart immediately updates focused rings & scrubbed values without re-rendering all of `ModelsView`.
private struct ModelChipsBar: View {
    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var scrubber: IOSScrubber

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast

    var body: some View {
        let hour = scrubber.scrubbedHour ?? 0
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(store.applicableModels) { model in
                    let isEnabled = store.isModelEnabled(model.id)
                    let isFocused = scrubber.focusedModelID == model.id
                    let currentValue = store.activeChartComparison?.sample(model.id, at: hour)?[store.metric]
                    let status = store.statuses[model.id]

                    Button {
                        if isEnabled {
                            scrubber.toggleModelFocus(model.id)
                        } else {
                            store.toggleModel(model.id)
                        }
                    } label: {
                        HStack(spacing: 6) {
                            Circle()
                                .fill(isEnabled ? model.color(scheme) : Color.secondary.opacity(0.35))
                                .frame(width: 7, height: 7)
                                .accessibilityHidden(true)
                            Text(model.shortName)
                                .font(.footnote.weight(isFocused ? .semibold : .medium))
                                .foregroundStyle(isEnabled ? .primary : .secondary)
                                .fixedSize(horizontal: true, vertical: false)
                            if let val = currentValue, val.isFinite, isEnabled {
                                Text(store.formatter.compact(val, metric: store.metric))
                                    .font(.caption.weight(.medium))
                                    .monospacedDigit()
                                    .foregroundStyle(.secondary)
                                    .fixedSize(horizontal: true, vertical: false)
                            } else if case .needsKey = status {
                                Image(systemName: "key.fill")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            } else if case .loading = status {
                                ProgressView()
                                    .controlSize(.mini)
                            }
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .frame(minHeight: 34)
                        .background(
                            Capsule()
                                .fill(isFocused ? model.color(scheme).opacity(0.16) : IOSTheme.subtleFill(scheme))
                        )
                        .overlay(
                            Capsule()
                                .strokeBorder(
                                    isFocused ? model.color(scheme) : IOSTheme.hairline(scheme, contrast: contrast),
                                    lineWidth: isFocused ? 1.2 : (contrast == .increased ? 1 : 0.5)
                                )
                        )
                        .opacity(isEnabled ? 1.0 : 0.55)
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
                    .accessibilityHint(isEnabled ? "Double-tap to focus or clear focus. Long-press to hide." : "Double-tap to enable this model.")
                    .accessibilityAddTraits(isFocused ? .isSelected : [])
                }
            }
            .padding(.vertical, 2)
        }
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
            if let value, value.isFinite {
                parts.append(store.formatter.detailed(value, metric: store.metric))
            } else if case .needsKey = status {
                parts.append("needs API key")
            } else if case .loading = status {
                parts.append("loading")
            }
            parts.append(isFocused ? "focused" : "enabled")
        }
        return parts.joined(separator: ", ")
    }
}
