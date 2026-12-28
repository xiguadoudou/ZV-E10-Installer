package com.zve10.szcheck

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection

enum class SdAssetKind(val label: String, val folderPath: String) {
    LUT("滤镜包", "/ZVP/"),
    POSE("姿势线稿包", "/ZVP/POSES/")
}

data class OnlineSdPack(
    val id: String,
    val kind: SdAssetKind,
    val title: String,
    val subtitle: String,
    val fileName: String,
    val rawUrl: String,
    val sizeLabel: String,
    val sizeBytes: Long = 0L,
    val viewCount: Int = 0,
    val category: String = "",
    val recommended: Boolean = false
)

data class SdAssetsCatalog(
    val catalogVersion: String = "",
    val sourceLabel: String = "内置默认清单",
    val luts: List<OnlineSdPack> = SdAssetManager.FALLBACK_LUT_PACKS,
    val poses: List<OnlineSdPack> = SdAssetManager.FALLBACK_POSE_PACKS
)

data class SdStoredItem(
    val docId: String,
    val name: String,
    val kind: SdAssetKind,
    val sizeBytes: Long
) {
    val sizeText: String
        get() = when {
            sizeBytes >= 1024 * 1024 -> String.format(Locale.ROOT, "%.2f MB", sizeBytes / (1024.0 * 1024.0))
            sizeBytes >= 1024 -> String.format(Locale.ROOT, "%.1f KB", sizeBytes / 1024.0)
            sizeBytes > 0 -> "$sizeBytes B"
            else -> ""
        }
}

data class SdAssetsState(
    val treeUri: Uri? = null,
    val volumeLabel: String = "",
    val installedLuts: List<SdStoredItem> = emptyList(),
    val installedPoses: List<SdStoredItem> = emptyList(),
    val catalog: SdAssetsCatalog = SdAssetsCatalog(),
    val catalogLoading: Boolean = false,
    val busy: Boolean = false,
    val progressText: String = "",
    val statusMessage: String = "",
    val isError: Boolean = false
)

/**
 * Manages ZVE10-Plugin SD card creative assets via Android SAF (`DocumentsContract`):
 *  - Filter bundles (`.zplook`, magic `ZPLOOK01`) -> `/ZVP/`
 *  - Pose guide bundles (`.zppose`, magic `ZPPOS01\0` + CRC32, <= 2 MiB) & loose `.png`/`.jpg` (<= 4 MiB) -> `/ZVP/POSES/`
 *
 * Supports dynamic upstream catalog sync (`sd_assets_catalog.json` via mirrors + direct ZVP-Share GitHub fallback),
 * unregistered vendor MIME (`application/x-zve10-asset`) so Android SAF never appends `.bin`,
 * magic-byte-first local import (handles browser/WeChat `.zppose.bin` / `.txt` renames & `.zip` archives),
 * and camera firmware limit checks (`ZVP_POSE_MAX_SD_BUNDLES = 16`).
 */
internal object SdAssetManager {
    const val ZVP_SHARE_URL = "https://nolan2628.github.io/ZVP-Share/"
    const val MAX_CAMERA_POSE_BUNDLES = 16
    private const val CATALOG_RAW_URL =
        "https://raw.githubusercontent.com/xiguadoudou/ZV-E10-Installer/main/sd_assets_catalog.json"
    private const val UPSTREAM_POSES_API_URL =
        "https://api.github.com/repos/nolan2628/ZVP-Share/contents/poses"
    private const val LUT_RAW_BASE =
        "https://raw.githubusercontent.com/nolan2628/ZVE10-Plugin/main/assets/lut/"
    private const val POSE_RAW_BASE =
        "https://raw.githubusercontent.com/nolan2628/ZVP-Share/main/poses/"
    private const val SHARE_PAGES_BASE = "https://nolan2628.github.io/ZVP-Share/"
    private const val MAX_ZPPOS_BYTES = 2 * 1024 * 1024      // include/zvp_pose.h: ZVP_POSE_MAX_BUNDLE_BYTES
    private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024      // include/zvp_pose.h: ZVP_POSE_MAX_IMG_BYTES
    private const val MAX_ZPLOOK_BYTES = 4 * 1024 * 1024
    private const val MAX_DOWNLOAD_BYTES = 8 * 1024 * 1024
    private const val MAX_ZIP_BYTES = 16 * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 24
    private const val FAST_CACHE_LIMIT = 512 * 1024L
    // Unregistered vendor MIME prevents Android ExternalStorageProvider from appending ".bin"
    private const val CUSTOM_BINARY_MIME = "application/x-zve10-asset"

