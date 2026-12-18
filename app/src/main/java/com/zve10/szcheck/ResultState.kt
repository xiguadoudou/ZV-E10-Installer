package com.zve10.szcheck

import android.content.Context
import android.hardware.usb.UsbManager

// A snapshot of what the phone currently lists. No device handle, app permission
// from an earlier enumeration, serial number or device path is retained here.
internal enum class UsbObservation(val label:String) {
    ABSENT("当前没有 USB 设备"),
    STORAGE_GRANTED("0d95 · 存储模式 · Android 已授权"),
    STORAGE_NEEDS_GRANT("0d95 · 存储模式 · Android 未授权"),
    SERVICE_GRANTED("0336 · Android 已授权 · 未建立服务会话"),
    SERVICE_NEEDS_GRANT("0336 · Android 未授权 · 未建立服务会话"),
    OTHER("USB 设备发生变化，未确认相机身份"),
    UNKNOWN("USB 状态暂不可用")
}

internal fun observeUsb(app: Context):UsbObservation {
    return try {
        val manager=app.getSystemService(UsbManager::class.java) ?: return UsbObservation.UNKNOWN
        val all=manager.deviceList.values
        if(all.isEmpty()) return UsbObservation.ABSENT
        val device=all.singleOrNull() ?: return UsbObservation.OTHER
        if(device.vendorId!=SONY) return UsbObservation.OTHER
        when(device.productId) {
            MSC -> if(manager.hasPermission(device)) UsbObservation.STORAGE_GRANTED else UsbObservation.STORAGE_NEEDS_GRANT
            SERVICE -> if(manager.hasPermission(device)) UsbObservation.SERVICE_GRANTED else UsbObservation.SERVICE_NEEDS_GRANT
            else -> UsbObservation.OTHER
        }
    } catch (_:Exception) { UsbObservation.UNKNOWN }
}

internal fun storageAdvice(volumes:List<LocalVolume>?):String = when {
    volumes==null -> "暂时无法核对手机存储，请以系统提示为准，勿直接拔线。"
    volumes.isEmpty() -> "当前未发现外接存储。若存储再次出现，请等读写结束并安全弹出后再断线。"
    volumes.size!=1 || !volumes.single().external -> "外接设备状态有变化，请在手机确认存储归属和读写状态，勿直接拔线。"
    else -> when(volumes.single().state) {
        "mounted","mounted_ro" -> "手机已重新挂载外接存储，等读写结束后请在系统安全弹出，再断线。"
        "ejecting" -> "手机正在弹出存储，请保持接线。"
        "checking" -> "手机正在检查存储，请保持接线，等待系统完成。"
        "unmounted" -> "手机报告存储已卸载。请留意重新挂载提示，确认相机存取灯已熄灭。"
        else -> "手机正在处理存储或状态未知，请保持接线，等待系统提示。"
    }
}

internal fun CameraInfo.compatibilityText():String = when {
    model!="ZV-E10" -> "机型不在项目支持范围内"
    firmware=="2.02" || firmware=="2.03" -> "固件在项目支持范围内"
    else -> "固件不在项目已验证范围内"
}

internal fun CheckUi.reportText():String = buildList {
    add(if(title.startsWith("ADB · ZV-E10") || title.startsWith("Root · ZV-E10")) title else "ZV-E10 · $title")
    compatibilityLine?.let { add(it) }
    if(install) {
        add("刷入方式 · ${mode.title}")
        if(preInstallLabel != null && preInstallLabel != pluginLabel) {
            add("升级前 · $preInstallLabel")
        }
        pluginLabel?.let { add("当前插件 · $it") }
        targetRelease?.let { add("目标版本 · ${it.label} (${it.sha256.take(12)}…)") }
    }
    else if(phase==Phase.PASSED) add("本次仅查询机身信息 · 未建立服务会话 · 机内插件版本未知")
    if(detail.isNotBlank()) add(detail)
    addAll(logs)
    phonePlugin?.let { add(it) }
    storageLine?.let { add("当前存储 · $it") }
}.joinToString("\n")

// Run only while the result page is visible. The first result is available as
// soon as the original handle closes. Keep only transitions and cap log growth.
internal class ResultObserver {
    private var previous:Pair<UsbObservation,String>?=null
    private var changes=0

    fun sample(current:CheckUi,usb:UsbObservation,storage:String):CheckUi {
        if(current.running || current.storageLine==null) return current
        val key=usb to storage
        if(previous==key) return current
        previous=key
        val line="释放后观察 · ${usb.label} · $storage"
        val logs=when {
            changes<12 && current.logs.lastOrNull()!=line -> current.logs+line
            changes==12 -> current.logs+"后续存储变化只更新当前状态"
            else -> current.logs
        }
        changes++
        return current.copy(storageLine=storage,logs=logs)
    }
}
