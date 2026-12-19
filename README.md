# ZV-E10 插件安装器（Android · v1.0.5）

为第一代 **Sony ZV-E10（固件 2.02 / 2.03）** 打造的 Android 端 [ZVE10-Plugin](https://github.com/nolan2628/ZVE10-Plugin) 安装与状态检查工具。

合并了 **Shizuku 免 Root 引擎（纯 Kotlin）** 与 **Root OTG 引擎（1.3.3，Python + libusb）**，启动时自动优先检测 Shizuku 权限，并内置完整的操作指引与故障排查提示。

---

## 功能亮点

- **双模式自由切换（优先推荐 Shizuku）**
  - **方式一：Shizuku 免 Root 模式（推荐）**：无需 Root，通过无线调试启动 Shizuku 自动安全弹出 SD 卡；采用纯 Kotlin 实现 `Sony-PMCA-RE` 两段认证（`054c:0d95 → 054c:0336` 与 `0336` 服务认证）及 16 KB 分片 USB 传输。已在 Android 17 (HONOR) + ZV-E10 2.03 实测通过。
  - **方式二：Root 模式（1.3.3 OTG 引擎）**：适用于已 Root（Magisk / KernelSU / APatch）的 `arm64-v8a` 手机；临时写入 `usb_storage` 忽略规则屏蔽系统挂载磁盘，无需弹 Android USB 授权，结束后自动恢复原设置（异常中断时提供「核对并恢复手机 USB 设置」）。
- **镜像源加速下载**：支持 **自动（直连优先，失败切镜像）**、**镜像优先**、**仅 GitHub 直连** 三种模式，内置 `ghfast.top` / `gh-proxy.com` / `ghproxy.net` / `hk.gh-proxy.com` 并支持自定义 `https://` 镜像前缀。版本号与 SHA-256 始终从 GitHub 官方 API 获取，下载后必须通过完整校验。
- **只读状态检查**：不下载、不写入，快速读取机身固件、`dmode`、`warm.mode`、`preload` 与现有插件版本（基于 SHA-256 匹配已知发布记录）。
- **多重写入安全保护（对齐上游 AGENTS.md / SKILL.md 红线）**：
  - 仅允许初代 ZV-E10 固件 `2.02` / `2.03` 且 `warm.mode=0`，并强制校验原厂固件基线字节（`libNetService.so@416440 = 90 b5 95 b0`，`CautionConfig.so@14121188 = 20`）。
  - 联网从 GitHub Releases 下载最新正式版 `libzve10plugin-full-zh.so`，校验大小、SHA-256 及完整 ARMv7 软浮点 EABI5 / `GLIBC <= 2.11.2` / `.dynamic` 可写段 / 强未定义符号 ABI 约束。
  - 诊断并展示开机看门狗 `zvp_boot_guard`、WBI 暖启动快照（`/proc/ssboot/state`）与非标准 `preload` 共存状态。
  - 严禁写入 `/etc/ld.so.preload` 或盲改 `/setting/kemco.txt`；内置经人工二次确认的「安全停用插件（恢复原厂 `dmode=3`）」入口，并写明 SD 卡 `ZVP_UNINSTALL` / `ZVP_OFF` / 机内安全复位等零电脑防变砖兜底方案。
  - 写入前提供 10 分钟倒计时、一次性确认令牌与风险勾选；写入中关闭重试并锁定返回/停止。
  - 完整执行：上传 → 回读 SHA-256 → 写入 `/log/.zvp_tmp` + `chmod 0755` → 校验临时副本 → `mv -f` + `sync` + `change_mode.sh` → 最终校验 → `StopSenser` 释放。
  - 若写入中断，持久化「待核实」状态，禁止盲目重刷。

---

## 使用说明

详细操作步骤与 16 类常见故障排查表请参见 [docs/使用与测试说明.md](docs/使用与测试说明.md)。

> **快速提示**：安装前请**先不要插线**，看到「现在可以连接相机」提示后再连接 OTG 数据线。安装完成后请先在手机安全弹出重新挂载的 SD 卡（如有），再关机并**取出电池至少 5 秒**完成冷启动，开机后在拍摄界面按 **C1** 查看菜单。

---

## 本地构建

环境要求：JDK 17、Android SDK 34、Gradle 8.7。应用 ID 为 `com.zve10.szcheck`。

```powershell
# 1. 创建 local.properties 指定 Android SDK 路径
# sdk.dir=C\:\\path\\to\\Android\\Sdk

# 2. 运行单元测试与构建未签名 Release APK
.\gradlew.bat :app:testDebugUnitTest :app:assembleRelease
```

源码仓库不包含签名私钥（`*.p12` / `*.jks`）与 `local.properties`，Release APK 需使用 `zipalign` 与 `apksigner` 自行签名。成品 APK 请前往本仓库 **Releases** 页面下载（或自行构建）。

---

## 许可与致谢

本项目 Android 应用源码采用 [GPL-3.0](LICENSE) 协议发布。第三方组件与许可详情见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)：

- [nolan2628/ZVE10-Plugin](https://github.com/nolan2628/ZVE10-Plugin)（GPL-3.0）
- [nolan2628/Sony-ZVE-10-Camtool](https://github.com/nolan2628/Sony-ZVE-10-Camtool)（经原作者授权集成）
- [ma1co/Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE)（MIT）
- [RikkaApps/Shizuku-API](https://github.com/RikkaApps/Shizuku-API)（MIT）
- [java-native-access/jna](https://github.com/java-native-access/jna)（Apache-2.0 / LGPL-2.1-or-later）
