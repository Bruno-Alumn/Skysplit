// SPDX-License-Identifier: LGPL-3.0-only
//
// Draws the Skysplit icon at every size macOS asks for: make-icon <folder.iconset>
// The mark is the one of the Android app (ic_launcher_foreground.xml): one sky, split in two
// forecasts, half cloud and half sun.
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

/// Left half of the mark, in the 108-point viewport of the Android vector (y pointing down).
func cloudHalf() -> CGPath {
    let edge: CGFloat = 51.24
    let base: CGFloat = 70.56
    let clip = CGRect(x: 0, y: 0, width: edge, height: base)
    let path = CGMutablePath()
    path.addEllipse(in: circle(x: 49.22, y: 51.7, radius: 14.26))
    path.addEllipse(in: circle(x: 36.52, y: 59.52, radius: 11.04))
    path.addRect(CGRect(x: 36.52, y: 51.7, width: edge - 36.52, height: base - 51.7))
    return path.intersection(CGPath(rect: clip, transform: nil))
}

func circle(x: CGFloat, y: CGFloat, radius: CGFloat) -> CGRect {
    CGRect(x: x - radius, y: y - radius, width: 2 * radius, height: 2 * radius)
}

let sunCenter = CGPoint(x: 54.37, y: 54)

func sunHalf() -> CGPath {
    let path = CGMutablePath()
    path.addArc(center: sunCenter, radius: 16.56, startAngle: -.pi / 2, endAngle: .pi / 2, clockwise: false)
    path.closeSubpath()
    return path
}

func sunRays() -> CGPath {
    let path = CGMutablePath()
    for degrees in [-72, -36, 0, 36, 72] {
        let angle = CGFloat(degrees) * .pi / 180
        path.move(to: CGPoint(x: sunCenter.x + 23 * cos(angle), y: sunCenter.y + 23 * sin(angle)))
        path.addLine(to: CGPoint(x: sunCenter.x + 25.58 * cos(angle), y: sunCenter.y + 25.58 * sin(angle)))
    }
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
        colors: [color(0x0B3FC4), color(0x155FE6), color(0x2F8CF5)] as CFArray,
        locations: [0, 0.5, 1]
    )!
    context.drawLinearGradient(sky, start: CGPoint(x: 0, y: 100), end: CGPoint(x: 0, y: 924), options: [])
    context.restoreGState()

    // The mark is 57 by 56 in its viewport, centered on (54, 54).
    let markScale: CGFloat = 10.5
    context.saveGState()
    context.setShadow(offset: CGSize(width: 0, height: -8 * scale), blur: 18 * scale, color: color(0x0A2A66, alpha: 0.22))
    context.beginTransparencyLayer(auxiliaryInfo: nil)
    context.translateBy(x: 512, y: 512)
    context.scaleBy(x: markScale, y: markScale)
    context.translateBy(x: -54, y: -54)
    context.addPath(cloudHalf())
    context.setFillColor(color(0xFFFFFF))
    context.fillPath()
    context.addPath(sunHalf())
    context.setFillColor(color(0xFFC72E))
    context.fillPath()
    context.addPath(sunRays())
    context.setStrokeColor(color(0xFFC72E))
    context.setLineWidth(5.15)
    context.setLineCap(.round)
    context.strokePath()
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
