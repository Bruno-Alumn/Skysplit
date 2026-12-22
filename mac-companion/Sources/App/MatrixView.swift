// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Title, step switcher and the hourly matrix.
struct MatrixSection: View {
    @ObservedObject var store: WeatherStore
    let comparison: Comparison

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        VStack(spacing: 8) {
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text("Hourly").font(.system(size: 13, weight: .semibold))
                Text("\(store.metric.name), \(store.formatter.unitLabel(for: store.metric))")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                Spacer()
                Picker("Step", selection: $store.stepHours) {
                    Text("1 h").tag(1)
                    Text("3 h").tag(3)
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .fixedSize()
                .help("Group hours by three. Rain is added up, other values are those at the start.")
            }

            MatrixView(
                data: MatrixData(
                    columns: comparison.columns(stepHours: store.stepHours, timeZone: store.city?.timeZone ?? .current),
                    models: store.comparedModels,
                    metric: store.metric,
                    formatter: store.formatter,
                    daylight: store.daylight,
                    labels: store.timeLabels,
                    scheme: scheme
                ),
                scrubber: store.scrubber
            )
            .padding(.vertical, 6)
            .padding(.leading, 8)
            .card()
            // Cells scroll under the rounded corners of the card.
            .clipShape(RoundedRectangle(cornerRadius: Theme.cornerRadius, style: .continuous))
        }
    }
}

struct MatrixData: Equatable {
    let columns: [Comparison.Column]
    let models: [WeatherModel]
    let metric: Metric
    let formatter: UnitFormatter
    let daylight: [Bool]
    let labels: TimeLabels
    let scheme: ColorScheme

    static let labelWidth: CGFloat = 77
    static let cellWidth: CGFloat = 30
    static let headerHeight: CGFloat = 30
    static let rowHeight: CGFloat = 28
    /// Sets the consensus apart from the models.
    static let consensusGap: CGFloat = 5

    var width: CGFloat { CGFloat(columns.count) * Self.cellWidth }
    var height: CGFloat { Self.headerHeight + Self.consensusGap + CGFloat(models.count + 1) * Self.rowHeight }

    /// Top of a row: 0 is the consensus, models follow.
    static func rowY(_ row: Int) -> CGFloat {
        headerHeight + CGFloat(row) * rowHeight + (row > 0 ? consensusGap : 0)
    }

    func columnIndex(at x: CGFloat) -> Int? {
        let index = Int((x / Self.cellWidth).rounded(.down))
        return columns.indices.contains(index) ? index : nil
    }

    func columnIndex(containing hour: Int) -> Int? {
        columns.firstIndex { $0.hours.contains(hour) }
    }
}

/// Windy-style table: one row per model under their consensus, one column per step. Model names stay in place while
/// the hours scroll under the pointer, in sync with the chart.
struct MatrixView: View {
    let data: MatrixData
    let scrubber: Scrubber

    var body: some View {
        HStack(alignment: .top, spacing: 0) {
            labels
            ScrollViewReader { proxy in
                ScrollView(.horizontal, showsIndicators: false) {
                    ZStack(alignment: .topLeading) {
                        MatrixCanvas(data: data).equatable()
                        // Invisible marks to scroll to: a canvas has no views of its own.
                        HStack(spacing: 0) {
                            ForEach(data.columns.indices, id: \.self) { index in
                                Color.clear.frame(width: MatrixData.cellWidth, height: 1).id(index)
                            }
                        }
                        MatrixHighlight(scrubber: scrubber, data: data, proxy: proxy)
                    }
                    .frame(width: data.width, height: data.height)
                    .contentShape(Rectangle())
                    .onContinuousHover { phase in
                        switch phase {
                        case let .active(location):
                            scrubber.isHoveringMatrix = true
                            hover(data.columnIndex(at: location.x).map { data.columns[$0].hours.lowerBound })
                        case .ended:
                            scrubber.isHoveringMatrix = false
                            hover(nil)
                        }
                    }
                    .onTapGesture(coordinateSpace: .local) { location in
                        if let index = data.columnIndex(at: location.x) {
                            scrubber.togglePin(data.columns[index].hours.lowerBound)
                        }
                    }
                }
            }
        }
    }

    private func hover(_ hour: Int?) {
        if scrubber.hovered != hour { scrubber.hovered = hour }
    }

    /// The column that doesn't scroll.
    private var labels: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(data.formatter.unitLabel(for: data.metric))
                .font(.system(size: 10))
                .foregroundStyle(.secondary)
                .frame(height: MatrixData.headerHeight, alignment: .bottomLeading)
                .padding(.bottom, 0)
            HStack(spacing: 5) {
                Circle()
                    .strokeBorder(Color.primary, lineWidth: 1.5)
                    .frame(width: 8, height: 8)
                Text("Consensus").font(.system(size: 10.5, weight: .semibold))
            }
            .frame(height: MatrixData.rowHeight)
            .padding(.bottom, MatrixData.consensusGap)
            ForEach(data.models) { model in
                HStack(spacing: 5) {
                    Circle()
                        .fill(model.color(data.scheme))
                        .frame(width: 8, height: 8)
                    Text(model.shortName)
                        .font(.system(size: 10.5))
                        .foregroundStyle(.secondary)
                }
                .frame(height: MatrixData.rowHeight)
                .help(model.name)
            }
        }
        .lineLimit(1)
        .frame(width: MatrixData.labelWidth, alignment: .leading)
    }
}

/// Outline of the column of the selected hour. It is the only part of the matrix that follows the pointer.
private struct MatrixHighlight: View {
    @ObservedObject var scrubber: Scrubber
    let data: MatrixData
    let proxy: ScrollViewProxy

