package com.zve10.szcheck

import java.security.SecureRandom
import java.util.Locale

internal data class PreflightResult(
    val state: CameraPluginState,
    val method: String
)

/**
 * Exact Kotlin port of `ZV-E10-OTG-1.3.3/app/src/main/assets/scripts/installer_checks.py`.
 * Only fixed operations are allowed; no user-supplied shell commands ever enter.
 */
internal object PluginInstaller {
    val SUPPORTED = mapOf(
        "30110_05.2025031501" to "2.02",
        "30110_06.2026060501" to "2.03"
    )
    const val REMOTE_PLUGIN_TMP = "/tmp/jiritsu/libzve10plugin.so"
    const val REMOTE_SLICES_TMP = "/tmp/jiritsu/_zvp_slices.bin"
    const val REMOTE_BG_TMP = "/tmp/jiritsu/_zvp_bg.bin"
    const val REMOTE_BOOT_GUARD = "/tmp/zvp_boot_guard"
    const val TARGET = "/log/libzve10plugin.so"
    const val STAGED = "/log/.zvp_tmp"
    const val PRELOAD_VALUE = "/usr/tool/libmcheckb.so:/log/libzve10plugin.so"

    // Upstream baseline firmware byte anchors (tools/probe_zve10_runtime.py)
    const val NETSVC_SO_PATH = "/usr/lib/libNetService.so"
    const val NETSVC_OFFSET = 416440
    val NETSVC_EXPECT = byteArrayOf(0x90.toByte(), 0xb5.toByte(), 0x95.toByte(), 0xb0.toByte())
    const val CAUTION_SO_PATH = "/usr/lib/CautionConfig.so"
    const val CAUTION_OFFSET = 14121188
    val CAUTION_EXPECT = byteArrayOf(0x20)
    const val BOOT_GUARD_MAGIC = 0x5A564247 // 'ZVBG'

    private val TOOLS = linkedMapOf(
        "sha" to "sha256sum",
        "bbsha" to "busybox sha256sum",
        "cmp" to "cmp",
        "bbcmp" to "busybox cmp"
    )
    private val VERSION_REGEX = Regex("(?<!\\d)30110_\\d{2}\\.\\d{8,14}(?!\\d)")
    private val SHA_REGEX = Regex("0:([a-fA-F0-9]{64})[ \\t]+[^ \\t\\r\\n]+")
    private val rng = SecureRandom()

    private fun token(): String = ByteArray(12).also { rng.nextBytes(it) }
        .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private fun requireMount(cam: CamSession) {
        if (!cam.ensureMount()) throw LinkError("相机临时目录不可用，已停止")
    }

    private fun settingsLines(tok: String): List<String> = listOf(
        "v=\$(cat /setting/mode/dmode 2>/dev/null) || v=UNKNOWN; echo $tok/mode=\"\$v\"",
        "v=\$(cat /setting/mode/preload 2>/dev/null) || v=UNKNOWN; echo $tok/preload=\"\$v\"",
        "v=\$(grep '^warm[.]mode=' /setting/kemco.txt 2>/dev/null) || v=UNKNOWN; echo $tok/warm=\"\$v\""
    )

    private fun runtimeDiagLines(tok: String): List<String> = listOf(
        "v=UNKNOWN; if [ -r /proc/ssboot/state ]; then read -r v < /proc/ssboot/state 2>/dev/null || v=UNKNOWN; fi; echo $tok/ssboot=\"\$v\"",
        "v=UNKNOWN; if [ -r /proc/cmdline ]; then read -r c < /proc/cmdline 2>/dev/null; for w in \$c; do case \"\$w\" in warm.mode=*) v=\"\$w\"; break;; esac; done; fi; echo $tok/cmdline_warm=\"\$v\""
    )

    internal fun parseAnchorBytes(
        raw: ByteArray,
        anchors: List<FirmwareAnchor> = InstallManifest.DEFAULT.anchors
    ): Pair<Boolean, String> {
        val total = anchors.sumOf { it.expectedBytes.size }
        if (raw.size != total) return false to "固件基线字节长度异常（实收 ${raw.size}/$total 字节）"
        var pos = 0
        var allOk = true
        val parts = mutableListOf<String>()
        for (a in anchors) {
            val expect = a.expectedBytes
            val slice = raw.copyOfRange(pos, pos + expect.size)
            pos += expect.size
            val ok = slice.contentEquals(expect)
            if (!ok) allOk = false
            val hex = slice.joinToString(" ") { "%02x".format(Locale.ROOT, it) }
            val shortName = a.path.substringAfterLast('/').removeSuffix(".so")
            parts.add("$shortName=$hex(${if (ok) "OK" else "不符"})")
        }
        return allOk to parts.joinToString(" · ")
    }

