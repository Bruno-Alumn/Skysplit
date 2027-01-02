// SPDX-License-Identifier: LGPL-3.0-only
import CoreGraphics
import Foundation
import UIKit

/// Renders a high-DPI (`@2x` / `1200×1400 px`) Light & Dark editorial PNG forecast Share Card `UIImage`
/// matching Skysplit's cross-platform Share Card instrument layout, using Fritsch–Carlson monotone
/// cubic Hermite splines for all model curves, solid primary-ink Consensus curve, smooth Spread band,
/// and exact canonical 7-model & `Confidence` tokens via `IOSTheme`.
@MainActor
enum IOSShareCardRenderer {
    /// Logical point dimensions rendered at `@2x` scale (`1200×1400` physical pixels).
    static let logicalSize = CGSize(width: 600, height: 700)
    static let renderScale: CGFloat = 2.0

    /// Renders `snapshot` into a crisp `@2x` (`1200×1400`) `UIImage` in ink-on-white (light) or true OLED `#000000` (dark).
    static func renderImage(
        _ snapshot: ShareCardSnapshot,
        isDark: Bool,
        increasedContrast: Bool = false
    ) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = renderScale
        format.opaque = true
        format.preferredRange = .standard

        let renderer = UIGraphicsImageRenderer(size: logicalSize, format: format)
        return renderer.image { ctx in
            drawPoster(
                in: ctx.cgContext,
                snapshot: snapshot,
                isDark: isDark,
                increasedContrast: increasedContrast
            )
        }
    }

    /// Renders `snapshot` into PNG bytes (`1200×1400 px`).
    static func renderPNGData(
        _ snapshot: ShareCardSnapshot,
        isDark: Bool,
        increasedContrast: Bool = false
    ) -> Data? {
        renderImage(snapshot, isDark: isDark, increasedContrast: increasedContrast).pngData()
    }

    // MARK: - Palette

    private struct Palette {
        let paper: UIColor
        let ink: UIColor
        let softInk: UIColor
        let hairline: UIColor
        let bandFill: UIColor
        let rainFill: UIColor
        let gustStroke: UIColor
        let freezingLine: UIColor
        let freezingLabel: UIColor
        let isDark: Bool
        let increasedContrast: Bool

        init(isDark: Bool, increasedContrast: Bool) {
            self.isDark = isDark
            self.increasedContrast = increasedContrast
            if isDark {
                paper = Self.color(0x000000)
                ink = Self.color(0xF4F5F6)
                softInk = Self.color(increasedContrast ? 0xCDD3DC : 0x8F949C)
                hairline = Self.color(increasedContrast ? 0x3D434D : 0x1F2226)
                bandFill = Self.color(0xF4F5F6, alpha: increasedContrast ? 0.18 : 0.12)
                rainFill = Self.color(0x52A8FF, alpha: increasedContrast ? 0.56 : 0.42)
                gustStroke = Self.color(0xE8A825, alpha: increasedContrast ? 0.96 : 0.85)
                freezingLine = Self.color(increasedContrast ? 0x6EBCFF : 0x52A8FF, alpha: increasedContrast ? 0.78 : 0.50)
                freezingLabel = Self.color(increasedContrast ? 0x6EBCFF : 0x52A8FF, alpha: increasedContrast ? 1.0 : 0.88)
            } else {
                paper = Self.color(0xFFFFFF)
                ink = Self.color(0x0D1014)
                softInk = Self.color(increasedContrast ? 0x363C45 : 0x666B73)
                hairline = Self.color(increasedContrast ? 0xB8BFC8 : 0xE7E8EA)
                bandFill = Self.color(0x0D1014, alpha: increasedContrast ? 0.13 : 0.08)
                rainFill = Self.color(0x1C64D1, alpha: increasedContrast ? 0.48 : 0.34)
                gustStroke = Self.color(0xC98500, alpha: increasedContrast ? 0.96 : 0.85)
                freezingLine = Self.color(increasedContrast ? 0x1149A8 : 0x1C64D1, alpha: increasedContrast ? 0.72 : 0.40)
                freezingLabel = Self.color(increasedContrast ? 0x1149A8 : 0x1C64D1, alpha: increasedContrast ? 1.0 : 0.84)
            }
        }

        func agreementColor(_ confidence: Confidence) -> UIColor {
            IOSTheme.uiColor(for: confidence, isDark: isDark)
        }

        func modelColor(_ model: WeatherModel) -> UIColor {
            IOSTheme.uiColor(for: model, isDark: isDark)
        }

        static func color(_ hex: UInt32, alpha: CGFloat = 1.0) -> UIColor {
            UIColor(
                red: CGFloat((hex >> 16) & 0xFF) / 255.0,
                green: CGFloat((hex >> 8) & 0xFF) / 255.0,
                blue: CGFloat(hex & 0xFF) / 255.0,
                alpha: alpha
            )
        }
    }

    // MARK: - Poster Layout (600×700 pt @2x = 1200×1400 px)

    private static func drawPoster(
        in cg: CGContext,
        snapshot: ShareCardSnapshot,
        isDark: Bool,
        increasedContrast: Bool
    ) {
        let palette = Palette(isDark: isDark, increasedContrast: increasedContrast)
        let width = logicalSize.width
        let height = logicalSize.height
        let pad: CGFloat = 38

        let innerWidth = width - pad * 2

        // 1. Crisp paper (Light) / true OLED black (Dark)
        cg.setFillColor(palette.paper.cgColor)
        cg.fill(CGRect(x: 0, y: 0, width: width, height: height))

        // 2. Header: Auto-fitted City (guaranteed >= 24pt gap from SKYSPLIT) + wordmark + subtitle
        let wordmarkFont = UIFont.systemFont(ofSize: 13.5, weight: .semibold)
        let wordmarkWidth = measureText("SKYSPLIT", font: wordmarkFont, tracking: 1.4).width
        let cityMaxWidth = max(160, innerWidth - ceil(wordmarkWidth) - 24)
        let cityFont = fittingFont(
            for: snapshot.cityName,
            maxWidth: cityMaxWidth,
            maxSize: 28,
            minSize: 20,
            weight: .bold
        )
        // Vertically center the fitted city title cleanly within the header band
        let cityY: CGFloat = 34 + (28 - cityFont.pointSize) * 0.45
        drawText(
            snapshot.cityName,
            at: CGPoint(x: pad, y: cityY),
            font: cityFont,
            color: palette.ink,
            maxWidth: cityMaxWidth
        )
        drawText(
            "SKYSPLIT",
            at: CGPoint(x: width - pad, y: 41),
            font: wordmarkFont,
            color: palette.softInk,
            alignment: .right,
            tracking: 1.4
        )
        let subtitleFont = fittingFont(
            for: snapshot.subtitle,
            maxWidth: innerWidth,
            maxSize: 13.5,
            minSize: 11.0,
            weight: .regular,
            monospacedDigits: true
        )
        drawText(
            snapshot.subtitle,
            at: CGPoint(x: pad, y: 70),
            font: subtitleFont,
            color: palette.softInk,
            maxWidth: innerWidth
        )

        drawHairline(in: cg, y: 102, left: pad, right: width - pad, color: palette.hairline)

        // 3. Hero consensus readout + agreement dot & spread detail (dynamic clearance)
        let heroMaxWidth = floor(innerWidth * 0.50)
        let heroFont = fittingFont(
            for: snapshot.heroTempText,
            maxWidth: heroMaxWidth,
            maxSize: 68,
            minSize: 38,
            weight: .semibold,
            monospacedDigits: true
        )
        let heroWidth = min(ceil(measureText(snapshot.heroTempText, font: heroFont).width), heroMaxWidth)
        let rightColumnMaxWidth = max(180, innerWidth - heroWidth - 20)
        let heroY: CGFloat = 110 + (68 - heroFont.pointSize) * 0.42

        drawText(
            snapshot.heroTempText,
            at: CGPoint(x: pad, y: heroY),
            font: heroFont,
            color: palette.ink,
            maxWidth: heroMaxWidth
        )

        if let agreementLabel = snapshot.agreementLabel, let confidence = snapshot.confidence {
            let rightEdge = width - pad
            let agrFont = UIFont.systemFont(ofSize: 16, weight: .semibold)
            let agrSize = measureText(agreementLabel, font: agrFont)
            let dotRadius: CGFloat = 4.5
            let dotGap: CGFloat = 7
            let dotCenterX = rightEdge - min(agrSize.width, rightColumnMaxWidth - 18) - dotGap - dotRadius
            let agrY: CGFloat = 130
            let dotCenterY: CGFloat = agrY + agrSize.height / 2.0

            cg.setFillColor(palette.agreementColor(confidence).cgColor)
            cg.fillEllipse(in: CGRect(
                x: dotCenterX - dotRadius,
                y: dotCenterY - dotRadius,
                width: dotRadius * 2,
                height: dotRadius * 2
            ))
            drawText(
                agreementLabel,
                at: CGPoint(x: rightEdge, y: agrY),
                font: agrFont,
                color: palette.ink,
                alignment: .right,
                maxWidth: rightColumnMaxWidth - 18
            )
        }

        if let spreadDetail = snapshot.spreadDetailText {
            let spreadFont = fittingFont(
                for: spreadDetail,
                maxWidth: rightColumnMaxWidth,
                maxSize: 14,
                minSize: 11.5,
                weight: .regular,
                monospacedDigits: true
            )
            drawText(
                spreadDetail,
                at: CGPoint(x: width - pad, y: 156),
                font: spreadFont,
                color: palette.softInk,
                alignment: .right,
                maxWidth: rightColumnMaxWidth
            )
        }

        // 4. Multi-model comparison chart panel
        let chartRect = CGRect(x: pad, y: 204, width: innerWidth, height: 242)
        drawChart(in: cg, rect: chartRect, snapshot: snapshot, palette: palette)

        drawHairline(in: cg, y: 464, left: pad, right: width - pad, color: palette.hairline)

        // 5. MODELS COMPARED header + discreet chart key
        drawText(
            "MODELS COMPARED",
            at: CGPoint(x: pad, y: 477),
            font: .systemFont(ofSize: 11.5, weight: .semibold),
            color: palette.softInk,
            tracking: 0.9
        )
        drawCompactChartLegend(in: cg, rightEdge: width - pad, y: 477, palette: palette)

        // 6. 2-column MODELS COMPARED table with generous center gutter & measured value clearance
        let centerGutter: CGFloat = 44
        let colWidth = (innerWidth - centerGutter) / 2.0
        let compactGrid = snapshot.modelRows.count > 6
        let startY: CGFloat = compactGrid ? 502 : 508
        let rowStep: CGFloat = compactGrid ? 30 : 35
        let labelFontSize: CGFloat = compactGrid ? 13.5 : 14.5
        let labelFont = UIFont.systemFont(ofSize: labelFontSize, weight: .regular)
        let valueFont = UIFont.monospacedDigitSystemFont(ofSize: labelFontSize, weight: .semibold)
        let dotSize: CGFloat = compactGrid ? 8.5 : 9.5
        let dotYOffset: CGFloat = (labelFont.lineHeight - dotSize) / 2.0
        let labelXOffset: CGFloat = compactGrid ? 16 : 18
        let maxValueWidth = snapshot.modelRows
            .map { ceil(measureText($0.valueText, font: valueFont).width) }
            .max() ?? 52
        let labelMaxWidth = max(64, colWidth - labelXOffset - maxValueWidth - 10)

        for (idx, row) in snapshot.modelRows.enumerated() {
            let col = idx % 2
            let r = idx / 2
            let x = pad + CGFloat(col) * (colWidth + centerGutter)
            let y = startY + CGFloat(r) * rowStep

            cg.setFillColor(palette.modelColor(row.model).cgColor)
            cg.fillEllipse(in: CGRect(x: x + 0.5, y: y + dotYOffset, width: dotSize, height: dotSize))

            let labelName = row.model == .meteoFrance ? "Météo-France" : row.model.name
            drawText(
                labelName,
                at: CGPoint(x: x + labelXOffset, y: y),
                font: labelFont,
                color: palette.ink,
                maxWidth: labelMaxWidth
            )
            drawText(
                row.valueText,
                at: CGPoint(x: x + colWidth, y: y),
                font: valueFont,
                color: palette.ink,
                alignment: .right
            )
        }

        // 7. Discreet Skysplit instrument footer with balanced bottom margin & auto-fit callouts
        drawHairline(in: cg, y: 632, left: pad, right: width - pad, color: palette.hairline)
        let footerFont = fittingFont(
            for: snapshot.footerText,
            maxWidth: innerWidth,
            maxSize: 12.5,
            minSize: 10.5,
            weight: .regular,
            monospacedDigits: true
        )
        drawText(
            snapshot.footerText,
            at: CGPoint(x: pad, y: 648),
            font: footerFont,
            color: palette.softInk,
            maxWidth: innerWidth
        )
    }

    private static func drawCompactChartLegend(
        in cg: CGContext,
        rightEdge: CGFloat,
        y: CGFloat,
        palette: Palette
    ) {
        let font = UIFont.systemFont(ofSize: 11, weight: .medium)
        let spreadLabel = "Spread"
        let consensusLabel = "Consensus"
        let spreadW = measureText(spreadLabel, font: font).width
        let consensusW = measureText(consensusLabel, font: font).width

        // Rightmost: [swatch] Spread
        drawText(spreadLabel, at: CGPoint(x: rightEdge, y: y), font: font, color: palette.softInk, alignment: .right)
        let swatchRect = CGRect(x: rightEdge - spreadW - 16, y: y + 3.5, width: 11, height: 6.5)
        let swatchPath = CGPath(roundedRect: swatchRect, cornerWidth: 2, cornerHeight: 2, transform: nil)
        cg.saveGState()
        cg.setFillColor(palette.ink.withAlphaComponent(palette.isDark ? 0.24 : 0.16).cgColor)
        cg.addPath(swatchPath)
        cg.fillPath()
        cg.setStrokeColor(palette.ink.withAlphaComponent(palette.isDark ? 0.36 : 0.24).cgColor)
        cg.setLineWidth(0.5)
        cg.addPath(swatchPath)
        cg.strokePath()
        cg.restoreGState()

        // Left of Spread: [line] Consensus
        let consensusRight = swatchRect.minX - 14
        drawText(consensusLabel, at: CGPoint(x: consensusRight, y: y), font: font, color: palette.softInk, alignment: .right)
        let lineRight = consensusRight - consensusW - 5
        let lineLeft = lineRight - 13
        cg.saveGState()
        cg.setStrokeColor(palette.ink.cgColor)
        cg.setLineWidth(2.4)
        cg.setLineCap(.round)
        cg.move(to: CGPoint(x: lineLeft, y: y + 6.75))
        cg.addLine(to: CGPoint(x: lineRight, y: y + 6.75))
        cg.strokePath()
        cg.restoreGState()
    }

    // MARK: - Chart Drawing (Fritsch–Carlson Monotone Cubic Hermite Splines)

    private static func drawChart(
        in cg: CGContext,
        rect: CGRect,
        snapshot: ShareCardSnapshot,
        palette: Palette
    ) {
        let count = snapshot.hourCount
        guard count >= 1 else { return }

        let tickFont = UIFont.monospacedDigitSystemFont(ofSize: 11.5, weight: .regular)
        let tickHeight = tickFont.lineHeight
        let tickLabels: [(tick: Double, text: String)] = snapshot.scale.ticks.map { tick in
            let text = snapshot.metric == .temperature
                ? UnitFormatter.fixed(tick, snapshot.scale.decimals) + "°"
                : UnitFormatter.fixed(tick, snapshot.scale.decimals)
            return (tick, text)
        }
        let maxTickWidth = tickLabels
            .map { measureText($0.text, font: tickFont).width }
            .max() ?? 28
        let yAxisWidth: CGFloat = max(42, ceil(maxTickWidth) + 14)
        let bottomAxisHeight: CGFloat = 24
        let topPad: CGFloat = 10
        let plot = CGRect(
            x: rect.minX + yAxisWidth,
            y: rect.minY + topPad,
            width: rect.width - yAxisWidth,
            height: rect.height - topPad - bottomAxisHeight
        )
        guard plot.width > 16, plot.height > 16 else { return }

        let lower = snapshot.scale.lower
        let upper = snapshot.scale.upper
        let span = max(upper - lower, 0.1)
        let lastIdx = max(count - 1, 1)

        func xFor(_ i: Int) -> CGFloat {
            guard count > 1 else { return plot.midX }
            return plot.minX + plot.width * CGFloat(i) / CGFloat(lastIdx)
        }
        func yFor(_ value: Double) -> CGFloat {
            let safe = value.isFinite ? value : lower
            let norm = min(max((safe - lower) / span, 0), 1)
            return min(max(plot.maxY - plot.height * CGFloat(norm), plot.minY), plot.maxY)
        }

        // 1. Horizontal gridlines & Y-axis ticks, plus dashed freezing reference line at 32°F or 0°C
        let freezingValue = snapshot.freezingReferenceValue
        let drawsFreezingLine = snapshot.showsFreezingReferenceLine
        let freezingMatchesTick = drawsFreezingLine
            && snapshot.scale.ticks.contains(where: { abs($0 - freezingValue) < 1e-6 })

        for item in tickLabels {
            let y = yFor(item.tick)
            let isFreezingTick = drawsFreezingLine && abs(item.tick - freezingValue) < 1e-6
            if !isFreezingTick {
                cg.saveGState()
                cg.setStrokeColor(palette.hairline.cgColor)
                cg.setLineWidth(1.0)
                cg.move(to: CGPoint(x: plot.minX, y: y))
                cg.addLine(to: CGPoint(x: plot.maxX, y: y))
                cg.strokePath()
                cg.restoreGState()
            }

            drawText(
                item.text,
                at: CGPoint(x: plot.minX - 10, y: y - tickHeight / 2.0),
                font: isFreezingTick
                    ? UIFont.monospacedDigitSystemFont(ofSize: 11.5, weight: .semibold)
                    : tickFont,
                color: isFreezingTick ? palette.freezingLabel : palette.softInk,
                alignment: .right
            )
        }

        // Subtle dashed freezing reference hairline when temperature spans across freezing (32°F or 0°C)
        if drawsFreezingLine {
            let freezingY = yFor(freezingValue)
            cg.saveGState()
            cg.setStrokeColor(palette.freezingLine.cgColor)
            cg.setLineWidth(palette.increasedContrast ? 1.35 : 1.05)
            cg.setLineDash(phase: 0, lengths: [4, 3.5])
            cg.move(to: CGPoint(x: plot.minX, y: freezingY))
            cg.addLine(to: CGPoint(x: plot.maxX, y: freezingY))
            cg.strokePath()
            cg.restoreGState()

            // When freezing doesn't land on a round Y-axis tick (typical for 32°F), add a discreet
            // right-aligned "32°" (or "0°") tag cleanly separated from the left Y-axis bounds.
            if !freezingMatchesTick {
                let refLabel = snapshot.temperatureUnit == .fahrenheit ? "32°" : "0°"
                let refFont = UIFont.monospacedDigitSystemFont(
                    ofSize: 10.5,
                    weight: palette.increasedContrast ? .bold : .semibold
                )
                let refSize = measureText(refLabel, font: refFont)
                let labelHeight = ceil(refFont.lineHeight)
                let aboveY = freezingY - labelHeight - 2.5
                let labelY = aboveY >= plot.minY + 1
                    ? aboveY
                    : min(plot.maxY - labelHeight - 1, freezingY + 2.5)
                let rightX = plot.maxX - 3
                let pillRect = CGRect(
                    x: rightX - ceil(refSize.width) - 4,
                    y: labelY - 1,
                    width: ceil(refSize.width) + 6,
                    height: labelHeight + 2
                )
                cg.saveGState()
                let pillPath = CGPath(roundedRect: pillRect, cornerWidth: 3, cornerHeight: 3, transform: nil)
                cg.setFillColor(palette.paper.withAlphaComponent(0.86).cgColor)
                cg.addPath(pillPath)
                cg.fillPath()
                cg.restoreGState()

                drawText(
                    refLabel,
                    at: CGPoint(x: rightX, y: labelY),
                    font: refFont,
                    color: palette.freezingLabel,
                    alignment: .right
                )
            }
        }

        // 2. Precipitation capsules when plotting Rain
        if snapshot.metric == .rain {
            cg.saveGState()
            cg.setFillColor(palette.rainFill.cgColor)
            let stepPx = plot.width / CGFloat(max(count, 1))
            let barHalfW = min(max(stepPx * 0.28, 1.5), 5.5)
            let rainBarThreshold = snapshot.precipitationUnit == .inches ? 0.002 : 0.05
            for i in 0..<count {
                guard i < snapshot.envelopeMedian.count,
                      let val = snapshot.envelopeMedian[i], val.isFinite, val >= rainBarThreshold else { continue }
                let topY = yFor(val)
                let barHeight = min(max(plot.maxY - topY, 2), plot.height)
                let cx = xFor(i)
                let barLeft = max(plot.minX, cx - barHalfW)
                let barWidth = min(barHalfW * 2, plot.maxX - barLeft)
                guard barWidth > 0 else { continue }
                let barRect = CGRect(
                    x: barLeft,
                    y: plot.maxY - barHeight,
                    width: barWidth,
                    height: barHeight
                )
                let corner = min(barHalfW, barHeight / 2)
                let path = CGPath(roundedRect: barRect, cornerWidth: corner, cornerHeight: corner, transform: nil)
                cg.addPath(path)
                cg.fillPath()
            }
            cg.restoreGState()
        }

        // 3. Smooth Fritsch–Carlson multi-model Spread band (segmented cleanly across gaps; requires >= 2 models)
        var upperRun: [CGPoint] = []
        var lowerRun: [CGPoint] = []
        func flushBandRun() {
            defer {
                upperRun = []
                lowerRun = []
            }
            guard upperRun.count >= 2 else { return }
            let upperSegments = monotoneHermiteBeziers(for: upperRun, clampY: plot.minY...plot.maxY)
            let lowerSegments = monotoneHermiteBeziers(for: lowerRun, clampY: plot.minY...plot.maxY)

            cg.saveGState()
            cg.beginPath()
            cg.move(to: upperRun[0])
            for seg in upperSegments {
                cg.addCurve(to: seg.end, control1: seg.c1, control2: seg.c2)
            }
            cg.addLine(to: lowerRun[lowerRun.count - 1])
            for seg in lowerSegments.reversed() {
                cg.addCurve(to: seg.start, control1: seg.c2, control2: seg.c1)
            }
            cg.closePath()
            cg.setFillColor(palette.bandFill.cgColor)
            cg.fillPath()
            cg.restoreGState()
        }

        for i in 0..<count {
            let modelCount = i < snapshot.envelopeCount.count ? snapshot.envelopeCount[i] : 0
            if modelCount >= 2,
               i < snapshot.envelopeMax.count, i < snapshot.envelopeMin.count,
               let hi = snapshot.envelopeMax[i], let lo = snapshot.envelopeMin[i],
               hi.isFinite, lo.isFinite {
                upperRun.append(CGPoint(x: xFor(i), y: yFor(hi)))
                lowerRun.append(CGPoint(x: xFor(i), y: yFor(lo)))
            } else {
                flushBandRun()
            }
        }
        flushBandRun()

        // 4. Individual model curves (Fritsch–Carlson monotone cubic Hermite splines)
        cg.saveGState()
        cg.setLineCap(.round)
        cg.setLineJoin(.round)
        for series in snapshot.modelSeries {
            let modelColor = palette.modelColor(series.model).withAlphaComponent(0.84).cgColor
            cg.setStrokeColor(modelColor)
            cg.setFillColor(modelColor)
            strokeMonotoneSeries(
                in: cg,
                values: series.values,
                lineWidth: 2.0,
                clampY: plot.minY...plot.maxY,
                xFor: xFor,
                yFor: yFor
            )
        }
        cg.restoreGState()

        // 5. Dashed consensus wind gusts ceiling when plotting Wind
        if snapshot.metric == .wind && snapshot.gustsMedian.contains(where: { $0?.isFinite == true }) {
            cg.saveGState()
            cg.setStrokeColor(palette.gustStroke.cgColor)
            cg.setFillColor(palette.gustStroke.cgColor)
            cg.setLineCap(.round)
            cg.setLineJoin(.round)
            cg.setLineDash(phase: 0, lengths: [5, 4])
            strokeMonotoneSeries(
                in: cg,
                values: snapshot.gustsMedian,
                lineWidth: 1.75,
                clampY: plot.minY...plot.maxY,
                xFor: xFor,
                yFor: yFor
            )
            cg.restoreGState()
        }

        // 6. Solid primary-ink Consensus curve (subtle paper halo for separation + crisp bold spline)
        cg.saveGState()
        cg.setLineCap(.round)
        cg.setLineJoin(.round)
        cg.setStrokeColor(palette.paper.withAlphaComponent(0.82).cgColor)
        cg.setFillColor(palette.paper.withAlphaComponent(0.82).cgColor)
        strokeMonotoneSeries(
            in: cg,
            values: snapshot.envelopeMedian,
            lineWidth: 5.4,
            clampY: plot.minY...plot.maxY,
            xFor: xFor,
            yFor: yFor
        )
        cg.setStrokeColor(palette.ink.cgColor)
        cg.setFillColor(palette.ink.cgColor)
        strokeMonotoneSeries(
            in: cg,
            values: snapshot.envelopeMedian,
            lineWidth: 3.1,
            clampY: plot.minY...plot.maxY,
            xFor: xFor,
            yFor: yFor
        )
        cg.restoreGState()

        // 7. X-axis time ticks
        let axisY = plot.maxY + 8
        let axisFont = UIFont.monospacedDigitSystemFont(ofSize: 11.5, weight: .regular)
        let firstAxisFont = UIFont.monospacedDigitSystemFont(ofSize: 11.5, weight: .semibold)
        for (idx, tick) in snapshot.axisTicks.enumerated() {
            let x = plot.minX + plot.width * CGFloat(tick.fraction)
            let alignment: NSTextAlignment
            if tick.fraction <= 0.02 {
                alignment = .left
            } else if tick.fraction >= 0.98 {
                alignment = .right
            } else {
                alignment = .center
            }
            drawText(
                tick.label,
                at: CGPoint(x: x, y: axisY),
                font: idx == 0 ? firstAxisFont : axisFont,
                color: palette.softInk,
                alignment: alignment
            )
        }
    }

    // MARK: - Fritsch–Carlson Monotone Cubic Hermite Spline Solver

    private struct CubicBezierSegment {
        let start: CGPoint
        let c1: CGPoint
        let c2: CGPoint
        let end: CGPoint
    }

    /// Computes exact Fritsch–Carlson monotone cubic Hermite spline segments converted to cubic Bézier control points.
    /// Guarantees C¹ continuity and strict local monotonicity (no spurious overshoots between hourly forecast samples).
    private static func monotoneHermiteBeziers(
        for points: [CGPoint],
        clampY: ClosedRange<CGFloat>
    ) -> [CubicBezierSegment] {
        let n = points.count
        guard n >= 2 else { return [] }

        if n == 2 {
            let p0 = points[0]
            let p1 = points[1]
            let dx = (p1.x - p0.x) / 3.0
            let dy = (p1.y - p0.y) / 3.0
            return [
                CubicBezierSegment(
                    start: p0,
                    c1: CGPoint(x: p0.x + dx, y: p0.y + dy),
                    c2: CGPoint(x: p1.x - dx, y: p1.y - dy),
                    end: p1
                ),
            ]
        }

        var h = [CGFloat](repeating: 0, count: n - 1)
        var delta = [CGFloat](repeating: 0, count: n - 1)
        for k in 0..<(n - 1) {
            let dx = max(points[k + 1].x - points[k].x, 1e-6)
            h[k] = dx
            delta[k] = (points[k + 1].y - points[k].y) / dx
        }

        // Initial slopes using Fritsch–Butland weighted harmonic mean for smooth non-overshooting tangents
        var m = [CGFloat](repeating: 0, count: n)
        m[0] = delta[0]
        m[n - 1] = delta[n - 2]
        for k in 1..<(n - 1) {
            let dPrev = delta[k - 1]
            let dNext = delta[k]
            if dPrev * dNext <= 0 || abs(dPrev) < 1e-9 || abs(dNext) < 1e-9 {
                m[k] = 0
            } else {
                let w1 = 2 * h[k] + h[k - 1]
                let w2 = h[k] + 2 * h[k - 1]
                m[k] = (w1 + w2) / (w1 / dPrev + w2 / dNext)
            }
        }

        // Fritsch–Carlson monotonicity enforcement (alpha² + beta² <= 9)
        for k in 0..<(n - 1) {
            let dk = delta[k]
            if abs(dk) < 1e-9 {
                m[k] = 0
                m[k + 1] = 0
                continue
            }
            var alpha = m[k] / dk
            var beta = m[k + 1] / dk
            if alpha < 0 {
                m[k] = 0
                alpha = 0
            }
            if beta < 0 {
                m[k + 1] = 0
                beta = 0
            }
            let r2 = alpha * alpha + beta * beta
            if r2 > 9.0 {
                let tau = 3.0 / sqrt(r2)
                m[k] = tau * alpha * dk
                m[k + 1] = tau * beta * dk
            }
        }

        var segments: [CubicBezierSegment] = []
        segments.reserveCapacity(n - 1)
        for k in 0..<(n - 1) {
            let p0 = points[k]
            let p1 = points[k + 1]
            let step = h[k] / 3.0
            let c1y = min(max(p0.y + m[k] * step, clampY.lowerBound), clampY.upperBound)
            let c2y = min(max(p1.y - m[k + 1] * step, clampY.lowerBound), clampY.upperBound)
            segments.append(
                CubicBezierSegment(
                    start: p0,
                    c1: CGPoint(x: p0.x + step, y: c1y),
                    c2: CGPoint(x: p1.x - step, y: c2y),
                    end: p1
                )
            )
        }
        return segments
    }

    private static func strokeMonotoneSeries(
        in cg: CGContext,
        values: [Double?],
        lineWidth: CGFloat,
        clampY: ClosedRange<CGFloat>,
        xFor: (Int) -> CGFloat,
        yFor: (Double) -> CGFloat
    ) {
        cg.setLineWidth(lineWidth)
        var runPoints: [CGPoint] = []
        func flush() {
            defer { runPoints = [] }
            guard !runPoints.isEmpty else { return }
            if runPoints.count == 1 {
                let pt = runPoints[0]
                let r = max(lineWidth * 0.75, 2.0)
                cg.fillEllipse(in: CGRect(x: pt.x - r, y: pt.y - r, width: r * 2, height: r * 2))
            } else {
                let segments = monotoneHermiteBeziers(for: runPoints, clampY: clampY)
                cg.beginPath()
                cg.move(to: runPoints[0])
                for seg in segments {
                    cg.addCurve(to: seg.end, control1: seg.c1, control2: seg.c2)
                }
                cg.strokePath()
            }
        }
        for (i, val) in values.enumerated() {
            guard let val, val.isFinite else {
                flush()
                continue
            }
            runPoints.append(CGPoint(x: xFor(i), y: yFor(val)))
        }
        flush()
    }

    // MARK: - Primitives

    private static func drawHairline(in cg: CGContext, y: CGFloat, left: CGFloat, right: CGFloat, color: UIColor) {
        cg.saveGState()
        cg.setStrokeColor(color.cgColor)
        cg.setLineWidth(1.0)
        cg.move(to: CGPoint(x: left, y: y))
        cg.addLine(to: CGPoint(x: right, y: y))
        cg.strokePath()
        cg.restoreGState()
    }

    private static func measureText(_ text: String, font: UIFont, tracking: CGFloat = 0) -> CGSize {
        var attrs: [NSAttributedString.Key: Any] = [.font: font]
        if tracking != 0 {
            attrs[.kern] = tracking
        }
        return (text as NSString).size(withAttributes: attrs)
    }

    private static func fittingFont(
        for text: String,
        maxWidth: CGFloat,
        maxSize: CGFloat,
        minSize: CGFloat,
        weight: UIFont.Weight,
        monospacedDigits: Bool = false
    ) -> UIFont {
        var size = maxSize
        while size > minSize {
            let candidate = monospacedDigits
                ? UIFont.monospacedDigitSystemFont(ofSize: size, weight: weight)
                : UIFont.systemFont(ofSize: size, weight: weight)
            if ceil(measureText(text, font: candidate).width) <= maxWidth {
                return candidate
            }
            size -= 0.5
        }
        return monospacedDigits
            ? UIFont.monospacedDigitSystemFont(ofSize: minSize, weight: weight)
            : UIFont.systemFont(ofSize: minSize, weight: weight)
    }

    private static func drawText(
        _ text: String,
        at point: CGPoint,
        font: UIFont,
        color: UIColor,
        alignment: NSTextAlignment = .left,
        tracking: CGFloat = 0,
        maxWidth: CGFloat? = nil
    ) {
        let paragraph = NSMutableParagraphStyle()
        paragraph.alignment = alignment
        paragraph.lineBreakMode = .byTruncatingTail

        var attrs: [NSAttributedString.Key: Any] = [
            .font: font,
            .foregroundColor: color,
            .paragraphStyle: paragraph,
        ]
        if tracking != 0 {
            attrs[.kern] = tracking
        }

        let attributed = NSAttributedString(string: text, attributes: attrs)
        let size = attributed.size()
        let drawWidth = maxWidth.map { min(ceil(size.width) + 2, $0) } ?? (ceil(size.width) + 2)
        let drawHeight = ceil(size.height) + 2

        let originX: CGFloat
        switch alignment {
        case .right:
            originX = point.x - drawWidth
        case .center:
            originX = point.x - drawWidth / 2.0
        default:
            originX = point.x
        }
        attributed.draw(
            with: CGRect(x: originX, y: point.y, width: drawWidth, height: drawHeight),
            options: [.usesLineFragmentOrigin, .truncatesLastVisibleLine],
            context: nil
        )
    }
}
