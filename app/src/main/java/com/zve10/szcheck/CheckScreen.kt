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
    onSelectDownloadMode: (DownloadMode) -> Unit,
    onCustomMirrorChange: (String) -> Unit,
    onRefreshEnv: () -> Unit,
    onOpenShizuku: () -> Unit,
    onInstall: () -> Unit,
    onInspect: () -> Unit,
    onRollback: () -> Unit,
    onConfirmInstall: () -> Unit,
    onDeclineInstall: () -> Unit,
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

    val scroll = rememberScrollState()
    LaunchedEffect(state.phase) { scroll.scrollTo(0) }

    MaterialTheme(colorScheme = palette) {
        Scaffold(
            containerColor = palette.background,
            bottomBar = {
                ActionBar(
                    state = state,
                    onInstall = onInstall,
                    onInspect = onInspect,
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
                    if (state.phase == Phase.IDLE) {
                        HomeContent(
                            state = state,
                            onSelectMode = onSelectMode,
                            onSelectDownloadMode = onSelectDownloadMode,
                            onCustomMirrorChange = onCustomMirrorChange,
                            onRefreshEnv = onRefreshEnv,
                            onOpenShizuku = onOpenShizuku,
                            onRestoreUsb = onRestoreUsb,
                            onClearPending = onClearPending,
                            onRollback = onRollback
                        )
                    } else {
                        SessionContent(
                            state = state,
                            onOpenShizuku = onOpenShizuku,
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
                            }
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
        }
        state.env.cameraPid == SERVICE -> Triple("0336 已直连", palette.primaryContainer, palette.onPrimaryContainer)
        state.env.shizuku.ready -> Triple("Shizuku 已就绪", palette.primaryContainer, palette.onPrimaryContainer)
        else -> Triple("Shizuku ${state.env.shizuku.label}", Color(0xFFE8ECE9), Color(0xFF334B45))
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(
                "ZV-E10  ·  v${BuildConfig.VERSION_NAME}",
                color = palette.primary, fontFamily = FontFamily.Monospace, fontSize = 14.sp, fontWeight = FontWeight.Bold
            )
            Text(
                when {
                    state.phase == Phase.IDLE -> "插件安装器"
                    state.rollbackOnly -> "恢复原厂引导"
                    state.inspectOnly -> "机内插件检查"
                    else -> "插件安装 · ${if (state.mode == InstallMode.SHIZUKU) "Shizuku" else "Root"}"
                },
                fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold
            )
        }
        Text(
            badgeText, color = badgeFg, fontSize = 12.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.background(badgeBg, CircleShape).padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun HomeContent(
    state: CheckUi,
    onSelectMode: (InstallMode) -> Unit,
    onSelectDownloadMode: (DownloadMode) -> Unit,
    onCustomMirrorChange: (String) -> Unit,
    onRefreshEnv: () -> Unit,
    onOpenShizuku: () -> Unit,
    onRestoreUsb: () -> Unit,
    onClearPending: () -> Unit,
    onRollback: () -> Unit
) {
    val env = state.env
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
        title = "方式一：Shizuku 免 Root 模式",
        tag = "推荐 · 优先",
        statusText = env.shizuku.label,
        statusOk = env.shizuku.ready,
        bullets = listOf(
            "无需 Root，通过无线调试启动 Shizuku 自动安全弹出 SD 卡",
            "纯 Kotlin 引擎（约 7 MB 核心），已在 Android 17 + ZV-E10 2.03 实测通过",
            "相机内需保留一张 SD 卡；切换前后会弹出 2 次 Android USB 授权"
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
            "需已 Root（Magisk / KernelSU / APatch）且仅支持 arm64-v8a 手机",
            "保留 1.3.3 原版 libusb 引擎：临时写入 usb_storage 忽略规则，不挂载 SD 卡",
            "不弹出 Android USB 授权，适合无 Shizuku 或不插卡场景；结束后自动恢复设置"
        ),
        onClick = { onSelectMode(InstallMode.ROOT) }
    )

    // Mode-specific prep guide
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (state.mode == InstallMode.SHIZUKU) "Shizuku 模式 · 操作步骤" else "Root 模式 · 操作步骤",
                fontSize = 15.sp, fontWeight = FontWeight.Bold
            )
            val steps = if (state.mode == InstallMode.SHIZUKU) listOf(
                "先在「开发者选项」开启无线调试，并在 Shizuku 中点击启动。",
                "相机保留 SD 卡、电量充足、备份设置；USB 连接设为「大容量存储」并开机，暂不插线。",
                "点底部「安装 / 升级最新插件」，先自动校验 Shizuku 权限，再核对 GitHub 最新版并缓存。",
                "看到「现在可以连接相机」再插 OTG 线；按提示分别允许 0d95 与 0336 两次 USB 授权。",
                "核对固件与版本，勾选风险后点「已备份，开始安装」；完成后安全弹出存储并冷启动相机。"
            ) else listOf(
                "确认已 Root（arm64），开启手机 OTG，关闭相册与文件管理器。",
                "相机电量充足、备份设置；USB 连接设为「大容量存储」并开机，暂不插线。",
                "点底部「安装 / 升级最新插件」，先允许 Root 授权，再自动下载最新版并核对内置 USB 工具。",
                "看到「现在可以连接相机」再插 OTG 线（无需手动弹出磁盘或中途拔插）。",
                "核对固件与版本，勾选风险后点「已备份，开始安装」；完成后冷启动相机并按 C1。"
            )
            steps.forEachIndexed { idx, s ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${idx + 1}.", color = palette.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(s, color = palette.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp)
                }
            }
            HorizontalDivider(Modifier.padding(top = 4.dp))
            Text(
                "仅支持第一代 Sony ZV-E10，固件 2.02 / 2.03。本应用内置 Sony-PMCA-RE（MIT）认证，插件按需从 GitHub Releases 下载并校验 SHA-256。",
                fontSize = 12.sp, lineHeight = 18.sp, color = palette.onSurfaceVariant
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
                    "SD 卡零电脑彻底卸载" to "在 SD 卡根目录新建空文件 ZVP_UNINSTALL（不带后缀）并插卡开机一次，插件会自动回滚 NVRAM Backup、删配置与 .so 并恢复 dmode=3。",
                    "SD 卡临时禁用开关" to "在 SD 卡根目录新建空文件 ZVP_OFF，开机时插件会自动拦截启动；删掉该文件即恢复。",
                    "机内安全复位" to "相机菜单「系统 → 安全复位」连续点两次，可重置全部运行开关与 NVRAM Backup 键值（保留插件本体）。",
                    "开机看门狗自熔断" to "内置 zvp_boot_guard，连续 2 次异常会自动还原 dmode=3 并清空 preload；且始终可用索尼官方固件升级器重刷原厂固件。",
                    "本应用硬性红线" to "严禁写入 /etc/ld.so.preload 或盲改 /setting/kemco.txt；强制校验原厂基线字节（libNetService / CautionConfig）与 ARMv7 软浮点 / GLIBC <= 2.11.2 ABI；所有写入必须经前置体检与人工确认。"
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
                Text("两种刷入方式有什么区别？", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(if (expanded) "收起" else "展开", color = palette.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            if (expanded) {
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                val rows = listOf(
                    "权限要求" to "Shizuku（免 Root，无线调试） vs Root（Magisk/KSU/APatch）",
                    "底层引擎" to "纯 Kotlin + UsbManager vs 1.3.3 Python + libusb",
                    "SD 卡处理" to "挂载后自动安全弹出 vs 写入忽略规则禁止挂载",
                    "USB 授权弹窗" to "2 次系统弹窗（0d95/0336） vs 无需弹窗",
                    "是否需插卡" to "需保留 SD 卡 vs 可不插卡（冷启动验证需插卡）",
                    "架构支持" to "32/64 位通用 vs 仅 arm64-v8a",
                    "真机验证" to "Android 17 + ZV-E10 2.03 已实测 vs 沿用 1.3.3 方案"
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
    onSwitchModeAndHome: (InstallMode) -> Unit,
    onInspect: () -> Unit,
    onRestoreUsb: () -> Unit
) {
    StatusBanner(state)

    when {
        state.phase == Phase.INST_READY -> ConfirmCard(state)
        state.phase == Phase.PASSED -> SuccessCard(state)
        state.phase == Phase.STOPPED && state.advice != null -> FailureAdviceCard(
            advice = state.advice,
            onOpenShizuku = onOpenShizuku,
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
        Phase.USB, Phase.VOLUME, Phase.EJECT, Phase.VERIFY, Phase.QUERY -> 4 to "安全弹出存储"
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
private fun ConfirmCard(state: CheckUi) {
    val ps = state.pluginState ?: return
    val rel = state.targetRelease
    val min = state.confirmSeconds / 60
    val sec = state.confirmSeconds % 60
    Surface(shape = cardShape, color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(if (state.rollbackOnly) "恢复原厂引导前核对" else "安装前核对", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(String.format(Locale.US, "剩余 %02d:%02d", min, sec), fontFamily = FontFamily.Monospace, color = palette.primary, fontWeight = FontWeight.Bold)
            }
            HorizontalDivider()
            Text("机身固件：${ps.firmware}${if (ps.firmwareRaw.isNotBlank()) "（${ps.firmwareRaw}）" else ""}", fontSize = 14.sp)
            Text("启动设置：dmode=${ps.dmode} · warm.mode=${ps.warmMode} · 加载配置${ps.preloadState}", fontSize = 13.sp, color = palette.onSurfaceVariant)
            ps.anchorOk?.let { ok ->
                Text(
                    "原厂基线字节：${if (ok) "校验通过" else "异常"}（${ps.anchorDetail.orEmpty()}）",
                    fontSize = 12.sp,
                    color = if (ok) Color(0xFF0B5D3B) else Color(0xFF8C1D18),
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (ps.ssbootState != null || ps.cmdlineWarm != null) {
                Text(
                    "运行期快照：ssboot=${ps.ssbootState ?: "未知"} · cmdline.warm=${ps.cmdlineWarm ?: "未知"}",
                    fontSize = 12.sp, color = palette.onSurfaceVariant
                )
            }
            ps.bootGuard?.let { bg ->
                val bgText = when {
                    !bg.present -> "看门狗（boot_guard）：健康 / 无异常记录"
                    bg.tripped -> "⚠️ 看门狗已熔断（trip=${bg.tripCount}, fail=${bg.failCount}）"
                    else -> "看门狗（boot_guard）：fail=${bg.failCount}, trip=${bg.tripCount}"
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
                        "原厂基线字节：${if (ok) "通过" else "不符"}（${ps.anchorDetail.orEmpty()}）",
                        fontSize = 12.sp, color = if (ok) Color(0xFF0B5D3B) else Color(0xFF8C1D18), fontWeight = FontWeight.SemiBold
                    )
                }
                if (ps.ssbootState != null || ps.cmdlineWarm != null) {
                    Text("WBI 快照：ssboot=${ps.ssbootState ?: "未知"} · cmdline.warm=${ps.cmdlineWarm ?: "未知"}", fontSize = 12.sp, color = palette.onSurfaceVariant)
                }
                ps.bootGuard?.let { bg ->
                    val txt = if (!bg.present) "看门狗：健康 / 无记录" else "看门狗：fail=${bg.failCount} · trip=${bg.tripCount}"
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
        Phase.CONNECT -> if (mode == InstallMode.SHIZUKU)
            "保持插卡、相机设为「大容量存储」并开机，连接 OTG 线。不要打开卡内文件。"
        else "相机设为「大容量存储」并开机，连接 OTG 线。Root 模式会自动屏蔽系统挂载磁盘。"
        Phase.USB, Phase.INST_SVC_AUTH -> "核对 Android 系统 USB 弹窗中的设备与应用，点「允许」并保持前台，无需拔线。"
        Phase.VOLUME, Phase.EJECT, Phase.VERIFY -> "保持前台与接线，等待存储空闲并完成安全弹出。"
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
private fun ActionBar(
    state: CheckUi,
    onInstall: () -> Unit,
    onInspect: () -> Unit,
    onConfirmInstall: () -> Unit,
    onDeclineInstall: () -> Unit,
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
                    else -> {
                        Button(
                            onClick = onInstall,
                            enabled = !state.pendingReview && !(state.mode == InstallMode.ROOT && !state.env.isArm64),
                            modifier = btn, shape = shape
                        ) {
                            Text("安装 / 升级最新插件", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = onInspect,
                            enabled = !(state.mode == InstallMode.ROOT && !state.env.isArm64),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp), shape = shape
                        ) {
                            Text("仅检查相机插件状态（只读）", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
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
