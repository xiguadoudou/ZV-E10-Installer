package com.zve10.szcheck

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Root (1.3.3 OTG) engine: runs `su` + bundled arm64 Python/libusb `session.py`
 * with journaled `/sys/module/usb_storage/parameters/quirks` rules.
 * Keeps `1.3.3` safety guarantees intact while emitting unified [CheckUi] updates.
 */
internal data class ShellResult(val exitCode: Int, val output: String)
internal data class RootRuntimeInfo(
    val home: String,
    val digest: String,
    val pluginFile: File? = null,
    val manifestFile: File? = null
)

internal object RootShell {
    private val lock = Mutex()

    fun isSuPresent(): Boolean {
        val dirs = (System.getenv("PATH") ?: "/system/bin:/system/xbin:/sbin:/vendor/bin:/su/bin:/debug_ramdisk")
            .split(':')
        return dirs.any { dir ->
            dir.isNotBlank() && runCatching { File(dir, "su").exists() }.getOrDefault(false)
        }
    }

    suspend fun exec(command: String, limitSeconds: Long = 90): ShellResult = lock.withLock {
        withContext(Dispatchers.IO) {
            val process = try {
                ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            } catch (e: IOException) {
                throw LinkError("无法启动 su", "请确认本机已 Root 并为本应用授予独立 Root 权限。")
            }
            process.outputStream.close()
            val out = ByteArrayOutputStream()
            val reader = thread(isDaemon = true, name = "OTG-shell-log") {
                runCatching {
                    process.inputStream.use { input ->
                        val temp = ByteArray(4096)
                        while (true) {
                            val n = input.read(temp)
                            if (n < 0) break
                            if (out.size() < 65536) out.write(temp, 0, minOf(n, 65536 - out.size()))
                        }
                    }
                }
            }
            try {
                if (!process.waitFor(limitSeconds, TimeUnit.SECONDS)) {
                    process.destroy()
                    if (!process.waitFor(1, TimeUnit.SECONDS)) process.destroyForcibly()
                    throw LinkError("Root 授权或命令超时（${limitSeconds} 秒）", "请检查 Root 管理器的授权弹窗。")
                }
                reader.join(1500)
                ShellResult(process.exitValue(), out.toString("UTF-8").trim())
            } finally {
                if (process.isAlive) process.destroy()
            }
        }
    }

    suspend fun checkRoot() {
        val result = exec("id -u", 60)
        if (result.exitCode != 0 || result.output.lineSequence().none { it.trim() == "0" }) {
            throw LinkError("没有获得 Root 权限", "请确认本机已 Root，并在授权管理器中允许本应用使用 Root。")
        }
    }
}

internal class RootRuntimeManager(private val context: Context) {
    companion object {
        private const val BASE = "/data/local/tmp/zve10_installer_otg"
        private const val STATE = "$BASE/state"
        private val SCRIPTS = listOf("session.py", "usb_host.py", "installer_checks.py", "libusb_package.py", "primer.py")
        private const val CAM_SHA = "53a645c2dab6e286f5e3e9baabf12f08ef66cbc1c75498c7db3374c20611a0f7"
        private const val LIB_SHA = "74d041c49e0c7d5a4c798ce15b783d76de790874c78c39d33c3425ea3a6b4deb"

        fun rulesJournalExists(): Boolean = false // Checked via RootShell when needed
    }

    private fun env(home: String): String {
        val prefix = "$home/runtime/usr"
        val repo = "$home/ZVE10-Plugin"
        return "PREFIX='$prefix' PYTHONHOME='$prefix' PYTHONNOUSERSITE=1 " +
            "LD_LIBRARY_PATH='$prefix/lib' PATH='$prefix/bin:/system/bin:/vendor/bin' " +
            "TMPDIR='$prefix/tmp' PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PYTHONIOENCODING=utf-8 " +
            "ZVP_REPO_DIR='$repo' ZVP_PRIVATE_STATE='$STATE' " +
            "ZVP_LIBUSB_SO='$prefix/lib/libusb-1.0.so' PMCA_ROOT='$repo/third_party/pmca' " +
            "CAM_USB_TIMEOUT=30000"
    }

