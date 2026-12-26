package com.zve10.szcheck

import android.hardware.usb.UsbConstants
import java.security.SecureRandom
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * End-to-end no-root (Shizuku + Android USB Host) inspector & installer for ZV-E10-Plugin.
 *
 * Flow:
 *  1. (Install mode) Fetch & verify latest GitHub release plugin bytes (or reuse cache).
 *  2. If camera is already 054c:0336, jump straight to 0336 USB permission & Senser auth (no Shizuku).
 *  3. Otherwise authorize Shizuku, wait for 054c:0d95 (or 0336), safely eject SD card,
 *     run INQUIRY + optional firmware query, and trigger SonySenserAuthDevice (0d95 -> 0336)
 *     while STILL holding interface 0.
 *  4. Wait for 054c:0336 on the same physical USB port, request Android USB permission,
 *     claim interface 0, run second SonySenserAuthDevice (with 0336 keys), verify health.
 *  5. Inspect mode: read firmware/state and report without modifying the camera.
 *     Install mode: run preflight, enter INST_READY and wait up to 10 minutes for the user
 *     to confirm the one-time nonce token, then write + verify with retries disabled.
 */
enum class RunAction { INSTALL, INSPECT, DISABLE_PRELOAD, RESTORE_WARMBOOT, DROP_WBI_SNAPSHOT }

