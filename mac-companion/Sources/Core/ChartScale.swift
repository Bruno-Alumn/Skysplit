// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Vertical axis of the chart: round bounds, and a few round values in between.
struct ChartScale: Equatable, Sendable {
    let lower: Double
    let upper: Double
    let step: Double

    var ticks: [Double] {
        guard step > 0, step.isFinite, lower.isFinite, upper.isFinite, upper >= lower else { return [] }
        let estimatedCount = (upper - lower) / step
        guard estimatedCount.isFinite, estimatedCount <= 64 else { return [Self.cleanZero(lower), Self.cleanZero(upper)] }
        return Array(stride(from: lower, through: upper + step / 1000, by: step)).map(Self.cleanZero)
    }

    /// Enough to tell two ticks apart (0 for integer steps, 1 for tenths like 0.5/2.5, 2 for hundredths).
    var decimals: Int {
        guard step.isFinite, step > 0 else { return 0 }
        if abs(step - step.rounded()) < 1e-9 { return 0 }
        if abs(step * 10 - (step * 10).rounded()) < 1e-9 { return 1 }
        return 2
    }

    /// - Parameter values: in the displayed unit.
    /// - Parameter minSpan: optional override (e.g. `0.1` for precipitation in inches).
    init(values: [Double], metric: Metric, minSpan customMinSpan: Double? = nil) {
        if metric == .clouds || metric == .humidity {
            (lower, upper, step) = (0, 100, 25)
            return
        }

        let finite = values.filter { $0.isFinite && abs($0) <= 1e9 }
        var low = finite.min() ?? 0
        var high = finite.max() ?? 0
        // A flat line in the middle of the chart says "models agree" better than a zoom on tenths of a degree.
        let defaultSpan: Double = metric == .rain ? 1 : 4
        let minSpan = (customMinSpan.flatMap { $0.isFinite && $0 > 0 && $0 <= 1e6 ? $0 : nil }) ?? defaultSpan
        if metric == .temperature {
            if high - low < minSpan {
                let middle = (low + high) / 2
                low = middle - minSpan / 2
                high = middle + minSpan / 2
            }
        } else {
            // Wind and rain start at zero, so that heights can be compared.
            low = 0
            high = max(high, minSpan)
        }

        var step = Self.roundStep((high - low) / 4)
        var lower = Self.cleanZero((low / step).rounded(.down) * step)
        var upper = Self.cleanZero((high / step).rounded(.up) * step)
        if !(upper > lower) || !lower.isFinite || !upper.isFinite {
            lower = Self.cleanZero(low)
            upper = Self.cleanZero(low + max(step, minSpan))
            step = Self.roundStep((upper - lower) / 4)
        }

        // Refine oversized 5×10^k steps (e.g. -40..50°C or 0..100 mm) to 2.5×10^k (25, 250...)
        // when the initial bounds would leave only 2–3 ticks across a wide extreme range.
        let rawInitialIntervals = (upper - lower) / step
        if rawInitialIntervals.isFinite, rawInitialIntervals >= 0, rawInitialIntervals <= 10_000 {
            let initialTickCount = Int(rawInitialIntervals.rounded()) + 1
            if initialTickCount <= 3, step >= 10 {
                let half = step / 2
                let halfLower = Self.cleanZero((low / half).rounded(.down) * half)
                let halfUpper = Self.cleanZero((high / half).rounded(.up) * half)
                let rawHalfIntervals = (halfUpper - halfLower) / half
                if rawHalfIntervals.isFinite, rawHalfIntervals >= 0, rawHalfIntervals <= 10_000 {
                    let halfCount = Int(rawHalfIntervals.rounded()) + 1
                    if (4...6).contains(halfCount) {
                        step = half
                        lower = halfLower
                        upper = halfUpper
                    }
                }
            }
        }

        self.step = step
        self.lower = lower
        self.upper = upper
    }

    /// 1, 2 or 5 times a power of ten.
    static func roundStep(_ raw: Double) -> Double {
        guard raw > 0, raw.isFinite else { return 1 }
        let magnitude = pow(10, log10(raw).rounded(.down))
        let normalized = raw / magnitude
        let rounded: Double = normalized <= 1 ? 1 : normalized <= 2 ? 2 : normalized <= 5 ? 5 : 10
        return rounded * magnitude
    }

