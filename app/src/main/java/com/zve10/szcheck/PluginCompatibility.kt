package com.zve10.szcheck

import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Checks whether an upstream ZVE10-Plugin release tag falls within the
 * install-layout range verified for this installer build (`v1.x`), and
 * discovers newer Android installer APK releases with official SHA-256 digests.
 */
internal object PluginCompatibility {
    const val SUPPORTED_RANGE_LABEL = "v1.x"
    const val REPO = "xiguadoudou/ZV-E10-Installer"
    const val RELEASES_PAGE = "https://github.com/$REPO/releases/latest"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    private val SEMVER = Regex("""^[vV]?(\d+)\.(\d+)(?:\.(\d+))?(?:[-+].*)?$""")
    private val VALID_HASH = Regex("""sha256:([0-9a-f]{64})""")
    private val PLAIN_HASH = Regex("""^([0-9a-fA-F]{64})\b""")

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
        if (!url.startsWith("https://github.com/$REPO/releases/tag/")) return null
        if (!isNewerVersion(tag, currentVersion)) return null

        var apkUrl: String? = null
        var apkName: String? = null
        var apkSize = 0L
        var apkSha256: String? = null
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val name = a.optString("name", "")
                val dl = a.optString("browser_download_url", "")
                if (name.endsWith(".apk") &&
                    a.optString("state", "uploaded") == "uploaded" &&
                    dl.startsWith("https://github.com/$REPO/releases/download/$tag/")
                ) {
                    apkName = name
                    apkUrl = dl
                    apkSize = a.optLong("size", 0L)
                    apkSha256 = VALID_HASH.matchEntire(a.optString("digest", "").lowercase())?.groupValues?.get(1)
                    break
                }
            }
        }
        return AppUpdateInfo(
            tag = tag,
            url = url,
            apkUrl = apkUrl,
            apkName = apkName,
            apkSize = apkSize,
            apkSha256 = apkSha256
        )
    }

    /** Fallback discovery via mirror-proxied releases.atom when api.github.com is unreachable. */
    internal fun parseAtomLatestTag(xml: String): String? {
        val entry = Regex("""<entry>([\s\S]*?)</entry>""", RegexOption.IGNORE_CASE).find(xml)?.groupValues?.get(1)
            ?: return null
        return Regex("""/releases/tag/([^"<\s]+)""").find(entry)?.groupValues?.get(1)?.trim()
    }

    internal fun parseSha256File(text: String): String? =
        PLAIN_HASH.find(text.trim())?.groupValues?.get(1)?.lowercase()

    private fun fetchSmallText(urlStr: String, version: String, accept: String? = null): String? {
        val conn = (URL(urlStr).openConnection() as HttpsURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            useCaches = false
            connectTimeout = 4_500
            readTimeout = 6_000
            setRequestProperty("User-Agent", "ZVE10-Installer/$version")
            if (accept != null) setRequestProperty("Accept", accept)
        }
        return try {
            if (conn.responseCode != 200) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** Best-effort check for a newer installer APK (direct API first, then mirror-proxied Atom fallback). */
    fun checkInstallerUpdate(
        currentVersion: String = BuildConfig.VERSION_NAME,
        mode: DownloadMode = DownloadMode.AUTO,
        customMirror: String = ""
    ): AppUpdateInfo? {
        // 1. Official GitHub API (includes authoritative SHA-256 asset digest)
        runCatching {
            val body = fetchSmallText(API, currentVersion, "application/vnd.github+json")
            if (body != null) return parseInstallerRelease(body, currentVersion)
        }

        // 2. Mirror fallback (if direct GitHub API is unreachable on restricted networks)
        val mirrors = MirrorPolicy.buildList(mode, customMirror)
        val atomUrl = "https://github.com/$REPO/releases.atom"
        for (prefix in mirrors) {
            val xml = runCatching { fetchSmallText(prefix + atomUrl, currentVersion) }.getOrNull() ?: continue
            val tag = parseAtomLatestTag(xml) ?: continue
            if (!isNewerVersion(tag, currentVersion)) return null
            val ver = tag.removePrefix("v").removePrefix("V")
            val apkName = "ZV-E10-Installer-$ver.apk"
            val apkUrl = "https://github.com/$REPO/releases/download/$tag/$apkName"
            val shaUrl = "https://github.com/$REPO/releases/download/$tag/ZV-E10-Installer-$ver-SHA256.txt"
            val sha = runCatching { fetchSmallText(prefix + shaUrl, currentVersion) }.getOrNull()
                ?.let(::parseSha256File)
            return AppUpdateInfo(
                tag = tag,
                url = "https://github.com/$REPO/releases/tag/$tag",
                apkUrl = apkUrl,
                apkName = apkName,
                apkSize = 0L,
                apkSha256 = sha
            )
        }
        return null
    }
}

data class AppUpdateInfo(
    val tag: String,
    val url: String,
    val apkUrl: String? = null,
    val apkName: String? = null,
    val apkSize: Long = 0L,
    val apkSha256: String? = null
)
