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

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let columns = comparison.columns(stepHours: stepHours, timeZone: timeZone)
        VStack(alignment: .leading, spacing: 10) {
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
        let titleView = Text("Hourly Comparison")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.secondary)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)
        let stepToggle = IOSSegmentedBar(items: [1, 3], selection: $stepHours, compact: true) { "\($0)h" }

        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 8) {
                titleView
                stepToggle
            }
        } else {
            HStack {
                titleView
                Spacer()
                stepToggle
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
    @ScaledMetric(relativeTo: .caption) private var scaledLabelWidth: CGFloat = 78
    @ScaledMetric(relativeTo: .caption) private var scaledCellWidth: CGFloat = 52
    @ScaledMetric(relativeTo: .caption) private var scaledHeaderHeight: CGFloat = 24
    @ScaledMetric(relativeTo: .caption) private var scaledRowHeight: CGFloat = 28

    private var modelLabelWidth: CGFloat { min(scaledLabelWidth, 132) }
    private var cellWidth: CGFloat { min(scaledCellWidth, 88) }
    private var headerHeight: CGFloat { min(scaledHeaderHeight, 38) }
    private var rowHeight: CGFloat { min(scaledRowHeight, 44) }

    var body: some View {
        HStack(alignment: .top, spacing: 0) {
            // Pinned left model names column
            VStack(alignment: .leading, spacing: 2) {
                Color.clear
                    .frame(width: modelLabelWidth, height: headerHeight)
                    .accessibilityHidden(true)
                Text("Consensus")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
                    .frame(width: modelLabelWidth, height: rowHeight, alignment: .leading)
                ForEach(modelIDs, id: \.self) { id in
                    if let model = WeatherModel.named(id) {
                        let isFocused = scrubber.focusedModelID == id
                        Button {
                            scrubber.toggleModelFocus(id)
                        } label: {
                            HStack(spacing: 5) {
                                Circle()
                                    .fill(model.color(scheme))
                                    .frame(width: 6, height: 6)
                                    .accessibilityHidden(true)
                                Text(model.shortName)
                                    .font(.caption.weight(isFocused ? .semibold : .regular))
                                    .foregroundStyle(.primary)
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.75)
                            }
                            .frame(width: modelLabelWidth, height: rowHeight, alignment: .leading)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("\(model.name), \(isFocused ? "focused" : "tap to focus")")
                        .accessibilityAddTraits(isFocused ? .isSelected : [])
                    }
                }
            }

            // Horizontally scrolling hour columns
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 2) {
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
                                    .minimumScaleFactor(0.75)
                                    .foregroundStyle(isSelected ? IOSTheme.accent(scheme) : .secondary)
                                    .frame(width: cellWidth, height: headerHeight)

                                // Consensus cell
                                cell(
                                    rawValue: col.consensus.envelopes[metric]?.median,
                                    isConsensus: true,
                                    isHighlighted: isSelected
                                )

                                // Per-model cells
                                ForEach(modelIDs, id: \.self) { id in
                                    cell(
                                        rawValue: col.samples[id]?[metric],
                                        isConsensus: false,
                                        isHighlighted: isSelected
                                    )
                                }
                            }
                            .background(
                                RoundedRectangle(cornerRadius: 6, style: .continuous)
                                    .strokeBorder(isSelected ? IOSTheme.accent(scheme) : Color.clear, lineWidth: 1)
                            )
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(columnAccessibilityLabel(timeText: timeText, column: col))
                        .accessibilityAddTraits(isSelected ? .isSelected : [])
                    }
                }
            }
        }
    }

    private func columnAccessibilityLabel(timeText: String, column: Comparison.Column) -> String {
        var parts = [timeText]
        if let med = column.consensus.envelopes[metric]?.median, med.isFinite {
            parts.append("consensus \(formatter.detailed(med, metric: metric))")
        }
        let modelReads: [String] = modelIDs.prefix(4).compactMap { id in
            guard let model = WeatherModel.named(id),
                  let raw = column.samples[id]?[metric],
                  raw.isFinite else { return nil }
            return "\(model.shortName) \(formatter.compact(raw, metric: metric))"
        }
        if !modelReads.isEmpty {
            parts.append(modelReads.joined(separator: ", "))
        }
        return parts.joined(separator: ", ")
    }

    private func cell(rawValue: Double?, isConsensus: Bool, isHighlighted: Bool) -> some View {
        let safeValue = rawValue.flatMap { $0.isFinite ? $0 : nil }
        let text = safeValue.map { formatter.compact($0, metric: metric) } ?? "—"
        let fill = safeValue.map { IOSTheme.cellColor(metric: metric, value: $0, scheme: scheme) } ?? .clear
        return Text(text)
            .font(.caption.weight(isConsensus || isHighlighted ? .semibold : .regular))
            .monospacedDigit()
            .lineLimit(1)
            .minimumScaleFactor(0.75)
            .foregroundStyle(safeValue == nil ? .secondary : .primary)
            .frame(width: cellWidth, height: rowHeight)
            .background(
                RoundedRectangle(cornerRadius: 5, style: .continuous)
                    .fill(fill)
            )
    }
}
