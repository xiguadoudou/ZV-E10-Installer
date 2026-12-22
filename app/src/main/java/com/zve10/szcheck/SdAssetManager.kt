package com.zve10.szcheck

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.net.URL
import java.util.Locale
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
    val recommended: Boolean = false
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
    val busy: Boolean = false,
    val progressText: String = "",
    val statusMessage: String = "",
    val isError: Boolean = false
)

/**
 * Manages ZVE10-Plugin SD card creative assets via Android SAF (`DocumentsContract`):
 *  - Filter bundles (`.zplook`, magic `ZPLOOK01`) -> `/ZVP/`
 *  - Pose guide bundles (`.zppose`, magic `ZPPOS01\0`) & loose `.png`/`.jpg` -> `/ZVP/POSES/`
 *
 * Requires neither Root nor Shizuku across Android 8–17, and downloads official/community
 * packs using the user's configured GitHub mirror policy with strict binary header checks.
 */
internal object SdAssetManager {
    const val ZVP_SHARE_URL = "https://nolan2628.github.io/ZVP-Share/"
    private const val LUT_RAW_BASE = "https://raw.githubusercontent.com/nolan2628/ZVE10-Plugin/main/assets/lut/"
    private const val POSE_RAW_BASE = "https://raw.githubusercontent.com/nolan2628/ZVP-Share/main/poses/"
    private const val MAX_ASSET_BYTES = 16 * 1024 * 1024

    val OFFICIAL_LUT_PACKS: List<OnlineSdPack> = listOf(
        OnlineSdPack(
            id = "lut-vlog-alchemy",
            kind = SdAssetKind.LUT,
            title = "Vlog 炼金术精选（11 款）",
            subtitle = "上游官方附加滤镜包（Leica / 胶片 / 日系通透等）",
            fileName = "zvp_vlog_alchemy_11.zplook",
            rawUrl = "${LUT_RAW_BASE}zvp_vlog_alchemy_11.zplook",
            sizeLabel = "29 KB",
            recommended = true
        ),
        OnlineSdPack(
            id = "lut-default-v2",
            kind = SdAssetKind.LUT,
            title = "官方默认 V2 完整包（56 款）",
            subtitle = "新版标定全系 56 款（索尼/富士/理光/松下/宾得/莱卡/ARRI/哈苏）",
            fileName = "zvp_default.zplook",
            rawUrl = "${LUT_RAW_BASE}zvp_default.zplook",
            sizeLabel = "174 KB"
        ),
        OnlineSdPack(
            id = "lut-classic-v1",
            kind = SdAssetKind.LUT,
            title = "官方经典 V1 完整包（56 款）",
            subtitle = "经典 V1 风格 56 款（精简版若裁剪 V1 可通过 SD 热加载）",
            fileName = "zvp_v1.zplook",
            rawUrl = "${LUT_RAW_BASE}zvp_v1.zplook",
            sizeLabel = "142 KB"
        )
    )

