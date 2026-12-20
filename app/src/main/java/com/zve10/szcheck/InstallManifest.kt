package com.zve10.szcheck

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

data class FirmwareAnchor(
    val path: String,
    val offset: Int,
    val expectedHex: String
) {
    val expectedBytes: ByteArray
        get() = ByteArray(expectedHex.length / 2) { i ->
            expectedHex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
}

enum class SafeStepOp(val wire: String) {
    RM_SAFE("rm_safe"),
    MKDIR("mkdir"),
    CHMOD_0755("chmod_0755");

    companion object {
        fun fromWire(value: String): SafeStepOp? = entries.firstOrNull { it.wire == value }
    }
}

data class SafeExtraStep(val op: SafeStepOp, val path: String)

data class InstallManifest(
    val schemaVersion: Int,
    val manifestVersion: String,
    val supportedPluginMajor: Int,
    val supportedPluginRange: String,
    val assetName: String,
    val firmwares: Map<String, String>,
    val anchors: List<FirmwareAnchor>,
    val remoteTmpPath: String,
    val stagedPath: String,
    val targetPath: String,
    val preloadValue: String,
    val bootGuardPath: String,
    val extraSteps: List<SafeExtraStep>,
    val sourceLabel: String = "内置默认清单",
    val rawJson: String = ""
) {
    val targetDir: String get() = targetPath.substringBeforeLast('/')

    fun isPluginTagSupported(tag: String): Boolean {
        val parsed = PluginCompatibility.parseSemver(tag) ?: return false
        return parsed.first == supportedPluginMajor
    }

    fun assetNameFor(edition: PluginEdition): String = when (edition) {
        PluginEdition.FULL -> assetName
        PluginEdition.LITE -> if ("-full-" in assetName) assetName.replace("-full-", "-lite-") else edition.assetName
        PluginEdition.CUSTOM -> edition.assetName
    }

    companion object {
        const val SUPPORTED_SCHEMA_VERSION = 1
        const val REMOTE_URL = "https://raw.githubusercontent.com/xiguadoudou/ZV-E10-Installer/main/manifest.json"
        private const val MAX_BYTES = 64 * 1024

        private val SAFE_PATH = Regex("""^/[A-Za-z0-9._/-]{2,120}$""")
        private val SAFE_PRELOAD = Regex("""^[A-Za-z0-9_./:-]{5,200}$""")
        private val SAFE_ASSET = Regex("""^[A-Za-z0-9._-]{4,80}\.so$""")
        private val SAFE_FW_KEY = Regex("""^30110_\d{2}\.\d{8,14}$""")
        private val SAFE_FW_LABEL = Regex("""^\d+\.\d{2}$""")
        private val SAFE_HEX = Regex("""^[0-9a-f]{2,32}$""")

        // Hard redlines: no manifest may EVER write, mkdir, chmod, or delete under these prefixes.
        private val FORBIDDEN_WRITE_PREFIXES = listOf(
            "/etc", "/usr", "/bin", "/sbin", "/lib", "/system", "/dev", "/proc", "/sys",
            "/setting/kemco.txt", "/setting/Backup", "/tmp/jiritsu/libJit.so",
            "/tmp/jiritsu/run.sh", "/tmp/jiritsu/out.txt"
        )
        private val ALLOWED_WRITE_DIRS = listOf("/log/", "/setting/zvp/")
        private val ALLOWED_RM_PREFIXES = listOf("/tmp/zvp", "/log/zvp", "/log/zve10", "/log/.zvp", "/setting/zvp/")
        private val ALLOWED_ANCHOR_PREFIXES = listOf("/usr/", "/lib/", "/system/")

        val DEFAULT = InstallManifest(
            schemaVersion = 1,
            manifestVersion = "builtin",
            supportedPluginMajor = 1,
            supportedPluginRange = "v1.x",
            assetName = ReleasePolicy.FILE,
            firmwares = mapOf(
                "30110_05.2025031501" to "2.02",
                "30110_06.2026060501" to "2.03"
            ),
            anchors = listOf(
                FirmwareAnchor("/usr/lib/libNetService.so", 416440, "90b595b0"),
                FirmwareAnchor("/usr/lib/CautionConfig.so", 14121188, "20")
            ),
            remoteTmpPath = "/tmp/jiritsu/libzve10plugin.so",
            stagedPath = "/log/.zvp_tmp",
            targetPath = "/log/libzve10plugin.so",
            preloadValue = "/usr/tool/libmcheckb.so:/log/libzve10plugin.so",
            bootGuardPath = "/tmp/zvp_boot_guard",
            extraSteps = listOf(SafeExtraStep(SafeStepOp.RM_SAFE, "/tmp/zvp_boot_guard")),
            sourceLabel = "内置默认清单"
        )

        private fun validPath(path: String): Boolean =
            SAFE_PATH.matches(path) && ".." !in path && "//" !in path

        private fun isForbiddenWrite(path: String): Boolean =
            FORBIDDEN_WRITE_PREFIXES.any { p -> path == p || path.startsWith("$p/") || (p.endsWith(".so") && path == p) }

        /**
         * Strictly parses & validates a declarative manifest JSON.
         * Throws [ReleaseProblem] if schema_version is unsupported or any redline/whitelist rule is violated.
         */
        fun parse(jsonText: String, sourceLabel: String = "云端清单"): InstallManifest {
            if (jsonText.length > MAX_BYTES) throw ReleaseProblem("安装清单体积超出限制")
            val obj = try { JSONObject(jsonText) } catch (_: Exception) {
                throw ReleaseProblem("安装清单 JSON 格式无效")
            }
            val schema = obj.optInt("schema_version", -1)
            if (schema > SUPPORTED_SCHEMA_VERSION) {
                throw ReleaseProblem("云端安装清单已升级至 schema v$schema，当前安装器仅支持 v$SUPPORTED_SCHEMA_VERSION，请先更新安装器")
            }
            if (schema != SUPPORTED_SCHEMA_VERSION) {
                throw ReleaseProblem("安装清单 schema_version 无效（$schema）")
            }
            val version = obj.optString("manifest_version", "unknown").trim().take(40)
            val major = obj.optInt("supported_plugin_major", -1)
            if (major !in 1..9) throw ReleaseProblem("安装清单插件主版本配置无效")
            val range = obj.optString("supported_plugin_range", "v$major.x").trim().take(32)
            val assetName = obj.optString("asset_name", "").trim()
            if (!SAFE_ASSET.matches(assetName)) throw ReleaseProblem("安装清单资产文件名无效：$assetName")

            // Firmwares
            val fwObj = obj.optJSONObject("firmwares") ?: throw ReleaseProblem("安装清单缺少固件映射表")
            val firmwares = linkedMapOf<String, String>()
            val fwKeys = fwObj.keys()
            while (fwKeys.hasNext()) {
                val k = fwKeys.next()
                val v = fwObj.optString(k, "").trim()
                if (!SAFE_FW_KEY.matches(k) || !SAFE_FW_LABEL.matches(v)) {
                    throw ReleaseProblem("安装清单固件项格式无效：$k=$v")
                }
                firmwares[k] = v
            }
            if (firmwares.isEmpty() || firmwares.size > 16) throw ReleaseProblem("安装清单固件数量异常")

            // Anchors (read-only dd slices)
            val anchorArr = obj.optJSONArray("anchors") ?: throw ReleaseProblem("安装清单缺少基线锚点")
            if (anchorArr.length() !in 1..8) throw ReleaseProblem("安装清单基线锚点数量异常")
            val anchors = mutableListOf<FirmwareAnchor>()
            for (i in 0 until anchorArr.length()) {
                val item = anchorArr.optJSONObject(i) ?: throw ReleaseProblem("锚点项格式无效")
                val path = item.optString("path", "").trim()
                val offset = item.optInt("offset", -1)
                val hex = item.optString("hex", "").trim().lowercase(Locale.ROOT)
                if (!validPath(path) || ALLOWED_ANCHOR_PREFIXES.none { path.startsWith(it) }) {
                    throw ReleaseProblem("锚点路径不在只读白名单内：$path")
                }
                if (offset < 0 || offset > 100_000_000) throw ReleaseProblem("锚点偏移超出范围：$offset")
                if (!SAFE_HEX.matches(hex) || hex.length % 2 != 0) throw ReleaseProblem("锚点期望字节无效：$hex")
                anchors.add(FirmwareAnchor(path, offset, hex))
            }

            // Install paths & preload
            val inst = obj.optJSONObject("install") ?: throw ReleaseProblem("安装清单缺少 install 配置")
            val remoteTmp = inst.optString("remote_tmp_path", "").trim()
            val staged = inst.optString("staged_path", "").trim()
            val target = inst.optString("target_path", "").trim()
            val preload = inst.optString("preload_value", "").trim()
            val bootGuard = inst.optString("boot_guard_path", "/tmp/zvp_boot_guard").trim()

            if (!validPath(remoteTmp) || !remoteTmp.startsWith("/tmp/jiritsu/") || isForbiddenWrite(remoteTmp)) {
                throw ReleaseProblem("中转路径不在白名单内：$remoteTmp")
            }
            if (!validPath(staged) || !validPath(target) || isForbiddenWrite(staged) || isForbiddenWrite(target)) {
                throw ReleaseProblem("目标或临时路径触发红线禁止：$target")
            }
            if (ALLOWED_WRITE_DIRS.none { target.startsWith(it) } || ALLOWED_WRITE_DIRS.none { staged.startsWith(it) }) {
                throw ReleaseProblem("目标路径不在安全写入目录白名单内（/log/ 或 /setting/zvp/）：$target")
            }
            if (staged == target || staged.substringBeforeLast('/') != target.substringBeforeLast('/')) {
                throw ReleaseProblem("临时路径与目标路径必须位于同一分区目录以保证原子替换")
            }
            if (!SAFE_PRELOAD.matches(preload) || target !in preload.split(':')) {
                throw ReleaseProblem("preload 配置无效或未包含目标插件路径")
            }
            for (part in preload.split(':')) {
                if (!validPath(part) || !part.endsWith(".so")) {
                    throw ReleaseProblem("preload 条目路径无效：$part")
                }
            }
            if (!validPath(bootGuard) || !bootGuard.startsWith("/tmp/zvp") || isForbiddenWrite(bootGuard)) {
                throw ReleaseProblem("看门狗路径不在白名单内：$bootGuard")
            }

            // Extra whitelisted steps
            val stepsArr = inst.optJSONArray("extra_steps")
            val extraSteps = mutableListOf<SafeExtraStep>()
            if (stepsArr != null) {
                if (stepsArr.length() > 8) throw ReleaseProblem("附加步骤数量过多")
                for (i in 0 until stepsArr.length()) {
                    val s = stepsArr.optJSONObject(i) ?: throw ReleaseProblem("附加步骤格式无效")
                    val op = SafeStepOp.fromWire(s.optString("op", ""))
                        ?: throw ReleaseProblem("不支持的附加动作原语（需更新安装器）：${s.optString("op")}")
                    val path = s.optString("path", "").trim()
                    if (!validPath(path) || isForbiddenWrite(path)) {
                        throw ReleaseProblem("附加步骤路径触发红线禁止：$path")
                    }
                    when (op) {
                        SafeStepOp.RM_SAFE -> if (ALLOWED_RM_PREFIXES.none { path.startsWith(it) }) {
                            throw ReleaseProblem("rm_safe 路径不在白名单内：$path")
                        }
                        SafeStepOp.MKDIR, SafeStepOp.CHMOD_0755 -> if (ALLOWED_WRITE_DIRS.none { path.startsWith(it) } && path != "/setting/zvp") {
                            throw ReleaseProblem("${op.wire} 路径不在白名单内：$path")
                        }
                    }
                    extraSteps.add(SafeExtraStep(op, path))
                }
            }

            return InstallManifest(
                schemaVersion = schema,
                manifestVersion = version,
                supportedPluginMajor = major,
                supportedPluginRange = range,
                assetName = assetName,
                firmwares = firmwares,
                anchors = anchors,
                remoteTmpPath = remoteTmp,
                stagedPath = staged,
                targetPath = target,
                preloadValue = preload,
                bootGuardPath = bootGuard,
                extraSteps = extraSteps,
                sourceLabel = sourceLabel,
                rawJson = jsonText
            )
        }

        fun loadBundled(context: Context): InstallManifest {
            return runCatching {
                val raw = context.assets.open("default_manifest.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
                parse(raw, "内置清单")
            }.getOrElse { DEFAULT }
        }

        private fun fetchUrl(urlString: String): String {
            val conn = (URL(urlString).openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                useCaches = false
                connectTimeout = 4_500
                readTimeout = 6_000
                setRequestProperty("User-Agent", "ZVE10-Installer/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Cache-Control", "no-cache")
            }
            return try {
                if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
                val bytes = ReleasePolicy.readBounded(conn.inputStream, MAX_BYTES)
                bytes.toString(Charsets.UTF_8)
            } finally {
                conn.disconnect()
            }
        }

        /**
         * Fetches latest declarative manifest from GitHub (with optional mirror fallback).
         * - If remote returns a newer unsupported `schema_version`, throws [ReleaseProblem] immediately
         *   (never silently downgrades when upstream explicitly requires a newer APK!).
         * - If offline/unreachable, falls back to last cached remote manifest, then bundled default.
         */
        fun loadLatest(
            context: Context,
            downloadMode: DownloadMode,
            customMirror: String,
            log: (String) -> Unit = {}
        ): InstallManifest {
            val cacheFile = runCatching { File(context.noBackupFilesDir, "manifest_cache.json") }.getOrNull()
            val mirrors = MirrorPolicy.buildList(downloadMode, customMirror)
            val urls = buildList {
                if (downloadMode == DownloadMode.MIRROR_FIRST) {
                    mirrors.forEach { add(it + REMOTE_URL) }
                    add(REMOTE_URL)
                } else {
                    add(REMOTE_URL)
                    mirrors.forEach { add(it + REMOTE_URL) }
                }
            }

            for (u in urls) {
                val label = if (u == REMOTE_URL) "云端清单" else "云端清单（镜像 ${MirrorPolicy.hostOf(u)}）"
                val text = try {
                    fetchUrl(u)
                } catch (_: Exception) {
                    continue
                }
                // Parse & validate. Propagate schema_version > SUPPORTED errors immediately!
                try {
                    val manifest = parse(text, label)
                    runCatching { cacheFile?.writeText(text, Charsets.UTF_8) }
                    log("安装清单已同步 · v${manifest.manifestVersion}（$label）")
                    return manifest
                } catch (e: ReleaseProblem) {
                    if ("schema v" in (e.message ?: "")) throw e
                    // Otherwise (e.g. broken mirror HTML page) try next URL.
                }
            }

            if (cacheFile != null && cacheFile.isFile) {
                val cached = runCatching { parse(cacheFile.readText(Charsets.UTF_8), "本地缓存清单") }.getOrNull()
                if (cached != null) {
                    log("云端清单暂不可达，使用本地缓存清单 · v${cached.manifestVersion}")
                    return cached
                }
            }

            val bundled = loadBundled(context)
            log("使用内置默认清单 · v${bundled.manifestVersion}")
            return bundled
        }
    }
}
