package io.github.brunoalumn.skysplit.core.updater

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReleaseCheckTest {
    private val sampleDigest = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"

    private val latestReleaseJson = """
        {
          "tag_name": "v2.1.0",
          "body": "Bug fixes and Liquid Glass polish.",
          "html_url": "https://github.com/Bruno-Alumn/Skysplit/releases/tag/v2.1.0",
          "draft": false,
          "prerelease": false,
          "assets": [
            {
              "name": "skysplit-arm64-v8a-debug-v2.1.0.apk",
              "browser_download_url": "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1.0/skysplit-arm64-v8a-debug-v2.1.0.apk",
              "size": 1000
            },
            {
              "name": "skysplit-arm64-v8a-freenet-v2.1.0.apk",
              "browser_download_url": "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1.0/skysplit-arm64-v8a-freenet-v2.1.0.apk",
              "size": 1000
            },
            {
              "name": "skysplit-arm64-v8a-unsigned-v2.1.0.apk",
              "browser_download_url": "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1.0/skysplit-arm64-v8a-unsigned-v2.1.0.apk",
              "size": 1000
            },
            {
              "name": "skysplit-arm64-v8a-v2.1.0.apk",
              "browser_download_url": "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1.0/skysplit-arm64-v8a-v2.1.0.apk",
              "size": 5200000,
              "digest": "sha256:${sampleDigest.uppercase()}"
            },
            {
              "name": "skysplit-armeabi-v7a-v2.1.0.apk",
              "browser_download_url": "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1.0/skysplit-armeabi-v7a-v2.1.0.apk",
              "size": 4900000
            },
            {
              "name": "skysplit-x86_64-v2.1.0.apk",
              "browser_download_url": "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1.0/skysplit-x86_64-v2.1.0.apk",
              "size": 5300000
            },
            {
              "name": "skysplit-x86-v2.1.0.apk",
              "browser_download_url": "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1.0/skysplit-x86-v2.1.0.apk",
              "size": 5100000
            },
            {
              "name": "skysplit-universal-v2.1.0.apk",
              "browser_download_url": "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1.0/skysplit-universal-v2.1.0.apk",
              "size": 9800000
            },
            {
              "name": "SkysplitBar-macos-v2.1.0.zip",
              "browser_download_url": "https://github.com/Bruno-Alumn/Skysplit/releases/download/v2.1.0/SkysplitBar-macos-v2.1.0.zip",
              "size": 3000000
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `parses latest release JSON, extracts sha256 digest, and ignores drafts`() {
        val release = ReleaseCheck.parseLatestRelease(latestReleaseJson)
        assertNotNull(release)
        assertEquals("v2.1.0", release!!.tagName)
        assertEquals("2.1.0", release.version)
        assertEquals("Bug fixes and Liquid Glass polish.", release.releaseNotes)
        assertEquals("https://github.com/Bruno-Alumn/Skysplit/releases/tag/v2.1.0", release.htmlUrl)

        val arm64 = ReleaseCheck.selectBestApk(release, listOf("arm64-v8a", "armeabi-v7a"))
        assertNotNull(arm64)
        assertEquals("skysplit-arm64-v8a-v2.1.0.apk", arm64!!.name)
        assertEquals(sampleDigest, arm64.sha256Hex)

        // Draft releases return null
        val draftJson = """{"tag_name": "v2.2.0", "draft": true, "html_url": "https://github.com/x"}"""
        assertNull(ReleaseCheck.parseLatestRelease(draftJson))
    }

    @Test
    fun `selectBestApk follows ABI preference order and skips freenet debug unsigned`() {
        val release = ReleaseCheck.parseLatestRelease(latestReleaseJson)!!

        assertEquals(
            "skysplit-armeabi-v7a-v2.1.0.apk",
            ReleaseCheck.selectBestApk(release, listOf("armeabi-v7a"))?.name,
        )
        assertEquals(
            "skysplit-x86_64-v2.1.0.apk",
            ReleaseCheck.selectBestApk(release, listOf("x86_64", "x86"))?.name,
        )
        assertEquals(
            "skysplit-x86-v2.1.0.apk",
            ReleaseCheck.selectBestApk(release, listOf("x86"))?.name,
        )
        assertEquals(
            "skysplit-universal-v2.1.0.apk",
            ReleaseCheck.selectBestApk(release, listOf("riscv64"))?.name,
        )

        // Only excluded variants -> null
        val onlyExcluded = ParsedRelease(
            tagName = "v2.1.0",
            version = "2.1.0",
            releaseNotes = "",
            htmlUrl = "https://github.com/Bruno-Alumn/Skysplit/releases/tag/v2.1.0",
            assets = listOf(
                ReleaseAsset("skysplit-arm64-v8a-debug.apk", "https://example.com/a.apk"),
                ReleaseAsset("skysplit-arm64-v8a-freenet.apk", "https://example.com/b.apk"),
                ReleaseAsset("skysplit-arm64-v8a-unsigned.apk", "https://example.com/c.apk"),
                ReleaseAsset("skysplit-arm64-v8a-v2.1.0.apk", "http://insecure.example.com/d.apk"),
            ),
        )
        assertNull(ReleaseCheck.selectBestApk(onlyExcluded, listOf("arm64-v8a")))
    }

    @Test
    fun `semver comparison handles stable, prerelease, debug suffix, and malformed strings`() {
        assertTrue(ReleaseCheck.isNewer("2.0.0", "v2.0.1"))
        assertTrue(ReleaseCheck.isNewer("2.0.0-beta.1", "2.0.0"))
        assertTrue(ReleaseCheck.isNewer("2.0.0-alpha.2", "2.0.0-beta.1"))
        assertTrue(ReleaseCheck.isNewer("2.0.0-beta.2", "2.0.0-beta.10"))
        assertTrue(ReleaseCheck.isNewer("2.0.0-debug", "v2.1.0"))

        assertFalse(ReleaseCheck.isNewer("2.0.0-debug", "v2.0.0"))
        assertFalse(ReleaseCheck.isNewer("2.1.0", "v2.1"))
        assertFalse(ReleaseCheck.isNewer("2.1.0", "2.0.9"))
        assertFalse(ReleaseCheck.isNewer("2.0.0", "2.0.0-rc.1"))
        assertFalse(ReleaseCheck.isNewer("invalid", "2.0.0"))
    }

    @Test
    fun `extractSha256 validates format and isCheckDue honors interval and clock skew`() {
        assertEquals(sampleDigest, ReleaseCheck.extractSha256("sha256:$sampleDigest"))
        assertNull(ReleaseCheck.extractSha256("md5:$sampleDigest"))
        assertNull(ReleaseCheck.extractSha256("sha256:short"))
        assertNull(ReleaseCheck.extractSha256(null))

        val now = 1_797_940_800_000L
        assertTrue(ReleaseCheck.isCheckDue(null, now))
        assertFalse(ReleaseCheck.isCheckDue(now - 6 * 3_600_000L, now))
        assertTrue(ReleaseCheck.isCheckDue(now - 12 * 3_600_000L, now))
        assertTrue(ReleaseCheck.isCheckDue(now + 10_000L, now))
    }
}
