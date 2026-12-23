// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// One row per day: how much models agree, how many see rain, and how cold and warm it gets.
struct DailyOutlookSection: View {
    @ObservedObject var store: WeatherStore

    var body: some View {
        let days = store.days
        if !days.isEmpty {
            VStack(spacing: 8) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text("Days ahead").font(.system(size: 13, weight: .semibold))
                    Text("Low to high, faint where models differ")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                    Spacer(minLength: 0)
                }
                .lineLimit(1)

                VStack(spacing: 0) {
                    let scale = Self.scale(of: days)
                    ForEach(days, id: \.hours.lowerBound) { day in
                        DayRow(
                            scrubber: store.scrubber,
                            day: day,
                            scale: scale,
                            isInChart: day.hours.lowerBound < (store.comparison?.grid.size ?? 0),
                            formatter: store.formatter,
                            labels: store.timeLabels
                        )
                    }
                }
                .padding(4)
                .card()
            }
        }
    }

    /// Shared by all rows, so that bars can be compared. In °C.
    private static func scale(of days: [DailyOutlook]) -> ClosedRange<Double>? {
        guard let lower = days.compactMap({ $0.low?.min }).min(), let upper = days.compactMap({ $0.high?.max }).max()
        else { return nil }
        return lower...upper
    }
}

/// Clicking a day selects its first hour in the chart and the matrix.
private struct DayRow: View {
    @ObservedObject var scrubber: Scrubber
    let day: DailyOutlook
    let scale: ClosedRange<Double>?
    /// The chart stops before the last days, which can't be selected.
    let isInChart: Bool
    let formatter: UnitFormatter
    let labels: TimeLabels

    @Environment(\.colorScheme) private var scheme
    @State private var isHovered = false

    var body: some View {
        Button {
            if isInChart { scrubber.togglePin(day.hours.lowerBound) }
        } label: {
            HStack(spacing: 8) {
                name.frame(width: 76, alignment: .leading)
                dot
                rain.frame(width: 38, alignment: .leading)
                Text(day.low.map { formatter.temperature($0.median) } ?? "–")
                    .foregroundStyle(.secondary)
                    .frame(width: 32, alignment: .trailing)
                bar
                Text(day.high.map { formatter.temperature($0.median) } ?? "–")
                    .fontWeight(.semibold)
                    .frame(width: 32, alignment: .leading)
            }
            .font(.system(size: 12))
            .monospacedDigit()
            .lineLimit(1)
            .padding(.leading, 8)
            .padding(.trailing, 4)
            .frame(height: 30)
            .background(
                RoundedRectangle(cornerRadius: 7, style: .continuous)
                    .fill(isSelected ? Color.accentColor.opacity(0.14) : Color.primary.opacity(isHovered ? 0.06 : 0))
            )
            .overlay(
                RoundedRectangle(cornerRadius: 7, style: .continuous)
                    .strokeBorder(Color.accentColor.opacity(isSelected ? 1 : 0), lineWidth: 1)
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .onHover { isHovered = $0 && isInChart }
        .help(([dayName] + details).joined(separator: "\n"))
        .accessibilityLabel(([dayName] + details).joined(separator: ", "))
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    private var isSelected: Bool { scrubber.pinned == day.hours.lowerBound }
    private var isToday: Bool { day.hours.lowerBound == 0 }

    /// The forecast stops before the end of the day, whose high and low may be yet to come.
    private var isCut: Bool { labels.isSameDay(day.start, day.end) }

    private var name: some View {
        HStack(alignment: .firstTextBaseline, spacing: 4) {
            Text(isToday ? "Today" : labels.weekday(day.start)).fontWeight(.medium)
            if isCut {
                Text("to \(labels.time(day.end))")
                    .font(.system(size: 10))
                    .foregroundStyle(.secondary)
                    .minimumScaleFactor(0.8)
            }
        }
    }

    /// The tooltip and VoiceOver name the level, as color alone doesn't tell it to everyone.
    private var dot: some View {
        ZStack {
            if let confidence = day.confidence {
                Circle().fill(Theme.color(for: confidence, scheme: scheme))
            } else {
                Circle().strokeBorder(Color.secondary, lineWidth: 1)
            }
        }
        .frame(width: 8, height: 8)
    }

    @ViewBuilder
    private var rain: some View {
        if let rain = day.rain {
            HStack(spacing: 3) {
                Image(systemName: rain.rainyModels > 0 ? "drop.fill" : "drop")
                    .font(.system(size: 9, weight: .semibold))
                    .foregroundStyle(rain.rainyModels > 0 ? Theme.rain(scheme) : .secondary)
                Text("\(rain.rainyModels)/\(rain.totalModels)").font(.system(size: 11))
            }
            .opacity(rain.rainyModels > 0 ? 1 : 0.55)
        } else {
            Text("–").foregroundStyle(.secondary)
        }
    }

    private var bar: some View {
        GeometryReader { proxy in
            if let low = day.low, let high = day.high, let scale {
                let width = proxy.size.width
                segment(low.min, high.max, scale, width).fill(Theme.brandMiddle.opacity(scheme == .dark ? 0.38 : 0.24))
                segment(low.median, high.median, scale, width).fill(scheme == .dark ? Theme.brandEnd : Theme.brandMiddle)
            }
        }
        .frame(height: 6)
    }

    private func segment(_ from: Double, _ to: Double, _ scale: ClosedRange<Double>, _ width: CGFloat) -> Path {
        let span = max(scale.upperBound - scale.lowerBound, 0.1)
        // A day whose temperature hardly changes still gets a dot.
        let length = max(width * (to - from) / span, 6)
        let x = min(width * (from - scale.lowerBound) / span, width - length)
        return Path(roundedRect: CGRect(x: x, y: 0, width: length, height: 6), cornerRadius: 3)
    }

    // MARK: Words

    private var dayName: String {
        let name = isToday ? "Rest of today" : labels.weekday(day.start)
        return isCut ? "\(name) until \(labels.time(day.end))" : name
    }

    private var details: [String] {
        var details = [day.confidence.map { "\($0.label) agreement" } ?? "One model, nothing to compare"]
        if let rain = day.rain {
            let amount = day.precipitation.map { ", \(formatter.detailed($0, metric: .rain))" } ?? ""
            details.append("\(rain.rainyModels) of \(rain.totalModels) models see rain\(amount)")
        }
        if let low = day.low { details.append("Low \(values(low))") }
        if let high = day.high { details.append("High \(values(high))") }
        return details
    }

    /// "12.3° (11.0° to 13.4°)"
    private func values(_ envelope: Envelope) -> String {
        let median = formatter.temperature(envelope.median, decimals: 1)
        guard envelope.count >= 2 else { return median }
        return "\(median) (\(formatter.temperature(envelope.min, decimals: 1))"
            + " to \(formatter.temperature(envelope.max, decimals: 1)))"
    }
}
