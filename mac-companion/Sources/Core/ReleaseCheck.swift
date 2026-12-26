// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// "1.3.0", as in `CFBundleShortVersionString` and in the names of releases.
struct SemanticVersion: Comparable, Hashable, Sendable, CustomStringConvertible {
    let major: Int
    let minor: Int
    let patch: Int
    /// "beta.2" in "1.3.0-beta.2". A version that has one comes before the same version without it.
    let prerelease: [String]

    init(major: Int, minor: Int = 0, patch: Int = 0, prerelease: [String] = []) {
        self.major = major
        self.minor = minor
        self.patch = patch
        self.prerelease = prerelease
    }

    /// Accepts "1.3", "v1.3.0", "skysplit-1.3.0" and "1.3.0-beta.1+build5". The first number found is the major one.
    init?(_ text: String) {
        guard let start = text.firstIndex(where: Self.isDigit) else { return nil }
        // Build metadata doesn't take part in comparisons.
        let withoutBuild = text[start...].split(separator: "+", maxSplits: 1, omittingEmptySubsequences: false)[0]
        let parts = withoutBuild.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false)
        let numbers = parts[0].split(separator: ".", omittingEmptySubsequences: false)
        guard (1...3).contains(numbers.count) else { return nil }
        var values: [Int] = []
        for number in numbers {
            guard !number.isEmpty, number.allSatisfy(Self.isDigit), let value = Int(number) else { return nil }
            values.append(value)
        }
        major = values[0]
        minor = values.count > 1 ? values[1] : 0
        patch = values.count > 2 ? values[2] : 0
        prerelease = parts.count > 1 ? parts[1].split(separator: ".").map(String.init) : []
    }

    private static func isDigit(_ character: Character) -> Bool {
        character.isASCII && character.isNumber
    }

    var description: String {
        let numbers = "\(major).\(minor).\(patch)"
        return prerelease.isEmpty ? numbers : numbers + "-" + prerelease.joined(separator: ".")
    }

    static func < (lhs: SemanticVersion, rhs: SemanticVersion) -> Bool {
        if lhs.major != rhs.major { return lhs.major < rhs.major }
        if lhs.minor != rhs.minor { return lhs.minor < rhs.minor }
        if lhs.patch != rhs.patch { return lhs.patch < rhs.patch }
        if lhs.prerelease.isEmpty || rhs.prerelease.isEmpty {
            return !lhs.prerelease.isEmpty && rhs.prerelease.isEmpty
        }
        for (left, right) in zip(lhs.prerelease, rhs.prerelease) where left != right {
            // Numbers are compared as numbers, and come before words.
            switch (Int(left), Int(right)) {
            case let (first?, second?): return first < second
            case (_?, nil): return true
            case (nil, _?): return false
            case (nil, nil): return left < right
            }
        }
        return lhs.prerelease.count < rhs.prerelease.count
    }
}

/// A build of the Mac app that can be downloaded from GitHub.
struct AppRelease: Codable, Equatable, Sendable {
    /// "1.3.0"
    let version: String
    /// The zip of the app.
    let downloadURL: URL
    /// The page of the release, with what changed.
    let pageURL: URL?
}

enum ReleaseCheck {
    static let latestReleaseURL = URL(string: "https://api.github.com/repos/Bruno-Alumn/Skysplit/releases/latest")!
    /// GitHub is not asked more often than that, unless the user does.
    static let interval: TimeInterval = 12 * 3600

    private static let assetPrefix = "SkysplitBar-macos-v"
    private static let assetSuffix = ".zip"

    private struct Response: Decodable {
        struct Asset: Decodable {
            let name: String
            let url: String?

            enum CodingKeys: String, CodingKey {
                case name
                case url = "browser_download_url"
            }
        }

        let tagName: String?
        let pageURL: String?
        let isDraft: Bool?
        let assets: [Asset]?

        enum CodingKeys: String, CodingKey {
            case tagName = "tag_name"
            case pageURL = "html_url"
            case isDraft = "draft"
            case assets
        }
    }

    /// The Mac app of the latest release. Releases are shared with the Android app, so one of them may have nothing
    /// for the Mac.
    ///
    /// The version is the one in the name of the zip, `SkysplitBar-macos-v1.3.0.zip`, or the tag of the release when
    /// that name has none.
    ///
    /// - Returns: nil when the release has no zip of the Mac app.
    static func latestRelease(from data: Data) throws -> AppRelease? {
        let response = try JSONDecoder().decode(Response.self, from: data)
        if response.isDraft == true { return nil }
        let candidates: [(version: SemanticVersion, url: URL)] = (response.assets ?? []).compactMap { asset in
            guard
                asset.name.hasPrefix(assetPrefix), asset.name.hasSuffix(assetSuffix),
                let url = asset.url.flatMap(URL.init(string:)),
                NetworkSecurity.isAllowedURL(url, policy: .githubUpdates)
            else { return nil }
            let name = asset.name.dropFirst(assetPrefix.count).dropLast(assetSuffix.count)
            guard let version = SemanticVersion(String(name)) ?? response.tagName.flatMap(SemanticVersion.init) else {
                return nil
            }
            return (version, url)
        }
        guard let newest = candidates.max(by: { $0.version < $1.version }) else { return nil }
        return AppRelease(
            version: newest.version.description,
            downloadURL: newest.url,
            pageURL: response.pageURL.flatMap(URL.init(string:)).flatMap {
                NetworkSecurity.isAllowedURL($0, policy: .githubReleasePage) ? $0 : nil
            }
        )
    }

    /// - Parameter current: `CFBundleShortVersionString` of the running app.
    static func isNewer(_ release: AppRelease, than current: String) -> Bool {
        guard let latest = SemanticVersion(release.version), let current = SemanticVersion(current) else { return false }
        return latest > current
    }

    /// Whether it's time to ask GitHub again by itself.
    static func isDue(lastCheck: Date?, now: Date) -> Bool {
        guard let lastCheck else { return true }
        let elapsed = now.timeIntervalSince(lastCheck)
        // A check made in the future means the clock was changed.
        return elapsed < 0 || elapsed >= interval
    }
}
