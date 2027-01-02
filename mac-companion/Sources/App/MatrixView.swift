// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Title, step switcher and the hourly matrix.
struct MatrixSection: View {
    @ObservedObject var store: WeatherStore
    let comparison: Comparison

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        VStack(spacing: 6) {
            HStack(alignment: .center, spacing: 6) {
                SectionEyebrow("Hourly")
                Text(subtitle)
                    .font(.system(size: 10.5, weight: effectiveContrast == .increased ? .medium : .regular))
                    .monospacedDigit()
                    .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary)
                    .lineLimit(1)
                Spacer(minLength: 4)
                SegmentedBar(
                    items: [1, 3],
                    selection: $store.stepHours,
                    compact: true,
                    focusTarget: { $0 == 1 ? .matrixStep : nil }
                ) { "\($0)\u{00A0}h" }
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
                contrast: effectiveContrast,
                scrubber: store.scrubber
            )
            .equatable()
        }
    }

    private var subtitle: String {
        let base = store.metric.name
        guard let day = store.selectedDay else { return base }
        let label = day.hours.lowerBound == 0 ? "next 24\u{00A0}h" : store.timeLabels.weekday(day.start)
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
    let contrast: ColorSchemeContrast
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
            && lhs.contrast == rhs.contrast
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
                scheme: scheme,
                contrast: contrast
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
    let contrast: ColorSchemeContrast

    static let labelWidth: CGFloat = 82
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

    @State private var scrollOffset: CGFloat = 0
    @FocusState private var isGridFocused: Bool
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private static let scrollSpaceName = "SkysplitMatrixScroll"

    var body: some View {
        let effectiveContrast = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        HStack(alignment: .top, spacing: 0) {
            MatrixModelLabels(data: data, scrubber: scrubber, contrast: effectiveContrast)
            Rectangle()
                .fill(Theme.border(scheme, contrast: effectiveContrast))
                .frame(width: effectiveContrast == .increased ? 1 : 0.5, height: data.height)
            GeometryReader { viewportGeo in
                let viewportWidth = viewportGeo.size.width
                let edgeFade = HorizontalEdgeFade.compute(
                    scrollOffset: Double(scrollOffset),
                    contentWidth: Double(data.width),
                    viewportWidth: Double(viewportWidth)
                )
                ScrollViewReader { proxy in
                    horizontalScroll(proxy: proxy, contrast: effectiveContrast)
                        .mask(MatrixEdgeFadeMask(fade: edgeFade, viewportWidth: viewportWidth))
                        .focusable(true)
                        .focused($isGridFocused)
                        .keyboardFocusRing(
                            cornerRadius: Theme.controlRadius,
                            inset: 2,
                            isFocusedOverride: isGridFocused,
                            demoTarget: .matrixGrid,
                            tracksPlotFocus: true
                        )
                        .onMoveCommand { direction in
                            switch direction {
                            case .left: stepColumn(by: -1)
                            case .right: stepColumn(by: 1)
                            default: break
                            }
                        }
                        .onExitCommand {
                            scrubber.pinned = nil
                        }
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel("Hourly \(data.metric.name.lowercased()) table in \(data.formatter.unitLabel(for: data.metric)) across \(UnitFormatter.plural(data.models.count, "model"))")
                        .accessibilityValue(selectedColumnSummary)
                        .accessibilityHint("Use Left and Right arrows to step through hours")
                        .accessibilityAdjustableAction { direction in
                            stepColumn(by: direction == .increment ? 1 : -1)
                        }
                }
                .onValueChange(of: data.width) { newWidth in
                    let maxScroll = max(newWidth - viewportWidth, 0)
                    if scrollOffset > maxScroll {
                        scrollOffset = maxScroll
                    }
                }
            }
            .frame(height: data.height)
        }
    }

    @ViewBuilder
    private func horizontalScroll(proxy: ScrollViewProxy, contrast: ColorSchemeContrast) -> some View {
        let content = ZStack(alignment: .topLeading) {
            MatrixCanvas(data: data).equatable()
            // Invisible marks to scroll to: a canvas has no views of its own.
            HStack(spacing: 0) {
                ForEach(data.columns.indices, id: \.self) { index in
                    Color.clear.frame(width: MatrixData.cellWidth, height: 1).id(index)
                }
            }
            MatrixHighlight(scrubber: scrubber, data: data, proxy: proxy, contrast: contrast)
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

        if #available(macOS 15.0, *) {
            ScrollView(.horizontal, showsIndicators: false) {
                content
            }
            .onScrollGeometryChange(for: CGFloat.self) { geometry in
                geometry.contentOffset.x + geometry.contentInsets.leading
            } action: { _, newOffset in
                updateScrollOffset(newOffset)
            }
        } else {
            ScrollView(.horizontal, showsIndicators: false) {
                content
                    .background(
                        GeometryReader { contentGeo in
                            Color.clear.preference(
                                key: MatrixScrollOffsetKey.self,
                                value: -contentGeo.frame(in: .named(Self.scrollSpaceName)).minX
                            )
                        }
                    )
            }
            .coordinateSpace(name: Self.scrollSpaceName)
            .onPreferenceChange(MatrixScrollOffsetKey.self) { newOffset in
                updateScrollOffset(newOffset)
            }
        }
    }

    private func updateScrollOffset(_ rawOffset: CGFloat) {
        guard rawOffset.isFinite else { return }
        let clamped = max(rawOffset, 0)
        if abs(scrollOffset - clamped) > 0.5 {
            scrollOffset = clamped
        }
    }

    private func stepColumn(by delta: Int) {
        guard !data.columns.isEmpty else { return }
        let currentCol = scrubber.hour.flatMap(data.columnIndex(containing:)) ?? (delta > 0 ? -1 : data.columns.count)
        let nextCol = min(max(currentCol + delta, 0), data.columns.count - 1)
        scrubber.isHoveringMatrix = false
        scrubber.pinned = data.columns[nextCol].hours.lowerBound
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
}

private struct MatrixScrollOffsetKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = nextValue()
    }
}

