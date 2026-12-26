package com.mastermind.dashboard

import com.mastermind.dashboard.update.UpdateLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateLogicUnitTest {

    @Test
    fun newerVersion_numericComparison() {
        assertTrue(UpdateLogic.isNewerVersion("v1.11", "1.10.0-a"))
        assertTrue(UpdateLogic.isNewerVersion("v1.10.1", "1.10.0-a"))
        assertTrue(UpdateLogic.isNewerVersion("v2.0.0", "1.10.0-a"))
        assertTrue(UpdateLogic.isNewerVersion("v1.10.0", "1.9.9"))
        assertFalse(UpdateLogic.isNewerVersion("v1.10", "1.10.0-a"))
        assertFalse(UpdateLogic.isNewerVersion("v1.10.0-a", "1.10.0-a"))
        assertFalse(UpdateLogic.isNewerVersion("v1.9.9", "1.10.0-a"))
    }

    @Test
    fun sameNumericVersion_suffixOnlyComparedWhenBothPresent() {
        // 双方都有后缀：按自然序比较
        assertTrue(UpdateLogic.isNewerVersion("v1.10.0-b", "1.10.0-a"))
        assertTrue(UpdateLogic.isNewerVersion("v1.10.0-a2", "1.10.0-a1"))
        assertTrue(UpdateLogic.isNewerVersion("v1.10.0-a10", "1.10.0-a9"))
        assertFalse(UpdateLogic.isNewerVersion("v1.10.0-a1", "1.10.0-a1"))
        assertFalse(UpdateLogic.isNewerVersion("v1.10", "1.10.0-a1"))
        assertFalse(UpdateLogic.isNewerVersion("v1.10.0-a", "1.10.0-a1"))
        assertFalse(UpdateLogic.isNewerVersion("v1.10.0-a", "1.10.0-b"))
        // 仅一方带后缀：不触发更新（兼容旧 release v1.10 与当前 1.10.0-a）
        assertFalse(UpdateLogic.isNewerVersion("v1.10.0", "1.10.0-a"))
        assertFalse(UpdateLogic.isNewerVersion("v1.10.0-a", "1.10.0"))
    }

    @Test
    fun parseReleases_extractsApkAssetAndSkipsDraft() {
        val json = """
            [
              {"tag_name":"v1.10.0-b","draft":true,"body":"draft","assets":[{"name":"Mastermind-1.10.0-b-release.apk","browser_download_url":"https://github.com/x/y/releases/download/v1.10.0-b/a.apk","size":123}]},
              {"tag_name":"v1.10.0-a","draft":false,"prerelease":true,"body":"notes","assets":[
                {"name":"checksums.txt","browser_download_url":"https://github.com/x/y/releases/download/v1.10.0-a/checksums.txt","size":10},
                {"name":"Mastermind-1.10.0-a-release.apk","browser_download_url":"https://github.com/x/y/releases/download/v1.10.0-a/Mastermind-1.10.0-a-release.apk","size":2246508}
              ]}
            ]
        """.trimIndent()
        val releases = UpdateLogic.parseReleases(json)
        assertEquals(1, releases.size)
        assertEquals("v1.10.0-a", releases[0].tag)
        val asset = UpdateLogic.pickApkAsset(releases[0])!!
        assertEquals("Mastermind-1.10.0-a-release.apk", asset.name)
        assertEquals(2246508L, asset.size)
    }

    @Test
    fun proxyUrl_prefixesGitHubUrlsOnce() {
        val raw = "https://github.com/BolterHuang/Mastermind/releases/download/v1.10/Mastermind-1.1.0-release.apk"
        assertEquals("https://gh-proxy.com/$raw", UpdateLogic.proxyUrl(raw))
        val proxied = "https://gh-proxy.com/$raw"
        assertEquals(proxied, UpdateLogic.proxyUrl(proxied))
        assertEquals(
            "https://gh-proxy.com/https://api.github.com/repos/BolterHuang/Mastermind/releases?per_page=10",
            UpdateLogic.proxyUrl(UpdateLogic.RELEASES_API),
        )
    }

    @Test
    fun normalizeVersion_trimsLeadingV() {
        assertEquals("1.10.0-a", UpdateLogic.normalizeVersion(" v1.10.0-a "))
        assertEquals("1.10.0-a", UpdateLogic.normalizeVersion("V1.10.0-a"))
    }
}
