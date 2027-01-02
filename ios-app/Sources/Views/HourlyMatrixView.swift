// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Compact hourly model-by-model tabular matrix synced with the chart scrubber.
/// Isolates column computation from `scrubber` mutations so dragging across the chart
/// does not recompute `comparison.columns(stepHours:timeZone:)` on every drag tick.
struct HourlyMatrixView: View {
    let comparison: Comparison
    let metric: Metric
    @Binding var stepHours: Int
    let formatter: UnitFormatter
    let labels: TimeLabels
    let timeZone: TimeZone
    let scrubber: IOSScrubber

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let columns = comparison.columns(stepHours: stepHours, timeZone: timeZone)
        VStack(alignment: .leading, spacing: 8) {
            matrixHeader
            HourlyMatrixGridView(
                modelIDs: comparison.modelIDs,
                columns: columns,
                metric: metric,
                formatter: formatter,
                labels: labels,
                scrubber: scrubber
            )
        }
    }

    @ViewBuilder
    private var matrixHeader: some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let titleView = Text("Hourly Comparison ·\u{00A0}\(formatter.unitLabel(for: metric))")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(secondaryInk)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)
        let stepToggle = IOSSegmentedBar(items: [1, 3], selection: $stepHours, compact: true) { "\($0)\u{00A0}h" }

        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 6) {
                titleView
                stepToggle
            }
        } else {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    titleView
                        .fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    stepToggle
                        .fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 6) {
                    titleView
                    stepToggle
                }
            }
        }
    }
}