    internal fun parseBootGuardBytes(raw: ByteArray): BootGuardStatus {
        if (raw.size < 16) return BootGuardStatus(present = true, magicOk = false)
        val b = java.nio.ByteBuffer.wrap(raw, 0, 16).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val magic = b.int
        val ver = b.int
        val fail = b.int
        val trip = b.int
        return BootGuardStatus(
            present = true,
            magicOk = magic == BOOT_GUARD_MAGIC,
            version = ver,
            failCount = fail,
            tripCount = trip
        )
    }

    private fun verifyFirmwareAnchors(
        cam: CamSession,
        manifest: InstallManifest,
        requireMatch: Boolean,
        log: (String) -> Unit
    ): Pair<Boolean, String> {
        requireMount(cam)
        val ddSeq = manifest.anchors.joinToString("; ") { a ->
            "dd if=${a.path} bs=1 skip=${a.offset} count=${a.expectedBytes.size} 2>/dev/null"
        }
        val cmd = "($ddSeq) > $REMOTE_SLICES_TMP"
        val (rc, _) = cam.sh(cmd, timeoutMs = 35000L)
        if (rc != 0) {
            if (requireMatch) throw LinkError("无法读取原厂固件基线字节（状态 $rc）", "为防止在不兼容固件上误写，已停止。")
            return false to "读取失败（状态 $rc）"
        }
        val raw = try {
            val (readRc, data) = cam.read(REMOTE_SLICES_TMP)
            if (readRc != 1L) ByteArray(0) else data
        } finally {
            runCatching { cam.jiritsuDelete(REMOTE_SLICES_TMP) }
        }
        val (ok, detail) = parseAnchorBytes(raw, manifest.anchors)
        log("原厂固件字节锚点 · $detail")
        if (requireMatch && !ok) {
            throw LinkError(
                "固件原厂基线字节校验未通过",
                "检测到 $detail。此固件可能过旧或已被修改，禁止安装。"
            )
        }
        return ok to detail
    }

    private fun readBootGuard(cam: CamSession, manifest: InstallManifest, log: (String) -> Unit): BootGuardStatus {
        val tok = token()
        val bgPath = manifest.bootGuardPath
        val cmd = "if [ -f $bgPath ]; then cp $bgPath $REMOTE_BG_TMP && echo $tok/bg=1; else echo $tok/bg=0; fi"
        val (rc, out) = cam.sh(cmd, timeoutMs = 25000L)
        if (rc != 0 || "$tok/bg=1" !in out) {
            log("看门狗状态 · 无 $bgPath（健康或未触发）")
            return BootGuardStatus(present = false)
        }
        val raw = try {
            val (readRc, data) = cam.read(REMOTE_BG_TMP)
            if (readRc != 1L) ByteArray(0) else data
        } finally {
            runCatching { cam.jiritsuDelete(REMOTE_BG_TMP) }
        }
        val bg = parseBootGuardBytes(raw)
        log("看门狗状态 · magicOk=${bg.magicOk} · v${bg.version} · fail=${bg.failCount} · trip=${bg.tripCount}")
        return bg
    }

    private fun hashLine(tok: String, key: String, applet: String, path: String): String =
        "h=\$($applet $path 2>/dev/null); echo $tok/$key=\$?:\"\$h\""

    internal fun parseFields(out: String, tok: String, keys: Set<String>, label: String): Map<String, String> {
        val fields = mutableMapOf<String, String>()
        val prefix = "$tok/"
        for (line in out.lineSequence()) {
            if (line.isBlank()) continue
            if (!line.startsWith(prefix)) {
                val sample = line.trim().take(80)
                throw LinkError("${label}返回了无法核对的额外内容", "异常输出：$sample")
            }
            val rest = line.substring(prefix.length)
            val eq = rest.indexOf('=')
            if (eq < 0) throw LinkError("${label}返回了重复或异常字段")
            val key = rest.substring(0, eq)
            val value = rest.substring(eq + 1)
            if (key in fields || key !in keys) throw LinkError("${label}返回了重复或异常字段")
            fields[key] = value
        }
        if (fields.keys != keys) throw LinkError("${label}缺少本次结果")
        return fields
    }

