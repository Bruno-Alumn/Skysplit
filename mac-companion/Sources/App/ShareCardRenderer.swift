// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import CoreGraphics
import Foundation
import UniformTypeIdentifiers

/// Renders a crisp minimalist 1080×1350 editorial PNG forecast card matching Skysplit for Android,
/// and provides instant copy-to-clipboard (`⌘C`), macOS Share sheet, and PNG file export.
@MainActor
enum ShareCardRenderer {
    private static let pixelWidth = 1080
    private static let pixelHeight = 1350
    private static let retinaScale: CGFloat = 2.0

    /// Renders `snapshot` into PNG data in crisp ink-on-white (light) or true OLED `#000000` (dark).
    static func renderPNGData(_ snapshot: ShareCardSnapshot, isDark: Bool) -> Data? {
        guard let rep = renderBitmapRep(snapshot, isDark: isDark) else { return nil }
        return rep.representation(using: .png, properties: [:])
    }

    /// Copies the rendered PNG card straight to `NSPasteboard.general` (PNG + TIFF for universal paste).
    @discardableResult
    static func copyToPasteboard(_ snapshot: ShareCardSnapshot, isDark: Bool) -> Bool {
        guard let rep = renderBitmapRep(snapshot, isDark: isDark),
              let pngData = rep.representation(using: .png, properties: [:]) else {
            return false
        }
        let pasteboard = NSPasteboard.general
        pasteboard.clearContents()
        let item = NSPasteboardItem()
        item.setData(pngData, forType: .png)
        if let tiffData = rep.tiffRepresentation {
            item.setData(tiffData, forType: .tiff)
        }
        return pasteboard.writeObjects([item])
    }

    /// Writes a temporary PNG file suitable for `NSSharingServicePicker`, pruning old temp exports (>24h).
    static func writeTemporaryPNG(_ snapshot: ShareCardSnapshot, isDark: Bool) -> URL? {
        guard let pngData = renderPNGData(snapshot, isDark: isDark) else { return nil }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("SkysplitShares", isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            pruneTemporaryShares(in: dir)
            let url = dir.appendingPathComponent(snapshot.suggestedFileName)
            try pngData.write(to: url, options: .atomic)
            return url
        } catch {
            return nil
        }
    }

