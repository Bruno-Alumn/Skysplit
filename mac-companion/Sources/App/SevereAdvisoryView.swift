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

    private var secondaryInk: Color {
        effectiveContrast == .increased ? Color.primary.opacity(0.80) : Color.secondary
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
                                    .truncationMode(.tail)

                                sourceTag(
                                    primary.isOfficial ? primary.source : "Consensus",
                                    accent: accent
                                )
                                .fixedSize()

                                if extraCount > 0 {
                                    Text("+\(extraCount)")
                                        .font(.system(size: 10, weight: .semibold))
                                        .monospacedDigit()
                                        .foregroundStyle(accent)
                                        .fixedSize()
                                }
                            }
                            let split = splitSummaryAndExpiry(primary)
                            HStack(spacing: 4) {
                                Text(UnitFormatter.nonBreakingUnits(split.body))
                                    .font(.system(size: 10.5))
                                    .monospacedDigit()
                                    .foregroundStyle(secondaryInk)
                                    .lineLimit(isExpanded ? 3 : 1)
                                    .truncationMode(.tail)
                                if let expiryToken = split.expiry, !isExpanded {
                                    Text("·")
                                        .font(.system(size: 10.5))
                                        .foregroundStyle(secondaryInk)
                                    Text(UnitFormatter.nonBreakingUnits(expiryToken))
                                        .font(.system(size: 10.5, weight: .medium))
                                        .monospacedDigit()
                                        .foregroundStyle(secondaryInk)
                                        .fixedSize(horizontal: true, vertical: false)
                                        .layoutPriority(1)
                                }
                            }
                        }
                        Spacer(minLength: 4)
                        Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                            .font(.system(size: 9.5, weight: .semibold))
                            .foregroundStyle(accent)
                            .accessibilityHidden(true)
                    }
                    .padding(.horizontal, Theme.cardPadding)
                    .padding(.vertical, 7)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .keyboardFocusRing(cornerRadius: 10)
                .onHover { isHovered = $0 }
                .accessibilityLabel(ChartLayout.severeAdvisorySummary(advisories: advisories, timeLabels: timeLabels))
                .accessibilityValue(isExpanded ? "Expanded" : "Collapsed")
                .accessibilityHint(isExpanded ? "Click to collapse advisories" : "Click to expand advisories")
                .accessibilityAddTraits(.isHeader)

                if isExpanded {
                    VStack(alignment: .leading, spacing: 8) {
                        Rectangle()
                            .fill(accent.opacity(effectiveContrast == .increased ? 0.45 : 0.22))
                            .frame(height: effectiveContrast == .increased ? 1 : 0.5)

                        ForEach(Array(advisories.enumerated()), id: \.element.id) { index, advisory in
                            if index > 0 {
                                Rectangle()
                                    .fill(Theme.border(scheme, contrast: effectiveContrast))
                                    .frame(height: effectiveContrast == .increased ? 1 : 0.5)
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
                        .truncationMode(.tail)
                    sourceTag(advisory.isOfficial ? advisory.source : "Consensus", accent: accent)
                        .fixedSize()
                }
                Text(UnitFormatter.nonBreakingUnits(advisory.summary))
                    .font(.system(size: 10))
                    .monospacedDigit()
                    .foregroundStyle(secondaryInk)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if let desc = advisory.description, !desc.isEmpty {
                Text(UnitFormatter.nonBreakingUnits(desc))
                    .font(.system(size: 10.5))
                    .foregroundStyle(secondaryInk)
                    .lineLimit(4)
                    .fixedSize(horizontal: false, vertical: true)
            }
            HStack(alignment: .center) {
                if let expires = advisory.expires {
                    Text("Until \(timeLabels.dayTime(expires))")
                        .font(.system(size: 10))
                        .monospacedDigit()
                        .foregroundStyle(secondaryInk)
                        .accessibilityLabel("\(advisory.severity.label), until \(timeLabels.dayTime(expires))")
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
                    .keyboardFocusRing(cornerRadius: 4)
                    .accessibilityLabel("Inspect peak hour for \(advisory.title)")
                    .accessibilityHint("Jump to this hour in the forecast chart")
                }
            }
        }
    }

    /// Splits trailing `· Until ...` expiry out of `summary` so the clock token never truncates mid-time.
    private func splitSummaryAndExpiry(_ advisory: WeatherAdvisory) -> (body: String, expiry: String?) {
        if let range = advisory.summary.range(of: " · Until ", options: .backwards) {
            let body = String(advisory.summary[..<range.lowerBound])
            let expiry = "Until " + String(advisory.summary[range.upperBound...])
            return (body, expiry)
        }
        if let expires = advisory.expires, advisory.isOfficial {
            return (advisory.summary, "Until \(timeLabels.time(expires))")
        }
        return (advisory.summary, nil)
    }

    private func sourceTag(_ text: String, accent: Color) -> some View {
        let increased = effectiveContrast == .increased
        return Text(text.uppercased())
            .font(.system(size: 8.5, weight: .semibold))
            .tracking(0.4)
            .foregroundStyle(accent)
            .padding(.horizontal, 5)
            .padding(.vertical, 1.5)
            .background(
                RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                    .fill(accent.opacity(increased ? 0.18 : 0.14))
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                    .strokeBorder(increased ? accent.opacity(0.48) : Color.clear, lineWidth: 0.75)
            )
    }

    private func accentColor(for severity: WeatherAdvisorySeverity) -> Color {
        switch severity {
        case .extreme: return Theme.color(for: .low, scheme: scheme)
        case .severe, .moderate: return Theme.color(for: .medium, scheme: scheme)
        }
    }
}
