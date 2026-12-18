# 第三方组件与许可说明

本工程的 Android 应用代码以 GPL-3.0 发布（见 [LICENSE](LICENSE)）。
1.3.3 测试版沿用用户原 APK 内的运行环境并更新手机端 USB 工具，使用时按需下载并校验相机插件。
各第三方组件遵循其上游许可。本工程不对它们重新授权。

## ZVE10-Plugin

- 上游：https://github.com/nolan2628/ZVE10-Plugin
- 许可：GPL-3.0（见上游 `LICENSE`）
- 应用每轮检查 GitHub Releases，按需下载并缓存最新正式版 `libzve10plugin-full-zh.so`。
  本 APK 和源码归档里没有预置可安装的相机插件。对应源码请按实际下载的版本标签查询上游仓库。

## Sony-ZVE-10-Camtool

- 上游：https://github.com/nolan2628/Sony-ZVE-10-Camtool
- 本地测试使用 ZVE10-Plugin 固定的 Camtool 版本 `4497c1f`。
  运行时由内置 Python 调用 `cam.py` 和 `jiritsu_lib.py`。
- **许可与授权说明**：该项目的 README 声明 *All rights reserved by the author*。本仓库维护者已声明取得原作者授权用于集成与分发；任何第三方再次分发或复用前仍须自行确认授权范围。

## Sony-PMCA-RE

- 上游：https://github.com/ma1co/Sony-PMCA-RE
- 许可：MIT

## LVGL

- 上游：https://github.com/lvgl/lvgl
- 许可：MIT
- 说明：作为 ZVE10-Plugin 的组件出现在上游插件构建中。

## Termux 运行时包

本测试包复用用户 1.2.2 APK 的 Termux 运行环境。主要组件如下。

| 组件 | 许可（以上游为准） |
| :--- | :--- |
| CPython | PSF License |
| libusb | LGPL-2.1-or-later |
| PyCryptodome | BSD-2-Clause / Public Domain |
| PyUSB | BSD-3-Clause |
| pyelftools | Public Domain |
| OpenSSL | Apache-2.0 |
| readline | GPL-3.0-or-later |
| 其它 Termux 依赖 | 见对应 Termux 软件包 |

Termux 软件包的源码与许可文件在各上游仓库；完整清单可在
https://github.com/termux/termux-packages 查看。

## Python 运行时与 Android

项目使用 Android SDK、Gradle、Kotlin、Jetpack Compose / AndroidX 等构建或运行
依赖；这些组件分别遵循 Android SDK 和各自项目许可。
