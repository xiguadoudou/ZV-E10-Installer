package com.zve10.szcheck

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.min

/**
 * Pure-Kotlin port of Sony-PMCA-RE (MIT) Senser authentication & packet framing,
 * plus the minimal Jiritsu/CamTool command subset required by the installer.
 *
 * Notice: The Jiritsu shell runner protocol (libJit_exec.so + /tmp/jiritsu/run.sh)
 * follows Sony-ZVE-10-Camtool (all rights reserved) for local personal use only.
 */
internal interface UsbTransport {
    fun vendorRequestOut(request: Int, value: Int, index: Int, timeoutMs: Int = 5000): Int
    fun write(data: ByteArray, timeoutMs: Int = 15000)
    /** Single bulk IN transfer up to [length] bytes (<= 16384). Returns bytes read (may be 0 for ZLP). */
    fun read(length: Int, timeoutMs: Int = 15000): ByteArray
    /** Loop reading until exactly [length] bytes are collected, or throw. */
    fun readExact(length: Int, timeoutMs: Int = 15000): ByteArray
}

internal class SenserKeys(
    val sha1: List<ByteArray>,
    val sha256: List<ByteArray>
) {
    init {
        require(sha1.size == 3 && sha256.size == 3) { "Senser keys must have 3 entries each" }
    }

    companion object {
        fun parse(bytes: ByteArray): SenserKeys {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (bytes.size < 4 || bytes[0].toInt() != 'S'.code || bytes[1].toInt() != 'N'.code ||
                bytes[2].toInt() != 'S'.code || bytes[3].toInt() != 'K'.code
            ) {
                throw LinkError("内部认证密钥资源格式无效")
            }
            buf.position(4)
            fun readGroup(): List<ByteArray> = List(3) {
                if (buf.remaining() < 4) throw LinkError("内部认证密钥资源不完整")
                val len = buf.int
                if (len !in 1..4096 || buf.remaining() < len) throw LinkError("内部认证密钥长度异常")
                ByteArray(len).also { buf.get(it) }
            }
            val s1 = readGroup()
            val s256 = readGroup()
            if (buf.remaining() != 0) throw LinkError("内部认证密钥资源存在多余数据")
            return SenserKeys(s1, s256)
        }

        fun load(context: Context): SenserKeys {
            val raw = runCatching {
                context.assets.open("senser_keys.bin").use { DataInputStream(it).readBytes() }
            }.getOrElse { throw LinkError("缺少内置认证密钥资源 senser_keys.bin") }
            return parse(raw)
        }
    }
}

/**
 * Replicates Sony's buggy SHA-1 in the Senser auth component (pmca/usb/crypto.py):
 * message bit-length encoded in the trailer is `(len(message) & 0x1f) * 8`.
 */
internal fun sha1Faulty(message: ByteArray): ByteArray = sha1WithLength(message, (message.size and 0x1f).toLong())

internal fun sha1WithLength(message: ByteArray, declaredLengthBytes: Long): ByteArray {
    var h0 = 0x67452301
    var h1 = 0xEFCDAB89.toInt()
    var h2 = 0x98BADCFE.toInt()
    var h3 = 0x10325476
    var h4 = 0xC3D2E1F0.toInt()

    val zeroPad = ((56 - (message.size + 1) % 64) + 64) % 64
    val total = message.size + 1 + zeroPad + 8
    val padded = ByteArray(total)
    System.arraycopy(message, 0, padded, 0, message.size)
    padded[message.size] = 0x80.toByte()
    val bitLen = declaredLengthBytes * 8L
    for (i in 0 until 8) {
        padded[total - 1 - i] = ((bitLen ushr (i * 8)) and 0xffL).toByte()
    }

    val w = IntArray(80)
    var offset = 0
    while (offset < total) {
        for (j in 0 until 16) {
            val p = offset + j * 4
            w[j] = ((padded[p].toInt() and 0xff) shl 24) or
                ((padded[p + 1].toInt() and 0xff) shl 16) or
                ((padded[p + 2].toInt() and 0xff) shl 8) or
                (padded[p + 3].toInt() and 0xff)
        }
        for (j in 16 until 80) {
            w[j] = Integer.rotateLeft(w[j - 3] xor w[j - 8] xor w[j - 14] xor w[j - 16], 1)
        }
        var a = h0
        var b = h1
        var c = h2
        var d = h3
        var e = h4
        for (i in 0 until 80) {
            val f: Int
            val k: Int
            when {
                i < 20 -> {
                    f = d xor (b and (c xor d))
                    k = 0x5A827999
                }
                i < 40 -> {
                    f = b xor c xor d
                    k = 0x6ED9EBA1
                }
                i < 60 -> {
                    f = (b and c) or (b and d) or (c and d)
                    k = 0x8F1BBCDC.toInt()
                }
                else -> {
                    f = b xor c xor d
                    k = 0xCA62C1D6.toInt()
                }
            }
            val temp = Integer.rotateLeft(a, 5) + f + e + k + w[i]
            e = d
            d = c
            c = Integer.rotateLeft(b, 30)
            b = a
            a = temp
        }
        h0 += a
        h1 += b
        h2 += c
        h3 += d
        h4 += e
        offset += 64
    }

    return ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN)
        .putInt(h0).putInt(h1).putInt(h2).putInt(h3).putInt(h4)
        .array()
}

