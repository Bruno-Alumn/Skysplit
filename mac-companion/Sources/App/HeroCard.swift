// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// What models say about right now, and the two things worth knowing about the next 48 hours.
struct HeroCard: View {
    @ObservedObject var store: WeatherStore
    let summary: ConsensusSummary

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 0) {
                    Text("Consensus now")
                        .textCase(.uppercase)
                        .font(.system(size: 10, weight: .semibold))
                        .tracking(0.8)
                        .opacity(0.8)
                    Text(summary.temperature.map { store.formatter.temperature($0.median) } ?? "--°")
                        .font(.system(size: 56, weight: .semibold, design: .rounded))
                        .monospacedDigit()
                        .contentTransition(.numericText())
                    if let temperature = summary.temperature, temperature.count >= 2 {
                        Text(range(of: temperature))
                            .font(.system(size: 11, weight: .medium))
                            .monospacedDigit()
                            .opacity(0.85)
                    }
                }
                Spacer(minLength: 0)
                VStack(alignment: .trailing, spacing: 7) {
                    Image(systemName: summary.symbolName)
                        .symbolRenderingMode(.multicolor)
                        .font(.system(size: 30))
                        .frame(height: 34)
                    AgreementPill(summary: summary, formatter: store.formatter)
                    rainBadge
                }
            }
            HStack(spacing: 8) {
                splitPill
                windowPill
            }
        }
        .foregroundStyle(.white)
        .padding(Theme.margin)
        .background(Theme.brandGradient)
        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        .shadow(color: Theme.brandStart.opacity(0.25), radius: 8, y: 3)
    }

    /// "5 models · 16.9° to 19.1°"
    private func range(of temperature: Envelope) -> String {
        let formatter = store.formatter
        return "\(temperature.count) models · \(formatter.temperature(temperature.min, decimals: 1))"
            + " to \(formatter.temperature(temperature.max, decimals: 1))"
    }

    // MARK: Rain

    @ViewBuilder
    private var rainBadge: some View {
        if let outlook = summary.rainOutlook {
            HStack(spacing: 4) {
                Image(systemName: summary.isRainExpected ? "drop.fill" : "drop")
                    .font(.system(size: 9, weight: .semibold))
                Text(rainText(outlook))
                    .font(.system(size: 11, weight: .medium))
                    .monospacedDigit()
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(Capsule().fill(Color.white.opacity(0.2)))
            .help("Models seeing at least 0.1 mm in the next \(ConsensusSummary.rainOutlookHours) hours")
        }
    }

    private func rainText(_ outlook: RainAgreement) -> String {
        let hours = ConsensusSummary.rainOutlookHours
        guard summary.isRainExpected else {
            return "\(outlook.totalModels - outlook.rainyModels)/\(outlook.totalModels) dry for \(hours) h"
        }
        let models = "\(outlook.rainyModels)/\(outlook.totalModels) rain"
        guard let start = summary.rainStart, let now = store.comparison?.grid.start else { return models }
        return start <= now ? "\(models) now" : "\(models) from \(store.timeLabels.time(start))"
    }

    // MARK: Insights

    private var splitPill: some View {
        let formatter = store.formatter
        let split = store.biggestSplit
        return InsightPill(
            scrubber: store.scrubber,
            title: "Biggest split",
            symbol: "arrow.up.and.down",
            value: split.map { split in
                "\(store.timeLabels.dayTime(split.time)) · \(formatter.delta(split.spread, metric: split.metric))"
            } ?? "Models agree",
            detail: split.map { split in
                "\(name(split.highestModelID)) \(short(split.highestValue, split.metric))"
                    + " vs \(name(split.lowestModelID)) \(short(split.lowestValue, split.metric))"
            } ?? "On \(store.metric.name.lowercased()) for 48 h",
            hour: split?.index
        )
        .help("The hour of the next 48 where models disagree the most on \(store.metric.name.lowercased())")
    }

    private var windowPill: some View {
        let window = store.outdoorWindow
        return InsightPill(
            scrubber: store.scrubber,
            title: "Best outdoor window",
            symbol: "figure.walk",
            value: window.map { store.timeLabels.range(from: $0.start, to: $0.end) } ?? "None in 48 h",
            detail: window.map { "\($0.hours.count) h · \($0.confidence.label) agreement" }
                ?? "Too wet, windy or uncertain",
            hour: window?.hours.lowerBound
        )
        .help("The longest stretch of daylight that most models see dry and calm")
    }

    private func name(_ modelID: String) -> String {
        WeatherModel.named(modelID)?.shortName ?? modelID
    }

    /// The unit is already next to the gap, on the line above.
    private func short(_ value: Double, _ metric: Metric) -> String {
        metric == .temperature ? store.formatter.temperature(value) : store.formatter.compact(value, metric: metric)
    }
}

/// "±1.1° · High agreement"
private struct AgreementPill: View {
    let summary: ConsensusSummary
    let formatter: UnitFormatter

    var body: some View {
        HStack(spacing: 5) {
            if let confidence = summary.confidence {
                Circle()
                    .fill(Theme.color(for: confidence, scheme: .light))
                    .frame(width: 7, height: 7)
            }
            Text(text)
                .font(.system(size: 11.5, weight: .semibold))
                .monospacedDigit()
        }
        // Always dark on white, whatever the theme: it sits on the blue of the card.
        .foregroundStyle(Color(hex: 0x0B2A66))
        .padding(.horizontal, 9)
        .padding(.vertical, 4.5)
        .background(Capsule().fill(Color.white.opacity(0.94)))
        .help("± is half the gap between the coldest and the warmest model")
    }

    private var text: String {
        guard let temperature = summary.temperature, let confidence = summary.confidence else {
            return "One model, nothing to compare"
        }
        return "\(formatter.halfSpread(temperature)) · \(confidence.label) agreement"
    }
}

/// A finding about the next 48 hours. Clicking it selects its hour in the chart and the matrix.
private struct InsightPill: View {
    @ObservedObject var scrubber: Scrubber
    let title: String
    let symbol: String
    let value: String
    let detail: String
    /// Nil when there is nothing to jump to.
    let hour: Int?

    @State private var isHovered = false

    var body: some View {
        Button {
            if let hour { scrubber.togglePin(hour) }
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 4) {
                    Image(systemName: symbol).font(.system(size: 9, weight: .bold))
                    Text(title).textCase(.uppercase).font(.system(size: 9.5, weight: .bold)).tracking(0.5)
                }
                .opacity(0.8)
                Text(value)
                    .font(.system(size: 13, weight: .semibold))
                    .monospacedDigit()
                Text(detail)
                    .font(.system(size: 10.5))
                    .monospacedDigit()
                    .opacity(0.85)
            }
            .lineLimit(1)
            .minimumScaleFactor(0.75)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .background(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(isSelected ? Color.white.opacity(0.3) : Color.black.opacity(isHovered ? 0.26 : 0.16))
            )
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(Color.white.opacity(isSelected ? 0.9 : 0), lineWidth: 1)
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        // Not disabled, which would fade words that still have something to say.
        .allowsHitTesting(hour != nil)
        .onHover { isHovered = $0 && hour != nil }
        .accessibilityLabel("\(title): \(value), \(detail)")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    private var isSelected: Bool {
        hour != nil && scrubber.pinned == hour
    }
}
