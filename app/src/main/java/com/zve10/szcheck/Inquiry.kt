package com.zve10.szcheck

import java.nio.ByteBuffer
import java.nio.ByteOrder

// USB Mass Storage Bulk-Only Transport 1.0 sections 5.1–5.2. Fixed to the single
// standard INQUIRY command, LUN 0, EVPD 0. Never issue a block read/write, a
// vendor request, or a USB reset. A 36-byte reply excludes serial number pages.
private const val INQUIRY_BYTES = 36
private const val CBW = 0x43425355
private const val CSW = 0x53425355

internal enum class InquiryResult { FAILED, VERIFIED, NAME_WARNING }

// Text fields are for display only. Never use them to authorize a device, decide
// if it is safe to detach, or infer a camera firmware or plug-in version.
private fun displayField(
    reply: ByteArray, label: String, start: Int, end: Int, log: (String) -> Unit
): String? {
    var limit = end
    var hasNulPadding = false
    while (limit > start) {
        val b = reply[limit - 1].toInt() and 255
        if (b != 0 && b != 32) break
        if (b == 0) hasNulPadding = true
        limit--
    }
    if (limit == start) {
        log("${label}名称未提供 · 字段为空或只有填充")
        return null
    }
    for (i in start until limit) {
        val b = reply[i].toInt() and 255
        if (b !in 32..126) {
            val issue = when (b) {
                0 -> "中间有空字节"
                in 1..31, 127 -> "含控制字符"
                else -> "含非 ASCII 字节"
            }
            log("${label}名称不可用 · 第 ${i - start + 1} 字节$issue")
            return null
        }
    }
    val name = String(reply, start, limit - start, Charsets.US_ASCII).trimStart()
    val note = if (hasNulPadding) " · 已忽略末尾空字节填充" else ""
    log("设备自报$label · $name$note")
    return name
}

internal fun readInquiry(
    tag: Int, send: (ByteArray) -> Int, receive: (ByteArray) -> Int,
    identity: (String,String) -> Unit = { _,_ -> }, log: (String) -> Unit
): InquiryResult {
    fun failed(reason: String): InquiryResult {
        log("INQUIRY 未通过 · $reason")
        return InquiryResult.FAILED
    }

    val command = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(CBW).putInt(tag).putInt(INQUIRY_BYTES)
        .put(0x80.toByte()).put(0).put(6)
        .put(byteArrayOf(0x12, 0, 0, 0, INQUIRY_BYTES.toByte(), 0))
        .array()
    val reply = ByteArray(INQUIRY_BYTES)
    val status = ByteArray(13)
    return try {
        val sent = send(command)
        log("INQUIRY · Bulk OUT $sent/31 字节")
        if (sent != command.size) return failed("命令发送不完整")
        val bytes = receive(reply)
        log("INQUIRY · Bulk IN $bytes/36 字节")
        if (bytes < 0 || bytes > reply.size) return failed("设备信息接收失败")
        // Some devices may send the status immediately instead of the data.
        if (bytes == 13 && ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN).int == CSW)
            return failed("只收到状态，未收到设备信息")
        // Drain one CSW even after a short data phase. No retries.
        val n = receive(status)
        log("INQUIRY · CSW $n/13 字节")
        if (n != status.size) return failed("未收到完整状态")
        val csw = ByteBuffer.wrap(status).order(ByteOrder.LITTLE_ENDIAN)
        if (csw.int != CSW || csw.int != tag) return failed("状态不属于本次请求")
        val residue = csw.int
        val result = csw.get().toInt() and 255
        if (result != 0 || residue != 0 || bytes != reply.size)
            return failed("状态 $result · 剩余 $residue 字节 · 实收 $bytes 字节")
        if (reply[0].toInt() != 0 || (reply[4].toInt() and 255) < 31)
            return failed("设备类型或信息长度不符合预期")
        log("INQUIRY 通信通过 · 请求标签一致，状态 0，剩余 0 字节，响应头有效")
        val vendor = displayField(reply, "厂商", 8, 16, log)
        val product = displayField(reply, "产品", 16, 32, log)
        if (vendor == null || product == null) {
            log("名称信息不完整 · 不影响已核实的双向通信，未据此确认设备型号")
            InquiryResult.NAME_WARNING
        } else {
            identity(vendor,product)
            InquiryResult.VERIFIED
        }
    } catch (e: Exception) {
        failed("传输异常 ${e.javaClass.simpleName}")
    }
}
