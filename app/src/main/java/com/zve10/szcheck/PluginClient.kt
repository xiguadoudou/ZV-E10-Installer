package com.zve10.szcheck

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import kotlin.concurrent.thread

enum class PluginEdition(
    val key: String,
    val title: String,
    val shortLabel: String,
    val assetName: String,
    val cacheFile: String,
    val badge: String,
    val desc: String
) {
    FULL(
        key = "full-zh",
        title = "完整版（中文）",
        shortLabel = "中文完整版",
        assetName = "libzve10plugin-full-zh.so",
        cacheFile = "full-zh.cache",
        badge = "全 18 项功能",
        desc = "全部功能：LUT、二维调色盘 + Fn 长按、屏幕校色、画幅遮罩、姿势线稿、超采/OpenGate、自定义快门音、5GHz Wi-Fi、原厂菜单全触控等"
    ),
    LITE(
        key = "lite-zh",
        title = "精简版（中文）",
        shortLabel = "中文精简版",
        assetName = "libzve10plugin-lite-zh.so",
        cacheFile = "lite-zh.cache",
        badge = "轻量 · Fn 原厂",
        desc = "轻量核心：仅含 LUT（V2/V1 与左滑滤镜抽屉）、屏幕校色/监看 LUT 与原厂菜单全触控，Fn 键 100% 保持原厂行为，体积更小"
    ),
    CUSTOM(
        key = "custom-local",
        title = "自选功能（本地导入）",
        shortLabel = "自选定制版",
        assetName = "libzve10plugin.so",
        cacheFile = "custom-local.so",
        badge = "自定义裁剪",
        desc = "使用上游 GitHub Actions「Custom Plugin Build」勾选所需模块编出 .so 或 .zip，导入本应用通过 ARMv7/GLIBC ABI 校验后刷入"
    )
}

data class PluginRelease(
    val tag: String,
    val size: Int,
    val sha256: String,
    val assetId: Long? = null,
    val edition: PluginEdition = PluginEdition.FULL
) {
    val label get() = if (edition == PluginEdition.CUSTOM) "自选定制版（$tag）" else "$tag ${edition.shortLabel}"
}
enum class DownloadMode(val label: String, val desc: String) {
    AUTO("自动（推荐）", "先 GitHub 官方直连，失败自动切换国内镜像"),
    MIRROR_FIRST("镜像优先", "优先走国内镜像加速，失败回退 GitHub 官方直连"),
    DIRECT_ONLY("仅 GitHub 直连", "不经过任何第三方镜像源")
}

object MirrorPolicy {
    val DEFAULT_MIRRORS = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
        "https://hk.gh-proxy.com/"
    )

    /** Normalizes a user-provided https:// mirror prefix (trailing '/'), or returns null if invalid. */
    fun normalize(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val url = try { URL(trimmed) } catch (_: MalformedURLException) { return null }
        if (url.protocol != "https" || url.host.isNullOrBlank() ||
            url.port !in setOf(-1, 443) || url.userInfo != null ||
            url.query != null || url.ref != null
        ) return null
        if (trimmed.length > 200) return null
        return if (trimmed.endsWith("/")) trimmed else "$trimmed/"
    }

    fun hostOf(prefix: String): String = runCatching { URL(prefix).host.lowercase(Locale.ROOT) }.getOrDefault(prefix)

    fun buildList(mode: DownloadMode, customRaw: String): List<String> {
        if (mode == DownloadMode.DIRECT_ONLY) return emptyList()
        val custom = normalize(customRaw)?.takeIf { it.isNotEmpty() }
        return buildList {
            if (custom != null) add(custom)
            for (m in DEFAULT_MIRRORS) if (m !in this) add(m)
        }
    }
}

