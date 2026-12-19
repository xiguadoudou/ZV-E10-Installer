package com.zve10.szcheck

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.util.Locale

data class SdFlagStatus(
    val treeUri: Uri? = null,
    val volumeLabel: String = "",
    val hasOff: Boolean = false,
    val hasUninstall: Boolean = false,
    val matchedEntries: List<String> = emptyList(),
    val statusMessage: String = "",
    val isError: Boolean = false
)

/**
 * Manages ZVE10-Plugin SD card root safety flags (`ZVP_OFF` / `ZVP_UNINSTALL`) via Android SAF
 * (`DocumentsContract`), requiring neither Root nor Shizuku across Android 8–17.
 *
 * Per upstream `src/zvp_gate.c`, the camera checks `B:/ZVP_OFF`, `B:/ZVP_OFF.TXT`,
 * `B:/ZVP_UNINSTALL`, and `B:/ZVP_UNINSTALL.TXT` in the SD card root.
 */
internal object SdCardTools {
    const val FLAG_OFF = "ZVP_OFF"
    const val FLAG_UNINSTALL = "ZVP_UNINSTALL"

    internal fun isOffFlagName(name: String): Boolean {
        val lower = name.trim().lowercase(Locale.ROOT)
        return lower == "zvp_off" || lower == "zvp_off.txt"
    }

    internal fun isUninstallFlagName(name: String): Boolean {
        val lower = name.trim().lowercase(Locale.ROOT)
        return lower == "zvp_uninstall" || lower == "zvp_uninstall.txt"
    }

    internal fun isManagedFlagName(name: String): Boolean =
        isOffFlagName(name) || isUninstallFlagName(name)