internal class InstallRun(
    private val action: RunAction,
    private val bridge: Bridge,
    private val mscPort: Port,
    private val senserPort: SenserPort,
    private val local: () -> List<LocalVolume>,
    private val listen: (Target) -> Notices,
    private val loadPlugin: suspend ((String) -> Unit) -> PluginDownload,
    private val keys: SenserKeys,
    private val payload: ByteArray,
    private val catalog: VersionCatalog,
    private val manifest: InstallManifest = InstallManifest.DEFAULT,
    private val backupDir: java.io.File? = null,
    private val manualEject: Boolean = false,
    private val suFound: Boolean = false,
    private val front: () -> Boolean,
    private val clock: () -> Long,
    private val pause: suspend (Long) -> Unit,
    private val onFinish: (uncertain: Boolean, installed: PluginRelease?) -> Unit = { _, _ -> },
    private val emit: (CheckUi) -> Unit
) {
    private val runMode get() = if (manualEject) InstallMode.MANUAL else InstallMode.SHIZUKU
    private val inspectOnly get() = action == RunAction.INSPECT
    private val rollbackOnly get() = action == RunAction.DISABLE_PRELOAD
    private val restoreWarmBootOnly get() = action == RunAction.RESTORE_WARMBOOT
    private val dropSnapshotOnly get() = action == RunAction.DROP_WBI_SNAPSHOT
    private val start = clock()
    private val rng = SecureRandom()
    private var ui = CheckUi(
        mode = runMode,
        install = true,
        inspectOnly = inspectOnly,
        rollbackOnly = rollbackOnly,
        restoreWarmBootOnly = restoreWarmBootOnly,
        dropSnapshotOnly = dropSnapshotOnly,
        phase = if (manualEject) Phase.INST_PLUGIN else Phase.SHIZUKU,
        title = if (manualEject) "准备免权限连接" else "正在检查 Shizuku 权限",
        detail = ""
    )
    private var confirmation: CompletableDeferred<String?>? = null
    @Volatile private var manualProceedConfirmed = false
    private var writing = false
    private var bridgeUsed = false

    fun confirm(token: String) {
        confirmation?.complete(token)
    }

    fun decline() {
        confirmation?.complete(null)
    }

    fun confirmManualEject() {
        manualProceedConfirmed = true
    }

    private fun log(message: String) {
        ui = ui.copy(logs = (ui.logs + "+${clock() - start} ms  $message").takeLast(200))
        emit(ui)
    }

    private fun show(phase: Phase, title: String, detail: String) {
        ui = ui.copy(phase = phase, title = title, detail = detail)
        emit(ui)
        log(title)
    }

    private fun foreground() {
        if (!front()) throw LinkError("已离开前台，停止 USB 访问", "为避免中断或误操作，请保持应用在前台。")
    }

    private suspend fun resume(maxMs: Long = 10000L) {
        val end = clock() + maxMs
        while (!front() && clock() < end) {
            currentCoroutineContext().ensureActive()
            pause(150)
        }
        foreground()
    }

    private fun sameMsc(node: Node) {
        if (mscPort.devices().singleOrNull() != node || !mscPort.granted(node)) {
            throw LinkError("USB 设备或授权已变化")
        }
    }

    private fun sameService(node: Node) {
        if (senserPort.singleTarget() != node) {
            throw LinkError("0336 设备已断开或发生变化")
        }
        if (!senserPort.granted(node)) {
            throw LinkError("0336 的 Android 授权已失效")
        }
    }

    private suspend fun requestUsbPermission(
        node: Node,
        granted: () -> Boolean,
        request: () -> Ticket,
        stillPresent: () -> Boolean,
        title: String,
        detail: String
    ) {
        resume()
        if (granted()) {
            log("${node.code} · Android USB 权限已授予")
            return
        }
        show(if (node.pid == SERVICE) Phase.INST_SVC_AUTH else Phase.USB, title, detail)
        val end = clock() + 60000L
        request().use { ticket ->
            var answeredAt: Long? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!stillPresent()) throw LinkError("等待授权期间 USB 设备已断开")
                if (clock() >= end) throw LinkError("USB 授权超时", "请检查系统 USB 弹窗后重试。")
                if (granted()) break
                if (ticket.answered) {
                    val t = answeredAt ?: clock().also { answeredAt = it }
                    if (clock() - t >= 1500L) throw LinkError("Android 未授予 USB 访问权限", "未打开设备，不会重复弹窗。")
                }
                pause(120)
            }
        }
        resume()
        if (!stillPresent() || !granted()) throw LinkError("授权后 USB 设备或权限发生变化")
        log("${node.code} · 已取得 Android USB 权限")
    }

    internal suspend fun identifyVolume(node: Node): Target {
        val end = clock() + 17000L
        var last: Diagnosis? = null
        var seen = 0
        var multiSince: Long? = null
        while (clock() < end) {
            resume(4000L)
            sameMsc(node)
            val listing = bridge.listing()
            val volumes = local()
            val report = Pairing.diagnose(listing, volumes)
            if (report != last && seen++ < 10) {
                log(report.line)
            }
            last = report
            if (volumes.size > 1 || Pairing.rows(listing).size > 1) {
                val now = clock()
                val firstMulti = multiSince ?: now.also { multiSince = it }
                // Allow a short 2.5s settle window for transient OEM mount transitions
                // (e.g. stale removed entry clearing) before failing closed.
                if (now - firstMulti >= 2500L) {
                    throw LinkError(report.reason, report.guidance)
                }
                pause(350)
                continue
            }
            multiSince = null
            if (Pairing.unsupportedMountedId(listing, volumes)) {
                throw LinkError("系统卷标识格式未识别", "未请求弹出，请复制日志。")
            }
            Pairing.candidate(listing, volumes)?.let { return it }
            pause(450)
        }
        last?.let {
            log("匹配超时 · ${it.line}")
            throw LinkError(it.reason, it.guidance)
        }
        throw LinkError("等待读取相机存储超时", "请确认相机内已插入 SD 卡，且 USB 连接模式为「大容量存储」。")
    }

    private suspend fun waitSettleFallback(
        node: Node,
        target: Target,
        guard: suspend () -> Unit
    ) {
        val settleMs = 6000L
        log("系统限制读取内核磁盘计数（SELinux），改用 6 秒静置等待后由系统安全弹出")
        val begin = clock()
        val end = begin + settleMs
        var lastDisplay = -1L
        while (clock() < end) {
            currentCoroutineContext().ensureActive()
            guard()
            val left = ((end - clock() + 999) / 1000).coerceAtLeast(1L)
            if (left != lastDisplay) {
                lastDisplay = left
                ui = ui.copy(
                    title = "静置等待存储空闲 · $left 秒",
                    detail = "当前手机限制读取内核磁盘计数。请保持前台和接线、勿打开相册或文件管理器，倒计时结束后将自动安全弹出。"
                )
                emit(ui)
            }
            pause(minOf(350L, (end - clock()).coerceAtLeast(1L)))
        }
        guard()
        bridge.bindDisk(node, target)
        guard()
        if (!Pairing.unchanged(target, bridge.listing(), local())) {
            throw LinkError("最终核对时存储卷已变化，未弹出")
        }
        log("静置等待复核通过（6 秒），准备安全弹出相机存储")
    }

    internal suspend fun waitIdle(node: Node, target: Target, watch: Notices) {
        val window = IoWindow()
        val begin = clock()
        val end = begin + IoWindow.LIMIT_MS
        var lastDisplay = -1L
        var sampledOnce = false
        suspend fun guard() {
            resume(4000L)
            sameMsc(node)
            if (watch.notice != Notice.NONE || !Pairing.pinned(target, local())) {
                throw LinkError("存储状态已变化，已取消自动弹出")
            }
        }
        while (clock() < end) {
            currentCoroutineContext().ensureActive()
            guard()
            val stats = try {
                bridge.counters(target).also { sampledOnce = true }
            } catch (e: LinkError) {
                if (!sampledOnce && e.message == "无法读取整盘读写计数，未请求弹出") {
                    waitSettleFallback(node, target, ::guard)
                    return
                }
                throw e
            }
            val ready = window.observe(stats, clock())
            val left = ((end - clock() + 999) / 1000).coerceAtLeast(0L)
            if (left != lastDisplay) {
                lastDisplay = left
                ui = ui.copy(
                    title = "等待存储空闲 · 最多再等 $left 秒",
                    detail = "${window.current}。保持前台和接线，空闲后会自动弹出并切换服务模式。"
                )
                emit(ui)
            }
            if (ready && clock() < end) {
                guard()
                bridge.bindDisk(node, target)
                guard()
                if (!Pairing.unchanged(target, bridge.listing(), local())) {
                    throw LinkError("最终核对时存储卷已变化，未弹出")
                }
                if (window.observe(bridge.counters(target), clock(), confirming = true)) {
                    log("空闲复核通过 · ${window.summary()}")
                    return
                }
            }
            pause(minOf(480L, (end - clock()).coerceAtLeast(1L)))
        }
        throw LinkError("60 秒内未确认连续空闲", "请关闭访问相机的文件管理器或相册后重试。")
    }

    private suspend fun verifyEject(node: Node, target: Target, watch: Notices, link: ProbeLink): Boolean {
        val begin = clock()
        val end = begin + 12000L
        var dualChannelVerified = false
        while (watch.notice != Notice.COMPLETE && clock() < end) {
            sameMsc(node)
            val waited = clock() - begin
            if (watch.notice == Notice.INVALID || waited >= 3500L) {
                if (Pairing.gone(target, bridge.listing(), local())) {
                    dualChannelVerified = true
                    break
                }
                if (watch.notice == Notice.INVALID) throw LinkError("收到非预期的存储事件")
            }
            pause(120)
        }
        if (watch.notice == Notice.COMPLETE) {
            log("收到同一卷 EJECT → UNMOUNTED")
            repeat(2) {
                pause(650)
                if (!Pairing.gone(target, bridge.listing(), local()) || watch.notice != Notice.COMPLETE) {
                    throw LinkError("弹出后的两处存储状态不一致")
                }
                sameMsc(node)
                bridge.checkSession()
            }
        } else if (dualChannelVerified) {
            log("系统双通道确认存储已安全卸载（兼容部分机型广播顺序）")
            repeat(3) {
                pause(500)
                if (!Pairing.gone(target, bridge.listing(), local())) {
                    throw LinkError("弹出后的两处存储状态不一致")
                }
                sameMsc(node)
                bridge.checkSession()
            }
        } else {
            throw LinkError("未收到同一卷的完整弹出通知")
        }
        resume(3000L)
        if (!link.descriptorOk()) throw LinkError("弹出后原 USB 连接描述符已变化")
        return dualChannelVerified
    }

    private fun isVolumeActive(v: LocalVolume): Boolean =
        v.external && v.state in setOf("mounted", "mounted_ro", "checking", "ejecting")

    /**
     * No-Shizuku / No-Root fallback path: guides the user to safely eject the camera's USB
     * mass-storage volume manually via Android notification shade or Settings -> Storage,
     * verifies via StorageManager that no removable volume remains mounted, and only then
     * claims MSC interface 0 to switch 054c:0d95 -> 054c:0336.
     */
    internal suspend fun waitManualEject(node: Node) {
        manualProceedConfirmed = false
        show(
            Phase.MANUAL_EJECT,
            "请手动安全弹出相机存储（切勿拔线！）",
            "下拉手机通知栏或进「设置 → 存储」点击相机 U 盘的「弹出 / 卸载」，完成后返回本应用。"
        )
        val begin = clock()
        val end = begin + 180_000L // allow up to 3 minutes for user to navigate Settings
        var sawActive = false
        var cleanSince: Long? = null
        var lastStatus = ""
        while (clock() < end) {
            currentCoroutineContext().ensureActive()
            sameMsc(node)
            val vols = runCatching { local() }.getOrElse { emptyList() }
            val activeVols = vols.filter(::isVolumeActive)
            val now = clock()
            val elapsed = now - begin
            if (activeVols.isNotEmpty()) {
                sawActive = true
                cleanSince = null
                manualProceedConfirmed = false
                val states = activeVols.joinToString(" / ") { it.state }
                val st = "检测到相机外接存储仍在挂载（$states）。请勿拔线，去通知栏或「设置 → 存储」点「弹出」后返回本应用。"
                if (st != lastStatus || ui.manualEjectCanProceed) {
                    lastStatus = st
                    ui = ui.copy(manualEjectStatus = st, manualEjectCanProceed = false)
                    emit(ui)
                }
            } else if (sawActive) {
                if (cleanSince == null) {
                    cleanSince = now
                    log("已检测到外接存储停止挂载，等待返回前台复核")
                }
                val settled = now - cleanSince >= 1500L
                val st = if (!front()) {
                    "已检测到存储安全卸载，请返回本应用继续切换服务模式。"
                } else {
                    "已确认外接存储卸载，正在复核稳定性…"
                }
                if (st != lastStatus || ui.manualEjectCanProceed) {
                    lastStatus = st
                    ui = ui.copy(manualEjectStatus = st, manualEjectCanProceed = false)
                    emit(ui)
                }
                if (settled && front()) {
                    // Final double check after a short pause
                    pause(500)
                    sameMsc(node)
                    val recheck = runCatching { local() }.getOrElse { emptyList() }.filter(::isVolumeActive)
                    if (recheck.isEmpty() && front()) {
                        log("手动弹出复核通过 · Android 外接存储已完全卸载")
                        ui = ui.copy(manualEjectStatus = "", manualEjectCanProceed = false)
                        emit(ui)
                        return
                    }
                    cleanSince = null
                }
            } else {
                val canClick = elapsed >= 4500L && front()
                val st = if (canClick) {
                    "系统未上报已挂载的相机存储卷（可能您刚弹出完成，或本机型不向应用公开外接卷）。请务必先在通知栏/设置确认已点「弹出」，再点下方按钮继续。"
                } else {
                    "正在等待手机识别相机存储卷（${((4500L - elapsed + 999) / 1000).coerceAtLeast(1)} 秒）…"
                }
                if (st != lastStatus || ui.manualEjectCanProceed != canClick) {
                    lastStatus = st
                    ui = ui.copy(manualEjectStatus = st, manualEjectCanProceed = canClick)
                    emit(ui)
                }
                if (canClick && manualProceedConfirmed) {
                    foreground()
                    sameMsc(node)
                    val recheck = runCatching { local() }.getOrElse { emptyList() }.filter(::isVolumeActive)
                    if (recheck.isNotEmpty()) {
                        manualProceedConfirmed = false
                        sawActive = true
                        continue
                    }
                    log("用户已手动确认外接存储安全弹出（未见活动挂载卷），继续切换 0336")
                    ui = ui.copy(manualEjectStatus = "", manualEjectCanProceed = false)
                    emit(ui)
                    return
                }
            }
            pause(250)
        }
        throw LinkError("等待手动弹出超时（3 分钟）", "请确认已在手机通知栏或设置中安全弹出相机存储后重试。")
    }

    private suspend fun switchFromMscManual(node: Node): String? {
        requestUsbPermission(
            node = node,
            granted = { mscPort.granted(node) },
            request = { mscPort.request(node) },
            stillPresent = { mscPort.devices().singleOrNull() == node },
            title = "正在核对相机 · ${node.code}",
            detail = "若 Android 请求 USB 访问权限，请点「允许」（第 1/2 次授权）。"
        )
        sameMsc(node)
        mscPort.inspect(node, ::log)

        waitManualEject(node)

        var mscInfo: CameraInfo? = null
        mscPort.openProbe(node).use { link ->
            foreground()
            sameMsc(node)
            val preDriver = link.driver()
            val driverOk = preDriver in setOf("usb-storage", "uas", "查询失败 errno=61")
            if (!driverOk) {
                throw LinkError("无法确认相机 USB 接口状态（$preDriver），已停止切换")
            }
            show(Phase.INST_SWITCH, "正在切换相机到服务模式（0336）", "保持原线不动。切换时设备短暂消失属正常现象，请勿拔线。")
            mscInfo = runInquiryAndSwitch(
                link = link,
                expectedDriver = if (preDriver == "查询失败 errno=61") null else preDriver,
                guard = { _ ->
                    if (!front()) throw LinkError("切换期间已离开前台")
                    sameMsc(node)
                    val activeVols = runCatching { local() }.getOrElse { emptyList() }.filter(::isVolumeActive)
                    if (activeVols.isNotEmpty()) {
                        throw LinkError("检测到外接存储重新挂载，为防损卡已停止切换")
                    }
                },
                log = ::log
            )
        }
        mscInfo?.let {
            ui = ui.copy(camera = it)
            if (it.firmware !in setOf("2.02", "2.03") && !inspectOnly) {
                log("提示：MSC 读取固件为 ${it.firmware}，进入服务模式后将再次以 /version.txt 核验")
            }
        }
        return null
    }

    private suspend fun switchFromMsc(node: Node): String? {
        requestUsbPermission(
            node = node,
            granted = { mscPort.granted(node) },
            request = { mscPort.request(node) },
            stillPresent = { mscPort.devices().singleOrNull() == node },
            title = "正在核对相机 · ${node.code}",
            detail = "若 Android 请求 USB 访问权限，请点允许。"
        )
        sameMsc(node)
        mscPort.inspect(node, ::log)
        val origin = runCatching { bridge.portLocation(node) }.getOrNull()
        if (origin != null) log("已记录 0d95 物理端口 · $origin")

        show(Phase.VOLUME, "正在识别存储并等待读写停止", "保持前台和接线，空闲后将安全弹出并切换到服务模式。")
        val target = identifyVolume(node)
        log("已匹配唯一新增存储卷")

        var mscInfo: CameraInfo? = null
        mscPort.openProbe(node).use { link ->
            listen(target).use { watch ->
                bridge.bindDisk(node, target)
                sameMsc(node)
                foreground()
                val preDriver = link.driver()
                if (preDriver != "usb-storage" && preDriver != "uas") {
                    throw LinkError("无法确认原 USB 存储驱动（$preDriver），未请求弹出")
                }
                waitIdle(node, target, watch)
                bridge.eject(target) {
                    foreground()
                    sameMsc(node)
                    if (link.driver() != preDriver) throw LinkError("弹出前原驱动发生变化")
                    if (watch.notice != Notice.NONE || !Pairing.pinned(target, local())) {
                        throw LinkError("最终核对时卷已变化")
                    }
                    show(Phase.EJECT, "正在安全弹出相机存储", "保持接线，等待系统完成。")
                }
                show(Phase.VERIFY, "正在复核弹出结果", "核对卸载通知、挂载状态与 USB 授权。")
                val dualChannelEject = verifyEject(node, target, watch, link)
                show(Phase.INST_SWITCH, "正在切换相机到服务模式（0336）", "保持原线不动。切换时设备短暂消失属正常现象，请勿拔线。")
                mscInfo = runInquiryAndSwitch(
                    link = link,
                    expectedDriver = preDriver,
                    guard = { held ->
                        if (!front()) throw LinkError("切换期间已离开前台")
                        if (held) {
                            val vols = local()
                            val ev = watch.notice
                            val removed = ev == Notice.REMOVED && vols.isEmpty()
                            if (!Pairing.localGone(target, vols) || (!dualChannelEject && ev != Notice.COMPLETE && !removed)) {
                                throw LinkError("切换前存储状态已变化")
                            }
                        } else {
                            sameMsc(node)
                            bridge.checkSession()
                        }
                    },
                    log = ::log
                )
            }
        }
        mscInfo?.let {
            ui = ui.copy(camera = it)
            if (it.firmware !in setOf("2.02", "2.03") && !inspectOnly) {
                log("提示：MSC 读取固件为 ${it.firmware}，进入服务模式后将再次以 /version.txt 核验")
            }
        }
        return origin
    }

    private suspend fun waitForService(origin: String?): Node {
        show(Phase.INST_SVC_WAIT, "等待服务模式设备（0336）", "保持原线不动，等待相机重枚举。")
        val end = clock() + 35000L
        var sawGone = false
        while (clock() < end) {
            currentCoroutineContext().ensureActive()
            foreground()
            val current = try {
                senserPort.singleTarget()
            } catch (_: LinkError) {
                null
            }
            if (current == null) {
                if (!sawGone) {
                    sawGone = true
                    log("原 0d95 已离线，等待 0336 重新枚举")
                }
            } else if (current.pid == SERVICE) {
                if (origin != null && bridgeUsed) {
                    val loc = runCatching { bridge.portLocation(current) }.getOrNull()
                    if (loc != null && loc != origin) {
                        throw LinkError("切换期间物理 USB 端口发生变化", "原端口 $origin，新端口 $loc，已停止。")
                    }
                    if (loc != null) log("0336 与原 0d95 物理端口一致 · $loc")
                }
                log("已发现服务模式设备 · ${current.code} (${current.path})")
                return current
            }
            pause(150)
        }
        throw LinkError("等待 0336 服务模式超时", "请保持电量充足，断开后重启相机并重试。")
    }

    private suspend fun waitForUserConfirmation(
        node: Node,
        handle: SenserHandle,
        cam: CamSession,
        state: CameraPluginState,
        label: String,
        release: PluginRelease?
    ): Boolean {
        val token = ByteArray(16).also { rng.nextBytes(it) }
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
        val deferred = CompletableDeferred<String?>()
        confirmation = deferred
        val deadline = clock() + 600_000L // 10 minutes
        val same = release != null && state.target == "file" && state.configured == true &&
            state.sha256.isNotBlank() && state.sha256 == release.sha256
        val needsColdSwitch = !rollbackOnly && !restoreWarmBootOnly && !inspectOnly && state.warmMode == "2"
        ui = ui.copy(
            phase = Phase.INST_READY,
            title = when {
                rollbackOnly -> "确认恢复原厂引导（dmode=3）"
                restoreWarmBootOnly -> "确认恢复原厂暖启动（warm.mode=2）"
                needsColdSwitch -> "核对版本：需先切冷启动再安装"
                same -> "插件已是本次版本"
                else -> "核对版本并确认安装"
            },
            detail = when {
                rollbackOnly -> "仅恢复 dmode=3、清空 preload 并清理看门狗，不触碰 /etc/ld.so.preload 或 kemco.txt。确认窗口 10 分钟。"
                restoreWarmBootOnly -> "将备份当前 kemco.txt，严格仅改 1 字节恢复原厂 warm.mode=2 并回读 SHA-256 校验。确认窗口 10 分钟。"
                needsColdSwitch -> "检测到本机为出厂暖启动（warm.mode=2）。确认后将先备份原厂 kemco.txt、仅改 1 字节切换冷启动（warm.mode=0）并全文回读校验，随后安装插件。"
                else -> "请核对相机固件、基线字节与插件版本。确认窗口 10 分钟，超时将自动结束连接。"
            },
            pluginState = state,
            preInstallLabel = label,
            pluginLabel = label,
            targetRelease = release,
            confirmToken = token,
            confirmSeconds = 600
        )
        emit(ui)
        log("预检通过，等待用户确认（最长 10 分钟）")
        try {
            var lastSec = 600
            while (true) {
                currentCoroutineContext().ensureActive()
                val leftMs = deadline - clock()
                if (leftMs <= 0L) {
                    throw LinkError("等待确认已到期，未开始写入")
                }
                if (!front()) {
                    // Keep checking USB presence; if user returns within timeout, they can still confirm.
                }
                sameService(node)
                val sec = ((leftMs + 999) / 1000).toInt()
                if (sec != lastSec) {
                    lastSec = sec
                    ui = ui.copy(confirmSeconds = sec)
                    emit(ui)
                }
                val answer = withTimeoutOrNull(minOf(1000L, leftMs)) { deferred.await() }
                if (deferred.isCompleted) {
                    if (answer == null) {
                        log("用户选择结束连接，不安装")
                        return false
                    }
                    if (answer != token || clock() >= deadline) {
                        throw LinkError("确认令牌已过期或不匹配，未开始写入")
                    }
                    foreground()
                    sameService(node)
                    if (!handle.descriptorOk() || !cam.health()) {
                        throw LinkError("原 0336 连接未通过确认前复核，未开始写入")
                    }
                    return true
                }
            }
        } finally {
            confirmation = null
        }
    }

    suspend fun run() {
        try {
            if (!senserPort.supported()) throw LinkError("手机未报告 USB Host 支持")
            log("安装清单 · v${manifest.manifestVersion}（${manifest.sourceLabel}）· 目标 ${manifest.targetPath}")

            // 1. Check if 0336 is already attached; otherwise check Shizuku FIRST (unless manual no-permission mode).
            val existing = runCatching { senserPort.singleTarget() }.getOrNull()
            val alreadyService = existing?.pid == SERVICE
            if (alreadyService) {
                log("检测到相机已处于 0336 服务模式，跳过弹出步骤")
            } else if (manualEject) {
                log("纯免权限模式（手动弹出）· 跳过 Shizuku 与 Root 检测")
                if (existing != null || senserPort.allCount() > 0) {
                    throw LinkError(
                        "请先在未接线时开始",
                        "若相机已连接（大容量存储模式），请先在手机通知栏安全弹出并拔线，再点击开始。"
                    )
                }
                foreground()
                val preVols = runCatching { local() }.getOrElse { emptyList() }.filter(::isVolumeActive)
                if (preVols.isNotEmpty()) {
                    throw LinkError("接线前已检测到其他外接存储", "请先安全弹出其他 U 盘/读卡器，只连接这台相机。")
                }
            } else {
                show(Phase.SHIZUKU, "正在检查 Shizuku 权限", "暂时不要接线。首次使用请允许 Shizuku 授权。")
                if (existing != null || senserPort.allCount() > 0) {
                    throw LinkError(
                        "请先在未接线时开始",
                        "若相机已连接（大容量存储模式），请先在系统安全弹出并断线，再点击开始。"
                    )
                }
                foreground()
                val uid = bridge.authorize(::log)
                bridgeUsed = true
                ui = ui.copy(uid = uid)
                resume()
                bridge.prepareDisks()
                foreground()
                if (!Pairing.empty(bridge.listing(), local()) || senserPort.allCount() > 0) {
                    throw LinkError("接线前已检测到 USB 设备或外接存储", "请先安全弹出已有外接存储，只连接这台相机。")
                }
            }

            // 2. Fetch / verify latest plugin (install mode only)
            var download: PluginDownload? = null
            if (action == RunAction.INSTALL) {
                show(Phase.INST_PLUGIN, "正在检查最新插件", "暂时不要接线。若本地已有同版本且 SHA-256 一致，将直接使用缓存。")
                val dl = loadPlugin { status ->
                    ui = ui.copy(phonePlugin = status)
                    emit(ui)
                }
                download = dl
                val viaNote = dl.via?.let { "（$it）" }.orEmpty()
                val status = "手机插件缓存 · ${dl.release.label} · ${dl.source.label}$viaNote · 校验通过"
                ui = ui.copy(phonePlugin = status, targetRelease = dl.release)
                log(status)
            }

            // 3. Connect camera (or use already-attached 0336)
            val svcNode: Node = if (alreadyService) {
                existing!!
            } else {
                show(
                    Phase.CONNECT,
                    "现在可以连接相机",
                    "保持插卡，相机设为「大容量存储」并开机，连接 OTG 数据线。勿打开卡内文件。"
                )
                val end = clock() + 120_000L
                var attached: Node? = null
                while (clock() < end) {
                    currentCoroutineContext().ensureActive()
                    foreground()
                    val found = senserPort.singleTarget()
                    if (found != null) {
                        attached = found
                        break
                    }
                    pause(180)
                }
                val node = attached ?: throw LinkError("等待相机连接超时", "请检查 OTG 数据线、相机供电和大容量存储设置。")
                if (node.pid == SERVICE) {
                    log("直接接入了 0336 服务模式")
                    node
                } else {
                    val origin = if (manualEject) switchFromMscManual(node) else switchFromMsc(node)
                    waitForService(origin)
                }
            }

            // Acquire 0336 Android USB permission
            requestUsbPermission(
                node = svcNode,
                granted = { senserPort.granted(svcNode) },
                request = { senserPort.request(svcNode) },
                stillPresent = { senserPort.singleTarget() == svcNode },
                title = "等待 0336 的 Android USB 授权",
                detail = "请核对系统弹窗中的应用与设备，点「允许」后保持前台，不需要拔线。"
            )

            senserPort.openService(svcNode, ::log).use { handle ->
                foreground()
                sameService(svcNode)
                if (!handle.descriptorOk()) throw LinkError("0336 描述符复核失败")

                val ordinary = handle.claim(false)
                if (!ordinary) {
                    if (handle.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE && local().isNotEmpty()) {
                        throw LinkError("0336 接口被存储驱动占用且存在挂载卷", "未强制接管，请安全弹出后重试。")
                    }
                    log("0336 普通申请未取得接口，尝试强制接管（当前驱动：${handle.driver()}）")
                    if (!handle.claim(true)) throw LinkError("无法取得 0336 USB 接口", "可能被系统或其他应用占用。")
                }
                log("0336 接口 0 已占用 · 驱动 ${handle.driver()}")
                pause(700)

                val guard: () -> Unit = {
                    if (!front()) throw LinkError("操作期间已离开前台，已停止")
                    sameService(svcNode)
                }
                val transport = handle.transport(guard)
                val auth = SenserAuth(transport)
                show(Phase.INST_SENSER_AUTH, "正在执行 0336 服务模式认证", "正在与相机完成 Sony-PMCA-RE 三轮握手，请保持接线。")
                auth.start()
                auth.authenticate(SERVICE, keys, ::log)
                log("0336 服务模式认证通过")

                val channel = SenserChannel(transport, SERVICE)
                val cam = CamSession(auth, channel, payload, clock = clock, sleepMs = Thread::sleep, log = ::log)
                try {
                    if (!cam.health()) throw LinkError("0336 服务通道健康检查未通过")
                    log("0336 服务通道健康检查通过")

                    val checkLink: () -> Unit = {
                        guard()
                        if (!handle.descriptorOk()) throw LinkError("原 0336 连接描述符变化")
                    }

                    if (dropSnapshotOnly) {
                        show(Phase.INST_PRECHECK, "正在检查 WBI 快照状态并发送清除请求", "仅通知内核丢弃旧暖启动快照，不修改插件文件或 kemco.txt。")
                        val state = PluginInstaller.inspectState(cam, checkLink, ::log, manifest)
                        val label = catalog.describe(state, null)
                        ui = ui.copy(camera = CameraInfo("ZV-E10", state.firmware), pluginState = state, pluginLabel = label)
                        val dropped = PluginInstaller.dropWbiSnapshot(cam, checkLink, ::log)
                        show(
                            Phase.PASSED,
                            if (dropped) "已清除 WBI 暖启动快照" else "已尝试清除 WBI 快照",
                            "请严格按以下顺序完成真冷启动（缺一步都会重新恢复旧快照）：\n" +
                                "1. 若手机重新挂载了存储，请先在手机安全弹出，暂时保持插线或先拔线前务必正常关机；\n" +
                                "2. 拨相机物理电源开关「正常关机」，等红灯完全熄灭后再多等 15 秒（切勿开机直接拔电池）；\n" +
                                "3. 拔掉数据线，取出相机电池等至少 10 秒；\n" +
                                "4. 装回电池并「插回 SD 卡」（拔卡会触发自动停用），正常开机后在拍摄界面按 C1 查看插件菜单。"
                        )
                        onFinish(false, null)
                    } else if (restoreWarmBootOnly) {
                        show(Phase.INST_PRECHECK, "正在读取当前启动配置（warm.mode）", "确认后再恢复原厂暖启动 warm.mode=2。")
                        val state = PluginInstaller.inspectState(cam, checkLink, ::log, manifest)
                        val label = catalog.describe(state, null)
                        ui = ui.copy(camera = CameraInfo("ZV-E10", state.firmware))
                        if (state.warmMode == "2") {
                            ui = ui.copy(pluginState = state, pluginLabel = label)
                            show(Phase.PASSED, "当前已是原厂暖启动（warm.mode=2）", "${state.summary}\n\n无需修改相机设置。")
                            onFinish(false, null)
                        } else {
                            val proceed = waitForUserConfirmation(svcNode, handle, cam, state, label, null)
                            if (!proceed) {
                                val advice = FailureGuide.build(runMode, Phase.INST_READY, "已结束连接，未修改设置", "", false, false, suFound)
                                ui = ui.copy(advice = advice)
                                show(Phase.STOPPED, "已结束连接，未修改设置", "相机启动配置保持原样。")
                                onFinish(false, null)
                            } else {
                                writing = true
                                cam.writing = true
                                show(Phase.INST_WRITE, "正在恢复原厂暖启动（warm.mode=2）", "仅修改 1 字节并回读 SHA-256，请勿拔线或断电。")
                                PluginInstaller.switchWarmMode(cam, '2', backupDir, checkLink, ::log)
                                ui = ui.copy(
                                    pluginState = state.copy(warmMode = "2"),
                                    pluginLabel = "已恢复原厂暖启动（warm.mode=2）"
                                )
                                show(
                                    Phase.PASSED,
                                    "已恢复原厂暖启动（warm.mode=2）",
                                    "已将 /setting/kemco.txt 精确修改 1 字节恢复为 warm.mode=2 并通过全文 SHA-256 回读校验。\n" +
                                        "请安全弹出存储后关机取电池 5 秒冷启动生效。"
                                )
                                onFinish(false, null)
                            }
                        }
                    } else if (rollbackOnly) {
                        show(Phase.INST_PRECHECK, "正在读取当前启动配置与插件状态", "确认后再恢复原厂 dmode=3。")
                        val state = PluginInstaller.inspectState(cam, checkLink, ::log, manifest)
                        val label = catalog.describe(state, null)
                        ui = ui.copy(camera = CameraInfo("ZV-E10", state.firmware))
                        val proceed = waitForUserConfirmation(svcNode, handle, cam, state, label, null)
                        if (!proceed) {
                            val advice = FailureGuide.build(runMode, Phase.INST_READY, "已结束连接，未修改设置", "", false, false, suFound)
                            ui = ui.copy(advice = advice)
                            show(Phase.STOPPED, "已结束连接，未修改设置", "相机启动配置保持原样。")
                            onFinish(false, null)
                        } else {
                            writing = true
                            cam.writing = true
                            show(Phase.INST_WRITE, "正在恢复原厂引导（dmode=3）", "请勿拔线或断电。")
                            PluginInstaller.disablePreload(cam, checkLink, ::log, manifest)
                            ui = ui.copy(
                                pluginState = state.copy(configured = false, dmode = "3", preloadState = "未读到", bootGuard = BootGuardStatus(present = false)),
                                pluginLabel = "已停用插件引导（dmode=3）"
                            )
                            show(
                                Phase.PASSED,
                                "已恢复原厂引导（dmode=3）",
                                "已清空 /setting/mode/preload 并清理看门狗计数。\n" +
                                    "请安全弹出存储后关机取电池 5 秒冷启动。如需同步清除 .so 本体与回滚 NVRAM Backup，可在 SD 卡根目录新建空文件 ZVP_UNINSTALL 开机一次。"
                            )
                            onFinish(false, null)
                        }
                    } else if (inspectOnly) {
                        show(Phase.INST_PRECHECK, "正在检查相机插件与启动配置", "只读检查，不会修改相机文件或设置。")
                        val state = PluginInstaller.inspectState(cam, checkLink, ::log, manifest)
                        val label = catalog.describe(state, null)
                        ui = ui.copy(
                            camera = CameraInfo("ZV-E10", state.firmware),
                            pluginState = state,
                            pluginLabel = label
                        )
                        log("检查完成 · $label")
                        show(
                            Phase.PASSED,
                            label,
                            "${state.summary}\n\n已发送结束指令并释放 USB。未改动相机文件。"
                        )
                        onFinish(false, null)
                    } else {
                        val dl = checkNotNull(download)
                        show(Phase.INST_PRECHECK, "正在预检固件、启动设置与插件状态", "请保持接线与前台。")
                        val preflight = PluginInstaller.preflight(cam, checkLink, ::log, manifest)
                        val label = catalog.describe(preflight.state, dl.release)
                        ui = ui.copy(camera = CameraInfo("ZV-E10", preflight.state.firmware))
                        val proceed = waitForUserConfirmation(svcNode, handle, cam, preflight.state, label, dl.release)
                        if (!proceed) {
                            val advice = FailureGuide.build(runMode, Phase.INST_READY, "已结束连接，未安装", "", false, false, suFound)
                            ui = ui.copy(advice = advice)
                            show(Phase.STOPPED, "已结束连接，未安装", "未改动相机文件或启动设置。")
                            onFinish(false, null)
                        } else {
                            if (sha256Hex(dl.bytes) != dl.release.sha256) {
                                throw LinkError("插件摘要变化，已停止写入")
                            }
                            writing = true
                            cam.writing = true
                            val hadSnapshot = preflight.state.warmMode == "2" || preflight.state.ssbootState == "snapshot"
                            PluginInstaller.install(
                                cam = cam,
                                blob = dl.bytes,
                                expectedSha = dl.release.sha256,
                                method = preflight.method,
                                check = checkLink,
                                onStage = { p, t, d -> show(p, t, d) },
                                log = ::log,
                                manifest = manifest,
                                currentWarmMode = preflight.state.warmMode,
                                ssbootState = preflight.state.ssbootState,
                                backupDir = backupDir
                            )
                            ui = ui.copy(
                                pluginLabel = "已安装 · ${dl.release.label}",
                                pluginState = preflight.state.copy(
                                    target = "file",
                                    sha256 = dl.release.sha256,
                                    configured = true,
                                    dmode = "3p",
                                    warmMode = "0",
                                    preloadState = "匹配"
                                )
                            )
                            val postSteps = if (hadSnapshot) {
                                "已写入 ${dl.release.label} 并已发送 WBI 快照清除（image_drop）。\n" +
                                    "请严格按顺序退出暖启动快照：\n" +
                                    "1. 若手机挂载了存储请先安全弹出；\n" +
                                    "2. 先拨相机物理电源开关「正常关机」，等存取灯熄灭后再多等 15 秒（切勿开机直接抠电池）；\n" +
                                    "3. 拔线并取出电池 ≥ 10 秒；\n" +
                                    "4. 装回电池并「插回 SD 卡」开机，在拍摄界面按 C1 查看菜单。"
                            } else {
                                "已写入 ${dl.release.label} 并通过最终校验。\n" +
                                    "若手机重新挂载了相机存储，请先在手机安全弹出；等存取灯熄灭后正常关机、拔线并取出电池 ≥ 10 秒完成冷启动；插回 SD 卡开机后在拍摄界面按 C1 查看菜单。"
                            }
                            show(
                                Phase.PASSED,
                                "安装校验通过 · ${dl.release.tag}",
                                postSteps
                            )
                            onFinish(false, dl.release)
                        }
                    }
                } finally {
                    cam.stop()
                    log("已发送 StopSenser 结束服务会话")
                }
            }
            log("0336 USB 连接已关闭")
        } catch (e: CancellationException) {
            onFinish(writing, null)
            throw e
        } catch (e: LinkError) {
            val advice = FailureGuide.build(runMode, ui.phase, e.title, e.guidance, writing, false, suFound)
            ui = ui.copy(uncertain = writing, advice = advice)
            val detail = if (writing) {
                "${e.guidance}\n⚠️ 确认写入后发生中断，结果待核实。请勿立即重刷，先保持供电并复制日志，随后使用「仅检查相机插件状态」核对。"
            } else {
                e.guidance
            }
            show(Phase.STOPPED, e.title, detail)
            onFinish(writing, null)
        } catch (e: Exception) {
            val msg = "${e.javaClass.simpleName}: ${e.message ?: "未知错误"}"
            val advice = FailureGuide.build(runMode, ui.phase, "操作中断", msg, writing, false, suFound)
            ui = ui.copy(uncertain = writing, advice = advice)
            val detail = if (writing) {
                "确认写入后发生异常（${e.javaClass.simpleName}），结果待核实。请勿立即重刷，复制日志后先用「仅检查相机插件状态」核对。"
            } else {
                "操作中断（$msg）。请复制日志。"
            }
            show(Phase.STOPPED, "操作中断", detail)
            onFinish(writing, null)
        }
    }
}
