package com.zve10.szcheck

import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

enum class UpdateStage { IDLE, DOWNLOADING, READY, FAILED }

data class AppUpdateProgress(
    val stage: UpdateStage = UpdateStage.IDLE,
    val percent: Int = -1,
    val via: String? = null,
    val message: String = "",
    val apkPath: String? = null
)

/**
 * Downloads a newer installer APK into `cacheDir/updates/` using the user's configured
 * mirror/direct strategy, verifies ZIP/APK magic, expected size, and SHA-256 before returning.
 * Android's PackageInstaller additionally enforces that the APK signature matches this app.
 */
internal class AppUpdater(
    private val updateDir: File,
    private val openConnection: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }
) {
    companion object {
        private const val MIN_APK_BYTES = 1L * 1024 * 1024
        private const val MAX_APK_BYTES = 80L * 1024 * 1024
    }

    fun downloadAndVerify(
        info: AppUpdateInfo,
        mode: DownloadMode,
        customMirror: String,
        cancelled: () -> Boolean = { false },
        onProgress: (AppUpdateProgress) -> Unit
    ): File {
        val rawUrl = info.apkUrl?.takeIf {
            it.startsWith("https://github.com/${PluginCompatibility.REPO}/releases/download/") && it.endsWith(".apk")
        } ?: throw ReleaseProblem("当前版本未提供安装包直链，请点「浏览器打开」下载。")
        val safeName = (info.apkName ?: "ZV-E10-Installer-${info.tag.removePrefix("v")}.apk")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (!updateDir.exists()) updateDir.mkdirs()

        // Reuse already verified cached APK if present
        val targetFile = File(updateDir, safeName)
        if (targetFile.isFile && verifyFile(targetFile, info)) {
            onProgress(AppUpdateProgress(UpdateStage.READY, 100, "本地缓存", "已校验通过（SHA-256 一致）", targetFile.absolutePath))
            return targetFile
        }

        // Remove stale APK files in updates cache
        updateDir.listFiles()?.forEach { f -> if (f.name != safeName) runCatching { f.delete() } }

        val mirrors = MirrorPolicy.buildList(mode, customMirror)
        val candidates = buildList {
            if (mode == DownloadMode.MIRROR_FIRST) {
                for (m in mirrors) add(MirrorPolicy.hostOf(m) to (m + rawUrl))
                add("GitHub 官方直连" to rawUrl)
            } else {
                add("GitHub 官方直连" to rawUrl)
                for (m in mirrors) add(MirrorPolicy.hostOf(m) to (m + rawUrl))
            }
        }

        val errors = mutableListOf<String>()
        for ((label, candidateUrl) in candidates) {
            if (cancelled()) throw ReleaseProblem("已取消下载")
            onProgress(AppUpdateProgress(UpdateStage.DOWNLOADING, -1, label, "正在连接 $label…"))
            val tmp = File(updateDir, "$safeName.part")
            runCatching { tmp.delete() }
            try {
                downloadOnce(candidateUrl, label, info.apkSize, tmp, cancelled, onProgress)
                if (!verifyFile(tmp, info)) {
                    throw ReleaseProblem("SHA-256 或安装包格式校验未通过")
                }
                if (targetFile.exists()) targetFile.delete()
                if (!tmp.renameTo(targetFile)) {
                    tmp.copyTo(targetFile, overwrite = true)
                    tmp.delete()
                }
                onProgress(AppUpdateProgress(UpdateStage.READY, 100, label, "下载并校验通过（来源：$label）", targetFile.absolutePath))
                return targetFile
            } catch (e: Exception) {
                runCatching { tmp.delete() }
                if (cancelled()) throw ReleaseProblem("已取消下载")
                errors.add("$label：${e.message ?: e.javaClass.simpleName}")
            }
        }
        throw ReleaseProblem("所有下载源均失败（${errors.take(2).joinToString("；")}），可点「浏览器打开」或切换镜像重试。")
    }

    private fun downloadOnce(
        startUrl: String,
        via: String,
        expectedSize: Long,
        outFile: File,
        cancelled: () -> Boolean,
        onProgress: (AppUpdateProgress) -> Unit
    ) {
        var current = URL(startUrl)
        var hops = 0
        while (hops++ < 6) {
            val conn = openConnection(current).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 6_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "ZVE10-Installer/${BuildConfig.VERSION_NAME}")
            }
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")
                        ?: throw ReleaseProblem("重定向缺少目标地址")
                    val next = URL(current, loc)
                    if (next.protocol != "https") throw ReleaseProblem("拒绝非 HTTPS 重定向")
                    current = next
                    continue
                }
                if (code != 200) throw ReleaseProblem("HTTP $code")
                val total = conn.contentLengthLong.takeIf { it > 0L } ?: expectedSize
                if (total > MAX_APK_BYTES) throw ReleaseProblem("文件过大（$total 字节）")
                conn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(32 * 1024)
                        var copied = 0L
                        var lastPct = -2
                        while (true) {
                            if (cancelled()) throw ReleaseProblem("已取消下载")
                            val n = input.read(buf)
                            if (n < 0) break
                            copied += n
                            if (copied > MAX_APK_BYTES) throw ReleaseProblem("下载大小超限")
                            output.write(buf, 0, n)
                            val pct = if (total > 0L) ((copied * 100L) / total).toInt().coerceIn(0, 100) else -1
                            if (pct != lastPct) {
                                lastPct = pct
                                val mb = String.format(java.util.Locale.ROOT, "%.1f", copied / (1024.0 * 1024.0))
                                val msg = if (pct >= 0) "正在通过 $via 下载 · $pct%（$mb MB）" else "正在通过 $via 下载（$mb MB）"
                                onProgress(AppUpdateProgress(UpdateStage.DOWNLOADING, pct, via, msg))
                            }
                        }
                    }
                }
                return
            } finally {
                conn.disconnect()
            }
        }
        throw ReleaseProblem("重定向次数过多")
    }

    internal fun verifyFile(file: File, info: AppUpdateInfo): Boolean {
        val len = file.length()
        if (len !in MIN_APK_BYTES..MAX_APK_BYTES) return false
        if (info.apkSize > 0L && len != info.apkSize) return false
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val head = ByteArray(4)
            if (input.read(head) != 4) return false
            // Standard APK / ZIP local file header magic: PK\x03\x04
            if (head[0] != 0x50.toByte() || head[1] != 0x4b.toByte() ||
                head[2] != 0x03.toByte() || head[3] != 0x04.toByte()
            ) return false
            md.update(head)
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        val expectedHash = info.apkSha256?.lowercase()
        if (expectedHash != null) {
            val actualHash = md.digest().joinToString("") { "%02x".format(it) }
            if (actualHash != expectedHash) return false
        }
        return true
    }
}