    private static func pruneTemporaryShares(in dir: URL, now: Date = Date()) {
        let keys: [URLResourceKey] = [.contentModificationDateKey, .isRegularFileKey]
        let files = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: keys)) ?? []
        let maxAge: TimeInterval = 24 * 3600
        for file in files {
            guard let vals = try? file.resourceValues(forKeys: Set(keys)), vals.isRegularFile == true else { continue }
            let modified = vals.contentModificationDate ?? .distantPast
            if now.timeIntervalSince(modified) > maxAge {
                try? FileManager.default.removeItem(at: file)
            }
        }
    }

    /// Opens a native `NSSavePanel` to save the rendered PNG forecast card to disk.
    static func saveWithPanel(_ snapshot: ShareCardSnapshot, isDark: Bool, completion: @escaping (Bool) -> Void) {
        guard let pngData = renderPNGData(snapshot, isDark: isDark) else {
            completion(false)
            return
        }
        let panel = NSSavePanel()
        panel.title = "Save Skysplit Forecast Card"
        panel.nameFieldStringValue = snapshot.suggestedFileName
        panel.allowedContentTypes = [.png]
        panel.canCreateDirectories = true
        AppActivation.activate()
        panel.begin { response in
            guard response == .OK, let url = panel.url else {
                completion(false)
                return
            }
            do {
                try pngData.write(to: url, options: .atomic)
                completion(true)
            } catch {
                completion(false)
            }
        }
    }

    /// Whether the current system appearance is dark.
    static var isSystemDark: Bool {
        NSApp.effectiveAppearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua
    }

    // MARK: - CoreGraphics Drawing

    private static func renderBitmapRep(_ snapshot: ShareCardSnapshot, isDark: Bool) -> NSBitmapImageRep? {
        guard let rep = NSBitmapImageRep(
            bitmapDataPlanes: nil,
            pixelsWide: pixelWidth,
            pixelsHigh: pixelHeight,
            bitsPerSample: 8,
            samplesPerPixel: 4,
            hasAlpha: true,
            isPlanar: false,
            colorSpaceName: .deviceRGB,
            bytesPerRow: 0,
            bitsPerPixel: 0
        ) else {
            return nil
        }
        guard let baseContext = NSGraphicsContext(bitmapImageRep: rep) else { return nil }
        let cg = baseContext.cgContext
        cg.saveGState()
        cg.translateBy(x: 0, y: CGFloat(pixelHeight))
        cg.scaleBy(x: 1.0, y: -1.0)

        let flippedContext = NSGraphicsContext(cgContext: cg, flipped: true)
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = flippedContext
        drawPoster(in: cg, snapshot: snapshot, isDark: isDark)
        NSGraphicsContext.restoreGraphicsState()
        cg.restoreGState()

        // Mark as 2x Retina logical size (540×675 pt) so pasted images display sharply in Notes/Messages/Slack.
        rep.size = NSSize(
            width: CGFloat(pixelWidth) / retinaScale,
            height: CGFloat(pixelHeight) / retinaScale
        )
        return rep
    }

    private struct Palette {
        let paper: NSColor
        let ink: NSColor
        let softInk: NSColor
        let hairline: NSColor
        let bandFill: NSColor
        let rainFill: NSColor
        let gustStroke: NSColor

        init(isDark: Bool) {
            if isDark {
                paper = Self.color(0x000000)
                ink = Self.color(0xF4F5F6)
                softInk = Self.color(0x8F949C)
                hairline = Self.color(0x1F2226)
                bandFill = Self.color(0xF4F5F6, alpha: 0.12)
                rainFill = Self.color(0x52A8FF, alpha: 0.42)
                gustStroke = Self.color(0xE8A825, alpha: 0.85)
            } else {
                paper = Self.color(0xFFFFFF)
                ink = Self.color(0x0D1014)
                softInk = Self.color(0x666B73)
                hairline = Self.color(0xE7E8EA)
                bandFill = Self.color(0x0D1014, alpha: 0.08)
                rainFill = Self.color(0x1C64D1, alpha: 0.34)
                gustStroke = Self.color(0xC98500, alpha: 0.85)
            }
        }

        func agreementColor(_ confidence: Confidence, isDark: Bool) -> NSColor {
            Self.color(isDark ? confidence.darkColor : confidence.lightColor)
        }

        func modelColor(_ model: WeatherModel, isDark: Bool) -> NSColor {
            Self.color(isDark ? model.darkColor : model.lightColor)
        }

        static func color(_ hex: UInt32, alpha: CGFloat = 1.0) -> NSColor {
            NSColor(
                srgbRed: CGFloat((hex >> 16) & 0xFF) / 255.0,
                green: CGFloat((hex >> 8) & 0xFF) / 255.0,
                blue: CGFloat(hex & 0xFF) / 255.0,
                alpha: alpha
            )
        }
    }

    private static func drawPoster(in cg: CGContext, snapshot: ShareCardSnapshot, isDark: Bool) {
        let palette = Palette(isDark: isDark)
        let width = CGFloat(pixelWidth)
        let height = CGFloat(pixelHeight)
        let pad: CGFloat = 72

        // Crisp paper / true OLED black background
        cg.setFillColor(palette.paper.cgColor)
        cg.fill(CGRect(x: 0, y: 0, width: width, height: height))

        // Header: City + SKYSPLIT wordmark + metric/window subtitle
        let brandFont = NSFont.systemFont(ofSize: 26, weight: .semibold)
        let brandWidth = ceil(measureText("SKYSPLIT", font: brandFont, tracking: 2.0).width)
        let headerGap: CGFloat = 44
        let maxCityWidth = max(240, width - pad * 2 - brandWidth - headerGap)
        let baseCityFont = NSFont.systemFont(ofSize: 52, weight: .bold)
        let cityFont = fittingFont(
            for: snapshot.cityName,
            maxWidth: maxCityWidth,
            sizes: [52, 46, 42, 38, 34],
            weight: .bold
        )
        let cityY = 66 + (baseCityFont.ascender - cityFont.ascender)
        drawText(
            snapshot.cityName,
            at: CGPoint(x: pad, y: cityY),
            font: cityFont,
            color: palette.ink,
            maxWidth: maxCityWidth
        )
        drawText(
            "SKYSPLIT",
            at: CGPoint(x: width - pad, y: 78),
            font: brandFont,
            color: palette.softInk,
            alignment: .right,
            tracking: 2.0
        )
        drawText(
            snapshot.subtitle,
            at: CGPoint(x: pad, y: 134),
            font: .monospacedDigitSystemFont(ofSize: 26, weight: .regular),
            color: palette.softInk,
            maxWidth: width - pad * 2
        )

        drawHairline(in: cg, y: 196, left: pad, right: width - pad, color: palette.hairline)

        // Hero consensus metric readout + agreement / spread readout
        let maxHeroWidth = floor((width - pad * 2) * 0.50)
        let heroFont = fittingFont(
            for: snapshot.heroTempText,
            maxWidth: maxHeroWidth,
            sizes: [132, 114, 98, 84, 72],
            weight: .semibold,
            monospacedDigits: true
        )
        let heroWidth = min(ceil(measureText(snapshot.heroTempText, font: heroFont).width), maxHeroWidth)
        let rightColumnMaxWidth = max(260, (width - pad) - (pad + heroWidth + 32))
        let heroY: CGFloat = 214 + (132 - heroFont.pointSize) * 0.42
        drawText(
            snapshot.heroTempText,
            at: CGPoint(x: pad, y: heroY),
            font: heroFont,
            color: palette.ink,
            maxWidth: maxHeroWidth
        )

        if let agreementLabel = snapshot.agreementLabel, let confidence = snapshot.confidence {
            let rightEdge = width - pad
            let agrFont = NSFont.systemFont(ofSize: 31, weight: .semibold)
            let dotRadius: CGFloat = 8.5
            let dotGap: CGFloat = 13
            let agrMaxWidth = max(140, rightColumnMaxWidth - dotRadius * 2 - dotGap)
            let agrWidth = min(ceil(measureText(agreementLabel, font: agrFont).width), agrMaxWidth)
            let dotCenterX = rightEdge - agrWidth - dotGap - dotRadius
            let agrY: CGFloat = 252
            let dotCenterY = round((agrY + agrFont.ascender - agrFont.xHeight * 0.55) * 2.0) / 2.0

            cg.setFillColor(palette.agreementColor(confidence, isDark: isDark).cgColor)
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
                maxWidth: agrMaxWidth
            )
        }

        if let spreadDetail = snapshot.spreadDetailText {
            let spreadMaxWidth = min(520, rightColumnMaxWidth)
            let spreadFont = fittingFont(
                for: spreadDetail,
                maxWidth: spreadMaxWidth,
                sizes: [27, 25, 23],
                weight: .regular,
                monospacedDigits: true
            )
            drawText(
                spreadDetail,
                at: CGPoint(x: width - pad, y: 304),
                font: spreadFont,
                color: palette.softInk,
                alignment: .right,
                maxWidth: spreadMaxWidth
            )
        }

        // Multi-model chart panel
        let chartRect = CGRect(x: pad, y: 404, width: width - pad * 2, height: 454)
        drawChart(in: cg, rect: chartRect, snapshot: snapshot, palette: palette, isDark: isDark)

        drawHairline(in: cg, y: 900, left: pad, right: width - pad, color: palette.hairline)

        // Models compared 2-column snapshot grid + discreet chart key
        let headerFont = NSFont.systemFont(ofSize: 22, weight: .semibold)
        let headerY: CGFloat = 926
        drawText(
            "MODELS COMPARED",
            at: CGPoint(x: pad, y: headerY),
            font: headerFont,
            color: palette.softInk,
            tracking: 1.2
        )
        drawCompactChartLegend(
            in: cg,
            rightEdge: width - pad,
            headerY: headerY,
            headerFont: headerFont,
            palette: palette,
            isDark: isDark
        )

        let centerGutter: CGFloat = 76
        let colWidth = (width - pad * 2 - centerGutter) / 2.0
        let compactGrid = snapshot.modelRows.count > 6
        let startY: CGFloat = compactGrid ? 972 : 982
        let rowStep: CGFloat = compactGrid ? 56 : 68
        let labelFontSize: CGFloat = compactGrid ? 25 : 28
        let labelFont = NSFont.systemFont(ofSize: labelFontSize, weight: .regular)
        let valueFont = NSFont.monospacedDigitSystemFont(ofSize: labelFontSize, weight: .semibold)
        let dotSize: CGFloat = compactGrid ? 16 : 18
        let dotYOffset = round((labelFont.ascender - labelFont.xHeight * 0.55 - dotSize / 2.0) * 2.0) / 2.0
        let labelXOffset: CGFloat = compactGrid ? 30 : 34
        for (idx, row) in snapshot.modelRows.enumerated() {
            let col = idx % 2
            let r = idx / 2
            let x = pad + CGFloat(col) * (colWidth + centerGutter)
            let y: CGFloat = startY + CGFloat(r) * rowStep

            cg.setFillColor(palette.modelColor(row.model, isDark: isDark).cgColor)
            cg.fillEllipse(in: CGRect(x: x + 1, y: y + dotYOffset, width: dotSize, height: dotSize))

            let valueWidth = ceil(measureText(row.valueText, font: valueFont).width)
            let labelMaxWidth = max(80, colWidth - labelXOffset - valueWidth - 20)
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

        // Footer
        drawHairline(in: cg, y: 1212, left: pad, right: width - pad, color: palette.hairline)
        let footerMaxWidth = width - pad * 2
        let baseFooterFont = NSFont.monospacedDigitSystemFont(ofSize: 25, weight: .regular)
        let footerFont = fittingFont(
            for: snapshot.footerText,
            maxWidth: footerMaxWidth,
            sizes: [25, 23, 21],
            weight: .regular,
            monospacedDigits: true
        )
        let footerY = 1244 + (baseFooterFont.ascender - footerFont.ascender)
        drawText(
            snapshot.footerText,
            at: CGPoint(x: pad, y: footerY),
            font: footerFont,
            color: palette.softInk,
            maxWidth: footerMaxWidth
        )
    }

    /// Crisp inline `— Consensus  ■ Spread` legend right-aligned on the `MODELS COMPARED` header row,
    /// optically baseline-aligned with the section header (1:1 parity with iOS Share Card).
    private static func drawCompactChartLegend(
        in cg: CGContext,
        rightEdge: CGFloat,
        headerY: CGFloat,
        headerFont: NSFont,
        palette: Palette,
        isDark: Bool
    ) {
        let font = NSFont.systemFont(ofSize: 21, weight: .medium)
        let spreadLabel = "Spread"
        let consensusLabel = "Consensus"
        let spreadW = measureText(spreadLabel, font: font).width
        let consensusW = measureText(consensusLabel, font: font).width

        // Align legend text baseline optically with the `MODELS COMPARED` header baseline.
        let legendY = headerY + (headerFont.ascender - font.ascender)
        let midY = round((legendY + font.ascender - font.xHeight * 0.55) * 2.0) / 2.0

        // Rightmost: [swatch] Spread
        drawText(spreadLabel, at: CGPoint(x: rightEdge, y: legendY), font: font, color: palette.softInk, alignment: .right)
        let swatchWidth: CGFloat = 22
        let swatchHeight: CGFloat = 13
        let swatchGap: CGFloat = 10
        let swatchRect = CGRect(
            x: rightEdge - spreadW - swatchGap - swatchWidth,
            y: midY - swatchHeight / 2.0,
            width: swatchWidth,
            height: swatchHeight
        )
        let swatchPath = CGPath(roundedRect: swatchRect, cornerWidth: 4, cornerHeight: 4, transform: nil)
        cg.saveGState()
        cg.setFillColor(palette.ink.withAlphaComponent(isDark ? 0.24 : 0.16).cgColor)
        cg.addPath(swatchPath)
        cg.fillPath()
        cg.restoreGState()

        // Left of Spread: [line] Consensus
        let groupGap: CGFloat = 28
        let consensusRight = swatchRect.minX - groupGap
        drawText(consensusLabel, at: CGPoint(x: consensusRight, y: legendY), font: font, color: palette.softInk, alignment: .right)
        let lineGap: CGFloat = 10
        let lineLength: CGFloat = 26
        let lineRight = consensusRight - consensusW - lineGap
        let lineLeft = lineRight - lineLength
        cg.saveGState()
        cg.setStrokeColor(palette.ink.cgColor)
        cg.setLineWidth(4.8)
        cg.setLineCap(.round)
        cg.move(to: CGPoint(x: lineLeft, y: midY))
        cg.addLine(to: CGPoint(x: lineRight, y: midY))
        cg.strokePath()
        cg.restoreGState()
    }

    private static func drawChart(
        in cg: CGContext,
        rect: CGRect,
        snapshot: ShareCardSnapshot,
        palette: Palette,
        isDark: Bool
    ) {
        let count = snapshot.hourCount
        guard count >= 1 else { return }

        let tickFont = NSFont.monospacedDigitSystemFont(ofSize: 22, weight: .regular)
        let maxTickWidth = snapshot.scale.ticks
            .map { measureText(UnitFormatter.fixed($0, snapshot.scale.decimals), font: tickFont).width }
            .max() ?? 48
        let yAxisWidth: CGFloat = max(76, ceil(maxTickWidth) + 22)
        let bottomAxisHeight: CGFloat = 46
        let topPad: CGFloat = 18
        let plot = CGRect(
            x: rect.minX + yAxisWidth,
            y: rect.minY + topPad,
            width: rect.width - yAxisWidth,
            height: rect.height - topPad - bottomAxisHeight
        )
        guard plot.width > 20, plot.height > 20 else { return }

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

        // Gridlines first (before NSAttributedString.draw changes graphics state), then Y-axis labels
        let freezingValue = snapshot.freezingReferenceValue
        let drawsFreezingLine = snapshot.showsFreezingReferenceLine
        cg.setStrokeColor(palette.hairline.cgColor)
        cg.setLineWidth(2)
        for tick in snapshot.scale.ticks {
            if drawsFreezingLine && abs(tick - freezingValue) < 1e-6 { continue }
            let y = yFor(tick)
            cg.move(to: CGPoint(x: plot.minX, y: y))
            cg.addLine(to: CGPoint(x: plot.maxX, y: y))
        }
        cg.strokePath()

        // Subtle dashed freezing reference hairline when temperature spans across freezing (0°C or 32°F)
        if drawsFreezingLine {
            let freezingY = yFor(freezingValue)
            cg.saveGState()
            let freezingColor = isDark
                ? Palette.color(0x52A8FF, alpha: 0.48)
                : Palette.color(0x1C64D1, alpha: 0.38)
            cg.setStrokeColor(freezingColor.cgColor)
            cg.setLineWidth(2)
            cg.setLineDash(phase: 0, lengths: [8, 7])
            cg.move(to: CGPoint(x: plot.minX, y: freezingY))
            cg.addLine(to: CGPoint(x: plot.maxX, y: freezingY))
            cg.strokePath()
            cg.restoreGState()

            // For Fahrenheit, 32° rarely lands on a round axis tick, so add a discreet right-aligned "32°" tag
            if snapshot.temperatureUnit == .fahrenheit,
               !snapshot.scale.ticks.contains(where: { abs($0 - freezingValue) < 1e-6 }) {
                let refFont = NSFont.monospacedDigitSystemFont(ofSize: 19, weight: .medium)
                let refColor = isDark
                    ? Palette.color(0x52A8FF, alpha: 0.85)
                    : Palette.color(0x1C64D1, alpha: 0.78)
                let labelY = max(plot.minY + 2, freezingY - ceil(refFont.ascender) - 7)
                drawText(
                    "32°",
                    at: CGPoint(x: plot.maxX - 4, y: labelY),
                    font: refFont,
                    color: refColor,
                    alignment: .right
                )
            }
        }

        let tickVerticalOffset = tickFont.ascender - tickFont.capHeight * 0.5
        for tick in snapshot.scale.ticks {
            let y = yFor(tick)
            let label = UnitFormatter.fixed(tick, snapshot.scale.decimals)
            drawText(
                label,
                at: CGPoint(x: plot.minX - 16, y: y - tickVerticalOffset),
                font: tickFont,
                color: palette.softInk,
                alignment: .right
            )
        }

        // Precipitation capsules when plotting Rain
        if snapshot.metric == .rain {
            cg.setFillColor(palette.rainFill.cgColor)
            let stepPx = plot.width / CGFloat(max(count, 1))
            let barHalfW = min(max(stepPx * 0.28, 3), 10)
            let rainBarThreshold = snapshot.precipitationUnit == .inches ? 0.002 : 0.05
            for i in 0..<count {
                guard i < snapshot.envelopeMedian.count,
                      let val = snapshot.envelopeMedian[i], val.isFinite, val >= rainBarThreshold else { continue }
                let topY = yFor(val)
                let barHeight = min(max(plot.maxY - topY, 4), plot.height)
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
        }

        // Multi-model spread band polygons (smooth monotone cubic Hermite envelope,
        // segmented cleanly across gaps and suppressed when count < 2)
        var upperRun: [CGPoint] = []
        var lowerRun: [CGPoint] = []
        func flushBandRun() {
            defer {
                upperRun = []
                lowerRun = []
            }
            guard !upperRun.isEmpty else { return }
            if upperRun.count == 1 {
                let top = upperRun[0]
                let bot = lowerRun[0]
                guard abs(bot.y - top.y) > 0.5 else { return }
                let capsuleW: CGFloat = 12
                let rect = CGRect(
                    x: top.x - capsuleW / 2,
                    y: min(top.y, bot.y),
                    width: capsuleW,
                    height: max(abs(bot.y - top.y), 4)
                )
                let corner = min(capsuleW / 2, rect.height / 2)
                let path = CGPath(roundedRect: rect, cornerWidth: corner, cornerHeight: corner, transform: nil)
                cg.addPath(path)
                cg.setFillColor(palette.bandFill.cgColor)
                cg.fillPath()
                return
            }
            let upperSegments = MonotoneSpline.segments(
                for: upperRun.map { SplinePoint(x: Double($0.x), y: Double($0.y)) }
            )
            let lowerSegments = MonotoneSpline.reversed(
                MonotoneSpline.segments(
                    for: lowerRun.map { SplinePoint(x: Double($0.x), y: Double($0.y)) }
                )
            )
            cg.beginPath()
            cg.move(to: upperRun[0])
            for seg in upperSegments {
                cg.addCurve(
                    to: CGPoint(x: seg.end.x, y: seg.end.y),
                    control1: CGPoint(x: seg.control1.x, y: seg.control1.y),
                    control2: CGPoint(x: seg.control2.x, y: seg.control2.y)
                )
            }
            cg.addLine(to: lowerRun[lowerRun.count - 1])
            for seg in lowerSegments {
                cg.addCurve(
                    to: CGPoint(x: seg.end.x, y: seg.end.y),
                    control1: CGPoint(x: seg.control1.x, y: seg.control1.y),
                    control2: CGPoint(x: seg.control2.x, y: seg.control2.y)
                )
            }
            cg.closePath()
            cg.setFillColor(palette.bandFill.cgColor)
            cg.fillPath()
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

        // Per-model curves
        cg.setLineCap(.round)
        cg.setLineJoin(.round)
        cg.setLineWidth(4)
        for series in snapshot.modelSeries {
            let modelColor = palette.modelColor(series.model, isDark: isDark).cgColor
            cg.setStrokeColor(modelColor)
            cg.setFillColor(modelColor)
            strokeSeries(in: cg, values: series.values, lineWidth: 4, xFor: xFor, yFor: yFor)
        }

        // Dashed consensus wind gusts ceiling when plotting Wind
        if snapshot.metric == .wind && snapshot.gustsMedian.contains(where: { $0?.isFinite == true }) {
            cg.saveGState()
            cg.setStrokeColor(palette.gustStroke.cgColor)
            cg.setFillColor(palette.gustStroke.cgColor)
            cg.setLineWidth(3.5)
            cg.setLineDash(phase: 0, lengths: [10, 8])
            strokeSeries(in: cg, values: snapshot.gustsMedian, lineWidth: 3.5, xFor: xFor, yFor: yFor)
            cg.restoreGState()
        }

        // Bold consensus median line with subtle paper halo for clean separation over tangled model curves
        cg.saveGState()
        cg.setLineCap(.round)
        cg.setLineJoin(.round)
        let haloColor = palette.paper.withAlphaComponent(0.82).cgColor
        cg.setStrokeColor(haloColor)
        cg.setFillColor(haloColor)
        cg.setLineWidth(10.5)
        strokeSeries(in: cg, values: snapshot.envelopeMedian, lineWidth: 10.5, xFor: xFor, yFor: yFor)
        cg.setStrokeColor(palette.ink.cgColor)
        cg.setFillColor(palette.ink.cgColor)
        cg.setLineWidth(6.5)
        strokeSeries(in: cg, values: snapshot.envelopeMedian, lineWidth: 6.5, xFor: xFor, yFor: yFor)
        cg.restoreGState()

        // X-axis time ticks
        let axisY = plot.maxY + 14
        let axisFont = NSFont.monospacedDigitSystemFont(ofSize: 22, weight: .regular)
        let firstAxisFont = NSFont.monospacedDigitSystemFont(ofSize: 22, weight: .semibold)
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

    private static func strokeSeries(
        in cg: CGContext,
        values: [Double?],
        lineWidth: CGFloat,
        xFor: (Int) -> CGFloat,
        yFor: (Double) -> CGFloat
    ) {
        var runPoints: [CGPoint] = []
        func flush() {
            defer { runPoints = [] }
            guard !runPoints.isEmpty else { return }
            if runPoints.count == 1 {
                let pt = runPoints[0]
                let r = max(lineWidth * 0.75, 3.0)
                cg.fillEllipse(in: CGRect(x: pt.x - r, y: pt.y - r, width: r * 2, height: r * 2))
            } else {
                let segments = MonotoneSpline.segments(
                    for: runPoints.map { SplinePoint(x: Double($0.x), y: Double($0.y)) }
                )
                cg.beginPath()
                cg.move(to: runPoints[0])
                for seg in segments {
                    cg.addCurve(
                        to: CGPoint(x: seg.end.x, y: seg.end.y),
                        control1: CGPoint(x: seg.control1.x, y: seg.control1.y),
                        control2: CGPoint(x: seg.control2.x, y: seg.control2.y)
                    )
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

    private static func drawHairline(in cg: CGContext, y: CGFloat, left: CGFloat, right: CGFloat, color: NSColor) {
        cg.setStrokeColor(color.cgColor)
        cg.setLineWidth(2)
        cg.move(to: CGPoint(x: left, y: y))
        cg.addLine(to: CGPoint(x: right, y: y))
        cg.strokePath()
    }

    private static func measureText(_ text: String, font: NSFont, tracking: CGFloat = 0) -> CGSize {
        var attrs: [NSAttributedString.Key: Any] = [.font: font]
        if tracking != 0 {
            attrs[.kern] = tracking
        }
        return (text as NSString).size(withAttributes: attrs)
    }

    private static func fittingFont(
        for text: String,
        maxWidth: CGFloat,
        sizes: [CGFloat],
        weight: NSFont.Weight,
        monospacedDigits: Bool = false
    ) -> NSFont {
        func makeFont(_ size: CGFloat) -> NSFont {
            monospacedDigits
                ? .monospacedDigitSystemFont(ofSize: size, weight: weight)
                : .systemFont(ofSize: size, weight: weight)
        }
        for size in sizes {
            let candidate = makeFont(size)
            if ceil(measureText(text, font: candidate).width) <= maxWidth {
                return candidate
            }
        }
        return makeFont(sizes.last ?? 24)
    }

    private static func drawText(
        _ text: String,
        at point: CGPoint,
        font: NSFont,
        color: NSColor,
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
        let drawHeight = ceil(size.height) + 4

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
            options: [.usesLineFragmentOrigin, .truncatesLastVisibleLine]
        )
    }
}
