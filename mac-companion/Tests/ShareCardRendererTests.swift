// SPDX-License-Identifier: LGPL-3.0-only
//
// AppKit rendering verification for ShareCardRenderer (Light & Dark PNG output, dimensions,
// paper/OLED background fidelity, monotone spline chart ink, and metric/gap edge cases).
import AppKit
import CoreGraphics
import Foundation
import ImageIO

private var currentTest = ""
private var testCount = 0
private var assertionCount = 0
private var failures: [String] = []

private func test(_ name: String, _ body: () throws -> Void) {
    currentTest = name
    testCount += 1
    let before = failures.count
    do {
        try body()
    } catch {
        failures.append("\(name): threw \(error)")
    }
    print(failures.count == before ? "  ok    \(name)" : "  FAIL  \(name)")
}

private func expect(_ condition: Bool, _ message: @autoclosure () -> String = "", line: Int = #line) {
    assertionCount += 1
    if !condition {
        failures.append("\(currentTest) (line \(line)): \(message())")
    }
}

private func expectEqual<T: Equatable>(_ actual: T, _ expected: T, line: Int = #line) {
    expect(actual == expected, "expected \(expected), got \(actual)", line: line)
}

private func decodeRGBA(_ pngData: Data) -> (width: Int, height: Int, bytes: [UInt8])? {
    guard let source = CGImageSourceCreateWithData(pngData as CFData, nil),
          let cgImage = CGImageSourceCreateImageAtIndex(source, 0, nil) else {
        return nil
    }
    let width = cgImage.width
    let height = cgImage.height
    var bytes = [UInt8](repeating: 0, count: width * height * 4)
    let ok = bytes.withUnsafeMutableBytes { buf -> Bool in
        guard let ctx = CGContext(
            data: buf.baseAddress,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: width * 4,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) else { return false }
        ctx.draw(cgImage, in: CGRect(x: 0, y: 0, width: width, height: height))
        return true
    }
    return ok ? (width, height, bytes) : nil
}

private func pixelRGB(_ img: (width: Int, height: Int, bytes: [UInt8]), x: Int, y: Int) -> (r: UInt8, g: UInt8, b: UInt8) {
    let idx = (y * img.width + x) * 4
    return (img.bytes[idx], img.bytes[idx + 1], img.bytes[idx + 2])
}

private func countNonBackgroundPixels(
    in img: (width: Int, height: Int, bytes: [UInt8]),
    rect: CGRect,
    bg: (r: UInt8, g: UInt8, b: UInt8)
) -> Int {
    let minX = max(Int(rect.minX), 0)
    let maxX = min(Int(rect.maxX), img.width)
    let minY = max(Int(rect.minY), 0)
    let maxY = min(Int(rect.maxY), img.height)
    var count = 0
    for y in stride(from: minY, to: maxY, by: 2) {
        for x in stride(from: minX, to: maxX, by: 2) {
            let p = pixelRGB(img, x: x, y: y)
            if abs(Int(p.r) - Int(bg.r)) > 12 || abs(Int(p.g) - Int(bg.g)) > 12 || abs(Int(p.b) - Int(bg.b)) > 12 {
                count += 1
            }
        }
    }
    return count
}

