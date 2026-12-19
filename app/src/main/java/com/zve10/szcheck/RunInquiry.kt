package com.zve10.szcheck

import java.io.Closeable

/** One authorized UsbDeviceConnection. Owned and closed by the caller. */
internal interface ProbeLink: Closeable {
    fun descriptorOk(): Boolean
    fun driver(): String
    fun claim(force:Boolean):Boolean
    fun release():Boolean
    fun inquire(log:(String)->Unit): InquiryResult
    fun cameraInfo(guard:()->Unit,log:(String)->Unit):CameraInfo
    fun switchToServiceMode(guard:()->Unit,log:(String)->Unit) {
        throw LinkError("当前测试连接不支持切换服务模式")
    }
}

/** Caller supplies a live foreground, session, device, permission and unmounted-volume guard.
 * No retry of the actual query. No suspension between claim, fixed transaction and release. */
internal fun runInquiry(link:ProbeLink, guard:(held:Boolean)->Unit, log:(String)->Unit):CameraInfo {
    fun checkOriginal() {
        guard(false)
        if(!link.descriptorOk()) throw LinkError("设备描述符变化，未申请接口")
        if(link.driver()!="usb-storage") throw LinkError("原存储驱动已变化，未接管接口")
        guard(false)
    }

    checkOriginal()
    val ordinary=link.claim(false)
    if(!ordinary) {
        log("接口仍由系统占用，复核已弹出的原存储卷")
        checkOriginal()
        if(!link.claim(true)) throw LinkError("未能取得原相机存储接口")
    }
    val info:CameraInfo
    try {
        log(if(ordinary) "普通申请已取得接口" else "已临时取得原存储接口")
        if(link.driver()!="usbfs") throw LinkError("未确认接口已交给本应用，跳过查询")
        guard(true)
        if(link.inquire(log)!=InquiryResult.VERIFIED) throw LinkError("设备查询未完整通过，已停止读取固件")
        info=link.cameraInfo(guard={
            guard(true)
            if(link.driver()!="usbfs") throw LinkError("存储接口归属变化，已停止读取固件")
        }, log=log)
    } finally {
        if(!runCatching { link.release() }.getOrDefault(false))
            throw LinkError("接口释放结果待核实")
        log("相机存储接口已释放")
    }
    return info
}

/**
 * Claims MSC interface 0 (detaching usb-storage after verified eject), runs INQUIRY +
 * optional camera info check, and triggers SonySenserAuthDevice on 0d95 while STILL
 * holding interface 0 so the camera re-enumerates directly into 0336.
 */
internal fun runInquiryAndSwitch(
    link: ProbeLink,
    expectedDriver: String? = "usb-storage",
    guard: (held: Boolean) -> Unit,
    log: (String) -> Unit
): CameraInfo? {
    fun checkOriginal() {
        guard(false)
        if (!link.descriptorOk()) throw LinkError("设备描述符变化，未申请接口")
        if (expectedDriver != null) {
            val drv = link.driver()
            val detached = drv == "查询失败 errno=61"
            if (drv != expectedDriver && !detached) {
                throw LinkError("原存储驱动已变化（$drv），未接管接口")
            }
        }
        guard(false)
    }

    checkOriginal()
    val ordinary = link.claim(false)
    if (!ordinary) {
        log("接口仍由系统占用，复核已弹出的原存储卷")
        checkOriginal()
        if (!link.claim(true)) throw LinkError("未能取得原相机存储接口")
    }
    var switched = false
    var info: CameraInfo? = null
    try {
        log(if (ordinary) "普通申请已取得 0d95 接口" else "已临时取得 0d95 存储接口")
        if (link.driver() != "usbfs") throw LinkError("未确认接口已交给本应用，停止切换")
        guard(true)
        val inq = link.inquire(log)
        if (inq != InquiryResult.VERIFIED && inq != InquiryResult.NAME_WARNING) {
            throw LinkError("设备 INQUIRY 未通过，已停止切换模式")
        }
        if (inq == InquiryResult.VERIFIED) {
            info = link.cameraInfo(guard = {
                guard(true)
                if (link.driver() != "usbfs") throw LinkError("存储接口归属变化，已停止读取固件")
            }, log = log)
        }
        log("正在发送 Sony-PMCA-RE 模式切换握手（0d95 → 0336）")
        link.switchToServiceMode(guard = {
            guard(true)
            if (link.driver() != "usbfs") throw LinkError("切换前存储接口归属变化")
        }, log = log)
        switched = true
        log("0d95 模式切换握手完成，等待相机重枚举为 0336")
    } finally {
        // After successful MSC auth, the camera immediately drops 0d95 to re-enumerate
        // as 0336, so releaseInterface may return false/ENODEV.
        val released = runCatching { link.release() }.getOrDefault(false)
        if (!released && !switched) {
            throw LinkError("接口释放结果待核实")
        }
        log(if (released) "0d95 接口已释放" else "0d95 已开始重枚举，关闭旧句柄")
    }
    return info
}
