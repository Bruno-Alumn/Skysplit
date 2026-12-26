// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Primary Models screen: consensus hero readout, model chips, metric switcher,
/// custom Canvas chart, outdoor/divergence insights, 24h rain & 7-day outlook, hourly matrix, and atmosphere/solar.
/// Adapts seamlessly from single-column iPhone to spacious 2-column iPadOS detail layout.
struct ModelsView: View {
    @ObservedObject var store: IOSWeatherStore
    let isRegularWidth: Bool

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: IOSTheme.sectionSpacing) {
                if let summary = store.summary, let chartComparison = store.activeChartComparison {
                    if !store.advisories.isEmpty {
                        advisoryBanner(store.advisories[0])
                    }

                    heroHeader(summary)

                    modelChipsRow

                    VStack(alignment: .leading, spacing: 14) {
                        HStack(spacing: 10) {
                            IOSSegmentedBar(items: Metric.allCases, selection: $store.metric) { $0.title }
                            if let dayIdx = store.selectedDayIndex, store.days.indices.contains(dayIdx) {
                                Button {
                                    store.toggleDaySelection(at: dayIdx)
                                } label: {
                                    HStack(spacing: 4) {
                                        Text(store.timeLabels.weekday(store.days[dayIdx].start))
                                        Image(systemName: "xmark")
                                            .font(.system(size: 9, weight: .bold))
                                    }
                                    .font(.system(size: 12, weight: .semibold))
                                    .padding(.horizontal, 10)
                                    .frame(height: 32)
                                    .background(Capsule().fill(IOSTheme.accent(scheme).opacity(0.14)))
                                    .foregroundStyle(IOSTheme.accent(scheme))
                                }
                                .buttonStyle(.plain)
                            }
                        }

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

                    if isRegularWidth {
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
            .padding(.horizontal, isRegularWidth ? 28 : IOSTheme.horizontalPadding)
            .padding(.top, 12)
            .padding(.bottom, 32)
        }
        .background(IOSTheme.background(scheme))
        .refreshable {
            store.refresh(force: true)
        }
    }

    // MARK: - Hero Consensus Header

    private func heroHeader(_ summary: ConsensusSummary) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .center, spacing: 14) {
                if let temp = summary.temperature {
                    Text(store.formatter.temperature(temp.median))
                        .font(.system(size: isRegularWidth ? 64 : 56, weight: .light))
                        .monospacedDigit()
                        .tracking(-1.5)
                        .foregroundStyle(.primary)
                }

                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 6) {
                        Image(systemName: summary.symbolName)
                            .symbolRenderingMode(.hierarchical)
                            .font(.system(size: 19))
                            .foregroundStyle(.primary)
                        if let conf = summary.confidence {
                            HStack(spacing: 5) {
                                Circle()
                                    .fill(IOSTheme.color(for: conf, scheme: scheme))
                                    .frame(width: 7, height: 7)
                                Text("\(conf.label) agreement")
                                    .font(.system(size: 13.5, weight: .semibold))
                                    .foregroundStyle(IOSTheme.color(for: conf, scheme: scheme))
                            }
                        }
                    }

                    HStack(spacing: 8) {
                        if let temp = summary.temperature, temp.count >= 2 {
                            Text("\(store.formatter.temperature(temp.min))–\(store.formatter.temperature(temp.max))")
                                .font(.system(size: 13.5, weight: .medium))
                                .monospacedDigit()
                                .foregroundStyle(.secondary)
                            Text("·")
                                .foregroundStyle(.tertiary)
                            Text("\(temp.count) models")
                                .font(.system(size: 13.5))
                                .foregroundStyle(.secondary)
                        }
                        if store.weightConsensusByAccuracy && store.comparison?.isAccuracyWeighted == true {
                            Text("· Weighted")
                                .font(.system(size: 12.5, weight: .medium))
                                .foregroundStyle(IOSTheme.accent(scheme))
                        }
                    }

                    if let nowcast = store.rainNowcast {
                        let countdown = ConsensusEngine.formatNowcastCountdown(minutes: nowcast.minutesUntilStart)
                        Text("\(nowcast.intensityTier.label) rain \(countdown) · \(nowcast.rainyModels)/\(nowcast.totalModels) models")
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(IOSTheme.rain(scheme))
                    } else if let rain = summary.rainOutlook, rain.rainyModels > 0 {
                        Text(UnitFormatter.modelsSeeRain(rain.rainyModels, of: rain.totalModels) + " in next 12h")
                            .font(.system(size: 12.5))
                            .foregroundStyle(IOSTheme.rain(scheme))
                    }
                }

                Spacer(minLength: 0)
            }
        }
        .accessibilityElement(children: .combine)
    }

    // MARK: - Model Chips

    private var modelChipsRow: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(store.applicableModels) { model in
                    let isEnabled = store.isModelEnabled(model.id)
                    let isFocused = store.scrubber.focusedModelID == model.id
                    let currentValue = store.comparison?.sample(model.id, at: store.scrubber.scrubbedHour ?? 0)?[store.metric]
                    let status = store.statuses[model.id]

                    Button {
                        if isEnabled {
                            store.scrubber.toggleModelFocus(model.id)
                        } else {
                            store.toggleModel(model.id)
                        }
                    } label: {
                        HStack(spacing: 6) {
                            Circle()
                                .fill(isEnabled ? model.color(scheme) : Color.secondary.opacity(0.35))
                                .frame(width: 7, height: 7)
                            Text(model.shortName)
                                .font(.system(size: 12.5, weight: isFocused ? .semibold : .medium))
                                .foregroundStyle(isEnabled ? .primary : .secondary)
                            if let val = currentValue, isEnabled {
                                Text(store.formatter.compact(val, metric: store.metric))
                                    .font(.system(size: 12, weight: .medium))
                                    .monospacedDigit()
                                    .foregroundStyle(.secondary)
                            } else if case .needsKey = status {
                                Image(systemName: "key.fill")
                                    .font(.system(size: 9))
                                    .foregroundStyle(.secondary)
                            } else if case .loading = status {
                                ProgressView()
                                    .controlSize(.mini)
                            }
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(
                            Capsule()
                                .fill(isFocused ? model.color(scheme).opacity(0.16) : IOSTheme.subtleFill(scheme))
                        )
                        .overlay(
                            Capsule()
                                .strokeBorder(
                                    isFocused ? model.color(scheme) : IOSTheme.hairline(scheme, contrast: contrast),
                                    lineWidth: isFocused ? 1 : 0.5
                                )
                        )
                        .opacity(isEnabled ? 1.0 : 0.5)
                    }
                    .buttonStyle(.plain)
                    .contextMenu {
                        Button(isEnabled ? "Hide \(model.name)" : "Show \(model.name)") {
                            store.toggleModel(model.id)
                        }
                        if isEnabled {
                            Button(isFocused ? "Clear Focus" : "Focus \(model.name) vs Consensus") {
                                store.scrubber.toggleModelFocus(model.id)
                            }
                        }
                    }
                    .accessibilityLabel("\(model.name), \(isEnabled ? "enabled" : "hidden")")
                }
            }
        }
    }

    // MARK: - Insights Strip

    private var insightsStrip: some View {
        let layout = isRegularWidth ? AnyLayout(HStackLayout(spacing: 12)) : AnyLayout(VStackLayout(spacing: 10))
        return layout {
            if let window = store.outdoorWindow {
                HStack(spacing: 10) {
                    Image(systemName: window.preset.symbolName)
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(IOSTheme.color(for: window.confidence, scheme: scheme))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(window.preset.windowTitle)
                            .font(.system(size: 11.5, weight: .semibold))
                            .foregroundStyle(.secondary)
                        Text(store.timeLabels.range(from: window.start, to: window.end))
                            .font(.system(size: 13.5, weight: .semibold))
                            .monospacedDigit()
                            .foregroundStyle(.primary)
                    }
                    Spacer()
                    Menu {
                        ForEach(OutdoorPreset.allCases, id: \.self) { preset in
                            Button {
                                store.outdoorPreset = preset
                            } label: {
                                Label(preset.label, systemImage: preset == store.outdoorPreset ? "checkmark" : preset.symbolName)
                            }
                        }
                    } label: {
                        Text(store.outdoorPreset.label)
                            .font(.system(size: 11.5, weight: .medium))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 4)
                            .background(Capsule().fill(IOSTheme.subtleFill(scheme)))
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

            if let split = store.biggestSplit,
               let high = WeatherModel.named(split.highestModelID),
               let low = WeatherModel.named(split.lowestModelID) {
                Button {
                    store.scrubber.scrubbedHour = split.index
                } label: {
                    HStack(spacing: 10) {
                        Image(systemName: "arrow.triangle.branch")
                            .font(.system(size: 14, weight: .medium))
                            .foregroundStyle(IOSTheme.warning(scheme))
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Biggest split · \(store.timeLabels.dayTime(split.time))")
                                .font(.system(size: 11.5, weight: .semibold))
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                            Text("\(high.shortName) vs \(low.shortName) · \(store.formatter.delta(split.spread, metric: split.metric))")
                                .font(.system(size: 13.5, weight: .semibold))
                                .monospacedDigit()
                                .foregroundStyle(.primary)
                        }
                        Spacer()
                        Image(systemName: "arrow.up.right")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(.tertiary)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(IOSTheme.elevated(scheme))
                    )
                }
                .buttonStyle(.plain)
            }
        }
    }

    // MARK: - Severe Advisory Strip

    private func advisoryBanner(_ advisory: WeatherAdvisory) -> some View {
        let tint = IOSTheme.severityColor(advisory.severity, scheme: scheme)
        return HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 14))
                .foregroundStyle(tint)
            VStack(alignment: .leading, spacing: 2) {
                Text("\(advisory.isOfficial ? advisory.source : advisory.severity.label) · \(advisory.title)")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(tint)
                Text(advisory.summary)
                    .font(.system(size: 12))
                    .foregroundStyle(.primary)
                    .lineLimit(2)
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
                .strokeBorder(tint.opacity(0.35), lineWidth: 0.75)
        )
    }

    // MARK: - Loading & Error States

    private var loadingState: some View {
        VStack(spacing: 12) {
            ProgressView()
            Text("Fetching weather models…")
                .font(.system(size: 14))
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, minHeight: 280)
    }

    private var emptyOrErrorState: some View {
        VStack(spacing: 12) {
            Image(systemName: "cloud.slash")
                .font(.system(size: 32))
                .foregroundStyle(.secondary)
            Text(store.failure?.message ?? "No forecast loaded yet.")
                .font(.system(size: 14))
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
