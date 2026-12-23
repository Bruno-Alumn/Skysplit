// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// When each model sees rain, one strip of hours per model.
struct RainTimelineSection: View {
    @ObservedObject var store: WeatherStore

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        if let timeline = store.rainTimeline, !timeline.rows.isEmpty {
            VStack(spacing: 8) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text("Rain timeline").font(.system(size: 13, weight: .semibold))
                    Spacer(minLength: 0)
                    RainHourLabel(
                        scrubber: store.scrubber,
                        timeline: timeline,
                        grid: store.comparison?.grid,
                        labels: store.timeLabels
                    )
                }
                .lineLimit(1)

                VStack(alignment: .leading, spacing: 8) {
                    Text(timeline.headline?.text(store.timeLabels) ?? "One model, nothing to compare")
                        .font(.system(size: 12, weight: .medium))
                        .monospacedDigit()
                    // Strips without any rain would not tell more than the line above.
                    if !timeline.isDry, let grid = store.comparison?.grid {
                        RainStrips(
                            data: RainStripsData(timeline: timeline, grid: grid, labels: store.timeLabels, scheme: scheme),
                            scrubber: store.scrubber
                        )
                    }
                    if !timeline.isDry {
                        legend(hasGaps: timeline.rows.contains { $0.amounts.contains { $0 == nil } })
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(10)
                .card()
            }
        }
    }

    private func legend(hasGaps: Bool) -> some View {
        HStack(spacing: 12) {
            item("Dry", amount: 0)
            item("Light", amount: 0.2)
            item("Heavy", amount: 6)
            if hasGaps { item("No data", amount: nil) }
        }
        .font(.system(size: 10))
        .foregroundStyle(.secondary)
        .accessibilityHidden(true)
    }

    private func item(_ name: String, amount: Double?) -> some View {
        HStack(spacing: 5) {
            Canvas { context, size in
                RainStrip.drawCell(&context, amount: amount, rect: CGRect(origin: .zero, size: size), scheme: scheme)
            }
            .frame(width: 10, height: 10)
            Text(name)
        }
    }
}

/// "Wed 15:00 · 3/6 see rain", for the hour under the pointer or the selected one.
private struct RainHourLabel: View {
    @ObservedObject var scrubber: Scrubber
    let timeline: RainTimeline
    let grid: TimeGrid?
    let labels: TimeLabels

    var body: some View {
        if let hour = scrubber.hour, timeline.hours.contains(hour), let grid {
            Text("\(labels.dayTime(grid.time(at: hour))) · \(models(at: hour))")
                .font(.system(size: 11))
                .monospacedDigit()
                .foregroundStyle(.secondary)
        }
    }

    private func models(at hour: Int) -> String {
        timeline.agreement[hour].map { "\($0.rainyModels)/\($0.totalModels) see rain" } ?? "no data"
    }
}

private struct RainStripsData: Equatable {
    let timeline: RainTimeline
    let grid: TimeGrid
    let labels: TimeLabels
    let scheme: ColorScheme

    static let labelWidth: CGFloat = 70
    static let rowHeight: CGFloat = 18
    static let axisHeight: CGFloat = 14

    func hour(at x: CGFloat, width: CGFloat) -> Int? {
        guard width > 0, !timeline.hours.isEmpty else { return nil }
        let hour = Int((x / width * CGFloat(timeline.hours.count)).rounded(.down))
        return min(max(hour, 0), timeline.hours.count - 1)
    }

    /// "ECMWF IFS: rain 15:00 to 18:00, no data for 2 hours"
    func spoken(_ row: RainTimeline.Row) -> String {
        let ranges = row.rainyRanges.map { range in
            "\(labels.time(grid.time(at: range.lowerBound))) to \(labels.time(grid.time(at: range.upperBound)))"
        }
        let missing = row.amounts.filter { $0 == nil }.count
        return "\(WeatherModel.named(row.modelID)?.name ?? row.modelID): "
            + (ranges.isEmpty ? "no rain" : "rain " + ranges.joined(separator: ", "))
            + (missing > 0 ? ", no data for \(missing) \(missing == 1 ? "hour" : "hours")" : "")
    }
}

private struct RainStrips: View {
    let data: RainStripsData
    let scrubber: Scrubber

    var body: some View {
        VStack(spacing: 2) {
            VStack(spacing: 0) {
                ForEach(data.timeline.rows, id: \.modelID) { row in
                    HStack(spacing: 0) {
                        name(of: row.modelID).frame(width: RainStripsData.labelWidth, alignment: .leading)
                        RainStrip(amounts: row.amounts, scheme: data.scheme).equatable()
                    }
                    .frame(height: RainStripsData.rowHeight)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(data.spoken(row))
                }
            }
            .overlay {
                RainScrubLayer(scrubber: scrubber, data: data)
                    .padding(.leading, RainStripsData.labelWidth)
                    .accessibilityHidden(true)
            }
            RainAxis(data: data).equatable()
                .frame(height: RainStripsData.axisHeight)
                .padding(.leading, RainStripsData.labelWidth)
                .accessibilityHidden(true)
        }
    }

