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
            switch (confidence, isDark) {
            case (.high, true): return Self.color(0x28C48B)
            case (.high, false): return Self.color(0x1A8F5C)
            case (.medium, true): return Self.color(0xE8A825)
            case (.medium, false): return Self.color(0xC98500)
            case (.low, true): return Self.color(0xF06A5E)
            case (.low, false): return Self.color(0xD6453A)
            }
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
        drawText(
            snapshot.cityName,
            at: CGPoint(x: pad, y: 66),
            font: .systemFont(ofSize: 52, weight: .bold),
            color: palette.ink,
            maxWidth: width - pad * 2 - 190
        )
        drawText(
            "SKYSPLIT",
            at: CGPoint(x: width - pad, y: 78),
            font: .systemFont(ofSize: 26, weight: .semibold),
            color: palette.softInk,
            alignment: .right,
            tracking: 2.0
        )
        drawText(
            snapshot.subtitle,
            at: CGPoint(x: pad, y: 132),
            font: .monospacedDigitSystemFont(ofSize: 26, weight: .regular),
            color: palette.softInk,
            maxWidth: width - pad * 2
        )

        drawHairline(in: cg, y: 196, left: pad, right: width - pad, color: palette.hairline)

        // Hero consensus temperature + agreement / spread readout
        drawText(
            snapshot.heroTempText,
            at: CGPoint(x: pad, y: 214),
            font: .monospacedDigitSystemFont(ofSize: 132, weight: .semibold),
            color: palette.ink
        )

        if let agreementLabel = snapshot.agreementLabel, let confidence = snapshot.confidence {
            let rightEdge = width - pad
            let agrFont = NSFont.systemFont(ofSize: 31, weight: .semibold)
            let agrSize = measureText(agreementLabel, font: agrFont)
            let dotRadius: CGFloat = 10
            let dotGap: CGFloat = 14
            let dotCenterX = rightEdge - agrSize.width - dotGap - dotRadius
            let dotCenterY: CGFloat = 272

            cg.setFillColor(palette.agreementColor(confidence, isDark: isDark).cgColor)
            cg.fillEllipse(in: CGRect(
                x: dotCenterX - dotRadius,
                y: dotCenterY - dotRadius,
                width: dotRadius * 2,
                height: dotRadius * 2
            ))
            drawText(
                agreementLabel,
                at: CGPoint(x: rightEdge, y: 252),
                font: agrFont,
                color: palette.ink,
                alignment: .right
            )
        }

        if let spreadDetail = snapshot.spreadDetailText {
            drawText(
                spreadDetail,
                at: CGPoint(x: width - pad, y: 304),
                font: .monospacedDigitSystemFont(ofSize: 27, weight: .regular),
                color: palette.softInk,
                alignment: .right,
                maxWidth: 520
            )
        }

        // Multi-model chart panel
        let chartRect = CGRect(x: pad, y: 404, width: width - pad * 2, height: 454)
        drawChart(in: cg, rect: chartRect, snapshot: snapshot, palette: palette, isDark: isDark)

        drawHairline(in: cg, y: 900, left: pad, right: width - pad, color: palette.hairline)

        // Models compared 2-column snapshot grid
        drawText(
            "MODELS COMPARED",
            at: CGPoint(x: pad, y: 926),
            font: .systemFont(ofSize: 22, weight: .semibold),
            color: palette.softInk,
            tracking: 1.2
        )

        let colWidth = (width - pad * 2) / 2.0
        let compactGrid = snapshot.modelRows.count > 6
        let startY: CGFloat = compactGrid ? 972 : 982
        let rowStep: CGFloat = compactGrid ? 56 : 68
        let labelFontSize: CGFloat = compactGrid ? 25 : 28
        for (idx, row) in snapshot.modelRows.enumerated() {
            let col = idx % 2
            let r = idx / 2
            let x = pad + CGFloat(col) * colWidth
            let y: CGFloat = startY + CGFloat(r) * rowStep

            cg.setFillColor(palette.modelColor(row.model, isDark: isDark).cgColor)
            cg.fillEllipse(in: CGRect(x: x + 2, y: y + (compactGrid ? 8 : 10), width: 18, height: 18))

            let labelName = row.model == .meteoFrance ? "Météo-France" : row.model.name
            drawText(
                labelName,
                at: CGPoint(x: x + 34, y: y),
                font: .systemFont(ofSize: labelFontSize, weight: .regular),
                color: palette.ink,
                maxWidth: colWidth - 190
            )
            drawText(
                row.valueText,
                at: CGPoint(x: x + colWidth - (col == 0 ? 36 : 0), y: y),
                font: .monospacedDigitSystemFont(ofSize: labelFontSize, weight: .semibold),
                color: palette.ink,
                alignment: .right
            )
        }

        // Footer
        drawHairline(in: cg, y: 1212, left: pad, right: width - pad, color: palette.hairline)
        drawText(
            snapshot.footerText,
            at: CGPoint(x: pad, y: 1244),
            font: .monospacedDigitSystemFont(ofSize: 25, weight: .regular),
            color: palette.softInk,
            maxWidth: width - pad * 2
        )
    }

    private static func drawChart(
        in cg: CGContext,
        rect: CGRect,
        snapshot: ShareCardSnapshot,
        palette: Palette,
        isDark: Bool
    ) {
        let count = snapshot.hourCount
        guard count >= 2 else { return }

        let yAxisWidth: CGFloat = 76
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
            plot.minX + plot.width * CGFloat(i) / CGFloat(lastIdx)
        }
        func yFor(_ value: Double) -> CGFloat {
            let norm = min(max((value - lower) / span, 0), 1)
            return plot.maxY - plot.height * CGFloat(norm)
        }

        // Gridlines first (before NSAttributedString.draw changes graphics state), then Y-axis labels
        let tickFont = NSFont.monospacedDigitSystemFont(ofSize: 22, weight: .regular)
        cg.setStrokeColor(palette.hairline.cgColor)
        cg.setLineWidth(2)
        for tick in snapshot.scale.ticks {
            let y = yFor(tick)
            cg.move(to: CGPoint(x: plot.minX, y: y))
            cg.addLine(to: CGPoint(x: plot.maxX, y: y))
        }
        cg.strokePath()
        for tick in snapshot.scale.ticks {
            let y = yFor(tick)
            let label = UnitFormatter.fixed(tick, snapshot.scale.decimals)
            drawText(
                label,
                at: CGPoint(x: plot.minX - 16, y: y - 13),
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
                guard let val = snapshot.envelopeMedian[i], val.isFinite, val >= rainBarThreshold else { continue }
                let topY = yFor(val)
                let barHeight = max(plot.maxY - topY, 4)
                let cx = xFor(i)
                let barRect = CGRect(
                    x: max(plot.minX, cx - barHalfW),
                    y: plot.maxY - barHeight,
                    width: min(barHalfW * 2, plot.maxX - max(plot.minX, cx - barHalfW)),
                    height: barHeight
                )
                let path = CGPath(roundedRect: barRect, cornerWidth: barHalfW, cornerHeight: barHalfW, transform: nil)
                cg.addPath(path)
                cg.fillPath()
            }
        }

        // Multi-model spread band polygon
        var upperPoints: [CGPoint] = []
        var lowerPoints: [CGPoint] = []
        for i in 0..<count {
            if let hi = snapshot.envelopeMax[i], let lo = snapshot.envelopeMin[i] {
                upperPoints.append(CGPoint(x: xFor(i), y: yFor(hi)))
                lowerPoints.append(CGPoint(x: xFor(i), y: yFor(lo)))
            }
        }
        if upperPoints.count >= 2 {
            cg.beginPath()
            cg.move(to: upperPoints[0])
            for pt in upperPoints.dropFirst() { cg.addLine(to: pt) }
            for pt in lowerPoints.reversed() { cg.addLine(to: pt) }
            cg.closePath()
            cg.setFillColor(palette.bandFill.cgColor)
            cg.fillPath()
        }

        // Per-model curves
        cg.setLineCap(.round)
        cg.setLineJoin(.round)
        cg.setLineWidth(4)
        for series in snapshot.modelSeries {
            cg.setStrokeColor(palette.modelColor(series.model, isDark: isDark).cgColor)
            strokeSeries(in: cg, values: series.values, xFor: xFor, yFor: yFor)
        }

        // Dashed consensus wind gusts ceiling when plotting Wind
        if snapshot.metric == .wind && snapshot.gustsMedian.contains(where: { $0 != nil }) {
            cg.saveGState()
            cg.setStrokeColor(palette.gustStroke.cgColor)
            cg.setLineWidth(3.5)
            cg.setLineDash(phase: 0, lengths: [10, 8])
            strokeSeries(in: cg, values: snapshot.gustsMedian, xFor: xFor, yFor: yFor)
            cg.restoreGState()
        }

        // Bold consensus median line
        cg.setStrokeColor(palette.ink.cgColor)
        cg.setLineWidth(6.5)
        strokeSeries(in: cg, values: snapshot.envelopeMedian, xFor: xFor, yFor: yFor)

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
        xFor: (Int) -> CGFloat,
        yFor: (Double) -> CGFloat
    ) {
        var drawing = false
        cg.beginPath()
        for (i, val) in values.enumerated() {
            guard let val, val.isFinite else {
                if drawing {
                    cg.strokePath()
                    cg.beginPath()
                    drawing = false
                }
                continue
            }
            let pt = CGPoint(x: xFor(i), y: yFor(val))
            if !drawing {
                cg.move(to: pt)
                drawing = true
            } else {
                cg.addLine(to: pt)
            }
        }
        if drawing {
            cg.strokePath()
        }
    }

    private static func drawHairline(in cg: CGContext, y: CGFloat, left: CGFloat, right: CGFloat, color: NSColor) {
        cg.setStrokeColor(color.cgColor)
        cg.setLineWidth(2)
        cg.move(to: CGPoint(x: left, y: y))
        cg.addLine(to: CGPoint(x: right, y: y))
        cg.strokePath()
    }

    private static func measureText(_ text: String, font: NSFont) -> CGSize {
        let attrs: [NSAttributedString.Key: Any] = [.font: font]
        return (text as NSString).size(withAttributes: attrs)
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