    private fun parseSha(value: String): String =
        SHA_REGEX.matchEntire(value)?.groupValues?.get(1)?.lowercase(Locale.ROOT) ?: ""

    private fun readFirmware(cam: CamSession, manifest: InstallManifest): String {
        requireMount(cam)
        val (rc, text) = cam.sh("cat /version.txt 2>/dev/null", timeoutMs = 25000L)
        val versions = VERSION_REGEX.findAll(text).map { it.value }.toSet()
        if (rc != 0 || versions.size != 1) throw LinkError("无法确认唯一的相机固件版本")
        val version = versions.single()
        if (version !in manifest.firmwares) {
            val labels = manifest.firmwares.values.distinct().joinToString(" / ")
            throw LinkError("不支持固件 $version", "当前清单仅支持指定的 ZV-E10 $labels 固件。")
        }
        return version
    }

    private fun precheck(cam: CamSession, manifest: InstallManifest): Triple<String, String, String> {
        val version = readFirmware(cam, manifest)
        val (rc, text) = cam.sh("grep '^warm[.]mode=' /setting/kemco.txt 2>/dev/null", timeoutMs = 25000L)
        val values = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val warmVal = values.singleOrNull()?.takeIf { it == "warm.mode=0" || it == "warm.mode=2" }
        if (rc != 0 || warmVal == null) {
            val value = values.firstOrNull()?.take(35) ?: "无法读取"
            throw LinkError("启动设置不符合要求（$value）", "仅支持原厂 warm.mode=0 或 warm.mode=2，未修改相机设置。")
        }
        return Triple(version, manifest.firmwares.getValue(version), warmVal.substring(10))
    }

    private fun probeTools(cam: CamSession, log: (String) -> Unit): List<String> {
        val tok = token()
        val lines = mutableListOf("echo $tok/probe=1")
        val keys = mutableSetOf("probe", "end")
        for ((key, tool) in TOOLS) {
            keys.add(key)
            if (key.endsWith("sha")) {
                lines.add(hashLine(tok, key, tool, "/dev/null"))
            } else {
                keys.add("${key}diff")
                lines.add("$tool /version.txt /version.txt >/dev/null 2>&1; echo $tok/$key=\$?")
                lines.add("$tool /version.txt /dev/null >/dev/null 2>&1; echo $tok/${key}diff=\$?")
            }
        }
        lines.add("echo $tok/end=1")
        val (rc, out) = cam.sh(lines.joinToString("\n"), timeoutMs = 35000L)
        if (rc != 0) throw LinkError("检查相机文件工具失败（状态 $rc）")
        val fields = parseFields(out, tok, keys, "工具检查")
        if (fields["probe"] != "1" || fields["end"] != "1") throw LinkError("工具检查未完整返回")
        val emptySha = sha256Hex(ByteArray(0))
        val passed = mutableListOf<String>()
        for ((key, tool) in TOOLS) {
            val ok = if (key.endsWith("sha")) {
                parseSha(fields.getValue(key)) == emptySha
            } else {
                fields[key] == "0" && fields["${key}diff"] == "1"
            }
            if (ok) passed.add(tool)
        }
        log("相机校验工具通过实测 · " + (passed.joinToString("、").ifEmpty { "无" }))
        return passed
    }

