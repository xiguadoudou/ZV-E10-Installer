package com.zve10.szcheck

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private val palette = lightColorScheme(
    primary = Color(0xFF006B57), onPrimary = Color.White,
    primaryContainer = Color(0xFFD3F1E5), onPrimaryContainer = Color(0xFF005142),
    background = Color(0xFFF5F7F2), surface = Color.White,
    onBackground = Color(0xFF142D29), onSurface = Color(0xFF142D29),
    onSurfaceVariant = Color(0xFF425E56), outlineVariant = Color(0xFFD8E3DD)
)
private val cardShape = RoundedCornerShape(18.dp)
private val Phase.isResult get() = this == Phase.PASSED || this == Phase.STOPPED

@Composable
fun CheckScreen(
    state: CheckUi,
    onSelectMode: (InstallMode) -> Unit,
    onSelectPluginEdition: (PluginEdition) -> Unit = {},
    onImportCustomPlugin: () -> Unit = {},
    onClearCustomPlugin: () -> Unit = {},
    onSelectDownloadMode: (DownloadMode) -> Unit,
    onCustomMirrorChange: (String) -> Unit,
    onRefreshEnv: () -> Unit,
    onOpenShizuku: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onDownloadAppUpdate: () -> Unit = {},
    onCancelAppUpdate: () -> Unit = {},
    onInstallAppUpdate: (String) -> Unit = {},
    onInstall: () -> Unit,
    onInspect: () -> Unit,
    onRollback: () -> Unit,
    onRestoreWarmBoot: () -> Unit = {},
    onDropWbiSnapshot: () -> Unit = {},
    onOpenSdTools: () -> Unit = {},
    onCloseSdTools: () -> Unit = {},
    onOpenSdAssets: () -> Unit = {},
    onCloseSdAssets: () -> Unit = {},
    onPickSdRoot: () -> Unit = {},
    onRefreshSdFlags: () -> Unit = {},
    onRefreshSdAssets: () -> Unit = {},
    onRefreshSdCatalog: () -> Unit = {},
    onInstallOnlineSdPacks: (List<OnlineSdPack>) -> Unit = {},
    onImportLocalLuts: () -> Unit = {},
    onImportLocalPoses: () -> Unit = {},
    onDeleteSdAsset: (SdStoredItem) -> Unit = {},
    onWriteSdOff: () -> Unit = {},
    onWriteSdUninstall: () -> Unit = {},
    onDeleteSdFlags: () -> Unit = {},
    onConfirmInstall: () -> Unit,
    onDeclineInstall: () -> Unit,
    onConfirmManualEject: () -> Unit = {},
    onStop: () -> Unit,
    onHome: () -> Unit,
    onRestoreUsb: () -> Unit,
    onClearPending: () -> Unit,
    onCopy: () -> Unit
) {
    val view = LocalView.current
    val active = state.running || state.committing
    DisposableEffect(view, active) {
        val previous = view.keepScreenOn
        if (active) view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    BackHandler(enabled = active) { if (!state.committing) onStop() }
    BackHandler(enabled = state.phase.isResult) { onHome() }
    BackHandler(enabled = state.phase == Phase.IDLE && state.showSdTools) { onCloseSdTools() }
    BackHandler(enabled = state.phase == Phase.IDLE && state.showSdAssets) { onCloseSdAssets() }

    val scroll = rememberScrollState()
    LaunchedEffect(state.phase, state.showSdTools, state.showSdAssets) { scroll.scrollTo(0) }

    MaterialTheme(colorScheme = palette) {
        Scaffold(
            containerColor = palette.background,
            bottomBar = {
                ActionBar(
                    state = state,
                    onInstall = onInstall,
                    onInspect = onInspect,
                    onOpenSdTools = onOpenSdTools,
                    onCloseSdTools = onCloseSdTools,
                    onOpenSdAssets = onOpenSdAssets,
                    onCloseSdAssets = onCloseSdAssets,
                    onConfirmInstall = onConfirmInstall,
                    onDeclineInstall = onDeclineInstall,
                    onStop = onStop,
                    onHome = onHome,
                    onRestoreUsb = onRestoreUsb
                )
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier.widthIn(max = 580.dp).fillMaxSize().verticalScroll(scroll)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Header(state)
                    if (state.phase == Phase.IDLE && state.showSdAssets) {
                        SdAssetsContent(
                            state = state,
                            onPickSdRoot = onPickSdRoot,
                            onRefreshSdAssets = onRefreshSdAssets,
                            onRefreshSdCatalog = onRefreshSdCatalog,
                            onInstallOnlineSdPacks = onInstallOnlineSdPacks,
                            onImportLocalLuts = onImportLocalLuts,
                            onImportLocalPoses = onImportLocalPoses,
                            onDeleteSdAsset = onDeleteSdAsset,
                            onOpenUrl = onOpenUrl
                        )
                    } else if (state.phase == Phase.IDLE && state.showSdTools) {
                        SdToolsContent(
                            state = state,
                            onPickSdRoot = onPickSdRoot,
                            onRefreshSdFlags = onRefreshSdFlags,
                            onWriteSdOff = onWriteSdOff,
                            onWriteSdUninstall = onWriteSdUninstall,
                            onDeleteSdFlags = onDeleteSdFlags,
                            onRollback = onRollback,
                            onRestoreWarmBoot = onRestoreWarmBoot,
                            onDropWbiSnapshot = onDropWbiSnapshot
                        )
                    } else if (state.phase == Phase.IDLE) {
                        HomeContent(
                            state = state,
                            onSelectMode = onSelectMode,
                            onSelectPluginEdition = onSelectPluginEdition,
                            onImportCustomPlugin = onImportCustomPlugin,
                            onClearCustomPlugin = onClearCustomPlugin,
                            onSelectDownloadMode = onSelectDownloadMode,
                            onCustomMirrorChange = onCustomMirrorChange,
                            onRefreshEnv = onRefreshEnv,
                            onOpenShizuku = onOpenShizuku,
                            onOpenUrl = onOpenUrl,
                            onDownloadAppUpdate = onDownloadAppUpdate,
                            onCancelAppUpdate = onCancelAppUpdate,
                            onInstallAppUpdate = onInstallAppUpdate,
                            onRestoreUsb = onRestoreUsb,
                            onClearPending = onClearPending,
                            onRollback = onRollback
                        )
                    } else {
                        SessionContent(
                            state = state,
                            onOpenShizuku = onOpenShizuku,
                            onOpenReleases = {
                                if (state.appUpdate != null) {
                                    onHome()
                                    onDownloadAppUpdate()
                                } else {
                                    onOpenUrl(PluginCompatibility.RELEASES_PAGE)
                                }
                            },
                            onSwitchModeAndHome = { m ->
                                onSelectMode(m)
                                onHome()
                            },
                            onInspect = {
                                onHome()
                                onInspect()
                            },
                            onRestoreUsb = {
                                onHome()
                                onRestoreUsb()
                            },
                            onDropWbiSnapshot = {
                                onHome()
                                onDropWbiSnapshot()
                            },
                            onConfirmManualEject = onConfirmManualEject
                        )
                    }
                    if (state.logs.isNotEmpty()) {
                        LogPanel(state.logs, state.phase.isResult, onCopy)
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(state: CheckUi) {
    val (badgeText, badgeBg, badgeFg) = when {
        state.running -> when (state.mode) {
            InstallMode.SHIZUKU -> Triple(
                if (state.uid == 0) "Shizuku · Root" else "Shizuku · 免 Root",
                palette.primaryContainer, palette.onPrimaryContainer
            )
            InstallMode.ROOT -> Triple("Root · 1.3.3", Color(0xFFFFE3CC), Color(0xFF692D0D))
            InstallMode.MANUAL -> Triple("免权限 · 手动弹出", Color(0xFFFFE8BB), Color(0xFF613607))
        }
        state.env.cameraPid == SERVICE -> Triple("0336 已直连", palette.primaryContainer, palette.onPrimaryContainer)
        state.env.shizuku.ready -> Triple("Shizuku 已就绪", palette.primaryContainer, palette.onPrimaryContainer)
        else -> Triple("Shizuku ${state.env.shizuku.label}", Color(0xFFE8ECE9), Color(0xFF334B45))
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(
                "ZV-E10 · v${BuildConfig.VERSION_NAME}",
                color = palette.primary, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                fontWeight = FontWeight.Bold, maxLines = 1
            )
            Text(
                when {
                    state.phase == Phase.IDLE && state.showSdAssets -> "滤镜与姿势线稿"
                    state.phase == Phase.IDLE && state.showSdTools -> "关闭 / 卸载插件"
                    state.phase == Phase.IDLE -> "插件安装器"
                    state.rollbackOnly -> "恢复原厂引导"
                    state.restoreWarmBootOnly -> "恢复原厂暖启动"
                    state.dropSnapshotOnly -> "清除 WBI 快照"
                    state.inspectOnly -> "机内插件检查"
                    else -> "插件安装 · ${when (state.mode) {
                        InstallMode.SHIZUKU -> "Shizuku"
                        InstallMode.ROOT -> "Root"
                        InstallMode.MANUAL -> "免权限"
                    }}"
                },
                fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1
            )
            Text(
                "by xiguadoudou",
                color = palette.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1
            )
        }
        Text(
            badgeText, color = badgeFg, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            modifier = Modifier.background(badgeBg, CircleShape).padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun HomeContent(
    state: CheckUi,
    onSelectMode: (InstallMode) -> Unit,
    onSelectPluginEdition: (PluginEdition) -> Unit,
    onImportCustomPlugin: () -> Unit,
    onClearCustomPlugin: () -> Unit,
    onSelectDownloadMode: (DownloadMode) -> Unit,
    onCustomMirrorChange: (String) -> Unit,
    onRefreshEnv: () -> Unit,
    onOpenShizuku: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onDownloadAppUpdate: () -> Unit,
    onCancelAppUpdate: () -> Unit,
    onInstallAppUpdate: (String) -> Unit,
    onRestoreUsb: () -> Unit,
    onClearPending: () -> Unit,
    onRollback: () -> Unit
) {
    val env = state.env
    state.appUpdate?.let { upd ->
        val prog = state.appUpdateProgress
        val bodyText = when (prog.stage) {
            UpdateStage.IDLE -> "支持通过当前镜像源直接在应用内下载、校验 SHA-256 并升级安装。"
            UpdateStage.DOWNLOADING -> prog.message.ifBlank { "正在下载新版安装包…" }
            UpdateStage.READY -> prog.message.ifBlank { "已下载并校验通过，点击下方立即安装。" }
            UpdateStage.FAILED -> prog.message.ifBlank { "下载失败，可切换镜像重试或用浏览器打开。" }
        }
        AlertCard(
            bg = palette.primaryContainer, fg = palette.onPrimaryContainer,
            title = "发现新版安装器 ${upd.tag}（当前 v${BuildConfig.VERSION_NAME}）",
            body = bodyText
        ) {
            if (prog.stage == UpdateStage.DOWNLOADING) {
                if (prog.percent in 0..100) {
                    LinearProgressIndicator(
                        progress = { prog.percent / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (prog.stage) {
                    UpdateStage.IDLE -> {
                        Button(onClick = onDownloadAppUpdate) {
                            Text("应用内更新")
                        }
                        OutlinedButton(onClick = { onOpenUrl(upd.url) }) {
                            Text("浏览器打开")
                        }
                    }
                    UpdateStage.DOWNLOADING -> {
                        OutlinedButton(onClick = onCancelAppUpdate) {
                            Text("取消下载")
                        }
                    }
                    UpdateStage.READY -> {
                        Button(onClick = { prog.apkPath?.let(onInstallAppUpdate) ?: onDownloadAppUpdate() }) {
                            Text("立即安装")
                        }
                        OutlinedButton(onClick = { onOpenUrl(upd.url) }) {
                            Text("浏览器打开")
                        }
                    }
                    UpdateStage.FAILED -> {
                        Button(onClick = onDownloadAppUpdate) {
                            Text("重试下载")
                        }
                        OutlinedButton(onClick = { onOpenUrl(upd.url) }) {
                            Text("浏览器打开")
                        }
                    }
                }
            }
        }
    }
    if (state.restoreNeeded) {
        AlertCard(
            bg = Color(0xFFFFD8D6), fg = Color(0xFF6E1111),
            title = "上次 Root 连接未正常结束",
            body = "手机的 USB 存储忽略规则（usb_storage quirks）可能尚未恢复。请先点击下方按钮恢复设置，再进行新操作。"
        ) {
            Button(onClick = onRestoreUsb, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8C1D18))) {
                Text("核对并恢复手机 USB 设置")
            }
        }
    }
    if (state.pendingReview) {
        AlertCard(
            bg = Color(0xFFFFE8BB), fg = Color(0xFF613607),
            title = "上次安装结果待核实",
            body = "上次确认写入后发生中断。请先点击底部「仅检查相机插件状态（只读）」核对文件与配置；确认无误后再点下方按钮解锁安装。"
        ) {
            OutlinedButton(onClick = onClearPending) {
                Text("我已核实相机状态")
            }
        }
    }
    when (env.cameraPid) {
        SERVICE -> AlertCard(
            bg = palette.primaryContainer, fg = palette.onPrimaryContainer,
            title = "检测到相机已处于 0336 服务模式",
            body = "使用 Shizuku 模式可直接点击底部按钮连接，无需拔线，也不需要弹出存储卡。"
        )
        MSC -> AlertCard(
            bg = Color(0xFFFFE8BB), fg = Color(0xFF613607),
            title = "检测到相机已连接（大容量存储模式）",
            body = "为避免手机先将相机挂载为磁盘，请先在手机通知栏/设置中安全弹出相机存储并拔线，等看到「现在可以连接相机」提示后再接线。"
        )
    }

    // Mode selection header + refresh
    PluginEditionCard(
        selected = state.pluginEdition,
        customPlugin = state.customPlugin,
        customError = state.customPluginError,
        onSelect = onSelectPluginEdition,
        onOpenUpstreamBuilder = { onOpenUrl(CustomPluginStore.UPSTREAM_CUSTOM_BUILD_URL) },
        onImportCustom = onImportCustomPlugin,
        onClearCustom = onClearCustomPlugin
    )

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("选择刷入方式（优先 Shizuku）", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        TextButton(onClick = onRefreshEnv, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
            Text("刷新检测", fontSize = 13.sp)
        }
    }

    // Mode 1: Shizuku (recommended)
    val shizukuSelected = state.mode == InstallMode.SHIZUKU
    ModeCard(
        selected = shizukuSelected,
        title = "方式一：Shizuku 免 Root",
        tag = "推荐 · 已实测",
        statusText = env.shizuku.label,
        statusOk = env.shizuku.ready,
        bullets = listOf(
            "无需 Root，无线调试启动 Shizuku 自动安全弹出 SD 卡",
            "需保留 SD 卡；过程会弹 2 次系统 USB 授权，32/64 位通用"
        ),
        onClick = { onSelectMode(InstallMode.SHIZUKU) },
        extra = if (!env.shizuku.ready && env.cameraPid != SERVICE) {
            {
                OutlinedButton(
                    onClick = onOpenShizuku,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (env.shizuku == ShizukuState.NOT_INSTALLED) "检查 / 安装 Shizuku" else "打开 Shizuku", fontSize = 14.sp)
                }
            }
        } else null
    )

    // Mode 2: Root (1.3.3 OTG)
    val rootSelected = state.mode == InstallMode.ROOT
    val rootStatus = when {
        !env.isArm64 -> "非 arm64 不可用"
        env.suFound -> "检测到 su · 需授权"
        else -> "未检测到 su"
    }
    ModeCard(
        selected = rootSelected,
        title = "方式二：Root 模式（1.3.3 OTG）",
        tag = "免 Shizuku",
        statusText = rootStatus,
        statusOk = env.suFound && env.isArm64,
        bullets = listOf(
            "需已 Root 且为 arm64 手机，无需 Shizuku，不弹 USB 授权",
            "临时屏蔽系统挂载磁盘，结束后自动恢复原设置"
        ),
        onClick = { onSelectMode(InstallMode.ROOT) }
    )

    // Mode 3: No-permission manual eject (not recommended; emergency fallback)
    val manualSelected = state.mode == InstallMode.MANUAL
    ModeCard(
        selected = manualSelected,
        title = "方式三：免权限模式（手动弹出）",
        tag = "不推荐 · 仅应急",
        statusText = "无需 Shizuku / Root",
        statusOk = false,
        bullets = listOf(
            "完全不需要 Shizuku 或 Root，任何支持 OTG 的安卓机均可尝试（32/64 位通用）",
            "⚠️ 为什么不推荐：无法自动弹出 SD 卡，中途必须由你手动去通知栏/设置点击「弹出」；若误拔线或未弹出强行继续有损卡风险，请优先使用方式一"
        ),
        onClick = { onSelectMode(InstallMode.MANUAL) }
    )

    // Mode-specific prep guide
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                when (state.mode) {
                    InstallMode.SHIZUKU -> "方式一（Shizuku）· 快速步骤"
                    InstallMode.ROOT -> "方式二（Root）· 快速步骤"
                    InstallMode.MANUAL -> "方式三（免权限手动弹出）· 完整分步流程"
                },
                fontSize = 15.sp, fontWeight = FontWeight.Bold
            )
            val steps = when (state.mode) {
                InstallMode.SHIZUKU -> listOf(
                    "无线调试启动 Shizuku；相机插卡开机、USB 选「大容量存储」且「USB LUN」设「单」，暂不插线。",
                    "点下方开始，先检权限并核对最新插件，看到提示再插 OTG 线。",
                    "依次允许 0d95 与 0336 两次 USB 授权，核对版本后确认写入。",
                    "完成后安全弹出存储，正常关机并取电池 ≥ 10 秒冷启动，插卡开机按 C1。"
                )
                InstallMode.ROOT -> listOf(
                    "开启 OTG、关闭相册/文件管理器；相机开机设为「大容量存储」，暂不插线。",
                    "点下方开始并允许 Root，看到提示再插 OTG 线（不挂载磁盘）。",
                    "核对固件与版本后确认写入，等待最终校验并恢复手机设置。",
                    "完成后安全断线，正常关机并取电池 ≥ 10 秒冷启动，插卡开机按 C1。"
                )
                InstallMode.MANUAL -> listOf(
                    "【接线前准备】相机插好 SD 卡并开机，进入菜单把「USB 连接」设为「大容量存储」，暂时不要插 OTG 线。",
                    "【检查并接线】点击底部「安装 / 升级插件」，等待 App 校验/下载完插件并出现「现在可以连接相机」提示后，再插上 OTG 数据线。",
                    "【第 1 次 USB 授权】手机弹出 054c:0d95 的 USB 访问权限弹窗时点「允许」。",
                    "【手动安全弹出（最关键，切勿拔线！）】看到「请手动安全弹出相机存储」提示后，保持数据线不断开，下拉手机通知栏（或进入「设置 → 存储」）点击相机 U 盘的「弹出 / 卸载」，然后切回本应用（检测到卸载会自动进入下一步）。",
                    "【第 2 次 USB 授权与写入】相机自动切为 0336 服务模式并弹出第 2 次 USB 授权弹窗，点「允许」→ 核对机身固件与版本，勾选风险提示后点确认开始写入（期间切勿切后台、锁屏或拔线）。",
                    "【冷启动生效】看到「安装校验通过」后，若手机重新挂载了存储请先安全弹出；先拨相机电源开关正常关机（等红灯灭后再等 15 秒），拔线取出电池 ≥ 10 秒，装回电池并插好 SD 卡开机，拍摄界面按 C1 呼出菜单。"
                )
            }
            steps.forEachIndexed { idx, s ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${idx + 1}.", color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(s, color = palette.onSurfaceVariant, fontSize = 13.sp, lineHeight = 19.sp)
                }
            }
            HorizontalDivider(Modifier.padding(top = 4.dp))
            Text(
                "仅支持初代 Sony ZV-E10（固件 2.02 / 2.03），当前安装器已核对兼容插件 ${PluginCompatibility.SUPPORTED_RANGE_LABEL}。",
                fontSize = 12.sp, lineHeight = 17.sp, color = palette.onSurfaceVariant
            )
        }
    }

    DownloadSourceCard(
        mode = state.downloadMode,
        customMirror = state.customMirror,
        onSelect = onSelectDownloadMode,
        onCustomChange = onCustomMirrorChange
    )

    SafetyAndRecoveryCard(
        enabled = !state.restoreNeeded,
        onRollback = onRollback
    )

    ModeComparisonCard()

    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.Center
    ) {
        TextButton(onClick = { onOpenUrl("https://github.com/xiguadoudou/ZV-E10-Installer") }) {
            Text(
                "Made by xiguadoudou · GitHub 开源仓库",
                fontSize = 12.sp,
                color = palette.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SafetyAndRecoveryCard(enabled: Boolean, onRollback: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("安全兜底与原厂恢复", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("ZVE10-Plugin 红线护栏 · 零电脑卸载 · 一键停用引导", fontSize = 12.sp, color = palette.onSurfaceVariant)
                }
                Text(if (expanded) "收起" else "展开", color = palette.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            if (expanded) {
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                val items = listOf(
                    "SD 卡彻底卸载" to "根目录建空文件 ZVP_UNINSTALL 插卡开机一次，自动清理配置、.so 并恢复原厂。",
                    "SD 卡临时禁用" to "根目录建空文件 ZVP_OFF 即可跳过插件启动，删掉即恢复。",
                    "机内安全复位" to "相机菜单「系统 → 安全复位」连点两次可重置运行开关与 NVRAM。",
                    "自动防变砖保护" to "连续 2 次异常自动熔断恢复 mode 3；本软件绝不写 /etc/ld.so.preload 或盲改 kemco.txt。"
                )
                items.forEach { (k, v) ->
                    Column(Modifier.padding(vertical = 3.dp)) {
                        Text("• $k", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text(v, fontSize = 12.sp, lineHeight = 17.sp, color = palette.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp))
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = onRollback,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("安全停用插件（恢复原厂 dmode=3）", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    "免费开源项目（GPL-3.0），基于 nolan2628/ZVE10-Plugin，严禁任何形式的商业打包与收费倒卖。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = palette.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp, bottom = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun DownloadSourceCard(
    mode: DownloadMode,
    customMirror: String,
    onSelect: (DownloadMode) -> Unit,
    onCustomChange: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var draft by remember(customMirror) { mutableStateOf(customMirror) }
    val valid = draft.isBlank() || MirrorPolicy.normalize(draft) != null
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("插件下载源", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        mode.label + if (customMirror.isNotBlank() && mode != DownloadMode.DIRECT_ONLY) " · 已设自定义镜像" else "",
                        fontSize = 12.sp, color = palette.onSurfaceVariant
                    )
                }
                Text(if (expanded) "收起" else "设置", color = palette.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            if (expanded) {
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                DownloadMode.entries.forEach { item ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onSelect(item) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RadioButton(selected = mode == item, onClick = null)
                        Column(Modifier.weight(1f)) {
                            Text(item.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(item.desc, fontSize = 12.sp, color = palette.onSurfaceVariant)
                        }
                    }
                }
                if (mode != DownloadMode.DIRECT_ONLY) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = draft,
                        onValueChange = {
                            draft = it
                            if (it.isBlank() || MirrorPolicy.normalize(it) != null) {
                                onCustomChange(MirrorPolicy.normalize(it) ?: "")
                            }
                        },
                        label = { Text("自定义镜像前缀（可选）", fontSize = 13.sp) },
                        placeholder = { Text("例如 https://ghfast.top/", fontSize = 13.sp) },
                        isError = !valid,
                        supportingText = {
                            Text(
                                if (valid) "内置镜像：ghfast.top / gh-proxy.com / ghproxy.net / hk.gh-proxy.com（留空即用内置）"
                                else "请输入有效的 https:// 地址（不含查询参数或端口）",
                                fontSize = 11.sp
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text(
                    "安全说明：版本号与 SHA-256 始终从 GitHub 官方 API 获取；镜像仅用于加速下载文件本体，下载后必须通过完整 SHA-256 与 ARM ELF 校验才可使用。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = palette.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun ModeCard(
    selected: Boolean,
    title: String,
    tag: String,
    statusText: String,
    statusOk: Boolean,
    bullets: List<String>,
    onClick: () -> Unit,
    extra: (@Composable () -> Unit)? = null
) {
    Surface(
        shape = cardShape,
        color = if (selected) palette.primaryContainer.copy(alpha = 0.55f) else Color.White,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) palette.primary else palette.outlineVariant),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RadioButton(selected = selected, onClick = null)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 2.dp)) {
                        Text(
                            tag, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                            color = palette.onPrimaryContainer,
                            modifier = Modifier.background(palette.primaryContainer, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                        Text(
                            statusText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                            color = if (statusOk) Color(0xFF0B5D3B) else Color(0xFF7A3E00),
                            modifier = Modifier.background(if (statusOk) Color(0xFFD6F5E3) else Color(0xFFFFE8BB), CircleShape)
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            bullets.forEach { b ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 6.dp)) {
                    Box(Modifier.padding(top = 7.dp).size(5.dp).background(palette.primary, CircleShape))
                    Text(b, fontSize = 13.sp, lineHeight = 19.sp, color = palette.onSurfaceVariant)
                }
            }
            extra?.invoke()
        }
    }
}

@Composable
private fun ModeComparisonCard() {
    var expanded by remember { mutableStateOf(false) }
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("三种刷入方式有什么区别？", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(if (expanded) "收起" else "展开", color = palette.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            if (expanded) {
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                val rows = listOf(
                    "推荐程度" to "方式一（推荐） > 方式二（有 Root 可用） > 方式三（不推荐，仅应急）",
                    "权限要求" to "方式一：Shizuku 无线调试｜方式二：Root｜方式三：无需任何权限",
                    "SD 卡处理" to "方式一：自动安全弹出｜方式二：屏蔽挂载｜方式三：需你手动去通知栏/设置点弹出",
                    "USB 授权弹窗" to "方式一/三：2 次系统弹窗（0d95 / 0336）｜方式二：无需弹窗",
                    "安全护栏" to "三者进入 0336 后使用同一套校验逻辑（基线字节 / ELF ABI / 1 字节冷启 / 回读校验）",
                    "架构支持" to "方式一/三：32/64 位通用｜方式二：仅 arm64-v8a"
                )
                rows.forEach { (k, v) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(k, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(82.dp))
                        Text(v, fontSize = 12.sp, lineHeight = 17.sp, color = palette.onSurfaceVariant, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun AlertCard(
    bg: Color, fg: Color, title: String, body: String,
    action: (@Composable () -> Unit)? = null
) {
    Surface(shape = cardShape, color = bg, contentColor = fg) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(body, fontSize = 13.sp, lineHeight = 19.sp)
            action?.invoke()
        }
    }
}

@Composable
private fun SessionContent(
    state: CheckUi,
    onOpenShizuku: () -> Unit,
    onOpenReleases: () -> Unit,
    onSwitchModeAndHome: (InstallMode) -> Unit,
    onInspect: () -> Unit,
    onRestoreUsb: () -> Unit,
    onDropWbiSnapshot: () -> Unit = {},
    onConfirmManualEject: () -> Unit = {}
) {
    StatusBanner(state)

    when {
        state.phase == Phase.MANUAL_EJECT -> ManualEjectCard(state, onConfirmManualEject)
        state.phase == Phase.INST_READY -> ConfirmCard(state)
        state.phase == Phase.PASSED -> {
            SuccessCard(state)
            if (state.inspectOnly && state.pluginState?.ssbootState == "snapshot") {
                AlertCard(
                    bg = Color(0xFFFFF3DC), fg = Color(0xFF613607),
                    title = "相机仍停留在旧 WBI 暖启动快照中（插件未加载）",
                    body = "仅拔电池无法清掉闪存里的旧快照。请点下方按钮发送 image_drop 清除快照，然后严格按顺序：先拨电源开关「正常关机」等灯灭后再多等 15 秒 → 拔线取出电池 ≥ 10 秒 → 装回电池并插回 SD 卡开机。"
                ) {
                    Button(onClick = onDropWbiSnapshot, modifier = Modifier.fillMaxWidth()) {
                        Text("一键清除 WBI 暖启动快照（退出 snapshot）")
                    }
                }
            }
        }
        state.phase == Phase.STOPPED && state.advice != null -> FailureAdviceCard(
            advice = state.advice,
            onOpenShizuku = onOpenShizuku,
            onOpenReleases = onOpenReleases,
            onSwitchToRoot = { onSwitchModeAndHome(InstallMode.ROOT) },
            onSwitchToShizuku = { onSwitchModeAndHome(InstallMode.SHIZUKU) },
            onInspect = onInspect,
            onRestoreUsb = onRestoreUsb
        )
        state.running -> LiveGuidance(state.phase, state.inspectOnly, state.mode)
    }

    if (state.phase.isResult && !state.storageLine.isNullOrBlank()) {
        Text(
            state.storageLine,
            color = Color(0xFF613607), fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth().background(Color(0xFFFFE8BB), RoundedCornerShape(12.dp)).padding(12.dp)
        )
    }
}

@Composable
private fun StatusBanner(state: CheckUi) {
    val stopped = state.phase == Phase.STOPPED
    val accent = if (stopped) Color(0xFFFFCCAE) else Color(0xFF99F0CE)
    val steps = if (state.inspectOnly) 8 else 10
    val (idx, label) = when (state.phase) {
        Phase.SHIZUKU -> 1 to "检查 Shizuku 权限"
        Phase.ROOT_AUTH -> 1 to "检测 Root 权限"
        Phase.INST_PLUGIN -> 2 to "检查最新插件"
        Phase.ROOT_PREPARE -> 2 to "准备 Root 工具"
        Phase.CONNECT -> 3 to "等待接线"
        Phase.USB, Phase.VOLUME, Phase.MANUAL_EJECT, Phase.EJECT, Phase.VERIFY, Phase.QUERY -> 4 to "安全弹出存储"
        Phase.INST_SWITCH -> 5 to "切换服务模式（0336）"
        Phase.INST_SVC_WAIT, Phase.INST_SVC_AUTH -> 6 to "等待 0336 与授权"
        Phase.INST_SENSER_AUTH -> 7 to "0336 服务认证"
        Phase.INST_PRECHECK -> 8 to if (state.inspectOnly) "读取机内状态" else "预检固件与插件"
        Phase.INST_READY -> 9 to "等待用户确认"
        Phase.INST_UPLOAD, Phase.INST_READBACK, Phase.INST_WRITE, Phase.INST_VERIFY -> 10 to "写入与校验"
        Phase.PASSED -> 0 to if (state.inspectOnly) "检查完成" else "完成"
        Phase.STOPPED -> 0 to if (state.uncertain) "写入中断 · 待核实" else "已停止"
        else -> 0 to "处理中"
    }
    Surface(
        shape = cardShape,
        color = if (stopped) Color(0xFF572D28) else Color(0xFF103E38),
        contentColor = Color.White
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(accent, CircleShape))
                Text(if (idx == 0) label else "$idx / $steps  ·  $label", color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(state.title, fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold)
            if (state.detail.isNotBlank()) {
                Text(state.detail, fontSize = 14.sp, lineHeight = 21.sp)
            }
            if (idx > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
                    repeat(steps) { i ->
                        Box(Modifier.weight(1f).height(4.dp).background(if (i < idx) accent else Color.White.copy(alpha = .22f), CircleShape))
                    }
                }
            }
            if (state.running && !state.phonePlugin.isNullOrBlank()) {
                HorizontalDivider(color = Color.White.copy(alpha = .2f))
                Text(state.phonePlugin, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ManualEjectCard(state: CheckUi, onConfirmManualEject: () -> Unit) {
    Surface(shape = cardShape, color = Color.White, border = BorderStroke(1.5.dp, Color(0xFFE0B46A))) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("手动弹出操作指引（切勿拔线！）", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color(0xFF613607))
            HorizontalDivider()
            val guideSteps = listOf(
                "保持 OTG 数据线插着不要拔，相机保持开机。",
                "下拉手机通知栏，找到「USB 存储设备 / 相机 SD 卡」通知，点击「弹出 / 卸载」（若通知栏没有，请进入手机「设置 → 存储」点弹出；这一步允许切去系统设置，App 不会中断）。",
                "弹出完成后返回本应用：一旦检测到相机外接存储已卸载，App 会自动进入下一步并切换至 0336 服务模式。"
            )
            guideSteps.forEachIndexed { i, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${i + 1}.", fontWeight = FontWeight.Bold, color = Color(0xFF613607), fontSize = 13.sp)
                    Text(step, fontSize = 13.sp, lineHeight = 19.sp, color = palette.onSurfaceVariant)
                }
            }
            if (state.manualEjectStatus.isNotBlank()) {
                Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFFFFF3DC)) {
                    Text(
                        "当前检测状态：${state.manualEjectStatus}",
                        fontSize = 12.sp, lineHeight = 18.sp, color = Color(0xFF613607), fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.fillMaxWidth().padding(10.dp)
                    )
                }
            }
            if (state.manualEjectCanProceed) {
                Button(
                    onClick = onConfirmManualEject,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8C5311))
                ) {
                    Text("我已在系统安全弹出存储，继续切换 0336", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ConfirmCard(state: CheckUi) {
    val ps = state.pluginState ?: return
    val rel = state.targetRelease
    val min = state.confirmSeconds / 60
    val sec = state.confirmSeconds % 60
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        state.rollbackOnly -> "恢复原厂引导前核对"
                        state.restoreWarmBootOnly -> "恢复原厂暖启动前核对"
                        else -> "安装前核对"
                    },
                    fontSize = 17.sp, fontWeight = FontWeight.Bold
                )
                Text(String.format(Locale.US, "剩余 %02d:%02d", min, sec), fontFamily = FontFamily.Monospace, color = palette.primary, fontWeight = FontWeight.Bold)
            }
            HorizontalDivider()
            if (state.needsColdBootSwitch) {
                Surface(shape = RoundedCornerShape(12.dp), color = Color(0xFFFFF3DC), border = BorderStroke(1.dp, Color(0xFFE0B46A))) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("检测到全新原厂暖启动（warm.mode=2）", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color(0xFF613607))
                        Text(
                            "确认后将按上游 --enable-coldboot 标准安全切换：先在手机备份原厂 /setting/kemco.txt，严格仅改 1 字节（warm.mode=2 → 0）并全文回读 SHA-256 校验（异常自动回滚），随后写入插件。完成后务必拔电池 ≥ 5 秒冷启动生效。",
                            fontSize = 12.sp, lineHeight = 18.sp, color = Color(0xFF613607)
                        )
                    }
                }
            }
            Text("机身固件：${ps.firmware}${if (ps.firmwareRaw.isNotBlank()) "（${ps.firmwareRaw}）" else ""}", fontSize = 14.sp)
            Text("启动设置：dmode=${ps.dmode} · warm.mode=${ps.warmMode} · 加载配置${ps.preloadState}", fontSize = 13.sp, color = palette.onSurfaceVariant)
            ps.anchorOk?.let { ok ->
                Text(
                    "原厂固件基线：${if (ok) "校验通过" else "异常（${ps.anchorDetail.orEmpty()}）"}",
                    fontSize = 12.sp,
                    color = if (ok) Color(0xFF0B5D3B) else Color(0xFF8C1D18),
                    fontWeight = FontWeight.SemiBold
                )
            }
            ps.bootGuard?.let { bg ->
                val bgText = when {
                    !bg.present -> "看门狗状态：正常"
                    bg.tripped -> "⚠️ 看门狗曾熔断（trip=${bg.tripCount}，本次将自动清零）"
                    else -> "看门狗状态：正常（fail=${bg.failCount}）"
                }
                Text(bgText, fontSize = 12.sp, color = if (bg.tripped) Color(0xFF8C1D18) else palette.onSurfaceVariant, fontWeight = if (bg.tripped) FontWeight.Bold else FontWeight.Normal)
            }
            Text("当前插件：${state.preInstallLabel ?: state.pluginLabel ?: "未知"}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            if (ps.preloadRaw != null && ps.preloadRaw.isNotBlank() && ps.preloadRaw != PluginInstaller.PRELOAD_VALUE) {
                Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFFFFD8D6), contentColor = Color(0xFF6E1111)) {
                    Text(
                        "⚠️ 检测到非标准 preload 配置：${ps.preloadRaw}（可能存在其他共存 Mod，覆盖前请确认）。",
                        fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.fillMaxWidth().padding(10.dp)
                    )
                }
            }
            if (ps.ssbootState == "snapshot" || ps.cmdlineWarm == "2") {
                Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFFFFE8BB), contentColor = Color(0xFF613607)) {
                    Text(
                        "提示：机身当前处于 WBI 暖启动快照状态，完成后务必关机并拔电池 ≥ 10 秒完成真冷启动。",
                        fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.fillMaxWidth().padding(10.dp)
                    )
                }
            }
            if (!state.rollbackOnly && rel != null) {
                HorizontalDivider()
                Text("本次目标：${rel.label}", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = palette.primary)
                Text("文件大小：${String.format(Locale.US, "%,d", rel.size)} 字节 · ARMv7 软浮点 / GLIBC ABI 校验通过", fontSize = 12.sp, color = palette.onSurfaceVariant)
                Text("SHA-256：${rel.sha256.take(16)}…${rel.sha256.takeLast(12)}", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = palette.onSurfaceVariant)
                Surface(shape = RoundedCornerShape(12.dp), color = Color(0xFFFFE8BB), contentColor = Color(0xFF613607)) {
                    Text(
                        if (state.sameInstalled) "相机已安装相同版本且配置匹配。通常点下方「结束连接，不安装」即可；确需重装请勾选下方风险确认。"
                        else "写入会修改相机 /log/libzve10plugin.so 与启动加载配置（绝不触碰 /etc/ld.so.preload 或 kemco.txt）。请确认电量充足、已备份设置；开始后切勿拔线、断电、操作相机或切后台。",
                        fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.fillMaxWidth().padding(12.dp)
                    )
                }
            } else if (state.rollbackOnly) {
                Surface(shape = RoundedCornerShape(12.dp), color = Color(0xFFFFE8BB), contentColor = Color(0xFF613607)) {
                    Text(
                        "此操作将执行 change_mode.sh 3、清空 /setting/mode/preload 并清理 /tmp/zvp_boot_guard。若曾开启 5GHz Wi-Fi / 拨杆重映射 / 4.9K 超采，建议先在机内点「安全复位」或用 SD 卡 ZVP_UNINSTALL 彻底回滚。",
                        fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.fillMaxWidth().padding(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SuccessCard(state: CheckUi) {
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val ps = state.pluginState
            if (state.inspectOnly && ps != null) {
                Text("机内状态详情", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                HorizontalDivider()
                Text("固件版本：${ps.firmware}", fontSize = 14.sp)
                Text("插件识别：${state.pluginLabel ?: "未知"}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text("dmode=${ps.dmode} · warm.mode=${ps.warmMode} · 加载配置${ps.preloadState}", fontSize = 13.sp, color = palette.onSurfaceVariant)
                ps.anchorOk?.let { ok ->
                    Text(
                        "原厂固件基线：${if (ok) "校验通过" else "异常（${ps.anchorDetail.orEmpty()}）"}",
                        fontSize = 12.sp, color = if (ok) Color(0xFF0B5D3B) else Color(0xFF8C1D18), fontWeight = FontWeight.SemiBold
                    )
                }
                ps.bootGuard?.let { bg ->
                    val txt = if (!bg.present) "看门狗状态：正常" else if (bg.tripped) "⚠️ 看门狗曾熔断（trip=${bg.tripCount}）" else "看门狗状态：正常（fail=${bg.failCount}）"
                    Text(txt, fontSize = 12.sp, color = if (bg.tripped) Color(0xFF8C1D18) else palette.onSurfaceVariant)
                }
                if (ps.sha256.isNotBlank()) {
                    Text("SHA-256：${ps.sha256}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = palette.onSurfaceVariant)
                }
            } else if (state.rollbackOnly) {
                Text("已恢复原厂引导", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = palette.primary)
                HorizontalDivider()
                Text("dmode=3 · preload 已清空 · 看门狗计数已清理。", fontSize = 14.sp)
                Text("请安全弹出存储后关机并取出电池至少 5 秒完成冷启动；开机后即恢复纯原厂行为。", fontSize = 13.sp, color = palette.onSurfaceVariant)
            } else if (!state.inspectOnly && state.targetRelease != null) {
                Text("升级摘要", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                HorizontalDivider()
                state.preInstallLabel?.let { Text("升级前：$it", fontSize = 13.sp, color = palette.onSurfaceVariant) }
                Text("当前版本：${state.pluginLabel ?: "已安装 · ${state.targetRelease.label}"}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = palette.primary)
                HorizontalDivider(Modifier.padding(vertical = 2.dp))
                Text("请按以下 3 步完成冷启动", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                listOf(
                    "若手机重新挂载了相机 SD 卡，先在手机系统「安全弹出」，等相机存取灯熄灭后拔线。",
                    "将相机关机，取出电池至少 5 秒。",
                    "插好 SD 卡并装回电池开机，在拍摄界面按 C1 查看插件菜单。"
                ).forEachIndexed { i, s ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${i + 1}.", color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text(s, fontSize = 14.sp, lineHeight = 20.sp, color = palette.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun FailureAdviceCard(
    advice: FailureAdvice,
    onOpenShizuku: () -> Unit,
    onOpenReleases: () -> Unit,
    onSwitchToRoot: () -> Unit,
    onSwitchToShizuku: () -> Unit,
    onInspect: () -> Unit,
    onRestoreUsb: () -> Unit
) {
    Surface(shape = cardShape, color = Color.White, border = BorderStroke(1.dp, Color(0xFFE6C2B5))) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("排查与处理建议 · ${advice.headline}", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF7A271A))
            HorizontalDivider()
            advice.steps.forEachIndexed { i, s ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${i + 1}.", fontWeight = FontWeight.Bold, color = Color(0xFF7A271A), fontSize = 14.sp)
                    Text(s, fontSize = 14.sp, lineHeight = 20.sp, color = palette.onSurfaceVariant)
                }
            }
            if (advice.showOpenReleases) {
                Button(onClick = onOpenReleases, modifier = Modifier.fillMaxWidth()) {
                    Text("前往 GitHub 下载新版安装器")
                }
            }
            if (advice.showRestoreUsb) {
                Button(onClick = onRestoreUsb, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8C1D18))) {
                    Text("核对并恢复手机 USB 设置")
                }
            }
            if (advice.showInspect) {
                Button(onClick = onInspect, modifier = Modifier.fillMaxWidth()) {
                    Text("仅检查相机插件状态（只读）")
                }
            }
            if (advice.showOpenShizuku) {
                OutlinedButton(onClick = onOpenShizuku, modifier = Modifier.fillMaxWidth()) {
                    Text("打开 Shizuku")
                }
            }
            if (advice.showSwitchToRoot) {
                OutlinedButton(onClick = onSwitchToRoot, modifier = Modifier.fillMaxWidth()) {
                    Text("切换为 Root 模式（1.3.3 OTG）")
                }
            }
            if (advice.showSwitchToShizuku) {
                OutlinedButton(onClick = onSwitchToShizuku, modifier = Modifier.fillMaxWidth()) {
                    Text("切换为 Shizuku 免 Root 模式")
                }
            }
        }
    }
}

@Composable
private fun LiveGuidance(phase: Phase, inspectOnly: Boolean, mode: InstallMode) {
    val msg = when (phase) {
        Phase.SHIZUKU -> "核对 Shizuku 授权弹窗中的应用名称并允许。暂时不要接线。"
        Phase.ROOT_AUTH -> "在 Root 管理器（Magisk/KSU/APatch）弹窗中允许本应用。暂时不要接线。"
        Phase.INST_PLUGIN -> "正在核对 GitHub 最新正式版，仅首次、更新或缓存损坏时下载。"
        Phase.ROOT_PREPARE -> "正在校验内置 Python/libusb 工具包（首次解压可能需要几秒）。暂时不要接线。"
        Phase.CONNECT -> when (mode) {
            InstallMode.SHIZUKU -> "保持插卡、相机设为「大容量存储」且「USB LUN」设「单」并开机，连接 OTG 线。不要打开卡内文件。"
            InstallMode.MANUAL -> "相机插卡设为「大容量存储」并开机，连接 OTG 线。稍后允许第 1 次 USB 授权并按提示手动弹出存储。"
            InstallMode.ROOT -> "相机设为「大容量存储」并开机，连接 OTG 线。Root 模式会自动屏蔽系统挂载磁盘。"
        }
        Phase.USB, Phase.INST_SVC_AUTH -> "核对 Android 系统 USB 弹窗中的设备与应用，点「允许」并保持前台，无需拔线。"
        Phase.VOLUME, Phase.EJECT, Phase.VERIFY -> "保持前台与接线，等待存储空闲并完成安全弹出。"
        Phase.MANUAL_EJECT -> "切勿拔线！请下拉通知栏或进「设置 → 存储」点击相机 U 盘的「弹出 / 卸载」，完成后返回本应用。"
        Phase.INST_SWITCH -> "正在切换相机至 0336 服务模式，设备短暂消失属正常现象，请勿拔线。"
        Phase.INST_SVC_WAIT -> "等待相机以 0336 重新枚举，保持原线不动。"
        Phase.INST_SENSER_AUTH -> "正在完成 0336 服务模式三轮认证与健康检查，请保持接线。"
        Phase.INST_PRECHECK -> if (inspectOnly) "正在只读核对固件与插件状态，不会改动相机。" else "正在预检固件、warm.mode 与现有插件。"
        Phase.INST_UPLOAD, Phase.INST_READBACK, Phase.INST_WRITE, Phase.INST_VERIFY ->
            "⚠️ 正在写入与校验，请勿断电、拔线、操作相机或切换应用！等待「安装校验通过」。"
        else -> return
    }
    Surface(shape = cardShape, color = Color.White) {
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.padding(top = 7.dp).size(7.dp).background(palette.primary, CircleShape))
            Text(msg, fontSize = 14.sp, lineHeight = 21.sp, color = palette.onSurfaceVariant)
        }
    }
}

@Composable
private fun PluginEditionCard(
    selected: PluginEdition,
    customPlugin: CustomPluginMeta?,
    customError: String?,
    onSelect: (PluginEdition) -> Unit,
    onOpenUpstreamBuilder: () -> Unit,
    onImportCustom: () -> Unit,
    onClearCustom: () -> Unit
) {
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("选择插件版本", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(
                    selected.badge,
                    color = palette.onPrimaryContainer,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(palette.primaryContainer, CircleShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    PluginEdition.FULL to "完整版",
                    PluginEdition.LITE to "精简版",
                    PluginEdition.CUSTOM to "自选功能"
                ).forEach { (ed, shortTitle) ->
                    val active = ed == selected
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (active) palette.primaryContainer else palette.background,
                        border = BorderStroke(
                            if (active) 1.5.dp else 1.dp,
                            if (active) palette.primary else palette.outlineVariant
                        ),
                        modifier = Modifier.weight(1f).clickable { onSelect(ed) }
                    ) {
                        Column(
                            Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                shortTitle,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (active) palette.onPrimaryContainer else palette.onSurface
                            )
                            Text(
                                when (ed) {
                                    PluginEdition.FULL -> "全 18 项功能"
                                    PluginEdition.LITE -> "LUT · Fn 原厂"
                                    PluginEdition.CUSTOM -> "导入 .so/.zip"
                                },
                                fontSize = 11.sp,
                                color = if (active) palette.onPrimaryContainer else palette.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
            Text(
                selected.desc,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = palette.onSurfaceVariant
            )
            if (selected == PluginEdition.CUSTOM) {
                Surface(shape = RoundedCornerShape(12.dp), color = palette.background) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (customPlugin != null) {
                            Text(
                                "已通过 ABI 校验 · ${customPlugin.fileName}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = palette.primary
                            )
                            Text(
                                "大小 ${customPlugin.sizeMb} · SHA-256 ${customPlugin.shortHash}…",
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = palette.onSurfaceVariant
                            )
                        } else {
                            Text(
                                "步骤：1) 打开上游 GitHub Actions「Custom Plugin Build」勾选模块并下载产出的 .zip 或 .so；2) 点下方导入，自动做 ARMv7/GLIBC 安全校验。",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = palette.onSurfaceVariant
                            )
                        }
                        if (!customError.isNullOrBlank()) {
                            Text(
                                "导入未通过：$customError",
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = Color(0xFF8C1D18),
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onImportCustom,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text(if (customPlugin != null) "更换 .so / .zip" else "导入本地 .so / .zip", fontSize = 13.sp, maxLines = 1)
                            }
                            if (customPlugin != null) {
                                OutlinedButton(
                                    onClick = onClearCustom,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Text("清除", fontSize = 13.sp)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onOpenUpstreamBuilder,
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                                ) {
                                    Text("前往上游自选构建", fontSize = 13.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SdAssetsContent(
    state: CheckUi,
    onPickSdRoot: () -> Unit,
    onRefreshSdAssets: () -> Unit,
    onRefreshSdCatalog: () -> Unit,
    onInstallOnlineSdPacks: (List<OnlineSdPack>) -> Unit,
    onImportLocalLuts: () -> Unit,
    onImportLocalPoses: () -> Unit,
    onDeleteSdAsset: (SdStoredItem) -> Unit,
    onOpenUrl: (String) -> Unit
) {
    val sd = state.sdAssets
    val catalog = sd.catalog
    val connected = sd.treeUri != null
    val selectedLutIds = remember { mutableStateMapOf("lut-vlog-alchemy" to true) }
    val selectedPoseIds = remember { mutableStateMapOf<String, Boolean>() }
    var poseInitDone by remember { mutableStateOf(false) }
    LaunchedEffect(catalog.poses) {
        if (!poseInitDone && catalog.poses.isNotEmpty()) {
            catalog.poses.filter { it.recommended }.take(6).forEach { selectedPoseIds[it.id] = true }
            poseInitDone = true
        }
    }
    var showDetailPoses by remember { mutableStateOf(false) }
    val installedBundleCount = sd.installedPoses.count { it.name.lowercase().endsWith(".zppose") }

    // Step 1: Pick SD card root
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("第一步 · 选择相机 SD 卡根目录", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                "无需 Shizuku 或 Root：相机设为「大容量存储」连手机（或用读卡器插卡），授权 SD 卡根目录（或 /ZVP 目录）后即可一键写入滤镜包（/ZVP/）与姿势线稿（/ZVP/POSES/）。",
                fontSize = 13.sp, lineHeight = 19.sp, color = palette.onSurfaceVariant
            )
            if (connected) {
                Surface(shape = RoundedCornerShape(12.dp), color = palette.background) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("已选 SD 卡：${sd.volumeLabel}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "已装滤镜包：${sd.installedLuts.size} 个",
                                fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                color = palette.onPrimaryContainer,
                                modifier = Modifier.background(palette.primaryContainer, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                            Text(
                                "已装姿势包：$installedBundleCount / ${SdAssetManager.MAX_CAMERA_POSE_BUNDLES}",
                                fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                color = if (installedBundleCount > SdAssetManager.MAX_CAMERA_POSE_BUNDLES) Color(0xFF6E1111) else palette.onPrimaryContainer,
                                modifier = Modifier.background(
                                    if (installedBundleCount > SdAssetManager.MAX_CAMERA_POSE_BUNDLES) Color(0xFFFFD8D6) else palette.primaryContainer,
                                    CircleShape
                                ).padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onPickSdRoot, enabled = !sd.busy) {
                    Text(if (connected) "重新选择 SD 卡目录" else "选择相机 SD 卡根目录")
                }
                if (connected) {
                    OutlinedButton(onClick = onRefreshSdAssets, enabled = !sd.busy) {
                        Text("刷新卡内")
                    }
                }
            }
        }
    }

    if (installedBundleCount > SdAssetManager.MAX_CAMERA_POSE_BUNDLES) {
        AlertCard(
            bg = Color(0xFFFFE8BB),
            fg = Color(0xFF613607),
            title = "姿势包数量超过相机 16 包上限",
            body = "相机插件在 /ZVP/POSES/ 下最多识别 ${SdAssetManager.MAX_CAMERA_POSE_BUNDLES} 个 .zppose 包（当前已有 $installedBundleCount 个）。建议在下方删除不常用的包，以免靠后的姿势包不显示。"
        )
    }

    // Upstream live catalog status bar
    Surface(shape = cardShape, color = Color.White) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (sd.catalogLoading) "正在同步上游 ZVP-Share 最新姿势/滤镜清单…"
                    else "在线素材目录：${catalog.sourceLabel}",
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.onSurface
                )
                Text(
                    "滤镜 ${catalog.luts.size} 套 · 姿势 ${catalog.poses.size} 套" +
                        (if (catalog.catalogVersion.isNotBlank()) " · 版本 ${catalog.catalogVersion}" else ""),
                    fontSize = 11.sp, color = palette.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = onRefreshSdCatalog,
                enabled = !sd.catalogLoading && !sd.busy,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(if (sd.catalogLoading) "同步中…" else "刷新上游清单", fontSize = 12.sp)
            }
        }
    }

    if (sd.busy) {
        Surface(shape = cardShape, color = palette.primaryContainer) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(sd.progressText.ifBlank { "正在下载并写入 SD 卡…" }, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = palette.onPrimaryContainer)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }

    if (sd.statusMessage.isNotBlank() && !sd.busy) {
        AlertCard(
            bg = if (sd.isError) Color(0xFFFFD8D6) else palette.primaryContainer,
            fg = if (sd.isError) Color(0xFF6E1111) else palette.onPrimaryContainer,
            title = if (sd.isError) "写入提示" else "SD 卡写入完成",
            body = sd.statusMessage
        )
    }

    // Step 2: Filter packs (/ZVP/*.zplook)
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("第二步 · 滤镜包（写入 /ZVP/）", fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(".zplook", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = palette.primary, fontWeight = FontWeight.Bold)
            }
            Text(
                "勾选上游官方/社区滤镜包走镜像源一键写入，或导入本地 .zplook / .zip（自动识别被浏览器改名的 .bin 并还原 .zplook 后缀）。",
                fontSize = 12.sp, lineHeight = 18.sp, color = palette.onSurfaceVariant
            )
            catalog.luts.forEach { pack ->
                val checked = selectedLutIds[pack.id] == true
                val already = sd.installedLuts.any { it.name.equals(pack.fileName, ignoreCase = true) }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (checked) palette.primaryContainer.copy(alpha = 0.55f) else palette.background,
                    modifier = Modifier.fillMaxWidth().clickable(enabled = !sd.busy) {
                        selectedLutIds[pack.id] = !checked
                    }
                ) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(pack.title, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                if (already) {
                                    Text("卡内已有", fontSize = 10.sp, color = palette.primary, fontWeight = FontWeight.Bold)
                                }
                            }
                            Text("${pack.subtitle} · ${pack.sizeLabel}", fontSize = 11.sp, lineHeight = 16.sp, color = palette.onSurfaceVariant)
                        }
                    }
                }
            }
            val chosenLuts = catalog.luts.filter { selectedLutIds[it.id] == true }
            Button(
                onClick = { onInstallOnlineSdPacks(chosenLuts) },
                enabled = connected && !sd.busy && chosenLuts.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (chosenLuts.isEmpty()) "请先勾选上方滤镜包" else "一键下载并写入 ${chosenLuts.size} 个滤镜包到 /ZVP/")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onImportLocalLuts,
                    enabled = connected && !sd.busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Text("导入本地 .zplook/zip", fontSize = 13.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onOpenUrl(SdAssetManager.ZVP_SHARE_URL) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Text("打开滤镜市场试色", fontSize = 13.sp, maxLines = 1)
                }
            }
        }
    }

    // Step 3: Pose packs (/ZVP/POSES/*.zppose)
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("第三步 · 姿势线稿包（写入 /ZVP/POSES/）", fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(".zppose", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = palette.primary, fontWeight = FontWeight.Bold)
            }
            Text(
                "实时同步上游 ZVP-Share 姿势库（单包 ≤512KB 常驻内存 <5ms 秒切，相机最多识别 16 包）；本地导入支持 .zppose / .png / .jpg / .zip（自动修复浏览器 .bin 后缀并核验 CRC32）。",
                fontSize = 12.sp, lineHeight = 18.sp, color = palette.onSurfaceVariant
            )
            val recommendedPoses = catalog.poses.filter { it.recommended }
            val extraPoses = catalog.poses.filter { !it.recommended }
            val visiblePoses = if (showDetailPoses || recommendedPoses.isEmpty()) catalog.poses else recommendedPoses

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        catalog.poses.forEach { p ->
                            selectedPoseIds[p.id] = p.recommended
                        }
                    },
                    enabled = !sd.busy && recommendedPoses.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                ) {
                    Text("全选推荐秒切 (${recommendedPoses.size}套)", fontSize = 12.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { selectedPoseIds.clear() },
                    enabled = !sd.busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                ) {
                    Text("取消全选", fontSize = 12.sp, maxLines = 1)
                }
            }

            visiblePoses.forEach { pack ->
                val checked = selectedPoseIds[pack.id] == true
                val already = sd.installedPoses.any { it.name.equals(pack.fileName, ignoreCase = true) }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (checked) palette.primaryContainer.copy(alpha = 0.55f) else palette.background,
                    modifier = Modifier.fillMaxWidth().clickable(enabled = !sd.busy) {
                        selectedPoseIds[pack.id] = !checked
                    }
                ) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(pack.title, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                if (already) {
                                    Text("卡内已有", fontSize = 10.sp, color = palette.primary, fontWeight = FontWeight.Bold)
                                }
                            }
                            Text("${pack.subtitle} · ${pack.sizeLabel}", fontSize = 11.sp, lineHeight = 16.sp, color = palette.onSurfaceVariant)
                        }
                    }
                }
            }
            if (extraPoses.isNotEmpty() && recommendedPoses.isNotEmpty()) {
                TextButton(
                    onClick = { showDetailPoses = !showDetailPoses },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (showDetailPoses) "收起高细节大包（${extraPoses.size} 套）" else "展开更多：高细节线稿大包（${extraPoses.size} 套 · 单包约 1.7MB）")
                }
            }

            val chosenPoses = catalog.poses.filter { selectedPoseIds[it.id] == true }
            Button(
                onClick = { onInstallOnlineSdPacks(chosenPoses) },
                enabled = connected && !sd.busy && chosenPoses.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (chosenPoses.isEmpty()) "请先勾选上方姿势线稿包" else "一键下载并写入 ${chosenPoses.size} 套姿势包到 /ZVP/POSES/")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onImportLocalPoses,
                    enabled = connected && !sd.busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Text("导入本地 .zppose/图/zip", fontSize = 13.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onOpenUrl(SdAssetManager.ZVP_SHARE_URL + "#poses") },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Text("打开姿势市场预览", fontSize = 13.sp, maxLines = 1)
                }
            }
        }
    }

    // Step 4: Manage existing files on SD card + camera usage tip
    if (connected) {
        Surface(shape = cardShape, color = Color.White) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("当前 SD 卡内已写入素材", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                if (sd.installedLuts.isEmpty() && sd.installedPoses.isEmpty()) {
                    Text("暂未在 /ZVP/ 或 /ZVP/POSES/ 中发现素材文件。", fontSize = 13.sp, color = palette.onSurfaceVariant)
                } else {
                    if (sd.installedLuts.isNotEmpty()) {
                        Text("滤镜包（/ZVP/）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primary)
                        sd.installedLuts.forEach { item ->
                            Row(
                                Modifier.fillMaxWidth().background(palette.background, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(item.name, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                                    if (item.sizeText.isNotEmpty()) Text(item.sizeText, fontSize = 11.sp, color = palette.onSurfaceVariant)
                                }
                                TextButton(onClick = { onDeleteSdAsset(item) }, enabled = !sd.busy) {
                                    Text("删除", color = Color(0xFF8C1D18), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    if (sd.installedPoses.isNotEmpty()) {
                        Text("姿势线稿（/ZVP/POSES/）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primary)
                        sd.installedPoses.forEach { item ->
                            Row(
                                Modifier.fillMaxWidth().background(palette.background, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(item.name, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                                    if (item.sizeText.isNotEmpty()) Text(item.sizeText, fontSize = 11.sp, color = palette.onSurfaceVariant)
                                }
                                TextButton(onClick = { onDeleteSdAsset(item) }, enabled = !sd.busy) {
                                    Text("删除", color = Color(0xFF8C1D18), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("机内呼出与使用指引", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                "1. 写入完成后，请先在手机安全弹出外接存储再拔线。\n" +
                    "2. 滤镜包：插卡开机，在拍摄界面「左边缘向右滑」呼出滤镜抽屉 → 点顶栏类型键 → 进入「SD」图标即可热切换。\n" +
                    "3. 姿势线稿：在拍摄界面「右边缘向左滑」（或 C1 菜单「显示 → 姿势引导」）呼出浮窗，底栏第 1 键循环切换不同 .zppose 包。",
                fontSize = 13.sp, lineHeight = 19.sp, color = palette.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SdToolsContent(
    state: CheckUi,
    onPickSdRoot: () -> Unit,
    onRefreshSdFlags: () -> Unit,
    onWriteSdOff: () -> Unit,
    onWriteSdUninstall: () -> Unit,
    onDeleteSdFlags: () -> Unit,
    onRollback: () -> Unit,
    onRestoreWarmBoot: () -> Unit,
    onDropWbiSnapshot: () -> Unit
) {
    val sd = state.sdFlags
    val connected = sd.treeUri != null

    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("第一步 · 选择相机 SD 卡根目录", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                "无需 Shizuku 或 Root：相机设为「大容量存储」用 OTG 线连接手机（或将 SD 卡插读卡器连手机），点下方按钮并在系统弹窗中选「使用此文件夹」。",
                fontSize = 13.sp, lineHeight = 19.sp, color = palette.onSurfaceVariant
            )
            if (connected) {
                Surface(shape = RoundedCornerShape(12.dp), color = palette.background) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("已选目录：${sd.volumeLabel}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                if (sd.hasOff) "ZVP_OFF：已写入" else "ZVP_OFF：未写入",
                                fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                color = if (sd.hasOff) Color(0xFF613607) else palette.onSurfaceVariant,
                                modifier = Modifier
                                    .background(if (sd.hasOff) Color(0xFFFFE8BB) else Color(0xFFE8ECE9), CircleShape)
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                            Text(
                                if (sd.hasUninstall) "ZVP_UNINSTALL：已写入" else "ZVP_UNINSTALL：未写入",
                                fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                color = if (sd.hasUninstall) Color(0xFF7A271A) else palette.onSurfaceVariant,
                                modifier = Modifier
                                    .background(if (sd.hasUninstall) Color(0xFFFFD8D6) else Color(0xFFE8ECE9), CircleShape)
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                        if (sd.matchedEntries.isNotEmpty()) {
                            Text(
                                "当前检测到：${sd.matchedEntries.joinToString("、")}",
                                fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = palette.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onPickSdRoot) {
                    Text(if (connected) "重新选择 SD 卡目录" else "选择相机 SD 卡根目录")
                }
                if (connected) {
                    OutlinedButton(onClick = onRefreshSdFlags) {
                        Text("刷新状态")
                    }
                }
            }
        }
    }

    if (sd.statusMessage.isNotBlank()) {
        AlertCard(
            bg = if (sd.isError) Color(0xFFFFD8D6) else palette.primaryContainer,
            fg = if (sd.isError) Color(0xFF6E1111) else palette.onPrimaryContainer,
            title = if (sd.isError) "操作提示" else "SD 卡操作已完成",
            body = sd.statusMessage
        )
    }

    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("第二步 · 写入关闭或卸载标记（对齐上游机制）", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                "上游插件开机门禁会在 SD 卡根目录检测空标记文件 ZVP_OFF（临时关闭）或 ZVP_UNINSTALL（彻底卸载）。",
                fontSize = 13.sp, lineHeight = 19.sp, color = palette.onSurfaceVariant
            )

            Surface(shape = RoundedCornerShape(12.dp), color = palette.background) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("方案 A：临时关闭插件（保留本体与配置）", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "1. 点击下方写入 ZVP_OFF 标记文件。\n2. 在手机安全弹出 SD 卡后拔线，重启相机即恢复 100% 原厂状态。\n3. 以后想重新启用插件，只需回到本页点「删除关闭/卸载标记」。",
                        fontSize = 13.sp, lineHeight = 19.sp, color = palette.onSurfaceVariant
                    )
                    Button(
                        onClick = onWriteSdOff,
                        enabled = connected,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (sd.hasOff) "已存在 ZVP_OFF（再次核对）" else "写入 ZVP_OFF（临时关闭插件）")
                    }
                }
            }

            Surface(shape = RoundedCornerShape(12.dp), color = Color(0xFFFFF4F2)) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("方案 B：彻底卸载插件（零电脑，还原原厂）", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color(0xFF7A271A))
                    Text(
                        "1. 点击下方写入 ZVP_UNINSTALL 标记文件。\n2. 在手机安全弹出 SD 卡后拔线，将相机关机并拔电池 5 秒冷启动，再开机一次。\n3. 插件开机时会自动还原原厂 dmode=3、清空 preload、回滚录像/NVRAM 键值并删除插件本体。\n4. 卸载完成后，务必回到本页删除该标记（避免日后重装时又被自动卸载）。",
                        fontSize = 13.sp, lineHeight = 19.sp, color = palette.onSurfaceVariant
                    )
                    Button(
                        onClick = onWriteSdUninstall,
                        enabled = connected,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8C1D18))
                    ) {
                        Text(if (sd.hasUninstall) "已存在 ZVP_UNINSTALL（再次核对）" else "写入 ZVP_UNINSTALL（彻底卸载插件）")
                    }
                }
            }
        }
    }

    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("第三步 · 删除 SD 卡中的关闭 / 卸载标记", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                "恢复启用插件、或在彻底卸载完成后准备重新安装前，点下方按钮一键清理 SD 卡根目录里的 ZVP_OFF 与 ZVP_UNINSTALL（兼容同时清理 .TXT 或同名文件夹）。",
                fontSize = 13.sp, lineHeight = 19.sp, color = palette.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onDeleteSdFlags,
                enabled = connected,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (sd.matchedEntries.isNotEmpty()) "一键删除 ${sd.matchedEntries.joinToString("、")}"
                    else "清理 SD 卡中的 ZVP_OFF / ZVP_UNINSTALL"
                )
            }
        }
    }

    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("其他快速兜底方式", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                "• 拔卡即停：直接取出相机 SD 卡再开机，插件会自动休眠，100% 原厂启动。\n• 机内安全复位：按 C1 打开插件菜单 →「系统 → 安全复位」3 秒内连点两次，可一键恢复插件默认参数。\n• USB 直连停用：不方便写卡时，也可直接通过下方按钮连线还原原厂引导（dmode=3）。",
                fontSize = 13.sp, lineHeight = 19.sp, color = palette.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onRollback,
                enabled = !(state.mode == InstallMode.ROOT && !state.env.isArm64),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("通过 USB 直连停用插件（恢复 dmode=3）")
            }
            OutlinedButton(
                onClick = onRestoreWarmBoot,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("通过 USB 直连恢复原厂暖启动（warm.mode=2）")
            }
            OutlinedButton(
                onClick = onDropWbiSnapshot,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("清除 WBI 暖启动快照（解决按 C1 无反应）")
            }
        }
    }
}

@Composable
private fun ActionBar(
    state: CheckUi,
    onInstall: () -> Unit,
    onInspect: () -> Unit,
    onOpenSdTools: () -> Unit,
    onCloseSdTools: () -> Unit,
    onOpenSdAssets: () -> Unit,
    onCloseSdAssets: () -> Unit,
    onConfirmInstall: () -> Unit,
    onDeclineInstall: () -> Unit,
    onConfirmManualEject: () -> Unit = {},
    onStop: () -> Unit,
    onHome: () -> Unit,
    onRestoreUsb: () -> Unit
) {
    var riskAck by remember(state.confirmToken) { mutableStateOf(false) }
    val btn = Modifier.fillMaxWidth().heightIn(min = 50.dp)
    val shape = RoundedCornerShape(14.dp)
    Surface(shadowElevation = 6.dp) {
        Box(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally
            ) {
                when {
                    state.committing -> Text("请保持接线与供电，暂时不能停止", color = palette.primary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    state.phase == Phase.INST_READY -> {
                        Row(
                            Modifier.fillMaxWidth().toggleable(value = riskAck, role = Role.Checkbox, onValueChange = { riskAck = it }),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(checked = riskAck, onCheckedChange = null)
                            Text("我已阅读风险提示，确认电量充足且已备份相机设置", fontSize = 13.sp, lineHeight = 18.sp)
                        }
                        Button(onClick = onConfirmInstall, enabled = riskAck, modifier = btn, shape = shape) {
                            Text(
                                when {
                                    state.rollbackOnly -> "确认恢复原厂引导（dmode=3）"
                                    state.restoreWarmBootOnly -> "确认恢复原厂暖启动（warm.mode=2）"
                                    state.needsColdBootSwitch -> "确认切冷启动并安装插件"
                                    state.sameInstalled -> "仍要重新安装"
                                    else -> "已备份，开始安装"
                                },
                                fontSize = 16.sp, fontWeight = FontWeight.SemiBold
                            )
                        }
                        OutlinedButton(onClick = onDeclineInstall, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp), shape = shape) {
                            Text(if (state.rollbackOnly) "结束连接，不修改" else "结束连接，不安装", fontSize = 15.sp)
                        }
                    }
                    state.running -> OutlinedButton(onClick = onStop, modifier = btn, shape = shape) {
                        Text("停止", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                    state.phase.isResult -> Button(onClick = onHome, modifier = btn, shape = shape) {
                        Text("返回首页", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                    state.restoreNeeded -> Button(onClick = onRestoreUsb, modifier = btn, shape = shape, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8C1D18))) {
                        Text("核对并恢复手机 USB 设置", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                    state.phase == Phase.IDLE && state.showSdAssets -> Button(onClick = onCloseSdAssets, enabled = !state.sdAssets.busy, modifier = btn, shape = shape) {
                        Text("返回首页", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                    state.phase == Phase.IDLE && state.showSdTools -> Button(onClick = onCloseSdTools, modifier = btn, shape = shape) {
                        Text("返回首页", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                    else -> {
                        val customMissing = state.pluginEdition == PluginEdition.CUSTOM && state.customPlugin == null
                        val installLabel = when (state.pluginEdition) {
                            PluginEdition.FULL -> "安装 / 升级插件（完整版）"
                            PluginEdition.LITE -> "安装 / 升级插件（精简版）"
                            PluginEdition.CUSTOM -> if (customMissing) "请先在上方导入自定义 .so" else "刷入自选定制插件"
                        }
                        Button(
                            onClick = onInstall,
                            enabled = !state.pendingReview && !customMissing && !(state.mode == InstallMode.ROOT && !state.env.isArm64),
                            modifier = btn, shape = shape
                        ) {
                            Text(installLabel, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = onInspect,
                                enabled = !(state.mode == InstallMode.ROOT && !state.env.isArm64),
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                                shape = shape,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                            ) {
                                Text("检测插件", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = onOpenSdAssets,
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                                shape = shape,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                            ) {
                                Text("滤镜/姿势", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = onOpenSdTools,
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                                shape = shape,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                            ) {
                                Text("关闭/卸载", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogPanel(rows: List<String>, result: Boolean, onCopy: () -> Unit) {
    var expanded by remember(result) { mutableStateOf(false) }
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("运行日志", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onCopy) { Text("复制日志") }
            }
            if (!result || expanded) {
                HorizontalDivider()
                SelectionContainer {
                    Text(
                        (if (expanded) rows else rows.takeLast(4)).joinToString("\n"),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp, color = palette.onSurfaceVariant
                    )
                }
            }
            if (result || rows.size > 4) {
                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (expanded) "收起日志" else "展开全部 ${rows.size} 条")
                }
            }
        }
    }
}
