package com.zve10.szcheck

import java.io.File

/**
 * Exact Kotlin port of upstream `ZVE10-Plugin/tools/probe_zve10_runtime.py`
 * (`parse_kemco_warm_mode` & `patch_kemco_warm_mode`).
 *
 * Strictly switches `/setting/kemco.txt` between `warm.mode=2` (factory warm-boot)
 * and `warm.mode=0` (cold-boot persistent mode) by modifying EXACTLY ONE ASCII byte
 * while keeping total file length and every other byte bit-for-bit identical.
 */
internal object KemcoWarmMode {
    const val REMOTE_PATH = "/setting/kemco.txt"
    const val REMOTE_STAGED = "/setting/.kemco_zvp_tmp"
    const val REMOTE_TMP_ORIG = "/tmp/jiritsu/_zvp_kemco_orig.txt"
    const val REMOTE_TMP_NEW = "/tmp/jiritsu/_zvp_kemco_new.txt"
    const val REMOTE_TMP_RB = "/tmp/jiritsu/_zvp_kemco_rb.txt"
    private const val MAX_KEMCO_BYTES = 64 * 1024
    private val MARKER = "warm.mode=".toByteArray(Charsets.US_ASCII)

    /** Returns (current single ASCII char '0'/'2', byte offset of that char). */
    fun parse(data: ByteArray): Pair<Char, Int> {
        if (data.isEmpty() || data.size > MAX_KEMCO_BYTES) {
            throw LinkError("kemco.txt 长度异常（${data.size} 字节），已中止修改")
        }
        val hits = mutableListOf<Int>()
        var i = 0
        while (i <= data.size - MARKER.size) {
            var matched = true
            for (j in MARKER.indices) {
                if (data[i + j] != MARKER[j]) {
                    matched = false
                    break
                }
            }
            if (matched) hits.add(i)
            i++
        }
        if (hits.size != 1) {
            throw LinkError("kemco.txt 中预期恰好存在 1 处 warm.mode=，实际命中 ${hits.size} 处，已中止修改")
        }
        val valOffset = hits.single() + MARKER.size
        var end = valOffset
        while (end < data.size && data[end] != '\r'.code.toByte() &&
            data[end] != '\n'.code.toByte() && data[end] != 0.toByte()
        ) {
            end++
        }
        val valLen = end - valOffset
        if (valLen != 1) {
            throw LinkError("warm.mode 格式异常（预期单字节 0 或 2，实际长度 $valLen），已中止修改")
        }
        val ch = (data[valOffset].toInt() and 0xFF).toChar()
        if (ch != '0' && ch != '2') {
            throw LinkError("当前 warm.mode=$ch 非受支持的原厂值（0/2），已中止修改")
        }
        return ch to valOffset
    }

    /** Produces patched bytes with strictly 1-byte diff (total size unchanged). */
    fun patch(data: ByteArray, targetMode: Char): ByteArray {
        if (targetMode != '0' && targetMode != '2') {
            throw LinkError("不允许的目标模式 warm.mode=$targetMode")
        }
        val (curMode, valOffset) = parse(data)
        if (curMode == targetMode) return data.copyOf()

        val patched = data.copyOf()
        patched[valOffset] = targetMode.code.toByte()

        if (patched.size != data.size) {
            throw LinkError("修改后 kemco.txt 长度变化，已中止写入")
        }
        var diffCount = 0
        for (idx in data.indices) {
            if (data[idx] != patched[idx]) diffCount++
        }
        if (diffCount != 1) {
            throw LinkError("预期仅修改 1 字节，实际差异 $diffCount 字节，已中止写入")
        }
        val (verifiedMode, _) = parse(patched)
        if (verifiedMode != targetMode) {
            throw LinkError("修改后二次解析校验失败，已中止写入")
        }
        return patched
    }

    /** Persists an immutable original backup copy on phone private storage before any write. */
    fun savePhoneBackup(backupDir: File?, origBytes: ByteArray): File? {
        if (backupDir == null) return null
        return runCatching {
            if (!backupDir.exists()) backupDir.mkdirs()
            val sha12 = sha256Hex(origBytes).take(12)
            val dst = File(backupDir, "kemco_orig_$sha12.txt")
            if (!dst.exists()) {
                dst.writeBytes(origBytes)
            }
            dst
        }.getOrNull()
    }
}