    val OFFICIAL_POSE_PACKS: List<OnlineSdPack> = listOf(
        OnlineSdPack(
            id = "starter-half-grace",
            kind = SdAssetKind.POSE,
            title = "半身柔光人像（官方入门）",
            subtitle = "竖拍 3 视角半身套组 · 适合 50/85mm 自然光",
            fileName = "starter-half-grace.zppose",
            rawUrl = "${POSE_RAW_BASE}starter-half-grace/bundle.zppose",
            sizeLabel = "13 KB",
            recommended = true
        ),
        OnlineSdPack(
            id = "starter-closeup-mood",
            kind = SdAssetKind.POSE,
            title = "情绪头肩特写（官方入门）",
            subtitle = "头肩近景情绪构图 · ≤512KB RAM 秒切",
            fileName = "starter-closeup-mood.zppose",
            rawUrl = "${POSE_RAW_BASE}starter-closeup-mood/bundle.zppose",
            sizeLabel = "16 KB",
            recommended = true
        ),
        OnlineSdPack(
            id = "starter-full-stride",
            kind = SdAssetKind.POSE,
            title = "全身氛围站姿（官方入门）",
            subtitle = "全身走路与站姿构图引导 · RAM 秒切",
            fileName = "starter-full-stride.zppose",
            rawUrl = "${POSE_RAW_BASE}starter-full-stride/bundle.zppose",
            sizeLabel = "14 KB",
            recommended = true
        ),
        OnlineSdPack(
            id = "starter-sit-cafe",
            kind = SdAssetKind.POSE,
            title = "咖啡馆松弛坐姿（官方入门）",
            subtitle = "室内桌面与咖啡馆坐姿引导 · RAM 秒切",
            fileName = "starter-sit-cafe.zppose",
            rawUrl = "${POSE_RAW_BASE}starter-sit-cafe/bundle.zppose",
            sizeLabel = "14 KB",
            recommended = true
        ),
        OnlineSdPack(
            id = "starter-couple-cinema",
            kind = SdAssetKind.POSE,
            title = "双人电影感互动（官方入门）",
            subtitle = "情侣/双人走位互动构图 · RAM 秒切",
            fileName = "starter-couple-cinema.zppose",
            rawUrl = "${POSE_RAW_BASE}starter-couple-cinema/bundle.zppose",
            sizeLabel = "16 KB",
            recommended = true
        ),
        OnlineSdPack(
            id = "starter-street-rule3",
            kind = SdAssetKind.POSE,
            title = "横幅街拍三分构图（官方入门）",
            subtitle = "横构图街头人物与环境关系 · RAM 秒切",
            fileName = "starter-street-rule3.zppose",
            rawUrl = "${POSE_RAW_BASE}starter-street-rule3/bundle.zppose",
            sizeLabel = "12 KB",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-mannequin-01",
            kind = SdAssetKind.POSE,
            title = "糖水片美姿 3 · 极简素体 01（56 姿）",
            subtitle = "全身竖拍双层 3D 素体线稿 · 302 KB（≤512KB 秒切推荐）",
            fileName = "tangshuipian-mannequin-01.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-mannequin-01/bundle.zppose",
            sizeLabel = "302 KB",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-mannequin-02",
            kind = SdAssetKind.POSE,
            title = "糖水片美姿 3 · 极简素体 02",
            subtitle = "全身竖拍双层 3D 素体线稿 · 305 KB（≤512KB 秒切推荐）",
            fileName = "tangshuipian-mannequin-02.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-mannequin-02/bundle.zppose",
            sizeLabel = "305 KB",
            recommended = true
        ),
        OnlineSdPack(
            id = "tangshuipian-meizi3-01",
            kind = SdAssetKind.POSE,
            title = "糖水片美姿 3 · 高细节线稿 01（140 姿）",
            subtitle = "含五官发丝衣褶的高细节人像线稿（体积较大，按需勾选）",
            fileName = "tangshuipian-meizi3-01.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-meizi3-01/bundle.zppose",
            sizeLabel = "1.77 MB"
        ),
        OnlineSdPack(
            id = "tangshuipian-meizi3-02",
            kind = SdAssetKind.POSE,
            title = "糖水片美姿 3 · 高细节线稿 02",
            subtitle = "糖水片美姿 3 系列第 2 包",
            fileName = "tangshuipian-meizi3-02.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-meizi3-02/bundle.zppose",
            sizeLabel = "1.76 MB"
        ),
        OnlineSdPack(
            id = "tangshuipian-meizi3-03",
            kind = SdAssetKind.POSE,
            title = "糖水片美姿 3 · 高细节线稿 03",
            subtitle = "糖水片美姿 3 系列第 3 包",
            fileName = "tangshuipian-meizi3-03.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-meizi3-03/bundle.zppose",
            sizeLabel = "1.77 MB"
        ),
        OnlineSdPack(
            id = "tangshuipian-meizi3-04",
            kind = SdAssetKind.POSE,
            title = "糖水片美姿 3 · 高细节线稿 04",
            subtitle = "糖水片美姿 3 系列第 4 包",
            fileName = "tangshuipian-meizi3-04.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-meizi3-04/bundle.zppose",
            sizeLabel = "1.76 MB"
        ),
        OnlineSdPack(
            id = "tangshuipian-meizi3-05",
            kind = SdAssetKind.POSE,
            title = "糖水片美姿 3 · 高细节线稿 05",
            subtitle = "糖水片美姿 3 系列第 5 包",
            fileName = "tangshuipian-meizi3-05.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-meizi3-05/bundle.zppose",
            sizeLabel = "1.77 MB"
        ),
        OnlineSdPack(
            id = "tangshuipian-meizi3-06",
            kind = SdAssetKind.POSE,
            title = "糖水片美姿 3 · 高细节线稿 06",
            subtitle = "糖水片美姿 3 系列第 6 包",
            fileName = "tangshuipian-meizi3-06.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-meizi3-06/bundle.zppose",
            sizeLabel = "1.76 MB"
        ),
        OnlineSdPack(
            id = "tangshuipian-meizi3-07",
            kind = SdAssetKind.POSE,
            title = "糖水片美姿 3 · 高细节线稿 07",
            subtitle = "糖水片美姿 3 系列第 7 包",
            fileName = "tangshuipian-meizi3-07.zppose",
            rawUrl = "${POSE_RAW_BASE}tangshuipian-meizi3-07/bundle.zppose",
            sizeLabel = "1.77 MB"
        )
    )