private func makeMadridSnapshot(metric: Metric = .temperature, injectGap: Bool = false) -> ShareCardSnapshot {
    let start = Date(timeIntervalSince1970: 1_797_940_800)
    let madrid = City(
        id: 3117735,
        name: "Madrid",
        region: "Community of Madrid",
        country: "Spain",
        countryCode: "ES",
        latitude: 40.4165,
        longitude: -3.7026,
        timeZoneID: "Europe/Madrid"
    )
    let models = WeatherModel.catalog
    let grid = TimeGrid(start: start, size: 48)
    var samples: [String: [HourlySample?]] = [:]
    for (mIdx, model) in models.enumerated() {
        var rows: [HourlySample?] = []
        for h in 0..<48 {
            if injectGap && mIdx == 1 && (18...21).contains(h) {
                rows.append(nil)
                continue
            }
            let phase = Double(h) * 0.2618
            let temp = 9.0 + 6.0 * sin(phase) + Double(mIdx - 3) * 0.9 + 0.5 * cos(Double(h + mIdx) * 0.4)
            let wind = max(0.5, 4.5 + 3.0 * sin(phase + 0.4) + Double(mIdx) * 0.35)
            let gusts = wind * 1.65
            let rain = (h >= 10 && h <= 16) ? max(0, 1.8 * sin(Double(h - 10) * 0.5) + Double(mIdx % 3) * 0.3) : 0.0
            let clouds = min(100, max(0, 45.0 + 35.0 * sin(phase)))
            rows.append(HourlySample(
                temperature: temp,
                humidity: 55 + 25 * cos(phase) + Double(mIdx),
                windSpeed: wind,
                windGusts: gusts,
                windDirection: 225,
                precipitation: rain,
                precipitationProbability: rain > 0 ? 70 : 10,
                cloudCover: clouds
            ))
        }
        samples[model.id] = rows
    }
    let comparison = Comparison(grid: grid, modelIDs: models.map(\.id), samples: samples)
    let formatter = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
    let labels = TimeLabels(timeZone: TimeZone(identifier: "Europe/Madrid")!, clockFormat: .h24)
    let summary = ConsensusSummary(comparison: comparison, isDaylight: true)
    return ShareCardSnapshot.build(
        city: madrid,
        comparison: comparison,
        summary: summary,
        metric: metric,
        formatter: formatter,
        timeLabels: labels,
        updatedAt: start
    )
}

private func makeStressSnapshot(metric: Metric = .temperature) -> ShareCardSnapshot {
    let start = Date(timeIntervalSince1970: 1_798_444_800)
    let city = City(
        id: 3110044,
        name: "San Sebastián de los Reyes",
        region: "Community of Madrid",
        country: "Spain",
        countryCode: "ES",
        latitude: 40.5564,
        longitude: -3.6273,
        timeZoneID: "Europe/Madrid"
    )
    let models = WeatherModel.catalog
    let grid = TimeGrid(start: start, size: 48)
    let baseOffsets: [Double] = [-2.2, -1.6, -0.7, 0.0, 0.8, 1.5, 2.4]
    var samples: [String: [HourlySample?]] = [:]
    for (mIdx, model) in models.enumerated() {
        var rows: [HourlySample?] = []
        for h in 0..<48 {
            let t = Double(h)
            let wave = 0.5 - 0.5 * cos(t * .pi / 12.0)
            let diurnal = -12.0 + 11.5 * wave + 0.32 * t
            let frontSplit = (h >= 24 && h <= 38)
                ? Double(mIdx - 3) * 1.45 * sin(Double(h - 24) * .pi / 14.0)
                : 0.0
            let temp = diurnal + baseOffsets[mIdx % baseOffsets.count] + frontSplit
            let rain: Double = (mIdx < 5 && (4...11).contains(h))
                ? max(0, 2.6 * sin(Double(h - 3) * .pi / 9.0) + Double(mIdx) * 0.35)
                : 0.0
            let wind = max(1.0, 5.5 + 4.8 * sin(t * 0.22) + Double(mIdx) * 0.65)
            rows.append(HourlySample(
                temperature: temp,
                windSpeed: wind,
                windGusts: wind * 1.75,
                windDirection: 245,
                precipitation: rain,
                precipitationProbability: rain > 0 ? 80 : 15,
                cloudCover: 70
            ))
        }
        samples[model.id] = rows
    }
    let comparison = Comparison(grid: grid, modelIDs: models.map(\.id), samples: samples)
    let formatter = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
    let labels = TimeLabels(timeZone: TimeZone(identifier: "Europe/Madrid")!, clockFormat: .h24)
    let summary = ConsensusSummary(comparison: comparison, isDaylight: true)
    let biggestSplit = ConsensusEngine.biggestSplit(in: comparison, metric: metric)
    return ShareCardSnapshot.build(
        city: city,
        comparison: comparison,
        summary: summary,
        metric: metric,
        formatter: formatter,
        timeLabels: labels,
        biggestSplit: biggestSplit,
        updatedAt: start
    )
}