    private fun readState(
        cam: CamSession,
        manifest: InstallManifest,
        version: String,
        method: String?,
        requireWarm: Boolean,
        anchor: Pair<Boolean, String>?,
        bootGuard: BootGuardStatus?,
        log: (String) -> Unit
    ): CameraPluginState {
        val tok = token()
        val lines = mutableListOf("echo $tok/inspect=1")
        lines.addAll(settingsLines(tok))
        lines.addAll(runtimeDiagLines(tok))
        val keys = mutableSetOf("inspect", "mode", "preload", "warm", "ssboot", "cmdline_warm", "target", "temp", "end")
        val sha = method?.takeIf { it == "sha256sum" || it == "busybox sha256sum" }
        val dir = manifest.targetDir
        for ((name, path) in listOf("target" to manifest.targetPath, "temp" to manifest.stagedPath)) {
            lines.add(
                "if [ -f $path ]; then echo $tok/$name=file; " +
                    "elif [ -d $dir ] && [ -r $dir ] && [ -x $dir ] && [ ! -e $path ]; " +
                    "then echo $tok/$name=absent; else echo $tok/$name=unknown; fi"
            )
            if (sha != null) {
                keys.add("${name}sha")
                lines.add(hashLine(tok, "${name}sha", sha, path))
            }
        }
        lines.add("echo $tok/end=1")
        val (rc, out) = cam.sh(lines.joinToString("\n"), timeoutMs = 65000L)
        if (rc != 0) throw LinkError("读取相机安装状态失败（状态 $rc）")
        val data = parseFields(out, tok, keys, "安装状态")
        if (data["inspect"] != "1" || data["end"] != "1") throw LinkError("相机状态未完整返回")
        if (requireWarm && data["warm"] !in setOf("warm.mode=0", "warm.mode=2")) {
            throw LinkError("预检期间启动设置发生变化或无法核实", "未上传插件。")
        }
        val stateLabels = mapOf("file" to "存在", "absent" to "未发现", "unknown" to "无法确认")
        val digests = mutableMapOf<String, String>()
        for ((name, title) in listOf("target" to "目标文件", "temp" to "临时副本")) {
            val st = data[name]
            if (st !in stateLabels) throw LinkError("${title}状态字段无效，请保留日志")
            val digest = parseSha(data["${name}sha"] ?: "")
            if (digest.isNotEmpty() && st != "file") throw LinkError("${title}状态与摘要矛盾，请保留日志")
            digests[name] = digest
            if (digest.isNotEmpty()) log("$title SHA-256 $digest")
            else if (st == "file") log("${title}存在，未取得 SHA-256")
        }
        val mode = data["mode"].takeIf { it == "3p" || it == "3" } ?: "其他或未读到"
        val warm = data["warm"].takeIf { it == "warm.mode=0" || it == "warm.mode=2" }?.substring(10) ?: "其他或未读到"
        val config = data.getValue("preload")
        val expectedPreload = manifest.preloadValue
        val preload = when (config) {
            expectedPreload -> "匹配"
            "UNKNOWN" -> "未读到"
            else -> "不匹配"
        }
        val configured: Boolean? = when {
            mode == "3" || config !in setOf("UNKNOWN", expectedPreload) -> false
            mode == "3p" && config == expectedPreload -> true
            else -> null
        }
        val targetRaw = data.getValue("target")
        val tempRaw = data.getValue("temp")
        val fwLabel = manifest.firmwares.getValue(version)
        val ssboot = data["ssboot"]?.trim()?.takeIf { it.isNotEmpty() && it != "UNKNOWN" }
        val cmdlineWarm = data["cmdline_warm"]?.trim()?.removePrefix("warm.mode=")?.takeIf { it.isNotEmpty() && it != "UNKNOWN" }
        if (ssboot != null || cmdlineWarm != null) {
            log("运行期状态 · ssboot=${ssboot ?: "未知"} · cmdline.warm.mode=${cmdlineWarm ?: "未知"}")
        }
        val summary = buildString {
            append("固件 $fwLabel · 目标文件${stateLabels[targetRaw]} · 临时副本${stateLabels[tempRaw]}\n")
            append("dmode=$mode · warm.mode=$warm · 加载配置$preload")
            if (anchor != null) append("\n基线字节：${if (anchor.first) "校验通过" else "异常（${anchor.second}）"}")
            if (bootGuard?.tripped == true) append("\n⚠️ 看门狗已熔断（trip=${bootGuard.tripCount}，fail=${bootGuard.failCount}）")
            if (ssboot == "snapshot") append("\n⚠️ 当前处于 WBI 暖启动快照中，安装后务必扣电池真冷启动")
            when {
                targetRaw == "absent" && (mode == "3p" || config == expectedPreload) ->
                    append("\n加载设置与目标文件不一致，请勿重复安装")
                targetRaw == "absent" && tempRaw == "file" ->
                    append("\n只发现临时副本，未确认文件替换完成")
                targetRaw == "file" ->
                    append("\n文件存在，无法据此确定插件已运行")
            }
        }
        return CameraPluginState(
            firmware = fwLabel,
            firmwareRaw = version,
            target = targetRaw,
            sha256 = digests.getValue("target"),
            configured = configured,
            dmode = mode,
            warmMode = warm,
            preloadState = preload,
            summary = summary,
            anchorOk = anchor?.first,
            anchorDetail = anchor?.second,
            ssbootState = ssboot,
            cmdlineWarm = cmdlineWarm,
            bootGuard = bootGuard,
            preloadRaw = config.takeIf { it != "UNKNOWN" }
        )
    }