    val FALLBACK_LUT_PACKS: List<OnlineSdPack> = listOf(
        OnlineSdPack(
            id = "lut-vlog-alchemy",
            kind = SdAssetKind.LUT,
            title = "Vlog 炼金术精选（11 款）",
            subtitle = "上游官方附加滤镜包（Leica / 胶片 / 日系通透等）",
            fileName = "zvp_vlog_alchemy_11.zplook",
            rawUrl = "${LUT_RAW_BASE}zvp_vlog_alchemy_11.zplook",
            sizeLabel = "29 KB",
            sizeBytes = 29244,
            recommended = true
        ),
        OnlineSdPack(
            id = "lut-default-v2",
            kind = SdAssetKind.LUT,
            title = "官方默认 V2 完整包（56 款）",
            subtitle = "新版标定全系 56 款（索尼/富士/理光/松下/宾得/莱卡/ARRI/哈苏）",
            fileName = "zvp_default.zplook",
            rawUrl = "${LUT_RAW_BASE}zvp_default.zplook",
            sizeLabel = "174 KB",
            sizeBytes = 177980
        ),
        OnlineSdPack(
            id = "lut-classic-v1",
            kind = SdAssetKind.LUT,
            title = "官方经典 V1 完整包（56 款）",
            subtitle = "经典 V1 风格 56 款（精简版若裁剪 V1 可通过 SD 热加载）",
            fileName = "zvp_v1.zplook",
            rawUrl = "${LUT_RAW_BASE}zvp_v1.zplook",
            sizeLabel = "142 KB",
            sizeBytes = 145852
        ),
        OnlineSdPack(
            id = "lut-community-all",
            kind = SdAssetKind.LUT,
            title = "ZVP-Share 社区精选合集（21 款）",
            subtitle = "上游社区滤镜实时汇总包（电影感 / 胶片 / 人像）",
            fileName = "zve10_community_all.zplook",
            rawUrl = "${SHARE_PAGES_BASE}bundles/zve10_community_all.zplook",
            sizeLabel = "53 KB",
            sizeBytes = 54712,
            recommended = true
        )
    )

    val FALLBACK_POSE_PACKS: List<OnlineSdPack> = listOf(
        OnlineSdPack(
            id = "tangshuipian-cute-girl",
            kind = SdAssetKind.POSE,
            title = "清甜少女（15 姿）",
            subtitle = "Custom · 适合可爱风格的少女姿势 · ≤512KB RAM 秒切",
            fileName = "tangshuipian-cute-girl.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-cute-girl/bundle.zppose",
            sizeLabel = "143 KB",
            sizeBytes = 146024,
            viewCount = 15,
            category = "Custom",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-feisty",
            kind = SdAssetKind.POSE,
            title = "飒爽御姐姿势（16 姿）",
            subtitle = "Custom · 适合御姐风格的人像姿势 · ≤512KB RAM 秒切",
            fileName = "tangshuipian-feisty.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-feisty/bundle.zppose",
            sizeLabel = "163 KB",
            sizeBytes = 166934,
            viewCount = 16,
            category = "Custom",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-hanfu-cute",
            kind = SdAssetKind.POSE,
            title = "汉服拍照姿势（30 姿）",
            subtitle = "Custom · 汉服拍照姿势，适合可爱风格 · ≤512KB RAM 秒切",
            fileName = "tangshuipian-hanfu-cute.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-hanfu-cute/bundle.zppose",
            sizeLabel = "344 KB",
            sizeBytes = 352564,
            viewCount = 30,
            category = "Custom",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-hanfu-gentle",
            kind = SdAssetKind.POSE,
            title = "汉服姿势温婉风格（16 姿）",
            subtitle = "Custom · 适合汉服姿势拍照，温婉文静风格 · ≤512KB RAM 秒切",
            fileName = "tangshuipian-hanfu-gentle.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-hanfu-gentle/bundle.zppose",
            sizeLabel = "151 KB",
            sizeBytes = 154525,
            viewCount = 16,
            category = "Custom",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-mannequin-01",
            kind = SdAssetKind.POSE,
            title = "糖水片美姿3 极简素体线稿 01（56 姿）",
            subtitle = "Full · 全身竖拍双层 3D 素体线稿 · ≤512KB RAM 秒切",
            fileName = "tangshuipian-mannequin-01.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-mannequin-01/bundle.zppose",
            sizeLabel = "302 KB",
            sizeBytes = 309643,
            viewCount = 56,
            category = "Full",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-mannequin-02",
            kind = SdAssetKind.POSE,
            title = "糖水片美姿3 极简素体线稿 02（50 姿）",
            subtitle = "Full · 全身竖拍双层 3D 素体线稿 · ≤512KB RAM 秒切",
            fileName = "tangshuipian-mannequin-02.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-mannequin-02/bundle.zppose",
            sizeLabel = "305 KB",
            sizeBytes = 312513,
            viewCount = 50,
            category = "Full",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-shinei-full",
            kind = SdAssetKind.POSE,
            title = "室内全身（30 姿）",
            subtitle = "Full · 室内全身姿势 · ≤512KB RAM 秒切",
            fileName = "tangshuipian-shinei-full.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-shinei-full/bundle.zppose",
            sizeLabel = "283 KB",
            sizeBytes = 289756,
            viewCount = 30,
            category = "Full",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-shinei-half",
            kind = SdAssetKind.POSE,
            title = "室内半身（15 姿）",
            subtitle = "Half · 室内半身姿势 · ≤512KB RAM 秒切",
            fileName = "tangshuipian-shinei-half.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-shinei-half/bundle.zppose",
            sizeLabel = "189 KB",
            sizeBytes = 193654,
            viewCount = 15,
            category = "Half",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-spring",
            kind = SdAssetKind.POSE,
            title = "室外春天姿势（20 姿）",
            subtitle = "Custom · 室外春日人像姿势 · ≤512KB RAM 秒切",
            fileName = "tangshuipian-spring.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-spring/bundle.zppose",
            sizeLabel = "270 KB",
            sizeBytes = 276229,
            viewCount = 20,
            category = "Custom",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-summer",
            kind = SdAssetKind.POSE,
            title = "室外夏天拍照姿势（23 姿）",
            subtitle = "Custom · 户外夏季拍照姿势 · ≤512KB RAM 秒切",
            fileName = "tangshuipian-summer.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-summer/bundle.zppose",
            sizeLabel = "266 KB",
            sizeBytes = 272118,
            viewCount = 23,
            category = "Custom",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-winter",
            kind = SdAssetKind.POSE,
            title = "室外冬天雪景姿势（18 姿）",
            subtitle = "Custom · 室外雪景姿势，适合近距离姿势 · ≤512KB RAM 秒切",
            fileName = "tangshuipian-winter.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-winter/bundle.zppose",
            sizeLabel = "177 KB",
            sizeBytes = 180871,
            viewCount = 18,
            category = "Custom",
            recommended = true
        )
    )