private func makeImperialStressSnapshot(metric: Metric = .temperature) -> ShareCardSnapshot {
    let start = Date(timeIntervalSince1970: 1_772_474_400) // Mon Mar 2, 2026 12:00 PM CST
    let city = City(
        id: 5037649,
        name: "Minneapolis",
        region: "Minnesota",
        country: "United States",
        countryCode: "US",
        latitude: 44.9778,
        longitude: -93.2650,
        timeZoneID: "America/Chicago"
    )
    let models = WeatherModel.catalog.filter { $0.source != .aemet }
    let grid = TimeGrid(start: start, size: 48)
    let minus18FInC = (-18.0 - 32.0) * 5.0 / 9.0
    let plus104FInC = (104.0 - 32.0) * 5.0 / 9.0
    let rain085InMm = 0.85 * 25.4
    let wind42MphInMs = 42.0 * 1609.344 / 3600.0
    let offsetsC: [Double] = [-2.0, -1.3, -0.4, 0.4, 1.3, 2.0]
    var samples: [String: [HourlySample?]] = [:]
    for (mIdx, model) in models.enumerated() {
        var rows: [HourlySample?] = []
        for h in 0..<48 {
            let progress = Double(h) / 47.0
            let temp = minus18FInC + (plus104FInC - minus18FInC) * progress + offsetsC[mIdx]
            let rain = (h == 4 && mIdx < 5) ? rain085InMm + Double(mIdx) * 1.5 - 2.25 : 0.0
            let wind = wind42MphInMs + (Double(mIdx) - 2.5) * 0.7
            rows.append(HourlySample(
                temperature: temp,
                windSpeed: wind,
                windGusts: wind * 1.38,
                windDirection: 315,
                precipitation: rain,
                precipitationProbability: rain > 0 ? 85 : 10,
                cloudCover: 60
            ))
        }
        samples[model.id] = rows
    }
    let comparison = Comparison(grid: grid, modelIDs: models.map(\.id), samples: samples)
    let formatter = UnitFormatter(temperature: .fahrenheit, wind: .mph, precipitation: .inches, pressure: .inHg)
    let labels = TimeLabels(timeZone: TimeZone(identifier: "America/Chicago")!, clockFormat: .h12)
    let summary = ConsensusSummary(comparison: comparison, isDaylight: true)
    let biggestSplit = ConsensusEngine.biggestSplit(in: comparison, metric: metric)
    return ShareCardSnapshot.build(
        city: city,
        comparison: comparison,
        summary: summary,
        metric: metric,
        formatter: formatter,
        timeLabels: labels,
        biggestSplit: biggestSplit,
        updatedAt: start
    )
}

