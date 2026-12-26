package com.zve10.szcheck

import android.os.Build

/**
 * Produces structured, actionable recovery steps for both Shizuku and Root (1.3.3) modes.
 */
internal object FailureGuide {
    internal fun oemTip(brandInfo: String = currentBrandInfo()): String? {
        val b = brandInfo.lowercase()
        return when {
            "xiaomi" in b || "redmi" in b || "poco" in b ->
                "小米 / 红米提示：请在「开发者选项」中开启「USB 调试（安全设置）」，连接相机后勿切去文件管理。"
            "oppo" in b || "oneplus" in b || "realme" in b ->
                "OPPO / 一加 / 真我提示：请先在「设置 → 其他设置」开启「OTG 连接」，并在「开发者选项」开启「禁止权限监控」。"
            "vivo" in b || "iqoo" in b ->
                "vivo / iQOO 提示：请先在「设置 → 蓝牙与设备」开启「OTG」开关（5 分钟无连接会自动关闭），并开启「USB 调试（安全设置）」。"
            "samsung" in b ->
                "三星提示：请检查「设置 → 安全和隐私 → 自动拦截程序」，勿拦截 USB 数据线命令。"
            "honor" in b || "huawei" in b ->
                "荣耀 / 华为提示：请在「开发者选项」开启「仅充电模式下允许 ADB 调试」与无线调试。"
            else -> null
        }
    }

    private fun currentBrandInfo(): String = runCatching {
        "${Build.MANUFACTURER.orEmpty()} ${Build.BRAND.orEmpty()}"
    }.getOrDefault("")

    private fun withOem(steps: List<String>, brandInfo: String): List<String> {
        val tip = oemTip(brandInfo) ?: return steps
        return steps + tip
    }