    fun command(runtime: RootRuntimeInfo, restore: Boolean = false, inspect: Boolean = false): String {
        val dir = runtime.home
        require(dir.matches(Regex("$BASE/runtime-[0-9a-f]{24}")))
        val args = when {
            inspect -> "--inspect"
            restore -> "--restore"
            else -> ""
        }
        val input = if (restore || inspect) {
            ""
        } else {
            val file = requireNotNull(runtime.pluginFile)
            require(file.parentFile == context.cacheDir && file.name.matches(Regex("zvp-[0-9A-Za-z-]+[.]part")))
            require(!file.absolutePath.contains("'") && runtime.digest.matches(Regex("[a-f0-9]{64}")))
            "ZVP_EXPECTED_SHA256='${runtime.digest}' ZVP_PLUGIN_FILE='${file.absolutePath}' "
        }
        val manifestEnv = runtime.manifestFile?.let { mf ->
            require(mf.parentFile == context.cacheDir && !mf.absolutePath.contains("'"))
            "ZVP_MANIFEST_FILE='${mf.absolutePath}' "
        }.orEmpty()
        return "umask 077; cd '$dir/ZVE10-Plugin' && exec /system/bin/env ${env(dir)} $manifestEnv$input" +
            "'$dir/runtime/usr/bin/python' '$dir/scripts/session.py' $args"
    }

    suspend fun prepare(
        download: PluginDownload?,
        log: (String) -> Unit,
        manifest: InstallManifest? = null
    ): RootRuntimeInfo = withContext(Dispatchers.IO) {
        if ("arm64-v8a" !in Build.SUPPORTED_ABIS) {
            throw LinkError("此 Root 模式需要 arm64-v8a 手机", "请改用 Shizuku 免 Root 模式。")
        }
        val stage = File.createTempFile("otg-", ".tmp", context.cacheDir)
        check(stage.delete() && stage.mkdir())
        try {
            log("正在核对 Root 模式 USB 工具（runtime-arm64 + camera-host）")
            val names = listOf("runtime-arm64.bin", "camera-host.bin") + SCRIPTS.map { "scripts/$it" }
            val stamp = MessageDigest.getInstance("SHA-256")
            val checksums = names.associateWith { name ->
                val dest = File(stage, name)
                dest.parentFile?.mkdirs()
                val hash = MessageDigest.getInstance("SHA-256")
                context.assets.open(name).use { input ->
                    dest.outputStream().buffered().use { out ->
                        val buf = ByteArray(65536)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            hash.update(buf, 0, n)
                        }
                    }
                }
                val bytes = hash.digest()
                stamp.update(bytes)
                bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }
            }
            val version = stamp.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }.take(24)
            val home = "$BASE/runtime-$version"
            val repo = "$home/ZVE10-Plugin"
            val bin = "$home/runtime/usr/bin/python"
            val src = stage.absolutePath
            check(!src.contains("'"))
            val stageChecks = checksums.entries.joinToString("\n") { (name, sum) -> "verify '$src/$name' '$sum'" }
            val scriptChecks = SCRIPTS.joinToString("\n") { name -> "verify '$home/scripts/$name' '${checksums.getValue("scripts/$name")}'" }
            val preparation = """
                set -e
                umask 077
                verify() {
                    actual=${'$'}(sha256sum "${'$'}1")
                    [ "${'$'}{actual%% *}" = "${'$'}2" ] || { echo "资源校验失败 ${'$'}1"; exit 3; }
                }
                if [ ! -d '$BASE' ]; then mkdir -m 700 '$BASE'; fi
                [ ! -L '$BASE' ] && [ "${'$'}(stat -c '%u:%a' '$BASE')" = '0:700' ] || { echo '临时目录权限异常'; exit 4; }
                mkdir -p '$STATE'
                if [ ! -f '$home/.ready' ]; then
                    $stageChecks
                    rm -rf '$home'
                    mkdir -p '$home/runtime' '$home/scripts'
                    tar -xzf '$src/runtime-arm64.bin' -C '$home/runtime'
                    tar -xzf '$src/camera-host.bin' -C '$home'
                    cp '$src/scripts/'*.py '$home/scripts/'
                    mkdir -p '$home/runtime/usr/tmp'
                    chmod 700 '$home/runtime/usr/tmp' '$home/runtime/usr/bin/python3.14'
                fi
                $scriptChecks
                verify '$repo/third_party/camtool/cam.py' '$CAM_SHA'
                verify '$repo/third_party/camtool/jiritsu_lib.py' '$LIB_SHA'
                [ -x '$bin' ]
                ${env(home)} '$bin' -c 'import sys; sys.path.insert(0, "$home/scripts"); sys.path.insert(0, "$repo/third_party/camtool"); import usb, Cryptodome, elftools, cam, jiritsu_lib, libusb_package, usb_host, installer_checks; print("RUNTIME_OK")'
                touch '$home/.ready'
            """.trimIndent()
            val r = RootShell.exec(preparation, 120)
            if (r.exitCode != 0 || r.output.lineSequence().none { it == "RUNTIME_OK" }) {
                throw LinkError("手机端 USB 工具初始化失败 (${r.exitCode})", r.output.takeLast(430))
            }
            log("Root 工具核对通过 · Camtool 4497c1f")
            val mf = manifest?.rawJson?.takeIf { it.isNotBlank() }?.let { raw ->
                File.createTempFile("zvp-mf-", ".json", context.cacheDir).also { it.writeText(raw, Charsets.UTF_8) }
            }
            if (download == null) return@withContext RootRuntimeInfo(home, "", null, mf)
            ReleasePolicy.verify(download.release, download.bytes)
            val file = File.createTempFile("zvp-", ".part", context.cacheDir)
            try {
                file.writeBytes(download.bytes)
                RootRuntimeInfo(home, download.release.sha256, file, mf)
            } catch (e: Exception) {
                file.delete()
                mf?.delete()
                throw e
            }
        } finally {
            stage.deleteRecursively()
        }
    }

    suspend fun restoreUsbRules(log: (String) -> Unit): Boolean {
        RootShell.checkRoot()
        val info = prepare(null, log)
        val r = RootShell.exec(command(info, restore = true), 60)
        for (line in r.output.lineSequence()) {
            if (line.startsWith("ZVP:")) {
                runCatching {
                    val obj = JSONObject(line.removePrefix("ZVP:"))
                    val msg = obj.optString("message", "")
                    if (msg.isNotBlank()) log(msg)
                }
            } else if (line.isNotBlank()) {
                log(line)
            }
        }
        return r.exitCode == 0
    }
}