internal fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

internal fun sha256Hex(data: ByteArray): String =
    sha256(data).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

/**
 * Port of Sony-PMCA-RE `SonySenserAuthDevice`.
 */
internal class SenserAuth(private val transport: UsbTransport) {
    fun start() {
        runCatching { transport.vendorRequestOut(1, 0x37ff, 0xd7aa) }
    }

    fun stop() {
        runCatching { transport.vendorRequestOut(1, 0xc800, 0x2855) }
    }

    private fun sendAuthPacket(cmd: Int, data: ByteArray = ByteArray(0)): Pair<Int, ByteArray> {
        val pkt = ByteArray(AUTH_PACKET_SIZE)
        val inverted = cmd.inv() and 0xffff
        pkt[0] = ((inverted ushr 8) and 0xff).toByte()
        pkt[1] = (inverted and 0xff).toByte()
        pkt[2] = 0
        pkt[3] = 0
        System.arraycopy(data, 0, pkt, 4, min(data.size, AUTH_DATA_SIZE))
        transport.write(pkt)

        val resp = transport.readExact(AUTH_PACKET_SIZE)
        val respCmd = ((resp[0].toInt() and 0xff) shl 8) or (resp[1].toInt() and 0xff)
        val salt = ((resp[2].toInt() and 0xff) shl 8) or (resp[3].toInt() and 0xff)
        val ret = (respCmd.inv() and 0xffff) - salt
        return ret to resp.copyOfRange(4, AUTH_PACKET_SIZE)
    }

    fun authenticate(pid: Int, keys: SenserKeys?, log: (String) -> Unit = {}) {
        val isService = pid == SERVICE
        if (isService && keys == null) throw LinkError("缺少 0336 服务认证密钥")
        for (i in 0 until 3) {
            val (ret, challenge) = sendAuthPacket(1)
            if (ret != 2 && ret != 8) {
                throw LinkError("Senser 认证第 ${i + 1} 轮响应异常（ret=$ret）")
            }
            val payload = if (isService) {
                val key = if (ret == 2) keys!!.sha1[i] else keys!!.sha256[i]
                ByteArray(challenge.size + key.size).also {
                    System.arraycopy(challenge, 0, it, 0, challenge.size)
                    System.arraycopy(key, 0, it, challenge.size, key.size)
                }
            } else {
                challenge.copyOfRange(0, 4)
            }
            val digest = if (ret == 2) sha1Faulty(payload) else sha256(payload)
            val reply = ByteArray(1 + digest.size).also {
                it[0] = 1
                System.arraycopy(digest, 0, it, 1, digest.size)
            }
            val (ack, _) = sendAuthPacket(3, reply)
            if (ack != 4) {
                throw LinkError("Senser 认证第 ${i + 1} 轮确认失败（ret=$ack）")
            }
            log("Senser 认证 · 第 ${i + 1}/3 轮通过（${if (ret == 2) "SHA1" else "SHA256"}）")
        }
        val (finalRet, finalData) = sendAuthPacket(5)
        if (finalRet != 6) {
            throw LinkError("Senser 认证结束响应异常（ret=$finalRet）")
        }
        val res = finalData[0].toInt() and 0xff
        if (res != 1) {
            throw LinkError("相机拒绝 Senser 认证（code=$res）")
        }
    }