@main
struct ShareCardRendererTestRunner {
    @MainActor
    static func main() {
        print("Running ShareCardRenderer AppKit tests...")

        test("ShareCardRenderer: Light & Dark 7-model Madrid cards render 1080x1350 PNGs with distinct palettes and spline ink") {
            let snapshot = makeMadridSnapshot(metric: .temperature)
            expectEqual(snapshot.modelRows.count, 7)

            let lightPNG = ShareCardRenderer.renderPNGData(snapshot, isDark: false)
            let darkPNG = ShareCardRenderer.renderPNGData(snapshot, isDark: true)
            expect(lightPNG != nil, "Light share card PNG should render")
            expect(darkPNG != nil, "Dark share card PNG should render")

            guard let lightData = lightPNG, let darkData = darkPNG else { return }
            expect(NetworkSecurity.isValidRasterImage(lightData), "Light output must have valid PNG header")
            expect(NetworkSecurity.isValidRasterImage(darkData), "Dark output must have valid PNG header")
            expect(lightData != darkData, "Light and Dark renders must differ")

            guard let lightImg = decodeRGBA(lightData), let darkImg = decodeRGBA(darkData) else {
                expect(false, "Failed to decode rendered ShareCard PNGs")
                return
            }
            expectEqual(lightImg.width, 1080)
            expectEqual(lightImg.height, 1350)
            expectEqual(darkImg.width, 1080)
            expectEqual(darkImg.height, 1350)

            // Verify pure paper #FFFFFF in Light and true OLED #000000 in Dark at outer corners
            let lightCorner = pixelRGB(lightImg, x: 8, y: 8)
            expectEqual(lightCorner.r, 255)
            expectEqual(lightCorner.g, 255)
            expectEqual(lightCorner.b, 255)

            let darkCorner = pixelRGB(darkImg, x: 8, y: 8)
            expectEqual(darkCorner.r, 0)
            expectEqual(darkCorner.g, 0)
            expectEqual(darkCorner.b, 0)

            // Verify spline curves + spread ribbon actually drew substantial ink in the chart plot area
            let plotRegion = CGRect(x: 160, y: 430, width: 820, height: 360)
            let lightInk = countNonBackgroundPixels(in: lightImg, rect: plotRegion, bg: (255, 255, 255))
            let darkInk = countNonBackgroundPixels(in: darkImg, rect: plotRegion, bg: (0, 0, 0))
            expect(lightInk > 2000, "Light chart plot should contain rich spline/ribbon ink, got \(lightInk)")
            expect(darkInk > 2000, "Dark chart plot should contain rich spline/ribbon ink, got \(darkInk)")

            // Verify MODELS COMPARED header on the left, clean whitespace gap in the center, and inline
            // `— Consensus  ■ Spread` legend right-aligned on the same header row in BOTH Light & Dark.
            let headerLeftRect = CGRect(x: 70, y: 922, width: 280, height: 36)
            let headerCenterGapRect = CGRect(x: 390, y: 922, width: 260, height: 36)
            let legendRightRect = CGRect(x: 700, y: 922, width: 312, height: 36)

            let lightHeaderInk = countNonBackgroundPixels(in: lightImg, rect: headerLeftRect, bg: (255, 255, 255))
            let darkHeaderInk = countNonBackgroundPixels(in: darkImg, rect: headerLeftRect, bg: (0, 0, 0))
            expect(lightHeaderInk > 200, "Light MODELS COMPARED header should draw ink, got \(lightHeaderInk)")
            expect(darkHeaderInk > 200, "Dark MODELS COMPARED header should draw ink, got \(darkHeaderInk)")

            let lightGapInk = countNonBackgroundPixels(in: lightImg, rect: headerCenterGapRect, bg: (255, 255, 255))
            let darkGapInk = countNonBackgroundPixels(in: darkImg, rect: headerCenterGapRect, bg: (0, 0, 0))
            expectEqual(lightGapInk, 0)
            expectEqual(darkGapInk, 0)

            let lightLegendInk = countNonBackgroundPixels(in: lightImg, rect: legendRightRect, bg: (255, 255, 255))
            let darkLegendInk = countNonBackgroundPixels(in: darkImg, rect: legendRightRect, bg: (0, 0, 0))
            expect(lightLegendInk > 250, "Light inline Consensus/Spread legend should draw crisp ink, got \(lightLegendInk)")
            expect(darkLegendInk > 250, "Dark inline Consensus/Spread legend should draw crisp ink, got \(darkLegendInk)")
        }

        test("ShareCardRenderer: Inline Consensus line & Spread swatch both render with crisp contrast in Light & Dark") {
            let snapshot = makeMadridSnapshot(metric: .temperature)
            guard let lightData = ShareCardRenderer.renderPNGData(snapshot, isDark: false),
                  let darkData = ShareCardRenderer.renderPNGData(snapshot, isDark: true),
                  let lightImg = decodeRGBA(lightData),
                  let darkImg = decodeRGBA(darkData) else {
                expect(false, "Failed to render/decode Light & Dark Share Cards for legend swatch check")
                return
            }

            // Consensus stroke sits on the left side of the right-aligned legend (~x: 715..785)
            // Spread swatch sits between "Consensus" and "Spread" (~x: 895..945)
            let consensusSegmentRect = CGRect(x: 710, y: 926, width: 80, height: 28)
            let spreadSwatchRect = CGRect(x: 890, y: 926, width: 60, height: 28)

            let lightConsensusInk = countNonBackgroundPixels(in: lightImg, rect: consensusSegmentRect, bg: (255, 255, 255))
            let darkConsensusInk = countNonBackgroundPixels(in: darkImg, rect: consensusSegmentRect, bg: (0, 0, 0))
            expect(lightConsensusInk > 20, "Light Consensus legend line should draw ink, got \(lightConsensusInk)")
            expect(darkConsensusInk > 20, "Dark Consensus legend line should draw ink, got \(darkConsensusInk)")

            let lightSwatchInk = countNonBackgroundPixels(in: lightImg, rect: spreadSwatchRect, bg: (255, 255, 255))
            let darkSwatchInk = countNonBackgroundPixels(in: darkImg, rect: spreadSwatchRect, bg: (0, 0, 0))
            expect(lightSwatchInk > 30, "Light Spread legend swatch should draw visible tint, got \(lightSwatchInk)")
            expect(darkSwatchInk > 30, "Dark Spread legend swatch should draw visible tint on OLED black, got \(darkSwatchInk)")
        }

        test("ShareCardRenderer: Wind with gusts, Rain capsules, and series gaps render cleanly in Light & Dark") {
            for metric in [Metric.wind, Metric.rain] {
                let snapshot = makeMadridSnapshot(metric: metric, injectGap: true)
                for isDark in [false, true] {
                    let png = ShareCardRenderer.renderPNGData(snapshot, isDark: isDark)
                    expect(png != nil, "\(metric) isDark=\(isDark) should render")
                    if let png, let img = decodeRGBA(png) {
                        expectEqual(img.width, 1080)
                        expectEqual(img.height, 1350)
                        let bg: (r: UInt8, g: UInt8, b: UInt8) = isDark ? (0, 0, 0) : (255, 255, 255)
                        let legendInk = countNonBackgroundPixels(
                            in: img,
                            rect: CGRect(x: 700, y: 922, width: 312, height: 36),
                            bg: bg
                        )
                        expect(legendInk > 250, "\(metric) isDark=\(isDark) legend should render, got \(legendInk)")
                    }
                }
            }
        }

        test("ShareCardRenderer: Humidity is in percent, with the lines of all models") {
            let snapshot = makeMadridSnapshot(metric: .humidity)
            expectEqual(snapshot.scale.ticks, [0, 25, 50, 75, 100])
            expectEqual(snapshot.modelRows.count, WeatherModel.catalog.count)
            expectEqual(snapshot.modelRows.first?.valueText, "80%")
            for isDark in [false, true] {
                guard let png = ShareCardRenderer.renderPNGData(snapshot, isDark: isDark), let img = decodeRGBA(png) else {
                    expect(false, "Humidity isDark=\(isDark) should render")
                    continue
                }
                let bg: (r: UInt8, g: UInt8, b: UInt8) = isDark ? (0, 0, 0) : (255, 255, 255)
                let ink = countNonBackgroundPixels(in: img, rect: CGRect(x: 100, y: 480, width: 880, height: 380), bg: bg)
                expect(ink > 2000, "Humidity isDark=\(isDark) chart should have lines, got \(ink)")
            }
        }

        test("ShareCardRenderer: Stress card (long city, negative/double-digit temps, rain + split callout) renders cleanly without collisions in Light & Dark") {
            let snapshot = makeStressSnapshot(metric: .temperature)
            expectEqual(snapshot.cityName, "San Sebastián de los Reyes")
            expect(snapshot.heroTempText.hasPrefix("−12"), "Expected negative double-digit hero temp, got \(snapshot.heroTempText)")
            expect(snapshot.modelRows.contains { $0.valueText.contains("−14.2") }, "Expected −14.2° model value in stress fixture")
            expect(snapshot.footerText.contains("see rain (12 h)"), "Footer should include rain callout: \(snapshot.footerText)")
            expect(snapshot.footerText.contains("Biggest split"), "Footer should include model-split callout: \(snapshot.footerText)")
            expect(snapshot.scale.lower <= -10 && snapshot.scale.upper >= 10, "Scale should span negative to double-digit positive temps")

            for isDark in [false, true] {
                let png = ShareCardRenderer.renderPNGData(snapshot, isDark: isDark)
                expect(png != nil, "Stress card isDark=\(isDark) should render")
                guard let png, let img = decodeRGBA(png) else { continue }
                expectEqual(img.width, 1080)
                expectEqual(img.height, 1350)

                let bg: (r: UInt8, g: UInt8, b: UInt8) = isDark ? (0, 0, 0) : (255, 255, 255)
                let corner = pixelRGB(img, x: 8, y: 8)
                expectEqual(corner.r, bg.r)
                expectEqual(corner.g, bg.g)
                expectEqual(corner.b, bg.b)

                // City title draws ink on left, SKYSPLIT draws ink on right, and a guaranteed clear gutter
                // separates them (x: 808..838 sits strictly between maxCityWidth and SKYSPLIT).
                let cityInk = countNonBackgroundPixels(in: img, rect: CGRect(x: 72, y: 66, width: 520, height: 64), bg: bg)
                let gutterInk = countNonBackgroundPixels(in: img, rect: CGRect(x: 812, y: 66, width: 26, height: 64), bg: bg)
                let brandInk = countNonBackgroundPixels(in: img, rect: CGRect(x: 854, y: 74, width: 156, height: 42), bg: bg)
                expect(cityInk > 400, "Stress city title should render ink (isDark=\(isDark)), got \(cityInk)")
                expectEqual(gutterInk, 0)
                expect(brandInk > 120, "SKYSPLIT wordmark should render ink (isDark=\(isDark)), got \(brandInk)")

                // Left margin outside pad (0..64) must remain completely clean even with negative double-digit Y ticks
                let leftMarginInk = countNonBackgroundPixels(in: img, rect: CGRect(x: 0, y: 400, width: 64, height: 470), bg: bg)
                expectEqual(leftMarginInk, 0)

                // Center gutter between 2 columns of MODELS COMPARED must remain completely clean (zero overflow)
                let colGutterInk = countNonBackgroundPixels(in: img, rect: CGRect(x: 512, y: 968, width: 56, height: 224), bg: bg)
                expectEqual(colGutterInk, 0)

                // Inline legend and rain+split footer both render crisp ink with clean margins
                let legendInk = countNonBackgroundPixels(in: img, rect: CGRect(x: 700, y: 922, width: 312, height: 36), bg: bg)
                let footerInk = countNonBackgroundPixels(in: img, rect: CGRect(x: 72, y: 1236, width: 936, height: 44), bg: bg)
                let bottomMarginInk = countNonBackgroundPixels(in: img, rect: CGRect(x: 0, y: 1296, width: 1080, height: 54), bg: bg)
                expect(legendInk > 250, "Stress inline legend should render ink (isDark=\(isDark)), got \(legendInk)")
                expect(footerInk > 300, "Stress rain+split footer should render ink (isDark=\(isDark)), got \(footerInk)")
                expectEqual(bottomMarginInk, 0)
            }
        }

        test("ShareCardRenderer: Imperial stress card (−18°F..104°F, 32°F freezing reference line, 12h clock, 0.85 in rain) renders cleanly in Light & OLED Dark") {
            let tempSnap = makeImperialStressSnapshot(metric: .temperature)
            expectEqual(tempSnap.temperatureUnit, .fahrenheit)
            expectEqual(tempSnap.freezingReferenceValue, 32.0)
            expectEqual(tempSnap.showsFreezingReferenceLine, true)
            expectEqual(tempSnap.heroTempText, "−18°")
            expect(tempSnap.subtitle.contains("°F"), "Expected °F in Imperial subtitle: \(tempSnap.subtitle)")
            expect(tempSnap.subtitle.contains("12 PM"), "Expected 12 PM in Imperial subtitle: \(tempSnap.subtitle)")
            expect(tempSnap.axisTicks.contains { $0.label.contains("12p") || $0.label.contains("12a") }, "Expected 12h ticks: \(tempSnap.axisTicks)")

            let rainSnap = makeImperialStressSnapshot(metric: .rain)
            expectEqual(rainSnap.precipitationUnit, .inches)
            expect(rainSnap.subtitle.contains("Rain · in"), "Expected Rain · in subtitle: \(rainSnap.subtitle)")
            expect(rainSnap.footerText.contains("in"), "Expected inch split in rain footer: \(rainSnap.footerText)")

            for (label, snap) in [("temp", tempSnap), ("rain", rainSnap)] {
                for isDark in [false, true] {
                    let png = ShareCardRenderer.renderPNGData(snap, isDark: isDark)
                    expect(png != nil, "Imperial \(label) card isDark=\(isDark) should render")
                    guard let png, let img = decodeRGBA(png) else { continue }
                    expectEqual(img.width, 1080)
                    expectEqual(img.height, 1350)

                    let bg: (r: UInt8, g: UInt8, b: UInt8) = isDark ? (0, 0, 0) : (255, 255, 255)
                    let corner = pixelRGB(img, x: 8, y: 8)
                    expectEqual(corner.r, bg.r)
                    expectEqual(corner.g, bg.g)
                    expectEqual(corner.b, bg.b)

                    // Left margin outside pad remains clean for negative/triple-digit Fahrenheit ticks
                    let leftMarginInk = countNonBackgroundPixels(in: img, rect: CGRect(x: 0, y: 400, width: 64, height: 470), bg: bg)
                    expectEqual(leftMarginInk, 0)

                    // Center gutter in MODELS COMPARED stays clean
                    let colGutterInk = countNonBackgroundPixels(in: img, rect: CGRect(x: 512, y: 976, width: 56, height: 210), bg: bg)
                    expectEqual(colGutterInk, 0)

                    // For Temperature, verify the 32°F freezing reference tag region on the right edge draws visible ink
                    if label == "temp" {
                        let span = max(snap.scale.upper - snap.scale.lower, 0.1)
                        let norm = (32.0 - snap.scale.lower) / span
                        let plotTop: CGFloat = 404 + 18
                        let plotHeight: CGFloat = 454 - 18 - 46
                        let freezeY = plotTop + plotHeight * (1.0 - CGFloat(norm))
                        let freezeTagRect = CGRect(x: 940, y: freezeY - 34, width: 68, height: 40)
                        let freezeInk = countNonBackgroundPixels(in: img, rect: freezeTagRect, bg: bg)
                        expect(freezeInk > 20, "Expected 32°F freezing reference line & label ink (isDark=\(isDark)), got \(freezeInk)")
                    }
                }
            }
        }

        test("ShareCardSnapshot humidity sanitizes negative, >100%, and NaN readings and compact clamps consistently") {
            let start = Date(timeIntervalSince1970: 1_767_225_600)
            let grid = TimeGrid(start: start, size: 3)
            let models = [WeatherModel.ecmwf, WeatherModel.gfs, WeatherModel.icon]
            var samples: [String: [HourlySample?]] = [:]
            samples[WeatherModel.ecmwf.id] = [
                HourlySample(temperature: 15, humidity: -25, windSpeed: 3, precipitation: 0, cloudCover: 20),
                HourlySample(temperature: 16, humidity: .nan, windSpeed: 3, precipitation: 0, cloudCover: 20),
                HourlySample(temperature: 17, humidity: 50, windSpeed: 3, precipitation: 0, cloudCover: 20),
            ]
            samples[WeatherModel.gfs.id] = [
                HourlySample(temperature: 15, humidity: 140, windSpeed: 3, precipitation: 0, cloudCover: 20),
                HourlySample(temperature: 16, humidity: 65, windSpeed: 3, precipitation: 0, cloudCover: 20),
                HourlySample(temperature: 17, humidity: 70, windSpeed: 3, precipitation: 0, cloudCover: 20),
            ]
            samples[WeatherModel.icon.id] = [
                HourlySample(temperature: 15, humidity: 60, windSpeed: 3, precipitation: 0, cloudCover: 20),
                HourlySample(temperature: 16, humidity: 55, windSpeed: 3, precipitation: 0, cloudCover: 20),
                HourlySample(temperature: 17, humidity: 60, windSpeed: 3, precipitation: 0, cloudCover: 20),
            ]
            let comparison = Comparison(grid: grid, modelIDs: models.map(\.id), samples: samples)
            let snap = ShareCardSnapshot.build(
                city: City(id: 3117735, name: "Madrid", region: "Madrid", country: "Spain", countryCode: "ES", latitude: 40.4165, longitude: -3.7026, timeZoneID: "Europe/Madrid"),
                comparison: comparison,
                summary: nil,
                metric: .humidity,
                formatter: UnitFormatter(),
                timeLabels: TimeLabels(timeZone: TimeZone(identifier: "Europe/Madrid")!),
                biggestSplit: ConsensusEngine.biggestSplit(in: comparison, metric: .humidity),
                updatedAt: start
            )
            expectEqual(snap.modelRows[0].valueText, "–")
            expectEqual(snap.modelRows[1].valueText, "100%")
            expectEqual(snap.modelRows[2].valueText, "60%")
            expectEqual(snap.modelSeries[0].values[0], nil)
            expectEqual(snap.modelSeries[1].values[0], 100.0)
            expectEqual(UnitFormatter().compact(-20, metric: .humidity), "0")
            expectEqual(UnitFormatter().compact(140, metric: .humidity), "100")
            expectEqual(UnitFormatter().compact(-5, metric: .wind), "0")
        }

        test("v2.16.13: ShareCardSnapshot renders active-metric hero, spread, and Single model label") {
            let start = Date(timeIntervalSince1970: 1_767_225_600)
            let grid = TimeGrid(start: start, size: 3)
            let madrid = City(id: 3117735, name: "Madrid", region: "Madrid", country: "Spain", countryCode: "ES", latitude: 40.4165, longitude: -3.7026, timeZoneID: "Europe/Madrid")
            let fmt = UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
            let labels = TimeLabels(timeZone: TimeZone(identifier: "Europe/Madrid")!)

            let windSnap = makeMadridSnapshot(metric: .wind)
            expect(windSnap.heroTempText.contains("km/h"), "Wind card hero must display wind speed, got '\(windSnap.heroTempText)'")
            expect(windSnap.spreadDetailText?.contains("km/h") == true, "Wind card spread must use wind units, got '\(windSnap.spreadDetailText ?? "nil")'")
            let windPNG = ShareCardRenderer.renderPNGData(windSnap, isDark: true)
            expect(windPNG != nil, "Wind share card PNG should render cleanly")

            let humiditySnap = makeMadridSnapshot(metric: .humidity)
            expect(humiditySnap.heroTempText.hasSuffix("%"), "Humidity card hero must display percentage, got '\(humiditySnap.heroTempText)'")
            expect(humiditySnap.spreadDetailText?.contains("%") == true, "Humidity card spread must use percentage, got '\(humiditySnap.spreadDetailText ?? "nil")'")

            // Single-model comparison shows "Single model" instead of nil spread
            let singleSamples: [String: [HourlySample?]] = [
                WeatherModel.ecmwf.id: [
                    HourlySample(temperature: 18, humidity: 55, windSpeed: 6, precipitation: 0, cloudCover: 25),
                    HourlySample(temperature: 19, humidity: 52, windSpeed: 5, precipitation: 0, cloudCover: 20),
                    HourlySample(temperature: 20, humidity: 50, windSpeed: 4, precipitation: 0, cloudCover: 15),
                ]
            ]
            let singleComp = Comparison(grid: grid, modelIDs: [WeatherModel.ecmwf.id], samples: singleSamples)
            let singleSnap = ShareCardSnapshot.build(
                city: madrid,
                comparison: singleComp,
                summary: ConsensusSummary(comparison: singleComp, isDaylight: true),
                metric: .temperature,
                formatter: fmt,
                timeLabels: labels,
                biggestSplit: nil,
                updatedAt: start
            )
            expectEqual(singleSnap.spreadDetailText, "Single model")
        }

        print("")
        if failures.isEmpty {
            print("All \(testCount) ShareCardRenderer tests passed (\(assertionCount) assertions).")
            exit(0)
        } else {
            for f in failures {
                print("FAILURE: \(f)")
            }
            print("\(failures.count) failure(s) in \(testCount) tests (\(assertionCount) assertions).")
            exit(1)
        }
    }
}