    private static func cleanZero(_ value: Double) -> Double {
        abs(value) < 1e-12 ? 0.0 : value
    }
}

/// Adaptive vertical geometry and typography rhythm for a scrubbed chart tooltip,
/// guaranteeing the tooltip stays strictly within plot bounds above the X-axis gutter.
struct ChartTooltipVerticalLayout: Equatable, Sendable {
    /// Clamped top Y offset inside the chart container (`>= 0`).
    let y: Double
    /// Maximum allowed height so `y + maxHeight <= max(plotMaxY - bottomClearance, 0)`.
    let maxHeight: Double
    /// Conservative estimated natural height of the tooltip under the selected rhythm.
    let estimatedHeight: Double
    /// Header timestamp font size in points.
    let headerFontSize: Double
    /// Data-row font size in points.
    let rowFontSize: Double
    /// Delta-column font size in points.
    let deltaFontSize: Double
    /// Vertical spacing between stack items in points.
    let rowSpacing: Double
    /// Top and bottom inner padding of the tooltip card in points.
    let verticalPadding: Double
    /// Top and bottom padding around the Consensus divider in points.
    let dividerVerticalPadding: Double
    /// Bottom padding beneath the timestamp header in points.
    let headerBottomPadding: Double

    /// Bottom edge of the tooltip's rendered frame (`y + min(estimatedHeight, maxHeight)`).
    var bottomY: Double { y + min(estimatedHeight, maxHeight) }
    /// Hard maximum bottom edge (`y + maxHeight`).
    var maxBottomY: Double { y + maxHeight }
}

/// Pure, testable geometry clamping and VoiceOver summary builders shared by chart, timeline,
/// pressure curve, and severe-advisory views.
enum ChartLayout {
    static let defaultTooltipWidth: Double = 196
    static let defaultTooltipTopMargin: Double = 2
    static let defaultTooltipBottomClearance: Double = 4

    /// Recommended main forecast chart canvas height (plot + 10pt top + 20pt X-axis gutter)
    /// so 6–7 model curves and scrubbed tooltips breathe comfortably above X-axis labels
    /// without shifting height when switching between Temp, Wind, Rain, and Clouds.
    static func recommendedChartHeight(modelCount: Int) -> Double {
        let count = max(modelCount, 0)
        if count >= 7 { return 192 }
        if count == 6 { return 180 }
        return 168
    }

    /// Recommended Accuracy trend plot height so scrubbed tooltips for 5–7 ranked models
    /// stay strictly above the X-axis date labels beneath the canvas.
    static func recommendedAccuracyPlotHeight(modelCount: Int) -> Double {
        let count = max(modelCount, 0)
        if count >= 7 { return 132 }
        if count == 6 { return 124 }
        return 116
    }

    private struct TooltipRhythm {
        let headerFontSize: Double
        let headerLineHeight: Double
        let rowFontSize: Double
        let rowLineHeight: Double
        let deltaFontSize: Double
        let rowSpacing: Double
        let verticalPadding: Double
        let dividerVerticalPadding: Double
        let headerBottomPadding: Double
    }