internal class RootSession private constructor(private val process: Process) {
    private val writer: BufferedWriter = process.outputStream.bufferedWriter(Charsets.UTF_8)
    @Volatile private var closed = false
    @Volatile private var sentFlash = false

    @Synchronized
    fun send(line: String) {
        if (closed || !process.isAlive || sentFlash) return
        if (line.startsWith("FLASH ")) sentFlash = true
        writer.write(line)
        writer.newLine()
        writer.flush()
    }

    suspend fun readLines(onLine: suspend (String) -> Unit): Int = withContext(Dispatchers.IO) {
        process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                onLine(line)
            }
        }
        if (process.waitFor(8, TimeUnit.SECONDS)) process.exitValue() else -1
    }

    @Synchronized
    fun requestExit() {
        if (closed || sentFlash) return
        runCatching { send("EXIT") }
        closed = true
        runCatching { writer.close() }
    }

    fun finish() {
        requestExit()
        if (!sentFlash && process.isAlive && !process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroy()
        }
        closed = true
        runCatching { writer.close() }
    }

    companion object {
        fun start(command: String): RootSession = RootSession(
            ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        )
    }
}

internal object RootEventParser {
    fun parseCameraState(obj: JSONObject, fwRaw: String = ""): CameraPluginState {
        val fw = obj.optString("firmware", "").ifBlank { obj.optString("label", "") }
        val target = obj.optString("target", "unknown")
        val sha = obj.optString("target_sha256", obj.optString("sha256", ""))
        val confVal = obj.opt("configured")
        val configured: Boolean? = when (confVal) {
            is Boolean -> confVal
            else -> null
        }
        val msg = obj.optString("message", "").trim()
        val warm = obj.optString("warm_mode", "0")
        val dmode = if (configured == true) "3p" else if (configured == false) "3" else "未知"
        val preload = if (configured == true) "匹配" else if (configured == false) "不匹配" else "未知"
        return CameraPluginState(
            firmware = fw,
            firmwareRaw = fwRaw.ifBlank { obj.optString("version", "") },
            target = target,
            sha256 = sha,
            configured = configured,
            dmode = dmode,
            warmMode = warm,
            preloadState = preload,
            summary = msg.ifBlank { "固件 $fw · dmode=$dmode · warm.mode=$warm · 加载配置$preload" }
        )
    }
}

