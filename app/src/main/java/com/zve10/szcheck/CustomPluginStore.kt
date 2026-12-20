package com.zve10.szcheck

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

data class CustomPluginMeta(
    val fileName: String,
    val size: Int,
    val sha256: String
) {
    val sizeMb: String get() = String.format(Locale.ROOT, "%.2f MB", size / (1024.0 * 1024.0))
    val shortHash: String get() = sha256.take(12)
}

/**
 * Imports, ABI-verifies, and stores a user-supplied custom ZVE10-Plugin `.so` (or `.zip`
 * containing a single `.so` built via upstream's Custom Plugin Build workflow).
 * Enforces the exact same ARMv7 soft-float / GLIBC <= 2.11.2 / `.dynamic` RW ABI checks
 * as official releases before saving or flashing.
 */
internal object CustomPluginStore {
    const val UPSTREAM_CUSTOM_BUILD_URL =
        "https://github.com/nolan2628/ZVE10-Plugin/actions/workflows/custom-build.yml"
    private const val MAX_INPUT_BYTES = 16 * 1024 * 1024

    private fun dir(app: Context): File = File(app.noBackupFilesDir, "plugins")
    private fun binFile(app: Context): File = File(dir(app), "custom-local.so")
    private fun metaFile(app: Context): File = File(dir(app), "custom-local.json")