/// 4-stop alpha mask dissolving overflowing columns smoothly into the card surface before the clip edge.
/// Produces solid full opacity (zero fade) when `fade == .none` (content fits without horizontal scrolling).
private struct MatrixEdgeFadeMask: View {
    let fade: HorizontalEdgeFade
    let viewportWidth: CGFloat

    private static let leadingFadeWidth: Double = 32
    private static let trailingFadeWidth: Double = 34

    var body: some View {
        let leadW = fade.leadingAlpha > 0.01
            ? CGFloat(HorizontalEdgeFade.fadeWidth(preferred: Self.leadingFadeWidth, viewportWidth: Double(viewportWidth)))
            : 0
        let trailW = fade.trailingAlpha > 0.01
            ? CGFloat(HorizontalEdgeFade.fadeWidth(preferred: Self.trailingFadeWidth, viewportWidth: Double(viewportWidth)))
            : 0
        HStack(spacing: 0) {
            if leadW > 0 {
                LinearGradient(
                    stops: [
                        .init(color: .black.opacity(1.0 - fade.leadingAlpha), location: 0.00),
                        .init(color: .black.opacity(1.0 - fade.leadingAlpha), location: 0.16),
                        .init(color: .black.opacity(1.0 - 0.58 * fade.leadingAlpha), location: 0.55),
                        .init(color: .black, location: 1.00),
                    ],
                    startPoint: .leading,
                    endPoint: .trailing
                )
                .frame(width: leadW)
            }
            Color.black
            if trailW > 0 {
                LinearGradient(
                    stops: [
                        .init(color: .black, location: 0.00),
                        .init(color: .black.opacity(1.0 - 0.58 * fade.trailingAlpha), location: 0.45),
                        .init(color: .black.opacity(1.0 - fade.trailingAlpha), location: 0.84),
                        .init(color: .black.opacity(1.0 - fade.trailingAlpha), location: 1.00),
                    ],
                    startPoint: .leading,
                    endPoint: .trailing
                )
                .frame(width: trailW)
            }
        }
        .environment(\.layoutDirection, .leftToRight)
    }
}