    fun build(
        mode: InstallMode,
        phase: Phase,
        title: String,
        detail: String,
        uncertain: Boolean,
        restoreNeeded: Boolean,
        suFound: Boolean,
        brandInfo: String = currentBrandInfo()
    ): FailureAdvice {
        val text = "$title\n$detail".lowercase()

        if (restoreNeeded) {
            return FailureAdvice(
                headline = "手机 USB 存储规则尚未恢复",
                steps = listOf(
                    "退出其他相机工具或文件管理器，先不要插拔其他 U 盘。",
                    "点击下方「核对并恢复手机 USB 设置」，等待确认恢复完成。",
                    "若仍无法恢复，请复制日志并重启手机，系统会自动重置临时 quirks 参数。"
                ),
                showRestoreUsb = true
            )
        }

        if (uncertain) {
            return FailureAdvice(
                headline = "写入确认后发生中断，请勿立即重刷",
                steps = listOf(
                    "保持相机供电，先点击「复制日志」留存现场记录。",
                    "等相机存取灯完全熄灭后，先在手机安全弹出外接存储（如有）再断线。",
                    "使用「仅检查相机插件状态（只读）」核对 /log/libzve10plugin.so 与 dmode/preload，确认状态后再决定是否重装。"
                ),
                showInspect = true
            )
        }

        return when {
            // Shizuku errors
            "未连接到 shizuku" in text || "shizuku 未" in text || "shizuku 已断开" in text -> FailureAdvice(
                headline = "Shizuku 服务未启动",
                steps = withOem(listOf(
                    "在手机「开发者选项」中开启「无线调试」（或通过电脑 ADB 启动）。",
                    "点下方「打开 Shizuku」，在其中配对并点击「启动」，直到显示「Shizuku 正在运行」。",
                    "返回本应用后重新开始（若已 Root，也可切换为「Root 模式」）。"
                ), brandInfo),
                showOpenShizuku = true,
                showSwitchToRoot = suFound
            )
            "shizuku 授权" in text || "shizuku 版本" in text -> FailureAdvice(
                headline = "未取得 Shizuku 授权",
                steps = listOf(
                    "点下方「打开 Shizuku」→「已授权 XX 个应用」，开启本应用的开关。",
                    "若提示版本过低，请将 Shizuku 更新到 v11 及以上版本。",
                    "返回本应用重试。"
                ),
                showOpenShizuku = true,
                showSwitchToRoot = suFound
            )
            "adb 卸载权限" in text -> FailureAdvice(
                headline = "当前系统限制了 ADB 弹出存储权限",
                steps = listOf(
                    "部分精简 ROM 不授予 shell (UID 2000) MOUNT_UNMOUNT_FILESYSTEMS 权限。",
                    "如果你的手机已 Root，请切换为「方式二：Root 模式（1.3.3 OTG）」绕过系统存储挂载。",
                    "若未 Root，也可在首页改选「方式三：免权限模式（手动弹出）」，按提示在通知栏手动弹出相机存储后继续。"
                ),
                showSwitchToRoot = suFound
            )
            phase == Phase.MANUAL_EJECT || "手动弹出超时" in text || "重新挂载" in text -> FailureAdvice(
                headline = "手动弹出阶段未完成或存储被重新挂载",
                steps = listOf(
                    "请先下拉通知栏或进入「设置 → 存储」，找到相机外接 U 盘点击「弹出 / 卸载」，全程切勿拔掉 OTG 线。",
                    "弹出后立刻切回本应用，且不要打开手机自带的文件管理器或相册。",
                    "如果该机型在手动弹出时会直接断开 USB 供电，建议改用「方式一：Shizuku 免 Root 模式」自动弹出。"
                ),
                showSwitchToShizuku = true
            )

            // Root errors
            phase == Phase.ROOT_AUTH || "root 权限" in text || "无法启动 su" in text || "\"su\"" in text -> FailureAdvice(
                headline = "未能获取 Root 权限",
                steps = listOf(
                    "确认手机已安装 Magisk / KernelSU / APatch 并处于激活状态。",
                    "在 Root 管理器中检查是否已为本应用授予独立 Root 权限（KernelSU/APatch 需手动勾选）。",
                    "若手机未 Root，请改用「Shizuku 免 Root 模式」（无需 Root，仅需无线调试）。"
                ),
                showSwitchToShizuku = true,
                showOpenShizuku = true
            )
            "arm64-v8a" in text -> FailureAdvice(
                headline = "Root 模式仅支持 64 位（arm64）手机",
                steps = listOf(
                    "1.3.3 内置的 Python/libusb 运行时仅适配 arm64-v8a 架构。",
                    "请改用「Shizuku 免 Root 模式」（纯 Kotlin 实现，支持 32/64 位设备）。"
                ),
                showSwitchToShizuku = true
            )
            phase == Phase.ROOT_PREPARE || "工具初始化失败" in text || "资源校验失败" in text -> FailureAdvice(
                headline = "Root 运行时初始化失败",
                steps = listOf(
                    "确认手机剩余存储空间充足（至少 200 MB）且 `/data/local/tmp` 可写。",
                    "检查 Root 管理器是否完整放行了本应用的 shell 执行权限。",
                    "也可直接切换「Shizuku 免 Root 模式」（无需解压运行环境，已在 Android 17 实测通过）。"
                ),
                showSwitchToShizuku = true
            )

            // Plugin version / manifest schema compatibility guardrail (must come before generic INST_PLUGIN error)
            "兼容范围" in text || "schema v" in text -> FailureAdvice(
                headline = "插件或云端清单超出当前安装器支持范围",
                steps = listOf(
                    "上游新版可能修改了安装路径或新增写操作，为防误刷已自动拦截。",
                    "请点下方按钮前往 GitHub 下载最新版安装器后再试。"
                ),
                showOpenReleases = true
            )

            // ELF / ABI check (must come before generic INST_PLUGIN download failure)
            "elf/abi" in text -> FailureAdvice(
                headline = "插件未通过 ARMv7 / GLIBC ABI 校验",
                steps = listOf(
                    "目标机仅支持 ARM32 软浮点（<= GLIBC 2.11.2），本次已拦截不兼容文件。",
                    "请稍后重试下载官方正式版，勿使用来源不明的 .so 文件。"
                )
            )

            // Plugin download / network
            phase == Phase.INST_PLUGIN || "github" in text || "下载" in text || "校验下载" in text || "版本失败" in text || "镜像" in text -> FailureAdvice(
                headline = "插件检查或下载失败（未接触相机）",
                steps = listOf(
                    "返回首页展开「插件下载源」，切为「镜像优先」或填一个 https:// 镜像前缀后重试。",
                    "确认手机网络与系统时间正常；此阶段未操作相机，无需插拔线。"
                )
            )

            // Early connection / already mounted
            "未接线时开始" in text || "已有外接存储" in text || ("磁盘" in text && "安全移除" in text) -> FailureAdvice(
                headline = "请先安全断开相机，等提示后再接线",
                steps = listOf(
                    "提前插线会导致手机先将相机识别成磁盘，影响安全弹出或忽略规则。",
                    "先在手机通知栏或设置中「安全弹出/移除」相机存储，等存取灯熄灭后拔线。",
                    "关闭相册与文件管理器，重新点击开始，看到「现在可以连接相机」再插线。"
                )
            )

            // Wrong USB mode / 0994 / MTP
            "0994" in text || "其他 usb 设备" in text || "视频接口" in text -> FailureAdvice(
                headline = "相机 USB 模式不正确或接了其他设备",
                steps = listOf(
                    "进入相机菜单：网络/设置 → USB → USB 连接模式，改为「大容量存储（MSC）」。",
                    "请勿使用 USB 流式传输、电脑遥控（0994）或 MTP 模式。",
                    "拔掉扩展坞及其他 U 盘/外设，仅直连这一台 ZV-E10。"
                )
            )

            // Idle wait timeout
            "60 秒内未确认" in text || "空闲" in text && "超时" in text -> FailureAdvice(
                headline = "存储卡持续被手机读写，未进入空闲",
                steps = listOf(
                    "手机媒体扫描、相册或文件管理器正在读取相机 SD 卡。",
                    "关闭相册、文件管理器，等待约 10–20 秒让后台扫描完成（或临时换一张照片较少的 SD 卡）。",
                    "若仍显示外接存储，请先在系统安全弹出后再重试。"
                )
            )

            // Missing SD card / volume match timeout
            "等待读取相机存储超时" in text || "sd 卡" in text -> FailureAdvice(
                headline = "未识别到相机 SD 卡",
                steps = withOem(listOf(
                    "Shizuku 模式需要在相机内保留一张可识别的 SD 卡（且未写保护损坏）。",
                    "确认相机已开机、处于「大容量存储」模式且数据线支持数据传输（非纯充电线）。",
                    "如果不想插卡，已 Root 手机可切换为「Root 模式（1.3.3 OTG）」。"
                ), brandInfo),
                showSwitchToRoot = mode == InstallMode.SHIZUKU && suFound
            )

            // USB permission denied / timeout
            "usb 授权" in text || "usb 访问权限" in text || "授权超时" in text -> FailureAdvice(
                headline = "Android USB 权限未授予",
                steps = withOem(listOf(
                    "整个过程会出现 2 次系统 USB 弹窗（先 `0d95`，切换后再 `0336`），请每次都点「允许」。",
                    "点击「允许」后请立刻回到本应用并保持屏幕常亮、位于前台。",
                    "若手机熄屏或未弹出窗口，请在系统设置中确认 OTG 功能已开启后重试。"
                ), brandInfo)
            )

            // Foreground lost
            "离开前台" in text || "回到前台" in text -> FailureAdvice(
                headline = "应用切到后台，已主动中止",
                steps = listOf(
                    "为防止传输中断或误操作，本应用要求在连接和写入期间始终保持前台。",
                    "请勿在弹出、切换或写入期间切去回复消息或锁屏。",
                    "先确认手机存储状态（如已挂载请安全弹出），再返回应用重新开始。"
                )
            )

            // Switch / 0336 timeout
            "0336" in text && "超时" in text || "等待相机连接超时" in text || "未找到就绪" in text -> FailureAdvice(
                headline = "未检测到目标 USB 设备或切换超时",
                steps = withOem(listOf(
                    "确认手机已开启 OTG 开关，使用能传数据的优质 Type-C/OTG 线（不要用纯充电线）。",
                    "确认相机电量充足且未自动关机，USB 连接模式为「大容量存储」。",
                    "若相机仍停在异常状态，请安全断线后关机、取出电池 5 秒重启再试。"
                ), brandInfo)
            )

            // Multiple storage volumes / Sony multi-LUN / multi-partition SD card
            "多条存储记录" in text || "多块外接磁盘" in text || "多个原始挂载点" in text || "多个磁盘或公开卷" in text -> FailureAdvice(
                headline = "检测到多条外接存储记录（已安全拦截，未弹出）",
                steps = withOem(listOf(
                    "【最常见】拔线后进入相机「MENU → 设置（黄色箱子）→ USB → USB LUN 设置」，从「多」改为「单」（索尼默认「多」会让部分手机同时挂出相机内置卷与 SD 卡）。",
                    "若已是「单」，可能是 SD 卡在电脑/Mac 格式化时带出了隐藏 EFI 分区；请先备份照片，在相机机身内执行「格式化」或换一张单分区 SD 卡。",
                    "请用数据线直连相机，勿通过多口扩展坞同时接入其他 U 盘或读卡器。"
                ), brandInfo),
                showSwitchToRoot = mode == InstallMode.SHIZUKU && suFound
            )

            // Port changed / multiple devices
            "多个" in text || "物理 usb 端口" in text || "端口发生变化" in text -> FailureAdvice(
                headline = "USB 设备数量或物理端口异常",
                steps = listOf(
                    "请只连接一台 ZV-E10，不要通过多口扩展坞同时接入其他设备。",
                    "切换过程中不要插拔或晃动数据线。"
                )
            )

            // 0336 interface busy / Senser auth failed
            "senser 认证" in text || "拒绝 senser" in text || "无法取得 0336" in text || "健康检查" in text -> FailureAdvice(
                headline = "服务模式连接或认证未通过",
                steps = listOf(
                    "确认没有其他相机工具（如 Imaging Edge、第三方 USB 调试工具）正在占用接口。",
                    "断线后将相机关机、取出电池 5 秒再开机重试。",
                    "若同一台手机多次在 Shizuku 模式失败且已 Root，可尝试切换「Root 模式」。"
                ),
                showSwitchToRoot = mode == InstallMode.SHIZUKU && suFound
            )

            // Firmware baseline anchor / warm.mode / checksum tool
            "基线字节" in text -> FailureAdvice(
                headline = "原厂固件基线字节校验未通过（已拒绝写入）",
                steps = listOf(
                    "机内 libNetService.so / CautionConfig.so 关键字节与 ZV-E10 2.02/2.03 原厂基线不符。",
                    "若相机固件过旧（2.00 / 1.x），请先前往索尼官网下载官方升级器升级至 2.03 后再安装。",
                    "切勿跳过此校验或强行刷入，以免造成相机无法启动。"
                )
            )
            "不支持固件" in text || "固件与" in text || "固件版本" in text || "机型" in text -> FailureAdvice(
                headline = "机型或固件不在支持范围内",
                steps = listOf(
                    "本工具仅支持第一代 Sony ZV-E10（不支持 ZV-E10 II / M2），且固件必须为 2.02 或 2.03。",
                    "如需升级固件，请先前往索尼官网下载官方固件升级后再使用本工具。"
                )
            )
            "warm.mode" in text || "启动设置" in text -> FailureAdvice(
                headline = "相机当前为出厂暖启动（warm.mode=2）",
                steps = listOf(
                    "本安装器仅在冷启动模式（warm.mode=0）下写入，未改动任何机身设置。",
                    "2.02/2.03 新机默认暖启动会绕过插件加载，请先按上游说明完成冷启动切换后再使用手机端升级。"
                )
            )
            "校验工具" in text || "比对工具" in text -> FailureAdvice(
                headline = "相机未通过内置校验工具自检",
                steps = listOf(
                    "机内缺少通过实测的 `sha256sum` 或 `cmp` 工具，为避免盲写已自动停止。",
                    "请复制日志反馈，暂不安装。"
                )
            )

            // Confirmation expired / declined
            "等待确认已到期" in text || "未安装" in text -> FailureAdvice(
                headline = "本次未写入任何文件",
                steps = listOf(
                    "相机文件与启动设置均未被修改。",
                    "如需安装，请先安全弹出重新挂载的 SD 卡（如有），再重新开始并在 10 分钟内确认。"
                )
            )

            // USB host unsupported
            "usb host" in text -> FailureAdvice(
                headline = "手机不支持 USB Host / OTG",
                steps = listOf(
                    "请检查系统设置中的「OTG 连接」是否开启。",
                    "若硬件本身不支持 USB Host，请改用电脑端 ZVE10-Plugin 工具安装。"
                )
            )

            else -> FailureAdvice(
                headline = "操作已停止，未修改相机插件",
                steps = listOf(
                    "先点击「复制日志」留存报错信息，方便排查。",
                    "若手机当前显示相机外接存储，请等读写结束后在系统安全弹出再拔线。",
                    when (mode) {
                        InstallMode.SHIZUKU -> "检查 OTG、数据线、Shizuku 运行状态后重试；若已 Root 可切换「方式二：Root」，无 Shizuku 也可应急尝试「方式三：免权限手动弹出」。"
                        InstallMode.ROOT -> "检查 OTG、数据线与 Root 授权后重试；也可切换「方式一：Shizuku 免 Root 模式」。"
                        InstallMode.MANUAL -> "确认已在通知栏安全弹出存储且未拔线；如仍失败，强烈建议改用「方式一：Shizuku 免 Root 模式」。"
                    }
                ),
                showSwitchToRoot = mode != InstallMode.ROOT && suFound,
                showSwitchToShizuku = mode != InstallMode.SHIZUKU
            )
        }
    }
}