/**
 * Orchestrates the 1.3.3 Root Python/libusb session and emits unified [CheckUi] updates.
 */
internal class RootRun(
    private val inspectOnly: Boolean,
    private val runtime: RootRuntimeManager,
    private val loadPlugin: suspend ((String) -> Unit) -> PluginDownload,
    private val catalog: VersionCatalog,
    private val manifest: InstallManifest = InstallManifest.DEFAULT,
    private val clock: () -> Long,
    private val onSessionStart: () -> Unit,
    private val onSessionEnd: (uncertain: Boolean, restoreNeeded: Boolean, installed: PluginRelease?) -> Unit,
    private val emit: (CheckUi) -> Unit
) {
    private val start = clock()
    private val nonceRegex = Regex("(?i)(?<![0-9a-f])(?:[0-9a-f]{24}|[0-9a-f]{32})(?![0-9a-f])")
    private var ui = CheckUi(
        mode = InstallMode.ROOT,
        install = true,
        inspectOnly = inspectOnly,
        phase = Phase.ROOT_AUTH,
        title = "正在检测 Root 权限",
        detail = "请在 Root 管理器弹窗中允许本应用，暂时不要插线。"
    )
    private var session: RootSession? = null
    private var writing = false
    private var restoreFailed = false
    private var done = false
    private var cancelled = false
    private var workerError: String? = null
    private var inspectionState: CameraPluginState? = null
    private var activeToken: String? = null

    fun confirm(token: String) {
        val s = session ?: return
        if (activeToken == null || token != activeToken || writing) return
        activeToken = null
        writing = true
        s.send("FLASH $token")
    }

    fun decline() {
        cancelled = true
        session?.requestExit()
    }

    fun stop() {
        if (writing) return
        cancelled = true
        session?.requestExit()
    }

    private fun log(raw: String) {
        val clean = nonceRegex.replace(raw.take(640), "[已隐藏]").trim()
        if (clean.isBlank()) return
        ui = ui.copy(logs = (ui.logs + "+${clock() - start} ms  $clean").takeLast(200))
        emit(ui)
    }

    private fun show(phase: Phase, title: String, detail: String) {
        ui = ui.copy(phase = phase, title = title, detail = detail)
        emit(ui)
        log(title)
    }

    private fun handleEvent(obj: JSONObject, download: PluginDownload?) {
        val ev = obj.optString("event", "")
        val msg = obj.optString("message", "")
        when (ev) {
            "phase" -> when (obj.optString("stage", "")) {
                "waiting" -> show(Phase.CONNECT, "现在可以连接相机", msg.ifBlank { "先开机、设为「大容量存储」，再插上 OTG 数据线。" })
                "transition" -> show(Phase.INST_SWITCH, "正在切换相机到服务模式（0336）", msg.ifBlank { "切换时短暂消失属正常现象，请勿拔线。" })
                "connect" -> show(Phase.INST_SENSER_AUTH, "正在连接并认证 0336 服务接口", msg.ifBlank { "保持原线与前台。" })
                "inspect" -> show(Phase.INST_PRECHECK, "正在检查相机插件与启动配置", msg.ifBlank { "只读检查，不会修改相机。" })
                "precheck" -> show(Phase.INST_PRECHECK, "正在预检固件、启动设置与插件状态", msg)
                "upload" -> show(Phase.INST_UPLOAD, msg.ifBlank { "正在上传插件" }, "请勿断电、拔线或切换应用。")
                "readback" -> show(Phase.INST_READBACK, msg.ifBlank { "正在回读暂存文件，核对 SHA-256" }, "请保持接线与供电。")
                "install" -> show(Phase.INST_WRITE, msg.ifBlank { "正在写入临时副本并应用配置" }, "请勿断电、拔线或切换应用。")
                "verify" -> show(Phase.INST_VERIFY, msg.ifBlank { "正在最终校验目标文件与启动配置" }, "即将完成，请保持接线。")
            }
            "usb", "connected", "log" -> if (msg.isNotBlank()) log(msg)
            "warning" -> if (msg.isNotBlank()) log("⚠️ $msg")
            "uploaded" -> log("暂存文件回读通过 · ${obj.optLong("size")} 字节")
            "installed" -> log("已收到目标文件与配置写入确认")
            "verified" -> log("最终内容及启动配置通过核对")
            "tick" -> {
                val sec = obj.optInt("seconds", 0).coerceIn(0, 600)
                if (ui.phase == Phase.INST_READY) {
                    ui = ui.copy(confirmSeconds = sec)
                    emit(ui)
                }
            }
            "ready" -> {
                val st = RootEventParser.parseCameraState(obj)
                val label = catalog.describe(st, download?.release)
                val tok = obj.optString("token", "")
                activeToken = tok
                val same = st.target == "file" && st.configured == true &&
                    st.sha256.isNotBlank() && st.sha256 == download?.release?.sha256
                val needsCold = st.warmMode == "2"
                ui = ui.copy(
                    phase = Phase.INST_READY,
                    title = when {
                        needsCold -> "核对版本：需先切冷启动再安装"
                        same -> "插件已是本次版本"
                        else -> "核对版本并确认安装"
                    },
                    detail = if (needsCold) "检测到本机为出厂暖启动（warm.mode=2）。确认后将先备份原厂 kemco.txt、仅改 1 字节切换冷启动（warm.mode=0）并全文回读校验，随后安装插件。"
                        else "请核对相机固件与插件版本。确认窗口 10 分钟，超时将自动结束连接。",
                    camera = CameraInfo("ZV-E10", st.firmware),
                    pluginState = st,
                    preInstallLabel = label,
                    pluginLabel = label,
                    targetRelease = download?.release,
                    confirmToken = tok,
                    confirmSeconds = 600
                )
                emit(ui)
                log("预检通过 · 固件 ${st.firmware} · $label")
            }
            "inspection" -> {
                val st = RootEventParser.parseCameraState(obj)
                inspectionState = st
                log("已读取机内插件状态 · 固件 ${st.firmware}")
            }
            "done" -> {
                done = true
                log("Root 会话回报安装校验通过")
            }
            "restore_failed" -> {
                restoreFailed = true
                log("⚠️ ${msg.ifBlank { "恢复手机原 USB 存储设置失败" }}")
            }
            "error" -> {
                workerError = msg.ifBlank { "USB 会话异常" }
                if (obj.optBoolean("uncertain", false)) writing = true
                log("❌ $workerError")
            }
            "closed" -> {
                if (obj.optBoolean("cancelled", false)) cancelled = true
            }
        }
    }

    suspend fun run() {
        var runtimeInfo: RootRuntimeInfo? = null
        var download: PluginDownload? = null
        var started = false
        try {
            show(Phase.ROOT_AUTH, "正在检测 Root 权限", "请在 Root 管理器弹窗中允许本应用，暂时不要插线。")
            RootShell.checkRoot()
            ui = ui.copy(uid = 0)
            log("Root 权限已通过 · UID 0")

            if (!inspectOnly) {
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

            show(Phase.ROOT_PREPARE, "正在准备 Root USB 工具", "核对内置 Python/libusb 与校验脚本，暂时不要插线。")
            log("安装清单 · v${manifest.manifestVersion}（${manifest.sourceLabel}）· 目标 ${manifest.targetPath}")
            runtimeInfo = runtime.prepare(download, ::log, manifest)

            started = true
            onSessionStart()
            val cmd = runtime.command(runtimeInfo, inspect = inspectOnly)
            val proc = RootSession.start(cmd)
            session = proc
            val exit = try {
                proc.readLines { line ->
                    if (line.startsWith("ZVP:")) {
                        val obj = runCatching { JSONObject(line.removePrefix("ZVP:")) }.getOrNull()
                        if (obj != null) handleEvent(obj, download)
                    } else if (line.isNotBlank()) {
                        log(line)
                    }
                }
            } finally {
                proc.finish()
                session = null
            }

            when {
                inspectOnly && inspectionState != null && exit == 0 && workerError == null -> {
                    val st = inspectionState!!
                    val label = catalog.describe(st, null)
                    ui = ui.copy(
                        camera = CameraInfo("ZV-E10", st.firmware),
                        pluginState = st,
                        pluginLabel = label,
                        restoreNeeded = restoreFailed
                    )
                    show(Phase.PASSED, label, "${st.summary}\n\n已结束会话并恢复手机 USB 设置。未改动相机文件。")
                    onSessionEnd(false, restoreFailed, null)
                }
                !inspectOnly && done && exit == 0 && workerError == null -> {
                    val dl = download!!
                    val newLabel = "已安装 · ${dl.release.label}"
                    ui = ui.copy(
                        pluginLabel = newLabel,
                        pluginState = ui.pluginState?.copy(target = "file", sha256 = dl.release.sha256, configured = true, dmode = "3p", preloadState = "匹配"),
                        restoreNeeded = restoreFailed
                    )
                    show(
                        Phase.PASSED,
                        "安装校验通过 · ${dl.release.tag}",
                        "已写入 ${dl.release.label} 并通过最终校验，手机原 USB 设置已恢复。\n" +
                            "请确认相机存取灯熄灭后安全断开连接，相机关机并取出电池至少 5 秒完成冷启动；开机后在拍摄界面按 C1 查看菜单。"
                    )
                    onSessionEnd(false, restoreFailed, dl.release)
                }
                cancelled && !writing -> {
                    val advice = FailureGuide.build(InstallMode.ROOT, ui.phase, "已结束连接，未安装", "", false, restoreFailed, true)
                    ui = ui.copy(restoreNeeded = restoreFailed, advice = advice)
                    show(Phase.STOPPED, if (inspectOnly) "已取消检查" else "已结束连接，未安装", "未改动相机文件或启动设置。")
                    onSessionEnd(false, restoreFailed, null)
                }
                else -> {
                    val msg = workerError ?: "连接进程异常退出（退出码 $exit）"
                    val isUncertain = writing
                    val advice = FailureGuide.build(InstallMode.ROOT, ui.phase, msg, "", isUncertain, restoreFailed, true)
                    ui = ui.copy(uncertain = isUncertain, restoreNeeded = restoreFailed, advice = advice)
                    show(
                        Phase.STOPPED,
                        if (isUncertain) "写入中断 · 结果待核实" else "操作已停止",
                        msg
                    )
                    onSessionEnd(isUncertain, restoreFailed, null)
                }
            }
        } catch (e: CancellationException) {
            session?.requestExit()
            if (started) onSessionEnd(writing, restoreFailed, null)
            throw e
        } catch (e: LinkError) {
            val isUncertain = writing
            val advice = FailureGuide.build(InstallMode.ROOT, ui.phase, e.title, e.guidance, isUncertain, restoreFailed, true)
            ui = ui.copy(uncertain = isUncertain, restoreNeeded = restoreFailed, advice = advice)
            show(Phase.STOPPED, e.title, e.guidance)
            if (started) onSessionEnd(isUncertain, restoreFailed, null)
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            val isUncertain = writing
            val advice = FailureGuide.build(InstallMode.ROOT, ui.phase, "操作中断", msg, isUncertain, restoreFailed, true)
            ui = ui.copy(uncertain = isUncertain, restoreNeeded = restoreFailed, advice = advice)
            show(Phase.STOPPED, "操作中断", msg)
            if (started) onSessionEnd(isUncertain, restoreFailed, null)
        } finally {
            runtimeInfo?.pluginFile?.delete()
            runtimeInfo?.manifestFile?.delete()
        }
    }
}