    private func name(of modelID: String) -> some View {
        let model = WeatherModel.named(modelID)
        return HStack(spacing: 5) {
            Circle()
                .fill(model?.color(data.scheme) ?? .secondary)
                .frame(width: 8, height: 8)
            Text(model?.shortName ?? modelID)
                .font(.system(size: 10.5))
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
        .help(model?.name ?? modelID)
    }
}

/// Hours of one model.
private struct RainStrip: View, Equatable {
    let amounts: [Double?]
    let scheme: ColorScheme

    var body: some View {
        Canvas { context, size in
            let width = size.width / CGFloat(max(amounts.count, 1))
            for (hour, amount) in amounts.enumerated() {
                let rect = CGRect(x: CGFloat(hour) * width, y: 0, width: width, height: size.height)
                Self.drawCell(&context, amount: amount, rect: rect.insetBy(dx: 0.75, dy: 2), scheme: scheme)
            }
        }
    }

    /// Dry hours are gray, and hours without data are empty with an outline, so that a gap is not mistaken for dry
    /// weather.
    static func drawCell(_ context: inout GraphicsContext, amount: Double?, rect: CGRect, scheme: ColorScheme) {
        guard let amount else {
            let outline = Path(roundedRect: rect.insetBy(dx: 0.5, dy: 0.5), cornerRadius: 2)
            context.stroke(outline, with: .color(.secondary.opacity(0.6)), style: StrokeStyle(lineWidth: 0.75, dash: [2, 1.5]))
            return
        }
        let color = ConsensusEngine.isRain(amount)
            ? Theme.rain(scheme).opacity(min(0.35 + 0.65 * (amount / 6).squareRoot(), 1))
            : Color.primary.opacity(0.09)
        context.fill(Path(roundedRect: rect, cornerRadius: 2), with: .color(color))
    }
}

/// "Now", then an hour out of three. Midnight has the name of the day.
private struct RainAxis: View, Equatable {
    let data: RainStripsData

    var body: some View {
        Canvas { context, size in
            let count = data.timeline.hours.count
            let width = size.width / CGFloat(max(count, 1))
            context.draw(text("Now"), at: CGPoint(x: 0, y: size.height / 2), anchor: .leading)
            // The first hours are under "Now".
            for hour in 0..<count where hour >= 3 {
                let time = data.grid.time(at: hour)
                let hourOfDay = data.labels.hourOfDay(time)
                guard hourOfDay % 3 == 0 else { continue }
                let label = context.resolve(
                    hourOfDay == 0
                        ? text(data.labels.weekday(time)).fontWeight(.semibold).foregroundColor(.primary)
                        : text(data.labels.hour(time))
                )
                let half = label.measure(in: size).width / 2
                let x = min((CGFloat(hour) + 0.5) * width, size.width - half)
                context.draw(label, at: CGPoint(x: x, y: size.height / 2), anchor: .center)
            }
        }
    }

    private func text(_ string: String) -> Text {
        Text(string)
            .font(.system(size: 9.5))
            .monospacedDigit()
            .foregroundColor(.secondary)
    }
}

/// Outline of the selected hour, in sync with the chart and the matrix.
private struct RainScrubLayer: View {
    @ObservedObject var scrubber: Scrubber
    let data: RainStripsData

    var body: some View {
        GeometryReader { proxy in
            let width = proxy.size.width / CGFloat(max(data.timeline.hours.count, 1))
            ZStack(alignment: .topLeading) {
                Color.clear
                if let hour = scrubber.hour, data.timeline.hours.contains(hour) {
                    RoundedRectangle(cornerRadius: 3, style: .continuous)
                        .strokeBorder(Color.primary.opacity(0.75), lineWidth: 1.25)
                        .frame(width: width + 1, height: proxy.size.height)
                        .offset(x: CGFloat(hour) * width - 0.5)
                }
            }
            .contentShape(Rectangle())
            .onContinuousHover { phase in
                switch phase {
                case let .active(location): hover(data.hour(at: location.x, width: proxy.size.width))
                case .ended: hover(nil)
                }
            }
            .onTapGesture(coordinateSpace: .local) { location in
                if let hour = data.hour(at: location.x, width: proxy.size.width) { scrubber.togglePin(hour) }
            }
        }
    }

    private func hover(_ hour: Int?) {
        if scrubber.hovered != hour { scrubber.hovered = hour }
    }
}
