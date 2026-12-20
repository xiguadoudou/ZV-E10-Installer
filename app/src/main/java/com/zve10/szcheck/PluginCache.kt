package com.zve10.szcheck

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.UTFDataFormatException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

enum class PluginSource(val label: String) {
    LOCAL("使用本地插件"), FIRST("首次下载完成"), UPDATED("已更新插件"), REPLACED("已重新下载插件")
}

internal data class CacheLookup(val source: PluginSource, val bytes: ByteArray? = null)

/**
 * One private file holds the release tag and exact plugin bytes. The expected
 * length and digest always come from a fresh release response, never the disk.
 * Only verified bytes can replace the previous file, in a single rename.
 */
class PluginCache(private val directory: File, fileName: String = "full-zh.cache") {
    internal val entry = File(directory, fileName)
    private val magic = 0x5a565031 // ZVP1

    /** Existence does not imply that this is the current, verified release. */
    internal fun notice(): String = runCatching {
        when {
            Files.notExists(entry.toPath(), NOFOLLOW_LINKS) -> "手机暂无插件缓存"
            Files.isRegularFile(entry.toPath(), NOFOLLOW_LINKS) -> "已有缓存，本次未确认可用"
            else -> "缓存状态未知"
        }
    }.getOrDefault("缓存状态未知")

    internal fun lookup(release: PluginRelease): CacheLookup {
        if (!entry.exists()) return CacheLookup(PluginSource.FIRST)
        if (!entry.isFile) throw ReleaseProblem("本地插件路径异常，请检查应用存储")
        val bad = CacheLookup(PluginSource.REPLACED)
        if (entry.length() !in 1L..(ReleasePolicy.MAX_ASSET + 128L)) return bad
        return try {
            DataInputStream(entry.inputStream().buffered()).use { input ->
                if (input.readInt() != magic) return bad
                val tag = input.readUTF()
                if (tag != release.tag) return CacheLookup(PluginSource.UPDATED)
                val bytes = ReleasePolicy.readBounded(input, release.size)
                ReleasePolicy.verify(release, bytes)
                CacheLookup(PluginSource.LOCAL, bytes)
            }
        } catch (_: ReleaseProblem) {
            bad
        } catch (_: EOFException) {
            bad
        } catch (_: UTFDataFormatException) {
            bad
        } catch (_: IOException) {
            throw ReleaseProblem("无法读取本地插件，请检查应用存储后重试")
        }
    }

    internal fun save(release: PluginRelease, bytes: ByteArray, checkActive: () -> Unit) {
        ReleasePolicy.verify(release, bytes)
        checkActive()
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory)
            throw IOException("Cannot create private plugin directory")
        val tmp = File.createTempFile("zvp-", ".part", directory)
        try {
            FileOutputStream(tmp).use { file ->
                val out = DataOutputStream(file.buffered())
                out.writeInt(magic)
                out.writeUTF(release.tag)
                out.write(bytes)
                out.flush()
                file.fd.sync()
            }
            checkActive()
            Files.move(tmp.toPath(), entry.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            // A cancelled or failed update cannot remove the previous entry.
            if (tmp.exists()) tmp.delete()
        }
    }
}