    var body: some View {
        let index = scrubber.hour.flatMap(data.columnIndex(containing:))
        ZStack(alignment: .topLeading) {
            Color.clear
            if let index {
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .strokeBorder(Color.accentColor, lineWidth: 1.5)
                    .background(
                        RoundedRectangle(cornerRadius: 6, style: .continuous).fill(Color.accentColor.opacity(0.1))
                    )
                    .frame(width: MatrixData.cellWidth, height: data.height)
                    .offset(x: CGFloat(index) * MatrixData.cellWidth)
            }
        }
        .allowsHitTesting(false)
        .onChange(of: index) { index in
            // The matrix follows the chart and the insights, not its own pointer.
            guard let index, !scrubber.isHoveringMatrix else { return }
            withAnimation(.easeOut(duration: 0.15)) {
                proxy.scrollTo(index, anchor: .center)
            }
        }
    }
}

/// Cells of the matrix. Drawn once per change of data, as a single layer: hundreds of small views would make
/// scrolling stutter.
struct MatrixCanvas: View, Equatable {
    let data: MatrixData

    var body: some View {
        Canvas { context, _ in
            for (index, column) in data.columns.enumerated() {
                let x = CGFloat(index) * MatrixData.cellWidth
                drawHeader(&context, column: column, index: index, x: x)
                drawCell(
                    &context,
                    value: column.consensus[data.metric]?.median,
                    direction: column.consensus.windDirection,
                    origin: CGPoint(x: x, y: MatrixData.rowY(0)),
                    isConsensus: true
                )
                for (row, model) in data.models.enumerated() {
                    let sample = column.samples[model.id]
                    drawCell(
                        &context,
                        value: sample?[data.metric],
                        direction: sample?.windDirection,
                        origin: CGPoint(x: x, y: MatrixData.rowY(row + 1)),
                        isConsensus: false
                    )
                }
            }
        }
        .accessibilityLabel("\(data.metric.name) of each model, hour by hour")
    }

    private func drawHeader(_ context: inout GraphicsContext, column: Comparison.Column, index: Int, x: CGFloat) {
        let startsDay = index == 0 || !data.labels.isSameDay(data.columns[index - 1].time, column.time)
        if startsDay {
            if index > 0 {
                var line = Path()
                line.move(to: CGPoint(x: x, y: 2))
                line.addLine(to: CGPoint(x: x, y: data.height))
                context.stroke(line, with: .color(.primary.opacity(0.18)), lineWidth: 0.5)
            }
            let day = Text(data.labels.weekday(column.time))
                .font(.system(size: 9.5, weight: .semibold))
                .foregroundColor(.primary)
            context.draw(day, at: CGPoint(x: x + 4, y: 8), anchor: .leading)
        }

        let isDay = data.daylight.indices.contains(column.hours.lowerBound) ? data.daylight[column.hours.lowerBound] : true
        let hour = Text(data.labels.hour(column.time))
            .font(.system(size: 10, weight: isDay ? .medium : .regular))
            .monospacedDigit()
            .foregroundColor(isDay ? .primary.opacity(0.8) : .secondary.opacity(0.75))
        context.draw(hour, at: CGPoint(x: x + MatrixData.cellWidth / 2, y: 21), anchor: .center)
    }

    /// - Parameters:
    ///   - value: in the unit of the forecasts. Nil leaves a dot, so that a gap is not mistaken for a zero.
    ///   - direction: where the wind comes from. Only drawn for the wind.
    private func drawCell(
        _ context: inout GraphicsContext,
        value: Double?,
        direction: Double?,
        origin: CGPoint,
        isConsensus: Bool
    ) {
        let rect = CGRect(x: origin.x + 1, y: origin.y + 1, width: MatrixData.cellWidth - 2, height: MatrixData.rowHeight - 2)
        guard let value else {
            let missing = Text("·").font(.system(size: 11)).foregroundColor(.secondary.opacity(0.6))
            context.draw(missing, at: CGPoint(x: rect.midX, y: rect.midY), anchor: .center)
            return
        }

        context.fill(
            Path(roundedRect: rect, cornerRadius: 5, style: .continuous),
            with: .color(Theme.cellColor(metric: data.metric, value: value))
        )

        let showsArrow = data.metric == .wind && direction != nil
        // Dry hours fade away, so that rain stands out.
        let isFaint = data.metric == .rain && value < 0.05
        let text = Text(data.formatter.compact(value, metric: data.metric))
            .font(.system(size: showsArrow ? 9.5 : 10.5, weight: isConsensus ? .semibold : .regular))
            .monospacedDigit()
            .foregroundColor(isFaint ? .secondary.opacity(0.55) : .primary)
        context.draw(text, at: CGPoint(x: rect.midX, y: showsArrow ? rect.maxY - 7.5 : rect.midY), anchor: .center)

        if showsArrow, let direction {
            context.fill(
                Self.arrow(from: direction, center: CGPoint(x: rect.midX, y: rect.minY + 7.5)),
                with: .color(.primary.opacity(isConsensus ? 0.95 : 0.7))
            )
        }
    }

    /// Points where the wind is going, like on a weather map: a wind from the north points down.
    static func arrow(from direction: Double, center: CGPoint) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: 0, y: -4.5))
        path.addLine(to: CGPoint(x: 3.4, y: 3.8))
        path.addLine(to: CGPoint(x: 0, y: 1.9))
        path.addLine(to: CGPoint(x: -3.4, y: 3.8))
        path.closeSubpath()
        let transform = CGAffineTransform(rotationAngle: (direction + 180) * .pi / 180)
            .concatenating(CGAffineTransform(translationX: center.x, y: center.y))
        return path.applying(transform)
    }
}
