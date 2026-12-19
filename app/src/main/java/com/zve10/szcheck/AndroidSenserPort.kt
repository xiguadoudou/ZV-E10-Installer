package com.zve10.szcheck

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import java.io.Closeable
import java.util.UUID
import kotlin.math.min

private const val MAX_USBFS_BULK = 16384

/**
 * Wraps an open, claimed Android [UsbDeviceConnection] + Bulk IN/OUT pair into [UsbTransport].
 * Loops in <= 16384 byte chunks to respect Android's MAX_USBFS_BUFFER_SIZE.
 */
internal class AndroidUsbTransport(
    private val conn: UsbDeviceConnection,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
    private val guard: () -> Unit = {}
) : UsbTransport {

    override fun vendorRequestOut(request: Int, value: Int, index: Int, timeoutMs: Int): Int {
        guard()
        // CTRL_OUT (0x00) | CTRL_TYPE_VENDOR (0x40) | CTRL_RECIPIENT_OTHER (0x03) = 0x43
        return conn.controlTransfer(0x43, request, value, index, null, 0, timeoutMs)
    }

    override fun write(data: ByteArray, timeoutMs: Int) {
        var offset = 0
        while (offset < data.size) {
            guard()
            val len = min(data.size - offset, MAX_USBFS_BULK)
            val sent = conn.bulkTransfer(epOut, data, offset, len, timeoutMs)
            if (sent <= 0) {
                throw LinkError("USB 发送失败（$offset/${data.size}，ret=$sent）")
            }
            offset += sent
        }
    }

    override fun read(length: Int, timeoutMs: Int): ByteArray {
        guard()
        val capped = min(length, MAX_USBFS_BULK)
        val buf = ByteArray(capped)
        val got = conn.bulkTransfer(epIn, buf, 0, capped, timeoutMs)
        if (got < 0) {
            throw LinkError("USB 接收失败（期望 <= $capped，ret=$got）")
        }
        return if (got == capped) buf else buf.copyOf(got)
    }

    override fun readExact(length: Int, timeoutMs: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            guard()
            val chunk = min(length - offset, MAX_USBFS_BULK)
            val got = conn.bulkTransfer(epIn, out, offset, chunk, timeoutMs)
            if (got <= 0) {
                throw LinkError("USB 接收中断（$offset/$length，ret=$got）")
            }
            offset += got
        }
        return out
    }
}

internal interface SenserHandle : Closeable {
    val interfaceClass: Int
    fun descriptorOk(): Boolean
    fun driver(): String
    fun claim(force: Boolean): Boolean
    fun release(): Boolean
    fun transport(guard: () -> Unit): UsbTransport
}

internal interface SenserPort {
    fun supported(): Boolean
    /** Returns single Sony 0d95 or 0336 if present; throws on multiple or foreign devices. */
    fun singleTarget(): Node?
    fun allCount(): Int
    fun granted(node: Node): Boolean
    fun request(node: Node): Ticket
    fun openService(node: Node, log: (String) -> Unit): SenserHandle
}

