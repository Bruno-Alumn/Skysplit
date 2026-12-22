// SPDX-License-Identifier: LGPL-3.0-only
//
// Draws the Skysplit icon at every size macOS asks for: make-icon <folder.iconset>
// The mark is the one of the Android app (ic_launcher_foreground.xml): one sky, split in two horizons by a wind wave.
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

let colorSpace = CGColorSpace(name: CGColorSpace.sRGB)!

func color(_ hex: UInt32, alpha: CGFloat = 1) -> CGColor {
    CGColor(
        colorSpace: colorSpace,
        components: [
            CGFloat((hex >> 16) & 0xFF) / 255,
            CGFloat((hex >> 8) & 0xFF) / 255,
            CGFloat(hex & 0xFF) / 255,
            alpha,
        ]
    )!
}

/// Upper half of the mark, in the 108-point viewport of the Android vector (y pointing down).
func upperSky() -> CGPath {
    let path = CGMutablePath()
    path.move(to: CGPoint(x: 28, y: 51.5))
    path.addArc(center: CGPoint(x: 54, y: 51.5), radius: 26, startAngle: .pi, endAngle: 2 * .pi, clockwise: false)
    path.addCurve(to: CGPoint(x: 54, y: 51.5), control1: CGPoint(x: 71.5, y: 43), control2: CGPoint(x: 63, y: 43))
    path.addCurve(to: CGPoint(x: 28, y: 51.5), control1: CGPoint(x: 45, y: 60), control2: CGPoint(x: 36.5, y: 60))
    path.closeSubpath()
    return path
}

func lowerSky() -> CGPath {
    let path = CGMutablePath()
    path.move(to: CGPoint(x: 28, y: 57.5))
    path.addCurve(to: CGPoint(x: 54, y: 57.5), control1: CGPoint(x: 36.5, y: 66), control2: CGPoint(x: 45, y: 66))
    path.addCurve(to: CGPoint(x: 80, y: 57.5), control1: CGPoint(x: 63, y: 49), control2: CGPoint(x: 71.5, y: 49))
    path.addArc(center: CGPoint(x: 54, y: 57.5), radius: 26, startAngle: 0, endAngle: .pi, clockwise: false)
    path.closeSubpath()
    return path
}

func drawIcon(pixels: Int) -> CGImage {
    let context = CGContext(
        data: nil,
        width: pixels,
        height: pixels,
        bitsPerComponent: 8,
        bytesPerRow: 0,
        space: colorSpace,
        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
    )!
    // Everything below is laid out on a 1024-point canvas with y pointing down. Shadows are the exception: Core
    // Graphics wants them in pixels, y pointing up.
    let scale = CGFloat(pixels) / 1024
    context.translateBy(x: 0, y: CGFloat(pixels))
    context.scaleBy(x: scale, y: -scale)

    // The rounded square of macOS icons: 824 points wide, leaving room for its shadow.
    let tile = CGPath(
        roundedRect: CGRect(x: 100, y: 100, width: 824, height: 824),
        cornerWidth: 185.4,
        cornerHeight: 185.4,
        transform: nil
    )
    context.saveGState()
    context.setShadow(offset: CGSize(width: 0, height: -10 * scale), blur: 22 * scale, color: color(0x0A2A66, alpha: 0.35))
    context.addPath(tile)
    context.setFillColor(color(0x155FE6))
    context.fillPath()
    context.restoreGState()

    context.saveGState()
    context.addPath(tile)
    context.clip()
    let sky = CGGradient(
        colorsSpace: colorSpace,
        colors: [color(0x155FE6), color(0x1C74EA), color(0x38BDF8)] as CFArray,
        locations: [0, 0.5, 1]
    )!
    context.drawLinearGradient(sky, start: CGPoint(x: 0, y: 100), end: CGPoint(x: 0, y: 924), options: [])
    context.restoreGState()

    // The mark is 52 by 58 in its viewport, centered on (54, 54.5).
    let markScale: CGFloat = 8.4
    context.saveGState()
    context.setShadow(offset: CGSize(width: 0, height: -8 * scale), blur: 18 * scale, color: color(0x0A2A66, alpha: 0.22))
    context.beginTransparencyLayer(auxiliaryInfo: nil)
    context.translateBy(x: 512, y: 512)
    context.scaleBy(x: markScale, y: markScale)
    context.translateBy(x: -54, y: -54.5)
    context.addPath(upperSky())
    context.setFillColor(color(0xFFFFFF))
    context.fillPath()
    context.addPath(lowerSky())
    context.setFillColor(color(0xA5E3FF))
    context.fillPath()
    context.endTransparencyLayer()
    context.restoreGState()

    return context.makeImage()!
}

func write(_ image: CGImage, to url: URL) throws {
    guard let destination = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil) else {
        throw CocoaError(.fileWriteUnknown)
    }
    CGImageDestinationAddImage(destination, image, nil)
    guard CGImageDestinationFinalize(destination) else { throw CocoaError(.fileWriteUnknown) }
}

guard CommandLine.arguments.count == 2 else {
    FileHandle.standardError.write(Data("usage: make-icon <folder.iconset>\n".utf8))
    exit(64)
}
let folder = URL(fileURLWithPath: CommandLine.arguments[1])
do {
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    for points in [16, 32, 128, 256, 512] {
        try write(drawIcon(pixels: points), to: folder.appendingPathComponent("icon_\(points)x\(points).png"))
        try write(drawIcon(pixels: points * 2), to: folder.appendingPathComponent("icon_\(points)x\(points)@2x.png"))
    }
} catch {
    FileHandle.standardError.write(Data("make-icon: \(error.localizedDescription)\n".utf8))
    exit(1)
}