    // Backwards-compatible aliases
    val OFFICIAL_LUT_PACKS: List<OnlineSdPack> get() = FALLBACK_LUT_PACKS
    val OFFICIAL_POSE_PACKS: List<OnlineSdPack> get() = FALLBACK_POSE_PACKS

    private fun isAllowedAssetUrl(url: String): Boolean =
        url.startsWith("https://raw.githubusercontent.com/nolan2628/") ||
            url.startsWith("https://nolan2628.github.io/ZVP-Share/")

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> "${(bytes + 512) / 1024} KB"
        bytes > 0 -> "$bytes B"
        else -> ""
    }

    internal fun parseCatalogJson(raw: String, sourceLabel: String): SdAssetsCatalog {
        val obj = JSONObject(raw)
        val schema = obj.optInt("schema_version", 1)
        if (schema != 1) throw ReleaseProblem("不支持的素材清单 schema v$schema")
        val version = obj.optString("catalog_version", "")

        fun parseList(arr: JSONArray?, kind: SdAssetKind): List<OnlineSdPack> {
            if (arr == null) return emptyList()
            val out = mutableListOf<OnlineSdPack>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id", "").trim()
                val title = item.optString("title", "").trim()
                val fileName = item.optString("file_name", "").trim()
                val rawUrl = item.optString("raw_url", "").trim()
                if (id.isEmpty() || title.isEmpty() || fileName.isEmpty() || !isAllowedAssetUrl(rawUrl)) continue
                val sizeBytes = item.optLong("size_bytes", 0L)
                val sizeLabel = item.optString("size_label", "").ifBlank { formatSize(sizeBytes) }
                val rec = if (item.has("recommended")) item.optBoolean("recommended", false)
                else (kind == SdAssetKind.POSE && sizeBytes in 1..FAST_CACHE_LIMIT)
                out.add(
                    OnlineSdPack(
                        id = id,
                        kind = kind,
                        title = title,
                        subtitle = item.optString("subtitle", ""),
                        fileName = fileName,
                        rawUrl = rawUrl,
                        sizeLabel = sizeLabel,
                        sizeBytes = sizeBytes,
                        viewCount = item.optInt("view_count", 0),
                        category = item.optString("category", ""),
                        recommended = rec
                    )
                )
            }
            return out
        }

        val luts = parseList(obj.optJSONArray("luts"), SdAssetKind.LUT).ifEmpty { FALLBACK_LUT_PACKS }
        val poses = parseList(obj.optJSONArray("poses"), SdAssetKind.POSE)
        if (poses.isEmpty()) throw ReleaseProblem("云端素材清单缺少姿势列表")
        return SdAssetsCatalog(
            catalogVersion = version,
            sourceLabel = sourceLabel,
            luts = luts,
            poses = poses
        )
    }

    fun loadBuiltInCatalog(context: Context): SdAssetsCatalog {
        return runCatching {
            val raw = context.assets.open("default_sd_assets.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseCatalogJson(raw, "内置清单")
        }.getOrElse { SdAssetsCatalog() }
    }

    internal fun parseUpstreamPosesDirJson(raw: String, existing: Map<String, OnlineSdPack>): List<OnlineSdPack> {
        val arr = JSONArray(raw)
        val out = mutableListOf<OnlineSdPack>()
        val validId = Regex("[A-Za-z0-9._-]{1,64}")
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("type") != "dir") continue
            val pid = item.optString("name", "").trim()
            if (!validId.matches(pid)) continue
            val known = existing[pid]
            if (known != null) {
                out.add(known)
            } else {
                out.add(
                    OnlineSdPack(
                        id = pid,
                        kind = SdAssetKind.POSE,
                        title = pid,
                        subtitle = "上游 ZVP-Share 新增姿势包（实时发现）",
                        fileName = "$pid.zppose",
                        rawUrl = "${POSE_RAW_BASE}$pid/bundle.zppose",
                        sizeLabel = "实时",
                        recommended = true
                    )
                )
            }
        }
        return out.sortedWith(compareBy<OnlineSdPack> { !it.recommended }.thenBy { it.id })
    }

    /**
     * Fetches the latest live SD assets catalog:
     *  1. Compact `sd_assets_catalog.json` (~7 KB) via user's GitHub mirror policy + direct.
     *  2. Direct GitHub API fallback on `nolan2628/ZVP-Share/contents/poses` if repo catalog fails.
     *  3. Built-in `assets/default_sd_assets.json` if completely offline.
     */
    fun fetchLatestCatalog(
        context: Context,
        mode: DownloadMode,
        customMirror: String,
        openConn: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }
    ): SdAssetsCatalog {
        val builtIn = loadBuiltInCatalog(context)
        val mirrors = MirrorPolicy.buildList(mode, customMirror)
        val candidates = buildList {
            if (mode == DownloadMode.MIRROR_FIRST) {
                for (m in mirrors) add("云端清单（${MirrorPolicy.hostOf(m)}）" to (m + CATALOG_RAW_URL))
                add("云端清单（GitHub 直连）" to CATALOG_RAW_URL)
            } else {
                add("云端清单（GitHub 直连）" to CATALOG_RAW_URL)
                for (m in mirrors) add("云端清单（${MirrorPolicy.hostOf(m)}）" to (m + CATALOG_RAW_URL))
            }
        }
        for ((label, urlStr) in candidates) {
            try {
                val bytes = fetchBytes(urlStr, openConn, maxBytes = 512 * 1024)
                return parseCatalogJson(bytes.toString(Charsets.UTF_8), label)
            } catch (_: Exception) {
                // try next mirror
            }
        }
        // Tier 2: direct upstream GitHub directory discovery
        try {
            val bytes = fetchBytes(UPSTREAM_POSES_API_URL, openConn, maxBytes = 512 * 1024)
            val existingById = builtIn.poses.associateBy { it.id }
            val livePoses = parseUpstreamPosesDirJson(bytes.toString(Charsets.UTF_8), existingById)
            if (livePoses.isNotEmpty()) {
                return builtIn.copy(
                    sourceLabel = "上游 ZVP-Share 实时列表（${livePoses.size} 套）",
                    poses = livePoses
                )
            }
        } catch (_: Exception) {
            // offline fallback
        }
        return builtIn.copy(sourceLabel = "内置离线清单（联网点刷新可同步上游最新）")
    }

    private fun isZpLookMagic(bytes: ByteArray): Boolean =
        bytes.size >= 8 && String(bytes, 0, 8, Charsets.US_ASCII) == "ZPLOOK01"

    private fun isZpPoseMagic(bytes: ByteArray): Boolean =
        bytes.size >= 8 &&
            bytes[0] == 'Z'.code.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'P'.code.toByte() &&
            bytes[3] == 'O'.code.toByte() &&
            bytes[4] == 'S'.code.toByte() &&
            bytes[5] == '0'.code.toByte() &&
            bytes[6] == '1'.code.toByte() &&
            bytes[7] == 0.toByte()

    private fun isPngMagic(bytes: ByteArray): Boolean =
        bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4e.toByte() &&
            bytes[3] == 0x47.toByte()

    private fun isJpgMagic(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0xff.toByte() &&
            bytes[1] == 0xd8.toByte() &&
            bytes[2] == 0xff.toByte()

    private fun isZipMagic(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4b.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()

    /** Verifies exact ZV-E10 `zvp_pose_parse_bundle_header()` (32-byte header + IEEE CRC32). */
    private fun verifyZpPoseHeader(fileName: String, bytes: ByteArray) {
        if (bytes.size < 32) {
            throw ReleaseProblem("$fileName 文件过短（${bytes.size} 字节），不是完整的 ZPPOS01 姿势包")
        }
        if (bytes.size > MAX_ZPPOS_BYTES) {
            throw ReleaseProblem("$fileName 超过相机 2 MiB 上限（当前 ${formatSize(bytes.size.toLong())}）")
        }
        val bb = ByteBuffer.wrap(bytes, 0, 32).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.getInt(8)
        val count = bb.getShort(12).toInt() and 0xffff
        val width = bb.getShort(14).toInt() and 0xffff
        val height = bb.getShort(16).toInt() and 0xffff
        val headerCrc = bb.getInt(28).toLong() and 0xffffffffL
        val calcCrc = CRC32().apply { update(bytes, 0, 28) }.value
        if (version != 1 || width != 640 || height != 480 || count !in 1..255 || calcCrc != headerCrc) {
            throw ReleaseProblem("$fileName 的 ZPPOS01 包头或 CRC32 校验未通过（文件可能损坏或不完整）")
        }
    }

    /**
     * Validates asset bytes against camera firmware format & size limits, and normalizes
     * the target filename based on binary magic bytes so Android browser/WeChat renames
     * like `pose.zppose.bin` or `look.zplook.txt` are restored to clean `.zppose`/`.zplook`.
     */
    internal fun validateAndNormalizeName(kind: SdAssetKind, rawFileName: String, bytes: ByteArray): String {
        val cleaned = sanitizeFileName(rawFileName, if (kind == SdAssetKind.LUT) "custom.zplook" else "custom.zppose")
        val lower = cleaned.lowercase(Locale.ROOT)
        if (bytes.size < 16) {
            throw ReleaseProblem("文件大小异常（${bytes.size} 字节）：$cleaned")
        }
        return when (kind) {
            SdAssetKind.LUT -> {
                if (!isZpLookMagic(bytes)) {
                    throw ReleaseProblem("$cleaned 不是有效的 ZPLOOK01 滤镜包（文件头不匹配）")
                }
                if (bytes.size > MAX_ZPLOOK_BYTES) {
                    throw ReleaseProblem("$cleaned 超过 4 MiB 上限")
                }
                normalizeExtension(cleaned, ".zplook", listOf(".zplook"))
            }
            SdAssetKind.POSE -> {
                when {
                    isZpPoseMagic(bytes) -> {
                        verifyZpPoseHeader(cleaned, bytes)
                        normalizeExtension(cleaned, ".zppose", listOf(".zppose"))
                    }
                    isPngMagic(bytes) -> {
                        if (bytes.size > MAX_IMAGE_BYTES) {
                            throw ReleaseProblem("$cleaned 超过相机 4 MiB 图片上限")
                        }
                        normalizeExtension(cleaned, ".png", listOf(".png"))
                    }
                    isJpgMagic(bytes) -> {
                        if (bytes.size > MAX_IMAGE_BYTES) {
                            throw ReleaseProblem("$cleaned 超过相机 4 MiB 图片上限")
                        }
                        normalizeExtension(cleaned, ".jpg", listOf(".jpg", ".jpeg"))
                    }
                    lower.endsWith(".zppose") ->
                        throw ReleaseProblem("$cleaned 不是有效的 ZPPOS01 姿势线稿包（文件头不匹配）")
                    lower.endsWith(".png") ->
                        throw ReleaseProblem("$cleaned 不是有效的 PNG 图片")
                    lower.endsWith(".jpg") || lower.endsWith(".jpeg") ->
                        throw ReleaseProblem("$cleaned 不是有效的 JPG 图片")
                    else ->
                        throw ReleaseProblem("姿势线稿仅支持 .zppose、.png 或 .jpg 文件（当前：$cleaned）")
                }
            }
        }
    }

    /** Backwards-compatible wrapper used by download & unit tests. */
    internal fun validateBytes(kind: SdAssetKind, fileName: String, bytes: ByteArray) {
        val lower = fileName.lowercase(Locale.ROOT)
        when (kind) {
            SdAssetKind.LUT -> if (!lower.endsWith(".zplook")) {
                throw ReleaseProblem("滤镜包仅支持 .zplook 格式（当前：$fileName）")
            }
            SdAssetKind.POSE -> if (!lower.endsWith(".zppose") && !lower.endsWith(".png") && !lower.endsWith(".jpg") && !lower.endsWith(".jpeg")) {
                throw ReleaseProblem("姿势线稿仅支持 .zppose、.png 或 .jpg 文件（当前：$fileName）")
            }
        }
        validateAndNormalizeName(kind, fileName, bytes)
    }

    private fun normalizeExtension(name: String, preferredExt: String, acceptedExts: List<String>): String {
        val lower = name.lowercase(Locale.ROOT)
        if (acceptedExts.any { lower.endsWith(it) }) return name
        // Strip browser/WeChat appended suffixes like ".bin", ".txt", ".1"
        var stem = name
        for (extra in listOf(".bin", ".txt", ".dat", ".tmp", ".download")) {
            if (stem.lowercase(Locale.ROOT).endsWith(extra)) {
                stem = stem.dropLast(extra.length)
                break
            }
        }
        if (acceptedExts.any { stem.lowercase(Locale.ROOT).endsWith(it) }) return stem
        val base = stem.substringBeforeLast('.').ifBlank { stem }
        return "$base$preferredExt"
    }

    internal fun sanitizeFileName(raw: String, fallback: String): String {
        val cleaned = raw.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .take(96)
        return cleaned.ifBlank { fallback }
    }

    /** Extracts valid asset files from a `.zip` archive (bounded against zip bombs). */
    internal fun extractAssetsFromZip(kind: SdAssetKind, zipBytes: ByteArray): List<Pair<String, ByteArray>> {
        val results = mutableListOf<Pair<String, ByteArray>>()
        var totalUncompressed = 0L
        var scanned = 0
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (scanned < MAX_ZIP_ENTRIES * 4 && results.size < MAX_ZIP_ENTRIES) {
                val entry = zis.nextEntry ?: break
                scanned++
                if (entry.isDirectory) continue
                val baseName = entry.name.substringAfterLast('/').substringAfterLast('\\')
                if (baseName.isBlank() || baseName.startsWith(".") || entry.name.contains("__MACOSX")) continue
                val maxItem = if (kind == SdAssetKind.LUT) MAX_ZPLOOK_BYTES else MAX_IMAGE_BYTES
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var entrySize = 0
                var tooBig = false
                while (true) {
                    val n = zis.read(buf)
                    if (n < 0) break
                    entrySize += n
                    totalUncompressed += n
                    if (entrySize > maxItem || totalUncompressed > MAX_ZIP_BYTES) {
                        tooBig = true
                        break
                    }
                    out.write(buf, 0, n)
                }
                if (tooBig || entrySize < 16) continue
                val data = out.toByteArray()
                val normalized = runCatching { validateAndNormalizeName(kind, baseName, data) }.getOrNull()
                if (normalized != null) {
                    results.add(normalized to data)
                }
            }
        }
        if (results.isEmpty()) {
            val expected = if (kind == SdAssetKind.LUT) ".zplook" else ".zppose / .png / .jpg"
            throw ReleaseProblem("压缩包内未找到有效的 $expected 素材文件")
        }
        return results
    }

    internal fun downloadPack(
        pack: OnlineSdPack,
        mode: DownloadMode,
        customMirror: String,
        openConn: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }
    ): Pair<ByteArray, String> {
        val isGitHubRaw = pack.rawUrl.startsWith("https://raw.githubusercontent.com/") ||
            pack.rawUrl.startsWith("https://github.com/")
        val mirrors = if (isGitHubRaw) MirrorPolicy.buildList(mode, customMirror) else emptyList()
        val candidates = buildList {
            if (mode == DownloadMode.MIRROR_FIRST && mirrors.isNotEmpty()) {
                for (m in mirrors) add(MirrorPolicy.hostOf(m) to (m + pack.rawUrl))
                add("官方直连" to pack.rawUrl)
            } else {
                add("官方直连" to pack.rawUrl)
                for (m in mirrors) add(MirrorPolicy.hostOf(m) to (m + pack.rawUrl))
            }
        }
        val errors = mutableListOf<String>()
        for ((label, urlStr) in candidates) {
            try {
                val bytes = fetchBytes(urlStr, openConn)
                validateBytes(pack.kind, pack.fileName, bytes)
                return bytes to label
            } catch (e: Exception) {
                errors.add("$label：${e.message ?: e.javaClass.simpleName}")
            }
        }
        throw ReleaseProblem("下载 ${pack.title} 失败（${errors.take(2).joinToString("；")}）")
    }

    private fun fetchBytes(
        startUrl: String,
        openConn: (URL) -> HttpsURLConnection,
        maxBytes: Int = MAX_DOWNLOAD_BYTES
    ): ByteArray {
        var current = URL(startUrl)
        var hops = 0
        while (hops++ < 5) {
            val conn = openConn(current).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 6_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", "ZVE10-Installer/${BuildConfig.VERSION_NAME}")
                if (current.host == "api.github.com") {
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
            }
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location") ?: throw ReleaseProblem("重定向缺少地址")
                    val next = URL(current, loc)
                    if (next.protocol != "https") throw ReleaseProblem("拒绝非 HTTPS 重定向")
                    current = next
                    continue
                }
                if (code != 200) throw ReleaseProblem("HTTP $code")
                conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw ReleaseProblem("文件超过 ${formatSize(maxBytes.toLong())} 上限")
                        out.write(buf, 0, n)
                    }
                    return out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
        }
        throw ReleaseProblem("重定向次数过多")
    }

    private data class DocEntry(val docId: String, val name: String, val mime: String, val size: Long)

    private fun listChildren(context: Context, treeUri: Uri, parentDocId: String): List<DocEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val out = mutableListOf<DocEntry>()
        context.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            while (c.moveToNext()) {
                val id = if (idIdx >= 0) c.getString(idIdx) else null
                val name = if (nameIdx >= 0) c.getString(nameIdx) else null
                val mime = if (mimeIdx >= 0) c.getString(mimeIdx) else ""
                val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L
                if (!id.isNullOrBlank() && !name.isNullOrBlank()) {
                    out.add(DocEntry(id, name, mime ?: "", size))
                }
            }
        }
        return out
    }

    private fun findSubDir(context: Context, treeUri: Uri, parentDocId: String, name: String): String? =
        listChildren(context, treeUri, parentDocId).firstOrNull {
            it.mime == DocumentsContract.Document.MIME_TYPE_DIR && it.name.equals(name, ignoreCase = true)
        }?.docId

    private fun ensureSubDir(context: Context, treeUri: Uri, parentDocId: String, name: String): String {
        findSubDir(context, treeUri, parentDocId, name)?.let { return it }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(
            context.contentResolver,
            parentUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            name
        ) ?: throw IllegalStateException("无法在 SD 卡创建目录 $name，请确认 SD 卡未写保护。")
        return DocumentsContract.getDocumentId(created)
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private enum class SelectedScope { SD_ROOT, ZVP_DIR, POSES_DIR }

    private fun detectSelectedScope(rootDocId: String): SelectedScope {
        val rel = rootDocId.substringAfter(':', "").trim('/').uppercase(Locale.ROOT)
        return when {
            rel == "ZVP/POSES" || rel.endsWith("/ZVP/POSES") -> SelectedScope.POSES_DIR
            rel == "ZVP" || rel.endsWith("/ZVP") -> SelectedScope.ZVP_DIR
            else -> SelectedScope.SD_ROOT
        }
    }

    private fun labelForTree(treeUri: Uri): String {
        val rawId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrDefault("")
        return when {
            rawId.startsWith("primary:") -> "手机内部存储（请改选外接相机 SD 卡根目录）"
            rawId.isNotBlank() -> rawId.trimEnd(':')
            else -> "已选目录"
        }
    }

    fun inspectSdAssets(
        context: Context,
        treeUri: Uri,
        catalog: SdAssetsCatalog = loadBuiltInCatalog(context),
        statusMessage: String = "",
        isError: Boolean = false
    ): SdAssetsState {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val scope = detectSelectedScope(rootDocId)
        val zvpDocId = when (scope) {
            SelectedScope.SD_ROOT -> findSubDir(context, treeUri, rootDocId, "ZVP")
            SelectedScope.ZVP_DIR -> rootDocId
            SelectedScope.POSES_DIR -> null
        }
        val luts = if (zvpDocId != null) {
            listChildren(context, treeUri, zvpDocId)
                .filter { it.mime != DocumentsContract.Document.MIME_TYPE_DIR && it.name.lowercase(Locale.ROOT).endsWith(".zplook") }
                .map { SdStoredItem(it.docId, it.name, SdAssetKind.LUT, it.size) }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
        } else emptyList()

        val posesDocId = when (scope) {
            SelectedScope.POSES_DIR -> rootDocId
            SelectedScope.ZVP_DIR -> findSubDir(context, treeUri, rootDocId, "POSES")
            SelectedScope.SD_ROOT -> zvpDocId?.let { findSubDir(context, treeUri, it, "POSES") }
        }
        val poses = if (posesDocId != null) {
            listChildren(context, treeUri, posesDocId)
                .filter {
                    if (it.mime == DocumentsContract.Document.MIME_TYPE_DIR) return@filter false
                    val l = it.name.lowercase(Locale.ROOT)
                    l.endsWith(".zppose") || l.endsWith(".png") || l.endsWith(".jpg") || l.endsWith(".jpeg")
                }
                .map { SdStoredItem(it.docId, it.name, SdAssetKind.POSE, it.size) }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
        } else emptyList()

        return SdAssetsState(
            treeUri = treeUri,
            volumeLabel = labelForTree(treeUri),
            installedLuts = luts,
            installedPoses = poses,
            catalog = catalog,
            busy = false,
            statusMessage = statusMessage,
            isError = isError
        )
    }

    /** Writes verified bytes to `/ZVP/<fileName>` (LUT) or `/ZVP/POSES/<fileName>` (POSE). */
    fun writeAssetToSd(
        context: Context,
        treeUri: Uri,
        kind: SdAssetKind,
        rawFileName: String,
        bytes: ByteArray
    ): String {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        if (rootDocId.startsWith("primary:")) {
            throw ReleaseProblem("当前选中的是手机内部存储，不是相机 SD 卡！请点上方「重新选择目录」，在左侧栏选外接相机 SD 卡根目录。")
        }
        val fileName = validateAndNormalizeName(kind, rawFileName, bytes)
        val scope = detectSelectedScope(rootDocId)
        val targetDirDocId = when (kind) {
            SdAssetKind.LUT -> when (scope) {
                SelectedScope.SD_ROOT -> ensureSubDir(context, treeUri, rootDocId, "ZVP")
                SelectedScope.ZVP_DIR -> rootDocId
                SelectedScope.POSES_DIR -> throw ReleaseProblem("当前选中的是 /ZVP/POSES 子目录，写入滤镜包请重新选择 SD 卡根目录或 /ZVP 目录。")
            }
            SdAssetKind.POSE -> when (scope) {
                SelectedScope.SD_ROOT -> {
                    val zvp = ensureSubDir(context, treeUri, rootDocId, "ZVP")
                    ensureSubDir(context, treeUri, zvp, "POSES")
                }
                SelectedScope.ZVP_DIR -> ensureSubDir(context, treeUri, rootDocId, "POSES")
                SelectedScope.POSES_DIR -> rootDocId
            }
        }

        val cr = context.contentResolver
        // Remove any existing file with the same name (or stale `.bin` twin) so SAF never creates duplicates.
        listChildren(context, treeUri, targetDirDocId)
            .filter {
                it.mime != DocumentsContract.Document.MIME_TYPE_DIR &&
                    (it.name.equals(fileName, ignoreCase = true) ||
                        it.name.equals("$fileName.bin", ignoreCase = true))
            }
            .forEach { old ->
                runCatching {
                    DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(treeUri, old.docId))
                }
            }

        val lowerName = fileName.lowercase(Locale.ROOT)
        val primaryMime = when {
            lowerName.endsWith(".png") -> "image/png"
            lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") -> "image/jpeg"
            else -> CUSTOM_BINARY_MIME
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, targetDirDocId)
        var docUri = runCatching {
            DocumentsContract.createDocument(cr, parentUri, primaryMime, fileName)
        }.getOrNull() ?: DocumentsContract.createDocument(cr, parentUri, "application/octet-stream", fileName)
            ?: throw ReleaseProblem("无法在 SD 卡 ${kind.folderPath} 创建文件 $fileName，请检查写保护状态。")

        // Verify Android SAF did not silently append ".bin"
        var actualName = queryDisplayName(context, docUri)
        if (actualName != null && !actualName.equals(fileName, ignoreCase = true)) {
            runCatching {
                DocumentsContract.renameDocument(cr, docUri, fileName)?.let {
                    docUri = it
                    actualName = queryDisplayName(context, docUri)
                }
            }
        }

        cr.openOutputStream(docUri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: cr.openOutputStream(docUri, "w")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: throw ReleaseProblem("无法写入文件流：$fileName")

        val finalName = actualName ?: queryDisplayName(context, docUri) ?: fileName
        val expectedExt = "." + fileName.substringAfterLast('.')
        if (!finalName.lowercase(Locale.ROOT).endsWith(expectedExt.lowercase(Locale.ROOT))) {
            throw ReleaseProblem("系统文件服务强行将文件名改成了 $finalName（相机只识别 $expectedExt 后缀），请在手机文件管理器手动去掉多余后缀。")
        }
        return finalName
    }

    fun importLocalUrisToSd(
        context: Context,
        treeUri: Uri,
        kind: SdAssetKind,
        uris: List<Uri>,
        catalog: SdAssetsCatalog = loadBuiltInCatalog(context)
    ): SdAssetsState {
        if (uris.isEmpty()) return inspectSdAssets(context, treeUri, catalog)
        val written = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (uri in uris) {
            val name = queryDisplayName(context, uri)
                ?: if (kind == SdAssetKind.LUT) "import.zplook" else "import.zppose"
            try {
                val maxRead = if (name.lowercase(Locale.ROOT).endsWith(".zip")) MAX_ZIP_BYTES else MAX_IMAGE_BYTES
                val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                    CustomPluginStore.readBounded(input, maxRead)
                } ?: throw ReleaseProblem("无法读取所选文件")
                if (isZipMagic(bytes)) {
                    val extracted = extractAssetsFromZip(kind, bytes)
                    for ((entryName, entryBytes) in extracted) {
                        val saved = writeAssetToSd(context, treeUri, kind, entryName, entryBytes)
                        written.add(saved)
                    }
                } else {
                    val saved = writeAssetToSd(context, treeUri, kind, name, bytes)
                    written.add(saved)
                }
            } catch (e: Exception) {
                failed.add("$name（${e.message ?: "写入失败"}）")
            }
        }
        val refreshed = inspectSdAssets(context, treeUri, catalog)
        val bundleCount = refreshed.installedPoses.count { it.name.lowercase(Locale.ROOT).endsWith(".zppose") }
        val msg = buildString {
            if (written.isNotEmpty()) append("已写入 ${kind.folderPath}：${written.joinToString("、")}。")
            if (kind == SdAssetKind.POSE && bundleCount > MAX_CAMERA_POSE_BUNDLES) {
                append("\n⚠️ 当前 /ZVP/POSES/ 内已有 $bundleCount 个 .zppose 包，相机最多识别 $MAX_CAMERA_POSE_BUNDLES 个，请删除多余包以免无法显示。")
            }
            if (failed.isNotEmpty()) {
                if (isNotEmpty()) append("\n")
                append("未写入：${failed.joinToString("；")}")
            }
            if (written.isNotEmpty()) append("\n请先在手机安全弹出 SD 卡再拔线。")
        }
        return refreshed.copy(statusMessage = msg, isError = written.isEmpty() && failed.isNotEmpty())
    }

    fun deleteStoredItem(
        context: Context,
        treeUri: Uri,
        item: SdStoredItem,
        catalog: SdAssetsCatalog = loadBuiltInCatalog(context)
    ): SdAssetsState {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, item.docId)
        val ok = runCatching { DocumentsContract.deleteDocument(context.contentResolver, docUri) }.getOrDefault(false)
        val msg = if (ok) "已从 SD 卡 ${item.kind.folderPath} 删除 ${item.name}。" else "删除 ${item.name} 失败，请检查 SD 卡是否写保护。"
        return inspectSdAssets(context, treeUri, catalog, statusMessage = msg, isError = !ok)
    }
}
