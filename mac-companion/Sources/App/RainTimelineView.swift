// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// When each model sees rain, one strip of hours per model.
struct RainTimelineSection: View {
    @ObservedObject var store: WeatherStore

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        let heroAlreadyShowsDry = store.summary?.rainOutlook != nil
        if let timeline = store.rainTimeline, !timeline.rows.isEmpty, !(timeline.isDry && heroAlreadyShowsDry) {
            VStack(spacing: 6) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    SectionEyebrow("Rain timeline")
                    Spacer(minLength: 0)
                    RainHourLabel(
                        scrubber: store.scrubber,
                        timeline: timeline,
                        grid: store.comparison?.grid,
                        labels: store.timeLabels,
                        contrast: effectiveContrast
                    )
                }
                .lineLimit(1)

                VStack(alignment: .leading, spacing: 8) {
                    Text(UnitFormatter.nonBreakingUnits(timeline.headline?.text(store.timeLabels) ?? "One model, nothing to compare"))
                        .font(.system(size: 12, weight: .medium))
                        .monospacedDigit()
                    // Strips without any rain would not tell more than the line above.
                    if !timeline.isDry, let grid = store.comparison?.grid {
                        RainStrips(
                            data: RainStripsData(
                                timeline: timeline,
                                grid: grid,
                                labels: store.timeLabels,
                                scheme: scheme,
                                contrast: effectiveContrast
                            ),
                            scrubber: store.scrubber
                        )
                    }
                    if !timeline.isDry, let totals = timeline.totals24h {
                        PrecipitationTotalsBar(
                            totals: totals,
                            formatter: store.formatter,
                            scheme: scheme,
                            contrast: effectiveContrast
                        )
                    }
                    if !timeline.isDry {
                        legend(hasGaps: timeline.rows.contains { $0.amounts.contains { $0 == nil } })
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(Theme.cardPadding)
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
        .font(.system(size: 10, weight: effectiveContrast == .increased ? .medium : .regular))
        .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary)
        .accessibilityHidden(true)
    }