/// Interactive model-label column on the left side of the hourly matrix. Clicking or activating a
/// model row focuses that model against consensus on the chart (with clean keyboard focus rings).
private struct MatrixModelLabels: View {
    let data: MatrixData
    @ObservedObject var scrubber: Scrubber
    let contrast: ColorSchemeContrast

    @State private var hoveredModelID: String?

    var body: some View {
        let increased = contrast == .increased
        let mutedInk: Color = increased ? Color.primary.opacity(0.84) : Color.secondary
        VStack(alignment: .leading, spacing: 0) {
            Text(data.formatter.unitLabel(for: data.metric))
                .font(.system(size: 10, weight: increased ? .semibold : .medium))
                .foregroundStyle(mutedInk)
                .padding(.horizontal, 3)
                .padding(.bottom, 3)
                .frame(height: MatrixData.headerHeight, alignment: .bottomLeading)
            HStack(spacing: 5) {
                Circle()
                    .strokeBorder(Color.primary, lineWidth: 1.5)
                    .frame(width: 8, height: 8)
                Text("Consensus")
                    .font(.system(size: 10.5, weight: .semibold))
                    .foregroundStyle(.primary)
            }
            .padding(.horizontal, 3)
            .frame(height: data.rowHeight)
            .padding(.bottom, MatrixData.consensusGap)
            ForEach(Array(data.models.enumerated()), id: \.element.id) { index, model in
                let isFocused = scrubber.pinnedModelID == model.id
                let isHovered = hoveredModelID == model.id
                let modelColor = model.color(data.scheme)
                Button {
                    scrubber.toggleModelFocus(model.id)
                } label: {
                    HStack(spacing: 5) {
                        Circle()
                            .fill(modelColor)
                            .frame(width: 8, height: 8)
                        Text(model.shortName)
                            .font(.system(size: 10.5, weight: isFocused ? .semibold : (increased ? .medium : .regular)))
                            .foregroundStyle(isFocused ? .primary : mutedInk)
                    }
                    .padding(.horizontal, 3)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .frame(height: data.rowHeight)
                    .background(
                        RoundedRectangle(cornerRadius: 4, style: .continuous)
                            .fill(
                                isFocused
                                    ? modelColor.opacity(data.scheme == .dark ? 0.22 : 0.14)
                                    : (isHovered ? Theme.innerWash(data.scheme, isHovered: true) : Color.clear)
                            )
                    )
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .keyboardFocusRing(cornerRadius: 4, demoTarget: index == 0 ? .matrixModelFirst : nil)
                .onHover { hovering in
                    hoveredModelID = hovering ? model.id : (hoveredModelID == model.id ? nil : hoveredModelID)
                    if scrubber.pinnedModelID == nil {
                        scrubber.hoveredModelID = hovering ? model.id : (scrubber.hoveredModelID == model.id ? nil : scrubber.hoveredModelID)
                    }
                }
                .padding(.trailing, 3)
                .help(isFocused ? "Click to clear \(model.name) focus" : "Click to focus \(model.name) on chart")
                .accessibilityLabel(model.name)
                .accessibilityAddTraits(isFocused ? .isSelected : [])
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
    let contrast: ColorSchemeContrast

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let index = scrubber.hour.flatMap(data.columnIndex(containing:))
        let accent = Theme.accent(data.scheme)
        ZStack(alignment: .topLeading) {
            Color.clear
            if let index {
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .strokeBorder(accent, lineWidth: contrast == .increased ? 2.0 : 1.5)
                    .background(
                        RoundedRectangle(cornerRadius: 6, style: .continuous)
                            .fill(accent.opacity(contrast == .increased ? 0.16 : 0.10))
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
                        value: sample.flatMap { ConsensusEngine.sanitizedMetricValue($0, metric: data.metric) },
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
        let increased = data.contrast == .increased
        let startsDay = index == 0 || !data.labels.isSameDay(data.columns[index - 1].time, column.time)
        // Avoid colliding two weekday labels when column 0 is a single late-evening hour right before midnight.
        let nextStartsDay = index + 1 < data.columns.count
            && !data.labels.isSameDay(column.time, data.columns[index + 1].time)
        if startsDay {
            if index > 0 {
                var line = Path()
                line.move(to: CGPoint(x: x, y: 2))
                line.addLine(to: CGPoint(x: x, y: data.height))
                context.stroke(
                    line,
                    with: .color(increased ? Theme.border(data.scheme, contrast: .increased) : .primary.opacity(0.18)),
                    lineWidth: increased ? 1.0 : 0.5
                )
            }
            if !(index == 0 && nextStartsDay) {
                let day = Text(data.labels.weekday(column.time))
                    .font(.system(size: 9.5, weight: .semibold))
                    .styled(.primary)
                context.draw(day, at: CGPoint(x: x + 4, y: 8), anchor: .leading)
            }
        }

        let isDay = data.daylight.indices.contains(column.hours.lowerBound) ? data.daylight[column.hours.lowerBound] : true
        let hourInk: Color = isDay
            ? (increased ? .primary : .primary.opacity(0.88))
            : (increased ? .primary.opacity(0.76) : .secondary.opacity(0.82))
        let hour = Text(data.labels.hour(column.time))
            .font(.system(size: 10, weight: isDay ? .medium : .regular))
            .monospacedDigit()
            .styled(hourInk)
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
        let increased = data.contrast == .increased
        let rect = CGRect(
            x: origin.x + 1.5,
            y: origin.y + 1.5,
            width: MatrixData.cellWidth - 3,
            height: data.rowHeight - 3
        )
        guard let value, value.isFinite else {
            let missing = Text("·")
                .font(.system(size: 11))
                .styled(increased ? Color.primary.opacity(0.68) : .secondary.opacity(0.6))
            context.draw(missing, at: CGPoint(x: rect.midX, y: rect.midY), anchor: .center)
            return
        }

        let cellPath = Path(roundedRect: rect, cornerRadius: 5, style: .continuous)
        context.fill(
            cellPath,
            with: .color(Theme.cellColor(metric: data.metric, value: value, scheme: data.scheme))
        )
        if increased {
            context.stroke(
                Path(roundedRect: rect.insetBy(dx: 0.25, dy: 0.25), cornerRadius: 5, style: .continuous),
                with: .color(Theme.border(data.scheme, contrast: .increased).opacity(0.45)),
                lineWidth: 0.5
            )
        }

        let validDirection = direction.flatMap { $0.isFinite ? $0 : nil }
        let showsArrow = data.metric == .wind && validDirection != nil
        // Dry hours fade away, so that rain stands out (consistent with compact display precision).
        let isFaint: Bool = {
            guard data.metric == .rain else { return false }
            let converted = data.formatter.precipitation.convert(max(value, 0))
            return data.formatter.precipitation == .inches ? converted < 0.005 : converted < 0.05
        }()
        let textInk: Color = isFaint
            ? (increased ? Color.primary.opacity(0.68) : .secondary.opacity(0.55))
            : .primary
        let text = Text(data.formatter.compact(value, metric: data.metric))
            .font(.system(size: showsArrow ? 9.5 : 10.5, weight: isConsensus ? .semibold : .regular))
            .monospacedDigit()
            .styled(textInk)
        context.draw(text, at: CGPoint(x: rect.midX, y: showsArrow ? rect.maxY - 8 : rect.midY), anchor: .center)

        if showsArrow, let validDirection {
            context.fill(
                Self.arrow(from: validDirection, center: CGPoint(x: rect.midX, y: rect.minY + 7.5)),
                with: .color(.primary.opacity(isConsensus ? 1.0 : (increased ? 0.88 : 0.72)))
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