    private static let tooltipRhythms: [TooltipRhythm] = [
        // Standard: crisp full-size typography (fits 1–6 models on Temp/Rain/Clouds and 1–5 on Accuracy)
        TooltipRhythm(
            headerFontSize: 10.5, headerLineHeight: 13.0,
            rowFontSize: 10.0, rowLineHeight: 12.5,
            deltaFontSize: 9.0,
            rowSpacing: 1.5, verticalPadding: 5.5,
            dividerVerticalPadding: 2.0, headerBottomPadding: 1.0
        ),
        // Compact: tight, crisp tabular rhythm (fits 6–7 models including Wind + Gusts with air above X-axis)
        TooltipRhythm(
            headerFontSize: 10.0, headerLineHeight: 12.5,
            rowFontSize: 9.5, rowLineHeight: 12.0,
            deltaFontSize: 8.75,
            rowSpacing: 1.0, verticalPadding: 4.5,
            dividerVerticalPadding: 1.5, headerBottomPadding: 0.5
        ),
        // Dense: constrained-height fallback keeping all rows legible without clipping
        TooltipRhythm(
            headerFontSize: 9.5, headerLineHeight: 12.0,
            rowFontSize: 9.0, rowLineHeight: 11.2,
            deltaFontSize: 8.5,
            rowSpacing: 0.5, verticalPadding: 3.5,
            dividerVerticalPadding: 1.0, headerBottomPadding: 0.5
        ),
        // Ultra-dense: extreme short-viewport fallback
        TooltipRhythm(
            headerFontSize: 9.0, headerLineHeight: 11.2,
            rowFontSize: 8.5, rowLineHeight: 10.6,
            deltaFontSize: 8.0,
            rowSpacing: 0.25, verticalPadding: 3.0,
            dividerVerticalPadding: 0.5, headerBottomPadding: 0.0
        ),
    ]

    /// Computes vertical placement, max height, and adaptive rhythm for a scrubbed chart tooltip
    /// so its bottom border always sits strictly at or above `plotMaxY - bottomClearance`,
    /// never slicing across X-axis tick marks or labels.
    static func tooltipVerticalLayout(
        plotMinY: Double,
        plotMaxY: Double,
        modelCount: Int,
        hasConsensusRow: Bool = true,
        hasSpreadRow: Bool = true,
        hasGustRow: Bool = false,
        includeDivider: Bool = true,
        topMargin: Double = defaultTooltipTopMargin,
        bottomClearance: Double = defaultTooltipBottomClearance
    ) -> ChartTooltipVerticalLayout {
        let safePlotMaxY = plotMaxY.isFinite ? max(plotMaxY, 0) : 0
        let safeClearance = bottomClearance.isFinite ? max(bottomClearance, 0) : defaultTooltipBottomClearance
        let safeTopMargin = topMargin.isFinite ? max(topMargin, 0) : defaultTooltipTopMargin
        let maxAllowedBottom = max(safePlotMaxY - safeClearance, 0)
        let clampedY = min(safeTopMargin, maxAllowedBottom)
        let maxHeight = max(maxAllowedBottom - clampedY, 0)

        let safeModels = max(modelCount, 0)
        let summaryRows = (hasConsensusRow ? 1 : 0) + (hasSpreadRow ? 1 : 0) + (hasGustRow ? 1 : 0)
        let dataRows = safeModels + summaryRows
        let stackItems = 1 + dataRows + (includeDivider ? 1 : 0)

        func estimate(_ r: TooltipRhythm) -> Double {
            let dividerHeight = includeDivider ? (1.0 + 2.0 * r.dividerVerticalPadding) : 0.0
            let gaps = Double(max(stackItems - 1, 0)) * r.rowSpacing
            return 2.0 * r.verticalPadding
                + r.headerLineHeight
                + r.headerBottomPadding
                + Double(dataRows) * r.rowLineHeight
                + dividerHeight
                + gaps
        }

        var chosen = tooltipRhythms.last!
        var chosenEstimate = estimate(chosen)
        for rhythm in tooltipRhythms {
            let h = estimate(rhythm)
            if h <= maxHeight + 1e-6 {
                chosen = rhythm
                chosenEstimate = h
                break
            }
        }

        // If plotMinY is well above topMargin and we have generous spare space, stay anchored cleanly at clampedY.
        _ = plotMinY
        return ChartTooltipVerticalLayout(
            y: clampedY,
            maxHeight: maxHeight,
            estimatedHeight: chosenEstimate,
            headerFontSize: chosen.headerFontSize,
            rowFontSize: chosen.rowFontSize,
            deltaFontSize: chosen.deltaFontSize,
            rowSpacing: chosen.rowSpacing,
            verticalPadding: chosen.verticalPadding,
            dividerVerticalPadding: chosen.dividerVerticalPadding,
            headerBottomPadding: chosen.headerBottomPadding
        )
    }