    private func item(_ name: String, amount: Double?) -> some View {
        HStack(spacing: 5) {
            Canvas { context, size in
                RainStrip.drawCell(
                    &context,
                    amount: amount,
                    rect: CGRect(origin: .zero, size: size),
                    scheme: scheme,
                    contrast: effectiveContrast
                )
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
    let contrast: ColorSchemeContrast

    var body: some View {
        if let hour = scrubber.hour, timeline.hours.contains(hour), let grid {
            Text("\(labels.dayTime(grid.time(at: hour))) · \(models(at: hour))")
                .font(.system(size: 11, weight: contrast == .increased ? .medium : .regular))
                .monospacedDigit()
                .foregroundStyle(contrast == .increased ? Color.primary.opacity(0.82) : Color.secondary)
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
    let contrast: ColorSchemeContrast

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

    @FocusState private var isFocused: Bool

    var body: some View {
        VStack(spacing: 3) {
            VStack(spacing: 0) {
                ForEach(data.timeline.rows, id: \.modelID) { row in
                    HStack(spacing: 0) {
                        name(of: row.modelID).frame(width: RainStripsData.labelWidth, alignment: .leading)
                        RainStrip(amounts: row.amounts, scheme: data.scheme, contrast: data.contrast).equatable()
                    }
                    .frame(height: RainStripsData.rowHeight)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(data.spoken(row))
                }
            }
            .overlay {
                RainScrubLayer(scrubber: scrubber, data: data)
                    .environment(\.layoutDirection, .leftToRight)
                    .padding(.leading, RainStripsData.labelWidth)
                    .accessibilityHidden(true)
            }
            RainAxis(data: data).equatable()
                .environment(\.layoutDirection, .leftToRight)
                .frame(height: RainStripsData.axisHeight)
                .padding(.leading, RainStripsData.labelWidth)
                .accessibilityHidden(true)
        }
        .focusable(true)
        .focused($isFocused)
        .keyboardFocusRing(
            cornerRadius: Theme.controlRadius,
            inset: -3,
            isFocusedOverride: isFocused,
            demoTarget: .rainStrips,
            tracksPlotFocus: true
        )
        .onMoveCommand { direction in
            switch direction {
            case .left: stepHour(by: -1)
            case .right: stepHour(by: 1)
            default: break
            }
        }
        .onExitCommand {
            scrubber.pinned = nil
        }
    }

    private func stepHour(by delta: Int) {
        let count = data.timeline.hours.count
        guard count > 0 else { return }
        let current = scrubber.hour ?? (delta > 0 ? -1 : count)
        scrubber.pinned = min(max(current + delta, 0), count - 1)
    }

    private func name(of modelID: String) -> some View {
        let model = WeatherModel.named(modelID)
        return HStack(spacing: 5) {
            Circle()
                .fill(model?.color(data.scheme) ?? .secondary)
                .frame(width: 8, height: 8)
            Text(model?.shortName ?? modelID)
                .font(.system(size: 10.5, weight: data.contrast == .increased ? .medium : .regular))
                .foregroundStyle(data.contrast == .increased ? Color.primary.opacity(0.84) : Color.secondary)
                .lineLimit(1)
        }
        .help(model?.name ?? modelID)
    }
}

/// Hours of one model.
private struct RainStrip: View, Equatable {
    let amounts: [Double?]
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast

    var body: some View {
        Canvas { context, size in
            let width = size.width / CGFloat(max(amounts.count, 1))
            for (hour, amount) in amounts.enumerated() {
                let rect = CGRect(x: CGFloat(hour) * width, y: 0, width: width, height: size.height)
                Self.drawCell(&context, amount: amount, rect: rect.insetBy(dx: 0.75, dy: 2), scheme: scheme, contrast: contrast)
            }
        }
    }

    /// Dry hours are gray, and hours without data are empty with an outline, so that a gap is not mistaken for dry
    /// weather.
    static func drawCell(
        _ context: inout GraphicsContext,
        amount: Double?,
        rect: CGRect,
        scheme: ColorScheme,
        contrast: ColorSchemeContrast = .standard
    ) {
        let increased = contrast == .increased
        guard let amount, amount.isFinite else {
            let outline = Path(roundedRect: rect.insetBy(dx: 0.5, dy: 0.5), cornerRadius: 2)
            context.stroke(
                outline,
                with: .color(increased ? Color.primary.opacity(0.65) : .secondary.opacity(0.6)),
                style: StrokeStyle(lineWidth: increased ? 1.0 : 0.75, dash: [2, 1.5])
            )
            return
        }
        if ConsensusEngine.isRain(amount) {
            let floorOpacity = increased ? 0.48 : 0.35
            let opacity = min(floorOpacity + (1 - floorOpacity) * (max(amount, 0) / 6).squareRoot(), 1)
            context.fill(Path(roundedRect: rect, cornerRadius: 2), with: .color(Theme.rain(scheme).opacity(opacity)))
        } else {
            let dryOpacity = increased ? (scheme == .dark ? 0.16 : 0.13) : 0.09
            let path = Path(roundedRect: rect, cornerRadius: 2)
            context.fill(path, with: .color(Color.primary.opacity(dryOpacity)))
            if increased {
                context.stroke(
                    Path(roundedRect: rect.insetBy(dx: 0.25, dy: 0.25), cornerRadius: 2),
                    with: .color(Theme.border(scheme, contrast: .increased).opacity(0.65)),
                    lineWidth: 0.5
                )
            }
        }
    }
}

/// "Now", then an hour out of three. Midnight has the name of the day.
private struct RainAxis: View, Equatable {
    let data: RainStripsData

    var body: some View {
        Canvas { context, size in
            let count = data.timeline.hours.count
            guard count > 0, size.width > 8 else { return }
            let width = size.width / CGFloat(count)
            var occupied: [ClosedRange<CGFloat>] = []
            func place(_ resolved: GraphicsContext.ResolvedText, centeredAt x: CGFloat) {
                let w = resolved.measure(in: CGSize(width: 120, height: 24)).width
                let leading = CGFloat(ChartLayout.clampedLabelX(
                    centerX: Double(x),
                    labelWidth: Double(w),
                    minX: 0,
                    maxX: Double(size.width)
                ))
                let range = (leading - 3)...(leading + w + 3)
                guard !occupied.contains(where: { $0.overlaps(range) }) else { return }
                occupied.append(range)
                context.draw(resolved, at: CGPoint(x: leading, y: size.height / 2), anchor: .leading)
            }

            let nowResolved = context.resolve(text("Now"))
            let nowWidth = nowResolved.measure(in: CGSize(width: 80, height: 24)).width
            occupied.append(-2...(nowWidth + 4))
            context.draw(nowResolved, at: CGPoint(x: 0, y: size.height / 2), anchor: .leading)

            for hour in 0..<count where hour >= 1 {
                let time = data.grid.time(at: hour)
                let hourOfDay = data.labels.hourOfDay(time)
                guard hourOfDay == 0 || (hour >= 3 && hourOfDay % 3 == 0) else { continue }
                let label = context.resolve(
                    hourOfDay == 0
                        ? text(data.labels.weekday(time)).fontWeight(.semibold).styled(.primary)
                        : text(data.labels.hour(time))
                )
                place(label, centeredAt: (CGFloat(hour) + 0.5) * width)
            }
        }
    }

    private func text(_ string: String) -> Text {
        Text(string)
            .font(.system(size: 9.5, weight: data.contrast == .increased ? .medium : .regular))
            .monospacedDigit()
            .styled(data.contrast == .increased ? Color.primary.opacity(0.82) : Color.secondary)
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

/// Minimalist 24-hour accumulated rainfall vs snowfall split bar inside Rain Timeline.
private struct PrecipitationTotalsBar: View {
    let totals: PrecipitationTotals24h
    let formatter: UnitFormatter
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast

    @Environment(\.layoutDirection) private var layoutDirection
    private var isIncreasedContrast: Bool { contrast == .increased }
    private var mutedInk: Color { isIncreasedContrast ? Color.primary.opacity(0.80) : Color.secondary }

    private var snowColor: Color {
        scheme == .dark ? Color(hex: 0x9ACCF8) : Color(hex: 0x5D92C2)
    }

    private var snowHatchColor: Color {
        scheme == .dark ? Color.black.opacity(0.42) : Color.white.opacity(0.55)
    }

    var body: some View {
        let totalText = formatter.precipitation(totals.medianTotalMm)
        let rangeText: String? = (totals.modelCount >= 2 && totals.maxTotalMm - totals.minTotalMm >= 0.1)
            ? "(\(formatter.precipitation(totals.minTotalMm, includeUnit: false))–\(formatter.precipitation(totals.maxTotalMm)))"
            : nil
        let rainText = totals.hasRain ? "Rain \(formatter.precipitation(totals.rainMm))" : nil
        let snowText = totals.hasSnow
            ? "Snow ~\(formatter.snowDepth(totals.estimatedSnowCm)) (\(formatter.precipitation(totals.snowWaterEqMm)) liquid)"
            : nil

        VStack(alignment: .leading, spacing: 5) {
            Rectangle()
                .fill(Theme.border(scheme, contrast: contrast))
                .frame(height: isIncreasedContrast ? 1 : 0.5)

            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text("24\u{00A0}h accumulation")
                    .font(.system(size: 10.5, weight: .medium))
                    .monospacedDigit()
                    .foregroundStyle(mutedInk)
                Spacer(minLength: 4)
                Text(UnitFormatter.nonBreakingUnits(rangeText.map { "\(totalText) \($0)" } ?? totalText))
                    .font(.system(size: 10.5, weight: .semibold))
                    .monospacedDigit()
                    .foregroundStyle(.primary)
            }
            .lineLimit(1)

            if totals.medianTotalMm.isFinite && totals.medianTotalMm >= 0.05 {
                Canvas { context, size in
                    let fullRect = CGRect(origin: .zero, size: size)
                    context.fill(
                        Path(roundedRect: fullRect, cornerRadius: size.height / 2),
                        with: .color(Color.primary.opacity(isIncreasedContrast ? 0.18 : 0.08))
                    )

                    let gap: CGFloat = (totals.hasRain && totals.hasSnow) ? 2 : 0
                    let usable = max(size.width - gap, 0)
                    let safeRain = totals.rainShare.isFinite ? min(max(totals.rainShare, 0), 1) : 0
                    let safeSnow = totals.snowShare.isFinite ? min(max(totals.snowShare, 0), 1) : 0
                    let rainW = usable * CGFloat(safeRain)
                    let snowW = usable * CGFloat(safeSnow)

                    let isRTL = layoutDirection == .rightToLeft
                    context.clip(to: Path(roundedRect: fullRect, cornerRadius: size.height / 2))

                    if rainW > 0.5 {
                        let rainX = isRTL ? size.width - rainW : 0
                        context.fill(
                            Path(CGRect(x: rainX, y: 0, width: rainW, height: size.height)),
                            with: .color(Theme.rain(scheme))
                        )
                    }
                    if snowW > 0.5 {
                        let snowX: CGFloat = isRTL
                            ? max(size.width - (rainW > 0.5 ? rainW + gap : 0) - snowW, 0)
                            : (rainW > 0.5 ? rainW + gap : 0)
                        let snowRect = CGRect(x: snowX, y: 0, width: snowW, height: size.height)
                        context.fill(Path(snowRect), with: .color(snowColor))
                        var hatch = Path()
                        var x = snowX - size.height
                        while x < snowX + snowW + size.height {
                            hatch.move(to: CGPoint(x: x, y: size.height))
                            hatch.addLine(to: CGPoint(x: x + size.height, y: 0))
                            x += 5.5
                        }
                        context.clip(to: Path(snowRect))
                        context.stroke(hatch, with: .color(snowHatchColor), lineWidth: 1)
                    }
                }
                .frame(height: 5.5)
                .accessibilityHidden(true)
            }

            HStack(spacing: 10) {
                if let rainText {
                    HStack(spacing: 4) {
                        Circle().fill(Theme.rain(scheme)).frame(width: 6, height: 6)
                        Text(rainText)
                    }
                }
                if let snowText {
                    HStack(spacing: 4) {
                        RoundedRectangle(cornerRadius: 1.5, style: .continuous)
                            .fill(snowColor)
                            .frame(width: 6, height: 6)
                        Text(snowText)
                    }
                }
                if totals.medianTotalMm < 0.05, rangeText != nil {
                    Text("Minority precipitation signal across \(UnitFormatter.plural(totals.modelCount, "model"))")
                }
            }
            .font(.system(size: 10))
            .monospacedDigit()
            .foregroundStyle(mutedInk)
            .lineLimit(1)
            .minimumScaleFactor(0.85)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(spokenSummary(totalText: totalText, rangeText: rangeText, rainText: rainText, snowText: snowText))
    }

    private func spokenSummary(totalText: String, rangeText: String?, rainText: String?, snowText: String?) -> String {
        var parts = ["24-hour accumulated precipitation: median \(totalText)"]
        if let rangeText {
            parts.append("model range \(rangeText.trimmingCharacters(in: CharacterSet(charactersIn: "()")))")
        }
        if let rainText { parts.append(rainText) }
        if let snowText { parts.append(snowText) }
        return parts.joined(separator: ". ")
    }
}