    companion object {
        const val AUTH_DATA_SIZE = 0x200
        const val AUTH_PACKET_SIZE = 4 + AUTH_DATA_SIZE // 516
    }
}

/**
 * Port of Sony-PMCA-RE `SonySenserDevice`.
 * Header is 12 bytes little-endian: size(u32), pFunc(u16), sequence(u16),
 * version(u8), miconType(u8), offsetType(u8), response(u8).
 */
internal class SenserChannel(
    private val transport: UsbTransport,
    private val pid: Int = SERVICE
) {
    private var sequence = 1

    fun sendPacket(pFunc: Int, data: ByteArray, timeoutMs: Int = 15000): Pair<Int, ByteArray> {
        require(data.isNotEmpty()) { "Senser packet data cannot be empty" }
        var offset = 0
        while (offset < data.size) {
            val remaining = data.size - offset
            val chunk = min(remaining, MAX_SIZE)
            val packet = ByteArray(HEADER_SIZE + chunk)
            ByteBuffer.wrap(packet, 0, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(remaining)
                .putShort(pFunc.toShort())
                .putShort(sequence.toShort())
                .put(0) // version
                .put(0) // miconType
                .put(0) // offsetType
                .put(0) // response
            System.arraycopy(data, offset, packet, HEADER_SIZE, chunk)
            transport.write(packet, timeoutMs)
            offset += chunk
        }

        val out = ByteArrayOutputStream()
        val minSize = if (pid == SERVICE) 0 else MIN_SIZE
        var lastResponse: Int
        while (true) {
            val extra = maxOf(minSize - HEADER_SIZE, 0)
            val headBytes = transport.readExact(HEADER_SIZE + extra, timeoutMs)
            val hb = ByteBuffer.wrap(headBytes).order(ByteOrder.LITTLE_ENDIAN)
            val totalSize = hb.int.toLong() and 0xffffffffL
            hb.short // pFunc
            val respSeq = hb.short.toInt() and 0xffff
            hb.get() // version
            hb.get() // miconType
            hb.get() // offsetType
            lastResponse = hb.get().toInt() and 0xff

            if (respSeq != (sequence and 0xffff)) {
                throw LinkError("Senser 响应序号不匹配（期望 ${sequence and 0xffff}，收到 $respSeq）")
            }
            if (extra > 0) {
                out.write(headBytes, HEADER_SIZE, extra)
            }
            var done = extra
            val dataLen = min(totalSize, MAX_SIZE.toLong()).toInt()
            var chunkLen = CHUNK_SIZE - minSize
            while (done < dataLen) {
                val toRead = min(dataLen - done, chunkLen)
                out.write(transport.readExact(toRead, timeoutMs))
                done += toRead
                if ((toRead and (MIN_SIZE - 1)) == 0) {
                    // Drain trailing ZLP sent on 512-byte boundary
                    transport.read(MIN_SIZE, timeoutMs)
                }
                chunkLen = CHUNK_SIZE
            }
            if (totalSize <= MAX_SIZE.toLong()) break
        }
        sequence = (sequence + 1) and 0xffff
        return lastResponse to out.toByteArray()
    }

    companion object {
        const val HEADER_SIZE = 12
        const val MIN_SIZE = 0x200
        const val CHUNK_SIZE = 0x8000
        const val MAX_SIZE = 0x100000
    }
}

/**
 * Port of `Jiritsu` from jiritsu_lib.py + minimal `CamSession` from cam.py.
 * Supports `writing = true` mode matching 1.3.3 session.py (no retries, no padded re-deploy).
 */
internal class CamSession(
    private val auth: SenserAuth,
    private val channel: SenserChannel,
    private val payload: ByteArray,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleepMs: (Long) -> Unit = Thread::sleep,
    private val log: (String) -> Unit = {}
) {
    @Volatile var writing: Boolean = false

    private fun pkt(pFunc: Int, data: ByteArray, retries: Int = 2, delayMs: Long = 600): Pair<Int, ByteArray> {
        val allowed = if (writing) 0 else retries
        var last: Throwable? = null
        for (i in 0..allowed) {
            try {
                return channel.sendPacket(pFunc, data)
            } catch (e: Throwable) {
                last = e
                if (i < allowed) sleepMs(delayMs * (i + 1))
            }
        }
        throw last ?: LinkError("Senser 传输失败")
    }

    /** Returns (statusCode, output). Negative status indicates protocol wrapper error. */
    fun jiritsu(cmd: Int, data: ByteArray = ByteArray(0), retries: Int = 2): Pair<Long, ByteArray> {
        val body = ByteArray(4 + data.size)
        body[0] = 0x01
        body[1] = 0x10 // 0x1001 LE
        body[2] = (cmd and 0xff).toByte()
        body[3] = ((cmd ushr 8) and 0xff).toByte()
        System.arraycopy(data, 0, body, 4, data.size)
        val (resp, out) = pkt(0x40, body, retries)
        if (resp != 0) return -(resp.toLong()) to ByteArray(0)
        if (out.size < 4) return -1000L - out.size to out
        val st = ByteBuffer.wrap(out, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
        return st to out.copyOfRange(4, out.size)
    }

    private fun select(path: String): Pair<Long, ByteArray> {
        val p = path.toByteArray(Charsets.UTF_8)
        val buf = ByteArray(1 + p.size + 1)
        System.arraycopy(p, 0, buf, 1, p.size)
        return jiritsu(15, buf)
    }

    fun jiritsuRead(path: String): Pair<Long, ByteArray> {
        select(path)
        return jiritsu(17, byteArrayOf(0, 0xff.toByte(), 0))
    }

    fun jiritsuWrite(path: String, data: ByteArray): Pair<Long, ByteArray> {
        select(path)
        val buf = ByteArray(3 + data.size)
        buf[0] = 0
        buf[1] = 0xff.toByte()
        buf[2] = 0
        System.arraycopy(data, 0, buf, 3, data.size)
        return jiritsu(16, buf)
    }

    fun jiritsuDelete(path: String): Pair<Long, ByteArray> {
        select(path)
        return jiritsu(18, byteArrayOf(0, 0xff.toByte()))
    }

    fun fileRead(filename: String): Pair<Int, ByteArray> {
        val fn = padFilename(filename)
        val buf = ByteArray(4 + fn.size)
        buf[0] = 2; buf[1] = 0 // READ
        buf[2] = (fn.size and 0xff).toByte(); buf[3] = ((fn.size ushr 8) and 0xff).toByte()
        System.arraycopy(fn, 0, buf, 4, fn.size)
        return pkt(0xff01, buf)
    }

    fun fileWrite(filename: String, data: ByteArray): Pair<Int, ByteArray> {
        val fn = padFilename(filename)
        val buf = ByteArray(4 + fn.size + data.size)
        buf[0] = 1; buf[1] = 0 // WRITE
        buf[2] = (fn.size and 0xff).toByte(); buf[3] = ((fn.size ushr 8) and 0xff).toByte()
        System.arraycopy(fn, 0, buf, 4, fn.size)
        System.arraycopy(data, 0, buf, 4 + fn.size, data.size)
        return pkt(0xff01, buf)
    }

    private fun padFilename(filename: String): ByteArray {
        val raw = filename.toByteArray(Charsets.ISO_8859_1)
        val pad = 4 - (raw.size % 4)
        return raw.copyOf(raw.size + pad)
    }

    private fun isJiritsuPath(path: String) = path == REMOTE_DIR || path.startsWith("$REMOTE_DIR/")

    /** Returns (1 on success else errorCode, bytes). */
    fun read(path: String): Pair<Long, ByteArray> {
        return if (isJiritsuPath(path)) {
            val (st, data) = jiritsuRead(path)
            (if (st == 0L) 1L else st) to data
        } else {
            val (resp, data) = fileRead(path)
            resp.toLong() to data
        }
    }

    fun write(path: String, data: ByteArray): Pair<Long, ByteArray> {
        return if (isJiritsuPath(path)) {
            val (st, out) = jiritsuWrite(path, data)
            (if (st == 0L) 1L else st) to out
        } else {
            val (resp, out) = fileWrite(path, data)
            resp.toLong() to out
        }
    }

    fun health(): Boolean {
        return try {
            val (st1, _) = jiritsu(0x400d)
            if (st1 == 0L || st1 == 0x10000006L) return true
            val (st2, _) = jiritsuRead("$REMOTE_DIR/tmmc.jit")
            if (st2 == 0L) return true
            val (resp, data) = fileRead("/version.txt")
            resp == 1 && data.isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    private fun probeJiritsuRw(): Boolean {
        val probe = "$REMOTE_DIR/.mnt_probe"
        return try {
            val (st, _) = jiritsuWrite(probe, byteArrayOf('o'.code.toByte(), 'k'.code.toByte()))
            if (st == 0L) {
                runCatching { jiritsuDelete(probe) }
                true
            } else false
        } catch (_: Exception) {
            false
        }
    }

    fun ensureMount(): Boolean {
        val (st, _) = jiritsuRead("$REMOTE_DIR/tmmc.jit")
        if (st == 0L) return true
        if (st == 0x10000006L && probeJiritsuRw()) return true
        val (stM, _) = jiritsu(0x4002)
        sleepMs(600)
        val (st2, _) = jiritsuRead("$REMOTE_DIR/tmmc.jit")
        if (st2 == 0L) {
            log("已自动重新挂载 $REMOTE_DIR")
            return true
        }
        if (probeJiritsuRw()) return true
        log("警告: $REMOTE_DIR 未挂载（MOUNT 返回 0x${stM.toString(16)}）")
        return false
    }

    private fun deployPayload(pad: Int = 0): Long {
        if (pad > 0 && writing) {
            log("尚未收到结果，继续等候，不重发写入")
            return 0L
        }
        ensureMount()
        val blob = if (pad == 0) payload else payload.copyOf(payload.size + pad)
        val (st, _) = jiritsuWrite(R_LIB, blob)
        return st
    }

    fun sh(cmd: String, timeoutMs: Long = 25000L, onTick: () -> Unit = {}): Pair<Int, String> {
        ensureMount()
        val script = "#!/bin/sh\n$cmd\necho $SENTINEL\$?\n".toByteArray(Charsets.UTF_8)
        runCatching { jiritsuDelete(R_OUT) }
        val (wResp, _) = write(R_RUN, script)
        if (wResp != 1L) {
            return -1 to "命令脚本写入失败 ($R_RUN resp=0x${wResp.toString(16)})"
        }
        val st = deployPayload(0)
        if (st != 0L) {
            return -1 to "载荷写入失败 status=0x${st.toString(16)}"
        }
        sleepMs(900)
        val t0 = clock()
        var tried = 0
        var errors = 0
        val sentinelBytes = SENTINEL.toByteArray(Charsets.US_ASCII)
        while (clock() - t0 < timeoutMs) {
            onTick()
            val resp: Long
            val data: ByteArray
            try {
                val r = read(R_OUT)
                resp = r.first
                data = r.second
                errors = 0
            } catch (_: Exception) {
                errors++
                if (errors >= 2) {
                    throw LinkError("连续读取结果异常，已禁止在原操作中切换或重连相机")
                }
                sleepMs(600)
                continue
            }
            if (resp == 1L && data.isNotEmpty() && containsBytes(data, sentinelBytes)) {
                val text = data.toString(Charsets.UTF_8)
                val idx = text.lastIndexOf(SENTINEL)
                val body = text.substring(0, idx)
                val tail = text.substring(idx + SENTINEL.length).trim()
                val code = tail.lineSequence().firstOrNull()?.trim()?.toIntOrNull() ?: 0
                return code to body
            }
            if (clock() - t0 > 3000L && tried < 2) {
                tried++
                deployPayload(pad = tried * 4)
                sleepMs(900)
            }
            sleepMs(500)
        }
        return -2 to "超时 ${timeoutMs / 1000}s，未收到完成标记"
    }

    fun stop() {
        runCatching { auth.stop() }
    }

    companion object {
        const val REMOTE_DIR = "/tmp/jiritsu"
        const val R_RUN = "$REMOTE_DIR/run.sh"
        const val R_OUT = "$REMOTE_DIR/out.txt"
        const val R_LIB = "$REMOTE_DIR/libJit.so"
        const val SENTINEL = "__CAM_DONE__"

        fun loadPayload(context: Context): ByteArray {
            return runCatching {
                context.assets.open("libJit_exec.so").use { it.readBytes() }
            }.getOrElse { throw LinkError("缺少内置执行载荷 libJit_exec.so") }
        }

        private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
            if (needle.isEmpty()) return true
            if (haystack.size < needle.size) return false
            outer@ for (i in 0..(haystack.size - needle.size)) {
                for (j in needle.indices) {
                    if (haystack[i + j] != needle[j]) continue@outer
                }
                return true
            }
            return false
        }
    }
}