    /// Clamps tooltip width so narrow viewports never clip the hover card past horizontal bounds.
    static func tooltipWidth(preferred: Double = defaultTooltipWidth, containerWidth: Double) -> Double {
        guard containerWidth.isFinite, containerWidth > 0 else { return 0 }
        let safePreferred = preferred.isFinite && preferred > 0 ? preferred : defaultTooltipWidth
        let maxFit = max(containerWidth - 8, min(containerWidth, 120))
        return min(safePreferred, min(containerWidth, maxFit))
    }

    /// Places a hover tooltip on the roomier side of `anchorX` and clamps strictly inside `[0, containerWidth - tooltipWidth]`.
    static func tooltipX(
        anchorX: Double,
        plotMidX: Double,
        containerWidth: Double,
        tooltipWidth: Double,
        gap: Double = 10
    ) -> Double {
        guard anchorX.isFinite, plotMidX.isFinite, containerWidth.isFinite, tooltipWidth.isFinite else { return 0 }
        let maxX = max(containerWidth - tooltipWidth, 0)
        let raw = anchorX < plotMidX ? (anchorX + gap) : (anchorX - gap - tooltipWidth)
        return min(max(raw, 0), maxX)
    }

    /// Clamps an axis label's leading X coordinate inside `[minX, maxX - labelWidth]` (or `[0, max(maxX - labelWidth, 0)]`
    /// when the label is wider than the plot) so extreme ticks never clip off-screen on narrow widths.
    static func clampedLabelX(
        centerX: Double,
        labelWidth: Double,
        minX: Double,
        maxX: Double
    ) -> Double {
        guard centerX.isFinite, labelWidth.isFinite, minX.isFinite, maxX.isFinite else { return 0 }
        let ideal = centerX - labelWidth / 2
        let upper = maxX - labelWidth
        if upper < minX {
            return max(min(ideal, upper), 0)
        }
        return min(max(ideal, minX), upper)
    }

    private static func metricName(_ metric: Metric) -> String {
        switch metric {
        case .temperature: return "Temperature"
        case .wind: return "Wind speed"
        case .rain: return "Rain"
        case .clouds: return "Cloud cover"
        case .humidity: return "Humidity"
        }
    }

    /// Concise VoiceOver summary for the multi-model chart including trend/dry-wet status, range, peak spread & model count.
    static func chartSummary(
        comparison: Comparison,
        metric: Metric,
        formatter: UnitFormatter,
        labels: TimeLabels,
        horizonLabel: String,
        modelCount: Int
    ) -> String {
        let count = comparison.grid.size
        let labelName = metricName(metric)
        guard count > 0 else {
            return "\(labelName) forecast chart for \(horizonLabel), no data"
        }
        var points: [(hour: Int, median: Double, spread: Double, models: Int)] = []
        points.reserveCapacity(count)
        for h in 0..<count {
            if let env = comparison.consensus[h][metric], env.median.isFinite {
                let spread = env.spread.isFinite ? env.spread : 0
                points.append((h, env.median, spread, env.count))
            }
        }
        guard !points.isEmpty else {
            return "\(labelName) forecast chart for \(horizonLabel), no data"
        }

        let lo = points.map(\.median).min()!
        let hi = points.map(\.median).max()!
        let modelsText = UnitFormatter.plural(max(modelCount, 1), "model")
        let peakSpread = points.filter { $0.models >= 2 }.map(\.spread).max()

        if metric == .rain {
            let wetHours = points.filter { ConsensusEngine.isRain($0.median) }
            if wetHours.isEmpty {
                return "Rain forecast chart for \(horizonLabel), dry across \(modelsText)"
            }
            let peak = wetHours.max { $0.median < $1.median }!
            let peakStr = formatter.detailed(peak.median, metric: .rain)
            let peakWhen = labels.dayTime(comparison.grid.time(at: peak.hour))
            return "Rain forecast chart for \(horizonLabel), \(UnitFormatter.plural(wetHours.count, "wet hour")), peaking at \(peakStr) around \(peakWhen) across \(modelsText)"
        }

        let loStr = formatter.detailed(lo, metric: metric)
        let hiStr = formatter.detailed(hi, metric: metric)

        let trendNote: String = {
            guard points.count >= 2 else { return "" }
            let delta = points.last!.median - points.first!.median
            let threshold: Double = metric == .temperature ? 1.5 : (metric == .wind ? 2.5 : 15.0)
            if delta >= threshold { return ", trending up" }
            if delta <= -threshold { return ", trending down" }
            return ", mostly steady"
        }()

        var gustNote = ""
        if metric == .wind,
           let peakGust = (0..<count).compactMap({ comparison.consensus[$0].windGusts?.median }).filter(\.isFinite).max() {
            gustNote = ", gusts peaking at \(formatter.detailed(peakGust, metric: .wind))"
        }

        var spreadNote = ""
        if let peakSpread, peakSpread > 0.05 {
            spreadNote = ", max spread \(formatter.delta(peakSpread, metric: metric))"
        }

        return "\(labelName) forecast chart for \(horizonLabel), consensus \(loStr) to \(hiStr)\(trendNote)\(gustNote)\(spreadNote) across \(modelsText)"
    }

