package com.alfredo.atlas.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReleaseParserTest {

    @Test
    fun parsesLatestReleaseAndSelectsApkAsset() {
        val sampleJson = """
            {
              "url": "https://api.github.com/repos/Fred-22-glitch/atlas/releases/12345",
              "tag_name": "v0.2.0",
              "name": "Atlas 0.2.0",
              "body": "Melhorias no motor de cutucadas e voz offline.",
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://github.com/Fred-22-glitch/atlas/releases/download/v0.2.0/checksums.txt"
                },
                {
                  "name": "atlas-v0.2.0-arm64.apk",
                  "browser_download_url": "https://github.com/Fred-22-glitch/atlas/releases/download/v0.2.0/atlas-v0.2.0-arm64.apk"
                }
              ]
            }
        """.trimIndent()

        val release = GitHubReleaseParser.parseLatestRelease(sampleJson)

        assertNotNull(release)
        assertEquals("v0.2.0", release?.tagName)
        assertEquals("0.2.0", release?.versionName)
        assertEquals("atlas-v0.2.0-arm64.apk", release?.apkAssetName)
        assertEquals(
            "https://github.com/Fred-22-glitch/atlas/releases/download/v0.2.0/atlas-v0.2.0-arm64.apk",
            release?.apkDownloadUrl
        )
        assertEquals("Melhorias no motor de cutucadas e voz offline.", release?.releaseNotes)
    }

    @Test
    fun rejectsUntrustedDownloadUrlsAndMissingApkAssets() {
        val untrustedJson = """
            {
              "tag_name": "v0.3.0",
              "assets": [
                {
                  "name": "atlas.apk",
                  "browser_download_url": "http://malicious.example.com/atlas.apk"
                }
              ]
            }
        """.trimIndent()
        assertNull(GitHubReleaseParser.parseLatestRelease(untrustedJson))

        val noApkJson = """
            {
              "tag_name": "v0.3.0",
              "assets": [
                {
                  "name": "notes.txt",
                  "browser_download_url": "https://github.com/Fred-22-glitch/atlas/releases/download/v0.3.0/notes.txt"
                }
              ]
            }
        """.trimIndent()
        assertNull(GitHubReleaseParser.parseLatestRelease(noApkJson))
    }

    @Test
    fun comparesSemanticVersionsAccurately() {
        assertTrue(GitHubReleaseParser.isRemoteVersionNewer("0.1.0", "v0.2.0"))
        assertTrue(GitHubReleaseParser.isRemoteVersionNewer("0.9.0", "0.10.0"))
        assertTrue(GitHubReleaseParser.isRemoteVersionNewer("0.1.0", "1.0.0"))
        assertFalse(GitHubReleaseParser.isRemoteVersionNewer("0.1.0", "v0.1.0"))
        assertFalse(GitHubReleaseParser.isRemoteVersionNewer("1.2.0", "1.1.9"))
    }

    @Test
    fun validatesRepositorySlugs() {
        assertTrue(GitHubReleaseParser.isValidRepositorySlug("Fred-22-glitch/atlas"))
        assertTrue(GitHubReleaseParser.isValidRepositorySlug("user.name/my_repo-1"))
        assertFalse(GitHubReleaseParser.isValidRepositorySlug("apenas-usuario"))
        assertFalse(GitHubReleaseParser.isValidRepositorySlug("a/b/c"))
        assertFalse(GitHubReleaseParser.isValidRepositorySlug("invalid repo/atlas"))
    }

    @Test
    fun extractsTagFromRedirectAndParsesExpandedAssetsHtmlWithoutApi() {
        val tag = GitHubReleaseParser.extractTagFromRedirectUrl(
            "https://github.com/Fred-22-glitch/atlas/releases/tag/v1.0.0"
        )
        assertEquals("v1.0.0", tag)

        val html = """
            <ul>
              <li><a href="/Fred-22-glitch/atlas/releases/download/v1.0.0/checksums.txt">checksums.txt</a></li>
              <li><a href="/Fred-22-glitch/atlas/releases/download/v1.0.0/atlas-v1.0.0-arm64.apk">atlas-v1.0.0-arm64.apk</a></li>
            </ul>
        """.trimIndent()

        val release = GitHubReleaseParser.parseExpandedAssetsHtml("v1.0.0", html)
        assertNotNull(release)
        assertEquals("1.0.0", release?.versionName)
        assertEquals("atlas-v1.0.0-arm64.apk", release?.apkAssetName)
        assertEquals(
            "https://github.com/Fred-22-glitch/atlas/releases/download/v1.0.0/atlas-v1.0.0-arm64.apk",
            release?.apkDownloadUrl
        )
    }
}
