package com.zve10.szcheck

import com.sun.jna.Native
import com.sun.jna.NativeLibrary

// Linux USBDEVFS_GETDRIVER = _IOW('U', 8, unsigned int + char[256]) on the four supported ABIs.
// Only query the descriptor handed to us by UsbManager. Do not open device paths or write sysfs.
internal const val GET_DRIVER = 0x41045508
internal fun driverQuery(fd: Int, id: Int, call: (Int, Int, ByteArray) -> Int): String {
    if (fd < 0 || id != 0) return "无效接口"
    return try {
        val data = ByteArray(260) // unsigned int interface = 0
        val error = call(fd, GET_DRIVER, data)
        if (error != 0) return "查询失败 errno=$error"
        val end = (4..259).firstOrNull { data[it] == 0.toByte() } ?: return "返回异常"
        val name = String(data, 4, end - 4, Charsets.US_ASCII)
        name.takeIf { it.matches(Regex("[A-Za-z0-9_.-]{1,48}")) } ?: "无法识别"
    } catch (_: LinkageError) { "系统不支持查询" }
      catch (_: Exception) { "无法查询" }
}

internal fun currentDriver(fd: Int, id: Int) = driverQuery(fd, id) { descriptor, op, data ->
    val ioctl = NativeLibrary.getInstance("c").getFunction("ioctl")
    if (ioctl.invokeInt(arrayOf(descriptor, op, data)) == 0) 0 else Native.getLastError().takeIf { it > 0 } ?: -1
}

