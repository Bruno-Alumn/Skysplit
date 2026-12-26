// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Compact hourly model-by-model tabular matrix synced with the chart scrubber.
struct HourlyMatrixView: View {
    let comparison: Comparison
    let metric: Metric
    @Binding var stepHours: Int
    let formatter: UnitFormatter
    let labels: TimeLabels
    let timeZone: TimeZone
    @ObservedObject var scrubber: IOSScrubber

    @Environment(\.colorScheme) private var scheme

    private var columns: [Comparison.Column] {
        comparison.columns(stepHours: stepHours, timeZone: timeZone)
    }

    private let modelLabelWidth: CGFloat = 78
    private let cellWidth: CGFloat = 46

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Hourly Comparison")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                    .tracking(0.5)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                IOSSegmentedBar(items: [1, 3], selection: $stepHours, compact: true) { "\($0)h" }
            }

            HStack(alignment: .top, spacing: 0) {
                // Pinned left model names column
                VStack(alignment: .leading, spacing: 2) {
                    Text("")
                        .frame(height: 24)
                    Text("Consensus")
                        .font(.system(size: 11.5, weight: .semibold))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                        .frame(width: modelLabelWidth, height: 28, alignment: .leading)
                    ForEach(comparison.modelIDs, id: \.self) { id in
                        if let model = WeatherModel.named(id) {
                            HStack(spacing: 5) {
                                Circle()
                                    .fill(model.color(scheme))
                                    .frame(width: 6, height: 6)
                                Text(model.shortName)
                                    .font(.system(size: 11.5, weight: scrubber.focusedModelID == id ? .semibold : .regular))
                                    .foregroundStyle(.primary)
                                    .lineLimit(1)
                            }
                            .frame(width: modelLabelWidth, height: 28, alignment: .leading)
                            .contentShape(Rectangle())
                            .onTapGesture { scrubber.toggleModelFocus(id) }
                        }
                    }
                }

                // Horizontally scrolling hour columns
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 2) {
                        ForEach(Array(columns.enumerated()), id: \.offset) { colIndex, col in
                            let hourIndex = col.hours.lowerBound
                            let isSelected = scrubber.scrubbedHour.map { col.hours.contains($0) } ?? false
                            VStack(spacing: 2) {
                                Text(colIndex == 0 ? "Now" : labels.hour(col.time))
                                    .font(.system(size: 10.5, weight: isSelected ? .bold : .medium))
                                    .monospacedDigit()
                                    .foregroundStyle(isSelected ? IOSTheme.accent(scheme) : .secondary)
                                    .frame(width: cellWidth, height: 24)

                                // Consensus cell
                                cell(
                                    rawValue: col.consensus.envelopes[metric]?.median,
                                    isConsensus: true,
                                    isHighlighted: isSelected
                                )

                                // Per-model cells
                                ForEach(comparison.modelIDs, id: \.self) { id in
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
                            .onTapGesture {
                                scrubber.scrubbedHour = isSelected ? nil : hourIndex
                            }
                        }
                    }
                }
            }
        }
    }

    private func cell(rawValue: Double?, isConsensus: Bool, isHighlighted: Bool) -> some View {
        let text = rawValue.map { formatter.compact($0, metric: metric) } ?? "—"
        let fill = rawValue.map { IOSTheme.cellColor(metric: metric, value: $0, scheme: scheme) } ?? .clear
        return Text(text)
            .font(.system(size: 11.5, weight: isConsensus || isHighlighted ? .semibold : .regular))
            .monospacedDigit()
            .foregroundStyle(rawValue == nil ? .tertiary : .primary)
            .frame(width: cellWidth, height: 28)
            .background(
                RoundedRectangle(cornerRadius: 5, style: .continuous)
                    .fill(fill)
            )
    }
}