    /// Concise VoiceOver summary for `SevereAdvisoryStrip` including severity tier, source, timing, and count.
    static func severeAdvisorySummary(
        advisories: [WeatherAdvisory],
        timeLabels: TimeLabels
    ) -> String {
        guard let primary = advisories.first else { return "" }
        let tier: String = {
            switch primary.severity {
            case .extreme: return "Extreme warning"
            case .severe: return "Severe watch"
            case .moderate: return "Moderate advisory"
            }
        }()
        let sourcePart = primary.isOfficial ? "from \(primary.source)" : "from model consensus"
        var parts = ["\(tier) \(sourcePart)", primary.title]
        if !primary.summary.isEmpty {
            parts.append(primary.summary)
        }
        if let expires = primary.expires {
            parts.append("until \(timeLabels.dayTime(expires))")
        }
        let extraCount = max(advisories.count - 1, 0)
        if extraCount > 0 {
            parts.append("plus \(UnitFormatter.plural(extraCount, "more advisory", "more advisories"))")
        }
        return parts.joined(separator: ". ")
    }
}

/// Scroll-aware leading and trailing edge-fade opacities for horizontally overflowing tables
/// (such as macOS `MatrixView`). Returns `.none` whenever content fits without scrolling.
struct HorizontalEdgeFade: Equatable, Sendable {
    let leadingAlpha: Double
    let trailingAlpha: Double

    static let none = HorizontalEdgeFade(leadingAlpha: 0, trailingAlpha: 0)

    /// Computes leading and trailing edge-fade opacities in `[0, 1]` from horizontal scroll geometry.
    static func compute(
        scrollOffset: Double,
        contentWidth: Double,
        viewportWidth: Double,
        rampDistance: Double = 24
    ) -> HorizontalEdgeFade {
        guard scrollOffset.isFinite, contentWidth.isFinite, viewportWidth.isFinite, rampDistance.isFinite,
              viewportWidth > 0, rampDistance > 0 else {
            return .none
        }
        let maxScroll = contentWidth - viewportWidth
        guard maxScroll > 1.0 else {
            return .none
        }
        let clampedOffset = min(max(scrollOffset, 0), maxScroll)
        let leading = min(max(clampedOffset / rampDistance, 0), 1)
        let trailing = min(max((maxScroll - clampedOffset) / rampDistance, 0), 1)
        return HorizontalEdgeFade(leadingAlpha: leading, trailingAlpha: trailing)
    }

    /// Clamps an edge-fade band width so narrow viewports keep ample readable interior space.
    static func fadeWidth(preferred: Double, viewportWidth: Double, maxFraction: Double = 0.22) -> Double {
        guard preferred.isFinite, viewportWidth.isFinite, maxFraction.isFinite,
              preferred > 0, viewportWidth > 0, maxFraction > 0 else {
            return 0
        }
        return min(preferred, viewportWidth * maxFraction)
    }
}

