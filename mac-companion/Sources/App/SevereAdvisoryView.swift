// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Calm minimalist severe-weather advisory strip matching Android's `SevereAdvisoryStrip`.
/// Displays official regional meteorological warnings and/or extreme 24h consensus advisories
/// with hairline borders, subtle semantic tinting, tap-to-expand details, and peak-hour jump.
struct SevereAdvisoryStrip: View {
    let advisories: [WeatherAdvisory]
    let timeLabels: TimeLabels
    let onJumpToHour: (Int) -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var isExpanded = false
    @State private var isHovered = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    private var effectiveReduceTransparency: Bool {
        displayAccessibility?.reduceTransparency ?? reduceTransparency
    }

    var body: some View {
        if let primary = advisories.first {
            let accent = accentColor(for: primary.severity)
            let extraCount = max(advisories.count - 1, 0)
            let fillOpacity: Double = {
                if isHovered { return scheme == .dark ? 0.20 : 0.12 }
                return scheme == .dark ? 0.14 : 0.08
            }()
            let borderOpacity: Double = effectiveContrast == .increased ? 0.72 : (scheme == .dark ? 0.40 : 0.28)
            let borderWidth: CGFloat = effectiveContrast == .increased ? 1.0 : 0.6

            VStack(alignment: .leading, spacing: 0) {
                Button {
                    isExpanded.toggle()
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .font(.system(size: 11.5, weight: .semibold))
                            .foregroundStyle(accent)
                            .accessibilityHidden(true)

                        VStack(alignment: .leading, spacing: 2) {
                            HStack(spacing: 5) {
                                Text(primary.title)
                                    .font(.system(size: 11.5, weight: .semibold))
                                    .foregroundStyle(.primary)
                                    .lineLimit(1)

                                sourceTag(
                                    primary.isOfficial ? primary.source : "Consensus",
                                    accent: accent
                                )

                                if extraCount > 0 {
                                    Text("+\(extraCount)")
                                        .font(.system(size: 10, weight: .semibold))
                                        .monospacedDigit()
                                        .foregroundStyle(accent)
                                }
                            }
                            Text(primary.summary)
                                .font(.system(size: 10.5))
                                .monospacedDigit()
                                .foregroundStyle(.secondary)
                                .lineLimit(isExpanded ? 3 : 1)
                        }
                        Spacer(minLength: 4)
                        Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                            .font(.system(size: 9.5, weight: .semibold))
                            .foregroundStyle(accent)
                            .accessibilityHidden(true)
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 8)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .onHover { isHovered = $0 }
                .accessibilityLabel(accessibilityLabel(primary: primary, extraCount: extraCount))
                .accessibilityValue(isExpanded ? "Expanded" : "Collapsed")
                .accessibilityHint(isExpanded ? "Click to collapse advisories" : "Click to expand advisories")
                .accessibilityAddTraits(.isHeader)

                if isExpanded {
                    VStack(alignment: .leading, spacing: 8) {
                        Rectangle()
                            .fill(accent.opacity(0.22))
                            .frame(height: 0.5)

                        ForEach(Array(advisories.enumerated()), id: \.element.id) { index, advisory in
                            if index > 0 {
                                Rectangle()
                                    .fill(Theme.border(scheme, contrast: effectiveContrast))
                                    .frame(height: 0.5)
                            }
                            detailRow(advisory: advisory, showHeader: index > 0)
                        }
                    }
                    .padding(.horizontal, 10)
                    .padding(.bottom, 9)
                }
            }
            .background(
                ZStack {
                    if effectiveReduceTransparency {
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(Theme.cardFill(scheme, reduceTransparency: true))
                    }
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(accent.opacity(fillOpacity))
                }
            )
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(accent.opacity(borderOpacity), lineWidth: borderWidth)
            )
        }
    }

    private func detailRow(advisory: WeatherAdvisory, showHeader: Bool) -> some View {
        let accent = accentColor(for: advisory.severity)
        return VStack(alignment: .leading, spacing: 4) {
            if showHeader {
                HStack(spacing: 5) {
                    Text(advisory.title)
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    sourceTag(advisory.isOfficial ? advisory.source : "Consensus", accent: accent)
                }
                Text(advisory.summary)
                    .font(.system(size: 10))
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if let desc = advisory.description, !desc.isEmpty {
                Text(desc)
                    .font(.system(size: 10.5))
                    .foregroundStyle(.secondary)
                    .lineLimit(4)
                    .fixedSize(horizontal: false, vertical: true)
            }
            HStack(alignment: .center) {
                if let expires = advisory.expires {
                    Text("Until \(timeLabels.dayTime(expires))")
                        .font(.system(size: 10))
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                }
                Spacer(minLength: 4)
                if let peakIdx = advisory.peakHourIndex {
                    Button {
                        onJumpToHour(peakIdx)
                    } label: {
                        Text("Inspect hour")
                            .font(.system(size: 10.5, weight: .semibold))
                            .foregroundStyle(accent)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Inspect peak hour for \(advisory.title)")
                    .accessibilityHint("Jump to this hour in the forecast chart")
                }
            }
        }
    }

    private func sourceTag(_ text: String, accent: Color) -> some View {
        Text(text.uppercased())
            .font(.system(size: 8.5, weight: .semibold))
            .tracking(0.4)
            .foregroundStyle(accent)
            .padding(.horizontal, 5)
            .padding(.vertical, 1.5)
            .background(Capsule().fill(accent.opacity(0.16)))
    }

    private func accentColor(for severity: WeatherAdvisorySeverity) -> Color {
        switch severity {
        case .extreme: return Theme.color(for: .low, scheme: scheme)
        case .severe, .moderate: return Theme.color(for: .medium, scheme: scheme)
        }
    }

    private func accessibilityLabel(primary: WeatherAdvisory, extraCount: Int) -> String {
        var text = primary.isOfficial
            ? "Official warning from \(primary.source). \(primary.title). \(primary.summary)"
            : "Severe weather advisory. \(primary.title). \(primary.summary)"
        if extraCount > 0 {
            text += ". Plus \(UnitFormatter.plural(extraCount, "more advisory", "more advisories"))"
        }
        return text
    }
}