    /**
     * Builds an ACTION_OPEN_DOCUMENT_TREE intent pre-targeted at the mounted removable
     * camera SD card when available on Android 10+ (API 29+).
     */
    fun buildOpenSdTreeIntent(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val sm = context.getSystemService(StorageManager::class.java)
                val vol = sm?.storageVolumes?.firstOrNull {
                    it.isRemovable && !it.isPrimary &&
                        (it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY)
                }
                if (vol != null) return vol.createOpenDocumentTreeIntent()
            }
        }
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
    }

    private data class ChildEntry(val docId: String, val name: String, val mime: String)

    private fun listRootChildren(context: Context, treeUri: Uri): List<ChildEntry> {
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val out = mutableListOf<ChildEntry>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (c.moveToNext()) {
                val id = if (idIdx >= 0) c.getString(idIdx) else null
                val name = if (nameIdx >= 0) c.getString(nameIdx) else null
                val mime = if (mimeIdx >= 0) c.getString(mimeIdx) else ""
                if (!id.isNullOrBlank() && !name.isNullOrBlank()) {
                    out.add(ChildEntry(id, name, mime ?: ""))
                }
            }
        }
        return out
    }

    private fun queryDisplayName(context: Context, docUri: Uri): String? {
        val proj = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        return context.contentResolver.query(docUri, proj, null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun labelForTree(treeUri: Uri): String {
        val rawId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrDefault("")
        return when {
            rawId.startsWith("primary:") -> "手机内部存储（注意：请改选相机 SD 卡根目录）"
            rawId.isNotBlank() -> rawId.trimEnd(':')
            else -> "已选目录"
        }
    }

    fun inspectRoot(context: Context, treeUri: Uri, statusMessage: String = "", isError: Boolean = false): SdFlagStatus {
        val children = listRootChildren(context, treeUri)
        val matched = children.map { it.name }.filter(::isManagedFlagName).sorted()
        return SdFlagStatus(
            treeUri = treeUri,
            volumeLabel = labelForTree(treeUri),
            hasOff = matched.any(::isOffFlagName),
            hasUninstall = matched.any(::isUninstallFlagName),
            matchedEntries = matched,
            statusMessage = statusMessage,
            isError = isError
        )
    }

    /**
     * Writes an empty root marker file (`ZVP_OFF` or `ZVP_UNINSTALL`).
     * Handles Android OEM SAF providers that append `.bin` to extensionless MIME types by
     * falling back cleanly to `ZVP_OFF.TXT` / `ZVP_UNINSTALL.TXT` (both officially supported
     * by upstream `src/zvp_gate.c`).
     */
    fun writeFlag(context: Context, treeUri: Uri, flagBaseName: String): SdFlagStatus {
        require(flagBaseName == FLAG_OFF || flagBaseName == FLAG_UNINSTALL)
        val cr = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        if (treeDocId.startsWith("primary:")) {
            return inspectRoot(
                context, treeUri,
                statusMessage = "当前选中的是手机内置存储，不是相机 SD 卡！请点上方「重新选择目录」，在左侧栏选外接相机 SD 卡根目录。",
                isError = true
            )
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        val existing = listRootChildren(context, treeUri)
        val matcher: (String) -> Boolean = if (flagBaseName == FLAG_OFF) ::isOffFlagName else ::isUninstallFlagName
        val alreadyFile = existing.firstOrNull {
            matcher(it.name) && it.mime != DocumentsContract.Document.MIME_TYPE_DIR
        }
        if (alreadyFile != null) {
            return inspectRoot(context, treeUri, statusMessage = "SD 卡根目录已存在 ${alreadyFile.name}，无需重复写入。")
        }

        // Remove any misnamed directory with the same name so we create a clean empty file
        existing.filter { matcher(it.name) && it.mime == DocumentsContract.Document.MIME_TYPE_DIR }.forEach { dir ->
            runCatching {
                DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(treeUri, dir.docId))
            }
        }

        // 1. Try creating exact extensionless empty file (e.g. ZVP_OFF / ZVP_UNINSTALL)
        var createdName: String? = null
        val firstUri = runCatching {
            DocumentsContract.createDocument(cr, parentUri, "application/octet-stream", flagBaseName)
        }.getOrNull()
        if (firstUri != null) {
            val actual = queryDisplayName(context, firstUri) ?: flagBaseName
            if (matcher(actual)) {
                createdName = actual
            } else {
                // OEM SAF appended `.bin` or unexpected suffix; clean up and create `.TXT` fallback
                runCatching { DocumentsContract.deleteDocument(cr, firstUri) }
            }
        }

        // 2. Fallback: create `<FLAG>.TXT` (officially supported by upstream `zvp_gate.c`)
        if (createdName == null) {
            val txtName = "$flagBaseName.TXT"
            val txtUri = DocumentsContract.createDocument(cr, parentUri, "text/plain", txtName)
                ?: throw IllegalStateException("系统拒绝在该目录创建文件，请确认 SD 卡未写保护且已授权 SD 卡根目录。")
            val actual = queryDisplayName(context, txtUri) ?: txtName
            if (!matcher(actual)) {
                runCatching { DocumentsContract.deleteDocument(cr, txtUri) }
                throw IllegalStateException("系统自动改写了文件名（$actual），请手动在 SD 卡根目录新建空文件 $flagBaseName。")
            }
            createdName = actual
        }

        val actionText = if (flagBaseName == FLAG_OFF) "临时关闭标记" else "彻底卸载标记"
        return inspectRoot(
            context,
            treeUri,
            statusMessage = "已成功写入$actionText（$createdName）。请先在手机安全弹出 SD 卡再拔线，按下方步骤操作相机。"
        )
    }

    /**
     * Deletes all `ZVP_OFF`, `ZVP_OFF.TXT`, `ZVP_UNINSTALL`, `ZVP_UNINSTALL.TXT` entries
     * (whether file or directory) from the SD card root.
     */
    fun deleteAllFlags(context: Context, treeUri: Uri): SdFlagStatus {
        val cr = context.contentResolver
        val existing = listRootChildren(context, treeUri).filter { isManagedFlagName(it.name) }
        if (existing.isEmpty()) {
            return inspectRoot(context, treeUri, statusMessage = "SD 卡根目录当前没有 ZVP_OFF 或 ZVP_UNINSTALL 标记，已处于干净状态。")
        }
        val deleted = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (entry in existing) {
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.docId)
            val ok = runCatching { DocumentsContract.deleteDocument(cr, docUri) }.getOrDefault(false)
            if (ok) deleted.add(entry.name) else failed.add(entry.name)
        }
        val msg = when {
            failed.isEmpty() -> "已清理标记：${deleted.joinToString("、")}。安全弹出 SD 卡后即可正常使用或重装插件。"
            else -> "部分删除失败（${failed.joinToString("、")}），请确认 SD 卡未写保护后重试。"
        }
        return inspectRoot(context, treeUri, statusMessage = msg, isError = failed.isNotEmpty())
    }
}