internal class AndroidSenserPort(
    private val app: Context,
    private val owner: (Int, Int) -> String = ::currentDriver,
    private val foreground: () -> Boolean = { true }
) : SenserPort {
    private val usb: UsbManager
        get() = app.getSystemService(UsbManager::class.java) ?: throw LinkError("USB 服务不可用")

    override fun supported() = app.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)

    override fun allCount() = usb.deviceList.values.count { !isHarmlessUsbInfra(it) }

    private fun current(): UsbDevice? {
        val all = usb.deviceList.values.filterNot(::isHarmlessUsbInfra)
        if (all.isEmpty()) return null
        val d = all.singleOrNull() ?: throw LinkError("发现多个 USB 设备，未确认目标")
        if (d.vendorId != SONY || d.productId !in setOf(MSC, SERVICE)) {
            throw LinkError(
                "发现其他 USB 设备或模式",
                "检测到 ${"%04x:%04x".format(java.util.Locale.ROOT, d.vendorId, d.productId)}，请只连接一台处于大容量存储或服务模式的 ZV-E10。"
            )
        }
        return d
    }

    override fun singleTarget(): Node? = current()?.let { Node(it.deviceName, it.productId) }

    private fun select(node: Node): UsbDevice {
        val d = current()
        if (d == null || d.productId != node.pid || d.deviceName != node.path) {
            throw LinkError("USB 设备已断开或发生变化")
        }
        if (d.deviceClass == UsbConstants.USB_CLASS_VIDEO ||
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VIDEO }
        ) {
            throw LinkError("检测到视频接口，已停止访问")
        }
        return d
    }

    override fun granted(node: Node) = usb.hasPermission(select(node))

    override fun request(node: Node): Ticket {
        if (!foreground()) throw LinkError("请回到前台后申请 USB 授权")
        val device = select(node)
        val action = app.packageName + ".SENSER_AUTH." + UUID.randomUUID()
        val pending = PendingIntent.getBroadcast(
            app, 0, Intent(action).setPackage(app.packageName),
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
        )
        val ticket = object : BroadcastReceiver(), Ticket {
            @Volatile override var answered = false
                private set
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == action) answered = true
            }
            override fun close() {
                pending.cancel()
                app.unregisterReceiver(this)
            }
        }
        ContextCompat.registerReceiver(app, ticket, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            usb.requestPermission(device, pending)
            return ticket
        } catch (e: Exception) {
            ticket.close()
            throw e
        }
    }

    private fun descriptor(conn: UsbDeviceConnection, expectedPid: Int): ByteArray {
        val raw = ByteArray(18)
        val read = conn.controlTransfer(UsbConstants.USB_DIR_IN, 6, 0x0100, 0, raw, raw.size, 1800)
        fun word(i: Int) = (raw[i].toInt() and 255) or ((raw[i + 1].toInt() and 255) shl 8)
        if (read != 18 || raw[0].toInt() != 18 || raw[1].toInt() != 1 ||
            word(8) != SONY || word(10) != expectedPid
        ) {
            throw LinkError("0336 标准设备描述符不匹配")
        }
        return raw
    }

    private fun serviceInterface(device: UsbDevice, log: (String) -> Unit): Triple<UsbInterface, UsbEndpoint, UsbEndpoint> {
        val intf = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull { it.id == 0 && it.alternateSetting == 0 }
            ?: throw LinkError("0336 缺少接口 (0, 0)")
        val ends = (0 until intf.endpointCount).map { intf.getEndpoint(it) }
        val desc = ends.joinToString(", ") { ep ->
            val t = when (ep.type) {
                UsbConstants.USB_ENDPOINT_XFER_BULK -> "BULK"
                UsbConstants.USB_ENDPOINT_XFER_INT -> "INT"
                UsbConstants.USB_ENDPOINT_XFER_ISOC -> "ISOC"
                else -> "CTRL"
            }
            val dir = if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"
            "0x${ep.address.toString(16)}($t/$dir/${ep.maxPacketSize})"
        }
        log("0336 接口 ${intf.id}/${intf.alternateSetting} · 类 ${intf.interfaceClass}/${intf.interfaceSubclass}/${intf.interfaceProtocol} · 端点: [$desc]")
        // Match Sony-PMCA-RE GenericUsbDriver: 0336 exposes multiple Bulk pairs (ep=0 Senser, ep=1 terminal).
        val bulkIn = ends.filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN }
        val bulkOut = ends.filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT }
        val epIn = bulkIn.firstOrNull() ?: throw LinkError("0336 缺少 Bulk IN 端点")
        val epOut = bulkOut.firstOrNull() ?: throw LinkError("0336 缺少 Bulk OUT 端点")
        log("0336 选用主端点 · Bulk IN 0x${epIn.address.toString(16)} / OUT 0x${epOut.address.toString(16)}（共 ${bulkIn.size} IN / ${bulkOut.size} OUT）")
        return Triple(intf, epIn, epOut)
    }

    override fun openService(node: Node, log: (String) -> Unit): SenserHandle {
        if (node.pid != SERVICE) throw LinkError("目标设备不是 0336 服务模式")
        val d = select(node)
        if (!foreground() || !usb.hasPermission(d)) throw LinkError("应用不在前台或未取得 0336 授权")
        val (intf, epIn, epOut) = serviceInterface(d, log)
        val conn = usb.openDevice(d) ?: throw LinkError("已获授权，无法打开 0336")
        var ready = false
        try {
            val fd = conn.fileDescriptor
            if (fd < 0 || !foreground() || !granted(node)) throw LinkError("0336 连接无效或已失去授权")
            val original = descriptor(conn, SERVICE)
            log("0336 openDevice 成功 · 标准描述符 18/18")
            log("0336 接口 0 驱动 · ${owner(fd, intf.id)}")
            val handle = object : SenserHandle {
                private var held = false
                private var closed = false
                override val interfaceClass = intf.interfaceClass

                override fun descriptorOk(): Boolean {
                    if (closed || !foreground() || conn.fileDescriptor != fd) return false
                    return try {
                        granted(node) && descriptor(conn, SERVICE).contentEquals(original)
                    } catch (_: Exception) {
                        false
                    }
                }

                override fun driver() = if (closed) "已关闭" else owner(fd, intf.id)

                override fun claim(force: Boolean): Boolean {
                    check(!closed && !held)
                    if (!foreground() || !granted(node)) throw LinkError("申请 0336 接口前授权或前台状态变化")
                    held = conn.claimInterface(intf, force)
                    return held
                }

                override fun release(): Boolean {
                    if (!held || closed) return true
                    held = false
                    return conn.releaseInterface(intf)
                }

                override fun transport(guard: () -> Unit): UsbTransport {
                    check(held && !closed)
                    return AndroidUsbTransport(conn, epIn, epOut) {
                        if (closed || !held || conn.fileDescriptor != fd) {
                            throw LinkError("0336 原 USB 连接已关闭")
                        }
                        guard()
                    }
                }

                override fun close() {
                    if (closed) return
                    try {
                        if (held) runCatching { release() }
                    } finally {
                        closed = true
                        conn.close()
                    }
                }
            }
            ready = true
            return handle
        } finally {
            if (!ready) conn.close()
        }
    }
}