    internal fun validateBytes(kind: SdAssetKind, fileName: String, bytes: ByteArray) {
        if (bytes.size < 16 || bytes.size > MAX_ASSET_BYTES) {
            throw ReleaseProblem("文件大小异常（${bytes.size} 字节）：$fileName")
        }
        val lower = fileName.lowercase(Locale.ROOT)
        when (kind) {
            SdAssetKind.LUT -> {
                if (!lower.endsWith(".zplook")) {
                    throw ReleaseProblem("滤镜包仅支持 .zplook 格式（当前：$fileName）")
                }
                val head = String(bytes, 0, 8, Charsets.US_ASCII)
                if (head != "ZPLOOK01") {
                    throw ReleaseProblem("$fileName 不是有效的 ZPLOOK01 滤镜包（文件头不匹配）")
                }
            }
            SdAssetKind.POSE -> {
                when {
                    lower.endsWith(".zppose") -> {
                        val ok = bytes[0] == 'Z'.code.toByte() &&
                            bytes[1] == 'P'.code.toByte() &&
                            bytes[2] == 'P'.code.toByte() &&
                            bytes[3] == 'O'.code.toByte() &&
                            bytes[4] == 'S'.code.toByte() &&
                            bytes[5] == '0'.code.toByte() &&
                            bytes[6] == '1'.code.toByte() &&
                            bytes[7] == 0.toByte()
                        if (!ok) {
                            throw ReleaseProblem("$fileName 不是有效的 ZPPOS01 姿势线稿包（文件头不匹配）")
                        }
                    }
                    lower.endsWith(".png") -> {
                        val isPng = bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                            bytes[2] == 0x4e.toByte() && bytes[3] == 0x47.toByte()
                        if (!isPng) throw ReleaseProblem("$fileName 不是有效的 PNG 图片")
                    }
                    lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> {
                        val isJpg = bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte()
                        if (!isJpg) throw ReleaseProblem("$fileName 不是有效的 JPG 图片")
                    }
                    else -> throw ReleaseProblem("姿势线稿仅支持 .zppose、.png 或 .jpg 文件（当前：$fileName）")
                }
            }
        }
    }

    internal fun sanitizeFileName(raw: String, fallback: String): String {
        val cleaned = raw.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .take(96)
        return cleaned.ifBlank { fallback }
    }

