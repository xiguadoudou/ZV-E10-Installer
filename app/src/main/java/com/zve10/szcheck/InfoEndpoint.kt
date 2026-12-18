package com.zve10.szcheck

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Linux usbdevice_fs.h. Only use the UsbManager-authorized descriptor of the
// claimed interface. Keep the USB address from its verified Bulk IN endpoint.
// usbdevfs_bulktransfer: ep, len, timeout, then an aligned user pointer.
internal fun bulkLayout(pointerSize:Int):Pair<Int,Int> = when(pointerSize) {
    4 -> 12 to 0xc0105502.toInt()
    8 -> 16 to 0xc0185502.toInt()
    else -> throw LinkError("当前系统的 USB 参数布局未识别")
}
private const val CLEAR_HALT=0x80045515.toInt()
private fun endpointOk(address:Int) = (address and 0x8f)==address && (address and 15)!=0

// Android bulkTransfer often collapses every error to -1. Preserve errno on
// the two large camera reply sizes. Return null only *before* submitting.
internal fun readInfoResponse(fd:Int,address:Int,out:ByteArray):Int? {
    check(fd>=0 && endpointOk(address) && address>=0x81)
    check(out.size==512 || out.size==8192)
    val ioctl=try { NativeLibrary.getInstance("c").getFunction("ioctl") }
        catch(_:LinkageError) { return null } catch(_:Exception) { return null }
    val (pos,op)=bulkLayout(Native.POINTER_SIZE)
    Memory(out.size.toLong()).use { bytes ->
        Memory(pos.toLong()+Native.POINTER_SIZE).use { request ->
            request.clear()
            request.setInt(0,address)
            request.setInt(4,out.size)
            request.setInt(8,3200)
            request.setPointer(pos.toLong(),bytes)
            val used=ioctl.invokeInt(arrayOf(fd,op,request))
            if(used<0) {
                val errno=Native.getLastError()
                return if(errno in 1..4095) -errno else -1
            }
            if(used>out.size) throw LinkError("设备回复超出请求范围")
            try { bytes.read(0,out,0,used) } finally { bytes.clear() }
            return used
        }
    }
}

// CLEAR_HALT through usbfs resets the host data toggle as well. No device,
// interface or bus reset. Do not clear an endpoint based on a generic -1.
internal fun recoverEndpoint(
    address:Int,result:Int,readStatus:(Int)->Int,clear:(Int)->Int,
    log:(String)->Unit
):Boolean {
    if(!endpointOk(address) || result>=0) return false
    val direction=if(address>=128) "IN" else "OUT"
    if(result==-32) log("Bulk $direction · EPIPE · 端点停顿")
    else if(result==-1) {
        val flags=readStatus(address)
        log("Bulk $direction · GET_STATUS $flags")
        if(flags!=1) return false
    } else {
        log("Bulk $direction · 系统错误码 ${-result} · 未操作端点")
        return false
    }
    val errno=clear(address)
    if(errno!=0) log("Bulk $direction · CLEAR_HALT 失败 · 系统错误码 $errno")
    return errno==0
}

internal fun clearEndpoint(fd:Int,address:Int):Int {
    check(fd>=0 && endpointOk(address))
    val argument=ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(address).array()
    val ioctl=NativeLibrary.getInstance("c").getFunction("ioctl")
    return if(ioctl.invokeInt(arrayOf(fd,CLEAR_HALT,argument))==0) 0
        else Native.getLastError().takeIf { it>0 } ?: -1
}
