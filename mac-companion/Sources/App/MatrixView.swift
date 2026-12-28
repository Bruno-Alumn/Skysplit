// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Title, step switcher and the hourly matrix.
struct MatrixSection: View {
    @ObservedObject var store: WeatherStore
    let comparison: Comparison

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        VStack(spacing: 6) {
            HStack(alignment: .center, spacing: 6) {
                SectionEyebrow("Hourly")
                Text(subtitle)
                    .font(.system(size: 10.5))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                Spacer(minLength: 4)
                SegmentedBar(items: [1, 3], selection: $store.stepHours, compact: true) { "\($0) h" }
                    .fixedSize()
                    .help("Group hours by three. Rain is added up, other values are those at the start.")
            }

            MatrixCard(
                comparison: comparison,
                stepHours: store.stepHours,
                timeZone: store.city?.timeZone ?? .current,
                models: store.comparedModels,
                metric: store.metric,
                formatter: store.formatter,
                daylight: store.activeDaylight,
                labels: store.timeLabels,
                scheme: scheme,
                scrubber: store.scrubber
            )
            .equatable()
        }
    }

    private var subtitle: String {
        let base = "\(store.metric.name), \(store.formatter.unitLabel(for: store.metric))"
        guard let day = store.selectedDay else { return base }
        let label = day.hours.lowerBound == 0 ? "next 24 h" : store.timeLabels.weekday(day.start)
        return "\(base) · \(label)"
    }
}

/// Equatable wrapper isolating `comparison.columns(...)` and `MatrixData` construction from unrelated
/// `WeatherStore` mutations (`cityGlances`, `isRefreshing`, `exportNotice`, `cacheDiagnostics`, etc.).
private struct MatrixCard: View, Equatable {
    let comparison: Comparison
    let stepHours: Int
    let timeZone: TimeZone
    let models: [WeatherModel]
    let metric: Metric
    let formatter: UnitFormatter
    let daylight: [Bool]
    let labels: TimeLabels
    let scheme: ColorScheme
    let scrubber: Scrubber

    static func == (lhs: MatrixCard, rhs: MatrixCard) -> Bool {
        lhs.comparison == rhs.comparison
            && lhs.stepHours == rhs.stepHours
            && lhs.timeZone == rhs.timeZone
            && lhs.models == rhs.models
            && lhs.metric == rhs.metric
            && lhs.formatter == rhs.formatter
            && lhs.daylight == rhs.daylight
            && lhs.labels == rhs.labels
            && lhs.scheme == rhs.scheme
    }

