# ZV-E10 插件安装器（Android）

[![Latest Release](https://img.shields.io/github/v/release/xiguadoudou/ZV-E10-Installer?label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC&color=2ea44f)](https://github.com/xiguadoudou/ZV-E10-Installer/releases/latest)
[![Supported Camera](https://img.shields.io/badge/Sony%20ZV--E10%20%E5%88%9D%E4%BB%A3-%E5%9B%BA%E4%BB%B6%202.02%20%2F%202.03-blue)](#适用范围与刷入方式)
[![Mode](https://img.shields.io/badge/Android-Shizuku%20%E5%85%8D%20Root%20%2B%20Root-orange)](#适用范围与刷入方式)
[![License](https://img.shields.io/github/license/xiguadoudou/ZV-E10-Installer)](LICENSE)

手机 OTG 直连安装、更新与管理 **Sony ZV-E10（第一代，固件 2.02 / 2.03）** 的 [ZVE10-Plugin](https://github.com/nolan2628/ZVE10-Plugin) 插件，**无需电脑**，支持 **Shizuku 免 Root** 与 **Root** 双模式。

> [!TIP]
> ### 立即下载（当前最新版：v1.3.2 · 多卷/多 LUN 智能诊断与瞬态容错 + 荣耀 Android 14 兼容）
> | 下载方式 | 链接 | 说明 |
> | :--- | :--- | :--- |
> | **GitHub Releases（推荐）** | [前往下载最新版 APK](https://github.com/xiguadoudou/ZV-E10-Installer/releases/latest) | 始终指向最新正式版与更新日志 |
> | **v1.3.2 APK 官方直链** | [ZV-E10-Installer-1.3.2.apk](https://github.com/xiguadoudou/ZV-E10-Installer/releases/download/v1.3.2/ZV-E10-Installer-1.3.2.apk) | 约 22.3 MB · [SHA-256 校验文件](https://github.com/xiguadoudou/ZV-E10-Installer/releases/download/v1.3.2/ZV-E10-Installer-1.3.2-SHA256.txt) |
> | **国内加速镜像直链** | [通过 ghfast.top 下载 v1.3.2](https://ghfast.top/https://github.com/xiguadoudou/ZV-E10-Installer/releases/download/v1.3.2/ZV-E10-Installer-1.3.2.apk) | GitHub 访问较慢时使用（v1.0.8+ 支持在 App 内直接镜像自更新） |

---

## 核心功能一览

- **全新原厂机免电脑直装**：遇到未切冷启动的原厂机（`warm.mode=2`），在人工确认后按上游 `--enable-coldboot` 标准自动备份原厂 `/setting/kemco.txt`、严格仅改 1 字节切换 `warm.mode=0` 并全文回读校验（异常自动回滚），真正 100% 脱离电脑；同时提供「恢复原厂暖启动（`warm.mode=2`）」入口。
- **双模式自动适配**：启动自动优先检测 **Shizuku（免 Root）**，也保留 **Root 模式** 供已 Root 设备直接切换。
- **三大核心操作**：
  1. **完整版 / 精简版 / 自选定制版自由选**：首页可直接切换上游 **中文完整版**（全 18 项功能）、**中文精简版**（仅 LUT + 校色 + 触控，Fn 原厂）或 **导入本地自定义 `.so` / `.zip`**（强制过 ARMv7 / GLIBC ABI 校验），Shizuku 与 Root 双模式通用。
  2. **只读状态体检**：不下载、不写入，快速读取机身固件、`dmode`、`warm.mode`、`preload` 与当前已装插件版本。
  3. **滤镜包 & 姿势线稿一键写入 SD 卡**：底栏直达「滤镜/姿势」，无需 Shizuku / Root，支持走镜像源一键下载上游官方滤镜包（`/ZVP/*.zplook`）与官方/社区姿势线稿包（`/ZVP/POSES/*.zppose`），也支持多选导入本地 `.zplook` / `.zppose` / `.png` / `.jpg` 并随时管理删除。
  4. **关闭 / 卸载插件（SD 卡工具 + USB 直连还原）**：底部直达入口，无需 Shizuku / Root 即可一键在相机 SD 卡根目录写入 `ZVP_OFF`（临时关闭）或 `ZVP_UNINSTALL`（彻底卸载）并附完整操作步骤，支持一键删除清理这两个标记文件，同时保留 USB 直连恢复原厂 `dmode=3`、恢复暖启动与一键清除 WBI 快照。
- **国内镜像加速下载**：内置 `ghfast.top` / `gh-proxy.com` / `ghproxy.net` / `hk.gh-proxy.com` 及自定义 `https://` 镜像，**元数据与 SHA-256 始终核对 GitHub 官方来源**，保证文件安全。
- **云端动态规则同步**：通过声明式 [manifest.json](manifest.json) 与上游发布监听自动跟进新版本；常规 `v1.x` 插件无需重装 App 即可直接识别，遇到 `v2.0+` 或结构大改动自动安全拦截。

---

## 适用范围与刷入方式

> [!IMPORTANT]
> 仅支持 **第一代 Sony ZV-E10（机身固件 `2.02` / `2.03`）**，**不支持 ZV-E10 II** 或其他索尼机型。

| 刷入方式 | 适用设备 | 特点 |
| :--- | :--- | :--- |
| **方式一：Shizuku 免 Root（推荐）** | 任意支持 OTG 与无线调试的 Android 手机 | 无需解锁 Bootloader / 无需 Root；纯 Kotlin 实现 `Sony-PMCA-RE` 两段认证与安全弹出 SD 卡（已在 Android 17 + ZV-E10 2.03 实测通过） |
| **方式二：Root 模式（1.3.3 引擎）** | 已 Root（Magisk / KernelSU / APatch）的 `arm64-v8a` 手机 | 临时屏蔽系统挂载磁盘、免弹 USB 授权；结束后自动恢复原系统 USB 设置 |
| **方式三：免权限模式（手动弹出 · 不推荐）** | 无法开启 Shizuku 且未 Root 的安卓手机（仅应急备选） | 无需任何权限，但中途需手动下拉通知栏/进设置点「弹出」相机存储（切勿拔线）再切回继续 |

### 主流手机品牌设置速查（Shizuku 免 Root 模式）

| 品牌 / 系统 | 建议前置设置 | 已内置兼容适配 |
| :--- | :--- | :--- |
| **荣耀 / 华为（MagicOS / HarmonyOS）** | 开发者选项开启「仅充电模式下允许 ADB 调试」+ 无线调试 | 已在 HONOR Android 17 + ZV-E10 2.03 完整实测通过 |
| **小米 / 红米（HyperOS / MIUI）** | 开发者选项开启「USB 调试（安全设置）」 | 自动适配 Android 15/16 SELinux 屏蔽磁盘计数（6 秒静置复核）、应用双开卷、弹出广播差异 |
| **OPPO / 一加 / 真我（ColorOS）** | 设置开启「OTG 连接」，开发者选项开启「禁止权限监控」 | 适配 Paragon `ufsd` exFAT 驱动、弹出后驱动自动解绑（`errno=61`）、系统弹窗短暂抢焦点容错 |
| **vivo / iQOO（OriginOS）** | 设置 → 蓝牙与设备开启「OTG」，开启「USB 调试（安全设置）」 | 适配弹出双通道核对、系统分身/隐私空间内部卷 |
| **三星（One UI） / Pixel（AOSP）** | 三星请勿在「自动拦截程序」中屏蔽 USB 命令 | 适配安全文件夹/Private Space 内部卷、带供电 Type-C 拓展坞（USB Hub） |

---

## 3 步快速上手

1. **准备工作（先不要插线！）**
   - 相机开启 **USB 连接 → 大容量存储（Mass Storage）**，并将 **USB LUN 设置 → 单（Single）**，保证电量充足（建议 > 50%）。
   - 免 Root 用户请先安装并启动 [Shizuku](https://shizuku.rikka.app/)（无线调试授权）。
2. **连接并写入**
   - 打开本 App，点击 **「安装 / 更新插件」**，等页面提示 **「现在可以连接相机」** 后再插上 OTG 线。
   - 按屏幕提示授予 USB 权限，核对机身预检信息并确认后，等待进度走完与最终校验通过（写入期间切勿拔线或断电）。
3. **冷启动生效**
   - 写入校验通过后，如手机重新挂载了 SD 卡请先安全弹出，再拔线、相机关机并 **取出电池至少 5 秒** 完成冷启动。
   - 重新开机，在拍摄界面按 **C1** 即可呼出插件菜单。

> 详细图文步骤与 16 类常见报错排查，请查看：[docs/使用与测试说明.md](docs/使用与测试说明.md)

---

## 安全保护机制（零电脑防变砖）

<details>
<summary>点击展开详细安全校验与兜底说明</summary>

- **原厂基线锚点校验**：仅允许初代 ZV-E10 `2.02` / `2.03` 且 `warm.mode=0`，写入前强制核对原厂固件 5 字节锚点（`libNetService.so@416440 = 90 b5 95 b0`，`CautionConfig.so@14121188 = 20`）。
- **插件包完整性与 ABI 校验**：强制验证文件大小、SHA-256、ARMv7 软浮点 EABI5、`GLIBC <= 2.11.2`、`.dynamic` 可写段与强未定义符号，杜绝不兼容二进制写入机身。
- **看门狗与暖启动诊断**：自动读取 `zvp_boot_guard` 与 `/proc/ssboot/state` 状态，发现异常先提示再操作。
- **原子替换与中断保护**：严格执行 `上传 → 回读校验 → /log/.zvp_tmp + chmod 0755 → 二次校验 → mv -f + sync + change_mode.sh → 最终校验 → StopSenser`；写入中锁定返回/停止，异常中断自动持久化「待核实」状态禁止盲目重刷。
- **红线禁区与 SD 卡兜底**：严禁写入 `/etc/ld.so.preload` 或修改 `/setting/kemco.txt`；即使机身异常，也可通过 SD 卡根目录放置 `ZVP_UNINSTALL` / `ZVP_OFF` 零电脑安全恢复。

</details>

---

## 本地构建（开发者）

<details>
<summary>点击展开源码编译命令（JDK 17 / Android SDK 34 / Gradle 8.7）</summary>

应用包名：`com.zve10.szcheck`

```powershell
# 1. 在项目根目录创建 local.properties 指定 Android SDK 路径
# sdk.dir=C\:\\path\\to\\Android\\Sdk

# 2. 运行单元测试与构建未签名 Release APK
.\gradlew.bat :app:testDebugUnitTest :app:assembleRelease
```

源码仓库不包含签名私钥（`*.p12` / `*.jks`）与 `local.properties`，Release APK 需使用 `zipalign` 与 `apksigner` 自行签名。

</details>

---

## 许可与致谢

本项目 Android 应用源码采用 [GPL-3.0](LICENSE) 协议发布，第三方组件与许可详情见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)：

- [nolan2628/ZVE10-Plugin](https://github.com/nolan2628/ZVE10-Plugin)（GPL-3.0）
- [nolan2628/Sony-ZVE-10-Camtool](https://github.com/nolan2628/Sony-ZVE-10-Camtool)（经原作者授权集成）
- [ma1co/Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE)（MIT）
- [RikkaApps/Shizuku-API](https://github.com/RikkaApps/Shizuku-API)（MIT）
- [java-native-access/jna](https://github.com/java-native-access/jna)（Apache-2.0 / LGPL-2.1-or-later）
