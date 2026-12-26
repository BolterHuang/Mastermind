package com.mastermind.dashboard.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val size: Long,
)

data class GitHubRelease(
    val tag: String,
    val body: String,
    val assets: List<ReleaseAsset>,
)

data class ParsedVersion(
    val numbers: List<Int>,
    val suffix: String?,
)

/**
 * 自动更新相关的纯逻辑（可在 JVM 单元测试中直接验证，不依赖 Android 框架）。
 */
object UpdateLogic {
    const val REPO = "BolterHuang/Mastermind"
    const val PROXY_PREFIX = "https://gh-proxy.com/"
    const val RELEASES_API = "https://api.github.com/repos/$REPO/releases?per_page=10"

    /** 把原始 GitHub 地址包装成 gh-proxy.com 加速地址；已经是代理地址则原样返回。 */
    fun proxyUrl(originalUrl: String): String {
        val url = originalUrl.trim()
        if (url.startsWith(PROXY_PREFIX)) return url
        return PROXY_PREFIX + url
    }

    /** 解析 GitHub releases 列表接口返回的 JSON。 */
    fun parseReleases(json: String): List<GitHubRelease> {
        val root = runCatching { Json.parseToJsonElement(json).jsonArray }.getOrNull() ?: return emptyList()
        val result = mutableListOf<GitHubRelease>()
        for (el in root) {
            val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
            if (obj["draft"]?.jsonPrimitive?.booleanOrNull == true) continue
            val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
            val body = obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val assets = obj["assets"]?.jsonArray?.mapNotNull { item ->
                val a = runCatching { item.jsonObject }.getOrNull() ?: return@mapNotNull null
                val name = a["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val url = a["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val size = a["size"]?.jsonPrimitive?.longOrNull ?: 0L
                ReleaseAsset(name, url, size)
            }.orEmpty()
            result += GitHubRelease(tag, body, assets)
        }
        return result
    }

    /** 从 release 的附件中挑出 APK 安装包。 */
    fun pickApkAsset(release: GitHubRelease): ReleaseAsset? =
        release.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) && it.downloadUrl.isNotBlank() }

    fun normalizeVersion(raw: String): String = raw.trim().trimStart('v', 'V')

    fun parseVersion(raw: String): ParsedVersion {
        val s = normalizeVersion(raw)
        val dash = s.indexOf('-')
        val numPart = if (dash >= 0) s.substring(0, dash) else s
        val suffix = if (dash >= 0) s.substring(dash + 1).trim().lowercase().takeIf { it.isNotEmpty() } else null
        val nums = numPart.split('.').map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        return ParsedVersion(nums, suffix)
    }

    /**
     * 判断 latestTag 是否比 current 更新。
     * 数字段按 1.10 == 1.10.0 对齐比较；数字相同时：
     * - 双方都带后缀（如 1.10.0-b vs 1.10.0-a）按后缀自然序比较；
     * - 仅一方带后缀（如旧 release v1.10 与当前 1.10.0-a）视为同级，不触发更新，
     *   避免旧版纯数字 tag 把当前带后缀的版本误判为"有新版"。
     */
    fun isNewerVersion(latestTag: String, currentVersion: String): Boolean {
        val latest = parseVersion(latestTag)
        val current = parseVersion(currentVersion)
        val count = maxOf(latest.numbers.size, current.numbers.size)
        for (i in 0 until count) {
            val a = latest.numbers.getOrElse(i) { 0 }
            val b = current.numbers.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        val ls = latest.suffix
        val cs = current.suffix
        if (ls != null && cs != null) return compareSuffix(ls, cs) > 0
        return false
    }

    fun compareSuffix(a: String, b: String): Int {
        val ra = Regex("(\\d+|\\D+)").findAll(a).map { it.value }.toList()
        val rb = Regex("(\\d+|\\D+)").findAll(b).map { it.value }.toList()
        val n = minOf(ra.size, rb.size)
        for (i in 0 until n) {
            val x = ra[i]
            val y = rb[i]
            val xd = x.all { it.isDigit() }
            val yd = y.all { it.isDigit() }
            val cmp = if (xd && yd) {
                val xi = x.toIntOrNull()
                val yi = y.toIntOrNull()
                if (xi != null && yi != null) xi.compareTo(yi) else x.length.compareTo(y.length).let { if (it != 0) it else x.compareTo(y) }
            } else {
                x.compareTo(y)
            }
            if (cmp != 0) return cmp
        }
        return ra.size.compareTo(rb.size)
    }
}