    fun inspectState(
        cam: CamSession,
        check: () -> Unit,
        log: (String) -> Unit,
        manifest: InstallManifest = InstallManifest.DEFAULT
    ): CameraPluginState {
        val version = readFirmware(cam, manifest)
        check()
        val anchor = verifyFirmwareAnchors(cam, manifest, requireMatch = false, log = log)
        check()
        val bg = readBootGuard(cam, manifest, log)
        check()
        val tools = probeTools(cam, log)
        check()
        return readState(cam, manifest, version, tools.firstOrNull(), requireWarm = false, anchor = anchor, bootGuard = bg, log = log)
    }

    fun preflight(
        cam: CamSession,
        check: () -> Unit,
        log: (String) -> Unit,
        manifest: InstallManifest = InstallManifest.DEFAULT
    ): PreflightResult {
        val (version, _, preWarm) = precheck(cam, manifest)
        if (preWarm == "2") {
            log("检测到全新原厂暖启动（warm.mode=2），确认后将先备份并安全切换为冷启动（仅改 1 字节）")
        }
        check()
        val anchor = verifyFirmwareAnchors(cam, manifest, requireMatch = true, log = log)
        check()
        val bg = readBootGuard(cam, manifest, log)
        check()
        val tools = probeTools(cam, log)
        val method = tools.firstOrNull()
            ?: throw LinkError("相机没有通过测试的 SHA-256 或逐字节比对工具", "未上传插件。")
        log("本次文件校验使用 $method")
        check()
        val state = readState(cam, manifest, version, method, requireWarm = true, anchor = anchor, bootGuard = bg, log = log)
        if (state.warmMode != preWarm) {
            throw LinkError("预检期间 warm.mode 状态发生变化（$preWarm → ${state.warmMode}），已停止")
        }
        check()
        return PreflightResult(state, method)
    }