/// Pure 2D point for platform-agnostic spline interpolation (no CoreGraphics/AppKit dependency).
struct SplinePoint: Equatable, Sendable {
    let x: Double
    let y: Double
}

/// One cubic Bézier segment from `start` to `end` with control points `control1` and `control2`.
struct CubicSplineSegment: Equatable, Sendable {
    let start: SplinePoint
    let control1: SplinePoint
    let control2: SplinePoint
    let end: SplinePoint

    /// Evaluates the cubic Bézier curve at parameter `t` in `[0, 1]`.
    func evaluate(at t: Double) -> SplinePoint {
        let u = 1.0 - t
        let u2 = u * u
        let t2 = t * t
        let b0 = u2 * u
        let b1 = 3.0 * u2 * t
        let b2 = 3.0 * u * t2
        let b3 = t2 * t
        return SplinePoint(
            x: b0 * start.x + b1 * control1.x + b2 * control2.x + b3 * end.x,
            y: b0 * start.y + b1 * control1.y + b2 * control2.y + b3 * end.y
        )
    }

    /// Returns the exact geometrically identical segment traversed from `end` back to `start`.
    var reversed: CubicSplineSegment {
        CubicSplineSegment(start: end, control1: control2, control2: control1, end: start)
    }
}

/// Fritsch–Carlson monotone cubic Hermite spline builder: passes through every data knot
/// with C¹-smooth organic curvature and strictly zero vertical overshoot.
enum MonotoneSpline {
    /// Computes cubic Bézier segments connecting `points` (ordered left-to-right by `x`).
    static func segments(for points: [SplinePoint]) -> [CubicSplineSegment] {
        let n = points.count
        guard n >= 2 else { return [] }
        if n == 2 {
            let p0 = points[0]
            let p1 = points[1]
            let dx = p1.x - p0.x
            let dy = p1.y - p0.y
            return [
                CubicSplineSegment(
                    start: p0,
                    control1: SplinePoint(x: p0.x + dx / 3.0, y: p0.y + dy / 3.0),
                    control2: SplinePoint(x: p1.x - dx / 3.0, y: p1.y - dy / 3.0),
                    end: p1
                )
            ]
        }

        var d = [Double](repeating: 0, count: n - 1)
        for k in 0..<(n - 1) {
            let dx = points[k + 1].x - points[k].x
            if dx.isFinite && abs(dx) > 1e-9 {
                let dy = points[k + 1].y - points[k].y
                d[k] = dy.isFinite ? dy / dx : 0
            }
        }

        var m = [Double](repeating: 0, count: n)
        m[0] = d[0]
        m[n - 1] = d[n - 2]
        for k in 1..<(n - 1) {
            m[k] = (d[k - 1] * d[k] <= 0) ? 0 : (d[k - 1] + d[k]) * 0.5
        }

        for k in 0..<(n - 1) {
            if abs(d[k]) < 1e-9 {
                m[k] = 0
                m[k + 1] = 0
            } else {
                let a = m[k] / d[k]
                let b = m[k + 1] / d[k]
                let r2 = a * a + b * b
                if r2 > 9.0 {
                    let tau = 3.0 / r2.squareRoot()
                    m[k] = tau * a * d[k]
                    m[k + 1] = tau * b * d[k]
                }
            }
        }

        var result: [CubicSplineSegment] = []
        result.reserveCapacity(n - 1)
        for k in 0..<(n - 1) {
            let p0 = points[k]
            let p1 = points[k + 1]
            let h = p1.x - p0.x
            let cp1 = SplinePoint(x: p0.x + h / 3.0, y: p0.y + m[k] * h / 3.0)
            let cp2 = SplinePoint(x: p1.x - h / 3.0, y: p1.y - m[k + 1] * h / 3.0)
            result.append(CubicSplineSegment(start: p0, control1: cp1, control2: cp2, end: p1))
        }
        return result
    }

    /// Reverses a sequence of connected cubic Bézier segments so a lower envelope boundary
    /// can be traced cleanly right-to-left with exact symmetry.
    static func reversed(_ segments: [CubicSplineSegment]) -> [CubicSplineSegment] {
        segments.reversed().map(\.reversed)
    }
}