    var body: some View {
        MatrixView(
            data: MatrixData(
                columns: comparison.columns(stepHours: stepHours, timeZone: timeZone),
                models: models,
                metric: metric,
                formatter: formatter,
                daylight: daylight,
                labels: labels,
                scheme: scheme
            ),
            scrubber: scrubber
        )
        .padding(.vertical, 6)
        .padding(.leading, 8)
        .card()
        // Cells scroll under the rounded corners of the card.
        .clipShape(RoundedRectangle(cornerRadius: Theme.cornerRadius, style: .continuous))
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

    static let labelWidth: CGFloat = 76
    /// Wide enough for extreme 4-char readings (`−40`, `122`, `150`, `7.87`) without clipping.
    static let cellWidth: CGFloat = 36
    static let headerHeight: CGFloat = 30
    /// Sets the consensus apart from the models.
    static let consensusGap: CGFloat = 5

    /// Wind cells stack a direction arrow above the value and need a little extra height to breathe.
    var rowHeight: CGFloat { metric == .wind ? 32 : 28 }

    var width: CGFloat { CGFloat(columns.count) * Self.cellWidth }
    var height: CGFloat { Self.headerHeight + Self.consensusGap + CGFloat(models.count + 1) * rowHeight }

    /// Top of a row: 0 is the consensus, models follow.
    func rowY(_ row: Int) -> CGFloat {
        Self.headerHeight + CGFloat(row) * rowHeight + (row > 0 ? Self.consensusGap : 0)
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

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        HStack(alignment: .top, spacing: 0) {
            labels
            Rectangle()
                .fill(Theme.border(scheme, contrast: effectiveContrast))
                .frame(width: effectiveContrast == .increased ? 1 : 0.5, height: data.height)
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
                    .environment(\.layoutDirection, .leftToRight)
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
                .mask(
                    HStack(spacing: 0) {
                        Color.black
                        LinearGradient(
                            colors: [.black, .black.opacity(0.28)],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                        .frame(width: 12)
                    }
                )
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Hourly \(data.metric.name.lowercased()) table in \(data.formatter.unitLabel(for: data.metric)) across \(UnitFormatter.plural(data.models.count, "model"))")
        .accessibilityValue(selectedColumnSummary)
        .accessibilityHint("Adjust value to step through hours")
        .accessibilityAdjustableAction { direction in
            guard !data.columns.isEmpty else { return }
            let currentCol = scrubber.hour.flatMap(data.columnIndex(containing:)) ?? 0
            let nextCol = min(max(currentCol + (direction == .increment ? 1 : -1), 0), data.columns.count - 1)
            scrubber.isHoveringMatrix = false
            scrubber.pinned = data.columns[nextCol].hours.lowerBound
        }
    }

    private var selectedColumnSummary: String {
        guard !data.columns.isEmpty else { return "" }
        let idx = scrubber.hour.flatMap(data.columnIndex(containing:)) ?? 0
        let col = data.columns[min(max(idx, 0), data.columns.count - 1)]
        let when = data.labels.dayTime(col.time)
        guard let median = col.consensus[data.metric]?.median else { return "\(when), no data" }
        return "\(when), consensus \(data.formatter.detailed(median, metric: data.metric))"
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
                .padding(.bottom, 3)
                .frame(height: MatrixData.headerHeight, alignment: .bottomLeading)
            HStack(spacing: 5) {
                Circle()
                    .strokeBorder(Color.primary, lineWidth: 1.5)
                    .frame(width: 8, height: 8)
                Text("Consensus").font(.system(size: 10.5, weight: .semibold))
            }
            .frame(height: data.rowHeight)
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
                .frame(height: data.rowHeight)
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

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let index = scrubber.hour.flatMap(data.columnIndex(containing:))
        let accent = Theme.accent(data.scheme)
        ZStack(alignment: .topLeading) {
            Color.clear
            if let index {
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .strokeBorder(accent, lineWidth: 1.5)
                    .background(
                        RoundedRectangle(cornerRadius: 6, style: .continuous).fill(accent.opacity(0.10))
                    )
                    .frame(width: MatrixData.cellWidth, height: data.height)
                    .offset(x: CGFloat(index) * MatrixData.cellWidth)
            }
        }
        .allowsHitTesting(false)
        .onValueChange(of: index) { index in
            // The matrix follows the chart and the insights, not its own pointer.
            guard let index, !scrubber.isHoveringMatrix else { return }
            if reduceMotion {
                proxy.scrollTo(index, anchor: .center)
            } else {
                withAnimation(.easeOut(duration: 0.15)) {
                    proxy.scrollTo(index, anchor: .center)
                }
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
                    origin: CGPoint(x: x, y: data.rowY(0)),
                    isConsensus: true
                )
                for (row, model) in data.models.enumerated() {
                    let sample = column.samples[model.id]
                    drawCell(
                        &context,
                        value: sample?[data.metric],
                        direction: sample?.windDirection,
                        origin: CGPoint(x: x, y: data.rowY(row + 1)),
                        isConsensus: false
                    )
                }
            }
        }
        .accessibilityLabel("\(data.metric.name) of each model, hour by hour")
    }

    private func drawHeader(_ context: inout GraphicsContext, column: Comparison.Column, index: Int, x: CGFloat) {
        let startsDay = index == 0 || !data.labels.isSameDay(data.columns[index - 1].time, column.time)
        // Avoid colliding two weekday labels when column 0 is a single late-evening hour right before midnight.
        let nextStartsDay = index + 1 < data.columns.count
            && !data.labels.isSameDay(column.time, data.columns[index + 1].time)
        if startsDay {
            if index > 0 {
                var line = Path()
                line.move(to: CGPoint(x: x, y: 2))
                line.addLine(to: CGPoint(x: x, y: data.height))
                context.stroke(line, with: .color(.primary.opacity(0.18)), lineWidth: 0.5)
            }
            if !(index == 0 && nextStartsDay) {
                let day = Text(data.labels.weekday(column.time))
                    .font(.system(size: 9.5, weight: .semibold))
                    .styled(.primary)
                context.draw(day, at: CGPoint(x: x + 4, y: 8), anchor: .leading)
            }
        }

        let isDay = data.daylight.indices.contains(column.hours.lowerBound) ? data.daylight[column.hours.lowerBound] : true
        let hour = Text(data.labels.hour(column.time))
            .font(.system(size: 10, weight: isDay ? .medium : .regular))
            .monospacedDigit()
            .styled(isDay ? .primary.opacity(0.85) : .secondary.opacity(0.75))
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
        let rect = CGRect(
            x: origin.x + 1.5,
            y: origin.y + 1.5,
            width: MatrixData.cellWidth - 3,
            height: data.rowHeight - 3
        )
        guard let value, value.isFinite else {
            let missing = Text("·").font(.system(size: 11)).styled(.secondary.opacity(0.6))
            context.draw(missing, at: CGPoint(x: rect.midX, y: rect.midY), anchor: .center)
            return
        }

        context.fill(
            Path(roundedRect: rect, cornerRadius: 5, style: .continuous),
            with: .color(Theme.cellColor(metric: data.metric, value: value, scheme: data.scheme))
        )

        let validDirection = direction.flatMap { $0.isFinite ? $0 : nil }
        let showsArrow = data.metric == .wind && validDirection != nil
        // Dry hours fade away, so that rain stands out (consistent with compact display precision).
        let isFaint: Bool = {
            guard data.metric == .rain else { return false }
            let converted = data.formatter.precipitation.convert(max(value, 0))
            return data.formatter.precipitation == .inches ? converted < 0.005 : converted < 0.05
        }()
        let text = Text(data.formatter.compact(value, metric: data.metric))
            .font(.system(size: showsArrow ? 9.5 : 10.5, weight: isConsensus ? .semibold : .regular))
            .monospacedDigit()
            .styled(isFaint ? .secondary.opacity(0.55) : .primary)
        context.draw(text, at: CGPoint(x: rect.midX, y: showsArrow ? rect.maxY - 8 : rect.midY), anchor: .center)

        if showsArrow, let validDirection {
            context.fill(
                Self.arrow(from: validDirection, center: CGPoint(x: rect.midX, y: rect.minY + 7.5)),
                with: .color(.primary.opacity(isConsensus ? 0.95 : 0.72))
            )
        }
    }

    /// Points where the wind is going, like on a weather map: a wind from the north points down.
    static func arrow(from direction: Double, center: CGPoint) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: 0, y: -4.2))
        path.addLine(to: CGPoint(x: 3.2, y: 3.6))
        path.addLine(to: CGPoint(x: 0, y: 1.8))
        path.addLine(to: CGPoint(x: -3.2, y: 3.6))
        path.closeSubpath()
        let transform = CGAffineTransform(rotationAngle: (direction + 180) * .pi / 180)
            .concatenating(CGAffineTransform(translationX: center.x, y: center.y))
        return path.applying(transform)
    }
}