    /**
     * Exact Kotlin port of upstream `_switch_kemco_warm_mode`:
     * pull -> phone backup -> strict 1-byte patch -> upload & readback -> atomic replace + sync
     * -> pull final readback & SHA-256 verify (with automatic rollback on mismatch).
     */
    fun switchWarmMode(
        cam: CamSession,
        targetMode: Char,
        backupDir: java.io.File?,
        check: () -> Unit,
        log: (String) -> Unit
    ) {
        requireMount(cam)
        check()
        val actionLabel = if (targetMode == '0') "冷启动（warm.mode=0）" else "原厂暖启动（warm.mode=2）"
        log("正在读取相机 /setting/kemco.txt 准备切换至 $actionLabel")
        val (cpRc, _) = cam.sh("cp ${KemcoWarmMode.REMOTE_PATH} ${KemcoWarmMode.REMOTE_TMP_ORIG}", timeoutMs = 25000L)
        if (cpRc != 0) throw LinkError("无法读取相机 /setting/kemco.txt（状态 $cpRc）", "未修改任何设置。")
        val origBytes = try {
            val (rRc, data) = cam.read(KemcoWarmMode.REMOTE_TMP_ORIG)
            if (rRc != 1L || data.isEmpty()) throw LinkError("拉取 /setting/kemco.txt 失败（rc=$rRc）")
            data
        } finally {
            runCatching { cam.jiritsuDelete(KemcoWarmMode.REMOTE_TMP_ORIG) }
        }
        check()
        val (curMode, _) = KemcoWarmMode.parse(origBytes)
        val origSha = sha256Hex(origBytes)
        val saved = KemcoWarmMode.savePhoneBackup(backupDir, origBytes)
        log("已备份原厂 kemco.txt（${origBytes.size} 字节 · SHA-256 ${origSha.take(12)}…${if (saved != null) " · 已存入手机备份" else ""}）")
        if (curMode == targetMode) {
            log("相机当前已是 warm.mode=$targetMode，无需修改 kemco.txt")
            return
        }

        val patched = KemcoWarmMode.patch(origBytes, targetMode)
        val expectedSha = sha256Hex(patched)
        check()

        fun atomicWriteKemco(bytes: ByteArray, sha: String) {
            val (wRc, _) = cam.write(KemcoWarmMode.REMOTE_TMP_NEW, bytes)
            if (wRc != 1L) throw LinkError("上传 kemco.txt 暂存文件失败（rc=$wRc）")
            val (rbTmpRc, rbTmp) = cam.read(KemcoWarmMode.REMOTE_TMP_NEW)
            if (rbTmpRc != 1L || sha256Hex(rbTmp) != sha) {
                throw LinkError("kemco.txt 暂存回读 SHA-256 不一致，未替换原文件")
            }
            runSteps(
                cam,
                listOf(
                    Triple("kcopy", "写入 kemco 临时副本", "cp ${KemcoWarmMode.REMOTE_TMP_NEW} ${KemcoWarmMode.REMOTE_STAGED}"),
                    Triple("kchmod", "设置 kemco 权限", "chmod 0644 ${KemcoWarmMode.REMOTE_STAGED}"),
                    Triple("kmv", "替换 /setting/kemco.txt", "mv -f ${KemcoWarmMode.REMOTE_STAGED} ${KemcoWarmMode.REMOTE_PATH}"),
                    Triple("ksync", "同步 kemco.txt", "sync")
                ),
                timeoutMs = 65000L,
                log = log
            )
        }

        try {
            log("正在精确修改 1 字节（warm.mode=$curMode → $targetMode · 新 SHA-256 ${expectedSha.take(12)}…）")
            atomicWriteKemco(patched, expectedSha)
            check()
            val (rbCpRc, _) = cam.sh("cp ${KemcoWarmMode.REMOTE_PATH} ${KemcoWarmMode.REMOTE_TMP_RB}", timeoutMs = 25000L)
            if (rbCpRc != 0) throw LinkError("替换后无法回读 /setting/kemco.txt（状态 $rbCpRc）")
            val readback = try {
                val (rRc, data) = cam.read(KemcoWarmMode.REMOTE_TMP_RB)
                if (rRc != 1L) ByteArray(0) else data
            } finally {
                runCatching { cam.jiritsuDelete(KemcoWarmMode.REMOTE_TMP_RB) }
            }
            val rbSha = sha256Hex(readback)
            val rbMode = runCatching { KemcoWarmMode.parse(readback).first }.getOrNull()
            if (rbSha != expectedSha || rbMode != targetMode) {
                log("⚠️ kemco.txt 回读不一致（期望 ${expectedSha.take(12)}，实得 ${rbSha.take(12)}），正在自动回滚原厂备份…")
                runCatching { atomicWriteKemco(origBytes, origSha) }
                throw LinkError("kemco.txt 回读校验不一致，已尝试自动回滚原厂备份，请保留日志核实")
            }
            log("kemco.txt 已安全切换为 warm.mode=$targetMode 且全文 SHA-256 回读一致")
        } finally {
            runCatching { cam.jiritsuDelete(KemcoWarmMode.REMOTE_TMP_NEW) }
            runCatching { cam.jiritsuDelete(KemcoWarmMode.REMOTE_TMP_RB) }
        }
    }

    fun disablePreload(
        cam: CamSession,
        check: () -> Unit,
        log: (String) -> Unit,
        manifest: InstallManifest = InstallManifest.DEFAULT
    ) {
        requireMount(cam)
        check()
        runSteps(
            cam,
            listOf(
                Triple("mode3", "恢复原厂启动模式（dmode=3）", "change_mode.sh 3"),
                Triple("clear_preload", "清空 preload 注入配置", "echo -n > /setting/mode/preload"),
                Triple("clear_bg", "清理开机看门狗计数", "rm -f ${manifest.bootGuardPath}"),
                Triple("synced", "同步文件系统", "sync")
            ),
            timeoutMs = 65000L,
            log = log
        )
        check()
        val tok = token()
        val lines = mutableListOf("echo $tok/check=1")
        lines.addAll(settingsLines(tok))
        lines.add("echo $tok/end=1")
        val (rc, out) = cam.sh(lines.joinToString("\n"), timeoutMs = 35000L)
        if (rc != 0) throw LinkError("恢复原厂后复核失败（状态 $rc）")
        val fields = parseFields(out, tok, setOf("check", "mode", "preload", "warm", "end"), "原厂恢复复核")
        if (fields["mode"] != "3" || fields["preload"].orEmpty().isNotEmpty()) {
            throw LinkError("原厂恢复复核不匹配（dmode=${fields["mode"]}，preload=${fields["preload"]}）")
        }
        log("原厂恢复复核通过 · dmode=3 · preload 已清空")
    }

