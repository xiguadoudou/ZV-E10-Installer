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
import java.util.concurrent.ThreadLocalRandom
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.UUID
import java.io.Closeable
import java.util.Locale

internal const val SONY = 0x054c
internal const val MSC = 0x0d95
internal data class Node(val path: String, val pid: Int) {
    val code get() = "054c:%04x".format(Locale.ROOT, pid)
}
internal interface Ticket : Closeable { val answered: Boolean }
internal interface Port {
    fun supported(): Boolean
    fun devices(): List<Node>
    fun granted(node: Node): Boolean
    fun request(node: Node): Ticket
    suspend fun inspect(node: Node, log: (String) -> Unit)
    fun openProbe(node:Node):ProbeLink
}
internal class LinkError(val title: String, val guidance: String = "已停止访问。请复制本次日志。") : Exception(title)

/** Harmless USB bus infrastructure (Hubs, Type-C Billboard/PD) that may coexist on OTG hubs or tablets. */
internal fun isHarmlessUsbInfra(d: UsbDevice): Boolean {
    if (d.vendorId == SONY) return false
    if (d.deviceClass == UsbConstants.USB_CLASS_HUB || d.deviceClass == 0x11) {
        return (0 until d.interfaceCount).none {
            d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE
        }
    }
    if (d.deviceClass == UsbConstants.USB_CLASS_PER_INTERFACE && d.interfaceCount > 0) {
        return (0 until d.interfaceCount).all {
            val c = d.getInterface(it).interfaceClass
            c == UsbConstants.USB_CLASS_HUB || c == 0x11
        }
    }
    return false
}

