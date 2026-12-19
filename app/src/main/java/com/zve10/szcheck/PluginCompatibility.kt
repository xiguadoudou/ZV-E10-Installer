package com.zve10.szcheck

import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Checks whether an upstream ZVE10-Plugin release tag falls within the
 * install-layout range verified for this installer build (`v1.0.x`).
 */
internal object PluginCompatibility {
    const val SUPPORTED_RANGE_LABEL = "v1.x"
    const val RELEASES_PAGE = "https://github.com/xiguadoudou/ZV-E10-Installer/releases/latest"
    private const val API = "https://api.github.com/repos/xiguadoudou/ZV-E10-Installer/releases/latest"
    private val SEMVER = Regex("""^[vV]?(\d+)\.(\d+)(?:\.(\d+))?(?:[-+].*)?$""")

    internal fun parseSemver(tag: String): Triple<Int, Int, Int>? {
        val m = SEMVER.matchEntire(tag.trim()) ?: return null
        val major = m.groupValues[1].toIntOrNull() ?: return null
        val minor = m.groupValues[2].toIntOrNull() ?: return null
        val patch = m.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        return Triple(major, minor, patch)
    }

    internal fun isSupportedPluginTag(tag: String): Boolean {
        val (major, _, _) = parseSemver(tag) ?: return false
        return major == 1
    }

    fun requireSupportedPlugin(tag: String) {
        if (!isSupportedPluginTag(tag)) {
            throw ReleaseProblem(
                "插件 $tag 超出本安装器已核对的兼容范围（$SUPPORTED_RANGE_LABEL），可能存在路径或写操作变更，请先更新安装器"
            )
        }
    }

    internal fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val r = parseSemver(remoteTag) ?: return false
        val c = parseSemver(currentVersion) ?: return false
        if (r.first != c.first) return r.first > c.first
        if (r.second != c.second) return r.second > c.second
        return r.third > c.third
    }

    internal fun parseInstallerRelease(body: String, currentVersion: String): AppUpdateInfo? {
        val json = JSONObject(body)
        if (json.optBoolean("draft", true) || json.optBoolean("prerelease", false)) return null
        val tag = json.optString("tag_name", "").trim()
        val url = json.optString("html_url", "").trim()
        if (!url.startsWith("https://github.com/xiguadoudou/ZV-E10-Installer/releases/tag/")) return null
        if (!isNewerVersion(tag, currentVersion)) return null
        return AppUpdateInfo(tag = tag, url = url)
    }

    /** Best-effort background check for a newer installer APK; never throws. */
    fun checkInstallerUpdate(currentVersion: String = BuildConfig.VERSION_NAME): AppUpdateInfo? {
        return runCatching {
            val conn = (URL(API).openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 4_000
                readTimeout = 5_000
                setRequestProperty("User-Agent", "ZVE10-Installer/$currentVersion")
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            try {
                if (conn.responseCode != 200) return@runCatching null
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                parseInstallerRelease(body, currentVersion)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}

data class AppUpdateInfo(val tag: String, val url: String)
