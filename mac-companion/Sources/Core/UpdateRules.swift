// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// What the app checks before it replaces itself.
enum UpdateRules {
    static let bundleID = "io.github.brunoalumn.skysplit.mac"

    /// Signed with a Developer ID certificate of the team that makes Skysplit, whatever GitHub says about the file.
    static let signingRequirement = """
        anchor apple generic and identifier "\(bundleID)" \
        and certificate 1[field.1.2.840.113635.100.6.2.6] exists \
        and certificate leaf[field.1.2.840.113635.100.6.1.13] exists \
        and certificate leaf[subject.OU] = "22R95V8NA5"
        """

    /// Where the new app goes: in place of the one that is running, unless macOS runs it from a hidden read-only copy
    /// (what it does with an app opened from the Downloads folder), or from a disk image. Then it goes to
    /// Applications, where it can be updated from then on.
    static func destination(for running: URL, isWritable: (URL) -> Bool) -> URL {
        let isTranslocated = running.pathComponents.contains("AppTranslocation")
        if !isTranslocated, isWritable(running.deletingLastPathComponent()) { return running }
        return URL(fileURLWithPath: "/Applications/SkysplitBar.app", isDirectory: true)
    }

    /// - Parameters:
    ///   - info: `Info.plist` of the app that was downloaded.
    ///   - system: version of macOS.
    /// - Returns: why it can't be installed, or nil.
    static func problem(
        with info: [String: Any],
        release: AppRelease,
        current: String,
        system: OperatingSystemVersion
    ) -> UpdateFailure? {
        guard
            info["CFBundleIdentifier"] as? String == bundleID,
            let version = (info["CFBundleShortVersionString"] as? String).flatMap(SemanticVersion.init),
            version == SemanticVersion(release.version),
            let current = SemanticVersion(current), version > current
        else { return .invalidApp }
        if let needed = (info["LSMinimumSystemVersion"] as? String).flatMap(SemanticVersion.init),
           needed > SemanticVersion(major: system.majorVersion, minor: system.minorVersion, patch: system.patchVersion) {
            return .needsNewerSystem("\(needed.major).\(needed.minor)")
        }
        return nil
    }
}

enum UpdateFailure: Error, Equatable {
    case download
    /// Not what we signed, or not the version that was announced.
    case invalidApp
    case needsNewerSystem(String)
    case notWritable

    var message: String {
        switch self {
        case .download: return "Couldn't download the update. Check your connection."
        case .invalidApp: return "The update couldn't be verified, so it wasn't installed."
        case let .needsNewerSystem(version): return "This update needs macOS \(version) or later."
        case .notWritable: return "Skysplit isn't allowed to replace itself in its folder."
        }
    }
}