    internal fun downloadPack(
        pack: OnlineSdPack,
        mode: DownloadMode,
        customMirror: String,
        openConn: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }
    ): Pair<ByteArray, String> {
        val mirrors = MirrorPolicy.buildList(mode, customMirror)
        val candidates = buildList {
            if (mode == DownloadMode.MIRROR_FIRST) {
                for (m in mirrors) add(MirrorPolicy.hostOf(m) to (m + pack.rawUrl))
                add("GitHub 直连" to pack.rawUrl)
            } else {
                add("GitHub 直连" to pack.rawUrl)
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

    private fun fetchBytes(startUrl: String, openConn: (URL) -> HttpsURLConnection): ByteArray {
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
                        if (total > MAX_ASSET_BYTES) throw ReleaseProblem("文件超过 16 MB 上限")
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
        statusMessage: String = "",
        isError: Boolean = false
    ): SdAssetsState {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val zvpDocId = findSubDir(context, treeUri, rootDocId, "ZVP")
        val luts = if (zvpDocId != null) {
            listChildren(context, treeUri, zvpDocId)
                .filter { it.mime != DocumentsContract.Document.MIME_TYPE_DIR && it.name.lowercase(Locale.ROOT).endsWith(".zplook") }
                .map { SdStoredItem(it.docId, it.name, SdAssetKind.LUT, it.size) }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
        } else emptyList()

        val posesDocId = zvpDocId?.let { findSubDir(context, treeUri, it, "POSES") }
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
        val fileName = sanitizeFileName(rawFileName, if (kind == SdAssetKind.LUT) "custom.zplook" else "custom.zppose")
        validateBytes(kind, fileName, bytes)

        val zvpDocId = ensureSubDir(context, treeUri, rootDocId, "ZVP")
        val targetDirDocId = if (kind == SdAssetKind.POSE) {
            ensureSubDir(context, treeUri, zvpDocId, "POSES")
        } else zvpDocId

        val cr = context.contentResolver
        // Remove any existing file with the same name so SAF never creates "name (1).zplook"
        listChildren(context, treeUri, targetDirDocId)
            .filter { it.mime != DocumentsContract.Document.MIME_TYPE_DIR && it.name.equals(fileName, ignoreCase = true) }
            .forEach { old ->
                runCatching {
                    DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(treeUri, old.docId))
                }
            }

        val mime = when {
            fileName.lowercase(Locale.ROOT).endsWith(".png") -> "image/png"
            fileName.lowercase(Locale.ROOT).endsWith(".jpg") || fileName.lowercase(Locale.ROOT).endsWith(".jpeg") -> "image/jpeg"
            else -> "application/octet-stream"
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, targetDirDocId)
        var docUri = DocumentsContract.createDocument(cr, parentUri, mime, fileName)
            ?: throw ReleaseProblem("无法在 SD 卡 ${kind.folderPath} 创建文件 $fileName，请检查写保护状态。")

        // Some Android SAF providers append ".bin" to unknown extensions; rename back cleanly if needed.
        val actualName = queryDisplayName(context, docUri)
        if (actualName != null && !actualName.equals(fileName, ignoreCase = true)) {
            runCatching {
                DocumentsContract.renameDocument(cr, docUri, fileName)?.let { docUri = it }
            }
        }

        cr.openOutputStream(docUri, "w")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: throw ReleaseProblem("无法写入文件流：$fileName")

        return queryDisplayName(context, docUri) ?: fileName
    }

    fun importLocalUrisToSd(
        context: Context,
        treeUri: Uri,
        kind: SdAssetKind,
        uris: List<Uri>
    ): SdAssetsState {
        if (uris.isEmpty()) return inspectSdAssets(context, treeUri)
        val written = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (uri in uris) {
            val name = queryDisplayName(context, uri)
                ?: if (kind == SdAssetKind.LUT) "import.zplook" else "import.zppose"
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                    CustomPluginStore.readBounded(input, MAX_ASSET_BYTES)
                } ?: throw ReleaseProblem("无法读取所选文件")
                val saved = writeAssetToSd(context, treeUri, kind, name, bytes)
                written.add(saved)
            } catch (e: Exception) {
                failed.add("$name（${e.message ?: "写入失败"}）")
            }
        }
        val msg = buildString {
            if (written.isNotEmpty()) append("已写入 ${kind.folderPath}：${written.joinToString("、")}。")
            if (failed.isNotEmpty()) {
                if (isNotEmpty()) append("\n")
                append("未写入：${failed.joinToString("；")}")
            }
            if (written.isNotEmpty()) append("\n请先在手机安全弹出 SD 卡再拔线。")
        }
        return inspectSdAssets(context, treeUri, statusMessage = msg, isError = written.isEmpty() && failed.isNotEmpty())
    }

    fun deleteStoredItem(context: Context, treeUri: Uri, item: SdStoredItem): SdAssetsState {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, item.docId)
        val ok = runCatching { DocumentsContract.deleteDocument(context.contentResolver, docUri) }.getOrDefault(false)
        val msg = if (ok) "已从 SD 卡 ${item.kind.folderPath} 删除 ${item.name}。" else "删除 ${item.name} 失败，请检查 SD 卡是否写保护。"
        return inspectSdAssets(context, treeUri, statusMessage = msg, isError = !ok)
    }
}