private struct HourlyMatrixGridView: View {
    let modelIDs: [String]
    let columns: [Comparison.Column]
    let metric: Metric
    let formatter: UnitFormatter
    let labels: TimeLabels
    @ObservedObject var scrubber: IOSScrubber

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.layoutDirection) private var layoutDirection
    @ScaledMetric(relativeTo: .caption) private var scaledLabelWidth: CGFloat = 86
    @ScaledMetric(relativeTo: .caption) private var scaledCellWidth: CGFloat = 45
    @ScaledMetric(relativeTo: .caption) private var scaledHeaderHeight: CGFloat = 22
    @ScaledMetric(relativeTo: .caption) private var scaledRowHeight: CGFloat = 33
    @ScaledMetric(relativeTo: .caption) private var rawModelDotSize: CGFloat = 6.5
    @ScaledMetric(relativeTo: .caption) private var rawHCModelDotSize: CGFloat = 7.5
    @ScaledMetric(relativeTo: .caption) private var rawModelDotGap: CGFloat = 6.0

    private var modelLabelWidth: CGFloat {
        let cap: CGFloat = dynamicTypeSize >= .accessibility3 ? 176 : (dynamicTypeSize.isAccessibilitySize ? 158 : 136)
        return max(86, min(scaledLabelWidth, cap))
    }
    private var cellWidth: CGFloat {
        let cap: CGFloat = dynamicTypeSize >= .accessibility3 ? 108 : (dynamicTypeSize.isAccessibilitySize ? 98 : 84)
        return max(45, min(scaledCellWidth, cap))
    }
    private var headerHeight: CGFloat {
        let cap: CGFloat = dynamicTypeSize >= .accessibility3 ? 58 : (dynamicTypeSize.isAccessibilitySize ? 50 : 36)
        return max(22, min(scaledHeaderHeight, cap))
    }
    private var rowHeight: CGFloat {
        let cap: CGFloat = dynamicTypeSize >= .accessibility3 ? 70 : (dynamicTypeSize.isAccessibilitySize ? 60 : 48)
        return max(32, min(scaledRowHeight, cap))
    }
    private var visualCellHeight: CGFloat { max(28, rowHeight - 4) }
    private var consensusSeparatorHeight: CGFloat { 5 }

    var body: some View {
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let accent = IOSTheme.accent(scheme, contrast: contrast)
        let hairlineColor = IOSTheme.hairline(scheme, contrast: contrast)
        let hairlineHeight = IOSTheme.hairlineWidth(contrast)

        HStack(alignment: .top, spacing: 6) {
            // Pinned left model names column with clean gutter so "• M-France" never touches data cells
            VStack(alignment: .leading, spacing: 2) {
                Color.clear
                    .frame(width: modelLabelWidth, height: headerHeight)
                    .accessibilityHidden(true)
                Text("Consensus")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.68)
                    .frame(width: modelLabelWidth, height: rowHeight, alignment: .leading)
                Rectangle()
                    .fill(hairlineColor)
                    .frame(width: modelLabelWidth, height: hairlineHeight)
                    .padding(.vertical, (consensusSeparatorHeight - hairlineHeight) / 2)
                    .accessibilityHidden(true)
                let dotSize = contrast == .increased
                    ? min(max(rawHCModelDotSize, 7.5), 12.0)
                    : min(max(rawModelDotSize, 6.5), 11.0)
                let dotGap = min(max(rawModelDotGap, 6.0), 10.0)
                ForEach(modelIDs, id: \.self) { id in
                    if let model = WeatherModel.named(id) {
                        let isFocused = scrubber.focusedModelID == id
                        Button {
                            scrubber.toggleModelFocus(id)
                        } label: {
                            HStack(alignment: .center, spacing: dotGap) {
                                Circle()
                                    .fill(model.color(scheme))
                                    .frame(width: dotSize, height: dotSize)
                                    .accessibilityHidden(true)
                                Text(model.shortName)
                                    .font(.caption.weight(isFocused ? .semibold : .regular))
                                    .foregroundStyle(isFocused ? Color.primary : Color.primary.opacity(0.9))
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.68)
                            }
                            .padding(.trailing, 4)
                            .frame(width: modelLabelWidth, height: rowHeight, alignment: .leading)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("\(model.name), \(isFocused ? "focused" : "tap to focus")")
                        .accessibilityAddTraits(isFocused ? .isSelected : [])
                    }
                }
            }

            // Horizontally scrolling hour columns synced to scrubber with subtle trailing edge fade
            ScrollViewReader { proxy in
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 3) {
                        ForEach(Array(columns.enumerated()), id: \.offset) { colIndex, col in
                            let hourIndex = col.hours.lowerBound
                            let isSelected = scrubber.scrubbedHour.map { col.hours.contains($0) } ?? false
                            let timeText = colIndex == 0 ? "Now" : labels.hour(col.time)
                            Button {
                                scrubber.scrubbedHour = isSelected ? nil : hourIndex
                            } label: {
                                VStack(spacing: 2) {
                                    Text(timeText)
                                        .font(.caption2.weight(isSelected ? .bold : .medium))
                                        .monospacedDigit()
                                        .lineLimit(1)
                                        .minimumScaleFactor(0.68)
                                        .foregroundStyle(isSelected ? accent : secondaryInk)
                                        .frame(width: cellWidth, height: headerHeight)

                                    // Consensus cell
                                    cell(
                                        rawValue: col.consensus.envelopes[metric]?.median,
                                        isConsensus: true,
                                        isHighlighted: isSelected
                                    )

                                    Rectangle()
                                        .fill(hairlineColor)
                                        .frame(width: cellWidth, height: hairlineHeight)
                                        .padding(.vertical, (consensusSeparatorHeight - hairlineHeight) / 2)
                                        .accessibilityHidden(true)

                                    // Per-model cells
                                    ForEach(modelIDs, id: \.self) { id in
                                        cell(
                                            rawValue: col.samples[id].flatMap {
                                                ConsensusEngine.sanitizedMetricValue($0, metric: metric)
                                            },
                                            isConsensus: false,
                                            isHighlighted: isSelected
                                        )
                                    }
                                }
                                .background(
                                    RoundedRectangle(cornerRadius: 7, style: .continuous)
                                        .strokeBorder(
                                            isSelected ? accent : Color.clear,
                                            lineWidth: contrast == .increased ? 1.5 : 1
                                        )
                                )
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .id(colIndex)
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel(columnAccessibilityLabel(timeText: timeText, column: col))
                            .accessibilityAddTraits(isSelected ? .isSelected : [])
                        }
                    }
                    .padding(.trailing, 22)
                }
                .onChange(of: scrubber.scrubbedHour) { _, newHour in
                    guard let newHour,
                          let targetIndex = columns.firstIndex(where: { $0.hours.contains(newHour) })
                    else { return }
                    if reduceMotion {
                        proxy.scrollTo(targetIndex, anchor: .center)
                    } else {
                        withAnimation(.easeOut(duration: 0.18)) {
                            proxy.scrollTo(targetIndex, anchor: .center)
                        }
                    }
                }
            }
            .overlay(alignment: .trailing) {
                let canvas = IOSTheme.background(scheme)
                let isRTL = layoutDirection == .rightToLeft
                LinearGradient(
                    stops: [
                        .init(color: canvas.opacity(0.0), location: 0.0),
                        .init(color: canvas.opacity(0.45), location: 0.50),
                        .init(color: canvas.opacity(0.92), location: 0.85),
                        .init(color: canvas, location: 1.0),
                    ],
                    startPoint: isRTL ? .trailing : .leading,
                    endPoint: isRTL ? .leading : .trailing
                )
                .frame(width: 24)
                .allowsHitTesting(false)
            }
        }
    }

    private func columnAccessibilityLabel(timeText: String, column: Comparison.Column) -> String {
        var parts = [timeText]
        if let med = column.consensus.envelopes[metric]?.median, med.isFinite {
            parts.append("consensus \(formatter.detailed(med, metric: metric))")
        }
        let modelReads: [String] = modelIDs.compactMap { id in
            guard let model = WeatherModel.named(id),
                  let sample = column.samples[id],
                  let raw = ConsensusEngine.sanitizedMetricValue(sample, metric: metric) else { return nil }
            return "\(model.shortName) \(formatter.chipValue(raw, metric: metric))"
        }
        if !modelReads.isEmpty {
            parts.append(modelReads.joined(separator: ", "))
        }
        return parts.joined(separator: ", ")
    }

    private func cell(rawValue: Double?, isConsensus: Bool, isHighlighted: Bool) -> some View {
        let safeValue = rawValue.flatMap { $0.isFinite ? $0 : nil }
        let text = safeValue.map { formatter.matrixCell($0, metric: metric) } ?? "—"
        let wash = safeValue.map { IOSTheme.cellColor(metric: metric, value: $0, scheme: scheme) } ?? .clear

        return ZStack {
            RoundedRectangle(cornerRadius: 6, style: .continuous)
                .fill(wash)
                .overlay(
                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                        .strokeBorder(
                            isConsensus
                                ? IOSTheme.hairline(scheme, contrast: contrast)
                                : (contrast == .increased ? IOSTheme.hairline(scheme, contrast: contrast).opacity(0.6) : Color.clear),
                            lineWidth: isConsensus ? IOSTheme.hairlineWidth(contrast) : (contrast == .increased ? 0.5 : 0)
                        )
                )

            Text(text)
                .font(.caption.weight(isConsensus || isHighlighted ? .semibold : .regular))
                .monospacedDigit()
                .lineLimit(1)
                .minimumScaleFactor(0.70)
                .foregroundStyle(safeValue == nil ? IOSTheme.secondaryInk(scheme, contrast: contrast) : .primary)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
        .frame(width: cellWidth, height: visualCellHeight)
        .frame(width: cellWidth, height: rowHeight)
    }
}
