package io.github.brunoalumn.skysplit.core.updater

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * Lenient semantic version supporting tags such as `2.0.0`, `v2.1.0`, `skysplit-v2.1`,
 * `2.0.0-beta.1`, `2.0.0-rc2`, `2.0.0-debug`, and `2.0.0+build5`.
 */
data class SemanticVersion(
    val numbers: List<Int>,
    val preRelease: PreRelease? = null,
) : Comparable<SemanticVersion> {

    data class PreRelease(
        val stage: Int,
        val number: Int,
    ) : Comparable<PreRelease> {
        override fun compareTo(other: PreRelease): Int {
            val stageDiff = stage.compareTo(other.stage)
            return if (stageDiff != 0) stageDiff else number.compareTo(other.number)
        }
    }

    val normalizedString: String
        get() {
            val major = numbers.getOrElse(0) { 0 }
            val minor = numbers.getOrElse(1) { 0 }
            val patch = numbers.getOrElse(2) { 0 }
            val base = "$major.$minor.$patch"
            val pre = preRelease ?: return base
            val stageName = PRE_RELEASE_STAGES.getOrElse(pre.stage) { "pre" }
            return if (pre.number > 0) "$base-$stageName.${pre.number}" else "$base-$stageName"
        }

    override fun compareTo(other: SemanticVersion): Int {
        val maxLen = maxOf(numbers.size, other.numbers.size)
        for (i in 0 until maxLen) {
            val diff = numbers.getOrElse(i) { 0 }.compareTo(other.numbers.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return when {
            preRelease == null && other.preRelease == null -> 0
            // Stable release is always newer than a pre-release of the same version.
            preRelease == null -> 1
            other.preRelease == null -> -1
            else -> preRelease.compareTo(other.preRelease)
        }
    }

    companion object {
        private val VERSION_REGEX = Regex("""(?<![\d.])\d+(?:\.\d+)*""")
        private val PRE_RELEASE_REGEX = Regex("""^[-_.+]?(alpha|beta|pre|rc)[-_.]?(\d*)""", RegexOption.IGNORE_CASE)
        private val PRE_RELEASE_STAGES = arrayOf("alpha", "beta", "pre", "rc")

        fun parseOrNull(value: String): SemanticVersion? {
            val match = VERSION_REGEX.find(value) ?: return null
            val parts = match.value.split('.')
            val numbers = ArrayList<Int>(parts.size)
            for (part in parts) {
                val n = part.toIntOrNull() ?: return null
                numbers.add(n)
            }
            val trailing = value.substring(match.range.last + 1)
            val pre = PRE_RELEASE_REGEX.find(trailing)?.let { preMatch ->
                val stage = PRE_RELEASE_STAGES.indexOf(preMatch.groupValues[1].lowercase(Locale.ROOT))
                val num = preMatch.groupValues[2].toIntOrNull() ?: 0
                PreRelease(stage = stage, number = num)
            }
            return SemanticVersion(numbers = numbers, preRelease = pre)
        }
    }
}

/**
 * A downloadable release file attached to a GitHub release.
 */
data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long = 0L,
    val digest: String? = null,
) {
    /** Canonical Android ABI detected from [name], or null if universal/unspecified. */
    val abi: String?
        get() {
            val normalized = name.lowercase(Locale.ROOT).replace('_', '-')
            return when {
                "arm64" in normalized -> "arm64-v8a"
                "armeabi" in normalized || "armv7" in normalized -> "armeabi-v7a"
                // Must be checked before x86.
                "x86-64" in normalized || "x64" in normalized -> "x86_64"
                "x86" in normalized -> "x86"
                else -> null
            }
        }

    /** Validated 64-char lowercase SHA-256 hex digest extracted from `sha256:...`, or null. */
    val sha256Hex: String?
        get() = ReleaseCheck.extractSha256(digest)
}

/**
 * Parsed representation of a GitHub `/releases/latest` response.
 */
data class ParsedRelease(
    val tagName: String,
    val version: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val isDraft: Boolean = false,
    val isPrerelease: Boolean = false,
    val assets: List<ReleaseAsset> = emptyList(),
)

/**
 * Pure parser, version comparator, ABI selector, and SHA-256 extractor for GitHub OTA updates.
 */
object ReleaseCheck {
    const val DEFAULT_CHECK_INTERVAL_MILLIS: Long = 12L * 3_600_000L
    const val DEFAULT_RELEASE_PREFIX: String = "skysplit"

    private val EXCLUDED_VARIANTS = arrayOf("freenet", "debug", "unsigned")
    private val SHA256_REGEX = Regex("""^sha256:([0-9a-fA-F]{64})$""")

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    @Serializable
    private data class GithubReleaseDto(
        @SerialName("tag_name") val tagName: String = "",
        @SerialName("body") val body: String? = null,
        @SerialName("html_url") val htmlUrl: String = "",
        @SerialName("draft") val draft: Boolean = false,
        @SerialName("prerelease") val prerelease: Boolean = false,
        @SerialName("assets") val assets: List<GithubAssetDto> = emptyList(),
    )

    @Serializable
    private data class GithubAssetDto(
        @SerialName("name") val name: String? = null,
        @SerialName("browser_download_url") val downloadUrl: String = "",
        @SerialName("size") val size: Long = 0L,
        @SerialName("digest") val digest: String? = null,
    )

    /**
     * Parses a GitHub `/releases/latest` JSON payload. Returns null for drafts, missing tags,
     * or invalid JSON.
     */
    fun parseLatestRelease(jsonText: String): ParsedRelease? {
        val dto = runCatching { json.decodeFromString(GithubReleaseDto.serializer(), jsonText) }.getOrNull()
            ?: return null
        if (dto.draft || dto.tagName.isBlank()) return null

        val parsedVersion = SemanticVersion.parseOrNull(dto.tagName)?.normalizedString
            ?: dto.tagName.trim().removePrefix("v").removePrefix("V")
        val safeHtmlUrl = dto.htmlUrl.trim().takeIf { it.startsWith("https://", ignoreCase = true) }.orEmpty()
        val assets = dto.assets.mapNotNull { asset ->
            val url = asset.downloadUrl.trim()
            if (url.isEmpty()) return@mapNotNull null
            val name = asset.name?.takeIf { it.isNotBlank() } ?: url.substringAfterLast('/')
            ReleaseAsset(
                name = name,
                downloadUrl = url,
                sizeBytes = asset.size.coerceAtLeast(0L),
                digest = asset.digest?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
        return ParsedRelease(
            tagName = dto.tagName.trim(),
            version = parsedVersion,
            releaseNotes = dto.body.orEmpty().trim(),
            htmlUrl = safeHtmlUrl,
            isDraft = dto.draft,
            isPrerelease = dto.prerelease,
            assets = assets,
        )
    }

    /**
     * Returns true strictly when [latest] is a valid semantic version newer than [current].
     */
    fun isNewer(current: String, latest: String): Boolean {
        val currentVer = SemanticVersion.parseOrNull(current) ?: return false
        val latestVer = SemanticVersion.parseOrNull(latest) ?: return false
        return latestVer > currentVer
    }

    /**
     * Picks the best HTTPS `.apk` asset for [supportedAbis], skipping `freenet`/`debug`/`unsigned`.
     *
     * Preference order (checking [prefix]-prefixed assets first, then fallback to other APKs):
     * 1. First matching ABI in [supportedAbis] order (`arm64-v8a` -> `armeabi-v7a` -> `x86_64` -> `x86`)
     * 2. Universal APK (`universal` in filename)
     * 3. Generic APK with no ABI token in filename
     */
    fun selectBestApk(
        release: ParsedRelease,
        supportedAbis: List<String>,
        prefix: String = DEFAULT_RELEASE_PREFIX,
    ): ReleaseAsset? {
        val apks = release.assets.filter { asset ->
            asset.downloadUrl.startsWith("https://", ignoreCase = true) &&
                asset.name.endsWith(".apk", ignoreCase = true) &&
                EXCLUDED_VARIANTS.none { excluded -> asset.name.contains(excluded, ignoreCase = true) }
        }
        if (apks.isEmpty()) return null

        val (official, others) = apks.partition { it.name.startsWith(prefix, ignoreCase = true) }
        return pickFromCandidates(official, supportedAbis) ?: pickFromCandidates(others, supportedAbis)
    }

    /**
     * Extracts and validates a 64-hex-character lowercase SHA-256 digest from a GitHub asset
     * `digest` field (`"sha256:..."`). Returns null if missing or malformed.
     */
    fun extractSha256(digest: String?): String? {
        if (digest.isNullOrBlank()) return null
        val match = SHA256_REGEX.matchEntire(digest.trim()) ?: return null
        return match.groupValues[1].lowercase(Locale.ROOT)
    }

    /**
     * Returns true when an automatic update check is due based on [lastCheckedMillis] and [nowMillis].
     */
    fun isCheckDue(
        lastCheckedMillis: Long?,
        nowMillis: Long,
        intervalMillis: Long = DEFAULT_CHECK_INTERVAL_MILLIS,
    ): Boolean {
        if (lastCheckedMillis == null) return true
        if (lastCheckedMillis > nowMillis) return true
        val elapsed = nowMillis - lastCheckedMillis
        return elapsed < 0L || elapsed >= intervalMillis
    }

    private fun pickFromCandidates(apks: List<ReleaseAsset>, supportedAbis: List<String>): ReleaseAsset? {
        if (apks.isEmpty()) return null
        for (rawAbi in supportedAbis) {
            val normalizedAbi = normalizeAbi(rawAbi)
            val match = apks.firstOrNull { it.abi == normalizedAbi }
            if (match != null) return match
        }
        return apks.firstOrNull { it.name.contains("universal", ignoreCase = true) }
            ?: apks.firstOrNull { it.abi == null }
    }

    private fun normalizeAbi(abi: String): String {
        val lower = abi.trim().lowercase(Locale.ROOT).replace('_', '-')
        return when {
            lower == "arm64-v8a" || lower == "arm64" -> "arm64-v8a"
            lower == "armeabi-v7a" || lower == "armeabi" || lower == "armv7" -> "armeabi-v7a"
            lower == "x86-64" || lower == "x64" -> "x86_64"
            lower == "x86" -> "x86"
            else -> abi.trim().lowercase(Locale.ROOT)
        }
    }
}