    private fun runSteps(
        cam: CamSession,
        steps: List<Triple<String, String, String>>,
        timeoutMs: Long,
        log: (String) -> Unit
    ) {
        val tok = token()
        val cmd = steps.joinToString(" && ") { (key, _, op) -> "$op && echo $tok/$key" }
        val (code, out) = cam.sh(cmd, timeoutMs = timeoutMs)
        val markers = out.lineSequence().filter { it.startsWith("$tok/") }.toList()
        val expected = steps.map { "$tok/${it.first}" }
        if (markers != expected.take(markers.size)) {
            throw LinkError("安装步骤返回了乱序或重复的确认，请保留日志")
        }
        for (i in markers.indices) log("${steps[i].second}完成")
        if (code != 0 || markers != expected) {
            val label = steps.getOrNull(markers.size)?.second ?: "安装步骤返回"
            throw LinkError("${label}未确认（状态 $code），请保留日志核实")
        }
    }

    private fun verifyFile(
        cam: CamSession,
        manifest: InstallManifest,
        method: String,
        path: String,
        expectedSha: String,
        size: Int,
        final: Boolean
    ) {
        if (method !in TOOLS.values || path !in setOf(manifest.stagedPath, manifest.targetPath)) {
            throw LinkError("校验选项无效")
        }
        val tok = token()
        val label = if (final) "最终校验" else "临时副本校验"
        val lines = mutableListOf("echo $tok/verify=1")
        val keys = mutableSetOf("verify", "size", "content", "end")
        if (final) {
            lines.addAll(settingsLines(tok))
            keys.addAll(listOf("mode", "preload", "warm"))
        }
        lines.add("v=\$(wc -c 2>/dev/null < $path || busybox wc -c 2>/dev/null < $path) || v=NA; echo $tok/size=\"\$v\"")
        if (method.endsWith("sha256sum")) {
            lines.add(hashLine(tok, "content", method, path))
        } else {
            lines.add("$method ${manifest.remoteTmpPath} $path >/dev/null 2>&1; echo $tok/content=\$?")
        }
        lines.add("echo $tok/end=1")
        val (code, out) = cam.sh(lines.joinToString("\n"), timeoutMs = 65000L)
        if (code != 0) throw LinkError("${label}未完成（状态 $code）")
        val fields = parseFields(out, tok, keys, label)
        if (fields["verify"] != "1" || fields["end"] != "1") throw LinkError("${label}未完整返回")
        val sizeStr = fields.getValue("size").trim()
        if (sizeStr !in setOf("NA", size.toString())) throw LinkError("${label}未通过，文件长度不符")
        val ok = if (method.endsWith("sha256sum")) {
            parseSha(fields.getValue("content")) == expectedSha
        } else {
            fields["content"] == "0"
        }
        if (!ok) throw LinkError("${label}未通过，$method 未能确认内容一致")
        if (final) {
            val wanted = mapOf("mode" to "3p", "preload" to manifest.preloadValue, "warm" to "warm.mode=0")
            for ((k, v) in wanted) {
                if (fields[k] != v) throw LinkError("最终校验未通过，检查项 $k")
            }
        }
    }

    /**
     * Requests the kernel to drop the stored WBI warm-boot snapshot on the next normal shutdown
     * (`echo 1 > /sys/power/image_drop; sync`). Strictly write-only sysfs request; never touches flash directly.
     */
    fun dropWbiSnapshot(cam: CamSession, check: () -> Unit, log: (String) -> Unit): Boolean {
        requireMount(cam)
        check()
        val tok = token()
        val cmd = "if [ -e /sys/power/image_drop ]; then echo 1 > /sys/power/image_drop && sync && echo $tok/drop=1; else echo $tok/drop=0; fi"
        val (rc, out) = cam.sh(cmd, timeoutMs = 30000L)
        val ok = rc == 0 && "$tok/drop=1" in out
        if (ok) {
            log("已发送 WBI 快照清除请求（/sys/power/image_drop）并同步")
        } else {
            log("提示：机内未确认 /sys/power/image_drop（rc=$rc），请尝试正常关机后拔电池冷启")
        }
        return ok
    }

