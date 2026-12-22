package com.zve10.szcheck

internal const val SERVICE = 0x0336

enum class InstallMode(val title: String, val badge: String) {
    SHIZUKU("Shizuku 免 Root 模式", "推荐 · 已实测"),
    ROOT("Root 模式（1.3.3 OTG）", "免 Shizuku · arm64"),
    MANUAL("免权限模式（手动弹出）", "不推荐 · 应急备选")
}

enum class ShizukuState(val label: String, val ready: Boolean) {
    READY_ADB("已就绪 · ADB", true),
    READY_ROOT("已就绪 · Root", true),
    NEEDS_PERMISSION("运行中 · 待授权", false),
    NOT_RUNNING("已安装 · 未运行", false),
    NOT_INSTALLED("未安装", false),
    UNKNOWN("检测中…", false)
}

data class EnvStatus(
    val shizuku: ShizukuState = ShizukuState.UNKNOWN,
    val suFound: Boolean = false,
    val isArm64: Boolean = false,
    val usbHost: Boolean = true,
    val cameraPid: Int? = null // 0x0d95 or 0x0336 if currently attached
)

enum class Phase {
    IDLE,
    SHIZUKU, ROOT_AUTH,
    INST_PLUGIN, ROOT_PREPARE,
    CONNECT, USB, VOLUME, MANUAL_EJECT, EJECT, VERIFY, QUERY,
    FINISH, FINISH_EJECT, FINISH_VERIFY,
    INST_SWITCH, INST_SVC_WAIT, INST_SVC_AUTH, INST_SENSER_AUTH,
    INST_PRECHECK, INST_READY,
    INST_UPLOAD, INST_READBACK, INST_WRITE, INST_VERIFY,
    PASSED, STOPPED
}

data class FailureAdvice(
    val headline: String,
    val steps: List<String>,
    val showOpenShizuku: Boolean = false,
    val showSwitchToRoot: Boolean = false,
    val showSwitchToShizuku: Boolean = false,
    val showInspect: Boolean = false,
    val showRestoreUsb: Boolean = false,
    val showOpenReleases: Boolean = false
)

data class CheckUi(
    val phase: Phase = Phase.IDLE,
    val title: String = "准备安装",
    val detail: String = "",
    val logs: List<String> = emptyList(),
    val uid: Int? = null,
    val mode: InstallMode = InstallMode.SHIZUKU,
    val pluginEdition: PluginEdition = PluginEdition.FULL,
    val customPlugin: CustomPluginMeta? = null,
    val customPluginError: String? = null,
    val downloadMode: DownloadMode = DownloadMode.AUTO,
    val customMirror: String = "",
    val env: EnvStatus = EnvStatus(),
    val appUpdate: AppUpdateInfo? = null,
    val appUpdateProgress: AppUpdateProgress = AppUpdateProgress(),
    val showSdTools: Boolean = false,
    val sdFlags: SdFlagStatus = SdFlagStatus(),
    val showSdAssets: Boolean = false,
    val sdAssets: SdAssetsState = SdAssetsState(),
    val camera: CameraInfo? = null,
    val phonePlugin: String? = null,
    val storageLine: String? = null,
    val install: Boolean = false,
    val inspectOnly: Boolean = false,
    val rollbackOnly: Boolean = false,
    val restoreWarmBootOnly: Boolean = false,
    val dropSnapshotOnly: Boolean = false,
    val pluginState: CameraPluginState? = null,
    val preInstallLabel: String? = null,
    val pluginLabel: String? = null,
    val targetRelease: PluginRelease? = null,
    val confirmToken: String? = null,
    val confirmSeconds: Int = 0,
    val manualEjectStatus: String = "",
    val manualEjectCanProceed: Boolean = false,
    val uncertain: Boolean = false,
    val pendingReview: Boolean = false,
    val restoreNeeded: Boolean = false,
    val advice: FailureAdvice? = null
) {
    val compatibilityLine: String?
        get() = camera?.takeIf {
            phase in setOf(Phase.PASSED, Phase.FINISH, Phase.FINISH_EJECT, Phase.FINISH_VERIFY)
        }?.compatibilityText()

    val running: Boolean get() = phase !in setOf(Phase.IDLE, Phase.PASSED, Phase.STOPPED)

    val committing: Boolean
        get() = phase in setOf(
            Phase.EJECT, Phase.VERIFY, Phase.QUERY, Phase.FINISH_EJECT, Phase.FINISH_VERIFY,
            Phase.INST_SWITCH, Phase.INST_UPLOAD, Phase.INST_READBACK, Phase.INST_WRITE, Phase.INST_VERIFY
        )

    val sameInstalled: Boolean
        get() = phase == Phase.INST_READY &&
            pluginState?.target == "file" && pluginState.configured == true &&
            pluginState.sha256.isNotBlank() && pluginState.sha256 == targetRelease?.sha256

    val needsColdBootSwitch: Boolean
        get() = phase == Phase.INST_READY && !inspectOnly && !rollbackOnly && !restoreWarmBootOnly &&
            pluginState?.warmMode == "2"
}