/** UsbManager authorizes each connection. The driver query uses only that connection's descriptor. */
internal class AndroidPort(private val app: Context, private val owner:(Int,Int)->String = ::currentDriver,
    private val readResponse:(Int,Int,ByteArray)->Int? = ::readInfoResponse,
    private val clearPipe:(Int,Int)->Int = ::clearEndpoint,
    private val foreground: () -> Boolean = { true }) : Port {
    private val usb: UsbManager get() = app.getSystemService(UsbManager::class.java)
        ?: throw LinkError("USB 服务不可用")

    override fun supported() = app.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
    private fun cameras() = usb.deviceList.values.filterNot(::isHarmlessUsbInfra).also { list ->
        if (list.any { it.vendorId != SONY || it.productId != MSC })
            throw LinkError("检测到其他 USB 设备或模式", "请只连接一台处于大容量存储模式的 ZV-E10。")
    }
    override fun devices() = cameras().map { Node(it.deviceName,it.productId) }

    private fun select(node: Node): UsbDevice {
        val d = cameras().singleOrNull()
        if (d == null || d.productId != node.pid || d.deviceName != node.path ||
            node.pid != MSC) throw LinkError("原 USB 设备已变化或不唯一")
        if (d.deviceClass == UsbConstants.USB_CLASS_VIDEO ||
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VIDEO })
            throw LinkError("当前是视频接口，已停止")
        return d
    }

    override fun granted(node: Node) = usb.hasPermission(select(node))
    override fun request(node: Node): Ticket {
        if (!foreground()) throw LinkError("请返回前台后再申请授权")
        val d=select(node)
        val action = app.packageName + ".AUTH." + UUID.randomUUID()
        val pending = PendingIntent.getBroadcast(app,0,Intent(action).setPackage(app.packageName),
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
        val ticket = object: BroadcastReceiver(), Ticket {
            @Volatile override var answered=false
                private set
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action==action) answered=true
            }
            override fun close() {
                pending.cancel()
                app.unregisterReceiver(this)
            }
        }
        ContextCompat.registerReceiver(app,ticket,IntentFilter(action),ContextCompat.RECEIVER_NOT_EXPORTED)
        try { usb.requestPermission(d,pending) } catch (e: Exception) {
            ticket.close()
            throw e
        }
        return ticket
    }

    private fun checkedDevice(node:Node):UsbDevice {
        val d=select(node)
        if (!foreground() || !usb.hasPermission(d)) throw LinkError("应用不在前台或授权失效")
        if (d.interfaceCount != 1) throw LinkError("相机的 USB 接口数量不匹配")
        val intf = d.getInterface(0)
        val ends=(0 until intf.endpointCount).map { intf.getEndpoint(it) }
        if (intf.id!=0 || intf.alternateSetting!=0 || intf.interfaceClass!=8 ||
            intf.interfaceSubclass!=6 || intf.interfaceProtocol!=80 || ends.size!=2 ||
            ends.any { it.type!=UsbConstants.USB_ENDPOINT_XFER_BULK } ||
            ends.map { it.direction }.toSet()!=setOf(UsbConstants.USB_DIR_IN,UsbConstants.USB_DIR_OUT))
            throw LinkError("存储接口特征不匹配")
        return d
    }

    private fun descriptor(conn:UsbDeviceConnection,node:Node):ByteArray {
        val raw=ByteArray(18)
        val count=conn.controlTransfer(UsbConstants.USB_DIR_IN,6,0x0100,0,raw,raw.size,1800)
        fun word(i: Int)= (raw[i].toInt() and 255) or ((raw[i+1].toInt() and 255) shl 8)
        if (count!=18 || raw[0].toInt()!=18 || raw[1].toInt()!=1 ||
            word(8)!=SONY || word(10)!=node.pid) throw LinkError("设备描述符不匹配","未取得有效的设备信息，未继续申请接口。")
        return raw
    }

    override suspend fun inspect(node: Node, log:(String)->Unit) {
        currentCoroutineContext().ensureActive()
        val d=checkedDevice(node)
        val conn=usb.openDevice(d) ?: throw LinkError("有授权，但无法打开设备")
        try {
            log("openDevice 成功 · ${node.code}")
            currentCoroutineContext().ensureActive()
            descriptor(conn,node)
            log("标准描述符 18/18 · VID/PID 与当前设备一致")
            log("接口 0 · 大容量存储 8/6/80 · 双向 Bulk")
        } finally {
            conn.close()
        }
    }

    override fun openProbe(node:Node):ProbeLink {
        val d=checkedDevice(node)
        val intf=d.getInterface(0)
        val endpoints=(0 until intf.endpointCount).map { intf.getEndpoint(it) }
        val source=endpoints.single { it.direction==UsbConstants.USB_DIR_IN }
        val sink=endpoints.single { it.direction==UsbConstants.USB_DIR_OUT }
        val conn=usb.openDevice(d) ?: throw LinkError("无法保持相机的 USB 连接")
        var handedOff=false
        try {
            val original=descriptor(conn,node)
            val link=object:ProbeLink {
                private var closed=false
                private var held=false
                private var queried=false
                private var matched=false
                private var checkedInfo=false
                override fun descriptorOk():Boolean {
                    if(closed || !foreground() || conn.fileDescriptor<0 || !granted(node)) return false
                    return descriptor(conn,node).contentEquals(original)
                }
                override fun driver() = if(closed) "已关闭" else owner(conn.fileDescriptor,intf.id)
                override fun claim(force:Boolean):Boolean {
                    check(!closed && !held && !queried)
                    if(!foreground() || !granted(node)) throw LinkError("申请接口前授权或前台状态变化")
                    held=conn.claimInterface(intf,force)
                    return held
                }
                override fun release():Boolean {
                    check(held && !closed)
                    held=false
                    return conn.releaseInterface(intf)
                }
                override fun inquire(log:(String)->Unit):InquiryResult {
                    check(held && !queried && !closed)
                    queried=true
                    return readInquiry(ThreadLocalRandom.current().nextInt(),
                        send={ conn.bulkTransfer(sink,it,it.size,2000) },
                        receive={ conn.bulkTransfer(source,it,it.size,2000) },log=log,
                        identity={vendor,product->matched=vendor.equals("Sony",true) && product=="DSC"})
                }
                override fun cameraInfo(guard:()->Unit,log:(String)->Unit):CameraInfo {
                    check(held && queried && !checkedInfo && !closed)
                    if(!matched) throw LinkError("相机自报信息不符合 Sony DSC，未查询固件")
                    checkedInfo=true
                    val fd=conn.fileDescriptor
                    if(fd<0) throw LinkError("原 USB 连接已关闭")
                    var last=0
                    return readCameraInfo(send={
                        last=conn.bulkTransfer(sink,it,it.size,3200)
                        last
                    },receive={ data ->
                        val read=if(data.size==8192 || data.size==512)
                            readResponse(fd,source.address,data) else null
                        last=read ?: conn.bulkTransfer(source,data,data.size,3200)
                        last
                    },guard=guard,log=log,recoverHalt={input->
                        val address=if(input) source.address else sink.address
                        recoverEndpoint(address,last,readStatus={ep->
                            val flags=ByteArray(2)
                            val length=conn.controlTransfer(0x82,0,0,ep,flags,2,900)
                            if(length==2 && flags[1].toInt()==0) flags[0].toInt() and 255 else -1
                        },clear={ep->
                            guard()
                            if(!held || closed || conn.fileDescriptor!=fd) throw LinkError("接口已变化，未操作端点")
                            clearPipe(fd,ep)
                        },log=log)
                    })
                }
                override fun switchToServiceMode(guard: () -> Unit, log: (String) -> Unit) {
                    check(held && !closed)
                    val fd = conn.fileDescriptor
                    if (fd < 0) throw LinkError("原 USB 连接已关闭")
                    val transport = AndroidUsbTransport(conn, source, sink) {
                        guard()
                        if (!held || closed || conn.fileDescriptor != fd) {
                            throw LinkError("切换期间原 USB 连接已变化")
                        }
                    }
                    val auth = SenserAuth(transport)
                    auth.start()
                    auth.authenticate(MSC, null, log)
                }
                override fun close() {
                    if(!closed) {
                        try { if(held) release() }
                        finally { closed=true; conn.close() }
                    }
                }
            }
            handedOff=true
            return link
        } finally {
            if(!handedOff) conn.close()
        }
    }
}