    fun install(
        cam: CamSession,
        blob: ByteArray,
        expectedSha: String,
        method: String,
        check: () -> Unit,
        onStage: (Phase, String, String) -> Unit,
        log: (String) -> Unit,
        manifest: InstallManifest = InstallManifest.DEFAULT,
        currentWarmMode: String = "0",
        ssbootState: String? = null,
        backupDir: java.io.File? = null
    ) {
        if (blob.isEmpty() || sha256Hex(blob) != expectedSha) {
            throw LinkError("插件内容与本次发布摘要不符")
        }
        ElfAbiVerifier.requireValid(blob)
        if (method !in TOOLS.values) throw LinkError("未选择可用的校验工具")
        requireMount(cam)
        check()
        if (currentWarmMode == "2") {
            onStage(Phase.INST_WRITE, "正在安全切换冷启动（warm.mode=2 → 0）", "先备份原厂 kemco.txt，仅修改 1 字节并回读校验，请勿断电或拔线。")
            switchWarmMode(cam, '0', backupDir, check, log)
        }
        onStage(Phase.INST_UPLOAD, "正在上传插件 · ${String.format(Locale.US, "%,d", blob.size)} 字节", "请勿断电、拔线、操作相机或切换应用。")
        val (resp, _) = cam.write(manifest.remoteTmpPath, blob)
        if (resp != 1L) throw LinkError("上传未确认（resp=$resp）")
        onStage(Phase.INST_READBACK, "正在回读暂存文件，核对 SHA-256", "请保持接线与前台。")
        check()
        val (rc, uploaded) = cam.read(manifest.remoteTmpPath)
        if (rc != 1L || uploaded.isEmpty() || sha256Hex(uploaded) != expectedSha) {
            throw LinkError("暂存文件回读不一致，未替换插件")
        }
        log("上传并回读校验通过 · ${blob.size} 字节")
        check()
        onStage(Phase.INST_WRITE, "准备临时副本，校验通过后才替换插件", "请勿断电、拔线或切换应用。")
        val prepSteps = mutableListOf<Triple<String, String, String>>()
        if (manifest.targetDir != "/log") {
            prepSteps.add(Triple("mkdir", "准备目标目录", "mkdir -p ${manifest.targetDir}"))
        }
        prepSteps.add(Triple("copy", "复制到临时文件", "cp ${manifest.remoteTmpPath} ${manifest.stagedPath}"))
        prepSteps.add(Triple("chmod", "设置临时文件权限", "chmod 0755 ${manifest.stagedPath}"))
        runSteps(cam, prepSteps, timeoutMs = 65000L, log = log)
        check()
        verifyFile(cam, manifest, method, manifest.stagedPath, expectedSha, blob.size, final = false)
        log("临时副本校验通过 · $method")
        check()
        val commitSteps = mutableListOf(
            Triple("moved", "替换目标文件", "mv -f ${manifest.stagedPath} ${manifest.targetPath}")
        )
        manifest.extraSteps.forEachIndexed { idx, step ->
            val opCmd = when (step.op) {
                SafeStepOp.RM_SAFE -> "rm -f ${step.path}"
                SafeStepOp.MKDIR -> "mkdir -p ${step.path}"
                SafeStepOp.CHMOD_0755 -> "chmod 0755 ${step.path}"
            }
            commitSteps.add(Triple("extra$idx", "执行清单步骤（${step.op.wire}）", opCmd))
        }
        commitSteps.add(Triple("synced", "文件同步", "sync"))
        commitSteps.add(Triple("installed", "应用加载配置", "change_mode.sh p ${manifest.preloadValue}"))
        runSteps(cam, commitSteps, timeoutMs = 95000L, log = log)
        log("目标文件与加载配置已写入")
        if (currentWarmMode == "2" || ssbootState == "snapshot") {
            dropWbiSnapshot(cam, check, log)
        }
        check()
        onStage(Phase.INST_VERIFY, "正在最终校验目标文件与启动配置", "请保持接线，即将完成。")
        verifyFile(cam, manifest, method, manifest.targetPath, expectedSha, blob.size, final = true)
        check()
        log("最终校验全部通过")
    }
}