class PluginDownload(
    val release: PluginRelease,
    val bytes: ByteArray,
    val source: PluginSource,
    val cacheSaved: Boolean = true,
    val via: String? = null
)
enum class PluginStep(val title: String) {
    VERSION("检查版本"), LOCAL("核对本地文件"), DOWNLOAD("下载插件"), VERIFY("校验下载文件")
}
data class Transfer(val message: String, val percent: Int = -1, val step: PluginStep, val announce: Boolean = false)
class ReleaseProblem(message: String) : Exception(message)

/** Only a fresh GitHub release response may select a local file or a download. */
object ReleasePolicy {
    private const val RELEASES = "https://api.github.com/repos/nolan2628/ZVE10-Plugin/releases"
    const val API = "$RELEASES/latest"
    const val PROJECT = "https://github.com/nolan2628/ZVE10-Plugin"
    const val FILE = "libzve10plugin-full-zh.so"
    const val MAX_METADATA = 2 * 1024 * 1024
    const val MAX_ASSET = 12 * 1024 * 1024
    private val assets = setOf("release-assets.githubusercontent.com",
        "objects.githubusercontent.com", "github-releases.githubusercontent.com")
    private val validTag = Regex("[vV]?[0-9]+(?:[.][0-9]+){1,3}(?:[-+][A-Za-z0-9._-]+)?")
    private val validHash = Regex("sha256:[0-9a-f]{64}")
    fun url(tag: String, file: String = FILE) = "$PROJECT/releases/download/$tag/$file"
    fun assetApi(id: Long) = "$RELEASES/assets/$id"

    fun metadata(body: String, file: String = FILE, edition: PluginEdition = PluginEdition.FULL): PluginRelease {
        val json = JSONObject(body)
        val tag = json.getString("tag_name")
        if (tag.length > 60 || !validTag.matches(tag) || json.getBoolean("draft") ||
            json.getBoolean("prerelease") || json.getString("html_url") != "$PROJECT/releases/tag/$tag")
            throw ReleaseProblem("GitHub 返回的插件版本或发布地址不符合要求")
        val list = json.getJSONArray("assets")
        val matches = (0 until list.length()).map { list.getJSONObject(it) }
            .filter { it.getString("name") == file }
        val asset = matches.singleOrNull()
            ?: throw ReleaseProblem("插件 $tag 的目标文件（$file）缺失或重复，请稍后重试")
        if (asset.optString("state") != "uploaded" || asset.optString("browser_download_url") != url(tag, file))
            throw ReleaseProblem("插件下载地址或发布状态异常")
        val size = asset.getLong("size")
        if (size !in 52L..MAX_ASSET.toLong()) throw ReleaseProblem("插件大小超出当前版本支持范围")
        val digest = asset.optString("digest")
        if (!validHash.matches(digest)) throw ReleaseProblem("GitHub 未提供可用的 SHA-256，已停止")
        // An API retry is allowed only for the same asset in the same release.
        // Construct the fixed URL locally. Never follow an arbitrary metadata URL.
        val id = (asset.opt("id") as? Number)?.let {
            if (it is Int || it is Long) it.toLong() else null
        }?.takeIf { it > 0 && asset.optString("url") == assetApi(it) }
        return PluginRelease(tag, size.toInt(), digest.substringAfter(':'), id, edition)
    }

    fun checkRedirect(url: URL, extraHost: String? = null) {
        val host = url.host.lowercase(Locale.ROOT)
        val allowed = host in assets || (extraHost != null && host == extraHost.lowercase(Locale.ROOT))
        if (url.protocol != "https" || !allowed ||
            url.port !in setOf(-1, 443) || url.userInfo != null || url.ref != null)
            throw ReleaseProblem("插件下载被重定向到非预期地址，已停止")
    }