    internal fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) throw ReleaseProblem("所选文件过大（超过 ${limit / (1024 * 1024)} MB），请确认选择的是插件 .so 或 .zip")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Extracts a single `.so` from a GitHub Actions custom-build `.zip` archive (supporting 1 nested zip), or returns raw `.so` bytes. */
    internal fun extractPluginBytes(raw: ByteArray, originalName: String, depth: Int = 0): Pair<ByteArray, String> {
        if (raw.size < 52) throw ReleaseProblem("所选文件过小，不是有效的插件文件")
        val isZip = raw[0] == 0x50.toByte() && raw[1] == 0x4b.toByte() &&
            raw[2] == 0x03.toByte() && raw[3] == 0x04.toByte()
        if (!isZip) {
            if (raw.size > ReleasePolicy.MAX_ASSET) throw ReleaseProblem("插件 .so 体积超过上限（12 MB）")
            return raw to originalName
        }
        val candidates = mutableListOf<Pair<String, ByteArray>>()
        val nestedZips = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(raw)).use { zis ->
            var entries = 0
            while (true) {
                val entry = zis.nextEntry ?: break
                if (++entries > 128) throw ReleaseProblem("压缩包内文件过多，无法识别")
                if (!entry.isDirectory) {
                    val leaf = entry.name.substringAfterLast('/')
                    if (!leaf.startsWith("._")) {
                        if (leaf.endsWith(".so", ignoreCase = true)) {
                            candidates.add(leaf to readBounded(zis, ReleasePolicy.MAX_ASSET))
                        } else if (depth == 0 && leaf.endsWith(".zip", ignoreCase = true)) {
                            nestedZips.add(leaf to readBounded(zis, MAX_INPUT_BYTES))
                        }
                    }
                }
                zis.closeEntry()
            }
        }
        if (candidates.isEmpty() && depth == 0 && nestedZips.size == 1) {
            return extractPluginBytes(nestedZips.single().second, nestedZips.single().first, depth = 1)
        }
        if (candidates.isEmpty()) {
            throw ReleaseProblem("压缩包内未找到 .so 插件文件（请确认下载的是 Custom Plugin Build 产出的 .so 或 .zip）")
        }
        val preferred = candidates.filter { it.first.contains("zve10plugin", ignoreCase = true) }
        val chosen = when {
            preferred.size == 1 -> preferred.single()
            candidates.size == 1 -> candidates.single()
            else -> throw ReleaseProblem("压缩包内包含多个 .so 文件（${candidates.joinToString("、") { it.first }}），请直接选择单个 .so 文件")
        }
        return chosen.second to chosen.first
    }

    internal fun validateAndExtract(raw: ByteArray, originalName: String): Pair<ByteArray, CustomPluginMeta> {
        val (soBytes, resolvedName) = extractPluginBytes(raw, originalName)
        if (soBytes.size !in 52..ReleasePolicy.MAX_ASSET) {
            throw ReleaseProblem("插件体积异常（${soBytes.size} 字节）")
        }
        // Mandatory full ARMv7 soft-float + GLIBC <= 2.11.2 + .dynamic RW ABI check
        val abiErrors = ElfAbiVerifier.check(soBytes)
        if (abiErrors.isNotEmpty()) {
            throw ReleaseProblem("ELF/ABI 校验未通过：${abiErrors.joinToString("；")}")
        }
        val sha = sha256Hex(soBytes)
        val safeName = resolvedName.trim().ifBlank { "libzve10plugin.so" }.take(80)
        return soBytes to CustomPluginMeta(safeName, soBytes.size, sha)
    }

    fun importFromUri(app: Context, uri: Uri): CustomPluginMeta {
        val displayName = runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "custom.so"

        val raw = app.contentResolver.openInputStream(uri)?.use { readBounded(it, MAX_INPUT_BYTES) }
            ?: throw ReleaseProblem("无法读取所选文件，请重试")
        val (soBytes, meta) = validateAndExtract(raw, displayName)

        val d = dir(app)
        if (!d.exists()) d.mkdirs()
        val tmp = File(d, "custom-local.part")
        tmp.writeBytes(soBytes)
        val dst = binFile(app)
        if (dst.exists()) dst.delete()
        if (!tmp.renameTo(dst)) {
            tmp.copyTo(dst, overwrite = true)
            tmp.delete()
        }
        val json = JSONObject()
            .put("fileName", meta.fileName)
            .put("size", meta.size)
            .put("sha256", meta.sha256)
            .toString()
        metaFile(app).writeText(json, Charsets.UTF_8)
        return meta
    }

    fun readMeta(app: Context): CustomPluginMeta? = runCatching {
        val bin = binFile(app)
        val mf = metaFile(app)
        if (!bin.isFile || !mf.isFile) return null
        val obj = JSONObject(mf.readText(Charsets.UTF_8))
        val name = obj.optString("fileName", "").trim()
        val size = obj.optInt("size", 0)
        val sha = obj.optString("sha256", "").trim().lowercase(Locale.ROOT)
        if (name.isBlank() || size <= 52 || sha.length != 64 || bin.length().toInt() != size) return null
        CustomPluginMeta(name, size, sha)
    }.getOrNull()

    fun loadVerified(app: Context): PluginDownload {
        val meta = readMeta(app)
            ?: throw LinkError("尚未导入有效的本地自定义插件", "请先在首页「自选功能」卡片中导入通过校验的 .so 或 .zip 文件。")
        val bytes = runCatching { binFile(app).readBytes() }.getOrNull()
            ?: throw LinkError("无法读取已导入的自定义插件文件", "请重新导入 .so 文件。")
        if (bytes.size != meta.size || sha256Hex(bytes) != meta.sha256) {
            clear(app)
            throw LinkError("本地自定义插件校验不一致", "缓存文件可能已损坏，已清除，请重新导入。")
        }
        val abiErrors = ElfAbiVerifier.check(bytes)
        if (abiErrors.isNotEmpty()) {
            clear(app)
            throw LinkError("自定义插件未通过 ELF/ABI 安全校验", abiErrors.joinToString("；"))
        }
        val release = PluginRelease(
            tag = meta.fileName,
            size = meta.size,
            sha256 = meta.sha256,
            assetId = null,
            edition = PluginEdition.CUSTOM
        )
        return PluginDownload(release, bytes, PluginSource.LOCAL, cacheSaved = true, via = "本地导入")
    }

    fun clear(app: Context) {
        runCatching { binFile(app).delete() }
        runCatching { metaFile(app).delete() }
    }
}