    fun verify(release: PluginRelease, bytes: ByteArray) {
        if (bytes.size != release.size || bytes.size !in 52..MAX_ASSET)
            throw ReleaseProblem("文件大小与发布记录不一致，未使用此文件")
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
        if (hash != release.sha256) throw ReleaseProblem("插件 SHA-256 校验失败，未使用此文件")
        // The camera uses ARMv7 soft-float EABI5 ELF32 shared objects (<= GLIBC 2.11.2).
        // The mobile application must never load this library into the Android process.
        ElfAbiVerifier.requireValid(bytes)
    }

    fun readBounded(input: InputStream, bound: Int, active: () -> Unit = {}, progress: (Int) -> Unit = {}): ByteArray {
        val out = ByteArrayOutputStream(minOf(bound, 65536))
        val buf = ByteArray(32768)
        var last = -1
        while (true) {
            active()
            val n = input.read(buf)
            if (n < 0) break
            if (n > bound - out.size()) throw ReleaseProblem("下载内容超出允许大小，已停止")
            out.write(buf, 0, n)
            val current = (out.size().toLong() * 100 / bound).toInt()
            if (current != last) {
                progress(current)
                last = current
            }
        }
        return out.toByteArray()
    }
}

class PluginClient(
    private val cache: PluginCache,
    private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
    private val backoff: () -> Unit = { Thread.sleep(350) },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val mirrors: List<String> = emptyList(),
    private val mirrorFirst: Boolean = false,
    private val enforceCompatibility: Boolean = false,
    private val manifest: InstallManifest = InstallManifest.DEFAULT,
    private val edition: PluginEdition = PluginEdition.FULL
) {
    private val targetAssetName: String get() = manifest.assetNameFor(edition)
    @Volatile private var cancelled = false
    @Volatile private var current: HttpsURLConnection? = null

    fun cancel() {
        cancelled = true
        // Network providers may block during disconnect. Never do this on the UI thread.
        val connection = current ?: return
        thread(isDaemon = true, name = "ZVE10-cancel-download") { runCatching { connection.disconnect() } }
    }

    private fun checkActive() {
        if (cancelled) throw ReleaseProblem("已取消本次操作")
    }

    internal fun cacheNotice() = cache.notice()

    private fun request(start: String, limit: Int, metadata: Boolean, deadline: Long,
                        extraHost: String? = null, progress: (Int) -> Unit): ByteArray {
        fun remaining(): Int {
            checkActive()
            val left = deadline - nowMs()
            if (left <= 0) throw SocketTimeoutException()
            return left.toInt()
        }
        var target = URL(start)
        repeat(5) {
            remaining()
            val conn = open(target)
            current = conn
            try {
                checkActive()
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = minOf(5_000, remaining())
                conn.readTimeout = minOf(if (metadata) 7_000 else 12_000, remaining())
                conn.setRequestProperty("User-Agent", "ZVE10-Shizuku/${BuildConfig.VERSION_NAME}")
                conn.setRequestProperty("Cache-Control", "no-cache, no-store")
                conn.setRequestProperty("Accept-Encoding", "identity")
                conn.setRequestProperty("Accept",
                    if (metadata) "application/vnd.github+json" else "application/octet-stream")
                when (val status = conn.responseCode) {
                    200 -> {
                        val length = conn.contentLengthLong
                        if (length > limit || (!metadata && length >= 0 && length != limit.toLong()))
                            throw ReleaseProblem("服务器报告的文件大小不符，已停止")
                        return conn.inputStream.use { input ->
                            ReleasePolicy.readBounded(input, limit, { remaining() }, progress).also { remaining() }
                        }
                    }
                    301, 302, 303, 307, 308 -> {
                        if (metadata) throw ReleaseProblem("插件发布接口发生重定向，无法确认最新版本")
                        val location = conn.getHeaderField("Location") ?: throw ReleaseProblem("下载地址缺失")
                        target = try { URL(target, location) } catch (_: MalformedURLException) {
                            throw ReleaseProblem("插件下载地址格式异常")
                        }
                        ReleasePolicy.checkRedirect(target, extraHost)
                    }
                    403, 429 -> throw ReleaseProblem("GitHub 拒绝访问或请求受限（$status），请稍后再试")
                    404 -> throw ReleaseProblem("插件最新正式版或${edition.shortLabel}暂不可用（404）")
                    408, in 500..599 -> throw TemporaryHttpError(status)
                    else -> throw ReleaseProblem("无法取得 GitHub 发布文件（HTTP $status）")
                }
            } finally {
                current = null
                conn.disconnect()
            }
        }
        throw ReleaseProblem("下载重定向次数过多")
    }

    private class TemporaryHttpError(val status: Int) : IOException()

    private fun get(start: String, limit: Int, step: PluginStep, report: (Transfer) -> Unit,
                    alternative: String? = null, progress: (Int) -> Unit = {}): ByteArray {
        val metadata = step == PluginStep.VERSION
        // Both attempts and redirects share one budget. Socket timeouts also cover stalls.
        val deadline = nowMs() + if (metadata) 18_000L else 45_000L
        for (attempt in 1..2) {
            try {
                return request(if (attempt == 2) alternative ?: start else start, limit, metadata, deadline, null, progress)
            } catch (_: SSLException) {
                throw ReleaseProblem("GitHub HTTPS 证书或连接校验失败，请检查手机时间和网络")
            } catch (e: IOException) {
                checkActive()
                val detail = when (e) {
                    is SocketTimeoutException -> "连接或读取超时"
                    is UnknownHostException -> "域名解析失败"
                    is TemporaryHttpError -> "服务暂不可用（HTTP ${e.status}）"
                    else -> "连接中断"
                }
                if (attempt == 2 || deadline - nowMs() < 1_000 || (e is UnknownHostException && alternative == null))
                    throw ReleaseProblem("GitHub $detail，请检查网络后重试")
                val retry = if (alternative == null) "正在重试一次" else "改用 GitHub 官方资产接口重试一次"
                report(Transfer("${step.title} · $detail，$retry", step = step, announce = true))
                checkActive()
                if (alternative == null || e is TemporaryHttpError) backoff()
            }
        }
        error("unreachable")
    }

    /** One release is pinned for the entire session, even if upstream updates. */
    fun latest(report: (Transfer) -> Unit): PluginDownload {
        checkActive()
        report(Transfer("正在检查 GitHub 最新正式版", step = PluginStep.VERSION, announce = true))
        val bytes = get(ReleasePolicy.API, ReleasePolicy.MAX_METADATA, PluginStep.VERSION, report)
        val release = try {
            ReleasePolicy.metadata(bytes.toString(Charsets.UTF_8), targetAssetName, edition)
        } catch (problem: ReleaseProblem) {
            throw problem
        } catch (_: Exception) {
            throw ReleaseProblem("GitHub 版本信息不完整，请检查网络或稍后重试")
        }
        if (enforceCompatibility && !manifest.isPluginTagSupported(release.tag)) {
            throw ReleaseProblem(
                "插件 ${release.tag} 超出当前安装清单兼容范围（${manifest.supportedPluginRange}），可能存在路径或写操作变更，请先更新安装器"
            )
        }
        checkActive()
        report(Transfer("正在核对本地插件与 ${release.tag} 的 SHA-256", step = PluginStep.LOCAL))
        val found = cache.lookup(release)
        checkActive()
        found.bytes?.let {
            report(Transfer("本地插件已是最新版本，校验通过", step = PluginStep.LOCAL))
            checkActive()
            return PluginDownload(release, it, PluginSource.LOCAL)
        }
        val reason = when (found.source) {
            PluginSource.FIRST -> "首次下载"
            PluginSource.UPDATED -> "发现新版本，正在下载"
            PluginSource.REPLACED -> "本地文件校验不符，正在重新下载"
            PluginSource.LOCAL -> error("本地文件不可用")
        }
        val (payload, via) = downloadAsset(release, reason, report)
        report(Transfer("核对 ${release.tag} 的文件大小、架构和 SHA-256", step = PluginStep.VERIFY))
        val saved = try {
            cache.save(release, payload, ::checkActive)
            true
        } catch (_: IOException) {
            // save() verifies bytes before performing any I/O. Keep this verified
            // download usable for the current session even on a full filesystem.
            false
        }
        checkActive()
        return PluginDownload(release, payload, found.source, saved, via)
    }

    private fun tryMirror(prefix: String, release: PluginRelease, reason: String, report: (Transfer) -> Unit): ByteArray {
        val host = MirrorPolicy.hostOf(prefix)
        val url = prefix + ReleasePolicy.url(release.tag, targetAssetName)
        report(Transfer("$reason ${release.label}（镜像 $host）", 0, PluginStep.DOWNLOAD, true))
        val deadline = nowMs() + 35_000L
        val bytes = try {
            request(url, release.size, false, deadline, host) { pct ->
                report(Transfer("$reason ${release.label}（镜像 $host）", pct, PluginStep.DOWNLOAD))
            }
        } catch (_: SSLException) {
            throw ReleaseProblem("镜像 $host HTTPS 校验失败")
        } catch (e: IOException) {
            checkActive()
            val detail = when (e) {
                is SocketTimeoutException -> "超时"
                is UnknownHostException -> "域名解析失败"
                is TemporaryHttpError -> "HTTP ${e.status}"
                else -> "连接中断"
            }
            throw ReleaseProblem("镜像 $host $detail")
        }
        // Always verify mirror bytes against the official GitHub release digest & ELF header.
        ReleasePolicy.verify(release, bytes)
        return bytes
    }

    private fun downloadAsset(release: PluginRelease, reason: String, report: (Transfer) -> Unit): Pair<ByteArray, String?> {
        val directUrl = ReleasePolicy.url(release.tag, targetAssetName)
        val directAlt = release.assetId?.let(ReleasePolicy::assetApi)

        fun runDirect(verifyHere: Boolean): ByteArray {
            report(Transfer("$reason ${release.label}", 0, PluginStep.DOWNLOAD, true))
            val bytes = get(directUrl, release.size, PluginStep.DOWNLOAD, report, directAlt) { pct ->
                report(Transfer("$reason ${release.label}", pct, PluginStep.DOWNLOAD))
            }
            if (verifyHere) ReleasePolicy.verify(release, bytes)
            return bytes
        }

        if (mirrors.isEmpty()) {
            return runDirect(verifyHere = false) to null
        }

        var lastError: ReleaseProblem? = null
        val tryDirectFirst = !mirrorFirst
        if (tryDirectFirst) {
            try {
                return runDirect(verifyHere = true) to "GitHub 直连"
            } catch (e: ReleaseProblem) {
                if (cancelled) throw e
                lastError = e
                report(Transfer("GitHub 直连失败（${e.message}），正在切换镜像源", step = PluginStep.DOWNLOAD, announce = true))
            }
        }

        for (prefix in mirrors) {
            checkActive()
            val host = MirrorPolicy.hostOf(prefix)
            try {
                return tryMirror(prefix, release, reason, report) to "镜像 $host"
            } catch (e: ReleaseProblem) {
                if (cancelled) throw e
                lastError = e
                report(Transfer("镜像 $host 不可用（${e.message}），尝试下一个源", step = PluginStep.DOWNLOAD, announce = true))
            }
        }

        if (!tryDirectFirst) {
            checkActive()
            report(Transfer("所有镜像源均不可用，回退 GitHub 官方直连", step = PluginStep.DOWNLOAD, announce = true))
            try {
                return runDirect(verifyHere = true) to "GitHub 直连"
            } catch (e: ReleaseProblem) {
                if (cancelled) throw e
                lastError = e
            }
        }

        throw lastError ?: ReleaseProblem("所有下载源均失败，请检查网络或更换自定义镜像")
    }
}
